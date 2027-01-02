/** New music while it is being copied: each file read once its own copy is done, the album filling in, marked arriving
 * until its folder is quiet; the folder check that finds new and removed folders between scans. */
package test_new_music

import base.*
import org.junit.Test
import server.*
import testing.*

var FFMPEG = shutil.which("ffmpeg")


/** What os.scandir gave, from a list. */
typealias _Listed = os.ScandirIterator


fun _tone(path: Path, title: String, album: String, track: Int) {
    path.parent.mkdir(parents = true, existOk = true)
    subprocess.run(
        listOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-metadata", "title=$title",
         "-metadata", "artist=Artist", "-metadata", "album=$album", "-metadata", "track=$track", str(path)), check =
        true,
    )
}


fun _image(path: Path) {
    subprocess.run(listOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "color=c=red:s=64x64", "-frames:v", "1", str(path)), check = true)
}


/** As a finished copy that kept the original's date. */
fun _age(path: Path, seconds: Double) {
    val t = time.time() - seconds
    os.utime(path, Pair(t, t))
}


class NewMusicTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var music: Path
    var saved: () -> Unit = {}
    lateinit var complete: Mock
    lateinit var whole: Path
    override fun setUp() {
        org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        music = root / "music"
        music.mkdir()
        val MUSIC_DIR_ = config.MUSIC_DIR; val ART_DIR_ = config.ART_DIR; val MUSIC_DIR_DISPLAY_ = config.MUSIC_DIR_DISPLAY
        val METADATA_ONLINE_ = config.METADATA_ONLINE; val SETTINGS_FILE_ = renderers.SETTINGS_FILE
        saved = {
            config.MUSIC_DIR = MUSIC_DIR_; config.ART_DIR = ART_DIR_; config.MUSIC_DIR_DISPLAY = MUSIC_DIR_DISPLAY_; config.METADATA_ONLINE = METADATA_ONLINE_; renderers.SETTINGS_FILE = SETTINGS_FILE_
        }
        config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.MUSIC_DIR_DISPLAY = str(music); config.METADATA_ONLINE = false
        renderers.SETTINGS_FILE = root / "settings.json"
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        clear()
        complete = patcher(scanner, "_albumsComplete", sideEffect = null).start()
        addCleanup { patchStopall() }
        // a whole file, to copy in parts
        whole = root / "whole.flac"
        _tone(whole, "Two", "Album", 2)
    }

    override fun tearDown() {
        clear()
        saved()
        tmp.cleanup()
    }

    @Test fun test_music_that_is_not_read_is_counted_by_kind() {
        val folder = music / "Kim" / "Two"
        folder.mkdir(parents = true)
        shutil.copy(whole, folder / "1.flac")
        for (name in listOf("2.dsf", "3.DSF", "4.ogg", "cover.jpg", "rip.log", "list.m3u", "._5.dsf")) {
            (folder / name).writeBytes(b("x"))
        }
        (music / "@eaDir").mkdir()  // the NAS's own
        (music / "@eaDir" / "6.dsf").writeBytes(b("x"))
        val changes = scanner.scan()
        assertEqual(Pair(changes["files"], changes["left_out"]), Pair(1, dictOf("DSF" to 2, "OGG" to 1)))
        assertEqual(scanner.state()["error"], "", "nothing is wrong with them")
        for (f in (folder.glob("*.[dD][sS][fF]") + listOf(folder / "4.ogg"))) {
            f.unlink()
        }
        assertNotIn("left_out", scanner.scan(), "nothing is said when there are none")
    }

    @Test fun test_a_track_that_left_counts_even_when_the_scan_breaks_off() {
        for (n in listOf(1, 2)) {
            shutil.copy(whole, music / "$n.flac")
        }
        scanner.scan()
        (music / "1.flac").unlink()
        val before = scanner.groupingCount()
        patch(moved, "followPlaces", sideEffect = OSError("the disk is full")) { suppress<OSError> {
            scanner.scan()
        } }
        assertEqual(tracks(), listOf("2.flac"))
        assertGreater(scanner.groupingCount(), before)
    }

    companion object {
        fun clear() {
            scanner._seen.clear()
            scanner._arriving.clear()
            scanner._dirs.clear()
            scanner._damaged.clear()
            scanner._tries.clear()
            scanner._lost.clear()
        }
    }

    fun tracks(): List<String> {
        return database.query("SELECT path FROM tracks").map { r -> r.str("path") }.sorted()
    }

    fun look(check: Boolean = false): Any? {
        return scanner.watchStep(libraries.roots(), check)
    }

    /** Time passes for the scanner's clock: what arrived, and the files' own dates. */
    fun later(seconds: Double) {
        for (f in scanner._arriving.keys.toList()) {
            scanner._arriving[f] = scanner._arriving[f]!! - seconds
        }
    }

    @Test fun test_an_album_fills_in_while_it_is_copied() {
        val album = music / "Artist - Album"
        val one = album / "01.flac"
        _tone(one, "One", "Album", 1)
        _age(one, 3600.0)
        val two = album / "02.flac"
        two.writeBytes(whole.readBytes().cut(0, 300))  // the copy of the second track has begun
        scanner.scan(music, settle = true)
        assertEqual(tracks(), listOf("Artist - Album/01.flac"), "the finished track at once, not the one being written")
        assertEqual(scanner.arrivingFolders(), mutableSetOf("Artist - Album"))
        val aid = scanner.arrivingAlbumIds().single()
        assertEqual(database.query("SELECT title FROM albums WHERE id = ?", aid)[0]["title"], "Album")

        two.writeBytes(whole.readBytes())  // the copy goes on (written now)
        look()
        assertEqual(len(tracks()), 1, "still being written")
        _age(two, 600.0)  // the copy ends: the original's date is set on it
        look()
        assertEqual(len(tracks()), 1, "it changed since the last look: one more look")
        look()
        assertEqual(tracks(), listOf("Artist - Album/01.flac", "Artist - Album/02.flac"), "unchanged: read")
        assertEqual(scanner.arrivingFolders(), mutableSetOf("Artist - Album"), "the album may still grow")
        complete.assertNotCalled()

        later(scanner.FOLDER_QUIET + 1)
        look()
        assertEqual(scanner.arrivingFolders(), mutableSetOf<String>(), "nothing arrived for a while: complete")
        complete.assertCalledOnce()
    }

    @Test fun test_a_file_dated_in_the_future_is_read_once_it_stays_the_same() {
        val f = music / "Artist - Album" / "01.flac"
        f.parent.mkdir()
        f.writeBytes(whole.readBytes().cut(0, 300))
        _age(f, -86400.0)  // a wrong clock: dated tomorrow
        scanner.scan(music, settle = true)
        f.writeBytes(whole.readBytes())
        _age(f, -86500.0)
        look()
        assertEqual(tracks(), listOf<Any?>(), "new, then changed: still being copied")
        look()
        assertEqual(tracks(), listOf("Artist - Album/01.flac"), "unchanged since the last look")
        later(scanner.FOLDER_QUIET + 1)
        look()
        assertEqual(scanner.arrivingFolders(), mutableSetOf<String>())
    }

    @Test fun test_a_file_moved_in_whole_is_read_at_once() {
        val f = music / "Artist - Moved" / "01.flac"
        _tone(f, "One", "Moved", 1)
        _age(f, 3600.0)
        scanner.scan(music, settle = true)
        assertEqual(tracks(), listOf("Artist - Moved/01.flac"))
        assertEqual(scanner.arrivingFolders(), mutableSetOf<String>(), "nothing was being copied")
    }

    @Test fun test_the_folder_check_finds_new_and_removed_folders() {
        val old = music / "Artist - Old" / "01.flac"
        _tone(old, "Old", "Old", 1)
        _age(old, 3600.0)
        scanner.scan(music, settle = true)  // records every folder's date
        val new = music / "Artist - New" / "01.flac"
        _tone(new, "New", "New", 1)
        _age(new, 3600.0)
        look()
        assertEqual(tracks(), listOf("Artist - Old/01.flac"), "without the folder check, nothing is looked at")
        look(check = true)
        assertEqual(tracks(), listOf("Artist - New/01.flac", "Artist - Old/01.flac"), "a new folder: its files")
        shutil.rmtree(music / "Artist - Old")
        look(check = true)
        assertEqual(tracks(), listOf("Artist - New/01.flac"), "a folder gone: its tracks leave")
        assertEqual(database.query("SELECT title FROM albums")[0]["title"], "New")
    }

    /** 2026-12-18: an album copied with its files' dates kept, the copy over before the folder check found it, so never
     * arriving. The page was told to reload before the cover was made and not again (a blank tile on the wall until the
     * next full scan), and the slow work (album info, the cover search) waited for that scan too. */
    @Test fun test_a_copy_over_before_the_folder_check_shows_its_cover_and_is_complete() {
        val old = music / "Artist - Old" / "01.flac"
        _tone(old, "Old", "Old", 1)
        _age(old, 3600.0)
        scanner.scan(music, settle = true)  // records every folder's date
        val new = music / "Artist - New"
        for (n in listOf(1, 2)) {
            _tone(new / "0$n.flac", "T$n", "New", n)
            _age(new / "0$n.flac", 3600.0)
        }
        _image(new / "cover.png")
        val atArt = mutableListOf<Long>()
        val store = original(scanner, "_storeArt")

        val stored = { album: Any?, digest: Any?, src: Any?, mtime: Any? ->
            store(album, digest, src, mtime)
            atArt.add(long(scanner.groupingCount()))
            Unit
        }

        patch(scanner, "_storeArt", stored) {
            look(check = true)
        }
        val (art) = database.query("SELECT art_hash FROM albums WHERE title = 'New'").map { r -> r["art_hash"] }
        assertTrue(art, "the folder image is the cover")
        assertTrue(atArt)
        assertGreater(scanner.groupingCount(), atArt.max(), "the page reloads its list once the cover is made")
        assertEqual(scanner.arrivingFolders(), mutableSetOf<String>(), "nothing was being copied")
        complete.assertCalledOnce()  // album info, loudness, then the cover search: now, not at the next full scan

        complete.resetMock()
        look(check = true)
        complete.assertNotCalled()  // nothing new
    }

    @Test fun test_a_cover_copied_after_the_tracks_reaches_the_page() {
        val f = music / "Artist - Album" / "01.flac"
        _tone(f, "One", "Album", 1)
        _age(f, 3600.0)
        scanner.scan(music, settle = true)
        assertEqual(database.query("SELECT art_hash FROM albums")[0]["art_hash"], "")
        val before = scanner.groupingCount()
        _image(f.parent / "cover.jpg")
        look(check = true)
        assertTrue(database.query("SELECT art_hash FROM albums")[0]["art_hash"])
        assertGreater(scanner.groupingCount(), before, "no track changed, but the wall must show the cover")
        complete.assertNotCalled()  // no music came in
    }

    @Test fun test_the_next_disc_and_the_next_album_of_a_copy_are_found_without_the_folder_check() {
        val first = music / "Artist - Set" / "CD1" / "01.flac"
        first.parent.mkdir(parents = true)
        first.writeBytes(whole.readBytes().cut(0, 300))
        scanner.scan(music, settle = true)
        assertEqual(scanner.arrivingFolders(), mutableSetOf("Artist - Set/CD1"))
        val disc2 = music / "Artist - Set" / "CD2" / "01.flac"
        _tone(disc2, "D2", "Set", 1)
        _age(disc2, 600.0)
        look()
        assertIn("Artist - Set/CD2/01.flac", tracks(), "the next disc, beside the one arriving")

        val album = music / "Artist - Album" / "01.flac"
        album.parent.mkdir()
        album.writeBytes(whole.readBytes().cut(0, 300))
        scanner._seen.clear()
        scanner._arriving.clear()
        scanner.scan(music, settle = true)  // a copy of several albums, the first one arriving
        val nxt = music / "Artist - Next" / "01.flac"
        _tone(nxt, "N", "Next", 1)
        _age(nxt, 600.0)
        look()
        assertIn("Artist - Next/01.flac", tracks(), "the next album of the copy, beside the one arriving")
    }

    @Test fun test_the_slow_work_waits_for_a_complete_album() {
        val f = music / "Artist - Album" / "01.flac"
        _tone(f, "One", "Album", 1)
        _age(f, 3600.0)
        scanner.scan(music, settle = true)
        val (aid, key) = database.query("SELECT id, key FROM albums").map { r -> Pair(r.long("id"), r.str("key")) }.single()
        assertIn(aid, metadata.albumsToFetch())
        assertIn(key, loudness._todo())
        assertEqual(covers.albumsWithoutCover().map { a -> a["id"] }, listOf(aid))
        patch(scanner, "arrivingAlbumIds", returnValue = mutableSetOf(aid)) {
            assertNotIn(aid, metadata.albumsToFetch(), "album info: once complete")
            assertNotIn(key, loudness._todo(), "loudness: once complete")
            assertEqual(covers.albumsWithoutCover(), listOf<Any?>(), "the cover search: once complete (its image may come last)")
            patch(duplicates, "_albums", returnValue = listOf(dictOf("id" to aid, "title" to "Album"))) {
                assertEqual(duplicates.find()["groups"], listOf<Any?>(), "not a duplicate while it arrives")
            }
            val e = assertRaises<trash.RemoveError> {
                trash.plan(aid, aid + 1)
            }
            assertEqual(e.status, 409)
        }
    }

    @Test fun test_the_check_period_is_a_setting() {
        assertEqual(scanner.checkMinutes(), config.SCAN_CHECK_MIN)
        scanner.setCheckMinutes(15)
        assertEqual(Pair(scanner.checkMinutes(), scanner.state()["check_min"]), Pair(15, 15))
        scanner.setCheckMinutes(0)
        assertEqual(scanner.checkMinutes(), 0, "off")
        assertRaises<ValueError> {
            scanner.setCheckMinutes(7)
        }
        assertEqual(scanner.state()["arriving"], dictOf("folders" to 0, "albums" to mutableListOf<Any?>()))
    }

    @Test fun test_no_folder_check_before_a_first_look() {
        assertEqual(scanner._changedFolders(libraries.roots()), mutableSetOf<String>(), "nothing to compare with yet")
    }

    /** A track without tags, as a finished copy with its old date. */
    fun rip(name: String, seconds: Double = 1.0) {
        val path = music / name
        path.parent.mkdir(parents = true, existOk = true)
        with_(wave.open(str(path), "wb")) { w ->
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(8000)
            w.writeframes(ByteArray(int(16000 * seconds)))
        }
        _age(path, 3600.0)
    }

    fun cue(name: String, titles: Dict, album: String = "Orbits") {
        val lines = (listOf("PERFORMER \"Ada\"\nTITLE \"$album\"") + titles.map { (f, t) -> "FILE \"$f\" WAVE\n  TITLE \"${s(t)}\"\n  PERFORMER \"Ada\"" }).toMutableList()
        (music / name).writeText("\n".join(lines))
        _age(music / name, 3600.0)
    }

    fun titles(): MutableMap<String, Pair<String, String>> {
        return database.query("SELECT path, title, album FROM tracks").associate { r -> r.str("path").rpartition("/").third to Pair(r.str("title"), r.str("album")) }.toMutableMap()
    }

    /** The tracks read before it kept "01" and the folder's name, for good: one album became two. */
    @Test fun test_a_cue_sheet_that_comes_after_its_tracks() {
        rip("Seed/01.wav")
        scanner.scan(settle = true)
        rip("2001 - Trio/01.wav", 1.1)
        look(check = true)
        assertEqual(titles()["01.wav"]!!.first, "01")
        cue("2001 - Trio/a.cue", dictOf("01.wav" to "Dawn", "02.wav" to "Glass"))
        (music / "2001 - Trio/._a.cue").writeBytes(b("\u0000\u0005\u0016\u0007"))  // beside it, from macOS: the first by name
        rip("2001 - Trio/02.wav", 1.2)
        (music / "Seed/01.wav").unlink()
        look(check = true)
        assertEqual(titles(), dictOf("01.wav" to Pair("Dawn", "Orbits"), "02.wav" to Pair("Glass", "Orbits")))
        assertEqual(len(database.query("SELECT id FROM albums")), 1)
        assertEqual(scanner.scan(settle = true)["probed"], 0, "read again once only")
    }

    @Test fun test_another_cue_sheet_reads_the_tracks_again() {
        rip("Trio/01.wav")
        cue("Trio/a.cue", dictOf("01.wav" to "Dwan"))
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn, corrected"))
        assertEqual(scanner.scan(settle = true)["probed"], 1)
        assertEqual(titles()["01.wav"]!!.first, "Dawn, corrected")
    }

    @Test fun test_a_cue_sheet_that_cannot_be_read_takes_no_name_away() {
        rip("Trio/01.wav")
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn"))
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn, corrected"))
        patch(Path::class, "readBytes", sideEffect = PermissionError()) {
            assertEqual(scanner.scan(settle = true)["probed"], 0)
        }
        assertEqual(titles()["01.wav"]!!.first, "Dawn")
        scanner.scan(settle = true)  // it can be read again, with the same date
        assertEqual(titles()["01.wav"]!!.first, "Dawn, corrected")
    }

    @Test fun test_a_cue_sheet_without_names_takes_none_away() {
        rip("Trio/01.wav")
        cue("Trio/b.cue", dictOf("01.wav" to "Dawn"))
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "...."), "")  // the first by name
        scanner.scan(settle = true)
        assertEqual(titles()["01.wav"], Pair("Dawn", "Orbits"))
        (music / "Trio/a.cue").unlink()
        cue("Trio/b.cue", dictOf("01.wav" to ""), "....")
        (music / "Trio/b.cue").writeText("FILE \"01.wav\" WAVE")
        scanner.scan(settle = true)
        assertEqual(titles()["01.wav"], Pair("Dawn", "Orbits"))
    }

    @Test fun test_one_cue_sheet_that_cannot_be_read_does_not_hide_the_other() {
        rip("Trio/01.wav")
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn"))
        cue("Trio/b.cue", dictOf("02.wav" to "Glass"))
        val real = original(Path::class, "readBytes"); val refused = Mock(sideEffect = PermissionError())
        patch(Path::class, "readBytes", { p: Path -> if (p.name == "b.cue") refused(p) else real(p) }) {
            scanner.scan(settle = true)
        }
        assertEqual(titles()["01.wav"], Pair("Dawn", "Orbits"))
    }

    @Test fun test_a_senseless_cue_sheet_never_stops_a_scan() {
        rip("Trio/01.wav")
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn"))
        with_(open(music / "Trio/a.cue", "a")) { f ->
            f.write("\n    INDEX ${s("9".repeat(5000))} 00:00:00\n")
        }
        rip("New/01.wav", 1.1)
        assertEqual(scanner.scan(settle = true)["files"], 2)
        assertEqual(titlesOf("Trio"), listOf("Dawn"))
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn, corrected"))
        rip("Newer/01.wav", 1.2)
        patch(tags, "readCue", sideEffect = ValueError("whatever")) {
            assertEqual(scanner.scan(settle = true)["files"], 3)
        }
        assertEqual(titlesOf("Trio"), listOf("Dawn"), "it takes no name away")
        scanner.scan(settle = true)
        assertEqual(titlesOf("Trio"), listOf("Dawn, corrected"))
    }

    fun titlesOf(folder: String): List<String> {
        return database.query("SELECT title FROM tracks WHERE folder = ? ORDER BY path", folder).map { r -> r.str("title") }
    }

    @Test fun test_a_track_that_cannot_be_opened_for_a_while_gets_its_new_name_later() {
        skipIf(os.geteuid() == 0, "root opens everything")
        rip("Trio/01.wav")
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn"))
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn, corrected"))
        (music / "Trio/01.wav").chmod(0)
        for (_ in 0 until scanner.CUE_TRIES + 1) {
            scanner.scan(settle = true)
        }
        assertEqual(titlesOf("Trio"), listOf("Dawn"))
        (music / "Trio/01.wav").chmod(420)
        scanner.scan(settle = true)
        assertEqual(titlesOf("Trio"), listOf("Dawn, corrected"))
    }

    @Test fun test_a_damaged_track_is_not_read_at_every_scan_for_a_new_cue_sheet() {
        rip("Trio/01.wav")
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn"))
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn, corrected"))
        val read: Mock
        patch(media, "about", returnValue = null) { m ->
            read = m
            for (_ in 0 until 8) {
                scanner.scan(settle = true)
            }
        }
        assertEqual(read.callCount, scanner.CUE_TRIES)
        assertEqual(titles()["01.wav"]!!.first, "Dawn")
    }

    @Test fun test_a_track_that_was_not_read_again_does_not_hold_up_the_others() {
        for (f in listOf("01.wav", "02.wav")) {
            rip("Trio/$f")
        }
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn", "02.wav" to "Glass"))
        scanner.scan(settle = true)
        cue("Trio/a.cue", dictOf("01.wav" to "Dawn, corrected", "02.wav" to "Glass, corrected"))
        val real = original(scanner, "_probeOne")
        patchMultiple(scanner, "_probeOne" to { libs: Any?, p: String, c: Any?, l: Any? -> if ("02" in p) null else real(libs, p, c, l) }, "_opens" to { rel: Any?, libs: Any? -> false }) {
            scanner.scan(settle = true)
        }
        val read: Mock
        patch(scanner, "_probeOne", wraps = real) { m ->
            read = m
            scanner.scan(settle = true)
            scanner.scan(settle = true)
        }
        assertEqual(read.callArgsList.map { c -> c.args[1] }, listOf("Trio/02.wav"))
        assertEqual(titles().values.map { (t, _) -> t }.toMutableSet(), mutableSetOf("Dawn, corrected", "Glass, corrected"))
    }

    @Test fun test_file_names_that_say_much_do_not_hide_the_album_of_a_cue_sheet() {
        rip("2001 - Trio/01 - Ada - Dawn.wav")
        scanner.scan(settle = true)
        cue("2001 - Trio/a.cue", dictOf("01 - Ada - Dawn.wav" to "Dawn"), "Orbits (Live)")
        scanner.scan(settle = true)
        assertEqual(titles().values.toMutableList(), listOf(Pair("Dawn", "Orbits (Live)")))
    }

    @Test fun test_a_cue_sheet_for_each_disc_in_one_folder() {
        rip("Trio/2-01.wav")
        cue("Trio/CD2.cue", dictOf("2-01.wav" to "Glass"))
        scanner.scan(settle = true)
        rip("Trio/1-01.wav")
        cue("Trio/CD1.cue", dictOf("1-01.wav" to "Dawn"))
        scanner.scan(settle = true)
        assertEqual(titles(), dictOf("1-01.wav" to Pair("Dawn", "Orbits"), "2-01.wav" to Pair("Glass", "Orbits")))
    }

    /** The first scan that looks at cue sheets: a library full of them is not read anew. */
    @Test fun test_an_update_reads_only_what_a_cue_sheet_can_name() {
        _tone(music / "Tagged/01.flac", "One", "Album", 1)
        _age(music / "Tagged/01.flac", 3600.0)
        cue("Tagged/a.cue", dictOf("01.flac" to "Another"))
        rip("Split/01.wav")
        cue("Split/a.cue", dictOf("01.wav" to "Dawn"))
        scanner.scan(settle = true)
        database.lock().hold {
            database.conn().execute("UPDATE tracks SET title = '01', artist = '', album = 'Split' WHERE path = 'Split/01.wav'")
            database.conn().execute("UPDATE tracks SET cue = ''")
            database.conn().commit()
        }
        assertEqual(scanner.scan(settle = true)["probed"], 1)
        assertEqual(titles().values.map { (t, _) -> t }.toMutableSet(), mutableSetOf("One", "Dawn"))
        assertEqual(scanner.scan(settle = true)["probed"], 0)
    }

    /** An album called "...And More" and an artist called ".38 Something" were taken for hidden folders and never shown. */
    @Test fun test_music_whose_name_begins_with_a_dot() {
        val names = listOf("Artist/...And More/01.flac", ".38 Something/Album/01.flac", "Artist/Album/...Once More.flac")
        val hidden = listOf("Artist/Album/._...Once More.flac", "Artist/Album/.01.part.flac.x", ".wax-trash/2026/01.flac", ".hidden/01.flac", ".Trashes/01.flac")
        for ((i, name) in (names + hidden).withIndex()) {
            val n = i + 1
            if (name.endsWith(".flac")) _tone((music / name), "T$n", "A$n", n) else (music / name).writeBytes(b("x"))
            _age((music / name), 3600.0)
        }
        _image(music / "Artist/...And More/...front.jpg")
        scanner.scan(music, settle = true)
        assertEqual(tracks().sorted(), names.sorted(), "a full scan")
        assertTrue(database.query("SELECT art_hash FROM albums WHERE title = 'A1'")[0]["art_hash"], "its cover too")
        _tone(music / "Artist/...Later/..One.flac", "Later", "Later", 1)
        _age(music / "Artist/...Later/..One.flac", 3600.0)
        look(check = true)
        assertEqual(tracks().sorted(), (names + listOf("Artist/...Later/..One.flac")).sorted(), "the folder check")
    }

    /** A name in Latin-1 (an old system's, kept by Linux) reached the database, which refuses it: the scan stopped there,
     * and no music was found at all. */
    @Test fun test_a_name_that_is_not_text_is_left_out_and_said() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        val realWalk = original(os, "walk"); val realScandir = original(os, "scandir")
        val odd = "caf\udce9.flac"  // as Python gives b"caf\xe9.flac" back

        val walk = { top: Any, topdown: Boolean, onerror: Any?, followlinks: Boolean ->
            // base's walk goes into each folder through os.walk again, which Python's does not: only the scanner's own call is changed
            if (Path(top) != music) realWalk(top, topdown, onerror, followlinks) else sequence {
                @Suppress("UNCHECKED_CAST")
                val real = realWalk(top, topdown, onerror, followlinks) as Sequence<Triple<String, MutableList<String>, MutableList<String>>>
                for ((folder, dirs, files) in real) {
                    yield(Triple(folder, if (Path(folder) == Path(top)) (dirs + listOf("\udce9t\udce9")).toMutableList() else dirs, (files + listOf(odd)).toMutableList()))
                }
            }
        }

        val changes: Dict
        patch(os, "walk", walk) {
            changes = scanner.scan()
        }
        assertEqual(tracks(), listOf("Artist - Album/01.flac"))
        assertEqual(changes["odd_names"], 3, "two files, a folder")
        assertIn("names are not valid text", scanner.state()["error"])

        val entry = DirEntry(odd, str(music / "Artist - Album" / "01.flac"))  // a file by what it says of itself, under the odd name
        val listed = { p: Any -> os.ScandirIterator((realScandir(music / "Artist - Album") as os.ScandirIterator).toList() + listOf(entry)) }
        patch(os, "scandir", listed) {
            assertEqual(scanner._listFolders(libraries.roots(), listOf(), mutableSetOf("Artist - Album"), mutableSetOf()).keys.toList(), listOf("Artist - Album/01.flac"))
        }
    }

    @Test fun test_a_damaged_file_is_said_and_not_read_again_until_it_changes() {
        val album = music / "Artist - Album"
        _tone(album / "01.flac", "One", "Album", 1)
        (album / "02.wav").writeBytes(b(""))
        patch(scanner, "_probeOne", wraps = original(scanner, "_probeOne")) { read ->
            val changes = scanner.scan()
            assertEqual(Pair(changes["damaged"], tracks()), Pair(1, listOf("Artist - Album/01.flac")))
            assertRegex(scanner.state()["error"] as String, """^1 file could not be read, empty or damaged: .*Artist - Album/02\.wav$""")
            assertEqual(read.callCount, 2)
            scanner.scan()
            look(check = true)
            assertEqual(read.callCount, 2, "not read again")
            assertIn("02.wav", scanner.state()["error"], "still said")
            _tone(album / "02.wav", "Two", "Album", 2)
            scanner.scan()
        }
        assertEqual(len(tracks()), 2)
        assertEqual(scanner.state()["error"], "")
        (album / "03.flac").writeBytes(b("no music"))
        patch(shutil, "which", returnValue = null) {
            scanner.scan()
        }
        assertEqual(scanner._damaged, dictOf(), "without ffprobe nothing is known about it")
        scanner.scan()
        (album / "03.flac").unlink()
        scanner.scan()
        assertEqual(Pair(scanner._damaged, scanner.state()["error"]), Pair(dictOf(), ""))
    }

    /** The disk had a short fault: the file opens, but gave no music. No date tells that it is over. */
    @Test fun test_a_file_that_seemed_damaged_is_tried_again_a_few_times() {
        val album = music / "Artist - Album"
        _tone(album / "01.flac", "One", "Album", 1)
        _tone(album / "02.flac", "Two", "Album", 2)
        for (f in album.iterdir()) {
            _age(f, 3600.0)
        }
        val real = original(scanner, "_probeOne")
        val fault = { libs: Any?, p: String, c: Any?, l: Any? -> if (p.endsWith("02.flac")) null else real(libs, p, c, l) }

        fun due() {
            scanner._tries.putAll(scanner._tries.entries.associate { (p, x_) -> val (n, at) = x_; p to Pair(n, at - scanner.TRIES_AGAIN[minOf(n, 2)]) })
        }

        patch(scanner, "_probeOne", fault) {
            scanner.scan()
        }
        assertEqual(len(tracks()), 1)
        this.look(check = true)
        assertEqual(len(tracks()), 1, "not at once")
        due()
        this.look(check = true)
        assertEqual(Triple(len(tracks()), scanner._damaged, scanner._tries), Triple(2, dictOf(), dictOf()))

        val broken = album / "03.wav"
        broken.writeBytes(b(""))
        _age(broken, 3600.0)
        patch(scanner, "_probeOne", wraps = real) { read ->
            scanner.scan()
            for (look in List(4) { listOf<() -> Unit>({ scanner.scan() }, { this.look(check = true) }) }.flatten()) {  // the full scan tries it too
                due()
                look()
                look()
            }
            assertEqual(read.callCount, 1 + len(scanner.TRIES_AGAIN), "then it is damaged")
            assertIn("03.wav", scanner.state()["error"])
            _age(broken, 1800.0)
            scanner.scan()
            assertEqual(scanner._tries["Artist - Album/03.wav"]!!.first, 0, "another file: from the start")
        }
    }

    @Test fun test_a_file_that_seemed_damaged_and_goes_is_not_looked_for_without_end() {
        val album = music / "Artist - Album"
        for (n in listOf(1, 2, 3)) {
            _tone(album / "0$n.flac", str(n), "Album", n)
            _age(album / "0$n.flac", 3600.0)
        }
        val real = original(scanner, "_probeOne")
        patch(scanner, "_probeOne", { libs: Any?, p: String, c: Any?, l: Any? -> if ("01" in p) real(libs, p, c, l) else null }) {
            scanner.scan()
        }
        assertEqual(len(scanner._tries), 2)
        scanner._tries.putAll(scanner._tries.keys.toList().associateWith { Pair(0, 0.0) })
        (album / "02.flac").unlink()
        patch(scanner, "_probeOne", returnValue = null) { patch(scanner, "_opens", returnValue = false) {
            look(check = true)
            assertEqual(Pair(scanner._tries, scanner._lost.keys.toList()), Pair(dictOf(), listOf("Artist - Album/03.flac")), "one is gone, one nobody may read now")
            scanner._lost.putAll(scanner._lost.keys.toList().associateWith { time.time() - 2 * scanner.HOLD_MOST })
            look(check = true)
            val scan: Mock
            patch(scanner, "scan", wraps = original(scanner, "scan")) { m ->
                scan = m
                look(check = true)
                look(check = true)
            }
            scan.assertNotCalled()
        } }
    }

    @Test fun test_a_file_put_back_as_it_was_is_not_damaged_any_more() {
        val file = music / "Artist - Album" / "01.wav"
        _tone(file, "1", "Album", 1)
        _age(file, 3600.0)
        scanner.scan()
        val good = file.readBytes(); val when_ = file.stat()
        file.writeBytes(b(""))
        _age(file, 1800.0)
        scanner.scan()
        assertEqual(scanner._tries.keys.toList(), listOf("Artist - Album/01.wav"))
        file.writeBytes(good)
        os.utime(file, ns = Pair(when_.stAtimeNs, when_.stMtimeNs))
        scanner._tries["Artist - Album/01.wav"] = Pair(0, 0.0)
        look(check = true)
        assertEqual(Pair(scanner._tries, scanner._damaged), Pair(dictOf(), dictOf()))
        assertEqual(len(database.query("SELECT 1 FROM tracks")), 1)
    }

    @Test fun test_a_folder_check_that_fails_looks_again() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        _tone(music / "Artist - New" / "01.flac", "One", "New", 1)
        _age(music / "Artist - New" / "01.flac", 60.0)
        patch(scanner, "_listFolders", sideEffect = OSError("away")) { assertRaises<OSError> {
            look(check = true)
        } }
        look(check = true)
        assertEqual(len(tracks()), 2)
    }

    @Test fun test_a_new_album_is_told_of_though_its_cover_fails() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        _tone(music / "Artist - New" / "01.flac", "One", "New", 1)
        _age(music / "Artist - New" / "01.flac", 60.0)
        val before = scanner.groupingCount()
        patch(scanner, "refreshArt", sideEffect = OSError("disk full")) { assertRaises<OSError> {
            look(check = true)
        } }
        look(check = true)  // nothing is new for this one
        assertEqual(len(database.query("SELECT id FROM albums")), 2)
        assertGreater(scanner.groupingCount(), before, "it is in the library: open pages must hear of it")
    }

    @Test fun test_a_file_that_comes_while_its_folder_is_listed_is_found_by_the_next_check() {
        val album = music / "Artist - Album"
        _tone(album / "01.flac", "One", "Album", 1)
        for (p in listOf(album / "01.flac", album, music)) {
            _age(p, 600.0)
        }
        val scandir = original(os, "scandir")

        fun comesAfter(path: Any): Any? {
            val entries = scandir(path) as os.ScandirIterator
            if (Path(path) != album || (album / "02.flac").exists()) {
                return entries
            }
            var listed: List<DirEntry> = listOf()
            with_(entries) {
                listed = entries.toMutableList()
            }
            shutil.copy(whole, album / "02.flac")  // just after the list was made
            _age(album / "02.flac", 600.0)
            return _Listed(listed)
        }

        patch(os, "scandir", { p: Any -> comesAfter(p) }) {
            scanner.scan(settle = true)
        }
        assertEqual(len(tracks()), 1)
        look(check = true)
        assertEqual(len(tracks()), 2)
    }

    @Test fun test_music_behind_a_link_to_a_folder_stays_out() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        val away = Path(tmp.name) / "away"
        _tone(away / "01.flac", "One", "Away", 1)
        _age(away / "01.flac", 600.0)
        (music / "Link").symlinkTo(away, targetIsDirectory = true)
        scanner.scan()
        for (_ in 0 until 2) {
            look(check = true)
            assertEqual(tracks(), listOf("Artist - Album/01.flac"))
        }
    }

    @Test fun test_a_file_that_could_not_be_read_in_a_folder_check_is_tried_at_the_next() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        val new = music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        _age(new, 600.0)
        val before = scanner.groupingCount()
        patch(media, "about", returnValue = null) { patch(scanner, "_opens", returnValue = false) {  // the share stops answering
            look(check = true)
        } }
        assertEqual(Pair(len(tracks()), scanner.groupingCount()), Pair(1, before), "nothing came, and no page loads its list again for nothing")
        look(check = true)
        assertEqual(len(tracks()), 2)
    }

    @Test fun test_a_file_that_could_not_be_read_in_a_full_scan_is_tried_by_the_next_check() {
        val new = music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        patch(media, "about", returnValue = null) { patch(scanner, "_opens", returnValue = false) {
            scanner.scan()
        } }
        _age(new, 600.0)
        look(check = true)
        assertEqual(len(tracks()), 1)
    }

    @Test fun test_a_file_nobody_may_read_is_left_to_the_full_scan_after_an_hour() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        val new = music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        _age(new, 600.0)
        val before = scanner.groupingCount()
        patch(scanner, "_probeOne", returnValue = null) { read -> patch(scanner, "_opens", returnValue = false) {
            for (tried in listOf(1, 2)) {
                look(check = true)
                assertEqual(Pair(read.callCount, scanner.groupingCount()), Pair(tried, before))
            }
            scanner._lost["Artist - New/01.flac"] = scanner._lost["Artist - New/01.flac"]!! - scanner.HOLD_MOST
            look(check = true)
            look(check = true)
            assertEqual(read.callCount, 3, "tried a last time")
        } }
        scanner.scan()
        assertEqual(Pair(len(tracks()), scanner._lost), Pair(2, dictOf()))
    }

    @Test fun test_a_folder_gone_between_its_date_and_its_list_is_looked_at_by_the_next_check() {
        for (name in listOf("Album", "Other")) {
            _tone(music / name / "01.flac", "One", name, 1)
        }
        val scandir = original(os, "scandir")

        fun away(path: Any): Any? {
            if (str(path).endsWith("Other")) {
                throw FileNotFoundError(2, "gone", str(path))
            }
            return scandir(path)
        }

        patch(os, "scandir", { p: Any -> away(p) }) {
            scanner.scan()
        }
        assertEqual(len(tracks()), 1)
        for (f in music.rglob("*.flac")) {
            _age(f, 600.0)
        }
        look(check = true)
        assertEqual(len(tracks()), 2)
    }

    @Test fun test_a_folder_that_could_not_be_listed_in_a_folder_check_is_listed_at_the_next() {
        _tone(music / "Artist - Album" / "01.flac", "One", "Album", 1)
        scanner.scan()
        val new = music / "Artist - New" / "01.flac"
        _tone(new, "One", "New", 1)
        _age(new, 600.0)

        val timesOut = { libs: Any?, missing: Any?, folders: Set<String>, unread: MutableSet<String>, cues: Any?, words: Any? ->
            unread.addAll(folders)
            mutableMapOf<String, Any?>()
        }

        patch(scanner, "_listFolders", timesOut) {
            look(check = true)
        }
        look(check = true)
        assertEqual(len(tracks()), 2)
    }

    @Test fun test_regrouping_writes_only_what_changes() {
        for (n in listOf(1, 2, 3)) {
            _tone(music / "Artist - $n" / "01.flac", "One", str(n), 1)
        }
        scanner.scan()
        val c = database.conn()
        val before = c.totalChanges
        scanner.rebuildAlbums()
        assertEqual(c.totalChanges - before, 0)
        c.execute("UPDATE tracks SET album = 'Other' WHERE path LIKE 'Artist - 2/%'")
        c.commit()
        scanner.rebuildAlbums()
        assertEqual(database.query("SELECT title FROM albums").map { r -> r["title"] }.sorted(), listOf("1", "3", "Other"))
    }

    @Test fun test_one_file_that_fails_does_not_stop_the_scan() {
        for (n in listOf(1, 2)) {
            _tone(music / "Artist - Album" / "0$n.flac", "T$n", "Album", n)
        }
        val real = original(scanner, "_probeOne")

        fun probe(libs: Any?, vpath: String, c: Any?, l: Any?): Any? {
            if (vpath.endsWith("01.flac")) {
                throw RuntimeError("not expected")
            }
            return real(libs, vpath, c, l)
        }

        patch(scanner, "_probeOne", { a: Any?, b: String, c: Any?, d: Any? -> probe(a, b, c, d) }) {
            scanner.scan()
        }
        assertEqual(tracks(), listOf("Artist - Album/02.flac"))
    }
}


