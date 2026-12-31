"""Music and episodes of podcasts in one queue: what plays, from where, and for whom (server/player.py)."""

import threading
import time
from unittest import mock

import test_podcast_play
from test_podcast_play import LENGTH

from server import database, player, podcastrelay, podcasts, profiles

AT = 1800
BEGINS = AT - podcasts.EARLIER


class MixedTest(test_podcast_play.EpisodeTest):
    """The tests of an episode alone are in their own file."""

    vars().update({name: None for name in dir(test_podcast_play.EpisodeTest) if name.startswith("test_")})

    def queue(self, *tracks, start=0, **modes):
        """`E`: the episode."""
        for k, v in modes.items():
            setattr(self.pl, k, v)
        self.pl.play_tracks([self.number if t == "E" else t for t in tracks], start)

    def slow(self):
        """The publisher answers when it is told to."""
        self.forget()
        s = mock.Mock(asked=False, go=threading.Event())
        self.addCleanup(s.go.set)

        def answer(h):
            s.asked = True
            s.go.wait(5)
            self.publisher(h)

        self.server.answers["/walk1.mp3"] = answer
        return s

    def now(self):
        t = self.pl.queue[self.pl.index].track
        return "E" if t == self.number else t

    def ends(self, length=None):
        """What plays ends by itself, and the device stops."""
        length = length or (LENGTH if self.now() == "E" else 200)
        self.poll("PLAYING", length - 2, length)
        self.poll("STOPPED", 0, length)
        self.until(lambda: self.pl._asking is None)
        return "stops" if self.pl.ended else self.now()

    def test_one_after_the_other(self):
        self.put(AT)
        self.queue(1, "E", 2)
        self.assertEqual(self.ends(), "E")
        self.assertIn(f"/media/{self.number}.mp3", self.dev.uri)
        self.assertEqual(self.pl._goes_on[1], BEGINS)
        self.assertEqual(self.ends(), 2)
        self.assertNotEqual((self.pl._goes_on or [0])[0], self.pl._started, "music begins at its start")
        self.assertEqual(self.place(), (0, 1), "it was heard to its end")
        self.assertEqual(self.ends(), "stops")
        self.assertNotIn("SetNextAVTransportURI", self.dev.calls)

    def test_only_music_is_sent_ahead(self):
        self.queue(1, 2, "E")
        self.poll("PLAYING", 5, 200)
        self.assertEqual(self.dev.calls.count("SetNextAVTransportURI"), 1)
        self.pl.move(2, 1)
        self.assertEqual(self.pl.next_queued, None, "the one that waited there is taken back")

    def test_repeat_all_with_any_music(self):
        for queue, starts, then in (((1, "E"), 1, 1), (("E", 1), 1, "E"), (("E",), 0, "stops"), (("E", "E"), 1, "stops")):
            with self.subTest(queue):
                self.put(0)
                self.queue(*queue, start=starts, repeat="all")
                self.assertEqual(self.ends(), then)

    def test_repeat_one_is_for_music(self):
        self.queue("E", 1, repeat="one")
        self.assertEqual(self.ends(), 1)
        self.assertEqual(self.ends(), 1)

    def test_shuffle_mixes_and_gives_the_order_back(self):
        self.queue(1, "E", 2)
        with mock.patch.object(player.random, "shuffle", lambda x: x.reverse()):
            self.pl.set_shuffle(True)
        self.assertEqual([e.track for e in self.pl.queue], [1, 2, self.number])
        self.pl.set_shuffle(False)
        self.assertEqual([e.track for e in self.pl.queue], [1, self.number, 2])

    def test_back_into_an_episode_goes_to_its_place(self):
        self.put(AT)
        self.queue("E", 1, start=1)
        self.poll("PLAYING", 1, 200)
        self.pl.previous()
        self.until(lambda: self.pl._asking is None)
        self.assertEqual((self.now(), self.pl._goes_on[1]), ("E", BEGINS))

    def test_after_this_album_is_after_the_episode(self):
        self.queue("E", 1, 2)
        self.poll("PLAYING", 10)
        self.pl.set_sleep(None, "album")
        self.poll("PLAYING", LENGTH - 2)
        plays = self.dev.calls.count("Play")
        self.poll("STOPPED", 0)
        self.assertEqual((self.dev.calls.count("Play"), self.pl.state()["playing"]), (plays, False))

    # ── one that cannot be had ──

    def test_passed_over(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404)
        self.queue(1, "E", 2)
        self.poll("PLAYING", 198, 200)
        self.poll("STOPPED", 0, 200)
        self.until(lambda: self.now() == 2)
        self.assertNotIn(f"/media/{self.number}", self.dev.uri)
        self.assertIn("could not be had", self.pl.state()["error"])

    def test_all_of_them_gone_it_stops_and_says_why(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404)
        self.queue(1, "E", "E", "E")
        self.poll("PLAYING", 198, 200)
        self.poll("STOPPED", 0, 200)
        self.until(lambda: "could not be had" in self.pl.state()["error"])
        self.assertFalse(self.pl.state()["playing"])

    def test_the_later_word_wins_while_its_publisher_is_asked(self):
        for name, press, left in (
            ("stop", lambda: self.pl.stop(), None),
            ("pause", lambda: self.pl.pause(), None),
            ("other music", lambda: self.pl.play_tracks([2]), 2),
        ):
            with self.subTest(name):
                slow = self.slow()
                self.queue(1, "E")
                self.poll("PLAYING", 198, 200)
                self.poll("STOPPED", 0, 200)
                self.until(lambda slow=slow: slow.asked)
                began = time.monotonic()
                press()
                self.assertLess(time.monotonic() - began, 1, "no lock is held")
                self.assertFalse(left is None and self.pl.state()["playing"], "shown as it is wanted at once")
                slow.go.set()
                time.sleep(0.2)
                self.assertNotIn(f"/media/{self.number}", self.dev.uri)
                if left:
                    self.assertEqual(self.now(), left)

    def test_nobody_is_asked_before_its_turn(self):
        with mock.patch.object(podcastrelay, "file", side_effect=AssertionError("asked")):
            self.queue(1, "E", 2)
            self.pl.add([self.number])
            self.pl.set_shuffle(True)
            self.pl.set_shuffle(False)
            self.pl.queue_view()
            self.poll("PLAYING", 20, 200)

    # ── two people ──

    def test_who_does_not_follow_it_leaves_no_trace(self):
        other = profiles.add("Bo", None)
        self.put(AT)
        self.queue("E", 1)
        self.pl.transport = "STOPPED"
        with profiles.use(other):
            self.pl.resume()
        self.poll("PLAYING", 900)
        self.later()
        self.poll("PLAYING", 940)
        self.poll("PAUSED_PLAYBACK", 950)
        self.assertEqual((self.place(), self.place(other)), ((AT, 0), None))
        self.assertEqual(self.pl.queue[1].by, other, "the music is theirs")

    def test_no_trace_also_after_a_restart(self):
        kept, other = self.root / "queue.json", profiles.add("Bo", None)
        self.put(AT)
        self.pl = self.a_player(queue_file=kept)
        self.queue("E", 1)
        self.pl.transport = "STOPPED"
        with profiles.use(other):
            self.pl.resume()
        self.pl._save_queue()
        self.pl = self.a_player(queue_file=kept)
        self.assertEqual(self.pl.queue[0].ear, other)
        for at in (900, 940, 980):
            self.poll("PLAYING", at)
            self.later()
        self.poll("PAUSED_PLAYBACK", 990)
        self.assertEqual((self.place(), self.place(other)), ((AT, 0), None))
        self.assertNotIn("position", self.pl.queue_view()["items"][0])
        self.pl._paused_at = time.time() - player.PAUSE_ENDS_LISTEN - 1
        self.pl.resume()
        self.assertEqual(self.pl.queue[0].ear, "", "theirs again")

    def test_position_only_for_whose_it_is(self):
        other = profiles.add("Bo", None)
        self.put(AT)
        self.queue(1, "E")
        mine = self.pl.queue_view()["items"]
        self.assertEqual((mine[1]["position"], mine[1]["played"], mine[1]["by"]), (AT, False, "main"))
        self.assertNotIn("position", mine[0])
        with profiles.use(other):
            theirs = self.pl.queue_view()["items"][1]
        self.assertFalse({"position", "played"} & set(theirs))

    def test_only_music_is_in_the_history(self):
        self.queue(1, "E", 2)
        for _ in range(3):
            self.poll("PLAYING", 5, 200)
            self.ends()
        self.assertEqual({r["track_path"] for r in database.query("SELECT track_path FROM u.listens /* every profile */")}, {"A/01.flac", "A/02.flac"})

    def test_next_again_passes_the_one_that_is_asked_for(self):
        slow = self.slow()
        self.queue(1, "E", 2)
        self.poll("PLAYING", 20, 200)
        self.pl.next()
        self.until(lambda: slow.asked)
        self.assertEqual(self.now(), 1, "the music plays on meanwhile")
        self.pl.next()
        slow.go.set()
        time.sleep(0.2)
        self.assertEqual(self.now(), 2)

    def test_only_music_after_five_that_cannot_be_had(self):
        asked = []
        self.server.answers["/walk1.mp3"] = lambda h: (asked.append(1), h.say(404))
        with mock.patch.object(podcastrelay, "AGAIN", 0):
            self.queue(1, *["E"] * 9, 2)
            self.assertEqual(self.ends(), 2)
        self.assertEqual(len(asked), player.MISSING_MOST)

    def test_a_list_that_begins_with_one_that_is_gone(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404)
        self.queue("E", 1, 2)
        self.assertEqual((self.now(), self.pl.state()["queue_length"]), (1, 3))
        with self.assertRaises(player.UpnpError):
            self.queue("E")
        self.assertEqual(self.pl.state()["queue_length"], 3, "nothing changed")

    def test_turned_off_the_music_goes_on(self):
        self.queue(1, "E", 2)
        self.poll("PLAYING", 20, 200)
        with mock.patch.object(podcasts, "ready", lambda: False):
            self.assertEqual(self.ends(), 2)

    def test_a_long_queue_is_quick(self):
        with database.lock():
            c = database.conn()
            c.executemany(
                "INSERT INTO u.podcast_episodes (podcast, key, title, url, notes, links, seen, place, published, duration)"
                " VALUES (1, ?, ?, '', '', '', 1, 9, 1, 60)",
                [(f"k{n}", f"Walk {n}") for n in range(5000)],
            )
            c.commit()
        episodes = [podcasts.number(r["id"]) for r in database.query("SELECT id FROM u.podcast_episodes")]
        self.pl.play_tracks([1, *episodes * 4])
        with database.lock():
            database.conn().execute("DELETE FROM u.podcast_episodes")
        statements = []
        database.conn().set_trace_callback(statements.append)
        self.addCleanup(database.conn().set_trace_callback, None)
        self.pl.state()
        self.assertEqual(self.pl.queue_view()["items"][0]["id"], 1)
        self.assertLess(len(statements), 300, "read in parts, not one by one")
