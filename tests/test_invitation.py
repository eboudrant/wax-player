"""An invitation lets a device in at the port for outside, with a key of its own (server/invitation.py)."""

import contextlib
import hashlib
import hmac
import http.client
import json
import re
import secrets
import socket
import sqlite3
import tempfile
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


class WhoIsWhoTest(unittest.TestCase):
    """The same rules, on the file of devices alone: no port, no browser."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        invitation.forget()
        self.addCleanup(invitation.forget)
        self.now = time.time()
        for obj, name, value in (
            (config, "DATA_DIR", Path(tmp.name)),
            (signin, "is_on", lambda d=None: True),
            (signin, "still", lambda address, mark: {"profile": "p"}),
            (signin, "is_on_list", lambda address, mark: True),
            (profiles, "exists", lambda p: True),
            (profiles, "public", lambda: [{"id": "p", "name": "Pat", "color": "#000"}]),
            (database, "server_id", lambda: "server"),
        ):
            patch = mock.patch.object(obj, name, value)
            patch.start()
            self.addCleanup(patch.stop)

    def device(self, i="a", **more):
        return {"id": i, "name": "Phone", "profile": "p", "made": 1, "used": self.now, "address": "kim@example.com", "mark": "m", **more}

    def waiting(self, i="w", invitation_="f" * 64, **more):
        return {"id": i, "name": "Player", "profile": "p", "made": 1, "ends": self.now + 100, "invitation": invitation_, "opened": " ", **more}

    def why(self, what, *args):
        with self.assertRaises(invitation.Refused) as e:
            what(*args)
        return e.exception.why

    def test_the_text_says_home_only_with_both_halves(self):
        for home, server in (("192.168.1.2:80", ""), ("", "abc")):
            self.assertTrue(invitation.text("n", "s", home, server).endswith("/s/-/-"))

    def test_one_device_anew_or_gone_leaves_the_others(self):
        invitation._save({"a": self.device(), "b": self.device("b")}, signed={"a": self.device(), "b": self.device("b")})
        invitation._note("a", self.device(name="New"))
        self.assertEqual([d["name"] for d in invitation._devices().values()], ["New", "Phone"])
        invitation._note("a", None)
        self.assertEqual((list(invitation._devices()), list(invitation._signed())), (["b"], ["b"]))

    def test_one_that_is_removed_or_over_leaves_room_to_wait(self):
        waiting = {"a": self.waiting(), "b": self.waiting(ends=1)}
        invitation._ended.add("a")
        with mock.patch.object(invitation, "MOST_WAITING", 1), mock.patch.object(invitation, "_still_for", return_value=True):
            self.assertFalse(invitation._many_wait(waiting))
            invitation._ended.clear()
            self.assertTrue(invitation._many_wait(waiting))

    def test_why_there_can_be_no_invitation(self):
        for locked, words in ((True, "Open to the outside"), (False, signin.PIN_FIRST)):
            with mock.patch.object(signin, "is_on", return_value=False), mock.patch.object(admins, "locked", return_value=locked):
                with self.assertRaisesRegex(signin.SetupError, re.escape(words)):
                    invitation.invite("p", {})

    def test_what_became_of_an_old_invitation_is_told_by_its_own_hash(self):
        invitation._over.extend([("one", "used"), ("two", "old")])
        self.assertEqual([invitation._find(h, {})[0] for h in ("one", "two", "three")], ["used", "old", "unknown"])

    def test_an_invitation_taken_at_home_says_why_before_who_asks(self):
        a, b = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        w = self.waiting(invitation_=signin._hash(a), ends=1)
        invitation._save(waiting={signin._hash(b): w})
        self.assertEqual(self.why(invitation.redeem, a, secrets.token_urlsafe(32), "x"), "old")

    def test_a_key_that_is_in_is_answered_again_only_for_an_invitation_that_is_spent(self):
        secret, key = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        k = signin._hash(key)
        invitation._save({k: self.device()})
        with mock.patch.object(invitation, "_find", return_value=("", {}, "")):
            self.assertEqual(self.why(invitation.redeem, secret, key, "x"), "unclear", "one that is still good wants a new key")
        invitation._over.append((signin._hash(secret), "used"))
        self.assertEqual(invitation.redeem(secret, key, "x")["device"], "a", "the same again")
        invitation._save({k: self.device(used=1)})
        self.assertEqual(self.why(invitation.redeem, secret, key, "x"), "used", "too long not used")
        invitation._save({k: self.device()})
        invitation._ended.add(k)
        self.assertEqual(self.why(invitation.redeem, secret, key, "x"), "used", "removed")

    def test_a_person_lets_in_only_a_key_that_is_nowhere(self):
        for where in ("devices", "waiting", "ended"):
            invitation.forget()
            key = secrets.token_urlsafe(32)
            k = signin._hash(key)
            invitation._save({}, {}, {})
            if where == "ended":
                invitation._ended.add(k)
            else:
                invitation._save(**{where: {k: self.device() if where == "devices" else self.waiting()}})
            self.assertEqual(self.why(invitation.let_in, "kim@example.com", "m", "Phone", key, "c"), "unclear", where)

    def test_only_this_persons_live_devices_count_against_how_many(self):
        signed = {
            "a": self.device(),
            "other": self.device(address="lee@example.com"),
            "before": self.device(mark="old"),
            "out": self.device(),
            "idle": self.device(used=1),
        }
        invitation._save(signed=signed)
        invitation._ended.add("out")
        for most, many in ((1, True), (2, False)):
            with mock.patch.object(invitation, "MOST_SIGNED", most):
                self.assertEqual(invitation.has_many("kim@example.com", "m"), many, most)

    def test_a_key_that_is_here_takes_no_invitation_at_home(self):
        given, k = "a" * 64, "b" * 64
        with mock.patch.object(invitation, "_find", return_value=("", {}, "")), mock.patch.object(invitation, "_take") as take:
            for where in ("devices", "waiting", "signed", "ended"):
                invitation.forget()
                invitation._save({}, {}, {})
                if where == "ended":
                    invitation._ended.add(k)
                else:
                    invitation._save(**{where: {k: self.waiting() if where == "waiting" else self.device()}})
                self.assertEqual(self.why(invitation.reserve, given, k, "x"), "unclear", where)
        take.assert_not_called()

    def test_the_same_code_again_is_answered_only_for_the_same_hashes_and_in_time(self):
        given, k = "a" * 64, "b" * 64
        with mock.patch.object(invitation, "_still_for", return_value=True):
            for w, ended in (
                (self.waiting(invitation_="c" * 64), False),
                (self.waiting(invitation_=given), True),
                (self.waiting(invitation_=given, ends=1), False),
            ):
                invitation.forget()
                invitation._save(waiting={k: w})
                if ended:
                    invitation._ended.add(k)
                self.assertEqual(self.why(invitation.take_typed, "0" * invitation.DIGITS, given, k, "x"), "unclear", (w, ended))

    def test_signing_out_writes_when_any_list_had_the_key(self):
        for where in ("devices", "waiting", "signed"):
            invitation.forget()
            invitation._save({}, {}, {})
            invitation._save(**{where: {"k": self.waiting() if where == "waiting" else self.device()}})
            invitation.leave("k")
            self.assertNotIn('"k"', (config.DATA_DIR / invitation.FILE).read_text(), where)
        with mock.patch.object(signin, "_save") as save:
            invitation.leave("nobody")
        save.assert_not_called()

    def test_a_person_who_is_taken_off_the_list_takes_only_their_own(self):
        invitation._save(signed={"a": self.device(), "b": self.device("b", address="lee@example.com")})
        invitation.leave_person("nobody@example.com")
        self.assertEqual(list(invitation._signed()), ["a", "b"])
        invitation.leave_person(" KIM@example.com ")
        self.assertEqual(list(invitation._signed()), ["b"])

    def test_the_mark_of_new_goes_only_when_seen_and_a_persons_profile_only_with_them(self):
        invitation._save({"a": self.device("a", new=True)}, signed={"s": self.device("s", new=True)})
        invitation.change("a", name="Desk")
        self.assertTrue(invitation._devices()["a"]["new"])
        invitation.change("a", profile="p")
        invitation.change("s", name="Car")
        self.assertEqual(invitation._signed()["s"]["name"], "Car")
        with self.assertRaisesRegex(signin.SetupError, "person"):
            invitation.change("s", profile="p")
        invitation.change("a", seen=True)
        self.assertNotIn("new", invitation._devices()["a"])
        self.assertTrue(invitation._signed()["s"]["new"])

    def test_a_removed_device_of_a_person_is_not_shown(self):
        invitation._save(signed={"a": self.device(), "b": self.device("b")})
        invitation._ended.add("a")
        self.assertEqual([d["id"] for d in invitation.public()["devices"]], ["b"])


class DeviceTest(test_outside.OutsideTest):
    def setUp(self):
        super().setUp()
        invitation.forget()
        signin._ended.clear()  # the browsers here have the same keys in every test
        self.addCleanup(signin._ended.clear)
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
        self.assertEqual((status, "Open to the outside" in said["error"]), (400, True))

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

    def test_a_sign_out_that_could_not_be_written_down_is_asked_for_again(self):
        """The line is in the file still, so it would be back after a restart: "signed out" is only said when it is so."""
        key, other = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        for k in (key, other):
            self.join(self.invite(), k)
        out = lambda k: self.dev_get("/auth/out", k, "POST")[0]  # noqa: E731
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual([out(key), out(key)], [500, 500])
        self.assertEqual(self.dev_get("/api/albums", key)[0], 401, "out all the same")
        self.assertIn(signin._hash(key), invitation._devices())
        self.assertEqual([out(key), out(key)], [200, 401])
        invitation._ended.clear()  # as after a restart
        self.assertEqual([self.dev_get("/api/albums", k)[0] for k in (key, other)], [401, 200])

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

    def idle(self) -> dict[str, bool]:
        status, _, said = self.ask(self.home, "GET", "/api/outside")
        self.assertEqual(status, 200)
        state = json.loads(said)
        return {x["id"]: x["idle"] for x in state["browsers"] + state["devices"]}

    def aged(self, days: dict[str, float]) -> None:
        """Devices as if they were used so many days ago."""
        kept = invitation._devices()
        invitation._save({k: {**d, "used": time.time() - days.get(d["id"], 0) * 86400} for k, d in kept.items()})

    def test_who_was_not_used_for_thirty_days(self):
        old, new, long = (self.join(self.invite(), secrets.token_urlsafe(32))[1]["device"] for _ in range(3))
        browsers = [b["id"] for b in signin.public()["browsers"]]
        self.assertEqual(set(self.idle().values()), {False})
        self.aged({old: 30.1, new: 29.9, long: 95})
        self.assertEqual(self.idle(), {old: True, new: False, long: True, **dict.fromkeys(browsers, False)})
        for ids in (None, "x", [1], {"a": 1}):
            self.assertEqual(self.at_home("/api/outside/idle/remove", {"ids": ids})[0], 400, ids)
        status, state = self.at_home("/api/outside/idle/remove", {"ids": [old, new, "nobody", *browsers]})
        self.assertEqual((status, {d["id"] for d in state["devices"]}), (200, {new, long}), "only one that was named, and is idle")
        self.assertEqual(len(state["browsers"]), len(browsers))
        self.assertEqual(self.ask(self.door, "POST", "/api/outside/idle/remove", "{}", Content_Type="application/json")[0], 401)

    def test_browsers_too_and_none_while_the_clock_is_behind(self):
        device = self.join(self.invite())[1]["device"]
        lines = [*self.idle()]
        now = time.time()
        with mock.patch.object(invitation.time, "time", return_value=now - 40 * 86400):
            self.assertEqual(set(self.idle().values()), {False})
            invitation.remove_idle(lines)
        self.assertEqual([*self.idle()], lines)
        with mock.patch.object(invitation.time, "time", return_value=now + 40 * 86400):
            self.assertEqual(set(self.idle().values()), {True})
            self.assertGreater(len(signin.public()["browsers"]), 1)
            with mock.patch.object(signin, "_save", side_effect=OSError("full")):
                self.assertEqual(self.at_home("/api/outside/idle/remove", {"ids": lines})[0], 500)
            self.assertEqual(self.idle(), {}, "one list that cannot be written down keeps nobody of the other in")
        self.assertNotIn(device, self.idle())

    def test_one_that_waits_is_not_idle(self):
        invitation.reserve(signin._hash(self.invite()), signin._hash(self.key), "Kitchen tablet")
        kept = invitation._waiting()
        invitation._save(waiting={k: {**w, "made": time.time() - 40 * 86400, "ends": time.time() + 86400} for k, w in kept.items()})
        (which,) = [d["id"] for d in invitation.public()["devices"]]
        self.assertIs(self.idle()[which], False)
        invitation.remove_idle([which])
        self.assertIn(which, self.idle())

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

    def why(self, what, *args) -> str:
        with self.assertRaises(invitation.Refused) as e:
            what(*args)
        return e.exception.why

    def in_with_a_person(self, key=None, code="c") -> str:
        """A device that Kim let in, as server/letin.py does it: its key's hash."""
        invitation.let_in(test_outside.KIM, "m", "Phone", key or self.key, code)
        return signin._hash(key or self.key)

    def test_a_key_that_is_here_comes_in_no_second_time(self):
        k = self.in_with_a_person()
        self.assertEqual(self.why(invitation.let_in, test_outside.KIM, "m", "Phone", self.key, "c"), "unclear")
        self.assertEqual(self.join(self.invite())[1]["why"], "unclear", "nor by an invitation")
        self.assertEqual(list(invitation._signed()), [k])
        self.assertEqual(invitation._devices(), {})
        other = secrets.token_urlsafe(32)
        self.assertEqual(self.why(invitation.let_in, test_outside.KIM, "another mark", "Phone", other, "c"), "unknown")
        with mock.patch.object(invitation, "MOST_SIGNED", 1):
            self.assertEqual(self.why(invitation.let_in, test_outside.KIM, "m", "Phone", other, "c"), "full")
        self.assertEqual(len(invitation._signed()), 1)

    def test_the_same_again_is_answered_only_to_who_came_with_that_code(self):
        k = self.in_with_a_person()
        self.assertEqual(invitation.came_with("c", k)["device"], invitation._signed()[k]["id"])
        self.assertIsNone(invitation.came_with("another", k))
        self.assertIsNone(invitation.came_with("c", "0" * 64))
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 91 * 86400):
            self.assertIsNone(invitation.came_with("c", k))
        with mock.patch.object(signin, "still", return_value=None):
            self.assertIsNone(invitation.came_with("c", k))
        with mock.patch.object(invitation, "_signed", side_effect=OSError):
            self.assertEqual(self.why(invitation.came_with, "c", k), "trouble")
        invitation._ended.add(k)
        self.assertIsNone(invitation.came_with("c", k))

    def test_nothing_is_redeemed_while_the_port_is_not_on(self):
        secret = self.invite()
        with mock.patch.object(signin, "is_on", return_value=False):
            self.assertEqual(self.why(invitation.redeem, secret, self.key, "A"), "trouble")
        self.assertEqual(invitation._devices(), {})
        self.assertEqual(self.join(secret)[0], 200)

    def test_an_old_answer_is_not_given_again_to_a_key_that_ran_out(self):
        secret = self.invite()
        self.join(secret)
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 91 * 86400):
            self.assertEqual(self.why(invitation.redeem, secret, self.key, "A"), "used")

    def test_only_whole_entries_of_the_file_count(self):
        good = {"id": "a", "name": "A", "profile": self.sam, "used": 1}
        bad = {"x": "no object", "y": {**good, "used": "1"}, "z": {**good, "name": None}}
        signin._save(invitation.FILE, {"devices": {"k": good, **bad}})
        self.assertEqual(invitation._devices(), {"k": good})
        signin._save(invitation.FILE, {"devices": []})
        with self.assertRaises(signin.Unreadable):
            invitation._devices()

    def test_a_key_that_is_removed_while_it_is_late_is_signed_out(self):
        k = signin._hash(self.key)
        now = time.time()
        old = {"id": "a", "name": "A", "profile": self.sam, "used": now - 100 * 86400}
        self.assertTrue(invitation._late(k, old), "not in the file any more")
        invitation._save({k: old})
        with mock.patch.object(invitation, "_note", side_effect=OSError):
            self.assertFalse(invitation._late(k, old), "not sure: it keeps its key")
        self.assertFalse(invitation._late(k, old))
        late = invitation._devices()[k]["late"]
        self.assertAlmostEqual(late, now, delta=5)
        self.assertFalse(invitation._late(k, {**old, "late": late}), "not for a week")
        self.assertFalse(invitation._late(k, {**old, "late": late + 10 * 86400}), "a clock that was ahead: the week begins anew")
        self.assertIn(k, invitation._devices())
        self.assertFalse(invitation._late(k, {**old, "used": now + 100 * 86400}), "used in the future: the clock is behind")
        self.assertTrue(invitation._late(k, {**old, "late": late - invitation.LATE - 1}))
        self.assertEqual(invitation._devices(), {})

    def test_the_last_use_is_written_now_and_then(self):
        self.join(self.invite())
        k = signin._hash(self.key)
        invitation._noted.clear()
        later = time.time() + signin.USED_EVERY + 60
        with mock.patch.object(invitation.time, "time", return_value=later):
            with mock.patch.object(signin, "_save", side_effect=OSError("full")):
                invitation.used(k)  # no error for who asked
            with mock.patch.object(invitation, "_note", side_effect=AssertionError("again at once")):
                invitation.used(k)
            invitation._noted.clear()
            invitation.used(k)
            self.assertEqual(invitation._devices()[k]["used"], int(later))
        with mock.patch.object(invitation, "_note", side_effect=AssertionError("written")):
            invitation.used("0" * 64)
            invitation._noted.clear()
            with mock.patch.object(invitation.time, "time", return_value=later + 1):
                invitation.used(k)
            invitation._ended.add(k)
            with mock.patch.object(invitation.time, "time", return_value=later + 2 * signin.USED_EVERY):
                invitation.used(k)

    def test_a_sign_out_that_cannot_be_written_down_is_said(self):
        self.join(self.invite())
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            status = self.dev_get("/auth/out", method="POST", body="{}", Content_Type="application/json")[0]
        self.assertEqual(status, 500)
        self.assertEqual(self.dev_get("/api/albums")[0], 401, "out all the same")

    def test_a_device_that_signs_out_while_nothing_can_be_told_hears_so(self):
        with mock.patch.object(invitation, "give_up", side_effect=invitation.Refused("trouble")):
            status, headers, said = self.dev_get("/auth/out", method="POST", body="{}", Content_Type="application/json")
        self.assertEqual((status, headers["X-Wax-Why"]), (503, "trouble"))
        with mock.patch.object(invitation, "give_up", side_effect=OSError("full")):
            status = self.dev_get("/auth/out", method="POST", body="{}", Content_Type="application/json")[0]
        self.assertEqual(status, 500)

    def test_an_error_of_ours_tells_a_device_trouble_and_leads_it_nowhere(self):
        self.join(self.invite())
        with mock.patch.object(invitation, "name_of", side_effect=RuntimeError):
            status, headers, _ = self.dev_get("/auth/me")
        self.assertEqual((status, headers["X-Wax-Why"]), (503, "trouble"))

    def test_a_device_that_is_removed_meanwhile_is_not_written_back(self):
        self.join(self.invite())
        k = signin._hash(self.key)
        there = invitation._devices()
        later = time.time() + signin.USED_EVERY + 60
        invitation._noted.clear()
        with mock.patch.object(invitation.time, "time", return_value=later), mock.patch.object(invitation, "_devices", side_effect=[there, {}]):
            with mock.patch.object(invitation, "_note", side_effect=AssertionError("written back")):
                invitation.used(k)

    def test_a_removed_key_cannot_be_let_in_again(self):
        invitation._ended.add(signin._hash(self.key))
        self.assertEqual(self.why(invitation.let_in, test_outside.KIM, "m", "Phone", self.key, "c"), "unclear")
        self.assertEqual(invitation._signed(), {})

    def test_a_name_that_cannot_be_read_is_none(self):
        self.join(self.invite())
        k = signin._hash(self.key)
        self.assertEqual(invitation.name_of({"session": k}), "Kitchen tablet")
        self.assertEqual(invitation.name_of({"session": "0" * 64}), "")
        with mock.patch.object(invitation, "_devices", side_effect=OSError):
            self.assertEqual(invitation.name_of({"session": k}), "")

    def test_only_a_key_that_took_something_can_give_it_up(self):
        self.join(self.invite())
        with mock.patch.object(invitation, "leave", side_effect=AssertionError("left")):
            for key in ("short", None, secrets.token_urlsafe(32), self.key):
                self.assertFalse(invitation.give_up(key), key)
            with mock.patch.object(invitation, "_waiting", side_effect=OSError):
                self.assertEqual(self.why(invitation.give_up, secrets.token_urlsafe(32)), "trouble")

    def test_removing_what_is_not_there_writes_nothing(self):
        self.join(self.invite())
        with mock.patch.object(invitation, "_save", side_effect=AssertionError("written")):
            invitation.remove("no such id")
            invitation.leave_person(None)
            invitation.leave_person("nobody@example.com")
        self.assertEqual(len(invitation._devices()), 1)

    def test_a_change_must_name_a_profile_and_a_device_there_are(self):
        one = self.join(self.invite())[1]["device"]
        for which, profile, said in ((one, "nobody", "choose a profile"), (one, 5, "choose a profile"), ("no such id", self.sam, "not in the list")):
            with self.assertRaisesRegex(signin.SetupError, said):
                invitation.change(which, profile=profile)
        invitation.change(one, profile="main")
        self.assertEqual([d["profile"] for d in invitation.public()["devices"]], ["main"])
        with self.assertRaisesRegex(signin.SetupError, "choose a profile"):
            invitation.invite(5, {})

    def test_the_list_hides_what_a_person_who_left_let_in_and_all_it_cannot_read(self):
        self.in_with_a_person()
        self.assertEqual([d.get("person") for d in invitation.public()["devices"]], [test_outside.KIM])
        with mock.patch.object(signin, "still", return_value=None):
            self.assertEqual(invitation.public()["devices"], [])
        with mock.patch.object(invitation, "_devices", side_effect=OSError):
            self.assertEqual(invitation.public()["devices"], [])

    def test_nothing_is_idle_while_the_clock_is_behind(self):
        old, new = {"used": time.time() - invitation.IDLE - 60}, {"used": time.time() + 3600}
        lines = [dict(old)]
        invitation.mark_idle(lines)
        self.assertTrue(lines[0]["idle"])
        lines = [dict(old), new]
        invitation.mark_idle(lines)
        self.assertEqual([x["idle"] for x in lines], [False, False])
        for which in (None, "a", [1]):
            with self.assertRaises(signin.SetupError):
                invitation.remove_idle(which)

    def test_only_what_was_ticked_goes_and_what_cannot_be_written_is_said(self):
        self.join(self.invite())
        one = invitation.public()["devices"][0]["id"]
        with mock.patch.object(invitation.time, "time", return_value=time.time() + invitation.IDLE + 60):
            with mock.patch.object(signin, "remove_browser") as out:
                invitation.remove_idle([])
            out.assert_not_called()
            self.assertEqual(len(invitation._devices()), 1)
            ticked = [one, signin.public()["browsers"][0]["id"]]
            with mock.patch.object(signin, "remove_browser") as out, mock.patch.object(invitation, "leave", side_effect=OSError("full")):
                with self.assertRaises(OSError):
                    invitation.remove_idle(ticked)
            out.assert_called_once_with(ticked[1])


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

    def out(self, key=None, method="POST"):
        status, headers, said = self.dev_get("/auth/out", key, method, "{}", Content_Type="application/json")
        return status, json.loads(said).get("ok", headers.get("X-Wax-Why"))

    def test_it_signs_out_before_it_was_in(self):
        """Invited twice at home: the first line goes by itself."""
        first, second = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        old = self.invite()
        self.reserve(old, first)
        new = self.invite()
        self.reserve(new, second)
        self.assertEqual(len(self.waits()), 2)
        for method, path in (("GET", "/auth/out"), ("GET", "/auth/me"), ("POST", "/auth/device"), ("GET", "/api/albums"), ("POST", "/api/like")):
            self.assertEqual(self.dev_get(path, first, method, "{}" if method == "POST" else None)[0], 503, (method, path))
        self.assertEqual(len(self.waits()), 2, "nothing else takes it away")
        self.assertEqual(self.out(first), (200, True))
        self.assertEqual([self.out(first), self.out(first)], [(401, "signed_out")] * 2, "it is gone")
        self.assertEqual(self.out(secrets.token_urlsafe(32)), (401, "signed_out"))
        self.assertEqual((self.join(old, first)[1]["why"], self.join(old, secrets.token_urlsafe(32))[1]["why"]), ("unknown", "unknown"))
        self.restart()
        self.assertEqual(self.join(old, first)[1]["why"], "unknown")
        self.assertEqual(self.join(new, second)[0], 200, "the other one stays")
        self.assertEqual([d["waits"] for d in invitation.public()["devices"]], [0])
        self.assertFalse(invitation.give_up(second), "one that is in goes the usual way")
        self.assertEqual(self.dev_get("/api/albums", second)[0], 200)

    def test_it_signs_out_with_its_invitation_open(self):
        secret = self.invite()
        self.reserve(secret)
        self.assertEqual(self.out(), (200, True))
        self.assertIsNone(invitation.public()["invitation"])
        self.assertEqual(self.reserve(secret, secrets.token_urlsafe(32))[1]["why"], "unknown", "it is nobody else's")

    def test_it_signs_out_after_its_days(self):
        self.reserve(self.invite())
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 31 * 86400):
            self.assertEqual(self.dev_get("/api/albums")[0], 503)
            self.assertEqual(self.out(), (200, True))
        self.assertEqual(self.waits(), [])

    def test_its_sign_out_could_not_be_written_down(self):
        self.reserve(self.invite())
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual([self.out(), self.out()], [(500, None)] * 2, "it is not told that it is gone")
        self.assertEqual(self.out(), (200, True))
        self.restart()
        self.assertEqual(self.waits(), [])
        self.assertEqual(self.out(), (401, "signed_out"))
        self.reserve(self.invite(), again := secrets.token_urlsafe(32))
        with mock.patch.object(invitation, "_signed", side_effect=OSError("away")):
            self.assertEqual(self.out(again), (503, "trouble"))
        self.assertEqual(len(self.waits()), 1)

    def test_its_sign_out_and_nobody_hears_the_answer(self):
        self.reserve(self.invite())
        said = []

        def gone(handler, body, status=200, headers=None):
            said.append(status)
            raise BrokenPipeError

        with mock.patch.object(door.DoorHandler, "send_json", gone), contextlib.suppress(OSError, http.client.HTTPException):
            self.out()
        self.assertEqual((said, self.waits()), ([200], []), "it is gone, and one answer is enough")

    def test_it_comes_in_while_it_signs_out(self):
        """By the time its sign-out is looked at it is in already: that one stays, and asks again."""
        secret = self.invite()
        self.reserve(secret)
        real = invitation.give_up

        def later(key):
            self.assertEqual(self.join(secret)[0], 200)
            return real(key)

        with mock.patch.object(invitation, "give_up", later):
            self.assertEqual(self.out(), (503, "trouble"))
        self.assertEqual(self.dev_get("/api/albums")[0], 200)
        self.assertEqual(self.out(), (200, True))

    def test_it_signs_out_while_the_port_closes(self):
        self.reserve(self.invite())
        with mock.patch.object(signin, "is_on", return_value=False):
            self.assertFalse(invitation.give_up(self.key))
        self.assertEqual(len(self.waits()), 1)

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

    def test_only_two_hashes_that_differ_are_taken(self):
        self.invite()
        a, b = "a" * 64, "b" * 64
        for given, k in ((a, a), (a, "b" * 63), ("A" * 64, b), (None, b), (a, 5)):
            with self.assertRaises(invitation.Refused) as e:
                invitation.reserve(given, k, "Hall")
            self.assertEqual(e.exception.why, "unclear")
        self.assertEqual(invitation._waiting(), {})

    def test_a_key_that_is_here_takes_no_other_invitation(self):
        self.join(self.invite())
        self.assertEqual(self.reserve(self.invite())[1]["why"], "unclear")
        self.assertEqual(invitation._waiting(), {})

    def test_a_removed_key_takes_no_invitation_and_a_late_one_is_not_answered_again(self):
        gone = secrets.token_urlsafe(32)
        invitation._ended.add(signin._hash(gone))
        self.assertEqual(self.reserve(self.invite(), gone)[1]["why"], "unclear")
        secret = self.invite()
        self.assertEqual(self.reserve(secret)[0], 200)
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 31 * 86400):
            self.assertEqual(self.reserve(secret)[1]["why"], "old")

    def test_what_took_it_at_home_goes_from_the_file_when_it_can_never_come_in(self):
        changes = (
            mock.patch.object(signin, "is_on", return_value=False),
            mock.patch.object(signin, "opened", return_value="another"),
            mock.patch.object(profiles, "exists", return_value=False),
        )
        for change in changes:
            self.assertEqual(self.reserve(self.invite(), secrets.token_urlsafe(32))[0], 200)
            invitation.tidy()
            self.assertEqual(len(invitation._waiting()), 1, "it can still come")
            with change:
                invitation.tidy()
            self.assertEqual(invitation._waiting(), {})
        f = config.DATA_DIR / "google-signin.json"
        f.unlink()
        with mock.patch.object(invitation, "_waiting", side_effect=AssertionError("looked")):
            invitation.tidy()


