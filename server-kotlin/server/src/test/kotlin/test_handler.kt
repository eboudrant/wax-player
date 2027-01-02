/** The routes of server/handler.py, on a port of 127.0.0.1: what each one passes on, and what is answered when that part says no. */
package test_handler

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.device
import server.handler.Server
import server.upnp.device.Device
import server.upnp.device.UpnpError
import test_podcastfeed.answered
import testing.*

val AWAY = dictOf("X_Forwarded_For" to "8.8.8.8")
val PNG = b("\u0089PNG\u000d\u000a\u001a\u000a") + ByteArray(20)


/** `ask(...)[::2]`: the status and the body. */
val Triple<Int, http.client.HTTPMessage, ByteArray>.short get() = Pair(first, third)


open class Base : TestCase() {
    lateinit var root: Path
    lateinit var said: Mock
    lateinit var failed: Mock
    lateinit var httpd: Server

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        patch(config, "DATA_DIR", root)
        patch(config, "MUSIC_DIR", root)
        patch(renderers, "SETTINGS_FILE", root / "settings.json")
        patch(player, "POLL_ZONES", false)
        database.connect(root / "library.db", root / "user.db")
        said = patch(builtins, "print")
        failed = patch(Server::class, "handleError")
        httpd = Server(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever(0.05) }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
    }

    /** For as long as the test runs. */
    fun <T> patch(what: Any, name: String, new: T, vararg none: ByName): T {
        val p = patcher(what, name, new)
        val made = p.start()
        addCleanup { p.stop() }
        return made
    }

    /** The same with a [Mock]. `none`: a block behind it means the other `patch`, which ends with the block. */
    fun patch(what: Any, name: String, vararg byName: ByName, returnValue: Any? = NOT_GIVEN, none: Unit = Unit): Mock {
        val p = mockPatcher(what, name, returnValue, null, null)
        val made = p.start()
        addCleanup { p.stop() }
        return made
    }

    /** Without a body: else the first header would be taken for it. */
    fun ask(method: String, path: String, vararg headers: Pair<String, Any?>) = ask(method, path, null, *headers)

    /** (status, headers, body); a dict or list that is sent goes as JSON. */
    fun ask(method: String, path: String, body: Any?, vararg headers: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, ByteArray> {
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        addCleanup { c.close() }
        val sent = headers.associate { (k, v) -> k.replace("_", "-") to v }.toMutableMap()
        if (method == "POST") {
            sent.getOrPut("Content-Type") { "application/json" }
        }
        c.request(method, path, if (body is Map<*, *> || body is List<*>) json.dumps(body).encode() else body, sent)
        val r = c.getresponse()
        return Triple(r.status, r.headers, r.read())
    }

    fun json(method: String, path: String, vararg headers: Pair<String, Any?>) = json(method, path, null, *headers)

    fun json(method: String, path: String, body: Any?, vararg headers: Pair<String, Any?>): Pair<Int, Any?> {
        val (status, _, said) = ask(method, path, body, *headers)
        return Pair(status, json.loads(said))
    }

    fun log(): String {
        return said.callArgsList.toList().filter { c -> c.args.isNotEmpty() }.map { c -> str(c.args[0]) }.joinToString("\n")
    }

    inline fun <T> raises(module: Any, name: String, error: Throwable, block: (Mock) -> T): T {
        return patch(module, camel(name), sideEffect = error) { f ->
            block(f)
        }
    }

    /** `mock.Mock(testing=False, zone_udn=mock.Mock(return_value=""))` with `tell_other` giving None: a player without a device, of which a test replaces what it asks for. */
    fun aPlayer(): player.Player {
        val pl = player.Player(poll = false)
        patch(pl, "zoneUdn", returnValue = "")
        patch(pl, "tellOther", returnValue = null)
        return pl
    }

    fun aDevice(udn: String) = Device("http://10.0.0.20/d.xml", udn, "Room", "", "", "")
}


/** What every answer goes through. */
class AnswersTest : Base() {
    @Test fun test_the_log_says_no_key_of_a_link_and_stays_on_one_line() {
        ask("GET", "/api/nothing?key=abc123&x=1")
        assertIn("/api/nothing?key=...&x=1", log())
        assertNotIn("abc123", log())
    }

    @Test fun test_a_line_of_a_connection_without_a_request() {
        val h = Handler()
        h.logMessage("timed out: %s", "x")
        assertEqual(log(), "  timed out: x")
        assertFalse(h._outside(), "no headers yet: a request that cannot be read")
        h.path = "/a\r\nb?key=s"
        h.command = "GET"
        h.logMessage("%s", "one")
        assertIn("/ab?key=...  ->  ?", log())
    }

    @Test fun test_a_file_that_cannot_be_read_is_not_found() {
        val gone = root / "gone"
        for ((name, path, patched) in listOf(
            Triple("_inside", "/static/x.js", patcher(Handler::class, "_inside", returnValue = gone)),
            Triple("art_path", "/art/x.jpg", patcher(art, "artPath", returnValue = gone)),
            Triple("page", "/", patcher(pagefiles, "page", sideEffect = OSError("no page"))),
        )) {
            subTest(name) {
                patched.start()
                try {
                    assertEqual(json("GET", path), Pair(404, dictOf("error" to "not found")))
                } finally {
                    patched.stop()
                }
            }
        }
    }

    @Test fun test_a_file_of_no_known_kind_and_one_asked_for_by_head() {
        val plain = root / "notes"
        plain.writeBytes(b("12345"))
        patch(art, "artPath", returnValue = plain) {
            for ((method, body) in listOf(Pair("GET", b("12345")), Pair("HEAD", b("")))) {
                val (status, h, said) = ask(method, "/art/x")
                assertEqual(listOf(status, h["Content-Type"], h["Content-Length"], said), listOf(200, "application/octet-stream", "5", body))
            }
        }
        patch(config, "STATIC_DIR", root) {
            for ((method, body) in listOf(Pair("GET", b("12345")), Pair("HEAD", b("")))) {
                val (status, h, said) = ask(method, "/static/notes")
                assertEqual(Triple(status, h["Content-Type"], said), Triple(200, "application/octet-stream", body))
            }
        }
    }

    @Test fun test_a_page_of_the_app_is_not_a_static_file_but_the_labs_are() {
        (root / "lab").mkdir()
        (root / "lab" / "index.html").writeText("<p>lab</p>")
        (root / "other.html").writeText("<p>other</p>")
        patch(config, "STATIC_DIR", root) {
            for (path in listOf("/static/lab", "/static/lab/", "/static/lab/index.html")) {
                assertEqual(ask("GET", path).short, Pair(200, b("<p>lab</p>")), path)
            }
            for (path in listOf("/static/other.html", "/static/nothing", "/static/%00", "/static/%2e%2e/%2e%2e/etc/hosts")) {
                assertEqual(ask("GET", path)[0], 404, path)
            }
        }
    }

    @Test fun test_a_compressed_file_is_made_again_when_the_file_changed() {
        val f = root / "a.js"
        f.writeText("a".repeat(5000))
        patch(config, "STATIC_DIR", root) {
            for (text in listOf("a".repeat(5000), "a".repeat(5000), "b".repeat(5000))) {
                f.writeText(text)
                val (_, h, said) = ask("GET", "/static/a.js", "Accept_Encoding" to "gzip")
                assertEqual(Pair(h["Content-Encoding"], gzip.decompress(said).decode()), Pair("gzip", text))
            }
        }
    }

    @Test fun test_a_body_that_cannot_be_read_is_refused() {
        for ((headers, body, status) in listOf(
            Triple(dictOf("Content_Length" to "many"), null, 400),
            Triple(dictOf(), b("{not json"), 400),
            Triple(dictOf(), b("[".repeat(60_000)), 400),
            Triple(dictOf(), b("[1]"), 400),
            Triple(dictOf(), b(" ".repeat(handler.MAX_BODY_BYTES + 1)), 413),
        )) {
            subTest("body" to (body ?: b("")).cut(0, 10), "headers" to headers) { patch(scanner, "requestScan") { scan ->
                assertEqual(ask("POST", "/api/scan", body, *headers.pairs)[0], status)
                scan.assertNotCalled()
            } }
        }
    }

    @Test fun test_who_hangs_up_is_no_error() {
        for (error in listOf(BrokenPipeError(), ConnectionResetError())) {
            raises(database, "list_albums", error) { assertRaises<http.client.RemoteDisconnected> {
                ask("GET", "/api/albums")
            } }
        }
        assertNotIn("error on", log())
        failed.assertNotCalled()
    }

    @Test fun test_something_unforeseen_is_said_to_the_client() {
        for (error in listOf(RuntimeError("broken"), TimeoutError("slow"), OSError(60, "the share does not answer"))) {
            subTest("error" to error) { raises(database, "list_albums", error) {
                assertEqual(json("GET", "/api/albums"), Pair(500, dictOf("error" to "server error: ${s(error)}")))
            } }
        }
        assertIn("error on GET /api/albums", log())
    }

    @Test fun test_something_unforeseen_once_the_answer_began_cuts_it_short() {
        fun after(error: Exception): (Handler) -> Any? {
            fun route(h: Handler): Any? {
                h.sendResponse(200)
                h.sendHeader("Content-Length", "100")
                h.endHeaders()
                throw error
            }

            return ::route
        }

        for ((error, logged) in listOf(Pair(TimeoutError(), false), Pair(OSError(60, "share"), true), Pair(RuntimeError("x"), true), Pair(player.NoPlace("lost"), false))) {
            said.resetMock()
            subTest("error" to error) { patch(Handler::class, "_get", after(error)) {
                val cut = assertRaises<http.client.IncompleteRead> {
                    ask("GET", "/api/albums")
                }
                assertEqual(cut.partial, b(""), "no message in place of the rest")
            } }
            assertEqual("error on" in log(), logged)
        }
    }

    @Test fun test_an_error_that_cannot_be_said_is_let_be() {
        raises(database, "list_albums", RuntimeError("x")) { raises(Handler::class, "send_json", OSError("gone")) {
            assertRaises<http.client.RemoteDisconnected> {
                ask("GET", "/api/albums")
            }
        } }
        failed.assertNotCalled()
    }

    @Test fun test_heads_of_the_sounds_the_server_makes() {
        val sound = root / "c.wav"
        sound.writeBytes(b("1234567"))
        patch(calibrate, "clickFile", returnValue = sound) { patch(testsounds, "served", returnValue = sound) { served ->
            for (path in listOf("/calibration/clicks.wav", "/devicetest/a.wav")) {
                for ((method, body) in listOf(Pair("HEAD", b("")), Pair("GET", b("1234567")))) {
                    val (status, h, said) = ask(method, path)
                    assertEqual(listOf(status, h["Content-Length"], h["Content-Type"], said), listOf(200, "7", "audio/wav", body), path)
                }
            }
            served.assertCalledWith("a.wav")
            served.returnValue = null
            assertEqual(ask("GET", "/devicetest/../x")[0], 404)
        } }
    }
}


