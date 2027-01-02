/** Not in Python. The order of the tabs and the tags, each profile's own (server/orders.kt). */
package test_orders

import base.*
import org.junit.Test
import server.*
import testing.*

val CASES = json.loads((Path(__test__).parent.parent / "kotlin/shared/cases/order.json").readText(encoding = "utf-8")) as Dict


class OrdersTest : TestCase() {
    lateinit var c: sqlite3.Connection

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        for (p in listOf(patcher(config, "DATA_DIR", root), patcher(renderers, "SETTINGS_FILE", root / "settings.json"))) {
            p.start()
            addCleanup { p.stop() }
        }
        c = database.connect(root / "library.db", root / "user.db")
        addCleanup {
            database.conn().close()
            database._conn = null
        }
    }

    fun tag(name: String, albums: Int) {
        for (n in 0 until albums) {
            c.execute("INSERT OR IGNORE INTO albums (key, title, artist, folder, added_at) VALUES (?, ?, 'Ada Reyes', 'Folder', 1)", "album $n", "album $n")
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, ?, 1)", "album $n", name)
        }
        c.commit()
    }

    @Test fun test_the_cases_of_every_client() {
        for (case in CASES.list<Dict>("tabs")) {
            subTest("name" to case["name"]) { assertEqual(orders.tabsLike(case.list("own"), case.list("usual")), case["shown"]) }
        }
        for (case in CASES.list<Dict>("tags")) {
            subTest("name" to case["name"]) { assertEqual(orders.tagsLike(case.list("own"), case.list("usual")), case["shown"]) }
        }
    }

    @Test fun test_kept_shown_whole_and_reset() {
        tag("rain", 3); tag("late night", 2)
        assertEqual(orders.public(), dictOf("tabs" to orders.TABS, "tags" to listOf("rain", "late night"), "changed" to listOf<Any?>()))
        val said = orders.choose(dictOf("tags" to listOf("late night", "rain"), "tabs" to listOf("tags", "albums")))
        assertEqual(said["tags"], listOf("late night", "rain"))
        assertEqual(said.list<String>("tabs").cut(0, 3), listOf("tags", "folders", "tracks"))
        assertEqual(said["changed"], listOf("tabs", "tags"))
        tag("sea", 4)
        assertEqual(orders.public()["tags"], listOf("late night", "rain", "sea"))
        assertEqual(orders.choose(dictOf("tabs" to listOf<Any?>()))["changed"], listOf("tags"), "the other one stays")
        assertEqual(orders.public()["tabs"], orders.TABS)
    }

    @Test fun test_nothing_is_saved_unless_all_is_good() {
        for (bad in listOf(
            dictOf(), dictOf("tabs" to "albums"), dictOf("tabs" to listOf("albums", "albums")), dictOf("tabs" to listOf("settings")), dictOf("tags" to listOf(1)),
            dictOf("tags" to listOf("")), dictOf("tags" to listOf("a".repeat(201))), dictOf("tags" to (0..1000).map { n -> "$n" }), dictOf("tabs" to listOf("tags"), "tags" to null),
        )) {
            assertRaises<ValueError> { orders.choose(bad as Dict) }
        }
        assertEqual(orders.public()["changed"], listOf<Any?>())
    }

    @Test fun test_each_profile_has_its_own_and_only_it_is_told() {
        val sam = profiles.add("Sam")
        fun turn(who: String): Any? = profiles.use(who) { news.now()["choices_turn"] }
        val (mine, theirs) = Pair(turn(profiles.MAIN), turn(sam))
        orders.choose(dictOf("tabs" to listOf("tracks")))
        assertNotEqual(turn(profiles.MAIN), mine)
        assertEqual(turn(sam), theirs)
        profiles.use(sam) {
            assertEqual(orders.public()["changed"], listOf<Any?>(), "the first profile's order is nobody else's")
            orders.choose(dictOf("tabs" to listOf("genres")))
            assertEqual(orders._own("tab_order"), listOf("genres"))
        }
        assertEqual(orders._own("tab_order"), listOf("tracks"))
    }
}
