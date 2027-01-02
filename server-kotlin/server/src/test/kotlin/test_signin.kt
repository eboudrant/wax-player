/** Signing in at the port for outside (server/signin.py, server/door.py), against a pretend Google on localhost. */
package test_signin

import base.*
import org.junit.Test
import server.*
import testing.*

val NAME = "music.example.com"
val SERVER = "DoorServer"
val CLIENT = dictOf("on" to true, "by" to signin.BY[true], "host" to NAME, "client_id" to "123.apps.googleusercontent.com", "client_secret" to "s3cret")
val KIM = dictOf("address" to "kim@example.com", "profile" to "main")

typealias Answer = Triple<Int, http.client.HTTPMessage, ByteArray>


/** The token endpoint: a code works once, for the client and the browser it was made for. */
class PretendGoogle : http.server.BaseHTTPRequestHandler() {
    companion object {
        var g: Dict = dictOf()
    }

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doPOST() {
        val g = PretendGoogle.g
        val form = urllib.parse.parseQsl(rfile.read(int(headers["Content-Length"])).decode()).toMap()
        g.list<Any?>("asked").add(form)
        val code = g.dict("codes").remove(form.getValue("code")) as Dict?
        val proof = base64.urlsafeB64encode(hashlib.sha256(form.getValue("code_verifier").encode()).digest()).rstrip(b("=")).decode()
        var right = code != null && proof == code["code_challenge"] && form["redirect_uri"] == code["redirect_uri"]
        right = right && form["client_id"] == CLIENT["client_id"] && form["client_secret"] == CLIENT["client_secret"]
        var (status, said) = if (right) Pair(200, dictOf("id_token" to (g["token"] as (Dict) -> String)(code!!))) else Pair(400, dictOf("error" to "invalid_grant"))
        if (truthy(g["status"])) {
            status = g.int("status")
        }
        val data = (g["raw"] as ByteArray?) or { json.dumps(said).encode() }
        sendResponse(status)
        if (status == 302) {
            sendHeader("Location", g.str("elsewhere"))
        }
        sendHeader("Content-Length", str(len(data)))
        endHeaders()
        wfile.write(data)
    }
}


/** Keeps cookies as a browser does, and goes where Google sends it. */
class Browser(test: SignInTest) {
    var t = test; var jar: Dict = dictOf()

    fun ask(method: String, path: String, vararg h: Pair<String, Any?>) = ask(method, path, null, *h)

    fun ask(method: String, path: String, body: Any?, vararg h: Pair<String, Any?>): Answer {
        val h = dictOf(*h)
        if (jar.isNotEmpty()) {
            h["Cookie"] = jar.map { (k, v) -> "$k=${s(v)}" }.joinToString("; ")
        }
        val (status, headers, said) = t.ask(t.door_, method, path, body, *h.pairs)
        for (c in headers.getAll("Set-Cookie") or { listOf() }) {
            val (name, _, rest) = c.partition("=")
            val value = rest.partition(";").first
            t.assertTrue(name.startsWith("__Host-"))
            for (part in listOf("Path=/", "Secure", "HttpOnly", "SameSite=Lax")) {
                t.assertIn(part, c)
            }
            jar.remove(name)
            if (value.isNotEmpty()) {
                jar[name] = value
            }
        }
        return Triple(status, headers, said)
    }

    fun toGoogle(): Dict {
        val (status, headers, _) = ask("GET", "/auth/google")
        t.assertEqual(status, 303)
        val to = urllib.parse.urlparse(headers["Location"]!!)
        t.assertEqual("${to.scheme}://${to.netloc}${to.path}", signin.CONSENT)
        return dictOf(*urllib.parse.parseQsl(to.query).toTypedArray())
    }

    fun back(asked: Dict, code: String = "", vararg more: Pair<String, Any?>): Answer {
        val q = urllib.parse.urlencode(dictOf("state" to asked["state"], "code" to (code or { t.aCode(asked) }), *more))
        return ask("GET", "/auth/callback?$q", "User_Agent" to "Mozilla/5.0 (iPhone) Version/19.0 Safari/604.1")
    }

    fun signIn(): String? {
        return back(toGoogle()).second["Location"]
    }
}


open class SignInTest : test_door.Doors() {
    lateinit var g: Dict
    lateinit var claims: Dict
    lateinit var b: Browser
    lateinit var said: Mock

    override fun setUp() {
        super.setUp()
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::PretendGoogle)
        threading.Thread(target = { httpd.serveForever(0.02) }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        PretendGoogle.g = dictOf("codes" to dictOf(), "asked" to mutableListOf<Any?>(), "token" to ::aToken); g = PretendGoogle.g
        claims = dictOf()
        signin._tried.clear()
        signin._read.clear()
        signin._ended.clear()
        signin._noted.clear()
        for (p in listOf(patcher(signin, "TOKEN", "http://127.0.0.1:${httpd.serverAddress.second}/token"), patcher(builtins, "print"))) {
            val one = p.start()
            if (one is Mock) said = one
            addCleanup { p.stop() }
        }
        pin()
        settings("people" to listOf(KIM))
        b = Browser(this)
    }

    open fun settings(vararg more: Pair<String, Any?>) {
        signin._save("google-signin.json", dictOf(*CLIENT.pairs, *more))
    }

    open fun aCode(asked: Dict): String {
        val code = "code-${len(g["asked"])}-${len(g["codes"])}"
        g.dict("codes")[code] = asked
        return code
    }

    open fun aToken(asked: Dict): String {
        var claims = dictOf(
            "iss" to "https://accounts.google.com",
            "aud" to CLIENT["client_id"],
            "azp" to CLIENT["client_id"],
            "exp" to time.time() + 3600,
            "sub" to "1001",
            "email" to "Kim@example.com",
            "email_verified" to true,
            "nonce" to asked["nonce"],
        )
        claims = dictOf(*claims.pairs, *this.claims.pairs).filter { (_, v) -> v != null }.toMutableMap()
        return listOf(dictOf("alg" to "RS256"), claims, "signature").map { p -> base64.urlsafeB64encode(json.dumps(p).encode()).rstrip(b("=")).decode() }.joinToString(".")
    }

    open fun me(b: Browser? = null): Any? {
        val (status, _, said) = (b ?: this.b).ask("GET", "/auth/me")
        return if (status == 200) json.loads(said) else status
    }

    @Test fun test_the_list_is_away() {
        b.signIn()
        val mark = signin._people()[0]["mark"]
        assertTrue(signin.isOnList("Kim@Example.com", mark as String))
        assertFalse(signin.isOnList("Kim@Example.com", "another"))
        (config.DATA_DIR / "google-signin.json").unlink()
        assertRaises<signin.Unreadable> {  // nobody can say that they are not on it
            signin.isOnList("kim@example.com", mark as String)
        }
        assertEqual(me(), 401)
    }

    @Test fun test_who_it_is_could_not_be_written_down() {
        val asked = b.toGoogle()
        val secret = b.jar["__Host-" + door.START.removePrefix("__Host-")]
        val e = patch(signin, "_save", sideEffect = OSError("full")) {
            assertRaises<signin.SignInError> {
                signin.finishForAQuestion(asked["state"] as String, aCode(asked), "", secret as String)
            }
        }
        assertEqual(e.why, "trouble")
        assertEqual(me(), 401)
    }

