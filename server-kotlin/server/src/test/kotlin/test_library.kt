/** End-to-end library: scan a generated music folder with ffmpeg, then query the HTTP API. */
package test_library

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun _tone(path: Path, seconds: Int = 2, tags: Dict? = null, cover: Path? = null) {
    val args = mutableListOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=$seconds")
    if (cover != null) {
        args += listOf("-i", str(cover), "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic")
    }
    for ((k, v) in (tags ?: dictOf()).entries) {
        args += listOf("-metadata", "${s(k)}=${s(v)}")
    }
    subprocess.run((args + listOf(str(path))), check = true)
}


class LibraryTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: List<Any?> = listOf()
        lateinit var changes: Dict
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val music = root / "music"
            saved = listOf(config.MUSIC_DIR, config.ART_DIR, config.SCAN_WORKERS, config.MUSIC_DIR_DISPLAY)
            config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.SCAN_WORKERS = 4; config.MUSIC_DIR_DISPLAY = str(music)
            config.ART_DIR.mkdir()
            database.connect(root / "library.db")

            // Tagged FLAC album with embedded art
            val cover = root / "cover.jpg"
            subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=c=orange:s=200x200", "-frames:v", "1", str(cover)), check = true)
            val a = music / "Boards of Canada - Hi Scores"
            a.mkdir(parents = true)
            for (n in listOf(1, 2)) {
                _tone(a / "0$n.flac", tags = dictOf("title" to "Song $n", "artist" to "Boards of Canada", "album" to "Hi Scores", "track" to n, "date" to "1996"), cover = cover)
            }

            // Untagged WAV rip with a cue sheet and an "Artist - Album.jpg" image
            val b = music / "Ken Ishii - Mix-Up, Volume 3"
            b.mkdir()
            _tone(b / "01 - Ken Ishii - Kala.wav")
            (b / "Mix-Up, Volume 3.cue").writeText(
                "PERFORMER \"Ken Ishii\"\nTITLE \"Mix-Up, Volume 3\"\nFILE \"01 - Ken Ishii - Kala.wav\" WAVE\n  TRACK 01 AUDIO\n    TITLE \"Kala\"\n",
            )
            shutil.copy(cover, b / "Ken Ishii - Mix-Up, Volume 3.jpg")

            // Two disc folders, one album
            for (d in listOf(1, 2)) {
                val c = music / "Aphex Twin - Drukqs" / "CD$d"
                c.mkdir(parents = true)
                _tone(c / "01.flac", tags = dictOf("title" to "Disc $d opener", "artist" to "Aphex Twin", "album" to "Drukqs", "track" to 1))
            }

            // Synology housekeeping folder: must be skipped
            (music / "@eaDir").mkdir()
            _tone(music / "@eaDir" / "junk.flac")

            changes = scanner.scan(music)
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            config.MUSIC_DIR = saved[0] as Path; config.ART_DIR = saved[1] as Path; config.SCAN_WORKERS = saved[2] as Int; config.MUSIC_DIR_DISPLAY = saved[3] as String
            tmp.cleanup()
        }
    }

    fun get(path: Any?, headers: Dict? = null): Triple<Int, Dict, ByteArray> {
        val req = urllib.request.Request(base + path, headers = headers ?: dictOf())
        return with_(urllib.request.urlopen(req)) { r ->
            Triple(r.status, dictOf().apply { for ((k, v) in r.headers.items()) put(k, v) }, r.read())
        }!!
    }

    fun albums(): Map<Any?, Any?> {
        return items(json.loads(this.get("/api/albums").third)).associateBy { a -> a["title"] }
    }

    @Test fun test_scan_counts() {
        assertEqual(changes["files"], 5)  // @eaDir skipped
        assertEqual(changes["albums"], 3)
    }

    @Test fun test_albums() {
        val albums = this.albums()
        assertEqual(albums.keys, mutableSetOf("Hi Scores", "Mix-Up, Volume 3", "Drukqs"))
        val hi = albums["Hi Scores"]
        assertEqual(listOf(hi["artist"], hi["year"], hi["track_count"], hi["format"]), listOf("Boards of Canada", 1996, 2, "FLAC 16/44.1"))
        assertTrue(hi["art_hash"])
        assertTrue(albums["Mix-Up, Volume 3"]["art_hash"])  // folder image with any name
        assertEqual(albums["Drukqs"]["track_count"], 2)
    }

    @Test fun test_album_detail_and_discs() {
        val drukqs = json.loads(get("/api/albums/${s(albums()["Drukqs"]["id"])}").third) as Dict
        assertEqual(drukqs["tracks"].map { t -> Pair(t["disc_no"], t["title"]) }, listOf(Pair(1, "Disc 1 opener"), Pair(2, "Disc 2 opener")))
        val mixup = json.loads(get("/api/albums/${s(albums()["Mix-Up, Volume 3"]["id"])}").third) as Dict
        assertEqual(mixup["path"], "${s(config.MUSIC_DIR)}/Ken Ishii - Mix-Up, Volume 3")  // full folder path for the UI
        assertEqual(drukqs["path"], "${s(config.MUSIC_DIR)}/Aphex Twin - Drukqs")  // disc folders: the album folder
        val kala = mixup.list<Any?>("tracks")[0]
        assertEqual(Pair(kala["title"], kala["track_no"]), Pair("Kala", 1))
    }

    @Test fun test_display_path_uses_the_host_path() {
        val saved = config.MUSIC_DIR_DISPLAY
        try {
            config.MUSIC_DIR_DISPLAY = "/volume1/music/"
            assertEqual(database.displayPath("Artist - Album"), "/volume1/music/Artist - Album")
            assertEqual(database.displayPath("."), "/volume1/music")  // files at the share root
        } finally {
            config.MUSIC_DIR_DISPLAY = saved
        }
        assertIn("folder", json.loads(this.get("/api/albums").third)[0])  // cards and filter use it
    }

    fun search(q: String): Any? {
        return json.loads(get("/api/search?q=${urllib.parse.quote(q)}").third)["tracks"]
    }

    @Test fun test_search_tracks() {
        assertEqual(search("kala").map { t -> t["title"] }, listOf("Kala"))  // cue-sheet title of an untagged WAV
        assertEqual(search("son").map { t -> t["title"] }.toMutableSet(), mutableSetOf("Song 1", "Song 2"))  // prefix match
        assertEqual(search("boards 2").map { t -> t["title"] }, listOf("Song 2"))  // every word must match (artist + title)
        val hit = search("disc 2 opener")[0]
        assertEqual(Pair(hit["album"], hit["disc_no"]), Pair("Drukqs", 2))  // album info for the result row
        assertEqual(search(""), listOf<Any?>())
        assertEqual(search("\"); DROP TABLE tracks; --"), listOf<Any?>())  // quotes and operators are plain words
    }

    @Test fun test_art_is_content_addressed_and_cached() {
        val h = albums()["Hi Scores"]["art_hash"]
        val (status, headers, body) = get("/art/${s(h)}-300.jpg")
        assertEqual(status, 200)
        assertTrue(body.startsWith(b("\u00ff\u00d8")))
        assertIn("immutable", headers["Cache-Control"])
    }

    @Test fun test_media_range_and_dlna_headers() {
        val track = json.loads(get("/api/albums/${s(albums()["Hi Scores"]["id"])}").third)["tracks"][0]
        val (status, headers, body) = get("/media/${s(track["id"])}.flac", dictOf("Range" to "bytes=0-99"))
        assertEqual(Pair(status, len(body)), Pair(206, 100))
        assertEqual(headers["Content-Type"], "audio/flac")
        assertTrue((headers["Content-Range"] as String).startsWith("bytes 0-99/"))
        assertIn("DLNA.ORG_OP=11", headers["contentFeatures.dlna.org"], "seek by time and by bytes")
    }

    @Test fun test_media_time_seek() {
        val track = json.loads(get("/api/albums/${s(albums()["Hi Scores"]["id"])}").third)["tracks"][0]
        val size = int(get("/media/${s(track["id"])}.flac").second["Content-Length"])
        val (status, headers, body) = get("/media/${s(track["id"])}.flac", dictOf("TimeSeekRange.dlna.org" to "npt=1.000-"))
        assertEqual(status, 200)
        val m = re.fullmatch("""npt=([\d.]+)-([\d.*]+)/([\d.*]+) bytes=(\d+)-(\d+)/(\d+)""", headers["TimeSeekRange.dlna.org"] as String)
        assertIsNotNone(m, headers["TimeSeekRange.dlna.org"])
        assertAlmostEqual(float(m.group(1)), 1.0, delta = 0.15)
        val start = int(m.group(4))
        assertEqual(Pair(int(m.group(6)), len(body)), Pair(size, size - start), "the file's own bytes from that frame to the end")
        assertEqual(body.cut(0, 2), b("\u00ff\u00f8"), "a FLAC frame starts there")
    }

    /** A HEAD, a bounded range or the file's tail is not the request that plays from a seek: they leave the hint. */
    @Test fun test_after_a_seek_only_the_open_ended_request_is_corrected() {
        addCleanup { seektime._hints.clear() }
        val tid = json.loads(get("/api/albums/${s(albums()["Hi Scores"]["id"])}").third)["tracks"][0]["id"]
        seektime.hint(long(tid), 1.0)
        for ((method, rng) in listOf(Pair("GET", "bytes=100-199"), Pair("GET", "bytes=-100"), Pair("HEAD", "bytes=100-"))) {
            val req = urllib.request.Request("$base/media/${s(tid)}.flac", headers = dictOf("Range" to rng), method = method)
            with_(urllib.request.urlopen(req)) { r ->
                val body = r.read()
                assertEqual(r.status, 206, rng)
                if (method == "GET") {
                    assertEqual(len(body), int(r.headers["Content-Length"]), rng)
                    assertEqual(len(body), 100, rng)
                }
            }
        }
        assertEqual(seektime.takeHint(long(tid)), 1.0, "still there")
        seektime.hint(long(tid), 1.0)
        get("/media/${s(tid)}.flac", dictOf("Range" to "bytes=100-"))
        assertIsNone(seektime.takeHint(long(tid)), "the open-ended request after the seek took it")
    }

    @Test fun test_home_screen_app_manifest_and_icons() {
        var (status, headers, body) = get("/static/manifest.webmanifest")
        assertEqual(Pair(status, (headers["Content-Type"] as String).split(";")[0]), Pair(200, "application/manifest+json"))
        val manifest = json.loads(body) as Dict
        assertEqual(Pair(manifest["display"], manifest["start_url"]), Pair("standalone", "/#library"))
        for (icon in manifest["icons"]) {
            assertEqual(get(icon["src"]).first, 200, icon["src"])
        }
        val (status_, headers_, body_) = get("/static/icons/icon-180.png"); status = status_; headers = headers_; body = body_  // the Home Screen icon on an iPad or iPhone
        assertEqual(Triple(status, headers["Content-Type"], body.cut(0, 4)), Triple(200, "image/png", b("\u0089PNG")))
    }

    @Test fun test_the_component_lab_is_served() {
        for (path in listOf("/static/lab/", "/static/lab", "/static/lab/index.html", "/static/lab/volume.html")) {
            val (status, headers, body) = get(path)
            assertEqual(Pair(status, (headers["Content-Type"] as String).split(";")[0]), Pair(200, "text/html"), path)
        }
    }

    @Test fun test_not_found_and_traversal() {
        for (path in listOf("/api/albums/999999", "/media/999999.flac", "/static/../server/config.py", "/static/%2e%2e/server.py", "/art/../library.db")) {
            val ctx = assertRaises<urllib.error.HTTPError> {
                get(path)
            }
            assertEqual(ctx.code, 404, path)
        }
    }

    @Test fun test_ui_served() {
        val (status, _, body) = get("/")
        assertEqual(status, 200)
        assertIn(b("wax-player"), body)
    }

    @Test fun test_rescan_is_incremental() {
        val changes = scanner.scan(config.MUSIC_DIR)
        assertEqual(Triple(changes["probed"], changes["art_updated"], changes["albums"]), Triple(0, 0, 3))
        assertEqual(database.searchTracks("kala").map { t -> t["title"] }, listOf("Kala"))  // index kept without a rebuild
    }

    fun post(path: Any?, body: ByteArray = b("{}"), contentType: String? = "application/json"): Any? {
        val headers = if (!contentType.isNullOrEmpty()) dictOf("Content-Type" to contentType) else dictOf()
        val req = urllib.request.Request(base + path, data = body, method = "POST", headers = headers)
        return try {
            with_(urllib.request.urlopen(req)) { r ->
                r.status
            }
        } catch (e: urllib.error.HTTPError) {
            e.code
        }
    }

    @Test fun test_posts_must_be_json() {
        // a cross-site form or text/plain POST (no CORS preflight) is refused before it does anything
        patch(scanner, "requestScan") { scan ->
            assertEqual(post("/api/scan", b("x=1"), "application/x-www-form-urlencoded"), 415)
            assertEqual(post("/api/scan", b("{}"), "text/plain"), 415)
            assertEqual(post("/api/scan", b(""), null), 415)
            scan.assertNotCalled()
            assertEqual(post("/api/scan"), 202)
            scan.assertCalledOnce()
        }
    }

    @Test fun test_route_error_answers_500() {
        var ctx: urllib.error.HTTPError? = null
        patch(database, "counts", sideEffect = RuntimeError("boom")) {
            ctx = assertRaises<urllib.error.HTTPError> {
                get("/api/status")
            }
        }
        assertEqual(ctx!!.code, 500)
        assertIn("boom", json.loads(ctx!!.read())["error"])
        assertEqual(get("/api/status").first, 200)  // the server is still fine
    }

    @Test fun test_head_sends_no_body() {
        val req = urllib.request.Request(base + "/api/albums", method = "HEAD")
        with_(urllib.request.urlopen(req)) { r ->
            assertEqual(Pair(r.status, r.read()), Pair(200, b("")))
            assertGreater(int(r.headers["Content-Length"]), 0)
        }
    }
}
