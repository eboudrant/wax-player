"""New versions (server/updates.py) against a pretend GitHub on localhost: the check, offline, the switch, the cache and the ETag,
bad tags; what is asked of the launcher (LAN only, confirmed, only the latest, newer, or the version before) and what it answers."""

import concurrent.futures
import contextlib
import http.client
import http.server
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from fake_services import Services, reply

from server import autoupdate, backup, config, fetching, launch, renderers, updates, versions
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
            if f is None and self.path.endswith(".sig") and self.path[:-4] in d["files"]:
                f = b"not a signature"
            return self._send(200 if f is not None else 404, f or {})
        if d.get("status"):
            return self._send(d["status"], {"message": "no"})
        if self.headers.get("If-None-Match") == '"e1"' and d["release"].get("tag_name") == "v0.9.5":
            self.send_response(304)
            self.end_headers()
            return None
        return self._send(200, d["release"], etag='"e1"')

    def _send(self, status, body, etag=""):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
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
        self.d = FakeGitHub.d = {"asked": [], "release": dict(RELEASE), "files": {"/dl/v0.9.5/release.json": {"version": "0.9.5", "runtime": 1}}}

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

    def test_an_answer_cut_short_is_a_failed_check(self):
        """Not an OSError: it ended the thread, and the checks with it."""
        with mock.patch.object(fetching, "_open", side_effect=http.client.IncompleteRead(b"{")):
            self.assertTrue(updates.check(force=True)["error"])
            self.assertIsNone(updates.about("0.9.9"))

    def test_the_check_sends_nothing_about_the_owner_and_shows_only_the_tag(self):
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

    def age(self, seconds):
        f = self.root / "update-check.json"
        cache = json.loads(f.read_text())
        f.write_text(json.dumps({**cache, "checked": cache["checked"] - seconds}))

    def test_settings_opened_asks_at_most_every_ten_minutes(self):
        updates.check()
        self.assertEqual(self.api("/api/update/check", {"opened": True})[1]["latest"], "0.9.5")
        self.assertEqual(len(self.d["asked"]), 1, "just asked")
        self.age(9 * 60)
        self.api("/api/update/check", {"opened": True})
        self.assertEqual(len(self.d["asked"]), 1)
        self.age(2 * 60)
        self.d["release"]["tag_name"] = "v0.9.6"
        with concurrent.futures.ThreadPoolExecutor(5) as pool:  # several pages at once
            said = list(pool.map(lambda _: self.api("/api/update/check", {"opened": True}), range(5)))
        self.assertEqual({(code, s["latest"]) for code, s in said}, {(200, "0.9.6")})
        self.assertEqual(len(self.d["asked"]), 2, "one request for all of them")

    def test_settings_opened_after_a_failure_waits_too(self):
        with mock.patch.object(updates, "_ask", side_effect=OSError("no network")) as ask:
            for _ in range(3):
                self.assertEqual(self.api("/api/update/check", {"opened": True})[0], 200)
            self.assertEqual(ask.call_count, 1)
            self.age(11 * 60)
            self.api("/api/update/check", {"opened": True})
            self.assertEqual(ask.call_count, 2, "sooner than the 6 hours of the daily check")

    def test_settings_opened_with_the_check_off_asks_nothing(self):
        updates.set_switch(False)
        self.assertEqual(self.api("/api/update/check", {"opened": True})[0], 200, "no error: nobody pressed anything")
        with mock.patch.object(config, "METADATA_ONLINE", False):
            self.assertEqual(self.api("/api/update/check", {"opened": True})[0], 200)
        self.assertEqual(self.d["asked"], [])

    def test_the_notes_of_the_next_version(self):
        self.d["release"] = {"tag_name": "v99.1.0", "published_at": "2099-01-01T10:00:00Z",
                             "body": "<!-- wax-player 99.1.0 2099-01-01 -->\n\n### A <b>title</b>\nSome words.\n\n## What's Changed\n* a list\n"}  # fmt: skip
        updates.check()
        status, told = self.api("/api/update/notes")
        first = told["releases"][0]
        self.assertEqual((status, first["version"], first["name"], first["installed"]), (200, "99.1.0", "app-2099.1", False))
        self.assertEqual([(i["title"], i["text"]) for i in first["items"]], [("A <b>title</b>", "Some words.")])  # the page escapes it
        self.assertTrue(all(r["installed"] for r in told["releases"][1:]))
        self.d["release"]["body"] = "## What's Changed\n* a list\n"  # a release without notes of this kind
        updates.check(force=True)
        self.assertTrue(all(r["installed"] for r in self.api("/api/update/notes")[1]["releases"]))

    def test_notes_are_asked_for_again_by_a_version_that_did_not_keep_them(self):
        updates.check()
        cache = json.loads((self.root / "update-check.json").read_text())
        del cache["notes"]
        (self.root / "update-check.json").write_text(json.dumps(cache))
        updates.check(force=True)
        self.assertIsNone(self.d["asked"][1]["etag"], "304 would not bring the text")
        self.assertIn("notes", json.loads((self.root / "update-check.json").read_text()))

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
                self.assertEqual(s["needs_base"], (answer or {}).get("runtime", 0))
                with self.assertRaisesRegex(updates.UpdateError, "needs base-2" if answer else "needs a new image"):
                    updates.request_update("0.9.5", "0.9.5")
        self.assertEqual({a["agent"] for a in self.d["asked"]}, {"wax-player"})

    def test_the_base_is_the_latest_one(self):
        """By the count the latest release asks for, never by the app's version the image was built with."""
        self.launcher(image="0.9.1")
        with mock.patch.object(config, "VERSION", "0.9.5"):
            self.assertFalse(updates.public()["base_latest"], "never checked")
            updates.check(force=True)
            self.assertTrue(updates.public()["base_latest"], "the latest release runs on it")
        for answer, latest in (({"runtime": 1}, True), ({"runtime": 2}, False), (None, False), ({"runtime": "1"}, False), (b"cut sho", False)):
            (self.root / "update-check.json").unlink(missing_ok=True)
            self.d["files"]["/dl/v0.9.5/release.json"] = answer
            updates.check(force=True)
            self.assertEqual(updates.public()["base_latest"], latest, answer)

    def test_a_fix_of_the_base(self):
        """base-2026.1.1: the app's code knows it, the image says which one it has. App updates go on without it."""
        self.launcher()
        image = self.root / "image"
        image.mkdir()
        updates.check(force=True)
        with mock.patch.object(launch, "KEYS", image), mock.patch.dict(versions.BASES, {1: "2026.1.2"}):
            for has, number, missing in (
                ({}, "", True),
                ({"fix": 1}, ".1", True),
                ({"fix": "2"}, "", True),
                ({"fix": 2}, ".2", False),
                ({"fix": 3}, ".3", False),
            ):
                name, out = f"base-2026.1{number}", "base-2026.1.2" if missing else ""
                (image / "runtime.json").write_text(json.dumps({"runtime": 1, **has}))
                s = updates.public()
                self.assertEqual((s["base_name"], s["base_fix"], s["base_latest"]), (name, out, not out), has)
                self.assertEqual((s["can_update"], s["needs_image"]), (True, False))
            (image / "runtime.json").write_text('{"runtime": 1}')
            self.d["files"]["/dl/v0.9.5/release.json"] = {"runtime": 2}
            (self.root / "update-check.json").unlink()
            updates.check(force=True)
            s = updates.public()
            self.assertEqual((s["needs_base"], s["base_fix"]), (2, ""), "a new Base has the fix too: one thing to do")
        self.assertEqual(updates.public()["base_fix"], "", "no fix so far")

    def test_a_fix_of_the_base_holds_nothing_back(self):
        """The update button, the night and Go back, while a fix is out. And an app from before the fix, on the image that has it."""
        self.launcher(previous="0.9.3")
        updates.check(force=True)
        image = self.root / "image"
        image.mkdir()
        (image / "runtime.json").write_text('{"runtime": 1}')
        signed = {"runtime": 1, "signed": True, "urgent": False, "manual_since": "0.9.4"}
        with mock.patch.object(launch, "KEYS", image):
            with mock.patch.dict(versions.BASES, {1: "2026.1.1"}):
                s = updates.public()
                self.assertEqual((s["base_fix"], s["can_update"], s["can_go_back"]), ("base-2026.1.1", True, True))
                self.assertEqual(autoupdate.why_not(s, signed, {"not": ""}), "")
                updates.request_back("0.9.3", "0.9.3")
                self.assertEqual(self.told(), b"back 0.9.3\n")
                updates._asked = None
                updates.request_update("0.9.5", "0.9.5")
                self.assertEqual(self.told(), b"update 0.9.5\n")
            (image / "runtime.json").write_text('{"runtime": 1, "fix": 1}')
            s = updates.public()
            self.assertEqual((s["base_name"], s["base_fix"], s["base_latest"]), ("base-2026.1.1", "", True), "an app that does not know the fix")

    def test_nothing_is_said_of_the_base_without_a_check(self):
        updates.check(force=True)
        self.assertFalse(updates.public()["base_latest"], "no launcher: no Base")
        self.launcher()
        updates.check(force=True)
        self.assertTrue(updates.public()["base_latest"])
        with mock.patch.object(config, "METADATA_ONLINE", False):
            self.assertFalse(updates.public()["base_latest"], "offline")
        with mock.patch.dict(os.environ, UPDATE_CHECK="0"):
            self.assertFalse(updates.public()["base_latest"], "off for this server")
        renderers.save_settings(update_check=False)
        self.assertFalse(updates.public()["base_latest"], "switched off")

    def test_the_release_file_is_asked_for_once_and_only_when_it_matters(self):
        updates.check(force=True)  # no launcher: nothing to decide
        self.launcher()
        with mock.patch.object(config, "VERSION", "0.9.5"):
            updates.check(force=True)  # up to date
        self.assertFalse([a for a in self.d["asked"] if a["path"].startswith("/dl/")])
        for _ in range(3):
            updates.check(force=True)
        self.assertEqual([a["path"] for a in self.d["asked"] if a["path"].startswith("/dl/")], ["/dl/v0.9.5/release.json", "/dl/v0.9.5/release.json.sig"])

    def test_automatic_updates_are_set_from_the_local_network(self):
        self.launcher()
        updates.check()
        status, s = self.api("/api/update/auto", {"on": True, "time": "02:30"})
        self.assertEqual((status, s["auto"]["on"], s["auto"]["time"], s["auto"]["available"]), (200, True, "02:30", True))
        self.assertEqual((s["auto"]["why"], s["auto"]["next"]), ("large", 0.0))  # 0.9.5 does not say, signed, what it is
        for path, body in (("/api/update/auto", {"on": False}), ("/api/update/auto/not", {"version": "0.9.5"})):
            status, _ = self.api(path, body, {"CF-Connecting-IP": "203.0.113.9"})
            self.assertEqual(status, 403)
        self.assertEqual(self.api("/api/update/auto", {"time": "25:00"})[0], 400)
        self.assertEqual(self.api("/api/update/auto/not", {"version": "0.9.3"})[0], 409)
        status, s = self.api("/api/update/auto/not", {"version": "0.9.5"})
        self.assertEqual((status, s["auto"]["on"]), (200, True))
        status, s = self.api("/api/update/settings", {"check": False})
        self.assertEqual((s["auto"]["available"], s["auto"]["on"]), (False, True))
        self.assertEqual(self.told(), b"", "nothing was asked of the launcher")

    # ── the kind of release ──

    @unittest.skipUnless(shutil.which("openssl"), "needs openssl")
    def test_the_kind_counts_only_when_it_is_signed(self):
        self.launcher()
        key, keys = self.root / "key.pem", self.root / "keys"
        keys.mkdir()
        subprocess.run(["openssl", "genrsa", "-out", str(key), "2048"], check=True, capture_output=True)
        subprocess.run(["openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")], check=True, capture_output=True)

        def publish(signed=True, **fields):
            raw = json.dumps({"version": "0.9.5", "runtime": 1, **fields}).encode()
            (self.root / "raw").write_bytes(raw if signed else raw + b" ")
            subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key), "-out", str(self.root / "sig"), str(self.root / "raw")], check=True)
            self.d["files"] = {"/dl/v0.9.5/release.json": raw, "/dl/v0.9.5/release.json.sig": (self.root / "sig").read_bytes()}
            (self.root / "update-check.json").unlink(missing_ok=True)
            updates.check(force=True)
            return updates.about("0.9.5"), updates.public()

        with mock.patch.object(launch, "KEYS", keys):
            a, s = publish(urgent=True, manual_since="0.9.5")
            self.assertEqual((a["signed"], a["urgent"], a["manual_since"], s["large_change"]), (True, True, "0.9.5", "0.9.5"))
            a, s = publish(urgent=False, manual_since="0.9.4")  # this version has it already
            self.assertEqual((a["signed"], a["manual_since"], s["large_change"], s["can_update"]), (True, "0.9.4", "", True))
            a, s = publish(signed=False, urgent=True, manual_since="0.9.4")
            self.assertEqual(a, {"runtime": 1, "base": "", "signed": False, "urgent": False, "manual_since": ""})
            a, s = publish(version="0.9.4", urgent=True, manual_since="0.9.4")  # another release's file
            self.assertFalse(a["signed"] or a["urgent"] or a["manual_since"])
            a, s = publish(urgent="yes", manual_since="soon")
            self.assertEqual((a["signed"], a["urgent"], a["manual_since"], s["large_change"]), (True, False, "", ""))
            for said, name in (("2031.4", "base-2031.4"), ("<b>", "base-7"), (None, "base-7")):  # a Base this code does not know
                a, s = publish(runtime=7, base=said)
                self.assertEqual((s["needs_base"], s["needs_base_name"], s["base_name"]), (7, name, "base-2026.1"))
            self.assertEqual(publish(signed=False, runtime=7, base="2031.4")[1]["needs_base_name"], "base-7")
        with mock.patch.object(launch, "KEYS", self.root / "nothing"):
            self.assertFalse(publish(urgent=True)[0]["signed"])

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

    def test_the_names_people_read(self):
        """docs/version-names.md: the number for the launcher, the name for people."""
        self.d["release"]["tag_name"] = "v26.1.1"
        self.d["files"] = {"/dl/v26.1.1/release.json": {"version": "26.1.1", "runtime": 1}}
        self.launcher(
            previous="0.9.3", result={"from": "0.9.4", "to": "26.1.0", "outcome": "failed", "message": "The download of 26.1.0 was cut short.", "at": 1}
        )
        updates.check()
        s = updates.public()
        self.assertEqual((s["latest"], s["newer"], s["can_update"]), ("26.1.1", True, True))
        self.assertEqual(s["names"], {"26.1.1": "app-2026.1.1", "26.1.0": "app-2026.1"}, "0.9.4 and 0.9.3 stay as they are")
        self.assertEqual((s["result"]["to"], s["result"]["message"]), ("26.1.0", "The download of app-2026.1 was cut short."))
        self.assertTrue(s["url"].endswith("/tag/v26.1.1"))
        with self.assertRaises(updates.UpdateError):
            updates.request_update("app-2026.1.1", "app-2026.1.1")
        updates.request_update("26.1.1", "26.1.1")
        self.assertEqual(self.told(), b"update 26.1.1\n")

    def test_a_base_by_its_name(self):
        self.d["release"]["tag_name"] = "v26.2.0"
        self.d["files"] = {"/dl/v26.2.0/release.json": {"version": "26.2.0", "runtime": 2}}
        self.launcher()
        updates.check()
        with self.assertRaisesRegex(updates.UpdateError, r"^app-2026\.2 needs base-2$"):
            updates.request_update("26.2.0", "26.2.0")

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

    def test_a_check_later_than_now_was_made_with_a_wrong_clock(self):
        updates.check()
        with updates._lock:
            d = updates._cache()
            d["checked"] = time.time() + 400 * 86400
            updates._save_cache(d)
        asked = len(self.d["asked"])
        updates.check()
        self.assertGreater(len(self.d["asked"]), asked)