/** A share that goes away must not empty the library (2026-12-16: 16,269 of 16,291 tracks left it). */
class VanishingShareTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    var clock: Double = 0.0
    lateinit var music: Path
    lateinit var away: Path

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        music = root / "music"; away = root / "away"
        val MUSIC_DIR_ = config.MUSIC_DIR; val ART_DIR_ = config.ART_DIR; val METADATA_ONLINE_ = config.METADATA_ONLINE; val SETTINGS_FILE_ = renderers.SETTINGS_FILE

        fun restore() {
            config.MUSIC_DIR = MUSIC_DIR_; config.ART_DIR = ART_DIR_; config.METADATA_ONLINE = METADATA_ONLINE_; renderers.SETTINGS_FILE = SETTINGS_FILE_
            NewMusicTest.clear()
            scanner._dirs.clear()
            scanner._doubt = dictOf()
            scanner._trigger.clear()
        }

        addCleanup { restore() }
        config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.METADATA_ONLINE = false; renderers.SETTINGS_FILE = root / "settings.json"
        config.ART_DIR.mkdir()
        for (a in 0 until 10) {
            (music / "Album $a").mkdir(parents = true)
            for (t in 0 until 12) {
                val f = music / "Album $a" / "${f(t, "02d")}.flac"
                f.writeBytes(b("x"))
                _age(f, 3600.0)
            }
        }
        database.connect(root / "library.db", root / "user.db")

        val probe = { libs: Any?, vpath: String, c: Any?, l: Any? ->
            val out: Dict = scanner.TRACK_FIELDS.associateWith { "" as Any? }.toMutableMap()
            out.putAll(dictOf("title" to vpath, "album" to vpath.split("/")[0], "artist" to "X"))
            out.putAll(listOf("track_no", "disc_no", "year", "duration", "sample_rate", "bits", "channels", "has_art").associateWith { 0 })
            out
        }

        val p: Patcher<*> = patcher(scanner, "_probeOne", probe)
        p.start()
        addCleanup { p.stop() }
        clock = time.time()
        val q = patcher(time, "time", { clock })
        q.start()
        addCleanup { q.stop() }
        scanner._doubt = dictOf()
        scanner.scan(settle = true)
        assertEqual(count(), 120)
    }

    fun count(): Any? {
        return database.counts()["tracks"]
    }

    fun look() {
        scanner.watchStep(libraries.roots(), true)
    }

    fun scanFails() {
        assertRaises<FileNotFoundError> {
            scanner.scan(settle = true)
        }
    }

    @Test fun test_gone_while_the_folder_check_reads_it() {
        val real = original(scanner, "_listFolders")

        val unmountedMeanwhile = { a: Any?, b: Any?, c: Any?, d: Any?, e: Any?, words: Any? ->
            music.rename(away)
            real(a, b, c, d, e, words)
        }

        val folderDates = original(scanner, "_folderDates")
        patch(scanner, "_folderDates", { libs: Any? -> if (truthy(folderDates(libs))) dictOf("." to 0.0) else dictOf() }) {
            patch(scanner, "_listFolders", unmountedMeanwhile) { assertRaises<FileNotFoundError> {
                look()
            } }
        }
        assertEqual(count(), 120)
        away.rename(music)
        assertEqual(scanner.scan(settle = true)["removed"], 0)
    }

    @Test fun test_an_empty_mount_point() {
        music.rename(away)
        music.mkdir()  // what Docker makes for a volume that is not there
        scanFails()
        clock += 3600.0
        scanFails()
        look()
        assertEqual(count(), 120)
        assertIn("not available or empty", scanner.state()["error"])
    }

    @Test fun test_a_folder_that_cannot_be_read_keeps_its_tracks() {
        val scandir = original(os, "scandir")

        fun broken(path: Any): Any? {
            if (str(path).endsWith("Album 3")) {
                throw OSError(60, "Operation timed out", str(path))  // what Python's TimeoutError holds: base's takes words only
            }
            return scandir(path)
        }

        patch(os, "scandir", { p: Any -> broken(p) }) {
            assertEqual(scanner.scan(settle = true)["removed"], 0)
            assertEqual(scanner.scan(settle = true, folders = mutableSetOf("Album 3"))["removed"], 0)
        }
        assertEqual(count(), 120)
    }

    @Test fun test_many_gone_at_once_are_looked_for_twice() {
        for (a in 1 until 10) {
            (music / "Album $a").rename(music.parent / "Album $a")
        }
        look()
        assertEqual(count(), 120, "the folder check leaves it to the full scan")
        assertTrue(scanner._trigger.isSet(), "asked for at once")
        assertEqual(scanner.scan(settle = true)["unsure"], 108)
        assertEqual(scanner.scan(settle = true)["unsure"], 108, "too soon to agree")
        assertEqual(count(), 120)
        assertIn("looked for again", scanner.state()["error"])
        (music.parent / "Album 1").rename(music / "Album 1")  // some come back
        clock += scanner.SCAN_RETRY
        assertEqual(scanner.scan(settle = true)["removed"], 96)
        assertEqual(Pair(count(), scanner.state()["error"]), Pair(24, ""))
    }

    @Test fun test_a_folder_taken_out_of_the_settings_leaves_at_once() {
        val other = music.parent / "other"
        shutil.copytree(music, other)
        for (f in other.rglob("*.flac")) {
            _age(f, 3600.0)
        }
        val root = libraries.add(str(other))
        scanner.scan(settle = true)
        assertEqual(count(), 240)
        libraries.remove(root.name)
        assertEqual(scanner.scan(settle = true)["removed"], 120)
    }

    @Test fun test_one_album_deleted_leaves_at_once() {
        shutil.rmtree(music / "Album 4")
        look()
        assertEqual(count(), 108)
    }
}


