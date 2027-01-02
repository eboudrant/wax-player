"""Timing calibration of the VU meters (server/calibrate.py): the click file, the delay from taps, and the music given
back afterwards, on a simulated device."""

import random
import tempfile
import threading
import time
import unittest
import wave
from pathlib import Path
from unittest import mock

from test_player_logic import ScriptedRenderer

from server import calibrate, config, database, player, renderers, streammagic
from server.upnp.device import UpnpError


class ClockRenderer(ScriptedRenderer):
    """A renderer whose position runs with real time once playing, reported to the millisecond."""

    def call(self, service_type, action, **args):
        if action == "Play":
            self.play_started = time.time()
        if action == "GetPositionInfo" and self.transport == "PLAYING" and "calibration" in self.uri:
            pos = time.time() - self.play_started
            self.calls.append(action)
            return {"TrackURI": self.uri, "RelTime": f"0:00:{pos:06.3f}", "TrackDuration": "0:00:21"}
        return super().call(service_type, action, **args)


class ClicksTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved = config.DATA_DIR
        config.DATA_DIR = Path(self.tmp.name)

    def tearDown(self):
        config.DATA_DIR = self.saved
        self.tmp.cleanup()

    def test_the_click_file(self):
        f = calibrate.click_file()
        with wave.open(str(f)) as w:
            self.assertEqual((w.getnchannels(), w.getsampwidth(), w.getframerate()), (2, 2, calibrate.RATE))
            self.assertEqual(w.getnframes(), calibrate.LENGTH * calibrate.RATE)
            frames = w.readframes(w.getnframes())
        samples = [int.from_bytes(frames[i : i + 2], "little", signed=True) for i in range(0, len(frames), 4)]
        first = next(i for i, v in enumerate(samples) if v)
        self.assertEqual(first, calibrate.LEAD * calibrate.RATE + 1, "quiet, then the first click right on the second")
        self.assertTrue(any(samples[(calibrate.LEAD + 15) * calibrate.RATE : (calibrate.LEAD + 15) * calibrate.RATE + 100]), "the last click")
        self.assertEqual(calibrate.click_file(), f, "made once")

    def test_some_that_want_it_at_once(self):
        made, got, real = [], [], calibrate._make_clicks

        def make(dest):
            made.append(dest)
            time.sleep(0.05)  # the others are here by now
            real(dest)

        with mock.patch.object(calibrate, "_make_clicks", make), mock.patch.object(calibrate, "LENGTH", 1):
            threads = [threading.Thread(target=lambda: got.append(calibrate.click_file().exists())) for _ in range(4)]
            for t in threads:
                t.start()
            for t in threads:
                t.join()
        self.assertEqual((len(made), got), (1, [True] * 4))


class DelayTest(unittest.TestCase):
    def test_taps_along_the_beat_give_the_delay(self):
        rnd = random.Random(5)
        start = 1000.0
        taps = [start + c + 0.18 + rnd.gauss(0, 0.025) for c in calibrate.CLICK_TIMES]
        res = calibrate.summary(calibrate.delays(taps, start))
        self.assertAlmostEqual(res["delay_ms"], 180, delta=20)
        self.assertEqual(res["taps"], len(taps) - calibrate.SETTLE_TAPS, "the first taps find the rhythm")
        self.assertTrue(res["ok"])

    def test_irregular_or_too_few_taps_are_not_trusted(self):
        rnd = random.Random(1)
        start = 0.0
        wild = [start + c + rnd.uniform(-0.25, 0.6) for c in calibrate.CLICK_TIMES]
        self.assertFalse(calibrate.summary(calibrate.delays(wild, start))["ok"])
        few = [start + c + 0.1 for c in calibrate.CLICK_TIMES[:7]]
        self.assertFalse(calibrate.summary(calibrate.delays(few, start))["ok"], "3 counted taps")
        self.assertEqual(calibrate.summary([])["delay_ms"], None)

    def test_a_stray_tap_does_not_move_the_result(self):
        start = 0.0
        taps = [start + c + 0.05 for c in calibrate.CLICK_TIMES] + [start + 10.65]  # a stray tap between two clicks
        self.assertEqual(calibrate.summary(calibrate.delays(taps, start))["delay_ms"], 50)


