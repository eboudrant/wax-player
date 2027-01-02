"""Pause and Play on a device with two APIs (UPnP, which our music comes by, and its own) that refuses what makes no sense. A client that
paused, and again a moment later, was told "HTTP Error 400"."""

import contextlib
import threading
import time
import unittest
from unittest import mock

import test_player_logic as logic

from server import otherserver, player, streammagic
from server.upnp import device
from server.upnp.device import UpnpError


class Strict(logic.ScriptedRenderer):
    """Refuses to pause what is paused and to play what plays, on both APIs. Its own one refuses everything for music sent by UPnP."""

    def __init__(self):
        super().__init__(udn="uuid:strict")
        self.lags = None  # what its own API still says a moment after a change
        self.source = None  # another source: its state
        self.told: list[str] = []
        self.artist = ""
        self.title = "T"  # what its own API says plays
        self.refuses_but_does = False
        self.busy_until = 0.0  # after a pause or a play it refuses everything until then
        self.busy_for = 0.0
        self.late = None  # what UPnP still says of its state

    def call(self, service_type, action, **args):
        if action in ("Pause", "Play"):
            self.told.append(action)
            if time.time() < self.busy_until:
                raise UpnpError(f"{action} failed: Transition not available 701", "701")
            if (self.transport == "PLAYING") == (action == "Play"):
                raise UpnpError(f"{action} failed: Transition not available 701", "701")
        if action == "Pause":
            self.transport = "PAUSED_PLAYBACK"
            if self.refuses_but_does:
                raise UpnpError("Pause failed", "501")
        if action in ("Pause", "Play") and self.busy_for:
            self.busy_until = time.time() + self.busy_for
        if action == "GetTransportInfo" and self.late:
            return {"CurrentTransportState": self.late}
        return super().call(service_type, action, **args)

    def now(self, dev):
        state = self.source or self.lags or {"PLAYING": "play", "PAUSED_PLAYBACK": "pause"}.get(self.transport, "stop")
        return {
            "state": state,
            "title": self.title,
            "artist": self.artist,
            "album": "",
            "art_url": "",
            "source": "S",
            "position": 1.0,
            "duration": 0.0,
            "encoding": "",
        }

    def control(self, dev, action):
        self.told.append(f"own {action}")
        if not self.source or self.source == {"pause": "pause", "play": "play"}[action]:
            raise UpnpError(f"Strict refused {action} for what it plays now", "400")
        self.source = action


