/** The devices and what is kept about each (server/renderers.py): the settings file, limits, meters, volume steps and the search. No network. */
package test_renderers

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.Service
import testing.*

fun device(udn: String = "uuid:amp", name: String = "Amp", location: String = "http://127.0.0.1:9/d.xml", manufacturer: String = "Maker", services: List<String> = listOf(AVT), room: String = ""): Device {
    return Device(location, udn, name, manufacturer, "Model", "MediaRenderer", services.associateWith { s -> Service(s, "", "") }.toMutableMap(), room)
}


open class Case : TestCase() {
    lateinit var file: Path
    lateinit var state: Dict
    lateinit var print: Mock
    val said: List<String> get() = print.calls.map { c -> c.args.joinToString(" ") { str(it) } }
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        file = Path(tmp.name) / "settings.json"
        state = sharedMap("searching" to false, "last_search" to 0.0, "listener_error" to "")
        patch(renderers, "SETTINGS_FILE", file)
        patch(renderers, "_known", sharedMap<String, Any?>("file" to null, "text" to ""))
        patch(renderers, "_later", 0.0)
        patch(renderers, "_devices", sharedMap<String, Device>())
        patch(renderers, "_seenAt", sharedMap<String, Double>())
        patch(renderers, "_rejected", sharedMap<String, Double>())
        patch(renderers, "_state", state)
        patch(config, "RENDERER_FILTER", "")
        patch(config, "RENDERER_HOSTS", "")
        val printing = patcher(builtins, "print")
        print = printing.start()
        addCleanup { printing.stop() }
    }

    /** Until the test ends. One for a block only, with a Mock: `testing.patch`. */
    fun patch(target: Any, name: String, value: Any?) {
        val p = patcher(target, name, value)
        p.start()
        addCleanup { p.stop() }
    }

    fun add(vararg devices: Device) {
        for (d in devices) {
            renderers._devices[d.udn] = d
        }
    }
}


class SettingsFileTest : Case() {
    @Test fun test_a_file_that_is_not_an_object_is_damaged() {
        file.writeText("[1]")
        assertEqual(renderers.loadSettings(), dictOf())
        val aside = file.parent.glob("settings.json.damaged-*").toMutableList()
        assertEqual(aside.map { a -> a.readText() }, listOf("[1]"))
        assertIn("no copy to go back to", said.last())
    }

    @Test fun test_a_damaged_copy_is_no_copy() {
        file.writeText("{")
        file.withName("settings.json.bak").writeText("{")
        assertEqual(renderers.loadSettings(), dictOf())
        assertFalse(file.exists())
    }

    @Test fun test_the_copy_takes_the_place_of_a_damaged_file() {
        file.writeText("{")
        file.withName("settings.json.bak").writeText("{\"a\": 1}")
        assertEqual(renderers.loadSettings(), dictOf("a" to 1))
        assertEqual(json.loads(file.readText()), dictOf("a" to 1))
    }

    @Test fun test_a_file_that_cannot_be_read() {
        renderers.saveSettings("a" to 1)
        patch(renderers, "_read", sideEffect = PermissionError(null, "denied")) {
            assertEqual(renderers.loadSettings(), dictOf("a" to 1), "the last that was known")
            renderers._known.putAll(dictOf("file" to null))
            file.withName("settings.json.bak").unlink()
            assertEqual(renderers.loadSettings(), dictOf())
            assertEqual(said.last(), "  settings.json cannot be read: denied")
            assertRaises<OSError> {
                renderers.saveSettings("b" to 2)
            }
        }
        assertEqual(json.loads(file.readText()), dictOf("a" to 1), "nothing was lost")
    }

    @Test fun test_a_copy_that_cannot_be_written_stops_no_save() {
        val real = original(renderers, "_write")

        fun write(file: Path, text: String) {
            if (file.name.endsWith(".bak")) {
                throw OSError("full")
            }
            real(file, text)
        }

        patch(renderers, "_write", ::write) {
            renderers.saveSettings("a" to 1)
        }
        assertEqual(json.loads(file.readText()), dictOf("a" to 1))
        assertEqual(said, listOf("  no copy of the settings could be kept: full"))
    }

    @Test fun test_a_copy_is_made_at_the_start_of_what_was_read_only() {
        renderers.keepSettingsCopy()
        val copy = file.withName("settings.json.bak")
        assertFalse(copy.exists(), "no settings, no copy")
        file.writeText("{\"a\": 2}")
        renderers.keepSettingsCopy()
        assertEqual(copy.readText(), "{\"a\": 2}")
    }
}


