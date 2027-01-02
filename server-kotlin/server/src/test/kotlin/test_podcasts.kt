/** Podcasts (server/podcasts.py): one row for the house, and each profile its own. Every podcast here is invented. */
package test_podcasts

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import test_podcastfeed.answered
import test_podcastfeed.feed
import test_podcastfeed.item
import testing.*

val FEED = "https://files.example/feed.xml?key=secret"
var PAGE = "<html><head><link rel=\"alternate\" type=\"application/rss+xml\" href=\"{}\"></head><body></body></html>"


open class Podcasts : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    lateinit var sam: String
    lateinit var web: Dict
    lateinit var asked: MutableList<Any?>
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        web = dictOf(); asked = mutableListOf()
        for (p in listOf(
            patcher(config, "DATA_DIR", root),
            patcher(renderers, "SETTINGS_FILE", root / "settings.json"),
            patcher(podcasts, "_read", ::_read),
            patcher(podcasts, "_found", dictOf()),
            patcher(podcasts, "_unwritten", sharedMap<Long, Double>()),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        open()
        addCleanup { _close() }
        sam = profiles.add("Sam")
    }

    fun open() {
        database.connect(root / "library.db", root / "user.db")
    }

    companion object {
        fun _close() {
            database.conn().close()
            database._conn = null
            profiles._known = mutableSetOf(profiles.MAIN)
        }
    }

    /** Instead of the internet: self.web says what is where, bytes or why not. */
    fun _read(address: String, known: Map<String, String?>? = null): Pair<outward.Answer, ByteArray> {
        asked.add(Pair(address, known))
        var there = web.get(address, "nothing")
        if (there is String) {
            throw outward.Refused(there)
        }
        val headers = http.client.HTTPMessage()
        var status = 200
        if (there is Pair<*, *>) {
            val tag = there.second as String; there = there.first
            headers["ETag"] = tag
            status = if (!known.isNullOrEmpty() && known["If-None-Match"] == tag) 304 else 200
        }
        return Pair(answered(address, status, headers), if (status == 304) b("") else there as ByteArray)
    }

    fun follow(items: String? = null, address: String = FEED): Dict {
        if (items != null) {
            web[address] = feed(items)
        }
        return podcasts.add(podcasts.look(address)["found"])
    }

    fun items(podcast: Any?): List<Dict> = podcasts.get(podcast).list("items")

    fun titles(podcast: Any?, start: Int = 0, onlyNew: Boolean = false): List<String> {
        return podcasts.get(podcast, start = start, onlyNew = onlyNew).list<Dict>("items").map { e -> e.str("title").cut(-1) }
    }

    fun refused(status: Int, what: (Any?) -> Any?, arg: Any?) {
        val e = assertRaises<podcasts.PodcastError> {
            what(arg)
        }
        assertEqual(e.status, status)
        assertNotIn("example", str(e))
        assertNotIn("secret", str(e))
    }

    // ── adding ──

    @Test fun test_a_look_that_is_asked_for_begins_at_once() {
        follow(item(1))
        podcasts._wake.clear()
        podcasts.check()
        assertTrue(podcasts._wake.isSet())
    }

    @Test fun test_a_page_leads_to_its_feed() {
        web = dictOf("https://radio.example/show" to PAGE.replace("{}", "/feed").encode(), "https://radio.example/feed" to feed(item(1) + item(2)))
        val seen = podcasts.look(" radio.example/show ")
        assertEqual(Pair(seen["title"], seen["episodes"]), Pair("The Tidewater Hour", 2))
        assertEqual(podcasts.listing()["podcasts"], listOf<Any?>())  // nothing is stored yet
        assertEqual(podcasts.add(seen["found"])["episodes"], 2)
        assertEqual(podcasts.get(1)["feed"], "https://radio.example/feed")
    }

    @Test fun test_one_address_one_podcast() {
        web = dictOf("https://radio.example/show" to PAGE.replace("{}", "http://files.example/feed").encode(), "https://files.example/feed" to feed(item(1)))
        for (link in listOf(
            "radio.example/show",
            "https://files.example/feed",
            "http://files.example/feed",
            "feed://files.example/feed",
            "feed:https://files.example/feed",
            "files.example/feed",
        )) {
            patch(podcasts, "MOST_OF_ONE", 1) { patch(podcasts, "MOST", 1) {  // the same one always has room
                assertEqual(podcasts.add(podcasts.look(link)["found"])["id"], 1, link)
            } }
        }
    }

    @Test fun test_a_page_of_news_names_the_podcast_later() {
        val head = listOf("gone", "news", "show").map { n -> PAGE.replace("{}", "/$n") }.joinToString("")
        web = dictOf(
            "https://radio.example/" to head.replace("<body></body>", "").encode(),
            "https://radio.example/news" to feed(),
            "https://radio.example/show" to feed(item(1)),
        )
        assertEqual(podcasts.add(podcasts.look("radio.example/")["found"])["episodes"], 1)
        assertEqual(podcasts.get(1)["feed"], "https://radio.example/show")
    }

    @Test fun test_what_is_no_podcast() {
        web = dictOf(
            "https://a.example/" to b("<html>"),
            "https://b.example/" to feed(),
            "https://c.example/" to PAGE.replace("{}", "/x").encode(),
            "https://c.example/x" to b("<html>"),
        )
        for ((link, status) in listOf(Pair("a.example/", 404), Pair("b.example/", 404), Pair("c.example/", 404), Pair("d.example/", 502), Pair("", 400), Pair(null, 400), Pair(7, 400))) {
            refused(status, podcasts::look, link)
        }
    }

    @Test fun test_the_word_counts_once_and_for_one_person() {
        web[FEED] = feed(item(1))
        val found = podcasts.look(FEED)["found"]
        profiles.use(sam) {
            refused(410, podcasts::add, found)
        }
        podcasts.add(found)
        for (word in listOf(found, "", null, 3, listOf("x"))) {
            refused(410, podcasts::add, word)
        }
        val words = (0 until 7).map { _ -> podcasts.look(FEED)["found"] }
        assertEqual(len(podcasts._found), podcasts.WORDS)
        refused(410, podcasts::add, words[0])
        patch(time, "time", { time.monotonic() + 1e10 }) {
            refused(410, podcasts::add, words.last())
        }
    }

    @Test fun test_limits() {
        patch(podcasts, "MOST_OF_ONE", 1) {
            follow(item(1))
            web["https://b.example/"] = feed(item(1))
            refused(409, podcasts::add, podcasts.look("https://b.example/")["found"])
        }
        patch(podcasts, "MOST", 1) { profiles.use(sam) {
            follow()  // the server has it already
            refused(409, podcasts::add, podcasts.look("https://b.example/")["found"])
        } }
    }

    // ── each their own ──

    @Test fun test_only_who_follows_it_sees_it() {
        follow(item(1) + item(2))
        val n = podcasts.get(1).list<Any?>("items")[0]["id"]
        profiles.use(sam) {
            for (what in listOf(
                { podcasts.get(1) },
                { podcasts.episode(n) },
                { podcasts.mark(n, true) },
                { podcasts.remove(1) },
                { podcasts.restore(1) },
            )) {
                assertRaises<podcasts.NotHere> {
                    what()
                }
            }
            assertEqual(podcasts.listing(), dictOf("podcasts" to mutableListOf<Any?>(), "go_on" to null))
            assertNotIn("follow", json.dumps(podcasts.look(FEED)))  // nor that somebody else has it
        }
        val huge = json.loads("1" + "0".repeat(30))
        for (wrong in listOf(0, -1, 2, "1", null, true, 1.0, huge)) {
            assertRaises<podcasts.NotHere> {
                podcasts.get(wrong)
            }
        }
        for (wrong in listOf(0, 1, long(n) + 9, podcasts.NUMBERS, str(n), true, huge)) {
            assertRaises<podcasts.NotHere> {
                podcasts.episode(wrong)
            }
        }
    }

    @Test fun test_one_feed_for_two_and_places_of_their_own() {
        follow(item(1) + item(2))
        profiles.use(sam) {
            assertEqual(follow()["id"], 1)
            podcasts.mark(podcasts.get(1).list<Any?>("items")[0]["id"], true)
            assertEqual(items(1).map { e -> e["played"] }, listOf(true, false))
        }
        assertEqual(items(1).map { e -> e["played"] }, listOf(false, false))
        assertEqual(len(database.query("SELECT 1 FROM u.podcasts")), 1)
    }

    @Test fun test_the_whole_address_stays_at_home() {
        follow(item(1))
        assertEqual(podcasts.get(1)["feed"], FEED)
        val far = podcasts.get(1, outside = true)
        assertEqual(far["host"], "files.example")
        assertNotIn("secret", json.dumps(far))
    }

    // ── new ones ──

    @Test fun test_only_the_newest_is_new_at_first_then_what_comes() {
        assertEqual(follow(item(1) + item(2) + item(9, length = "12"))["new"], 1)  // no advert
        assertEqual(titles(1, onlyNew = true), listOf("2"))
        web[FEED] = feed(item(1) + item(2) + item(4) + item(3, year = 2099))
        podcasts.refresh(1)
        assertEqual(Pair(titles(1), titles(1, onlyNew = true)), Pair(listOf("3", "4", "2", "1"), listOf("3", "2")))  // 4 came late, and is old
        val n = podcasts.get(1).list<Any?>("items")[0]["id"]
        podcasts.mark(n, true)
        assertEqual(podcasts.listing().list<Any?>("podcasts")[0]["new"], 1)
        assertFalse(podcasts.mark(n, false)["new"])
    }

    @Test fun test_nothing_new_costs_nothing() {
        web[FEED] = Pair(feed(item(1)), "\"v1\"")
        follow()
        podcasts.refresh(1)
        assertEqual(asked.last(), Pair(FEED, dictOf("If-None-Match" to "\"v1\"", "If-Modified-Since" to null)))
        assertEqual(titles(1), listOf("1"))
    }

    @Test fun test_a_feed_that_fails_takes_nothing_away() {
        follow(item(1) + item(2))
        val dues = mutableListOf<Int>()
        for (bad in listOf("gone", b("<html>"), "slow", "nothing", "nothing", "nothing", "nothing")) {
            web[FEED] = bad
            val said = assertLogs("wax-player", "INFO") { said ->
                podcasts.refresh(1)
                said
            }
            assertNotIn("example", "".join(said.output))
            dues.add(round(database.query("SELECT due FROM u.podcasts")[0].num("due") - time.time()).floorDiv(3600).toInt())
        }
        assertEqual(Pair(titles(1), podcasts.listing().list<Any?>("podcasts")[0]["trouble"]), Pair(listOf("2", "1"), true))
        assertEqual(dues.cut(0, 3), listOf(2, 4, 8))
        assertLessEqual(dues.max(), 26)
        web[FEED] = feed()  // there, and empty
        podcasts.refresh(1)
        assertEqual(Pair(titles(1), podcasts.listing().list<Any?>("podcasts")[0]["trouble"]), Pair(listOf("2", "1"), false))
    }

    @Test fun test_an_episode_that_left_stays_for_who_has_a_place() {
        follow(item(1) + item(2) + item(3))
        val ids = items(1).associate { e -> e.str("title").cut(-1) to e["id"] }
        podcasts.mark(ids["1"], true)
        web[FEED] = feed(item(3))
        podcasts.refresh(1)
        assertEqual(items(1).map { e -> Pair(e.str("title").cut(-1), e["gone"]) }, listOf(Pair("3", false), Pair("1", true)))
        web[FEED] = feed(item(1) + item(2) + item(3))
        podcasts.refresh(1)
        var now = items(1).associate { e -> e.str("title").cut(-1) to e["id"] }
        assertEqual(Pair(now, titles(1, onlyNew = true)), Pair(ids, listOf("3")))  // the same ones, and no old one is new
        web[FEED] = feed(item(3))
        podcasts.refresh(1)
        database.conn().execute("UPDATE u.podcast_episodes SET gone = gone - 31 * 86400")
        podcasts.refresh(1)
        web[FEED] = feed(item(1) + item(2) + item(3))
        podcasts.refresh(1)
        now = items(1).associate { e -> e.str("title").cut(-1) to e["id"] }
        assertEqual(now["1"], ids["1"])
        assertNotIn(now["2"], ids.values)  // a number is never used again
    }

    @Test fun test_a_feed_that_names_its_episodes_anew_each_time() {
        val words = "<description>Along the harbour</description>"
        follow(item(1, words) + item(2, words) + item(3, words))
        val kept = podcasts.get(1).list<Any?>("items")[0]["id"]
        podcasts.mark(kept, true)
        patch(podcastfeed, "MOST", 4) {
            for (n in 0 until 6) {
                web[FEED] = feed(listOf(1, 2, 3).map { k -> item(k, words).replace("walk-$k<", "walk-$k-$n<") }.joinToString(""))
                podcasts.refresh(1)
            }
        }
        val rows = database.query("SELECT id, gone, notes FROM u.podcast_episodes ORDER BY id")
        assertEqual(rows.filter { r -> r["gone"] == null }.map { r -> r["notes"] }, listOf("Along the harbour") * 3)
        val left = rows.filter { r -> r["gone"] != null }
        assertEqual(Pair(len(left), left.filter { r -> truthy(r["notes"]) }.map { r -> r["id"] }), Pair(5, listOf(podcasts._row(kept))))  // four, and the one with a place
        web[FEED] = feed(item(1, words).replace("walk-1<", "walk-1-4<"))
        podcasts.refresh(1)
        assertEqual(podcasts.episode(podcasts.get(1).list<Any?>("items")[0]["id"])["notes"], "Along the harbour")  // back, with its notes
    }

    @Test fun test_an_error_while_storing_leaves_nothing_half_done() {
        follow(item(1) + item(2))
        web[FEED] = feed(item(3))
        patch(podcasts, "_said", sideEffect = sqlite3.ProgrammingError("type 'object' is not supported")) { assertLogs("wax-player", "INFO") {  // nothing that a database takes
            podcasts.refresh(1)
        } }
        assertFalse(database.conn().inTransaction)
        assertEqual(titles(1), listOf("2", "1"))
        assertGreater(database.query("SELECT due FROM u.podcasts")[0].num("due"), time.time() + 3600)
    }

    @Test fun test_a_podcast_that_nobody_followed_is_read_again() {
        follow(item(1))
        podcasts.remove(1)
        profiles.use(sam) {
            assertEqual(follow(item(1) + item(2))["episodes"], 2)
            assertEqual(titles(1, onlyNew = true), listOf("2"))
        }
    }

    @Test fun test_one_that_fails_in_an_unforeseen_way_does_not_hold_the_others() {
        follow(item(1))
        follow(item(1), "https://b.example/")
        for (where in listOf("_read", "_store")) {
            database.conn().execute("UPDATE u.podcasts SET due = id")
            database.conn().commit()
            val said = patch(podcasts, where, sideEffect = AssertionError("https://secret.example")) { assertLogs("wax-player", "INFO") { said ->
                podcasts.dueStep()
                podcasts.dueStep()
                said
            } }
            assertFalse(podcasts.dueStep(), where)
            assertNotIn("secret", "".join(said.output))
        }
    }

    /** And the one that waits does not hold up the others behind it. */
    @Test fun test_a_full_disk_does_not_ask_again_and_again() {
        follow(item(1))
        follow(item(1), "https://b.example/")
        database.conn().execute("UPDATE u.podcasts SET due = id")
        database.conn().commit()
        asked.clear()
        database.conn().execute("PRAGMA query_only = ON")
        for (_ in 0 until 2) {
            assertRaises<sqlite3.OperationalError> {
                podcasts.dueStep()
            }
        }
        assertFalse(podcasts.dueStep())
        assertEqual(len(asked), 2)
        database.conn().execute("PRAGMA query_only = OFF")
        assertFalse(podcasts.dueStep(), "not at once")
        for (podcast in podcasts._unwritten.keys) {
            podcasts._unwritten[podcast] = 0.0  // later
        }
        assertTrue(podcasts.dueStep())
        assertTrue(podcasts.dueStep())
        assertEqual(Pair(podcasts._unwritten, podcasts.dueStep()), Pair(dictOf(), false))
    }

    @Test fun test_a_server_without_the_internet() {
        web[FEED] = feed(item(1))
        val found = podcasts.look(FEED)["found"]
        patch(config, "METADATA_ONLINE", false) {
            refused(409, podcasts::look, FEED)
            refused(409, podcasts::add, found)
        }
        assertEqual(podcasts.add(found)["id"], 1)
    }

    @Test fun test_the_word_stays_good_when_it_was_too_busy() {
        web[FEED] = feed(item(1))
        val found = podcasts.look(FEED)["found"]
        web[FEED] = "busy"
        refused(503, podcasts::add, found)
        web[FEED] = feed(item(1))
        assertEqual(podcasts.add(found)["id"], 1)
    }

    @Test fun test_what_is_due() {
        follow(item(1))
        assertFalse(podcasts.dueStep())
        podcasts.check()
        assertFalse(podcasts.dueStep())  // read a moment ago
        database.conn().execute("UPDATE u.podcasts SET looked = looked - 100")
        podcasts.check()
        assertTrue(podcasts.dueStep())
        database.conn().execute("UPDATE u.podcasts SET due = 0")
        podcasts.remove(1)
        assertFalse(podcasts.dueStep())  // nobody follows it
    }

    // ── reading ──

    @Test fun test_pages_of_episodes() {
        patch(podcasts, "PAGE", 2) {
            follow((1 until 6).map { n -> item(n) }.joinToString(""))
            assertEqual(
                listOf(0, 2, 4).map { s -> Pair(titles(1, start = s), podcasts.get(1, start = s)["more"]) }, listOf(Pair(listOf("5", "4"), true), Pair(listOf("3", "2"), true), Pair(listOf("1"), false)),
            )
        }
    }

    @Test fun test_notes_with_where_their_links_lead() {
        follow(item(1, "<description>&lt;a href='https://other.example/x'&gt;files.example&lt;/a&gt;</description>"))
        val e = podcasts.episode(podcasts.get(1).list<Any?>("items")[0]["id"])
        assertEqual(Pair(e["notes"], e["links"]), Pair("files.example", listOf(dictOf("url" to "https://other.example/x", "host" to "other.example"))))
    }

    // ── taking away ──

    @Test fun test_it_can_come_back_with_its_places() {
        follow(item(1) + item(2))
        val n = podcasts.get(1).list<Any?>("items")[1]["id"]
        podcasts.mark(n, true)
        podcasts.remove(1)
        assertEqual(podcasts.listing()["podcasts"], listOf<Any?>())
        assertEqual(podcasts.restore(1)["episodes"], 2)
        assertTrue(podcasts.episode(n)["played"])
        podcasts.remove(1)
        follow()  // or by adding it again
        assertTrue(podcasts.episode(n)["played"])
        podcasts.remove(1)
        database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
        assertRaises<podcasts.NotHere> {  // too late, also before it is tidied up
            podcasts.restore(1)
        }
    }

    @Test fun test_after_30_days_it_goes_for_good() {
        follow(item(1))
        profiles.use(sam) {
            follow()
            podcasts.mark(podcasts.get(1).list<Any?>("items")[0]["id"], true)
            podcasts.remove(1)
        }
        database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
        podcasts.tidy(database.conn())
        assertEqual(database.query("SELECT 1 FROM u.podcast_places /* every profile */"), listOf<Any?>())
        assertEqual(titles(1), listOf("1"))  // the other one follows it still
        podcasts.remove(1)
        database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
        database.conn().commit()
        open()  // at the start
        for (table in listOf("podcasts", "podcast_episodes")) {
            assertEqual(database.query("SELECT 1 FROM u.$table"), listOf<Any?>())
        }
    }

    @Test fun test_after_30_days_it_goes_also_while_podcasts_are_off() {
        for ((on, online) in listOf(Pair(true, true), Pair(false, true), Pair(true, false), Pair(false, false))) {
            subTest("on" to on, "online" to online) {
                renderers.saveSettings("podcasts" to true)
                follow(item(1))
                val number = podcasts.listing().list<Any?>("podcasts")[0]["id"]
                podcasts.mark(podcasts.get(long(number)).list<Any?>("items")[0]["id"], true)
                profiles.use(sam) {
                    follow(item(1))
                    podcasts.mark(podcasts.get(long(number)).list<Any?>("items")[0]["id"], true)
                    podcasts.remove(number)
                }
                database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
                database.conn().commit()
                renderers.saveSettings("podcasts" to on)
                val clock = mutableListOf(0.0); val passes = mutableListOf<Any?>()

                fun wait(timeout: Number?): Boolean {
                    passes.add(len(database.query("SELECT 1 FROM u.podcast_places /* every profile */")))
                    clock[0] += podcasts.TIDY_SECONDS * 0.6
                    if (len(passes) == 3) {
                        throw SystemExit()
                    }
                    return false
                }

                val none = threading.Thread(target = {})
                patch(config, "METADATA_ONLINE", online) { patch(podcasts, "dueStep", { false }) { patch(podcasts, "pictureStep", { false }) { patch(podcasts._wake, "wait", ::wait) {
                    patch(time, "monotonic", { clock[0] }) { patch(threading, "Thread", returnValue = none) { thread ->
                        podcasts.startBackground()
                        assertTrue(thread.called)
                        assertRaises<SystemExit> { (thread.callArgs.kwargs["target"] as () -> Any?)() }
                    } }
                } } } }
                assertEqual(passes, listOf(2, 2, 1), "after six hours, and only of who left")
            }
        }
    }

    @Test fun test_a_profile_with_a_podcast_stays() {
        profiles.use(sam) {
            follow(item(1))
        }
        assertRaises<profiles.ProfileError> {
            profiles.remove(sam)
        }
    }

    @Test fun test_a_shorter_title_beside_the_publishers_own() {
        val names = listOf("Rain", "Fog", "Road", "Hum", "Sea")

        fun items(short: List<Int> = listOf()): String {
            return names.withIndex().map { (i, name) -> val n = i + 1; item(n).replace("Night walk $n<", "${if (n in short) "" else "Tidewater - "}$name<") }.joinToString("")
        }

        val p = follow(items())
        val got = this.items(p["id"])
        assertEqual(got.map { e -> Pair(e["title"], e["short_title"]) }.toMutableSet(), names.map { n -> Pair("Tidewater - $n", n) }.toMutableSet())
        for (e in listOf(podcasts.asTrack(long(got[0]["id"])), podcasts.episode(got[0]["id"]))) {
            assertEqual(Pair(e["title"], e["short_title"]), Pair(got[0]["title"], got[0]["short_title"]))
        }
        web[FEED] = feed(items(short = listOf(3, 4, 5)))  // the publisher gave that up
        podcasts.refresh(long(p["id"]))
        assertEqual(this.items(p["id"]).map { e -> e["short_title"] }.toMutableSet(), mutableSetOf("Tidewater - Rain", "Tidewater - Fog", "Road", "Hum", "Sea"))
    }

    @Test fun test_nobody_waits_while_the_titles_are_looked_at() {
        val p = follow((1 until 7).map { n -> item(n) }.joinToString(""))
        val first = podcasts.get(long(p["id"])).list<Any?>("items")[0]["id"]
        val free = sharedList<Any?>(); val real = original(podcasttitles, "beginning")

        fun slowly(titles: List<String>, name: String): Any? {
            val other = threading.Thread(target = { free.add(database.query("SELECT 1 AS one")) }, daemon = true)
            other.start()
            other.join(5)
            assertTrue(free, "the database is held")
            return real(titles, name)
        }

        patch(podcasttitles, "beginning", ::slowly) { patch(podcasts, "ready", { true }) {
            for (ask in listOf(
                { podcasts.get(long(p["id"])) },
                { podcasts.episode(first) },
                { podcasts.asTrack(long(first)) },
                { podcasts.mark(first, true) },
                { podcasts.remove(p["id"]); podcasts.restore(p["id"]) },
                { assertTrue(podcasts.address(first, mine = true)) },
            )) {
                podcasts._begins.clear()
                free.clear()
                ask()
            }
        } }
        podcasts.keepPlace(long(first), "main", 60.0, 900.0, time.time())
        patch(podcasttitles, "beginning", ::slowly) {
            podcasts._begins.clear()
            free.clear()
            assertTrue(podcasts.listing()["go_on"])
            assertTrue(free)
        }
    }

    @Test fun test_titles_written_anew_while_they_are_looked_at() {
        val names = listOf("Rain", "Fog", "Road", "Hum", "Sea")

        fun items(first: String): String {
            return names.withIndex().map { (i, name) -> val n = i + 1; item(n).replace("Night walk $n<", "$first$name<") }.joinToString("")
        }

        val p = follow(items("Tidewater - "))
        val real = original(podcasttitles, "beginning")

        fun meanwhile(titles: List<String>, name: String): Any? {
            val found = real(titles, name)
            if (!eq(web[FEED], feed(items("Harbour - ")))) {
                web[FEED] = feed(items("Harbour - "))
                podcasts.refresh(long(p["id"]))
            }
            return found
        }

        podcasts._begins.clear()
        patch(podcasttitles, "beginning", ::meanwhile) {
            podcasts.get(long(p["id"]))
        }
        assertEqual(this.items(p["id"]).map { e -> e["short_title"] }.toMutableSet(), names.toMutableSet())
    }

    @Test fun test_a_clock_that_was_ahead_does_not_hold_the_new_episodes_back() {
        val later = time.time() + 400 * 86400
        patch(time, "time", { later }) {
            follow(item(1))
        }
        assertTrue(podcasts.dueStep())
        assertFalse(podcasts.dueStep())
    }
}