    @Test fun test_in_and_out() {
        assertEqual(b.ask("GET", "/").second["Location"], "https://$NAME/auth/")
        assertIn("<a href=\"https://$NAME/auth/google\">".encode(), b.ask("GET", "/auth/").third, "whoever came by plain http goes on with https")
        patch(signin, "host", returnValue = "") {
            assertEqual(door.DoorHandler()._home(), "", "no name: never the address of somebody else")
        }
        assertEqual(me(), 401)
        val asked = b.toGoogle()
        assertEqual(Pair(asked["redirect_uri"], asked["scope"]), Pair("https://$NAME/auth/callback", "openid email"))
        assertNotIn(b.jar[door.START], str(asked), "the secret stays in the browser")
        var (status, headers, _) = b.back(asked)
        assertEqual(listOf(status, headers["Location"], headers["Cache-Control"], headers["Referrer-Policy"]), listOf(303, "/", "no-store", "no-referrer"))
        assertEqual(b.jar.keys, mutableSetOf(door.SESSION, door.KNOWN))
        assertEqual(me(), dictOf("address" to "kim@example.com", "profile" to "main"))
        assertEqual(signin._people()[0]["number"], "1001", "noted")
        val (s) = signin._sessions().values
        assertEqual(s["browser"], "Safari on iPhone")
        assertEqual(listOf("/api/albums", "/api/libraries").map { p -> b.ask("GET", p).first }, listOf(200, 403), "in, and only to what is on the list")
        val (status_, headers_, _) = b.ask("GET", "/auth/"); status = status_; headers = headers_
        assertEqual(Pair(status, headers["Location"]), Pair(303, "/"), "signed in already")
        assertEqual(b.ask("GET", "/auth/?why=again").first, 200, "something is to be said")
        val was = b.jar.toMutableMap()
        assertEqual(b.ask("POST", "/auth/out", "{}", "Content_Type" to "application/json").first, 200)
        assertEqual(Pair(b.jar.keys, signin._sessions()), Pair(mutableSetOf(door.KNOWN), dictOf()))
        b.jar = was
        assertEqual(me(), 401, "a key that was kept is worth nothing")
        b.jar = dictOf(door.SESSION to was[door.KNOWN])
        assertEqual(me(), 401, "and being known opens nothing")
    }

    @Test fun test_only_hashes_and_nobody_else_may_read() {
        b.signIn()
        for (name in listOf("google-signin.json", "signed-in.json")) {
            val f = root / name
            assertEqual(f.stat().stMode and "777".toInt(8), "600".toInt(8))
            assertNotIn(b.jar[door.SESSION], f.readText())
            assertNotIn(b.jar[door.KNOWN], f.readText())
        }
        assertNotIn("kim", str(said.callArgsList).lower())
        assertIn("K***@example.com", str(said.callArgsList))
    }

    open fun refused(why: String, b: Browser? = null) {
        assertEqual((b ?: this.b).signIn(), "/auth/?why=$why")
        assertEqual(Pair(me(b), signin._sessions()), Pair(401, dictOf()))
    }

    @Test fun test_who_is_not_let_in() {
        for ((claims, why) in listOf(
            Pair(dictOf("email" to "stranger@example.com"), "not_listed"),
            Pair(dictOf("email" to "kim@example.com.evil.example"), "not_listed"),
            Pair(dictOf("email" to "Kim@example.com"), "not_listed"),   // lower() makes a plain k of it
            Pair(dictOf("email_verified" to false), "not_verified"),
            Pair(dictOf("email_verified" to "true"), "not_verified"),
            Pair(dictOf("email_verified" to null), "not_verified"),
            Pair(dictOf("email" to null), "not_verified"),
            Pair(dictOf("aud" to "another client"), "again"),
            Pair(dictOf("aud" to mutableListOf(CLIENT["client_id"], "other")), "again"),
            Pair(dictOf("azp" to "another client"), "again"),
            Pair(dictOf("aud" to "another client", "azp" to "another client"), "again"),
            Pair(dictOf("iss" to "https://accounts.example.com"), "again"),
            Pair(dictOf("exp" to time.time() - 3600), "again"),
            Pair(dictOf("nonce" to "of another visit"), "again"),
            Pair(dictOf("nonce" to null), "again"),
            Pair(dictOf("sub" to ""), "again"),
            Pair(dictOf("sub" to null), "again"),
        )) {
            subTest("claims" to claims) {
                this.claims = claims
                signin._tried.clear()
                refused(why)
            }
        }
    }

    @Test fun test_nobody_without_a_list() {
        for (people in listOf(listOf<Any?>(), null, "kim@example.com", listOf(dictOf("address" to "kim@example.com")), listOf(dictOf(*KIM.pairs, "profile" to "gone")), listOf(dictOf(*KIM.pairs, "address" to "")))) {
            subTest("people" to people) {
                settings("people" to people)
                refused("not_listed")
            }
        }
        (root / "google-signin.json").writeText("{ broken")
        assertEqual(b.ask("GET", "/auth/google").second["Location"], "/auth/?why=not_ready")
    }

    @Test fun test_an_address_that_changed_hands() {
        b.signIn()
        claims = dictOf("sub" to "2002")
        val other = Browser(this)
        assertEqual(other.signIn(), "/auth/?why=not_listed")
        assertEqual(Pair(me(other), me()["profile"]), Pair(401, "main"))
    }

    @Test fun test_a_code_is_worth_something_once_and_in_one_browser() {
        val asked = b.toGoogle()
        val code = aCode(asked)
        val thief = Browser(this)
        for (jar in listOf(dictOf(), dictOf(door.START to "x"), dictOf(door.START to ""))) {
            thief.jar = jar
            assertEqual(thief.back(asked, code).second["Location"], "/auth/?why=again")
        }
        val known = listOf("state", "nonce").associate { k -> k to signin._madeFrom("", k) }.toMutableMap()  // what no secret at all would give: anybody can work it out
        val proof = base64.urlsafeB64encode(hashlib.sha256(signin._madeFrom("", "verifier").encode()).digest()).rstrip(b("=")).decode()
        for (jar in listOf(dictOf(), dictOf(door.START to ""))) {
            thief.jar = jar
            assertEqual(thief.back(dictOf(*asked.pairs, *known.pairs, "code_challenge" to proof)).second["Location"], "/auth/?why=again")
        }
        thief.toGoogle()  // one that began a visit of its own
        assertEqual(thief.back(asked, code).second["Location"], "/auth/?why=again")
        assertEqual(g["asked"], listOf<Any?>(), "Google was not even asked")
        val was = b.jar.toMutableMap()
        assertEqual(b.back(asked, code).second["Location"], "/")
        b.jar = was
        assertEqual(b.back(asked, code).second["Location"], "/auth/?why=again", "used")
    }

    /** Nobody is signed in as another by a link: the code was made for another visit. */
    @Test fun test_somebody_elses_code_in_my_visit() {
        val code = aCode(Browser(this).toGoogle())
        assertEqual(b.back(b.toGoogle(), code).second["Location"], "/auth/?why=again")
    }

