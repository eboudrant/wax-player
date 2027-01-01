"""Signing in at the port for outside (server/signin.py, server/door.py), against a pretend Google on localhost."""

import base64
import hashlib
import http.client
import http.server
import json
import socket
import threading
import time
import unittest
import urllib.parse
import zipfile
from unittest import mock

import test_door

from server import backup, config, door, handler, profiles, signin

NAME = "music.example.com"
SERVER = "DoorServer"
CLIENT = {"on": True, "by": signin.BY[True], "host": NAME, "client_id": "123.apps.googleusercontent.com", "client_secret": "s3cret"}
KIM = {"address": "kim@example.com", "profile": "main"}


class PretendGoogle(http.server.BaseHTTPRequestHandler):
    """The token endpoint: a code works once, for the client and the browser it was made for."""

    g: dict = {}

    def log_message(self, *_):
        pass

    def do_POST(self):
        g = self.g
        form = dict(urllib.parse.parse_qsl(self.rfile.read(int(self.headers["Content-Length"])).decode()))
        g["asked"].append(form)
        code = g["codes"].pop(form["code"], None)
        proof = base64.urlsafe_b64encode(hashlib.sha256(form["code_verifier"].encode()).digest()).rstrip(b"=").decode()
        right = code and proof == code["code_challenge"] and form["redirect_uri"] == code["redirect_uri"]
        right = right and form["client_id"] == CLIENT["client_id"] and form["client_secret"] == CLIENT["client_secret"]
        status, said = (200, {"id_token": g["token"](code)}) if right else (400, {"error": "invalid_grant"})
        if g.get("status"):
            status = g["status"]
        data = g.get("raw") or json.dumps(said).encode()
        self.send_response(status)
        if status == 302:
            self.send_header("Location", g["elsewhere"])
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class Browser:
    """Keeps cookies as a browser does, and goes where Google sends it."""

    def __init__(self, test):
        self.t, self.jar = test, {}

    def ask(self, method, path, body=None, **h):
        if self.jar:
            h["Cookie"] = "; ".join(f"{k}={v}" for k, v in self.jar.items())
        status, headers, said = self.t.ask(self.t.door, method, path, body, **h)
        for c in headers.get_all("Set-Cookie") or []:
            name, _, rest = c.partition("=")
            value = rest.partition(";")[0]
            self.t.assertTrue(name.startswith("__Host-"))
            for part in ("Path=/", "Secure", "HttpOnly", "SameSite=Lax"):
                self.t.assertIn(part, c)
            self.jar.pop(name, None)
            if value:
                self.jar[name] = value
        return status, headers, said

    def to_google(self) -> dict:
        status, headers, _ = self.ask("GET", "/auth/google")
        self.t.assertEqual(status, 303)
        to = urllib.parse.urlparse(headers["Location"])
        self.t.assertEqual(f"{to.scheme}://{to.netloc}{to.path}", signin.CONSENT)
        return dict(urllib.parse.parse_qsl(to.query))

    def back(self, asked: dict, code: str = "", **more):
        q = urllib.parse.urlencode({"state": asked["state"], "code": code or self.t.a_code(asked), **more})
        return self.ask("GET", f"/auth/callback?{q}", User_Agent="Mozilla/5.0 (iPhone) Version/19.0 Safari/604.1")

    def sign_in(self):
        return self.back(self.to_google())[1]["Location"]


