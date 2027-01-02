/** What the server keeps for what a client tells it late: when a like or a tag was last changed, a moved album's old names, and a history that
 * goes by the time of the listen. And a user.db from before all that, which must come through with nothing lost. */
package test_late_data

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import testing.*

val NEW_TABLES = listOf("last_changes", "old_names")


fun key(a: Any?): String {
    return "F${s(a)}\u001falbum ${s(a)}"
}


/** Three albums of three tracks, and a clock that the test sets. */
open class Home : TestCase() {
    lateinit var root: Path
    var now: Double = 0.0

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        now = 1_790_000_000.0
        for (p in listOf(patcher(renderers, "SETTINGS_FILE", root / "settings.json"), patcher(time, "time", { now }))) {
            p.start()
            addCleanup { p.stop() }
        }
        addCleanup { setattr(profiles, "_known", mutableSetOf(profiles.MAIN)) }
        val c = open()
        for (a in listOf(1, 2, 3)) {
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', ?)", a, key(a), "Album $a", "F$a")
            for (t in listOf(1, 2, 3)) {
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, home_key)" +
                    " VALUES (?, ?, ?, 0, 0, ?, 'Artist', ?, ?, 200, ?, ?)",
                    a * 10 + t, "F$a/0$t.flac", "F$a", "Song $a$t", "Album $a", t, a, key(a),
                )
            }
        }
        c.commit()
    }

    fun open(): sqlite3.Connection {
        return database.connect(root / "library.db", root / "user.db")
    }

    fun listen(track: Int, position: Double = 0.0, heard: Double = 100.0, who: String = "main", outcome: String = "stopped"): Long {
        val n = history.openListen(track.toLong(), position, "", who)!!
        now += heard
        history.updateListen(n, position + heard, heard, true, outcome)
        return n
    }

    /** A listen that began at `began` and is written now. */
    fun late(track: Int, began: Double, position: Double = 100.0): Long {
        val n = listen(track, 0.0, 0.0)
        val c = database.conn()
        c.execute(
            "UPDATE u.listens /* every profile */ SET began = ?, started_at = ?, ended_at = ?, position = ? WHERE id = ?",
            began, began, began + 100, position, n,
        )
        c.commit()
        return n
    }

    fun ids(): List<Any?> {
        return items(history.page()["items"]).map { i -> i["id"] }
    }

    fun changes(): Map<List<Any?>, Any?> {
        return database.query("SELECT * FROM u.last_changes").associate { r -> listOf(r["what"], r["profile"], r["key"], r["tag"]) to r["at"] }
    }

    fun oldNames(): Set<Triple<Any?, Any?, Any?>> {
        return database.query("SELECT * FROM u.old_names").map { r -> Triple(r["kind"], r["old"], r["new"]) }.toSet()
    }
}


class OlderFileTest : Home() {
    fun file(): Dict {
        val c = sqlite3.connect(str(root / "user.db"))
        try {
            val tables = c.execute("SELECT name FROM sqlite_master WHERE type = 'table'").map { r -> r[0] as String }
            val out: Dict = dictOf()
            for (t in tables) {
                val cur = c.execute("SELECT * FROM \"${s(t)}\"")
                out[t] = cur.map { r -> cur.description!!.withIndex().associate { (i, d) -> d[0] as String to r[i] } }
            }
            return out
        } finally {
            c.close()
        }
    }

    /** The file as the version before this one leaves it. */
    fun asBefore() {
        database.conn().close()
        database._conn = null
        val c = sqlite3.connect(str(root / "user.db"))
        c.executescript("DROP INDEX listens_profile_began; ALTER TABLE listens DROP COLUMN began;" + NEW_TABLES.map { t -> "DROP TABLE ${s(t)};" }.joinToString(""))
        c.close()
    }

