package traced

import base.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** In a package of its own, as the server is: what belongs to `base` has no place in a traceback. Python 3.14.3 gives the same functions. */
class TracebackTest {
    private fun raises(): Nothing = throw ValueError("no")

    private fun between(): Nothing = raises()

    private fun names(e: Throwable, limit: Int? = null) = traceback.extractTb(e, limit).map { it.name }

    private fun deeper(e: Throwable) = names(e)

    private fun catches(ask: (Throwable) -> List<String>): List<String> {
        try {
            between()
        } catch (e: ValueError) {
            return ask(e)
        }
    }

    @Test
    fun from_who_caught_it_to_who_raised_it() {
        assertEquals(listOf("catches", "between", "raises"), catches { names(it) })
        assertEquals("whoever asks", listOf("catches", "between", "raises"), catches { deeper(it) })
        assertEquals(listOf("raises"), catches { names(it, -1) })
        assertEquals(listOf("catches"), catches { names(it, 1) })
        try {
            raises()
        } catch (e: ValueError) {
            assertEquals(listOf("from_who_caught_it_to_who_raised_it", "raises"), names(e))
            assertEquals("TracebackTest.kt", traceback.extractTb(e)[1].filename)
        }
    }

    @Test
    fun raised_where_it_was_caught() {
        val e = try { throw KeyError("x") } catch (e: KeyError) { e }
        assertEquals(listOf("raised_where_it_was_caught"), names(e))
    }

    private fun reads() = json.loads("[")

    @Test
    fun raised_in_the_library() {
        val e = try { reads(); null } catch (e: ValueError) { e }
        assertEquals("Python has it in C", listOf("raised_in_the_library", "reads"), names(e!!))
        val java = try { listOf(1)[int("7")].toString(); null } catch (e: IndexError) { e }
        assertEquals(listOf("raised_in_the_library"), names(java!!))
    }

    @Test
    fun the_one_it_came_from() {
        val e =
            try {
                try {
                    raises()
                } catch (e: ValueError) {
                    throw RuntimeError("outer", e)
                }
            } catch (e: RuntimeError) {
                e
            }
        assertEquals(listOf("the_one_it_came_from"), names(e))
        assertEquals(listOf("the_one_it_came_from", "raises"), names(e.cause!!))
        val said = traceback.formatException(e).joinToString("")
        assertEquals(3, Regex("  File \"TracebackTest.kt\", line \\d+, in \\w+\n").findAll(said).count())
    }

    @Test
    fun in_a_thread_and_later() {
        var seen = listOf<String>()
        var kept: Throwable? = null
        threading.Thread(target = { try { between() } catch (e: ValueError) { kept = e; seen = names(e) } }).also { it.start(); it.join() }
        assertEquals(listOf("in_a_thread_and_later", "between", "raises"), seen)
        assertTrue("asked by somebody else it is longer", names(kept!!).takeLast(3) == seen)
    }

    @Test
    fun what_a_server_says_of_it() {
        val said = mutableListOf<String>()
        class Handler : http.server.BaseHTTPRequestHandler() {
            override fun logMessage(format: String, vararg args: Any?) {}

            override fun doGET() = between()
        }
        class Server : http.server.ThreadingHTTPServer("127.0.0.1" to 0, ::Handler) {
            override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {
                said.addAll(names(sys.exception()!!))
            }
        }
        val s = Server()
        threading.Thread(target = { s.serveForever(0.02) }, daemon = true).start()
        with_(socket.createConnection(s.serverAddress, timeout = 5)) { it.sendall("GET / HTTP/1.0\r\n\r\n".encode()); it.recv(1) }
        s.shutdown()
        s.serverClose()
        assertEquals(listOf("doGET", "between", "raises"), said.takeLast(3))
        assertEquals("the thread's own beginning is above who caught it", "processRequestThread", said.first())
    }
}
