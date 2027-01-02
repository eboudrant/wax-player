/** The smaller copies of music for a client that keeps it (server/smaller.py). */
package test_smaller

import base.*

import base.concurrent.futures.Future
import org.junit.Test
import server.*
import test_files.Served
import testing.*

var FFMPEG = shutil.which("ffmpeg")


class SizeTest : TestCase() {
    @Test fun test_only_for_what_is_large() {
        patch(shutil, "which", returnValue = "/ffmpeg") {
            assertEqual(smaller.size("flac", 100.0, 60_000_000L), 3_229_000)
            assertEqual(smaller.size("pcm_s16be", 100.0, 17_640_000L), 3_229_000)
            for ((codec, duration, size) in listOf(Triple("mp3", 100.0, 60_000_000L), Triple(null, 100.0, 60_000_000L), Triple("flac", 0.0, 60_000_000L), Triple("flac", 100.0, 3_500_000L))) {
                assertEqual(smaller.size(codec, duration, size), 0, Triple(codec, duration, size))
            }
        }
        patch(shutil, "which", returnValue = null) {
            assertEqual(smaller.size("flac", 100.0, 60_000_000L), 0, "without ffmpeg")
        }
    }

    @Test fun test_the_rate() {
        for ((rate, copy) in listOf(Pair(44_100, 44_100), Pair(48_000, 48_000), Pair(88_200, 44_100), Pair(96_000, 48_000), Pair(192_000, 48_000), Pair(32_000, 32_000), Pair(null, 44_100))) {
            assertEqual(smaller._rate(rate), copy)
        }
    }
}


/** What can go wrong while a copy is made or tidied, without ffmpeg. */
class MakingTest : TestCase() {
    lateinit var version: String
    lateinit var dir: Path
    lateinit var source: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        dir = root / "smaller"; source = root / "a.flac"
        dir.mkdir()
        source.writeBytes(ByteArray(100) { 'x'.code.toByte() })
        val st = source.stat()
        version = files.version(st.stSize, st.stMtime)
        for (what in listOf(patcher(smaller, "DIR", dir), patcher(smaller, "SPARE", 0L), patcher(smaller, "_sweepLater"))) {
            what.start()
            addCleanup { what.stop() }
        }
    }

    fun made(run: (List<Any?>) -> Any?): String {
        val said = patch(subprocess, "run", sideEffect = every { a -> run(a[0] as List<Any?>) }) { assertLogs(smaller.log, "WARNING") { log ->
            assertIsNone(smaller._make(source, version, 44_100, dir / "a.m4a"))
            log
        } }
        assertEqual(dir.iterdir(), listOf<Any?>(), "no copy and no half one")
        return said.output[0]
    }

    @Test fun test_ffmpeg_that_takes_too_long_leaves_nothing() {
        fun slow(command: List<Any?>): Any? {
            Path(command.last() as String).writeBytes(b("half"))
            throw subprocess.TimeoutExpired(command, 1800)
        }

        assertIn("takes too long", made(::slow))
    }

    @Test fun test_a_music_file_that_changed_meanwhile_gives_no_copy() {
        fun run(command: List<Any?>): Any? {
            Path(command.last() as String).writeBytes(b("whole"))
            os.utime(source, Pair(5, 5))
            return subprocess.CompletedProcess(command, 0, b(""), b(""))
        }

        assertIn("the file changed", made(::run))
    }

    @Test fun test_the_child_goes_on_when_its_priority_cannot_be_lowered() {
        patch(os, "nice", sideEffect = OSError("")) { nice ->
            smaller._nice()
            nice.assertCalledOnceWith(19)
        }
    }

    @Test fun test_a_folder_that_cannot_be_looked_at_is_left_as_it_is() {
        val old = dir / "old.m4a"
        old.writeBytes(b("1"))
        os.utime(old, Pair(1, 1))
        os.symlink(dir / "nowhere", dir / "gone.m4a")  // one that went just now
        smaller.sweep()
        assertTrue(old.exists())
    }

    @Test fun test_a_copy_that_is_asked_for_while_it_is_tidied_stays() {
        val old = dir / "old.m4a"
        old.writeBytes(b("1"))
        os.utime(old, Pair(1, 1))

        val lock = threading.Lock()
        val take = original(lock, "acquire")

        fun asked(blocking: Boolean, timeout: Number?): Any? {
            os.utime(old)  // it is sent again, just before the sweep takes the lock
            return take(blocking, timeout)
        }

        patch(smaller, "_lock", lock) { patch(lock, "acquire", ::asked) {
            smaller.sweep()
        } }
        assertTrue(old.exists())
    }

    @Test fun test_the_tidying_stops_once_no_copy_is_left() {
        patch(smaller, "_sweepLater") { later ->
            smaller._sweepAgain()
            later.assertNotCalled()
            (dir / "a.mp3").writeBytes(b("1"))
            smaller._sweepAgain()
            later.assertCalledOnceWith()
        }
    }
}


