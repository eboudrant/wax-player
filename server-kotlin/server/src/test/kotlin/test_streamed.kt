/** Music made smaller while it plays (server/streamed.py, server/streamformat.py). */
package test_streamed

import base.*
import org.junit.Test
import server.*
import test_smaller.Copies
import testing.*

var FFMPEG = shutil.which("ffmpeg")
val LAME = !FFMPEG.isNullOrEmpty() && streamed.encoder().isNotEmpty()


/** Nothing left of another test. */
fun fresh(test: TestCase) {
    streamed._jobs.clear()
    streamed._began.clear()
    streamed._served.clear()
    streamed._cannot.clear()
    streamed._running.putAll(mapOf(true to null, false to null))
    streamed._speed = 0.0
    test.addCleanup { until(test, { streamed._jobs.isEmpty() }) }
    test.addCleanup { streamed.stop() }
}


fun until(test: TestCase, done: () -> Boolean, seconds: Double = 10.0) {
    val end = time.monotonic() + seconds
    while (!done()) {
        test.assertLess(time.monotonic(), end, "it did not come")
        time.sleep(0.01)
    }
}


class FormatTest : TestCase() {
    @Test fun test_the_rate() {
        for ((rate, copy) in listOf(Pair(44_100, 44_100), Pair(48_000, 48_000), Pair(32_000, 32_000), Pair(88_200, 44_100), Pair(96_000, 48_000), Pair(22_050, 44_100), Pair(null, 44_100))) {
            assertEqual(streamformat.rate(rate), copy)
        }
    }

    @Test fun test_the_size_said_before_is_the_size_and_no_sample_is_lost() {
        skipUnless(LAME, "ffmpeg with LAME")
        for ((hz, lengths) in listOf(Pair(44_100, listOf(3_000, 34_559, 34_560, 34_561, 125_856, 196_963, 400_003)), Pair(48_000, listOf(100_001)), Pair(32_000, listOf(100_001)))) {
            for (n in lengths) {
                val tone = listOf("-f", "lavfi", "-i", "aevalsrc=0.4*sin(2*PI*441*t)|0.3*sin(2*PI*331*t):s=$hz:d=${s(truediv(n, hz) + 1)}")
                val made = subprocess.run(listOf(FFMPEG, "-nostdin", "-v", "error") + tone + streamformat.how(n, hz) + listOf("-"), captureOutput = true, check = true).stdout
                assertEqual(len(made), streamformat.size(n, hz), Pair(n, hz))
                val whole = streamformat.start(n, hz) + made + streamformat.END
                val heard = subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "mp3", "-i", "-", "-f", "s16le", "-"), input = whole, captureOutput = true, check = true)
                assertEqual(Pair(len(heard.stdout) / 4, heard.stderr), Pair(n, b("")), Pair(n, hz))
            }
        }
    }
}


open class Streams : Copies() {
    override fun setUp() {
        super.setUp()
        file = file.withSuffix(".wav")  // what it is: ffmpeg is told the kind of file
        fresh(this)
        val on = patcher(streamed, "isOn", returnValue = true)
        on.start()
        addCleanup { on.stop() }
    }

    open fun stream(method: String = "GET", vararg headers: Pair<String, Any?>): Pair<http.client.HTTPResponse, ByteArray> {
        val (r, body) = ask("/api/files/1.mp3?stream=1", method, *headers)
        assertEqual(r.headers["Cache-Control"], "private, no-store", r.status)
        return Pair(r, body)
    }

    fun get(vararg headers: Pair<String, Any?>) = stream("GET", *headers)
}


class StreamedTest : Streams() {
    override fun setUp() {
        org.junit.Assume.assumeTrue("ffmpeg with LAME", LAME)
        super.setUp()
    }

