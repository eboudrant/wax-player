package base

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A server that says what it is told to, and keeps what it was asked. The port is "PORT" there. */
class Pretend {
    private val listens = socket.createServer("127.0.0.1" to 0)
    val port = listens.getsockname().second
    val url = "http://127.0.0.1:$port"
    val asked = mutableListOf<String>()
    private val answers = ArrayDeque<String>()
    var always = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"

    @Volatile var waits = false

    init {
        threading.Thread(target = { suppress<OSError> { while (true) one(listens.accept().first) } }, daemon = true).start()
    }

    fun says(vararg x: String) = answers.addAll(x)

    private fun one(s: socket.socket) =
        with_(s) {
            it.settimeout(5)
            var d = ""
            suppress<OSError> {
                while ("\r\n\r\n" !in d) d += it.recv(65536).ifEmpty { throw OSError("left") }.decode("latin-1")
                val n = Regex("(?i)content-length: (\\d+)").find(d)?.groupValues?.get(1)?.toInt() ?: 0
                while (d.substringAfter("\r\n\r\n").length < n) d += it.recv(65536).decode("latin-1")
                if ("chunked" in d) while (!d.endsWith("0\r\n\r\n")) d += it.recv(65536).decode("latin-1")
                asked.add(d.replace("127.0.0.1:$port", "PORT"))
                if (waits) it.recv(1) else it.sendall((answers.removeFirstOrNull() ?: always).encode("latin-1"))
            }
        }

    private fun ByteArray.ifEmpty(other: () -> ByteArray) = if (isEmpty()) other() else this

    fun close() {
        waits = false
        listens.close()
    }
}

/** The expected answers, and what goes over the wire, are those of Python 3.14.3. */
class HttpTest {
    private val ends = mutableListOf<() -> Unit>()

    @After fun end() = ends.asReversed().forEach { it() }

    private fun pretend(vararg says: String) = Pretend().also { ends.add(it::close); it.says(*says) }

    // ── the server ──

    private open class Handler : http.server.BaseHTTPRequestHandler() {
        override fun logMessage(format: String, vararg args: Any?) {
            log.add(format % args.toList())
        }

        override fun doGET() {
            if (path == "/wrong") throw KeyError("x")
            val body = "$command $path $requestVersion ${repr(headers.items())}".encode()
            sendResponse(200)
            sendHeader("Content-Length", body.size.toString())
            endHeaders()
            wfile.write(body)
        }

        override fun doHEAD() {
            sendResponse(204)
            endHeaders()
        }

        override fun doPOST() {
            val b = rfile.read(int(headers["Content-Length"]))
            sendResponse(200, "Fine")
            sendHeader("Content-Length", b.size.toString())
            endHeaders()
            wfile.write(b)
        }
    }

    private class Handler11 : Handler() {
        override val protocolVersion get() = "HTTP/1.1"
        override val timeout get() = 0.3
    }

    private open class Server(handler: () -> http.server.BaseRequestHandler) : http.server.ThreadingHTTPServer("127.0.0.1" to 0, handler) {
        override val requestQueueSize get() = 128

        override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {
            log.add("error ${traceback.typeName(sys.exception()!!)}")
        }
    }

    private fun serve(handler: () -> http.server.BaseRequestHandler, s: Server = Server(handler)): Server {
        threading.Thread(target = { s.serveForever(0.02) }, daemon = true).start()
        ends.add(s::serverClose)
        ends.add(s::shutdown)
        return s
    }

    private fun ask(s: Server, asked: String): String =
        with_(socket.createConnection(s.serverAddress, timeout = 5)) {
            it.sendall(asked.encode("latin-1"))
            it.shutdown(socket.SHUT_WR)
            all(it).replace(Regex("Date: \\w{3}, \\d\\d \\w{3} \\d{4} \\d\\d:\\d\\d:\\d\\d GMT"), "Date: D")
        }!!

    private fun all(s: socket.socket) = generateSequence { s.recv(65536).takeIf { it.isNotEmpty() } }.joinToString("") { it.decode("latin-1") }

    @Test
    fun what_it_answers() {
        val servers = listOf(serve(::Handler), serve(::Handler11))
        for ((n, asked, expected) in REQUESTS) assertEquals(asked, expected, ask(servers[n], asked).replace(ERROR, "<E>"))
    }

    @Test
    fun how_long_a_request_may_be() {
        val s = serve(::Handler)
        fun first(asked: String) = ask(s, asked).let { Regex("^HTTP/1.0 ([^\r]*)").find(it)!!.groupValues[1] + " " + (Regex("explanation: (.*)\\.</p>").find(it)?.groupValues?.get(1) ?: "") }
        assertEquals("414 URI Too Long 414 - URI is too long", first("GET /${"a".repeat(65523)} HTTP/1.0\r\n\r\n"))
        assertEquals("200 OK ", first("GET /${"a".repeat(65520)} HTTP/1.0\r\n\r\n"))
        assertEquals("431 Line too long 431 - got more than 65536 bytes when reading header line", first("GET / HTTP/1.0\r\nX: ${"a".repeat(65533)}\r\n\r\n"))
        assertEquals("200 OK ", first("GET / HTTP/1.0\r\n${"A: b\r\n".repeat(99)}\r\n"))
        assertEquals("431 Too many headers 431 - got more than 100 headers", first("GET / HTTP/1.0\r\n${"A: b\r\n".repeat(100)}\r\n"))
    }

