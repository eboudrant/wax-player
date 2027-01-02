/** Where the address for outside leads (server/outsidecheck.py): this machine asks itself, by pretend proxies on localhost. */
package test_outsidecheck

import base.*
import org.junit.Test
import server.*
import testing.*

val NAME = "music.example.com"
val OUT = dictOf("X-Forwarded-For" to "203.0.113.9")


/** Hands a request on, as a proxy that says who asked, or as one that says nothing and writes a name of the house. */
class Proxy(val to: Pair<String, Int>?, val says: Dict, val status: Int) : http.server.BaseHTTPRequestHandler() {
    /** With what Python's test puts on the server by itself. */
    class Server(made: () -> Proxy, val elsewhere: String) : http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), made) {
        val asked = sharedList<Pair<String, Dict>>()
        var drip: ((Proxy) -> Unit)? = null
    }

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        val server = server as Server
        server.drip?.let { return it(this) }
        server.asked.add(Pair(path, dictOf(*headers.items().toTypedArray())))
        if (status != 0) {
            sendResponse(status)
            sendHeader("Location", server.elsewhere)
            sendHeader("Content-Length", "0")
            return endHeaders()
        }
        val c = http.client.HTTPConnection(to!!.first, to.second, timeout = 5)
        c.request("GET", path, headers = dictOf("Host" to headers["Host"], *says.pairs))
        val r = c.getresponse()
        val data = r.read()
        c.close()
        sendResponse(r.status)
        sendHeader("Content-Length", str(len(data)))
        endHeaders()
        wfile.write(data)
    }
}


/** Nobody listens there, nor will: the system gives ports from 32768 up by itself, so no other test gets it meanwhile. */
fun nobodysPort(): Int {
    while (true) {
        with_(socket.socket()) { s -> suppress<OSError> {
            val port = random.randrange(20000, 32000)
            s.bind(Pair("127.0.0.1", port))
            return port
        } }
    }
}