    @Test fun test_google_says_no_is_away_or_says_nonsense() {
        val asked = b.toGoogle()
        assertEqual(b.back(asked, "x", "error" to "access_denied").second["Location"], "/auth/?why=stopped")
        for ((g, why) in listOf(Pair(dictOf("status" to 500), "no_google"), Pair(dictOf("raw" to b("<html>")), "no_google"), Pair(dictOf("raw" to b("[]")), "again"), Pair(dictOf("raw" to b("{\u0022id_token\u0022: 5}")), "again"))) {
            subTest("g" to g) {
                this.g.putAll(dictOf("status" to 0, "raw" to b(""), *g.pairs))
                refused(why)
            }
        }
        this.g.putAll(dictOf("status" to 302, "raw" to b(""), "elsewhere" to signin.TOKEN.replace("/token", "/other")))
        val before = len(this.g["asked"])
        refused("again")
        assertEqual(len(this.g["asked"]), before + 1, "the secret goes nowhere else")
        patch(signin, "TOKEN", "http://127.0.0.1:1/token") {
            refused("no_google")
        }
        assertEqual(ask(home, "GET", "/api/status").first, 200, "home never asks Google")
    }

    @Test fun test_whoever_is_in_stays_in_without_google() {
        b.signIn()
        patch(signin, "TOKEN", "http://127.0.0.1:1/token") {
            assertEqual(me()["profile"], "main")
        }
    }

    @Test fun test_the_way_back_is_the_owners_name_whatever_is_said() {
        for (h in listOf(dictOf("Host" to "evil.example"), dictOf("X_Forwarded_Host" to "evil.example"), dictOf("X_Forwarded_Proto" to "http"), dictOf("Forwarded" to "host=evil.example"))) {
            val asked = b.ask("GET", "/auth/google", *h.pairs).second["Location"]
            assertIn(urllib.parse.quote("https://$NAME/auth/callback", safe = ""), asked)
            assertNotIn("evil", asked)
        }
    }

    @Test fun test_the_profile_is_theirs_whatever_is_said() {
        val other = profiles.add("Sam", null, false)
        settings("people" to listOf(KIM, dictOf("address" to "sam@example.com", "profile" to other)))
        claims = dictOf("email" to "sam@example.com", "sub" to "7")
        b.signIn()
        val seen = mutableListOf<Any?>()
        patch(
            door, "INSIDE", listOf(Pair("GET", re.compile("/api/status")))) { patch(
            handler.Handler::class, "_get", { h: handler.Handler -> Pair(seen.add(Pair(profiles.current(), h.headers["Cookie"])), h.sendJson(dictOf())) }) {
            assertEqual(b.ask("GET", "/api/status?profile=main", "X_Wax_Profile" to "main").first, 200)
        } }
        assertEqual(seen, listOf(Pair(other, null)))
    }

    @Test fun test_out_at_once() {
        fun gone() {
            settings("people" to listOf<Any?>())
        }

        fun aNewList() {  // the same address, put there again: it signs in anew
            settings("people" to listOf(KIM))
        }

        fun noProfile() {
            settings("people" to listOf(dictOf(*signin._people()[0].pairs, "profile" to "gone")))
        }

        fun removed() {
            signin.leave(signin._hash(b.jar[door.SESSION] as String))
        }

        fun fileAway() {
            (root / "signed-in.json").unlink()
        }

        fun longAgo() {
            val k = signin._hash(b.jar[door.SESSION] as String)
            signin._save("signed-in.json", dictOf("sessions" to dictOf(k to dictOf(*signin._sessions()[k].pairs, "used" to time.time() - signin.DAYS * 86400 - 1))))
        }

        fun closed() {
            settings("people" to signin._people(), "on" to false)
        }

        for (end in listOf(::closed, ::gone, ::aNewList, ::noProfile, ::removed, ::fileAway, ::longAgo)) {
            subTest("end" to end.name) {
                settings("people" to listOf(KIM))
                assertEqual(b.signIn(), "/")
                assertEqual(me()["profile"], "main")
                end()
                assertEqual(me(), 401)
                val old = b.jar.toMutableMap()
                settings("people" to listOf(KIM))
                assertEqual(Browser(this).signIn(), "/")
                b.jar = old
                assertEqual(me(), 401, "nor when they are on the list again, and in with another browser")
            }
        }
    }

    @Test fun test_a_long_answer_ends_with_the_session() {
        b.signIn()
        val sent = mutableListOf<Any?>()

        fun forEver(h: handler.Handler) {
            h.sendResponse(200)
            h.endHeaders()
            for (n in 0 until 500) {
                h.wfile.write(b("x"))
                sent.add(n)
                if (n == 3) {
                    settings("people" to listOf<Any?>())
                }
                time.sleep(0.01)
            }
        }

        patch(
            door, "INSIDE", listOf(Pair("GET", re.compile("/media/1")))) { patch(
            door, "LOOK_AGAIN", 0.05) { patch(
            handler.Handler::class, "_get", ::forEver) {
            b.ask("GET", "/media/1")
        } } }
        assertLess(len(sent), 100)
    }

    /** Kotlin only: here `sendJson` gives a long answer in pieces, and who stands between has a look at each. Signed out in the middle: no more of it. */
    @Test fun test_a_long_list_ends_with_the_session() {
        b.signIn()
        val long = List(60_000) { n -> dictOf("n" to n, "title" to "x".repeat(60)) }
        val whole = len(json.dumps(long, ensureAscii = false)); val by = original(signin, "bySession")
        var looks = 0; var got = 0
        patch(
            door, "INSIDE", listOf(Pair("GET", re.compile("/media/1")))) { patch(
            door, "LOOK_AGAIN", 0.0) { patch(
            handler.Handler::class, "_get", { h: handler.Handler -> h.sendJson(long) }) { patch(
            signin, "bySession", { k: Any? -> looks += 1; if (looks > 6) null else by(k) }) {
            got = try {
                len(b.ask("GET", "/media/1").third)
            } catch (e: http.client.IncompleteRead) {
                len(e.partial)
            }
        } } } }
        assertGreater(looks, 6)
        assertLess(got, whole / 4)
    }

    @Test fun test_a_long_answer_ends_with_another_profile() {
        val written = object : IO {
            override fun write(b: ByteArray) = len(b)
        }
        val out = door._WhileSignedIn(written, dictOf("session" to "s", "address" to "a", "profile" to "main"))
        for ((now, ends) in listOf(Pair(dictOf("session" to "s", "address" to "a", "profile" to "main"), false), Pair(dictOf("session" to "s", "address" to "a", "profile" to "other"), true))) {
            out._next = 0.0
            patch(signin, "bySession", { _: Any? -> now }) {
                if (ends) {
                    assertRaises<ConnectionResetError> { out.write(b("x")) }
                } else {
                    out.write(b("x"))
                }
            }
        }
    }

    @Test fun test_a_session_lasts_with_its_use() {
        b.signIn()
        val (k, s) = signin._sessions().entries.single()
        for ((ago, noted) in listOf(Pair(60, false), Pair(signin.USED_EVERY + 5, true))) {
            signin._save("signed-in.json", dictOf("sessions" to dictOf(k to dictOf(*s.pairs, "used" to int(time.time()) - ago))))
            var (_, headers, _) = b.ask("GET", "/auth/me")
            assertIn("Max-Age=${signin.DAYS * 86400}", headers["Set-Cookie"])
            assertEqual(time.time() - signin._sessions()[k]["used"] < 5, noted)
        }
    }

    @Test fun test_another_website_cannot_sign_out_or_change_anything() {
        b.signIn()
        for (h in listOf(dictOf("Origin" to "https://evil.example"), dictOf("Sec_Fetch_Site" to "cross-site"), dictOf("Sec_Fetch_Site" to "same-site"), dictOf("Origin" to "null"))) {
            assertEqual(b.ask("POST", "/auth/out", "", *h.pairs).first, 403, h)
        }
        assertEqual(b.ask("GET", "/auth/out").first, 403, "no link does it")
        assertEqual(me()["profile"], "main")
        assertEqual(b.ask("POST", "/auth/out", "{}", "Origin" to "https://$NAME", "Sec_Fetch_Site" to "same-origin").first, 200)
    }

