/** What somebody who signed in finds at the port for outside (server/door.py): the music, what is theirs, their own browser, and nothing of the house. */
package test_outside

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.MEDIA_RENDERER
import testing.*

val KIM = "kim@example.com"; val SAM = "sam@example.com"
val C1 = "browser-of-kim-1"; val C2 = "browser-of-sam-1"; val C3 = "browser-at-home-1"


open class OutsideTest : test_door.Doors() {
    lateinit var sam: String
    lateinit var dev: Device
    override fun setUp() {
        super.setUp()
        for ((obj, name, value) in listOf(
            Triple(config, "MUSIC_DIR", root / "secret-music"), Triple(config, "MUSIC_DIR_DISPLAY", "/volume9/secret-music"), Triple(config, "METADATA_ONLINE", false),
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"), Triple(player, "POLL_ZONES", false), Triple(player, "player", null),
        )) {
            val p = patcher(obj, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        val p = patcher(builtins, "print")
        p.start()
        addCleanup { p.stop() }
        addCleanup { player._zones.clear() }
        addCleanup { renderers._devices.clear() }
        signin._read.clear()
        pin()
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 2)")
        (config.MUSIC_DIR / "A").mkdir(parents = true)
        for (n in listOf(1, 2)) {
            (config.MUSIC_DIR / "A/0$n.flac").writeBytes(b("x".repeat(600_000)))
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, codec, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 'flac', 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        database.rebuildSearchIndex()
        sam = profiles.add("Sam the second", null, false)
        dev = Device("http://192.0.2.7/d.xml", "uuid:living", "The living room", "Maker", "Model", MEDIA_RENDERER, mutableMapOf())
        renderers._devices[dev.udn] = dev
        renderers.saveSettings("renderer_udn" to dev.udn, "renderer_location" to dev.location)
        signin._save(
            "google-signin.json", dictOf(*test_signin.CLIENT.pairs, "people" to listOf(Pair(KIM, "main"), Pair(SAM, sam)).map { (a, p) -> dictOf("address" to a, "profile" to p, "mark" to "m") }),
        )
        val now = time.time()
        signin._save(
            "signed-in.json", dictOf("sessions" to listOf(Pair("kim", KIM), Pair("sam", SAM)).associate { (k, a) -> signin._hash(k) to dictOf("address" to a, "mark" to "m", "made" to now, "used" to now) }),
        )
    }

    open fun out(who: String, method: String, path: String, vararg h: Pair<String, Any?>, client: String = "") = out(who, method, path, null, *h, client = client)

    open fun out(who: String, method: String, path: String, body: Any?, vararg h: Pair<String, Any?>, client: String = ""): Pair<Int, Any?> {
        val h = dictOf(*h)
        h["Cookie"] = "${door.SESSION}=$who"
        if (client.isNotEmpty()) {
            h["X_Wax_Client"] = client
        }
        if (body != null) {
            h["Content_Type"] = "application/json"
        }
        val (status, headers, said) = ask(door_, method, path, if (body != null) json.dumps(body) else null, *h.pairs)
        return Pair(status, if (headers.get("Content-Type", "").startsWith("application/json")) json.loads(said) else said)
    }

    val GETS = """/ /api/hello /api/status /api/setup /api/profiles /api/albums /api/albums/1 /api/tracks /api/catalog /api/search?q=song /api/tags /api/labels
        /api/liked/tracks
        /api/history /api/stats /api/stats/library /api/stats/listening /api/playing /api/renderers /api/player /api/player/queue
        /api/playlists /api/podcasts /auth/me""".split()

    @Test fun test_one_person_has_so_many_browsers() {
        val mine = (0 until player.EACH_BROWSERS + 1).map { n -> "browser-of-sam-${f(n, "02d")}" }
        patch(player, "_syncs", returnValue = true) {  // all have their page open
            for (c in mine.cut(0, -1)) {
                assertEqual(out("sam", "GET", "/api/player", client = c)[0], 200)
            }
            val (status, said) = out("sam", "GET", "/api/player", client = mine.last())
            assertGreaterEqual(status, 400)
            assertIn("too many of your browsers", said["error"])
            assertEqual(out("kim", "GET", "/api/player", client = C1)[0], 200, "there is room for another person")
        }
        assertEqual(out("sam", "GET", "/api/player", client = mine.last())[0], 200, "one that is closed makes room")
    }

    @Test fun test_what_it_can_do_is_said_to_who_is_in() {
        assertEqual(json.loads(ask(door_, "GET", "/api/hello").third), dictOf("app" to "wax-player", "api" to hello.API), "a stranger")
        assertEqual(out("sam", "GET", "/api/hello")[1]["can"], hello.CAN.toMutableList())
        val atHome = json.loads(ask(home, "GET", "/api/hello").third)["can"]
        assertEqual(atHome, hello.CAN.toMutableList())
    }

    @Test fun test_the_page_is_the_same_packed() {
        val cookie = "${door.SESSION}=sam"
        var (status, plain, page) = ask(door_, "GET", "/", "Cookie" to cookie)
        assertEqual(Pair(status, plain["Content-Encoding"]), Pair(200, null))
        val (status_, headers_, packed_) = ask(door_, "GET", "/", "Cookie" to cookie, "Accept_Encoding" to "gzip"); status = status_; val headers = headers_; val packed = packed_
        assertEqual(Pair(status, headers["Content-Encoding"]), Pair(200, "gzip"))
        assertIn("Accept-Encoding", headers["Vary"])
        assertEqual(gzip.decompress(packed), page)
        assertLess(len(packed), len(page))
    }

    /** One is kept for everybody (server/catalog.kt), whoever asked first: it says nothing of them, and the headers are each one's own. */
    @Test fun test_the_catalog_is_the_same_for_everybody_and_for_nobody_else() {
        val seen = mutableSetOf<Pair<String?, String>>()
        for (first in listOf("sam", "home")) {
            scanner.albumsChanged()
            for (who in listOf(first, "sam", "home", "kim")) {
                val (status, headers, said) = if (who == "home") ask(home, "GET", "/api/catalog") else ask(door_, "GET", "/api/catalog", "Cookie" to "${door.SESSION}=$who")
                assertEqual(status, 200)
                seen.add(Pair(headers["ETag"], said.decode()))
                assertEqual(headers["Cache-Control"], if (who == "home") "no-cache" else "private, no-cache")
                assertEqual("Cookie" in headers["Vary"]!!, who != "home")
            }
        }
        assertEqual(len(seen), 1)
        for (word in listOf(sam, "Sam", KIM, SAM, str(config.MUSIC_DIR), "living")) {
            assertNotIn(word, seen.single().second)
        }
        for (cookie in listOf("", "${door.SESSION}=x", "${door.PASS}=x")) {  // a stranger, somebody signed out, a guest of a jam
            val (status, headers, said) = ask(door_, "GET", "/api/catalog", "Cookie" to cookie)
            assertEqual(Triple(status, headers["ETag"], "Song" in said.decode()), Triple(401, null, false))
        }
    }

    @Test fun test_nothing_of_the_house_in_any_answer() {
        podcastsOn()
        profiles.use(sam) {
            userdata.setLike("album", 1, true)
        }
        history.openListen(1, 0.0, dev.name)  // at home
        val scan = dictOf(*scanner.state().pairs, "error" to "/volume9/secret-music is away")
        scan["arriving"] = dictOf(*scan.dict("arriving").pairs, "folders" to 3)
        val album = original(database, "getAlbum")
        val inTwo = dictOf("paths" to mutableListOf("/volume9/secret-music/A", "/volume9/secret-music/B"), "set_hint" to dictOf("folder" to "/volume9/secret-music"))
        patch(scanner, "state", { scan }) { patch(
            database, "getAlbum", { id: Any? -> dictOf(*(album(id) as Dict).pairs, *inTwo.pairs) }) { patch(
            player, "nowPlaying", { dictOf("devices" to mutableListOf(dictOf("name" to "The living room"))) }) {
            assertEqual(out("kim", "GET", "/api/status")[1]["scan"]["arriving"]["folders"], 0)
            for (path in GETS) {
                val (status, answer) = out("kim", "GET", path, client = C1)
                assertEqual(status, 200, path)
                val said = if (answer is ByteArray) answer.decode() else json.dumps(answer)
                for (word in listOf("secret-music", str(root), "living", "192.0.2.7", "Sam the second", sam, "$C1@")) {
                    assertNotIn(word, said, path)
                }
            }
        } } }
        assertEqual(out("kim", "GET", "/api/status")[1]["admin"], dictOf("pin" to true, "device" to false, "may" to false))
        assertEqual(out("kim", "GET", "/api/history")[1]["items"].map { i -> i["track_id"] }, listOf(1), "their own, all the same")
        assertIn("The living room", ask(home, "GET", "/api/history").third.decode())
        assertIn("secret-music", str(json.loads(ask(home, "GET", "/api/albums/1").third)), "at home it is there")
        patch(database, "listAlbums", sideEffect = OSError(2, "gone", "/volume9/secret-music")) {
            assertEqual(out("kim", "GET", "/api/albums"), Pair(500, dictOf("error" to "server error")))
        }
    }

    /** Each is for one person, and says so once. */
    @Test fun test_no_answer_is_kept_on_the_way() {
        val ask = (GETS + listOf("/media/1", "/media/1.flac", "/api/files/1", "/media/9", "/static/js/player.js", "/api/nothing")).map { p -> Triple("GET", p, dictOf()) }.toMutableList()
        ask += listOf("bytes=0-99", "bytes=9000000-").map { r -> Triple("GET", "/media/1.flac", dictOf("Range" to r)) }
        ask += listOf("/auth/", "/auth/google", "/art/abc-300.jpg").map { p -> Triple("GET", p, dictOf()) }
        ask += listOf(Triple("HEAD", "/media/1.flac", dictOf()), Triple("HEAD", "/api/events", dictOf()), Triple("PUT", "/", dictOf()), Triple("POST", "/api/like", dictOf()))
        val tag = this.ask(door_, "GET", "/static/js/player.js", "Cookie" to "${door.SESSION}=kim").second["ETag"]
        ask.add(Triple("GET", "/static/js/player.js", dictOf("If_None_Match" to tag)))
        val seen = mutableSetOf<Any?>()
        for ((method, path, h) in ask) {
            for (who in listOf("kim", "nobody")) {
                val (status, headers, _) = this.ask(door_, method, path, "Cookie" to "${door.SESSION}=$who", "X_Wax_Client" to C1, *h.pairs)
                val said = headers.getAll("Cache-Control") or { listOf() }
                assertEqual(len(said), 1, listOf(method, path, h, who, status, said))
                assertRegex(said[0], "private|no-store", listOf(method, path, h, who, status))
                seen.add(status)
            }
        }
        assertEqual(setOf(200, 206, 303, 304, 401, 404, 416) - seen, setOf<Int>())
        assertEqual(this.ask(door_, "GET", "/media/1.flac", "Cookie" to "${door.SESSION}=kim", "Range" to "bytes=0-99").first, 206)
        assertNotIn("private", str(this.ask(home, "GET", "/media/1.flac").second.items()), "at home as before")
    }

    @Test fun test_what_a_stranger_sends_along_is_not_waited_for() {
        patch(door, "REST", 0.3) {
            for (drip in listOf(false, true)) {
                with_(socket.createConnection(door_, timeout = 10)) { s ->
                    val began = time.monotonic()
                    s.sendall(b("POST /api/like HTTP/1.1\r\nContent-Type: application/json\r\nContent-Length: 60000\r\n\r\n{"))
                    if (drip) {
                        threading.Thread(target = { _drip(s) }, daemon = true).start()
                    }
                    assertIn(b(" 401 "), _end(s), "answered all the same")
                    assertLess(time.monotonic() - began, 2)
                }
            }
        }
        assertEqual(ask(door_, "POST", "/api/like", "x".repeat(60_000), "Content_Type" to "application/json").first, 401, "a whole one is taken")
    }

    @Test fun test_the_players_own_error_names_no_folder() {
        sync("kim", C1)
        patch(Path::class, "writeText", sideEffect = OSError(28, "No space left on device", "/volume9/secret-music/x")) {
            out("kim", "POST", "/api/player/play", dictOf("album_id" to 1), client = C1)
            val pl = player.existingZone(browser.udnOf(C1, KIM))
            pl!!._saveQueue()
            assertEqual(out("kim", "GET", "/api/player", client = C1)[1]["error"], "could not save the queue: No space left on device")
        }
    }

    /** Every address the handler names, but for a list that is written out here too: something new is closed until it is added to both. */
    @Test fun test_what_is_not_there() {
        var there = GETS.map { p -> Pair("GET", p.partition("?").first) }.toMutableSet() or mutableSetOf(
            Pair("GET", "/index.html"),
            Pair("GET", "/api/events"),
            Pair("GET", "/media/1"),
            Pair("GET", "/api/files/1"),
            Pair("GET", "/api/order"),  // not in Python: of their own profile
            Pair("GET", "/api/labels/hidden"),  // not in Python
        )
        there = there or listOf("like", "outbox", "playlists", "browser/sync", "browser/select", "browser/bye").map { p -> Pair("POST", "/api/$p") }.toMutableSet()
        val asked = test_door.routes().sorted().flatMap { p -> listOf("GET", "POST").filter { m -> Pair(m, p) !in there }.map { m -> Pair(m, p) } }.toMutableList()
        asked += listOf(
                "/static/lab/",
                "/static/lab/index.html",
                "/static/%6cab/index.html",
                "/static/x/../lab/index.html",
                "/static/./lab/index.html",
                "/static//lab/index.html",
            ).map { p -> Pair("GET", p) }
        asked += listOf(
                "/static/LAB/index.html",
                "/static/js/..%2flab/index.html",
                "/api/player/art",
                "/api/albums/1/covers",
                "/api/albums/1/details",
                "/api/albums/01x",
            ).map { p -> Pair("GET", p) }
        asked += listOf(
                "/api/tracks/1234567890123/waveform",
                "/api/backup/download/x.zip",
                "/api/log",
                "/api/log/file",
                "/api/log/memory",  // not in Python
                "/calibration/clicks.wav",
                "/api/outside",
                "/api/settings",
            ).map { p -> Pair("GET", p) }
        asked += listOf(
            "/api/albums/1/cover", "/api/albums/1/cover/upload", "/api/albums/1/details", "/api/renderers/select", "/api/player/wake").map { p -> Pair("POST", p) }
        asked += listOf(
            "/api/settings/theme", "/api/order", "/api/labels/hidden", "/api/admin/unlock", "/api/scan", "/api/library/trash/empty", "/api/profiles", "/api/history/limit").map { p -> Pair("POST", p) }
        for ((method, path) in asked) {
            val byName = if (path in listOf("/static/", "/static/...", "/api/files/1.1", "/media/1.1", "/art/1-1.jpg")) Pair("GET", path) else null
            if (Pair(method, path.rstrip("/")) in there || Pair(method, path) == byName) {  // music, pictures and the page's files: these are there
                continue
            }
            val (status, said) = out("kim", method, path, if (method == "POST") dictOf() else null, client = C1)
            if (Pair(method, path) in COMMANDS || eq(Pair(method, path), Pair("POST", "/api/podcasts/bookmark"))) {
                assertNotEqual(status, 403, path)
            } else {
                assertEqual(Pair(status, said), Pair(403, dictOf("error" to "this is only there at home")), "$method $path")
            }
        }
    }

    val COMMANDS =
        """play pause resume stop next previous seek volume repeat shuffle sleep queue/add queue/remove queue/move
        queue/jump queue/clear""".split().map { c -> Pair("POST", "/api/player/$c") }.toMutableSet() or
    mutableSetOf(Pair("POST", "/api/albums/1/tags"), Pair("POST", "/api/history/1/play"), Pair("GET", "/api/tracks/1/waveform"), Pair("GET", "/api/tracks/1/meters"))

    @Test fun test_each_as_themselves() {
        assertEqual(out("kim", "POST", "/api/like", dictOf("kind" to "album", "id" to 1, "liked" to true), "X_Wax_Profile" to sam)[0], 200)
        fun liked(who: String, vararg h: Pair<String, Any?>) = out(who, "GET", "/api/albums?profile=main", *h)[1][0]["liked"]
        assertEqual(Triple(truthy(liked("kim")), truthy(liked("sam")), truthy(liked("sam", "X_Wax_Profile" to "main"))), Triple(true, false, false))
        assertEqual(out("sam", "GET", "/api/profiles")[1]["profiles"].map { p -> p["name"] }, listOf("Sam the second"))
        assertEqual(out("sam", "GET", "/api/status?profile=main")[1]["profile"], sam)
        val now = time.time()
        val line = { i: Int, who: String -> dictOf("id" to "a-line-of-a-client-$i", "what" to "like", "at" to now, "profile" to who, "kind" to "track", "key" to "A/01.flac", "on" to true) }
        val body = dictOf("server" to database.serverId(), "now" to now, "before" to null, "lines" to mutableListOf(line(1, "main"), line(2, sam)))
        val said = out("sam", "POST", "/api/outbox", body)[1]
        assertEqual(said["lines"].map { a -> Pair(a["is"], (a as Dict)["why"]) }, listOf(Pair("refused", "profile"), Pair("taken", null)))
        val listen = { who: String -> history.openListen(1, 0.0, "x", who) }
        val n = profiles.use("main") {
            listen("main")
        }
        assertEqual(out("sam", "GET", "/api/history")[1]["items"], listOf<Any?>())
        assertNotEqual(out("sam", "POST", "/api/history/${s(n)}/play", dictOf(), client = C2)[0], 200, "somebody else's listen")
    }

    /** Whichever profile it is (the first one may be none), and with the PIN typed at home. */
    @Test fun test_an_admin_is_a_listener_here() {
        profiles.change(sam, dictOf("admin" to true))
        profiles.change("main", dictOf("admin" to false))
        val token = profiles.use(sam) {
            admins.setPin("4821", "1357")
        }
        for (who in listOf("kim", "sam")) {
            for (h in listOf(dictOf(), dictOf("X_Wax_Admin" to token, "X_Wax_Profile" to sam))) {
                subTest("who" to who, "h" to truthy(h)) {
                    val said = out(who, "GET", "/api/profiles", *h.pairs)[1]
                    assertEqual(said["profiles"].map { p -> p["admin"] }, listOf(false))
                    assertEqual(Pair(said["admin"], out(who, "GET", "/api/status", *h.pairs)[1]["admin"]), Pair(door.NOBODY, door.NOBODY))
                    for ((method, path, body) in listOf(Triple("GET", "/api/outside", null), Triple("POST", "/api/outside/people", dictOf("address" to SAM, "profile" to "main")),
                                               Triple("POST", "/api/profiles/main", dictOf("admin" to true)), Triple("POST", "/api/admin/unlock", dictOf("pin" to "4821")))) {
                        assertEqual(out(who, method, path, body, *h.pairs)[0], 403, path)
                    }
                }
            }
        }
        assertEqual(Pair(profiles.isAdmin("main"), profiles.isAdmin(sam)), Pair(false, true))
    }

    // ── playing ──

    open fun sync(who: String, client: String, path: String = "sync", vararg more: Pair<String, Any?>): Pair<Int, Any?> {
        return out(who, "POST", "/api/browser/$path", dictOf("client" to client, "tab" to "t", "name" to "Kim's browser", *more), client = client)
    }

    @Test fun test_plays_in_their_own_browser_and_nowhere_else() {
        val living = player.zone(dev.udn)
        patch(Device::class, "call", sideEffect = AssertionError("a device of the house was spoken to")) {
            assertEqual(sync("kim", C1)[0], 200)
            var (status, state) = sync("kim", C1, "select")
            assertEqual(Triple(status, state["zone"], state["renderer"]["name"]), Triple(200, "browser:$C1", "Kim's browser"))
            // whatever device is named
            for (zone in listOf("", dev.udn, "browser:$C2", "browser:$C3")) {
                val (status_, state_) = out("kim", "POST", "/api/player/play", dictOf("album_id" to 1), "X_Wax_Zone" to zone, client = C1); status = status_; state = state_
                assertEqual(Triple(status, state["zone"], state["track"]["id"]), Triple(200, "browser:$C1", 1), zone)
                assertEqual(out("kim", "GET", "/api/player?zone=$zone", "X_Wax_Zone" to zone, client = C1)[1]["zone"], "browser:$C1")
            }
            val mine = items(out("kim", "GET", "/api/renderers", client = C1)[1]["renderers"]).single()
            assertEqual(mine["udn"], "browser:$C1")
        }
        assertEqual(Pair(living.queue, renderers.loadSettings()["renderer_udn"]), Pair(listOf<Any?>(), dev.udn), "home is as it was")
        assertIn("/media/1", sync("kim", C1)[1]["uri"])
        assertEqual(out("kim", "GET", "/api/player")[0], 503, "a client that does not say which it is gets no other's")
    }

    open fun atHome(path: String, body: Any?, client: String): Pair<Int, Any?> {
        val (status, _, said) = ask(
            home, "POST", path, json.dumps(body), "X_Wax_Client" to client, "X_Wax_Zone" to "browser:$client", "Content_Type" to "application/json",
        )
        return Pair(status, json.loads(said))
    }

    open fun syncAtHome(client: String) {
        assertEqual(atHome("/api/browser/sync", dictOf("client" to client, "tab" to "h", "name" to "Phone", "report" to dictOf()), client)[0], 200)
    }

    /** It goes out of the house, and comes back: each place has its own music, and says nothing of the other. So has another person. */
    @Test fun test_the_same_client_at_home_and_outside() {
        for (mode in listOf("device", "shared")) {
            renderers.saveSettings("queue_mode" to mode)
            val here = dictOf("client" to C1, "tab" to "h", "name" to "Phone", "report" to dictOf())
            assertEqual(atHome("/api/browser/select", here, C1)[0], 200)
            assertEqual(atHome("/api/player/play", dictOf("track_ids" to mutableListOf(1, 2, 1)), C1)[1]["queue_length"], 3)
            for ((who, track) in listOf(Pair("kim", 1), Pair("sam", 2))) {  // while it still plays at home, as far as is known there
                assertEqual(out(who, "GET", "/api/player", client = C1)[1]["queue_length"], 0, who)
                var (status, state) = sync(who, C1, "select")
                assertEqual(listOf(status, state["queue_length"], state["zone"], state["renderer"]["udn"]), listOf(200, 0, "browser:$C1", "browser:$C1"))
                val (status_, state_) = out(who, "POST", "/api/player/play", dictOf("track_ids" to mutableListOf(track)), client = C1); status = status_; state = state_
                assertEqual(Pair(status, state["track"]["id"]), Pair(200, track))
                assertIn("/media/$track", sync(who, C1)[1]["uri"])
                val mine = items(out(who, "GET", "/api/renderers", client = C1)[1]["renderers"]).single()
                assertEqual(Pair(mine["udn"], mine["selected"]), Pair("browser:$C1", true))
            }
            val (status, _, said) = ask(home, "GET", "/api/player", "X_Wax_Client" to C1, "X_Wax_Zone" to "browser:$C1")
            assertEqual(Pair(status, json.loads(said)["queue_length"]), Pair(200, 3), "home is as it was")
            assertEqual(atHome("/api/browser/sync", here, C1)[0], 200)
            assertEqual(sync("kim", C1, "bye")[0], 200)
            assertTrue((renderers.get(browser.udnOf(C1)) as browser.BrowserDevice).seen, "gone outside, not at home")
            assertTrue((renderers.get(browser.udnOf(C1, SAM)) as browser.BrowserDevice).seen, "nor for the other")
            for ((who, theirs) in listOf(Pair("kim", 1), Pair("sam", 1))) {
                assertEqual(out(who, "GET", "/api/player", client = C1)[1]["queue_length"], theirs)
            }
            for (u in listOf(browser.udnOf(C1), browser.udnOf(C1, KIM), browser.udnOf(C1, SAM))) {
                player.endBrowser(player._zones[u]!!)
            }
            for (f in (root / "queues").glob("*.json")) {
                f.unlink()
            }
        }
    }

    /** Not at home either, also where one queue is for all. */
    @Test fun test_no_request_names_a_device_outside() {
        sync("kim", C1)
        sync("kim", C1, "select")
        out("kim", "POST", "/api/player/play", dictOf("track_ids" to mutableListOf(1)), client = C1)
        val inside = browser.udnOf(C1, KIM)
        val theirs = player.existingZone(inside)!!; val was = renderers.loadSettings()
        val version = theirs.version
        for (mode in listOf("device", "shared")) {
            renderers.saveSettings("queue_mode" to mode)
            for (client in listOf(C1, C3, inside.partition(":").third)) {
                for (h in listOf(dictOf("X_Wax_Client" to client), dictOf("X_Wax_Client" to client, "X_Wax_Zone" to inside))) {
                    assertNotEqual(json.loads(ask(home, "GET", "/api/player", *h.pairs).third)["queue_length"], 1, h)
                    for ((what, more) in listOf(Pair("select", dictOf()), Pair("power", dictOf("on" to false)), Pair("max_volume", dictOf("max_volume" to 5)), Pair("idle_sleep", dictOf("minutes" to 10)),
                                       Pair("levelling", dictOf("on" to true)), Pair("meters", dictOf("delay_ms" to 5)), Pair("volume_again", dictOf()))) {
                        val body = json.dumps(dictOf("udn" to inside, *more.pairs))
                        assertEqual(ask(home, "POST", "/api/renderers/$what", body, "Content_Type" to "application/json", *h.pairs).first, 404, Pair(mode, what))
                    }
                }
            }
            assertRaises<server.upnp.device.UpnpError> {
                player.choose(C1, player.zone(dev.udn), inside)
            }
            assertNotIn("@", ask(home, "GET", "/api/renderers", "X_Wax_Client" to C1).third.decode())
        }
        assertEqual(Pair(renderers.loadSettings(), theirs.version), Pair(dictOf(*was.pairs, "queue_mode" to "shared"), version))
        atHome("/api/browser/bye", dictOf("client" to inside.partition(":").third, "tab" to "t"), C1)
        assertTrue((renderers.get(inside) as browser.BrowserDevice).seen, "it was not said to have gone")
    }

    @Test fun test_what_was_set_for_a_client_at_home_holds_outside() {
        for ((what, body) in listOf(Pair("max_volume", dictOf("max_volume" to 40)), Pair("levelling", dictOf("on" to true)), Pair("meters", dictOf("delay_ms" to 70)), Pair("idle_sleep", dictOf("minutes" to 10)))) {
            syncAtHome(C1)
            assertEqual(atHome("/api/renderers/$what", dictOf("udn" to "browser:$C1", *body.pairs), C1)[0], 200, what)
        }
        sync("kim", C1)
        val state = sync("kim", C1, "select")[1]
        assertEqual(Pair(state["max_volume"], state["meters"]["delay_ms"]), Pair(40, 70))
        val mine = items(out("kim", "GET", "/api/renderers", client = C1)[1]["renderers"]).single()
        assertEqual(listOf(mine["max_volume"], mine["levelling"], mine["meters"]["delay_ms"], mine["idle_sleep"]), listOf(40, false, 70, 10), "not levelled twice")
        assertEqual(Pair(levelling.enabled(browser.udnOf(C1)), levelling.enabled(browser.udnOf(C1, KIM))), Pair(true, false))
        out("kim", "POST", "/api/player/volume", dictOf("volume" to 90), client = C1)
        assertEqual((renderers.get(browser.udnOf(C1, KIM)) as browser.BrowserDevice).volume, 40)
    }

    /** What is in the queue already is the new one's, also when nothing is pressed. */
    @Test fun test_another_profile_from_the_owner() {
        sync("kim", C1)
        sync("kim", C1, "select")
        out("kim", "POST", "/api/player/play", dictOf("album_id" to 1), client = C1)
        val pl = player.existingZone(browser.udnOf(C1, KIM))!!
        assertEqual(pl.queue.map { e -> e.by }.toMutableSet(), mutableSetOf("main"))
        val was = pl.version
        sync("kim", C1)
        assertEqual(pl.version, was, "nothing changes as long as nothing changed")
        signin.putPerson(KIM, sam)
        sync("kim", C1)
        assertEqual(pl.queue.map { e -> e.by }.toMutableSet(), mutableSetOf(sam))
        assertNotIn("main", str(out("kim", "GET", "/api/player/queue", client = C1)[1]))
    }

    @Test fun test_a_queue_is_theirs_also_after_a_restart() {
        sync("kim", C1)
        sync("kim", C1, "select")
        out("kim", "POST", "/api/player/play", dictOf("album_id" to 1), client = C1)
        val pl = player._zones[browser.udnOf(C1, KIM)]!!
        pl._saveQueue()
        assertEqual(json.loads(pl.queueFile!!.readText())["udn"], "browser:$C1", "as versions before wrote it")
        player.endBrowser(pl)
        for ((who, address, theirs) in listOf(Triple("sam", SAM, 0), Triple("kim", KIM, 2))) {
            sync(who, C1)
            sync(who, C1, "select")
            assertEqual(len(player._zones[browser.udnOf(C1, address)]!!.queue), theirs, who)
        }
        assertEqual(player.zone("browser:$C1").queue, listOf<Any?>(), "nor a browser at home that says it is this one")
    }

    @Test fun test_only_the_last_queues_are_kept() {
        val queues = root / "queues"
        queues.mkdir(existOk = true)
        for (n in 0 until 6) {
            for (whose in listOf("kim@example.com", "sam@example.com", "")) {
                val f = player._queueFile("browser:$n", whose)
                f.writeText("{}")
                os.utime(f, Pair(1000 + n, 1000 + n))
            }
        }
        patch(player, "QUEUES_KEPT", 2) {
            sync("kim", C1)
        }
        val old = player._queueFile("browser:$C2", "sam@example.com")
        old.writeText("{}")
        os.utime(old, Pair(1, 1))
        patch(player, "QUEUES_KEPT", 6) {
            sync("sam", C2)
        }
        assertTrue(old.exists(), "the one that comes back just now")
        val there = { whose: String -> (0 until 6).filter { n -> player._queueFile("browser:$n", whose).exists() } }
        assertEqual(Triple(there("kim@example.com"), there("sam@example.com"), there("")), Triple(listOf(4, 5), (0 until 6).toList(), (0 until 6).toList()))
    }

    /** Not in Python. */
    @Test fun test_radio_is_for_home_only() {
        for (on in listOf(false, true)) {
            renderers.saveSettings("radio" to on)
            val (status, answer) = out("kim", "POST", "/api/player/play", dictOf("station" to 1), client = C1)
            assertEqual(listOf(status, answer["error"]), listOf(403, "radio plays at home only"))
            for ((method, path) in listOf("GET" to "/api/radio", "GET" to "/api/settings/radio", "POST" to "/api/radio/look", "POST" to "/api/settings/radio")) {
                assertIn(out("kim", method, path, if (method == "POST") dictOf("on" to true) else null)[0], listOf(403, 404), path)
            }
        }
    }

    @Test fun test_a_playlist_plays_for_its_own_person_only() {
        val ours = playlists.create(dictOf("name" to "Kim's", "track_ids" to mutableListOf(2, 1))).str("id")
        val theirs = profiles.use(sam) {
            playlists.create(dictOf("name" to "Sam's", "track_ids" to mutableListOf(1)))["id"]
        }
        sync("kim", C1)
        sync("kim", C1, "select")
        for (path in listOf("/api/player/play", "/api/player/queue/add")) {
            val (status, state) = out("kim", "POST", path, dictOf("playlist" to ours), client = C1)
            assertEqual(Pair(status, state["track"]["id"]), Pair(200, 2))
            for (h in listOf(dictOf(), dictOf("X_Wax_Profile" to sam))) {  // whatever the request says of who it is
                assertEqual(out("kim", "POST", path, dictOf("playlist" to theirs), *h.pairs, client = C1), Pair(404, dictOf("error" to "not found")))
            }
            assertEqual(out("kim", "POST", path, dictOf("playlist" to "z".repeat(32)), client = C1), Pair(404, dictOf("error" to "not found")))
        }
    }

    val ONE = "one-made-by-chance-1"
    val CHANGES = listOf(Pair("add", dictOf("track_ids" to mutableListOf(1))), Pair("remove", dictOf("items" to mutableListOf(1))), Pair("put_back", dictOf("items" to mutableListOf(1))), Pair("move", dictOf("items" to mutableListOf(2), "after" to 0)),
               Pair("rename", dictOf("name" to "Mine now")), Pair("delete", dictOf()), Pair("restore", dictOf()), Pair("purge", dictOf()))

    /** Each address of a playlist, and the two that play it. */
    open fun everyWay(playlist: Any?): Sequence<Triple<String, String, Dict?>> = sequence {
        yield(Triple("GET", "/api/playlists/${s(playlist)}", null))
        for ((what, body) in CHANGES) {
            yield(Triple("POST", "/api/playlists/${s(playlist)}/${s(what)}", body))
        }
        for (path in listOf("/api/player/play", "/api/player/queue/add")) {
            yield(Triple("POST", path, dictOf("playlist" to playlist)))
        }
    }

    open fun asDevice(method: String, path: String, body: Any?, key: String = "k", profile: String? = null): Pair<Int, Any?> {
        val who = dictOf("session" to "s", "device" to "d1", "address" to "", "profile" to (profile or { sam }))
        patch(invitation, "byKey",
            { k: Any? -> if (k == key) who else null }) { patch(invitation, "bySession",
            { _: Any? -> who }) { patch(invitation, "used") {
            val data = if (body == null) null else json.dumps(body)
            val (status, _, said) = ask(door_, method, path, data, "Content_Type" to "application/json", "X_Wax_Key" to "k", "X_Wax_Client" to "a-device-of-sam-1")
            return Pair(status, json.loads(said))
        } } }
    }

    @Test fun test_all_changes_are_tried() {
        assertEqual(CHANGES.map { (w, _) -> w }.toList(), playlists.CHANGES)
    }

    open fun podcastsOn() {
        val p = patcher(podcasts, "ready", { true })
        p.start()
        addCleanup { p.stop() }
    }

    /** What makes the server fetch something is for home; a feed's address may hold a key and is not told. */
    @Test fun test_podcasts_of_ones_own() {
        val there = Pair(test_podcastfeed.answered(""), test_podcastfeed.feed(test_podcastfeed.item(1)))
        assertEqual(out("kim", "GET", "/api/podcasts")[0], 404, "off at first")
        assertEqual(out("kim", "POST", "/api/settings/podcasts", dictOf("on" to true))[0], 403, "turned on at home only")
        podcastsOn()
        patch(podcasts, "_read", returnValue = there) { patch(config, "METADATA_ONLINE", true) {
            podcasts.add(podcasts.look("https://files.example/feed?key=secret")["found"])
            for (what in listOf("look", "add", "check")) {
                assertEqual(out("kim", "POST", "/api/podcasts/$what", dictOf("link" to "https://files.example/feed"))[0], 403)
            }
        } }
        val one = out("kim", "GET", "/api/podcasts/1")[1]
        assertNotIn("secret", json.dumps(one))
        val n = one["items"][0]["id"]
        var asked: List<Triple<String, String, Dict?>> = listOf(
            Triple("GET", "/api/podcasts/1", null),
            Triple("GET", "/api/podcasts/episodes/${s(n)}", null),
            Triple("POST", "/api/podcasts/episodes/${s(n)}", dictOf("played" to true)),
        )
        asked += listOf(Triple("POST", "/api/podcasts/1/remove", dictOf()), Triple("POST", "/api/podcasts/1/restore", dictOf()))
        for ((method, path, body) in asked) {
            assertEqual(out("sam", method, path, body), Pair(404, dictOf("error" to "not found")), path)
            assertEqual(out("kim", method, path, body)[0], 200, path)
        }
        assertEqual(out("sam", "GET", "/api/podcasts")[1], dictOf("podcasts" to mutableListOf<Any?>(), "go_on" to null))
        for ((who, status, likes) in listOf(Triple("sam", 404, listOf<Any?>()), Triple("kim", 200, listOf(n)))) {
            assertEqual(out(who, "POST", "/api/like", dictOf("kind" to "episode", "id" to n, "liked" to true))[0], status)
            assertEqual(out(who, "GET", "/api/podcasts/liked")[1]["items"].map { e -> e["id"] }, likes)
        }
        val mark = dictOf("id" to "a".repeat(32), "episode" to n, "position" to 5, "comment" to "mine")
        for ((who, status) in listOf(Pair("sam", 404), Pair("kim", 200), Pair("sam", 404))) {
            assertEqual(out(who, "POST", "/api/podcasts/bookmark", mark)[0], status)
        }
        assertEqual(out("sam", "POST", "/api/podcasts/bookmark", dictOf("id" to "a".repeat(32), "gone" to true))[0], 200, "only their own number is written down")
        assertEqual(out("kim", "GET", "/api/podcasts/episodes/${s(n)}")[1]["marks"].map { m -> m["comment"] }, listOf("mine"))
        for ((who, comments) in listOf(Pair("sam", listOf<Any?>()), Pair("kim", listOf<Any?>("mine")))) {
            val (status, said) = out(who, "GET", "/api/podcasts/bookmarks", "X_Wax_Profile" to "main")
            assertEqual(Pair(status, said["items"].map { m -> m["comment"] }), Pair(200, comments), who)
        }
        assertEqual(ask(door_, "GET", "/api/podcasts/bookmarks").first, ask(door_, "GET", "/api/podcasts/liked").first, "a stranger")
        assertEqual(out("kim", "POST", "/api/podcasts/episodes/${s(n)}", dictOf("played" to "yes"))[0], 400)
    }

    /** All that home can do with them, as somebody who signed in and as a device that was let in. */
    @Test fun test_playlists_of_ones_own() {
        sync("kim", C1)
        for ((who, ask) in listOf(Pair("kim", { m: String, p: String, b: Any? -> out("kim", m, p, b, client = C1) }), Pair("device", { m: String, p: String, b: Any? -> asDevice(m, p, b) }))) {
            val name = "list-of-$who-0123456789"
            val (status, made) = ask("POST", "/api/playlists", dictOf("name" to "Sunday", "id" to name, "track_ids" to mutableListOf(1, 2)))
            assertEqual(Triple(status, made["tracks"], made["added"]), Triple(200, 2, listOf(1, 2)), who)
            assertEqual(ask("GET", "/api/playlists", null).second["playlists"].map { p -> p["id"] }, listOf(name))
            for ((what, body) in CHANGES) {
                if (what == "restore") {
                    assertEqual(ask("GET", "/api/playlists/$name", null), Pair(404, dictOf("error" to "not found")), "deleted")
                    assertEqual(ask("GET", "/api/playlists?deleted=1", null).second["playlists"].map { p -> p["id"] }, listOf(name))
                }
                if (what == "purge") {
                    assertEqual(ask("GET", "/api/playlists/$name", null).second["items"].map { i -> i["item"] }, listOf(2, 1, 3))
                    ask("POST", "/api/playlists/$name/delete", dictOf())
                }
                assertEqual(ask("POST", "/api/playlists/$name/${s(what)}", body).first, 200, Pair(who, what))
            }
            assertEqual(ask("GET", "/api/playlists", null).second, dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0))
        }
    }

    /** To the letter the same as one that never was, whoever asks and whatever they say of who they are; and nothing happens to it. */
    @Test fun test_a_playlist_of_somebody_else_is_not_there() {
        for ((c, who) in listOf(Pair(C1, "kim"), Pair(C2, "sam"))) {
            sync(who, c)
        }
        val ours = playlists.create(dictOf("name" to "Kim's", "track_ids" to mutableListOf(1, 2))).str("id")
        val gone = playlists.create(dictOf("name" to "Gone", "track_ids" to mutableListOf(1, 2))).str("id")
        playlists.change(gone, "delete", dictOf())
        val before = Pair(playlists.get(ours), playlists.listing(deleted = true))
        val asks = listOf(
            { m: String, p: String, b: Any? -> out("sam", m, p, b, client = C2) },
            { m: String, p: String, b: Any? -> out("sam", m, p, b, "X_Wax_Profile" to "main", "X_Wax_Admin" to token, client = C2) },
            { m: String, p: String, b: Any? -> asDevice(m, p, b) },
        )
        for (ask in asks) {
            for (theirs in listOf(ours, gone, "never-made-by-anybody")) {
                for ((method, path, body) in everyWay(theirs)) {
                    assertEqual(ask(method, path, body), Pair(404, dictOf("error" to "not found")), Pair(method, path))
                }
            }
            assertEqual(ask("GET", "/api/playlists?track=1", null).second, dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0))
            assertEqual(ask("GET", "/api/playlists?deleted=1", null).second, dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0))
            for (theirs in listOf(ours, gone)) {
                assertEqual(ask("POST", "/api/playlists", dictOf("name" to "x", "id" to theirs)), Pair(409, dictOf("error" to "choose another id")))
            }
        }
        for ((method, path, body) in everyWay(ours)) {  // nor is a page of one's own from before a way to it
            val (status, headers, said) = this.ask(door_, method, path, if (truthy(body)) json.dumps(body) else null, "Cookie" to "${door.SESSION}=sam", "If_None_Match" to "*", "Content_Type" to "application/json", "X_Wax_Client" to C2)
            assertEqual(Triple(status, said, headers["ETag"]), Triple(404, b("{\u0022error\u0022: \u0022not found\u0022}"), null), path)
        }
        assertEqual(Pair(playlists.get(ours), playlists.listing(deleted = true)), before)
    }

    @Test fun test_playlists_are_shut_for_strangers_and_other_websites() {
        val ours = playlists.create(dictOf("name" to "Kim's", "track_ids" to mutableListOf(1, 2))).str("id")
        val before = playlists.get(ours)
        val every = (listOf(Triple("GET", "/api/playlists", null), Triple("GET", "/api/playlists?deleted=1", null), Triple("POST", "/api/playlists", dictOf("name" to "x"))) + everyWay(ours) + everyWay("never-made-by-anybody")).toMutableList()
        patch(playlists, "_mine", sideEffect = AssertionError("asked for a stranger")) {
            for ((method, path, body) in every) {
                val data = if (body == null) body else json.dumps(body)
                for (h in listOf(dictOf(), dictOf("X_Wax_Profile" to "main", "X_Wax_Admin" to token), dictOf("Cookie" to "${door.SESSION}=nobody"))) {
                    val (status, _, said) = ask(door_, method, path, data, "Content_Type" to "application/json", *h.pairs)
                    assertEqual(Pair(status, json.loads(said)), Pair(401, dictOf("error" to "sign in first", "sign_in" to true)), path)
                }
                if (method == "POST") {
                    val (status, said) = out("kim", method, path, body, client = C1, h = arrayOf("Origin" to "https://elsewhere.example"))
                    assertEqual(Pair(status, said), Pair(403, dictOf("error" to "this did not come from Wax Player's own page")), path)
                }
            }
        }
        assertEqual(out("kim", "GET", "/api/playlists/${s(ours)}")[1], before)
        addCleanup { signin._ended.clear() }
        assertEqual(out("kim", "POST", "/auth/out", dictOf())[0], 200)
        for ((method, path, body) in every) {
            assertEqual(out("kim", method, path, body)[0], 401, "signed out")
        }
        assertEqual(playlists.get(ours), before)
    }

    @Test fun test_no_other_word_of_a_playlist_answers() {
        for ((method, tail) in listOf(Pair("POST", "/share"), Pair("POST", "/add/x"), Pair("POST", ""), Pair("GET", "/add"), Pair("GET", "/x"), Pair("DELETE", ""))) {
            assertEqual(out("kim", method, "/api/playlists/$ONE$tail", if (method == "GET") null else dictOf())[0], 403, Pair(method, tail))
        }
        for (bad in listOf("short", "x".repeat(65), "..%2f..%2fdata%2fuser", ONE + "%0a")) {
            assertEqual(out("kim", "GET", "/api/playlists/${s(bad)}")[0], 403, bad)
        }
    }

    @Test fun test_a_playlist_says_nothing_of_the_house() {
        val ours = out("kim", "POST", "/api/playlists", dictOf("name" to "Sunday", "track_ids" to mutableListOf(1, 2)))[1]["id"] as String
        val c = database.conn()
        c.execute("DELETE FROM tracks WHERE id = 2")
        c.commit()
        val said = mutableListOf<Any?>()
        val told = patch(builtins, "print") { told ->
            said.addAll(listOf("/api/playlists/${s(ours)}", "/api/playlists", "/api/playlists?track=1").map { p -> out("kim", "GET", p)[1] })
            said.addAll(CHANGES.cut(0, 5).map { (what, body) -> out("kim", "POST", "/api/playlists/${s(ours)}/$what", body)[1] })
            told
        }
        assertEqual(said[0]["items"].map { i -> i["id"] }, listOf(1, null))
        assertEqual(items(said[0]["items"][1]).toMutableSet(), mutableSetOf("item", "id", "title", "artist", "album", "album_id", "art_hash", "duration", "liked"))
        for (no in listOf("secret-music", "volume9", ".flac", "A/0")) {
            assertNotIn(no, json.dumps(said))
        }
        val lines = told.callArgsList.map { call -> str(call.args[0]) }
        assertTrue(lines.any { x -> "/api/playlists/.../rename" in x }, lines)
        assertFalse(lines.filter { x -> ours in x })
        val headers = ask(door_, "GET", "/api/playlists", "Cookie" to "${door.SESSION}=kim").second
        assertIn("private", headers["Cache-Control"])
        assertIn("Cookie", headers["Vary"])
    }

    @Test fun test_a_change_of_a_playlist_has_its_size_and_its_turn() {
        val ours = playlists.create(dictOf("name" to "Sunday", "track_ids" to mutableListOf(1, 2))).str("id")

        fun body(size: Int): String {  // of many tracks that are not there, and one that is
            return json.dumps(dictOf("track_ids" to mutableListOf(1))).ljust(size)
        }

        fun ask(where: Pair<String, Int>, size: Int): Pair<Int, Any?> {
            val h = if (where == door_) dictOf("Cookie" to "${door.SESSION}=kim") else dictOf()
            val (status, _, said) = ask(where, "POST", "/api/playlists/${s(ours)}/add", body(size), "Content_Type" to "application/json", *h.pairs)
            return Pair(status, (json.loads(said) as Dict)["error"])
        }

        assertEqual(ask(door_, 64 * 1024), Pair(200, null))
        for (size in listOf(64 * 1024 + 1, 900_000)) {
            assertEqual(ask(door_, size), Pair(413, "the request is too big"))
            assertEqual(ask(home, size), Pair(200, null))
        }
        sync("kim", C1)
        val before = playlists.get(ours)
        val busy = (listOf(Triple("GET", "/api/playlists", null), Triple("POST", "/api/playlists", dictOf("name" to "x"))) + everyWay(ours)).toMutableList()
        patch(door, "HEAVY_WAIT", 0.02) { door._reading.hold {
            for ((method, path, what) in busy) {
                val (status, said) = out("kim", method, path, what, client = C1)
                assertEqual(Pair(status, said["error"]), Pair(if ("player" in path) 409 else 503, door.BUSY), path)
            }
        } }
        settles({ Pair(door._reading._value, door._heavy._now.toMutableMap()) }, Pair(1, dictOf()), "every turn given back")
        assertEqual(playlists.get(ours), before)
        patch(door, "MOST_HEAVY", 0) { patch(door, "_heavy", door.Each(0)) {
            assertEqual(busy.map { (m, p, b) -> out("kim", m, p, b, client = C1)[1]["error"] }.toMutableSet(), mutableSetOf(door.BUSY))
        } }
    }

    @Test fun test_a_long_playlist_is_not_read_to_be_refused() {
        sync("kim", C1)
        val ours = playlists.create(dictOf("name" to "Long", "track_ids" to mutableListOf(1, 2, 1, 2))).str("id")
        for (path in listOf("/api/player/play", "/api/player/queue/add")) {
            val (status, said) = patch(player, "MOST_OUTSIDE", 3) { patch(playlists, "get", sideEffect = AssertionError("read")) {
                out("kim", "POST", path, dictOf("playlist" to ours), client = C1)
            } }
            assertEqual(Pair(status, said["error"]), Pair(409, "from outside, a queue holds 3 tracks at most"))
        }
        settles({ door._reading._value }, 1, "the turn given back")
    }

    /** What can be played, not what was taken out or is gone; and nobody waits for the player. */
    @Test fun test_what_counts_to_play_and_for_how_long() {
        sync("kim", C1)
        sync("kim", C1, "select")
        val c = database.conn()
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, codec, album_id)" +
                  " VALUES (3, 'A/03.flac', 'A', 0, 0, 'Song 3', 'Artist', 'Album', 3, 200, 'flac', 1)")
        val ours = playlists.create(dictOf("name" to "Mixed", "track_ids" to mutableListOf(1, 2, 1, 2, 3))).str("id")
        playlists.change(ours, "remove", dictOf("items" to mutableListOf(4)))
        c.execute("DELETE FROM tracks WHERE id = 3")
        c.commit()
        val turns = mutableListOf<Any?>(); val play = original(player.Player::class, "playTracks")

        fun played(pl: Any?, ids: Any?, start: Any?, shuffle: Any?): Any? {
            turns.add(door._reading._value)
            return play(pl, ids, start, shuffle)
        }

        val (status, state) = patch(player, "MOST_OUTSIDE", 3) { patch(player.Player::class, "playTracks", ::played) {
            out("kim", "POST", "/api/player/play", dictOf("playlist" to ours), client = C1)
        } }
        assertEqual(Triple(status, state["queue_length"], turns), Triple(200, 3, listOf(1)))
    }

    @Test fun test_a_queue_has_an_end() {
        sync("kim", C1)
        sync("kim", C1, "select")
        patch(player, "MOST_OUTSIDE", 3) {
            assertEqual(out("kim", "POST", "/api/player/play", dictOf("track_ids" to mutableListOf(1, 2, 1, 2)), client = C1)[0], 409)
            assertEqual(out("kim", "POST", "/api/player/play", dictOf("track_ids" to mutableListOf(1, 2)), client = C1)[0], 200)
            assertEqual(out("kim", "POST", "/api/player/queue/add", dictOf("track_ids" to mutableListOf(1, 2)), client = C1)[0], 409)
            assertEqual(out("kim", "POST", "/api/player/queue/add", dictOf("track_ids" to mutableListOf(1)), client = C1)[0], 200)
            player.zone(dev.udn)._roomFor(4)  // home has no such end
        }
    }

    @Test fun test_the_queue_mode_of_the_house_is_not_theirs() {
        renderers.saveSettings("queue_mode" to "shared")
        sync("kim", C1)
        sync("kim", C1, "select")
        assertEqual(out("kim", "POST", "/api/player/play", dictOf("album_id" to 1), client = C1)[1]["zone"], "browser:$C1")
        assertEqual(player.zone(dev.udn).queue, listOf<Any?>())
        assertEqual(renderers.loadSettings()["renderer_udn"], dev.udn)
    }

    @Test fun test_a_seek_of_a_device_at_home_does_not_move_their_music() {
        val (status, said) = patch(seektime, "takeHint", sideEffect = AssertionError("taken from the device it is for")) {
            out("kim", "GET", "/media/1", "Range" to "bytes=599000-")
        }
        assertEqual(Pair(status, len(said)), Pair(206, 1000))
    }

    // ── nobody uses up the server ──

    /** The answer is here a moment before its place is free: so the first good one counts, another at once could find it taken. */
    open fun settles(look: () -> Any?, to: Any?, said: Any?) {
        val until = time.monotonic() + 5
        var now: Any?
        while (true) {
            now = look()
            if (!(!eq(now, to) && time.monotonic() < until)) break
            time.sleep(0.01)
        }
        assertEqual(now, to, said)
    }

    @Test fun test_browsers_for_each() {
        for (n in 0 until player.EACH_BROWSERS) {
            assertEqual(sync("kim", "browser-of-kim-$n")[0], 200)
        }
        assertEqual(sync("kim", "one-more-browser")[0], 503)
        assertEqual(sync("sam", C2)[0], 200)
        sync("kim", "browser-of-kim-0", "bye")
        assertEqual(sync("kim", "one-more-browser")[0], 200, "in the place of one that closed")
    }

    @Test fun test_answers_music_and_listening_for_each() {
        for ((share, path, most) in listOf(
            Triple(door._answers, "/api/hello", door.MOST_EACH),
            Triple(door._files, "/media/1", door.MOST_FILES),
            Triple(door._listening, "/api/events", door.MOST_LISTENING),
            Triple(door._drawing, "/api/tracks/1/waveform", door.MOST_DRAWN),
            Triple(door._drawing, "/api/tracks/1/meters", door.MOST_DRAWN),
        )) {
            for (_ in 0 until most) {
                assertTrue(share.enter(KIM))
            }
            assertEqual(out("kim", "GET", path, client = C1)[0], 503, path)
            if (path != "/api/events") {
                assertNotEqual(out("sam", "GET", path)[0], 503, path)
            }
            for (_ in 0 until most) {
                share.leave(KIM)
            }
            settles({ share._now.toMutableMap() }, dictOf(), "all given back")
        }
        assertEqual(out("kim", "GET", "/media/1")[0], 200)
    }

    /** Another profile for a person, or for a device of its own: its open connection says nothing more, and ends. The others' go on. */
    @Test fun test_what_plays_is_told_to_nobody_under_an_old_profile() {
        val key = secrets.tokenUrlsafe(32)
        val device = dictOf("id" to "d1", "name" to "Tablet", "profile" to "main", "made" to time.time(), "used" to time.time(), "late" to false)
        signin._save("devices.json", dictOf("devices" to dictOf(signin._hash(key) to device), "waiting" to dictOf()))
        val said = dictOf("n" to 0)

        fun listen(vararg headers: Pair<String, Any?>): http.client.HTTPResponse {
            val c = http.client.HTTPConnection(door_.first, door_.second, timeout = 5)
            addCleanup { c.close() }
            c.request("GET", "/api/events", headers = dictOf("X-Wax-Client" to C1, *headers))
            val r = c.getresponse()
            assertEqual(r.status, 200)
            return r
        }

        fun event(r: http.client.HTTPResponse): Any? {
            val line = r.readline()
            return if (line.isNotEmpty() && r.readline().contentEquals(b("\n"))) json.loads(line.removeprefix(b("data: "))) else null
        }

        for ((changes, mine) in listOf(
            Pair({ signin.putPerson(KIM, sam) }, dictOf("Cookie" to "${door.SESSION}=kim")),
            Pair({ invitation.change("d1", sam) }, dictOf("X-Wax-Key" to key)),
        )) {
            patch(
                door, "LOOK_AGAIN", 0.05) { patch(
                events, "LOOK", 0.01) { patch(
                handler.Handler::class, "_glance", { _: Any? -> dictOf("n" to said["n"], "who" to profiles.current()) }) {
                val one = listen(*mine.pairs); val other = listen("Cookie" to "${door.SESSION}=sam")
                assertEqual(Pair(event(one)["who"], event(other)["who"]), Pair("main", sam))
                time.sleep(0.1)
                changes()
                said["n"] = said.int("n") + 1
                assertEqual(event(other)["n"], said["n"])
                assertFalse(event(one), "not one word more")
                val again = listen(*mine.pairs)
                assertEqual(event(again)["who"], sam, "it comes back as the new one")
                for (r in listOf(other, again)) {
                    r.close()
                }
            } } }
        }
    }

    /** Home reads the library through the same door: one at a time, whoever asks and however often. */
    @Test fun test_heavy_answers_take_turns() {
        val now = mutableListOf<Int>(); val most = mutableListOf<Int>(); val lock = threading.Lock(); val hold = threading.Event()
        val albums = original(database, "listAlbums")

        fun slow(): Any? {
            lock.hold {
                now.add(1)
                most.add(len(now))
            }
            hold.wait(5)
            lock.hold {
                now.removeLast()
            }
            return albums()
        }

        val got = sharedList<Int>()
        val ask = { who: String -> got.add(out(who, "GET", "/api/albums").first) }
        patch(database, "listAlbums", ::slow) {
            val asking = (List(door.MOST_HEAVY + 3) { "kim" } + List(2) { "sam" }).map { who -> threading.Thread(target = { ask(who) }) }
            for (t in asking) {
                t.start()
            }
            settles({ got.toList() }, List(3) { 503 }, "more of them do not even wait")
            time.sleep(0.2)
            assertEqual(got.toList(), List(3) { 503 }, "and the others do")
            assertEqual(out("kim", "GET", "/api/hello")[0], 200, "what is light goes on")
            hold.set()
            for (t in asking) {
                t.join(10)
            }
        }
        assertEqual(Pair(most.max(), got.count { it == 200 }), Pair(1, door.MOST_HEAVY + 2))
        patch(door, "HEAVY_WAIT", 0.05) { door._reading.hold {
            assertEqual(out("kim", "GET", "/api/albums")[0], 503)
            assertEqual(out("kim", "POST", "/api/outbox", dictOf())[0], 503, "names are looked for in the whole library")
        } }
        assertEqual(out("kim", "POST", "/api/outbox", dictOf())[0], 400)
        patch(database, "listAlbums", sideEffect = ValueError()) {
            for (_ in 0 until 3) {
                out("kim", "GET", "/api/albums")
            }
        }
        settles({ Pair(door._reading._value, door._heavy._now.toMutableMap()) }, Pair(1, dictOf()), "every turn given back")
    }

    @Test fun test_a_reader_that_dawdles_holds_no_turn() {
        val h = door.DoorHandler()
        door._reading.acquire()
        h._reads = true
        h._read()
        h._read()
        assertEqual(door._reading._value, 1)
    }

    @Test fun test_only_their_own_browsers_make_room() {
        sync("sam", C2)
        sync("sam", C2, "bye")
        for (n in 0 until player.EACH_BROWSERS) {
            sync("kim", "browser-of-kim-$n")
        }
        assertEqual(sync("kim", "one-more-browser")[0], 503)
        assertIsNotNone(player.existingZone(browser.udnOf(C2, SAM)))
    }

    @Test fun test_a_copy_is_asked_for_by_name() {
        val get = patch(smaller, "get", sideEffect = TimeoutError()) { get -> patch(smaller, "size", returnValue = 1000) {
            out("kim", "GET", "/api/files/1?small=1")
            get
        } }
        assertEqual(get.callArgs!!.args.cut(-2), Pair(true, KIM))
    }

    @Test fun test_the_outline_of_a_file_is_made_as_for_outside() {
        val soon = patch(
            waveform, "soon") { soon -> patch(
            smaller, "get", sideEffect = TimeoutError()) { patch(
            smaller, "size", returnValue = 1) {
            for (path in listOf("/api/files/1", "/api/files/2?small=1")) {
                out("kim", "GET", path)
            }
            soon
        } } }
        assertEqual(soon.callArgsList.map { c -> Pair((c.args[0] as Path).name, c.args[2]) }, listOf(Pair("01.flac", true), Pair("02.flac", true)))
    }

    /** Two people hear one track of one copy; whoever is taken off the list hears no more of it, the other goes on. */
    @Test fun test_music_made_smaller_while_it_plays() {
        val c = database.conn()
        for (n in listOf(1, 2)) {  // as a scan would have it
            c.execute("UPDATE tracks SET size = 600000, mtime = ? WHERE id = ?", (config.MUSIC_DIR / "A/0$n.flac").stat().stMtime, n)
        }
        c.commit()
        val go = threading.Event(); val made = sharedList<Any?>()
        addCleanup { go.set() }

        fun make(job: streamed.Job): Any? {
            made.add(job.outside)
            with_(job.copy.path.open("wb", buffering = 0)) { f ->
                streamed._write(job, f, b("m".repeat(1000)))
                go.wait(10)
                streamed._write(job, f, b("m".repeat(int(job.copy.size - 1000))))
            }
            return ""
        }

        fun listen(who: String): http.client.HTTPResponse {
            val c = http.client.HTTPConnection(door_.first, door_.second, timeout = 10)
            addCleanup { c.close() }
            c.request("GET", "/api/files/1.mp3?stream=1", headers = dictOf("Cookie" to "${door.SESSION}=$who"))
            val r = c.getresponse()
            assertEqual(Pair(r.status, r.headers["Cache-Control"]), Pair(200, "private, no-store"))
            assertEqual(r.read(1000), b("m".repeat(1000)))
            return r
        }

        patch(
            smaller, "DIR", root / "smaller") { patch(
            smaller, "size", returnValue = 1000) { patch(
            smaller, "_sweepLater") { patch(
            waveform, "soon") { patch(
            streamed, "encoder", returnValue = "abcdef01") { patch(
            streamed, "_make", ::make) { patch(
            door, "LOOK_AGAIN", 0.1) {
            assertEqual(out("kim", "GET", "/api/files/1.mp3?stream=1")[0], 410, "off, as it is at first")
            assertEqual(out("kim", "POST", "/api/settings/small_stream", dictOf("on" to true))[0], 403, "turned on at home only")
            assertNotIn("compressed", sync("kim", C1)[1])
            renderers.saveSettings("small_stream" to true)
            assertTrue(sync("kim", C1)[1]["compressed"], "the page is told")
            val here = dictOf("client" to C1, "tab" to "h", "name" to "Phone", "report" to dictOf())
            assertNotIn("compressed", atHome("/api/browser/sync", here, C1)[1], "not at home")
            val kim = listen("kim"); val sam = listen("sam")
            assertEqual(made.toList(), listOf(true), "one copy, in the place for outside")
            signin.removePerson(SAM)
            val began = time.monotonic()
            assertRaises<Exception> {
                sam.read()
            }
            assertLess(time.monotonic() - began, 4, "while they wait, not when the next byte comes")
            go.set()
            assertEqual(len(kim.read()) + 1000, int(kim.headers["Content-Length"]))
            settles({ streamed._jobs.toMutableMap() }, dictOf(), "made")
            settles({ door._files._now.toMutableMap() }, dictOf(), "all given back")
        } } } } } } }
    }

    @Test fun test_smaller_copies_for_each() {
        for (n in 0 until smaller.MOST_EACH) {
            smaller._away["copy-$n"] = KIM
        }
        addCleanup { smaller._away.clear() }
        assertRaises<TimeoutError> {
            smaller.get(config.MUSIC_DIR / "A/01.flac", "v", null, true, KIM)
        }
        patch(smaller, "_work", { job: Any?, _: Any?, _: Any?, _: Any?, _: Any?, _: Any? -> (job as concurrent.futures.Future<Any?>).setResult(null) }) {
            assertIsNone(smaller.get(config.MUSIC_DIR / "A/01.flac", "v", null, true, SAM))
        }
    }

    @Test fun test_strangers_do_not_stay_and_do_not_fill_it() {
        patch(door, "COMING", 0.6) { patch(door, "MOST_COMING", 3) { patch(door, "room", { 8 }) {
            val where = serve(door::DoorHandler) { a, c -> door.DoorServer(a, c) }
            val slow = (0 until 3).map { _ -> socket.createConnection(where, timeout = 10) }
            for (s in slow) {
                addCleanup { s.close() }
                s.sendall(b("GET /api/hello HTTP/1.1\r\nX: "))
            }
            time.sleep(0.1)
            val began = time.monotonic()
            val oneMore = socket.createConnection(where, timeout = 10)
            addCleanup { oneMore.close() }
            assertEqual(_end(oneMore), b(""), "no room for more of them")
            assertLess(time.monotonic() - began, 0.4, "at once")
            val drip = threading.Thread(target = { _drip(slow[0]) }, daemon = true)
            drip.start()
            for (s in slow) {
                _end(s)
            }
            assertLess(time.monotonic() - began, 5, "also the one that sends a letter now and then")
            settles({ _status(where) }, 200, "room again, a moment after they were cut")
        } } }
    }

    open fun _status(where: Pair<String, Int>): Int {
        try {
            return ask(where, "GET", "/auth/").first
        } catch (e: OSError) {
            return 0
        }
    }

    companion object {
        fun _end(s: socket.socket): ByteArray {
            try {
                return s.recv(100)
            } catch (e: OSError) {
                return b("")
            }
        }

        fun _drip(s: socket.socket) {
            try {
                for (_ in 0 until 100) {
                    s.sendall(b("a"))
                    time.sleep(0.05)
                }
            } catch (e: OSError) {
                // nothing
            }
        }
    }

    @Test fun test_the_port_has_an_end_of_its_own() {
        patch(door, "MOST_COMING", 100) { patch(door, "room", { 4 }) {
            val where = serve(door::DoorHandler) { a, c -> door.DoorServer(a, c) }
            val began = threading.Semaphore(0)
            val go = threading.Event()
            addCleanup { go.set() }
            patch(Handler::class, "_get", { h: Handler -> Triple(began.release(), go.wait(5), h.sendJson(dictOf())) }) {
                for (who in listOf("kim", "kim", "sam", "sam")) {
                    threading.Thread(target = { ask(where, "GET", "/api/hello", "Cookie" to "${door.SESSION}=$who") }, daemon = true).start()
                    assertTrue(began.acquire(timeout = 5))
                }
                val since = time.monotonic()
                with_(socket.createConnection(where, timeout = 4)) { s ->
                    assertEqual(_end(s), b(""), "all taken")
                }
                assertLess(time.monotonic() - since, 2, "at once")
                go.set()
            }
        } }
    }

    @Test fun test_one_person_never_fills_it() {
        val where = patch(door, "room", { 8 }) {
            serve(door::DoorHandler) { a, c -> door.DoorServer(a, c) }
        }
        for (_ in 0 until 4) {
            door._answers.enter(KIM)
        }
        try {
            assertEqual(ask(where, "GET", "/api/hello", "Cookie" to "${door.SESSION}=kim").first, 503)
            assertEqual(ask(where, "GET", "/api/hello", "Cookie" to "${door.SESSION}=sam").first, 200)
        } finally {
            for (_ in 0 until 4) {
                door._answers.leave(KIM)
            }
        }
    }

    @Test fun test_what_they_send_has_its_time_too() {
        patch(door, "COMING", 0.5) {
            val where = serve(door::DoorHandler) { a, c -> door.DoorServer(a, c) }
            with_(socket.createConnection(where, timeout = 10)) { s ->
                s.sendall("POST /api/like HTTP/1.1\r\nCookie: ${door.SESSION}=kim\r\nContent-Type: application/json\r\nContent-Length: 5000\r\n\r\n{".encode())
                threading.Thread(target = { _drip(s) }, daemon = true).start()
                val began = time.monotonic()
                _end(s)
                assertLess(time.monotonic() - began, 3)
            }
        }
    }

    @Test fun test_somebody_who_is_in_stays() {
        patch(door, "COMING", 0.3) {
            val where = serve(door::DoorHandler) { a, c -> door.DoorServer(a, c) }
            patch(Handler::class, "_get", { h: Handler -> Pair(time.sleep(1.2), h.sendJson(dictOf("ok" to true))) }) {
                assertEqual(ask(where, "GET", "/api/hello", "Cookie" to "${door.SESSION}=kim").first, 200)
            }
        }
    }

    @Test fun test_room_is_left_for_home() {
        for ((there, most) in listOf(Pair(256L, 64), Pair(16L, 8), Pair(1_000_000L, door.MOST_OPEN), Pair(resource.RLIM_INFINITY, door.MOST_OPEN))) {
            patch(resource, "getrlimit", { _: Any? -> Pair(there, there) }) {
                assertEqual(door.room(), most)
            }
        }
    }

    // ── the page ──

    /** It ends the profile's listen on every device: from outside it is not there. */
    @Test fun test_incognito_is_a_setting_of_the_house() {
        assertEqual(out("kim", "POST", "/api/player/incognito", dictOf("on" to true), client = C1)[0], 403)
    }

    @Test fun test_no_page_goes_out_without_saying_what_may_run_in_it() {
        val cookie = "${door.SESSION}=kim"
        for (path in listOf("/static/index.html", "/static/sign-in.html", "/static/INDEX.HTML", "/static/js/../index.html")) {
            assertIn(ask(home, "GET", path).first, Pair(403, 404), path)
            assertIn(ask(door_, "GET", path, "Cookie" to cookie).first, Triple(400, 403, 404), path)
        }
        for (path in listOf("/", "/index.html", "/nothing", "/static/nothing.html", "/static/lab/index.html")) {
            for (asWhom in listOf(dictOf("Cookie" to cookie), dictOf())) {
                val (_, headers, _) = ask(door_, "GET", path, *asWhom.pairs)
                if ("text/html" in headers.get("Content-Type", "")) {
                    assertIn("base-uri 'none'", headers.get("Content-Security-Policy", ""), Pair(path, asWhom))
                }
            }
        }
        assertEqual(ask(home, "GET", "/static/lab/index.html").first, 200, "the component lab, at home")
    }

    /** 'self' in the header holds as long as nothing else that is served here can pass for one. */
    @Test fun test_a_script_comes_from_the_page_s_folder_only() {
        val code = (config.STATIC_DIR.parent / "kotlin/server/src/main/kotlin/server").glob("*.kt").sortedBy { it.name }
        assertGreater(len(code), 60)
        for (path in code) {
            val says =
                path.readText(encoding = "utf-8").splitlines().filter { line -> re.search("(java|ecma)script", line, re.I) != null && !line.lstrip().startsWith(listOf("//", "*", "/*")) }
            val ofGuests =  // the one script of a jam's guests, the same for all: the whole line
                "    val JAM_FILES = mapOf(\"/jam\" to Pair(\"page.html\", \"text/html\"), \"/jam/page.js\" to Pair(\"page.js\", \"text/javascript\"), \"/jam/page.css\" to Pair(\"page.css\", \"text/css\"))"
            val known = says.filter { line -> line.startsWith("    val _TEXT = ") || line == ofGuests }  // the first: which files are packed
            assertEqual(says, known, "${path.name}: nothing more")
        }
        for (path in listOf("/api/status", "/")) {
            assertEqual(ask(home, "GET", path).second["X-Content-Type-Options"], "nosniff", path)
        }
    }

    @Test fun test_the_page_knows_that_it_is_outside() {
        val (status, page) = out("kim", "GET", "/")
        assertEqual(status, 200)
        assertIn(b("<html data-outside=\u0022"), page)
        assertNotIn(b("kim"), page)
        assertNotEqual(page, out("sam", "GET", "/")[1], "another person, another mark: another queue in this browser")
        assertNotIn(b("<html data-outside"), ask(this.home, "GET", "/").third)
        val headers = ask(door_, "GET", "/", "Cookie" to "${door.SESSION}=kim").second
        assertEqual(headers["Cache-Control"], "no-store, no-transform")
        val home = ask(this.home, "GET", "/").second
        val again = ask(this.home, "GET", "/", "If_None_Match" to home["ETag"])
        assertEqual(again.first, 304)
        for ((sent, outside) in listOf(Pair(headers, true), Pair(home, false), Pair(again.second, false))) {
            assertEqual(sent["Content-Security-Policy"], pagefiles.may(outside)["Content-Security-Policy"], "only our own scripts run")
        }
        assertNotIn("public", ask(door_, "GET", "/static/vendor/tailwind-3.4.17.js", "Cookie" to "${door.SESSION}=kim").second["Cache-Control"])
        val script = re.search("""src="(/static/js/player\.js\?v=[0-9a-f]{12})"""", (page as ByteArray).decode())!![1]!!
        val kept = ask(door_, "GET", script, "Cookie" to "${door.SESSION}=kim")
        assertEqual(Pair(kept.first, kept.second["Cache-Control"]!!.split(",")[0]), Pair(200, "private"), "kept by this browser only")
        assertIn("immutable", kept.second["Cache-Control"])
        assertNotIn("Cache-Control: private, max-age=31536000", ask(door_, "GET", script).second.items().map { (k, v) -> "$k: $v" }.joinToString("\n"), "a stranger gets no file")
    }
}
