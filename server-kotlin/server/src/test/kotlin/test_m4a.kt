/** Music in .m4a files: AAC is in the library and goes to the players as it is; Apple Lossless, which many cannot play, is left out and counted. */
package test_m4a

import base.*
import org.junit.Test
import server.*
import server.upnp.device
import testing.*

fun made(path: Path, codec: String, album: String = "Night Ferry", no: Int = 1, seconds: Int = 2, vararg tag: Pair<String, Any?>) {
    path.parent.mkdir(parents = true, existOk = true)
    val words = dictOf(
        "title" to "Song $no",
        "artist" to "Mara Lindqvist",
        "album_artist" to "Mara Lindqvist",
        "album" to album,
        "track" to "$no/9",
        "disc" to "1/2",
        "date" to "2004",
        *tag,
    )
    val said = words.flatMap { (k, v) -> listOf("-metadata", "$k=${s(v)}") }
    val how = mapOf("aac" to mutableListOf("-c:a", "aac", "-b:a", "128k"), "alac" to mutableListOf("-c:a", "alac"), "flac" to mutableListOf("-c:a", "flac")).getValue(codec)
    val sine = mutableListOf("-f", "lavfi", "-i", "sine=frequency=440:duration=$seconds:sample_rate=44100")
    subprocess.run((listOf(config.FFMPEG, "-v", "error", "-y") + sine + how + said + listOf(str(path))), check = true)
}


