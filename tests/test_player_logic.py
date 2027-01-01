"""Player decisions against a scripted renderer (no network, no audio files): stop on the device, end of track,
duration reset, a renderer found again at a new address, a damaged queue file."""

import http.server
import json
import sqlite3
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from unittest import mock

from server import config, database, player, renderers, streammagic
from server.handler import Handler
from server.upnp import ssdp
from server.upnp.device import AVT, RC, Device, Service, UpnpError


class ScriptedRenderer(Device):
    """Answers GetTransportInfo / GetPositionInfo from its fields and records every action."""

    def __init__(self, udn="uuid:scripted", host="10.0.0.20"):
        svc = {t: Service(t, f"http://{host}/ctl", f"http://{host}/evt") for t in (AVT, RC)}
        super().__init__(f"http://{host}:8050/desc.xml", udn, "Scripted", "Test", "Renderer", "", svc)
        self.transport, self.uri, self.rel, self.dur = "STOPPED", "", 0, 0
        self.calls: list[str] = []
        self.level = 30

    def call(self, service_type, action, **args):
        self.calls.append(action)
        if action == "SetAVTransportURI":
            self.uri, self.rel, self.dur = args["CurrentURI"], 0, 0  # a new track: its length is not known yet
        elif action == "Play":
            self.transport = "PLAYING"
        elif action == "Stop":
            self.transport = "STOPPED"
        if action == "GetTransportInfo":
            return {"CurrentTransportState": self.transport}
        if action == "GetPositionInfo":
            return {
                "TrackURI": self.uri,
                "RelTime": f"0:{self.rel // 60:02d}:{self.rel % 60:02d}",
                "TrackDuration": f"0:{self.dur // 60:02d}:{self.dur % 60:02d}",
            }
        if action == "GetVolume":
            return {"CurrentVolume": str(self.level)}
        return {}


class QueueingRenderer(ScriptedRenderer):
    """Like the Evo: every SetNextAVTransportURI adds to its own queue (it does not replace the next one), it goes on
    by itself through that queue, and GetMediaInfo tells the last next it was given."""

    def __init__(self, udn="uuid:queueing"):
        super().__init__(udn=udn)
        self.own: list[str] = []
        self.next_uri = ""

    def call(self, service_type, action, **args):
        if action == "SetAVTransportURI":
            self.own, self.next_uri = [args["CurrentURI"]], ""
        elif action == "SetNextAVTransportURI":
            self.own.insert(self.own.index(self.uri) + 1 if self.uri in self.own else len(self.own), args["NextURI"])
            self.next_uri = args["NextURI"]
        elif action == "GetMediaInfo":
            return {"NextURI": self.next_uri}
        return super().call(service_type, action, **args)

    def track_ends(self):
        """The current track ends: on to the next of its own queue, or stopped."""
        i = self.own.index(self.uri)
        if i + 1 < len(self.own):
            self.uri, self.rel = self.own[i + 1], 1
        else:
            self.transport = "STOPPED"


class PlayerLogicTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE = "127.0.0.1", root / "settings.json"
        player.POLL_SECONDS = 3600  # the tests drive the polls
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2, 3):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()

    @classmethod
    def tearDownClass(cls):
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS = cls.saved
        cls.tmp.cleanup()

    def setUp(self):
        self.dev = ScriptedRenderer()
        streammagic._known[self.dev.udn] = False  # the scripted renderer has no StreamMagic API
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}  # no SetNext: the server advances
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)
        self.pl.play_tracks([1, 2, 3], 0)

    def tearDown(self):
        with renderers._lock:
            renderers._devices.pop(self.dev.udn, None)

    def poll(self, transport, rel, dur=200):
        self.dev.transport, self.dev.rel, self.dev.dur = transport, rel, dur
        self.pl._poll()
        return self.pl.state()

    def test_end_of_track_moves_on(self):
        self.poll("PLAYING", 197)
        s = self.poll("STOPPED", 0)
        self.assertEqual(s["index"], 1)  # the renderer finished Song 1: Song 2 started
        self.assertEqual(self.dev.transport, "PLAYING")

    def refuse(self, *actions):
        """The device refuses these actions from now on. Returns its real `call`."""
        real = self.dev.call

        def call(service_type, action, **args):
            if action in actions:
                raise UpnpError(f"{action} refused")
            return real(service_type, action, **args)

        self.dev.call = call
        return real

    def queue_now(self):
        return [e.entry for e in self.pl.queue], self.pl.index, self.pl._original, self.pl.history_cursor

    def test_a_refused_command_leaves_the_queue_as_it_was(self):
        self.poll("PLAYING", 100)
        listen = {"id": 7, "track_id": 3, "outcome": "stopped", "position": 50, "duration": 200}
        commands = {
            "another album": lambda: self.pl.play_tracks([3, 2]),
            "back into the history": self.pl.previous,
            "play from the history": lambda: self.pl.play_history(7),
        }
        for shuffled in (False, True):
            self.pl.set_shuffle(shuffled)
            self.poll("PLAYING", 2)  # at the start of the first track: Back goes into the history
            before, playing = self.queue_now(), self.dev.uri
            for name, command in commands.items():
                for action in ("SetAVTransportURI", "Play"):
                    with self.subTest(name, action=action, shuffled=shuffled), mock.patch.object(player.history, "get", return_value=listen):
                        version, real = self.pl.version, self.refuse(action)
                        with mock.patch.object(player.history, "previous_playable", return_value=listen), self.assertRaises(UpnpError):
                            command()
                        self.dev.call = real
                        self.dev.uri = playing  # what the pretend device has, also when only Play was refused
                        self.assertEqual(self.queue_now(), before)
                        self.assertNotEqual(self.pl.version, version, "the pages read their queue again")

    def test_a_track_gone_from_the_library_does_not_move_the_place_in_the_queue(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "q.json"
            for playing in (0, 1, 2):  # Song 1 has gone, the one that plays or one before it
                self.pl.queue_file = f
                self.pl.play_tracks([1, 2, 3], playing)
                with mock.patch.object(database, "track_paths", side_effect=lambda ids: {n: f"A/0{n}.flac" for n in ids if n != 1}):
                    self.pl._save_queue()
                again = player.Player(queue_file=f, poll=False)
                self.assertEqual([e.track for e in again.queue], [2, 3])
                self.assertEqual(again.index, max(0, playing - 1), playing)
            self.pl.queue_file = None

    def stuck(self, seconds=player.NOT_PLAYED_SECONDS + 1):
        """The device stays stopped on the track it was given, that long."""
        self.dev.transport = "STOPPED"
        self.pl._poll()
        with mock.patch.object(player.time, "time", return_value=time.time() + seconds):
            self.dev.transport = "STOPPED"
            self.pl._poll()
            return self.pl.state()

    def test_a_track_the_device_does_not_play_is_passed_over_and_said(self):
        s = self.stuck(2)
        self.assertEqual((s["index"], s["error"]), (0, ""), "it may still start")
        s = self.stuck()
        self.assertEqual(s["index"], 1)
        self.assertIn("Scripted could not play Song 1", s["error"])
        s = self.poll("PLAYING", 1)
        self.assertIn("Song 1", s["error"], "still said while the next one plays")
        with mock.patch.object(player.time, "time", return_value=time.time() + 60):
            self.assertEqual(self.pl.state()["error"], "")
        self.poll("PLAYING", 197)
        self.assertEqual(self.poll("STOPPED", 0)["index"], 2)
        s = self.stuck()  # the last of the queue
        self.assertEqual((s["index"], s["playing"]), (2, False))
        self.assertIn("could not play Song 3", s["error"])

    # ── found by reading all of it ──

    def other(self, dev: ScriptedRenderer, actions=("SetAVTransportURI", "Play")) -> player.Player:
        """The player of one more device."""
        streammagic._known[dev.udn] = False
        with renderers._lock:
            renderers._devices[dev.udn] = dev
        self.addCleanup(renderers._devices.pop, dev.udn, None)
        player._action_cache[dev.udn] = set(actions)
        pl = player.Player(poll=False, udn=dev.udn)
        pl.device = dev
        return pl

    def test_the_server_started_again_while_music_plays_and_moves_on_at_the_end(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.poll("PLAYING", 100)
            self.pl.queue_file = Path(tmp) / "q.json"
            self.pl.version += 1
            self.pl._save_queue()
            self.pl = player.Player(queue_file=self.pl.queue_file, poll=False)
            self.pl.device = self.dev
            self.poll("PLAYING", 150)
            self.poll("PLAYING", 197)
            self.assertEqual((self.poll("STOPPED", 0)["index"], self.dev.transport), (1, "PLAYING"))

    def test_played_again_on_the_device_itself_it_moves_on_too(self):
        for how in ("its remote", "silent for long"):
            with self.subTest(how):
                self.pl.play_tracks([1, 2, 3], 0)
                self.poll("PLAYING", 100)
                self.poll("STOPPED", 0) if how == "its remote" else self.pl._gone()
                self.poll("PLAYING", 100)
                self.poll("PLAYING", 197)
                self.assertEqual(self.poll("STOPPED", 0)["index"], 1)

    def test_a_stop_near_the_end_stays_a_stop_also_when_the_device_says_playing_once_more(self):
        self.poll("PLAYING", 196)
        self.pl.stop()
        self.poll("PLAYING", 197)
        self.assertEqual((self.poll("STOPPED", 0)["index"], self.dev.transport), (0, "STOPPED"))

    def test_a_track_that_left_the_library_is_passed_over(self):
        self.addCleanup(lambda: database.conn().execute("UPDATE tracks SET id = id - 900 WHERE id > 900"))
        gone = lambda n: database.conn().execute("UPDATE tracks SET id = id + 900 WHERE id = ?", (n,))  # noqa: E731
        gone(2)
        self.poll("PLAYING", 197)
        self.assertEqual((self.poll("STOPPED", 0)["index"], self.dev.transport), (2, "PLAYING"))
        self.pl.previous()
        self.assertEqual(self.pl.index, 0)
        self.assertEqual(self.pl.next()["index"], 2)
        self.assertFalse(self.pl.state()["has_next"])
        self.pl.play_tracks([1, 2, 3], 0)
        gone(3)
        self.assertFalse(self.pl.state()["has_next"])
        self.poll("PLAYING", 197)
        s = self.poll("STOPPED", 0)
        self.assertEqual((s["index"], s["error"], self.pl.ended), (0, "", True))

    def test_a_device_that_is_off_does_not_take_the_music(self):
        off = ScriptedRenderer("uuid:off", "10.0.0.33")
        off.name = "Shed"
        dst = self.other(off)
        off.call = mock.Mock(side_effect=UpnpError("Shed unreachable: timed out"))
        for everything in (False, True):
            self.poll("PLAYING", 100)
            with self.assertRaisesRegex(UpnpError, "Shed does not answer: the music stays where it is"):
                player.transfer(self.pl, dst, everything)
            self.assertEqual((self.dev.transport, len(self.pl.queue), dst.queue), ("PLAYING", 3, []))

    def test_a_stopped_queue_moves_to_a_device_with_something_paused_and_play_is_for_the_queue(self):
        two = ScriptedRenderer("uuid:two", "10.0.0.21")
        dst = self.other(two)
        dst.play_tracks([3], 0)
        two.transport, two.rel, two.dur = "PAUSED_PLAYBACK", 50, 200
        dst.poll_once()
        self.poll("PLAYING", 50)
        self.poll("STOPPED", 0)
        player.transfer(self.pl, dst, True)
        dst.resume()
        self.assertEqual((dst._queue_pos(two.uri), two.transport, dst.state()["external"]), (0, "PLAYING", False))

    def later(self, seconds, *seen):
        real = time.time
        with mock.patch.object(player.time, "time", side_effect=lambda: real() + seconds):
            return self.poll(*seen)

    def test_a_pause_at_the_change_of_tracks_stays_one_when_the_device_stops_by_itself(self):
        standby = {"standby": True, "volume_db": None, "volume_percent": None}
        for asleep in (False, True):
            self.pl.play_tracks([1, 2, 3], 0)
            self.poll("PLAYING", 197)
            self.dev.uri = self.pl._item(1)[0]
            self.poll("PAUSED_PLAYBACK", 0)
            if asleep:
                with mock.patch.object(streammagic, "zone", return_value=standby):
                    self.later(1300, "PAUSED_PLAYBACK", 0)
            for seconds in (3600, 3601, 3608):
                self.later(seconds, "NO_MEDIA_PRESENT" if asleep else "STOPPED", 0)
            self.assertEqual((self.pl.index, self.dev.transport), (1, "NO_MEDIA_PRESENT" if asleep else "STOPPED"))

    def test_a_track_it_cannot_play_started_while_the_device_was_paused(self):
        self.poll("PAUSED_PLAYBACK", 50)
        self.pl.jump(1)
        self.poll("PAUSED_PLAYBACK", 50)  # from before
        for seconds in (2, 9):
            s = self.later(seconds, "STOPPED", 0)
        self.assertEqual((s["index"], self.dev.transport), (2, "PLAYING"))

    def test_next_and_stop_on_the_remote_while_the_track_loads(self):
        self.poll("PLAYING", 50)
        self.dev.uri = self.pl._item(1)[0]
        self.poll("TRANSITIONING", 0, 0)
        for seconds in (1, 3, 8):
            self.later(seconds, "STOPPED", 0)
        self.assertEqual((self.pl.index, self.dev.transport), (1, "STOPPED"))

    def test_a_stop_near_the_end_that_the_device_is_slow_to_take(self):
        self.poll("PLAYING", 196)
        real = self.dev.call

        def slow(service_type, action, **args):
            if action == "Stop":
                self.poll("PLAYING", 197)
                self.poll("STOPPED", 0)
            return real(service_type, action, **args)

        with mock.patch.object(self.dev, "call", slow):
            self.pl.stop()
        self.assertEqual((self.pl.index, self.dev.transport), (0, "STOPPED"))

    def test_a_stop_near_the_end_and_a_device_that_is_late(self):
        self.poll("PLAYING", 195)
        self.pl.stop()
        self.later(3.5, "PLAYING", 199)
        self.later(4.5, "STOPPED", 0)
        self.assertEqual((self.pl.index, self.dev.transport), (0, "STOPPED"))

    def test_a_pause_between_two_tracks_and_a_device_that_is_late(self):
        self.poll("PLAYING", 197)
        real = self.dev.call

        def call(service_type, action, **args):
            if action == "Pause":
                self.dev.transport = "STOPPED"
                refused = UpnpError("701")
                refused.code = 701
                raise refused
            return real(service_type, action, **args)

        self.pl._said = ("", 0.0)  # it was started a while ago
        with mock.patch.object(self.dev, "call", call):
            self.pl.pause()
        self.poll("PLAYING", 199)
        self.poll("STOPPED", 0)
        self.assertEqual((self.pl.index, self.dev.transport), (0, "STOPPED"))

    def test_the_sleep_timers_hour_passed_while_the_server_was_away(self):
        self.poll("PLAYING", 100)
        with tempfile.TemporaryDirectory() as tmp:
            self.pl.queue_file = Path(tmp) / "queue.json"
            self.pl.sleep.set(10)
            self.pl.sleep.at = time.time() - 3600
            self.pl.version += 1
            self.pl._save_queue()
            self.pl = player.Player(queue_file=self.pl.queue_file, poll=False)
            self.pl.device = self.dev
            self.poll("PLAYING", 150)
            self.poll("PLAYING", 197)
            self.poll("STOPPED", 0)
        self.assertEqual((self.pl.index, self.dev.transport), (0, "STOPPED"))

    def test_another_app_took_over_before_our_track_was_seen(self):
        self.dev.uri = "http://10.0.0.99/x.mp3"
        self.later(5, "PLAYING", 5)
        self.dev.uri = ""
        for seconds in (6, 9, 15):
            self.later(seconds, "STOPPED", 0)
        self.assertEqual((self.pl.index, self.dev.uri), (0, ""))

    def test_a_radio_is_still_on_when_one_question_has_no_answer(self):
        radio = {"state": "play", "title": "R", "artist": "", "album": "", "art_url": "", "source": "Radio", "position": 5, "duration": 0, "encoding": ""}
        self.poll("PLAYING", 50)
        self.dev.uri = ""
        with mock.patch.object(streammagic, "now_playing", side_effect=[radio, None]), mock.patch.dict(streammagic._known, {self.dev.udn: True}):
            self.assertEqual([self.later(n, "STOPPED", 0)["external"] for n in (10, 11)], [True, True])

    def test_a_device_that_answers_only_once_it_is_awake_takes_the_music(self):
        two = ScriptedRenderer("uuid:two", "10.0.0.21")
        dst = self.other(two)
        dst.poll_once()
        dst.standby = True
        awake, real = [], two.call

        def call(*a, **k):
            if not awake:
                raise UpnpError("no answer")
            return real(*a, **k)

        self.poll("PLAYING", 100)
        with mock.patch.object(two, "call", call), mock.patch.object(streammagic, "set_power", side_effect=lambda dev, on: awake.append(on)):
            self.assertTrue(player.transfer(self.pl, dst, False))
        self.assertEqual(two.transport, "PLAYING")

    def test_a_next_track_taken_out_does_not_play_on_a_device_that_kept_it(self):
        for tracks, plays in (((1, 2, 3), "PLAYING"), ((1, 2), "STOPPED")):
            dev = QueueingRenderer()
            pl = self.other(dev, ("SetNextAVTransportURI",))
            real = dev.call

            def call(service_type, action, real=real, **args):
                if action == "SetNextAVTransportURI" and not args["NextURI"]:
                    raise UpnpError("402")
                return real(service_type, action, **args)

            dev.call = call
            pl.play_tracks(list(tracks), 0)
            dev.transport, dev.rel, dev.dur = "PLAYING", 100, 200
            pl._poll()
            pl.remove(1)
            dev.rel = 199
            pl._poll()
            dev.track_ends()  # on to the one that was taken out
            pl._poll()
            self.assertEqual((dev.transport, pl.state()["external"]), (plays, False))
            if plays == "PLAYING":
                self.assertEqual((pl._queue_pos(dev.uri), pl.queue[pl.index].track), (1, 3))

    def test_a_next_track_that_the_device_cannot_play_is_passed_over_too(self):
        self.poll("PLAYING", 197)
        self.dev.uri = self.pl._item(1)[0]  # it went on by itself
        self.poll("TRANSITIONING", 0, 0)
        s = self.stuck()
        self.assertEqual(s["index"], 2)
        self.assertIn("could not play Song 2", s["error"])

    def test_the_end_of_a_track_seen_while_the_device_changes_over(self):
        self.poll("PLAYING", 197)
        self.poll("TRANSITIONING", 199)
        self.assertEqual(self.poll("STOPPED", 0)["index"], 1)

    def test_after_the_sleep_timer_the_next_track_begins_at_its_start(self):
        with mock.patch.object(player, "_resume_point", return_value=120.0), mock.patch.object(self.pl, "_seek_once_playing") as seek:
            self.pl.set_sleep(after="track")
            self.poll("PLAYING", 197)
            self.assertEqual(self.poll("STOPPED", 0)["index"], 1)
            self.pl.resume()
            self.assertEqual((self.pl.index, seek.call_count), (1, 0))
            self.poll("PLAYING", 60)
            self.poll("STOPPED", 0)
            self.pl.resume()
            seek.assert_called_once_with(120.0)  # stopped part way: from there, as ever

    def test_what_another_app_played_is_over_and_our_queue_shows_again(self):
        self.poll("PLAYING", 100)
        self.dev.uri = "http://10.0.0.99/x.mp3"
        self.assertTrue(self.poll("PLAYING", 5)["external"])
        self.dev.uri = ""
        s = self.poll("NO_MEDIA_PRESENT", 0)
        self.assertEqual((s["external"], s["track"]["title"], s["has_next"]), (False, "Song 1", True))

    def test_a_queue_changed_just_before_the_server_stops_is_kept(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(player._zones, {self.dev.udn: self.pl}, clear=True):
            self.pl.queue_file = Path(tmp) / "q.json"
            self.pl.add([1])
            player.keep_places()
            self.assertEqual(len(player.Player(queue_file=self.pl.queue_file, poll=False).queue), 4)
            self.pl.queue_file = None

    def test_one_queue_that_cannot_be_saved_keeps_no_other_from_it(self):
        broken = mock.Mock(lock=threading.RLock())
        broken._save_queue.side_effect = sqlite3.OperationalError("database is locked")
        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(player._zones, {"a": broken, self.dev.udn: self.pl}, clear=True):
            self.pl.queue_file = Path(tmp) / "q.json"
            self.pl.add([1])
            player.keep_places()
            self.assertTrue(broken._save_queue.called)
            self.assertEqual(len(player.Player(queue_file=self.pl.queue_file, poll=False).queue), 4)
            self.pl.queue_file = None

    def test_two_that_save_the_queue_at_once_leave_the_newer_one(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.pl.queue_file = Path(tmp) / "q.json"
            real, inside, go = database.track_paths, threading.Event(), threading.Event()

            def slowly(ids):
                paths = real(ids)
                inside.set()
                go.wait(5)
                return paths

            with mock.patch.object(database, "track_paths", side_effect=slowly):
                older = threading.Thread(target=self.pl._save_queue)
                self.pl.version += 1
                older.start()
                self.assertTrue(inside.wait(5))
            self.pl.add([1])
            self.pl._save_queue()
            go.set()
            older.join(5)
            self.assertEqual(len(player.Player(queue_file=self.pl.queue_file, poll=False).queue), 4)
            self.pl.queue_file = None

    def test_a_few_in_a_row_and_it_stays_there(self):
        self.pl.add([1, 2, 3])
        for index in (1, 2):
            self.assertEqual(self.stuck()["index"], index)
        s = self.stuck()
        self.assertEqual(s["index"], 2)
        self.assertIn("3 tracks in a row", s["error"])
        plays = self.dev.calls.count("Play")
        self.stuck()
        self.assertEqual(self.dev.calls.count("Play"), plays, "nothing more is tried")

    def test_a_track_shorter_than_a_look_at_the_device_was_played(self):
        real = database.get_track
        with mock.patch.object(database, "get_track", side_effect=lambda n: {**real(n), "duration": 0.6 if n < 3 else 200}):
            for index in (1, 2):
                s = self.stuck(1)
                self.assertEqual((s["index"], s["error"]), (index, ""))

    def test_a_stop_is_no_track_that_cannot_be_played(self):
        self.pl.stop()  # before it was seen playing
        self.assertEqual((self.stuck()["index"], self.pl.error), (0, ""))
        self.pl.jump(0)
        self.poll("PLAYING", 50)
        self.assertEqual((self.stuck()["index"], self.pl.error), (0, ""), "stopped on the device in the middle")

    def test_a_fault_in_one_poll_is_over_with_the_next_good_one(self):
        with mock.patch.object(self.pl, "_poll", side_effect=ValueError("odd")):
            self.pl.poll_once()
        self.assertIn("odd", self.pl.state()["error"])
        self.pl.poll_once()
        self.assertEqual(self.pl.state()["error"], "")

    def test_a_page_does_not_wait_for_a_slow_device(self):
        self.poll("PLAYING", 100)
        before = self.pl.glance()
        there, go = threading.Event(), threading.Event()
        real = self.dev.call

        def slow(service_type, action, **args):
            if action == "SetAVTransportURI":
                there.set()
                go.wait(10)
                raise UpnpError("no answer")
            return real(service_type, action, **args)

        self.dev.call = slow

        def play():
            with self.assertRaises(UpnpError):
                self.pl.play_tracks([3, 2])

        t = threading.Thread(target=play)
        t.start()
        there.wait(5)
        try:
            began = time.monotonic()
            s = self.pl.glance()
            self.assertLess(time.monotonic() - began, 2)
            self.assertEqual({**s, "server_time": 0}, {**before, "server_time": 0}, "what was known just before")
            self.assertGreaterEqual(s["server_time"], before["server_time"])
        finally:
            go.set()
            t.join()
            self.dev.call = real
        self.assertEqual(self.pl.glance()["track"]["title"], "Song 1")

    def held(self):
        """A command holds the lock, as one on its way to a slow device does."""
        there, go = threading.Event(), threading.Event()

        def hold():
            with self.pl.lock:
                there.set()
                go.wait(10)

        t = threading.Thread(target=hold)
        t.start()
        there.wait(5)
        self.addCleanup(t.join)
        self.addCleanup(go.set)
        return go

    def test_the_volume_is_the_last_known_one_also_while_a_command_is_on_its_way(self):
        self.poll("PLAYING", 100)
        self.assertEqual(self.pl.glance()["volume"], 30)
        self.dev.level = 45  # and nobody looks
        self.pl.set_volume(45)
        self.held()
        self.assertEqual(self.pl.glance()["volume"], 45)

    def test_a_change_of_the_volume_during_a_command_is_told_at_once(self):
        self.poll("PLAYING", 100)
        self.pl.glance()
        go = self.held()
        self.dev.level = 45
        t = threading.Thread(target=self.pl.set_volume, args=(45,))
        t.start()
        until = time.monotonic() + 5
        while (v := self.pl.glance()["volume"]) != 45 and time.monotonic() < until:
            pass
        waits = t.is_alive()
        go.set()
        t.join()
        self.assertEqual((v, waits), (45, True), "told at once; the answer to the change itself waits for the command")

    def test_the_levelling_changes_the_volume_too(self):
        self.poll("PLAYING", 100)
        self.pl.lev.base, self.pl.volume_db = -30.0, -30.0
        with mock.patch.object(renderers, "db_at_step", lambda _, step: step - 60.0):
            self.pl.lev._apply(-12.0, "an album")
        self.assertIn("SetVolume", self.dev.calls)
        self.assertEqual((self.pl.volume, self.pl.volume_db), (18, -42.0))

    def test_what_was_known_long_ago_is_not_what_was_known_just_before(self):
        self.poll("PLAYING", 100)
        self.pl.glance()
        self.pl.poll_once()
        self.assertEqual(len(self.pl._last_state), 1)
        with mock.patch.object(player, "KNOWN_FOR", 0):
            self.pl.poll_once()
        self.assertEqual(self.pl._last_state, {}, "who looks next waits for the lock, as at the first look")

    def test_a_reading_from_before_a_change_of_the_volume_is_dropped(self):
        self.poll("PLAYING", 100)
        real, changed = self.dev.call, []

        def slow_answer(service_type, action, **args):
            out = real(service_type, action, **args)
            if action == "GetVolume" and not changed:
                changed.append(1)
                self.dev.level = 45
                self.pl.set_volume(45)  # while this poll waits for the device, which said 30
            return out

        with mock.patch.object(self.dev, "call", slow_answer):
            self.pl.poll_once()
        self.assertEqual(self.pl.state()["volume"], 45)
        self.dev.level = 20  # the knob
        self.pl.poll_once()
        self.assertEqual(self.pl.state()["volume"], 20)

    def test_a_poll_from_before_a_track_change_is_dropped(self):
        self.poll("PLAYING", 197)
        real_call = self.dev.call

        def slow_answer(service_type, action, **args):
            out = real_call(service_type, action, **args)
            if action == "GetPositionInfo":
                self.pl.next()  # the user skips while this poll waits for the renderer
                return {**out, "TrackURI": self.first_uri, "RelTime": "0:03:17"}  # describes Song 1
            return out

        self.first_uri = self.dev.uri
        self.dev.call = slow_answer
        self.pl._poll()
        self.dev.call = real_call
        self.assertEqual(self.pl.state()["index"], 1)  # still Song 2: the stale answer was ignored

    def test_a_seek_shows_its_target_until_the_device_gets_there(self):
        self.poll("PLAYING", 20)
        real_call = self.dev.call
        self.dev.call = lambda st, action, **a: {} if action == "Seek" else real_call(st, action, **a)  # slow to move
        s = self.pl.seek(150)
        self.assertAlmostEqual(s["position"], 150, delta=1, msg="the target, not the old place")
        self.assertIsNone(s["clock"], "the precise clock waits for real readings")
        s = self.poll("PLAYING", 21)
        self.assertAlmostEqual(s["position"], 150, delta=1, msg="the device still reports its old place")
        s = self.poll("PLAYING", 151)
        self.assertEqual(s["position"], 151, "the device is there: its own word again")
        self.assertIsNone(self.pl._seek_hold)
        self.dev.call = real_call

    def test_a_seek_the_device_never_makes_gives_way(self):
        self.poll("PLAYING", 20)
        self.pl.seek(150)
        self.pl._seek_hold.at -= player.Player.SEEK_HOLD + 1  # the hold has run out
        s = self.poll("PLAYING", 25)
        self.assertEqual(s["position"], 25)

    def slow_seek(self):
        """The device takes the Seek but keeps reporting its old place for a while."""
        real_call = self.dev.call
        self.dev.call = lambda st, action, **a: {} if action == "Seek" else real_call(st, action, **a)
        self.addCleanup(setattr, self.dev, "call", real_call)

    def test_a_seek_near_the_end_then_the_device_moves_on(self):
        """The device starts the next track before it reports the seek: that track's own position at once, and the
        precise clock reads it (a seek's target belongs to the track it was made in)."""
        self.poll("PLAYING", 20)
        self.slow_seek()
        self.pl.seek(197)
        self.dev.uri = self.pl._item(1)[0]  # gapless: the device plays Song 2
        s = self.poll("PLAYING", 1)
        self.assertEqual((s["index"], s["position"]), (1, 1), "Song 2's own position, not Song 1's seek target")
        self.assertIsNone(self.pl._seek_hold)
        self.assertIsNotNone(s["clock"], "the precise clock reads the device again")

    def test_a_seek_while_paused_holds_its_target_still(self):
        self.poll("PAUSED_PLAYBACK", 20)
        self.slow_seek()
        self.pl.seek(150)
        self.pl._seek_hold.seen -= 2  # two seconds pass, paused
        s = self.poll("PAUSED_PLAYBACK", 20)
        self.assertEqual(s["position"], 150, "paused: the target does not move on")
        s = self.poll("PAUSED_PLAYBACK", 150)
        self.assertEqual(s["position"], 150)
        self.assertIsNone(self.pl._seek_hold, "the device is there")

    def test_buffering_after_a_seek_does_not_move_the_target_on(self):
        self.poll("PLAYING", 20)
        self.slow_seek()
        self.pl.seek(150)
        hold = self.pl._seek_hold
        hold.at -= 5
        hold.seen -= 5  # sent 5 s ago, the device buffering since
        s = self.poll("TRANSITIONING", 20)
        self.assertAlmostEqual(s["position"], 150, delta=0.1, msg="buffering: still the target")
        hold.seen -= 1  # then a second of play from the target
        s = self.poll("PLAYING", 151)
        self.assertEqual(s["position"], 151, "the device's own word: no jump back when the hold would have run out")
        self.assertIsNone(self.pl._seek_hold)

    def jumps(self, *by):
        """Presses of a device that takes each seek but does not say so yet: where each one went."""
        sent, real_call = [], self.dev.call

        def call(st, action, **a):
            if action != "Seek":
                return real_call(st, action, **a)
            sent.append(a["Target"])
            return {}

        with mock.patch.object(self.dev, "call", call):
            for b in by:
                self.pl.jump_by(b)
        return sent

    def test_jumps_by_the_shared_rules(self):
        for c in json.loads((Path(__file__).parents[1] / "shared" / "cases" / "jump.json").read_text())["cases"]:
            with self.subTest(c["name"]):
                self.assertEqual(player.jumped(c["at"], c["by"], c["duration"]), c["to"])

    def test_quick_jumps_add_up(self):
        self.poll("PLAYING", 20)
        self.assertEqual(self.jumps(30, 30, 30, -30), ["0:00:50", "0:01:20", "0:01:50", "0:01:20"])

    def test_small_quick_jumps_add_up_too(self):
        for state in ("PLAYING", "PAUSED_PLAYBACK"):
            for by, there in ((1, "123"), (2, "246"), (3, "369"), (-2, "864"), (5, "505")):
                self.pl._seek_hold = None
                self.poll(state, 20)
                self.assertEqual("".join(x[-1] for x in self.jumps(by, by, by)), there, (state, by))

    def test_jumps_while_the_device_is_silent_after_the_one_before(self):
        """An episode is opened anew at its publisher for each jump: a device may say meanwhile that it stopped, or that it has nothing."""
        ours = self.dev.uri
        for state, uri in (("STOPPED", ours), ("STOPPED", ""), ("NO_MEDIA_PRESENT", ""), ("TRANSITIONING", ours), ("TRANSITIONING", "")):
            with self.subTest(state=state, uri=bool(uri)):
                self.pl._seek_hold = None
                self.dev.uri = ours
                self.poll("PLAYING", 20)
                starts = self.dev.calls.count("SetAVTransportURI")
                went = self.jumps(30)
                self.dev.uri = uri
                s = self.poll(state, 0)
                self.assertAlmostEqual(s["position"], 50, delta=1)
                went += self.jumps(30)
                self.poll(state, 0)
                went += self.jumps(30)
                self.assertEqual(went, ["0:00:50", "0:01:20", "0:01:50"])
                self.dev.uri = ours
                s = self.poll("PLAYING", 111)
                self.assertEqual((s["index"], s["position"], s["transport"]), (0, 111, "PLAYING"))
                self.assertFalse(self.pl.user_stopped)
                self.assertEqual(self.dev.calls.count("SetAVTransportURI"), starts, "nothing was started anew")

    def test_a_silence_after_the_device_was_there_goes_on_from_where_it_was(self):
        self.poll("PLAYING", 20)
        self.jumps(30)
        self.poll("PLAYING", 50)
        self.poll("PLAYING", 58)
        s = self.poll("STOPPED", 0)
        self.assertAlmostEqual(s["position"], 58, delta=1, msg="not back to where the jump led")
        heard = self.pl.listen_heard
        self.pl._last_poll -= 3
        self.poll("STOPPED", 0)
        self.poll("PLAYING", 59)
        self.assertLess(self.pl.listen_heard - heard, 1, "a silence is not listened to")

    def test_another_track_begins_while_the_device_thinks_about_a_seek(self):
        self.poll("PLAYING", 20)
        dev = self.pl.device
        call = dev.call

        def slow(service, action, **args):
            if action == "Seek":
                self.pl._started += 1  # it began meanwhile
            return call(service, action, **args)

        with mock.patch.object(dev, "call", slow):
            self.pl.seek(100)
        with self.pl.lock:
            self.assertFalse(self.pl._silent_after_a_seek("STOPPED", "", None), "what was asked of the one before is not told of this one")

    def test_paused_and_the_device_has_nothing_after_a_seek_play_starts_it_anew(self):
        self.poll("PAUSED_PLAYBACK", 20)
        self.pl.seek(100)
        self.assertEqual(self.poll("NO_MEDIA_PRESENT", 0)["transport"], "NO_MEDIA_PRESENT")

    def test_the_devices_own_word_during_a_silence(self):
        """`now_playing`: our track by its name is no other source; another one is, and so is another address."""
        self.poll("PLAYING", 20)
        self.jumps(30)
        ours, theirs = ({"state": "play", "title": t, "artist": a} for t, a in (("Song 1", "Artist"), ("The news", "")))
        with self.pl.lock:
            for state, uri, other, silent in (
                ("TRANSITIONING", "", ours, True), ("STOPPED", "", ours, True), ("STOPPED", "", theirs, False),
                ("TRANSITIONING", "http://10.0.0.9/stream", None, False), ("STOPPED", self.pl._item(1)[0], None, False),
            ):  # fmt: skip
                self.assertEqual(self.pl._silent_after_a_seek(state, uri, other), silent, (state, uri, other))

    def test_a_jump_back_from_the_end_and_a_long_silence_starts_nothing(self):
        self.poll("PLAYING", 198)
        self.jumps(-60)
        self.poll("STOPPED", 0)
        self.pl._sought.at -= player.Player.SILENT
        s = self.poll("STOPPED", 0)
        self.assertEqual((s["transport"], s["index"]), ("STOPPED", 0))

    def test_a_device_that_stays_silent_after_a_jump_has_stopped(self):
        self.poll("PLAYING", 20)
        self.jumps(30)
        self.poll("STOPPED", 0)
        self.pl._sought.at -= player.Player.SILENT
        s = self.poll("STOPPED", 0)
        self.assertEqual((s["transport"], s["index"]), ("STOPPED", 0))
        self.assertTrue(self.pl.user_stopped, "stopped on the device: it stays so")
        self.assertRaises(player.UpnpError, self.pl.jump_by, 30)

    def test_stop_after_a_jump_is_a_stop(self):
        self.poll("PLAYING", 20)
        self.jumps(30)
        self.pl.stop()
        self.assertEqual(self.poll("STOPPED", 0)["transport"], "STOPPED")
        self.assertRaises(player.UpnpError, self.pl.jump_by, 30)

    def test_a_jump_to_the_end_and_the_track_is_over(self):
        self.poll("PLAYING", 180)
        self.jumps(30)
        self.poll("PLAYING", 199)
        self.assertEqual(self.poll("STOPPED", 0)["index"], 1, "at once, the hold is not waited for")

    def test_a_jump_just_after_the_device_went_on(self):
        self.poll("PLAYING", 199)
        self.dev.uri, self.dev.rel = self.pl._item(1)[0], 1  # gapless: Song 2 plays, and nobody has looked yet
        self.assertEqual(self.jumps(-30), ["0:00:00"], "the start of Song 2, not nearly the end of it")
        self.assertEqual(self.pl.index, 1)

    def test_a_jump_before_the_device_says_how_long_the_track_is(self):
        self.poll("PLAYING", 20)
        self.pl.duration = 0
        self.assertEqual(self.jumps(600), ["0:03:19"])

    def test_a_jump_does_not_count_from_past_the_end(self):
        self.poll("PAUSED_PLAYBACK", 199)
        self.pl.position = 204
        self.assertEqual(self.jumps(-30), ["0:02:50"])

    def test_a_jump_while_a_track_is_to_go_on_somewhere(self):
        self.poll("TRANSITIONING", 0)
        with mock.patch.object(player.time, "sleep"), mock.patch.object(player.threading, "Thread") as thread:
            self.pl._seek_once_playing(100)
            goes_on = thread.call_args.kwargs["target"]
            self.assertEqual(self.jumps(30, 30), [], "nothing yet")
            self.dev.transport = self.pl.transport = "PLAYING"
            with mock.patch.object(self.pl, "_seek_to") as seek:
                goes_on()
            seek.assert_called_once_with(160, by_itself=True, only=mock.ANY)
            self.pl.seek(10)  # a tap on the bar meanwhile: that is the last word
            with mock.patch.object(self.pl, "_seek_to") as seek:
                goes_on()
            seek.assert_not_called()

    def test_a_track_that_never_got_to_its_place(self):
        """Slow to load, or paused meanwhile: a jump is a seek again."""
        self.poll("TRANSITIONING", 0)
        with mock.patch.object(player.time, "sleep"), mock.patch.object(player.threading, "Thread") as thread:
            self.pl._seek_once_playing(100)
            thread.call_args.kwargs["target"]()
        self.poll("PLAYING", 20)
        self.assertEqual(self.jumps(30), ["0:00:50"])

    def test_a_refused_tap_leaves_the_place_to_go_on_at(self):
        self.poll("TRANSITIONING", 0)
        with mock.patch.object(player.threading, "Thread"):
            self.pl._seek_once_playing(100)
        with mock.patch.object(self.dev, "call", side_effect=UpnpError("busy")), self.assertRaises(UpnpError):
            self.pl.seek(50)
        self.assertEqual(self.pl._goes_on[1], 100)

    def test_a_jump_to_the_end_and_back_when_the_next_track_has_begun(self):
        self.poll("PLAYING", 190)
        self.assertEqual(self.jumps(30), ["0:03:19"])
        self.dev.uri, self.dev.rel = self.pl._item(1)[0], 1
        self.assertEqual(self.jumps(-30), ["0:00:00"])

    def test_a_short_seek_is_held_no_longer_than_it_takes(self):
        self.poll("PLAYING", 20)
        self.slow_seek()
        self.pl.seek(25)
        self.pl._seek_hold.seen -= 2.8  # it says that it plays, and loads
        self.assertEqual(self.poll("PLAYING", 25)["position"], 25)
        self.assertIsNone(self.pl._seek_hold)

    def test_a_device_that_plays_before_it_answers(self):
        for by in (-60, -4):
            self.poll("PLAYING", 100)
            self.pl._seek_hold = None
            self.slow_seek()
            self.pl.seek(100 + by)
            self.pl._seek_hold.sent -= 2.3  # it took so long to say yes, and played from there meanwhile
            self.poll("PLAYING", 102 + by)
            self.assertIsNone(self.pl._seek_hold, by)

    def test_a_tap_refused_after_the_wait_is_over(self):
        self.poll("TRANSITIONING", 0)
        real_call = self.dev.call
        with mock.patch.object(player.time, "sleep"), mock.patch.object(player.threading, "Thread") as thread:
            self.pl._seek_once_playing(100)

            def refuses_late(st, action, **a):
                if action == "Seek":
                    self.dev.transport = self.pl.transport = "PLAYING"
                    thread.call_args.kwargs["target"]()
                    raise UpnpError("busy")
                return real_call(st, action, **a)

            with mock.patch.object(self.dev, "call", refuses_late), self.assertRaises(UpnpError):
                self.pl.seek(50)
        self.poll("PLAYING", 20)
        self.assertEqual(self.jumps(30), ["0:00:50"])

    def test_the_next_track_begins_while_it_loads_after_a_seek(self):
        self.poll("PLAYING", 190)
        self.jumps(30)
        self.pl.transport = "TRANSITIONING"
        self.dev.uri, self.dev.rel = self.pl._item(1)[0], 1
        self.assertEqual(self.jumps(-30), ["0:00:00"])

    def test_a_press_reported_between_two_others(self):
        self.poll("PAUSED_PLAYBACK", 20)
        self.assertEqual(self.jumps(2, 2), ["0:00:22", "0:00:24"])
        self.poll("PAUSED_PLAYBACK", 22)  # the first one is there
        self.assertEqual(self.jumps(2), ["0:00:26"])

    def test_a_jump_is_for_the_track_it_was_made_in(self):
        self.poll("PLAYING", 20)
        self.dev.calls.clear()
        self.pl._seek_to(50, self.pl.queue[1])
        self.assertNotIn("Seek", self.dev.calls)

    def test_two_jumps_at_once_add_up(self):
        self.poll("PAUSED_PLAYBACK", 20)
        sent, real_call = [], self.dev.call

        def call(st, action, **a):
            if action != "Seek":
                return real_call(st, action, **a)
            time.sleep(0.1)  # a device takes its time: the other press comes meanwhile
            sent.append(a["Target"])
            return {}

        with mock.patch.object(self.dev, "call", call):
            presses = [threading.Thread(target=self.pl.jump_by, args=(30,)) for _ in range(3)]
            for t in presses:
                t.start()
            for t in presses:
                t.join()
        self.assertEqual(sent, ["0:00:50", "0:01:20", "0:01:50"])

    def test_a_jump_counts_from_where_the_device_is_now(self):
        self.poll("PLAYING", 20)
        w = self.pl.clock.window
        self.pl.clock.window = player.Window(w.key, w.lo - 5, w.hi - 5, w.seen)  # it has played on since the last reading
        self.assertIn(self.jumps(30)[0], ("0:00:55", "0:00:56"))

    def test_a_jump_past_an_end(self):
        self.poll("PLAYING", 190)
        self.assertEqual(self.jumps(30, 30), ["0:03:19"], "a second before the end, and the second press moves nothing")
        self.assertEqual(self.jumps(-600), ["0:00:00"])

    def test_a_jump_starts_nothing(self):
        self.poll("STOPPED", 0)
        with self.assertRaises(UpnpError):
            self.pl.jump_by(30)
        self.poll("PAUSED_PLAYBACK", 20)
        self.pl._slept = (self.pl.queue[0].entry, 20)
        with self.assertRaises(UpnpError):
            self.pl.jump_by(30)
        self.assertNotIn("Seek", self.dev.calls)

    def test_the_seconds_of_a_jump(self):
        for good in (30, -30, 0.5, 600, -600):
            self.assertEqual(player.jump_seconds({"seconds": good}), good)
        for bad in (None, "30", True, float("nan"), float("inf"), 601, -601, [30], 10**400):
            with self.assertRaises(ValueError, msg=str(bad)[:20]):
                player.jump_seconds({"seconds": bad})

    def test_a_seek_hints_the_media_server_for_a_network_device_only(self):
        from server import seektime

        self.addCleanup(seektime._hints.clear)
        self.pl.seek(100)
        self.assertEqual(seektime.take_hint(1), 100.0, "Song 1: the media server corrects a lost byte request")
        self.dev.udn = "browser:page"  # a page plays its own files: no byte requests to correct
        self.addCleanup(setattr, self.dev, "udn", "uuid:scripted")
        self.pl.seek(50)
        self.assertIsNone(seektime.take_hint(1))

    def test_a_refused_seek_leaves_no_hint_and_no_hold(self):
        from server import seektime

        self.addCleanup(seektime._hints.clear)
        real_call = self.dev.call

        def refuse(st, action, **a):
            if action == "Seek":
                raise UpnpError("device busy")
            return real_call(st, action, **a)

        self.dev.call = refuse
        self.addCleanup(setattr, self.dev, "call", real_call)
        with self.assertRaises(UpnpError):
            self.pl.seek(100)
        self.assertIsNone(seektime.take_hint(1), "the device's next byte request is its own")
        self.assertIsNone(self.pl._seek_hold)

    def test_another_input_over_a_paused_track(self):
        """The Evo switched to Aux keeps our paused track loaded (its UPnP side says paused): StreamMagic says Aux plays."""
        self.poll("PLAYING", 60)
        aux = {"state": "play", "title": "", "artist": "", "album": "", "art_url": "", "source": "Aux", "position": 0.0, "duration": 0.0, "encoding": ""}
        paused_ours = {**aux, "state": "pause", "source": "Media Player"}
        with mock.patch.object(streammagic, "now_playing", return_value=aux) as asked:
            s = self.poll("PAUSED_PLAYBACK", 60)
        self.assertTrue(asked.called, "a paused track: the device is asked what it plays")
        self.assertTrue(s["external"])
        self.assertEqual((s["now"]["source"], s["playing"]), ("Aux", True))
        with mock.patch.object(streammagic, "now_playing", return_value=paused_ours):
            s = self.poll("PAUSED_PLAYBACK", 60)
        self.assertFalse(s["external"], "our own pause is not another source")
        self.assertEqual(s["track"]["title"], "Song 1")
        with mock.patch.object(streammagic, "now_playing", return_value=aux):
            self.poll("STOPPED", 0)
        with mock.patch.object(streammagic, "now_playing", return_value=None):
            s = self.poll("STOPPED", 0)
        self.assertFalse(s["external"], "the other source gone: ours again, even stopped")
        with mock.patch.object(streammagic, "now_playing", return_value=aux) as asked:
            s = self.poll("PLAYING", 61)
        self.assertFalse(asked.called, "our track playing: not asked (one request less per poll)")
        self.assertFalse(s["external"])

    def use_queueing_renderer(self):
        self.dev = QueueingRenderer()
        streammagic._known[self.dev.udn] = False
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play", "SetNextAVTransportURI"}
        self.addCleanup(lambda: renderers._devices.pop(self.dev.udn, None))
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)

    def nexts(self):
        return self.dev.calls.count("SetNextAVTransportURI")

    def test_the_end_of_the_album_stops_whatever_the_renderer_kept(self):
        """The Evo kept a leftover next (a second Play, a restart): after the last track it played it, and wax-player
        followed, so the album started over. Now the end of our queue stops the music."""
        self.use_queueing_renderer()
        self.pl.play_tracks([1, 2, 3], 0)
        self.poll("PLAYING", 10)
        self.assertEqual(self.nexts(), 1, "Song 2 queued next")
        self.pl.next_queued = None  # a restart: wax-player does not know it sent it
        self.poll("PLAYING", 11)
        self.assertEqual(self.nexts(), 1, "the renderer already has it next: not sent twice")
        self.dev.own.append(self.pl._item(1)[0])  # a leftover from before (as on the Evo today)
        for i in (1, 2):
            self.poll("PLAYING", 198)
            self.dev.track_ends()
            s = self.poll("PLAYING", 1)
            self.assertEqual(s["index"], i)
        self.poll("PLAYING", 198)
        self.dev.track_ends()  # Song 3 ends; the renderer goes on with its leftover Song 2
        s = self.poll("PLAYING", 1)
        self.assertEqual(self.dev.calls[-1], "Stop", "the end of the queue: stopped")
        self.assertEqual((s["index"], s["playing"]), (2, False), "Song 3 stays the last one played")

    def play_to_the_end(self):
        """Songs 1 to 3 play through on the queueing renderer, which then stops and points at its first track again (the
        Evo does)."""
        self.use_queueing_renderer()
        self.pl.play_tracks([1, 2, 3], 0)
        for _ in (1, 2):
            self.poll("PLAYING", 10)
            self.poll("PLAYING", 198)
            self.dev.track_ends()
            self.poll("PLAYING", 1)
        self.poll("PLAYING", 198)
        self.dev.uri = self.dev.own[0]
        self.dev.calls.clear()
        return self.poll("STOPPED", 0)

    def test_the_end_of_the_album_stays_the_end_when_the_renderer_rewinds(self):
        """The Evo stops after the last track and points at the first one: wax-player followed it on the second poll, so
        Up next listed the whole album again."""
        s = self.play_to_the_end()
        for _ in range(3):
            self.assertEqual((s["index"], s["playing"], s["has_next"]), (2, False, False), "Song 3 stays the last one: nothing next")
            self.assertEqual((s["track"]["title"], s["error"]), ("Song 3", ""))
            s = self.poll("STOPPED", 0)
        self.assertNotIn("Stop", self.dev.calls, "already stopped: nothing to send")
        self.assertNotIn("Play", self.dev.calls)
        self.assertEqual(database.query("SELECT outcome FROM u.listens ORDER BY id DESC LIMIT 1")[0]["outcome"], "finished")
        # Play on the device itself: it plays Song 1, and the queue follows
        self.assertEqual(self.poll("PLAYING", 3)["index"], 0)
        self.assertFalse(self.pl.ended)

    def test_play_after_the_end_starts_the_queue_over(self):
        self.play_to_the_end()
        self.poll("STOPPED", 0)
        s = self.pl.resume()
        self.assertEqual((s["index"], s["playing"]), (0, True))

    def test_play_after_the_end_goes_on_with_what_was_added(self):
        self.play_to_the_end()
        self.pl.add([1], "end")
        self.assertTrue(self.poll("STOPPED", 0)["has_next"])
        self.assertEqual(self.pl.resume()["index"], 3, "the track added, not the album again")

    def test_the_end_of_the_queue_is_kept_across_a_restart(self):
        self.play_to_the_end()
        with tempfile.TemporaryDirectory() as d:
            self.pl.queue_file = Path(d) / "queue.json"
            self.pl._save_queue()
            pl = player.Player(queue_file=self.pl.queue_file, poll=False)
        pl.select(self.dev.udn)
        pl._poll()
        self.assertEqual(pl.state()["index"], 2, "the renderer still points at Song 1: not followed")
        self.assertEqual(pl.resume()["index"], 0)

    def test_a_stop_on_the_device_in_the_middle_keeps_the_track(self):
        """Stopped part way, the device points at its first track: the queue stays where it was, and Play goes on there."""
        self.use_queueing_renderer()
        self.pl.play_tracks([1, 2, 3], 1)
        self.poll("PLAYING", 60)
        self.dev.uri = self.pl._item(0)[0]
        self.poll("STOPPED", 0)
        s = self.poll("STOPPED", 0)
        self.assertEqual((s["index"], s["track"]["title"]), (1, "Song 2"))
        self.assertEqual(self.pl.resume()["index"], 1)

    def test_repeat_all_starts_the_queue_over_gaplessly(self):
        self.use_queueing_renderer()
        self.pl.play_tracks([1, 2], 0)
        self.pl.set_repeat("all")
        self.poll("PLAYING", 10)
        self.poll("PLAYING", 198)
        self.dev.track_ends()
        self.poll("PLAYING", 1)  # Song 2: the next one queued is Song 1 again
        self.assertEqual(self.dev.next_uri, self.pl._item(0)[0])
        self.poll("PLAYING", 198)
        self.dev.track_ends()
        s = self.poll("PLAYING", 1)
        self.assertEqual((s["index"], s["repeat"], s["has_next"]), (0, "all", True))
        self.assertEqual(self.pl.next()["index"], 1)
        self.assertEqual(self.pl.next()["index"], 0, "Next at the end: the start again")

    def test_repeat_one_plays_the_track_again(self):
        self.use_queueing_renderer()
        self.pl.play_tracks([1, 2], 0)
        self.pl.set_repeat("one")
        self.poll("PLAYING", 10)
        self.assertEqual(self.nexts(), 0, "the same track again is not chained: no next sent")
        self.poll("PLAYING", 198)
        self.dev.track_ends()  # nothing next on the renderer: it stops
        s = self.poll("STOPPED", 0)
        self.assertEqual((s["index"], self.dev.calls.count("SetAVTransportURI")), (0, 2), "Song 1 again")

    def test_shuffle_keeps_the_track_playing_and_puts_the_order_back(self):
        self.pl.play_tracks([1, 2, 3], 1)  # Song 2 plays
        order = [e.entry for e in self.pl.queue]
        player.random.seed(3)
        s = self.pl.set_shuffle(True)
        self.assertTrue(s["shuffle"])
        self.assertEqual(self.pl.queue[s["index"]].track, 2, "the track playing goes on")
        self.assertEqual(sorted(e.entry for e in self.pl.queue), sorted(order))
        self.pl.add([1], "next")  # added while shuffled: right after the current one
        s = self.pl.set_shuffle(False)
        self.assertEqual([e.track for e in self.pl.queue], [1, 2, 1, 3], "the order back, the track added after the current one")
        self.assertEqual(self.pl.queue[s["index"]].track, 2)
        with self.assertRaises(ValueError):
            self.pl.set_repeat("twice")

    def test_a_track_from_the_history_has_its_place_when_the_order_comes_back(self):
        listen = {"id": 7, "track_id": 1, "outcome": "stopped", "position": 50, "duration": 200}
        for name, command, beside in (("back into the history", self.pl.previous, -1), ("play from the history", lambda: self.pl.play_history(7), 1)):
            for at in (0, 1):  # Song 1 or Song 2 plays
                with self.subTest(name, at=at):
                    self.pl.set_shuffle(False)
                    self.pl.set_shuffle(True)
                    s = self.pl.play_tracks([1, 2, 3], at)
                    playing = self.pl.queue[s["index"]].entry
                    self.poll("PLAYING", 2)
                    with (
                        mock.patch.object(player.history, "get", return_value=listen),
                        mock.patch.object(player.history, "previous_playable", return_value=listen),
                    ):
                        came = self.pl.queue[command()["index"]].entry
                    s = self.pl.set_shuffle(False)
                    now = [e.entry for e in self.pl.queue]
                    self.assertEqual(now[s["index"]], came, "it plays on")
                    self.assertEqual(now.index(came) - now.index(playing), beside, "beside the track it was played from")
                    self.assertEqual([e.track for e in self.pl.queue if e.entry != came], [1, 2, 3])
                    self.assertTrue(s["has_next"], "and the music goes on after it")

    def test_a_playlist_starts_shuffled(self):
        with mock.patch.object(player.random, "randrange", return_value=2):
            s = self.pl.play_tracks([1, 2, 3], None, True)
        self.assertEqual((s["shuffle"], s["index"], self.pl.queue[0].track, len(self.pl.queue)), (True, 0, 3, 3))
        self.assertEqual([e.track for e in sorted(self.pl.queue, key=lambda e: self.pl._original.index(e.entry))], [1, 2, 3], "its order comes back")
        self.assertTrue(self.pl.play_tracks([1, 2], None)["shuffle"], "as the listener left it")
        self.pl.set_shuffle(False)
        with mock.patch.object(self.dev, "call", side_effect=player.UpnpError("no")), self.assertRaises(player.UpnpError):
            self.pl.play_tracks([1, 2, 3], None, True)
        self.assertFalse(self.pl.shuffle, "refused: all as it was")

    def test_shuffle_on_when_an_album_starts(self):
        self.pl.set_shuffle(True)
        s = self.pl.play_tracks([1, 2, 3], 2)
        self.assertEqual((s["index"], self.pl.queue[0].track), (0, 3), "the track asked for first, the rest after it")
        self.assertEqual(sorted(e.track for e in self.pl.queue), [1, 2, 3])

    def test_repeat_and_shuffle_are_kept_across_a_restart(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "queue.json"
            pl = player.Player(queue_file=f, poll=False)
            pl.select(self.dev.udn)
            pl.play_tracks([1, 2, 3], 0)
            pl.set_repeat("one")
            pl.set_shuffle(True)
            pl._save_queue()
            again = player.Player(queue_file=f, poll=False)
            self.assertEqual((again.repeat, again.shuffle), ("one", True))
            again.set_shuffle(False)
            self.assertEqual([e.track for e in again.queue], [1, 2, 3])

    def test_stop_on_the_device_stays_stopped(self):
        self.poll("PLAYING", 60)
        s = self.poll("STOPPED", 60)
        self.assertEqual(s["index"], 0)  # stopped from the remote mid-track: no next track
        self.assertEqual(self.dev.calls.count("SetAVTransportURI"), 1)
        s = self.poll("STOPPED", 0)
        self.assertEqual(s["index"], 0)  # and still nothing on the next polls

    def test_duration_resets_on_a_new_track(self):
        self.poll("PLAYING", 10, dur=321)
        self.assertEqual(self.pl.state()["track"]["duration"], 321)
        self.pl.next()
        self.assertEqual(self.pl.state()["track"]["duration"], 200)  # Song 2's own length until the renderer reports

    def test_follows_a_renderer_at_a_new_address(self):
        self.pl = player.Player()  # this one needs the poll thread
        self.pl.select(self.dev.udn)
        moved = ScriptedRenderer(host="10.0.0.99")
        with renderers._lock:
            renderers._devices[moved.udn] = moved
        self.pl._wake.set()
        end = time.time() + 5
        while self.pl.device is not moved and time.time() < end:
            self.pl._wake.set()
            time.sleep(0.05)
        self.assertIs(self.pl.device, moved)

    def test_damaged_queue_file(self):
        qfile = Path(self.tmp.name) / "queue.json"
        for content in ('{"index": "x", "paths": ["A/01.flac"]}', '{"index": null}', "not json"):
            qfile.write_text(content)
            pl = player.Player(queue_file=qfile, poll=False)  # must not raise
            self.assertIn(pl.index, (-1, 0))
        qfile.write_text(json.dumps({"index": 1, "paths": ["A/01.flac", "gone.flac", "A/03.flac"]}))
        pl = player.Player(queue_file=qfile, poll=False)
        self.assertEqual([e.track for e in pl.queue], [1, 3])
        self.assertEqual(pl.index, 1)  # the missing current track: the next one that is still there

    def test_restart_while_the_renderer_plays(self):
        """After a server restart the renderer still plays our URL: the track must stay ours, not "another source"."""
        qfile = Path(self.tmp.name) / "queue-restart.json"
        first = player.Player(queue_file=qfile, poll=False)
        first.select(self.dev.udn)
        first.play_tracks([1, 2, 3], 1)  # the renderer now plays Song 2 with ?e=<entry>
        first._save_queue()
        entries = [e.entry for e in first.queue]

        again = player.Player(queue_file=qfile, poll=False)  # the restart
        self.assertEqual([e.entry for e in again.queue], entries)  # same entry ids as before
        again.add([1], "end")
        self.assertGreater(again.queue[-1].entry, max(entries))  # new entries never reuse an id
        again.select(self.dev.udn)
        self.dev.transport, self.dev.rel, self.dev.dur = "PLAYING", 30, 200
        again._poll()
        s = again.state()
        self.assertFalse(s["external"])
        self.assertEqual((s["index"], s["track"]["title"]), (1, "Song 2"))

    def test_restart_from_an_older_queue_file(self):
        """Queue files without entry ids: the playing track is still recognized by its track id."""
        qfile = Path(self.tmp.name) / "queue-old.json"
        qfile.write_text(json.dumps({"index": 1, "paths": ["A/01.flac", "A/02.flac", "A/03.flac"]}))
        pl = player.Player(queue_file=qfile, poll=False)
        pl.device = self.dev
        self.dev.uri = f"http://127.0.0.1:{config.HTTP_PORT}/media/2.flac?e=987654"  # an id from before the restart
        self.dev.transport, self.dev.rel, self.dev.dur = "PLAYING", 30, 200
        pl._poll()
        s = pl.state()
        self.assertFalse(s["external"])
        self.assertEqual(s["track"]["title"], "Song 2")
        self.dev.uri = f"http://127.0.0.1:{config.HTTP_PORT}/media/3.flac?e=987655"  # another of our tracks, not the current one
        pl._poll()
        self.assertTrue(pl.state()["external"])

    def test_next_is_kept_across_a_restart(self):
        """Next changed the track but not the saved queue: after a restart the track before it was back."""
        with tempfile.TemporaryDirectory() as d:
            self.pl.queue_file = Path(d) / "queue.json"
            self.pl._save_queue()
            before = self.pl.state()["queue_version"]
            self.pl.next()
            self.assertGreater(self.pl.state()["queue_version"], before, "an open queue is read again")
            self.pl._save_queue()
            self.assertEqual(player.Player(queue_file=self.pl.queue_file, poll=False).index, 1)

    def test_entry_ids_are_never_given_twice(self):
        """Each device's queue is restored on its own: one with low ids must not bring the count back down."""
        with tempfile.TemporaryDirectory() as d:
            high, low = Path(d) / "high.json", Path(d) / "low.json"
            top = self.pl.queue[-1].entry + 1000
            high.write_text(json.dumps({"index": 0, "paths": ["A/01.flac", "A/02.flac"], "entries": [top, top + 1]}))
            low.write_text(json.dumps({"index": 0, "paths": ["A/01.flac"], "entries": [top - 1]}))
            first = player.Player(queue_file=high, poll=False)
            player.Player(queue_file=low, poll=False)  # restored after it
            first.select(self.dev.udn)
            first.add([3, 3])
        ids = [e.entry for e in first.queue]
        self.assertEqual(len(set(ids)), len(ids), ids)

    def test_a_device_that_went_away_no_longer_plays(self):
        """A page closed or a streamer switched off while it played: it played for ever, so no new version was ever installed."""
        self.poll("PLAYING", 60)
        listen = self.pl.listen_id
        with mock.patch.dict(player._zones, {"gone": self.pl}, clear=True), mock.patch.object(self.dev, "call", side_effect=UpnpError("gone")):
            self.pl.poll_once()
            self.assertTrue(player.anything_plays(), "one poll without an answer: the network, perhaps")
            self.pl._silent_since -= player.GONE_SECONDS
            self.pl.poll_once()
            self.assertFalse(player.anything_plays())
        row = database.query("SELECT outcome FROM u.listens WHERE id = ?", (listen,))[0]
        self.assertEqual(row["outcome"], "stopped", "its listen is over")
        self.poll("PLAYING", 61)  # back: its own word again
        self.assertTrue(self.pl.state()["playing"])

    def test_the_state_does_not_read_the_whole_album(self):
        """It is asked for every second by every page."""
        with mock.patch.object(database, "get_album", side_effect=AssertionError("the whole album")):
            self.assertEqual(self.pl.state()["track"]["album"], "Album")

    def test_the_poll_thread_survives_an_error(self):
        pl = player.Player(poll=False)
        steps = []

        def step():
            steps.append(1)
            if len(steps) == 1:
                raise RuntimeError("the database was busy")
            raise SystemExit  # ends the loop for the test

        with mock.patch.object(pl, "_step", step), mock.patch.object(pl, "_next_poll", lambda: 0), self.assertRaises(SystemExit):
            pl._loop()
        self.assertEqual(len(steps), 2)

    def test_a_clock_that_is_set_back_while_it_is_read(self):
        """A seek or a pause sets it back, while the device's thread, which holds no lock then, works out when to look again."""
        clock, real = self.pl.clock, player.Window.spread

        def spread(window):
            clock.reset()
            return real(window)

        def heard():
            clock.observe((0, "x"), 10, time.time(), 0.01)

        with mock.patch.object(player.Window, "spread", spread):
            heard()
            self.assertTrue(0.3 <= self.pl._next_poll() <= 1.6)
            heard()
            self.assertAlmostEqual(self.pl._clock_json(True)["position"], 10.5, delta=0.3)
        self.assertIsNone(clock.window)

    def test_the_poll_thread_survives_an_error_about_when_to_look_again(self):
        pl = player.Player(poll=False)
        with (
            mock.patch.object(pl, "_next_poll", side_effect=[TypeError("odd"), 0]),
            mock.patch.object(player, "POLL_SECONDS", 0.01),
            mock.patch.object(pl, "_step", side_effect=[None, SystemExit]) as step,
            self.assertRaises(SystemExit),
        ):
            pl._loop()
        self.assertEqual(step.call_count, 2)

    def then(self, name, act):
        """`name` of the player does what it does, and in that very moment `act` comes, as from another request. Once."""
        real, done = getattr(self.pl, name), []

        def both(*args, **more):
            out = real(*args, **more)
            if not done:
                done.append(1)
                act()
            return out

        return mock.patch.object(self.pl, name, both)

    def test_another_track_is_chosen_just_before_the_last_one_goes_on_at_its_place(self):
        self.poll("TRANSITIONING", 0)
        with mock.patch.object(player.time, "sleep"), mock.patch.object(player.threading, "Thread") as thread:
            self.pl._seek_once_playing(100)
            goes_on, real = thread.call_args.kwargs["target"], self.pl._seek_to
            self.dev.transport = self.pl.transport = "PLAYING"

            def seek(*args, **more):
                self.pl.play_tracks([2], 0)
                real(*args, **more)

            with mock.patch.object(self.pl, "_seek_to", seek):
                goes_on()
        self.assertNotIn("Seek", self.dev.calls, "it begins at its start")
        self.assertIn("/media/2.", self.dev.uri)

    def test_music_chosen_in_the_moment_of_a_stop_plays(self):
        self.poll("PLAYING", 20)
        with self.then("_hold", lambda: self.pl.play_tracks([2], 0)):
            self.pl.stop()
        self.assertNotIn("Stop", self.dev.calls)
        self.assertEqual((self.dev.transport, self.pl.user_stopped), ("PLAYING", False))

    def test_music_chosen_in_the_moment_in_which_it_goes_to_sleep_plays(self):
        for name in ("_new_command", "_poll"):
            with self.subTest(name), mock.patch.object(streammagic, "supported", return_value=True), mock.patch.object(streammagic, "set_power") as power:
                self.pl.play_tracks([1], 0)
                self.poll("PLAYING", 20)
                self.pl.sleep.set(30)
                with self.then(name, lambda: self.pl.play_tracks([2], 0)):
                    self.pl.go_to_sleep()
                power.assert_not_called()
                self.assertEqual((self.dev.transport, self.pl.standby, self.pl.sleep.armed), ("PLAYING", False, False))

    def test_a_look_that_began_earlier_and_ends_later_says_nothing(self):
        """The device goes on to its next track between the two."""
        self.poll("PLAYING", 199)
        real, first = self.dev.call, self.dev.uri
        self.dev.dur = 200

        def call(service, action, **args):
            if action == "GetVolume" and self.dev.uri == first:
                e = self.pl.queue[1]
                self.dev.uri, self.dev.rel = first.split("/media/")[0] + f"/media/{e.track}.flac?e={e.entry}", 1
                self.pl._poll()
                self.assertEqual(self.pl.index, 1)
            return real(service, action, **args)

        self.dev.call = call
        self.pl._poll()
        self.assertEqual((self.pl.index, self.pl.position), (1, 1.0))

    def test_the_music_goes_elsewhere_while_the_device_is_put_to_sleep(self):
        self.poll("PLAYING", 20)
        with (
            mock.patch.object(streammagic, "supported", return_value=True),
            mock.patch.object(streammagic, "set_power") as power,
            self.then("_poll", lambda: self.pl._hand_over(stop=False)),
        ):
            self.pl.go_to_sleep()
        power.assert_not_called()
        self.assertEqual((self.pl._slept, self.pl.sleep.armed), (None, False), "nothing of ours is there any more: the timer went with the music")

    def test_a_look_that_fails_after_a_later_one_went_well(self):
        self.poll("PLAYING", 20)
        real, n = self.dev.call, []

        def call(service, action, **args):
            if action == "GetPositionInfo" and not n:
                n.append(1)
                self.pl.poll_once()  # a button's look, which gets its answer
                raise UpnpError("timed out")
            return real(service, action, **args)

        self.dev.call = call
        self.pl.poll_once()
        self.assertEqual((self.pl.connected, self.pl.error), (True, ""))

    def test_what_is_turned_off_or_taken_while_it_is_looked_at(self):
        pl = self.pl

        class Once:
            """An attribute that is there for the first look only, as when another thread takes it away right after."""

            def __init__(self, first, then=None):
                self.all = [first]
                self.then = then

            def __get__(self, *_):
                return self.all.pop() if self.all else self.then

            def __set__(self, *_):
                pass

        for name in ("due", "given_up"):
            with self.subTest(name):
                sleep = type("Timer", (type(pl.sleep),), {"at": Once(1.0)})(pl)
                self.assertTrue(getattr(sleep, name)())
        with mock.patch.object(type(pl), "_group", Once((frozenset(), time.time())), create=True):
            self.assertFalse(pl._group_moved("STOPPED", "http://x/"))
        pl.play_tracks([1, 2, 1], 2)
        uri = f"http://127.0.0.1/media/{pl.queue[2].track}.flac?e={pl.queue[2].entry}"
        whole, shorter = pl.queue, pl.queue[:1]
        with mock.patch.object(type(pl), "queue", Once(whole, shorter), create=True):
            self.assertEqual(pl._queue_pos(uri), 2)

    def test_another_wax_player_on_the_same_device_is_another_source(self):
        """Two servers of the house, the second one restored from the first one's backup: the same port, the same queue."""
        ours = self.dev.uri
        self.assertIn(f"127.0.0.1:{config.HTTP_PORT}/media/1.", ours)
        self.dev.uri = ours.replace("127.0.0.1", "10.0.0.99")  # the same track of the same queue, from the other server
        self.dev.calls.clear()
        self.assertTrue(self.poll("PLAYING", 100)["external"])
        self.assertTrue(self.poll("PLAYING", 198)["external"])
        self.poll("STOPPED", 0)  # its track ends: the other server goes on with its queue, this one keeps quiet
        self.assertEqual([c for c in self.dev.calls if not c.startswith("Get")], [])
        self.dev.uri = ours
        self.assertFalse(self.poll("PLAYING", 10)["external"])

    def _second(self):
        other = ScriptedRenderer(udn="uuid:other", host="10.0.0.21")
        streammagic._known[other.udn] = False
        player._action_cache[other.udn] = {"SetAVTransportURI", "Play"}
        with renderers._lock:
            renderers._devices[other.udn] = other
        self.addCleanup(lambda: renderers._devices.pop(other.udn, None))
        return other

    def test_the_queue_moves_with_the_device_while_playing(self):
        self.pl.next()
        self.poll("PLAYING", 90)
        other = self._second()
        with mock.patch.object(self.pl, "_seek_once_playing") as seek:
            s = self.pl.select(other.udn)
        self.assertEqual(self.dev.transport, "STOPPED", "the previous device stops")
        self.assertEqual(other.calls[:2], ["SetAVTransportURI", "Play"])
        self.assertIn("/media/2.flac", other.uri)
        seek.assert_called_once_with(90)
        self.assertEqual((s["queue_length"], s["index"], s["track"]["title"]), (3, 1, "Song 2"))

    def test_a_paused_track_waits_on_the_new_device(self):
        self.poll("PAUSED_PLAYBACK", 40)
        other = self._second()
        s = self.pl.select(other.udn)
        self.assertEqual(self.dev.transport, "STOPPED")
        self.assertEqual(other.calls, ["SetAVTransportURI"], "loaded, not played")
        self.assertEqual((s["queue_length"], s["playing"], s["track"]["title"]), (3, False, "Song 1"))
        other.call(AVT, "GetTransportInfo")
        self.pl._poll()
        self.assertFalse(self.pl.state()["external"], "the new device holds our track")

    def test_another_source_is_left_alone_when_moving(self):
        self.dev.transport, self.dev.uri = "PLAYING", "http://radio.example/stream"
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])
        other = self._second()
        calls = len(self.dev.calls)
        s = self.pl.select(other.udn)
        self.assertNotIn("Stop", self.dev.calls[calls:], "the radio on the previous device goes on")
        self.assertEqual(other.calls, [])
        self.assertEqual(s["queue_length"], 3, "the queue is kept")


class FakeStreamMagic(http.server.BaseHTTPRequestHandler):
    """/smoip/system/info, /smoip/zone/play_state (from .play_state), /smoip/zone/play_control and volume (recorded), a cover."""

    play_state: dict = {}
    controls: list[str] = []
    volumes: list[int] = []
    power = True

    def log_message(self, *args):
        pass

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        if url.path == "/cover.jpg":
            body, ctype = b"\xff\xd8\xfffake-jpeg", "image/jpeg"
        else:
            if url.path == "/smoip/system/info":
                data = {"udn": "uuid:sm", "name": "Evo"}
            elif url.path == "/smoip/zone/play_state":
                data = FakeStreamMagic.play_state
            elif url.path == "/smoip/zone/state":
                FakeStreamMagic.volumes += [int(v) for v in urllib.parse.parse_qs(url.query).get("volume_percent", [])]
                data = {"power": FakeStreamMagic.power, "volume_percent": FakeStreamMagic.volumes[-1] if FakeStreamMagic.volumes else 0}
            elif url.path == "/smoip/zone/play_control":
                FakeStreamMagic.controls.append(urllib.parse.parse_qs(url.query)["action"][0])
                data = {}
            else:
                self.send_error(404)
                return
            body, ctype = json.dumps({"zone": "ZONE1", "data": data}).encode(), "application/json"
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class OtherSourceTest(unittest.TestCase):
    """The device plays something wax-player did not send (radio, Spotify...): the bar shows it, controls go to it."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS, streammagic.PORT, player.player)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE = "127.0.0.1", root / "settings.json"
        player.POLL_SECONDS = 3600
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                  " VALUES (1, 'A/01.flac', 'A', 0, 0, 'Song 1', 'Artist', 'Album', 1, 200, 1)")  # fmt: skip
        c.commit()
        cls.fake = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeStreamMagic)
        streammagic.PORT = cls.fake.server_address[1]
        threading.Thread(target=cls.fake.serve_forever, daemon=True).start()
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.fake.shutdown()
        cls.httpd.shutdown()
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS, streammagic.PORT, player.player = cls.saved
        cls.tmp.cleanup()

    def setUp(self):
        self.dev = ScriptedRenderer(udn="uuid:sm", host="127.0.0.1")
        streammagic._known.pop(self.dev.udn, None)
        self.pl = player.Player(poll=False)
        self.pl.device = self.dev
        player.player = self.pl
        FakeStreamMagic.controls = []
        FakeStreamMagic.volumes = []
        FakeStreamMagic.power = True
        FakeStreamMagic.play_state = {
            "state": "play",
            "position": 42,
            "metadata": {"source": "IR", "name": "Internet Radio", "title": "Morning Show", "artist": "FIP",
                         "art_url": f"http://127.0.0.1:{streammagic.PORT}/cover.jpg", "duration": 0},
        }  # fmt: skip

    def test_volume_goes_through_streammagic(self):
        # the Evo halves UPnP SetVolume; its own API sets the level the device shows
        self.pl.set_volume(42)
        self.assertEqual(FakeStreamMagic.volumes, [42])
        self.assertNotIn("SetVolume", self.dev.calls)
        self.pl.set_volume(150)
        self.assertEqual(FakeStreamMagic.volumes[-1], 100)

    def test_volume_limit_per_device(self):
        renderers.set_max_volume(self.dev.udn, 50)
        try:
            self.pl.set_volume(80)
            self.assertEqual(FakeStreamMagic.volumes[-1], 50)
            self.pl.set_volume(30)
            self.assertEqual(FakeStreamMagic.volumes[-1], 30)
            self.assertEqual(self.pl.state()["max_volume"], 50)
            self.assertEqual(renderers.max_volume("uuid:another"), 100)  # per device
            with self.assertRaises(ValueError):
                renderers.set_max_volume(self.dev.udn, 0)
        finally:
            renderers.set_max_volume(self.dev.udn, 100)  # 100 removes the limit
        self.assertNotIn(self.dev.udn, renderers.load_settings().get("max_volume", {}))
        self.pl.set_volume(80)
        self.assertEqual(FakeStreamMagic.volumes[-1], 80)

    def test_connected_only_while_the_device_answers(self):
        self.assertFalse(self.pl.state()["connected"])  # not polled yet
        self.assertFalse(self.pl.state()["can_volume"])
        self.pl.poll_once()
        self.assertTrue(self.pl.state()["connected"])
        self.assertTrue(self.pl.state()["can_volume"])
        with mock.patch.object(self.dev, "call", side_effect=UpnpError("Scripted unreachable")):
            self.pl.poll_once()
        self.assertFalse(self.pl.state()["connected"])
        self.assertFalse(self.pl.state()["can_volume"])  # no volume control without the device
        self.assertIn("Scripted unreachable", self.pl.state()["error"])
        self.pl.poll_once()
        self.assertTrue(self.pl.state()["connected"])
        self.assertEqual(self.pl.state()["error"], "")  # answering again clears the poll's own error
        self.pl.error = "Could not play this track"  # an action's error is not the poll's: it stays
        self.pl.poll_once()
        self.assertEqual(self.pl.state()["error"], "Could not play this track")
        self.pl.error = ""
        FakeStreamMagic.power = False  # standby: still on the network, but nothing would be heard
        self.pl.poll_once()
        self.assertFalse(self.pl.state()["connected"])
        self.assertTrue(self.pl.state()["standby"])
        self.assertFalse(self.pl.state()["can_volume"])
        FakeStreamMagic.power = True
        self.pl.poll_once()
        self.assertTrue(self.pl.state()["connected"])
        self.assertFalse(self.pl.state()["standby"])

    def test_volume_on_other_renderers_uses_upnp(self):
        dev = ScriptedRenderer(udn="uuid:other", host="127.0.0.2")  # nothing answers StreamMagic there
        streammagic._known[dev.udn] = False
        self.pl.device = dev
        self.pl.set_volume(42)
        self.assertIn("SetVolume", dev.calls)
        self.assertEqual(FakeStreamMagic.volumes, [])

    def test_radio_is_shown(self):
        self.dev.transport, self.dev.uri = "STOPPED", ""  # UPnP knows nothing about the radio
        self.pl._poll()
        s = self.pl.state()
        self.assertTrue(s["external"])
        self.assertTrue(s["playing"])  # the device plays: the button shows pause
        self.assertEqual((s["now"]["title"], s["now"]["artist"], s["now"]["source"]), ("Morning Show", "FIP", "Internet Radio"))
        self.assertEqual(s["position"], 42)
        self.assertIsNone(s["track"])
        self.assertTrue(s["has_next"] and s["has_previous"])
        with (
            mock.patch.object(ssdp, "is_at_home", return_value=True),  # where the pretend one is
            urllib.request.urlopen(f"{self.base}/api/player/art?v={s['now']['art']}") as r,  # the cover, via the server
        ):
            self.assertEqual((r.headers["Content-Type"], r.read()), ("image/jpeg", b"\xff\xd8\xfffake-jpeg"))

    def test_controls_go_to_the_device(self):
        self.pl._poll()
        self.pl.pause()
        FakeStreamMagic.play_state["state"] = "pause"
        self.pl._poll()
        self.assertFalse(self.pl.state()["playing"])
        self.pl.resume()
        self.pl.next()
        self.pl.previous()
        self.assertEqual(FakeStreamMagic.controls, ["pause", "play", "next", "previous"])
        self.assertNotIn("Pause", self.dev.calls)  # not through UPnP

    def test_idle_device_is_not_another_source(self):
        FakeStreamMagic.play_state = {"state": "stop", "metadata": {}}
        self.pl._poll()
        s = self.pl.state()
        self.assertFalse(s["external"])
        self.assertIsNone(s["now"])
        with self.assertRaises(urllib.error.HTTPError):
            urllib.request.urlopen(f"{self.base}/api/player/art")

    def test_back_to_our_queue(self):
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])
        self.pl.play_tracks([1], 0)  # wax-player takes over
        self.dev.transport, self.dev.rel, self.dev.dur = "PLAYING", 5, 200
        self.pl._poll()
        s = self.pl.state()
        self.assertFalse(s["external"])
        self.assertIsNone(s["now"])
        self.assertEqual(s["track"]["title"], "Song 1")


class QueueRulesTest(PlayerLogicTest):
    """What plays next, what is kept across a restart, and what an order that cannot be followed leaves alone."""

    def now(self):
        return [e.track for e in self.pl.queue], self.pl.index

    def refused(self, words, call, *a):
        before = self.now()
        with self.assertRaisesRegex(UpnpError, words):
            call(*a)
        self.assertEqual(self.now(), before)

    def loaded(self, data):
        """A player started with this queue file."""
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        f = Path(tmp.name) / "q.json"
        f.write_text(data if isinstance(data, str) else json.dumps(data))
        return player.Player(queue_file=f, poll=False)

    PATHS = ["A/01.flac", "A/02.flac", "A/03.flac"]

    def test_a_queue_file_that_cannot_be_read_gives_an_empty_queue(self):
        again = self.loaded("{")
        self.assertEqual((again.queue, again.index), ([], -1))

    def test_entries_and_names_that_do_not_fit_the_paths_are_not_believed(self):
        old = self.loaded({"paths": [*self.PATHS, 7], "entries": [1], "by": ["someone"], "index": "x", "ears": 5, "guests": 3})
        self.assertEqual([e.track for e in old.queue], [1, 2, 3])
        self.assertEqual(old.index, -1)
        self.assertEqual({e.by for e in old.queue}, {"main"})
        self.assertEqual(len({e.entry for e in old.queue}), 3)
        self.assertFalse(any(e.uncounted or e.ear for e in old.queue))

    def test_the_place_is_brought_inside_what_is_left(self):
        again = self.loaded({"paths": ["A/01.flac", "gone.flac"], "index": 1, "repeat": "sometimes", "shuffle": "yes"})
        self.assertEqual(([e.track for e in again.queue], again.index, again.repeat, again.shuffle), ([1], 0, "off", False))

    def test_what_was_chosen_is_kept(self):
        again = self.loaded({"paths": self.PATHS, "entries": [41, 42, 43], "index": 2, "repeat": "all", "shuffle": True, "original": [43, 42, 41, "x"],
                             "ended": True, "guests": [42]})  # fmt: skip
        self.assertEqual((again.index, again.repeat, again.shuffle, again.ended), (2, "all", True, True))
        self.assertEqual(again._original, [43, 42, 41])
        self.assertEqual([e.uncounted for e in again.queue], [False, True, False])

    def test_a_player_that_never_had_anything_writes_no_file(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        f = Path(tmp.name) / "sub" / "q.json"
        empty = player.Player(queue_file=f, poll=False)
        empty._saved_version = -1
        empty._save_queue()
        self.assertFalse(f.exists())

    def test_a_queue_that_cannot_be_saved_is_said_and_tried_again(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.pl.queue_file = Path(tmp.name) / "q.json"
        with mock.patch.object(Path, "write_text", side_effect=OSError(28, "No space left")):
            self.pl._save_queue()
        self.assertIn("could not save the queue", self.pl.error)
        self.pl._save_queue()
        self.assertEqual(json.loads(self.pl.queue_file.read_text())["paths"], self.PATHS)

    def test_an_older_save_does_not_write_over_a_newer_one(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.pl.queue_file = Path(tmp.name) / "q.json"
        self.pl._saved_version = self.pl.version + 1
        self.pl._save_queue()
        self.assertFalse(self.pl.queue_file.exists())

    def test_what_plays_next_under_each_repeat(self):
        pl = self.pl
        self.assertEqual(pl._next_pos(), 1)
        pl.index = 2
        self.assertIsNone(pl._next_pos())
        pl.repeat = "all"
        self.assertEqual(pl._next_pos(), 0)
        pl.repeat = "one"
        self.assertEqual(pl._next_pos(), 2)
        with mock.patch.object(pl.sleep, "ends_here", return_value=True):
            self.assertIsNone(pl._next_pos())
            self.assertEqual(pl._next_pos(sleep=False), 2)
        pl.index = -1
        self.assertIsNone(pl._next_pos())
        pl.queue, pl.repeat = [], "all"
        self.assertIsNone(pl._over_again())

    def test_next_at_the_end_says_so_and_stays(self):
        self.pl.play_tracks([1, 2, 3], 2)
        self.refused("end of the queue", self.pl.next)
        self.pl.repeat = "all"
        self.assertEqual(self.pl.next()["index"], 0)

    def test_nothing_to_play_and_albums_that_are_not_there(self):
        self.refused("nothing to play", self.pl.play_tracks, [])
        self.refused("nothing to add", self.pl.add, [])
        self.refused("album not found", self.pl.play_album, 99)
        self.refused("album not found", self.pl.add_album, 99)

    def test_an_album_from_the_track_that_was_asked_for(self):
        self.assertEqual(self.pl.play_album(1, track_id=3)["index"], 2)
        self.assertEqual(self.pl.play_album(1, 1, track_id=999)["index"], 1)
        self.pl.add_album(1, "next")
        self.assertEqual(self.now(), ([1, 2, 1, 2, 3, 3], 1))

    def test_a_place_outside_the_queue_moves_nothing(self):
        for call, args in ((self.pl.remove, (3,)), (self.pl.remove, (-1,)), (self.pl.jump, (3,)), (self.pl.move, (0, 3)), (self.pl.move, (-1, 0))):
            self.refused("no such queue entry", call, *args)
        for call, args in ((self.pl.remove, (0, 999999999)), (self.pl.jump, (0, 999999999)), (self.pl.move, (0, 1, 999999999))):
            self.refused("no longer in the queue", call, *args)
        self.refused("is playing", self.pl.remove, 0)
        self.refused("is playing", self.pl.move, 0, 1, self.pl.queue[0].entry)

    def test_a_track_named_by_its_number_is_moved_from_where_it_is_and_never_past_the_one_that_plays(self):
        self.pl.play_tracks([1, 2, 3], 1)
        first, _, last = (e.entry for e in self.pl.queue)
        self.pl.move(2, 0, last)  # the list of a moment ago said place 2: two up, but not past the one that plays
        self.assertEqual(self.now(), ([1, 2, 3], 1))
        self.pl.move(0, 2, first)
        self.assertEqual(self.now(), ([1, 2, 3], 1))
        self.pl.move(0, 2)  # by places, as older clients ask
        self.assertEqual(self.now(), ([2, 3, 1], 0))

    def test_taking_a_track_out_before_the_one_that_plays_keeps_it_playing(self):
        self.pl.play_tracks([1, 2, 3], 1)
        self.pl.remove(0)
        self.assertEqual(self.now(), ([2, 3], 0))

    def test_shuffle_off_puts_the_order_back_and_the_added_ones_last(self):
        self.pl.play_tracks([1, 2, 3], 0)
        with mock.patch.object(player.random, "shuffle", lambda x: x.reverse()):
            self.pl.set_shuffle(True)
        self.assertEqual(self.now(), ([1, 3, 2], 0))
        self.pl.add([1])
        self.pl.jump(1)
        self.pl.set_shuffle(False)
        self.assertEqual(self.now(), ([1, 2, 3, 1], 2))
        self.assertEqual(self.pl.set_shuffle(False)["index"], 2)

    def test_back_goes_to_the_start_first_then_to_the_track_before(self):
        self.pl.play_tracks([1, 2, 3], 1)
        self.poll("PLAYING", 60)
        self.assertEqual(self.pl.previous()["index"], 1)
        self.assertIn("Seek", self.dev.calls)
        self.poll("PLAYING", 1)
        self.assertEqual(self.pl.previous()["index"], 0)

    def test_back_at_the_start_without_a_history_goes_to_the_start_of_the_track(self):
        self.poll("PLAYING", 1)
        with mock.patch.object(player.history, "previous_playable", return_value=None):
            self.dev.calls.clear()
            s = self.pl.previous()
        self.assertEqual((s["index"], self.now()[0]), (0, [1, 2, 3]))
        self.assertIn("Seek", self.dev.calls)

    def test_a_history_entry_that_left_the_library_is_not_played(self):
        for listen in (None, {"track_id": None}):
            with mock.patch.object(player.history, "get", return_value=listen):
                self.refused("no longer in the library", self.pl.play_history, 7)

    def test_a_queue_for_a_guest_outside_holds_only_so_many(self):
        self.pl.whose = "sam"
        with mock.patch.object(player, "MOST_OUTSIDE", 3):
            self.refused("from outside", self.pl.add, [1])
        self.assertEqual(self.pl._reason(OSError(2, "No such file", "/secret/path")), "No such file")
        self.assertEqual(self.pl._reason(OSError()), "OSError")

    def test_a_profile_that_signed_in_takes_the_queue_as_its_own(self):
        before = self.pl.version
        self.pl.listens_as("sam")
        self.assertEqual({e.by for e in self.pl.queue}, {"sam"})
        self.assertIsNone(self.pl.listen_entry)
        self.assertGreater(self.pl.version, before)
        version = self.pl.version
        self.pl.listens_as("sam")
        self.assertEqual(self.pl.version, version)


class TurnsRulesTest(PlayerLogicTest):
    """While people take turns: who may add and skip, and that a Stop is not undone."""

    def setUp(self):
        super().setUp()
        self.poll("PLAYING", 100)
        self.pl.begin_turns()
        self.pl.joins(1)

    def add(self, track=2, most=2):
        return self.pl.guest_adds(track, 1, "main", most)

    def test_only_who_takes_turns_adds_and_only_songs_that_are_there(self):
        with self.assertRaisesRegex(UpnpError, "take no turns"):
            self.pl.guest_adds(1, 2, "main", 5)
        with self.assertRaisesRegex(UpnpError, "not in the library"):
            self.add(999)
        self.assertEqual(len(self.pl.queue), 3)

    def test_only_so_many_of_ones_songs_wait(self):
        self.assertIsNotNone(self.add())
        self.assertIsNotNone(self.add())
        self.assertIsNone(self.add())
        self.assertEqual(len(self.pl.queue), 5)

    def test_shuffle_rests_while_turns_are_taken(self):
        with self.assertRaisesRegex(UpnpError, "takes? turns|take turns"):
            self.pl.set_shuffle(True)
        self.assertFalse(self.pl.shuffle)

    def test_a_guest_skips_only_the_song_that_plays_and_not_after_a_pause(self):
        current = self.pl.queue[0].entry
        self.assertFalse(self.pl.guest_skips(current + 999))
        self.pl._silenced = time.time()
        self.assertFalse(self.pl.guest_skips(current))
        self.assertEqual(self.pl.index, 0)
        self.pl._silenced = 0.0
        self.assertTrue(self.pl.guest_skips(current))
        self.assertEqual(self.pl.index, 1)

    def test_nothing_to_skip_to_or_nothing_playing(self):
        self.pl.play_tracks([1], 0)
        self.poll("PLAYING", 100)
        self.assertFalse(self.pl.guest_skips(self.pl.queue[0].entry))
        self.pl.transport = "PAUSED_PLAYBACK"
        self.assertFalse(self.pl.guest_skips(self.pl.queue[0].entry))

    def test_a_song_added_just_after_the_end_starts_unless_the_device_refuses(self):
        self.pl.play_tracks([1], 0)
        self.pl.ended, self.pl._ran_out, self.pl._silenced = True, time.monotonic(), 0.0
        self.pl.transport = self.dev.transport = "STOPPED"
        real = self.refuse("SetAVTransportURI")
        self.assertIsNotNone(self.add())
        self.assertIn("refused", self.pl.error)
        self.assertTrue(self.pl.user_stopped)
        self.assertEqual(self.pl.index, 0)
        self.dev.call = real
        self.pl.ended, self.pl._ran_out = True, time.monotonic()
        self.pl._silenced = time.time()
        self.dev.calls.clear()
        self.assertIsNotNone(self.add())
        self.assertNotIn("SetAVTransportURI", self.dev.calls, "somebody pressed Stop")

    def test_the_turns_go_to_those_who_are_there(self):
        self.add()
        self.pl.takes_turns_with({2})
        self.assertFalse(self.pl._takes_part(1))
        self.assertTrue(self.pl._takes_part(2))
        self.assertEqual([e.track for e in self.pl.queue], [1, 2, 3])
        self.pl.leaves(9)
        self.pl.end_turns()
        self.pl.takes_turns_with({3})
        self.pl.end_turns()
        self.assertIsNone(self.pl.turns)
        self.assertFalse(self.pl.guest_skips(self.pl.queue[0].entry))


for cls in (QueueRulesTest, TurnsRulesTest):
    for name in [n for n in vars(PlayerLogicTest) if n.startswith("test_")]:
        setattr(cls, name, None)


class IdleAndSilentTest(PlayerLogicTest):
    """A device that plays nothing goes to sleep, and a track it stays silent on is passed over, only when nobody else had a say."""

    def idle(self, minutes=5):
        """One look at an idle device with a standby, then one that many minutes later. Whether it was sent to sleep."""
        clock = [1000.0]
        self.pl.connected = True
        with mock.patch.object(streammagic, "known", return_value=True), mock.patch.object(renderers, "idle_sleep", return_value=minutes), \
                mock.patch.object(player.time, "time", lambda: clock[0]), mock.patch.object(self.pl, "go_to_sleep") as slept:  # fmt: skip
            self.pl._quiet_since = None
            self.pl._sleep_if_idle()
            clock[0] += 299
            self.pl._sleep_if_idle()
            early = slept.called
            clock[0] += 2
            self.pl._sleep_if_idle()
        self.assertFalse(early, "not before its minutes")
        return slept.called

    def test_it_sleeps_after_its_idle_minutes_and_not_while_it_plays(self):
        self.poll("PLAYING", 100)
        self.assertFalse(self.idle())
        self.poll("PAUSED_PLAYBACK", 100)
        self.assertTrue(self.idle())
        self.assertFalse(self.idle(minutes=0), "never")
        self.pl.standby = True
        self.assertFalse(self.idle())

    def test_a_device_that_refuses_to_sleep_is_said(self):
        self.poll("PAUSED_PLAYBACK", 100)
        self.pl.connected = True
        with mock.patch.object(streammagic, "known", return_value=True), mock.patch.object(renderers, "idle_sleep", return_value=1), \
                mock.patch.object(self.pl, "go_to_sleep", side_effect=UpnpError("no")):  # fmt: skip
            self.pl._quiet_since = time.time() - 61
            self.pl._sleep_if_idle()
        self.assertEqual(self.pl.error, "sleep when idle: no")

    def test_a_silent_track_is_not_passed_over_after_a_stop_or_in_standby(self):
        for name in ("user_stopped", "external", "standby"):
            self.pl.play_tracks([1, 2, 3], 0)
            self.pl.transport = "STOPPED"
            setattr(self.pl, name, True)
            with self.pl.lock:
                self.pl._not_played(0.0)
                self.pl._not_played(1000.0)
            self.assertEqual(self.pl.index, 0, name)
            setattr(self.pl, name, False)

    def test_a_track_so_short_that_it_played_between_two_looks_is_not_called_unplayable(self):
        real = player._track
        for index, then in ((0, 1), (2, 2)):
            self.pl.play_tracks([1, 2, 3], index)
            self.pl.transport, self.pl.error = "STOPPED", None
            with mock.patch.object(player, "_track", lambda *a: real(*a) | {"duration": 1}), self.pl.lock:
                self.pl._not_played(10.0)
                self.pl._not_played(11.0)
            self.assertEqual(self.pl.index, then)
            self.assertEqual(self.pl._unplayable, [])


for name in [n for n in vars(PlayerLogicTest) if n.startswith("test_")]:
    setattr(IdleAndSilentTest, name, None)


if __name__ == "__main__":
    unittest.main()
