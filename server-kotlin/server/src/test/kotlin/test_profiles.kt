/** Profiles (server/profiles.py): the one migration of user.db, each profile's likes, plays and listens apart, shared tags
 * that remember who added them, queue entries that know who put them there, and the profile a request is about. */
package test_profiles

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.*
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

val SERVER = Path(__test__).resolve().parent.parent / "kotlin/server/src/main/kotlin/server"
val SCHEMA_CHANGES = listOf("CREATE", "ALTER TABLE", "DROP TABLE")  // the migration and the schemas: no rows read or written

// user.db as version 0.9 left it: the tables of before profiles, the old plays already copied into the history
val OLD_USER_DB = "\nCREATE TABLE album_tags (album_key TEXT NOT NULL, tag TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY (album_key, tag));\nCREATE TABLE likes (kind TEXT NOT NULL CHECK (kind IN ('album', 'track')), key TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY (kind, key));\nCREATE TABLE plays (id INTEGER PRIMARY KEY, track_path TEXT NOT NULL, album_key TEXT NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL,\n    album TEXT NOT NULL, duration REAL NOT NULL, played_at REAL NOT NULL, renderer TEXT NOT NULL DEFAULT '');\nINSERT INTO album_tags VALUES ('A\u001fa', 'late night', 5);\nINSERT INTO likes VALUES ('album', 'A\u001fa', 1), ('track', 'A/01.flac', 2);\nINSERT INTO plays VALUES (1, 'A/01.flac', 'A\u001fa', 'Song 1', 'Artist', 'Album', 200, 100, 'Living room');\nPRAGMA user_version = 1;\n"


/** Every string of the code (adjacent literals are one string; an f-string's literal parts), docstrings left out.
 * Of the Kotlin code: literals joined by "+" are one, of a template the literal parts, each with the line it begins on. */
fun _sqlTexts(code: String): List<Pair<Int, String>> {
    val texts = mutableListOf<Pair<Int, String>>()
    var at = 0
    var line = 1

    fun step(n: Int = 1) {
        repeat(n) {
            if (code[at] == '\n') line++
            at++
        }
    }

    /** Past blanks and comments. */
    fun blanks() {
        while (at < code.length) {
            if (code[at].isWhitespace()) {
                step()
            } else if (code.startsWith("//", at)) {
                while (at < code.length && code[at] != '\n') step()
            } else if (code.startsWith("/*", at)) {
                var depth = 0
                do {
                    if (code.startsWith("/*", at)) {
                        depth++; step(2)
                    } else if (code.startsWith("*/", at)) {
                        depth--; step(2)
                    } else {
                        step()
                    }
                } while (depth > 0 && at < code.length)
            } else {
                return
            }
        }
    }

    fun code(until: Char?) {
        var depth = 0

        fun string(): String {
            val raw = code.startsWith("\"\"\"", at)
            val end = if (raw) "\"\"\"" else "\""
            step(end.length)
            val said = StringBuilder()
            while (!code.startsWith(end, at) || raw && code.startsWith("\"\"\"\"", at)) {  // of four quotes the first is said
                if (!raw && code[at] == '\\') {
                    said.append(code, at, at + 2); step(2)
                } else if (code.startsWith("\${", at)) {
                    step(2)
                    code('}')
                    step()
                } else {
                    said.append(code[at]); step()
                }
            }
            step(end.length)
            return said.toString()
        }

        while (at < code.length) {
            blanks()
            if (at >= code.length) return
            val c = code[at]
            if (c == until && depth == 0) return
            if (c == '"') {
                val began = line
                val said = StringBuilder(string())
                while (true) {
                    val back = Pair(at, line)
                    blanks()
                    if (at < code.length && code[at] == '+') {
                        step(); blanks()
                        if (at < code.length && code[at] == '"') {
                            said.append(string())
                            continue
                        }
                    }
                    at = back.first; line = back.second
                    break
                }
                texts.add(Pair(began, said.toString()))
            } else if (c == '\'') {
                step()
                while (code[at] != '\'') step(if (code[at] == '\\') 2 else 1)
                step()
            } else {
                if (c == '{') depth++
                if (c == '}') depth--
                step()
            }
        }
    }

    code(null)
    return texts
}


class EveryQueryNamesTheProfileTest : TestCase() {
    /** A query that forgets the profile mixes people up: each one names it (wax_profile(), a profile column, or
     * /* every profile */ when it is meant for all). Schema changes are the exception. */
    @Test fun test_sql_on_likes_plays_and_listens_names_the_profile() {
        val missing = mutableListOf<Any?>()
        var looked = 0
        for (f in SERVER.rglob("*.kt").sorted()) {
            for ((line, text) in _sqlTexts(f.readText(encoding = "utf-8"))) {
                if (!listOf(
                            "u.likes",
                            "u.plays",
                            "u.listens",
                            "u.playlists",
                            "u.podcast_follows",
                            "u.podcast_places",
                            "u.podcast_heard",
                            "u.podcast_likes",
                            "u.podcast_marks",
                        ).any { t -> t in text }
                    || SCHEMA_CHANGES.any { text.startsWith(it) }
                    || "CREATE TABLE" in text) {
                    continue
                }
                looked++
                if ("profile" !in text) {
                    missing.add("${s(f.relativeTo(SERVER.parent))}:$line: ${text.cut(0, 90)}")
                }
            }
        }
        assertGreater(looked, 50, "the queries were found")
        assertEqual(missing, listOf<Any?>())
    }
}


class MigrationTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        root = Path(tmp.name)
        val c = sqlite3.connect(str(root / "user.db"))
        c.executescript(OLD_USER_DB)
        c.close()
    }

    override fun tearDown() {
        database.conn().close()
        database._conn = null
        profiles._known = mutableSetOf(profiles.MAIN)
        tmp.cleanup()
    }

    fun userDb(sql: String): List<sqlite3.Row> {
        val c = sqlite3.connect(str(root / "user.db"))
        try {
            return c.execute(sql).fetchall()
        } finally {
            c.close()
        }
    }

    @Test fun test_everything_of_before_becomes_the_first_profiles() {
        database.connect(root / "library.db", root / "user.db")
        assertEqual(userDb("PRAGMA user_version"), listOf(listOf(2)))
        assertEqual(userDb("SELECT profile, kind, key, created FROM likes ORDER BY created"), listOf(listOf("main", "album", "A\u001fa", 1), listOf("main", "track", "A/01.flac", 2)),
        )
        assertEqual(userDb("SELECT profile, listen_id FROM plays"), listOf(Pair("main", null)))
        assertEqual(userDb("SELECT tag, created, added_by FROM album_tags"), listOf(Triple("late night", 5, "main")))
        val pk = userDb("PRAGMA table_info(likes)").sortedBy { r -> long(r[5]) }.filter { r -> truthy(r[5]) }.map { r -> r[1] }
        assertEqual(pk, listOf("profile", "kind", "key"))  // one like of each album per person
        assertEqual(profiles.allProfiles(), listOf(dictOf("id" to "main", "name" to "Me", "color" to "sand", "can_edit" to true, "place" to 0)))
        assertEqual(userDb("PRAGMA integrity_check"), listOf(listOf("ok")))
    }

    @Test fun test_it_runs_once() {
        database.connect(root / "library.db", root / "user.db")
        val before = userDb("SELECT * FROM likes ORDER BY key")
        database.connect(root / "library.db", root / "user.db")
        assertEqual(userDb("SELECT * FROM likes ORDER BY key"), before)
        assertEqual(userDb("SELECT COUNT(*) FROM profiles"), listOf(listOf(1)))
    }

    @Test fun test_stopped_half_way_the_file_is_as_it_was() {
        val real = profiles::_migrate

        fun half(c: sqlite3.Connection) {
            c.execute("ALTER TABLE u.plays ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
            throw OSError("power cut")
        }

        patch(profiles, "_migrate", ::half) { assertRaises<OSError> {
            database.connect(root / "library.db", root / "user.db")
        } }
        database.conn().close()
        database._conn = null
        assertEqual(userDb("PRAGMA user_version"), listOf(listOf(1)))
        assertEqual(userDb("PRAGMA table_info(plays)").map { r -> r[1] }.last(), "renderer")
        assertEqual(userDb("PRAGMA table_info(likes)").map { r -> r[1] }, listOf("kind", "key", "created"))
        assertEqual(profiles::_migrate, real)  // one method, as it was: what stood in for it is gone
        database.connect(root / "library.db", root / "user.db")  // the next start does it all
        assertEqual(userDb("PRAGMA user_version"), listOf(listOf(2)))
    }

    /** 0.9 writes rows without naming anyone: they are the first profile's. */
    @Test fun test_the_older_version_can_still_write() {
        database.connect(root / "library.db", root / "user.db")
        val c = sqlite3.connect(str(root / "user.db"))
        c.execute("INSERT OR IGNORE INTO likes (kind, key, created) VALUES ('track', 'A/02.flac', 3)")
        c.execute("INSERT INTO plays (track_path, album_key, title, artist, album, duration, played_at) VALUES ('A/02.flac', 'k', 't', 'a', 'b', 9, 1)")
        c.execute("DELETE FROM album_tags WHERE album_key = 'A\u001fa'")
        c.execute("INSERT INTO album_tags (album_key, tag, created) VALUES ('A\u001fa', 'calm', 6)")
        c.commit()
        c.close()
        assertEqual(userDb("SELECT profile FROM likes WHERE key = 'A/02.flac'"), listOf(listOf("main")))
        assertEqual(userDb("SELECT profile FROM plays WHERE track_path = 'A/02.flac'"), listOf(listOf("main")))
        assertEqual(userDb("SELECT added_by FROM album_tags"), listOf(listOf("main")))
    }

    @Test fun test_a_new_install() {
        (root / "user.db").unlink()
        database.connect(root / "library.db", root / "user.db")
        assertEqual(userDb("PRAGMA user_version"), listOf(listOf(2)))
        assertIn("profile", userDb("PRAGMA table_info(listens)").map { r -> r[1] })
    }
}


/** One album of three tracks, the first profile and Sam's. */
open class Library : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Triple<String, Path, Double>

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = Triple(config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
        config.PUBLIC_HOST = "127.0.0.1"; renderers.SETTINGS_FILE = root / "settings.json"
        player.POLL_SECONDS = 3600.0
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in listOf(1, 2, 3)) {
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, codec, sample_rate, bits)" +
                " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1, 'flac', 44100, 16)",
                n, "A/0$n.flac", "Song $n", n,
            )
        }
        c.execute("INSERT INTO u.profiles (id, name, created) VALUES ('sam', 'Sam', 1)")
        c.commit()
        profiles._reload(c)
    }

    override fun tearDown() {
        config.PUBLIC_HOST = saved.first; renderers.SETTINGS_FILE = saved.second; player.POLL_SECONDS = saved.third
        profiles._known = mutableSetOf(profiles.MAIN)
        tmp.cleanup()
    }
}


