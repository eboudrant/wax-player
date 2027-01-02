/** Timing calibration of the VU meters (server/calibrate.py): the click file, the delay from taps, and the music given
 * back afterwards, on a simulated device. */
package test_calibration

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

/** A renderer whose position runs with real time once playing, reported to the millisecond. */
class ClockRenderer(udn: String) : ScriptedRenderer(udn = udn) {
    @Volatile var playStarted: Double = 0.0

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action == "Play") {
            playStarted = time.time()
        }
        if (action == "GetPositionInfo" && transport == "PLAYING" && "calibration" in uri) {
            val pos = time.time() - playStarted
            calls.add(action)
            return mutableMapOf("TrackURI" to uri, "RelTime" to "0:00:${f(pos, "06.3f")}", "TrackDuration" to "0:00:21")
        }
        return super.call(serviceType, action, *args)
    }
}


class ClicksTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        saved = config.DATA_DIR
        config.DATA_DIR = Path(tmp.name)
    }

    override fun tearDown() {
        config.DATA_DIR = saved
        tmp.cleanup()
    }

    @Test fun test_the_click_file() {
        val f = calibrate.clickFile()
        var frames = ByteArray(0)
        with_(wave.open(str(f))) { w ->
            assertEqual(Triple(w.getnchannels(), w.getsampwidth(), w.getframerate()), Triple(2, 2, calibrate.RATE))
            assertEqual(w.getnframes(), calibrate.LENGTH * calibrate.RATE)
            frames = w.readframes(w.getnframes())
        }
        val samples = (0 until len(frames) step 4).map { i -> int.fromBytes(frames.cut(i, i + 2), "little", signed = true) }
        val first = samples.indexOfFirst { truthy(it) }
        assertEqual(first, calibrate.LEAD * calibrate.RATE + 1, "quiet, then the first click right on the second")
        assertTrue(samples.subList((calibrate.LEAD + 15) * calibrate.RATE, (calibrate.LEAD + 15) * calibrate.RATE + 100).any { truthy(it) }, "the last click")
        assertEqual(calibrate.clickFile(), f, "made once")
    }

    @Test fun test_some_that_want_it_at_once() {
        val made = sharedList<Any?>(); val got = sharedList<Any?>(); val real = original(calibrate, "_makeClicks")

        fun make(dest: Path) {
            made.add(dest)
            time.sleep(0.05)  // the others are here by now
            real(dest)
        }

        patch(calibrate, "_makeClicks", ::make) {
            val threads = (0 until 4).map { threading.Thread(target = { got.add(calibrate.clickFile().exists()) }) }
            for (t in threads) {
                t.start()
            }
            for (t in threads) {
                t.join()
            }
        }
        assertEqual(Pair(made.size, got.toList()), Pair(1, listOf(true, true, true, true)))
    }
}


class DelayTest : TestCase() {
    @Test fun test_taps_along_the_beat_give_the_delay() {
        val rnd = random.Random(5)
        val start = 1000.0
        val taps = calibrate.CLICK_TIMES.map { c -> start + c + 0.18 + rnd.gauss(0.0, 0.025) }
        val res = calibrate.summary(calibrate.delays(taps, start))
        assertAlmostEqual(res["delay_ms"] as Number, 180, delta = 20)
        assertEqual(res["taps"], len(taps) - calibrate.SETTLE_TAPS, "the first taps find the rhythm")
        assertTrue(res["ok"])
    }

    @Test fun test_irregular_or_too_few_taps_are_not_trusted() {
        val rnd = random.Random(1)
        val start = 0.0
        val wild = calibrate.CLICK_TIMES.map { c -> start + c + rnd.uniform(-0.25, 0.6) }
        assertFalse(calibrate.summary(calibrate.delays(wild, start))["ok"])
        val few = calibrate.CLICK_TIMES.take(7).map { c -> start + c + 0.1 }
        assertFalse(calibrate.summary(calibrate.delays(few, start))["ok"], "3 counted taps")
        assertEqual(calibrate.summary(listOf())["delay_ms"], null)
    }

