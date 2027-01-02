/** An invitation lets a device in at the port for outside, with a key of its own (server/invitation.py). */
package test_invitation

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import testing.*

val CASES = json.loads((Path(__test__).parent.parent / "shared/cases/invitation.json").readText())


class TextTest : TestCase() {
    @Test fun test_what_is_written_is_what_the_cases_say() {
        for (c in CASES["good"]) {
            val written = invitation.text(c["name"] as String, c["secret"] as String, c["home"] as String? ?: "", c["server"] as String? ?: "")
            val before = "wax-player " + written.removePrefix("wax-player://invite/").replace("/", " ")  // versions before 26.26.0
            assertEqual(c["text"], if ("://" in c["text"]) written else before)
            assertTrue(invitation.isSecret(c["secret"]))
            assertTrue(signin.NAME.fullmatch(c["name"] as String))
            if (truthy(c["home"])) {
                val host = (c["home"] as String).removeSuffix(":80")
                assertEqual(invitation.homeAddress(heads(host)), c["home"])
            }
        }
    }

    companion object {
        /** As a device reads it: (name, secret, home, server), "newer" or "none". */
        fun read(text: String): Any? {
            val m = re.fullmatch("wax-player ([1-9][0-9]*) (.+)", text) ?: re.fullmatch("wax-player://invite/([1-9][0-9]*)/(.+)", text)
            if (m == null || len(text) > CASES["longest"]) {
                return "none"
            }
            if (m[1] != "1") {
                return "newer"
            }
            val p = m[2]!!.split(if ("://" in text) "/" else " ")
            if (len(p) != 4 || signin.NAME.fullmatch(p[0]) == null || !invitation.isSecret(p[1])) {
                return "none"
            }
            if (p.cut(2) == listOf("-", "-")) {
                return listOf(p[0], p[1], null, null)
            }
            if (p[2] == "-" || re.fullmatch("(?!-\$)[a-z0-9-]{1,64}", p[3]) == null || invitation.homeAddress(heads(p[2])) != p[2]) {
                return "none"
            }
            return p.toList()
        }

        fun heads(host: String) = email.message.Message().also { it["Host"] = host }
    }

    @Test fun test_the_cases_read_as_a_device_reads_them() {
        for (c in CASES["good"]) {
            assertEqual(read(c["text"] as String), listOf(c["name"], c["secret"], c["home"], c["server"]))
        }
        for (text in CASES["newer"]) {
            assertEqual(read(text as String), "newer")
        }
        for (c in CASES["none"]) {
            assertEqual(read(c["text"] as String), "none", c)
        }
    }

    @Test fun test_what_a_secret_is() {
        for (bad in listOf("A".repeat(42), "A".repeat(44), "A".repeat(42) + "=", "A".repeat(42) + "+", "A".repeat(42) + "B", null, 5, "Ä".repeat(43), "A".repeat(43) + "\n")) {
            assertFalse(invitation.isSecret(bad), bad)
        }
        assertEqual(CASES["at_home"]["names"].sorted(), invitation.AT_HOME.sorted())
    }

    @Test fun test_what_a_device_calls_itself() {
        for ((said, shown) in listOf(
            Pair(" Kitchen\n tablet ", "Kitchen tablet"),
            Pair("a‮gnp.exe⁦", "a gnp.exe"),
            Pair("", "A device"),
            Pair(null, "A device"),
            Pair("\u200b\u0000", "A device"),
            Pair("x".repeat(99), "x".repeat(40)),
        )) {
            assertEqual(invitation.deviceName(said), shown)
        }
    }
}


/** The same rules, on the file of devices alone: no port, no browser. */
class WhoIsWhoTest : TestCase() {
    var now: Double = 0.0

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        invitation.forget()
        addCleanup { invitation.forget() }
        now = time.time()
        for ((obj, name, value) in listOf(
            Triple(config, "DATA_DIR", Path(tmp.name)),
            Triple(signin, "isOn", { true }),
            Triple(signin, "still", { dictOf("profile" to "p") }),
            Triple(signin, "isOnList", { true }),
            Triple(profiles, "exists", { true }),
            Triple(profiles, "public", { listOf(dictOf("id" to "p", "name" to "Pat", "color" to "#000")) }),
            Triple(database, "serverId", { "server" }),
        )) {
            val patch = patcher(obj, name, value)
            patch.start()
            addCleanup { patch.stop() }
        }
    }

    fun device(i: String = "a", vararg more: Pair<String, Any?>): Dict {
        return dictOf("id" to i, "name" to "Phone", "profile" to "p", "made" to 1, "used" to now, "address" to "kim@example.com", "mark" to "m", *more)
    }

    fun waiting(i: String = "w", invitation_: String = "f".repeat(64), vararg more: Pair<String, Any?>): Dict {
        return dictOf("id" to i, "name" to "Player", "profile" to "p", "made" to 1, "ends" to now + 100, "invitation" to invitation_, "opened" to " ", *more)
    }

    fun why(what: () -> Any?): String {
        val e = assertRaises<invitation.Refused> {
            what()
        }
        return e.why
    }

    /** `_save(**{where: {k: d}})` */
    fun save(where: String, k: String, d: Dict) {
        val kept = mapOf(k to d)
        invitation._save(if (where == "devices") kept else null, if (where == "waiting") kept else null, if (where == "signed") kept else null)
    }

    @Test fun test_the_text_says_home_only_with_both_halves() {
        for ((home, server) in listOf(Pair("192.168.1.2:80", ""), Pair("", "abc"))) {
            assertTrue(invitation.text("n", "s", home, server).endsWith("/s/-/-"))
        }
    }

    @Test fun test_one_device_anew_or_gone_leaves_the_others() {
        invitation._save(mapOf("a" to device(), "b" to device("b")), signed = mapOf("a" to device(), "b" to device("b")))
        invitation._note("a", device(more = arrayOf("name" to "New")))
        assertEqual(invitation._devices().values.map { d -> d["name"] }, listOf("New", "Phone"))
        invitation._note("a", null)
        assertEqual(Pair(invitation._devices().keys.toList(), invitation._signed().keys.toList()), Pair(listOf("b"), listOf("b")))
    }

    @Test fun test_one_that_is_removed_or_over_leaves_room_to_wait() {
        val waiting = mapOf("a" to this.waiting(), "b" to this.waiting(more = arrayOf("ends" to 1)))
        invitation._ended.add("a")
        patch(invitation, "MOST_WAITING", 1) { patch(invitation, "_stillFor", returnValue = true) {
            assertFalse(invitation._manyWait(waiting))
            invitation._ended.clear()
            assertTrue(invitation._manyWait(waiting))
        } }
    }

    @Test fun test_why_there_can_be_no_invitation() {
        for ((locked, words) in listOf(Pair(true, "Open to the outside"), Pair(false, signin.PIN_FIRST))) {
            patch(signin, "isOn", returnValue = false) { patch(admins, "locked", returnValue = locked) {
                assertRaisesRegex<signin.SetupError>(re.escape(words)) {
                    invitation.invite("p", email.message.Message())
                }
            } }
        }
    }

    @Test fun test_what_became_of_an_old_invitation_is_told_by_its_own_hash() {
        invitation._over.addAll(listOf(Pair("one", "used"), Pair("two", "old")))
        assertEqual(listOf("one", "two", "three").map { h -> invitation._find(h, mapOf()).first }, listOf("used", "old", "unknown"))
    }

    @Test fun test_an_invitation_taken_at_home_says_why_before_who_asks() {
        val a = secrets.tokenUrlsafe(32); val b = secrets.tokenUrlsafe(32)
        val w = waiting(invitation_ = signin._hash(a), more = arrayOf("ends" to 1))
        invitation._save(waiting = mapOf(signin._hash(b) to w))
        assertEqual(why { invitation.redeem(a, secrets.tokenUrlsafe(32), "x") }, "old")
    }

    @Test fun test_a_key_that_is_in_is_answered_again_only_for_an_invitation_that_is_spent() {
        val secret = secrets.tokenUrlsafe(32); val key = secrets.tokenUrlsafe(32)
        val k = signin._hash(key)
        invitation._save(mapOf(k to device()))
        patch(invitation, "_find", returnValue = Triple("", dictOf(), "")) {
            assertEqual(why { invitation.redeem(secret, key, "x") }, "unclear", "one that is still good wants a new key")
        }
        invitation._over.add(Pair(signin._hash(secret), "used"))
        assertEqual(invitation.redeem(secret, key, "x")["device"], "a", "the same again")
        invitation._save(mapOf(k to device(more = arrayOf("used" to 1))))
        assertEqual(why { invitation.redeem(secret, key, "x") }, "used", "too long not used")
        invitation._save(mapOf(k to device()))
        invitation._ended.add(k)
        assertEqual(why { invitation.redeem(secret, key, "x") }, "used", "removed")
    }

    @Test fun test_a_person_lets_in_only_a_key_that_is_nowhere() {
        for (where in listOf("devices", "waiting", "ended")) {
            invitation.forget()
            val key = secrets.tokenUrlsafe(32)
            val k = signin._hash(key)
            invitation._save(mapOf(), mapOf(), mapOf())
            if (where == "ended") {
                invitation._ended.add(k)
            } else {
                save(where, k, if (where == "devices") device() else waiting())
            }
            assertEqual(why { invitation.letIn("kim@example.com", "m", "Phone", key, "c") }, "unclear", where)
        }
    }

    @Test fun test_only_this_persons_live_devices_count_against_how_many() {
        val signed = mapOf(
            "a" to device(),
            "other" to device(more = arrayOf("address" to "lee@example.com")),
            "before" to device(more = arrayOf("mark" to "old")),
            "out" to device(),
            "idle" to device(more = arrayOf("used" to 1)),
        )
        invitation._save(signed = signed)
        invitation._ended.add("out")
        for ((most, many) in listOf(Pair(1, true), Pair(2, false))) {
            patch(invitation, "MOST_SIGNED", most) {
                assertEqual(invitation.hasMany("kim@example.com", "m"), many, most)
            }
        }
    }

    @Test fun test_a_key_that_is_here_takes_no_invitation_at_home() {
        val given = "a".repeat(64); val k = "b".repeat(64)
        patch(invitation, "_find", returnValue = Triple("", dictOf(), "")) { patch(invitation, "_take") { take ->
            for (where in listOf("devices", "waiting", "signed", "ended")) {
                invitation.forget()
                invitation._save(mapOf(), mapOf(), mapOf())
                if (where == "ended") {
                    invitation._ended.add(k)
                } else {
                    save(where, k, if (where == "waiting") waiting() else device())
                }
                assertEqual(why { invitation.reserve(given, k, "x") }, "unclear", where)
            }
            take.assertNotCalled()
        } }
    }

    @Test fun test_the_same_code_again_is_answered_only_for_the_same_hashes_and_in_time() {
        val given = "a".repeat(64); val k = "b".repeat(64)
        patch(invitation, "_stillFor", returnValue = true) {
            for ((w, ended) in listOf(
                Pair(waiting(invitation_ = "c".repeat(64)), false),
                Pair(waiting(invitation_ = given), true),
                Pair(waiting(invitation_ = given, more = arrayOf("ends" to 1)), false),
            )) {
                invitation.forget()
                invitation._save(waiting = mapOf(k to w))
                if (ended) {
                    invitation._ended.add(k)
                }
                assertEqual(why { invitation.takeTyped("0".repeat(invitation.DIGITS), given, k, "x") }, "unclear", Pair(w, ended))
            }
        }
    }

    @Test fun test_signing_out_writes_when_any_list_had_the_key() {
        for (where in listOf("devices", "waiting", "signed")) {
            invitation.forget()
            invitation._save(mapOf(), mapOf(), mapOf())
            save(where, "k", if (where == "waiting") waiting() else device())
            invitation.leave("k")
            assertNotIn("\"k\"", (config.DATA_DIR / invitation.FILE).readText(), where)
        }
        patch(signin, "_save") { save ->
            invitation.leave("nobody")
            save.assertNotCalled()
        }
    }

    @Test fun test_a_person_who_is_taken_off_the_list_takes_only_their_own() {
        invitation._save(signed = mapOf("a" to device(), "b" to device("b", "address" to "lee@example.com")))
        invitation.leavePerson("nobody@example.com")
        assertEqual(invitation._signed().keys.toList(), listOf("a", "b"))
        invitation.leavePerson(" KIM@example.com ")
        assertEqual(invitation._signed().keys.toList(), listOf("b"))
    }

    @Test fun test_the_mark_of_new_goes_only_when_seen_and_a_persons_profile_only_with_them() {
        invitation._save(mapOf("a" to device("a", "new" to true)), signed = mapOf("s" to device("s", "new" to true)))
        invitation.change("a", name = "Desk")
        assertTrue(invitation._devices()["a"]["new"])
        invitation.change("a", profile = "p")
        invitation.change("s", name = "Car")
        assertEqual(invitation._signed()["s"]["name"], "Car")
        assertRaisesRegex<signin.SetupError>("person") {
            invitation.change("s", profile = "p")
        }
        invitation.change("a", seen = true)
        assertNotIn("new", invitation._devices()["a"])
        assertTrue(invitation._signed()["s"]["new"])
    }

    @Test fun test_a_removed_device_of_a_person_is_not_shown() {
        invitation._save(signed = mapOf("a" to device(), "b" to device("b")))
        invitation._ended.add("a")
        assertEqual(invitation.public()["devices"].map { d -> d["id"] }, listOf("b"))
    }
}


