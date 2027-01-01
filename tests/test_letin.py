"""A device that a person lets in from outside (server/letin.py): the question, the press, the code, and whose the device is afterwards."""

import hashlib
import http.client
import json
import re
import secrets
import time
import unittest
import urllib.parse
from pathlib import Path
from unittest import mock

import test_door
import test_signin

from server import access, door, invitation, letin, profiles, signin

CASES = json.loads((Path(__file__).parent.parent / "shared/cases/sign-in.json").read_text())
HERE = {"Origin": f"https://{test_signin.NAME}", "Sec_Fetch_Site": "same-origin", "Content_Type": "application/x-www-form-urlencoded"}


def way_back(uri: str, name: str) -> dict | None:
    """As a device reads it."""
    to = urllib.parse.urlparse(uri)
    said = urllib.parse.parse_qs(to.query, keep_blank_values=True)
    if f"{to.scheme}:{to.path}" != letin.WAY_BACK or to.netloc or [v.lower() for v in said.get("from", [])] != [name] or ("code" in said) == ("no" in said):
        return None
    if said.get("no") == ["1"]:
        return {"no": True}
    code = said.get("code", [])
    return {"code": code[0]} if len(code) == 1 and invitation.is_secret(code[0]) else None


class CasesTest(unittest.TestCase):
    def test_the_way_back(self):
        for c in CASES["ways_back"]["cases"]:
            self.assertEqual(way_back(c["uri"], CASES["device"]["name"]), c["is"], c)

    def test_what_it_asks_with(self):
        d = CASES["device"]
        self.assertEqual(hashlib.sha256(d["proof"].encode()).hexdigest(), CASES["ask"])
        to = urllib.parse.urlparse(CASES["open"])
        self.assertEqual(dict(urllib.parse.parse_qsl(to.query)), {"ask": CASES["ask"], "device": d["calls_itself"]})
        self.assertEqual(letin.read(letin.asked(CASES["ask"], d["calls_itself"])), (CASES["ask"], d["calls_itself"]))

    def test_the_answers_are_the_servers(self):
        for c in CASES["answers"]["cases"]:
            self.assertEqual(invitation.WHY[c["why"]][0], c["status"])

    def test_a_cookie_that_is_none(self):
        good = letin.asked(CASES["ask"], "Tablet")
        for bad in (
            "",
            ".",
            CASES["ask"],
            good + "=",
            good + "A",
            good[1:],
            CASES["ask"].upper() + ".VGFibGV0",
            CASES["ask"] + ".====",
            CASES["ask"] + ".__79",
            good + "x" * 500,
        ):
            self.assertIsNone(letin.read(bad), bad)
        for bad in ("", None, 5, "x" * 64, CASES["ask"] + "a", CASES["ask"] + "\n"):
            self.assertEqual(letin.asked(bad, "Tablet"), "")


class LetInTest(test_signin.SignInTest):
    def setUp(self):
        super().setUp()
        invitation.forget()
        letin.end()
        self.proof, self.key = secrets.token_urlsafe(32), secrets.token_urlsafe(32)

    def begin(self, b=None, device="Kitchen tablet", proof=None):
        b = b or self.b
        q = urllib.parse.urlencode({"ask": hashlib.sha256((proof or self.proof).encode()).hexdigest(), "device": device})
        status, headers, _ = b.ask("GET", f"/auth/device?{q}")
        self.assertEqual((status, headers["Location"]), (303, "/auth/device"), "out of the address line")
        return b.ask("GET", "/auth/device")

    def google(self, b=None):
        b = b or self.b
        status, headers, _ = b.ask("GET", "/auth/google?for=device")
        asked = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(headers["Location"]).query))
        return b.back(asked)[1]["Location"]

    def word(self, page: bytes) -> str:
        found = re.search(rb'name="word" value="([\w-]{43})"', page)
        self.assertTrue(found, page[-900:])
        return found[1].decode()

    def press(self, page, answer="yes", b=None, **h):
        body = urllib.parse.urlencode({"word": page if isinstance(page, str) else self.word(page), "answer": answer})
        status, headers, _ = (b or self.b).ask("POST", "/auth/device", body, **{**HERE, **h})
        return headers["Location"] if status == 303 else status

    def asked(self, b=None, **kw) -> bytes:
        """The question, for a browser that was signed out."""
        self.begin(b, **kw)
        self.assertEqual(self.google(b), "/auth/device")
        return (b or self.b).ask("GET", "/auth/device")[2]

    def code(self, **kw) -> str:
        return way_back(self.press(self.asked(**kw)), test_signin.NAME)["code"]

    def join(self, code, proof=None, key=None, **more):
        body = json.dumps({"code": code, "proof": proof or self.proof, "key": key or self.key, **more})
        status, headers, said = self.ask(self.door, "POST", "/auth/join", body, Content_Type="application/json")
        said = json.loads(said)
        self.assertEqual(headers.get("X-Wax-Why"), said.get("why"))
        self.assertNotIn("Set-Cookie", headers)
        return said.get("why") or said

    def get(self, path="/auth/me", key=None, method="GET", body=None):
        status, headers, said = self.ask(self.door, method, path, body, X_Wax_Key=key or self.key)
        return headers.get("X-Wax-Why") or (json.loads(said) if status == 200 else status)

    def listed(self) -> list[dict]:
        return invitation.public()["devices"]

    def let_in(self, **kw):
        said = self.join(self.code(**kw))
        self.assertIsInstance(said, dict, said)
        return said


