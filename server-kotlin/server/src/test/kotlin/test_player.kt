/** Player engine against the fake renderer: gapless chaining with SetNext, server-side advance without it, commands.
 *
 * Needs ffmpeg and the fake renderer's dependency (aiohttp, from requirements.txt); skipped otherwise. */
package test_player

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import ports.freePort
import server.*
import server.handler.Handler
import server.upnp.device.Device
import org.junit.AssumptionViolatedException
import testing.*

val ROOT = Path(__test__).resolve().parent.parent
var FFMPEG = shutil.which("ffmpeg")
const val PYTHON = "python3"  // the fake renderer is Python's; Python's `sys.executable`
val HAS_AIOHTTP by lazy { subprocess.run(listOf(PYTHON, "-c", "import aiohttp"), captureOutput = true).returncode == 0 }


fun waitUntil(pred: () -> Any?, timeout: Double = 30.0): Any? {
    val end = time.time() + timeout
    while (time.time() < end) {
        if (truthy(pred())) {
            return true
        }
        time.sleep(0.25)
    }
    return false
}


class PlayerTest : TestCase() {
    val apart = true  // each test stands alone: tools/run_tests.py deals them out

    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: List<Any?> = listOf()
        var albumId = 0L
        lateinit var httpd: http.server.ThreadingHTTPServer
        @BeforeClass @JvmStatic fun setUpClass() {
            if (FFMPEG == null) throw AssumptionViolatedException("ffmpeg needed to make test files")
            if (!HAS_AIOHTTP) throw AssumptionViolatedException("aiohttp needed for the fake renderer (pip install -r requirements.txt)")
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            saved = listOf(config.MUSIC_DIR, config.ART_DIR, config.HTTP_PORT, config.PUBLIC_HOST, config.RENDERER_FILTER, renderers.SETTINGS_FILE)
            config.MUSIC_DIR = root / "music"; config.ART_DIR = root / "art"
            config.ART_DIR.mkdir()
            renderers.SETTINGS_FILE = root / "settings.json"
            database.connect(root / "library.db")
            val album = config.MUSIC_DIR / "Test Artist - Three Tones"
            album.mkdir(parents = true)
            for (n in listOf(1, 2, 3)) {
                subprocess.run(
                    listOf(FFMPEG!!, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=${300 * n}:duration=3",
                     "-metadata", "title=Tone $n", "-metadata", "artist=Test Artist", "-metadata", "album=Three Tones",
                     "-metadata", "track=$n", str(album / "0$n.flac")), check =
                    true,
                )
            }
            scanner.scan(config.MUSIC_DIR)
            albumId = long(database.listAlbums()[0]["id"])

            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            config.HTTP_PORT = httpd.serverAddress.second; config.PUBLIC_HOST = "127.0.0.1"
            config.RENDERER_FILTER = ""  // the fake renderer is not a Cambridge device
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            if (saved.isEmpty()) return  // the class was skipped
            httpd.shutdown()
            config.MUSIC_DIR = saved[0] as Path; config.ART_DIR = saved[1] as Path; config.HTTP_PORT = saved[2] as Int
            config.PUBLIC_HOST = saved[3] as String; config.RENDERER_FILTER = saved[4] as String; renderers.SETTINGS_FILE = saved[5] as Path
            tmp.cleanup()
        }
    }

    fun startFake(setNext: Boolean = true): Device {
        val port = freePort()
        val args = mutableListOf(PYTHON, str(ROOT / "tests/fake_renderer.py"), "--port", str(port), "--track-seconds", "3")
        if (!setNext) {
            args.add("--no-set-next")
        }
        val proc = subprocess.Popen(args, stdout = subprocess.DEVNULL, stderr = subprocess.DEVNULL)
        addCleanup { proc.terminate(); proc.wait(timeout = 10) }
        val loc = "http://127.0.0.1:${s(port)}/description.xml"
        var dev: Device? = null
        val end = time.time() + 10
        while (dev == null && time.time() < end) {
            time.sleep(0.3)
            dev = renderers.addLocation(loc, force = true)
        }
        assertIsNotNone(dev, "fake renderer not found")
        return dev!!
    }

    fun playThrough(setNext: Boolean): player.Player {
        val dev = startFake(setNext)
        val pl = player.Player()
        pl.select(dev.udn)
        val seen = mutableListOf<Any?>()

        fun trackIndex(): Any? {
            val s = pl.state()
            if (truthy(s["track"]) && (!truthy(seen) || seen.last() != s["index"])) {
                seen.add(s["index"])
            }
            return s["index"] == 2 && s["transport"] == "STOPPED"
        }

        assertTrue(waitUntil({ Pair(pl.playAlbum(albumId, 0), true).second }))
        assertTrue(waitUntil(::trackIndex, timeout = 40.0), "stuck at ${s(pl.state())}")
        assertEqual(seen, listOf(0, 1, 2))
        return pl
    }

    @Test fun test_gapless_with_set_next() {
        val pl = playThrough(setNext = true)
        assertIsNone(pl.nextQueued)  // end of the queue: nothing left queued on the renderer
        assertEqual(pl.state()["track"]["title"], "Tone 3")
    }

    @Test fun test_server_advances_without_set_next() {
        playThrough(setNext = false)
    }

    fun tracks(): List<Long> {
        val album = database.getAlbum(albumId)!!
        return album.list<Any?>("tracks").map { t -> long(t["id"]) }  // Tone 1, Tone 2, Tone 3
    }

    @Test fun test_queue_editing_without_a_renderer() {
        val (t1, t2, t3) = tracks()
        val pl = player.Player()
        pl.add(listOf(t1, t2), "end")
        pl.add(listOf(t3), "next")  // nothing playing: "next" means at the front of what is left, i.e. the end
        assertEqual(pl.queue.map { e -> e.track }, listOf(t1, t2, t3))
        pl.index = 0  // pretend Tone 1 plays
        pl.add(listOf(t3), "next")
        assertEqual(pl.queue.map { e -> e.track }, listOf(t1, t3, t2, t3))
        pl.move(3, 1)  // last Tone 3 up to right after the current track
        assertEqual(pl.queue.map { e -> e.track }, listOf(t1, t3, t3, t2))
        pl.move(0, 2)  // moving the current track keeps it current
        assertEqual(Pair(pl.index, pl.queue[pl.index].track), Pair(2, t1))
        pl.remove(0)  // removing before the current track shifts the index
        assertEqual(Pair(pl.index, pl.queue[pl.index].track), Pair(1, t1))
        assertRaises<server.upnp.device.UpnpError> {
            pl.remove(1)  // the playing track cannot be removed
        }
        pl.clearUpcoming()
        assertEqual(pl.queue.map { e -> e.track }, listOf(t3, t1))
        val view = pl.queueView()
        assertEqual(view["items"].map { i -> Pair(i["title"], i["current"]) }, listOf(Pair("Tone 3", false), Pair("Tone 1", true)))
        assertEqual(len(pl.queue.map { e -> e.entry }.toMutableSet()), 2)  // entries keep their own ids
    }

    @Test fun test_queue_survives_a_restart() {
        val (t1, t2, t3) = tracks()
        val qfile = Path(tmp.name) / "queue.json"
        val pl = player.Player(queueFile = qfile)
        pl.add(listOf(t1, t2, t3, t1))
        pl.index = 2
        pl._saveQueue()
        val saved = json.loads(qfile.readText()) as Dict
        assertEqual(saved["index"], 2)
        assertTrue(saved.list<Any?>("paths").all { p -> (p as String).endsWith(".flac") })  // paths, not ids: survives a rebuilt library

        var restored = player.Player(queueFile = qfile)
        assertEqual(Pair(restored.queue.map { e -> e.track }, restored.index), Pair(listOf(t1, t2, t3, t1), 2))
        assertEqual(restored.state()["transport"], "NO_MEDIA_PRESENT")  // restored paused: nothing starts by itself

        saved.list<Any?>("paths")[1] = "Gone Artist - Gone Album/01.flac"  // a track no longer in the library is skipped
        qfile.writeText(json.dumps(saved))
        restored = player.Player(queueFile = qfile)
        assertEqual(Pair(restored.queue.map { e -> e.track }, restored.index), Pair(listOf(t1, t3, t1), 1))
        assertEqual(player.Player().queue, listOf<Any?>())  // without a file nothing is restored (tests stay independent)
    }

    @Test fun test_play_next_is_followed_gaplessly() {
        val (t1, t2, t3) = tracks()
        val dev = startFake()
        val pl = player.Player()
        pl.select(dev.udn)
        pl.playTracks(listOf(t1, t2))
        waitUntil({ pl.nextQueued != null })  // Tone 2 queued on the renderer
        pl.add(listOf(t3), "next")  // Tone 3 must now come before Tone 2: SetNext is sent again
        val played = mutableListOf<Any?>()

        fun follow(): Any? {
            val s = pl.state()
            if (truthy(s["track"]) && (!truthy(played) || played.last() != s["track"]["title"])) {
                played.add(s["track"]["title"])
            }
            return s["index"] == 2 && s["transport"] == "STOPPED"
        }

        assertTrue(waitUntil(::follow, timeout = 40.0), "stuck at ${s(pl.state())}")
        assertEqual(played, listOf("Tone 1", "Tone 3", "Tone 2"))
    }

    @Test fun test_commands_and_state() {
        val dev = startFake()
        val pl = player.Player()
        val state = pl.select(dev.udn)
        assertEqual(state["renderer"]["udn"], dev.udn)
        val s = pl.playAlbum(albumId, trackId = tracks()[1])  // e.g. a search result: start at that track
        assertEqual(listOf(s["index"], s["track"]["title"], s["has_previous"], s["has_next"]), listOf(1, "Tone 2", true, true))
        assertEqual(pl.pause()["transport"], "PAUSED_PLAYBACK")
        assertEqual(pl.resume()["transport"], "PLAYING")
        assertEqual(pl.next()["track"]["title"], "Tone 3")
        assertEqual(pl.stop()["transport"], "STOPPED")
        assertEqual(pl.state()["volume"], 30)
        assertEqual(renderers.loadSettings()["renderer_udn"], dev.udn)  // remembered for the next start
    }

    /** The background thread asks, Resume is tapped, then the older answer comes: "paused" stayed on the page while it played. */
    @Test fun test_an_answer_asked_for_before_a_command_is_dropped() {
        val dev = startFake()
        val pl = player.Player()
        pl.select(dev.udn)
        pl.playAlbum(albumId)
        for ((before, command, after) in listOf(Triple("pause", "resume", "PLAYING"), Triple("resume", "pause", "PAUSED_PLAYBACK"), Triple("resume", "stop", "STOPPED"))) {
            fun command(name: String): Dict = when (name) {  // Python: getattr(pl, name)()
                "pause" -> pl.pause()
                "resume" -> pl.resume()
                else -> pl.stop()
            }
            command(before)
            val asked = threading.Event(); val go = threading.Event()
            val device = pl.device!!
            val call = original(device, "call")

            fun held(service: Any?, action: Any?, args: Any?): Any? {
                val answer = call(service, action, args)
                if (action == "GetTransportInfo" && threading.currentThread().name == "older") {
                    asked.set()
                    go.wait(10)
                }
                return answer
            }

            patch(device, "call", ::held) { _ ->
                val older = threading.Thread(target = { pl._poll() }, name = "older")
                older.start()
                assertTrue(asked.wait(10))
                assertEqual(command(command)["transport"], after)
                go.set()
                older.join(10)
                assertEqual(pl.transport, after, "$command, then an older answer")
            }
        }
    }
}
