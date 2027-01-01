"""An episode is played and its place is kept (server/player.py, server/podcasts.py): a scripted device, an invented podcast, a pretend internet."""

import json
import sqlite3
import subprocess
import threading
import time
from pathlib import Path
from unittest import mock

import test_podcastrelay
from test_player_logic import ScriptedRenderer

from server import browser, calibrate, config, database, events, player, podcastmarks, podcastrelay, podcasts, profiles, renderers, streammagic
from server.upnp.device import UpnpError

CASES = json.loads((Path(__file__).parents[1] / "shared/cases/podcasts.json").read_text())
LENGTH = 3600


class EpisodeTest(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.dev = ScriptedRenderer()
        self.sought: list[str] = []
        real = self.dev.call

        def call(service_type, action, **args):
            if action == "Seek":
                self.sought.append(args["Target"])
                h, m, s = args["Target"].split(":")
                self.dev.rel = int(h) * 3600 + int(m) * 60 + int(float(s))
            if action == "SetAVTransportURI":
                self.meta = args["CurrentURIMetaData"]
            out = real(service_type, action, **args)
            if action == "GetPositionInfo":
                out |= {"RelTime": player.hms(self.dev.rel), "TrackDuration": player.hms(self.dev.dur)}
            return out

        self.dev.call = call
        streammagic._known[self.dev.udn] = False
        for obj, name, value in (
            (config, "PUBLIC_HOST", "127.0.0.1"),
            (renderers, "SETTINGS_FILE", self.root / "settings.json"),
            (player, "POLL_SECONDS", 3600),
            (player, "_zones", {}),
        ):
            p = mock.patch.object(obj, name, value)
            p.start()
            self.addCleanup(p.stop)
        renderers.save_settings(podcasts=True)
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        self.addCleanup(renderers._devices.pop, self.dev.udn, None)
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play", "SetNextAVTransportURI"}
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.pl = self.a_player()

    def a_player(self, **kw):
        pl = player.Player(poll=False, udn=self.dev.udn, **kw)
        pl.device = self.dev
        return pl

    def answered(self):
        """No publisher is asked, and what follows from its answer is done."""
        with self.pl.lock:
            return self.pl._asking is None

    def poll(self, transport, rel, dur=LENGTH):
        self.dev.transport, self.dev.rel, self.dev.dur = transport, rel, dur
        self.pl._poll()
        return self.pl.state()

    def later(self, seconds=31):
        """The last time a place was kept is so long ago."""
        with self.pl.lock:
            self.pl._spot_kept -= seconds

    def place(self, who="main"):
        rows = database.query("SELECT position, played FROM u.podcast_places WHERE profile = ? AND episode = 1", (who,))
        return (rows[0]["position"], rows[0]["played"]) if rows else None

    def put(self, position, played=0, who="main"):
        with database.lock():
            database.conn().execute("INSERT OR REPLACE INTO u.podcast_places (profile, episode, position, played, changed) VALUES (?, 1, ?, ?, ?)",
                                    (who, position, played, time.time() - 100))  # fmt: skip
            database.conn().commit()

    def until(self, what):
        end = time.monotonic() + 5
        while not what() and time.monotonic() < end:
            time.sleep(0.02)
        self.assertTrue(what())

    # ── the rules ──

    def test_the_shared_rules(self):
        for c in CASES["over"]:
            self.assertEqual(podcasts.over(c["position"], c["duration"]), c["over"], c["name"])
        for c in CASES["goes_on_at"]:
            self.assertEqual(podcasts.goes_on_at(c["position"], c["played"]), c["at"], c["name"])

    # ── what the device and the page are told ──

    def test_it_plays_like_a_track(self):
        self.pl.play_tracks([1, 2])
        s = self.pl.play_episode(self.number)
        self.assertEqual(
            (s["queue_length"], s["has_next"], s["track"]["kind"], s["track"]["id"], s["track"]["liked"]), (1, False, "episode", self.number, False)
        )
        self.assertTrue(self.dev.uri.startswith(f"http://127.0.0.1:{config.HTTP_PORT}/media/{self.number}.mp3?e="))
        self.assertIn("audio/mpeg:DLNA.ORG_OP=01", self.meta)
        self.assertNotIn("files.example", self.meta + json.dumps(s) + json.dumps(self.pl.queue_view()))
        shown = self.pl.queue_view()["items"][0]
        self.assertEqual((shown["kind"], shown["album_id"], shown["by"]), ("episode", 0, "main"))

    def test_its_kind_is_by_its_bytes(self):
        self.sound = b"\0\0\0\x20ftypM4A " + self.sound[12:]
        self.pl.play_episode(self.number)
        self.assertIn(".m4a?e=", self.dev.uri)
        self.assertIn("audio/mp4", self.meta)

    def test_one_that_cannot_be_had_leaves_the_music(self):
        self.pl.play_tracks([1, 2])
        self.server.answers["/walk1.mp3"] = lambda h: h.say(500)
        with self.assertRaises(UpnpError):
            self.pl.play_episode(self.number)
        self.assertEqual((self.pl.state()["track"]["id"], self.pl.state()["queue_length"]), (1, 2))

    def test_no_program_gets_it_and_nothing_of_music_is_written(self):
        with mock.patch.object(subprocess, "Popen", side_effect=AssertionError("a program was started")):
            self.pl.play_episode(self.number)
            for at in range(0, 400, 40):
                self.poll("PLAYING", at)
                self.pl._last_poll -= 40
        self.assertIsNone(database.get_track(self.number))
        for table in ("plays", "listens"):
            self.assertEqual(database.query(f"SELECT 1 FROM u.{table}  /* every profile */"), [])  # noqa: S608

    # ── the place ──

    def test_its_place_is_kept_now_and_then(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 20)
        self.assertIsNone(self.place())
        self.later()
        self.poll("PLAYING", 31)
        self.assertEqual(self.place(), (31, 0))
        self.poll("PLAYING", 40)
        self.assertEqual(self.place(), (31, 0))
        self.poll("PAUSED_PLAYBACK", 41)
        self.assertEqual(self.place(), (40, 0))
        self.assertEqual(podcasts.listing()["go_on"]["position"], 40)

    def test_it_is_kept_when_something_else_plays_or_the_server_stops(self):
        for name in ("play", "end", "keep_places", "_hand_over", "_gone"):
            leaves = {"play": lambda: self.pl.play_tracks([1]), "keep_places": player.keep_places}.get(name) or (lambda name=name: getattr(self.pl, name)())
            self.put(0)
            self.pl = self.a_player()
            player._zones[self.dev.udn] = self.pl
            self.pl.play_episode(self.number, from_start=True)
            self.poll("PLAYING", 500)
            leaves()
            self.assertEqual(self.place(), (500, 0), name)

    def test_play_goes_on_at_the_place(self):
        self.put(1800)
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 0)
        self.poll("PAUSED_PLAYBACK", 0)
        self.assertEqual(self.place(), (1800, 0), "not there yet: the place stays")
        self.poll("PLAYING", 1)
        self.until(lambda: self.sought)
        self.assertEqual(self.sought, ["0:29:55"])
        self.until(lambda: self.place() == (1795, 0))  # the look at the device after it
        self.later()
        self.poll("PLAYING", 1797)
        self.assertEqual(self.place(), (1797, 0))

    def test_from_the_start(self):
        for place in ((1800, 0), (0, 1)):
            self.put(*place)
            self.pl.play_episode(self.number, from_start=not place[1])
            self.assertIsNone(self.pl._goes_on)

    def test_a_queue_that_comes_to_an_episode_begins_it_at_its_place(self):
        self.put(1800)
        self.pl.play_tracks([1])
        self.pl.queue += player._entries([self.number])
        self.poll("PLAYING", 197, 200)
        self.assertNotIn("SetNextAVTransportURI", self.dev.calls)
        self.poll("STOPPED", 0, 200)
        self.until(self.answered)
        self.assertEqual((self.pl.index, self.pl._goes_on[1]), (1, 1795))

    def test_the_last_minute_is_the_end(self):
        self.pl.play_episode(self.number)
        self.later()
        self.poll("PLAYING", 3541)
        self.assertEqual(self.place(), (0, 1))
        self.pl.seek(600)
        self.poll("PLAYING", 600)
        self.assertEqual(self.place(), (600, 0), "gone back: not over after all")

    def test_music_stops_after_it_also_when_it_repeats(self):
        for mode in ("all", "one"):
            self.pl.repeat = mode
            self.pl.play_episode(self.number, from_start=True)
            self.assertFalse(self.pl.state()["has_next"])
            self.poll("PLAYING", LENGTH - 2)
            starts = self.dev.calls.count("Play")
            self.poll("STOPPED", 0)
            self.assertEqual((self.dev.calls.count("Play"), self.pl.ended, self.place()), (starts, True, (0, 1)))

    def test_what_is_said_by_hand_while_it_plays_holds(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 100)
        podcasts.mark(self.number, True)
        self.later()
        self.poll("PLAYING", 140)
        self.assertEqual(self.place(), (0, 1))
        self.pl.play_episode(self.number)
        self.later()
        self.poll("PLAYING", 40)
        self.assertEqual(self.place(), (40, 0), "played once more")

    def test_a_jump_is_kept_soon_also_while_it_is_paused(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 100)
        self.pl.jump_by(300)
        self.poll("PLAYING", 401)
        self.assertGreaterEqual(self.place()[0], 400)
        self.poll("PAUSED_PLAYBACK", 401)
        self.pl.seek(1000)
        self.poll("PAUSED_PLAYBACK", 1000)
        self.assertEqual(self.place(), (1000, 0))

    def test_nothing_is_kept_in_private(self):
        profiles.keep("incognito", True, "main")
        self.pl.play_episode(self.number)
        for at in (10, 50, 90):
            self.later()
            self.poll("PLAYING", at)
        self.poll("PAUSED_PLAYBACK", 90)
        self.assertIsNone(self.place())

    def test_it_was_heard_until_private_began(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 77)
        self.pl.set_incognito(True)
        self.later()
        self.poll("PLAYING", 200)
        self.poll("PAUSED_PLAYBACK", 200)
        self.assertEqual(self.place(), (77, 0))

    # ── its outline (server/episodewave.py) ──

    def long_ago(self):
        if self.pl._outline_from:
            self.pl._outline_from = self.pl._outline_from[0], time.monotonic() - 31

    def test_an_outline_is_asked_for_after_a_while(self):
        for outside, private, wanted in ((False, False, True), (True, False, False), (False, True, False)):
            profiles.keep("incognito", private, "main")
            self.pl = self.a_player()
            self.pl.outside = outside
            with mock.patch.object(player.episodewave, "want") as want:
                self.pl.play_episode(self.number)
                self.poll("PLAYING", 1)
                self.poll("PLAYING", 2)
                want.assert_not_called()
                self.long_ago()
                self.poll("PAUSED_PLAYBACK", 2)
                self.poll("PLAYING", 3)
                want.assert_not_called()  # a pause does not count
                self.long_ago()
                want.side_effect = sqlite3.OperationalError("disk")  # and the music goes on
                self.poll("PLAYING", 32)
                self.assertEqual(want.call_args_list, [mock.call(self.number, "main")] if wanted else [])
            track = self.pl.state()["track"]
            self.assertEqual((track["waveform"], track["meters"], track["meters_coming"]), (False, False, wanted))

    def test_the_state_tells_who_has_marks_that_they_changed(self):
        """Sent by /api/events at the next look: nothing to the one who has none."""
        robin = profiles.add("Robin")
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 1)

        def state(who):
            with profiles.use(who):
                return self.pl.state()

        before = {who: state(who) for who in ("main", robin)}
        self.assertEqual([s["track"]["marks_turn"] for s in before.values()], [0, 0])
        podcastmarks.change({"id": "a" * 32, "episode": self.number, "position": 5})
        self.assertNotEqual(events._still(state("main")), events._still(before["main"]))
        self.assertEqual(events._still(state(robin)), events._still(before[robin]))

    def test_the_day_somebody_listened(self):
        """Half a minute without a pause, at home and away, never in private. At home its podcast is also tried again (server/episodeahead.py)."""
        for outside, private, heard, again in ((False, True, 0, 0), (True, False, 1, 0), (False, False, 1, 1)):
            with self.subTest(outside=outside, private=private):
                with database.lock():
                    database.conn().execute("DELETE FROM u.podcast_heard /* every profile */")
                profiles.keep("incognito", private, "main")
                self.pl = self.a_player()
                self.pl.outside = outside
                with (
                    mock.patch.object(player.episodewave, "want"),
                    mock.patch.object(player.episodeahead, "played") as played,
                    mock.patch.object(player.episodewave, "saw") as saw,
                ):
                    self.pl.play_episode(self.number)
                    self.poll("PLAYING", 1)
                    self.assertEqual(self.heard(), [])
                    with mock.patch.object(player, "_zones", {self.dev.udn: self.pl}):
                        self.assertTrue(player.in_use())
                        self.assertEqual(player.heard_openly(self.number), not outside and not private)
                    for at in (32, 33, 34):
                        self.long_ago()
                        self.poll("PLAYING", at)
                    self.assertEqual(self.heard(), [{"profile": "main", "podcast": 1, "day": podcasts.day(time.time())}] * heard)
                    self.assertEqual(played.call_args_list, [mock.call(self.number)] * again, "once")
                    self.assertEqual(saw.call_args_list, [mock.call(self.number)] * heard, "what its file is, for all who follow it")

    def heard(self):
        return database.query("SELECT * FROM u.podcast_heard /* every profile */")

    # ── heard elsewhere meanwhile ──

    def elsewhere(self, position, played=0, ago=0.0):
        """Somewhere else this person got there, so long ago: told by a client, or in another room."""
        time.sleep(0.01)  # later than what was kept just now
        with database.lock():
            database.conn().execute("INSERT OR REPLACE INTO u.podcast_places (profile, episode, position, played, changed) VALUES ('main', 1, ?, ?, ?)",
                                    (position, played, time.time() - ago))  # fmt: skip
            database.conn().commit()
        time.sleep(0.01)

    def paused_at(self, position):
        self.pl.play_episode(self.number, from_start=True)
        self.poll("PLAYING", position)
        self.poll("PAUSED_PLAYBACK", position)
        self.assertEqual(self.place(), (position, 0))

    def test_play_after_a_pause_goes_on_where_somebody_got_elsewhere(self):
        self.paused_at(1200)
        self.elsewhere(3000)
        self.later()
        self.poll("PAUSED_PLAYBACK", 1200)
        self.assertEqual(self.place(), (3000, 0))
        self.pl.resume()
        self.poll("PLAYING", 0)
        self.until(lambda: self.sought)
        self.assertEqual(self.sought, ["0:49:55"])
        self.until(lambda: self.place() == (2995, 0))

    def test_play_after_a_pause_with_nothing_new_is_a_plain_play(self):
        self.paused_at(1200)
        starts = self.dev.calls.count("SetAVTransportURI")
        self.pl.resume()
        self.poll("PLAYING", 1201)
        self.assertEqual((self.dev.calls.count("SetAVTransportURI"), self.sought, self.pl._goes_on), (starts, [], None))

    def test_played_elsewhere_and_heard_on_here(self):
        self.paused_at(1200)
        self.elsewhere(0, 1)
        self.pl.resume()
        self.later()
        self.poll("PLAYING", 1240)
        self.assertEqual((self.sought, self.place()), ([], (1240, 0)))

    def test_a_device_that_slept_meanwhile(self):
        for there, begins in ((3000, 2995), (None, 1200)):
            self.pl = self.a_player()
            self.paused_at(1200)
            with self.pl.lock:
                self.pl._slept = (self.pl.queue[0].entry, 1200)
                self.pl.position = 0
            if there:
                self.elsewhere(there)
            with mock.patch.object(self.pl, "_wake_for", lambda number: True):
                self.pl.resume()
            self.assertEqual(self.pl._goes_on[1], begins)
            self.pl._started += 1  # its thread ends

    def test_another_person_goes_on_where_the_one_it_played_for_got(self):
        robin = profiles.add("Robin")
        for slept in (True, False):
            self.pl = self.a_player()
            self.put(0)
            self.paused_at(1200)
            with self.pl.lock:
                if slept:
                    self.pl._slept, self.pl.position = (self.pl.queue[0].entry, 1200), 0
            self.elsewhere(3000)
            with mock.patch.object(self.pl, "_wake_for", lambda number, slept=slept: slept), mock.patch.object(profiles, "current", lambda: robin):
                self.pl.resume()
            self.assertEqual(self.pl._goes_on[1], 2995)
            self.pl._started += 1

    def test_a_refused_play_changes_nothing(self):
        robin = profiles.add("Robin")
        self.paused_at(1200)
        self.elsewhere(3000)
        self.pl._paused_at = time.time() - player.PAUSE_ENDS_LISTEN - 1
        with mock.patch.object(self.dev, "call", side_effect=UpnpError("no answer")), mock.patch.object(profiles, "current", lambda: robin):
            self.assertRaises(UpnpError, self.pl.resume)
        self.assertEqual(([e.by for e in self.pl.queue], self.place(), self.place(robin)), (["main"], (3000, 0), None))
        self.pl.resume()
        self.assertEqual(self.pl._goes_on[1], 2995, "asked once more, it goes on there")
        self.pl._started += 1

    def test_moved_while_it_was_paused_after_the_server_started(self):
        self.paused_at(1200)
        queue, index = self.pl.queue, self.pl.index
        self.pl = self.a_player()
        self.pl.queue, self.pl.index = queue, index
        self.poll("PAUSED_PLAYBACK", 1200)
        self.pl.seek(2500)
        self.poll("PAUSED_PLAYBACK", 2500)
        starts = self.dev.calls.count("SetAVTransportURI")
        self.pl.resume()
        self.assertEqual((self.dev.calls.count("SetAVTransportURI"), self.pl._goes_on), (starts, None))
        self.elsewhere(3000)
        self.poll("PAUSED_PLAYBACK", 2500)
        self.pl.resume()
        self.assertEqual(self.pl._goes_on[1], 2995, "said since the start")
        self.pl._started += 1

    def test_played_by_hand_stays_over_a_start_and_a_pause(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 1000)
        podcasts.mark(self.number, True)
        queue, index = self.pl.queue, self.pl.index
        self.pl = self.a_player()
        self.pl.queue, self.pl.index = queue, index
        for state, at in (("PLAYING", 1100), ("PLAYING", 1105), ("PAUSED_PLAYBACK", 1105)):
            self.poll(state, at)
        self.assertEqual(self.place(), (0, 1))

    def test_what_a_silent_device_said_long_ago_is_not_the_last_word(self):
        for name in ("play", "keep_places", "_gone"):
            leaves = {"play": lambda: self.pl.play_tracks([1]), "keep_places": player.keep_places}.get(name) or (lambda name=name: getattr(self.pl, name)())
            self.put(0)
            self.pl = self.a_player()
            player._zones[self.dev.udn] = self.pl
            self.pl.play_episode(self.number, from_start=True)
            self.poll("PLAYING", 1000)
            self.elsewhere(3000)
            leaves()
            self.assertEqual(self.place(), (3000, 0), name)

    def test_a_page_that_went_silent(self):
        dev = browser.register("clientclient1", "x")
        self.addCleanup(renderers._devices.pop, dev.udn, None)
        self.pl = player.Player(poll=False, udn=dev.udn)
        self.pl.device = dev
        dev.sync("tab", {}, claim=True)
        self.pl.play_episode(self.number, from_start=True)
        dev.sync("tab", {"cmd": dev.cmd, "uri": dev.uri, "state": "PLAYING", "position": 1000, "duration": LENGTH})
        self.pl.poll_once()
        real, start, off = time.time, time.time(), [0]
        with mock.patch.object(time, "time", lambda: real() + off[0]):
            for off[0] in range(5, 100, 5):
                self.pl.poll_once()
            changed = database.query("SELECT changed FROM u.podcast_places WHERE profile = 'main'")[0]["changed"]
            self.assertLess(changed, start + 1, "when it said so, not when it was written")
            self.elsewhere(1050, ago=45)
            for off[0] in range(100, 300, 5):
                self.pl.poll_once()
        self.assertEqual(self.place(), (1050, 0))

    def test_a_clock_that_was_set_back(self):
        self.elsewhere(3000, ago=-7200)
        self.assertTrue(podcasts.keep_place(self.number, "main", 50, LENGTH, 0))
        self.assertEqual(self.place(), (50, 0))

    def test_numbers_that_are_none(self):
        for position, duration in ((float("nan"), 10), (5, float("inf"))):
            self.assertFalse(podcasts.keep_place(self.number, "main", position, duration, 0))
        self.assertIsNone(self.place())

    def test_a_length_the_feed_did_not_say(self):
        said = podcasts.episode(self.number)["duration"]
        podcasts.keep_place(self.number, "main", 5, 1234.6, 0)
        self.assertEqual(podcasts.episode(self.number)["duration"], said or 1234)
        database.conn().execute("UPDATE u.podcast_episodes SET duration = 0")
        podcasts.keep_place(self.number, "main", 6, 1234.6, 0)
        self.assertEqual(podcasts.episode(self.number)["duration"], 1234)

    def hears(self, seconds):
        """So much time has gone by since the last look."""
        for name in ("_started_at", "_spot_kept", "_led_at"):
            setattr(self.pl, name, getattr(self.pl, name) - seconds)

    def refuses(self, times):
        real, left = self.dev.call, [times]

        def call(service_type, action, **args):
            if action == "Seek" and left[0]:
                left[0] -= 1
                raise UpnpError("not now")
            return real(service_type, action, **args)

        self.dev.call = call
        return left

    def test_one_that_refuses_to_go_there_is_sent_again(self):
        self.put(1800)
        left = self.refuses(1)
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 0)
        self.until(lambda: not left[0] and not self.pl._goes_on)
        self.hears(40)
        self.poll("PLAYING", 40)
        self.assertEqual(self.place(), (1800, 0))
        self.until(lambda: self.sought == ["0:29:55"])

    def test_one_that_never_goes_there_keeps_its_place_until_somebody_moves_it(self):
        self.put(1800)
        left = self.refuses(99)
        self.pl.play_episode(self.number)
        for at in range(0, 300, 40):
            self.poll("PLAYING", at)
            self.until(lambda: not self.pl._goes_on)
            self.hears(40)
        self.poll("PAUSED_PLAYBACK", 300)
        self.assertEqual((self.place(), 99 - left[0]), ((1800, 0), 1 + player.LED_MOST))
        left[0] = 0
        self.pl.seek(60)
        self.hears(40)
        self.poll("PLAYING", 61)
        self.assertEqual(self.place(), (61, 0))

    def test_taken_elsewhere_or_asleep_before_it_got_there(self):
        for way in ("elsewhere", "asleep"):
            self.put(1800)
            self.pl = self.a_player()
            left = self.refuses(1)
            self.pl.play_episode(self.number)
            self.poll("PLAYING", 8)
            self.until(lambda left=left: not left[0] and not self.pl._goes_on)
            self.poll("PLAYING", 9)
            if way == "elsewhere":
                there = self.a_player()
                there._take_over(self.pl._hand_over())
                self.assertEqual(self.pl._leads_to, 0, "over here")
                self.pl = there
            else:
                self.pl._slept = (self.pl.queue[0].entry, self.pl.goes_on_from())
                self.pl.standby, self.pl.transport = False, "STOPPED"
                self.pl.resume()
            self.assertEqual(self.pl._leads_to, 1795, way)
            self.pl._started += 1  # its thread ends

    def test_two_seeks_at_once_leave_the_wait_for_the_next(self):
        """Each says that no look sends it back meanwhile. The last one that ends must not say so for good."""
        real, gates = self.dev.call, {600: threading.Event(), 900: threading.Event()}
        there = {at: threading.Event() for at in gates}

        def call(service_type, action, **args):
            if action == "Seek":
                h, m, s = args["Target"].split(":")
                at = int(h) * 3600 + int(m) * 60 + int(s)
                there[at].set()
                gates[at].wait(5)
            return real(service_type, action, **args)

        self.pl.play_episode(self.number)
        self.poll("PLAYING", 100)
        self.dev.call = call
        both = [threading.Thread(target=self.pl._seek_to, args=(at,)) for at in gates]
        for thread, at in zip(both, gates, strict=True):
            thread.start()
            there[at].wait(5)
        for thread, at in zip(both, gates, strict=True):
            gates[at].set()
            thread.join(5)
        self.assertLessEqual(self.pl._led_at, time.time())

    def test_a_tap_is_the_last_word_while_the_device_is_told(self):
        self.put(1800)
        left = self.refuses(1)
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 0)
        self.until(lambda: not left[0] and not self.pl._goes_on)
        self.hears(40)
        real = self.dev.call

        def call(service_type, action, **args):
            if action == "Seek":
                self.poll("PLAYING", 12)
                self.assertIsNone(self.pl._goes_on)
            return real(service_type, action, **args)

        self.dev.call = call
        self.pl.seek(60)
        self.assertEqual((self.sought, self.pl._leads_to), (["0:01:00"], 0))
        self.assertEqual(self.place()[0], 60)

    def test_paused_before_it_began(self):
        self.put(1800)
        self.pl.play_episode(self.number)
        self.poll("TRANSITIONING", 0)
        self.pl._goes_on[0] = -1  # it waited for long, and gave up
        self.until(lambda: not self.pl._goes_on)
        self.poll("PAUSED_PLAYBACK", 0)
        self.hears(60)
        self.poll("PLAYING", 1)
        self.assertEqual(self.place(), (1800, 0))
        self.until(lambda: self.sought == ["0:29:55"])

    def test_from_the_start_also_when_a_pause_holds_it(self):
        self.put(1800)
        for at, first in ((None, 1795), (0.0, None)):
            self.pl.queue = player._entries([self.number])
            self.pl._stand_ready(0, at)
            self.pl.resume()
            self.until(self.answered)
            self.assertEqual(self.pl._goes_on and self.pl._goes_on[1], first)
            self.pl._goes_on = None

    def test_a_full_disk_does_not_stop_the_music(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 100)
        with mock.patch.object(podcasts, "keep_place", side_effect=sqlite3.OperationalError("disk is full")):
            self.pl.play_tracks([1])
        self.assertEqual(self.pl.state()["track"]["id"], 1)

    # ── whose it is ──

    def test_who_goes_on_with_what_another_one_stopped(self):
        other = profiles.add("Bo", None)
        self.put(1800)
        self.pl.queue, self.pl.index, self.pl.transport = player._entries([self.number]), 0, "STOPPED"
        with profiles.use(other):
            self.pl.resume()
        self.until(self.answered)
        here = self.pl.queue[0]
        self.assertEqual((self.pl._goes_on[1], here.by, here.ear), (1795, "main", other), "who does not follow it leaves nothing")
        self.pl.transport = "STOPPED"
        self.pl.resume()
        self.assertEqual((here.by, here.ear), ("main", ""))

    def test_only_who_follows_it_plays_it_and_has_a_place(self):
        other = profiles.add("Bo", None)
        with profiles.use(other), self.assertRaises(podcasts.NotHere):
            self.pl.play_episode(self.number)
        self.assertFalse(podcasts.keep_place(self.number, other, 50, 100, 0))
        self.assertIsNone(self.place(other))
        podcasts.remove(1)
        self.assertFalse(podcasts.keep_place(self.number, "main", 50, 100, 0))

    def test_the_request(self):
        with mock.patch.object(player, "zone_for", lambda *a, **k: self.pl):

            def said(**body):
                return self.ask(self.home, "POST", "/api/player/play", json.dumps(body), X_Wax_Client="c1", Content_Type="application/json")[0]

            self.assertEqual(said(episode=self.number), 200)
            for wrong in (self.number + 1, 1, True, "1", None, 1.5):
                self.assertEqual(said(episode=wrong), 404, wrong)

    # ── a restart ──

    def test_a_saved_queue(self):
        kept = self.root / "queue.json"
        self.pl = self.a_player(queue_file=kept)
        self.pl.play_tracks([1])
        self.pl.queue += player._entries([self.number])
        self.pl.version += 1
        self.pl._save_queue()
        self.assertEqual([e.track for e in self.a_player(queue_file=kept).queue], [1, self.number])
        again = self.a_player(queue_file=kept)
        again.queue[1].kind = "audio/mp4"
        again.version += 1
        again._save_queue()
        podcastrelay._known.clear()
        self.assertIn(".m4a?e=", self.a_player(queue_file=kept)._item(1)[0], "the address that a device has")
        with mock.patch.object(podcasts, "is_one", lambda n: False):  # as an older server reads it
            paths = json.loads(kept.read_text())["paths"]
            self.assertEqual(list(database.track_ids_by_path(paths, since=1.0).values()), [1])
        database.conn().execute("DELETE FROM u.podcast_episodes")
        self.assertEqual([e.track for e in self.a_player(queue_file=kept).queue], [1])

    def started(self, *tracks, index=0):
        """A queue as it was kept, and the server just started: it stands at the episode, whose place is 298."""
        kept = self.root / "queue.json"
        self.pl = self.a_player(queue_file=kept)
        self.pl.queue, self.pl.index = player._entries(list(tracks) or [self.number]), index
        for e in self.pl.queue:
            e.kind = "audio/mpeg" if podcasts.is_one(e.track) else ""
        self.pl.version += 1
        self.pl._save_queue()
        self.put(298)
        self.pl = self.a_player(queue_file=kept)
        self.dev.uri, self.dev.transport, self.dev.rel = "", "STOPPED", 0
        self.dev.calls.clear()
        self.sought.clear()

    def did(self):
        return [c[1] if isinstance(c, tuple) else c for c in self.dev.calls if (c[1] if isinstance(c, tuple) else c) in ("SetAVTransportURI", "Play", "Seek")]

    def test_its_place_is_shown_before_play(self):
        """The server starts, and the device has nothing of ours: where it goes on is shown, five seconds before its place as always."""
        self.started()
        self.assertEqual(self.pl.state()["position"], 293)
        self.dev.uri = self.pl._item(0)[0]
        self.assertEqual(self.poll("PAUSED_PLAYBACK", 0)["position"], 0, "Play alone goes on from there")
        for transport, ours in (("STOPPED", True), ("NO_MEDIA_PRESENT", False), ("STOPPED", False)):
            self.dev.uri = self.pl._item(0)[0] if ours else ""
            self.assertEqual(self.poll(transport, 0)["position"], 293, transport)
        self.assertEqual(self.pl.position, 0, "only shown")
        self.put(1200)  # listened to elsewhere meanwhile
        self.assertEqual(self.pl.state()["position"], 1195)
        with mock.patch.dict(player._zones, {self.dev.udn: self.pl}):
            player.keep_places()
        self.assertEqual(self.place(), (1200, 0))
        self.pl.resume()
        self.until(self.answered)
        self.poll("PLAYING", 1)
        self.until(lambda: self.sought)
        self.assertEqual(self.sought, [player.hms(1195)], "Play goes where it is now, not where it was at the start")

    def test_its_place_is_shown_while_the_device_sleeps(self):
        """It has forgotten our episode, and still says that it is paused in it, some with a position: Play wakes it, and goes to the place."""
        real = player.streammagic.zone
        for says in (0, 310):
            self.started()
            self.dev.uri = self.pl._item(0)[0]
            with mock.patch.object(player.streammagic, "zone", lambda dev: {**real(dev), "standby": True}):
                self.assertEqual(self.poll("PAUSED_PLAYBACK", says)["position"], 293)
            self.assertTrue(self.pl.standby)
            self.assertEqual(self.poll("PAUSED_PLAYBACK", says)["position"], 293, "just awake")

    def test_the_device_knows_better_than_what_is_shown(self):
        for transport in ("PLAYING", "PAUSED_PLAYBACK"):
            self.started()
            self.dev.uri = self.pl._item(0)[0]
            self.assertEqual(self.poll(transport, 320)["position"], 320)
            self.assertEqual(self.poll("PAUSED_PLAYBACK", 0)["position"], 0, "its beginning, since")
        self.started(self.number, 1)  # it went on by itself, and was paused there
        self.dev.uri = self.pl._item(1)[0]
        s = self.poll("PAUSED_PLAYBACK", 50, 200)
        self.assertEqual((s["index"], s["position"]), (1, 50))

    def test_what_is_shown_changes_no_command(self):
        self.started(1, self.number, index=1)
        self.poll("STOPPED", 0)
        self.pl.previous()
        self.assertEqual((self.pl.index, self.did()), (0, ["SetAVTransportURI", "Play"]), "Back: the song before, not the beginning of what never began")
        self.started()
        self.dev.uri = "http://radio.example/live"
        s = self.poll("PAUSED_PLAYBACK", 77)
        self.assertEqual((s["external"], s["position"]), (True, 77))
        self.pl.resume()
        self.assertEqual(self.did(), ["Play"], "Play is for the other source that it has on")

    def test_a_song_and_a_queue_at_its_end_show_their_beginning(self):
        self.started(1)
        self.assertEqual(self.pl.state()["position"], 0)
        self.started()
        self.pl.ended = True
        self.assertEqual(self.pl.state()["position"], 0)

    def test_played_by_hand_also_after_a_restart(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 100)
        podcasts.mark(self.number, True)
        was, self.pl = self.pl, self.a_player()
        self.pl.queue, self.pl.index = was.queue, 0
        self.poll("PLAYING", 140)
        self.poll("PAUSED_PLAYBACK", 141)
        self.assertEqual(self.place(), (0, 1))

    def test_a_page_goes_on_after_a_restart(self):
        """It began long ago, and its place was kept a moment ago."""
        for state, after in (("TRANSITIONING", [self.number]), ("ENDED", [self.number, 1])):
            self.put(900)
            dev = browser.BrowserDevice("browser:abcdefgh", "Browser")
            pl = player.Player(poll=False, udn=dev.udn)
            pl.queue, pl.index, pl._kept_at = player._entries(after), 0, time.time() - 2500
            pl.device = dev
            uri = pl._item(0)[0]
            report = {"uri": uri, "state": state, "position": 900, "duration": LENGTH, "seq": 1}
            with (
                mock.patch.object(podcasts, "heard_at", lambda *a: time.time() - 20),
                mock.patch.object(browser, "counters", lambda r: True),
                mock.patch.object(dev, "call", return_value={}),
                mock.patch.object(dev, "take_word", return_value=True) as word,
            ):
                self.assertTrue(pl.goes_on(dev, "tab", report), state)
            self.assertTrue(word.call_args.args[3], "it sounds again")
            self.assertEqual(self.place(), (0, 1) if state == "ENDED" else (900, 0))
            self.assertEqual((pl.index, pl.error), (int(state == "ENDED"), ""))

    def test_a_page_that_says_the_end_of_an_episode_that_was_over(self):
        dev = browser.BrowserDevice("browser:abcdefgh", "Browser")
        pl = player.Player(poll=False, udn=dev.udn)
        pl.queue, pl.index, pl._kept_at, pl.device, pl.ended = player._entries([self.number]), 0, time.time(), dev, True
        report = {"uri": pl._item(0)[0], "state": "ENDED", "position": 900, "duration": LENGTH}
        with mock.patch.object(browser, "counters", lambda r: True), mock.patch.object(dev, "call", return_value={}):
            self.assertFalse(pl.goes_on(dev, "tab", report), "nothing goes on, and nothing goes wrong")

    def test_a_browser_that_comes_back_goes_on_at_the_place(self):
        """Its device was forgotten meanwhile, the player is still here: what was heard last counts, not what was kept last."""
        page = {"uri": "", "state": "STOPPED", "position": 0, "duration": LENGTH, "cmd": 0}
        dev = browser.BrowserDevice("abcdefgh12345678", "Browser")
        dev.sync("tab", page)
        self.pl = pl = player.Player(poll=False, udn=dev.udn)
        pl.device = dev
        self.put(600)
        pl.play_episode(self.number, from_start=True)
        for at in (100, 1800):
            d = dev.sync("tab", {**page, "uri": dev.uri, "cmd": dev.cmd, "state": "PLAYING", "position": at})
            pl._poll()
        self.assertEqual(self.place(), (600, 0), "kept now and then only")
        pl.device = dev = browser.BrowserDevice("abcdefgh12345678", "Browser")
        dev.sync("tab", page)
        with mock.patch.object(pl, "_seek_once_playing") as to:
            pl.resume()
        d = dev.sync("tab", page)
        self.assertEqual((d["want"], str(self.number) in d["uri"]), ("PLAYING", True))
        self.assertEqual({c.args[0] for c in to.call_args_list}, {1795.0})

    def test_the_volume_is_the_listeners_own(self):
        for key in ("A", None):  # None: the server has just started
            with mock.patch.object(self.pl.lev, "on", lambda: True), mock.patch.object(self.pl.lev, "_apply") as apply:
                self.pl.lev.album_key, self.pl.lev.gain = key, -6.0
                self.pl.play_episode(self.number)
            apply.assert_called_once_with(0.0, None)

    # ── the switch in Settings > Experimental ──

    def switch(self, on):
        player._zones[self.dev.udn] = self.pl
        status, _, body = self.ask(self.home, "POST", "/api/settings/podcasts", json.dumps({"on": on}), Content_Type="application/json")
        self.assertEqual((status, json.loads(body)), (200, {"on": on, "off": ""}))

    def says(self, path, body=None):
        if body is None:
            return self.ask(self.home, "GET", path)
        return self.ask(self.home, "POST", path, json.dumps(body), Content_Type="application/json")

    def test_off_at_first_also_where_podcasts_are_followed(self):
        renderers.save_settings(podcasts=None)
        self.server.asked.clear()
        for path in ("/api/podcasts", "/api/podcasts/1", f"/api/podcasts/episodes/{self.number}"):
            self.assertEqual(self.says(path)[0], 404, path)
        for path, body in (
            ("look", {"link": "https://files.example/feed"}), ("add", {"found": "x"}), ("check", {}), ("1/remove", {}), ("1/restore", {}),
            (f"episodes/{self.number}", {"played": True}),
        ):  # fmt: skip
            self.assertEqual(self.says(f"/api/podcasts/{path}", body)[0], 404, path)
        for path in (self.media, f"/api/files/{self.number}"):
            self.assertEqual(self.says(path)[0], 404, path)
        with self.assertRaises(podcasts.NotHere):
            self.pl.play_episode(self.number)
        self.assertEqual(self.server.asked, [], "nobody is asked anything")
        self.assertFalse(json.loads(self.says("/api/status")[2])["podcasts"])
        self.assertNotIn("podcasts", json.loads(self.says("/api/hello")[2])["can"])
        self.switch(True)
        self.assertEqual(json.loads(self.says("/api/podcasts")[2])["podcasts"][0]["id"], 1, "nothing was lost")
        self.assertTrue(json.loads(self.says("/api/status")[2])["podcasts"])
        self.assertIn("podcasts", json.loads(self.says("/api/hello")[2])["can"])

    def test_no_podcast_is_looked_at_while_they_are_off(self):
        looked, passes = [], []

        def wait(_):
            passes.append(1)
            if len(passes) > 3:
                raise SystemExit

        with (
            mock.patch.object(podcasts, "due_step", lambda: looked.append(1)),
            mock.patch.object(podcasts, "picture_step", lambda: False),
            mock.patch.object(podcasts, "_wake", mock.Mock(wait=wait)),
            mock.patch.object(podcasts.threading, "Thread") as thread,
        ):
            podcasts.start_background()
            for on, online, times in ((False, True, 0), (True, False, 0), (True, True, 3)):
                renderers.save_settings(podcasts=on)
                passes.clear()
                with mock.patch.object(config, "METADATA_ONLINE", online), self.assertRaises(SystemExit):
                    thread.call_args.kwargs["target"]()
                self.assertEqual(len(looked), times, (on, online))

    def test_turned_off_while_one_plays(self):
        self.pl.play_episode(self.number)
        self.poll("PLAYING", 0)
        self.poll("PLAYING", 700)
        self.switch(False)
        self.assertEqual([c for c in self.dev.calls if c in ("Play", "Pause", "Stop")][-1], "Stop")
        self.assertEqual((self.pl.queue, self.pl.index), ([], -1))
        self.assertEqual(self.place()[0], 700)
        said = len(self.dev.calls)
        self.poll("STOPPED", 0)
        self.assertNotIn("Play", str(self.dev.calls[said:]), "no try after another")
        self.switch(True)
        self.pl.play_episode(self.number)
        self.assertEqual(self.pl._leads_to, 695)

    def test_turned_off_while_music_plays_and_one_waits(self):
        self.pl.play_tracks([1, 2])
        self.pl.queue[1:1] = player._entries([self.number])
        self.poll("PLAYING", 20, 200)
        self.dev.calls.clear()
        self.switch(False)
        self.assertEqual(([e.track for e in self.pl.queue], self.pl.index), ([1, 2], 0))
        self.assertNotIn("Stop", str(self.dev.calls), "the music goes on")

    def test_turned_off_while_one_plays_before_music(self):
        self.pl.play_tracks([1, 2])
        self.pl.queue[1:1] = player._entries([self.number])
        self.pl._play_at(1)
        self.until(self.answered)
        self.poll("PLAYING", 30)
        self.dev.calls.clear()
        self.switch(False)
        self.assertEqual(([e.track for e in self.pl.queue], self.pl.index), ([1, 2], 1))
        self.assertNotIn("SetAVTransportURI", str(self.dev.calls), "nothing begins by itself")

    def test_turned_off_while_the_device_wakes_up_or_the_queue_moves(self):
        real = self.pl._wake_for

        def wake(number):
            real(number)
            with self.pl._numbers:
                self.pl._held = self.pl._commands  # Pause was pressed: it would only stand ready
            renderers.save_settings(podcasts=False)

        with mock.patch.object(self.pl, "_wake_for", wake), self.assertRaises(UpnpError):
            self.pl.play_episode(self.number)
        self.assertEqual(self.pl.queue, [])
        self.dev.calls.clear()
        self.pl._take_over({"queue": player._entries([1, self.number, 2]), "index": 1, "cursor": None, "at": 700.0, "mode": "play"})
        self.assertEqual(([e.track for e in self.pl.queue], self.pl.index), ([1, 2], 1))
        self.assertNotIn("Play", self.dev.calls)

    def test_turned_off_during_a_calibration(self):
        """What played before it comes back, or nothing: never another track."""
        for at, back in ((0, None), (1, 1)):
            renderers.save_settings(podcasts=True)
            self.pl.queue, self.pl.index = player._entries([self.number, 1, 2]), at
            self.pl.transport, self.pl.external = "PLAYING", False
            saved = calibrate._saved_state(self.pl)
            self.switch(False)
            self.dev.calls.clear()
            calibrate._restore(calibrate.Restore(self.pl, saved))
            self.assertEqual("Play" in self.dev.calls, back is not None)
            if back:
                self.assertEqual(self.pl.queue[self.pl.index].track, back)

    def test_a_saved_queue_while_they_are_off(self):
        saved = self.root / "queue.json"
        first = self.a_player(queue_file=saved)
        first.queue, first.index, first.version = player._entries([1, self.number, 2]), 0, 1
        first._save_queue()
        renderers.save_settings(podcasts=False)
        self.assertEqual([e.track for e in self.a_player(queue_file=saved).queue], [1, 2])

    def test_a_stream_ends_when_they_are_turned_off(self):
        f = podcastrelay.file(self.number, podcasts.address(self.number, mine=False))
        with podcastrelay.Reader(f, 0, f.size - 1) as reader:
            pieces = reader.pieces()
            self.assertTrue(next(pieces))
            self.switch(False)
            self.assertEqual(list(pieces), [])
            self.assertFalse(reader.holds, "its place at the publisher is free")
