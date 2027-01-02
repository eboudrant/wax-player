/** The server inside another Python program (server/start.py): without ssl, without OpenSSL's sums, without a port, and where no program can be started. */
package test_start

import base.*
import org.junit.Test
import server.*
import server.config
import server.config as theConfig
import testing.*

val ROOT = Path(__test__).parent.parent

/** Python's `MUSIC`, run in a process of its own, as the server is read anew there. */
fun main(args: Array<String>) = sys.main(args) {
    val (data, music) = sys.argv.cut(1)
    os.environ.putAll(mapOf("DATA_DIR" to data, "MUSIC_DIR" to music, "FFMPEG" to "/nowhere/ffmpeg", "FFPROBE" to "/nowhere/ffprobe"))
    with_(wave.open(os.path.join(music, "Mara - Two rooms", "01 - One.wav"), "wb")) { w ->
        w.setnchannels(2); w.setsampwidth(2); w.setframerate(8000); w.writeframes(ByteArray(8000 * 4 * 3))
    }

    class Own : media.Decoder {
        override val kinds = setOf("aac", "alac")
        override fun sound(path: String, seconds: Double, parts: Int): Any? =
            media.Sound(List(parts) { -20.0 }, List(int(seconds * 20)) { List(4) { -20.0 } }, -18.0)
        override fun seconds(path: String): Any? = throw AttributeError("'Own' object has no attribute 'seconds'")
        override fun picture(data: ByteArray, size: Int, most: Int): ByteArray = throw AttributeError("'Own' object has no attribute 'picture'")
        override fun pixels(data: ByteArray, side: Int): ByteArray = throw AttributeError("'Own' object has no attribute 'pixels'")
    }

    media.by(Own())
    start.data(own = false)
    scanner.scan()
    fun ask(path: String): Any? {
        val (mine, theirs) = socket.socketpair()
        threading.Thread(target = { start.answer(theirs) }).start()
        val c = http.client.HTTPConnection("wax")
        c.sock = mine
        c.request("GET", path)
        return json.loads(c.getresponse().read())
    }
    val album = ask("/api/albums")[0]
    val track = ask("/api/albums/${s(album["id"])}")["tracks"][0]
    val said = dictOf("album" to album["title"], "track" to track["title"], "duration" to track["duration"], "m4a" to (".m4a" in config.AUDIO_EXTENSIONS))
    val one = "/api/tracks/${s(track["id"])}"
    said.putAll(mapOf("points" to len(ask("$one/waveform")["points"]), "frames" to ask("$one/meters")["frames"], "episodes" to episodewave.can))
    print("SAID" + json.dumps(said))
}


class WithMusic : TestCase() {
    @Test fun test_a_folder_is_read_and_measured_without_ffmpeg() {
        var said: Any? = null
        with_(tempfile.TemporaryDirectory()) { data -> with_(tempfile.TemporaryDirectory()) { music ->
            Path(music, "Mara - Two rooms").mkdir()
            val ran = subprocess.run(ports.program("test_start.Test_startKt", data, music), cwd = ROOT, captureOutput = true, text = true, timeout = 60)
            assertIn("SAID", ran.stdout, ran.stderr)
            said = json.loads(ran.stdout.split("SAID")[1])
        } }
        assertEqual(said, dictOf("album" to "Two rooms", "track" to "One", "duration" to 3.0, "m4a" to true, "points" to 1000, "frames" to 60, "episodes" to false))
    }
}


class Parts : TestCase() {
    @Test fun test_all_of_them_in_their_order_or_the_named_ones() {
        val ran = mutableListOf<Any?>()
        patchDict(start.PARTS, start.PARTS.keys.associateWith { name -> { ran.add(name) as Any? } }) {
            start.begin()
            assertEqual(ran, start.PARTS.keys.toList())
            val order = "debug backup memory copies page smaller metadata labels discogs loudness scanner updates autoupdate podcasts devices player episodeahead"
            assertEqual(ran, order.split())
            ran.clear()
            start.begin(listOf("player", "backup"))
            assertEqual(ran, listOf("backup", "player"))
            ran.clear()
            assertRaises<ValueError> {
                start.begin(listOf("player", "plaier"))
            }
            assertEqual(ran, listOf<Any?>())
        }
    }

    @Test fun test_only_a_server_of_its_own_starts_again() {
        patchMultiple(backup, "applyPending" to { true }, "_envFile" to { os.urandom(4) }, "_restart" to mock.DEFAULT) { put ->
            patch(backup, "mayRestart", false) { _ ->
                backup.atStart()
            }
            put["_restart"]!!.assertNotCalled()
            backup.atStart()
            put["_restart"]!!.assertCalledOnce()
        }
    }

    @Test fun test_at_the_end_places_are_kept() {
        val did = mutableListOf<String>()  // Python: one Mock, its three children in the calls' order
        patch(
            handler, "lastAnswers", { seconds: Any? -> did.add("answers") }) { _ -> patch(player, "keepPlaces",
            { did.add("places"); Unit }) { _ -> patch(episodeahead, "stop",
            { did.add("ahead"); Unit }) { _ ->
            start.end()
        } } }
        assertEqual(did, listOf("answers", "places", "ahead"))
    }