    @Test fun test_a_file_like_any_other() {
        val end = sound(3.0)
        // the scan's own number: the sound is a little longer than the seconds it was asked for
        database.conn().execute("UPDATE tracks SET duration = ?", truediv(end, 44_100))
        val (head, nothing) = stream("HEAD")
        assertEqual(Triple(head.status, nothing, streamed._jobs), Triple(200, b(""), mapOf<String, Any?>()), "nothing is made for it")
        var (r, body) = stream()
        assertEqual(Triple(r.status, r.headers["Content-Type"], r.headers["ETag"]), Triple(200, "audio/mpeg", head.headers["ETag"]))
        assertEqual(setOf(long(len(body))), setOf(long(head.headers["Content-Length"]), long(r.headers["Content-Length"])))
        val heard = subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "mp3", "-i", "-", "-f", "s16le", "-"), input = body, captureOutput = true, check = true)
        assertEqual(len(heard.stdout) / 4, end, "to the sample: no gap between two tracks")
        for ((piece, part) in listOf(Pair("bytes=5000-", body.cut(5000)), Pair("bytes=-128", streamformat.END), Pair("bytes=100-199", body.cut(100, 200)))) {
            val (again, got) = get("Range" to piece, "If_Match" to r.headers["ETag"]); r = again
            assertEqual(Pair(r.status, got), Pair(206, part), piece)
        }
        assertEqual(get("Range" to "bytes=${len(body)}-").first.status, 416)
        assertEqual(get("If_Match" to "\"old\"").first.status, 412)
        r = get("If_None_Match" to head.headers["ETag"]).first
        assertEqual(Pair(r.status, r.headers["Content-Length"]), Pair(304, null))
        assertEqual(get("If_Match" to "\"${files.version(file.stat().stSize, file.stat().stMtime)}\"").first.status, 200)
        shutil.rmtree(dir)
        assertEqual(stream().second, body, "made again it is the same")
    }

    @Test fun test_the_end_is_known_and_starts_nothing() {
        sound()
        assertEqual(get("Range" to "bytes=-128").second, streamformat.END)
        assertFalse(dir.exists())
    }

    @Test fun test_it_is_sent_while_it_is_made_and_a_line_without_bytes_is_cut() {
        sound(6.0)
        val go = threading.Event(); val real = original(streamed, "_write")
        addCleanup { go.set() }

        fun slow(job: streamed.Job, out: File, data: ByteArray) {
            if (job.have > 50_000) {
                go.wait(20)
            }
            real(job, out, data)
        }

        patch(streamed, "_write", ::slow) { patch(streamed, "CHUNK", 8192) { patch(streamed, "QUIET", 0.3) {
            val size = long(stream("HEAD").first.headers["Content-Length"])
            var (r, first) = cut()
            assertEqual(Pair(r.status, long(r.headers["Content-Length"])), Pair(200, size))
            assertGreater(len(first), 50_000)
            assertLess(len(first), size)
            assertEqual(len(streamed._jobs), 1, "it goes on being made")
            val (there, nothing) = cut("Range" to "bytes=${size - 5000}-")
            r = there
            assertEqual(Pair(r.status, nothing), Pair(206, b("")), "a place that is not there yet is answered, and not 416")
            go.set()
            val (after, rest) = get("Range" to "bytes=${len(first)}-", "If_Match" to r.headers["ETag"])
            r = after
            assertEqual(Pair(r.status, long(len(first) + len(rest))), Pair(206, size))
            assertEqual(first + rest, stream().second)  // QUIET no longer matters: the copy is whole
        } } }
    }

    /** An answer that ends before its time. */
    fun cut(vararg headers: Pair<String, Any?>): Pair<http.client.HTTPResponse, ByteArray> {
        val c = http.client.HTTPConnection(address.first, address.second, timeout = 20)
        addCleanup { c.close() }
        c.request("GET", "/api/files/1.mp3?stream=1", headers = headers.associate { (k, v) -> k.replace("_", "-") to v })
        val r = c.getresponse()
        val body: ByteArray
        try {
            body = r.read()
        } catch (e: http.client.IncompleteRead) {
            return Pair(r, e.partial)
        }
        fail("it was not cut: ${len(body)} bytes")
    }

    @Test fun test_a_file_that_changes_meanwhile_never_gets_its_end() {
        sound(6.0)
        val real = original(streamed, "_write")

        fun change(job: streamed.Job, out: File, data: ByteArray) {
            if (job.have != 0L) {
                os.utime(file, Pair(5, 5))
            }
            real(job, out, data)
        }

        var got: Pair<http.client.HTTPResponse, ByteArray>? = null
        patch(streamed, "_write", ::change) { assertLogs(streamed.log, "WARNING") {
            got = cut()
        } }
        val (r, body) = got!!
        assertLess(len(body), long(r.headers["Content-Length"]) - len(streamformat.END))
        until(this, { streamed._jobs.isEmpty() })
        assertEqual(dir.glob("*.mp3").toList(), listOf<Path>())
        assertEqual(stream().first.status, 410, "and until the next scan its length is not known")
    }

    @Test fun test_a_file_that_cannot_be_read() {
        sound()
        file.writeBytes(b("RIFF") + ByteArray((file.stat().stSize - 4).toInt()) { 'x'.code.toByte() })
        val st = file.stat()
        database.conn().execute("UPDATE tracks SET size = ?, mtime = ?", st.stSize, st.stMtime)
        assertLogs(streamed.log, "WARNING") {
            cut()
            until(this, { streamed._jobs.isEmpty() })
        }
        assertEqual(stream().first.status, 410, "the client plays the file itself, and nothing is tried again and again")
        assertEqual(dir.glob("*.mp3").toList(), listOf<Path>())
    }

    /** A damaged file can say anything: the copy is as long as it was said to be. */
    @Test fun test_a_length_that_is_not_true() {
        sound(2.0)
        for (says in listOf(1.0, 5.0)) {
            database.conn().execute("UPDATE tracks SET duration = ?", says)
            val (r, body) = stream()
            assertEqual(Pair(r.status, long(len(body))), Pair(200, long(r.headers["Content-Length"])), says)
        }
    }

    @Test fun test_who_gets_none() {
        sound()
        val c = database.conn()
        for (change in listOf("codec = 'mp3'", "duration = ${streamed.LONGEST + 1}", "duration = 0", "mtime = mtime + 1")) {
            val before = database.query("SELECT codec, duration, mtime FROM tracks")[0].values.toList()
            c.execute("UPDATE tracks SET $change")
            assertEqual(stream().first.status, 410, change)
            c.execute("UPDATE tracks SET codec = ?, duration = ?, mtime = ?", *before.toTypedArray())
        }
        patch(streamed, "encoder", returnValue = "") {
            assertEqual(stream().first.status, 410, "an ffmpeg without it")
        }
        patch(streamed, "isOn", returnValue = false) {
            assertEqual(stream().first.status, 410, "turned off")
        }
        patch(shutil, "diskUsage", returnValue = DiskUsage(0, 0, 10)) { patch(smaller, "SPARE", 100L) {
            assertEqual(stream().first.status, 410, "no room, and in five seconds neither")
        } }
        patch(streamed, "MOST", 1000L) {
            val (r, _) = stream()
            assertEqual(Pair(r.status, r.headers["Retry-After"]), Pair(503, "5"), "too much is being made")
        }
        assertEqual(ask("/api/files/9.mp3?stream=1").first.status, 404)
        assertEqual(stream().first.status, 200)
    }

    @Test fun test_ffmpeg_that_hangs_is_ended_and_so_is_one_that_nobody_listens_to() {
        sound()
        val made = sharedList<subprocess.Popen>()
        val real = original(subprocess, "Popen")

        fun hangs(command: Any?, stdin: Any?, stdout: Any?, stderr: Any?): Any? {  // what the server gives is handed on, as with **kw
            made.add(real(listOf("/bin/sh", "-c", "echo mistake >&2; printf x; exec sleep 60"), stdin, stdout, stderr, null, null, null, null, null, null, listOf<Int>(), false) as subprocess.Popen)
            return made.last()
        }

        patch(subprocess, "Popen", ::hangs) { patch(streamed, "QUIET", 0.2) {
            cut()
            streamed.stop()
        } }
        until(this, { streamed._jobs.isEmpty() })
        assertIsNotNone(made[0].poll(), "gone, and waited for")
        assertEqual(dir.glob("*.mp3").toList(), listOf<Path>())
    }

    @Test fun test_somebody_who_hangs_up_while_they_wait_is_no_reader() {
        sound()
        val go = threading.Event()
        addCleanup { go.set() }

        fun make(job: streamed.Job): String {
            go.wait(10)
            return "stopped"
        }

        patch(streamed, "_make", ::make) {
            val line = socket.createConnection(address)
            line.sendall(b("GET /api/files/1.mp3?stream=1 HTTP/1.0\r\n\r\n"))
            until(this, { streamed._jobs.values.any { j -> j.readers.isNotEmpty() } })
            line.close()
            until(this, { !streamed._jobs.values.any { j -> j.readers.isNotEmpty() } }, 3.0)
            go.set()
            until(this, { streamed._jobs.isEmpty() })
        }
    }

    @Test fun test_only_a_file_and_only_its_first_sound() {
        sound()
        val copy = streamed.Copy(database.getTrack(1)!!, file)
        val said = streamed._command(copy)
        val before = said.subList(0, said.indexOf("-i"))
        assertEqual(before[before.indexOf("-protocol_whitelist") + 1], "file")
        assertEqual(before[before.indexOf("-f") + 1], "wav")
        assertEqual(said[said.indexOf("-i") + 1], "file:${s(file)}")
    }
}