class LimitsTest : Case() {
    @Test fun test_the_highest_volume() {
        assertEqual(renderers.setMaxVolume("uuid:a", int("40")), 40)
        assertEqual(renderers.maxVolume("uuid:a"), 40)
        assertEqual(renderers.maxVolume("uuid:b"), 100)
        renderers.setMaxVolume("uuid:a", 100)
        assertEqual(renderers.loadSettings()["max_volume"], dictOf(), "no limit is nothing kept")
        for (bad in listOf(0, 101)) {
            assertRaises<ValueError> {
                renderers.setMaxVolume("uuid:a", bad)
            }
        }
        for (bad in listOf(0, 101, "40", null)) {
            renderers.saveSettings("max_volume" to dictOf("uuid:a" to bad))
            assertEqual(renderers.maxVolume("uuid:a"), 100, bad)
        }
    }

    @Test fun test_a_browser_outside_has_the_settings_it_has_at_home() {
        renderers.saveSettings("max_volume" to dictOf("browser:1" to 30), "idle_sleep" to dictOf("browser:1" to 60))
        assertEqual(Pair(renderers.maxVolume("browser:1@ann"), renderers.idleSleep("browser:1@ann")), Pair(30, 60))
        assertEqual(renderers.said("uuid:a@b"), "uuid:a@b")
    }

    @Test fun test_the_minutes_before_sleep() {
        assertEqual(renderers.idleSleep("uuid:a"), 20)
        assertEqual(renderers.setIdleSleep("uuid:a", 0), 0)
        assertEqual(renderers.idleSleep("uuid:a"), 0)
        for (bad in listOf(15, true, false, "10", null)) {
            subTest("bad" to bad) { assertRaisesRegex<ValueError>("minutes must be one of 0, 10, 20") {
                renderers.setIdleSleep("uuid:a", bad)
            } }
        }
        renderers.saveSettings("idle_sleep" to dictOf("uuid:a" to 7))
        assertEqual(renderers.idleSleep("uuid:a"), 20)
    }
}


class MeterTest : Case() {
    @Test fun test_settings_of_the_meters() {
        assertEqual(renderers.meterSettings("uuid:a"), renderers.METER_DEFAULTS)
        val got = renderers.setMeterSettings("uuid:a", "delay_ms" to "-2000", "power_w" to "5000", "sensitivity" to "130")
        assertEqual(got, dictOf("delay_ms" to -2000, "power_w" to 5000, "sensitivity" to 130))
        assertEqual(renderers.setMeterSettings("uuid:a"), got, "nothing said, nothing changed")
        for (bad in listOf(dictOf("delay_ms" to 2001), dictOf("delay_ms" to -2001), dictOf("power_w" to 0), dictOf("power_w" to 5001), dictOf("sensitivity" to 49), dictOf("sensitivity" to 131))) {
            subTest("bad" to bad) { assertRaises<ValueError> {
                renderers.setMeterSettings("uuid:a", *bad.pairs)
            } }
        }
        assertEqual(renderers.meterSettings("uuid:a"), got)
    }

    @Test fun test_what_is_kept_wrong_counts_as_not_kept() {
        for (bad in listOf(dictOf("delay_ms" to 2001, "power_w" to 0, "sensitivity" to 200), dictOf("delay_ms" to "5", "power_w" to 1.5, "sensitivity" to null))) {
            renderers.saveSettings("meters" to dictOf("uuid:a" to bad))
            assertEqual(renderers.meterSettings("uuid:a"), renderers.METER_DEFAULTS, bad)
        }
    }

    @Test fun test_old_things_kept_are_dropped_at_the_next_save() {
        renderers.saveSettings("meters" to dictOf("uuid:a" to dictOf("theme" to "blue", "follow_volume" to true)))
        renderers.setMeterSettings("uuid:a", "delay_ms" to 10)
        assertEqual(renderers.loadSettings().dict("meters")["uuid:a"], dictOf("theme" to "blue", "delay_ms" to 10))
    }

