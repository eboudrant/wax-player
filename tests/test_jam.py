"""A jam with friends (server/jam.py): when there can be one, its code, its guests and its end, and what whoever is at home asks of it."""

import json
import random
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from unittest import mock

import test_queue_cases as cases

from server import access, admins, door, handler, hello, jam, player, profiles, renderers, signin, streammagic
from server.upnp.device import UpnpError

NAME = "music.example.com"
IN_TURNS, WATCH = player.in_turns, jam._watch  # the real ones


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
            mock.patch.object(signin, "opened", lambda d: self.opened),
            mock.patch.object(player, "in_turns", lambda: [self.pl] if self.pl.turns is not None else []),
        ):
            p.start()
            self.addCleanup(p.stop)
        self.outside, self.opened = True, "once"
        renderers.save_settings(jam=False)
        jam.turn_on(True)
        self.pl.play_tracks(self.songs[:4])
        self.pl.poll_once()

    def code(self) -> str:
        return jam.state()["address"].partition("#")[2]

    def comes(self, what):
        until = time.perf_counter() + 3
        while not what():
            self.assertLess(time.perf_counter(), until, "it does not come")
            time.sleep(0.005)

    def refuses(self, why: str, what, *args):
        with self.assertRaises(jam.Refused) as e:
            what(*args)
        self.assertEqual(e.exception.why, why)