/** What happens when something is gone or fails in the middle. */
@RunWith(OwnTests::class)
class Edges : Podcasts() {
    override fun setUp() {
        super.setUp()
        val p = patcher(podcasts, "isOn", returnValue = true)
        p.start()
        addCleanup { p.stop() }
    }

    /** A database that fails at the first write, to see that it is taken back. */
    inner class Broken {
        val conn = sqlite3.connect(":memory:")
        val commit: Mock
        val rollback: Mock

        init {
            addCleanup { conn.close() }
            val patchers = listOf(patcher(conn, "execute", sideEffect = sqlite3.OperationalError("locked")), patcher(conn, "commit"), patcher(conn, "rollback"))
            val (_, commit, rollback) = patchers.map { p -> addCleanup { p.stop() }; p.start() }
            this.commit = commit; this.rollback = rollback
        }
    }

    fun broken() = Broken()

    @Test fun test_a_feed_that_only_says_it_is_one_is_no_podcast() {
        web[FEED] = b("<?xml version=\u00221.0\u0022?><rss><channel>")
        refused(404, podcasts::look, FEED)
    }

    @Test fun test_of_pages_feeds_the_empty_one_is_taken_when_there_is_no_other() {
        web = dictOf("https://radio.example/show" to PAGE.replace("{}", "/feed").encode(), "https://radio.example/feed" to feed(""))
        refused(404, podcasts::look, "radio.example/show")
        assertEqual(podcasts._find("radio.example/show").first, "https://radio.example/feed")
        web["https://radio.example/show"] = b("<html></html>")
        refused(404, podcasts::look, "radio.example/show")
    }

