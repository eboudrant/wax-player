/** Albums split over disc folders or disc titles are scanned as one album; the owner's data follows the merge. */
package test_multidisc

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun _tone(path: Path, tags: Dict) {
    val args = mutableListOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1")
    for ((k, v) in tags) {
        args += listOf("-metadata", "$k=${s(v)}")
    }
    subprocess.run((args + listOf(str(path))), check = true)
}


/** Puts back what the setup of a class changes. */
fun kept(): () -> Unit {
    val MUSIC_DIR_ = config.MUSIC_DIR; val ART_DIR_ = config.ART_DIR; val MUSIC_DIR_DISPLAY_ = config.MUSIC_DIR_DISPLAY; val METADATA_ONLINE_ = config.METADATA_ONLINE
    return { config.MUSIC_DIR = MUSIC_DIR_; config.ART_DIR = ART_DIR_; config.MUSIC_DIR_DISPLAY = MUSIC_DIR_DISPLAY_; config.METADATA_ONLINE = METADATA_ONLINE_ }
}


class MultiDiscTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: () -> Unit = {}
        lateinit var music: Path
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val music = root / "music"
            saved = kept()
            config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.MUSIC_DIR_DISPLAY = str(music); config.METADATA_ONLINE = false
            config.ART_DIR.mkdir()
            database.connect(root / "library.db")
            // sibling disc folders, every disc tagged "disc 1"
            var f: Path
            for (d in listOf(1, 2)) {
                f = music / "Leonard Cohen - Live in London Disc $d"
                f.mkdir(parents = true)
                for (n in listOf(1, 2)) {
                    _tone(f / "0$n.flac", dictOf("title" to "D$d T$n", "artist" to "Leonard Cohen", "album" to "Live in London Disc $d", "track" to n, "disc" to 1))
                }
            }
            // one folder, the disc in the album title
            f = music / "Beastie Boys - Anthology"
            f.mkdir()
            for (d in listOf(1, 2)) {
                _tone(f / "$d-01.flac", dictOf("title" to "A$d", "artist" to "Beastie Boys", "album" to "Anthology [CD$d]", "track" to 1))
            }
            // volumes stay separate releases
            for (v in listOf(4, 5)) {
                f = music / "DJ Food - Jazz Brakes, Volume $v"
                f.mkdir()
                _tone(f / "01.flac", dictOf("title" to "V$v", "artist" to "DJ Food", "album" to "Jazz Brakes, Volume $v", "track" to 1))
            }
            this.music = music
            scanner.scan(music)
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            saved()
            tmp.cleanup()
        }
    }

    fun _albums(): Map<String, Dict> {
        return database.query("SELECT id, key, title, artist, track_count, folder FROM albums").associate { a -> a.str("title") to a }
    }

    @Test fun test_discs_make_one_album() {
        val albums = _albums()
        assertEqual(albums.keys.toMutableSet(), mutableSetOf("Live in London", "Anthology", "Jazz Brakes, Volume 4", "Jazz Brakes, Volume 5"))
        val live = database.getAlbum(long(albums["Live in London"]!!["id"]))!!
        assertEqual(live["tracks"].map { t -> Pair(t["disc_no"], t["title"]) }, listOf(Pair(1, "D1 T1"), Pair(1, "D1 T2"), Pair(2, "D2 T1"), Pair(2, "D2 T2")))
        assertEqual(albums["Live in London"]!!["folder"], "Leonard Cohen - Live in London Disc 1")  // a real folder, for the art
        val anthology = database.getAlbum(long(albums["Anthology"]!!["id"]))!!
        assertEqual(anthology["tracks"].map { t -> Pair(t["disc_no"], t["title"]) }, listOf(Pair(1, "A1"), Pair(2, "A2")))
    }

    @Test fun test_unchanged_library_regrouped_once_after_an_upgrade() {
        assertEqual(scanner._groupingVersion(), scanner.GROUPING_VERSION)
        database.lock().hold {
            database.conn().execute("PRAGMA main.user_version = 1")  // grouped by an earlier version
        }
        val rebuild: Mock
        patch(scanner, "rebuildAlbums", wraps = original(scanner, "rebuildAlbums")) { m ->
            rebuild = m
            scanner.scan(music)
            scanner.scan(music)
        }
        assertEqual(rebuild.callCount, 1)  // no file changed: only the first scan regroups
    }

    @Test fun test_owner_data_follows_the_merge() {
        // as an earlier version scanned it: two albums, one per disc title
        val album = _albums()["Anthology"]!!
        val old1 = "Beastie Boys - Anthology\u001fanthology [cd1]"; val old2 = "Beastie Boys - Anthology\u001fanthology [cd2]"
        database.lock().hold {
            val c = database.conn()
            c.execute("UPDATE albums SET key = ? WHERE id = ?", old1, album["id"])
            val cur = c.execute(
                "INSERT INTO albums (key, title, artist, folder) VALUES (?, 'Anthology [CD2]', 'Beastie Boys', 'Beastie Boys - Anthology')", old2,
            )
            c.execute("UPDATE tracks SET album_id = ? WHERE album_id = ? AND title = 'A2'", cur.lastrowid, album["id"])
            c.execute("UPDATE tracks SET home_key = ''")
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'rap', 0), (?, 'rap', 0), (?, 'nyc', 0)", old1, old2, old2)
            c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", old2)
            c.execute("INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES ('x', ?, 'A1', '', '', 1, 0)", old1)
            c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'abc', 'apple', '', 0, 0)", old1)
            c.execute("INSERT INTO u.album_info (album_key, status, data, fetched_at) VALUES (?, 'not_found', '{}', 0)", old2)
            c.commit()
        }
        scanner.rebuildAlbums()
        val key = _albums()["Anthology"]!!["key"]
        val rows = { sql: String -> database.query(sql, key) }
        assertEqual(rows("SELECT tag FROM u.album_tags WHERE album_key = ?").map { r -> r["tag"] }.sorted(), listOf("nyc", "rap"))
        assertEqual(len(rows("SELECT 1 FROM u.likes WHERE kind = 'album' AND key = ?")), 1)
        assertEqual(len(rows("SELECT 1 FROM u.plays WHERE album_key = ?")), 1)
        assertEqual(rows("SELECT digest FROM u.album_covers WHERE album_key = ?")[0]["digest"], "abc")  // the owner's pick
        assertEqual(rows("SELECT 1 FROM u.album_info WHERE album_key = ?"), listOf<Any?>())  // a miss is looked up again
        val left = database.query("SELECT COUNT(*) AS n FROM u.album_tags WHERE album_key IN (?, ?)", old1, old2)[0]["n"]
        assertEqual(left, 0)
    }
}