    @Test fun test_not_too_many_tries() {
        for (_ in 0 until signin.TRIES) {
            b.back(b.toGoogle(), "nonsense")
        }
        refused("busy")
        signin._tried.clear()
        patch(signin, "_asking", access.Share(0)) {
            refused("busy")
        }
        assertFalse(signin._tried[""], "what never got to Google is no try")
    }

    @Test fun test_strangers_do_not_keep_out_who_was_here_before() {
        b.signIn()
        b.ask("POST", "/auth/out", "{}", "Content_Type" to "application/json")
        val stranger = Browser(this)
        for (_ in 0 until signin.TRIES) {
            stranger.back(stranger.toGoogle(), "nonsense")
        }
        for (madeUp in listOf("", "made up")) {
            stranger.jar[door.KNOWN] = madeUp
            assertEqual(stranger.signIn(), "/auth/?why=busy")
        }
        assertEqual(b.signIn(), "/")
        for (_ in 0 until signin.TRIES) {
            b.back(b.toGoogle(), "nonsense")
        }
        assertEqual(b.signIn(), "/auth/?why=busy", "a known one has its limit too")
    }

    // ── the disk, and files that somebody changed by hand ──

    @Test fun test_a_full_disk_throws_nobody_out() {
        b.signIn()
        val (k, s) = signin._sessions().entries.single()
        signin._note(mutableMapOf(k to dictOf(*s.pairs, "used" to int(time.time()) - signin.USED_EVERY - 5)))
        patch(os, "open", sideEffect = OSError(28, "No space left on device")) {
            assertEqual(me()["profile"], "main")
            assertEqual(Browser(this).signIn(), "/auth/?why=trouble", "told, not left without an answer")
            val was = b.jar.toMutableMap()
            val (status, _, said) = b.ask("POST", "/auth/out", "{}", "Content_Type" to "application/json")
            assertEqual(Pair(status, json.loads(said)), Pair(500, dictOf("error" to "signed out, but this server could not write it down")))
            assertNotIn(door.SESSION, b.jar)
            b.jar = was
            assertEqual(me(), 401, "signed out all the same")
        }
    }

    @Test fun test_what_cannot_be_read_now_is_not_written_over() {
        b.signIn()
        for (name in listOf("signed-in.json", "google-signin.json")) {
            val f = root / name
            val was = f.readBytes()
            f.chmod(0)
            signin._read.clear()
            val other = Browser(this)
            if (name == "signed-in.json") {
                assertEqual(Pair(me(), other.signIn()), Pair(401, "/auth/?why=trouble"))
            } else {
                assertRaises<OSError> {
                    signin._load(name, true)
                }
            }
            f.chmod("600".toInt(8))
            assertEqual(f.readBytes(), was)
        }
        assertEqual(me()["profile"], "main", "still in")
        (root / "signed-in.json").writeText("{ broken")
        assertEqual(b.signIn(), "/", "one that makes no sense: everybody signs in again")
    }

    @Test fun test_a_list_changed_by_hand() {
        val other = profiles.add("Sam", null, false)
        for (odd in listOf("x", null, 5, dictOf("address" to 5, "profile" to "main"), dictOf("address" to "a@example.com", "profile" to mutableListOf("main")))) {
            settings("people" to listOf(odd, KIM))
            assertEqual(Browser(this).signIn(), "/", odd)
            assertEqual(signin._settings().list<Any?>("people")[0], odd, "nothing of theirs is lost")
        }
        for (second in listOf(dictOf(*KIM.pairs, "profile" to other), dictOf(*KIM.pairs, "address" to "KIM@example.com"), dictOf(*KIM.pairs, "profile" to "gone"))) {
            settings("people" to listOf(KIM, second))
            val b = Browser(this)
            assertEqual(b.signIn(), "/auth/?why=not_listed", "twice there: not said as whom")
        }
        settings("people" to listOf(KIM), "host" to " Music.Example.com ")
        this.b.signIn()
        assertEqual(this.b.ask("POST", "/auth/out", "{}", "Origin" to "https://$NAME").first, 200)
    }

    @Test fun test_a_file_left_half_written_opens_nothing() {
        (root / "signed-in.tmp").writeText("old")
        (root / "signed-in.tmp").chmod("644".toInt(8))
        b.signIn()
        assertEqual((root / "signed-in.json").stat().stMode and "777".toInt(8), "600".toInt(8))
    }

    @Test fun test_an_error_nobody_thought_of() {
        patch(signin, "finish", sideEffect = AttributeError("x")) {
            assertEqual(b.signIn(), "/auth/?why=trouble")
        }
    }

    @Test fun test_signing_in_again_when_google_takes_its_time() {
        b.signIn()
        val old = b.jar.toMutableMap()
        val finish = original(signin, "finish")
        patch(door, "LOOK_AGAIN", 0.05) { patch(signin, "finish", { a: Any?, b: Any?, c: Any?, d: Any?, e: Any?, f: Any? -> Pair(time.sleep(0.2), finish(a, b, c, d, e, f)).second }) {
            assertEqual(b.signIn(), "/")
        } }
        assertEqual(Pair(me()["profile"], len(signin._sessions())), Pair("main", 1), "in, and the one before is gone")
        b.jar = old
        assertEqual(me(), 401)
    }

    /** The look at the list and the session are one step: removed before it, and nobody comes in. */
    @Test fun test_removed_while_google_answers() {
        val identity = original(signin, "_identity")

        fun slow(code: Any?, secret: Any?, known: Any?): Any? {
            val who = identity(code, secret, known)
            settings("people" to listOf<Any?>())
            return who
        }

        patch(signin, "_identity", ::slow) {
            refused("not_listed")
        }

        val saved = original(signin, "_save")

        fun isOwned(): Boolean {  // nobody else gets it now
            var free = false
            val other = threading.Thread(target = { free = signin._lock.acquire(blocking = false); if (free) signin._lock.release() })
            other.start()
            other.join()
            return !free
        }

        fun looks(name: Any?, d: Any?) {
            assertTrue(isOwned(), name)
            saved(name, d)
        }

        settings("people" to listOf(KIM))
        patch(signin, "_save", ::looks) {
            assertEqual(b.signIn(), "/")
        }
    }

    /** Another request reads the file in that moment: a first sign-in holds all the same. */
    @Test fun test_the_list_is_read_anew_while_somebody_is_put_down() {
        val mark = original(secrets, "tokenHex")

        fun readAnew(n: Any?): Any? {
            signin._read.clear()
            assertEqual(len(signin._people()), 1)
            return mark(n)
        }

        patch(secrets, "tokenHex", ::readAnew) {
            assertEqual(b.signIn(), "/")
        }
        assertEqual(me()["profile"], "main")
        assertTrue(signin._people()[0]["mark"])
    }

    /** A browser guards __Host- by the exact name; a sibling address of the domain could set one with a blank before it. */
    @Test fun test_a_name_that_looks_like_ours_is_not_ours() {
        b.signIn()
        val key = b.jar[door.SESSION]
        for (blank in listOf("\u00a0", "\u0085", "\u001c")) {
            assertEqual(ask(door_, "GET", "/auth/me", "Cookie" to "$blank${s(door.SESSION)}=${s(key)}").first, 401)
            assertEqual(ask(door_, "GET", "/auth/me", "Cookie" to "$blank${s(door.SESSION)}=x; ${s(door.SESSION)}=${s(key)}").first, 200)
        }
    }