class AloneTest(unittest.TestCase):
    """The parts of a calibration with a fake player and a fake device."""

    def setUp(self):
        self.dev = mock.Mock(udn="uuid:alone", transport="PLAYING", position=0.0, reported_at=1000.0)
        self.pl = mock.Mock(device=self.dev, testing=False, lock=threading.RLock(), queue=[], index=-1, external=False, transport="STOPPED", _started=0)
        self.pl._dev.return_value = self.dev
        self.pl._base_url.return_value = "http://127.0.0.1:1"
        patch = mock.patch.object(calibrate, "_runs", {})
        self.runs = patch.start()
        self.addCleanup(patch.stop)

    def run_of(self, state="playing"):
        run = self.runs[self.dev.udn] = calibrate.Run(self.pl, {"mode": "", "entry": None, "at": 0, "listen": {}})
        run.state = state
        return run

    def test_taps_outside_the_clicks_do_not_count(self):
        settle = [0.0] * calibrate.SETTLE_TAPS
        self.assertEqual(calibrate.delays([*settle, 1.0, calibrate.LEAD + calibrate.CLICKS + 2.0], 0.0), [])

    def test_what_is_given_back_afterwards(self):
        entry = mock.Mock(entry=7)
        for changes, want in (
            ({"external": True}, ("", None)),
            ({"index": -1}, ("", None)),
            ({"transport": "STOPPED"}, ("", 7)),
            ({"transport": "TRANSITIONING"}, ("play", 7)),
        ):
            with self.subTest(changes):
                self.pl.configure_mock(queue=[entry], index=0, external=False, transport="PLAYING")
                self.pl.configure_mock(**changes)
                self.pl.goes_on_from.return_value = self.pl.position = 10.0
                self.pl.clock.position.return_value = None
                got = calibrate._saved_state(self.pl)
                self.assertEqual((got["mode"], got["entry"], got["at"]), (*want, 10.0))
        self.pl.clock.position.return_value = 10.8
        self.assertEqual(calibrate._saved_state(self.pl)["at"], 10.8, "the closer place, when the clock knows it")

    def test_a_place_it_will_go_on_from_is_kept_over_the_clock(self):
        self.pl.configure_mock(queue=[mock.Mock(entry=7)], index=0, transport="PLAYING", position=10.0)
        self.pl.goes_on_from.return_value = 90.0  # a jump the device has not told yet
        self.pl.clock.position.return_value = 10.8
        self.assertEqual(calibrate._saved_state(self.pl)["at"], 90.0)

    def test_once_one_ended_the_device_can_be_calibrated_again(self):
        old = self.run_of("done")
        with mock.patch.object(calibrate, "click_file"), mock.patch.object(threading, "Thread"):
            res = calibrate.start(self.pl)
        self.assertNotEqual(res["token"], old.token)
        self.assertEqual(res["state"], "playing")

    def test_a_paused_track_that_left_the_queue_is_not_loaded(self):
        run = self.run_of()
        run.saved = {"mode": "pause", "entry": 3, "at": 9.0, "listen": {}}
        calibrate._restore(run)
        self.assertEqual([c.args[1] for c in self.dev.call.call_args_list], ["Stop"])
        self.assertEqual((self.pl.transport, self.pl.user_stopped), ("STOPPED", True))

    def test_a_device_slow_to_start_is_not_taken_for_stopped(self):
        run = self.run_of()
        run.started = 1000.0
        run.clock.observe("clicks", 1.0, 999.0, 0.01)
        run.done = mock.Mock(**{"is_set.side_effect": [False, True]})
        self.dev.call.side_effect = lambda s, a, **k: {"CurrentTransportState": "TRANSITIONING", "RelTime": "0:00:00"}
        with mock.patch.object(calibrate.time, "time", return_value=1001.0), mock.patch.object(calibrate, "_restore"):
            calibrate._follow(run)
        run.done.wait.assert_called_once()

    def test_not_while_a_device_test_runs(self):
        self.pl.testing = True
        with self.assertRaisesRegex(ValueError, "device test"):
            calibrate.start(self.pl)
        self.assertEqual(self.runs, {})
        self.dev.call.assert_not_called()

    def test_clicks_that_cannot_be_played_give_the_music_back(self):
        self.dev.call.side_effect = UpnpError("refused")
        with mock.patch.object(calibrate, "click_file"), mock.patch.object(calibrate, "_restore") as restore:
            with self.assertRaisesRegex(UpnpError, "could not play the clicks: refused"):
                calibrate.start(self.pl)
        run = restore.call_args.args[0]
        self.assertEqual((run.state, run.error), ("error", "refused"))

    def follow(self, times, positions, state="PLAYING"):
        """`_follow` with the device's answers and the time of day given; how often it looked."""
        run = self.run_of()
        run.started = 1000.0
        run.done = mock.Mock(**{"is_set.side_effect": [False] * len(positions) + [True]})
        left = list(positions)

        def call(service, action, **args):
            if action == "GetTransportInfo":
                return {"CurrentTransportState": state}
            return {"RelTime": left.pop(0)}

        self.dev.call.side_effect = call
        with mock.patch.object(calibrate.time, "time", side_effect=times), mock.patch.object(calibrate, "_restore") as restore:
            calibrate._follow(run)
        restore.assert_called_once_with(run)
        return run, len(positions) - len(left)

    def test_it_ends_with_the_clicks(self):
        _, looked = self.follow(lambda: 1001.0, ["0:00:21", "0:00:21"])
        self.assertEqual(looked, 1)

    def test_it_ends_when_the_device_is_stopped_after_it_played(self):
        run = self.run_of()
        run.started = 1000.0
        run.clock.observe("clicks", 5.0, 1000.0, 0.01)
        run.done = mock.Mock(**{"is_set.return_value": False})
        self.dev.call.side_effect = lambda s, a, **k: {"CurrentTransportState": "STOPPED", "RelTime": "0:00:05"}
        with mock.patch.object(calibrate.time, "time", return_value=1005.0), mock.patch.object(calibrate, "_restore"):
            calibrate._follow(run)
        run.done.wait.assert_not_called()

    def test_a_device_that_never_plays_is_not_followed_for_ever(self):
        clock = iter([1001.0, 1001.0, 1001.0, 1100.0])
        run, looked = self.follow(lambda: next(clock), ["0:00:00", "0:00:00"], "STOPPED")
        self.assertEqual(looked, 1)

    def test_a_browser_is_timed_by_what_its_page_says(self):
        run = self.run_of()
        run.started, self.dev.position = 1000.0, calibrate.LENGTH
        with (
            mock.patch.object(calibrate.browser, "is_browser", return_value=True),
            mock.patch.object(calibrate.time, "time", return_value=1001.0),
            mock.patch.object(calibrate, "_restore"),
        ):
            calibrate._follow(run)
        self.dev.call.assert_not_called()
        self.assertAlmostEqual(run.clock.position(1000.0), calibrate.LENGTH, delta=0.6, msg="the time the page reported")

    def test_a_device_that_stops_answering_is_told(self):
        run = self.run_of()
        self.dev.call.side_effect = UpnpError("gone")
        with mock.patch.object(calibrate, "_restore") as restore:
            calibrate._follow(run)
        self.assertEqual(run.error, "gone")
        restore.assert_called_once_with(run)

    def test_a_tap_after_the_end_is_not_counted(self):
        run = self.run_of("done")
        calibrate.tap(self.pl, run.token, time.time())
        self.assertEqual(run.taps, [])

    def test_nothing_is_saved_without_a_delay(self):
        run = self.run_of()
        with mock.patch.object(renderers, "set_meter_settings") as kept, self.assertRaisesRegex(ValueError, "no delay measured"):
            calibrate.save(self.pl, run.token)
        kept.assert_not_called()

    def test_only_the_calibration_of_this_device_with_its_token(self):
        run = self.run_of()
        self.assertEqual(calibrate.status(self.pl, run.token)["token"], run.token)
        for pl, token in ((self.pl, "x"), (mock.Mock(device=None), run.token)):
            with self.assertRaisesRegex(ValueError, "no such calibration"):
                calibrate.status(pl, token)

    def test_it_is_given_back_once(self):
        run = self.run_of("done")
        calibrate._restore(run)
        self.assertTrue(run.ended.is_set())
        self.dev.call.assert_not_called()

    def test_without_a_device_nothing_is_sent_and_the_player_is_free(self):
        run = self.run_of()
        self.pl.device = None
        calibrate._restore(run)
        self.assertEqual((run.state, self.pl.calibrating, self.pl.transport, self.pl.user_stopped), ("done", False, "STOPPED", True))

    def test_errors_of_the_device_while_it_is_given_back(self):
        run = self.run_of()
        run.saved = {"mode": "pause", "entry": 3, "at": 9.0, "listen": {}}
        self.pl.queue, self.pl._item.return_value = [mock.Mock(entry=3)], ("u", "m")
        self.dev.call.side_effect = UpnpError("no answer")
        calibrate._restore(run)
        self.assertEqual((run.state, self.pl.error, self.pl.calibrating), ("done", "no answer", False))


class RunTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST)
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST = root / "settings.json", 3600, root, "127.0.0.1"
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.dev = ClockRenderer(udn="uuid:clock")
        streammagic._known[self.dev.udn] = False
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        self.pl = player.Player(poll=False, udn=self.dev.udn)
        self.pl.select(self.dev.udn)
        self.pl.play_tracks([1, 2], 0)
        self.dev.rel = 37
        self.pl._poll()  # playing track 1 at 0:37

    def tearDown(self):
        with renderers._lock:
            renderers._devices.pop(self.dev.udn, None)
        calibrate._runs.clear()
        renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST = self.saved
        self.tmp.cleanup()

    def calibrate(self, delay=0.2):
        res = calibrate.start(self.pl)
        self.assertTrue(self.pl.calibrating, "the player leaves the device alone")
        self.assertTrue(self.dev.uri.endswith("/calibration/clicks.wav"))
        with self.assertRaises(ValueError):
            calibrate.start(self.pl)  # one at a time
        run = calibrate._runs[self.dev.udn]
        for _ in range(80):  # a few readings: the position is known to the millisecond here
            if run.clock.spread() is not None and run.clock.spread() < 0.01:
                break
            time.sleep(0.05)
        for c in calibrate.CLICK_TIMES:  # the listener's taps, on the server's clock
            res = calibrate.tap(self.pl, res["token"], self.dev.play_started + c + delay)
        return calibrate.finish(self.pl, res["token"])

    def test_measures_and_gives_the_music_back_playing(self):
        self.dev.calls.clear()
        res = self.calibrate(0.2)
        self.assertEqual(res["state"], "done")
        self.assertAlmostEqual(res["delay_ms"], 200, delta=30)
        self.assertTrue(res["ok"])
        self.assertFalse(self.pl.calibrating)
        self.assertIn("/media/1.flac", self.dev.uri, "the track that played comes back")
        self.assertEqual(self.dev.transport, "PLAYING")
        self.assertEqual(self.pl.index, 0)
        saved = calibrate.save(self.pl, res["token"])
        self.assertEqual(renderers.meter_settings(self.dev.udn)["delay_ms"], saved["delay_ms"])

    def test_paused_music_comes_back_paused(self):
        self.dev.transport = "PAUSED_PLAYBACK"
        self.pl._poll()
        self.calibrate()
        self.assertIn("/media/1.flac", self.dev.uri)
        self.assertEqual(self.dev.transport, "STOPPED", "loaded, not playing: Play resumes it")
        self.assertEqual(self.pl.transport, "STOPPED")

    def test_nothing_playing_stays_quiet(self):
        self.pl.stop()
        self.dev.transport = "STOPPED"
        self.pl._poll()
        self.calibrate()
        self.assertTrue(self.dev.uri.endswith("/calibration/clicks.wav"), "nothing put back")
        self.assertEqual(self.dev.transport, "STOPPED")

    def test_the_listen_goes_on_and_counts_once(self):
        self.pl.listened, self.pl.counted = 150.0, True  # already counted as a play
        entry = self.pl.listen_entry
        self.calibrate()
        self.assertEqual((self.pl.listen_entry, self.pl.listened, self.pl.counted), (entry, 150.0, True))

    def test_taps_must_be_now(self):
        token = calibrate.start(self.pl)["token"]
        for bad in (float("nan"), float("inf"), time.time() - 3600):
            with self.assertRaises(ValueError):
                calibrate.tap(self.pl, token, bad)
        self.assertEqual(calibrate.finish(self.pl, token)["state"], "done", "finish waits for the music to be back")

    def test_unknown_token(self):
        with self.assertRaises(ValueError):
            calibrate.tap(self.pl, "nope", 0.0)

    def test_whatever_fails_the_device_takes_commands_again(self):
        calibrate.start(self.pl)
        run = calibrate._runs[self.dev.udn]
        with mock.patch.object(threading, "excepthook"), mock.patch.object(self.pl, "_play_at", side_effect=RuntimeError("no")):
            with mock.patch.dict(run.saved, mode="play", entry=self.pl.queue[0].entry):
                run.done.set()
                self.assertTrue(run.ended.wait(10))
        self.assertEqual((self.pl.calibrating, run.state, run.error), (False, "error", "no"))


if __name__ == "__main__":
    unittest.main()
