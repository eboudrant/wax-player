package base

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3. */
class UrllibTest {
    private val there = Pretend()

    @After fun end() = there.close()

    private fun guard(work: () -> Any?): Any? = try { work() } catch (e: ValueError) { "! ${e.message}" }

    @Test
    fun urlsplit() {
        for ((url, expected) in SPLIT) {
            val got = try {
                val p = urllib.parse.urlsplit(url)
                listOf(p.scheme, p.netloc, p.path, p.query, p.fragment, p.username, p.password, p.hostname, guard { p.port }, p.geturl())
            } catch (e: ValueError) {
                listOf("! ${e.message}")
            }
            assertEquals(url, expected, got)
        }
    }

    @Test
    fun urlparse() {
        for ((url, expected) in PARSE) assertEquals(url, expected, urllib.parse.urlparse(url).let { listOf(it.scheme, it.netloc, it.path, it.params, it.query, it.fragment) })
        assertEquals("http://h/p;q?r#s", urllib.parse.urlunparse(urllib.parse.urlparse("http://h/p;q?r#s")))
    }

    /** A query with many names, all with one `hashCode`, and it is a dict as every other. Python takes 20 ms. */
    @Test
    fun a_query_with_many_names() {
        val names = List(20_000) { n -> (14 downTo 0).joinToString("") { if (n shr it and 1 == 0) "Aa" else "BB" } }
        assertEquals(1, names.map { it.hashCode() }.toSet().size)
        val query = names.joinToString("&") { "$it=1" }
        val began = time.monotonic()
        val said = urllib.parse.parseQs(query)
        val took = time.monotonic() - began
        assertTrue("$took s", took < 1.0)
        assertEquals(names, said.keys.toList())
        assertEquals(listOf(listOf("1"), null), listOf(said[names[19_999]], said["Aa"]))
        for (many in listOf(255, 256, 257, 300)) {  // the same before and after it is kept in the other way
            val some = names.take(many)
            val twice = urllib.parse.parseQs(some.joinToString("&") { "$it=a" } + "&" + some.joinToString("&") { "$it=b" } + "&é=c")
            assertEquals(some.associateWith { listOf("a", "b") } + ("é" to listOf("c")), twice)
            assertEquals(some + "é", twice.keys.toList())
        }
    }

    @Test
    fun urljoin() {
        for ((base, url, expected) in JOIN) assertEquals("$base $url", expected, urllib.parse.urljoin(base, url))
    }

    @Test
    fun parse_qs() {
        for ((query, pairs, kept) in QUERIES) {
            assertEquals(query, pairs, repr(urllib.parse.parseQsl(query)))
            assertEquals(query, kept, repr(urllib.parse.parseQs(query, keepBlankValues = true)))
        }
        assertEquals("bad query field: 'a'", assertThrows(ValueError::class.java) { urllib.parse.parseQsl("a&b=1", strictParsing = true) }.message)
        assertThrows(ValueError::class.java) { urllib.parse.parseQsl("a=1&b=2", maxNumFields = 1) }
    }

    @Test
    fun quote_and_unquote() {
        for ((x, plain, all, plus) in QUOTED) assertEquals(listOf(plain, all, plus), listOf(urllib.parse.quote(x), urllib.parse.quote(x, safe = ""), urllib.parse.quotePlus(x)))
        for ((x, expected) in UNQUOTED) assertEquals(x, expected, urllib.parse.unquote(x))
        assertEquals("/%C3%A9%FF", urllib.parse.quote("/é".encode() + byteArrayOf(-1)))
        assertEquals("a b", urllib.parse.unquotePlus("a+b"))
        assertThrows(UnicodeError::class.java) { urllib.parse.quote("\ud800") }
    }

    @Test
    fun urlencode() {
        assertEquals("a=1&b=x+y%26&c=None&d=True&e=1.0&f=%C3%A9", urllib.parse.urlencode(mapOf("a" to 1, "b" to "x y&", "c" to null, "d" to true, "e" to 1.0, "f" to "é")))
        assertEquals("a=1&a=2", urllib.parse.urlencode(listOf("a" to 1, "a" to 2)))
        assertEquals("a=%5B1%2C+2%5D", urllib.parse.urlencode(mapOf("a" to listOf(1, 2))))
        assertEquals("a=1&a=2", urllib.parse.urlencode(mapOf("a" to listOf(1, 2)), doseq = true))
        assertEquals("a=/b", urllib.parse.urlencode(mapOf("a" to "/b"), safe = "/"))
        assertEquals("", urllib.parse.urlencode(emptyMap<String, Any>()))
    }

