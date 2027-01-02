/** The music of another wax-player on the same device (server/otherserver.py): shown in full, led by its owner. */
package test_otherserver

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

val JPEG = b("\u00ff\u00d8\u00ff\u00e0") + ByteArray(40)
val HASH = "0123456789abcdef"


/** What the other server answers, and what it was asked and told. */
class Their {
    val asked: MutableList<Triple<String, String?, String?>> = sharedList()
    val told: MutableList<Triple<String, String?, Any?>> = sharedList()
    @Volatile var refuses = ""
    @Volatile var raw = b("")
    val answers: MutableMap<String, Any?> = sharedMap()
}


/** The other server. */
class Theirs(val their: Their) : http.server.BaseHTTPRequestHandler() {
    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    fun answer(data: Any?, status: Int = 200) {
        val body = if (data is ByteArray) data else json.dumps(data).encode()
        sendResponse(status)
        sendHeader("Content-Length", str(len(body)))
        endHeaders()
        wfile.write(body)
    }

    override fun doGET() {
        if (path == "/api/player" && their.raw.isNotEmpty()) {
            wfile.write(their.raw)
            return
        }
        their.asked.add(Triple(path, headers["X-Wax-Zone"], headers["X-Wax-Relay"]))
        val found = their.answers[path]
        answer(if (found != null) found else dictOf("error" to "not found"), if (found != null) 200 else 404)
    }

    override fun doPOST() {
        val body = json.loads(rfile.read(int(headers["Content-Length"])))
        their.told.add(Triple(path, headers["X-Wax-Zone"], body))
        answer(if (their.refuses.isNotEmpty()) dictOf("error" to their.refuses) else dictOf(), if (their.refuses.isNotEmpty()) 409 else 200)
    }
}


fun track(number: Any?, title: Any?, vararg more: Pair<String, Any?>): Dict {
    return dictOf("id" to number, "title" to title, "artist" to "Artist", "album" to "Album", "album_id" to 7, "art_hash" to HASH, "duration" to 200, *more)
}


class OtherServerTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Triple<String, Path, Path>
    lateinit var dev: ScriptedRenderer
    lateinit var pl: player.Player
    lateinit var server: http.server.ThreadingHTTPServer
    lateinit var their: Their
    lateinit var base: String
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = Triple(config.PUBLIC_HOST, renderers.SETTINGS_FILE, config.DATA_DIR)
        config.PUBLIC_HOST = "10.0.0.1"; renderers.SETTINGS_FILE = root / "settings.json"; config.DATA_DIR = root
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 'aaaaaaaaaaaaaaaa')")
        for (n in listOf(1, 2)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        dev = ScriptedRenderer(udn = "uuid:shared")
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")
        pl = player.Player(poll = false)
        pl.select(dev.udn)

        their = Their()
        val answering = their
        server = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), { Theirs(answering) })
        threading.Thread(target = { server.serveForever() }, daemon = true).start()
        base = "http://127.0.0.1:${s(server.serverPort)}"
        their.answers["/api/hello"] = dictOf("app" to "wax-player", "api" to 1)
        otherserver._servers.clear(); otherserver._seen.clear(); otherserver._covers.clear()
        val home = patcher(otherserver, "_home", { host: String -> host })
        home.start()
        addCleanup { home.stop() }
    }

    override fun tearDown() {
        server.shutdown()
        server.serverClose()
        renderers._lock.hold {
            renderers._devices.remove(dev.udn)
        }
        val (PUBLIC_HOST_, SETTINGS_FILE_, DATA_DIR_) = saved; config.PUBLIC_HOST = PUBLIC_HOST_; renderers.SETTINGS_FILE = SETTINGS_FILE_; config.DATA_DIR = DATA_DIR_
        tmp.cleanup()
    }

    /** The other server plays this on the device. */
    fun plays(t: Dict, vararg state: Pair<String, Any?>): Any? {
        dev.uri = "$base/media/${s(t["id"])}.flac?e=5"; dev.transport = "PLAYING"; dev.rel = 60
        their.answers["/api/player"] = dictOf(
            "zone" to dev.udn, "external" to false, "playing" to true, "track" to t, "index" to 3, "queue_length" to 9, "queue_version" to 4,
            "has_next" to true, "has_previous" to true, "repeat" to "all", "shuffle" to false, "sleep" to null, *state,
        )
        pl._poll()
        return pl.state()
    }

    /** The device is followed all the same. */
    @Test fun test_an_answer_that_cannot_be_read_is_none() {
        for (raw in listOf(
            b("what?\r\n\r\n"),
            b("HTTP/1.0 200 OK\r\nContent-Length: 900\r\n\r\n{"),
            b("HTTP/1.0 200 OK\r\n\r\n" + "[".repeat(100_000)),
            b("HTTP/1.0 500 No\r\n\r\n"),
        )) {
            subTest("raw" to raw.cut(0, 40)) {
                their.raw = b("")
                assertEqual(plays(track(12, "Elsewhere"))["track"]["title"], "Elsewhere")
                their.raw = raw
                dev.rel = 75
                pl._poll()
                assertEqual(pl.position, 75)
                assertRaises<otherserver.Away> {
                    otherserver._ask(base, "/api/player")
                }
                otherserver._seen.clear()
            }
        }
    }

    /** How many it takes depends on the Python. */
    @Test fun test_brackets_without_end() {
        patch(json, "loads", sideEffect = RecursionError()) { assertRaises<otherserver.Away> {
            otherserver._ask(base, "/api/hello")
        } }
    }

    @Test fun test_a_track_we_have_is_shown_as_ours() {
        userdata.setLike("track", 2L, true)
        val s = plays(track(894, "Song 2"))
        assertEqual(listOf(s["track"]["id"], s["track"]["album_id"], s["track"]["art_hash"], s["track"]["liked"]), listOf(2, 1, "aaaaaaaaaaaaaaaa", true))
        assertEqual(listOf(s["external"], s["playing"], s["now"], s["position"]), listOf(false, true, null, 60))
        assertEqual(listOf(s["index"], s["queue_length"], s["repeat"], s["has_next"]), listOf(3, 9, "all", true), "the queue is theirs")
        assertIsNotNone(s["clock"], "the needles know where the music is")
        assertIn(Triple("/api/player", dev.udn, "1"), their.asked)
    }

    /** What the file is that plays: theirs, as they say it. Ours of the same name can be another file. */
    @Test fun test_what_their_file_is() {
        database.conn().execute("UPDATE tracks SET codec = 'mp3', sample_rate = 44100, bits = 0")
        fun file(s: Any?) = listOf(s["track"]["codec"], s["track"]["sample_rate"], s["track"]["bits"], s["as_it_is"])
        val flac = arrayOf("codec" to "flac", "sample_rate" to 96000, "bits" to 24)
        for (title in listOf("Song 2", "Elsewhere")) {
            assertEqual(file(plays(track(894, title, *flac))), listOf("flac", 96000, 24, true), title)
            assertEqual(file(plays(track(894, title))), listOf("", 0, 0, true), "an older server does not say")
            assertEqual(file(plays(track(894, title, "codec" to "<b>", "sample_rate" to 96000, "bits" to -4))), listOf("", 0, 0, true), "no word of a codec")
            assertEqual(file(plays(track(894, title, "codec" to "flac", "sample_rate" to "x", "bits" to -4))), listOf("flac", 0, 0, true))
        }
    }

    @Test fun test_one_we_do_not_have_brings_its_waveform_its_levels_and_its_cover() {
        val s = plays(track(12, "Elsewhere"))
        val number = s["track"]["id"]
        assertGreaterEqual(number, otherserver.FOREIGN)
        assertEqual(Triple(s["track"]["title"], s["track"]["art_hash"], s["external"]), Triple("Elsewhere", HASH, false))
        their.answers.putAll(dictOf(
            "/api/tracks/12/waveform" to dictOf("duration" to 200, "points" to mutableListOf(1, 2, 3), "more" to "x"),
            "/api/tracks/12/meters" to dictOf("rate" to 20, "duration" to 200, "frames" to 1, "levels" to "AAAA"),
            "/art/$HASH-300.jpg" to JPEG,
            "/art/$HASH-800.jpg" to b("<svg onload=alert(1)>"),
        ))
        assertEqual(otherserver.waveform(long(number)), dictOf("duration" to 200.0, "points" to mutableListOf(1, 2, 3)))
        assertEqual(otherserver.levels(long(number))["levels"], "AAAA")
        assertEqual(otherserver.cover("$HASH-300.jpg"), JPEG)
        assertIsNone(otherserver.cover("$HASH-800.jpg"), "not a picture")
        assertIsNone(otherserver.cover("aaaaaaaaaaaaaaaa-300.jpg"), "nobody has it")
        assertIsNone(otherserver.waveform(long(otherserver.FOREIGN * 9 + 1)), "no such server")
    }

    @Test fun test_the_buttons_go_to_its_owner() {
        plays(track(894, "Song 2"))
        dev.calls.clear()
        val line = otherserver.FOREIGN + 7  // as we show it
        for ((command, body) in listOf("next" to dictOf(), "pause" to dictOf("x" to 1), "queue/jump" to dictOf("pos" to 2, "entry" to line), "queue/jump" to dictOf("pos" to 2))) {
            pl.tellOther(command, body)
        }
        val s = pl.tellOther("seek", dictOf("position" to 90))!!
        assertEqual(
            their.told,
            listOf(
                Pair("next", dictOf()), Pair("pause", dictOf()), Pair("queue/jump", dictOf("pos" to 2, "entry" to 7)), Pair("queue/jump", dictOf("pos" to 2)), Pair("seek", dictOf("position" to 90))).map { (c, b) -> Triple("/api/player/${s(c)}", dev.udn, b) },
        )
        assertFalse(setOf("Next", "Pause", "Seek", "Play", "Stop").intersect(dev.calls.toSet()), "the device hears it from its owner only")
        assertEqual(round(s["position"] as Double), 90, "where it goes, not where the device still is")
        assertIsNone(pl.tellOther("volume", dictOf("volume" to 3)), "the volume is the device's")
        assertRaisesRegex<UpnpError>("a queue of its own") {
            pl.tellOther("queue/add", dictOf("track_ids" to mutableListOf(1)))
        }
        their.refuses = "end of the queue"
        assertRaisesRegex<UpnpError>("end of the queue") {
            pl.tellOther("next", dictOf())
        }
    }

    @Test fun test_a_jump_is_a_seek_there() {
        plays(track(894, "Song 2"))
        their.told.clear()
        val at = pl.position
        for (by in listOf(30, 30, -10)) {
            pl.tellOther("jump", dictOf("seconds" to by))
        }
        assertEqual(their.told.map { (p, _, _) -> p }, List(3) { "/api/player/seek" }, "a server from before has no jump")
        val theres = listOf(30, 60, 50)
        assertEqual(their.told.size, theres.size)  // zip(strict=True)
        for ((told, there) in their.told.zip(theres)) {
            val (_, _, body) = told
            assertAlmostEqual(body["position"] as Number, at + there, delta = 1.5)
        }
    }

    @Test fun test_a_jump_in_their_next_track() {
        plays(track(894, "Song 2"))
        pl.tellOther("seek", dictOf("position" to 190))
        plays(track(895, "Song 3"))
        their.told.clear()
        pl.tellOther("jump", dictOf("seconds" to 30))
        assertLess(their.told[0].third["position"] as Number, 60 + dev.rel, "not from the place in the one before")
    }

    @Test fun test_its_listens_are_not_counted_here() {
        plays(track(894, "Song 2"))
        pl._lastPoll -= 3
        pl._poll()
        assertEqual(database.query("SELECT * FROM u.listens /* every profile */"), listOf<Any?>())
    }

    @Test fun test_the_queue_is_theirs() {
        plays(track(894, "Song 2"))
        their.answers["/api/player/queue"] = dictOf(
            "index" to 1, "version" to 4,
            "items" to mutableListOf(dictOf("pos" to 0, "entry" to 5, "current" to false, *track(12, "Elsewhere").pairs), dictOf("pos" to 1, "entry" to 6, "current" to true, *track(894, "Song 2").pairs)),
        )
        val q = pl.queueView()
        assertEqual(
            items(q["items"]).map { i -> Triple(i["entry"], i["title"], i["current"]) },
            listOf(Triple(otherserver.FOREIGN + 5, "Elsewhere", false), Triple(otherserver.FOREIGN + 6, "Song 2", true)),
        )
        assertEqual(Pair(q["items"][1]["id"], q["version"]), Pair(2, pl.state()["queue_version"]))
        assertGreaterEqual(q["items"][0]["id"], otherserver.FOREIGN)
        assertEqual(pl.queueView(own = true)["items"], listOf<Any?>(), "another server asks for ours")
    }

    /** Both servers count their lines from 1. The music changed hands between the look and the tap. */
    @Test fun test_a_line_of_one_queue_is_never_taken_for_one_of_the_other() {
        plays(track(894, "Song 2"))
        their.answers["/api/player/queue"] = dictOf("index" to 0, "version" to 4, "items" to mutableListOf(dictOf("pos" to 1, "entry" to 0, "current" to false, *track(12, "Elsewhere").pairs)))
        assertEqual(pl.queueView()["items"][0]["entry"], 0, "an older one that gives no number")
        patch(pl, "_baseUrl", { "http://10.0.0.1:8780" }) {
            pl.playTracks(listOf(1L, 2L), 0)
        }
        val ours = pl.queue[1].entry
        assertRaisesRegex<UpnpError>("no longer in the queue") {
            pl.remove(1, otherserver.FOREIGN + ours)
        }
        assertEqual(len(pl.queue), 2, "theirs was tapped, our music plays")
        plays(track(894, "Song 2"))
        their.told.clear()
        for (line in listOf(ours, otherserver.FOREIGN * 2 + ours)) {
            assertRaisesRegex<UpnpError>("no longer in the queue") {
                pl.tellOther("queue/remove", dictOf("pos" to 1, "entry" to line))
            }
        }
        assertEqual(their.told, listOf<Any?>(), "ours was tapped, or a third one's: theirs plays")
    }

    @Test fun test_our_own_music_takes_the_device() {
        plays(track(894, "Song 2"))
        assertIsNone(pl.tellOther("play", dictOf("track_ids" to mutableListOf(1))))
        var s: Any? = null
        patch(pl, "_baseUrl", { "http://10.0.0.1:8780" }) {
            s = pl.playTracks(listOf(1L), 0)
        }
        assertEqual(Triple(s["track"]["id"], s["queue_length"], s["external"]), Triple(1, 1, false))
        assertIsNone(pl.tellOther("next", dictOf()))
    }

    @Test fun test_between_two_tracks_and_when_it_is_gone() {
        plays(track(894, "Song 2"))
        dev.uri = "$base/media/895.flac"
        pl._poll()
        assertEqual(pl.state()["track"]["id"], 2, "the other server is not at the next track yet")
        pl.other!!.at -= otherserver.KEEP + 1
        pl._poll()
        val s = pl.state()
        assertEqual(Pair(s["external"], s["track"]), Pair(true, null), "another source, as before")
        plays(track(894, "Song 2"))
        dev.transport = "STOPPED"
        pl._poll()
        assertEqual(Pair(pl.state()["external"], pl.state()["track"]), Pair(false, null))
    }

    /** Two servers on one device: this one's minutes of quiet do not put it to sleep while the other one plays there. */
    @Test fun test_the_others_music_keeps_the_device_awake() {
        /** An hour of quiet is on the clock: is it sent to sleep now? */
        fun sleeps(quiet: Double? = time.time() - 3600.0): Boolean {
            return patch(streammagic, "known", returnValue = true) { patch(renderers, "idleSleep", returnValue = 20) { patch(pl, "goToSleep", returnValue = dictOf()) { slept ->
                pl._quietSince = quiet
                pl._sleepIfIdle()
                slept.called
            } } }
        }
        pl.connected = true  // the thread that asks the device says so, and there is none here
        plays(track(894, "Song 2"))
        assertFalse(sleeps(), "a track that we have too")
        plays(track(12, "Elsewhere"))
        assertFalse(sleeps(), "one that we do not have")
        assertEqual(pl._quietSince, null, "nothing is counted while it plays")
        their.raw = "HTTP/1.0 500 No\r\n\r\n".encode()
        pl.other!!.at -= otherserver.KEEP + 1
        otherserver._seen.clear()
        pl._poll()
        assertEqual(Pair(pl.external, pl.other), Pair(true, null))
        assertFalse(sleeps(), "that server cannot be asked any more, the device plays on")
        dev.transport = "STOPPED"
        pl._poll()
        assertFalse(sleeps(quiet = null), "the quiet begins only now")
        assertTrue(sleeps(), "nobody plays any more")
    }

    @Test fun test_only_a_wax_player_that_says_it_plays_this_here() {
        for (wrong in listOf(dictOf("zone" to "uuid:another"), dictOf("external" to true), dictOf("track" to null))) {
            pl.other = null
            assertIsNone(plays(track(894, "Song 2"), *wrong.pairs)["track"], wrong)
        }
        otherserver._seen.clear()
        their.answers["/api/hello"] = dictOf("app" to "something else", "api" to 1)
        their.asked.clear()
        assertIsNone(plays(track(894, "Song 2"))["track"])
        assertEqual(their.asked.map { a -> a.first }, listOf("/api/hello"), "nothing more is asked of it")
    }

    @Test fun test_words_of_another_kind_do_no_harm() {
        val s = plays(track(12, listOf("x"), "artist" to null, "art_hash" to "../../etc", "duration" to "long"), "repeat" to 5, "sleep" to "x", "index" to "a")
        assertEqual(Triple(s["track"]["title"], s["track"]["art_hash"], s["track"]["duration"]), Triple("", "", 0))
        assertEqual(Triple(s["repeat"], s["sleep"], s["index"]), Triple("off", null, 0))
    }
}