class MissingFolderTest : TestCase() {
    /** The server started before the share was mounted: scanned within a minute of its return, not at the hourly scan. */
    @Test fun test_a_failed_scan_is_tried_again_soon() {
        class Stop(words: String = "") : BaseException(words)

        for ((interval, then) in listOf(Pair(60, 3600), Pair(0, null))) {
            val clock = mutableListOf(1000.0); val scans = mutableListOf<Double>()

            val scan = { root: Any?, settle: Any?, folders: Any? ->
                scans.add(clock[0] - 1000)
                if (len(scans) < 4) {
                    throw FileNotFoundError(null, "music folder not found: /x")
                }
                dictOf()
            }

            fun wait(timeout: Double) {
                clock[0] += timeout
                if (clock[0] > 1000 + 2 * 3600) {
                    throw Stop()
                }
            }

            // the trigger's own wait and is_set stand in: a Mock cannot be what the field holds
            patch(scanner, "scan", scan) { patch(scanner._trigger, "wait", { t: Number? -> wait(t!!.toDouble()); false }) { patch(scanner._trigger, "isSet", { false }) { patch(scanner, "_arrivalsChanged", sideEffect = null) {
                patch(scanner, "checkMinutes", returnValue = 0) { patch(time, "time", { clock[0] }) {
                    val thread: Mock
                    patch(threading, "Thread", returnValue = threading.Thread({})) { m ->
                        thread = m
                        scanner.startBackground(interval)
                    }
                    assertRaises<Stop> {
                        (thread.callArgs.kwargs["target"] as Function0<*>)()
                    }
                } }
            } } } }
            assertEqual(scans.cut(0, 4), listOf(0, 60, 120, 180))
            assertEqual(scans.cut(4, 5), if (then != null) listOf(180 + then) else listOf<Any?>(), "then at its usual pace (0: never by itself)")
        }
    }
}


