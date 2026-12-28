"""An invitation lets a device in at the port for outside, with a key of its own (server/invitation.py)."""

import hashlib
import hmac
import json
import re
import secrets
import socket
import sqlite3
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import admins, config, database, door, invitation, profiles, renderers, signin
from tests import test_outside

CASES = json.loads((Path(__file__).parent.parent / "shared/cases/invitation.json").read_text())


class TextTest(unittest.TestCase):
    def test_what_is_written_is_what_the_cases_say(self):
        for c in CASES["good"]:
            written = invitation.text(c["name"], c["secret"], c["home"] or "", c["server"] or "")
            before = "wax-player " + written.removeprefix("wax-player://invite/").replace("/", " ")  # versions before 26.26.0
            self.assertEqual(c["text"], written if "://" in c["text"] else before)
            self.assertTrue(invitation.is_secret(c["secret"]))
            self.assertTrue(signin.NAME.fullmatch(c["name"]))
            if c["home"]:
                host = c["home"].removesuffix(":80")
                self.assertEqual(invitation.home_address({"Host": host}), c["home"])

    @staticmethod
    def read(text: str):
        """As a device reads it: (name, secret, home, server), "newer" or "none"."""
        m = re.fullmatch(r"wax-player ([1-9][0-9]*) (.+)", text) or re.fullmatch(r"wax-player://invite/([1-9][0-9]*)/(.+)", text)
        if not m or len(text) > CASES["longest"]:
            return "none"
        if m[1] != "1":
            return "newer"
        p = m[2].split("/" if "://" in text else " ")
        if len(p) != 4 or not signin.NAME.fullmatch(p[0]) or not invitation.is_secret(p[1]):
            return "none"
        if p[2:] == ["-", "-"]:
            return p[0], p[1], None, None
        if p[2] == "-" or not re.fullmatch(r"(?!-$)[a-z0-9-]{1,64}", p[3]) or invitation.home_address({"Host": p[2]}) != p[2]:
            return "none"
        return tuple(p)

    def test_the_cases_read_as_a_device_reads_them(self):
        for c in CASES["good"]:
            self.assertEqual(self.read(c["text"]), (c["name"], c["secret"], c["home"], c["server"]))
        for text in CASES["newer"]:
            self.assertEqual(self.read(text), "newer")
        for c in CASES["none"]:
            self.assertEqual(self.read(c["text"]), "none", c)

    def test_what_a_secret_is(self):
        for bad in ("A" * 42, "A" * 44, "A" * 42 + "=", "A" * 42 + "+", "A" * 42 + "B", None, 5, "Ä" * 43, "A" * 43 + "\n"):
            self.assertFalse(invitation.is_secret(bad), bad)
        self.assertEqual(sorted(CASES["at_home"]["names"]), sorted(invitation.AT_HOME))

    def test_what_a_device_calls_itself(self):
        for said, shown in (
            (" Kitchen\n tablet ", "Kitchen tablet"),
            ("a\u202egnp.exe\u2066", "a gnp.exe"),
            ("", "A device"),
            (None, "A device"),
            ("\u200b\x00", "A device"),
            ("x" * 99, "x" * 40),
        ):
            self.assertEqual(invitation.device_name(said), shown)


