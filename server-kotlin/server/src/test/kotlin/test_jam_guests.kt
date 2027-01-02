/** The guests of a jam at the port for outside (server/door.py GUEST, server/guests.py): what they may ask, what they are told, and that it is nothing else. */
package test_jam_guests

import base.*
import org.junit.Test
import server.*
import server.upnp.device.UpnpError
import test_door.METHODS
import test_door.routes
import testing.*

val JSON = dictOf("Content-Type" to "application/json")
val ROOT = Path(__test__).parent.parent
val KIM = dictOf("address" to "kim@example.com", "profile" to "main", "mark" to "m", "session" to "kims")


open class Guests : test_jam.Jams() {
    lateinit var server: door.DoorServer
    lateinit var log: io.StringIO
    override fun setUp() {
        super.setUp()
        server = door.DoorServer(Pair("127.0.0.1", 0), door::DoorHandler)
        threading.Thread(target = { server.serveForever(0.02) }, daemon = true).start()
        addCleanup { server.serverClose() }
        addCleanup { server.shutdown() }
        val ownDoor = access.ownDoor
        val ownName = access.ownName
        addCleanup { access.ownDoor = ownDoor }
        addCleanup { access.ownName = ownName }
        for (p in listOf(patcher(signin, "byKey",
            { key: Any? -> if (key == "kim") KIM else null }), patcher(signin, "used",
            { session: Any? -> null }), patcher(
            guests, "PATIENCE", 0.05), patcher(
            door, "_guests", door._Lines("requests of guests")), patcher(
            door, "_strangers", door._Lines("requests of people who are not signed in")), patcher(
            door, "_errors", door._Lines("errors")),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        database.rebuildSearchIndex()
        log = io.StringIO()
        val out = patcher(sys, "stdout", log)
        out.start()
        addCleanup { out.stop() }
    }

    fun raw(method: String, path: String, body: Any? = null, secret: String = "", vararg more: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, ByteArray> {
        val until = time.perfCounter() + 2
        while (path.startsWith("/jam/search") && door._heavy._now.isNotEmpty() && time.perfCounter() < until) {
            time.sleep(0.002)  // the search before has its answer a moment before its place is free, and there are two places
        }
        val c = http.client.HTTPConnection(server.serverAddress.first, server.serverAddress.second, timeout = 10)
        val h = dictOf(
            *(if (secret.isNotEmpty()) arrayOf("Cookie" to "${door.PASS}=$secret") else arrayOf()),
            *(if (body != null) JSON.toList().toTypedArray() else arrayOf()), *more,
        )
        try {
            c.request(method, path, if (body == null || body is ByteArray) body else json.dumps(body), h)
            val r = c.getresponse()
            return Triple(r.status, r.headers, r.read())
        } finally {
            c.close()
        }
    }

    fun ask(method: String, path: String, body: Any? = null, secret: String = "", vararg more: Pair<String, Any?>): Pair<Int, Any?> {
        val (status, headers, said) = raw(method, path, body, secret, *more)
        return Pair(status, if ((headers["Content-Type"] ?: "").startsWith("application/json")) json.loads(said) else said)
    }

    fun lea(name: String = "Lea"): String {
        val (status, headers, said) = raw("POST", "/jam/join", dictOf("code" to code(), "name" to name))
        assertEqual(Pair(status, json.loads(said)), Pair(200, dictOf("ok" to true)))
        val cookie = headers["Set-Cookie"]!!
        assertRegex(cookie, """\A${door.PASS}=[\w-]{43}; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=21600\Z""")
        return cookie.partition("=").third.partition(";").first
    }

    fun later(seconds: Double = 2.0) {
        now += seconds
    }

    fun found(secret: String, text: String = "artist"): List<Dict> {
        later()
        val (status, said) = ask("GET", "/jam/search?q=$text", secret = secret)
        assertEqual(status, 200, said)
        return (said as Map<*, *>)["songs"] as List<Dict>
    }

    /** The word for a line of the queue. */
    fun item(at: Int): String {
        return jam._jam!!.words.word("item", pl.queue[at].entry)
    }

    /** The first songs of the library, each with the word that this jam has for it. */
    fun words(): List<String> {
        return songs.map { n -> jam._jam!!.words.word("song", n) }
    }
}


class TheDoor : Guests() {
    @Test fun test_a_pass_opens_nothing_but_the_jams_own_list() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val paths = (
            routes() +
            listOf("/api/albums/1", "/art/0123456789abcdef-300.jpg", "/media/1.flac", "/api/files/1", "/static/js/player.js", "/api/jam", "/auth/me")).toSet()
        for (path in paths.sorted()) {
            for (method in listOf("GET", "POST")) {
                if (Pair(method, path) in listOf(Pair("GET", "/"), Pair("GET", "/api/hello"))) {
                    continue
                }
                val (status, said) = ask(method, path, if (method == "POST") dictOf() else null, lea)
                assertEqual(Pair(status, said), Pair(401, dictOf("error" to "sign in first", "sign_in" to true)), Pair(method, path))
            }
        }
        assertEqual(ask("GET", "/api/hello", secret = lea)[1], dictOf("app" to "wax-player", "api" to 1))
    }

    @Test fun test_whoever_is_signed_in_is_a_guest_like_all_others_there() {
        jam.start(pl, "Sam")
        for (path in listOf("/jam/now", "/jam/search?q=song", "/jam/cover/0123456789abcdef")) {
            assertEqual(raw("GET", path, more = arrayOf("Cookie" to "${door.SESSION}=kim")).first, 401, path)
        }
        patch(invitation, "byKey", sideEffect = AssertionError("a key was looked at")) {
            assertEqual(raw("GET", "/jam/now", more = arrayOf(door.KEY to "x")).first, 401)
        }
    }

    @Test fun test_only_what_is_named_is_answered() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        for (method in METHODS) {
            for (path in listOf("/jamx", "/jam/api/status", "/jam/../api/status", "/jam/%6eow", "/jam//now", "/jam/now/x",
                         "/jam/new", "/jam/page.html", "/jam/font/x.woff2",
                         "/jam/start", "/jam/code", "/jam/away", "/jam/end", "/jam/cover/../../api")) {
                for (secret in listOf("", lea)) {
                    val (status, headers, _) = raw(method, path, dictOf(), secret)
                    assertIn(status, listOf(400, 401), Pair(method, path))
                    assertIsNone(headers["Access-Control-Allow-Origin"])  // any case of its name
                }
            }
        }
        for (method in METHODS.toSet() - setOf("GET", "HEAD")) {
            assertIn(raw(method, "/jam/now", dictOf(), lea).first, listOf(400, 501), method)
        }
        assertEqual(raw("HEAD", "/jam/now", secret = lea).third, b(""))
    }

    @Test fun test_without_the_switch_there_is_no_such_place() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val code = this.code()
        val shut = listOf(patcher(jam, "BUILT", false), patcher(this, "outside", false), patcher(jam, "isOn", { false }))
        for (p in shut) {
            p.start()
            try {
                for (secret in listOf("", lea)) {
                    for ((method, path, body) in listOf(
                        Triple("GET", "/jam", null),
                        Triple("GET", "/jam/now", null),
                        Triple("POST", "/jam/join", dictOf("code" to code, "name" to "Tom")),
                        Triple("GET", "/jam/page.js", null),
                    )) {
                        assertEqual(ask(method, path, body, secret), Pair(401, dictOf("error" to "sign in first", "sign_in" to true)), path)
                    }
                }
            } finally {
                p.stop()
            }
        }
    }

