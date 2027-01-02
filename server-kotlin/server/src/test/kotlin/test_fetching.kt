/** How the services on the internet are asked (server/fetching.py): a pretend one at 127.0.0.1, and nothing leaves this computer. */
package test_fetching

import base.*
import org.junit.Test
import server.*
import testing.*

val SERVER = Path(os.environ["WAX_ROOT"]!!) / "kotlin/server/src/main/kotlin/server"


class Pretend : http.server.BaseHTTPRequestHandler() {
    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        (server as Services).asked_.add(Pair(path, headers["Authorization"]))
        wfile.write((server as Services).says.getValue(path))
    }

    override fun doPUT() = doGET(); override fun doPOST() = doGET()
}


class Services(address: Pair<String, Int>, handler: () -> http.server.BaseRequestHandler) : http.server.ThreadingHTTPServer(address, handler) {
    val asked_ = sharedList<Pair<String, String?>>(); val says = sharedMap<String, ByteArray>()
}


fun leadsTo(where: String): ByteArray {
    return "HTTP/1.0 302 Found\r\nLocation: $where\r\n\r\n".encode()
}


class FetchingTest : TestCase() {
    lateinit var server: Services
    lateinit var base: String
    override fun setUp() {
        server = Services(Pair("127.0.0.1", 0), ::Pretend)
        server.says["/there"] = b("HTTP/1.0 200 OK\r\n\r\n{}")
        threading.Thread(target = { server.serveForever(0.02) }, daemon = true).start()
        addCleanup { server.serverClose() }
        addCleanup { server.shutdown() }
        base = "http://127.0.0.1:${s(server.serverPort)}"
    }

    fun ask(says: ByteArray, most: Long = fetching.MOST, hosts: List<String>? = null, follow: Boolean = true, to: IO? = null): Triple<Int, http.client.HTTPMessage, ByteArray> {
        server.says["/"] = says
        server.asked_.clear()
        return fetching.ask(urllib.request.Request("$base/"), timeout = 5.0, most = most, hosts = hosts, follow = follow, to = to)
    }

    fun asked(): List<String> {
        return server.asked_.map { (path, _) -> path }
    }

    @Test fun test_where_it_leads_is_looked_at_before_it_is_asked() {
        for (where in listOf("$base/there", "http://example.com/", "https://example.com/", "//192.168.1.1/", "https://archive.org.example.com/")) {
            subTest("where" to where) { assertRaises<fetching.Broken> {
                ask(leadsTo(where), hosts = listOf("archive.org", "127.0.0.1"))
            } }
            assertEqual(asked(), listOf("/"))
        }
    }

    @Test fun test_a_good_step_is_taken() {
        val steps = fetching._Steps(listOf("archive.org"), true)
        val fp = urllib.response.addinfourl(io.BytesIO(), mapOf<String, String>(), "")
        val step = steps.redirectRequest(urllib.request.Request("https://archive.org/a"), fp, 302, "", fp.headers, "https://ia1.us.archive.org/b")
        assertEqual(step!!.fullUrl, "https://ia1.us.archive.org/b")
    }

    @Test fun test_with_a_token_it_follows_nowhere() {
        val e = assertRaises<urllib.error.HTTPError> {
            ask(leadsTo("$base/there"), follow = false)
        }
        assertEqual(Pair(e.code, asked()), Pair(302, listOf("/")))
        server.says["/"] = leadsTo("$base/there")
        server.asked_.clear()
        assertEqual(gdrive._request("GET", "$base/", headers = dictOf("Authorization" to "Bearer x")).first, 302)
        assertEqual(server.asked_, listOf(Pair("/", "Bearer x")))
    }

    @Test fun test_certificates_are_asked_for_and_read_once() {
        val context = fetching._tls()
        assertTrue(context.checkHostname)
        assertEqual(context.verifyMode, ssl.CERT_REQUIRED)
        assertIs(fetching._tls(), fetching._tls())
        patch(fetching, "ssl", null) {  // a Python without it still asks the pretend one
            assertEqual(ask(b("HTTP/1.0 200 OK\r\n\r\n{}")).third, b("{}"))
        }
    }

