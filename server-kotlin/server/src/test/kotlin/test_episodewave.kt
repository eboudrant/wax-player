/** The outline of an episode (server/episodewave.py): fetched once whole from a pretend publisher, read by the real ffmpeg, an invented podcast. */
package test_episodewave

import base.*
import kotlin.math.abs
import org.junit.Test
import server.*
import server.server as entry  // server.py: in a test of the publisher `server` is the pretend one
import test_outward.Pretend
import testing.*

val PLAYLIST = b("#EXTM3U\u000a#EXT-X-TARGETDURATION:9\u000a#EXTINF:9,\u000ahttps://files.example/part.ts\u000a#EXT-X-ENDLIST\u000a")
var PACE = episodewave.PACE
val CONCAT = b("ffconcat version 1.0\u000afile '/etc/hosts'\u000a")
val SVG = b("<svg xmlns=\u0022http://www.w3.org/2000/svg\u0022><image href=\u0022file:///etc/hosts\u0022/></svg>")


val _made = sharedMap<List<Any?>, ByteArray>()  // @functools.cache


/** The first half quiet, the second half loud. */
fun sound(vararg how: String, seconds: Int = 8, quiet: Int = 4): ByteArray = _made.getOrPut(listOf(how.toList(), seconds, quiet)) {
    with_(tempfile.TemporaryDirectory()) { d ->
        val out = Path(d) / "out"
        val tone = "sine=frequency=300:duration=$seconds:sample_rate=44100,volume='if(lt(t,$quiet),0.05,0.8)':eval=frame"
        subprocess.run((listOf(config.FFMPEG, "-v", "error", "-f", "lavfi", "-i", tone) + how + listOf(str(out))), check = true)
        out.readBytes()
    }!!
}


fun mp3(seconds: Int = 8, quiet: Int = 4) = sound("-c:a", "libmp3lame", "-f", "mp3", seconds = seconds, quiet = quiet)


