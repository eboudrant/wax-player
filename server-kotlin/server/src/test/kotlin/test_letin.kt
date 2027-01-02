/** A device that a person lets in from outside (server/letin.py): the question, the press, the code, and whose the device is afterwards. */
package test_letin

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import testing.*

val CASES = json.loads((Path(__test__).parent.parent / "shared/cases/sign-in.json").readText())
val ASK = CASES["ask"] as String
val HERE = dictOf("Origin" to "https://${test_signin.NAME}", "Sec_Fetch_Site" to "same-origin", "Content_Type" to "application/x-www-form-urlencoded")


/** As a device reads it. */
fun wayBack(uri: String, name: String): Dict? {
    val to = urllib.parse.urlparse(uri)
    val said = urllib.parse.parseQs(to.query, keepBlankValues = true)
    if ("${to.scheme}:${to.path}" != letin.WAY_BACK || to.netloc.isNotEmpty() || (said["from"] ?: listOf()).map { v -> v.lower() } != listOf(name) || ("code" in said) == ("no" in said)) {
        return null
    }
    if (said["no"] == listOf("1")) {
        return dictOf("no" to true)
    }
    val code = said["code"] ?: listOf()
    return if (len(code) == 1 && invitation.isSecret(code[0])) dictOf("code" to code[0]) else null
}


class CasesTest : TestCase() {
    @Test fun test_the_way_back() {
        for (c in CASES["ways_back"]["cases"]) {
            assertEqual(wayBack(c["uri"] as String, CASES["device"]["name"] as String), c["is"], c)
        }
    }

    @Test fun test_what_it_asks_with() {
        val d = CASES["device"]
        assertEqual(hashlib.sha256((d["proof"] as String).encode()).hexdigest(), CASES["ask"])
        val to = urllib.parse.urlparse(CASES["open"] as String)
        assertEqual(urllib.parse.parseQsl(to.query).toMutableMap(), dictOf("ask" to CASES["ask"], "device" to d["calls_itself"]))
        assertEqual(letin.read(letin.asked(CASES["ask"], d["calls_itself"])), Pair(CASES["ask"], d["calls_itself"]))
    }

    @Test fun test_the_answers_are_the_servers() {
        for (c in CASES["answers"]["cases"]) {
            assertEqual(invitation.WHY[c["why"]][0], c["status"])
        }
    }

    @Test fun test_a_cookie_that_is_none() {
        val good = letin.asked(CASES["ask"], "Tablet")
        for (bad in listOf(
            "",
            ".",
            ASK,
            good + "=",
            good + "A",
            good.cut(1),
            ASK.upper() + ".VGFibGV0",
            "$ASK.====",
            "$ASK.__79",
            good + "x".repeat(500),
        )) {
            assertIsNone(letin.read(bad), bad)
        }
        for (bad in listOf("", null, 5, "x".repeat(64), ASK + "a", ASK + "\n")) {
            assertEqual(letin.asked(bad, "Tablet"), "")
        }
    }
}


abstract class LetInTest : test_signin.SignInTest() {
    lateinit var proof: String
    lateinit var key: String
    override fun setUp() {
        super.setUp()
        invitation.forget()
        letin.end()
        proof = secrets.tokenUrlsafe(32); key = secrets.tokenUrlsafe(32)
    }

    open fun begin(b: test_signin.Browser? = null, device: String = "Kitchen tablet", proof: String? = null): test_signin.Answer {
        var b = b
        b = b ?: this.b
        val q = urllib.parse.urlencode(dictOf("ask" to hashlib.sha256((proof ?: this.proof).encode()).hexdigest(), "device" to device))
        val (status, headers, _) = b.ask("GET", "/auth/device?$q")
        assertEqual(Pair(status, headers["Location"]), Pair(303, "/auth/device"), "out of the address line")
        return b.ask("GET", "/auth/device")
    }

    open fun google(b: test_signin.Browser? = null): String? {
        var b = b
        b = b ?: this.b
        val (_, headers, _) = b.ask("GET", "/auth/google?for=device")
        val asked = dictOf(*urllib.parse.parseQsl(urllib.parse.urlparse(headers["Location"]!!).query).toTypedArray())
        return b.back(asked).second["Location"]
    }