    @Test fun test_only_https() {
        for (url in listOf("http://example.com/", "file:///etc/hosts", "ftp://example.com/", "https:///x", "http://127.0.0.1.example.com/")) {
            subTest("url" to url) { patch(fetching, "_open", sideEffect = AssertionError("asked")) { assertRaises<fetching.Broken> {
                fetching.ask(urllib.request.Request(url))
            } } }
        }
    }

    @Test fun test_an_answer_has_an_end() {
        val head = b("HTTP/1.0 200 OK\r\n\r\n")
        assertEqual(ask(head + b("x".repeat(100)), most = 100).third, b("x".repeat(100)))
        assertRaises<fetching.TooLong> {
            ask(head + b("x".repeat(101)), most = 100)
        }
        server.says["/"] = head + b("x".repeat(int(fetching.MOST + 1)))
        assertRaisesRegex<gdrive.DriveError>("more than it should") {
            gdrive._request("GET", "$base/")
        }
    }

    @Test fun test_an_answer_goes_into_a_file() {
        val head = b("HTTP/1.0 200 OK\r\nContent-Length: 700000\r\n\r\n")
        val out = io.BytesIO()
        assertEqual(ask(head + b("x".repeat(700_000)), to = out).third, b(""))
        assertEqual(out.getvalue(), b("x".repeat(700_000)))
        assertRaises<fetching.TooLong> {
            ask(head + b("x".repeat(700_000)), most = 699_999, to = io.BytesIO())
        }
        assertRaises<fetching.Broken> {
            ask(head + b("x".repeat(600_000)), to = io.BytesIO())
        }
    }

    @Test fun test_what_goes_wrong_is_an_oserror() {
        for (says in listOf(b("what?\r\n\r\n"), b("HTTP/1.0 200 OK\r\nContent-Length: 900\r\n\r\n{"))) {
            subTest("says" to says) { assertRaises<OSError> {
                ask(says)
            } }
        }
        assertRaises<ValueError> {
            fetching.parsed(b("[".repeat(100_000)))
        }
        patch(json, "loads", sideEffect = RecursionError()) { assertRaises<ValueError> {  // how many it takes depends on the Python
            fetching.parsed(b("[]"))
        } }
    }

    @Test fun test_an_answer_that_says_no_brings_its_words_and_is_closed() {
        val e = assertRaises<urllib.error.HTTPError> {
            ask(b("HTTP/1.0 400 No\r\n\r\n") + json.dumps(dictOf("error" to "x")).encode())
        }
        assertEqual(e.body, b("{\"error\": \"x\"}"))
        assertTrue(e.closed)
    }

    /** The pretend one is taken for the shop: its answer leads to an address at home, which nobody asks. */
    @Test fun test_a_cover_from_a_host_that_leads_home() {
        val real = original(fetching, "_open")
        server.says["/"] = leadsTo("$base/there")

        fun opened(req: Any?, timeout: Any?, hosts: Any?, follow: Any?): Any? {
            return real(urllib.request.Request("$base/"), timeout, hosts, follow)
        }

        patch(fetching, "_open", ::opened) {
            assertRaises<covers.CoverError> {
                covers.fetchImage("https://example.com/a.jpg")
            }
            assertEqual(asked(), listOf<Any?>())
            assertRaises<covers.CoverError> {
                covers.fetchImage("https://coverartarchive.org/a.jpg")
            }
        }
        assertEqual(asked(), listOf("/"))
    }

    @Test fun test_the_services_of_the_library() {
        for (url in listOf(metadata.MB, "https://www.wikidata.org/x", "https://fr.wikipedia.org/x", "https://itunes.apple.com/x", "https://api.deezer.com/x")) {
            assertTrue(fetching.allowed(url, metadata.HOSTS), url)
        }
    }

    /** urlopen follows wherever it is led: only what asks a device at home, or has a check of its own, may have it. */
    @Test fun test_nobody_goes_another_way() {
        val found = SERVER.rglob("*.kt").filter { f -> "urlopen(" in f.readText() || "buildOpener(" in f.readText() }.map { f -> f.name }.toMutableSet()
        assertEqual(found, mutableSetOf("fetching.kt", "otherserver.kt", "device.kt"))
    }
}