class ReadsTest : Base() {
    @Test fun test_an_album_that_is_not_here() {
        raises(albumedits, "details", KeyError("9")) {
            assertEqual(ask("GET", "/api/albums/9/details")[0], 404)
        }
        assertEqual(ask("GET", "/api/albums/9")[0], 404)
    }

    @Test fun test_the_cover_of_another_server() {
        patch(art, "artPath", returnValue = null) { patch(otherserver, "cover", returnValue = PNG) { cover ->
            val (status, h, said) = ask("GET", "/art/abc-300.jpg")
            cover.assertCalledOnceWith("abc-300.jpg")
            assertEqual(Triple(status, h["Content-Type"], said), Triple(200, "image/jpeg", PNG))
            assertIn("sandbox", h["Content-Security-Policy"])
        } }
    }

    @Test fun test_the_outline_and_levels_of_a_track_that_only_another_server_has() {
        val number = "1" + "0".repeat(13)
        patch(
            otherserver, "waveform", returnValue = dictOf("points" to mutableListOf(1))) { outline -> patch(
            otherserver, "levels", returnValue = null) { lv ->
            assertEqual(json("GET", "/api/tracks/$number/waveform"), Pair(200, dictOf("points" to mutableListOf(1))))
            assertEqual(ask("GET", "/api/tracks/$number/meters")[0], 404)
            outline.assertCalledOnceWith(long(number))
            lv.assertCalledOnceWith(long(number))
        } }
    }

    @Test fun test_the_part_of_an_episodes_outline_is_for_home() {
        patch(
            podcasts, "isOne", returnValue = true) { patch(
            episodewave, "get", returnValue = null) { get -> patch(
            episodewave, "part", returnValue = dictOf("points" to mutableListOf(1), "so_far" to true)) { part ->
            val (status, h, said) = ask("GET", "/api/tracks/7/waveform?part=1")
            assertEqual(Pair(status, json.loads(said)["so_far"]), Pair(200, true))
            assertIn("no-store", h.getAll("Cache-Control"))
            assertEqual(ask("GET", "/api/tracks/7/waveform?part=1", *AWAY.pairs)[0], 404)
            assertEqual(ask("GET", "/api/tracks/7/waveform")[0], 404, "the whole one only, unless the part is asked for")
            assertEqual(get.callArgsList.map { c -> c.args }, listOf(Pair(7, false), Pair(7, true), Pair(7, false)))
            assertEqual(part.callCount, 1)
            patch(episodewave, "levels", returnValue = dictOf("frames" to 1)) { levels ->
                assertEqual(json("GET", "/api/tracks/7/meters"), Pair(200, dictOf("frames" to 1)))
                levels.assertCalledOnceWith(7, false)
            }
        } } }
    }

    @Test fun test_no_outline_when_they_are_turned_off() {
        patch(config, "WAVEFORM", false) { patch(database, "getTrack") { track ->
            assertEqual(ask("GET", "/api/tracks/1/waveform")[0], 404)
            track.assertNotCalled()
        } }
    }

    @Test fun test_what_another_server_asks_of_the_player() {
        val pl = aPlayer()
        pl.other = otherserver.Music("http://10.0.0.9:8780", "uuid:theirs", dictOf("title" to "theirs"), ours = false, playing = true)
        pl.external = true
        patch(pl, "glance", { dictOf("state" to "playing") })
        val queueView = patch(pl, "queueView", returnValue = dictOf("queue" to mutableListOf<Any?>()))
        patch(player, "zoneFor", returnValue = pl) {
            val asked = dictOf(otherserver.FROM.replace("-", "_") to "x")
            assertIs(json("GET", "/api/player", *asked.pairs)[1]["external"], true)
            assertNotIn("external", json("GET", "/api/player")[1])
            ask("GET", "/api/player/queue", *asked.pairs)
            ask("GET", "/api/player/queue")
        }
        assertEqual(queueView.callArgsList.map { c -> c.kwargs }, listOf(dictOf("own" to true), dictOf("own" to false)))
    }

    @Test fun test_the_settings_say_auto_when_the_queue_is_left_to_the_server() {
        for ((auto, mode) in listOf(Pair(true, "auto"), Pair(false, "shared"))) {
            val r = dictOf("renderers" to mutableListOf<Any?>(), "queue_auto" to auto, "queue_mode" to "shared")
            patch(Handler::class, "_renderers", returnValue = r) { patch(settingslist, "answer", returnValue = dictOf("a" to 1)) { answer ->
                assertEqual(json("GET", "/api/settings"), Pair(200, dictOf("a" to 1)))
                assertEqual(answer.callArgs.args, listOf(listOf<Any?>(), mode, true, true))
            } }
        }
    }

    @Test fun test_the_folder_picker_says_why_not() {
        raises(libraries, "browse", libraries.FolderError("no such folder")) { browse ->
            assertEqual(json("GET", "/api/fs?path=/x"), Pair(400, dictOf("error" to "no such folder")))
            browse.assertCalledOnceWith("/x")
        }
    }

    @Test fun test_covers_when_there_are_none_to_be_had() {
        for ((error, status, said) in listOf(
            Triple(KeyError("1"), 404, dictOf("error" to "not found")),
            Triple(covers.CoverError("no such source"), 400, dictOf("error" to "no such source")),
            Triple(OSError("the source is down"), 200, dictOf("candidates" to mutableListOf<Any?>(), "error" to "the source is down")),
            Triple(TimeoutError(""), 200, dictOf("candidates" to mutableListOf<Any?>(), "error" to "TimeoutError")),  // Python's has no words of its own
        )) {
            subTest("error" to error) { raises(covers, "candidates", error) {
                assertEqual(json("GET", "/api/albums/1/covers?source=apple&q=x"), Pair(status, said))
            } }
        }
    }

    @Test fun test_what_is_not_there() {
        raises(playlists, "get", KeyError("x")) { raises(albumsets, "draft", KeyError("1")) {
            assertEqual(ask("GET", "/api/playlists/x")[0], 404)
            assertEqual(ask("GET", "/api/sets/draft?albums=1,2")[0], 404)
        } }
        assertEqual(ask("GET", "/api/podcasts/x")[0], 404)
    }

    @Test fun test_a_draft_of_a_set() {
        patch(albumsets, "draft", returnValue = dictOf("ok" to 1)) { draft ->
            json("GET", "/api/sets/draft?albums=1,x,2,${",3".repeat(99)}&alone=1")
            val ids = longs(draft.callArgs.args[0])
            assertEqual(Triple(ids.cut(0, 3), len(ids), draft.callArgs.kwargs["alone"]), Triple(listOf(1, 2, 3), albumsets.MAX_DISCS, true))
        }
        raises(albumsets, "draft", albumsets.SetError("too few", 409)) {
            assertEqual(json("GET", "/api/sets/draft?albums=1"), Pair(409, dictOf("error" to "too few")))
        }
    }

    @Test fun test_a_backup_is_downloaded() {
        val f = root / "x.zip"
        f.writeBytes(b("PKzip"))
        patch(backup, "localFile", returnValue = f) { local ->
            for ((method, body) in listOf(Pair("GET", b("PKzip")), Pair("HEAD", b("")))) {
                val (status, h, said) = ask(method, "/api/backup/download/x%20y.zip")
                assertEqual(listOf(status, h["Content-Disposition"], h["Content-Length"], said), listOf(200, "attachment; filename=\"x.zip\"", "5", body))
            }
            local.assertCalledWith("x y.zip")
            assertEqual(ask("GET", "/api/backup/download/x.zip", "Cf_Ray" to "1")[0], 403)
        }
        raises(backup, "local_file", backup.BackupError("no such backup", 404)) {
            assertEqual(json("GET", "/api/backup/download/no.zip"), Pair(404, dictOf("error" to "no such backup")))
        }
    }

    @Test fun test_the_days_and_the_time_zone_of_the_statistics() {
        val z = datetime.timezone(datetime.timedelta(minutes = 7))
        patch(
            listenstats, "listeningStats", returnValue = dictOf()) { listening -> patch(
            listenstats, "zoneOf", returnValue = z) { zone -> patch(
            userdata, "stats", returnValue = dictOf()) { stats ->
            for ((asked, days, minutes) in listOf(Triple("days=7&tz=60", 7, 60), Triple("days=0&tz=900", null, 0), Triple("days=x&tz=-840", null, -840), Triple("tz=12345", null, 0))) {
                json("GET", "/api/stats/listening?$asked&zone=Europe/Paris")
                assertEqual(Pair(listening.callArgs.args, zone.callArgs.args), Pair(Pair(days, z), Pair("Europe/Paris", minutes)), asked)
                json("GET", "/api/stats?$asked")
                assertEqual(stats.callArgs.args, listOf(days), asked)
            }
        } } }
    }

    @Test fun test_the_small_lists() {
        class Case(val path: String, val module: Any, val name: String, val answer: Any = dictOf("of" to name))

        for (c in listOf(
            Case("/api/settings/podcasts", podcasts, "public"),
            Case("/api/settings/small_stream", streamed, "public"),
            Case("/api/settings/jam", jam, "public"),
            Case("/api/library/duplicates", duplicates, "find"),
            Case("/api/library/moved", moved, "listing"),
            Case("/api/sets/suggestions", albumsets, "suggestions", listOf(dictOf("of" to "suggestions"))),
            Case("/api/labels", labels, "listing", listOf(dictOf("of" to "listing"))),
            Case("/api/update/notes", updates, "notes"),
            Case("/api/history/usage", history, "usage"),
        )) {
            subTest("path" to c.path) { patch(c.module, c.name, returnValue = c.answer) {
                assertEqual(json("GET", c.path), Pair(200, c.answer))
            } }
        }
        assertEqual(ask("GET", "/api/settings/jam", *AWAY.pairs)[0], 403)
        assertEqual(ask("GET", "/api/outside", *AWAY.pairs)[0], 403)
    }

    @Test fun test_a_test_or_a_calibration_that_is_not_there() {
        val pl = aPlayer()
        raises(devicetest, "status", ValueError("no test")) { test -> raises(calibrate, "status", ValueError("no run")) { run ->
            patch(player, "zoneFor", returnValue = pl) {
                assertEqual(json("GET", "/api/devicetest?udn=u&token=t"), Pair(404, dictOf("error" to "no test")))
                assertEqual(json("GET", "/api/calibration?token=t"), Pair(404, dictOf("error" to "no run")))
            }
            test.assertCalledOnceWith("u", "t")
            run.assertCalledOnceWith(pl, "t")
        } }
    }
}


