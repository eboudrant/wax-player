/** The port for outside (server/door.py): nothing answers before a sign-in, whatever is asked and however. */
package test_door

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.handler.Server
import testing.*

val METHODS = listOf("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "TRACE", "CONNECT", "ANYTHING")


/** Every address the handler's own text names, with a number where one is wanted. */
fun routes(): Set<String> {
    val text = (Path(__test__).parent.parent / "kotlin/server/src/main/kotlin/server/handler.kt").readText()
    var found: Set<String> = re.findall("""["'](/(?:api|art|media|static|devicetest|calibration)[\w/.\-]*)""", text).toMutableSet()
    found = found or re.findall("""(?:GET|POST)\s+(/[^\s?]*)""", text).map { p -> re.sub("<[^>]+>", "1", p) }.toSet()
    return found or mutableSetOf("/", "/index.html", "/api/something/new")
}


open class Doors : TestCase() {
    lateinit var root: Path
    lateinit var home: Pair<String, Int>
    lateinit var door_: Pair<String, Int>  // Python's `door`: that name would hide the module's
    var token = ""  // an admin's device, at home

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory(ignoreCleanupErrors = true)
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        for ((name, value) in listOf(Pair("DATA_DIR", root), Pair("DB_FILE", root / "library.db"), Pair("USER_DB_FILE", root / "user.db"))) {
            val p = patcher(config, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        for ((name, value) in listOf(Pair("own_door", false), Pair("own_name", ""))) {
            addCleanup { setattr(access, camel(name), value) }
        }
        database.connect()
        home = serve(::Handler); door_ = serve(door::DoorHandler) { address, cls -> door.DoorServer(address, cls) }
    }

    open fun serve(cls: () -> Handler, server: (Pair<String, Int>, () -> Handler) -> Server = { address, made -> Server(address, made) }): Pair<String, Int> {
        val httpd = server(Pair("127.0.0.1", 0), cls)
        threading.Thread(target = { httpd.serveForever(0.02) }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        return httpd.serverAddress
    }

    open fun pin(pin: String = "1357") {
        token = admins.setPin(pin)
    }

    /** Without a body: else the first header would be taken for it. */
    open fun ask(where: Pair<String, Int>, method: String, path: String, vararg h: Pair<String, Any?>) = ask(where, method, path, null, *h)

    open fun ask(where: Pair<String, Int>, method: String, path: String, body: Any?, vararg h: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, ByteArray> {
        var h = dictOf(*h)
        if (token.isNotEmpty() && where == home) {
            h = dictOf("X_Wax_Admin" to token, *h.pairs)
        }
        val c = http.client.HTTPConnection(where.first, where.second, timeout = 10)
        try {
            c.request(method, path, body, h.entries.associate { (k, v) -> k.replace("_", "-") to v })
            val r = c.getresponse()
            return Triple(r.status, r.headers, r.read())
        } finally {
            c.close()
        }
    }

    open fun raw(text: String, where: Pair<String, Int>? = null): ByteArray {
        with_(socket.createConnection(where ?: door_, timeout = 10)) { s ->
            s.sendall(text.encode())
            s.shutdown(socket.SHUT_WR)
            var out = b("")
            while (true) {
                val part = s.recv(4096)
                if (part.isEmpty()) break
                out += part
            }
            return out
        }!!
    }
}


class NobodyGetsIn : Doors() {
    @Test fun test_every_route_and_every_method_is_refused_before_it_is_looked_for() {
        val never = Mock(sideEffect = AssertionError("a route was looked for"))
        val found = routes()
        assertGreater(len(found), 60)
        assertIn("/api/albums", found)
        patchMultiple(door.DoorHandler::class, "doGET" to never, "doHEAD" to never, "doPOST" to never, "doPUT" to never) {
            for (path in found.sorted()) {
                for (method in METHODS) {
                    if (Pair(method, path) in listOf(Pair("GET", "/"), Pair("GET", "/api/hello"), Pair("HEAD", "/api/hello"))) {  // on to the sign-in; and the next test
                        continue
                    }
                    val (status, _, said) = ask(door_, method, path, "{}", "Content_Type" to "application/json")
                    assertEqual(status, 401, "$method $path")
                    if (method != "HEAD") {
                        assertEqual(json.loads(said), dictOf("error" to "sign in first", "sign_in" to true))
                    }
                }
            }
        }
        never.assertNotCalled()
    }

    /** Besides the pages to sign in: whether this is wax-player, for a device that comes with an invitation, and that device itself. */
    @Test fun test_what_a_stranger_is_answered() {
        val opened = METHODS.flatMap { m -> (routes().sorted() + listOf("/auth/join")).filter { p -> door._named(door.OPEN, m, p) }.map { p -> Pair(m, p) } }
        assertEqual(opened, listOf(Pair("GET", "/api/hello"), Pair("POST", "/auth/join")))
        assertEqual(json.loads(ask(door_, "GET", "/api/hello").third), dictOf("app" to "wax-player", "api" to 1))
        assertEqual(ask(door_, "HEAD", "/api/hello")[2], b(""))
    }

    @Test fun test_what_a_visitor_says_opens_nothing() {
        for (h in listOf(
            dictOf("X_Forwarded_For" to "192.168.1.5"),
            dictOf("X_Real_Ip" to "127.0.0.1"),
            dictOf("Host" to "localhost"),
            dictOf("Sec_Fetch_Site" to "same-origin"),
            dictOf("X_Wax_Admin" to "x", "X_Wax_Profile" to "main"),
            dictOf(otherserver.FROM.replace("-", "_") to "a-server"),
            dictOf("X_Original_Url" to "/auth/", "X_Http_Method_Override" to "GET"),
            dictOf("Upgrade" to "h2c", "Connection" to "Upgrade"),
        )) {
            assertEqual(ask(door_, "GET", "/api/status", *h.pairs)[0], 401, h)
        }
    }

    @Test fun test_odd_addresses() {
        for (path in listOf(
            "//api/status",
            "/./api/status",
            "/api//status",
            "/%61pi/status",
            "/api/status/",
            "/api/status;x",
            "http://x/api/status",
            "*",
            "/[",
            "//[/x",
        )) {
            val said = raw("GET $path HTTP/1.1\r\nHost: x\r\n\r\n")
            assertTrue(said.isEmpty() || b(" 401 ") in said.split(b("\r\n"))[0], Pair(path, said.cut(0, 80)))  // b"": an address that cannot be read
        }
    }

    @Test fun test_one_line_asks_once() {
        val said = raw("GET /api/status HTTP/1.1\r\nHost: x\r\nConnection: keep-alive\r\n\r\nGET /api/albums HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEqual(said.count(b("HTTP/1.")), 1)
        assertNotIn(b("Python"), said)
    }

    /** Python alone keeps a hundred lines of 64 KB each, for people nobody knows. */
    @Test fun test_the_headers_have_an_end() {
        val ok = "GET /api/status HTTP/1.1\r\nHost: x\r\n" + "X-A: ${"a".repeat(7000)}\r\n".repeat(4) + "\r\n"
        assertIn(b(" 401 "), raw(ok))
        assertIn(b(" 431 "), raw("GET /api/status HTTP/1.1\r\nHost: x\r\n" + "X-A: ${"a".repeat(7000)}\r\n".repeat(5) + "\r\n"))
        assertIn(b(" 431 "), raw("GET /api/status HTTP/1.1\r\nX-A: ${"a".repeat(40000)}\r\n\r\n"))
        assertIn(b(" 431 "), raw("GET /${"a".repeat(20000)} HTTP/1.1\r\nX-A: ${"a".repeat(20000)}\r\n\r\n"))
    }

    @Test fun test_the_log_has_an_end() {
        val lines = door._Lines("requests of people who are not signed in"); var now = 600.0
        val said = patch(time, "monotonic", { now }) { patch(builtins, "print") { said ->
            assertEqual((0 until 500).count { _ -> lines.oneMore() }, door.MOST_LINES)
            now = 661.0
            assertTrue(lines.oneMore())
            said
        } }
        assertEqual(said.callArgsList.map { c -> c.args[0] }, listOf("  outside: ${500 - door.MOST_LINES} more requests of people who are not signed in"))
        patch(door._strangers, "oneMore", returnValue = false) { patch(builtins, "print") { said ->
            ask(door_, "GET", "/api/status")
            said.assertNotCalled()
        } }
    }

    @Test fun test_the_log_keeps_no_key() {
        patch(door, "_strangers", door._Lines("requests of people who are not signed in")) {
            _theLogKeepsNoKey()
        }
    }

    fun _theLogKeepsNoKey() {
        val said = patch(builtins, "print") { said ->
            ask(door_, "GET", "/auth/callback?code=secret")
            raw("GET /auth/callback?code=secret x HTTP/1.1\r\nHost: x\r\n\r\n")
            raw("G\u001b[2JET /auth/callback?code=secret HTTP/1.1\r\nHost: x\r\n\r\n")
            raw("A".repeat(60000) + " / HTTP/1.1\r\nHost: x\r\n\r\n")
            raw("GET /" + "a".repeat(70000) + " HTTP/1.1\r\nHost: x\r\n\r\n")
            said
        }
        val lines = said.callArgsList.map { c -> str(c.args[0]) }
        assertIn("/auth/callback  ->  303", lines[0])
        for (line in lines) {
            assertNotIn("secret", line)
            assertTrue(line.isprintable() && len(line) < 300, line.cut(0, 300))
        }
    }

    /** The two lists, with one route each: the rest stays closed, also for whoever is signed in. */
    @Test fun test_only_what_is_written_down_answers() {
        val (playing, setup, status) = listOf("/api/player", "/api/setup", "/api/status").map { p -> listOf(Pair("GET", re.compile(p))) }
        val seen = mutableListOf<List<String>>()
        patch(door, "OPEN", playing) { patch(Handler::class, "_get", { h: Handler -> seen.add(h.headers.keys().map { n -> n.lower() }.sorted()) }) {
            assertRaises<http.client.RemoteDisconnected> {
                ask(door_, "GET", "/api/player", "X_Wax_Admin" to "a", "x_wax_profile" to "b", "X_Wax_Relay" to "c", "X_Wax_New" to "d", "X_Wax_Zone" to "e", "X_Wax_Client" to "f")
            }
        } }
        assertEqual(seen[0].filter { n -> n.startsWith("x-wax") }, listOf("x-wax-client", "x-wax-zone"))
        patch(door, "OPEN", setup) { patch(door, "INSIDE", status) {
            assertEqual(listOf("/api/setup", "/api/setup/more", "/api/status").map { p -> ask(door_, "GET", p)[0] }, listOf(200, 401, 401))
            assertEqual(ask(door_, "POST", "/api/setup", "{}", "Content_Type" to "application/json")[0], 401)
            patch(signin, "byKey", { _: Any? -> dictOf("session" to "s", "address" to "a@example.com", "profile" to "main") }) {
                patch(access, "ownDoor", true) {  // as it is once the port is open
                    assertEqual(listOf("/api/status", "/api/albums", "/api/backup").map { p -> ask(door_, "GET", p)[0] }, listOf(200, 403, 403))
                }
            }
        } }
    }

    /** Wherever it is asked: by the handler, or by a part that looks at the headers itself. */
    @Test fun test_it_is_never_home() {
        val said = mutableListOf<Any?>()
        val see = { h: Handler -> Pair(said.add(Pair(h._outside(), access.fromOutside(h.headers))), h.sendJson(dictOf())) }
        patch(Handler::class, "_get", see) { patch(door, "OPEN", listOf(Pair("GET", re.compile("/api/player")))) {
            for (h in listOf(dictOf(), dictOf("X_Forwarded_For" to "192.168.1.5"), dictOf("X_Real_Ip" to "127.0.0.1"))) {
                assertEqual(ask(door_, "GET", "/api/player", *h.pairs)[0], 200)
            }
        } }
        assertEqual(said, List(3) { Pair(true, true) })
    }
}


class EdgesTest : Doors() {
    @Test fun test_room_is_counted_by_what_the_system_gives() {
        for ((limit, room) in listOf(Pair(16L, 8), Pair(400L, minOf(door.MOST_OPEN, 100)), Pair(resource.RLIM_INFINITY, door.MOST_OPEN))) {
            patch(resource, "getrlimit", returnValue = Pair(limit, limit)) {
                assertEqual(door.room(), room, limit)
            }
        }
        patch(resource, "getrlimit", sideEffect = OSError()) {
            assertEqual(door.room(), door.MOST_OPEN)
        }
    }

    @Test fun test_a_connection_that_is_gone_is_not_noted() {
        val server = door.DoorServer(Pair("127.0.0.1", 0), door::DoorHandler)
        addCleanup { server.serverClose() }
        val gone = socket.socket()
        addCleanup { gone.close() }
        server.known(gone)
        server.guest(gone)
        assertEqual(Pair(server._open, server._guests), Pair(dictOf(), setOf<Any?>()))
    }

    @Test fun test_a_switch_that_cannot_be_looked_at_or_written_opens_nothing() {
        var log = io.StringIO()
        patch(signin, "carryOver", sideEffect = OSError("full")) { patch(door, "follow") { follow ->
            redirectStdout(log) {
                door.start()
            }
            follow.assertCalledOnceWith()
        } }
        assertIn("closed, the switch could not be looked at", log.getvalue())
        log = io.StringIO()
        patch(signin, "withoutAPin", sideEffect = OSError("full")) { patch(door, "_open") { opened ->
            redirectStdout(log) {
                door.follow()
            }
            opened.assertNotCalled()
        } }
        assertIn("the switch could not be written down", log.getvalue())
    }

    @Test fun test_a_feed_that_leads_the_server_to_itself_is_turned_away() {
        val (status, _, said) = redirectStdout(io.StringIO()) {
            ask(door_, "GET", "/auth/", "User_Agent" to outward.USER_AGENT)
        }
        assertEqual(Pair(status, json.loads(said)), Pair(403, dictOf("error" to "a podcast is not here")))
    }

    @Test fun test_a_body_that_stops_early_or_is_too_big_still_gets_its_no() {
        for ((length, sent) in listOf(Pair(100, b("abc")), Pair(handler.MAX_BODY_BYTES + 1, b("")))) {
            var said = b("")
            redirectStdout(io.StringIO()) { with_(socket.createConnection(door_, timeout = 5)) { s ->
                s.sendall(b("POST /api/x HTTP/1.1\r\nHost: a\r\nContent-Length: $length\r\n\r\n") + sent)
                s.shutdown(socket.SHUT_WR)
                while (true) {
                    val part = s.recv(4096)
                    if (part.isEmpty()) break
                    said += part
                }
            } }
            assertEqual(said.decode("latin-1").split()[1], "401", Pair(length, said.cut(0, 80)))
        }
    }
}


/** One decision of the handler at a time, without a connection. */
class HandlerDecisionsTest : TestCase() {
    lateinit var sent: MutableList<Any?>  // what the last handler said

    fun handler(
        command: String = "GET", path: String = "/", server: Server? = null, headers: Map<String, String> = mapOf(), body: ByteArray = b(""),
        who: Dict? = null, guest: jam.Guest? = null, device: Boolean = false, pass_: String = "", counted: String = "",
    ): door.DoorHandler {
        val h = door.DoorHandler()
        h.command = command; h.path = path; h.server = server ?: plain
        h.headers = http.client.HTTPMessage()
        for ((name, value) in headers) {
            h.headers[name.replace("_", "-")] = value
        }
        h.rfile = io.BytesIO(body); h.wfile = io.BytesIO(); h.connection = socket.socket()
        addCleanup { h.connection.close() }
        h._who = who; h._guest = guest
        h._device = device; h._cookies = listOf(door.START, door.SESSION, door.KNOWN, door.REFUSED, door.ASKED, door.ASKER).associateWith { "" }
        h._pass = pass_; h._counted = counted
        val said = mutableListOf<Any?>(); sent = said
        stands(h, "sendResponse", every { a -> said.add(a[0]) })
        stands(h, "sendHeader", { name: String, value: String -> said.add(Pair(name, value)) })
        stands(h, "endHeaders", {})
        stands(h, "sendJson", { data: Any?, status: Int, _: Boolean, _: Map<String, String>? -> said.add(Pair(status, data)); null })
        return h
    }

    val plain: Server by lazy { server(::Server) }  // one that is no door
    val guest = jam.Guest(1, "Ada", "")

    fun <T : Server> server(made: (Pair<String, Int>, () -> http.server.BaseHTTPRequestHandler, Boolean) -> T): T {
        val server = made(Pair("127.0.0.1", 0), door::DoorHandler, false)
        addCleanup { server.serverClose() }
        return server
    }

    /** `h.name = mock.Mock()`: for as long as the test runs. */
    fun stands(target: Any, name: String, standIn: Any?): Mock? {
        val p = if (standIn is Every) patcher(target, name, sideEffect = standIn) else if (standIn == null) patcher(target, name) else patcher(target, name, standIn)
        val made = p.start()
        addCleanup { p.stop() }
        return made as? Mock
    }

    @Test fun test_a_line_of_headers_is_read_no_further_than_what_is_left() {
        patch(door, "getMOST_HEADERS", returnValue = 20) {  // a val of door.kt: what reads it
            for ((most, got) in listOf(Pair(-1, b("abcdefghij\u000a")), Pair(5, b("abcde")))) {
                assertEqual(door._Headers(io.BytesIO(b("abcdefghij\u000a"))).readline(most), got)
            }
            assertRaises<http.client.LineTooLong> {
                door._Headers(io.BytesIO(b("x".repeat(30)))).readline()
            }
            assertEqual(door._Headers(io.BytesIO(b("abcdefghij\u000a")), b("GET / X\r\u000a")).readline(), b("abcdefghij\u000a"))
            for (first in listOf(b("GET /a X\r\u000a"), b("x".repeat(20)), b("x".repeat(50)))) {  // the first line counts as well, also one that is longer than all
                val rest = io.BytesIO(b("abcdefghij\u000a".repeat(9)))
                assertRaises<http.client.LineTooLong> {
                    door._Headers(rest, first).readline()
                }
                assertGreaterEqual(len(rest.read()), 99 - maxOf(0, 20 - len(first)) - 1)
            }
        }
    }

    @Test fun test_who_is_counted_as_which_person() {
        val device = dictOf("device" to "abc", "address" to "", "profile" to "p")
        assertEqual(handler(who = device, device = true)._person(), "device abc")
        assertEqual(handler(who = dictOf("address" to "Kim@Example.com"))._person(), "kim@example.com")
        assertEqual(handler(device = true)._person(), "")
        assertEqual(handler(guest = guest)._person(), door.GUESTS)
    }

    @Test fun test_a_device_gets_none_of_the_sign_in_pages_and_nothing_before_it_is_known() {
        assertFalse(handler(device = true)._letIn("/auth/"))
        assertFalse(handler(device = true)._letIn("/api/albums"))
        assertTrue(handler(device = true, who = dictOf())._letIn("/api/albums"))
        assertFalse(handler(device = true, who = dictOf())._letIn("/auth/"))
        assertTrue(handler()._letIn("/api/hello"))
    }

    @Test fun test_only_a_door_is_told_that_a_connection_is_known() {
        val server = server(door::DoorServer)
        val known = stands(server, "known", null)!!
        val h = handler(server = server)
        h._stay()
        known.assertCalledOnceWith(h.connection)
        handler(server = plain)._stay()
    }

    @Test fun test_a_guest_is_counted_and_noted_by_a_door_only() {
        for ((server, noted) in listOf(Pair(server(door::DoorServer), 1), Pair(plain, 0))) {
            val h = handler(path = "/jam/now", server = server)
            patch(h, "_fromThisPage", returnValue = true) { patch(door.DoorServer::class, "guest") { guests ->
                patch(jam, "guest", returnValue = guest) { patch(door._answers, "enter", returnValue = true) {
                    assertTrue(h._forGuests("s"))
                } }
                assertEqual(Pair(guests.callCount, h._counted), Pair(noted, door.GUESTS))
            } }
        }
    }

    @Test fun test_what_a_guest_sends_needs_a_length_and_a_kind() {
        for (headers in listOf(mapOf(), mapOf("Content_Length" to "2"))) {
            assertRaises<jam.Refused> {
                handler("POST", headers = headers, body = b("{}"))._smallJson()
            }
        }
        assertEqual(handler("POST", headers = mapOf("Content_Length" to "2", "Content_Type" to "application/json"), body = b("{}"))._smallJson(), dictOf())
    }

    @Test fun test_a_device_that_comes_needs_a_length_a_size_and_a_kind() {
        val kind = "application/json"
        for (headers in listOf(mapOf(), mapOf("Content_Length" to str(invitation.MOST_BODY + 1), "Content_Type" to kind), mapOf("Content_Length" to "2"))) {
            val h = handler("POST", headers = headers, body = b("{}"))
            stands(h, "_takeBody", null)
            val sayNo = stands(h, "_sayNo", null)!!
            patch(invitation, "redeem") { redeem ->
                h._join()
                redeem.assertNotCalled()
            }
            assertEqual((sayNo.callArgs.args[0] as invitation.Refused).why, "unclear", headers)
        }
    }

    @Test fun test_somebody_who_joins_anew_is_said_once_and_no_more_than_the_log_holds() {
        for ((guest, room, said) in listOf(Triple(null, true, true), Triple(null, false, false), Triple(guest, true, false))) {
            val h = handler("POST", guest = guest, pass_ = "")
            val printed = io.StringIO()
            patch(jam, "join", returnValue = Pair("secret", 1)) { patch(door._guests, "oneMore", returnValue = room) { redirectStdout(printed) {
                h._fromGuest("/jam/join", dictOf())
            } } }
            assertEqual(printed.getvalue() != "", said, Pair(guest, room))
        }
    }

    @Test fun test_the_jams_page_names_its_own_script_by_the_name_for_outside_when_there_is_one() {
        for ((name, command) in listOf(Pair("", "GET"), Pair("music.example.com", "HEAD"))) {
            val h = handler(command, "/jam")
            patch(signin, "host", returnValue = name) {
                h._jamsFile("/jam")
            }
            val rules = (sent.filter { x -> x is Pair<*, *> } as List<Pair<String, String>>).toMap()["Content-Security-Policy"]
            assertIn(if (name.isNotEmpty()) "script-src https://music.example.com/jam/page.js;" else "script-src 'self';", rules)
            assertEqual(truthy((h.wfile as io.BytesIO).getvalue()), command == "GET")
        }
    }

    @Test fun test_a_body_is_read_until_it_stops_or_the_time_is_up() {
        val h = handler("POST", headers = mapOf("Content_Length" to "10"), body = b("abc"))
        patch(h.rfile, "read1", sideEffect = listOf(b("abc"), b(""))) { read1 ->
            h._takeBody()
            assertEqual(read1.callCount, 2)
            read1.resetMock()
            patch(door, "REST", -1.0) {
                h._takeBody()
            }
            read1.assertNotCalled()
        }
    }

    @Test fun test_a_request_that_was_counted_gives_its_place_back_and_no_other_does() {
        for (counted in listOf("", door.GUESTS)) {
            val h = handler(counted = counted)
            patch(Handler::class, "handleOneRequest") { patch(door._answers, "leave") { leave ->
                h.handleOneRequest()
                assertEqual(Pair(leave.callCount, h._counted), Pair(if (counted.isNotEmpty()) 1 else 0, ""))
            } }
            h._counted = counted
            patch(Handler::class, "handleOneRequest", sideEffect = OSError()) { patch(door._answers, "leave") { leave ->
                assertRaises<OSError> {
                    h.handleOneRequest()
                }
                assertEqual(Pair(leave.callCount, h._counted), Pair(if (counted.isNotEmpty()) 1 else 0, ""), "also when it failed")
            } }
        }
    }

    @Test fun test_a_press_without_its_length_says_nothing() {
        val h = handler("POST", headers = mapOf("Content_Type" to "application/x-www-form-urlencoded"), body = b("answer=yes"))
        stands(h, "_takeBody", null); val go = stands(h, "_go", null)!!
        patch(letin, "who", returnValue = dictOf("address" to "a")) { patch(letin, "answer") { answer ->
            h._pressed()
            answer.assertNotCalled()
        } }
        go.assertCalledOnceWith("/auth/device?why=press")
    }

    @Test fun test_a_sign_in_that_cannot_begin_goes_back_where_it_came_from() {
        for ((path, asked, to) in listOf(Triple("/auth/google", null, "/auth/?why=down"), Triple("/auth/google?for=device", Pair("1", "x"), "/auth/device?why=down"))) {
            val h = handler(path = path); val go = stands(h, "_go", null)!!
            val error = signin.SignInError("down")
            patch(letin, "read", returnValue = asked) { patch(signin, "begin", sideEffect = error) {
                h._start()
            } }
            go.assertCalledOnceWith(to)
        }
    }

    @Test fun test_the_page_sends_only_its_headers_when_only_those_are_asked_for() {
        for (command in listOf("GET", "HEAD")) {
            val h = handler(command, who = dictOf("address" to "a"))
            patch(h, "_takesGzip", returnValue = false) { patch(pagefiles, "page", returnValue = "<html >x") { patch(pagefiles, "may", returnValue = dictOf()) {
                h._page()
            } } }
            assertEqual("data-outside" in (h.wfile as io.BytesIO).getvalue().decode(), command == "GET")
        }
    }

    @Test fun test_only_their_own_browser_may_be_said_goodbye_to() {
        val h = handler(who = dictOf("address" to "kim@example.com"))
        fun of(whose: String) = player.Player(poll = false).also { it.whose = whose }
        for ((zone, may) in listOf(Pair(null, false), Pair(of("kim@example.com"), true), Pair(of("sam@example.com"), false))) {
            patch(player, "existingZone", returnValue = zone) {
                assertEqual(h._maySayBye("c"), may)
            }
        }
    }

    @Test fun test_only_their_own_browser_is_listed_and_only_while_it_is_there() {
        val h = handler(who = dictOf("address" to "kim@example.com"))
        val zone = player.Player(poll = false)
        stands(h, "_zone", every { zone }); stands(zone, "zoneUdn", every { "own" })
        val there = dictOf("selected" to "own", "queue_mode" to "", "queue_auto" to false, "renderers" to mutableListOf(dictOf("udn" to "own"), dictOf("udn" to "the-house")))
        for ((dev, udns) in listOf(Pair(browser.BrowserDevice("c", "Phone"), listOf("own")), Pair(null, listOf<Any?>()))) {
            patch(renderers, "status", returnValue = there) { patch(renderers, "get", returnValue = dev) {
                patch(renderers, "said", sideEffect = { u: Any? -> u }) { patch(capabilities, "of", returnValue = dictOf()) {
                assertEqual(h._renderers()["renderers"].map { r -> r["udn"] }, udns)
            } } } }
        }
    }

    @Test fun test_errors_of_outside_do_not_fill_the_log() {
        for ((room, said) in listOf(Pair(true, 1), Pair(false, 0))) {
            val h = handler()
            patch(door._errors, "oneMore", returnValue = room) { patch(Handler::class, "_tell") { tell ->
                h._tell(ValueError())
                assertEqual(tell.callCount, said)
            } }
        }
    }
}


class HomeTest : Doors() {
    val OUT = dictOf("X_Forwarded_For" to "8.8.8.8")

    @Test fun test_home_stays_as_it_is() {
        assertEqual(ask(home, "GET", "/api/status")[0], 200)
        assertEqual(ask(home, "GET", "/api/status", *OUT.pairs)[0], 200, "no other door: as before")
    }

    @Test fun test_with_a_door_of_its_own_outside_does_not_come_through_the_one_of_home() {
        patch(access, "ownDoor", true) {
            assertEqual(ask(home, "GET", "/api/status")[0], 200)
            for (h in listOf(OUT, dictOf("Cf_Ray" to "1"), dictOf("Forwarded" to "for=8.8.8.8"))) {
                for (path in listOf("/", "/api/status", "/media/1.flac")) {
                    assertEqual(ask(home, "GET", path, *h.pairs)[0], 403, Pair(path, h))
                }
                assertEqual(ask(home, "POST", "/api/player/pause", "{}", "Content_Type" to "application/json", *h.pairs)[0], 403)
            }
        }
    }

    @Test fun test_it_opens_only_when_wanted() {
        door.follow()
        assertEqual(Pair(door._server, access.ownDoor), Pair(null, false))
        addCleanup { door.stop() }
        patch(
            config, "OUTSIDE_PORT", 0) { patchMultiple(
            signin, "isOn" to { true }, "wasOn" to { true }, "isOver" to { false }) {
            door.follow()
            assertTrue(access.ownDoor)
            assertEqual(ask(Pair("127.0.0.1", door._server!!.serverAddress.second), "GET", "/api/status")[0], 401)
            door.stop()
        } }
        assertEqual(Pair(door._server, access.ownDoor), Pair(null, true), "what is still being answered as the server ends keeps to it")
    }

    @Test fun test_a_port_that_is_taken_leaves_home_as_it_is() {
        patch(
            config, "OUTSIDE_PORT", home.second) { patch(builtins, "print") { patchMultiple(
            signin, "isOn" to { true }, "wasOn" to { true }, "isOver" to { false }) {
            patch(http.server.TCPServer::class, "serverBind", sideEffect = OSError(48, "Address already in use")) {  // what making a DoorServer begins with
                door.follow()
                assertEqual(Pair(door.isOpen(), access.ownDoor), Pair(false, true), "and outside does not go through the one of home instead")
            }
            patch(config, "HTTP_PORT", home.second) {
                door.follow()  // the same number twice is a slip
            }
            assertFalse(door.isOpen())
        } } }
        door.stop()
        assertIsNone(door._server)
    }

    /** An old proxy that says nothing of who asks: the name gives it away. */
    @Test fun test_the_name_for_outside_does_not_lead_home() {
        fun asks(host: String, vararg h: Pair<String, Any?>) = ask(home, "GET", "/api/status", null, "Host" to host, *h).first
        val https = dictOf("Sec_Fetch_Site" to "same-origin")
        assertEqual(Pair(asks("music.example.com", *https.pairs), asks("other.example.com", *https.pairs)), Pair(200, 200), "as before")
        patch(access, "ownDoor", true) { patch(access, "ownName", "music.example.com") {
            for (h in listOf(dictOf(), https)) {
                assertEqual(Pair(asks("music.example.com", *h.pairs), asks("Music.example.com.:443", *h.pairs)), Pair(403, 403))
            }
            assertEqual(asks("other.example.com", *https.pairs), 421, "a name nobody gave")
            for (h in listOf(dictOf("X_Forwarded_Host" to "a.lan, music.example.com"), dictOf("Forwarded" to "for=172.17.0.1;host=\"Music.example.com:443\""))) {
                assertEqual(asks("192.168.1.9:8780", "X_Forwarded_For" to "172.17.0.1", *h.pairs), 403, h)
            }
            assertEqual(asks("192.168.1.9:8780", "X_Forwarded_Host" to "nas.lan"), 200, "a proxy at home")
            assertEqual(asks("192.168.1.9:8780", "X_Forwarded_Host" to "old.example.com"), 421, "and one by a name nobody gave")
            for (h in listOf(dictOf("Origin" to "https://music.example.com"), dictOf("Referer" to "https://music.example.com/x"))) {  // a proxy that says nothing at all
                assertEqual(asks("192.168.1.9:8780", *h.pairs), 403, h)
            }
            assertEqual(asks("192.168.1.9:8780", "Origin" to "http://192.168.1.9:8780", "Referer" to "http://192.168.1.9:8780/"), 200)
            assertEqual(asks("192.168.1.9:8780", "Origin" to "null", "Referer" to "http://[bad/"), 200, "no address at all")
            assertEqual(asks("8.8.8.8:8780"), 421, "a port that was opened once")
            val two = "Host: 192.168.1.9\r\nHost: music.example.com"
            assertIn(b(" 403 "), raw("GET /api/status HTTP/1.1\r\n$two\r\n\r\n", home))
            patch(config, "ALLOWED_HOSTS", "other.example.com, music.example.com") {
                assertEqual(Pair(asks("other.example.com"), asks("music.example.com")), Pair(200, 403))
            }
            for (host in listOf("nas.local:8780", "192.168.1.9:8780", "nas")) {
                assertEqual(asks(host), 200, host)
            }
        } }
    }

    /** At both ports, and whether outside has one of its own or not. */
    @Test fun test_a_request_with_broken_lines_is_refused() {
        val first = "GET /api/hello HTTP/1.1\r\n"
        val broken = listOf(
            first + "no header\r\nX-B: 1\r\n\r\n",
            first + "X-A: a\r\rb\r\nX-B: 1\r\n\r\n",
            first + "X-A: a\rX-B: 1\r\n\r\n",
            first + "X-A: a\n\nX-B: 1\r\n\r\n",
            first + "X-A: a\nX-B: 1\r\n\r\n",
            first + "X-A: a\r\n\n",
            first + "Content-Type: message/rfc822\r\nno header\r\nX-B: 1\r\n\r\n",
            first + "Content-Type: multipart/mixed; boundary=x\r\nno header\r\nX-B: 1\r\n\r\n",
            first + "Content-Type: message/external-body\r\n\r\n",
            first + " begins with a space\r\nX-B: 1\r\n\r\n",
            first + "X-A: cut off",
            "GET /api/hello HTTP/1.1\nX-B: 1\r\n\r\n",
            "GET /api/hello\rx HTTP/1.1\r\nX-B: 1\r\n\r\n",
            "GET /api/hello\r\n\r\n",
            "GET /api/hello HTTP/0.9\r\n\r\n",
            "GET\u001c/api/hello\r\n\r\n",
            "GET\u0085/api/hello\r\n\r\n",
            "GET\r\n\r\n",
            "GET /api/hello x HTTP/1.1\r\n\r\n",
        )
        val out = io.StringIO()
        redirectStdout(out) {
            for (where in listOf(home, door_)) {
                for (text in broken) {
                    subTest("text" to text, "door" to (where == door_)) {
                        val said = raw(text, where)
                        assertTrue(said.startsWith(b("HTTP/1.0 400 ")), said.cut(0, 80))
                        assertNotIn(b("wax-player\""), said)
                    }
                }
            }
        }
        assertNotIn("Traceback", out.getvalue())
        assertNotIn(" an error", out.getvalue())
        for (text in listOf(
            first + "X-A: a\r\n\r\n",
            "GET /api/hello HTTP/1.0\nX-A: a\n\n",
            first + "X-A: a\r\n more of it\r\n\r\n",
            "GET /api/hello HTTP/1.0\r\n\r\n",
        )) {
            for (where in listOf(home, door_)) {
                assertIn(b(" 200 "), raw(text, where).cut(0, 20), text)
            }
        }
    }

    /** Should one get so far after all. */
    @Test fun test_headers_that_cannot_be_read_are_nobody_at_home() {
        val read = { text: String -> http.client.parseHeaders(io.BytesIO(text.encode())) }
        assertFalse(access.fromOutside(read("Host: 192.168.1.9\r\n\r\n")))
        for (kind in listOf("", "Content-Type: message/rfc822\r\n", "Content-Type: multipart/mixed; boundary=x\r\n")) {
            assertTrue(access.fromOutside(read("Host: 192.168.1.9\r\n${kind}no header\r\nX-B: 1\r\n\r\n")), kind)
        }
    }

    @Test fun test_a_change_on_its_way_as_outside_gets_its_port_is_not_made() {
        fun late(h: Handler): Dict {
            addCleanup { setattr(access, "ownDoor", false) }
            access.ownDoor = true
            return dictOf()
        }

        patch(Handler::class, "readJson", ::late) { patch(player.Player::class, "pause", sideEffect = AssertionError("done")) {
            assertEqual(ask(home, "POST", "/api/player/pause", "{}", "Content_Type" to "application/json", *OUT.pairs)[0], 403)
        } }
    }

    /** What the log says when the server for outside fails on a connection. */
    fun _error(error: Exception): String {
        val out = io.StringIO()
        redirectStdout(out) { redirectStderr(out) {
            try {
                throw error
            } catch (e: Exception) {
                with_(door.DoorServer(Pair("127.0.0.1", 0), door::DoorHandler, bindAndActivate = false)) { server -> sys.handling(e) { server.handleError(null, Pair("203.0.113.9", 50123)) } }
            }
        } }
        return out.getvalue()
    }

    @Test fun test_who_leaves_early_is_no_line_in_the_log() {
        patch(door, "_errors", door._Lines("errors")) {
            assertEqual(_error(ConnectionResetError("gone")), "")
        }
    }

    @Test fun test_an_error_says_its_kind_and_place_and_nothing_of_who_asked() {
        val said = patch(door, "_errors", door._Lines("errors")) {
            _error(ValueError("203.0.113.9 sent key=hush"))
        }
        assertRegex(said, """\A  outside: an error, ValueError at test_door\.kt:\d+ test_an_error_says_its_kind_and_place_and_nothing_of_who_asked\n\Z""")  // where it was made: Java notes it there, Python where it is raised
    }

    @Test fun test_so_too_when_a_real_request_fails() {
        val out = io.StringIO()

        fun fails(h: door.DoorHandler): Boolean {
            throw ValueError("${s(h.clientAddress)} ${s(h.rawRequestline)} ${s(h.rfile.readline())}")
        }

        patch(door, "_errors", door._Lines("errors")) { patch(door.DoorHandler::class, "parseRequest", ::fails) {
            redirectStdout(out) { redirectStderr(out) {
                with_(socket.createConnection(door_, timeout = 5)) { s ->
                    s.sendall(b("GET /auth/?key=hush HTTP/1.1\r\nX-Said: whisper\r\n\r\n"))
                    suppress<ConnectionResetError> {
                        assertEqual(s.recv(100), b(""))
                    }
                }
            } }
        } }
        val said = out.getvalue()
        assertIn("outside: an error, ValueError at test_door.kt", said)
        for (theirs in listOf("127.0.0.1", "hush", "whisper", "/auth")) {
            assertNotIn(theirs, said)
        }
    }

    @Test fun test_an_error_is_said_also_when_strangers_filled_the_log() {
        patch(door._strangers, "oneMore", returnValue = false) { patch(door, "_errors", door._Lines("errors")) {
            assertIn("an error, ValueError", _error(ValueError("x")))
        } }
    }

    @Test fun test_the_error_that_it_came_from_is_named_too() {
        val said = try {
            try {
                int("hush").toString()
            } catch (e: ValueError) {
                throw KeyError("whisper", e)
            }
        } catch (e: KeyError) {
            serverlog.what(e)
        }
        assertRegex(said, """\AKeyError at test_door\.kt:\d+ \w+, after ValueError at test_door\.kt:\d+\Z""")
    }

    @Test fun test_what_a_page_asked_for_and_failed_repeats_nothing() {
        val h = door.DoorHandler()
        assertNotIn("hush", h._saidError(ValueError("hush")))
    }

    @Test fun test_errors_do_not_fill_the_log() {
        val said = patch(door, "_errors", door._Lines("errors")) { patch(time, "monotonic", returnValue = 600.0) {
            (0 until door.MOST_LINES + 20).map { _ -> _error(ValueError("again")) }.joinToString("")
        } }
        assertEqual(said.count("an error"), door.MOST_LINES)
    }

    @Test fun test_who_listened_at_home_from_outside_is_told_no_more() {
        val said = mutableListOf<Any?>()

        fun stream(look: () -> Dict, write: Any?, every: Any?) {
            said.add(look())
            patch(access, "ownDoor", true) {
                try {
                    look()
                } catch (e: player.NoPlace) {
                    said.add("closed")
                    throw e
                }
            }
        }

        patch(events, "stream", ::stream) { patch(player.Player::class, "glance", { _: Any? -> dictOf() }) {
            assertEqual(ask(home, "GET", "/api/events", *OUT.pairs)[0], 200)
        } }
        assertEqual(said.map { s -> if (s != "closed") (s as Dict).keys.toSet() else s }, listOf(mutableSetOf("library_turn", "choices_turn", "labels_turn", "scan"), "closed"))
    }

    @Test fun test_a_slip_in_the_number_never_keeps_home_from_starting() {
        for ((said, port) in listOf(Pair("", 8782), Pair("abc", 8782), Pair("99999", 8782), Pair("0", 8782), Pair("-1", 8782), Pair("9".repeat(5000), 8782), Pair(" 8999 ", 8999))) {
            val env = os.environ + mapOf("OUTSIDE_PORT" to said, "DATA_DIR" to str(root))
            val code = "test_door.SaysThePort"
            val out = subprocess.run(
                ports.program(code), env = env, cwd = Path(__test__).parent.parent, captureOutput = true, text = true, timeout = 30, check = true,
            )
            assertEqual(int(out.stdout), port, said)
        }
    }

    @Test fun test_the_server_opens_and_closes_it() {
        val text = (Path(__test__).parent.parent / "kotlin/server/src/main/kotlin/main.kt").readText().encode()
        assertLess(text.index(b("door.start()")), text.index(b("httpd.serveForever()")))
        assertLess(text.index(b("httpd.serveForever()")), text.index(b("door.stop()")))
    }
}


/** `from server import config; print(config.OUTSIDE_PORT)`, in a program of its own. */
object SaysThePort {
    @JvmStatic fun main(args: Array<String>) = print(config.OUTSIDE_PORT)
}
