/** Tag parsing and fallbacks for untagged rips (no ffmpeg needed). */
package test_tags

import base.*
import org.junit.Test
import server.*
import server.scanner.albumFolder
import server.scanner.albumGroup
import server.scanner.stripDisc
import testing.*

fun _probeJson(fmtTags: Any? = null, codec: String = "flac", bits: String = "16", art: Boolean = false): Dict {
    val streams = mutableListOf(dictOf("codec_type" to "audio", "codec_name" to codec, "sample_rate" to "44100", "bits_per_raw_sample" to bits, "channels" to 2))
    if (art) {
        streams.add(dictOf("codec_type" to "video", "codec_name" to "mjpeg", "disposition" to dictOf("attached_pic" to 1)))
    }
    return dictOf("format" to dictOf("duration" to "264.22", "tags" to (fmtTags or { dictOf() })), "streams" to streams)
}


val EMPTY = tags.parseProbe(_probeJson())


class ParseProbeTest : TestCase() {
    @Test fun test_flac_uppercase_keys() {
        val raw = dictOf("TITLE" to "Hi Scores", "ARTIST" to "Boards of Canada", "ALBUM" to "Hi Scores", "track" to "6/12", "disc" to "1", "DATE" to "1996-10-21")
        val t = tags.parseProbe(_probeJson(raw))
        assertEqual(Triple(t["title"], t["artist"], t["album"]), Triple("Hi Scores", "Boards of Canada", "Hi Scores"))
        assertEqual(Triple(t["track_no"], t["disc_no"], t["year"]), Triple(6, 1, 1996))
        assertEqual(Triple(t["codec"], t["sample_rate"], t["bits"]), Triple("flac", 44100, 16))
        assertAlmostEqual(t["duration"] as Double, 264.22)
    }

    @Test fun test_aiff_id3_album_artist_and_art() {
        val raw = dictOf("title" to "PREY", "artist" to "SZARY", "album_artist" to "Modeselektor", "track" to "1")
        val t = tags.parseProbe(_probeJson(raw, codec = "pcm_s24be", bits = "24", art = true))
        assertEqual(t["album_artist"], "Modeselektor")
        assertTrue(t["has_art"])
        assertEqual(t["bits"], 24)
    }