    @Test
    fun what_the_log_says() {
        val s = serve(::Handler)
        ask(s, "GET /x HTTP/1.0\r\n\r\n")
        ask(s, "GET\r\n\r\n")
        ask(s, "GET /wrong HTTP/1.0\r\n\r\n")
        assertEquals(listOf("\"GET /x HTTP/1.0\" 200 -", "code 400, message Bad request syntax ('GET')", "\"GET\" 400 -", "error KeyError"), log.toList())
        val said = io.StringIO()
        val before = sys.stderr
        sys.stderr = said
        try {
            http.server.BaseHTTPRequestHandler().apply { clientAddress = "1.2.3.4" to 5 }.logMessage("%s\\\n%d", "a\u001b\u0085", 3)
        } finally {
            sys.stderr = before
        }
        assertEquals("1.2.3.4 - - [D] a\\x1b\\x85\\\\\\x0a3\n", said.getvalue().replace(Regex("""\[\d\d/\w{3}/\d{4} \d\d:\d\d:\d\d]"""), "[D]"))
    }

    @Test
    fun the_date() {
        val h = http.server.BaseHTTPRequestHandler()
        assertEquals("Thu, 01 Jan 1970 00:00:00 GMT", h.dateTimeString(0))
        assertEquals("Mon, 04 Jan 2027 09:08:07 GMT", h.dateTimeString(1799053687.9))
        assertEquals("BaseHTTP/0.6 Python/3.14.3", h.versionString())
    }

    @Test
    fun a_request_that_does_not_come() {
        val s = serve(::Handler11)
        with_(socket.createConnection(s.serverAddress, timeout = 5)) {
            it.sendall("GET / HTTP/1.1\r\n".encode())
            assertEquals("cut off after its time", "", all(it))
        }
        assertEquals(listOf("Request timed out: TimeoutError('timed out')"), log.toList())
    }

    @Test
    fun several_at_once_and_an_end() {
        val s = serve(::Handler)
        val lines = List(20) { socket.createConnection(s.serverAddress, timeout = 5) }
        lines.forEach { it.sendall("GET /${lines.indexOf(it)} HTTP/1.0\r\n\r\n".encode()) }
        lines.forEachIndexed { n, it -> assertTrue("GET /$n HTTP/1.0" in all(it)) }
        lines.forEach { it.close() }
        ends.removeLast()()
        ends.removeLast()()
        assertThrows(OSError::class.java) { socket.createConnection(s.serverAddress, timeout = 1) }
        assertEquals(-1, s.fileno())
    }

    @Test
    fun a_port_that_is_taken() {
        val s = serve(::Handler)
        val e = assertThrows(OSError::class.java) { http.server.HTTPServer(s.serverAddress, ::Handler) }
        assertEquals("Address already in use", e.strerror)
        assertEquals("one with threads too", "Address already in use", assertThrows(OSError::class.java) { http.server.ThreadingHTTPServer(s.serverAddress, ::Handler) }.strerror)
    }

    /** As the port for outside does: known by its connection, and cut by another thread. */
    private class Cut : Server(::Handler) {
        val open = mutableMapOf<socket.socket, Double>()

        override fun processRequest(request: socket.socket, clientAddress: Pair<String, Int>) {
            synchronized(open) { open[request] = time.monotonic() + 0.1 }
            super.processRequest(request, clientAddress)
        }

        override fun shutdownRequest(request: socket.socket) {
            synchronized(open) { open.remove(request) }
            super.shutdownRequest(request)
        }

        override fun serviceActions() = synchronized(open) { open.filterValues { it < time.monotonic() }.keys.forEach { it.shutdown(socket.SHUT_RDWR) } }
    }

    @Test
    fun one_who_says_nothing_is_cut() {
        val s = Cut()
        serve(::Handler, s)
        with_(socket.createConnection(s.serverAddress, timeout = 5)) { assertEquals("", all(it)) }
        val until = time.monotonic() + 5
        while (synchronized(s.open) { s.open.isNotEmpty() } && time.monotonic() < until) time.sleep(0.01)
        assertTrue(s.open.isEmpty())
    }