@RunWith(OwnTests::class)  // not those of the place it borrows
open class DeviceTest : test_outside.OutsideTest() {
    lateinit var key: String
    lateinit var isOpen: Mock
    lateinit var said: Any

    override fun setUp() {
        super.setUp()
        invitation.forget()
        signin._ended.clear()  // the browsers here have the same keys in every test
        addCleanup { signin._ended.clear() }
        key = secrets.tokenUrlsafe(32)
        assertTrue(signin.isOn())
        val p = patcher(door, "isOpen", returnValue = true)
        isOpen = p.start()
        addCleanup { p.stop() }
    }

    open fun atHome(path: String, body: Any?, vararg h: Pair<String, Any?>): Pair<Int, Any?> {
        val (status, _, said) = ask(home, "POST", path, json.dumps(body), "Content_Type" to "application/json", *h)
        return Pair(status, json.loads(said))
    }

    open fun invite(profile: String? = null, vararg h: Pair<String, Any?>): String {
        val (status, said) = atHome("/api/outside/invite", dictOf("profile" to (profile ?: sam)), *h)
        assertEqual(status, 200, said)
        this.said = said!!
        return TextTest.read(said["text"] as String)[1] as String
    }

    open fun join(secret: Any?, key: String? = null, device: String = "Kitchen tablet", vararg h: Pair<String, Any?>): Pair<Int, Any?> {
        val body = json.dumps(dictOf("secret" to secret, "key" to (key ?: this.key), "device" to device))
        val (status, headers, answer) = ask(door_, "POST", "/auth/join", body, *dictOf("Content_Type" to "application/json", *h).pairs)
        val said = json.loads(answer) as Dict
        assertEqual(headers["X-Wax-Why"], said["why"])
        assertFalse("Location" in headers)
        assertFalse("Set-Cookie" in headers)
        return Pair(status, said)
    }