/** What the scan makes of files and folders that cannot be looked at, without making any music. */
class ScanEdgesTest : TestCase() {
    lateinit var root: Path
    lateinit var libs: List<libraries.Root>

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name).resolve()
        libs = libraries.single(root)
        for (p in listOf(patcher(
            renderers, "SETTINGS_FILE", root / "settings.json"), patcher(
            scanner, "_dirs", mutableMapOf<String, Double>()), patcher(
            scanner, "_arriving", mutableMapOf<String, Double>()), patcher(
            scanner, "_seen", mutableMapOf<String, Pair<Double, Long>>()),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        addCleanup { close() }
    }

    fun close() {
        database.conn().close()
        database._conn = null
    }

    fun put(path: String): Path {
        val f = root / path
        f.parent.mkdir(parents = true, existOk = true)
        f.writeBytes(b("x"))
        return f
    }

    fun failingStat(name: String, fault: OSError, block: () -> Unit) {
        val real = original(Path::class, "stat")

        fun stat(p: Path, followSymlinks: Boolean): Any? {
            if (p.name == name) {
                throw fault
            }
            return real(p, followSymlinks)
        }

        patch(Path::class, "stat", { p: Path, f: Boolean -> stat(p, f) }) { block() }
    }

    @Test fun test_a_file_that_cannot_be_looked_at_is_unread_not_gone() {
        put("A/1.flac")
        put("A/2.flac")
        for ((fault, expected) in listOf(Pair(PermissionError(13, "no", str(root / "A/2.flac")), setOf("A/2.flac")), Pair(FileNotFoundError(2, "gone"), setOf()))) {
            val unread = mutableSetOf<String>()
            var found: Map<String, Any?> = mapOf()
            failingStat("2.flac", fault) {
                found = scanner.walk(root, unread = unread)
            }
            assertEqual(Pair(found.keys.sorted(), unread), Pair(listOf("A/1.flac"), expected))
        }
    }

    @Test fun test_the_formats_as_they_are_said() {
        val label = scanner::_formatLabel
        assertEqual(label(dictOf("codec" to "aac", "sample_rate" to 44100, "bits" to 0)), "AAC")
        assertEqual(label(dictOf("codec" to "dsd_lsbf", "sample_rate" to 0, "bits" to 0)), "DSD")
        assertEqual(label(dictOf("codec" to "", "sample_rate" to 0, "bits" to 0)), "")
        assertEqual(label(dictOf("codec" to "flac", "sample_rate" to 44100, "bits" to 16)), "FLAC 16/44.1")
        assertEqual(label(dictOf("codec" to "vorbis", "sample_rate" to 48000, "bits" to 0)), "VORBIS 48")
    }

    @Test fun test_a_track_of_no_known_folder_is_not_read() {
        val about: Mock
        patch(media, "about") { m ->
            about = m
            assertIsNone(scanner._probeOne(libs, "@gone/a.flac", mutableMapOf(), threading.Lock()))
        }
        about.assertNotCalled()
        assertFalse(scanner._opens("@gone/a.flac", libs))
        patch(media, "readsTags", returnValue = true) {
            assertFalse(scanner._opens("missing.flac", libs))
            put("a.flac")
            assertTrue(scanner._opens("a.flac", libs))
        }
    }

    @Test fun test_a_track_not_known_before_replaces_no_loudness() {
        assertEqual(scanner._otherSound("new.flac", dictOf("duration" to 1, "codec" to "flac", "sample_rate" to 1, "bits" to 1)), "")
    }

    @Test fun test_names_in_the_main_folder_that_begin_with_an_at_sign() {
        assertEqual(scanner._join(".", "@x"), "@/@x")
        assertEqual(scanner._join(".", "a"), "a")
        assertEqual(scanner._join("f", "@x"), "f/@x")
    }

    @Test fun test_a_sheet_that_is_not_wanted_or_not_there_is_not_noted() {
        val cues = mutableMapOf<String, String>()
        scanner._noteCue(null, "A", "a.cue", root / "a.cue")
        scanner._noteCue(cues, "A", "a.cue", root / "gone.cue")
        scanner._noteCue(cues, "A", "bad\udce9.cue", put("b.cue"))
        scanner._noteCue(cues, "A", "d.cue", root)
        assertEqual(cues, dictOf())
    }

    @Test fun test_tracks_of_a_folder_that_left_are_not_read_for_a_sheet() {
        val rows = mutableListOf(dictOf("path" to "@gone/a.flac", "folder" to "@gone", "cue" to "x"))
        assertEqual(scanner._otherCue(libs, rows, mapOf("@gone" to "y"), mutableMapOf()), listOf<Any?>())
        assertEqual(scanner._otherCue(libs, listOf(), mapOf(), mutableMapOf()), listOf<Any?>())
    }

    @Test fun test_a_folder_listed_with_a_file_that_cannot_be_looked_at() {
        val entry = DirEntry("1.flac", str(put("A/1.flac")))
        patch(entry, "isFile", returnValue = true) {
            for ((fault, expected) in listOf(Pair(PermissionError(), setOf("A/1.flac")), Pair(FileNotFoundError(), setOf()))) {
                patch(entry, "stat", sideEffect = fault) {
                    val unread = mutableSetOf<String>()
                    patch(os, "scandir", returnValue = _Listed(listOf(entry))) {
                        assertEqual(scanner._listFolders(libs, listOf(), setOf("A"), unread), dictOf())
                    }
                    assertEqual(unread, expected)
                }
            }
        }
        assertEqual(scanner._listFolders(libs, listOf(), setOf("@gone/A"), mutableSetOf()), dictOf())
    }

    @Test fun test_the_dates_of_folders_leave_out_a_missing_music_folder() {
        put("A/1.flac")
        val libs = (this.libs + listOf(libraries.Root("x", root / "away", "x"))).toMutableList()
        assertEqual(scanner._folderDates(libs).keys.sorted(), listOf(".", "A"))
    }

    @Test fun test_the_first_look_has_nothing_to_compare_with_then_new_and_gone_are_seen() {
        put("A/1.flac")
        assertEqual(scanner._changedFolders(libs), setOf<String>())
        put("B/1.flac")
        shutil.rmtree(root / "A")
        assertEqual(scanner._changedFolders(libs), mutableSetOf(".", "A", "B"))
    }

    @Test fun test_new_folders_beside_an_arriving_one_are_looked_at() {
        put("Artist/CD1/1.flac")
        put("Artist/CD2/extra/1.flac")
        put("Artist/CD2/.hidden/1.flac")
        scanner._dirs.putAll(mapOf("." to 1.0, "Artist" to 1.0))
        var got: Any? = null
        patch(scanner, "arrivingFolders", returnValue = mutableSetOf("Artist/CD1", "@gone/x", "Away")) {
            got = scanner._aroundArrivals(libs)
        }
        assertEqual(got, mutableSetOf("Artist/CD1", "@gone/x", "Away", "Artist/CD2", "Artist/CD2/extra"))
        assertIn("Artist/CD2", scanner._dirs)
    }

    @Test fun test_a_check_that_could_not_read_looks_again() {
        patch(
            scanner, "_aroundArrivals", returnValue = mutableSetOf("A")) { patch(
            scanner, "scan", sideEffect = OSError("share")) { assertRaises<
            OSError> {
            scanner.watchStep(libs, false)
        } } }
        assertEqual(scanner._dirs, dictOf("A" to -1.0))
    }

    fun albumRow() {
        database.lock().hold {
            database.conn().execute("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'k', 'T', 'A', '.', 'old')")
            database.conn().commit()
        }
    }

    @Test fun test_a_cover_whose_source_went_meanwhile() {
        albumRow()
        val gone = root / "cover.jpg"
        patch(scanner, "_artSource", returnValue = gone) { patch(art, "makeThumbnails", returnValue = "new") { make ->
            assertEqual(scanner.refreshArt(libs, progress = false), 0, "left for another scan")
            make.assertNotCalled()
            patch(libraries, "roots", returnValue = libs) {
                assertEqual(scanner.refreshAlbumArt(1), "new")
                assertEqual(scanner.refreshAlbumArt(99), "")
            }
        } }
        val row = database.query("SELECT art_hash, art_src_mtime FROM albums")[0]
        assertEqual(Pair(row["art_hash"], row["art_src_mtime"]), Pair("new", 0.0))
    }

    @Test fun test_an_album_of_a_folder_that_left_has_no_picture_to_take() {
        assertIsNone(scanner._artSource(libs, dictOf("id" to 1, "folder" to "@gone/x")))
    }

    @Test fun test_a_finished_copy_wakes_the_slow_work() {
        val info: Mock
        val loud: Mock
        patch(metadata, "requestPass") { m -> info = m; patch(loudness, "wake") { m_ ->
            loud = m_
            scanner._albumsComplete()
        } }
        info.assertCalledOnceWith()
        loud.assertCalledOnceWith()
    }
}