class UpdatesDecisionsTest(unittest.TestCase):
    """What is read of files and answers, one rule at a time."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.data = Path(tmp.name)
        for target, name, value in ((config, "DATA_DIR", self.data), (config, "METADATA_ONLINE", True), (updates, "_asked", None)):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)

    def test_a_cache_that_is_no_object_is_none(self):
        updates._cache_file().write_text("[1]")
        self.assertEqual(updates._cache(), {})

    def test_an_answer_of_github_that_is_empty_or_no_object_is_nothing(self):
        for raw in (b"", b"[1]"):
            with Services(reply(200, raw)):
                self.assertEqual(updates._ask(""), (200, {}, ""), raw)

    def test_a_release_without_a_text_has_empty_notes(self):
        with (
            mock.patch.object(updates, "enabled", return_value=True),
            mock.patch.object(updates, "_ask", return_value=(200, {"tag_name": "v1.0.0", "body": None}, "")),
            mock.patch.object(updates.launch, "present", return_value=False),
        ):
            self.assertEqual(updates.check(force=True)["notes"], "")

    def test_a_clock_set_back_does_not_keep_a_check_away(self):
        for last, asked in ((time.time() + 3600, 1), (time.time(), 0)):
            with (
                mock.patch.object(updates, "enabled", return_value=True),
                mock.patch.object(updates, "_last_force", last),
                mock.patch.object(updates, "check", return_value={}) as check,
            ):
                updates.check_now()
            self.assertEqual(check.call_count, asked)

    def test_only_a_number_is_a_time(self):
        self.assertEqual([updates._num(v) for v in (1, 2.5, True, "3", None)], [1.0, 2.5, 0.0, 0.0, 0.0])

    def test_what_was_asked_of_the_launcher_ends_with_its_answer_or_after_a_while(self):
        now = time.time()
        for at, result, waits in ((now, {"at": now - 10}, True), (now, {"at": now}, False), (now - updates.ASKED_SECONDS - 1, {}, False), (now, None, True)):
            with mock.patch.object(updates, "_asked", {"to": "1.0.0", "at": at}):
                self.assertEqual(updates._step({"result": result}) is not None, waits, (at - now, result))

    def test_the_old_task_is_a_small_file_of_its_own_that_was_seen_lately(self):
        folder = self.data / "update-nas"
        folder.mkdir()
        f = folder / "agent.json"
        self.assertFalse(updates._old_task())
        f.write_text(json.dumps({"seen": time.time()}))
        self.assertTrue(updates._old_task())
        f.write_text(json.dumps({"seen": time.time(), "x": "y" * 5000}))
        self.assertFalse(updates._old_task(), "too large")
        f.unlink()
        real = self.data / "elsewhere.json"
        real.write_text(json.dumps({"seen": time.time()}))
        f.symlink_to(real)
        self.assertFalse(updates._old_task(), "a link")


class UpdatesEdgesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        for p in (
            mock.patch.object(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"),
            mock.patch.object(config, "DATA_DIR", Path(tmp.name)),
            mock.patch.object(config, "METADATA_ONLINE", True),
        ):
            p.start()
            self.addCleanup(p.stop)

    def test_switching_the_check_on_looks_at_once(self):
        with mock.patch.object(updates, "locked", return_value=False), mock.patch.object(threading, "Thread") as thread:
            updates.set_switch(False)
            thread.assert_not_called()
            updates.set_switch(True)
        self.assertIs(thread.call_args.kwargs["target"], updates.check)
        thread.return_value.start.assert_called_once_with()

    def test_a_release_that_says_nothing_of_itself(self):
        gone = urllib.error.HTTPError("u", 404, "no", {}, None)
        with mock.patch.object(updates, "_download", side_effect=gone):
            self.assertEqual(updates.about("1.2.3"), {"runtime": 0, "base": "", "signed": False, "urgent": False, "manual_since": ""})
        for fails in (urllib.error.HTTPError("u", 500, "no", {}, None), OSError("cut")):
            with mock.patch.object(updates, "_download", side_effect=fails):
                self.assertIsNone(updates.about("1.2.3"), fails)
        for raw in (b'{"runtime": 0}', b'{"runtime": true}', b"nonsense", b"{}"):
            with mock.patch.object(updates, "_download", return_value=raw):
                self.assertIsNone(updates.about("1.2.3"), raw)

    def test_a_date_that_is_none_is_no_date(self):
        for bad in (None, 5, "yesterday"):
            self.assertEqual(updates._published(bad), 0.0, bad)
        self.assertEqual(updates._published("1970-01-01T00:01:00Z"), 60.0)

    def test_nothing_is_asked_while_the_check_is_off(self):
        updates._save_cache({"latest": "9.9.9"})
        renderers.save_settings(update_check=False)
        with mock.patch.object(updates, "_ask") as ask:
            self.assertEqual(updates.check(force=True)["latest"], "9.9.9")
        ask.assert_not_called()

    def test_the_thread_waits_looks_each_hour_and_outlives_a_bad_day(self):
        class Stop(BaseException):
            pass

        with mock.patch.object(threading, "Thread") as thread:
            updates.start_background()
        loop, slept, out = thread.call_args.kwargs["target"], [], io.StringIO()

        def sleep(s):
            slept.append(s)
            if len(slept) > 2:
                raise Stop

        with (
            mock.patch.object(updates.time, "sleep", sleep),
            mock.patch.object(updates, "check", side_effect=OSError("disk full")) as check,
            contextlib.redirect_stdout(out),
            self.assertRaises(Stop),
        ):
            loop()
        self.assertEqual((slept, check.call_count), ([updates.FIRST_DELAY, 3600, 3600], 2))
        self.assertIn("new versions: disk full", out.getvalue())


class PlaceTest(unittest.TestCase):
    def test_where_versions_come_from_is_what_the_launcher_goes_by(self):
        """The environment of the container, which both have: the launcher does not know data/.env."""
        usual, one, other = f"{updates.RELEASES}/download", "http://10.0.0.5", "http://10.0.0.6"
        for given, file, place in (("", "", usual), (one, "", one), ("", other, usual), (one, other, one)):
            with self.subTest(given=given, file=file), tempfile.TemporaryDirectory() as data:
                if file:
                    (Path(data) / ".env").write_text(f"WAX_RELEASES_URL={file}\n")
                env = {k: v for k, v in os.environ.items() if k != "WAX_RELEASES_URL"} | {"DATA_DIR": data} | ({"WAX_RELEASES_URL": given} if given else {})
                said = subprocess.run(
                    [sys.executable, "-c", "from server import updates; print(updates.DOWNLOADS)"],
                    cwd=Path(__file__).parent.parent,
                    env=env,
                    capture_output=True,
                    text=True,
                    timeout=30,
                )
                self.assertEqual(said.stdout.strip(), place, said.stderr)


if __name__ == "__main__":
    unittest.main()