    @Test fun test_a_feed_that_is_none_when_it_is_added_is_not_added() {
        web[FEED] = feed(item(1))
        val word = podcasts.look(FEED)["found"]
        web[FEED] = b("<html></html>")
        refused(404, podcasts::add, word)
        assertEqual(podcasts.listing()["podcasts"], listOf<Any?>())
    }

    @Test fun test_one_that_went_away_while_it_was_added_is_asked_for_again() {
        follow(item(1))
        val word = podcasts.look(FEED)["found"]
        val real = original(podcasts, "_room"); val n = mutableListOf<Int>()

        fun gone(address: String) {
            n.add(1)
            if (len(n) == 2) {
                database.conn().execute("DELETE FROM u.podcasts")
            }
            real(address)
        }

        patch(podcasts, "_room", ::gone) {
            refused(410, podcasts::add, word)
        }
    }

    @Test fun test_a_podcast_that_is_not_there_is_not_read() {
        asked.clear()
        podcasts.refresh(999)
        assertEqual(asked, listOf<Any?>())
    }

    @Test fun test_an_answer_that_is_neither_new_nor_the_same_counts_as_a_failure() {
        val pid = follow(item(1)).long("id")
        patch(podcasts, "_read", returnValue = Pair(answered(FEED, 203), b(""))) {
            podcasts.refresh(pid)
        }
        val row = database.query("SELECT * FROM u.podcasts WHERE id = ?", pid)[0]
        assertEqual(row["failures"], 1)
        assertEqual(len(titles(pid)), 1)
    }