    open fun word(page: ByteArray): String {
        val found = re.search("""name="word" value="([\w-]{43})"""", page.decode())
        assertTrue(found, page.cut(-900))
        return found!![1]!!
    }

    open fun press(page: Any?, answer: String = "yes", b: test_signin.Browser? = null, vararg h: Pair<String, Any?>): Any? {
        val body = urllib.parse.urlencode(dictOf("word" to (if (page is String) page else word(page as ByteArray)), "answer" to answer))
        val (status, headers, _) = (b ?: this.b).ask("POST", "/auth/device", body, *dictOf(*HERE.pairs, *h).pairs)
        return if (status == 303) headers["Location"] else status
    }

    /** The question, for a browser that was signed out. */
    open fun asked(b: test_signin.Browser? = null, device: String = "Kitchen tablet", proof: String? = null): ByteArray {
        begin(b, device, proof)
        assertEqual(google(b), "/auth/device")
        return (b ?: this.b).ask("GET", "/auth/device").third
    }

    open fun code(): String {
        return wayBack(press(asked()) as String, test_signin.NAME)["code"] as String
    }

    open fun join(code: Any?, proof: String? = null, key: String? = null, vararg more: Pair<String, Any?>): Any? {
        val body = json.dumps(dictOf("code" to code, "proof" to (proof ?: this.proof), "key" to (key ?: this.key), *more))
        val (_, headers, answer) = ask(door_, "POST", "/auth/join", body, "Content_Type" to "application/json")
        val said = json.loads(answer) as Dict
        assertEqual(headers["X-Wax-Why"], said["why"])
        assertFalse("Set-Cookie" in headers)
        return said["why"] or { said }
    }

    open fun get(path: String = "/auth/me", key: String? = null, method: String = "GET", body: Any? = null): Any? {
        val (status, headers, said) = ask(door_, method, path, body, "X_Wax_Key" to (key ?: this.key))
        return headers["X-Wax-Why"] as Any? or { (if (status == 200) json.loads(said)!! else status) }
    }

    open fun listed(): List<Dict> {
        return invitation.public().list("devices")
    }

    open fun letIn(): Any? {
        val said = join(code())
        assertIsInstance<Map<*, *>>(said)
        return said
    }
}


@RunWith(OwnTests::class)  // not the tests of the sign-in once more
class QuestionTest : LetInTest() {
    @Test fun test_one_who_is_away_lets_a_device_in() {
        var (status, headers, page) = begin()
        assertEqual(status, 200)
        assertIn(b("/auth/google?for=device"), page)
        assertIn(b("asks to be let in"), page)
        assertEqual(google(), "/auth/device")
        assertEqual(me(), 401, "this browser is signed in to nothing")
        val (status_, headers_, page_) = b.ask("GET", "/auth/device"); status = status_; headers = headers_; page = page_
        for (part in listOf(b("Let this device in?"), "“Kitchen tablet”".encode(), profiles.public()[0].str("name").encode(), b("kim@example.com"))) {
            assertIn(part, page)
        }
        assertEqual(Triple(headers["Referrer-Policy"], headers["X-Frame-Options"], headers["Cache-Control"]), Triple("same-origin", "DENY", door.AS_IT_IS))
        assertIn("form-action 'self' ${letin.SCHEME}:;", headers["Content-Security-Policy"])
        assertIn("frame-ancestors 'none'", headers["Content-Security-Policy"])
        val to = press(page)
        val code = wayBack(to as String, test_signin.NAME)["code"]
        assertEqual(b.jar.keys.filter { k -> "ask" in k }, listOf<String>(), "the browser forgets it")
        assertEqual(Triple(me(), signin._sessions(), signin._sessions(what = "known")), Triple(401, dictOf(), dictOf()))
        val said = join(code)
        assertEqual(Pair(said["profile"]["id"], (said as Dict).keys), Pair("main", mutableSetOf("server", "profile", "device")))
        assertEqual(join(code), said, "an answer that got lost")
        assertEqual(get(), dictOf("address" to "kim@example.com", "profile" to "main", "device" to "Kitchen tablet"))
        val one = listed()[0]
        assertEqual(listOf(one["person"], one["new"], one["name"], one["id"]), listOf("kim@example.com", true, "Kitchen tablet", said["device"]))
        val kept = (root / invitation.FILE).readText()
        for (secret in listOf(key, proof, code)) {
            assertNotIn(secret, kept)
            assertNotIn(secret, str(this.said.mockCalls))
        }
    }

    @Test fun test_who_is_signed_in_already_is_asked_too_and_stays() {
        b.signIn()
        var (_, _, page) = begin()
        assertIn(b("Let this device in?"), page)
        assertIsInstance<Map<*, *>>(join(wayBack(press(page) as String, test_signin.NAME)["code"]))
        assertEqual(me()["address"], "kim@example.com")
    }

    @Test fun test_another_account() {
        val two = profiles.add("Ada")
        settings("people" to listOf(test_signin.KIM, dictOf("address" to "ada@example.com", "profile" to two)))
        b.signIn()
        begin()
        claims = dictOf("email" to "ada@example.com", "sub" to "1002")
        assertEqual(google(), "/auth/device")
        val said = join(wayBack(press(b.ask("GET", "/auth/device").third) as String, test_signin.NAME)["code"])
        assertEqual(Pair(said["profile"]["id"], get()["address"]), Pair(two, "ada@example.com"))
        assertEqual(me()["address"], "kim@example.com", "who was signed in here still is")
    }

    @Test fun test_no() {
        val page = asked()
        assertEqual(wayBack(press(page, "no") as String, test_signin.NAME), dictOf("no" to true))
        assertEqual(Pair(listed(), letin._codes), Pair(listOf<Any?>(), dictOf()))
        assertIn(b("This is over"), b.ask("GET", "/auth/device").third)
    }