class QuestionTest(LetInTest):
    def test_one_who_is_away_lets_a_device_in(self):
        status, headers, page = self.begin()
        self.assertEqual(status, 200)
        self.assertIn(b"/auth/google?for=device", page)
        self.assertIn(b"asks to be let in", page)
        self.assertEqual(self.google(), "/auth/device")
        self.assertEqual(self.me(), 401, "this browser is signed in to nothing")
        status, headers, page = self.b.ask("GET", "/auth/device")
        for part in (b"Let this device in?", "\u201cKitchen tablet\u201d".encode(), profiles.public()[0]["name"].encode(), b"kim@example.com"):
            self.assertIn(part, page)
        self.assertEqual((headers["Referrer-Policy"], headers["X-Frame-Options"], headers["Cache-Control"]), ("same-origin", "DENY", door.AS_IT_IS))
        self.assertIn(f"form-action 'self' {letin.SCHEME}:;", headers["Content-Security-Policy"])
        self.assertIn("frame-ancestors 'none'", headers["Content-Security-Policy"])
        to = self.press(page)
        code = way_back(to, test_signin.NAME)["code"]
        self.assertEqual({k for k in self.b.jar if "ask" in k}, set(), "the browser forgets it")
        self.assertEqual((self.me(), signin._sessions(), signin._sessions(what="known")), (401, {}, {}))
        said = self.join(code)
        self.assertEqual((said["profile"]["id"], set(said)), ("main", {"server", "profile", "device"}))
        self.assertEqual(self.join(code), said, "an answer that got lost")
        self.assertEqual(self.get(), {"address": "kim@example.com", "profile": "main", "device": "Kitchen tablet"})
        one = self.listed()[0]
        self.assertEqual((one["person"], one["new"], one["name"], one["id"]), ("kim@example.com", True, "Kitchen tablet", said["device"]))
        kept = (self.root / invitation.FILE).read_text()
        for secret in (self.key, self.proof, code):
            self.assertNotIn(secret, kept)
            self.assertNotIn(secret, str(self.said.mock_calls))

    def test_who_is_signed_in_already_is_asked_too_and_stays(self):
        self.b.sign_in()
        _, _, page = self.begin()
        self.assertIn(b"Let this device in?", page)
        self.assertIsInstance(self.join(way_back(self.press(page), test_signin.NAME)["code"]), dict)
        self.assertEqual(self.me()["address"], "kim@example.com")

    def test_another_account(self):
        two = profiles.add("Ada")
        self.settings(people=[test_signin.KIM, {"address": "ada@example.com", "profile": two}])
        self.b.sign_in()
        self.begin()
        self.claims = {"email": "ada@example.com", "sub": "1002"}
        self.assertEqual(self.google(), "/auth/device")
        said = self.join(way_back(self.press(self.b.ask("GET", "/auth/device")[2]), test_signin.NAME)["code"])
        self.assertEqual((said["profile"]["id"], self.get()["address"]), (two, "ada@example.com"))
        self.assertEqual(self.me()["address"], "kim@example.com", "who was signed in here still is")

    def test_no(self):
        page = self.asked()
        self.assertEqual(way_back(self.press(page, "no"), test_signin.NAME), {"no": True})
        self.assertEqual((self.listed(), letin._codes), ([], {}))
        self.assertIn(b"This is over", self.b.ask("GET", "/auth/device")[2])

    def test_the_press_counts_only_from_the_question(self):
        page = self.asked()
        for h in ({"Origin": "null"}, {"Origin": "https://example.org"}, {"Sec_Fetch_Site": "cross-site"}, {"Sec_Fetch_Site": "same-site"}):
            self.assertEqual(self.press(page, **h), 403, h)
        self.assertEqual(
            self.b.ask("POST", "/auth/device", f"word={self.word(page)}&answer=yes", Content_Type=HERE["Content_Type"])[1]["Location"],
            "/auth/device?why=press",
            "it does not say where it comes from",
        )
        for kw in ({"answer": "maybe"}, {"answer": ""}, {"Content_Type": "text/plain"}):
            self.assertEqual(self.press(page, **kw), "/auth/device?why=press", kw)
        for word in ("", "x" * 43, self.word(page)[:-1]):
            self.assertEqual(self.press(word), "/auth/device?why=press", word)
        self.assertEqual(self.press("w" * 2000), "/auth/device?why=press")
        self.assertEqual(letin._codes, {})
        self.assertIn(b"That did not count", self.b.ask("GET", "/auth/device?why=press")[2])
        self.assertEqual(self.press(page), "/auth/device?why=press", "a newer question is open")

    def test_the_press_counts_once_and_in_this_browser(self):
        page, other = self.asked(), test_signin.Browser(self)
        self.asked(other, proof=secrets.token_urlsafe(32))
        self.assertEqual(self.press(page, b=other), "/auth/device?why=press", "somebody else's word")
        jar = dict(self.b.jar)
        self.assertIn("code=", self.press(page))
        self.b.jar = jar
        self.assertEqual(self.press(page), "/auth/device?why=press")
        self.assertEqual(self.press(page, b=test_signin.Browser(self)), "/auth/device?why=press", "nobody's browser")

    def test_once_also_for_who_stays_signed_in(self):
        self.b.sign_in()
        page, jar = self.begin()[2], dict(self.b.jar)
        self.assertIn("code=", self.press(page))
        self.b.jar = jar
        self.assertEqual(self.press(page), "/auth/device?why=press")
        self.assertEqual(len(letin._codes), 1)

    def test_after_the_press_the_browser_is_nobodys(self):
        for answer in ("yes", "no"):
            page, token = self.asked(), self.b.jar[door.ASKER]
            self.press(page, answer)
            self.assertEqual((letin._people, letin.who(token, None)), ({}, None))

    def test_who_left_the_list_and_is_there_again_begins_anew(self):
        self.asked()
        token = self.b.jar[door.ASKER]
        person = letin.who(token, None)
        word = letin.question(person, "0" * 64, "Tablet")
        self.assertEqual(letin.answer({**person, "mark": "another"}, word, True), "")
        self.assertEqual(letin.answer({**person, "address": "ada@example.com"}, word, True), "")
        self.settings(people=[{**signin._people()[0], "mark": "another"}])
        self.assertIsNone(letin.who(token, None))

    def test_only_the_question_says_where_one_comes_from(self):
        self.asked()
        c = http.client.HTTPConnection(*self.door, timeout=10)
        self.addCleanup(c.close)
        said = []
        for path in ("/auth/device", "/auth/me", "/auth/device"):  # on one line
            c.request("GET", path, headers={"Cookie": "; ".join(f"{k}={v}" for k, v in self.b.jar.items())})
            r = c.getresponse()
            r.read()
            said.append(r.headers["Referrer-Policy"])
        self.assertEqual(said, ["same-origin", "no-referrer", "same-origin"])

    def test_a_question_that_was_put_in_another_place(self):
        """The cookie says another device by now: a press is never for that one, unseen."""
        other = f"/auth/device?ask={'0' * 64}&device=Other"
        page = self.asked()
        self.b.ask("GET", other)
        self.assertEqual((self.press(page), letin._codes), ("/auth/device?why=press", {}), "who signed in for the first alone")
        self.b.sign_in()
        page = self.begin()[2]
        self.b.ask("GET", other)
        self.assertEqual(self.join(way_back(self.press(page), test_signin.NAME)["code"])["profile"]["id"], "main")
        self.assertEqual(self.listed()[0]["name"], "Kitchen tablet", "the one that was shown")

    def test_what_is_no_question(self):
        for q in ("", "?ask=", "?ask=abc&device=x", f"?device=x&ask={'G' * 64}"):
            b = test_signin.Browser(self)
            b.ask("GET", f"/auth/device{q}")
            self.assertIn(b"This is over", b.ask("GET", "/auth/device")[2], q)
        page = self.asked(device='<b>Update</b>\u202e\n "press"')
        self.assertIn("\u201c&lt;b&gt;Update&lt;/b&gt; &quot;press&quot;\u201d".encode(), page)
        self.assertNotIn(b"<b>Update", page)
        self.assertIn("\u201cA device\u201d".encode(), self.asked(device=""))

    def test_who_is_not_on_the_list(self):
        self.begin()
        self.claims = {"email": "zoe@example.com"}
        self.assertEqual(self.google(), "/auth/device?why=not_listed")
        page = self.b.ask("GET", "/auth/device?why=not_listed")[2]
        self.assertIn(b"zoe@example.com", page)
        self.assertIn(b"for=device", page)
        self.assertEqual(self.press("x" * 43), "/auth/device?why=press")
        self.claims = {}
        self.assertEqual(self.google(), "/auth/device", "another account")

    def test_the_cookie_of_the_question_opens_nothing_else(self):
        self.asked()
        token = self.b.jar[door.ASKER]
        for name in (door.SESSION, door.ASKER, door.KNOWN):
            self.b.jar = {name: token}
            self.assertEqual(self.b.ask("GET", "/api/albums")[0], 401, name)

    def test_who_signed_in_for_one_question_is_not_asked_another(self):
        self.asked()
        page = self.begin(proof=secrets.token_urlsafe(32))[2]
        self.assertIn(b"Sign in to listen", page)
        self.assertEqual(self.google(), "/auth/device")
        self.assertIn(b"Let this device in?", self.b.ask("GET", "/auth/device")[2])
        self.b.sign_in()
        self.b.ask("POST", "/auth/out", **HERE)
        self.assertIn(b"Sign in to listen", self.b.ask("GET", "/auth/device")[2], "signed out is signed out")

    def test_the_next_question_after_another_account(self):
        self.settings(people=[test_signin.KIM, {"address": "ada@example.com", "profile": profiles.add("Ada")}])
        self.b.sign_in()
        self.begin()
        self.claims = {"email": "ada@example.com", "sub": "1002"}
        self.google()
        self.assertIn(b"ada@example.com", self.b.ask("GET", "/auth/device")[2])
        page = self.begin(proof=secrets.token_urlsafe(32))[2]
        self.assertIn(b"kim@example.com", page)
        self.assertNotIn(door.ASKER, self.b.jar)
        self.assertIn("code=", self.press(page))

    def test_the_question_is_gone_when_google_is_done(self):
        self.begin()
        status, headers, _ = self.b.ask("GET", "/auth/google?for=device")
        asked = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(headers["Location"]).query))
        del self.b.jar[door.ASKED]
        self.assertEqual((self.b.back(asked)[1]["Location"], letin._people), ("/auth/device", {}))

    def test_another_question_while_google_is_open(self):
        """They signed in for the first device: that never lets the second one in."""
        self.begin()
        status, headers, _ = self.b.ask("GET", "/auth/google?for=device")
        asked = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(headers["Location"]).query))
        self.begin(device="Other", proof=secrets.token_urlsafe(32))
        self.assertEqual((self.b.back(asked)[1]["Location"], letin._people), ("/auth/device?why=again", {}))
        page = self.b.ask("GET", "/auth/device?why=again")[2]
        self.assertIn(b"Begin again", page)
        self.assertNotIn(b'name="word"', page)
        self.google()
        self.assertIn(b"Other", self.b.ask("GET", "/auth/device")[2])

    def test_no_question_no_google(self):
        self.assertEqual(self.b.ask("GET", "/auth/google?for=device")[1]["Location"], "/auth/device")
        self.assertNotIn(door.START, self.b.jar)

    def test_another_account_that_is_not_on_the_list(self):
        self.b.sign_in()
        self.begin()
        self.claims = {"email": "zoe@example.com"}
        self.assertEqual(self.google(), "/auth/device?why=not_listed")
        page = self.b.ask("GET", "/auth/device?why=not_listed")[2]
        self.assertIn(b"This account is not on the list.", page)
        self.assertIn(b"kim@example.com", page)

    def test_a_list_of_devices_that_cannot_be_read(self):
        self.b.sign_in()
        (self.root / invitation.FILE).write_text("{")
        self.assertIn(b"does not work now", self.begin()[2])

    def test_its_time(self):
        page = self.asked()
        with mock.patch.object(letin.time, "monotonic", return_value=time.monotonic() + letin.ASKING):
            self.assertEqual(self.press(page), "/auth/device?why=press")
        self.assertEqual(signin.is_on(), True)

    def test_a_question_ends_with_the_door(self):
        page = self.asked()
        self.settings(people=signin._people(), opened="another")
        self.assertEqual(self.press(page), "/auth/device?why=press")
        page = self.asked()
        self.settings(people=[])
        self.assertEqual(self.press(page), "/auth/device?why=press", "off the list between the question and the press")

    def test_not_more_than_so_many_are_kept(self):
        for n in range(letin.MOST + 5):
            letin.signed_in_for_it({"address": f"a{n}", "mark": "b"}, "")
        self.assertEqual(len(letin._people), letin.MOST)
        for _ in range(letin.MOST):
            letin.signed_in_for_it({"address": "one", "mark": "b"}, "")
        said = [d["address"] for d in letin._people.values()]
        self.assertEqual((said.count("one"), len(said)), (letin.MOST_EACH, letin.MOST), "one person pushes out their own")


