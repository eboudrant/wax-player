/** VU meters in step with the sound: the precise position from readings in whole seconds (PositionClock), the
 * device's volume in dB, and the meter settings per device (timing, follow the volume, reference). */
package test_meters_sync

import base.*
import org.junit.Test
import server.*
import test_player_logic.ScriptedRenderer
import testing.*

class ClockTest : TestCase() {
    /** What a device that counts whole seconds reports at each time, for a track started at `start`. */
    fun readings(start: Double, times: List<Double>): List<Pair<Double, Double>> {
        return times.map { t -> Pair(t, float(int(t - start))) }
    }

    /** Readings timed by next_tick, as the player does: 8 readings, each request 20 ms long. */
    @Test fun test_whole_seconds_narrow_to_a_few_hundredths() {
        for (seed in 0 until 50) {
            val rnd = random.Random(seed.toLong())
            val start = 1000 + rnd.uniform(0, 1)
            val clock = player.PositionClock()
            var t = start + rnd.uniform(0, 5)
            for (_ in 0 until 8) {
                val sample = t + rnd.uniform(0, 0.02)  // the device reads its count somewhere during the request
                clock.observe("track", float(int(sample - start)), t + 0.01, 0.01)
                t = minOf(t + 1.6, maxOf(t + 0.3, clock.nextTick(t + 0.6)!! - 0.01))
            }
            assertAlmostEqual(clock.position(t)!!, t - start, delta = 0.04, msg = "seed $seed")
            assertLess(clock.spread()!!, 0.1)
        }
    }

    @Test fun test_one_reading_is_the_middle_of_its_second() {
        val clock = player.PositionClock()
        clock.observe("track", 12.0, 500.0)
        assertAlmostEqual(clock.position(500.0)!!, 12.5)
        assertAlmostEqual(clock.spread()!!, 1.0)
    }

    @Test fun test_exact_positions_are_taken_as_they_are() {
        val clock = player.PositionClock()
        clock.observe("track", 12.25, 500.0, spread = 0.01)
        assertAlmostEqual(clock.position(501.0)!!, 13.25, delta = 0.011)
    }

    @Test fun test_a_seek_or_another_track_starts_again() {
        val clock = player.PositionClock()
        for ((t, pos) in readings(100.4, listOf(110.0, 111.1, 112.3, 113.2))) {
            clock.observe("a", pos, t)
        }
        clock.observe("a", 60.0, 114.0)  // a seek to 1:00, seen at the next poll
        assertAlmostEqual(clock.position(114.0)!!, 60.5)
        clock.observe("b", 0.0, 115.0)  // the next track
        assertAlmostEqual(clock.position(115.0)!!, 0.5)
        clock.reset()
        assertIsNone(clock.position(116.0))
    }

    /** The device's second is 1 ms longer than ours (1000 ppm, far more than real clocks): no reset, no error. */
    @Test fun test_clocks_drifting_apart_stay_followed() {
        val clock = player.PositionClock()
        val rnd = random.Random(3)
        var t = 0.0; val start = 0.42
        for (_ in 0 until 600) {  // ten minutes
            t += rnd.uniform(0.85, 1.15)
            val deviceTime = (t - start) / 1.001
            clock.observe("track", float(int(deviceTime)), t)
        }
        assertAlmostEqual(clock.position(t)!!, (t - start) / 1.001, delta = 0.15)
    }
}


class MeterSettingsTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        saved = renderers.SETTINGS_FILE
        renderers.SETTINGS_FILE = Path(tmp.name) / "settings.json"
    }

    override fun tearDown() {
        renderers.SETTINGS_FILE = saved
        tmp.cleanup()
    }

    @Test fun test_defaults_changes_and_limits() {
        assertEqual(renderers.meterSettings("uuid:evo"), dictOf("delay_ms" to 0, "power_w" to 150, "sensitivity" to 100), "nothing about the volume")
        renderers.setMeterSettings("uuid:evo", "delay_ms" to -120)
        assertEqual(renderers.meterSettings("uuid:evo")["delay_ms"], -120)
        assertEqual(renderers.meterSettings("uuid:other")["delay_ms"], 0, "per device")
        renderers.setMeterSettings("uuid:evo", "power_w" to 200)
        var m = renderers.meterSettings("uuid:evo")
        assertEqual(Pair(m["power_w"], m["delay_ms"]), Pair(200, -120), "a rated power, the rest kept")
        renderers.setMeterSettings("uuid:evo", "sensitivity" to 80)
        m = renderers.meterSettings("uuid:evo")
        assertEqual(m, dictOf("delay_ms" to -120, "power_w" to 200, "sensitivity" to 80), "how far the needles go, the rest kept")
        assertEqual(renderers.meterSettings("uuid:other")["sensitivity"], 100, "per device")
        assertNotIn("theme", m, "the faces' look is the app's theme (appearance.py)")
        for (bad in listOf(dictOf("delay_ms" to 5000), dictOf("delay_ms" to "x"), dictOf("power_w" to 0), dictOf("power_w" to 9000), dictOf("sensitivity" to 45), dictOf("sensitivity" to 135), dictOf("sensitivity" to "x"))) {
            assertRaises<ValueError> {
                renderers.setMeterSettings("uuid:evo", *bad.pairs)
            }
        }
    }

    /** The needles followed the volume in older versions ("follow_volume"): saved settings lose it at start, the rest
     * is kept, and a page that still sends it changes nothing. */
    @Test fun test_old_follow_volume_is_dropped() {
        renderers.saveSettings("meters" to 
            dictOf(
                "uuid:evo" to dictOf("delay_ms" to 40, "follow_volume" to true, "power_w" to 200, "curve" to mutableListOf(listOf(24, -43.0)), "theme" to "blue"),
                "uuid:dac" to dictOf("follow_volume" to false),
                "uuid:new" to dictOf("delay_ms" to 10),
            ),
        )
        assertEqual(renderers.forgetOldMeterSettings(), 2)
        val saved = renderers.loadSettings().dict("meters")
        assertEqual(saved["uuid:evo"], dictOf("delay_ms" to 40, "power_w" to 200, "curve" to mutableListOf(listOf(24, -43.0)), "theme" to "blue"))
        assertEqual(saved["uuid:dac"], dictOf())
        assertEqual(saved["uuid:new"], dictOf("delay_ms" to 10))
        assertEqual(renderers.forgetOldMeterSettings(), 0, "once is enough")
        assertEqual(renderers.meterSettings("uuid:evo"), dictOf("delay_ms" to 40, "power_w" to 200, "sensitivity" to 100))
        assertEqual(renderers._curve("uuid:evo"), mutableMapOf(24 to -43.0), "levelling keeps the volume curve")
        renderers.setMeterSettings("uuid:evo", "follow_volume" to true)  // the handler no longer passes it on; never saved
        assertNotIn("follow_volume", renderers.loadSettings().dict("meters")["uuid:evo"])
    }

    @Test fun test_nothing_saved_nothing_written() {
        assertEqual(renderers.forgetOldMeterSettings(), 0)
        assertFalse(renderers.SETTINGS_FILE.exists())
    }
}