    @Test fun test_the_press_counts_only_from_the_question() {
        val page = asked()
        for (h in listOf(dictOf("Origin" to "null"), dictOf("Origin" to "https://example.org"), dictOf("Sec_Fetch_Site" to "cross-site"), dictOf("Sec_Fetch_Site" to "same-site"))) {
            assertEqual(press(page, h = h.pairs), 403, h)
        }
        assertEqual(
            b.ask("POST", "/auth/device", "word=${this.word(page)}&answer=yes", "Content_Type" to HERE["Content_Type"]).second["Location"],
            "/auth/device?why=press",
            "it does not say where it comes from",
        )
        for (kw in listOf(dictOf("answer" to "maybe"), dictOf("answer" to ""), dictOf("Content_Type" to "text/plain"))) {
            assertEqual(press(page, kw.str("answer", "yes"), h = kw.filter { (k, _) -> k != "answer" }.pairs), "/auth/device?why=press", kw)
        }
        for (word in listOf("", "x".repeat(43), this.word(page).cut(0, -1))) {
            assertEqual(press(word), "/auth/device?why=press", word)
        }
        assertEqual(press("w".repeat(2000)), "/auth/device?why=press")
        assertEqual(letin._codes, dictOf())
        assertIn(b("That did not count"), b.ask("GET", "/auth/device?why=press").third)
        assertEqual(press(page), "/auth/device?why=press", "a newer question is open")
    }

    @Test fun test_the_press_counts_once_and_in_this_browser() {
        val page = asked(); val other = test_signin.Browser(this)
        asked(other, proof = secrets.tokenUrlsafe(32))
        assertEqual(press(page, b = other), "/auth/device?why=press", "somebody else's word")
        val jar = b.jar.toMutableMap()
        assertIn("code=", press(page))
        b.jar = jar
        assertEqual(press(page), "/auth/device?why=press")
        assertEqual(press(page, b = test_signin.Browser(this)), "/auth/device?why=press", "nobody's browser")
    }

    @Test fun test_once_also_for_who_stays_signed_in() {
        b.signIn()
        val page = begin().third; val jar = b.jar.toMutableMap()
        assertIn("code=", press(page))
        b.jar = jar
        assertEqual(press(page), "/auth/device?why=press")
        assertEqual(len(letin._codes), 1)
    }

    @Test fun test_after_the_press_the_browser_is_nobodys() {
        for (answer in listOf("yes", "no")) {
            val page = asked(); val token = b.jar[door.ASKER]
            press(page, answer)
            assertEqual(Pair(letin._people, letin.who(token as String, null)), Pair(dictOf(), null))
        }
    }

    @Test fun test_who_left_the_list_and_is_there_again_begins_anew() {
        asked()
        val token = b.jar[door.ASKER]
        val person = letin.who(token as String, null)!!
        val word = letin.question(person, "0".repeat(64), "Tablet")
        assertEqual(letin.answer(dictOf(*person.pairs, "mark" to "another"), word, true), "")
        assertEqual(letin.answer(dictOf(*person.pairs, "address" to "ada@example.com"), word, true), "")
        settings("people" to listOf(dictOf(*signin._people()[0].pairs, "mark" to "another")))
        assertIsNone(letin.who(token as String, null))
    }

    @Test fun test_only_the_question_says_where_one_comes_from() {
        asked()
        val c = http.client.HTTPConnection(door_.first, door_.second, timeout = 10)
        addCleanup { c.close() }
        val said = mutableListOf<Any?>()
        for (path in listOf("/auth/device", "/auth/me", "/auth/device")) {  // on one line
            c.request("GET", path, headers = dictOf("Cookie" to b.jar.map { (k, v) -> "$k=${s(v)}" }.joinToString("; ")))
            val r = c.getresponse()
            r.read()
            said.add(r.headers["Referrer-Policy"])
        }
        assertEqual(said, listOf("same-origin", "no-referrer", "same-origin"))
    }

    /** The cookie says another device by now: a press is never for that one, unseen. */
    @Test fun test_a_question_that_was_put_in_another_place() {
        val other = "/auth/device?ask=${s("0".repeat(64))}&device=Other"
        var page = asked()
        b.ask("GET", other)
        assertEqual(Pair(press(page), letin._codes), Pair("/auth/device?why=press", dictOf()), "who signed in for the first alone")
        b.signIn()
        page = begin().third
        b.ask("GET", other)
        assertEqual(join(wayBack(press(page) as String, test_signin.NAME)["code"])["profile"]["id"], "main")
        assertEqual(listed()[0]["name"], "Kitchen tablet", "the one that was shown")
    }

    @Test fun test_what_is_no_question() {
        for (q in listOf("", "?ask=", "?ask=abc&device=x", "?device=x&ask=${s("G".repeat(64))}")) {
            val b = test_signin.Browser(this)
            b.ask("GET", "/auth/device$q")
            assertIn(b("This is over"), b.ask("GET", "/auth/device").third, q)
        }
        val page = asked(device = "<b>Update</b>‮\n \"press\"")
        assertIn("“&lt;b&gt;Update&lt;/b&gt; &quot;press&quot;”".encode(), page)
        assertNotIn(b("<b>Update"), page)
        assertIn("“A device”".encode(), asked(device = ""))
    }