    open fun devGet(path: String, key: String? = null, method: String = "GET", body: Any? = null, vararg h: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, ByteArray> {
        val (status, headers, said) = ask(door_, method, path, body, *dictOf("X_Wax_Key" to (key ?: this.key), *h).pairs)
        assertFalse("Location" in headers)
        assertFalse("Set-Cookie" in headers)
        return Triple(status, headers, said)
    }

    // of AtHomeTest, and TypedTest takes them from there: here both find them

    open fun reserve(secret: String, key: String? = null, device: String = "Kitchen tablet", vararg h: Pair<String, Any?>): Pair<Int, Any?> {
        val said = dictOf("invitation" to signin._hash(secret), "key" to signin._hash(key ?: this.key), "device" to device)
        val (status, headers, body) = ask(home, "POST", "/api/outside/reserve", json.dumps(said), "Content_Type" to "application/json", *h)
        val answer = json.loads(body) as Dict
        assertEqual(headers["X-Wax-Why"], answer["why"])
        return Pair(status, answer)
    }

    fun waits(): List<Dict> {
        return invitation.public().list<Dict>("devices").filter { d -> truthy(d["waits"]) }
    }

    fun restart() {
        invitation.forget()
        signin._read.clear()
    }

    @Test fun test_one_device_comes_in_once() {
        val secret = invite(h = arrayOf("Host" to "192.168.1.20:8780"))
        assertEqual(this.said["text"], "wax-player://invite/1/${signin.host()}/$secret/192.168.1.20:8780/${database.serverId()}")
        assertEqual(TextTest.read(this.said["text"] as String)[3], database.serverId())
        assertAlmostEqual(float(this.said["ends"]), time.time() + 900, delta = 5)
        val (status, said) = join(secret)
        assertEqual(Triple(status, said["server"], said["profile"]["id"]), Triple(200, database.serverId(), sam))
        assertNotIn("key", (said as Dict).keys)
        assertEqual(join(secret), Pair(200, said))  // its answer was lost
        assertEqual(join(secret, secrets.tokenUrlsafe(32)).second["why"], "used")
        assertEqual(devGet("/api/albums").first, 200)
        val me = json.loads(devGet("/auth/me").third)
        assertEqual(me, dictOf("address" to "", "profile" to sam, "device" to "Kitchen tablet"))
        assertEqual(json.loads(devGet("/api/status").third)["profile"], sam)
        val kept = (config.DATA_DIR / "devices.json").readText()
        assertNotIn(key, kept)
        assertNotIn(secret, kept)
        assertEqual((config.DATA_DIR / "devices.json").stat().stMode and "777".toInt(8), "600".toInt(8))
        val state = json.loads(ask(home, "GET", "/api/outside").third) as Dict
        assertEqual(state["devices"].map { d -> d["name"] }, listOf("Kitchen tablet"))
        assertEqual(state.dict("invitation")["device"], state.list<Any?>("devices")[0]["id"])
        for (hidden in listOf(secret, key, signin._hash(secret), signin._hash(key))) {
            assertNotIn(hidden, json.dumps(state))
        }
        invitation.forget()  // started again: the invitation is gone, the key stays, and the same request has the same answer
        assertEqual(join(secret), Pair(200, said))
        assertEqual(join(secret, secrets.tokenUrlsafe(32)).second["why"], "unknown")
    }

    @Test fun test_everybody_at_once_and_one_is_in() {
        val secret = invite(); val got = sharedList<Pair<Int, Any?>>()
        val threads = (0 until 12).map { _ -> threading.Thread(target = { got.add(join(secret, secrets.tokenUrlsafe(32))) }) }
        for (t in threads) {
            t.start()
        }
        for (t in threads) {
            t.join()
        }
        assertEqual(got.count { (s, _) -> s == 200 }, 1)
        assertEqual(got.filter { (s, _) -> s != 200 }.map { (_, said) -> said["why"] }.toSet() - setOf("used", "later"), setOf<Any?>())
        assertEqual(len(invitation._devices()), 1)
    }

    @Test fun test_what_ends_an_invitation() {
        var secret = invite()
        invite()
        assertEqual(join(secret).second["why"], "unknown")  // by a new one
        secret = invite()
        atHome("/api/outside/invite", dictOf("take_back" to said["id"]))
        assertEqual(join(secret).second["why"], "unknown")
        secret = invite()
        patch(time, "monotonic", returnValue = time.monotonic() + 901) {
            assertEqual(join(secret).second["why"], "old")
            assertIsNone(invitation.public()["invitation"])
            invite()
        }
        assertEqual(join(secret).second["why"], "old")
        secret = invite()
        assertEqual(atHome("/api/outside/address", dictOf("host" to "other.example.com"))[0], 200)
        assertEqual(join(secret).second["why"], "unknown")
        secret = invite()
        invitation.end()  // as the port does when it closes
        assertEqual(join(secret).second["why"], "unknown")
        secret = invite()
        patch(profiles, "exists", returnValue = false) {
            assertEqual(join(secret).second["why"], "unknown")
        }
        secret = invite()
        atHome("/api/outside/invite", dictOf("take_back" to ""))  // not every one, by mistake
        assertEqual(join(secret).first, 200)
        atHome("/api/outside/invite", dictOf("take_back" to said["id"]))  // it was taken already: the device stays
        assertEqual(devGet("/api/hello").first, 200)
    }

    @Test fun test_who_may_invite() {
        for ((h, want) in listOf(Pair(dictOf("X_Wax_Admin" to "no"), 403), Pair(dictOf("X_Forwarded_For" to "203.0.113.9"), 403))) {
            assertEqual(atHome("/api/outside/invite", dictOf("profile" to sam), *h.pairs)[0], want)
        }
        assertEqual(atHome("/api/outside/invite", dictOf("profile" to "nobody"))[0], 400)
        val secret = invite()
        join(secret)
        for (path in listOf("/api/outside/invite", "/api/outside/device", "/api/outside/switch")) {
            assertEqual(devGet(path, method = "POST", body = "{}", h = arrayOf("Content_Type" to "application/json")).first, 403)
        }
        assertEqual(devGet("/api/outside").first, 403)
        signin.switch(false)
        val (status, said) = atHome("/api/outside/invite", dictOf("profile" to sam))
        assertEqual(Pair(status, "Open to the outside" in said["error"]), Pair(400, true))
    }

    @Test fun test_what_is_no_invitation() {
        val secret = invite()
        val ok = dictOf("secret" to secret, "key" to key)
        val bad = mutableListOf("{", "[]", "\"x\"", "{}", json.dumps(dictOf(*ok.pairs, "key" to "short")), json.dumps(dictOf(*ok.pairs, "key" to secret)), json.dumps(dictOf(*ok.pairs, "secret" to null)), "[".repeat(1500))
        bad.add(json.dumps(dictOf(*ok.pairs, "device" to "x".repeat(2100))))
        for (body in bad) {
            val (status, headers, said) = ask(door_, "POST", "/auth/join", body, "Content_Type" to "application/json")
            assertEqual(Pair(status, headers["X-Wax-Why"]), Pair(400, "unclear"), body.cut(0, 40))
        }
        assertEqual(join(secret, h = arrayOf("Content_Type" to "text/plain")).first, 400)
        assertEqual(ask(door_, "POST", "/auth/join", json.dumps(ok), "Content_Type" to "application/json", "Origin" to "https://evil.example").first, 403)
        assertEqual(ask(door_, "GET", "/auth/join").first, 401)
        assertEqual(ask(home, "POST", "/auth/join", json.dumps(ok), "Content_Type" to "application/json").first, 404)
        assertEqual(join(secret).first, 200)
        val again = invite()
        assertEqual(join(again).second["why"], "unclear")  // the key of a device that is in, for a new invitation
        assertEqual(join(again, secrets.tokenUrlsafe(32)).first, 200)
    }

    @Test fun test_a_stranger_is_told_little() {
        val (status, _, said) = ask(door_, "GET", "/api/hello")
        assertEqual(Pair(status, json.loads(said)), Pair(200, dictOf("app" to "wax-player", "api" to 1)))
        join(invite())
        assertEqual(json.loads(devGet("/api/hello").third)["server"], database.serverId())
    }

    @Test fun test_signed_out_is_the_same_everywhere() {
        join(invite())
        val gone = invitation.public().list<Dict>("devices")[0]["id"]
        assertEqual(atHome("/api/outside/device", dictOf("id" to gone, "remove" to true))[0], 200)
        for (method in listOf("GET", "HEAD")) {
            for (path in listOf("/", "/api/albums", "/api/hello", "/media/1.flac", "/api/files/1", "/art/x.jpg", "/api/events", "/auth/me", "/auth/", "/auth/google")) {
                val (status, headers, _) = devGet(path, method = method)
                assertEqual(Pair(status, headers["X-Wax-Why"]), Pair(401, "signed_out"), "$method $path")
                assertIn("no-", headers["Cache-Control"])
            }
        }
        val (status, _, _) = devGet("/api/albums", h = arrayOf("Cookie" to "${door.SESSION}=sam"))  // a cookie beside a key is not looked at
        assertEqual(status, 401)
        assertEqual(devGet("/api/albums", key = "x").second["X-Wax-Why"], "signed_out")
        assertEqual(ask(door_, "GET", "/api/albums").second["X-Wax-Why"], null)  // no key: nobody is signed out
    }

    @Test fun test_no_key_is_answered_with_another_address() {
        join(invite())
        for (path in listOf("/", "/auth", "/auth/", "/auth/google", "/auth/callback?code=x&state=y", "/api/albums", "/media/1.flac", "/art/none.jpg", "/static/x")) {
            assertNotIn(devGet(path).first, (300 until 304).toList(), path)
        }
    }

    /** Not in Python: beside the answer as it was, why. For any other key the answer is as it was. */
    @Test fun test_why_when_the_profile_of_a_device_is_gone() {
        fun said(key: String): Pair<Int, String> = devGet("/api/albums", key).let { (status, _, said) -> Pair(status, said.decode()) }
        val other = secrets.tokenUrlsafe(32)
        val stranger = said(other)
        assertEqual(stranger, Pair(401, json.dumps(dictOf("error" to "this device is signed out", "why" to "signed_out", "sign_in" to true))))
        val two = profiles.add("Ada")
        assertEqual(join(invite(two)).first, 200)
        assertEqual(said(key).first, 200)
        profiles.remove(two)
        assertEqual(said(key).let { (status, text) -> Pair(status, json.loads(text)) },
            Pair(401, dictOf("error" to "this device is signed out", "why" to "signed_out", "sign_in" to true, "reason" to "invite_again")))
        patch(invitation, "_alive", returnValue = false) {
            assertEqual(said(key), stranger, "its days are over: no more than before")
        }
        // nothing more is done for a key that nobody knows
        patch(invitation, "_asNow") { now -> patch(invitation, "_alive") { alive -> patch(signin, "isOnList") { list ->
            assertEqual(said(other), stranger)
            assertEqual(said("no key"), stranger)
            now.assertNotCalled(); alive.assertNotCalled(); list.assertNotCalled()
        } } }
    }

    @Test fun test_it_is_not_said_when_it_is_not_sure() {
        join(invite())
        val f = config.DATA_DIR / "devices.json"
        val whole = f.readText()

        fun says(status: Any?, why: Any?) {
            val (got, headers, _) = devGet("/api/albums")
            assertEqual(Pair(got, headers["X-Wax-Why"]), Pair(status, why))
        }

        for (broken in listOf("{", "{\"devices\": []}")) {
            f.writeText(broken)
            says(503, "trouble")
        }
        f.writeText(whole)
        val secret = invite()
        f.writeText("{")
        assertEqual(join(secret, secrets.tokenUrlsafe(32)).first, 503)
        f.writeText(whole)
        for ((days, why) in listOf(Pair(-91.0, "trouble"), Pair(89.0, null), Pair(91.0, "trouble"), Pair(97.0, "trouble"), Pair(98.1, "signed_out"))) {
            patch(time, "time", returnValue = time.time() + days * 86400) {
                says(if (why == null) 200 else if (why == "signed_out") 401 else 503, why)
            }
            if (days == 89.0) {  // it was used then: back to the day it came in
                f.writeText(whole)
                invitation._noted.clear()
            }
        }
        says(401, "signed_out")  // and stays so, whatever the clock says
        f.writeText(whole)
        signin._read.clear()
        val e = patch(signin, "isOn", sideEffect = listOf(true, false, false, false)) {
            assertRaises<invitation.Refused> {
                if (invitation.byKey(key).isNotEmpty()) invitation.byKey(key) else invitation.byKey(key)
            }
        }
        assertEqual(e.why, "trouble")
    }

    @Test fun test_a_clock_that_was_wrong_for_a_moment_locks_nobody_out() {
        join(invite())
        for (days in listOf(1, 40, 89, -1, -40)) {
            patch(time, "time", returnValue = time.time() + days * 86400) {
                assertEqual(devGet("/api/albums").first, 200, days)
            }
            assertEqual(devGet("/api/albums").first, 200, days)
            assertAlmostEqual(float(invitation.public().list<Dict>("devices")[0]["used"]), time.time(), delta = 5, msg = "$days: noted anew")
        }
    }

    @Test fun test_it_could_not_be_written_down() {
        val secret = invite()
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(join(secret).second["why"], "trouble")
        }
        assertEqual(join(secret).first, 200)  // it is still good
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(devGet("/auth/out", method = "POST").first, 500)
        }
        assertEqual(devGet("/api/albums").first, 401)
    }

    /** The line is in the file still, so it would be back after a restart: "signed out" is only said when it is so. */
    @Test fun test_a_sign_out_that_could_not_be_written_down_is_asked_for_again() {
        val key = secrets.tokenUrlsafe(32); val other = secrets.tokenUrlsafe(32)
        for (k in listOf(key, other)) {
            join(invite(), k)
        }
        val out = { k: String -> devGet("/auth/out", k, "POST").first }
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(listOf(out(key), out(key)), listOf(500, 500))
        }
        assertEqual(devGet("/api/albums", key).first, 401, "out all the same")
        assertIn(signin._hash(key), invitation._devices().keys)
        assertEqual(listOf(out(key), out(key)), listOf(200, 401))
        invitation._ended.clear()  // as after a restart
        assertEqual(listOf(key, other).map { k -> devGet("/api/albums", k).first }, listOf(401, 200))
    }

    @Test fun test_the_data_folder_is_away() {
        val other = secrets.tokenUrlsafe(32)
        join(invite(), other)
        val secret = invite()
        patch(config, "DATA_DIR", config.DATA_DIR / "away") {
            patch(signin, "isOn", returnValue = true) {
                var e = assertRaises<invitation.Refused> {
                    invitation.byKey(other)
                }
                assertEqual(e.why, "trouble", "not signed out: nobody knows")
                e = assertRaises<invitation.Refused> {
                    invitation.cameWith(signin._hash(secret), signin._hash(other))
                }
                assertEqual(e.why, "trouble")
            }
            assertFalse(config.DATA_DIR.exists(), "and none is made anew")
        }
        assertEqual(devGet("/api/albums", other).first, 200, "all is as it was")
    }

    @Test fun test_it_signs_itself_out() {
        val secret = invite()
        join(secret)
        assertEqual(devGet("/auth/out", method = "POST").first, 200)
        assertEqual(devGet("/api/albums").second["X-Wax-Why"], "signed_out")
        assertEqual(join(secret).second["why"], "used")
    }

    @Test fun test_the_list() {
        val keys = (0 until 3).map { _ -> secrets.tokenUrlsafe(32) }
        for (k in keys) {
            assertEqual(join(invite(), k).first, 200)
        }
        val first = invitation.public().list<Dict>("devices")[0]["id"]
        val (status, state) = atHome("/api/outside/device", dictOf("id" to first, "name" to "Guest‮ room", "profile" to "main"))
        assertEqual(status, 200)
        assertEqual(state["devices"].filter { d -> d["id"] == first }.map { d -> Pair(d["name"], d["profile"]) }, listOf(Pair("Guest room", "main")))
        assertEqual(atHome("/api/outside/device", dictOf("id" to first, "profile" to "nobody"))[0], 400)
        assertEqual(atHome("/api/outside/device", dictOf("id" to "nobody", "name" to "x"))[0], 400)
        assertEqual(out("kim", "GET", "/api/albums")[0], 200)
        atHome("/api/outside/device", dictOf("remove_all" to true))
        assertEqual(keys.map { k -> devGet("/api/hello", key = k).first }, List(3) { 401 })
        assertEqual(out("kim", "GET", "/api/albums")[0], 200)  // who signed in in a browser stays
        patch(invitation, "MOST_DEVICES", 0) {
            assertEqual(atHome("/api/outside/invite", dictOf("profile" to sam))[0], 400)
        }
    }

    @Test fun test_the_button_is_there_once_a_client_was() {
        fun shown(): Any? {
            return json.loads(ask(home, "GET", "/api/outside").third)["client"]
        }

        for (agent in listOf("Mozilla/5.0 (Macintosh)", "curl/8.7.1", "Wget/1.25", "")) {
            ask(home, "GET", "/api/hello", "User_Agent" to agent)
        }
        ask(home, "GET", "/api/hello?check=1", "User_Agent" to "Something/1")
        ask(home, "GET", "/api/hello", "User_Agent" to "Something/1", "X_Forwarded_For" to "8.8.8.8")
        ask(home, "GET", "/api/hello", "User_Agent" to "wax-player", "X_Wax_Relay" to "1")
        ask(door_, "GET", "/api/hello", "User_Agent" to "Something/1")
        assertFalse(shown())
        patch(renderers, "saveSettings", sideEffect = OSError("full")) {
            assertEqual(ask(home, "GET", "/api/hello", "User_Agent" to "Something/1").first, 200)
        }
        assertFalse(shown())
        ask(home, "GET", "/api/hello", "User_Agent" to "wax-player/1")  // whatever it calls itself
        assertTrue(shown())
        patch(renderers, "saveSettings", sideEffect = AssertionError("noted once")) {
            assertEqual(ask(home, "GET", "/api/hello", "User_Agent" to "Something/1").first, 200)
        }
    }

    /** The page's button: browsers and devices, and the invitation there is. One list that cannot be written down keeps nobody of the other in. */
    @Test fun test_remove_all_is_everybody() {
        addCleanup { signin._ended.clear() }
        join(invite())
        val secret = invite()
        patch(invitation, "_save", sideEffect = OSError("full")) {
            assertEqual(atHome("/api/outside/browsers/remove", dictOf("all" to true))[0], 500)
        }
        assertEqual(Pair(devGet("/api/albums").first, out("kim", "GET", "/api/albums")[0]), Pair(401, 401))
        val (status, state) = atHome("/api/outside/browsers/remove", dictOf("all" to true))
        assertEqual(listOf(status, state["browsers"], state["devices"], state["invitation"]), listOf(200, listOf<Any?>(), listOf<Any?>(), null))
        assertEqual(join(secret, secrets.tokenUrlsafe(32)).first, 410)
    }

    open fun idle(): Map<String, Boolean> {
        val (status, _, said) = ask(home, "GET", "/api/outside")
        assertEqual(status, 200)
        val state = json.loads(said) as Dict
        return (state.list<Dict>("browsers") + state.list<Dict>("devices")).associate { x -> x.str("id") to x.flag("idle") }
    }

    /** Devices as if they were used so many days ago. */
    open fun aged(days: Map<String, Double>) {
        val kept = invitation._devices()
        invitation._save(kept.entries.associate { (k, d) -> k to dictOf(*d.pairs, "used" to time.time() - days.get(d.str("id"), 0.0) * 86400) })
    }

    @Test fun test_who_was_not_used_for_thirty_days() {
        val (old, new, long) = (0 until 3).map { _ -> join(invite(), secrets.tokenUrlsafe(32)).second["device"] as String }
        val browsers = signin.public().list<Dict>("browsers").map { b -> b.str("id") }
        assertEqual(idle().values.toMutableSet(), mutableSetOf(false))
        aged(mapOf(old to 30.1, new to 29.9, long to 95.0))
        assertEqual(idle(), mapOf(old to true, new to false, long to true) + browsers.associateWith { false })
        for (ids in listOf(null, "x", listOf(1), dictOf("a" to 1))) {
            assertEqual(atHome("/api/outside/idle/remove", dictOf("ids" to ids))[0], 400, ids)
        }
        val (status, state) = atHome("/api/outside/idle/remove", dictOf("ids" to (listOf(old, new, "nobody") + browsers).toMutableList()))
        assertEqual(Pair(status, state["devices"].map { d -> d["id"] }.toMutableSet()), Pair(200, mutableSetOf(new, long)), "only one that was named, and is idle")
        assertEqual(len(state["browsers"]), len(browsers))
        assertEqual(ask(door_, "POST", "/api/outside/idle/remove", "{}", "Content_Type" to "application/json").first, 401)
    }

    @Test fun test_browsers_too_and_none_while_the_clock_is_behind() {
        val device = join(invite()).second["device"]
        val lines = idle().keys.toList()
        val now = time.time()
        patch(time, "time", returnValue = now - 40 * 86400) {
            assertEqual(idle().values.toMutableSet(), mutableSetOf(false))
            invitation.removeIdle(lines)
        }
        assertEqual(idle().keys.toList(), lines)
        patch(time, "time", returnValue = now + 40 * 86400) {
            assertEqual(idle().values.toMutableSet(), mutableSetOf(true))
            assertGreater(len(signin.public()["browsers"]), 1)
            patch(signin, "_save", sideEffect = OSError("full")) {
                assertEqual(atHome("/api/outside/idle/remove", dictOf("ids" to lines))[0], 500)
            }
            assertEqual(idle(), dictOf(), "one list that cannot be written down keeps nobody of the other in")
        }
        assertNotIn(device, idle().keys)
    }

    @Test fun test_one_that_waits_is_not_idle() {
        invitation.reserve(signin._hash(invite()), signin._hash(key), "Kitchen tablet")
        val kept = invitation._waiting()
        invitation._save(waiting = kept.entries.associate { (k, w) -> k to dictOf(*w.pairs, "made" to time.time() - 40 * 86400, "ends" to time.time() + 86400) })
        val which = invitation.public().list<Dict>("devices").single().str("id")
        assertIs(idle()[which], false)
        invitation.removeIdle(listOf(which))
        assertIn(which, idle().keys)
    }

    @Test fun test_remove_all_with_a_full_disk() {
        addCleanup { signin._ended.clear() }
        join(invite())
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(atHome("/api/outside/browsers/remove", dictOf("all" to true))[0], 500)
        }
        assertEqual(listOf("kim", "sam").map { who -> out(who, "GET", "/api/albums")[0] }, listOf(401, 401))
        assertEqual(devGet("/api/albums").first, 401)
    }

    /** However it closes, and also one that was never open. */
    @Test fun test_the_port_ends_an_invitation() {
        var secret = invite()
        patchMultiple(signin, "isOn" to { false }, "isOver" to { true }) { patch(door, "_server", null) {
            door.follow()
        } }
        assertEqual(join(secret).second["why"], "unknown")
        secret = invite()
        with_(door.DoorServer(Pair("127.0.0.1", 0), door::DoorHandler, bindAndActivate = false)) { pretend ->
            patch(pretend, "shutdown") { patch(door, "_server", pretend as door.DoorServer) {
                door.stop()
            } }
        }
        assertEqual(join(secret).second["why"], "unknown")
        isOpen.returnValue = false  // another program has the port
        val (status, said) = atHome("/api/outside/invite", dictOf("profile" to sam))
        assertEqual(Pair(status, "is not open" in said["error"]), Pair(400, true))
    }

    @Test fun test_there_is_room_for_so_many() {
        patch(invitation, "MOST_DEVICES", 1) {
            val first = invite(); var second: String
            patch(invitation, "_many", returnValue = true) {
                assertEqual(join(first).second["why"], "later")
            }
            assertEqual(join(first).first, 200)
            assertEqual(atHome("/api/outside/invite", dictOf("profile" to sam))[0], 400)
            patch(time, "time", returnValue = time.time() + 100 * 86400) {  // it never came back: there is room
                assertEqual(invitation.public().list<Dict>("devices").map { d -> d["unused"] }, listOf(true))
                second = invite()
                assertEqual(join(second, secrets.tokenUrlsafe(32)).first, 200)
            }
        }
    }

    @Test fun test_few_are_asked_at_once() {
        val secret = invite()
        patch(door._joining, "enter", returnValue = false) {
            assertEqual(join(secret).second["why"], "later")
        }
        assertEqual(join(secret, h = arrayOf("X_Wax_Key" to key)).first, 200)  // its new key sent along is no reason to say that it is signed out
    }

    @Test fun test_a_removed_key_is_worth_nothing_with_a_new_invitation() {
        join(invite())
        atHome("/api/outside/device", dictOf("id" to invitation.public().list<Dict>("devices")[0]["id"], "remove" to true))
        assertEqual(join(invite()).second["why"], "unclear")
    }

    @Test fun test_music_ends_with_another_profile() {
        join(invite())
        val who = invitation.byKey(key)
        assertEqual(door._still(who), who)
        atHome("/api/outside/device", dictOf("id" to who["device"], "profile" to "main"))
        val written = object : IO {
            override fun write(b: ByteArray) = len(b)
        }
        val out = door._WhileSignedIn(written, who)
        patch(door, "LOOK_AGAIN", 0.0) { assertRaises<ConnectionResetError> {
            out._next = 0.0
            out.write(b("x"))
        } }
    }

    @Test fun test_music_ends_when_the_device_is_removed() {
        join(invite())
        val size = 40_000_000  // far more than what is on its way already
        with_(open(config.MUSIC_DIR / "A/01.flac", "r+b")) { f ->
            f.truncate(size.toLong())
        }
        var got = 0
        patch(door, "LOOK_AGAIN", 0.0) { with_(socket.createConnection(door_, timeout = 5)) { s ->
            s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
            s.sendall("GET /media/1.flac HTTP/1.1\r\nHost: x\r\nX-Wax-Key: $key\r\n\r\n".encode())
            got = len(s.recv(1000))
            invitation.removeAll()
            while (true) {
                val part = some(s)
                if (part.isEmpty()) break
                got += len(part)
            }
        } }
        assertLess(got, size)
    }

    companion object {
        fun some(s: socket.socket): ByteArray {
            try {
                return s.recv(65536)
            } catch (e: OSError) {
                return b("")
            }
        }
    }

    @Test fun test_the_key_is_in_no_log_and_worth_nothing_at_home() {
        join(invite())
        patch(builtins, "print") { said ->
            devGet("/api/albums")
            devGet("/nothing/here")
            val (status, _, state) = ask(home, "GET", "/api/status", "X_Wax_Key" to key)
            assertNotIn(key, str(said.mockCalls))
            assertEqual(Pair(status, json.loads(state)["profile"]), Pair(200, "main"))
        }
    }

    @Test fun test_nothing_in_between_keeps_an_answer_for_another() {
        join(invite())
        for (path in listOf("/", "/api/albums")) {
            assertRegex(devGet(path).second["Vary"]!!, "Cookie, X-Wax-Key")
        }
        assertTrue(admins.locked())
        assertIn(
            "no-store", ask(home, "POST", "/api/outside/invite", json.dumps(dictOf("profile" to sam)), "Content_Type" to "application/json").second.getAll("Cache-Control"),
        )
    }

    open fun why(what: () -> Any?): String {
        val e = assertRaises<invitation.Refused> {
            what()
        }
        return e.why
    }

    /** A device that Kim let in, as server/letin.py does it: its key's hash. */
    open fun inWithAPerson(key: String? = null, code: String = "c"): String {
        invitation.letIn(test_outside.KIM, "m", "Phone", key ?: this.key, code)
        return signin._hash(key ?: this.key)
    }

    @Test fun test_a_key_that_is_here_comes_in_no_second_time() {
        val k = inWithAPerson()
        assertEqual(why { invitation.letIn(test_outside.KIM, "m", "Phone", key, "c") }, "unclear")
        assertEqual(join(invite()).second["why"], "unclear", "nor by an invitation")
        assertEqual(invitation._signed().keys.toList(), listOf(k))
        assertEqual(invitation._devices(), dictOf())
        val other = secrets.tokenUrlsafe(32)
        assertEqual(why { invitation.letIn(test_outside.KIM, "another mark", "Phone", other, "c") }, "unknown")
        patch(invitation, "MOST_SIGNED", 1) {
            assertEqual(why { invitation.letIn(test_outside.KIM, "m", "Phone", other, "c") }, "full")
        }
        assertEqual(len(invitation._signed()), 1)
    }

    @Test fun test_the_same_again_is_answered_only_to_who_came_with_that_code() {
        val k = inWithAPerson()
        assertEqual(invitation.cameWith("c", k)["device"], invitation._signed()[k]["id"])
        assertIsNone(invitation.cameWith("another", k))
        assertIsNone(invitation.cameWith("c", "0".repeat(64)))
        patch(time, "time", returnValue = time.time() + 91 * 86400) {
            assertIsNone(invitation.cameWith("c", k))
        }
        patch(signin, "still", returnValue = null) {
            assertIsNone(invitation.cameWith("c", k))
        }
        patch(invitation, "_signed", sideEffect = OSError()) {
            assertEqual(why { invitation.cameWith("c", k) }, "trouble")
        }
        invitation._ended.add(k)
        assertIsNone(invitation.cameWith("c", k))
    }

    @Test fun test_nothing_is_redeemed_while_the_port_is_not_on() {
        val secret = invite()
        patch(signin, "isOn", returnValue = false) {
            assertEqual(why { invitation.redeem(secret, key, "A") }, "trouble")
        }
        assertEqual(invitation._devices(), dictOf())
        assertEqual(join(secret).first, 200)
    }

    @Test fun test_an_old_answer_is_not_given_again_to_a_key_that_ran_out() {
        val secret = invite()
        join(secret)
        patch(time, "time", returnValue = time.time() + 91 * 86400) {
            assertEqual(why { invitation.redeem(secret, key, "A") }, "used")
        }
    }

    @Test fun test_only_whole_entries_of_the_file_count() {
        val good = dictOf("id" to "a", "name" to "A", "profile" to sam, "used" to 1)
        val bad = dictOf("x" to "no object", "y" to dictOf(*good.pairs, "used" to "1"), "z" to dictOf(*good.pairs, "name" to null))
        signin._save(invitation.FILE, dictOf("devices" to dictOf("k" to good, *bad.pairs)))
        assertEqual(invitation._devices(), dictOf("k" to good))
        signin._save(invitation.FILE, dictOf("devices" to mutableListOf<Any?>()))
        assertRaises<signin.Unreadable> {
            invitation._devices()
        }
    }

    @Test fun test_a_key_that_is_removed_while_it_is_late_is_signed_out() {
        val k = signin._hash(key)
        val now = time.time()
        val old = dictOf("id" to "a", "name" to "A", "profile" to sam, "used" to now - 100 * 86400)
        assertTrue(invitation._late(k, old), "not in the file any more")
        invitation._save(mapOf(k to old))
        patch(invitation, "_note", sideEffect = OSError()) {
            assertFalse(invitation._late(k, old), "not sure: it keeps its key")
        }
        assertFalse(invitation._late(k, old))
        val late = invitation._devices()[k]["late"]
        assertAlmostEqual(float(late), now, delta = 5)
        assertFalse(invitation._late(k, dictOf(*old.pairs, "late" to late)), "not for a week")
        assertFalse(invitation._late(k, dictOf(*old.pairs, "late" to late + 10 * 86400)), "a clock that was ahead: the week begins anew")
        assertIn(k, invitation._devices())
        assertFalse(invitation._late(k, dictOf(*old.pairs, "used" to now + 100 * 86400)), "used in the future: the clock is behind")
        assertTrue(invitation._late(k, dictOf(*old.pairs, "late" to late - invitation.LATE - 1)))
        assertEqual(invitation._devices(), dictOf())
    }

    @Test fun test_the_last_use_is_written_now_and_then() {
        join(invite())
        val k = signin._hash(key)
        invitation._noted.clear()
        val later = time.time() + signin.USED_EVERY + 60
        patch(time, "time", returnValue = later) {
            patch(signin, "_save", sideEffect = OSError("full")) {
                invitation.used(k)  // no error for who asked
            }
            patch(invitation, "_note", sideEffect = AssertionError("again at once")) {
                invitation.used(k)
            }
            invitation._noted.clear()
            invitation.used(k)
            assertEqual(invitation._devices()[k]["used"], int(later))
        }
        patch(invitation, "_note", sideEffect = AssertionError("written")) {
            invitation.used("0".repeat(64))
            invitation._noted.clear()
            patch(time, "time", returnValue = later + 1) {
                invitation.used(k)
            }
            invitation._ended.add(k)
            patch(time, "time", returnValue = later + 2 * signin.USED_EVERY) {
                invitation.used(k)
            }
        }
    }

    @Test fun test_a_sign_out_that_cannot_be_written_down_is_said() {
        join(invite())
        var status: Any? = null
        patch(signin, "_save", sideEffect = OSError("full")) {
            status = devGet("/auth/out", method = "POST", body = "{}", h = arrayOf("Content_Type" to "application/json")).first
        }
        assertEqual(status, 500)
        assertEqual(devGet("/api/albums")[0], 401, "out all the same")
    }

    @Test fun test_a_device_that_signs_out_while_nothing_can_be_told_hears_so() {
        var (status, headers, _) = patch(invitation, "giveUp", sideEffect = invitation.Refused("trouble")) {
            devGet("/auth/out", method = "POST", body = "{}", h = arrayOf("Content_Type" to "application/json"))
        }
        assertEqual(Pair(status, headers["X-Wax-Why"]), Pair(503, "trouble"))
        patch(invitation, "giveUp", sideEffect = OSError("full")) {
            status = devGet("/auth/out", method = "POST", body = "{}", h = arrayOf("Content_Type" to "application/json")).first
        }
        assertEqual(status, 500)
    }

    @Test fun test_an_error_of_ours_tells_a_device_trouble_and_leads_it_nowhere() {
        join(invite())
        val (status, headers, _) = patch(invitation, "nameOf", sideEffect = RuntimeError()) {
            devGet("/auth/me")
        }
        assertEqual(Pair(status, headers["X-Wax-Why"]), Pair(503, "trouble"))
    }

    @Test fun test_a_device_that_is_removed_meanwhile_is_not_written_back() {
        join(invite())
        val k = signin._hash(key)
        val there = invitation._devices()
        val later = time.time() + signin.USED_EVERY + 60
        invitation._noted.clear()
        patch(time, "time", returnValue = later) { patch(invitation, "_devices", sideEffect = listOf(there, dictOf())) {
            patch(invitation, "_note", sideEffect = AssertionError("written back")) {
                invitation.used(k)
            }
        } }
    }

    @Test fun test_a_removed_key_cannot_be_let_in_again() {
        invitation._ended.add(signin._hash(key))
        assertEqual(why { invitation.letIn(test_outside.KIM, "m", "Phone", key, "c") }, "unclear")
        assertEqual(invitation._signed(), dictOf())
    }

    @Test fun test_a_name_that_cannot_be_read_is_none() {
        join(invite())
        val k = signin._hash(key)
        assertEqual(invitation.nameOf(dictOf("session" to k)), "Kitchen tablet")
        assertEqual(invitation.nameOf(dictOf("session" to "0".repeat(64))), "")
        patch(invitation, "_devices", sideEffect = OSError()) {
            assertEqual(invitation.nameOf(dictOf("session" to k)), "")
        }
    }

    @Test fun test_only_a_key_that_took_something_can_give_it_up() {
        join(invite())
        patch(invitation, "leave", sideEffect = AssertionError("left")) {
            for (key in listOf("short", "", secrets.tokenUrlsafe(32), this.key)) {  // None is "" here: its type is String
                assertFalse(invitation.giveUp(key), key)
            }
            patch(invitation, "_waiting", sideEffect = OSError()) {
                assertEqual(why { invitation.giveUp(secrets.tokenUrlsafe(32)) }, "trouble")
            }
        }
    }

    @Test fun test_removing_what_is_not_there_writes_nothing() {
        join(invite())
        patch(invitation, "_save", sideEffect = AssertionError("written")) {
            invitation.remove("no such id")
            invitation.leavePerson(null)
            invitation.leavePerson("nobody@example.com")
        }
        assertEqual(len(invitation._devices()), 1)
    }

    @Test fun test_a_change_must_name_a_profile_and_a_device_there_are() {
        val one = join(invite()).second["device"]
        for ((which, profile, said) in listOf(Triple(one, "nobody", "choose a profile"), Triple(one, 5, "choose a profile"), Triple("no such id", sam, "not in the list"))) {
            assertRaisesRegex<signin.SetupError>(said) {
                invitation.change(which, profile = profile)
            }
        }
        invitation.change(one, profile = "main")
        assertEqual(invitation.public()["devices"].map { d -> d["profile"] }, listOf("main"))
        assertRaisesRegex<signin.SetupError>("choose a profile") {
            invitation.invite(5, email.message.Message())
        }
    }

    @Test fun test_the_list_hides_what_a_person_who_left_let_in_and_all_it_cannot_read() {
        inWithAPerson()
        assertEqual(invitation.public()["devices"].map { d -> d["person"] }, listOf(test_outside.KIM))
        patch(signin, "still", returnValue = null) {
            assertEqual(invitation.public()["devices"], listOf<Any?>())
        }
        patch(invitation, "_devices", sideEffect = OSError()) {
            assertEqual(invitation.public()["devices"], listOf<Any?>())
        }
    }

    @Test fun test_nothing_is_idle_while_the_clock_is_behind() {
        val old = dictOf("used" to time.time() - invitation.IDLE - 60); val new = dictOf("used" to time.time() + 3600)
        var lines: MutableList<Dict> = mutableListOf(dictOf(*old.pairs))
        invitation.markIdle(lines)
        assertTrue(lines[0]["idle"])
        lines = mutableListOf(dictOf(*old.pairs), new)
        invitation.markIdle(lines)
        assertEqual(lines.map { x -> x["idle"] }, listOf(false, false))
        for (which in listOf(null, "a", listOf(1))) {
            assertRaises<signin.SetupError> {
                invitation.removeIdle(which)
            }
        }
    }

    @Test fun test_only_what_was_ticked_goes_and_what_cannot_be_written_is_said() {
        join(invite())
        val one = invitation.public().list<Any?>("devices")[0]["id"]
        patch(time, "time", returnValue = time.time() + invitation.IDLE + 60) {
            patch(signin, "removeBrowser") { out ->
                invitation.removeIdle(listOf<Any?>())
                out.assertNotCalled()
            }
            assertEqual(len(invitation._devices()), 1)
            val ticked = mutableListOf(one, signin.public().list<Any?>("browsers")[0]["id"])
            patch(signin, "removeBrowser") { out -> patch(invitation, "leave", sideEffect = OSError("full")) {
                assertRaises<OSError> {
                    invitation.removeIdle(ticked)
                }
                out.assertCalledOnceWith(ticked[1])
            } }
        }
    }
}