    // ── asking ──

    private fun sent(path: String, data: Any? = null, headers: Map<String, Any?> = emptyMap(), method: String? = null): String {
        with_(urllib.request.urlopen(urllib.request.Request(there.url + path, data, headers, method = method), timeout = 5)) { assertEquals(200, it.status) }
        return there.asked.last()
    }

    @Test
    fun what_goes_out() {
        val more = "User-Agent: Python-urllib/3.14\r\nConnection: close\r\n\r\n"
        assertEquals("GET /b HTTP/1.1\r\nAccept-Encoding: identity\r\nHost: PORT\r\n$more", sent("/b"))
        assertEquals("POST /b HTTP/1.1\r\nAccept-Encoding: identity\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 3\r\nHost: PORT\r\n${more}a=b", sent("/b", "a=b".encode()))
        assertEquals(
            "POST /b HTTP/1.1\r\nAccept-Encoding: identity\r\nContent-Length: 2\r\nHost: PORT\r\nContent-Type: application/json\r\nSoapaction: \"x\"\r\nUser-Agent: me\r\nConnection: close\r\n\r\n{}",
            sent("/b", "{}".encode(), mapOf("Content-Type" to "application/json", "SOAPACTION" to "\"x\"", "user-agent" to "me")),
        )
        assertEquals("HEAD / HTTP/1.1\r\nAccept-Encoding: identity\r\nHost: PORT\r\n$more", sent("", method = "HEAD"))
        assertEquals("GET /b?q=1 HTTP/1.1\r\nAccept-Encoding: identity\r\nUser-Agent: Python-urllib/3.14\r\nHost: other\r\nConnection: close\r\n\r\n", sent("/b?q=1#f", headers = mapOf("Host" to "other")))
    }

    @Test
    fun an_answer_that_says_no() {
        there.says("HTTP/1.1 404 Not Found\r\nX-A: 1\r\nContent-Length: 2\r\n\r\nno")
        val e = assertThrows(urllib.error.HTTPError::class.java) { urllib.request.urlopen(there.url + "/x", timeout = 5) }
        assertEquals("HTTP Error 404: Not Found", s(e))
        assertEquals(listOf(404, "1", "no", there.url + "/x", "Not Found"), listOf(e.code, e.headers["x-a"], e.read().decode(), e.url, e.reason))
        assertTrue("an OSError, as all of its kind", (e as Any) is urllib.error.URLError && (e as Any) is OSError)
        assertEquals("", urllib.error.HTTPError("u", 500, "x", null, null).read().decode())
        assertEquals("2", urllib.error.HTTPError("u", 429, "x", mapOf("Retry-After" to "2"), null).headers["retry-after"])
        assertEquals("a place for its words", listOf("", "no"), e.body.decode().let { before -> e.body = "no".encode(); listOf(before, e.body.decode()) })
    }

    @Test
    fun nobody_is_there() {
        val port = there.port
        there.close()
        val e = assertThrows(urllib.error.URLError::class.java) { urllib.request.urlopen("http://127.0.0.1:$port/", timeout = 5) }
        assertTrue(e.reason is ConnectionRefusedError)
        assertEquals("<urlopen error [Errno ${errno.ECONNREFUSED}] Connection refused>", s(e))
        assertEquals("<urlopen error unknown url type: ftp>", s(assertThrows(urllib.error.URLError::class.java) { urllib.request.urlopen("ftp://x/") }))
        assertEquals("unknown url type: 'x/y'", assertThrows(ValueError::class.java) { urllib.request.urlopen("x/y") }.message)
        assertEquals("<urlopen error no host given>", s(assertThrows(urllib.error.URLError::class.java) { urllib.request.urlopen("http:///x") }))
    }

