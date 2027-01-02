package server

import base.*

/** How long a pause or a play takes, one line for each in the server's own log: when it came, how long it waited for the player, when it was
 * sent, when the device took it, and when the device said that it is so. For "the music stops late": is it the server or the device?
 * Only in the log: nothing is sent anywhere, and no title is written. */
object pausetimes {
    val GIVE_UP = 15.0  // seconds without the device saying it: the line is written as it is

    /** The last pause or play of one player. Each command is on the thread of its request, the polls are on another one: a time counts
     * only when it comes from the thread of the command whose line is open. */
    class PauseTimes {
        var _lock = threading.Lock()
        var _mine = threading.local()  // .came, .waited: a client's pause or play on this thread; .number: its command
        var _number = 0  // of the open line, 0: none is open
        var _name = ""; var _hour = ""
        var _came = 0.0
        var _steps: MutableList<String> = mutableListOf()
        var _refused = 0

        /** Around a client's command, from the moment it came. Only a pause or a play gets a line. */
        inline fun <T> client(command: String, block: () -> T): T {
            _mine["name"] = mapOf("pause" to "pause", "resume" to "play").get(command, "")
            _mine["came"] = time.monotonic(); _mine["waited"] = 0.0; _mine["number"] = 0
            try {
                return block()
            } catch (e: Throwable) { if (e is BaseException) throw e
                _lock.hold {
                    if (_open()) {
                        _write("not done")
                    }
                }
                throw e
            } finally {
                _mine["name"] = ""; _mine["number"] = 0
            }
        }

        /** The command has the player now. */
        fun waited() {
            if (_mine.str("name", "").isNotEmpty()) {
                _mine["waited"] = time.monotonic() - _mine.num("came")
            }
        }

        /** A command got its number: the one before is over, and this one gets a line when it is a client's pause or play. */
        fun command(number: Int) {
            _lock.hold {
                if (_number != 0 && number > _number) {
                    _write("then another command came")
                }
                if (_number != 0 || _mine.str("name", "").isEmpty()) {
                    return
                }
                _number = number; _mine["number"] = number
                _name = _mine.str("name"); _came = _mine.num("came"); _refused = 0
                _hour = time.strftime("%H:%M:%S", time.localtime(time.time() - (time.monotonic() - _came)))
                _steps = if (_mine.num("waited") >= 0.01) mutableListOf("waited ${f(_mine.num("waited"), ".2f")} s for the player") else mutableListOf()
            }
        }

        /** Sent, or taken by the device: only the first time counts. */
        fun step(what: String) {
            _lock.hold {
                if (_open() && !_steps.any { s -> s.startsWith("$what ") }) {
                    _steps.add("$what at ${f(time.monotonic() - _came, ".2f")} s")
                }
            }
        }

        fun refused() {
            _lock.hold {
                _refused += if (_open()) 1 else 0
            }
        }

        /** The device's answer to a poll: whether it plays, and when it said so. One from before it took the command says nothing. */
        fun seen(playing: Boolean, at: Double) {
            _lock.hold {
                if (_number == 0 || !_steps.any { s -> s.startsWith("taken ") }) {
                    return
                }
                if (playing == (_name == "play")) {
                    _write("the device says so at ${f(at - _came, ".2f")} s")
                } else if (at - _came > GIVE_UP) {
                    _write("the device does not say so after ${f(GIVE_UP, ".0f")} s")
                }
            }
        }

        fun _open(): Boolean {
            return _number > 0 && _mine.int("number", 0) == _number
        }

        fun _write(end: String) {
            _number = 0
            val tries = if (_refused != 0) listOf(if (_refused == 1) "refused once" else "refused $_refused times") else listOf()
            print("  $_hour $_name: ${", ".join(_steps + tries + end)}", flush = true)
        }
    }
}