class Outlines : test_podcastrelay.Publisher() {
    lateinit var ran: SharedList<Pair<List<String>, Map<String, Any?>>>
    override fun setUp() {
        skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
        super.setUp()
        sound = mp3()
        for (p in listOf(
            patcher(episodewave, "_job", null), patcher(episodewave, "_done", sharedMap<Long, Double>()), patcher(episodewave, "_fetched", listOf<Any?>()),
            patcher(episodewave, "PACE", 1e9), patcher(episodewave, "SHORT", 0.0), patcher(episodewave, "GO_ON", listOf(0.0, 0.0)),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        ran = sharedList()
        val real = original(subprocess, "Popen")

        fun popen(
            command: Any?, stdin: Any?, stdout: Any?, stderr: Any?, preexecFn: Any?, cwd: Any?, env: Map<String, String>?, user: Any?, group: Any?, extraGroups: Any?,
            passFds: Any?, startNewSession: Any?,
        ): Any? {
            if (!env.isNullOrEmpty()) {  // not the test's own
                ran.add(Pair(command as List<String>, mapOf("stdin" to stdin, "stdout" to stdout, "stderr" to stderr, "env" to env)))
            }
            return real(command, stdin, stdout, stderr, preexecFn, cwd, env, user, group, extraGroups, passFds ?: listOf<Int>(), startNewSession ?: false)
        }

        val p = patcher(subprocess, "Popen", ::popen)
        p.start()
        addCleanup { p.stop() }
        addCleanup { over() }
    }

    fun over() {
        val end = time.monotonic() + 20
        while (episodewave._job != null && time.monotonic() < end) {
            time.sleep(0.01)
        }
        assertIsNone(episodewave._job)
    }

    /** What the relay knows of the file that plays. */
    fun plays(size: Long? = null, at: String? = null) {
        val url = test_podcastrelay.URL
        val file = podcastrelay.File(url, at or { url }, if (size == null) len(sound).toLong() else size, "", "audio/mpeg", "v")
        podcastrelay._known[number] = Pair(file, time.monotonic())
    }

    fun wants(number: Long? = null, who: String = "main", size: Long? = null, at: String? = null): Dict? {
        plays(size, at)
        episodewave.want(number ?: this.number, who)
        over()
        assertEqual(if (episodewave.folder().isDir()) episodewave.folder().glob("*") else listOf<Any?>(), listOf<Any?>(), "no file stays")
        return episodewave.get(this.number, mine = false)
    }

    /** As if nothing was tried yet, but for how often its publisher did not answer. */
    fun again() {
        episodewave._done.clear()
        episodewave._seen.clear()
        shutil.rmtree(episodelevels.folder(), ignoreErrors = true)
        database.lock().hold {
            database.conn().execute("DELETE FROM podcast_outlines")
            database.conn().commit()
        }
    }

    /** Seconds until it may be tried again. */
    fun due(): Double {
        return database.query("SELECT due FROM podcast_outlines")[0].num("due") - time.time()
    }

    fun fetched(): Int {
        return len(server.asked_)
    }

    // ── the outline ──

    @Test fun test_quiet_then_loud() {
        assertIsNone(episodewave.get(number, mine = false))
        assertFalse(episodewave.there(number))
        val got = wants()
        assertEqual(len(got["points"]), 1000)
        assertAlmostEqual(got!!.num("duration"), 8, delta = 0.6)
        assertLess(got.list<Int>("points").cut(20, 450).max(), 150)
        assertGreater(got.list<Int>("points").cut(560, 940).min(), 240)
        assertTrue(episodewave.there(number))
        assertEqual(wants(), got)
        episodewave._done.clear()  // the server started anew
        wants()
        assertEqual(Pair(fetched(), len(ran)), Pair(1, 2), "once and for all: the outline and the levels")
    }

    /** The server plays nothing and has not seen the file: two places that it is told, half a minute apart, are enough. */
    @Test fun test_played_by_a_client_itself() {
        podcastrelay._known.clear()
        outbox._plays.clear()
        val was = episodeahead._clientAt
        addCleanup { episodeahead._clientAt = was }
        val row = database.query("SELECT podcast, title, published FROM u.podcast_episodes WHERE id = ?", number - podcasts.NUMBERS)[0]
        for ((n, x_) in listOf(Pair(40, 1.0), Pair(5, 36.0)).withIndex()) {
            val (ago, position) = x_
            val line = dictOf("id" to "wave-${f(n, "020d")}", "what" to "episode", "at" to time.time() - ago, "profile" to "main", "episode" to number, "position" to position)
            val body = dictOf("server" to database.serverId(), "now" to time.time(), "before" to null, "lines" to mutableListOf(dictOf(*line.pairs, *row.pairs, "played" to false)))
            assertEqual(outbox.take(body).list<Any?>("lines")[0]["is"], "taken")
        }
        over()
        assertEqual(len(episodewave.get(number, mine = false)["points"]), 1000)
    }

    @Test fun test_a_publisher_that_has_it_no_more_is_not_asked_all_the_time() {
        podcastrelay._known.clear()
        val rests = listOf(3600, 4 * 3600, 16 * 3600, 86_400, 86_400)
        for ((status, again) in (rests.map { r -> Pair(404, r.toDouble()) } + listOf(Pair(503, episodewave.SOON)))) {  // 503: no room here, not its fault
            this.again()
            patch(podcastrelay, "file", sideEffect = podcastrelay.Failed(status)) {
                episodewave.want(number, "main")
                over()
            }
            assertAlmostEqual(due(), again, delta = 30)
        }
        this.again()
        assertIsNotNone(wants())
        assertEqual(episodewave._refused, dictOf(), "it answered: from the beginning the next time")
    }

    @Test fun test_a_job_that_ends_while_somebody_looks() {
        val job = episodewave._Job(number, who = "main")
        job.part = sharedList(*Array(50) { -20.0 })

        fun ends(): Any? {
            episodewave._job = null; job.part = sharedList()
            return true
        }

        patch(podcasts, "follows", sideEffect = ::ends) {
            for (look in listOf({ episodewave.step(number, "main", 60.0) }, { episodewave.part(number, "main")["until"] })) {
                episodewave._job = job; job.part = sharedList(*Array(50) { -20.0 })
                assertGreater(look(), 0)
            }
        }
    }

    @Test fun test_every_kind_that_plays() {
        for ((kind, how) in listOf(
            Pair("audio/mp4", listOf("-c:a", "aac", "-movflags", "frag_keyframe+empty_moov", "-f", "mp4")),
            Pair("audio/aac", listOf("-c:a", "aac", "-f", "adts")),
            Pair("audio/flac", listOf("-f", "flac")),
            Pair("audio/wav", listOf("-f", "wav")),
            Pair("audio/aiff", listOf("-f", "aiff")),
        )) {
            again()
            sound = sound(*how.toTypedArray())
            assertIsNotNone(wants(), kind)
            assertIn(episodewave.FORMATS[kind], ran.last().first)
        }
    }

    @Test fun test_with_a_picture_in_it() {
        with_(tempfile.TemporaryDirectory()) { d ->
            val plain = Path(d) / "a.mp3"; val out = Path(d) / "b.mp3"
            plain.writeBytes(mp3())
            val picture = listOf("-f", "lavfi", "-i", "color=red:size=600x600", "-frames:v", "1", "-map", "0:a", "-map", "1:v", "-c:a", "copy", "-c:v", "mjpeg")
            subprocess.run((listOf(config.FFMPEG, "-v", "error", "-i", str(plain)) + picture + listOf("-disposition:v", "attached_pic", str(out))), check = true)
            sound = out.readBytes()
        }
        assertIsNotNone(wants())
    }

    @Test fun test_a_short_one_and_silence() {
        sound = mp3(seconds = 1, quiet = 0)
        assertEqual(len(wants()["points"]), 1000)
        again()
        sound = sound("-af", "volume=0", "-f", "wav")
        assertIsNone(wants(), "nothing to be drawn")
    }

    @Test fun test_what_ffmpeg_is_told() {
        patchDict(os.environ, mapOf("A_SECRET" to "x")) {
            wants()
        }
        assertEqual(len(ran), 2)
        for ((x_, way) in ran.toList().zip(listOf("pipe", "file"))) {  // the outline as it comes, the levels of the file
            val (command, kw) = x_
            assertEqual((kw["env"] as Map<String, String>).keys, mutableSetOf("PATH"))
            assertFalse(command.filter { w -> "://" in w || "example" in w })
            for ((word, value) in listOf(Pair("-protocol_whitelist", way), Pair("-format_whitelist", "mp3"), Pair("-f", "mp3"), Pair("-codec_whitelist", episodewave.CODECS))) {
                val i = command.indexOf(word)
                assertEqual(command[i + 1], value)
                assertLess(i, command.indexOf("-i"))
            }
            assertTrue(command[command.indexOf("-i") + 1].startsWith(if (way == "file") "file:${s(episodewave.folder())}" else "pipe:0"))
        }
    }

    // ── while it comes ──

    /** The publisher sends `first` bytes, then waits for the gate, and sends the rest or hangs up. */
    fun slowly(body: ByteArray, first: Int, allOfIt: Boolean = true): threading.Event {
        val gate = threading.Event()
        addCleanup { gate.set() }

        fun answer(h: Pretend) {
            h.sendResponse(200)
            h.sendHeader("Content-Length", str(len(body)))
            h.endHeaders()
            h.wfile.write(body.cut(0, first))
            h.wfile.flush()
            gate.wait(10)
            if (allOfIt) {
                h.wfile.write(body.cut(first))
            }
            h.closeConnection = true
        }

        server.answers["/walk1.mp3"] = ::answer
        return gate
    }

    /** The same but for the last slice: read as it comes, ffmpeg does not know yet which silence an encoder added at the end. */
    fun alike(a: Dict?, b: Dict?) {
        assertAlmostEqual(a!!.num("duration"), b!!.num("duration"), delta = episodewave.SLICE)
        assertEqual(len(a.list<Int>("points")), len(b.list<Int>("points")))
        assertLess(truediv(a.list<Int>("points").zip(b.list<Int>("points")).sumOf { (x, y) -> abs(x - y) }, 1000), 14)
    }

    fun some(seconds: Int): Dict {
        val end = time.monotonic() + 10
        while (time.monotonic() < end) {
            val part = episodewave.part(number, "main")
            if (!part.isNullOrEmpty() && part.num("until") >= seconds) {
                return part
            }
            time.sleep(0.01)
        }
        fail("no part of it: ${episodewave._job?.let { job -> listOf(job.number, job.size, job.got, job.was, job.stopped, job.part) }}")
    }

    @Test fun test_a_part_of_it_while_it_comes() {
        for (how in listOf(listOf("-c:a", "libmp3lame", "-f", "mp3"), listOf("-c:a", "aac", "-f", "adts"), listOf("-c:a", "aac", "-movflags", "+faststart", "-f", "mp4"))) {
            again()
            sound = sound(*how.toTypedArray(), seconds = 40, quiet = 10)
            val gate = slowly(sound, len(sound).floorDiv(2))
            plays()
            episodewave.want(number, "main")
            val part = some(15)
            assertLess(part["until"], 25)
            assertEqual(len(part["points"]), part.num("until") / episodewave.SLICE)
            assertGreater(part.list<Int>("points").cut(22, 28).min(), part.list<Int>("points").cut(2, 18).max() + 60)
            assertTrue(episodewave.coming(number, "main"))
            assertIsNone(episodewave.get(number, mine = false), "who does not ask for a part is not given one")
            assertGreaterEqual(json.loads(get("/api/tracks/$number/waveform?part=1").third)["until"], part["until"])
            assertEqual(get("/api/tracks/$number/waveform")[0], 404)
            assertTrue(grows())
            assertIn("no-store", get("/api/tracks/$number/waveform?part=1").second.getAll("Cache-Control"))
            val step = grows(duration = 40.0)
            assertTrue(part.num("until") <= step && step <= 1 + episodewave.part(number, "main")!!.num("until"), "one for each second of 40, and it grows meanwhile")
            assertEqual(grows(duration = 0.0), episodewave.STEPS, "no length is known: it is as long as what came")
            gate.set()
            over()
            assertEqual(grows(), 0)
            assertIsNone(episodewave.part(number, "main"))
            val got = episodewave.get(number, mine = false)
            assertAlmostEqual(got!!.num("duration"), 40, delta = 0.6)
            again()
            server.answers["/walk1.mp3"] = ::publisher
            patch(episodewave, "COMING", listOf<String>()) {
                alike(wants(), got)
            }
        }
    }

    @Test fun test_a_part_goes_when_it_breaks_off_or_is_stopped() {
        sound = mp3(seconds = 40, quiet = 10)
        for (stopped in listOf(false, true)) {
            again()
            val gate = slowly(sound, len(sound).floorDiv(3), allOfIt = stopped)
            plays()
            episodewave.want(number, "main")
            some(5)
            if (stopped) {
                episodewave.stop()
                assertFalse(episodewave.coming(number, "main"))
            }
            gate.set()
            over()
            assertIsNone(episodewave.part(number, "main"))
            assertIsNone(episodewave.get(number, mine = false))
            assertFalse(threading.enumerate().filter { t -> "as it comes" in t.name }, "nothing goes on")
            assertEqual(episodewave.folder().glob("*").toMutableList(), listOf<Any?>())
        }
    }

    @Test fun test_a_part_only_for_whom_it_is_made() {
        val robin = profiles.add("Robin")
        sound = mp3(seconds = 40, quiet = 10)
        val gate = slowly(sound, len(sound).floorDiv(2))
        plays()
        episodewave.want(number, "main")
        some(5)
        val path = "/api/tracks/$number/waveform?part=1"
        assertEqual(get(path)[0], 200)
        profiles.use(robin) {
            assertFalse(grows(), "somebody else looks at what main plays")
        }
        assertIsNone(episodewave.part(number, robin))
        assertEqual(get(path, "X_Wax_Profile" to robin)[0], 404)
        assertNotEqual(asks("GET", path, door_)[0], 200)
        assertFalse(grows(outside = true))
        assertFalse(grows(quiet = true))
        assertIsNone(episodewave.part(number + 1, "main"))
        plays(size = 5)
        assertFalse(grows(), "another file plays by now")
        plays()
        assertTrue(grows())
        profiles.keep("incognito", true, "main")
        assertIsNone(episodewave.part(number, "main"), "in private since")
        gate.set()
    }

    @Test fun test_only_when_the_size_is_said_before() {
        fun noLength(h: Pretend) {
            h.closeConnection = true
            h.sendResponse(200)
            h.endHeaders()
            h.wfile.write(sound)
        }

        server.answers["/walk1.mp3"] = ::noLength
        assertIsNotNone(wants())
        assertFalse(ran.filter { (c, _) -> "pipe:0" in c }.map { (c, _) -> c })
    }

    @Test fun test_one_made_ahead_has_no_part() {
        plays()
        val job = episodewave.ahead(number, episodewave._key(number))
        assertTrue(job!!.over.wait(10))
        assertTrue(episodewave.there(number))
        assertFalse(ran.filter { (c, _) -> "pipe:0" in c }.map { (c, _) -> c })
    }

    /** It ends well when its input ends: that says nothing of the rest. */
    @Test fun test_ffmpeg_that_was_not_given_all_of_it() {
        sound = mp3(seconds = 40, quiet = 10)
        val real = original(episodewave._Meanwhile::class, "feed")

        fun givesUp(self: episodewave._Meanwhile, to: IO) {
            val came = mutableListOf<Any?>()

            val half = object : IO {
                override fun write(b: ByteArray): Int {
                    if (came.isNotEmpty()) {
                        throw OSError()
                    }
                    came.add(b)
                    return to.write(b.cut(0, len(b).floorDiv(2)))
                }

                override fun flush() = to.flush()

                override fun close() = to.close()
            }
            real(self, half)
        }

        patch(episodewave._Meanwhile::class, "feed", ::givesUp) {
            assertAlmostEqual(wants()!!.num("duration"), 40, delta = 0.6)
        }
        assertEqual(len(ran), 3, "read once more, whole")
    }

    @Test fun test_where_the_index_of_an_mp4_stands() {
        fun part(name: String, size: Number, more: ByteArray = b("")) = size.toBytes(4) + b(name) + more
        val ftyp = part("ftyp", 16, b("M4A \u0000\u0000\u0000\u0000"))
        with_(tempfile.TemporaryDirectory()) { d ->
            for ((body, said) in listOf(Pair(ftyp + part("moov", 9000), true), Pair(ftyp + part("free", 8) + part("moov", 9000), true), Pair(ftyp + part("mdat", 9), false),
                                        Pair(ftyp, null), Pair(ftyp.cut(0, 5), null), Pair(ftyp + part("free", 0), false), Pair(ftyp + part("free", 1L shl 31), false),
                                        Pair(ftyp + b("").join(List(20) { part("free", 8) }) + part("moov", 9), false), Pair(ftyp + part("free", 60000), null))) {
                (Path(d) / "x").writeBytes(body)
                assertIs(episodewave._indexFirst(Path(d) / "x"), said, body.cut(0, 60))
            }
        }
    }

    /** The publisher hangs up after so many bytes, each time in turn. */
    fun breaksOff(vararg cuts: Int, mark: String = "\"one\"") {
        val cuts = cuts.toMutableList()

        fun answer(h: Pretend) {
            val start = int((h.headers["Range"] or { "bytes=0-" }).cut(6, -1))
            val body = sound.cut(start)
            val more = if (mark.isNotEmpty()) dictOf("ETag" to mark) else dictOf()
            if (start != 0) {
                more["Content_Range"] = "bytes $start-${len(sound) - 1}/${len(sound)}"
            }
            h.say(if (start != 0) 206 else 200, body.cut(0, if (cuts.isNotEmpty()) cuts.removeAt(0) else len(body)), len(body), *more.pairs)
            h.closeConnection = true
        }

        server.asked_.clear()
        server.answers["/walk1.mp3"] = ::answer
    }

    @Test fun test_a_line_that_breaks_is_taken_up_where_it_broke() {
        val whole = wants()
        for ((cuts, asked) in listOf(Pair(intArrayOf(9000), listOf(null, "bytes=9000-")), Pair(intArrayOf(9000, 500), listOf(null, "bytes=9000-", "bytes=9500-")))) {
            again()
            breaksOff(*cuts)
            assertEqual(wants()!!["points"], whole!!["points"])
            assertEqual(ranges(), asked)
            assertEqual(server.asked_.cut(1).map { (_, _, sent) -> sent["If-Range"] }.toMutableSet(), mutableSetOf("\"one\""), "of the same version only")
            assertEqual(episodewave._fetched.cut(-1).sumOf { (_, size) -> size }, len(sound), "no byte twice")
        }
    }

    @Test fun test_it_is_not_taken_up_for_ever_nor_as_another_file() {
        breaksOff(9000, 500, 500, 500)
        assertIsNone(wants())
        assertEqual(len(ranges()), 3)
        again()
        patch(episodewave, "LOOKS", 400) {  // much came each time: it is counted anew
            breaksOff(9000, 500, 500, 500, 500)
            assertIsNotNone(wants())
        }
        for (mark in listOf("W/\"weak\"", "\"" + "x".repeat(200) + "\"", "\"caf\u00e9\"", "")) {
            again()
            breaksOff(9000, mark = mark)
            assertIsNone(wants(), "nothing names the version")
            assertEqual(ranges(), listOf(null))
        }
        for (said in listOf<(Pretend) -> Any?>({ h -> h.say(200, sound, "ETag" to "\"two\"") }, { h -> h.say(206, sound.cut(9000), "Content_Range" to "bytes 9000-99999/100000") })) {
            again()
            breaksOff(9000)
            val first = server.answers["/walk1.mp3"]!!
            server.answers["/walk1.mp3"] = { h: Pretend -> if (!h.headers["Range"].isNullOrEmpty()) said(h) else first(h) }
            assertIsNone(wants(), "another one by now")
        }
        again()
        breaksOff(9000)
        patch(episodewave, "GO_ON", listOf(30.0)) {
            plays()
            episodewave.want(number, "main")
            while (!((episodewave._job?.got ?: 0L) >= 9000)) {
                time.sleep(0.01)
            }
            val began = time.monotonic()
            episodewave.stop()
            over()
            assertLess(time.monotonic() - began, 5, "a stop waits for no pause")
        }
    }

    /** However often much came: one that crawls does not hold the place of the others. */
    @Test fun test_all_of_it_has_one_end() {
        patch(episodewave, "LOOKS", 400) { patch(episodewave, "LONG", 0.5) {
            breaksOff(*IntArray(50) { 500 })
            val goesOn = server.answers["/walk1.mp3"]!!
            server.answers["/walk1.mp3"] = { h: Pretend -> Pair(goesOn(h), time.sleep(0.1)) }
            assertIsNone(wants())
        } }
        assertLess(len(ranges()), 20)
        again()
        val gate = slowly(sound, len(sound).floorDiv(2))  // one line that gives a little now and then
        patch(episodewave, "LONG", 0.3) {
            plays()
            episodewave.want(number, "main")
            time.sleep(0.5)
            gate.set()
            over()
        }
        assertIsNone(episodewave.get(number, mine = false))
        assertGreater(due(), episodewave.SOON, "not at once again")
    }

    @Test fun test_an_mp4_is_read_when_it_is_whole() {
        sound = sound("-c:a", "aac", "-f", "mp4")
        assertIsNotNone(wants())
        assertFalse(ran.filter { (c, _) -> "pipe:0" in c }.map { (c, _) -> c })
    }

    @Test fun test_whatever_goes_wrong_meanwhile_the_whole_file_is_read() {
        sound = mp3(seconds = 40, quiet = 10)
        val got = wants()
        val real = original(episodewave, "_command")
        for (ends in listOf("exit 1", "kill -TERM \$\$", "exec sleep 60", null)) {
            again()
            val command = if (ends != null) listOf("/bin/sh", "-c", ends) else listOf("/nowhere/ffmpeg")
            subTest(msg = ends ?: "None") { patch(episodewave, "_command", { path: Path?, kind: String -> if (path != null) real(path, kind) else command }) { patch(episodewave, "AFTER", 0.5) {
                alike(wants(), got)
            } } }
        }
    }

    @Test fun test_one_that_comes_late_starts_nothing() {
        val gate = threading.Event()
        val real = original(episodewave._Meanwhile::class, "_run")

        fun late(self: episodewave._Meanwhile, kind: String) {
            gate.wait(5)
            real(self, kind)
        }

        val job = episodewave._Job(number)
        val after = subprocess.Popen(listOf("true"))  // a program that is over: something to know again
        patch(episodewave._Meanwhile::class, "_run", ::late) {
            val meanwhile = episodewave._Meanwhile(job, Path("/nowhere"), 1)
            meanwhile.begin("audio/mpeg")
            patch(threading.Thread::class, "join", { _: threading.Thread, _: Number? -> }) {  // it was waited for long enough
                meanwhile.end()
            }
            job.process = after
            gate.set()
            meanwhile._reads!!.join(5)
        }
        assertEqual(ran, listOf<Any?>())
        assertIs(job.process, after)
    }

    @Test fun test_a_short_one_is_measured_whole() {
        patch(episodewave, "SHORT", 600.0) {
            assertEqual(wants()!!["duration"], 8)
        }
        assertEqual(ran.map { (c, _) -> "pipe:0" in c }, listOf(true, false, false))
    }

    @Test fun test_no_thread_to_be_had() {
        sound = mp3(seconds = 40, quiet = 10)
        val start = original(threading.Thread::class, "start")

        fun none(thread: threading.Thread) {
            if ("its bytes" in thread.name) {
                throw NoThread()
            }
            start(thread)
        }

        patch(threading.Thread::class, "start", ::none) {
            assertAlmostEqual(wants()!!.num("duration"), 40, delta = 0.6)
        }
    }

    @Test fun test_a_disk_that_fails_while_it_is_handed_on() {
        sound = mp3(seconds = 40, quiet = 10)
        val real = original(Path::class, "open"); val left = sharedList(1)

        fun opened(path: Path, mode: String, buffering: Int, encoding: String?, errors: String?): Any? {
            val f = real(path, mode, buffering, encoding, errors) as File
            if (threading.currentThread().name != "episode outline, its bytes" || left.isEmpty()) {  // the one that hands it on, not who looks what it is
                return f
            }
            left.clear()
            val whole = original(f, "read"); val reads = mutableListOf(null, null)

            fun read(n: Int): Any? {
                if (reads.isEmpty()) {
                    throw OSError("the disk")
                }
                reads.removeLast()
                return whole(n)
            }

            val p = patcher(f, "read", ::read)
            p.start()
            addCleanup { p.stop() }
            return f
        }

        patch(Path::class, "open", ::opened) {
            assertAlmostEqual(wants()!!.num("duration"), 40, delta = 0.6)
        }
        assertFalse(left)
        assertEqual(len(ran), 3)
    }

    // ── what a stranger may send ──

    @Test fun test_what_is_no_sound_is_not_even_fetched_to_its_end() {
        for (body in listOf(PLAYLIST, CONCAT, SVG, b("\u001aE\u00df\u00a3") + ByteArray(300), b("RIFF\u0000\u0000\u0000\u0000AVI LIST"), b("tiny"))) {
            again()
            sound = body
            assertIsNone(wants(), body.cut(0, 9))
        }
        assertEqual(ran, listOf<Any?>())
    }

    @Test fun test_a_list_behind_a_right_beginning() {
        for (head in listOf(b("ID3\u0004\u0000\u0000\u0000\u0000\u0000\u0000"), b("ID3\u0004\u0000\u0000\u0000\u0000\u0000\u0000\u000a"))) {
            for (rest in listOf(PLAYLIST, CONCAT, SVG)) {
                again()
                sound = head + b("").join(List(50) { rest })
                val asked = fetched()
                assertIsNone(wants())
                assertEqual(fetched(), asked + 1, "nothing of what is in it is asked for")
            }
        }
    }

    /** An MP4 whose sound is said to be in a file beside it. */
    @Test fun test_a_reference_to_another_file() {
        val whole = sound("-c:a", "aac", "-f", "mp4")
        val ours = b("\u0000\u0000\u0000\u000curl \u0000\u0000\u0000\u0001"); val elsewhere = b("\u0000\u0000\u0000\u000curl \u0000\u0000\u0000\u0000")
        assertIn(ours, whole)
        sound = whole.replace(ours, elsewhere) + b("file:///etc/hosts\u0000")
        wants()
        assertIn("-enable_drefs", ran[0].first)
        assertEqual(ran[0].first[ran[0].first.indexOf("-enable_drefs") + 1], "0")
        assertEqual(fetched(), 1)
    }

    @Test fun test_cut_off_and_wrong_lengths() {
        val whole = sound

        fun hangsUp(h: Pretend, body: ByteArray, size: Int) {
            h.say(200, body, size)
            h.closeConnection = true
        }

        server.answers["/walk1.mp3"] = { h: Pretend -> hangsUp(h, whole.cut(0, 9000), len(whole)) }
        assertIsNone(wants())
        assertEqual(database.query("SELECT * FROM podcast_outlines WHERE points IS NOT NULL"), listOf<Any?>(), "only a whole file counts")
        again()
        server.answers["/walk1.mp3"] = { h: Pretend -> hangsUp(h, whole.cut(0, 200), 700_000_000) }
        assertIsNone(wants(size = 700_000_000))
        again()
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(206, whole) }
        assertIsNone(wants(), "a part that nobody asked for")

        fun noLength(h: Pretend, body: ByteArray) {
            h.closeConnection = true
            h.sendResponse(200)
            h.endHeaders()
            h.wfile.write(body)
        }

        for (body in listOf(whole.cut(0, len(whole).floorDiv(2)), whole + b("more"))) {
            again()
            server.answers["/walk1.mp3"] = { h: Pretend -> noLength(h, body) }
            assertIsNone(wants(), "nobody says that this is not all")
        }
        assertTrue(ran.all { (command, _) -> "pipe:0" in command }, "and no file of it is read")
    }

    @Test fun test_it_is_of_the_file_that_plays() {
        assertIsNone(wants(size = len(sound) + 1L), "with other advertising in it")
        assertEqual(ran, listOf<Any?>())
        again()
        server.answers["/here.mp3"] = ::publisher
        assertIsNotNone(wants(at = "https://files.example/here.mp3"))
        plays(size = 5)
        assertFalse(episodewave.there(number), "another one plays now")
        assertIsNone(episodewave.get(number, mine = false))
        plays()
        assertTrue(episodewave.there(number))
        again()
        assertIsNotNone(wants(at = "https://files.example/no-more.mp3"), "that place is gone: where the feed says")
        assertEqual(server.asked_.map { asked -> asked.second }, listOf("/walk1.mp3", "/here.mp3", "/no-more.mp3", "/walk1.mp3"))
    }

    @Test fun test_ffmpeg_that_does_not_end() {
        val slow = "import sys, time\nprint('RMS_level=-3', flush=True)\ntime.sleep(60)"
        patch(episodewave, "_command", { _: Path?, _: String -> listOf(shutil.which("python3"), "-c", slow) }) { patchMultiple(episodewave, "MOST_SECONDS" to 0.3, "AFTER" to 0.3) {
            assertIsNone(wants())
        } }
        again()
        val endless = "while True: print('RMS_level=-3' + ' ' * 5000)"
        patch(episodewave, "_command", { _: Path?, _: String -> listOf(shutil.which("python3"), "-c", endless) }) { patch(podcasts, "LONGEST", 50.0) {
            assertIsNone(wants())
        } }
    }

    // ── how much is fetched ──

    @Test fun test_one_that_failed_waits_a_day() {
        sound = SVG
        wants()
        wants()
        episodewave._done.clear()
        wants()
        assertEqual(fetched(), 1)
        episodewave._done.clear()
        val tomorrow = time.time() + 86_401
        patch(time, "time", { tomorrow }) {
            wants()
        }
        assertEqual(fetched(), 2)
    }

    @Test fun test_whatever_happens_it_waits_a_day() {
        patch(episodewave, "_outline", sideEffect = RuntimeError()) {
            wants()
        }
        episodewave._done.clear()  // the server started anew
        assertIsNone(wants())
        again()
        patch(episodewave, "_keep", sideEffect = sqlite3.OperationalError("disk")) {
            wants()
        }
        assertEqual(fetched(), 0, "it could not be written down")
        val real = original(episodewave, "_keep")
        patch(episodewave, "_keep", sideEffect = { key: String, seconds: Double, points: ByteArray?, again: Double, size: Long -> if (points == null) real(key, seconds, points, again, size) else truediv(1, 0) }) {
            episodewave._done.clear()
            wants()
            val later = time.monotonic() + 80_000
            patch(time, "monotonic", { later }) {
                episodewave.want(number, "main")
            }
        }
        assertIsNone(episodewave._job)
        assertEqual(fetched(), 1)
    }

    @Test fun test_it_leaves_room_on_the_line() {
        assertLess(truediv(outward.SOUND.most, PACE), outward.SOUND.seconds)
        var began = 0.0
        patch(episodewave, "PACE", len(sound) * 2.0) {
            began = time.monotonic()
            assertIsNotNone(wants())
        }
        assertGreater(time.monotonic() - began, 0.45)
    }

    @Test fun test_a_day_has_an_end() {
        patch(episodewave, "DAY", len(sound) + 10L) {
            assertIsNotNone(wants())
            again()
            assertIsNone(wants())
        }
        assertEqual(len(ran), 2, "the outline and the levels, once")
    }

    @Test fun test_a_full_disk() {
        patch(shutil, "diskUsage", { _: Any -> DiskUsage(0, 0, len(sound).toLong()) }) {
            assertIsNone(wants())
        }
        assertEqual(ran, listOf<Any?>())
        again()
        patch(tempfile, "mkstemp", sideEffect = OSError("disk is full")) {
            assertIsNone(wants())
        }
    }

    @Test fun test_one_at_a_time() {
        val gate = threading.Event()
        val whole = sound
        server.answers["/walk1.mp3"] = { h: Pretend -> Pair(gate.wait(5), h.say(200, whole)) }
        plays()
        for (_ in 0 until 5) {
            episodewave.want(number, "main")
        }
        assertEqual(if (episodewave.folder().isDir()) (episodewave.folder().stat().stMode and 511).toString(8) else "700", "700")
        gate.set()
        over()
        assertEqual(fetched(), 1)
    }

    // ── who and when ──

    @Test fun test_only_who_follows_it() {
        val robin = profiles.add("Robin")
        assertIsNone(wants(who = robin))
        assertEqual(fetched(), 0)
        wants()
        assertIsNotNone(episodewave.get(number, mine = true))
        profiles.use(robin) {
            assertIsNone(episodewave.get(number, mine = true), "outside")
            assertIsNotNone(episodewave.get(number, mine = false), "at home, as what plays there")
        }
    }

    @Test fun test_looking_starts_nothing() {
        val path = "/api/tracks/$number/waveform"
        assertEqual(get(path)[0], 404)
        assertEqual(get("/api/tracks/${number + 1}/waveform")[0], 404)
        assertEqual(Pair(fetched(), episodewave._job), Pair(0, null))
        wants()
        val (status, _, body) = get(path)
        assertEqual(Pair(status, len(json.loads(body)["points"])), Pair(200, 1000))
        renderers.saveSettings("podcasts" to false)
        assertEqual(get(path)[0], 404)
    }

    @Test fun test_while_they_are_off() {
        renderers.saveSettings("podcasts" to false)
        assertIsNone(wants())
        renderers.saveSettings("podcasts" to true)
        patch(config, "WAVEFORM", false) {
            assertIsNone(wants())
        }
        patch(config, "METADATA_ONLINE", false) {
            assertIsNone(wants())
        }
        assertEqual(fetched(), 0)
    }

    @Test fun test_turned_off_in_the_middle() {
        val came = threading.Event(); val gate = threading.Event()
        val whole = sound

        fun slowly(h: Pretend) {
            h.sendResponse(200)
            h.sendHeader("Content-Length", str(len(whole)))
            h.endHeaders()
            h.wfile.write(whole.cut(0, 9000))
            h.wfile.flush()
            came.set()
            gate.wait(5)
            h.wfile.write(whole.cut(9000))
        }

        server.answers["/walk1.mp3"] = ::slowly
        plays()
        episodewave.want(number, "main")
        assertTrue(came.wait(5))
        player.switchPodcasts(false)
        gate.set()
        over()
        assertEqual(database.query("SELECT * FROM podcast_outlines WHERE points IS NOT NULL"), listOf<Any?>())
        assertLess(len(ran), 2)
        player.switchPodcasts(true)
        server.answers["/walk1.mp3"] = ::publisher
        assertIsNone(wants(), "not at once")
        assertAlmostEqual(due(), episodewave.SOON, delta = 30)
        again()
        assertIsNotNone(wants(), "and later it is made after all")
    }

    @Test fun test_turned_off_while_ffmpeg_reads() {
        val slow = "import time\nprint('RMS_level=-3', flush=True)\ntime.sleep(60)"
        var began = 0.0
        patch(episodewave, "_command", { _: Path?, _: String -> listOf(shutil.which("python3"), "-c", slow) }) {
            plays()
            episodewave.want(number, "main")
            val end = time.monotonic() + 5
            while (ran.isEmpty() && time.monotonic() < end) {
                time.sleep(0.01)
            }
            time.sleep(0.1)
            began = time.monotonic()
            episodewave.stop()
            over()
        }
        assertLess(time.monotonic() - began, 5)
        assertIsNone(episodewave.get(number, mine = false))
        assertAlmostEqual(due(), episodewave.SOON, delta = 30)
    }

    /** As for an update: the process ends before the thread can write anything. */
    @Test fun test_cut_off_by_a_stop_of_the_server() {
        val came = threading.Event(); val gate = threading.Event()

        fun fetching() {
            came.set()
            gate.wait(5)
            throw RuntimeError()  // what comes after a stop does not count here
        }

        patch(episodewave, "_outline", sideEffect = ::fetching) {
            plays()
            episodewave.want(number, "main")
            assertTrue(came.wait(5))
            episodewave.stop()
            gate.set()
            over()
        }
        episodewave._done.clear()  // the server started anew
        assertIsNone(wants(), "not at once")
        assertEqual(fetched(), 0)
        episodewave._done.clear()
        val later = time.time() + episodewave.SOON + 1
        patch(time, "time", { later }) {
            assertIsNotNone(wants(), "and not a day later")
        }
    }

    @Test fun test_a_stop_before_anything_was_written_down() {
        plays()
        database.lock().hold { patch(episodewave, "_outline", sideEffect = RuntimeError()) {
            episodewave.want(number, "main")
            episodewave.stop()  // the thread waits for the database
            database._lock.release()
            try {
                over()
            } finally {
                database._lock.acquire()
            }
        } }
        assertAlmostEqual(due(), episodewave.SOON, delta = 30)
    }

    @Test fun test_a_stop_ends_ffmpeg_before_it_waits() {
        val order = mutableListOf<Any?>()
        val job = episodewave._Job(number, "k")
        job.process = object : subprocess.Popen(listOf("true"), null, null, null, null, null, null, null, null, null, listOf(), false, Unit) {
            override fun kill() {
                order.add("kill")
            }

            override fun wait(timeout: Number?): Int {
                order.add("wait")
                return 0
            }
        }
        patch(episodewave, "_job", job) { patch(episodewave, "_sooner", { _: episodewave._Job -> order.add("database") }) {
            episodewave.stop()
        } }
        assertEqual(order, listOf("kill", "database", "wait"))
    }

    @Test fun test_a_stop_takes_no_outline_away() {
        assertIsNotNone(wants())
        val key = episodewave._key(number)
        patch(episodewave, "_job", episodewave._Job(number, key)) {  // kept, and not quite over
            episodewave.stop()
        }
        assertIsNotNone(episodewave.get(number, mine = false))
    }

    @Test fun test_the_log_says_what_became_of_it() {
        val log = logging.getLogger("wax-player")
        val was = Triple(log.handlers.cut(0), log.level, log.propagate)
        addCleanup { log.handlers = was.first; log.setLevel(was.second); log.propagate = was.third }
        log.handlers = mutableListOf()
        val said = io.StringIO()
        patch(sys, "stdout", said) {
            entry._sayInTheLog()
            wants()
            again()
            sound = SVG
            wants()
        }
        val lines = said.getvalue().splitlines()
        assertEqual(lines[1], "  an episode has its waveform")
        assertEqual(lines[2], "  an episode has its meters")
        assertEqual(lines[4], "  an episode gets no waveform or meters: it is no sound that is known")
        assertNotIn("http", said.getvalue())
    }

    // ── the levels, for the VU meters ──

    fun bytesOf(got: Dict?): List<Int> {
        return base64.b64decode(got!!.str("levels")).map { x -> x.toInt() and 255 }
    }

    fun words(who: String = "main", duration: Double = 8.0, outside: Boolean = false, quiet: Boolean = false): Dict {
        episodewave._seen.clear()
        return episodewave.words(number, who, duration, outside, quiet)
    }

    fun grows(who: String = "main", duration: Double = 8.0, outside: Boolean = false, quiet: Boolean = false): Int {
        return words(who, duration, outside, quiet).int("waveform_part")
    }

    /** (there are levels, they are to come) */
    fun says(who: String = "main", duration: Double = 8.0, outside: Boolean = false, quiet: Boolean = false): Pair<Any?, Any?> {
        val said = words(who, duration, outside, quiet)
        return Pair(said["meters"], said["meters_coming"])
    }

    /** As an older version left it. */
    fun noLevels() {
        shutil.rmtree(episodelevels.folder())
        episodewave.clean()
        episodewave._done.clear()
    }

    /** Something else in place of ffmpeg's levels. */
    fun breaks(script: String, block: () -> Unit) {
        patch(episodewave, "_levelsCommand", { _: Path, _: String -> listOf(shutil.which("python3"), "-c", script) }) { block() }
    }

    @Test fun test_levels_of_both_channels() {
        val left = "aevalsrc='0.5*sin(1900*t)|0.05*sin(1900*t)':d=8:s=44100"
        with_(tempfile.TemporaryDirectory()) { d ->
            val out = Path(d) / "a.wav"
            subprocess.run(listOf(config.FFMPEG, "-v", "error", "-f", "lavfi", "-i", left, str(out)), check = true)
            sound = out.readBytes()
        }
        wants()
        val got = episodewave.levels(number, mine = false)!!
        assertEqual(Triple(got["rate"], got["frames"], got["duration"]), Triple(20, 160, 8.0))
        val (rmsL, rmsR, peakL, peakR) = bytesOf(got).cut(400, 404)
        assertAlmostEqual(truediv(rmsL, 4) - 60, -9, delta = 0.6)
        assertAlmostEqual(truediv(rmsR, 4) - 60, -29, delta = 0.6)
        assertAlmostEqual(truediv(peakL, 4) - 60, -6, delta = 0.6)
        assertAlmostEqual(truediv(peakR, 4) - 60, -26, delta = 0.6)
        assertEqual(len(episodelevels._files()), 1)
        val kept = episodelevels._files()[0]
        assertEqual(Pair((kept.stat().stMode and 511).toString(8), (kept.parent.stat().stMode and 511).toString(8)), Pair("600", "700"))
        val command = ran[1].first
        assertEqual(command[command.indexOf("-t") + 1], "21600")
        assertEqual(command[command.indexOf("-codec_whitelist") + 1], episodewave.CODECS)
    }

    @Test fun test_what_is_said_of_them() {
        val robin = profiles.add("Robin")
        assertEqual(says(), Pair(false, true), "to come")
        assertEqual(says(quiet = true), Pair(false, false))
        assertEqual(says(who = robin), Pair(false, false))
        assertEqual(says(outside = true), Pair(false, false))
        assertEqual(says(duration = 6 * 3600 + 1.0), Pair(false, false))
        val gate = threading.Event()
        val whole = sound
        server.answers["/walk1.mp3"] = { h: Pretend -> Pair(gate.wait(5), h.say(200, whole)) }
        plays()
        episodewave.want(number, "main")
        assertEqual(says(), Pair(false, true), "being made")
        gate.set()
        over()
        assertEqual(says(), Pair(true, false))
        assertEqual(says(quiet = true), Pair(true, false), "they are here")
        assertEqual(says(outside = true), Pair(true, false))
        assertEqual(says(who = robin, outside = true), Pair(false, false))
        patch(config, "WAVEFORM", false) {
            assertEqual(says(), Pair(false, false))
        }
    }

    @Test fun test_nothing_is_said_of_a_failure() {
        sound = SVG
        wants()
        assertEqual(says(), Pair(false, false))
        episodewave._done.clear()  // the server started anew
        assertEqual(says(), Pair(false, false))
    }

    @Test fun test_a_page_that_asks_each_second_reads_no_database() {
        val first = episodewave.words(number, "main", 8.0, false, false)
        patch(database, "query", sideEffect = AssertionError()) {
            assertEqual(episodewave.words(number, "main", 8.0, false, false), first)
        }
    }

    @Test fun test_an_outline_from_before_gets_its_levels() {
        val before = wants()
        noLevels()
        assertIsNone(episodewave.levels(number, mine = false))
        assertEqual(says(), Pair(false, true))
        assertEqual(wants(), before)
        assertEqual(Pair(fetched(), says()), Pair(2, Pair(true, false)))
        episodewave._done.clear()
        episodewave.clean()  // the next start
        wants()
        assertEqual(fetched(), 2)
    }

    @Test fun test_an_outline_outlives_what_goes_wrong_with_the_levels() {
        val before = wants()
        noLevels()
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404, b("")) }
        assertEqual(wants(), before)
        assertAlmostEqual(due(), 3600, delta = 30, msg = "the publisher did not answer: the first time it is asked again soon")
        assertEqual(says(), Pair(false, false))
        noLevels()
        server.answers["/walk1.mp3"] = ::publisher
        breaks("import time\nprint('frame:0', flush=True)\ntime.sleep(60)") {
            plays()
            val runs = len(ran)
            episodewave.want(number, "main")
            val end = time.monotonic() + 5
            while (len(ran) == runs && time.monotonic() < end) {
                time.sleep(0.01)
            }
            time.sleep(0.1)
            episodewave.stop()
            over()
        }
        assertEqual(episodewave.get(number, mine = false), before)
        assertAlmostEqual(due(), episodewave.SOON, delta = 30)
        assertEqual(says(), Pair(false, false))
    }

    @Test fun test_a_server_that_dies_in_the_levels_does_not_fetch_at_each_start() {
        episodewave.clean()  // the start
        patch(episodewave, "_levels", sideEffect = OutOfMemoryError()) {  // nothing is written down after it
            wants()
        }
        assertIsNotNone(episodewave.get(number, mine = false), "the outline was kept before")
        episodewave._done.clear()
        episodewave.clean()
        wants()
        assertEqual(fetched(), 1)
    }

    @Test fun test_a_stop_between_the_two() {
        val real = original(episodewave, "_whole")

        fun measured(levels: List<Double>): Any? {
            val said = real(levels)
            episodewave.stop()
            return said
        }

        patch(episodewave, "_whole", ::measured) {
            wants()
        }
        assertEqual(len(ran), 1, "no second ffmpeg")
        assertIsNotNone(episodewave.get(number, mine = false))
        assertAlmostEqual(due(), episodewave.SOON, delta = 30)
    }

    @Test fun test_a_file_that_is_to_blame_is_not_fetched_again() {
        val flood = "import sys\nfor i in range(9):\n  print('frame:1')\n  print('lavfi.astats.1.RMS_level=-3')\n  print('x' * 5000)"
        for (script in listOf("raise SystemExit(1)", "print('frame:0')\nraise SystemExit(1)", "pass", flood)) {
            again()
            episodewave.clean()
            val before = fetched()
            breaks(script) { patch(episodelevels, "MOST", 80) {
                assertIsNotNone(wants(), script)
                assertEqual(episodelevels._files().map { f -> f.stat().stSize }, listOf(0), script)
                assertIsNone(episodewave.levels(number, mine = false))
                assertEqual(says(), Pair(false, false))
                episodewave._done.clear()
                patch(time, "time", returnValue = time.time() + 90_000) {
                    wants()
                }
            } }
            assertEqual(fetched(), before + 1, script)
        }
    }

    @Test fun test_numbers_that_are_none() {
        val lines = (listOf(
            "frame:0") +
            listOf(Triple(1, "RMS", "inf"), Triple(2, "RMS", "nan"), Triple(1, "Peak", "-inf"), Triple(2, "Peak", "1e999")).map { (n, w, v) -> "lavfi.astats.$n.${w}_level=$v" }).toMutableList()
        lines += listOf("frame:1", "lavfi.astats.1.RMS_level=-20", "y".repeat(3000) + "lavfi.astats.1.RMS_level=-1", "title=lavfi.astats.1.RMS_level=0")
        breaks("print(${repr("\n".join(lines))})") {
            wants()
        }
        assertEqual(bytesOf(episodewave.levels(number, mine = false)), listOf(0, 0, 0, 0, 160, 160, 0, 0))
    }

    @Test fun test_a_long_one_has_none() {
        patch(episodelevels, "LONGEST", 5) {
            assertIsNotNone(wants())
            assertEqual(Pair(len(ran), episodelevels._files()), Pair(1, listOf<Any?>()))
            assertEqual(says(), Pair(false, false))
            val later = time.time() + 90_000
            episodewave._done.clear()
            patch(time, "time", { later }) {
                wants()
            }
        }
        assertEqual(fetched(), 1)
    }

    @Test fun test_levels_only_for_who_follows_from_outside() {
        val robin = profiles.add("Robin")
        wants()
        assertIsNotNone(episodewave.levels(number, mine = true))
        profiles.use(robin) {
            assertIsNone(episodewave.levels(number, mine = true))
            assertIsNotNone(episodewave.levels(number, mine = false))
        }
        assertIsNone(episodewave.levels(number + 999, mine = false))
    }

    @Test fun test_room_for_so_many() {
        for (n in 0 until 6) {
            episodelevels.keep("$n".repeat(64), 1, if (n.mod(2) != 0) b("\u0001\u0002\u0003\u0004") else b(""))
            os.utime(episodelevels._path("$n".repeat(64), 1), Pair(n, n))
        }
        assertIsNotNone(episodelevels.get("1".repeat(64), 1, 1.0))  // used now
        episodelevels.prune(5 * 4096)
        assertEqual(episodelevels._files().map { f -> f.name.at(0) }.toMutableSet(), mutableSetOf("1", "3", "4", "5"), "an empty one counts too")
        episodelevels.keep("5".repeat(64), 2, b("\u0001\u0002\u0003\u0004"))
        assertEqual(episodelevels._files().filter { f -> f.name.at(0) == "5" }.map { f -> f.name.cut(64) }, listOf("-2"), "another file: the one before goes")
        episodelevels.tidy(mutableSetOf("5".repeat(64)))
        assertEqual(episodelevels._files().map { f -> f.name.at(0) }, listOf("5"))
        (episodelevels.folder() / ".half").writeBytes(b("x"))
        episodelevels.clean()
        assertEqual(len(episodelevels.folder().iterdir().toMutableList()), 1)
        episodelevels._path("5".repeat(64), 2).writeBytes(zlib.compress(b("\u0001".repeat(episodelevels.MOST + 40))))
        assertIsNone(episodelevels.get("5".repeat(64), 2, 1.0), "more than there can be")
    }

    // ── what is kept ──

    @Test fun test_it_is_the_episodes_and_not_its_numbers() {
        wants()
        val c = database.conn()
        database.lock().hold {
            c.execute("UPDATE u.podcast_episodes SET key = 'another' WHERE id = 1")
            c.commit()
        }
        assertIsNone(episodewave.get(number, mine = false))
        database.lock().hold {
            podcasts.tidy(c)
            c.commit()
        }
        assertEqual(database.query("SELECT * FROM podcast_outlines"), listOf<Any?>())
    }

    @Test fun test_it_goes_with_the_podcast() {
        wants()
        val kept = database.query("SELECT key FROM podcast_outlines")
        assertNotIn("example", str(kept))
        database.lock().hold {
            val c = database.conn()
            podcasts.tidy(c)
            assertEqual(len(database.query("SELECT * FROM podcast_outlines")), 1)
            c.execute("UPDATE u.podcast_follows SET ended = 1 /* every profile */")
            podcasts.tidy(c)
            c.commit()
        }
        assertEqual(database.query("SELECT * FROM podcast_outlines"), listOf<Any?>())
    }

    @Test fun test_the_server_starts_whatever_goes_wrong() {
        wants()
        shutil.rmtree(episodelevels.folder())
        patch(Path::class, "mkdir", sideEffect = OSError(28, "no space")) { assertLogs("wax-player", "WARNING") {
            episodewave.clean()
        } }
        episodelevels.folder().writeBytes(b("a file in its place"))
        assertLogs("wax-player", "WARNING") {
            episodewave.clean()
        }
        episodelevels.folder().unlink()
        patch(database, "conn", sideEffect = sqlite3.OperationalError("full")) { assertLogs("wax-player", "WARNING") {
            episodewave.clean()
        } }
        assertFalse(episodelevels.folder().exists(), "the next start looks at the outlines again")
        episodewave.clean()
        assertTrue(episodelevels.folder().isDir())
        assertLess(due(), 0)
    }

    @Test fun test_ffmpeg_ended_by_the_system_says_nothing_of_the_file() {
        for ((ends, says) in listOf(Pair("exit 255", null), Pair("kill -TERM \$\$", null), Pair("kill -KILL \$\$", null), Pair("exit 1", false), Pair("kill -SEGV \$\$", false))) {
            subTest(ends) { patch(episodewave, "_levelsCommand", returnValue = listOf("/bin/sh", "-c", ends)) {
                again()
                assertIsNotNone(wants(), "the outline stays")
                val known = episodelevels.known(episodewave._key(number), long(len(sound)))
                assertIs(known, says, "kept as one that has none only when the file is to blame")
                assertAlmostEqual(due(), episodewave.AGAIN, delta = 60)
            } }
        }
    }

    @Test fun test_a_stop_just_before_the_outline_is_written() {
        val real = original(episodewave, "_whole")
        val seen = sharedList<Double>()

        fun measure(levels: List<Double>): Any? {
            val got = real(levels)
            episodewave.stop()
            return got
        }

        fun levels(job: episodewave._Job, path: Path, kind: String): Any? {  // the server is gone before it gets here
            seen.add(due())
            throw episodewave._No("stopped", episodewave.SOON)
        }

        patch(episodewave, "_whole", ::measure) { patch(episodewave, "_levels", ::levels) {
            assertIsNotNone(wants())
        } }
        assertAlmostEqual(seen[0], episodewave.SOON, delta = 60)
    }

    @Test fun test_what_a_stop_has_left() {
        episodewave.clean()
        episodewave.folder().mkdir()
        (episodewave.folder() / "tmpabc").writeBytes(b("left"))
        episodewave.clean()
        assertEqual(episodewave.folder().glob("*").toMutableList(), listOf<Any?>())
    }
}