class SettingTest : TestCase() {
    @Test fun test_off_until_it_is_turned_on() {
        patch(renderers, "loadSettings", returnValue = dictOf()) {
            assertFalse(streamed.isOn())
        }
        for ((on, can) in listOf(Pair(true, true), Pair(false, false))) {
            patch(renderers, "loadSettings", returnValue = dictOf(streamed.SETTING to on)) {
                patch(streamed, "encoder", returnValue = "1") {
                    patch(database, "libraryId", returnValue = "l") {
                        patch(database, "serverId", returnValue = "s") {
                            assertEqual("small_stream" in items(hello.answer()["can"]), can)
                        }
                    }
                }
            }
        }
    }
}


/** Which ffmpeg there is, without running one. */
class EncoderTest : TestCase() {
    override fun setUp() {
        streamed._encoder.cacheClear()
        addCleanup { streamed._encoder.cacheClear() }
    }

    fun said(encoders: ByteArray, block: () -> Unit) {
        patch(subprocess, "run", sideEffect = every { a -> subprocess.CompletedProcess(a[0], 0, stdout = if ("-encoders" in a[0]) encoders else b("ffmpeg 1")) }) { block() }
    }

    @Test fun test_named_only_when_it_has_the_encoder() {
        said(" A..... ${streamformat.ENCODER} MP3".encode()) {
            assertEqual(len(streamed.encoder()), 8)
            assertEqual(streamed.public()["off"], "")
        }
        streamed._encoder.cacheClear()
        said(b(" A..... aac")) { patch(streamed, "isOn", returnValue = true) {
            assertEqual(Pair(streamed.encoder(), streamed.ready()), Pair("", false))
            assertIn("cannot make MP3", streamed.public()["off"])
        } }
    }

    @Test fun test_an_ffmpeg_that_does_not_run_has_none() {
        for (broken in listOf(FileNotFoundError(), subprocess.TimeoutExpired("ffmpeg", 20))) {
            subTest(msg = repr(broken)) { patch(subprocess, "run", sideEffect = broken) {
                assertEqual(streamed.encoder(), "")
            } }
        }
    }

