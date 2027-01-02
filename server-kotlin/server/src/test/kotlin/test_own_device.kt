/** A phone, a tablet or a browser is a device for itself only, in every setting of the queues: shared/cases/own-device.json, on the server's own players. */
package test_own_device

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import test_zones.MAC
import test_zones.PHONE
import testing.*

val CASES = (json.loads((Path(__test__).parents[1] / "shared" / "cases" / "own-device.json").readText(encoding = "utf-8")) as Dict).list<Dict>("cases")
val CLIENTS = mapOf("mac" to MAC, "phone" to PHONE)


class OwnDeviceTest : test_zones.Zones() {
    lateinit var at: MutableMap<String, String>
    lateinit var names: Map<String, String>
    lateinit var called: Map<String, String>

    override fun setUp() {
        super.setUp()
        at = mutableMapOf("mac" to "", "phone" to "")  // what each keeps, as its answers say: X-Wax-Zone
        names = mapOf("speaker" to evo.udn, "kitchen" to _room("uuid:kitchen", "Kitchen").udn, "" to "")
        names = names or CLIENTS.entries.associate { (who, client) -> who to browser.udnOf(client) }
        called = names.entries.associate { (name, udn) -> udn to name }
    }

    fun zone(who: String): player.Player {
        return player.zoneFor(CLIENTS.getValue(who), at.getValue(who))
    }

    /** Every device does what it was told, and its player hears of it. */
    fun playOn() {
        for ((udn, pl) in player._zones.entries.toMutableList()) {
            val dev = renderers.get(udn)
            if (dev is browser.BrowserDevice) {
                val state = if (dev.uri.isNotEmpty()) dev.want else "STOPPED"
                dev.sync("tab", dictOf("cmd" to dev.cmd, "load" to dev.load, "seek" to dev.seekSeq, "uri" to dev.uri, "state" to state, "position" to 5, "duration" to 200))
            }
            if (dev != null) {
                pl.pollOnce()
            }
        }
    }

    fun step(s: Dict) {
        if (truthy(s["restart"])) {
            for (pl in player._zones.values) {
                pl._saveQueue()
            }
            player._zones.clear()
            for ((client, name) in listOf(Pair(MAC, "Chrome on Mac"), Pair(PHONE, "Safari on iPhone"))) {
                renderers._devices.pop(browser.udnOf(client))
                _browser(client, name)
            }
            return
        }
        val who = s.str("who")
        val client = CLIENTS.getValue(who); val own = names.getValue(who)
        if ("asks" in s) {
            at[who] = names.getValue(s.str("asks"))
        }
        if ("sets" in s) {
            player.setQueueMode(s.str("sets"), zone(who).zoneUdn())
        }
        if ("chooses" in s && truthy(s["refused"])) {
            assertRaises<UpnpError> {
                player.choose(client, zone(who), names.getValue(s.str("chooses")))
            }
        } else if ("chooses" in s) {
            at[who] = player.choose(client, zone(who), names.getValue(s.str("chooses"))).str("zone")
        }
        if ("plays" in s) {
            zone(who).playTracks(longs(s["plays"]), 0)
        }
        playOn()
        val pl = zone(who)
        val state = pl.state()
        at[who] = state.str("zone")
        val sees = s.dict("sees", dictOf())
        if ("listed" in sees) {
            val status = renderers.status(pl.zoneUdn(), own, player.queueMode(), player.queueAuto())
            assertEqual(status["renderers"].map { r -> called.getValue(r["udn"] as String) }.sorted(), sees["listed"].sorted())
        }
        val said = dictOf("on" to called.getValue(state.str("zone")), "queue" to pl.queue.map { e -> e.track }, "playing" to state["playing"])
        assertEqual(sees.keys.filter { k -> k in said }.associate { k -> k to said[k] }, sees.filter { (k, _) -> k in said })
    }