    @Test
    fun who_left_without_a_word_and_who_says_nothing() {
        there.says("")
        val left = assertThrows(ConnectionResetError::class.java) { urllib.request.urlopen(there.url, timeout = 5) }
        assertTrue("both, as in Python", left is http.client.HTTPException)
        assertEquals("Remote end closed connection without response", s(left))
        there.waits = true
        assertEquals("timed out", assertThrows(TimeoutError::class.java) { urllib.request.urlopen(there.url, timeout = 0.2) }.message)
    }

    @Test
    fun it_goes_where_it_is_sent() {
        there.says("HTTP/1.1 302 Found\r\nLocation: /new?a=b c#d\r\nContent-Length: 2\r\n\r\nxx", "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")
        val req = urllib.request.Request(there.url + "/old", "a=b".encode(), mapOf("X" to 1, "Content-Type" to "t"))
        req.addUnredirectedHeader("Authorization", "secret")
        val r = urllib.request.urlopen(req, timeout = 5)
        assertEquals(listOf("ok", "${there.url}/new?a=b%20c#d"), listOf(r.read().decode(), r.geturl()))
        assertTrue("Authorization: secret" in there.asked[0])
        assertEquals("GET /new?a=b%20c HTTP/1.1\r\nAccept-Encoding: identity\r\nHost: PORT\r\nUser-Agent: Python-urllib/3.14\r\nX: 1\r\nConnection: close\r\n\r\n", there.asked[1])
    }

    @Test
    fun where_it_does_not_go() {
        fun refused(answer: String, method: String? = null): String {
            there.says(answer)
            return s(assertThrows(urllib.error.HTTPError::class.java) { urllib.request.urlopen(urllib.request.Request(there.url, method = method), timeout = 5) })
        }
        assertEquals("HTTP Error 302: F - Redirection to url 'file:///etc/passwd' is not allowed", refused("HTTP/1.1 302 F\r\nLocation: file:///etc/passwd\r\n\r\n"))
        assertEquals("HTTP Error 302: F", refused("HTTP/1.1 302 F\r\n\r\n"))
        assertEquals("HTTP Error 307: F", refused("HTTP/1.1 307 F\r\nLocation: /\r\n\r\n", "POST"))
        assertEquals("HTTP Error 304: F", refused("HTTP/1.1 304 F\r\nLocation: /\r\n\r\n"))
        there.always = "HTTP/1.1 302 F\r\nLocation: /\r\nContent-Length: 0\r\n\r\n"
        assertTrue(s(assertThrows(urllib.error.HTTPError::class.java) { urllib.request.urlopen(there.url, timeout = 5) }).startsWith("HTTP Error 302: The HTTP server returned a redirect error that would lead to an infinite loop."))
    }

    private class NoRedirect : urllib.request.HTTPRedirectHandler() {
        override fun redirectRequest(req: urllib.request.Request, fp: http.client.HTTPResponse, code: Int, msg: String, headers: http.client.HTTPMessage, newurl: String) = null
    }

    @Test
    fun an_opener_that_stays_where_it_is() {
        for (opener in listOf(urllib.request.buildOpener(::NoRedirect), urllib.request.buildOpener(urllib.request.ProxyHandler(emptyMap()), NoRedirect()))) {
            there.says("HTTP/1.1 302 Found\r\nLocation: /new\r\nContent-Length: 2\r\n\r\nxx")
            val e = assertThrows(urllib.error.HTTPError::class.java) { opener.open(there.url, timeout = 5) }
            assertEquals(listOf(302, "/new", "xx"), listOf(e.code, e.headers["Location"], e.read().decode()))
        }
        assertEquals(2, there.asked.size)
    }

    @Test
    fun by_a_proxy() {
        val proxy = urllib.request.ProxyHandler(mapOf("http" to "http://us%65r:p%40@127.0.0.1:${there.port}/", "https" to "127.0.0.1:${there.port}"))
        urllib.request.buildOpener(proxy).open("http://pod.example/x?y", timeout = 5).close()
        assertEquals(
            "GET http://pod.example/x?y HTTP/1.1\r\nAccept-Encoding: identity\r\nHost: pod.example\r\nUser-Agent: Python-urllib/3.14\r\nProxy-Authorization: Basic dXNlcjpwQA==\r\nConnection: close\r\n\r\n",
            there.asked[0],
        )
        there.says("HTTP/1.1 403 No\r\n\r\n")
        assertEquals("<urlopen error Tunnel connection failed: 403 No>", s(assertThrows(urllib.error.URLError::class.java) { urllib.request.buildOpener(proxy).open("https://pod.example/x", timeout = 5) }))
        assertEquals("CONNECT pod.example:443 HTTP/1.1\r\nHost: pod.example:443\r\n\r\n", there.asked[1])
    }