class JamTest(Jams):
    def test_nothing_turns_it_on_before_it_is_built(self):
        with mock.patch.object(jam, "BUILT", False):
            self.assertFalse(jam.ready(), "nor does a setting that was saved")
            self.assertEqual(jam.public(), {"on": False, "off": "This is not ready yet.", "built": False})
            with self.assertRaises(ValueError):
                jam.turn_on(True)
            self.refuses("off", jam.start, self.pl)
            self.assertNotIn("jam", hello.answer()["can"])

    def test_it_is_built_and_off_on_a_new_server_and_on_an_updated_one(self):
        self.assertIn("\nBUILT = True", cases.Path(jam.__file__).read_text())
        for name, kept in (("new", None), ("updated", {"volume": 20, "podcasts": True, "queue_mode": "shared"}), ("odd", {"jam": "yes"}), ("odd", {"jam": 1})):
            with self.subTest(name), tempfile.TemporaryDirectory() as d:
                file = cases.Path(d) / "settings.json"
                if kept is not None:
                    file.write_text(json.dumps(kept))
                with mock.patch.object(renderers, "SETTINGS_FILE", file):
                    self.assertEqual((jam.ready(), jam.public()), (False, {"on": False, "off": "", "built": True}))
                    self.assertEqual(jam.for_page(), "")
                    self.refuses("off", jam.start, self.pl)

    def test_it_needs_the_way_in(self):
        self.assertIn("jam", hello.answer()["can"])
        self.outside = False
        self.assertFalse(jam.ready())
        self.assertEqual(jam.public(), {"on": False, "off": "Turn on Wax Everywhere first.", "built": True})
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
        for code in ("", "x", None, 5, self.code()[:-1], self.code() + "A", "é" * 43, "\ud800", "x" * 5000):
            self.refuses("code", jam.join, code, "Tom")
        other, m = jam.join(self.code(), "Tom")
        self.assertEqual((jam.guest(secret).name, jam.guest(other).name, m), ("Lea", "Tom", 2))
        for wrong in ("\ud800", "", None, 7, "x", secret + "x", "x" * 5000):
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
        colors = [g["color"] for g in jam.state()["guests"]]
        self.assertEqual((sorted(colors[:8]), set(colors[8:]) <= set(colors)), (sorted(profiles.COLORS), True))
        jam.send_away(10)
        jam.new_code()
        self.refuses("later", jam.join, self.code(), "Another")
        with mock.patch.object(jam._jam.comes, "at", jam._jam.comes.at - 3.1):  # a moment later
            jam.join(self.code(), "Another")
        self.assertEqual(len(jam.state()["guests"]), jam.MOST_GUESTS)
        self.refuses("full", jam.join, self.code(), "One more")
        self.assertEqual([g["name"] for g in jam.state()["guests"]][:2], ["Lea C", "G0"])

    def test_eight_guests_have_eight_colours_also_when_somebody_left(self):
        jam.start(self.pl, "Sam")
        numbers = [jam.join(self.code(), f"G{i}")[1] for i in range(3)]
        jam.send_away(numbers[1])
        jam.new_code()
        for i in range(6):
            jam.join(self.code(), f"H{i}")
        self.assertEqual(sorted(g["color"] for g in jam.state()["guests"]), sorted(profiles.COLORS))
        self.assertEqual(jam.state()["by"], profiles.MAIN)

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
        ):
            self.refuses("none", asked, *args)
        self.refuses("code", jam.join, "x", "y")  # a stranger hears no more than for a wrong one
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
        self.now += jam.QUIET
        self.assertFalse(jam.runs())
        jam.look()
        self.assertFalse(jam.runs(), "what was over does not come back with the next song")
        jam.start(self.pl, "Sam")
        self.pl.external = True
        self.now += jam.QUIET
        jam.look()
        self.assertFalse(jam.runs(), "another source is not its music")

    def test_the_way_in_was_shut_for_a_moment(self):
        jam.start(self.pl, "Sam")
        secret, _ = jam.join(self.code(), "Lea")
        self.opened = "twice"
        self.assertEqual((jam.guest(secret), jam.runs()), (None, False))

    def test_the_switch_ends_it_also_with_a_full_disk(self):
        jam.start(self.pl, "Sam")
        with mock.patch.object(renderers, "save_settings", side_effect=OSError(28, "full")), self.assertRaises(OSError):
            jam.turn_on(False)
        self.assertEqual((jam._jam, self.pl.turns), (None, None))

    def test_not_while_the_device_is_tested(self):
        for what in ("testing", "calibrating"):
            with mock.patch.object(self.pl, what, True):
                self.refuses("busy", jam.start, self.pl)
        self.assertIsNone(self.pl.turns)

    def test_a_start_that_fails_leaves_nothing(self):
        with mock.patch.object(self.pl, "_edited", side_effect=[ValueError("x"), None]), self.assertRaises(ValueError):
            jam.start(self.pl)
        self.assertEqual((jam._jam, self.pl.turns), (None, None))
        jam.start(self.pl)

    def test_it_is_watched_until_nothing_is_left(self):
        looks, fails, real = [], [ValueError("one bad look")], jam.look

        def look():
            looks.append(1)
            if fails:
                raise fails.pop()
            real()

        with mock.patch.object(jam, "LOOK", 0.005), mock.patch.object(jam, "look", look), mock.patch.object(jam, "_watch", WATCH), mock.patch("builtins.print"):
            before = threading.enumerate()  # one of an earlier test may have begun only now, and sleeps for LOOK's five seconds
            jam.start(self.pl)
            first = next(t for t in threading.enumerate() if t.name == "jam" and t not in before)
            self.comes(lambda: len(looks) >= 5)
            jam.end()
            self.pl.begin_turns("a queue that came late")
            self.comes(lambda: self.pl.turns is None)
            self.assertTrue(first.is_alive())
            jam.start(self.pl)
            first.join(2)
            self.assertFalse(first.is_alive(), "one watcher for one jam")
            jam.end()
            self.now += 0.001
            time.sleep(0.05)
            self.now += jam.LOST
            for t in [t for t in threading.enumerate() if t.name == "jam" and t not in before]:
                t.join(2)
                self.assertFalse(t.is_alive())

    def test_a_switch_that_was_shut_can_be_turned_off(self):
        self.outside = False
        self.assertEqual(jam.turn_on(False), {"on": False, "off": "Turn on Wax Everywhere first.", "built": True})
        self.outside = True
        self.assertFalse(jam.public()["on"])