    @Test fun test_the_page_is_the_same_whether_a_jam_runs_or_not() {
        val before = raw("GET", "/jam")
        val wrong = ask("POST", "/jam/look", dictOf("code" to "x".repeat(43)))
        val nobody = ask("GET", "/jam/now", "secret" to "x".repeat(43))
        jam.start(pl, "Sam")
        assertEqual(raw("GET", "/jam").third, before[2])
        assertNotIn(b("Sam"), before[2])
        assertEqual(ask("POST", "/jam/look", dictOf("code" to "x".repeat(43))), wrong)
        assertEqual(Pair(wrong.first, wrong.second["why"]), Pair(403, "code"))
        val old = code()
        jam.newCode()
        assertEqual(ask("POST", "/jam/look", dictOf("code" to old)), wrong)
        assertEqual(ask("GET", "/jam/now", "secret" to "x".repeat(43)), nobody)
        assertEqual(Pair(nobody.first, nobody.second["why"]), Pair(401, "out"))
        assertEqual(ask("POST", "/jam/look", dictOf("code" to code())), Pair(200, dictOf("host" to "Sam")))
    }

    @Test fun test_the_sign_in_page_says_it_while_the_switch_is_on() {
        val said = "and guests of a jam while it runs"
        assertIn(said, (ask("GET", "/auth/").second as ByteArray).decode())
        assertNotIn(said, (ask("GET", "/auth/?why=not_listed").second as ByteArray).decode(), "that page has its own words")
        var page = ""
        patch(jam, "isOn", { false }) {
            page = (ask("GET", "/auth/").second as ByteArray).decode()
        }
        assertNotIn("jam", page)
        assertIn("Only people on the list of this server get in.", page)
    }

    @Test fun test_what_may_run_in_the_page() {
        var (_, headers, page) = raw("GET", "/jam")
        val may = headers["Content-Security-Policy"]!!.split(";").map { d -> d.strip().split(" ", limit = 2) }.associate { (k, v) -> k to v }
        assertEqual(may["default-src"], "'none'")
        assertEqual(Pair(may["script-src"], may["style-src"]), Pair("https://${test_jam.NAME}/jam/page.js", "https://${test_jam.NAME}/jam/page.css"))
        assertEqual(listOf("base-uri", "form-action", "frame-ancestors").map { k -> may[k] }.toSet(), setOf("'none'"))
        assertEqual(Triple(headers["Cache-Control"], headers["Referrer-Policy"], headers["X-Frame-Options"]), Triple("no-store, no-transform", "no-referrer", "DENY"))
        val text = page.decode()
        assertEqual(re.findall("""(?:src|href)="([^"]+)"""", text), listOf("/jam/page.css", "/jam/page.js"))
        assertNotRegex(text, """\son\w+=|style=|<script>""")
        for ((path, kind) in listOf(Pair("/jam/page.js", "text/javascript"), Pair("/jam/page.css", "text/css"), Pair("/jam/font/michroma.woff2", "font/woff2"))) {
            val (status, headers_, body) = raw("GET", path); headers = headers_
            assertEqual(Pair(status, headers["Content-Type"]!!.partition(";").first), Pair(200, kind))
            assertTrue(body)
        }
        val css = raw("GET", "/jam/page.css").third.decode()
        assertEqual(re.findall("""var\((--[\w-]+)\)""", css).toSet() - re.findall("""(--[\w-]+):""", css).toSet(), setOf<Any?>())
        for (name in jam.COLORS) {
            assertIn("data-color=\"$name\"", css)
        }
        assertEqual(re.findall("""url\(([^)]+)\)""", css).toSet(), door.FONTS.keys.map { n -> "/jam/font/$n.woff2" }.toSet())
    }

    @Test fun test_names_and_titles_are_never_read_as_html() {
        val js = (ROOT / "static/guest/page.js").readText()
        assertNotRegex(
            js,
            """(?i)innerHTML|outerHTML|insertAdjacent|document\.write|\beval\b|new Function""" +
            "|srcdoc|DOMParser|setHTML|createContextual|localStorage|sessionStorage|indexedDB",
        )
    }

    @Test fun test_another_website_can_press_nothing() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val word = words()[5]
        for (more in listOf(dictOf("Origin" to "https://bad.example"), dictOf("Sec-Fetch-Site" to "cross-site"), dictOf("Sec-Fetch-Site" to "same-site"))) {
            assertEqual(raw("POST", "/jam/add", dictOf("song" to word), lea, *more.toList().toTypedArray()).first, 403)
            assertEqual(raw("POST", "/jam/leave", dictOf(), lea, *more.toList().toTypedArray()).first, 403)
        }
        for (more in listOf(dictOf("Content-Type" to "text/plain"), dictOf("Content-Type" to "application/x-www-form-urlencoded"))) {
            assertEqual(raw("POST", "/jam/add", dictOf("song" to word), lea, *more.toList().toTypedArray()).first, 400)
        }
        assertEqual(pl.waitingFor(), dictOf())
        assertEqual(raw("POST", "/jam/add", dictOf("song" to word), lea, "Origin" to "https://${test_jam.NAME}").first, 200)
    }

    @Test fun test_what_they_send_is_small_and_plain() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        for (body in listOf(b("[]"), b("{"), b("5"), b("[") * 1000, b("{\u0022song\u0022: \u0022") + b("x") * 1100 + b("\u0022}"), b(""), b("\u00ff\u00fe"))) {
            for (path in listOf("/jam/add", "/jam/join", "/jam/look", "/jam/take", "/jam/leave")) {
                assertEqual(ask("POST", path, body, lea)[0], 400, Pair(path, body.cut(0, 9)))
            }
        }
        for (wrong in listOf(null, 5, "x", true, listOf<Any?>(), dictOf(), songs[0], "\ud800")) {
            assertEqual(ask("POST", "/jam/add", dictOf("song" to wrong), lea).second["why"], "song")
            assertEqual(ask("POST", "/jam/take", dictOf("item" to wrong), lea).second["why"], "item")
            later()
        }
    }
}