    fun fill(): List<Long> {
        val sam = profiles.add("Sam")
        val n = mutableListOf(listen(11), listen(12, who = sam), listen(13, position = 1800.0), listen(21, heard = 30.0))
        now += 1e7  // the clock runs ahead for one listen
        n.add(listen(22))
        now -= 1e7
        n += listOf(listen(23), listen(31, who = sam))
        userdata.setLike("album", 1, true)
        userdata.setLike("track", 12, true)
        profiles.use(sam) {
            userdata.setLike("album", 1, true)
        }
        userdata.setAlbumTags(2, listOf("Evening", "Été"))
        userdata.recordPlay(11, "", sam, n[0])
        return n
    }

    @Test fun test_nothing_is_lost_and_the_history_keeps_its_order() {
        val n = fill()
        asBefore()
        val before = file()
        open()
        val after = file()
        for ((t, rows) in before) {
            assertEqual(items(after[t]).map { r -> (r as Map<String, Any?>).filterKeys { k -> k != "began" } }, rows, t)
        }
        assertEqual(after.keys - before.keys, NEW_TABLES.toSet())
        assertEqual(NEW_TABLES.map { t -> after[t] }, listOf(listOf<Any?>(), listOf<Any?>()))
        val mine = n.filter { i -> i !in listOf(n[1], n[6]) }
        assertEqual(ids(), mine.reversed(), "the order they were written in, also around a clock that ran ahead")
        now += 60.0
        val newest = listen(11)
        assertEqual(ids()[0], newest, "what is heard now is above a listen from the clock that ran ahead")
    }

    @Test fun test_back_to_the_older_version_and_forward_again() {
        val n = fill()
        val c = database.conn()
        val order = ids()
        // as that version writes: it does not know the column. Resumed at minute 30, and the next one
        c.execute(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at, profile)" +
            " VALUES ('F1/01.flac', ?, '', '', '', ?, ?, 'main')",
            key(1), this.now - 1790, this.now + 20,
        )
        c.execute(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at, profile)" +
            " VALUES ('F1/02.flac', ?, '', '', '', ?, ?, 'main')",
            key(1), this.now + 20, this.now + 30,
        )
        c.commit()
        val kept = database.query("SELECT id, began FROM u.listens /* every profile */").associate { r -> long(r["id"]) as Any? to r["began"] }.toMutableMap()
        val (two, one) = kept.keys.map { long(it) }.sorted().takeLast(2).reversed()
        assertEqual(Pair(kept.remove(one), kept.remove(two)), Pair(null, null))
        open()
        val now = database.query("SELECT id, began FROM u.listens /* every profile */").associate { r -> long(r["id"]) as Any? to r["began"] }
        assertEqual(now.filterKeys { k -> k in kept }, kept, "the others keep theirs")
        assertEqual(ids(), (listOf(two, one) + order))
        assertEqual(len(kept), len(n))
    }

    @Test fun test_stopped_half_way_the_file_is_as_it_was() {
        fill()
        asBefore()
        val before = file()["listens"]

        val c = sqlite3.connect(str(root / "library.db"))
        c.execute("ATTACH DATABASE ? AS u", str(root / "user.db"))
        // Python hands over an object that stops at the index; here the connection's own execute is made to
        val real = original(c, "execute")
        patch(c, "execute", { sql: Any?, args: Any? ->
            if ((sql as String).startsWith("CREATE INDEX")) {
                throw KeyboardInterrupt()
            }
            real(sql, args)
        }) {
            assertRaises<KeyboardInterrupt> {
                history.setupBegan(c)
            }
        }
        c.close()
        assertEqual(file()["listens"], before)
        open()
        assertEqual(items(file()["listens"]).map { r -> (r as Map<String, Any?>).filterKeys { k -> k != "began" } }, before)
    }
}

class HistoryOrderTest : Home() {
    @Test fun test_a_late_listen_stands_at_its_time() {
        val first = listen(11); val second = listen(12)
        val between = late(21, now - 50)
        assertEqual(ids(), listOf(between, second, first))
        val older = late(22, now - 1000)
        assertEqual(ids(), listOf(between, second, first, older))
    }