    @Test fun test_turning_it_off_ends_what_is_being_made() {
        patch(renderers, "saveSettings") { kept -> patch(streamed, "stop") { stop ->
            streamed.turnOn(true)
            stop.assertNotCalled()
            streamed.turnOn(false)
            stop.assertCalledOnceWith()
            kept.assertCalledWith(streamed.SETTING to false)
        } }
    }
}


/** A program that is over, and says what it is told to. */
class FakeFfmpeg(out: ByteArray = b(""), var status: Int = 0, err: ByteArray = b("")) :
    subprocess.Popen(listOf("true"), null, null, null, null, null, null, null, null, null, listOf(), false, Unit) {
    val out = io.BytesIO(out); val err = io.BytesIO(err)
    var killed = false
    var waited: () -> Int = { status }

    init {
        super.wait(null)
    }

    override fun wait(timeout: Number?): Int {
        return waited()
    }

    override fun kill() {
        killed = true
    }
}


/** What ffmpeg gives and what is made of it, with a pretend ffmpeg. */
class MakeTest : TestCase() {
    lateinit var copy: streamed.Copy
    lateinit var job: streamed.Job

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        val source = root / "a.wav"
        source.writeBytes(b("x"))
        val st = source.stat()
        patch(streamed, "ready", returnValue = true) { patch(streamed, "encoder", returnValue = "1") { patch(smaller, "size", returnValue = 1L) {
            copy = streamed.Copy(dictOf("duration" to 1.0, "codec" to "pcm_s16le", "sample_rate" to 44_100, "size" to st.stSize, "mtime" to st.stMtime), source)
        } } }
        copy.head = b("head"); copy.tail = b("tail"); copy.body = 10; copy.seconds = 1.0; copy.source = source; copy.path = root / "copy.mp3"; copy.size = 18
        copy.of = files.version(st.stSize, st.stMtime)
        copy.name = "copy.mp3"
        job = streamed.Job(copy, true, 1)
        job.readers["kim"] = 1
        val what = patcher(streamed, "_command", returnValue = listOf("ffmpeg"))
        what.start()
        addCleanup { what.stop() }
    }

    fun make(process: FakeFfmpeg): String {
        patch(process, "stdout", process.out) { patch(process, "stderr", process.err) { patch(process, "pid", 999_999_999) {
            patch(subprocess, "Popen", returnValue = process) { patch(os, "setpriority", sideEffect = OSError()) {
                return streamed._make(job)
            } }
        } } }
    }

    @Test fun test_whole_when_ffmpeg_gave_what_was_said_also_if_its_priority_stays() {
        assertEqual(make(FakeFfmpeg(b("0123456789"))), "")
        assertEqual(copy.path.readBytes(), b("head0123456789tail"))
    }

    @Test fun test_why_there_is_none() {
        for ((process, why) in listOf(
            Pair(FakeFfmpeg(b("01234567890")), "longer than it was said"),
            Pair(FakeFfmpeg(b("01234")), "5 bytes, not 10"),
            Pair(FakeFfmpeg(b("0123456789"), 1, b("bad input\n")), "bad input"),
        )) {
            subTest(why) {
                job.have = 0
                assertIn(why, make(process))
                assertFalse(copy.path.readBytes().decode("latin-1").endsWith("tail"))
                assertTrue(process.killed)
            }
        }
    }

    @Test fun test_nothing_is_begun_for_a_job_given_up_already() {
        job.stopped = true
        patch(subprocess, "Popen") { popen ->
            assertEqual(streamed._make(job), "stopped")
            popen.assertNotCalled()
        }
    }

    @Test fun test_ended_while_it_is_made_when_nobody_reads_it() {
        job.readers.clear()
        job.left -= streamed.IDLE + 1
        val process = FakeFfmpeg(b("0123456789"))
        assertEqual(make(process), "stopped")
        assertTrue(job.stopped && process.killed)
    }

    @Test fun test_given_up_at_the_very_end_it_gets_no_end() {
        val process = FakeFfmpeg(b("0123456789"))

        fun givenUp(): Int {
            job.stopped = true
            return 0
        }

        process.waited = ::givenUp
        assertEqual(make(process), "stopped")
        assertFalse(copy.path.readBytes().decode("latin-1").endsWith("tail"))
    }

    /** `_work` for this job, as its thread does it. */
    fun work(make: (streamed.Job) -> String) {
        job.begun = time.monotonic()
        val jobs = sharedMap<String, streamed.Job>(); jobs["copy.mp3"] = job
        patch(streamed, "_make", make) { patch(streamed, "_jobs", jobs) {
            patch(streamed, "_running", mutableMapOf<Boolean, streamed.Job?>(true to job, false to null)) { patch(smaller, "_sweepLater") {
                streamed._work(job, true)
                assertEqual(Pair(streamed._jobs, streamed._running[true]), Pair(dictOf(), null))
            } }
        } }
    }

    @Test fun test_a_full_disk_is_no_reason_to_give_the_file_up_for_good() {
        fun full(job: streamed.Job): String {
            job.copy.path.writeBytes(b("half"))
            throw OSError(28, "No space left on device", str((job.copy as streamed.Copy).source))
        }

        patch(streamed, "_cannot", mutableMapOf<String, Double>()) { assertLogs(streamed.log, "WARNING") { log ->
            work(::full)
            assertEqual(streamed._cannot, dictOf())
            assertNotIn("a.wav", log.output[0])
        } }
        assertEqual(Pair(job.failed, copy.path.exists()), Pair(true, false))
    }

    @Test fun test_what_cannot_be_made_is_remembered_and_the_list_stays_short() {
        patch(streamed, "_cannot", (0 until 1000).associate { n -> str(n) to 0.0 }.toMutableMap()) { assertLogs(streamed.log, "WARNING") {
            work({ _ -> "broken" })
            assertEqual(streamed._cannot.keys.toList(), listOf("copy.mp3"))
        } }
    }

    @Test fun test_what_breaks_unforeseen_still_frees_the_lane() {
        fun broken(job: streamed.Job): String {
            job.copy.path.writeBytes(b("half"))
            throw ValueError("boom")
        }

        patch(streamed, "_cannot", mutableMapOf<String, Double>()) {
            job.begun = time.monotonic()
            assertRaises<ValueError> {
                work(::broken)
            }
            assertEqual(streamed._cannot, dictOf())
        }
        assertFalse(copy.path.exists())
    }

    @Test fun test_a_disk_error_without_words_is_named_by_its_kind() {
        fun full(job: streamed.Job): String {
            throw OSError()
        }

        assertLogs(streamed.log, "WARNING") { log ->
            work(::full)
            assertIn("OSError", log.output[0])
        }
    }

    @Test fun test_one_that_was_given_up_can_be_asked_again() {
        job.stopped = true
        patch(streamed, "_cannot", mutableMapOf<String, Double>()) {
            work({ _ -> "stopped" })
            assertEqual(streamed._cannot, dictOf())
        }
    }
}