    @Test
    fun one_request_on_a_line_that_came_by_no_port() {
        val (mine, theirs) = socket.socketpair()
        val s = object : http.server.ThreadingHTTPServer("127.0.0.1" to 0, ::Handler, bindAndActivate = false) {}
        s.socket_.close()
        threading.Thread(target = { s.processRequestThread(theirs, "127.0.0.1" to 0) }, daemon = true).start()
        val c = http.client.HTTPConnection("wax")
        c.sock = mine
        c.request("GET", "/hello")
        assertEquals("GET /hello HTTP/1.1 [('Host', 'wax'), ('Accept-Encoding', 'identity')]", c.getresponse().read().decode())
        c.close()
        assertEquals(-1, mine.fileno())
    }

    @Test
    fun a_handler_that_read_nothing_yet() {
        val h = Handler()
        assertFalse(h.hasattr("path") || h.hasattr("headers"))
        assertThrows(AttributeError::class.java) { h.headers }
        h.path = "/x"
        assertTrue(h.hasattr("path"))
        h.headers = http.client.HTTPMessage()
        assertTrue(h.hasattr("headers"))
        h.noHeaders()
        assertFalse(h.hasattr("headers"))
    }

    // ── headers ──

    private fun parsed(x: String) = http.client.parseHeaders(object : IO {
        var at = 0

        override fun readline(limit: Int): ByteArray = x.substring(at).let { rest -> rest.substring(0, rest.indexOf("\n").let { if (it < 0) rest.length else it + 1 }) }.also { at += it.length }.encode("latin-1")
    })

    /**
     * Two people, one after the other: whoever comes second finds nothing of the first. Not in `threading.local`, not in a ContextVar, not the thread's name
     * or number, and a lock that was left taken is no lock of theirs. Also when the one before ended with an error.
     */
    @Test
    fun a_connection_knows_nothing_of_the_one_before() {
        val mine = threading.local()
        val who = contextvars.ContextVar("who", default = "nobody")
        val lock = threading.RLock()
        val seen = mutableListOf<List<Any?>>()
        val threads = mutableSetOf<Any?>()
        class Person : http.server.BaseHTTPRequestHandler() {
            override fun logMessage(format: String, vararg args: Any?) {}

            override fun doGET() {
                val me = threading.currentThread()
                seen.add(listOf(mine["who"], mine.size, who.get(), sys.exception(), me.name.startsWith("Thread-"), me.ident == threading.getIdent(), me.daemon, lock.acquire(blocking = false)))
                assertTrue("a new name and a new number", threads.add(me.name) && threads.add(me.ident) && threads.add(me))
                mine["who"] = path
                who.set(path)
                me.name = "theirs"
                if (path.endsWith("5")) throw KeyError("x")
                sendResponse(200)
                sendHeader("Content-Length", "2")
                endHeaders()
                wfile.write(b("ok"))
            }
        }
        val s = object : http.server.ThreadingHTTPServer("127.0.0.1" to 0, ::Person) {
            override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {}
        }
        ends.add { s.shutdown(); s.serverClose() }
        threading.Thread(target = { s.serveForever(0.05) }, daemon = true).start()
        for (n in 1..60) with_(socket.createConnection(s.serverAddress, 10)) { it.sendall(b("GET /person$n HTTP/1.0\r\n\r\n")); it.makefile("rb").read() }
        assertEquals("the lock was left taken by the first one, and stays so", List(60) { listOf(null, 0, "nobody", null, true, true, true, it == 0) }, seen)
    }

    /** Read in a short way, or in the long one of `email`: what comes out is the same. */
    @Test
    fun headers_of_every_kind() {
        val dice = random.Random(7)
        val parts = listOf("Host", "a", "X-Y", "Content-Type", "From ", "From", ":", ": ", ":\t ", " ", "\t", "1.2.3.4", "text/html", "multipart/x; boundary=q", "message/rfc822", "\u00e9", "\r", "\r\n", "\r\n", "\r\n", "\n", "", "q=0.9, b", "--q")
        fun told(x: email.message.Message) = listOf(x.items(), x.defects.map { it::class.simpleName + it.line }, x.getPayload())
        var short = 0
        for (n in 0 until 20000) {
            val good = n % 2 == 0
            val text = (if (good) List(dice.randint(0, 5)) { "${parts[dice.randint(0, 3)]}:${if (it % 2 == 0) " " else ""}${parts[dice.randint(11, 15)]}${if (n % 3 == 0) "\n" else "\r\n"}" }.joinToString("")
                else List(dice.randint(0, 12)) { parts[dice.randint(0, parts.size - 1)] }.joinToString("")) + "\r\n"
            // the lines up to the first empty one
            val lines = text.encode("latin-1").let { b -> io.BytesIO(b).let { f -> mutableListOf<String>().also { all -> while (true) { val l = f.readline().decode("latin-1"); all.add(l); if (l in listOf("", "\n", "\r\n")) break } } } }
            val long = email.messageFromString(lines.joinToString(""))
            val it = http.client.parseHeaders(io.BytesIO(text.encode("latin-1")))
            if (it.defects.isEmpty() && it.getPayload() == "") short++
            if (it.getContentMaintype() in listOf("multipart", "message")) continue // more is made of these afterwards
            assertEquals(repr(text), told(long), told(it))
        }
        assertTrue("$short", short > 8000)
    }