class AddressTest : TestCase() {
    @Test fun test_only_computers_of_the_home_network() {
        for (host in listOf("127.0.0.1", "8.8.8.8", "169.254.169.254", "0.0.0.0", "::1")) {
            assertIsNone(otherserver._home(host), host)
        }
        assertEqual(otherserver._home("192.168.1.20"), "192.168.1.20")
    }

    @Test fun test_only_a_file_of_a_wax_player() {
        assertEqual(otherserver._read("http://192.168.1.20:8780/media/894.flac?e=15"), Triple("192.168.1.20", 8780, 894L))
        for (uri in listOf("", "https://a/media/1.flac", "http://a:x/media/1.flac", "http://a/media/x.flac", "http://u@a/media/1.flac", "http://a/other/1.flac")) {
            assertIsNone(otherserver._read(uri), uri)
        }
    }
}


/** What another server says, field by field, and what happens when it says nothing or too much. */
class AnswersTest : TestCase() {
    lateinit var base: String
    lateinit var music: otherserver.Music
    val theirs = otherserver.FOREIGN + 12

    override fun setUp() {
        otherserver._servers.clear(); otherserver._seen.clear(); otherserver._covers.clear()
        base = "http://192.168.1.20:8780"
        music = otherserver.Music(base, "uuid:shared", dictOf(), false, true)
        otherserver._servers.add(base)
    }