class MovesTest(Jams):
    """The queue goes to another device, which takes a moment, and just then somebody does something."""

    def setUp(self):
        super().setUp()
        self.d2 = cases.Renderer()
        self.d2.udn, self.d2.name = "uuid:two", "Two"
        self.pl.udn = self.dev.udn
        for p in (
            mock.patch.object(player, "in_turns", IN_TURNS),
            mock.patch.object(player, "POLL_ZONES", False),
            mock.patch.dict(player._zones, {self.dev.udn: self.pl}, clear=True),
            mock.patch.dict(player._moved_to, clear=True),
            mock.patch.dict(streammagic._known, {"uuid:two": False}),
            mock.patch.dict(renderers._devices, {"uuid:two": self.d2}),
            mock.patch.dict(player._action_cache, {"uuid:two": {"SetAVTransportURI", "Play", "SetNextAVTransportURI"}}),
        ):
            p.start()
            self.addCleanup(p.stop)
        self.there = player.zone("uuid:two")
        self.there.device = self.d2
        self.there.poll_once()

    def while_it_moves(self, what, *args):
        """`what`, asked while the first device still stops."""
        real, stopping, go = self.dev.call, threading.Event(), threading.Event()

        def call(service, action, **said):
            if action == "Stop":
                stopping.set()
                go.wait(3)
            return real(service, action, **said)

        got = []

        def ask():
            try:
                got.append(what(*args))
            except jam.Refused as e:
                got.append(e.why)

        with mock.patch.object(self.dev, "call", call):
            moves = threading.Thread(target=player.transfer, args=(self.pl, self.there, False))
            moves.start()
            self.assertTrue(stopping.wait(3))
            asks = threading.Thread(target=ask)
            asks.start()
            asks.join(0.1)
            go.set()
            moves.join(3)
            asks.join(3)
        self.there.poll_once()
        return got[0]

    def test_it_goes_along(self):
        jam.start(self.pl, "Sam")
        _, n = jam.join(self.code(), "Lea")
        self.assertTrue(player.transfer(self.pl, self.there, False))
        self.assertEqual(jam.state()["player"], {"udn": "uuid:two", "name": "Two"})
        self.assertTrue(self.there.guest_adds(self.songs[5], n, profiles.MAIN, 10))
        self.assertEqual(jam.state()["guests"][0]["waiting"], 1)

    def test_the_end(self):
        jam.start(self.pl, "Sam")
        _, n = jam.join(self.code(), "Lea")
        self.pl.guest_adds(self.songs[5], n, profiles.MAIN, 10)
        self.while_it_moves(jam.end)
        jam.look()
        self.assertEqual((self.pl.turns, self.there.turns, {e.guest for e in self.there.queue}), (None, None, {0}))

    def test_somebody_comes(self):
        jam.start(self.pl, "Sam")
        secret, n = self.while_it_moves(jam.join, self.code(), "Lea")
        jam.look()
        self.assertTrue(jam.guest(secret))
        self.assertTrue(self.there.guest_adds(self.songs[5], n, profiles.MAIN, 10))

    def test_somebody_is_sent_away(self):
        jam.start(self.pl, "Sam")
        _, n = jam.join(self.code(), "Lea")
        self.pl.guest_adds(self.songs[5], n, profiles.MAIN, 10)
        self.while_it_moves(jam.send_away, n)
        jam.look()
        self.assertEqual(self.there.waiting_for(), {})
        with self.assertRaises(UpnpError):
            self.there.guest_adds(self.songs[5], n, profiles.MAIN, 10)

    def test_the_start(self):
        self.assertEqual(self.while_it_moves(jam.start, self.pl), "moving")
        self.assertEqual((jam._jam, self.pl.turns, self.there.turns), (None, None, None))

    def test_the_turns_of_an_older_jam_end(self):
        jam.start(self.pl, "Sam")
        self.there.begin_turns("an older one")
        self.assertEqual(jam.state()["player"]["udn"], self.dev.udn)
        jam.look()
        self.assertEqual((self.pl.turns, self.there.turns), ([0], None))

    def test_other_music_comes_to_its_device(self):
        jam.start(self.pl, "Sam")
        _, n = jam.join(self.code(), "Lea")
        self.pl.guest_adds(self.songs[5], n, profiles.MAIN, 10)
        self.dev.transport = "PAUSED_PLAYBACK"
        self.pl.poll_once()
        self.there.play_tracks(self.songs[4:7])
        self.there.set_repeat("all")
        self.there.poll_once()
        self.assertTrue(player.transfer(self.there, self.pl, False))
        self.assertEqual([e.guest for e in self.pl.queue], [0, n, 0, 0])
        self.assertEqual(jam.state()["guests"][0]["waiting"], 1)
        jam.end()
        self.assertEqual(self.pl.repeat, "all")

    def test_it_ends_in_a_browser(self):
        jam.start(self.pl, "Sam")
        player.transfer(self.pl, self.there, False)
        with mock.patch.object(jam.browser, "is_browser", lambda d: d is self.d2):
            jam.look()
        self.assertEqual((jam._jam, self.there.turns), (None, None))

    def test_it_ends_when_its_player_is_gone(self):
        jam.start(self.pl, "Sam")
        with mock.patch.dict(player._zones, clear=True):
            jam.look()
            self.now += jam.LOST - 1
            jam.look()
            self.assertTrue(jam.runs())
            self.now += 1
            jam.look()
            self.assertFalse(jam.runs())

    def test_an_empty_queue_goes_along_too(self):
        self.pl.queue, self.pl.index = [], -1
        jam.start(self.pl, "Sam")
        self.assertTrue(player.transfer(self.pl, self.there, True))
        self.assertEqual((self.pl.turns, self.there.turns), (None, [0]))

    def test_all_at_once(self):
        until, wrong, two = time.perf_counter() + 1.5, [], (self.pl, self.there)

        def one(seed):
            r = random.Random(seed)
            does = (
                lambda: jam.start(r.choice(two)),
                jam.end,
                lambda: jam.join(jam.state().get("address", "").partition("#")[2], "Lea"),
                lambda: jam.send_away(jam._numbers),
                jam.look,
                lambda: player.transfer(*r.sample(two, 2), True),
            )
            while time.perf_counter() < until:
                try:
                    r.choice(does)()
                except (jam.Refused, UpnpError):
                    pass
                except Exception as e:  # noqa: BLE001
                    wrong.append(repr(e))

        threads = [threading.Thread(target=one, args=(i,), daemon=True) for i in range(6)]
        for t in threads:
            t.start()
        for t in threads:
            t.join(10)
        self.assertEqual(([t for t in threads if t.is_alive()], wrong), ([], []))
        jam.end()
        self.assertEqual([pl.turns for pl in two], [None, None])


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
        for bad in (*jam.BLANK, "", "   ", "\u200b", "x" * 21, "x" * 10000, None, 5, ["Lea"], {"a": 1}):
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

    def test_the_page_is_told_at_home_only(self):
        self.assertEqual(self.ask("/api/status")[1]["jam"], "can")
        jam.start(self.pl)
        self.assertEqual(self.ask("/api/status")[1]["jam"], "runs")
        with mock.patch.object(access, "own_door", False):
            self.assertNotIn("jam", self.ask("/api/status", X_Forwarded_For="8.8.8.8")[1])
        with mock.patch.object(jam, "BUILT", False):
            self.assertEqual(self.ask("/api/status")[1]["jam"], "")

    def test_hello_says_it_at_home_only(self):
        self.assertIn("jam", self.ask("/api/hello")[1]["can"])
        with mock.patch.object(access, "own_door", False):
            self.assertNotIn("jam", self.ask("/api/hello", X_Forwarded_For="8.8.8.8")[1]["can"])
            self.assertEqual(self.ask("/api/settings/jam", X_Forwarded_For="8.8.8.8")[0], 403)

    def test_switched_off(self):
        self.assertEqual(self.ask("/api/settings/jam", {"on": False}), (200, {"on": False, "off": "", "built": True}))
        for path, body in (("/api/jam", None), ("/api/jam/start", {}), ("/api/jam/end", {})):
            self.assertEqual(self.ask(path, body)[0], 404)
        with mock.patch.object(jam, "BUILT", False):
            self.assertEqual(self.ask("/api/settings/jam", {"on": True})[0], 409)


