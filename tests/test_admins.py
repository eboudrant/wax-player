"""Admins and their PIN (server/admins.py): nothing is closed without one; with one, a change needs an admin's profile on a device that knows
the PIN, whatever the client; what everybody may do is a list; the file, the wait after wrong ones, and the way back from a forgotten PIN."""

import contextlib
import http.server
import io
import json
import re
import stat
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from server import admins, config, database, door, profiles
from server.handler import Handler

ROOT = Path(__file__).resolve().parent.parent
HANDLER = (ROOT / "server" / "handler.py").read_text(encoding="utf-8")
# what is an admin's: refused to everybody else
CLOSED = """/api/libraries/add /api/libraries/remove /api/setup/finish /api/settings/scan_check /api/settings/queue_mode /api/renderers/max_volume
/api/renderers/idle_sleep /api/renderers/levelling /api/renderers/meters /api/history/limit /api/calibration/start /api/calibration/tap
/api/calibration/finish /api/calibration/save /api/devicetest/start /api/devicetest/answer /api/devicetest/later /api/backup/settings
/api/backup/now /api/backup/link /api/backup/restore /api/backup/drive/client /api/backup/drive/connect /api/backup/drive/disconnect /api/discogs/token
/api/discogs/forget /api/update /api/update/back /api/update/check /api/update/settings /api/update/auto /api/update/auto/not
/api/library/remove /api/library/remove/plan /api/library/remove/batch /api/library/remove/batch/plan /api/library/trash/empty /api/profiles
/api/profiles/main /api/profiles/order /api/profiles/abc/remove
/api/outside/address /api/outside/client /api/outside/switch /api/outside/people /api/outside/people/remove
/api/outside/browsers/remove /api/outside/idle/remove /api/outside/check /api/outside/invite
/api/outside/device /api/settings/podcasts /api/settings/small_stream /api/settings/jam""".split()
OPEN = """/api/player/play /api/player/volume /api/player/queue/add /api/browser/sync /api/browser/select /api/browser/bye /api/history/12/play
/api/like /api/outbox /api/scan /api/albums/3/tags /api/albums/3/details /api/albums/3/info/refresh /api/albums/3/cover /api/albums/3/cover/reset
/api/albums/3/cover/upload /api/albums/3/titles
/api/albums/3/titles/find /api/sets /api/sets/refuse /api/sets/allow /api/renderers/search /api/renderers/select /api/renderers/power
/api/renderers/volume_again /api/settings/theme /api/admin/unlock /api/admin/lock /api/admin/pin /api/outside/reserve /api/outside/prove
/api/playlists /api/playlists/0123456789abcdef/add /api/podcasts/look /api/podcasts/add /api/podcasts/check /api/podcasts/1/remove
/api/podcasts/1/restore /api/podcasts/episodes/100000000001 /api/podcasts/bookmark
/api/jam/start /api/jam/name /api/jam/code /api/jam/close /api/jam/away /api/jam/skip /api/jam/end""".split()


class ListTest(unittest.TestCase):
    def test_what_everybody_may_do(self):
        for path in OPEN:
            self.assertTrue(admins.anyone(path), path)
        for path in [*CLOSED, "/api/something/new", "/api/player", "/api/like/x"]:
            self.assertFalse(admins.anyone(path), path)

    def test_each_change_the_handler_knows_is_in_one_of_the_lists(self):
        post = HANDLER[HANDLER.index("    def _post(self):") :]
        named = {p for p in re.findall(r'"(/api/[a-z_/]+[a-z])"', post)} - {"/api/profiles", "/api/sets", "/api/jam"}
        self.assertEqual(sorted(named - set(CLOSED) - set(OPEN)), [])

    def test_the_page_says_who_asks(self):
        """Without it a request is the first profile's, which may be no admin."""
        silent = []
        for f in sorted((ROOT / "static" / "js").glob("*.js")):
            for call in re.split(r"\bfetch\(", f.read_text(encoding="utf-8"))[1:]:
                asks = re.match(r"[^;]*(?:;|$)", call)[0]
                path = re.match(r"['`](/api/[^'`?$]*)", asks)
                guarded = "'POST'" in asks and not (path and admins.anyone(path[1]))
                if (guarded or (path and admins.ADMIN_READS.fullmatch(path[1]))) and "waxHeaders(" not in asks:
                    silent.append(f"{f.name}: fetch({asks[:60]}")
        self.assertEqual(silent, [])


class AdminsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        for p in (mock.patch.object(config, "DATA_DIR", self.root), mock.patch.object(Handler, "log_request", lambda *a: None)):
            p.start()
            self.addCleanup(p.stop)
        database.connect(self.root / "library.db", self.root / "user.db")
        admins._wrong, admins._until = {False: 0, True: 0}, {False: 0.0, True: 0.0}
        self.sam = profiles.add("Sam")
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.httpd.server_port}"

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        database.conn().close()
        database._conn = None
        profiles._known, profiles._admins = {profiles.MAIN}, {profiles.MAIN}
        admins._wrong, admins._until = {False: 0, True: 0}, {False: 0.0, True: 0.0}
        self.tmp.cleanup()

    def ask(self, path, body=None, **headers):
        """(status, answer, headers); `body` makes it a change. headers: profile, token, cookie."""
        sent = {"X-Wax-Profile": headers.get("profile", ""), "X-Wax-Admin": headers.get("token", ""), "Cookie": headers.get("cookie", "")}
        sent |= {"X-Forwarded-For": headers["via"]} if "via" in headers else {}
        data = None if body is None else json.dumps(body).encode()
        r = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json", **{k: v for k, v in sent.items() if v}})
        try:
            with urllib.request.urlopen(r) as a:
                return a.status, json.loads(a.read()), a.headers
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.loads(e.read()), e.headers

    def pin(self, pin="4821", **more):
        status, answer, _ = self.ask("/api/admin/pin", {"pin": pin, "token": True, **more})
        self.assertEqual(status, 200, answer)
        return answer["token"]

    def test_without_a_pin_everybody_can_do_everything(self):
        self.assertEqual(self.ask("/api/history/limit", {"mb": 10}, profile=self.sam)[0], 200)
        self.assertEqual(self.ask("/api/backup", profile=self.sam)[0], 200)
        self.assertEqual(self.ask("/api/status")[1]["admin"], {"pin": False, "device": False, "may": True, "four_digits": False})

    def test_a_pin_set_or_taken_away_is_counted(self):
        """For the open connections (server/news.py)."""
        n = admins.changes
        self.pin()
        self.assertEqual(admins.changes, n + 1)
        with self.assertRaises(admins.AdminError):
            admins.remove_pin("0000")
        self.assertEqual(admins.changes, n + 1)
        admins.remove_pin("4821")
        self.assertEqual(admins.changes, n + 2)

    def test_with_one_only_an_admin_on_a_device_that_knows_it(self):
        token = self.pin()
        for path in CLOSED:
            status, answer, _ = self.ask(path, {})
            self.assertEqual((status, answer.get("admin")), (403, True), path)
        for path in ("/api/fs", "/api/backup", "/api/backup/", "/api/backup/download/x.zip", "/api/discogs"):
            self.assertEqual(self.ask(path)[0], 403, path)
        self.assertEqual(self.ask("/api/outside")[0], 403)
        self.assertEqual(self.ask("/api/history/limit", {"mb": 10}, token=token)[0], 200)
        self.assertEqual(self.ask("/api/history/limit", {"mb": 10}, token=token, profile=self.sam)[0], 403)  # the device knows it, Sam is no admin
        self.assertEqual(self.ask("/api/history/limit", {"mb": 10}, token="made-up")[0], 403)
        self.assertEqual(self.ask("/api/settings/theme", {"theme": "blue-glow"}, profile=self.sam)[0], 200)
        self.assertEqual(self.ask("/api/status", token=token)[1]["admin"], {"pin": True, "device": True, "may": True, "four_digits": True})
        self.assertEqual(self.ask("/api/status", token=token, profile=self.sam)[1]["admin"], {"pin": True, "device": True, "may": False, "four_digits": True})

    def test_a_browser_keeps_a_backup_with_a_link_of_the_admin(self):
        token = self.pin()
        made = self.ask("/api/backup/now", {}, token=token)[1]["backups"][0]["name"]
        self.assertEqual(self.ask("/api/backup/link", {"name": made}, token=token, profile=self.sam)[0], 403)
        self.assertEqual(self.ask("/api/backup/link", {"name": "../user.db"}, token=token)[0], 404)
        link = self.ask("/api/backup/link", {"name": made}, token=token)[1]["link"]

        def kept(path, **headers):
            with urllib.request.urlopen(urllib.request.Request(self.base + path, headers=headers)) as a:
                return a.read()[:2]

        self.assertEqual([kept(link), kept(link)], [b"PK", b"PK"])  # some browsers ask twice
        plain, key = link.split("?key=")
        self.assertEqual(self.ask(plain)[0], 403)
        self.assertEqual(self.ask(f"{plain}?key=x{key}")[0], 403)
        self.assertEqual(self.ask(f"/api/backup?key={key}")[0], 403, "it opens this file alone")
        with self.assertRaises(urllib.error.HTTPError) as far:
            kept(link, **{"Cf-Ray": "x"})
        self.assertEqual(far.exception.code, 403, "and never from elsewhere than home")
        far.exception.close()
        with mock.patch.object(admins.time, "monotonic", return_value=admins.time.monotonic() + admins.LINK_SECONDS + 1):
            self.assertEqual(self.ask(link)[0], 403, "nor later")
        said = io.StringIO()
        with contextlib.redirect_stdout(said), mock.patch.object(Path, "read_bytes", side_effect=PermissionError("no")):
            self.assertEqual(self.ask(link)[0], 500)
        self.assertIn("key=...", said.getvalue())
        self.assertNotIn(link.split("key=")[1], said.getvalue())
        line = mock.Mock(path=link, command="GET", spec=["path", "command"])
        self.assertNotIn(link.split("key=")[1], Handler._said_path(line))
        self.pin("1357", current="4821")
        self.assertEqual(self.ask(link)[0], 403, "nor with another PIN")

    def test_the_page_has_its_token_in_a_cookie_it_cannot_read(self):
        self.pin()
        status, answer, headers = self.ask("/api/admin/unlock", {"pin": "4821"})
        self.assertEqual((status, answer), (200, {"admin": {"pin": True, "device": True, "may": True, "four_digits": True}}))
        cookie = headers["Set-Cookie"]
        for part in ("HttpOnly", "SameSite=Strict", "Path=/"):
            self.assertIn(part, cookie)
        kept = cookie.split(";")[0]
        for other in ("other=1", 'prefs={"a":1}', "a=hello world", "a[b]=1", "flag", 'a=x"y', "version=2"):  # another program's, on this machine
            self.assertEqual(self.ask("/api/backup", cookie=f"{other}; {kept}")[0], 200, other)
        _, answer, headers = self.ask("/api/admin/lock", {}, cookie=kept)
        self.assertEqual(answer, {"admin": {"pin": True, "device": False, "may": False, "four_digits": True}})
        self.assertIn("Max-Age=0", headers["Set-Cookie"])
        self.assertEqual(self.ask("/api/backup", cookie=kept)[0], 403)  # also for who kept a copy

    def test_another_admin(self):
        token = self.pin()
        self.assertEqual(self.ask(f"/api/profiles/{self.sam}", {"admin": True}, profile=self.sam, token=token)[0], 403)
        _, answer, _ = self.ask(f"/api/profiles/{self.sam}", {"admin": True}, token=token)
        self.assertEqual([p["admin"] for p in answer["profiles"]], [True, True])
        self.assertEqual(self.ask("/api/history/limit", {"mb": 10}, profile=self.sam, token=token)[0], 200)
        self.assertEqual(self.ask("/api/profiles/main", {"admin": False}, token=token)[0], 200)
        self.assertEqual(self.ask("/api/history/limit", {"mb": 10}, token=token)[0], 403)  # the first one no longer is
        self.assertEqual(self.ask(f"/api/profiles/{self.sam}", {"admin": False}, profile=self.sam, token=token)[0], 409)  # one always stays
        self.assertEqual(self.ask("/api/backup/download/none.zip", token=token)[0], 403)
        self.assertEqual(self.ask(f"/api/backup/download/none.zip?profile={self.sam}", token=token)[0], 404)  # a link of the page has no headers
        self.ask("/api/profiles/main", {"admin": True}, profile=self.sam, token=token)
        self.assertEqual(self.ask(f"/api/profiles/{self.sam}", {"admin": "yes"}, token=token)[0], 400)
        self.ask(f"/api/profiles/{self.sam}", {"admin": False}, token=token)
        self.assertFalse(profiles.is_admin(self.sam))
        kim = self.ask("/api/profiles", {"name": "Kim", "admin": True}, token=token)[1]["made"]
        self.assertTrue(profiles.is_admin(kim))
        self.ask(f"/api/profiles/{kim}/remove", {}, token=token)
        self.assertFalse(profiles.is_admin(kim))

    def test_the_first_profile_hands_it_over_before_there_is_a_pin(self):
        self.assertEqual(self.ask("/api/profiles/main", {"admin": False})[0], 409)  # the only one
        self.assertEqual(self.ask(f"/api/profiles/{self.sam}", {"admin": True})[0], 200)
        self.assertEqual([p["admin"] for p in self.ask("/api/profiles/main", {"admin": False})[1]["profiles"]], [False, True])
        self.assertEqual(self.ask(f"/api/profiles/{self.sam}/remove", {})[0], 409)  # the only one, with nothing in it yet
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "4821"})[0], 403)
        for _ in range(2):  # a start changes nothing of it
            profiles.setup(database.conn())
            self.assertEqual([profiles.is_admin("main"), profiles.is_admin(self.sam)], [False, True])
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "4821"}, profile=self.sam)[0], 200)
        # none at all, in a file changed by hand: the first one again
        database.conn().execute("UPDATE u.profiles SET can_edit = 0")
        profiles.setup(database.conn())
        self.assertEqual([profiles.is_admin("main"), profiles.is_admin(self.sam)], [True, False])

    def test_another_pin_asks_every_other_device_again(self):
        first = self.pin()
        other = self.ask("/api/admin/unlock", {"pin": "4821", "token": True})[1]["token"]
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "9998"}, token=first)[0], 403)  # the one now is needed, also here
        second = self.pin("123456", current="4821")
        for old in (first, other):
            self.assertEqual(self.ask("/api/backup", token=old)[0], 403)
        self.assertEqual(self.ask("/api/backup", token=second)[0], 200)

    def test_who_may_set_or_remove_one(self):
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "4821"}, profile=self.sam)[0], 403)
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "4821"}, via="8.8.8.8")[0], 403)
        for bad in ("123", "12a4", "1" * 13, 4821, None, "١٢٣٤"):
            self.assertEqual(self.ask("/api/admin/pin", {"pin": bad})[0], 400, bad)
        self.assertFalse(admins.locked())
        self.pin()
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "", "current": "0000"})[0], 403)
        self.assertEqual(
            self.ask("/api/admin/pin", {"pin": "", "current": "4821"})[1], {"admin": {"pin": False, "device": False, "may": True, "four_digits": False}}
        )
        self.assertFalse((self.root / "admin.json").exists())

    def four(self, **headers):
        return self.ask("/api/status", **headers)[1]["admin"].get("four_digits", "not said")

    def test_whether_it_has_4_digits_is_said_at_home_and_no_more(self):
        said = json.loads((ROOT / "shared/cases/admin-pin.json").read_text(encoding="utf-8"))
        f, now = self.root / "admin.json", None
        for pin, four in said["taken"]:
            status, answer, _ = self.ask("/api/admin/pin", {"pin": pin, "current": now})
            self.assertEqual((status, answer.get("admin", {}).get("four_digits")), (200, four), pin)
            self.assertIs(self.four(), four, pin)
            self.assertIs(self.ask("/api/profiles")[1]["admin"]["four_digits"], four)
            self.assertEqual(set(json.loads(f.read_text())), {"salt", "pin", "four_digits", "devices"})  # not the length
            now = pin
        self.assertEqual(self.four(via="8.8.8.8"), "not said")
        self.assertNotIn("four_digits", self.ask("/api/profiles", via="8.8.8.8")[1]["admin"])
        token = self.ask("/api/admin/unlock", {"pin": now, "token": True})[1]["token"]
        status, answer, _ = self.ask(f"/api/profiles/{self.sam}", {"name": "Sam"}, via="8.8.8.8", token=token)
        self.assertEqual((status, "four_digits" in answer["admin"]), (200, False))
        self.assertNotIn("four_digits", self.ask("/api/admin/unlock", {"pin": now}, via="8.8.8.8")[1]["admin"])
        self.assertNotIn("four_digits", door.NOBODY)

    def test_a_file_from_before_learns_it_from_the_right_pin(self):
        token, f = self.pin("4821"), self.root / "admin.json"
        old = json.loads(f.read_text())
        del old["four_digits"]
        f.write_text(json.dumps(old))
        self.assertIs(self.four(), False)
        self.assertEqual(self.ask("/api/backup", token=token)[0], 200)
        for wrong in ("0000", "48210", ""):
            status, answer, _ = self.ask("/api/admin/unlock", {"pin": wrong})
            self.assertEqual((status, set(answer)), (403, {"error", "wait"}))
            self.assertEqual(json.loads(f.read_text()), old, "a wrong one notes nothing")
        self.assertIs(self.ask("/api/admin/unlock", {"pin": "4821"})[1]["admin"]["four_digits"], True)
        self.assertIs(self.four(), True)
        self.assertEqual(self.ask("/api/backup", token=token)[0], 200)
        for lie in (False, "yes", None):  # a file that says something else is put right, also by the PIN typed outside
            f.write_text(json.dumps({**old, "four_digits": lie}))
            self.assertIs(self.four(), False)
            self.assertEqual(self.ask("/api/admin/unlock", {"pin": "4821"}, via="8.8.8.8")[0], 200)
            self.assertIs(self.four(), True)

    def test_an_easy_new_one_is_refused_and_costs_no_try(self):
        said = json.loads((ROOT / "shared/cases/admin-pin.json").read_text(encoding="utf-8"))
        for easy in said["easy"]:
            self.assertEqual(self.ask("/api/admin/pin", {"pin": easy})[:2], (400, {"error": said["says"], "wait": 0}), easy)
        for none in said["none"][1:]:  # "" removes it
            self.assertEqual(self.ask("/api/admin/pin", {"pin": none})[0], 400, none)
        self.assertFalse(admins.locked())
        self.pin()
        for current in ("4821", "0000"):  # nothing is said of the one now
            for _ in range(admins.FREE_TRIES + 1):
                self.assertEqual(self.ask("/api/admin/pin", {"pin": "1111", "current": current})[:2], (400, {"error": said["says"], "wait": 0}))
        self.assertEqual(admins._wrong, {False: 0, True: 0})
        self.assertEqual(self.ask("/api/admin/unlock", {"pin": "4821"})[0], 200)

    def test_an_easy_one_in_use_goes_on_working(self):
        with mock.patch.object(admins, "_easy", return_value=False):
            token = self.pin("1234")
        self.assertEqual(self.ask("/api/admin/unlock", {"pin": "1234"})[0], 200)
        self.assertEqual(self.ask("/api/backup", token=token)[0], 200)
        self.assertEqual(self.ask("/api/admin/pin", {"pin": "4821", "current": "1234"})[0], 200)

    def test_wrong_ones_from_outside_make_nobody_wait_at_home(self):
        self.pin()
        for _ in range(admins.FREE_TRIES):
            status = self.ask("/api/admin/unlock", {"pin": "0000"}, via="8.8.8.8")[0]
        self.assertEqual(status, 429)
        self.assertEqual(self.ask("/api/admin/unlock", {"pin": "4821"}, via="8.8.8.8")[0], 429)
        self.assertEqual(self.ask("/api/admin/unlock", {"pin": "4821"})[0], 200)

    def test_too_many_wrong_ones_mean_a_wait(self):
        token = self.pin()
        now = [1000.0]
        with mock.patch.object(admins.time, "monotonic", lambda: now[0]):
            for _ in range(admins.FREE_TRIES - 1):
                self.assertEqual(self.ask("/api/admin/unlock", {"pin": "0000"})[0], 403)
            status, answer, headers = self.ask("/api/admin/unlock", {"pin": "0000"})
            self.assertEqual((status, answer["wait"], headers["Retry-After"]), (429, 30, "30"))
            self.assertEqual(self.ask("/api/admin/unlock", {"pin": "4821"})[0], 429)  # the right one waits too
            self.assertEqual(self.ask("/api/backup", token=token)[0], 200)  # a device that knows it does not
            now[0] += 31
            self.assertEqual(self.ask("/api/admin/unlock", {"pin": "0000"})[1]["wait"], 60)  # longer each time
            now[0] += 61
            self.assertEqual(self.ask("/api/admin/unlock", {"pin": "4821"})[0], 200)
            self.assertEqual(self.ask("/api/admin/unlock", {"pin": "0000"})[0], 403)  # and from the start again

    def test_the_file_holds_neither_and_deleting_it_is_the_way_back(self):
        token = self.pin()
        f = self.root / "admin.json"
        self.assertEqual(stat.S_IMODE(f.stat().st_mode), 0o600)
        self.assertNotIn(token, f.read_text())
        f.write_text("{")
        self.assertEqual(self.ask("/api/backup", token=token)[0], 403)  # not readable: closed
        self.assertIn("admin.json", self.ask("/api/admin/unlock", {"pin": "4821"})[1]["error"])
        f.unlink()
        self.assertEqual(self.ask("/api/backup")[0], 200)

    def test_only_so_many_devices_are_kept(self):
        with mock.patch.object(admins, "MOST_DEVICES", 3):
            self.pin()
            for _ in range(5):
                admins.unlock("4821")
            self.assertEqual(len(admins._load()["devices"]), 3)

    def test_the_first_launch_is_not_for_who_cannot_finish_it(self):
        self.assertTrue(self.ask("/api/setup")[1]["needed"])
        token = self.pin()
        self.assertFalse(self.ask("/api/setup")[1]["needed"])
        self.assertTrue(self.ask("/api/setup", token=token)[1]["needed"])

    def test_a_client_reads_why_a_setting_cannot_be_changed(self):
        self.pin()
        offs = {s["off"] for page in self.ask("/api/settings")[1]["pages"] for g in page["groups"] for s in g["settings"]}
        self.assertEqual(offs, {admins.REFUSED})


