/** Cambridge StreamMagic's local API (server/streammagic.py): what is asked of a device and what its answers mean. No network. */
package test_streammagic

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.UpnpError
import testing.*

abstract class Case : TestCase() {
    lateinit var dev: Device
    var now: Double = 0.0
    lateinit var asked: MutableList<String>
    lateinit var answers: Dict
    override fun setUp() {
        for (name in listOf("_known", "_volume_off", "_ask_again")) {
            patch(name, sharedMap<String, Any?>())
        }
        dev = Device("http://192.168.1.4:8050/d.xml", "uuid:evo", "Evo", "Cambridge", "Evo", "")
        now = 1000.0
        asked = mutableListOf()
        answers = dictOf("system/info" to dictOf("data" to dictOf("udn" to "x")))
        val get = patcher(device, "httpGet", ::httpGet)
        get.start()
        addCleanup { get.stop() }
        val p = patcher(time, "time", { now })
        p.start()
        addCleanup { p.stop() }
    }

    fun patch(name: String, value: Any?) {
        val p = patcher(streammagic, camel(name), value)
        p.start()
        addCleanup { p.stop() }
    }

    fun httpGet(url: String, timeout: Double = 0.0): ByteArray {
        val path = url.partition("/smoip/").third
        asked.add(path)
        val answer = answers.get(path.split("?")[0], dictOf())
        if (answer is Throwable) {
            throw answer
        }
        return if (answer is ByteArray) answer else json.dumps(answer).encode()
    }

    fun say(path: String, data: Any?) {
        answers[path] = dictOf("data" to data)
    }
}


fun httpError(code: Int): urllib.error.HTTPError {
    return urllib.error.HTTPError("http://192.168.1.4", code, "no", null, null)
}


class SupportedTest : Case() {
    @Test fun test_where_it_is_asked() {
        assertEqual(streammagic._base(dev), "http://192.168.1.4")
        patch(streammagic, "PORT", 8123) {
            assertEqual(streammagic._base(dev), "http://192.168.1.4:8123")
        }
    }

    @Test fun test_what_says_that_a_device_has_it() {
        assertFalse(streammagic.supported(null))
        assertFalse(streammagic.known(null))
        assertFalse(streammagic.known(dev), "nothing asked yet")
        assertTrue(streammagic.supported(dev))
        assertTrue(streammagic.supported(dev))
        assertTrue(streammagic.known(dev))
        assertEqual(asked, listOf("system/info"))
    }

    @Test fun test_a_refusal_for_now_is_not_a_no() {
        for (error in listOf(httpError(503), urllib.error.URLError(TimeoutError()), ConnectionResetError())) {
            streammagic._askAgain.clear()
            answers["system/info"] = error
            subTest("error" to repr(error)) {
                assertFalse(streammagic.supported(dev))
                assertEqual(Pair(streammagic._known, streammagic._askAgain), Pair(dictOf(), dictOf("uuid:evo" to 1000.0 + streammagic.ASK_AGAIN)))
            }
        }
    }

    @Test fun test_asked_again_only_after_a_while() {
        answers["system/info"] = TimeoutError()
        assertFalse(streammagic.supported(dev))
        now += streammagic.ASK_AGAIN - 1
        assertFalse(streammagic.supported(dev))
        assertEqual(len(asked), 1)
    }

    @Test fun test_something_else_there_is_a_no() {
        for (answer in listOf(httpError(404), urllib.error.URLError(ConnectionRefusedError()), UpnpError("not http"), b("<html>"), dictOf("data" to 5), listOf(1))) {
            streammagic._known.clear()
            answers["system/info"] = answer
            subTest("answer" to repr(answer)) {
                assertFalse(streammagic.supported(dev))
                assertEqual(streammagic._known, dictOf("uuid:evo" to false))
            }
        }
    }
}