class CodeTest(LetInTest):
    def test_who_caught_the_code(self):
        code = self.code()
        self.assertEqual(self.join(code, proof=secrets.token_urlsafe(32)), "unknown")
        self.assertEqual(self.join(code), "unknown", "it is worth nothing to anybody then")
        self.assertEqual(self.listed(), [])

    def test_once(self):
        code = self.code()
        self.assertIsInstance(self.join(code), dict)
        self.assertEqual(self.join(code, key=secrets.token_urlsafe(32)), "used")
        self.assertEqual(len(self.listed()), 1)
        self.assertEqual(self.get(method="POST", path="/auth/out"), {"ok": True})
        self.assertEqual((self.join(code), self.get()), ("used", "signed_out"), "it is not in again by the same code")

    def test_what_is_no_code(self):
        code = self.code()
        for body in (
            {"code": code},
            {"code": code, "proof": self.proof},
            {"code": 5, "proof": self.proof, "key": self.key},
            {"code": code, "proof": code, "key": self.key},
        ):
            status, headers, _ = self.ask(self.door, "POST", "/auth/join", json.dumps(body), Content_Type="application/json")
            self.assertEqual((status, headers["X-Wax-Why"]), (400, "unclear"), body)
        self.assertEqual(self.join(code, secret="s" * 43), "unclear")
        self.assertEqual(self.join(secrets.token_urlsafe(32)), "unknown")
        self.assertIsInstance(self.join(code), dict, "none of it used the code up")

    def test_an_answer_that_got_lost_with_a_restart(self):
        code = self.code()
        said = self.join(code)
        letin.end()
        self.assertEqual((self.join(code), len(self.listed())), (said, 1))
        self.assertEqual(self.join(code, key=secrets.token_urlsafe(32)), "unknown")

    def test_removed_while_the_disk_is_full(self):
        code = self.code()
        one = self.join(code)["device"]
        with mock.patch.object(signin, "_save", side_effect=OSError("full")), self.assertRaises(OSError):
            invitation.remove(one)
        self.assertEqual((self.join(code), self.get()), ("used", "signed_out"))

    def test_an_error_before_it_is_written_down(self):
        code = self.code()
        with mock.patch.object(invitation, "_in", side_effect=OSError("away")):
            self.assertEqual(self.join(code), "trouble")
        self.assertEqual(self.listed(), [])
        self.assertIsInstance(self.join(code), dict)

    def test_remove_all_ends_what_is_under_way(self):
        for path, body in (("browsers/remove", {"all": True}), ("device", {"remove_all": True})):
            code, other = self.code(), test_signin.Browser(self)
            page = self.asked(other, proof=secrets.token_urlsafe(32))
            self.assertEqual(self.ask(self.home, "POST", f"/api/outside/{path}", json.dumps(body), Content_Type="application/json")[0], 200)
            self.assertEqual((self.join(code), self.press(page, b=other)), ("unknown", "/auth/device?why=press"), path)

    def test_nobody_comes_in_between_the_halves_of_a_removal(self):
        """Somebody who presses without a pause, before and after each step of it."""
        tried = []

        def try_it():
            self.proof, self.key = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
            page = self.begin()[2]
            code = way_back(self.press(page), test_signin.NAME) if b"Let this device in?" in page else None
            tried.append(self.key if code and isinstance(self.join(code["code"]), dict) else "")

        def between(module, name):
            real = getattr(module, name)

            def step(*args):
                try_it()
                try:
                    return real(*args)
                finally:
                    try_it()

            return mock.patch.object(module, name, step)

        for everything in (True, False):
            for full in (False, True):  # a disk that is full: each step comes all the same
                tried.clear()
                self.b.sign_in()
                shown = next(s["id"] for s in signin.public()["browsers"])
                body = {"all": True} if everything else {"id": shown}
                real = signin._save

                def save(name, d, full=full, real=real):
                    if full and name == "signed-in.json":
                        raise OSError("full")
                    real(name, d)

                with between(signin, "remove_browsers"), between(signin, "remove_browser"), between(letin, "end"), between(invitation, "remove_all"):
                    with mock.patch.object(signin, "_save", save):
                        status = self.ask(self.home, "POST", "/api/outside/browsers/remove", json.dumps(body), Content_Type="application/json")[0]
                self.assertEqual(status, 500 if full else 200)
                self.assertTrue(tried[0], "before it began")
                self.assertEqual([k for k in tried[1:] if k], [], (everything, full))
                self.key = tried[0]
                self.assertEqual(self.get() == "signed_out", everything, "one that was let in before stays when only its browser is removed")
                invitation.remove_all()

    def test_a_browser_that_is_removed_leaves_no_code_of_another_account(self):
        self.settings(people=[test_signin.KIM, {"address": "ada@example.com", "profile": profiles.add("Ada")}])
        self.b.sign_in()
        shown = signin.public()["browsers"][0]["id"]
        self.claims = {"email": "ada@example.com", "sub": "1002"}
        code = self.code()
        letin.end("0" * len(shown))
        self.assertEqual(len(letin._codes), 1, "another browser")
        self.ask(self.home, "POST", "/api/outside/browsers/remove", json.dumps({"id": shown}), Content_Type="application/json")
        self.assertEqual(self.join(code), "unknown")

    def test_a_browser_that_is_removed_leaves_no_code(self):
        self.b.sign_in()
        code = way_back(self.press(self.begin()[2]), test_signin.NAME)["code"]
        self.ask(self.home, "POST", "/api/outside/browsers/remove", json.dumps({"id": "0" * 16}), Content_Type="application/json")
        self.assertEqual(len(letin._codes), 1, "another one")
        shown = signin.public()["browsers"][0]["id"]
        self.ask(self.home, "POST", "/api/outside/browsers/remove", json.dumps({"id": shown}), Content_Type="application/json")
        self.assertEqual(self.join(code), "unknown")

    def test_a_key_that_is_there_already(self):
        self.let_in()
        self.proof = secrets.token_urlsafe(32)
        self.assertEqual(self.join(self.code()), "unclear")

    def test_its_key_takes_no_invitation(self):
        self.let_in()
        secret = invitation.invite("main", {})["text"].split("/")[5]
        for ask in (lambda: invitation.redeem(secret, self.key, "x"), lambda: invitation.reserve(signin._hash(secret), signin._hash(self.key), "x")):
            with self.assertRaises(invitation.Refused) as e:
                ask()
            self.assertEqual(e.exception.why, "unclear")
        self.assertEqual((len(self.listed()), invitation._devices(), invitation._waiting()), (1, {}, {}))

    def test_its_time(self):
        code, now = self.code(), time.monotonic()
        with mock.patch.object(letin.time, "monotonic", return_value=now + letin.GOOD + 1):
            self.assertEqual(self.join(code), "old")
        self.assertIsInstance(self.join(code), dict)
        with mock.patch.object(letin.time, "monotonic", return_value=now + letin.GOOD + 1):
            self.assertIsInstance(self.join(code), dict, "its answer got lost")

    def test_what_ends_a_code(self):
        for change, why in (({"opened": "x"}, "unknown"), ({"people": []}, "unknown"), ({"on": False}, "trouble")):
            self.settings(people=[test_signin.KIM])
            code = self.code()
            self.settings(**{"people": signin._people(), **change})
            self.assertEqual(self.join(code), why, change)

    def test_a_full_disk(self):
        code = self.code()
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            self.assertEqual(self.join(code), "trouble")
        self.assertIsInstance(self.join(code), dict, "the same again, later")

    def test_so_many_for_one_person(self):
        with mock.patch.object(invitation, "MOST_SIGNED", 1):
            waits = self.code()
            self.let_in()
            self.assertEqual(self.join(waits, key=secrets.token_urlsafe(32)), "full")
            self.assertIn(b"no room for one more", self.asked())