/** What a scan keeps, drops and reads again. The files are empty: what their tags say is given here. */
class ScanDecisionsTest : TestCase() {
    lateinit var base: Path
    lateinit var music: Path
    val tags_ = mutableMapOf<String, Dict>()
    var damaged: Set<String> = setOf()

    class Stop(words: String = "") : BaseException(words)

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        base = Path(tmp.name).resolve()
        music = base / "music"
        music.mkdir()
        tags_.clear(); damaged = setOf()
        for (p in (listOf(patcher(
            config, "MUSIC_DIR", music), patcher(
            config, "MUSIC_DIR_DISPLAY", str(music)), patcher(
            config, "ART_DIR", base / "art"), patcher(
            config, "METADATA_ONLINE", false), patcher(
            renderers, "SETTINGS_FILE", base / "settings.json"), patcher(
            scanner, "_doubt", dictOf()), patcher(media, "about",
            { path: Path -> about(path) }), patcher(media, "unplayed", returnValue =
            ""), patcher(media, "readsTags", returnValue =
            true), patcher(tags, "parseProbe",
            { data: Any? -> data })) +
            listOf("_dirs", "_arriving", "_seen", "_damaged", "_tries", "_lost", "_held").map { n -> patcher(scanner, n, mutableMapOf<String, Any?>()) })) {
            p.start()
            addCleanup { p.stop() }
        }
        scanner._trigger.clear()
        addCleanup { scanner._trigger.clear() }
        (base / "art").mkdir()
        database.connect(base / "library.db", base / "user.db")
        addCleanup { close() }
    }

    fun close() {
        database.conn().close()
        database._conn = null
    }

    fun about(path: Path): Dict? {
        val rel = path.relativeTo(base).asPosix()
        if (path.name in damaged) {
            return null
        }
        val none: Dict = scanner.TRACK_FIELDS.associateWith { "" as Any? }.toMutableMap()
        none.putAll(listOf("track_no", "disc_no", "year", "duration", "sample_rate", "bits", "channels").associateWith { 0 })
        none.putAll(dictOf("has_art" to 0, "title" to path.stem, "album" to path.parent.name, "artist" to "Artist")); none.putAll(tags_[rel] ?: dictOf())
        return none
    }

    fun put(path: String, old: Int = 3600): Path {
        val f = base / path
        f.parent.mkdir(parents = true, existOk = true)
        f.writeBytes(b("x"))
        _age(f, float(old))
        return f
    }

    fun secondFolder(name: String = "nas", vararg files: String): libraries.Root {
        (base / name).mkdir()
        for (f in files) {
            put("$name/${s(f)}")
        }
        return libraries.add(str(base / name))
    }

    fun paths(): List<Any?> {
        return database.query("SELECT path FROM tracks").map { r -> r["path"] }.sorted()
    }

    fun albums(): List<Any?> {
        return database.query("SELECT title FROM albums").map { r -> r["title"] }.sorted()
    }

    fun sql(text: String, vararg values: Any?) {
        database.lock().hold {
            database.conn().execute(text, *values)
            database.conn().commit()
        }
    }

    fun brokenListing(folder: Path, block: () -> Unit) {
        val scandir = original(os, "scandir")

        fun broken(path: Any): Any? {
            if (Path(path) == folder) {
                throw OSError(60, "Operation timed out", str(path))  // what Python's TimeoutError holds: base's takes words only
            }
            return scandir(path)
        }

        patch(os, "scandir", { p: Any -> broken(p) }) { block() }
    }

    // ── music folders that are not there ──

    @Test fun test_an_emptied_folder_keeps_its_tracks_and_is_named_one_that_never_had_any_is_not() {
        put("music/A/1.flac")
        secondFolder("nas", "B/1.flac")
        secondFolder("spare")
        scanner.scan()
        assertEqual(scanner.state()["error"], "")
        shutil.rmtree(base / "nas" / "B")
        assertEqual(scanner.scan()["removed"], 0)
        assertEqual(scanner.state()["error"], "not available, kept as is: ${s(base / "nas")}")
        (base / "nas").rmdir()
        assertEqual(scanner.scan()["removed"], 0, "away altogether: the same")
        assertEqual(len(paths()), 2)
    }

    @Test fun test_a_music_folder_that_stops_answering_after_the_walk_began_keeps_its_tracks() {
        put("music/1.flac")
        scanner.scan()
        val scandir = original(os, "scandir"); val tried = mutableListOf<Any?>()

        fun once(path: Any): Any? {
            if (Path(path) == music && tried.isEmpty()) {
                tried.add(1)
                throw OSError(60, "Operation timed out", str(path))  // what Python's TimeoutError holds: base's takes words only
            }
            return scandir(path)
        }

        patch(os, "scandir", { p: Any -> once(p) }) {
            assertEqual(scanner.scan()["removed"], 0)
        }
        assertEqual(paths(), listOf("1.flac"))
    }

    @Test fun test_the_folder_check_of_an_away_music_folder_marks_it_for_another_look() {
        put("music/A/1.flac")
        val away = secondFolder("nas", "B/1.flac")
        scanner.scan()
        shutil.rmtree(away.path)
        scanner._dirs.putAll(mapOf("A" to 1.0, "@nas/B" to 1.0))
        assertEqual(scanner.scan(folders = mutableSetOf("A", "@nas/B"))["removed"], 0)
        assertEqual(Pair(scanner._dirs["A"]!!, scanner._dirs["@nas/B"]!!), Pair(1.0, -1.0))
    }

    @Test fun test_the_folder_check_with_no_folder_takes_nothing_for_gone() {
        put("music/1.flac").unlink()
        put("music/2.flac")
        scanner.scan()
        (music / "2.flac").unlink()
        assertEqual(scanner.scan(folders = mutableSetOf())["removed"], 0)
        assertEqual(paths(), listOf("2.flac"))
    }

    @Test fun test_a_folder_check_forgets_only_what_it_looked_at() {
        put("music/A/1.flac")
        put("music/B/1.flac")
        scanner.scan()
        for (f in listOf("A/x.flac", "B/x.flac")) {
            scanner._damaged[f] = Pair(1.0, 1L)
            sql("INSERT INTO left_out (path, kind, mtime, size) VALUES (?, 'M4A', 1, 1)", f)
        }
        scanner.scan(folders = mutableSetOf("A"))
        assertEqual(scanner._damaged.keys.toList(), listOf("B/x.flac"))
        assertEqual(scanner._leftOut().keys.sorted(), listOf("B/x.flac"))
        brokenListing(music / "B") {
            scanner.scan(folders = mutableSetOf("B"))
        }
        assertEqual(Pair(scanner._damaged.keys.toList(), scanner._leftOut().keys.sorted()), Pair(listOf("B/x.flac"), listOf("B/x.flac")), "not read: not gone")
        scanner.scan()
        assertEqual(Pair(scanner._damaged, scanner._leftOut()), Pair(dictOf(), dictOf()))
    }

    // ── files that cannot be read, and cue sheets ──

    @Test fun test_the_damaged_files_are_named_five_at_most_after_any_other_warning() {
        put("music/ok.flac")
        put("music/1.flac")
        damaged = mutableSetOf("1.flac")
        scanner.scan()
        assertTrue(scanner.state().str("error").startsWith("1 file could not be read"), scanner.state()["error"])
        assertNotIn("more", scanner.state()["error"])
        val away = secondFolder("nas", "B/far.flac")
        scanner.scan()
        shutil.rmtree(away.path)
        for (n in 2 until 7) {
            put("music/$n.flac")
        }
        damaged = (1 until 7).map { n -> "$n.flac" }.toMutableSet()
        assertEqual(scanner.scan()["damaged"], 6)
        val error = scanner.state().str("error")
        assertTrue(error.startsWith("not available, kept as is:"), error)
        assertIn(". 6 files could not be read", error)
        assertTrue(error.endsWith("and 1 more"), error)
    }

    @Test fun test_names_that_are_not_text_are_counted_and_do_not_hide_another_warning() {
        put("music/1.flac")
        put("music/bad1.flac")
        patch(libraries, "readable", { name: String -> !name.startsWith("bad") }) {
            assertEqual(scanner.scan()["odd_names"], 1)
            assertTrue(scanner.state().str("error").startsWith("1 file or folder was left out: its name is"))
            put("music/bad2/1.flac")
            assertEqual(scanner.scan()["odd_names"], 2)
            assertTrue(scanner.state().str("error").startsWith("2 files or folders were left out: their names are"))
            val away = secondFolder("nas", "B/1.flac")
            scanner.scan()
            shutil.rmtree(away.path)
            assertEqual(scanner.scan()["odd_names"], 2)
            assertTrue(scanner.state().str("error").startsWith("not available"))
        }
    }

    @Test fun test_what_a_cue_sheet_said_is_remembered_only_when_it_said_all() {
        put("music/A/1.flac")
        put("music/B/1.flac")
        (music / "A" / "a.cue").writeText("TITLE \"Named\"\nFILE \"1.flac\" WAVE\n  TRACK 01 AUDIO\n    TITLE \"One\"\n")
        (music / "B" / "b.cue").writeText("")
        scanner.scan()
        val cues = database.query("SELECT path, cue FROM tracks").associate { r -> r["path"] to truthy(r["cue"]) }.toMutableMap()
        assertEqual(cues, dictOf("A/1.flac" to true, "B/1.flac" to false))
    }

    @Test fun test_a_sheet_that_came_is_not_tried_on_a_track_that_is_read_anyway_gone_or_in_a_folder_still_arriving() {
        for (f in listOf("A/same", "A/changed", "A/gone", "B/same")) {
            put("music/$f.flac")
        }
        scanner.scan()
        for (f in listOf("A", "B")) {
            (music / f / "a.cue").writeText("TITLE \"T\"\n")
        }
        _age(music / "A" / "changed.flac", 1800.0)
        (music / "A" / "gone.flac").unlink()
        put("music/B/coming.flac", old = 0)
        val other: Mock
        patch(scanner, "_otherCue", returnValue = listOf<Any?>()) { m ->
            other = m
            scanner.scan(settle = true)
        }
        assertEqual(other.callArgs.args[1].map { r -> r["path"] }, listOf("A/same.flac"))
    }

    @Test fun test_what_was_read_of_a_long_first_scan_is_kept_and_shown_on_the_way() {
        for (n in 0 until 1001) {
            (music / "${f(n, "04d")}.flac").writeBytes(b("x"))
        }
        val real = original(scanner, "_probeOne"); val last = scanner.walk(music).keys.last()

        fun probe(libs: Any?, rel: String, c: Any?, l: Any?): Any? {
            if (rel == last) {
                throw Stop()
            }
            return real(libs, rel, c, l)
        }

        patch(scanner, "_probeOne", { a: Any?, b: String, c: Any?, d: Any? -> probe(a, b, c, d) }) { assertRaises<Stop> {
            scanner.scan()
        } }
        assertEqual(len(paths()), 1000)
        assertEqual(albums(), listOf("music"), "albums before the end")
    }

    /** `Known` answers as the map would that Python has in its place. */
    @Test fun test_what_the_library_knows_by_its_differences() {
        val rnd = random.Random(7)
        for (round in 0 until 200) {
            val names = (0 until 12).map { n -> "F/$n.flac" }
            fun some(): MutableMap<String, Pair<Double, Long>> =
                names.filter { rnd.random() < 0.6 }.associateWith { Pair(rnd.randint(1, 2).toDouble(), rnd.randint(1, 2).toLong()) }.toMutableMap()

            val found = some(); val rows = some(); val known = scanner.Known(found)
            for ((p, sig) in rows) {
                known.add(p, Pair(sig.first, sig.second))
            }
            for (p in names + "nowhere") {
                assertEqual(Pair(known[p], p in known), Pair(rows[p], p in rows), Pair(round, p))
            }
            assertEqual(known.names().toList().sorted(), rows.keys.sorted())
            assertEqual(known.gone(), rows.keys.filter { p -> p !in found }, "in the library's order")
            known.forget()
            assertEqual(Pair(known[names[0]], known.names().toList()), Pair(null, listOf<String>()))
        }
    }

    /** The library is read a part at a time: what changed, came and went is the same, wherever a part ends. */
    @Test fun test_the_parts_in_which_the_library_is_read() {
        for (atOnce in listOf(1, 2, 3, 100)) {
            patch(scanner, "KNOWN_AT_ONCE", atOnce) {
                for (n in 0 until 6) {
                    (music / "$n.flac").writeBytes(b("x$atOnce"))
                }
                assertEqual(scanner.scan()["probed"], 6)
                assertEqual(scanner.scan()["probed"], 0)
                (music / "1.flac").writeBytes(b("other, longer"))
                (music / "4.flac").unlink()
                (music / "9.flac").writeBytes(b("new"))
                val did = scanner.scan()
                assertEqual(Triple(did["files"], did["probed"], did["removed"]), Triple(6, 2, 1), atOnce)
                assertEqual(paths().map { it.toString() }.sorted(), listOf("0.flac", "1.flac", "2.flac", "3.flac", "5.flac", "9.flac"))
                (music / "9.flac").unlink()
                scanner.scan()
            }
        }
    }

    /** Some are read ahead of their turn, never all of them, and each in its turn. */
    @Test fun test_a_first_scan_holds_a_few_files_at_a_time() {
        for (n in 0 until 60) {
            (music / "${f(n, "04d")}.flac").writeBytes(b("x"))
        }
        val real = original(scanner, "_probeOne"); val lock = threading.Lock(); val asked = mutableListOf<String>(); val done = mutableListOf<Any?>(); var most = 0

        fun probe(libs: Any?, rel: String, c: Any?, l: Any?): Any? {
            lock.hold {
                asked.add(rel)
                most = maxOf(most, len(asked) - int(scanner.state()["done"]))
            }
            if (rel == "0007.flac") {
                time.sleep(0.2)  // the others do not overtake it
            }
            if (rel == "0009.flac") {
                throw OSError("odd")
            }
            return real(libs, rel, c, l)
        }

        patch(scanner, "AHEAD", 8) { patch(scanner, "_probeOne", { a: Any?, b: String, c: Any?, d: Any? -> probe(a, b, c, d) }) {
            scanner.scan()
        } }
        assertEqual(asked.toSet().size, 60)
        assertTrue(most in 2..9, most)
        assertEqual(len(paths()), 59)
        assertEqual(database.query("SELECT path FROM tracks ORDER BY id").map { r -> r["path"] }, scanner.walk(music).keys.filter { it != "0009.flac" }, "in the order they were found")
    }

    @Test fun test_who_keeps_the_catalog_is_told_of_what_was_written_before_a_scan_broke_off() {
        val one = put("music/A/1.flac")
        scanner.scan()

        fun told(fault: Pair<Any, String>, folders: Set<String>? = null): Boolean {
            val before = scanner.groupingCount()
            patch(fault.first, fault.second, sideEffect = OSError("full")) { suppress<OSError> {
                scanner.scan(folders = folders)
            } }
            return scanner.groupingCount() > before
        }

        val places = Pair(moved, "followPlaces")
        assertFalse(told(places), "nothing written")
        _age(one, 100.0)
        assertTrue(told(places), "a change")
        val art = Pair(scanner, "refreshArt")
        scanner.scan()
        assertFalse(told(art, folders = mutableSetOf("A")))
        _age(one, 200.0)
        assertTrue(told(art, folders = mutableSetOf("A")))
        one.unlink()
        assertTrue(told(art, folders = mutableSetOf("A")))
        patch(moved, "noted", returnValue = true) {
            assertTrue(told(art, folders = mutableSetOf("A")), "read by a scan that was stopped")
        }
    }

    // ── albums ──

    @Test fun test_a_track_beside_the_disc_folders_keeps_its_own_album() {
        for ((f, album) in listOf(Pair("CD1/1", "Set - CD1"), Pair("CD2/1", "Set - CD2"), Pair("bonus", "Extra"))) {
            put("music/Box/$f.flac")
            tags_["music/Box/$f.flac"] = dictOf("album" to album)
        }
        scanner.scan()
        assertEqual(albums(), listOf("Extra", "Set"))
    }

    @Test fun test_a_disc_out_of_a_set_gets_its_id_back_only_if_it_had_one_and_it_is_free() {
        for (a in listOf("A", "B", "C")) {
            put("music/$a/1.flac")
        }
        scanner.scan()
        val rows = database.query("SELECT id, key, title FROM albums").associate { r -> r["title"] to r }.toMutableMap()
        for ((title, oldId) in listOf(Pair("B", null), Pair("C", rows["A"]!!["id"]))) {
            sql("DELETE FROM albums WHERE key = ?", rows[title]!!["key"])
            sql(
                "INSERT INTO set_discs " +
                "(disc_key, album_key, position, name, artist, year, genre, track_count, duration, format, added_at, title, folder, album_id)" +
                " VALUES (?, 'set:9', 1, '', '', 0, '', 1, 1, '', 0, ?, ?, ?)",
                rows[title]!!["key"],
                title,
                title,
                oldId,
            )
        }
        scanner.rebuildAlbums()
        val ids = database.query("SELECT id, title FROM albums").associate { r -> r["title"] to r["id"] }.toMutableMap()
        assertEqual(ids["A"]!!, rows["A"]!!["id"])
        assertEqual(len(ids.values.toMutableSet()), 3)
    }

    @Test fun test_a_music_folder_is_not_the_name_of_its_untitled_discs() {
        fun titles(unit: String): Any? {
            return scanner._discFolderTitles(listOf(1, 2).map { n -> dictOf("folder" to "${s(unit)}/CD$n", "album" to "") })
        }

        assertEqual(titles("@nas"), dictOf())
        assertEqual(titles("@nas/Box"), dictOf("@nas/Box" to "Box"))
        assertEqual(titles("Box"), dictOf("Box" to "Box"))
    }

    @Test fun test_a_set_is_in_the_folder_of_all_its_discs_if_that_holds_nothing_else() {
        val folder = scanner::_setFolder
        assertEqual(folder(listOf("a", "b"), mapOf("a" to "@nas/A", "b" to "@nas/B")), "@nas/A", "a music folder is no place for a set")
        assertEqual(folder(listOf("a", "b"), mapOf("a" to "@nas/X/A", "b" to "@nas/X/B")), "@nas/X")
        assertEqual(folder(listOf("a", "b"), mapOf("a" to "A", "b" to "B")), "A")
        assertEqual(folder(listOf("a", "b"), mapOf("a" to "X/A", "b" to "X/B", "c" to "X/C")), "X/A")
    }

    @Test fun test_a_title_that_is_only_a_disc_marking_stays() {
        assertEqual(scanner.discSetTitle("(1)"), "(1)")
        assertEqual(scanner.stripDisc("((CD1)"), Pair("((CD1)", 1))
    }

    // ── covers ──

    @Test fun test_a_disc_folder_of_a_music_folder_taken_out_has_no_picture() {
        put("music/1.flac")
        scanner.scan()
        sql("UPDATE tracks SET folder = '@gone/CD1'")
        val album = database.query("SELECT id FROM albums")[0]["id"]
        assertIsNone(scanner._artSource(libraries.roots(), dictOf("id" to album, "folder" to ".")))
        assertFalse(scanner._folderThere("@gone/x", libraries.roots()))
    }

    @Test fun test_a_cover_goes_where_it_belongs_and_counts_only_when_it_is_another() {
        sql("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'k', 'T', 'A', '.', 'old')")
        sql(
            "INSERT INTO set_discs " +
            "(disc_key, album_key, position, name, artist, year, genre, track_count, duration, format, added_at, title, folder, art_hash)" +
            " VALUES ('d', 'set:1', 1, '', '', 0, '', 1, 1, '', 0, 'T', '.', 'old')",
        )
        val before = scanner.coversCount()
        scanner._storeArt(dictOf("id" to 1), "old")
        scanner._storeArt(dictOf("id" to 99), "new")
        assertEqual(scanner.coversCount(), before)
        scanner._storeArt(dictOf("disc_key" to "d"), "new")
        assertEqual(scanner.coversCount(), before + 1)
        assertEqual(database.query("SELECT art_hash FROM set_discs")[0]["art_hash"], "new")
        assertEqual(database.query("SELECT art_hash FROM albums")[0]["art_hash"], "old")
    }

    @Test fun test_the_cover_of_a_set_is_the_pick_of_the_owner_but_an_automatic_one_gives_way_to_its_discs() {
        sql("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'set:1', 'T', 'A', '.', '')")
        sql(
            "INSERT INTO set_discs " +
            "(disc_key, album_key, position, name, artist, year, genre, track_count, duration, format, added_at, title, folder, art_hash)" +
            " VALUES ('d', 'set:1', 1, '', '', 0, '', 1, 1, '', 0, 'T', '.', '')",
        )
        class Case(val disc: String, val auto: Boolean, val shown: String, val forgotten: Boolean)
        for (x in listOf(Case("", true, "picked", false), Case("disc", true, "disc", true), Case("disc", false, "picked", false))) {
            val disc = x.disc; val auto = x.auto; val shown = x.shown; val forgotten = x.forgotten
            sql("UPDATE set_discs SET art_hash = ?", disc)
            val forget: Mock
            patch(covers, "chosenDigests", returnValue = dictOf("set:1" to Pair("picked", auto))) { patch(covers, "forgetAuto") { m ->
                forget = m
                scanner.setCovers()
            } }
            val got = database.query("SELECT art_hash FROM albums")[0]["art_hash"]
            assertEqual(Pair(got, forget.called), Pair(shown, forgotten), Pair(disc, auto))
        }
    }

    @Test fun test_the_files_are_tried_again_only_for_a_cover_picked_automatically() {
        sql("INSERT INTO albums (id, key, title, artist, folder, art_hash, art_src) VALUES (1, 'k', 'T', 'A', '.', 'pick', '')")
        val picture = put("music/cover.jpg")
        val outside = put("elsewhere/cover.jpg")
        class Case(val auto: Boolean, val source: Path?, val tried: Boolean, val src: String)
        for (x in listOf(Case(false, picture, false, ""), Case(true, null, false, ""), Case(true, picture, true, "cover.jpg"), Case(true, outside, true, ""))) {
            val auto = x.auto; val source = x.source; val tried = x.tried; val src = x.src
            sql("UPDATE albums SET art_src = '', art_src_mtime = 0, art_hash = 'pick'")
            val make: Mock
            patch(
                covers, "chosenDigests", returnValue = dictOf("k" to Pair("pick", auto))) { patch(
                covers, "chosen", returnValue = dictOf("digest" to "pick")) { patch(
                covers, "forgetAuto") { patch(
                scanner, "_artSource", returnValue = source) { patch(art, "makeThumbnails", returnValue =
                "file") { m ->
                make = m
                assertEqual(scanner.refreshArt(libraries.roots(), progress = false), 0, "a pick that stays is no news")
            } } } } }
            assertEqual(Pair(make.called, database.query("SELECT art_src FROM albums")[0]["art_src"]), Pair(tried, src), Pair(auto, source))
        }
        patch(scanner, "_artSource", returnValue = outside) { patch(art, "makeThumbnails", returnValue = "file") {
            assertEqual(scanner.refreshAlbumArt(1), "file")
        } }
        assertEqual(database.query("SELECT art_src FROM albums")[0]["art_src"], "", "a picture outside the music folders has no path in the library")
    }

    // ── what is gone, and what is still coming ──

    @Test fun test_many_tracks_but_a_small_part_of_the_library_leave_at_once() {
        val gone = (0 until 60).map { n -> str(n) }
        for ((total, count, sure) in listOf(Triple(1000, 60, 60), Triple(1000, 50, 50), Triple(100, 50, 50), Triple(100, 60, 0))) {
            patch(database, "counts", returnValue = dictOf("tracks" to total)) {
                assertEqual(len(scanner._sureGone(gone.cut(0, count), false).first), sure, Pair(total, count))
            }
        }
    }

    @Test fun test_only_what_was_gone_the_first_time_too_leaves() {
        val gone = (0 until 60).map { n -> str(n) }
        scanner._doubt = dictOf("paths" to gone.cut(0, 40).toMutableSet(), "at" to 0)
        patch(database, "counts", returnValue = dictOf("tracks" to 60)) {
            assertEqual(scanner._sureGone(gone, false), Pair(gone.cut(0, 40), 20))
        }
    }

    @Test fun test_a_sheet_that_knows_no_more_is_noted_and_the_track_not_read() {
        put("music/1.flac")
        scanner.scan()
        val rows = listOf("1.flac", "new.flac").map { p -> dictOf("path" to p, "folder" to ".", "cue" to "") }
        patch(scanner, "_readCue", returnValue = Pair(Pair(dictOf(), dictOf()), true)) { patch(tags, "cueKnowsMore", returnValue = false) {
            assertEqual(scanner._otherCue(libraries.roots(), rows, mapOf("." to "sheet"), mutableMapOf()), listOf<Any?>())
        } }
        assertEqual(database.query("SELECT cue FROM tracks")[0]["cue"], "sheet")
    }

    @Test fun test_only_files_are_listed_and_nothing_of_a_music_folder_that_is_away() {
        (music / "A" / "dir.flac").mkdir(parents = true)
        put("music/A/1.flac")
        val libs = libraries.roots()
        assertEqual(scanner._listFolders(libs, listOf(), setOf("A"), mutableSetOf()).keys.sorted(), listOf("A/1.flac"))
        assertEqual(scanner._listFolders(libs, libs, mutableSetOf("A"), mutableSetOf()), dictOf())
    }

    @Test fun test_a_file_waited_for_is_forgotten_only_by_a_look_into_its_folder() {
        for ((folders, left) in listOf(Pair(mutableSetOf("B"), listOf("A/x")), Pair(mutableSetOf("A"), listOf<Any?>()), Pair(null, listOf<Any?>()))) {
            scanner._seen.clear()
            scanner._seen["A/x"] = Pair(1.0, 1L)
            scanner._settle(listOf(), mapOf(), listOf(), folders)
            assertEqual(scanner._seen.keys.toList(), left, folders)
        }
        scanner._settle(listOf("A/x"), mapOf("A/x" to Pair(time.time(), 1L)), listOf(), setOf("A"))
        assertEqual(scanner._seen.keys.toList(), listOf("A/x"))
    }

    @Test fun test_a_folder_with_a_file_still_waited_for_is_not_complete() {
        scanner._arriving.putAll(mapOf("A" to 0.0, "B" to 0.0))
        scanner._seen["A/x.flac"] = Pair(1.0, 1L)
        assertEqual(scanner._finished(time.time()), listOf("B"))
    }

    @Test fun test_a_track_of_no_album_yet_names_none() {
        put("music/1.flac")
        scanner.scan()
        sql("UPDATE tracks SET album_id = NULL")
        sql("DELETE FROM albums")
        assertEqual(scanner.albumIdsIn(setOf(".")), setOf<Long>())
    }

    @Test fun test_the_folders_of_a_music_folder_that_is_away_are_not_gone() {
        put("music/A/1.flac")
        val away = secondFolder("nas", "B/1.flac")
        val libs = libraries.roots()
        scanner._changedFolders(libs)
        shutil.rmtree(away.path)
        assertEqual(scanner._changedFolders(libs), setOf<String>())
    }

    @Test fun test_new_folders_are_looked_for_beside_an_arriving_one_in_its_own_music_folder() {
        secondFolder("nas", "New/1.flac")
        put("music/Next/1.flac")
        put("music/Next/@eaDir/x")
        put("music/Next/bad/x")
        val libs = libraries.roots()

        fun look(arriving: String): Set<String> {
            scanner._dirs.clear()
            patch(scanner, "arrivingFolders", returnValue = mutableSetOf(arriving)) { patch(libraries, "readable", { n: String -> n != "bad" }) {
                return scanner._aroundArrivals(libs) - mutableSetOf(arriving)
            } }
        }

        assertEqual(look("."), mutableSetOf("Next"))
        assertEqual(look("A"), mutableSetOf("Next"), "beside a folder at the top")
        assertEqual(look("@nas"), mutableSetOf("@nas/New"), "a music folder has nothing beside it")
        assertEqual(look("@nas/Old"), mutableSetOf("@nas/New"))
    }

    @Test fun test_the_minutes_between_checks_are_one_of_those_offered() {
        for ((saved, minutes) in listOf(Pair(15, 15), Pair(0, 0), Pair(7, config.SCAN_CHECK_MIN), Pair("15", config.SCAN_CHECK_MIN), Pair(null, config.SCAN_CHECK_MIN))) {
            renderers.saveSettings("scan_check_min" to saved)
            assertEqual(scanner.checkMinutes(), minutes, saved)
        }
    }

    @Test fun test_a_file_due_for_another_try_is_looked_at_if_its_folder_is_known() {
        scanner._dirs["A"] = 1.0
        val scan: Mock
        patch(
            scanner, "_aroundArrivals", returnValue = mutableSetOf<String>()) { patch(
            scanner, "_changedFolders", returnValue = mutableSetOf<String>()) { patch(
            scanner, "_triedAgain", returnValue = mutableSetOf("A/1.flac", "Z/1.flac")) { patch(
            scanner, "scan", returnValue = dictOf()) { m -> scan = m; patch(
            scanner, "_arrivalsChanged") {
            scanner.watchStep(libraries.roots(), true)
        } } } } }
        assertEqual(scan.callArgs.kwargs["folders"], mutableSetOf("A"))
    }

    @Test fun test_a_folder_that_cannot_be_named_in_an_error_is_not_noted() {
        fun walk(root: Any?, onerror: (OSError) -> Unit): Any? {
            onerror(OSError("no name"))
            onerror(PermissionError(13, "no", str(music / "A")))
            return sequenceOf<Any?>()
        }

        patch(os, "walk", { root: Any?, topdown: Any?, onerror: (OSError) -> Unit, followlinks: Any? -> walk(root, onerror) }) {
            val unread = mutableSetOf<String>()
            assertEqual(scanner.walk(music, unread = unread), dictOf())
            assertEqual(unread, mutableSetOf("A"))
            assertEqual(scanner.walk(music), dictOf())
        }
    }

    @Test fun test_a_folder_whose_date_cannot_be_read_is_listed_without_one() {
        put("music/A/1.flac")
        put("music/bad/1.flac")
        val stat = original(os, "stat")

        fun failing(path: Any?, followSymlinks: Any?): Any? {
            if (str(path).endsWith("A")) {
                throw PermissionError()
            }
            return stat(path, followSymlinks)
        }

        val dirs = mutableMapOf<String, Double>()
        put("music/A/bad.flac")
        val found: Map<String, Any?>
        patch(os, "stat", { p: Any?, f: Any? -> failing(p, f) }) { patch(libraries, "readable", { n: String -> !n.startsWith("bad") }) {
            found = scanner.walk(music, dirs)
        } }
        assertEqual(Pair(found.keys.toList(), dirs.keys.toList()), Pair(listOf("A/1.flac"), listOf(".")))
    }

    @Test fun test_a_damaged_file_that_changed_starts_its_tries_again() {
        fun tries(sig: Pair<Double, Long>): Int {
            scanner._isDamaged("a", sig)
            return scanner._tries["a"]!!.first
        }

        assertEqual(listOf(tries(Pair(1.0, 1L)), tries(Pair(1.0, 1L)), tries(Pair(2.0, 2L))), listOf(0, 1, 0))
        scanner._tries.clear()
        assertEqual(tries(Pair(2.0, 2L)), 0)
    }

    @Test fun test_a_file_is_not_called_damaged_when_nothing_here_reads_tags() {
        put("music/a.flac")
        patch(media, "readsTags", returnValue = false) {
            assertFalse(scanner._opens("a.flac", libraries.roots()))
        }
    }

    @Test fun test_other_sound_is_another_length_or_format_not_other_tags() {
        sql(
            "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, duration, codec, sample_rate, bits, home_key)" +
            " VALUES ('a', '.', 1, 1, 't', 'a', 'x', 10, 'flac', 44100, 16, 'key')",
        )
        val was = dictOf("duration" to 10.01, "codec" to "flac", "sample_rate" to 44100, "bits" to 16)
        assertEqual(scanner._otherSound("a", was), "")
        for (change in listOf(dictOf("duration" to 11), dictOf("duration" to null), dictOf("codec" to "mp3"), dictOf("sample_rate" to 48000), dictOf("bits" to 24))) {
            assertEqual(scanner._otherSound("a", was.with(*change.pairs)), "key", change)
        }
        sql("UPDATE tracks SET home_key = '', duration = 0")
        assertEqual(scanner._otherSound("a", was.with("duration" to null, "bits" to 24)), "", "of no album yet")
    }
}