class FakeCopy(override val name: String, override val size: Long = 1000) : streamed.Wanted {
    override val tail = b("tail")
    override val path = smaller.DIR / name
}


/** Who is next, without ffmpeg. */
class TurnsTest : TestCase() {
    lateinit var on: Mock
    lateinit var made: MutableList<String>
    lateinit var go: threading.Semaphore

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for (what in listOf(patcher(smaller, "DIR", Path(tmp.name)), patcher(smaller, "SPARE", 0L), patcher(smaller, "_sweepLater"))) {
            what.start()
            addCleanup { what.stop() }
        }
        val isOn = patcher(streamed, "isOn", returnValue = true)
        on = isOn.start()
        addCleanup { isOn.stop() }
        fresh(this)
        made = sharedList(); go = threading.Semaphore(0)

        fun make(job: streamed.Job): String {
            made.add(job.copy.name)
            while (!go.acquire(timeout = 0.02)) {
                if (job.stopped || job.idle()) {
                    return "stopped"
                }
            }
            job.copy.path.writeBytes(ByteArray(job.copy.size.toInt()) { 'x'.code.toByte() })
            return ""
        }

        val making = patcher(streamed, "_make", ::make)
        making.start()
        addCleanup { making.stop() }
    }

    fun ask(name: String, who: String = "kim", outside: Boolean = true): streamed.Reader {
        val r = streamed.Reader(FakeCopy(name), who, outside, 0, 999)
        r.enter()
        return r
    }

    @Test fun test_what_plays_goes_before_a_next_one_and_everybody_has_a_turn() {
        ask("kim-1")
        until(this, { made == listOf("kim-1") })
        for ((name, who) in listOf(Pair("kim-2", "kim"), Pair("sam-1", "sam"), Pair("sam-2", "sam"), Pair("lou-1", "lou"))) {
            ask(name, who)
        }
        for (n in 2 until 6) {
            go.release()
            until(this, { len(made) == n })
        }
        assertEqual(made.take(3), listOf("kim-1", "sam-1", "lou-1"))
        assertEqual(made.drop(3), listOf("kim-2", "sam-2"), "then the one who waited longest")
        go.release()
    }

    @Test fun test_nobody_waits_long_behind_a_long_track() {
        ask("long")
        until(this, { made == listOf("long") })
        ask("sam-1", "sam")
        patch(streamed, "PATIENCE", 0) { assertRaises<streamed.No> {
            ask("sam-1", "sam")
        } }
        assertEqual(streamed._jobs.keys.toSet(), setOf("long"))
        streamed._speed = 1000.0 / (streamed.PATIENCE + 1)  // known by now: it takes longer than that
        assertRaises<streamed.No> {
            ask("sam-1", "sam")
        }
        assertEqual(Pair(streamed._jobs.keys.toSet(), len(streamed._began.getValue("sam"))), Pair(setOf("long"), 1), "nothing is begun for it")
        ask("next")  // their own next one waits for it, whatever it takes
        ask("long", "sam")
        ask("at home", "", false)
    }

    @Test fun test_home_does_not_wait_for_outside() {
        ask("kim-1")
        until(this, { made == listOf("kim-1") })
        ask("sam-1", "sam")
        ask("sam-1", "", false)  // the same one, wanted at home too
        until(this, { made == listOf("kim-1", "sam-1") })
    }

    @Test fun test_two_for_each_and_a_third_in_the_place_of_one_that_nobody_reads() {
        val one = ask("1"); val two = ask("2")
        assertRaises<streamed.NotNow> {
            ask("3")
        }
        one.exit(null)
        ask("3")
        until(this, { "1" !in streamed._jobs })
        assertEqual(streamed._jobs.keys.toSet(), setOf("2", "3"))
        two.exit(null)
        ask("2", "sam")
        ask("4")
        assertEqual(streamed._jobs.keys.toSet(), setOf("2", "3", "4"), "one that somebody else wants is not ended")
    }

    @Test fun test_who_goes_on_to_another_track_does_not_wait_for_the_one_they_left() {
        ask("next").exit(null)
        until(this, { made == listOf("next") })
        patch(streamed, "LEFT", 0.3) {
            time.sleep(0.4)
            assertEqual(streamed._jobs.keys.toSet(), setOf("next"), "a line that is cut for a moment ends nothing")
            ask("picked")
            until(this, { made == listOf("next", "picked") }, 3.0)
        }
        assertEqual(streamed._jobs.keys.toSet(), setOf("picked"))
    }

    @Test fun test_another_track_that_is_tapped_begins_at_once() {
        patch(streamed, "LEFT", 60.0) {
            val playing = ask("playing")
            until(this, { made == listOf("playing") })
            playing.exit(null)
            val first = ask("tapped")
            until(this, { made == listOf("playing", "tapped") }, 0.5)
            ask("again")  // a client that opens the new one before it closes the old one
            first.exit(null)
            until(this, { made == listOf("playing", "tapped", "again") }, 0.5)
        }
    }

    @Test fun test_a_jump_in_what_plays_does_not_end_it_while_the_next_one_waits() {
        val playing = ask("playing")
        until(this, { made == listOf("playing") })
        ask("next")
        streamed._jobs.getValue("next").asked -= 20  // fetched ahead a while ago
        playing.exit(null)
        time.sleep(0.3)
        ask("playing")
        time.sleep(streamed.LEFT)
        assertEqual(Pair(made, streamed._jobs.keys.toSet()), Pair(listOf("playing"), setOf("playing", "next")))
    }

    @Test fun test_somebody_elses_track_is_not_ended_by_it() {
        val both = ask("playing")
        ask("playing", "sam").exit(null)
        until(this, { made == listOf("playing") })
        both.exit(null)
        ask("tapped")
        time.sleep(0.2)
        assertEqual(made, listOf("playing"), "sam may only have jumped in it")
    }

    @Test fun test_the_one_they_listen_to_goes_first() {
        ask("sams", "sam")
        until(this, { made == listOf("sams") })
        ask("next").exit(null)
        ask("picked")
        go.release()
        until(this, { made == listOf("sams", "picked") })
    }

    @Test fun test_whoever_is_refused_keeps_what_they_had() {
        ask("1")
        ask("2").exit(null)
        (smaller.DIR / "old.mp3").writeBytes(ByteArray(1000) { 'x'.code.toByte() })
        patch(streamed, "STARTS", 2) { assertRaises<streamed.No> { ask("3") } }
        patch(streamed, "WAITING", 2) { assertRaises<streamed.NotNow> { ask("3") } }
        patch(streamed, "MOST", 2500L) { assertRaises<streamed.NotNow> { ask("3") } }
        streamed._cannot["3"] = time.monotonic()
        assertRaises<streamed.No> {
            ask("3")
        }
        streamed._cannot.clear()
        patch(streamed, "MOST", 3000L) { patch(shutil, "diskUsage", returnValue = DiskUsage(0, 0, 10)) {
            for ((name, outside) in listOf(Pair("3", true), Pair("at home", false))) {
                val e = assertRaises<Exception> {
                    ask(name, "sam", outside)
                }
                assertTrue(e is streamed.No || e is streamed.NotNow, e)
            }
        } }
        assertEqual(streamed._jobs.keys.toSet(), setOf("1", "2"))
        assertTrue((smaller.DIR / "old.mp3").exists(), "no copy goes for one that is not made")
        on.returnValue = false
        assertRaises<streamed.No> {
            ask("turned off meanwhile")
        }
    }

    @Test fun test_a_copy_that_is_tidied_away_while_it_is_read() {
        val copy = FakeCopy("1")
        copy.path.writeBytes(ByteArray(1000) { 'x'.code.toByte() })
        val reader = streamed.Reader(copy, "kim", true, 0, 899)
        copy.path.unlink()
        assertEqual(b("").join(reader.pieces({ null }).toList()), ByteArray(900) { 'x'.code.toByte() })
        reader.exit(null)
    }

    @Test fun test_a_line_that_is_cut_ends_nothing_by_itself() {
        ask("1").exit(null)
        assertEqual(streamed._jobs.keys.toSet(), setOf("1"))
        patch(streamed, "IDLE", 0.0) {
            until(this, { streamed._jobs.isEmpty() })
        }
    }

    @Test fun test_not_without_end() {
        patch(streamed, "STARTS", 3) { patch(streamed, "WITHIN", 0.6) {
            for (n in 0 until 3) {
                ask(str(n)).exit(null)
            }
            assertRaises<streamed.No> {
                ask("one more")
            }
            ask("sams", "sam")
            time.sleep(0.7)
            ask("later")
        } }
    }

    @Test fun test_the_oldest_copy_goes_for_a_new_one() {
        for (n in 0 until 3) {
            val f = smaller.DIR / "$n.mp3"
            f.writeBytes(ByteArray(1000) { 'x'.code.toByte() })
            os.utime(f, Pair(1000 + n, 1000 + n))
        }
        patch(streamed, "MOST", 3000L) {
            ask("new.mp3")
        }
        assertEqual(smaller.DIR.glob("*.mp3").map { f -> f.name }.toSet(), setOf("1.mp3", "2.mp3"))
        patch(streamed, "MOST", 1500L) { assertRaises<streamed.NotNow> {
            ask("another.mp3")
        } }
    }

    @Test fun test_somebody_removed_is_not_kept_waiting() {
        val reader = ask("1")

        fun gone(): Any? {
            throw ConnectionResetError()
        }

        val began = time.monotonic()
        assertRaises<ConnectionResetError> {
            reader.pieces(::gone).toList()
        }
        assertLess(time.monotonic() - began, 3)
    }

    @Test fun test_one_that_is_ending_is_asked_for_again_later() {
        ask("1")
        until(this, { made == listOf("1") })
        streamed._jobs.getValue("1").stopped = true
        assertRaises<streamed.NotNow> {
            ask("1", "sam")
        }
    }

    @Test fun test_refused_after_waiting_too_long_the_wish_is_taken_back() {
        ask("long")
        until(this, { made == listOf("long") })
        ask("sam-1", "sam").exit(null)
        ask("sam-1", "lou")
        streamed._jobs.getValue("sam-1").asked -= streamed.PATIENCE + 1
        assertRaises<streamed.No> {
            ask("sam-1", "sam")
        }
        assertEqual(streamed._jobs.getValue("sam-1").people.keys.toSet(), setOf("lou"), "kept for the other one")
        assertRaises<streamed.No> {
            ask("sam-1", "lou")
        }
        assertNotIn("sam-1", streamed._jobs)
    }

    @Test fun test_the_one_being_made_for_outside_stays_in_that_line_when_home_wants_it() {
        ask("1")
        until(this, { made == listOf("1") })
        ask("1", "", false)
        assertTrue(streamed._jobs.getValue("1").outside)
    }

    @Test fun test_no_thread_now() {
        val reader: streamed.Reader
        patch(threading, "Thread", sideEffect = NoThread()) {
            reader = ask("1")
        }
        assertEqual(Triple(streamed._jobs, streamed._running[true], reader.job!!.failed), Triple(dictOf(), null, true))
        assertEqual(reader.pieces({ null }).toList(), listOf<Any?>())
    }

    @Test fun test_the_list_of_who_was_served_stays_short() {
        streamed._served.putAll((0 until 1000).associate { n -> "p$n" to n.toDouble() })
        ask("1")
        assertEqual(Triple(len(streamed._served), "p0" in streamed._served, "kim" in streamed._served), Triple(1000, false, true))
    }

    @Test fun test_nothing_can_be_written_where_the_copies_lie() {
        val there = smaller.DIR / "a-file"
        there.writeBytes(b(""))
        patch(smaller, "DIR", there) { assertLogs(streamed.log, "WARNING") { assertRaises<streamed.No> {
            ask("1")
        } } }
        assertEqual(streamed._jobs, dictOf())
    }

    @Test fun test_a_copy_that_goes_while_the_room_is_looked_at() {
        os.symlink(smaller.DIR / "nowhere", smaller.DIR / "gone.mp3")
        ask("1")
        assertEqual(streamed._jobs.keys.toSet(), setOf("1"))
    }

    @Test fun test_a_file_given_up_or_cut_short_while_it_is_read() {
        val reader = ask("1")
        reader.job!!.have = 500
        assertEqual(reader.pieces({ null }).toList(), listOf<Any?>(), "not there any more")
        reader.job!!.copy.path.writeBytes(b(""))
        assertEqual(reader.pieces({ null }).toList(), listOf<Any?>())
    }

    /** A job as it would stand, without a thread. */
    fun held(name: String, people: Map<String, Int>, begun: Double = 0.0, stopped: Boolean = false): streamed.Job {
        val job = streamed.Job(FakeCopy(name), true, len(streamed._jobs)); streamed._jobs[name] = job
        job.people.putAll(people)
        job.begun = begun; job.stopped = stopped
        return job
    }

    @Test fun test_only_a_wish_of_the_same_people_that_still_waits_ends_one_early() {
        val left = held("left", mapOf("kim" to 1), begun = 1.0)
        left.left -= streamed.LEFT + 1
        for (other in listOf(
            held("of-sam", mapOf("sam" to 2)),
            held("unread", mapOf("kim" to 3)),
            held("begun", mapOf("kim" to 4), begun = 1.0),
        )) {
            if (other.copy.name != "unread") {
                other.readers["x"] = 1
            }
            assertFalse(left.idle(), other.copy.name)
        }
        streamed._jobs.getValue("unread").readers["kim"] = 1
        assertTrue(left.idle())
        streamed._jobs.clear()
    }

    @Test fun test_one_that_is_stopped_or_idle_is_not_begun_and_counts_for_nobody() {
        val gone = held("gone", mapOf("kim" to 1), stopped = true)
        gone.readers["kim"] = 1
        held("idle", mapOf("kim" to 2)).left -= streamed.IDLE + 1
        val next_ = held("next", mapOf("kim" to 3))
        next_.readers["kim"] = 1
        patch(threading, "Thread", returnValue = threading.Thread({})) { thread ->
            streamed._next(true)
            assertEqual(Pair(streamed._running[true], thread.callCount), Pair(next_, 1))
        }
        patch(threading, "Thread", returnValue = threading.Thread({})) { thread ->
            streamed._next(true)
            thread.assertNotCalled()
        }
        streamed._running[true] = null
        streamed._jobs.clear()
    }

    @Test fun test_one_that_is_stopped_already_is_not_given_up_again() {
        val old = held("old", mapOf("sam" to 1), stopped = true)
        old.left -= streamed.IDLE + 1
        patch(old, "giveUp") { giveUp -> patch(streamed, "_next") {
            ask("new")
            giveUp.assertNotCalled()
        } }
        streamed._jobs.clear()
    }

    @Test fun test_a_copy_that_is_being_made_is_no_old_one_to_clear_away() {
        held("being.mp3", mapOf("sam" to 1)).readers["sam"] = 1
        for ((name, size, at) in listOf(Triple("being.mp3", 1000, 1000), Triple("other.mp3", 2500, 2000))) {
            (smaller.DIR / name).writeBytes(ByteArray(size) { 'x'.code.toByte() })
            os.utime(smaller.DIR / name, Pair(at, at))
        }
        patch(streamed, "MOST", 4000L) { patch(streamed, "_next") {
            ask("new.mp3")
        } }
        assertEqual(smaller.DIR.glob("*.mp3").map { f -> f.name }.toList(), listOf("being.mp3"))
        streamed._jobs.clear()
    }

    @Test fun test_a_reader_of_one_that_was_given_up_gets_nothing() {
        val reader: streamed.Reader
        patch(streamed, "_next") {
            reader = ask("1")
        }
        reader.job!!.stopped = true
        assertEqual(reader.pieces({ null }).toList(), listOf<Any?>())
        streamed._jobs.clear()
    }

    @Test fun test_one_who_never_asked_for_it_takes_nothing_from_who_did() {
        ask("long")
        until(this, { made == listOf("long") })
        ask("sam-1", "sam")
        streamed._jobs.getValue("sam-1").asked -= streamed.PATIENCE + 1
        assertRaises<streamed.No> {
            ask("sam-1", "lou")
        }
        assertEqual(streamed._jobs.getValue("sam-1").people.keys.toSet(), setOf("sam"))
    }

    @Test fun test_a_kind_of_file_that_ffmpeg_is_not_told_to_read() {
        val source = smaller.DIR / "a.ogg"
        source.writeBytes(ByteArray(100) { 'x'.code.toByte() })
        patch(streamed, "ready", returnValue = true) { assertRaises<streamed.No> {
            streamed.Copy(dictOf("duration" to 10, "codec" to "flac", "size" to 100, "mtime" to source.stat().stMtime), source)
        } }
    }

    @Test fun test_how_long_it_still_takes() {
        val job = streamed.Job(FakeCopy("1", streamed.CHUNK * 4L), true, 1)
        job.begun = time.monotonic() - 2
        assertEqual(job.toGo(), 0.0, "nothing known yet")
        job.have = streamed.CHUNK * 2L
        assertAlmostEqual(job.toGo(), 2, delta = 0.2)
    }

    /** A program for a job: what its `kill` and `wait` do. */
    class Program(val kills: Mock, val waits: Mock) : subprocess.Popen(listOf("true"), null, null, null, null, null, null, null, null, null, listOf(), false, Unit) {
        init {
            super.wait(null)
        }

        override fun kill() {
            kills()
        }

        override fun wait(timeout: Number?): Int {
            return waits(timeout) as Int? ?: 0
        }
    }

    @Test fun test_a_program_that_is_gone_already_can_be_given_up() {
        val job = streamed.Job(FakeCopy("1"), true, 1)
        job.process = Program(Mock(sideEffect = ProcessLookupError()), Mock())
        streamed._turn.hold {
            job.giveUp()
        }
        assertTrue(job.stopped)
    }

    @Test fun test_stop_does_not_wait_for_ever() {
        val job = streamed.Job(FakeCopy("1"), true, 1); streamed._jobs["1"] = job
        val process = Program(Mock(), Mock(sideEffect = subprocess.TimeoutExpired("ffmpeg", 2)))
        job.process = process
        streamed._running[true] = job
        streamed.stop()
        process.kills.assertCalledOnceWith()
        process.waits.assertCalledOnceWith(2)
        streamed._jobs.clear()
        streamed._running[true] = null
    }

    @Test fun test_what_the_last_run_left() {
        val size = streamformat.RECIPE
        val (whole, half, other) = listOf("a-1-2.m${size}abcdef01${f(10, "x")}.mp3", "b-1-2.m${size}abcdef01${f(99, "x")}.mp3", "c.m4a").map { n -> smaller.DIR / n }
        for (f in listOf(whole, half, other)) {
            f.writeBytes(ByteArray(10) { 'x'.code.toByte() })
        }
        (smaller.DIR / "odd.mp3").writeBytes(b("x"))  // no size in its name: left alone
        streamed.tidyUp()
        assertEqual(smaller.DIR.iterdir().map { f -> f.name }.toSet(), setOf(whole.name, other.name, "odd.mp3"))
    }
}