def proof(key, random, at, server) -> str:
    """As a device works it out."""
    mac = lambda k, text: hmac.new(k, text.encode(), hashlib.sha256)  # noqa: E731
    return mac(mac(key.encode(), "wax-player home 1").digest(), f"wax-player prove 1\n{random}\n{at}\n{server}").hexdigest()


class TypedTest(DeviceTest):
    """A device without a camera: a person types 8 digits (invitation.take_typed). Everything else is as when it scanned the code at home."""

    reserve, waits, restart = AtHomeTest.reserve, AtHomeTest.waits, AtHomeTest.restart

    def typed(self, code=None, secret=None, key=None, device="Kitchen player", **h):
        said = {"code": self.said["code"] if code is None else code, "device": device}
        said |= {"invitation": signin._hash(secret or self.own), "key": signin._hash(key or self.key)}
        status, headers, answer = self.ask(self.home, "POST", "/api/outside/reserve", json.dumps(said), Content_Type="application/json", **h)
        answer = json.loads(answer)
        self.assertEqual(headers.get("X-Wax-Why"), answer.get("why"))
        return status, answer

    def setUp(self):
        super().setUp()
        self.own = secrets.token_urlsafe(32)

    def wrong(self) -> str:
        return f"{(int(self.said['code']) + 1) % 10**8:08}"

    def new(self) -> dict:
        return {"secret": secrets.token_urlsafe(32), "key": secrets.token_urlsafe(32)}

    def test_typed_at_home_and_in_outside(self):
        square = self.invite()
        self.assertRegex(self.said["code"], r"\A[0-9]{8}\Z")
        self.assertNotIn(self.said["code"], self.said["text"])
        status, said = self.typed()
        self.assertEqual((status, said["host"], said["server"], said["profile"]["id"]), (200, signin.host(), database.server_id(), self.sam))
        self.assertEqual([d["name"] for d in self.waits()], ["Kitchen player"])
        shown = invitation.public()
        self.assertEqual(shown["invitation"]["device"], self.waits()[0]["id"], "the page sees who came in")
        self.assertEqual(self.typed(), (200, said), "the answer got lost")
        self.assertEqual(self.typed(**self.new())[1]["why"], "used", "only who has the code is told that")
        self.assertEqual(self.typed(self.wrong(), **self.new())[1]["why"], "not_open")
        self.assertEqual((self.join(square, self.new()["key"])[1]["why"], self.reserve(square, self.new()["key"])[1]["why"]), ("used", "used"))
        self.assertEqual(self.dev_get("/api/albums")[0], 503, "not before it was in outside")
        self.restart()
        self.assertEqual(self.typed(), (200, said))
        self.assertEqual(self.join(self.own)[0], 200)
        self.assertEqual(self.dev_get("/api/albums")[0], 200)
        self.assertEqual(self.typed()[1]["why"], "unclear", "its hashes are known by now")

    def test_five_wrong_ones_from_whomever(self):
        square = self.invite()
        for left in (4, 3, 2, 1):
            status, said = self.typed(self.wrong(), **self.new())
            self.assertEqual((status, said["why"], said["left"]), (403, "wrong_code", left))
            self.assertFalse(invitation.public()["invitation"]["code_over"])
        self.assertEqual(self.typed(self.wrong(), **self.new())[1]["why"], "code_over")
        self.assertTrue(invitation.public()["invitation"]["code_over"])
        for code in (None, self.wrong()):
            status, said = self.typed(code)
            self.assertEqual((status, said["why"], "left" in said), (410, "code_over", False), "the right one too")
        self.assertEqual(self.waits(), [])
        self.assertEqual(self.reserve(square)[0], 200, "the square code is still good")
        self.invite()
        self.assertEqual(self.typed(**self.new())[0], 200, "a new invitation, five new tries")

    def at_once(self, codes, mine) -> list:
        """What each of them is told, all sent in the same moment."""
        start, got = threading.Barrier(len(codes)), []

        def one(code, hashes):
            start.wait()
            try:
                got.append(("in", invitation.take_typed(code, *hashes, "x")["ends"]))
            except invitation.Refused as e:
                got.append((e.why, e.more.get("left", 0)))

        threads = [threading.Thread(target=one, args=a) for a in zip(codes, mine, strict=True)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        return sorted(got, reverse=True)

    def test_all_at_once_have_five_tries(self):
        self.invite()
        mine = [[signin._hash(v) for v in self.new().values()] for _ in range(20)]
        self.assertEqual(self.at_once([self.wrong()] * 20, mine), [("wrong_code", n) for n in (4, 3, 2, 1)] + [("code_over", 0)] * 16)
        self.invite()
        self.assertEqual(self.at_once([self.wrong()] * 20, mine[:1] * 20), [("wrong_code", 4)] * 20, "one request, sent again and again")
        self.assertEqual(len(invitation._open["wrong"]), 1)
        self.invite()
        got = self.at_once([self.said["code"]] * 20, mine)
        self.assertEqual([g[0] for g in got], ["used"] * 19 + ["in"], "one comes in")

    def test_a_wrong_one_sent_again_is_no_try(self):
        self.invite()
        wrong = self.wrong()
        self.assertEqual([self.typed(wrong)[1]["left"] for _ in range(3)], [4, 4, 4])
        other = f"{(int(wrong) + 1) % 10**8:08}"
        self.assertEqual(self.typed(other)[1]["left"], 3, "another code by the same device")
        self.assertEqual(self.typed(wrong, key=self.new()["key"])[1]["left"], 2)
        self.assertEqual(self.typed(wrong)[1]["left"], 2, "as it stands now")
        self.assertNotIn(wrong, json.dumps(invitation.public()))
        for _ in range(2):
            self.typed(wrong, **self.new())
        self.assertEqual(self.typed(wrong)[1]["why"], "code_over")
        first = self.said["id"]
        self.invite()
        self.assertNotEqual(first, self.said["id"])
        self.assertEqual(self.typed(self.wrong())[1]["left"], 4, "a new invitation begins with none")
        invitation.end()
        self.assertEqual(self.typed(self.wrong())[1]["why"], "not_open")

    def test_after_five_the_square_code_comes_in_outside(self):
        square = self.invite()
        for _ in range(5):
            self.typed(self.wrong(), **self.new())
        self.assertEqual(self.join(square)[0], 200)
        self.assertEqual(self.typed(**self.new())[1]["why"], "used")

    def test_known_hashes_are_told_nothing_of_the_code(self):
        used = self.invite()
        self.assertEqual(self.join(used, self.key)[0], 200)
        square = self.invite()
        for known in ({"key": self.key}, {"secret": self.key}, {"secret": used}, {"secret": square}):
            for code in (None, self.wrong()):
                self.assertEqual(self.typed(code, **{**self.new(), **known})[1]["why"], "unclear", known)
        self.assertEqual(invitation._open["wrong"], [])

    def test_only_both_of_its_secrets_come_in(self):
        self.invite()
        self.assertEqual(self.typed()[0], 200)
        self.assertNotEqual(self.join(self.own, self.new()["key"])[0], 200)
        self.assertNotEqual(self.join(self.new()["secret"], self.key)[0], 200)
        self.assertEqual(self.join(self.own, self.key)[0], 200)

    def test_what_is_no_try(self):
        square = self.invite()
        hashes = {"invitation": signin._hash(self.own), "key": signin._hash(self.key)}
        for bad in ("", "1234567", "123456789", "1234-567", "\u0664" * 8, 12345678, None, ["12345678"], {}):
            status, said = self.at_home("/api/outside/reserve", {"code": bad, **hashes})
            self.assertEqual((status, said["why"]), (400, "unclear"), bad)
        for other in ({"secret": square}, {"key": square}, {"secret": self.key, "key": self.key}):
            self.assertEqual(self.typed(**{**self.new(), **other})[1]["why"], "unclear", other)
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.typed()[1]["why"], "trouble")
        with mock.patch.object(invitation, "MOST_WAITING", 0):
            self.assertEqual(self.typed()[1]["why"], "later")
        self.assertEqual(invitation._open["wrong"], [])
        code = self.said["code"]
        self.assertEqual(self.typed(f" {code[:4]}  {code[4:]} ")[0], 200, "as somebody writes it")
        self.invite()
        self.assertEqual(self.typed(secret=self.own, key=self.new()["key"])[1]["why"], "unclear", "each secret once")
        self.assertEqual(self.typed(secret=self.new()["secret"], key=self.key)[1]["why"], "unclear", "each key once")

    def test_zeros_in_front_count(self):
        with mock.patch.object(invitation.secrets, "randbelow", return_value=42):
            self.invite()
        self.assertEqual(self.said["code"], "00000042")
        self.assertEqual(self.typed("42")[1]["why"], "unclear")
        self.assertEqual(self.typed("00000042")[0], 200)

    def test_what_ends_the_typed_code(self):
        self.assertEqual(self.typed("12345678")[1]["why"], "not_open")
        self.invite()
        with mock.patch.object(invitation.time, "monotonic", return_value=time.monotonic() + 901):
            self.assertEqual((self.typed()[1]["why"], self.typed(self.wrong())[1]["why"]), ("old", "not_open"))
        first = self.said["code"]
        self.invite()
        self.assertEqual(self.typed(first)[1]["why"], "wrong_code", "another is open: this one is forgotten")
        self.assertEqual(self.at_home("/api/outside/invite", {"take_back": self.said["id"]})[0], 200)
        self.assertEqual(self.typed()[1]["why"], "not_open")
        self.assertEqual(self.join(self.invite(), self.new()["key"])[0], 200)
        self.assertEqual(self.typed()[1]["why"], "used", "by the square code")
        self.invite()
        self.restart()
        self.assertEqual(self.typed()[1]["why"], "not_open")
        self.invite()
        with mock.patch.object(profiles, "exists", return_value=False):
            self.assertEqual(self.typed()[1]["why"], "unknown")
        with mock.patch.object(signin, "is_on", return_value=False):
            self.assertEqual(self.typed()[1]["why"], "trouble")
        self.assertEqual(self.typed()[0], 200)
        invitation.remove(self.waits()[0]["id"])
        self.assertEqual(self.typed(**self.new())[1]["why"], "used")
        self.assertEqual(self.typed()[1]["why"], "unclear", "a removed key is worth nothing")
        self.assertEqual(self.join(self.own)[0], 410)

    def test_the_typed_code_is_for_home_only(self):
        self.invite()
        body = json.dumps({"code": self.said["code"], "invitation": signin._hash(self.own), "key": signin._hash(self.key)})
        go = {"Content_Type": "application/json"}
        for h in ({}, {"X_Wax_Key": self.key}, {"Cookie": f"{door.SESSION}=kim"}):
            self.assertIn(self.ask(self.door, "POST", "/api/outside/reserve", body, **go, **h)[0], (401, 403))
        for h in ({"X_Forwarded_For": "8.8.8.8"}, {"Cf_Ray": "1", "Cf_Connecting_Ip": "8.8.8.8"}, {"Host": signin.host()}):
            self.assertIn(self.ask(self.home, "POST", "/api/outside/reserve", body, **{**go, **h})[0], (403, 421), h)
        # a page of another site: a browser sends only plain text for it unasked, and for JSON it asks first and is told of nothing that is allowed
        self.assertEqual(self.ask(self.home, "POST", "/api/outside/reserve", body, Content_Type="text/plain", Origin="https://elsewhere.example")[0], 415)
        asked = {"Origin": "https://elsewhere.example", "Access_Control_Request_Method": "POST", "Access_Control_Request_Headers": "content-type"}
        status, headers, _ = self.ask(self.home, "OPTIONS", "/api/outside/reserve", **asked)
        self.assertGreaterEqual(status, 400)
        self.assertFalse([h for h in headers if h.lower().startswith("access-control")])
        self.assertEqual((self.waits(), invitation._open["wrong"]), ([], []))

    def test_it_is_told_once(self):
        status, headers, said = self.ask(self.home, "POST", "/api/outside/invite", json.dumps({"profile": self.sam}), Content_Type="application/json")
        code = json.loads(said)["code"]
        self.assertIn("no-store", headers.get_all("Cache-Control"))
        with mock.patch("builtins.print") as log:
            self.said = {"code": code}
            self.typed(self.wrong(), **self.new())
            self.assertEqual(self.typed()[0], 200)
        everywhere = json.dumps(invitation.public()) + self.ask(self.home, "GET", "/api/outside")[2].decode() + str(log.mock_calls)
        everywhere += "".join(p.read_text(errors="replace") for p in config.DATA_DIR.rglob("*.json"))
        self.assertNotIn(code, everywhere)

    def test_the_cases_of_a_typed_code(self):
        t = CASES["typed"]
        for c in t["reads"]:
            with mock.patch.object(invitation, "_taking", side_effect=InterruptedError):  # it was read
                with self.assertRaises(InterruptedError if c["code"] else invitation.Refused, msg=c):
                    invitation.take_typed(c["text"], "a" * 64, "b" * 64, "x")
        r = t["request"]
        self.assertEqual(r["is"], {"code": r["code"], "invitation": signin._hash(r["secret"]), "key": signin._hash(r["key"]), "device": r["device"]})
        with mock.patch.object(invitation.secrets, "randbelow", return_value=int(r["code"])):
            self.invite()
        status, said = self.at_home("/api/outside/reserve", r["is"])
        self.assertEqual((status, set(said)), (200, {"ends", "profile", "host", "server"}))
        self.assertEqual(self.join(r["secret"], r["key"])[0], 200)
        for name in t["host"]["good"]:
            self.assertTrue(signin.NAME.fullmatch(name))
        for name in t["host"]["bad"]:
            self.assertFalse(signin.NAME.fullmatch(name), name)
        ours = [c for c in t["answers"]["cases"] if c["why"]]
        self.assertEqual({c["why"] for c in ours}, {"wrong_code", "code_over", "old", "used", "not_open", "unknown", "unclear", "later", "trouble"})
        for c in ours:
            self.assertEqual(c["status"], invitation.WHY[c["why"]][0])
            self.assertEqual("left" in c, c["why"] == "wrong_code")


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
            mock.patch.object(invitation, "_kept", side_effect=OSError),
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

    def test_one_whose_profile_is_gone_knows_its_server_all_the_same(self):
        """Else its person was asked each time whether this is their home. It lets nobody in: outside it stays out."""
        right = proof(self.key, self.random, self.AT, database.server_id())
        with mock.patch.object(profiles, "exists", return_value=False):
            self.assertEqual(self.ask_for(), right)
            self.assertNotEqual(self.dev_get("/api/albums")[0], 200)
        invitation.remove(self.device)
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
    setattr(ProofTest, name, None)

if __name__ == "__main__":
    unittest.main()
