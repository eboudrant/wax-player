/** The one way out to an address that somebody typed or a feed named (server/outward.py), against a pretend internet on this machine. */
package test_outward

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.outward.EPISODE
import server.outward.FEED
import server.outward.PAGE
import server.outward.Refused
import testing.*

val PUBLIC = "93.184.216.34"
val SERVER = Path(__file__).parent.parent / "kotlin/server/src/main/kotlin/server"  // the server's code, here in Kotlin
val DIAL = original(outward, "_dial"); val CONNECT = original(outward, "_connect"); val OURSELVES = original(outward, "_isOurselves")


class Pretend : http.server.BaseHTTPRequestHandler() {
    override val protocolVersion get() = "HTTP/1.1"
    val pretended get() = server as Quiet

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        pretended.asked_.add(Triple(headers["Host"], path, dictOf(*headers.items().toTypedArray())))
        pretended.answers.getValue(path.split("?")[0])(this)
    }

    /** Not in Python: what is given to an address of ours. */
    override fun doPOST() {
        rfile.read(int(headers["Content-Length"] ?: "0"))
        doGET()
    }

    fun say(status: Int = 200, body: ByteArray = b(""), length: Int? = null, vararg headers: Pair<String, Any?>) {
        sendResponse(status)
        for ((k, v) in headers) {
            sendHeader(k.replace("_", "-"), v as String)
        }
        sendHeader("Content-Length", str(if (length == null) len(body) else length))
        endHeaders()
        wfile.write(body)
    }

    /** As Python's `h.say(status, body=..., length=..., ETag=...)`: those two by their names among the headers. */
    fun say(status: Int, vararg how: Pair<String, Any?>) {
        val said = how.toMap()
        say(status, said["body"] as ByteArray? ?: b(""), said["length"] as Int?, *how.filter { (k, _) -> k != "body" && k != "length" }.toTypedArray())
    }

    fun say(status: Int, body: ByteArray, vararg headers: Pair<String, Any?>) = say(status, body, null, *headers)

    fun say(vararg how: Pair<String, Any?>) = say(200, *how)
}


class Quiet(address: Pair<String, Int>, handler: () -> http.server.BaseRequestHandler) : http.server.ThreadingHTTPServer(address, handler) {
    override val daemonThreads get() = true
    @Volatile var asked_ = sharedList<Triple<String?, String, Dict>>()  // `asked`, a name that is taken here
    @Volatile var answers = sharedMap<String, (Pretend) -> Any?>()

    override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {
        // a test hung up
    }
}


/** A pretend one, for server/outward.py: names, a certificate, and a server that says what a test has it say. */
open class Internet : TestCase(), Online {
    override val net = Net()

    companion object {
        @BeforeClass @JvmStatic fun setUpClass() = Net.setUpClass()

        @AfterClass @JvmStatic fun tearDownClass() = Net.tearDownClass()
    }

    override fun setUp() {
        super.setUp()
        net.setUp(this)
    }
}


/** What a test of [Internet] has: for those too that have another parent beside it, as Java allows one (test_podcastrelay.Publisher). */
interface Online {
    val net: Net
    val server: Quiet get() = Net.server
    val trusts: ssl.SSLContext get() = Net.trusts
    val trustsFile: String get() = Net.trustsFile
    val names: MutableMap<String, MutableList<Any?>> get() = net.names
    val dial: (String, Double) -> socket.socket get() = net.dial
    val lookedUp: SharedList<String> get() = net.lookedUp
    val dialled: SharedList<String> get() = net.dialled
    val lines: SharedList<socket.socket> get() = net.lines
}


class Net {
    lateinit var names: MutableMap<String, MutableList<Any?>>
    lateinit var dial: (String, Double) -> socket.socket
    lateinit var lookedUp: SharedList<String>
    lateinit var dialled: SharedList<String>
    lateinit var lines: SharedList<socket.socket>