class SignInTest(test_door.Doors):
    def setUp(self):
        super().setUp()
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), PretendGoogle)
        threading.Thread(target=httpd.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        self.g = PretendGoogle.g = {"codes": {}, "asked": [], "token": self.a_token}
        self.claims = {}
        signin._tried.clear()
        signin._read.clear()
        signin._ended.clear()
        signin._noted.clear()
        for p in (mock.patch.object(signin, "TOKEN", f"http://127.0.0.1:{httpd.server_address[1]}/token"), mock.patch("builtins.print")):
            self.said = p.start()
            self.addCleanup(p.stop)
        self.pin()
        self.settings(people=[KIM])
        self.b = Browser(self)

    def settings(self, **more):
        signin._save("google-signin.json", {**CLIENT, **more})

    def a_code(self, asked):
        self.g["codes"][code := f"code-{len(self.g['asked'])}-{len(self.g['codes'])}"] = asked
        return code

    def a_token(self, asked):
        claims = {
            "iss": "https://accounts.google.com",
            "aud": CLIENT["client_id"],
            "azp": CLIENT["client_id"],
            "exp": time.time() + 3600,
            "sub": "1001",
            "email": "Kim@example.com",
            "email_verified": True,
            "nonce": asked["nonce"],
        }
        claims = {k: v for k, v in {**claims, **self.claims}.items() if v is not None}
        return ".".join(base64.urlsafe_b64encode(json.dumps(p).encode()).rstrip(b"=").decode() for p in ({"alg": "RS256"}, claims, "signature"))

    def me(self, b=None):
        status, _, said = (b or self.b).ask("GET", "/auth/me")
        return json.loads(said) if status == 200 else status

    def test_the_list_is_away(self):
        self.b.sign_in()
        mark = signin._people()[0]["mark"]
        self.assertTrue(signin.is_on_list("Kim@Example.com", mark))
        self.assertFalse(signin.is_on_list("Kim@Example.com", "another"))
        (config.DATA_DIR / "google-signin.json").unlink()
        with self.assertRaises(signin.Unreadable):  # nobody can say that they are not on it
            signin.is_on_list("kim@example.com", mark)
        self.assertEqual(self.me(), 401)

    def test_who_it_is_could_not_be_written_down(self):
        asked = self.b.to_google()
        secret = self.b.jar["__Host-" + door.START.removeprefix("__Host-")]
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            with self.assertRaises(signin.SignInError) as e:
                signin.finish_for_a_question(asked["state"], self.a_code(asked), "", secret)
        self.assertEqual(e.exception.why, "trouble")
        self.assertEqual(self.me(), 401)

    def test_in_and_out(self):
        self.assertEqual(self.b.ask("GET", "/")[1]["Location"], f"https://{NAME}/auth/")
        self.assertIn(f'<a href="https://{NAME}/auth/google">'.encode(), self.b.ask("GET", "/auth/")[2], "whoever came by plain http goes on with https")
        with mock.patch.object(signin, "host", return_value=""):
            self.assertEqual(door.DoorHandler._home(), "", "no name: never the address of somebody else")
        self.assertEqual(self.me(), 401)
        asked = self.b.to_google()
        self.assertEqual((asked["redirect_uri"], asked["scope"]), (f"https://{NAME}/auth/callback", "openid email"))
        self.assertNotIn(self.b.jar[door.START], str(asked), "the secret stays in the browser")
        status, headers, _ = self.b.back(asked)
        self.assertEqual((status, headers["Location"], headers["Cache-Control"], headers["Referrer-Policy"]), (303, "/", "no-store", "no-referrer"))
        self.assertEqual(set(self.b.jar), {door.SESSION, door.KNOWN})
        self.assertEqual(self.me(), {"address": "kim@example.com", "profile": "main"})
        self.assertEqual(signin._people()[0]["number"], "1001", "noted")
        [s] = signin._sessions().values()
        self.assertEqual(s["browser"], "Safari on iPhone")
        self.assertEqual([self.b.ask("GET", p)[0] for p in ("/api/albums", "/api/libraries")], [200, 403], "in, and only to what is on the list")
        status, headers, _ = self.b.ask("GET", "/auth/")
        self.assertEqual((status, headers["Location"]), (303, "/"), "signed in already")
        self.assertEqual(self.b.ask("GET", "/auth/?why=again")[0], 200, "something is to be said")
        was = dict(self.b.jar)
        self.assertEqual(self.b.ask("POST", "/auth/out", "{}", Content_Type="application/json")[0], 200)
        self.assertEqual((set(self.b.jar), signin._sessions()), ({door.KNOWN}, {}))
        self.b.jar = was
        self.assertEqual(self.me(), 401, "a key that was kept is worth nothing")
        self.b.jar = {door.SESSION: was[door.KNOWN]}
        self.assertEqual(self.me(), 401, "and being known opens nothing")

    def test_only_hashes_and_nobody_else_may_read(self):
        self.b.sign_in()
        for name in ("google-signin.json", "signed-in.json"):
            f = self.root / name
            self.assertEqual(f.stat().st_mode & 0o777, 0o600)
            self.assertNotIn(self.b.jar[door.SESSION], f.read_text())
            self.assertNotIn(self.b.jar[door.KNOWN], f.read_text())
        self.assertNotIn("kim", str(self.said.call_args_list).lower())
        self.assertIn("K***@example.com", str(self.said.call_args_list))

    def refused(self, why, b=None):
        self.assertEqual((b or self.b).sign_in(), f"/auth/?why={why}")
        self.assertEqual((self.me(b), signin._sessions()), (401, {}))

    def test_who_is_not_let_in(self):
        for claims, why in (
            ({"email": "stranger@example.com"}, "not_listed"),
            ({"email": "kim@example.com.evil.example"}, "not_listed"),
            ({"email": "\u212aim@example.com"}, "not_listed"),  # lower() makes a plain k of it
            ({"email_verified": False}, "not_verified"),
            ({"email_verified": "true"}, "not_verified"),
            ({"email_verified": None}, "not_verified"),
            ({"email": None}, "not_verified"),
            ({"aud": "another client"}, "again"),
            ({"aud": [CLIENT["client_id"], "other"]}, "again"),
            ({"azp": "another client"}, "again"),
            ({"aud": "another client", "azp": "another client"}, "again"),
            ({"iss": "https://accounts.example.com"}, "again"),
            ({"exp": time.time() - 3600}, "again"),
            ({"nonce": "of another visit"}, "again"),
            ({"nonce": None}, "again"),
            ({"sub": ""}, "again"),
            ({"sub": None}, "again"),
        ):
            with self.subTest(claims=claims):
                self.claims = claims
                signin._tried.clear()
                self.refused(why)

    def test_nobody_without_a_list(self):
        for people in ([], None, "kim@example.com", [{"address": "kim@example.com"}], [{**KIM, "profile": "gone"}], [{**KIM, "address": ""}]):
            with self.subTest(people=people):
                self.settings(people=people)
                self.refused("not_listed")
        (self.root / "google-signin.json").write_text("{ broken")
        self.assertEqual(self.b.ask("GET", "/auth/google")[1]["Location"], "/auth/?why=not_ready")

    def test_an_address_that_changed_hands(self):
        self.b.sign_in()
        self.claims = {"sub": "2002"}
        other = Browser(self)
        self.assertEqual(other.sign_in(), "/auth/?why=not_listed")
        self.assertEqual((self.me(other), self.me()["profile"]), (401, "main"))

    def test_a_code_is_worth_something_once_and_in_one_browser(self):
        asked = self.b.to_google()
        code = self.a_code(asked)
        thief = Browser(self)
        for jar in ({}, {door.START: "x"}, {door.START: ""}):
            thief.jar = jar
            self.assertEqual(thief.back(asked, code)[1]["Location"], "/auth/?why=again")
        known = {k: signin._made_from("", k) for k in ("state", "nonce")}  # what no secret at all would give: anybody can work it out
        proof = base64.urlsafe_b64encode(hashlib.sha256(signin._made_from("", "verifier").encode()).digest()).rstrip(b"=").decode()
        for jar in ({}, {door.START: ""}):
            thief.jar = jar
            self.assertEqual(thief.back({**asked, **known, "code_challenge": proof})[1]["Location"], "/auth/?why=again")
        thief.to_google()  # one that began a visit of its own
        self.assertEqual(thief.back(asked, code)[1]["Location"], "/auth/?why=again")
        self.assertEqual(self.g["asked"], [], "Google was not even asked")
        was = dict(self.b.jar)
        self.assertEqual(self.b.back(asked, code)[1]["Location"], "/")
        self.b.jar = was
        self.assertEqual(self.b.back(asked, code)[1]["Location"], "/auth/?why=again", "used")

    def test_somebody_elses_code_in_my_visit(self):
        """Nobody is signed in as another by a link: the code was made for another visit."""
        code = self.a_code(Browser(self).to_google())
        self.assertEqual(self.b.back(self.b.to_google(), code)[1]["Location"], "/auth/?why=again")

    def test_google_says_no_is_away_or_says_nonsense(self):
        asked = self.b.to_google()
        self.assertEqual(self.b.back(asked, "x", error="access_denied")[1]["Location"], "/auth/?why=stopped")
        for g, why in (({"status": 500}, "no_google"), ({"raw": b"<html>"}, "no_google"), ({"raw": b"[]"}, "again"), ({"raw": b'{"id_token": 5}'}, "again")):
            with self.subTest(g=g):
                self.g.update({"status": 0, "raw": b"", **g})
                self.refused(why)
        self.g.update({"status": 302, "raw": b"", "elsewhere": signin.TOKEN.replace("/token", "/other")})
        before = len(self.g["asked"])
        self.refused("again")
        self.assertEqual(len(self.g["asked"]), before + 1, "the secret goes nowhere else")
        with mock.patch.object(signin, "TOKEN", "http://127.0.0.1:1/token"):
            self.refused("no_google")
        self.assertEqual(self.ask(self.home, "GET", "/api/status")[0], 200, "home never asks Google")

    def test_whoever_is_in_stays_in_without_google(self):
        self.b.sign_in()
        with mock.patch.object(signin, "TOKEN", "http://127.0.0.1:1/token"):
            self.assertEqual(self.me()["profile"], "main")

    def test_the_way_back_is_the_owners_name_whatever_is_said(self):
        for h in ({"Host": "evil.example"}, {"X_Forwarded_Host": "evil.example"}, {"X_Forwarded_Proto": "http"}, {"Forwarded": "host=evil.example"}):
            asked = self.b.ask("GET", "/auth/google", **h)[1]["Location"]
            self.assertIn(urllib.parse.quote(f"https://{NAME}/auth/callback", safe=""), asked)
            self.assertNotIn("evil", asked)

    def test_the_profile_is_theirs_whatever_is_said(self):
        other = profiles.add("Sam", None, False)
        self.settings(people=[KIM, {"address": "sam@example.com", "profile": other}])
        self.claims = {"email": "sam@example.com", "sub": "7"}
        self.b.sign_in()
        seen = []
        with (
            mock.patch.object(door, "INSIDE", (("GET", door.re.compile("/api/status")),)),
            mock.patch.object(handler.Handler, "_get", lambda h: (seen.append((profiles.current(), h.headers.get("Cookie"))), h.send_json({}))),
        ):
            self.assertEqual(self.b.ask("GET", "/api/status?profile=main", X_Wax_Profile="main")[0], 200)
        self.assertEqual(seen, [(other, None)])

    def test_out_at_once(self):
        def gone():
            self.settings(people=[])

        def a_new_list():  # the same address, put there again: it signs in anew
            self.settings(people=[KIM])

        def no_profile():
            self.settings(people=[{**signin._people()[0], "profile": "gone"}])

        def removed():
            signin.leave(signin._hash(self.b.jar[door.SESSION]))

        def file_away():
            (self.root / "signed-in.json").unlink()

        def long_ago():
            k = signin._hash(self.b.jar[door.SESSION])
            signin._save("signed-in.json", {"sessions": {k: {**signin._sessions()[k], "used": time.time() - signin.DAYS * 86400 - 1}}})

        def closed():
            self.settings(people=signin._people(), on=False)

        for end in (closed, gone, a_new_list, no_profile, removed, file_away, long_ago):
            with self.subTest(end=end.__name__):
                self.settings(people=[KIM])
                self.assertEqual(self.b.sign_in(), "/")
                self.assertEqual(self.me()["profile"], "main")
                end()
                self.assertEqual(self.me(), 401)
                old = dict(self.b.jar)
                self.settings(people=[KIM])
                self.assertEqual(Browser(self).sign_in(), "/")
                self.b.jar = old
                self.assertEqual(self.me(), 401, "nor when they are on the list again, and in with another browser")

    def test_a_long_answer_ends_with_the_session(self):
        self.b.sign_in()
        sent = []

        def for_ever(h):
            h.send_response(200)
            h.end_headers()
            for n in range(500):
                h.wfile.write(b"x")
                sent.append(n)
                if n == 3:
                    self.settings(people=[])
                time.sleep(0.01)

        with (
            mock.patch.object(door, "INSIDE", (("GET", door.re.compile("/media/1")),)),
            mock.patch.object(door, "LOOK_AGAIN", 0.05),
            mock.patch.object(handler.Handler, "_get", for_ever),
        ):
            self.b.ask("GET", "/media/1")
        self.assertLess(len(sent), 100)

    def test_a_long_answer_ends_with_another_profile(self):
        out = door._WhileSignedIn(mock.Mock(), {"session": "s", "address": "a", "profile": "main"})
        for now, ends in (({"session": "s", "address": "a", "profile": "main"}, False), ({"session": "s", "address": "a", "profile": "other"}, True)):
            out._next = 0
            with mock.patch.object(signin, "by_session", lambda _, now=now: now):
                if ends:
                    self.assertRaises(ConnectionResetError, out.write, b"x")
                else:
                    out.write(b"x")

    def test_a_session_lasts_with_its_use(self):
        self.b.sign_in()
        [(k, s)] = signin._sessions().items()
        for ago, noted in ((60, False), (signin.USED_EVERY + 5, True)):
            signin._save("signed-in.json", {"sessions": {k: {**s, "used": int(time.time()) - ago}}})
            _, headers, _ = self.b.ask("GET", "/auth/me")
            self.assertIn(f"Max-Age={signin.DAYS * 86400}", headers["Set-Cookie"])
            self.assertEqual(time.time() - signin._sessions()[k]["used"] < 5, noted)

    def test_another_website_cannot_sign_out_or_change_anything(self):
        self.b.sign_in()
        for h in ({"Origin": "https://evil.example"}, {"Sec_Fetch_Site": "cross-site"}, {"Sec_Fetch_Site": "same-site"}, {"Origin": "null"}):
            self.assertEqual(self.b.ask("POST", "/auth/out", "", **h)[0], 403, h)
        self.assertEqual(self.b.ask("GET", "/auth/out")[0], 403, "no link does it")
        self.assertEqual(self.me()["profile"], "main")
        self.assertEqual(self.b.ask("POST", "/auth/out", "{}", Origin=f"https://{NAME}", Sec_Fetch_Site="same-origin")[0], 200)

    def test_not_too_many_tries(self):
        for _ in range(signin.TRIES):
            self.b.back(self.b.to_google(), "nonsense")
        self.refused("busy")
        signin._tried.clear()
        with mock.patch.object(signin, "_asking", signin.access.Share(0)):
            self.refused("busy")
        self.assertFalse(signin._tried.get(""), "what never got to Google is no try")

    def test_strangers_do_not_keep_out_who_was_here_before(self):
        self.b.sign_in()
        self.b.ask("POST", "/auth/out", "{}", Content_Type="application/json")
        stranger = Browser(self)
        for _ in range(signin.TRIES):
            stranger.back(stranger.to_google(), "nonsense")
        for made_up in ("", "made up"):
            stranger.jar[door.KNOWN] = made_up
            self.assertEqual(stranger.sign_in(), "/auth/?why=busy")
        self.assertEqual(self.b.sign_in(), "/")
        for _ in range(signin.TRIES):
            self.b.back(self.b.to_google(), "nonsense")
        self.assertEqual(self.b.sign_in(), "/auth/?why=busy", "a known one has its limit too")

    # ── the disk, and files that somebody changed by hand ──

    def test_a_full_disk_throws_nobody_out(self):
        self.b.sign_in()
        [(k, s)] = signin._sessions().items()
        signin._note({k: {**s, "used": int(time.time()) - signin.USED_EVERY - 5}})
        with mock.patch.object(signin.os, "open", side_effect=OSError(28, "No space left on device")):
            self.assertEqual(self.me()["profile"], "main")
            self.assertEqual(Browser(self).sign_in(), "/auth/?why=trouble", "told, not left without an answer")
            was = dict(self.b.jar)
            status, _, said = self.b.ask("POST", "/auth/out", "{}", Content_Type="application/json")
            self.assertEqual((status, json.loads(said)), (500, {"error": "signed out, but this server could not write it down"}))
            self.assertNotIn(door.SESSION, self.b.jar)
            self.b.jar = was
            self.assertEqual(self.me(), 401, "signed out all the same")

    def test_what_cannot_be_read_now_is_not_written_over(self):
        self.b.sign_in()
        for name in ("signed-in.json", "google-signin.json"):
            f = self.root / name
            was = f.read_bytes()
            f.chmod(0)
            signin._read.clear()
            other = Browser(self)
            if name == "signed-in.json":
                self.assertEqual((self.me(), other.sign_in()), (401, "/auth/?why=trouble"))
            else:
                with self.assertRaises(OSError):
                    signin._load(name, True)
            f.chmod(0o600)
            self.assertEqual(f.read_bytes(), was)
        self.assertEqual(self.me()["profile"], "main", "still in")
        (self.root / "signed-in.json").write_text("{ broken")
        self.assertEqual(self.b.sign_in(), "/", "one that makes no sense: everybody signs in again")

    def test_a_list_changed_by_hand(self):
        other = profiles.add("Sam", None, False)
        for odd in ("x", None, 5, {"address": 5, "profile": "main"}, {"address": "a@example.com", "profile": ["main"]}):
            self.settings(people=[odd, KIM])
            self.assertEqual(Browser(self).sign_in(), "/", odd)
            self.assertEqual(signin._settings()["people"][0], odd, "nothing of theirs is lost")
        for second in ({**KIM, "profile": other}, {**KIM, "address": "KIM@example.com"}, {**KIM, "profile": "gone"}):
            self.settings(people=[KIM, second])
            b = Browser(self)
            self.assertEqual(b.sign_in(), "/auth/?why=not_listed", "twice there: not said as whom")
        self.settings(people=[KIM], host=" Music.Example.com ")
        self.b.sign_in()
        self.assertEqual(self.b.ask("POST", "/auth/out", "{}", Origin=f"https://{NAME}")[0], 200)

    def test_a_file_left_half_written_opens_nothing(self):
        (self.root / "signed-in.tmp").write_text("old")
        (self.root / "signed-in.tmp").chmod(0o644)
        self.b.sign_in()
        self.assertEqual((self.root / "signed-in.json").stat().st_mode & 0o777, 0o600)

    def test_an_error_nobody_thought_of(self):
        with mock.patch.object(signin, "finish", side_effect=AttributeError("x")):
            self.assertEqual(self.b.sign_in(), "/auth/?why=trouble")

    def test_signing_in_again_when_google_takes_its_time(self):
        self.b.sign_in()
        old = dict(self.b.jar)
        finish = signin.finish
        with mock.patch.object(door, "LOOK_AGAIN", 0.05), mock.patch.object(signin, "finish", lambda *a: (time.sleep(0.2), finish(*a))[1]):
            self.assertEqual(self.b.sign_in(), "/")
        self.assertEqual((self.me()["profile"], len(signin._sessions())), ("main", 1), "in, and the one before is gone")
        self.b.jar = old
        self.assertEqual(self.me(), 401)

    def test_removed_while_google_answers(self):
        """The look at the list and the session are one step: removed before it, and nobody comes in."""
        identity = signin._identity

        def slow(*a):
            who = identity(*a)
            self.settings(people=[])
            return who

        with mock.patch.object(signin, "_identity", slow):
            self.refused("not_listed")

        saved = signin._save

        def looks(name, d):
            self.assertTrue(signin._lock._is_owned(), name)
            saved(name, d)

        self.settings(people=[KIM])
        with mock.patch.object(signin, "_save", looks):
            self.assertEqual(self.b.sign_in(), "/")

    def test_the_list_is_read_anew_while_somebody_is_put_down(self):
        """Another request reads the file in that moment: a first sign-in holds all the same."""
        mark = signin.secrets.token_hex

        def read_anew(n):
            signin._read.clear()
            self.assertEqual(len(signin._people()), 1)
            return mark(n)

        with mock.patch.object(signin.secrets, "token_hex", read_anew):
            self.assertEqual(self.b.sign_in(), "/")
        self.assertEqual(self.me()["profile"], "main")
        self.assertTrue(signin._people()[0]["mark"])

    def test_a_name_that_looks_like_ours_is_not_ours(self):
        """A browser guards __Host- by the exact name; a sibling address of the domain could set one with a blank before it."""
        self.b.sign_in()
        key = self.b.jar[door.SESSION]
        for blank in ("\xa0", "\x85", "\x1c"):
            self.assertEqual(self.ask(self.door, "GET", "/auth/me", Cookie=f"{blank}{door.SESSION}={key}")[0], 401)
            self.assertEqual(self.ask(self.door, "GET", "/auth/me", Cookie=f"{blank}{door.SESSION}=x; {door.SESSION}={key}")[0], 200)

    def test_an_owners_mistake_is_said_as_one(self):
        self.g.update(status=401, raw=b'{"error": "invalid_client"}')
        self.refused("trouble")
        self.assertIn("invalid_client", str(self.said.call_args_list))
        self.g.update(status=400, raw=b'{"error": "a line\\nof theirs"}')
        self.refused("again")
        self.assertNotIn("of theirs", str(self.said.call_args_list))
        self.g.update(status=429, raw=b"{}")
        self.refused("no_google")

    def test_a_time_that_cannot_be_right(self):
        self.b.sign_in()
        [(k, s)] = signin._sessions().items()
        signin._note({k: {**s, "used": time.time() + signin.DAYS * 86400 + 60}})
        self.assertEqual(self.me(), 401)

    def test_a_request_without_a_version(self):
        with mock.patch.object(door.DoorServer, "handle_error") as error, socket.create_connection(self.door, timeout=5) as s:
            s.sendall(b"GET /auth/\r\n\r\n")  # Python 3.12 waits for the empty line
            self.assertIn(b" 400 ", s.recv(100))
            while s.recv(4096):  # to its end: who leaves before is an error of its own there
                pass
        self.assertFalse(error.called)
        self.assertEqual(self.ask(self.door, "GET", "/auth/")[0], 200)

    def test_not_too_many_sessions(self):
        with mock.patch.object(signin, "MOST_SESSIONS", 2):
            for _ in range(3):
                Browser(self).sign_in()
                newest = set(signin._sessions())
                for n, (k, s) in enumerate(sorted(signin._sessions().items(), key=lambda b: b[1]["used"])):  # one after another
                    signin._note({**signin._sessions(), k: {**s, "used": s["used"] - 100 + n}})
        self.assertEqual(len(signin._sessions()), 2)
        self.assertEqual(set(signin._sessions()), newest)

    def test_browsers_come_by_https_only(self):
        """From the first page on, at every step of the way in. Not with what the page asks for then, nor at home."""

        def told(headers):
            return headers.get_all("Strict-Transport-Security")

        only = ["max-age=15552000"]
        self.assertEqual(told(self.b.ask("GET", "/auth/")[1]), only)
        self.assertEqual(told(self.b.ask("GET", "/", Sec_Fetch_Mode="navigate")[1]), only)
        self.assertEqual(told(self.b.ask("GET", "/auth/google")[1]), only)
        self.b.sign_in()
        status, headers, _ = self.b.ask("GET", "/")
        self.assertEqual((status, told(headers)), (200, only))
        self.assertIsNone(told(self.b.ask("GET", "/api/albums")[1]))
        self.assertIsNone(told(self.ask(self.home, "GET", "/")[1]), "at home it is http")

    def test_the_page(self):
        status, headers, said = self.b.ask("GET", "/auth/?why=not_listed")
        self.assertEqual((status, headers["X-Frame-Options"], headers["Cache-Control"]), (200, "DENY", "no-store, no-transform"))
        self.assertEqual(headers["Content-Security-Policy"], door.PAGE_MAY)
        self.assertIn(b"This account is not on the list", said)
        for word in (b"wax", b"wx-", b"/*", b"<!--", b".py"):
            self.assertNotIn(word, said.lower(), "whose it is, or what, is not said")
        for color in (b"--bg: 22 21 20;", b"--bg: 222 219 211;", b"prefers-color-scheme: light"):
            self.assertIn(color, said)
        self.assertNotIn(b"{{", said)
        self.assertNotIn(b"<script", said)
        self.assertNotIn(b"alert(1)", self.b.ask("GET", "/auth/?why=%3Cscript%3Ealert(1)%3C/script%3E")[2])
        self.assertEqual({"again", "stopped", "not_listed", "not_verified", "no_google", "busy", "not_ready", "trouble"} - set(door.PAGES), set())

    def test_the_address_that_is_not_on_the_list(self):
        """Shown once, in the browser that asked, and in no address line."""
        self.claims = {"email": "<b>zoe&{{note}}@example.com"}
        self.refused("not_listed")
        page = "/auth/?why=not_listed"
        self.assertNotIn(b"zoe", Browser(self).ask("GET", page)[2])
        said = self.b.ask("GET", page)[2]
        self.assertIn(b"<b><!--email_off-->&lt;b&gt;zoe&amp;{{note}}@example.com<!--/email_off--></b>", said, "nobody on the way writes over it")
        self.assertNotIn(door.REFUSED, self.b.jar)
        self.assertNotIn(b"zoe", self.b.ask("GET", page)[2])
        self.assertNotIn("zoe", str(self.said.call_args_list))
        self.b.jar[door.REFUSED] = "%%%"
        self.assertEqual(self.b.ask("GET", page)[0], 200)

    def test_nothing_is_kept_on_the_way(self):
        """Covers are the same for ever at home, and any proxy may keep them; from here they are for one browser."""
        self.b.sign_in()
        with (
            mock.patch.object(door, "INSIDE", (("GET", door.re.compile("/static/.+")),)),
            mock.patch.object(config, "STATIC_DIR", config.STATIC_DIR),
        ):
            name = next(p for p in (config.STATIC_DIR / "vendor").rglob("*") if p.is_file())
            _, headers, _ = self.b.ask("GET", f"/static/{name.relative_to(config.STATIC_DIR)}")
        self.assertIn("private", headers["Cache-Control"])
        self.assertNotIn("public", headers["Cache-Control"])
        self.assertIn("private", self.b.ask("GET", "/auth/me")[1]["Cache-Control"])

    # ── what the owner sets, at home ──

    def set(self, what, body, where=None, **h):
        with mock.patch.object(door, "follow"):
            status, _, said = self.ask(where or self.home, "POST", f"/api/outside/{what}", json.dumps(body), Content_Type="application/json", **h)
            return status, json.loads(said)

    def test_from_nothing_to_somebody_who_listens(self):
        (self.root / "google-signin.json").unlink()
        sam = profiles.add("Sam", None, False)
        self.assertEqual(self.set("switch", {"on": True})[0], 400, "not before it is set up")
        self.assertEqual(self.set("address", {"host": f"https://{NAME.upper()}/"})[0], 200)
        self.assertEqual(self.set("client", {"client_id": CLIENT["client_id"], "client_secret": "s3cret"})[0], 200)
        self.assertEqual(self.set("switch", {"on": True})[0], 400, "nobody could come in")
        status, said = self.set("people", {"address": " Kim@Example.com ", "profile": sam})
        self.assertEqual(self.b.ask("GET", "/auth/google")[1]["Location"], "/auth/?why=not_ready", "still off")
        self.assertEqual(self.set("switch", {"on": True})[0], 200)
        self.assertEqual(self.b.sign_in(), "/")
        self.assertEqual(self.me(), {"address": "kim@example.com", "profile": sam})
        status, said = self.set("people", {"address": "kim@example.com", "profile": "main"})
        self.assertEqual(self.me()["profile"], "main", "another profile, from the next thing they do")
        self.assertEqual(
            (said["people"], said["way_back"]), ([{"address": "kim@example.com", "profile": "main", "came": True}], f"https://{NAME}/auth/callback")
        )
        [b] = said["browsers"]
        self.assertEqual((b["address"], b["browser"]), ("kim@example.com", "Safari on iPhone"))
        self.assertNotIn("s3cret", str(said))
        self.assertNotIn(self.b.jar[door.SESSION], str(said))
        self.assertNotIn(signin._hash(self.b.jar[door.SESSION]), str(said))
        self.set("browsers/remove", {"id": b["id"]})
        self.assertEqual(self.me(), 401)
        self.b.sign_in()
        self.set("people/remove", {"address": "KIM@example.com"})
        self.assertEqual((self.me(), signin._sessions(), signin._people()), (401, {}, []))

    def test_what_is_not_taken(self):
        for bad in ("", None, 5, "192.168.1.5", "nas.local", "nas", f"{NAME}:8443", f"{NAME}/x", "a b.com", f"{NAME}\r\nX: y", f"http://{NAME}"):
            self.assertEqual(self.set("address", {"host": bad})[0], 400, bad)
        good = {"client_id": CLIENT["client_id"], "client_secret": "x"}
        for bad in ({"client_id": "123"}, {"client_id": "9.apps.googleusercontent.com", "client_secret": ""}, {"client_secret": "a b"}, {"client_id": None}):
            self.assertEqual(self.set("client", {**good, **bad})[0], 400, bad)
        for bad in (
            {"address": "kim"},
            {"address": "a@b"},
            {"address": "<x>@example.com"},
            {"address": "a@example.com, b@example.com"},
            {"profile": "gone"},
            {"profile": None},
        ):
            self.assertEqual(self.set("people", {**KIM, **bad})[0], 400, bad)
        self.assertEqual(signin._settings()["client_secret"], "s3cret", "as it was")
        self.assertEqual(self.set("client", {**good, "client_secret": ""})[0], 200)
        self.assertEqual(signin._settings()["client_secret"], "s3cret", "kept")
        with mock.patch.object(signin, "MOST_PEOPLE", 1):
            self.assertEqual(self.set("people", {**KIM, "address": "more@example.com"})[0], 400)
        self.assertEqual(self.set("nothing", {})[0], 404)

    def test_only_at_home(self):
        self.b.sign_in()
        out = {"X_Forwarded_For": "8.8.8.8"}
        self.assertEqual(self.set("switch", {"on": False}, **out)[0], 403)
        self.assertEqual(self.b.ask("POST", "/api/outside/switch", '{"on": false}', Content_Type="application/json")[0], 403)
        self.assertEqual(self.b.ask("GET", "/api/outside")[0], 403)
        self.assertEqual(self.ask(self.home, "GET", "/api/outside", **out)[0], 403)
        status, _, said = self.ask(self.home, "GET", "/api/outside")
        self.assertEqual((status, json.loads(said)["on"], json.loads(said)["pin"]), (200, True, True))
        self.token = ""
        self.assertEqual(self.ask(self.home, "GET", "/api/outside")[0], 403, "an admin's")

    def test_the_switch_opens_and_closes_the_port(self):
        signin._save("google-signin.json", {**{k: v for k, v in CLIENT.items() if k != "on"}, "people": [KIM]})  # never switched
        servers = []

        class Pretend:
            def __init__(self, *_):
                servers.append(self)
                self.there = self.serves = True

            def serve_forever(self):
                pass

            shutdown = serve_forever

            def server_close(self):
                self.there = False

        out = {"X_Forwarded_For": "8.8.8.8"}
        turn = lambda on: self.ask(self.home, "POST", "/api/outside/switch", json.dumps({"on": on}), Content_Type="application/json")  # noqa: E731
        self.addCleanup(door.stop)
        with mock.patch.object(door, SERVER, Pretend):
            door.follow()
            self.assertEqual((door.is_open(), signin.access.own_door), (False, False), "home is as it was until the first time")
            self.assertEqual(json.loads(turn(True)[2])["open"], True)
            self.assertEqual((len(servers), servers[0].there, signin.access.own_name), (1, True, NAME))
            self.assertEqual(self.ask(self.home, "GET", "/api/status", **out)[0], 403)
            self.assertEqual(json.loads(turn(False)[2])["open"], False)
            self.assertFalse(servers[0].there)
            self.assertEqual(self.ask(self.home, "GET", "/api/status", **out)[0], 403, "closed for everybody: home's port does not take its place")
            self.assertEqual(self.ask(self.home, "GET", "/api/status")[0], 200)

    def test_the_switch_does_not_shut_out_the_page_it_is_on(self):
        def turn(**h):
            h.update(Content_Type="application/json", Sec_Fetch_Site="same-origin")
            return self.ask(self.home, "POST", "/api/outside/switch", '{"on": true}', **h)

        self.addCleanup(door.stop)
        signin.switch(False)
        with mock.patch.object(door, "follow") as follow:
            for name, word in (("wax.example.net", "ALLOWED_HOSTS"), (NAME, str(config.OUTSIDE_PORT))):
                for h in ({"Host": name}, {"Host": "192.168.1.9:8780", "X_Forwarded_Host": name}, {"Host": "192.168.1.9:8780", "Referer": f"https://{name}/"})[
                    : 3 if name == NAME else 2
                ]:
                    status, _, said = turn(**h)
                    self.assertEqual((status, name in json.loads(said)["error"], word in json.loads(said)["error"]), (400, True, True), h)
            self.assertEqual((signin.is_on(), follow.called), (False, False))
            with mock.patch.object(config, "ALLOWED_HOSTS", "wax.example.net"):
                self.assertEqual(turn(Host="wax.example.net")[0], 200)
            self.assertEqual(turn(Host="192.168.1.9:8780")[0], 200)

    def test_the_name_this_page_was_opened_by_does_not_become_the_one_for_outside(self):
        def name(new, **h):
            body, h = json.dumps({"host": new}), h or {"Host": "wax.example.net"}
            return self.ask(self.home, "POST", "/api/outside/address", body, Content_Type="application/json", **h)[0]

        with mock.patch.object(config, "ALLOWED_HOSTS", "wax.example.net"), mock.patch.object(door, "follow"):
            with mock.patch.object(signin.access, "own_door", True):
                self.assertEqual((name("wax.example.net"), signin.host()), (400, NAME))
                self.assertEqual(name("wax.example.net", Host="192.168.1.9:8780", Origin="https://wax.example.net"), 400, "a proxy that writes another Host")
                self.assertEqual((name("new.example.net"), signin.host()), (200, "new.example.net"))
            self.assertEqual(name("wax.example.net"), 200, "nothing is shut out yet: the switch says it")

    def test_players_that_get_no_music_are_a_line_in_the_log(self):
        with mock.patch.object(door, "_open"), mock.patch("builtins.print") as said:
            self.addCleanup(door.stop)
            for public, lines in (("192.168.1.9", 0), (NAME.upper(), 1)):
                with mock.patch.object(config, "PUBLIC_HOST", public):
                    door.follow()
                self.assertEqual(said.call_count, lines)
            with mock.patch.object(config, "PUBLIC_HOST", ""), mock.patch.object(signin, "host", lambda: ""):
                door.follow()
            self.assertEqual(said.call_count, 1, "no name, no such line")

    def test_what_a_browser_is_called(self):
        iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 26_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) {} Mobile/15E148 Safari/604.1"
        for part, name in (("CriOS/140.0", "Chrome"), ("FxiOS/140.0", "Firefox"), ("EdgiOS/140.0", "Edge"), ("Version/26.0", "Safari")):
            self.assertEqual(signin.browser_name(iphone.format(part)), f"{name} on iPhone")

    def test_a_full_disk_is_said(self):
        with mock.patch.object(signin.os, "open", side_effect=OSError(28, "No space left on device")):
            status, _, said = self.ask(self.home, "POST", "/api/outside/address", '{"host": "new.example.com"}', Content_Type="application/json")
        self.assertEqual((status, "disk" in json.loads(said)["error"], signin.host()), (500, True, NAME))

    def test_the_name_players_use_is_not_the_one_for_outside(self):
        with mock.patch.object(config, "PUBLIC_HOST", "Music.example.org"), self.assertRaises(signin.SetupError):
            signin.set_address("https://music.example.org/")
        signin.set_address("https://music.example.org/")

    def test_settings_that_cannot_be_read_open_nothing(self):
        out = {"X_Forwarded_For": "8.8.8.8"}
        self.addCleanup(setattr, signin.access, "own_door", False)
        self.addCleanup(door.stop)
        for text in ('{"on": tr', "[]"):
            (self.root / "google-signin.json").write_text(text)
            door.start()
            self.assertEqual((door.is_open(), self.ask(self.home, "GET", "/api/status", **out)[0]), (False, 403), text)
        self.assertEqual(self.ask(self.home, "GET", "/api/status")[0], 200)

    def test_a_list_that_cannot_be_read_is_not_begun_anew(self):
        (self.root / "google-signin.json").write_text("{ broken")
        for change in (
            lambda: signin.set_address("new.example.com"),
            lambda: signin.remove_person("x@example.com"),
            lambda: signin.put_person("x@example.com", "main"),
        ):
            with self.assertRaises(OSError):
                change()
        self.assertEqual((self.root / "google-signin.json").read_text(), "{ broken")

    def test_somebody_who_was_there_twice(self):
        self.settings(people=[KIM, KIM])
        self.assertIsNone(signin._person(KIM["address"]))
        signin.put_person(KIM["address"], "main")
        self.assertEqual([p["address"] for p in signin._people()], [KIM["address"]])

    def test_nothing_of_it_in_a_backup(self):
        self.b.sign_in()
        made = self.root / "b.zip"
        backup._write_zip(made, None, config.USER_DB_FILE)
        with zipfile.ZipFile(made) as z:
            self.assertFalse([n for n in z.namelist() if "sign" in n], z.namelist())
            for n in z.namelist():
                self.assertNotIn(b"kim@example.com", z.read(n), n)

    def test_the_door_is_open_only_while_all_of_it_holds(self):
        self.assertTrue(signin.is_on())
        for p in (mock.patch.object(signin.admins, "CAN", False), mock.patch.object(config, "OUTSIDE_NEVER", True)):
            with p:
                self.assertFalse(signin.is_on())
        for missing in ({"host": ""}, {"client_id": 5}, {"client_secret": ""}, {"on": "yes"}, {"by": "off"}):
            self.settings(**missing)
            self.assertFalse(signin.is_on(), missing)
        for d in ({}, {"opened": None, "host": None}):
            self.assertEqual(signin.opened(d), " ")

    def test_without_a_pin_the_switch_goes_off_for_good(self):
        signin.without_a_pin()
        self.assertTrue(signin.is_on(), "there is a PIN: nothing changes")
        with mock.patch.object(signin.admins, "locked", lambda: False):
            self.assertEqual(signin.why_off(), "pin", "said before the switch is written")
        with mock.patch.object(signin.admins, "locked", lambda: False):
            signin.without_a_pin()
        self.assertEqual((signin._settings()["on"], signin.why_off(), signin.is_on()), (False, "pin", False))
        self.settings(on=False, why="else")
        self.assertEqual(signin.why_off(), "", "somebody turned it off: nothing to tell")

    def test_what_cannot_be_read_counts_as_used_and_to_be_closed(self):
        with mock.patch.object(signin, "_load", side_effect=signin.Unreadable("away")):
            self.assertEqual((signin.is_over(), signin.was_on()), (True, True))
        self.assertEqual((signin.is_over(), signin.was_on()), (False, True))
        (self.root / "google-signin.json").unlink()
        self.assertEqual((signin.is_over(), signin.was_on()), (False, False))

    def test_only_entries_that_make_sense_count_as_people_and_sessions(self):
        self.settings(people=[KIM, "x", {"address": "a@example.com"}, {"address": 5, "profile": "main"}, {"address": "", "profile": "main"}])
        self.assertEqual(signin._people(), [KIM])
        self.settings(people="kim@example.com")
        self.assertEqual(signin._people(), [])
        for found in ([], "x", None):
            signin._save("signed-in.json", {"sessions": found})
            self.assertEqual(signin._sessions(), {})
        signin._save("signed-in.json", {"sessions": {"a": "x", "b": {"address": 5}, "c": {"address": "k"}}})
        self.assertEqual(list(signin._sessions()), ["c"])

    def test_signed_in_files_that_cannot_be_read(self):
        (self.root / "signed-in.json").write_text("{")
        self.assertEqual(signin._load("signed-in.json", True), {}, "nonsense: everybody signs in again")
        (self.root / "signed-in.json").unlink()
        (self.root / "signed-in.json").mkdir()
        self.assertEqual(signin._sessions(), {})
        with self.assertRaises(signin.Unreadable):  # it may hold everybody: never written over
            signin._sessions(True)

    def test_nobody_is_who_they_were_without_their_mark(self):
        self.b.sign_in()
        [(k, s)] = signin._sessions().items()
        self.assertIsNone(signin.still(KIM["address"], ""))
        self.assertEqual(len(signin.public()["browsers"]), 1)
        for bad in ({"mark": ""}, {"mark": "another"}, {"address": "gone@example.com"}, {"used": "yesterday"}):
            signin._note({k: {**s, **bad}})
            self.assertIsNone(signin.by_session(k), bad)
            self.assertEqual(signin.public()["browsers"], [], bad)
        self.assertEqual((signin._number("5"), signin._number(None), signin._number(5)), (0, 0, 5))

    def test_a_person_without_a_mark_gets_one_at_the_next_sign_in(self):
        self.settings(people=[{**KIM, "number": "1001"}])
        self.b.sign_in()
        self.assertRegex(signin._people()[0]["mark"], r"^[0-9a-f]{16}$")

    def test_google_must_come_with_a_code(self):
        asked = self.b.to_google()
        q = urllib.parse.urlencode({"state": asked["state"]})
        self.assertEqual(self.b.ask("GET", f"/auth/callback?{q}")[1]["Location"], "/auth/?why=stopped")
        self.assertEqual(self.g["asked"], [])

    def test_what_google_says_must_be_whole(self):
        for claims, why in (
            ({"sub": 1001}, "again"),
            ({"sub": ""}, "again"),
            ({"email": None}, "not_verified"),
            ({"email": "kim"}, "not_verified"),
            ({"email": 5}, "not_verified"),
        ):
            with self.subTest(claims):
                self.claims = claims
                self.refused(why)

    def test_the_secret_goes_nowhere_that_is_not_https(self):
        with mock.patch.object(signin, "TOKEN", "http://google.example.com/token"), mock.patch.object(signin.urllib.request, "build_opener") as out:
            self.refused("no_google")
        out.assert_not_called()

    def test_tries_count_for_a_minute(self):
        for _ in range(signin.TRIES):
            self.b.back(self.b.to_google(), "nonsense")
        later = time.monotonic() + signin.TRIES_SECONDS + 1
        with mock.patch.object(signin.time, "monotonic", return_value=later):
            self.assertEqual(self.b.sign_in(), "/")

    def test_what_is_no_name_is_not_taken_as_one(self):
        for name in ("a." * 127 + "com", "music.local", "localhost", "192.168.1.2", "music.example.com:8443", None):
            with self.assertRaises(signin.SetupError, msg=name):
                signin.set_address(name)
        self.assertEqual(signin.host(), NAME)

    def test_on_again_while_it_is_on_keeps_who_was_given_something(self):
        signin.switch(True)
        was = signin.opened(signin._settings())
        signin.switch(True)
        self.assertEqual(signin.opened(signin._settings()), was)
        signin.switch(False)
        signin.switch(True)
        self.assertNotEqual(signin.opened(signin._settings()), was)

    def test_a_session_that_is_gone_is_not_written_back(self):
        self.b.sign_in()
        [(k, s)] = signin._sessions().items()
        later = time.time() + signin.USED_EVERY + 60
        with mock.patch.object(signin.time, "time", return_value=later), mock.patch.object(signin, "_alive", lambda *a: {}):
            signin._noted.clear()
            signin.used(k)
        self.assertEqual(signin._sessions()[k]["used"], s["used"])
        with mock.patch.object(signin, "_save", side_effect=AssertionError("written")):
            signin.leave("no such session")
        self.assertIn(k, signin._sessions())

    def test_signed_out_also_when_it_could_not_be_written_down(self):
        self.b.sign_in()
        key = self.b.jar[door.SESSION]
        with mock.patch.object(signin, "_save", side_effect=OSError("full")):
            status = self.b.ask("POST", "/auth/out", "{}", Content_Type="application/json")[0]
        self.assertEqual(status, 500)
        self.assertNotIn(door.SESSION, self.b.jar)
        self.assertIsNone(signin.by_key(key))

    def test_signing_in_anew_works_when_the_old_session_cannot_be_struck(self):
        self.b.sign_in()
        old = self.b.jar[door.SESSION]
        with mock.patch.object(signin, "leave", side_effect=OSError("full")) as leave:
            self.assertEqual(self.b.sign_in(), "/")
        leave.assert_called_once_with(signin._hash(old))
        self.assertNotEqual(self.b.jar[door.SESSION], old)

    def test_why_google_cannot_be_asked_is_passed_on(self):
        with mock.patch.object(signin, "begin", side_effect=signin.SignInError("busy")):
            self.assertEqual(self.b.ask("GET", "/auth/google")[1]["Location"], "/auth/?why=busy")

    def test_an_error_of_ours_in_the_sign_in_says_trouble_and_who_leaves_gets_nothing(self):
        with mock.patch.object(signin, "begin", side_effect=RuntimeError("secret words")):
            status, headers, said = self.b.ask("GET", "/auth/google")
        self.assertEqual((status, headers["Location"], said), (303, "/auth/?why=trouble", b""))
        with mock.patch.object(signin, "begin", side_effect=OSError), self.assertRaises(http.client.RemoteDisconnected):
            self.b.ask("GET", "/auth/google")
        with mock.patch.object(door.invitation, "redeem", side_effect=RuntimeError):
            status, headers, said = self.ask(self.door, "POST", "/auth/join", '{"secret": "x"}', Content_Type="application/json")
        self.assertEqual((status, json.loads(said)["why"]), (503, "trouble"))

    def test_an_error_after_the_answer_began_is_not_answered_twice(self):
        def half(handler, *a, **k):
            handler.send_response(200)
            handler.send_header("Content-Length", "0")
            handler.end_headers()
            raise RuntimeError

        with mock.patch.object(door.DoorHandler, "_sign_in_page", half), mock.patch.object(door.DoorHandler, "_go") as go:
            self.assertEqual(self.b.ask("GET", "/auth/")[0], 200)
        go.assert_not_called()

    def test_who_cannot_be_looked_up_is_answered_with_nothing(self):
        self.b.sign_in()
        with mock.patch.object(signin, "by_key", side_effect=OSError), self.assertRaises(http.client.RemoteDisconnected):
            self.b.ask("GET", "/api/albums")

    def test_a_made_up_address_in_the_cookie_is_not_shown(self):
        self.b.jar[door.REFUSED] = "abcde"
        status, headers, said = self.b.ask("GET", "/auth/?why=not_listed")
        self.assertEqual(status, 200)
        self.assertIn(b"somebody else", said)
        self.assertNotIn(b"abcde", said)
        self.assertNotIn(door.REFUSED, self.b.jar, "and it is not kept")

    def test_the_address_is_shown_only_on_the_page_that_says_it_is_not_listed(self):
        self.b.jar[door.REFUSED] = base64.urlsafe_b64encode(b"who@example.com").decode().rstrip("=")
        self.assertNotIn(b"who@example.com", self.b.ask("GET", "/auth/?why=again")[2])

    def test_the_page_asked_by_head_has_no_body(self):
        status, headers, said = self.b.ask("HEAD", "/auth/")
        self.assertEqual((status, said), (200, b""))
        self.assertGreater(int(headers["Content-Length"]), 0)


if __name__ == "__main__":
    unittest.main()
