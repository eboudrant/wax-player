"""The guests of a jam at the port for outside (server/door.py GUEST, server/guests.py): what they may ask, what they are told, and that it is nothing else."""

import http.client
import io
import json
import re
import threading
import time
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

import test_jam
from test_door import METHODS, routes

from server import access, config, database, door, guests, invitation, jam, player, podcasts, profiles
from server.upnp.device import UpnpError

JSON = {"Content-Type": "application/json"}
ROOT = Path(__file__).parent.parent
KIM = {"address": "kim@example.com", "profile": "main", "mark": "m", "session": "kims"}


class Guests(test_jam.Jams):
    def setUp(self):
        super().setUp()
        self.server = door.DoorServer(("127.0.0.1", 0), door.DoorHandler)
        threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        for name, value in (("own_door", access.own_door), ("own_name", access.own_name)):
            self.addCleanup(setattr, access, name, value)
        for p in (
            mock.patch.object(door.signin, "by_key", lambda key: KIM if key == "kim" else None),
            mock.patch.object(door.signin, "used", lambda session: None),
            mock.patch.object(guests, "PATIENCE", 0.05),
            mock.patch.object(door, "_guests", door._Lines("requests of guests")),
            mock.patch.object(door, "_strangers", door._Lines("requests of people who are not signed in")),
            mock.patch.object(door, "_errors", door._Lines("errors")),
        ):
            p.start()
            self.addCleanup(p.stop)
        database.rebuild_search_index()
        self.log = io.StringIO()
        out = redirect_stdout(self.log)
        out.__enter__()
        self.addCleanup(out.__exit__, None, None, None)

    def raw(self, method, path, body=None, secret="", **more):
        until = time.perf_counter() + 2
        while path.startswith("/jam/search") and door._heavy._now and time.perf_counter() < until:
            time.sleep(0.002)  # the search before has its answer a moment before its place is free, and there are two places
        c = http.client.HTTPConnection(*self.server.server_address, timeout=10)
        h = {**({"Cookie": f"{door.PASS}={secret}"} if secret else {}), **(JSON if body is not None else {}), **more}
        try:
            c.request(method, path, body if isinstance(body, bytes | None) else json.dumps(body), h)
            r = c.getresponse()
            return r.status, r.headers, r.read()
        finally:
            c.close()

    def ask(self, method, path, body=None, secret="", **more):
        status, headers, said = self.raw(method, path, body, secret, **more)
        return status, json.loads(said) if headers.get("Content-Type", "").startswith("application/json") else said

    def lea(self, name="Lea"):
        status, headers, said = self.raw("POST", "/jam/join", {"code": self.code(), "name": name})
        self.assertEqual((status, json.loads(said)), (200, {"ok": True}))
        cookie = headers["Set-Cookie"]
        self.assertRegex(cookie, rf"\A{door.PASS}=[\w-]{{43}}; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=21600\Z")
        return cookie.partition("=")[2].partition(";")[0]

    def later(self, seconds=2.0):
        self.now += seconds

    def found(self, secret, text="artist"):
        self.later()
        status, said = self.ask("GET", f"/jam/search?q={text}", secret=secret)
        self.assertEqual(status, 200, said)
        return said["songs"]

    def item(self, at):
        """The word for a line of the queue."""
        return jam._jam.words.word("item", self.pl.queue[at].entry)

    def words(self):
        """The first songs of the library, each with the word that this jam has for it."""
        return [jam._jam.words.word("song", n) for n in self.songs]


