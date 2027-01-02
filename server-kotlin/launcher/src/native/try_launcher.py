"""Python's own tests of the launcher, on the one that is a program file, and what that one must do better.

    python3 try_launcher.py <launcher-try.kexe> [test ...]

The pretend versions are Python still, started by their first line: a launcher does not see what is in a program."""

import json
import os
import platform
import random
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
os.environ["DATA_DIR"] = tempfile.mkdtemp(prefix="try-launcher-")  # the server's parts make a folder there when they are read
sys.path[:0] = [str(ROOT), str(ROOT / "tests")]

import test_launcher as old  # noqa: E402

PROGRAM = "program/amd64" if platform.machine() in ("x86_64", "AMD64") else "program/arm64"
LAUNCHER = ""
old.launcher.NAME_RE = re.compile(r"server\.py|program/(?:amd64|arm64)|(?:server|static)(?:/[A-Za-z0-9_@+-][A-Za-z0-9_.@+-]*)+")
_app, _popen = old.app, subprocess.Popen


def app(mode="good", last="") -> dict[str, bytes]:
    files = _app(mode)
    text = files["server.py"].decode().replace("httpd.serve_forever()", last + "httpd.serve_forever()")
    return {**files, PROGRAM: b"#!/usr/bin/env python3\n" + text.encode()}


def popen(cmd, *args, **more):
    if list(cmd[1:3]) == ["-c", old.RUN]:
        cmd = [LAUNCHER, json.dumps({**json.loads(cmd[4]), "program": PROGRAM})]
    return _popen(cmd, *args, **more)


old.app, subprocess.Popen = app, popen

SAYS_GOODBYE = """\
import signal
def bye(*a):
    print("x" * 300000); print("the very last line", flush=True); os._exit(0)
signal.signal(signal.SIGTERM, bye)
"""
DEAF = "import signal\nsignal.signal(signal.SIGTERM, signal.SIG_IGN)\n"