class DeviceTest(test_outside.OutsideTest):
    def setUp(self):
        super().setUp()
        invitation.forget()
        self.key = secrets.token_urlsafe(32)
        self.assertTrue(signin.is_on())
        p = mock.patch.object(door, "is_open", return_value=True)
        self.is_open = p.start()
        self.addCleanup(p.stop)

    def at_home(self, path, body, **h):
        status, headers, said = self.ask(self.home, "POST", path, json.dumps(body), Content_Type="application/json", **h)
        return status, json.loads(said)

    def invite(self, profile=None, **h) -> str:
        status, said = self.at_home("/api/outside/invite", {"profile": profile or self.sam}, **h)
        self.assertEqual(status, 200, said)
        self.said = said
        return TextTest.read(said["text"])[1]

    def join(self, secret, key=None, device="Kitchen tablet", **h):
        body = json.dumps({"secret": secret, "key": key or self.key, "device": device})
        status, headers, said = self.ask(self.door, "POST", "/auth/join", body, **{"Content_Type": "application/json", **h})
        said = json.loads(said)
        self.assertEqual(headers.get("X-Wax-Why"), said.get("why"))
        self.assertNotIn("Location", headers)
        self.assertNotIn("Set-Cookie", headers)
        return status, said

    def dev_get(self, path, key=None, method="GET", body=None, **h):
        status, headers, said = self.ask(self.door, method, path, body, **{"X_Wax_Key": key or self.key, **h})
        self.assertNotIn("Location", headers)
        self.assertNotIn("Set-Cookie", headers)
        return status, headers, said

    def test_one_device_comes_in_once(self):
        secret = self.invite(Host="192.168.1.20:8780")
        self.assertEqual(self.said["text"], f"wax-player://invite/1/{signin.host()}/{secret}/192.168.1.20:8780/{database.server_id()}")
        self.assertEqual(TextTest.read(self.said["text"])[3], database.server_id())
        self.assertAlmostEqual(self.said["ends"], time.time() + 900, delta=5)
        status, said = self.join(secret)
        self.assertEqual((status, said["server"], said["profile"]["id"]), (200, database.server_id(), self.sam))
        self.assertNotIn("key", said)
        self.assertEqual(self.join(secret), (200, said))  # its answer was lost
        self.assertEqual(self.join(secret, secrets.token_urlsafe(32))[1]["why"], "used")
        self.assertEqual(self.dev_get("/api/albums")[0], 200)
        me = json.loads(self.dev_get("/auth/me")[2])
        self.assertEqual(me, {"address": "", "profile": self.sam, "device": "Kitchen tablet"})
        self.assertEqual(json.loads(self.dev_get("/api/status")[2])["profile"], self.sam)
        kept = (config.DATA_DIR / "devices.json").read_text()
        self.assertNotIn(self.key, kept)
        self.assertNotIn(secret, kept)
        self.assertEqual((config.DATA_DIR / "devices.json").stat().st_mode & 0o777, 0o600)
        state = json.loads(self.ask(self.home, "GET", "/api/outside")[2])
        self.assertEqual([d["name"] for d in state["devices"]], ["Kitchen tablet"])
        self.assertEqual(state["invitation"]["device"], state["devices"][0]["id"])
        for hidden in (secret, self.key, signin._hash(secret), signin._hash(self.key)):
            self.assertNotIn(hidden, json.dumps(state))
        invitation.forget()  # started again: the invitation is gone, the key stays, and the same request has the same answer
        self.assertEqual(self.join(secret), (200, said))
        self.assertEqual(self.join(secret, secrets.token_urlsafe(32))[1]["why"], "unknown")

    def test_everybody_at_once_and_one_is_in(self):
        secret, got = self.invite(), []
        threads = [threading.Thread(target=lambda: got.append(self.join(secret, secrets.token_urlsafe(32)))) for _ in range(12)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(sum(s == 200 for s, _ in got), 1)
        self.assertLessEqual({said["why"] for s, said in got if s != 200}, {"used", "later"})
        self.assertEqual(len(invitation._devices()), 1)

    def test_what_ends_an_invitation(self):
        secret = self.invite()
        self.invite()
        self.assertEqual(self.join(secret)[1]["why"], "unknown")  # by a new one
        secret = self.invite()
        self.at_home("/api/outside/invite", {"take_back": self.said["id"]})
        self.assertEqual(self.join(secret)[1]["why"], "unknown")
        secret = self.invite()
        with mock.patch.object(invitation.time, "monotonic", return_value=time.monotonic() + 901):
            self.assertEqual(self.join(secret)[1]["why"], "old")
            self.assertIsNone(invitation.public()["invitation"])
            self.invite()
        self.assertEqual(self.join(secret)[1]["why"], "old")
        secret = self.invite()
        self.assertEqual(self.at_home("/api/outside/address", {"host": "other.example.com"})[0], 200)
        self.assertEqual(self.join(secret)[1]["why"], "unknown")
        secret = self.invite()
        invitation.end()  # as the port does when it closes
        self.assertEqual(self.join(secret)[1]["why"], "unknown")
        secret = self.invite()
        with mock.patch.object(profiles, "exists", return_value=False):
            self.assertEqual(self.join(secret)[1]["why"], "unknown")
        secret = self.invite()
        self.at_home("/api/outside/invite", {"take_back": ""})  # not every one, by mistake
        self.assertEqual(self.join(secret)[0], 200)
        self.at_home("/api/outside/invite", {"take_back": self.said["id"]})  # it was taken already: the device stays
        self.assertEqual(self.dev_get("/api/hello")[0], 200)

    def test_who_may_invite(self):
        for h, want in (({"X_Wax_Admin": "no"}, 403), ({"X_Forwarded_For": "203.0.113.9"}, 403)):
            self.assertEqual(self.at_home("/api/outside/invite", {"profile": self.sam}, **h)[0], want)
        self.assertEqual(self.at_home("/api/outside/invite", {"profile": "nobody"})[0], 400)
        secret = self.invite()
        self.join(secret)
        for path in ("/api/outside/invite", "/api/outside/device", "/api/outside/switch"):
            self.assertEqual(self.dev_get(path, method="POST", body="{}", Content_Type="application/json")[0], 403)
        self.assertEqual(self.dev_get("/api/outside")[0], 403)
        signin.switch(False)
        status, said = self.at_home("/api/outside/invite", {"profile": self.sam})
        self.assertEqual((status, "IP address" in said["error"]), (400, True), "for home only then, at an address that a device can use")

    def test_what_is_no_invitation(self):
        secret = self.invite()
        ok = {"secret": secret, "key": self.key}
        bad = ["{", "[]", '"x"', "{}", json.dumps({**ok, "key": "short"}), json.dumps({**ok, "key": secret}), json.dumps({**ok, "secret": None}), "[" * 1500]
        bad += [json.dumps({**ok, "device": "x" * 2100})]
        for body in bad:
            status, headers, said = self.ask(self.door, "POST", "/auth/join", body, Content_Type="application/json")
            self.assertEqual((status, headers["X-Wax-Why"]), (400, "unclear"), body[:40])
        self.assertEqual(self.join(secret, Content_Type="text/plain")[0], 400)
        self.assertEqual(self.ask(self.door, "POST", "/auth/join", json.dumps(ok), Content_Type="application/json", Origin="https://evil.example")[0], 403)
        self.assertEqual(self.ask(self.door, "GET", "/auth/join")[0], 401)
        self.assertEqual(self.ask(self.home, "POST", "/auth/join", json.dumps(ok), Content_Type="application/json")[0], 404)
        self.assertEqual(self.join(secret)[0], 200)
        again = self.invite()
        self.assertEqual(self.join(again)[1]["why"], "unclear")  # the key of a device that is in, for a new invitation
        self.assertEqual(self.join(again, secrets.token_urlsafe(32))[0], 200)

    def test_a_stranger_is_told_little(self):
        status, _, said = self.ask(self.door, "GET", "/api/hello")
        self.assertEqual((status, json.loads(said)), (200, {"app": "wax-player", "api": 1}))
        self.join(self.invite())
        self.assertEqual(json.loads(self.dev_get("/api/hello")[2])["server"], database.server_id())

    def test_signed_out_is_the_same_everywhere(self):
        self.join(self.invite())
        gone = invitation.public()["devices"][0]["id"]
        self.assertEqual(self.at_home("/api/outside/device", {"id": gone, "remove": True})[0], 200)
        for method in ("GET", "HEAD"):
            for path in ("/", "/api/albums", "/api/hello", "/media/1.flac", "/api/files/1", "/art/x.jpg", "/api/events", "/auth/me", "/auth/", "/auth/google"):
                status, headers, said = self.dev_get(path, method=method)
                self.assertEqual((status, headers["X-Wax-Why"]), (401, "signed_out"), f"{method} {path}")
                self.assertIn("no-", headers["Cache-Control"])
        status, headers, _ = self.dev_get("/api/albums", Cookie=f"{door.SESSION}=sam")  # a cookie beside a key is not looked at
        self.assertEqual(status, 401)
        self.assertEqual(self.dev_get("/api/albums", key="x")[1]["X-Wax-Why"], "signed_out")
        self.assertEqual(self.ask(self.door, "GET", "/api/albums")[1]["X-Wax-Why"], None)  # no key: nobody is signed out

    def test_no_key_is_answered_with_another_address(self):
        self.join(self.invite())
        for path in ("/", "/auth", "/auth/", "/auth/google", "/auth/callback?code=x&state=y", "/api/albums", "/media/1.flac", "/art/none.jpg", "/static/x"):
            self.assertNotIn(self.dev_get(path)[0], range(300, 304), path)

    def test_it_is_not_said_when_it_is_not_sure(self):
        self.join(self.invite())
        f = config.DATA_DIR / "devices.json"
        whole = f.read_text()

        def says(status, why):
            got, headers, _ = self.dev_get("/api/albums")
            self.assertEqual((got, headers["X-Wax-Why"]), (status, why))

        for broken in ("{", '{"devices": []}'):
            f.write_text(broken)
            says(503, "trouble")
        f.write_text(whole)
        secret = self.invite()
        f.write_text("{")
        self.assertEqual(self.join(secret, secrets.token_urlsafe(32))[0], 503)
        f.write_text(whole)
        for days, why in ((-91, "trouble"), (89, None), (91, "trouble"), (97, "trouble"), (98.1, "signed_out")):
            with mock.patch.object(invitation.time, "time", return_value=time.time() + days * 86400):
                says(200 if why is None else 401 if why == "signed_out" else 503, why)
            if days == 89:  # it was used then: back to the day it came in
                f.write_text(whole)
                invitation._noted.clear()
        says(401, "signed_out")  # and stays so, whatever the clock says
        f.write_text(whole)
        signin._read.clear()
        with mock.patch.object(signin, "is_on", side_effect=[True, False, False, False]):
            with self.assertRaises(invitation.Refused) as e:
                invitation.by_key(self.key) and invitation.by_key(self.key)
        self.assertEqual(e.exception.why, "trouble")

    def test_a_clock_that_was_wrong_for_a_moment_locks_nobody_out(self):
        self.join(self.invite())
        for days in (1, 40, 89, -1, -40):
            with mock.patch.object(invitation.time, "time", return_value=time.time() + days * 86400):
                self.assertEqual(self.dev_get("/api/albums")[0], 200, days)
            self.assertEqual(self.dev_get("/api/albums")[0], 200, days)
            self.assertAlmostEqual(invitation.public()["devices"][0]["used"], time.time(), delta=5, msg=f"{days}: noted anew")

    def test_it_could_not_be_written_down(self):
        secret = self.invite()
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.join(secret)[1]["why"], "trouble")
        self.assertEqual(self.join(secret)[0], 200)  # it is still good
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.dev_get("/auth/out", method="POST")[0], 500)
        self.assertEqual(self.dev_get("/api/albums")[0], 401)

    def test_the_data_folder_is_away(self):
        self.join(self.invite(), other := secrets.token_urlsafe(32))
        secret = self.invite()
        with mock.patch.object(config, "DATA_DIR", config.DATA_DIR / "away"):
            with mock.patch.object(signin, "is_on", return_value=True):
                with self.assertRaises(invitation.Refused) as e:
                    invitation.by_key(other)
                self.assertEqual(e.exception.why, "trouble", "not signed out: nobody knows")
                with self.assertRaises(invitation.Refused) as e:
                    invitation.came_with(signin._hash(secret), signin._hash(other))
                self.assertEqual(e.exception.why, "trouble")
            self.assertFalse(config.DATA_DIR.exists(), "and none is made anew")
        self.assertEqual(self.dev_get("/api/albums", other)[0], 200, "all is as it was")

    def test_it_signs_itself_out(self):
        secret = self.invite()
        self.join(secret)
        self.assertEqual(self.dev_get("/auth/out", method="POST")[0], 200)
        self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out")
        self.assertEqual(self.join(secret)[1]["why"], "used")

    def test_the_list(self):
        keys = [secrets.token_urlsafe(32) for _ in range(3)]
        for k in keys:
            self.assertEqual(self.join(self.invite(), k)[0], 200)
        first = invitation.public()["devices"][0]["id"]
        status, state = self.at_home("/api/outside/device", {"id": first, "name": "Guest\u202e room", "profile": "main"})
        self.assertEqual(status, 200)
        self.assertEqual([(d["name"], d["profile"]) for d in state["devices"] if d["id"] == first], [("Guest room", "main")])
        self.assertEqual(self.at_home("/api/outside/device", {"id": first, "profile": "nobody"})[0], 400)
        self.assertEqual(self.at_home("/api/outside/device", {"id": "nobody", "name": "x"})[0], 400)
        self.assertEqual(self.out("kim", "GET", "/api/albums")[0], 200)
        self.at_home("/api/outside/device", {"remove_all": True})
        self.assertEqual([self.dev_get("/api/hello", key=k)[0] for k in keys], [401] * 3)
        self.assertEqual(self.out("kim", "GET", "/api/albums")[0], 200)  # who signed in in a browser stays
        with mock.patch.object(invitation, "MOST_DEVICES", 0):
            self.assertEqual(self.at_home("/api/outside/invite", {"profile": self.sam})[0], 400)

    def test_the_button_is_there_once_a_client_was(self):
        def shown():
            return json.loads(self.ask(self.home, "GET", "/api/outside")[2])["client"]

        for agent in ("Mozilla/5.0 (Macintosh)", "curl/8.7.1", "Wget/1.25", ""):
            self.ask(self.home, "GET", "/api/hello", User_Agent=agent)
        self.ask(self.home, "GET", "/api/hello?check=1", User_Agent="Something/1")
        self.ask(self.home, "GET", "/api/hello", User_Agent="Something/1", X_Forwarded_For="8.8.8.8")
        self.ask(self.home, "GET", "/api/hello", User_Agent="wax-player", X_Wax_Relay="1")
        self.ask(self.door, "GET", "/api/hello", User_Agent="Something/1")
        self.assertFalse(shown())
        with mock.patch.object(renderers, "save_settings", side_effect=OSError("full")):
            self.assertEqual(self.ask(self.home, "GET", "/api/hello", User_Agent="Something/1")[0], 200)
        self.assertFalse(shown())
        self.ask(self.home, "GET", "/api/hello", User_Agent="wax-player/1")  # whatever it calls itself
        self.assertTrue(shown())
        with mock.patch.object(renderers, "save_settings", side_effect=AssertionError("noted once")):
            self.assertEqual(self.ask(self.home, "GET", "/api/hello", User_Agent="Something/1")[0], 200)

    def test_remove_all_is_everybody(self):
        """The page's button: browsers and devices, and the invitation there is. One list that cannot be written down keeps nobody of the other in."""
        self.addCleanup(signin._ended.clear)
        self.join(self.invite())
        secret = self.invite()
        with mock.patch.object(invitation, "_save", side_effect=OSError("full")):
            self.assertEqual(self.at_home("/api/outside/browsers/remove", {"all": True})[0], 500)
        self.assertEqual((self.dev_get("/api/albums")[0], self.out("kim", "GET", "/api/albums")[0]), (401, 401))
        status, state = self.at_home("/api/outside/browsers/remove", {"all": True})
        self.assertEqual((status, state["browsers"], state["devices"], state["invitation"]), (200, [], [], None))
        self.assertEqual(self.join(secret, secrets.token_urlsafe(32))[0], 410)

    def test_remove_all_with_a_full_disk(self):
        self.addCleanup(signin._ended.clear)
        self.join(self.invite())
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.at_home("/api/outside/browsers/remove", {"all": True})[0], 500)
        self.assertEqual([self.out(who, "GET", "/api/albums")[0] for who in ("kim", "sam")], [401, 401])
        self.assertEqual(self.dev_get("/api/albums")[0], 401)

    def test_the_port_ends_an_invitation(self):
        """However it closes, and also one that was never open."""
        secret = self.invite()
        with mock.patch.multiple(signin, is_on=lambda *_: False, is_over=lambda: True), mock.patch.object(door, "_server", None):
            door.follow()
        self.assertEqual(self.join(secret)[1]["why"], "unknown")
        secret = self.invite()
        with mock.patch.object(door, "_server", mock.Mock()):
            door.stop()
        self.assertEqual(self.join(secret)[1]["why"], "unknown")
        self.is_open.return_value = False  # another program has the port
        status, said = self.at_home("/api/outside/invite", {"profile": self.sam})
        self.assertEqual((status, "is not open" in said["error"]), (400, True))

    def test_there_is_room_for_so_many(self):
        with mock.patch.object(invitation, "MOST_DEVICES", 1):
            first, second = self.invite(), None
            with mock.patch.object(invitation, "_many", return_value=True):
                self.assertEqual(self.join(first)[1]["why"], "later")
            self.assertEqual(self.join(first)[0], 200)
            self.assertEqual(self.at_home("/api/outside/invite", {"profile": self.sam})[0], 400)
            with mock.patch.object(invitation.time, "time", return_value=time.time() + 100 * 86400):  # it never came back: there is room
                self.assertEqual([d["unused"] for d in invitation.public()["devices"]], [True])
                second = self.invite()
                self.assertEqual(self.join(second, secrets.token_urlsafe(32))[0], 200)

    def test_few_are_asked_at_once(self):
        secret = self.invite()
        with mock.patch.object(door._joining, "enter", return_value=False):
            self.assertEqual(self.join(secret)[1]["why"], "later")
        self.assertEqual(self.join(secret, X_Wax_Key=self.key)[0], 200)  # its new key sent along is no reason to say that it is signed out

    def test_a_removed_key_is_worth_nothing_with_a_new_invitation(self):
        self.join(self.invite())
        self.at_home("/api/outside/device", {"id": invitation.public()["devices"][0]["id"], "remove": True})
        self.assertEqual(self.join(self.invite())[1]["why"], "unclear")

    def test_music_ends_with_another_profile(self):
        self.join(self.invite())
        who = invitation.by_key(self.key)
        self.assertEqual(door._still(who), who)
        self.at_home("/api/outside/device", {"id": who["device"], "profile": "main"})
        out = door._WhileSignedIn(mock.Mock(), who)
        with mock.patch.object(door, "LOOK_AGAIN", 0.0), self.assertRaises(ConnectionResetError):
            out._next = 0
            out.write(b"x")

    def test_music_ends_when_the_device_is_removed(self):
        self.join(self.invite())
        size = 40_000_000  # far more than what is on its way already
        with open(config.MUSIC_DIR / "A/01.flac", "r+b") as f:
            f.truncate(size)
        with mock.patch.object(door, "LOOK_AGAIN", 0.0), socket.create_connection(self.door, timeout=5) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
            s.sendall(f"GET /media/1.flac HTTP/1.1\r\nHost: x\r\nX-Wax-Key: {self.key}\r\n\r\n".encode())
            got = len(s.recv(1000))
            invitation.remove_all()
            while part := self.some(s):
                got += len(part)
        self.assertLess(got, size)

    @staticmethod
    def some(s) -> bytes:
        try:
            return s.recv(65536)
        except OSError:
            return b""

    def test_the_key_is_in_no_log_and_worth_nothing_at_home(self):
        self.join(self.invite())
        with mock.patch("builtins.print") as said:
            self.dev_get("/api/albums")
            self.dev_get("/nothing/here")
            status, _, state = self.ask(self.home, "GET", "/api/status", X_Wax_Key=self.key)
        self.assertNotIn(self.key, str(said.mock_calls))
        self.assertEqual((status, json.loads(state)["profile"]), (200, "main"))

    def test_nothing_in_between_keeps_an_answer_for_another(self):
        self.join(self.invite())
        for path in ("/", "/api/albums"):
            self.assertRegex(self.dev_get(path)[1]["Vary"], re.compile("Cookie, X-Wax-Key"))
        self.assertTrue(admins.locked())
        self.assertIn(
            "no-store",
            self.ask(self.home, "POST", "/api/outside/invite", json.dumps({"profile": self.sam}), Content_Type="application/json")[1].get_all("Cache-Control"),
        )


