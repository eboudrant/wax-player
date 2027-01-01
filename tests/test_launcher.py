"""launcher/launcher.py (docs/self-update.md): the real launcher in a process of its own, against a pretend GitHub, with a key made for the
test and tiny pretend apps. Nothing that is not whole and signed ever runs, and a version that does not start is left again."""

import http.client
import http.server
import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.request
import warnings
import zipfile
from pathlib import Path
from unittest import mock

from ports import free_port

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from launcher import launcher  # noqa: E402
from tools import make_release  # noqa: E402

APP = """\
import http.server, json, os, sys, threading, time
VERSION = os.environ["WAX_VERSION"]
MODE = "@MODE@"
if MODE == "no_module":
    import a_module_that_is_not_there
if "--version" in sys.argv:
    print("wax-player", VERSION)
    sys.exit()
fd, port = int(os.environ["WAX_LAUNCHER_FD"]), int(sys.argv[1])
print("hello from", VERSION, flush=True)
if MODE == "crash":
    print("cannot open the library", flush=True)
    sys.exit(1)
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        body = json.dumps({"version": VERSION, "pid": os.getpid()}).encode()
        self.send_response(200); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_POST(self):
        line = self.rfile.read(int(self.headers["Content-Length"]))
        self.send_response(204); self.end_headers()
        if line == b"again":
            threading.Timer(0.1, os.execv, (sys.executable, sys.orig_argv)).start()
        elif line == b"end":
            os._exit(7)
        else:
            os.write(fd, line)
if MODE == "silent":
    time.sleep(3600)
httpd = http.server.ThreadingHTTPServer(("127.0.0.1", port), H)
os.write(fd, b"ready %d\\n" % port)
if MODE == "ends_later":
    threading.Timer(1.0, os._exit, (3,)).start()
httpd.serve_forever()
"""

RUN = """\
import json, sys
from pathlib import Path
sys.path.insert(0, sys.argv[1])
from launcher import launcher
d = json.loads(sys.argv[2])
sys.exit(launcher.Launcher(launcher.Settings(**{k: Path(v) if k in ("app", "code", "keys") else v for k, v in d.items()})).run())
"""


def app(mode: str = "good") -> dict[str, bytes]:
    return {"server.py": APP.replace("@MODE@", mode).encode(), "server/__init__.py": b"", "static/js/a.js": b"1"}