class ChangesTest : Base() {
    @Test fun test_the_picture_of_a_cover_is_refused_with_its_reason() {
        for ((error, status) in listOf(Pair(covers.CoverError("not a picture"), 400), Pair(KeyError("1"), 404))) {
            raises(covers, "choose", error) { raises(covers, "upload", error) {
                assertEqual(ask("POST", "/api/albums/1/cover", dictOf("url" to "u"))[0], status)
                assertEqual(ask("POST", "/api/albums/1/cover/upload", PNG, "Content_Type" to "image/png")[0], status)
            } }
        }
        patch(covers, "upload") { upload -> patch(covers, "MAX_IMAGE_BYTES", 5) {
            assertEqual(ask("POST", "/api/albums/1/cover/upload", b("123456"), "Content_Type" to "image/png")[0], 413)
            upload.assertNotCalled()
            ask("POST", "/api/albums/1/cover/upload", b(""), "Content_Type" to "image/png", "Content_Length" to "x")
            upload.assertCalledOnceWith(1, "image/png", b(""))
        } }
        assertEqual(ask("POST", "/api/albums/1/cover/upload", b("x"), "Content_Type" to "text/plain")[0], 415)
    }

    @Test fun test_what_says_no_is_answered_with_its_reason() {
        class Case(val path: String, val body: Dict, val module: Any, val name: String, val error: Exception?, val status: Int, val said: Dict)

        for (c in listOf(
            Case("/api/albums/1/details", dictOf(), albumedits, "save", KeyError("1"), 404, dictOf("error" to "not found")),
            Case("/api/albums/1/details", dictOf(), albumedits, "save", albumedits.EditError("a year has 4 digits"), 400, dictOf("error" to "a year has 4 digits")),
            Case("/api/albums/1/titles", dictOf(), tracktitles, "save", KeyError("1"), 404, dictOf("error" to "not found")),
            Case("/api/albums/1/titles", dictOf(), tracktitles, "save", tracktitles.TitlesError("later", "busy"), 503, dictOf("error" to "later", "why" to "busy")),
            Case("/api/albums/1/titles", dictOf(), tracktitles, "save", tracktitles.TitlesError("changed", "old"), 409, dictOf("error" to "changed", "why" to "old")),
            Case("/api/albums/1/titles/find", dictOf(), tracktitles, "find", tracktitles.TitlesError("which?"), 400, dictOf("error" to "which?", "why" to "")),
            Case("/api/albums/1/tags", dictOf("tags" to mutableListOf<Any?>()), userdata, "set_album_tags", KeyError("1"), 404, dictOf("error" to "not found")),
            Case("/api/albums/1/tags", dictOf("tags" to "jazz"), userdata, "set_album_tags", null, 400, dictOf("error" to "tags must be a list")),
            Case("/api/like", dictOf("kind" to "track", "id" to 1), userdata, "set_like", KeyError("1"), 404, dictOf("error" to "not found")),
            Case("/api/like", dictOf("kind" to "x", "id" to 1), userdata, "set_like", ValueError("kind"), 400, dictOf("error" to "kind")),
            Case("/api/history/limit", dictOf("mb" to 3), history, "set_limit_mb", ValueError("sizes"), 400, dictOf("error" to "sizes")),
            Case("/api/libraries/add", dictOf("path" to "/x"), libraries, "add", libraries.FolderError("no folder"), 400, dictOf("error" to "no folder")),
            Case("/api/settings/scan_check", dictOf("minutes" to 2), scanner, "set_check_minutes", ValueError("0, 1"), 400, dictOf("error" to "0, 1")),
            Case("/api/settings/jam", dictOf("on" to true), jam, "turn_on", ValueError("no door"), 409, dictOf("error" to "no door")),
            Case("/api/settings/theme", dictOf(), appearance, "choose", ValueError("which theme"), 400, dictOf("error" to "which theme")),
            Case("/api/settings/queue_mode", dictOf("mode" to "x"), player, "set_queue_mode", ValueError("auto"), 400, dictOf("error" to "auto")),
            Case("/api/outbox", dictOf(), outbox, "take", outbox.OutboxError("another server", 409), 409, dictOf("error" to "another server")),
            Case("/api/sets/refuse", dictOf(), albumsets, "refuse", albumsets.SetError("no place", 404), 404, dictOf("error" to "no place")),
            Case("/api/playlists/x/rename", dictOf(), playlists, "change", KeyError("x"), 404, dictOf("error" to "not found")),
            Case("/api/playlists", dictOf(), playlists, "create", playlists.PlaylistError("a name", 409), 409, dictOf("error" to "a name")),
        )) {
            // only the names of playlists.CHANGES and ids of its shape are routes
            val path = c.path.replace("/x/", "/" + "0".repeat(32) + "/")
            subTest("path" to path, "error" to c.error) { raises(c.module, c.name, c.error ?: AssertionError("not asked")) {
                assertEqual(json("POST", path, c.body), Pair(c.status, c.said))
            } }
        }
    }

    @Test fun test_new_titles_are_found_and_kept() {
        patch(tracktitles, "find", returnValue = dictOf("editions" to mutableListOf<Any?>())) { find -> patch(tracktitles, "save") { save ->
            assertEqual(json("POST", "/api/albums/4/titles/find", dictOf("title" to "t")), Pair(200, dictOf("editions" to mutableListOf<Any?>())))
            patch(database, "getAlbum", returnValue = dictOf("id" to 4)) {
                assertEqual(json("POST", "/api/albums/4/titles", dictOf("undo" to true)), Pair(200, dictOf("id" to 4)))
            }
            find.assertCalledOnceWith(4, "t", "")
            save.assertCalledOnceWith(4, dictOf("undo" to true))
        } }
    }

    @Test fun test_the_end_of_the_first_run() {
        patch(setup, "finish", returnValue = dictOf()) { finish ->
            for ((sent, passed) in listOf(Pair(true, true), Pair(false, false), Pair("yes", null))) {
                ask("POST", "/api/setup/finish", dictOf("metadata_online" to sent))
                assertEqual(finish.callArgs.args, listOf(passed))
            }
        }
    }

    @Test fun test_a_switch_takes_true_or_false() {
        patch(player, "switchPodcasts") { pods -> patch(jam, "turnOn") { turn ->
            for (path in listOf("/api/settings/podcasts", "/api/settings/jam", "/api/settings/small_stream")) {
                assertEqual(json("POST", path, dictOf("on" to "true")), Pair(400, dictOf("error" to "on: true or false")), path)
            }
            assertEqual(ask("POST", "/api/settings/jam", dictOf("on" to true), *AWAY.pairs)[0], 403)
            pods.assertNotCalled()
            turn.assertNotCalled()
        } }
    }

    @Test fun test_what_a_renderer_is_told() {
        val zone = aPlayer()
        val turnedOff = patch(zone.lev, "turnedOff")
        patch(
            capabilities, "tryVolumeAgain") { again -> patch(
            levelling, "setEnabled") { enabled -> patch(
            renderers, "setMaxVolume") { most -> patch(
            loudness, "wake") { wake -> patch(
            player, "existingZone", returnValue = zone) {
            assertEqual(ask("POST", "/api/renderers/volume_again", dictOf("udn" to "uuid:a"))[0], 200)
            again.assertCalledOnceWith("uuid:a")
            ask("POST", "/api/renderers/levelling", dictOf("udn" to "uuid:a", "on" to true))
            enabled.assertCalledOnceWith("uuid:a", true)
            wake.assertCalledOnceWith()
            turnedOff.assertNotCalled()
            ask("POST", "/api/renderers/levelling", dictOf("udn" to "uuid:a"))
            turnedOff.assertCalledOnceWith()
            assertEqual(wake.callCount, 1)
            assertEqual(ask("POST", "/api/renderers/max_volume", dictOf("udn" to "uuid:a"))[0], 400, "no volume")
            most.assertNotCalled()
            assertEqual(ask("POST", "/api/renderers/power", dictOf("udn" to "browser:somebody", "on" to true))[0], 403)
        } } } } }
    }

    @Test fun test_the_steps_of_a_calibration() {
        val pl = aPlayer()
        patch(
            player, "zoneFor", returnValue = pl) { patch(
            calibrate, "tap", returnValue = dictOf("n" to 1)) { tap -> patch(
            calibrate, "finish", returnValue = dictOf("ms" to 2)) { finish -> patch(
            calibrate, "save", returnValue = dictOf("saved" to true)) { save ->
            assertEqual(json("POST", "/api/calibration/tap", dictOf("token" to "t", "at" to "1.5")), Pair(200, dictOf("n" to 1)))
            assertEqual(json("POST", "/api/calibration/finish", dictOf("token" to "t")), Pair(200, dictOf("ms" to 2)))
            val (status, said) = json("POST", "/api/calibration/save", dictOf("token" to "t"))
            assertEqual(Triple(status, said["saved"], "renderers" in said["renderers"]), Triple(200, true, true))
            tap.assertCalledOnceWith(pl, "t", 1.5)
            finish.assertCalledOnceWith(pl, "t")
            save.assertCalledOnceWith(pl, "t")
        } } } }
    }

    @Test fun test_the_device_test() {
        patch(
            devicetest, "answer", returnValue = dictOf("a" to 1)) { answer -> patch(
            devicetest, "stop", returnValue = dictOf("s" to 1)) { stop -> patch(
            devicetest, "reported") { reported -> patch(
            certified, "closeAsk") { close -> patch(
            devicereport, "forPage", returnValue = dictOf("r" to 1)) { report ->
            val sent = dictOf("udn" to "uuid:a", "token" to "t", "ask" to "sound", "value" to "yes", "firmware" to "1.2")
            assertEqual(json("POST", "/api/devicetest/answer", sent), Pair(200, dictOf("a" to 1)))
            answer.assertCalledOnceWith("uuid:a", "t", "sound", "yes")
            assertEqual(json("POST", "/api/devicetest/report", sent), Pair(200, dictOf("r" to 1)))
            report.assertCalledOnceWith("uuid:a", "1.2")
            assertIn("renderers", json("POST", "/api/devicetest/later", sent)[1])
            close.assertCalledOnceWith("uuid:a")
            assertIn("renderers", json("POST", "/api/devicetest/reported", sent)[1])
            reported.assertCalledOnceWith("uuid:a")
            assertEqual(json("POST", "/api/devicetest/stop", sent), Pair(200, dictOf("s" to 1)))
            stop.assertCalledOnceWith("uuid:a", "t")
            assertEqual(ask("POST", "/api/devicetest/stop", sent, *AWAY.pairs)[0], 403)
            assertEqual(stop.callCount, 1)
        } } } } }
    }