    @Test
    fun which_proxy() {
        val before = os.environ.copy()
        try {
            os.environ.putAll(mapOf("HTTP_PROXY" to "http://a", "http_proxy" to "http://b", "HTTPS_PROXY" to "http://c", "no_proxy" to "a.example, .b.example"))
            assertEquals(mapOf("http" to "http://b", "https" to "http://c", "no" to "a.example, .b.example"), urllib.request.getproxies().filterKeys { it in listOf("http", "https", "no") })
            val said = listOf("a.example", "x.a.example:80", "xa.example", "b.example", "c.b.example", "c.example").map { urllib.request.proxyBypass(it) }
            assertEquals(listOf(true, true, false, true, true, false), said)
        } finally {
            os.environ.clear()
            os.environ.putAll(before)
        }
    }

    @Test
    fun an_answer_made_by_hand() {
        val from = object : IO {
            override fun read(n: Int): ByteArray = "x".encode()
        }
        val r = urllib.response.addinfourl(from, mapOf("Content-Type" to "image/png"), "https://a.example/x")
        assertEquals(listOf(200, "image/png", "https://a.example/x", "x"), listOf(r.status, r.headers.get("content-type", ""), r.geturl(), r.read(1).decode()))
        assertNull(r.headers["x"])
        assertSame(r.headers, r.info())
    }