class ApartTest : Library() {
    @Test fun test_likes() {
        userdata.setLike("album", 1, true)
        profiles.use("sam") {
            assertFalse(database.getAlbum(1)["liked"])
            userdata.setLike("track", 2, true)
            userdata.setLike("album", 1, true)
            userdata.setLike("album", 1, false)
            assertEqual(userdata.likedTracks().map { t -> t["id"] }, listOf(2))
        }
        assertTrue(database.getAlbum(1)["liked"])  // Sam's unlike left the first profile's like
        assertEqual(userdata.likedTracks(), listOf<Any?>())
        assertEqual(database.getAlbum(1)["tracks"].map { t -> t["liked"] }, listOf(0, 0, 0))
    }

    @Test fun test_plays_listens_and_stats() {
        userdata.recordPlay(1, "Kitchen", "sam")
        val listen = history.openListen(2, 0.0, "Kitchen", "sam")
        history.updateListen(listen!!, 120.0, 120.0, true, "stopped")
        assertEqual(database.getAlbum(1)["plays"], 0)
        assertEqual(history.page()["items"], listOf<Any?>())
        assertEqual(history.resumePoint(2), 0.0)
        assertEqual(userdata.stats().dict("totals")["plays"], 0)
        profiles.use("sam") {
            assertEqual(database.getAlbum(1)["plays"], 1)
            assertEqual(history.page()["items"].map { r -> r["title"] }, listOf("Song 2"))
            assertEqual(userdata.stats().dict("totals")["plays"], 1)
            assertEqual(database.listTracks(sort = "plays", desc = true).list<Any?>("tracks")[0]["plays"], 1)
        }
        assertEqual(history.resumePoint(2, "sam"), 120)
    }

    @Test fun test_the_size_limit_is_for_each_profile() {
        for (_ in 0 until 5) {
            history.openListen(1, 0.0, "", profiles.MAIN)
        }
        history.openListen(1, 0.0, "", "sam")
        patch(history, "ROW_BYTES", 500_000) { patch(history, "limitMb", returnValue = 1) {
            assertEqual(history.prune(), 3)  // two kept for each: Sam's one listen is not pushed out
        } }
        assertEqual(
            database.query("SELECT profile, COUNT(*) AS n FROM u.listens GROUP BY profile ORDER BY profile"),
            listOf(dictOf("profile" to "main", "n" to 2), dictOf("profile" to "sam", "n" to 1)),
        )
    }

    @Test fun test_tags_are_shared_and_remember_who_added_them() {
        userdata.setAlbumTags(1, listOf("late night"))
        profiles.use("sam") {
            userdata.setAlbumTags(1, listOf("late night", "road trip"))
        }
        assertEqual(database.getAlbum(1)["tags"], listOf("late night", "road trip"))
        val rows = database.query("SELECT tag, added_by FROM u.album_tags ORDER BY tag")
        assertEqual(rows, listOf(dictOf("tag" to "late night", "added_by" to "main"), dictOf("tag" to "road trip", "added_by" to "sam")))
    }

    @Test fun test_a_group_of_discs_is_liked_by_each_person_who_liked_a_disc() {
        val c = database.conn()
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('sam', 'album', 'D2', 1)")
        c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES ('D2', 'calm', 1, 'sam')")
        val inherited = albumsets._takeIn(c, "s1", listOf("D1", "D2"), dictOf("liked" to true))  // liked before profiles: the first profile
        val key = albumsets.setKey("s1")
        assertEqual(inherited["liked"], listOf("main", "sam"))
        assertEqual(albumsets._likers(c, key), mutableSetOf("sam"))
        assertEqual(c.execute("SELECT added_by FROM u.album_tags WHERE album_key = ?", key).fetchall()[0][0], "sam")
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('main', 'album', ?, 1)", key)
        albumsets._giveBack(c, "s1", listOf("D1"), dictOf("liked" to mutableListOf("sam")))  // the first profile liked the group itself: its discs get the like
        assertEqual(albumsets._likers(c, "D1"), mutableSetOf("main"))
    }
}


