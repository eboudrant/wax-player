/** Who a request comes from (server/access.py), and what the handler does with it: names, tunnels, pictures, slow senders. */
package test_access

import base.*
import base.email.errors.MissingHeaderBodySeparatorDefect
import base.email.message.Message
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.device
import testing.*

val SVG = b("<svg xmlns=\u0022http://www.w3.org/2000/svg\u0022><script>1</script></svg>")
val PNG = b("\u0089PNG\r\n\u001a\n") + ByteArray(20)


fun headers(vararg values: Pair<String, String>): Message {
    val m = Message()
    for ((k, v) in values) {
        m[k.replace("_", "-")] = v
    }
    return m
}


class NamesTest : TestCase() {
    @Test fun test_known_names() {
        for (host in listOf("192.168.1.20:8780", "[fe80::1]:8780", "[::1]", "localhost:8780", "nas:8780", "NAS.local:8780", "nas.tail1234.ts.net", "nas.home.arpa.")) {
            subTest("host" to host) {
                assertTrue(access.knownHost(headers("Host" to host)))
            }
        }
        assertTrue(access.knownHost(headers()), "a player that sends no Host")
    }

    @Test fun test_other_names() {
        for (host in listOf("evil.example:8780", "192.168.1.20.evil.example", "local", "evil.example.")) {
            subTest("host" to host) {
                assertEqual(access.knownHost(headers("Host" to host)), "." !in host)
            }
        }
        val faked = headers("Host" to "evil.example", "Cf_Ray" to "1", "X_Forwarded_Proto" to "https", "Origin" to "https://evil.example")
        assertFalse(access.knownHost(faked), "headers a page can set itself")
    }

    @Test fun test_names_of_the_owners() {
        assertTrue(access.knownHost(headers("Host" to "music.example.com", "Sec_Fetch_Site" to "same-origin")), "https, through the owner's proxy")
        patch(
            config, "ALLOWED_HOSTS", "music.example.com, Other.example.com:8780") { patch(
            config, "PUBLIC_HOST", "nas.example.com") {
            for (host in listOf("music.example.com:8780", "other.example.com", "nas.example.com")) {
                assertTrue(access.knownHost(headers("Host" to host)), host)
            }
            assertFalse(access.knownHost(headers("Host" to "example.com")))
        } }
    }

    @Test fun test_from_outside() {
        for (h in listOf(
            headers("Cf_Ray" to "1"),
            headers("X_Forwarded_For" to "8.8.8.8"),
            headers("X_Forwarded_For" to "8.8.8.8, 192.168.1.2"),
            headers("X_Forwarded_For" to "unknown"),
            headers("X_Real_Ip" to "8.8.8.8"),
            headers("X_Real_Ip" to "2002:808:808::1"),
            headers("X_Forwarded_For" to "2001:0:4136:e378:8000:63bf:3fff:fdd2"),
            headers("X_Forwarded_For" to "::ffff:8.8.8.8"),
            headers("Forwarded" to "for=\"[2606:4700::1]:443\";proto=https, for=10.0.0.1"),
        )) {
            subTest("h" to h.items()) {
                assertTrue(access.fromOutside(h))
            }
        }
        val atHome = listOf(
            "192.168.1.9",
            "100.101.1.2",
            "10.0.0.1",
            "172.31.0.9",
            "169.254.3.4",
            "127.0.0.1",
            "::1",
            "fe80::1",
            "fe80::1%en0",
            "fd12::9",
            "::ffff:192.168.1.9",
        )
        for (h in (listOf(headers(), headers("Forwarded" to "for=10.0.0.1;proto=https")) + atHome.map { a -> headers("X_Forwarded_For" to a) })) {
            subTest("h" to h.items()) {
                assertFalse(access.fromOutside(h))
            }
        }
    }
}


