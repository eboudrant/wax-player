/** What the server says is kept for an admin to save (server/serverlog.py): for some days, without what anybody searched, and never in the way. */
package test_serverlog

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.handler.Server
import testing.*

class LogTest : TestCase() {
    lateinit var data: Path
    lateinit var out: io.StringIO
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        data = Path(tmp.name)
        out = io.StringIO()
        for (name in listOf("stdout", "stderr")) {
            val p = patcher(sys, camel(name), out)
            p.start()
            addCleanup { p.stop() }
        }
        addCleanup { serverlog.stop() }  // before the streams are put back
        serverlog.start(data)
    }

    fun kept(): List<String> {
        return serverlog.everything().decode().splitlines().map { line -> line.cut(21) }
    }

    @Test fun test_what_is_said_goes_on_and_is_kept_with_its_time() {
        print("\n  Wax Player 1.2.3 is running")
        print("    library: /music")
        print("a trouble", file = sys.stderr)
        assertEqual(out.getvalue(), "\n  Wax Player 1.2.3 is running\n    library: /music\na trouble\n")
        assertEqual(kept(), listOf("Wax Player 1.2.3 is running", "  library: /music", "a trouble"))
        assertRegex(serverlog.everything().decode(), """^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d  Wax Player""")
        val log = logging.Logger("one")
        log.addHandler(logging.StreamHandler(sys.stdout))
        log.warning("an episode gets no waveform")
        assertEqual(kept().last(), "an episode gets no waveform")
    }

    /** The reader of the output is gone, or the disk that it goes to is full: the server goes on, and the day's file has the line. */
    @Test fun test_when_nobody_takes_what_is_said() {
        class Gone(val error: Exception) : io.TextSink {
            override fun write(text: String): Int = throw error
            override fun flush() = throw error
        }

        for (error in listOf(BrokenPipeError("nobody reads it"), OSError(28, "no space left"), ValueError("closed"))) {
            patch(sys, "stdout", serverlog._Copies(Gone(error))) {
                print("  a line", flush = true)
                assertEqual(kept().last(), "a line")
                sys.stdout.flush()
            }
        }
    }

    @Test fun test_no_request_and_nothing_searched() {
        for (line in listOf(
            "  09:12:13  GET    /api/search?q=secret  ->  200",
            "  09:12:13  GET    /api/search?q=secret  ->  500",
            "  09:12:13  outside GET    /api/secret  ->  404",
            "  \"GET /api/search?q=secret words HTTP/1.1\" 400 -",
            "  code 400, message Bad request syntax ('GET /api/search?q=secret words HTTP/1.1')",
        )) {
            print(line)
        }
        assertEqual(kept(), listOf<Any?>())
        print("  error on GET /api/search?q=secret: ValueError('x')")
        print("  error on GET /api/tags/secret/more: ValueError('x')")
        assertEqual(kept(), listOf("error on GET /api/search ValueError('x')", "error on GET /api/tags ValueError('x')"))
    }

    @Test fun test_the_real_lines_of_a_request_are_left_out() {
        val h = Handler()  // Python: without its __init__, which this one has not
        h.command = "GET"; h.path = "/api/search?q=secret"
        h.logMessage("\"%s\" %s %s", "GET /api/search?q=secret HTTP/1.1", "200", "-")
        assertIn("secret", out.getvalue())
        assertEqual(kept(), listOf<Any?>())
    }

    @Test fun test_one_line_stays_one_line() {
        print("a name\u001b[2J\r‮evil " + "x".repeat(5000))
        assertEqual(len(kept()), 1)
        assertTrue(kept()[0].startsWith("a name?[2J??evil xxx"))
        assertEqual(len(kept()[0]), serverlog.LONGEST)
    }

    @Test fun test_lines_of_two_threads_are_not_mixed() {
        fun say(word: Char) {
            for (_ in 0 until 200) {
                print(word.toString().repeat(20))
            }
        }

        val both = "ab".map { w -> threading.Thread(target = { say(w) }) }
        both.map { t -> t.start() }
        both.map { t -> t.join() }
        assertEqual(kept().sorted(), List(200) { "a".repeat(20) } + List(200) { "b".repeat(20) })
    }

    @Test fun test_old_days_go_and_a_day_has_an_end() {
        fun day(ago: Int): String {
            return time.strftime("%Y-%m-%d", time.localtime(time.time() - ago * 86_400))
        }

        serverlog.stop()
        (data / "log").mkdir()
        for (ago in listOf(1, serverlog.DAYS - 1, serverlog.DAYS + 1, -400)) {  // the last one from when the clock was wrong
            (data / "log" / "${s(day(ago))}.log").writeText("${s(day(ago))} 10:00:00  ${s(ago)} days ago\n")
        }
        (data / "log" / "mine.txt").writeText("not ours")
        serverlog.start(data)
        patch(serverlog, "MOST", 300) { _ ->
            for (n in 0 until 50) {
                print("line", n)
            }
        }
        val kept = this.kept()
        assertEqual(kept.cut(0, 3), listOf("${serverlog.DAYS - 1} days ago", "1 days ago", "line 0"))
        assertEqual(kept.last(), serverlog.FULL)
        assertLess(len(kept), 15)
        assertTrue((data / "log" / "mine.txt").exists())
        assertEqual(serverlog.last(2)["lines"].map { x -> x["text"] }, kept.cut(-2))
        assertEqual(len(serverlog.last(1000)["lines"]), len(kept))
    }

    @Test fun test_for_the_servers_user_alone() {
        skipIf(os.name == "nt", "no modes there")
        print("x")
        val f = next((data / "log").iterdir().iterator())
        assertEqual(Pair(stat.S_IMODE(f.stat().stMode), stat.S_IMODE(f.parent.stat().stMode)), Pair("600".toInt(8), "700".toInt(8)))
    }

    @Test fun test_python_may_say_something_while_a_line_is_written() {
        val real = original(serverlog, "_write")

        fun write(line: Any?) {
            print("Exception ignored in ...", file = sys.stderr)
            real(line)
        }

        patch(serverlog, "_write", ::write) { _ ->
            val t = threading.Thread(target = { print("one") }, daemon = true)
            t.start()
            t.join(5)
            assertFalse(t.isAlive(), "it waits for itself")
        }
        assertEqual(kept(), listOf("one"))
    }

    @Test fun test_no_track_that_plays_and_not_who_signed_in() {
        print("  media GET /api/files/12?x=1 Range=- agent=x")
        print("  sign-in: g***@family.example came in (Firefox)")
        assertEqual(kept(), listOf("sign-in: g***@... came in (Firefox)"))
    }

    @Test fun test_a_disk_that_takes_nothing_stops_nobody() {
        print("before")
        patch(serverlog, "_write", sideEffect = OSError(28, "full")) { _ ->
            print("meanwhile")
        }
        print("after")
        assertIn("meanwhile", out.getvalue())
        assertEqual(kept(), listOf("before", "after"))
    }
}


