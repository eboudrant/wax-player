/** Discogs (server/discogs.py) against a pretend Discogs on localhost: token, matching, links, covers, rate limit. */
package test_discogs

import base.*
import fake_services.Services
import fake_services.leadsTo
import fake_services.reply
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var TOKEN = "fakeTokenFakeTokenFakeToken1234"
val IMG = "https://i.discogs.com/fake"


/** What stands for the search: the words of the question, what is found. */
fun search(found: (Map<String, String>) -> Any?): (Map<String, String>) -> Any? = found


class FakeDiscogs : http.server.BaseHTTPRequestHandler() {
    companion object {
        @Volatile lateinit var d: Dict  // the state, set per test
    }

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        val url = urllib.parse.urlparse(path)
        val params = urllib.parse.parseQsl(url.query).toMap()
        (d["asked"] as MutableList<Any?>).add(Pair(url.path, params))
        if (truthy(d["redirect"]) && url.path != "/elsewhere") {
            sendResponse(302)
            sendHeader("Location", "/elsewhere")
            endHeaders()
            return
        }
        if (url.path == "/elsewhere") {
            d["elsewhere_auth"] = headers["Authorization"]
            return _send(200, dictOf())
        }
        if (truthy(d["status"])) {
            return _send(d["status"], dictOf("message" to "no"))
        }
        if (headers["Authorization"] != "Discogs token=$TOKEN") {
            return _send(401, dictOf("message" to "You must authenticate to access this resource."))
        }
        if (url.path == "/oauth/identity") {
            return _send(200, dictOf("id" to 1, "username" to "example_listener"))
        }
        if (url.path == "/database/search") {
            return _send(200, dictOf("results" to (d["search"] as (Map<String, String>) -> Any?)(params)))
        }
        val body = (d["pages"] as Map<*, *>)[url.path]
        _send(if (truthy(body)) 200 else 404, if (truthy(body)) body else dictOf("message" to "not found"))
    }

    fun _send(status: Any?, body: Any?) {
        val data = json.dumps(body).encode()
        sendResponse(long(status).toInt())
        sendHeader("Content-Type", "application/json")
        sendHeader("X-Discogs-Ratelimit-Remaining", str(d["remaining"] ?: 59))
        sendHeader("Content-Length", str(len(data)))
        endHeaders()
        wfile.write(data)
    }
}


class DiscogsTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var d: Dict
    lateinit var c: sqlite3.Connection
    companion object {
        lateinit var fake: http.server.ThreadingHTTPServer
        lateinit var app: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            fake = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::FakeDiscogs)
            app = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            for (s in listOf(fake, app)) {
                threading.Thread(target = { s.serveForever() }, daemon = true).start()
            }
            base = "http://127.0.0.1:${s(app.serverAddress[1])}"
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            for (s in listOf(fake, app)) {
                s.shutdown()
                s.serverClose()
            }
        }
    }

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        for ((target, name, value) in listOf(
            Triple(config, "DATA_DIR", root),
            Triple(config, "ART_DIR", root / "art"),
            Triple(config, "METADATA_ONLINE", true),
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"),
            Triple(discogs, "API", "http://127.0.0.1:${s(fake.serverAddress[1])}"),
            Triple(discogs, "request_pass", { }),
            Triple(discogs, "_refused", false),
        )) {
            val p = patcher(target, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        (root / "art").mkdir()
        discogs._sent.clear()
        discogs._hold.putAll(mapOf("all" to 0.0, "background" to 0.0))
        FakeDiscogs.d = dictOf("asked" to mutableListOf<Any?>(), "pages" to dictOf(), "search" to search { listOf<Any?>() }); d = FakeDiscogs.d
        c = database.connect(root / "library.db")
    }

    fun album(title: String = "The Fake Album", artist: String = "Test Artist", folder: String = "", year: Int = 0, info: Any? = null): Any? {
        val key = "$folder\u001f$title"
        c.execute("INSERT INTO albums (key, title, artist, folder, year, added_at) VALUES (?, ?, ?, ?, ?, 1)", key, title, artist, folder, year)
        c.commit()
        if (info != null) {
            metadata.store(key, info as Dict)
        }
        return database.query("SELECT * FROM albums WHERE key = ?", key)[0]
    }

    fun asked() = d["asked"] as MutableList<Any?>

    fun connect() {
        discogs.setToken(TOKEN)
        asked().clear()
    }

    // ── the token ──

    @Test fun test_token_checked_kept_private_and_never_shown() {
        assertFalse(discogs.enabled())
        assertRaises<ValueError> {
            discogs.setToken("short")
        }
        assertRaises<ValueError> {
            discogs.setToken("$TOKEN\r\nX-Other: 1")  // nothing but a token goes into the header
        }
        assertEqual(d["asked"], listOf<Any?>())
        assertRaisesRegex<ValueError>("refused") {
            discogs.setToken("anotherTokenanotherToken12345")
        }
        assertFalse(discogs.configured())
        discogs.setToken("  $TOKEN\n")  // as pasted
        val f = config.DATA_DIR / "discogs.json"
        assertEqual(f.stat().stMode and "777".toInt(8), "600".toInt(8))
        val s = discogs.state()
        assertEqual(Triple(s["configured"], s["username"], s["error"]), Triple(true, "example_listener", ""))
        assertNotIn(TOKEN, json.dumps(s))
        discogs.forgetToken()
        assertFalse(f.exists() || discogs.configured())
    }

    @Test fun test_token_never_in_a_backup() {
        connect()
        (config.DATA_DIR / "settings.json").writeText("{}")
        with_(zipfile.ZipFile(backup.makeZip(config.DATA_DIR / "backups"))) { zf ->
            assertIn("settings.json", zf.namelist())
            assertFalse(zf.namelist().filter { n -> "discogs" in n || TOKEN.encode() in zf.read(n) })
        }
    }

    @Test fun test_token_does_not_follow_a_redirect() {
        connect()
        d["redirect"] = true
        assertRaises<discogs.DiscogsError> {
            discogs.request("/masters/1")
        }
        assertNotIn("/elsewhere", d["asked"].map { (path, _) -> path })
    }

    @Test fun test_token_revoked_later() {
        connect()
        d["status"] = 401
        assertRaises<discogs.DiscogsError> {
            discogs.request("/masters/1")
        }
        assertIn("refuses", discogs.state()["error"])
        d["status"] = 0
        discogs.setToken(TOKEN)
        assertEqual(discogs.state()["error"], "")
    }

    // ── matching ──

    @Test fun test_find_is_strict() {
        connect()
        d["search"] = search { q -> if (
            q["type"] == "master") listOf(dictOf("id" to 1, "title" to "Someone Else - The Fake Album"), dictOf("id" to 2, "title" to "Test Artist (3)* - Another Record"), dictOf("id" to 3, "title" to "Test Artist (3)* - The Fake Album", "year" to "2004"), dictOf("id" to 4, "title" to "Test Artist - The Fake Album", "year" to "1999")) else
            listOf<Any?>() }
        assertEqual(discogs.find("The Fake Album (Remastered)", "Test Artist"), Pair("master", 3))
        assertEqual(asked()[0][1]["release_title"], "The Fake Album")
        assertEqual(discogs.find("The Fake Album", "Test Artist", year = 1999), Pair("master", 4))  // same title twice: the year
        assertEqual(discogs.find("The Fake Album", "Unknown Band"), Pair("", 0))
        assertEqual(discogs.find("Other", "Test Artist"), Pair("", 0))
    }

    @Test fun test_find_release_without_master_and_dashes_in_names() {
        connect()
        d["search"] = search { q -> if (q["type"] == "release") listOf(dictOf("id" to 9, "title" to "Jay - Kay - Night - Day")) else listOf<Any?>() }
        assertEqual(discogs.find("Night - Day", "Jay - Kay"), Pair("release", 9))
    }

    /** Only Various Artists, or the artist the folder names. */
    @Test fun test_find_compilation() {
        connect()
        d["search"] = search { q -> listOf(dictOf("id" to 5, "title" to "Some Band - On The Way Home")) }
        assertEqual(discogs.find("On The Way Home", "Various Artists", "Mixes/Fake DJ - On The Way Home"), Pair("", 0))
        d["search"] = search { q -> listOf(dictOf("id" to 5, "title" to "Some Band - On The Way Home"), dictOf("id" to 6, "title" to "Fake DJ - On The Way Home")) }
        assertEqual(discogs.find("On The Way Home", "Various Artists", "Mixes/Fake DJ - On The Way Home"), Pair("master", 6))
        d["search"] = search { q -> listOf(dictOf("id" to 7, "title" to "Various - On The Way Home")) }
        assertEqual(discogs.find("On The Way Home", "", ""), Pair("master", 7))
    }

    // ── links ──

    @Test fun test_parse() {
        assertEqual(discogs.parse("https://www.discogs.com/master/333041-A-B"), Pair("master", 333041))
        assertEqual(discogs.parse("https://www.discogs.com/fr/release/12-A"), Pair("release", 12))
        assertEqual(discogs.parse("https://www.discogs.com/label/12"), Pair("", 0))
        assertEqual(discogs.parse("https://evil.example/www.discogs.com/master/1"), Pair("", 0))
    }

    @Test fun test_link_from_musicbrainz_wins_and_needs_no_token() {
        val a = album(info = dictOf("status" to "found", "links" to mutableListOf(dictOf("type" to "Discogs", "url" to "https://www.discogs.com/master/7"))))
        c.execute("INSERT INTO u.album_discogs VALUES (?, 'release', 99, 0)", a["key"])
        val got = database.getAlbum(long(a["id"]))
        assertEqual(Pair(got["discogs_url"], got["discogs_covers"]), Pair("https://www.discogs.com/master/7", false))
        connect()
        assertTrue(database.getAlbum(long(a["id"]))["discogs_covers"])
        discogs.refresh(long(a["id"]))
        assertEqual(d["asked"], listOf<Any?>())  // nothing to search
    }

    @Test fun test_pass_searches_only_albums_without_a_link_and_once() {
        album("Linked", info = dictOf("status" to "found", "links" to mutableListOf(dictOf("type" to "Discogs", "url" to "https://www.discogs.com/master/7"))))
        album("Not looked up yet")
        val found = album("Found Here", info = dictOf("status" to "not_found"))
        val missed = album("Nowhere", info = dictOf("status" to "found", "links" to mutableListOf<Any?>()))
        d["search"] = search { q -> listOf(dictOf("id" to 11, "title" to "Test Artist - Found Here")) }
        connect()
        assertEqual(discogs.runPass(), 2)
        assertEqual(database.getAlbum(long(found["id"]))["discogs_url"], "https://www.discogs.com/master/11")
        assertEqual(database.getAlbum(long(missed["id"]))["discogs_url"], "")
        assertEqual(discogs.albumsToFind(), listOf<Any?>())
        c.execute("UPDATE u.album_discogs SET checked_at = 0")
        assertEqual(discogs.albumsToFind().map { a -> a["title"] }, listOf("Nowhere"))  // a miss, a month later
    }

    @Test fun test_pass_stops_when_discogs_fails_and_records_nothing() {
        for (n in 0 until 6) {
            album("Album $n", info = dictOf("status" to "not_found"))
        }
        connect()
        d["status"] = 500
        discogs.runPass()
        assertEqual(len(d["asked"]), 3)
        assertEqual(len(discogs.albumsToFind()), 6)
        d.putAll(dictOf("status" to 401, "asked" to mutableListOf<Any?>()))
        discogs.runPass()
        assertEqual(len(d["asked"]), 1)
        assertFalse(discogs.state().dict("search")["running"])
    }

    @Test fun test_offline_asks_nothing() {
        val a = album(info = dictOf("status" to "not_found"))
        connect()
        patch(config, "METADATA_ONLINE", false) {
            discogs.runPass()
            discogs.refresh(long(a["id"]))
            assertEqual(covers.candidates(long(a["id"]), "discogs"), listOf<Any?>())
        }
        assertEqual(d["asked"], listOf<Any?>())
    }

    @Test fun test_link_follows_a_renamed_album() {
        val a = album(info = dictOf("status" to "not_found"))
        c.execute("INSERT INTO u.album_discogs VALUES (?, 'master', 5, 0)", a["key"])
        userdata.moveAlbumKeys(c, mapOf(a["key"] as String to mutableSetOf("new")))
        assertEqual(c.execute("SELECT album_key, discogs_id FROM u.album_discogs").map { r -> Pair(r[0], r[1]) }, listOf(Pair("new", 5)))
    }

    // ── covers ──

    @Test fun test_covers_of_a_master_and_its_pressings() {
        val a = album(info = dictOf("status" to "found", "links" to mutableListOf(dictOf("type" to "Discogs", "url" to "https://www.discogs.com/master/7"))))
        assertEqual(covers.candidates(long(a["id"]), "discogs"), listOf<Any?>())  // no token
        connect()
        d["pages"] = dictOf(
            "/masters/7" to dictOf(
                "title" to "The Fake Album",
                "images" to mutableListOf(
                    dictOf("type" to "secondary", "uri" to "$IMG/back.jpeg", "uri150" to "$IMG/back-s.jpeg", "width" to 600, "height" to 590),
                    dictOf("type" to "primary", "uri" to "$IMG/front.jpeg", "uri150" to "$IMG/front-s.jpeg", "width" to 600, "height" to 600),
                ),
            ),
            "/masters/7/versions" to dictOf(
                "versions" to mutableListOf(
                    dictOf("id" to 70, "title" to "The Fake Album", "thumb" to "$IMG/v70.jpeg", "released" to "1999-05-01", "country" to "UK", "format" to "LP, Album"),
                    dictOf("id" to 71, "title" to "The Fake Album", "thumb" to "", "released" to "2000", "country" to "US", "format" to "CD"),
                ),
            ),
            "/releases/70" to dictOf("title" to "The Fake Album", "images" to mutableListOf(dictOf("type" to "primary", "uri" to "$IMG/r70.jpeg", "uri150" to "$IMG/r70-s.jpeg"))),
        )
        val got = covers.candidates(long(a["id"]), "discogs")
        assertEqual(got.map { c -> c["url"] }, listOf("$IMG/front.jpeg", "$IMG/back.jpeg", "discogs:release/70"))
        assertEqual(got.map { c -> c["detail"] }, listOf("600 × 600", "600 × 590", "1999 · UK · LP, Album"))
        val fetched = mutableListOf<Any?>()

        fun fetch(url: String): Pair<String, ByteArray> {
            fetched.add(url)
            return Pair("image/jpeg", b("\u00ff\u00d8\u00ff"))
        }

        patch(covers, "fetchImage", ::fetch) { patch(art, "makeThumbnails", returnValue = "abc") {
            covers.choose(long(a["id"]), url = "discogs:release/70", source = "discogs")
            assertEqual(fetched, listOf("$IMG/r70.jpeg"))  // the pressing's full image, asked for now
            assertRaises<covers.CoverError> {
                covers.choose(long(a["id"]), url = "discogs:release/71", source = "discogs")
            }
            assertRaises<covers.CoverError> {
                covers.choose(long(a["id"]), url = "discogs:../oauth", source = "discogs")
            }
        } }
        assertEqual(database.getAlbum(long(a["id"]))["cover_source"], "discogs")
    }

    @Test fun test_covers_by_words_or_without_a_link() {
        val a = album(title = "Rare", info = dictOf("status" to "not_found"))
        connect()
        d["search"] = search { q -> listOf(
            dictOf(
                "id" to 1,
                "title" to "Test Artist - Rare",
                "year" to "1999",
                "country" to "UK",
                "format" to mutableListOf("Vinyl", "LP", "LP"),
                "thumb" to "",
                "cover_image" to "$IMG/c.jpeg",
            ),
            dictOf("id" to 2, "title" to "No image", "cover_image" to "https://st.discogs.com/x/images/spacer.gif"),
        ) }
        val got = covers.candidates(long(a["id"]), "discogs")
        assertEqual(got.map { c -> Pair(c["detail"], c["thumb"]) }, listOf(Pair("1999 · UK · Vinyl, LP", "$IMG/c.jpeg")))
        assertEqual(asked().last()[1]["q"], "Test Artist Rare")
        covers.candidates(long(a["id"]), "discogs", "Other - Words")
        assertEqual(asked().last()[1]["q"], "Other - Words")
    }

    /** As Discogs' API terms ask for: the cover's own page, else the album's, else Discogs. */
    @Test fun test_a_cover_names_the_page_it_is_from() {
        val a = album(title = "Rare", info = dictOf("status" to "not_found"))
        connect()
        d["search"] = search { q -> listOf(
            dictOf("id" to 12, "title" to "Rare", "cover_image" to "$IMG/c.jpeg"),
            dictOf("id" to "x/../y", "title" to "Rare", "cover_image" to "$IMG/d.jpeg"),
        ) }
        covers.candidates(long(a["id"]), "discogs")

        fun page(url: Any?, source: String = "discogs"): Any? {
            patch(
                covers, "fetchImage", returnValue = Pair("image/jpeg", b("\u00ff\u00d8\u00ff"))) { patch(art, "makeThumbnails", returnValue =
                "abc") {
                covers.choose(long(a["id"]), url = url as String, source = source)
            } }
            return database.getAlbum(long(a["id"]))["cover_page"]
        }

        assertEqual(page("$IMG/c.jpeg"), "https://www.discogs.com/release/12")
        assertEqual(page("$IMG/d.jpeg"), "https://www.discogs.com", "a number that is none")
        assertEqual(page("$IMG/c.jpeg", "apple"), "", "nothing beside another's cover")
        discogs._from.clear()  // the server started anew between the picker and the choice, or it was chosen by an older one
        assertEqual(page("$IMG/c.jpeg"), "https://www.discogs.com")
        val b = album(title = "Known", info = dictOf("status" to "found", "links" to mutableListOf(dictOf("type" to "Discogs", "url" to "https://www.discogs.com/master/7"))))
        covers._store(userdata.albumKey(long(b["id"])), "abd", "discogs", "$IMG/old.jpeg")
        database.conn().execute("UPDATE albums SET art_hash = 'abd' WHERE id = ?", b["id"])
        assertEqual(database.getAlbum(long(b["id"]))["cover_page"], "https://www.discogs.com/master/7")
    }

    @Test fun test_a_set_that_shows_a_cover_picked_for_its_disc() {
        val disc = album(title = "Disc", info = dictOf("status" to "not_found")); val other = album(title = "Together", info = dictOf("status" to "not_found"))
        covers._store(userdata.albumKey(long(disc["id"])), "abe", "discogs", "discogs:release/12")
        assertEqual(database.getAlbum(long(other["id"]))["cover_page"], "")
        database.conn().execute("UPDATE albums SET art_hash = 'abe' WHERE id = ?", other["id"])
        assertEqual(database.getAlbum(long(other["id"]))["cover_page"], "https://www.discogs.com/release/12")
    }

    @Test fun test_discogs_image_host_allowed() {
        assertTrue(covers.allowedImageUrl("$IMG/a.jpeg"))
        assertFalse(covers.allowedImageUrl("https://www.discogs.com/a.jpeg"))
    }

    // ── the rate limit ──

    @Test fun test_background_leaves_room_for_the_picker() {
        connect()
        val now = time.monotonic()
        discogs._sent.addAll(listOf(now) * discogs.BACKGROUND_PER_MIN)
        val waits = mutableListOf<Any?>()

        fun sleep(s: Double) {
            waits.add(s)
            discogs._sent.clear()  // a minute later
        }

        // the module's own clock: time.sleep itself is also used by threads other tests left behind
        // (Python replaces that clock; here only this class's threads run, so sleep is replaced for all)
        patch(time, "sleep", ::sleep) {
            discogs.request("/masters/1")
            assertEqual(waits, listOf<Any?>())  // the picker goes first
            discogs.request("/masters/1", background = true)
            assertEqual(len(waits), 1)
            d["remaining"] = 3  // another app uses the same allowance
            discogs.request("/masters/1")
            assertGreater(discogs._hold["background"]!!, now + 30)
        }
    }

    @Test fun test_slow_down() {
        connect()
        d["status"] = 429
        val e = assertRaises<discogs.DiscogsError> {
            discogs.request("/masters/1")
        }
        assertEqual(e.status, 429)
        asked().clear()
        assertRaises<discogs.DiscogsError> {
            discogs.request("/masters/1")
        }
        assertEqual(d["asked"], listOf<Any?>())  // not even asked for a minute
    }

    // ── HTTP ──

    fun _post(path: Any?, body: Any?, headers: Dict? = null): Pair<Int, Any?> {
        val req = urllib.request.Request(
            base + path, data = json.dumps(body).encode(), headers = dictOf("Content-Type" to "application/json", *(headers ?: dictOf()).pairs), method = "POST",
        )
        return try {
            with_(urllib.request.urlopen(req)) { r ->
                Pair(r.status, json.loads(r.read()))
            }
        } catch (e: urllib.error.HTTPError) {
            Pair(e.code, json.loads(e.read()))
        }!!
    }

    @Test fun test_routes() {
        var (status, r) = _post("/api/discogs/token", dictOf("token" to TOKEN), dictOf("CF-Ray" to "x", "CF-Connecting-IP" to "203.0.113.1"))
        assertEqual(status, 403)  // through the tunnel
        _post("/api/discogs/token", dictOf("token" to "no")).let { status = it.first; r = it.second }
        assertEqual(status, 400)
        _post("/api/discogs/token", dictOf("token" to TOKEN)).let { status = it.first; r = it.second }
        assertEqual(Triple(status, r["configured"], r["username"]), Triple(200, true, "example_listener"))
        with_(urllib.request.urlopen("$base/api/discogs")) { res ->
            assertNotIn(TOKEN, res.read().decode())
        }
        val a = album(info = dictOf("status" to "found", "links" to mutableListOf(dictOf("type" to "Discogs", "url" to "https://www.discogs.com/master/7"))))
        d["status"] = 500
        with_(urllib.request.urlopen("$base/api/albums/${s(a["id"])}/covers?source=discogs")) { res ->
            r = json.loads(res.read())
        }
        assertEqual(r["candidates"], listOf<Any?>())
        assertIn("Discogs", r["error"])
        _post("/api/discogs/forget", dictOf()).let { status = it.first; r = it.second }
        assertEqual(Pair(status, r["configured"]), Pair(200, false))
    }
}


