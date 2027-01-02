/** The order of the tracks a search finds: an artist's own tracks first when the text is their name. */
package test_search

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import testing.*

val ALBUMS = mutableListOf(Triple(1, "Tall Grass", "Mira"), Triple(2, "Night Bus", "Various Artists"), Triple(3, "Harbour Songs", "The Lanterns"), Triple(4, "Étoile", "Zoé Blanc"))
val TRACKS = mutableListOf(  // title, artist, album
    Triple("Opening", "Mira", 1),
    Triple("Second Wind", "Mira", 1),
    Triple("Duet", "Someone Else", 1),
    Triple("Mira", "Night Drivers", 2),
    Triple("Dancing with Mira", "Night Drivers", 2),
    Triple("A Guest Song", "Mira feat. Someone", 2),
    Triple("Mira Mira", "Mirabel", 2),
    Triple("Lanterns", "Night Drivers", 2),
    Triple("Slow Boat", "The Lanterns", 3),
    Triple("Neige", "Zoé Blanc", 4),
)


class SearchOrderTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        @BeforeClass @JvmStatic fun setUpClass() {
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val c = database.connect(root / "library.db", root / "user.db")
            for ((i, title, artist) in ALBUMS) {
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, ?, ?)", i, "${s(i)}\u001f${s(title)}", title, artist, str(i))
            }
            for ((n, x_) in TRACKS.withIndex()) {
                val (title, artist, album) = x_
                c.execute(
                    "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id) VALUES (?, ?, 0, 0, ?, ?, ?, ?)",
                    "${s(album)}/$n.flac", str(album), title, artist, ALBUMS[album - 1][1], album,
                )
            }
            // the artist of the album, for the tracks of other artists on it
            c.execute("UPDATE tracks SET album_artist = (SELECT artist FROM albums a WHERE a.id = album_id)")
            c.commit()
            database.rebuildSearchIndex()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            tmp.cleanup()
        }
    }

    fun titles(text: Any?, vararg kw: Pair<String, Any?>): Any? {
        val named = kw.toMap()
        return database.searchTracks(text as String, limit = named["limit"] as Int? ?: 60, tag = named["tag"] as String? ?: "", liked = named["liked"] as Boolean? ?: false).map { t -> t["title"] }
    }

    @Test fun test_an_artists_name_brings_their_tracks_first() {
        val found = titles("mira")
        assertEqual(found.cut(0, 3).toMutableSet(), mutableSetOf("Opening", "Second Wind", "A Guest Song"))  // theirs, with a guest too
        assertEqual(found[3], "Duet")  // then the rest of their album
        assertEqual(found.cut(4).toMutableSet(), mutableSetOf("Mira", "Dancing with Mira", "Mira Mira"))  // then what mentions the name; Mirabel is someone else
        assertNotIn("Mira", titles("mira", "limit" to 4))  // a common word in titles does not push them out
    }

    @Test fun test_names_as_they_are_typed() {
        for (text in listOf("lanterns", "The Lanterns", "LANTERNS ", "lanterns,")) {
            assertEqual(titles(text)[0], "Slow Boat", text)
        }
        assertEqual(titles("zoe blanc"), listOf("Neige"))
        for (text in listOf("Zoé Blanc", "Zoe\u0301 Blanc", "E\u0301toile")) {  // an accent apart from its letter: copied from a file's name on a Mac
            assertEqual(titles(text), listOf("Neige"), repr(text))
            assertEqual(database.listTracks(text = text)["total"], 1, repr(text))
        }
    }

    @Test fun test_signs_that_are_always_apart_and_titles_that_are_kept_so() {
        val titles = listOf("İstanbul Nights", "Spin\u0308al Column", unicodedata.normalize("NFD", "한국의 노래"), "Harbour _ Lights")
        val c = database.conn()
        for ((n, title) in titles.withIndex()) {
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id) VALUES (?, '2', 0, 0, ?, 'Guests', 'Night Bus', 2)",
                "2/more$n.flac", title,
            )
        }
        c.commit()
        addCleanup { database.rebuildSearchIndex() }
        addCleanup { c.execute("DELETE FROM tracks WHERE artist = 'Guests'") }
        database.rebuildSearchIndex()
        for (title in titles) {
            for (form in listOf("NFC", "NFD")) {
                assertEqual(this.titles(unicodedata.normalize(form, title)), listOf(title), repr(title))
            }
        }
        assertEqual(this.titles("istanbul nig"), listOf(titles[0]))
        assertEqual(this.titles("harbour _\u0301 lig"), listOf(titles[3]))  // a "_" is no word, as for the index
    }

    @Test fun test_within_a_tag_or_the_liked_tracks() {
        val c = database.conn()
        c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES ('1\u001fTall Grass', 'late night', 0)")
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('track', '1/0.flac', 0)")
        c.commit()
        assertEqual(titles("mira", "tag" to "late night").toMutableSet(), mutableSetOf("Opening", "Second Wind", "Duet"))
        assertEqual(titles("lanterns", "tag" to "late night"), listOf<Any?>())
        assertEqual(titles("mira", "tag" to "no such tag"), listOf<Any?>())
        assertEqual(titles("mira", "liked" to true), listOf("Opening"))
        assertEqual(titles("mira", "tag" to "late night", "liked" to true), listOf("Opening"))
    }

    @Test fun test_an_albums_name_brings_its_songs_in_its_order() {
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (8, '8', 'Paper Kites Live', 'Otto', '8'), (9, '9', 'Paper Kites', 'Otto', '9')")
        val songs = listOf(
            listOf(9, 2, 1, "Zinc"), listOf(9, 1, 2, "Paper Kites"), listOf(9, 1, 1, "Quarry"), listOf(9, 2, 2, "A"), listOf(8, 1, 1, "Hello"),
            listOf(2, 1, 9, "Two Paper Kites"), listOf(2, 1, 8, "Paper"),
        )
        for ((n, song) in songs.withIndex()) {
            val (album, disc, no, title) = song
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id, album_disc, track_no)" +
                " VALUES (?, 'kites', 0, 0, ?, 'Otto', (SELECT title FROM albums WHERE id = ?), ?, ?, ?)",
                "kites/$n.flac", title, album, album, disc, no,
            )
        }
        c.commit()
        addCleanup { database.rebuildSearchIndex() }
        addCleanup { c.execute("DELETE FROM albums WHERE id > 7") }
        addCleanup { c.execute("DELETE FROM tracks WHERE folder = 'kites'") }
        database.rebuildSearchIndex()
        val whole = listOf("Two Paper Kites", "Quarry", "Paper Kites", "Zinc", "A", "Hello")  // the song of another album, then this album, then the longer title
        for (text in listOf("paper kites", "Paper kit", "kites paper")) {
            assertEqual(titles(text), whole, text)
        }
        assertEqual(titles("paper kites", "limit" to 3), whole.cut(0, 3))
    }

    @Test fun test_other_words_rank_as_before() {
        assertEqual(titles("dancing mira"), listOf("Dancing with Mira"))
        assertEqual(titles("mir")[0].cut(0, 4), "Mira")  // not a whole name yet: titles first
        assertEqual(titles(""), listOf<Any?>())
    }
}