    @Test fun test_what_a_player_is_told() {
        class Case(val cmd: String, val body: Dict, val method: String, val args: List<Any?>, val kwargs: Dict = dictOf())

        val pl = aPlayer()
        val did = listOf("next", "jump_by", "add_album", "remove", "move", "jump", "play_album").associateWith { name -> patch(pl, camel(name), returnValue = dictOf("did" to name)) }
        val playEpisode = patch(pl, "playEpisode")
        patch(player, "zoneFor", returnValue = pl) {
            for (c in listOf(
                Case("next", dictOf("skipped" to true), "next", listOf(true), dictOf("skipped" to true)),
                Case("next", dictOf(), "next", listOf()),
                Case("jump", dictOf("seconds" to -10), "jump_by", listOf(-10.0)),
                Case("queue/add", dictOf("album_id" to "3", "where" to "next"), "add_album", listOf(3, "next")),
                Case("queue/add", dictOf("album_id" to 3), "add_album", listOf(3, "end")),
                Case("queue/remove", dictOf("pos" to 2, "entry" to 5), "remove", listOf(2, 5)),
                Case("queue/remove", dictOf(), "remove", listOf(-1, 0)),
                Case("queue/move", dictOf("pos" to 2, "to" to 4), "move", listOf(2, 4, 0)),
                Case("queue/jump", dictOf("entry" to 9), "jump", listOf(-1, 9)),
                Case("play", dictOf("album_id" to 3, "track_id" to "8", "index" to 1), "play_album", listOf(3, 1, 8)),
                Case("play", dictOf("album_id" to 3), "play_album", listOf(3, 0, null)),
            )) {
                subTest("cmd" to c.cmd, "body" to c.body) {
                    val called = did.getValue(c.method)
                    called.resetMock()
                    assertEqual(json("POST", "/api/player/${c.cmd}", c.body), Pair(200, dictOf("did" to c.method)))
                    called.assertCalledOnceWith(*c.args.toTypedArray())
                    for ((name, value) in c.kwargs) {
                        assertEqual(called.callArgs.kwargs[name], value)
                    }
                }
            }
            assertEqual(ask("POST", "/api/player/play", dictOf("episode" to 1, "at" to "soon"))[0], 400)
            playEpisode.assertNotCalled()
            for (error in listOf(playlists.NotHere("x"), podcasts.NotHere("x"))) {
                did.getValue("next").sideEffect = error
                assertEqual(ask("POST", "/api/player/next", dictOf())[0], 404)
            }
        }
    }

    @Test fun test_a_command_that_another_server_takes_or_that_came_from_one() {
        val pl = aPlayer()
        val tellOther = patch(pl, "tellOther", returnValue = dictOf("by" to "the other"))
        val pause = patch(pl, "pause", returnValue = dictOf("by" to "us"))
        patch(player, "zoneFor", returnValue = pl) {
            assertEqual(json("POST", "/api/player/pause", dictOf())[1], dictOf("by" to "the other"))
            pause.assertNotCalled()
            val asked = dictOf(otherserver.FROM.replace("-", "_") to "x")
            assertEqual(json("POST", "/api/player/pause", dictOf(), *asked.pairs)[1], dictOf("by" to "us"))
            assertEqual(tellOther.callCount, 1, "never passed on again")
        }
    }

    @Test fun test_a_device_that_says_no_answers_with_the_state() {
        val pl = aPlayer()
        patch(pl, "state", returnValue = dictOf("state" to "paused", "error" to "older"))
        val pause = patch(pl, "pause", returnValue = dictOf())
        patch(player, "zoneFor", returnValue = pl) {
            pause.sideEffect = UpnpError("the device is off")
            assertEqual(json("POST", "/api/player/pause", dictOf()), Pair(409, dictOf("state" to "paused", "error" to "the device is off")))
            pause.sideEffect = null
            pl.testing = true
            assertEqual(json("POST", "/api/player/pause", dictOf())[0], 409, "a device test runs")
        }
        raises(player, "zone_for", player.NoPlace("no room")) { patch(player, "choose", sideEffect = UpnpError("gone")) {
            assertEqual(json("POST", "/api/renderers/select", dictOf("udn" to "uuid:a")), Pair(409, dictOf("error" to "gone")))
        } }
    }

    @Test fun test_goodbye_of_a_browser_that_is_not_one() {
        patch(renderers, "get", returnValue = aDevice("uuid:a")) { get -> patch(browser.BrowserDevice::class, "bye") { bye ->
            for (client in listOf("x", "../..", "a-browser-of-somebody")) {
                assertEqual(json("POST", "/api/browser/bye", dictOf("client" to client)), Pair(200, dictOf("ok" to true)))
            }
            assertEqual(get.callCount, 1, "only a browser's id is looked up")
            bye.assertNotCalled()
        } }
    }

    @Test fun test_the_admins_pin() {
        raises(admins, "unlock", admins.AdminError("wrong PIN", 403, wait = 5)) {
            val (status, h, said) = ask("POST", "/api/admin/unlock", dictOf("pin" to "0000"))
            assertEqual(Triple(status, h["Retry-After"], json.loads(said)), Triple(403, "5", dictOf("error" to "wrong PIN", "wait" to 5)))
        }
        raises(admins, "unlock", admins.AdminError("wrong PIN", 403)) {
            assertIsNone(ask("POST", "/api/admin/unlock", dictOf("pin" to "0000")).second["Retry-After"])
        }
    }
}


/** The port for outside, as its routes are answered here: at home, by an admin. */
class DoorTest : Base() {
    lateinit var follow: Mock
    lateinit var locked: Mock

    override fun setUp() {
        super.setUp()

        follow = patch(door, "follow")
        patch(Handler::class, "_doorState", returnValue = dictOf("on" to true))
        locked = patch(admins, "locked", returnValue = true)
        patch(admins, "may", returnValue = true)
    }

    fun post(what: String, vararg headers: Pair<String, Any?>) = post(what, null, *headers)

    fun post(what: String, body: Any?, vararg headers: Pair<String, Any?>) = json("POST", "/api/outside/$what", body ?: dictOf(), *headers)

    @Test fun test_not_from_outside_nor_without_a_pin() {
        patch(signin, "switch") { switch ->
            assertEqual(post("switch", dictOf("on" to true), *AWAY.pairs)[0], 403)
            locked.returnValue = false
            assertEqual(post("switch", dictOf("on" to true)), Pair(409, dictOf("error" to signin.PIN_FIRST)))
            assertEqual(post("people", dictOf())[0], 409)
            switch.assertNotCalled()
            assertEqual(post("switch", dictOf("on" to false)), Pair(200, dictOf("on" to true)), "closing it always works")
            switch.assertCalledOnceWith(false)
        }
    }

    @Test fun test_each_change_reaches_its_part_and_the_port_follows() {
        patch(
            signin, "setClient") { client -> patch(
            signin, "putPerson") { put -> patch(
            signin, "removePerson") { remove -> patch(
            invitation, "leavePerson") { leave -> patch(
            signin, "removeBrowser") { browser_ -> patch(
            letin, "end") { end -> patch(
            invitation, "removeIdle") { idle -> patch(
            invitation, "end") { takenBack ->
            post("client", dictOf("client_id" to "i", "client_secret" to "s"))
            client.assertCalledOnceWith("i", "s")
            post("people", dictOf("address" to "a@example.com", "profile" to "main"))
            put.assertCalledOnceWith("a@example.com", "main")
            post("people/remove", dictOf("address" to "a@example.com"))
            remove.assertCalledOnceWith("a@example.com")
            leave.assertCalledOnceWith("a@example.com")
            post("browsers/remove", dictOf("id" to "b1"))
            browser_.assertCalledOnceWith("b1")
            end.assertCalledOnceWith("b1")
            browser_.sideEffect = signin.SetupError("no such one")
            end.resetMock()
            assertEqual(post("browsers/remove", dictOf()), Pair(400, dictOf("error" to "no such one")))
            end.assertCalledOnceWith("-")
            post("idle/remove", dictOf("ids" to mutableListOf("d")))
            idle.assertCalledOnceWith(listOf("d"))
            post("invite", dictOf("take_back" to ""))
            takenBack.assertCalledOnceWith("-")
        } } } } } } } }
        assertEqual(follow.callCount, 6, "after each that worked")
    }

    @Test fun test_what_cannot_be_written_down_is_said() {
        val (status, said) = raises(signin, "put_person", OSError("no room")) {
            post("people", dictOf())
        }
        assertEqual(status, 500)
        assertIn("could not be written down", said["error"])
        assertIn("no room", log())
        follow.assertNotCalled()
    }

    @Test fun test_a_check_of_the_address_needs_it_on() {
        patch(outsidecheck, "look") { look -> patch(signin, "isOn", returnValue = false) {
            assertEqual(post("check")[0], 400)
            look.assertNotCalled()
        } }
        raises(outsidecheck, "look", outsidecheck.Busy("one at a time")) { patch(signin, "isOn", returnValue = true) {
            assertEqual(post("check"), Pair(400, dictOf("error" to "one at a time")))
        } }
    }

    @Test fun test_no_invitation_while_the_port_is_not_open() {
        patch(invitation, "invite", returnValue = dictOf("text" to "t")) { invite -> patch(signin, "isOn", returnValue = true) {
            patch(door, "isOpen", returnValue = false) {
                assertEqual(post("invite", dictOf("profile" to "main"))[0], 400)
            }
            invite.assertNotCalled()
            val (status, h, _) = patch(door, "isOpen", returnValue = true) {
                ask("POST", "/api/outside/invite", dictOf("profile" to "main"))
            }
            assertEqual(Pair(status, invite.callArgs.args[0]), Pair(200, "main"))
            assertIn("no-store", h.getAll("Cache-Control"), "the invitation is kept by nobody")
        } }
    }

    @Test fun test_there_is_no_other_route() {
        assertEqual(post("anything")[0], 404)
        follow.assertNotCalled()
    }

    @Test fun test_a_device_at_home_is_told_why_not() {
        val (status, h, said) = raises(invitation, "reserve", invitation.Refused("used")) {
            ask("POST", "/api/outside/reserve", dictOf("invitation" to "i", "key" to "k", "device" to "d"))
        }
        assertEqual(Pair(h["X-Wax-Why"], json.loads(said)["why"]), Pair("used", "used"))
        assertGreaterEqual(status, 400)
    }
}


class OtherPostsTest : Base() {
    @Test fun test_discogs() {
        patch(
            discogs, "setToken") { token -> patch(
            discogs, "forgetToken") { forget -> patch(
            discogs, "state", returnValue = dictOf()) {
            assertEqual(json("POST", "/api/discogs/token", dictOf("token" to "t")), Pair(200, dictOf("local" to true)))
            token.assertCalledOnceWith("t")
            assertEqual(ask("POST", "/api/discogs/forget", dictOf())[0], 200)
            forget.assertCalledOnceWith()
            assertEqual(ask("POST", "/api/discogs/other", dictOf())[0], 404)
            assertEqual(ask("POST", "/api/discogs/token", dictOf("token" to "t"), "Cf_Ray" to "1")[0], 403)
            assertEqual(token.callCount, 1)
            token.sideEffect = discogs.DiscogsError("refused", 401)
            assertEqual(json("POST", "/api/discogs/token", dictOf()), Pair(401, dictOf("error" to "refused")))
            token.sideEffect = ValueError("shape")
            assertEqual(json("POST", "/api/discogs/token", dictOf()), Pair(400, dictOf("error" to "shape")))
        } } }
    }