/** What an answer of Discogs is taken for. */
class DecisionsTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for (p in listOf(
            patcher(config, "DATA_DIR", Path(tmp.name)),
            patcher(config, "METADATA_ONLINE", true),
            patcher(discogs, "_sent", deque<Double>()),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        val held = discogs._hold.toMutableMap(); discogs._hold.putAll(mapOf("all" to 0.0, "background" to 0.0))
        addCleanup {
            discogs._hold.clear()
            discogs._hold.putAll(held)
        }
        val known = discogs._from.toMutableMap(); discogs._from.clear()
        addCleanup {
            discogs._from.clear()
            discogs._from.putAll(known)
        }
    }

    fun answer(body: ByteArray): Dict {
        return with_(Services(reply(200, body))) { s ->
            val got = discogs.request("/x", token = TOKEN)
            assertEqual(Pair(s.asked, s.tokens), Pair(listOf("${discogs.API}/x"), listOf("Discogs token=$TOKEN")))
            got
        }!!
    }

    @Test fun test_a_token_file_or_an_answer_that_is_no_object_is_nothing() {
        (config.DATA_DIR / "discogs.json").writeText("[\"token\"]")
        assertFalse(discogs.configured())
        assertEqual(Triple(answer(b("[1]")), answer(b("")), answer(b("{\"a\": 1}"))), Triple(dictOf(), dictOf(), dictOf("a" to 1)))
    }

    @Test fun test_the_picker_does_not_wait_long_but_the_search_does() {
        discogs._hold["all"] = time.monotonic() + 100
        assertRaisesRegex<discogs.DiscogsError>("so many requests") {
            discogs._waitTurn(false)
        }

        fun sleep(s: Any?) {
            discogs._hold["all"] = 0.0
        }

        patch(time, "sleep", ::sleep) {
            discogs._waitTurn(true)
        }
        assertEqual(len(discogs._sent), 1)
        discogs._hold["all"] = time.monotonic() + 5
        patch(time, "sleep", ::sleep) {
            discogs._waitTurn(false)
        }
        assertEqual(len(discogs._sent), 2, "the picker waits a short while")
    }

    @Test fun test_a_result_with_nobodys_name_counts_as_a_compilation() {
        assertEqual(discogs._best(listOf(dictOf("id" to 1, "title" to " - Fields")), "Fields", "Various Artists", "  ", 0), 1)
    }

    @Test fun test_a_result_without_a_number_is_passed_over() {
        val results = mutableListOf(dictOf("id" to "x", "title" to "Pat - Fields"), dictOf("id" to 2, "title" to "Pat - Fields"))
        assertEqual(discogs._best(results, "Fields", "Pat", "  ", 0), 2)
    }

    @Test fun test_a_compilation_is_asked_for_by_its_folder_only_when_that_says_more() {
        patch(discogs, "request", returnValue = dictOf()) { request ->
            discogs.find("Fields", "Various", "Mixes/Fields 2001")
            assertEqual(request.callCount, 2)
            discogs.find("Fields", "Various", "Mixes/Pat Fields")
            assertEqual(request.callCount, 6)
        }
    }

    @Test fun test_a_token_is_needed_to_refresh() {
        val row = mutableListOf(dictOf("key" to "k", "title" to "T", "artist" to "A", "folder" to "", "year" to 0))
        patch(database, "query", returnValue = row) { patch(discogs, "lookUp") { lookUp ->
            discogs.refresh(1)
            lookUp.assertNotCalled()
        } }
        patch(database, "query", returnValue = listOf<Any?>()) { patch(discogs, "enabled", returnValue = true) {
            discogs.refresh(1)
        } }
    }

    @Test fun test_an_album_on_its_way_is_not_searched_yet() {
        val rows = mutableListOf(dictOf("id" to 1), dictOf("id" to 2))
        patch(database, "query", returnValue = rows) { patch(scanner, "arrivingAlbumIds", returnValue = mutableSetOf(2L)) {
            assertEqual(discogs.albumsToFind(), listOf(dictOf("id" to 1)))
        } }
    }

    @Test fun test_musicbrainz_has_the_link_only_when_it_says_discogs() {
        for ((info, has) in listOf(
            Pair(null, false),
            Pair(dictOf(), false),
            Pair(dictOf("links" to mutableListOf<Any?>()), false),
            Pair(dictOf("links" to mutableListOf(dictOf("type" to "Wikipedia"))), false),
            Pair(dictOf("links" to mutableListOf(dictOf("type" to "Discogs"))), true),
        )) {
            patch(metadata, "getInfo", returnValue = info) {
                assertEqual(discogs._musicbrainzLink("k"), has, info)
            }
        }
    }

    @Test fun test_a_pass_that_finds_nothing_says_nothing() {
        class Stop(words: String = "") : BaseException(words)

        val loop = patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            discogs.startBackground()
            thread.callArgs.kwargs["target"] as () -> Any?
        }
        patch(discogs._trigger, "wait", sideEffect = listOf(null, Stop())) { _ -> patch(discogs, "enabled", returnValue = true) { _ ->
            patch(discogs, "runPass", returnValue = 0) { _ -> patch(builtins, "print") { said ->
                assertRaises<Stop> {
                    loop()
                }
                said.assertNotCalled()
            } }
        } }
    }

    @Test fun test_pictures_that_are_none_are_left_out_and_small_ones_stand_in_for_themselves() {
        val item = dictOf("images" to mutableListOf(dictOf("uri" to "$IMG/spacer.gif"), dictOf("uri" to "http://plain/a.jpg"), dictOf("uri" to "$IMG/a.jpg", "width" to 5), dictOf()))
        assertEqual(discogs._images(item, "T"), listOf(dictOf("source" to "discogs", "label" to "T", "detail" to "", "thumb" to "$IMG/a.jpg", "url" to "$IMG/a.jpg")))
        assertEqual(discogs._images(dictOf(), "T"), listOf<Any?>())
    }

    fun covers(answers: Dict, query: String = "", page: Pair<String, Int> = Pair("master", 7), artist: String = "Pat"): Pair<List<Dict>, List<Call>> {
        val album = dictOf("key" to "k", "artist" to artist, "title" to "Fields")
        patch(discogs, "page", returnValue = Pair(page.first, page.second.toLong())) { _ -> patch(discogs, "request", sideEffect = every { a -> answers[a[0] as String] ?: dictOf() }) { request ->
            return Pair(discogs.covers(album, query, 10), request.callArgsList)
        } }
    }

    @Test fun test_a_master_that_is_gone_or_has_no_pictures_leads_to_the_search() {
        val found = dictOf("results" to mutableListOf(dictOf("id" to 3, "cover_image" to "$IMG/c.jpg", "thumb" to "$IMG/t.jpg")))
        var (out, asked) = covers(dictOf("/database/search" to found))
        assertEqual(asked.map { c -> c.args[0] }, listOf("/masters/7", "/database/search"), "a master that is gone has no pressings")
        assertEqual(out.map { c -> Pair(c["thumb"], c["url"]) }, listOf(Pair("$IMG/t.jpg", "$IMG/c.jpg")))
        assertEqual(asked.last().args[1]["q"], "Pat Fields")
        covers(dictOf("/masters/7" to dictOf("title" to "Fields")), page = Pair("release", 7), artist = "Various").let { out = it.first; asked = it.second }
        assertEqual(Pair(out, asked.last().args[1]["q"]), Pair(listOf<Any?>(), "Fields"))
    }

    @Test fun test_a_pressing_needs_a_picture_and_a_number() {
        val versions = dictOf("versions" to mutableListOf(dictOf("id" to "x", "thumb" to "$IMG/x.jpg"), dictOf("id" to 5, "thumb" to "$IMG/s.gif"), dictOf("id" to 6, "thumb" to "$IMG/6.jpg")))
        val (out, asked) = covers(dictOf("/masters/7" to dictOf("title" to "Fields"), "/masters/7/versions" to versions))
        assertEqual(out.map { c -> c["url"] }, listOf("discogs:release/6"))
        assertEqual(len(asked), 2, "no search when there is something")
    }
}


