/** Box sets: folders of albums recognised as one release (MusicBrainz is replaced by fake releases). */
package test_boxsets

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun _release(discs: List<List<String>>, title: String = "Singles 90/98", mbid: String = "box-1"): Dict {
    return dictOf("id" to mbid, "title" to title, "artist-credit" to mutableListOf(dictOf("name" to "Massive Attack")),
            "media" to discs.mapIndexed { i, t -> dictOf("position" to i + 1, "track-count" to len(t), "tracks" to t.map { x -> dictOf("title" to x) }) })
}


class MatchTest : TestCase() {
    val ours = mutableListOf(Triple("Box/Angel", 1, listOf("Angel", "Angel (remix)")), Triple("Box/Teardrop", 1, listOf("Teardrop", "Teardrop (remix)", "Euro Zero")))

    @Test fun test_discs_go_to_the_cd_with_their_tracks() {
        val rel = _release(listOf(listOf("Teardrop", "Teardrop (Remix)", "Euro Zero Zero"), listOf("Angel", "Angel - Remix")))
        assertEqual(boxsets.match(ours, rel), dictOf("Box/Angel\u001f1" to 2, "Box/Teardrop\u001f1" to 1))
    }

    @Test fun test_other_releases_refused() {
        assertIsNone(boxsets.match(ours, _release(listOf(listOf("Angel", "Angel (remix)")))))  // fewer CDs
        assertIsNone(boxsets.match(ours, _release(listOf(listOf("One", "Two"), listOf("Three", "Four", "Five")))))  // same counts, other songs
        assertIsNone(boxsets.match(ours, _release(listOf(listOf("Angel", "Angel (remix)", "x"), listOf("Teardrop", "y")))))  // other counts
    }

    @Test fun test_box_name_from_the_folder() {
        assertEqual(boxsets._boxName("Cd collection/Massive Attack – Singles 90-98", "Massive Attack"), "Singles 90-98")
        assertEqual(boxsets._boxName("The Clash - The Singles", "The Clash"), "The Singles")
        assertEqual(boxsets._boxName("X/(2013) Sound System [24Bit-96kHz]", "The Clash"), "Sound System [24Bit-96kHz]")
    }
}


class UpgradeTest : TestCase() {
    @Test fun test_existing_library_gets_the_disc_column() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val old = Path(tmp) / "library.db"

            val c = sqlite3.connect(str(old))
            c.execute("CREATE TABLE tracks (id INTEGER PRIMARY KEY, path TEXT NOT NULL UNIQUE, folder TEXT NOT NULL, mtime REAL NOT NULL," +
                      " size INTEGER NOT NULL, disc_no INTEGER NOT NULL DEFAULT 0, album_id INTEGER)")
            c.execute("INSERT INTO tracks (path, folder, mtime, size, disc_no) VALUES ('a/1.flac', 'a', 0, 0, 2)")
            c.commit()
            c.close()
            val conn = database.connect(old)
            assertEqual(conn.execute("SELECT disc_no, album_disc FROM tracks").fetchone().cut(0), Pair(2, 0))
            assertEqual(scanner._groupingVersion(), 0)  // the next scan regroups
        }
    }
}


fun _tone(path: Path, tags: Dict) {
    val args = mutableListOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1")
    for ((k, v) in tags) {
        args += listOf("-metadata", "$k=${s(v)}")
    }
    subprocess.run((args + listOf(str(path))), check = true)
}