class QueueTest : Library() {
    lateinit var dev: ScriptedRenderer
    lateinit var pl: player.Player
    var clock: Double = 0.0
    override fun setUp() {
        super.setUp()
        dev = ScriptedRenderer()
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")
        pl = player.Player(poll = false)
        pl.select(dev.udn as String)
        clock = 1_000_000.0
        val patcher = patcher(time, "time", sideEffect = { clock })
        patcher.start()
        addCleanup { patcher.stop() }
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.pop(dev.udn, null)
        }
        super.tearDown()
    }

    fun playFor(seconds: Int) {
        for (i in 0 until seconds) {
            clock += 1.0
            dev.transport = "PLAYING"; dev.rel = i + 1; dev.dur = 200
            pl._poll()
        }
    }

    @Test fun test_a_track_counts_for_the_one_who_queued_it() {
        pl.playTracks(listOf(1), 0)
        profiles.use("sam") {
            pl.add(listOf(2))
        }
        assertEqual(pl.queue.map { e -> e.by }, listOf("main", "sam"))
        playFor(110)
        pl.next()
        playFor(110)
        val rows = database.query(
            "SELECT l.title, l.profile, p.profile AS play_profile, p.listen_id = l.id AS linked" +
            " FROM u.listens l JOIN u.plays p ON p.track_path = l.track_path ORDER BY l.id",
        )
        assertEqual(
            rows,
            listOf(
                dictOf("title" to "Song 1", "profile" to "main", "play_profile" to "main", "linked" to 1),
                dictOf("title" to "Song 2", "profile" to "sam", "play_profile" to "sam", "linked" to 1),
            ),
        )
    }

    @Test fun test_the_queue_file_keeps_who_queued_what() {
        with_(tempfile.TemporaryDirectory()) { d ->
            val f = Path(d) / "queue.json"
            pl.queueFile = f
            pl.playTracks(listOf(1), 0)
            profiles.use("sam") {
                pl.add(listOf(2, 3))
            }
            pl._saveQueue()
            assertEqual(json.loads(f.readText())["by"], listOf("main", "sam", "sam"))
            val again = player.Player(queueFile = f, poll = false)
            assertEqual(again.queue.map { e -> e.by }, listOf("main", "sam", "sam"))
            val saved = json.loads(f.readText()) as Dict
            saved["by"] = mutableListOf("main", "gone", "sam")  // a profile deleted since
            f.writeText(json.dumps(saved))
            assertEqual(player.Player(queueFile = f, poll = false).queue.map { e -> e.by }, listOf("main", "main", "sam"))
            saved.pop("by")  // a queue file from before profiles
            f.writeText(json.dumps(saved))
            assertEqual(player.Player(queueFile = f, poll = false).queue.map { e -> e.by }, listOf("main", "main", "main"))
        }
    }

    @Test fun test_play_on_a_queue_that_is_over_makes_it_theirs() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(60)
        profiles.use("sam") {
            pl.seek(20.0)  // while it plays: still the one who queued it
        }
        assertEqual(pl.queue.map { e -> e.by }, listOf("main") * 3)
        pl.jump(1)
        playFor(80)
        pl.stop()
        dev.transport = "STOPPED"
        pl._poll()
        lateinit var seek: Mock
        profiles.use("sam") { patch(pl, "_seekOncePlaying") { mocked ->
            seek = mocked
            pl.resume()
        } }
        seek.assertCalledOnceWith(80)  // from where it stopped for the first one
        assertEqual(pl.queue.map { e -> e.by }, listOf("main", "sam", "sam"))
        playFor(30)
        assertEqual(history.page()["items"].map { r -> r["title"] }, listOf("Song 2", "Song 1"))
        profiles.use("sam") {
            assertEqual(history.page()["items"].map { r -> Pair(r["title"], r["outcome"]) }, listOf(Pair("Song 2", "playing")))
        }
    }

    /** The first profile's queue of three, its music stopped in the track `start`. */
    fun over(start: Int = 1, repeat: String = "off") {
        pl.repeat = repeat
        pl.playTracks(listOf(1, 2, 3), start)
        playFor(60)
        pl.stop()
        dev.transport = "STOPPED"
        pl._poll()
    }

    fun owners(): Any? {
        return pl.queue.map { e -> e.by }
    }

    @Test fun test_whatever_the_button_a_queue_that_is_over_is_theirs() {
        over()
        val listen = history.page().list<Any?>("items")[0]["id"]
        profiles.use("sam") {
            pl.next()
        }
        assertEqual(owners(), listOf("main", "main", "sam"))
        over()
        pl.position = 0.0
        profiles.use("sam") {
            pl.previous()
        }
        assertEqual(owners(), listOf("sam") * 3)
        over(start = 0)
        pl.position = 0.0
        profiles.use("sam") { patch(history, "previousPlayable", returnValue = dictOf("id" to listen, "track_id" to 2)) {
            pl.previous()  // before the start of the queue: on into the history
        } }
        assertEqual(owners(), listOf("sam") * 4)
        over()
        profiles.use("sam") {
            pl.playHistory(history.openListen(1, 0.0, "Scripted", "sam")!!)
        }
        assertEqual(owners(), listOf("main", "main", "sam", "sam"))
    }

    @Test fun test_a_track_picked_while_it_plays_is_theirs_and_what_follows() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(60)
        profiles.use("sam") {
            pl.next()
            assertEqual(owners(), listOf("main", "sam", "sam"))
            playFor(60)
            assertEqual(history.page()["items"].map { r -> r["title"] }, listOf("Song 2"))
        }
        assertEqual(history.page()["items"].map { r -> Pair(r["title"], r["outcome"]) }, listOf(Pair("Song 1", "skipped")))
        profiles.use("sam") {
            pl.position = 0.0
            pl.previous()  // back in music that is theirs
        }
        assertEqual(owners(), listOf("sam") * 3)
    }

    @Test fun test_a_track_that_cannot_be_played_is_skipped_by_nobody() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(5)
        profiles.use("sam") {
            pl.next(skipped = true)
            assertEqual(owners(), listOf("main") * 3)
            dev.error = "This track could not be played"  // as a client says it, before it skips
            pl.next()
        }
        assertEqual(owners(), listOf("main") * 3)
    }

    @Test fun test_when_several_people_queued_each_keeps_their_own() {
        pl.playTracks(listOf(1, 2), 0)
        profiles.use("sam") {
            pl.add(listOf(3), "end")
        }
        playFor(60)
        profiles.use("sam") {
            pl.next()
            assertEqual(owners(), listOf("main", "main", "sam"))
        }
        pl.jump(2)
        assertEqual(owners(), listOf("main", "main", "sam"))
        pl.playTracks(listOf(1, 2), 0)
        profiles.use("sam") {
            pl.add(listOf(3), "next")
        }
        playFor(10)
        profiles.use("sam") {
            pl.jump(2)  // past their own one
        }
        assertEqual(owners(), listOf("main", "sam", "main"))
    }

    @Test fun test_a_picked_track_the_device_refuses_stays_and_goes_on_counting() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(30)
        profiles.use("sam") { patch(dev, "call", sideEffect = UpnpError("no")) { assertRaises<UpnpError> {
            pl.next()
        } } }
        assertEqual(owners(), listOf("main") * 3)
        playFor(60)
        assertEqual(len(history.page()["items"]), 1)
    }

    @Test fun test_a_queue_that_repeats_is_theirs_from_its_start() {
        for ((repeat, owners) in listOf(Pair("all", listOf("sam") * 3), Pair("off", listOf("main", "sam", "sam")))) {
            subTest("repeat" to repeat) { patch(pl, "_seekOncePlaying") {
                over(repeat = repeat)
                profiles.use("sam") {
                    pl.resume()
                }
                assertEqual(this.owners(), owners)
            } }
        }
    }

    @Test fun test_a_play_the_device_refuses_leaves_the_queue_to_whom_it_was() {
        over()
        val refused = patcher(dev, "call", sideEffect = UpnpError("refused"))
        pl.position = 0.0
        for (button in listOf<() -> Any?>({ pl.resume() }, { pl.next() }, { pl.previous() }, { pl.jump(0) })) {
            profiles.use("sam") { refused.start(); try { assertRaises<UpnpError> {
                button()
            } } finally { refused.stop() } }
            assertEqual(owners(), listOf("main") * 3)
        }
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(5)
        pauseFor(player.PAUSE_ENDS_LISTEN + 5)
        profiles.use("sam") { refused.start(); try { assertRaises<UpnpError> {
            pl.resume()
        } } finally { refused.stop() } }
        assertEqual(owners(), listOf("main") * 3)
    }

    fun pauseFor(seconds: Number) {
        dev.transport = "PAUSED_PLAYBACK"
        pl._poll()
        clock += seconds.toDouble()
        pl._poll()
    }

    @Test fun test_a_short_pause_keeps_the_person_a_long_one_does_not() {
        pl.playTracks(listOf(1, 2), 0)
        playFor(110)  // counted as a play of the first profile
        pauseFor(60)
        profiles.use("sam") {
            pl.resume()
        }
        assertEqual(pl.queue.map { e -> e.by }, listOf("main", "main"))
        playFor(5)
        pauseFor(player.PAUSE_ENDS_LISTEN + 5)
        profiles.use("sam") {
            pl.resume()
        }
        assertEqual(pl.queue.map { e -> e.by }, listOf("sam", "sam"))
        playFor(30)
        profiles.use("sam") {
            assertEqual(history.page()["items"].map { r -> r["outcome"] }, listOf("playing"))
            assertEqual(userdata.stats().dict("totals")["plays"], 0, "what the first one heard of it does not count for Sam")
        }
        assertEqual(userdata.stats().dict("totals")["plays"], 1)
    }

    @Test fun test_incognito_is_each_persons() {
        pl.playTracks(listOf(1), 0)
        profiles.use("sam") {
            pl.add(listOf(2))
            assertTrue(pl.setIncognito(true)["incognito"])
        }
        assertFalse(pl.state()["incognito"])
        playFor(30)  // Sam's incognito does not end or hide what the first profile plays
        assertEqual(history.page()["items"].map { r -> r["outcome"] }, listOf("playing"))
        pl.next()
        playFor(150)
        profiles.use("sam") {
            assertEqual(history.page()["items"], listOf<Any?>())
            pl.setIncognito(false)
        }
        val saved = renderers.loadSettings()
        assertEqual(Pair(saved["incognito"], saved["incognito_profiles"]), Pair(null, dictOf("sam" to false)))
    }

    @Test fun test_what_somebody_chooses_while_another_profile_is_removed_stays() {
        val gone = profiles.add("Gone"); val real = original(renderers, "loadSettings"); val others = mutableListOf<threading.Thread>()
        profiles.keep("incognito", false, gone)

        fun load(): Any? {
            val saved = real()
            if (others.isEmpty()) {  // read by `remove`, and not written yet
                others.add(threading.Thread(target = { profiles.keep("incognito", true, "sam") }))
                others[0].start()
                others[0].join(0.3)
            }
            return saved
        }

        patch(renderers, "loadSettings", ::load) {
            profiles.remove(gone)
            others[0].join()
        }
        assertEqual(renderers.loadSettings()["incognito_profiles"], dictOf("sam" to true))
    }

    @Test fun test_the_state_says_who_it_is_about_and_who_it_counts_for() {
        profiles.use("sam") {
            pl.playTracks(listOf(1, 2), 0)
        }
        val s = pl.state()
        assertEqual(Pair(s["profile"], s["by"]), Pair("main", "sam"))
        assertEqual(pl.queueView()["items"].map { i -> i["by"] }, listOf("sam", "sam"))
        profiles.use("sam") {
            assertEqual(pl.state()["profile"], "sam")
        }
    }

    @Test fun test_what_a_removed_profile_queued_counts_for_the_first_one() {
        val kim = profiles.add("Kim")
        profiles.use(kim) {
            pl.playTracks(listOf(1), 0)
        }
        profiles.remove(kim)
        playFor(110)
        assertEqual(history.page()["items"].map { r -> r["title"] }, listOf("Song 1"))
        assertEqual(userdata.stats().dict("totals")["plays"], 1)
        profiles.use(kim) {  // a page that is still open: told that it is somebody else's now
            assertEqual(pl.state()["profile"], "main")
        }
    }
}