    @Test fun test_sets() {
        val key = "a".repeat(32)
        patch(
            albumsets, "ungroup", returnValue = listOf(1, 2)) { ungroup -> patch(
            albumsets, "restore", returnValue = 5) { restore -> patch(
            albumsets, "save", returnValue = 6) { save -> patch(
            albumsets, "refuse") { refuse ->
            assertEqual(json("POST", "/api/sets/$key/ungroup", dictOf()), Pair(200, dictOf("albums" to mutableListOf(1, 2), "set" to key)))
            ungroup.assertCalledOnceWith(key)
            assertEqual(json("POST", "/api/sets/$key/restore", dictOf()), Pair(200, dictOf("album" to 5)))
            restore.assertCalledOnceWith(key)
            assertEqual(json("POST", "/api/sets/$key", dictOf("t" to 1)), Pair(200, dictOf("album" to 6)))
            assertEqual(json("POST", "/api/sets", dictOf()), Pair(200, dictOf("album" to 6)))
            assertEqual(save.callArgsList.map { c -> c.args }, listOf(Pair(dictOf("t" to 1), key), Pair(dictOf(), "")))
            json("POST", "/api/sets/allow", dictOf("place" to "p"))
            refuse.assertCalledOnceWith("p", true)
            assertEqual(ask("POST", "/api/sets/nothing", dictOf())[0], 404)
        } } } }
    }

    @Test fun test_a_jam_at_home() {
        class Case(val what: String, val body: Dict, val part: String, val args: List<Any?>, val answer: String)

        val pl = aPlayer()
        val names = listOf("state", "start", "rename", "new_code", "close", "end", "let_skip", "send_away")
        val parts = names.associateWith { n -> patch(jam, camel(n), returnValue = dictOf("did" to n)) }
        patch(player, "zoneFor", returnValue = pl)
        patch(jam, "ready", returnValue = true) {
            assertEqual(json("GET", "/api/jam"), Pair(200, dictOf("did" to "state")))
            for (c in listOf(
                Case("start", dictOf("name" to "n"), "start", listOf(pl, "n"), "start"),
                Case("name", dictOf("name" to "m"), "rename", listOf("m"), "rename"),
                Case("code", dictOf(), "new_code", listOf(), "new_code"),
                Case("close", dictOf(), "close", listOf(), "close"),
                Case("end", dictOf(), "end", listOf(), "state"),
                Case("skip", dictOf("on" to false), "let_skip", listOf(false), "let_skip"),
                Case("away", dictOf("guest" to 3), "send_away", listOf(3), "send_away"),
            )) {
                assertEqual(json("POST", "/api/jam/${c.what}", c.body), Pair(200, dictOf("did" to c.answer)), c.what)
                parts.getValue(c.part).assertCalledOnceWith(*c.args.toTypedArray())
            }
            for ((what, body) in listOf(Pair("skip", dictOf("on" to 1)), Pair("away", dictOf("guest" to true)), Pair("other", dictOf()))) {
                assertEqual(json("POST", "/api/jam/$what", body)[1]["why"], "asked", what)
            }
            assertEqual(Pair(parts.getValue("let_skip").callCount, parts.getValue("send_away").callCount), Pair(1, 1))
            assertEqual(ask("POST", "/api/jam/start", dictOf(), *AWAY.pairs)[0], 403)
            assertEqual(parts.getValue("start").callCount, 1)
        }
        patch(jam, "ready", returnValue = false) {
            assertEqual(json("POST", "/api/jam/start", dictOf())[1]["why"], "off")
        }
        assertEqual(parts.getValue("start").callCount, 1)
    }

    @Test fun test_podcasts() {
        class Case(val path: String, val body: Dict, val part: String, val args: List<Any?>)

        val parts = listOf("check", "look", "add", "remove", "restore", "mark", "liked", "listing", "episode", "get").associateWith { n -> patch(podcasts, n, returnValue = dictOf("did" to n)) }
        patch(podcasts, "ready", returnValue = true) {
            for (c in listOf(
                Case("check", dictOf(), "check", listOf()),
                Case("look", dictOf("link" to "l"), "look", listOf("l")),
                Case("add", dictOf("found" to "f"), "add", listOf("f")),
                Case("3/remove", dictOf(), "remove", listOf(3)),
                Case("3/restore", dictOf(), "restore", listOf(3)),
                Case("episodes/9", dictOf("played" to true), "mark", listOf(9, true)),
            )) {
                assertEqual(json("POST", "/api/podcasts/${c.path}", c.body), Pair(200, dictOf("did" to c.part)), c.path)
                parts.getValue(c.part).assertCalledOnceWith(*c.args.toTypedArray())
            }
            assertEqual(json("GET", "/api/podcasts/liked?start=5")[1], dictOf("did" to "liked"))
            parts.getValue("liked").assertCalledOnceWith(5)
            json("GET", "/api/podcasts/3?start=x&new=1")
            parts.getValue("get").assertCalledOnceWith(3, 0, true, false)
            assertEqual(json("GET", "/api/podcasts/episodes/4")[1], dictOf("did" to "episode"))
            assertEqual(json("GET", "/api/podcasts")[1], dictOf("did" to "listing"))
            assertEqual(ask("POST", "/api/podcasts/nothing", dictOf())[0], 404)
            for ((error, status) in listOf(Pair(podcasts.NotHere("x"), 404), Pair(podcasts.PodcastError("full", 409), 409))) {
                parts.getValue("check").sideEffect = error; parts.getValue("listing").sideEffect = error
                assertEqual(ask("POST", "/api/podcasts/check", dictOf())[0], status)
            }
            parts.getValue("listing").sideEffect = podcasts.NotHere("x")
            assertEqual(ask("GET", "/api/podcasts")[0], 404)
        }
        patch(podcasts, "ready", returnValue = false) {
            assertEqual(ask("POST", "/api/podcasts/check", dictOf())[0], 404)
            assertEqual(ask("GET", "/api/podcasts")[0], 404)
            assertEqual(ask("POST", "/api/like", dictOf("kind" to "episode", "id" to 1))[0], 404)
        }
    }

    @Test fun test_bookmarks() {
        patch(
            podcastmarks, "takeAway", returnValue = dictOf("gone" to 1)) { away -> patch(
            podcastmarks, "change", returnValue = dictOf("c" to 1)) { change ->
            patch(podcasts, "ready", returnValue = false) {
                assertEqual(json("POST", "/api/podcasts/bookmark", dictOf("id" to "a", "gone" to true)), Pair(200, dictOf("gone" to 1)))
                assertEqual(ask("POST", "/api/podcasts/bookmark", dictOf("id" to "a"))[0], 404)
                change.assertNotCalled()
            }
            away.assertCalledOnceWith("a")
            patch(podcasts, "ready", returnValue = true) {
                assertEqual(json("POST", "/api/podcasts/bookmark", dictOf("id" to "a")), Pair(200, dictOf("c" to 1)))
                change.sideEffect = podcasts.NotHere("x")
                assertEqual(ask("POST", "/api/podcasts/bookmark", dictOf())[0], 404)
                change.sideEffect = podcasts.PodcastError("too many", 409)
                assertEqual(json("POST", "/api/podcasts/bookmark", dictOf()), Pair(409, dictOf("error" to "too many")))
            }
        } }
    }

    @Test fun test_profiles() {
        raises(profiles, "add", profiles.ProfileError("a name is needed", 409)) {
            assertEqual(json("POST", "/api/profiles", dictOf()), Pair(409, dictOf("error" to "a name is needed")))
        }
        patch(profiles, "remove") { remove ->
            assertEqual(ask("POST", "/api/profiles/abc/remove", dictOf(), *AWAY.pairs)[0], 403)
            remove.assertNotCalled()
            assertEqual(ask("POST", "/api/profiles/abc/remove", dictOf())[0], 200)
            remove.assertCalledOnceWith("abc")
        }
        assertEqual(ask("POST", "/api/profiles/A!", dictOf())[0], 404)
    }

    @Test fun test_updates() {
        val public = patch(Handler::class, "_updateState", returnValue = dictOf("u" to 1))
        patch(
            updates, "setSwitch") { switch -> patch(
            updates, "settingsOpened") { opened -> patch(
            updates, "checkNow") { now -> patch(
            updates, "requestUpdate") { update -> patch(
            updates, "requestBack") { back -> patch(
            autoupdate, "save") { save -> patch(
            autoupdate, "leave") { leave ->
            json("POST", "/api/update/settings", dictOf("check" to 0))
            switch.assertCalledOnceWith(false)
            json("POST", "/api/update/check", dictOf("opened" to true))
            now.assertNotCalled()
            json("POST", "/api/update/check", dictOf())
            assertEqual(Pair(opened.callCount, now.callCount), Pair(1, 1))
            val sent = dictOf("version" to "1.2.3", "confirm" to "1.2.3", "on" to true, "time" to "03:00")
            json("POST", "/api/update", sent)
            update.assertCalledOnceWith("1.2.3", "1.2.3")
            json("POST", "/api/update/back", sent)
            back.assertCalledOnceWith("1.2.3", "1.2.3")
            json("POST", "/api/update/auto", sent)
            save.assertCalledOnce()
            assertEqual(save.callArgs.kwargs, dictOf("on" to true, "at" to "03:00"))
            json("POST", "/api/update/auto/not", sent)
            leave.assertCalledOnceWith("1.2.3")
            for (path in listOf("/api/update", "/api/update/back", "/api/update/auto", "/api/update/auto/not")) {
                assertEqual(ask("POST", path, sent, "Cf_Ray" to "1")[0], 403, path)
            }
            assertEqual(listOf(update.callCount, back.callCount, save.callCount, leave.callCount), listOf(1, 1, 1, 1))
            assertEqual(ask("POST", "/api/update/other", dictOf())[0], 404)
            update.sideEffect = updates.UpdateError("not now", 409)
            assertEqual(json("POST", "/api/update", sent), Pair(409, dictOf("error" to "not now")))
        } } } } } } }
        assertTrue(public.called)
    }