    @Test fun test_the_pages_of_the_history_leave_nothing_out() {
        for (more in listOf(listOf<Int>(), listOf(21))) {  // two at the same time, on one page and over the edge of it
            setUp()
            pages(more)
        }
    }

    fun pages(more: List<Int>) {
        var n: List<Long> = (0 until 5).map { _ -> listen(11) } + more.map { t -> listen(t) }
        n += listOf(late(12, now - 250), late(13, now - 250), late(21, now - 9000))
        var seen = mutableListOf<Any?>(); var before: Long? = null
        while (true) {
            val page = history.page(before, 2)
            seen.addAll(items(page["items"]).map { i -> i["id"] })
            before = page["next_before"]?.let { long(it) }
            if (!truthy(before)) {
                break
            }
        }
        assertEqual(seen, ids())
        assertEqual(seen.map { long(it) }.sorted(), n.sorted())
    }

    @Test fun test_a_page_after_a_listen_that_is_gone() {
        val a = listen(11); val b = listen(12); val c = listen(13)
        history.discard(b)
        assertEqual(items(history.page(b)["items"]).map { i -> i["id"] }, listOf(a))
        assertEqual(history.previousPlayable(b)!!["id"], a)
        assertEqual(ids(), listOf(c, a))
    }

    @Test fun test_back_and_resume_go_by_the_time_of_the_listen() {
        listen(11, heard = 60.0)
        val last = listen(12)
        late(11, now - 5000, position = 150.0)
        assertEqual(history.resumePoint(11), 60, "an older listen told late does not move where the track goes on")
        assertEqual(history.previousPlayable(null)!!["id"], last)
        late(11, now + 10, position = 90.0)
        assertEqual(history.resumePoint(11), 90, "the latest one does")
    }

    @Test fun test_a_clock_that_runs_ahead_or_back_does_not_change_the_order() {
        for (off in listOf(30 * 86400.0, -now + 60)) {
            val n = (ids().reversed() + listOf<Any?>(listen(11, heard = 60.0))).toMutableList()
            now += off
            n.add(listen(12))
            now -= off
            n.addAll(listOf(listen(12, position = 50.0, heard = 30.0), listen(13)))
            assertEqual(ids(), n.reversed(), off)
            assertEqual(history.resumePoint(12), 80, off)
            assertEqual(history.previousPlayable(long(n.last()))!!["id"], n[n.size - 2], off)
        }
    }

    @Test fun test_the_limit_does_not_take_the_listen_just_made() {
        val n = (0 until 3).map { _ -> listen(11) }
        now = 60.0  // a machine that starts before it has the time
        var last: Any? = null
        // Python's limit of 3 listens in MB is a fraction; here the limit is a whole number, so a listen's size is set
        patch(history, "limitMb", returnValue = 1) { patch(history, "ROW_BYTES", 333_333) {
            last = listen(12)
        } }
        assertEqual(ids(), (listOf(last) + n.drop(1).reversed()))
    }

    @Test fun test_where_a_track_goes_on_is_found_by_the_track() {
        lateinit var query: Mock
        patch(database, "query", returnValue = listOf<Any?>()) { mocked ->
            query = mocked
            history.resumePoint(11)
        }
        val plan = database.query("EXPLAIN QUERY PLAN " + query.callArgs.args[0] as String, *query.callArgs.args.drop(1).toTypedArray()).map { r -> r["detail"] }.joinToString(" ")
        assertIn("listens_track", plan)
    }

    @Test fun test_a_resumed_track_is_where_it_was_heard() {
        val a = listen(11)
        val b = listen(12, position = 1800.0)  // started_at is half an hour before the other
        assertEqual(ids(), listOf(b, a))
    }