class AtHomeTest(DeviceTest):
    """A device takes its invitation at home, and comes in with it outside, later."""

    def reserve(self, secret, key=None, device="Kitchen tablet", **h):
        said = {"invitation": signin._hash(secret), "key": signin._hash(key or self.key), "device": device}
        status, headers, answer = self.ask(self.home, "POST", "/api/outside/reserve", json.dumps(said), Content_Type="application/json", **h)
        answer = json.loads(answer)
        self.assertEqual(headers.get("X-Wax-Why"), answer.get("why"))
        return status, answer

    def waits(self) -> list[dict]:
        return [d for d in invitation.public()["devices"] if d["waits"]]

    def restart(self):
        invitation.forget()
        signin._read.clear()

    def test_it_could_not_be_written_down_at_home(self):
        secret = self.invite()
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.reserve(secret)[1]["why"], "trouble")
        self.assertEqual(self.waits(), [])
        self.assertEqual(self.reserve(secret)[0], 200, "it is still good")

    def test_taken_at_home_and_in_outside(self):
        for c in CASES["hash"]["cases"]:
            self.assertEqual(signin._hash(c["of"]), c["is"])
        secret = self.invite()
        status, said = self.reserve(secret)
        self.assertEqual((status, set(said), said["profile"]["name"]), (200, {"ends", "profile"}, "Sam the second"))
        self.assertAlmostEqual(said["ends"], time.time() + 30 * 86400, delta=5)
        (d,) = self.waits()
        self.assertEqual((d["name"], d["profile"], d["waits"]), ("Kitchen tablet", self.sam, said["ends"]))
        self.assertEqual(invitation.public()["invitation"]["device"], d["id"], "the window sees it")
        kept = (config.DATA_DIR / "devices.json").read_text()
        self.assertFalse(secret in kept or self.key in kept)
        self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "trouble", "it opens nothing yet, and keeps its key")
        self.assertEqual(self.reserve(secret), (200, said), "the answer got lost")
        other = secrets.token_urlsafe(32)
        self.assertEqual(self.reserve(secret, other)[1]["why"], "used")
        self.assertEqual(self.join(secret, other)[1]["why"], "used")
        self.at_home("/api/outside/invite", {"take_back": self.said["id"]})  # the window closes
        self.restart()
        self.assertEqual(self.reserve(secret), (200, said))
        self.assertEqual(self.join(secret, other)[1]["why"], "used")
        self.at_home("/api/outside/device", {"id": d["id"], "name": "Hall", "profile": "main"})  # an admin has another idea
        status, came = self.join(secret, device="Something else")
        self.assertEqual((status, came["profile"]["id"], came["device"]), (200, "main", d["id"]))
        self.assertEqual(self.dev_get("/api/albums")[0], 200)
        self.assertEqual([(x["name"], x["waits"]) for x in invitation.public()["devices"]], [("Hall", 0)])
        self.assertEqual(self.join(secret), (200, came), "the answer got lost")
        self.assertEqual(self.reserve(secret)[0], 410)
        self.assertEqual(self.join(secret, other)[0], 410)

    def test_only_at_home_and_only_with_an_invitation(self):
        secret = self.invite()
        self.assertEqual(self.ask(self.home, "POST", "/api/outside/reserve", "{}", Content_Type="application/json", X_Forwarded_For="8.8.8.8")[0], 403)
        for h in ({}, {"X_Wax_Key": self.key}, {"Cookie": f"{door.SESSION}=kim"}):
            self.assertIn(self.ask(self.door, "POST", "/api/outside/reserve", "{}", Content_Type="application/json", **h)[0], (401, 403))
        good = signin._hash(secret), signin._hash(self.key)
        for given, key in (
            (secret, good[1]),
            (good[0], self.key),
            (good[0].upper(), good[1]),
            (good[0], None),
            ([good[0]], good[1]),
            (good[0], good[0]),
            (good[0] + "\n", good[1]),
        ):
            status, said = self.at_home("/api/outside/reserve", {"invitation": given, "key": key})
            self.assertEqual((status, said["why"]), (400, "unclear"), (given, key))
        self.assertEqual(self.reserve(secrets.token_urlsafe(32))[1]["why"], "unknown")
        self.assertEqual(self.waits(), [])
        self.assertEqual(self.join(secret)[0], 200)
        self.assertEqual(self.reserve(secret, secrets.token_urlsafe(32))[1]["why"], "used")
        second = self.invite()
        self.assertEqual(self.reserve(second)[1]["why"], "unclear", "a key is made new for each invitation")
        with mock.patch.object(invitation.time, "monotonic", return_value=time.monotonic() + 901):
            self.assertEqual(self.reserve(second, secrets.token_urlsafe(32))[1]["why"], "old")

    def test_what_ends_it(self):
        def ends(how, why="unknown"):
            self.key = secrets.token_urlsafe(32)
            signin.switch(True)
            door.follow()
            secret = self.invite()
            self.assertEqual(self.reserve(secret)[0], 200)
            self.at_home("/api/outside/invite", {"take_back": self.said["id"]})  # the window closes
            how()
            self.assertEqual(json.loads((config.DATA_DIR / "devices.json").read_text())["waiting"], {})
            signin.switch(True)
            self.assertEqual(self.join(secret)[1]["why"], why)
            self.restart()
            self.assertEqual(self.join(secret)[1]["why"], why)
            self.assertEqual(self.reserve(secret)[1]["why"], why)
            self.assertEqual(self.waits(), [])
            self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out" if why == "unknown" else "trouble")

        ends(lambda: self.at_home("/api/outside/device", {"id": self.waits()[0]["id"], "remove": True}))
        ends(lambda: self.at_home("/api/outside/browsers/remove", {"all": True}))
        ends(lambda: self.at_home("/api/outside/switch", {"on": False}))

        def another_name_and_back():
            name = signin.host()
            for n in ("other.example.com", name):
                self.assertEqual(self.at_home("/api/outside/address", {"host": n})[0], 200)

        ends(another_name_and_back)
        secret = self.invite()
        self.key = secrets.token_urlsafe(32)
        self.reserve(secret)
        with mock.patch.object(profiles, "exists", return_value=False):
            self.assertEqual(self.join(secret)[1]["why"], "unknown")
            self.assertEqual(self.waits(), [])
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 31 * 86400):
            self.assertEqual((self.join(secret)[1]["why"], self.reserve(secret)[1]["why"], self.waits()), ("old", "old", []))
        self.assertEqual(self.join(secret)[0], 200, "the clock was wrong for a moment")

    def test_it_is_not_ended_when_the_files_cannot_be_read(self):
        secret = self.invite()
        self.reserve(secret)
        for name in ("google-signin.json", "devices.json"):
            f = config.DATA_DIR / name
            whole = f.read_text()
            f.write_text("{")
            signin._read.clear()
            invitation.tidy()
            self.assertEqual(self.reserve(secret)[1]["why"], "trouble")
            f.write_text(whole)
            signin._read.clear()
        f = config.DATA_DIR / "google-signin.json"
        f.rename(f.with_suffix(".away"))
        invitation.tidy()
        f.with_suffix(".away").rename(f)
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.join(secret)[1]["why"], "trouble")
        self.assertEqual(self.join(secret)[0], 200)
        secret, self.key = self.invite(), secrets.token_urlsafe(32)
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.reserve(secret)[1]["why"], "trouble")
        self.assertEqual(self.reserve(secret)[0], 200, "it is still good")

    def test_nobody_is_signed_out_while_it_comes_in(self):
        """Its key goes from one list to the other, and it asks at that very moment."""
        secret = self.invite()
        self.reserve(secret)
        kept, said = invitation._kept, []

        def slow(what, *a):
            found = kept(what, *a)
            if threading.current_thread() is asking:
                between.set()
                go.wait(5)
            return found

        def ask():
            try:
                said.append(invitation.by_key(self.key)["profile"])
            except invitation.Refused as e:
                said.append(e.why)

        between, go = threading.Event(), threading.Event()
        asking = threading.Thread(target=ask)
        with mock.patch.object(invitation, "_kept", slow):
            asking.start()
            self.assertTrue(between.wait(5))
            self.assertEqual(self.join(secret)[0], 200)
            go.set()
            asking.join(5)
        self.assertIn(said[0], (self.sam, "trouble"))

    def test_a_clock_that_was_wrong_at_a_start_ends_nothing(self):
        secret = self.invite()
        self.reserve(secret)
        for days in (60, -60):
            with mock.patch.object(invitation.time, "time", return_value=time.time() + days * 86400):
                door.follow()
                self.assertNotEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out")
            self.restart()
        self.assertEqual(self.join(secret)[0], 200)

    def test_what_was_ended_stays_so_when_it_could_not_be_written_down(self):
        self.join(self.invite())  # another device, which goes on
        other = self.key
        saved = signin._save

        def full(name, d):
            if name == "devices.json":
                raise OSError("full")
            saved(name, d)

        name = signin.host()
        for end in (
            [("device", None)],
            [("address", {"host": "other.example.com"}), ("address", {"host": name})],
            [("switch", {"on": False}), ("switch", {"on": True})],
        ):
            for how in ("full", "unreadable"):
                secret, self.key = self.invite(), secrets.token_urlsafe(32)
                self.reserve(secret)
                f = config.DATA_DIR / "devices.json"
                whole = f.read_text()
                if how == "unreadable" and end[0][1]:
                    f.write_text("{")
                    signin._read.clear()
                with mock.patch.object(signin, "_save", full):
                    for what, body in end:
                        self.at_home(f"/api/outside/{what}", body or {"id": self.waits()[0]["id"], "remove": True})
                if how == "unreadable" and end[0][1]:
                    f.write_text(whole)
                    signin._read.clear()
                self.assertEqual(self.join(secret)[1]["why"], "unknown", (end, how))
                if end[0][1]:
                    self.restart()
                    self.assertEqual(self.join(secret)[1]["why"], "unknown", (end, how, "never written down"))
                    self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out")
                invitation.change(next(d["id"] for d in invitation.public()["devices"] if not d["waits"]), name="Hall")  # it can be written again
                self.restart()
                self.assertEqual(self.join(secret)[1]["why"], "unknown", (end, how, "after a restart"))
                self.assertEqual(self.dev_get("/api/albums", key=other)[0], 200)

    def test_the_same_again_ends_nothing(self):
        """The name that is there already, saved again, and "on" while it is on."""
        for what, body in (("address", {"host": signin.host()}), ("address", {"host": f"https://{signin.host().upper()}"}), ("switch", {"on": True})):
            secret, self.key = self.invite(), secrets.token_urlsafe(32)
            self.reserve(secret)
            self.assertEqual(self.at_home(f"/api/outside/{what}", body)[0], 200)
            self.restart()
            self.assertEqual(self.join(secret)[0], 200, (what, body))

    def test_settings_that_are_away_for_a_moment_end_nothing(self):
        secret = self.invite()
        self.reserve(secret)
        waits = next(iter(invitation._waiting().values()))
        f = config.DATA_DIR / "google-signin.json"
        f.rename(f.with_suffix(".away"))
        with self.assertRaises(OSError):
            invitation._still_for(waits)
        f.with_suffix(".away").rename(f)
        self.assertEqual(self.join(secret)[0], 200)

    def test_another_device_changes_nothing_for_who_waits(self):
        secret = self.invite()
        self.reserve(secret)
        other = secrets.token_urlsafe(32)
        self.assertEqual(self.join(self.invite(), other)[0], 200)
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 86400):
            self.assertEqual(self.dev_get("/api/albums", key=other)[0], 200)  # its last use is written down
        self.assertEqual(self.join(secret)[0], 200)

    def test_so_many_wait(self):
        with mock.patch.object(invitation, "MOST_WAITING", 1):
            first = self.invite()
            self.reserve(first)
            status, said = self.at_home("/api/outside/invite", {"profile": self.sam})
            self.assertEqual((status, "remove one first" in said["error"]), (400, True), "no code that nobody can take")
            with mock.patch.object(invitation, "_many_wait", return_value=False):
                secret, key = self.invite(), secrets.token_urlsafe(32)
            self.assertEqual(self.reserve(secret, key)[1]["why"], "later")
            with mock.patch.object(invitation.time, "time", return_value=time.time() + 31 * 86400):
                self.assertEqual(self.reserve(secret, key)[0], 200, "who is too late takes no room")
        invitation.remove_all()
        secret = self.invite()
        with mock.patch.object(invitation, "MOST_DEVICES", 0):
            self.assertEqual(self.reserve(secret, secrets.token_urlsafe(32))[1]["why"], "later")


