/** VU meters: levels per channel measured with ffmpeg, encoded in bytes, cached, served at /api/tracks/<id>/meters. */
package test_meters

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun frames(data: Dict): List<List<Double>> {
    val b = base64.b64decode(data.str("levels"))
    return (0 until len(b) step 4).map { i -> b.cut(i, i + 4).map { v -> (v.toInt() and 255) / 4.0 + meters.FLOOR_DB }.toList() }
}


class ParseTest : TestCase() {
    @Test fun test_encode() {
        assertEqual(meters.encodeDb(0.0), 240)
        assertEqual(meters.encodeDb(-60.0), 0)
        assertEqual(meters.encodeDb(-90.0), 0)
        assertEqual(meters.encodeDb(-math.inf), 0)
        assertEqual(meters.encodeDb(10.0), 255)
        assertEqual(meters.encodeDb(-14.25), 183)
    }

    @Test fun test_parse_stereo_and_mono() {
        val text = 
            "frame:0    pts:0    pts_time:0\n" +
            "lavfi.astats.1.Peak_level=-1.0\nlavfi.astats.1.RMS_level=-20.0\n" +
            "lavfi.astats.2.Peak_level=-inf\nlavfi.astats.2.RMS_level=-inf\n" +
            "frame:1    pts:2205    pts_time:0.05\n" +
            "lavfi.astats.1.Peak_level=-3.0\nlavfi.astats.1.RMS_level=-10.0\n"
        assertEqual(b("").join(meters.frames(text.splitlines()).toList()).map { it.toInt() and 255 }, listOf(160, 0, 236, 0, 200, 200, 228, 228), "one channel only: both sides")
        assertEqual(b("").join(meters.frames(listOf()).toList()), b(""))
    }
}


/** The levels are read behind everything else: they are asked for with each track that plays. */
class BehindTest : TestCase() {
    lateinit var root: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        val patch = patcher(config, "DATA_DIR", root)
        patch.start()
        addCleanup { patch.stop() }
    }

    fun _song(name: String): Path {
        val song = root / name
        song.writeBytes(name.encode())
        return song
    }

    @Test fun test_ffmpeg_has_a_low_priority() {
        skipUnless(shutil.which("nice") != null && shutil.which("ps") != null, "a system without nice, or without ps to look")
        val said = root / "said"
        val ffmpeg = root / "ffmpeg"
        ffmpeg.writeText("#!/bin/sh\nps -o nice= -p \$\$ > \"${s(said)}\"\necho \"frame:0\"\necho \"lavfi.astats.1.RMS_level=-12.0\"\n")
        ffmpeg.chmod("755".toInt(8))
        var data: Dict? = null
        patch(config, "FFMPEG", str(ffmpeg)) {
            data = meters.compute(_song("a.flac"), 4.0)
        }
        assertIsNotNone(data)
        assertEqual(int(said.readText()), minOf(19, os.nice(0) + 10))
    }

    @Test fun test_without_nice_they_are_read_all_the_same() {
        patch(shutil, "which", returnValue = null) {
            assertEqual(media._behind(), listOf<Any?>())
        }
    }

    @Test fun test_one_at_a_time_so_an_outline_finds_a_place() {
        val go = threading.Event(); val atWork = sharedList<Path>(); val most = sharedList<Int>()
        addCleanup { go.set() }

        fun slow(path: Path, duration: Double): Dict {
            atWork.add(path)
            most.add(len(atWork))
            go.wait(5)
            atWork.remove(path)
            return dictOf("levels" to "")
        }

        patch(meters, "compute", ::slow) { patch(waveform, "compute", { path: Any?, duration: Any? -> dictOf("points" to mutableListOf(1)) }) {
            val readers = (0 until 3).map { n -> threading.Thread(target = { meters.get(_song("$n.flac"), 4.0) }, daemon = true) }
            for (r in readers) {
                r.start()
            }
            val until = time.monotonic() + 5
            while (atWork.isEmpty() && time.monotonic() < until) {
                time.sleep(0.01)
            }
            val outline = sharedList<Any?>()
            val looking = threading.Thread(target = { outline.add(waveform.get(_song("seen.flac"), 4.0)) }, daemon = true)
            looking.start()
            looking.join(3)
            assertEqual(outline, listOf(dictOf("points" to mutableListOf(1))), "it does not wait for the levels")
            go.set()
            for (r in readers) {
                r.join(5)
            }
        } }
        assertEqual(most, listOf(1, 1, 1))
    }

    @Test fun test_home_does_not_wait_for_a_reading_from_outside() {
        val go = threading.Event(); val begun = threading.Event()
        addCleanup { go.set() }

        fun compute(path: Path, duration: Double): Dict {
            if (path.name == "away.flac") {
                begun.set()
                go.wait(5)
            }
            return dictOf("levels" to path.name)
        }

        patch(meters, "compute", ::compute) {
            val away = threading.Thread(target = { meters.get(_song("away.flac"), 4.0, true) }, daemon = true)
            away.start()
            assertTrue(begun.wait(5))
            val had = sharedList<Any?>()
            val home = threading.Thread(target = { had.add(meters.get(_song("home.flac"), 4.0)) }, daemon = true)
            home.start()
            home.join(3)
            assertEqual(had, listOf(dictOf("levels" to "home.flac")))
            go.set()
            away.join(5)
        }
    }
}


class MetersTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: List<Any?> = listOf()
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
            // 4 s: loud on the left, quiet on the right; the left goes almost silent after 2 s
            subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=4", "-filter_complex",
                            "[0]asplit[a][b];[a]volume='if(lt(t,2),1,0.01)':eval=frame[l];[b]volume=0.1[r];[l][r]join=inputs=2:channel_layout=stereo",
                            "-metadata", "title=Sides", str(file)), check = true)
            database.connect(root / "library.db", root / "user.db")
            scanner.scan(config.MUSIC_DIR)
            trackId = database.query("SELECT id FROM tracks")[0]["id"]
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            config.MUSIC_DIR = saved[0] as Path; config.ART_DIR = saved[1] as Path; config.DATA_DIR = saved[2] as Path; renderers.SETTINGS_FILE = saved[3] as Path
            tmp.cleanup()
        }
    }

    @Test fun test_1_compute() {
        val data = meters.compute(file, 4.0)!!
        assertEqual(data["rate"], meters.RATE)
        assertAlmostEqual(data["frames"] as Int, 4 * meters.RATE, delta = 2)
        val f = frames(data)
        val (rmsL, rmsR, peakL, peakR) = f[10]  // 0.5 s
        assertAlmostEqual(peakL, -18.0, delta = 0.5, msg = "ffmpeg's sine peaks at 1/8 of full scale")
        assertAlmostEqual(rmsL, -21.0, delta = 0.5, msg = "a sine's RMS is 3 dB below its peak")
        assertAlmostEqual(rmsR, -41.0, delta = 0.5, msg = "the right side is 20 dB lower")
        assertAlmostEqual(peakR, -38.0, delta = 0.5)
        assertEqual(f[60][0], meters.FLOOR_DB, "the left side after 2 s: below the floor")
        assertIsNone(meters.compute(file.withName("missing.flac"), 4.0))
        assertIsNone(meters.compute(file, 0.0))
    }

    @Test fun test_2_endpoint_and_cache() {
        var data: Any? = null
        with_(urllib.request.urlopen("$base/api/tracks/${s(trackId)}/meters")) { r ->
            data = json.loads(r.read())
        }
        assertAlmostEqual(data["duration"] as Number, 4.0, delta = 0.1)
        val cached = meters.cacheDir().glob("*.json").toMutableList()
        assertEqual(len(cached), 1)
        assertEqual(json.loads(cached[0].readText()), data)
        for (bad in listOf(999999, "x")) {
            val ctx = assertRaises<urllib.error.HTTPError> {
                urllib.request.urlopen("$base/api/tracks/${s(bad)}/meters")
            }
            assertEqual(ctx.code, 404)
        }
    }

    @Test fun test_3_prune() {
        meters.get(file, 4.0)
        assertEqual(meters.prune(limitMb = 1), 0)
        assertEqual(meters.prune(limitMb = 0), 1)
        assertEqual(meters.cacheDir().glob("*.json").toMutableList(), listOf<Any?>())
    }
}
