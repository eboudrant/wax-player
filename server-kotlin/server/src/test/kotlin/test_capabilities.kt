/** What a device can do, and what of it is on now (server/capabilities.py): a volume turned off in the device's settings
 * (StreamMagic says so), one that is refused, one that takes a change and does nothing, and no volume at all. */
package test_capabilities

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device
import server.upnp.device.CM
import server.upnp.device.RC
import server.upnp.device.Service
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

/** A volume that follows, refuses ("refuses") or is fixed ("fixed"). */
class VolumeDevice(udn: String, kind: String = "follows") : ScriptedRenderer(udn = udn) {
    var kind = kind

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action == "SetVolume") {
            calls.add(action)
            if (kind == "refuses") {
                throw UpnpError("SetVolume failed: Action Failed 501", "501")
            }
            if (kind == "gone") {
                throw UpnpError("Scripted unreachable: timed out")
            }
            if (kind == "follows") {
                level = int(args.toMap()["DesiredVolume"])
            }
            return mutableMapOf()
        }
        if (action == "GetVolume") {
            return mutableMapOf("CurrentVolume" to str(level))
        }
        return super.call(serviceType, action, *args)
    }
}


class VolumeTest : TestCase() {
    fun player(kind: String): Pair<player.Player, VolumeDevice> {
        val dev = VolumeDevice("uuid:cap-${id().substringAfterLast(".")}", kind)
        streammagic._known[dev.udn] = false
        addCleanup { streammagic._known.remove(dev.udn) }
        addCleanup { capabilities.tryVolumeAgain(dev.udn) }
        val pl = player.Player(poll = false)
        pl.device = dev
        pl.pollOnce()
        assertTrue(pl.state()["can_volume"])
        return Pair(pl, dev)
    }

    /** The poll some seconds after a volume change. */
    fun later(pl: player.Player) {
        if (pl._volumeAsked != null) {
            val (asked, before, at) = pl._volumeAsked!!
            pl._volumeAsked = Triple(asked, before, at - player.VOLUME_FOLLOWS)
        }
        pl.pollOnce()
    }

    @Test fun test_a_volume_that_follows_stays() {
        val (pl, dev) = player("follows")
        for (v in listOf(20, 25, 25, 40)) {
            pl.setVolume(v)
            later(pl)
        }
        assertEqual(Pair(dev.level, pl.state()["can_volume"]), Pair(40, true))
    }

    @Test fun test_a_refusal_takes_the_volume_away_until_tried_again() {
        val (pl, dev) = player("refuses")
        assertRaisesRegex<UpnpError>("turned off in the settings") {
            pl.setVolume(20)
        }
        assertFalse(pl.state()["can_volume"])
        assertEqual(capabilities.of(dev)["volume"], "refused")
        assertEqual(capabilities.of(dev)["levelling"], "volume")
        val asked = dev.calls.count { it == "SetVolume" }
        assertRaises<UpnpError> {
            pl.setVolume(20)
        }
        assertEqual(dev.calls.count { it == "SetVolume" }, asked, "not sent again")
        capabilities.tryVolumeAgain(dev.udn)
        assertTrue(pl.state()["can_volume"])
    }

    @Test fun test_no_answer_is_not_a_refusal() {
        val (pl, _) = player("gone")
        assertRaises<UpnpError> {
            pl.setVolume(20)
        }
        assertTrue(pl.state()["can_volume"])
    }

    @Test fun test_a_fixed_volume_is_noticed_the_second_time() {
        val (pl, _) = player("fixed")
        pl.setVolume(20)
        assertTrue(pl.state()["can_volume"], "it may only be slow")
        later(pl)
        assertTrue(pl.state()["can_volume"], "once says nothing")
        pl.setVolume(10)
        later(pl)
        assertFalse(pl.state()["can_volume"])
    }

    @Test fun test_a_day_later_it_is_tried_again() {
        val (_, dev) = player("fixed")
        capabilities.volumeRefused(dev.udn)
        assertEqual(capabilities.volumeOff(dev), "refused")
        patch(time, "time", returnValue = time.time() + capabilities.REFUSED_FOR + 1) {
            assertEqual(capabilities.volumeOff(dev), "")
        }
    }

    @Test fun test_no_volume_service() {
        val (_, dev) = player("follows")
        dev.services.remove(RC)
        assertEqual(capabilities.volumeOff(dev), "none")
        assertEqual(capabilities.volumeOff(null), "none")
    }
}


/** zone/state as a CXN100 gives it with its volume turned off in its settings, then on. */
class StreamMagicVolumeTest : TestCase() {
    lateinit var dev: ScriptedRenderer
    lateinit var state: Dict
    lateinit var pl: player.Player

    val OFF = dictOf("power" to true, "pre_amp_mode" to false, "pre_amp_state" to "disabled_user", "cbus" to "off")
    val ON = dictOf("power" to true, "pre_amp_mode" to true, "pre_amp_state" to "on", "volume_percent" to 11, "volume_db" to -58)