/** What goes wrong on the way to Discogs; nothing is sent anywhere. */
class EdgesTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for (p in listOf(
            patcher(config, "DATA_DIR", Path(tmp.name)),
            patcher(config, "METADATA_ONLINE", true),
            patcher(discogs, "_sent", deque<Double>()),
            patcher(discogs, "_trigger", threading.Event()),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        val held = discogs._hold.toMutableMap(); discogs._hold.putAll(mapOf("all" to 0.0, "background" to 0.0))
        addCleanup {
            discogs._hold.clear()
            discogs._hold.putAll(held)
        }
    }

    @Test fun test_a_token_that_could_not_be_checked_is_not_kept_nor_called_wrong() {
        patch(discogs, "request", sideEffect = discogs.DiscogsError("down")) { assertRaises<discogs.DiscogsError> {
            discogs.setToken(TOKEN)
        } }
        assertFalse(discogs.configured())
    }

    @Test fun test_requests_of_more_than_a_minute_ago_make_room() {
        discogs._sent.addAll(List(discogs.PER_MIN) { time.monotonic() - 61 })
        discogs._waitTurn(false)
        assertEqual(len(discogs._sent), 1)
    }

    @Test fun test_an_answer_without_the_count_holds_nothing_back() {
        for (value in listOf(dictOf(), dictOf("X-Discogs-Ratelimit-Remaining" to "many"))) {
            discogs._noteRemaining(http.client.HTTPMessage().also { m -> value.forEach { (k, v) -> m[k] = v as String } })
        }
        assertEqual(discogs._hold["background"], 0.0)
    }

    @Test fun test_no_token_or_another_address_asks_nothing() {
        with_(Services()) { s ->
            assertRaisesRegex<discogs.DiscogsError>("no Discogs token") {
                discogs.request("/x")
            }
            patch(discogs, "API", "http://example.invalid") { assertRaisesRegex<discogs.DiscogsError>("not an address that is asked") {
                discogs.request("/x", token = TOKEN)
            } }
            assertEqual(s.asked, listOf<Any?>())
        }
    }

    @Test fun test_the_token_goes_to_no_other_address() {
        for (where in listOf("https://example.invalid/x", "${discogs.API}/y")) {
            subTest("where" to where) { with_(Services(leadsTo(where), reply(200, b("{}")))) { s ->
                assertRaisesRegex<discogs.DiscogsError>("answered with an error .302.") {
                    discogs.request("/x", token = TOKEN)
                }
                assertEqual(s.asked, listOf("${discogs.API}/x"))
            } }
        }
    }

    @Test fun test_a_line_that_breaks_is_said() {
        with_(Services(OSError("cut"))) { _ -> assertRaisesRegex<discogs.DiscogsError>("reached: cut") {
            discogs.request("/x", token = TOKEN)
        } }
    }

    @Test fun test_an_album_without_a_title_is_not_searched() {
        patch(discogs, "request") { request ->
            assertEqual(discogs.find("  ", "Somebody"), Pair("", 0))
            request.assertNotCalled()
        }
    }

    @Test fun test_only_a_link_to_a_release_or_master_is_a_page() {
        val info = dictOf("links" to mutableListOf(dictOf("type" to "Discogs", "url" to "https://www.discogs.com/artist/1"), dictOf("type" to "Discogs", "url" to "https://www.discogs.com/release/7")))
        assertEqual(discogs.page("k", info), Pair("release", 7))
    }

    @Test fun test_a_refresh_that_fails_keeps_what_was_found() {
        val row = dictOf("key" to "k", "title" to "T", "artist" to "A", "folder" to "", "year" to 0)
        val out = io.StringIO()
        patch(database, "query", returnValue = listOf(row)) { _ -> patch(discogs, "enabled", returnValue = true) { _ ->
            patch(discogs, "_musicbrainzLink", returnValue = false) { _ -> patch(discogs, "lookUp", sideEffect = discogs.DiscogsError("slow down")) { lookUp ->
                redirectStdout(out) {
                    discogs.refresh(1)
                }
                lookUp.assertCalledOnceWith(row)
            } }
        } }
        assertIn("slow down", out.getvalue())
    }

    @Test fun test_the_thread_searches_when_asked_and_outlives_a_fault() {
        class Stop(words: String = "") : BaseException(words)

        val loop = patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            discogs.startBackground()
            thread.callArgs.kwargs["target"] as () -> Any?
        }
        val rounds = mutableListOf<Any?>(); val on = iter(listOf(false, true, true)); val out = io.StringIO()

        fun wait(): Boolean {
            rounds.add(1)
            if (len(rounds) > 3) {
                throw Stop()
            }
            return true
        }

        discogs.requestPass()
        assertTrue(discogs._trigger.isSet())
        patch(discogs._trigger, "wait", ::wait) { _ -> patch(discogs, "enabled", { next(on) }) { _ ->
            patch(discogs, "runPass", sideEffect = listOf(2, ValueError("boom"))) { run ->
                redirectStdout(out) { assertRaises<Stop> {
                    loop()
                } }
                assertEqual(run.callCount, 2)
            }
        } }
        assertIn("searched for 2 albums", out.getvalue())
        assertIn("discogs pass failed: boom", out.getvalue())
    }
}
