/** The queue's rules as every client follows them (shared/cases/queue.json), on the server's own player with a pretend renderer: one that is told the
 * next track beforehand, and one that cannot be, where the server starts each track itself. The rules are the same. */
package test_queue_cases

import base.*
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.UpnpError
import testing.*

val CASES = (json.loads((Path(__test__).parent.parent / "shared/cases/queue.json").readText(encoding = "utf-8")) as Dict).list<Dict>("cases")
val LENGTH = 200  // seconds of each track
val EDITS = mutableSetOf("add", "remove", "move", "clear", "repeat", "shuffle", "sleep")  // right at once, not only when the player has looked at the device
val STEPS = mutableSetOf("play", "resume", "next", "previous", "jump", "pause", "ends", "goes", "waits")
val SEEN = mutableSetOf("queue", "at", "playing", "position", "next", "refused")


/** Plays what it is told, and by itself the one track it was given next. */
class Renderer : test_player_logic.ScriptedRenderer() {
    @Volatile var nextUri = ""

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action == "SetAVTransportURI") {
            nextUri = ""
        } else if (action == "SetNextAVTransportURI") {
            nextUri = args.toMap()["NextURI"] as String
        } else if (action == "GetMediaInfo") {
            return mutableMapOf("NextURI" to nextUri)
        } else if (action == "Pause") {
            transport = "PAUSED_PLAYBACK"
        } else if (action == "Seek") {
            val (h, m, s) = (args.toMap()["Target"] as String).split(":")
            rel = int(h) * 3600 + int(m) * 60 + int(float(s))
        }
        return super.call(serviceType, action, *args)
    }

    fun trackEnds() {
        rel = 0
        if (nextUri.isNotEmpty()) {
            uri = nextUri; nextUri = ""
        } else {
            transport = "STOPPED"
        }
    }
}