    override fun setUp() {
        dev = ScriptedRenderer(udn = "uuid:cap-sm")
        streammagic._known[dev.udn] = true
        state = OFF
        val patch = patcher(streammagic, "_get", { _: Any?, path: Any? -> if (path == "zone/state") LinkedHashMap(state) else dictOf() })
        patch.start()
        addCleanup { patch.stop() }
        addCleanup { streammagic._known.remove(dev.udn) }
        addCleanup { streammagic._volumeOff.remove(dev.udn) }
        pl = player.Player(poll = false)
        pl.device = dev
    }

    @Test fun test_off_then_on_again_in_the_device() {
        pl.pollOnce()
        assertFalse(pl.state()["can_volume"])
        assertEqual(capabilities.of(dev)["volume"], "off")
        assertEqual(capabilities.levellingOff(dev), "volume")
        patch(streammagic, "setVolume") { sent ->
            assertRaisesRegex<UpnpError>("turned off in the settings") {
                pl.setVolume(20)
            }
            sent.assertNotCalled()
        }
        state = ON
        pl.pollOnce()
        assertTrue(pl.state()["can_volume"], "noticed at the next poll")
        assertEqual(capabilities.levellingOff(dev), "")
    }

    @Test fun test_known_without_a_player() {
        assertTrue(streammagic.isOn(dev))  // what the list of devices asks
        assertEqual(capabilities.volumeOff(dev), "off")
    }
}


class ListsTest : TestCase() {
    @Test fun test_what_the_lists_say() {
        val dev = ScriptedRenderer(udn = "uuid:cap-lists")
        streammagic._known[dev.udn] = false
        addCleanup { streammagic._known.remove(dev.udn) }
        dev.services[CM] = Service(CM, "", "")
        val sink = "http-get:*:audio/x-flac:*,http-get:*:audio/mpeg:DLNA.ORG_PN=MP3,http-get:*:audio/L16;rate=44100:*"
        val actions = mapOf(RC to mutableSetOf("GetVolume"), "avt" to mutableSetOf("Play", "Seek"))
        patch(
            device, "actionNames", { _: Any?, t: Any? -> actions[t] ?: actions.getValue("avt") }) { patch(
            dev, "call", returnValue = mutableMapOf("Sink" to sink)) { asked ->
            capabilities.look(dev)
            capabilities.look(dev)
            assertEqual(asked.callCount, 1, "asked once")
        } }
        val c = capabilities.of(dev)
        assertEqual(listOf(c["volume"], c["gapless"], c["seek"], c["formats"]), listOf("none", false, true, listOf("flac", "mp3")))
        assertEqual(c["levelling"], "volume")
    }

    @Test fun test_a_device_that_does_not_tell_its_db_is_not_levelled() {
        val dev = ScriptedRenderer(udn = "uuid:cap-nodb")
        streammagic._known[dev.udn] = false
        addCleanup { streammagic._known.remove(dev.udn) }
        patch(renderers, "tellsDb", returnValue = false) {
            assertEqual(capabilities.levellingOff(dev), "db")
        }
    }
}


class LookTest : TestCase() {
    lateinit var dev: ScriptedRenderer
    lateinit var lists: Map<String, Set<String>>
    var sink: Any? = null  // what it says it plays, or an error
    override fun setUp() {
        for (name in listOf("_facts", "_look_at", "_refused", "_missed")) {
            val p = patcher(capabilities, camel(name), mutableMapOf<String, Any?>())
            p.start()
            addCleanup { p.stop() }
        }
        dev = ScriptedRenderer(udn = "uuid:cap-look")
        dev.services[CM] = Service(CM, "", "")
        streammagic._known[dev.udn] = false
        addCleanup { streammagic._known.remove(dev.udn) }
        lists = mapOf("rc" to setOf("SetVolume"), "avt" to setOf("Play", "SetNextAVTransportURI"))
        sink = "http-get:*:audio/flac:*"
    }

    /** How often a list of actions was asked for. */
    fun look(dev: ScriptedRenderer? = null): Int {
        val dev = dev ?: this.dev

        fun call(a: List<Any?>): Any? {
            val sink = this.sink
            if (sink is Exception) {
                throw sink
            }
            return if (sink != null) mutableMapOf("Sink" to sink) else mutableMapOf()
        }

        val names = { _: Any?, t: Any? -> lists.getValue(if (t == RC) "rc" else "avt") }
        patch(device, "actionNames", sideEffect = names) { asked -> patch(dev, "call", sideEffect = every(::call)) {
            capabilities.look(dev)
            return asked.callCount
        } }
    }

    fun formats(sink: Any?): Any? {
        capabilities._lookAt.clear()
        capabilities._facts.clear()
        this.sink = sink
        look()
        return capabilities.of(dev).getValue("formats")
    }

