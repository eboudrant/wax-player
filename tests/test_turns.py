"""Taking turns in one queue (server/turns.py): the order, and the player on a pretend device with it."""

import json
import random
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import test_queue_cases as cases

from server import database, player, podcasts, profiles, turns
from server.upnp.device import UpnpError

S, L, T, M = 0, 1, 2, 3


class OrderTest(unittest.TestCase):
    def of(self, songs: str, after: int, people=(S, L, T, M)) -> str:
        """`songs`: letters of who added them, as they stand now; the answer says which of each one's."""
        n, named = {}, []
        for who in songs:
            n[who] = n.get(who, 0) + 1
            named.append(f"{who}{n[who]}")
        return " ".join(turns.order(named, lambda s: "SLTM".index(s[0]), list(people), after))

    def test_one_song_for_each_round_and_round(self):
        self.assertEqual(self.of("SSLLTT", S), "L1 T1 S1 L2 T2 S2")

    def test_who_has_nothing_is_passed_over_and_an_album_goes_on_alone(self):
        self.assertEqual(self.of("SSSSL", S), "L1 S1 S2 S3 S4")
        self.assertEqual(self.of("SSSSL", L), "S1 L1 S2 S3 S4")

    def test_somebody_new_gets_a_turn_in_this_round(self):
        self.assertEqual(self.of("SSLLM", S), "L1 M1 S1 L2 S2")

    def test_nobody_known_before_them(self):
        self.assertEqual(self.of("LLS", None), "S1 L1 L2")
        self.assertEqual(self.of("", S), "")

    def test_it_is_the_same_when_asked_again_and_after_each_song(self):
        dice = random.Random(7)
        for _ in range(300):
            songs = [(dice.randrange(4), n) for n in range(dice.randrange(14))]
            before = dice.randrange(4)
            told = turns.order(songs, lambda s: s[0], [S, L, T, M], before)
            self.assertEqual(sorted(told), sorted(songs))
            self.assertEqual([s for s in told if s[0] == L], [s for s in songs if s[0] == L], "each one's own order stays")
            while told:
                self.assertEqual(turns.order(told, lambda s: s[0], [S, L, T, M], before), told)
                before = told.pop(0)[0]