def mac(key: bytes, *lines) -> bytes:
    return hmac.new(key, "\n".join(lines).encode(), hashlib.sha256).digest()


def proof(key, random, at, server, what="prove") -> str:
    """As a device works it out."""
    return mac(mac(key.encode(), "wax-player home 1"), f"wax-player {what} 1", random, at, server).hex()


class JoinTest(DeviceTest):
    """A device takes its invitation at home in one step."""

    HOME = "192.168.1.20:8780"
    AT = ("192.168.1.20", 8780)

    def setUp(self):
        super().setUp()
        self.server = database.server_id()

    def closed(self, pin=True):
        """Wax Everywhere is not in use."""
        signin.switch(False)
        door.follow()
        self.addCleanup(signin.switch, True)
        if not pin:
            p = mock.patch.object(admins, "locked", return_value=False)
            p.start()
            self.addCleanup(p.stop)

    def code(self, profile=None) -> tuple:
        """(name, secret, home, server), as in the code's text."""
        said = invitation.invite(profile or self.sam, {"Host": self.HOME})
        self.said = said
        return tuple(None if x == "-" else x for x in said["text"].split("/")[4:])

    @staticmethod
    def body(secret, key, server, device="Kitchen tablet", before=None) -> dict:
        """As a device makes it. `before`: (its id until now, its key until now)."""
        seal = mac(secret.encode(), "wax-player join 1")
        given, k = signin._hash(secret), signin._hash(key)
        covered = bytes(a ^ b for a, b in zip(mac(key.encode(), "wax-player home 1"), mac(seal, "wax-player cover 1", k), strict=True)).hex()
        check = mac(seal, "wax-player check 1", given, k, covered, server, device).hex()
        more = {"before": before[0], "before_proof": mac(mac(before[1].encode(), "wax-player home 1"), "wax-player before 1", check).hex()} if before else {}
        return {"invitation": given, "key": k, "device": device, "covered": covered, "check": check, **more}

    def come(self, secret, key=None, **more):
        """The answer when it is in, with the server's proof looked at; else why not."""
        body = self.body(secret, key or self.key, self.server, **more)
        status, said = self.at_home("/api/outside/join", body)
        if status != 200:
            return said["why"]
        seal = mac(secret.encode(), "wax-player join 1")
        lines = said["server"], said["device"], said["profile"]["id"], "away" if said["away"] else "home"
        self.assertEqual(said["proof"], mac(seal, "wax-player joined 1", body["check"], *lines).hex())
        return said

    def asks(self, device, key=None, own=AT, **more):
        """What it is told at home: "in", "removed", or why neither."""
        invitation._asked.clear()
        random, at = secrets.token_urlsafe(32), "{}:{}".format(*own)
        try:
            said = invitation.prove(device, random, at, own, "192.168.1.30", True, more.get("mine", lambda *a: None)(random, at))
            what, wanted = "in", "prove"
        except invitation.Refused as e:
            if e.why != "removed":
                self.assertEqual(e.more, {})
                return e.why
            said, what, wanted = e.more, "removed", "gone"
        self.assertEqual(said, {"proof": proof(key or self.key, random, at, self.server, wanted)})
        return what

    def listed(self):
        return [(d["name"], d["home"]) for d in self.outside()["devices"]]

    def outside(self) -> dict:
        return json.loads(self.ask(self.home, "GET", "/api/outside")[2])

    def restart(self):
        invitation.forget()
        signin._read.clear()

    def test_the_cases(self):
        for c in CASES["home_only"]["good"]:
            self.assertEqual(invitation.text("", c["secret"], c["home"], c["server"]), c["text"])
            self.assertEqual(TextTest.read(c["text"]), "newer", "for a device from before")
            self.assertEqual(self.read(c["text"]), (c["secret"], c["home"], c["server"]))
        for text in CASES["home_only"]["newer"] + CASES["newer"]:
            self.assertEqual((TextTest.read(text), self.read(text)), ("newer", None), text)
        for c in CASES["join"]["cases"]:
            before = (c["body"]["before"], c["key_before"]) if "before" in c["body"] else None
            self.assertEqual(self.body(c["secret"], c["key"], c["server"], c["device"], before), c["body"])
            self.assertEqual((invitation.seal(c["secret"]), invitation.shared(c["key"])), (c["seal"], c["shared"]))
            self.assertEqual(invitation._covered(c["seal"], c["body"]["key"], c["body"]["covered"]), c["shared"])
            self.assertEqual(invitation._covered(c["seal"], c["body"]["key"], "00" * 32), c["cover"])
            invitation.forget()
            (config.DATA_DIR / "devices.json").unlink(missing_ok=True)
            if before:
                d = {"id": before[0], "name": "A", "profile": self.sam, "made": 0, "used": int(time.time()), "shared": invitation.shared(before[1])}
                invitation._save(home={signin._hash(before[1]): d})
            a, mark = c["answer"], signin.opened(signin._settings())
            invitation._open = {
                "id": "x", "hash": c["body"]["invitation"], "seal": c["seal"], "profile": a["profile"], "opened": mark if a["away"] else None,
                "until": time.monotonic() + 9, "ends": 0,
            }  # fmt: skip
            with (
                mock.patch.object(database, "server_id", return_value=c["server"]), mock.patch.object(profiles, "exists", return_value=True),
                mock.patch.object(invitation.secrets, "token_hex", return_value=a["device"]), mock.patch.object(invitation, "_whose", lambda d: d["profile"]),
            ):  # fmt: skip
                names = ("invitation", "key", "device", "covered", "check", "before", "before_proof")
                self.assertEqual(invitation.join(*(c["body"].get(x) for x in names)), a)
            self.assertEqual(len(invitation._home()) + len(invitation._devices()), 1)
        for w in CASES["join"]["why"]:
            self.assertEqual(invitation.WHY[w["why"]][0], w["status"])
        for c in CASES["still_in"]["cases"]:
            says = [proof(*(c[x] for x in ("key", "random", "at", "server")), what) for what in ("here", "prove", "gone")]
            self.assertEqual(says, [c["used"], c["in"], c["removed"]])
        for a in CASES["still_in"]["answers"]:
            if a["means"] in ("removed", "not_known"):
                self.assertEqual(invitation.WHY[a["why"]][0], a["status"])

    @staticmethod
    def read(text):
        """A code for home only, as a device that knows them reads it."""
        m = re.fullmatch(r"wax-player://invite/2/-/([^/]+)/([^/]+)/([^/]+)", text)
        good = m and invitation.is_secret(m[1]) and re.fullmatch(r"(?!-$)[a-z0-9-]{1,64}", m[3]) and invitation.home_address({"Host": m[2]}) == m[2]
        return m.groups() if good else None

    def test_in_at_both_ports_at_once(self):
        name, secret, home, server = self.code()
        self.assertEqual((name, home, server, self.said["away"]), (signin.host(), self.HOME, self.server, True))
        said = self.come(secret)
        self.assertEqual((said["away"], said["profile"]["id"]), (True, self.sam))
        self.assertEqual(json.loads(self.dev_get("/auth/me")[2])["device"], "Kitchen tablet")
        self.assertEqual(self.asks(said["device"]), "in")
        self.assertEqual(self.listed(), [("Kitchen tablet", False)])
        self.assertEqual(self.outside()["invitation"]["device"], said["device"], "the window sees it")
        kept = (config.DATA_DIR / "devices.json").read_text()
        for hidden in (secret, self.key, invitation.seal(secret)):
            self.assertNotIn(hidden, kept)
        d = invitation._devices()[signin._hash(self.key)]
        with mock.patch.object(invitation, "_save") as saved:
            self.assertEqual(self.dev_get("/api/albums")[0], 200)
            saved.assert_not_called()
        self.assertEqual(d["shared"], invitation.shared(self.key), "the same as of one that came in outside")
        self.assertEqual(self.join(secret)[0], 200, "asked outside too: it is in")
        self.assertEqual(self.join(secret, secrets.token_urlsafe(32))[1]["why"], "used")

    def test_at_home_only(self):
        for pin in (True, False):
            self.closed(pin)
            name, secret, home, server = self.code()
            self.assertEqual((name, home, server, self.said["away"]), (None, self.HOME, self.server, False))
            self.assertEqual(self.outside()["invitation"]["away"], False)
            said = self.come(secret)
            self.assertEqual((said["away"], self.asks(said["device"])), (False, "in"))
            self.assertEqual(self.listed(), [("Kitchen tablet", True)])
            self.assertEqual(self.at_home("/api/outside/device", {"id": said["device"], "name": "Hall"})[0], 200)
            self.assertEqual(self.listed(), [("Hall", True)])
            self.restart()
            self.assertEqual(self.asks(said["device"]), "in")
            self.assertEqual(self.at_home("/api/outside/device", {"id": said["device"], "remove": True})[1]["devices"], [])
            self.assertEqual(self.asks(said["device"]), "removed")
            self.restart()
            self.assertEqual(self.asks(said["device"]), "removed")
            self.assertEqual(self.come(self.code()[1]), "unclear", "with the key it had")
            self.key = secrets.token_urlsafe(32)

    def test_opening_the_port_later_lets_nobody_in(self):
        self.closed()
        secret = self.code()[1]
        said = self.come(secret)
        old = self.code()[1]  # not taken yet
        signin.switch(True)
        door.follow()
        self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out")
        other = secrets.token_urlsafe(32)
        got = [self.join(*asked)[1]["why"] for asked in ((secret, self.key), (secret, other), (old, self.key), (old, other))]
        self.assertEqual(got, ["used", "used", "unclear", "unknown"])
        reserved = {"invitation": signin._hash(old), "key": signin._hash(secrets.token_urlsafe(32)), "device": "x"}
        self.assertIn(self.at_home("/api/outside/reserve", reserved)[1]["why"], ("trouble", "unknown"))
        self.assertEqual(self.come(old, secrets.token_urlsafe(32))["away"], False, "still good, and still for home only")
        self.assertEqual(self.asks(said["device"]), "in")
        signin.switch(False)
        door.follow()
        self.assertEqual(self.asks(said["device"]), "in", "nor does closing it take anybody away at home")

    def test_an_invitation_for_outside_ends_with_the_port_and_one_for_home_does_not(self):
        away = self.code()[1]
        signin.switch(False)
        door.follow()
        self.addCleanup(signin.switch, True)
        self.assertEqual(self.come(away), "unknown")
        home = self.code()[1]
        self.assertEqual(self.at_home("/api/outside/switch", {"on": False})[0], 200)
        self.assertEqual(self.come(home)["away"], False)
        second = self.code()[1]
        self.at_home("/api/outside/invite", {"take_back": self.said["id"]})
        self.assertEqual(self.come(second, secrets.token_urlsafe(32)), "unknown")

    def test_an_address_that_no_other_device_can_use(self):
        self.closed()
        for host in ("127.0.0.1:8780", "localhost:8780", "nas:8780", "8.8.8.8", ""):
            with self.assertRaisesRegex(signin.SetupError, "IP address"):
                invitation.invite(self.sam, {"Host": host})
        signin.switch(True)
        self.assertIn("/-/-", invitation.invite(self.sam, {"Host": "localhost:8780"})["text"], "outside it needs none")

    def test_the_answer_got_lost(self):
        secret = self.code()[1]
        first = self.come(secret)
        self.assertEqual(self.come(secret), first)
        self.at_home("/api/outside/invite", {"take_back": self.said["id"]})  # the window closes
        self.assertEqual(self.come(secret), first)
        self.code()  # another one is made
        self.assertEqual(self.come(secret), first)
        self.assertEqual(self.come(secret, secrets.token_urlsafe(32)), "used")
        self.assertEqual(len(self.listed()), 1)
        with mock.patch.object(invitation.time, "monotonic", return_value=time.monotonic() + 901):
            self.assertEqual(self.come(secret), "used")
        invitation.remove(first["device"])
        self.assertEqual(self.come(secret), "used", "it does not come back that way")

    def test_asked_outside_first_and_then_at_home(self):
        secret = self.code()[1]
        status, first = self.join(secret)
        self.assertEqual(status, 200)
        said = self.come(secret)
        self.assertEqual((said["device"], said["away"]), (first["device"], True))
        self.assertEqual(self.come(secret, secrets.token_urlsafe(32)), "used")

    def test_who_was_removed_is_answered_outside_as_before(self):
        secret = self.code()[1]
        invitation.remove(self.join(secret)[1]["device"])
        self.assertEqual(self.join(secret)[1]["why"], "used")
        self.restart()
        self.assertEqual(self.join(secret)[1]["why"], "unknown")
        again = self.join(self.code()[1])
        self.assertEqual(again[0], 200, "with the key it had, and a new invitation")
        self.assertEqual(self.asks(again[1]["device"]), "in")

    def test_settings_that_cannot_be_read_are_not_off(self):
        (config.DATA_DIR / "google-signin.json").write_text("{")
        self.assertEqual(self.at_home("/api/outside/invite", {"profile": self.sam})[0], 500)

    def test_who_has_not_seen_the_code(self):
        """Somebody who reads along, or stands in between, has the two hashes and what is covered."""
        secret = self.code()[1]
        right = self.body(secret, self.key, self.server)
        wrong = [{x: secrets.token_hex(32)} for x in ("key", "covered", "check")] + [{"device": "Another"}, {"device": None}, {"device": "\ud800"}]
        wrong += [{"key": self.key}, {"key": right["invitation"]}, {"check": right["check"].upper()}, {"check": None}, {"covered": right["covered"][:-2]}]
        for change in wrong:
            status, said = self.at_home("/api/outside/join", {**right, **change})
            self.assertEqual((status, said["why"]), (400, "unclear"), change)
        self.assertEqual(self.at_home("/api/outside/join", self.body(secret, self.key, "0" * 32))[1]["why"], "unclear", "of another server")
        self.assertEqual(self.at_home("/api/outside/join", {**right, "invitation": "0" * 64})[1]["why"], "unknown")
        self.assertEqual(
            self.ask(self.home, "POST", "/api/outside/join", json.dumps(right), Content_Type="application/json", X_Forwarded_For="8.8.8.8")[0], 403
        )
        self.assertIn(self.ask(self.door, "POST", "/api/outside/join", json.dumps(right), Content_Type="application/json")[0], (401, 403))
        self.assertEqual(self.listed(), [])
        self.assertIsInstance(self.come(secret), dict, "none of that used it up")

    def test_everybody_at_once_and_one_is_in(self):
        secret, got = self.code()[1], []
        many = [threading.Thread(target=lambda: got.append(self.come(secret, secrets.token_urlsafe(32)))) for _ in range(8)]
        for t in many:
            t.start()
        for t in many:
            t.join()
        self.assertEqual(sorted(x if isinstance(x, str) else "in" for x in got), ["in"] + ["used"] * 7)

    def test_it_could_not_be_written_down(self):
        for away in (True, False):
            if not away:
                self.closed()
            secret, key = self.code()[1], secrets.token_urlsafe(32)
            with mock.patch.object(signin, "_save", side_effect=OSError("full")):
                self.assertEqual(self.come(secret, key), "trouble")
            self.assertEqual([d for d in self.listed() if d[1] is not away], [])
            self.assertEqual(self.come(secret, key)["away"], away, "it is still good")

    def test_there_is_room_for_so_many(self):
        self.closed()
        secret = self.code()[1]
        with mock.patch.object(invitation, "MOST_DEVICES", 0):
            self.assertEqual(self.come(secret), "later")
            with self.assertRaisesRegex(signin.SetupError, "remove one"):
                self.code()

    def test_one_that_comes_again_has_one_place(self):
        """In at home, and now with a code for outside too."""
        self.closed()
        first, key = self.come(self.code()[1]), self.key
        signin.switch(True)
        door.follow()
        secret, self.key = self.code()[1], secrets.token_urlsafe(32)
        said = self.come(secret, before=(first["device"], key))
        self.assertEqual(self.listed(), [("Kitchen tablet", False)])
        self.assertEqual(self.come(secret, before=(first["device"], key)), said, "the same again")
        self.assertEqual((self.asks(first["device"]), self.asks(said["device"])), ("no_device", "in"), "nobody removed it")
        other = secrets.token_urlsafe(32)
        self.assertIsInstance(self.come(self.code()[1], other, before=(said["device"], secrets.token_urlsafe(32))), dict)
        self.assertEqual((len(self.listed()), self.asks(said["device"])), (2, "in"), "nobody takes the place of another")

    def test_removed_is_said_with_a_proof(self):
        said = self.come(self.code()[1])
        for again in (False, True):
            if again:
                self.restart()
            else:
                with mock.patch.object(signin, "_save", side_effect=OSError("full")):
                    self.assertEqual(self.at_home("/api/outside/device", {"id": said["device"], "remove": True})[0], 500)
                self.assertEqual(self.asks(said["device"]), "removed", "also when that could not be written down")
                invitation._save()
            self.assertEqual(self.asks(said["device"]), "removed")
            self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out")
        with self.assertRaises(invitation.Refused) as no:
            invitation.prove(said["device"], self.key, self.HOME, self.AT, "192.168.1.30")
        self.assertEqual((no.exception.why, no.exception.more), ("no_proof", {}), "one that does not ask for it hears what it always did")
        self.assertNotIn(self.key, (config.DATA_DIR / "devices.json").read_text())
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 400 * 86400):
            self.assertEqual(self.asks(said["device"]), "removed", "however long ago")

    def test_who_is_remembered(self):
        with mock.patch.object(invitation, "MOST_GONE", 2):
            gone = []
            for _ in range(3):
                self.key = secrets.token_urlsafe(32)
                gone.append((self.come(self.code()[1])["device"], self.key))
                invitation.remove(gone[-1][0])
            self.assertEqual([self.asks(*g) for g in gone], ["no_device", "removed", "removed"], "the last ones")
        self.key = secrets.token_urlsafe(32)
        said = self.come(self.code()[1])
        self.assertEqual(self.dev_get("/auth/out", method="POST")[0], 200)
        self.assertEqual(self.asks(said["device"]), "no_device", "it left by itself")

    def test_everybody_out(self):
        away = self.come(self.code()[1])["device"], self.key
        with mock.patch.object(signin, "is_on", return_value=False):
            key = secrets.token_urlsafe(32)
            home = self.come(self.code()[1], key)["device"], key
        self.assertEqual(self.at_home("/api/outside/browsers/remove", {"all": True})[0], 200)
        self.assertEqual((self.asks(*away), self.asks(*home)), ("removed", "in"), "who comes in from outside")
        with mock.patch.object(admins, "locked", return_value=False):
            self.assertEqual(self.at_home("/api/outside/device", {"remove_all": True})[0], 200)
        self.assertEqual(self.asks(*home), "removed")

    def test_without_a_pin_only_those_for_home(self):
        away = self.come(self.code()[1])["device"]
        with mock.patch.object(admins, "locked", return_value=False):
            self.assertEqual(self.outside()["devices"], [])
            self.assertEqual(self.asks(away), "no_proof", "nobody can see it in the list, or remove it")
            for change in ({"id": away, "remove": True}, {"id": away, "name": "x"}, {"remove_all": True}):
                self.at_home("/api/outside/device", change)
            self.assertEqual(self.at_home("/api/outside/device", {"id": away, "name": "x"})[0], 400)
        self.assertEqual((self.listed(), self.asks(away)), ([("Kitchen tablet", False)], "in"))

    def test_it_is_not_known_or_cannot_be_told(self):
        self.assertEqual(self.asks("0" * 16), "no_device")
        said = self.come(self.code()[1])
        for what in (
            mock.patch.object(invitation, "_kept", side_effect=OSError), mock.patch.object(profiles, "exists", return_value=False),
            mock.patch.object(database, "server_id", side_effect=sqlite3.OperationalError),
        ):  # fmt: skip
            with what:
                self.assertEqual(self.asks(said["device"]), "no_proof")
        self.assertEqual(self.asks("0" * 16, own=("172.17.0.2", 8780)), "no_device")
        self.assertEqual(self.asks("0" * 16, own=("127.0.0.1", 8780)), "no_proof")
        waits = {"invitation": signin._hash(self.code()[1]), "key": signin._hash(secrets.token_urlsafe(32)), "device": "Hall"}
        self.assertEqual(self.at_home("/api/outside/reserve", waits)[0], 200)
        (one,) = (d["id"] for d in invitation.public()["devices"] if d["waits"])
        self.assertEqual(self.asks(one), "no_proof")

    def test_a_use_at_home_is_a_use(self):
        away = self.come(self.code()[1])["device"]
        self.closed()
        key = secrets.token_urlsafe(32)
        home = self.come(self.code()[1], key)["device"]
        mine = lambda key: lambda random, at: proof(key, random, at, self.server, "here")  # noqa: E731
        used = lambda device: next(d["used"] for d in invitation.public()["devices"] if d["id"] == device)  # noqa: E731
        for device, k in ((away, self.key), (home, key)):
            before = used(device)
            with mock.patch.object(invitation.time, "time", return_value=time.time() + 80 * 86400):
                self.assertEqual((self.asks(device, k), used(device)), ("in", before))
                self.assertEqual((self.asks(device, k, mine=mine(secrets.token_urlsafe(32))), used(device)), ("in", before), "not its own")
                self.assertEqual((self.asks(device, k, mine=mine(k)), used(device)), ("in", int(time.time())))
        for device, k, counts in ((away, self.key, False), (home, key, True)):
            before = used(device)
            with mock.patch.object(invitation.time, "time", return_value=time.time() + 300 * 86400):
                self.assertEqual(self.asks(device, k, mine=mine(k)), "in")
                self.assertEqual(used(device) != before, counts, "its days outside are over; at home there are none")
                self.assertEqual(next(d["unused"] for d in invitation.public()["devices"] if d["id"] == device), not counts)

    def test_a_version_from_before_wrote_the_file(self):
        self.closed()
        home = self.come(self.code()[1])["device"]
        f = config.DATA_DIR / "devices.json"
        f.write_text(json.dumps({k: v for k, v in json.loads(f.read_text()).items() if k in ("devices", "waiting", "signed")}))
        self.restart()
        self.assertEqual((self.asks(home), self.listed()), ("no_device", []))


