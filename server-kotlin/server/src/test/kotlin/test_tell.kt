/** Not in Python. That there is a new episode, told to a client that is not open (server/tell.kt, server/seal.kt). The relay, the addresses and the podcasts are invented. */
package test_tell

import base.*
import org.junit.Test
import server.*
import test_podcastfeed.item
import test_podcasts.FEED
import testing.*

val CASES = json.loads((Path(__test__).parent.parent / "kotlin/shared/cases/episode-news.json").readText(encoding = "utf-8")) as Dict
val RFC = json.loads((Path(__test__).parent.parent / "kotlin/shared/cases/rfc8439.json").readText(encoding = "utf-8")) as Dict
val KEY = "A".repeat(42) + "E"
val SHARED = "ab".repeat(32)


class SealTest : TestCase() {
    fun x(d: Dict, name: String): ByteArray = bytes.fromhex(d.str(name))

    @Test fun test_the_values_of_the_standard() {
        for (v in RFC.list<Dict>("block")) {
            assertEqual(hex_(seal._block(x(v, "key"), v.int("count"), x(v, "nonce"))).substring(0, v.str("out").length), v["out"])
        }
        for (v in RFC.list<Dict>("chacha20")) {
            assertEqual(hex_(seal.chacha20(x(v, "key"), v.int("count"), x(v, "nonce"), x(v, "text"))), v["out"])
        }
        for (v in RFC.list<Dict>("poly1305")) {
            assertEqual(hex_(seal.poly1305(x(v, "key"), x(v, "text"))), v["out"])
        }
        for (v in RFC.list<Dict>("lock")) {
            assertEqual(hex_(seal.lock(x(v, "key"), x(v, "nonce"), x(v, "text"), x(v, "bound"))), v["out"])
        }
    }

    @Test fun test_the_cases_that_a_client_opens() {
        for (case in CASES.list<Dict>("seal")) {
            subTest("name" to case["name"]) {
                val said = json.loads(case.str("text")) as Dict
                val text = seal.message(said.str("server"), said.long("at"), said.int("count"), said.list<Dict>("news"))
                assertEqual(text.size, seal.SIZE)
                assertEqual(text.decode().rstrip(" "), case["text"])
                val nonce = x(case, "nonce")
                assertEqual(seal.letters(nonce, seal.lock(x(case, "key"), nonce, text, seal.BOUND)), case["sealed"])
            }
        }
        for (case in CASES.list<Dict>("key_of")) {
            assertEqual(hex_(seal.keyOf(case.str("shared"), case.str("server"), case.str("to"))), case["key"])
        }
    }

    @Test fun test_always_as_long_and_never_the_same_twice() {
        val key = ByteArray(32) { 7 }
        val sealed = listOf("", "x", "\ud83c\udfb5".repeat(300), "\ud83c half").map { title ->
            seal.seal(key, seal.message("s".repeat(32), 1_767_200_000, 1, listOf(dictOf("podcast" to 1, "episode" to 2, "title" to title))))
        }
        assertEqual(sealed.map { t -> t.length }, listOf(1404, 1404, 1404, 1404))
        assertEqual((1..20).map { seal.seal(key, ByteArray(seal.SIZE)) }.toSet().size, 20)
    }

    @Test fun test_what_does_not_fit_is_cut_and_without_an_end_it_is_an_error() {
        val news = (1..5).map { n -> dictOf("podcast" to 1, "episode" to n, "title" to "\u00e9".repeat(500)) }
        val said = json.loads(seal.message("s".repeat(32), 1, 5, news).decode()) as Dict
        assertEqual(said.list<Dict>("news").size, 3)
        assertEqual(said["count"], 5)
        assertTrue(said.list<Dict>("news").all { n -> n.str("title").length <= seal.LONGEST })
        assertRaises<ValueError> { seal.message("s".repeat(2000), 1, 1, news) }
        assertRaises<ValueError> { seal.message("s".repeat(2000), 1, 0, listOf()) }
        assertRaises<ValueError> { seal.lock(ByteArray(31), ByteArray(12), b(""), b("")) }
        assertRaises<ValueError> { seal.lock(ByteArray(32), ByteArray(11), b(""), b("")) }
    }

    fun hex_(x: ByteArray): String = x.joinToString("") { n -> ((n.toInt() and 0xFF) + 0x100).toString(16).substring(1) }
}


/** With a relay that says what a test has it say. */
open class Telling : test_podcasts.Podcasts() {
    val sent: MutableList<Dict> = sharedList()
    @Volatile var answer = 200
    val podcast: Long get() = database.query("SELECT id FROM u.podcasts")[0].long("id")

