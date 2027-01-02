"""Google Drive backups against a pretend Google (OAuth device flow, Drive v3 files, resumable uploads), on localhost."""

import base64
import http.server
import io
import json
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from unittest import mock

from fake_services import Services, leads_to, reply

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
        gone.assert_called_once_with("i6")  # of those ahead the furthest
        self.connect()
        with mock.patch.object(gdrive, "upload", return_value={"id": "new"}), mock.patch.object(gdrive, "delete") as gone:
            with mock.patch.object(gdrive, "list_backups", lambda wait=0: listed):
                backup.save_settings(drive_on=True, local_on=False, drive_keep=5)
                backup.run()
        gone.assert_called_once_with("i6")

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

    def test_a_backup_from_the_drive_needs_room_and_may_be_as_large_as_google_says(self):
        listed = [{"id": "big", "name": "wax-player-backup-20260101-030000.zip", "size": 6_000_000_000}]
        for free, room in ((11_999_999_999, False), (12_000_000_000, True)):
            with (
                mock.patch.object(backup, "list_drive", return_value=(listed, "")),
                mock.patch.object(backup.shutil, "disk_usage", return_value=mock.Mock(free=free)),
                mock.patch.object(gdrive, "_api") as asked,
                mock.patch.object(backup, "restore", return_value="restored"),
            ):
                if room:
                    self.assertEqual(backup.restore_drive("big"), "restored")
                    self.assertEqual(asked.call_args.kwargs["most"], 6_000_000_000)
                else:
                    with self.assertRaisesRegex(backup.BackupError, r"not enough free space .* 12\.0 GB"):
                        backup.restore_drive("big")
                    asked.assert_not_called()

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