    companion object {
        lateinit var dir: tempfile.TemporaryDirectory
        lateinit var trustsFile: String
        lateinit var trusts: ssl.SSLContext
        lateinit var server: Quiet
        fun setUpClass() {
            org.junit.Assume.assumeTrue("needs openssl", shutil.which("openssl") != null)
            dir = tempfile.TemporaryDirectory()
            val (key, cert, names) = listOf("key.pem", "cert.pem", "names.cnf").map { n -> str(Path(dir.name, n)) }
            Path(names).writeText(
                "[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=pretend\n[ext]\nsubjectAltName=DNS:pod.example,DNS:files.example\n",
            )
            val made = mutableListOf("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-config", names, "-keyout", key, "-out", cert)
            subprocess.run(made, check = true, captureOutput = true)
            trustsFile = cert
            trusts = ssl.createDefaultContext(cafile = cert)
            trusts.sslsocketClass = outward::_Timed
            server = Quiet(Pair("127.0.0.1", 0), ::Pretend)
            val shows = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            shows.loadCertChain(cert, key)
            server.socket_ = shows.wrapSocket(server.socket_, serverSide = true, doHandshakeOnConnect = false)
            threading.Thread(target = { server.serveForever() }, daemon = true).start()
        }

        fun tearDownClass() {
            server.shutdown()
            server.serverClose()
            dir.cleanup()
        }
    }

    fun setUp(test: TestCase) {
        server.asked_ = sharedList(); server.answers = sharedMap()
        names = mutableMapOf("pod.example" to mutableListOf(PUBLIC), "files.example" to mutableListOf("93.184.216.35"), "other.example" to mutableListOf(PUBLIC))
        lookedUp = sharedList(); dialled = sharedList(); lines = sharedList()

        fun lookUp(host: String): List<String> {
            lookedUp.add(host)
            val got = names[host] ?: mutableListOf()
            return (if (got.isNotEmpty() && got[0] is List<*>) got.removeAt(0) else got) as List<String>
        }

        fun dial(ip: String, seconds: Double): socket.socket {
            dialled.add(ip)
            return socket.createConnection(server.serverAddress, timeout = seconds)
        }

        fun connect(host: String, until: Double): Any? {
            lines.add(CONNECT(host, until) as socket.socket)
            return lines.last()
        }

        this.dial = ::dial
        test.addCleanup {
            // a thread that still reads closes its line a moment later; one that is never closed stays open
            val end = time.monotonic() + 2
            while (lines.any { x -> x.fileno() != -1 } && time.monotonic() < end) time.sleep(0.01)
            test.assertEqual(lines.map { x -> x.fileno() }, listOf(-1) * len(lines), "a line stayed open")
        }
        for ((name, put) in listOf<Pair<String, Any>>(Pair("_connect", ::connect), Pair("_lookUp", ::lookUp), Pair("_dial", ::dial), Pair("_isOurselves", { _: socket.socket -> false }), Pair("_tls", { trusts }))) {
            val p = patcher(outward, name, put)
            p.start()
            test.addCleanup { p.stop() }
        }
    }
}


open class Fetching : Internet() {
    open fun refused(address: String, why: String, kind: outward.Kind = FEED, headers: Map<String, String?>? = null): Refused {
        val e = assertRaises<Refused> {
            outward.fetch(address, kind, headers)
        }
        assertEqual(e.why, why, if (len(address) < 200) address else "")
        for (said in listOf(str(e), repr(e), "".join(traceback.formatException(e)))) {
            assertNotIn("example", said)
        }
        return e
    }

    open fun answers(path: String, status: Int, vararg how: Pair<String, Any?>) {
        server.answers[path] = { h -> h.say(status, *how) }
    }

    fun answers(path: String, vararg how: Pair<String, Any?>) = answers(path, 200, *how)

    // ── where it goes ──