class PeopleTest : Library() {
    fun names(): Any? {
        return profiles.public().map { p -> p["name"] }
    }

    /** As a page shows them. */
    fun shown(): Any? {
        return profiles.public().sortedBy { p -> p.int("place") or { 99 } }.map { p -> p["name"] }
    }

    fun refused(status: Int, do_: () -> Any?) {
        val e = assertRaises<profiles.ProfileError> {
            do_()
        }
        assertEqual(e.status, status)
    }

    /** For the open connections (server/news.py). */
    @Test fun test_each_change_of_them_is_counted() {
        val n = profiles.changes
        val kim = profiles.add("Kim")
        assertEqual(profiles.changes, n + 1)
        profiles.change(kim, dictOf("color" to "leaf"))
        assertEqual(profiles.changes, n + 2)
        profiles.remove(kim)
        assertEqual(profiles.changes, n + 3)
        assertRaises<profiles.ProfileError> {
            profiles.change(kim, dictOf("name" to "Lee"))
        }
        assertEqual(profiles.changes, n + 3)
    }

    @Test fun test_made_and_renamed_nothing_moves() {
        userdata.setLike("album", 1, true)
        val kim = profiles.add("  Kim \n Lee ", "sky")
        profiles.use(kim) {
            assertFalse(database.getAlbum(1)["liked"])
            userdata.setLike("album", 1, true)
        }
        profiles.change(kim, dictOf("name" to "Kim"))
        profiles.change("main", dictOf("name" to "Robin", "color" to "leaf"))
        assertEqual(names(), listOf("Robin", "Sam", "Kim"))
        assertEqual(profiles.public()[2], dictOf("id" to kim, "name" to "Kim", "color" to "sky", "admin" to false, "place" to 0))
        for (who in listOf("main", kim)) {
            profiles.use(who) {
                assertTrue(database.getAlbum(1)["liked"])
            }
        }
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")  // and after a restart
        assertEqual(names(), listOf("Robin", "Sam", "Kim"))
        assertTrue(profiles.exists(kim))
    }