class ProofTest(DeviceTest):
    """A device that came in outside asks at home whether this is its server."""

    AT = "192.168.1.20:8780"

    def setUp(self):
        super().setUp()
        self.random = secrets.token_urlsafe(32)
        self.device = self.join(self.invite())[1]["device"]

    def ask_for(self, own=("192.168.1.20", 8780), who="192.168.1.30", **other) -> str:
        """The proof, or why not."""
        said = {"device": self.device, "random": self.random, "at": self.AT, **other}
        try:
            return invitation.prove(said["device"], said["random"], said["at"], own, who)["proof"]
        except invitation.Refused as e:
            return e.why

    def test_the_cases(self):
        for c in CASES["proof"]["cases"]:
            self.assertEqual((invitation.shared(c["key"]), proof(*(c[k] for k in ("key", "random", "at", "server")))), (c["shared"], c["proof"]))
            d = {"id": "case", "name": "A", "profile": self.sam, "made": 0, "used": int(time.time()), "shared": c["shared"]}
            invitation._save({signin._hash(c["key"]): d})
            ip, _, port = c["at"].partition(":")
            with mock.patch.object(database, "server_id", return_value=c["server"]):
                self.assertEqual(self.ask_for((ip, int(port)), device="case", random=c["random"], at=c["at"]), c["proof"])

    def test_the_right_server_proves_it(self):
        self.assertEqual(self.ask_for(), proof(self.key, self.random, self.AT, database.server_id()))
        kept = (config.DATA_DIR / "devices.json").read_text()
        self.assertNotIn(self.key, kept)
        self.assertNotIn(invitation.shared(self.key), json.dumps(invitation.public()))

    def test_no_proof_and_never_why(self):
        for wrong in (
            {"at": "192.168.1.21:8780"}, {"at": "192.168.1.20:80"}, {"at": "192.168.1.20"}, {"at": "nas.local:8780"}, {"at": self.AT + "\n"}, {"at": None},
            {"own": ("192.168.1.21", 8780)}, {"own": ("172.17.0.2", 8780)}, {"own": ("127.0.0.1", 8780)}, {"own": ("8.8.8.8", 80), "at": "8.8.8.8:80"},
            {"own": ("127.0.0.1", 8780), "at": "127.0.0.1:8780"}, {"device": "0" * 16}, {"device": None}, {"device": ["a"]}, {"random": "short"},
            {"random": None},
        ):  # fmt: skip
            invitation._asked.clear()
            self.assertEqual(self.ask_for(**wrong), "no_proof", wrong)
        invitation._asked.clear()
        for what in (
            mock.patch.object(profiles, "exists", return_value=False), mock.patch.object(invitation, "_kept", side_effect=OSError),
            mock.patch.object(profiles, "exists", side_effect=sqlite3.OperationalError),
            mock.patch.object(database, "server_id", side_effect=sqlite3.OperationalError),
        ):  # fmt: skip
            with what:
                self.assertEqual(self.ask_for(), "no_proof")
        self.assertNotEqual(self.ask_for(), "no_proof")
        with mock.patch.object(invitation, "_save", side_effect=OSError), self.assertRaises(OSError):
            invitation.remove(self.device)
        self.assertEqual(self.ask_for(), "no_proof", "removed, also when that could not be written down")
        self.at_home("/api/outside/device", {"id": self.device, "remove": True})
        self.assertEqual(self.ask_for(), "no_proof")

    def test_one_that_never_leaves_home(self):
        right = proof(self.key, self.random, self.AT, database.server_id())
        with mock.patch.object(signin, "is_on", return_value=False):
            self.assertEqual(self.ask_for(), right, "the port for outside is closed")
            with mock.patch.object(admins, "locked", return_value=False):
                self.assertEqual(self.ask_for(), "no_proof", "without a PIN nobody can see it in the list, or remove it")
        kept = (config.DATA_DIR / "devices.json").read_text()
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 91 * 86400):
            self.assertEqual(self.ask_for(), right)
            self.assertEqual((config.DATA_DIR / "devices.json").read_text(), kept, "it is no use of the key")
            self.assertEqual([(d["id"], d["unused"]) for d in invitation.public()["devices"]], [(self.device, True)])
            self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "trouble", "it does not get in; and the clock may be wrong")
            self.assertEqual(self.ask_for(), right)
        there = (config.DATA_DIR / "devices.json").read_text()
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 99 * 86400):
            self.assertEqual(self.dev_get("/api/albums")[1]["X-Wax-Why"], "signed_out")
            self.assertEqual((self.ask_for(), invitation.public()["devices"]), ("no_proof", []), "gone for good")
            (config.DATA_DIR / "devices.json").write_text(there)
            self.assertEqual(self.ask_for(), right)
            self.at_home("/api/outside/device", {"id": self.device, "remove": True})
            self.assertEqual((self.ask_for(), invitation.public()["devices"]), ("no_proof", []))

    def test_whoever_gets_a_proof_is_listed_when_a_file_is_away(self):
        secret, key = self.invite(), secrets.token_urlsafe(32)
        self.at_home("/api/outside/reserve", {"invitation": signin._hash(secret), "key": signin._hash(key), "device": "Hall"})
        listed = {d["id"] for d in invitation.public()["devices"]}
        self.assertEqual(len(listed), 2)
        right, there = self.ask_for(), config.DATA_DIR / "google-signin.json"
        for broken in ("{", None):
            there.write_text(broken) if broken else there.unlink()
            self.assertEqual((self.ask_for(), {d["id"] for d in invitation.public()["devices"]}), (right, listed), broken)
        with mock.patch.object(invitation, "_waiting", side_effect=OSError):
            self.assertEqual([d["id"] for d in invitation.public()["devices"]], [self.device])
        for one in listed:
            self.assertEqual(self.at_home("/api/outside/device", {"id": one, "remove": True})[0], 200)
        self.assertEqual((self.ask_for(), invitation.public()["devices"]), ("no_proof", []))

    def test_who_took_it_at_home_and_was_never_outside(self):
        secret, key = self.invite(), secrets.token_urlsafe(32)
        said = {"invitation": signin._hash(secret), "key": signin._hash(key), "device": "Hall"}
        self.assertEqual(self.at_home("/api/outside/reserve", said)[0], 200)
        (waits,) = (d["id"] for d in invitation.public()["devices"] if d["waits"])
        self.assertEqual(self.ask_for(device=waits), "no_proof")
        self.assertEqual(self.join(secret, key)[0], 200)
        self.assertEqual(self.ask_for(device=waits), proof(key, self.random, self.AT, database.server_id()))

    def test_one_that_came_in_with_a_version_before(self):
        k = signin._hash(self.key)
        for broken in ({}, {"shared": None}, {"shared": "f" * 63}, {"shared": "f" * 64}):
            invitation._noted.clear()
            invitation._save({k: {**{x: v for x, v in invitation._devices()[k].items() if x != "shared"}, **broken}})
            self.assertNotEqual(self.ask_for(), proof(self.key, self.random, self.AT, database.server_id()))
            self.assertEqual(self.dev_get("/api/albums")[0], 200)  # from outside, with its key
            self.assertEqual(self.ask_for(), proof(self.key, self.random, self.AT, database.server_id()))
        with mock.patch.object(invitation, "_save") as saved:
            invitation._noted.clear()
            self.assertEqual(self.dev_get("/api/albums")[0], 200)
            saved.assert_not_called()  # once is enough

    def test_so_many_questions(self):
        self.assertEqual([self.ask_for() for _ in range(11)].count("later"), 1)
        self.assertNotEqual(self.ask_for(who="192.168.1.31"), "later", "another one is not kept waiting")
        with mock.patch.object(invitation.time, "monotonic", return_value=time.monotonic() + 61):
            self.assertNotEqual(self.ask_for(), "later")
            self.assertEqual(len(invitation._asked), 1, "who asked long ago is forgotten")
        invitation._asked.clear()
        start, got = time.monotonic(), []
        for after in (0, 0, 0, 0, 0, 50, 50, 50, 50, 50, 55, 61, 61, 61, 61, 61, 61):
            with mock.patch.object(invitation.time, "monotonic", return_value=start + after):
                got.append(self.ask_for() != "later")
        self.assertEqual(got, [True] * 10 + [False] + [True] * 5 + [False], "ten in any minute")

    def test_over_the_wire(self):
        at = "{}:{}".format(*self.home)
        said = {"device": self.device, "random": self.random, "at": at}
        self.assertEqual(self.at_home("/api/outside/prove", said)[1]["why"], "no_proof", "this machine itself is no address of a home")
        with mock.patch.object(invitation, "home_address", lambda h: h["Host"]):
            self.assertEqual(self.at_home("/api/outside/prove", said), (200, {"proof": proof(self.key, self.random, at, database.server_id())}))
            other = {**said, "at": "192.168.1.20:8780"}  # what a request says of itself counts for nothing
            self.assertEqual(self.at_home("/api/outside/prove", other, Host="192.168.1.20:8780")[0], 404)
            self.assertEqual(self.at_home("/api/outside/prove", said, X_Forwarded_For="203.0.113.9")[0], 403)
            status, _, answer = self.ask(self.door, "POST", "/api/outside/prove", json.dumps(said), Content_Type="application/json", X_Wax_Key=self.key)
            self.assertNotEqual(status, 200, answer)
        self.assertIn("proves", json.loads(self.ask(self.home, "GET", "/api/hello")[2])["can"])


for name in [n for n in dir(test_outside.OutsideTest) if n.startswith("test_")]:
    setattr(DeviceTest, name, None)  # those of the place it borrows
for name in [n for n in vars(DeviceTest) if n.startswith("test_")]:
    setattr(AtHomeTest, name, None)
    setattr(JoinTest, name, None)
    setattr(ProofTest, name, None)

if __name__ == "__main__":
    unittest.main()