class WhatTheyAreTold : Guests() {
    @Test fun test_what_plays_and_waits_field_by_field() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val tom = this.lea("Tom")
        assertEqual(ask("POST", "/jam/add", dictOf("song" to words()[5]), lea).first, 200)
        val (status, s) = ask("GET", "/jam/now", secret = tom)
        assertEqual(status, 200)
        s as Dict
        assertEqual(s.keys, setOf("host", "you", "people", "now", "playing", "next", "may_skip", "ends_in"))
        assertEqual(
            s.list<Dict>("people").cut(0, 2), listOf(dictOf("number" to 0, "name" to "Sam", "letter" to "S", "color" to "host"), dictOf("number" to 1, "name" to "Lea", "letter" to "L", "color" to "straw")),
        )
        assertEqual(listOf(s["host"], s["you"], s["may_skip"], s["playing"]), listOf("Sam", 2, false, true))
        for (line in (listOf(s.dict("now")) + s.list<Dict>("next"))) {
            assertEqual(line.keys, setOf("item", "by", "title", "artist", "cover"))
        }
        assertEqual(s.list<Dict>("next").map { x -> x["by"] }, listOf(1, 0, 0, 0))
        assertEqual(s["next"][0]["title"], database.getTrack(songs[5])!!["title"])
    }

    @Test fun test_nothing_of_the_house_is_in_any_answer() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val said = json.dumps(listOf(ask("GET", "/jam/now", secret = lea), found(lea), ask("POST", "/jam/add", dictOf("song" to words()[1]), lea)))
        val paths = songs.map { n -> database.getTrack(n)!!["path"] }
        for (secret in (paths + listOf(dev.udn, dev.name, "liked", "album_id", "path", "udn", "profile", config.MUSIC_DIR.name + "/"))) {
            assertNotIn(secret, said)
        }
    }

    @Test fun test_a_search() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val found = this.found(lea, "arti")
        assertTrue(found)
        for (s in found) {
            assertEqual(s.keys, setOf("song", "title", "artist", "cover"))
            assertRegex(s.str("song"), """\A[\w-]{16}\Z""")
        }
        assertLessEqual(len(found), guests.MOST_FOUND)
        for (text in listOf("", "a", "%20", "%20%20%20", "%20a%20", "%09%0A", "%C2%A0%C2%A0%C2%A0", "*", "**", "%25%25", "--", "%22%22", "%00", "%00%00")) {
            assertEqual(this.found(lea, text), listOf<Any?>(), text)
        }
        patch(database, "searchTracks", returnValue = listOf<Any?>()) { asked ->
            this.found(lea, "x".repeat(5000))
            assertEqual(asked.callArgs!!.args, listOf("x".repeat(100), 30))
        }
    }

    @Test fun test_no_song_is_told_that_was_not_searched_for() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        later()
        for (path in listOf("/jam/some", "/jam/some?q=artist", "/jam/songs")) {
            val (status, said) = ask("GET", path, secret = lea)
            assertNotEqual(status, 200, path)
            assertNotIn("songs", if (truthy(said)) said else dictOf(), path)
        }
        patch(database, "searchTracks") { asked ->
            for (path in listOf("/jam/search", "/jam/search?q=", "/jam/search?q=%20", "/jam/search?p=artist")) {
                later()
                assertEqual(ask("GET", path, secret = lea), Pair(200, dictOf("songs" to mutableListOf<Any?>())), path)
            }
            asked.assertNotCalled()
        }
        later()
        assertNotIn("songs", ask("GET", "/jam/now", secret = lea).second)
    }

    @Test fun test_whoever_comes_again_and_again_has_an_end() {
        jam.start(pl, "Sam")
        val code = this.code(); var came = 0
        for (_ in 0 until 20) {
            val secret: String
            try {
                secret = jam.join(code, "Lea").first
            } catch (e: jam.Refused) {
                assertEqual(e.why, "later")
                continue
            }
            came += 1
            val again = jam.join(code, "Lea", secret).first
            assertEqual(again, secret, "a good pass is no new guest")
            jam.goes(jam.guest(secret)!!)
        }
        assertEqual(came, jam.MOST_GUESTS)
        later(4.0)
        jam.join(code, "Tom", once = "b".repeat(32))
        jam.join(code, "Tom", once = "b".repeat(32))  // the same page once more
        refuses("later") { jam.join(code, "Kim") }
    }

    @Test fun test_all_guests_together_change_the_queue_only_so_often() {
        jam.start(pl, "Sam")
        val them = listOf("Lea", "Tom", "Kim").map { n -> lea(n) }; val song = words()[4]
        later()
        val said = them.flatMap { who -> (0 until 2).map { _ -> ask("POST", "/jam/add", dictOf("song" to song), who).first } }
        assertEqual(said, List(jam.MOST_CHANGES) { 200 } + listOf(429, 429))
        jam.guest(them[0])!!.adds.left = 2.0
        assertEqual(ask("POST", "/jam/take", dictOf("item" to "x"), them[0])[1]["why"], "later")
    }

    @Test fun test_what_home_is_told_of_the_jam_is_not_told_here() {
        val kim = profiles.add("Kimberley", null, false)
        addCleanup { profiles.remove(kim) }
        jam.start(pl, "Sam")
        pl.queue[1].by = kim
        val lea = this.lea()
        val home = jam.state()
        assertTrue(home.keys.containsAll(listOf("by", "address", "code_seconds", "player")))
        val said = listOf("/jam/now", "/jam/search?q=artist").map { path -> ask("GET", path, secret = lea).second }.toMutableList()
        said.add(ask("POST", "/jam/look", dictOf("code" to code())).second)
        assertFalse(said.any { s -> (s as Map<*, *>).keys.any { it in listOf("by", "address", "code_seconds", "player") } })
        val text = json.dumps(said)
        for (secret in listOf(code(), home["address"], profiles.MAIN, kim, "Kimberley", dev.name)) {
            assertNotIn(secret, text)
        }
    }

    @Test fun test_a_cover_only_of_what_they_were_shown() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val tom = this.lea("Tom")
        val hash = "0123456789abcdef"
        val word = jam._jam!!.words.word("cover", hash)
        val song = jam._jam!!.words.word("song", songs[0])
        patch(art, "artPath", sideEffect = { name: Any? -> if (name == "$hash-300.jpg") ROOT / "static/icon.svg" else null }) {
            assertEqual(raw("GET", "/jam/cover/$word", secret = tom).first, 200)
            for (wrong in listOf(hash, song, "x".repeat(16))) {
                assertEqual(raw("GET", "/jam/cover/$wrong", secret = lea).first, 409, wrong)
            }
            assertEqual(raw("GET", "/jam/cover/$word").first, 401)
            jam.end()
            jam.start(pl, "Sam")
            assertEqual(raw("GET", "/jam/cover/$word", secret = this.lea()).first, 409, "a word is for one jam")
        }
    }

    @Test fun test_the_covers_of_what_plays_and_waits() {
        val c = database.conn()
        c.execute("UPDATE albums SET art_hash = '0123456789abcdef'")
        c.commit()
        addCleanup { database.conn().execute("UPDATE albums SET art_hash = ''"); database.conn().commit() }
        jam.start(pl, "Sam")
        val lea = this.lea()
        val s = ask("GET", "/jam/now", secret = lea).second
        for (word in listOf(s["now"]["cover"], s["next"][0]["cover"], found(lea)[0]["cover"])) {
            assertEqual(jam._jam!!.words.of("cover", word as String), "0123456789abcdef")
        }
    }

    @Test fun test_words_go_but_those_of_the_queue_stay() {
        val words = jam.Words()
        patch(jam, "MOST_WORDS", 5) {
            val kept = words.word("cover", "a"); val old = words.word("song", 1)
            words.keep(mutableSetOf(kept))
            for (n in 2 until 12) {
                words.word("song", n)
            }
            assertEqual(listOf(words.of("cover", kept), words.of("song", old), len(words._of), len(words._word)), listOf("a", null, 5, 5))
            assertEqual(words.word("cover", "a"), kept)
        }
    }

    @Test fun test_private_listening_and_podcasts() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        ask("POST", "/jam/add", dictOf("song" to words()[5]), lea)
        var s: Any? = null
        patch(player, "_incognito", { who: Any? -> who == profiles.MAIN }) {
            later()
            s = ask("GET", "/jam/now", secret = lea).second
        }
        assertEqual(listOf(s["now"], s["next"][1]).map { x -> Triple(x["title"], x["artist"], x["cover"]) }, List(2) { Triple("A song", "", "") })
        assertEqual(s["next"][0]["title"], database.getTrack(songs[5])!!["title"], "what a guest added is theirs to see")
        patch(
            podcasts, "isOne", { n: Any? -> n == songs[0] }) { patch(database, "getTrack", sideEffect =
            { n: Any? -> dictOf("title" to "T", "artist" to "", "album_id" to 0) }) {
            later()
            s = ask("GET", "/jam/now", secret = lea).second
        } }
        assertEqual(Triple(s["now"]["title"], s["now"]["artist"], s["now"]["cover"]), Triple("A podcast", "", ""))
    }

    @Test fun test_the_devices_own_music() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        pl.external = true
        later()
        val s = ask("GET", "/jam/now", secret = lea).second
        assertEqual(Triple(s["now"]["title"], s["now"]["item"], s["next"]), Triple("Something else plays", "", listOf<Any?>()))
    }

    @Test fun test_a_busy_player_keeps_nobody_waiting() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val before = ask("GET", "/jam/now", secret = lea).second
        val held = threading.Event(); val done = threading.Event()

        fun hold() {
            pl.lock.hold {
                held.set()
                done.wait(5)
            }
        }

        val t = threading.Thread(target = { hold() })
        t.start()
        held.wait(5)
        later()
        assertEqual(ask("GET", "/jam/now", secret = lea).second["next"], before["next"])
        done.set()
        t.join()
    }

    @Test fun test_a_change_is_seen_at_once_and_a_busy_player_shows_what_was() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val tom = this.lea("Tom")
        ask("GET", "/jam/now", secret = tom)
        patch(guests, "_look", wraps = original(guests, "_look")) { looks ->
            for (_ in 0 until 3) {
                ask("GET", "/jam/now", secret = tom)
            }
            assertEqual(looks.callCount, 0, "one look a second for all of them")
        }
        val item = ask("POST", "/jam/add", dictOf("song" to words()[4]), lea).second["item"]
        assertIn(item, items(ask("GET", "/jam/now", secret = tom).second["next"]).map { x -> x["item"] })
        val before = ask("GET", "/jam/now", secret = tom).second
        jam._jam!!.changes += 1
        patch(player, "inTurns", { listOf<player.Player>() }) {  // on its way to another device
            assertEqual(ask("GET", "/jam/now", secret = tom).second["next"], before["next"])
        }
        guests._looking.hold {  // another guest's request looks just now
            assertEqual(ask("GET", "/jam/now", secret = tom).second["next"], before["next"])
        }
        val real = original(guests, "_look")

        fun look(j: Any?, pl: Any?): Any? {
            val seen = real(j, pl)
            (j as jam.Jam).changes += 1  // somebody adds a song before it is written down
            return seen
        }

        patch(guests, "_look", sideEffect = ::look) { looks ->
            ask("GET", "/jam/now", secret = tom)
            ask("GET", "/jam/now", secret = tom)
            assertEqual(looks.callCount, 2, "what was seen before a change is not taken for what is")
        }
    }

    @Test fun test_a_long_queue_and_a_browser() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        patch(guests, "MOST_NEXT", 2) {
            later()
            assertEqual(len(ask("GET", "/jam/now", secret = lea).second["next"]), 2)
        }
        patch(browser, "isBrowser", returnValue = true) {
            later()
            assertEqual(ask("GET", "/jam/now", secret = lea).second["now"], null)
        }
    }

    @Test fun test_private_listening_of_another_person_at_home() {
        jam.start(pl, "Sam")
        pl.queue[2].by = "kim"
        patch(profiles, "chosen", { p: Any? -> p }) {
            for (who in listOf("kim", profiles.MAIN)) {
                patch(player, "_incognito", { p: Any? -> p == who }) {
                    assertTrue(pl.privateFor(profiles.MAIN), who)
                }
            }
            patch(player, "_incognito", { p: Any? -> p == "kim" }) {
                pl.queue.removeAt(2)
                assertFalse(pl.privateFor(profiles.MAIN))
            }
            for (e in pl.queue) {
                e.by = "kim"
            }
            patch(player, "_incognito", { p: Any? -> p == profiles.MAIN }) {
                assertTrue(pl.privateFor(profiles.MAIN), "whoever started the jam")
            }
        }
    }

    @Test fun test_an_error_says_nothing_of_itself() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        patch(guests, "now", sideEffect = RuntimeError("/volume1/secret")) {
            assertEqual(ask("GET", "/jam/now", secret = lea), Pair(500, dictOf("error" to "server error")))
        }
        assertNotIn("secret", log.getvalue())
        assertIn("RuntimeError", log.getvalue())
    }
}


