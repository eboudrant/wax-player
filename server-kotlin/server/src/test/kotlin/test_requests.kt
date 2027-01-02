/** The HTTP handler itself (server/handler.py): bodies that cannot be read, answers cut short, files sent once, and every route of the
 * page with a good and a bad request. No ffmpeg, no device. */
package test_requests

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import server.handler.MAX_BODY_BYTES
import testing.*

class RequestsTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var saved: () -> Unit
        lateinit var httpd: http.server.ThreadingHTTPServer
        @BeforeClass @JvmStatic fun setUpClass() {
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val (dataDir, musicDir, display) = Triple(config.DATA_DIR, config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY); val (online, settings, polls) = Triple(config.METADATA_ONLINE, renderers.SETTINGS_FILE, player.POLL_ZONES)
            saved = {
                config.DATA_DIR = dataDir; config.MUSIC_DIR = musicDir; config.MUSIC_DIR_DISPLAY = display; config.METADATA_ONLINE = online
                renderers.SETTINGS_FILE = settings; player.POLL_ZONES = polls
            }
            config.DATA_DIR = root; config.MUSIC_DIR = root / "music"; config.MUSIC_DIR_DISPLAY = str(root / "music"); config.METADATA_ONLINE = false
            renderers.SETTINGS_FILE = root / "settings.json"; player.POLL_ZONES = false
            database.connect(root / "library.db", root / "user.db")
            val c = database.conn()
            c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 2)")
            (config.MUSIC_DIR / "A").mkdir(parents = true)
            for (n in listOf(1, 2)) {
                (config.MUSIC_DIR / "A/0$n.flac").writeBytes(b("x".repeat(600_000)))
                c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                          " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
            }
            c.commit()
            database.rebuildSearchIndex()
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            httpd.serverClose()
            player._zonesLock.hold {
                player._zones.clear()
            }
            saved()
            tmp.cleanup()
        }
    }

    /** (status, headers, body): a dict, or bytes when it is not JSON. */
    fun ask(method: String, path: String, vararg headers: Pair<String, Any?>) = ask(method, path, null, *headers)

    fun ask(method: String, path: String, body: Any?, vararg headers: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, Any?> {
        var body = body; val headers = dictOf(*headers)
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        if (body is Map<*, *>) {
            body = json.dumps(body).encode()
        }
        if (method == "POST") {
            headers.getOrPut("Content-Type") { "application/json" }
        }
        c.request(method, path, body, headers.entries.associate { (k, v) -> k.replace("_", "-") to v })
        val r = c.getresponse()
        var data: Any? = r.read()
        c.close()
        if (r.headers.get("Content-Type", "").startsWith("application/json") && r.headers["Content-Encoding"].isNullOrEmpty() && truthy(data)) {
            data = json.loads(data as ByteArray)
        }
        return Triple(r.status, r.headers, data)
    }

    // ── bodies ──

    /** Left open, the next change of anybody kept it: the album's tags were gone. */
    @Test fun test_a_change_that_failed_half_way_is_taken_back() {
        userdata.setAlbumTags(1, listOf("jazz"))
        patch(userdata, "changed", sideEffect = ValueError("no")) {
            assertEqual(ask("POST", "/api/albums/1/tags", dictOf("tags" to mutableListOf("soul"))).first, 400)
        }
        assertFalse(database.conn().inTransaction)
        database.conn().commit()  // the next change
        assertEqual(userdata.allTags().map { t -> t["tag"] }, listOf("jazz"))
        userdata.setAlbumTags(1, listOf<Any?>())
    }

    @Test fun test_only_what_failed_is_taken_back() {
        database.lock().hold {
            database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES ('x', 'before', 1)")
        }
        assertRaises<ValueError> { database.lock().hold {  // somebody else's work, not yet kept, is not theirs to undo
            throw ValueError()
        } }
        assertTrue(database.conn().inTransaction)
        database.conn().rollback()
    }

    @Test fun test_half_a_character_is_left_out() {
        assertEqual(ask("POST", "/api/albums/1/tags", b("{\u0022tags\u0022: [\u0022so\u005cud800ul\u0022, \u0022\u005cud800\u0022]}")).first, 200)
        assertEqual(userdata.allTags().map { t -> t["tag"] }, listOf("soul"))
        assertEqual(browser._cleanName("Pho\ud800ne"), "Phone")
        userdata.setAlbumTags(1, listOf<Any?>())
    }

    /** Taken as empty, it emptied the album's tags. */
    @Test fun test_a_body_cut_short_changes_nothing() {
        userdata.setAlbumTags(1, listOf("jazz"))
        for ((body, status) in listOf(Pair(b("{\u0022tags\u0022: [\u0022ja"), 400), Pair(b("[]"), 400), Pair(b("{}"), 400), Pair(b("{\u0022tags\u0022: \u0022x\u0022}"), 400), Pair(b(" ".repeat(MAX_BODY_BYTES + 1)), 413))) {
            subTest("body" to body.cut(0, 20)) {
                assertEqual(ask("POST", "/api/albums/1/tags", body).first, status)
            }
        }
        assertEqual(userdata.allTags().map { t -> t["tag"] }, listOf("jazz"))
        assertEqual(ask("POST", "/api/albums/1/tags", dictOf("tags" to mutableListOf<Any?>())).first, 200)
        assertEqual(userdata.allTags(), listOf<Any?>())
    }

    /** Play all on some 11,000 liked tracks was refused. */
    @Test fun test_a_long_list_to_play() {
        val body = b("{\u0022track_ids\u0022: []}") + b(" ".repeat(MAX_BODY_BYTES))
        for (path in listOf("/api/player/play", "/api/player/queue/add")) {
            assertEqual(ask("POST", path, body).first, 409, "read: it has nothing to play")
        }
        val s = socket.createConnection(httpd.serverAddress, timeout = 10)
        addCleanup { s.close() }
        s.sendall(b("POST /api/player/play HTTP/1.0\u000d\u000aContent-Type: application/json\u000d\u000aContent-Length: 1048577\u000d\u000a\u000d\u000a"))
        assertIn(b(" 413 "), s.recv(100), "answered before it is read")
    }

    @Test fun test_a_bad_length() {
        val s = socket.createConnection(httpd.serverAddress, timeout = 10)
        addCleanup { s.close() }
        s.sendall(b("POST /api/scan HTTP/1.0\u000d\u000aContent-Type: application/json\u000d\u000aContent-Length: ten\u000d\u000a\u000d\u000a"))
        assertIn(b(" 400 "), s.recv(100))
    }

    fun raw(text: ByteArray): ByteArray {
        with_(socket.createConnection(httpd.serverAddress, timeout = 10)) { s ->
            s.sendall(text)
            var got = b("")
            while (true) {
                val part = s.recv(65536)
                if (part.isEmpty()) break
                got += part
            }
            return got
        }!!
    }

    @Test fun test_what_players_ask_goes_on_as_before() {
        for ((text, status) in listOf(
            Pair(b("GET /media/1.flac HTTP/1.0\r\n\r\n"), b(" 200 ")),
            Pair(b("GET /media/1.flac HTTP/1.0\nRange: bytes=0-9\n\n"), b(" 206 ")),  // an old one that ends its lines so
            Pair(b("GET /media/1.flac HTTP/1.1\r\nHost: 192.168.1.9:8780\r\nRange: bytes=0-\r\nIcy-MetaData: 1\r\ntransferMode.dlna.org: Streaming\r\n" +
                   "getcontentFeatures.dlna.org: 1\r\nTimeSeekRange.dlna.org: \r\n" +
                   "User-Agent: Player/1.0 (a; b) UPnP/1.0\r\nX-Empty:\r\nConnection: close\r\n\r\n"), b(" 206 ")),
            Pair(b("HEAD /media/1.flac HTTP/1.1\r\nHost: x\r\nAccept: */*\r\n\r\n"), b(" 200 ")),
        )) {
            subTest("text" to text) {
                assertIn(status, raw(text).cut(0, 20))
            }
        }
    }

    @Test fun test_one_answer_to_each_change_of_files() {
        for ((path, body) in listOf(Pair("remove", "{}"), Pair("remove/plan", "{}"), Pair("remove/batch", "{}"), Pair("trash/empty", "{}"), Pair("nothing", "{}"),
                                    Pair("remove/batch", "{\"items\": [{}]}"), Pair("remove/batch/plan", "{\"items\": [{\"album_id\": 1}]}"))) {
            subTest("path" to path, "body" to body) {
                val head = "POST /api/library/$path HTTP/1.0\r\nContent-Type: application/json\r\nContent-Length: ${len(body)}\r\n\r\n"
                val said = raw(head.encode() + b(body))
                assertEqual(said.count(b("HTTP/1.0 ")), 1, said)
                assertRegex(said.decode("latin-1"), """^HTTP/1.0 4\d\d """)
            }
        }
    }

    @Test fun test_a_number_that_is_too_large() {
        for (path in listOf("/api/albums/99999999999999999999", "/api/albums/99999999999999999999/details", "/media/999999999999999999.flac")) {
            assertEqual(ask("GET", path).first, 404, path)
        }
        assertEqual(ask("POST", "/api/albums/99999999999999999999/tags", dictOf("tags" to listOf("x"))).first, 404)
    }

    // ── answers ──

    /** The error was written after the music, and played as such. */
    @Test fun test_a_share_that_goes_away_while_a_track_is_sent() {
        val real = original(File::class, "read")
        fun share(f: File, n: Int): ByteArray {  // the file itself, whose bytes are the same: what `open` gives here has to be one
            if (f.name.endsWith(".flac") && f.tell() != 0L) {
                throw OSError(5, "Input/output error")
            }
            return real(f, n) as ByteArray
        }

        var got = b("")
        patch(File::class, "read", ::share) {
            val s = socket.createConnection(httpd.serverAddress, timeout = 10)
            addCleanup { s.close() }
            s.sendall(b("GET /media/1.flac HTTP/1.0\u000d\u000a\u000d\u000a"))
            while (true) {
                val part = s.recv(65536)
                if (part.isEmpty()) break
                got += part
            }
        }
        val body = got.partition(b("\u000d\u000a\u000d\u000a")).third
        assertTrue(body)
        assertEqual(body.strip(b("x")), b(""), "music, and nothing else")
    }

    @Test fun test_an_error_before_the_answer_is_still_said() {
        patch(Path::class, "stat", sideEffect = OSError(5, "Input/output error")) {
            assertIn(ask("HEAD", "/media/1.flac").first, Pair(404, 500))
            assertIn(ask("GET", "/media/1.flac").first, Pair(404, 500))
        }
    }

    @Test fun test_the_files_of_the_page_are_sent_once() {
        var (status, h, body) = ask("GET", "/static/js/settings.js", "Accept_Encoding" to "gzip")
        val plain = (config.STATIC_DIR / "js" / "settings.js").readBytes()
        assertEqual(Triple(status, h["Content-Encoding"], h["Cache-Control"]), Triple(200, "gzip", "no-cache"))
        assertEqual(gzip.decompress(body as ByteArray), plain)
        assertLess(len(body), truediv(len(plain), 2))
        val (status_, again_, body_) = ask("GET", "/static/js/settings.js", "Accept_Encoding" to "gzip", "If_None_Match" to h["ETag"]); status = status_; val again = again_; body = body_
        assertEqual(Triple(status, body, again["ETag"]), Triple(304, b(""), h["ETag"]))
        assertEqual(ask("GET", "/static/js/settings.js", "If_None_Match" to "W/\"another\"").third, plain, "another version, and no gzip")
        assertIsNone(ask("GET", "/static/icons/icon-180.png", "Accept_Encoding" to "gzip").second["Content-Encoding"], "a picture is small already")
        assertEqual(ask("HEAD", "/", "Accept_Encoding" to "gzip").let { Pair(it.first, it.third) }, Pair(200, b("")))
    }

    @Test fun test_the_files_of_others_are_kept_by_the_browser() {
        val font = (config.STATIC_DIR / "vendor" / "fonts").glob("*.woff2").first()
        val (_, h, body) = ask("GET", "/static/vendor/fonts/${font.name}", "Accept_Encoding" to "gzip")
        assertEqual(Triple(h["Content-Type"], h["Content-Encoding"], body), Triple("font/woff2", null, font.readBytes()))
        assertIn("immutable", h["Cache-Control"], "their names say their version")
        assertIn("immutable", ask("GET", "/static/vendor/fonts/${font.name}", "If_None_Match" to h["ETag"]).second["Cache-Control"])
        assertEqual(ask("GET", "/static/wax-design/fonts.css").second["Cache-Control"], "no-cache", "ours: a new one is seen at once")
    }

    @Test fun test_the_files_of_the_page_are_kept_until_they_change() {
        var (_, h, body) = ask("GET", "/")
        assertEqual(Pair(h["Content-Type"], h["Cache-Control"]), Pair("text/html", "no-cache"), "the page is asked for at every visit")
        assertEqual(ask("GET", "/", "If_None_Match" to h["ETag"]).let { Pair(it.first, it.third) }, Pair(304, b("")))
        val ours = re.findall("""(?:src|href)="(/static/(?!vendor/)[^"]+\.(?:js|css)[^"]*)"""", (body as ByteArray).decode())
        assertGreater(len(ours), 50)
        for (address in ours) {
            assertRegex(address, """\?v=[0-9a-f]{12}$""")
        }
        val (_, h_, body_) = ask("GET", ours.last(), "Accept_Encoding" to "gzip"); h = h_; body = body_
        assertIn("immutable", h["Cache-Control"])
        assertEqual(gzip.decompress(body as ByteArray), (config.STATIC_DIR / ours.last().cut(8).split("?")[0]).readBytes())
        for (other in listOf("", "?v=", "?v=000000000000")) {
            assertEqual(ask("GET", ours.last().split("?")[0] + other).second["Cache-Control"], "no-cache", other)
        }
    }

    @Test fun test_a_file_of_the_page_that_changed_has_another_address() {
        var one: Any? = null; var status = 0; var three: Any? = null
        lateinit var old: Triple<Int, http.client.HTTPMessage, Any?>
        with_(tempfile.TemporaryDirectory()) { d -> patch(config, "VERSION", "dev") { patch(config, "STATIC_DIR", Path(d)) {  // a release looks once
            (Path(d) / "index.html").writeText("<script src=\"/static/a.js\"></script><script src=\"/static/gone.js\"></script>")
            (Path(d) / "a.js").writeText("// one\n")
            val (_, h_, one_) = ask("GET", "/"); val h = h_; one = one_
            (Path(d) / "a.js").writeText("// three\n")
            val (status_, _, three_) = ask("GET", "/", "If_None_Match" to h["ETag"]); status = status_; three = three_
            old = ask("GET", (one as ByteArray).decode().split("\"")[1])
        } } }
        assertEqual(status, 200)
        assertNotEqual(one, three)
        assertIn(b("\u0022/static/gone.js\u0022"), three)
        assertEqual(Pair(old.second["Cache-Control"], old.third), Pair("no-cache", b("// three\u000a")), "the page of before gets what there is, and does not keep it")
    }

    /** Also when somebody comes while the page is made. */
    @Test fun test_a_release_looks_at_its_files_once() {
        with_(
            tempfile.TemporaryDirectory()) { d -> patch(
            config, "STATIC_DIR", Path(d)) { patch(
            config, "VERSION", "1.2.3") { patch(
            pagefiles, "_made", mutableMapOf<Path, String>()) { patch(
            pagefiles, "_known", mutableMapOf<Path, Any?>()) {
            (Path(d) / "index.html").writeText("<script src=\"/static/a.js\"></script>")
            (Path(d) / "a.js").writeText("// one\n")
            val begun = threading.Event(); val goOn = threading.Event(); val real = original(pagefiles, "version"); val looks = mutableListOf<Any?>()

            fun slowly(path: Path): Any? {
                looks.add(path)
                begun.set()
                goOn.wait(5)
                return real(path)
            }

            lateinit var first: Triple<Int, http.client.HTTPMessage, Any?>; lateinit var again: Triple<Int, http.client.HTTPMessage, Any?>; lateinit var same: Triple<Int, http.client.HTTPMessage, Any?>
            patch(pagefiles, "version", ::slowly) {
                pagefiles.start()
                assertTrue(begun.wait(5))
                threading.Timer(0.2, { goOn.set() }).start()
                first = ask("GET", "/")
                patch(Path::class, "readText", sideEffect = AssertionError("read again")) {
                    again = ask("GET", "/")
                    same = ask("GET", "/", "If_None_Match" to first.second["ETag"])
                }
            }
            assertEqual(len(looks), 1)
            assertEqual((first.third as ByteArray).decode(), "<script src=\"/static/a.js?v=${pagefiles.content(b("// one\n"))}\"></script>")
            assertEqual(Triple(again.first, again.third, again.second["ETag"]), Triple(200, first.third, first.second["ETag"]))
            assertEqual(same.first, 304)
            val address = (first.third as ByteArray).decode().split("\"")[1]
            assertIn("immutable", ask("GET", address).second["Cache-Control"])
            (Path(d) / "a.js").writeText("// three\n")  // changed under it, before the start that belongs to it
            val (_, h, body) = ask("GET", address)
            assertEqual(Pair(h["Cache-Control"], body), Pair("no-cache", b("// three\u000a")))
        } } } } }
    }

    @Test fun test_a_file_that_changes_while_it_is_sent_is_not_kept() {
        lateinit var h: http.client.HTTPMessage; var body: Any? = null
        with_(tempfile.TemporaryDirectory()) { d -> patch(config, "STATIC_DIR", Path(d)) {
            val f = Path(d).resolve() / "a.js"
            f.writeText("// one\n")
            val v = pagefiles.version(f); val real = original(Path::class, "readBytes")

            fun writtenAgain(path: Path): Any? {
                if (path == f) {
                    f.writeText("// three\n")
                }
                return real(path)
            }

            patch(Path::class, "readBytes", ::writtenAgain) {
                val (_, h_, body_) = ask("GET", "/static/a.js?v=$v"); h = h_; body = body_
            }
        } }
        assertEqual(Pair(h["Cache-Control"], body), Pair("no-cache", b("// three\u000a")))
    }

    /** An older page that is compressed at the same time does not go out under the newer one's name. */
    @Test fun test_two_pages_at_once_each_with_its_own_name() {
        val old = Pair("W/\"old\"", gzip.compress(b("<html>" + "old ".repeat(1000))))

        class Kept : LinkedHashMap<String, Pair<String, ByteArray>>() {
            override fun put(key: String, value: Pair<String, ByteArray>): Pair<String, ByteArray>? {
                super.put(key, value)
                return super.put(key, old)
            }
        }

        val (_, h, body) = patch(handler, "_packed", Kept()) {
            ask("GET", "/", "Accept_Encoding" to "gzip")
        }
        assertEqual(h["ETag"], "W/\"${pagefiles.content(gzip.decompress(body as ByteArray))}\"")
    }

    @Test fun test_a_file_that_changed_is_sent_again() {
        var status = 0; var body: Any? = null
        with_(tempfile.TemporaryDirectory()) { d -> patch(config, "STATIC_DIR", Path(d)) {
            val f = Path(d) / "a.js"
            f.writeText("// one\n".repeat(500))
            val first = ask("GET", "/static/a.js", "Accept_Encoding" to "gzip")
            f.writeText("// three\n".repeat(500))
            val (status_, _, body_) = ask("GET", "/static/a.js", "Accept_Encoding" to "gzip", "If_None_Match" to first.second["ETag"]); status = status_; body = body_
        } }
        assertEqual(Pair(status, gzip.decompress(body as ByteArray)), Pair(200, b("// three\n".repeat(500))))
    }

    @Test fun test_a_long_answer_is_compressed_when_asked() {
        val many = (0 until 200).map { n -> dictOf("id" to n, "title" to "Album") }
        patch(database, "listAlbums", { many }) {
            val (_, h, body) = ask("GET", "/api/albums", "Accept_Encoding" to "gzip")
            assertEqual(h["Content-Encoding"], "gzip")
            assertEqual(json.loads(gzip.decompress(body as ByteArray)), many.map { a -> dictOf(*a.pairs, "arriving" to false) })
            assertEqual(len(ask("GET", "/api/albums").third), 200)
        }
        assertIsNone(ask("GET", "/api/status", "Accept_Encoding" to "gzip").second["Content-Encoding"], "a short one is not")
    }

    // ── every route: a good request, a bad one ──

    @Test fun test_what_the_page_reads() {
        for (path in listOf(
            "/", "/api/status", "/api/albums/1", "/api/albums/1/details", "/api/albums/1/covers?source=files", "/api/albums/1/covers?source=apple",
            "/api/renderers", "/api/player", "/api/player/queue", "/api/setup", "/api/history", "/api/history?before=3&limit=x", "/api/history/usage",
            "/api/libraries", "/api/fs", "/api/tags", "/api/labels", "/api/liked/tracks", "/api/library/duplicates", "/api/library/trash",
            "/api/library/moved", "/api/sets/suggestions",
            "/api/discogs", "/api/update", "/api/update/notes", "/api/backup", "/api/stats", "/api/stats?days=7", "/api/stats/library",
            "/api/stats/listening?days=30&tz=-120", "/api/search?q=song", "/api/tracks?sort=title&offset=1", "/calibration/clicks.wav",
        )) {
            subTest("path" to path) {
                assertEqual(ask("GET", path).first, 200)
            }
        }
    }

    @Test fun test_what_is_not_there() {
        for ((path, status) in dictOf(
            "/nothing" to 404, "/api/albums/99" to 404, "/api/albums/99/details" to 404, "/api/albums/99/covers" to 404,
            "/api/tracks/99/waveform" to 404, "/api/tracks/99/meters" to 404, "/api/fs?path=/no/such/folder" to 400, "/api/covers/image?u=http://10.0.0.1/a.jpg" to 404,
            "/api/sets/draft?albums=98,99" to 404, "/api/backup/download/nothing.zip" to 404, "/api/player/art" to 404, "/media/99.flac" to 404,
        )) {
            subTest("path" to path) {
                assertEqual(ask("GET", path).first, status)
            }
        }
        assertEqual(ask("GET", "/api/calibration?token=x").first, 404)
    }

    @Test fun test_what_the_page_changes() {
        patch(scanner, "requestScan") { patch(renderers, "requestSearch") {
            for ((path, body) in dictOf(
                "/api/like" to dictOf("kind" to "track", "id" to 1, "liked" to true), "/api/history/limit" to dictOf("mb" to 10), "/api/settings/scan_check" to dictOf("minutes" to 5),
                "/api/settings/theme" to dictOf("theme" to "black-hifi"), "/api/settings/queue_mode" to dictOf("mode" to "device"), "/api/setup/finish" to dictOf("metadata_online" to false),
                "/api/renderers/max_volume" to dictOf("udn" to "uuid:x", "max_volume" to 40), "/api/renderers/levelling" to dictOf("udn" to "uuid:x", "on" to false),
                "/api/renderers/meters" to dictOf("udn" to "uuid:x", "delay_ms" to 10), "/api/browser/bye" to dictOf("client" to "nobody-here"),
                "/api/player/incognito" to dictOf("on" to false), "/api/player/repeat" to dictOf("mode" to "all"), "/api/player/shuffle" to dictOf("on" to true),
                "/api/player/queue/add" to dictOf("track_ids" to mutableListOf(1, 2)), "/api/player/queue/move" to dictOf("pos" to 0, "to" to 1), "/api/player/queue/remove" to dictOf("pos" to 0),
                "/api/player/queue/clear" to dictOf(), "/api/settings/small_stream" to dictOf("on" to false),
            )) {
                subTest("path" to path) {
                    val (status, _, answer) = ask("POST", path, body)
                    assertEqual(status, 200, answer)
                }
            }
            assertEqual(ask("POST", "/api/renderers/search").first, 202)
        } }
    }

    @Test fun test_what_is_refused() {
        for ((path, body, status) in listOf(
            Triple("/api/nothing", dictOf(), 404), Triple("/api/like", dictOf("kind" to "track", "id" to 99, "liked" to true), 404), Triple("/api/like", dictOf("kind" to "song", "id" to 1), 400),
            Triple("/api/albums/99/tags", dictOf("tags" to mutableListOf<Any?>()), 404), Triple("/api/albums/99/details", dictOf(), 404), Triple("/api/albums/99/cover", dictOf("digest" to "x"), 404),
            Triple("/api/albums/1/cover", dictOf(), 400), Triple("/api/albums/99/info/refresh", dictOf(), 404), Triple("/api/history/limit", dictOf("mb" to 3), 400),
            Triple("/api/settings/scan_check", dictOf("minutes" to 7), 400), Triple("/api/settings/small_stream", dictOf("on" to "yes"), 400),
            Triple("/api/settings/theme", dictOf("theme" to "no"), 400), Triple("/api/settings/queue_mode", dictOf("mode" to "no"), 400),
            Triple("/api/libraries/add", dictOf("path" to "/no/such/folder"), 400), Triple("/api/libraries/remove", dictOf("name" to "no"), 400),
            Triple("/api/renderers/select", dictOf("udn" to "uuid:no"), 409), Triple("/api/renderers/max_volume", dictOf("udn" to "uuid:x", "max_volume" to 0), 400),
            Triple("/api/renderers/max_volume", dictOf(), 400), Triple("/api/renderers/meters", dictOf("udn" to "browser:someone-else", "delay_ms" to 1), 403),
            Triple("/api/renderers/levelling", dictOf("udn" to "browser:someone-else", "on" to true), 403), Triple("/api/browser/sync", dictOf("client" to "x"), 400),
            Triple("/api/history/99/play", dictOf(), 409), Triple("/api/player/nothing", dictOf(), 400), Triple("/api/player/play", dictOf("track_ids" to mutableListOf<Any?>()), 409),
            Triple("/api/player/play", dictOf("album_id" to "x"), 400), Triple("/api/player/seek", dictOf("position" to 3), 409), Triple("/api/player/queue/jump", dictOf("pos" to 99), 409),
            Triple("/api/calibration/start", dictOf(), 409), Triple("/api/calibration/tap", dictOf("token" to "x", "at" to 1), 400), Triple("/api/update/nothing", dictOf(), 404),
            Triple("/api/backup/nothing", dictOf(), 404), Triple("/api/discogs/nothing", dictOf(), 404), Triple("/api/library/remove", dictOf("album_id" to "x"), 400),
        )) {
            subTest("path" to path, "body" to body) {
                val (got, _, answer) = ask("POST", path, body)
                assertEqual(got, status, answer)
                assertTrue(answer["error"])
            }
        }
    }
}