class WhoseItIsTest(LetInTest):
    def test_it_goes_with_its_person(self):
        self.let_in()
        mark = signin._people()[0]["mark"]
        self.settings(people=[])
        self.assertEqual((self.get(), self.listed()), ("signed_out", []))
        self.settings(people=[test_signin.KIM])
        self.assertEqual(self.get(), "signed_out", "there again, as somebody new")
        self.settings(people=[{**test_signin.KIM, "mark": mark}])
        self.assertIsInstance(self.get(), dict)
        signin.remove_person("Kim@example.com")
        invitation.leave_person("Kim@example.com")
        self.assertEqual(invitation._signed(), {})

    def test_one_that_was_not_used_for_long_is_still_listed(self):
        one = self.let_in()["device"]
        self.assertEqual([(d["new"], d["unused"]) for d in self.listed()], [(True, False)])
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 91 * 86400):
            self.assertEqual([(d["id"], d["new"], d["unused"]) for d in self.listed()], [(one, False, True)])
            invitation.remove(one)
            self.assertEqual(self.listed(), [])

    def test_what_a_full_disk_left_goes_with_the_next_one(self):
        self.let_in()
        old = next(iter(invitation._signed()))
        self.settings(people=[test_signin.KIM])  # off the list and on it again, and nobody could write the first half down
        self.key = secrets.token_urlsafe(32)
        self.let_in()
        self.assertEqual((len(invitation._signed()), old in invitation._signed()), (1, False))

    def test_removed_at_home(self):
        self.let_in()
        status, _, said = self.ask(self.home, "POST", "/api/outside/people/remove", json.dumps({"address": "kim@example.com"}), Content_Type="application/json")
        self.assertEqual((status, json.loads(said)["devices"], invitation._signed(), self.get()), (200, [], {}, "signed_out"))

    def test_who_could_not_be_removed_stays(self):
        self.let_in()
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            status = self.ask(self.home, "POST", "/api/outside/people/remove", json.dumps({"address": "kim@example.com"}), Content_Type="application/json")[0]
        self.assertEqual(status, 500)
        self.assertIsInstance(self.get(), dict, "still on the list")

    def test_the_profile_is_the_persons_of_now(self):
        self.let_in()
        two = profiles.add("Ada")
        self.settings(people=[{**signin._people()[0], "profile": two}])
        self.assertEqual((self.get()["profile"], self.listed()[0]["profile"]), (two, two))
        with self.assertRaises(signin.SetupError):
            invitation.change(self.listed()[0]["id"], profile="main")
        profiles.remove(two)
        self.assertEqual(self.get(), "trouble", "its person is there, the profile is not: it keeps its key")

    def test_it_knows_its_server_while_its_person_is_on_the_list(self):
        one, at, random = self.let_in()["device"], "192.168.1.20:8780", secrets.token_urlsafe(32)

        def proves():
            invitation._asked.clear()
            try:
                return "proof" in invitation.prove(one, random, at, ("192.168.1.20", 8780), "192.168.1.30")
            except invitation.Refused as e:
                return e.why

        was = signin._people()[0]
        self.assertIs(proves(), True)
        self.settings(people=[{**was, "profile": "gone"}])
        self.assertEqual((proves(), self.get()), (True, "trouble"), "at home it knows where it is, and outside it stays out")
        self.settings(people=[{**was, "mark": "another"}])
        self.assertEqual(proves(), "no_proof", "off the list, and there again as somebody new")
        self.settings(people=[])
        self.assertEqual(proves(), "no_proof")
        self.settings(people=[was])
        invitation.remove(one)
        self.assertEqual(proves(), "no_proof")

    def test_what_cannot_be_read_signs_nobody_out(self):
        self.let_in()
        (self.root / "google-signin.json").write_text("{")
        self.assertEqual(self.get(), "trouble")

    def test_the_list_at_home(self):
        one = self.let_in()["device"]

        def tell(**body):
            status, _, said = self.ask(self.home, "POST", "/api/outside/device", json.dumps({"id": one, **body}), Content_Type="application/json")
            return status, json.loads(said).get("devices")

        self.assertEqual(tell(seen=True)[1][0]["new"], False)
        self.assertEqual(tell(name="Bath")[1][0]["name"], "Bath")
        self.assertEqual(tell(profile="main")[0], 400)
        self.assertEqual(tell(remove=True), (200, []))
        self.assertEqual(self.get(), "signed_out")
        self.key, self.proof = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        self.let_in()
        self.assertEqual(tell(remove_all=True), (200, []))
        self.assertEqual(self.get(), "signed_out")

    def test_90_days_and_then_a_week(self):
        self.let_in()
        now = time.time()
        with mock.patch.object(invitation.time, "time", return_value=now + 91 * 86400):
            self.assertEqual(self.get(), "trouble")
        with mock.patch.object(invitation.time, "time", return_value=now + 99 * 86400):
            self.assertEqual(self.get(), "signed_out")
        self.assertEqual(invitation._signed(), {})

    def test_a_wrong_clock_throws_nobody_out(self):
        self.let_in()
        first, self.key, self.proof = self.key, secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        with mock.patch.object(invitation.time, "time", return_value=time.time() + 91 * 86400):
            self.let_in()
        self.assertIsInstance(self.get(key=first), dict, "the clock is right again")

    def test_a_version_before_does_not_know_it(self):
        """Gone back to one that knows no such device: it writes the file without them, and lets none of them in."""
        self.let_in()
        self.assertEqual(json.loads((self.root / invitation.FILE).read_text())["devices"], {})

    def test_the_proof_at_home(self):
        one, at, random = self.let_in()["device"], ("192.168.1.20", 8780), secrets.token_urlsafe(32)
        self.assertEqual(len(invitation.prove(one, random, "192.168.1.20:8780", at, "x")["proof"]), 64)
        self.settings(people=[])
        with self.assertRaises(invitation.Refused):
            invitation.prove(one, random, "192.168.1.20:8780", at, "x")

    def test_home_does_not_have_these_pages(self):
        access.own_door = False
        self.assertNotEqual(self.ask(self.home, "GET", "/auth/device")[0], 200)