    @Test fun test_following_the_volume_is_forgotten() {
        renderers.saveSettings("meters" to dictOf("uuid:a" to dictOf("follow_volume" to true, "delay_ms" to 5), "uuid:b" to dictOf("delay_ms" to 1), "odd" to 3))
        assertEqual(renderers.forgetOldMeterSettings(), 1)
        assertEqual(renderers.loadSettings()["meters"], dictOf("uuid:a" to dictOf("delay_ms" to 5), "uuid:b" to dictOf("delay_ms" to 1), "odd" to 3))
        val before = renderers.saves
        assertEqual(renderers.forgetOldMeterSettings(), 0)
        assertEqual(renderers.saves, before, "nothing saved")
        renderers.saveSettings("meters" to listOf<Any?>())
        assertEqual(renderers.forgetOldMeterSettings(), 0)
    }
}


class VolumeStepsTest : Case() {
    @Test fun test_what_says_nothing_is_not_learned() {
        for ((step, db) in listOf(Pair(0, -20), Pair(101, -20), Pair(10, -100), Pair(10, 21))) {
            renderers.learnVolume("uuid:a", step, float(db))
        }
        assertFalse(renderers.tellsDb("uuid:a"))
        renderers.learnVolume("uuid:a", 10, -40.04)
        assertTrue(renderers.tellsDb("uuid:a"))
        val before = renderers.saves
        renderers.learnVolume("uuid:a", 10, -40.01)
        assertEqual(renderers.saves, before, "the same, not saved again")
    }

    @Test fun test_a_damaged_curve() {
        for (raw in listOf("nonsense", listOf(listOf("a", 1), listOf(1), 5, listOf(2, null)))) {
            renderers.saveSettings("meters" to dictOf("uuid:a" to dictOf("curve" to raw)))
            assertFalse(renderers.tellsDb("uuid:a"), raw)
        }
    }

    @Test fun test_a_browser_is_its_gain() {
        assertEqual(renderers.dbAtStep("browser:1", 100), 0.0)
        assertEqual(renderers.dbAtStep("browser:1", 50), -6.0)
        assertEqual(renderers.dbAtStep("browser:1", 0), -120.0)
    }

    fun curve(vararg points: Pair<Int, Int>) {
        renderers.saveSettings("meters" to dictOf("uuid:a" to dictOf("curve" to points.map { p -> p.toList() })))
    }

    fun at(step: Int): Double? {
        return renderers.dbAtStep("uuid:a", step)
    }

    @Test fun test_between_and_beyond_the_steps_seen() {
        assertIsNone(at(10))
        curve(Pair(20, -40), Pair(30, -34))
        assertEqual(Pair(at(20), at(25)), Pair(-40.0, -37.0))
        assertEqual(at(40), -28.0, "the slope of the last two, 0.6")
        assertEqual(at(10), -46.0, "below, the slope of the first two")
        curve(Pair(20, -60), Pair(30, -30))
        assertEqual(at(40), -23.0, "3 dB a step is never carried up: 0.7")
        curve(Pair(20, -40), Pair(30, -40))
        assertEqual(Pair(at(40), at(10)), Pair(-38.0, -42.0), "a flat curve still rises 0.2 a step")
    }

    @Test fun test_one_step_seen() {
        curve(Pair(20, -40))
        assertEqual(Pair(at(30), at(10)), Pair(-33.0, -55.0))
    }

    @Test fun test_never_above_twenty_db() {
        curve(Pair(10, 18))
        assertEqual(at(100), 20.0)
    }

    @Test fun test_the_step_closest_to_a_level() {
        assertIsNone(renderers.stepForDb("uuid:a", -30.0))
        curve(Pair(20, -40), Pair(30, -30))
        assertEqual(renderers.stepForDb("uuid:a", -35.2), 25)
        assertEqual(renderers.stepForDb("uuid:a", 0.0, top = 40), 40, "never above the limit")
        assertEqual(renderers.stepForDb("uuid:a", -30.0, top = 0), 1)
    }
}


class RegistryTest : Case() {
    @Test fun test_which_devices_are_ours() {
        val amp = device(manufacturer = "Maker", name = "Kitchen")
        assertTrue(renderers.matches(amp))
        assertFalse(renderers.matches(device(services = listOf())))
        for ((wanted, ours) in listOf(Pair("maker", true), Pair(" KITCHEN ", true), Pair("model", true), Pair("other", false))) {
            patch(config, "RENDERER_FILTER", wanted) {
                assertEqual(renderers.matches(amp), ours, wanted)
            }
        }
    }