class PausePlayTest(logic.PlayerLogicTest):
    def setUp(self):
        self.dev = Strict()
        for p in (
            mock.patch.dict(streammagic._known, {self.dev.udn: True}),
            mock.patch.object(streammagic, "now_playing", self.dev.now),
            mock.patch.object(streammagic, "control", self.dev.control),
            mock.patch.object(streammagic, "set_power"),
            mock.patch.object(streammagic, "http_get", side_effect=AssertionError("a pretend device is not asked over the network")),
            mock.patch.object(streammagic, "zone", return_value={"standby": False, "volume_db": None, "volume_percent": None}),
            mock.patch.object(player, "LOOK_AGAIN", (0, 0)),
            mock.patch.object(player, "TRY_AGAIN", 0.01),
        ):
            p.start()
            self.addCleanup(p.stop)
        with logic.renderers._lock:
            logic.renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.poll("PLAYING", 20)
        self.dev.told.clear()
        self.settled()

    def settled(self):
        """Some seconds later: the last command is over, and both APIs would say the same."""
        self.pl._said, self.pl._switched_at = (self.pl._said[0], 0.0), 0.0

    # ── our own music ──

    def test_twice(self):
        for _ in range(2):
            self.assertFalse(self.pl.pause()["playing"])
        for _ in range(2):
            self.assertTrue(self.pl.resume()["playing"])
        self.assertEqual(self.dev.told, ["Pause", "Pause", "Play", "Play"], "always sent: the device knows best")

    def test_its_own_api_still_says_it_plays(self):
        self.dev.lags = "play"
        s = self.pl.pause()
        self.assertEqual((s["external"], s["playing"]), (False, False), "our own pause is not another source")
        self.pl.pause()
        self.assertTrue(self.pl.resume()["playing"])
        self.assertEqual(self.dev.told, ["Pause", "Pause", "Play"])

    def test_upnp_still_says_it_is_paused(self):
        """Its answer is late after a Play: a pause then is sent all the same."""
        self.pl.pause()
        self.dev.late = "PAUSED_PLAYBACK"
        self.assertFalse(self.pl.resume()["external"])
        self.pl.pause()
        self.assertEqual((self.dev.told, self.dev.transport), (["Pause", "Play", "Pause"], "PAUSED_PLAYBACK"))

    def test_a_track_just_started_and_the_device_still_says_stopped(self):
        self.dev.late = self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.pl._poll()
        self.pl.pause()
        self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")

    def test_refused_right_after_a_play_the_devices_word_is_not_enough(self):
        """Its answer can be from before: "paused", and the music starts a moment later."""
        no = UpnpError("no", "701")
        self.pl.pause()
        self.pl.resume()
        self.dev.late = "PAUSED_PLAYBACK"
        self.assertEqual(self.pl._so_already("pause", no, self.pl._file_state, self.pl._commands), "")
        self.settled()
        self.assertEqual(self.pl._so_already("pause", no, self.pl._file_state, self.pl._commands), "PAUSED_PLAYBACK")
        self.dev.late = None
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.dev.late = "STOPPED"
        self.assertEqual(self.pl._so_already("pause", no, self.pl._file_state, self.pl._commands), "", "a track just started, too")

    def test_a_clock_that_was_set_back_is_no_endless_try(self):
        self.pl.pause()
        now = time.time() - 3600
        tries = []

        def refuse(action):
            tries.append(action)
            if len(tries) > 100:
                raise AssertionError("for ever")
            raise UpnpError("no", "701")

        with (
            mock.patch.object(time, "time", lambda: now),
            mock.patch.object(player, "TRY_AGAIN", 0.3),
            mock.patch.object(time, "sleep"),
            self.assertRaises(UpnpError),
        ):
            self.pl._command("play", refuse, self.pl._file_state, self.pl._commands)
        self.assertLessEqual(len(tries), 10)

    def test_play_soon_after_a_pause(self):
        """A tap to pause and one to play, the second 0.2 to 3 s later: the music starts, whatever the device still says of the pause."""
        says = {
            "both agree": (None, None, "T"),
            "its own API is late": ("play", None, "T"),
            "and later than ever, but it names our track": ("play", None, "song 1"),
            "UPnP is late": (None, "PLAYING", "T"),
            "between the two": (None, "TRANSITIONING", "T"),
            "both are late": ("play", "PLAYING", "T"),
        }
        real = time.time
        for name, (self.dev.lags, late, self.dev.title) in says.items():
            for wait in (0.2, 0.5, 1, 2, 2.9) if self.dev.title == "T" else (0.2, 3, 9):
                clock = [real()]  # stands still but for the wait: on a busy machine 2.9 s would else become more than the 3 s that count
                with self.subTest(name, wait=wait), mock.patch.object(time, "time", lambda clock=clock: clock[0]):
                    self.dev.late, self.dev.transport = None, "PLAYING"
                    self.pl._poll()
                    self.dev.late = late
                    self.pl.pause()
                    self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")
                    for _ in range(2):  # the poll goes on meanwhile
                        clock[0] += wait / 2
                        self.pl._poll()
                    self.pl.resume()
                    self.assertEqual(self.dev.transport, "PLAYING")

    def test_as_it_was_seen_on_a_device(self):
        """Seen on a real one: for 0.4 to 1.2 s after a pause its own API still said that it plays, our paused track passed for another
        source that plays, and the next command went the wrong way."""
        real = time.time
        for passed in (0.0, 0.4, 0.8, 1.2):
            with self.subTest(passed=passed):
                self.dev.told.clear()
                self.dev.lags = "play"
                self.assertEqual((self.pl.pause()["playing"], self.pl.state()["external"]), (False, False))
                with mock.patch.object(time, "time", lambda passed=passed: real() + passed):
                    for _ in range(3):
                        self.pl._poll()
                        s = self.pl.state()
                        self.assertEqual((s["transport"], s["playing"], s["external"]), ("PAUSED_PLAYBACK", False, False))
                    self.assertFalse(self.pl.pause()["playing"], "a second tap on a page that is late")
                    self.dev.lags = None
                    for _ in range(3):
                        self.pl._poll()
                self.assertEqual((self.dev.told, self.dev.transport), (["Pause", "Pause"], "PAUSED_PLAYBACK"), "nothing starts it again by itself")
                self.assertTrue(self.pl.resume()["playing"])

    def test_on_a_slow_device_our_own_questions_do_not_use_up_the_time(self):
        clock = [time.time()]
        real = self.dev.call

        def call(*a, **args):
            clock[0] += 0.7
            return real(*a, **args)

        def now(dev):
            clock[0] += 0.7
            return {**self.dev.now(dev), "state": "play"}

        self.dev.source = None
        with mock.patch.object(time, "time", lambda: clock[0]), mock.patch.object(self.dev, "call", call), mock.patch.object(streammagic, "now_playing", now):
            zone = {"standby": False, "volume_db": None, "volume_percent": None}
            with mock.patch.object(streammagic, "zone", side_effect=lambda d: clock.__setitem__(0, clock[0] + 0.7) or zone):
                self.assertFalse(self.pl.pause()["external"])

    def test_a_track_that_started_meanwhile_is_not_stopped(self):
        def look():
            self.pl._started += 1  # the poll saw the end of the track too
            return "STOPPED"

        self.dev.transport = "STOPPED"
        with mock.patch.object(self.pl, "_file_state", look), mock.patch.object(self.pl, "_refresh"):
            self.pl.pause()
        self.assertFalse(self.pl.user_stopped)

    def test_a_pause_by_another_server_counts_too(self):
        self.pl.external, self.pl.other = True, mock.Mock()
        with mock.patch.object(otherserver, "tell"), mock.patch.object(self.pl, "_refresh"):
            self.pl.tell_other("pause", {})
        self.assertEqual(self.pl._said[0], "pause")
        self.assertLess(time.time() - self.pl._switched_at, 1)

    def test_play_while_the_device_is_still_busy_with_the_pause(self):
        for lags in (None, "play"):
            with self.subTest(lags=lags):
                self.dev.transport, self.dev.lags, self.dev.busy_for = "PLAYING", lags, 0.1
                self.dev.busy_until = 0.0
                self.pl._poll()
                self.dev.told.clear()
                self.pl.pause()
                self.assertTrue(self.pl.resume()["playing"])
                self.assertGreater(self.dev.told.count("Play"), 1)
                time.sleep(0.11)
                self.pl.pause()
                self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")
                time.sleep(0.11)

    def test_the_radio_refuses_a_play_right_after_a_pause(self):
        self.radio("play")
        self.pl.pause()
        real, tries = self.dev.control, []

        def control(dev, action):
            tries.append(action)
            if len(tries) < 3:
                raise UpnpError("busy", "400")
            real(dev, action)

        with mock.patch.object(streammagic, "control", control):
            self.pl.resume()
        self.assertEqual((tries, self.dev.source), (["play"] * 3, "play"))

    def test_another_command_meanwhile_is_the_last_word(self):
        self.pl.pause()
        tries = []

        def refuse(action):
            tries.append(action)
            self.pl._new_command()  # another client's
            raise UpnpError("busy", "701")

        self.assertIsNone(self.pl._command("play", refuse, self.pl._file_state, self.pl._commands))
        self.assertEqual(len(tries), 1)

    def test_two_that_cross_each_other_the_last_one_wins(self):
        """On a device that is slow to answer, and busy for a while after each command."""
        real = self.dev.call

        def slow(service_type, action, **args):
            time.sleep(0.02)
            return real(service_type, action, **args)

        for first, last, wanted in (("resume", "pause", "PAUSED_PLAYBACK"), ("pause", "resume", "PLAYING")):
            for gap in (0.0, 0.01, 0.03, 0.06, 0.1, 0.15):
                with self.subTest(first=first, gap=gap), mock.patch.object(self.dev, "call", slow):
                    self.dev.busy_for, self.dev.busy_until, self.dev.transport = 0.1, 0.0, "PLAYING" if first == "resume" else "PAUSED_PLAYBACK"
                    self.pl._poll()
                    getattr(self.pl, last)()  # what the first one then turns round
                    threads = [threading.Thread(target=self.quietly(getattr(self.pl, name))) for name in (first, last)]
                    before, until = self.pl._commands, time.monotonic() + 5
                    threads[0].start()
                    while self.pl._commands == before and time.monotonic() < until:
                        time.sleep(0.001)  # its number, or a busy machine may begin with the other one
                    time.sleep(gap)
                    threads[1].start()
                    for t in threads:
                        t.join()
                    self.assertEqual(self.dev.transport, wanted)
                    time.sleep(0.11)

    def test_a_pause_waits_until_the_device_has_answered_the_play(self):
        self.pl.pause()
        real, threads, sent = self.dev.call, [], []

        def call(service_type, action, **args):
            sent.append(action)
            if action == "Play":
                threads.append(threading.Thread(target=self.pl.pause))
                threads[0].start()
                time.sleep(0.05)
                self.assertNotIn("Pause", sent, "else its refusal is judged by a device that is about to play")
            return real(service_type, action, **args)

        with mock.patch.object(self.dev, "call", call):
            self.pl.resume()
            threads[0].join()
        self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")

    def test_a_later_command_does_not_wait_for_all_the_looks(self):
        looks = []

        def look():
            looks.append(True)
            self.pl._new_command()
            return "PLAYING"

        self.assertEqual(self.pl._so_already("pause", UpnpError("no", "701"), look, self.pl._commands), "")
        self.assertEqual(len(looks), 1)

    def test_a_pause_while_a_track_is_being_started(self):
        """Not between the two requests of a start: the device would take it before the Play."""
        real, threads = self.dev.call, []

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "SetAVTransportURI":
                self.dev.transport = "STOPPED"
                threads.append(threading.Thread(target=self.quietly(self.pl.pause)))
                threads[0].start()
                time.sleep(0.05)
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.pl.play_tracks([1, 2, 3], 1)
            threads[0].join()
        self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")

    def test_sleep_another_device_and_a_tap_on_a_track_are_later_commands_too(self):
        with mock.patch.object(self.pl, "_refresh"), mock.patch.object(self.pl, "_play_at", return_value={}):
            for do in (self.pl.go_to_sleep, self.pl._hand_over):
                before = self.pl._commands
                do()
                self.assertGreater(self.pl._commands, before)
            self.pl.play_tracks([1, 2, 3], 0)
            numbers = []
            with mock.patch.object(self.pl, "wake", side_effect=lambda: numbers.append(self.pl._commands)):
                before = self.pl._commands
                self.pl.jump(1)
            self.assertEqual(numbers, [before + 1], "numbered as it comes, not after the device woke up")

    def test_a_command_that_gave_way_tells_no_error(self):
        def refuse(action):
            self.pl._new_command()
            raise UpnpError("no", "701")

        self.settled()  # long after the opposite one: else it would be tried again
        self.dev.transport = "PLAYING"
        self.assertIsNone(self.pl._command("pause", refuse, self.pl._file_state, self.pl._commands))

    def test_a_stop_while_the_play_waits_for_the_player(self):
        self.pl.pause()
        self.dev.told.clear()
        real = self.pl._command

        def command(action, tell, state, number):
            def late(a):
                self.pl._new_command()  # it comes just before the play has the player
                return tell(a)

            return real(action, late, state, number)

        with mock.patch.object(self.pl, "_command", command):
            self.pl.resume()
        self.assertEqual(self.dev.told, [])

    def test_a_pause_not_taken_yet_goes_along_to_another_device(self):
        moved = []

        def call(service_type, action, **args):
            if action == "Pause":
                moved.append(self.pl._hand_over())
            return {}

        with mock.patch.object(self.dev, "call", call):
            self.pl.pause()
        self.assertEqual(moved[0]["mode"], "pause")
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.pl._poll()
        self.assertEqual(self.pl._hand_over()["mode"], "play")

    def test_a_pause_that_is_over_does_not_go_along(self):
        self.pl.pause()
        self.settled()
        self.dev.transport = "PLAYING"  # with the device's own button
        self.pl._poll()
        self.assertEqual(self.pl._hand_over()["mode"], "play")

    def test_a_pause_that_waited_behind_a_new_album_leaves_it_alone(self):
        self.dev.told.clear()
        real = self.pl._command

        def command(action, tell, state, number):
            def late(a):
                self.pl._new_command()
                return tell(a)

            return real(action, late, state, number)

        with mock.patch.object(self.pl, "_command", command):
            self.pl.pause()
        self.assertEqual(self.dev.told, [])

    @staticmethod
    def quietly(do):
        def run():
            with contextlib.suppress(UpnpError):
                do()

        return run

    def test_a_play_that_gave_way_to_a_stop_leaves_it_stopped(self):
        self.pl.pause()
        self.pl.user_stopped = True
        with mock.patch.object(self.pl, "_command", return_value=None):
            self.pl.resume()
        self.assertTrue(self.pl.user_stopped)

    def test_every_command_of_a_client_counts(self):
        with mock.patch.object(self.pl, "_refresh"), mock.patch.object(self.pl, "_play_at", return_value={}):
            for do in (self.pl.pause, self.pl.resume, self.pl.stop, self.pl.next, self.pl.previous, lambda: self.pl.play_tracks([1, 2], 0)):
                before = self.pl._commands
                do()
                self.assertEqual(self.pl._commands, before + 1)

    def test_a_poll_while_the_pause_waits_for_its_answer(self):
        real = self.dev.call
        self.dev.lags = "play"

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "Pause":
                self.pl._poll()
                self.assertFalse(self.pl.external)
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.assertFalse(self.pl.pause()["external"])

    def test_a_refused_pause_does_not_hide_another_source(self):
        with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaises(UpnpError):
            self.pl.pause()
        self.assertEqual(self.pl._switched_at, 0.0)

    def test_a_pause_as_the_next_track_starts_is_for_that_one(self):
        self.pl.last_playing_position = self.pl.duration
        self.dev.transport = "STOPPED"
        real, looked = self.pl._file_state, []

        def look():
            state = real()
            if not looked:
                looked.append(True)
                self.pl._poll()  # sees the end of the track, and starts the next one
            return state

        with mock.patch.object(self.pl, "_file_state", look):
            self.pl.pause()
        self.assertEqual((self.pl.index, self.dev.transport), (1, "PAUSED_PLAYBACK"))

    def test_paused_on_a_leftover_of_the_devices_own_queue(self):
        """The end of a track, the device goes on with an old one of its queue, and somebody pauses it there: nothing starts."""
        self.pl.last_playing_position = self.pl.duration
        self.dev.transport = "PAUSED_PLAYBACK"
        self.dev.uri = self.pl._item(2)[0]
        with mock.patch.object(self.pl, "_play_at") as start:
            self.pl._poll()
        start.assert_not_called()

    def test_a_stream_with_the_name_of_our_track(self):
        self.pl.pause()
        self.settled()
        self.dev.source, self.dev.title = "play", "Song 1"
        self.dev.artist = "Somebody Else"
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"], "another artist")
        self.dev.source, self.dev.artist = "pause", ""
        self.pl._poll()
        self.dev.source = "play"
        now = time.time() + player.NAMED + 1
        with mock.patch.object(time, "time", lambda: now):
            self.pl._poll()
        self.assertTrue(self.pl.state()["external"], "the same song, long after")

    def test_refused_right_after_a_start(self):
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 0)
        self.dev.late = "STOPPED"
        with (
            mock.patch.object(player, "SETTLES", 0.1),
            mock.patch.object(self.pl, "_file_state", return_value="PLAYING"),
            mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)),
            self.assertRaises(UpnpError),
        ):
            self.pl.pause()

    def test_a_poll_from_before_a_refused_pause_is_out_of_date(self):
        real, told = self.dev.call, []

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "GetTransportInfo" and not told:
                told.append(True)
                self.dev.transport = "PAUSED_PLAYBACK"  # its remote, and then a client says it too
                self.pl.pause()
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.pl._poll()
        self.assertFalse(self.pl.state()["playing"])

    def test_the_moment_is_short(self):
        self.assertLessEqual(player.SETTLES, 5, "an input switched on right after a pause is shown that much later")

    def test_a_pause_that_is_needed_is_never_left_out(self):
        self.pl.pause()
        self.dev.transport = "PLAYING"  # its remote, a moment ago: we have not seen it
        self.pl.pause()
        self.assertEqual((self.dev.told, self.dev.transport), (["Pause", "Pause"], "PAUSED_PLAYBACK"))

    def test_paused_on_the_device_while_we_think_it_plays(self):
        self.dev.transport = "PAUSED_PLAYBACK"
        self.assertFalse(self.pl.pause()["playing"])

    def test_refused_but_done(self):
        self.dev.refuses_but_does = True
        self.assertFalse(self.pl.pause()["playing"])

    def test_paused_between_two_tracks(self):
        self.pl.last_playing_position = self.pl.duration
        self.dev.transport = "STOPPED"
        self.pl.pause()
        self.pl._poll()
        self.assertEqual((self.dev.told, self.pl.state()["playing"]), (["Pause"], False), "the next track does not start")

    def test_play_on_what_plays_keeps_whose_music_it_is(self):
        before = [e.by for e in self.pl.queue]
        with mock.patch.object(player.profiles, "current", return_value="zed"), mock.patch.object(player.profiles, "chosen", side_effect=lambda p: p):
            self.pl.resume()
        self.assertEqual([e.by for e in self.pl.queue], before)

    def test_a_slow_device_is_not_asked_for_ever(self):
        asked = []
        with mock.patch.object(player, "LOOK_SECONDS", -1), mock.patch.object(self.pl, "_file_state", side_effect=lambda: asked.append(1) or "PLAYING"):
            with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaises(UpnpError):
                self.pl.pause()
        self.assertEqual(len(asked), 1)

    def test_a_refusal_that_matters_is_said(self):
        with mock.patch.object(self.dev, "call", side_effect=self.refusing(self.dev.call)), self.assertRaisesRegex(UpnpError, "Pause failed"):
            self.pl.pause()

    @staticmethod
    def refusing(real):
        def call(service_type, action, **args):
            if action == "Pause":
                raise UpnpError("Pause failed: Action failed 501", "501")
            return real(service_type, action, **args)

        return call

    def test_a_device_that_does_not_answer_is_not_asked_again(self):
        asked = []

        def silent(service_type, action, **args):
            asked.append(action)
            raise UpnpError("Strict unreachable")

        with mock.patch.object(self.dev, "call", silent), self.assertRaisesRegex(UpnpError, "unreachable"):
            self.pl.pause()
        self.assertEqual(asked, ["Pause"])

    def test_a_file_that_is_not_in_the_queue_any_more(self):
        self.dev.uri = "http://127.0.0.1:8780/media/99.flac?e=99"
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])
        self.pl.pause()
        self.pl.pause()
        self.settled()
        self.pl._poll()
        owners = [e.by for e in self.pl.queue]
        with mock.patch.object(player.profiles, "current", return_value="zed"), mock.patch.object(player.profiles, "chosen", side_effect=lambda p: p):
            self.pl.resume()
        self.assertEqual(self.dev.told, ["Pause", "Pause", "Play"])
        self.assertEqual([e.by for e in self.pl.queue], owners, "not our queue: it stays with who made it")

    def test_a_pause_as_an_album_starts_over_a_file_that_is_not_in_the_queue(self):
        """Not between the two requests of a start, whatever was on before: the music played on."""
        self.dev.uri = "http://127.0.0.1:8780/media/99.flac?e=99"
        self.pl._poll()
        self.assertTrue(self.pl._file_on)
        real, threads = self.dev.call, []

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "SetAVTransportURI":
                self.dev.transport = "STOPPED"
                threads.append(threading.Thread(target=self.quietly(self.pl.pause)))
                threads[0].start()
                time.sleep(0.05)
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.pl.play_tracks([1, 2, 3], 1)
            threads[0].join()
        self.assertEqual(self.dev.transport, "PAUSED_PLAYBACK")

    def test_the_radio_over_a_file_that_is_not_in_the_queue(self):
        self.dev.uri, self.dev.transport = "http://127.0.0.1:8780/media/99.flac?e=99", "PAUSED_PLAYBACK"
        self.dev.source = "play"
        self.pl._poll()
        self.pl.pause()
        self.pl.resume()
        self.assertEqual(self.dev.told, ["own pause", "own play"], "the radio again, not the old file under it")

    def test_the_music_of_another_server_that_does_not_answer(self):
        self.dev.uri = "http://192.0.2.9:8780/media/7.flac?e=3"
        with mock.patch.object(otherserver, "follow", return_value=None):
            self.pl._poll()
            self.pl.pause()
            self.pl.resume()
        self.assertEqual(self.dev.told, ["Pause", "Play"])

    def test_the_answer_does_not_wait_for_the_questions(self):
        asked = []
        real = self.dev.call

        def call(service_type, action, **args):
            asked.append(action)
            return real(service_type, action, **args)

        self.pl._wake.clear()
        now = time.time() + 30
        with mock.patch.object(self.dev, "call", call), mock.patch.object(time, "time", lambda: now), mock.patch.object(self.pl.lev, "cancel") as cancel:
            s = self.pl.pause()
        self.assertEqual((asked, s["playing"], s["transport"]), (["Pause"], False, "PAUSED_PLAYBACK"))
        self.assertTrue(self.pl._wake.is_set(), "the poll comes right after")
        self.assertAlmostEqual(s["position"], 50, delta=2, msg="where it is now, not where the last poll saw it")
        self.assertIsNone(self.pl.clock.position(now), "a Play before that poll does not go on from the old clock")
        cancel.assert_called()

    def test_a_pause_that_was_not_the_last_word_is_not_answered_as_one(self):
        for so in (None, ""):  # it gave way to a play, or was taken and the play came right after; and a refusal is looked at by the poll
            with self.subTest(so=so):

                def command(*_, so=so):
                    self.pl._new_command()
                    return so

                with mock.patch.object(self.pl, "_command", command):
                    self.assertTrue(self.pl.pause()["playing"])

    def test_a_refused_pause_and_a_new_track_wait_for_the_poll(self):
        def started(*_):
            self.pl._started += 1
            return ""

        for command in (lambda *_: "PAUSED_PLAYBACK", started):
            with mock.patch.object(self.pl, "_command", command), mock.patch.object(self.pl, "_refresh") as asked:
                self.pl.pause()
            asked.assert_called_once()

    def test_the_place_is_never_past_the_end(self):
        now = time.time() + 3600
        with mock.patch.object(time, "time", lambda: now):
            self.assertEqual(self.pl.pause()["position"], self.pl.duration)

    def test_a_file_that_is_not_ours_waits_for_the_poll(self):
        """On a device without an API of its own, too."""
        self.dev.uri = "http://192.0.2.9/radio.mp3"
        with mock.patch.dict(streammagic._known, {self.dev.udn: False}), mock.patch.object(streammagic, "now_playing", return_value=None):
            self.pl._poll()
            self.assertTrue(self.pl.external)
            with mock.patch.object(self.pl, "_refresh") as asked:
                self.pl.pause()
        asked.assert_called_once()

    def test_put_right_when_the_device_says_otherwise(self):
        self.pl.pause()
        self.dev.transport = "PLAYING"
        self.pl._poll()
        self.assertTrue(self.pl.state()["playing"])

    def test_a_poll_from_before_the_pause_does_not_undo_it(self):
        real, late = self.dev.call, []

        def call(service_type, action, **args):
            answer = real(service_type, action, **args)
            if action == "GetTransportInfo" and not late:
                late.append(True)
                self.pl.pause()
            return answer

        with mock.patch.object(self.dev, "call", call):
            self.pl._poll()
        self.assertFalse(self.pl.state()["playing"])

    def test_paused_right_after_another_track_was_picked(self):
        self.poll("PLAYING", 150)
        self.dev.transport = "STOPPED"
        self.pl.play_tracks([1, 2, 3], 2)
        self.assertLess(self.pl.pause()["position"], 5, "not the place in the track before")

    # ── another source ──

    def radio(self, state):
        self.dev.transport, self.dev.uri, self.dev.source = "STOPPED", "", state
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])

    def test_the_radio_twice(self):
        self.radio("play")
        for _ in range(2):
            self.pl.pause()
        for _ in range(2):
            self.pl.resume()
        self.assertEqual(self.dev.told, ["own pause", "own pause", "own play", "own play"])

    def test_the_radio_stopped(self):
        self.radio("play")
        self.settled()
        self.dev.source = "stop"
        with mock.patch.object(streammagic, "control", side_effect=self.no()):
            self.pl.pause()

    def test_refused_right_after_the_radio_was_started(self):
        self.radio("pause")
        now = time.time()
        with mock.patch.object(time, "time", lambda: now):  # it stands still: a busy machine would else use up the moment before the second try
            self.pl.resume()
            self.dev.source = "pause"  # its answer is late
            with mock.patch.object(player, "SETTLES", 0.1), mock.patch.object(streammagic, "control", side_effect=self.no()) as control:
                with mock.patch.object(self.pl, "_other_state", return_value="play"), self.assertRaises(UpnpError):
                    self.pl.pause()
        self.assertGreater(control.call_count, 1, "tried again first")

    @staticmethod
    def no():
        return UpnpError("no", "400")

    def test_another_source_with_our_track_paused_for_long(self):
        """Taken over once: a pause of ours a moment ago does not hide it again."""
        self.pl.pause()
        self.settled()
        self.dev.source = "play"
        self.pl._poll()
        self.pl._switched_at = time.time()
        self.pl._poll()
        self.assertTrue(self.pl.state()["external"])

    def test_the_radio_started_again_on_the_device(self):
        self.radio("pause")
        self.dev.source = "play"
        self.pl.pause()
        self.assertEqual(self.dev.told, ["own pause"])

    def test_another_source_over_our_paused_track(self):
        self.pl.pause()
        self.dev.source = "play"
        self.pl._poll()
        self.assertFalse(self.pl.state()["external"], "right after our own pause: not yet")
        now = time.time()
        with mock.patch.object(time, "time", lambda: now + player.SETTLES + 0.1):
            self.pl._poll()
            self.assertTrue(self.pl.state()["external"])
            self.dev.told.clear()
            self.pl.pause()
        self.assertEqual(self.dev.told, ["own pause"])

    def test_a_hiccup_of_the_other_source(self):
        """One "buffering" or a missed answer: it is the other source again with the next answer."""
        self.pl.pause()
        self.settled()
        self.dev.source = "play"
        self.pl._poll()
        for now in ({**self.dev.now(None), "state": "buffering"}, None):
            with mock.patch.object(streammagic, "now_playing", return_value=now):
                self.pl._poll()
            self.pl._poll()
            self.assertTrue(self.pl.state()["external"], now)

    def test_the_radio_switched_on_at_the_end_of_a_track(self):
        self.pl.last_playing_position = self.pl.duration
        for just_resumed in (False, True):
            self.pl._switched_at = time.time() if just_resumed else 0.0
            self.pl.was_playing = True
            self.dev.transport, self.dev.source = "STOPPED", "play"
            with mock.patch.object(self.pl, "_play_at") as start:
                self.pl._poll()
            start.assert_not_called()


class WordsTest(unittest.TestCase):
    def test_a_device_that_is_only_busy_has_not_turned_its_volume_off(self):
        fault = device._soap_fault("SetVolume", b"<html>busy")
        self.assertEqual((fault.code, fault.status), ("", 0), "no UPnP code: not a refusal of the volume")

    def test_a_refusal_in_plain_words(self):
        dev = logic.ScriptedRenderer(udn="uuid:words")
        no = streammagic.urllib.error.HTTPError("http://x", 400, "Bad Request", None, None)
        self.addCleanup(no.close)
        with mock.patch.dict(streammagic._known, {dev.udn: True}), mock.patch.object(streammagic, "http_get", side_effect=no):
            for action, words in (("pause", "Scripted refused pause for what it plays now"), ("next", "Scripted refused the next track for what it plays now")):
                with self.assertRaises(UpnpError) as e:
                    streammagic.control(dev, action)
                self.assertEqual(str(e.exception), words)


for _name in dir(logic.PlayerLogicTest):  # its library and its tidying up are used here, not its tests
    if _name.startswith("test_"):
        setattr(PausePlayTest, _name, None)


if __name__ == "__main__":
    unittest.main()