class GitHub(http.server.BaseHTTPRequestHandler):
    files: dict = {}  # path -> bytes, or {"cut": bytes}, {"to": address}, {"slow": bytes, "gate": Event}, "endless"

    def log_message(self, *a):
        pass

    def do_GET(self):
        self.server.asked.append((self.path, self.headers.get("User-Agent")))
        f = self.server.files.get(self.path)
        try:
            if f is None:
                self.send_error(404)
            elif f == "endless":
                self.send_response(200)
                self.end_headers()
                while True:
                    self.wfile.write(b"x" * 65536)
            elif isinstance(f, dict) and "to" in f:
                self.send_response(302)
                self.send_header("Location", f["to"])
                self.end_headers()
            else:
                data = f if isinstance(f, bytes) else f.get("cut") or f["slow"]
                if isinstance(f, dict) and "gate" in f:
                    f["gate"].wait(20)
                self.send_response(200)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data[: len(data) // 2] if isinstance(f, dict) and "cut" in f else data)
        except OSError:
            pass


def make_key(folder: Path, name: str) -> Path:
    key = folder / f"{name}.pem"
    subprocess.run(["openssl", "genrsa", "-out", str(key), "2048"], check=True, capture_output=True)
    return key


@unittest.skipUnless(shutil.which("openssl"), "needs openssl")
class LauncherTest(unittest.TestCase):
    apart = True  # each test stands alone: tools/run_tests.py deals them out

    @classmethod
    def setUpClass(cls):
        cls.shared = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.shared.cleanup)
        t = Path(cls.shared.name)
        cls.key, cls.other_key = make_key(t, "key"), make_key(t, "other")
        cls.keys = t / "keys"
        cls.keys.mkdir()
        subprocess.run(["openssl", "rsa", "-in", str(cls.key), "-pubout", "-out", str(cls.keys / "release-key.pub")], check=True, capture_output=True)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.t = Path(tmp.name)
        self.code = self.t / "code"
        self.image_app = self.t / "app"
        self.write_app(app())
        self.github = http.server.ThreadingHTTPServer(("127.0.0.1", 0), GitHub)
        self.github.daemon_threads = True
        self.github.files, self.github.asked = {}, []
        threading.Thread(target=self.github.serve_forever, daemon=True).start()
        self.addCleanup(self.github.server_close)
        self.addCleanup(self.github.shutdown)
        self.port = free_port()
        self.process = None
        self.addCleanup(self.kill)

    # the pretend world

    def write_app(self, files):
        for n, data in files.items():
            f = self.image_app / n
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_bytes(data)

    def release(self, version, files=None, runtime=1, key=None, under=None) -> Path:
        out = self.t / f"release-{version}"
        shutil.rmtree(out, ignore_errors=True)
        make_release.make(files or app(), version, out, runtime)
        make_release.sign(out, key or self.key)
        self.serve(out, version, under or version)
        return out

    def serve(self, out, version, under):
        for f in out.iterdir():
            self.github.files[f"/v{under}/{f.name.replace(version, under)}"] = f.read_bytes()

    def launch(self, image="0.10.0", wait=True, **settings):
        s = {
            "uid": 1000, "gid": 1000, "args": [str(self.port)], "image": image, "app": str(self.image_app), "code": str(self.code), "keys": str(self.keys),
            "releases": f"http://127.0.0.1:{self.github.server_port}", "answer_seconds": 20, "settle_seconds": 0.8, "stop_seconds": 3, **settings,
        }  # fmt: skip
        self.log = open(self.t / "log", "ab")
        self.addCleanup(self.log.close)
        self.process = subprocess.Popen([sys.executable, "-c", RUN, str(ROOT), json.dumps(s)], stdout=self.log, stderr=self.log)
        if wait:
            return self.until(self.running, "the server answers")

    def kill(self):
        """As a power cut: the launcher and the server at once."""
        pid = self.pid()
        for p in (self.process and self.process.poll() is None and self.process.pid, pid):
            if p:
                try:
                    os.kill(p, signal.SIGKILL)
                except ProcessLookupError:
                    pass
        if self.process:
            self.process.wait()

    def stop(self) -> int:
        self.process.terminate()
        return self.process.wait(10)

    def status(self) -> dict:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}/api/status", timeout=2) as r:
                return json.loads(r.read())
        except (OSError, ValueError, http.client.HTTPException):  # also an answer cut off: the launcher stops the old version at any moment
            return {}

    def running(self) -> str:
        return self.status().get("version", "")

    def pid(self) -> int:
        return self.status().get("pid", 0)

    def ask(self, line: str):
        urllib.request.urlopen(f"http://127.0.0.1:{self.port}/", data=line.encode(), timeout=5).close()

    @property
    def state(self) -> dict:
        return json.loads((self.code / "state.json").read_text())

    def until(self, what, why, seconds=20):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if got := what():
                return got
            time.sleep(0.05)
        self.fail(f"{why}: not within {seconds} s\n{(self.t / 'log').read_text()}")

    def outcome(self, expected, seconds=20) -> dict:
        self.until(lambda: (self.state.get("result") or {}).get("outcome") == expected, expected, seconds)
        return self.state["result"]

    def settled(self):
        self.until(lambda: not self.state.get("trial"), "the trial ends")

    def versions(self) -> set:
        return {p.name for p in (self.code / "versions").iterdir()}

    def assert_untouched(self, pid, version="0.10.0"):
        self.assertEqual(self.pid(), pid, "the server was stopped")
        self.assertEqual(self.state["current"], version)
        self.assertEqual(self.versions(), set())
        self.assertIsNone(self.state["step"])

    def refused(self, says, version="0.10.1", outcome="failed"):
        pid, before = self.pid(), self.state.get("result")
        self.ask(f"update {version}\n")
        self.until(lambda: self.state.get("result") not in (None, before), "a result of its own")
        r = self.outcome(outcome)
        self.assertIn(says, r["message"])
        self.assert_untouched(pid)
        return r

    # starting

    def test_first_start_runs_the_image(self):
        self.assertEqual(self.launch(), "0.10.0")
        self.assertEqual((self.state["current"], self.state["image"], self.state["previous"]), ("0.10.0", "0.10.0", ""))
        self.assertEqual(self.github.asked, [], "nothing is asked of GitHub before an update is asked for")
        # a thread copies its lines: it answers, and could be stopped, before the first is there
        self.until(lambda: "hello from 0.10.0" in (self.t / "log").read_text(), "what it says is in our log")
        self.assertEqual(self.stop(), 0)

    def test_off_without_a_key_for_root_and_for_main_images(self):
        for why, settings in (("no_key", {"keys": str(self.t)}), ("root", {"uid": 0}), ("not_release", {"image": "main-abc"})):
            with self.subTest(why):
                self.release("0.10.1")
                version = self.launch(**settings)
                self.assertEqual(version, settings.get("image", "0.10.0"))
                self.ask("update 0.10.1\n")
                time.sleep(0.3)
                self.assertEqual(self.github.asked, [])
                self.assertIn(f"updates from the page are off ({why})", (self.t / "log").read_text())
                self.stop()

    def test_the_servers_end_is_the_containers(self):
        self.launch()
        self.ask("end")
        self.assertEqual(self.process.wait(10), 7)

    # an update

    def test_an_update(self):
        for v in ("0.10.1", "0.10.2", "0.11.0"):
            self.release(v)
        self.launch()
        gate = threading.Event()
        path = "/v0.10.1/wax-player-0.10.1.zip"
        self.github.files[path] = {"slow": self.github.files[path], "gate": gate}
        self.ask("update 0.10.1\n")
        self.until(lambda: any(p == path for p, _ in self.github.asked), "the zip is asked for")
        self.assertEqual(self.running(), "0.10.0", "the old version goes on while the new one is downloaded")
        self.assertEqual(self.state["step"]["state"], "downloading")
        gate.set()
        r = self.outcome("updated")
        self.assertEqual((r["from"], r["to"], self.running()), ("0.10.0", "0.10.1", "0.10.1"))
        self.settled()
        self.assertEqual((self.state["current"], self.state["previous"]), ("0.10.1", "0.10.0"))
        self.assertEqual({a for _, a in self.github.asked}, {"wax-player"}, "nothing else is said to GitHub")
        for v in ("0.10.2", "0.11.0"):
            self.ask(f"update {v}\n")
            self.until(lambda v=v: self.running() == v, f"{v} runs")
            self.settled()
        # the trial's end is noted first, then the older versions are deleted
        self.until(lambda: "0.10.1" not in self.versions(), "the older version is deleted")
        self.assertEqual(self.versions(), {"0.10.2", "0.11.0"}, "this one and the one before are kept")
        self.assertEqual(list((self.code / "incoming").iterdir()), [])
        # the container starts again: the same version
        self.stop()
        self.assertEqual(self.launch(), "0.11.0")

    def test_back_and_forward(self):
        self.release("0.10.1")
        self.launch()
        self.ask("update 0.10.1\n")
        self.outcome("updated")
        self.settled()
        self.ask("back 0.9.0\n")
        self.ask("back 0.10.0\n")
        self.outcome("went_back")
        self.settled()
        self.assertEqual((self.running(), self.state["previous"], self.state["skipped"]), ("0.10.0", "0.10.1", {"0.10.1": "left"}))
        asked = len(self.github.asked)
        self.ask("update 0.10.1\n")
        self.outcome("updated")
        self.assertEqual((self.running(), self.state["skipped"], len(self.github.asked)), ("0.10.1", {}, asked), "still there: not downloaded again")

    def test_a_restore_keeps_the_pipe(self):
        self.release("0.10.1")
        self.launch()
        self.ask("again")
        time.sleep(0.5)
        self.until(self.running, "it answers after os.execv")
        self.ask("update 0.10.1\n")
        self.outcome("updated")

    def test_odd_requests(self):
        self.release("0.10.1")
        self.launch()
        pid = self.pid()
        for line in (
            "update 0.10.1; rm -rf /",
            "update latest",
            "update 0.10.0",
            "update 0.9.9",
            "update ../0.10.1",
            "back 0.10.1",
            "x" * 5000,
            "",
            "update  0.10.1",
            "ready 99999",
        ):
            self.ask(line + "\n")
        time.sleep(0.5)
        self.assert_untouched(pid)
        self.assertEqual(self.github.asked, [])
        self.assertNotIn("rm -rf", (self.t / "log").read_text(), "a request is never repeated in the log")
        self.ask("update 0.10.1\n")
        self.outcome("updated")

    # downloads that are not right

    def test_cut_short(self):
        for name in ("release.json", "release.json.sig", "wax-player-0.10.1.zip"):
            with self.subTest(name):
                self.release("0.10.1")
                path = f"/v0.10.1/{name}"
                self.github.files[path] = {"cut": self.github.files[path]}
                shutil.rmtree(self.code, ignore_errors=True)
                self.launch()
                self.refused("cut short")
                self.stop()

    def test_not_there_endless_or_sent_elsewhere(self):
        self.launch()
        self.refused("no download")
        self.release("0.10.1")
        self.github.files["/v0.10.1/release.json"] = "endless"
        self.refused("bigger than it should be")
        self.github.files["/v0.10.1/release.json"] = {"to": "ftp://127.0.0.1/release.json"}
        self.refused("did not answer")

    def test_wrong_signature(self):
        self.release("0.10.1", key=self.other_key)
        self.launch()
        self.refused("the signature is not wax-player's")
        out = self.release("0.10.1")
        self.github.files["/v0.10.1/release.json"] = (out / "release.json").read_bytes().replace(b'"runtime": 1', b'"runtime": 2')
        self.refused("the signature is not wax-player's")  # refused before it is read: not "needs a new image"
        self.assertFalse(any(p.endswith(".zip") for p, _ in self.github.asked))

    def test_an_older_release_under_a_new_number(self):
        self.release("0.9.0", under="0.10.1")
        self.launch()
        self.refused("holds another version")

    def test_a_release_for_a_newer_image(self):
        self.release("0.10.1", runtime=2)
        self.launch()
        self.refused("needs a new image", outcome="needs_image")
        self.assertFalse(any(p.endswith(".zip") for p, _ in self.github.asked))

    def test_a_zip_that_is_not_the_listed_one(self):
        out = self.release("0.10.1")
        other = self.t / "other"
        make_release.make({**app(), "server.py": b"print('not ours')"}, "0.10.1", other, 1)
        for data in ((other / "wax-player-0.10.1.zip").read_bytes(), b"\0" * (out / "wax-player-0.10.1.zip").stat().st_size):
            self.github.files["/v0.10.1/wax-player-0.10.1.zip"] = data
            shutil.rmtree(self.code, ignore_errors=True)
            self.launch()
            self.refused("Nothing was changed")
            self.stop()

    def test_a_version_that_cannot_load(self):
        self.release("0.10.1", app("no_module"))
        self.launch()
        self.refused("did not pass its rehearsal")

    # versions that do not start

    def rolls_back(self, mode, says, **settings):
        self.release("0.10.1", app(mode))
        self.launch(**settings)
        self.ask("update 0.10.1\n")
        r = self.outcome("rolled_back")
        self.assertIn(says, r["message"])
        self.until(lambda: self.running() == "0.10.0", "the old version runs again")
        s = self.state
        self.assertEqual((s["current"], s["previous"], s["trial"], s["skipped"]), ("0.10.0", "", None, {"0.10.1": "failed"}))
        return r

    def test_it_ends_at_its_start(self):
        began = time.monotonic()
        r = self.rolls_back("crash", "it ended by itself", answer_seconds=600)
        self.assertLess(time.monotonic() - began, 15, "back at once, no waiting")
        self.assertIn("cannot open the library", r["log"])
        self.stop()
        self.assertEqual(self.launch(), "0.10.0")

    def test_it_never_answers(self):
        self.rolls_back("silent", "it did not answer within", answer_seconds=2)

    def test_it_ends_a_moment_later(self):
        self.rolls_back("ends_later", "it ended by itself", settle_seconds=30)

    def test_a_second_update_fails_and_the_first_stays(self):
        self.release("0.10.1")
        self.release("0.10.2", app("crash"))
        self.launch()
        self.ask("update 0.10.1\n")
        self.outcome("updated")
        self.settled()
        self.ask("update 0.10.2\n")
        self.outcome("rolled_back")
        self.until(lambda: self.running() == "0.10.1", "0.10.1 runs again")
        self.assertEqual(self.state["previous"], "0.10.0", "the one before is still the one before")

    # power cuts and damage

    def test_killed_while_downloading(self):
        self.release("0.10.1")
        self.launch()
        path = "/v0.10.1/wax-player-0.10.1.zip"
        whole = self.github.files[path]
        self.github.files[path] = {"slow": whole, "gate": threading.Event()}
        self.ask("update 0.10.1\n")
        self.until(lambda: any(p == path for p, _ in self.github.asked), "the zip is asked for")
        self.kill()
        self.github.files[path] = whole
        self.assertEqual(self.launch(), "0.10.0")
        self.assertEqual(list((self.code / "incoming").iterdir()), [])
        self.assertIsNone(self.state["step"])
        self.ask("update 0.10.1\n")
        self.outcome("updated")

    def test_killed_on_trial(self):
        self.release("0.10.1", app("silent"))
        self.launch(answer_seconds=600)
        self.ask("update 0.10.1\n")
        self.until(lambda: (self.state.get("trial") or {}).get("tries") == 1, "on trial")
        for _ in range(2):  # a stop, then once more: the second start is its last chance
            self.process.terminate()
            self.process.wait(10)
            self.launch(wait=False, answer_seconds=600)
            time.sleep(0.8)
        self.until(lambda: self.running() == "0.10.0", "back after two starts")
        self.assertEqual(self.state["result"]["outcome"], "rolled_back")

    def updated(self, version="0.10.1"):
        self.release(version)
        self.launch()
        self.ask(f"update {version}\n")
        self.outcome("updated")
        self.settled()
        self.stop()

    def test_damaged_files_do_not_run(self):
        folder = self.code / "versions" / "0.10.1"

        def change():
            (folder / "server.py").write_text("print('changed')")

        def add():
            (folder / "server" / "json.py").write_text("")

        def link():
            (folder / "static/js/a.js").unlink()
            (folder / "static/js/a.js").symlink_to(self.t / "key")

        for damage in (change, add, link, lambda: (folder / "server/__init__.py").unlink(), lambda: (folder / "release.json.sig").unlink()):
            with self.subTest(damage):
                shutil.rmtree(self.code, ignore_errors=True)
                self.updated()
                damage()
                self.assertEqual(self.launch(), "0.10.0")
                self.assertEqual(self.state["result"]["outcome"], "repaired")
                self.stop()

    def test_the_state_is_lost(self):
        self.updated()
        (self.code / "state.json").write_text("{")
        self.assertEqual(self.launch(), "0.10.0")
        self.stop()
        shutil.rmtree(self.code)
        self.assertEqual(self.launch(), "0.10.0")

    def test_a_state_that_cannot_be_written(self):
        self.updated()
        (self.code / "state.tmp").mkdir()  # as a full disk: every write fails
        self.assertEqual(self.launch(), "0.10.1", "it runs all the same")
        pid = self.pid()
        self.ask("back 0.10.0\n")
        self.until(lambda: "0.10.1 stays" in (self.t / "log").read_text(), "it says so")
        self.assertEqual(self.pid(), pid, "and nothing was stopped")

    def test_the_images_number_is_the_last_word(self):
        self.updated()
        self.assertEqual(self.launch(image="0.9.0"), "0.9.0", "an older number in the project's file: that version")
        self.assertEqual(self.state["previous"], "0.10.1")
        self.stop()
        self.assertEqual(self.launch(image="0.12.0"), "0.12.0")
        self.stop()


