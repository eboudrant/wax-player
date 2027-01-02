/** Waveform seek bar: loudness of the track computed with ffmpeg, cached, pruned, served at /api/tracks/<id>/waveform. */
package test_waveform

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


open class SharedTest : TestCase() {
    @Test fun test_a_queue_from_outside_keeps_neither_home_nor_what_is_there_waiting() {
        val go = threading.Event(); val began = sharedList<Int>()

        fun slow(): Dict? {
            began.add(1)
            go.wait(5)
            return dictOf("n" to 0)
        }

        with_(tempfile.TemporaryDirectory()) { d ->
            val folder = Path(d)
            (folder / "there.json").writeText("{\"n\": 1}")
            val ask = { key: String, make: () -> Dict? -> waveform.cached(folder, key, make, outside = true) }
            val theirs = listOf("a", "b", "c").map { key -> threading.Thread(target = { ask(key, ::slow) }) }
            for (t in theirs) {
                t.start()
            }
            while (began.isEmpty()) {
                time.sleep(0.01)
            }
            time.sleep(0.05)
            assertEqual(len(began), 1, "one at a time")
            assertEqual(ask("there", ::slow), dictOf("n" to 1))
            val waits = listOf("b", "c", "a").first { k -> !waveform._locks.getValue("${s(folder)}/$k").locked() }
            assertEqual(waveform.cached(folder, waits, { dictOf("n" to 2) }), dictOf("n" to 2), "home, also for a track in their queue")
            go.set()
            for (t in theirs) {
                t.join()
            }
        }
        assertTrue(waveform._away.acquire(blocking = false), "the turn is given back")
        waveform._away.release()
    }
}