    /** The bytes are Python's. Only a body that is at hand goes along with its head, so that a file that is still to be read keeps nobody waiting. */
    @Test
    fun a_head_goes_with_its_body() {
        val went = threading.Event()
        class Slow : http.server.BaseHTTPRequestHandler() {
            override fun logMessage(format: String, vararg args: Any?) {}

            override fun doGET() {
                sendResponse(200)
                if (path != "/stream") sendHeader("Content-Length", "4")
                if (path == "/file") sendHeader("Accept-Ranges", "bytes")
                endHeaders()
                if (path == "/breaks") throw KeyError("x")
                if (path != "/now") went.wait(20)
                wfile.write(b("body"))
            }

            override fun doHEAD() = doGET()
        }
        val s = object : http.server.ThreadingHTTPServer("127.0.0.1" to 0, ::Slow) {
            override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {}
        }
        ends.add { s.shutdown(); s.serverClose() }
        threading.Thread(target = { s.serveForever(0.05) }, daemon = true).start()
        fun line(what: String) = socket.createConnection(s.serverAddress, 10).also { ends.add(it::close); it.sendall(b("$what HTTP/1.0\r\n\r\n")) }
        fun all(c: socket.socket) = c.makefile("rb").read().decode("latin-1")
        for (x in listOf("GET /file", "GET /stream")) {
            went.clear()
            val c = line(x)
            val first = c.recv(65536).decode("latin-1")
            assertTrue(x, first.startsWith("HTTP/1.0 200 OK\r\nServer: ") && first.endsWith("\r\n\r\n"))
            went.set()
            assertEquals(x, "body", all(c))
        }
        went.set()
        assertTrue(all(line("GET /now")).endsWith("Content-Length: 4\r\n\r\nbody"))
        assertTrue("what was begun goes out", all(line("GET /breaks")).endsWith("Content-Length: 4\r\n\r\n"))
    }

    /** The head says how long the body is, and then there is none: on a line that is kept the head goes out all the same, before the next answer. As Python. */
    @Test
    fun a_body_that_fails_before_its_first_byte() {
        class Fails : http.server.BaseHTTPRequestHandler() {
            override val protocolVersion get() = "HTTP/1.1"

            override fun logMessage(format: String, vararg args: Any?) {}

            override fun dateTimeString(timestamp: Number?) = "now"

            override fun doGET() {
                sendResponse(200, path.drop(1))
                sendHeader("Content-Length", "4")
                endHeaders()
                try {
                    wfile.write(if (path == "/fails") throw KeyError("x") else b("body"))
                } catch (e: KeyError) {
                    // as the server's own handler: a part of the answer is out, and nothing more is said
                }
            }
        }
        val s = http.server.ThreadingHTTPServer("127.0.0.1" to 0, ::Fails)
        ends.add { s.shutdown(); s.serverClose() }
        threading.Thread(target = { s.serveForever(0.05) }, daemon = true).start()
        val c = socket.createConnection(s.serverAddress, 10).also { ends.add(it::close) }
        fun head(x: String) = "HTTP/1.1 200 $x\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: now\r\nContent-Length: 4\r\n\r\n"
        c.sendall(b("GET /fails HTTP/1.1\r\n\r\n"))
        val from = c.makefile("rb")
        assertEquals("at once, and not with the next one", head("fails"), from.read(head("fails").length).decode("latin-1"))
        c.sendall(b("GET /well HTTP/1.1\r\n\r\nGET /fails HTTP/1.1\r\n\r\nGET /last HTTP/1.1\r\nConnection: close\r\n\r\n"))
        assertEquals(head("well") + "body" + head("fails") + head("last") + "body", from.read().decode("latin-1"))
    }