    @Test fun test_the_size_limit_takes_the_oldest() {
        val n = (0 until 3).map { _ -> listen(11) }
        val old = late(12, now - 9000)
        patch(history, "limitMb", returnValue = 1) { patch(history, "ROW_BYTES", 333_333) {
            assertEqual(history.prune(), 1)
        } }
        assertEqual(ids(), n.reversed())
        assertNotIn(old, ids())
    }
}


class LastChangesTest : Home() {
    @Test fun test_a_like_and_an_unlike_leave_their_time() {
        val sam = profiles.add("Sam")
        userdata.setLike("track", 11, true)
        val liked = now
        now += 100.0
        profiles.use(sam) {
            userdata.setLike("album", 2, true)
            now += 100.0
            userdata.setLike("album", 2, false)
        }
        assertEqual(changes(), mutableMapOf(listOf("track", "main", "F1/01.flac", "") to liked, listOf("album", sam, key(2), "") to now))
    }

    @Test fun test_only_the_tags_that_changed() {
        userdata.setAlbumTags(1, listOf("Evening", "Rain"))
        val first = now
        now += 100.0
        userdata.setAlbumTags(1, listOf("Evening", "Loud"))
        val tag = { t: String -> listOf<Any?>("tag", "", key(1), t) }
        assertEqual(changes(), mapOf(tag("evening") to first, tag("rain") to now, tag("loud") to now))
    }

    @Test fun test_a_clock_set_back_does_not_take_a_change_back_in_time() {
        userdata.setLike("track", 11, true)
        val at = now
        now -= 500.0
        userdata.setLike("track", 11, false)
        assertEqual(changes().values.toList(), listOf(at))
    }

    @Test fun test_a_removed_profile_leaves_none() {
        val sam = profiles.add("Sam")
        profiles.use(sam) {
            userdata.setLike("track", 11, true)
            userdata.setLike("track", 11, false)
        }
        profiles.remove(sam)
        assertEqual(changes(), dictOf())
    }
}


class OldNamesTest : Home() {
    fun move(tracks: Map<String, String>? = null, albums: Map<String, List<String>>? = null) {
        database.lock().hold {
            val c = database.conn()
            if (!tracks.isNullOrEmpty()) {
                userdata.moveTracks(c, tracks)
            }
            if (!albums.isNullOrEmpty()) {
                userdata.moveAlbumKeys(c, albums.entries.associate { (old, news) -> old to news.toSet() })
            }
            c.commit()
        }
    }

    @Test fun test_the_times_go_along_and_the_old_name_is_kept() {
        userdata.setLike("track", 11, true)
        userdata.setLike("album", 1, false)
        userdata.setAlbumTags(1, listOf("Rain"))
        move(mapOf("F1/01.flac" to "New/01.flac"), mapOf(key(1) to listOf("New")))
        assertEqual(changes().keys.map { k -> k.take(3) }.toSet(), setOf(listOf("track", "main", "New/01.flac"), listOf("album", "main", "New"), listOf("tag", "", "New")))
        assertEqual(oldNames(), mutableSetOf(Triple("track", "F1/01.flac", "New/01.flac"), Triple("album", key(1), "New")))
    }

    @Test fun test_moved_twice_the_first_name_leads_to_the_last() {
        move(mapOf("a" to "b"), mapOf("A" to listOf("B")))
        move(mapOf("b" to "c"), mapOf("B" to listOf("C")))
        assertEqual(oldNames(), mutableSetOf(Triple("track", "a", "c"), Triple("track", "b", "c"), Triple("album", "A", "C"), Triple("album", "B", "C")))
    }

    @Test fun test_moved_there_and_back() {
        move(mapOf("a" to "b"))
        move(mapOf("b" to "a"))
        assertEqual(oldNames(), mutableSetOf(Triple("track", "b", "a"), Triple("track", "a", "a")))
    }