/** The tracks whose files a client fetches, with an outline that waits for the test. */
class SoonTest : TestCase() {
    lateinit var root: Path
    lateinit var go: threading.Semaphore
    lateinit var made: MutableList<String>
    var most: Int = 0
    @Volatile var now: Int = 0

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        go = threading.Semaphore(0); made = sharedList<String>(); most = 0; now = 0
        for (what in listOf(patcher(
            config, "DATA_DIR", root), patcher(
            waveform, "compute", ::compute), patcher(
            config, "WAVEFORM", true),
        )) {
            what.start()
            addCleanup { what.stop() }
        }
        addCleanup { rest() }
    }

    fun compute(path: Path, duration: Double): Dict? {
        now += 1
        most = maxOf(most, now)
        go.acquire(timeout = 10)
        now -= 1
        made.add(path.name)
        return if ("bad" in path.name) null else dictOf("duration" to duration, "points" to mutableListOf(1))
    }

    fun file(name: String): Path {
        val f = root / name
        f.writeBytes(name.encode())
        return f
    }

    fun until(what: () -> Any?) {
        for (_ in 0 until 1000) {
            if (truthy(what())) {
                return
            }
            time.sleep(0.01)
        }
        fail("it did not come to that")
    }

    fun rest() {
        go.release(100)
        until({ waveform._soonNow == null })
        waveform._cannot.clear()
    }

    @Test fun test_a_whole_album_one_at_a_time_and_each_once() {
        val tracks = (0 until 4).map { n -> file("$n.flac") }
        for (_ in 0 until 3) {  // a request again and again: ranges, or after "not ready"
            for (f in tracks) {
                waveform.soon(f, 60.0)
            }
        }
        until({ now })
        waveform.soon(tracks[0], 60.0)
        assertEqual(waveform._soon.values.map { it.first }, tracks.drop(1), "the one being made does not wait once more")
        assertTrue(waveform._compute.acquire(timeout = 1), "a place is free for what plays")
        waveform._compute.release()
        go.release(4)
        until({ waveform._soonNow == null })
        assertEqual(Pair(made, most), Pair(tracks.map { f -> f.name }, 1))
        assertEqual(len(waveform.cacheDir().glob("*.json").toMutableList()), 4)
        waveform.soon(tracks[0], 60.0)
        assertIsNone(waveform._soonNow, "it is there already")
        assertEqual(waveform.get(tracks[0], 60.0), dictOf("duration" to 60, "points" to mutableListOf(1)))
    }

    @Test fun test_home_before_outside() {
        val names = mutableListOf("first.flac", "away1.flac", "away2.flac", "home.flac")
        val (first, away1, away2, home) = names.map { n -> file(n) }
        waveform.soon(first, 60.0)
        until({ now })
        waveform.soon(away1, 60.0, true)
        waveform.soon(away2, 60.0, true)
        waveform.soon(home, 60.0)
        waveform.soon(away2, 60.0)  // home wants this one too
        waveform.soon(home, 60.0, true)  // and stays home's
        go.release(4)
        until({ waveform._soonNow == null })
        assertEqual(made, listOf("first.flac", "away2.flac", "home.flac", "away1.flac"))
    }

    @Test fun test_what_has_none_is_tried_once() {
        val bad = file("bad.flac")
        go.release(2)
        for (_ in 0 until 3) {
            waveform.soon(bad, 60.0)
            until({ waveform._soonNow == null })
        }
        assertEqual(made, listOf("bad.flac"))
    }

    @Test fun test_home_does_not_wait_while_outside_has_its_turn() {
        assertTrue(waveform._away.acquire(blocking = false))  // somebody outside asks for one outline after the other
        go.release(2)
        waveform.soon(file("away.flac"), 60.0, true)
        until({ waveform._soonNow == "" })
        waveform.soon(file("home.flac"), 60.0)
        until({ made })
        assertEqual(made, listOf("home.flac"))
        waveform._away.release()
        until({ waveform._soonNow == null })
        assertEqual(made, listOf("home.flac", "away.flac"))
        assertTrue(waveform._away.acquire(blocking = false), "the turn is given back")
        waveform._away.release()
    }

    @Test fun test_what_went_wrong_once_is_tried_again_and_the_next_one_is_made() {
        val (first, gone, last) = listOf("first.flac", "gone_bad.flac", "last.flac").map { n -> file(n) }
        go.release(5)
        for (error in listOf(OSError("disk full"), ValueError("something else"))) {
            patch(waveform, "get", sideEffect = error) { patch(builtins, "print") { said ->
                waveform.soon(first, 60.0, true)
                until({ waveform._soonNow == null })
                said.assertCalledOnce()
            } }
        }
        patch(waveform, "get", sideEffect = { _: Call -> gone.unlink() }) {  // a share that went meanwhile
            waveform.soon(gone, 60.0)
            until({ waveform._soonNow == null })
        }
        assertEqual(waveform._cannot, mutableSetOf<String>())
        waveform.soon(first, 60.0, true)
        waveform.soon(last, 60.0)
        until({ waveform._soonNow == null })
        assertEqual(made.sorted(), listOf("first.flac", "last.flac"))
    }

    @Test fun test_so_many_wait_and_no_more() {
        patch(waveform, "MOST_SOON", 2) {
            waveform.soon(file("now.flac"), 60.0)
            until({ now })
            for (n in 0 until 4) {
                waveform.soon(file("away$n.flac"), 60.0, true)
            }
            waveform.soon(file("home.flac"), 60.0)
        }
        assertEqual(waveform._soon.values.map { it.first.name }, listOf("away0.flac", "away1.flac", "home.flac"))
    }

    @Test fun test_not_when_it_is_off_nor_without_a_thread() {
        val f = file("a.flac")
        patch(config, "WAVEFORM", false) {
            waveform.soon(f, 60.0)
        }
        waveform.soon(f.withName("gone.flac"), 60.0)
        patch(threading.Thread::class, "start", sideEffect = NoThread()) {
            waveform.soon(f, 60.0)
        }
        assertEqual(Pair(waveform._soonNow, waveform._soon), Pair(null, mapOf<String, Any?>()))
    }
}