class WhatTheyDo : Guests() {
    @Test fun test_join_again_is_the_same_guest() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        for (name in listOf("Lea B", "Lea C")) {
            val (status, said) = ask("POST", "/jam/join", dictOf("code" to "", "name" to name), lea)
            assertEqual(Pair(status, said), Pair(200, dictOf("ok" to true)))
        }
        assertEqual(jam.state().list<Dict>("guests").map { g -> g["name"] }, listOf("Lea C"))
        assertEqual(ask("POST", "/jam/join", dictOf("code" to code(), "name" to "‮")).second["why"], "name")
    }

    @Test fun test_a_stranger_does_not_wait_behind_the_host() {
        jam.start(pl, "Sam")
        jam._changing.hold {  // the host's device takes its time
            assertEqual(ask("POST", "/jam/join", dictOf("code" to "x".repeat(43), "name" to "Tom"))[1]["why"], "code")
        }
    }

    @Test fun test_add_and_take_back() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val tom = this.lea("Tom")
        val words = this.words()
        val (_, one) = ask("POST", "/jam/add", dictOf("song" to words[4]), lea)
        val (_, two) = ask("POST", "/jam/add", dictOf("song" to words[5]), tom)
        assertEqual(pl.waitingFor(), mutableMapOf(1 to 1, 2 to 1))
        assertEqual(ask("POST", "/jam/take", dictOf("item" to one["item"]), tom)[1]["why"], "item", "only their own")
        assertEqual(ask("POST", "/jam/take", dictOf("item" to item(0)), lea)[1]["why"], "item")
        assertEqual(ask("POST", "/jam/take", dictOf("item" to two["item"]), tom)[1]["why"], "later", "each one may reach the device")
        later()
        assertEqual(ask("POST", "/jam/take", dictOf("item" to two["item"]), tom), Pair(200, dictOf("ok" to true)))
        assertEqual(pl.waitingFor(), mutableMapOf(1 to 1))
        assertEqual(jam.state().list<Dict>("guests")[0]["added"], 1)
    }

    @Test fun test_so_many_and_so_quick() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val word = words()[4]
        val answers = (0 until 3).map { _ -> ask("POST", "/jam/add", dictOf("song" to word), lea).first }
        assertEqual(answers, listOf(200, 200, 429))
        for (_ in 0 until 8) {
            later()
            assertEqual(ask("POST", "/jam/add", dictOf("song" to word), lea).first, 200)
        }
        later()
        assertEqual(ask("POST", "/jam/add", dictOf("song" to word), lea)[1]["why"], "many")
    }

    @Test fun test_searches_have_a_limit_for_each_and_for_all() {
        jam.start(pl, "Sam")
        val them = listOf("Lea", "Tom", "Mia").map { n -> lea(n) }
        later()
        val each = them.map { s -> (0 until 4).map { _ -> ask("GET", "/jam/search?q=so", secret = s).first } }
        assertEqual(each, listOf(listOf(200, 200, 200, 429), listOf(200, 200, 200, 429), List(4) { 429 }))
    }

    @Test fun test_all_guests_are_one_in_the_doors_counts() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        for (_ in 0 until door.MOST_GUESTS) {
            assertTrue(door._answers.enter(door.GUESTS, door.MOST_GUESTS))
        }
        try {
            assertEqual(ask("GET", "/jam/now", secret = lea).first, 503)
            assertEqual(raw("GET", "/auth/me", more = arrayOf("Cookie" to "${door.SESSION}=kim")).first, 200, "the house has room")
        } finally {
            for (_ in 0 until door.MOST_GUESTS) {
                door._answers.leave(door.GUESTS)
            }
        }
        assertEqual(ask("GET", "/jam/now", secret = lea).first, 200)
    }

    @Test fun test_skip() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val plays = item(0)
        assertEqual(ask("POST", "/jam/skip", dictOf("item" to plays), lea)[1]["why"], "skip")
        jam.letSkip(true)
        assertEqual(ask("POST", "/jam/skip", dictOf("item" to item(1)), lea)[1]["why"], "skip")
        assertEqual(ask("POST", "/jam/skip", dictOf("item" to plays), lea), Pair(200, dictOf("ok" to true)))
        assertEqual(pl.index, 1)
        pl.pollOnce()
        val second = item(1)
        assertEqual(ask("POST", "/jam/skip", dictOf("item" to second), lea)[1]["why"], "skip", "once in 10 seconds, all together")
        later(11.0)
        pl.transport = "PAUSED_PLAYBACK"
        assertEqual(ask("POST", "/jam/skip", dictOf("item" to second), lea)[1]["why"], "skip")
        pl.transport = "PLAYING"
        assertEqual(ask("POST", "/jam/skip", dictOf("item" to second), lea)[0], 200)
    }

    @Test fun test_a_skip_is_never_stronger_than_stop_or_pause() {
        jam.start(pl, "Sam")
        jam.letSkip(true)
        pl.pollOnce()
        var plays = 0L
        var number = 0
        for (press in listOf("stop", "pause")) {
            plays = pl.queue[pl.index].entry; val before = pl.index
            number = pl._hold()  // pressed; the device has not heard of it yet
            assertFalse(pl.guestSkips(plays), press)
            assertEqual(Pair(pl._commands, pl.index), Pair(number, before), "and it is still the last word")
        }
        pl.resume()
        pl.transport = "PLAYING"
        pl.external = true
        assertFalse(pl.guestSkips(plays), "other music is not theirs")
        pl.external = false
        number = pl._commands
        assertTrue(pl.guestSkips(plays))
        assertGreater(pl._commands, number, "a Play that is still tried again for the song before is over")
    }

    @Test fun test_asked_twice_to_join_is_one_guest() {
        jam.start(pl, "Sam")
        val body = dictOf("code" to code(), "name" to "Lea", "once" to "a".repeat(32))
        val (first, second) = (0 until 2).map { _ -> raw("POST", "/jam/join", body).second["Set-Cookie"]!!.split("=")[1].split(";")[0] }
        assertEqual(Triple(len(jam.state()["guests"]), jam.guest(first), jam.guest(second)!!.name), Triple(1, null, "Lea"))
        raw("POST", "/jam/join", dictOf(*body.toList().toTypedArray(), "once" to "b".repeat(32)))
        for (odd in listOf("short", 5, null, listOf("a".repeat(32)), "\ud800".repeat(32))) {
            raw("POST", "/jam/join", dictOf(*body.toList().toTypedArray(), "once" to odd))
        }
        assertEqual(len(jam.state()["guests"]), 7)
        assertEqual(ask("POST", "/jam/join", dictOf(*body.toList().toTypedArray(), "code" to "x".repeat(43)))[1]["why"], "code")
    }

    @Test fun test_a_code_that_ends_while_they_wait() {
        jam.start(pl, "Sam")
        val code = this.code()
        patch(jam, "comesIn", sideEffect = listOf(jam.comesIn(code), jam.Refused("code"))) {
            refuses("code") { jam.join(code, "Tom") }
        }
        assertEqual(jam.state()["guests"], listOf<Any?>())
    }

    @Test fun test_a_player_that_is_tested_takes_nothing() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        for (name in listOf("testing", "calibrating")) {
            patch(pl, camel(name), true) {
                assertEqual(ask("POST", "/jam/add", dictOf("song" to words()[4]), lea)[1]["why"], "song")
            }
        }
        val g_ = jam.guest(lea)
        jam.sendAway(1)
        refuses("out") { jam.of(g_!!) }
    }

    @Test fun test_the_door_counts_guests_apart() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        patch(server, "guest", wraps = original(server, "guest")) { counted ->
            ask("GET", "/jam/now", secret = lea)
            ask("GET", "/jam/now", secret = "x".repeat(43))
            assertEqual(counted.callCount, 1)
        }
        // stand-ins for connections: never opened to anything
        val (a, b_, c, d) = List(4) { socket.socket() }.also { made -> addCleanup { made.forEach { it.close() } } }
        patch(server, "_guests", mutableSetOf(a, b_)) { patch(server, "_open", mutableMapOf<socket.socket, Double?>(a to 9.0, b_ to 9.0, c to 9.0)) {
            patch(door, "MOST_COMING", 2) { patch(handler.Server::class, "processRequest") { let ->
                server.processRequest(d, Pair("", 0))
                assertTrue(let.called, "two guests and one stranger are one stranger")
            } }
        } }
        patch(door._heavy, "enter", returnValue = false) { heavy ->
            later()
            assertEqual(ask("GET", "/jam/search?q=artist", secret = lea).first, 503)
            heavy.assertCalledWith(door.GUESTS, door.MOST_GUESTS_HEAVY)
        }
        for (_ in 0 until 4) {
            door._joining.enter()
        }
        assertEqual(ask("POST", "/jam/look", dictOf("code" to code())).first, 429)
        for (_ in 0 until 4) {
            door._joining.leave()
        }
    }

    @Test fun test_the_log_has_an_end() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        patch(door, "MOST_LINES", 3) {
            for (_ in 0 until 8) {
                ask("POST", "/jam/take", dictOf("item" to "x"), lea)
            }
            assertLessEqual(log.getvalue().count("/jam/take"), 3)
            patch(guests, "now", sideEffect = RuntimeError()) {
                for (_ in 0 until 8) {
                    ask("GET", "/jam/now", secret = lea)
                }
            }
            assertEqual(log.getvalue().count("an error"), 3)
        }
    }

    @Test fun test_leave() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val tom = this.lea("Tom"); val code = this.code()
        ask("POST", "/jam/add", dictOf("song" to words()[4]), lea)
        val (status, headers, _) = raw("POST", "/jam/leave", dictOf(), lea)
        assertEqual(Pair(status, "Max-Age=0" in headers["Set-Cookie"]!!), Pair(200, true))
        assertEqual(Pair(pl.waitingFor(), this.code()), Pair(dictOf(), code))
        assertNotIn(1, items(ask("GET", "/jam/now", secret = tom).second["next"]).map { x -> x["by"] }, "at once")
        assertEqual(ask("GET", "/jam/now", secret = lea).first, 401)
        assertEqual(ask("GET", "/jam/now", secret = tom).first, 200)
    }

    @Test fun test_after_the_end_and_after_being_sent_away() {
        jam.start(pl, "Sam")
        val lea = this.lea(); val tom = this.lea("Tom"); val word = words()[4]
        jam.sendAway(1)
        val jam_ = jam._jam; val all_ =
            listOf(
                Triple("GET", "/jam/now", null),
                Triple("GET", "/jam/search?q=song", null),
                Triple("POST", "/jam/add", dictOf("song" to word)),
                Triple("POST", "/jam/take", dictOf("item" to 1)),
                Triple("POST", "/jam/leave", dictOf()),
            )
        for ((method, path, body) in all_) {
            val (status, said) = ask(method, path, body, lea)
            assertEqual(Pair(status, said["why"]), Pair(401, "away"), path)
        }
        assertEqual(ask("GET", "/jam/now", "secret" to "x".repeat(43))[1]["why"], "out", "a stranger hears nothing of it")
        assertIs(jam._jam, jam_)
        jam.end()
        assertEqual(ask("GET", "/jam/now", secret = lea).second["why"], "out")
        for ((method, path, body) in all_) {
            assertEqual(ask(method, path, body, tom).first, 401, path)
        }
        assertEqual(pl.waitingFor(), dictOf())
    }

    @Test fun test_the_log() {
        jam.start(pl, "Samantha")
        val lea = this.lea("Leandra")
        val code = this.code(); val word = jam._jam!!.words.word("cover", "0123456789abcdef")
        ask("GET", "/jam/now", secret = lea)
        found(lea, "whatisearch")
        ask("GET", "/jam/cover/$word", secret = lea)
        ask("GET", "/jam/x$word?$code", secret = lea)
        val said = log.getvalue()
        for (secret in listOf(lea, code, word, "Leandra", "Samantha", "whatisearch")) {
            assertNotIn(secret, said.replace("/jam/x$word", ""))
        }
        assertIn("somebody joined the jam", said)
        assertNotIn("/jam/now", said, "each of them asks it every few seconds")
    }
}