    @Test fun test_who_is_not_on_the_list() {
        begin()
        claims = dictOf("email" to "zoe@example.com")
        assertEqual(google(), "/auth/device?why=not_listed")
        val page = b.ask("GET", "/auth/device?why=not_listed").third
        assertIn(b("zoe@example.com"), page)
        assertIn(b("for=device"), page)
        assertEqual(press("x".repeat(43)), "/auth/device?why=press")
        claims = dictOf()
        assertEqual(google(), "/auth/device", "another account")
    }

    @Test fun test_the_cookie_of_the_question_opens_nothing_else() {
        asked()
        val token = b.jar[door.ASKER]
        for (name in listOf(door.SESSION, door.ASKER, door.KNOWN)) {
            b.jar = dictOf(name to token)
            assertEqual(b.ask("GET", "/api/albums").first, 401, name)
        }
    }

    @Test fun test_who_signed_in_for_one_question_is_not_asked_another() {
        asked()
        val page = begin(proof = secrets.tokenUrlsafe(32)).third
        assertIn(b("Sign in to listen"), page)
        assertEqual(google(), "/auth/device")
        assertIn(b("Let this device in?"), b.ask("GET", "/auth/device").third)
        b.signIn()
        b.ask("POST", "/auth/out", null, *HERE.pairs)
        assertIn(b("Sign in to listen"), b.ask("GET", "/auth/device").third, "signed out is signed out")
    }

    @Test fun test_the_next_question_after_another_account() {
        settings("people" to listOf(test_signin.KIM, dictOf("address" to "ada@example.com", "profile" to profiles.add("Ada"))))
        b.signIn()
        begin()
        claims = dictOf("email" to "ada@example.com", "sub" to "1002")
        google()
        assertIn(b("ada@example.com"), b.ask("GET", "/auth/device").third)
        val page = begin(proof = secrets.tokenUrlsafe(32)).third
        assertIn(b("kim@example.com"), page)
        assertNotIn(door.ASKER, b.jar)
        assertIn("code=", press(page))
    }

    @Test fun test_the_question_is_gone_when_google_is_done() {
        begin()
        val (_, headers, _) = b.ask("GET", "/auth/google?for=device")
        val asked = dictOf(*urllib.parse.parseQsl(urllib.parse.urlparse(headers["Location"]!!).query).toTypedArray())
        b.jar.pop(door.ASKED)
        assertEqual(Pair(b.back(asked).second["Location"], letin._people), Pair("/auth/device", dictOf()))
    }

    /** They signed in for the first device: that never lets the second one in. */
    @Test fun test_another_question_while_google_is_open() {
        begin()
        val (_, headers, _) = b.ask("GET", "/auth/google?for=device")
        val asked = dictOf(*urllib.parse.parseQsl(urllib.parse.urlparse(headers["Location"]!!).query).toTypedArray())
        begin(device = "Other", proof = secrets.tokenUrlsafe(32))
        assertEqual(Pair(b.back(asked).second["Location"], letin._people), Pair("/auth/device?why=again", dictOf()))
        val page = b.ask("GET", "/auth/device?why=again").third
        assertIn(b("Begin again"), page)
        assertNotIn(b("name=\u0022word\u0022"), page)
        google()
        assertIn(b("Other"), b.ask("GET", "/auth/device").third)
    }

    @Test fun test_no_question_no_google() {
        assertEqual(b.ask("GET", "/auth/google?for=device").second["Location"], "/auth/device")
        assertNotIn(door.START, b.jar)
    }

    @Test fun test_another_account_that_is_not_on_the_list() {
        b.signIn()
        begin()
        claims = dictOf("email" to "zoe@example.com")
        assertEqual(google(), "/auth/device?why=not_listed")
        val page = b.ask("GET", "/auth/device?why=not_listed").third
        assertIn(b("This account is not on the list."), page)
        assertIn(b("kim@example.com"), page)
    }

    @Test fun test_a_list_of_devices_that_cannot_be_read() {
        b.signIn()
        (root / invitation.FILE).writeText("{")
        assertIn(b("does not work now"), begin().third)
    }

    @Test fun test_its_time() {
        val page = asked()
        patch(time, "monotonic", returnValue = time.monotonic() + letin.ASKING) {
            assertEqual(press(page), "/auth/device?why=press")
        }
        assertEqual(signin.isOn(), true)
    }

    @Test fun test_a_question_ends_with_the_door() {
        var page = asked()
        settings("people" to signin._people(), "opened" to "another")
        assertEqual(press(page), "/auth/device?why=press")
        page = asked()
        settings("people" to listOf<Any?>())
        assertEqual(press(page), "/auth/device?why=press", "off the list between the question and the press")
    }

    @Test fun test_not_more_than_so_many_are_kept() {
        for (n in 0 until letin.MOST + 5) {
            letin.signedInForIt(dictOf("address" to "a$n", "mark" to "b"), "")
        }
        assertEqual(len(letin._people), letin.MOST)
        for (_ in 0 until letin.MOST) {
            letin.signedInForIt(dictOf("address" to "one", "mark" to "b"), "")
        }
        val said = letin._people.values.map { d -> d["address"] }
        assertEqual(Pair(said.count { it == "one" }, len(said)), Pair(letin.MOST_EACH, letin.MOST), "one person pushes out their own")
    }
}


@RunWith(OwnTests::class)  // not the tests of the sign-in once more
class CodeTest : LetInTest() {
    @Test fun test_who_caught_the_code() {
        val code = this.code()
        assertEqual(join(code, proof = secrets.tokenUrlsafe(32)), "unknown")
        assertEqual(join(code), "unknown", "it is worth nothing to anybody then")
        assertEqual(listed(), listOf<Any?>())
    }

