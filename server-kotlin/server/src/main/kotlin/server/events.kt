package server

import base.*
import kotlin.math.abs

/** What plays, sent when it changes (GET /api/events), so that a client does not ask every second.
 *
 * One connection stays open and carries server-sent events: "data: <the answer of /api/player>" and an empty line. The first one comes at
 * once, then one for each change, and one after `every` seconds without a change: the client corrects its place in the track, and knows that the
 * server is still there. The place itself, which moves all the time, is only sent early when it is not where it should be (a seek). */
object events {
    var LOOK = 0.5  // seconds between two looks; the device itself is asked every second (player.POLL_SECONDS)
    val EVERY = 10; val SHORTEST = 5; var LONGEST = 60
    var MOST = 40  // connections open at once: each one has a thread. One too many is refused, and the client asks as before
    val MOVED = 2.0  // seconds from where the track should be: somebody moved in it
    val MOVING = mutableSetOf("position", "clock", "server_time", "sleep")
    val CLOCK_KNOWN = listOf(0.5, 0.2, 0.1)  // seconds: the precise position is sent again when it is known this well

    var _open = 0
    val _lock = threading.Lock()

    fun enter(): Boolean {
        _lock.hold {
            if (_open >= MOST) {
                return false
            }
            _open += 1
            return true
        }
    }

    fun leave() {
        _lock.hold {
            _open -= 1
        }
    }

    fun seconds(asked: String): Int {
        return if (asked.isdecimal() && len(asked) < 4) minOf(LONGEST, maxOf(SHORTEST, int(asked))) else EVERY
    }

    /** The part of the state that does not move by itself. */
    fun _still(state: Dict): Dict {
        val still = state.filter { (k, _) -> k !in MOVING }.toMutableMap()
        val clock = state.dictOrNull("clock")
        if (!clock.isNullOrEmpty()) {  // better known with each look at the device: the needles of the meters wait for it
            still["clock"] = CLOCK_KNOWN.count { known -> clock.num("spread", 0.0) <= known }
        }
        val sleep = state.dictOrNull("sleep")
        if (!sleep.isNullOrEmpty()) {  // counting down, or after the track or the album
            still["sleep"] = if (sleep["left"] != null) "timed" else sleep["after"]
        }
        return still
    }

    /** Until `write` raises: the client is gone. */
    fun stream(state: () -> Dict, write: (ByteArray) -> Unit, every: Double = EVERY.toDouble(), now: () -> Double = { time.monotonic() }, wait: (Double) -> Unit = { time.sleep(it) }) {
        var last: Dict? = null; var sent = 0.0; var place = 0.0
        while (true) {
            val s = state()
            val still = _still(s); val at = now(); val position = s.numOrNull("position") or { 0.0 }
            val expected = place + (if (truthy(s["playing"])) at - sent else 0.0)
            if (!eq(still, last) || at - sent >= every || abs(position - expected) > MOVED) {
                write(b("data: ") + json.dumps(s, ensureAscii = false).encode() + b("\n\n"))
                last = still; sent = at; place = position
            }
            wait(LOOK)
        }
    }
}