class WhenSomethingIsNotThere : Guests() {
    @Test fun test_a_song_that_left_the_library_is_named_as_no_song() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val s = patch(database, "getTrack", returnValue = null) {
            guests.now(lea)
        }
        assertEqual(Triple(s["now"]["title"], s["now"]["artist"], s["now"]["cover"]), Triple("A song", "", ""))
        assertEqual(s["next"].map { x -> x["title"] }.toMutableSet(), mutableSetOf("A song"))
    }

    @Test fun test_a_cover_has_a_word_only_where_there_is_one() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val track = dictOf("title" to "T", "artist" to "A", "album_id" to 1)
        val getTrack = patcher(database, "getTrack", returnValue = track)
        getTrack.start()
        addCleanup { getTrack.stop() }
        val word = patch(database, "query", returnValue = mutableListOf(dictOf("art_hash" to "0123456789abcdef"))) {
            guests.now(lea)["now"]["cover"]
        }
        assertEqual(jam._jam!!.words.of("cover", word), "0123456789abcdef")
        later()
        patch(database, "query", returnValue = mutableListOf<Any?>()) {
            assertEqual(guests.now(lea)["now"]["cover"], "")
        }
    }

    @Test fun test_a_line_of_the_queue_without_title_or_artist_has_empty_words() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val s = patch(database, "getTrack", returnValue = dictOf("title" to null, "artist" to null, "album_id" to 1)) {
            guests.now(lea)
        }
        assertEqual(Pair(s["now"]["title"], s["now"]["artist"]), Pair("", ""))
    }

    @Test fun test_a_first_look_does_not_wait_long_for_another_one() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        guests._looking.hold { patch(guests, "_look", sideEffect = AssertionError("it looked")) {
            assertEqual(Pair(guests.now(lea)["now"], guests.now(lea)["next"]), Pair(null, listOf<Any?>()))
        } }
    }

    @Test fun test_a_song_without_title_artist_or_cover_is_found_with_empty_words() {
        jam.start(pl, "Sam")
        val bare = mutableListOf(dictOf("id" to songs[0], "title" to null, "artist" to null, "art_hash" to null))
        val song = patch(database, "searchTracks", returnValue = bare) {
            guests.search(jam._jam!!, "so").list<Any?>("songs")[0]
        }
        assertEqual(Triple(song["title"], song["artist"], song["cover"]), Triple("", "", ""))
    }

    @Test fun test_a_queue_with_no_device_to_play_on_shows_nothing() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val s = patch(pl, "device", null) {
            guests.now(lea)
        }
        assertEqual(Triple(s["now"], s["playing"], s["next"]), Triple(null, false, listOf<Any?>()))
    }

    @Test fun test_an_empty_queue_has_no_song_that_plays() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val s = patch(pl, "queue", mutableListOf<player.Entry>()) { patch(pl, "index", -1) {
            guests.now(lea)
        } }
        assertEqual(Pair(s["now"], s["next"]), Pair(null, listOf<Any?>()))
        later()
        patch(pl, "index", len(pl.queue)) {
            assertIsNone(guests.now(lea)["now"], "past the last one")
        }
    }

    @Test fun test_while_the_queue_is_on_its_way_the_last_look_is_shown() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        patch(player, "inTurns", { listOf<player.Player>() }) {
            assertEqual(guests.now(lea)["next"], listOf<Any?>(), "and nothing before a first look")
        }
        val before = guests.now(lea)
        later()
        patch(player, "inTurns", { listOf<player.Player>() }) {
            assertEqual(guests.now(lea)["next"], before["next"])
            for ((why, what, said) in listOf(Triple("song", guests::add, words()[4]), Triple("item", guests::take, item(1)), Triple("skip", guests::skip, item(0)))) {
                refuses(why) { what(lea, said) }
            }
        }
        assertEqual(pl.waitingFor(), dictOf())
    }

    @Test fun test_a_busy_player_is_not_waited_for_long() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val before = guests.now(lea)
        later()
        pl.queue.removeLast()
        val held = threading.Event(); val go = threading.Event()

        fun hold() {
            pl.lock.hold {
                held.set()
                go.wait(3)
            }
        }

        val busy = threading.Thread(target = { hold() })
        busy.start()
        try {
            held.wait(3)
            assertEqual(guests.now(lea)["next"], before["next"])
        } finally {
            go.set()
            busy.join()
        }
        assertEqual(len(guests.now(lea)["next"]), len(before["next"]) - 1)
    }

    @Test fun test_a_second_guest_does_not_wait_while_the_first_one_looks() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        val before = guests.now(lea)
        later()
        guests._looking.hold { patch(guests, "_look", sideEffect = AssertionError("it looked")) {
            assertEqual(guests.now(lea)["next"], before["next"])
        } }
    }

    @Test fun test_a_song_that_cannot_be_added_says_so() {
        jam.start(pl, "Sam")
        val lea = jam.guest(this.lea())!!
        refuses("song") { guests.add(lea, jam._jam!!.words.word("song", 999999)) }
        assertEqual(Pair(pl.waitingFor(), lea.added), Pair(dictOf(), 0))
    }

    @Test fun test_a_skip_that_the_device_refuses_does_not_count() {
        jam.start(pl, "Sam")
        jam.letSkip(true)
        val lea = jam.guest(this.lea())!!
        val plays = item(0)
        patch(pl, "guestSkips", sideEffect = UpnpError("no")) {
            refuses("skip") { guests.skip(lea, plays) }
        }
        assertEqual(guests.skip(lea, plays), dictOf("ok" to true), "the next one does not wait for it")
    }

    @Test fun test_a_skip_of_a_word_that_is_none_does_nothing() {
        jam.start(pl, "Sam")
        jam.letSkip(true)
        val lea = jam.guest(this.lea())!!
        refuses("skip") { guests.skip(lea, "no such line") }
        assertEqual(Pair(pl.index, jam._jam!!.skipped), Pair(0, float("-inf")))
    }
}