/** The volume steps seen and their dB (StreamMagic): volume levelling works out a step for a gain from them. */
class VolumeCurveTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Path

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        saved = renderers.SETTINGS_FILE
        renderers.SETTINGS_FILE = Path(tmp.name) / "settings.json"
    }

    override fun tearDown() {
        renderers.SETTINGS_FILE = saved
        tmp.cleanup()
    }

    /** The Evo's readings: 10% is -60 dB, 26% is -42 dB. */
    @Test fun test_db_from_the_volumes_seen() {
        renderers.learnVolume("uuid:evo", 10, -60.0)
        assertEqual(renderers.dbAtStep("uuid:evo", 50), -32.0, "one reading: 0.7 dB a step above it")
        renderers.learnVolume("uuid:evo", 26, -42.0)
        assertEqual(renderers.dbAtStep("uuid:evo", 50), -25.2, "above the readings: never steeper than 0.7 dB a step")
        renderers.learnVolume("uuid:evo", 60, -5.0)
        assertEqual(renderers.dbAtStep("uuid:evo", 50), -15.9, "between two readings: a straight line")
        renderers.learnVolume("uuid:evo", 50, -16.0)
        assertEqual(renderers.dbAtStep("uuid:evo", 50), -16.0, "seen: as it is")
        renderers.learnVolume("uuid:evo", 0, -120.0)  // muted: says nothing
        assertNotIn(0, renderers._curve("uuid:evo"))
        renderers.setMeterSettings("uuid:evo", "delay_ms" to 30)
        assertEqual(renderers.dbAtStep("uuid:evo", 50), -16.0, "settings keep the curve")
        assertEqual(renderers.dbAtStep("browser:b", 50), -6.0, "a browser: its gain at half volume")
    }

    /** The Evo seen only at 12, 14 and 16% (about 2 dB a step down there) must not give +2 dB at 50%. */
    @Test fun test_steep_low_readings_do_not_go_too_high() {
        for ((step, db) in listOf(Pair(12, -56.0), Pair(14, -52.0), Pair(16, -49.0))) {
            renderers.learnVolume("uuid:low", step, db)
        }
        assertEqual(renderers.dbAtStep("uuid:low", 50), -25.2)
        assertEqual(renderers.dbAtStep("uuid:low", 5), -56.0 - 2.0 * 7, "below them: the slope of the first two")
    }
}


/** The poll notes the device's volume step and its dB (StreamMagic), for volume levelling; the meters ignore it. */
class VolumeLearningTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Pair<Path, Double>

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        saved = Pair(renderers.SETTINGS_FILE, player.POLL_SECONDS)
        renderers.SETTINGS_FILE = Path(tmp.name) / "settings.json"; player.POLL_SECONDS = 3600.0
    }

    override fun tearDown() {
        val (SETTINGS_FILE_, POLL_SECONDS_) = saved; renderers.SETTINGS_FILE = SETTINGS_FILE_; player.POLL_SECONDS = POLL_SECONDS_
        tmp.cleanup()
    }

    @Test fun test_poll_learns() {
        val dev = ScriptedRenderer(udn = "uuid:vol")
        streammagic._known[dev.udn] = true
        val pl = player.Player(poll = false)
        pl.device = dev
        for ((pct, db) in listOf(Pair(24, -43.0), Pair(0, -120.0), Pair(30, -36.0))) {
            patch(streammagic, "zone", { d: server.upnp.device.Device -> dictOf("standby" to false, "volume_db" to db, "volume_percent" to pct) }) {
                pl._poll()
            }
        }
        assertEqual(renderers._curve(dev.udn), mutableMapOf(24 to -43.0, 30 to -36.0))
        assertEqual(renderers.dbAtStep(dev.udn, 50), -22.0, "30% is -36 dB, then 0.7 dB a step at most: 50% about -22 dB")
        assertEqual(pl.state()["volume_db"], -36.0)
        assertEqual(pl.state()["meters"], dictOf("delay_ms" to 0, "power_w" to 150, "sensitivity" to 100), "the meters know nothing of the volume")
    }
}