    @Test fun test_backups() {
        patch(Handler::class, "_backupState", returnValue = dictOf("b" to 1))
        val (saveSettings, run, restore, restoreDrive, localFile) = listOf("save_settings", "run", "restore", "restore_drive", "local_file").map { n -> patch(backup, camel(n)) }
        val (setClient, startConnect, disconnect) = listOf("set_client", "start_connect", "disconnect").map { n -> patch(gdrive, camel(n)) }
        restore.returnValue = dictOf("restart" to true); restoreDrive.returnValue = dictOf("restart" to true)
        localFile.returnValue = root / "x.zip"
        json("POST", "/api/backup/settings", dictOf("keep" to 3, "other" to 1))
        saveSettings.assertCalledOnceWith("keep" to 3)
        json("POST", "/api/backup/now", dictOf())
        run.assertCalledOnceWith("now")
        for (body in listOf(dictOf(), dictOf("confirm" to "restore"))) {
            assertEqual(ask("POST", "/api/backup/restore", body)[0], 400)
        }
        restore.assertNotCalled()
        val word = backup.RESTORE_WORD
        json("POST", "/api/backup/restore", dictOf("confirm" to word, "where" to "drive", "id" to "i"))
        restoreDrive.assertCalledOnceWith("i")
        json("POST", "/api/backup/restore", dictOf("confirm" to " $word ", "name" to "x.zip"))
        localFile.assertCalledOnceWith("x.zip")
        restore.assertCalledOnceWith(localFile.returnValue)
        json("POST", "/api/backup/drive/client", dictOf("client_id" to "i", "client_secret" to "s"))
        setClient.assertCalledOnceWith("i", "s")
        json("POST", "/api/backup/drive/connect", dictOf())
        startConnect.assertCalledOnceWith()
        saveSettings.resetMock()
        json("POST", "/api/backup/drive/disconnect", dictOf())
        disconnect.assertCalledOnceWith()
        saveSettings.assertCalledOnceWith("drive_on" to false)
        assertEqual(ask("POST", "/api/backup/other", dictOf())[0], 404)
        assertEqual(ask("POST", "/api/backup/now", dictOf(), "Cf_Ray" to "1")[0], 403)
        assertEqual(run.callCount, 1)
        for ((error, status) in listOf(
            Pair(backup.BackupError("busy", 409), 409),
            Pair(gdrive.DriveError("down", 502), 502),
            Pair(ValueError("keep"), 400),
            Pair(TypeError("keep"), 400),
        )) {
            run.sideEffect = error
            assertEqual(json("POST", "/api/backup/now", dictOf()), Pair(status, dictOf("error" to str(error))))
        }
    }

    @Test fun test_removing_duplicate_copies() {
        val (remove, removeMany, _, plan, _) = listOf("remove", "remove_many", "public", "plan", "summary").map { n -> patch(trash, camel(n), returnValue = dictOf("did" to n)) }
        val planMany = patch(trash, "planMany", returnValue = listOf(dictOf("did" to "plan_many"))); val empty = patch(trash, "empty", returnValue = dictOf("did" to "empty"))
        val ids = dictOf("album_id" to "2", "keep_id" to 3, "confirm" to "c")
        assertEqual(json("POST", "/api/library/remove/plan", ids), Pair(200, dictOf("did" to "public")))
        plan.assertCalledOnceWith(2, 3)
        assertEqual(json("POST", "/api/library/remove", ids), Pair(200, dictOf("did" to "remove")))
        assertEqual(remove.callArgs.args.cut(0, 3), Triple(2, 3, "c"))
        val items = dictOf("items" to mutableListOf(dictOf("album_id" to 2, "keep_id" to 3)), "confirm" to "REMOVE 1")
        assertEqual(json("POST", "/api/library/remove/batch/plan", items), Pair(200, dictOf("did" to "summary")))
        assertEqual(json("POST", "/api/library/remove/batch", items), Pair(200, dictOf("did" to "remove_many")))
        assertEqual(removeMany.callArgs.args.cut(0, 2), Pair(items["items"], "REMOVE 1"))
        assertEqual(json("POST", "/api/library/trash/empty", dictOf("confirm" to "DELETE")), Pair(200, dictOf("did" to "empty")))
        assertEqual(empty.callArgs.args[0], "DELETE")
        for ((path, body) in listOf(Pair("/api/library/remove/plan", ids), Pair("/api/library/remove/batch/plan", items))) {
            assertEqual(ask("POST", path, body, "Cf_Ray" to "1")[0], 403, path)
        }
        assertEqual(Pair(plan.callCount, planMany.callCount), Pair(1, 1))
        for (bad in listOf(dictOf("items" to "x"), dictOf("items" to mutableListOf(1)), dictOf())) {
            assertEqual(ask("POST", "/api/library/remove/batch", bad)[0], 400, bad)
        }
        assertEqual(removeMany.callCount, 1)
        assertEqual(json("POST", "/api/library/remove", dictOf("album_id" to "x")), Pair(400, dictOf("error" to "album_id and keep_id are numbers")))
        assertEqual(ask("POST", "/api/library/other", dictOf())[0], 404)
    }
}


/** `mock.patch.object(podcastrelay, "Reader", return_value=mock.MagicMock())`: one can be made without its publisher. What opens it, and its `close`. */
inline fun anEpisode(block: (Mock, Mock) -> Unit) {
    patch(podcastrelay, "_part", returnValue = podcastrelay._Came(answered("a"), 9, 10, "")) { part -> patch(
        podcastrelay, "_take", returnValue = b("\u00ff\u00fb\u0090")) { patch(
        podcastrelay, "_mind") { patch(
        podcastrelay.Reader::class, "close") { close ->
        block(part, close)
    } } } }
}


/** The files that are sent. */
class MusicTest : Base() {
    lateinit var sound: Path
    lateinit var track: Dict
    lateinit var soon: Mock

    override fun setUp() {
        super.setUp()
        sound = root / "a.flac"
        sound.writeBytes(bytes(0 until 100))
        track = dictOf("id" to 1, "path" to "x", "duration" to 10.0, "codec" to "flac", "sample_rate" to 44_100)
        patch(database, "getTrack", returnValue = track)
        patch(libraries, "resolve", returnValue = sound)
        soon = patch(waveform, "soon")
    }

    @Test fun test_a_smaller_copy_that_cannot_be_made() {
        for ((error, status) in listOf(Pair(FileNotFoundError(), 404), Pair(TimeoutError(), 503), Pair(OSError(28, "no room"), 500))) {
            subTest("error" to error) { patch(smaller, "size", returnValue = 9) { raises(smaller, "get", error) {
                val (got, h, _) = ask("GET", "/api/files/1.flac?small=1")
                assertEqual(Pair(got, h["Retry-After"]), Pair(status, if (status == 503) "5" else null))
            } } }
        }
        patch(smaller, "size", returnValue = 9) { patch(smaller, "get", returnValue = null) {
            assertEqual(ask("GET", "/api/files/1.flac?small=1")[0], 410)
        } }
    }

    @Test fun test_a_file_that_is_written_over_while_it_is_sent_is_cut_short() {
        patch(handler, "CHUNK", 10) { patch(files, "version", sideEffect = listOf("v1", "v2")) {
            val cut = assertRaises<http.client.IncompleteRead> {
                ask("GET", "/api/files/1.flac")
            }
            assertEqual(cut.partial, b(""))
        } }
    }

    @Test fun test_what_a_stream_says_when_there_is_none() {
        for ((error, status, after) in listOf(
            Triple(FileNotFoundError(), 404, null),
            Triple(OSError(""), 503, "5"),
            Triple(streamed.No(), 410, null),
        )) {
            subTest("error" to error) { raises(sound, "stat", error) {  // what making a Copy begins with
                val (got, h, _) = ask("GET", "/api/files/1.flac?stream=1")
                assertEqual(Triple(got, h["Retry-After"], h["Content-Length"]), Triple(status, after, "0"))
            } }
        }
        aCopy {
            for ((error, status) in listOf(Pair(streamed.No(), 410), Pair(streamed.NotNow(), 503), Pair(OSError(""), 503))) {
                raises(streamed, "_whole", error) { whole ->  // and a Reader
                    assertEqual(ask("GET", "/api/files/1.flac?stream=1")[0], status)
                    whole.assertCalledOnce()
                }
            }
        }
        patch(libraries, "resolve", returnValue = null) {
            assertEqual(ask("GET", "/api/files/1.flac?stream=1")[0], 404)
        }
    }

    /** `mock.patch.object(streamed, "Copy", return_value=...)`: one can be made of the track. */
    inline fun aCopy(block: () -> Unit) {
        track["size"] = sound.stat().stSize; track["mtime"] = sound.stat().stMtime
        patch(streamed, "ready", returnValue = true) { patch(streamed, "encoder", returnValue = "e") { patch(smaller, "size", returnValue = 9) { patch(smaller, "DIR", root / "smaller") {
            block()
        } } } }
    }

    @Test fun test_a_stream_that_ends_early_closes_the_connection() {
        aCopy {
            val copy = streamed.Copy(track, sound)
            copy.path.parent.mkdir()
            copy.path.writeBytes(b("x".repeat(10)))  // all that there is of it, and nobody makes more
            patch(streamed, "_whole", returnValue = true) {
                val cut = assertRaises<http.client.IncompleteRead> {
                    ask("GET", "/api/files/1.flac?stream=1")
                }
                assertEqual(cut.partial, b("x".repeat(10)))
            }
        }
        soon.assertNotCalled()
    }

    @Test fun test_an_episode_turned_off_meanwhile_or_that_cannot_be_had() {
        val f = podcastrelay.File("a", "a", 10, "", "audio/mpeg", "v")
        patch(
            podcasts, "isOne", returnValue = true) { patch(
            podcasts, "address", returnValue = "a") { patch(
            podcastrelay, "file", returnValue = f) { anEpisode { part, close -> patch(
            podcasts, "ready", returnValue = false) {
            assertEqual(ask("GET", "/media/5.mp3")[0], 404)
            close.assertCalledOnceWith()
            part.sideEffect = podcastrelay.Failed(503)
            val (got, h, _) = ask("GET", "/media/5.mp3")
            assertEqual(Pair(got, h["Retry-After"]), Pair(503, "5"))
        } } } } }
    }

    @Test fun test_the_peek_that_finds_a_listener_gone() {
        val (ours, theirs) = socket.socketpair()
        addCleanup { ours.close() }
        val h = Handler()
        h.wfile = io.BytesIO(); h.connection = ours
        h._stillThere()  // nothing to read: there
        theirs.sendall(b("next request"))
        h._stillThere()  // something to read, which stays
        assertEqual(ours.recv(100), b("next request"))
        theirs.close()
        assertRaises<ConnectionResetError> {
            h._stillThere()
        }
        patch(sys, "getPlatform", returnValue = "win32") {  // Windows
            h._stillThere()
        }
    }

    @Test fun test_a_seek_is_corrected_only_when_the_renderers_byte_is_off() {
        val h = Handler()
        patch(config, "DEBUG_MEDIA", true) { patch(seektime, "byteAt", returnValue = Pair(40, 2.0)) { byteAt ->
            for ((landing, want) in listOf(Pair(null, 70), Pair(2.5, 70), Pair(50.0, 40))) {
                patch(seektime, "timeOfByte", returnValue = landing) {
                    seektime.hint(1, 2.0)
                    assertEqual(h._correctedStart(sound, 1, 70, 10.0), want, landing)
                }
            }
            assertIn("media seek corrected: bytes 70 (50.0s) -> 40 (2.0s) for 2.0s", log())
            for (error in listOf(seektime.SeekError("damaged"), OSError(), ValueError())) {
                byteAt.sideEffect = error
                patch(seektime, "timeOfByte", returnValue = 50.0) {
                    seektime.hint(1, 2.0)
                    assertEqual(h._correctedStart(sound, 1, 70, 10.0), 70, "the request as it is")
                }
            }
        } }
    }

