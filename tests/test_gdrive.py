"""Google Drive backups against a pretend Google (OAuth device flow, Drive v3 files, resumable uploads), on localhost."""

import base64
import http.server
import json
import tempfile
import threading
import time
import unittest
import urllib.parse
from pathlib import Path
from unittest import mock

from server import backup, config, database, fetching, gdrive, renderers

CLIENT = "123-abc.apps.googleusercontent.com"


class FakeGoogle(http.server.BaseHTTPRequestHandler):
    """Just enough of oauth2.googleapis.com and the Drive API for wax-player's calls."""

    g = None  # the state, set per test

    def log_message(self, *a):
        pass

    def _send(self, status, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else b""
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _body(self):
        return self.rfile.read(int(self.headers.get("Content-Length") or 0))

    def _authorized(self):
        if self.headers.get("Authorization") != f"Bearer {self.g['access']}":
            self._send(401, {"error": {"message": "Invalid Credentials"}})
            return False
        return True

    def do_POST(self):
        g, url = self.g, urllib.parse.urlparse(self.path)
        raw = self._body()
        if url.path == "/oauth/device/code":
            form = dict(urllib.parse.parse_qsl(raw.decode()))
            g["scope"] = form["scope"]
            return self._send(
                200, {"device_code": "dev-1", "user_code": "WXYZ-ABCD", "verification_url": "https://www.google.com/device", "expires_in": 1800, "interval": 1}
            )
        if url.path == "/oauth/token":
            form = dict(urllib.parse.parse_qsl(raw.decode()))
            g["token_calls"].append(form["grant_type"])
            if form["grant_type"] == gdrive.DEVICE_GRANT:
                if g["pending"] > 0:
                    g["pending"] -= 1
                    return self._send(428, {"error": "authorization_pending"})
                if g.get("deny"):
                    return self._send(403, {"error": "access_denied"})
                payload = base64.urlsafe_b64encode(json.dumps({"email": "owner@example.com"}).encode()).decode().rstrip("=")
                return self._send(200, {"access_token": g["access"], "refresh_token": "refresh-1", "expires_in": 3599, "id_token": f"h.{payload}.s"})
            if form["grant_type"] == "refresh_token":
                if g.get("revoked"):
                    return self._send(400, {"error": "invalid_grant"})
                g["access"] = f"access-{len(g['token_calls'])}"
                return self._send(200, {"access_token": g["access"], "expires_in": 3599})
        if url.path == "/oauth/revoke":
            g["revoked"] = True
            return self._send(200, {})
        if not self._authorized():
            return None
        if url.path == "/drive/files":
            meta = json.loads(raw)
            g["folders"].append(meta["name"])
            g["gone"] = ""
            return self._send(200, {"id": f"folder-{len(g['folders'])}"})
        if url.path == "/upload/files":
            meta = json.loads(raw)
            g["session"] = meta
            port = self.server.server_address[1]
            return self._send(200, None, {"Location": f"http://127.0.0.1:{port}/upload/session/1"})
        return self._send(404, {"error": {"message": "not found"}})

    def do_PUT(self):
        g = self.g
        if not self._authorized():
            return None
        data = self._body()
        fid = f"file-{len(g['files']) + 1}"
        g["files"][fid] = {"id": fid, "name": g["session"]["name"], "parents": g["session"]["parents"], "data": data}
        return self._send(200, {"id": fid, "name": g["session"]["name"]})

    def do_GET(self):
        g, url = self.g, urllib.parse.urlparse(self.path)
        if not self._authorized():
            return None
        q = dict(urllib.parse.parse_qsl(url.query))
        if url.path == "/drive/files":
            if "mimeType" in q.get("q", ""):
                return self._send(200, {"files": [{"id": f"folder-{len(g['folders'])}"}] if g["folders"] and not g["gone"] else []})
            files = [{"id": f["id"], "name": f["name"], "size": str(len(f["data"]))} for f in g["files"].values()]
            return self._send(200, {"files": sorted(files, key=lambda f: f["name"], reverse=True)})
        fid = url.path.rsplit("/", 1)[-1]
        if fid == f"folder-{len(g['folders'])}" and g["gone"] != "deleted":
            return self._send(200, {"id": fid, "trashed": g["gone"] == "trashed"})
        if fid in g["files"] and q.get("alt") == "media":
            data = g["files"][fid]["data"]
            self.send_response(200)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return None
        return self._send(404, {"error": {"message": "File not found"}})

    def do_DELETE(self):
        if not self._authorized():
            return None
        self.g["files"].pop(urllib.parse.urlparse(self.path).path.rsplit("/", 1)[-1], None)
        self.send_response(204)
        self.end_headers()


class DriveTest(unittest.TestCase):
    apart = True  # each test stands alone: tools/run_tests.py deals them out

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.data = Path(self.tmp.name) / "data"
        self.data.mkdir()
        self.saved = (config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR, renderers.SETTINGS_FILE, gdrive.OAUTH, gdrive.DRIVE, gdrive.UPLOAD)
        config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR = self.data, self.data / "backups", self.data / "art"
        renderers.SETTINGS_FILE = self.data / "settings.json"
        config.ART_DIR.mkdir()
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', 'saved-on-drive', 1)")
        self.c.commit()
        FakeGoogle.g = self.g = {"access": "access-0", "pending": 1, "token_calls": [], "folders": [], "gone": "", "files": {}}
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeGoogle)
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{self.httpd.server_address[1]}"
        gdrive.OAUTH, gdrive.DRIVE, gdrive.UPLOAD = f"{base}/oauth", f"{base}/drive", f"{base}/upload"
        gdrive._pending.clear()
        backup._drive_cache.clear()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.c.close()
        database._conn = None
        gdrive._pending.clear()
        backup._drive_cache.clear()
        config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR, renderers.SETTINGS_FILE, gdrive.OAUTH, gdrive.DRIVE, gdrive.UPLOAD = self.saved
        self.tmp.cleanup()

    def connect(self):
        gdrive.set_client(CLIENT, "secret")
        gdrive.start_connect()
        self.until_connected()

    def until_connected(self):
        """The sign-in is saved, then the code is forgotten: done when both are."""
        for _ in range(50):
            if gdrive.connected() and not gdrive.state()["pending"]:
                return
            time.sleep(0.1)
        self.fail(f"not connected: {gdrive.state()}")

    def test_the_device_flow_connects_and_keeps_secrets_out_of_the_page(self):
        with self.assertRaises(ValueError):
            gdrive.set_client("not-a-client-id", "secret")
        gdrive.set_client(CLIENT, "secret")
        s = gdrive.state()
        self.assertEqual((s["configured"], s["connected"]), (True, False))
        gdrive.start_connect()
        self.assertEqual(gdrive.state()["pending"]["user_code"], "WXYZ-ABCD")
        self.assertIn("drive.file", self.g["scope"])
        self.assertNotIn("auth/drive ", self.g["scope"] + " ", "never the whole Drive")
        self.until_connected()
        s = gdrive.state()
        self.assertEqual((s["connected"], s["account"], s["pending"]), (True, "owner@example.com", None))
        self.assertNotIn("secret", json.dumps(s))
        self.assertNotIn("refresh-1", json.dumps(s))
        self.assertEqual(oct((self.data / "google-drive.json").stat().st_mode & 0o777), "0o600")

    def test_access_refused_on_the_google_page(self):
        self.g["deny"] = True
        self.g["pending"] = 0
        gdrive.set_client(CLIENT, "secret")
        gdrive.start_connect()
        self.assertTrue(gdrive.poll_once())
        self.assertIn("refused", gdrive.state()["pending"]["error"])
        self.assertFalse(gdrive.connected())

    def while_google_answers(self, meanwhile, to="/token"):
        real, done = gdrive._form, []

        def form(url, *rest):
            answer = real(url, *rest)
            if url.endswith(to) and not done:
                done.append(url)
                meanwhile()
            return answer

        return mock.patch.object(gdrive, "_form", form)

    def test_an_answer_that_is_not_wanted_any_more_is_dropped(self):
        other = f"other-{CLIENT}"

        def newer():
            gdrive._pending.update(device_code="dev-2", user_code="NEW-CODE")

        for name, meanwhile, pending in (
            ("disconnected", gdrive.disconnect, None),
            ("another client", lambda: gdrive.set_client(other, "secret"), None),
            ("a newer code", newer, "NEW-CODE"),
        ):
            for deny in (False, True):
                with self.subTest(name, deny=deny):
                    self.g.update(pending=0, deny=deny, revoked=False)
                    gdrive.set_client(CLIENT, "secret")
                    with mock.patch.object(gdrive, "_poll"):
                        gdrive.start_connect()
                    with self.while_google_answers(meanwhile):
                        self.assertTrue(gdrive.poll_once())
                    s = gdrive.state()
                    self.assertFalse(s["connected"])
                    self.assertEqual((s["pending"] or {}).get("user_code"), pending)
                    self.assertNotIn("error", s["pending"] or {}, "nothing of the old code is said at the new one")
                    self.assertEqual(self.g["revoked"], not deny, "Google is told that it is not wanted")

    def test_a_code_for_a_client_that_was_changed_meanwhile(self):
        gdrive.set_client(CLIENT, "secret")
        with self.while_google_answers(lambda: gdrive.set_client(f"other-{CLIENT}", "secret"), "/device/code"), self.assertRaises(gdrive.DriveError):
            gdrive.start_connect()
        self.assertIsNone(gdrive.state()["pending"])

    def test_backups_go_to_a_folder_of_their_own_and_the_last_ones_are_kept(self):
        self.connect()
        backup.save_settings(local_on=False, drive_on=True, drive_keep=5)
        for _ in range(7):
            backup.run()
            time.sleep(1.05)  # one name per second
        self.assertEqual(self.g["folders"], [gdrive.FOLDER_NAME], "one folder, made once")
        self.assertEqual(len(self.g["files"]), 5)
        self.assertTrue(all(f["parents"] == ["folder-1"] for f in self.g["files"].values()))
        self.assertFalse(config.BACKUP_DIR.exists() and any(config.BACKUP_DIR.iterdir()), "local off: nothing kept here")
        listed, error = backup.list_drive()
        self.assertEqual((len(listed), error), (5, ""))
        self.assertTrue(backup.status()["drive_last_ok"])

    def test_the_one_just_sent_stays_when_the_clock_is_behind(self):
        listed = [{"id": f"i{n}", "name": f"wax-player-backup-203001{n:02}-030000.zip"} for n in range(1, 7)]
        listed.append({"id": "new", "name": "wax-player-backup-20200101-030000.zip"})
        with mock.patch.object(gdrive, "list_backups", lambda wait=0: listed), mock.patch.object(gdrive, "delete") as gone:
            self.assertEqual(backup.prune_drive(5, spare=("new",)), 1)
        gone.assert_called_once_with("i1")
        self.connect()
        with mock.patch.object(gdrive, "upload", return_value={"id": "new"}), mock.patch.object(gdrive, "delete") as gone:
            with mock.patch.object(gdrive, "list_backups", lambda wait=0: listed):
                backup.save_settings(drive_on=True, local_on=False, drive_keep=5)
                backup.run()
        gone.assert_called_once_with("i1")

    def test_a_folder_trashed_or_deleted_on_the_drive_is_made_again(self):
        self.connect()
        backup.save_settings(local_on=False, drive_on=True)
        for n, gone in enumerate(("", "trashed", "deleted"), 1):
            self.g["gone"] = gone
            backup.run()
            self.assertEqual(list(self.g["files"].values())[-1]["parents"], [f"folder-{n}"], gone)
            time.sleep(1.05)  # one name per second
        self.assertEqual(len(self.g["folders"]), 3)

    def test_an_answer_that_makes_no_sense_is_reported(self):
        self.connect()
        backup.save_settings(local_on=True, drive_on=True)
        with mock.patch.object(gdrive, "upload", side_effect=KeyError("id")), self.assertRaises(backup.BackupError):
            backup.run()
        self.assertTrue(backup.status()["last_ok"], "the local one was made")
        self.assertTrue(backup.status()["drive_error"])

    def test_both_destinations_and_one_failing(self):
        self.connect()
        backup.save_settings(local_on=True, drive_on=True)
        r = backup.run()
        self.assertEqual(sorted(d["where"] for d in r["done"]), ["drive", "local"])
        self.g["revoked"] = True
        gdrive._save({**gdrive._load(), "expires": 0})  # the access token has expired: a refresh is refused
        with self.assertRaises(backup.BackupError) as e:
            backup.run()
        self.assertIn("connect again", str(e.exception))
        self.assertEqual(len(backup.list_local()), 2, "the local backup was still made")
        self.assertIn("connect again", backup.status()["drive_error"])

    def test_an_expired_access_token_is_refreshed(self):
        self.connect()
        gdrive._save({**gdrive._load(), "expires": 0})
        backup.save_settings(local_on=False, drive_on=True)
        backup.run()
        self.assertIn("refresh_token", self.g["token_calls"])
        self.assertEqual(len(self.g["files"]), 1)

    def test_restore_from_drive(self):
        self.connect()
        backup.save_settings(local_on=False, drive_on=True)
        backup.run()
        self.c.execute("DELETE FROM u.likes")
        self.c.commit()
        fid = backup.list_drive()[0][0]["id"]
        r = backup.restore_drive(fid, exit_after=None)
        self.assertTrue(r["safety"].startswith(backup.SAFETY_PREFIX))
        self.c.close()
        database._conn = None
        self.assertTrue(backup.apply_pending())
        self.c = database.connect(self.data / "library.db", self.data / "user.db")
        self.assertEqual([r[0] for r in self.c.execute("SELECT key FROM u.likes")], ["saved-on-drive"])
        with self.assertRaises(backup.BackupError):
            backup.restore_drive("no-such-file", exit_after=None)

    def test_a_large_backup_comes_back_whole(self):
        self.connect()
        data = b"0123456789" * 900_000
        self.assertGreater(len(data), fetching.MOST)
        self.g["files"]["big"] = {"id": "big", "name": "wax-player-backup-20300101-030000.zip", "parents": [], "data": data}
        there = self.data / "big.zip"
        self.assertEqual(gdrive.download("big", there, len(data)).read_bytes(), data)
        with self.assertRaisesRegex(gdrive.DriveError, "more than it should"):
            gdrive.download("big", there, len(data) - 1)
        with self.assertRaisesRegex(gdrive.DriveError, "File not found"):
            gdrive.download("gone", there)

    def test_tokens_are_never_in_a_backup_and_disconnect_forgets_them(self):
        self.connect()
        import zipfile

        with zipfile.ZipFile(backup.make_zip(config.BACKUP_DIR)) as z:
            self.assertNotIn("google-drive.json", z.namelist())
            self.assertFalse(any(b"refresh-1" in z.read(n) for n in z.namelist()))
        gdrive.disconnect()
        self.assertTrue(self.g["revoked"], "revoked at Google")
        self.assertFalse(gdrive.connected())
        self.assertTrue(gdrive.state()["configured"], "the client stays, to connect again")

    def test_a_hiccup_of_the_network_does_not_end_the_sign_in(self):
        gdrive.set_client(CLIENT, "secret")
        real, missed = gdrive._request, []

        def once(method, url, *a, **k):
            if url.endswith("/token") and not missed:
                missed.append(url)
                raise gdrive.DriveError("not reached")
            return real(method, url, *a, **k)

        with mock.patch.object(gdrive, "_request", once), mock.patch.object(gdrive.time, "sleep"):
            gdrive.start_connect()
            until = time.monotonic() + 10
            while not gdrive.connected() and time.monotonic() < until:
                threading.Event().wait(0.02)
        self.assertTrue(missed and gdrive.connected())


if __name__ == "__main__":
    unittest.main()