    private companion object {
        val SPLIT =
            listOf<Pair<String, List<Any?>>>(
                "http://a.b/c;p?q#f" to listOf("http", "a.b", "/c;p", "q", "f", null, null, "a.b", null, "http://a.b/c;p?q#f"),
                "http://a.b" to listOf("http", "a.b", "", "", "", null, null, "a.b", null, "http://a.b"),
                "//x/y" to listOf("", "x", "/y", "", "", null, null, "x", null, "//x/y"),
                "a?" to listOf("", "", "a", "", "", null, null, null, null, "a"),
                "a#" to listOf("", "", "a", "", "", null, null, null, null, "a"),
                "?q" to listOf("", "", "", "q", "", null, null, null, null, "?q"),
                "#f" to listOf("", "", "", "", "f", null, null, null, null, "#f"),
                "http://[::1]:80/" to listOf("http", "[::1]:80", "/", "", "", null, null, "::1", 80, "http://[::1]:80/"),
                "http://[::1" to listOf("! Invalid IPv6 URL"),
                "http://::1]/" to listOf("! Invalid IPv6 URL"),
                "http://[1.2.3.4]/" to listOf("! An IPv4 address cannot be in brackets"),
                "http://[v1.x]/" to listOf("http", "[v1.x]", "/", "", "", null, null, "v1.x", null, "http://[v1.x]/"),
                "http://[v1]/" to listOf("! IPvFuture address is invalid"),
                "http://x[::1]/" to listOf("! Invalid IPv6 URL"),
                "http://[::1]x/" to listOf("! Invalid IPv6 URL"),
                "http://u:p@h:1/" to listOf("http", "u:p@h:1", "/", "", "", "u", "p", "h", 1, "http://u:p@h:1/"),
                "http://u@p@h/" to listOf("http", "u@p@h", "/", "", "", "u@p", null, "h", null, "http://u@p@h/"),
                "http://h:/" to listOf("http", "h:", "/", "", "", null, null, "h", null, "http://h:/"),
                "http://h:99999/" to listOf("http", "h:99999", "/", "", "", null, null, "h", "! Port out of range 0-65535", "http://h:99999/"),
                "http://h:x/" to listOf("http", "h:x", "/", "", "", null, null, "h", "! Port could not be cast to integer value as 'x'", "http://h:x/"),
                "http://h:١/" to listOf("http", "h:١", "/", "", "", null, null, "h", "! Port could not be cast to integer value as '١'", "http://h:١/"),
                "http://h:-1/" to listOf("http", "h:-1", "/", "", "", null, null, "h", "! Port could not be cast to integer value as '-1'", "http://h:-1/"),
                "HTTP://H.B/" to listOf("http", "H.B", "/", "", "", null, null, "h.b", null, "http://H.B/"),
                "1http://x" to listOf("", "", "1http://x", "", "", null, null, null, null, "1http://x"),
                "ht+tp://x/" to listOf("ht+tp", "x", "/", "", "", null, null, "x", null, "ht+tp://x/"),
                "javascript:alert(1)" to listOf("javascript", "", "alert(1)", "", "", null, null, null, null, "javascript:alert(1)"),
                "mailto:a@b" to listOf("mailto", "", "a@b", "", "", null, null, null, null, "mailto:a@b"),
                "http:/x" to listOf("http", "", "/x", "", "", null, null, null, null, "http:///x"),
                "http:x" to listOf("http", "", "x", "", "", null, null, null, null, "http:x"),
                "http:///x" to listOf("http", "", "/x", "", "", null, null, null, null, "http:///x"),
                "////x//y" to listOf("", "", "//x//y", "", "", null, null, null, null, "////x//y"),
                "\u0000 http://x/" to listOf("http", "x", "/", "", "", null, null, "x", null, "http://x/"),
                "http://x/\n\ta\r" to listOf("http", "x", "/a", "", "", null, null, "x", null, "http://x/a"),
                "http://x\t.y/" to listOf("http", "x.y", "/", "", "", null, null, "x.y", null, "http://x.y/"),
                "http://℀.com/" to listOf("! netloc '℀.com' contains invalid characters under NFKC normalization"),
                "http://a／b/" to listOf("! netloc 'a／b' contains invalid characters under NFKC normalization"),
                "http://a：b/" to listOf("! netloc 'a：b' contains invalid characters under NFKC normalization"),
                "http://K.com/" to listOf("http", "K.com", "/", "", "", null, null, "k.com", null, "http://K.com/"),
                "http://a@b＃/" to listOf("! netloc 'a@b＃' contains invalid characters under NFKC normalization"),
                "http://[fe80::1%25en0]/" to listOf("http", "[fe80::1%25en0]", "/", "", "", null, null, "fe80::1%25en0", null, "http://[fe80::1%25en0]/"),
                "http://[FE80::1%EN0]/" to listOf("http", "[FE80::1%EN0]", "/", "", "", null, null, "fe80::1%EN0", null, "http://[FE80::1%EN0]/"),
                "http://a b/c d" to listOf("http", "a b", "/c d", "", "", null, null, "a b", null, "http://a b/c d"),
                "http://x/a;b/c;d" to listOf("http", "x", "/a;b/c;d", "", "", null, null, "x", null, "http://x/a;b/c;d"),
                "a;b" to listOf("", "", "a;b", "", "", null, null, null, null, "a;b"),
                "/;" to listOf("", "", "/;", "", "", null, null, null, null, "/;"),
                "tel:1;2" to listOf("tel", "", "1;2", "", "", null, null, null, null, "tel:1;2"),
                "http://x?a=b&c" to listOf("http", "x", "", "a=b&c", "", null, null, "x", null, "http://x?a=b&c"),
                "http://x#a?b" to listOf("http", "x", "", "", "a?b", null, null, "x", null, "http://x#a?b"),
                "http://x/?a#b#c" to listOf("http", "x", "/", "a", "b#c", null, null, "x", null, "http://x/?a#b#c"),
                "http://x/??" to listOf("http", "x", "/", "?", "", null, null, "x", null, "http://x/??"),
                "http://x:80:80/" to listOf("http", "x:80:80", "/", "", "", null, null, "x", "! Port could not be cast to integer value as '80:80'", "http://x:80:80/"),
                "http://@/" to listOf("http", "@", "/", "", "", "", null, null, null, "http://@/"),
                "http://:80/" to listOf("http", ":80", "/", "", "", null, null, null, 80, "http://:80/"),
                "http://:p@/" to listOf("http", ":p@", "/", "", "", "", "p", null, null, "http://:p@/"),
                "http://u:@h/" to listOf("http", "u:@h", "/", "", "", "u", "", "h", null, "http://u:@h/"),
                "http://x/\\y" to listOf("http", "x", "/\\y", "", "", null, null, "x", null, "http://x/\\y"),
                "http:\\\\x\\y" to listOf("http", "", "\\\\x\\y", "", "", null, null, null, null, "http:\\\\x\\y"),
                "http://x\\@y/" to listOf("http", "x\\@y", "/", "", "", "x\\", null, "y", null, "http://x\\@y/"),
                "http://x/../a" to listOf("http", "x", "/../a", "", "", null, null, "x", null, "http://x/../a"),
                "" to listOf("", "", "", "", "", null, null, null, null, ""),
                "   " to listOf("", "", "", "", "", null, null, null, null, ""),
                ":" to listOf("", "", ":", "", "", null, null, null, null, ":"),
                "://" to listOf("", "", "://", "", "", null, null, null, null, "://"),
                "http:" to listOf("http", "", "", "", "", null, null, null, null, "http://"),
                "http://" to listOf("http", "", "", "", "", null, null, null, null, "http://"),
                "http://?" to listOf("http", "", "", "", "", null, null, null, null, "http://"),
                "x:y:z" to listOf("x", "", "y:z", "", "", null, null, null, null, "x:y:z"),
                "http://É.fr/é" to listOf("http", "É.fr", "/é", "", "", null, null, "é.fr", null, "http://É.fr/é"),
                "http://[::1]:x/" to listOf("http", "[::1]:x", "/", "", "", null, null, "::1", "! Port could not be cast to integer value as 'x'", "http://[::1]:x/"),
                "http://[]/" to listOf("! '' does not appear to be an IPv4 or IPv6 address"),
                "http://[::ffff:1.2.3.4]/" to listOf("http", "[::ffff:1.2.3.4]", "/", "", "", null, null, "::ffff:1.2.3.4", null, "http://[::ffff:1.2.3.4]/"),
                "svn+ssh://h/p" to listOf("svn+ssh", "h", "/p", "", "", null, null, "h", null, "svn+ssh://h/p"),
                "http://h;p" to listOf("http", "h;p", "", "", "", null, null, "h;p", null, "http://h;p"),
                "http://%31.com/" to listOf("http", "%31.com", "/", "", "", null, null, "%31.com", null, "http://%31.com/"),
                "ws://x/" to listOf("ws", "x", "/", "", "", null, null, "x", null, "ws://x/"),
                "foo://h/p;x" to listOf("foo", "h", "/p;x", "", "", null, null, "h", null, "foo://h/p;x"),
                "http://x/\u2028" to listOf("http", "x", "/\u2028", "", "", null, null, "x", null, "http://x/\u2028"),
                "http://127.0.0.1:8780/media/12.flac?x=1" to listOf("http", "127.0.0.1:8780", "/media/12.flac", "x=1", "", null, null, "127.0.0.1", 8780, "http://127.0.0.1:8780/media/12.flac?x=1"),
                "https://pod.example:443" to listOf("https", "pod.example:443", "", "", "", null, null, "pod.example", 443, "https://pod.example:443"),
                "https://user:pa%40ss@pod.example/a" to listOf("https", "user:pa%40ss@pod.example", "/a", "", "", "user", "pa%40ss", "pod.example", null, "https://user:pa%40ss@pod.example/a"),
            )

        val PARSE =
            listOf(
                "http://a/b;c?d#e" to listOf("http", "a", "/b", "c", "d", "e"),
                "http://x/a;b/c;d" to listOf("http", "x", "/a;b/c", "d", "", ""),
                "/;" to listOf("", "", "/", "", "", ""),
                "a;b" to listOf("", "", "a", "b", "", ""),
                "foo://h/p;x" to listOf("foo", "h", "/p;x", "", "", ""),
                "tel:1;2" to listOf("tel", "", "1", "2", "", ""),
                "http://h;p" to listOf("http", "h;p", "", "", "", ""),
                "ftp://h/a;b;c" to listOf("ftp", "h", "/a", "b;c", "", ""),
            )

        val JOIN =
            listOf(
                Triple("http://a/b/c/d;p?q", "g:h", "g:h"),
                Triple("http://a/b/c/d;p?q", "g", "http://a/b/c/g"),
                Triple("http://a/b/c/d;p?q", "./g", "http://a/b/c/g"),
                Triple("http://a/b/c/d;p?q", "g/", "http://a/b/c/g/"),
                Triple("http://a/b/c/d;p?q", "/g", "http://a/g"),
                Triple("http://a/b/c/d;p?q", "//g", "http://g"),
                Triple("http://a/b/c/d;p?q", "?y", "http://a/b/c/d;p?y"),
                Triple("http://a/b/c/d;p?q", "g?y", "http://a/b/c/g?y"),
                Triple("http://a/b/c/d;p?q", "#s", "http://a/b/c/d;p?q#s"),
                Triple("http://a/b/c/d;p?q", "g#s", "http://a/b/c/g#s"),
                Triple("http://a/b/c/d;p?q", "g?y#s", "http://a/b/c/g?y#s"),
                Triple("http://a/b/c/d;p?q", ";x", "http://a/b/c/;x"),
                Triple("http://a/b/c/d;p?q", "g;x", "http://a/b/c/g;x"),
                Triple("http://a/b/c/d;p?q", ".", "http://a/b/c/"),
                Triple("http://a/b/c/d;p?q", "./", "http://a/b/c/"),
                Triple("http://a/b/c/d;p?q", "..", "http://a/b/"),
                Triple("http://a/b/c/d;p?q", "../", "http://a/b/"),
                Triple("http://a/b/c/d;p?q", "../g", "http://a/b/g"),
                Triple("http://a/b/c/d;p?q", "../..", "http://a/"),
                Triple("http://a/b/c/d;p?q", "../../g", "http://a/g"),
                Triple("http://a/b/c/d;p?q", "../../../g", "http://a/g"),
                Triple("http://a/b/c/d;p?q", "/./g", "http://a/g"),
                Triple("http://a/b/c/d;p?q", "/../g", "http://a/g"),
                Triple("http://a/b/c/d;p?q", "g.", "http://a/b/c/g."),
                Triple("http://a/b/c/d;p?q", ".g", "http://a/b/c/.g"),
                Triple("http://a/b/c/d;p?q", "g..", "http://a/b/c/g.."),
                Triple("http://a/b/c/d;p?q", "..g", "http://a/b/c/..g"),
                Triple("http://a/b/c/d;p?q", "./../g", "http://a/b/g"),
                Triple("http://a/b/c/d;p?q", "./g/.", "http://a/b/c/g/"),
                Triple("http://a/b/c/d;p?q", "g/./h", "http://a/b/c/g/h"),
                Triple("http://a/b/c/d;p?q", "g/../h", "http://a/b/c/h"),
                Triple("http://a/b/c/d;p?q", "g;x=1/../y", "http://a/b/c/y"),
                Triple("http://a/b/c/d;p?q", "g?y/../x", "http://a/b/c/g?y/../x"),
                Triple("http://a/b/c/d;p?q", "http:g", "http://a/b/c/g"),
                Triple("http://a/b/c/d;p?q", "https:g", "https:g"),
                Triple("http://a/b/c/d;p?q", "//x//y", "http://x//y"),
                Triple("http://a/b/c/d;p?q", "a//b", "http://a/b/c/a/b"),
                Triple("http://a/b/c/d;p?q", "é", "http://a/b/c/é"),
                Triple("http://a/b/c/d;p?q", "", "http://a/b/c/d;p?q"),
                Triple("", "x", "x"),
                Triple("http://h", "g", "http://h/g"),
                Triple("http://h", "?y", "http://h?y"),
                Triple("http://h/a/../b/./c/", "x", "http://h/b/c/x"),
                Triple("http://h/a/", "..//x", "http://h/x"),
                Triple("https://u:p@h:1/x/y?z#w", "#", "https://u:p@h:1/x/y?z#"),
                Triple("https://u:p@h:1/x/y?z#w", "?", "https://u:p@h:1/x/y?"),
                Triple("//h/p", "g", "//h/g"),
                Triple("a/b", "../../c", "c"),
                Triple("mailto:a@b", "c", "c"),
                Triple("foo://h/a", "b", "b"),
                Triple("x:y", "z", "z"),
                Triple("https://pod.example/feed", "//files.example/new", "https://files.example/new"),
                Triple("https://pod.example/feed", "http://10.0.0.1/", "http://10.0.0.1/"),
                Triple("https://pod.example/feed", "javascript:x", "javascript:x"),
                Triple("https://pod.example/feed", "\thttps://x/", "https://x/"),
            )

        val QUERIES =
            listOf(
                Triple("", "[]", "{}"),
                Triple("a=1&b=2", "[('a', '1'), ('b', '2')]", "{'a': ['1'], 'b': ['2']}"),
                Triple("a=1&a=2", "[('a', '1'), ('a', '2')]", "{'a': ['1', '2']}"),
                Triple("a", "[]", "{'a': ['']}"),
                Triple("a=", "[]", "{'a': ['']}"),
                Triple("=b", "[('', 'b')]", "{'': ['b']}"),
                Triple("&&a=1&", "[('a', '1')]", "{'a': ['1']}"),
                Triple("a=1;b=2", "[('a', '1;b=2')]", "{'a': ['1;b=2']}"),
                Triple("a=b=c", "[('a', 'b=c')]", "{'a': ['b=c']}"),
                Triple("%41=%42", "[('A', 'B')]", "{'A': ['B']}"),
                Triple("a+b=c+d", "[('a b', 'c d')]", "{'a b': ['c d']}"),
                Triple("a=%2B", "[('a', '+')]", "{'a': ['+']}"),
                Triple("a=%zz", "[('a', '%zz')]", "{'a': ['%zz']}"),
                Triple("a=%C3%A9", "[('a', 'é')]", "{'a': ['é']}"),
                Triple("a=%FF", "[('a', '�')]", "{'a': ['�']}"),
                Triple("a=é%C3%A9", "[('a', 'éé')]", "{'a': ['éé']}"),
                Triple("a=%F0%9F%98%80", "[('a', '\ud83d\ude00')]", "{'a': ['\ud83d\ude00']}"),
                Triple("a=%E2%82", "[('a', '�')]", "{'a': ['�']}"),
                Triple("a=1&b", "[('a', '1')]", "{'a': ['1'], 'b': ['']}"),
            )

        val QUOTED =
            listOf(
                listOf("", "", "", ""),
                listOf("abc", "abc", "abc", "abc"),
                listOf("a b", "a%20b", "a%20b", "a+b"),
                listOf("/a/b?c=d&e", "/a/b%3Fc%3Dd%26e", "%2Fa%2Fb%3Fc%3Dd%26e", "%2Fa%2Fb%3Fc%3Dd%26e"),
                listOf("é", "%C3%A9", "%C3%A9", "%C3%A9"),
                listOf("\ud83d\ude00", "%F0%9F%98%80", "%F0%9F%98%80", "%F0%9F%98%80"),
                listOf("%41", "%2541", "%2541", "%2541"),
                listOf("~._-", "~._-", "~._-", "~._-"),
                listOf("a+b", "a%2Bb", "a%2Bb", "a%2Bb"),
                listOf("!\$'()*,;:@[]", "%21%24%27%28%29%2A%2C%3B%3A%40%5B%5D", "%21%24%27%28%29%2A%2C%3B%3A%40%5B%5D", "%21%24%27%28%29%2A%2C%3B%3A%40%5B%5D"),
                listOf("\u0000\u007f", "%00%7F", "%00%7F", "%00%7F"),
                listOf("\u2028", "%E2%80%A8", "%E2%80%A8", "%E2%80%A8"),
            )

        val UNQUOTED =
            listOf(
                "a%20b" to "a b",
                "%C3%A9" to "é",
                "%c3%a9" to "é",
                "%C3" to "�",
                "%C3x%A9" to "�x�",
                "%" to "%",
                "%4" to "%4",
                "%zz" to "%zz",
                "%E2%82%AC" to "€",
                "é%C3%A9" to "éé",
                "%C3é" to "�é",
                "a+b" to "a+b",
                "%00" to "\u0000",
                "%F0%9F%98" to "�",
                "%25%34%31" to "%41",
            )
    }
}