    @Test fun test_an_owners_mistake_is_said_as_one() {
        g.putAll(dictOf("status" to 401, "raw" to b("{\u0022error\u0022: \u0022invalid_client\u0022}")))
        refused("trouble")
        assertIn("invalid_client", str(said.callArgsList))
        g.putAll(dictOf("status" to 400, "raw" to b("{\u0022error\u0022: \u0022a line\u005cnof theirs\u0022}")))
        refused("again")
        assertNotIn("of theirs", str(said.callArgsList))
        g.putAll(dictOf("status" to 429, "raw" to b("{}")))
        refused("no_google")
    }

    @Test fun test_a_time_that_cannot_be_right() {
        b.signIn()
        val (k, s) = signin._sessions().entries.single()
        signin._note(mutableMapOf(k to dictOf(*s.pairs, "used" to time.time() + signin.DAYS * 86400 + 60)))
        assertEqual(me(), 401)
    }

    @Test fun test_a_request_without_a_version() {
        val error = patch(door.DoorServer::class, "handleError") { error ->
            with_(socket.createConnection(door_, timeout = 5)) { s ->
                s.sendall(b("GET /auth/\r\n\r\n"))  // Python 3.12 waits for the empty line
                assertIn(b(" 400 "), s.recv(100))
                while (s.recv(4096).isNotEmpty()) {  // to its end: who leaves before is an error of its own there
                    // nothing
                }
            }
            error
        }
        assertFalse(error.called)
        assertEqual(ask(door_, "GET", "/auth/").first, 200)
    }

    @Test fun test_not_too_many_sessions() {
        var newest: Any? = null
        patch(signin, "MOST_SESSIONS", 2) {
            for (_ in 0 until 3) {
                Browser(this).signIn()
                newest = signin._sessions().keys.toSet()
                for ((n, x_) in signin._sessions().entries.sortedBy { (_, s) -> s.num("used") }.withIndex()) {  // one after another
                    val (k, s) = x_
                    signin._note((signin._sessions() + mapOf(k to dictOf(*s.pairs, "used" to s.num("used") - 100 + n))).toMutableMap())
                }
            }
        }
        assertEqual(len(signin._sessions()), 2)
        assertEqual(signin._sessions().keys, newest)
    }

    /** From the first page on, at every step of the way in. Not with what the page asks for then, nor at home. */
    @Test fun test_browsers_come_by_https_only() {
        fun told(headers: http.client.HTTPMessage): List<String>? {
            return headers.getAll("Strict-Transport-Security")
        }

        val only = mutableListOf("max-age=15552000")
        assertEqual(told(b.ask("GET", "/auth/").second), only)
        assertEqual(told(b.ask("GET", "/", "Sec_Fetch_Mode" to "navigate").second), only)
        assertEqual(told(b.ask("GET", "/auth/google").second), only)
        b.signIn()
        val (status, headers, _) = b.ask("GET", "/")
        assertEqual(Pair(status, told(headers)), Pair(200, only))
        assertIsNone(told(b.ask("GET", "/api/albums").second))
        assertIsNone(told(ask(home, "GET", "/").second), "at home it is http")
    }

    @Test fun test_the_page() {
        val (status, headers, said) = b.ask("GET", "/auth/?why=not_listed")
        assertEqual(Triple(status, headers["X-Frame-Options"], headers["Cache-Control"]), Triple(200, "DENY", "no-store, no-transform"))
        assertEqual(headers["Content-Security-Policy"], door.PAGE_MAY)
        assertIn(b("This account is not on the list"), said)
        for (word in listOf(b("wax"), b("wx-"), b("/*"), b("<!--"), b(".py"))) {
            assertNotIn(word, said.lower(), "whose it is, or what, is not said")
        }
        for (color in listOf(b("--bg: 22 21 20;"), b("--bg: 222 219 211;"), b("prefers-color-scheme: light"))) {
            assertIn(color, said)
        }
        assertNotIn(b("{{"), said)
        assertNotIn(b("<script"), said)
        assertNotIn(b("alert(1)"), b.ask("GET", "/auth/?why=%3Cscript%3Ealert(1)%3C/script%3E").third)
        assertEqual(mutableSetOf("again", "stopped", "not_listed", "not_verified", "no_google", "busy", "not_ready", "trouble") - door.PAGES.keys, setOf<String>())
    }

    /** Shown once, in the browser that asked, and in no address line. */
    @Test fun test_the_address_that_is_not_on_the_list() {
        claims = dictOf("email" to "<b>zoe&{{note}}@example.com")
        refused("not_listed")
        val page = "/auth/?why=not_listed"
        assertNotIn(b("zoe"), Browser(this).ask("GET", page).third)
        val said = b.ask("GET", page).third
        assertIn(b("<b><!--email_off-->&lt;b&gt;zoe&amp;{{note}}@example.com<!--/email_off--></b>"), said, "nobody on the way writes over it")
        assertNotIn(door.REFUSED, b.jar)
        assertNotIn(b("zoe"), b.ask("GET", page).third)
        assertNotIn("zoe", str(this.said.callArgsList))
        b.jar[door.REFUSED] = "%%%"
        assertEqual(b.ask("GET", page).first, 200)
    }

    /** Covers are the same for ever at home, and any proxy may keep them; from here they are for one browser. */
    @Test fun test_nothing_is_kept_on_the_way() {
        b.signIn()
        val headers = patch(
            door, "INSIDE", listOf(Pair("GET", re.compile("/static/.+")))) { patch(
            config, "STATIC_DIR", config.STATIC_DIR) {
            val name = (config.STATIC_DIR / "vendor").rglob("*").first { p -> p.isFile() }
            b.ask("GET", "/static/${s(name.relativeTo(config.STATIC_DIR))}").second
        } }
        assertIn("private", headers["Cache-Control"])
        assertNotIn("public", headers["Cache-Control"])
        assertIn("private", b.ask("GET", "/auth/me").second["Cache-Control"])
    }

    // ── what the owner sets, at home ──

    open fun set(what: String, body: Any?, vararg h: Pair<String, Any?>, where: Pair<String, Int>? = null): Pair<Int, Any?> {
        patch(door, "follow") {
            val (status, _, said) = ask(where ?: home, "POST", "/api/outside/$what", json.dumps(body), "Content_Type" to "application/json", *h)
            return Pair(status, json.loads(said))
        }
    }

