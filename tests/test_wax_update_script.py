"""tools/wax-update.sh (the NAS's update task) with a pretend docker and curl on PATH: bad requests refused, the project's file
changed on its one line, going back when the new version does not answer, its own files written in a folder of its own."""

import json
import os
import shutil
import subprocess
import tempfile
import textwrap
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "tools" / "wax-update.sh"

COMPOSE = """\
services:
  wax-player:
    image: eboudrant/wax-player:0.9.4    # the version: an update changes this number
    container_name: wax-player
    network_mode: host
    environment:
      - HTTP_PORT=8790
    volumes:
      - /volume1/music:/music:ro
"""

DOCKER = r"""#!/bin/bash
# a pretend docker: what the script asks is written to $FAKE/calls
echo "$*" >> "$FAKE/calls"
case "$1" in
  inspect)
    case "$3" in
      *Mounts*) cat "$FAKE/data_source" ;;
      *Labels*) echo "wax-player" ;;
      *Env*) printf 'TZ=Europe/Paris\nHTTP_PORT=8790\n' ;;
    esac ;;
  pull) [ -e "$FAKE/pull_fails" ] && exit 1; exit 0 ;;
  compose)
    [ "$2" = version ] && exit 0
    file="$5"
    sed -nE 's/^ *image: *eboudrant\/wax-player:([0-9.]+).*/\1/p' "$file" > "$FAKE/running" ;;
esac
exit 0
"""

CURL = r"""#!/bin/bash
v="$(cat "$FAKE/running" 2>/dev/null)"
case "$*" in *127.0.0.1:8790/api/status*) ;; *) exit 7 ;; esac
[ -e "$FAKE/broken-$v" ] && exit 7
printf '{"tracks": 3, "version": "%s", "theme": "warm"}' "$v"
"""