class PinFileTest(unittest.TestCase):
    """The file with the PIN and what asks it, without a server."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for p in (
            mock.patch.object(config, "DATA_DIR", self.root),
            mock.patch.object(admins, "_read", (None, {})),
            mock.patch.object(admins, "_wrong", {False: 0, True: 0}),
            mock.patch.object(admins, "_until", {False: 0.0, True: 0.0}),
            mock.patch.object(admins, "_links", {}),
            mock.patch.object(profiles, "is_admin", return_value=True),
            mock.patch("server.signin.without_a_pin"),
            mock.patch("server.signin.is_switched_on", return_value=False),
        ):
            p.start()
            self.addCleanup(p.stop)

    def refused(self, call, *a):
        with self.assertRaises(admins.AdminError) as e:
            call(*a)
        return e.exception.status, str(e.exception)

    def test_a_file_that_cannot_be_looked_at_keeps_the_settings_closed(self):
        with mock.patch.object(Path, "stat", side_effect=PermissionError("no")):
            self.assertEqual(admins._load(), {"broken": True})
            self.assertFalse(admins.may({}))

    def test_a_file_with_other_things_in_it_is_broken(self):
        (self.root / "admin.json").write_text('{"salt": "00", "pin": "00", "devices": []}')
        self.assertEqual(admins._load(), {"broken": True})

    def test_a_file_taken_away_while_it_is_read_is_no_pin(self):
        (self.root / "admin.json").write_text("{}")
        with mock.patch.object(Path, "read_text", side_effect=FileNotFoundError):
            self.assertEqual(admins._load(), {})

    def test_without_a_pin_there_is_nothing_to_unlock_or_remove(self):
        self.assertEqual(self.refused(admins.unlock, "4821"), (409, "there is no PIN"))
        self.assertEqual(self.refused(admins.remove_pin, "4821"), (409, "there is no PIN"))

    def test_a_python_without_openssl_keeps_and_looks_at_no_pin(self):
        token = admins.set_pin("4821")
        with mock.patch.object(admins, "CAN", False):
            self.assertEqual(self.refused(admins.set_pin, "5930"), (409, admins.NO_WAY))
            self.assertEqual(self.refused(admins.unlock, "4821"), (409, admins.NO_WAY))
            self.assertFalse(admins.known_device({admins.HEADER: token}))
        self.assertTrue(admins.known_device({admins.HEADER: token}))

    def test_a_long_wait_is_said_in_minutes(self):
        admins.set_pin("4821")
        self.assertEqual(admins._words(89), "89 seconds")
        self.assertEqual(admins._words(90), "2 minutes")
        with mock.patch.object(admins, "FIRST_WAIT", 600), mock.patch.object(admins, "FREE_TRIES", 1):
            self.assertEqual(self.refused(admins.unlock, "0000"), (429, "this is not the PIN: try again in 10 minutes"))

    def test_no_first_pin_while_the_door_outside_cannot_be_turned_off(self):
        with mock.patch("server.signin.without_a_pin", side_effect=OSError("disk full")):
            status, said = self.refused(admins.set_pin, "4821")
        self.assertEqual(status, 500)
        self.assertIn("disk full", said)
        self.assertFalse(admins.locked())

    def test_the_pin_stays_while_the_door_outside_is_open(self):
        admins.set_pin("4821")
        with mock.patch("server.signin.is_switched_on", return_value=True):
            self.assertEqual(self.refused(admins.remove_pin, "4821")[0], 409)
        self.assertTrue(admins.locked())
        admins.remove_pin("4821")
        self.assertFalse(admins.locked())

    def test_a_link_that_ran_out_is_forgotten(self):
        with mock.patch.object(admins.time, "monotonic", return_value=1000.0):
            old = admins.link("/api/backup/a").split("key=")[1]
        with mock.patch.object(admins.time, "monotonic", return_value=1000.0 + admins.LINK_SECONDS):
            self.assertFalse(admins.opens("/api/backup/a", old))
            new = admins.link("/api/backup/b").split("key=")[1]
            self.assertEqual(len(admins._links), 1)
            self.assertTrue(admins.opens("/api/backup/b", new))
            self.assertFalse(admins.opens("/api/backup/a", new), "a key opens its own path only")
            self.assertFalse(admins.opens("/api/backup/b", ""))

    def test_forgetting_an_unknown_device_changes_nothing(self):
        token = admins.set_pin("4821")
        before = (self.root / "admin.json").read_bytes()
        admins.forget({admins.HEADER: "someone else"})
        self.assertEqual((self.root / "admin.json").read_bytes(), before)
        admins.forget({admins.HEADER: token})
        self.assertFalse(admins.known_device({admins.HEADER: token}))


if __name__ == "__main__":
    unittest.main()
