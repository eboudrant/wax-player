/** Admins and their PIN (server/admins.py): nothing is closed without one; with one, a change needs an admin's profile on a device that knows
 * the PIN, whatever the client; what everybody may do is a list; the file, the wait after wrong ones, and the way back from a forgotten PIN. */
package test_admins

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

val ROOT = Path(__test__).resolve().parent.parent
val HANDLER = (ROOT / "server" / "handler.py").readText(encoding = "utf-8")
// what is an admin's: refused to everybody else
val CLOSED = """/api/libraries/add /api/libraries/remove /api/setup/finish /api/settings/scan_check /api/settings/queue_mode /api/renderers/max_volume
/api/renderers/idle_sleep /api/renderers/levelling /api/renderers/meters /api/history/limit /api/calibration/start /api/calibration/tap
/api/calibration/finish /api/calibration/save /api/devicetest/start /api/devicetest/answer /api/devicetest/later /api/backup/settings
/api/backup/now /api/backup/link /api/backup/restore /api/backup/drive/client /api/backup/drive/connect /api/backup/drive/disconnect /api/discogs/token
/api/discogs/forget /api/update /api/update/back /api/update/check /api/update/settings /api/update/auto /api/update/auto/not
/api/library/remove /api/library/remove/plan /api/library/remove/batch /api/library/remove/batch/plan /api/library/trash/empty /api/profiles
/api/profiles/main /api/profiles/order /api/profiles/abc/remove
/api/outside/address /api/outside/client /api/outside/switch /api/outside/people /api/outside/people/remove
/api/outside/browsers/remove /api/outside/idle/remove /api/outside/check /api/outside/invite
/api/outside/device /api/settings/podcasts /api/settings/small_stream /api/settings/jam /api/labels/hidden
/api/settings/radio /api/radio/look /api/radio/add /api/radio/1/rename /api/radio/1/remove""".split()
var OPEN = """/api/player/play /api/player/volume /api/player/queue/add /api/browser/sync /api/browser/select /api/browser/bye /api/history/12/play
/api/like /api/outbox /api/scan /api/albums/3/tags /api/albums/3/details /api/albums/3/info/refresh /api/albums/3/cover /api/albums/3/cover/reset
/api/albums/3/cover/upload /api/albums/3/titles
/api/albums/3/titles/find /api/sets /api/sets/refuse /api/sets/allow /api/renderers/search /api/renderers/select /api/renderers/power
/api/renderers/volume_again /api/settings/theme /api/order /api/admin/unlock /api/admin/lock /api/admin/pin /api/outside/reserve /api/outside/prove
/api/playlists /api/playlists/0123456789abcdef/add /api/podcasts/look /api/podcasts/add /api/podcasts/check /api/podcasts/1/remove
/api/podcasts/1/restore /api/podcasts/episodes/100000000001 /api/podcasts/bookmark
/api/jam/start /api/jam/name /api/jam/code /api/jam/close /api/jam/away /api/jam/skip /api/jam/end""".split()


class ListTest : TestCase() {
    @Test fun test_what_everybody_may_do() {
        for (path in OPEN) {
            assertTrue(admins.anyone(path as String), path)
        }
        for (path in (CLOSED + listOf("/api/something/new", "/api/player", "/api/like/x"))) {
            assertFalse(admins.anyone(path as String), path)
        }
    }

