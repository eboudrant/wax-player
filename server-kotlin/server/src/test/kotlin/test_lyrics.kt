/** Not in Python. Lyrics that lie beside the music (server/lyrics.kt). Every word here is invented. */
package test_lyrics

import base.*
import org.junit.Test
import server.*
import testing.*

val CASES = json.loads((Path(__test__).parent.parent / "kotlin/shared/cases/lyrics.json").readText(encoding = "utf-8")) as Dict


class ReadTest : TestCase() {
    @Test fun test_the_cases_of_what_a_file_says() {
        for (case in CASES.list<Dict>("read")) {
            subTest("name" to case["name"]) {
                val data = if ("bytes" in case) bytes.fromhex(case.str("bytes")) else case.str("text").encode()
                val text = lyrics.decoded(data)
                assertEqual(if (text == null) null else lyrics.parsed(text, case.str("kind")), case["answer"])
            }
        }
    }

    @Test fun test_the_cases_of_the_line_that_is_sung() {
        for (case in CASES.list<Dict>("line")) {
            subTest("name" to case["name"]) {
                assertEqual(case.list<Number>("at").indexOfLast { at -> at.toDouble() <= case.num("position") }, case["line"])
            }
        }
    }

    @Test fun test_a_strangers_file_has_limits() {
        val one = lyrics.parsed("[00:01.00]" + "a".repeat(5000), "synced")!!
        assertEqual(one.list<Dict>("lines")[0].str("text").length, lyrics.LONGEST)
        assertEqual(lyrics.parsed("x\n".repeat(20_000), "plain")!!.list<Dict>("lines").size, lyrics.MOST_LINES)
        val many = (0 until 20_000).joinToString("\n") { n -> "[${n / 60}:${n % 60}][${n / 60}:${n % 60}.5]x" }
        assertEqual(lyrics.parsed(many, "synced")!!.list<Dict>("lines").size, lyrics.MOST_LINES)
        val repeated = lyrics.parsed((0 until 50).joinToString("\n") { n -> (0 until 100).joinToString("") { s -> "[$n:${s % 60}.$s]" } + "a".repeat(500) }, "synced")!!.list<Dict>("lines")
        assertTrue(repeated.sumOf { l -> l.str("text").length } <= lyrics.MOST_LETTERS)
        assertGreater(repeated.size, 400, "and the first ones are there")
        assertEqual(lyrics.parsed("[9999:59.999]x", "synced")!!.list<Dict>("lines")[0]["at"], lyrics.LATEST)
        for (odd in listOf("[".repeat(100_000), "[00:01.00]".repeat(50_000), "<00:01.00>".repeat(50_000), "[offset:" + "9".repeat(50_000) + "]", "[00:75.00]".repeat(50_000),
            "[00:75.00]".repeat(50_000) + "\nwords", (1..5_000).joinToString("\n") { n -> "[00:01.00]$n" + "a".repeat(90) })) {
            val began = time.monotonic()
            val said = lyrics.parsed(odd, "synced")
            assertTrue(said == null || said.list<Dict>("lines").all { l -> l.str("text").length <= lyrics.LONGEST })
            assertLess(time.monotonic() - began, 2.0)
        }
    }
}