class AnswerTest : TestCase() {
    lateinit var server: Server
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for (p in listOf(patcher(config, "DATA_DIR", Path(tmp.name)), patcher(Handler::class, "logRequest", { _: Any?, _: Any?, _: Any? -> null }))) {
            p.start()
            addCleanup { p.stop() }
        }
        addCleanup { serverlog.stop() }
        serverlog.start(Path(tmp.name))
        serverlog.keep("  something went wrong")
        server = Server(Pair("127.0.0.1", 0), ::Handler)
        addCleanup { server.serverClose() }
        addCleanup { server.shutdown() }
        threading.Thread(target = { server.serveForever() }, daemon = true).start()
    }

    fun ask(path: String, vararg headers: Pair<String, String>): Triple<Int, ByteArray, http.client.HTTPMessage> {
        val request = urllib.request.Request("http://127.0.0.1:${s(server.serverPort)}$path", headers = mapOf(*headers))
        try {
            with_(urllib.request.urlopen(request)) { a ->
                return Triple(a.status, a.read(), a.headers)
            }
        } catch (e: urllib.error.HTTPError) {
            return Triple(e.code, e.read(), e.headers)
        }
        throw AssertionError("not reached")
    }

    @Test fun test_the_page_and_the_file() {
        var (status, said, _) = ask("/api/log")
        assertEqual(Pair(status, json.loads(said)["lines"].map { x -> x["text"] }), Pair(200, listOf("something went wrong")))
        val (status_, said_, headers_) = ask("/api/log/file"); status = status_; said = said_; val headers = headers_
        assertEqual(Pair(status, said), Pair(200, serverlog.everything()))
        assertTrue(headers["Content-Type"]!!.startsWith("text/plain"))
        assertRegex(headers["Content-Disposition"]!!, """^attachment; filename="wax-player-log-\d{4}-\d\d-\d\d-\d{4}\.txt"$""")
    }

    @Test fun test_who_leaves_in_the_middle_is_no_line() {
        for (_ in 0 until 3) {
            val s = socket.createConnection(Pair("127.0.0.1", server.serverPort))
            s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))  // a reset
            s.close()
        }
        time.sleep(0.3)
        assertEqual(ask("/api/log").first, 200)
        assertEqual(len(serverlog.last()["lines"]), 1)
    }

    @Test fun test_an_error_does_not_repeat_what_was_sent() {
        patch(Handler::class, "_serverLog", sideEffect = ValueError("secret")) { _ ->
            assertEqual(ask("/api/log?q=secret").first, 500)
        }
        patch(Handler::class, "parseRequest", sideEffect = ValueError("secret")) { _ -> suppress<OSError> {
            ask("/api/log")
        } }
        val said = serverlog.everything().decode()
        assertNotIn("secret", said)
        assertEqual(said.count("ValueError at test_serverlog.kt"), 2, said)  // Java says where it was made (here), Python where it was raised (mock.py)
    }

    @Test fun test_what_ffmpeg_says_names_no_file() {
        val f = Path("/music/An Artist/02 My Song.flac")
        val said = files.unnamed("Error opening input file ${s(f)}.\n[flac] 02 My Song.flac: broken".encode(), f)
        assertEqual(said, "Error opening input file the file.\n[flac] the file: broken")
    }

    @Test fun test_at_home_and_for_an_admin_only() {
        for (path in listOf("/api/log", "/api/log/file")) {
            assertEqual(ask(path, "Cf-Ray" to "x").first, 403)
            patch(admins, "may", returnValue = false) { _ ->
                assertEqual(ask(path).first, 403)
            }
        }
        assertEqual(ask("/api/log/other").first, 404)
    }
}