    @Test fun test_names_and_colours() {
        for (name in listOf("", "   ", null, 5, "x".repeat(31))) {
            refused(400) { profiles.add(name) }
        }
        refused(409) { profiles.add("SAM") }
        refused(400) { profiles.add("Kim", "url(evil)") }
        refused(409) { profiles.change("main", dictOf("name" to "Sam")) }
        refused(404) { profiles.change("nobody", dictOf("name" to "Kim")) }
        profiles.change("sam", dictOf("name" to "sam"))  // its own name, written otherwise
        val colors = profiles.public().map { p -> p["color"] }
        profiles.add("Kim")
        assertNotIn(profiles.public()[2]["color"], colors)
        while (len(profiles.public()) < profiles.MOST) {
            profiles.add("Guest ${len(profiles.public())}")
        }
        refused(409) { profiles.add("One more") }
    }

    /** On the screen only: the first one goes on being who a request without a profile is about. */
    @Test fun test_their_order() {
        val kim = profiles.add("Kim")
        val colors = profiles.public().associate { p -> p["id"] to p["color"] }.toMutableMap()
        val n = profiles.changes
        profiles.order(listOf(kim, "main", "sam"))
        assertEqual(Pair(shown(), profiles.changes), Pair(listOf("Kim", "Me", "Sam"), n + 1))
        assertEqual(names(), listOf("Me", "Sam", "Kim"), "clients in use take the first of the list for main")
        assertEqual(profiles.public().associate { p -> p["id"] to p["color"] }.toMutableMap(), colors, "no colour of its own: it keeps the one it was shown in")
        profiles.order(listOf(kim, "main", "sam"))
        assertEqual(profiles.changes, n + 1, "nothing new")
        assertEqual(Pair(profiles.chosen(""), profiles.chosen("nobody")), Pair("main", "main"))
        val lee = profiles.add("Lee")
        assertEqual(shown(), listOf("Kim", "Me", "Sam", "Lee"), "a new one comes last")
        for (ids in listOf(listOf(kim, "main", "sam"), listOf(kim, "main", "sam", lee, lee), listOf(kim, "main", "sam", "nobody"), listOf<Any?>())) {
            refused(409) { profiles.order(ids) }
        }
        for (ids in listOf(null, "main", dictOf("main" to 1), listOf(1, 2, 3, 4), listOf(listOf("main")))) {
            refused(400) { profiles.order(ids) }
        }
        profiles.remove(kim)
        profiles.change("main", dictOf("name" to "Robin"))
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")  // and after a restart
        assertEqual(shown(), listOf("Robin", "Sam", "Lee"))
        profiles.order(listOf(lee, "sam", "main"))
        assertEqual(shown(), listOf("Lee", "Sam", "Robin"))
    }

    @Test fun test_a_table_of_before_the_order_and_a_version_that_knows_none() {
        val c = database.conn()
        c.execute("ALTER TABLE u.profiles DROP COLUMN place")
        profiles.setup(c)
        assertEqual(shown(), listOf("Me", "Sam"))
        profiles.order(listOf("sam", "main"))
        c.execute("INSERT INTO u.profiles (id, name, color, can_edit, created) VALUES ('kim', 'Kim', '', 0, 1)")  // as versions before it write
        profiles.setup(c)
        assertEqual(shown(), listOf("Sam", "Me", "Kim"))
    }