/** Home's port once the port for outside has a name of its own. */
class OwnPortTest : TestCase() {
    override fun setUp() {
        for (p in listOf(patcher(
            access, "ownDoor", true), patcher(
            access, "ownName", "wax.example.com"), patcher(
            config, "ALLOWED_HOSTS", "nas.example.net"), patcher(
            config, "PUBLIC_HOST", ""),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    @Test fun test_only_names_of_home_are_known_however_the_page_came() {
        for (host in listOf("nas", "nas.local:8780", "192.168.1.5:8780", "[::1]:8780", "fd00::5", "nas.example.net")) {
            subTest("host" to host) {
                assertTrue(access.knownHost(headers("Host" to host, "Sec_Fetch_Site" to "same-origin")))
            }
        }
        for (h in listOf(
            headers("Host" to "wax.example.com", "Sec_Fetch_Site" to "same-origin"),
            headers("Host" to "8.8.8.8:8780"),
            headers("Host" to "192.168.1.5", "X_Forwarded_Host" to "evil.example"),
            headers("Host" to "192.168.1.5", "Forwarded" to "for=10.0.0.1;host=evil.example"),
        )) {
            subTest("h" to h.items()) {
                assertFalse(access.knownHost(h))
            }
        }
        patch(config, "ALLOWED_HOSTS", "8.8.8.8") {
            assertTrue(access.knownHost(headers("Host" to "8.8.8.8:8780")), "a port that was opened once, named by the owner")
        }
    }

    @Test fun test_whom_the_port_for_outside_is_for() {
        for ((h, want) in listOf(
            Pair(headers("Host" to "192.168.1.5"), false),
            Pair(headers("Host" to "192.168.1.5", "X_Forwarded_For" to "8.8.8.8"), true),
            Pair(headers("Host" to "wax.example.com"), true),
            Pair(headers("Host" to "192.168.1.5", "Origin" to "https://wax.example.com"), true),
            Pair(headers("Host" to "192.168.1.5", "Referer" to "https://WAX.example.com/x"), true),
            Pair(headers("Host" to "192.168.1.5", "Referer" to "http://[half"), false),
            Pair(headers("Host" to "192.168.1.5", "X_Forwarded_Host" to " , "), false),
        )) {
            subTest("h" to h.items()) {
                assertEqual(access.elsewhere(h), want)
            }
        }
        patch(access, "ownDoor", false) {
            assertFalse(access.elsewhere(headers("Host" to "wax.example.com")))
        }
    }

    @Test fun test_headers_that_ended_early_count_as_outside() {
        val cut = headers("Host" to "192.168.1.5")
        cut.setPayload("X-Forwarded-For: 8.8.8.8\r\n")
        assertTrue(access.elsewhere(cut))
        val broken = headers("Host" to "192.168.1.5")
        broken.defects.add(MissingHeaderBodySeparatorDefect())
        assertTrue(access.elsewhere(broken))
    }

    @Test fun test_the_name_that_this_page_would_lose() {
        assertEqual(access.leftOut(headers("Host" to "192.168.1.5"), "wax.example.com"), "")
        assertEqual(access.leftOut(headers("Host" to "192.168.1.5", "Origin" to "https://wax.example.com"), "wax.example.com"), "wax.example.com")
        assertEqual(access.leftOut(headers("Host" to "other.example.org"), "wax.example.com"), "other.example.org")
        assertFalse(access.openedBy(headers(), ""), "no name set: nobody came by it")
    }
}


class HandlerTest : TestCase() {
    lateinit var root: Path
    lateinit var httpd: http.server.ThreadingHTTPServer
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        for (p in listOf(patcher(
            renderers, "SETTINGS_FILE", root / "settings.json"), patcher(
            config, "MUSIC_DIR", root), patcher(
            player, "POLL_ZONES", false), patcher(builtins, "print"),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)  // its daemonThreads is true already
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
    }

    fun ask(method: String, path: String, vararg h: Pair<String, Any?>) = ask(method, path, null, *h)

    fun ask(method: String, path: String, body: Any?, vararg h: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, ByteArray> {
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        addCleanup { c.close() }
        val h = dictOf(*h)
        if (method == "POST") {
            h.getOrPut("Content_Type") { "application/json" }
        }
        c.request(method, path, if (body != null) json.dumps(body) else null, h.entries.associate { (k, v) -> k.replace("_", "-") to v })
        val r = c.getresponse()
        return Triple(r.status, r.headers, r.read())
    }

    @Test fun test_an_unknown_name_gets_nothing_and_changes_nothing() {
        for ((method, path, body) in listOf(
            Triple("GET", "/", null),
            Triple("GET", "/api/fs", null),
            Triple("HEAD", "/media/1/1.flac", null),
            Triple("POST", "/api/settings/theme", dictOf("theme" to "pixel")),
        )) {
            subTest("path" to path) {
                assertEqual(ask(method, path, body, "Host" to "evil.example").first, 421)
            }
        }
        assertEqual(renderers.loadSettings(), dictOf())
        assertEqual(ask("POST", "/api/settings/theme", dictOf("theme" to "pixel")).first, 200)
    }

    @Test fun test_the_music_folders_only_from_home() {
        assertEqual(ask("GET", "/api/fs").first, 200)
        for ((method, path, body) in listOf(
            Triple("GET", "/api/fs", null),
            Triple("POST", "/api/libraries/add", dictOf("path" to str(root))),
            Triple("POST", "/api/libraries/remove", dictOf("name" to "x")),
        )) {
            for (h in listOf(dictOf("Cf_Ray" to "1"), dictOf("X_Forwarded_For" to "8.8.8.8"))) {
                subTest("path" to path, "h" to h) {
                    assertEqual(ask(method, path, body, *h.pairs).first, 403)
                }
            }
        }
    }

    @Test fun test_a_public_address_is_outside_whatever_it_says() {
        for ((address, outside) in listOf(Pair("8.8.8.8", true), Pair("192.168.1.9", false), Pair("127.0.0.1", false), Pair("100.101.1.2", false), Pair("", false))) {
            for (h in listOf(headers(), headers("X_Forwarded_For" to "192.168.1.5"))) {
                subTest("address" to address, "h" to h.items()) {
                    access.cameFrom(h, address)
                    assertEqual(access.fromOutside(h), outside)
                }
            }
        }
        patch(Handler::class, "setup", _setup()) {
            assertEqual(ask("GET", "/api/fs").first, 403)
        }
    }

    companion object {
        fun _setup(): (Handler) -> Unit {
            val was = original(Handler::class, "setup")

            fun setup(h: Handler) {
                was(h)
                h.clientAddress = Pair("8.8.8.8", 4711)
            }

            return ::setup
        }

        fun _waits(seen: MutableList<Any?>): (Handler) -> Unit {
            val was = original(Handler::class, "endHeaders")  // the answer is here a moment before its place is free

            fun endHeaders(h: Handler) {
                seen.add(h.connection.gettimeout())
                was(h)
            }

            return ::endHeaders
        }

        fun slowAnswer(data: ByteArray): (Handler) -> Unit {
            fun get(handler: Handler) {
                handler.sendResponse(200)  // a paused player: it reads on later
                handler.sendHeader("Content-Length", str(len(data)))
                handler.endHeaders()
                handler.wfile.write(data)
            }

            return ::get
        }
    }
    @Test fun test_what_cannot_be_undone_or_hurts_only_from_home() {
        renderers.saveSettings("history_limit_mb" to 0)
        for ((path, body) in listOf(Pair("/api/history/limit", dictOf("mb" to 10)), Pair("/api/renderers/max_volume", dictOf("udn" to "uuid:x", "max_volume" to 100)))) {
            subTest("path" to path) {
                val (got, _, said) = ask("POST", path, body, "X_Forwarded_For" to "8.8.8.8")
                assertEqual(got, 403)
                assertIn("local network", json.loads(said)["error"])
            }
        }
        assertEqual(renderers.loadSettings(), dictOf("history_limit_mb" to 0))
    }

    @Test fun test_the_backups_are_listed_at_home_only() {
        val pending = dictOf("user_code" to "ABCD", "verification_url" to "https://example.com", "expires" to time.time() + 60)
        val (home, away) = patch(
            gdrive, "_pending", pending) { patch(
            gdrive, "_load", { dictOf("client_id" to "c", "client_secret" to "s", "email" to "a@example.com") }) { patch(
            backup, "listLocal", { listOf(dictOf("name" to "x.zip")) }) { patch(
            backup, "settings", { dictOf("dir" to "/secret/place", "drive_on" to false) }) { patch(
            backup, "status", { dictOf("running" to false, "last_name" to "secret/place.zip", "error" to "File exists: /secret/place") }) {
            listOf(dictOf(), dictOf("X_Forwarded_For" to "8.8.8.8")).map { h -> json.loads(ask("GET", "/api/backup", *h.pairs).third) }
        } } } } }
        assertEqual(Triple(home["drive"]["pending"]["user_code"], home["drive"]["account"], len(home["backups"])), Triple("ABCD", "a@example.com", 1))
        assertEqual(Pair(home.keys, home["drive"].keys), Pair(away.keys, away["drive"].keys), "the same answer, emptied")
        assertIn("/secret/place", json.dumps(home))
        assertNotIn("secret/place", json.dumps(away))
        assertEqual(Triple(away["local"], away["folder"], away["backups"]), Triple(false, "", listOf<Any?>()))
        assertEqual(away["drive"], dictOf("configured" to true, "client_id" to "", "connected" to false, "account" to "", "pending" to null, "backups" to mutableListOf<Any?>(), "error" to ""))
    }

    @Test fun test_home_keeps_its_share() {
        val away = dictOf("X_Forwarded_For" to "8.8.8.8")
        patch(handler, "_eventsOutside", access.Share(0)) { patch(handler, "_filesOutside", access.Share(0)) {
            for (path in listOf("/api/events", "/media/1.flac", "/api/files/1.flac")) {
                assertEqual(ask("GET", path, *away.pairs).first, 503, path)
            }
            patch(events, "stream", { null }) {
                assertEqual(ask("GET", "/api/events").first, 200)
            }
        } }
        patch(events, "stream", { null }) { patch(database, "getTrack", { _: Any? -> null }) {
            for (path in listOf("/api/events", "/media/1.flac", "/api/files/1.flac")) {
                ask("GET", path, *away.pairs)
            }
        } }
        val until = time.monotonic() + 5
        while ((handler._eventsOutside.now != 0 || handler._filesOutside.now != 0) && time.monotonic() < until) {
            time.sleep(0.01)
        }
        assertEqual(Pair(handler._eventsOutside.now, handler._filesOutside.now), Pair(0, 0), "each place is given back")
        val share = access.Share(1)
        assertEqual(Pair(share.enter(), share.enter()), Pair(true, false))
        share.leave()
        assertTrue(share.enter())
    }

    @Test fun test_the_handler_says_who_is_outside() {
        val said = mutableListOf<Any?>()
        val nobody = player.Player(poll = false)  // its zoneUdn is ""
        patch(
            player, "zoneFor", { _: Any?, _: Any?, outside: Any? -> said.add(outside); nobody }) { patch(
            player, "browserZone", { _: Any?, outside: Any? -> said.add(outside); null }) {
            for (h in listOf(dictOf(), dictOf("X_Forwarded_For" to "8.8.8.8"))) {
                ask("POST", "/api/player/unknown", dictOf(), *h.pairs)
                assertEqual(said.removeAt(0), truthy(h))
                said.clear()
                ask("POST", "/api/browser/sync", dictOf("client" to "a-browser-of-somebody"), *h.pairs)
                assertEqual(said[0], truthy(h))
                said.clear()
            }
        } }
    }

    @Test fun test_what_is_made_is_told_who_is_outside() {
        val said = mutableListOf<Any?>()
        (root / "x.flac").writeBytes(b("1"))
        val track = dictOf("path" to "x", "duration" to 1, "codec" to "flac", "sample_rate" to 44_100)
        fun told(a: Any?): Any? = said.add(a).let { null }
        patch(
            database, "getTrack", { _: Any? -> track }) { patch(
            libraries, "resolve", { _: Any? -> root / "x.flac" }) { patch(
            waveform, "get", { _: Any?, _: Any?, a: Any? -> told(a) }) { patch(
            waveform, "soon", { _: Any?, _: Any?, a: Any? -> told(a) }) { patch(
            meters, "get", { _: Any?, _: Any?, a: Any? -> told(a) }) { patch(
            smaller, "size", { 1 }) { patch(
            smaller, "get", { _: Any?, _: Any?, _: Any?, a: Any?, _: Any? -> told(a) }) {
            for (h in listOf(dictOf(), dictOf("X_Forwarded_For" to "8.8.8.8"))) {
                for (path in listOf("/api/tracks/1/waveform", "/api/tracks/1/meters", "/api/files/1.m4a?small=1")) {
                    ask("GET", path, *h.pairs)
                }
            }
        } } } } } } }
        assertEqual(said, listOf(false) * 4 + listOf(true) * 4)
    }

    @Test fun test_a_browser_without_a_place_is_told_so() {
        val me = "away-browser-01"
        val away = dictOf("X_Forwarded_For" to "8.8.8.8", "X_Wax_Client" to me, "X_Wax_Zone" to browser.udnOf(me))
        patch(player, "MAX_BROWSERS", 0) {
            for ((method, path, body) in listOf(Triple("GET", "/api/player", null), Triple("POST", "/api/player/resume", dictOf()), Triple("POST", "/api/browser/sync", dictOf("client" to me)))) {
                val (got, h, said) = ask(method, path, body, *away.pairs)
                assertEqual(Pair(got, h["Retry-After"]), Pair(503, "30"), path)
                assertNotIn("zone", json.loads(said), "nothing that the page would take for its device")
            }
            val (got, _, said) = ask("GET", "/api/events", null, *away.pairs)
            assertEqual(Pair(got, "error" in json.loads(said)), Pair(503, true), "before the answer begins")
            assertEqual(ask("GET", "/api/renderers", null, *away.pairs).first, 200, "it can choose another device")
            patch(player, "choose", { _: Any?, now: player.Player, udn: Any? -> dictOf("from" to now.zoneUdn(), "to" to udn) }) {
                val (got, _, said) = ask("POST", "/api/renderers/select", dictOf("udn" to "uuid:x"), *away.pairs)
                assertEqual(Pair(got, json.loads(said)), Pair(200, dictOf("from" to "", "to" to "uuid:x")))
                assertEqual(ask("POST", "/api/renderers/select", dictOf("udn" to browser.udnOf(me)), *away.pairs).first, 503)
            }
        }
    }

    @Test fun test_a_device_that_has_just_gone_is_the_reason_also_without_a_place() {
        val me = "away-browser-01"
        val away = dictOf("X_Forwarded_For" to "8.8.8.8", "X_Wax_Client" to me, "X_Wax_Zone" to browser.udnOf(me))
        val (got, _, said) = patch(player, "MAX_BROWSERS", 0) {
            ask("POST", "/api/renderers/select", dictOf("udn" to "uuid:gone"), *away.pairs)
        }
        assertEqual(Pair(got, json.loads(said)["error"]), Pair(409, "renderer not found, search again"))
        assertNotIn("zone", json.loads(said))
    }

    @Test fun test_a_place_lost_while_it_listens_ends_the_stream() {
        fun lost(state: Any?, write: (ByteArray) -> Unit, every: Any?) {
            write(b("data: {}\n\n"))
            throw player.NoPlace("no place")
        }

        patch(events, "stream", ::lost) {
            assertEqual(ask("GET", "/api/events", "X_Forwarded_For" to "8.8.8.8").let { Pair(it.first, it.third) }, Pair(200, b("data: {}\n\n")))
        }
        assertEqual(handler._eventsOutside.now, 0)
    }

    @Test fun test_a_line_that_stands_still() {
        val seen = mutableListOf<Any?>()
        patch(handler, "STANDS_STILL", 7) { patch(Handler::class, "endHeaders", _waits(seen)) {
            ask("GET", "/api/hello")
            ask("GET", "/api/hello", "X_Forwarded_For" to "8.8.8.8")
        } }
        assertEqual(seen, listOf(null, 7))
    }

    /** `contextlib.ExitStack` with two of them. */
    class Both(val first: Patcher<Mock>, val second: Patcher<Mock>) {
        fun start() {
            first.start()
            second.start()
        }

        fun stop() {
            second.stop()
            first.stop()
        }
    }

    fun online(data: ByteArray, ctype: String): Both {
        val r = urllib.response.addinfourl(io.BytesIO(data), mapOf("Content-Type" to ctype), "")
        return Both(
            patcher(device, "picture", returnValue = Pair(ctype, data)),
            patcher(fetching, "_open", returnValue = r),
        )
    }

    @Test fun test_pictures_are_pictures() {
        val zone = { _: Any? -> "http://10.0.0.20/${time.monotonicNs()}" }
        for (path in listOf("/api/covers/image?u=https://archive.org/x", "/api/player/art")) {
            for ((data, ctype, status) in listOf(Triple(SVG, "image/svg+xml", 404), Triple(SVG, "image/png", 404), Triple(PNG, "text/html", 404), Triple(PNG, "image/svg+xml", 200))) {
                subTest("path" to path, "ctype" to ctype) { patch(player, "nowArtUrl", sideEffect = zone) {
                    val net = online(data, ctype)
                    net.start()
                    addCleanup { net.stop() }
                    val (got, h, body) = ask("GET", path)
                    assertEqual(got, status)
                    assertEqual(h["X-Content-Type-Options"], "nosniff")
                    if (status == 200) {
                        assertEqual(Pair(h["Content-Type"], body), Pair("image/png", PNG), "what it is, not what its sender says")
                        assertIn("sandbox", h["Content-Security-Policy"])
                    }
                    net.stop()
                } }
            }
        }
    }

    @Test fun test_an_online_picture_is_read_as_its_one_format() {
        assertEqual(listOf(PNG, b("\u00ff\u00d8\u00ff"), b("GIF89a"), b("#EXTM3U"), SVG).map { d -> covers.pictureType(d).second }, listOf("png_pipe", "jpeg_pipe", "gif", "", ""))
    }

    @Test fun test_a_slow_sender_is_let_go_a_slow_reader_is_not() {
        val data = b("x".repeat(8_000_000))
        patch(Handler::class, "timeout", 0.3) { patch(Handler::class, "_get", slowAnswer(data)) {
            val s = socket.createConnection(httpd.serverAddress, timeout = 5)
            addCleanup { s.close() }
            s.sendall(b("GET / HTTP/1.1\u000d\u000a"))
            assertEqual(s.recv(100), b(""), "never finished its request")
            val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 5)
            addCleanup { c.close() }
            c.request("GET", "/")
            val r = c.getresponse()
            time.sleep(1.0)
            assertEqual(len(r.read()), len(data))
        } }
    }
}