    @Test fun test_another_one_takes_the_name() {
        move(mapOf("a" to "b"))
        val first = now
        now += 10.0
        move(mapOf("x" to "a"))
        assertEqual(oldNames(), mutableSetOf(Triple("track", "a", "b"), Triple("track", "x", "a")), "what was said of a before leads to b")
        now += 10.0
        move(mapOf("a" to "y"))
        val at = database.query("SELECT * FROM u.old_names").associate { r -> Pair(r["old"], r["new"]) to r["at"] }.toMutableMap()
        assertEqual(at, mutableMapOf(Pair("a", "b") to first, Pair("x", "y") to first + 10, Pair("a", "y") to now))
    }

    @Test fun test_a_name_given_up_twice_for_the_same_one() {
        val first = now + 10
        for (moves in listOf(mapOf("a" to "g"), mapOf("x" to "a"), mapOf("a" to "h"), mapOf("g" to "a"), mapOf("a" to "k"))) {
            now += 10.0
            move(moves)
        }
        val rows = database.query("SELECT * FROM u.old_names WHERE old = 'a'").map { r -> Pair(r["new"], r["at"]) }.toMutableSet()
        assertEqual(rows, mutableSetOf(Pair("k", first), Pair("h", first + 20), Pair("k", first + 40)))
    }

    @Test fun test_two_change_names_with_each_other() {
        move(mapOf("a" to "b", "b" to "a"))
        assertEqual(oldNames(), mutableSetOf(Triple("track", "a", "b"), Triple("track", "b", "a")))
        val first = now
        now += 10.0
        move(mapOf("a" to "b", "b" to "a"))
        val at = database.query("SELECT * FROM u.old_names").associate { r -> Pair(r["old"], r["new"]) to r["at"] }.toMutableMap()
        assertEqual(Pair(at[Pair("a", "a")]!!, at[Pair("b", "b")]!!), Pair(first, first), "what was said of a before leads to a again")
    }

    @Test fun test_an_album_split_in_two_has_both() {
        userdata.setLike("album", 1, true)
        move(albums = mapOf(key(1) to listOf("X", "Y")))
        assertEqual(oldNames(), mutableSetOf(Triple("album", key(1), "X"), Triple("album", key(1), "Y")))
        assertEqual(changes().keys.map { k -> k[2] }.toSet(), mutableSetOf("X", "Y"))
    }

    @Test fun test_where_both_have_a_time_the_later_one_stays() {
        userdata.setLike("track", 11, true)
        now += 50.0
        userdata.setLike("track", 12, false)
        move(mapOf("F1/01.flac" to "F1/02.flac"))
        assertEqual(changes(), mutableMapOf(listOf("track", "main", "F1/02.flac", "") to now))
    }

    @Test fun test_forgotten_after_a_year() {
        move(mapOf("a" to "b"))
        now += (userdata.OLD_NAMES_DAYS + 1) * 86400
        move(mapOf("c" to "d"))
        assertEqual(oldNames(), mutableSetOf(Triple("track", "c", "d")))
    }

    @Test fun test_accents_spelled_the_other_way() {
        val c = database.conn()
        c.execute("UPDATE tracks SET path = 'F1/é.flac' WHERE id = 11")
        userdata.setLike("track", 11, false)
        c.execute("UPDATE tracks SET path = 'F1/e\u0301.flac' WHERE id = 11")
        spelling.followFiles()
        assertEqual(changes().keys.map { k -> k[2] }.toSet(), mutableSetOf("F1/e\u0301.flac"))
    }

    @Test fun test_an_albums_accents_too_and_the_later_time_stays() {
        val c = database.conn(); val one = "é"; val other = "e\u0301"
        for (k in listOf(other, one)) {
            now += 10.0
            c.execute("UPDATE albums SET key = ? WHERE id = 1", k)
            userdata.setLike("album", 1, false)
        }
        c.execute("UPDATE albums SET key = ? WHERE id = 1", other)
        spelling.followAlbums()
        assertEqual(changes(), mutableMapOf(listOf("album", "main", other, "") to now))
    }