class OutsideCheckTest : test_door.Doors() {
    var nowhere: Int = 0
    override fun setUp() {
        super.setUp()
        pin()
        val people = mutableListOf(dictOf("address" to "kim@example.com", "profile" to "main"))
        signin._save(
            "google-signin.json",
            dictOf("on" to true, "by" to signin.BY[true], "host" to NAME, "client_id" to "1.apps.googleusercontent.com", "client_secret" to "x", "people" to people),
        )
        nowhere = nobodysPort()
        for (p in listOf(patcher(builtins, "print"), patcher(
            config, "HTTP_PORT", nowhere), patcher(
            outsidecheck, "HTTP", nowhere), patcher(
            outsidecheck, "_secured", { s: Any?, _: Any?, _: Any? -> s }), patcher(
            outsidecheck, "_near", { _: Any?, _: Any? -> false }), patcher(
            outsidecheck, "_addresses", { _: Any? -> listOf("127.0.0.1") }), patcher(
            outsidecheck, "LONGEST", 3), patcher(
            outsidecheck, "SECONDS", 1), patcher(access, "ownDoor",
            true), patcher(access, "ownName",
            NAME), patcher(
            door, "follow"),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        addCleanup { outsidecheck.last.clear() }
        addCleanup { outsidecheck._asked.clear() }
    }

    fun proxy(to: Pair<String, Int>? = null, says: Dict? = null, status: Int = 0, tls: Boolean = false): Proxy.Server {
        val httpd = Proxy.Server({ Proxy(to, says ?: dictOf(), status) }, "http://127.0.0.1:${door_.second}/")
        if (tls) https(httpd)  // before it is waited at: Python's has the same number afterwards, this one is another socket
        threading.Thread(target = { httpd.serveForever(0.02) }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        return httpd
    }

    /** With a certificate that nobody trusts. */
    fun https(httpd: Proxy.Server): Proxy.Server {
        val files = listOf("key.pem", "cert.pem").map { n -> str(root / n) }
        val made = mutableListOf("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=x", "-keyout", files[0], "-out", files[1])
        subprocess.run(made, check = true, captureOutput = true)
        val context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.loadCertChain(files[1], files[0])
        httpd.socket_ = context.wrapSocket(httpd.socket_, serverSide = true)
        return httpd
    }

    fun look(port: Int, vararg more: Pair<String, Any?>): Dict {
        patch(outsidecheck, "HTTPS", port) { patchMultiple(outsidecheck, *more) {
            return outsidecheck.look(NAME)
        } }
    }

    @Test fun test_the_right_port_and_the_wrong_one() {
        assertEqual(look(proxy(door_).serverAddress.second)["found"], "outside")
        for (says in listOf(dictOf(), OUT, dictOf("Host" to "192.168.1.9:8780"))) {  // refused there, or answered as home by a proxy that says nothing
            val port = proxy(home, says).serverAddress.second
            val found = look(port)
            assertEqual(Pair(found["found"], found["port"]), Pair("home", port), says)
        }
    }

    @Test fun test_a_door_that_was_opened_once() {
        val right = proxy(door_).serverAddress.second
        patch(config, "HTTP_PORT", home.second) {
            val found = look(right)
            assertEqual(Pair(found["found"], found["port"]), Pair("home", home.second), "the router opens home's port")
            assertEqual(look(right, "_near" to { _: Any?, _: Any? -> true })["found"], "inside", "at home that port is open anyway")
        }
        val old = proxy(home).serverAddress.second
        assertEqual(look(right, "HTTP" to old)["port"], old, "the same name without https")
    }

    @Test fun test_what_could_not_be_checked_is_never_well() {
        val right = proxy(door_).serverAddress.second; val other = proxy(status = 302)
        val found = look(other.serverAddress.second)
        assertEqual(Pair(found["found"], found["status"]), Pair("other", 302), "it does not go where it is sent")
        assertEqual(look(nowhere)["found"], "nothing")
        assertEqual(look(right, "_addresses" to { _: Any? -> listOf<String>() })["found"], "no_name")
        assertEqual(look(right, "_addresses" to { _: Any? -> listOf("127.0.0.1", "::1") })["found"], "partly")
        assertEqual(look(right, "_near" to { _: Any?, _: Any? -> true })["found"], "inside")
    }

    @Test fun test_no_more_than_a_number_is_told() {
        val there = proxy(status = 404)
        look(there.serverAddress.second)
        val (path, headers) = there.asked.single()
        assertRegex(path, """^/api/hello\?check=[\w-]{32}$""")
        assertEqual(headers.filter { (k, _) -> k != "Host" }, dictOf("User-Agent" to "wax-player", "Connection" to "close", "Accept-Encoding" to "identity"))
        assertEqual(headers["Host"], NAME)
        assertEqual(outsidecheck._asked, dictOf(), "nothing is waited for any more")
    }

    @Test fun test_somebody_who_does_not_end_is_not_waited_for() {
        with_(socket.createServer(Pair("127.0.0.1", 0))) { silent ->
            val began = time.monotonic()
            assertEqual(look(silent.getsockname().second, "LONGEST" to 0.4)["found"], "other")
            assertEqual(look(nowhere, "LONGEST" to 0.4, "_addresses" to { _: Any? -> time.sleep(2.0); listOf("127.0.0.1") })["found"], "no_name")
            assertLess(time.monotonic() - began, 1.8)
        }
    }

    @Test fun test_a_certificate_that_no_browser_trusts() {
        skipUnless(shutil.which("openssl"), "needs openssl")
        for ((to, found) in listOf(Pair(door_, "outside"), Pair(home, "home"))) {
            val there = proxy(to, tls = true)
            val said = look(there.serverAddress.second, "_secured" to SECURED, "LONGEST" to 9)  // it asks twice, on a machine that may be busy
            assertEqual(Pair(said["found"], said["trusted"]), Pair(found, found == "home"), "what matters more is said first")
            val near = look(there.serverAddress.second, "_secured" to SECURED, "_near" to { _: Any?, _: Any? -> true })
            assertEqual(Pair(near["found"], near["trusted"]), if (found == "outside") Pair("inside", false) else Pair("home", true))
        }
    }

    @Test fun test_two_addresses() {
        val right = proxy(door_).serverAddress.second; val other = proxy(status = 404).serverAddress.second; val silent = nowhere
        val ports = mutableMapOf("a" to right, "b" to right)

        fun connect(address: String, port: Int): Any? {
            return socket.createConnection(Pair("127.0.0.1", if (port == 1) ports.getValue(address) else port), timeout = 1)
        }

        fun look(b: Int, near: List<String> = listOf(), names: List<String> = listOf("a", "b")): Any? {
            ports["b"] = b
            return look(1, "_connect" to ::connect, "_addresses" to { _: Any? -> names }, "_near" to { _: Any?, there: Any? -> there in near })["found"]
        }

        assertEqual(look(right), "outside")
        assertEqual(Pair(look(other), look(silent)), Pair("other", "partly"))
        assertEqual(look(right, near = listOf("b")), "inside")
        val bad = proxy(door_, tls = true).serverAddress.second
        ports["b"] = bad
        val tls = { s: socket.socket, host: Any?, strict: Any? -> if (s.getpeername().second == bad) SECURED(s, host, strict) else s }
        val said = look(1, "_connect" to ::connect, "_addresses" to { _: Any? -> listOf("a", "b") }, "_secured" to tls)
        assertEqual(Pair(said["found"], said["trusted"]), Pair("outside", false), "one of the two certificates")
        assertEqual(look(proxy(home).serverAddress.second), "home")
        patch(outsidecheck, "MOST_ADDRESSES", 1) {
            assertEqual(look(right), "partly", "one more was not asked")
        }
    }

    @Test fun test_somebody_else_at_the_number_of_home_s_port() {
        patch(config, "HTTP_PORT", proxy(status = 400).serverAddress.second) {  // it may lead home by a way of its own, such as https there
            val found = look(proxy(door_).serverAddress.second)
            assertEqual(Pair(found["found"], found["port"]), Pair("partly", config.HTTP_PORT))
        }
    }

    @Test fun test_a_way_that_was_still_being_looked_at() {
        val right = proxy(door_).serverAddress.second; val late = threading.Event()
        addCleanup { late.set() }

        fun connect(address: String, port: Int): Any? {
            if (port == config.HTTP_PORT) {
                late.wait(5)
            }
            return CONNECT(address, port)
        }

        patch(outsidecheck, "HTTP", 1) {
            assertEqual(look(right, "_connect" to ::connect, "LONGEST" to 2)["found"], "partly")
        }
    }

    /** An answer that drips in, over https too. */
    @Test fun test_nothing_goes_on_after_it() {
        skipUnless(shutil.which("openssl"), "needs openssl")
        val there = proxy(door_, tls = true)
        val stopped = threading.Event()
        addCleanup { stopped.set() }

        fun drip(h: Proxy) {
            suppress<OSError> {
                while (!stopped.wait(0.05)) {
                    h.wfile.write(b("HTTP/1.1 100 Continue\r\n\r\n"))
                }
            }
        }

        there.drip = ::drip
        look(there.serverAddress.second, "_secured" to SECURED, "LONGEST" to 0.5)
        val slow = { s: Any?, host: Any?, strict: Any? -> time.sleep(0.6); SECURED(s, host, strict) }
        look(there.serverAddress.second, "_secured" to slow, "LONGEST" to 0.3)
        val until = time.monotonic() + 3
        var left: List<threading.Thread>
        while (true) {
            left = threading.enumerate().filter { t -> t.name == "outside-check" }
            if (!(left.isNotEmpty() && time.monotonic() < until)) break
            time.sleep(0.02)
        }
        assertEqual(left, listOf<Any?>())
    }

    @Test fun test_near() {
        for ((here, there, near) in listOf(
            Triple("192.168.1.9", "203.0.114.7", false),
            Triple("192.168.1.9", "192.168.1.20", true),
            Triple("100.64.0.3", "100.64.0.4", true),
            Triple("2600:1::5", "2600:1::9", true),
            Triple("2600:1::5", "2600:2::9", false),
            Triple("fe80::1%en0", "fe80::2%en0", true),
        )) {
            assertEqual(NEAR(here, there), near, Pair(here, there))
        }
    }

    @Test fun test_in_settings() {
        fun ask(method: String, path: String, body: Any? = null, vararg h: Pair<String, Any?>): Pair<Int, Any?> {
            val (status, _, said) = ask(home, method, path, body, "Content_Type" to "application/json", *h)
            return Pair(status, json.loads(said))
        }

        assertIsNone(ask("GET", "/api/outside").second["check"])
        patch(outsidecheck, "HTTPS", proxy(door_).serverAddress.second) {
            val (status, said) = ask("POST", "/api/outside/check", "{}")
            assertEqual(Triple(status, said["check"]["found"], said["check"]["host"]), Triple(200, "outside", NAME))
            assertEqual(ask("POST", "/api/outside/check", "{}", "X_Forwarded_For" to "203.0.113.9").first, 403)
            outsidecheck._one.hold {
                assertEqual(ask("POST", "/api/outside/check", "{}").first, 400, "one at a time")
            }
        }
        assertEqual(ask("GET", "/api/outside").second["check"]["found"], "outside")
        ask("POST", "/api/outside/address", "{\"host\": \"new.example.com\"}")
        assertIsNone(ask("GET", "/api/outside").second["check"], "that was another name")
        ask("POST", "/api/outside/switch", "{\"on\": false}")
        assertEqual(ask("POST", "/api/outside/check", "{}").first, 400, "nobody is there")
    }
}


class NameTest : TestCase() {
    @Test fun test_a_name_that_nobody_knows_has_no_address() {
        for (fault in listOf(OSError("no such host"), UnicodeError("label too long"))) {
            patch(socket, "getaddrinfo", sideEffect = fault) {
                assertEqual(outsidecheck._addresses("nowhere.invalid"), listOf<Any?>())
                assertEqual(outsidecheck.look("nowhere.invalid")["found"], "no_name")
            }
        }
    }

    @Test fun test_each_address_once() {
        val found = listOf("192.0.2.1", "192.0.2.2", "192.0.2.1").map { a -> socket.AddrInfo(0, 0, 0, "", Pair(a, 443)) }
        patch(socket, "getaddrinfo", returnValue = found) {
            assertEqual(outsidecheck._addresses("a.invalid"), listOf("192.0.2.1", "192.0.2.2"))
        }
    }

    @Test fun test_without_https_nothing_is_checked() {
        // Python's `import ssl` can fail and the module is None then; here it is always there, so the question for it is answered with no
        val kinds = Class.forName("base.KindsKt").kotlin
        val real = original(kinds, "truthy")
        patch(kinds, "truthy", { x: Any? -> if (x === ssl) false else real(x) }) { assertRaisesRegex<outsidecheck.Busy>("no https") {
            outsidecheck.look("a.invalid")
        } }
    }

    @Test fun test_a_way_that_was_stopped_asks_nothing() {
        val way = outsidecheck._Way("a.invalid", "192.0.2.1", 443)
        way.stop()
        patch(outsidecheck, "_connect") { connect ->
            way.go()
            connect.assertNotCalled()
        }
        assertFalse(way.done)
    }

    @Test fun test_a_way_stopped_while_it_connects_sends_no_request() {
        val way = outsidecheck._Way("a.invalid", "192.0.2.1", 80)
        val closed = Mock(name = "close")
        val s = object : socket.socket() {
            override fun getsockname() = Pair("192.168.1.2", 5)

            override fun close() {
                closed()
            }

            override fun exit(error: Throwable?) = false  // as a Mock's: it closes nothing by itself
        }
        addCleanup { s.detach() }

        fun connect(address: Any?, port: Any?): Any? {
            way._stopped = true
            return s
        }

        patch(outsidecheck, "_connect", ::connect) { patch(http.client.HTTPConnection::class, "request") { request ->
            way.go()
            request.assertNotCalled()
        } }
        assertTrue(way.answered)
        closed.assertCalled()
    }
}


private val secured = original(outsidecheck, "_secured"); val NEAR = original(outsidecheck, "_near"); val CONNECT = original(outsidecheck, "_connect")
val SECURED = { s: Any?, host: Any?, strict: Any? -> secured(s, host, strict) }
