"""Music and episodes of podcasts in one queue: what plays, from where, and for whom (server/player.py)."""

import json
import threading
import time
from unittest import mock

import test_podcast_play
from test_podcast_play import LENGTH

from server import calibrate, database, player, podcastrelay, podcasts, profiles, renderers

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
        self.until(self.answered)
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
        self.until(self.answered)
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
        self.until(lambda: "3 episodes in a row could not be had" in self.pl.state()["error"])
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
        published = podcasts.episode(self.number)["published"]
        self.assertGreater(published, 0)
        self.assertEqual((mine[1]["published"], self.pl.queue_view()["items"][1]["published"]), (published, published), "a line says its day")
        self.assertNotIn("published", mine[0])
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
        self.assertEqual((self.now(), self.pl.state()["playing"]), ("E", True), "what was chosen is what is shown")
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

    # ── chosen, and its publisher has not answered yet ──

    def chosen(self, *tracks, pos=1, at=60):
        """An episode is tapped while the first track plays. The publisher takes its time."""
        slow = self.slow()
        self.queue(*(tracks or (1, "E", 2)))
        self.poll("PLAYING", at, 200)
        self.pl.jump(pos)
        self.until(lambda: slow.asked)
        return slow

    def answers(self, slow):
        slow.go.set()
        self.until(self.answered)

    def starts(self):
        return self.dev.uri if self.pl.transport == "TRANSITIONING" else ""

    def test_tapped_twice_it_plays(self):
        slow = self.chosen()
        self.pl.jump(1)
        self.answers(slow)
        self.assertIn(f"/media/{self.number}", self.starts())
        self.assertTrue(self.pl.state()["playing"])

    def test_play_is_nothing_new_meanwhile(self):
        slow = self.chosen()
        self.pl.resume()
        self.assertEqual(self.now(), "E")
        self.answers(slow)
        self.assertIn(f"/media/{self.number}", self.starts())

    def test_tapped_while_another_source_plays(self):
        slow = self.slow()
        self.queue(1, "E")
        self.pl.external, self.pl.transport = True, "PLAYING"
        self.pl.jump(1)
        self.assertFalse(self.pl.state()["external"])
        self.answers(slow)
        self.assertIn(f"/media/{self.number}", self.starts())

    def test_a_look_at_the_device_changes_nothing_meanwhile(self):
        slow = self.chosen()
        for state, rel in (("PLAYING", 61), ("STOPPED", 0), ("STOPPED", 0)):
            self.poll(state, rel, 200)
            s = self.pl.state()
            self.assertEqual((self.now(), s["playing"], s["error"]), ("E", True, ""))
        self.answers(slow)
        self.assertIn(f"/media/{self.number}", self.starts())

    def test_paused_and_played_again_it_is_the_same_one_at_its_place(self):
        for press in (lambda: self.pl.pause(), lambda: self.pl.stop(), lambda: self.pl.go_to_sleep()):
            self.put(AT)
            slow = self.chosen(1, "E")
            press()
            s = self.pl.state()
            self.assertEqual((self.now(), s["playing"], s["position"]), ("E", False, BEGINS))
            slow.go.set()
            time.sleep(0.1)
            self.assertNotIn(f"/media/{self.number}", self.dev.uri)
            self.pl.resume()
            self.until(self.answered)
            self.assertIn(f"/media/{self.number}", self.starts())
            self.assertEqual(self.pl._goes_on[1], BEGINS)

    def test_a_seek_meanwhile_is_where_it_begins(self):
        self.put(AT)
        slow = self.chosen()
        self.pl.seek(600)
        self.pl.jump_by(30)
        self.answers(slow)
        self.assertEqual(self.pl._goes_on[1], 630)

    def test_it_goes_along_to_another_device(self):
        self.put(AT)
        slow = self.chosen()
        with self.pl.lock:
            moved = self.pl._hand_over()
        slow.go.set()
        time.sleep(0.1)
        self.assertEqual((moved["mode"], moved["index"], moved["at"]), ("play", 1, BEGINS))
        self.assertNotIn(f"/media/{self.number}", self.dev.uri)
        with self.pl.lock:
            self.pl._take_over(moved)
        self.until(self.answered)
        self.assertIn(f"/media/{self.number}", self.starts())
        self.assertEqual(self.pl._goes_on[1], BEGINS)

    def test_another_queue_comes_meanwhile(self):
        slow = self.chosen()
        moved = {"queue": player._entries([1, 2]), "index": 0, "cursor": None, "at": 0, "mode": "pause"}
        with self.pl.lock:
            self.pl._take_over(moved)
        slow.go.set()
        time.sleep(0.1)
        self.assertEqual((self.now(), self.pl.state()["playing"]), (1, False))
        self.assertIn("/media/1.", self.dev.uri)

    def test_podcasts_are_turned_off_meanwhile(self):
        slow = self.chosen()
        self.switch(False)
        slow.go.set()
        time.sleep(0.1)
        self.assertEqual(([e.track for e in self.pl.queue], self.now(), self.pl.state()["playing"]), ([1, 2], 2, False))

    def test_it_is_what_plays_for_the_rest_of_the_server(self):
        slow = self.chosen()
        with mock.patch.object(player, "_zones", {"x": self.pl}):
            self.assertTrue(player.anything_plays())
        self.answers(slow)

    def test_the_device_refuses_it_then(self):
        slow = self.chosen()
        real = self.dev.call

        def call(service, action, **args):
            if action == "SetAVTransportURI":
                raise player.UpnpError("no answer")
            return real(service, action, **args)

        self.dev.call = call
        self.answers(slow)
        s = self.pl.state()
        self.assertEqual((self.now(), s["playing"], s["error"]), ("E", False, "no answer"))
        self.dev.call = real
        self.poll("STOPPED", 0, 200)
        self.assertEqual((self.now(), self.pl.state()["error"]), ("E", "no answer"), "a look at the device does not go on with another one")
        self.pl.resume()
        self.assertIn(f"/media/{self.number}", self.starts())

    def test_a_device_that_does_not_answer_keeps_its_music(self):
        self.slow()
        other = profiles.add("Bo", None)
        self.queue(1, "E", 2)
        self.poll("PLAYING", 60, 200)
        with mock.patch.object(self.dev, "call", side_effect=player.UpnpError("no answer")), profiles.use(other):
            self.assertRaises(player.UpnpError, self.pl.jump, 1)
        self.assertEqual((self.now(), {e.by for e in self.pl.queue}, self.pl._asking), (1, {"main"}, None))

    # ── said, and counted ──

    def test_a_list_says_what_it_began_without(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404)
        self.queue("E", 1)
        self.assertIn("could not be had", self.pl.state()["error"])

    def test_the_last_one_is_gone_and_that_stays_said(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404)
        self.queue(1, "E")
        self.poll("PLAYING", 60, 200)
        self.pl.next()
        self.until(self.answered)
        self.poll("STOPPED", 0, 200)
        s = self.pl.state()
        self.assertEqual((self.now(), s["playing"]), ("E", False))
        self.assertIn("could not be had", s["error"])
        self.pl.resume()
        self.assertEqual(self.now(), "E", "not heard yet: Play tries it again")
        self.until(self.answered)

    def test_next_after_five_asks_again(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404)
        with mock.patch.object(podcastrelay, "AGAIN", 0):
            self.queue(1, *["E"] * 9)
            self.ends()
            self.until(lambda: "in a row" in self.pl.state()["error"])
            at = self.pl.index
            self.server.answers["/walk1.mp3"] = self.publisher
            self.pl.next()
            self.until(self.answered)
        self.assertEqual((self.pl.index, self.pl.state()["playing"]), (at + 1, True))

    def test_a_track_that_cannot_be_played_before_a_slow_one(self):
        slow = self.slow()
        self.queue(1, "E")
        self.poll("STOPPED", 0, 200)
        with self.pl.lock:
            self.pl._silent_start -= player.NOT_PLAYED_SECONDS + 1
        for _ in range(4):
            self.poll("STOPPED", 0, 200)
        self.assertEqual((self.now(), self.pl.state()["playing"], self.pl.user_stopped), ("E", True, False))
        self.answers(slow)
        self.assertIn(f"/media/{self.number}", self.starts())

    # ── whose place ──

    def bo_listens(self, *tracks, name="Bo", **modes):
        other = profiles.add(name, None)
        self.put(AT)
        self.queue(*tracks, **modes)
        self.pl.transport = "STOPPED"
        with profiles.use(other):
            self.pl.resume()
        self.until(self.answered)
        return other

    def test_who_follows_it_picks_another_one_while_somebody_else_listens(self):
        self.bo_listens("E", "E", repeat="all")
        self.poll("PLAYING", 300)
        slow = self.slow()
        self.pl.jump(1)
        for _ in range(3):
            self.later()
            self.poll("PLAYING", 900)
        self.pl.pause()
        self.assertEqual(self.place(), (AT, 0), "nobody else's place")
        slow.go.set()
        time.sleep(0.1)

    def test_who_follows_it_goes_on_at_their_own_place(self):
        for how in ("paused", "slept", "stopped"):
            with self.subTest(how):
                self.bo_listens("E", name=how)
                self.poll("PLAYING", 1800)
                self.poll("PLAYING", 300)
                if how == "stopped":
                    self.poll("STOPPED", 0)
                else:
                    self.poll("PAUSED_PLAYBACK", 300)
                    self.pl._paused_at = time.time() - player.PAUSE_ENDS_LISTEN - 1
                    if how == "slept":
                        self.pl._slept = (self.pl.queue[0].entry, 300.0)
                self.pl.resume()
                self.assertEqual((self.pl._goes_on[1], self.pl.queue[0].ear, self.place()), (BEGINS, "", (AT, 0)))

    def test_nothing_is_promised_to_who_leaves_no_trace(self):
        self.bo_listens("E")
        self.poll("PLAYING", 1800)
        self.assertFalse(self.pl.state()["track"].get("meters_coming"))
        self.assertEqual(self.pl._leads_to, 0, "moved back on the device itself, it stays there")

    def test_that_very_moment(self):
        """The publisher has not answered: what is pressed, which entry is on then, for whom, and what is kept."""
        bo = profiles.add("Bo", None)  # does not follow the podcast

        def play_by(who):
            with profiles.use(who):
                self.pl.resume()

        def restarts():
            self.pl._save_queue()
            self.pl._asking = None  # its threads end with it
            self.pl = self.a_player(queue_file=self.pl.queue_file)

        def off():
            self.switch(False)

        moments = {  # what: (how, the current one, plays, it starts after all)
            "nothing": (lambda: None, "E", True, True),
            "stop": (lambda: self.pl.stop(), "E", False, False),
            "pause": (lambda: self.pl.pause(), "E", False, False),
            "another choice": (lambda: self.pl.play_tracks([2]), 2, True, False),
            "next": (lambda: self.pl.next(), 2, True, False),
            "somebody else presses Play": (lambda: play_by(bo if self.who == "main" else "main"), "E", True, True),
            "podcasts are turned off": (off, 2, False, False),
            "the server stops": (restarts, "E", False, False),
        }
        for number, (what, (does, on, plays, starts)) in enumerate(moments.items()):
            for self.who in ("main", bo):
                with self.subTest(what, who=self.who):
                    self.pl = self.a_player(queue_file=self.root / f"q{number}{self.who}.json")
                    self.put(AT)
                    slow = self.slow()
                    self.queue(1, "E", 2)
                    self.poll("PLAYING", 60, 200)
                    self.pl.pause()
                    self.poll("PAUSED_PLAYBACK", 60, 200)
                    self.pl._paused_at = time.time() - player.PAUSE_ENDS_LISTEN - 1  # long ago: whoever goes on takes it over
                    with profiles.use(self.who):
                        self.pl.jump(1)
                    self.until(lambda slow=slow: slow.asked)
                    asked = self.pl.queue[1]
                    does()
                    slow.go.set()
                    self.until(self.answered)
                    time.sleep(0.05)
                    s = self.pl.state()
                    self.assertEqual((self.now(), s["playing"]), (on, plays))
                    self.assertEqual(f"/media/{self.number}" in self.dev.uri, starts)
                    if on == "E":
                        asked = self.pl.queue[self.pl.index]
                    self.assertEqual((asked.by, asked.ear), ("main", "" if self.who == "main" else bo), "who chose it, and nobody else")
                    self.assertEqual((self.place(), self.place(bo)), ((AT, 0), None), "not heard yet: every place is as it was")
                    if what == "podcasts are turned off":
                        self.switch(True)

    def test_a_pause_that_comes_as_it_is_chosen(self):
        """The device is still being stopped, or the track before has just ended: no pause is lost."""
        for refused in (False, True):
            with self.subTest(refused=refused):
                slow = self.slow()
                self.queue(1, "E")
                self.poll("PLAYING", 60, 200)
                real, stops, go = self.dev.call, threading.Event(), threading.Event()

                def call(service, action, real=real, stops=stops, go=go, refused=refused, **args):
                    if action == "Stop":
                        stops.set()
                        go.wait(5)
                    if action == "Pause" and refused:
                        raise player.UpnpError("not now", code=701)
                    return real(service, action, **args)

                self.dev.call = call
                tap = threading.Thread(target=self.pl.jump, args=(1,))
                tap.start()
                stops.wait(5)
                pause = threading.Thread(target=self.pl.pause)
                pause.start()
                time.sleep(0.1)
                go.set()
                tap.join(5)
                pause.join(5)
                self.dev.call = real
                slow.go.set()
                time.sleep(0.2)
                self.assertEqual((self.now(), self.pl.state()["playing"]), ("E", False))
                self.assertNotIn(f"/media/{self.number}", self.dev.uri)

    def test_a_pause_on_its_way_as_the_track_ends(self):
        slow = self.slow()
        self.queue(1, "E")
        self.poll("PLAYING", 198, 200)
        real = self.dev.call

        def call(service, action, **args):
            if action == "Pause":
                self.dev.call = real
                self.poll("STOPPED", 0, 200)  # its end is seen meanwhile
            return real(service, action, **args)

        self.dev.call = call
        self.pl.pause()
        slow.go.set()
        time.sleep(0.2)
        self.assertFalse(self.pl.state()["playing"])
        self.assertNotIn(f"/media/{self.number}", self.dev.uri)

    def test_many_taps_are_no_missing_episode(self):
        slow = self.chosen()
        for _ in range(7):
            self.pl.jump(1)
        time.sleep(0.6)
        self.assertEqual((self.now(), self.pl.state()["error"]), ("E", ""))
        self.answers(slow)
        self.assertIn(f"/media/{self.number}", self.starts())

    def test_a_calibration_begins_meanwhile(self):
        self.put(AT)
        slow = self.chosen()
        self.addCleanup(calibrate._runs.pop, self.dev.udn, None)
        with mock.patch.object(calibrate, "click_file"), mock.patch.object(calibrate, "_follow"):
            calibrate.start(self.pl)
        slow.go.set()
        time.sleep(0.2)
        self.assertIn("/calibration/", self.dev.uri, "the clicks play on")
        calibrate._restore(calibrate._runs[self.dev.udn])
        self.until(self.answered)
        self.assertIn(f"/media/{self.number}", self.dev.uri, "and it begins when the music comes back")
        self.assertEqual(self.pl._goes_on[1], BEGINS)

    def test_the_device_is_late_after_a_pause(self):
        slow = self.chosen()
        self.pl.pause()
        slow.go.set()
        old = self.dev.uri
        for _ in range(2):
            self.poll("PLAYING", 61, 200)
            self.assertEqual((self.now(), self.pl.state()["playing"]), ("E", False))
        self.dev.calls.clear()
        self.pl._unasked_at -= player.SETTLES
        self.poll("PLAYING", 66, 200)
        self.assertEqual((self.dev.calls.count("Pause"), self.now()), (1, "E"), "it did not stop: told once more")
        self.poll("PAUSED_PLAYBACK", 66, 200)
        self.assertEqual((self.now(), self.dev.uri), ("E", old))
        self.pl.resume()
        self.until(self.answered)
        self.assertIn(f"/media/{self.number}", self.starts())

    def test_played_on_the_device_itself_after_a_pause(self):
        slow = self.chosen()
        self.pl.pause()
        slow.go.set()
        self.poll("STOPPED", 0, 200)
        self.poll("PLAYING", 1, 200)
        self.assertEqual((self.now(), self.pl.state()["playing"]), (1, True), "its own remote")

    def test_the_device_was_away_after_a_pause_and_is_played_there_later(self):
        slow = self.chosen()
        self.pl.pause()
        slow.go.set()
        self.pl._unasked_at -= 7200
        self.dev.calls.clear()
        self.poll("PLAYING", 1, 200)
        self.assertEqual((self.now(), self.pl.state()["playing"], self.dev.calls.count("Pause")), (1, True, 0))

    def test_the_device_is_told_to_stop_also_when_it_was_last_seen_stopped(self):
        self.queue(1, "E")
        slow = self.slow()
        self.pl.transport, self.dev.transport = "STOPPED", "PLAYING"
        self.dev.calls.clear()
        self.pl.jump(1)
        self.assertIn("Stop", self.dev.calls)
        self.pl.stop()
        slow.go.set()

    def test_a_list_is_paused_while_it_waits_for_a_place(self):
        self.queue(1)
        with mock.patch.object(podcastrelay, "file", side_effect=podcastrelay.Failed(503)):
            play = threading.Thread(target=self.queue, args=("E", 2))
            play.start()
            time.sleep(0.1)
            self.dev.transport = "PAUSED_PLAYBACK"
            self.pl.pause()
            play.join(3)
        self.assertEqual((self.now(), self.pl.state()["playing"], self.pl.state()["error"]), ("E", False, ""))

    # ── asked for by a page or another client ──

    def says(self, what, who="main", **body):
        with mock.patch.object(player, "zone_for", lambda *a, **k: self.pl):
            status, _, answer = self.ask(
                self.home, "POST", f"/api/player/{what}", json.dumps(body), X_Wax_Client="c1", X_Wax_Profile=who, Content_Type="application/json"
            )
        return status, json.loads(answer) if answer.startswith((b"{", "{")[isinstance(answer, str)]) else {}

    def tracks(self):
        return ["E" if e.track == self.number else e.track for e in self.pl.queue]

    def test_the_request_to_play(self):
        n, gone = self.number, self.number + 500
        for ids, index, queue, on, missing in (
            ([1, n, 2], 0, [1, "E", 2], 1, 0),
            ([1, n, 2], 1, [1, "E", 2], "E", 0),
            ([gone, 1, n], 0, [1, "E"], 1, 1),
            ([1, gone, n], 1, [1, "E"], "E", 1),
            ([1, n, gone], 2, [1, "E"], "E", 1),
            ([gone, 2, gone], 9, [2], 2, 2),
        ):
            with self.subTest(ids=ids, index=index):
                status, state = self.says("play", track_ids=ids, index=index)
                self.assertEqual((status, self.tracks(), self.now(), state["missing"]), (200, queue, on, missing))

    def test_music_alone_is_answered_as_before(self):
        for ids in ([1, 2], ["1", 2.0]):
            status, state = self.says("play", track_ids=ids)
            self.assertEqual((status, self.tracks(), "missing" in state), (200, [1, 2], False))
        self.assertNotIn("missing", self.says("queue/add", track_ids=[1])[1])

    def test_numbers_are_whole_when_an_episode_is_among_them(self):
        self.queue(1)
        for ids in ([1, str(self.number)], [1, float(self.number)], ["1", self.number], [True, self.number], [1.5, self.number]):
            for what in ("play", "queue/add"):
                with self.subTest(what, ids=ids):
                    self.assertEqual(self.says(what, track_ids=ids)[0], 400)
        self.assertEqual(self.tracks(), [1])

    def test_only_numbers_that_can_be_one(self):
        self.queue(1)
        for n in (-1, 2**63, float("inf"), "x"):
            for what in ("play", "queue/add"):
                with self.subTest(what, n=n):
                    self.assertEqual(self.says(what, track_ids=[2, n])[0], 400)
        self.assertEqual(self.tracks(), [1])

    def test_the_request_to_add(self):
        with mock.patch.object(podcastrelay, "file", side_effect=AssertionError("no publisher is asked")):
            self.queue(1, 2)
            self.assertEqual(self.says("queue/add", track_ids=[self.number, self.number + 500], where="next")[1]["missing"], 1)
            self.assertEqual(self.tracks(), [1, "E", 2])
            self.assertEqual(self.says("queue/add", track_ids=[self.number])[1]["missing"], 0)
            self.assertEqual(self.tracks(), [1, "E", 2, "E"])

    def test_only_who_follows_it_puts_it_in(self):
        other = profiles.add("Bo", None)
        self.queue(1)
        self.assertEqual(self.says("queue/add", other, track_ids=[self.number])[0], 404)
        self.assertEqual(self.says("queue/add", other, track_ids=[self.number, 2])[1]["missing"], 1)
        self.assertEqual(self.tracks(), [1, 2])
        podcasts.remove(1)
        self.assertEqual(self.says("play", track_ids=[self.number])[0], 404)
        podcasts.restore(1)
        renderers.save_settings(podcasts=False)
        self.assertEqual(self.says("play", track_ids=[self.number])[0], 404)
        self.assertEqual(self.says("play", track_ids=[self.number, 2])[1]["missing"], 1)

    def test_one_that_left_its_feed_is_not_put_in(self):
        podcasts.like(self.number, True)
        with database.lock():
            database.conn().execute("UPDATE u.podcast_episodes SET gone = 5 WHERE id = ?", (self.number - podcasts.NUMBERS,))
            database.conn().commit()
        self.assertEqual(self.says("play", track_ids=[1, self.number])[1]["missing"], 1)
        self.assertEqual(self.tracks(), [1])

    def test_a_place_is_told_only_to_whose_it_is(self):
        other = profiles.add("Bo", None)
        self.put(AT)
        self.queue(1, "E")
        for who, place in (("main", AT), (other, None)):
            with profiles.use(who):
                self.assertEqual(self.pl.queue_view()["items"][1].get("position"), place)