/** A device takes its invitation at home, and comes in with it outside, later. */
@RunWith(OwnTests::class)
class AtHomeTest : DeviceTest() {
    @Test fun test_it_could_not_be_written_down_at_home() {
        val secret = invite()
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(reserve(secret)[1]["why"], "trouble")
        }
        assertEqual(waits(), listOf<Any?>())
        assertEqual(reserve(secret)[0], 200, "it is still good")
    }

    @Test fun test_taken_at_home_and_in_outside() {
        for (c in CASES["hash"]["cases"]) {
            assertEqual(signin._hash(c["of"] as String), c["is"])
        }
        val secret = invite()
        val (status, said) = reserve(secret)
        assertEqual(Triple(status, (said as Dict).keys, said["profile"]["name"]), Triple(200, mutableSetOf("ends", "profile"), "Sam the second"))
        assertAlmostEqual(float(said["ends"]), time.time() + 30 * 86400, delta = 5)
        val d = waits().single()
        assertEqual(Triple(d["name"], d["profile"], d["waits"]), Triple("Kitchen tablet", sam, said["ends"]))
        assertEqual(invitation.public().dict("invitation")["device"], d["id"], "the window sees it")
        val kept = (config.DATA_DIR / "devices.json").readText()
        assertFalse(secret in kept || key in kept)
        assertEqual(devGet("/api/albums").second["X-Wax-Why"], "trouble", "it opens nothing yet, and keeps its key")
        assertEqual(reserve(secret), Pair(200, said), "the answer got lost")
        val other = secrets.tokenUrlsafe(32)
        assertEqual(reserve(secret, other)[1]["why"], "used")
        assertEqual(join(secret, other).second["why"], "used")
        atHome("/api/outside/invite", dictOf("take_back" to this.said["id"]))  // the window closes
        restart()
        assertEqual(reserve(secret), Pair(200, said))
        assertEqual(join(secret, other).second["why"], "used")
        atHome("/api/outside/device", dictOf("id" to d["id"], "name" to "Hall", "profile" to "main"))  // an admin has another idea
        val (status_, came) = join(secret, device = "Something else")
        assertEqual(Triple(status_, came["profile"]["id"], came["device"]), Triple(200, "main", d["id"]))
        assertEqual(devGet("/api/albums").first, 200)
        assertEqual(invitation.public().list<Dict>("devices").map { x -> Pair(x["name"], x["waits"]) }, listOf(Pair("Hall", 0)))
        assertEqual(join(secret), Pair(200, came), "the answer got lost")
        assertEqual(reserve(secret)[0], 410)
        assertEqual(join(secret, other).first, 410)
    }

    @Test fun test_only_at_home_and_only_with_an_invitation() {
        val secret = invite()
        assertEqual(ask(home, "POST", "/api/outside/reserve", "{}", "Content_Type" to "application/json", "X_Forwarded_For" to "8.8.8.8").first, 403)
        for (h in listOf(dictOf(), dictOf("X_Wax_Key" to this.key), dictOf("Cookie" to "${door.SESSION}=kim"))) {
            assertIn(ask(door_, "POST", "/api/outside/reserve", "{}", "Content_Type" to "application/json", *h.pairs).first, listOf(401, 403))
        }
        val good = Pair(signin._hash(secret), signin._hash(this.key))
        for ((given, key) in listOf(
            Pair(secret, good.second),
            Pair(good.first, this.key),
            Pair(good.first.upper(), good.second),
            Pair(good.first, null),
            Pair(listOf(good.first), good.second),
            Pair(good.first, good.first),
            Pair(good.first + "\n", good.second),
        )) {
            val (status, said) = atHome("/api/outside/reserve", dictOf("invitation" to given, "key" to key))
            assertEqual(Pair(status, said["why"]), Pair(400, "unclear"), Pair(given, key))
        }
        assertEqual(reserve(secrets.tokenUrlsafe(32))[1]["why"], "unknown")
        assertEqual(waits(), listOf<Any?>())
        assertEqual(join(secret).first, 200)
        assertEqual(reserve(secret, secrets.tokenUrlsafe(32))[1]["why"], "used")
        val second = invite()
        assertEqual(reserve(second)[1]["why"], "unclear", "a key is made new for each invitation")
        patch(time, "monotonic", returnValue = time.monotonic() + 901) {
            assertEqual(reserve(second, secrets.tokenUrlsafe(32))[1]["why"], "old")
        }
    }

    fun out(key: String? = null, method: String = "POST"): Pair<Int, Any?> {
        val (status, headers, said) = devGet("/auth/out", key, method, "{}", "Content_Type" to "application/json")
        return Pair(status, (json.loads(said) as Dict).get("ok", headers["X-Wax-Why"]))
    }

    /** Invited twice at home: the first line goes by itself. */
    @Test fun test_it_signs_out_before_it_was_in() {
        val first = secrets.tokenUrlsafe(32); val second = secrets.tokenUrlsafe(32)
        val old = invite()
        reserve(old, first)
        val new = invite()
        reserve(new, second)
        assertEqual(len(waits()), 2)
        for ((method, path) in listOf(Pair("GET", "/auth/out"), Pair("GET", "/auth/me"), Pair("POST", "/auth/device"), Pair("GET", "/api/albums"), Pair("POST", "/api/like"))) {
            assertEqual(devGet(path, first, method, if (method == "POST") "{}" else null).first, 503, Pair(method, path))
        }
        assertEqual(len(waits()), 2, "nothing else takes it away")
        assertEqual(out(first), Pair(200, true))
        assertEqual(listOf(out(first), out(first)), List(2) { Pair(401, "signed_out") }, "it is gone")
        assertEqual(out(secrets.tokenUrlsafe(32)), Pair(401, "signed_out"))
        assertEqual(Pair(join(old, first).second["why"], join(old, secrets.tokenUrlsafe(32)).second["why"]), Pair("unknown", "unknown"))
        restart()
        assertEqual(join(old, first).second["why"], "unknown")
        assertEqual(join(new, second).first, 200, "the other one stays")
        assertEqual(invitation.public().list<Dict>("devices").map { d -> d["waits"] }, listOf(0))
        assertFalse(invitation.giveUp(second), "one that is in goes the usual way")
        assertEqual(devGet("/api/albums", second).first, 200)
    }

    @Test fun test_it_signs_out_with_its_invitation_open() {
        val secret = invite()
        reserve(secret)
        assertEqual(out(), Pair(200, true))
        assertIsNone(invitation.public()["invitation"])
        assertEqual(reserve(secret, secrets.tokenUrlsafe(32))[1]["why"], "unknown", "it is nobody else's")
    }

    @Test fun test_it_signs_out_after_its_days() {
        reserve(invite())
        patch(time, "time", returnValue = time.time() + 31 * 86400) {
            assertEqual(devGet("/api/albums").first, 503)
            assertEqual(out(), Pair(200, true))
        }
        assertEqual(waits(), listOf<Any?>())
    }

    @Test fun test_its_sign_out_could_not_be_written_down() {
        reserve(invite())
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(listOf(out(), out()), List(2) { Pair(500, null) }, "it is not told that it is gone")
        }
        assertEqual(out(), Pair(200, true))
        restart()
        assertEqual(waits(), listOf<Any?>())
        assertEqual(out(), Pair(401, "signed_out"))
        val again = secrets.tokenUrlsafe(32)
        reserve(invite(), again)
        patch(invitation, "_signed", sideEffect = OSError("away")) {
            assertEqual(out(again), Pair(503, "trouble"))
        }
        assertEqual(len(waits()), 1)
    }

    @Test fun test_its_sign_out_and_nobody_hears_the_answer() {
        reserve(invite())
        val said = mutableListOf<Any?>()

        fun gone(handler: Any?, body: Any?, status: Int, tagged: Any?, headers: Any?): Any? {
            said.add(status)
            throw BrokenPipeError()
        }

        patch(door.DoorHandler::class, "sendJson", ::gone) { suppress<Exception> {
            out()
        } }
        assertEqual(Pair(said, waits()), Pair(listOf(200), listOf<Any?>()), "it is gone, and one answer is enough")
    }

    /** By the time its sign-out is looked at it is in already: that one stays, and asks again. */
    @Test fun test_it_comes_in_while_it_signs_out() {
        val secret = invite()
        reserve(secret)
        val real = original(invitation, "giveUp")

        fun later(key: Any?): Any? {
            assertEqual(join(secret).first, 200)
            return real(key)
        }

        patch(invitation, "giveUp", ::later) {
            assertEqual(out(), Pair(503, "trouble"))
        }
        assertEqual(devGet("/api/albums").first, 200)
        assertEqual(out(), Pair(200, true))
    }

    @Test fun test_it_signs_out_while_the_port_closes() {
        reserve(invite())
        patch(signin, "isOn", returnValue = false) {
            assertFalse(invitation.giveUp(key))
        }
        assertEqual(len(waits()), 1)
    }

    @Test fun test_what_ends_it() {
        fun ends(why: String = "unknown", how: () -> Unit) {
            key = secrets.tokenUrlsafe(32)
            signin.switch(true)
            door.follow()
            val secret = invite()
            assertEqual(reserve(secret)[0], 200)
            atHome("/api/outside/invite", dictOf("take_back" to said["id"]))  // the window closes
            how()
            assertEqual(json.loads((config.DATA_DIR / "devices.json").readText())["waiting"], dictOf())
            signin.switch(true)
            assertEqual(join(secret).second["why"], why)
            restart()
            assertEqual(join(secret).second["why"], why)
            assertEqual(reserve(secret)[1]["why"], why)
            assertEqual(waits(), listOf<Any?>())
            assertEqual(devGet("/api/albums").second["X-Wax-Why"], if (why == "unknown") "signed_out" else "trouble")
        }

        ends { atHome("/api/outside/device", dictOf("id" to waits()[0]["id"], "remove" to true)) }
        ends { atHome("/api/outside/browsers/remove", dictOf("all" to true)) }
        ends { atHome("/api/outside/switch", dictOf("on" to false)) }

        fun anotherNameAndBack() {
            val name = signin.host()
            for (n in listOf("other.example.com", name)) {
                assertEqual(atHome("/api/outside/address", dictOf("host" to n))[0], 200)
            }
        }

        ends(how = ::anotherNameAndBack)
        val secret = invite()
        key = secrets.tokenUrlsafe(32)
        reserve(secret)
        patch(profiles, "exists", returnValue = false) {
            assertEqual(join(secret).second["why"], "unknown")
            assertEqual(waits(), listOf<Any?>())
        }
        patch(time, "time", returnValue = time.time() + 31 * 86400) {
            assertEqual(Triple(join(secret).second["why"], reserve(secret)[1]["why"], waits()), Triple("old", "old", listOf<Any?>()))
        }
        assertEqual(join(secret).first, 200, "the clock was wrong for a moment")
    }

    @Test fun test_it_is_not_ended_when_the_files_cannot_be_read() {
        var secret = invite()
        reserve(secret)
        var f: Path
        for (name in listOf("google-signin.json", "devices.json")) {
            f = config.DATA_DIR / name
            val whole = f.readText()
            f.writeText("{")
            signin._read.clear()
            invitation.tidy()
            assertEqual(reserve(secret)[1]["why"], "trouble")
            f.writeText(whole)
            signin._read.clear()
        }
        f = config.DATA_DIR / "google-signin.json"
        f.rename(f.withSuffix(".away"))
        invitation.tidy()
        f.withSuffix(".away").rename(f)
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(join(secret).second["why"], "trouble")
        }
        assertEqual(join(secret).first, 200)
        secret = invite(); key = secrets.tokenUrlsafe(32)
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(reserve(secret)[1]["why"], "trouble")
        }
        assertEqual(reserve(secret)[0], 200, "it is still good")
    }

    /** Its key goes from one list to the other, and it asks at that very moment. */
    @Test fun test_nobody_is_signed_out_while_it_comes_in() {
        val secret = invite()
        reserve(secret)
        val kept = original(invitation, "_kept"); val said = sharedList<Any?>()

        lateinit var asking: threading.Thread
        val between = threading.Event(); val go = threading.Event()
        fun slow(what: Any?, dated: Any?, more: Any?): Any? {
            val found = kept(what, dated, more)
            if (threading.currentThread() === asking) {
                between.set()
                go.wait(5)
            }
            return found
        }

        fun ask() {
            try {
                said.add(invitation.byKey(key)["profile"])
            } catch (e: invitation.Refused) {
                said.add(e.why)
            }
        }

        asking = threading.Thread(target = { ask() })
        patch(invitation, "_kept", ::slow) {
            asking.start()
            assertTrue(between.wait(5))
            assertEqual(join(secret).first, 200)
            go.set()
            asking.join(5)
        }
        assertIn(said[0], listOf(sam, "trouble"))
    }

    @Test fun test_a_clock_that_was_wrong_at_a_start_ends_nothing() {
        val secret = invite()
        reserve(secret)
        for (days in listOf(60, -60)) {
            patch(time, "time", returnValue = time.time() + days * 86400) {
                door.follow()
                assertNotEqual(devGet("/api/albums").second["X-Wax-Why"], "signed_out")
            }
            restart()
        }
        assertEqual(join(secret).first, 200)
    }

    @Test fun test_what_was_ended_stays_so_when_it_could_not_be_written_down() {
        join(invite())  // another device, which goes on
        val other = key
        val saved = original(signin, "_save")

        fun full(name: Any?, d: Any?) {
            if (name == "devices.json") {
                throw OSError("full")
            }
            saved(name, d)
        }

        val name = signin.host()
        for (end in listOf(
            listOf(Pair("device", null)),
            listOf(Pair("address", dictOf("host" to "other.example.com")), Pair("address", dictOf("host" to name))),
            listOf(Pair("switch", dictOf("on" to false)), Pair("switch", dictOf("on" to true))),
        )) {
            for (how in listOf("full", "unreadable")) {
                val secret = invite(); key = secrets.tokenUrlsafe(32)
                reserve(secret)
                val f = config.DATA_DIR / "devices.json"
                val whole = f.readText()
                if (how == "unreadable" && end[0].second != null) {
                    f.writeText("{")
                    signin._read.clear()
                }
                patch(signin, "_save", ::full) {
                    for ((what, body) in end) {
                        atHome("/api/outside/$what", body or { dictOf("id" to waits()[0]["id"], "remove" to true) })
                    }
                }
                if (how == "unreadable" && end[0].second != null) {
                    f.writeText(whole)
                    signin._read.clear()
                }
                assertEqual(join(secret).second["why"], "unknown", Pair(end, how))
                if (end[0].second != null) {
                    restart()
                    assertEqual(join(secret).second["why"], "unknown", Triple(end, how, "never written down"))
                    assertEqual(devGet("/api/albums").second["X-Wax-Why"], "signed_out")
                }
                invitation.change(invitation.public().list<Dict>("devices").filter { d -> !truthy(d["waits"]) }.map { d -> d["id"] }.first(), name = "Hall")  // it can be written again
                restart()
                assertEqual(join(secret).second["why"], "unknown", Triple(end, how, "after a restart"))
                assertEqual(devGet("/api/albums", key = other).first, 200)
            }
        }
    }

    /** The name that is there already, saved again, and "on" while it is on. */
    @Test fun test_the_same_again_ends_nothing() {
        for ((what, body) in listOf(Pair("address", dictOf("host" to signin.host())), Pair("address", dictOf("host" to "https://${signin.host().upper()}")), Pair("switch", dictOf("on" to true)))) {
            val secret = invite(); key = secrets.tokenUrlsafe(32)
            reserve(secret)
            assertEqual(atHome("/api/outside/$what", body)[0], 200)
            restart()
            assertEqual(join(secret).first, 200, Pair(what, body))
        }
    }

    @Test fun test_settings_that_are_away_for_a_moment_end_nothing() {
        val secret = invite()
        reserve(secret)
        val waits = invitation._waiting().values.first()
        val f = config.DATA_DIR / "google-signin.json"
        f.rename(f.withSuffix(".away"))
        assertRaises<OSError> {
            invitation._stillFor(waits)
        }
        f.withSuffix(".away").rename(f)
        assertEqual(join(secret).first, 200)
    }

    @Test fun test_another_device_changes_nothing_for_who_waits() {
        val secret = invite()
        reserve(secret)
        val other = secrets.tokenUrlsafe(32)
        assertEqual(join(invite(), other).first, 200)
        patch(time, "time", returnValue = time.time() + 86400) {
            assertEqual(devGet("/api/albums", key = other).first, 200)  // its last use is written down
        }
        assertEqual(join(secret).first, 200)
    }

    @Test fun test_so_many_wait() {
        var secret = ""
        patch(invitation, "MOST_WAITING", 1) {
            val first = invite()
            reserve(first)
            val (status, said) = atHome("/api/outside/invite", dictOf("profile" to sam))
            assertEqual(Pair(status, "remove one first" in said["error"]), Pair(400, true), "no code that nobody can take")
            var key = ""
            patch(invitation, "_manyWait", returnValue = false) {
                secret = invite(); key = secrets.tokenUrlsafe(32)
            }
            assertEqual(reserve(secret, key)[1]["why"], "later")
            patch(time, "time", returnValue = time.time() + 31 * 86400) {
                assertEqual(reserve(secret, key)[0], 200, "who is too late takes no room")
            }
        }
        invitation.removeAll()
        secret = invite()
        patch(invitation, "MOST_DEVICES", 0) {
            assertEqual(reserve(secret, secrets.tokenUrlsafe(32))[1]["why"], "later")
        }
    }

    @Test fun test_only_two_hashes_that_differ_are_taken() {
        invite()
        val a = "a".repeat(64); val b = "b".repeat(64)
        for ((given, k) in listOf(Pair(a, a), Pair(a, "b".repeat(63)), Pair("A".repeat(64), b), Pair(null, b), Pair(a, 5))) {
            val e = assertRaises<invitation.Refused> {
                invitation.reserve(given, k, "Hall")
            }
            assertEqual(e.why, "unclear")
        }
        assertEqual(invitation._waiting(), dictOf())
    }

    @Test fun test_a_key_that_is_here_takes_no_other_invitation() {
        join(invite())
        assertEqual(reserve(invite())[1]["why"], "unclear")
        assertEqual(invitation._waiting(), dictOf())
    }

    @Test fun test_a_removed_key_takes_no_invitation_and_a_late_one_is_not_answered_again() {
        val gone = secrets.tokenUrlsafe(32)
        invitation._ended.add(signin._hash(gone))
        assertEqual(reserve(invite(), gone)[1]["why"], "unclear")
        val secret = invite()
        assertEqual(reserve(secret)[0], 200)
        patch(time, "time", returnValue = time.time() + 31 * 86400) {
            assertEqual(reserve(secret)[1]["why"], "old")
        }
    }

    @Test fun test_what_took_it_at_home_goes_from_the_file_when_it_can_never_come_in() {
        val changes = listOf(
            patcher(signin, "isOn", returnValue = false),
            patcher(signin, "opened", returnValue = "another"),
            patcher(profiles, "exists", returnValue = false),
        )
        for (change in changes) {
            assertEqual(reserve(invite(), secrets.tokenUrlsafe(32))[0], 200)
            invitation.tidy()
            assertEqual(len(invitation._waiting()), 1, "it can still come")
            change.start()
            try {
                invitation.tidy()
            } finally {
                change.stop()
            }
            assertEqual(invitation._waiting(), dictOf())
        }
        val f = config.DATA_DIR / "google-signin.json"
        f.unlink()
        patch(invitation, "_waiting", sideEffect = AssertionError("looked")) {
            invitation.tidy()
        }
    }
}