/** What is kept, and what goes when there is too much of it. */
class CacheTest : TestCase() {
    lateinit var root: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        for (what in listOf(patcher(config, "DATA_DIR", root))) {
            what.start()
            addCleanup { what.stop() }
        }
    }

    @Test fun test_a_file_that_is_not_there_has_no_outline_and_nothing_is_made() {
        val make = Mock()
        assertIsNone(waveform.fileKey(root / "gone.flac", "1"))
        assertIsNone(waveform.cached(waveform.cacheDir(), null, { make() as Dict? }))
        patch(waveform, "compute") { compute ->
            assertIsNone(waveform.get(root / "gone.flac", 60.0))
            make.assertNotCalled()
            compute.assertNotCalled()
        }
    }

    @Test fun test_a_cache_that_is_damaged_is_made_again_and_nothing_is_kept_of_none() {
        val folder = root / "c"; val after = Mock()
        assertIsNone(waveform.cached(folder, "k", { null }, { after() }))
        assertFalse(folder.exists())
        after.assertNotCalled()
        assertEqual(waveform.cached(folder, "k", { dictOf("n" to 1) }, { after() }), dictOf("n" to 1))
        (folder / "k.json").writeText("half {")
        assertEqual(waveform.cached(folder, "k", { dictOf("n" to 2) }, { after() }), dictOf("n" to 2))
        assertEqual(Triple(json.loads((folder / "k.json").readText()), after.callCount, folder.iterdir().map { p -> p.name }.toList()), Triple(dictOf("n" to 2), 2, listOf("k.json")))
    }

    @Test fun test_the_next_track_is_made_ahead_only_when_outlines_are_on() {
        val made = threading.Thread({})
        patch(made, "start") { start -> patch(threading, "Thread", returnValue = made) { thread ->
            patch(config, "WAVEFORM", true) {
                waveform.prefetch(null, 60.0)
                thread.assertNotCalled()
                waveform.prefetch(Path("a"), 60.0, true)
            }
            thread.assertCalledOnce()
            val how = thread.callArgs.kwargs
            assertEqual(how.keys, setOf("target", "name", "daemon"))
            assertEqual(Pair(how["name"], how["daemon"]), Pair("waveform", true))
            patch(waveform, "get", returnValue = null) { get ->  // what the thread does
                (how["target"] as Function0<*>)()
                get.assertCalledOnceWith(Path("a"), 60.0, true)
            }
            start.assertCalledOnceWith()
            patch(config, "WAVEFORM", false) {
                waveform.prefetch(Path("a"), 60.0)
            }
            assertEqual(thread.callCount, 1)
        } }
    }

    @Test fun test_the_least_recently_used_go_down_to_four_fifths() {
        for (n in 0 until 10) {
            val f = root / "$n.json"
            f.writeBytes(ByteArray(200_000))
            os.utime(f, Pair(n, n))
        }
        assertEqual(waveform.pruneFolder(root, 2), 0)
        assertEqual(waveform.pruneFolder(root, 1), 6)
        assertEqual(root.iterdir().map { p -> p.name }.toList().sorted(), listOf("6.json", "7.json", "8.json", "9.json"))
        val real = original(Path::class, "unlink")

        fun unlink(p: Path, missingOk: Boolean): Any? {
            if (p.name == "6.json") {
                throw OSError("busy")
            }
            return real(p, missingOk)
        }

        patch(Path::class, "unlink", { p: Path, m: Boolean -> unlink(p, m) }) {
            assertEqual(waveform.pruneFolder(root, 0), 3, "one that cannot go does not stop the others")
        }
        assertEqual(root.iterdir().map { p -> p.name }.toList(), listOf("6.json"))
        patch(Path::class, "glob", sideEffect = OSError("share gone")) {
            assertEqual(waveform.pruneFolder(root, 0), 0)
        }
    }

    @Test fun test_many_that_have_none_are_forgotten_rather_than_kept_for_ever() {
        addCleanup { waveform._cannot.clear() }
        waveform._cannot.addAll((0 until 1000).map { n -> str(n) })
        val f = root / "a.flac"
        f.writeBytes(b("x"))
        patch(config, "WAVEFORM", true) { patch(waveform, "get", returnValue = null) {
            waveform.soon(f, 60.0)
            for (_ in 0 until 500) {
                if (waveform._soonNow == null) {
                    break
                }
                time.sleep(0.01)
            }
        } }
        assertEqual(waveform._cannot, setOf(waveform._key(f)))
    }
}