    @Test fun test_each_change_the_handler_knows_is_in_one_of_the_lists() {
        val post = HANDLER.cut(HANDLER.indexOf("    def _post(self):"))
        val named = re.findall(""""(/api/[a-z_/]+[a-z])"""", post).map { it as String }.toSet() - setOf("/api/profiles", "/api/sets", "/api/jam")
        assertEqual((named - CLOSED.map { it as String }.toSet() - OPEN.map { it as String }.toSet()).sorted(), listOf<Any?>())
    }

    /** Without it a request is the first profile's, which may be no admin. */
    @Test fun test_the_page_says_who_asks() {
        val silent = mutableListOf<Any?>()
        for (f in (ROOT / "static" / "js").glob("*.js").sorted()) {
            for (call in re.split("""\bfetch\(""", f.readText(encoding = "utf-8")).cut(1)) {
                val asks = re.match("[^;]*(?:;|\$)", call as String)!!.group()!!
                val path = re.match("['`](/api/[^'`?\$]*)", asks)
                val guarded = "'POST'" in asks && !(path != null && admins.anyone(path[1]!!))
                if ((guarded || path != null && admins.ADMIN_READS.fullmatch(path[1]!!) != null) && "waxHeaders(" !in asks) {
                    silent.add("${f.name}: fetch(${asks.cut(0, 60)}")
                }
            }
        }
        assertEqual(silent, listOf<Any?>())
    }
}


class AdminsTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    lateinit var sam: String
    lateinit var httpd: http.server.ThreadingHTTPServer
    lateinit var base: String
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        root = Path(tmp.name)
        renderers.SETTINGS_FILE  // Python works it out when the module is imported, before DATA_DIR is patched
        for (p in listOf(patcher(config, "DATA_DIR", root), patcher(Handler::class, "logRequest", { null }))) {
            p.start()
            addCleanup { p.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        admins._wrong.putAll(mapOf(false to 0, true to 0)); admins._until.putAll(mapOf(false to 0.0, true to 0.0))
        sam = profiles.add("Sam")
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        base = "http://127.0.0.1:${s(httpd.serverPort)}"
    }

    override fun tearDown() {
        httpd.shutdown()
        httpd.serverClose()
        database.conn().close()
        database._conn = null
        profiles._known = mutableSetOf(profiles.MAIN); profiles._admins = mutableSetOf(profiles.MAIN)
        admins._wrong.putAll(mapOf(false to 0, true to 0)); admins._until.putAll(mapOf(false to 0.0, true to 0.0))
        tmp.cleanup()
    }

    /** (status, answer, headers); `body` makes it a change. headers: profile, token, cookie. */
    fun ask(path: Any?, vararg headers: Pair<String, Any?>): Triple<Int, Any?, base.email.message.Message> = send(path, null, headers.toMap())

    fun ask(path: Any?, body: Dict, vararg headers: Pair<String, Any?>): Triple<Int, Any?, base.email.message.Message> = send(path, body, headers.toMap())

    fun send(path: Any?, body: Dict?, headers: Map<String, Any?>): Triple<Int, Any?, base.email.message.Message> {
        val sent = dictOf("X-Wax-Profile" to (headers["profile"] ?: ""), "X-Wax-Admin" to (headers["token"] ?: ""), "Cookie" to (headers["cookie"] ?: ""))
        if ("via" in headers) sent["X-Forwarded-For"] = headers["via"]
        val data = if (body == null) null else json.dumps(body).encode()
        val r = urllib.request.Request(base + path, data = data, headers = dictOf("Content-Type" to "application/json", *sent.filter { (_, v) -> truthy(v) }.map { (k, v) -> k to v }.toTypedArray()))
        try {
            var out: Triple<Int, Any?, base.email.message.Message>? = null
            with_(urllib.request.urlopen(r)) { a ->
                out = Triple(a.status, json.loads(a.read()), a.headers)
            }
            return out!!
        } catch (e: urllib.error.HTTPError) {
            var out: Triple<Int, Any?, base.email.message.Message>? = null
            with_(e) {
                out = Triple(e.code, json.loads(e.read()), e.headers)
            }
            return out!!
        }
    }

    fun pin(pin: String = "4821", vararg more: Pair<String, Any?>): Any? {
        val (status, answer, _) = ask("/api/admin/pin", dictOf("pin" to pin, "token" to true, *more))
        assertEqual(status, 200, answer)
        return answer["token"]
    }

    @Test fun test_without_a_pin_everybody_can_do_everything() {
        assertEqual(ask("/api/history/limit", dictOf("mb" to 10), "profile" to sam)[0], 200)
        assertEqual(ask("/api/backup", "profile" to sam)[0], 200)
        assertEqual(ask("/api/status")[1]["admin"], dictOf("pin" to false, "device" to false, "may" to true, "four_digits" to false))
    }

    /** For the open connections (server/news.py). */
    @Test fun test_a_pin_set_or_taken_away_is_counted() {
        val n = admins.changes
        pin()
        assertEqual(admins.changes, n + 1)
        assertRaises<admins.AdminError> {
            admins.removePin("0000")
        }
        assertEqual(admins.changes, n + 1)
        admins.removePin("4821")
        assertEqual(admins.changes, n + 2)
    }

    @Test fun test_with_one_only_an_admin_on_a_device_that_knows_it() {
        val token = pin()
        for (path in CLOSED) {
            val (status, answer, _) = ask(path, dictOf())
            assertEqual(Pair(status, answer["admin"]), Pair(403, true), path)
        }
        for (path in listOf("/api/fs", "/api/backup", "/api/backup/", "/api/backup/download/x.zip", "/api/discogs")) {
            assertEqual(ask(path)[0], 403, path)
        }
        assertEqual(ask("/api/outside")[0], 403)
        assertEqual(ask("/api/history/limit", dictOf("mb" to 10), "token" to token)[0], 200)
        assertEqual(ask("/api/history/limit", dictOf("mb" to 10), "token" to token, "profile" to sam)[0], 403)  // the device knows it, Sam is no admin
        assertEqual(ask("/api/history/limit", dictOf("mb" to 10), "token" to "made-up")[0], 403)
        assertEqual(ask("/api/settings/theme", dictOf("theme" to "blue-glow"), "profile" to sam)[0], 200)
        assertEqual(ask("/api/status", "token" to token)[1]["admin"], dictOf("pin" to true, "device" to true, "may" to true, "four_digits" to true))
        assertEqual(ask("/api/status", "token" to token, "profile" to sam)[1]["admin"], dictOf("pin" to true, "device" to true, "may" to false, "four_digits" to true))
    }

    @Test fun test_a_browser_keeps_a_backup_with_a_link_of_the_admin() {
        val token = pin()
        val made = ask("/api/backup/now", dictOf(), "token" to token)[1]["backups"][0]["name"]
        assertEqual(ask("/api/backup/link", dictOf("name" to made), "token" to token, "profile" to sam)[0], 403)
        assertEqual(ask("/api/backup/link", dictOf("name" to "../user.db"), "token" to token)[0], 404)
        val link = ask("/api/backup/link", dictOf("name" to made), "token" to token)[1]["link"]

        fun kept(path: Any?, vararg headers: Pair<String, Any?>): Any? {
            var out: Any? = null
            with_(urllib.request.urlopen(urllib.request.Request(base + path, headers = dictOf(*headers)))) { a ->
                out = a.read().cut(0, 2)
            }
            return out
        }

        assertEqual(listOf(kept(link), kept(link)), listOf(b("PK"), b("PK")))  // some browsers ask twice
        val (plain, key) = (link as String).split("?key=")
        assertEqual(ask(plain)[0], 403)
        assertEqual(ask("${s(plain)}?key=x${s(key)}")[0], 403)
        assertEqual(ask("/api/backup?key=${s(key)}")[0], 403, "it opens this file alone")
        val far = assertRaises<urllib.error.HTTPError> {
            kept(link, "Cf-Ray" to "x")
        }
        assertEqual(far.code, 403, "and never from elsewhere than home")
        far.close()
        patch(time, "monotonic", returnValue = time.monotonic() + admins.LINK_SECONDS + 1) {
            assertEqual(ask(link)[0], 403, "nor later")
        }
        val said = io.StringIO()
        redirectStdout(said) { patch(Path::class, "readBytes", sideEffect = PermissionError(null, "no")) {
            assertEqual(ask(link)[0], 500)
        } }
        assertIn("key=...", said.getvalue())
        assertNotIn((link as String).split("key=")[1], said.getvalue())
        val line = Handler().also { it.path = link as String; it.command = "GET" }
        assertNotIn((link as String).split("key=")[1], line._saidPath())
        pin("1357", "current" to "4821")
        assertEqual(ask(link)[0], 403, "nor with another PIN")
    }

    @Test fun test_the_page_has_its_token_in_a_cookie_it_cannot_read() {
        pin()
        var (status, answer, headers) = ask("/api/admin/unlock", dictOf("pin" to "4821"))
        assertEqual(Pair(status, answer), Pair(200, dictOf("admin" to dictOf("pin" to true, "device" to true, "may" to true, "four_digits" to true))))
        val cookie = headers["Set-Cookie"] as String
        for (part in listOf("HttpOnly", "SameSite=Strict", "Path=/")) {
            assertIn(part, cookie)
        }
        val kept = cookie.split(";")[0]
        for (other in listOf("other=1", "prefs={\"a\":1}", "a=hello world", "a[b]=1", "flag", "a=x\"y", "version=2")) {  // another program's, on this machine
            assertEqual(ask("/api/backup", "cookie" to "$other; $kept")[0], 200, other)
        }
        val (_, answer_, headers_) = ask("/api/admin/lock", dictOf(), "cookie" to kept); answer = answer_; headers = headers_
        assertEqual(answer, dictOf("admin" to dictOf("pin" to true, "device" to false, "may" to false, "four_digits" to true)))
        assertIn("Max-Age=0", headers["Set-Cookie"])
        assertEqual(ask("/api/backup", "cookie" to kept)[0], 403)  // also for who kept a copy
    }

    @Test fun test_another_admin() {
        val token = pin()
        assertEqual(ask("/api/profiles/$sam", dictOf("admin" to true), "profile" to sam, "token" to token)[0], 403)
        val (_, answer, _) = ask("/api/profiles/$sam", dictOf("admin" to true), "token" to token)
        assertEqual(answer["profiles"].map { p -> p["admin"] }, listOf(true, true))
        assertEqual(ask("/api/history/limit", dictOf("mb" to 10), "profile" to sam, "token" to token)[0], 200)
        assertEqual(ask("/api/profiles/main", dictOf("admin" to false), "token" to token)[0], 200)
        assertEqual(ask("/api/history/limit", dictOf("mb" to 10), "token" to token)[0], 403)  // the first one no longer is
        assertEqual(ask("/api/profiles/$sam", dictOf("admin" to false), "profile" to sam, "token" to token)[0], 409)  // one always stays
        assertEqual(ask("/api/backup/download/none.zip", "token" to token)[0], 403)
        assertEqual(ask("/api/backup/download/none.zip?profile=$sam", "token" to token)[0], 404)  // a link of the page has no headers
        ask("/api/profiles/main", dictOf("admin" to true), "profile" to sam, "token" to token)
        assertEqual(ask("/api/profiles/$sam", dictOf("admin" to "yes"), "token" to token)[0], 400)
        ask("/api/profiles/$sam", dictOf("admin" to false), "token" to token)
        assertFalse(profiles.isAdmin(sam))
        val kim = ask("/api/profiles", dictOf("name" to "Kim", "admin" to true), "token" to token)[1]["made"]
        assertTrue(profiles.isAdmin(kim as String))
        ask("/api/profiles/${s(kim)}/remove", dictOf(), "token" to token)
        assertFalse(profiles.isAdmin(kim as String))
    }

    @Test fun test_the_first_profile_hands_it_over_before_there_is_a_pin() {
        assertEqual(ask("/api/profiles/main", dictOf("admin" to false))[0], 409)  // the only one
        assertEqual(ask("/api/profiles/$sam", dictOf("admin" to true))[0], 200)
        assertEqual(ask("/api/profiles/main", dictOf("admin" to false))[1]["profiles"].map { p -> p["admin"] }, listOf(false, true))
        assertEqual(ask("/api/profiles/$sam/remove", dictOf())[0], 409)  // the only one, with nothing in it yet
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "4821"))[0], 403)
        for (_ in 0 until 2) {  // a start changes nothing of it
            profiles.setup(database.conn())
            assertEqual(listOf(profiles.isAdmin("main"), profiles.isAdmin(sam)), listOf(false, true))
        }
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "4821"), "profile" to sam)[0], 200)
        // none at all, in a file changed by hand: the first one again
        database.conn().execute("UPDATE u.profiles SET can_edit = 0")
        profiles.setup(database.conn())
        assertEqual(listOf(profiles.isAdmin("main"), profiles.isAdmin(sam)), listOf(true, false))
    }

    @Test fun test_another_pin_asks_every_other_device_again() {
        val first = pin()
        val other = ask("/api/admin/unlock", dictOf("pin" to "4821", "token" to true))[1]["token"]
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "9998"), "token" to first)[0], 403)  // the one now is needed, also here
        val second = pin("123456", "current" to "4821")
        for (old in listOf(first, other)) {
            assertEqual(ask("/api/backup", "token" to old)[0], 403)
        }
        assertEqual(ask("/api/backup", "token" to second)[0], 200)
    }

    @Test fun test_who_may_set_or_remove_one() {
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "4821"), "profile" to sam)[0], 403)
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "4821"), "via" to "8.8.8.8")[0], 403)
        for (bad in listOf("123", "12a4", "1".repeat(13), 4821, null, "١٢٣٤")) {
            assertEqual(ask("/api/admin/pin", dictOf("pin" to bad))[0], 400, bad)
        }
        assertFalse(admins.locked())
        pin()
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "", "current" to "0000"))[0], 403)
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "", "current" to "4821"))[1], dictOf("admin" to dictOf("pin" to false, "device" to false, "may" to true, "four_digits" to false)),
        )
        assertFalse((root / "admin.json").exists())
    }

    fun four(vararg headers: Pair<String, Any?>): Any? {
        val admin = ask("/api/status", *headers)[1]["admin"] as Map<*, *>
        return if ("four_digits" in admin) admin["four_digits"] else "not said"
    }

    @Test fun test_whether_it_has_4_digits_is_said_at_home_and_no_more() {
        val said = json.loads((ROOT / "shared/cases/admin-pin.json").readText(encoding = "utf-8")) as Dict
        val f = root / "admin.json"; var now: Any? = null
        var status: Any? = null
        var answer: Any? = null
                for ((pin, four) in said["taken"]) {
            val (status_, answer_, _) = ask("/api/admin/pin", dictOf("pin" to pin, "current" to now)); status = status_; answer = answer_
            assertEqual(Pair(status, ((answer as Map<*, *>)["admin"] ?: dictOf())["four_digits"]), Pair(200, four), pin)
            assertIs(this.four(), four, pin)
            assertIs(ask("/api/profiles")[1]["admin"]["four_digits"], four)
            assertEqual(json.loads(f.readText()).toMutableSet(), mutableSetOf("salt", "pin", "four_digits", "devices"))  // not the length
            now = pin
        }
        assertEqual(this.four("via" to "8.8.8.8"), "not said")
        assertNotIn("four_digits", ask("/api/profiles", "via" to "8.8.8.8")[1]["admin"])
        val token = ask("/api/admin/unlock", dictOf("pin" to now, "token" to true))[1]["token"]
        val (status2, answer2, _) = ask("/api/profiles/$sam", dictOf("name" to "Sam"), "via" to "8.8.8.8", "token" to token); status = status2; answer = answer2
        assertEqual(Pair(status, "four_digits" in answer["admin"]), Pair(200, false))
        assertNotIn("four_digits", ask("/api/admin/unlock", dictOf("pin" to now), "via" to "8.8.8.8")[1]["admin"])
        assertNotIn("four_digits", door.NOBODY)
    }

    @Test fun test_a_file_from_before_learns_it_from_the_right_pin() {
        val token = pin("4821"); val f = root / "admin.json"
        val old = json.loads(f.readText()) as Dict
        old.pop("four_digits")
        f.writeText(json.dumps(old))
        assertIs(four(), false)
        assertEqual(ask("/api/backup", "token" to token)[0], 200)
        for (wrong in listOf("0000", "48210", "")) {
            val (status, answer, _) = ask("/api/admin/unlock", dictOf("pin" to wrong))
            assertEqual(Pair(status, answer.toMutableSet()), Pair(403, mutableSetOf("error", "wait")))
            assertEqual(json.loads(f.readText()), old, "a wrong one notes nothing")
        }
        assertIs(ask("/api/admin/unlock", dictOf("pin" to "4821"))[1]["admin"]["four_digits"], true)
        assertIs(four(), true)
        assertEqual(ask("/api/backup", "token" to token)[0], 200)
        for (lie in listOf(false, "yes", null)) {  // a file that says something else is put right, also by the PIN typed outside
            f.writeText(json.dumps(dictOf(*old.pairs, "four_digits" to lie)))
            assertIs(four(), false)
            assertEqual(ask("/api/admin/unlock", dictOf("pin" to "4821"), "via" to "8.8.8.8")[0], 200)
            assertIs(four(), true)
        }
    }

    @Test fun test_an_easy_new_one_is_refused_and_costs_no_try() {
        val said = json.loads((ROOT / "shared/cases/admin-pin.json").readText(encoding = "utf-8")) as Dict
        for (easy in said["easy"]) {
            assertEqual(ask("/api/admin/pin", dictOf("pin" to easy)).cut(0, 2), Pair(400, dictOf("error" to said["says"], "wait" to 0)), easy)
        }
        for (none in said["none"].cut(1)) {  // "" removes it
            assertEqual(ask("/api/admin/pin", dictOf("pin" to none))[0], 400, none)
        }
        assertFalse(admins.locked())
        pin()
        for (current in listOf("4821", "0000")) {  // nothing is said of the one now
            for (_ in 0 until admins.FREE_TRIES + 1) {
                assertEqual(ask("/api/admin/pin", dictOf("pin" to "1111", "current" to current)).cut(0, 2), Pair(400, dictOf("error" to said["says"], "wait" to 0)))
            }
        }
        assertEqual(admins._wrong, mutableMapOf(false to 0, true to 0))
        assertEqual(ask("/api/admin/unlock", dictOf("pin" to "4821"))[0], 200)
    }

    @Test fun test_an_easy_one_in_use_goes_on_working() {
        var token: Any? = null
        patch(admins, "_easy", returnValue = false) {
            token = pin("1234")
        }
        assertEqual(ask("/api/admin/unlock", dictOf("pin" to "1234"))[0], 200)
        assertEqual(ask("/api/backup", "token" to token)[0], 200)
        assertEqual(ask("/api/admin/pin", dictOf("pin" to "4821", "current" to "1234"))[0], 200)
    }

    @Test fun test_wrong_ones_from_outside_make_nobody_wait_at_home() {
        pin()
        var status: Any? = null
        for (_ in 0 until admins.FREE_TRIES) {
            status = ask("/api/admin/unlock", dictOf("pin" to "0000"), "via" to "8.8.8.8")[0]
        }
        assertEqual(status, 429)
        assertEqual(ask("/api/admin/unlock", dictOf("pin" to "4821"), "via" to "8.8.8.8")[0], 429)
        assertEqual(ask("/api/admin/unlock", dictOf("pin" to "4821"))[0], 200)
    }

    @Test fun test_too_many_wrong_ones_mean_a_wait() {
        val token = pin()
        val now = mutableListOf(1000.0)
        patch(time, "monotonic", { now[0] }) {
            for (_ in 0 until admins.FREE_TRIES - 1) {
                assertEqual(ask("/api/admin/unlock", dictOf("pin" to "0000"))[0], 403)
            }
            val (status, answer, headers) = ask("/api/admin/unlock", dictOf("pin" to "0000"))
            assertEqual(Triple(status, answer["wait"], headers["Retry-After"]), Triple(429, 30, "30"))
            assertEqual(ask("/api/admin/unlock", dictOf("pin" to "4821"))[0], 429)  // the right one waits too
            assertEqual(ask("/api/backup", "token" to token)[0], 200)  // a device that knows it does not
            now[0] += 31.0
            assertEqual(ask("/api/admin/unlock", dictOf("pin" to "0000"))[1]["wait"], 60)  // longer each time
            now[0] += 61.0
            assertEqual(ask("/api/admin/unlock", dictOf("pin" to "4821"))[0], 200)
            assertEqual(ask("/api/admin/unlock", dictOf("pin" to "0000"))[0], 403)  // and from the start again
        }
    }

    @Test fun test_the_file_holds_neither_and_deleting_it_is_the_way_back() {
        val token = pin()
        val f = root / "admin.json"
        assertEqual(stat.S_IMODE(f.stat().stMode), "600".toInt(8))
        assertNotIn(token, f.readText())
        f.writeText("{")
        assertEqual(ask("/api/backup", "token" to token)[0], 403)  // not readable: closed
        assertIn("admin.json", ask("/api/admin/unlock", dictOf("pin" to "4821"))[1]["error"])
        f.unlink()
        assertEqual(ask("/api/backup")[0], 200)
    }

    @Test fun test_only_so_many_devices_are_kept() {
        patch(admins, "MOST_DEVICES", 3) {
            pin()
            for (_ in 0 until 5) {
                admins.unlock("4821")
            }
            assertEqual(len(admins._load()["devices"]), 3)
        }
    }

    @Test fun test_the_first_launch_is_not_for_who_cannot_finish_it() {
        assertTrue(ask("/api/setup")[1]["needed"])
        val token = pin()
        assertFalse(ask("/api/setup")[1]["needed"])
        assertTrue(ask("/api/setup", "token" to token)[1]["needed"])
    }

    @Test fun test_a_client_reads_why_a_setting_cannot_be_changed() {
        pin()
        val offs = items(ask("/api/settings")[1]["pages"]).flatMap { page -> items(page["groups"]).flatMap { g -> g["settings"].map { s -> s["off"] } } }.toMutableSet()
        assertEqual(offs, mutableSetOf(admins.REFUSED))
    }
}