/** As a device works it out. */
fun proof(key: String, random: Any?, at: Any?, server: Any?): String {
    val mac = { k: ByteArray, text: String -> hmac.new(k, text.encode()) { hashlib.sha256(it) } }
    return mac(mac(key.encode(), "wax-player home 1").digest(), "wax-player prove 1\n${s(random)}\n${s(at)}\n${s(server)}").hexdigest()
}


/** A device without a camera: a person types 8 digits (invitation.take_typed). Everything else is as when it scanned the code at home. */
class TypedTest : DeviceTest() {
    lateinit var own: String

    fun typed(code: Any? = null, of: Dict) = typed(code, of.strOrNull("secret"), of.strOrNull("key"))

    fun typed(code: Any? = null, secret: String? = null, key: String? = null, device: String = "Kitchen player", vararg h: Pair<String, Any?>): Pair<Int, Any?> {
        var said = dictOf("code" to (if (code == null) this.said["code"] else code), "device" to device)
        said = said or dictOf("invitation" to signin._hash(secret ?: own), "key" to signin._hash(key ?: this.key))
        val (status, headers, body) = ask(home, "POST", "/api/outside/reserve", json.dumps(said), "Content_Type" to "application/json", *h)
        val answer = json.loads(body) as Dict
        assertEqual(headers["X-Wax-Why"], answer["why"])
        return Pair(status, answer)
    }