    /** ID3v2.2, three letters for a name: ffprobe has words of its own for all of them but the disc. */
    @Test fun test_the_disc_of_an_old_mp3() {
        skipUnless(if (!shutil.which(config.FFPROBE).isNullOrEmpty()) shutil.which(config.FFMPEG) else shutil.which(config.FFPROBE), "needs ffmpeg")

        fun frame(name: ByteArray, text: ByteArray): ByteArray {
            return name + (len(text) + 1).toBytes(3) + b("\u0000") + text
        }

        val tag = listOf(Pair(b("TT2"), b("One")), Pair(b("TAL"), b("Two discs")), Pair(b("TRK"), b("3/9")), Pair(b("TPA"), b("2/3"))).map { (name, text) -> frame(name, text) }.let { b("").join(it) }
        val size = listOf(21, 14, 7, 0).map { n -> (len(tag) shr n and 127).toByte() }.toByteArray()
        val sound = mutableListOf(config.FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=duration=1", "-write_xing", "0", "-id3v2_version", "0", "-f", "mp3", "-")
        var t: Any? = null
        with_(tempfile.TemporaryDirectory()) { d ->
            val old = Path(d) / "old.mp3"
            old.writeBytes(b("ID3\u0002\u0000\u0000") + size + tag + subprocess.run(sound, check = true, captureOutput = true).stdout)
            t = tags.parseProbe(media.about(old)!!)
        }
        assertEqual(listOf(t["title"], t["album"], t["track_no"], t["disc_no"]), listOf("One", "Two discs", 3, 2))
    }

    @Test fun test_untagged() {
        assertEqual(listOf(EMPTY["title"], EMPTY["artist"], EMPTY["track_no"], EMPTY["has_art"]), listOf("", "", 0, false))
    }
}


class FallbackTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var folder: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        folder = Path(tmp.name) / "Ken Ishii - Mix-Up, Volume 3"
        folder.mkdir()
    }

    override fun tearDown() {
        tmp.cleanup()
    }

    fun _cue(text: String): Pair<Map<String, String>, Map<String, Map<String, String>>> {
        (folder / "Mix-Up, Volume 3.cue").writeText(text, encoding = "utf-8")
        return tags.readCue(folder)
    }

    @Test fun test_cue_sheet() {
        val cue = _cue(
            "REM DATE 1996\nPERFORMER \"Ken Ishii\"\nTITLE \"Mix-Up, Volume 3\"\nFILE \"01 - Ken Ishii - Kala.wav\" WAVE\n" +
            "  TRACK 01 AUDIO\n    TITLE \"Kala\"\n    PERFORMER \"Ken Ishii\"\n",
        )
        val t = tags.fillFallbacks(folder / "01 - Ken Ishii - Kala.wav", EMPTY, cue)
        assertEqual(
            listOf(t["title"], t["artist"], t["album"], t["album_artist"], t["track_no"], t["year"]), listOf("Kala", "Ken Ishii", "Mix-Up, Volume 3", "Ken Ishii", 1, 1996),
        )
    }

    @Test fun test_one_file_for_many_songs() {
        val cue = _cue("TITLE \"Orbits\"\nPERFORMER \"Ada\"\nFILE \"album.wav\" WAVE\n  TRACK 01 AUDIO\n    TITLE \"Dawn\"\n  TRACK 02 AUDIO\n    TITLE \"Glass\"\n")
        val t = tags.fillFallbacks(folder / "album.wav", EMPTY, cue)
        assertEqual(Triple(t["title"], t["album"], t["artist"]), Triple("album", "Orbits", "Ada"), "not the name of its last song")
    }

    /** Its names stand above the FILE line of its own: they were given to the file before. */
    @Test fun test_a_song_whose_gap_is_in_the_file_before() {
        val album = "PERFORMER \"Ada\"\nTITLE \"Orbits\"\n"
        val gaps = 
            "FILE \"01 a.wav\" WAVE\n  TRACK 01 AUDIO\n    TITLE \"Dawn\"\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    TITLE \"Glass\"\n    INDEX 00 03:00:00\n" +
            "FILE \"02 b.wav\" WAVE\n    INDEX 01 00:00:00\n  TRACK 03 AUDIO\n    TITLE \"Moon\"\n    INDEX 00 03:00:00\n" +
            "FILE \"03 c.wav\" WAVE\n    INDEX 01 00:00:00\n"
        val plain = 
            listOf(Pair("01 a.wav", "Dawn"), Pair("02 b.wav", "Glass"), Pair("03 c.wav", "Moon")).withIndex().map { (at, x_) -> val n = at + 1; val (f, t) = x_; "FILE \"$f\" WAVE\n  TRACK 0$n AUDIO\n    TITLE \"$t\"\n    INDEX 00 00:00:00\n    INDEX 01 00:02:00\n" }.joinToString("")
        for (text in listOf(gaps, plain, plain.replace("    INDEX 00 00:00:00\n    INDEX 01 00:02:00\n", ""))) {
            val (about, perFile) = _cue(album + text)
            assertEqual(about, dictOf("album_artist" to "Ada", "album" to "Orbits"))
            assertEqual(perFile.entries.associate { (f, t) -> f to t["title"] }, dictOf("01 a.wav" to "Dawn", "02 b.wav" to "Glass", "03 c.wav" to "Moon"))
        }
    }

    /** Made for it, in a tag or a sheet of a downloaded album: the whole server stood still for minutes. */
    @Test fun test_a_long_run_of_accents_holds_nothing_up() {
        val run = "a" + "\u0301\u0316".repeat(300_000)
        val since = time.monotonic()
        var t = tags.parseProbe(_probeJson(dictOf("TITLE" to "Dawn", "LYRICS" to run, "COMMENT" to run)))
        assertEqual(t["title"], "Dawn")
        t = tags.parseProbe(_probeJson(listOf("TITLE", "ARTIST", "ALBUM", "ALBUM_ARTIST", "GENRE").associate { k -> k to run }.toMutableMap()))
        for (k in listOf("title", "artist", "album", "album_artist", "genre")) {
            assertLessEqual(len(t[k]), tags.LONGEST, k)
            database.nameOrder(t[k] as String)
        }
        val (about, perFile) = _cue("TITLE \"Orbits\"\nREM COMMENT \"${s(run.cut(0, 400_000))}\"\nFILE \"a.wav\" WAVE\n  TITLE \"Dawn\"\n")
        assertEqual(Pair(about["album"], perFile["a.wav"]["title"]), Pair("Orbits", "Dawn"))
        val said = io.StringIO()
        redirectStdout(said) {
            assertEqual(_cue("TITLE \"Orbits\"\n" + "x\n".repeat(tags.LARGEST_CUE)), Pair(mapOf<Any, Any>(), mapOf<Any, Any>()))
        }
        assertIn("too large", said.getvalue())
        assertLess(time.monotonic() - since, 5)
    }

    /** The library of an earlier version has the names of files as the disk spells them. */
    @Test fun test_a_cue_sheet_knows_more_however_the_accents_were_kept() {
        val folder = this.folder / unicodedata.normalize("NFD", "Été")
        val kept = dictOf(*EMPTY.pairs, "title" to unicodedata.normalize("NFD", "Forêt"), "album" to folder.name)
        val path = folder / unicodedata.normalize("NFD", "01 - Forêt.wav")
        assertTrue(tags.cueKnowsMore(path, kept, Pair(mapOf("album" to "Orbits"), mapOf())))
        assertTrue(tags.cueKnowsMore(path, kept, Pair(mapOf(), mapOf(unicodedata.normalize("NFC", path.name) to mapOf("title" to "Forêt, live")))))
        assertFalse(tags.cueKnowsMore(path, kept, Pair(mapOf("album" to "Été"), mapOf())), "the same names: nothing to read again")
    }

    /** EAC writes '....' for names it cannot encode; the file name has the real one. */
    @Test fun test_cue_placeholder_loses_to_file_name() {
        val cue = _cue(
            "PERFORMER \"Ken Ishii\"\nTITLE \"Mix-Up, Volume 3\"\nFILE \"15 - .... - Riot in Lagos.wav\" WAVE\n" +
            "  TRACK 15 AUDIO\n    TITLE \"Riot in Lagos\"\n    PERFORMER \"....\"\n",
        )
        val name = unicodedata.normalize("NFD", "15 - 坂本龍一 - Riot in Lagos.wav")  // SMB can return NFD names
        val t = tags.fillFallbacks(folder / name, EMPTY, cue)
        assertEqual(Triple(t["title"], t["artist"], t["track_no"]), Triple("Riot in Lagos", "坂本龍一", 15))
    }

    @Test fun test_file_and_folder_names() {
        val t = tags.fillFallbacks(folder / "03. Some Title.flac", EMPTY, Pair(mapOf(), mapOf()))
        assertEqual(Triple(t["title"], t["track_no"], t["album"]), Triple("Some Title", 3, "Mix-Up, Volume 3"))
    }

    @Test fun test_tags_win_over_fallbacks() {
        var t = dictOf(*EMPTY.pairs, "title" to "Real", "artist" to "Tagged", "album" to "Tagged Album", "track_no" to 7)
        t = tags.fillFallbacks(folder / "01 - Other - Name.flac", t, Pair(mapOf("album" to "Cue Album"), mapOf()))
        assertEqual(listOf(t["title"], t["artist"], t["album"], t["track_no"]), listOf("Real", "Tagged", "Tagged Album", 7))
    }
}


