/** A long history must not make the library slow: the questions the pages ask do about the same work however much was listened to.
 * Counted in SQLite's own steps, so the speed of the computer plays no part. */
package test_large_library

import base.*
import org.junit.Test
import server.*
import testing.*

class LongHistoryTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var c: sqlite3.Connection
    lateinit var album: sqlite3.Row
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        c = database.connect(root / "library.db", root / "user.db")
        for (a in 0 until 30) {
            for (t in 0 until 4) {
                c.execute(
                    "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_artist, track_no, duration, codec)" +
                    " VALUES (?, ?, 1, 1, ?, 'Artist', ?, 'Artist', ?, 200, 'flac')",
                    "A$a/$t.flac", "A$a", "Song $t", "Album $a", t + 1,
                )
            }
        }
        c.commit()
        scanner.rebuildAlbums()
        album = c.execute("SELECT id, key FROM albums WHERE title = 'Album 3'").fetchone()!!
    }

    fun listen(path: Any?, key: Any?, times: Int, who: Any? = profiles.MAIN) {
        val row = listOf(path, key, "T", "Artist", "Album", 200)
        c.executemany(
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, renderer, profile) VALUES (?, ?, ?, ?, ?, ?, ?, '', ?)",
            (0 until times).map { i -> (row + listOf(1000 + i, who)) },
        )
        c.executemany(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, duration, started_at, ended_at, position, listened, outcome, counted," +
            " renderer, profile, began) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 200, 200, 'finished', 1, '', ?, ?)",
            (0 until times).map { i -> (row + listOf(1000 + i, 1200 + i, who, 1000 + i)) },
        )
        c.commit()
    }

    /** The work of `ask` in SQLite, in tens of steps. */
    fun steps(ask: () -> Any?): Int {
        var n = 0

        fun count() {
            n += 1
        }

        c.setProgressHandler({ count(); null }, 10)  // None, as Python's: a Unit would stop the statement
        try {
            ask()
        } finally {
            c.setProgressHandler(null, 0)
        }
        return n
    }

    @Test fun test_the_work_does_not_grow_with_the_history() {
        val asks = linkedMapOf<String, () -> Any?>(
            "the albums" to { database.listAlbums() },
            "an album" to { database.getAlbum(long(album["id"])) },
            "the tracks by their last play" to { database.listTracks("played", true) },
            "the statistics of the library" to { libstats.libraryStats() },
        )
        listen("A3/1.flac", album["key"], 5)
        val before = asks.entries.associate { (name, ask) -> name to steps(ask) }
        listen("gone/1.flac", "gone", 3000)  // of an album that is no longer there: nothing here is about it
        for ((name, ask) in asks.entries) {
            subTest(name) {
                assertLess(steps(ask), before[name]!! * 1.5 + 50)
            }
        }
    }

    @Test fun test_the_numbers_are_the_same() {
        val sam = profiles.add("Sam")
        listen("A3/1.flac", album["key"], 3)
        listen("A3/1.flac", album["key"], 2, sam)
        for ((who, times) in listOf(Pair(profiles.MAIN, 3), Pair(sam, 2))) {
            subTest(who) { profiles.use(who) {
                val track = items(database.getAlbum(long(album["id"]))!!["tracks"]).first { t -> t["path"] == "A3/1.flac" }
                assertEqual(Pair(track["plays"], track["listened"]), Pair(times, times * 200))
                assertEqual(database.listAlbums().filter { a -> eq(a["id"], album["id"]) }.map { a -> a["plays"] }.first(), times)
                val first = database.listTracks("played", true).list<Any?>("tracks")[0]
                assertEqual(Pair(first["plays"], first["last_played"]), Pair(times, 1000 + times - 1))
            } }
        }
    }

    /** Each of its questions about the tracks is answered from an index: the table itself comes from the disk. */
    @Test fun test_the_album_list_reads_no_track() {
        val said = mutableListOf<String>()
        c.setTraceCallback { said.add(it) }
        database.listAlbums()
        c.setTraceCallback(null)
        val plans = said.filter { sql -> "tracks" in sql }.flatMap { sql -> c.execute("EXPLAIN QUERY PLAN ${s(sql)}").map { r -> r[3] as String } }
        val about = plans.filter { p -> p.startsWith(listOf("SCAN t", "SEARCH t")) && "album_tags" !in p }
        assertTrue(about)
        for (p in about) {
            assertTrue("COVERING" in p || "tracks_home" in p, p)
        }
    }
}