class ReadTest : Case() {
    @Test fun test_the_firmware() {
        say("system/info", dictOf("versions" to mutableListOf(1, dictOf("component" to "other"), dictOf("component" to "service-pack", "version" to "v2.1"))))
        assertEqual(streammagic.firmware(dev), "v2.1")
        for (versions in listOf(listOf(dictOf("component" to "service-pack")), listOf<Any?>(), "v1", null)) {
            say("system/info", dictOf("versions" to versions))
            assertEqual(streammagic.firmware(dev), "", versions)
        }
        answers["system/info"] = OSError()
        assertEqual(streammagic.firmware(dev), "")
        streammagic._known[dev.udn] = false
        asked.clear()
        assertEqual(streammagic.firmware(dev), "")
        assertEqual(asked, listOf<Any?>())
    }

    @Test fun test_the_zone() {
        say("zone/state", dictOf("power" to false, "volume_db" to -20, "volume_percent" to 33.0))
        assertEqual(streammagic.zone(dev), dictOf("standby" to true, "volume_db" to -20.0, "volume_percent" to 33))
        assertTrue(streammagic.standby(dev))
        assertFalse(streammagic.isOn(dev))
        for (db in listOf(-121, 31, "loud", true, null)) {
            say("zone/state", dictOf("volume_db" to db, "volume_percent" to true, "power" to "on"))
            assertEqual(streammagic.zone(dev), dictOf("standby" to false, "volume_db" to null, "volume_percent" to null), db)
            assertIsNone(streammagic.isOn(dev))
        }
    }

    @Test fun test_a_device_that_does_not_say() {
        for (answer in listOf(OSError(), b("{"), listOf(1), dictOf("data" to mutableListOf(1)))) {
            answers["zone/state"] = answer
            subTest("answer" to repr(answer)) {
                assertEqual(streammagic.zone(dev), dictOf("standby" to false, "volume_db" to null, "volume_percent" to null))
                assertIsNone(streammagic.isOn(dev))
            }
        }
        assertFalse(streammagic.volumeOff(dev))
    }

    @Test fun test_the_volume_is_off_only_when_it_says_both() {
        for ((state, off) in listOf(
            Pair(dictOf("pre_amp_mode" to false), true),
            Pair(dictOf("pre_amp_mode" to false, "volume_percent" to 10), false),
            Pair(dictOf("pre_amp_mode" to true), false),
            Pair(dictOf(), false),
        )) {
            say("zone/state", state)
            streammagic.zone(dev)
            assertEqual(streammagic.volumeOff(dev), off, state)
        }
    }

    @Test fun test_what_plays() {
        val md = dictOf("name" to "Spotify", "playback_source" to "Connect", "title" to "T", "artist" to "A", "album" to "B", "art_url" to "u", "duration" to "200")
        say("zone/play_state", dictOf("state" to "play", "position" to 12, "metadata" to dictOf(*md.pairs, "encoding" to "OGG")))
        assertEqual(
            streammagic.nowPlaying(dev),
            dictOf("state" to "play", "title" to "T", "artist" to "A", "album" to "B", "art_url" to "u", "source" to "Spotify · Connect",
             "position" to 12.0, "duration" to 200.0, "encoding" to "OGG"),
        )
    }

    @Test fun test_the_source_is_not_said_twice() {
        for ((md, source) in listOf(
            Pair(dictOf("source" to "AirPlay"), "AirPlay"),
            Pair(dictOf("playback_source" to "Radio"), "Radio"),
            Pair(dictOf("name" to "Radio One", "playback_source" to "Radio"), "Radio One"),
            Pair(dictOf(), ""),
        )) {
            say("zone/play_state", dictOf("metadata" to md))
            assertEqual(streammagic.nowPlaying(dev)!!["source"], source, md)
        }
    }