class EndsTest(LetInTest):
    def setUp(self):
        super().setUp()
        self.settings(people=[{**test_signin.KIM, "mark": "kims"}])  # as after a first sign-in

    def person(self, address="kim@example.com", session="one"):
        return {"by": session, "browser": session, "address": address, "mark": "kims"}

    def test_what_is_over_is_thrown_away_when_something_new_is_kept(self):
        letin.question(self.person(session="one"), "a" * 64, "Tablet")
        with mock.patch.object(letin.time, "monotonic", return_value=time.monotonic() + letin.ASKING + 1):
            letin.question(self.person(session="two"), "a" * 64, "Tablet")
        self.assertEqual(list(letin._questions), ["two"])

    def test_a_press_after_the_question_ran_out_or_the_door_was_shut_says_nothing(self):
        later = mock.patch.object(letin.time, "monotonic", return_value=time.monotonic() + letin.ASKING + 1)
        shut = mock.patch.object(signin, "is_on", lambda *a: False)
        again = mock.patch.object(signin, "opened", lambda d: "another time")
        for change in (later, shut, again):
            word = letin.question(self.person(), "a" * 64, "Tablet")
            with change:
                self.assertEqual(letin.answer(self.person(), word, True), "")
        self.assertEqual(len(letin._codes), 0)

    def test_who_signed_in_for_one_question_is_nobody_for_another(self):
        person = {"address": "kim@example.com", "mark": "kims"}
        token = letin.signed_in_for_it(person, "a" * 64)
        self.assertEqual(letin.who(token, None, "a" * 64)["address"], "kim@example.com")
        self.assertIsNone(letin.who(token, None, "b" * 64))
        self.assertIsNone(letin.who("", None))
        self.assertIsNone(letin.who("", {"session": "s", "address": "", "mark": ""}))

    def test_a_list_of_devices_that_cannot_be_read_asks_nothing(self):
        self.begin()
        self.assertEqual(self.google(), "/auth/device")
        with mock.patch.object(invitation, "has_many", side_effect=OSError):
            status, _, page = self.b.ask("GET", "/auth/device")
        self.assertEqual(status, 200)
        self.assertNotIn(b'name="word"', page)
        self.assertEqual(len(letin._questions), 0)

    def test_only_a_known_why_puts_a_note_on_the_question(self):
        self.begin()
        self.google()
        for why, note in (("press", True), ("stopped", True), ("made-up", False), ("", False)):
            page = self.b.ask("GET", f"/auth/device?why={why}")[2]
            self.assertIn(b'name="word"', page)
            self.assertEqual(b'class="note"' in page, note, why)

    def test_a_device_must_bring_three_secrets_of_its_own(self):
        a, b = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        for code, proof, key in ((a, a, b), (a, b, b), (a, b, a), ("", a, b), (a, None, b), (a, b, "short")):
            with self.assertRaises(invitation.Refused) as e:
                letin.redeem(code, proof, key)
            self.assertEqual(e.exception.why, "unclear")


for cls in (QuestionTest, CodeTest, WhoseItIsTest, EndsTest):  # not the tests of the sign-in once more
    for name in [n for n in dir(test_signin.SignInTest) if n.startswith("test_") and n not in vars(cls)]:
        setattr(cls, name, None)
del LetInTest, test_door

if __name__ == "__main__":
    unittest.main()