    /** The other server answers this to everything: words, bytes or what goes wrong. */
    fun <T> says(answer: Any?, block: (Mock) -> T): T {
        if (answer is Throwable) {
            return patch(otherserver, "_request", sideEffect = answer) { asked -> block(asked) }
        }
        return patch(otherserver, "_request", returnValue = if (answer is ByteArray) answer else json.dumps(answer).encode()) { asked -> block(asked) }
    }

    @Test fun test_a_name_counts_only_by_the_address_it_leads_to() {
        for ((address, want) in listOf(Pair("192.168.1.5", "192.168.1.5"), Pair("8.8.8.8", null), Pair("127.0.0.1", null), Pair("not an address", null))) {
            patch(socket, "gethostbyname", returnValue = address) {
                assertEqual(otherserver._home("nas.local"), want, address)
            }
        }
        patch(socket, "gethostbyname", sideEffect = OSError()) {
            assertIsNone(otherserver._home("nas.local"))
        }
    }

    @Test fun test_an_address_without_a_host_or_a_port() {
        assertIsNone(otherserver._read("http:///media/1.flac"))
        assertEqual(otherserver._read("http://nas/media/1.flac"), Triple("nas", 80, 1))
        assertTrue(otherserver.isFile("http://nas/media/1.flac"))
        assertFalse(otherserver.isFile("http://nas/stream"))
    }