class AnswersTest(unittest.TestCase):
    """What Google may answer besides yes: each is said, and nothing that was kept is lost. The requests are mocked."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.data = Path(tmp.name)
        self.answers, self.asked = [], []
        for p in (
            mock.patch.object(config, "DATA_DIR", self.data),
            mock.patch.object(gdrive, "_request", self.request),
            mock.patch.dict(gdrive._pending, clear=True),
        ):
            p.start()
            self.addCleanup(p.stop)

    def request(self, method, url, data=None, headers=None, timeout=60):
        self.asked.append((method, url, data))
        answer = self.answers.pop(0)
        if isinstance(answer, Exception):
            raise answer
        status, body, h = answer if len(answer) == 3 else (*answer, {})
        return status, body if isinstance(body, bytes) else json.dumps(body).encode(), h

    def connected_as(self, **more):
        gdrive._save({"client_id": CLIENT, "client_secret": "s", "refresh_token": "r", "access_token": "a", "expires": time.time() + 900, **more})

    def refused(self, call, *a):
        with self.assertRaises(gdrive.DriveError) as e:
            call(*a)
        return e.exception.status, str(e.exception)

    def code(self, **more):
        gdrive._pending.update(user_code="U", verification_url="v", device_code="d", interval=0, expires=time.time() + 60, **more)

    def test_a_credentials_file_that_says_nothing_is_none(self):
        for text in ("[1]", "{"):
            (self.data / "google-drive.json").write_text(text)
            self.assertEqual(gdrive._load(), {})

    def test_a_file_that_cannot_be_read_is_never_written_over(self):
        f = self.data / "google-drive.json"
        kept = json.dumps({"client_id": CLIENT, "client_secret": "s", "refresh_token": "r", "access_token": "a", "expires": 1}).encode()
        other = "9-other.apps.googleusercontent.com"
        ways = (lambda: gdrive.set_client(other, "x"), gdrive.start_connect, gdrive.poll_once, gdrive.disconnect, gdrive._token, lambda: gdrive._folder())
        self.code()
        real = Path.read_text
        for what, content, trouble in (
            ("half a file", kept[:40], None),
            ("no object", b"[1]", None),
            ("a disk in trouble", kept, OSError(5, "Input/output error")),
        ):
            f.write_bytes(content)
            read = (lambda p, *a, _t=trouble, **k: (_ for _ in ()).throw(_t) if p == f else real(p, *a, **k)) if trouble else real
            with mock.patch.object(Path, "read_text", read), mock.patch.object(gdrive, "_form") as asked:
                for way in ways:
                    with self.subTest(what=what), self.assertRaisesRegex(gdrive.DriveError, "try again") as e:
                        way()
                    self.assertEqual((e.exception.status, f.read_bytes()), (503, content))
                asked.assert_not_called()
                self.assertFalse(gdrive.state()["connected"], "to show something it is as if there were none")
        f.unlink()
        f.mkdir()
        for way in ways:
            with self.assertRaises(gdrive.DriveError):
                way()
        self.assertTrue(f.is_dir())
        f.rmdir()
        gdrive.set_client(other, "x")  # no file at all is a beginning
        self.assertEqual(gdrive._load()["client_id"], other)

    def test_what_changed_while_google_answered_counts(self):
        for broken in (False, True):
            with self.subTest(broken=broken):
                (self.data / "google-drive.json").unlink(missing_ok=True)
                gdrive.set_client(CLIENT, "old")
                self.code()

                def answers(*_a, broken=broken, **_k):
                    gdrive.set_client(CLIENT, "new")
                    if broken:
                        (self.data / "google-drive.json").write_text("{")
                    return 200, {"refresh_token": "r", "access_token": "a"}

                with mock.patch.object(gdrive, "_form", answers):
                    self.assertTrue(gdrive.poll_once())
                d = gdrive._load()
                self.assertEqual((d["client_secret"], d["refresh_token"]), ("old" if broken else "new", "r"), "its one answer is kept either way")

    def test_away_from_home_a_client_that_is_half_set_is_not_configured(self):
        for kept, configured in (({}, False), ({"client_id": CLIENT}, False), ({"client_secret": "s"}, False)):
            gdrive._save(kept)
            self.assertEqual((gdrive.state(at_home=False)["configured"], gdrive.state()["configured"]), (configured, configured), kept)

    def test_an_error_that_the_code_already_has_is_not_replaced_when_it_runs_out(self):
        self.code(error="access was refused")
        gdrive._pending["expires"] = time.time() - 1
        self.assertEqual(gdrive.state()["pending"]["error"], "access was refused")
        with mock.patch.object(gdrive, "poll_once") as ask:
            gdrive._poll("d")
        ask.assert_not_called()

    def test_without_a_code_nothing_is_polled_and_drives_own_words_are_passed_on(self):
        with mock.patch.object(gdrive, "poll_once") as ask:
            gdrive._poll("d")
        ask.assert_not_called()
        self.connected_as()
        self.answers = [(403, {"error": {"message": "The quota is used up"}})]
        self.assertEqual(self.refused(gdrive.delete, "f"), (502, "Google Drive: The quota is used up"))

    def test_a_code_needs_googles_own_word_for_the_device_and_takes_its_address(self):
        gdrive.set_client(CLIENT, "s")
        self.answers = [(200, {"error": "no code"})]
        self.assertEqual(self.refused(gdrive.start_connect)[0], 502)
        for said, shown in (({"verification_uri": "u"}, "u"), ({}, "https://www.google.com/device"), ({"verification_url": "l"}, "l")):
            self.answers = [(200, {"device_code": "d", "user_code": "U", **said})]
            with mock.patch.object(gdrive.threading, "Thread"), mock.patch.object(gdrive, "_poll_thread", None):
                self.assertEqual(gdrive.start_connect()["pending"]["verification_url"], shown)

    def test_one_thread_for_each_code(self):
        gdrive.set_client(CLIENT, "s")
        self.answers = [(200, {"device_code": "one", "user_code": "U"}), (200, {"device_code": "two", "user_code": "V"})]
        with mock.patch.object(gdrive, "_poll") as poll:
            for code in ("one", "two"):
                gdrive.start_connect()
                gdrive._poll_thread.join()
                poll.assert_called_with(code)
        self.assertEqual(poll.call_count, 2)

    def test_a_yes_without_a_lasting_token_is_no_connection(self):
        gdrive.set_client(CLIENT, "s")
        self.code()
        self.answers = [(200, {"access_token": "a"})]
        self.assertTrue(gdrive.poll_once())
        self.assertEqual((gdrive.connected(), gdrive._pending["error"]), (False, "Google: 200"))

    def test_a_token_that_still_holds_is_not_asked_for_again(self):
        self.connected_as()
        self.assertEqual(gdrive._token(), "a")
        self.assertEqual(self.asked, [])
        for more in ({"access_token": ""}, {"expires": time.time() - 1}):
            self.connected_as(**more)
            self.answers = [(200, {"access_token": "new"})]
            self.assertEqual(gdrive._token(), "new", more)

    def test_an_answer_without_a_token_is_no_token(self):
        self.connected_as(expires=0)
        self.answers = [(200, {})]
        self.assertEqual(self.refused(gdrive._token), (502, "Google Drive: 200"))

    def test_a_folder_that_is_gone_without_a_body_is_looked_for_again(self):
        self.connected_as(folder_id="old")
        self.answers = [(404, b""), (200, {"files": [{"id": "new"}]})]
        self.assertEqual(gdrive._folder(check=True), "new")

    def test_the_same_client_keeps_its_tokens_and_another_one_does_not(self):
        self.connected_as()
        gdrive.set_client(CLIENT, "new secret")
        self.assertEqual((gdrive._load()["refresh_token"], gdrive._load()["client_secret"]), ("r", "new secret"))
        gdrive.set_client("other.apps.googleusercontent.com", "s")
        self.assertFalse(gdrive.connected())
        with self.assertRaises(ValueError):
            gdrive.set_client(CLIENT, "  ")

    def test_away_from_home_the_account_and_the_code_are_not_told(self):
        self.connected_as(email="owner@example.com")
        self.code()
        got = gdrive.state(at_home=False)
        self.assertEqual(got, {"configured": True, "client_id": "", "connected": True, "account": "", "pending": None})

    def test_a_code_that_ran_out_says_so(self):
        gdrive._pending.update(user_code="U", expires=time.time() - 1)
        self.assertEqual(gdrive.state()["pending"], {"error": "the code expired: connect again"})

    def test_no_code_without_a_client_or_when_google_says_no(self):
        self.assertEqual(self.refused(gdrive.start_connect)[0], 409)
        gdrive.set_client(CLIENT, "s")
        for body, said in (({"error_description": "bad client"}, "bad client"), ({"error": "invalid"}, "invalid"), (b"<html>", "400")):
            self.answers = [(400, body)]
            self.assertEqual(self.refused(gdrive.start_connect), (502, f"Google refused: {said}"))
        self.assertEqual(dict(gdrive._pending), {})

    def test_asking_for_the_token_waits_slows_down_and_gives_up(self):
        gdrive.set_client(CLIENT, "s")
        self.assertTrue(gdrive.poll_once(), "no code to ask about")
        self.assertEqual(self.asked, [])
        self.code()
        self.answers = [(428, {"error": "slow_down"})]
        self.assertFalse(gdrive.poll_once())
        self.assertEqual(gdrive._pending["interval"], 5)
        for error, said in (("expired_token", "the code expired: connect again"), ("odd", "Google: odd"), ("", "Google: 500")):
            self.answers = [(500, {"error": error})]
            self.assertTrue(gdrive.poll_once())
            self.assertEqual(gdrive._pending["error"], said)
        self.assertFalse(gdrive.connected())

    def test_a_sign_in_that_cannot_be_saved_or_ran_out_is_said(self):
        self.code()
        with mock.patch.object(gdrive, "poll_once", side_effect=OSError("disk full")):
            gdrive._poll("d")
        self.assertEqual(gdrive._pending["error"], "the sign-in could not be saved: disk full")
        gdrive._pending.clear()
        self.code()
        gdrive._pending["expires"] = time.time() - 1
        with mock.patch.object(gdrive, "poll_once") as ask:
            gdrive._poll("d")
        ask.assert_not_called()
        self.assertIn("expired", gdrive._pending["error"])

    def test_a_new_code_asked_for_while_waiting_ends_the_thread_of_the_one_before(self):
        self.code()
        with (
            mock.patch.object(gdrive.time, "sleep", lambda _: gdrive._pending.update(device_code="second")),
            mock.patch.object(gdrive, "poll_once", return_value=True) as ask,
        ):
            gdrive._poll("d")
        ask.assert_not_called()

    def test_disconnect_forgets_also_when_google_cannot_be_told(self):
        self.connected_as()
        self.answers = [gdrive.DriveError("no network")]
        before = gdrive.changes
        gdrive.disconnect()
        self.assertEqual((gdrive.connected(), gdrive.changes), (False, before + 1))
        gdrive.disconnect()
        self.assertEqual(len(self.asked), 1, "nothing to revoke the second time")

    def test_a_token_that_cannot_be_had_is_said(self):
        self.assertEqual(self.refused(gdrive._token), (409, "Google Drive is not connected"))
        self.connected_as(expires=0)
        for body, said in (({"error_description": "slow"}, "slow"), ({"error": "x"}, "x"), ({}, "503")):
            self.answers = [(503, body)]
            self.assertEqual(self.refused(gdrive._token), (502, f"Google Drive: {said}"))
        self.assertEqual(gdrive._load()["refresh_token"], "r")

    def test_what_drive_refuses_is_told_in_its_words_or_by_its_number(self):
        self.connected_as()
        self.answers = [(500, b"<html>")]
        self.assertEqual(self.refused(gdrive.delete, "f"), (502, "Google Drive: error 500"))
        self.answers = [(403, {"error": "quota"})]
        self.assertEqual(self.refused(gdrive.delete, "f"), (502, "Google Drive: error 403"))
        self.answers = [(404, {})]
        gdrive.delete("f")

    def test_an_upload_that_does_not_start_is_said_and_nothing_is_sent(self):
        self.connected_as(folder_id="F")
        self.answers = [(200, {"id": "F"}), (200, {})]
        self.assertEqual(self.refused(gdrive.upload, self.data / "a.zip"), (502, "Google Drive did not start the upload"))
        self.assertEqual([m for m, _, _ in self.asked], ["GET", "POST"])

    def test_the_folder_that_is_there_is_used_and_only_zips_are_listed(self):
        self.connected_as()
        self.answers = [(200, {"files": [{"id": "F9"}]}), (200, {"files": [{"name": "wax-player-1.zip"}, {"name": "wax-player-notes.txt"}]})]
        self.assertEqual(gdrive.list_backups(), [{"name": "wax-player-1.zip"}])
        self.assertEqual(gdrive._load()["folder_id"], "F9")


class RequestTest(unittest.TestCase):
    def test_a_refusal_without_headers_and_an_empty_answer_are_read(self):
        error = urllib.error.HTTPError("https://example.invalid/", 403, "no", None, io.BytesIO(b"why"))
        with Services(error):
            self.assertEqual(gdrive._request("GET", "https://example.invalid/"), (403, b"why", {}))
        with mock.patch.object(gdrive, "_request", return_value=(200, b"", {})):
            self.assertEqual(gdrive._form("https://example.invalid/", {}), (200, {}))

    def test_only_https_or_the_test_machine_is_asked(self):
        with Services() as s, self.assertRaisesRegex(gdrive.DriveError, "not an address that is asked"):
            gdrive._request("GET", "http://example.invalid/")
        self.assertEqual(s.asked, [])
        with Services(reply(200, b"x")) as s:
            self.assertEqual(gdrive._request("GET", "http://127.0.0.1:9/")[:2], (200, b"x"))

    def test_the_token_goes_to_no_other_address(self):
        for where in ("https://example.invalid/other", "https://elsewhere.invalid/"):
            with self.subTest(where=where), Services(leads_to(where), reply(200, b"{}")) as s:
                self.assertEqual(gdrive._request("GET", "https://example.invalid/", headers={"Authorization": "Bearer x"})[0], 302)
                self.assertEqual((s.asked, s.tokens), (["https://example.invalid/"], ["Bearer x"]))

    def test_a_line_that_breaks_is_said(self):
        with Services(OSError("cut")), self.assertRaisesRegex(gdrive.DriveError, "reached: cut"):
            gdrive._request("GET", "https://example.invalid/")

    def test_an_address_in_the_sign_in_that_cannot_be_read_is_empty(self):
        for token in ("", "a.!!!.c"):
            self.assertEqual(gdrive._email(token), "")


if __name__ == "__main__":
    unittest.main()