class ListTest(unittest.TestCase):
    """The list's names and the zip, without a process."""

    def test_names(self):
        for good in ("server.py", "server/upnp/ssdp.py", "static/wax-design/themes/warm.css", "static/icons/a@2x.png"):
            self.assertTrue(launcher.NAME_RE.fullmatch(good), good)
        for bad in (
            "/etc/passwd",
            "server/../x",
            "../x",
            "server/.hidden",
            "tests/a.py",
            "server//a",
            "server/",
            "server.py/x",
            "server/a b",
            "server/a\\b",
            "server/a\n",
        ):
            self.assertFalse(launcher.NAME_RE.fullmatch(bad) and ".." not in bad, bad)

    def test_a_list_that_is_not_one(self):
        good = {"app": "wax-player", "version": "0.10.1", "runtime": 1, "zip": {"size": 1, "sha256": "0" * 64}, "files": {"server.py": "0" * 64}}
        launcher.read_list(json.dumps(good).encode())
        for change in (
            {"app": "other"}, {"version": "latest"}, {"runtime": "1"}, {"runtime": True}, {"zip": {"size": 10**12, "sha256": "0" * 64}}, {"files": {}},
            {"files": {"server.py": "x"}}, {"files": {"server.py": "0" * 64, "server/../../x": "0" * 64}}, {"files": []}, {"zip": None},
        ):  # fmt: skip
            with self.assertRaises(launcher.UpdateError, msg=change):
                launcher.read_list(json.dumps({**good, **change}).encode())
        for raw in (b"", b"[]", b"{", b"\xff"):
            with self.assertRaises(launcher.UpdateError):
                launcher.read_list(raw)

    def test_the_zips_files_are_the_lists(self):
        sha = launcher.sha256(b"a")
        for names, files in (
            (["server.py", "server/x.py"], {"server.py": sha}),
            (["server.py"], {"server.py": sha, "server/x.py": sha}),
            (["../server.py"], {"server.py": sha}),
            (["server.py"], {"server.py": "0" * 64}),
            (["server.py", "server.py"], {"server.py": sha}),
        ):
            with tempfile.TemporaryDirectory() as t, self.subTest(names):
                z = Path(t) / "a.zip"
                with zipfile.ZipFile(z, "w") as f:
                    for n in names:
                        with warnings.catch_warnings(action="ignore"):  # the same name twice
                            f.writestr(zipfile.ZipInfo(n), b"a")
                into = Path(t) / "in" / "to"
                into.mkdir(parents=True)
                with self.assertRaises(launcher.UpdateError):
                    launcher.unpack(z, files, into)
                self.assertFalse((into.parent / "server.py").exists())


