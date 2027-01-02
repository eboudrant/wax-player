/** Several music folders: virtual paths, scanning, serving, adding/removing, unavailable folders, folder browser. */
package test_libraries

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun tone(path: Path, title: String, album: String, artist: String = "Test Artist") {
    path.parent.mkdir(parents = true, existOk = true)
    subprocess.run(listOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=duration=2", "-metadata", "title=$title",
                    "-metadata", "album=$album", "-metadata", "artist=$artist", str(path)), check = true)
}


@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)  // as unittest runs them: each goes on where the one before left off
class LibrariesTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: Pair<Pair<Path, String>, Pair<Path, Path>>? = null
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        lateinit var main: Path
        lateinit var extra: Path
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            main = root / "music"; extra = root / "Other Drive"
            tone(main / "Main Artist - First" / "01.flac", "Main song", "First", "Main Artist")
            tone(extra / "Extra Artist - Second" / "01.flac", "Extra song", "Second", "Extra Artist")
            saved = Pair(Pair(config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY), Pair(config.ART_DIR, renderers.SETTINGS_FILE))
            config.MUSIC_DIR = main; config.MUSIC_DIR_DISPLAY = "/volume1/music"; config.ART_DIR = root / "art"
            config.ART_DIR.mkdir()
            renderers.SETTINGS_FILE = root / "settings.json"
            database.connect(root / "library.db", root / "user.db")
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            val (music, rest) = saved!!; config.MUSIC_DIR = music.first; config.MUSIC_DIR_DISPLAY = music.second; config.ART_DIR = rest.first; renderers.SETTINGS_FILE = rest.second
            tmp.cleanup()
        }
    }

    fun api(path: String, body: Any? = null): Any? {
        val data = if (body != null) json.dumps(body).encode() else null
        val req = urllib.request.Request(base + path, data = data, headers = if (truthy(data)) dictOf("Content-Type" to "application/json") else dictOf())
        return with_(urllib.request.urlopen(req)) { r ->
            json.loads(r.read())
        }
    }

    fun paths(): List<Any?> {
        return database.query("SELECT path FROM tracks").map { r -> r["path"] }.sorted()
    }

    @Test fun test_1_default_is_music_dir() {
        assertEqual(libraries.roots().map { r -> Pair(r.name, r.path) }, listOf(Pair("", main)))
        scanner.scan()
        assertEqual(paths(), listOf("Main Artist - First/01.flac"))  // primary folder: plain relative paths, as before
    }

    /** It was taken for the mark of another music folder, and left out without a word. */
    @Test fun test_1b_a_folder_whose_name_starts_with_an_at_sign() {
        for (name in listOf("@home/Home Artist - Third", "@other-drive")) {  // the second one is the name the next folder gets
            tone(main / name / "01.flac", "Home song", name, "Home Artist")
        }
        try {
            scanner.scan()
            val mine = mutableListOf("@/@home/Home Artist - Third/01.flac", "@/@other-drive/01.flac")
            assertEqual(paths(), (mine + listOf("Main Artist - First/01.flac")))
            assertEqual(libraries.resolve(mine[0]), (main / "@home/Home Artist - Third/01.flac").resolve())
            assertEqual(libraries.display("@/@home/Home Artist - Third"), "/volume1/music/@home/Home Artist - Third")
            assertEqual(libraries.virtualOf(main / "@home/Home Artist - Third/01.flac", libraries.roots()), mine[0])
            assertEqual(api("/api/libraries")["folders"].map { f -> f["tracks"] }, listOf(3))
            assertEqual(scanner.scan()["probed"], 0, "known from now on")
            assertEqual(scanner._listFolders(libraries.roots(), mutableListOf(), mutableSetOf("@/@home/Home Artist - Third"), mutableSetOf()).toMutableSet(), mutableSetOf(mine[0]))
            val both = mutableListOf(libraries.Root("", main, "m"), libraries.Root("other-drive", extra, "x"))
            assertEqual(libraries.real(mine[1], both), main / "@other-drive/01.flac")
        } finally {
            shutil.rmtree(main / "@home")
            shutil.rmtree(main / "@other-drive")
            scanner.scan()
        }
        assertEqual(paths(), listOf("Main Artist - First/01.flac"))
    }

    @Test fun test_2_add_a_second_folder() {
        val folders = api("/api/libraries/add", dictOf("path" to str(extra)))["folders"]
        assertEqual(folders.map { f -> Pair(f["name"], f["primary"]) }, listOf(Pair("", true), Pair("other-drive", false)))
        scanner.scan()
        assertEqual(paths(), listOf("@other-drive/Extra Artist - Second/01.flac", "Main Artist - First/01.flac"))
        assertEqual(api("/api/libraries")["folders"].map { f -> f["tracks"] }, listOf(1, 1))

        val second = items(api("/api/albums")).first { a -> a["title"] == "Second" }
        val detail = api("/api/albums/${s(second["id"])}")
        assertEqual(detail["path"], "${s(extra.resolve())}/Extra Artist - Second")  // stored resolved (macOS: /var is /private/var)
        val first = items(api("/api/albums")).first { a -> a["title"] == "First" }
        assertEqual(api("/api/albums/${s(first["id"])}")["path"], "/volume1/music/Main Artist - First")
        with_(urllib.request.urlopen("$base/media/${s(detail["tracks"][0]["id"])}.flac")) { r ->
            assertEqual(Pair(r.status, r.headers["Content-Type"]), Pair(200, "audio/flac"))  // served from the second folder
        }
    }

    @Test fun test_3_refused_folders() {
        for (path in listOf(str(extra), str(extra / "Extra Artist - Second"), str(main.parent), "/no/such/folder", "")) {
            val ctx = assertRaises<urllib.error.HTTPError> {
                api("/api/libraries/add", dictOf("path" to path))
            }
            assertEqual(ctx.code, 400, path)
        }
    }

    @Test fun test_4_unavailable_folder_keeps_its_tracks() {
        val moved = extra.withName("Other Drive (unplugged)")
        extra.rename(moved)
        try {
            scanner.scan()
            assertIn("@other-drive/Extra Artist - Second/01.flac", paths())
            assertIn("not available", scanner.state()["error"])
            assertFalse(api("/api/libraries")["folders"][1]["available"])
        } finally {
            moved.rename(extra)
        }
    }

    @Test fun test_5_remove_keeps_user_data() {
        val second = items(api("/api/albums")).first { a -> a["title"] == "Second" }
        userdata.setLike("album", long(second["id"]), true)
        api("/api/libraries/remove", dictOf("name" to "other-drive"))
        scanner.scan()
        assertEqual(paths(), listOf("Main Artist - First/01.flac"))
        assertRaises<urllib.error.HTTPError> {
            api("/api/libraries/remove", dictOf("name" to ""))  // the last folder cannot go
        }
        api("/api/libraries/add", dictOf("path" to str(extra)))
        scanner.scan()
        assertTrue(items(api("/api/albums")).first { a -> a["title"] == "Second" }["liked"])  // the like came back
    }

    @Test fun test_6_browse() {
        val r = api("/api/fs?path=${s(urllib.request.quote(str(main.parent)))}")
        assertIn("music", r["folders"])
        assertIn("Other Drive", r["folders"])
        assertNotIn("art", r["folders"].filter { f -> (f as String).startsWith(".") })
        assertRaises<urllib.error.HTTPError> {
            api("/api/fs?path=/no/such/folder")
        }
    }
}


