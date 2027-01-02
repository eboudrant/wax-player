/** An episode is passed on from its publisher (server/podcastrelay.py): a pretend internet, an invented podcast, a real server of ours. */
package test_podcastrelay

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import test_outward.Pretend
import test_podcastfeed.answered
import test_podcastfeed.feed
import test_podcastfeed.item
import testing.*

val URL = "https://files.example/walk1.mp3"
val SIZE = 3_000_000
val SOUND = b("ID3\u0004") + ByteArray(SIZE - 4) { i -> (i * 7).mod(251).toByte() }


/** One rule at a time, without a publisher. */
class DecisionsTest : TestCase() {
    override fun setUp() {
        for (p in listOf(
            patcher(podcastrelay, "_known", mutableMapOf<Long, Any?>()), patcher(podcastrelay, "_missed", mutableMapOf<Long, Any?>()), patcher(podcastrelay, "_readers", mutableSetOf<Any?>()),
            patcher(config, "METADATA_ONLINE", true),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    @Test fun test_which_first_bytes_are_played() {
        for ((head, what) in listOf(
            Pair(b("FORM\u0000\u0000\u0000\u0000AIFF"), "audio/aiff"), Pair(b("FORM\u0000\u0000\u0000\u0000AIFC"), "audio/aiff"), Pair(b("FORM\u0000\u0000\u0000\u00008SVX"), ""), Pair(b("RIFF\u0000\u0000\u0000\u0000AVI "), ""),
            Pair(b("\u00ff\u00f1P"), "audio/aac"), Pair(b("\u00ff\u00fb\u0090"), "audio/mpeg"), Pair(b("\u00ff\u00fb"), ""), Pair(b("\u00fe\u00fb\u0090"), ""),
            Pair(b("\u00ff\u00fd\u0090"), ""), Pair(b("\u00ff\u00fb\u00f0"), ""), Pair(b("\u00ff\u00fb\u009c"), ""), Pair(b("\u00ff\u00f1"), ""),
        )) {
            assertEqual(podcastrelay.kind(head), what, repr(head))
        }
    }

    /** One that has taken no place at the publisher: to close it gives none back. */
    fun answer(status: Int = 206, said: String = "bytes 0-9/100", vararg headers: Pair<String, String>): outward.Answer {
        val h = http.client.HTTPMessage()
        for ((name, value) in listOf("Content-Range" to said, *headers)) {
            h[name] = value
        }
        val made = answered("u", status, h)
        val p = patcher(made, "close")
        p.start()
        addCleanup { p.stop() }
        return made
    }

    /** What `mock.Mock(read=...)` is: an answer that gives these pieces. */
    fun gives(vararg pieces: ByteArray): outward.Answer {
        val made = answer()
        val p = patcher(made, "read", sideEffect = pieces.toList())
        p.start()
        addCleanup { p.stop() }
        return made
    }

    /** What is given back after the answer itself: its last byte, the size of the whole, its version. */
    fun part(answer: outward.Answer, start: Long = 0, end: Long? = 9, mark: String = "", gently: Boolean = false): Triple<Long, Long, String> {
        patch(outward, "open", returnValue = answer) {
            return podcastrelay._part("u", start, end, mark, gently).let { Triple(it.last, it.size, it.mark) }
        }
    }

    @Test fun test_only_the_part_that_was_asked_for_is_taken() {
        assertEqual(part(answer(headers = arrayOf("ETag" to "\"v\""))), Triple(9, 100, "\"v\""))
        assertEqual(part(answer(headers = arrayOf("ETag" to "W/\"v\"")), end = null, gently = true), Triple(9, 100, ""))
        for ((answer, start, end) in listOf<Triple<outward.Answer, Long, Long?>>(
            Triple(answer(200), 0, 9), Triple(answer(said = "bytes 1-9/100"), 0, 9), Triple(answer(said = "bytes 0-10/100"), 0, 9),
            Triple(answer(said = "bytes 5-4/100"), 5, 9), Triple(answer(said = "bytes 0-100/100"), 0, null), Triple(answer(said = "nonsense"), 0, 9),
        )) {
            patch(answer, "close") { close ->
                assertRaises<outward.Refused>(msg = "${answer.headers["Content-Range"]} $start $end") {
                    part(answer, start, end)
                }
                close.assertCalledOnceWith()
            }
        }
        assertRaises<podcastrelay.Changed> {
            part(answer(200), mark = "\"v\"")
        }
    }

    @Test fun test_what_is_taken_stops_at_the_end_or_at_enough() {
        assertEqual(podcastrelay._take(gives(b("ab"), b("")), 5), b("ab"))
        patch(podcastrelay, "FIRST", -1.0) {
            assertEqual(podcastrelay._take(gives(b("abcde")), 5), b("abcde"), "enough, however late")
            assertRaises<outward.Refused> {
                podcastrelay._take(gives(b("ab")), 5)
            }
        }
    }

    @Test fun test_a_version_that_is_new_at_each_request_is_not_relied_on() {
        fun looked(before: podcastrelay.File?, address: String = "u", size: Long = 100, mark: String = "\"b\""): String {
            val answer = gives(b("ID3\u0004") + ByteArray(6))
            patch(podcastrelay, "_part", returnValue = podcastrelay._Came(answer, 9, size, mark)) {
                return podcastrelay._look(1, address, before).mark
            }
        }

        val before = podcastrelay.File("u", "u", 100, "\"a\"", "audio/mpeg", "v")
        assertEqual(looked(before), "")
        for (got in listOf(looked(null), looked(before, address = "w"), looked(before, size = 101), looked(before, mark = "\"a\""))) {
            assertTrue(got)
        }
    }

    @Test fun test_what_is_known_is_asked_again_when_wanted_anew_elsewhere_or_long_ago() {
        fun found(number: Long, address: String, before: podcastrelay.File?, gently: Boolean): podcastrelay.File {
            return podcastrelay.File(address, address, 1, "", "audio/mpeg", "v")
        }

        patch(podcastrelay, "_look", sideEffect = ::found) { look -> patch(podcastrelay, "KNOWN", 2) {
            for ((args, asked) in listOf(Pair(Triple(1L, "u", false), 1), Pair(Triple(1L, "u", false), 1), Pair(Triple(1L, "u", true), 2), Pair(Triple(1L, "w", false), 3))) {
                podcastrelay.file(args.first, args.second, args.third)
                assertEqual(look.callCount, asked, args)
            }
            patch(podcastrelay, "HOLDS", -1.0) {
                podcastrelay.file(1, "w")
            }
            assertEqual(look.callCount, 4)
            podcastrelay.file(2, "u")
            podcastrelay.file(3, "u")
        } }
        assertEqual(podcastrelay._known.keys.sorted(), listOf(2, 3))
    }

    @Test fun test_a_miss_holds_for_a_while_for_that_address_and_not_for_busy_or_ahead() {
        patch(podcastrelay, "_look", sideEffect = outward.Refused("gone")) { look ->
            podcastrelay._missed[9] = Triple("u", 404, time.monotonic() - 1)
            for ((number, gently) in listOf(Pair(1L, false), Pair(2L, true))) {
                assertRaises<podcastrelay.Failed> {
                    podcastrelay.file(number, "u", false, gently)
                }
            }
            assertEqual(podcastrelay._missed.keys.toList(), listOf(1), "the old one is gone, and what nobody played is not noted")
            for ((address, asked) in listOf(Pair("u", 2), Pair("w", 3))) {
                assertRaises<podcastrelay.Failed> {
                    podcastrelay.file(1, address)
                }
                assertEqual(look.callCount, asked)
            }
        }
        patch(config, "METADATA_ONLINE", false) { assertRaises<podcastrelay.Failed> {
            podcastrelay.file(1, "u")
        } }
    }

    /** A reader that opened nothing yet. */
    fun reader(file: podcastrelay.File, outside: Boolean = false): podcastrelay.Reader {
        patch(podcastrelay.Reader::class, "_open") { patch(podcastrelay, "_mind") {
            return podcastrelay.Reader(file, 1, 9, outside)
        } }
    }

    @Test fun test_another_size_or_version_is_another_file() {
        class Case(val mark: String, val size: Long, val said: String, val same: Boolean)

        for (case in listOf(Case("\"a\"", 100, "\"a\"", true), Case("\"a\"", 100, "\"b\"", false), Case("", 100, "\"b\"", true), Case("", 101, "", false))) {
            val r = reader(podcastrelay.File("u", "u", 100, case.mark, "audio/mpeg", "v"))
            patch(podcastrelay, "_part", returnValue = podcastrelay._Came(answer(), 9, case.size, case.said)) {
                if (case.same) {
                    r._open()
                } else {
                    assertRaises<podcastrelay.Changed> {
                        r._open()
                    }
                }
            }
        }
    }

    @Test fun test_a_publisher_that_is_slow_is_left_only_when_little_came() {
        for ((least, got) in listOf(Pair(1000, b("")), Pair(5, b("abcdefgh")))) {
            val r = reader(podcastrelay.File("u", "u", 100, "", "audio/mpeg", "v"))
            r._answer = gives(b("abcdefgh")); r._until = 100
            patchMultiple(podcastrelay, "SLOW_SECONDS" to 0.0, "SLOW_BYTES" to least) {
                assertEqual(r._next(), got, least)
            }
        }
    }

    /** Python puts Mocks in the readers' place: here real ones that opened nothing, with a `letGo` of our own. */
    @Test fun test_only_as_many_away_hold_a_place_and_only_theirs_make_room_for_them() {
        val f = podcastrelay.File("u", "u", 100, "", "audio/mpeg", "v")

        fun holding(outside: Boolean, lets: Boolean): Pair<podcastrelay.Reader, Mock> {
            val r = reader(f, outside)
            r.holds = true
            val p = patcher(r, "letGo", returnValue = lets)
            val letGo = p.start()
            addCleanup { p.stop() }
            return Pair(r, letGo)
        }

        val away = (0 until podcastrelay.AWAY).map { _ -> holding(true, false).first }
        val (home, homeLetGo) = holding(false, true)
        val asking = listOf(Pair(reader(f, true), false), Pair(reader(f, false), true))
        podcastrelay._readers.clear()
        podcastrelay._readers.addAll(away + listOf(home))
        for ((reader, fits) in asking) {
            if (fits) {
                reader._enter()
            } else {
                assertRaises<outward.Refused> {
                    reader._enter()
                }
            }
            assertEqual(reader.holds, fits)
        }
        assertFalse(podcastrelay._makeRoom(true))
        homeLetGo.assertNotCalled()
        assertTrue(podcastrelay._makeRoom(false))
    }
}


/** One invented podcast with an episode, and who sends its file. */
open class Publisher : test_door.Doors(), test_outward.Online {
    override val net = test_outward.Net()
    var number = 0L
    lateinit var media: String
    lateinit var sound: ByteArray
    lateinit var mark: String
    lateinit var cuts: MutableList<Int>
    lateinit var printed: Mock  // what `print` is then

    companion object {
        @BeforeClass @JvmStatic fun setUpClass() = test_outward.Net.setUpClass()

        @AfterClass @JvmStatic fun tearDownClass() = test_outward.Net.tearDownClass()
    }

    override fun setUp() {
        super.setUp()
        net.setUp(this)
        sound = SOUND; mark = "\"one\""; cuts = mutableListOf()
        server.answers["/walk1.mp3"] = ::publisher
        for (p in listOf(
            patcher(podcastrelay, "_known", mutableMapOf<Long, Any?>()), patcher(podcastrelay, "_missed", mutableMapOf<Long, Any?>()), patcher(config, "METADATA_ONLINE", true),
            patcher(renderers, "SETTINGS_FILE", root / "settings.json"),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        val p = patcher(builtins, "print")
        printed = p.start()
        addCleanup { p.stop() }
        addCleanup { allPlacesAreFree() }
        renderers.saveSettings("podcasts" to true)
        patch(podcasts, "_read", { address: String, _: Map<String, String?>? -> Pair(answered(address), feed(item(1))) }) {
            podcasts.add(podcasts.look("https://files.example/feed")["found"])
        }
        number = podcasts.get(1).list<Dict>("items")[0].long("id")
        media = "/media/$number.mp3"
    }

    open fun allPlacesAreFree() {
        val until = time.monotonic() + 3
        while ((podcastrelay._readers.isNotEmpty() || outward.EPISODE.room._value < 4) && time.monotonic() < until) {
            time.sleep(0.02)
        }
        assertEqual(Pair(podcastrelay._readers, outward.EPISODE.room._value), Pair(mutableSetOf<Any?>(), 4))
    }

    open fun forget() {
        podcastrelay._known.clear()
        podcastrelay._missed.clear()
    }

    /** Sends the part that is asked for. `cuts`: how many bytes of an answer it sends before it hangs up. */
    open fun publisher(h: Pretend): Any? {
        val m = re.fullmatch("""bytes=(\d+)-(\d*)""", h.headers["Range"] ?: "")
        if (m == null || (h.headers["If-Range"] ?: mark) != mark) {
            return h.say(200, sound, "ETag" to mark)
        }
        val start = int(m[1]); val end = minOf(int(m[2] or { str(SIZE) }), len(sound) - 1)
        val body = sound.cut(start, end + 1)
        val cut = if (cuts.isNotEmpty() && len(body) > podcastrelay.HEAD) cuts.removeAt(0) else len(body)
        h.say(206, body.cut(0, cut), len(body), "ETag" to mark, "Content_Range" to "bytes $start-$end/${len(sound)}", "Content_Type" to "text/html")
        h.closeConnection = true
        return null
    }

    fun get(vararg h: Pair<String, Any?>) = asks("GET", media, home, *h)

    fun get(path: String, vararg h: Pair<String, Any?>) = asks("GET", path, home, *h)

    /** `self.get(path, where, method, ...)` with more of them than the two above take: a header would fit there too, without a word. */
    fun asks(method: String, path: String = media, where: Pair<String, Int> = home, vararg h: Pair<String, Any?>): Triple<Int, http.client.HTTPMessage, ByteArray> {
        return ask(where, method, path, *h)
    }

    open fun ranges(): List<Any?> {
        return server.asked_.map { (_, _, sent) -> sent["Range"] }
    }

    /** `first, last = h.headers["Range"][6:].split("-")` */
    fun wanted(h: Pretend): Pair<Int, Int> = h.headers["Range"]!!.cut(6).split("-").let { (first, last) -> Pair(int(first), int(last)) }
}


class Relay : Publisher() {
    // ── what is sent ──

    @Test fun test_the_whole_and_a_part() {
        var (status, headers, body) = get()
        assertEqual(Triple(status, headers["Content-Length"], body.contentEquals(SOUND)), Triple(200, str(SIZE), true))
        assertEqual(Pair(headers["Content-Type"], headers["X-Content-Type-Options"]), Pair("audio/mpeg", "nosniff"))
        assertIn("sandbox", headers["Content-Security-Policy"])
        assertIn("OP=01", headers["contentFeatures.dlna.org"])
        for ((asked, first, last) in listOf(Triple("bytes=1000-1999", 1000, 1999), Triple("bytes=2999990-", 2999990, SIZE - 1), Triple("bytes=-5", SIZE - 5, SIZE - 1))) {
            val (status_, headers_, body_) = get("Range" to asked); status = status_; headers = headers_; body = body_
            assertEqual(Triple(status, headers["Content-Range"], body), Triple(206, "bytes $first-$last/$SIZE", SOUND.cut(first, last + 1)))
        }
        assertEqual(get("Range" to "bytes=3000000-")[0], 416)
        assertEqual(ranges(), listOf("bytes=0-4095", "bytes=0-2999999", "bytes=1000-1999", "bytes=2999990-2999999", "bytes=2999995-2999999"))
    }

    /** Safari begins with the first two bytes. */
    @Test fun test_the_first_bytes_and_tiny_files() {
        val heads = listOf(b("ID3\u0004"), b("fLaC\u0000\u0000\u0000\u0022"), b("\u0000\u0000\u0000 ftypM4A "), b("RIFF\u0000\u0000\u0000\u0000WAVEfmt "), b("\u00ff\u00fb\u0090d"))
        for (head in heads) {
            for (size in listOf(12, 13, 4095, 4096, 4097, 300_000)) {
                sound = (head + SOUND.cut(len(head))).cut(0, size)
                forget()
                for (last in listOf(0, 1, 3, 7, 10, size - 1)) {
                    val (status, headers, body) = get("Range" to "bytes=0-$last")
                    assertEqual(Triple(status, headers["Content-Range"], body), Triple(206, "bytes 0-$last/$size", sound.cut(0, last + 1)))
                }
                assertEqual(get("Range" to "bytes=-1")[2], sound.cut(-1))
                assertTrue(eq(get()[2], sound))
            }
        }
    }

    @Test fun test_who_only_asks_what_it_is() {
        for (_ in 0 until 3) {
            val (status, headers, body) = asks("HEAD")
            assertEqual(listOf(status, headers["Content-Length"], headers["Accept-Ranges"], body), listOf(200, str(SIZE), "bytes", b("")))
        }
        assertEqual(ranges(), listOf("bytes=0-4095"), "asked once")
    }

    @Test fun test_nothing_of_the_publisher_is_passed_on() {
        var (_, headers, _) = get("Range" to "bytes=0-9")
        assertNotIn("one", headers["ETag"])
        assertNotIn("text/html", str(headers))
        assertNotIn("files.example", str(headers))
        assertEqual(server.asked_.map { (_, _, s) -> s["User-Agent"] }.toMutableSet(), mutableSetOf(outward.USER_AGENT))
        assertEqual(server.asked_.flatMap { (_, _, s) -> s.keys }.toMutableSet(), mutableSetOf("Host", "User-Agent", "Accept-Encoding", "Range", "If-Range"))
    }

    @Test fun test_a_client_that_goes_on_with_what_it_has() {
        val tag = get("/api/files/$number", "Range" to "bytes=0-9").second["ETag"]
        for ((h, status) in listOf(
            Pair(dictOf("If_None_Match" to tag), 304),
            Pair(dictOf("If_Match" to tag), 200),
            Pair(dictOf("If_Match" to "\"other\""), 412),
            Pair(dictOf("If_Range" to "\"other\"", "Range" to "bytes=5-9"), 200),
        )) {
            assertEqual(asks("HEAD", "/api/files/$number", home, *h.pairs)[0], status, h)
        }
    }

    // ── what is no episode ──

    @Test fun test_what_is_not_played() {
        fun says(status: Int, body: ByteArray = b(""), vararg headers: Pair<String, Any?>): (Pretend) -> Any? {
            return { h: Pretend -> h.say(status, body, *headers) }
        }

        val page = b("<!doctype html><html>") + b(" ".repeat(100))
        for ((name, answer, status) in listOf(
            Triple("a page", says(206, page, "Content_Range" to "bytes 0-${len(page) - 1}/${len(page)}", "Content_Type" to "audio/mpeg"), 502),
            Triple("cannot send a part", says(200, SOUND), 502),
            Triple("no size", says(206, SOUND.cut(0, 4096), "Content_Range" to "bytes 0-4095/*"), 502),
            Triple("another part", says(206, SOUND.cut(0, 4096), "Content_Range" to "bytes 10-4105/3000000"), 502),
            Triple("more than was asked for", says(206, SOUND.cut(0, 5000), "Content_Range" to "bytes 0-4999/3000000"), 502),
            Triple("past its own end", says(206, SOUND.cut(0, 4096), "Content_Range" to "bytes 0-4095/4000"), 502),
            Triple("too large", says(206, SOUND.cut(0, 4096), "Content_Range" to "bytes 0-4095/1000000001"), 502),
            Triple("gone", says(404), 404),
            Triple("an error", says(500), 502),
        )) {
            forget()
            server.answers["/walk1.mp3"] = answer
            for (method in listOf("HEAD", "GET")) {
                val (got, _, body) = asks(method)
                assertEqual(Pair(got, body), Pair(status, b("")), name)
            }
        }
    }

    /** Also with the switch on: podcasts are not there then. */
    @Test fun test_offline_nothing_is_asked() {
        patch(config, "METADATA_ONLINE", false) {
            assertEqual(get()[0], 404)
        }
        assertEqual(server.asked_, listOf<Any?>())
    }

    @Test fun test_one_that_cannot_be_had_is_not_asked_again_at_once() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(500) }
        assertEqual((0 until 5).map { _ -> get()[0] }, listOf(502) * 5)
        assertEqual(len(ranges()), 1)
        server.answers["/walk1.mp3"] = ::publisher
        patch(podcastrelay, "AGAIN", 0.0) {
            podcastrelay._missed[number] = Triple(URL, 502, 0.0)
            assertEqual(get("Range" to "bytes=0-9")[0], 206)
        }
    }

    /** Before anything is passed on there is one end for all of it, whether the player still waits or not. */
    @Test fun test_a_drip_holds_no_place() {
        var slowLater = false
        fun drip(h: Pretend): Any? {
            val (first, last) = wanted(h)
            if (slowLater && last == 4095) {
                return publisher(h)
            }
            h.say(206, SOUND.cut(0, 1), last + 1, "ETag" to mark, "Content_Range" to "bytes $first-$last/$SIZE")
            for (_ in 0 until 100) {
                time.sleep(0.05)
                h.wfile.write(b("x"))
            }
            return null
        }

        slowLater = false
        server.answers["/walk1.mp3"] = ::drip
        for (later in listOf(false, true)) {
            slowLater = later
            forget()
            patchMultiple(podcastrelay, "FIRST" to 0.2, "LEAST" to 50) {
                val began = time.monotonic()
                assertEqual(get()[0], 502)
                assertLess(time.monotonic() - began, 2)
            }
            allPlacesAreFree()
        }
    }

    @Test fun test_a_file_that_becomes_a_page() {
        assertEqual(get("Range" to "bytes=0-9")[0], 206)
        sound = b("<html>") + SOUND.cut(6)
        assertEqual(get().let { (status, _, body) -> Pair(status, body) }, Pair(502, b("")), "looked at each time, also under the same version and size")
    }

    @Test fun test_numbers_that_are_none() {
        for (n in listOf(number + 1, podcasts.NUMBERS, podcasts.NUMBERS * 2 - 1)) {
            for (path in listOf("/media/$n.mp3", "/api/files/$n")) {
                assertEqual(get(path)[0], 404)
            }
        }
        assertEqual(server.asked_, listOf<Any?>())
    }

    @Test fun test_no_program_makes_something_of_it() {
        patch(subprocess, "Popen", sideEffect = AssertionError("a program was started")) {
            for ((path, status) in listOf(
                Pair("/api/files/$number?small=1", 410),
                Pair("/api/files/$number.mp3?stream=1", 410),
                Pair("/api/tracks/$number/waveform", 404),
                Pair("/api/tracks/$number/meters", 404),
                Pair("/api/tracks/$number/meters", 404),
            )) {
                assertEqual(get(path)[0], status, path)
            }
            assertEqual(get("Range" to "bytes=0-99999")[0], 206)
        }
    }

    @Test fun test_kinds() {
        for ((head, what) in listOf(
            Pair(b("fLaC\u0000\u0000\u0000\u0022"), "audio/flac"), Pair(b("\u0000\u0000\u0000 ftypM4A "), "audio/mp4"), Pair(b("RIFF\u0000\u0000\u0000\u0000WAVEfmt "), "audio/wav"),
            Pair(b("FORM\u0000\u0000\u0000\u0000AIFF"), "audio/aiff"), Pair(b("\u00ff\u00fb\u0090d"), "audio/mpeg"), Pair(b("\u00ff\u00f3@\u00c0"), "audio/mpeg"), Pair(b("\u00ff\u00f1P\u0080"), "audio/aac"),
            Pair(b(""), ""), Pair(b("\u00ff\u00fe<\u0000h\u0000"), ""), Pair(b("\u00ff\u00fb\u00f0d"), ""), Pair(b("OggS\u0000\u0002"), ""), Pair(b("#EXTM3U\u000a"), ""), Pair(b("RIFF\u0000\u0000\u0000\u0000AVI "), ""), Pair(b("PK\u0003\u0004"), ""),
        )) {
            assertEqual(podcastrelay.kind(head), what, head)
        }
    }

    // ── a publisher that hangs up, or sends another file ──

    @Test fun test_it_is_opened_again_where_it_was() {
        cuts = mutableListOf(700_000, 1_200_000)
        assertTrue(get().third.contentEquals(SOUND))
        assertEqual(ranges().cut(1), listOf("bytes=0-2999999", "bytes=700000-2999999", "bytes=1900000-2999999"))
        assertEqual(server.asked_[2][2]["If-Range"], "\"one\"")
    }

    @Test fun test_opening_again_has_an_end() {
        cuts = MutableList(50) { 1000 }
        patch(time, "sleep") {
            assertRaises<Exception> {
                get()
            }
        }
        assertEqual(len(ranges()), 1 + 1 + podcastrelay.TRIES)
    }

    @Test fun test_a_publisher_that_hangs_up_now_and_then_all_along() {
        patch(podcastrelay, "STEP", 100_000) { patch(time, "sleep") {
            cuts = MutableList(14) { 200_000 }
            assertTrue(get().third.contentEquals(SOUND), "each time it had sent enough")
        } }
    }

    @Test fun test_two_files_are_never_put_together() {
        fun other(h: Pretend) {
            sound = b("ID3\u0004") + b("x".repeat(SIZE - 4)); mark = "\"two\""
            publisher(h)
        }

        cuts = mutableListOf(700_000)
        val answers = listOf<(Pretend) -> Any?>(::publisher, ::publisher, ::other).iterator()
        server.answers["/walk1.mp3"] = { h: Pretend -> answers.next()(h) }
        val e = assertRaises<http.client.IncompleteRead> {
            get()
        }
        assertTrue(e.partial.contentEquals(SOUND.cut(0, 700_000)))
        server.answers["/walk1.mp3"] = ::publisher
        assertTrue(get("Range" to "bytes=700000-700009").third.contentEquals(b("xxxxxxxxxx")), "asked anew: the other one")
    }

    @Test fun test_where_it_led_is_asked_first_and_then_the_feed_s_address() {
        val led = mutableListOf("/a", "/b")
        server.answers.putAll(mapOf<String, (Pretend) -> Any?>("/walk1.mp3" to { h: Pretend -> h.say(302, "Location" to "https://pod.example${led[0]}") }, "/a" to ::publisher, "/b" to ::publisher))
        assertTrue(get().third.contentEquals(SOUND))
        assertEqual(server.asked_.map { (_, p, _) -> p }, listOf("/walk1.mp3", "/a", "/a"))
        server.asked_.clear()
        server.answers["/a"] = { h: Pretend -> h.say(404) }
        led.removeAt(0)
        assertTrue(get("Range" to "bytes=5-").third.contentEquals(SOUND.cut(5)))
        assertEqual(server.asked_.map { (_, p, _) -> p }, listOf("/a", "/walk1.mp3", "/b", "/b"))
    }

    /** No ETag: what was there before has to be there still, whatever the date says. */
    @Test fun test_two_files_of_one_size_without_a_version() {
        for (date in listOf("Mon, 01 Jun 2026 20:00:00 GMT", null)) {
            for (changes in listOf(false, true)) {
                sound = SOUND
                forget()

                fun answer(h: Pretend) {
                    val (first, last) = wanted(h)
                    val again = first > 0
                    val sound = if (again && changes) b("ID3\u0004") + b("y".repeat(SIZE - 4)) else SOUND
                    val said = if (again && changes) "Tue, 02 Jun 2026 20:00:00 GMT" else date
                    val body = sound.cut(first, last + 1)
                    h.say(
                        206,
                        body.cut(0, if (!again) 700_000 else SIZE),
                        len(body),
                        "Content_Range" to "bytes $first-$last/$SIZE",
                        *(if (date != null) dictOf("Last_Modified" to said) else dictOf()).pairs,
                    )
                    h.closeConnection = true
                }

                server.answers["/walk1.mp3"] = ::answer
                if (changes) {
                    val e = assertRaises<http.client.IncompleteRead> {
                        get()
                    }
                    assertTrue(e.partial.contentEquals(SOUND.cut(0, 700_000)))
                } else {
                    assertTrue(get().third.contentEquals(SOUND), date)
                }
            }
        }
    }

    /** A date or an ETag of its own for each request, and a weak one with a publisher that knows no If-Range. */
    @Test fun test_versions_that_cannot_be_relied_on() {
        val asked = mutableListOf<Any?>()

        var how = ""
        fun answer(h: Pretend): Any? {
            asked.add(h.headers["If-Range"])
            val n = len(asked); val (first, last) = wanted(h)
            val headers = mapOf("date" to dictOf("Last_Modified" to "Mon, 01 Jun 2026 20:00:${f(n, "02")} GMT"), "weak" to dictOf("ETag" to "W/\"1\""), "moving" to dictOf("ETag" to "\"$n\"")).getValue(how)
            if (!h.headers["If-Range"].isNullOrEmpty() && how == "weak") {
                return h.say(200, SOUND, *headers.pairs)
            }
            val body = SOUND.cut(first, last + 1)
            h.say(206, body.cut(0, 700_000), len(body), "Content_Range" to "bytes $first-$last/$SIZE", *headers.pairs)
            h.closeConnection = true
            return null
        }

        server.answers["/walk1.mp3"] = ::answer
        for (way in listOf("date", "weak", "moving")) {
            how = way
            asked.clear()
            forget()
            subTest(msg = way) { patch(time, "sleep") {
                val (status, headers, body) = get("Range" to "bytes=5-99")
                assertEqual(Pair(status, body), Pair(206, SOUND.cut(5, 100)))
                val again = get()
                assertTrue(again.third.contentEquals(SOUND))
                assertEqual(again.second["ETag"], headers["ETag"], "a player goes on with what it has")
            } }
        }
    }

    @Test fun test_parts_of_64_kb_without_a_version() {
        fun answer(h: Pretend) {
            val (first, last_) = wanted(h)
            val last = minOf(last_, first + 65_535)
            h.say(206, SOUND.cut(first, last + 1), "Content_Range" to "bytes $first-$last/$SIZE")
        }

        server.answers["/walk1.mp3"] = ::answer
        assertTrue(get().third.contentEquals(SOUND))
    }

    @Test fun test_where_it_led_is_no_more() {
        val led = mutableListOf("https://pod.example/a", "https://files.example/b")
        server.answers.putAll(mapOf<String, (Pretend) -> Any?>("/walk1.mp3" to { h: Pretend -> h.say(302, "Location" to led[0]) }, "/a" to ::publisher, "/b" to ::publisher))
        with_(podcastrelay.Reader(podcastrelay.file(number, URL), 0, SIZE - 1L)) { r -> patch(time, "sleep") {
            letGo(r)
            val at = r.at
            led.removeAt(0)
            names["pod.example"] = mutableListOf()
            assertTrue(b("").join(r.pieces().asIterable()).contentEquals(SOUND.cut(at.toInt())))
        } }
    }

    @Test fun test_a_publisher_that_sends_less_at_a_time() {
        fun answer(h: Pretend) {
            val (first, last_) = wanted(h)
            val last = minOf(last_, first + 200_000 - 1)
            h.say(206, SOUND.cut(first, last + 1), "ETag" to mark, "Content_Range" to "bytes $first-$last/$SIZE")
        }

        server.answers["/walk1.mp3"] = ::answer
        assertTrue(get().third.contentEquals(SOUND))
        assertEqual(len(ranges()), 16)
    }

    @Test fun test_more_than_it_said() {
        fun answer(h: Pretend) {
            val (first, last_) = wanted(h)
            val last = minOf(last_, first + 99_999)
            h.wfile.write("HTTP/1.1 206 x\r\nETag: $mark\r\nContent-Range: bytes $first-$last/$SIZE\r\n\r\n".encode())
            h.wfile.write(SOUND.cut(first, last + 1) + b("!".repeat(5000)))
            h.closeConnection = true
        }

        server.answers["/walk1.mp3"] = ::answer
        assertTrue(get("Range" to "bytes=0-249999").third.contentEquals(SOUND.cut(0, 250_000)))
    }

    @Test fun test_one_that_sends_next_to_nothing() {
        fun drip(h: Pretend): Any? {
            if (h.headers["Range"] == "bytes=0-4095") {
                return publisher(h)
            }
            h.say(206, SOUND.cut(0, 20), SIZE, "ETag" to mark, "Content_Range" to "bytes 0-${SIZE - 1}/$SIZE")
            for (_ in 0 until 100) {
                time.sleep(0.02)
                h.wfile.write(b("x"))
            }
            return null
        }

        server.answers["/walk1.mp3"] = ::drip
        val began = time.monotonic()
        patch(podcastrelay, "SLOW_SECONDS", 0.3) { assertRaises<http.client.IncompleteRead> {
            get()
        } }
        assertLess(time.monotonic() - began, 1.5)
    }

    // ── pauses and places ──

    /** A player that asks for all of it and takes nothing more. */
    fun paused(port: Pair<String, Int>? = null): Pair<socket.socket, ByteArray> {
        val s = socket.socket()
        s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        s.settimeout(10)
        s.connect(port ?: home)
        addCleanup { s.close() }
        s.sendall("GET $media HTTP/1.0\r\n\r\n".encode())
        return Pair(s, s.recv(100))
    }

    fun rest(s: socket.socket, got: ByteArray): ByteArray {
        var got = got
        while (true) {
            val piece = s.recv(1 shl 20)
            if (piece.isEmpty()) break
            got += piece
        }
        return got.cut(got.find(b("\u000d\u000a\u000d\u000a")) + 4)
    }

    fun waitFor(what: () -> Boolean) {
        val until = time.monotonic() + 5
        while (!what()) {
            assertLess(time.monotonic(), until)
            time.sleep(0.01)
        }
    }

    /** More than what fits on the way to a player that takes nothing. */
    fun big() {
        sound = b("").join(List(8) { SOUND })
        server.answers["/walk1.mp3"] = { h: Pretend ->
            val (first, last) = h.headers["Range"]!!.cut(6).split("-")
            h.say(206, sound.cut(int(first)).cut(0, if (h.headers["Range"]!!.endsWith("-4095")) 4096 else null), "Content_Range" to "bytes $first-$last/${len(sound)}", "ETag" to mark)
        }
    }

    @Test fun test_a_long_pause_hangs_up_and_goes_on_where_it_was() {
        big()
        patch(podcastrelay, "LET_GO", 0.2) { patch(podcastrelay, "LOOKS", 0.05) {
            val (s, got) = paused()
            waitFor({ outward.EPISODE.room._value == 4 })
            assertEqual(len(podcastrelay._readers), 1, "the player's own line stays")
            assertTrue(rest(s, got).contentEquals(sound))
        } }
        assertEqual(ranges()[1], "bytes=0-${len(sound) - 1}")
        assertGreater(len(ranges()), 2)
        waitFor({ podcastrelay._readers.isEmpty() })
        waitFor({ !podcastrelay._minds })
    }

    @Test fun test_who_is_paused_makes_room() {
        big()
        for (_ in 0 until 4) {
            paused()
        }
        waitFor({ outward.EPISODE.room._value == 0 })
        assertEqual(get("Range" to "bytes=0-9")[0], 503, "they may be about to go on")
        patch(podcastrelay, "WAITS", 0.0) {
            waitFor({ podcastrelay._lock.hold { podcastrelay._readers.toList() }.all { r -> r._gives != null } })
            assertEqual(get("Range" to "bytes=0-9")[0], 206)
        }
    }

    fun letGo(vararg readers: podcastrelay.Reader) {
        for (r in readers) {
            r.pieces().iterator().next()
            r._gives = r._gives!! - 100
            assertTrue(r.letGo(50.0))
        }
    }

    @Test fun test_where_it_led_holds_no_longer_after_a_pause() {
        val led = mutableListOf("/a", "/b")
        server.answers.putAll(mapOf<String, (Pretend) -> Any?>("/walk1.mp3" to { h: Pretend -> h.say(302, "Location" to "https://pod.example${led[0]}") }, "/a" to ::publisher, "/b" to ::publisher))
        with_(podcastrelay.Reader(podcastrelay.file(number, URL), 0, SIZE - 1L)) { r ->
            letGo(r)
            val at = r.at
            server.answers["/a"] = { h: Pretend -> h.say(403) }
            led.removeAt(0)
            assertTrue(b("").join(r.pieces().asIterable()).contentEquals(SOUND.cut(at.toInt())))
        }
    }

    @Test fun test_who_goes_on_waits_for_a_place() {
        val f = podcastrelay.file(number, URL)
        var others: List<podcastrelay.Reader>
        with_(podcastrelay.Reader(f, 0, SIZE - 1L)) { r -> patch(podcastrelay, "LOOKS", 0.01) {
            letGo(r)
            others = (0 until 4).map { _ -> podcastrelay.Reader(f, 0, 99) }
            val goes = threading.Timer(0.4, { others[0].close() })
            goes.start()
            val at = r.at
            assertTrue(b("").join(r.pieces().asIterable()).contentEquals(SOUND.cut(at.toInt())), "not a fault of the publisher")
            for (o in others) {
                o.close()
            }
        } }
        with_(podcastrelay.Reader(f, 0, SIZE - 1L)) { r -> patchMultiple(podcastrelay, "LOOKS" to 0.01, "PATIENCE" to 0.1) {
            letGo(r)
            others = (0 until 4).map { _ -> podcastrelay.Reader(f, 0, 99) }
            assertEqual(b("").join(r.pieces().asIterable()), b(""), "but not for ever")
            for (o in others) {
                o.close()
            }
        } }
    }

    @Test fun test_paused_ones_outside_do_not_keep_others_out() {
        val f = podcastrelay.file(number, URL)
        val paused = (0 until podcastrelay.AWAY).map { _ -> podcastrelay.Reader(f, 0, SIZE - 1L, true) }
        assertRaises<podcastrelay.Failed> {
            podcastrelay.Reader(f, 0, 99, true)
        }
        letGo(*paused.toTypedArray())
        val others = (0 until podcastrelay.AWAY).map { _ -> podcastrelay.Reader(f, 0, 99, true) }
        patchMultiple(podcastrelay, "LOOKS" to 0.01, "PATIENCE" to 0.05) {
            assertEqual(paused[0].pieces().firstOrNull(), null, "nor take the place that is left for home")
        }
        for (r in paused + others) {
            r.close()
        }
    }

    @Test fun test_a_machine_that_starts_no_more_threads() {
        val f = podcastrelay.file(number, URL)
        waitFor({ !podcastrelay._minds })
        patch(threading, "Thread", sideEffect = RuntimeError("no more")) { assertRaises<RuntimeError> {
            podcastrelay.Reader(f, 0, 99)
        } }
        assertEqual(Pair(podcastrelay._readers, podcastrelay._minds), Pair(mutableSetOf<Any?>(), false))
    }

    @Test fun test_who_leaves_ends_it() {
        big()
        val (s, _) = paused()
        s.close()
        allPlacesAreFree()
    }

    // ── outside ──

    fun outside() {
        signin._read.clear()
        pin()
        val sam = profiles.add("Sam", null, false)
        val people = listOf(Pair("kim", profiles.MAIN), Pair("sam", sam)).map { (w, p) -> dictOf("address" to "$w@example.com", "profile" to p, "mark" to "m") }
        signin._save("google-signin.json", dictOf(*test_signin.CLIENT.pairs, "people" to people))
        val now = time.time()
        signin._save(
            "signed-in.json", dictOf("sessions" to listOf("kim", "sam").associate { w -> signin._hash(w) to dictOf("address" to "$w@example.com", "mark" to "m", "made" to now, "used" to now) }.toMutableMap()),
        )
    }

    @Test fun test_away_from_home_only_for_who_follows_it() {
        outside()
        for (path in listOf(media, "/api/files/$number")) {
            for ((who, status) in listOf(Pair("kim", 206), Pair("sam", 404), Pair("nobody", 401))) {
                val got = asks("GET", path, door_, "Range" to "bytes=0-9", "Cookie" to "${door.SESSION}=$who")
                assertEqual(got[0], status, Pair(path, who))
            }
        }
        assertEqual(get("Range" to "bytes=0-9", "X_Wax_Profile" to profiles.public()[1]["id"])[0], 206, "a player at home says nothing of who listens")
        assertEqual(get("/api/files/$number", "X_Wax_Profile" to profiles.public()[1]["id"])[0], 404)
    }

    @Test fun test_a_place_is_left_for_home() {
        val f = podcastrelay.file(number, URL)
        val away = (0 until podcastrelay.AWAY).map { _ -> podcastrelay.Reader(f, 0, 99, true) }.toMutableList()
        val e = assertRaises<podcastrelay.Failed> {
            podcastrelay.Reader(f, 0, 99, true)
        }
        assertEqual(e.status, 503)
        away.add(podcastrelay.Reader(f, 0, 99))
        for (r in away) {
            r.close()
        }
    }

    @Test fun test_a_server_never_talks_to_itself() {
        outside()
        for (path in listOf("/", "/api/hello", media)) {
            assertEqual(asks("GET", path, door_, "User_Agent" to outward.USER_AGENT, "Cookie" to "${door.SESSION}=kim")[0], 403)
        }
    }

    @Test fun test_the_address_is_in_no_log() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(500) }
        get()
        assertNotIn("example", str(printed.mockCalls))
        assertEqual(database.conn().inTransaction, false)
    }
}
