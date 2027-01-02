package base

import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/** Against `openssl`, which Python uses too: its certificate for pod.example, its server and its client. */
class SslTest {
    companion object {
        private lateinit var folder: java.io.File
        private val cert get() = "$folder/cert.pem"
        private val key get() = "$folder/key.pem"

        @BeforeClass
        @JvmStatic
        fun make() {
            assumeTrue(runCatching { subprocess.run(listOf("openssl", "version"), captureOutput = true).returncode == 0 }.getOrDefault(false))
            folder = java.nio.file.Files.createTempDirectory("ssl").toFile()
            val names = "[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=pretend\n[ext]\nsubjectAltName=DNS:pod.example,DNS:files.example,IP:127.0.0.1\n"
            java.io.File(folder, "names").writeText(names)
            val how = listOf("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-config", "$folder/names", "-keyout", key, "-out", cert)
            subprocess.run(how, check = true, captureOutput = true)
            subprocess.run(listOf("openssl", "rsa", "-in", key, "-traditional", "-out", "$folder/old.pem"), captureOutput = true)
        }

        @AfterClass
        @JvmStatic
        fun gone() {
            if (::folder.isInitialized) folder.deleteRecursively()
        }
    }

    private val open = mutableListOf<socket.socket>()

    @After fun end() = open.forEach { it.close() }

    private fun <T : socket.socket> keep(s: T): T = s.also { open.add(it) }