    @Test fun test_a_title_of_a_podcast_that_is_gone_stays_as_it_is() {
        podcasts._begins.pop(999, null)
        assertEqual(podcasts._short(999, "Some title"), "Some title")
    }

    @Test fun test_a_write_that_fails_is_taken_back() {
        for (call in listOf<() -> Any?>(
            { podcasts.keepPlace(podcasts.NUMBERS + 1, "main", 10.0, 100.0, 0.0) },
            { podcasts.heardNow(podcasts.NUMBERS + 1, "main") },
        )) {
            val conn = broken()
            patch(database, "conn", returnValue = conn.conn) { assertRaises<sqlite3.OperationalError> {
                call()
            } }
            conn.rollback.assertCalledOnceWith()
            conn.commit.assertNotCalled()
        }
    }

    @Test fun test_tidying_that_fails_is_named_without_its_words() {
        patch(podcasts, "tidy", sideEffect = sqlite3.OperationalError("secret")) { assertLogs("wax-player", "WARNING") { logs ->
            podcasts._tidyNow()
            assertIn("OperationalError", logs.output[0])
            assertNotIn("secret", logs.output[0])
        } }
    }

    @Test fun test_when_a_place_was_kept_last() {
        follow(item(1))
        val number = podcasts.NUMBERS + database.query("SELECT id FROM u.podcast_episodes")[0].long("id")
        assertEqual(podcasts.heardAt(number, "main"), 0.0)
        val before = time.time()
        assertTrue(podcasts.keepPlace(number, "main", 30.0, 600.0, 0.0))
        assertGreaterEqual(podcasts.heardAt(number, "main"), before - 1)
    }