class ProgramTest(old.LauncherTest):
    def write_app(self, files):
        super().write_app(files)
        (self.image_app / PROGRAM).chmod(0o755)

    def refused(self, says, **more):
        return super().refused(says.replace("wax-player", "Wax Player"), **more)

    def said(self) -> str:
        return (self.t / "log").read_text()

    # what it does otherwise than Python's

    def test_1_a_stop_is_never_missed(self):
        self.write_app(app(last=SAYS_GOODBYE.replace('"x" * 300000', '""')))
        self.launch()
        self.stop()
        for n in range(40):
            self.launch(wait=False)
            time.sleep(random.uniform(0.02, 0.5))  # also in the moment in which it begins to wait
            began = time.monotonic()
            self.process.terminate()
            # before it has said what is to happen with a stop, the system ends it: not so for a container's first process
            self.assertIn(self.process.wait(10), (0, -signal.SIGTERM), f"round {n}")
            self.assertLess(time.monotonic() - began, 5, f"round {n}")
            self.kill()

    def test_1_one_that_does_not_hear_a_stop_is_ended_in_time(self):
        self.write_app(app(last=DEAF))
        self.launch(stop_seconds=2)
        began = time.monotonic()
        self.assertEqual(self.stop(), 0)
        self.assertLess(time.monotonic() - began, 4.5)

    def test_2_a_version_that_ran_is_not_taken_back(self):
        self.release("0.10.1")
        self.launch(settle_seconds=600)
        self.ask("update 0.10.1\n")
        self.outcome("updated")
        for n in range(4):
            self.stop()
            self.assertEqual(self.launch(settle_seconds=600), "0.10.1", f"restart {n + 1}")
            # it has to answer before the next one: else that start counts, as it should
            self.until(lambda n=n: self.state["result"]["at"] and self.state["trial"]["tries"] == 1 and self.state["step"] is None, "it answered")
            time.sleep(1.2)
        self.assertEqual(self.state["current"], "0.10.1")

    def test_2_one_that_takes_all_down_with_it_is(self):
        self.release("0.10.1")
        self.launch(settle_seconds=600)
        self.ask("update 0.10.1\n")
        self.outcome("updated")
        for _ in range(2):  # no stop was asked for: that counts, also when it had answered
            self.kill()
            last = self.launch(settle_seconds=600)
        self.assertEqual(last, "0.10.0")
        self.assertEqual(self.state["result"]["outcome"], "rolled_back")

    def test_3_the_last_lines_are_in_the_log(self):
        self.write_app(app(last=SAYS_GOODBYE))
        for n in range(10):
            (self.t / "log").write_text("")
            self.launch()
            self.stop()
            self.assertIn("the very last line\n", self.said(), f"round {n}")

    def test_4_the_name(self):
        self.launch()
        self.stop()
        self.assertIn("Wax Player launcher: starting 0.10.0", self.said())
        self.assertNotIn("wax-player launcher", self.said())

    # what is started is the version's own file

    def program(self) -> Path:
        return self.code / "versions" / "0.10.1" / PROGRAM

    def gave_way(self):
        s = self.state
        self.assertEqual([s["current"], s["previous"], s["trial"], s["result"]["outcome"]], ["0.10.0", "", None, "repaired"])

    def test_a_program_that_may_not_be_run(self):
        for mode in (0o644, 0o700):  # by nobody, or by its owner alone: the server is another user
            with self.subTest(mode=oct(mode)):
                shutil.rmtree(self.code, ignore_errors=True)
                self.updated()
                self.program().chmod(mode)
                self.assertEqual(self.launch(), "0.10.0")
                self.gave_way()
                self.stop()

    def test_a_program_that_may_not_be_run_on_trial(self):
        self.release("0.10.1")
        self.launch(settle_seconds=600)
        self.ask("update 0.10.1\n")
        self.outcome("updated")
        self.stop()
        self.assertTrue(self.state["trial"])
        self.program().chmod(0o644)
        self.assertEqual(self.launch(settle_seconds=600), "0.10.0")
        self.gave_way()

    def test_a_program_of_another_machine(self):
        self.updated()
        # whole and signed, and no program that this system knows
        out = self.release("0.10.1", {**app(), PROGRAM: b"\x7fELF\x02\x01\x01" + bytes(57)})
        folder = self.code / "versions" / "0.10.1"
        shutil.rmtree(folder)
        with zipfile.ZipFile(out / "wax-player-0.10.1.zip") as z:
            z.extractall(folder)
        for name in ("release.json", "release.json.sig"):
            shutil.copy(out / name, folder / name)
        self.program().chmod(0o755)
        self.assertEqual(self.launch(), "0.10.0")
        self.gave_way()
        self.assertIn("could not be started", self.state["result"]["message"])

    # and what is new

    def test_its_keys_come_from_beside_the_program_only(self):
        alone, elsewhere = self.t / "alone", self.t / "elsewhere"
        alone.mkdir()
        shutil.copy2(LAUNCHER, alone / "wax-launcher")
        (elsewhere / "server").mkdir(parents=True)
        (elsewhere / "server" / "settingslist.json").write_text("[]")
        (elsewhere / "server" / "runtime.json").write_text('{"runtime": 1}')
        env = {**os.environ, "WAX_VERSION": "0.10.0"}
        env.pop("WAX_ROOT", None)
        ran = subprocess.run([str(alone / "wax-launcher"), "1000", "1000"], cwd=elsewhere, env=env, capture_output=True, text=True, timeout=10)
        self.assertEqual(ran.returncode, 1, ran.stdout + ran.stderr)
        self.assertIn("runtime.json is not beside", ran.stdout)
        self.assertNotIn("Traceback", ran.stderr)

    def test_is_it_healthy(self):
        def healthy():
            return subprocess.run([LAUNCHER, "--healthy"], env={**os.environ, "HTTP_PORT": str(self.port)}, timeout=10).returncode

        self.assertEqual(healthy(), 1)
        self.launch()
        self.assertEqual(healthy(), 0)
        self.stop()
        self.assertEqual(healthy(), 1)


if __name__ == "__main__":
    LAUNCHER = str(Path(sys.argv[1]).resolve())
    load = unittest.defaultTestLoader
    tests = load.loadTestsFromNames(sys.argv[2:], ProgramTest) if sys.argv[2:] else load.loadTestsFromTestCase(ProgramTest)
    sys.exit(not unittest.TextTestRunner(verbosity=2).run(tests).wasSuccessful())