    @Test fun test_a_description_is_loaded_once() {
        val first: Device?
        patch(device, "load", returnValue = device()) { load ->
            first = renderers.addLocation("http://127.0.0.1:9/d.xml")
            assertIs(renderers.addLocation("http://127.0.0.1:9/d.xml"), first)
            assertEqual(load.callCount, 1)
        }
        assertIs(renderers.get("uuid:amp"), first)
    }

    @Test fun test_one_that_is_not_ours_is_not_listed() {
        patch(device, "load", returnValue = device(services = listOf())) { load ->
            assertIsNone(renderers.addLocation("http://x/d.xml"))
            assertIsNone(renderers.addLocation("http://x/d.xml"))
            assertEqual(load.callCount, 1)
            assertIsNone(renderers.addLocation("http://x/d.xml", force = true))
            assertEqual(load.callCount, 2, "asked for, asked again")
        }
        assertEqual(renderers.allDevices(), listOf<Any?>())
    }

    @Test fun test_why_it_is_not_usable_is_said_when_asked_for() {
        patch(device, "load", sideEffect = ValueError("odd")) {
            assertIsNone(renderers.addLocation("http://x/d.xml"))
            assertEqual(said, listOf<Any?>())
            assertIsNone(renderers.addLocation("http://x/d.xml", force = true))
        }
        assertEqual(said, listOf("  renderer at http://x/d.xml not usable: odd"))
    }

    @Test fun test_a_sonos_speaker_goes_by_its_room() {
        for ((is_, room, name) in listOf(Triple(true, "Kitchen", "Kitchen"), Triple(true, "", "10.0.0.5 - RINCON"), Triple(false, "Kitchen", "10.0.0.5 - RINCON"))) {
            renderers._devices.clear()
            subTest("sonos" to is_, "room" to room) { patch(
                device, "load", returnValue = device(name = "10.0.0.5 - RINCON", room = room)) { patch(sonos, "isSonos",
                { _: Any? -> is_ }) {
                assertEqual(renderers.addLocation("http://x/d.xml")!!.name, name)
            } } }
        }
    }

    @Test fun test_groups_are_asked_about_and_new_speakers_added() {
        add(device("uuid:b", "b"), device("uuid:a", "A"))
        val added = mutableListOf<Any?>()
        patch(sonos, "refresh", 
            { devices: List<Device>, now: Boolean -> devices.map { d -> d.name } + listOf(str(now)) }) { patch(
            renderers, "addLocation", { location: Any?, _: Any? -> added.add(location); null }) {
            renderers.refreshGroups(now = true)
        } }
        assertEqual(added, listOf("A", "b", "True"), "by name, whatever its capitals")
    }

    @Test fun test_a_group_plays_through_its_leader_once_it_is_known() {
        patch(sonos, "leader", { _: Any? -> "uuid:lead" }) {
            assertEqual(renderers.playsFor("uuid:a"), "uuid:a")
            add(device("uuid:lead"))
            assertEqual(renderers.playsFor("uuid:a"), "uuid:lead")
        }
    }
}


class StatusTest : Case() {
    override fun setUp() {
        super.setUp()
        patch(renderers, "refreshGroups", { })
        add(device("uuid:a", "Attic"), device("browser:1", "This browser"), device("browser:2", "Another"))
    }

    @Test fun test_each_page_sees_only_its_own_browser() {
        val got = renderers.status(own = "browser:1", selected = "uuid:a", queueMode = "shared", queueAuto = true)
        assertEqual(got["renderers"].map { r -> r["udn"] }, listOf("uuid:a", "browser:1"))
        assertEqual(got["renderers"].map { r -> r["selected"] }, listOf(true, false))
        assertEqual(Triple(got["selected"], got["queue_mode"], got["queue_auto"]), Triple("uuid:a", "shared", true))
    }

    @Test fun test_the_saved_one_is_selected_when_a_page_says_nothing() {
        renderers.saveSettings("renderer_udn" to "uuid:a", "levelling" to dictOf("uuid:a" to true), "max_volume" to dictOf("uuid:a" to 60))
        renderers._seenAt["uuid:a"] = 12.0
        val got = renderers.status()
        assertEqual(got["selected"], "uuid:a")
        val row = got.list<Any?>("renderers")[0]
        assertEqual(listOf(row["selected"], row["levelling"], row["max_volume"], row["last_seen"], row["idle_sleep"]), listOf(true, true, 60, 12.0, 20))
    }

