/** The line in the server's log for each pause and play (server/pausetimes.py). */
package test_pause_times

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.pausetimes.PauseTimes
import server.upnp.*
import server.upnp.device.UpnpError
import testing.*

open class LineTest : TestCase() {
    lateinit var t: PauseTimes
    @Volatile var now: Double = 0.0

    override fun setUp() {
        t = PauseTimes()
        now = 100.0
        val p = patcher(time, "monotonic", { now })
        p.start()
        addCleanup { p.stop() }
    }

    fun lines(do_: () -> Unit): List<String> {
        val out = io.StringIO()
        redirectStdout(out) {
            do_()
        }
        return out.getvalue().splitlines().map { x -> re.sub("""^  \d\d:\d\d:\d\d """, "", x) }
    }

    @Test fun test_a_pause() {
        fun do_() {
            t.client("pause") {
                now += 0.4
                t.waited()
                t.command(1)
                t.step("sent")
                t.seen(false, now)  // a poll from before the device took it
                now += 0.3
                t.step("taken")
            }
            now += 0.5
            t.seen(true, now)
            now += 1.0
            t.seen(false, now)
            t.seen(false, now)
        }

        assertEqual(lines(::do_), listOf("pause: waited 0.40 s for the player, sent at 0.40 s, taken at 0.70 s, the device says so at 2.20 s"))
    }

    @Test fun test_refused_first_replaced_failed_and_never_said() {
        fun do_() {
            t.client("resume") {
                t.command(1)
                t.step("sent")
                t.refused()
                t.step("sent")
                t.refused()
                t.step("taken")
            }
            suppress<UpnpError> { t.client("pause") {
                t.command(2)
                t.step("sent")
                t.refused()
                throw UpnpError("no")
            } }
            t.client("pause") {
                t.command(3)
                t.step("taken")
            }
            now += pausetimes.GIVE_UP + 1
            t.seen(true, now)
        }

        assertEqual(lines(::do_),
            listOf(
                "play: sent at 0.00 s, taken at 0.00 s, refused 2 times, then another command came",
                "pause: sent at 0.00 s, refused once, not done",
                "pause: taken at 0.00 s, the device does not say so after 15 s",
            ),
        )
    }

    /** The first is taken, or fails, while the second waits: that is not the second one's. */
    @Test fun test_two_pauses_that_cross() {
        for (fails in listOf(false, true)) {
            subTest("fails" to fails) {
                cross(fails)
            }
        }
    }

    fun cross(fails: Boolean) {
        val came = threading.Event()
        lateinit var first: threading.Thread
        lateinit var other: threading.Thread

        fun second() {
            t.client("pause") {
                t.command(2)
                came.set()
                first.join()
                now += 0.5
                t.step("taken")
            }
        }

        fun doFirst() {
            suppress<UpnpError> { t.client("pause") {
                t.command(1)
                t.step("sent")
                other.start()
                came.wait()
                now += 0.7
                t.refused()
                t.step("taken")
                if (fails) {
                    throw UpnpError("no")
                }
            } }
        }

        first = threading.Thread(target = { doFirst() }); other = threading.Thread(target = { second() })

        fun do_() {
            first.start()
            first.join()
            other.join()
            t.seen(false, now)
        }

        assertEqual(lines(::do_), listOf("pause: sent at 0.00 s, then another command came", "pause: taken at 1.20 s, the device says so at 1.20 s"))
    }

    @Test fun test_the_hour_is_when_it_came() {
        val out = io.StringIO()
        var came = ""
        redirectStdout(out) { patch(time, "time", { now }) {
            t.client("pause") {
                t.command(1)
                came = time.strftime("%H:%M:%S", time.localtime(now))
            }
            now += 3600.0
            t.command(2)  // a stop, or a new track
        } }
        assertEqual(out.getvalue(), "  $came pause: then another command came\n")
    }
}


@RunWith(OwnTests::class)  // its pretend device is used here, not its tests
class PlayerLineTest : test_pause_play.PausePlayTest() {
    fun toldLog(do_: () -> Unit): String {
        val out = io.StringIO()
        redirectStdout(out) {
            do_()
        }
        return out.getvalue()
    }