class AlbumFolderTest : TestCase() {
    @Test fun test_disc_subfolders() {
        assertEqual(albumFolder("Aphex Twin - Drukqs/CD2"), Pair("Aphex Twin - Drukqs", 2))
        assertEqual(albumFolder("X/Disc 1"), Pair("X", 1))
        assertEqual(albumFolder("Artist - Album"), Pair("Artist - Album", 0))
        assertEqual(albumFolder("CD1"), Pair("CD1", 0))  // a top-level folder is an album, not a disc
    }

    /** A recording named after its date and time, a barcode as the track number: it stopped the whole scan. */
    @Test fun test_a_number_the_database_cannot_hold() {
        var t = tags.parseProbe(_probeJson(dictOf("track" to "12345678901234567890")))
        assertEqual(t["track_no"], 0)
        t = tags.fillFallbacks(Path("/m/A/20260101123059123456 Rain.flac"), dictOf(*EMPTY.pairs, "track_no" to 0), Pair(mapOf(), mapOf()))
        assertEqual(Pair(t["track_no"], t["title"]), Pair(0, "Rain"))
    }

    @Test fun test_disc_markers_in_names() {
        assertEqual(stripDisc("Live in London Disc 2"), Pair("Live in London", 2))
        assertEqual(stripDisc("Their Law (CD1)"), Pair("Their Law", 1))
        assertEqual(stripDisc("We Are Skint [Disc 1]"), Pair("We Are Skint", 1))
        assertEqual(stripDisc("Beastie Boys - Alive - CD2"), Pair("Beastie Boys - Alive", 2))
        assertEqual(stripDisc("Logical Progression, Level 1 (2 of 2)"), Pair("Logical Progression, Level 1", 2))
        assertEqual(stripDisc("Sounds Of The Universe (Disc 1"), Pair("Sounds Of The Universe", 1))
        // not discs: volumes are releases of their own, catalog numbers, a name that is only a marker
        assertEqual(stripDisc("Jazz Brakes, Volume 4"), Pair("Jazz Brakes, Volume 4", 0))
        assertEqual(stripDisc("Ninja Tune XX - Xxclusives 1 ZENCD160E"), Pair("Ninja Tune XX - Xxclusives 1 ZENCD160E", 0))
        assertEqual(stripDisc("Modeselektion Vol.01 #1"), Pair("Modeselektion Vol.01 #1", 0))
        assertEqual(stripDisc("CD2"), Pair("CD2", 0))
    }