    @Test fun test_a_speaker_in_a_group_has_no_line_of_its_own() {
        add(device("uuid:b", "Bath"), device("uuid:c", "Cellar"))
        val got = patch(sonos, "leader",
            { udn: Any? -> if (udn == "uuid:b") "uuid:a" else udn }) { patch(sonos, "unseen",
            { udn: Any? -> udn == "uuid:c" }) {
            renderers.status(selected = "uuid:b")
        } }
        assertEqual(got["renderers"].map { r -> r["udn"] }, listOf("uuid:a"))
        assertEqual(Pair(got["selected"], got.list<Any?>("renderers")[0]["selected"]), Pair("uuid:a", true))
    }
}


class SearchTest : Case() {
    val FOUND = "http://10.0.0.9:8050/d.xml"

    @Test fun test_a_streamer_says_where_its_description_is() {
        val asked = mutableListOf<Any?>()

        fun httpGet(url: String, timeout: Double): ByteArray {
            asked.add(Pair(url, timeout))
            return b("{\u0022data\u0022: {\u0022udn\u0022: \u0022a b/../c\u0022}}")
        }

        patch(device, "httpGet", ::httpGet) {
            assertEqual(renderers.streammagicLocation("10.0.0.7"), "http://10.0.0.7:8050/a%20b/../c/description.xml")
        }
        assertEqual(asked, listOf(Pair("http://10.0.0.7/smoip/system/info", 0.8)))
    }

    @Test fun test_every_address_of_the_house_network_is_asked_but_ours() {
        patch(renderers, "streammagicLocation", { ip: String, _: Any? -> if (ip.endsWith(".2") || ip.endsWith(".9")) "loc:$ip" else null }) {
            assertEqual(renderers.streammagicSweep("192.168.4.2"), mutableSetOf("loc:192.168.4.9"))
        }
    }

    @Test fun test_no_sweep_of_anything_but_a_house_network() {
        testing.patch(renderers, "streammagicLocation") { ask ->
            assertEqual(renderers.streammagicSweep("8.8.8.8"), mutableSetOf<String>())
            assertEqual(renderers.streammagicSweep("not an address"), mutableSetOf<String>())
            ask.assertNotCalled()
        }
    }

    fun search(msearch: List<String> = listOf(), told: Map<String, String> = mapOf(), sweep: Boolean = true): Triple<List<Pair<String, Boolean>>, List<String>, List<Pair<String, Double>>> {
        val added = sharedList<Pair<String, Boolean>>(); val swept = mutableListOf<String>(); val asked = mutableListOf<Pair<String, Double>>()
        patch(ssdp, "lanIps",
            { listOf("10.0.0.2") }) { patch(ssdp, "msearch",
            { msearch.toMutableSet() }) { patch(
            renderers, "streammagicLocation", { ip: String, timeout: Double -> asked.add(Pair(ip, timeout)); told[ip] }) { patch(
            renderers, "streammagicSweep", { ip: String -> swept.add(ip); mutableSetOf("swept") }) { patch(
            renderers, "addLocation", { loc: String, force: Boolean -> added.add(Pair(loc, force)); null }) {
            renderers.search(sweep = sweep)
        } } } } }
        return Triple(added.sortedBy { it.first }, swept, asked)
    }

    @Test fun test_one_round_of_searching() {
        renderers.saveSettings("renderer_location" to "saved")
        val answered = mutableListOf(FOUND, "http://8.8.8.8/d.xml", "http://127.0.0.1:8780/", "http://amp.example.com/d.xml", "https://10.0.0.9/d.xml")
        val (added, swept, asked) = patch(config, "RENDERER_HOSTS", " 10.0.0.7, ,10.0.0.8") {
            search(answered, mapOf("10.0.0.7" to "by-hand"))
        }
        assertEqual(added, listOf(Pair("by-hand", true), Pair(FOUND, true), Pair("saved", true), Pair("swept", true)), "of those that answered, the one at home")
        assertEqual(Pair(swept, asked), Pair(listOf("10.0.0.2"), listOf(Pair("10.0.0.7", 3), Pair("10.0.0.8", 3))))
        assertFalse(state["searching"])
        assertGreater(state["last_search"], 0)
    }

    @Test fun test_without_a_sweep() {
        assertEqual(search(listOf(FOUND), sweep = false).let { (added, swept, _) -> Pair(added, swept) }, Pair(listOf(Pair(FOUND, true)), listOf<Any?>()))
    }