/** The server of test_files, with a real sound. */
open class Copies : Served() {
    lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        dir = file.parent / "smaller"
        for (what in listOf(patcher(smaller, "DIR", dir), patcher(smaller, "SPARE", 0L))) {
            what.start()
            addCleanup { what.stop() }
        }
    }

    open fun sound(seconds: Double = 2.0, rate: Int = 44_100, more: List<String> = listOf(), to: Path? = null): Long {
        val to = to ?: file
        val tone = "aevalsrc=0.4*sin(2*PI*441*t)|0.4*sin(2*PI*331*t):s=$rate:d=20"
        val end = (seconds * rate).toLong() + 789  // nothing that fits into the encoder's pieces
        val how = listOf("-af", "atrim=end_sample=$end") + more
        subprocess.run(listOf(FFMPEG, "-y", "-v", "error", "-f", "lavfi", "-i", tone) + how + listOf("-c:a", "pcm_s24le", "-f", "wav", str(to)), check = true)
        val st = to.stat()
        val c = database.conn()
        c.execute("UPDATE tracks SET codec = 'pcm_s24le', sample_rate = ?, duration = ?, size = ?, mtime = ?", rate, seconds, st.stSize, st.stMtime)
        c.commit()
        return end
    }

    open fun small(vararg headers: Pair<String, Any?>): Pair<http.client.HTTPResponse, ByteArray> {
        return ask("/api/files/1.m4a?small=1", "GET", *headers)
    }
}


class SmallerTest : Copies() {
    override fun setUp() {
        org.junit.Assume.assumeTrue("ffmpeg", FFMPEG != null)
        super.setUp()
    }

    /** What a player goes by (the edit list): samples that the encoder put before the music, and samples of music. An older
     * ffmpeg does not go by it when it reads, so it is read here. */
    fun music(body: ByteArray): Pair<Long, Long> {
        val at = body.decode("latin-1").indexOf("elst") + 4
        check(at >= 4) { "no edit list" }
        val version = body.at(at); val count = int.fromBytes(body.cut(at + 4, at + 8), "big")
        assertEqual(Pair(version, count), Pair(0, 1L))
        return Pair(int.fromBytes(body.cut(at + 12, at + 16), "big"), int.fromBytes(body.cut(at + 8, at + 12), "big"))
    }

    @Test fun test_a_copy_as_long_as_the_music() {
        val end = sound()
        val (r, body) = small()
        assertEqual(Pair(r.status, r.headers["Content-Type"]), Pair(200, "audio/mp4"))
        assertLess(len(body), file.stat().stSize * 0.5)
        assertEqual(music(body), Pair(1024L, end), "to the sample: no gap between two tracks")
        val track = json.loads(ask("/api/catalog").second)["albums"][0]["tracks"][0]
        assertEqual(str(r.headers["ETag"]).strip("\"").split(".")[0], track["version"], "the client knows it by the file's version")
        assertGreater(track["small"], len(body) * 0.5)
    }

    @Test fun test_a_high_rate_becomes_a_usual_one() {
        val end = sound(rate = 96_000)
        val (before, music) = this.music(small().second)
        assertEqual(before, 1024)
        assertAlmostEqual(music, end / 2.0, delta = 1)
    }

