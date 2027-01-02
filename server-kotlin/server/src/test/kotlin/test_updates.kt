/** New versions (server/updates.py) against a pretend GitHub on localhost: the check, offline, the switch, the cache and the ETag,
 * bad tags; what is asked of the launcher (LAN only, confirmed, only the latest, newer, or the version before) and what it answers. */
package test_updates

import base.*
import fake_services.Services
import fake_services.reply
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

class FakeGitHub : http.server.BaseHTTPRequestHandler() {
    companion object {
        var d: Dict? = null  // the state, set per test
    }

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        val d = FakeGitHub.d!!
        d.list<Any?>("asked").add(dictOf("path" to path, "agent" to headers["User-Agent"], "etag" to headers["If-None-Match"],
                           "headers" to headers.keys().sorted()))
        if (path == "/dl/latest.json" && truthy(d["leads"])) {
            sendResponse(302)
            sendHeader("Location", d.str("leads"))
            sendHeader("Content-Length", "0")
            endHeaders()
            return
        }
        if (path.startsWith("/dl/")) {
            var f: Any? = d.dict("files")[path]
            if (f == null && path.endsWith(".sig") && path.cut(0, -4) in d.dict("files")) {
                f = b("not a signature")
            }
            return _send(if (f != null) 200 else 404, if (truthy(f)) f else dictOf())
        }
        if (truthy(d["status"])) {
            return _send(int(d["status"]), dictOf("message" to "no"))
        }
        if (headers["If-None-Match"] == "\"e1\"" && d.dict("release")["tag_name"] == "v0.9.5") {
            sendResponse(304)
            endHeaders()
            return
        }
        return _send(200, d["release"], etag = "\"e1\"")
    }

    fun _send(status: Int, body: Any?, etag: String = "") {
        val data = if (body is ByteArray) body else json.dumps(body).encode()
        sendResponse(status)
        sendHeader("Content-Type", "application/json")
        if (etag.isNotEmpty()) {
            sendHeader("ETag", etag)
        }
        sendHeader("Content-Length", str(len(data)))
        endHeaders()
        wfile.write(data)
    }
}


val RELEASE = dictOf("tag_name" to "v0.9.5", "published_at" to "2026-12-20T10:00:00Z", "html_url" to "https://example.com/elsewhere", "body" to "<script>")


class UpdatesTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    lateinit var d: Dict
    lateinit var state: Dict
    var pipe: Int? = null
    var pipeIn = -1
    companion object {
        lateinit var fake: http.server.ThreadingHTTPServer
        lateinit var app: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            fake = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::FakeGitHub)
            app = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            for (s in listOf(fake, app)) {
                threading.Thread(target = { s.serveForever() }, daemon = true).start()
            }
            base = "http://127.0.0.1:${app.serverAddress.second}"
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
        root = Path(tmp.name)
        for ((target, name, value) in listOf(
            Triple(config, "DATA_DIR", root),
            Triple(config, "METADATA_ONLINE", true),
            Triple(config, "VERSION", "0.9.4"),
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"),
            Triple(updates, "API", "http://127.0.0.1:${fake.serverAddress.second}"),
            Triple(updates, "DOWNLOADS", "http://127.0.0.1:${fake.serverAddress.second}/dl"),
            Triple(updates, "_last_force", 0.0),
            Triple(updates, "_asked", null),
        )) {
            val p = patcher(target, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        val env = os.environ.toMap()  // Python: patch.dict(os.environ)
        addCleanup { os.environ.clear(); os.environ.putAll(env) }
        for (k in os.environ.keys.filter { k -> k == "UPDATE_CHECK" || k.startsWith("WAX_LAUNCHER_") }) {
            os.environ.pop(k)
        }
        d = dictOf("asked" to mutableListOf<Any?>(), "release" to RELEASE.toMutableMap(), "files" to dictOf("/dl/v0.9.5/release.json" to dictOf("version" to "0.9.5", "runtime" to 1)))
        FakeGitHub.d = d
    }

    fun api(path: String, body: Any? = null, headers: Map<String, String>? = null): Pair<Int, Any?> {
        val data = if (body == null) null else json.dumps(body).encode()
        val req = urllib.request.Request(base + path, data = data, headers = mapOf("Content-Type" to "application/json") + (headers ?: mapOf()))
        return try {
            with_(urllib.request.urlopen(req)) { r ->
                Pair(r.status, json.loads(r.read()))
            }!!
        } catch (e: urllib.error.HTTPError) {
            Pair(e.code, json.loads(e.read()))
        }!!
    }

    /** A pretend launcher: its pipe, and its answers. */
    fun launcher(vararg state: Pair<String, Any?>, off: String = "") {
        if (pipe == null) {
            val (r, w) = os.pipe()
            pipe = r
            pipeIn = w
            addCleanup { os.close(r) }
            addCleanup { os.close(w) }
            os.environ.putAll(mapOf("WAX_LAUNCHER_FD" to str(w), "WAX_LAUNCHER_STATE" to str(root / "state.json"), "WAX_LAUNCHER_RUNTIME" to "1"))
        }
        os.environ["WAX_LAUNCHER_OFF"] = off
        this.state = dictOf("image" to "0.9.4", "current" to "0.9.4", "previous" to "", "trial" to null, "step" to null, "skipped" to dictOf(), "result" to null, *state)
        (root / "state.json").writeText(json.dumps(this.state))
    }

    fun told(): ByteArray {
        // Python reads without waiting (os.set_blocking); here a zero byte is written behind what there is, and read up to it
        os.write(pipeIn, ByteArray(1))
        var got = b("")
        while (got.isEmpty() || got.last() != 0.toByte()) {
            got += os.read(pipe!!, 1000)
        }
        return got.copyOf(got.size - 1)
    }

    // ── versions ──

    @Test fun test_versions_are_three_numbers_compared_as_numbers() {
        assertEqual(updates.parse("v0.9.4"), Triple(0, 9, 4))
        for (bad in listOf("dev", "main-3a818a6", "latest", "0.9", "0.9.4.1", "0.9.4; rm -rf /", " 0.9.4", "1234.0.0", null, 5)) {
            assertIsNone(updates.parse(bad), bad)
        }
        assertTrue(updates.newer("0.10.0", "0.9.9"))
        assertFalse(updates.newer("0.9.4", "0.9.4"))
        assertFalse(updates.newer("0.9.5", "dev"))
    }

    // ── the check ──

    /** Not an OSError: it ended the thread, and the checks with it. */
    @Test fun test_an_answer_cut_short_is_a_failed_check() {
        patch(fetching, "_open", sideEffect = http.client.IncompleteRead(b("{"))) {
            assertTrue(updates.check(force = true)["error"])
            assertIsNone(updates.about("0.9.9"))
        }
    }

    @Test fun test_the_check_sends_nothing_about_the_owner_and_shows_only_the_tag() {
        val d = updates.check()
        assertEqual(Pair(d["latest"], d["error"]), Pair("0.9.5", ""))
        val asked = this.d.list<Any?>("asked")[0]
        assertEqual(asked["path"], "/repos/eboudrant/wax-player/releases/latest")
        assertEqual(asked["agent"], "wax-player")
        assertNotIn("Authorization", asked["headers"])
        assertNotIn("Cookie", asked["headers"])
        val s = updates.public()
        assertTrue(s["newer"])
        assertEqual(s["url"], "https://github.com/eboudrant/wax-player/releases/tag/v0.9.5")  // made here, never html_url
        assertNotIn("example.com", json.dumps(s))
        assertNotIn("<script>", json.dumps(s))
        assertGreater(s["published"], 0)
    }

    @Test fun test_once_a_day_with_the_etag_and_kept_across_a_restart() {
        updates.check()
        updates.check()
        assertEqual(len(this.d["asked"]), 1)  // a day not passed yet
        val cache = json.loads((root / "update-check.json").readText()) as Dict
        cache["checked"] -= updates.CHECK_EVERY + 1
        (root / "update-check.json").writeText(json.dumps(cache))
        val d = updates.check()
        assertEqual(this.d.list<Any?>("asked")[1]["etag"], "\"e1\"")
        assertEqual(d["latest"], "0.9.5")  // 304: what was known stays
    }

    fun age(seconds: Any?) {
        val f = root / "update-check.json"
        val cache = json.loads(f.readText()) as Dict
        f.writeText(json.dumps(dictOf(*cache.pairs, "checked" to cache["checked"] - seconds)))
    }

    @Test fun test_settings_opened_asks_at_most_every_ten_minutes() {
        updates.check()
        assertEqual(api("/api/update/check", dictOf("opened" to true))[1]["latest"], "0.9.5")
        assertEqual(len(d["asked"]), 1, "just asked")
        age(9 * 60)
        api("/api/update/check", dictOf("opened" to true))
        assertEqual(len(d["asked"]), 1)
        age(2 * 60)
        d.dict("release")["tag_name"] = "v0.9.6"
        var said: Any? = null
        with_(concurrent.futures.ThreadPoolExecutor(5)) { pool ->  // several pages at once
            said = pool.map({ _: Int -> api("/api/update/check", dictOf("opened" to true)) }, 0 until 5).toMutableList()
        }
        assertEqual(said.map { (code, s) -> Pair(code, s["latest"]) }.toMutableSet(), mutableSetOf(Pair(200, "0.9.6")))
        assertEqual(len(d["asked"]), 2, "one request for all of them")
    }

    @Test fun test_settings_opened_after_a_failure_waits_too() {
        patch(updates, "_ask", sideEffect = OSError("no network")) { ask ->
            for (_ in 0 until 3) {
                assertEqual(api("/api/update/check", dictOf("opened" to true))[0], 200)
            }
            assertEqual(ask.callCount, 1)
            age(11 * 60)
            api("/api/update/check", dictOf("opened" to true))
            assertEqual(ask.callCount, 2, "sooner than the 6 hours of the daily check")
        }
    }

    @Test fun test_settings_opened_with_the_check_off_asks_nothing() {
        updates.setSwitch(false)
        assertEqual(api("/api/update/check", dictOf("opened" to true))[0], 200, "no error: nobody pressed anything")
        patch(config, "METADATA_ONLINE", false) {
            assertEqual(api("/api/update/check", dictOf("opened" to true))[0], 200)
        }
        assertEqual(d["asked"], listOf<Any?>())
    }

    @Test fun test_the_notes_of_the_next_version() {
        d["release"] = dictOf("tag_name" to "v99.1.0", "published_at" to "2099-01-01T10:00:00Z",
                             "body" to "<!-- wax-player 99.1.0 2099-01-01 -->\n\n### A <b>title</b>\nSome words.\n\n## What's Changed\n* a list\n")
        updates.check()
        val (status, told) = api("/api/update/notes")
        val first = told["releases"][0]
        assertEqual(listOf(status, first["version"], first["name"], first["installed"]), listOf(200, "99.1.0", "app-2099.1", false))
        assertEqual(first["items"].map { i -> Pair(i["title"], i["text"]) }, listOf(Pair("A <b>title</b>", "Some words.")))  // the page escapes it
        assertTrue(told["releases"].cut(1).all { r -> truthy(r["installed"]) })
        d.dict("release")["body"] = "## What's Changed\n* a list\n"  // a release without notes of this kind
        updates.check(force = true)
        assertTrue(api("/api/update/notes")[1]["releases"].all { r -> truthy(r["installed"]) })
    }

    @Test fun test_notes_are_asked_for_again_by_a_version_that_did_not_keep_them() {
        updates.check()
        val cache = json.loads((root / "update-check.json").readText()) as Dict
        cache.pop("notes")
        (root / "update-check.json").writeText(json.dumps(cache))
        updates.check(force = true)
        assertIsNone(d.list<Any?>("asked")[1]["etag"], "304 would not bring the text")
        assertIn("notes", json.loads((root / "update-check.json").readText()))
    }

    @Test fun test_a_start_on_a_later_version_asks_once_more() {
        updates.check()
        patch(config, "VERSION", "0.10.0") { patch(updates, "STARTED", time.time() + 0.1) {  // a new image
            time.sleep(0.2)
            d.dict("release")["tag_name"] = "v0.10.0"
            updates.check()
            assertEqual(Pair(len(d["asked"]), updates.public()["latest"]), Pair(2, "0.10.0"))
            d.dict("release")["tag_name"] = "v0.9.9"  // later than the latest one, still: not at every hour
            updates.check(force = true)
            updates.check()
            assertEqual(len(d["asked"]), 3)
        } }
    }

    @Test fun test_offline_or_switched_off_never_asks() {
        patch(config, "METADATA_ONLINE", false) {
            updates.check(force = true)
            assertRaisesRegex<updates.UpdateError>("offline") {
                updates.checkNow()
            }
            assertTrue(updates.public().dict("check")["offline"])
        }
        updates.setSwitch(false)
        updates.check(force = true)
        assertEqual(d["asked"], listOf<Any?>())
        assertFalse(updates.public().dict("check")["on"])
        os.environ["UPDATE_CHECK"] = "0"
        assertRaises<updates.UpdateError> {
            updates.setSwitch(true)
        }
        assertTrue(updates.public().dict("check")["locked"])
        updates.check(force = true)
        assertEqual(d["asked"], listOf<Any?>())
    }

    /** Not as Python: a container whose project file names another place for its versions. By "localhost": what is at 127.0.0.1 is asked by plain http anyway. */
    fun ownPlace(port: Int = fake.serverAddress.second, block: () -> Unit) {
        val own = "http://localhost:$port/dl"
        d.dict("files")["/dl/latest.json"] = RELEASE.toMutableMap()
        os.environ["UPDATE_CHECK"] = "0"
        patch(config, "METADATA_ONLINE", false) { patch(updates, "OWN", own) { patch(updates, "DOWNLOADS", own) { block() } } }
    }

    fun paths(): List<Any?> = d.list<Any?>("asked").map { a -> a["path"] }

    @Test fun test_a_server_with_a_place_of_its_own_asks_there_and_never_at_github() {
        launcher()
        ownPlace {
            val got = updates.check()
            assertEqual(Triple(got["latest"], got["error"], got["about"]["runtime"]), Triple("0.9.5", "", 1))
            assertEqual(paths(), listOf<Any?>("/dl/latest.json", "/dl/v0.9.5/release.json", "/dl/v0.9.5/release.json.sig"))
            assertEqual(d.list<Any?>("asked").map { a -> a["agent"] }.toSet(), setOf<Any?>("wax-player"))
            val s = updates.public()
            assertEqual(listOf(s["check"]["on"], s["check"]["locked"], s["check"]["offline"], s["can_update"]), listOf<Any?>(true, false, false, true))
            assertFalse(autoupdate.available(), "each of its versions by hand")
            updates.requestUpdate("0.9.5", "0.9.5")
            assertEqual(told(), b("update 0.9.5\u000a"))
        }
    }

    @Test fun test_its_own_place_is_asked_each_hour() {
        ownPlace {
            val now = time.time()
            updates.check()
            for ((minutes, asked) in listOf(50 to 1, 60 to 2)) {
                patch(time, "time", returnValue = now + minutes * 60) { updates.check() }
                assertEqual(paths().count { p -> p == "/dl/latest.json" }, asked, minutes)
            }
        }
    }

    /** What was known stays, and it is asked again an hour later. */
    @Test fun test_its_own_place_that_answers_nothing_good() {
        launcher()
        ownPlace {
            updates.check()
            val files = d.dict("files")
            for ((what, answer) in listOf(
                "gone" to null, "no JSON" to b("<html>"), "brackets without end" to b("[".repeat(100_000)), "a list" to b("[1]"), "no version" to dictOf("body" to "x"),
                "no number" to dictOf("tag_name" to "latest"), "too large" to b("{\"tag_name\": \"v0.9.9\", \"x\": \"" + "y".repeat(256 * 1024) + "\"}"),
            )) {
                if (answer == null) files.pop("/dl/latest.json") else files["/dl/latest.json"] = answer
                val got = updates.check(force = true)
                assertTrue(got["error"], what)
                assertEqual(updates.public()["latest"], "0.9.5", what)
            }
            files["/dl/latest.json"] = dictOf("tag_name" to "v0.9.9")
            d["leads"] = "http://127.0.0.1:${fake.serverAddress.second}/dl/other.json"
            assertTrue(updates.check(force = true)["error"], "it leads on")
            assertNotIn("/dl/other.json", paths(), "and nobody goes there")
            d.pop("leads")
            assertEqual(updates.check(force = true)["latest"], "0.9.9")
        }
        ownPlace(port = 9) {
            assertTrue(updates.check(force = true)["error"], "nobody answers")
            assertEqual(updates.public()["latest"], "0.9.9")
        }
        assertEqual(paths().filter { x -> !(x as String).startsWith("/dl/") }, listOf<Any?>())
    }

    /** From the container only, not from data/.env, as the launcher. */
    @Test fun test_its_own_place_comes_from_the_container_only() {
        os.environ.pop("WAX_RELEASES_URL", null)
        assertEqual(updates._own(), "")
        os.environ["WAX_RELEASES_URL"] = " http://10.0.0.5:8791/ "
        assertEqual(updates._own(), "http://10.0.0.5:8791")
        os.environ.pop("WAX_RELEASES_URL")
        (root / ".env").writeText("WAX_RELEASES_URL=http://10.0.0.6\n")
        config._loadEnvFile(root / ".env")
        try {
            assertEqual(os.environ["WAX_RELEASES_URL"], "http://10.0.0.6")
            assertEqual(updates._own(), "")
        } finally {
            config.forgetEnvFile()
        }
    }

    /** Without it all is as before: GitHub, by https, and no other address by plain http. */
    @Test fun test_without_a_place_of_its_own() {
        updates.check()
        assertEqual(paths()[0], "/repos/eboudrant/wax-player/releases/latest")
        val asked = len(paths())
        patch(updates, "DOWNLOADS", "http://localhost:${fake.serverAddress.second}/dl") {
            assertIsNone(updates.about("0.9.5"), "plain http")
        }
        assertEqual(len(paths()), asked)
    }

    @Test fun test_a_failure_or_a_bad_tag_is_quiet_and_tried_again_later() {
        this.d["status"] = 500
        val d = updates.check()
        assertTrue(d["error"])
        assertFalse(updates.public()["newer"])
        updates.check()
        assertEqual(len(this.d["asked"]), 1)  // not before RETRY_ERROR
        this.d.pop("status")
        for (tag in listOf("latest", "v1.0", "v0.9.5\n", "v0.9.5; rm")) {
            this.d.dict("release")["tag_name"] = tag
            assertTrue(updates.check(force = true)["error"], tag)
            assertEqual(updates.public()["latest"], "")
        }
    }

    @Test fun test_no_card_for_dev_or_main() {
        updates.check()
        for (v in listOf("dev", "main-3a818a6")) {
            patch(config, "VERSION", v) {
                val s = updates.public()
                assertEqual(listOf(s["latest"], s["newer"], s["release"], s["can_update"]), listOf("0.9.5", false, false, false))
            }
        }
    }

    @Test fun test_up_to_date() {
        patch(config, "VERSION", "0.9.5") {
            updates.check()
            assertFalse(updates.public()["newer"])
        }
    }

    @Test fun test_endpoints() {
        var (status, s) = api("/api/update/check", dictOf())
        assertEqual(Triple(status, s["latest"], s["local"]), Triple(200, "0.9.5", true))
        val (status1, s1) = api("/api/update/settings", dictOf("check" to false)); status = status1; s = s1
        assertFalse(s["check"]["on"])
        val (status2, s2) = api("/api/update/check", dictOf()); status = status2; s = s2
        assertEqual(status, 400)
        val (status3, s3) = api("/api/update"); status = status3; s = s3
        assertEqual(status, 200)
    }

    // ── what is asked of the launcher ──

    @Test fun test_the_button_needs_the_launcher() {
        updates.check()
        assertFalse(updates.public()["can_update"])
        assertRaisesRegex<updates.UpdateError>("cannot update itself") {
            updates.requestUpdate("0.9.5", "0.9.5")
        }
        var s: Any? = null
        for (off in listOf("root", "no_key", "code_folder")) {
            launcher(off = off)
            s = updates.public()
            assertEqual(Triple(s["can_update"], s["self_update"], s["can_go_back"]), Triple(false, false, false), off)
            assertRaisesRegex<updates.UpdateError>("cannot update itself") {
                updates.requestUpdate("0.9.5", "0.9.5")
            }
        }
        launcher()
        s = updates.public()
        assertEqual(Triple(s["can_update"], s["self_update"], s["image"]), Triple(true, true, "0.9.4"))
        assertEqual(told(), b(""))
    }

    @Test fun test_only_the_latest_newer_release_confirmed_with_its_number() {
        launcher()
        updates.check()
        for ((version, confirm) in listOf(Pair("0.9.5", ""), Pair("0.9.5", "yes"), Pair("0.9.3", "0.9.3"), Pair("0.9.6", "0.9.6"), Pair("latest", "latest"),
                                 Pair("0.9.5\nrm -rf /", "0.9.5\nrm -rf /"), Pair("v0.9.5", "v0.9.5"))) {
            assertRaises<updates.UpdateError> {
                updates.requestUpdate(version, confirm)
            }
        }
        for ((target, name, value) in listOf(Triple(config, "VERSION", "main-3a818a6"), Triple(config, "METADATA_ONLINE", false as Any))) {
            patch(target, camel(name), value) { assertRaises<updates.UpdateError> {
                updates.requestUpdate("0.9.5", "0.9.5")
            } }
        }
        assertEqual(told(), b(""))
        var s = updates.requestUpdate("0.9.5", "0.9.5")
        assertEqual(told(), b("update 0.9.5\u000a"))  // the number, nothing else
        assertEqual(Triple(s["step"]["state"], s["step"]["to"], s["can_update"]), Triple("asked", "0.9.5", false))
        assertRaisesRegex<updates.UpdateError>("already") {
            updates.requestUpdate("0.9.5", "0.9.5")
        }
        launcher("step" to dictOf("state" to "downloading", "to" to "0.9.5", "at" to time.time()))
        assertEqual(updates.public().dict("step")["state"], "downloading")
        launcher("result" to dictOf("outcome" to "failed", "from" to "0.9.4", "to" to "0.9.5", "message" to "cut short", "at" to time.time(), "log" to mutableListOf<Any?>()))
        s = updates.public()
        assertEqual(Triple(s["step"], s["result"]["message"], s["can_update"]), Triple(null, "cut short", true))
    }

    @Test fun test_a_launcher_that_does_not_answer() {
        launcher()
        updates.check()
        updates.requestUpdate("0.9.5", "0.9.5")
        updates._asked["at"] -= updates.ASKED_SECONDS + 1
        assertIsNone(updates.public()["step"])
        patch(launch, "tell", returnValue = false) { assertRaisesRegex<updates.UpdateError>("does not answer") {
            updates.requestUpdate("0.9.5", "0.9.5")
        } }
        assertIsNone(updates.public()["step"])
    }

    @Test fun test_going_back() {
        launcher()
        assertFalse(updates.public()["can_go_back"])
        launcher("previous" to "0.9.3")
        val s = updates.public()
        assertEqual(Pair(s["can_go_back"], s["previous"]), Pair(true, "0.9.3"))
        for ((version, confirm) in listOf(Pair("0.9.2", "0.9.2"), Pair("0.9.3", ""), Pair("0.9.3; x", "0.9.3; x"))) {
            assertRaises<updates.UpdateError> {
                updates.requestBack(version, confirm)
            }
        }
        launcher("previous" to "0.9.3", "trial" to dictOf("version" to "0.9.4"))
        assertRaisesRegex<updates.UpdateError>("already") {
            updates.requestBack("0.9.3", "0.9.3")
        }
        assertEqual(told(), b(""))
        launcher("previous" to "0.9.3")
        updates.requestBack("0.9.3", "0.9.3")
        assertEqual(told(), b("back 0.9.3\u000a"))
    }

    @Test fun test_a_release_that_needs_a_new_image() {
        launcher()
        for ((answer, needs) in listOf(Pair(dictOf("runtime" to 1), false), Pair(dictOf("runtime" to 2), true), Pair(null, true), Pair(dictOf("runtime" to "2"), false))) {
            (root / "update-check.json").unlink(missingOk = true)
            d.dict("files")["/dl/v0.9.5/release.json"] = answer
            updates.check(force = true)
            val s = updates.public()
            assertEqual(Pair(s["needs_image"], s["can_update"]), Pair(needs, !truthy(needs)), answer)
            if (truthy(needs)) {
                assertEqual(s["needs_base"], (answer or { dictOf() }).get("runtime", 0))
                assertRaisesRegex<updates.UpdateError>(if (truthy(answer)) "needs base-2" else "needs a new image") {
                    updates.requestUpdate("0.9.5", "0.9.5")
                }
            }
        }
        assertEqual(d["asked"].map { a -> a["agent"] }.toMutableSet(), mutableSetOf("wax-player"))
    }

    /** By the count the latest release asks for, never by the app's version the image was built with. */
    @Test fun test_the_base_is_the_latest_one() {
        launcher("image" to "0.9.1")
        patch(config, "VERSION", "0.9.5") {
            assertFalse(updates.public()["base_latest"], "never checked")
            updates.check(force = true)
            assertTrue(updates.public()["base_latest"], "the latest release runs on it")
        }
        for ((answer, latest) in listOf(Pair(dictOf("runtime" to 1), true), Pair(dictOf("runtime" to 2), false), Pair(null, false), Pair(dictOf("runtime" to "1"), false), Pair(b("cut sho"), false))) {
            (root / "update-check.json").unlink(missingOk = true)
            d.dict("files")["/dl/v0.9.5/release.json"] = answer
            updates.check(force = true)
            assertEqual(updates.public()["base_latest"], latest, answer)
        }
    }

    /** base-2026.1.1: the app's code knows it, the image says which one it has. App updates go on without it. */
    @Test fun test_a_fix_of_the_base() {
        launcher()
        val image = root / "image"
        image.mkdir()
        updates.check(force = true)
        patch(launch, "KEYS", image) { patchDict(versions.BASES, mutableMapOf(1 to "2026.1.2")) {
            var s: Any? = null
            for ((has, number, missing) in listOf(
                Triple(dictOf(), "", true),
                Triple(dictOf("fix" to 1), ".1", true),
                Triple(dictOf("fix" to "2"), "", true),
                Triple(dictOf("fix" to 2), ".2", false),
                Triple(dictOf("fix" to 3), ".3", false),
            )) {
                val name = "base-2026.1${s(number)}"; val out = if (truthy(missing)) "base-2026.1.2" else ""
                (image / "runtime.json").writeText(json.dumps(dictOf("runtime" to 1, *has.pairs)))
                s = updates.public()
                assertEqual(Triple(s["base_name"], s["base_fix"], s["base_latest"]), Triple(name, out, out.isEmpty()), has)
                assertEqual(Pair(s["can_update"], s["needs_image"]), Pair(true, false))
            }
            (image / "runtime.json").writeText("{\"runtime\": 1}")
            d.dict("files")["/dl/v0.9.5/release.json"] = dictOf("runtime" to 2)
            (root / "update-check.json").unlink()
            updates.check(force = true)
            s = updates.public()
            assertEqual(Pair(s["needs_base"], s["base_fix"]), Pair(2, ""), "a new Base has the fix too: one thing to do")
        } }
        assertEqual(updates.public()["base_fix"], "", "no fix so far")
    }

    /** The update button, the night and Go back, while a fix is out. And an app from before the fix, on the image that has it. */
    @Test fun test_a_fix_of_the_base_holds_nothing_back() {
        launcher("previous" to "0.9.3")
        updates.check(force = true)
        val image = root / "image"
        image.mkdir()
        (image / "runtime.json").writeText("{\"runtime\": 1}")
        val signed = dictOf("runtime" to 1, "signed" to true, "urgent" to false, "manual_since" to "0.9.4")
        patch(launch, "KEYS", image) {
            var s: Any? = null
            patchDict(versions.BASES, mutableMapOf(1 to "2026.1.1")) {
                s = updates.public()
                assertEqual(Triple(s["base_fix"], s["can_update"], s["can_go_back"]), Triple("base-2026.1.1", true, true))
                assertEqual(autoupdate.whyNot(s as Dict, signed, dictOf("not" to "")), "")
                updates.requestBack("0.9.3", "0.9.3")
                assertEqual(told(), b("back 0.9.3\u000a"))
                updates._asked = null
                updates.requestUpdate("0.9.5", "0.9.5")
                assertEqual(told(), b("update 0.9.5\u000a"))
            }
            (image / "runtime.json").writeText("{\"runtime\": 1, \"fix\": 1}")
            s = updates.public()
            assertEqual(Triple(s["base_name"], s["base_fix"], s["base_latest"]), Triple("base-2026.1.1", "", true), "an app that does not know the fix")
        }
    }

    @Test fun test_nothing_is_said_of_the_base_without_a_check() {
        updates.check(force = true)
        assertFalse(updates.public()["base_latest"], "no launcher: no Base")
        launcher()
        updates.check(force = true)
        assertTrue(updates.public()["base_latest"])
        patch(config, "METADATA_ONLINE", false) {
            assertFalse(updates.public()["base_latest"], "offline")
        }
        patchDict(os.environ, mapOf("UPDATE_CHECK" to "0")) {
            assertFalse(updates.public()["base_latest"], "off for this server")
        }
        renderers.saveSettings("update_check" to false)
        assertFalse(updates.public()["base_latest"], "switched off")
    }

    @Test fun test_the_release_file_is_asked_for_once_and_only_when_it_matters() {
        updates.check(force = true)  // no launcher: nothing to decide
        launcher()
        patch(config, "VERSION", "0.9.5") {
            updates.check(force = true)  // up to date
        }
        assertFalse(d.list<Any?>("asked").filter { a -> (a["path"] as String).startsWith("/dl/") })
        for (_ in 0 until 3) {
            updates.check(force = true)
        }
        assertEqual(d.list<Any?>("asked").filter { a -> (a["path"] as String).startsWith("/dl/") }.map { a -> a["path"] }, listOf("/dl/v0.9.5/release.json", "/dl/v0.9.5/release.json.sig"))
    }

    @Test fun test_automatic_updates_are_set_from_the_local_network() {
        launcher()
        updates.check()
        var (status, s) = api("/api/update/auto", dictOf("on" to true, "time" to "02:30"))
        assertEqual(listOf(status, s["auto"]["on"], s["auto"]["time"], s["auto"]["available"]), listOf(200, true, "02:30", true))
        assertEqual(Pair(s["auto"]["why"], s["auto"]["next"]), Pair("large", 0.0))  // 0.9.5 does not say, signed, what it is
        for ((path, body) in listOf(Pair("/api/update/auto", dictOf("on" to false)), Pair("/api/update/auto/not", dictOf("version" to "0.9.5")))) {
            val (status6, _) = api(path, body, mapOf("CF-Connecting-IP" to "203.0.113.9")); status = status6
            assertEqual(status, 403)
        }
        assertEqual(api("/api/update/auto", dictOf("time" to "25:00"))[0], 400)
        assertEqual(api("/api/update/auto/not", dictOf("version" to "0.9.3"))[0], 409)
        val (status4, s4) = api("/api/update/auto/not", dictOf("version" to "0.9.5")); status = status4; s = s4
        assertEqual(Pair(status, s["auto"]["on"]), Pair(200, true))
        val (status5, s5) = api("/api/update/settings", dictOf("check" to false)); status = status5; s = s5
        assertEqual(Pair(s["auto"]["available"], s["auto"]["on"]), Pair(false, true))
        assertEqual(told(), b(""), "nothing was asked of the launcher")
    }

    // ── the kind of release ──

    @Test fun test_the_kind_counts_only_when_it_is_signed() {
        skipUnless(shutil.which("openssl"), "needs openssl")
        launcher()
        val key = root / "key.pem"; val keys = root / "keys"
        keys.mkdir()
        subprocess.run(listOf("openssl", "genrsa", "-out", str(key), "2048"), check = true, captureOutput = true)
        subprocess.run(listOf("openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")), check = true, captureOutput = true)

        fun publish(vararg fields: Pair<String, Any?>, signed: Boolean = true): Pair<Any?, Any?> {
            val raw = json.dumps(dictOf("version" to "0.9.5", "runtime" to 1, *fields)).encode()
            (root / "raw").writeBytes(if (signed) raw else raw + b(" "))
            subprocess.run(listOf("openssl", "dgst", "-sha256", "-sign", str(key), "-out", str(root / "sig"), str(root / "raw")), check = true)
            d["files"] = dictOf("/dl/v0.9.5/release.json" to raw, "/dl/v0.9.5/release.json.sig" to (root / "sig").readBytes())
            (root / "update-check.json").unlink(missingOk = true)
            updates.check(force = true)
            return Pair(updates.about("0.9.5"), updates.public())
        }

        patch(launch, "KEYS", keys) {
            var (a, s) = publish("urgent" to true, "manual_since" to "0.9.5")
            assertEqual(listOf(a["signed"], a["urgent"], a["manual_since"], s["large_change"]), listOf(true, true, "0.9.5", "0.9.5"))
            val (a7, s7) = publish("urgent" to false, "manual_since" to "0.9.4"); a = a7; s = s7  // this version has it already
            assertEqual(listOf(a["signed"], a["manual_since"], s["large_change"], s["can_update"]), listOf(true, "0.9.4", "", true))
            val (a8, s8) = publish("urgent" to true, "manual_since" to "0.9.4", signed = false); a = a8; s = s8
            assertEqual(a, dictOf("runtime" to 1, "base" to "", "signed" to false, "urgent" to false, "manual_since" to ""))
            val (a9, s9) = publish("version" to "0.9.4", "urgent" to true, "manual_since" to "0.9.4"); a = a9; s = s9  // another release's file
            assertFalse(a["signed"] or { a["urgent"] or { a["manual_since"] } })
            val (a10, s10) = publish("urgent" to "yes", "manual_since" to "soon"); a = a10; s = s10
            assertEqual(listOf(a["signed"], a["urgent"], a["manual_since"], s["large_change"]), listOf(true, false, "", ""))
            for ((said, name) in listOf(Pair("2031.4", "base-2031.4"), Pair("<b>", "base-7"), Pair(null, "base-7"))) {  // a Base this code does not know
                val (a11, s11) = publish("runtime" to 7, "base" to said); a = a11; s = s11
                assertEqual(Triple(s["needs_base"], s["needs_base_name"], s["base_name"]), Triple(7, name, "base-2026.1"))
            }
            assertEqual(publish("runtime" to 7, "base" to "2031.4", signed = false)[1]["needs_base_name"], "base-7")
        }
        patch(launch, "KEYS", root / "nothing") {
            assertFalse(publish("urgent" to true)[0]["signed"])
        }
    }

    @Test fun test_lan_only() {
        launcher("previous" to "0.9.3")
        updates.check()
        val outside = mapOf("Cf-Connecting-Ip" to "203.0.113.9")
        for ((path, v) in listOf(Pair("/api/update", "0.9.5"), Pair("/api/update/back", "0.9.3"))) {
            assertEqual(api(path, dictOf("version" to v, "confirm" to v), outside)[0], 403)
        }
        assertEqual(told(), b(""))
        assertFalse(api("/api/update", headers = outside)[1]["local"])
        val (status, s) = api("/api/update", dictOf("version" to "0.9.5", "confirm" to "0.9.5"))
        assertEqual(Triple(status, s["step"]["to"], told()), Triple(200, "0.9.5", b("update 0.9.5\u000a")))
    }

    @Test fun test_a_version_that_failed_or_was_left() {
        updates.check()
        for (why in listOf("failed", "left")) {
            launcher("skipped" to dictOf("0.9.5" to why, "0.9.1" to "failed"))
            val s = updates.public()
            assertEqual(Triple(s["skipped"], s["newer"], s["can_update"]), Triple(why, true, true))
        }
    }

    /** docs/version-names.md: the number for the launcher, the name for people. */
    @Test fun test_the_names_people_read() {
        d.dict("release")["tag_name"] = "v26.1.1"
        d["files"] = dictOf("/dl/v26.1.1/release.json" to dictOf("version" to "26.1.1", "runtime" to 1))
        launcher("previous" to 
            "0.9.3", "result" to dictOf("from" to "0.9.4", "to" to "26.1.0", "outcome" to "failed", "message" to "The download of 26.1.0 was cut short.", "at" to 1),
        )
        updates.check()
        val s = updates.public()
        assertEqual(Triple(s["latest"], s["newer"], s["can_update"]), Triple("26.1.1", true, true))
        assertEqual(s["names"], dictOf("26.1.1" to "app-2026.1.1", "26.1.0" to "app-2026.1"), "0.9.4 and 0.9.3 stay as they are")
        assertEqual(Pair(s.dict("result")["to"], s.dict("result")["message"]), Pair("26.1.0", "The download of app-2026.1 was cut short."))
        assertTrue(s.str("url").endsWith("/tag/v26.1.1"))
        assertRaises<updates.UpdateError> {
            updates.requestUpdate("app-2026.1.1", "app-2026.1.1")
        }
        updates.requestUpdate("26.1.1", "26.1.1")
        assertEqual(told(), b("update 26.1.1\u000a"))
    }

    @Test fun test_a_base_by_its_name() {
        d.dict("release")["tag_name"] = "v26.2.0"
        d["files"] = dictOf("/dl/v26.2.0/release.json" to dictOf("version" to "26.2.0", "runtime" to 2))
        launcher()
        updates.check()
        assertRaisesRegex<updates.UpdateError>("""^app-2026\.2 needs base-2$""") {
            updates.requestUpdate("26.2.0", "26.2.0")
        }
    }

    @Test fun test_answers_are_read_carefully() {
        launcher()
        launcher("result" to dictOf("from" to "0.9.4", "to" to "0.9.5; x", "outcome" to "rolled_back", "message" to "m".repeat(2000), "at" to "soon", "log" to listOf("a") * 50 + listOf(dictOf("x" to 1))), "skipped" to 
                      listOf<Any?>(), "step" to "x", "previous" to 5)
        val s = updates.public()
        val r = s.dict("result")
        assertEqual(listOf(r["from"], r["to"], r["outcome"], r["at"]), listOf("0.9.4", "", "rolled_back", 0.0))
        assertLessEqual(len(r["message"]), 400)
        assertEqual(Triple(len(r["log"]), s["step"], s["previous"]), Triple(12, null, ""))
        for (text in listOf("not json", "[]")) {
            (root / "state.json").writeText(text)
            assertIsNone(updates.public()["result"])
        }
    }

    @Test fun test_the_old_task_can_be_deleted() {
        val d = root / "update-nas"
        d.mkdir()
        for ((ago, there) in listOf(Pair(3600, true), Pair(updates.OLD_TASK_HOURS * 3600 + 60, false))) {
            (d / "agent.json").writeText(json.dumps(dictOf("script" to 1, "seen" to time.time() - ago)))
            assertEqual(updates.public()["old_task"], there)
        }
        (d / "agent.json").writeText("[]")
        assertFalse(updates.public()["old_task"])
    }

    @Test fun test_the_data_comes_from_a_newer_version() {
        for ((mod, name, value) in listOf(Triple(backup, "data_from", ""), Triple(config, "BACKUP_DIR", root / "backups"))) {
            val p = patcher(mod, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        for ((last, said) in listOf(Pair("0.9.3", ""), Pair("main-abc", ""), Pair("0.10.0", "0.10.0"))) {
            (root / backup.LAST_VERSION).writeText(last + "\n")
            backup.beforeNewVersion()
            assertEqual(updates.public()["data_from"], said)
        }
    }

    @Test fun test_a_check_later_than_now_was_made_with_a_wrong_clock() {
        updates.check()
        updates._lock.hold {
            val d = updates._cache()
            d["checked"] = time.time() + 400 * 86400
            updates._saveCache(d)
        }
        val asked = len(this.d["asked"])
        updates.check()
        assertGreater(len(this.d["asked"]), asked)
    }
}


/** What is read of files and answers, one rule at a time. */
class UpdatesDecisionsTest : TestCase() {
    lateinit var data: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        data = Path(tmp.name)
        for ((target, name, value) in listOf(Triple(config, "DATA_DIR", data), Triple(config, "METADATA_ONLINE", true), Triple(updates, "_asked", null))) {
            val p = patcher(target, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
    }

    @Test fun test_a_cache_that_is_no_object_is_none() {
        updates._cacheFile().writeText("[1]")
        assertEqual(updates._cache(), dictOf())
    }

    @Test fun test_an_answer_of_github_that_is_empty_or_no_object_is_nothing() {
        for (raw in listOf(b(""), b("[1]"))) {
            with_(Services(reply(200, raw))) { _ ->
                assertEqual(updates._ask(""), Triple(200, dictOf(), ""), raw)
            }
        }
    }

    @Test fun test_a_release_without_a_text_has_empty_notes() {
        patch(
            updates, "enabled", returnValue = true) { patch(
            updates, "_ask", returnValue = Triple(200, dictOf("tag_name" to "v1.0.0", "body" to null), "")) { patch(
            launch, "present", returnValue = false) {
            assertEqual(updates.check(force = true)["notes"], "")
        } } }
    }

    @Test fun test_a_clock_set_back_does_not_keep_a_check_away() {
        for ((last, asked) in listOf(Pair(time.time() + 3600, 1), Pair(time.time(), 0))) {
            patch(
                updates, "enabled", returnValue = true) { patch(
                updates, "_lastForce", last) { patch(
                updates, "check", returnValue = dictOf()) { check ->
                updates.checkNow()
                assertEqual(check.callCount, asked)
            } } }
        }
    }

    @Test fun test_only_a_number_is_a_time() {
        assertEqual(listOf(1, 2.5, true, "3", null).map { v -> updates._num(v) }, listOf(1.0, 2.5, 0.0, 0.0, 0.0))
    }

    @Test fun test_what_was_asked_of_the_launcher_ends_with_its_answer_or_after_a_while() {
        val now = time.time()
        for ((at, result, waits) in listOf(Triple(now, dictOf("at" to now - 10), true), Triple(now, dictOf("at" to now), false), Triple(now - updates.ASKED_SECONDS - 1, dictOf(), false), Triple(now, null, true))) {
            patch(updates, "_asked", dictOf("to" to "1.0.0", "at" to at)) {
                assertEqual(updates._step(dictOf("result" to result)) != null, waits, Pair(at - now, result))
            }
        }
    }

    @Test fun test_the_old_task_is_a_small_file_of_its_own_that_was_seen_lately() {
        val folder = data / "update-nas"
        folder.mkdir()
        val f = folder / "agent.json"
        assertFalse(updates._oldTask())
        f.writeText(json.dumps(dictOf("seen" to time.time())))
        assertTrue(updates._oldTask())
        f.writeText(json.dumps(dictOf("seen" to time.time(), "x" to "y".repeat(5000))))
        assertFalse(updates._oldTask(), "too large")
        f.unlink()
        val real = data / "elsewhere.json"
        real.writeText(json.dumps(dictOf("seen" to time.time())))
        f.symlinkTo(real)
        assertFalse(updates._oldTask(), "a link")
    }
}


class UpdatesEdgesTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for (p in listOf(patcher(
            renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), patcher(
            config, "DATA_DIR", Path(tmp.name)), patcher(
            config, "METADATA_ONLINE", true),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    @Test fun test_switching_the_check_on_looks_at_once() {
        val made = threading.Thread({})
        patch(updates, "locked", returnValue = false) { patch(made, "start") { start -> patch(threading, "Thread", returnValue = made) { thread ->
            updates.setSwitch(false)
            thread.assertNotCalled()
            updates.setSwitch(true)
            start.assertCalledOnceWith()
            patch(updates, "check") { check ->
                (thread.callArgs.kwargs["target"] as () -> Any?)()
                check.assertCalledOnceWith()
            }
        } } }
    }

    @Test fun test_a_release_that_says_nothing_of_itself() {
        val gone = urllib.error.HTTPError("u", 404, "no", dictOf(), null)
        patch(updates, "_download", sideEffect = gone) {
            assertEqual(updates.about("1.2.3"), dictOf("runtime" to 0, "base" to "", "signed" to false, "urgent" to false, "manual_since" to ""))
        }
        for (fails in listOf(urllib.error.HTTPError("u", 500, "no", dictOf(), null), OSError("cut"))) {
            patch(updates, "_download", sideEffect = fails) {
                assertIsNone(updates.about("1.2.3"), fails)
            }
        }
        for (raw in listOf(b("{\u0022runtime\u0022: 0}"), b("{\u0022runtime\u0022: true}"), b("nonsense"), b("{}"))) {
            patch(updates, "_download", returnValue = raw) {
                assertIsNone(updates.about("1.2.3"), raw)
            }
        }
    }

    @Test fun test_a_date_that_is_none_is_no_date() {
        for (bad in listOf(null, 5, "yesterday")) {
            assertEqual(updates._published(bad), 0.0, bad)
        }
        assertEqual(updates._published("1970-01-01T00:01:00Z"), 60.0)
    }

    @Test fun test_nothing_is_asked_while_the_check_is_off() {
        updates._saveCache(dictOf("latest" to "9.9.9"))
        renderers.saveSettings("update_check" to false)
        patch(updates, "_ask") { ask ->
            assertEqual(updates.check(force = true)["latest"], "9.9.9")
            ask.assertNotCalled()
        }
    }

    @Test fun test_the_thread_waits_looks_each_hour_and_outlives_a_bad_day() {
        class Stop(words: String = "") : BaseException(words)

        val loop = patch(threading, "Thread", returnValue = threading.Thread({})) { thread ->
            updates.startBackground()
            thread.callArgs.kwargs["target"] as () -> Any?
        }
        val slept = mutableListOf<Any?>(); val out = io.StringIO()

        fun sleep(s: Any?) {
            slept.add(s)
            if (len(slept) > 2) {
                throw Stop()
            }
        }

        patch(time, "sleep", ::sleep) { patch(updates, "check", sideEffect = OSError("disk full")) { check -> redirectStdout(out) {
            assertRaises<Stop> {
                loop()
            }
            assertEqual(Pair(slept, check.callCount), Pair(listOf(updates.FIRST_DELAY, 3600, 3600), 2))
        } } }
        assertIn("new versions: disk full", out.getvalue())
    }
}