    override fun setUp() {
        super.setUp()
        tell._told.clear()
        for (p in listOf(
            patcher(podcasts, "isOn", returnValue = true),
            patcher(config, "METADATA_ONLINE", true),
            patcher(tell, "RELAY", "relay.example"),
            patcher(tell, "EVERY", 0.0),
            patcher(tell, "_look", true),
            patcher(tell, "_came", false),
            patcher(tell, "_until", 0.0),
            patcher(tell, "_failed", 0),
            patcher(outward, "post", ::post),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun post(address: String, data: ByteArray, kind: outward.Kind): Int {
        assertEqual(address, "https://relay.example/1/tell")
        sent.add(json.loads(data.decode()) as Dict)
        if (answer == 0) {
            throw outward.Refused("nothing")
        }
        return answer
    }

    fun newest(): Long = podcasts.number(database.query("SELECT MAX(id) AS n FROM u.podcast_episodes")[0].long("n"))

    fun say(vararg more: Pair<String, Any?>): Dict {
        return tell.say(dictOf("to" to "first-address", "way" to "a", "key" to KEY, "podcasts" to listOf(dictOf("id" to podcast, "after" to newest())), *more))
    }

    /** A feed with so many episodes is read, and its round is over. */
    fun comes(many: Int) {
        web[FEED] = test_podcastfeed.feed((many downTo 1).joinToString("") { n -> plain(n) })
        podcasts.refresh(podcast)
        tell.roundOver()
        tell.step()
    }

    fun run(sql: String, vararg args: Any?) {
        database.lock().hold {
            database.conn().execute(sql, *args)
            database.conn().commit()
        }
    }

    /** An episode without a date, as those of [item] are of long ago. */
    fun plain(n: Int): String = re.sub("<pubDate>.*?</pubDate>", "", item(n))

    fun refusedWith(status: Int, block: () -> Unit) {
        assertEqual(assertRaises<podcasts.PodcastError> { block() }.status, status)
    }
}


class TellTest : Telling() {
    @Test fun test_one_message_for_all_that_is_new_and_none_twice() {
        follow(plain(1))
        assertEqual(say(), dictOf("ok" to true, "podcasts" to listOf(podcast)))
        tell.step()
        assertEqual(sent, listOf<Dict>(), "nothing came")
        comes(3)
        assertEqual(sent.size, 1, "two episodes, one message")
        assertEqual(sent[0].keys.toList(), listOf("way", "to", "sealed"))
        assertEqual(sent[0].str("sealed").length, 1404)
        assertEqual(tell._newFor(tell._entries()[0]).size, 2)
        comes(3)
        assertEqual(sent.size, 1)
        comes(4)
        assertEqual(sent.size, 2)
        assertEqual(tell._newFor(tell._entries()[0]).size, 3, "all since the client was last open")
        say()
        assertEqual(tell._newFor(tell._entries()[0]).size, 0)
    }

    @Test fun test_what_is_played_gone_old_or_only_back_is_not_new() {
        follow(plain(1))
        say()
        comes(3)
        val rows = database.query("SELECT id FROM u.podcast_episodes ORDER BY id").map { r -> r.long("id") }
        val entry = tell._entries()[0]
        podcasts.mark(podcasts.number(rows.last()), true)
        assertEqual(tell._newFor(entry).size, 1)
        run("UPDATE u.podcast_episodes SET published = 1000 WHERE id = ?", rows[1])
        assertEqual(tell._newFor(entry).size, 0)
        run("DELETE FROM u.podcast_places /* every profile */")
        run("UPDATE u.podcast_episodes SET published = 0, title = 'The same'")
        assertEqual(tell._newFor(entry).size, 0, "the same title and date as one that was there")
        run("UPDATE u.podcast_episodes SET title = 'Title ' || id")
        assertEqual(tell._newFor(entry).size, 2)
        run("UPDATE u.podcast_episodes SET gone = 5")
        assertEqual(tell._newFor(entry).size, 0)
    }

    @Test fun test_when_the_relay_does_not_answer_all_rest_and_it_is_told_later() {
        follow(plain(1))
        say(); say("to" to "second-address")
        for (no in listOf(0, 429, 500, 503, 302)) {
            answer = no
            sent.clear(); tell._failed = 0; tell._until = 0.0
            if (no == 0) comes(2) else tell.step()
            assertEqual(sent.size, 1, "the second is not asked for after the first was refused")
            tell.step()
            assertEqual(sent.size, 1, "they rest")
            val rests = tell._rests()!!
            assertTrue(rests > 55 && rests < 80, rests)
        }
        answer = 200
        tell._until = 0.0
        tell.step()
        assertEqual(sent.map { m -> m["to"] }.takeLast(2), listOf("first-address", "second-address"))
        assertIsNone(tell._rests(), "no clock runs")
    }

    @Test fun test_after_a_day_it_waits_for_the_next_episode() {
        follow(plain(1))
        say()
        answer = 503
        comes(2)
        tell._note(tell._entries()[0]) { e -> e.with("owes" to time.time() - tell.TRIES - 1) }
        tell._until = 0.0
        tell.step()
        assertEqual(Pair(sent.size, tell._rests()), Pair(1, null))
        answer = 200
        comes(3)
        assertEqual(sent.size, 2)
        assertEqual(tell._newFor(tell._entries()[0]).size, 2, "and it tells of both")
    }

    @Test fun test_what_the_relay_does_not_understand_and_where_nobody_is() {
        follow(plain(1))
        say()
        answer = 400
        comes(2)
        assertEqual(Pair(tell._entries().size, tell._rests()), Pair(1, null))
        answer = 410
        comes(3)
        assertEqual(tell._entries(), listOf<Dict>())
    }

    @Test fun test_what_a_client_may_say() {
        follow(plain(1))
        for ((more, status) in listOf<Pair<Pair<String, Any?>, Int>>(
            Pair("to" to "", 400), Pair("to" to "a b", 400), Pair("to" to "a".repeat(401), 400), Pair("to" to 5, 400), Pair("to" to "https://x", 400), Pair("was" to "/", 400),
            Pair("way" to "A", 400), Pair("way" to null, 400), Pair("key" to "short", 400), Pair("key" to null, 400), Pair("device" to "x", 400),
            Pair("podcasts" to null, 400), Pair("podcasts" to listOf(1), 400), Pair("podcasts" to listOf(dictOf("id" to "1", "after" to 0)), 400),
            Pair("podcasts" to listOf(dictOf("id" to 1)), 400), Pair("podcasts" to listOf(dictOf("id" to 1, "after" to -1)), 400),
            Pair("podcasts" to (1..51).map { n -> dictOf("id" to n, "after" to 0) }, 409),
        )) {
            subTest("more" to s(more)) { refusedWith(status) { say(more) } }
        }
        assertEqual(tell._entries(), listOf<Dict>())
        assertEqual(say("podcasts" to listOf(dictOf("id" to 999, "after" to 0))), dictOf("ok" to true, "podcasts" to listOf<Any?>()), "not followed")
    }

    @Test fun test_it_is_the_same_entry_until_it_ends() {
        follow(plain(1))
        say(); say()
        assertEqual(tell._entries().size, 1)
        val on = tell._entries()[0].dict("podcasts").dict(s(podcast))["on"]
        say("to" to "new-address", "was" to "first-address")
        assertEqual(tell._entries().map { e -> e["to"] }, listOf("new-address"))
        assertEqual(tell._entries()[0].dict("podcasts").dict(s(podcast))["on"], on)
        assertEqual(tell.public(), dictOf("devices" to 1))
        profiles.use(sam) {
            assertEqual(tell.public(), dictOf("devices" to 0))
            tell.end()
        }
        assertEqual(tell._entries().size, 1)
        say("to" to "new-address", "podcasts" to listOf<Any?>())
        assertEqual(tell._entries(), listOf<Dict>())
        say()
        assertEqual(tell.end(), dictOf("devices" to 0))
    }

    @Test fun test_it_is_written_only_when_something_changed() {
        follow(plain(1))
        say()
        val written = {
            time.sleep(0.02)
            (root / tell.FILE).stat().stMtimeNs
        }
        val before = written()
        say()
        tell._look = true
        tell.step()
        assertEqual(written(), before)
        tell._note(tell._entries()[0]) { e -> e.with("seen" to time.time() - 2 * tell.DAY) }
        val changed = written()
        say()
        assertNotEqual(written(), changed, "that it was here: once a day")
    }

    @Test fun test_only_so_many() {
        follow(plain(1))
        patch(tell, "OF_ONE", 2) {
            say("to" to "a"); say("to" to "b")
            refusedWith(409) { say("to" to "c") }
            say("to" to "b")
        }
        patch(tell, "MOST", 2) {
            refusedWith(409) { say("to" to "c") }
        }
    }

    fun device(vararg more: Pair<String, Any?>) {
        val now = time.time()
        invitation._save(mapOf("k" to dictOf("id" to "phone", "name" to "Phone", "profile" to "main", "made" to now, "used" to now, "shared" to SHARED, *more)))
    }

    @Test fun test_a_device_with_an_invitation_sends_no_key_and_speaks_for_itself_outside() {
        follow(plain(1))
        device()
        val mine = arrayOf("key" to null, "device" to "phone")
        val body = { more: Dict -> dictOf("to" to "first-address", "way" to "a", "device" to "phone", "podcasts" to listOf(dictOf("id" to podcast, "after" to newest())), *more.pairs) }
        say(*mine)
        assertNotIn(SHARED, (root / tell.FILE).readText())
        comes(2)
        assertEqual(sent.size, 1)
        refusedWith(403) { tell.say(body(dictOf("key" to KEY, "device" to null)), "phone") }
        refusedWith(403) { tell.say(body(dictOf()), "another") }
        say("to" to "somebody-elses")
        tell.say(body(dictOf("to" to "somebody-elses", "podcasts" to listOf<Any?>())), "phone")
        assertEqual(tell._entries().map { e -> e["to"] }.toSet(), setOf("first-address", "somebody-elses"), "only its own")
        tell.say(body(dictOf("podcasts" to listOf<Any?>())), "phone")
        assertEqual(tell._entries().map { e -> e["to"] }, listOf("somebody-elses"))
        say(*mine)
        invitation.remove("phone")
        comes(3)
        assertEqual(tell._entries().map { e -> e["to"] }, listOf("somebody-elses"), "a device that was removed is told nothing")
    }

    @Test fun test_an_entry_ends_with_what_it_was_for() {
        follow(plain(1))
        fun ends(before: () -> Unit): Boolean {
            say()
            before()
            tell._look = true
            tell.step()
            return tell._entries().isEmpty()
        }

        assertFalse(ends {})
        assertTrue(ends { podcasts.remove(podcast) })
        podcasts.restore(podcast)
        assertTrue(ends { tell._note(tell._entries()[0]) { e -> e.with("profile" to "gone") } })
        assertTrue(ends { podcasts.turnOn(false) })
        assertTrue(ends { tell.turnOn(false) })
        assertFalse(tell.ready())
        tell.turnOn(true)
        assertTrue(tell.ready())
    }

    @Test fun test_one_that_is_over_by_the_clock_rests_first_and_goes_a_week_later() {
        follow(plain(1))
        var many = 1
        for (said in listOf("seen" to tell.SILENT, "home" to tell.AT_HOME)) {
            say()
            tell._note(tell._entries()[0]) { e -> e.with(said.first to time.time() - said.second - 5) }
            many += 1
            comes(many)
            assertEqual(sent.size, 0, "it is told nothing")
            assertIsInstance<Number>(tell._entries()[0]["late"])
            tell._note(tell._entries()[0]) { e -> e.with("late" to time.time() - tell.LATE - 5) }
            tell._look = true
            tell.step()
            assertEqual(tell._entries(), listOf<Dict>())
        }
        say()
        tell._note(tell._entries()[0]) { e -> e.with("seen" to 5.0) }  // the clock was wrong
        tell._look = true
        tell.step()
        tell._note(tell._entries()[0]) { e -> e.with("seen" to time.time()) }  // and is right again
        comes(many + 1)
        assertEqual(Pair(sent.size, tell._entries()[0]["late"]), Pair(1, null))
    }

    @Test fun test_what_is_said_during_a_round_counts() {
        follow(plain(1))
        say(); say("to" to "second-address")
        fun sleep(seconds: Number) {
            tell.end()
        }
        patch(time, "sleep", ::sleep) { comes(2) }
        assertEqual(sent.size, 1, "the second ended while the first was told")
    }

    @Test fun test_one_that_fails_by_itself_holds_up_nobody() {
        follow(plain(1))
        say(); say("to" to "second-address")
        val real = original(tell, "_sealed")
        fun sealed(entry: Dict, news: List<Dict>): String? {
            if (entry["to"] == "first-address") throw ValueError("no")
            return real(entry, news) as String?
        }
        patch(tell, "_sealed", ::sealed) { comes(2) }
        assertEqual(sent.map { m -> m["to"] }, listOf("second-address"))
        assertIsNotNone(tell._rests())
        tell.step()
        assertEqual(sent.map { m -> m["to"] }, listOf("second-address", "first-address"))
    }

    @Test fun test_a_full_disk_does_not_tell_it_twice() {
        follow(plain(1))
        say()
        web[FEED] = test_podcastfeed.feed(plain(2) + plain(1))
        podcasts.refresh(podcast)
        tell._note(tell._entries()[0]) { e -> e.with("owes" to time.time()) }
        tell._look = false
        patch(tell, "_save", sideEffect = OSError("full")) {
            tell.step(); tell.step()
        }
        assertEqual(sent.size, 1)
        tell.step()
        assertEqual(Pair(sent.size, tell._entries()[0]["owes"]), Pair(1, null))
    }

    @Test fun test_after_a_backup_was_restored_the_numbers_are_lower() {
        follow(plain(1))
        say()
        tell._note(tell._entries()[0]) { e -> e.with("told" to newest() + 500) }
        tell._look = true
        tell.step()
        comes(2)
        assertEqual(sent.size, 1)
    }

    @Test fun test_when_it_cannot_be_told_who_is_in_nobody_is_forgotten() {
        follow(plain(1))
        val now = time.time()
        invitation._save(signed = mapOf("s" to dictOf(
            "id" to "tablet", "name" to "Tablet", "address" to "kim@example.com", "mark" to "m", "made" to now, "used" to now, "shared" to SHARED,
        )))
        patch(signin, "isOnList", returnValue = true) { say("key" to null, "device" to "tablet") }
        patch(signin, "isOnList", sideEffect = signin.Unreadable("away")) {
            tell._look = true
            assertRaises<OSError> { tell.step() }
        }
        assertEqual(Pair(tell._entries().size, tell._look), Pair(1, true), "and it is looked at again")
        patch(signin, "isOnList", returnValue = false) { tell.step() }
        assertEqual(tell._entries(), listOf<Dict>(), "off the list")
    }

    @Test fun test_the_file_is_for_this_server_alone() {
        follow(plain(1))
        say()
        assertEqual((root / tell.FILE).stat().stMode and "777".toInt(8), "600".toInt(8))
        (root / tell.FILE).writeText("{\"entries\": [5, {\"to\": 1}, {}]}")
        assertEqual(tell._entries(), listOf<Dict>())
        (root / tell.FILE).writeText("no json")
        tell.forgetAll()
        say()
        assertEqual(tell._entries().size, 1, "a client says it anew")
    }

    @Test fun test_while_it_sleeps_nothing_of_it_is_there() {
        follow(plain(1))
        assertIn("episode_news", hello.answer().list<String>("can"))
        assertIn("news", podcasts.public())
        say()
        for ((target, name, value) in listOf<Triple<Any, String, Any>>(Triple(tell, "RELAY", ""), Triple(config, "METADATA_ONLINE", false))) {
            patch(target, name, value) {
                assertNotIn("episode_news", hello.answer().list<String>("can"))
                assertNotIn("news", podcasts.public())
                tell._look = true
                tell.step()
                tell.startBackground()
                assertIsNone(tell._thread)
            }
        }
        assertEqual(sent, listOf<Dict>())
    }

    @Test fun test_no_relay_is_named_in_what_is_given_out() {
        val said = re.search("""var RELAY = "([^"]*)"""", (Path(__test__).parent.parent / "kotlin/server/src/main/kotlin/server/tell.kt").readText(encoding = "utf-8"))!!
        assertEqual(said[1], "", "it sleeps")
    }
}


/** The way to a relay, which is the way to any address outside. */
class PostTest : test_outward.Internet() {
    @Test fun test_it_is_given_and_only_the_status_counts() {
        server.answers["/1/tell"] = { h -> h.say(200, b("x".repeat(5000))) }
        assertEqual(outward.post("https://pod.example/1/tell", b("{}")), 200)
        for (status in listOf(302, 400, 410, 429, 503)) {
            server.answers["/1/tell"] = { h -> h.say(status, "Location" to "https://files.example/") }
            assertEqual(outward.post("https://pod.example/1/tell", b("{}")), status)
        }
        assertNotIn("files.example", lookedUp, "no redirect is followed")
    }

    @Test fun test_never_to_an_address_at_home() {
        names["pod.example"] = mutableListOf("192.168.1.5")
        assertEqual(assertRaises<outward.Refused> { outward.post("https://pod.example/1/tell", b("{}")) }.why, "nothing")
        assertEqual(assertRaises<outward.Refused> { outward.post("https://127.0.0.1/1/tell", b("{}")) }.why, "address")
        assertTrue(outward.TELL.room.acquire(timeout = 1.0), "its room is free again")
        outward.TELL.room.release()
    }
}