    @Test fun test_a_seek_by_time() {
        val header = dictOf("TimeSeekRange.dlna.org" to "npt=0:00:02.5-")
        patch(config, "DEBUG_MEDIA", true) { patch(seektime, "byteAt", returnValue = Pair(40L, 2.0)) { byteAt ->
            val (status, h, said) = ask("GET", "/media/1.flac", *header.pairs)
            byteAt.assertCalledOnceWith(sound, 2.5, 10.0)
            assertEqual(Triple(status, h["TimeSeekRange.dlna.org"], said), Triple(200, "npt=2.000-10.000/10.000 bytes=40-99/100", bytes(40 until 100)))
            assertIn("media time seek -> npt=2.000", log())
            assertIn("TimeSeekRange=npt=0:00:02.5-", log())
            track["duration"] = null
            assertEqual(ask("GET", "/media/1.flac", *header.pairs).second["TimeSeekRange.dlna.org"], "npt=2.000-*/* bytes=40-99/100")
            byteAt.returnValue = Pair(100L, 2.0)
            assertEqual(ask("GET", "/media/1.flac", *header.pairs)[0], 416, "past the end")
            for ((error, words) in listOf(Pair(OSError(5, "Input/output error"), "Input/output error"), Pair(seektime.SeekError("damaged"), "damaged"))) {
                byteAt.sideEffect = error
                assertEqual(ask("GET", "/media/1.flac", *header.pairs)[0], 416)
                assertIn("time seek failed (.flac): $words", log())
            }
            assertNotIn(str(root), log())
        } }
        patch(config, "DLNA_TIME_SEEK", false) { patch(seektime, "byteAt") { byteAt ->
            assertEqual(ask("GET", "/media/1.flac", *header.pairs)[2], bytes(0 until 100))
            byteAt.assertNotCalled()
        } }
    }

    @Test fun test_ranges() {
        for ((asked, status, said) in listOf(
            Triple("bytes=10-19", 206, bytes(10 until 20)),
            Triple("bytes=90-500", 206, bytes(90 until 100)),
            Triple("bytes=-5", 206, bytes(95 until 100)),
            Triple("bytes=-", 200, bytes(0 until 100)),
            Triple("pages=1", 200, bytes(0 until 100)),
            Triple("bytes=100-", 416, b("")),
            Triple("bytes=20-10", 416, b("")),
        )) {
            subTest("asked" to asked) {
                val (got, h, body) = ask("GET", "/media/1.flac", "Range" to asked)
                assertEqual(Pair(got, body), Pair(status, said))
                if (status == 416) {
                    assertEqual(h["Content-Range"], "bytes */100")
                }
            }
        }
    }

    @Test fun test_a_file_that_got_shorter_is_cut_short() {
        val longer = sound.stat().with(200)
        patch(sound, "stat", returnValue = longer) { patch(handler, "STANDS_STILL", 1) {
            assertRaises<http.client.IncompleteRead> {
                ask("GET", "/media/1.flac")
            }
        } }
    }
}


class MoreReadsTest : Base() {
    @Test fun test_a_picture_of_the_library_says_what_it_is() {
        val jpg = root / "a.jpg"
        jpg.writeBytes(b("jpg"))
        patch(art, "artPath", returnValue = jpg) { patch(otherserver, "cover") { other ->
            val (_, h, said) = ask("GET", "/art/a.jpg")
            assertEqual(Triple(h["Content-Type"], h["Cache-Control"], said), Triple("image/jpeg", "public, max-age=31536000, immutable", b("jpg")))
            other.assertNotCalled()
        } }
    }

    @Test fun test_the_picture_of_a_candidate_asked_by_head() {
        patch(covers, "fetchImage", returnValue = Pair("image/png", PNG)) { fetch ->
            val (status, h, said) = ask("HEAD", "/api/covers/image?u=https://archive.org/x")
            assertEqual(Triple(status, h["Content-Length"], said), Triple(200, str(len(PNG)), b("")))
            fetch.assertCalledOnceWith("https://archive.org/x")
        }
    }

    @Test fun test_the_servers_log_is_for_an_admin_at_home() {
        patch(serverlog, "everything", returnValue = b("line\u000a")) { allOf -> patch(serverlog, "last", returnValue = dictOf("lines" to mutableListOf<Any?>())) {
            assertEqual(json("GET", "/api/log"), Pair(200, dictOf("lines" to mutableListOf<Any?>())))
            for ((method, body) in listOf(Pair("GET", b("line\u000a")), Pair("HEAD", b("")))) {
                val (status, h, said) = ask(method, "/api/log/file")
                assertEqual(listOf(status, h["Content-Length"], h["Cache-Control"], said), listOf(200, "5", "no-store", body))
                assertIn("attachment; filename=", h["Content-Disposition"])
            }
            allOf.resetMock()
            for (path in listOf("/api/log", "/api/log/file")) {
                assertEqual(ask("GET", path, *AWAY.pairs)[0], 403, path)
                patch(admins, "may", returnValue = false) {
                    assertEqual(json("GET", path)[1]["admin"], true, path)
                }
            }
            allOf.assertNotCalled()
        } }
    }

    @Test fun test_an_episode_without_any_outline_yet() {
        patch(podcasts, "isOne", returnValue = true) { patch(episodewave, "get", returnValue = null) {
            patch(episodewave, "part", returnValue = null) {
                assertEqual(ask("GET", "/api/tracks/7/waveform?part=1")[0], 404)
            }
            patch(episodewave, "get", returnValue = dictOf("points" to mutableListOf(2))) {
                assertEqual(json("GET", "/api/tracks/7/waveform"), Pair(200, dictOf("points" to mutableListOf(2))))
            }
        } }
    }

    @Test fun test_the_outline_of_a_track() {
        val f = root / "a.flac"
        patch(
            config, "WAVEFORM", true) { patch(
            database, "getTrack", returnValue = dictOf("path" to "p", "duration" to 3)) { patch(
            libraries, "resolve", returnValue = f) {
            patch(waveform, "get", returnValue = dictOf("points" to mutableListOf(1))) { get ->
                assertEqual(json("GET", "/api/tracks/1/waveform"), Pair(200, dictOf("points" to mutableListOf(1))))
                get.assertCalledOnceWith(f, 3, false)
            }
            patch(waveform, "get", returnValue = null) {
                assertEqual(ask("GET", "/api/tracks/1/waveform")[0], 404)
            }
        } } }
    }

    @Test fun test_another_server_is_told_nothing_of_a_third() {
        val pl = aPlayer()
        pl.other = null
        patch(pl, "glance", returnValue = dictOf("state" to "playing"))
        patch(player, "zoneFor", returnValue = pl) {
            assertNotIn("external", json("GET", "/api/player", otherserver.FROM.replace("-", "_") to "x")[1])
        }
    }

    @Test fun test_what_the_renderers_list_says_of_each() {
        val known = aDevice("uuid:known")
        val out = dictOf("renderers" to mutableListOf(dictOf("udn" to "uuid:known"), dictOf("udn" to "uuid:gone"), dictOf("udn" to "uuid:group", "rooms" to mutableListOf("a"))))
        val pl = aPlayer()
        patch(pl, "_busy", returnValue = true)
        patch(
            renderers, "status", returnValue = out) { patch(
            renderers, "get", sideEffect = { udn: Any? -> if (udn == "uuid:gone") null else if (udn == "uuid:group") aDevice("uuid:group") else known }) { patch(
            player, "powers", returnValue = mapOf("uuid:known" to "on")) { patch(
            player, "existingZone", sideEffect = { udn: Any? -> if (udn == "uuid:known") pl else null }) { patch(
            capabilities, "lookSoon") { patch(
            capabilities, "of", returnValue = dictOf("volume" to "")) { patch(
            certified, "of", returnValue = dictOf("model" to "m")) { patch(
            certified, "ask", returnValue = true) { patch(
            devicetest, "last", returnValue = null) {
            val (here, gone, group) = json("GET", "/api/renderers")[1]["renderers"]
            val away = json("GET", "/api/renderers", *AWAY.pairs)[1]["renderers"][0]
            assertEqual(
                listOf(here["capabilities"], here["certified"], here["ask_test"], here["power"], here["playing"]), listOf(dictOf("volume" to ""), dictOf("model" to "m"), true, "on", true),
            )
            assertEqual(listOf(gone["capabilities"], gone["certified"], gone["ask_test"], gone["power"], gone["playing"]), listOf(dictOf(), null, false, "", false))
            assertFalse(group["ask_test"], "a group is not tested")
            assertFalse(away["ask_test"], "a device is tested from home only")
        } } } } } } } } }
    }

    @Test fun test_the_backups_status_away_keeps_the_words_of_errors_at_home() {
        val status = dictOf("running" to true, "error" to "", "drive_error" to "File exists: /secret", "last_name" to "x.zip")
        patch(
            backup, "status", returnValue = status) { patch(
            backup, "settings", returnValue = dictOf("dir" to "/secret")) { patch(
            gdrive, "state", returnValue = dictOf()) {
            val said = json("GET", "/api/backup", *AWAY.pairs)[1]
            assertEqual(said["status"], dictOf("running" to true, "error" to "", "drive_error" to "it failed: see it at home"))
            assertNotIn("secret", json.dumps(said))
        } } }
    }
}


class EventsTest : Base() {
    @Test fun test_what_plays_is_sent_and_home_has_its_places() {
        val pl = aPlayer()
        patch(pl, "glance", returnValue = dictOf("state" to "paused"))

        fun stream(glance: () -> Dict, write: (ByteArray) -> Unit, _every: Double) {
            write(json.dumps(glance()).encode())
        }

        patch(player, "zoneFor", returnValue = pl) { patch(events, "stream", ::stream) {
            for (headers in listOf(dictOf(), AWAY)) {
                val (status, h, said) = ask("GET", "/api/events", *headers.pairs)
                assertEqual(Pair(status, h["Content-Type"]), Pair(200, "text/event-stream; charset=utf-8"))
                assertEqual(json.loads(said)["state"], "paused")
            }
            patch(events, "enter", returnValue = false) { patch(events, "leave") { leave ->
                assertEqual(json("GET", "/api/events"), Pair(503, dictOf("error" to "too many clients listen already")))
                leave.assertNotCalled()
            } }
            val (status, _, said) = ask("HEAD", "/api/events")
            assertEqual(Pair(status, said), Pair(200, b("")))
        } }
    }

    @Test fun test_home_stops_being_told_once_outside_has_its_own_port() {
        fun stream(glance: () -> Dict, write: (ByteArray) -> Unit, _every: Double) {
            write(b("began"))
            patch(access, "elsewhere", returnValue = true) {
                glance()
            }
            write(b("more"))
        }

        patch(player, "zoneFor", returnValue = aPlayer()) { patch(events, "stream", ::stream) {
            assertEqual(ask("GET", "/api/events").short, Pair(200, b("began")))
        } }
    }
}


