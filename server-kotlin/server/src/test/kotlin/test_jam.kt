/** A jam with friends (server/jam.py): when there can be one, its code, its guests and its end, and what whoever is at home asks of it. */
package test_jam

import base.*
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.*
import server.upnp.device.UpnpError
import testing.*

val NAME = "music.example.com"
val IN_TURNS = original(player, "inTurns"); val WATCH = original(jam, "_watch")  // the real ones


open class Jams : TestCase() {
    var past: Int = 0
    var dealt: Int = 0
    var now: Double = 0.0
    lateinit var songs: List<Long>
    var outside: Boolean = false
    lateinit var opened: String
    lateinit var dev: test_queue_cases.Renderer
    lateinit var pl: player.Player
    val ids get() = test_queue_cases.QueueCasesTest.ids
    companion object {
        @BeforeClass @JvmStatic fun setUpClass() {
            test_queue_cases.QueueCasesTest.setUpClass()
        }
    }

    override fun setUp() {
        IN_TURNS; WATCH  // taken before anything stands in for them
        dealt = 0; past = dealt
        now = 1000.0
        val queue = test_queue_cases.QueueCasesTest()
        queue.begin(true)
        dev = queue.dev; pl = queue.pl
        songs = ids.values.toList()
        for (p in listOf(
            patcher(jam, "BUILT", true), patcher(jam, "_jam", null), patcher(jam, "_numbers", 0),
            patcher(jam, "_watch", { j: Any? -> }), patcher(time, "monotonic", { now }),
            patcher(signin, "isOn", { outside }), patcher(signin, "host", { NAME }), patcher(signin, "opened", { d: Any? -> opened }),
            patcher(player, "inTurns", { if (pl.turns != null) listOf(pl) else listOf<player.Player>() }),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        outside = true; opened = "once"
        renderers.saveSettings("jam" to false)
        jam.turnOn(true)
        pl.playTracks(songs.cut(0, 4))
        pl.pollOnce()
    }

    fun code(): String {
        return jam.state().str("address").partition("#").third
    }

    fun comes(what: () -> Any?) {
        val until = time.perfCounter() + 3
        while (!truthy(what())) {
            assertLess(time.perfCounter(), until, "it does not come")
            time.sleep(0.005)
        }
    }

    fun refuses(why: String, what: () -> Any?) {
        val e = assertRaises<jam.Refused> {
            what()
        }
        assertEqual(e.why, why)
    }
}


class JamTest : Jams() {
    @Test fun test_nothing_turns_it_on_before_it_is_built() {
        patch(jam, "BUILT", false) {
            assertFalse(jam.ready(), "nor does a setting that was saved")
            assertEqual(jam.public(), dictOf("on" to false, "off" to "This is not ready yet.", "built" to false))
            assertRaises<ValueError> {
                jam.turnOn(true)
            }
            refuses("off") { jam.start(pl) }
            assertNotIn("jam", hello.answer()["can"])
        }
    }

    @Test fun test_it_is_built_and_off_on_a_new_server_and_on_an_updated_one() {
        assertIn("\n    var BUILT = true", (Path(__test__).resolve().parent.parent / "kotlin/server/src/main/kotlin/server/jam.kt").readText())
        for ((name, kept) in listOf(Pair("new", null), Pair("updated", dictOf("volume" to 20, "podcasts" to true, "queue_mode" to "shared")), Pair("odd", dictOf("jam" to "yes")), Pair("odd", dictOf("jam" to 1)))) {
            subTest(name) { with_(tempfile.TemporaryDirectory()) { d ->
                val file = Path(d) / "settings.json"
                if (kept != null) {
                    file.writeText(json.dumps(kept))
                }
                patch(renderers, "SETTINGS_FILE", file) {
                    assertEqual(Pair(jam.ready(), jam.public()), Pair(false, dictOf("on" to false, "off" to "", "built" to true)))
                    assertEqual(jam.forPage(), "")
                    refuses("off") { jam.start(pl) }
                }
            } }
        }
    }

    @Test fun test_it_needs_the_way_in() {
        assertIn("jam", hello.answer()["can"])
        outside = false
        assertFalse(jam.ready())
        assertEqual(jam.public(), dictOf("on" to false, "off" to "Turn on Wax Everywhere first.", "built" to true))
        refuses("off") { jam.start(pl) }
    }

    @Test fun test_it_starts() {
        val s = jam.start(pl, "Sam")
        assertEqual(listOf(s["running"], s["name"], s["letter"], s["guests"], s["may_skip"]), listOf(true, "Sam", "S", listOf<Any?>(), false))
        assertRegex(s.str("address"), """\Ahttps://$NAME/jam#[\w-]{43}\Z""")
        assertEqual(Triple(s["code_seconds"], s["seconds"], s.dict("player")["udn"]), Triple(900, 21600, dev.udn))
        assertEqual(pl.turns, listOf(0))
        refuses("runs") { jam.start(pl, "Kim") }
    }

    @Test fun test_the_name_of_the_profile_when_none_is_said() {
        assertEqual(jam.start(pl)["name"], jam._ownName(profiles.MAIN))
        patch(profiles, "public", returnValue = listOf(dictOf("id" to profiles.MAIN, "name" to "‮"))) {
            assertEqual(jam._ownName(profiles.MAIN), "Home")
        }
    }

    @Test fun test_not_for_a_browser_nor_in_private() {
        patch(browser, "isBrowser", returnValue = true) {
            refuses("browser") { jam.start(pl) }
        }
        pl.outside = true
        refuses("browser") { jam.start(pl) }
        pl.outside = false
        val dev = pl.device; pl.device = null
        refuses("browser") { jam.start(pl) }
        pl.device = dev
        patch(player.Player::class, "incognito", true) {
            refuses("private") { jam.start(pl) }
        }
    }

    @Test fun test_guests_come_with_the_code() {
        jam.start(pl, "Sam")
        val (secret, n) = jam.join(this.code(), " Lea ")
        assertEqual(Triple(n, jam.guest(secret)!!.name, pl.turns), Triple(1, "Lea", listOf(0, 1)))
        for (code in listOf("", "x", null, 5, this.code().cut(0, -1), this.code() + "A", "é".repeat(43), "\ud800", "x".repeat(5000))) {
            refuses("code") { jam.join(code, "Tom") }
        }
        val (other, m) = jam.join(this.code(), "Tom")
        assertEqual(Triple(jam.guest(secret)!!.name, jam.guest(other)!!.name, m), Triple("Lea", "Tom", 2))
        for (wrong in listOf("\ud800", "", null, 7, "x", secret + "x", "x".repeat(5000))) {
            assertIsNone(jam.guest(wrong))
        }
        assertNotIn(secret, repr(jam._jam), "only its hash is kept")
    }

    @Test fun test_the_code_is_over() {
        jam.start(pl, "Sam")
        val old = code()
        val (secret, _) = jam.join(old, "Lea")
        this.now += jam.GOOD
        assertEqual(Pair(jam.state()["address"], jam.state()["code_seconds"]), Pair("", 0))
        refuses("code") { jam.join(old, "Tom") }
        refuses("code") { jam.join("", "Tom") }
        assertTrue(jam.guest(secret), "who is in stays in")
        jam.newCode()
        assertNotEqual(code(), old)
        refuses("code") { jam.join(old, "Tom") }
        val now = code()
        jam.close()
        refuses("code") { jam.join(now, "Tom") }
        refuses("code") { jam.join("", "Tom") }
    }

    @Test fun test_so_many_guests_and_the_same_one_again_is_no_new_one() {
        jam.start(pl, "Sam")
        val (secret, n) = jam.join(code(), "Lea")
        for (name in listOf("Lea B", "Lea C")) {
            assertEqual(jam.join("", name, secret), Pair(secret, n))
        }
        for (i in 0 until jam.MOST_GUESTS - 1) {
            jam.join(code(), "G$i")
        }
        val colors = jam.state().list<Dict>("guests").map { g -> g.str("color") }
        assertEqual(Pair(colors.cut(0, 8).sorted(), colors.toSet().containsAll(colors.cut(8))), Pair(profiles.COLORS.sorted(), true))
        jam.sendAway(10)
        jam.newCode()
        refuses("later") { jam.join(code(), "Another") }
        patch(jam._jam!!.comes, "at", jam._jam!!.comes.at - 3.1) {  // a moment later
            jam.join(code(), "Another")
        }
        assertEqual(len(jam.state()["guests"]), jam.MOST_GUESTS)
        refuses("full") { jam.join(code(), "One more") }
        assertEqual(jam.state().list<Dict>("guests").map { g -> g["name"] }.cut(0, 2), listOf("Lea C", "G0"))
    }

    @Test fun test_eight_guests_have_eight_colours_also_when_somebody_left() {
        jam.start(pl, "Sam")
        val numbers = (0 until 3).map { i -> jam.join(code(), "G$i").second }
        jam.sendAway(numbers[1])
        jam.newCode()
        for (i in 0 until 6) {
            jam.join(code(), "H$i")
        }
        assertEqual(jam.state().list<Dict>("guests").map { g -> g.str("color") }.sorted(), profiles.COLORS.sorted())
        assertEqual(jam.state()["by"], profiles.MAIN)
    }

    @Test fun test_somebody_is_sent_away() {
        jam.start(pl, "Sam")
        val code = this.code()
        val (secret, n) = jam.join(code, "Lea")
        pl.guestAdds(songs[5], n, profiles.MAIN, 10)
        assertEqual(jam.state().list<Dict>("guests")[0]["waiting"], 1)
        jam.sendAway(n)
        assertEqual(Triple(jam.guest(secret), jam.state()["guests"], jam.state()["address"]), Triple(null, listOf<Any?>(), ""))
        assertEqual(pl.queue.map { e -> e.guest }.toMutableSet(), mutableSetOf(0))
        refuses("code") { jam.join(code, "Lea again") }
        refuses("code") { jam.join(code, "Lea again", secret) }
        refuses("guest") { jam.sendAway(n) }
        jam.newCode()
        assertEqual(jam.join(this.code(), "Tom").second, n + 1, "a number is never given again")
    }

    @Test fun test_the_end_leaves_nothing() {
        jam.start(pl, "Sam")
        val (secret, n) = jam.join(code(), "Lea")
        pl.guestAdds(songs[5], n, profiles.MAIN, 10)
        jam.end()
        assertEqual(listOf(jam._jam, jam.guest(secret), pl.turns, len(pl.queue)), listOf(null, null, null, 5))
        assertFalse(jam.state()["running"])
        for (asked in listOf<() -> Any?>(
            { jam.newCode() },
            { jam.close() },
            { jam.rename("Kim") },
            { jam.letSkip(true) },
            { jam.sendAway(n) },
        )) {
            refuses("none", asked)
        }
        refuses("code") { jam.join("x", "y") }  // a stranger hears no more than for a wrong one
        jam.end()
        jam.start(pl, "Kim")
        assertIsNone(jam.guest(secret))
        assertEqual(jam.join(code(), "Tom").second, n + 1, "nor in the next jam is a number given again")
    }

    @Test fun test_it_ends_by_itself() {
        fun after(change: () -> Any?) {
            jam.start(pl, "Sam")
            val (secret, _) = jam.join(code(), "Lea")
            change()
            assertIsNone(jam.guest(secret), "at once, whoever looks or not")
            jam.look()
            assertEqual(Pair(jam._jam, pl.turns), Pair(null, null))
        }

        fun quiet() {
            dev.transport = "PAUSED_PLAYBACK"
            pl.pollOnce()
            now += jam.QUIET - 1
            jam.look()
            assertTrue(jam.runs())
            now += 1.0
        }

        fun long() {
            for (_ in 0 until int(truediv(jam.LASTS, 60))) {
                now += 60.0
                jam._jam!!.heard = now
            }
        }

        fun shut() {
            outside = false
        }

        after(::quiet)
        dev.transport = "PLAYING"
        pl.pollOnce()
        after(::long)
        after(::shut)
        outside = true
        after({ jam.turnOn(false) })
        jam.turnOn(true)
        jam.start(pl, "Sam")
        jam.turnOn(false)
        assertIsNone(pl.turns, "the switch waits for nobody to look")
    }

    @Test fun test_music_keeps_it_alive() {
        jam.start(pl, "Sam")
        for (_ in 0 until 5) {
            now += jam.QUIET - 1
            jam.look()
        }
        assertTrue(jam.runs())
        now += jam.QUIET
        assertFalse(jam.runs())
        jam.look()
        assertFalse(jam.runs(), "what was over does not come back with the next song")
        jam.start(pl, "Sam")
        pl.external = true
        now += jam.QUIET
        jam.look()
        assertFalse(jam.runs(), "another source is not its music")
    }

    @Test fun test_the_way_in_was_shut_for_a_moment() {
        jam.start(pl, "Sam")
        val (secret, _) = jam.join(code(), "Lea")
        opened = "twice"
        assertEqual(Pair(jam.guest(secret), jam.runs()), Pair(null, false))
    }

    @Test fun test_the_switch_ends_it_also_with_a_full_disk() {
        jam.start(pl, "Sam")
        patch(renderers, "saveSettings", sideEffect = OSError(28, "full")) { assertRaises<OSError> {
            jam.turnOn(false)
        } }
        assertEqual(Pair(jam._jam, pl.turns), Pair(null, null))
    }

    @Test fun test_not_while_the_device_is_tested() {
        for (what in listOf("testing", "calibrating")) {
            patch(pl, camel(what), true) {
                refuses("busy") { jam.start(pl) }
            }
        }
        assertIsNone(pl.turns)
    }

    @Test fun test_a_start_that_fails_leaves_nothing() {
        patch(pl, "_edited", sideEffect = listOf(ValueError("x"), null)) { assertRaises<ValueError> {
            jam.start(pl)
        } }
        assertEqual(Pair(jam._jam, pl.turns), Pair(null, null))
        jam.start(pl)
    }

    @Test fun test_it_is_watched_until_nothing_is_left() {
        val looks = mutableListOf<Any?>(); val fails = mutableListOf(ValueError("one bad look")); val real = original(jam, "look")

        fun look() {
            looks.add(1)
            if (fails.isNotEmpty()) {
                throw fails.removeAt(fails.lastIndex)
            }
            real()
        }

        patch(jam, "LOOK", 0.005) { patch(jam, "look", ::look) { patch(jam, "_watch", { j: Any? -> WATCH(j) }) { patch(builtins, "print") {
            val before = threading.enumerate()  // one of an earlier test may have begun only now, and sleeps for LOOK's five seconds
            jam.start(pl)
            val first = threading.enumerate().first { t -> t.name == "jam" && t !in before }
            comes({ len(looks) >= 5 })
            jam.end()
            pl.beginTurns("a queue that came late")
            comes({ pl.turns == null })
            assertTrue(first.isAlive())
            jam.start(pl)
            first.join(2)
            assertFalse(first.isAlive(), "one watcher for one jam")
            jam.end()
            now += 0.001
            time.sleep(0.05)
            now += jam.LOST
            for (t in threading.enumerate().filter { t -> t.name == "jam" && t !in before }) {
                t.join(2)
                assertFalse(t.isAlive())
            }
        } } } }
    }

    @Test fun test_a_switch_that_was_shut_can_be_turned_off() {
        outside = false
        assertEqual(jam.turnOn(false), dictOf("on" to false, "off" to "Turn on Wax Everywhere first.", "built" to true))
        outside = true
        assertFalse(jam.public()["on"])
    }
}


/** The queue goes to another device, which takes a moment, and just then somebody does something. */
class MovesTest : Jams() {
    lateinit var d2: test_queue_cases.Renderer
    lateinit var there: player.Player

    /** `mock.patch.dict` until the test is over. */
    fun <K, V> patched(map: MutableMap<K, V>, changes: Map<K, V> = emptyMap(), clear: Boolean = false) {
        val was = LinkedHashMap(map)
        addCleanup { map.clear(); map.putAll(was) }
        if (clear) map.clear()
        map.putAll(changes)
    }

    override fun setUp() {
        super.setUp()
        d2 = test_queue_cases.Renderer()
        d2.udn = "uuid:two"; d2.name = "Two"
        pl.udn = dev.udn
        for (p in listOf(patcher(player, "inTurns", { IN_TURNS() }), patcher(player, "POLL_ZONES", false))) {
            p.start()
            addCleanup { p.stop() }
        }
        patched(player._zones, mapOf(dev.udn to pl), clear = true)
        patched(player._movedTo, clear = true)
        patched(streammagic._known, mapOf("uuid:two" to false))
        renderers._lock.hold { patched(renderers._devices, mapOf("uuid:two" to d2)) }
        patched(player._actionCache, mapOf("uuid:two" to setOf("SetAVTransportURI", "Play", "SetNextAVTransportURI")))
        there = player.zone("uuid:two")
        there.device = d2
        there.pollOnce()
    }

    /** `what`, asked while the first device still stops. */
    fun whileItMoves(what: () -> Any?): Any? {
        val real = original(dev, "call"); val stopping = threading.Event(); val go = threading.Event()

        fun call(service: Any?, action: Any?, vararg said: Pair<String, Any?>): Any? {
            if (action == "Stop") {
                stopping.set()
                go.wait(3)
            }
            return real(service, action, said)
        }

        val got = mutableListOf<Any?>()

        fun ask() {
            try {
                got.add(what())
            } catch (e: jam.Refused) {
                got.add(e.why)
            }
        }

        patch(dev, "call", ::call) {
            val moves = threading.Thread(target = { player.transfer(pl, there, false) })
            moves.start()
            assertTrue(stopping.wait(3))
            val asks = threading.Thread(target = { ask() })
            asks.start()
            asks.join(0.1)
            go.set()
            moves.join(3)
            asks.join(3)
        }
        there.pollOnce()
        return got[0]
    }

    @Test fun test_it_goes_along() {
        jam.start(pl, "Sam")
        val (_, n) = jam.join(code(), "Lea")
        assertTrue(player.transfer(pl, there, false))
        assertEqual(jam.state()["player"], dictOf("udn" to "uuid:two", "name" to "Two"))
        assertTrue(there.guestAdds(songs[5], n, profiles.MAIN, 10))
        assertEqual(jam.state().list<Dict>("guests")[0]["waiting"], 1)
    }

    @Test fun test_the_end() {
        jam.start(pl, "Sam")
        val (_, n) = jam.join(code(), "Lea")
        pl.guestAdds(songs[5], n, profiles.MAIN, 10)
        whileItMoves { jam.end() }
        jam.look()
        assertEqual(Triple(pl.turns, there.turns, there.queue.map { e -> e.guest }.toMutableSet()), Triple(null, null, mutableSetOf(0)))
    }

    @Test fun test_somebody_comes() {
        jam.start(pl, "Sam")
        val code = code()
        val (secret, n) = whileItMoves { jam.join(code, "Lea") } as Pair<*, *>
        jam.look()
        assertTrue(jam.guest(secret))
        assertTrue(there.guestAdds(songs[5], n as Int, profiles.MAIN, 10))
    }

    @Test fun test_somebody_is_sent_away() {
        jam.start(pl, "Sam")
        val (_, n) = jam.join(code(), "Lea")
        pl.guestAdds(songs[5], n, profiles.MAIN, 10)
        whileItMoves { jam.sendAway(n) }
        jam.look()
        assertEqual(there.waitingFor(), dictOf())
        assertRaises<UpnpError> {
            there.guestAdds(songs[5], n, profiles.MAIN, 10)
        }
    }

    @Test fun test_the_start() {
        assertEqual(whileItMoves { jam.start(pl) }, "moving")
        assertEqual(Triple(jam._jam, pl.turns, there.turns), Triple(null, null, null))
    }

    @Test fun test_the_turns_of_an_older_jam_end() {
        jam.start(pl, "Sam")
        there.beginTurns("an older one")
        assertEqual(jam.state().dict("player")["udn"], dev.udn)
        jam.look()
        assertEqual(Pair(pl.turns, there.turns), Pair(listOf(0), null))
    }

    @Test fun test_other_music_comes_to_its_device() {
        jam.start(pl, "Sam")
        val (_, n) = jam.join(code(), "Lea")
        pl.guestAdds(songs[5], n, profiles.MAIN, 10)
        dev.transport = "PAUSED_PLAYBACK"
        pl.pollOnce()
        there.playTracks(songs.cut(4, 7))
        there.setRepeat("all")
        there.pollOnce()
        assertTrue(player.transfer(there, pl, false))
        assertEqual(pl.queue.map { e -> e.guest }, listOf(0, n, 0, 0))
        assertEqual(jam.state().list<Dict>("guests")[0]["waiting"], 1)
        jam.end()
        assertEqual(pl.repeat, "all")
    }

    @Test fun test_it_ends_in_a_browser() {
        jam.start(pl, "Sam")
        player.transfer(pl, there, false)
        patch(browser, "isBrowser", { d: Any? -> d === d2 }) {
            jam.look()
        }
        assertEqual(Pair(jam._jam, there.turns), Pair(null, null))
    }

    @Test fun test_it_ends_when_its_player_is_gone() {
        jam.start(pl, "Sam")
        patchDict(player._zones, clear = true) {
            jam.look()
            now += jam.LOST - 1
            jam.look()
            assertTrue(jam.runs())
            now += 1.0
            jam.look()
            assertFalse(jam.runs())
        }
    }

    @Test fun test_an_empty_queue_goes_along_too() {
        pl.queue = mutableListOf(); pl.index = -1
        jam.start(pl, "Sam")
        assertTrue(player.transfer(pl, there, true))
        assertEqual(Pair(pl.turns, there.turns), Pair(null, listOf(0)))
    }

    @Test fun test_all_at_once() {
        val until = time.perfCounter() + 1.5; val wrong = java.util.Collections.synchronizedList(mutableListOf<Any?>()); val two = listOf(pl, there)

        fun one(seed: Int) {
            val r = random.Random(seed.toLong())
            val does = listOf<() -> Any?>(
                { jam.start(r.choice(two)) },
                { jam.end() },
                { jam.join(str(jam.state()["address"] ?: "").partition("#").third, "Lea") },
                { jam.sendAway(jam._numbers) },
                { jam.look() },
                { val (a, b) = r.sample(two, 2); player.transfer(a, b, true) },
            )
            while (time.perfCounter() < until) {
                try {
                    r.choice(does)()
                } catch (e: Throwable) { if (e is jam.Refused || e is UpnpError) {
                    // nothing
                } else if (e is Exception) {
                    wrong.add(repr(e))
                } else throw e
                }
            }
        }

        val threads = (0 until 6).map { i -> threading.Thread(target = { one(i) }, daemon = true) }
        for (t in threads) {
            t.start()
        }
        for (t in threads) {
            t.join(10)
        }
        assertEqual(Pair(threads.filter { t -> t.isAlive() }, wrong), Pair(listOf<Any?>(), listOf<Any?>()))
        jam.end()
        assertEqual(two.map { pl -> pl.turns }, listOf(null, null))
    }
}


class NameTest : TestCase() {
    @Test fun test_names() {
        for ((said, shown) in listOf(
            Pair("Lea", "Lea"),
            Pair("  Lea \n  Marie ", "Lea Marie"),
            Pair("<b>Lea</b>", "<b>Lea</b>"),   // plain text for whoever shows it
            Pair("Zoe\u0308", "Zoë"),
            Pair("‮aeL⁦", "aeL"),
            Pair("a\u0000b\u200bc", "abc"),
            Pair("a" + "\u0337".repeat(50), "a\u0337\u0337"),
            Pair("\u0301Lea", "Lea"),
            Pair("🎸", "🎸"),
            Pair("דנה", "דנה"),
            Pair("x".repeat(20), "x".repeat(20)),
        )) {
            assertEqual(jam.cleanName(said), shown)
        }
        for (bad in (jam.BLANK.map { it.toString() } + listOf("", "   ", "\u200b", "x".repeat(21), "x".repeat(10000), null, 5, listOf("Lea"), dictOf("a" to 1)))) {
            assertRaises<jam.Refused> {
                jam.cleanName(bad)
            }
        }
    }

    @Test fun test_letters() {
        assertEqual(listOf("lea", "<b>", "émile", "🎸", "...", "ßa").map { n -> jam.letter(n) }, listOf("L", "B", "É", "🎸", ".", "S"))
    }
}


/** By whoever is at home, over http. */
class AskedTest : Jams() {
    lateinit var server: handler.Server
    var headers: base.email.message.Message? = null

    override fun setUp() {
        super.setUp()
        val p = patcher(player, "zoneFor", { pl })
        p.start()
        addCleanup { p.stop() }
        server = handler.Server(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { server.serveForever(0.01) }, daemon = true).start()
        addCleanup { server.serverClose() }
        addCleanup { server.shutdown() }
    }

    fun ask(path: String, vararg headers: Pair<String, Any?>): Pair<Int, Any?> = send(path, null, headers)

    fun ask(path: String, body: Dict?, vararg headers: Pair<String, Any?>): Pair<Int, Any?> = send(path, body, headers)

    fun send(path: String, body: Dict?, headers: Array<out Pair<String, Any?>>): Pair<Int, Any?> {
        val r = urllib.request.Request(
            "http://127.0.0.1:${s(server.serverAddress.second)}$path", if (body != null) json.dumps(body).encode() else null,
            dictOf("Content-Type" to "application/json", *headers.map { (k, v) -> k.replace("_", "-") to v }.toTypedArray()),
        )
        try {
            var out: Pair<Int, Any?>? = null
            with_(urllib.request.urlopen(r, timeout = 5)) { a ->
                this.headers = a.headers
                out = Pair(a.status, json.loads(a.read()))
            }
            return out!!
        } catch (e: urllib.error.HTTPError) {
            var out: Pair<Int, Any?>? = null
            with_(e) {
                out = Pair(e.code, json.loads(e.read()))
            }
            return out!!
        }
    }

    @Test fun test_an_evening() {
        assertFalse(ask("/api/jam")[1]["running"])
        assertEqual(ask("/api/jam/start", dictOf("name" to "Sam"))[1]["name"], "Sam")
        assertIsNone(headers!!["Access-Control-Allow-Origin"], "the code is in it: for no other website")
        assertEqual(ask("/api/jam/start", dictOf()), Pair(409, dictOf("error" to "A jam is on already.", "why" to "runs")))
        assertEqual(ask("/api/jam/name", dictOf("name" to "Kim"))[1]["letter"], "K")
        val (_, n) = jam.join(code(), "Lea")
        assertTrue(ask("/api/jam/skip", dictOf("on" to true))[1]["may_skip"])
        pl.guestAdds(songs[5], n, profiles.MAIN, 10)
        val items = ask("/api/player/queue")[1]["items"]
        assertEqual(items(items).map { i -> (i as Map<*, *>)["guest"] }, listOf(null, n, null, null, null))
        assertEqual(ask("/api/jam/away", dictOf("guest" to n))[1]["guests"], listOf<Any?>())
        assertTrue(ask("/api/jam/code", dictOf())[1]["address"])
        assertFalse(ask("/api/jam/close", dictOf())[1]["address"])
        assertEqual(ask("/api/jam/end", dictOf())[1]["running"], false)
    }

    @Test fun test_what_is_no_question() {
        jam.start(pl, "Sam")
        for ((path, body) in listOf(Pair("away", dictOf("guest" to "1")), Pair("away", dictOf("guest" to true)), Pair("away", dictOf()), Pair("skip", dictOf("on" to 1)), Pair("nothing", dictOf()), Pair("end/x", dictOf()))) {
            assertEqual(ask("/api/jam/$path", body)[0], 400, path)
        }
        assertEqual(ask("/api/jam/name", dictOf("name" to dictOf("a" to 1)))[0], 400)
        assertEqual(ask("/api/settings/jam", dictOf("on" to "yes"))[0], 400)
    }

    @Test fun test_from_elsewhere_it_is_not_there() {
        for (away in listOf(dictOf("X_Forwarded_For" to "8.8.8.8"), dictOf("Host" to "evil.example"))) {
            patch(access, "ownDoor", false) {
                for ((path, body) in listOf(Pair("/api/jam", null), Pair("/api/jam/start", dictOf()), Pair("/api/jam/end", dictOf()))) {
                    val (status, said) = ask(path, body, *away.toList().toTypedArray())
                    assertGreaterEqual(status, 400, Pair(away, path))
                    assertNotIn("address", said)
                }
            }
        }
    }

    @Test fun test_the_page_is_told_at_home_only() {
        assertEqual(ask("/api/status")[1]["jam"], "can")
        jam.start(pl)
        assertEqual(ask("/api/status")[1]["jam"], "runs")
        patch(access, "ownDoor", false) {
            assertNotIn("jam", ask("/api/status", "X_Forwarded_For" to "8.8.8.8")[1])
        }
        patch(jam, "BUILT", false) {
            assertEqual(ask("/api/status")[1]["jam"], "")
        }
    }

    @Test fun test_hello_says_it_at_home_only() {
        assertIn("jam", ask("/api/hello")[1]["can"])
        patch(access, "ownDoor", false) {
            assertNotIn("jam", ask("/api/hello", "X_Forwarded_For" to "8.8.8.8")[1]["can"])
            assertEqual(ask("/api/settings/jam", "X_Forwarded_For" to "8.8.8.8")[0], 403)
        }
    }

    @Test fun test_switched_off() {
        assertEqual(ask("/api/settings/jam", dictOf("on" to false)), Pair(200, dictOf("on" to false, "off" to "", "built" to true)))
        for ((path, body) in listOf(Pair("/api/jam", null), Pair("/api/jam/start", dictOf()), Pair("/api/jam/end", dictOf()))) {
            assertEqual(ask(path, body)[0], 404)
        }
        patch(jam, "BUILT", false) {
            assertEqual(ask("/api/settings/jam", dictOf("on" to true))[0], 409)
        }
    }
}


class EdgesTest : Jams() {
    @Test fun test_words_that_wait_in_the_queue_are_kept_when_there_are_too_many() {
        val words: jam.Words; val one: String; val two: String; val three: String
        patch(jam, "MOST_WORDS", 2) { _ ->
            words = jam.Words()
            one = words.word("song", 1); two = words.word("song", 2)
            words.keep(mutableSetOf(one, two))
            three = words.word("song", 3)
            assertEqual(listOf(one, two, three).map { w -> words.of("song", w) }, listOf(1, 2, 3))
            words.word("song", 4)
        }
        assertEqual(listOf(one, two, three).map { w -> words.of("song", w) }, listOf(1, 2, null))
    }

    @Test fun test_marks_that_stand_on_no_letter_are_left_out() {
        val mark = "\u0336"
        assertEqual(jam.cleanName("${mark}Lea ${mark}B"), "Lea B")
        assertEqual(jam.cleanName("Q" + mark.repeat(3)), "Q" + mark.repeat(2))
    }

    @Test fun test_the_host_can_do_nothing_to_a_jam_that_may_not_be_or_is_over() {
        jam.start(pl, "Sam")
        outside = false
        for (what in listOf(jam::newCode, jam::close)) {
            refuses("off", what)
        }
        outside = true; now = now + jam.LASTS
        refuses("none", jam::newCode)
        refuses("none") { jam.rename("Kim") }
        assertEqual(jam._jam!!.host, "Sam")
    }

    @Test fun test_a_profile_that_is_gone_or_has_no_good_name_is_home() {
        assertEqual(jam._ownName("no such profile"), "Home")
        patch(profiles, "public", { listOf(dictOf("id" to "p", "name" to "\u202e"), dictOf("id" to "q", "name" to "A".repeat(30))) }) {
            assertEqual(Pair(jam._ownName("p"), jam._ownName("q")), Pair("Home", "A".repeat(jam.LONGEST_NAME)))
        }
    }

    @Test fun test_a_queue_that_goes_to_a_browser_ends_it() {
        jam.start(pl, "Sam")
        patch(browser, "isBrowser", { d: Any? -> true }) {
            jam.look()
        }
        assertIsNone(jam._jam)
        assertIsNone(pl.turns)
    }

    @Test fun test_other_music_on_the_device_does_not_keep_it_going() {
        jam.start(pl, "Sam")
        now += jam.QUIET - 1.0
        patch(pl, "external", true) { patch(pl, "sounds", { true }) {
            jam.look()
        } }
        assertEqual(jam._jam!!.heard, now - jam.QUIET + 1)
        now += 1.0
        patch(pl, "sounds", { false }) {
            jam.look()
        }
        assertIsNone(jam._jam)
    }

    @Test fun test_a_pass_of_a_jam_that_ended_opens_nothing() {
        jam.start(pl, "Sam")
        val (secret, _) = jam.join(code(), "Lea")
        val g = jam.guest(secret)
        jam.end()
        assertIsNone(jam.guest(secret))
        refuses("out") { jam.of(g!!) }
        assertEqual(jam.whyOut(secret), "out")
    }

    @Test fun test_who_left_cannot_leave_again() {
        jam.start(pl, "Sam")
        val g = jam.guest(jam.join(code(), "Lea").first)!!
        jam.goes(g)
        val changes = jam._jam!!.changes
        jam.goes(g)
        assertEqual(Pair(jam._jam!!.changes, jam._jam!!.guests), Pair(changes, dictOf()))
        jam.end()
        jam.goes(g)
        assertIsNone(jam._jam)
    }

    @Test fun test_a_skip_that_came_to_nothing_takes_back_only_its_own_time() {
        jam.start(pl, "Sam")
        jam.letSkip(true)
        val first = jam.oneSkips(jam._jam!!, 10.0)!!
        now += 11.0
        val second = jam.oneSkips(jam._jam!!, 10.0)!!
        jam.noneSkipped(jam._jam!!, first)
        assertEqual(jam._jam!!.skipped, second.second)
        jam.noneSkipped(jam._jam!!, second)
        assertEqual(jam._jam!!.skipped, second.first)
    }

    @Test fun test_a_word_to_join_that_is_no_word_brings_a_guest_each_time() {
        jam.start(pl, "Sam")
        for (once in listOf("a".repeat(101), "\u00e9".repeat(20), "")) {
            for (_ in 0 until 2) {
                jam.join(code(), "Lea", once = once)
            }
        }
        assertEqual(len(jam.state()["guests"]), 6)
    }
}


class DoorTest : TestCase() {
    /** Neither for strangers nor for who signed in. */
    @Test fun test_nothing_of_it_is_there_outside() {
        for ((method, path) in listOf(
            Pair("GET", "/api/jam"),
            Pair("GET", "/api/settings/jam"),
            Pair("POST", "/api/jam/start"),
            Pair("POST", "/api/jam/end"),
            Pair("POST", "/api/settings/jam"),
        )) {
            for (asked in listOf(door.OPEN, door.INSIDE)) {
                assertFalse(door._named(asked, method, path), path)
            }
        }
        for (path in listOf("/jam", "/jam/", "/jam/now", "/jam/join")) {
            for (asked in listOf(door.OPEN, door.INSIDE)) {
                assertFalse(door._named(asked, "GET", path) || door._named(asked, "POST", path), path)
            }
        }
    }

    @Test fun test_the_switch_is_an_admins_and_the_rest_is_everybodys() {
        assertFalse(admins.anyone("/api/settings/jam"))
        for (what in listOf("start", "name", "code", "close", "away", "skip", "end")) {
            assertTrue(admins.anyone("/api/jam/$what"))
        }
    }
}
