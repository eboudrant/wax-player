/** Not in Python. A radio station is passed on (server/radiorelay.kt): a fake internet and invented stations, which never end by themselves. */
package test_radiorelay

import base.*
import org.junit.Test
import server.*
import server.radiorelay.Failed
import test_outward.Internet
import test_outward.Pretend
import test_radiosound.aac
import test_radiosound.mp3
import test_radiosound.said
import test_radiosound.times
import testing.*

val LIVE = "https://files.example/live"


class RelayTest : Internet() {
    @Volatile var on = true
    @Volatile var calls = 0

    override fun setUp() {
        super.setUp()
        for (p in listOf(patcher(radiorelay, "LINGER", 0.2), patcher(radiorelay, "WAITS", listOf(0.05, 0.1)), patcher(radiorelay, "GIVE_UP", 1.0))) {
            p.start()
            addCleanup { p.stop() }
        }
        addCleanup {
            on = false
            radiorelay.end()
            val until = time.monotonic() + 5
            while ((radiorelay._lines.isNotEmpty() || outward.LIVE.room._value < 2) && time.monotonic() < until) {
                time.sleep(0.02)
            }
            assertEqual(Triple(radiorelay._lines.size, outward.LIVE.room._value, outward.TRIED_STATION.room._value), Triple(0, 2, 1), "a line stayed open")
        }
    }

    /** Sends `sound` again and again, after `first`, until the other side hangs up or the test is over. */
    fun station(path: String, sound: ByteArray = mp3(), first: ByteArray = b(""), type: String = "audio/mpeg", pieces: Int = Int.MAX_VALUE, pause: Double = 0.01, vararg headers: Pair<String, String>) {
        server.answers[path] = { h ->
            calls += 1
            head(h, type, *headers)
            suppress<OSError> {
                h.wfile.write(first)
                var n = 0
                while (on && n < pieces) {
                    h.wfile.write(sound)
                    n += 1
                    time.sleep(pause)
                }
            }
        }
    }

    fun head(h: Pretend, type: String, vararg headers: Pair<String, String>) {
        h.sendResponse(200)
        h.sendHeader("Content-Type", type)
        h.sendHeader("Connection", "close")
        for ((k, v) in headers) {
            h.sendHeader(k, v)
        }
        h.endHeaders()
    }

    fun listen(number: Long = 1, path: String = "live", kind: String = "audio/mpeg") = radiorelay.listen(number, "https://files.example/$path", kind, 128)

    fun failed(why: String, work: () -> Unit) {
        val e = assertRaises<Failed> { work() }
        assertEqual(e.why, why)
        assertNotIn("example", str(e))
    }

    // ── one that is to be added ──

    @Test fun test_what_a_station_is() {
        station("/live", aac(), first = aac().cut(100), type = "audio/aacp", headers = arrayOf("icy-name" to "Radio \u00c3\u0089t\u00c3\u00a9 \u0007 Example"))
        assertEqual(radiorelay.look("http://files.example/live?x=1"), radiorelay.Found("https://files.example/live?x=1", "Radio Été Example", radiosound.Sound("audio/aac", 412, 192)))
        val (_, _, sent) = server.asked_[0]
        assertEqual(sent.toMutableSet(), mutableSetOf("Host", "User-Agent", "Accept-Encoding", "Icy-MetaData"), "nothing else of ours")
    }

    @Test fun test_the_address_in_a_list() {
        station("/live")
        for ((path, type, body) in listOf(
            Triple("/a.m3u", "text/plain", "#EXTM3U\n#EXTINF:-1,Radio Example\n$LIVE\nhttps://pod.example/other"),
            Triple("/b", "audio/x-scpls", "[playlist]\nNumberOfEntries=1\nFile1=http://files.example/live\nTitle1=Radio Example"),
        )) {
            server.answers[path] = { h -> h.say(body = body.encode(), headers = arrayOf("Content-Type" to type)) }
            assertEqual(radiorelay.look("https://pod.example$path").address, LIVE, path)
        }
        server.answers["/two.pls"] = { h -> h.say(body = b("File1=https://pod.example/a.m3u")) }
        failed("kind") { radiorelay.look("https://pod.example/two.pls") }
        server.answers["/hls.m3u8"] = { h -> h.say(body = b("#EXTM3U\n#EXT-X-TARGETDURATION:6\nhttps://files.example/live")) }
        failed("kind") { radiorelay.look("https://pod.example/hls.m3u8") }
        server.answers["/home.m3u"] = { h -> h.say(body = b("http://192.168.1.1/live")) }
        failed("address") { radiorelay.look("https://pod.example/home.m3u") }
    }

    @Test fun test_what_is_no_station() {
        server.answers["/page"] = { h -> h.say(body = b("<!doctype html><html>") + ByteArray(70_000) { 32 }, headers = arrayOf("Content-Type" to "text/html")) }
        server.answers["/file"] = { h -> h.say(body = times(200, mp3()), headers = arrayOf("Content-Type" to "audio/mpeg")) }
        server.answers["/shut"] = { h -> h.say(403) }
        server.answers["/gone"] = { h -> h.say(404) }
        station("/hidden", b("<html><body>"), type = "audio/mpeg", pause = 0.0)
        station("/ogg", b("OggS") + ByteArray(2000), type = "application/ogg", pause = 0.0)
        station("/titles", headers = arrayOf("icy-metaint" to "12"))
        names["home.example"] = mutableListOf("192.168.1.1")
        for ((address, why) in listOf(
            Pair("https://pod.example/page", "page"), Pair("https://pod.example/file", "kind"), Pair("https://pod.example/shut", "refused"), Pair("https://pod.example/gone", "nothing"),
            Pair("https://pod.example/hidden", "page"), Pair("https://pod.example/ogg", "kind"), Pair("https://pod.example/titles", "kind"), Pair("https://home.example/live", "nothing"),
            Pair("https://nobody.example/live", "nothing"), Pair("http://files.example:8000/live", "address"), Pair("https://me:word@files.example/live", "address"),
        )) {
            failed(why) { radiorelay.look(address) }
        }
    }

