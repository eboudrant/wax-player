"""New versions (server/updates.py) against a pretend GitHub on localhost: the check, offline, the switch, the cache and the ETag,
bad tags; the request to the NAS's task (LAN only, confirmed, only the latest, newer, with the task there)."""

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

from server import config, renderers, updates
from server.handler import Handler


class FakeGitHub(http.server.BaseHTTPRequestHandler):
    d = None  # the state, set per test

    def log_message(self, *a):
        pass

    def do_GET(self):
        d = self.d
        d["asked"].append({"path": self.path, "agent": self.headers.get("User-Agent"), "etag": self.headers.get("If-None-Match"),
                           "headers": sorted(self.headers.keys())})  # fmt: skip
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
            (updates, "_last_force", 0.0),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop("UPDATE_CHECK", None)
        self.d = FakeGitHub.d = {"asked": [], "release": dict(RELEASE)}

    def api(self, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json", **(headers or {})})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def seen(self, ago=60, script=updates.SCRIPT_VERSION):
        d = self.root / "update-nas"
        d.mkdir(exist_ok=True)
        (d / "agent.json").write_text(json.dumps({"script": script, "seen": time.time() - ago}))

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

    # ── the request to the NAS's task ──

    def test_the_button_needs_the_task(self):
        updates.check()
        self.assertFalse(updates.public()["can_update"])
        with self.assertRaisesRegex(updates.UpdateError, "not set up"):
            updates.request_update("0.9.5", "0.9.5")
        self.seen(ago=(updates.TASK_SEEN_HOURS + 1) * 3600)
        self.assertFalse(updates.public()["task"]["present"])
        self.seen(script=0)
        t = updates.public()["task"]
        self.assertEqual((t["present"], t["outdated"]), (True, True))
        self.seen()
        self.assertTrue(updates.public()["can_update"])

    def test_only_the_latest_newer_release_confirmed_with_its_number(self):
        updates.check()
        self.seen()
        for version, confirm in (("0.9.5", ""), ("0.9.5", "yes"), ("0.9.3", "0.9.3"), ("0.9.6", "0.9.6"), ("latest", "latest"),
                                 ("0.9.5\nrm -rf /", "0.9.5\nrm -rf /"), ("v0.9.5", "v0.9.5")):  # fmt: skip
            with self.assertRaises(updates.UpdateError, msg=version):
                updates.request_update(version, confirm)
        self.assertFalse((self.root / "update" / "request").exists())
        with mock.patch.object(config, "VERSION", "dev"), self.assertRaises(updates.UpdateError):
            updates.request_update("0.9.5", "0.9.5")
        s = updates.request_update("0.9.5", "0.9.5")
        self.assertEqual((self.root / "update" / "request").read_text(), "0.9.5\n")  # the number, nothing else
        self.assertEqual(s["pending"]["version"], "0.9.5")
        self.assertFalse(s["can_update"])
        with self.assertRaisesRegex(updates.UpdateError, "already"):
            updates.request_update("0.9.5", "0.9.5")
        self.assertIsNone(updates.cancel()["pending"])

    def test_lan_only(self):
        updates.check()
        self.seen()
        status, s = self.api("/api/update", {"version": "0.9.5", "confirm": "0.9.5"}, {"Cf-Connecting-Ip": "203.0.113.9"})
        self.assertEqual(status, 403)
        self.assertFalse((self.root / "update" / "request").exists())
        status, s = self.api("/api/update", {"version": "0.9.5", "confirm": "0.9.5"})
        self.assertEqual((status, s["pending"]["version"]), (200, "0.9.5"))
        status, _ = self.api("/api/update/cancel", {}, {"Cf-Connecting-Ip": "203.0.113.9"})
        self.assertEqual(status, 403)

    def test_a_request_not_taken_is_dropped_and_said(self):
        updates.check()
        self.seen()
        updates.request_update("0.9.5", "0.9.5")
        f = self.root / "update" / "request"
        old = time.time() - updates.PICKUP_MINUTES * 60 - 5
        os.utime(f, (old, old))
        s = updates.public()
        self.assertIsNone(s["pending"])
        self.assertFalse(f.exists())
        self.assertEqual((s["result"]["outcome"], s["result"]["to"]), ("not_picked", "0.9.5"))

    def test_what_the_script_writes_is_read_carefully(self):
        d = self.root / "update-nas"
        d.mkdir()
        (d / "result.json").write_text(json.dumps({"from": "0.9.4", "to": "0.9.5; x", "outcome": "rolled_back", "message": "m" * 2000,
                                                   "at": "soon", "log": ["a"] * 50 + [{"x": 1}]}))  # fmt: skip
        r = updates.public()["result"]
        self.assertEqual((r["from"], r["to"], r["outcome"], r["at"]), ("0.9.4", "", "rolled_back", 0.0))
        self.assertLessEqual(len(r["message"]), 400)
        self.assertEqual(len(r["log"]), 12)
        (d / "status.json").write_text(json.dumps({"state": "pulling", "to": "0.9.5", "at": time.time()}))
        self.assertEqual(updates.public()["working"]["state"], "pulling")
        self.assertFalse(updates.public()["can_update"])
        (d / "agent.json").write_text("not json")
        self.assertFalse(updates.public()["task"]["present"])
        (d / "agent.json").unlink()
        (d / "agent.json").symlink_to(d / "status.json")
        self.assertFalse(updates.public()["task"]["present"])

    def test_the_script_and_the_server_speak_the_same_version(self):
        script = (Path(__file__).resolve().parent.parent / "tools" / "wax-update.sh").read_text()
        self.assertIn(f"WAX_UPDATE_SCRIPT={updates.SCRIPT_VERSION}\n", script)


if __name__ == "__main__":
    unittest.main()