    @Test fun test_album_group() {
        assertEqual(albumGroup("Cd collection/Beastie Boys - Alive - CD1", "Alive"), listOf("Cd collection", "Alive", 1, true))
        assertEqual(albumGroup("BB/Anthology", "Anthology [CD2]"), listOf("BB", "Anthology", 2, true))
        assertEqual(albumGroup("H/Headz Part A Disc 2/Headz Part A Disc 2", "Headz Part A Disc 2"), listOf("H/Headz Part A", "Headz Part A", 2, true))
        assertEqual(albumGroup("CB/Singles (Virgin)/Singles (CD2 - Virgin, 50999)", "Singles 93-03"), listOf("CB/Singles (Virgin)", "Singles 93-03", 2, true))
        assertEqual(albumGroup("P/Their Law (XLCD 190X)", "Their Law"), listOf("P/Their Law (XLCD 190X)", "Their Law", 0, false))
        assertEqual(albumGroup("Aphex Twin - Drukqs/CD2", "Drukqs"), listOf("Aphex Twin - Drukqs", "Drukqs", 2, false))
        assertEqual(albumGroup("Artist - Album", "Album"), listOf("Artist - Album", "Album", 0, false))
        assertEqual(
            albumGroup("Compilations/Ninja Tune XX - Xxclusives 1 ZENCD160E", "Xxclusives"),
            listOf("Compilations/Ninja Tune XX - Xxclusives 1 ZENCD160E", "Xxclusives", 0, false),
        )
    }
}