class LevelsTest : TestCase() {
    @Test fun test_scaled_to_the_loudest_slice() {
        assertEqual(waveform.levels(listOf(-10.0, -10.0 - waveform.RANGE_DB / 2, -80.0, -math.inf), points = 4), listOf(255, 128, 0, 0))
        assertEqual(waveform.levels(listOf(), points = 3), listOf(0, 0, 0))  // silence or nothing read
        assertEqual(len(waveform.levels(listOf(-3.0), points = 5)), 5)  // padded
    }

    @Test fun test_parse() {
        val text = "frame:0\nlavfi.astats.Overall.RMS_level=-20.5\nframe:1\nlavfi.astats.Overall.RMS_level=-inf\n"
        assertEqual(media._outlineIn(text), listOf(-20.5, -math.inf))
    }
}


class WaveformTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: List<Path> = listOf()
        lateinit var file: Path
        var trackId: Any? = null
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            saved = listOf(config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR, renderers.SETTINGS_FILE)
            config.MUSIC_DIR = root / "music"; config.ART_DIR = root / "art"; config.DATA_DIR = root
            config.ART_DIR.mkdir()
            renderers.SETTINGS_FILE = root / "settings.json"
            file = config.MUSIC_DIR / "Tone Artist - Tones" / "01.flac"
            file.parent.mkdir(parents = true)
            // 3 s loud, then 3 s much quieter: the waveform must show the step
            subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=6",
                            "-af", "volume='if(lt(t,3),1,0.05)':eval=frame", "-metadata", "title=Step", str(file)), check = true)
            database.connect(root / "library.db", root / "user.db")
            scanner.scan(config.MUSIC_DIR)
            trackId = database.query("SELECT id FROM tracks")[0]["id"]
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            config.MUSIC_DIR = saved[0]; config.ART_DIR = saved[1]; config.DATA_DIR = saved[2]; renderers.SETTINGS_FILE = saved[3]
            tmp.cleanup()
        }
    }

    @Test fun test_1_compute() {
        val w = waveform.compute(file, 6.0)!!
        @Suppress("UNCHECKED_CAST") val points = w["points"] as List<Int>
        assertEqual(len(points), waveform.POINTS)
        val loud = points.subList(100, 400); val quiet = points.subList(600, 900)
        assertGreater(loud.min(), 240)
        assertLess(quiet.max(), 255 - 20 * 255 / waveform.RANGE_DB)  // 0.05 is -26 dB
        assertIsNone(waveform.compute(file.withName("missing.flac"), 6.0))
        assertIsNone(waveform.compute(file, 0.0))
    }

    @Test fun test_2_endpoint_and_cache() {
        var data: Any? = null
        with_(urllib.request.urlopen("$base/api/tracks/${s(trackId)}/waveform")) { r ->
            data = json.loads(r.read())
        }
        assertEqual(len(data["points"]), waveform.POINTS)
        assertAlmostEqual(data["duration"] as Number, 6.0, delta = 0.1)
        val cached = waveform.cacheDir().glob("*.json").toMutableList()
        assertEqual(len(cached), 1)
        assertEqual(json.loads(cached[0].readText()), data)
        for (bad in listOf(999999, "x")) {
            val ctx = assertRaises<urllib.error.HTTPError> {
                urllib.request.urlopen("$base/api/tracks/${s(bad)}/waveform")
            }
            assertEqual(ctx.code, 404)
        }
    }

    @Test fun test_3_prune() {
        waveform.get(file, 6.0)
        assertEqual(waveform.prune(limitMb = 1), 0)  // under the limit: kept
        assertEqual(waveform.prune(limitMb = 0), 1)
        assertEqual(waveform.cacheDir().glob("*.json").toMutableList(), listOf<Any?>())
    }
}
