"""Signing in at the port for outside (server/signin.py, server/door.py), against a pretend Google on localhost."""

import base64
import hashlib
import http.server
import json
import threading
import time
import unittest
import urllib.parse
import zipfile
from unittest import mock

import test_door

from server import backup, config, door, handler, profiles, signin

NAME = "music.example.com"
CLIENT = {"on": True, "host": NAME, "client_id": "123.apps.googleusercontent.com", "client_secret": "s3cret"}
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
        for p in (mock.patch.object(signin, "TOKEN", f"http://127.0.0.1:{httpd.server_address[1]}/token"), mock.patch("builtins.print")):
            self.said = p.start()
            self.addCleanup(p.stop)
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

    def test_in_and_out(self):
        self.assertEqual(self.b.ask("GET", "/")[1]["Location"], "/auth/")
        self.assertEqual(self.me(), 401)
        asked = self.b.to_google()
        self.assertEqual((asked["redirect_uri"], asked["scope"]), (f"https://{NAME}/auth/callback", "openid email profile"))
        self.assertNotIn(self.b.jar[door.START], str(asked), "the secret stays in the browser")
        status, headers, _ = self.b.back(asked)
        self.assertEqual((status, headers["Location"], headers["Cache-Control"], headers["Referrer-Policy"]), (303, "/", "no-store", "no-referrer"))
        self.assertEqual(set(self.b.jar), {door.SESSION})
        self.assertEqual(self.me(), {"address": "kim@example.com", "profile": "main"})
        self.assertEqual(signin._people()[0]["number"], "1001", "noted")
        [s] = signin._sessions().values()
        self.assertEqual(s["browser"], "Safari on iPhone")
        self.assertEqual([self.b.ask("GET", p)[0] for p in ("/api/albums", "/api/libraries")], [200, 403], "in, and only to what is on the list")
        was = dict(self.b.jar)
        self.assertEqual(self.b.ask("POST", "/auth/out", "{}", Content_Type="application/json")[0], 200)
        self.assertEqual((self.b.jar, signin._sessions()), ({}, {}))
        self.b.jar = was
        self.assertEqual(self.me(), 401, "a key that was kept is worth nothing")

    def test_only_hashes_and_nobody_else_may_read(self):
        self.b.sign_in()
        for name in ("google-signin.json", "signed-in.json"):
            f = self.root / name
            self.assertEqual(f.stat().st_mode & 0o777, 0o600)
            self.assertNotIn(self.b.jar[door.SESSION], f.read_text())
        self.assertNotIn("kim", str(self.said.call_args_list).lower())
        self.assertIn("K***@example.com", str(self.said.call_args_list))

    def refused(self, why, b=None):
        self.assertEqual((b or self.b).sign_in(), f"/auth/?why={why}")
        self.assertEqual((self.me(b), signin._sessions()), (401, {}))

    def test_who_is_not_let_in(self):
        for claims, why in (
            ({"email": "stranger@example.com"}, "not_listed"),
            ({"email": "kim@example.com.evil.example"}, "not_listed"),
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
        with mock.patch.object(signin, "_tried", signin.collections.deque(maxlen=signin.TRIES)):
            for _ in range(signin.TRIES):
                self.b.back(self.b.to_google(), "nonsense")
            self.refused("busy")
        with mock.patch.object(signin, "_asking", signin.access.Share(0)):
            self.refused("busy")

    def test_not_too_many_sessions(self):
        with mock.patch.object(signin, "MOST_SESSIONS", 2):
            for _ in range(3):
                Browser(self).sign_in()
        self.assertEqual(len(signin._sessions()), 2)

    def test_the_page(self):
        status, headers, said = self.b.ask("GET", "/auth/?why=not_listed")
        self.assertEqual((status, headers["X-Frame-Options"], headers["Cache-Control"]), (200, "DENY", "no-store"))
        self.assertIn(door.WHY["not_listed"].encode(), said)
        self.assertIn(b"--wx-primary:", said)
        self.assertNotIn(b"<script", said)
        self.assertNotIn(b"alert(1)", self.b.ask("GET", "/auth/?why=%3Cscript%3Ealert(1)%3C/script%3E")[2])
        self.assertEqual({"again", "stopped", "not_listed", "not_verified", "no_google", "busy", "not_ready"} - set(door.WHY), set())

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

    # ── what the owner sets, at home ──

    def set(self, what, body, where=None, **h):
        with mock.patch.object(config, "OUTSIDE", True), mock.patch.object(door, "follow"):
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

    def test_only_at_home_and_only_when_there_is_such_a_port(self):
        self.b.sign_in()
        out = {"X_Forwarded_For": "8.8.8.8"}
        self.assertEqual(self.set("switch", {"on": False}, **out)[0], 403)
        self.assertEqual(self.b.ask("POST", "/api/outside/switch", '{"on": false}', Content_Type="application/json")[0], 403)
        self.assertEqual(self.b.ask("GET", "/api/outside")[0], 403)
        with mock.patch.object(config, "OUTSIDE", True):
            self.assertEqual(self.ask(self.home, "GET", "/api/outside", **out)[0], 403)
            status, _, said = self.ask(self.home, "GET", "/api/outside")
            self.assertEqual((status, json.loads(said)["on"], json.loads(said)["pin"]), (200, True, False))
        self.assertEqual(self.ask(self.home, "GET", "/api/outside")[0], 404)
        self.assertEqual(self.ask(self.home, "POST", "/api/outside/switch", "{}", Content_Type="application/json")[0], 404)

    def test_nothing_of_it_in_a_backup(self):
        self.b.sign_in()
        made = self.root / "b.zip"
        backup._write_zip(made, None, config.USER_DB_FILE)
        with zipfile.ZipFile(made) as z:
            self.assertFalse([n for n in z.namelist() if "sign" in n], z.namelist())
            for n in z.namelist():
                self.assertNotIn(b"kim@example.com", z.read(n), n)


if __name__ == "__main__":
    unittest.main()