/** The file with the PIN and what asks it, without a server. */
class PinFileTest : TestCase() {
    lateinit var root: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        for (p in listOf(patcher(
            config, "DATA_DIR", root), patcher(
            admins, "_read", Pair(null, dictOf())), patcher(
            admins, "_wrong", mutableMapOf(false to 0, true to 0)), patcher(
            admins, "_until", mutableMapOf(false to 0.0, true to 0.0)), patcher(
            admins, "_links", sharedMap<String, Pair<String, Double>>()), patcher(
            profiles, "isAdmin", returnValue = true), patcher(signin, "withoutAPin"), patcher(signin, "isSwitchedOn", returnValue =
            false),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun refused(call: (Any?) -> Any?, a: Any?): Pair<Int, String> {
        val e = assertRaises<admins.AdminError> {
            call(a)
        }
        return Pair(e.status, str(e))
    }

    fun headers(vararg values: Pair<String, String>): email.message.Message {
        val m = email.message.Message()
        for ((k, v) in values) {
            m[k] = v
        }
        return m
    }

    @Test fun test_a_file_that_cannot_be_looked_at_keeps_the_settings_closed() {
        patch(Path::class, "stat", sideEffect = PermissionError(13, "no")) {
            assertEqual(admins._load(), dictOf("broken" to true))
            assertFalse(admins.may(headers()))
        }
    }

    @Test fun test_a_file_with_other_things_in_it_is_broken() {
        (root / "admin.json").writeText("{\"salt\": \"00\", \"pin\": \"00\", \"devices\": []}")
        assertEqual(admins._load(), dictOf("broken" to true))
    }

    @Test fun test_a_file_taken_away_while_it_is_read_is_no_pin() {
        (root / "admin.json").writeText("{}")
        patch(Path::class, "readText", sideEffect = FileNotFoundError(2, "No such file or directory")) {
            assertEqual(admins._load(), dictOf())
        }
    }

    @Test fun test_without_a_pin_there_is_nothing_to_unlock_or_remove() {
        assertEqual(refused({ pin -> admins.unlock(pin) }, "4821"), Pair(409, "there is no PIN"))
        assertEqual(refused(admins::removePin, "4821"), Pair(409, "there is no PIN"))
    }

    @Test fun test_a_python_without_openssl_keeps_and_looks_at_no_pin() {
        val token = admins.setPin("4821")
        patch(admins, "CAN", false) {
            assertEqual(refused({ pin -> admins.setPin(pin) }, "5930"), Pair(409, admins.NO_WAY))
            assertEqual(refused({ pin -> admins.unlock(pin) }, "4821"), Pair(409, admins.NO_WAY))
            assertFalse(admins.knownDevice(headers(admins.HEADER to token)))
        }
        assertTrue(admins.knownDevice(headers(admins.HEADER to token)))
    }

    @Test fun test_a_long_wait_is_said_in_minutes() {
        admins.setPin("4821")
        assertEqual(admins._words(89), "89 seconds")
        assertEqual(admins._words(90), "2 minutes")
        patch(admins, "FIRST_WAIT", 600) { patch(admins, "FREE_TRIES", 1) {
            assertEqual(refused({ pin -> admins.unlock(pin) }, "0000"), Pair(429, "this is not the PIN: try again in 10 minutes"))
        } }
    }

    @Test fun test_no_first_pin_while_the_door_outside_cannot_be_turned_off() {
        val (status, said) = patch(signin, "withoutAPin", sideEffect = OSError("disk full")) {
            refused({ pin -> admins.setPin(pin) }, "4821")
        }
        assertEqual(status, 500)
        assertIn("disk full", said)
        assertFalse(admins.locked())
    }

    @Test fun test_the_pin_stays_while_the_door_outside_is_open() {
        admins.setPin("4821")
        patch(signin, "isSwitchedOn", returnValue = true) {
            assertEqual(refused(admins::removePin, "4821")[0], 409)
        }
        assertTrue(admins.locked())
        admins.removePin("4821")
        assertFalse(admins.locked())
    }

    @Test fun test_a_link_that_ran_out_is_forgotten() {
        val old = patch(time, "monotonic", returnValue = 1000.0) {
            admins.link("/api/backup/a").split("key=")[1]
        }
        patch(time, "monotonic", returnValue = 1000.0 + admins.LINK_SECONDS) {
            assertFalse(admins.opens("/api/backup/a", old))
            val new = admins.link("/api/backup/b").split("key=")[1]
            assertEqual(len(admins._links), 1)
            assertTrue(admins.opens("/api/backup/b", new))
            assertFalse(admins.opens("/api/backup/a", new), "a key opens its own path only")
            assertFalse(admins.opens("/api/backup/b", ""))
        }
    }

    @Test fun test_forgetting_an_unknown_device_changes_nothing() {
        val token = admins.setPin("4821")
        val before = (root / "admin.json").readBytes()
        admins.forget(headers(admins.HEADER to "someone else"))
        assertEqual((root / "admin.json").readBytes(), before)
        admins.forget(headers(admins.HEADER to token))
        assertFalse(admins.knownDevice(headers(admins.HEADER to token)))
    }
}