    @Test
    fun what_is_below_the_headers() {
        fun below(x: String) = parsed(x).let { h -> listOf(h.items().joinToString { "${it.first}=${it.second}" }, h.getPayload() as? String ?: "a list", h.defects.size) }
        assertEquals(listOf("Host=x", "", 0), below("Host: x\r\n\r\n"))
        assertEquals("a lone \\r ends a line too", listOf("Host=x, X-Forwarded-For=1.2.3.4", "", 0), below("Host: x\rX-Forwarded-For: 1.2.3.4\r\n\r\n"))
        assertEquals(listOf("Host=x", "X-Forwarded-For: 1.2.3.4\r\n\r\n", 0), below("Host: x\r\rX-Forwarded-For: 1.2.3.4\r\n\r\n"))
        assertEquals(listOf("Host=x", "odd\r\nX-Forwarded-For: 1.2.3.4\r\n\r\n", 1), below("Host: x\r\nodd\r\nX-Forwarded-For: 1.2.3.4\r\n\r\n"))
        assertEquals("Python's own way with it", listOf("Content-Type=message/rfc822", "a list", 0), below("Content-Type: message/rfc822\r\rX-Forwarded-For: 1.2.3.4\r\n\r\n"))
        assertEquals("a value that begins on the next line", listOf("b\r\n c", ""), parsed("A:\r\n b\r\n c\r\nB: \r\n\r\n").let { listOf(it["A"], it["B"]) })
        assertTrue(parsed("odd\r\n\r\n").defects.single() is email.errors.MissingHeaderBodySeparatorDefect)
        fun defects(x: String) = parsed("Content-Type: $x\r\n\r\n").defects.map { it::class.simpleName }
        assertEquals(listOf("NoBoundaryInMultipartDefect", "MultipartInvariantViolationDefect"), defects("multipart/mixed"))
        assertEquals(listOf("StartBoundaryNotFoundDefect", "MultipartInvariantViolationDefect"), defects("multipart/form-data; boundary=x"))
        assertEquals(
            listOf("InvalidMultipartContentTransferEncodingDefect", "StartBoundaryNotFoundDefect", "MultipartInvariantViolationDefect"),
            defects("multipart/mixed; boundary=x\r\nContent-Transfer-Encoding: base64"),
        )
        assertEquals("one of its parts is there", listOf("a list", 2), below("Content-Type: multipart/mixed; boundary=x\r\nodd\r\n--x\r\n\r\n").drop(1))
        assertEquals(emptyList<String>(), defects("message/external-body") + defects("text/plain"))
    }

    @Test
    fun the_kind_of_what_was_sent() {
        val kinds = listOf("", "text/HTML; charset=x", "x", "a/b/c", " application/json ;x", ";").map { parsed("Content-Type: $it\r\n\r\n").getContentType() }
        assertEquals(listOf("text/plain", "text/html", "text/plain", "text/plain", "application/json", "text/plain"), kinds)
        assertEquals("text/plain", parsed("\r\n").getContentType())
        val h = parsed("A: 1\r\na: 2\r\nB: 3\r\n\r\n")
        assertEquals(listOf("1", listOf("1", "2"), null, "x"), listOf(h["a"], h.getAll("A"), h["c"], h.get("c", "x")))
        h.remove("A")
        h["B"] = "4"
        assertEquals(listOf("B" to "3", "B" to "4"), h.items())
    }

    // ── the client ──

    private fun sent(method: String, url: String, body: Any? = null, headers: Map<String, Any?> = emptyMap()): String {
        val p = pretend()
        val c = http.client.HTTPConnection("127.0.0.1", p.port, timeout = 5)
        c.request(method, url, body, headers)
        c.getresponse().read()
        return p.asked[0]
    }

    private fun piece(x: String) = object : IO {
        var left = x

        override fun read(n: Int): ByteArray = left.encode().also { left = "" }
    }

    @Test
    fun what_goes_out() {
        val head = "HTTP/1.1\r\nHost: PORT\r\nAccept-Encoding: identity\r\n"
        assertEquals("GET /a $head\r\n", sent("GET", "/a"))
        assertEquals("POST /a ${head}Content-Length: 0\r\n\r\n", sent("POST", "/a"))
        assertEquals("POST /a ${head}Content-Length: 2\r\n\r\nhé", sent("POST", "/a", "hé"))
        assertEquals("GET /a HTTP/1.1\r\nhost: x\r\naccept-encoding: gzip\r\nX: 1\r\n\r\n", sent("GET", "/a", null, mapOf("host" to "x", "accept-encoding" to "gzip", "X" to 1)))
        assertEquals("PUT /a ${head}Transfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n0\r\n\r\n", sent("PUT", "/a", piece("abc")))
        assertEquals("PUT /a ${head}Transfer-Encoding: chunked\r\n\r\n2\r\nab\r\n1\r\nc\r\n0\r\n\r\n", sent("PUT", "/a", listOf("ab".encode(), "c".encode())))
        assertEquals("GET http://u.example:81/x HTTP/1.1\r\nHost: u.example:81\r\nAccept-Encoding: identity\r\n\r\n", sent("GET", "http://u.example:81/x"))
        assertEquals("DELETE / $head\r\n", sent("DELETE", ""))
    }

    @Test
    fun what_does_not() {
        fun why(method: String = "GET", url: String = "/", headers: Map<String, Any?> = emptyMap()) = assertThrows(Exception::class.java) { sent(method, url, null, headers) }
        assertEquals("URL can't contain control characters. '/a b' (found at least ' ')", why(url = "/a b").message)
        assertTrue(why(url = "/a\r\nX: y") is http.client.InvalidURL)
        assertEquals("method can't contain control characters. 'GE\\nT' (found at least '\\n')", why(method = "GE\nT").message)
        assertEquals("Invalid header value b'b\\r\\nC: d'", why(headers = mapOf("A" to "b\r\nC: d")).message)
        assertEquals("Invalid header name b'A:'", why(headers = mapOf("A:" to "b")).message)
        assertTrue(why(headers = mapOf("A" to "€")) is UnicodeError)
        assertEquals("nonnumeric port: 'x'", assertThrows(http.client.InvalidURL::class.java) { http.client.HTTPConnection("a:x") }.message)
    }

