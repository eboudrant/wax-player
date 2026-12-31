"""Taking turns in one queue (server/turns.py): the order, and the player on a pretend device with it."""

import json
import random
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import test_queue_cases as cases

from server import database, player, turns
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
        self.assertEqual(self.of("LLS", turns.GONE), "S1 L1 L2")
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
        return "".join("SLTM"[e.guest] if e.guest >= 0 else "-" for e in self.pl.queue)

    def next_sent(self) -> int:
        return self.pl.queue[self.pl.index + 1].entry

    def test_a_guests_song_comes_after_the_one_that_plays(self):
        self.start()
        self.assertTrue(self.pl.guest_adds(self.lea, L, 10))
        self.assertTrue(self.pl.guest_adds(self.lea, L, 10))
        self.assertTrue(self.pl.guest_adds(self.tom, T, 10))
        self.assertEqual(self.guests(), "SLTSLSS")
        self.assertIn(f"e={self.next_sent()}", self.dev.next_uri, "the device has the new next one")
        self.dev.track_ends()
        self.look()
        self.assertEqual((self.pl.index, self.guests()), (1, "SLTSLSS"))

    def test_near_the_end_the_next_one_stays(self):
        self.start()
        nxt = self.next_sent()
        self.goes(cases.LENGTH - 10)
        self.pl.guest_adds(self.lea, L, 10)
        self.assertEqual((self.next_sent(), self.guests()), (nxt, "SSLSS"))

    def test_so_many_and_no_more(self):
        self.start()
        self.assertEqual([bool(self.pl.guest_adds(self.lea, L, 2)) for _ in range(3)], [True, True, False])
        for who in (M, S, turns.GONE):
            with self.assertRaises(UpnpError):
                self.pl.guest_adds(self.lea, who, 2)

    def test_only_their_own_and_only_while_it_waits(self):
        self.start()
        e = self.pl.guest_adds(self.lea, L, 10)
        self.assertFalse(self.pl.guest_takes_back(e, T))
        self.assertFalse(self.pl.guest_takes_back(self.pl.queue[2].entry, S))
        self.pl.next()
        self.assertFalse(self.pl.guest_takes_back(e, L), "it plays")
        other = self.pl.guest_adds(self.lea, L, 10)
        self.assertTrue(self.pl.guest_takes_back(other, L))
        self.assertEqual(self.guests(), "SLSSS")

    def test_somebody_leaves(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
        self.pl.guest_adds(self.lea, L, 10)
        self.pl.next()
        self.pl.leaves(L)
        self.assertEqual((self.guests(), self.pl.index, self.pl.state()["playing"]), ("S-SSS", 1, True))
        self.pl.leaves(S)
        self.assertEqual(self.pl.turns, [S, T])

    def test_something_else_is_played_and_the_guests_songs_stay(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
        self.pl.play_tracks(self.all[6:9], 1)
        self.assertEqual((self.guests(), self.pl.index), ("SSLS", 1))
        self.pl.play_tracks(self.all[6:9], 0, shuffle=True)
        self.assertEqual((self.guests(), self.pl.shuffle, self.pl.queue[0].track), ("SLSS", False, self.all[6]))

    def test_a_refused_play_leaves_the_queue_as_it_was(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
        was = [e.entry for e in self.pl.queue]
        with mock.patch.object(self.pl, "_play_at", side_effect=UpnpError("no")), self.assertRaises(UpnpError):
            self.pl.play_tracks(self.all[6:9])
        self.assertEqual([e.entry for e in self.pl.queue], was)

    def test_a_tap_further_down_loses_no_guests_song(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
        self.pl.guest_adds(self.tom, T, 10)
        wanted = self.pl.queue[4]
        self.pl.jump(4, wanted.entry)
        self.assertIs(self.pl.queue[self.pl.index], wanted)
        self.assertEqual(self.guests()[self.pl.index :], "SLTS")

    def test_moving_counts_among_ones_own(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
        self.pl.guest_adds(self.tom, T, 10)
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
        self.pl.guest_adds(self.lea, L, 10)
        self.pl.end_turns()
        self.assertEqual(self.guests(), "S-SSS")
        self.assertIsNone(self.pl.turns)

    def test_a_guests_song_counts_for_nobody_and_ones_own_does(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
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
            self.pl.guest_adds(self.lea, L, 10)
            self.pl._save_queue()
            saved = json.loads(self.pl.queue_file.read_text())
            self.assertEqual((saved["guests"], saved["repeat"]), ([self.pl.queue[1].entry], "all"))
            again = player.Player(self.pl.queue_file, poll=False)
            self.assertEqual(([e.guest for e in again.queue], again.turns, again.repeat), ([0, turns.GONE, 0, 0, 0], None, "all"))
            for odd in ("x", 5, None, {"a": 1}):
                self.pl.queue_file.write_text(json.dumps({**saved, "guests": odd}))
                self.assertEqual({e.guest for e in player.Player(self.pl.queue_file, poll=False).queue}, {0})

    def test_the_turns_go_along_to_another_device(self):
        self.start()
        self.pl.guest_adds(self.lea, L, 10)
        there = player.Player(poll=False)
        there.device = cases.Renderer()
        with self.pl.lock:
            there._take_over(self.pl._hand_over())
        self.assertEqual((self.pl.turns, there.turns), (None, [S, L, T]))
        self.assertEqual([e.guest for e in there.queue], [0, 1, 0, 0, 0])

    def test_without_turns_nothing_is_put_in_order(self):
        self.pl.play_tracks(self.home)
        self.pl.joins(L)
        self.pl.leaves(L)
        self.pl.end_turns()
        with self.assertRaises(UpnpError):
            self.pl.guest_adds(self.lea, L, 10)
        self.assertEqual([e.track for e in self.pl.queue], self.home)


for _name in [n for n in dir(cases.QueueCasesTest) if n.startswith("test_")]:
    setattr(PlayerTurnsTest, _name, None)  # those run in their own file


if __name__ == "__main__":
    unittest.main()
