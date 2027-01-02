/** The order of names in the list of all tracks: as the page sorts the albums. */
package test_track_order

import base.*
import org.junit.Test
import server.*
import testing.*

class TrackOrderTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val c = database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'k', 'Album', 'Various', 'A', 6)")
        val names = mutableListOf(Pair("Zed", "Volume 10"), Pair("Éva", "Volume 2"), Pair("adam", ""), Pair("", "Volume 02b"), Pair("Eva B", "élan"))
        for ((n, x_) in names.mapIndexed { i, v -> i + 1 to v }) {
            val (artist, title) = x_
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album_id) VALUES (?, ?, 'A', ?, 0, ?, ?, 1)",
                n, "A/$n.flac", n, title, artist,
            )
        }
        c.commit()
    }

    fun order(sort: Any?, desc: Boolean = false): Any? {
        return database.listTracks(sort as String, desc)["tracks"].map { t -> t[sort] }
    }

    @Test fun test_accents_and_case_do_not_count() {
        assertEqual(order("artist"), listOf("adam", "Éva", "Eva B", "Zed", ""))
    }

    @Test fun test_numbers_by_their_value_and_no_name_at_the_end_both_ways() {
        assertEqual(order("title"), listOf("élan", "Volume 2", "Volume 02b", "Volume 10", ""))
        assertEqual(order("title", desc = true), listOf("Volume 10", "Volume 02b", "Volume 2", "élan", ""))
    }

    /** Each way of sorting, also by what is looked up for each track. */
    @Test fun test_a_page_is_a_part_of_the_whole() {
        val c = database.conn()
        for ((n, times) in listOf(Pair(2, 3), Pair(4, 1))) {
            for (at in 0 until times) {
                c.execute(
                    "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, 'k', '', '', '', 9, ?)",
                    "A/$n.flac", n * 10 + at,
                )
            }
        }
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('main', 'track', 'A/4.flac', 1)")
        c.commit()
        for (sort in database.TRACK_SORTS.keys) {
            for (desc in listOf(false, true)) {
                val whole = database.listTracks(sort as String, desc)["tracks"]
                val pages = (0 until 6 step 2).flatMap { n -> items(database.listTracks(sort as String, desc, offset = n, limit = 2)["tracks"]) }
                assertEqual(pages, whole, Pair(sort, desc))
            }
        }
        assertEqual(
            database.listTracks("plays", true)["tracks"].cut(0, 2).map { t -> listOf(t["id"], t["plays"], t["last_played"], t["liked"]) },
            listOf(listOf(2, 3, 22, false), listOf(4, 1, 40, true)),
        )
        assertEqual(database.listTracks("played", true)["tracks"].cut(0, 2).map { t -> t["id"] }, listOf(4, 2))
    }

    @Test fun test_liked_is_true_or_false() {
        assertIs(database.listTracks().list<Any?>("tracks")[0]["liked"], false)
    }

    // Kotlin only, from here on: server/trackorder.kt keeps the order, Python sorts anew for each page

    /** `total` and the tracks of a page, by Python's own SQL. */
    fun asPython(sort: String, desc: Boolean, offset: Int, limit: Int): Pair<Int, List<Long>> {
        val c = database.conn(); val order = database.TRACK_SORTS.getValue(sort)
        val by = if (order in database.PLAYED) ", ${database.PLAYED[order]} AS $order" else ""
        val ids = c.execute(
            "SELECT t.id$by FROM tracks t JOIN albums a ON a.id = t.album_id ORDER BY $order IS NULL, $order ${if (desc) "DESC" else "ASC"}," +
            " name_order(a.title), t.album_disc, ${database.TRACK_NO}, t.path LIMIT ? OFFSET ?",
            limit, offset,
        ).map { r -> long(r[0]) }
        return Pair(int(c.execute("SELECT COUNT(*) FROM tracks").fetchone()!![0]), ids)
    }

    fun listed(sort: String, desc: Boolean, offset: Int, limit: Int): Pair<Int, List<Long>> {
        val said = database.listTracks(sort, desc, offset = offset, limit = limit)
        return Pair(said.int("total"), said.list<Dict>("tracks").map { t -> t.long("id") })
    }

    fun same(sorts: Collection<String> = database.TRACK_SORTS.keys, limit: Int = 4) {
        for (sort in sorts) {
            for (desc in listOf(false, true)) {
                for (offset in listOf(0, 4, 8, 0, 2, 9, 40, Int.MAX_VALUE)) {
                    assertEqual(listed(sort, desc, offset, limit), asPython(sort, desc, offset, limit), listOf(sort, desc, offset))
                }
            }
        }
    }

    /** As the clients ask: the next page begins after as many tracks as came, until `total` or a page without any. */
    fun allPages(sort: String, limit: Int): Pair<Int, List<Long>> {
        val got = mutableListOf<Long>()
        while (true) {
            val (total, ids) = listed(sort, false, len(got), limit)
            got += ids
            if (len(got) >= total || ids.isEmpty()) {
                return Pair(total, got)
            }
        }
    }

    fun more(c: sqlite3.Connection, ids: IntRange, album: Int? = 1) {
        for (n in ids) {
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album_id) VALUES (?, ?, 'A', ?, 0, ?, ?, ?)",
                n, "A/$n.flac", n * 7 % 11, "Volume ${n * 13 % 17}", listOf("Zed", "Éva", "", "adam")[n % 4], album,
            )
        }
        c.commit()
    }

    /** Nothing groups the albums here, so nothing but the rows themselves tells that they changed. */
    @Test fun test_written_between_two_groupings() {
        val c = database.conn()
        more(c, 10..40)
        same()
        for (change in listOf(
            "DELETE FROM tracks WHERE id = 12", "DELETE FROM tracks WHERE id IN (1, 20, 40)", "UPDATE tracks SET title = 'Aaa', artist = 'Aaa', mtime = 99 WHERE id = 33",
            "UPDATE tracks SET id = 200 WHERE id = 30", "UPDATE albums SET title = 'Zzz'", "UPDATE tracks SET edit_title = 'Volume 1', edit_year = 1990 WHERE id = 15",
        )) {
            for (sort in listOf("title", "artist", "added")) {
                listed(sort, false, 8, 4)  // all of it is kept now
                c.execute(change)
                c.commit()
                val (total, ids) = allPages(sort, 4)
                assertEqual(Pair(total, ids), asPython(sort, false, 0, 500), Pair(change, sort))
                assertEqual(Pair(len(ids), len(ids.toSet())), Pair(total, total), Pair(change, sort))  // each once, and `total` is their number
            }
        }
        listed("artist", false, 8, 4)
        more(c, 50..53)
        val (total, ids) = allPages("artist", 4)
        assertEqual(Triple(total, len(ids.toSet()), ids), Triple(len(ids), len(ids), asPython("artist", false, 0, 500).second))
        assertTrue(listOf(50L, 51L, 52L, 53L).all { n -> n in ids })
        same()
        more(c, 60..62, album = null)  // as a scan leaves them: counted, and on no page until they have an album
        assertEqual(allPages("artist", 4), Pair(total + 3, ids))
        same()
    }

    /** Changed at random, before and after the albums are grouped. */
    @Test fun test_any_library() {
        val libraries = test_grouping.GroupingTest()
        for (seed in 0 until 6) {
            val tmp = tempfile.TemporaryDirectory()
            addCleanup { tmp.cleanup() }
            val c = database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
            c.executescript(covers.COVERS_SCHEMA)
            val rnd = random.Random(seed.toLong())
            for (round in 0 until 4) {
                libraries.change(c, rnd, round)
                same(rnd.sample(database.TRACK_SORTS.keys.toList(), 3))
                scanner.rebuildAlbums()
                same(rnd.sample(database.TRACK_SORTS.keys.toList(), 3))
            }
        }
    }

    @Test fun test_what_was_taken_back_is_not_kept() {
        val c = database.conn()
        more(c, 10..40)
        c.execute("UPDATE tracks SET artist = 'Aaa' WHERE id = 25")  // not committed yet
        assertEqual(listed("artist", false, 4, 4), asPython("artist", false, 4, 4))
        c.rollback()
        same(listOf("artist"))
    }

    /** Who goes on gets the next pages with it, and all of them when that is most of the library. */
    @Test fun test_how_far_it_is_sorted() {
        more(database.conn(), 10..140)
        for ((offset, kept) in listOf(0 to 4, 4 to 32, 28 to 32, 30 to 136, 100 to 136, 0 to 136)) {  // pages of 4, and 136 tracks
            listed("artist", false, offset, 4)
            assertEqual(trackorder._kept[0].ids.size, kept, offset)
        }
        assertTrue(trackorder._kept[0].whole)
        same(listOf("artist", "title"))
    }

    /** The last one of a page is looked for first: many are like it, or there are fewer with a date, a year, a length than fit on the page. */
    @Test fun test_many_that_are_the_same() {
        val c = database.conn()
        more(c, 10..140)
        for (with in listOf(0, 1, 3, 4, 5, 20, 140)) {
            c.execute("UPDATE tracks SET mtime = 7 + id % 2, year = CASE WHEN id % 140 < ? THEN 1990 + id % 3 ELSE 0 END, duration = CASE WHEN id % 140 < ? THEN 60.5 ELSE 0 END, sample_rate = 44100, bits = 16", with, with)
            c.commit()
            for (sort in listOf("added", "year", "duration", "quality")) {
                for (desc in listOf(false, true)) {
                    for (offset in listOf(0, 4, 12, 130, 0)) {
                        trackorder._kept = listOf()
                        assertEqual(listed(sort, desc, offset, 4), asPython(sort, desc, offset, 4), listOf(with, sort, desc, offset))
                    }
                }
            }
        }
    }

    @Test fun test_sorted_once_for_all_pages() {
        val c = database.conn()
        more(c, 10..40)
        var sorts = 0
        c.setTraceCallback { sql -> if ("ORDER BY name_order(" in sql) sorts += 1 }
        fun after(sort: String, desc: Boolean, offset: Int): Int {
            listed(sort, desc, offset, 5)
            return sorts
        }
        assertEqual(listOf(0, 0, 5, 10, 30, 0).map { at -> after("artist", false, at) }, listOf(1, 1, 2, 2, 2, 2), "the first page alone, then all of them")
        assertEqual(listOf(after("artist", true, 5), after("artist", false, 5), after("title", false, 5), after("artist", false, 5), after("artist", true, 5)), listOf(3, 3, 4, 4, 5), "two are kept")
        c.execute("UPDATE tracks SET genre = 'Dub' WHERE id = 10")  // anything in library.db
        c.commit()
        assertEqual(listOf(after("artist", true, 5), after("artist", true, 10)), listOf(6, 6))
        c.setTraceCallback(null)
    }

    @Test fun test_the_names_do_not_stay_in_memory() {
        more(database.conn(), 10..40)
        listed("title", false, 0, 5)
        database.listAlbums()
        assertEqual(database.nameOrder.size, 0)
    }
}