    private fun told(answer: String, read: (http.client.HTTPResponse) -> Any? = { it.read().decode() }): Any? {
        val p = pretend(answer)
        val c = http.client.HTTPConnection("127.0.0.1", p.port, timeout = 5)
        return try {
            c.request("GET", "/")
            c.getresponse().let { listOf(it.status, it.reason, read(it)) }
        } catch (e: Exception) {
            if (e !is http.client.HTTPException) throw e
            "${e::class.simpleName}: ${s(e as Throwable)}"
        } finally {
            c.close()
        }
    }

    @Test
    fun what_comes_back() {
        assertEquals(listOf(200, "OK", "hello"), told("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello and more"))
        assertEquals(listOf(200, "A  B", "hello"), told("HTTP/1.0 200 A  B \r\n\r\nhello"))
        assertEquals(listOf(204, "N", ""), told("HTTP/1.1 204 N\r\nContent-Length: 5\r\n\r\nhello"))
        assertEquals(listOf(200, "OK", "x"), told("HTTP/1.1 100 Continue\r\nA: b\r\n\r\nHTTP/1.1 200 OK\r\n\r\nx"))
        assertEquals(listOf(200, "", "hello"), told("HTTP/1.1 200\r\nContent-Length: -5\r\n\r\nhello"))
        assertEquals("IncompleteRead: IncompleteRead(5 bytes read, 15 more expected)", told("HTTP/1.1 200 OK\r\nContent-Length: 20\r\n\r\nhello"))
        assertEquals("RemoteDisconnected: Remote end closed connection without response", told(""))
        assertEquals("BadStatusLine: hello\r\n", told("hello\r\n\r\n"))
        assertEquals("BadStatusLine: HTTP/1.1 99 x\r\n", told("HTTP/1.1 99 x\r\n\r\n"))
        assertEquals("UnknownProtocol: HTTP/2", told("HTTP/2 200 x\r\n\r\n"))
        assertEquals("LineTooLong: got more than 65536 bytes when reading status line", told("HTTP/1.1 200 ${"a".repeat(65540)}\r\n\r\n"))
        assertEquals("TooManyHeaders: got more than 100 headers", told("HTTP/1.1 200 OK\r\n${"A: b\r\n".repeat(101)}\r\n"))
    }

    @Test
    fun in_chunks() {
        val whole = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n7;x=y\r\n\nworld!\r\n0\r\nT: 1\r\n\r\n"
        assertEquals(listOf(200, "OK", "hello\nworld!"), told(whole))
        assertEquals(listOf(200, "OK", listOf("hel", "lo\n", "wor", "ld!")), told(whole) { r -> generateSequence { r.read(3).decode().ifEmpty { null } }.toList() })
        assertEquals(listOf(200, "OK", listOf("hello\n", "world!")), told(whole) { r -> r.map { it.decode() } })
        assertEquals(listOf(200, "OK", listOf("hello", "\nwor", "ld!")), told(whole) { r -> listOf(r.read1().decode(), r.read1(4).decode(), r.read1(9).decode()) })
        assertEquals("IncompleteRead: IncompleteRead(0 bytes read)", told("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhel"))
        assertEquals("IncompleteRead: IncompleteRead(5 bytes read)", told("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n"))
        assertEquals("IncompleteRead: IncompleteRead(0 bytes read)", told("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\nhello\r\n"))
    }

    @Test
    fun bit_by_bit_and_what_is_left() {
        told("HTTP/1.1 200 OK\r\nContent-Length: 9\r\nX: 1\r\nx: 2\r\n\r\none\ntwo\nx") { r ->
            assertEquals(listOf("1, 2", null, "?"), listOf(r.getheader("X"), r.getheader("Y"), r.getheader("Y", "?")))
            assertEquals(9L, r.length)
            assertEquals("one\n", r.readline().decode())
            assertEquals(5L, r.length)
            assertEquals("tw", r.read1(2).decode())
            assertEquals("o\nx", r.read(50).decode())
            assertTrue(r.isclosed())
            assertEquals(0, r.read(5).size)
        }
        told("HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\none") { r ->
            assertEquals("one", r.read(20).decode())
            assertEquals("the end came too early, which only `length` tells", 0 to 6L, r.read1(20).size to r.length)
        }
    }