    @Test fun test_only_an_empty_one_goes() {
        refused(409) { profiles.remove("main") }
        for (sql in listOf(
            "INSERT INTO u.likes (profile, kind, key, created) VALUES ('sam', 'track', 'A/01.flac', 1)",
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, profile) VALUES ('p', 'k', 't', 'a', 'b', 9, 1, 'sam')",
        )) {
            database.conn().execute(sql)
            refused(409) { profiles.remove("sam") }
            database.conn().execute("DELETE FROM u.likes /* every profile */")
            database.conn().execute("DELETE FROM u.plays /* every profile */")
        }
        profiles.use("sam") {
            val kept = playlists.create(dictOf("name" to "Mine"))["id"]
            playlists.change(kept as String, "delete", dictOf())
        }
        refused(409) { profiles.remove("sam") }  // it can still come back
        database.conn().execute("UPDATE u.playlists /* every profile */ SET deleted_at = 1")
        playlists.tidy(database.conn())
        profiles.keep("incognito", true, "sam")
        profiles.keep("theme", "pixel", "main")
        profiles.remove("sam")
        assertEqual(names(), listOf("Me"))
        assertEqual(profiles.chosen("sam"), "main")
        assertEqual(renderers.loadSettings(), dictOf("incognito_profiles" to dictOf(), "theme" to "pixel"))
    }

    @Test fun test_what_a_request_writes_after_its_profile_is_removed_is_the_first_ones() {
        val kim = profiles.add("Kim")
        profiles.use(kim) {  // the request had begun
            profiles.remove(kim)
            userdata.setLike("track", 1, true)
        }
        val listen = history.openListen(1, 0.0, "Scripted", kim)
        userdata.recordPlay(1, "Scripted", kim, listen)
        for (table in listOf("likes", "listens", "plays")) {
            subTest(table) {
                assertEqual(database.query("SELECT profile FROM u.$table  /* every profile */"), listOf(dictOf("profile" to "main")))
            }
        }
    }

    @Test fun test_a_theme_each() {
        appearance.setTheme("graphite")
        profiles.use("sam") {
            assertEqual(appearance.theme(), "graphite", "none chosen: the first profile's")
            appearance.choose(dictOf("theme" to "pixel", "meters" to "light"))
            assertEqual(Pair(appearance.theme(), appearance.meters()), Pair("pixel", "light"))
        }
        assertEqual(Pair(appearance.theme(), appearance.meters()), Pair("graphite", "dark"))
        assertEqual(renderers.loadSettings()["theme"], "graphite", "where versions before profiles read it")
    }
}


class RequestTest : Library() {
    lateinit var httpd: http.server.ThreadingHTTPServer
    lateinit var base: String
    override fun setUp() {
        super.setUp()
        userdata.setLike("album", 1, true)
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
    }

    override fun tearDown() {
        httpd.shutdown()
        httpd.serverClose()
        super.tearDown()
    }

    fun liked(headers: Dict? = null, query: String = ""): Any? {
        return with_(urllib.request.urlopen(urllib.request.Request("$base/api/albums/1$query", headers = headers ?: dictOf()))) { r ->
            json.loads(r.read())["liked"]
        }
    }

    @Test fun test_the_page_chooses_the_profile() {
        assertTrue(liked())  // none: the first profile
        assertFalse(liked(dictOf("X-Wax-Profile" to "sam")))
        assertFalse(liked(query = "?profile=sam"))
        assertTrue(liked(dictOf("X-Wax-Profile" to "nobody")))  // not a profile: the first one
        assertEqual(profiles.current(), profiles.MAIN)  // nothing left behind for code outside a request
    }

    fun ask(path: String, body: Any? = null, headers: Dict? = null): List<Any?> {
        val data = if (body == null) null else json.dumps(body).encode()
        val r = urllib.request.Request(base + path, data = data, headers = dictOf("Content-Type" to "application/json", *(headers ?: dictOf()).pairs))
        return try {
            with_(urllib.request.urlopen(r)) { answer ->
                listOf(answer.status, json.loads(answer.read()))
            }
        } catch (e: urllib.error.HTTPError) {
            with_(e) {
                listOf(e.code, json.loads(e.read()))
            }
        }!!
    }

