/** That the library changed, told with what plays (server/news.py). */
package test_news

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import testing.*

class News : TestCase() {
    var clock: Double = 0.0
    override fun setUp() {
        clock = 1000.0
        // patch.multiple: these are in place at once
        for (p in several(
            news, arrayOf(
                "_told" to dictOf(), "_toldAt" to 0.0, "_covers" to 0, "_coversAt" to -math.inf, "_scanned" to false, "_labels" to Pair(0, false),
                "_labelsAt" to -math.inf,
            ),
        ).second + several(labels, arrayOf("_changes" to 0, "_state" to dictOf("running" to false, "done" to 0, "total" to 0))).second) {
            addCleanup { p.stop() }
        }
        for (p in listOf(
            patcher(time, "monotonic", { clock }),
            patcher(scanner, "_state", dictOf(*scanner._state.pairs, "running" to false)),
            patcher(database, "query", sideEffect = AssertionError("a table was read")),
            patcher(database, "counts", sideEffect = AssertionError("a table was read")),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun turn(): Any? {
        return news.now()["library_turn"]
    }

    @Test fun test_one_change_is_told_at_once_and_many_now_and_then() {
        val was = turn()
        assertEqual(turn(), was)
        clock += 60.0
        scanner.albumsChanged()
        val first = turn()
        assertNotEqual(first, was)
        val said = mutableSetOf<Any?>()
        for (_ in 0 until 40) {  // four a second, for ten seconds
            clock += 0.25
            scanner.albumsChanged()
            said.add(turn())
        }
        assertEqual(len(said - mutableSetOf(first)), 2)
        val last = turn()
        scanner.albumsChanged()
        assertEqual(turn(), last)
        clock += news.GAP
        assertNotEqual(turn(), last, "the last one is never left out")
    }

    /** Given on one device, seen on the others. A like is told by itself (`likes`), and is not one. */
    @Test fun test_a_tag_is_told_at_once() {
        // the mock of Python's test takes any words: here it is a database of its own, with the one table
        val c = sqlite3.connect(":memory:"); val first = turn()
        addCleanup { c.close() }
        c.execute("ATTACH ':memory:' AS u")
        c.execute("CREATE TABLE u.last_changes (what, profile, key, tag, at, PRIMARY KEY (what, profile, key, tag))")
        clock += news.GAP
        userdata.changed(c, "album", "main", "key", 1.0)
        assertEqual(turn(), first)
        userdata.changed(c, "tag", "", "key", 1.0, "night")
        assertNotEqual(turn(), first)
    }

    @Test fun test_covers_of_a_scan_are_told_at_its_end() {
        val was = turn()
        clock += 60.0
        scanner.coverChanged()
        val one = turn()
        assertNotEqual(one, was)
        scanner._set("running" to true)
        for (_ in 0 until 50) {
            clock += 1.0
            scanner.coverChanged()
            assertEqual(turn(), one)
        }
        scanner._set("running" to false)
        assertNotEqual(turn(), one)
    }

    @Test fun test_covers_that_come_by_themselves_are_told_now_and_then() {
        val was = turn()
        clock += 600.0
        scanner.coverChanged()
        val said = mutableListOf(was, turn())
        assertNotEqual(said[0], said[1])
        for (_ in 0 until 300) {  // one a second, for five minutes
            clock += 1.0
            scanner.coverChanged()
            if (turn() != said.last()) {
                said.add(turn())
            }
        }
        assertEqual(len(said), 2 + 5)
        scanner.coverChanged()
        assertEqual(turn(), said.last())
        scanner.albumsChanged()
        clock += news.GAP
        assertNotEqual(turn(), said.last(), "what a person does is told at once")
        val last = turn(); val page = news.regrouped()
        clock += news.COVERS_GAP
        assertNotEqual(turn(), last, "the last one is never left out")
        assertEqual(news.regrouped(), page + 1, "the page's number goes with it")
    }

    fun labelsTurn(): Any? {
        return news.now()["labels_turn"]
    }

    @Test fun test_labels_are_told_at_the_beginning_once_a_minute_and_at_the_end() {
        val said = mutableListOf(labelsTurn()); val library = this.turn(); var told = 0.0
        for (n in 0 until 600) {  // one each two seconds, for twenty minutes, looked at four times a second
            labels._changed("running" to true, "done" to n, "total" to 600)
            for (_ in 0 until 8) {
                clock += 0.25
                val turn = labelsTurn()
                if (turn != said.last()) {
                    said.add(turn)
                    assertGreaterEqual(clock, told + news.LABELS_GAP)
                    told = clock
                }
            }
        }
        assertEqual(len(said), 1 + 20)
        labels._changed("done" to 600)
        assertEqual(labelsTurn(), said.last())
        labels._changed("running" to false)
        assertNotEqual(labelsTurn(), said.last(), "its end at once")
        assertEqual(this.turn(), library, "nobody reads the albums again for it")
        var end = labelsTurn()
        clock += 600.0
        assertEqual(labelsTurn(), end, "and then it is quiet")
        for (runs in listOf(true, false, true)) {  // one after another within a minute
            labels._changed("running" to runs)
            assertNotEqual(labelsTurn(), end, "a beginning at once too")
            end = labelsTurn()
        }
    }

    @Test fun test_a_short_search_that_nobody_saw_is_told() {
        for (_ in 0 until 2) {
            val was = labelsTurn()
            labels._changed("running" to true, "done" to 0, "total" to 1)
            labels._changed("done" to 1)
            labels._changed("running" to false)
            assertNotEqual(labelsTurn(), was)
        }
    }

    /** The search runs in a thread of its own: a look may come between the two lines of `_changed`. */
    @Test fun test_an_end_seen_half_is_told_whole() {
        val seen = mutableListOf<Any?>()

        class Looked(was: Dict) : LinkedHashMap<String, Any?>(was) {
            override fun put(key: String, value: Any?): Any? {  // `update` with the one word that changes
                seen.add(labelsTurn())
                val before = super.put(key, value)
                seen.add(labelsTurn())
                return before
            }
        }

        for (passed in listOf(0.0, news.LABELS_GAP)) {
            labels._changed("running" to true, "done" to 0, "total" to 1)
            labelsTurn()
            clock += passed
            patch(labels, "_state", Looked(labels._state)) {
                labels._changed("running" to false)
                assertNotIn(labelsTurn(), seen)
            }
        }
    }

    @Test fun test_it_waits_for_nothing_on_the_share() {
        scanner._watchLock.hold {
            assertGreater(turn(), 0)
        }
    }

    @Test fun test_a_scan_tells_how_far_it_is() {
        assertIsNone(news.now()["scan"])
        scanner._set("running" to true, "phase" to "reading tags", "total" to 900, "done" to 0)
        assertEqual(news.now()["scan"], dictOf("phase" to "reading tags", "done" to 0, "total" to 900), "its beginning at once")
        for (n in 1 until 400) {
            clock += 0.01
            scanner._set("done" to n)
            assertEqual(news.now().dict("scan")["done"], 0)
        }
        clock += 2.0
        scanner._set("done" to 500)
        assertEqual(news.now().dict("scan")["done"], 500)
        val was = turn()
        scanner.albumsChanged()
        scanner._set("running" to false)
        assertIsNone(news.now()["scan"], "its end too")
        assertNotEqual(turn(), was)
    }

    @Test fun test_a_server_that_started_anew_says_another_number() {
        val was = turn()
        patchMultiple(news, "_told" to dictOf(), "_key" to ByteArray(16)) {
            assertNotEqual(turn(), was)
        }
    }
}


class Choices : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory(); this.tmp = tmp
        addCleanup { tmp.cleanup() }
        for (p in several(news, arrayOf("_choices" to mutableMapOf<String, Long>(), "_choicesOf" to listOf<Any?>())).second) {
            addCleanup { p.stop() }
        }
        for (p in listOf(
            patcher(config, "DATA_DIR", Path(tmp.name)),
            patcher(config, "METADATA_ONLINE", true),
            patcher(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"),
            patcher(profiles, "_known", mutableSetOf("main", "robin", "kim")),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun turns(): List<Any?> {
        val out = mutableListOf<Any?>()
        for (who in listOf("main", "robin", "kim")) {
            profiles.use(who) {
                out.add(news.now()["choices_turn"])
            }
        }
        return out
    }

    fun changed(what: () -> Any?): List<Boolean> {
        val was = turns()
        what()
        val now = turns()
        assertEqual(turns(), now)
        assertEqual(len(was), len(now))
        return was.zip(now).map { (a, b) -> a != b }
    }

    @Test fun test_what_one_chose_is_told_to_that_one() {
        for ((key, value) in listOf(Pair("theme", "warm"), Pair("meter_look", "light"), Pair("cover_colors", "off"))) {
            assertEqual(changed({ profiles.keep(key, value, "robin") }), listOf(false, true, false), key)
        }
        assertEqual(changed({ profiles.keep("theme", "wax", "main") }), listOf(true, false, true), "who has not chosen follows the first one")
        assertEqual(changed({ renderers.saveSettings("max_volume" to 30) }), listOf(false) * 3)
        assertEqual(changed({ profiles.keep("incognito", true, "robin") }), listOf(false) * 3)
    }

    @Test fun test_who_there_is_and_the_pin_to_everybody() {
        assertEqual(changed({ profiles._changed() }), listOf(true) * 3)
        assertEqual(changed({ admins.changes += 1 }), listOf(true) * 3)
        val file = Path(tmp.name) / "admin.json"
        file.writeText(json.dumps(dictOf("salt" to "00", "pin" to "00", "devices" to dictOf())))
        assertEqual(changed({ file.unlink() }), listOf(true) * 3, "deleted by hand: the way back from a forgotten PIN")
        assertEqual(changed({ renderers.saveSettings("podcasts" to true) }), listOf(true) * 3)
    }

    @Test fun test_the_settings_are_read_once_for_each_change() {
        turns()
        patch(renderers, "loadSettings", sideEffect = AssertionError("the file was read")) {
            turns()
        }
    }
}


/** Its own tests run in test_events.py. */
@RunWith(OwnTests::class)
abstract class Route : test_events.RouteTest()


/** Over the open connection, whatever plays. */
class Sent : Route() {
    @Test fun test_a_change_of_the_library_and_nothing_else() {
        lateinit var before: Dict
        lateinit var after: Dict
        patch(news, "GAP", 0.0) {
            val (c, r) = listen()
            addCleanup { c.close() }
            before = event(r)
            scanner.albumsChanged()
            after = event(r)
        }
        assertNotEqual(after.pop("library_turn"), before.pop("library_turn"))
        assertEqual(after, before)
        assertIn("library_news", hello.CAN)
    }
}


/** Nothing is chosen that could play. */
class NoDevice : Route() {
    @Test fun test_it_comes_all_the_same() {
        val none = player.Player(poll = false, udn = "")
        val p = patcher(zone, "glance", { none.state() })
        p.start()
        addCleanup { p.stop() }
        zone.other = null
        val (line, r) = listen()
        addCleanup { line.close() }
        val openLine = event(r)
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 5)
        addCleanup { c.close() }
        c.request("GET", "/api/player")
        for (said in listOf(openLine, json.loads(c.getresponse().read()))) {
            assertIsNone(said["renderer"])
            assertGreater(said["library_turn"], 0)
            assertIsNone(said["scan"])
        }
    }
}
