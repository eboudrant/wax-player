"""VU meters in step with the sound: the precise position from readings in whole seconds (PositionClock), the
device's volume in dB, and the meter settings per device (timing, follow the volume, reference)."""

import random
import tempfile
import unittest
from pathlib import Path

from server import player, renderers


class ClockTest(unittest.TestCase):
    def readings(self, start: float, times):
        """What a device that counts whole seconds reports at each time, for a track started at `start`."""
        return [(t, float(int(t - start))) for t in times]

    def test_whole_seconds_narrow_to_a_few_hundredths(self):
        """Readings timed by next_tick, as the player does: 8 readings, each request 20 ms long."""
        for seed in range(50):
            rnd = random.Random(seed)
            start = 1000 + rnd.uniform(0, 1)
            clock = player.PositionClock()
            t = start + rnd.uniform(0, 5)
            for _ in range(8):
                sample = t + rnd.uniform(0, 0.02)  # the device reads its count somewhere during the request
                clock.observe("track", float(int(sample - start)), t + 0.01, 0.01)
                t = min(t + 1.6, max(t + 0.3, clock.next_tick(t + 0.6) - 0.01))
            self.assertAlmostEqual(clock.position(t), t - start, delta=0.04, msg=f"seed {seed}")
            self.assertLess(clock.spread(), 0.1)

    def test_one_reading_is_the_middle_of_its_second(self):
        clock = player.PositionClock()
        clock.observe("track", 12.0, 500.0)
        self.assertAlmostEqual(clock.position(500.0), 12.5)
        self.assertAlmostEqual(clock.spread(), 1.0)

    def test_exact_positions_are_taken_as_they_are(self):
        clock = player.PositionClock()
        clock.observe("track", 12.25, 500.0, spread=0.01)
        self.assertAlmostEqual(clock.position(501.0), 13.25, delta=0.011)

    def test_a_seek_or_another_track_starts_again(self):
        clock = player.PositionClock()
        for t, pos in self.readings(100.4, [110.0, 111.1, 112.3, 113.2]):
            clock.observe("a", pos, t)
        clock.observe("a", 60.0, 114.0)  # a seek to 1:00, seen at the next poll
        self.assertAlmostEqual(clock.position(114.0), 60.5)
        clock.observe("b", 0.0, 115.0)  # the next track
        self.assertAlmostEqual(clock.position(115.0), 0.5)
        clock.reset()
        self.assertIsNone(clock.position(116.0))

    def test_clocks_drifting_apart_stay_followed(self):
        """The device's second is 1 ms longer than ours (1000 ppm, far more than real clocks): no reset, no error."""
        clock = player.PositionClock()
        rnd = random.Random(3)
        t, start = 0.0, 0.42
        for _ in range(600):  # ten minutes
            t += rnd.uniform(0.85, 1.15)
            device_time = (t - start) / 1.001
            clock.observe("track", float(int(device_time)), t)
        self.assertAlmostEqual(clock.position(t), (t - start) / 1.001, delta=0.15)


class MeterSettingsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved = renderers.SETTINGS_FILE
        renderers.SETTINGS_FILE = Path(self.tmp.name) / "settings.json"

    def tearDown(self):
        renderers.SETTINGS_FILE = self.saved
        self.tmp.cleanup()

    def test_defaults_changes_and_limits(self):
        self.assertEqual(
            renderers.meter_settings("uuid:evo"),
            {"delay_ms": 0, "follow_volume": True, "power_w": 150, "full_volume": 100, "full_db": None, "full_measured": False},
        )
        renderers.set_meter_settings("uuid:evo", delay_ms=-120)
        renderers.set_meter_settings("uuid:evo", follow_volume=False)
        m = renderers.meter_settings("uuid:evo")
        self.assertEqual((m["delay_ms"], m["follow_volume"]), (-120, False))
        self.assertEqual(renderers.meter_settings("uuid:other")["delay_ms"], 0, "per device")
        renderers.set_meter_settings("uuid:evo", power_w=200)
        m = renderers.meter_settings("uuid:evo")
        self.assertEqual((m["power_w"], m["delay_ms"]), (200, -120), "a rated power, the rest kept")
        self.assertNotIn("theme", m, "the faces' look is the app's theme (appearance.py)")
        for bad in ({"delay_ms": 5000}, {"delay_ms": "x"}, {"power_w": 0}, {"power_w": 9000}):
            with self.assertRaises(ValueError):
                renderers.set_meter_settings("uuid:evo", **bad)

    def test_full_scale_from_the_volumes_seen(self):
        """The Evo's readings: 10% is -60 dB, 26% is -42 dB; its max volume in wax-player is 50."""
        renderers.set_max_volume("uuid:evo", 50)
        renderers.learn_volume("uuid:evo", 10, -60.0)
        self.assertEqual(renderers.meter_settings("uuid:evo")["full_db"], -32.0, "one reading: 0.7 dB a step above it")
        renderers.learn_volume("uuid:evo", 26, -42.0)
        self.assertEqual(renderers.full_scale_db("uuid:evo"), -25.2, "above the readings: never steeper than 0.7 dB a step")
        renderers.learn_volume("uuid:evo", 60, -5.0)
        self.assertEqual(renderers.full_scale_db("uuid:evo"), -15.9, "between two readings: a straight line")
        self.assertFalse(renderers.meter_settings("uuid:evo")["full_measured"])
        renderers.learn_volume("uuid:evo", 50, -16.0)
        self.assertEqual(renderers.full_scale_db("uuid:evo"), -16.0, "seen at the max: as it is")
        self.assertTrue(renderers.meter_settings("uuid:evo")["full_measured"])
        renderers.learn_volume("uuid:evo", 0, -120.0)  # muted: says nothing
        self.assertNotIn(0, renderers._curve("uuid:evo"))
        renderers.set_meter_settings("uuid:evo", delay_ms=30)
        self.assertEqual(renderers.full_scale_db("uuid:evo"), -16.0, "settings keep the curve")
        renderers.set_max_volume("browser:b", 50)
        self.assertEqual(renderers.full_scale_db("browser:b"), -6.0, "a browser: its gain at half volume")

    def test_steep_low_readings_do_not_put_full_scale_too_high(self):
        """The Evo seen only at 12, 14 and 16% (about 2 dB a step down there) must not give +2 dB at 50%."""
        renderers.set_max_volume("uuid:low", 50)
        for step, db in ((12, -56.0), (14, -52.0), (16, -49.0)):
            renderers.learn_volume("uuid:low", step, db)
        self.assertEqual(renderers.full_scale_db("uuid:low"), -25.2)
        renderers.set_max_volume("uuid:low", 5)
        self.assertEqual(renderers.full_scale_db("uuid:low"), -56.0 - 2.0 * 7, "below them: the slope of the first two")


class VolumeLearningTest(unittest.TestCase):
    """The poll notes the device's volume step and its dB (StreamMagic), from which the meters' full scale comes."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved = (renderers.SETTINGS_FILE, player.POLL_SECONDS)
        renderers.SETTINGS_FILE, player.POLL_SECONDS = Path(self.tmp.name) / "settings.json", 3600

    def tearDown(self):
        renderers.SETTINGS_FILE, player.POLL_SECONDS = self.saved
        self.tmp.cleanup()

    def test_poll_learns(self):
        from test_player_logic import ScriptedRenderer

        from server import streammagic

        dev = ScriptedRenderer(udn="uuid:vol")
        streammagic._known[dev.udn] = True
        pl = player.Player(poll=False)
        pl.device = dev
        orig = streammagic.zone
        try:
            for pct, db in ((24, -43.0), (0, -120.0), (30, -36.0)):
                streammagic.zone = lambda d, pct=pct, db=db: {"standby": False, "volume_db": db, "volume_percent": pct}
                pl._poll()
        finally:
            streammagic.zone = orig
        self.assertEqual(renderers._curve(dev.udn), {24: -43.0, 30: -36.0})
        renderers.set_max_volume(dev.udn, 50)
        self.assertEqual(pl.state()["meters"]["full_db"], -22.0, "30% is -36 dB, then 0.7 dB a step at most: 50% about -22 dB")
        self.assertEqual(pl.state()["volume_db"], -36.0)


if __name__ == "__main__":
    unittest.main()