    @Test fun test_it_goes_on_from_where_it_was_cut_also_when_it_is_made_again() {
        sound()
        var (r, body) = small()
        val tag = str(r.headers["ETag"])
        shutil.rmtree(dir)
        val (r2, rest) = small("Range" to "bytes=5000-", "If_Match" to tag.split(".")[0] + "\"", "If_Range" to tag)
        assertEqual(Pair(r2.status, rest), Pair(206, body.cut(5000)))
        val (r3, whole) = small("Range" to "bytes=5000-", "If_Range" to "\"another\"")
        assertEqual(Pair(r3.status, whole), Pair(200, body))
    }

    @Test fun test_the_outline_is_made_meanwhile() {
        sound()
        val seen = sharedList<Int>()
        patch(smaller, "get", sideEffect = { seen.add(outline.callCount); throw TimeoutError("") }) {
            assertEqual(small().first.status, 503)
        }
        assertEqual(seen, listOf(1), "asked for before the copy is there")
        outline.assertCalledOnceWith(file, 2.0, false)
        outline.resetMock()
        assertEqual(small().first.status, 200)
        outline.assertCalledOnce()  // not once more for the copy: `soon` sees to it that it is made once
    }

    @Test fun test_a_file_that_changed() {
        sound()
        patch(smaller, "get") { made ->
            assertEqual(small("If_Match" to "\"old\"").first.status, 412)
            made.assertNotCalled()
        }
    }

    @Test fun test_one_that_has_none() {
        sound()
        file.rename(file.withSuffix(".away"))
        assertEqual(small().first.status, 404, "a disk that is unplugged is another matter")
        file.withSuffix(".away").rename(file)
        database.conn().execute("UPDATE tracks SET codec = 'mp3'")
        assertEqual(small().first.status, 410)
    }

    @Test fun test_a_file_that_ffmpeg_cannot_read() {
        sound()
        file.writeBytes(ByteArray(file.stat().stSize.toInt()) { 'x'.code.toByte() })
        assertLogs(smaller.log, "WARNING") {
            assertEqual(small().first.status, 410, "the client then asks for the file itself")
        }
        assertEqual(dir.iterdir().toList(), listOf<Path>())
    }

    @Test fun test_asked_twice_it_is_made_once_and_a_long_one_is_asked_for_again() {
        sound()
        val go = threading.Event(); val runs = sharedList<Int>(); val real = original(smaller, "_make")

        fun slow(source: Path, version: String, rate: Int?, to: Path): Any? {
            runs.add(1)
            go.wait(10)
            return real(source, version, rate, to)
        }

        patch(smaller, "_make", ::slow) { patch(smaller, "WAIT", 0.05) {
            for (x in 0 until 2) {
                val (r, body) = small()
                assertEqual(Triple(r.status, body, r.headers["Retry-After"]), Triple(503, b(""), "5"))
            }
            go.set()
            patch(smaller, "WAIT", 20.0) {
                assertEqual(small().first.status, 200)
            }
        } }
        assertEqual(runs, listOf(1))
    }

    @Test fun test_a_whole_album_from_outside_leaves_a_place_for_home() {
        val go = threading.Event(); val home = Path("/home")
        patch(
            smaller, "_make", { source: Path, _: String, _: Int?, _: Path -> if (source == home) source else { go.wait(10); null } }) { patch(
            smaller, "WAIT", 0.05) {
            for (n in 0 until 4) {
                assertRaises<TimeoutError> {
                    smaller.get(Path("/away$n"), "v", outside = true)
                }
            }
            patch(smaller, "WAIT", 5.0) {
                assertEqual(smaller.get(home, "v"), home)
            }
            val jobs = smaller._making.values.toList()
            go.set()
            for (job in jobs) {
                job.result(5)
            }
        } }
    }

    @Test fun test_asking_again_from_outside_keeps_its_place_in_their_queue() {
        val go = threading.Event()
        patch(smaller, "_make", { go.wait(10); null }) { patch(smaller, "WAIT", 0.05) {
            for (_ in 0 until 2) {
                assertRaises<TimeoutError> {
                    smaller.get(Path("/away"), "v", outside = true, whose = "kim")
                }
            }
            assertEqual(smaller._away.values.toMutableList(), listOf("kim"))
            val job = smaller._making.values.first()
            go.set()
            job.result(5)
        } }
    }