/** The folders' rules without music: nothing to scan, no ffmpeg. */
class FoldersTest : TestCase() {
    lateinit var root: Path
    lateinit var music: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name).resolve()
        music = root / "music"
        music.mkdir()
        for (p in listOf(
            patcher(config, "MUSIC_DIR", music),
            patcher(config, "MUSIC_DIR_DISPLAY", "/volume1/music"),
            patcher(renderers, "SETTINGS_FILE", root / "settings.json"),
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

    fun folder(vararg parts: String): Path {
        val d = root.joinpath(*parts)
        d.mkdir(parents = true, existOk = true)
        return d
    }

    fun track(path: Any?) {
        database.lock().hold {
            database.conn().execute("INSERT INTO tracks (path, folder, mtime, size, title) VALUES (?, '', 0, 1, 'T')", path)
            database.conn().commit()
        }
    }

    @Test fun test_a_name_that_is_not_text_is_not_readable() {
        assertTrue(libraries.readable("Café"))
        assertFalse(libraries.readable("Caf\udce9"))
    }

    @Test fun test_one_folder_is_shown_as_it_is_unless_it_is_the_servers() {
        assertEqual(libraries.single(music)[0].display, "/volume1/music")
        assertEqual(libraries.single(root)[0].display, str(root))
    }

    @Test fun test_a_path_of_no_known_folder_leads_nowhere() {
        assertIsNone(libraries.split("@gone/a.flac"))
        assertIsNone(libraries.real("@gone/a.flac"))
        assertIsNone(libraries.resolve("@gone/a.flac"))
        assertEqual(libraries.display("@gone/A"), "@gone/A")
        assertIsNone(libraries.split("a.flac", listOf(libraries.Root("x", music, "x"))))
    }

    @Test fun test_a_file_is_given_only_from_inside_its_folder() {
        (music / "a.flac").writeBytes(b("1"))
        (root / "secret").writeBytes(b("1"))
        assertEqual(libraries.resolve("a.flac"), music / "a.flac")
        assertIsNone(libraries.resolve("../secret"))
        assertIsNone(libraries.resolve("a\u0000b"))
        assertIsNone(libraries.resolve("."))
        assertEqual(libraries.real("."), music)
    }

    @Test fun test_a_path_outside_every_folder_has_no_virtual_one() {
        val libs = libraries.roots()
        assertIsNone(libraries.virtualOf(root / "secret", libs))
        assertEqual(libraries.virtualOf(music, libs), "")
        assertEqual(libraries.display(""), "/volume1/music")
    }

    @Test fun test_two_folders_of_one_name_get_two_names() {
        libraries._save(listOf(libraries.Root("", music, "m")))
        val names = listOf("a", "b", "c").map { d -> libraries.add(str(folder(d, "Vinyl"))).name }
        assertEqual(names, listOf("vinyl", "vinyl-2", "vinyl-3"))
        assertEqual(libraries.add(str(folder("d", "♫"))).name, "music")
    }

    @Test fun test_what_cannot_be_added() {
        libraries.add(str(folder("other")))
        for (bad in listOf("", "   ", str(root / "nope"))) {
            assertRaisesRegex<libraries.FolderError>("not a folder") {
                libraries.add(bad)
            }
        }
        assertRaisesRegex<libraries.FolderError>("already") {
            libraries.add(str(root / "other"))
        }
        for (inside in listOf(folder("other", "sub"), root)) {
            assertRaisesRegex<libraries.FolderError>("overlaps") {
                libraries.add(str(inside))
            }
        }
        assertRaisesRegex<libraries.FolderError>("unknown folder") {
            libraries.remove("nope")
        }
    }

    @Test fun test_the_first_folder_takes_the_place_of_a_default_that_is_not_there() {
        music.rmdir()
        val root = libraries.add(str(folder("mine")))
        assertEqual(Pair(root.name, libraries.roots().map { r -> r.path }), Pair("", listOf(this.root / "mine")))
    }

    @Test fun test_a_missing_default_with_tracks_stays_the_main_folder() {
        track("a.flac")
        music.rmdir()
        assertEqual(libraries.add(str(folder("mine"))).name, "mine")
        assertEqual(libraries.roots().map { r -> r.path }, listOf(music, root / "mine"))
    }

    @Test fun test_the_tracks_of_a_folder_are_counted_by_its_exact_name() {
        libraries._save(listOf(libraries.Root("", music, "m"), libraries.Root("a_b", folder("x"), "x")))
        track("@a_b/1.flac")
        track("@axb/2.flac")
        track("3.flac")
        assertEqual(libraries.status().map { f -> Pair(f["name"], f["tracks"]) }, listOf(Pair("", 1), Pair("a_b", 1)))
    }

    @Test fun test_browsing_a_folder_that_cannot_be_listed_is_said() {
        for (name in listOf(".hidden", "@eaDir", "B", "a")) {
            folder("music", name)
        }
        val got = libraries.browse(str(music))
        assertEqual(Pair(got["folders"], got["parent"]), Pair(listOf("a", "B"), str(root)))
        patch(Path::class, "iterdir", sideEffect = PermissionError(strerror = "not allowed")) { assertRaisesRegex<libraries.FolderError>("not allowed") {
            libraries.browse(str(music))
        } }
    }
}