@unittest.skipUnless(shutil.which("bash"), "needs bash")
class WaxUpdateScriptTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        t = Path(self.tmp.name)
        self.project, self.data, self.fake, self.bin = t / "project", t / "data", t / "fake", t / "bin"
        for d in (self.project, self.data, self.fake, self.bin):
            d.mkdir()
        (self.project / "docker-compose.yml").write_text(COMPOSE)
        (self.fake / "data_source").write_text(str(self.data))
        (self.fake / "running").write_text("0.9.4")
        for name, text in (("docker", DOCKER), ("curl", CURL)):
            (self.bin / name).write_text(text)
            (self.bin / name).chmod(0o755)
        self.lock = t / "lock"

    def run_script(self):
        env = {**os.environ, "PATH": f"{self.bin}:{os.environ['PATH']}", "FAKE": str(self.fake), "WAX_PROJECT_DIR": str(self.project),
               "WAX_LOCK": str(self.lock), "WAX_WAIT": "2", "WAX_POLL": "1"}  # fmt: skip
        r = subprocess.run(["bash", str(SCRIPT)], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr + self.log())
        self.assertFalse(self.lock.exists())
        return r

    def ask(self, text):
        (self.data / "update").mkdir(exist_ok=True)
        (self.data / "update" / "request").write_text(text)

    def nas(self, name):
        f = self.data / "update-nas" / name
        return json.loads(f.read_text()) if f.exists() else None

    def calls(self):
        f = self.fake / "calls"
        return f.read_text() if f.exists() else ""

    def log(self):
        f = self.project / "wax-update.log"
        return f.read_text() if f.exists() else ""

    def compose(self):
        return (self.project / "docker-compose.yml").read_text()

    # ── no request ──

    def test_says_it_is_there_once_a_day_and_does_nothing_else(self):
        self.run_script()
        agent = self.nas("agent.json")
        self.assertEqual(agent["script"], 1)
        self.assertNotIn("pull", self.calls())
        self.assertEqual(self.compose(), COMPOSE)
        mtime = (self.data / "update-nas" / "agent.json").stat().st_mtime_ns
        self.run_script()
        self.assertEqual((self.data / "update-nas" / "agent.json").stat().st_mtime_ns, mtime)  # not written every 5 minutes
        self.assertEqual(oct((self.data / "update-nas").stat().st_mode & 0o777), "0o755")

    # ── an update ──

    def test_an_update_changes_the_one_line_and_waits_for_the_new_version(self):
        self.ask("0.9.5\n")
        self.run_script()
        self.assertEqual(self.compose(), COMPOSE.replace("wax-player:0.9.4 ", "wax-player:0.9.5 "))
        self.assertEqual((self.project / "docker-compose.yml.before-0.9.5").read_text(), COMPOSE)
        calls = self.calls()
        self.assertIn("pull eboudrant/wax-player:0.9.5", calls)
        self.assertLess(calls.index("pull"), calls.index("up -d"))  # pulled before anything stops
        self.assertIn("compose -p wax-player -f", calls)
        r = self.nas("result.json")
        self.assertEqual((r["outcome"], r["from"], r["to"]), ("updated", "0.9.4", "0.9.5"))
        self.assertTrue(r["log"])
        self.assertIsNone(self.nas("status.json"))
        self.assertFalse((self.data / "update" / "request").exists())

    def test_a_failed_pull_changes_nothing(self):
        (self.fake / "pull_fails").touch()
        self.ask("0.9.5")
        self.run_script()
        self.assertEqual(self.compose(), COMPOSE)
        self.assertNotIn("up -d", self.calls())
        self.assertEqual(self.nas("result.json")["outcome"], "failed")

    def test_goes_back_when_the_new_version_does_not_answer(self):
        (self.fake / "broken-0.9.5").touch()
        self.ask("0.9.5")
        self.run_script()
        self.assertEqual(self.compose(), COMPOSE)
        self.assertEqual(self.calls().count("up -d"), 2)
        self.assertEqual((self.fake / "running").read_text().strip(), "0.9.4")
        r = self.nas("result.json")
        self.assertEqual((r["outcome"], r["from"], r["to"]), ("rolled_back", "0.9.4", "0.9.5"))
        self.assertIsNone(self.nas("status.json"))

    def test_says_so_when_neither_answers(self):
        (self.fake / "broken-0.9.5").touch()
        (self.fake / "broken-0.9.4").touch()
        self.ask("0.9.5")
        self.run_script()
        self.assertEqual(self.nas("result.json")["outcome"], "failed")
        self.assertEqual(self.compose(), COMPOSE)

    # ── what is refused ──

    def test_anything_but_a_newer_version_number_is_refused_and_never_echoed(self):
        for text in ("0.9.5; touch /tmp/x", "$(touch x)", "latest", "0.9", "0.9.3", "0.9.4", "v0.9.5", "9999.0.0", "A" * 5000, "\n0.9.5"):
            with self.subTest(text=text[:20]):
                self.ask(text)
                self.run_script()
                r = self.nas("result.json")
                self.assertEqual(r["outcome"], "refused")
                for word in ("touch", "AAAA", "$(", "latest", "v0.9.5"):
                    self.assertNotIn(word, json.dumps(r) + self.log())  # what was read is never written back
                self.assertFalse((self.data / "update" / "request").exists())
        self.assertNotIn("pull", self.calls())
        self.assertNotIn("up -d", self.calls())
        self.assertEqual(self.compose(), COMPOSE)

    def test_a_link_or_a_folder_is_not_a_request(self):
        secret = Path(self.tmp.name) / "secret"
        secret.write_text("0.9.5\n")
        (self.data / "update").mkdir()
        (self.data / "update" / "request").symlink_to(secret)
        self.run_script()
        self.assertEqual(self.nas("result.json")["outcome"], "refused")
        self.assertTrue(secret.exists())
        (self.data / "update" / "request").mkdir()
        self.run_script()
        self.assertNotIn("pull", self.calls())

    def test_a_project_without_a_pinned_number_is_refused(self):
        for image in ("eboudrant/wax-player:latest", "eboudrant/wax-player:main", "someone/else:0.9.4"):
            with self.subTest(image=image):
                (self.project / "docker-compose.yml").write_text(COMPOSE.replace("eboudrant/wax-player:0.9.4", image))
                self.ask("0.9.5")
                self.run_script()
                self.assertEqual(self.nas("result.json")["outcome"], "refused")
        self.assertNotIn("pull", self.calls())

    def test_its_folder_is_its_own(self):
        elsewhere = Path(self.tmp.name) / "elsewhere"
        elsewhere.mkdir()
        (self.data / "update-nas").symlink_to(elsewhere)
        self.ask("0.9.5")
        self.run_script()
        self.assertEqual(list(elsewhere.iterdir()), [])  # nothing written through the link
        self.assertFalse((self.data / "update-nas").is_symlink())
        self.assertEqual(self.nas("result.json")["outcome"], "updated")

    def test_one_at_a_time(self):
        self.lock.mkdir()
        self.ask("0.9.5")
        env = {**os.environ, "PATH": f"{self.bin}:{os.environ['PATH']}", "FAKE": str(self.fake), "WAX_PROJECT_DIR": str(self.project),
               "WAX_LOCK": str(self.lock)}  # fmt: skip
        subprocess.run(["bash", str(SCRIPT)], env=env, check=True, timeout=30)
        self.assertEqual(self.calls(), "")
        self.assertTrue((self.data / "update" / "request").exists())

    def test_compose_yaml_from_the_dsm_editor(self):
        (self.project / "docker-compose.yml").rename(self.project / "compose.yaml")
        self.ask("0.9.5")
        self.run_script()
        self.assertIn("eboudrant/wax-player:0.9.5", (self.project / "compose.yaml").read_text())

    def test_the_script_is_plain_bash(self):
        r = subprocess.run(["bash", "-n", str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertNotIn("eval", SCRIPT.read_text())
        self.assertIn(textwrap.dedent('IMAGE_REPO="eboudrant/wax-player"'), SCRIPT.read_text())


if __name__ == "__main__":
    unittest.main()