    @Test fun test_once() {
        val code = this.code()
        assertIsInstance<Map<*, *>>(join(code))
        assertEqual(join(code, key = secrets.tokenUrlsafe(32)), "used")
        assertEqual(len(listed()), 1)
        assertEqual(get(method = "POST", path = "/auth/out"), dictOf("ok" to true))
        assertEqual(Pair(join(code), get()), Pair("used", "signed_out"), "it is not in again by the same code")
    }

    @Test fun test_what_is_no_code() {
        val code = this.code()
        for (body in listOf(
            dictOf("code" to code),
            dictOf("code" to code, "proof" to proof),
            dictOf("code" to 5, "proof" to proof, "key" to key),
            dictOf("code" to code, "proof" to code, "key" to key),
        )) {
            val (status, headers, _) = ask(door_, "POST", "/auth/join", json.dumps(body), "Content_Type" to "application/json")
            assertEqual(Pair(status, headers["X-Wax-Why"]), Pair(400, "unclear"), body)
        }
        assertEqual(join(code, more = arrayOf("secret" to "s".repeat(43))), "unclear")
        assertEqual(join(secrets.tokenUrlsafe(32)), "unknown")
        assertIsInstance<Map<*, *>>(join(code), "none of it used the code up")
    }

    @Test fun test_an_answer_that_got_lost_with_a_restart() {
        val code = this.code()
        val said = join(code)
        letin.end()
        assertEqual(Pair(join(code), len(listed())), Pair(said, 1))
        assertEqual(join(code, key = secrets.tokenUrlsafe(32)), "unknown")
    }

    @Test fun test_removed_while_the_disk_is_full() {
        val code = this.code()
        val one = join(code)["device"]
        patch(signin, "_save", sideEffect = OSError("full")) { assertRaises<OSError> {
            invitation.remove(one)
        } }
        assertEqual(Pair(join(code), get()), Pair("used", "signed_out"))
    }

    @Test fun test_an_error_before_it_is_written_down() {
        val code = this.code()
        patch(invitation, "_in", sideEffect = OSError("away")) {
            assertEqual(join(code), "trouble")
        }
        assertEqual(listed(), listOf<Any?>())
        assertIsInstance<Map<*, *>>(join(code))
    }

    @Test fun test_remove_all_ends_what_is_under_way() {
        for ((path, body) in listOf(Pair("browsers/remove", dictOf("all" to true)), Pair("device", dictOf("remove_all" to true)))) {
            val code = this.code(); val other = test_signin.Browser(this)
            val page = asked(other, proof = secrets.tokenUrlsafe(32))
            assertEqual(ask(home, "POST", "/api/outside/$path", json.dumps(body), "Content_Type" to "application/json").first, 200)
            assertEqual(Pair(join(code), press(page, b = other)), Pair("unknown", "/auth/device?why=press"), path)
        }
    }

    /** Somebody who presses without a pause, before and after each step of it. */
    @Test fun test_nobody_comes_in_between_the_halves_of_a_removal() {
        val tried = mutableListOf<String>()

        fun tryIt() {
            proof = secrets.tokenUrlsafe(32); key = secrets.tokenUrlsafe(32)
            val page = begin().third
            val code = if (b("Let this device in?") in page) wayBack(press(page) as String, test_signin.NAME) else null
            tried.add(if (truthy(code) && (join(code["code"]) is Map<*, *>)) key else "")
        }

        fun between(module: Any, name: String, takes: Int): Patcher<*> {
            val real = original(module, camel(name))

            fun step(vararg args: Any?): Any? {
                tryIt()
                try {
                    return real(*args)
                } finally {
                    tryIt()
                }
            }

            return if (takes == 0) patcher(module, camel(name), { step() }) else patcher(module, camel(name), { a: Any? -> step(a) })
        }

        for (everything in listOf(true, false)) {
            for (full in listOf(false, true)) {  // a disk that is full: each step comes all the same
                tried.clear()
                b.signIn()
                val shown = signin.public()["browsers"].map { s -> s["id"] }.first()
                val body = if (everything) dictOf("all" to true) else dictOf("id" to shown)
                val real = original(signin, "_save")

                fun save(name: Any?, d: Any?) {
                    if (full && name == "signed-in.json") {
                        throw OSError("full")
                    }
                    real(name, d)
                }

                val steps = listOf(between(signin, "remove_browsers", 0), between(signin, "remove_browser", 1), between(letin, "end", 1), between(invitation, "remove_all", 0))
                for (p in steps) p.start()
                val status = try {
                    patch(signin, "_save", ::save) {
                        ask(home, "POST", "/api/outside/browsers/remove", json.dumps(body), "Content_Type" to "application/json").first
                    }
                } finally {
                    for (p in steps.reversed()) p.stop()
                }
                assertEqual(status, if (full) 500 else 200)
                assertTrue(tried[0], "before it began")
                assertEqual(tried.cut(1).filter { k -> truthy(k) }, listOf<Any?>(), Pair(everything, full))
                key = tried[0]
                assertEqual(get() == "signed_out", everything, "one that was let in before stays when only its browser is removed")
                invitation.removeAll()
            }
        }
    }