class MorePlayerTest : Base() {
    lateinit var pl: player.Player
    lateinit var playEpisode: Mock
    lateinit var add: Mock

    override fun setUp() {
        super.setUp()
        pl = aPlayer()
        playEpisode = patch(pl, "playEpisode", returnValue = dictOf("did" to "play_episode"))
        add = patch(pl, "add", returnValue = dictOf("did" to "add"))
        patch(player, "zoneFor", returnValue = pl)
    }

    @Test fun test_an_episode_from_a_place_and_tracks_added() {
        assertEqual(json("POST", "/api/player/play", dictOf("episode" to 3, "at" to 12))[1], dictOf("did" to "play_episode"))
        playEpisode.assertCalledOnceWith(3, false, 12)
        json("POST", "/api/player/play", dictOf("episode" to 4, "from_start" to true))
        playEpisode.assertCalledWith(4, true, null)
        patch(podcasts, "toQueue", returnValue = Triple(listOf(1L, 2L), 0, null)) { queue ->
            assertEqual(json("POST", "/api/player/queue/add", dictOf("track_ids" to mutableListOf(1, 2)))[1], dictOf("did" to "add"))
            queue.assertCalledOnceWith(listOf(1, 2))
        }
        add.assertCalledOnceWith(listOf(1, 2), "end")
        patch(playlists, "toPlay", returnValue = Pair(listOf(7L), 0)) { listed ->
            json("POST", "/api/player/queue/add", dictOf("playlist" to "p", "where" to "next"))
            listed.assertCalledOnceWith("p", null)
        }
        add.assertCalledWith(listOf(7), "next")
    }

    @Test fun test_a_switch_and_levelling_without_a_player() {
        patch(player, "switchPodcasts", returnValue = dictOf("on" to true)) { switch ->
            assertEqual(json("POST", "/api/settings/podcasts", dictOf("on" to true)), Pair(200, dictOf("on" to true)))
            switch.assertCalledOnceWith(true)
        }
        patch(levelling, "setEnabled") { enabled -> patch(player, "existingZone", returnValue = null) {
            assertEqual(ask("POST", "/api/renderers/levelling", dictOf("udn" to "uuid:a", "on" to false))[0], 200)
            enabled.assertCalledOnceWith("uuid:a", false)
        } }
    }
}


class DeviceArtTest : Base() {
    lateinit var url: Mock

    override fun setUp() {
        super.setUp()
        patch(player, "zoneFor", returnValue = aPlayer())
        url = patch(player, "nowArtUrl", returnValue = "http://10.0.0.20/a.png")
        handler._artCache.clear()
        addCleanup { handler._artCache.clear() }
    }

    @Test fun test_it_is_fetched_once() {
        patch(device, "picture", returnValue = Pair("image/png", PNG)) { fetch ->
            assertEqual(ask("GET", "/api/player/art").short, Pair(200, PNG))
            val (status, h, said) = ask("HEAD", "/api/player/art")
            assertEqual(Triple(status, h["Content-Length"], said), Triple(200, str(len(PNG)), b("")))
            fetch.assertCalledOnceWith("http://10.0.0.20/a.png", handler.MAX_ART_BYTES)
        }
    }

    @Test fun test_none_that_is_too_big_or_cannot_be_fetched() {
        patch(handler, "MAX_ART_BYTES", 10) { patch(device, "picture", returnValue = Pair("image/png", PNG)) { fetch ->
            assertEqual(ask("GET", "/api/player/art")[0], 404)
            fetch.assertCalledOnce()
        } }
        for (error in listOf(OSError("refused"), ValueError("no host"))) {
            patch(device, "picture", sideEffect = error) {
                assertEqual(ask("GET", "/api/player/art")[0], 404)
            }
        }
        assertEqual(handler._artCache, dictOf())
    }

    /** This very machine, a name that leads home, a file, nothing. */
    @Test fun test_nobody_else_is_asked() {
        patch(device, "picture") { home -> patch(outward, "_lookUp", returnValue = listOf("192.168.1.1")) { patch(outward, "_dial") { dial ->
            for (address in listOf("http://127.0.0.1:80/a.png", "http://localhost:80/a.png", "http://[::1]:80/a.png", "https://pod.example/a.png", "file:///etc/hosts", "//x/a", "")) {
                subTest(address) {
                    url.returnValue = address
                    assertEqual(ask("GET", "/api/player/art")[0], 404)
                }
            }
            home.assertNotCalled()
            dial.assertNotCalled()
        } } }
        assertEqual(handler._artCache, dictOf())
    }

    @Test fun test_from_the_internet_as_all_pictures() {
        url.returnValue = "http://covers.example/a.png"
        fun said(vararg h: Pair<String, String>) = http.client.HTTPMessage().also { m -> h.forEach { (k, v) -> m[k] = v } }
        for ((answer, wanted) in listOf(
            Pair(Triple(200, said("Content-Type" to "image/png"), PNG), 200),
            Pair(Triple(404, said("Content-Type" to "image/png"), PNG), 404),
            Pair(Triple(200, said(), PNG), 404),
            Pair(Triple(200, said("Content-Type" to "image/png"), b("GIF")), 404),
        )) {
            patch(outward, "fetch", returnValue = answer) { fetch ->
                assertEqual(ask("GET", "/api/player/art")[0], wanted)
                fetch.assertCalledOnce()
                assertEqual(fetch.callArgs.args[1], outward.COVER)
            }
            handler._artCache.clear()
        }
        patch(config, "METADATA_ONLINE", false) { patch(outward, "fetch") { fetch ->
            assertEqual(ask("GET", "/api/player/art")[0], 404)
            fetch.assertNotCalled()
        } }
        patch(outward, "fetch", sideEffect = outward.Refused("address")) {
            assertEqual(ask("GET", "/api/player/art")[0], 404)
        }
    }
}


class MoreMusicTest : Base() {
    lateinit var sound: Path

    override fun setUp() {
        super.setUp()
        sound = root / "a.flac"
        sound.writeBytes(bytes(0 until 100))
        patch(database, "getTrack", returnValue = dictOf("id" to 1, "path" to "x", "duration" to 10.0, "codec" to "flac", "sample_rate" to 44_100))
        patch(libraries, "resolve", returnValue = sound)
        patch(waveform, "soon")
    }

    @Test fun test_a_smaller_copy_is_sent_whole() {
        val copy = root / "copy.m4a"
        copy.writeBytes(b("small".repeat(4)))
        patch(smaller, "size", returnValue = 9) { patch(smaller, "get", returnValue = copy) { patch(handler, "CHUNK", 7) {
            val (status, h, said) = ask("GET", "/api/files/1.flac?small=1")
            assertEqual(Triple(status, h["Content-Type"], said), Triple(200, "audio/mp4", b("small".repeat(4))))
        } } }
    }

    @Test fun test_there_is_no_stream_of_an_episode() {
        patch(podcasts, "isOne", returnValue = true) { patch(streamed, "ready") { copy ->  // what making a Copy asks
            assertEqual(ask("GET", "/api/files/5.mp3?stream=1")[0], 410)
            assertEqual(ask("GET", "/api/files/../x?stream=1")[0], 404, "no number, no file")
            copy.assertNotCalled()
        } }
    }

    @Test fun test_an_episode_is_passed_on() {
        fun pieces(reader: podcastrelay.Reader): Sequence<ByteArray> {
            reader.at = 10
            return sequenceOf(b("0123456789"))
        }

        patch(
            podcasts, "isOne", returnValue = true) { patch(
            podcasts, "address", returnValue = "a") { patch(
            podcasts, "ready", returnValue = true) { patch(
            podcastrelay, "file", returnValue = podcastrelay.File("a", "a", 10, "", "audio/mpeg", "v")) { anEpisode { _, close -> patch(
            podcastrelay.Reader::class, "pieces", ::pieces) { patch(podcastrelay.Reader::class, "exit", returnValue = false) {
            val (status, h, said) = ask("GET", "/media/5.mp3")
            assertEqual(listOf(status, h["Content-Type"], h["ETag"], said), listOf(200, "audio/mpeg", "\"v\"", b("0123456789")))
            close.assertNotCalled()
        } } } } } } }
    }

    @Test fun test_without_debugging_a_seek_is_corrected_in_silence() {
        patch(
            config, "DEBUG_MEDIA", false) { patch(
            seektime, "timeOfByte", returnValue = 9.0) { patch(
            seektime, "byteAt", returnValue = Pair(40L, 2.0)) {
            seektime.hint(1, 2.0)
            val (status, h, _) = ask("GET", "/media/1.flac", "Range" to "bytes=70-")
            assertEqual(Pair(status, h["Content-Range"]), Pair(206, "bytes 40-99/100"))
            assertEqual(ask("GET", "/media/1.flac", "TimeSeekRange.dlna.org" to "npt=2-")[0], 200)
            for ((headers, want) in listOf(Pair("bytes=70-90", "bytes 70-90/100"), Pair("bytes=0-", "bytes 0-99/100"))) {
                seektime.hint(1, 2.0)
                assertEqual(ask("GET", "/media/1.flac", "Range" to headers).second["Content-Range"], want, "only a seek's own request")
            }
        } } }
        seektime.takeHint(1)
        assertNotIn("media ", log().replace("GET    /media", ""))
    }
}


class LastAnswersTest : Base() {
    @Test fun test_the_end_waits_for_a_post_that_is_being_answered() {
        val inside = threading.Event(); val go = threading.Event()

        fun slow(h: Handler): Any? {
            inside.set()
            go.wait(5)
            return h.sendJson(dictOf())
        }

        patch(Handler::class, "_post", ::slow) {
            val asking = threading.Thread(target = { ask("POST", "/api/scan", dictOf()) })
            asking.start()
            assertTrue(inside.wait(5))
            assertFalse(handler.lastAnswers(0.05))
            go.set()
            assertTrue(handler.lastAnswers(5.0))
            asking.join()
        }
    }
}


class ServerTest : TestCase() {
    @Test fun test_who_leaves_in_the_middle_is_not_said_and_anything_else_is_said_without_its_words() {
        val s = Server(Pair("127.0.0.1", 0), ::Handler, bindAndActivate = false)
        addCleanup { s.serverClose() }
        for ((error, said) in listOf(Pair(ConnectionResetError(), 0), Pair(BrokenPipeError(), 0), Pair(ValueError("the title of a song"), 1))) {
            patch(builtins, "print") { out ->
                try {
                    throw error
                } catch (e: Exception) {
                    sys.handling(e) { s.handleError(null, Pair("", 0)) }
                }
                assertEqual(out.callCount, said, error)
                if (said != 0) {
                    assertNotIn("song", out.callArgs.args[0])
                    assertIn("ValueError", out.callArgs.args[0])
                }
            }
        }
    }
}