class TheDoor(Guests):
    def test_a_pass_opens_nothing_but_the_jams_own_list(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        paths = {
            *routes(),
            *(p for p in ("/api/albums/1", "/art/0123456789abcdef-300.jpg", "/media/1.flac", "/api/files/1", "/static/js/player.js", "/api/jam", "/auth/me")),
        }
        for path in sorted(paths):
            for method in ("GET", "POST"):
                if (method, path) in (("GET", "/"), ("GET", "/api/hello")):
                    continue
                status, said = self.ask(method, path, {} if method == "POST" else None, lea)
                self.assertEqual((status, said), (401, {"error": "sign in first", "sign_in": True}), (method, path))
        self.assertEqual(self.ask("GET", "/api/hello", secret=lea)[1], {"app": "wax-player", "api": 1})

    def test_whoever_is_signed_in_is_a_guest_like_all_others_there(self):
        jam.start(self.pl, "Sam")
        for path in ("/jam/now", "/jam/search?q=song", "/jam/cover/0123456789abcdef"):
            self.assertEqual(self.raw("GET", path, Cookie=f"{door.SESSION}=kim")[0], 401, path)
        with mock.patch.object(invitation, "by_key", side_effect=AssertionError("a key was looked at")):
            self.assertEqual(self.raw("GET", "/jam/now", **{door.KEY: "x"})[0], 401)

    def test_only_what_is_named_is_answered(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        for method in METHODS:
            for path in ("/jamx", "/jam/api/status", "/jam/../api/status", "/jam/%6eow", "/jam//now", "/jam/now/x",
                         "/jam/new", "/jam/page.html", "/jam/font/x.woff2",
                         "/jam/start", "/jam/code", "/jam/away", "/jam/end", "/jam/cover/../../api"):  # fmt: skip
                for secret in ("", lea):
                    status, headers, _ = self.raw(method, path, {}, secret)
                    self.assertIn(status, (400, 401), (method, path))
                    self.assertNotIn("Access-Control-Allow-Origin", headers)
        for method in set(METHODS) - {"GET", "HEAD"}:
            self.assertIn(self.raw(method, "/jam/now", {}, lea)[0], (400, 501), method)
        self.assertEqual(self.raw("HEAD", "/jam/now", secret=lea)[2], b"")

    def test_without_the_switch_there_is_no_such_place(self):
        jam.start(self.pl, "Sam")
        lea, code = self.lea(), self.code()
        shut = (mock.patch.object(jam, "BUILT", False), mock.patch.object(self, "outside", False), mock.patch.object(jam, "is_on", lambda: False))
        for p in shut:
            with p:
                for secret in ("", lea):
                    for method, path, body in (
                        ("GET", "/jam", None),
                        ("GET", "/jam/now", None),
                        ("POST", "/jam/join", {"code": code, "name": "Tom"}),
                        ("GET", "/jam/page.js", None),
                    ):
                        self.assertEqual(self.ask(method, path, body, secret), (401, {"error": "sign in first", "sign_in": True}), path)

    def test_the_page_is_the_same_whether_a_jam_runs_or_not(self):
        before = self.raw("GET", "/jam")
        wrong = self.ask("POST", "/jam/look", {"code": "x" * 43})
        nobody = self.ask("GET", "/jam/now", secret="x" * 43)
        jam.start(self.pl, "Sam")
        self.assertEqual(self.raw("GET", "/jam")[2], before[2])
        self.assertNotIn(b"Sam", before[2])
        self.assertEqual(self.ask("POST", "/jam/look", {"code": "x" * 43}), wrong)
        self.assertEqual((wrong[0], wrong[1]["why"]), (403, "code"))
        old = self.code()
        jam.new_code()
        self.assertEqual(self.ask("POST", "/jam/look", {"code": old}), wrong)
        self.assertEqual(self.ask("GET", "/jam/now", secret="x" * 43), nobody)
        self.assertEqual((nobody[0], nobody[1]["why"]), (401, "out"))
        self.assertEqual(self.ask("POST", "/jam/look", {"code": self.code()}), (200, {"host": "Sam"}))

    def test_the_sign_in_page_says_it_while_the_switch_is_on(self):
        said = "and guests of a jam while it runs"
        self.assertIn(said, self.ask("GET", "/auth/")[1].decode())
        self.assertNotIn(said, self.ask("GET", "/auth/?why=not_listed")[1].decode(), "that page has its own words")
        with mock.patch.object(jam, "is_on", lambda: False):
            page = self.ask("GET", "/auth/")[1].decode()
        self.assertNotIn("jam", page)
        self.assertIn("Only people on the list of this server get in.", page)

    def test_what_may_run_in_the_page(self):
        _, headers, page = self.raw("GET", "/jam")
        may = dict(d.strip().split(" ", 1) for d in headers["Content-Security-Policy"].split(";"))
        self.assertEqual(may["default-src"], "'none'")
        self.assertEqual((may["script-src"], may["style-src"]), (f"https://{test_jam.NAME}/jam/page.js", f"https://{test_jam.NAME}/jam/page.css"))
        self.assertEqual({may[k] for k in ("base-uri", "form-action", "frame-ancestors")}, {"'none'"})
        self.assertEqual((headers["Cache-Control"], headers["Referrer-Policy"], headers["X-Frame-Options"]), ("no-store, no-transform", "no-referrer", "DENY"))
        text = page.decode()
        self.assertEqual(re.findall(r'(?:src|href)="([^"]+)"', text), ["/jam/page.css", "/jam/page.js"])
        self.assertNotRegex(text, r"\son\w+=|style=|<script>")
        for path, kind in (("/jam/page.js", "text/javascript"), ("/jam/page.css", "text/css"), ("/jam/font/michroma.woff2", "font/woff2")):
            status, headers, body = self.raw("GET", path)
            self.assertEqual((status, headers["Content-Type"].partition(";")[0]), (200, kind))
            self.assertTrue(body)
        css = self.raw("GET", "/jam/page.css")[2].decode()
        self.assertEqual(set(re.findall(r"var\((--[\w-]+)\)", css)) - set(re.findall(r"(--[\w-]+):", css)), set())
        for name in jam.COLORS:
            self.assertIn(f'data-color="{name}"', css)
        self.assertEqual(set(re.findall(r"url\(([^)]+)\)", css)), {f"/jam/font/{n}.woff2" for n in door.FONTS})

    def test_names_and_titles_are_never_read_as_html(self):
        js = (ROOT / "static/guest/page.js").read_text()
        self.assertNotRegex(
            js,
            r"(?i)innerHTML|outerHTML|insertAdjacent|document\.write|\beval\b|new Function"
            r"|srcdoc|DOMParser|setHTML|createContextual|localStorage|sessionStorage|indexedDB",
        )

    def test_another_website_can_press_nothing(self):
        jam.start(self.pl, "Sam")
        lea, word = self.lea(), self.words()[5]
        for more in ({"Origin": "https://bad.example"}, {"Sec-Fetch-Site": "cross-site"}, {"Sec-Fetch-Site": "same-site"}):
            self.assertEqual(self.raw("POST", "/jam/add", {"song": word}, lea, **more)[0], 403)
            self.assertEqual(self.raw("POST", "/jam/leave", {}, lea, **more)[0], 403)
        for more in ({"Content-Type": "text/plain"}, {"Content-Type": "application/x-www-form-urlencoded"}):
            self.assertEqual(self.raw("POST", "/jam/add", {"song": word}, lea, **more)[0], 400)
        self.assertEqual(self.pl.waiting_for(), {})
        self.assertEqual(self.raw("POST", "/jam/add", {"song": word}, lea, Origin=f"https://{test_jam.NAME}")[0], 200)

    def test_what_they_send_is_small_and_plain(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        for body in (b"[]", b"{", b"5", b"[" * 1000, b'{"song": "' + b"x" * 1100 + b'"}', b"", b"\xff\xfe"):
            for path in ("/jam/add", "/jam/join", "/jam/look", "/jam/take", "/jam/leave"):
                self.assertEqual(self.ask("POST", path, body, lea)[0], 400, (path, body[:9]))
        for wrong in (None, 5, "x", True, [], {}, self.songs[0], "\ud800"):
            self.assertEqual(self.ask("POST", "/jam/add", {"song": wrong}, lea)[1]["why"], "song")
            self.assertEqual(self.ask("POST", "/jam/take", {"item": wrong}, lea)[1]["why"], "item")
            self.later()


class WhatTheyAreTold(Guests):
    def test_what_plays_and_waits_field_by_field(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        tom = self.lea("Tom")
        self.assertEqual(self.ask("POST", "/jam/add", {"song": self.words()[5]}, lea)[0], 200)
        status, s = self.ask("GET", "/jam/now", secret=tom)
        self.assertEqual(status, 200)
        self.assertEqual(set(s), {"host", "you", "people", "now", "playing", "next", "may_skip", "ends_in"})
        self.assertEqual(
            s["people"][:2], [{"number": 0, "name": "Sam", "letter": "S", "color": "host"}, {"number": 1, "name": "Lea", "letter": "L", "color": "straw"}]
        )
        self.assertEqual((s["host"], s["you"], s["may_skip"], s["playing"]), ("Sam", 2, False, True))
        for line in (s["now"], *s["next"]):
            self.assertEqual(set(line), {"item", "by", "title", "artist", "cover"})
        self.assertEqual([x["by"] for x in s["next"]], [1, 0, 0, 0])
        self.assertEqual(s["next"][0]["title"], database.get_track(self.songs[5])["title"])

    def test_nothing_of_the_house_is_in_any_answer(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        said = json.dumps([self.ask("GET", "/jam/now", secret=lea), self.found(lea), self.ask("POST", "/jam/add", {"song": self.words()[1]}, lea)])
        paths = [database.get_track(n)["path"] for n in self.songs]
        for secret in (*paths, self.dev.udn, self.dev.name, "liked", "album_id", "path", "udn", "profile", config.MUSIC_DIR.name + "/"):
            self.assertNotIn(secret, said)

    def test_a_search(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        found = self.found(lea, "arti")
        self.assertTrue(found)
        for s in found:
            self.assertEqual(set(s), {"song", "title", "artist", "cover"})
            self.assertRegex(s["song"], r"\A[\w-]{16}\Z")
        self.assertLessEqual(len(found), guests.MOST_FOUND)
        for text in ("", "a", "%20", "%20%20%20", "%20a%20", "%09%0A", "%C2%A0%C2%A0%C2%A0", "*", "**", "%25%25", "--", "%22%22", "%00", "%00%00"):
            self.assertEqual(self.found(lea, text), [], text)
        with mock.patch.object(database, "search_tracks", return_value=[]) as asked:
            self.found(lea, "x" * 5000)
        self.assertEqual((asked.call_args.args, asked.call_args.kwargs), (("x" * 100, 30), {}))

    def test_no_song_is_told_that_was_not_searched_for(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.later()
        for path in ("/jam/some", "/jam/some?q=artist", "/jam/songs"):
            status, said = self.ask("GET", path, secret=lea)
            self.assertNotEqual(status, 200, path)
            self.assertNotIn("songs", said or {}, path)
        with mock.patch.object(database, "search_tracks") as asked:
            for path in ("/jam/search", "/jam/search?q=", "/jam/search?q=%20", "/jam/search?p=artist"):
                self.later()
                self.assertEqual(self.ask("GET", path, secret=lea)[:2], (200, {"songs": []}), path)
        asked.assert_not_called()
        self.later()
        self.assertNotIn("songs", self.ask("GET", "/jam/now", secret=lea)[1])

    def test_whoever_comes_again_and_again_has_an_end(self):
        jam.start(self.pl, "Sam")
        code, came = self.code(), 0
        for _ in range(20):
            try:
                secret, _number = jam.join(code, "Lea")
            except jam.Refused as e:
                self.assertEqual(e.why, "later")
                continue
            came += 1
            again, _number = jam.join(code, "Lea", secret)
            self.assertEqual(again, secret, "a good pass is no new guest")
            jam.goes(jam.guest(secret))
        self.assertEqual(came, jam.MOST_GUESTS)
        self.later(4)
        jam.join(code, "Tom", once="b" * 32)
        jam.join(code, "Tom", once="b" * 32)  # the same page once more
        self.refuses("later", jam.join, code, "Kim")

    def test_all_guests_together_change_the_queue_only_so_often(self):
        jam.start(self.pl, "Sam")
        them, song = [self.lea(n) for n in ("Lea", "Tom", "Kim")], self.words()[4]
        self.later()
        said = [self.ask("POST", "/jam/add", {"song": song}, who)[0] for who in them for _ in range(2)]
        self.assertEqual(said, [200] * jam.MOST_CHANGES + [429, 429])
        jam.guest(them[0]).adds.left = 2.0
        self.assertEqual(self.ask("POST", "/jam/take", {"item": "x"}, them[0])[1]["why"], "later")

    def test_what_home_is_told_of_the_jam_is_not_told_here(self):
        kim = profiles.add("Kimberley", None, False)
        self.addCleanup(profiles.remove, kim)
        jam.start(self.pl, "Sam")
        self.pl.queue[1].by = kim
        lea = self.lea()
        home = jam.state()
        self.assertLessEqual({"by", "address", "code_seconds", "player"}, set(home))
        said = [self.ask("GET", path, secret=lea)[1] for path in ("/jam/now", "/jam/search?q=artist")]
        said.append(self.ask("POST", "/jam/look", {"code": self.code()})[1])
        self.assertFalse(any({"by", "address", "code_seconds", "player"} & set(s) for s in said))
        text = json.dumps(said)
        for secret in (self.code(), home["address"], profiles.MAIN, kim, "Kimberley", self.dev.name):
            self.assertNotIn(secret, text)

    def test_a_cover_only_of_what_they_were_shown(self):
        jam.start(self.pl, "Sam")
        lea, tom = self.lea(), self.lea("Tom")
        art = "0123456789abcdef"
        word = jam._jam.words.word("cover", art)
        song = jam._jam.words.word("song", self.songs[0])
        with mock.patch.object(guests.art, "art_path", side_effect=lambda name: ROOT / "static/icon.svg" if name == f"{art}-300.jpg" else None):
            self.assertEqual(self.raw("GET", f"/jam/cover/{word}", secret=tom)[0], 200)
            for wrong in (art, song, "x" * 16):
                self.assertEqual(self.raw("GET", f"/jam/cover/{wrong}", secret=lea)[0], 409, wrong)
            self.assertEqual(self.raw("GET", f"/jam/cover/{word}")[0], 401)
            jam.end()
            jam.start(self.pl, "Sam")
            self.assertEqual(self.raw("GET", f"/jam/cover/{word}", secret=self.lea())[0], 409, "a word is for one jam")

    def test_the_covers_of_what_plays_and_waits(self):
        c = database.conn()
        c.execute("UPDATE albums SET art_hash = '0123456789abcdef'")
        c.commit()
        self.addCleanup(lambda: (database.conn().execute("UPDATE albums SET art_hash = ''"), database.conn().commit()))
        jam.start(self.pl, "Sam")
        lea = self.lea()
        s = self.ask("GET", "/jam/now", secret=lea)[1]
        for word in (s["now"]["cover"], s["next"][0]["cover"], self.found(lea)[0]["cover"]):
            self.assertEqual(jam._jam.words.of("cover", word), "0123456789abcdef")

    def test_words_go_but_those_of_the_queue_stay(self):
        words = jam.Words()
        with mock.patch.object(jam, "MOST_WORDS", 5):
            kept, old = words.word("cover", "a"), words.word("song", 1)
            words.keep({kept})
            for n in range(2, 12):
                words.word("song", n)
            self.assertEqual((words.of("cover", kept), words.of("song", old), len(words._of), len(words._word)), ("a", None, 5, 5))
            self.assertEqual(words.word("cover", "a"), kept)

    def test_private_listening_and_podcasts(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.ask("POST", "/jam/add", {"song": self.words()[5]}, lea)
        with mock.patch.object(player, "_incognito", lambda who: who == profiles.MAIN):
            self.later()
            s = self.ask("GET", "/jam/now", secret=lea)[1]
        self.assertEqual([(x["title"], x["artist"], x["cover"]) for x in (s["now"], s["next"][1])], [("A song", "", "")] * 2)
        self.assertEqual(s["next"][0]["title"], database.get_track(self.songs[5])["title"], "what a guest added is theirs to see")
        with (
            mock.patch.object(podcasts, "is_one", lambda n: n == self.songs[0]),
            mock.patch.object(guests.database, "get_track", side_effect=lambda n: {"title": "T", "artist": "", "album_id": 0}),
        ):
            self.later()
            s = self.ask("GET", "/jam/now", secret=lea)[1]
        self.assertEqual((s["now"]["title"], s["now"]["artist"], s["now"]["cover"]), ("A podcast", "", ""))

    def test_the_devices_own_music(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.pl.external = True
        self.later()
        s = self.ask("GET", "/jam/now", secret=lea)[1]
        self.assertEqual((s["now"]["title"], s["now"]["item"], s["next"]), ("Something else plays", "", []))

    def test_a_busy_player_keeps_nobody_waiting(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        before = self.ask("GET", "/jam/now", secret=lea)[1]
        held, done = threading.Event(), threading.Event()

        def hold():
            with self.pl.lock:
                held.set()
                done.wait(5)

        t = threading.Thread(target=hold)
        t.start()
        held.wait(5)
        self.later()
        self.assertEqual(self.ask("GET", "/jam/now", secret=lea)[1]["next"], before["next"])
        done.set()
        t.join()

    def test_a_change_is_seen_at_once_and_a_busy_player_shows_what_was(self):
        jam.start(self.pl, "Sam")
        lea, tom = self.lea(), self.lea("Tom")
        self.ask("GET", "/jam/now", secret=tom)
        with mock.patch.object(guests, "_look", wraps=guests._look) as looks:
            for _ in range(3):
                self.ask("GET", "/jam/now", secret=tom)
            self.assertEqual(looks.call_count, 0, "one look a second for all of them")
        item = self.ask("POST", "/jam/add", {"song": self.words()[4]}, lea)[1]["item"]
        self.assertIn(item, [x["item"] for x in self.ask("GET", "/jam/now", secret=tom)[1]["next"]])
        before = self.ask("GET", "/jam/now", secret=tom)[1]
        jam._jam.changes += 1
        with mock.patch.object(player, "in_turns", lambda: []):  # on its way to another device
            self.assertEqual(self.ask("GET", "/jam/now", secret=tom)[1]["next"], before["next"])
        with guests._looking:  # another guest's request looks just now
            self.assertEqual(self.ask("GET", "/jam/now", secret=tom)[1]["next"], before["next"])
        real = guests._look

        def look(j, pl):
            seen = real(j, pl)
            j.changes += 1  # somebody adds a song before it is written down
            return seen

        with mock.patch.object(guests, "_look", side_effect=look) as looks:
            self.ask("GET", "/jam/now", secret=tom)
            self.ask("GET", "/jam/now", secret=tom)
        self.assertEqual(looks.call_count, 2, "what was seen before a change is not taken for what is")

    def test_a_long_queue_and_a_browser(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        with mock.patch.object(guests, "MOST_NEXT", 2):
            self.later()
            self.assertEqual(len(self.ask("GET", "/jam/now", secret=lea)[1]["next"]), 2)
        with mock.patch.object(guests.browser, "is_browser", return_value=True):
            self.later()
            self.assertEqual(self.ask("GET", "/jam/now", secret=lea)[1]["now"], None)

    def test_private_listening_of_another_person_at_home(self):
        jam.start(self.pl, "Sam")
        self.pl.queue[2].by = "kim"
        with mock.patch.object(player.profiles, "chosen", lambda p: p):
            for who in ("kim", profiles.MAIN):
                with mock.patch.object(player, "_incognito", lambda p, who=who: p == who):
                    self.assertTrue(self.pl.private_for(profiles.MAIN), who)
            with mock.patch.object(player, "_incognito", lambda p: p == "kim"):
                del self.pl.queue[2]
                self.assertFalse(self.pl.private_for(profiles.MAIN))
            for e in self.pl.queue:
                e.by = "kim"
            with mock.patch.object(player, "_incognito", lambda p: p == profiles.MAIN):
                self.assertTrue(self.pl.private_for(profiles.MAIN), "whoever started the jam")

    def test_an_error_says_nothing_of_itself(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        with mock.patch.object(guests, "now", side_effect=RuntimeError("/volume1/secret")):
            self.assertEqual(self.ask("GET", "/jam/now", secret=lea), (500, {"error": "server error"}))
        self.assertNotIn("secret", self.log.getvalue())
        self.assertIn("RuntimeError", self.log.getvalue())


class WhatTheyDo(Guests):
    def test_join_again_is_the_same_guest(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        for name in ("Lea B", "Lea C"):
            status, said = self.ask("POST", "/jam/join", {"code": "", "name": name}, lea)
            self.assertEqual((status, said), (200, {"ok": True}))
        self.assertEqual([g["name"] for g in jam.state()["guests"]], ["Lea C"])
        self.assertEqual(self.ask("POST", "/jam/join", {"code": self.code(), "name": "\u202e"})[1]["why"], "name")

    def test_a_stranger_does_not_wait_behind_the_host(self):
        jam.start(self.pl, "Sam")
        with jam._changing:  # the host's device takes its time
            self.assertEqual(self.ask("POST", "/jam/join", {"code": "x" * 43, "name": "Tom"})[1]["why"], "code")

    def test_add_and_take_back(self):
        jam.start(self.pl, "Sam")
        lea, tom = self.lea(), self.lea("Tom")
        words = self.words()
        _, one = self.ask("POST", "/jam/add", {"song": words[4]}, lea)
        _, two = self.ask("POST", "/jam/add", {"song": words[5]}, tom)
        self.assertEqual(self.pl.waiting_for(), {1: 1, 2: 1})
        self.assertEqual(self.ask("POST", "/jam/take", {"item": one["item"]}, tom)[1]["why"], "item", "only their own")
        self.assertEqual(self.ask("POST", "/jam/take", {"item": self.item(0)}, lea)[1]["why"], "item")
        self.assertEqual(self.ask("POST", "/jam/take", {"item": two["item"]}, tom)[1]["why"], "later", "each one may reach the device")
        self.later()
        self.assertEqual(self.ask("POST", "/jam/take", {"item": two["item"]}, tom), (200, {"ok": True}))
        self.assertEqual(self.pl.waiting_for(), {1: 1})
        self.assertEqual(jam.state()["guests"][0]["added"], 1)

    def test_so_many_and_so_quick(self):
        jam.start(self.pl, "Sam")
        lea, word = self.lea(), self.words()[4]
        answers = [self.ask("POST", "/jam/add", {"song": word}, lea)[0] for _ in range(3)]
        self.assertEqual(answers, [200, 200, 429])
        for _ in range(8):
            self.later()
            self.assertEqual(self.ask("POST", "/jam/add", {"song": word}, lea)[0], 200)
        self.later()
        self.assertEqual(self.ask("POST", "/jam/add", {"song": word}, lea)[1]["why"], "many")

    def test_searches_have_a_limit_for_each_and_for_all(self):
        jam.start(self.pl, "Sam")
        them = [self.lea(n) for n in ("Lea", "Tom", "Mia")]
        self.later()
        each = [[self.ask("GET", "/jam/search?q=so", secret=s)[0] for _ in range(4)] for s in them]
        self.assertEqual(each, [[200, 200, 200, 429], [200, 200, 200, 429], [429] * 4])

    def test_all_guests_are_one_in_the_doors_counts(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        for _ in range(door.MOST_GUESTS):
            self.assertTrue(door._answers.enter(door.GUESTS, door.MOST_GUESTS))
        try:
            self.assertEqual(self.ask("GET", "/jam/now", secret=lea)[0], 503)
            self.assertEqual(self.raw("GET", "/auth/me", Cookie=f"{door.SESSION}=kim")[0], 200, "the house has room")
        finally:
            for _ in range(door.MOST_GUESTS):
                door._answers.leave(door.GUESTS)
        self.assertEqual(self.ask("GET", "/jam/now", secret=lea)[0], 200)

    def test_skip(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        plays = self.item(0)
        self.assertEqual(self.ask("POST", "/jam/skip", {"item": plays}, lea)[1]["why"], "skip")
        jam.let_skip(True)
        self.assertEqual(self.ask("POST", "/jam/skip", {"item": self.item(1)}, lea)[1]["why"], "skip")
        self.assertEqual(self.ask("POST", "/jam/skip", {"item": plays}, lea), (200, {"ok": True}))
        self.assertEqual(self.pl.index, 1)
        self.pl.poll_once()
        second = self.item(1)
        self.assertEqual(self.ask("POST", "/jam/skip", {"item": second}, lea)[1]["why"], "skip", "once in 10 seconds, all together")
        self.later(11)
        self.pl.transport = "PAUSED_PLAYBACK"
        self.assertEqual(self.ask("POST", "/jam/skip", {"item": second}, lea)[1]["why"], "skip")
        self.pl.transport = "PLAYING"
        self.assertEqual(self.ask("POST", "/jam/skip", {"item": second}, lea)[0], 200)

    def test_a_skip_is_never_stronger_than_stop_or_pause(self):
        jam.start(self.pl, "Sam")
        jam.let_skip(True)
        self.pl.poll_once()
        for press in ("stop", "pause"):
            plays, before = self.pl.queue[self.pl.index].entry, self.pl.index
            number = self.pl._hold()  # pressed; the device has not heard of it yet
            self.assertFalse(self.pl.guest_skips(plays), press)
            self.assertEqual((self.pl._commands, self.pl.index), (number, before), "and it is still the last word")
        self.pl.resume()
        self.pl.transport = "PLAYING"
        self.pl.external = True
        self.assertFalse(self.pl.guest_skips(plays), "other music is not theirs")
        self.pl.external = False
        number = self.pl._commands
        self.assertTrue(self.pl.guest_skips(plays))
        self.assertGreater(self.pl._commands, number, "a Play that is still tried again for the song before is over")

    def test_asked_twice_to_join_is_one_guest(self):
        jam.start(self.pl, "Sam")
        body = {"code": self.code(), "name": "Lea", "once": "a" * 32}
        first, second = (self.raw("POST", "/jam/join", body)[1]["Set-Cookie"].split("=")[1].split(";")[0] for _ in range(2))
        self.assertEqual((len(jam.state()["guests"]), jam.guest(first), jam.guest(second).name), (1, None, "Lea"))
        self.raw("POST", "/jam/join", {**body, "once": "b" * 32})
        for odd in ("short", 5, None, ["a" * 32], "\ud800" * 32):
            self.raw("POST", "/jam/join", {**body, "once": odd})
        self.assertEqual(len(jam.state()["guests"]), 7)
        self.assertEqual(self.ask("POST", "/jam/join", {**body, "code": "x" * 43})[1]["why"], "code")

    def test_a_code_that_ends_while_they_wait(self):
        jam.start(self.pl, "Sam")
        real, code = jam.comes_in, self.code()
        with mock.patch.object(jam, "comes_in", side_effect=[real(code), jam.Refused("code")]):
            self.refuses("code", jam.join, code, "Tom")
        self.assertEqual(jam.state()["guests"], [])

    def test_a_player_that_is_tested_takes_nothing(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        for name in ("testing", "calibrating"):
            with mock.patch.object(self.pl, name, True):
                self.assertEqual(self.ask("POST", "/jam/add", {"song": self.words()[4]}, lea)[1]["why"], "song")
        g_ = jam.guest(lea)
        jam.send_away(1)
        self.refuses("out", jam.of, g_)

    def test_the_door_counts_guests_apart(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        with mock.patch.object(self.server, "guest", wraps=self.server.guest) as counted:
            self.ask("GET", "/jam/now", secret=lea)
            self.ask("GET", "/jam/now", secret="x" * 43)
        self.assertEqual(counted.call_count, 1)
        with mock.patch.object(self.server, "_guests", {1, 2}), mock.patch.object(self.server, "_open", {1: 9.0, 2: 9.0, 3: 9.0}):
            with mock.patch.object(door, "MOST_COMING", 2), mock.patch.object(door.Server, "process_request") as let:
                self.server.process_request(4, None)
        self.assertTrue(let.called, "two guests and one stranger are one stranger")
        with mock.patch.object(door._heavy, "enter", return_value=False) as heavy:
            self.later()
            self.assertEqual(self.ask("GET", "/jam/search?q=artist", secret=lea)[0], 503)
        heavy.assert_called_with(door.GUESTS, door.MOST_GUESTS_HEAVY)
        for _ in range(4):
            door._joining.enter()
        self.assertEqual(self.ask("POST", "/jam/look", {"code": self.code()})[0], 429)
        for _ in range(4):
            door._joining.leave()

    def test_the_log_has_an_end(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        with mock.patch.object(door, "MOST_LINES", 3):
            for _ in range(8):
                self.ask("POST", "/jam/take", {"item": "x"}, lea)
            self.assertLessEqual(self.log.getvalue().count("/jam/take"), 3)
            with mock.patch.object(guests, "now", side_effect=RuntimeError):
                for _ in range(8):
                    self.ask("GET", "/jam/now", secret=lea)
            self.assertEqual(self.log.getvalue().count("an error"), 3)

    def test_leave(self):
        jam.start(self.pl, "Sam")
        lea, tom, code = self.lea(), self.lea("Tom"), self.code()
        self.ask("POST", "/jam/add", {"song": self.words()[4]}, lea)
        status, headers, _ = self.raw("POST", "/jam/leave", {}, lea)
        self.assertEqual((status, "Max-Age=0" in headers["Set-Cookie"]), (200, True))
        self.assertEqual((self.pl.waiting_for(), self.code()), ({}, code))
        self.assertNotIn(1, [x["by"] for x in self.ask("GET", "/jam/now", secret=tom)[1]["next"]], "at once")
        self.assertEqual(self.ask("GET", "/jam/now", secret=lea)[0], 401)
        self.assertEqual(self.ask("GET", "/jam/now", secret=tom)[0], 200)

    def test_after_the_end_and_after_being_sent_away(self):
        jam.start(self.pl, "Sam")
        lea, tom, word = self.lea(), self.lea("Tom"), self.words()[4]
        jam.send_away(1)
        jam_, all_ = (
            jam._jam,
            (
                ("GET", "/jam/now", None),
                ("GET", "/jam/search?q=song", None),
                ("POST", "/jam/add", {"song": word}),
                ("POST", "/jam/take", {"item": 1}),
                ("POST", "/jam/leave", {}),
            ),
        )
        for method, path, body in all_:
            status, said = self.ask(method, path, body, lea)
            self.assertEqual((status, said["why"]), (401, "away"), path)
        self.assertEqual(self.ask("GET", "/jam/now", secret="x" * 43)[1]["why"], "out", "a stranger hears nothing of it")
        self.assertIs(jam._jam, jam_)
        jam.end()
        self.assertEqual(self.ask("GET", "/jam/now", secret=lea)[1]["why"], "out")
        for method, path, body in all_:
            self.assertEqual(self.ask(method, path, body, tom)[0], 401, path)
        self.assertEqual(self.pl.waiting_for(), {})

    def test_the_log(self):
        jam.start(self.pl, "Samantha")
        lea = self.lea("Leandra")
        code, word = self.code(), jam._jam.words.word("cover", "0123456789abcdef")
        self.ask("GET", "/jam/now", secret=lea)
        self.found(lea, "whatisearch")
        self.ask("GET", f"/jam/cover/{word}", secret=lea)
        self.ask("GET", f"/jam/x{word}?{code}", secret=lea)
        said = self.log.getvalue()
        for secret in (lea, code, word, "Leandra", "Samantha", "whatisearch"):
            self.assertNotIn(secret, said.replace(f"/jam/x{word}", ""))
        self.assertIn("somebody joined the jam", said)
        self.assertNotIn("/jam/now", said, "each of them asks it every few seconds")


class WhenSomethingIsNotThere(Guests):
    def test_a_song_that_left_the_library_is_named_as_no_song(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        with mock.patch.object(guests.database, "get_track", return_value=None):
            s = guests.now(lea)
        self.assertEqual((s["now"]["title"], s["now"]["artist"], s["now"]["cover"]), ("A song", "", ""))
        self.assertEqual({x["title"] for x in s["next"]}, {"A song"})

    def test_a_cover_has_a_word_only_where_there_is_one(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        track = {"title": "T", "artist": "A", "album_id": 1}
        get_track = mock.patch.object(guests.database, "get_track", return_value=track)
        get_track.start()
        self.addCleanup(get_track.stop)
        with mock.patch.object(guests.database, "query", return_value=[{"art_hash": "0123456789abcdef"}]):
            word = guests.now(lea)["now"]["cover"]
        self.assertEqual(jam._jam.words.of("cover", word), "0123456789abcdef")
        self.later()
        with mock.patch.object(guests.database, "query", return_value=[]):
            self.assertEqual(guests.now(lea)["now"]["cover"], "")

    def test_a_line_of_the_queue_without_title_or_artist_has_empty_words(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        with mock.patch.object(guests.database, "get_track", return_value={"title": None, "artist": None, "album_id": 1}):
            s = guests.now(lea)
        self.assertEqual((s["now"]["title"], s["now"]["artist"]), ("", ""))

    def test_a_first_look_does_not_wait_long_for_another_one(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        with guests._looking, mock.patch.object(guests, "_look", side_effect=AssertionError("it looked")):
            self.assertEqual((guests.now(lea)["now"], guests.now(lea)["next"]), (None, []))

    def test_a_song_without_title_artist_or_cover_is_found_with_empty_words(self):
        jam.start(self.pl, "Sam")
        bare = [{"id": self.songs[0], "title": None, "artist": None, "art_hash": None}]
        with mock.patch.object(guests.database, "search_tracks", return_value=bare):
            song = guests.search(jam._jam, "so")["songs"][0]
        self.assertEqual((song["title"], song["artist"], song["cover"]), ("", "", ""))

    def test_a_queue_with_no_device_to_play_on_shows_nothing(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        with mock.patch.object(self.pl, "device", None):
            s = guests.now(lea)
        self.assertEqual((s["now"], s["playing"], s["next"]), (None, False, []))

    def test_an_empty_queue_has_no_song_that_plays(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        with mock.patch.object(self.pl, "queue", []), mock.patch.object(self.pl, "index", -1):
            s = guests.now(lea)
        self.assertEqual((s["now"], s["next"]), (None, []))
        self.later()
        with mock.patch.object(self.pl, "index", len(self.pl.queue)):
            self.assertIsNone(guests.now(lea)["now"], "past the last one")

    def test_while_the_queue_is_on_its_way_the_last_look_is_shown(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        with mock.patch.object(player, "in_turns", lambda: []):
            self.assertEqual(guests.now(lea)["next"], [], "and nothing before a first look")
        before = guests.now(lea)
        self.later()
        with mock.patch.object(player, "in_turns", lambda: []):
            self.assertEqual(guests.now(lea)["next"], before["next"])
            for why, what, said in (("song", guests.add, self.words()[4]), ("item", guests.take, self.item(1)), ("skip", guests.skip, self.item(0))):
                self.refuses(why, what, lea, said)
        self.assertEqual(self.pl.waiting_for(), {})

    def test_a_busy_player_is_not_waited_for_long(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        before = guests.now(lea)
        self.later()
        self.pl.queue.pop()
        held, go = threading.Event(), threading.Event()

        def hold():
            with self.pl.lock:
                held.set()
                go.wait(3)

        busy = threading.Thread(target=hold)
        busy.start()
        try:
            held.wait(3)
            self.assertEqual(guests.now(lea)["next"], before["next"])
        finally:
            go.set()
            busy.join()
        self.assertEqual(len(guests.now(lea)["next"]), len(before["next"]) - 1)

    def test_a_second_guest_does_not_wait_while_the_first_one_looks(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        before = guests.now(lea)
        self.later()
        with guests._looking, mock.patch.object(guests, "_look", side_effect=AssertionError("it looked")):
            self.assertEqual(guests.now(lea)["next"], before["next"])

    def test_a_song_that_cannot_be_added_says_so(self):
        jam.start(self.pl, "Sam")
        lea = jam.guest(self.lea())
        self.refuses("song", guests.add, lea, jam._jam.words.word("song", 999999))
        self.assertEqual((self.pl.waiting_for(), lea.added), ({}, 0))

    def test_a_skip_that_the_device_refuses_does_not_count(self):
        jam.start(self.pl, "Sam")
        jam.let_skip(True)
        lea = jam.guest(self.lea())
        plays = self.item(0)
        with mock.patch.object(self.pl, "guest_skips", side_effect=UpnpError("no")):
            self.refuses("skip", guests.skip, lea, plays)
        self.assertEqual(guests.skip(lea, plays), {"ok": True}, "the next one does not wait for it")

    def test_a_skip_of_a_word_that_is_none_does_nothing(self):
        jam.start(self.pl, "Sam")
        jam.let_skip(True)
        lea = jam.guest(self.lea())
        self.refuses("skip", guests.skip, lea, "no such line")
        self.assertEqual((self.pl.index, jam._jam.skipped), (0, float("-inf")))


class WhatGoesWrongAtTheDoor(Guests):
    def test_what_a_guest_sends_must_be_small_and_an_object(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        big = json.dumps({"song": "x" * door.MOST_FROM_GUEST}).encode()
        for body, more in ((b"{", {}), (b"[1]", {}), (b"[" * 900, {}), (big, {}), (b"{}", {"Content-Type": "text/plain"})):
            status, said = self.ask("POST", "/jam/add", body, lea, **more)
            self.assertEqual((status, said["why"]), (400, "asked"), body[:20])
        self.assertEqual(self.pl.waiting_for(), {})

    def test_who_left_meanwhile_gets_nothing_and_no_line_in_the_log(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        with mock.patch.object(guests, "now", side_effect=OSError("gone")), self.assertRaises(http.client.RemoteDisconnected):
            self.raw("GET", "/jam/now", secret=lea)
        self.assertNotIn("an error", self.log.getvalue())

    def test_an_error_after_the_answer_began_is_not_answered_twice(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()

        def half(handler, data, *a, **k):
            handler.send_response(200)
            handler.send_header("Content-Length", "0")
            handler.end_headers()
            raise RuntimeError

        with mock.patch.object(door.DoorHandler, "send_json", autospec=True, side_effect=half) as said:
            self.assertEqual(self.raw("GET", "/jam/now", secret=lea)[0], 200)
        self.assertEqual(said.call_count, 1)

    def test_the_log_says_once_who_came_new(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.ask("POST", "/jam/join", {"code": "", "name": "Lea B"}, lea)
        self.assertEqual(self.log.getvalue().count("somebody joined the jam"), 1)


class TheQueueRanOut(Guests):
    def ran_out(self, ago=60.0):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.pl.index = len(self.pl.queue) - 1
        with self.pl.lock:
            self.pl.dev_stop()
        self.later(ago)
        return lea

    def adds(self, lea):
        self.assertEqual(self.ask("POST", "/jam/add", {"song": self.words()[4]}, lea)[0], 200)
        return self.pl.queue[self.pl.index].track == self.songs[4] and not self.pl.ended

    def test_a_song_starts_it_again(self):
        self.assertTrue(self.adds(self.ran_out()))

    def test_not_after_a_while(self):
        lea = self.ran_out(player.STARTS_AGAIN + 1)
        self.assertFalse(self.adds(lea))
        self.later()
        s = self.ask("GET", "/jam/now", secret=lea)[1]
        self.assertEqual((s["now"], s["playing"], len(s["next"])), (None, False, 1))

    def test_not_when_the_sleep_timer_ended_it_nor_after_a_file_that_could_not_be_had(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.pl.index = len(self.pl.queue) - 1
        self.pl.sleep.set(after="track")
        with self.pl.lock:
            self.pl.dev_stop()
        self.assertEqual(self.pl._ran_out, 0.0)
        self.assertFalse(self.adds(lea))

    def test_not_a_second_time_while_the_music_plays(self):
        lea = self.ran_out()
        self.assertTrue(self.adds(lea))
        with mock.patch.object(self.pl, "_play_at", side_effect=AssertionError("it plays already")):
            self.later()
            self.assertEqual(self.ask("POST", "/jam/add", {"song": self.words()[5]}, lea)[0], 200)

    def test_not_when_pause_is_pressed_as_the_last_song_ends(self):
        jam.start(self.pl, "Sam")
        lea = self.lea()
        self.pl.index = len(self.pl.queue) - 1
        self.pl._hold()
        with self.pl.lock:
            self.pl.dev_stop()  # the end is seen after the press
        self.assertFalse(self.adds(lea))

    def test_not_after_the_radio(self):
        lea = self.ran_out()
        radio = {"TrackURI": "http://radio.example/live", "RelTime": "0:00:10", "TrackDuration": "0:00:00", "TrackMetaData": ""}
        real = self.dev.call
        with mock.patch.object(self.dev, "call", lambda s, a, **k: {**real(s, a, **k), **(radio if a == "GetPositionInfo" else {})}):
            self.dev.transport = "PLAYING"
            self.pl.poll_once()
            self.assertTrue(self.pl.external)
        self.pl.external = False  # turned off at the device
        self.assertFalse(self.adds(lea))

    def test_a_player_that_takes_the_jam_over_forgets_its_own_end(self):
        lea = self.ran_out()
        self.pl.stop()
        there = player.Player(None, poll=False)
        there.device, there.ended, there._ran_out = self.dev, True, self.now
        with self.pl.lock, there.lock:
            there._take_over(self.pl._hand_over())
        self.assertEqual((there._ran_out, there._silenced > 0), (self.now - 60, True), "the jam's own end came along, and so did Stop")
        with mock.patch.object(player, "in_turns", lambda: [there]):
            self.assertEqual(self.ask("POST", "/jam/add", {"song": self.words()[4]}, lea)[0], 200)
        self.assertTrue(there.ended)

    def test_not_when_somebody_pressed_stop_or_pause_since(self):
        for press in ("stop", "pause"):
            lea = self.ran_out()
            getattr(self.pl, press)()
            self.assertFalse(self.adds(lea), press)
            jam.end()
            self.pl.play_tracks(self.songs[:4])

    def test_not_while_it_sleeps_or_plays_something_else(self):
        for name, value in (("external", True), ("standby", True), ("_slept", (1, 0.0))):
            lea = self.ran_out()
            with mock.patch.object(self.pl, name, value):
                self.assertFalse(self.adds(lea), name)
            jam.end()
            self.pl.play_tracks(self.songs[:4])

    def test_not_after_an_end_before_the_jam(self):
        self.pl.index = len(self.pl.queue) - 1
        with self.pl.lock:
            self.pl.dev_stop()
        jam.start(self.pl, "Sam")
        self.assertFalse(self.adds(self.lea()))


if __name__ == "__main__":
    unittest.main()