    @Test fun test_whatever_begins_by_itself_is_a_part() {
        val server = ROOT / "kotlin/server/src/main/kotlin/server"
        val text = (server / "start.kt").readText()
        for (f in server.glob("*.kt")) {
            if (re.search("""^    fun startBackground\(""", f.readText(), re.M) != null) {
                assertIn("${f.stem}.startBackground", text, f.name)
            }
        }
    }

    @Test fun test_the_program_of_its_own_starts_all() {
        val text = (ROOT / "kotlin/server/src/main/kotlin/main.kt").readText()
        assertLess(text.indexOf("start.data()"), text.indexOf("start.begin()"))
        assertLess(text.indexOf("start.begin()"), text.indexOf("Server(Pair("))
    }
}


/** What start.data changes and opens, with all of it pretended. */
class TheData : TestCase() {
    lateinit var config: Dict
    lateinit var which: Mock
    lateinit var given: Mock
    lateinit var kinds: Mock
    lateinit var connect: Mock  // of the database; this one and the next three are in Python those of the Mock in place of their whole module
    lateinit var refused: Mock
    lateinit var wait: Mock
    lateinit var applySaved: Mock

    override fun setUp() {
        for ((module, name) in listOf(Pair(backup, "atStart"), Pair(backup, "beforeNewVersion"), Pair(appearance, "atStart"))) {
            patch(module, name)
        }
        patch(backup, "mayRestart", true)
        applySaved = patch(setup, "applySaved")
        connect = patch(database, "connect")
        refused = patch(datafolder, "refused")
        wait = patch(datafolder, "wait")
        patch(episodewave, "can", true)
        config = dictOf("WAVEFORM" to true, "OUTSIDE_NEVER" to false, "AUDIO_EXTENSIONS" to mutableSetOf(".m4a", ".flac"), "OTHER_AUDIO" to mutableSetOf<String>())
        for ((name, value) in config) {
            patch(theConfig, name, value)
        }
        which = patch(shutil, "which", Mock(returnValue = "/bin/ffmpeg"))
        given = patch(media, "given", Mock(returnValue = false))
        kinds = patch(media, "kinds", Mock(returnValue = setOf("aac")))
    }

    fun patch(what: Any, name: String): Mock = patch(what, name, Mock(name = name))

    fun <T> patch(what: Any, name: String, new: T): T {
        val p = patcher(what, name, new)
        val made = p.start()
        addCleanup { p.stop() }
        return made
    }

    fun now(): List<Any?> {
        val c = theConfig
        return listOf(episodewave.can, c.WAVEFORM, c.OUTSIDE_NEVER, c.AUDIO_EXTENSIONS.toSet(), c.OTHER_AUDIO.toSet())
    }

    @Test fun test_a_server_of_its_own_keeps_all_it_can_do() {
        start.data()
        assertEqual(now(), listOf(true, true, false, setOf(".m4a", ".flac"), setOf<String>()))
        assertTrue(backup.mayRestart)
    }

    @Test fun test_inside_another_program_without_ffmpeg() {
        which.returnValue = null
        for ((given, outline) in listOf(Pair(false, false), Pair(true, true))) {
            this.given.returnValue = given
            theConfig.WAVEFORM = true
            start.data(own = false)
            assertEqual(now(), listOf(false, outline, true, setOf(".m4a", ".flac"), setOf<String>()), given)
        }
        assertFalse(backup.mayRestart)
    }

    @Test fun test_inside_another_program_with_ffmpeg_the_outlines_stay() {
        start.data(own = false)
        assertEqual(now().cut(0, 3), listOf(true, true, true))
    }

    @Test fun test_a_decoder_that_plays_neither_leaves_m4a_out() {
        kinds.returnValue = setOf<String>()
        start.data()
        assertEqual(now().cut(3), listOf(setOf(".flac"), setOf(".m4a")))
    }

    @Test fun test_a_disk_too_full_to_open_is_waited_for() {
        connect.sideEffect = listOf(sqlite3.OperationalError("disk full"), null)
        refused.returnValue = OSError(errno.ENOSPC, "No space left on device")
        start.data()
        wait.assertCalledOnceWith(theConfig.DATA_DIR, false)  // opened = false
        assertEqual(connect.callCount, 2)
        applySaved.assertCalledOnceWith()
    }

    @Test fun test_any_other_failure_to_open_is_not_waited_for() {
        for ((own, refused) in listOf(Pair(true, false), Pair(false, true))) {
            connect.sideEffect = sqlite3.OperationalError("broken")
            this.refused.returnValue = if (refused) OSError(errno.ENOSPC, "No space left on device") else null
            subTest("own" to own, "refused" to refused) { assertRaises<sqlite3.OperationalError> {
                start.data(own = own)
            } }
            wait.assertNotCalled()
        }
    }

    @Test fun test_what_the_parts_of_podcasts_and_devices_begin() {
        val did = mutableListOf<String>()  // Python: one Mock, its four children in the calls' order
        patch(episodewave, "clean", { did.add("clean"); Unit }) { _ -> patch(podcasts, "startBackground",
            { did.add("podcasts"); Unit }) { _ -> patch(renderers, "keepSettingsCopy",
            { did.add("copy"); Unit }) { _ -> patch(renderers, "start",
            { did.add("renderers"); Unit }) { _ ->
            start.begin(listOf("podcasts", "devices"))
        } } } }
        assertEqual(did, listOf("clean", "podcasts", "copy", "renderers"))
    }
}