    @Test fun test_from_nothing_to_somebody_who_listens() {
        (root / "google-signin.json").unlink()
        val sam = profiles.add("Sam", null, false)
        assertEqual(set("switch", dictOf("on" to true)).first, 400, "not before it is set up")
        assertEqual(set("address", dictOf("host" to "https://${NAME.upper()}/")).first, 200)
        assertEqual(set("client", dictOf("client_id" to CLIENT["client_id"], "client_secret" to "s3cret")).first, 200)
        assertEqual(set("switch", dictOf("on" to true)).first, 400, "nobody could come in")
        var (status, said) = set("people", dictOf("address" to " Kim@Example.com ", "profile" to sam))
        assertEqual(this.b.ask("GET", "/auth/google").second["Location"], "/auth/?why=not_ready", "still off")
        assertEqual(set("switch", dictOf("on" to true)).first, 200)
        assertEqual(this.b.signIn(), "/")
        assertEqual(me(), dictOf("address" to "kim@example.com", "profile" to sam))
        val (status_, said_) = set("people", dictOf("address" to "kim@example.com", "profile" to "main")); status = status_; said = said_
        assertEqual(me()["profile"], "main", "another profile, from the next thing they do")
        assertEqual(
            Pair(said["people"], said["way_back"]), Pair(listOf(dictOf("address" to "kim@example.com", "profile" to "main", "came" to true)), "https://$NAME/auth/callback"),
        )
        val (b) = said["browsers"]
        assertEqual(Pair(b["address"], b["browser"]), Pair("kim@example.com", "Safari on iPhone"))
        assertNotIn("s3cret", str(said))
        assertNotIn(this.b.jar[door.SESSION], str(said))
        assertNotIn(signin._hash(this.b.jar[door.SESSION] as String), str(said))
        set("browsers/remove", dictOf("id" to b["id"]))
        assertEqual(me(), 401)
        this.b.signIn()
        set("people/remove", dictOf("address" to "KIM@example.com"))
        assertEqual(Triple(me(), signin._sessions(), signin._people()), Triple(401, dictOf(), listOf<Any?>()))
    }

    @Test fun test_what_is_not_taken() {
        for (bad in listOf("", null, 5, "192.168.1.5", "nas.local", "nas", "$NAME:8443", "$NAME/x", "a b.com", "$NAME\r\nX: y", "http://$NAME")) {
            assertEqual(set("address", dictOf("host" to bad)).first, 400, bad)
        }
        val good = dictOf("client_id" to CLIENT["client_id"], "client_secret" to "x")
        for (bad in listOf(dictOf("client_id" to "123"), dictOf("client_id" to "9.apps.googleusercontent.com", "client_secret" to ""), dictOf("client_secret" to "a b"), dictOf("client_id" to null))) {
            assertEqual(set("client", dictOf(*good.pairs, *bad.pairs)).first, 400, bad)
        }
        for (bad in listOf(
            dictOf("address" to "kim"),
            dictOf("address" to "a@b"),
            dictOf("address" to "<x>@example.com"),
            dictOf("address" to "a@example.com, b@example.com"),
            dictOf("profile" to "gone"),
            dictOf("profile" to null),
        )) {
            assertEqual(set("people", dictOf(*KIM.pairs, *bad.pairs)).first, 400, bad)
        }
        assertEqual(signin._settings()["client_secret"], "s3cret", "as it was")
        assertEqual(set("client", dictOf(*good.pairs, "client_secret" to "")).first, 200)
        assertEqual(signin._settings()["client_secret"], "s3cret", "kept")
        patch(signin, "MOST_PEOPLE", 1) {
            assertEqual(set("people", dictOf(*KIM.pairs, "address" to "more@example.com")).first, 400)
        }
        assertEqual(set("nothing", dictOf()).first, 404)
    }

    @Test fun test_only_at_home() {
        b.signIn()
        val out = dictOf("X_Forwarded_For" to "8.8.8.8")
        assertEqual(set("switch", dictOf("on" to false), *out.pairs).first, 403)
        assertEqual(b.ask("POST", "/api/outside/switch", "{\"on\": false}", "Content_Type" to "application/json").first, 403)
        assertEqual(b.ask("GET", "/api/outside").first, 403)
        assertEqual(ask(home, "GET", "/api/outside", *out.pairs).first, 403)
        val (status, _, said) = ask(home, "GET", "/api/outside")
        assertEqual(Triple(status, json.loads(said)["on"], json.loads(said)["pin"]), Triple(200, true, true))
        token = ""
        assertEqual(ask(home, "GET", "/api/outside").first, 403, "an admin's")
    }

    @Test fun test_the_switch_opens_and_closes_the_port() {
        signin._save("google-signin.json", dictOf(*CLIENT.filter { (k, _) -> k != "on" }.pairs, "people" to mutableListOf(KIM)))  // never switched
        var server: door.DoorServer? = null  // a true one, at a port that the system picks: a class cannot stand in for it here

        fun there(): Boolean {
            try {
                socket.createConnection(Pair("127.0.0.1", server!!.serverAddress.second), timeout = 5).close()
            } catch (e: ConnectionRefusedError) {
                return false
            }
            return true
        }

        val out = dictOf("X_Forwarded_For" to "8.8.8.8")
        val turn = { on: Boolean -> ask(home, "POST", "/api/outside/switch", json.dumps(dictOf("on" to on)), "Content_Type" to "application/json") }
        addCleanup { door.stop() }
        patch(config, "OUTSIDE_PORT", 0) { patch(door, "room", returnValue = 200) { made ->  // asked by each DoorServer as it is made
            door.follow()
            assertEqual(Pair(door.isOpen(), access.ownDoor), Pair(false, false), "home is as it was until the first time")
            assertEqual(json.loads(turn(true).third)["open"], true)
            server = door._server
            assertEqual(Triple(made.callCount, there(), access.ownName), Triple(1, true, NAME))
            assertEqual(ask(home, "GET", "/api/status", *out.pairs).first, 403)
            assertEqual(json.loads(turn(false).third)["open"], false)
            assertFalse(there())
            assertEqual(ask(home, "GET", "/api/status", *out.pairs).first, 403, "closed for everybody: home's port does not take its place")
            assertEqual(ask(home, "GET", "/api/status").first, 200)
        } }
    }

    @Test fun test_the_switch_does_not_shut_out_the_page_it_is_on() {
        fun turn(vararg h: Pair<String, Any?>): Answer {
            return ask(home, "POST", "/api/outside/switch", "{\"on\": true}", *h, "Content_Type" to "application/json", "Sec_Fetch_Site" to "same-origin")
        }

        addCleanup { door.stop() }
        signin.switch(false)
        patch(door, "follow") { follow ->
            for ((name, word) in listOf(Pair("wax.example.net", "ALLOWED_HOSTS"), Pair(NAME, str(config.OUTSIDE_PORT)))) {
                for (h in listOf(dictOf("Host" to name), dictOf("Host" to "192.168.1.9:8780", "X_Forwarded_Host" to name), dictOf("Host" to "192.168.1.9:8780", "Referer" to "https://$name/")).cut(0, if (
                    name == NAME) 3 else 2)) {
                    val (status, _, said) = turn(*h.pairs)
                    assertEqual(Triple(status, name in json.loads(said)["error"], word in json.loads(said)["error"]), Triple(400, true, true), h)
                }
            }
            assertEqual(Pair(signin.isOn(), follow.called), Pair(false, false))
            patch(config, "ALLOWED_HOSTS", "wax.example.net") {
                assertEqual(turn("Host" to "wax.example.net").first, 200)
            }
            assertEqual(turn("Host" to "192.168.1.9:8780").first, 200)
        }
    }

    @Test fun test_the_name_this_page_was_opened_by_does_not_become_the_one_for_outside() {
        fun name(new: Any?, vararg h: Pair<String, Any?>): Int {
            val body = json.dumps(dictOf("host" to new)); val h = dictOf(*h) or { dictOf("Host" to "wax.example.net") }
            return ask(home, "POST", "/api/outside/address", body, "Content_Type" to "application/json", *h.pairs).first
        }

        patch(config, "ALLOWED_HOSTS", "wax.example.net") { patch(door, "follow") {
            patch(access, "ownDoor", true) {
                assertEqual(Pair(name("wax.example.net"), signin.host()), Pair(400, NAME))
                assertEqual(name("wax.example.net", "Host" to "192.168.1.9:8780", "Origin" to "https://wax.example.net"), 400, "a proxy that writes another Host")
                assertEqual(Pair(name("new.example.net"), signin.host()), Pair(200, "new.example.net"))
            }
            assertEqual(name("wax.example.net"), 200, "nothing is shut out yet: the switch says it")
        } }
    }