/** The scanner's thread, on a clock that the test moves. */
class ScanLoopTest : TestCase() {
    class Stop(words: String = "") : BaseException(words)

    /** `rounds`: how long each wait lasted; the thread ends when there are none left. */
    fun runLoop(scans_: List<Any>, rounds: List<Any>, minutes: Int = 5, arriving: Collection<String> = listOf(), step: Exception? = null, interval: Int = 60): Triple<List<Any?>, List<Any?>, String> {
        val scans = scans_.toMutableList()
        val now = mutableListOf(1000.0); val waits = mutableListOf<Any?>(); val out = io.StringIO(); val trigger = threading.Event()
        val left = rounds.toMutableList()
        val did = mutableListOf<Any?>()

        fun wait(timeout: Any?) {
            waits.add(timeout)
            if (left.isEmpty()) {
                throw Stop()
            }
            val passed = left.removeAt(0)
            if (passed == "asked") {
                trigger.set()
            } else {
                now[0] += float(passed)
            }
        }

        val arrivals = arriving.toMutableSet()
        fun scan(): Any? {
            did.add("scan")
            val answer = scans.removeAt(0)
            if (answer is Exception) {
                throw answer
            }
            return answer
        }

        fun watch(libs: Any?, check: Any?): Any? {
            did.add(Pair("look", check))
            if (step != null) {
                arrivals.clear()
                throw step
            }
            arrivals.clear()
            return 1.0
        }

        patch(trigger, "wait", { t: Any? -> wait(t); false }) { patch(threading, "Thread", returnValue = threading.Thread({})) { thread -> patch(time, "time", { now[0] }) {
            scanner.startBackground(interval)
            val loop = thread.callArgs.kwargs["target"] as Function0<*>
            patch(
                scanner, "_trigger", trigger) { patch(
                scanner, "scan", { scan() }) { patch(
                scanner, "watchStep", { l: Any?, c: Any? -> watch(l, c) }) { patch(
                scanner, "checkMinutes", { minutes }) { patch(
                scanner, "arrivingFolders", { arrivals.toMutableSet() }) { patch(
                scanner, "_arrivalsChanged") { patch(
                libraries, "roots", returnValue = listOf<Any?>()) { redirectStdout(out) { assertRaises<
                Stop> {
                loop()
            } } } } } } } } }
        } } }
        return Triple(did, waits, out.getvalue())
    }