class EdgesTest : TestCase() {
    @Test fun test_an_error_says_what_it_came_from_unless_that_was_put_aside() {
        assertRegex(failing(false), """^ValueError at test_serverlog.kt:\d+ failing, after KeyError at test_serverlog.kt:\d+$""")
        assertNotIn("KeyError", failing(true))
    }

    /** Not within its test: what is told is the name of the outer function. */
    fun failing(aside: Boolean): String {
        try {
            try {
                throw KeyError("inner")
            } catch (e: KeyError) {
                if (aside) {
                    throw ValueError("outer")
                }
                throw ValueError("outer", e)  // Java says by this that it came from the one that was caught
            }
        } catch (e: ValueError) {
            return serverlog.what(e)
        }
    }

    @Test fun test_nothing_is_written_once_it_has_stopped_and_a_folder_that_is_gone_says_nothing() {
        addCleanup { serverlog.stop() }
        serverlog.stop()
        serverlog._lock.hold {
            serverlog._write("too late")
        }
        assertEqual(serverlog.everything(), b(""))
        patch(serverlog, "_folder", Path("/nonexistent/log")) {
            assertEqual(Pair(serverlog._days(), serverlog.last()["lines"]), Pair(listOf<Any?>(), listOf<Any?>()))
        }
    }
}