class DiscSetTitleTest : TestCase() {
    @Test fun test_disc_markings_are_dropped() {
        for ((title, expected) in listOf(
            Pair("Disc 1 - Drukqs", "Drukqs"),
            Pair("CD 2 - Parallel", "Parallel"),
            Pair("Drukqs - CD1", "Drukqs"),
            Pair("Cool Ruler: The Definitive Collection (2)", "Cool Ruler: The Definitive Collection"),
            Pair("MODE: Violator", "MODE: Violator"),
        )) {
            assertEqual(scanner.discSetTitle(title), expected)
        }
    }
}


/** CD1/, CD 2/, Disc 3/ subfolders are one album when their titles agree but for a disc marking or punctuation. */
class DiscFolderSetTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: () -> Unit = {}
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val music = root / "music"
            saved = kept()
            config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.MUSIC_DIR_DISPLAY = str(music); config.METADATA_ONLINE = false
            config.ART_DIR.mkdir()
            database.connect(root / "library.db")
            val sets = linkedMapOf(
                "Mo Wax" to mutableListOf(Pair("CD1", "Mo' Wax: Royalties Overdue - CD1"), Pair("CD2", "Mo' Wax- Royalties Overdue - CD2")),   // a colon, a hyphen
                "Drukqs" to mutableListOf(Pair("Disc 1", "Disc 1 - Drukqs"), Pair("Disc 2", "Disc 2 - Drukqs")),
                "Cool Ruler" to mutableListOf(Pair("CD 1", "Cool Ruler (1)"), Pair("CD 2", "Cool Ruler (2)")),
                "Monkeytown" to mutableListOf(Pair("CD1", "Monkeytown"), Pair("CD2", "Unknown Title")),   // an untagged disc joins its set
                "Mode Box" to mutableListOf(Pair("CD1 Speak & Spell", "MODE: Speak & Spell"), Pair("CD2 A Broken Frame", "MODE: A Broken Frame")),
                "Bo - Tides (Live)" to mutableListOf(Pair("CD1", ""), Pair("CD2", "")),   // no tags at all: named after the folder, as without disc subfolders
                "Dunes" to mutableListOf(Pair("CD1", "Disc 1")),
                "Kites" to mutableListOf(Pair("CD1", "Kites, Kites"), Pair("CD2", "")),
                "Parallel" to mutableListOf(Pair("CD 1 - Parallel", "CD 1 - Parallel"), Pair("CD 2 - 871", "CD 2 - 871")),
            )
            for ((folder, discs) in sets) {
                for ((i, x_) in discs.withIndex()) {
                    val d = i + 1
                    val (sub, album) = x_
                    val f = music / folder / sub
                    f.mkdir(parents = true)
                    for (n in listOf(1, 2)) {
                        _tone(f / "0$n.flac", dictOf("title" to "$folder $d-$n", "artist" to "A", "album" to album, "track" to n))
                    }
                }
            }
            scanner.scan(music)
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            saved()
            tmp.cleanup()
        }
    }

    fun titles(folder: String): List<Pair<String, Long>> {
        return database.query("SELECT title, track_count FROM albums WHERE folder = ?", folder).map { a -> Pair(a.str("title"), a.long("track_count")) }.sortedWith(compareBy({ it.first }, { it.second }))
    }

    @Test fun test_one_album_when_the_titles_agree() {
        assertEqual(titles("Mo Wax"), listOf(Pair("Mo' Wax: Royalties Overdue", 4)), "the first disc's title")
        assertEqual(titles("Drukqs"), listOf(Pair("Drukqs", 4)))
        assertEqual(titles("Cool Ruler"), listOf(Pair("Cool Ruler", 4)))
        assertEqual(titles("Monkeytown"), listOf(Pair("Monkeytown", 4)))
    }

    @Test fun test_discs_without_a_title_are_the_album_of_their_folder() {
        assertEqual(titles("Bo - Tides (Live)"), listOf(Pair("Tides (Live)", 4)))
        assertEqual(titles("Dunes"), listOf(Pair("Dunes", 2)))
        assertEqual(titles("Kites"), listOf(Pair("Kites, Kites", 4)), "it joins the disc that has one")
    }

    @Test fun test_a_folder_whose_name_is_only_the_artist() {
        val rows = listOf("Lu - ", "Lu -", "Bo - Tides", "CD1").map { name -> dictOf("folder" to "$name/CD1", "album" to "CD1") }
        assertEqual(scanner._discFolderTitles(rows), dictOf("Lu - " to "Lu -", "Lu -" to "Lu -", "Bo - Tides" to "Tides", "CD1" to "CD1"))
        assertEqual(listOf("Lu - ", "Bo - Tides", "Tides").map { n -> tags.ofFolder(n) }, listOf("Lu -", "Tides", "Tides"), "an album has a title")
    }

    /** By an earlier version, that showed them as two albums. As one disc under it, the names given to the discs would be lost. */
    @Test fun test_a_set_made_by_hand_of_discs_without_a_title_stays_as_it_is() {
        val folder = "Bo - Tides (Live)"
        val names: List<String>
        val made: Long?
        patch(scanner, "_discFolderTitles", returnValue = dictOf()) {
            scanner.rebuildAlbums()
            val discs = database.query("SELECT id FROM albums WHERE folder = ? ORDER BY title", folder).map { r -> r["id"] }
            assertEqual(len(discs), 2)
            names = listOf("First night", "Second night")
            made = albumsets.save(dictOf("title" to "Tides, live", "artist" to "Bo", "discs" to discs.zip(names).map { (i, n) -> dictOf("id" to i, "name" to n) }))
        }
        for (_ in 0 until 2) {
            scanner.rebuildAlbums()
            assertEqual(database.query("SELECT name FROM u.album_set_discs ORDER BY position").map { r -> r["name"] }, names)
            assertEqual(database.query("SELECT * FROM albums WHERE id = ?", made).map { a -> Pair(a["title"], a["track_count"]) }, listOf(Pair("Tides, live", 4)))
        }
        val sid = database.query("SELECT id FROM u.album_sets")[0]["id"]
        albumsets.ungroup(sid as String)
        assertEqual(titles(folder), listOf(Pair("CD1", 2), Pair("CD2", 2)), "taken apart, as the owner said")
        albumsets.restore(sid as String)
        assertEqual(database.query("SELECT name FROM u.album_set_discs ORDER BY position").map { r -> r["name"] }, names, "and back")
        database.lock().hold {  // as it was for the other tests
            database.conn().execute("DELETE FROM u.album_sets")
            database.conn().execute("DELETE FROM u.album_set_discs")
            database.conn().commit()
        }
        scanner.rebuildAlbums()
        assertEqual(titles(folder), listOf(Pair("Tides (Live)", 4)))
    }

    @Test fun test_discs_with_titles_of_their_own_stay_apart() {
        assertEqual(titles("Mode Box"), listOf(Pair("MODE: A Broken Frame", 2), Pair("MODE: Speak & Spell", 2)))
        assertEqual(len(titles("Parallel")), 2)
    }

    @Test fun test_the_discs_keep_their_order() {
        val rows = database.query(
            "SELECT t.title, t.album_disc FROM tracks t JOIN albums a ON a.id = t.album_id WHERE a.folder = 'Drukqs' ORDER BY t.album_disc, t.track_no",
        )
        assertEqual(rows.map { r -> Pair(r["title"], r["album_disc"]) }, listOf(Pair("Drukqs 1-1", 1), Pair("Drukqs 1-2", 1), Pair("Drukqs 2-1", 2), Pair("Drukqs 2-2", 2)))
    }
}