class EdgesTest(Jams):
    def test_words_that_wait_in_the_queue_are_kept_when_there_are_too_many(self):
        with mock.patch.object(jam, "MOST_WORDS", 2):
            words = jam.Words()
            one, two = words.word("song", 1), words.word("song", 2)
            words.keep({one, two})
            three = words.word("song", 3)
            self.assertEqual([words.of("song", w) for w in (one, two, three)], [1, 2, 3])
            words.word("song", 4)
        self.assertEqual([words.of("song", w) for w in (one, two, three)], [1, 2, None])

    def test_marks_that_stand_on_no_letter_are_left_out(self):
        mark = "\u0336"
        self.assertEqual(jam.clean_name(f"{mark}Lea {mark}B"), "Lea B")
        self.assertEqual(jam.clean_name("Q" + mark * 3), "Q" + mark * 2)

    def test_the_host_can_do_nothing_to_a_jam_that_may_not_be_or_is_over(self):
        jam.start(self.pl, "Sam")
        self.outside = False
        for what in (jam.new_code, jam.close):
            self.refuses("off", what)
        self.outside, self.now = True, self.now + jam.LASTS
        self.refuses("none", jam.new_code)
        self.refuses("none", jam.rename, "Kim")
        self.assertEqual(jam._jam.host, "Sam")

    def test_a_profile_that_is_gone_or_has_no_good_name_is_home(self):
        self.assertEqual(jam._own_name("no such profile"), "Home")
        with mock.patch.object(jam.profiles, "public", lambda: [{"id": "p", "name": "\u202e"}, {"id": "q", "name": "A" * 30}]):
            self.assertEqual((jam._own_name("p"), jam._own_name("q")), ("Home", "A" * jam.LONGEST_NAME))

    def test_a_queue_that_goes_to_a_browser_ends_it(self):
        jam.start(self.pl, "Sam")
        with mock.patch.object(jam.browser, "is_browser", lambda d: True):
            jam.look()
        self.assertIsNone(jam._jam)
        self.assertIsNone(self.pl.turns)

    def test_other_music_on_the_device_does_not_keep_it_going(self):
        jam.start(self.pl, "Sam")
        self.now += jam.QUIET - 1
        with mock.patch.object(self.pl, "external", True), mock.patch.object(self.pl, "sounds", lambda: True):
            jam.look()
        self.assertEqual(jam._jam.heard, self.now - jam.QUIET + 1)
        self.now += 1
        with mock.patch.object(self.pl, "sounds", lambda: False):
            jam.look()
        self.assertIsNone(jam._jam)

    def test_a_pass_of_a_jam_that_ended_opens_nothing(self):
        jam.start(self.pl, "Sam")
        secret, _ = jam.join(self.code(), "Lea")
        g = jam.guest(secret)
        jam.end()
        self.assertIsNone(jam.guest(secret))
        self.refuses("out", jam.of, g)
        self.assertEqual(jam.why_out(secret), "out")

    def test_who_left_cannot_leave_again(self):
        jam.start(self.pl, "Sam")
        g = jam.guest(jam.join(self.code(), "Lea")[0])
        jam.goes(g)
        changes = jam._jam.changes
        jam.goes(g)
        self.assertEqual((jam._jam.changes, jam._jam.guests), (changes, {}))
        jam.end()
        jam.goes(g)
        self.assertIsNone(jam._jam)

    def test_a_skip_that_came_to_nothing_takes_back_only_its_own_time(self):
        jam.start(self.pl, "Sam")
        jam.let_skip(True)
        first = jam.one_skips(jam._jam, 10)
        self.now += 11
        second = jam.one_skips(jam._jam, 10)
        jam.none_skipped(jam._jam, first)
        self.assertEqual(jam._jam.skipped, second[1])
        jam.none_skipped(jam._jam, second)
        self.assertEqual(jam._jam.skipped, second[0])

    def test_a_word_to_join_that_is_no_word_brings_a_guest_each_time(self):
        jam.start(self.pl, "Sam")
        for once in ("a" * 101, "\u00e9" * 20, ""):
            for _ in range(2):
                jam.join(self.code(), "Lea", once=once)
        self.assertEqual(len(jam.state()["guests"]), 6)


class DoorTest(unittest.TestCase):
    def test_nothing_of_it_is_there_outside(self):
        """Neither for strangers nor for who signed in."""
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