open class QueueCasesTest : TestCase() {
    lateinit var dev: Renderer
    lateinit var pl: player.Player
    var past: Double = 0.0
    var dealt: Int = 0
    companion object {
        lateinit var ids: Map<String, Long>
        lateinit var names: Map<Long, String>
        @BeforeClass @JvmStatic fun setUpClass() {
            val tmp = tempfile.TemporaryDirectory()
            addClassCleanup { tmp.cleanup() }
            val root = Path(tmp.name)
            for ((where, name, value) in listOf(Triple(config, "PUBLIC_HOST", "127.0.0.1"), Triple(renderers, "SETTINGS_FILE", root / "settings.json"), Triple(player, "POLL_SECONDS", 3600.0))) {
                val p = patcher(where, camel(name), value)
                p.start()
                addClassCleanup { p.stop() }
            }
            database.connect(root / "library.db", root / "user.db")
            val names = CASES.flatMap { c -> c.list<Dict>("steps").flatMap { s -> s.listOrNull<String>("tracks") ?: listOf() } }.toSet().sorted()
            ids = names.withIndex().associate { (n, name) -> name to n + 1L }
            this.names = ids.entries.associate { (name, n) -> n to name }
            val albums = names.map { t -> t.rstrip("0123456789") }.toSet().sorted().withIndex().associate { (n, a) -> a to n + 1L }
            val c = database.conn()
            for ((a, n) in albums) {
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', ?)", n, "$a\u001f$a", a, a)
            }
            for ((t, n) in ids) {
                val a = t.rstrip("0123456789")
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                    " VALUES (?, ?, ?, 0, 0, ?, 'Artist', ?, 1, ?, ?)",
                    n, "$a/$t.flac", a, t, a, LENGTH, albums[a]!!,
                )
            }
            c.commit()
        }
    }

    open fun begin(chains: Boolean) {
        dev = Renderer()
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = setOf("SetAVTransportURI", "Play") or (if (chains) setOf("SetNextAVTransportURI") else setOf())
        database.conn().execute("DELETE FROM u.listens /* every profile */")
        pl = player.Player(poll = false)
        pl.select(dev.udn)
    }

    /** The player looks at the device, twice: what it starts at the first look, it sees play at the second. */
    open fun look() {
        for (_ in listOf(1, 2)) {
            dev.dur = LENGTH
            pl._poll()
            pl._sleepIfDue()
        }
    }

    open fun goes(to: Int) {
        assertEqual(dev.transport, "PLAYING", "nothing plays that could go on")
        past += to - dev.rel
        dev.rel = to
        look()
    }

    open fun do_(s: Dict) {
        val pl = this.pl; val what = s["do"]
        val ids = (s.listOrNull<String>("tracks") ?: listOf()).map { t -> QueueCasesTest.ids.getValue(t) }
        if (what == "play") {
            pl.playTracks(ids, s["start"] as Int?)
        } else if (what == "add") {
            pl.add(ids, s["where"] as String)
        } else if (what == "remove") {
            pl.remove(int(s["pos"]))
        } else if (what == "move") {
            pl.move(int(s["pos"]), int(s["to"]))
        } else if (what == "jump") {
            pl.jump(int(s["pos"]))
        } else if (what == "clear") {
            pl.clearUpcoming()
        } else if (what == "repeat") {
            pl.setRepeat(s["mode"] as String)
        } else if (what == "shuffle") {
            pl.setShuffle(s["on"] as Boolean)
        } else if (what == "sleep") {
            pl.setSleep(s.numOrNull("minutes"), s.get("after", "") as String)
        } else if (what == "goes") {
            goes(s.int("to"))
        } else if (what == "ends") {
            goes(LENGTH - 1)
            dev.trackEnds()
        } else if (what == "waits") {
            past += s.int("minutes") * 60
        } else {
            mapOf<Any?, () -> Dict>("next" to { pl.next() }, "previous" to { pl.previous() }, "pause" to { pl.pause() }, "resume" to { pl.resume() }).getValue(what)()
        }
    }

    open fun seen(): Dict {
        val s = pl.state(); val nxt = pl._nextPos()
        val queue = pl.queue.map { e -> names[e.track] }
        return dictOf("queue" to queue, "at" to s["index"], "playing" to s["playing"], "position" to round(s.num("position")), "next" to (if (nxt != null) queue[nxt] else null))
    }

    /** Chance, as the case has it. */
    open fun deal(wanted: List<String>?, block: () -> Unit) {
        fun shuffle(entries: MutableList<player.Entry>) {
            dealt += 1
            assertIsNotNone(wanted, "something is dealt that the case does not say")
            assertEqual(entries.map { e -> names.getValue(e.track) }.sorted(), wanted!!.sorted(), "what is dealt")
            val left = entries.toMutableList()
            for ((n, t) in wanted.withIndex()) entries[n] = left.removeAt(left.withIndex().first { (_, e) -> names[e.track] == t }.index)
        }

        dealt = 0
        patch(random, "shuffle", ::shuffle) { block() }
    }

    open fun follow(case: Dict, chains: Boolean) {
        begin(chains)
        for ((n, s) in case.list<Dict>("steps").withIndex()) {
            subTest("step" to n + 1, "do" to s["do"], "chains" to chains, msg = case.str("name")) {
                val wanted = s.dict("is", dictOf()).toMutableMap()
                var refused = false; val was = seen(); val before = len(dev.calls)
                deal(s.listOrNull("dealt")) {
                    try {
                        do_(s)
                    } catch (e: UpnpError) {
                        refused = true
                    }
                }
                assertEqual(dealt, if ("dealt" in s) 1 else 0, "times that something was dealt")
                assertEqual(refused, wanted.pop("refused", false), "refused")
                if (refused) {
                    assertEqual(dev.calls.cut(before), listOf<Any?>(), "the device was told something")
                    assertEqual(seen(), was, "a refused step changed something")
                }
                var now: Dict
                if (s["do"] in EDITS) {
                    now = seen()
                    assertEqual(wanted.keys.associate { k -> k to now.getValue(k) }, wanted, "before the player looks at the device")
                    toldNext(chains && was.flag("playing"))
                }
                look()
                now = seen()
                assertEqual(wanted.keys.associate { k -> k to now.getValue(k) }, wanted)
                toldNext(chains && now.flag("playing"))
            }
        }
    }

    /** The device was told what follows, but for the same track again. */
    open fun toldNext(chains: Boolean) {
        if (chains) {
            val nxt = pl._nextPos()
            assertEqual(dev.nextUri, if (nxt !in listOf(null, pl.index)) pl._item(nxt!!).first else "", "what the device was told")
        }
    }

    @Test fun test_the_cases_are_what_the_server_does() {
        val real = original(time, "time")
        past = 0.0
        patch(time, "time", { float(real()) + past }) {
            for (chains in listOf(true, false)) {
                for (case in CASES) {
                    follow(case, chains)
                }
            }
        }
    }

    @Test fun test_the_cases_say_only_what_is_compared() {
        for (case in CASES) {
            for (s in case.list<Dict>("steps")) {
                assertIn(s["do"], EDITS or STEPS, case["name"])
                assertEqual(s.dict("is", dictOf()).keys - SEEN, setOf<String>(), case["name"])
            }
        }
        assertEqual(len(CASES.map { c -> c["name"] }.toSet()), len(CASES), "a name twice")
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.pop("uuid:scripted", null)
        }
    }

    /** A tap from a list that is a moment old: the queue was changed on another device meanwhile. */
    @Test fun test_a_line_by_its_number_wherever_it_is_by_now() {
        patch(random, "shuffle") {
            begin(chains = true)
            val pl = this.pl
            pl.playTracks(listOf(1, 2, 3, 4, 5), 0)
            val shown = pl.queue.map { e -> e.entry }
            val tracks = { pl.queue.map { e -> e.track } }
            pl.remove(1)  // elsewhere
            pl.remove(2, shown[2])
            assertEqual(tracks(), listOf(1, 4, 5), "the one that was tapped, not the one in its old place")
            assertRaisesRegex<UpnpError>("no longer in the queue") {
                pl.remove(2, shown[2])
            }
            pl.move(4, 3, shown[4])
            assertEqual(tracks(), listOf(1, 5, 4), "one place up")
            pl.move(3, 9, shown[3])
            assertEqual(tracks(), listOf(1, 5, 4), "not past the end")
            assertRaisesRegex<UpnpError>("is playing") {
                pl.remove(3, shown[0])
            }
            patch(pl, "wake") { wake ->
                assertRaisesRegex<UpnpError>("no longer in the queue") {
                    pl.jump(1, shown[2])
                }
                wake.assertNotCalled()
            }
            pl.jump(1, shown[3])
            assertEqual(pl.queue[pl.index].track, 4)
            pl.remove(1)
            assertEqual(tracks(), listOf(1, 4), "without a number the place counts, as for older clients")
        }
    }

    @Test fun test_a_line_moved_by_its_number_never_passes_the_track_that_plays() {
        begin(chains = true)
        val pl = this.pl
        val tracks = { pl.queue.map { e -> e.track } }
        for ((meanwhile, moved_, by_, after) in listOf(
            listOf({ pl.remove(1) }, 2, -1, listOf(1, 3, 4)),  // the one above it was taken out: it is the first of what follows
            listOf({ pl.jump(1) }, 2, -1, listOf(1, 2, 3, 4)),  // the one above it plays by now
            listOf({ pl.jump(2) }, 1, 1, listOf(1, 2, 3, 4)),  // it has played: not again after the one that plays
        )) {
            val moved = moved_ as Int; val by = by_ as Int
            subTest("moved" to moved, "by" to by) {
                pl.playTracks(listOf(1, 2, 3, 4), 0)
                val line = pl.queue[moved].entry
                (meanwhile as () -> Any?)()
                val plays = pl._current()
                pl.move(moved, moved + by, line)
                assertEqual(tracks(), after)
                assertIs(pl._current(), plays)
            }
        }
        pl.playTracks(listOf(1, 2, 3, 4), 0)
        val line = pl.queue[1].entry
        pl.jump(1)
        assertRaisesRegex<UpnpError>("is playing") {
            pl.move(1, 2, line)
        }
        assertEqual(tracks(), listOf(1, 2, 3, 4), "it plays by now: nothing changes its place, and the next one stays next")
    }
}