    @Test fun test_a_pause_and_a_play_of_ours() {
        fun do_() {
            for ((name, command) in listOf<Pair<String, () -> Any?>>(Pair("pause", { pl.pause() }), Pair("resume", { pl.resume() }))) {
                pl.times.client(name) {
                    command()
                }
                pl._poll()
            }
        }

        val lines = toldLog(::do_).splitlines()
        assertEqual(len(lines), 2)
        for ((line, name) in lines.zip(listOf("pause", "play"))) {
            assertRegex(line, """^  \d\d:\d\d:\d\d $name: sent at 0\.\d\d s, taken at 0\.\d\d s, the device says so at 0\.\d\d s$""")
            assertNotIn("Song", line)
        }
    }

    @Test fun test_it_waited_for_the_player() {
        val held = threading.Event()

        fun hold() {
            pl.lock.hold {
                held.set()
                time.sleep(0.2)
            }
        }

        fun do_() {
            val t = threading.Thread(target = { hold() })
            t.start()
            held.wait()
            pl.times.client("pause") {
                assertIsNone(pl.tellOther("pause", dictOf()))
                pl.pause()
            }
            pl._poll()
            t.join()
        }

        assertRegex(toldLog(::do_), """pause: waited 0\.[12]\d s for the player, sent at 0\.[12]\d s""")
    }

    @Test fun test_the_radio() {
        radio("play")

        fun do_() {
            pl.times.client("pause") {
                pl.pause()
            }
        }

        assertRegex(toldLog(::do_), "pause: sent at .*, taken at .*, the device says so")
    }

    @Test fun test_other_commands_and_polls_write_nothing() {
        fun do_() {
            pl.times.client("next") { patch(pl, "_playAt", returnValue = dictOf()) {
                pl.next()
            } }
            pl.pause()  // not a client's: the device test, or the sleep timer
            pl._poll()
        }

        assertEqual(toldLog(::do_), "")
    }

    @Test fun test_a_client_that_hung_up_while_the_device_took_it() {
        val h = handler.Handler()
        h.path = "/api/player/pause"; h.headers = http.client.HTTPMessage()
        patcher(h, "readJson", { dictOf() }).start(); patcher(h, "_zone", { pl }).start(); patcher(h, "sendJson", sideEffect = BrokenPipeError()).start()

        fun do_() {
            patch(admins, "anyone", returnValue = true) { assertRaises<BrokenPipeError> {
                h._post()
            } }
            pl._poll()
        }

        assertRegex(toldLog(::do_), """taken at \S+ s, the device says so""")
    }

    @Test fun test_a_failed_one() {
        fun do_() {
            patch(dev, "call", sideEffect = UpnpError("gone")) { assertRaises<UpnpError> { pl.times.client("pause") {
                pl.pause()
            } } }
        }

        assertRegex(toldLog(::do_), """pause: sent at 0\.\d\d s, not done""")
    }

    @Test fun test_a_play_that_gave_way_to_a_stop() {
        fun do_() {
            pl.times.client("resume") { patch(pl, "_command", returnValue = null) {
                pl.resume()
            } }
            pl.stop()
            pl._playAt(1)  // the server by itself, long after
            pl._poll()
        }

        assertRegex(toldLog(::do_), """^  \S+ play: then another command came\n$""")
    }
}


/** A line is about one pause or play of a client: nothing else writes into it. */
@RunWith(OwnTests::class)
class OnlyThisCommandTest : LineTest() {
    @Test fun test_a_command_of_the_server_itself_gets_no_line() {
        fun do_() {
            t.command(1)
            t.step("sent")
            t.waited()
            t.seen(true, now)
        }

        assertEqual(lines(::do_), listOf<Any?>())
    }

    @Test fun test_a_step_counts_the_first_time_only() {
        fun do_() {
            t.client("resume") {
                t.command(1)
                t.command(1)
                t.step("sent")
                now += 1.0
                t.step("sent")
                t.step("taken")
            }
            t.seen(false, now)
            t.seen(true, now)
        }

        assertEqual(lines(::do_), listOf("play: sent at 0.00 s, taken at 1.00 s, the device says so at 1.00 s"))
    }
}
