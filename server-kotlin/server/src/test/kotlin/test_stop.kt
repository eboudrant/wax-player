/** The server is told to stop while it answers: who pressed "Go back" gets the whole answer (server/handler.py last_answers). */
package test_stop

import base.*
import org.junit.Test
import server.*
import testing.*

val ROOT = Path(__test__).resolve().parent.parent

// server.py as it is, but for one command: like "Go back", it has the server stopped before its answer is out
/** Python's `STOPS`. */
fun main(args: Array<String>) = sys.main(args) {
    fun post(self: Any?) {
        self as handler.Handler
        self.rfile.read(int(self.headers.get("Content-Length")!!))
        time.sleep(0.05)  // the launcher reads the line and looks at what it is to start
        os.kill(os.getpid(), signal.SIGTERM)
        time.sleep(float(os.environ["ANSWER_AFTER"]!!))
        self.sendJson(dictOf("words" to "x".repeat(5000)))
    }
    patch(handler.Handler::class, "_post", ::post) { _ ->
        patch(renderers, "start", { }) { _ ->  // no search for players: it would reach those of the house
            server.main(listOf())
        }
    }
}


class StopTest : TestCase() {
    @Test fun test_it_waits_for_what_is_answered_and_no_longer() {
        assertTrue(handler.lastAnswers(0.0))
        val go = threading.Event(); val inside = threading.Event()

        class Slow : handler.Handler() {
            override fun _doPost(): Any? {
                inside.set()
                return go.wait(10)
            }
        }

        val t = threading.Thread(target = { Slow().doPOST() })
        t.start()
        assertTrue(inside.wait(5))
        assertFalse(handler.lastAnswers(0.05), "a command that takes long does not hold it")
        go.set()
        assertTrue(handler.lastAnswers(5.0))
        t.join()
    }

    fun stoppedBy(answerAfter: Double): Pair<ByteArray, Double> {
        val port: Int
        val s0 = socket.socket()
        try {
            s0.bind(Pair("127.0.0.1", 0))
            port = s0.getsockname().second
        } finally {
            s0.close()
        }
        return with_(tempfile.TemporaryDirectory()) { data ->
            val env = os.environ + mapOf("DATA_DIR" to data, "MUSIC_DIR" to data + "/music", "HTTP_PORT" to str(port), "OUTSIDE_PORT" to "0", "METADATA_ONLINE" to "0",
                   "UPDATE_CHECK" to "0", "RENDERER_FILTER" to "none", "BONJOUR" to "0", "ANSWER_AFTER" to str(answerAfter))
            val server = subprocess.Popen(ports.program("test_stop.Test_stopKt"), cwd = ROOT, env = env, stdout = subprocess.DEVNULL, stderr = subprocess.DEVNULL)
            addCleanup { server.kill() }
            val url = "http://127.0.0.1:${s(port)}"
            for (_ in 0 until 300) {
                try {
                    urllib.request.urlopen(url + "/api/status", timeout = 2).close()
                    break
                } catch (e: OSError) {
                    time.sleep(0.05)
                }
            }
            val began = time.monotonic()
            val request = urllib.request.Request(url + "/api/update/back", b("{}"), mapOf("Content-Type" to "application/json"))
            var said: ByteArray = b("")
            try {
                with_(urllib.request.urlopen(request, timeout = 10)) { r ->
                    said = r.read()
                }
            } catch (e: OSError) {
                said = b("")
            }
            server.wait(10)
            Pair(said, time.monotonic() - began)
        }!!
    }

    @Test fun test_the_answer_is_whole() {
        val (said, _) = stoppedBy(0.3)
        assertEqual(len(json.loads(if (said.isNotEmpty()) said else b("{}")).let { (it as Map<*, *>)["words"] ?: "" }), 5000)
    }

    @Test fun test_a_long_answer_is_not_waited_for() {
        val (said, took) = stoppedBy(8.0)
        assertEqual(said, b(""))
        assertLess(took, 5)
    }
}