    @Test fun test_the_shared_cases() {
        var first = true
        for (case in CASES) {
            for (mode in case.list<String>("settings")) {
                if (!first) {
                    doCleanups()
                    tearDown()
                    setUp()
                }
                first = false
                player.setQueueMode(mode)
                for ((n, s) in case.list<Dict>("steps").withIndex()) {
                    subTest("case" to case["name"], "setting" to mode, "step" to n + 1, "what" to json.dumps(s)) {
                        step(s)
                    }
                }
            }
        }
    }

    fun _oneForAllAndOneOnThePhone(): List<player.Player> {
        player.setQueueMode("shared")
        for (s in listOf(dictOf("who" to "mac", "chooses" to "speaker"), dictOf("who" to "mac", "plays" to mutableListOf(1, 2)), dictOf("who" to "phone", "chooses" to "phone"), dictOf("who" to "phone", "plays" to mutableListOf(3)))) {
            step(s)
        }
        return listOf("speaker", "kitchen", "phone").map { n -> player.zone(names.getValue(n)) }
    }

    fun _queues(vararg players: player.Player): List<List<Long>> {
        return players.map { pl -> pl.queue.map { e -> e.track } }
    }

    @Test fun test_a_device_that_is_slow_to_say_that_it_plays_keeps_the_queue_of_all() {
        val (speaker, kitchen, phone) = _oneForAllAndOneOnThePhone()
        val dev = (kitchen.device ?: renderers.get(names.getValue("kitchen"))) as ScriptedRenderer; val real = dev.call

        fun slow(service: Any?, action: Any?, vararg kw: Pair<String, Any?>): Any? {
            val said = real(service, action, kw)
            return if (action == "GetTransportInfo") dictOf(*said.pairs, "CurrentTransportState" to "STOPPED") else said
        }

        patch(dev, "call", ::slow) {
            player.choose(PHONE, phone, names.getValue("kitchen"))
        }
        assertEqual(_queues(speaker, kitchen, phone), listOf(listOf<Any?>(), listOf(1, 2), listOf(3)))
    }

    @Test fun test_the_phone_that_is_left_is_silent_also_when_its_page_was_not_heard_of() {
        val (speaker, kitchen, phone) = _oneForAllAndOneOnThePhone()
        this.phone.seen = time.time() - 200
        player.choose(PHONE, phone, names.getValue("kitchen"))
        assertEqual(_queues(speaker, kitchen, phone), listOf(listOf<Any?>(), listOf(1, 2), listOf(3)))
        assertEqual(renderers.loadSettings()["renderer_udn"], names["kitchen"])
        val before = dictOf("cmd" to this.phone.cmd - 1, "uri" to this.phone.uri, "state" to "PLAYING", "position" to 20)
        assertEqual(this.phone.sync(this.phone.tab or { "t" }, before)["want"], "PAUSED_PLAYBACK")
    }

    @Test fun test_right_after_a_start_the_device_of_all_is_asked_whether_it_plays() {
        val (speaker, kitchen, phone) = _oneForAllAndOneOnThePhone()
        speaker.transport = "NO_MEDIA_PRESENT"; speaker.looked = false
        player.choose(PHONE, phone, names.getValue("kitchen"))
        assertEqual(_queues(speaker, kitchen, phone), listOf(listOf<Any?>(), listOf(1, 2), listOf(3)))
    }

    @Test fun test_a_device_that_does_not_wake_up_costs_nobody_a_queue() {
        for (playing in listOf(true, false)) {
            subTest("playing" to playing) {
                if (!playing) {
                    doCleanups()
                    tearDown()
                    setUp()
                }
                val (speaker, kitchen, phone) = _oneForAllAndOneOnThePhone()
                if (!playing) {
                    evo.transport = "PAUSED_PLAYBACK"
                    speaker._poll()
                }
                patch(kitchen, "wake", sideEffect = UpnpError("asleep")) { assertRaises<UpnpError> {
                    player.choose(PHONE, phone, names.getValue("kitchen"))
                } }
                assertEqual(_queues(speaker, kitchen, phone), listOf(listOf(1, 2), listOf<Any?>(), listOf(3)))
                assertEqual(renderers.loadSettings()["renderer_udn"], names["speaker"])
            }
        }
    }