    @Test
    fun one_line_for_several_requests() {
        val s = serve(::Handler11)
        val c = http.client.HTTPConnection("127.0.0.1", s.serverPort, timeout = 5)
        ends.add(c::close)
        c.request("GET", "/1")
        val line = c.sock
        val r = c.getresponse()
        assertThrows(http.client.ResponseNotReady::class.java) { c.getresponse() }
        r.read()
        c.request("GET", "/2")
        assertTrue("GET /2" in c.getresponse().read().decode())
        assertTrue(line === c.sock)
        assertThrows(http.client.CannotSendRequest::class.java) { repeat(2) { c.request("GET", "/3") } }
    }

    @Test
    fun a_line_of_ones_own() {
        class Mine : http.client.HTTPConnection("pod.example") {
            override val defaultPort = 443
            override val autoOpen = 0
        }
        assertEquals(443, Mine().port)
        assertThrows(http.client.NotConnected::class.java) { Mine().request("GET", "/") }
        val (a, b) = socket.socketpair()
        val c = Mine()
        c.sock = a
        b.sendall("HTTP/1.0 200 OK\r\n\r\nwell".encode())
        b.shutdown(socket.SHUT_WR)
        c.request("GET", "/")
        assertEquals("well", c.getresponse().read().decode())
        assertNull("it went over to the answer", c.sock)
        assertEquals("GET / HTTP/1.1\r\nHost: pod.example\r\nAccept-Encoding: identity\r\n\r\n", b.recv(1000).decode())
        assertEquals("closed once the answer was read", listOf(-1, 0), listOf(a.fileno(), b.recv(1).size))
        b.close()
    }