    // ── one that plays ──

    @Test fun test_two_rooms_have_one_line() {
        val every = 1000
        val sound = times(40, mp3()); val whole = len(sound) / every * every
        val stream = (0 until whole / every).fold(b("")) { all, n -> all + sound.cut(n * every, (n + 1) * every) + (if (n == 1) said(b("StreamTitle='One - Two';")) else bytes(listOf(0))) }
        station("/live", stream, first = b(""), headers = arrayOf("icy-metaint" to "$every"), pause = 0.05)
        with_(listen()) { one ->
            val first = one.next()
            assertEqual(radiosound.of(first)!!.at, 0, "from a whole frame on")
            with_(listen()) { two ->
                assertTrue(two.next().isNotEmpty())
                assertEqual(Pair(calls, radiorelay._lines.size), Pair(1, 1))
                val got = (0 until 5).fold(b("")) { all, _ -> all + one.next() }
                assertEqual(got.find(b("StreamTitle")), -1)
                assertEqual(radiorelay.title(1), "One - Two")
            }
        }
        val until = time.monotonic() + 3
        while (radiorelay._lines.isNotEmpty() && time.monotonic() < until) {
            time.sleep(0.02)
        }
        assertEqual(Pair(radiorelay._lines.size, radiorelay.title(1)), Pair(0, ""), "it closes when the last one has gone")
    }

    @Test fun test_a_line_that_breaks_is_called_again_while_somebody_listens() {
        station("/live", pieces = 20)
        with_(listen()) { one ->
            val until = time.monotonic() + 5
            while (calls < 3 && time.monotonic() < until) {
                assertTrue(one.next().isNotEmpty())
            }
            assertGreaterEqual(calls, 3)
            assertEqual(server.asked_.map { a -> a.second }.toSet(), setOf("/live"))
        }
    }

    @Test fun test_one_that_stays_away_ends() {
        station("/live", pieces = 20)
        with_(listen()) { one ->
            val line = one.line
            one.next()
            server.answers["/live"] = { h -> h.say(503) }
            while (one.next().isNotEmpty()) {
                // what is here is still given
            }
            assertEqual(Pair(line.ended, line.why), Pair(true, "nothing"))
        }
    }

    @Test fun test_another_kind_than_was_said_or_a_file_ends_at_once() {
        station("/live", aac(), type = "audio/aac")
        server.answers["/file"] = { h -> h.say(body = times(200, mp3())) }
        for (path in listOf("live", "file")) {
            with_(listen(path = path)) { one ->
                assertEqual(one.next(), b(""))
                assertEqual(one.line.why, "kind")
            }
        }
        assertEqual(server.asked_.size, 2, "not again")
    }

    @Test fun test_two_stations_and_no_more_and_eight_rooms() {
        for (path in listOf("live", "b", "c")) {
            station("/$path")
        }
        val some = (1..8).map { listen() }.toMutableList()
        for (l in some.drop(1)) l._got += 1  // the first one got nothing for the longest time
        some.add(listen())  // the newest comes in, that one goes: mostly it is an old line of the same device
        assertEqual(Pair(some[0].next(), some[1].line._listeners), Pair(b(""), 8))
        some.add(listen(2, "b"))
        failed("busy") { listen(3, "c") }
        some.last().close()
        with_(listen(3, "c")) { c -> assertTrue(c.next().isNotEmpty(), "the one that only lingers gives its place") }
        for (l in some) {
            l.close()
            l.close()  // twice is once
        }
        assertEqual(some[0].line._listeners, 0)
    }

    @Test fun test_who_is_slow_loses_sound_and_holds_nobody_up() {
        val line = radiorelay.Line(1, LIVE, "audio/mpeg", 128)
        val slow = radiorelay.Listener(line); val quick = radiorelay.Listener(line)
        line._add(times(4, mp3()))
        assertEqual(Pair(len(slow.next()), len(quick.next())), Pair(4 * 417, 4 * 417))
        for (n in 0 until 400) {
            line._add(bytes(listOf(n % 250)) + ByteArray(999))
            assertEqual(quick.next().at(0), n % 250)
        }
        assertLessEqual(line._size, line.most)
        assertEqual(slow.next().at(0), line._pieces[0].at(0), "the oldest that is here")
        assertEqual(slow.next().at(0), line._pieces[1].at(0))
        line.ended = true
        assertEqual(slow.next(), b(""))
    }

    @Test fun test_a_title_every_few_seconds_at_most() {
        val line = radiorelay.Line(1, LIVE, "audio/mpeg", 128); var now = 1000.0
        patch(time, "monotonic", { now }) {
            for ((at, said, title) in listOf(Triple(0.0, "a", "a"), Triple(1.0, "b", "a"), Triple(4.9, "c", "a"), Triple(5.1, "c", "c"), Triple(20.0, "", ""))) {
                now = 1000.0 + at
                line._tell(said)
                assertEqual(line.title, title, at)
            }
        }
    }
}