    private val shows = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)

    /** Takes each line that comes to it, and has `work` done with it. */
    private fun serve(greet: Boolean = false, work: (socket.socket) -> Unit): Pair<String, Int> {
        shows.loadCertChain(cert, key)
        val door = keep(shows.wrapSocket(socket.createServer("127.0.0.1" to 0), serverSide = true, doHandshakeOnConnect = greet))
        threading.Thread(target = { while (door.fileno() != -1) suppress<OSError> { with_(door.accept().first) { suppress<OSError> { work(it) } } } }, daemon = true).start()
        return door.getsockname()
    }

    private fun echo(s: socket.socket) {
        val f = s.makefile("rb")
        while (true) s.sendall(f.readline().also { if (it.isEmpty()) return })
    }

    private fun ask(to: Pair<String, Int>, context: ssl.SSLContext = ssl.createDefaultContext(cafile = cert), name: String = "pod.example", timeout: Number = 5) =
        keep(context.wrapSocket(keep(socket.createConnection(to, timeout = timeout)), serverHostname = name))

    @Test
    fun there_and_back() {
        for (greet in listOf(false, true)) {
            val to = serve(greet, ::echo)
            val plain = socket.createConnection(to, timeout = 5)
            val s = keep(ssl.createDefaultContext(cafile = cert).wrapSocket(plain, serverHostname = "pod.example"))
            assertEquals("the line went over", listOf<Any?>(-1, 5.0), listOf(plain.fileno(), s.gettimeout()))
            s.sendall("hello\n".encode())
            assertEquals("hello\n", s.recv(100).decode())
            val long = ByteArray(3_000_000) { if (it == 2_999_999) 10 else (it % 200 + 11).toByte() }
            val t = threading.Thread(target = { s.sendall(long) })
            t.start()
            assertArrayEquals(long, s.makefile("rb").readline())
            t.join()
            s.close()
            s.close()
            assertEquals(-1, s.fileno())
        }
    }

    @Test
    fun whom_it_believes() {
        val to = serve { echo(it) }
        for ((context, name) in listOf(ssl.createDefaultContext() to "pod.example", ssl.createDefaultContext(cafile = cert) to "other.example", ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT) to "pod.example")) {
            val s = keep(socket.createConnection(to, timeout = 5))
            val e = assertThrows(ssl.SSLCertVerificationError::class.java) { context.wrapSocket(s, serverHostname = name) }
            assertTrue(s(e), s(e).startsWith("[SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: "))
            assertEquals("closed", -1, s.fileno())
        }
        val any = ssl.createDefaultContext()
        assertEquals("Cannot set verify_mode to CERT_NONE when check_hostname is enabled.", assertThrows(ValueError::class.java) { any.verifyMode = ssl.CERT_NONE }.message)
        any.checkHostname = false
        any.verifyMode = ssl.CERT_NONE
        ask(to, any, "whoever.example").let { it.sendall("x\n".encode()); assertEquals("x\n", it.recv(9).decode()); it.close() }
        ask(to, name = "files.example")
    }

    /** Digits and dots that are no address are a name like any other. */
    @Test
    fun for_whom_a_certificate_is() {
        val to = serve { echo(it) }
        val context = ssl.createDefaultContext(cafile = cert)
        for (name in listOf("pod.example", "127.0.0.1")) ask(to, context, name).close()
        for (name in listOf("1.2.3", "127.2", "2130706434", "0x7f000002", "127.0.0.2", "999.0.0.1", "1.2.3.4.5", "::1", "fe80::1%lo0")) {
            val e = assertThrows(name, ssl.SSLCertVerificationError::class.java) { ask(to, context, name) }
            assertTrue(s(e), s(e).startsWith("[SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: "))
        }
    }

    @Test
    fun how_a_context_begins() {
        val c = ssl.createDefaultContext()
        assertEquals(true to ssl.CERT_REQUIRED, c.checkHostname to c.verifyMode)
        assertEquals("check_hostname requires server_hostname", assertThrows(ValueError::class.java) { c.wrapSocket(keep(socket.socket())) }.message)
        assertEquals(false to ssl.CERT_NONE, shows.checkHostname to shows.verifyMode)
        assertThrows(ssl.SSLError::class.java) { c.loadVerifyLocations(key) }
        assertThrows(FileNotFoundError::class.java) { c.loadVerifyLocations("$folder/nothing") }
        shows.loadCertChain(cert, "$folder/old.pem")
    }

    private class Timed : ssl.SSLSocket() {
        var reads = 0

        override fun recvInto(buffer: ByteArray, nbytes: Int, flags: Int): Int {
            reads++
            return super.recvInto(buffer, nbytes, flags)
        }
    }

    @Test
    fun a_class_of_ones_own() {
        val to = serve { echo(it) }
        val context = ssl.createDefaultContext(cafile = cert)
        context.sslsocketClass = ::Timed
        val s = ask(to, context) as Timed
        s.sendall("a\nb\n".encode())
        val f = s.makefile("rb")
        assertEquals("a\nb\n", f.readline().decode() + f.readline().decode())
        assertTrue(s.reads in 1..2)
        val none = keep(context.wrapSocket(socket.socket(), serverHostname = "pod.example", doHandshakeOnConnect = false))
        assertTrue(none.fileno() > 0)
        none.close()
        assertEquals(-1, none.fileno())
    }

    @Test
    fun who_is_slow() {
        val silent = keep(socket.createServer("127.0.0.1" to 0))
        assertEquals("_ssl.c: The handshake operation timed out", assertThrows(TimeoutError::class.java) { ask(silent.getsockname(), timeout = 0.1) }.message)
        val s = ask(serve { echo(it) })
        s.settimeout(0.05)
        assertEquals("The read operation timed out", assertThrows(TimeoutError::class.java) { s.recv(1) }.message)
        s.settimeout(5)
        s.sendall("x\n".encode())
        assertEquals("it goes on afterwards", "x\n", s.recv(9).decode())
    }

    @Test
    fun who_is_no_server_of_this_kind() {
        val odd = keep(socket.createServer("127.0.0.1" to 0))
        threading.Thread(target = { suppress<OSError> { odd.accept().first.let { it.recv(10); it.sendall("HTTP/1.0 400 Bad\r\n\r\n".encode()); it.close() } } }, daemon = true).start()
        assertThrows(ssl.SSLError::class.java) { ask(odd.getsockname()) }
        threading.Thread(target = { suppress<OSError> { odd.accept().first.let { it.recv(1000); it.shutdown(socket.SHUT_RDWR); it.close() } } }, daemon = true).start()
        assertTrue(assertThrows(OSError::class.java) { ask(odd.getsockname()) }.let { it is ssl.SSLEOFError || it is ConnectionResetError })
    }

    @Test
    fun an_end_without_goodbye() {
        val s = ask(serve { it.recv(1); it.sendall("last".encode()) })
        s.sendall("x".encode())
        assertEquals("last", s.makefile("rb").read().decode())
    }

    @Test
    fun without_waiting() {
        val s = ask(serve { it.recv(5); it.sendall(ByteArray(20000)) })
        s.setblocking(false)
        assertThrows(ssl.SSLWantReadError::class.java) { s.recv(10) }
        s.sendall("go".encode())
        var n = 0
        while (n < 20000) {
            if (s.pending() == 0) assertSame(s, select.select(listOf(s), emptyList(), emptyList(), 5).first.single())
            n += try { s.recv(65536).size } catch (e: ssl.SSLWantReadError) { 0 }
        }
        assertEquals(20000, n)
    }

    @Test
    fun cut_by_another_thread() {
        val s = ask(serve { echo(it) })
        s.settimeout(null)
        threading.Timer(0.1) { s.shutdown(socket.SHUT_RDWR) }.start()
        assertEquals(0, s.recv(1).size)
    }

    @Test
    fun an_http_server_behind_it() {
        class H : http.server.BaseHTTPRequestHandler() {
            override fun logMessage(format: String, vararg args: Any?) {}

            override fun doGET() {
                sendResponse(200)
                endHeaders()
                wfile.write(headers.get("Host", "").encode())
            }
        }
        val httpd = http.server.ThreadingHTTPServer("127.0.0.1" to 0, ::H)
        shows.loadCertChain(cert, key)
        httpd.socket_ = shows.wrapSocket(httpd.socket_, serverSide = true, doHandshakeOnConnect = false)
        threading.Thread(target = httpd::serveForever, daemon = true).start()
        try {
            val any = ssl.createDefaultContext(cafile = cert).apply { checkHostname = false }
            val url = "https://127.0.0.1:${httpd.serverPort}"
            assertEquals(url.drop(8), urllib.request.urlopen(url, context = any, timeout = 5).read().decode())
            val e = assertThrows(urllib.error.URLError::class.java) { urllib.request.urlopen(url, timeout = 5) }
            assertTrue(e.reason is ssl.SSLCertVerificationError)
            assertFalse("http here makes no sense", runCatching { urllib.request.urlopen(url.replace("https", "http"), timeout = 5) }.isSuccess)
        } finally {
            httpd.shutdown()
            httpd.serverClose()
        }
    }

    @Test
    fun with_openssl_itself() {
        shows.loadCertChain(cert, key)
        val door = keep(shows.wrapSocket(socket.createServer("127.0.0.1" to 0), serverSide = true))
        val port = door.getsockname().second
        for (version in listOf("-tls1_2", "-tls1_3")) {
            val how = listOf("openssl", "s_client", version, "-connect", "127.0.0.1:$port", "-CAfile", cert, "-verify_hostname", "pod.example", "-verify_return_error", "-quiet", "-servername", "pod.example")
            val p = subprocess.Popen(how, stdin = subprocess.PIPE, stdout = subprocess.PIPE, stderr = subprocess.DEVNULL)
            with_(door.accept().first) {
                it.sendall("from here\n".encode())
                assertEquals("from here\n", p.stdout.readline().decode())
                p.stdin.write("from there\n".encode())
                assertEquals("from there\n", it.makefile("rb").readline().decode())
            }
            p.kill()
            p.exit(null)
        }
    }
}