    @Test fun test_an_answer_too_long_or_of_another_kind_is_no_answer() {
        val (here, there) = socket.socketpair()
        addCleanup { there.close() }
        there.sendall(b("HTTP/1.1 200 OK\r\n\r\n"))
        val long = http.client.HTTPResponse(here)
        long.begin()
        patch(long, "read", { n: Int -> b("x".repeat(n)) }) { patch(otherserver._opener, "open", returnValue = long) { patch(otherserver, "MAX_BYTES", 10) {
            assertRaisesRegex<ValueError>("too long") {
                otherserver._request(base, "/api/hello")
            }
        } } }
        says(listOf(1)) { assertRaisesRegex<otherserver.Away>("not an answer") {
            otherserver._ask(base, "/api/hello")
        } }
    }

    @Test fun test_a_redirect_is_not_followed() {
        val asked = sharedList<String>()

        class Elsewhere : http.server.BaseHTTPRequestHandler() {
            override fun logMessage(format: String, vararg args: Any?) {
                // nothing
            }

            override fun doGET() {
                asked.add(path)
                sendResponse(302)
                sendHeader("Location", "/somewhere")
                sendHeader("Content-Length", "0")
                endHeaders()
            }
        }

        val server = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Elsewhere)
        addCleanup { server.serverClose() }
        addCleanup { server.shutdown() }
        threading.Thread(target = { server.serveForever() }, daemon = true).start()
        assertRaises<otherserver.Away> {
            otherserver._ask("http://127.0.0.1:${s(server.serverPort)}", "/api/hello")
        }
        assertEqual(asked, listOf("/api/hello"))
    }

    @Test fun test_a_server_that_does_not_answer_is_left_alone_for_a_while() {
        says(OSError("off")) { asked ->
            assertFalse(otherserver._isWax("http://192.168.1.21:8780"))
            assertFalse(otherserver._isWax("http://192.168.1.21:8780"))
            asked.assertCalledOnce()
        }
        assertEqual(otherserver._servers, listOf(base))
    }

    @Test fun test_a_server_known_before_keeps_its_place() {
        says(dictOf("app" to "wax-player", "api" to 1)) {
            assertTrue(otherserver._isWax(base))
        }
        assertEqual(otherserver._servers, listOf(base))
    }

    @Test fun test_only_the_address_of_a_computer_at_home_is_asked() {
        says(OSError()) { asked ->
            assertIsNone(otherserver.follow("uuid:shared", "http://8.8.8.8/media/1.flac", music))
            asked.assertNotCalled()
        }
    }

    @Test fun test_what_was_shown_before_holds_only_for_the_same_server_and_device_and_not_for_long() {
        val uri = "$base/media/1.flac"
        music.at = time.monotonic()
        patch(otherserver, "_isWax", returnValue = false) {
            assertIs(otherserver.follow("uuid:shared", uri, music), music)
            assertIsNone(otherserver.follow("uuid:other", uri, music))
            assertIsNone(otherserver.follow("uuid:shared", "http://192.168.1.99/media/1.flac", music))
            music.at -= otherserver.KEEP + 1
            assertIsNone(otherserver.follow("uuid:shared", uri, music))
        }
    }

    @Test fun test_an_address_that_is_no_file_of_a_wax_player_is_not_asked() {
        says(OSError()) { asked ->
            assertIsNone(otherserver.follow("uuid:shared", "http://192.168.1.20:8780/radio", music))
            asked.assertNotCalled()
        }
    }

    @Test fun test_a_line_of_a_third_server_is_not_passed_on() {
        otherserver._servers.add("http://192.168.1.30:8780")
        says(dictOf()) { asked ->
            assertRaisesRegex<UpnpError>("no longer in the queue") {
                otherserver.tell(music, "queue/remove", dictOf("pos" to 1, "entry" to otherserver.FOREIGN * 2 + 4))
            }
            asked.assertNotCalled()
        }
    }

    @Test fun test_a_wax_player_that_stops_answering() {
        music.at = time.monotonic()
        patch(otherserver, "_isWax", returnValue = true) { says(OSError("gone")) {
            assertIs(otherserver.follow("uuid:shared", "$base/media/1.flac", music), music)
        } }
        val (known, until) = otherserver._seen[base]!!
        assertFalse(known)
        assertGreater(until, time.monotonic())
    }

    @Test fun test_numbers_and_colours_of_another_kind_are_nothing() {
        for (bad in listOf(true, -1, 1e13, "5", null, float("nan"))) {
            assertEqual(otherserver._number(dictOf("x" to bad), "x"), 0.0, bad)
        }
        assertEqual(otherserver._color(dictOf("cover_color" to "#a1b2c3")), "#a1b2c3")
        assertEqual(otherserver._color(dictOf("cover_color" to "")), "")
        assertIsNone(otherserver._color(dictOf("cover_color" to "red;}")))
        assertEqual(otherserver._track(dictOf("disc_no" to 2))["disc_no"], 2)
    }

    @Test fun test_its_sleep_timer() {
        for ((said, want) in listOf(
            Pair(dictOf("after" to "album"), dictOf("after" to "album", "left" to null)),
            Pair(dictOf("after" to "x", "left" to 60), dictOf("after" to null, "left" to 60)),
            Pair(dictOf("left" to 0), dictOf("after" to null, "left" to 0)),
            Pair(dictOf("after" to "x"), null),
            Pair("soon", null),
        )) {
            assertEqual(otherserver._sleep(said), want, said)
        }
    }

    @Test fun test_only_so_many_covers_are_remembered() {
        patch(otherserver, "MOST_COVERS", 2) {
            for ((i, h) in listOf("a".repeat(16), "b".repeat(16), "a".repeat(16), "c".repeat(16)).withIndex()) {
                otherserver._numbered(base, dictOf("id" to i, "album_id" to 1, "art_hash" to h), null)
            }
        }
        assertEqual(otherserver._covers.keys.toList(), listOf("a".repeat(16), "c".repeat(16)), "the one not seen for longest goes")
    }

    @Test fun test_a_queue_that_cannot_be_had() {
        says(OSError()) { assertRaisesRegex<UpnpError>("does not answer") {
            otherserver.queue(music)
        } }
        patch(otherserver, "_ours", returnValue = dictOf()) {
            for (items in listOf("abc", 5, null)) {
                says(dictOf("items" to items)) {
                    assertEqual(otherserver.queue(music)["items"], listOf<Any?>(), items)
                }
            }
            says(dictOf("items" to mutableListOf("x", dictOf("title" to "One")))) {
                assertEqual(otherserver.queue(music)["items"].map { i -> i["title"] }, listOf("One"))
            }
        }
    }

    @Test fun test_a_button_it_cannot_take() {
        fun refusal(body: ByteArray): Throwable {
            return urllib.error.HTTPError(base, 409, "no", dictOf(), io.BytesIO(body))
        }

        for ((problem, want) in listOf(
            Pair(refusal(b("{\u0022error\u0022: \u0022asleep\u0022}")), "asleep"),
            Pair(refusal(b("<html>")), "Wax Player refused"),
            Pair(refusal(b("[1]")), "Wax Player refused"),
            Pair(OSError("off"), "does not answer"),
        )) {
            subTest(want) { says(problem) { assertRaisesRegex<UpnpError>(want) {
                otherserver.tell(music, "next", dictOf())
            } } }
        }
    }

    @Test fun test_a_waveform_and_levels_that_cannot_be_had_or_trusted() {
        says(OSError()) {
            assertIsNone(otherserver.waveform(theirs))
            assertIsNone(otherserver.levels(theirs))
        }
        for (points in listOf("12", listOf(1, "x"), null)) {
            says(dictOf("points" to points)) {
                assertIsNone(otherserver.waveform(theirs), points)
            }
        }
        says(dictOf("points" to listOf(1, true))) {
            assertEqual(otherserver.waveform(theirs)!!["points"], listOf(1, true), "true is a number in Python")
        }
        for (levels in listOf(null, 5, "", "<script>")) {
            says(dictOf("levels" to levels)) {
                assertIsNone(otherserver.levels(theirs), levels)
            }
        }
        says(dictOf()) { asked ->
            assertIsNone(otherserver.levels(12), "a number of ours")
            asked.assertNotCalled()
        }
    }

    @Test fun test_a_cover_of_a_server_that_is_gone() {
        otherserver._covers["a".repeat(16)] = base
        says(OSError()) {
            assertIsNone(otherserver.cover("a".repeat(16) + "-300.jpg"))
        }
        assertIsNone(otherserver.cover("../../" + "a".repeat(16) + "-300.jpg"))
    }
}