/** A library on the disk, without a look into its files. */
class ScanTest : TestCase() {
    lateinit var root: Path
    lateinit var music: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name); music = root / "music"
        for (p in listOf(
            patcher(config, "DATA_DIR", root),
            patcher(config, "MUSIC_DIR", music),
            patcher(config, "ART_DIR", root / "art"),
            patcher(config, "METADATA_ONLINE", false),
            patcher(renderers, "SETTINGS_FILE", root / "settings.json"),
            patcher(scanner, "_probeOne", ::probed),
            patcher(scanner, "requestScan"),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        addCleanup {
            database.conn().close()
            database._conn = null
        }
        for (name in listOf("Album/01 Boats.flac", "Album/02 Tide.mp3", "Other/01 Lamp.wav")) {
            put(name)
        }
    }

    fun probed(libs: List<libraries.Root>, vpath: String, cueCache: Any?, cueLock: Any?): Dict {
        val p = Path(vpath)
        return dictOf(
            "title" to p.stem, "artist" to "The Quiet Harbour", "album" to p.parent.name, "album_artist" to "The Quiet Harbour", "track_no" to 1, "disc_no" to 0, "year" to 2020,
            "genre" to "Ambient", "duration" to 100.0, "codec" to "flac", "sample_rate" to 44100, "bits" to 16, "channels" to 2, "has_art" to false,
        )
    }

    fun put(name: String, text: String = "x") {
        (music / name).parent.mkdir(parents = true, existOk = true)
        (music / name).writeText(text, encoding = "utf-8")
    }

    fun kinds(): Map<String, String> = database.query("SELECT path, kind FROM lyrics ORDER BY path").associate { r -> r.str("path") to r.str("kind") }

    fun id(path: String): Long = database.query("SELECT id FROM tracks WHERE path = ?", path)[0].long("id")

    @Test fun test_while_it_is_off_nothing_looks_for_them_and_nothing_names_them() {
        put("Album/01 Boats.lrc", "[00:01.00]We fold the boats")
        scanner.scan()
        assertEqual(kinds(), mapOf<String, String>())
        assertIsNone(lyrics.get(id("Album/01 Boats.flac")))
        assertEqual(lyrics.public(), dictOf("on" to false))
        assertNotIn("lyrics", hello.answer().list<String>("can"))
        assertNotIn("lyrics", json.dumps(database.getAlbum(1)))
    }

    @Test fun test_they_come_change_and_go_while_no_track_changes() {
        lyrics.turnOn(true)
        assertIn("lyrics", hello.answer().list<String>("can"))
        scanner.scan()
        assertEqual(lyrics.public(), dictOf("on" to true, "synced" to 0, "plain" to 0, "tracks" to 3))
        put("Album/01 Boats.lrc", "[00:01.00]We fold the boats")
        put("Album/01 Boats.txt", "We fold the boats")
        put("Album/02 Tide.TXT", "and give them")
        put("Album/notes.txt", "a letter to the family")
        put("Album/.01 Boats.lrc", "[00:01.00]hidden")
        put("Other/01 Lamp.lrc.txt", "no")
        val before = scanner.groupingCount()
        scanner.scan()
        assertEqual(kinds(), mapOf("Album/01 Boats.flac" to "synced", "Album/02 Tide.mp3" to "plain"))
        assertGreater(scanner.groupingCount(), before, "who keeps the library learns of it")
        assertEqual(lyrics.public(), dictOf("on" to true, "synced" to 1, "plain" to 1, "tracks" to 3))
        val same = scanner.groupingCount()
        scanner.scan()
        assertEqual(scanner.groupingCount(), same, "nothing new")

        put("Album/01 Boats.lrc", "[00:02.00]Another line")
        assertEqual(lyrics.get(id("Album/01 Boats.flac"))!!.list<Dict>("lines"), listOf(dictOf("at" to 2.0, "text" to "Another line")), "without a scan")
        (music / "Album/01 Boats.lrc").unlink()
        assertIsNone(lyrics.get(id("Album/01 Boats.flac")))
        scanner.scan()
        assertEqual(kinds()["Album/01 Boats.flac"], "plain", "the other one that lies there")
        (music / "Album/01 Boats.txt").unlink()
        scanner.scan(folders = setOf("Album"))
        assertEqual(kinds().keys.toList(), listOf("Album/02 Tide.mp3"), "the check of a folder sees it too")
        put("Other/01 Lamp.txt", "a lamp")
        scanner.scan(folders = setOf("Other"))
        assertEqual(kinds().size, 2, "and leaves the other folders")
        lyrics.turnOn(false)
        assertEqual(kinds(), mapOf<String, String>())
    }

    @Test fun test_each_answer_about_the_track_says_which_kind() {
        put("Album/01 Boats.lrc", "[00:01.00]We fold the boats")
        lyrics.turnOn(true)
        scanner.scan()
        val album = database.getAlbum(database.query("SELECT album_id AS a FROM tracks WHERE path = 'Album/01 Boats.flac'")[0].long("a"))!!
        assertEqual(album.list<Dict>("tracks").map { t -> t["lyrics"] }, listOf("synced", null))
        val said = gzip.decompress(catalog.get().packed.bytes()).decode()
        assertEqual(re.findall("\"lyrics\": \"\\w+\"", said), listOf("\"lyrics\": \"synced\""))
        assertEqual(lyrics.kind("Album/01 Boats.flac"), "synced")
        assertEqual(lyrics.kind("Album/02 Tide.mp3"), "")
    }

    @Test fun test_a_file_that_is_no_track_changes_nothing() {
        lyrics.turnOn(true)
        put("Album/03 Other.flac"); put("Album/03 Other.lrc", "[00:01.00]x")
        patch(scanner, "_probeOne", { libs: List<libraries.Root>, p: String, c: Any?, l: Any? -> if ("03" in p) null else probed(libs, p, c, l) }) {
            scanner.scan()
            val before = scanner.groupingCount()
            scanner.scan(); scanner.scan()
            assertEqual(scanner.groupingCount(), before, "nobody is told at each scan")
        }
        assertEqual(kinds(), mapOf<String, String>())
    }

    @Test fun test_they_come_in_pieces_and_what_is_written_down_is_told() {
        lyrics.turnOn(true)
        scanner.scan()
        val found = lyrics.Found()
        for (n in listOf("Album/01 Boats.lrc", "Album/02 Tide.lrc")) found.see(n)
        val tracks = listOf("Album/01 Boats.flac") + (0 until 600).map { n -> "No/$n.flac" } + listOf("Album/02 Tide.mp3")
        var told = 0
        lyrics.scanned(tracks, found) { told += 1 }
        assertEqual(Pair(told, kinds().size), Pair(2, 2))
        assertEqual(found.files.size, 0)
    }

    @Test fun test_they_are_told_also_when_the_scan_breaks_off_after_it() {
        lyrics.turnOn(true)
        scanner.scan()
        put("Album/01 Boats.lrc", "[00:01.00]We fold the boats")
        val before = scanner.groupingCount()
        patch(moved, "followPlaces", sideEffect = OSError("the disk is full")) { suppress<OSError> { scanner.scan() } }
        assertEqual(scanner.groupingCount(), before + 1)
        scanner.scan()
        assertEqual(scanner.groupingCount(), before + 1, "once")
    }

    @Test fun test_what_is_no_file_of_ours_is_not_read() {
        lyrics.turnOn(true)
        for (n in listOf("01 Boats.txt", "02 Tide.txt")) put("Album/$n", "words")
        scanner.scan()
        val boats = id("Album/01 Boats.flac"); val tide = id("Album/02 Tide.mp3")
        (root / "secret.txt").writeText("secret")
        (music / "Album/01 Boats.txt").unlink()
        os.symlink(root / "secret.txt", music / "Album/01 Boats.txt")
        assertIsNone(lyrics.get(boats), "never out of the music folder")
        patch(lyrics, "MOST_BYTES", 4) { assertIsNone(lyrics.get(tide), "too long") }
        // a link that was put there after the path was looked at
        patch(libraries, "resolve", returnValue = music / "Album/01 Boats.txt") { assertIsNone(lyrics.get(tide), "no link is followed") }
        (music / "Album/02 Tide.txt").unlink()
        subprocess.run(listOf("mkfifo", str(music / "Album/02 Tide.txt")), check = true)
        val began = time.monotonic()
        assertIsNone(lyrics.get(tide))
        assertLess(time.monotonic() - began, 2.0, "nobody waits for a pipe")
        (music / "Album/02 Tide.txt").unlink()
        (music / "Album/02 Tide.txt").mkdir()
        assertIsNone(lyrics.get(tide))
        assertIsNone(lyrics.get(999))
    }

    @Test fun test_the_words_are_in_no_log_and_in_no_table() {
        put("Album/01 Boats.lrc", "[00:01.00]Zirrelwind over the quay")
        lyrics.turnOn(true)
        val log = io.StringIO()
        redirectStdout(log) {
            scanner.scan()
            assertIn("Zirrelwind", json.dumps(lyrics.get(id("Album/01 Boats.flac"))))
        }
        assertNotIn("Zirrelwind", log.getvalue())
        database.conn().execute("PRAGMA wal_checkpoint(TRUNCATE)")
        for (f in listOf("library.db", "user.db", "settings.json")) {
            assertNotIn("Zirrelwind", (root / f).readBytes().decode("latin-1"))
        }
    }
}