    @Test fun test_a_feed() {
        answers("/feed", "body" to b("<rss/>"), "ETag" to "\"1\"")
        val (status, headers, body) = outward.fetch("https://pod.example/feed?key=1#there", FEED, mapOf("If-None-Match" to "\"0\""))
        assertEqual(Triple(status, headers["ETag"], body), Triple(200, "\"1\"", b("<rss/>")))
        val (host, path, sent) = server.asked_[0]
        assertEqual(Triple(host, path, dialled), Triple("pod.example", "/feed?key=1", listOf(PUBLIC)))
        assertEqual(sent.toMutableSet(), mutableSetOf("Host", "User-Agent", "Accept-Encoding", "If-None-Match"))  // nothing else of ours
    }

    @Test fun test_addresses_that_are_none() {
        for (address in listOf(
            "",
            "pod.example/feed",
            "ftp://pod.example/",
            "file:///etc/passwd",
            "https://me:word@pod.example/",
            "https://pod.example@files.example/",
            "https://pod.example:8780/",
            "https://pod.example:80/",
            "https://pod.example:99999/",
            """https://pod.example\@files.example/""",
            "https://pod.example/a b",
            "https://pod.example/\r\nX: 1",
            "https://pod.example/\t",
            "https://pod.example/\ud800x",
            "https://pod.example/?\ud800x",
            "https://\ud800.example/",
            "https://nas/",
            "https://localhost/",
            "https://pod..example/",
            "https://[::1]/",
            "https://[::ffff:10.0.0.1]/",
            "https://[fd00::1]/",
            "https://127.0.0.1/",
            "https://127.1/",
            "https://2130706433/",
            "https://0x7f000001/",
            "https://0x7f.1/",
            "https://0177.0.0.1/",
            "https://93.184.216.34/",
            "https://127。0。0。1/",
            "https://pod.example/" + "a".repeat(2000),
        )) {
            refused(address, "address")
        }
        assertEqual(Pair(lookedUp, dialled), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_an_address_at_home_is_never_called() {
        for (ip in listOf(
            "127.0.0.1",
            "0.0.0.0",
            "10.0.0.8",
            "172.16.3.4",
            "192.168.1.1",
            "169.254.169.254",
            "100.64.0.9",
            "224.0.0.251",
            "255.255.255.255",
            "240.0.0.1",
            "::1",
        )) {
            names["pod.example"] = mutableListOf(ip)
            refused("https://pod.example/feed", "nothing")
            names["pod.example"] = mutableListOf(PUBLIC, ip)  // one good, one at home
            refused("https://pod.example/feed", "nothing")
        }
        refused("https://nobody.example/", "nothing")  // the same words
        assertEqual(dialled, listOf<Any?>())
    }

    @Test fun test_only_ipv4_is_looked_up() {
        patchStopall()
        val asked = patch(socket, "getaddrinfo", returnValue = listOf(socket.AddrInfo(2, 1, 6, "", Pair(PUBLIC, 443)))) { asked ->
            assertEqual(outward._lookUp("pod.example"), listOf(PUBLIC))
            asked
        }
        assertEqual(asked.callArgs.args, listOf("pod.example", 443, socket.AF_INET, socket.SOCK_STREAM))
    }

    @Test fun test_a_name_that_answers_otherwise_the_second_time() {
        names["pod.example"] = mutableListOf(listOf(PUBLIC), listOf("192.168.1.1"))
        answers("/feed", "body" to b("x"))
        outward.fetch("https://pod.example/feed", FEED)
        assertEqual(Pair(lookedUp, dialled), Pair(listOf("pod.example"), listOf(PUBLIC)))  // looked up once, and that one is called
        refused("https://pod.example/feed", "nothing")
    }

    @Test fun test_the_other_side_has_to_be_who_the_name_says() {
        answers("/feed", "body" to b("x"))
        refused("https://other.example/feed", "nothing")
        assertEqual(server.asked_, listOf<Any?>())
    }

    @Test fun test_http_is_asked_by_https() {
        answers("/feed", "body" to b("x"))
        assertEqual(outward.fetch("http://pod.example/feed", FEED).third, b("x"))
        assertEqual(outward.fetch("http://pod.example:80/feed", FEED).third, b("x"))
    }

    @Test open fun test_not_to_ourselves() {
        patch(signin, "host", { "pod.example" }) {
            refused("https://POD.example./feed", "nothing")
        }
        assertEqual(lookedUp, listOf<Any?>())
        patchStopall()
        with_(socket.createServer(Pair("127.0.0.1", 0))) { there -> with_(socket.createConnection(there.getsockname())) { sock ->
            assertTrue(outward._isOurselves(sock))
        } }
        patchMultiple(outward, "_lookUp" to { _: String -> listOf(PUBLIC) }, "_dial" to dial, "_tls" to { trusts }) { patch(signin, "host", { "" }) {
            refused("https://pod.example/feed", "nothing")
        } }
    }

    @Test fun test_the_line_goes_to_443_and_none_is_opened_unseen() {
        val made = patch(socket, "createConnection", returnValue = socket.socket()) { made ->
            DIAL(PUBLIC, 5)
            made
        }
        assertEqual(made.callArgs.args.cut(0, 1), listOf(Pair(PUBLIC, 443)))  // and the time, which Python gives by its name
        assertRaises<http.client.NotConnected> {
            outward._Connection("pod.example").request("GET", "/")
        }
        assertRaises<Refused> {
            outward._Connection("pod.example").connect()
        }
    }

    @Test open fun test_a_line_to_ourselves_is_closed() {
        val made = mutableListOf<socket.socket>()
        patch(outward, "_dial", { ip: String, seconds: Double -> made.add(dial(ip, seconds)); made.last() }) { patch(outward, "_isOurselves", { _: socket.socket -> true }) {
            refused("https://pod.example/feed", "nothing")
        } }
        assertEqual(made.map { s -> s.fileno() }, listOf(-1))
    }

    @Test open fun test_a_greeting_that_never_ends() {
        with_(socket.createServer(Pair("127.0.0.1", 0))) { silent -> patch(outward, "_dial", { _: String, s: Double -> socket.createConnection(silent.getsockname(), s) }) {
            val began = time.monotonic()
            refused("https://pod.example/feed", "slow", FEED.copy(seconds = 0.4))
            assertLess(time.monotonic() - began, 3)
        } }
    }

    @Test fun test_accents_in_an_address() {
        answers("/%C3%A9t%C3%A9", "body" to b("x"))
        assertEqual(outward.fetch("https://pod.example/été", FEED).third, b("x"))
        names["xn--t-9fab.example"] = mutableListOf("10.0.0.1")
        refused("https://été.example/", "nothing")
        assertEqual(lookedUp.last(), "xn--t-9fab.example")
    }

    // ── redirects ──

    @Test fun test_a_redirect_to_another_name() {
        answers("/feed", 302, "Location" to "//files.example/new")
        answers("/new", 307, "Location" to "last?a=1")
        answers("/last", "body" to b("x"))
        assertEqual(outward.fetch("https://pod.example/feed", FEED).third, b("x"))
        assertEqual(server.asked_.map { a -> a.cut(0, 2) }, listOf(Pair("pod.example", "/feed"), Pair("files.example", "/new"), Pair("files.example", "/last?a=1")))
    }

    @Test fun test_each_redirect_is_looked_at_anew() {
        names["home.example"] = mutableListOf("192.168.1.1")
        for ((to, why) in listOf(
            Pair("https://home.example/", "nothing"),
            Pair("https://192.168.1.1/", "address"),
            Pair("https://[::1]/", "address"),
            Pair("https://pod.example:8780/", "address"),
            Pair("file:///etc/passwd", "address"),
            Pair("https://pod.example/a b", "address"),
            Pair("", "answer"),
            Pair("/feed", "answer"),  // round and round
        )) {
            answers("/feed", 301, "Location" to to)
            server.asked_.clear()
            refused("https://pod.example/feed", why)
        }
        assertEqual(len(server.asked_), outward.REDIRECTS + 1)
        assertEqual(dialled.toMutableSet(), mutableSetOf(PUBLIC))
    }

    @Test fun test_a_redirect_to_http_goes_by_https() {
        answers("/feed", 301, "Location" to "http://files.example/new")
        answers("/new", "body" to b("x"))
        assertEqual(outward.fetch("https://pod.example/feed", FEED).third, b("x"))
    }

    // ── what comes back ──

    @Test fun test_answers_that_are_none() {
        for ((status, why) in listOf(Pair(404, "gone"), Pair(410, "gone"), Pair(403, "answer"), Pair(500, "answer"), Pair(204, "answer"))) {
            answers("/feed", status, "body" to (if (status == 204) b("") else b("their words")))
            refused("https://pod.example/feed", why)
        }
    }

    @Test fun test_nothing_new() {
        for ((status, more) in listOf(Pair(304, dictOf()), Pair(304, dictOf("Content_Encoding" to "gzip")), Pair(304, dictOf("Transfer_Encoding" to "chunked")), Pair(416, dictOf("Content_Encoding" to "gzip")))) {
            answers("/feed", status, *more.pairs)
            val quick = FEED.copy(seconds = 2.0)
            val (got, _, body) = outward.fetch("https://pod.example/feed", quick, mapOf("If-None-Match" to "\"1\"", "If-Modified-Since" to null))
            assertEqual(Pair(got, body), Pair(status, b("")))
            assertNotIn("If-Modified-Since", server.asked_.last()[2])
        }
    }

    @Test fun test_packed() {
        answers("/feed", "body" to gzip.compress(b("<rss/>".repeat(50_000))), "Content_Encoding" to "gzip")
        assertEqual(outward.fetch("https://pod.example/feed", FEED).third, b("<rss/>".repeat(50_000)))
        refused("https://pod.example/feed", "answer", EPISODE)
        for (body in listOf(gzip.compress(b("a")) + b("more"), b("no gzip"))) {
            answers("/feed", "body" to body, "Content_Encoding" to "gzip")
            refused("https://pod.example/feed", "answer")
        }
        answers("/feed", "body" to gzip.compress(b("abc".repeat(1000))).cut(0, -9), "Content_Encoding" to "gzip")
        refused("https://pod.example/feed", "broken")
        answers("/feed", "body" to b("x"), "Content_Encoding" to "br")
        refused("https://pod.example/feed", "answer")
    }

    @Test fun test_packed_and_empty_or_with_more_behind_it() {
        answers("/feed", "body" to b(""), "Content_Encoding" to "gzip")
        assertEqual(outward.fetch("https://pod.example/feed", FEED).third, b(""))
        val one = gzip.compress(b("one")); val two = gzip.compress(b("two"))

        fun apart(length: Int): (Pretend) -> Any? {
            fun answer(h: Pretend) {
                h.say("body" to one, "length" to length, "Content_Encoding" to "gzip")
                time.sleep(0.2)
                h.wfile.write(two)
                h.closeConnection = true
            }

            return ::answer
        }

        server.answers["/feed"] = apart(len(one + two))  // they come one after the other
        refused("https://pod.example/feed", "answer")
        answers("/feed", "body" to one + two, "Content_Encoding" to "gzip")  // or together
        refused("https://pod.example/feed", "answer")

        fun short(h: Pretend) {
            h.say("body" to one, "length" to len(one) + 9, "Content_Encoding" to "gzip")
            h.closeConnection = true
        }

        server.answers["/feed"] = ::short
        refused("https://pod.example/feed", "broken")
    }

    @Test fun test_what_comes_packed_is_counted_too() {
        fun endlessName(h: Pretend) {  // the head of a gzip file names it, as long as it likes
            h.sendResponse(200)
            h.sendHeader("Content-Encoding", "gzip")
            h.sendHeader("Connection", "close")
            h.endHeaders()
            h.wfile.write(b("\u001f\u008b\u0008\u0008") + ByteArray(6))
            while (true) {
                h.wfile.write(b("a".repeat(100_000)))
            }
        }

        server.answers["/feed"] = ::endlessName
        refused("https://pod.example/feed", "big", PAGE)
    }

    @Test fun test_too_large() {
        answers("/said", "body" to b(""), "length" to (PAGE.most + 1).toInt())
        answers("/packed", "body" to gzip.compress(ByteArray(200_000_000), 9), "Content_Encoding" to "gzip")  // 200 KB that become 200 MB
        for (path in listOf("/said", "/packed")) {
            refused("https://pod.example$path", "big", PAGE)
        }

        fun onAndOn(h: Pretend) {
            h.sendResponse(200)
            h.sendHeader("Connection", "close")
            h.endHeaders()
            while (true) {
                h.wfile.write(ByteArray(100_000))
            }
        }

        server.answers["/endless"] = ::onAndOn
        refused("https://pod.example/endless", "big", PAGE)
    }

    @Test fun test_it_breaks_off() {
        fun short(h: Pretend) {
            h.say(body = b("half"), length = 100)
            h.closeConnection = true
        }

        server.answers["/feed"] = ::short
        refused("https://pod.example/feed", "broken")
    }

    @Test fun test_a_byte_now_and_then() {
        fun drip(before: Any?): Any? {
            fun answer(h: Pretend) {
                h.wfile.write(b("HTTP/1.1 200 OK\u000d\u000aX: "))
                if (!truthy(before)) {
                    h.wfile.write(b("1\u000d\u000a\u000d\u000a"))
                }
                for (_ in 0 until 100) {
                    h.wfile.write(b("a"))
                    time.sleep(0.05)
                }
            }

            return ::answer
        }

        for (before in listOf(true, false)) {  // in the headers, in the body
            server.answers["/feed"] = drip(before)
            val began = time.monotonic()
            refused("https://pod.example/feed", "slow", FEED.copy(seconds = 0.6))
            assertLess(time.monotonic() - began, 3)
        }
    }

    @Test fun test_a_lookup_that_never_ends() {
        patch(outward, "_lookUp", { host: Any? -> time.sleep(5.0) }) {
            refused("https://pod.example/feed", "slow", FEED.copy(seconds = 0.3))
        }
    }

    @Test fun test_an_episode_may_take_long_but_not_be_silent() {
        fun slowly(h: Pretend) {
            h.say(206, b(""), 30, "Content_Range" to "bytes 5-34/40")
            for (_ in 0 until 10) {
                h.wfile.write(b("abc"))
                time.sleep(0.1)
            }
        }

        server.answers["/1.mp3"] = ::slowly
        val quick = EPISODE.copy(seconds = 0.5)
        var answer: Any? = null
        with_(outward.open("https://pod.example/1.mp3", quick, mapOf("Range" to "bytes=5-"))) { answer ->
            assertEqual(Pair(answer.status, answer.headers["Content-Range"]), Pair(206, "bytes 5-34/40"))
            assertEqual(b("").join(iter(answer::read, b(""))), b("abc".repeat(10)))
        }
        assertEqual(server.asked_[0][2]["Range"], "bytes=5-")
        server.answers["/1.mp3"] = { h -> Pair(h.say(length = 10), time.sleep(2.0)) }
        patch(outward, "SILENCE", 0.3) { with_(outward.open("https://pod.example/1.mp3", EPISODE)) { answer ->
            val e = assertRaises<Refused> {
                answer.read()
            }
            assertEqual(e.why, "slow")
        } }
    }

    @Test fun test_bytes_beside_the_episode_do_not_hold_it() {
        fun beside(h: Pretend) {  // lines after the last piece, each in time
            h.wfile.write(b("HTTP/1.1 200 OK\u000d\u000aTransfer-Encoding: chunked\u000d\u000a\u000d\u000a3\u000d\u000aabc\u000d\u000a0\u000d\u000a"))
            for (_ in 0 until 100) {
                h.wfile.write(b("X: 1\u000d\u000a"))
                time.sleep(0.05)
            }
        }

        server.answers["/1.mp3"] = ::beside
        val began = time.monotonic()
        patch(outward, "SILENCE", 0.5) {
            refused("https://pod.example/1.mp3", "slow", EPISODE)
        }
        assertLess(time.monotonic() - began, 3)
    }

    @Test fun test_so_many_at_once() {
        answers("/1.mp3", "body" to b("x"))
        val held = (0 until 4).map { _ -> outward.open("https://pod.example/1.mp3", EPISODE) }.toMutableList()
        refused("https://pod.example/1.mp3", "busy", EPISODE)
        held.removeLast().close()
        assertEqual(outward.fetch("https://pod.example/1.mp3", EPISODE).third, b("x"))
        for (a in held) {
            a.close()
            a.close()  // once is enough
        }
        for (_ in 0 until 9) {  // one that failed gives its place back
            refused("https://pod.example:1/", "address", EPISODE)
            refused("https://nobody.example/", "nothing", EPISODE)
        }
    }
}


/** All of the above once more, with the lines made by another program (lines_by): the same rules, whoever makes them. */
class ByOtherMeans : Fetching() {
    lateinit var made: SharedList<Any?>
    lateinit var makeDial: (String, Double) -> socket.socket

    override fun setUp() {
        super.setUp()
        made = sharedList()

        fun make(ip: String, name: String, seconds: Double): socket.socket {
            made.add(Pair(ip, name))
            val there = ssl.createDefaultContext(cafile = trustsFile).wrapSocket(makeDial(ip, seconds), serverHostname = name)
            there.setblocking(false)
            val (ours, theirs) = socket.socketpair()

            fun carry() {  // one thread for both ways: two on one secured line wait for each other
                with_(there) { with_(theirs) { suppress<OSError> {
                    while (true) {
                        val ready = if (there.pending() != 0) listOf(there) else select.select(listOf(there, theirs), listOf(), listOf(), 30).first
                        for (s in ready) {
                            val data: ByteArray
                            try {
                                data = s.recv(65536)
                            } catch (e: ssl.SSLWantReadError) {
                                continue
                            }
                            if (data.isEmpty()) {
                                return
                            }
                            (if (s === there) theirs else there).sendall(data)
                        }
                        if (!truthy(ready)) {
                            return
                        }
                    }
                } } }
            }

            threading.Thread(target = { carry() }, daemon = true).start()
            return ours
        }

        makeDial = dial
        by(::make)

        // `_isOurOwn` asks the system from where it would call this address. Nothing goes out, yet who runs tests so that nothing can leave this computer
        // has it refused: the system knows no difference to a word that is sent. So this one call does nothing here; `_isOurselves` is answered above.
        val real = original(socket.socket::class, "connect")

        fun connect(sock: socket.socket, address: Pair<String, Int>): Any? {
            if (sock.type == socket.SOCK_DGRAM && address in listOf(Pair(PUBLIC, 443), Pair("93.184.216.35", 443))) {
                return null
            }
            return real(sock, address)
        }

        val p = patcher(socket.socket::class, "connect", ::connect)
        p.start()
        addCleanup { p.stop() }
    }

    fun by(make: (String, String, Double) -> socket.socket) {
        val p = patcher(outward, "_make", null)
        p.start()
        addCleanup { p.stop() }
        outward.linesBy(make)
    }

    @Test fun test_there_is_only_ever_one_way() {
        assertRaises<RuntimeError> {  // once
            outward.linesBy({ _, _, _ -> socket.socket() })
        }
        patchMultiple(outward, "ssl" to null, "_make" to null) {  // none: nothing is called at all
            refused("https://pod.example/feed", "nothing")
        }
        assertEqual(Pair(made, dialled), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_to_the_address_that_was_looked_at() {
        answers("/feed", 302, "Location" to "//files.example/new")
        answers("/new", "body" to b("x"))
        assertEqual(outward.fetch("https://pod.example/feed", FEED).third, b("x"))
        assertEqual(made, listOf(Pair(PUBLIC, "pod.example"), Pair("93.184.216.35", "files.example")))
    }

    @Test override fun test_a_line_to_ourselves_is_closed() {  // none is made, as it is asked before
        patch(outward, "_isOurOwn", { _: String -> true }) {
            refused("https://pod.example/feed", "nothing")
        }
        assertEqual(made, listOf<Any?>())
    }

    @Test override fun test_not_to_ourselves() {
        patch(outward, "_isOurselves", { sock: socket.socket -> OURSELVES(sock) }) {
            assertTrue(outward._isOurOwn("127.0.0.1"))
        }
    }

    @Test override fun test_a_greeting_that_never_ends() {
        val held = mutableListOf<Any?>()

        fun silent(ip: String, name: String, seconds: Double): socket.socket {
            val (ours, theirs) = socket.socketpair()
            held.add(theirs)
            addCleanup { theirs.close() }
            return ours
        }

        by(::silent)
        refused("https://pod.example/feed", "slow", FEED.copy(seconds = 0.4))
    }

    @Test fun test_the_next_address_is_tried() {
        names["pod.example"] = mutableListOf("93.184.216.99", PUBLIC)
        answers("/feed", "body" to b("x"))
        val make = outward._make!!

        fun second(ip: String, name: String, seconds: Double): socket.socket {
            if (ip != PUBLIC) {
                throw OSError("not there")
            }
            return make(ip, name, seconds)
        }

        by(::second)
        assertEqual(outward.fetch("https://pod.example/feed", FEED).third, b("x"))
    }

    @Test fun test_a_secured_socket_is_not_taken_bare() {
        val made = trusts.wrapSocket(socket.socket(), serverHostname = "pod.example", doHandshakeOnConnect = false)
        by({ _, _, _ -> made })
        refused("https://pod.example/feed", "nothing")
        assertEqual(made.fileno(), -1)
    }

    @Test fun test_one_that_cannot_be_made() {
        fun none(ip: String, name: String, seconds: Double): socket.socket {
            throw ValueError("https://pod.example is not reached")
        }

        by(::none)
        refused("https://pod.example/feed", "nothing")
    }
}


class OnlyWay : TestCase() {
    @Test fun test_nothing_in_the_server_makes_lines_by_other_means() {
        for (f in (listOf(SERVER.parent / "main.kt") + SERVER.rglob("*.kt"))) {  // main.kt is server.py here
            val said = re.findall("""linesBy\(""", f.readText())
            assertEqual(len(said), if (f.name == "outward.kt") 1 else 0, f.name)
        }
    }

    @Test fun test_nothing_turns_a_check_off() {
        val text = (SERVER / "outward.kt").readText()
        assertIsNone(re.search("""environ|getenv|config\.|settings|check_?[hH]ostname|CERT_NONE|_create_?[uU]nverified""", text))
    }

    @Test fun test_no_second_way_for_podcasts() {
        val way = """urlopen|http\.client|urllib\.request|socket|http_?[jJ]son|subprocess|ffmpeg|ffprobe|fetch_?[iI]mage|covers\.choose"""
        assertRegex((SERVER / "metadata.kt").readText(), way)  // it would be seen
        for (f in SERVER.glob("podcast*.kt")) {
            assertNotRegex(f.readText(), way, f.name)
        }
        // the outline of an episode runs ffmpeg, on a file of ours only: tests/test_episodewave.py
        val reads = """urlopen|http\.client|urllib|socket|http_?[jJ]son|ffprobe|fetch_?[iI]mage|shell ?="""
        assertNotRegex((SERVER / "episodewave.kt").readText(), reads)
    }

    @Test fun test_a_certificate_is_asked_for() {
        val context = outward._tls()
        assertTrue(context.checkHostname)
        assertEqual(context.verifyMode, ssl.CERT_REQUIRED)
    }
}