    @Test fun test_a_stray_tap_does_not_move_the_result() {
        val start = 0.0
        val taps = calibrate.CLICK_TIMES.map { c -> start + c + 0.05 } + listOf(start + 10.65)  // a stray tap between two clicks
        assertEqual(calibrate.summary(calibrate.delays(taps, start))["delay_ms"], 50)
    }
}


/** The parts of a calibration with the player and the device pretended. */
class AloneTest : TestCase() {
    lateinit var dev: Device
    lateinit var call: Mock  // what the device answers
    lateinit var pl: player.Player
    lateinit var goesOnFrom: Mock
    lateinit var clock: Mock  // the place that the player's clock knows
    lateinit var runs: SharedMap<String, calibrate.Run>

    override fun setUp() {
        dev = Device("http://10.0.0.20/desc.xml", "uuid:alone", "Alone", "Test", "Renderer", "")
        call = mocked(dev, "call", returnValue = mutableMapOf<String, String>())
        pl = player.Player(poll = false)
        pl.device = dev; pl.transport = "STOPPED"
        pl.calibrating = true; pl.userStopped = false  // what has to change is not so already
        mocked(pl, "_baseUrl", returnValue = "http://127.0.0.1:1")
        mocked(pl, "_closeListen")
        goesOnFrom = mocked(pl, "goesOnFrom", returnValue = 0.0)
        clock = mocked(pl.clock, "position")
        runs = sharedMap()
        val patch = patcher(calibrate, "_runs", runs)
        patch.start()
        addCleanup { patch.stop() }
    }

    /** Python's `target.name = mock.Mock(...)`: until the test is over. */
    fun mocked(target: Any, name: String, returnValue: Any? = NOT_GIVEN, sideEffect: Any? = null): Mock {
        val patch = mockPatcher(target, name, returnValue, sideEffect, null)
        addCleanup { patch.stop() }
        return patch.start()
    }

    fun runOf(state: String = "playing"): calibrate.Run {
        val run = calibrate.Run(pl, dictOf("mode" to "", "entry" to null, "at" to 0, "listen" to dictOf())); runs[dev.udn] = run
        run.state = state
        return run
    }

    /** What comes of `run.done`; its `wait` is given back. */
    fun done(run: calibrate.Run, isSet: List<Boolean>? = null): Mock {
        if (isSet == null) mocked(run.done, "isSet", returnValue = false) else mocked(run.done, "isSet", sideEffect = isSet)
        return mocked(run.done, "wait")
    }

    @Test fun test_taps_outside_the_clicks_do_not_count() {
        val settle = List(calibrate.SETTLE_TAPS) { 0.0 }
        assertEqual(calibrate.delays(settle + listOf(1.0, calibrate.LEAD + calibrate.CLICKS + 2.0), 0.0), listOf<Any?>())
    }

    @Test fun test_what_is_given_back_afterwards() {
        for ((change, mode, want) in listOf(
            Triple("external", "", null),
            Triple("index", "", null),
            Triple("STOPPED", "", 7),
            Triple("TRANSITIONING", "play", 7),
        )) {
            subTest(change) {
                pl.queue = sharedList(player.Entry(7, 1)); pl.index = 0; pl.external = false; pl.transport = "PLAYING"
                when (change) {
                    "external" -> pl.external = true
                    "index" -> pl.index = -1
                    else -> pl.transport = change
                }
                pl.position = 10.0; goesOnFrom.returnValue = pl.position
                clock.returnValue = null
                val got = calibrate._savedState(pl)
                assertEqual(Triple(got["mode"], got["entry"], got["at"]), Triple(mode, want, 10.0))
            }
        }
        clock.returnValue = 10.8
        assertEqual(calibrate._savedState(pl)["at"], 10.8, "the closer place, when the clock knows it")
    }