class CueFaultsTest : TestCase() {
    lateinit var folder: Path
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        folder = Path(tmp.name)
    }

    @Test fun test_a_file_that_says_nothing_has_empty_fields() {
        for (data in listOf<Dict>(dictOf(), dictOf("format" to null, "streams" to null), dictOf("streams" to mutableListOf(dictOf("codec_type" to "video"))))) {
            val got = tags.parseProbe(data)
            assertEqual(listOf(got["codec"], got["has_art"], got["title"], got["bits"]), listOf("", false, "", 0), data)
        }
    }

    @Test fun test_a_picture_is_a_cover_only_when_it_is_attached() {
        fun art(vararg streams: Any?): Any? {
            return tags.parseProbe(dictOf("streams" to streams.toMutableList()))["has_art"]
        }

        assertFalse(art(dictOf("codec_type" to "video", "disposition" to null), dictOf("codec_type" to "video", "disposition" to dictOf("attached_pic" to 0))))
        assertFalse(art(dictOf("codec_type" to "audio", "disposition" to dictOf("attached_pic" to 1))))
        assertTrue(art(dictOf("codec_type" to "audio"), dictOf("codec_type" to "video", "disposition" to dictOf("attached_pic" to 1))))
    }

    @Test fun test_the_other_names_of_a_tag() {
        for ((name, field, want) in listOf(
            Triple("album_artist", "album_artist", "7"), Triple("albumartist", "album_artist", "7"), Triple("album artist", "album_artist", "7"),
            Triple("disc", "disc_no", 7), Triple("discnumber", "disc_no", 7), Triple("tpa", "disc_no", 7),
        )) {
            assertEqual(tags.parseProbe(dictOf("format" to dictOf("tags" to dictOf(name to "7"))))[field], want, name)
        }
    }

    @Test fun test_a_folder_called_like_a_sheet_is_none_and_a_track_line_before_any_file_says_nothing() {
        (folder / "dir.cue").mkdir()
        (folder / "a.cue").writeText("TRACK 01 AUDIO\nTITLE \"A\"\nFILE \"01.wav\" WAVE\n")
        assertEqual(tags.readCue(folder), Pair(dictOf("album" to "A"), dictOf()))
    }

    @Test fun test_the_sheet_fills_only_what_is_missing_and_no_name_that_is_none() {
        val empty = dictOf("title" to "", "artist" to "", "album" to "", "album_artist" to "", "track_no" to 0, "year" to 0)
        val path = folder / "Bo - Tides" / "07.flac"
        val dots = Pair(mapOf("album_artist" to "...."), mapOf("07.flac" to mapOf("title" to "???", "artist" to ". .")))
        var got = tags.fillFallbacks(path, empty, dots)
        assertEqual(Triple(got["title"], got["artist"], got["album_artist"]), Triple("07", "", ""))
        val has = dictOf(*empty.pairs, "title" to "T", "artist" to "R", "album_artist" to "AA", "track_no" to 3)
        val cue = Pair(mapOf("album_artist" to "X"), mapOf("07.flac" to mapOf("title" to "Y", "artist" to "Z")))
        got = tags.fillFallbacks(path, has, cue)
        assertEqual(listOf(got["title"], got["artist"], got["album_artist"], got["track_no"]), listOf("T", "R", "AA", 3))
        got = tags.fillFallbacks(folder / "x" / "09 - Bo - Reef.flac", has, Pair(mapOf(), mapOf()))
        assertEqual(Triple(got["title"], got["artist"], got["track_no"]), Triple("T", "R", 3), "nor does the file's name")
        assertEqual(tags.fillFallbacks(folder / "x" / "09 Reef.flac", has, Pair(mapOf(), mapOf()))["track_no"], 3)
    }

    @Test fun test_a_duration_that_is_no_number_is_none() {
        assertEqual(tags.parseProbe(dictOf("format" to dictOf("duration" to "N/A")))["duration"], 0.0)
    }

    @Test fun test_a_sheet_that_cannot_be_read_is_named() {
        (folder / "a.cue").writeText("TITLE \"A\"")
        val unread = mutableListOf<String>()
        patch(Path::class, "readBytes", sideEffect = PermissionError()) {
            assertEqual(tags.readCue(folder, unread), Pair(dictOf(), dictOf()))
            assertEqual(unread, listOf("a.cue"))
            assertEqual(tags.readCue(folder), Pair(dictOf(), dictOf()))
        }
    }

    @Test fun test_a_sheet_in_an_old_encoding_is_read() {
        (folder / "a.cue").writeBytes("TITLE \"Café\"\nFILE \"01.wav\" WAVE\n  TITLE \"Déjà\"\n".encode("latin-1"))
        val (album, files) = tags.readCue(folder)
        assertEqual(Pair(album, files), Pair(dictOf("album" to "Café"), dictOf("01.wav" to dictOf("title" to "Déjà"))))
    }
}