    @Test fun test_a_browser_that_is_removed_leaves_no_code_of_another_account() {
        settings("people" to listOf(test_signin.KIM, dictOf("address" to "ada@example.com", "profile" to profiles.add("Ada"))))
        b.signIn()
        val shown = signin.public().list<Any?>("browsers")[0]["id"]
        claims = dictOf("email" to "ada@example.com", "sub" to "1002")
        val code = this.code()
        letin.end("0".repeat(len(shown)))
        assertEqual(len(letin._codes), 1, "another browser")
        ask(home, "POST", "/api/outside/browsers/remove", json.dumps(dictOf("id" to shown)), "Content_Type" to "application/json")
        assertEqual(join(code), "unknown")
    }

    @Test fun test_a_browser_that_is_removed_leaves_no_code() {
        b.signIn()
        val code = wayBack(press(begin().third) as String, test_signin.NAME)["code"]
        ask(home, "POST", "/api/outside/browsers/remove", json.dumps(dictOf("id" to "0".repeat(16))), "Content_Type" to "application/json")
        assertEqual(len(letin._codes), 1, "another one")
        val shown = signin.public().list<Any?>("browsers")[0]["id"]
        ask(home, "POST", "/api/outside/browsers/remove", json.dumps(dictOf("id" to shown)), "Content_Type" to "application/json")
        assertEqual(join(code), "unknown")
    }

    @Test fun test_a_key_that_is_there_already() {
        letIn()
        proof = secrets.tokenUrlsafe(32)
        assertEqual(join(code()), "unclear")
    }

    @Test fun test_its_key_takes_no_invitation() {
        letIn()
        val secret = invitation.invite("main", email.message.Message()).str("text").split("/")[5]
        for (ask in listOf({ invitation.redeem(secret, key, "x") }, { invitation.reserve(signin._hash(secret), signin._hash(key), "x") })) {
            val e = assertRaises<invitation.Refused> {
                ask()
            }
            assertEqual(e.why, "unclear")
        }
        assertEqual(Triple(len(listed()), invitation._devices(), invitation._waiting()), Triple(1, dictOf(), dictOf()))
    }

    @Test fun test_its_time() {
        val code = this.code(); val now = time.monotonic()
        patch(time, "monotonic", returnValue = now + letin.GOOD + 1) {
            assertEqual(join(code), "old")
        }
        assertIsInstance<Map<*, *>>(join(code))
        patch(time, "monotonic", returnValue = now + letin.GOOD + 1) {
            assertIsInstance<Map<*, *>>(join(code), "its answer got lost")
        }
    }

    @Test fun test_what_ends_a_code() {
        for ((change, why) in listOf(Pair(dictOf("opened" to "x"), "unknown"), Pair(dictOf("people" to mutableListOf<Any?>()), "unknown"), Pair(dictOf("on" to false), "trouble"))) {
            settings("people" to listOf(test_signin.KIM))
            val code = this.code()
            settings("people" to signin._people(), *change.pairs)
            assertEqual(join(code), why, change)
        }
    }

    @Test fun test_a_full_disk() {
        val code = this.code()
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(join(code), "trouble")
        }
        assertIsInstance<Map<*, *>>(join(code), "the same again, later")
    }

    @Test fun test_so_many_for_one_person() {
        patch(invitation, "MOST_SIGNED", 1) {
            val waits = code()
            letIn()
            assertEqual(join(waits, key = secrets.tokenUrlsafe(32)), "full")
            assertIn(b("no room for one more"), asked())
        }
    }
}


@RunWith(OwnTests::class)  // not the tests of the sign-in once more
class WhoseItIsTest : LetInTest() {
    @Test fun test_it_goes_with_its_person() {
        letIn()
        val mark = signin._people()[0]["mark"]
        settings("people" to listOf<Any?>())
        assertEqual(Pair(get(), listed()), Pair("signed_out", listOf<Any?>()))
        settings("people" to listOf(test_signin.KIM))
        assertEqual(get(), "signed_out", "there again, as somebody new")
        settings("people" to listOf(dictOf(*test_signin.KIM.pairs, "mark" to mark)))
        assertIsInstance<Map<*, *>>(get())
        signin.removePerson("Kim@example.com")
        invitation.leavePerson("Kim@example.com")
        assertEqual(invitation._signed(), dictOf())
    }

    @Test fun test_one_that_was_not_used_for_long_is_still_listed() {
        val one = letIn()["device"]
        assertEqual(listed().map { d -> Pair(d["new"], d["unused"]) }, listOf(Pair(true, false)))
        patch(time, "time", returnValue = time.time() + 91 * 86400) {
            assertEqual(listed().map { d -> Triple(d["id"], d["new"], d["unused"]) }, listOf(Triple(one, false, true)))
            invitation.remove(one)
            assertEqual(listed(), listOf<Any?>())
        }
    }