    @Test fun test_settings_say_why_they_cannot_be_turned_on() {
        for (online in listOf(true, false)) {
            patch(config, "METADATA_ONLINE", online) {
                assertEqual(truthy(podcasts.public()["off"]), !online)
            }
        }
    }

    @Test fun test_a_refusal_for_being_busy_is_told_as_one() {
        val outwardBusy = outward.WHY.keys.first { k -> k == "busy" }
        web[FEED] = outwardBusy
        refused(503, podcasts::look, FEED)
        web[FEED] = feed(item(1))
        val word = podcasts.look(FEED)["found"]
        web[FEED] = outwardBusy
        refused(503, podcasts::add, word)
        web[FEED] = "nothing"
        refused(502, podcasts::add, word)
    }

    @Test fun test_of_two_empty_feeds_of_a_page_the_first_is_named() {
        web = dictOf(
            "https://radio.example/" to (PAGE.replace("{}", "/a") + PAGE.replace("{}", "/b")).replace("</head><body></body></html><html><head>", "").encode(),
            "https://radio.example/a" to feed(""),
            "https://radio.example/b" to feed(""),
        )
        assertEqual(podcasts._find("radio.example/").first, "https://radio.example/a")
    }

    @Test fun test_words_that_ran_out_go_and_only_ones_own_oldest_make_room() {
        web[FEED] = feed(item(1))
        podcasts._found.putAll(mapOf("old" to Triple(profiles.MAIN, FEED, 1.0), "theirs" to Triple(sam, FEED, time.time() + 60)))
        for (_ in 0 until podcasts.WORDS + 2) {
            podcasts.look(FEED)
        }
        assertNotIn("old", podcasts._found)
        assertIn("theirs", podcasts._found)
        assertEqual(len(podcasts._found), podcasts.WORDS + 1)
    }

