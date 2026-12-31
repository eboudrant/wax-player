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