    @Test fun test_the_api() {
        val (status, made) = ask("/api/profiles", dictOf("name" to "Kim", "color" to "rose"))
        val kim = made["made"]
        assertEqual(Pair(status, items(made["profiles"]).last()), Pair(200, dictOf("id" to kim, "name" to "Kim", "color" to "rose", "admin" to false, "place" to 0, "empty" to true)))
        val s = ask("/api/status", headers = dictOf("X-Wax-Profile" to kim))[1]
        assertEqual(Pair(s["profile"], s["profiles"].map { p -> p["name"] }), Pair(kim, listOf("Me", "Sam", "Kim")))
        assertEqual(items(ask("/api/profiles/${s(kim)}", dictOf("name" to "Alex"))[1]["profiles"]).last()["name"], "Alex")
        assertEqual(ask("/api/profiles", dictOf("name" to "alex"))[0], 409)
        assertEqual(ask("/api/profiles", dictOf())[0], 400)
        assertEqual(ask("/api/profiles/nobody", dictOf("name" to "x"))[0], 404)
        val (status_, answer) = ask("/api/profiles/order", dictOf("ids" to mutableListOf("sam", kim, "main")))
        assertEqual(status_, 200)
        for (said in listOf(answer, ask("/api/profiles")[1], ask("/api/status")[1])) {
            assertEqual(said["profiles"].map { p -> Pair(p["id"], p["place"]) }, listOf(Pair("main", 3), Pair("sam", 1), Pair(kim, 2)), "main first, whatever the order")
        }
        assertEqual(ask("/api/profiles/order", dictOf("ids" to mutableListOf("sam")))[0], 409)
        assertEqual(ask("/api/profiles/order", dictOf("ids" to mutableListOf("main", "sam", kim)))[0], 200)
        assertEqual(ask("/api/profiles/${s(kim)}/remove", dictOf(), dictOf("CF-Connecting-IP" to "203.0.113.9"))[0], 403)
        ask("/api/like", dictOf("kind" to "track", "id" to 1, "liked" to true), dictOf("X-Wax-Profile" to kim))
        assertEqual(ask("/api/profiles/${s(kim)}/remove", dictOf())[0], 409)
        ask("/api/like", dictOf("kind" to "track", "id" to 1, "liked" to false), dictOf("X-Wax-Profile" to kim))
        assertEqual(ask("/api/profiles/${s(kim)}/remove", dictOf())[1]["profiles"].map { p -> p["name"] }, listOf("Me", "Sam"))
        assertEqual(ask("/api/status", headers = dictOf("X-Wax-Profile" to kim))[1]["profile"], "main", "the page asks again")
    }
}


/** What is refused leaves the people of the house as they were. */
class RulesTest : Library() {
    fun names(): List<Triple<Any?, Any?, Any?>> {
        return profiles.public().map { p -> Triple(p["name"], p["color"], p["admin"]) }
    }

    fun refused(status: Int, call: () -> Unit) {
        val before = names()
        val e = assertRaises<profiles.ProfileError> {
            call()
        }
        assertEqual(Pair(e.status, names()), Pair(status, before))
    }

    @Test fun test_what_is_no_name_colour_or_admin() {
        for (bad in listOf(null, 5, "", "  \n ", "x".repeat(profiles.NAME_LENGTH + 1))) {
            refused(400) { profiles.add(bad) }
            refused(400) { profiles.change("sam", dictOf("name" to bad)) }
        }
        refused(409) { profiles.add("SAM") }
        refused(400) { profiles.add("Kim", color = "plaid") }
        refused(400) { profiles.change("sam", dictOf("color" to "plaid")) }
        refused(400) { profiles.change("sam", dictOf("admin" to "yes")) }
    }

    @Test fun test_a_change_of_one_thing_leaves_the_others() {
        profiles.change("sam", dictOf("name" to "  Sam   S "))
        profiles.change("sam", dictOf("color" to profiles.COLORS[3], "admin" to true))
        assertIn(Triple("Sam S", profiles.COLORS[3], true), names())
        assertTrue(profiles.isAdmin("sam"))
        profiles.change("sam", dictOf("admin" to false))
        assertFalse(profiles.isAdmin("sam"))
        profiles.change("sam", dictOf("name" to "Sam S"))  // its own name is not taken
    }

    @Test fun test_there_are_only_so_many() {
        patch(profiles, "MOST", 2) {
            refused(409) { profiles.add("Kim") }
        }
    }

    @Test fun test_one_admin_stays_and_the_first_profile_too() {
        refused(409) { profiles.change(profiles.MAIN, dictOf("admin" to false)) }
        refused(409) { profiles.remove(profiles.MAIN) }
        refused(404) { profiles.remove("nobody") }
        refused(404) { profiles.change("nobody", dictOf("name" to "x")) }
        profiles.change("sam", dictOf("admin" to true))
        profiles.change(profiles.MAIN, dictOf("admin" to false))
        refused(409) { profiles.remove("sam") }
    }

    @Test fun test_one_with_something_in_it_stays_and_an_empty_one_goes_with_its_settings() {
        profiles.use("sam") {
            userdata.setLike("album", 1, true)
        }
        refused(409) { profiles.remove("sam") }
        val kim = profiles.add("Kim")
        val (key, kept) = profiles.PERSONAL.entries.first()
        profiles.keep(key, "a", kim)
        profiles.keep(key, "b", "sam")
        profiles.keep(key, "c", profiles.MAIN)
        assertEqual(renderers.loadSettings()[kept], dictOf(kim to "a", "sam" to "b"))
        profiles.remove(kim)
        assertEqual(Pair(renderers.loadSettings()[kept], renderers.loadSettings()[key]), Pair(dictOf("sam" to "b"), "c"))
        assertFalse(profiles.exists(kim))
    }

    @Test fun test_a_start_that_fails_half_way_leaves_the_file_as_it_was() {
        val c = database.conn()
        c.execute("PRAGMA u.user_version = 0")
        patch(profiles, "_migrate", sideEffect = ValueError("odd")) { assertRaises<ValueError> {
            profiles.setup(c)
        } }
        assertFalse(c.inTransaction)
        assertEqual(c.execute("PRAGMA u.user_version").fetchone()[0], 0)
        profiles.setup(c)  // the columns are there already: nothing is added twice
        assertEqual(c.execute("PRAGMA u.user_version").fetchone()[0], profiles.VERSION)
    }
}