    @Test fun test_what_a_full_disk_left_goes_with_the_next_one() {
        letIn()
        val old = next(iter(invitation._signed()))
        settings("people" to listOf(test_signin.KIM))  // off the list and on it again, and nobody could write the first half down
        key = secrets.tokenUrlsafe(32)
        letIn()
        assertEqual(Pair(len(invitation._signed()), old in invitation._signed()), Pair(1, false))
    }

    @Test fun test_removed_at_home() {
        letIn()
        val (status, _, said) = ask(home, "POST", "/api/outside/people/remove", json.dumps(dictOf("address" to "kim@example.com")), "Content_Type" to "application/json")
        assertEqual(listOf(status, json.loads(said)["devices"], invitation._signed(), get()), listOf(200, listOf<Any?>(), dictOf(), "signed_out"))
    }

    @Test fun test_who_could_not_be_removed_stays() {
        letIn()
        val status = patch(signin, "_save", sideEffect = OSError("full")) {
            ask(home, "POST", "/api/outside/people/remove", json.dumps(dictOf("address" to "kim@example.com")), "Content_Type" to "application/json").first
        }
        assertEqual(status, 500)
        assertIsInstance<Map<*, *>>(get(), "still on the list")
    }

    @Test fun test_the_profile_is_the_persons_of_now() {
        letIn()
        val two = profiles.add("Ada")
        settings("people" to listOf(dictOf(*signin._people()[0].pairs, "profile" to two)))
        assertEqual(Pair(get()["profile"], listed()[0]["profile"]), Pair(two, two))
        assertRaises<signin.SetupError> {
            invitation.change(listed()[0]["id"], profile = "main")
        }
        profiles.remove(two)
        assertEqual(get(), "trouble", "its person is there, the profile is not: it keeps its key")
    }

    /** Not in Python: beside the answer as it was, why. The key stays, and is good again with another profile. */
    @Test fun test_why_when_the_profile_of_its_person_is_gone() {
        letIn()
        val was = signin._people()[0]; val two = profiles.add("Ada")
        fun said(): Pair<Int, Any?> = ask(door_, "GET", "/auth/me", null, "X_Wax_Key" to key).let { (status, _, said) -> Pair(status, json.loads(said)) }
        val trouble = dictOf("error" to "this server cannot tell right now: try again", "why" to "trouble")
        settings("people" to listOf(dictOf(*was.pairs, "profile" to two)))
        profiles.remove(two)
        assertEqual(said(), Pair(503, dictOf(*trouble.pairs, "reason" to "profile_gone")))
        assertEqual(get(), "trouble")
        patch(invitation, "_alive", returnValue = false) { patch(invitation, "_late", returnValue = false) {
            assertEqual(said(), Pair(503, trouble), "its days are over: no more than before")
        } }
        settings("people" to listOf(was))
        assertEqual(said().first, 200, "the same key")
        settings("people" to listOf(test_signin.KIM))
        assertNotIn("reason", said().second as Dict, "off the list, and on it again as somebody else")
        settings("people" to listOf<Any?>())
        assertNotIn("reason", said().second as Dict, "off the list")
    }

    @Test fun test_it_knows_its_server_while_its_person_is_on_the_list() {
        val one = letIn()["device"]; val at = "192.168.1.20:8780"; val random = secrets.tokenUrlsafe(32)

        fun proves(): Any? {
            invitation._asked.clear()
            try {
                return "proof" in invitation.prove(one, random, at, Pair("192.168.1.20", 8780), "192.168.1.30")
            } catch (e: invitation.Refused) {
                return e.why
            }
        }

        val was = signin._people()[0]
        assertIs(proves(), true)
        settings("people" to listOf(dictOf(*was.pairs, "profile" to "gone")))
        assertEqual(Pair(proves(), get()), Pair(true, "trouble"), "at home it knows where it is, and outside it stays out")
        settings("people" to listOf(dictOf(*was.pairs, "mark" to "another")))
        assertEqual(proves(), "no_proof", "off the list, and there again as somebody new")
        settings("people" to listOf<Any?>())
        assertEqual(proves(), "no_proof")
        settings("people" to listOf(was))
        invitation.remove(one)
        assertEqual(proves(), "no_proof")
    }

    @Test fun test_what_cannot_be_read_signs_nobody_out() {
        letIn()
        (root / "google-signin.json").writeText("{")
        assertEqual(get(), "trouble")
    }

    @Test fun test_the_list_at_home() {
        val one = letIn()["device"]

        fun tell(vararg body: Pair<String, Any?>): Any? {
            val (status, _, said) = ask(home, "POST", "/api/outside/device", json.dumps(dictOf("id" to one, *body)), "Content_Type" to "application/json")
            return Pair(status, (json.loads(said) as Dict)["devices"])
        }

        assertEqual(tell("seen" to true)[1][0]["new"], false)
        assertEqual(tell("name" to "Bath")[1][0]["name"], "Bath")
        assertEqual(tell("profile" to "main")[0], 400)
        assertEqual(tell("remove" to true), Pair(200, listOf<Any?>()))
        assertEqual(get(), "signed_out")
        key = secrets.tokenUrlsafe(32); proof = secrets.tokenUrlsafe(32)
        letIn()
        assertEqual(tell("remove_all" to true), Pair(200, listOf<Any?>()))
        assertEqual(get(), "signed_out")
    }