    @Test fun test_answers_that_make_no_sense() {
        say("zone/play_state", dictOf("position" to -3, "metadata" to "x"))
        var got = streammagic.nowPlaying(dev)
        assertEqual(listOf(got["position"], got["duration"], got["title"], got["state"]), listOf(0.0, 0.0, "", ""))
        say("zone/play_state", dictOf("position" to "soon", "metadata" to dictOf("station" to "FM", "duration" to mutableListOf<Any?>())))
        got = streammagic.nowPlaying(dev)
        assertEqual(Triple(got["position"], got["duration"], got["title"]), Triple(0.0, 0.0, "FM"))
        answers["zone/play_state"] = OSError()
        assertIsNone(streammagic.nowPlaying(dev))
        streammagic._known[dev.udn] = false
        assertIsNone(streammagic.nowPlaying(dev))
    }
}


class SendTest : Case() {
    @Test fun test_a_button() {
        streammagic.control(dev, "next")
        assertEqual(asked.last(), "zone/play_control?action=next")
        assertRaisesRegex<ValueError>("unknown action reboot") {
            streammagic.control(dev, "reboot")
        }
        assertEqual(len(asked), 2, "nothing sent for it")
    }

    @Test fun test_a_button_that_is_not_taken() {
        answers["zone/play_control"] = httpError(409)
        for ((action, words) in listOf(Pair("previous", "the previous track"), Pair("pause", "pause"))) {
            val e = assertRaisesRegex<UpnpError>("Evo refused $words for what it plays now") {
                streammagic.control(dev, action)
            }
            assertEqual(e.status, 409)
        }
        answers["zone/play_control"] = TimeoutError("timed out")
        assertRaisesRegex<UpnpError>("Evo did not take pause: timed out") {
            streammagic.control(dev, "pause")
        }
        streammagic._known[dev.udn] = false
        assertRaisesRegex<UpnpError>("cannot be controlled") {
            streammagic.control(dev, "pause")
        }
    }

    @Test fun test_the_volume() {
        for ((volume, sent) in listOf(Pair(30, 30), Pair(140, 100), Pair(-2, 0), Pair("12", 12))) {
            streammagic.setVolume(dev, int(volume))
            assertEqual(asked.last(), "zone/state?volume_percent=${s(sent)}")
        }
        answers["zone/state"] = OSError("no route")
        assertRaisesRegex<UpnpError>("Evo did not take the volume: no route") {
            streammagic.setVolume(dev, 10)
        }
    }
}


class PowerTest : Case() {
    lateinit var slept: MutableList<Double>
    var after: Pair<Int, Boolean>? = null
    fun sleep(seconds: Number) {
        now += seconds.toDouble()
        slept.add(seconds.toDouble())
        val after = this.after
        if (after != null && len(slept) == after.first) {
            say("zone/state", dictOf("power" to after.second))
        }
    }

    override fun setUp() {
        super.setUp()
        slept = mutableListOf(); after = null
        val p = patcher(time, "sleep", ::sleep)
        p.start()
        addCleanup { p.stop() }
    }

    @Test fun test_returns_once_the_device_says_so() {
        say("zone/state", dictOf("power" to false))
        after = Pair(3, true)
        streammagic.setPower(dev, true)
        assertIn("system/power?power=ON", asked)
        assertEqual(len(slept), 3)
        say("zone/state", dictOf("power" to false))
        streammagic.setPower(dev, false)
        assertIn("system/power?power=NETWORK", asked)
    }

    @Test fun test_a_device_that_does_not_do_it() {
        say("zone/state", dictOf("power" to true))
        assertRaisesRegex<UpnpError>("^Evo did not go to sleep\$") {
            streammagic.setPower(dev, false)
        }
        assertAlmostEqual(slept.sum(), streammagic.POWER_TAKES, delta = 0.4)
    }

    @Test fun test_a_device_that_does_not_answer() {
        answers["system/power"] = OSError("gone")
        assertRaisesRegex<UpnpError>("Evo did not wake up: gone") {
            streammagic.setPower(dev, true)
        }
        assertEqual(slept, listOf<Any?>())
    }

    @Test fun test_a_device_that_cannot_sleep() {
        streammagic._known[dev.udn] = false
        assertRaisesRegex<UpnpError>("Evo cannot be put to sleep from here") {
            streammagic.setPower(dev, false)
        }
        assertEqual(asked, listOf<Any?>())
    }
}