    @Test fun test_a_scan_at_the_start_and_again_after_the_interval() {
        val (did, waits, _) = runLoop(listOf(dictOf(), dictOf()), listOf(3600), minutes = 0, interval = 600)
        assertEqual(did, listOf("scan"))
        assertEqual(waits, listOf(30.0, 30.0))
        val (did_, _, _) = runLoop(listOf(dictOf(), dictOf()), listOf(3600), minutes = 0, interval = 60)
        assertEqual(did_, listOf("scan", "scan"))
    }

    @Test fun test_a_scan_that_fails_is_said_once_and_tried_again_soon() {
        val (did, _, said) = runLoop(listOf(OSError("not mounted"), OSError("not mounted")), listOf(scanner.SCAN_RETRY), minutes = 0)
        assertEqual(did, listOf("scan", "scan"))
        assertEqual(said.count("library scan failed"), 1)
    }

    @Test fun test_an_unsure_scan_is_made_again_soon() {
        val (did, _, _) = runLoop(listOf(dictOf("unsure" to 5), dictOf()), listOf(scanner.SCAN_RETRY), minutes = 0)
        assertEqual(did, listOf("scan", "scan"))
    }

    @Test fun test_folders_are_looked_at_when_their_time_has_come() {
        val (did, waits, _) = runLoop(listOf(dictOf()), List(11) { 30 }, minutes = 5, interval = 600)
        assertEqual(did, listOf("scan", Pair("look", true)))
    }

    @Test fun test_arriving_music_is_looked_at_sooner_than_the_check() {
        val (did, waits, _) = runLoop(listOf(dictOf()), listOf(scanner.RECHECK_SECONDS), minutes = 0, arriving = mutableSetOf("A"), interval = 600)
        assertEqual(did, listOf("scan", Pair("look", false)))
    }

    @Test fun test_a_scan_asked_for_does_not_wait_for_its_time() {
        val (did, _, _) = runLoop(listOf(dictOf(), dictOf()), listOf("asked"), minutes = 0, interval = 600)
        assertEqual(did, listOf("scan", "scan"))
    }

    @Test fun test_a_look_that_fails_does_not_end_the_thread() {
        val (did, _, said) = runLoop(listOf(dictOf()), listOf(scanner.RECHECK_SECONDS), minutes = 0, arriving = mutableSetOf("A"), step = OSError("gone"), interval = 600)
        assertEqual(did, listOf("scan", Pair("look", false)))
        assertIn("new music check failed: gone", said)
    }
}