    @Test fun test_90_days_and_then_a_week() {
        letIn()
        val now = time.time()
        patch(time, "time", returnValue = now + 91 * 86400) {
            assertEqual(get(), "trouble")
        }
        patch(time, "time", returnValue = now + 99 * 86400) {
            assertEqual(get(), "signed_out")
        }
        assertEqual(invitation._signed(), dictOf())
    }

    @Test fun test_a_wrong_clock_throws_nobody_out() {
        letIn()
        val first = key; key = secrets.tokenUrlsafe(32); proof = secrets.tokenUrlsafe(32)
        patch(time, "time", returnValue = time.time() + 91 * 86400) {
            letIn()
        }
        assertIsInstance<Map<*, *>>(get(key = first), "the clock is right again")
    }

    /** Gone back to one that knows no such device: it writes the file without them, and lets none of them in. */
    @Test fun test_a_version_before_does_not_know_it() {
        letIn()
        assertEqual(json.loads((root / invitation.FILE).readText())["devices"], dictOf())
    }

    @Test fun test_the_proof_at_home() {
        val one = letIn()["device"]; val at = Pair("192.168.1.20", 8780); val random = secrets.tokenUrlsafe(32)
        assertEqual(len(invitation.prove(one, random, "192.168.1.20:8780", at, "x")["proof"]), 64)
        settings("people" to listOf<Any?>())
        assertRaises<invitation.Refused> {
            invitation.prove(one, random, "192.168.1.20:8780", at, "x")
        }
    }

    @Test fun test_home_does_not_have_these_pages() {
        access.ownDoor = false
        assertNotEqual(ask(home, "GET", "/auth/device").first, 200)
    }
}


@RunWith(OwnTests::class)
class EndsTest : LetInTest() {
    override fun setUp() {
        super.setUp()
        settings("people" to listOf(dictOf(*test_signin.KIM.pairs, "mark" to "kims")))  // as after a first sign-in
    }

    fun person(address: String = "kim@example.com", session: String = "one"): Dict {
        return dictOf("by" to session, "browser" to session, "address" to address, "mark" to "kims")
    }

    @Test fun test_what_is_over_is_thrown_away_when_something_new_is_kept() {
        letin.question(person(session = "one"), "a".repeat(64), "Tablet")
        patch(time, "monotonic", returnValue = time.monotonic() + letin.ASKING + 1) {
            letin.question(person(session = "two"), "a".repeat(64), "Tablet")
        }
        assertEqual(letin._questions.toMutableList(), listOf("two"))
    }

    @Test fun test_a_press_after_the_question_ran_out_or_the_door_was_shut_says_nothing() {
        val later = patcher(time, "monotonic", returnValue = time.monotonic() + letin.ASKING + 1)
        val shut = patcher(signin, "isOn", { false })
        val again = patcher(signin, "opened", { d: Any? -> "another time" })
        for (change in listOf(later, shut, again)) {
            val word = letin.question(person(), "a".repeat(64), "Tablet")
            change.start()
            try {
                assertEqual(letin.answer(person(), word, true), "")
            } finally {
                change.stop()
            }
        }
        assertEqual(len(letin._codes), 0)
    }

    @Test fun test_who_signed_in_for_one_question_is_nobody_for_another() {
        val person = dictOf("address" to "kim@example.com", "mark" to "kims")
        val token = letin.signedInForIt(person, "a".repeat(64))
        assertEqual(letin.who(token, null, "a".repeat(64))["address"], "kim@example.com")
        assertIsNone(letin.who(token, null, "b".repeat(64)))
        assertIsNone(letin.who("", null))
        assertIsNone(letin.who("", dictOf("session" to "s", "address" to "", "mark" to "")))
    }

    @Test fun test_a_list_of_devices_that_cannot_be_read_asks_nothing() {
        begin()
        assertEqual(google(), "/auth/device")
        val (status, _, page) = patch(invitation, "hasMany", sideEffect = OSError()) {
            b.ask("GET", "/auth/device")
        }
        assertEqual(status, 200)
        assertNotIn(b("name=\u0022word\u0022"), page)
        assertEqual(len(letin._questions), 0)
    }

    @Test fun test_only_a_known_why_puts_a_note_on_the_question() {
        begin()
        google()
        for ((why, note) in listOf(Pair("press", true), Pair("stopped", true), Pair("made-up", false), Pair("", false))) {
            val page = b.ask("GET", "/auth/device?why=$why").third
            assertIn(b("name=\u0022word\u0022"), page)
            assertEqual(b("class=\u0022note\u0022") in page, note, why)
        }
    }

    @Test fun test_a_device_must_bring_three_secrets_of_its_own() {
        val a = secrets.tokenUrlsafe(32); val b = secrets.tokenUrlsafe(32)
        for ((code, proof, key) in listOf(Triple(a, a, b), Triple(a, b, b), Triple(a, b, a), Triple("", a, b), Triple(a, null, b), Triple(a, b, "short"))) {
            val e = assertRaises<invitation.Refused> {
                letin.redeem(code, proof, key)
            }
            assertEqual(e.why, "unclear")
        }
    }
}