class M4aTest : TestCase() {
    lateinit var music: Path
    override fun setUp() {
        skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        music = root / "music"
        music.mkdir()
        addCleanup { clear() }
        for ((target, name, value) in listOf(
            Triple(config, "MUSIC_DIR", music),
            Triple(config, "MUSIC_DIR_DISPLAY", str(music)),
            Triple(config, "ART_DIR", root / "art"),
            Triple(config, "METADATA_ONLINE", false),
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"),
            Triple(scanner, "_albums_complete", Mock()),
        )) {
            val p = patcher(target, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        clear()
    }

    companion object {
        fun clear() {
            for (kept in listOf(scanner._seen, scanner._arriving, scanner._dirs, scanner._damaged, scanner._tries, scanner._lost, media._unplayed)) {
                kept.clear()
            }
        }
    }

    @Test fun test_aac_is_in_the_library_and_alac_is_counted() {
        made(music / "Ferry" / "1.m4a", "aac")
        made(music / "Ferry" / "2.M4A", "aac", no = 2)
        made(music / "Lossless" / "1.m4a", "alac", album = "Other")
        val changes = scanner.scan()
        assertEqual(changes["left_out"], dictOf("ALAC" to 1))
        assertNotIn("damaged", changes)
        assertEqual(scanner.state()["error"], "", "nothing is wrong with it")
        val albums = database.listAlbums()
        assertEqual(albums.size, 1)
        val (album) = albums
        assertEqual(
            listOf(album["title"], album["artist"], album["year"], album["track_count"], album["format"]), listOf("Night Ferry", "Mara Lindqvist", 2004, 2, "AAC"),
        )
        val t = database.getTrack(long(database.getAlbum(long(album["id"]))["tracks"][0]["id"]))
        assertEqual(listOf(t["title"], t["track_no"], t["disc_no"], t["codec"]), listOf("Song 1", 1, 1, "aac"))
        assertAlmostEqual(float(t["duration"]), 2, delta = 0.1)
        assertEqual(read(), 0, "the one left out is not read at each scan")
        val stats = libstats.libraryStats()
        assertEqual(stats["formats"].map { f -> f["label"] }, listOf("AAC"))
        assertEqual(stats["quality"].map { q -> q["label"] }, listOf("Lossy"))
        assertEqual(stats["resolutions"], listOf<Any?>(), "those are of lossless music")
    }

    /** How many files are asked what they are, in one scan. */
    fun read(vararg at: Pair<String, Any?>): Int {
        patch(media, "about", sideEffect = original(media, "about").let { real -> { path: Any? -> real(path) } }) { about ->
            assertEqual(scanner.scan()["left_out"], dictOf(*at).let { if ("left_out" in it) it["left_out"] else dictOf("ALAC" to 1) })
            return about.callCount
        }
    }

    /** Nothing about it is a fault that passes: neither a start of the server nor the time of the tries has it read again. */
    @Test fun test_what_is_left_out_is_read_once() {
        val f = music / "Lossless" / "1.m4a"
        made(f, "alac")
        assertEqual(read(), 1)
        clear()  // the server started anew
        assertEqual(read(), 0)
        val later = time.time() + 7 * 3600
        patch(time, "time", { later }) {
            assertEqual(read(), 0)
        }
        made(f, "alac", seconds = 3)
        assertEqual(read(), 1, "it changed")
        patch(media, "AAC", setOf("aac", "alac")) {
            assertEqual(read("left_out" to null), 1, "its kind is played now")
        }
        assertEqual(len(database.query("SELECT 1 FROM tracks")), 1)
        made(f, "alac", seconds = 4)
        assertEqual(read(), 1, "and no more")
        assertEqual(database.query("SELECT 1 FROM tracks"), listOf<Any?>())
        f.unlink()
        read("left_out" to null)
        assertEqual(database.query("SELECT 1 FROM left_out"), listOf<Any?>())
    }

    /** Between the word that it is left out and its going: the next scan ends it. */
    @Test fun test_a_scan_that_was_cut_short_leaves_nothing_behind() {
        val f = music / "1.m4a"
        made(f, "aac")
        made(music / "2.m4a", "aac", no = 2)
        scanner.scan()
        made(f, "alac")
        patch(moved, "remember", sideEffect = OSError("the disk is full")) { suppress<OSError> {
            scanner.scan()
        } }
        clear()
        assertEqual(read(), 0)
        assertEqual(database.query("SELECT path FROM tracks").map { r -> r["path"] }, listOf("2.m4a"))
    }

    @Test fun test_a_folder_that_is_away_keeps_what_was_found_out() {
        made(music / "Lossless" / "1.m4a", "alac")
        made(music / "1.m4a", "aac")
        read()
        val away = music.rename(music.withName("away"))
        assertRaises<FileNotFoundError> {
            scanner.scan()
        }
        away.rename(music)
        assertEqual(read(), 0)
    }

    @Test fun test_one_that_is_damaged_is_told_as_such() {
        (music / "1.m4a").writeBytes(b("x"))
        val changes = scanner.scan()
        assertEqual(Pair(changes["left_out"], changes["damaged"]), Pair(null, 1))
    }

    /** It has lost something, as an MP3: a FLAC of the same album wins, whatever its numbers say. */
    @Test fun test_the_better_copy_is_kept() {
        made(music / "A" / "1.m4a", "aac")
        made(music / "B" / "1.flac", "flac")
        made(music / "A" / "2.m4a", "aac", no = 2)
        made(music / "B" / "2.flac", "flac", no = 2)
        scanner.scan()
        val ranked = duplicates._albums().sortedBy { duplicates._rank(it) }
        assertEqual(ranked.map { a -> Pair(a.str("format").split()[0], a["lossy"]) }, listOf(Pair("FLAC", 0), Pair("AAC", 1)))
    }

    @Test fun test_it_is_sent_as_it_is() {
        assertEqual(player.MIME[".m4a"], "audio/mp4")
        assertEqual(smaller.size("aac", 200.0, 8_000_000), 0, "small already: no copy, no MP3 of it")
        val dev = object : device.Device("", "", "", "", "", "") {  // mock.Mock(**{"has.return_value": True, "call.return_value": {...}})
            override fun has(serviceType: String) = true
            override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>) =
                mutableMapOf("Sink" to "http-get:*:audio/flac:*,http-get:*:audio/mp4:*")
        }
        assertEqual(capabilities._formats(dev), listOf("flac", "aac"))
    }

    /** A kind that is not looked for in an .m4a only: whatever ffprobe says of a .wav is taken as it was. */
    @Test fun test_other_files_are_asked_as_before() {
        val said = b("{\u0022streams\u0022: [{\u0022codec_type\u0022: \u0022audio\u0022, \u0022codec_name\u0022: \u0022ac3\u0022}], \u0022format\u0022: {\u0022duration\u0022: \u00221\u0022}}")
        patch(media, "_run", returnValue = subprocess.CompletedProcess(listOf<Any?>(), 0, said)) {
            assertIsNotNone(media.about(Path("x.wav")))
            assertIsNone(media.about(Path("x.m4a")))
            assertEqual(media.unplayed(Path("x.m4a")), "AC3")
            assertEqual(tags.parseProbe(media.about(Path("x.wav"))!!)["codec"], "ac3")
        }
    }
}