/** Each way a job can go, with the publisher, ffmpeg and the database played. */
class WaveDecisionsTest : TestCase() {
    lateinit var dir: Path
    lateinit var plays: podcastrelay.File
    var follows = true
    lateinit var row: episodewave._Kept

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        dir = Path(tmp.name)
        plays = podcastrelay.File("https://files.example/a", "https://files.example/a", 10, "", "audio/mpeg", "v")
        follows = true; row = kept(null, 0.0, 0.0, false)
        episodewave._refused.clear()
        addCleanup { episodewave._refused.clear() }
        for ((obj, name, value) in listOf(
            Triple(config, "DATA_DIR", dir),
            Triple(config, "WAVEFORM", true),
            Triple(episodewave, "can", true),
            Triple(episodewave, "_job", null),
            Triple(episodewave, "_done", sharedMap<Long, Double>()),
            Triple(episodewave, "_seen", sharedMap<List<Any?>, Pair<Double, Dict>>()),
            Triple(episodewave, "_fetched", listOf<Any?>()),
            Triple(episodewave, "PACE", 1e12),
            Triple(podcasts, "ready", { true }),
            Triple(podcasts, "follows", { _: Any?, _: Any? -> follows }),
            Triple(podcastrelay, "known", { _: Any? -> plays }),
            Triple(profiles, "current", { "main" }),
            Triple(profiles, "setting", { _: Any?, _: Any? -> null }),
            Triple(episodewave, "_key", { _: Any? -> "k" }),
            Triple(episodewave, "_row", { _: Any?, _: Any? -> row }),
            Triple(episodewave, "all_there", { _: Any?, _: Any? -> false }),
        )) {
            val p = patcher(obj, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
    }

    /** A row of podcast_outlines, as `_row` gives it. */
    fun kept(points: ByteArray?, duration: Double, due: Double, fits: Boolean): episodewave._Kept {
        return episodewave._Kept(points, duration, due, fits)
    }

    fun job(
        number: Long = 1, part: List<Double> = listOf(), size: Long = 0, ahead: Boolean = false, stopped: Boolean = false, ends: Boolean = false,
    ): episodewave._Job {
        val job = episodewave._Job(number, "k", who = "main")
        job.part = sharedList(*part.toTypedArray())
        job.size = size; job.ahead = ahead; job.stopped = stopped; job.ends = ends
        return job
    }

    @Test fun test_levels_are_given_only_when_podcasts_are_on_and_the_outline_is_of_this_file() {
        patch(episodelevels, "get", returnValue = dictOf("x" to 1)) { patch(episodewave, "_size", returnValue = 10) {
            for ((row, ready, got) in listOf(Triple(b("p"), true, dictOf("x" to 1)), Triple(b("p"), false, null))) {
                this.row = kept(row, 8.0, 0.0, true)
                patch(podcasts, "ready", { ready }) {
                    assertEqual(episodewave.levels(1, mine = false), got)
                }
            }
            for (row in listOf(kept(null, 0.0, 0.0, true), kept(b("p"), 8.0, 0.0, false))) {
                this.row = row
                assertIsNone(episodewave.levels(1, mine = false), row)
            }
        } }
    }

    @Test fun test_a_part_is_said_only_to_who_may_hear_of_it() {
        episodewave._job = job(part = listOf(-20.0), size = 10)
        assertEqual(episodewave.coming(1, "main"), listOf(-20.0))
        for ((obj, name, value) in listOf(Triple(config, "WAVEFORM", false), Triple(podcasts, "ready", { false }), Triple(podcasts, "follows", { _: Any?, _: Any? -> false }))) {
            patch(obj, name, value) {
                assertEqual(episodewave.coming(1, "main"), listOf<Any?>(), name)
            }
        }
        episodewave._job!!.size = 99
        assertEqual(episodewave.coming(1, "main"), listOf<Any?>(), "another file plays by now")
    }

    @Test fun test_an_episode_with_no_outline_kept_has_no_size() {
        patch(database, "query", returnValue = mutableListOf<Dict>()) {
            assertEqual(episodewave._size("k"), 0)
        }
        patch(database, "query", returnValue = mutableListOf(dictOf("size" to 7))) {
            assertEqual(episodewave._size("k"), 7)
        }
    }

    fun words(outside: Boolean = false, quiet: Boolean = false, duration: Double = 8.0): Pair<Any?, Any?> {
        episodewave._seen.clear()
        val said: Dict
        patch(episodewave, "_size", returnValue = 10) {
            said = episodewave.words(1, "main", duration, outside, quiet)
        }
        return Pair(said.getValue("meters"), said.getValue("meters_coming"))
    }

    @Test fun test_whether_the_meters_are_here_or_to_come() {
        patch(episodelevels, "known", returnValue = true) {
            for (row in listOf(kept(b("p"), 8.0, 0.0, true), kept(null, 0.0, 0.0, true), kept(b("p"), 8.0, 0.0, false))) {
                this.row = row
                assertEqual(words().first, row.points != null && row.fits, row)
            }
        }
        row = kept(null, 0.0, 0.0, false)
        assertEqual(words(), Pair(false, true))
        assertEqual(words(quiet = true), Pair(false, false))
        assertEqual(words(outside = true), Pair(false, false))
        patch(episodewave, "can", false) {
            assertEqual(words(), Pair(false, false))
        }
        for ((obj, name, value) in listOf(Triple(config, "WAVEFORM", false), Triple(podcasts, "ready", { false }), Triple(podcasts, "follows", { _: Any?, _: Any? -> false }))) {
            patch(obj, name, value) {
                assertEqual(words(), Pair(false, false), name)
            }
        }
        patch(episodewave, "_leftToday", returnValue = 0) {
            assertEqual(words(), Pair(false, false))
        }
        patch(episodewave, "allThere", { _: Any?, _: Any? -> true }) {
            assertEqual(words(), Pair(false, false))
        }
        row = kept(null, 0.0, time.time() + 100, false)
        assertEqual(words(), Pair(false, false), "it failed a while ago")
        row = kept(null, 0.0, time.time() + 10 * episodewave.AGAIN, false)
        assertEqual(words(), Pair(false, true), "the clock was set back")
        episodewave._done[1] = time.monotonic() + 100
        assertEqual(words(), Pair(false, false))
        episodewave._job = job()
        assertEqual(words(), Pair(false, true), "under way")
        episodewave._job!!.stopped = true
        assertEqual(words(), Pair(false, false))
        episodewave._job = job(number = 2)
        assertEqual(words(), Pair(false, false), "another one is under way, and this one failed a while ago")
    }

    @Test fun test_a_play_takes_over_the_one_made_ahead_or_makes_it_give_way() {
        for ((follows, taken, givenWay) in listOf(Triple(false, false, false), Triple(true, true, false), Triple(true, false, true))) {
            this.follows = follows; episodewave._job = job(ahead = true)
            patch(episodewave, "takeOver", returnValue = taken) { patch(episodewave, "giveWay") { way ->
                episodewave.want(1, "main")
                assertEqual(way.called, givenWay, Pair(follows, taken))
            } }
        }
    }

    @Test fun test_what_keeps_one_from_being_started() {
        patch(threading.Thread::class, "start") { start ->
            patch(episodewave, "can", false) {
                episodewave.want(1, "main")
            }
            row = kept(null, 0.0, time.time() + 100, false)
            episodewave.want(1, "main")
            assertAlmostEqual(episodewave._done.getValue(1) - time.monotonic(), episodewave.SOON, delta = 5)
            assertEqual(start.callCount, 0)
            episodewave._done.clear()
            row = kept(null, 0.0, time.time() + 10 * episodewave.AGAIN, false)
            val other = job()

            fun meanwhile(n: Any?, k: Any?): Any? {
                episodewave._job = other
                return false
            }

            patch(episodewave, "allThere", ::meanwhile) {
                episodewave.want(1, "main")
            }
            assertEqual(start.callCount, 0, "another one began meanwhile")
            assertIs(episodewave._job, other, "another one began meanwhile")
            episodewave._job = null
            episodewave.want(1, "main")
            assertEqual(start.callCount, 1, "the clock was set back")
        }
    }

    @Test fun test_only_one_made_ahead_that_still_works_is_taken_over_or_gives_way() {
        patch(episodewave, "_later") { later ->
            for (job in listOf(null, this.job(), this.job(ahead = true, number = 2), this.job(ahead = true, stopped = true), this.job(ahead = true, ends = true))) {
                episodewave._job = job
                assertFalse(episodewave.takeOver(1), job?.let { j -> listOf(j.number, j.ahead, j.stopped, j.ends) })
            }
            later.assertNotCalled()
            episodewave._job = this.job(ahead = true)
            assertTrue(episodewave.takeOver(1))
            assertFalse(episodewave._job!!.ahead)
            later.assertCalledOnceWith("k", episodewave.AGAIN)
        }
        for (job in listOf(null, this.job())) {
            episodewave._job = job
            episodewave.giveWay()
            assertFalse(job != null && job.stopped)
        }
    }

    @Test fun test_the_file_is_remembered_only_when_it_is_still_the_one_that_plays() {
        for ((plays, size, told) in listOf(Triple(null, 10, true), Triple(this.plays, 10, true), Triple(this.plays, 11, false))) {
            patch(podcastrelay, "known", returnValue = plays) { patch(podcasts, "sawFile") { saw ->
                episodewave._saw(1, long(size), episodeformat.Sound())
                assertEqual(saw.called, told, size)
            } }
        }
    }

    fun made(job: episodewave._Job, fault: Throwable? = null): Triple<Mock, Mock, Mock> {
        patch(episodewave, "_outline", sideEffect = fault) {
            patch(episodewave, "_keep") { keep -> patch(episodewave, "_later") { later -> patch(episodewave, "_rest", returnValue = 77.0) { rest ->
                episodewave._make(job, "k")
                return Triple(keep, later, rest)
            } } }
        }
    }

    @Test fun test_what_is_here_stays_when_only_the_levels_are_missing() {
        for ((stopped, again) in listOf(Pair(false, episodewave.AGAIN), Pair(true, episodewave.SOON))) {
            row = kept(b("p"), 8.0, 0.0, true)
            val (keep, later, _) = made(job(stopped = stopped))
            keep.assertNotCalled()
            later.assertCalledOnceWith("k", again)
        }
        row = kept(b("p"), 8.0, 0.0, false)
        assertTrue(made(job()).first.called, "of another file: written anew")
    }

    @Test fun test_a_publisher_that_hangs_up_is_asked_sooner_only_for_who_plays() {
        var (_, later, rest) = made(job(), episodewave._Refused("no"))
        rest.assertCalledOnceWith("k")
        later.assertCalledOnceWith("k", 77.0)
        val (_, later_, rest_) = made(job(ahead = true), episodewave._Refused("no")); later = later_; rest = rest_
        rest.assertNotCalled()
        later.assertCalledOnceWith("k", 0.0)
    }

    /** The last of the three: called when there was a `_Meanwhile`, which is ended each time. */
    fun outline(job: episodewave._Job, row: episodewave._Kept, fetch: Every? = null, seconds: Double = 8.0): Triple<Mock, Mock, Mock> {
        this.row = row
        val got: Triple<Mock, Mock, Mock>
        patch(episodewave, "_fetch", sideEffect = fetch ?: every { "audio/mpeg" }) { fetched ->
            patch(episodeformat, "ofFile", returnValue = episodeformat.Sound()) { patch(episodewave, "_saw") {
                patch(episodewave, "_measure", returnValue = Pair(seconds, b("p"))) { measure -> patch(episodewave, "_keep") {
                    patch(episodewave._Meanwhile::class, "allOfIt", returnValue = null) { patch(episodewave._Meanwhile::class, "end") { meanwhile ->
                        patch(episodewave, "_levels", returnValue = b("")) { patch(episodelevels, "keep") { patch(episodelevels, "known", returnValue = false) {
                            episodewave._outline(job, plays, "k")
                        } } }
                        got = Triple(fetched, measure, meanwhile)
                    } }
                } }
            } }
        }
        assertEqual(episodewave.folder().iterdir().toList(), listOf<Any?>())
        return got
    }

    @Test fun test_read_as_it_comes_only_for_a_play_that_lacks_the_outline() {
        val gone = kept(null, 0.0, 0.0, false)
        for ((job, row, made, why) in listOf(
            Made(job(), gone, Pair(true, true)),
            Made(job(ahead = true), gone, Pair(false, true)),
            Made(job(), kept(b("p"), 8.0, 0.0, true), Pair(false, false)),
            Made(job(), kept(b("p"), 8.0, 0.0, false), Pair(true, true), "the one kept is of another file"),
        )) {
            val (_, measure, meanwhile) = outline(job, row)
            assertEqual(Pair(meanwhile.called, measure.called), made, why)
        }

        val broken = every { throw episodewave._No("no") }

        assertRaises<episodewave._No> {
            outline(job(ahead = true), gone, broken)
        }
        assertRaises<episodewave._No> {
            outline(job(), gone, broken)
        }
        assertEqual(episodewave.folder().iterdir().toList(), listOf<Any?>())
    }

    data class Made(val job: episodewave._Job, val row: episodewave._Kept, val made: Pair<Boolean, Boolean>, val why: String? = null)

    @Test fun test_the_other_address_is_tried_only_when_nothing_came_from_the_first() {
        plays = podcastrelay.File("https://files.example/a", "https://files.example/b", 10, "", "audio/mpeg", "v")
        var written = b("")

        val refused = every { (_, address, _, out) ->
            if ((address as String).endsWith("/b")) {
                (out as File).write(written)
                throw episodewave._Refused("no")
            }
            "audio/mpeg"
        }

        val (fetched, _, _) = outline(job(), kept(null, 0.0, 0.0, false), refused)
        assertEqual(fetched.callArgsList.map { c -> (c.args[1] as String).last().toString() }, listOf("b", "a"))
        written = b("some")
        assertRaises<episodewave._Refused> {
            outline(job(), kept(null, 0.0, 0.0, false), refused)
        }
    }

    @Test fun test_only_the_last_day_counts_against_what_may_be_fetched() {
        val now = time.monotonic()
        episodewave._fetched = listOf(Pair(now - 90_000, 5L), Pair(now - 10, 3L))
        assertEqual(episodewave._leftToday(), episodewave.DAY - 3)
        fetch(b("ID3") + ByteArray(7))
        assertEqual(episodewave._fetched.map { (_, size) -> size }, listOf(3, 10), "the old one is forgotten")
    }

    fun fetch(body: ByteArray, job: episodewave._Job? = null, kind: String = "audio/mpeg", refused: Throwable? = null): String {
        episodewave.folder().mkdir(existOk = true)
        val answer = test_podcastfeed.answered("https://files.example/a")
        patch(answer, "read", sideEffect = listOf(body, b(""))) { patch(answer, "close") {  // it took no place that it could give back
            patch(outward, "open", returnValue = answer, sideEffect = refused) { patch(podcastrelay, "kind", returnValue = kind) {
                val out = (dir / "out").open("wb")
                addCleanup { out.close() }
                return episodewave._fetch(job ?: this.job(), "https://files.example/a", len(body).toLong(), out)
            } }
        } }
    }

    @Test fun test_ahead_of_time_only_some_kinds_are_fetched() {
        val ahead = episodewave.AHEAD_KINDS[0]
        assertEqual(fetch(b("x".repeat(10)), job(ahead = true), ahead), ahead)
        assertRaisesRegex<episodewave._No>("ahead of time") {
            fetch(b("x".repeat(10)), job(ahead = true), "audio/other")
        }
        assertEqual(fetch(b("x".repeat(10)), kind = "audio/other"), "audio/other")
    }

    @Test fun test_a_busy_publisher_is_asked_again_sooner() {
        for ((why, again) in listOf(Pair("busy", episodewave.SOON), Pair(outward.WHY.keys.first { w -> w != "busy" }, episodewave.AGAIN))) {
            val e = assertRaises<episodewave._Refused> {
                fetch(b("x"), refused = outward.Refused(why))
            }
            assertEqual(e.again, again, why)
        }
    }

    /** What stands for ffmpeg: a program that is over, which ends with `code`. Its `kill` is what is asked about. */
    fun pretend(code: Int = 0): Pair<subprocess.Popen, Mock> {
        val p = subprocess.Popen(listOf("true"), stdout = subprocess.PIPE)
        p.wait()
        val kill = patcher(p, "kill"); val wait = patcher(p, "wait", returnValue = code)
        addCleanup { kill.stop(); wait.stop() }
        wait.start()
        return Pair(p, kill.start())
    }

    fun process(job: episodewave._Job, well: Boolean, code: Int = 0, another: subprocess.Popen? = null): Pair<Boolean, Boolean> {
        val (p, kill) = pretend(code)

        fun take(said: IO): Boolean {
            if (another != null) {
                job.process = another
            }
            return well
        }

        patch(subprocess, "Popen", returnValue = p) { patch(os, "setpriority") {
            val got = episodewave._read(job, listOf("ffmpeg"), ::take)
            return Pair(got, kill.called)
        } }
    }

    @Test fun test_ffmpeg_is_ended_when_what_it_says_is_wrong() {
        val job = this.job(); val (another, _) = pretend()
        assertEqual(process(job, true), Pair(true, false))
        assertEqual(process(job, false), Pair(false, true))
        assertIsNone(job.process)
        process(job, true, another = another)
        assertIs(job.process, another, "not its own: left")

        fun broken(said: IO): Boolean {
            job.process = another
            throw OSError()
        }

        val (p, kill) = pretend()
        patch(subprocess, "Popen", returnValue = p) { patch(os, "setpriority") { assertRaises<OSError> {
            episodewave._read(job, listOf("ffmpeg"), ::broken)
        } } }
        kill.assertCalledOnceWith()
        assertIs(job.process, another)
    }

    @Test fun test_sound_that_says_nothing_has_no_outline() {
        for (said in listOf(listOf(), listOf(-math.inf, -math.inf))) {
            patch(episodewave, "_read", returnValue = true) { patch(episodewave, "_into") { into ->
                into.sideEffect = { levels: Any? -> (levels as MutableList<Double>).addAll(said); { _: IO -> true } }
                assertRaisesRegex<episodewave._No>("could not be read") {
                    episodewave._measure(job(), dir / "a", "audio/mpeg")
                }
                into.assertCalledOnce()
            } }
        }
    }

    @Test fun test_what_was_read_as_it_came_counts_only_when_all_of_it_was_read() {
        val quiet = -math.inf
        fun got(well: Boolean = true, given: Long = 10, part: List<Double> = listOf(-20.0, -20.0), stopped: Boolean = false): Pair<Double, ByteArray>? {
            val meanwhile = episodewave._Meanwhile(job(part = part, stopped = stopped), dir / "a", 10)
            val reads = threading.Thread(target = { })  // one that is over
            reads.start()
            reads.join()
            meanwhile._reads = reads
            meanwhile._well = well; meanwhile._given = given
            return meanwhile.allOfIt()
        }

        patch(episodewave, "SHORT", 1.0) {
            assertEqual(got()!!.first, 1.0)
            assertIsNone(got(well = false), "well")
            assertIsNone(got(given = 9), "given")
            assertIsNone(got(part = listOf(quiet, quiet)), "part: silence")
            assertIsNone(got(part = listOf(-20.0)), "part: too short")
            patch(episodewave, "SHORT", 0.0) {
                assertIsNone(got(part = listOf()), "nothing was read")
            }
            assertRaises<episodewave._No> {
                got(stopped = true)
            }
        }
    }

    fun levels(said: ByteArray, job: episodewave._Job? = null): ByteArray {
        fun read(job: Any?, command: Any?, take: Any?): Any? {
            if (!(take as (IO) -> Boolean)(io.BytesIO(said))) {
                return false
            }
            return true
        }

        patch(episodewave, "_read", ::read) {
            return episodewave._levels(job ?: this.job(), dir / "a", "audio/mpeg")
        }
    }

    @Test fun test_levels_that_do_not_end_or_make_no_sense_are_none() {
        patch(meters, "frames", { _: Any? -> sequenceOf(b("abcd"), b("abcd"), b("abcd")) }) {
            assertEqual(levels(b("")), b("abcdabcdabcd"))
            patch(episodelevels, "MOST", 8) { patch(meters, "RATE", 0) {
                assertEqual(levels(b("")), b(""))
            } }
        }

        fun wrong(lines: Any?): Any? {
            throw ValueError()
        }

        patch(meters, "frames", ::wrong) {
            assertEqual(levels(b("")), b(""))
            assertRaises<episodewave._No> {
                levels(b(""), job(stopped = true))
            }
        }
    }

    @Test fun test_the_mean_of_no_power_is_silence() {
        assertEqual(episodewave._sharedOut(listOf(-math.inf, -math.inf), 1), listOf(-math.inf))
        assertEqual(episodewave._sharedOut(listOf(-10.0), 1), listOf(-10.0))
    }
}


/** What needs no publisher and no ffmpeg: no thread to be had, one that is under way, and writes that fail. */
class WaveEdgesTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for ((obj, name, value) in listOf(
            Triple(config, "DATA_DIR", Path(tmp.name)),
            Triple(config, "WAVEFORM", true),
            Triple(episodewave, "can", true),
            Triple(episodewave, "_job", null),
            Triple(episodewave, "_done", sharedMap<Long, Double>()),
            Triple(episodewave, "_seen", sharedMap<List<Any?>, Pair<Double, Dict>>()),
            Triple(podcasts, "ready", { true }),
            Triple(podcasts, "follows", { _: Any?, _: Any? -> true }),
            Triple(episodewave, "_key", { _: Any? -> "k" }),
            Triple(episodewave, "_row", { _: Any?, _: Any? -> episodewave._Kept(null, 0.0, 0.0, false) }),
            Triple(episodewave, "all_there", { _: Any?, _: Any? -> false }),
        )) {
            val p = patcher(obj, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
    }

    /** A connection that takes nothing, with what was asked of it: `execute`, `commit` and `rollback`. */
    inner class Broken(fault: Throwable? = null) {
        val conn = sqlite3.connect(":memory:")
        val commit: Mock
        val rollback: Mock

        init {
            addCleanup { conn.close() }
            val patchers = listOf(patcher(conn, "execute", sideEffect = fault ?: sqlite3.OperationalError("locked")), patcher(conn, "commit"), patcher(conn, "rollback"))
            val (_, commit, rollback) = patchers.map { p -> addCleanup { p.stop() }; p.start() }
            this.commit = commit; this.rollback = rollback
        }
    }

    fun broken(fault: Throwable? = null): Broken {
        return Broken(fault)
    }

    @Test fun test_without_waveforms_there_is_none_to_ask_for() {
        patch(config, "WAVEFORM", false) {
            assertFalse(episodewave.there(1))
            assertIsNone(episodewave.get(1, mine = false))
            assertIsNone(episodewave.levels(1, mine = false))
        }
    }

    @Test fun test_the_levels_of_what_is_not_followed_are_not_given() {
        patch(podcasts, "episode", sideEffect = podcasts.NotHere()) {
            assertIsNone(episodewave.levels(1, mine = true))
            assertIsNone(episodewave.get(1, mine = true))
        }
    }

    @Test fun test_no_thread_to_be_had_leaves_nothing_under_way() {
        patch(threading.Thread::class, "start", sideEffect = NoThread()) {
            episodewave.want(1, "main")
            assertFalse(episodewave.atWork())
            assertIsNone(episodewave.ahead(1, "k"))
        }
        assertFalse(episodewave.atWork())
    }

    @Test fun test_one_at_a_time() {
        patch(threading.Thread::class, "start") { start ->
            val job = episodewave.ahead(1, "k")
            assertIsNotNone(job)
            assertIsNone(episodewave.ahead(2, "k2"))
            episodewave.want(2, "main")
            assertEqual(start.callCount, 1)
            assertIs(episodewave._job, job)
        }
    }

    @Test fun test_one_ahead_of_time_gives_way_and_its_ffmpeg_ends() {
        val job: episodewave._Job
        patch(threading.Thread::class, "start") {
            job = episodewave.ahead(1, "k")!!
        }
        val p = subprocess.Popen(listOf("true"), stdout = subprocess.PIPE)
        p.wait()
        job.process = p
        patch(p, "kill") { kill ->
            episodewave.giveWay()
            assertTrue(job.stopped)
            kill.assertCalledOnceWith()
        }
        assertFalse(episodewave.takeOver(1), "one that ends is not taken over")
    }

    @Test fun test_what_cannot_be_written_is_taken_back() {
        val conn = broken()
        patch(database, "conn", returnValue = conn.conn) { assertRaises<sqlite3.OperationalError> {
            episodewave._keep("k", 1.0, null, 10.0, 1)
        } }
        conn.rollback.assertCalledOnceWith()
        conn.commit.assertNotCalled()
        val full = broken(OutOfMemoryError("full"))  // Python's MemoryError, which is no Exception here
        patch(database, "conn", returnValue = full.conn) { assertRaises<OutOfMemoryError> {
            episodewave._keep("k", 1.0, null, 10.0, 1)
        } }
        full.rollback.assertCalledOnceWith()
    }

    @Test fun test_a_start_goes_on_when_the_old_outlines_cannot_be_marked() {
        val conn = broken()
        patch(database, "conn", returnValue = conn.conn) { assertLogs("wax-player", "WARNING") { logs ->
            episodewave.clean()
            assertIn("OperationalError", logs.output[0])
        } }
        conn.rollback.assertCalledOnceWith()
        assertFalse(episodelevels.folder().isDir(), "the next start does it again")
    }

    @Test fun test_a_stop_does_not_wait_for_a_busy_database() {
        val job = episodewave._Job(1, "k")
        patch(database._lock, "acquire", returnValue = false) { patch(database._lock, "release") { release -> patch(episodewave, "_later") { later ->
            episodewave._sooner(job)
            later.assertNotCalled()
            release.assertNotCalled()
        } } }
    }

    @Test fun test_what_ffmpeg_says_that_is_no_number_is_silence() {
        for (said in listOf(b("nan"), b(""), b("-inf"), b("x"))) {
            assertEqual(episodewave._db(said), -math.inf, said)
        }
        assertEqual(episodewave._db(b("-12.5")), -12.5)
    }

    @Test fun test_nothing_is_fetched_when_the_day_is_used_up_or_podcasts_are_off() {
        val job = episodewave._Job(1, "k")
        patch(episodewave, "_leftToday", returnValue = 0) { patch(outward, "open") { opened ->
            with_((config.DATA_DIR / "out").open("wb")) { out ->
                assertRaises<episodewave._No> {
                    episodewave._fetch(job, "https://files.example/a", 10, out)
                }
            }
            patch(podcasts, "ready", returnValue = false) { assertRaises<episodewave._No> {
                episodewave._outline(job, podcastrelay.File("https://files.example/a", "https://files.example/a", 10, "", "audio/mpeg", "v"), "k")
            } }
            opened.assertNotCalled()
        } }
    }

    @Test fun test_only_so_many_askers_are_remembered() {
        patch(episodewave, "step", returnValue = 0) { patch(podcasts, "follows", returnValue = false) {
            for (i in 0 until 101) {
                episodewave._seen[listOf(i)] = Pair(0.0, dictOf())
            }
            episodewave.words(1, "main", 10.0, true, false)
        } }
        assertEqual(len(episodewave._seen), 1)
    }
}
