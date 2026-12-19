"""New versions (server/updates.py) against a pretend GitHub on localhost: the check, offline, the switch, the cache and the ETag,
bad tags; what is asked of the launcher (LAN only, confirmed, only the latest, newer, or the version before) and what it answers."""

import http.server
import json
import os
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from server import backup, config, launch, renderers, updates
from server.handler import Handler


class FakeGitHub(http.server.BaseHTTPRequestHandler):
    d = None  # the state, set per test

    def log_message(self, *a):
        pass

    def do_GET(self):
        d = self.d
        d["asked"].append({"path": self.path, "agent": self.headers.get("User-Agent"), "etag": self.headers.get("If-None-Match"),
                           "headers": sorted(self.headers.keys())})  # fmt: skip
        if self.path.startswith("/dl/"):
            f = d["files"].get(self.path)
            return self._send(200 if f is not None else 404, f or {})
        if d.get("status"):
            return self._send(d["status"], {"message": "no"})
        if self.headers.get("If-None-Match") == '"e1"' and d["release"].get("tag_name") == "v0.9.5":
            self.send_response(304)
            self.end_headers()
            return None
        return self._send(200, d["release"], etag='"e1"')

    def _send(self, status, body, etag=""):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        if etag:
            self.send_header("ETag", etag)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


RELEASE = {"tag_name": "v0.9.5", "published_at": "2026-12-20T10:00:00Z", "html_url": "https://example.com/elsewhere", "body": "<script>"}


class UpdatesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fake = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeGitHub)
        cls.app = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        for s in (cls.fake, cls.app):
            threading.Thread(target=s.serve_forever, daemon=True).start()
        cls.base = f"http://127.0.0.1:{cls.app.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        for s in (cls.fake, cls.app):
            s.shutdown()
            s.server_close()

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        for target, name, value in (
            (config, "DATA_DIR", self.root),
            (config, "METADATA_ONLINE", True),
            (config, "VERSION", "0.9.4"),
            (renderers, "SETTINGS_FILE", self.root / "settings.json"),
            (updates, "API", f"http://127.0.0.1:{self.fake.server_address[1]}"),
            (updates, "DOWNLOADS", f"http://127.0.0.1:{self.fake.server_address[1]}/dl"),
            (updates, "_last_force", 0.0),
            (updates, "_asked", None),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        for k in [k for k in os.environ if k == "UPDATE_CHECK" or k.startswith("WAX_LAUNCHER_")]:
            del os.environ[k]
        self.d = FakeGitHub.d = {"asked": [], "release": dict(RELEASE), "files": {"/dl/v0.9.5/release.json": {"runtime": 1}}}

    def api(self, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json", **(headers or {})})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def launcher(self, off="", **state):
        """A pretend launcher: its pipe, and its answers."""
        if not hasattr(self, "pipe"):
            self.pipe, w = os.pipe()
            os.set_blocking(self.pipe, False)
            self.addCleanup(os.close, self.pipe)
            self.addCleanup(os.close, w)
            os.environ.update(WAX_LAUNCHER_FD=str(w), WAX_LAUNCHER_STATE=str(self.root / "state.json"), WAX_LAUNCHER_RUNTIME="1")
        os.environ["WAX_LAUNCHER_OFF"] = off
        self.state = {"image": "0.9.4", "current": "0.9.4", "previous": "", "trial": None, "step": None, "skipped": {}, "result": None, **state}
        (self.root / "state.json").write_text(json.dumps(self.state))

    def told(self) -> bytes:
        try:
            return os.read(self.pipe, 1000)
        except BlockingIOError:
            return b""

    # ── versions ──

    def test_versions_are_three_numbers_compared_as_numbers(self):
        self.assertEqual(updates.parse("v0.9.4"), (0, 9, 4))
        for bad in ("dev", "main-3a818a6", "latest", "0.9", "0.9.4.1", "0.9.4; rm -rf /", " 0.9.4", "1234.0.0", None, 5):
            self.assertIsNone(updates.parse(bad), bad)
        self.assertTrue(updates.newer("0.10.0", "0.9.9"))
        self.assertFalse(updates.newer("0.9.4", "0.9.4"))
        self.assertFalse(updates.newer("0.9.5", "dev"))

    # ── the check ──

    def test_the_check_sends_nothing_about_the_owner_and_keeps_only_the_tag(self):
        d = updates.check()
        self.assertEqual((d["latest"], d["error"]), ("0.9.5", ""))
        asked = self.d["asked"][0]
        self.assertEqual(asked["path"], "/repos/eboudrant/wax-player/releases/latest")
        self.assertEqual(asked["agent"], "wax-player")
        self.assertNotIn("Authorization", asked["headers"])
        self.assertNotIn("Cookie", asked["headers"])
        s = updates.public()
        self.assertTrue(s["newer"])
        self.assertEqual(s["url"], "https://github.com/eboudrant/wax-player/releases/tag/v0.9.5")  # made here, never html_url
        self.assertNotIn("example.com", json.dumps(s))
        self.assertNotIn("<script>", json.dumps(s))
        self.assertGreater(s["published"], 0)

    def test_once_a_day_with_the_etag_and_kept_across_a_restart(self):
        updates.check()
        updates.check()
        self.assertEqual(len(self.d["asked"]), 1)  # a day not passed yet
        cache = json.loads((self.root / "update-check.json").read_text())
        cache["checked"] -= updates.CHECK_EVERY + 1
        (self.root / "update-check.json").write_text(json.dumps(cache))
        d = updates.check()
        self.assertEqual(self.d["asked"][1]["etag"], '"e1"')
        self.assertEqual(d["latest"], "0.9.5")  # 304: what was known stays

    def test_a_start_on_a_later_version_asks_once_more(self):
        updates.check()
        with mock.patch.object(config, "VERSION", "0.10.0"), mock.patch.object(updates, "STARTED", time.time() + 0.1):  # a new image
            time.sleep(0.2)
            self.d["release"]["tag_name"] = "v0.10.0"
            updates.check()
            self.assertEqual((len(self.d["asked"]), updates.public()["latest"]), (2, "0.10.0"))
            self.d["release"]["tag_name"] = "v0.9.9"  # later than the latest one, still: not at every hour
            updates.check(force=True)
            updates.check()
            self.assertEqual(len(self.d["asked"]), 3)

    def test_offline_or_switched_off_never_asks(self):
        with mock.patch.object(config, "METADATA_ONLINE", False):
            updates.check(force=True)
            with self.assertRaisesRegex(updates.UpdateError, "offline"):
                updates.check_now()
            self.assertTrue(updates.public()["check"]["offline"])
        updates.set_switch(False)
        updates.check(force=True)
        self.assertEqual(self.d["asked"], [])
        self.assertFalse(updates.public()["check"]["on"])
        os.environ["UPDATE_CHECK"] = "0"
        with self.assertRaises(updates.UpdateError):
            updates.set_switch(True)
        self.assertTrue(updates.public()["check"]["locked"])
        updates.check(force=True)
        self.assertEqual(self.d["asked"], [])

    def test_a_failure_or_a_bad_tag_is_quiet_and_tried_again_later(self):
        self.d["status"] = 500
        d = updates.check()
        self.assertTrue(d["error"])
        self.assertFalse(updates.public()["newer"])
        updates.check()
        self.assertEqual(len(self.d["asked"]), 1)  # not before RETRY_ERROR
        del self.d["status"]
        for tag in ("latest", "v1.0", "v0.9.5\n", "v0.9.5; rm"):
            self.d["release"]["tag_name"] = tag
            self.assertTrue(updates.check(force=True)["error"], tag)
            self.assertEqual(updates.public()["latest"], "")

    def test_no_card_for_dev_or_main(self):
        updates.check()
        for v in ("dev", "main-3a818a6"):
            with mock.patch.object(config, "VERSION", v):
                s = updates.public()
                self.assertEqual((s["latest"], s["newer"], s["release"], s["can_update"]), ("0.9.5", False, False, False))

    def test_up_to_date(self):
        with mock.patch.object(config, "VERSION", "0.9.5"):
            updates.check()
            self.assertFalse(updates.public()["newer"])

    def test_endpoints(self):
        status, s = self.api("/api/update/check", {})
        self.assertEqual((status, s["latest"], s["local"]), (200, "0.9.5", True))
        status, s = self.api("/api/update/settings", {"check": False})
        self.assertFalse(s["check"]["on"])
        status, s = self.api("/api/update/check", {})
        self.assertEqual(status, 400)
        status, s = self.api("/api/update")
        self.assertEqual(status, 200)

    # ── what is asked of the launcher ──

    def test_the_button_needs_the_launcher(self):
        updates.check()
        self.assertFalse(updates.public()["can_update"])
        with self.assertRaisesRegex(updates.UpdateError, "cannot update itself"):
            updates.request_update("0.9.5", "0.9.5")
        for off in ("root", "no_key", "code_folder"):
            self.launcher(off=off)
            s = updates.public()
            self.assertEqual((s["can_update"], s["self_update"], s["can_go_back"]), (False, False, False), off)
            with self.assertRaisesRegex(updates.UpdateError, "cannot update itself"):
                updates.request_update("0.9.5", "0.9.5")
        self.launcher()
        s = updates.public()
        self.assertEqual((s["can_update"], s["self_update"], s["image"]), (True, True, "0.9.4"))
        self.assertEqual(self.told(), b"")

    def test_only_the_latest_newer_release_confirmed_with_its_number(self):
        self.launcher()
        updates.check()
        for version, confirm in (("0.9.5", ""), ("0.9.5", "yes"), ("0.9.3", "0.9.3"), ("0.9.6", "0.9.6"), ("latest", "latest"),
                                 ("0.9.5\nrm -rf /", "0.9.5\nrm -rf /"), ("v0.9.5", "v0.9.5")):  # fmt: skip
            with self.assertRaises(updates.UpdateError, msg=version):
                updates.request_update(version, confirm)
        for target, name, value in ((config, "VERSION", "main-3a818a6"), (config, "METADATA_ONLINE", False)):
            with mock.patch.object(target, name, value), self.assertRaises(updates.UpdateError):
                updates.request_update("0.9.5", "0.9.5")
        self.assertEqual(self.told(), b"")
        s = updates.request_update("0.9.5", "0.9.5")
        self.assertEqual(self.told(), b"update 0.9.5\n")  # the number, nothing else
        self.assertEqual((s["step"]["state"], s["step"]["to"], s["can_update"]), ("asked", "0.9.5", False))
        with self.assertRaisesRegex(updates.UpdateError, "already"):
            updates.request_update("0.9.5", "0.9.5")
        self.launcher(step={"state": "downloading", "to": "0.9.5", "at": time.time()})
        self.assertEqual(updates.public()["step"]["state"], "downloading")
        self.launcher(result={"outcome": "failed", "from": "0.9.4", "to": "0.9.5", "message": "cut short", "at": time.time(), "log": []})
        s = updates.public()
        self.assertEqual((s["step"], s["result"]["message"], s["can_update"]), (None, "cut short", True))

    def test_a_launcher_that_does_not_answer(self):
        self.launcher()
        updates.check()
        updates.request_update("0.9.5", "0.9.5")
        updates._asked["at"] -= updates.ASKED_SECONDS + 1
        self.assertIsNone(updates.public()["step"])
        with mock.patch.object(launch, "tell", return_value=False), self.assertRaisesRegex(updates.UpdateError, "does not answer"):
            updates.request_update("0.9.5", "0.9.5")
        self.assertIsNone(updates.public()["step"])

    def test_going_back(self):
        self.launcher()
        self.assertFalse(updates.public()["can_go_back"])
        self.launcher(previous="0.9.3")
        s = updates.public()
        self.assertEqual((s["can_go_back"], s["previous"]), (True, "0.9.3"))
        for version, confirm in (("0.9.2", "0.9.2"), ("0.9.3", ""), ("0.9.3; x", "0.9.3; x")):
            with self.assertRaises(updates.UpdateError):
                updates.request_back(version, confirm)
        self.launcher(previous="0.9.3", trial={"version": "0.9.4"})
        with self.assertRaisesRegex(updates.UpdateError, "already"):
            updates.request_back("0.9.3", "0.9.3")
        self.assertEqual(self.told(), b"")
        self.launcher(previous="0.9.3")
        updates.request_back("0.9.3", "0.9.3")
        self.assertEqual(self.told(), b"back 0.9.3\n")

    def test_a_release_that_needs_a_new_image(self):
        self.launcher()
        for answer, needs in (({"runtime": 1}, False), ({"runtime": 2}, True), (None, True), ({"runtime": "2"}, False)):
            (self.root / "update-check.json").unlink(missing_ok=True)
            self.d["files"]["/dl/v0.9.5/release.json"] = answer
            updates.check(force=True)
            s = updates.public()
            self.assertEqual((s["needs_image"], s["can_update"]), (needs, not needs), answer)
            if needs:
                with self.assertRaisesRegex(updates.UpdateError, "new image"):
                    updates.request_update("0.9.5", "0.9.5")
        self.assertEqual({a["agent"] for a in self.d["asked"]}, {"wax-player"})

    def test_the_release_file_is_asked_for_once_and_only_when_it_matters(self):
        updates.check(force=True)  # no launcher: nothing to decide
        self.launcher()
        with mock.patch.object(config, "VERSION", "0.9.5"):
            updates.check(force=True)  # up to date
        self.assertFalse([a for a in self.d["asked"] if a["path"].startswith("/dl/")])
        for _ in range(3):
            updates.check(force=True)
        self.assertEqual(len([a for a in self.d["asked"] if a["path"].startswith("/dl/")]), 1)

    def test_lan_only(self):
        self.launcher(previous="0.9.3")
        updates.check()
        outside = {"Cf-Connecting-Ip": "203.0.113.9"}
        for path, v in (("/api/update", "0.9.5"), ("/api/update/back", "0.9.3")):
            self.assertEqual(self.api(path, {"version": v, "confirm": v}, outside)[0], 403)
        self.assertEqual(self.told(), b"")
        self.assertFalse(self.api("/api/update", headers=outside)[1]["local"])
        status, s = self.api("/api/update", {"version": "0.9.5", "confirm": "0.9.5"})
        self.assertEqual((status, s["step"]["to"], self.told()), (200, "0.9.5", b"update 0.9.5\n"))

    def test_a_version_that_failed_or_was_left(self):
        updates.check()
        for why in ("failed", "left"):
            self.launcher(skipped={"0.9.5": why, "0.9.1": "failed"})
            s = updates.public()
            self.assertEqual((s["skipped"], s["newer"], s["can_update"]), (why, True, True))

    def test_answers_are_read_carefully(self):
        self.launcher()
        self.launcher(result={"from": "0.9.4", "to": "0.9.5; x", "outcome": "rolled_back", "message": "m" * 2000, "at": "soon", "log": ["a"] * 50 + [{"x": 1}]},
                      skipped=[], step="x", previous=5)  # fmt: skip
        s = updates.public()
        r = s["result"]
        self.assertEqual((r["from"], r["to"], r["outcome"], r["at"]), ("0.9.4", "", "rolled_back", 0.0))
        self.assertLessEqual(len(r["message"]), 400)
        self.assertEqual((len(r["log"]), s["step"], s["previous"]), (12, None, ""))
        for text in ("not json", "[]"):
            (self.root / "state.json").write_text(text)
            self.assertIsNone(updates.public()["result"])

    def test_the_old_task_can_be_deleted(self):
        d = self.root / "update-nas"
        d.mkdir()
        for ago, there in ((3600, True), (updates.OLD_TASK_HOURS * 3600 + 60, False)):
            (d / "agent.json").write_text(json.dumps({"script": 1, "seen": time.time() - ago}))
            self.assertEqual(updates.public()["old_task"], there)
        (d / "agent.json").write_text("[]")
        self.assertFalse(updates.public()["old_task"])

    def test_the_data_comes_from_a_newer_version(self):
        for mod, name, value in ((backup, "data_from", ""), (config, "BACKUP_DIR", self.root / "backups")):
            p = mock.patch.object(mod, name, value)
            p.start()
            self.addCleanup(p.stop)
        for last, said in (("0.9.3", ""), ("main-abc", ""), ("0.10.0", "0.10.0")):
            (self.root / backup.LAST_VERSION).write_text(last + "\n")
            backup.before_new_version()
            self.assertEqual(updates.public()["data_from"], said)


if __name__ == "__main__":
    unittest.main()