    @Test fun test_an_album_that_a_track_left_keeps_its_own() {
        userdata.setLike("album", 1, true)
        database.lock().hold {
            userdata.moveAlbumKeys(database.conn(), mapOf(key(1) to setOf("X")), mapOf("F1/01.flac" to "X"), alive = setOf(key(1)))
            database.conn().commit()
        }
        assertEqual(Pair(changes().keys.map { k -> k[2] }.toSet(), oldNames()), Pair(setOf(key(1)), setOf<Any?>()))
    }
}


/** A page or a client that plays goes silent: for two minutes the server takes it as playing, but nothing more of it is heard. */
open class SilentClientTest : TestCase() {
    // its library and its tidying up are used here, not its tests: Python takes PlayerLogicTest's tests out, which a
    // class of JUnit cannot, so it is not its child here
    companion object {
        @BeforeClass @JvmStatic fun setUpClass() = test_player_logic.PlayerLogicTest.setUpClass()

        @AfterClass @JvmStatic fun tearDownClass() = test_player_logic.PlayerLogicTest.tearDownClass()
    }

    lateinit var dev: browser.BrowserDevice
    lateinit var pl: player.Player
    var now: Double = 0.0

    override fun setUp() {
        now = time.time()
        val p = patcher(time, "time", { now })
        p.start()
        addCleanup { p.stop() }
        database.conn().execute("DELETE FROM u.listens /* every profile */")
        database.conn().execute("DELETE FROM u.plays /* every profile */")
        dev = browser.BrowserDevice("client-of-the-test", "A client")
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        dev.sync("t", dictOf(), claim = true)
        pl = player.Player(poll = false)
        pl.select(dev.udn)
        pl.playTracks(listOf(1, 2, 3), 0)
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.pop(dev.udn, null)
        }
    }

    fun second(position: Int? = null, state: String = "PLAYING", passed: Double = 1.0) {
        now += passed
        if (position != null) {
            dev.sync("t", dictOf("cmd" to dev.cmd, "uri" to dev.uri, "state" to state, "position" to position, "duration" to 200))
        }
        pl._poll()
    }

    fun heard(): Dict {
        pl._closeListen("stopped")
        return database.query("SELECT listened, position FROM u.listens /* every profile */")[0]
    }

    fun plays(): Any? {
        return database.query("SELECT COUNT(*) AS n FROM u.plays /* every profile */")[0]["n"]
    }

    @Test fun test_what_it_did_not_say_is_not_heard() {
        for (s in 0 until 61) {
            second(s)
        }
        for (_ in 0 until 110) {
            second()  // not a word
        }
        assertEqual(plays(), 0, "60 seconds of 200 are no play")
        assertEqual(heard(), dictOf("listened" to 60, "position" to 60))
    }

    @Test fun test_it_comes_back_and_had_played_on() {
        for (s in 0 until 31) {
            second(s)
        }
        for (_ in 0 until 79) {
            second()
        }
        second(110)
        assertEqual(plays(), 1, "110 seconds of 200")
        assertEqual(heard()["listened"], 110)
    }

    @Test fun test_it_comes_back_and_had_stood_still() {
        for (s in 0 until 31) {
            second(s)
        }
        for (_ in 0 until 79) {
            second()
        }
        second(31)
        assertEqual(heard()["listened"], 31)
    }

    @Test fun test_it_went_on_to_the_next_track_meanwhile() {
        for (s in 0 until 96) {
            second(s)
        }
        assertEqual(plays(), 0)
        val goingOn = dev.nextUri
        assertTrue(goingOn)
        for (_ in 0 until 114) {
            second()
        }
        now += 1.0  // 115 seconds: 105 to the end, 10 of the next
        dev.sync("t", dictOf("cmd" to dev.cmd, "uri" to goingOn, "state" to "PLAYING", "position" to 10, "duration" to 200))
        pl._poll()
        assertEqual(plays(), 1, "the first was heard to its end")
        pl._closeListen("stopped")
        val rows = database.query("SELECT listened, position, outcome FROM u.listens /* every profile */ ORDER BY id")
        assertEqual(rows.map { r -> listOf(r["listened"], r["position"], r["outcome"]) }, listOf(listOf(200, 200, "finished"), listOf(10, 10, "stopped")))
    }

    @Test fun test_it_paused_at_the_end_of_the_silence() {
        for (s in 0 until 56) {
            second(s)
        }
        for (_ in 0 until 59) {
            second()
        }
        second(115, "PAUSED_PLAYBACK")
        assertEqual(plays(), 1)
        for (_ in 0 until 5) {
            second(115, "PAUSED_PLAYBACK")
        }
        assertEqual(heard(), dictOf("listened" to 115, "position" to 115))
    }

    @Test fun test_the_last_track_ended_in_the_silence() {
        for (s in 0 until 96) {
            second(s)
        }
        for (_ in 0 until 104) {
            second()
        }
        second(200, "ENDED")
        assertEqual(plays(), 1)
        assertEqual(database.query("SELECT outcome, listened FROM u.listens /* every profile */")[0], dictOf("outcome" to "finished", "listened" to 200))
    }

    @Test fun test_a_page_that_speaks_once_a_minute_loses_nothing() {
        var at = 0.0; var uri = dev.uri
        for (s in 1 until 451) {
            now += 1.0
            at += 1.0
            if (at >= 200.0 && truthy(dev.nextUri) && dev.nextUri != uri) {
                at = 0.0; uri = dev.nextUri
            }
            if (s.mod(60) == 0 || s < 5 || at == 0.0) {
                dev.sync("t", dictOf("cmd" to dev.cmd, "uri" to uri, "state" to "PLAYING", "position" to at, "duration" to 200))
            }
            pl._poll()
        }
        assertEqual(plays(), 2)
        pl._closeListen("stopped")
        val heard = database.query("SELECT listened FROM u.listens /* every profile */ ORDER BY id").map { r -> r["listened"] }
        assertAlmostEqual(heard.sumOf { (it as Number).toDouble() }, 420, delta = 1, msg = str(heard))
    }

    @Test fun test_the_same_track_again_in_the_silence() {
        pl.setRepeat("one")
        for (s in 0 until 151) {
            second(s)
        }
        for (_ in 0 until 59) {
            second()
        }
        second(10)
        assertEqual(heard()["listened"], 210)
    }

    @Test fun test_standing_still_is_not_the_same_track_again() {
        pl.setRepeat("one")
        for (s in 0 until 31) {
            second(s)
        }
        for (_ in 0 until 79) {
            second()
        }
        second(29, "PAUSED_PLAYBACK")
        assertEqual(Pair(plays(), heard()["listened"]), Pair(0, 30))
    }

    @Test fun test_a_track_that_goes_on_part_way_after_a_silence() {
        for (s in 0 until 6) {
            second(s)
        }
        pl.stop()
        now += 100.0
        pl.playTracks(listOf(3), 0)
        pl.seek(150.0)
        dev.sync("t", dictOf("cmd" to dev.cmd, "uri" to dev.uri, "state" to "PLAYING", "position" to 150, "duration" to 200))
        pl._poll()
        assertEqual(plays(), 0, "nobody heard the first 150 seconds")
    }

    @Test fun test_a_pause_is_not_heard() {
        for (s in 0 until 31) {
            second(s)
        }
        for (_ in 0 until 20) {
            second(30, "PAUSED_PLAYBACK")
        }
        for (s in 31 until 41) {
            second(s)
        }
        assertEqual(heard()["listened"], 40)
    }
}