    @Test fun test_the_formats_a_device_says() {
        assertEqual(formats("http-get:*:*:*"), capabilities.FORMATS.keys.toList())
        assertEqual(formats("http-get:*:audio/*:*"), capabilities.FORMATS.keys.toList())
        assertEqual(formats("http-get:*:AUDIO/WAV;x=1:*,junk"), listOf("wav"))
        assertEqual(formats("http-get:*:video/mp4:*"), listOf<Any?>())
        for (nothing in listOf("", null, "junk", UpnpError("no"))) {
            assertIsNone(formats(nothing), nothing)
        }
        dev.services.remove(CM)
        assertIsNone(formats("http-get:*:audio/flac:*"))
    }

    @Test fun test_asked_again_after_a_while_until_it_answers_all() {
        lists = mapOf("rc" to setOf(), "avt" to setOf()); sink = null
        assertEqual(look(), 2)
        val c = capabilities.of(dev)
        assertEqual(listOf("volume", "gapless", "seek", "formats").map { k -> c.getValue(k) }, listOf("", null, null, null))
        assertEqual(look(), 0, "not at once")
        capabilities._lookAt[dev.udn] = capabilities._lookAt.getValue(dev.udn) - capabilities.LOOK_AGAIN
        lists = mapOf("rc" to setOf("SetVolume"), "avt" to setOf("Seek")); sink = "http-get:*:audio/flac:*"
        assertEqual(look(), 2)
        capabilities._lookAt[dev.udn] = capabilities._lookAt.getValue(dev.udn) - 10 * capabilities.LOOK_AGAIN
        assertEqual(look(), 0, "all is known")
    }

    @Test fun test_what_was_known_stays_when_it_stops_answering() {
        sink = null
        look()
        capabilities._lookAt.clear()
        lists = mapOf("rc" to setOf(), "avt" to setOf())
        look()
        assertEqual(capabilities.of(dev)["gapless"], true)
    }

    @Test fun test_a_list_that_did_not_come_is_asked_for_again() {
        for ((lists, sink) in listOf(
            Pair(mapOf("rc" to setOf(), "avt" to setOf("Play")), "http-get:*:audio/flac:*"),
            Pair(mapOf("rc" to setOf("SetVolume"), "avt" to setOf("Play")), null),
        )) {
            capabilities._lookAt.clear()
            this.lists = lists; this.sink = sink
            look()
            assertLess(capabilities._lookAt.getValue(dev.udn), math.inf, lists)
        }
    }

    @Test fun test_a_device_without_those_services_has_nothing_more_to_say() {
        dev.services.remove(RC); dev.services.remove(CM)
        lists = mapOf("rc" to setOf(), "avt" to setOf("Play"))
        look()
        assertEqual(capabilities._lookAt.getValue(dev.udn), math.inf)
    }

    @Test fun test_a_browser_is_not_asked_and_has_its_volume() {
        val browser = ScriptedRenderer(udn = "browser:cap")
        assertEqual(look(browser), 0)
        capabilities.volumeRefused(browser.udn)
        assertEqual(Pair(capabilities.volumeOff(browser), capabilities.levellingOff(browser)), Pair("", ""))
        assertEqual(capabilities.levellingOff(null), "volume")
    }

    @Test fun test_looking_in_the_background() {
        val known = ScriptedRenderer(udn = "uuid:cap-known")
        capabilities._lookAt[known.udn] = math.inf
        val made = threading.Timer(0, {})
        patch(made, "start") { start -> patch(threading, "Thread", sideEffect = { made }) { thread ->
            capabilities.lookSoon(listOf(dev, known, ScriptedRenderer(udn = "browser:1")))
            patch(capabilities, "look") { look ->  // what each of them is to do
                for (c in thread.callArgsList) {
                    (c.kwargs["target"] as () -> Any?)()
                }
                assertEqual(len(thread.callArgsList), 1)
                look.assertCalledOnce()
                assertIs(look.callArgs.args[0], dev)
            }
            start.assertCalledOnce()
        } }
    }

    @Test fun test_a_volume_that_moves_takes_a_refusal_back() {
        val udn = dev.udn
        capabilities.volumeMoved(udn, false)
        capabilities.volumeMoved(udn, true)
        capabilities.volumeMoved(udn, false)
        assertEqual(capabilities.volumeOff(dev), "", "the misses are counted anew")
        capabilities.volumeMoved(udn, false)
        assertEqual(capabilities.volumeOff(dev), "refused")
        capabilities.volumeMoved(udn, true)
        assertEqual(capabilities.volumeOff(dev), "")
    }

    @Test fun test_a_group_of_rooms_is_not_held_to_one_refusal() {
        capabilities.volumeRefused(dev.udn)
        patch(sonos, "roomNames", returnValue = listOf("One", "Two")) {
            assertEqual(capabilities.volumeOff(dev), "")
        }
    }

    @Test fun test_the_list_of_actions_says_there_is_no_volume() {
        lists = mapOf("rc" to setOf("GetVolume"), "avt" to setOf("Play"))
        look()
        assertEqual(capabilities.volumeOff(dev), "none")
    }
}