class WhatGoesWrongAtTheDoor : Guests() {
    @Test fun test_what_a_guest_sends_must_be_small_and_an_object() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        val big = json.dumps(dictOf("song" to "x".repeat(door.MOST_FROM_GUEST))).encode()
        for ((body, more) in listOf(Pair(b("{"), dictOf()), Pair(b("[1]"), dictOf()), Pair(b("[".repeat(900)), dictOf()), Pair(big, dictOf()), Pair(b("{}"), dictOf("Content-Type" to "text/plain")))) {
            val (status, said) = ask("POST", "/jam/add", body, lea, *more.pairs)
            assertEqual(Pair(status, said["why"]), Pair(400, "asked"), body.cut(0, 20))
        }
        assertEqual(pl.waitingFor(), dictOf())
    }

    @Test fun test_who_left_meanwhile_gets_nothing_and_no_line_in_the_log() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        patch(guests, "now", sideEffect = OSError("gone")) { assertRaises<http.client.RemoteDisconnected> {
            raw("GET", "/jam/now", secret = lea)
        } }
        assertNotIn("an error", log.getvalue())
    }

    @Test fun test_an_error_after_the_answer_began_is_not_answered_twice() {
        jam.start(pl, "Sam")
        val lea = this.lea()

        var called = 0
        fun half(handler: door.DoorHandler, data: Any?, status: Any?, tagged: Any?, headers: Any?): Any? {
            called += 1
            handler.sendResponse(200)
            handler.sendHeader("Content-Length", "0")
            handler.endHeaders()
            throw RuntimeError()
        }

        patch(door.DoorHandler::class, "sendJson", ::half) { _ ->
            assertEqual(raw("GET", "/jam/now", secret = lea)[0], 200)
        }
        assertEqual(called, 1)
    }

    @Test fun test_the_log_says_once_who_came_new() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        ask("POST", "/jam/join", dictOf("code" to "", "name" to "Lea B"), lea)
        assertEqual(log.getvalue().count("somebody joined the jam"), 1)
    }
}