class PlayerTurnsTest(cases.QueueCasesTest):
    """On the devices and with the tracks of the queue's own cases."""

    def setUp(self):
        self.past = self.dealt = 0
        self.begin(True)
        self.all = list(self.ids.values())
        self.home, self.lea, self.tom = self.all[:4], self.all[4], self.all[5]

    def start(self, tracks=None):
        self.pl.play_tracks(tracks or self.home)
        self.look()
        self.pl.begin_turns()
        for guest in (L, T):
            self.pl.joins(guest)

    def guests(self) -> str:
        return "".join("-" if e.uncounted and not e.guest else "SLTM"[e.guest] for e in self.pl.queue)

    def adds(self, *who: int) -> list:
        return [self.pl.guest_adds(self.lea if g == L else self.tom, g, profiles.MAIN, 10) for g in who]

    def refuses(self, action: str):
        call = self.dev.call

        def no(service, asked, **args):
            if asked == action:
                raise UpnpError("no")
            return call(service, asked, **args)

        return mock.patch.object(self.dev, "call", no)

    def next_sent(self) -> int:
        return self.pl.queue[self.pl.index + 1].entry

    def test_a_guests_song_comes_after_the_one_that_plays(self):
        self.start()
        self.assertTrue(self.pl.guest_adds(self.lea, L, profiles.MAIN, 10))
        self.assertTrue(self.pl.guest_adds(self.lea, L, profiles.MAIN, 10))
        self.assertTrue(self.pl.guest_adds(self.tom, T, profiles.MAIN, 10))
        self.assertEqual(self.guests(), "SLTSLSS")
        self.assertIn(f"e={self.next_sent()}", self.dev.next_uri, "the device has the new next one")
        self.dev.track_ends()
        self.look()
        self.assertEqual((self.pl.index, self.guests()), (1, "SLTSLSS"))

    def test_near_the_end_the_next_one_stays(self):
        self.start()
        nxt = self.next_sent()
        self.goes(cases.LENGTH - 10)
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.assertEqual((self.next_sent(), self.guests()), (nxt, "SSLSS"))

    def test_so_many_and_no_more(self):
        self.start()
        self.assertEqual([bool(self.pl.guest_adds(self.lea, L, profiles.MAIN, 2)) for _ in range(3)], [True, True, False])
        for who in (M, S, -1):
            with self.assertRaises(UpnpError):
                self.pl.guest_adds(self.lea, who, profiles.MAIN, 2)

    def test_only_their_own_and_only_while_it_waits(self):
        self.start()
        e = self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.assertFalse(self.pl.guest_takes_back(e, T))
        self.assertFalse(self.pl.guest_takes_back(self.pl.queue[2].entry, S))
        self.pl.next()
        self.assertFalse(self.pl.guest_takes_back(e, L), "it plays")
        other = self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.assertTrue(self.pl.guest_takes_back(other, L))
        self.assertEqual(self.guests(), "SLSSS")

    def test_somebody_leaves(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.next()
        self.pl.leaves(L)
        self.assertEqual((self.guests(), self.pl.index, self.pl.state()["playing"]), ("SLSSS", 1, True))
        self.adds(T)
        self.assertEqual(self.guests(), "SLTSSS", "the round goes on after the place of who left")
        self.pl.leaves(S)
        self.pl.joins(L)
        for who in (L, S):
            with self.assertRaises(UpnpError):
                self.adds(who)

    def test_something_else_is_played_and_the_guests_songs_stay(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.play_tracks(self.all[6:9], 1)
        self.assertEqual((self.guests(), self.pl.index), ("SSLS", 1))
        self.pl.play_tracks(self.all[6:9], 0, shuffle=True)
        self.assertEqual((self.guests(), self.pl.shuffle, self.pl.queue[0].track), ("SLSS", False, self.all[6]))

    def test_a_refused_play_leaves_the_queue_as_it_was(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        was = [e.entry for e in self.pl.queue]
        with mock.patch.object(self.pl, "_play_at", side_effect=UpnpError("no")), self.assertRaises(UpnpError):
            self.pl.play_tracks(self.all[6:9])
        self.assertEqual([e.entry for e in self.pl.queue], was)

    def test_a_tap_further_down_loses_no_guests_song(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.guest_adds(self.tom, T, profiles.MAIN, 10)
        wanted = self.pl.queue[4]
        self.pl.jump(4, wanted.entry)
        self.assertIs(self.pl.queue[self.pl.index], wanted)
        self.assertEqual(self.guests()[self.pl.index :], "SLTS")

    def test_moving_counts_among_ones_own(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.guest_adds(self.tom, T, profiles.MAIN, 10)
        a, b, c = [e.entry for e in self.pl.queue if not e.guest][1:]
        self.assertEqual(self.guests(), "SLTSSS")
        self.pl.move(5, 4, c)
        self.pl.move(4, 3, c)
        self.assertEqual([e.entry for e in self.pl.queue if not e.guest][1:], [c, a, b])
        self.pl.move(3, 5, c)
        self.assertEqual([e.entry for e in self.pl.queue if not e.guest][1:], [a, b, c])
        self.pl.move(3, 2, a)  # past a guest's: already the first of the house
        self.assertEqual((self.guests(), self.pl.queue[3].entry), ("SLTSSS", a))
        with self.assertRaises(UpnpError):
            self.pl.move(1, 2, self.pl.queue[1].entry)

    def test_repeat_and_shuffle_rest_and_come_back(self):
        self.pl.play_tracks(self.home)
        self.pl.set_repeat("all")
        self.pl.set_shuffle(True)
        order = [e.entry for e in self.pl.queue]
        self.pl.begin_turns()
        self.assertEqual((self.pl.repeat, self.pl.shuffle, [e.entry for e in self.pl.queue]), ("off", False, order))
        for change in (lambda: self.pl.set_repeat("one"), lambda: self.pl.set_shuffle(True)):
            with self.assertRaises(UpnpError):
                change()
        self.pl.end_turns()
        self.assertEqual((self.pl.repeat, self.pl.shuffle, [e.entry for e in self.pl.queue]), ("all", True, order))
        self.pl.set_shuffle(False)
        self.assertEqual([e.entry for e in self.pl.queue], order)

    def test_the_end_keeps_the_songs_and_forgets_whose(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.end_turns()
        self.assertEqual(self.guests(), "S-SSS")
        self.assertIsNone(self.pl.turns)

    def test_a_guests_song_counts_for_nobody_and_ones_own_does(self):
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.pl.next()
        n = len(self.heard_rows())
        with mock.patch.object(player.userdata, "record_play") as plays:
            self.listen_through()
            self.assertEqual((len(self.heard_rows()), plays.call_count), (n, 0))
            self.pl.next()
            self.listen_through()
            self.assertEqual((len(self.heard_rows()), plays.call_count), (n + 1, 1))

    def heard_rows(self) -> list:
        return database.query("SELECT id FROM u.listens /* every profile */")

    def listen_through(self):
        self.look()
        for at in range(2, 160, 2):
            self.pl._last_poll -= 2
            self.dev.rel = at
            self.pl._poll()

    def test_after_a_start_nobody_takes_turns_and_it_still_does_not_count(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.pl.queue_file = Path(tmp) / "queue.json"
            self.pl.set_repeat("all")
            self.start()
            self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
            self.pl._save_queue()
            saved = json.loads(self.pl.queue_file.read_text())
            self.assertEqual((saved["guests"], saved["repeat"]), ([self.pl.queue[1].entry], "all"))
            again = player.Player(self.pl.queue_file, poll=False)
            self.assertEqual(([e.uncounted for e in again.queue], again.turns, again.repeat), ([False, True, False, False, False], None, "all"))
            self.assertEqual({e.guest for e in again.queue}, {0})
            for odd in ("x", 5, None, {"a": 1}):
                self.pl.queue_file.write_text(json.dumps({**saved, "guests": odd}))
                self.assertEqual({e.uncounted for e in player.Player(self.pl.queue_file, poll=False).queue}, {False})

    def test_the_turns_go_along_to_another_device(self):
        self.pl.play_tracks(self.home)
        self.pl.set_repeat("all")
        self.start()
        self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        there = player.Player(poll=False)
        there.device = cases.Renderer()
        with self.pl.lock:
            there._take_over(self.pl._hand_over())
        self.assertEqual((self.pl.turns, there.turns), (None, [S, L, T]))
        self.assertEqual((self.pl.repeat, there.repeat), ("all", "off"))
        there.end_turns()
        self.assertEqual(there.repeat, "all")
        self.assertEqual([e.uncounted for e in there.queue], [False, True, False, False, False])

    def test_a_refused_tap_leaves_the_order_as_it_was(self):
        self.start()
        self.adds(L, T)
        was = [e.entry for e in self.pl.queue]
        with self.refuses("SetAVTransportURI"), self.assertRaises(UpnpError):
            self.pl.jump(5, was[5])
        self.assertEqual(([e.entry for e in self.pl.queue], self.pl.index), (was, 0))

    def test_the_device_goes_on_to_the_one_it_had_before(self):
        self.start()
        old = self.dev.next_uri
        e = self.adds(L)[0]
        self.dev.uri, self.dev.next_uri = old, ""
        self.look()
        self.assertEqual((self.pl.index, self.guests()), (1, "SSLSS"))
        self.assertEqual(self.next_sent(), e, "not lost: it comes next")

    def test_one_that_left_the_library_does_not_wait_for_ever(self):
        self.start()
        e = self.adds(L)[0]
        track = player._track
        with mock.patch.object(player, "_track", lambda n, *more: None if n == self.lea else track(n, *more)):
            self.pl.jump(3, self.pl.queue[3].entry)
        self.assertLess([x.entry for x in self.pl.queue].index(e), self.pl.index)

    def test_a_song_chosen_while_a_pause_holds_it(self):
        self.start()
        self.adds(L, L, T)
        with self.pl.lock:
            self.pl._stand_ready(2)
        self.assertEqual((self.guests(), self.pl.index), ("SLTSLSS", 2))
        self.pl.queue[3:] = self.pl.queue[:2:-1]
        with self.pl.lock:
            self.pl._stand_ready(2)
        self.assertEqual(self.guests(), "SLTSLSS")

    def test_the_round_goes_on_after_the_one_that_stays(self):
        self.start()
        self.adds(L)
        self.goes(cases.LENGTH - 10)
        self.adds(T, L)
        self.assertEqual(self.guests(), "SLTSLSS")

    def test_play_begins_a_guests_song_anew(self):
        """Where somebody of the house once stopped in it says nothing here."""
        self.start()
        self.adds(L)
        self.pl.next()
        self.look()
        self.pl.stop()
        with mock.patch.object(player, "_resume_point", return_value=150.0), mock.patch.object(self.pl, "_seek_once_playing") as seek:
            self.pl.resume()
            seek.assert_not_called()
            self.pl.next()
            self.look()
            self.pl.stop()
            self.pl.resume()
            seek.assert_called_once()

    def test_only_songs_of_the_library(self):
        self.start()
        for n in (10**7, 0, -1, podcasts.NUMBERS + 1):
            with self.assertRaises(UpnpError):
                self.pl.guest_adds(n, L, profiles.MAIN, 10)

    def test_podcasts_are_turned_off_while_an_episode_plays(self):
        self.pl.play_tracks(self.home)
        self.pl.set_repeat("all")
        self.start()
        self.pl.queue, self.pl.index = [player.Entry(9_999_999, podcasts.NUMBERS + 1)], 0
        self.pl.no_episodes()
        self.assertEqual((self.pl.turns, self.pl.repeat), ([S, L, T], "off"))
        self.adds(L)
        self.pl.end_turns()
        self.assertEqual(self.pl.repeat, "all")

    def test_the_next_round_finds_the_songs_of_the_last_one_as_the_houses(self):
        self.start()
        self.adds(L, L)
        self.pl.end_turns()
        self.pl.begin_turns()
        self.pl.joins(L)
        self.adds(L)
        self.assertEqual(self.guests(), "SL-S-SS")
        e = self.pl.queue[2].entry
        self.pl.move(2, 3, e)
        self.assertEqual([x.entry for x in self.pl.queue].index(e), 3)

    def test_a_guests_song_does_not_make_the_queue_of_one_that_of_several(self):
        self.start()
        self.adds(L)
        for e in self.pl.queue:
            e.by = "kim" if not e.guest else profiles.MAIN
        with mock.patch.object(profiles, "chosen", lambda p: p):
            self.assertEqual(len(self.pl._picked(2, self.pl.queue[2:], "sam")), 3)

    def test_the_order_of_shuffle_is_not_kept_meanwhile(self):
        self.pl.play_tracks(self.home)
        self.pl.set_shuffle(True)
        self.pl.begin_turns()
        self.assertIsNone(self.pl._original)

    def test_the_place_to_begin_is_one_of_the_new_songs(self):
        self.start()
        self.adds(L)
        self.pl.play_tracks(self.all[6:8], 9)
        self.assertEqual((self.pl.index, self.guests()), (1, "SSL"))

    def test_without_turns_nothing_is_put_in_order(self):
        self.pl.play_tracks(self.home)
        self.pl.joins(L)
        self.pl.leaves(L)
        self.pl.end_turns()
        with self.assertRaises(UpnpError):
            self.pl.guest_adds(self.lea, L, profiles.MAIN, 10)
        self.assertEqual([e.track for e in self.pl.queue], self.home)


for _name in [n for n in dir(cases.QueueCasesTest) if n.startswith("test_")]:
    setattr(PlayerTurnsTest, _name, None)  # those run in their own file


if __name__ == "__main__":
    unittest.main()