    @Test fun test_one_search_at_a_time() {
        state["searching"] = true
        assertEqual(search(listOf(FOUND)), Triple(listOf<Any?>(), listOf<Any?>(), listOf<Any?>()))
        assertEqual(state, dictOf("searching" to true, "last_search" to 0.0, "listener_error" to ""))
    }

    @Test fun test_a_search_that_fails_ends_all_the_same() {
        patch(ssdp, "lanIps", sideEffect = OSError("no network")) {
            assertRaises<OSError> {
                renderers.search()
            }
        }
        assertFalse(state["searching"])
    }

    @Test fun test_a_search_asked_for_runs_beside() {
        val beside = threading.Thread({})
        testing.patch(beside, "start") { start -> patch(threading, "Thread", returnValue = beside) { thread -> testing.patch(renderers, "search") { search ->
            renderers.requestSearch(sweep = false)
            search.assertNotCalled()
            @Suppress("UNCHECKED_CAST")
            (thread.callArgs.kwargs["target"] as () -> Any?)()
            search.assertCalledOnceWith(false)
            assertEqual(thread.callArgs.kwargs["daemon"], true)
            start.assertCalledOnce()
        } } }
    }

    @Test fun test_which_announcements_are_followed() {
        val kinds = listOf("urn:x:device:MediaRenderer:1", "upnp:rootdevice", "urn:x:service:AVTransport:1", "urn:x:device:Printer:1")
        val add = testing.patch(renderers, "addLocation") { add ->
            for ((n, nt) in kinds.withIndex()) {
                renderers._onNotify("http://10.0.0.9/$n", nt)
                renderers._onNotify("http://8.8.8.8/$n", nt)
            }
            add
        }
        assertEqual(add.callArgsList.map { c -> c.args }, (0 until 3).map { n -> listOf("http://10.0.0.9/$n") }, "a player, and one at home")
    }
}


class KeptPlaceTest : Case() {
    @Test fun test_the_place_of_the_chosen_device_is_kept_once() {
        add(device("uuid:a", location = "http://new/d.xml"), device("browser:1"))
        for ((saved, kept) in listOf(
            Pair(dictOf("renderer_udn" to "uuid:a"), "http://new/d.xml"),
            Pair(dictOf("renderer_udn" to "uuid:a", "renderer_location" to "http://old/d.xml"), "http://old/d.xml"),
            Pair(dictOf("renderer_udn" to "browser:1"), null),
            Pair(dictOf("renderer_udn" to "uuid:gone"), null),
        )) {
            subTest("saved" to saved) {
                file.writeText(json.dumps(saved))
                renderers._keepLocation()
                assertEqual(renderers.loadSettings()["renderer_location"], kept)
            }
        }
    }

    @Test fun test_a_disk_that_does_not_take_it() {
        add(device("uuid:a"))
        renderers.saveSettings("renderer_udn" to "uuid:a")
        patch(renderers, "saveSettings", sideEffect = OSError("full")) {
            renderers._keepLocation()
        }
        assertEqual(said, listOf("  the place of Amp is not kept: full"))
    }
}


class StartTest : Case() {
    @Test fun test_listens_then_searches_then_keeps_looking() {
        val done = mutableListOf<Any?>()

        fun listens(it: ssdp.NotifyListener) {
            done.add(Pair("listener", it.onAlive))
            it.error = "no port"
            done.add("listening")
        }

        class Thread(val target: () -> Any?) : threading.Thread(target) {
            override fun start() {
                target()
            }
        }

        patch(ssdp.NotifyListener::class, "start",
            ::listens) { patch(threading, "Thread",
            { target: () -> Any?, _: Any?, _: Any? -> Thread(target) }) { patch(time, "sleep",
            { s: Any? -> done.add(Pair("slept", s)) }) { patch(
            renderers, "forgetOldMeterSettings", { done.add("forgot"); 0 }) { patch(
            renderers, "search", { sweep: Any? -> done.add(Pair("search", sweep)) }) { patch(
            renderers, "keepLooking", { done.add("looking") }) {
            renderers.start()
        } } } } } }
        assertEqual(done, listOf("forgot", Pair("listener", renderers::_onNotify), "listening", Pair("slept", 0.5), Pair("search", true), "looking"))
        assertEqual(state["listener_error"], "no port")
    }
}