class ReleaseFilesTest(unittest.TestCase):
    def test_somebody_decided_about_the_runtime(self):
        d = json.loads(make_release.RUNTIME.read_text())
        self.assertEqual(
            d["files"], make_release.runtime_files(),
            "\nThe image changed (Dockerfile, docker-entrypoint.sh or launcher.py). Does the app's code now need an image made after this change?\n"
            'Then raise "runtime" in launcher/runtime.json. Or can the app do without it, but a server that runs is worse off? Then raise "fix" '
            "(docs/version-names.md). Either way: python3 tools/make_release.py --runtime-files",
        )  # fmt: skip

    @unittest.skipUnless(shutil.which("git") and (ROOT / ".git").exists(), "needs the repository")
    def test_the_apps_own_files_make_a_release(self):
        with tempfile.TemporaryDirectory() as t:
            out = Path(t) / "out"
            files = make_release.app_files()
            make_release.make(files, "9.9.9", out, 1)  # every name is one the launcher takes
            first = (out / "release.json").read_bytes()
            make_release.make(files, "9.9.9", out, 1)
            self.assertEqual((out / "release.json").read_bytes(), first, "the same files give the same release")
            self.assertIn("static/index.html", files)
            self.assertLess((out / "wax-player-9.9.9.zip").stat().st_size, launcher.MAX_ZIP / 4)

    @unittest.skipUnless(shutil.which("openssl"), "needs openssl")
    def test_the_last_large_change_is_carried_along(self):
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            key, keys = make_key(t, "key"), t / "keys"
            keys.mkdir()
            subprocess.run(["openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")], check=True, capture_output=True)
            before = None
            for version, kind, since in (
                ("0.11.0", "normal", "0.11.0"),  # the first one with a kind
                ("0.11.1", "normal", "0.11.0"),
                ("0.12.0", "manual", "0.12.0"),
                ("0.12.1", "urgent", "0.12.0"),  # a small fix does not bring the large change by itself
                ("0.13.0", "normal", "0.12.0"),
            ):
                with self.subTest(version=version):
                    said = make_release.large_change(version, kind, before, keys)
                    self.assertEqual(said, since)
                    out = t / version
                    make_release.make(app(), version, out, 1, kind == "urgent", said)
                    make_release.sign(out, key)
                    d = launcher.read_list((out / "release.json").read_bytes())
                    self.assertEqual((d["urgent"], d["manual_since"]), (kind == "urgent", since))
                    make_release.check(out, version, keys, 1)
                    before = out
            with self.assertRaisesRegex(SystemExit, "not later"):
                make_release.large_change("0.12.9", "normal", before, keys)
            (before / "release.json").write_bytes((before / "release.json").read_bytes() + b" ")
            with self.assertRaisesRegex(SystemExit, "signature"):
                make_release.large_change("0.13.1", "normal", before, keys)
            # 0.10.1 and before say nothing: the next one counts as a large change
            old = t / "old"
            make_release.make(app(), "0.10.1", old, 1)
            d = json.loads((old / "release.json").read_text())
            del d["urgent"], d["manual_since"]
            (old / "release.json").write_text(json.dumps(d))
            make_release.sign(old, key)
            self.assertEqual(make_release.large_change("0.10.2", "normal", old, keys), "0.10.2")

    def test_the_way_back_is_named_by_the_first_release_of_a_new_image_and_carried_along(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(make_release.versions.BASES, {1: "2026.1", 2: "2027.1", 3: "2027.2"}, clear=True):
            before, wanted = None, None
            for version, runtime, wanted in (
                ("27.5.0", 1, None),
                ("27.6.0", 1, None),
                ("27.7.0", 2, {"version": "27.6.0", "base": "2026.1"}),
                ("27.7.1", 2, {"version": "27.6.0", "base": "2026.1"}),
                ("27.8.0", 3, {"version": "27.7.1", "base": "2027.1"}),
            ):
                with self.subTest(version=version):
                    out = Path(tmp) / version
                    make_release.make(app(), version, out, runtime, back=make_release.way_back(before, runtime))
                    d = launcher.read_list((out / "release.json").read_bytes())  # the launcher of every image takes it as it did
                    self.assertEqual((d.get("way_back"), d["version"], d["runtime"]), (wanted, version, runtime))
                    before = out


if __name__ == "__main__":
    unittest.main()