    @Test fun test_home_goes_past_the_queue_of_the_others() {
        val go = threading.Event(); val last = Path("/away3")
        patch(
            smaller, "_make", { source: Path, _: String, _: Int?, _: Path -> if (source == last) source else { go.wait(10); null } }) { patch(
            smaller, "WAIT", 0.05) {
            for (n in 0 until 4) {
                assertRaises<TimeoutError> {
                    smaller.get(Path("/away$n"), "v", outside = true)
                }
            }
            patch(smaller, "WAIT", 5.0) {
                assertEqual(smaller.get(last, "v"), last, "the last one in their queue")
            }
            patch(smaller, "MOST_AWAY", 3) { patch(threading, "Thread") { thread ->
                assertRaises<TimeoutError> {
                    smaller.get(Path("/one-more"), "v", outside = true)
                }
                thread.assertNotCalled()
            } }
            val jobs = smaller._making.values.toList()
            go.set()
            for (job in jobs) {
                job.result(5)
            }
        } }
        for (x in 0 until 100) {
            if (smaller._away.isEmpty() && !smaller._awayNow) {
                break
            }
            time.sleep(0.02)
        }
        assertEqual(Pair(smaller._away, smaller._awayNow), Pair(mapOf<String, String>(), false))
    }

    @Test fun test_the_turn_is_given_back_before_the_answer() {
        val seen = sharedList<Pair<Set<String>, Boolean>>()
        val real = original(Future::class, "setException")

        fun setException(job: Future<*>, e: Throwable) {
            seen.add(Pair(smaller._away.keys.toSet(), smaller._awayNow))
            real(job, e)
        }

        fun broken(source: Path, version: String, rate: Int?, to: Path): Any? {
            throw OSError("no")
        }

        patch(Future::class, "setException", ::setException) { patch(smaller, "_make", ::broken) { assertRaises<OSError> {
            smaller.get(Path("/x"), "v", outside = true)
        } } }
        assertEqual(seen, listOf(Pair(setOf<String>(), false)), "whoever asks again at once has a mark of its own")
    }

    @Test fun test_a_client_is_told_before_a_proxy_ends_its_line() {
        assertLess(smaller.WAIT, 60)
    }

    @Test fun test_copies_leave() {
        dir.mkdir()
        for ((name, age) in listOf(Pair("old", smaller.KEEP + 9), Pair("b", 60), Pair("a", 5))) {
            val f = dir / "$name.m4a"
            f.writeBytes(b("1234"))
            os.utime(f, Pair(time.time() - age, time.time() - age))
        }
        smaller.sweep()
        assertEqual(dir.iterdir().map { f -> f.stem }.toSet(), setOf("a", "b"))
        patch(smaller, "MOST", 5L) {
            smaller.sweep()
        }
        assertEqual(dir.iterdir().map { f -> f.stem }.toSet(), setOf("a"))
    }

    @Test fun test_what_the_last_run_left() {
        dir.mkdir()
        (dir / "half.part").writeBytes(b("1"))
        (dir / "whole.m4a").writeBytes(b("1"))
        smaller.start()
        assertEqual(dir.iterdir().map { f -> f.name }.toList(), listOf("whole.m4a"))
    }

    @Test fun test_many_copies_need_one_timer() {
        val before = threading.activeCount()
        for (x in 0 until 20) {
            smaller._sweepLater()
        }
        assertLessEqual(threading.activeCount(), before + 1)
    }

    @Test fun test_no_thread_now() {
        sound()
        patch(threading, "Thread", sideEffect = NoThread()) { assertRaises<OSError> {
            smaller.get(file, "v")
        } }
        assertEqual(smaller._making, mapOf<String, Any?>())
    }

    @Test fun test_no_room() {
        sound()
        patch(smaller, "SPARE", 1L shl 60) { assertLogs(smaller.log, "WARNING") {
            assertEqual(small().first.status, 500)
        } }
    }
}
