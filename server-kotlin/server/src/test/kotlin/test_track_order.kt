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
}