class TheQueueRanOut : Guests() {
    fun ranOut(ago: Double = 60.0): String {
        jam.start(pl, "Sam")
        val lea = this.lea()
        pl.index = len(pl.queue) - 1
        pl.lock.hold {
            pl.devStop()
        }
        later(ago)
        return lea
    }

    fun adds(lea: String): Boolean {
        assertEqual(ask("POST", "/jam/add", dictOf("song" to words()[4]), lea).first, 200)
        return pl.queue[pl.index].track == songs[4] && !pl.ended
    }

    @Test fun test_a_song_starts_it_again() {
        assertTrue(adds(ranOut()))
    }

    @Test fun test_not_after_a_while() {
        val lea = ranOut(player.STARTS_AGAIN + 1.0)
        assertFalse(adds(lea))
        later()
        val s = ask("GET", "/jam/now", secret = lea).second
        assertEqual(Triple(s["now"], s["playing"], len(s["next"])), Triple(null, false, 1))
    }

    @Test fun test_not_when_the_sleep_timer_ended_it_nor_after_a_file_that_could_not_be_had() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        pl.index = len(pl.queue) - 1
        pl.sleep.set(after = "track")
        pl.lock.hold {
            pl.devStop()
        }
        assertEqual(pl._ranOut, 0.0)
        assertFalse(adds(lea))
    }

    @Test fun test_not_a_second_time_while_the_music_plays() {
        val lea = ranOut()
        assertTrue(adds(lea))
        patch(pl, "_playAt", sideEffect = AssertionError("it plays already")) {
            later()
            assertEqual(ask("POST", "/jam/add", dictOf("song" to words()[5]), lea).first, 200)
        }
    }

    @Test fun test_not_when_pause_is_pressed_as_the_last_song_ends() {
        jam.start(pl, "Sam")
        val lea = this.lea()
        pl.index = len(pl.queue) - 1
        pl._hold()
        pl.lock.hold {
            pl.devStop()  // the end is seen after the press
        }
        assertFalse(adds(lea))
    }

    @Test fun test_not_after_the_radio() {
        val lea = ranOut()
        val radio = dictOf("TrackURI" to "http://radio.example/live", "RelTime" to "0:00:10", "TrackDuration" to "0:00:00", "TrackMetaData" to "")
        val real = original(dev, "call")

        fun heard(service: Any?, a: Any?, vararg said: Pair<String, Any?>): Any? {
            val out = (real(service, a, said) as Map<*, *>).entries.associate { (k, v) -> k as String to v as String }.toMutableMap()
            if (a == "GetPositionInfo") out.putAll(radio.mapValues { it.value as String })
            return out
        }

        patch(dev, "call", ::heard) {
            dev.transport = "PLAYING"
            pl.pollOnce()
            assertTrue(pl.external)
        }
        pl.external = false  // turned off at the device
        assertFalse(adds(lea))
    }

    @Test fun test_a_player_that_takes_the_jam_over_forgets_its_own_end() {
        val lea = ranOut()
        pl.stop()
        val there = player.Player(null, poll = false)
        there.device = dev; there.ended = true; there._ranOut = now
        pl.lock.hold { there.lock.hold {
            there._takeOver(pl._handOver())
        } }
        assertEqual(Pair(there._ranOut, there._silenced > 0), Pair(now - 60, true), "the jam's own end came along, and so did Stop")
        patch(player, "inTurns", { listOf(there) }) {
            assertEqual(ask("POST", "/jam/add", dictOf("song" to words()[4]), lea).first, 200)
        }
        assertTrue(there.ended)
    }

    @Test fun test_not_when_somebody_pressed_stop_or_pause_since() {
        for (press in listOf("stop", "pause")) {
            val lea = ranOut()
            if (press == "stop") pl.stop() else pl.pause()
            assertFalse(adds(lea), press)
            jam.end()
            pl.playTracks(songs.cut(0, 4))
        }
    }

    @Test fun test_not_while_it_sleeps_or_plays_something_else() {
        for ((name, value) in listOf(Pair("external", true), Pair("standby", true), Pair("_slept", Pair(1, 0.0)))) {
            val lea = ranOut()
            patch(pl, name, value) {
                assertFalse(adds(lea), name)
            }
            jam.end()
            pl.playTracks(songs.cut(0, 4))
        }
    }

    @Test fun test_not_after_an_end_before_the_jam() {
        pl.index = len(pl.queue) - 1
        pl.lock.hold {
            pl.devStop()
        }
        jam.start(pl, "Sam")
        assertFalse(adds(lea()))
    }
}
