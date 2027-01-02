/** Capital letters make no second artist, genre or tag, and no search depends on them (server/database.py one_case). */
package test_one_case

import base.*
import org.junit.Test
import server.*
import testing.*

/** `str.title()`: each word with a capital, the rest small. */
fun title(text: String): String = Regex("\\p{L}+").replace(text) { m -> m.value.take(1).uppercase() + m.value.drop(1).lowercase() }

class OneCaseTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        val c = database.conn()
        for ((n, artist) in listOf("Bicep", "BICEP", "Beyoncé", "Mira", "Bicep", "Кино").mapIndexed { i, v -> i + 1 to v }) {
            c.execute("INSERT INTO albums (id, key, title, artist, folder, genre) VALUES (?, ?, ?, ?, ?, 'House')", n, "k$n", "Album $n", artist, "F$n")
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, ?, 0, 0, ?, ?, ?, 1, 200, ?)", n, "F$n/1.flac", "F$n", "Song $n", artist, "Album $n", n)
        }
        c.execute("INSERT INTO tracks_fts (tracks_fts) VALUES ('rebuild')")
        c.commit()
    }

    @Test fun test_most_played_artists() {
        for (track in listOf(1, 1, 5, 2, 4)) {
            userdata.recordPlay(long(track), "Device")
        }
        val s = userdata.stats()
        assertEqual(s["top_artists"], listOf(dictOf("artist" to "Bicep", "plays" to 4, "tracks" to 3), dictOf("artist" to "Mira", "plays" to 1, "tracks" to 1)))
        assertEqual(s.dict("totals")["artists"], 2)
    }

    @Test fun test_artists_of_the_library() {
        assertEqual(libstats.libraryStats().list<Any?>("artists")[0], dictOf("label" to "Bicep", "count" to 3))
    }

    @Test fun test_a_tag_that_is_there_already() {
        userdata.setAlbumTags(1, listOf("late night"))
        assertEqual(userdata.setAlbumTags(2, listOf("Late Night", "New")), listOf("late night", "New"))
        assertEqual(userdata.allTags(), listOf(dictOf("tag" to "late night", "count" to 2), dictOf("tag" to "New", "count" to 1)))
        assertEqual(userdata.setAlbumTags(2, listOf("late night", "NEW")), listOf("late night", "NEW"), "its own spelling can be changed")
    }

    /** Of an album that is gone from the library, or of a disc inside a set: no spelling comes from there. */
    @Test fun test_a_tag_that_nobody_can_see() {
        val c = database.conn()
        c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES ('gone', 'LATE night', 0, 'main')")
        c.commit()
        assertEqual(userdata.setAlbumTags(1, listOf("Late Night")), listOf("Late Night"))
    }

    @Test fun test_various_artists_are_no_artist() {
        val c = database.conn()
        c.execute("UPDATE albums SET artist = 'VARIOUS ARTISTS' WHERE id IN (1, 2, 5)")
        c.commit()
        assertNotIn("VARIOUS ARTISTS", libstats.libraryStats()["artists"].map { a -> a["label"] })
    }

    @Test fun test_the_search_of_tracks() {
        for ((name, ids) in listOf(Pair("bicep", mutableSetOf(1, 2, 5)), Pair("beyoncé", mutableSetOf(3)), Pair("beyonce", mutableSetOf(3)), Pair("кино", mutableSetOf(6)), Pair("song mira", mutableSetOf(4)))) {
            for (text in listOf(name, name.upper(), title(name))) {
                assertEqual(database.searchTracks(text).map { t -> t["id"] }.toMutableSet(), ids, text)
                assertEqual(database.listTracks(text = text)["tracks"].map { t -> t["id"] }.toMutableSet(), ids, text)
            }
        }
    }
}