class OwnLibraryTest : TestCase() {
    @Test fun test_a_track_is_ours_by_its_name_kept_by_hand_too_and_only_if_as_long() {
        val rows = mutableListOf(
            dictOf("id" to 1, "title" to "track01", "edit_title" to "Rain", "artist" to "Artist", "duration" to 200, "album_id" to 1, "album" to "Album", "art_hash" to "x"),
            dictOf("id" to 2, "title" to "Snow", "edit_title" to null, "artist" to "Artist", "duration" to null, "album_id" to 1, "album" to "Album", "art_hash" to null),
        )
        val theirs = mutableListOf(
            dictOf("id" to 50, "title" to "Rain", "artist" to "Artist", "album" to "Album", "duration" to 201, "art_hash" to ""),
            dictOf("id" to 51, "title" to "Snow", "artist" to "Artist", "album" to "Album", "duration" to 200, "art_hash" to ""),
        )
        val found = patch(database, "query", returnValue = rows) {
            otherserver._ours(theirs)
        }
        assertEqual(found.mapValues { (_, v) -> v["id"] }, mapOf(50 to 1), "one without a length is not taken for 200 seconds")
        assertEqual(otherserver._numbered("b", theirs[0], dictOf(*found.getValue(50).pairs, "art_hash" to null))["art_hash"], "")
    }
}