/** A box of singles, a discography of the same artist (not a box), and same-title discs side by side. */
@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
class BoxSetScanTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var saved: List<Any?>
        lateinit var singles: Dict
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val music = root / "music"
            saved = listOf(config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE)
            config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.MUSIC_DIR_DISPLAY = str(music); config.METADATA_ONLINE = true
            config.ART_DIR.mkdir()
            database.connect(root / "library.db")
            singles = dictOf("Angel" to mutableListOf("Angel", "Angel (remix)"), "Teardrop" to mutableListOf("Teardrop", "Teardrop (remix)", "Euro Zero"))
            var f: Path
            for ((name, titles) in singles) {
                f = music / "Massive Attack - Singles 90-98" / "Massive Attack - $name"
                f.mkdir(parents = true)
                for ((i, t) in items(titles).withIndex()) {
                    val n = i + 1
                    _tone(f / "0$n.flac", dictOf("title" to t, "artist" to "Massive Attack", "album" to name, "track" to n, "disc" to 1))
                }
            }
            for (name in listOf("Blue Lines", "Mezzanine")) {
                f = music / "Massive Attack - Discography" / name
                f.mkdir(parents = true)
                _tone(f / "01.flac", dictOf("title" to "$name opener", "artist" to "Massive Attack", "album" to name, "track" to 1))
            }
            for ((d, sub) in listOf(Pair(1, "1986-1990"), Pair(2, "1991-1996"))) {  // same album tag, own disc numbers, plain folder names
                f = music / "Les Inrocks - 20 ans" / sub
                f.mkdir(parents = true)
                _tone(f / "01.flac", dictOf("title" to "Song $d", "artist" to "Someone", "album_artist" to "Various Artists", "album" to "20 ans", "track" to 1, "disc" to d))
            }
            scanner.scan(music)
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            config.MUSIC_DIR = saved[0] as Path; config.ART_DIR = saved[1] as Path; config.MUSIC_DIR_DISPLAY = saved[2] as String; config.METADATA_ONLINE = saved[3] as Boolean
            tmp.cleanup()
        }
    }

    fun _titles(): List<Any?> {
        return database.query("SELECT title FROM albums").map { r -> r["title"] }.sorted()
    }

    @Suppress("UNCHECKED_CAST")
    fun _fakeLookup(parent: String, cand: Dict): Dict? {
        if ("Singles" !in parent) {
            return null  // a discography is no single release
        }
        val rel = _release(listOf(singles["Teardrop"] as List<String>, singles["Angel"] as List<String>))
        return dictOf("mbid" to "box-1", "title" to "Singles 90/98", "artist" to "Massive Attack", "discs" to boxsets.match(cand["discs"] as List<Triple<String, Int, List<String>>>, rel))
    }

    @Test fun test_1_same_title_discs_side_by_side() {
        val inrocks = database.query("SELECT id, title FROM albums").filter { a -> a.str("title") == "20 ans" }
        assertEqual(len(inrocks), 1)
        val tracks = database.getAlbum(long(inrocks[0]["id"]))["tracks"]
        assertEqual(tracks.map { t -> Pair(t["disc_no"], t["title"]) }, listOf(Pair(1, "Song 1"), Pair(2, "Song 2")))
    }

    @Test fun test_2_box_found_then_one_album() {
        assertIn("Angel", _titles())
        val cands = boxsets.candidates()
        assertIn("Massive Attack - Singles 90-98", cands)
        assertIn("Massive Attack - Discography", cands)
        assertNotIn("Les Inrocks - 20 ans", boxsets.toLookUp(cands))  // one album already
        lateinit var lookup: Mock
        patch(boxsets, "lookup", sideEffect = ::_fakeLookup) { m ->
            lookup = m
            assertTrue(boxsets.runPass())
        }
        assertEqual(lookup.callCount, 2)
        scanner.rebuildAlbums()
        assertEqual(_titles(), listOf("20 ans", "Blue Lines", "Mezzanine", "Singles 90/98"))
        val box = database.query("SELECT id, artist, track_count, folder FROM albums WHERE title = 'Singles 90/98'")[0]
        assertEqual(Pair(box["artist"], box["track_count"]), Pair("Massive Attack", 5))
        val tracks = database.getAlbum(long(box["id"]))["tracks"]
        // the box's order (Teardrop is CD 1), each disc keeps its own title; the tags' disc numbers are kept
        assertEqual(tracks.filter { t -> t["track_no"] == 1 }.map { t -> Pair(t["disc_no"], t["disc_title"]) }, listOf(Pair(1, "Teardrop"), Pair(2, "Angel")))
        assertEqual(database.query("SELECT disc_no FROM tracks WHERE album IN ('Angel', 'Teardrop')").map { r -> r["disc_no"] }.toMutableSet(), mutableSetOf(1))
    }

    @Test fun test_3_stable_after_grouping() {
        lateinit var lookup: Mock
        patch(boxsets, "lookup") { m ->
            lookup = m
            assertFalse(boxsets.runPass())  // nothing to look up again, the box is kept
        }
        lookup.assertNotCalled()
        val keys = database.query("SELECT key FROM albums").map { r -> r["key"] }.toMutableSet()
        scanner.rebuildAlbums()
        assertEqual(keys, database.query("SELECT key FROM albums").map { r -> r["key"] }.toMutableSet())
    }

    @Test fun test_4_retry_at_resync() {
        boxsets.requestRetry()
        lateinit var lookup: Mock
        patch(boxsets, "lookup", returnValue = null) { m ->
            lookup = m
            boxsets.runPass()
        }
        assertEqual(lookup.callArgsList.map { c -> c.args[0] }, listOf("Massive Attack - Discography"))  // only what was not found
        val found = database.query("SELECT discs FROM u.box_sets WHERE status = 'found'")
        assertEqual(len(json.loads(found[0]["discs"] as String)), 2)
    }

    fun _key(title: Any?): Any? {
        return database.query("SELECT key FROM albums WHERE title = ?", title)[0]["key"]
    }

    @Test fun test_5_box_kept_when_musicbrainz_fails() {
        // the folder changed (a retagged track) and MusicBrainz is down: the box stays a box until it answers
        database.lock().hold {
            database.conn().execute("UPDATE u.box_sets SET signature = 'changed' WHERE parent = 'Massive Attack - Singles 90-98'")
            database.conn().commit()
        }
        patch(boxsets, "lookup", sideEffect = OSError("MusicBrainz down")) {
            boxsets.runPass()
        }
        val row = database.query("SELECT status, signature FROM u.box_sets WHERE parent = 'Massive Attack - Singles 90-98'")[0]
        assertEqual(Pair(row["status"], row["signature"]), Pair("found", "changed"))  // looked up again at the next pass
        scanner.rebuildAlbums()
        assertIn("Singles 90/98", _titles())
    }

    @Test fun test_6_split_box_shares_the_owner_data() {
        val box = _key("Singles 90/98")
        val angel = database.query("SELECT path FROM tracks WHERE album = 'Angel' ORDER BY track_no")[0]["path"]
        database.lock().hold {
            val c = database.conn()
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'trip hop', 0)", box)
            c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", box)
            c.execute(
                "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at)" +
                " VALUES (?, ?, 'Angel', 'Massive Attack', 'Singles 90/98', 60, 0)",
                angel, box,
            )
            c.execute("DELETE FROM u.box_sets WHERE parent = 'Massive Attack - Singles 90-98'")  // no longer a box
            c.commit()
        }
        val before = scanner.groupingCount()
        scanner.rebuildAlbums()
        assertEqual(scanner.groupingCount(), before + 1)  // the browser reloads its album list
        assertTrue(_titles().toMutableSet().containsAll(listOf("Angel", "Teardrop")))
        for (title in listOf("Angel", "Teardrop")) {  // tags and the like go to each album of the box
            val key = _key(title)
            assertEqual(database.query("SELECT tag FROM u.album_tags WHERE album_key = ?", key).map { r -> r["tag"] }, listOf("trip hop"))
            assertEqual(len(database.query("SELECT 1 FROM u.likes WHERE kind = 'album' AND key = ?", key)), 1)
        }
        assertEqual(database.query("SELECT album_key FROM u.plays WHERE track_path = ?", angel)[0]["album_key"], _key("Angel"))
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.album_tags WHERE album_key = ?", box)[0]["n"], 0)
    }

    @Test fun test_7_no_longer_a_box_the_albums_come_apart() {
        patch(boxsets, "lookup", sideEffect = ::_fakeLookup) {
            boxsets.runPass()
        }
        scanner.rebuildAlbums()
        assertIn("Singles 90/98", _titles())
        database.lock().hold {
            database.conn().execute("UPDATE u.box_sets SET signature = 'changed' WHERE parent = 'Massive Attack - Singles 90-98'")
            database.conn().commit()
        }
        patch(boxsets, "lookup", returnValue = null) {
            assertTrue(boxsets.runPass(), "the albums must be grouped again")
            scanner.rebuildAlbums()
            assertTrue(_titles().toMutableSet().containsAll(listOf("Angel", "Teardrop")))
            assertFalse(boxsets.runPass(), "once")
        }
    }
}