    @Test fun test_players_that_get_no_music_are_a_line_in_the_log() {
        patch(door, "_open") { patch(builtins, "print") { said ->
            addCleanup { door.stop() }
            for ((public, lines) in listOf(Pair("192.168.1.9", 0), Pair(NAME.upper(), 1))) {
                patch(config, "PUBLIC_HOST", public) {
                    door.follow()
                }
                assertEqual(said.callCount, lines)
            }
            patch(config, "PUBLIC_HOST", "") { patch(signin, "host", { "" }) {
                door.follow()
            } }
            assertEqual(said.callCount, 1, "no name, no such line")
        } }
    }

    @Test fun test_what_a_browser_is_called() {
        val iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 26_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) {} Mobile/15E148 Safari/604.1"
        for ((part, name) in listOf(Pair("CriOS/140.0", "Chrome"), Pair("FxiOS/140.0", "Firefox"), Pair("EdgiOS/140.0", "Edge"), Pair("Version/26.0", "Safari"))) {
            assertEqual(signin.browserName(iphone.replace("{}", part)), "$name on iPhone")
        }
    }

    @Test fun test_a_full_disk_is_said() {
        val (status, _, said) = patch(os, "open", sideEffect = OSError(28, "No space left on device")) {
            ask(home, "POST", "/api/outside/address", "{\"host\": \"new.example.com\"}", "Content_Type" to "application/json")
        }
        assertEqual(Triple(status, "disk" in json.loads(said)["error"], signin.host()), Triple(500, true, NAME))
    }

    @Test fun test_the_name_players_use_is_not_the_one_for_outside() {
        patch(config, "PUBLIC_HOST", "Music.example.org") { assertRaises<signin.SetupError> {
            signin.setAddress("https://music.example.org/")
        } }
        signin.setAddress("https://music.example.org/")
    }

    @Test fun test_settings_that_cannot_be_read_open_nothing() {
        val out = dictOf("X_Forwarded_For" to "8.8.8.8")
        addCleanup { setattr(access, "ownDoor", false) }
        addCleanup { door.stop() }
        for (text in listOf("{\"on\": tr", "[]")) {
            (root / "google-signin.json").writeText(text)
            door.start()
            assertEqual(Pair(door.isOpen(), ask(home, "GET", "/api/status", *out.pairs).first), Pair(false, 403), text)
        }
        assertEqual(ask(home, "GET", "/api/status").first, 200)
    }

    @Test fun test_a_list_that_cannot_be_read_is_not_begun_anew() {
        (root / "google-signin.json").writeText("{ broken")
        for (change in listOf(
            { signin.setAddress("new.example.com") },
            { signin.removePerson("x@example.com") },
            { signin.putPerson("x@example.com", "main") },
        )) {
            assertRaises<OSError> {
                change()
            }
        }
        assertEqual((root / "google-signin.json").readText(), "{ broken")
    }

    @Test fun test_somebody_who_was_there_twice() {
        settings("people" to listOf(KIM, KIM))
        assertIsNone(signin._person(KIM["address"] as String))
        signin.putPerson(KIM["address"], "main")
        assertEqual(signin._people().map { p -> p["address"] }, listOf(KIM["address"]))
    }

    @Test fun test_nothing_of_it_in_a_backup() {
        b.signIn()
        val made = root / "b.zip"
        backup._writeZip(made as Path, null, config.USER_DB_FILE as Path)
        with_(zipfile.ZipFile(made)) { z ->
            assertFalse(z.namelist().filter { n -> "sign" in n }, z.namelist())
            for (n in z.namelist()) {
                assertNotIn(b("kim@example.com"), z.read(n), n)
            }
        }
    }

    @Test fun test_the_door_is_open_only_while_all_of_it_holds() {
        assertTrue(signin.isOn())
        for (p in listOf(patcher(admins, "CAN", false), patcher(config, "OUTSIDE_NEVER", true))) {
            p.start()
            try {
                assertFalse(signin.isOn())
            } finally {
                p.stop()
            }
        }
        for (missing in listOf(dictOf("host" to ""), dictOf("client_id" to 5), dictOf("client_secret" to ""), dictOf("on" to "yes"), dictOf("by" to "off"))) {
            settings(*missing.pairs)
            assertFalse(signin.isOn(), missing)
        }
        for (d in listOf(dictOf(), dictOf("opened" to null, "host" to null))) {
            assertEqual(signin.opened(d), " ")
        }
    }

    @Test fun test_without_a_pin_the_switch_goes_off_for_good() {
        signin.withoutAPin()
        assertTrue(signin.isOn(), "there is a PIN: nothing changes")
        patch(admins, "locked", { false }) {
            assertEqual(signin.whyOff(), "pin", "said before the switch is written")
        }
        patch(admins, "locked", { false }) {
            signin.withoutAPin()
        }
        assertEqual(Triple(signin._settings()["on"], signin.whyOff(), signin.isOn()), Triple(false, "pin", false))
        settings("on" to false, "why" to "else")
        assertEqual(signin.whyOff(), "", "somebody turned it off: nothing to tell")
    }

    @Test fun test_what_cannot_be_read_counts_as_used_and_to_be_closed() {
        patch(signin, "_load", sideEffect = signin.Unreadable("away")) {
            assertEqual(Pair(signin.isOver(), signin.wasOn()), Pair(true, true))
        }
        assertEqual(Pair(signin.isOver(), signin.wasOn()), Pair(false, true))
        (root / "google-signin.json").unlink()
        assertEqual(Pair(signin.isOver(), signin.wasOn()), Pair(false, false))
    }

    @Test fun test_only_entries_that_make_sense_count_as_people_and_sessions() {
        settings("people" to listOf(KIM, "x", dictOf("address" to "a@example.com"), dictOf("address" to 5, "profile" to "main"), dictOf("address" to "", "profile" to "main")))
        assertEqual(signin._people(), listOf(KIM))
        settings("people" to "kim@example.com")
        assertEqual(signin._people(), listOf<Any?>())
        for (found in listOf(listOf<Any?>(), "x", null)) {
            signin._save("signed-in.json", dictOf("sessions" to found))
            assertEqual(signin._sessions(), dictOf())
        }
        signin._save("signed-in.json", dictOf("sessions" to dictOf("a" to "x", "b" to dictOf("address" to 5), "c" to dictOf("address" to "k"))))
        assertEqual(signin._sessions().toMutableList(), listOf("c"))
    }

    @Test fun test_signed_in_files_that_cannot_be_read() {
        (root / "signed-in.json").writeText("{")
        assertEqual(signin._load("signed-in.json", true), dictOf(), "nonsense: everybody signs in again")
        (root / "signed-in.json").unlink()
        (root / "signed-in.json").mkdir()
        assertEqual(signin._sessions(), dictOf())
        assertRaises<signin.Unreadable> {  // it may hold everybody: never written over
            signin._sessions(true)
        }
    }

    @Test fun test_nobody_is_who_they_were_without_their_mark() {
        b.signIn()
        val (k, s) = signin._sessions().entries.single()
        assertIsNone(signin.still(KIM["address"] as String, ""))
        assertEqual(len(signin.public()["browsers"]), 1)
        for (bad in listOf(dictOf("mark" to ""), dictOf("mark" to "another"), dictOf("address" to "gone@example.com"), dictOf("used" to "yesterday"))) {
            signin._note(mapOf(k to dictOf(*s.pairs, *bad.pairs)))
            assertIsNone(signin.bySession(k), bad)
            assertEqual(signin.public()["browsers"], listOf<Any?>(), bad)
        }
        assertEqual(Triple(signin._number("5"), signin._number(null), signin._number(5)), Triple(0, 0, 5))
    }

    @Test fun test_a_person_without_a_mark_gets_one_at_the_next_sign_in() {
        settings("people" to listOf(dictOf(*KIM.pairs, "number" to "1001")))
        b.signIn()
        assertRegex(signin._people()[0].str("mark"), "^[0-9a-f]{16}\$")
    }

    @Test fun test_google_must_come_with_a_code() {
        val asked = b.toGoogle()
        val q = urllib.parse.urlencode(dictOf("state" to asked["state"]))
        assertEqual(b.ask("GET", "/auth/callback?$q").second["Location"], "/auth/?why=stopped")
        assertEqual(g["asked"], listOf<Any?>())
    }

    @Test fun test_what_google_says_must_be_whole() {
        for ((claims, why) in listOf(
            Pair(dictOf("sub" to 1001), "again"),
            Pair(dictOf("sub" to ""), "again"),
            Pair(dictOf("email" to null), "not_verified"),
            Pair(dictOf("email" to "kim"), "not_verified"),
            Pair(dictOf("email" to 5), "not_verified"),
        )) {
            subTest(str(claims)) {
                this.claims = claims
                refused(why)
            }
        }
    }

    @Test fun test_the_secret_goes_nowhere_that_is_not_https() {
        patch(signin, "TOKEN", "http://google.example.com/token") { _ -> patch(urllib.request, "buildOpener") { out ->
            refused("no_google")
            out.assertNotCalled()
        } }
    }

    @Test fun test_tries_count_for_a_minute() {
        for (_ in 0 until signin.TRIES) {
            b.back(b.toGoogle(), "nonsense")
        }
        val later = time.monotonic() + signin.TRIES_SECONDS + 1
        patch(time, "monotonic", returnValue = later) {
            assertEqual(b.signIn(), "/")
        }
    }

    @Test fun test_what_is_no_name_is_not_taken_as_one() {
        for (name in listOf("a.".repeat(127) + "com", "music.local", "localhost", "192.168.1.2", "music.example.com:8443", null)) {
            assertRaises<signin.SetupError>(msg = name) {
                signin.setAddress(name)
            }
        }
        assertEqual(signin.host(), NAME)
    }

    @Test fun test_on_again_while_it_is_on_keeps_who_was_given_something() {
        signin.switch(true)
        val was = signin.opened(signin._settings())
        signin.switch(true)
        assertEqual(signin.opened(signin._settings()), was)
        signin.switch(false)
        signin.switch(true)
        assertNotEqual(signin.opened(signin._settings()), was)
    }

    @Test fun test_a_session_that_is_gone_is_not_written_back() {
        b.signIn()
        val (k, s) = signin._sessions().entries.single()
        val later = time.time() + signin.USED_EVERY + 60
        patch(time, "time", returnValue = later) { patch(signin, "_alive", { dictOf() }) {
            signin._noted.clear()
            signin.used(k)
        } }
        assertEqual(signin._sessions()[k]["used"], s["used"])
        patch(signin, "_save", sideEffect = AssertionError("written")) {
            signin.leave("no such session")
        }
        assertIn(k, signin._sessions())
    }

    @Test fun test_signed_out_also_when_it_could_not_be_written_down() {
        b.signIn()
        val key = b.jar[door.SESSION]
        val status = patch(signin, "_save", sideEffect = OSError("full")) {
            b.ask("POST", "/auth/out", "{}", "Content_Type" to "application/json").first
        }
        assertEqual(status, 500)
        assertNotIn(door.SESSION, b.jar)
        assertIsNone(signin.byKey(key as String))
    }

    @Test fun test_signing_in_anew_works_when_the_old_session_cannot_be_struck() {
        b.signIn()
        val old = b.jar[door.SESSION]
        patch(signin, "leave", sideEffect = OSError("full")) { leave ->
            assertEqual(b.signIn(), "/")
            leave.assertCalledOnceWith(signin._hash(old as String))
        }
        assertNotEqual(b.jar[door.SESSION], old)
    }

    @Test fun test_why_google_cannot_be_asked_is_passed_on() {
        patch(signin, "begin", sideEffect = signin.SignInError("busy")) {
            assertEqual(b.ask("GET", "/auth/google").second["Location"], "/auth/?why=busy")
        }
    }

    @Test fun test_an_error_of_ours_in_the_sign_in_says_trouble_and_who_leaves_gets_nothing() {
        var (status, headers, said) = patch(signin, "begin", sideEffect = RuntimeError("secret words")) {
            b.ask("GET", "/auth/google")
        }
        assertEqual(Triple(status, headers["Location"], said), Triple(303, "/auth/?why=trouble", b("")))
        patch(signin, "begin", sideEffect = OSError()) { assertRaises<http.client.RemoteDisconnected> {
            b.ask("GET", "/auth/google")
        } }
        patch(invitation, "redeem", sideEffect = RuntimeError()) {
            val (status_, headers_, said_) = ask(door_, "POST", "/auth/join", "{\"secret\": \"x\"}", "Content_Type" to "application/json"); status = status_; headers = headers_; said = said_
        }
        assertEqual(Pair(status, json.loads(said)["why"]), Pair(503, "trouble"))
    }

    @Test fun test_an_error_after_the_answer_began_is_not_answered_twice() {
        fun half(handler: door.DoorHandler, forDevice: Any?): Any? {
            handler.sendResponse(200)
            handler.sendHeader("Content-Length", "0")
            handler.endHeaders()
            throw RuntimeError()
        }

        patch(door.DoorHandler::class, "_signInPage", ::half) { _ -> patch(door.DoorHandler::class, "_go") { go ->
            assertEqual(b.ask("GET", "/auth/").first, 200)
            go.assertNotCalled()
        } }
    }

    @Test fun test_who_cannot_be_looked_up_is_answered_with_nothing() {
        b.signIn()
        patch(signin, "byKey", sideEffect = OSError()) { assertRaises<http.client.RemoteDisconnected> {
            b.ask("GET", "/api/albums")
        } }
    }

    @Test fun test_a_made_up_address_in_the_cookie_is_not_shown() {
        b.jar[door.REFUSED] = "abcde"
        val (status, headers, said) = b.ask("GET", "/auth/?why=not_listed")
        assertEqual(status, 200)
        assertIn(b("somebody else"), said)
        assertNotIn(b("abcde"), said)
        assertNotIn(door.REFUSED, b.jar, "and it is not kept")
    }

    @Test fun test_the_address_is_shown_only_on_the_page_that_says_it_is_not_listed() {
        b.jar[door.REFUSED] = base64.urlsafeB64encode(b("who@example.com")).decode().rstrip("=")
        assertNotIn(b("who@example.com"), b.ask("GET", "/auth/?why=again").third)
    }

    @Test fun test_the_page_asked_by_head_has_no_body() {
        val (status, headers, said) = b.ask("HEAD", "/auth/")
        assertEqual(Pair(status, said), Pair(200, b("")))
        assertGreater(int(headers["Content-Length"]), 0)
    }
}