    override fun setUp() {
        super.setUp()
        own = secrets.tokenUrlsafe(32)
    }

    fun wrong(): String {
        return f((int(said["code"]) + 1).mod(100_000_000), "08")
    }

    fun new(): Dict {
        return dictOf("secret" to secrets.tokenUrlsafe(32), "key" to secrets.tokenUrlsafe(32))
    }

    @Test fun test_typed_at_home_and_in_outside() {
        val square = invite()
        assertRegex(this.said["code"] as String, """\A[0-9]{8}\Z""")
        assertNotIn(this.said["code"], this.said["text"])
        val (status, said) = typed()
        assertEqual(listOf(status, said["host"], said["server"], said["profile"]["id"]), listOf(200, signin.host(), database.serverId(), sam))
        assertEqual(waits().map { d -> d["name"] }, listOf("Kitchen player"))
        val shown = invitation.public()
        assertEqual(shown.dict("invitation")["device"], waits()[0]["id"], "the page sees who came in")
        assertEqual(typed(), Pair(200, said), "the answer got lost")
        assertEqual(typed(of = new())[1]["why"], "used", "only who has the code is told that")
        assertEqual(typed(wrong(), new())[1]["why"], "not_open")
        assertEqual(Pair(join(square, new().str("key")).second["why"], reserve(square, new().str("key"))[1]["why"]), Pair("used", "used"))
        assertEqual(devGet("/api/albums").first, 503, "not before it was in outside")
        restart()
        assertEqual(typed(), Pair(200, said))
        assertEqual(join(own).first, 200)
        assertEqual(devGet("/api/albums").first, 200)
        assertEqual(typed()[1]["why"], "unclear", "its hashes are known by now")
    }