/** A box of compilations: "Various" and "Various Artists", or no album artist tag at all, are one artist. */
class CompilationTest : TestCase() {
    fun _unit(artists: Any?, tagged: Any?): Dict {
        @Suppress("UNCHECKED_CAST")
        return dictOf("artists" to Counter(artists as Map<String, Int>), "tagged" to tagged)
    }

    @Test fun test_various_spellings_and_untagged_compilations() {
        assertEqual(boxsets._unitArtist(_unit(dictOf("Various" to 10), 10)), "")
        assertEqual(boxsets._unitArtist(_unit(dictOf("Various Artists" to 12), 12)), "")
        assertEqual(boxsets._unitArtist(_unit(dictOf("A" to 2, "B" to 1, "C" to 1, "D" to 1), 0)), "")  // no tag, many artists
        assertEqual(boxsets._unitArtist(_unit(dictOf("Massive Attack" to 3, "Tricky" to 1), 0)), "Massive Attack")
        assertEqual(boxsets._unitArtist(_unit(dictOf("A" to 2, "B" to 1, "C" to 1), 4)), "A")  // tagged: trust the tag
    }
}


/** The folders that may be a box, and what MusicBrainz is asked about one (its answers are made up). */
class LookUpTest : TestCase() {
    lateinit var out: io.StringIO
    var n = 0

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        addCleanup { close() }
        for (p in listOf(patcher(config, "METADATA_ONLINE", true), patcher(boxsets, "_retry", threading.Event()))) {
            p.start()
            addCleanup { p.stop() }
        }
        out = io.StringIO()
        val quiet = patcher(sys, "stdout", out)
        quiet.start()
        addCleanup { quiet.stop() }
    }

    fun close() {
        database.conn().close()
        database._conn = null
    }

    fun album(folder: String, artist: String = "Fern", titles: List<String> = listOf("One", "Two"), albumId: Int? = null) {
        n += 1
        database.lock().hold {
            for ((at, t) in titles.withIndex()) {
                val i = at + 1
                database.conn().execute(
                    "INSERT INTO tracks (path, folder, home_key, mtime, size, title, album, artist, album_artist, disc_no, track_no, album_id)" +
                    " VALUES (?, ?, ?, 0, 1, ?, ?, ?, ?, 0, ?, ?)",
                    "$folder/${f(i, "02")}.flac", folder, folder, t, folder, artist, artist, i, albumId ?: n,
                )
            }
            database.conn().commit()
        }
    }

    fun rows(): Map<Any?, Any?> {
        return database.query("SELECT parent, status, title FROM u.box_sets").associate { r -> r["parent"] to Pair(r["status"], r["title"]) }.toMutableMap()
    }

    fun stored(parent: String, status: String, ageDays: Int, signature: String = "s") {
        boxsets._store(parent, signature, status)
        database.lock().hold {
            database.conn().execute("UPDATE u.box_sets SET fetched_at = fetched_at - ? WHERE parent = ?", ageDays * 86400, parent)
            database.conn().commit()
        }
    }

    @Test fun test_which_folders_are_candidates() {
        album("Box/a")
        album("Box/b", titles = listOf("Three"))
        album("Alone/a")
        album("Two artists/a")
        album("Two artists/b", artist = "Other")
        album("top")
        album("One album/a", albumId = 77)
        album("One album/b", albumId = 77)
        val got = boxsets.candidates()
        assertEqual(got.keys.sorted(), listOf("Box", "One album"))
        val box = got.getValue("Box")
        assertEqual(Triple(box["artist"], box["merged"], box["grouped"]), Triple("Fern", false, false))
        assertTrue(got.getValue("One album")["merged"])
        patch(boxsets, "MAX_ALBUMS", 1) {
            assertEqual(boxsets.candidates(), dictOf())
        }
    }

    @Test fun test_when_a_folder_is_looked_up_again() {
        val cand = dictOf("signature" to "s", "merged" to false)
        class Case(val status: String, val age: Int, val retry: Boolean, vararg val expected: String)
        for (x in listOf(
            Case("not_found", 0, false),
            Case("not_found", 0, true, "P"),
            Case("not_found", 31, false, "P"),
            Case("error", 0, true),
            Case("error", 2, false, "P"),
            Case("found", 99, true),
        )) {
            stored("P", x.status, x.age)
            assertEqual(boxsets.toLookUp(mapOf("P" to cand), x.retry), x.expected.toList(), Triple(x.status, x.age, x.retry))
        }
        assertEqual(boxsets.toLookUp(mapOf("P" to dictOf(*cand.pairs, "signature" to "new"))), listOf("P"))
        assertEqual(boxsets.toLookUp(mapOf("P" to dictOf(*cand.pairs, "signature" to "new", "grouped" to true))), listOf<Any?>(), "the owner's set stands")
        assertEqual(boxsets.toLookUp(mapOf("Q" to dictOf(*cand.pairs, "merged" to true))), listOf<Any?>(), "one album already")
    }

    @Test fun test_an_offline_server_asks_nothing() {
        album("Box/a")
        album("Box/b")
        patch(config, "METADATA_ONLINE", false) { patch(boxsets, "lookup") { lookup ->
            assertFalse(boxsets.runPass())
            lookup.assertNotCalled()
        } }
    }

    @Test fun test_a_failed_look_is_noted_and_a_folder_that_went_is_forgotten() {
        album("Box/a")
        album("Box/b")
        boxsets._store("Gone", "s", "found", dictOf("title" to "Old"))
        patch(boxsets, "lookup", sideEffect = OSError("down")) {
            assertTrue(boxsets.runPass(), "the box that went must be taken apart")
        }
        assertEqual(rows(), dictOf("Box" to Pair("error", "")))
        assertEqual(boxsets.state(), dictOf("running" to false, "done" to 1, "total" to 1, "found" to 0))
        assertIn("down", out.getvalue())
    }

    @Test fun test_the_release_is_the_one_with_the_same_discs_and_the_closest_name() {
        val cand = dictOf("artist" to "Fern", "discs" to mutableListOf(Triple("Fern - The Boxed Years/a", 1, listOf("One", "Two")), Triple("Fern - The Boxed Years/b", 1, listOf("Three"))))

        fun release(mbid: String, title: String, discs: List<List<String>>): Dict {
            val media = discs.mapIndexed { i, t -> dictOf("position" to i + 1, "track-count" to len(t), "tracks" to t.map { x -> dictOf("title" to x) }) }
            return dictOf("id" to mbid, "title" to title, "media" to media, "artist-credit" to mutableListOf(dictOf("name" to "Fern", "joinphrase" to " & "), dictOf("name" to "Moss")))
        }

        val right = mutableListOf(listOf("One", "Two"), listOf("Three"))
        val found = mutableListOf(
            release("short", "The Boxed Years", listOf(listOf("One"))),
            release("far", "Something Else Entirely", right),
            release("near", "The Boxed Years", right),
        )
        val asked = mutableListOf<String>()

        fun http(url: String, tries: Any?, most: Any?): Any? {
            asked.add(url)
            if ("/release/?" in url) {
                return dictOf("releases" to found)
            }
            val mbid = url.split("/release/")[1].split("?")[0]
            return found.first { r -> r["id"] == mbid }
        }

        val got = patch(metadata, "httpJson", ::http) { boxsets.lookup("Fern - The Boxed Years", cand)!! }
        assertEqual(Triple(got["mbid"], got["title"], got["artist"]), Triple("near", "The Boxed Years", "Fern & Moss"))
        assertEqual(got["discs"], dictOf("Fern - The Boxed Years/a\u001f1" to 1, "Fern - The Boxed Years/b\u001f1" to 2))
        assertEqual(asked.map { u -> u.split("?")[0].split("/release/")[1] }, listOf("", "", "near"))
        assertIn("artist%3A%22Fern%22+AND+mediums%3A2", asked[0])
        assertIn("release%3A%28", asked[1])
    }

    @Test fun test_no_release_with_these_songs_is_not_found() {
        val cand = dictOf("artist" to "", "discs" to mutableListOf(Triple("Mix/a", 1, listOf("One", "Two")), Triple("Mix/b", 1, listOf("Three"))))
        val other = dictOf("id" to "o", "media" to mutableListOf(dictOf("position" to 1, "track-count" to 2, "tracks" to mutableListOf(dictOf("title" to "Zz"), dictOf("title" to "Qq"))),
                                      dictOf("position" to 2, "track-count" to 1, "tracks" to mutableListOf(dictOf("title" to "Xx")))))
        val asked = mutableListOf<String>()

        fun http(url: String, tries: Any?, most: Any?): Any? {
            asked.add(url)
            return if ("/release/?" in url) dictOf("releases" to mutableListOf(other)) else other
        }

        patch(metadata, "httpJson", ::http) {
            assertIsNone(boxsets.lookup("Mix", cand))
        }
        assertNotIn("artist", asked[0], "a compilation is asked for by its name alone")
        assertEqual(len(asked), 2)
        assertEqual(boxsets._titlesAlike(listOf(), listOf("a")), 0.0)
        assertEqual(boxsets._titlesAlike(listOf("a"), listOf()), 0.0)
    }

    @Test fun test_without_a_name_and_an_artist_nothing_is_asked() {
        patch(metadata, "httpJson") { http ->
            assertIsNone(boxsets.lookup("1999", dictOf("artist" to "", "discs" to mutableListOf(Triple("1999/a", 1, listOf("One"))))))
            http.assertNotCalled()
        }
    }
}
