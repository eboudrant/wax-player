"""A jam with friends (server/jam.py): when there can be one, its code, its guests and its end, and what whoever is at home asks of it."""

import json
import threading
import unittest
import urllib.error
import urllib.request
from unittest import mock

import test_queue_cases as cases

from server import access, admins, door, handler, hello, jam, player, profiles, renderers, signin

NAME = "music.example.com"


class Jams(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cases.QueueCasesTest.setUpClass.__func__(cls)

    def setUp(self):
        self.past = self.dealt = 0
        self.now = 1000.0
        cases.QueueCasesTest.begin(self, True)
        self.songs = list(self.ids.values())
        for p in (
            mock.patch.object(jam, "BUILT", True),
            mock.patch.object(jam, "_jam", None),
            mock.patch.object(jam, "_numbers", 0),
            mock.patch.object(jam, "_watch", lambda j: None),
            mock.patch.object(jam.time, "monotonic", lambda: self.now),
            mock.patch.object(signin, "is_on", lambda *a: self.outside),
            mock.patch.object(signin, "host", lambda: NAME),
            mock.patch.object(player, "in_turns", lambda: [self.pl] if self.pl.turns is not None else []),
        ):
            p.start()
            self.addCleanup(p.stop)
        self.outside = True
        renderers.save_settings(jam=False)
        jam.turn_on(True)
        self.pl.play_tracks(self.songs[:4])
        self.pl.poll_once()

    def code(self) -> str:
        return jam.state()["address"].partition("#")[2]

    def refuses(self, why: str, what, *args):
        with self.assertRaises(jam.Refused) as e:
            what(*args)
        self.assertEqual(e.exception.why, why)


class JamTest(Jams):
    def test_nothing_turns_it_on_before_it_is_built(self):
        with mock.patch.object(jam, "BUILT", False):
            self.assertFalse(jam.ready(), "nor does a setting that was saved")
            self.assertEqual(jam.public(), {"on": False, "off": "This is not ready yet."})
            with self.assertRaises(ValueError):
                jam.turn_on(True)
            self.refuses("off", jam.start, self.pl)
            self.assertNotIn("jam", hello.answer()["can"])

    def test_what_is_in_the_code_today(self):
        source = (cases.Path(jam.__file__)).read_text()
        self.assertIn("\nBUILT = False", source, "it is opened on purpose, with the last part")

    def test_it_needs_the_way_in(self):
        self.assertIn("jam", hello.answer()["can"])
        self.outside = False
        self.assertFalse(jam.ready())
        self.assertEqual(jam.public(), {"on": False, "off": "Needs Wax Everywhere"})
        self.refuses("off", jam.start, self.pl)

    def test_it_starts(self):
        s = jam.start(self.pl, "Sam")
        self.assertEqual((s["running"], s["name"], s["letter"], s["guests"], s["may_skip"]), (True, "Sam", "S", [], False))
        self.assertRegex(s["address"], rf"\Ahttps://{NAME}/jam#[\w-]{{43}}\Z")
        self.assertEqual((s["code_seconds"], s["seconds"], s["player"]["udn"]), (900, 21600, self.dev.udn))
        self.assertEqual(self.pl.turns, [0])
        self.refuses("runs", jam.start, self.pl, "Kim")

    def test_the_name_of_the_profile_when_none_is_said(self):
        self.assertEqual(jam.start(self.pl)["name"], jam._own_name(profiles.MAIN))
        with mock.patch.object(profiles, "public", return_value=[{"id": profiles.MAIN, "name": "\u202e"}]):
            self.assertEqual(jam._own_name(profiles.MAIN), "Home")

    def test_not_for_a_browser_nor_in_private(self):
        with mock.patch.object(jam.browser, "is_browser", return_value=True):
            self.refuses("browser", jam.start, self.pl)
        self.pl.outside = True
        self.refuses("browser", jam.start, self.pl)
        self.pl.outside = False
        self.pl.device, dev = None, self.pl.device
        self.refuses("browser", jam.start, self.pl)
        self.pl.device = dev
        with mock.patch.object(player.Player, "incognito", True):
            self.refuses("private", jam.start, self.pl)

    def test_guests_come_with_the_code(self):
        jam.start(self.pl, "Sam")
        secret, n = jam.join(self.code(), " Lea ")
        self.assertEqual((n, jam.guest(secret).name, self.pl.turns), (1, "Lea", [0, 1]))
        for code in ("", "x", None, 5, self.code()[:-1], self.code() + "A", "é" * 43, "x" * 5000):
            self.refuses("code", jam.join, code, "Tom")
        for wrong in ("", None, 7, "x", secret + "x", "x" * 5000):
            self.assertIsNone(jam.guest(wrong))
        self.assertNotIn(secret, repr(jam._jam), "only its hash is kept")

    def test_the_code_is_over(self):
        jam.start(self.pl, "Sam")
        old = self.code()
        secret, _ = jam.join(old, "Lea")
        self.now += jam.GOOD
        self.assertEqual((jam.state()["address"], jam.state()["code_seconds"]), ("", 0))
        self.refuses("code", jam.join, old, "Tom")
        self.refuses("code", jam.join, "", "Tom")
        self.assertTrue(jam.guest(secret), "who is in stays in")
        jam.new_code()
        self.assertNotEqual(self.code(), old)
        self.refuses("code", jam.join, old, "Tom")
        now = self.code()
        jam.close()
        self.refuses("code", jam.join, now, "Tom")
        self.refuses("code", jam.join, "", "Tom")

    def test_so_many_guests_and_the_same_one_again_is_no_new_one(self):
        jam.start(self.pl, "Sam")
        secret, n = jam.join(self.code(), "Lea")
        for name in ("Lea B", "Lea C"):
            self.assertEqual(jam.join("", name, secret), (secret, n))
        for i in range(jam.MOST_GUESTS - 1):
            jam.join(self.code(), f"G{i}")
        self.refuses("full", jam.join, self.code(), "One more")
        self.assertEqual([g["name"] for g in jam.state()["guests"]][:2], ["Lea C", "G0"])

    def test_somebody_is_sent_away(self):
        jam.start(self.pl, "Sam")
        code = self.code()
        secret, n = jam.join(code, "Lea")
        self.pl.guest_adds(self.songs[5], n, profiles.MAIN, 10)
        self.assertEqual(jam.state()["guests"][0]["waiting"], 1)
        jam.send_away(n)
        self.assertEqual((jam.guest(secret), jam.state()["guests"], jam.state()["address"]), (None, [], ""))
        self.assertEqual({e.guest for e in self.pl.queue}, {0})
        self.refuses("code", jam.join, code, "Lea again")
        self.refuses("code", jam.join, code, "Lea again", secret)
        self.refuses("guest", jam.send_away, n)
        jam.new_code()
        self.assertEqual(jam.join(self.code(), "Tom")[1], n + 1, "a number is never given again")

    def test_the_end_leaves_nothing(self):
        jam.start(self.pl, "Sam")
        secret, n = jam.join(self.code(), "Lea")
        self.pl.guest_adds(self.songs[5], n, profiles.MAIN, 10)
        jam.end()
        self.assertEqual((jam._jam, jam.guest(secret), self.pl.turns, len(self.pl.queue)), (None, None, None, 5))
        self.assertFalse(jam.state()["running"])
        for asked, args in (
            (jam.new_code, ()),
            (jam.close, ()),
            (jam.rename, ("Kim",)),
            (jam.let_skip, (True,)),
            (jam.send_away, (n,)),
            (jam.join, ("x", "y")),
        ):
            self.refuses("none", asked, *args)
        jam.end()
        jam.start(self.pl, "Kim")
        self.assertIsNone(jam.guest(secret))
        self.assertEqual(jam.join(self.code(), "Tom")[1], n + 1, "nor in the next jam is a number given again")

    def test_it_ends_by_itself(self):
        def after(change):
            jam.start(self.pl, "Sam")
            secret, _ = jam.join(self.code(), "Lea")
            change()
            self.assertIsNone(jam.guest(secret), "at once, whoever looks or not")
            jam.look()
            self.assertEqual((jam._jam, self.pl.turns), (None, None))

        def quiet():
            self.dev.transport = "PAUSED_PLAYBACK"
            self.pl.poll_once()
            self.now += jam.QUIET - 1
            jam.look()
            self.assertTrue(jam.runs())
            self.now += 1

        def long():
            for _ in range(int(jam.LASTS / 60)):
                self.now += 60
                jam._jam.heard = self.now

        def shut():
            self.outside = False

        after(quiet)
        self.dev.transport = "PLAYING"
        self.pl.poll_once()
        after(long)
        after(shut)
        self.outside = True
        after(lambda: jam.turn_on(False))
        jam.turn_on(True)
        jam.start(self.pl, "Sam")
        jam.turn_on(False)
        self.assertIsNone(self.pl.turns, "the switch waits for nobody to look")

    def test_music_keeps_it_alive(self):
        jam.start(self.pl, "Sam")
        for _ in range(5):
            self.now += jam.QUIET - 1
            jam.look()
        self.assertTrue(jam.runs())
        self.pl.external = True
        self.now += jam.QUIET
        jam.look()
        self.assertFalse(jam.runs(), "another source is not its music")

    def test_a_switch_that_was_shut_can_be_turned_off(self):
        self.outside = False
        self.assertEqual(jam.turn_on(False), {"on": False, "off": "Needs Wax Everywhere"})
        self.outside = True
        self.assertFalse(jam.public()["on"])


class NameTest(unittest.TestCase):
    def test_names(self):
        for said, shown in (
            ("Lea", "Lea"),
            ("  Lea \n  Marie ", "Lea Marie"),
            ("<b>Lea</b>", "<b>Lea</b>"),  # plain text for whoever shows it
            ("Zoe\u0308", "Zo\xeb"),
            ("\u202eaeL\u2066", "aeL"),
            ("a\u0000b\u200bc", "abc"),
            ("a" + "\u0337" * 50, "a\u0337\u0337"),
            ("\u0301Lea", "Lea"),
            ("\U0001f3b8", "\U0001f3b8"),
            ("\u05d3\u05e0\u05d4", "\u05d3\u05e0\u05d4"),
            ("x" * 20, "x" * 20),
        ):
            self.assertEqual(jam.clean_name(said), shown)
        for bad in ("", "   ", "\u200b", "x" * 21, "x" * 10000, None, 5, ["Lea"], {"a": 1}):
            with self.assertRaises(jam.Refused):
                jam.clean_name(bad)

    def test_letters(self):
        self.assertEqual([jam.letter(n) for n in ("lea", "<b>", "\u00e9mile", "\U0001f3b8", "...", "\u00dfa")], ["L", "B", "\xc9", "\U0001f3b8", ".", "S"])


class AskedTest(Jams):
    """By whoever is at home, over http."""

    def setUp(self):
        super().setUp()
        p = mock.patch.object(player, "zone_for", lambda *a, **k: self.pl)
        p.start()
        self.addCleanup(p.stop)
        self.server = handler.Server(("127.0.0.1", 0), handler.Handler)
        threading.Thread(target=self.server.serve_forever, args=(0.01,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def ask(self, path: str, body=None, **headers) -> tuple:
        r = urllib.request.Request(
            f"http://127.0.0.1:{self.server.server_address[1]}{path}",
            json.dumps(body).encode() if body is not None else None,
            {"Content-Type": "application/json", **{k.replace("_", "-"): v for k, v in headers.items()}},
        )
        try:
            with urllib.request.urlopen(r, timeout=5) as a:
                self.headers = a.headers
                return a.status, json.loads(a.read())
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.loads(e.read())

    def test_an_evening(self):
        self.assertFalse(self.ask("/api/jam")[1]["running"])
        self.assertEqual(self.ask("/api/jam/start", {"name": "Sam"})[1]["name"], "Sam")
        self.assertIsNone(self.headers["Access-Control-Allow-Origin"], "the code is in it: for no other website")
        self.assertEqual(self.ask("/api/jam/start", {}), (409, {"error": "A jam is on already.", "why": "runs"}))
        self.assertEqual(self.ask("/api/jam/name", {"name": "Kim"})[1]["letter"], "K")
        _, n = jam.join(self.code(), "Lea")
        self.assertTrue(self.ask("/api/jam/skip", {"on": True})[1]["may_skip"])
        self.pl.guest_adds(self.songs[5], n, profiles.MAIN, 10)
        items = self.ask("/api/player/queue")[1]["items"]
        self.assertEqual([i.get("guest") for i in items], [None, n, None, None, None])
        self.assertEqual(self.ask("/api/jam/away", {"guest": n})[1]["guests"], [])
        self.assertTrue(self.ask("/api/jam/code", {})[1]["address"])
        self.assertFalse(self.ask("/api/jam/close", {})[1]["address"])
        self.assertEqual(self.ask("/api/jam/end", {})[1]["running"], False)

    def test_what_is_no_question(self):
        jam.start(self.pl, "Sam")
        for path, body in (("away", {"guest": "1"}), ("away", {"guest": True}), ("away", {}), ("skip", {"on": 1}), ("nothing", {}), ("end/x", {})):
            self.assertEqual(self.ask(f"/api/jam/{path}", body)[0], 400, path)
        self.assertEqual(self.ask("/api/jam/name", {"name": {"a": 1}})[0], 400)
        self.assertEqual(self.ask("/api/settings/jam", {"on": "yes"})[0], 400)

    def test_from_elsewhere_it_is_not_there(self):
        for away in ({"X_Forwarded_For": "8.8.8.8"}, {"Host": "evil.example"}):
            with mock.patch.object(access, "own_door", False):
                for path, body in (("/api/jam", None), ("/api/jam/start", {}), ("/api/jam/end", {})):
                    status, said = self.ask(path, body, **away)
                    self.assertGreaterEqual(status, 400, (away, path))
                    self.assertNotIn("address", said)

    def test_switched_off(self):
        self.assertEqual(self.ask("/api/settings/jam", {"on": False}), (200, {"on": False, "off": ""}))
        for path, body in (("/api/jam", None), ("/api/jam/start", {}), ("/api/jam/end", {})):
            self.assertEqual(self.ask(path, body)[0], 404)
        with mock.patch.object(jam, "BUILT", False):
            self.assertEqual(self.ask("/api/settings/jam", {"on": True})[0], 409)


class DoorTest(unittest.TestCase):
    def test_nothing_of_it_is_there_outside(self):
        """Neither for strangers nor for who signed in. The guests' own way in is still to come."""
        for method, path in (
            ("GET", "/api/jam"),
            ("GET", "/api/settings/jam"),
            ("POST", "/api/jam/start"),
            ("POST", "/api/jam/end"),
            ("POST", "/api/settings/jam"),
        ):
            for asked in (door.OPEN, door.INSIDE):
                self.assertFalse(door._named(asked, method, path), path)
        for path in ("/jam", "/jam/", "/jam/now", "/jam/join"):
            for asked in (door.OPEN, door.INSIDE):
                self.assertFalse(door._named(asked, "GET", path) or door._named(asked, "POST", path), path)

    def test_the_switch_is_an_admins_and_the_rest_is_everybodys(self):
        self.assertFalse(admins.anyone("/api/settings/jam"))
        for what in ("start", "name", "code", "close", "away", "skip", "end"):
            self.assertTrue(admins.anyone(f"/api/jam/{what}"))


if __name__ == "__main__":
    unittest.main()