    @Test fun test_the_settings_of_a_phone_are_its_own() {
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        try {
            for ((what, body) in listOf(
                Pair("max_volume", dictOf("max_volume" to 10)),
                Pair("power", dictOf("on" to false)),
                Pair("idle_sleep", dictOf("minutes" to 10)),
                Pair("levelling", dictOf("on" to true)),
                Pair("meters", dictOf()),
            )) {
                val req = urllib.request.Request("http://127.0.0.1:${httpd.serverAddress.second}/api/renderers/$what",
                                             data = json.dumps(dictOf("udn" to names["phone"], *body.pairs)).encode(),
                                             headers = mapOf("X-Wax-Client" to MAC, "Content-Type" to "application/json"))
                lateinit var refused: urllib.error.HTTPError
                subTest(what) { refused = assertRaises<urllib.error.HTTPError> {
                    urllib.request.urlopen(req, timeout = 5)
                } }
                assertEqual(refused.code, 403)
            }
        } finally {
            httpd.shutdown()
            httpd.serverClose()
        }
    }

    @Test fun test_a_full_disk_after_the_update_stops_no_server() {
        renderers.saveSettings("renderer_udn" to names["phone"])
        patch(renderers, "saveSettings", sideEffect = OSError(28, "No space left on device")) { patch(builtins, "print") {
            player.start()
        } }
    }

    @Test fun test_a_test_of_the_device_of_all_is_nothing_to_the_phone() {
        val (speaker, _, _) = _oneForAllAndOneOnThePhone()
        patch(speaker, "testing", true) {
            assertEqual(player.choose(PHONE, speaker, names.getValue("phone"))["zone"], names["phone"])
        }
    }

    /** Saved by an older version: nobody else is on it any more, and its queue stays with it. */
    @Test fun test_a_phone_that_was_the_device_of_all_before() {
        player.setQueueMode("shared")
        renderers.saveSettings("renderer_udn" to names["phone"], "renderer_location" to "browser:")
        zone("phone").device = phone
        at["phone"] = names.getValue("phone")
        player.zoneFor(PHONE, at.getValue("phone")).device = phone
        step(dictOf("who" to "phone", "plays" to mutableListOf(3)))
        at["mac"] = names.getValue("phone")
        step(dictOf("who" to "mac", "sees" to dictOf("listed" to mutableListOf("speaker", "kitchen", "mac"), "on" to "", "queue" to mutableListOf<Any?>())))
        step(dictOf("who" to "mac", "chooses" to "speaker"))
        step(dictOf("who" to "phone", "sees" to dictOf("on" to "phone", "queue" to mutableListOf(3), "playing" to true)))
    }

    @Test fun test_the_update_brings_everybody_back_to_the_last_device_of_the_house() {
        player.setQueueMode("shared")
        for ((n, name) in listOf("speaker", "kitchen", "phone").withIndex()) {
            val pl = player.zone(names.getValue(name))
            pl.add(listOf(n + 1L))
            pl._saveQueue()
            os.utime(pl.queueFile!!, Pair(1000.0 + n, 1000.0 + n))
        }
        renderers.saveSettings("renderer_udn" to names["phone"], "renderer_location" to "browser:")
        player._zones.clear()
        evo.calls.clear()
        player.start()
        at = mutableMapOf("mac" to names.getValue("phone"), "phone" to names.getValue("phone"))
        assertEqual(listOf("mac", "phone").map { who -> called[zone(who).zoneUdn()] }, listOf("kitchen", "phone"))
        assertEqual(listOf("mac", "phone").map { who -> zone(who).queue.map { e -> e.track } }, listOf(listOf(2), listOf(3)))
        playOn()
        val said = listOf("speaker", "kitchen").flatMap { name -> (renderers.get(names.getValue(name)) as ScriptedRenderer).calls.filter { c -> !c.startsWith("Get") } }
        assertEqual(said, listOf<Any?>(), "nothing starts by itself")
    }
}
