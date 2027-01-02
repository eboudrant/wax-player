/** What plays, sent when it changes: server/events.py and GET /api/events. */
package test_events

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

class Gone(words: String = "") : Exception(words)


class EventsTest : TestCase() {
    /** The times something was sent at. `states`: what changes, by the second it changes at. */
    fun sent(states: Map<Int, Dict>, until: Double, every: Double = 10.0): List<Any?> {
        val clock = mutableListOf(0.0); val state = dictOf("playing" to true, "position" to 0.0, "title" to "One", "sleep" to null); val out = mutableListOf<Any?>()
        val started = mutableListOf(0.0, 0.0)  // the place in the track, and since when

        fun look(): Dict {
            val new = states.entries.firstOrNull { (at, _) -> eq(at, clock[0]) }?.value
            if (new != null) {
                state.putAll(new)
                val place = new.num("position", started[0] + clock[0] - started[1])
                started[0] = place; started[1] = clock[0]
            }
            state["position"] = started[0] + (if (truthy(state["playing"])) clock[0] - started[1] else 0.0)
            state["server_time"] = clock[0]
            return state.toMutableMap()
        }

        fun wait(seconds: Double) {
            clock[0] += seconds
            if (clock[0] > until) {
                throw Gone()
            }
        }

        assertRaises<Gone> {
            events.stream(::look, { b -> out.add(Pair(clock[0], json.loads(b.removeprefix(b("data: "))))) }, every, { clock[0] }, ::wait)
        }
        return out.map { (at, _) -> at }
    }

    @Test fun test_one_at_once_then_one_from_time_to_time() {
        assertEqual(sent(mapOf(), 25.0), listOf(0, 10, 20))
    }

    @Test fun test_a_change_is_sent_when_it_is_seen() {
        assertEqual(sent(mutableMapOf(3 to dictOf("title" to "Two"), 4 to dictOf("playing" to false)), 12.0), listOf(0, 3, 4))
    }

    @Test fun test_a_seek_is_sent_and_the_time_that_passes_is_not() {
        assertEqual(sent(mutableMapOf(3 to dictOf("position" to 90.0), 5 to dictOf("position" to 92.5)), 9.0), listOf(0, 3))
    }

    @Test fun test_the_sleep_timer_is_not_sent_every_second() {
        fun left(n: Any?, after: Any? = null): Dict {
            return dictOf("sleep" to dictOf("after" to after, "left" to n))
        }

        val states = mutableMapOf(2 to left(60), 3 to left(59), 4 to left(null, "album"), 5 to dictOf("sleep" to null))
        assertEqual(sent(states, 9.0), listOf(0, 2, 4, 5))
    }

    @Test fun test_the_precise_position_is_sent_as_it_gets_known() {
        val spreads = listOf(null, 0.9, 0.45, 0.4, 0.15, 0.12, 0.06, 0.05, 0.05)
        val states = spreads.withIndex().associate { (n, spread) -> n + 1 to dictOf("clock" to (if (truthy(spread)) dictOf("position" to 0, "at" to 0, "spread" to spread) else spread)) }.toMutableMap()
        assertEqual(sent(states, 9.5), listOf(0, 2, 3, 5, 7))
    }

    @Test fun test_how_often_an_app_may_ask_for() {
        assertEqual(listOf("", "30", "1", "999", "9999999", "-3", "x").map { x -> events.seconds(x) }, listOf(10, 30, 5, 60, 10, 10, 10))
    }
}


open class RouteTest : TestCase() {
    lateinit var httpd: http.server.ThreadingHTTPServer
    lateinit var zone: player.Player
    lateinit var state: Dict

    override fun setUp() {
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)  // its daemonThreads is true already
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        zone = player.Player(poll = false)
        state = dictOf("playing" to false, "position" to 0, "title" to "Ágætis")
        for (p in listOf(patcher(zone, "glance", { state.toMutableMap() }), patcher(player, "zoneFor", returnValue = zone), patcher(events, "LOOK", 0.01))) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    override fun tearDown() {
        httpd.shutdown()
        httpd.serverClose()
    }

    open fun listen(): Pair<http.client.HTTPConnection, http.client.HTTPResponse> {
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 5)
        c.request("GET", "/api/events?every=30", headers = dictOf("X-Wax-Client" to "phone-0001"))
        return Pair(c, c.getresponse())
    }

    open fun event(r: http.client.HTTPResponse): Dict {
        val line = r.readline()
        assertEqual(r.readline(), b("\n"))
        return json.loads(line.removeprefix(b("data: "))) as Dict
    }

    open fun waitFor(n: Int) {
        for (_ in 0 until 300) {
            if (events._open == n) {
                return
            }
            threading.Event().wait(0.01)
        }
        fail("${events._open} connections counted, not $n")
    }

    @Test fun test_the_state_then_each_change_until_the_app_hangs_up() {
        val (c, r) = listen()
        assertEqual(Pair(r.status, r.getheader("Content-Type")), Pair(200, "text/event-stream; charset=utf-8"))
        assertEqual(event(r)["title"], "Ágætis")
        state["title"] = "Two"
        assertEqual(event(r)["title"], "Two")
        waitFor(1)
        r.close()
        c.close()
        for (n in 0 until 200) {  // the server notices when it writes
            state["title"] = str(n)
            if (events._open == 0) {
                break
            }
            threading.Event().wait(0.01)
        }
        waitFor(0)
    }

    @Test fun test_one_too_many_is_refused() {
        patch(events, "MOST", 0) {
            val (_, r) = listen()
            assertEqual(r.status, 503)
        }
        assertEqual(events._open, 0)
    }
}