    @Test fun test_five_wrong_ones_from_whomever() {
        val square = invite()
        for (left in listOf(4, 3, 2, 1)) {
            val (status, said) = typed(wrong(), new())
            assertEqual(Triple(status, said["why"], said["left"]), Triple(403, "wrong_code", left))
            assertFalse(invitation.public().dict("invitation")["code_over"])
        }
        assertEqual(typed(wrong(), new())[1]["why"], "code_over")
        assertTrue(invitation.public().dict("invitation")["code_over"])
        for (code in listOf(null, wrong())) {
            val (status, said) = typed(code)
            assertEqual(Triple(status, said["why"], "left" in said), Triple(410, "code_over", false), "the right one too")
        }
        assertEqual(waits(), listOf<Any?>())
        assertEqual(reserve(square)[0], 200, "the square code is still good")
        invite()
        assertEqual(typed(of = new())[0], 200, "a new invitation, five new tries")
    }

    /** What each of them is told, all sent in the same moment. */
    fun atOnce(codes: List<Any?>, mine: List<List<String>>): List<Any?> {
        val start = threading.Barrier(len(codes)); val got = sharedList<Any?>()

        fun one(code: Any?, hashes: List<String>) {
            start.wait()
            try {
                got.add(Pair("in", invitation.takeTyped(code, hashes[0], hashes[1], "x")["ends"]))
            } catch (e: invitation.Refused) {
                got.add(Pair(e.why, (e.more as Dict).get("left", 0)))
            }
        }

        val threads = codes.zip(mine).map { (code, hashes) -> threading.Thread(target = { one(code, hashes) }) }
        for (t in threads) {
            t.start()
        }
        for (t in threads) {
            t.join()
        }
        return got.toList().sortedWith { a, b -> compare(b, a) }
    }

    @Test fun test_all_at_once_have_five_tries() {
        invite()
        val mine = (0 until 20).map { _ -> new().values.map { v -> signin._hash(v as String) } }
        assertEqual(atOnce(List(20) { wrong() }, mine), listOf(4, 3, 2, 1).map { n -> Pair("wrong_code", n) } + List(16) { Pair("code_over", 0) })
        invite()
        assertEqual(atOnce(List(20) { wrong() }, List(20) { mine[0] }), List(20) { Pair("wrong_code", 4) }, "one request, sent again and again")
        assertEqual(len(invitation._open["wrong"]), 1)
        invite()
        val got = atOnce(List(20) { said["code"] }, mine)
        assertEqual(got.map { g -> g[0] }, List(19) { "used" } + listOf("in"), "one comes in")
    }

    @Test fun test_a_wrong_one_sent_again_is_no_try() {
        invite()
        val wrong = this.wrong()
        assertEqual((0 until 3).map { _ -> typed(wrong)[1]["left"] }, listOf(4, 4, 4))
        val other = f((int(wrong) + 1).mod(100_000_000), "08")
        assertEqual(typed(other)[1]["left"], 3, "another code by the same device")
        assertEqual(typed(wrong, key = new().str("key"))[1]["left"], 2)
        assertEqual(typed(wrong)[1]["left"], 2, "as it stands now")
        assertNotIn(wrong, json.dumps(invitation.public()))
        for (_ in 0 until 2) {
            typed(wrong, new())
        }
        assertEqual(typed(wrong)[1]["why"], "code_over")
        val first = said["id"]
        invite()
        assertNotEqual(first, said["id"])
        assertEqual(typed(this.wrong())[1]["left"], 4, "a new invitation begins with none")
        invitation.end()
        assertEqual(typed(this.wrong())[1]["why"], "not_open")
    }

    @Test fun test_after_five_the_square_code_comes_in_outside() {
        val square = invite()
        for (_ in 0 until 5) {
            typed(wrong(), new())
        }
        assertEqual(join(square).first, 200)
        assertEqual(typed(of = new())[1]["why"], "used")
    }

    @Test fun test_known_hashes_are_told_nothing_of_the_code() {
        val used = invite()
        assertEqual(join(used, key).first, 200)
        val square = invite()
        for (known in listOf(dictOf("key" to key), dictOf("secret" to key), dictOf("secret" to used), dictOf("secret" to square))) {
            for (code in listOf(null, wrong())) {
                assertEqual(typed(code, of = dictOf(*new().pairs, *known.pairs))[1]["why"], "unclear", known)
            }
        }
        assertEqual(invitation._open["wrong"], listOf<Any?>())
    }

    @Test fun test_only_both_of_its_secrets_come_in() {
        invite()
        assertEqual(typed()[0], 200)
        assertNotEqual(join(own, new().str("key")).first, 200)
        assertNotEqual(join(new().str("secret"), key).first, 200)
        assertEqual(join(own, key).first, 200)
    }

    @Test fun test_what_is_no_try() {
        val square = invite()
        val hashes = dictOf("invitation" to signin._hash(own), "key" to signin._hash(key))
        for (bad in listOf("", "1234567", "123456789", "1234-567", "٤".repeat(8), 12345678, null, listOf("12345678"), dictOf())) {
            val (status, said) = atHome("/api/outside/reserve", dictOf("code" to bad, *hashes.pairs))
            assertEqual(Pair(status, said["why"]), Pair(400, "unclear"), bad)
        }
        for (other in listOf(dictOf("secret" to square), dictOf("key" to square), dictOf("secret" to key, "key" to key))) {
            assertEqual(typed(of = dictOf(*new().pairs, *other.pairs))[1]["why"], "unclear", other)
        }
        patch(signin, "_save", sideEffect = OSError("full")) {
            assertEqual(typed()[1]["why"], "trouble")
        }
        patch(invitation, "MOST_WAITING", 0) {
            assertEqual(typed()[1]["why"], "later")
        }
        assertEqual(invitation._open["wrong"], listOf<Any?>())
        val code = this.said["code"]
        assertEqual(typed(" ${s(code.cut(0, 4))}  ${s(code.cut(4))} ")[0], 200, "as somebody writes it")
        invite()
        assertEqual(typed(secret = own, key = new().str("key"))[1]["why"], "unclear", "each secret once")
        assertEqual(typed(secret = new().str("secret"), key = key)[1]["why"], "unclear", "each key once")
    }

    @Test fun test_zeros_in_front_count() {
        patch(secrets, "randbelow", returnValue = 42) {
            invite()
        }
        assertEqual(said["code"], "00000042")
        assertEqual(typed("42")[1]["why"], "unclear")
        assertEqual(typed("00000042")[0], 200)
    }

    @Test fun test_what_ends_the_typed_code() {
        assertEqual(typed("12345678")[1]["why"], "not_open")
        invite()
        patch(time, "monotonic", returnValue = time.monotonic() + 901) {
            assertEqual(Pair(typed()[1]["why"], typed(wrong())[1]["why"]), Pair("old", "not_open"))
        }
        val first = said["code"]
        invite()
        assertEqual(typed(first)[1]["why"], "wrong_code", "another is open: this one is forgotten")
        assertEqual(atHome("/api/outside/invite", dictOf("take_back" to said["id"]))[0], 200)
        assertEqual(typed()[1]["why"], "not_open")
        assertEqual(join(invite(), new().str("key")).first, 200)
        assertEqual(typed()[1]["why"], "used", "by the square code")
        invite()
        restart()
        assertEqual(typed()[1]["why"], "not_open")
        invite()
        patch(profiles, "exists", returnValue = false) {
            assertEqual(typed()[1]["why"], "unknown")
        }
        patch(signin, "isOn", returnValue = false) {
            assertEqual(typed()[1]["why"], "trouble")
        }
        assertEqual(typed()[0], 200)
        invitation.remove(waits()[0]["id"])
        assertEqual(typed(of = new())[1]["why"], "used")
        assertEqual(typed()[1]["why"], "unclear", "a removed key is worth nothing")
        assertEqual(join(own).first, 410)
    }