    @Test fun test_the_newest_of_a_podcast_without_episodes_is_none() {
        assertEqual(podcasts._newest(database.conn(), 999), 0)
    }

    @Test fun test_a_feed_that_says_nothing_of_change_is_asked_without_a_condition() {
        val pid = follow(item(1)).long("id")
        asked.clear()
        podcasts.refresh(pid)
        assertEqual(asked[0][1], dictOf("If-None-Match" to null, "If-Modified-Since" to null))
        database.conn().execute("UPDATE u.podcasts SET etag = 't', modified = 'then'")
        database.conn().commit()
        asked.clear()
        podcasts.refresh(pid)
        assertEqual(asked[0][1], dictOf("If-None-Match" to "t", "If-Modified-Since" to "then"))
    }

    /** What the thread behind would do. */
    fun loop(): () -> Any? {
        return patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            podcasts.startBackground()
            thread.callArgs.kwargs["target"] as () -> Any?
        }
    }

    @Test fun test_offline_or_switched_off_nothing_is_fetched_behind() {
        class Stop : BaseException("")
        data class Case(val online: Boolean, val ready: Boolean, val steps: Pair<Boolean, Boolean>, val again: Boolean)

        val loop = loop()
        for ((online, ready, steps, again) in listOf(Case(false, true, Pair(true, true), false), Case(true, false, Pair(true, true), false),
                                            Case(true, true, Pair(false, false), false), Case(true, true, Pair(true, false), true),
                                            Case(true, true, Pair(false, true), true))) {
            patch(config, "METADATA_ONLINE", online) { patch(podcasts, "ready", returnValue = ready) {
                patch(podcasts, "dueStep", returnValue = steps.first) { due -> patch(podcasts, "pictureStep", returnValue = steps.second) {
                    patch(podcasts._wake, "wait", sideEffect = listOf(null, Stop())) { patch(podcasts._wake, "set") { set ->
                        assertRaises<Stop> {
                            loop()
                        }
                        assertEqual(Pair(due.called, set.called), Pair(online && ready, again), Triple(online, ready, steps))
                    } }
                } }
            } }
        }
    }

    @Test fun test_no_picture_is_fetched_when_the_first_step_switched_them_off() {
        val loop = loop()
        patch(config, "METADATA_ONLINE", true) { patch(podcasts, "ready", sideEffect = listOf(true, false)) { patch(podcasts, "dueStep", returnValue = false) {
            patch(podcasts, "pictureStep") { picture -> patch(podcasts._wake, "wait", sideEffect = listOf(null, SystemExit())) {
                assertRaises<SystemExit> {
                    loop()
                }
                picture.assertNotCalled()
            } }
        } } }
    }

    @Test fun test_what_was_seen_of_a_file_stays_when_only_less_is_known() {
        follow(item(1))
        val n = numberOfTheFirst()
        fun sound(codec: String, rate: Int, bits: Int, lead: Long) = episodeformat.Sound(codec, rate, bits, lead)

        fun kept(): List<Any?> {
            return database.query("SELECT size, codec, sample_rate, length FROM u.podcast_episodes")[0].values.toList()
        }

        podcasts.sawFile(n + 999, 10, sound("mp3", 44100, 16, 0))
        podcasts.sawFile(n, 10, sound("", 0, 0, 0))
        podcasts.sawFile(n, 10, sound("mp3", 44100, 16, 0), 5.0)
        assertEqual(kept(), listOf(10, "mp3", 44100, 5.0), "nothing was known before")
        podcasts.sawFile(n, 10, sound("aac", 22050, 16, 0))
        assertEqual(kept(), listOf(10, "mp3", 44100, 5.0), "the first bytes know less")
        podcasts.sawFile(n, 10, sound("aac", 22050, 16, 0), whole = true)
        assertEqual(kept(), listOf(10, "aac", 22050, 5.0))
        podcasts.sawFile(n, 11, sound("mp3", 44100, 16, 0))
        assertEqual(kept(), listOf(11, "mp3", 44100, 0.0), "another file")
    }

    @Test fun test_a_length_is_learnt_only_when_none_was_said() {
        follow(item(1, length = "") + item(2, length = "100"))
        val (first, second) = database.query("SELECT id FROM u.podcast_episodes ORDER BY duration").map { r -> podcasts.NUMBERS + r.long("id") }
        for ((asked, length, want) in listOf(Triple(first, 0.5, 0), Triple(first, podcasts.LONGEST, 0), Triple(first, 90.9, 90), Triple(second, 7.0, 100))) {
            podcasts.keepPlace(asked, "main", 1.0, length, 0.0)
            assertEqual(database.query("SELECT duration FROM u.podcast_episodes WHERE id = ?", asked - podcasts.NUMBERS)[0]["duration"], want)
        }
    }

    @Test fun test_listening_to_an_episode_that_is_gone_is_nothing() {
        podcasts.heardNow(podcasts.NUMBERS + 999, "main")
        assertEqual(database.query("SELECT * FROM u.podcast_heard"), listOf<Any?>())
    }

    @Test fun test_only_a_number_brings_a_podcast_back() {
        val pid = follow(item(1)).long("id")
        database.conn().execute("UPDATE u.podcast_follows SET ended = ?", time.time())
        for (bad in listOf(str(pid), float(pid), true, 0, 1L shl 62)) {
            assertRaises<podcasts.NotHere>(bad) {
                podcasts.restore(bad)
            }
        }
        assertEqual(podcasts.restore(pid)["id"], pid)
    }

    fun numberOfTheFirst(): Long {
        return podcasts.NUMBERS + database.query("SELECT MIN(id) AS n FROM u.podcast_episodes")[0].long("n")
    }

    @Test fun test_the_numbers_of_a_queue_are_numbers_and_no_others() {
        follow(item(1))
        val n = numberOfTheFirst()
        assertEqual(podcasts.toQueue(listOf(1, "2"), 1), Triple(listOf(1, 2), 1, null), "no episode: as it was asked")
        for (bad in listOf(listOf(float("inf")), listOf(-1), listOf(json.loads("9223372036854775808")), listOf(n, 1.5), listOf(n, true), listOf(str(n)))) {
            assertRaises<ValueError>(bad) {
                podcasts.toQueue(bad)
            }
        }
    }

    @Test fun test_episodes_that_are_gone_are_left_out_of_a_queue_and_the_place_stays() {
        follow(item(1) + item(2))
        val a = numberOfTheFirst()
        val gone = a + 500
        assertEqual(podcasts.toQueue(listOf(gone, 5, a), 1), Triple(listOf(5, a), 0, 1))
        assertEqual(podcasts.toQueue(listOf(5, gone, a), 1), Triple(listOf(5, a), 1, 1), "the one that is gone: the next")
        assertEqual(podcasts.toQueue(listOf(a, gone), 1), Triple(listOf(a), 0, 1), "none after it: the last")
        assertRaises<podcasts.NotHere> {
            podcasts.toQueue(listOf(gone))
        }
        patch(podcasts, "ready", returnValue = false) { assertRaises<podcasts.NotHere> {
            podcasts.toQueue(listOf(a))
        } }
    }

    @Test fun test_a_picture_is_fetched_only_when_one_is_due() {
        web[FEED] = feed(item(1), "<title>The Tidewater Hour</title><itunes:image href=\"https://files.example/p.jpg\"/>")
        follow()
        database.conn().execute("UPDATE u.podcasts SET picture = 'https://files.example/p.jpg'")
        database.conn().commit()
        patch(podcastpictures, "fetch") { fetch -> patch(podcastpictures, "due", returnValue = false) {
            assertFalse(podcasts.pictureStep())
            fetch.assertNotCalled()
        } }
        patch(podcastpictures, "fetch") { fetch -> patch(podcastpictures, "due", returnValue = true) {
            assertTrue(podcasts.pictureStep())
            fetch.assertCalledOnceWith("https://files.example/p.jpg")
        } }
    }

    @Test fun test_what_was_seen_of_a_file_is_taken_back_when_it_cannot_be_kept() {
        val conn = broken()
        patch(database, "conn", returnValue = conn.conn) { assertRaises<sqlite3.OperationalError> {
            podcasts.sawFile(podcasts.NUMBERS + 1, 10, episodeformat.Sound("mp3", 44100, 16, 0))
        } }
        conn.rollback.assertCalledOnceWith()
    }

    @Test fun test_an_address_that_is_gone_is_not_here() {
        follow(item(1))
        assertRaises<podcasts.NotHere> {
            podcasts.address(podcasts.NUMBERS + 999, mine = false)
        }
    }
}


class ReadTest : TestCase() {
    @Test fun test_a_feed_is_read_to_its_end_with_what_is_known_of_it() {
        val answer = answered("https://files.example/f")
        assertTrue(outward.FEED.room.acquire(timeout = 0.0))  // as `open` does: a real answer gives its room back when it is closed
        patch(answer, "read", sideEffect = listOf(b("ab"), b("cd"), b(""))) { patch(outward, "open", returnValue = answer) { opened ->
            assertEqual(podcasts._read("https://files.example/f", mapOf("If-None-Match" to "t")), Pair(answer, b("abcd")))
            opened.assertCalledOnceWith("https://files.example/f", outward.FEED, mapOf("If-None-Match" to "t"))
        } }
    }
}