    private companion object {
        val log: java.util.concurrent.ConcurrentLinkedQueue<String> = java.util.concurrent.ConcurrentLinkedQueue()

        val ERROR =
            """
            |<!DOCTYPE HTML>
            |<html lang="en">
            |    <head>
            |        <meta charset="utf-8">
            |        <style type="text/css">
            |            :root {
            |                color-scheme: light dark;
            |            }
            |        </style>
            |        <title>Error response</title>
            |    </head>
            |    <body>
            |        <h1>Error response</h1>
            |"""
                .trimMargin()

        /** To a handler of HTTP/1.0 (0) or 1.1 (1): what is sent, and all that comes back. */
        val REQUESTS =
            listOf(
                Triple(0, "GET / HTTP/1.0\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 17\r\n\r\nGET / HTTP/1.0 []"),
                Triple(0, "GET /a HTTP/1.1\r\nHost: x\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 31\r\n\r\nGET /a HTTP/1.1 [('Host', 'x')]"),
                Triple(1, "GET /a HTTP/1.1\r\nHost: x\r\n\r\nGET /b HTTP/1.1\r\nConnection: close\r\n\r\nGET /c HTTP/1.1\r\n\r\n", "HTTP/1.1 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 31\r\n\r\nGET /a HTTP/1.1 [('Host', 'x')]HTTP/1.1 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 41\r\n\r\nGET /b HTTP/1.1 [('Connection', 'close')]"),
                Triple(1, "GET /a HTTP/1.0\r\n\r\nGET /b HTTP/1.0\r\n\r\n", "HTTP/1.1 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 18\r\n\r\nGET /a HTTP/1.0 []"),
                Triple(1, "GET /a HTTP/1.0\r\nConnection: Keep-Alive\r\n\r\nGET /b HTTP/1.0\r\n\r\n", "HTTP/1.1 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 46\r\n\r\nGET /a HTTP/1.0 [('Connection', 'Keep-Alive')]HTTP/1.1 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 18\r\n\r\nGET /b HTTP/1.0 []"),
                Triple(0, "GET /old\r\n\r\n", "GET /old HTTP/0.9 []"),
                Triple(0, "POST /\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad HTTP/0.9 request type ('POST').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "\r\n", ""),
                Triple(0, "", ""),
                Triple(0, "GET\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad request syntax ('GET').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(1, "GET / HTTP/2.0\r\n\r\n", "<E>        <p>Error code: 505</p>\n        <p>Message: Invalid HTTP version (2.0).</p>\n        <p>Error code explanation: 505 - Cannot fulfill request.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET / HTTP/1\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad request version ('HTTP/1').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET / HTTP/1.1.1\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad request version ('HTTP/1.1.1').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET / HTTP/1.²\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad request version ('HTTP/1.Â²').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET / HTTP/1.12345678901\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad request version ('HTTP/1.12345678901').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET / FTP/1.0\r\n\r\n", "<E>        <p>Error code: 400</p>\n        <p>Message: Bad request version ('FTP/1.0').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET / a b HTTP/1.1\r\n\r\n", "HTTP/1.0 400 Bad request syntax ('GET / a b HTTP/1.1')\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nConnection: close\r\nContent-Type: text/html;charset=utf-8\r\nContent-Length: 498\r\n\r\n<E>        <p>Error code: 400</p>\n        <p>Message: Bad request syntax ('GET / a b HTTP/1.1').</p>\n        <p>Error code explanation: 400 - Bad request syntax or unsupported method.</p>\n    </body>\n</html>\n"),
                Triple(0, "GET //evil/x HTTP/1.0\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 23\r\n\r\nGET /evil/x HTTP/1.0 []"),
                Triple(0, "  GET   /x\t HTTP/1.0 \r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 18\r\n\r\nGET /x HTTP/1.0 []"),
                Triple(1, "FOO / HTTP/1.1\r\nHost: x\r\n\r\n", "HTTP/1.1 501 Unsupported method ('FOO')\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nConnection: close\r\nContent-Type: text/html;charset=utf-8\r\nContent-Length: 481\r\n\r\n<E>        <p>Error code: 501</p>\n        <p>Message: Unsupported method ('FOO').</p>\n        <p>Error code explanation: 501 - Server does not support this operation.</p>\n    </body>\n</html>\n"),
                Triple(0, "get / HTTP/1.0\r\n\r\n", "HTTP/1.0 501 Unsupported method ('get')\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nConnection: close\r\nContent-Type: text/html;charset=utf-8\r\nContent-Length: 481\r\n\r\n<E>        <p>Error code: 501</p>\n        <p>Message: Unsupported method ('get').</p>\n        <p>Error code explanation: 501 - Server does not support this operation.</p>\n    </body>\n</html>\n"),
                Triple(0, "PUT / HTTP/1.0\r\n\r\n", "HTTP/1.0 501 Unsupported method ('PUT')\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nConnection: close\r\nContent-Type: text/html;charset=utf-8\r\nContent-Length: 481\r\n\r\n<E>        <p>Error code: 501</p>\n        <p>Message: Unsupported method ('PUT').</p>\n        <p>Error code explanation: 501 - Server does not support this operation.</p>\n    </body>\n</html>\n"),
                Triple(0, "<b>'\u0085 / HTTP/1.0\r\n\r\n", "HTTP/1.0 501 Unsupported method (\"<b>'\")\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nConnection: close\r\nContent-Type: text/html;charset=utf-8\r\nContent-Length: 488\r\n\r\n<E>        <p>Error code: 501</p>\n        <p>Message: Unsupported method (\"&lt;b&gt;'\").</p>\n        <p>Error code explanation: 501 - Server does not support this operation.</p>\n    </body>\n</html>\n"),
                Triple(0, "HEAD / HTTP/1.0\r\n\r\n", "HTTP/1.0 204 No Content\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\n\r\n"),
                Triple(0, "HEAD / HTTP/3.1\r\n\r\n", "<E>        <p>Error code: 505</p>\n        <p>Message: Invalid HTTP version (3.1).</p>\n        <p>Error code explanation: 505 - Cannot fulfill request.</p>\n    </body>\n</html>\n"),
                Triple(1, "GET / HTTP/1.1\r\nExpect: 100-Continue\r\nConnection: close\r\n\r\n", "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 68\r\n\r\nGET / HTTP/1.1 [('Expect', '100-Continue'), ('Connection', 'close')]"),
                Triple(0, "GET / HTTP/1.1\r\nExpect: 100-continue\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 43\r\n\r\nGET / HTTP/1.1 [('Expect', '100-continue')]"),
                Triple(0, "POST / HTTP/1.0\r\nContent-Length: 5\r\n\r\nhello", "HTTP/1.0 200 Fine\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 5\r\n\r\nhello"),
                Triple(0, "GET / HTTP/1.0\r\nA: 1\r\n b\r\n\tc\r\nA: 2\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 52\r\n\r\nGET / HTTP/1.0 [('A', '1\\r\\n b\\r\\n\\tc'), ('A', '2')]"),
                Triple(0, "GET / HTTP/1.0\r\nA:\t 1 \r\nnocolon\r\nB: 2\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 28\r\n\r\nGET / HTTP/1.0 [('A', '1 ')]"),
                Triple(0, "GET / HTTP/1.0\r\nA: x\rB: y\r\nC: z\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 51\r\n\r\nGET / HTTP/1.0 [('A', 'x'), ('B', 'y'), ('C', 'z')]"),
                Triple(0, "GET / HTTP/1.0\r\nA: x\r\rB: y\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 27\r\n\r\nGET / HTTP/1.0 [('A', 'x')]"),
                Triple(0, "GET / HTTP/1.0\nA:1\n\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 27\r\n\r\nGET / HTTP/1.0 [('A', '1')]"),
                Triple(0, "GET / HTTP/1.0\r\nA: 1", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 27\r\n\r\nGET / HTTP/1.0 [('A', '1')]"),
                Triple(0, "GET / HTTP/1.0\r\n: 2\r\nB : 3\r\n\r\n", "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.14.3\r\nDate: D\r\nContent-Length: 17\r\n\r\nGET / HTTP/1.0 []"),
            )
    }

    init {
        log.clear()
    }
}