    @Test fun test_the_typed_code_is_for_home_only() {
        invite()
        val body = json.dumps(dictOf("code" to said["code"], "invitation" to signin._hash(own), "key" to signin._hash(key)))
        val go = dictOf("Content_Type" to "application/json")
        for (h in listOf(dictOf(), dictOf("X_Wax_Key" to key), dictOf("Cookie" to "${door.SESSION}=kim"))) {
            assertIn(ask(door_, "POST", "/api/outside/reserve", body, *go.pairs, *h.pairs).first, Pair(401, 403))
        }
        for (h in listOf(dictOf("X_Forwarded_For" to "8.8.8.8"), dictOf("Cf_Ray" to "1", "Cf_Connecting_Ip" to "8.8.8.8"), dictOf("Host" to signin.host()))) {
            assertIn(ask(home, "POST", "/api/outside/reserve", body, *dictOf(*go.pairs, *h.pairs).pairs).first, Pair(403, 421), h)
        }
        // a page of another site: a browser sends only plain text for it unasked, and for JSON it asks first and is told of nothing that is allowed
        assertEqual(ask(home, "POST", "/api/outside/reserve", body, "Content_Type" to "text/plain", "Origin" to "https://elsewhere.example").first, 415)
        val asked = dictOf("Origin" to "https://elsewhere.example", "Access_Control_Request_Method" to "POST", "Access_Control_Request_Headers" to "content-type")
        val (status, headers, _) = ask(home, "OPTIONS", "/api/outside/reserve", null, *asked.pairs)
        assertGreaterEqual(status, 400)
        assertFalse(headers.keys().filter { h -> h.lower().startsWith("access-control") })
        assertEqual(Pair(waits(), invitation._open["wrong"]), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_it_is_told_once() {
        val (status, headers, said) = ask(home, "POST", "/api/outside/invite", json.dumps(dictOf("profile" to sam)), "Content_Type" to "application/json")
        val code = json.loads(said)["code"] as String
        assertIn("no-store", headers.getAll("Cache-Control"))
        val log = patch(builtins, "print") { log ->
            this.said = dictOf("code" to code)
            typed(wrong(), new())
            assertEqual(typed()[0], 200)
            log
        }
        var everywhere = json.dumps(invitation.public()) + ask(home, "GET", "/api/outside").third.decode() + str(log.mockCalls)
        everywhere += config.DATA_DIR.rglob("*.json").map { p -> p.readText(errors = "replace") }.joinToString("")
        assertNotIn(code, everywhere)
    }

    @Test fun test_the_cases_of_a_typed_code() {
        val t = CASES["typed"]
        for (c in t["reads"]) {
            class Interrupted : Exception()
            patch(signin, "isOn", sideEffect = Interrupted()) {  // it was read: what `_taking` asks first, which stands in the function itself and cannot be replaced
                val take = { invitation.takeTyped(c["text"], "a".repeat(64), "b".repeat(64), "x") }
                if (truthy(c["code"])) assertRaises<Interrupted> { take() } else assertRaises<invitation.Refused> { take() }
            }
        }
        val r = t["request"]
        assertEqual(r["is"], dictOf("code" to r["code"], "invitation" to signin._hash(r["secret"] as String), "key" to signin._hash(r["key"] as String), "device" to r["device"]))
        patch(secrets, "randbelow", returnValue = int(r["code"])) {
            invite()
        }
        val (status, said) = atHome("/api/outside/reserve", r["is"])
        assertEqual(Pair(status, (said as Dict).keys), Pair(200, mutableSetOf("ends", "profile", "host", "server")))
        assertEqual(join(r["secret"], r["key"] as String).first, 200)
        for (name in t["host"]["good"]) {
            assertTrue(signin.NAME.fullmatch(name as String))
        }
        for (name in t["host"]["bad"]) {
            assertFalse(signin.NAME.fullmatch(name as String), name)
        }
        val ours = t["answers"]["cases"].filter { c -> truthy((c as Dict)["why"]) }
        assertEqual(ours.map { c -> c["why"] }.toMutableSet(), mutableSetOf("wrong_code", "code_over", "old", "used", "not_open", "unknown", "unclear", "later", "trouble"))
        for (c in ours) {
            assertEqual(c["status"], invitation.WHY[c["why"]][0])
            assertEqual("left" in (c as Dict), c["why"] == "wrong_code")
        }
    }
}


/** A device that came in outside asks at home whether this is its server. */
@RunWith(OwnTests::class)
class ProofTest : DeviceTest() {
    lateinit var random: String
    lateinit var device: String

    val AT = "192.168.1.20:8780"

    override fun setUp() {
        super.setUp()
        random = secrets.tokenUrlsafe(32)
        device = join(invite()).second["device"] as String
    }

    /** The proof, or why not. */
    fun askFor(vararg other: Pair<String, Any?>, own: Any? = Pair("192.168.1.20", 8780), who: String = "192.168.1.30"): String {
        val said = dictOf("device" to device, "random" to random, "at" to AT, *other)
        try {
            return invitation.prove(said["device"], said["random"], said["at"], own, who).str("proof")
        } catch (e: invitation.Refused) {
            return e.why
        }
    }

    @Test fun test_the_cases() {
        for (c in CASES["proof"]["cases"]) {
            assertEqual(Pair(invitation.shared(c["key"] as String), proof(c["key"] as String, c["random"], c["at"], c["server"])), Pair(c["shared"], c["proof"]))
            val d = dictOf("id" to "case", "name" to "A", "profile" to sam, "made" to 0, "used" to int(time.time()), "shared" to c["shared"])
            invitation._save(mapOf(signin._hash(c["key"] as String) to d))
            val (ip, _, port) = (c["at"] as String).partition(":")
            patch(database, "serverId", returnValue = c["server"]) {
                assertEqual(askFor("device" to "case", "random" to c["random"], "at" to c["at"], own = Pair(ip, int(port))), c["proof"])
            }
        }
    }

    @Test fun test_the_right_server_proves_it() {
        assertEqual(askFor(), proof(key, random, AT, database.serverId()))
        val kept = (config.DATA_DIR / "devices.json").readText()
        assertNotIn(key, kept)
        assertNotIn(invitation.shared(key), json.dumps(invitation.public()))
    }

    @Test fun test_no_proof_and_never_why() {
        for (wrong in listOf(
            dictOf("at" to "192.168.1.21:8780"), dictOf("at" to "192.168.1.20:80"), dictOf("at" to "192.168.1.20"), dictOf("at" to "nas.local:8780"), dictOf("at" to AT + "\n"), dictOf("at" to null),
            dictOf("own" to Pair("192.168.1.21", 8780)), dictOf("own" to Pair("172.17.0.2", 8780)), dictOf("own" to Pair("127.0.0.1", 8780)), dictOf("own" to Pair("8.8.8.8", 80), "at" to "8.8.8.8:80"),
            dictOf("own" to Pair("127.0.0.1", 8780), "at" to "127.0.0.1:8780"), dictOf("device" to "0".repeat(16)), dictOf("device" to null), dictOf("device" to mutableListOf("a")), dictOf("random" to "short"),
            dictOf("random" to null),
        )) {
            invitation._asked.clear()
            assertEqual(if ("own" in wrong) askFor(*wrong.pairs, own = wrong["own"]) else askFor(*wrong.pairs), "no_proof", wrong)
        }
        invitation._asked.clear()
        for (what in listOf(
            patcher(invitation, "_kept", sideEffect = OSError("no")),
            patcher(database, "serverId", sideEffect = sqlite3.OperationalError("no")),
        )) {
            what.start()
            try {
                assertEqual(askFor(), "no_proof")
            } finally {
                what.stop()
            }
        }
        assertNotEqual(askFor(), "no_proof")
        patch(invitation, "_save", sideEffect = OSError("no")) { assertRaises<OSError> {
            invitation.remove(device)
        } }
        assertEqual(askFor(), "no_proof", "removed, also when that could not be written down")
        atHome("/api/outside/device", dictOf("id" to device, "remove" to true))
        assertEqual(askFor(), "no_proof")
    }

    /** Else its person was asked each time whether this is their home. It lets nobody in: outside it stays out. */
    @Test fun test_one_whose_profile_is_gone_knows_its_server_all_the_same() {
        val right = proof(key, random, AT, database.serverId())
        patch(profiles, "exists", returnValue = false) {
            assertEqual(askFor(), right)
            assertNotEqual(devGet("/api/albums").first, 200)
        }
        invitation.remove(device)
        assertEqual(askFor(), "no_proof")
    }

    @Test fun test_one_that_never_leaves_home() {
        val right = proof(key, random, AT, database.serverId())
        patch(signin, "isOn", returnValue = false) {
            assertEqual(askFor(), right, "the port for outside is closed")
            patch(admins, "locked", returnValue = false) {
                assertEqual(askFor(), "no_proof", "without a PIN nobody can see it in the list, or remove it")
            }
        }
        val kept = (config.DATA_DIR / "devices.json").readText()
        patch(time, "time", returnValue = time.time() + 91 * 86400) {
            assertEqual(askFor(), right)
            assertEqual((config.DATA_DIR / "devices.json").readText(), kept, "it is no use of the key")
            assertEqual(invitation.public().list<Dict>("devices").map { d -> Pair(d["id"], d["unused"]) }, listOf(Pair(device, true)))
            assertEqual(devGet("/api/albums").second["X-Wax-Why"], "trouble", "it does not get in; and the clock may be wrong")
            assertEqual(askFor(), right)
        }
        val there = (config.DATA_DIR / "devices.json").readText()
        patch(time, "time", returnValue = time.time() + 99 * 86400) {
            assertEqual(devGet("/api/albums").second["X-Wax-Why"], "signed_out")
            assertEqual(Pair(askFor(), invitation.public().list<Dict>("devices")), Pair("no_proof", listOf<Any?>()), "gone for good")
            (config.DATA_DIR / "devices.json").writeText(there)
            assertEqual(askFor(), right)
            atHome("/api/outside/device", dictOf("id" to device, "remove" to true))
            assertEqual(Pair(askFor(), invitation.public().list<Dict>("devices")), Pair("no_proof", listOf<Any?>()))
        }
    }

    @Test fun test_whoever_gets_a_proof_is_listed_when_a_file_is_away() {
        val secret = invite(); val key = secrets.tokenUrlsafe(32)
        atHome("/api/outside/reserve", dictOf("invitation" to signin._hash(secret), "key" to signin._hash(key), "device" to "Hall"))
        val listed = invitation.public().list<Dict>("devices").map { d -> d["id"] }.toMutableSet()
        assertEqual(len(listed), 2)
        val right = askFor(); val there = config.DATA_DIR / "google-signin.json"
        for (broken in listOf("{", null)) {
            if (broken != null) there.writeText(broken) else there.unlink()
            assertEqual(Pair(askFor(), invitation.public().list<Dict>("devices").map { d -> d["id"] }.toMutableSet()), Pair(right, listed), broken)
        }
        patch(invitation, "_waiting", sideEffect = OSError("no")) {
            assertEqual(invitation.public().list<Dict>("devices").map { d -> d["id"] }, listOf(device))
        }
        for (one in listed) {
            assertEqual(atHome("/api/outside/device", dictOf("id" to one, "remove" to true))[0], 200)
        }
        assertEqual(Pair(askFor(), invitation.public().list<Dict>("devices")), Pair("no_proof", listOf<Any?>()))
    }

    @Test fun test_who_took_it_at_home_and_was_never_outside() {
        val secret = invite(); val key = secrets.tokenUrlsafe(32)
        val said = dictOf("invitation" to signin._hash(secret), "key" to signin._hash(key), "device" to "Hall")
        assertEqual(atHome("/api/outside/reserve", said)[0], 200)
        val waits = invitation.public().list<Dict>("devices").filter { d -> truthy(d["waits"]) }.map { d -> d["id"] }.single()
        assertEqual(askFor("device" to waits), "no_proof")
        assertEqual(join(secret, key).first, 200)
        assertEqual(askFor("device" to waits), proof(key, random, AT, database.serverId()))
    }

    @Test fun test_one_that_came_in_with_a_version_before() {
        val k = signin._hash(key)
        for (broken in listOf(dictOf(), dictOf("shared" to null), dictOf("shared" to "f".repeat(63)), dictOf("shared" to "f".repeat(64)))) {
            invitation._noted.clear()
            invitation._save(mapOf(k to dictOf(*invitation._devices()[k]!!.filter { (x, _) -> x != "shared" }.pairs, *broken.pairs)))
            assertNotEqual(askFor(), proof(key, random, AT, database.serverId()))
            assertEqual(devGet("/api/albums").first, 200)  // from outside, with its key
            assertEqual(askFor(), proof(key, random, AT, database.serverId()))
        }
        patch(invitation, "_save") { saved ->
            invitation._noted.clear()
            assertEqual(devGet("/api/albums").first, 200)
            saved.assertNotCalled()  // once is enough
        }
    }

    @Test fun test_so_many_questions() {
        assertEqual((0 until 11).map { _ -> askFor() }.count { it == "later" }, 1)
        assertNotEqual(askFor(who = "192.168.1.31"), "later", "another one is not kept waiting")
        patch(time, "monotonic", returnValue = time.monotonic() + 61) {
            assertNotEqual(askFor(), "later")
            assertEqual(len(invitation._asked), 1, "who asked long ago is forgotten")
        }
        invitation._asked.clear()
        val start = time.monotonic(); val got = mutableListOf<Any?>()
        for (after in listOf(0, 0, 0, 0, 0, 50, 50, 50, 50, 50, 55, 61, 61, 61, 61, 61, 61)) {
            patch(time, "monotonic", returnValue = start + after) {
                got.add(askFor() != "later")
            }
        }
        assertEqual(got, List(10) { true } + listOf(false) + List(5) { true } + listOf(false), "ten in any minute")
    }

    @Test fun test_over_the_wire() {
        val at = "${home.first}:${home.second}"
        val said = dictOf("device" to device, "random" to random, "at" to at)
        assertEqual(atHome("/api/outside/prove", said)[1]["why"], "no_proof", "this machine itself is no address of a home")
        patch(invitation, "homeAddress", { h: email.message.Message -> h["Host"] }) {
            assertEqual(atHome("/api/outside/prove", said), Pair(200, dictOf("proof" to proof(key, random, at, database.serverId()))))
            val other = dictOf(*said.pairs, "at" to "192.168.1.20:8780")  // what a request says of itself counts for nothing
            assertEqual(atHome("/api/outside/prove", other, "Host" to "192.168.1.20:8780")[0], 404)
            assertEqual(atHome("/api/outside/prove", said, "X_Forwarded_For" to "203.0.113.9")[0], 403)
            val (status, _, answer) = ask(door_, "POST", "/api/outside/prove", json.dumps(said), "Content_Type" to "application/json", "X_Wax_Key" to key)
            assertNotEqual(status, 200, answer)
        }
        assertIn("proves", json.loads(ask(home, "GET", "/api/hello").third)["can"])
    }
}