    @Test fun test_a_place_it_will_go_on_from_is_kept_over_the_clock() {
        pl.queue = sharedList(player.Entry(7, 1)); pl.index = 0; pl.transport = "PLAYING"; pl.position = 10.0
        goesOnFrom.returnValue = 90.0  // a jump the device has not told yet
        clock.returnValue = 10.8
        assertEqual(calibrate._savedState(pl)["at"], 90.0)
    }

    @Test fun test_once_one_ended_the_device_can_be_calibrated_again() {
        val old = runOf("done")
        val res: Dict
        patch(calibrate, "clickFile") { patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) {
            res = calibrate.start(pl)
        } }
        assertNotEqual(res["token"], old.token)
        assertEqual(res["state"], "playing")
    }

    @Test fun test_a_paused_track_that_left_the_queue_is_not_loaded() {
        val run = runOf()
        run.saved = dictOf("mode" to "pause", "entry" to 3, "at" to 9.0, "listen" to dictOf())
        calibrate._restore(run)
        assertEqual(call.callArgsList.map { c -> c.args[1] }, listOf("Stop"))
        assertEqual(Pair(pl.transport, pl.userStopped), Pair("STOPPED", true))
    }

    @Test fun test_a_device_slow_to_start_is_not_taken_for_stopped() {
        val run = runOf()
        run.started = 1000.0
        run.clock.observe("clicks", 1.0, 999.0, 0.01)
        val wait = done(run, isSet = listOf(false, true))
        call.returnValue = mutableMapOf("CurrentTransportState" to "TRANSITIONING", "RelTime" to "0:00:00")
        patch(time, "time", returnValue = 1001.0) { patch(calibrate, "_restore") {
            calibrate._follow(run)
        } }
        wait.assertCalledOnce()
    }

    @Test fun test_not_while_a_device_test_runs() {
        pl.testing = true
        assertRaisesRegex<ValueError>("device test") {
            calibrate.start(pl)
        }
        assertEqual(runs, dictOf())
        call.assertNotCalled()
    }

    @Test fun test_clicks_that_cannot_be_played_give_the_music_back() {
        call.sideEffect = UpnpError("refused")
        patch(calibrate, "clickFile") { patch(calibrate, "_restore") { restore ->
            assertRaisesRegex<UpnpError>("could not play the clicks: refused") {
                calibrate.start(pl)
            }
            val run = restore.callArgs.args[0] as calibrate.Run
            assertEqual(Pair(run.state, run.error), Pair("error", "refused"))
        } }
    }

    /** `_follow` with the device's answers and the time of day given; how often it looked. */
    fun follow(times: () -> Double, positions: List<String>, state: String = "PLAYING"): Pair<calibrate.Run, Int> {
        val run = runOf()
        run.started = 1000.0
        done(run, isSet = List(len(positions)) { false } + listOf(true))
        val left = positions.toMutableList()

        fun call(a: List<Any?>): Any? {
            if (a[1] == "GetTransportInfo") {
                return mutableMapOf("CurrentTransportState" to state)
            }
            return mutableMapOf("RelTime" to left.removeAt(0))
        }

        this.call.sideEffect = every(::call)
        patch(time, "time", sideEffect = times) { patch(calibrate, "_restore") { restore ->
            calibrate._follow(run)
            restore.assertCalledOnceWith(run)
        } }
        return Pair(run, len(positions) - len(left))
    }

    @Test fun test_it_ends_with_the_clicks() {
        val (_, looked) = follow({ 1001.0 }, listOf("0:00:21", "0:00:21"))
        assertEqual(looked, 1)
    }

    @Test fun test_it_ends_when_the_device_is_stopped_after_it_played() {
        val run = runOf()
        run.started = 1000.0
        run.clock.observe("clicks", 5.0, 1000.0, 0.01)
        val wait = done(run)
        call.returnValue = mutableMapOf("CurrentTransportState" to "STOPPED", "RelTime" to "0:00:05")
        patch(time, "time", returnValue = 1005.0) { patch(calibrate, "_restore") {
            calibrate._follow(run)
        } }
        wait.assertNotCalled()
    }

    @Test fun test_a_device_that_never_plays_is_not_followed_for_ever() {
        val clock = listOf(1001.0, 1001.0, 1001.0, 1100.0).iterator()
        val (_, looked) = follow({ next(clock) }, listOf("0:00:00", "0:00:00"), "STOPPED")
        assertEqual(looked, 1)
    }

    @Test fun test_a_browser_is_timed_by_what_its_page_says() {
        val page = browser.BrowserDevice("alone", "A page")
        page.transport = "PLAYING"; page.reportedAt = 1000.0
        val call = mocked(page, "call")
        pl.device = page
        val run = runOf()
        run.started = 1000.0; page.position = calibrate.LENGTH.toDouble()
        patch(browser, "isBrowser", returnValue = true) { patch(time, "time", returnValue = 1001.0) { patch(calibrate, "_restore") {
            calibrate._follow(run)
        } } }
        call.assertNotCalled()
        assertAlmostEqual(run.clock.position(1000.0)!!, calibrate.LENGTH, delta = 0.6, msg = "the time the page reported")
    }

    @Test fun test_a_device_that_stops_answering_is_told() {
        val run = runOf()
        call.sideEffect = UpnpError("gone")
        patch(calibrate, "_restore") { restore ->
            calibrate._follow(run)
            assertEqual(run.error, "gone")
            restore.assertCalledOnceWith(run)
        }
    }

    @Test fun test_a_tap_after_the_end_is_not_counted() {
        val run = runOf("done")
        calibrate.tap(pl, run.token, time.time())
        assertEqual(run.taps, listOf<Any?>())
    }

    @Test fun test_nothing_is_saved_without_a_delay() {
        val run = runOf()
        patch(renderers, "setMeterSettings") { kept ->
            assertRaisesRegex<ValueError>("no delay measured") {
                calibrate.save(pl, run.token)
            }
            kept.assertNotCalled()
        }
    }

    @Test fun test_only_the_calibration_of_this_device_with_its_token() {
        val run = runOf()
        assertEqual(calibrate.status(this.pl, run.token)["token"], run.token)
        for ((pl, token) in listOf(Pair(this.pl, "x"), Pair(player.Player(poll = false), run.token))) {
            assertRaisesRegex<ValueError>("no such calibration") {
                calibrate.status(pl, token)
            }
        }
    }

    @Test fun test_it_is_given_back_once() {
        val run = runOf("done")
        calibrate._restore(run)
        assertTrue(run.ended.isSet())
        call.assertNotCalled()
    }

    @Test fun test_without_a_device_nothing_is_sent_and_the_player_is_free() {
        val run = runOf()
        pl.device = null
        calibrate._restore(run)
        assertEqual(listOf(run.state, pl.calibrating, pl.transport, pl.userStopped), listOf("done", false, "STOPPED", true))
    }

    @Test fun test_errors_of_the_device_while_it_is_given_back() {
        val run = runOf()
        run.saved = dictOf("mode" to "pause", "entry" to 3, "at" to 9.0, "listen" to dictOf())
        pl.queue = sharedList(player.Entry(3, 1)); mocked(pl, "_item", returnValue = Pair("u", "m"))
        call.sideEffect = UpnpError("no answer")
        calibrate._restore(run)
        assertEqual(Triple(run.state, pl.error, pl.calibrating), Triple("done", "no answer", false))
    }
}


class RunTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: List<Any?>
    lateinit var dev: ClockRenderer
    lateinit var pl: player.Player
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = listOf(renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST)
        renderers.SETTINGS_FILE = root / "settings.json"; player.POLL_SECONDS = 3600.0; config.DATA_DIR = root; config.PUBLIC_HOST = "127.0.0.1"
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in listOf(1, 2)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        dev = ClockRenderer(udn = "uuid:clock")
        streammagic._known[dev.udn] = false
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        pl = player.Player(poll = false, udn = dev.udn)
        pl.select(dev.udn)
        pl.playTracks(listOf(1L, 2L), 0)
        dev.rel = 37
        pl._poll()  // playing track 1 at 0:37
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.remove(dev.udn)
        }
        calibrate._runs.clear()
        renderers.SETTINGS_FILE = saved[0] as Path; player.POLL_SECONDS = saved[1] as Double; config.DATA_DIR = saved[2] as Path; config.PUBLIC_HOST = saved[3] as String
        tmp.cleanup()
    }

    fun calibrate(delay: Double = 0.2): Dict {
        var res = calibrate.start(pl)
        assertTrue(pl.calibrating, "the player leaves the device alone")
        assertTrue(dev.uri.endsWith("/calibration/clicks.wav"))
        assertRaises<ValueError> {
            calibrate.start(pl)  // one at a time
        }
        val run = calibrate._runs[dev.udn]!!
        for (x in 0 until 80) {  // a few readings: the position is known to the millisecond here
            if (run.clock.spread() != null && run.clock.spread()!! < 0.01) {
                break
            }
            time.sleep(0.05)
        }
        for (c in calibrate.CLICK_TIMES) {  // the listener's taps, on the server's clock
            res = calibrate.tap(pl, res["token"] as String, dev.playStarted + c + delay)
        }
        return calibrate.finish(pl, res["token"] as String)
    }

    @Test fun test_measures_and_gives_the_music_back_playing() {
        dev.calls.clear()
        val res = calibrate(0.2)
        assertEqual(res["state"], "done")
        assertAlmostEqual(res["delay_ms"] as Number, 200, delta = 30)
        assertTrue(res["ok"])
        assertFalse(pl.calibrating)
        assertIn("/media/1.flac", dev.uri, "the track that played comes back")
        assertEqual(dev.transport, "PLAYING")
        assertEqual(pl.index, 0)
        val saved = calibrate.save(pl, res["token"] as String)
        assertEqual(renderers.meterSettings(dev.udn)["delay_ms"], saved["delay_ms"])
    }

    @Test fun test_paused_music_comes_back_paused() {
        dev.transport = "PAUSED_PLAYBACK"
        pl._poll()
        calibrate()
        assertIn("/media/1.flac", dev.uri)
        assertEqual(dev.transport, "STOPPED", "loaded, not playing: Play resumes it")
        assertEqual(pl.transport, "STOPPED")
    }

    @Test fun test_nothing_playing_stays_quiet() {
        pl.stop()
        dev.transport = "STOPPED"
        pl._poll()
        calibrate()
        assertTrue(dev.uri.endsWith("/calibration/clicks.wav"), "nothing put back")
        assertEqual(dev.transport, "STOPPED")
    }

    @Test fun test_the_listen_goes_on_and_counts_once() {
        pl.listened = 150.0; pl.counted = true  // already counted as a play
        val entry = pl.listenEntry
        calibrate()
        assertEqual(Triple(pl.listenEntry, pl.listened, pl.counted), Triple(entry, 150.0, true))
    }

    @Test fun test_taps_must_be_now() {
        val token = calibrate.start(pl)["token"]
        for (bad in listOf(float("nan"), float("inf"), time.time() - 3600)) {
            assertRaises<ValueError> {
                calibrate.tap(pl, token as String, bad)
            }
        }
        assertEqual(calibrate.finish(pl, token as String)["state"], "done", "finish waits for the music to be back")
    }

    @Test fun test_unknown_token() {
        assertRaises<ValueError> {
            calibrate.tap(pl, "nope", 0.0)
        }
    }

    @Test fun test_whatever_fails_the_device_takes_commands_again() {
        calibrate.start(pl)
        val run = calibrate._runs[dev.udn]!!
        patch(threading, "excepthook") { patch(pl, "_playAt", sideEffect = RuntimeError("no")) {
            patchDict(run.saved, mapOf("mode" to "play", "entry" to pl.queue[0].entry)) {
                run.done.set()
                assertTrue(run.ended.wait(10))
            }
        } }
        assertEqual(Triple(pl.calibrating, run.state, run.error), Triple(false, "error", "no"))
    }
}
