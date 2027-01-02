/** The device test (server/devicetest.py) on a simulated device that plays in (fast) time: a good one, ones that fail in one way
 * each, a wrong answer, a test stopped or left, and the music and the volume given back. */
package test_devicetest

import base.*
import kotlin.math.abs
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.UpnpError
import server.upnp.device.hms
import server.upnp.device.seconds
import test_player_logic.ScriptedRenderer
import testing.*

val FAST = 20.0  // the simulated device's seconds go by this much faster


/** Plays at FAST speed: its position runs, a track ends, the next one follows. `faults` changes one thing. */
class FastRenderer(udn: String, vararg faults: String) : ScriptedRenderer(udn = udn) {
    var faults = faults.toList()
    @Volatile var at = 0.0
    @Volatile var since = 0.0
    @Volatile var length = 0.0
    @Volatile var nextUri = ""
    var levels: MutableList<Int> = sharedList()
    var guard = threading.RLock()

    init {
        level = 40
    }

    fun _length(uri: String): Double {
        val name = uri.split("/").last()
        if (name.startsWith("steady-1")) {
            return testsounds.CUT
        }
        if (name.startsWith("steady-2")) {
            return testsounds.STEADY - testsounds.CUT
        }
        if (name.startsWith("seek")) {
            return testsounds.SEEK_LENGTH
        }
        return if ("/media/" in uri) 200.0 else testsounds.beepsLength(int(name.split("-")[1]))
    }

    /** Where it is now. */
    fun _run() {
        if (transport != "PLAYING") {
            return
        }
        val pos = at + (time.time() - since) * FAST
        if (pos >= length) {
            if (nextUri.isNotEmpty() && "stops" !in faults) {
                uri = nextUri; nextUri = ""
                at = 0.0; since = time.time(); length = _length(uri)
            } else {
                transport = "STOPPED"; at = 0.0
            }
        } else {
            at = pos; since = time.time()
        }
    }

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        val given = args.toMap()
        guard.hold {
            calls.add(action)
            _run()
            if (action == "SetAVTransportURI") {
                if ("no-aiff" in faults && (given["CurrentURI"] as String).endsWith(".aiff")) {
                    throw UpnpError("SetAVTransportURI failed: Illegal MIME-type 714", "714")
                }
                uri = given["CurrentURI"] as String; at = 0.0; transport = "STOPPED"; nextUri = ""
                length = _length(uri)
            } else if (action == "SetNextAVTransportURI") {
                nextUri = given["NextURI"] as String
            } else if (action == "Play") {
                transport = "PLAYING"; since = time.time()
            } else if (action == "Pause" && "no-pause" !in faults) {
                transport = "PAUSED_PLAYBACK"
            } else if (action == "Stop") {
                transport = "STOPPED"
            } else if (action == "Seek" && "no-seek" !in faults) {
                at = seconds(given["Target"] as String).toDouble(); since = time.time()
            } else if (action == "SetVolume") {
                levels.add(int(given["DesiredVolume"]))
                level = int(given["DesiredVolume"])
            } else if (action == "GetVolume") {
                return mutableMapOf("CurrentVolume" to str(level))
            } else if (action == "GetTransportInfo") {
                return mutableMapOf("CurrentTransportState" to transport)
            } else if (action == "GetPositionInfo") {
                return mutableMapOf("TrackURI" to uri, "RelTime" to hms(at), "TrackDuration" to hms(length))
            }
            return mutableMapOf()
        }
    }
}


class SoundsTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val patch = patcher(config, "DATA_DIR", Path(tmp.name))
        patch.start()
        addCleanup { patch.stop() }
    }

    fun samples(f: Path): List<Int> {
        var data = ByteArray(0)
        with_(wave.open(str(f))) { w ->
            data = w.readframes(w.getnframes())
        }
        return (0 until len(data) step 4).map { i -> int.fromBytes(data.cut(i, i + 2), "little", signed = true).toInt() }
    }

    @Test fun test_the_first_part_leaves_time_to_load_the_second() {
        assertGreaterEqual(testsounds.CUT, 15, "the Evo asks for the next track 10 seconds before the end")
    }

    @Test fun test_as_many_beeps_as_asked_and_all_quiet() {
        for (n in testsounds.BEEPS) {
            val s = samples(testsounds.beeps("wav", n))
            assertLessEqual(s.maxOf { abs(it) }, 32767 * testsounds.LEVEL)
            val loud = (0 until len(s) step 441).map { i -> s.subList(i, minOf(i + 441, len(s))).any { v -> abs(v) > 1000 } }  // 10 ms each
            assertEqual((listOf(false) + loud).zip(loud).count { (a, b) -> b && !a }, n)
        }
    }

    @Test fun test_every_format_is_made_once_and_only_those_are_served() {
        skipUnless(shutil.which("ffmpeg") != null, "needs ffmpeg")
        val made = testsounds.FORMATS.keys.map { f -> testsounds.beeps(f, 2) } + (listOf(testsounds.seekTone()) + testsounds.steady().toList())
        for (f in made) {
            assertEqual(testsounds.served(f.name), f)
            assertGreater(f.stat().stSize, 1000)
        }
        assertEqual(testsounds.folder().iterdir().map { p -> p.name }.toList().sorted(), made.map { f -> f.name }.sorted(), "nothing left behind")
        (testsounds.folder() / "other.wav").writeBytes(b("x"))
        for (name in listOf("other.wav", "../library.db", "flac-9-1.flac", "")) {
            assertIsNone(testsounds.served(name))
        }
    }

    @Test fun test_a_sound_that_ffmpeg_cannot_make_is_an_error_and_leaves_nothing() {
        fun ran(returns: Int): Every {
            fun run(command: List<*>): Any? {
                Path(command.last() as String).writeBytes(b("half"))
                return subprocess.CompletedProcess(command, returns, stderr = b("no encoder here"))
            }

            return every { a -> run(a[0] as List<*>) }
        }

        patch(subprocess, "run", sideEffect = ran(1)) { assertRaisesRegex<testsounds.SoundError>("no encoder here") {
            testsounds.beeps("mp3", 2)
        } }
        assertEqual(testsounds.folder().iterdir().toMutableList(), listOf<Any?>(), "neither the half file nor what it was made from")
        for (broken in listOf(FileNotFoundError(null, "ffmpeg"), subprocess.TimeoutExpired("ffmpeg", 60))) {
            subTest(repr(broken)) { patch(subprocess, "run", sideEffect = broken) {
                assertRaisesRegex<testsounds.SoundError>("did not run") {
                    testsounds.beeps("mp3", 2)
                }
                assertEqual(testsounds.folder().iterdir().toMutableList(), listOf<Any?>())
            } }
        }
    }

    @Test fun test_a_half_that_is_missing_has_both_made_again_from_one_tone() {
        val second: Path
        patch(testsounds, "_convert", { wav: Any?, dest: Any?, args: Any? -> (dest as Path).writeBytes((wav as Path).readBytes()) }) {
            val (first, second_) = testsounds.steady(); second = second_
            second.unlink()
            assertEqual(testsounds.steady(), Pair(first, second))
        }
        assertTrue(second.exists())
    }

    @Test fun test_the_two_halves_are_made_once_and_a_name_without_a_file_is_not_served() {
        val first: Path
        patch(testsounds, "_convert", { wav: Any?, dest: Any?, args: Any? -> (dest as Path).writeBytes((wav as Path).readBytes()) }) {
            val (first_, second) = testsounds.steady(); first = first_
            patch(testsounds, "_tone", sideEffect = AssertionError("made again")) {
                assertEqual(testsounds.steady(), Pair(first, second))
            }
        }
        assertIsNone(testsounds.served("seek-${testsounds.MAKE}.flac"), "a name of ours, but not made yet")
        assertEqual(testsounds.served(first.name), first)
    }
}


class VerdictTest : TestCase() {
    val GOOD = devicetest.STEPS.associate { s -> s to "ok" }.toMutableMap()
    val CAN = dictOf("formats" to mutableListOf("flac", "mp3", "wav", "aiff"))

    fun of(vararg changes: Pair<String, String>, can: Dict? = null): String {
        return devicetest.verdict(GOOD + changes, can ?: CAN)
    }

    @Test fun test_verdicts() {
        assertEqual(of(), "pass")
        assertEqual(of("gapless" to "gap", "volume" to "off", "standby" to "no", "screen" to "no"), "pass", "written down, not a failure")
        assertEqual(of("standby" to "skipped", "gapless" to "no"), "pass")
        assertEqual(of("aiff" to "failed"), "limits", "it says it plays AIFF")
        assertEqual(of("aiff" to "failed", can = dictOf("formats" to mutableListOf("flac", "mp3", "wav"))), "pass", "it never said so")
        assertEqual(of("wav" to "failed"), "limits")
        assertEqual(of("seek" to "failed"), "limits")
        assertEqual(of("volume" to "failed"), "limits")
        assertEqual(of("pause" to "untested"), "limits")
        for (bad in listOf("flac", "mp3", "stop")) {
            assertEqual(of(bad to "failed"), "problems")
        }
        assertEqual(of("flac" to "untested", "mp3" to "untested"), "problems")
    }
}


typealias There = (String, Double, String) -> Boolean


/** One check at a time, with the device, the sounds and the person all pretended: no ffmpeg and no waiting. */
class Scripted : TestCase() {
    lateinit var root: Path
    lateinit var dev: Device
    lateinit var call: Mock  // what the device answers
    lateinit var pl: player.Player
    lateinit var run_: devicetest.Run
    lateinit var question: Mock

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        for ((target, name, value) in listOf(
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"),
            Triple(devicetest, "TICK", 0.0),
            Triple(devicetest, "PAUSED", 0.0),
            Triple(devicetest, "ASLEEP", 0.0),
            Triple(testsounds, "beeps", { fmt: Any?, n: Any? -> Path("${s(fmt)}-${s(n)}.wav") }),
            Triple(testsounds, "seek_tone", { Path("seek.flac") }),
            Triple(testsounds, "steady", { Pair(Path("steady-1.flac"), Path("steady-2.flac")) }),
            Triple(streammagic, "supported", { _: Any? -> false }),
            Triple(streammagic, "zone", { _: Any? -> dictOf("volume_percent" to null) }),
            Triple(streammagic, "firmware", { _: Any? -> "" }),
            Triple(capabilities, "volume_off", { _: Any? -> "" }),
            Triple(capabilities, "of", { _: Any? -> dictOf("gapless" to true, "formats" to null) }),
        )) {
            patches(target, name, value)
        }
        dev = Device("http://10.0.0.20/desc.xml", "uuid:scripted", "Kitchen", "Test", "Renderer", "")
        call = mocked(dev, "call", returnValue = mutableMapOf<String, String>())
        pl = player.Player(poll = false)
        pl.testing = true; pl.calibrating = true  // as it is while one runs
        mocked(pl, "_baseUrl", returnValue = "http://127.0.0.1:1")
        run_ = devicetest.Run(pl, dev, dictOf())
    }

    /** Python's `self.patch`: until the test is over. */
    fun patches(target: Any, name: String, value: Any?): Any? {
        val patch = patcher(target, camel(name), value)
        patch.start()
        addCleanup { patch.stop() }
        return value
    }

    /** Python's `run_.name = mock.Mock(...)`: until the test is over, or until the next one. */
    fun mocked(target: Any, name: String, returnValue: Any? = NOT_GIVEN, sideEffect: Any? = null): Mock {
        val patch = mockPatcher(target, name, returnValue, sideEffect, null)
        addCleanup { patch.stop() }
        return patch.start()
    }

    /** What each look for a state finds, and what the person says. */
    fun sees(vararg untils: Boolean, answers: List<String> = listOf()) {
        mocked(run_, "until", sideEffect = untils.toList())
        question = mocked(run_, "question", sideEffect = answers)
    }

    fun actions(): List<Any?> {
        return call.callArgsList.map { c -> c.args[1] }
    }

    // ── what the device says ──

    @Test fun test_positions_with_fractions_are_noted() {
        call.sideEffect = every { (_, action) -> if (action == "GetPositionInfo") mutableMapOf("RelTime" to "0:00:01.5") else mutableMapOf() }
        assertEqual(run_.look().second, 1.5)
        assertFalse(run_.wholeSeconds)
    }

    @Test fun test_the_test_goes_on_without_a_picture() {
        var meta: Any? = null
        patch(config, "STATIC_DIR", root) {
            meta = run_._meta(Path("a.wav"), 3.0)
        }
        assertIn("icon-512.png<", meta)
    }

    @Test fun test_no_answer_is_an_empty_one() {
        patch(run_.answered, "wait", returnValue = true) {
            assertEqual(run_.question("screen"), "")
        }
    }

    @Test fun test_nothing_is_asked_of_a_device_after_stop() {
        run_.stopAsked = true
        patch(run_.answered, "wait", returnValue = true) { assertRaises<devicetest.Stopped> {
            run_.question("screen")
        } }
        assertIsNone(run_.ask)
    }

    // ── each check ──

    @Test fun test_a_sound_that_cannot_be_made_is_untested() {
        patch(testsounds, "beeps", sideEffect = testsounds.SoundError("no encoder")) {
            assertEqual(run_.format("mp3"), "untested")
        }
        assertEqual(actions(), listOf<Any?>())
    }

    @Test fun test_a_format_that_is_refused_fails() {
        call.sideEffect = UpnpError("714")
        assertEqual(run_.format("aiff"), "failed")
    }

    @Test fun test_the_right_count_of_a_sound_that_does_not_move_is_no_pass() {
        mocked(run_, "until", returnValue = false)
        patch(random, "choice", returnValue = 3) {
            mocked(run_, "question", returnValue = "3")
            assertEqual(run_.format("wav"), "failed")
        }
    }

    @Test fun test_each_way_a_pause_goes_wrong() {
        val paused = Triple("PAUSED_PLAYBACK", 5.0, "u"); val on = Triple("PLAYING", 5.0, "u")
        for ((why, untils, looks) in listOf(
            Triple("it never plays", listOf(false), listOf<Any?>()),
            Triple("it does not pause", listOf(true, false), listOf<Any?>()),
            Triple("it goes on", listOf(true, true), listOf(paused, on)),
            Triple("its place moves", listOf(true, true), listOf(paused, Triple("PAUSED_PLAYBACK", 9.0, "u"))),
            Triple("it does not go on", listOf(true, true, false), listOf(paused, paused)),
        )) {
            subTest(why) {
                sees(*untils.toBooleanArray())
                mocked(run_, "look", sideEffect = looks)
                assertEqual(run_.pause(), "failed")
                question.assertNotCalled()
            }
        }
    }

    @Test fun test_each_way_a_seek_goes_wrong() {
        mocked(run_, "look", returnValue = Triple("STOPPED", 0.0, ""))
        sees(false)
        assertEqual(run_.seek(), "failed")
        assertNotIn("Seek", actions(), "the tone never played")
        sees(true, false)
        assertEqual(run_.seek(), "failed")
        assertIn("Seek", actions())
    }

    @Test fun test_a_next_track_cannot_be_judged_if_the_first_never_plays_or_ends() {
        for (untils in listOf(listOf(false), listOf(true, false))) {
            subTest(repr(untils)) {
                sees(*untils.toBooleanArray(), answers = listOf("play"))
                assertEqual(run_.next(), Pair("failed", "untested"))
            }
        }
    }

    @Test fun test_a_next_track_that_is_refused_is_written_down_and_played_anyway() {
        fun call(a: List<Any?>): Any? {
            if (a[1] == "SetNextAVTransportURI") {
                throw UpnpError("no")
            }
            return mutableMapOf<String, String>()
        }

        this.call.sideEffect = every(::call)
        for ((starts, want) in listOf(Pair(true, Pair("ok", "failed")), Pair(false, Pair("failed", "failed")))) {
            subTest(repr(starts)) {
                sees(true, true, starts, answers = listOf("play"))
                mocked(run_, "look", returnValue = Triple("STOPPED", 0.0, ""))
                assertEqual(run_.next(), want)
            }
        }
    }

    @Test fun test_a_second_track_that_was_taken_and_stopped_is_played_again() {
        val url = run_._url(Path("steady-2.flac"))
        sees(true, true, true, answers = listOf("play"))
        mocked(run_, "look", returnValue = Triple("STOPPED", 0.0, url))
        assertEqual(run_.next(), Pair("ok", "failed"))
        assertEqual(actions().cut(-2), listOf("SetAVTransportURI", "Play"))
    }

    @Test fun test_the_page_is_told_where_the_volume_went_down() {
        call.returnValue = mutableMapOf("CurrentVolume" to "40")
        sees(true, answers = listOf("yes"))
        mocked(run_, "_level", sideEffect = listOf(40, 28))
        val follow = original(run_, "follow")

        fun playing(a: List<Any?>) {
            follow(*a.toTypedArray())
            mocked(run_, "until", sideEffect = { run_.began = time.monotonic() - 4; true })
        }

        mocked(run_, "follow", sideEffect = every { a -> playing(a) })
        val seen = mutableListOf<Number>()
        patches(run_, "question", { _: Any? -> seen.add(run_.tone["cut"] as Number); "yes" })
        assertEqual(run_.volume(), "ok")
        assertAlmostEqual(seen[0], 4, delta = 1)
    }

    @Test fun test_what_the_person_did_not_hear_fails_the_next_track() {
        sees(true, true, answers = listOf("play", ""))
        mocked(run_, "look", returnValue = Triple("PLAYING", 1.0, run_._url(Path("steady-2.flac"))))
        assertEqual(run_.next(), Pair("failed", "failed"))
    }

    @Test fun test_a_volume_that_cannot_be_tested() {
        for ((why, want) in listOf(Pair("none", "no"), Pair("fixed in the device", "off"))) {
            patch(capabilities, "volumeOff", returnValue = why) {
                assertEqual(run_.volume(), want, why)
            }
        }
        for ((reply, why) in listOf(Pair(mutableMapOf(), "no number"), Pair(mutableMapOf("CurrentVolume" to "3"), "nothing to lower"))) {
            call.returnValue = reply
            assertEqual(run_.volume(), "untested", why)
        }
        call.sideEffect = UpnpError("no")
        assertEqual(run_.volume(), "untested")
        assertNotIn("SetVolume", actions())
        assertFalse(devicetest.leftVolume(dev.udn))
    }

    @Test fun test_the_volume_is_not_touched_when_the_tone_does_not_play() {
        call.returnValue = mutableMapOf("CurrentVolume" to "40")
        sees(false)
        assertEqual(run_.volume(), "untested")
        assertNotIn("SetVolume", actions())
        assertTrue(devicetest.leftVolume(dev.udn), "still noted until the test gives it back")
        run_.volumeBack()
        assertFalse(devicetest.leftVolume(dev.udn))
        assertIsNone(run_.volumeBefore)
    }

    @Test fun test_a_volume_that_does_not_move_fails_whatever_is_heard() {
        call.returnValue = mutableMapOf("CurrentVolume" to "40")
        sees(true, answers = listOf("yes"))
        assertEqual(run_.volume(), "failed")
        assertIsNone(run_.volumeBefore, "given back")
    }

    @Test fun test_a_lower_volume_that_nobody_hears_fails() {
        call.returnValue = mutableMapOf("CurrentVolume" to "40")
        sees(true, answers = listOf("no"))
        mocked(run_, "_level", sideEffect = listOf(40, 28))
        assertEqual(run_.volume(), "failed")
    }

    @Test fun test_a_streamer_says_and_takes_its_volume_its_own_way() {
        patch(streammagic, "zone", returnValue = dictOf("volume_percent" to 55)) {
            assertEqual(run_._level(), 55)
        }
        patch(streammagic, "supported", returnValue = true) { patch(streammagic, "setVolume") { sent ->
            devicetest._setVolume(dev, 12)
            sent.assertCalledOnceWith(dev, 12)
        } }
        assertEqual(actions(), listOf<Any?>())
    }

    @Test fun test_the_screen_as_the_person_saw_it() {
        for ((said, want) in listOf(Pair("yes", "ok"), Pair("no", "failed"), Pair("none", "no"))) {
            mocked(run_, "question", returnValue = said)
            assertEqual(run_.screen(), want)
        }
    }

    fun standby(said: String = "yes", wait: Throwable? = null): Pair<String, List<Any?>> {
        mocked(run_, "question", returnValue = said)
        mocked(run_, "quiet", returnValue = true)
        if (wait != null) {
            mocked(run_, "_wait", sideEffect = wait)
        }
        patch(streammagic, "supported", returnValue = true) { patch(streammagic, "setPower") { power ->
            try {
                return Pair(run_.standby(), power.callArgsList.map { c -> c.args[1] })
            } catch (e: devicetest.Stopped) {
                return Pair("stopped", power.callArgsList.map { c -> c.args[1] })
            }
        } }
    }

    @Test fun test_standby_only_if_the_person_agrees_and_the_device_is_always_woken() {
        assertEqual(standby("no"), Pair("skipped", listOf<Any?>()))
        assertEqual(standby(), Pair("ok", listOf(false, true)))
        assertEqual(standby(wait = devicetest.Stopped()), Pair("stopped", listOf(false, true)))
    }

    @Test fun test_stop_on_its_own_needs_a_sound_to_stop() {
        run_.only = "stop"
        sees(false)
        assertEqual(run_.stops(), "failed")
        assertNotIn("Stop", actions())
        sees(true, false)
        assertEqual(run_.stops(), "failed", "it does not stop when told")
    }

    @Test fun test_a_device_error_is_that_check_failed_and_the_test_goes_on() {
        fun broken(): Nothing {
            throw UpnpError("no answer")
        }

        run_._step("screen", ::broken)
        assertEqual(run_.results["screen"], "failed")
        mocked(run_, "next", sideEffect = { broken() })
        run_._nextStep()
        assertEqual(Pair(run_.results["next"], run_.results["gapless"]), Pair("failed", "untested"))
    }

    // ── what counts as there ──

    /** What each wait of a check takes for "there", in order. */
    fun waitsFor(check: () -> Any?, looks: List<Triple<String, Double, String>> = listOf(Triple("PAUSED_PLAYBACK", 5.0, "")), answers: List<String> = listOf("yes")): List<There> {
        val asked: MutableList<There> = mutableListOf()
        mocked(run_, "until", sideEffect = every { a -> asked.add(a[0] as There) })
        mocked(run_, "question", sideEffect = List(9) { answers }.flatten())
        mocked(run_, "look", sideEffect = List(9) { looks }.flatten())
        check()
        return asked
    }

    fun takes(there: There, yes: List<Pair<String, Double>>, no: List<Pair<String, Double>>) {
        for ((state, at) in yes) {
            assertTrue(there(state, at, ""), Pair(state, at))
        }
        for ((state, at) in no) {
            assertFalse(there(state, at, ""), Pair(state, at))
        }
    }

    @Test fun test_a_format_counts_as_playing_once_its_place_moves() {
        val first = waitsFor({ run_.format("wav") })[0]
        takes(first, listOf(Pair("PLAYING", 0.5)), listOf(Pair("PLAYING", 0.0), Pair("STOPPED", 2.0)))
    }

    @Test fun test_where_a_pause_may_go_on() {
        val (playing, _, resumed) = waitsFor(run_::pause)
        takes(playing, listOf(Pair("PLAYING", 3.0)), listOf(Pair("PLAYING", 2.9), Pair("STOPPED", 9.0)))
        val late = 5.0 + devicetest.STARTS
        takes(resumed, listOf(Pair("PLAYING", 4.0), Pair("PLAYING", late)), listOf(Pair("PLAYING", 3.9), Pair("PLAYING", late + 0.1), Pair("PAUSED_PLAYBACK", 5.0)))
    }

    @Test fun test_where_a_jump_must_land() {
        val (playing, landed) = waitsFor(run_::seek, looks = listOf(Triple("STOPPED", 0.0, "")), answers = listOf("high"))
        takes(playing, listOf(Pair("PLAYING", 1.0)), listOf(Pair("PLAYING", 0.9), Pair("STOPPED", 5.0)))
        val to = testsounds.SEEK_TO + 2.0
        takes(landed, listOf(Pair("PLAYING", to - 1), Pair("PLAYING", to + devicetest.STARTS)),
                   listOf(Pair("PLAYING", to - 2), Pair("PLAYING", to + devicetest.STARTS + 1), Pair("STOPPED", to)))
    }

    @Test fun test_when_the_next_track_and_a_single_sound_count_as_playing() {
        val url = run_._url(Path("steady-2.flac"))
        var (first, _, second) = waitsFor(run_::next, looks = listOf(Triple("STOPPED", 0.0, "")))
        assertTrue(second("PLAYING", 0.0, url))
        assertFalse(second("PLAYING", 1.0, "another"))
        assertFalse(second("STOPPED", 1.0, url))
        takes(first, listOf(Pair("PLAYING", 0.5)), listOf(Pair("PLAYING", 0.0), Pair("STOPPED", 1.0)))
        run_.only = "stop"
        mocked(run_, "quiet", returnValue = true)
        first = waitsFor(run_::stops)[0]
        takes(first, listOf(Pair("PLAYING", 1.0)), listOf(Pair("PLAYING", 0.9), Pair("STOPPED", 5.0)))
    }

    @Test fun test_the_volume_goes_down_only_after_some_seconds_of_the_tone() {
        mocked(run_, "_level", returnValue = 40)
        val first = waitsFor(run_::volume)[0]
        takes(first, listOf(Pair("PLAYING", 3.0)), listOf(Pair("PLAYING", 2.9), Pair("STOPPED", 9.0)))
    }

    // ── the end ──

    @Test fun test_whatever_breaks_the_music_comes_back() {
        mocked(run_, "steps", sideEffect = RuntimeError("boom"))
        mocked(run_, "volumeBack", sideEffect = RuntimeError("no volume"))
        val restore: Mock
        patch(calibrate, "_restore") { m -> restore = m
            run_.go()
        }
        assertEqual(Triple(run_.state, run_.error, run_.ended.isSet()), Triple("error", "boom", true))
        assertIs((restore.callArgs.args[0] as calibrate.Back).pl, pl)
        assertFalse(pl.testing || pl.calibrating)
        assertIsNone(devicetest.last(dev.udn), "a broken test is not kept")
    }

    @Test fun test_a_volume_that_cannot_be_given_back_is_kept_for_later() {
        renderers.saveSettings("devicetest_volume" to dictOf(dev.udn to 40))
        call.sideEffect = UpnpError("off")
        assertFalse(devicetest.giveVolumeBack(dev))
        assertTrue(devicetest.leftVolume(dev.udn))
        run_.volumeBefore = 40
        run_.volumeBack()
        assertEqual(run_.volumeBefore, 40)
    }

    @Test fun test_a_kept_volume_that_cannot_be_is_dropped_and_not_sent() {
        for (bad in listOf(150, -1, "40")) {
            renderers.saveSettings("devicetest_volume" to dictOf(dev.udn to bad))
            assertTrue(devicetest.giveVolumeBack(dev))
            assertFalse(devicetest.leftVolume(dev.udn))
        }
        assertEqual(actions(), listOf<Any?>())
    }

    @Test fun test_with_no_volume_kept_there_is_nothing_to_give_back() {
        assertTrue(devicetest.giveVolumeBack(dev))
        assertEqual(actions(), listOf<Any?>())
    }

    @Test fun test_what_is_kept_of_a_test() {
        run_.wholeSeconds = false
        devicetest.save(run_)
        val kept = devicetest.last(dev.udn)!!
        assertEqual(Triple(kept["formats"], kept["counts"], kept["steps"]["flac"]), Triple(listOf<Any?>(), "fractions", "untested"))
        devicetest.reported("uuid:never")
        renderers.saveSettings("device_tests" to null)
        devicetest.reported("uuid:never")
        assertIsNone(devicetest.last("uuid:never"))
        renderers.saveSettings("device_tests" to "broken")
        assertIsNone(devicetest.last(dev.udn))
    }

    @Test fun test_a_high_rate_failure_counts_for_a_device_that_says_it_plays_flac() {
        val good = dictOf(*devicetest.STEPS.map { s -> s to "ok" }.toTypedArray())
        assertEqual(devicetest.verdict(dictOf(*good.pairs, "hires" to "failed"), dictOf("formats" to mutableListOf("flac"))), "limits")
        assertEqual(devicetest.verdict(dictOf(*good.pairs, "hires" to "failed"), dictOf()), "pass")
    }
}


/** Who may start a test, and who may follow it. */
class StartTest : TestCase() {
    lateinit var dev: Device
    lateinit var pl: player.Player
    lateinit var pollOnce: Mock
    var busy = true
    var kept: Dict? = null

    override fun setUp() {
        dev = Device("http://10.0.0.20/desc.xml", "uuid:start", "Kitchen", "Test", "Renderer", "")
        pl = player.Player(poll = false)
        pl.device = dev; pl.connected = true
        pollOnce = Mock()
        devicetest._runs.clear()
        addCleanup { devicetest._runs.clear() }
        for ((target, name, value) in listOf(
            Triple(pl, "poll_once", pollOnce),
            Triple(pl, "_close_listen", Mock()),
            Triple(pl, "_busy", { busy }),
            Triple(renderers, "get", { udn: Any? -> if ((udn as String).endsWith("start")) dev else null }),
            Triple(sonos, "room_names", { _: Any? -> listOf<String>() }),
            Triple(player, "zone", { _: Any?, _: Any? -> pl }),
            Triple(capabilities, "look", { _: Any? -> null }),
            Triple(devicetest, "last", { _: Any? -> kept }),
        )) {
            val patch = patcher(target, camel(name), value)
            patch.start()
            addCleanup { patch.stop() }
        }
        kept = null
    }

    /** Python's `pl.configure_mock`. */
    fun configure(changes: Map<String, Boolean>) {
        for ((name, value) in changes) {
            when (name) {
                "standby" -> pl.standby = value
                "connected" -> pl.connected = value
                "external" -> pl.external = value
                "_busy" -> busy = value
                else -> fail(name)
            }
        }
    }

    fun refused(why: String, udn: String = "uuid:start", step: String = "") {
        patch(threading, "Thread") { thread ->
            assertRaisesRegex<UpnpError>(why) {
                devicetest.start(udn, step)
            }
            thread.assertNotCalled()
        }
        assertEqual(devicetest._runs, dictOf())
    }

    @Test fun test_only_a_device_of_the_house() {
        refused("not found", "uuid:none")
        patch(renderers, "get", returnValue = dev) {
            refused("not found", "browser:1")
        }
    }

    @Test fun test_a_device_that_cannot_be_tested_now() {
        for ((why, changes) in listOf(
            Pair("asleep", mapOf("standby" to true)),
            Pair("does not answer", mapOf("connected" to false)),
            Pair("another source", mapOf("external" to true, "_busy" to true)),
        )) {
            subTest(why) {
                configure(mapOf("standby" to false, "connected" to true, "external" to false))
                configure(changes)
                refused(why)
            }
        }
    }

    @Test fun test_another_page_that_began_while_the_device_was_asked() {
        fun began() {
            pl.calibrating = true
        }

        pollOnce.sideEffect = ::began
        refused("another page")
    }

    @Test fun test_one_check_again_only_after_a_whole_test_of_this_version() {
        refused("whole test first", step = "seek")
        kept = dictOf("test" to devicetest.TEST + 1)
        refused("whole test first", step = "seek")
    }

    @Test fun test_one_check_again_with_the_same_firmware() {
        kept = dictOf("test" to devicetest.TEST, "app" to config.VERSION, "firmware" to "v1", "steps" to dictOf("flac" to "ok", "seek" to "failed"), "counts" to "fractions")
        val res: Dict
        patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { patch(calibrate, "_savedState", returnValue = dictOf()) {
            patch(streammagic, "firmware", returnValue = "v1") {
                res = devicetest.start(dev.udn, "seek")
            }
        } }
        assertEqual(Pair(res["step"], res["results"]), Pair("seek", dictOf("flac" to "ok")))
        assertFalse(devicetest._runs.getValue(dev.udn).wholeSeconds)
    }

    @Test fun test_a_zone_that_had_another_device_takes_this_one_before_it_is_asked() {
        pl.device = Device("http://10.0.0.21/desc.xml", "uuid:other", "Patio", "Test", "Renderer", "")
        pl.connected = true
        refused("does not answer")
        assertIs(pl.device, dev)
    }

    @Test fun test_one_check_again_of_a_device_that_cannot_play_is_refused_for_that() {
        for ((why, changes) in listOf(Pair("asleep", mapOf("standby" to true)), Pair("does not answer", mapOf("connected" to false)))) {
            configure(mapOf("standby" to false, "connected" to true))
            configure(changes)
            refused(why, step = "seek")  // not "do the whole test first"
        }
    }

    @Test fun test_another_source_that_is_quiet_is_no_reason_to_refuse() {
        configure(mapOf("external" to true, "_busy" to false))
        patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { patch(calibrate, "_savedState", returnValue = dictOf()) {
            assertEqual(devicetest.start(dev.udn)["state"], "running")
        } }
    }

    @Test fun test_only_who_holds_the_token_follows_a_test() {
        val run = devicetest.Run(pl, dev, dictOf())
        assertRaisesRegex<ValueError>("no such test") {
            devicetest.status(dev.udn, run.token)
        }
        devicetest._runs[dev.udn] = run
        for (bad in listOf("", "x", run.token + "x", "é")) {
            assertRaisesRegex<ValueError>("no such test") {
                devicetest.stop(dev.udn, bad)
            }
        }
        assertFalse(run.stopAsked)
    }

    @Test fun test_an_answer_to_a_question_that_is_over_is_not_taken() {
        val run = devicetest.Run(pl, dev, dictOf()); devicetest._runs[dev.udn] = run
        run.ask = dictOf("id" to "now", "kind" to "screen")
        run.ask = null
        devicetest.answer(dev.udn, run.token, "now", "yes")
        assertFalse(run.answered.isSet(), "nothing is asked")
        run.ask = dictOf("id" to "now", "kind" to "screen")
        devicetest.answer(dev.udn, run.token, "before", "yes")
        assertEqual(Pair(run.answer, run.answered.isSet()), Pair(null, false))
        devicetest.answer(dev.udn, run.token, "now", "y".repeat(100))
        assertEqual(Pair(run.answer, run.answered.isSet()), Pair("y".repeat(20), true))
    }

    @Test fun test_a_test_that_was_stopped_and_is_still_ending_makes_room_at_once() {
        val old = devicetest.Run(pl, dev, dictOf()); devicetest._runs[dev.udn] = old
        old.stopAsked = true
        patch(old.ended, "wait") { wait ->
            devicetest._endLeft(dev.udn)
            wait.assertCalledOnce()
        }
        assertTrue(old.answered.isSet())
    }
}


class RunTest : TestCase() {
    var kinds = mutableListOf<Pair<String, String>>()
    var sounds = mutableListOf<Pair<String, Dict?>>()
    val apart = true  // each run plays in real time: dealt out to several processes

    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("needs ffmpeg", shutil.which("ffmpeg") != null)
            tmp = tempfile.TemporaryDirectory()
            addClassCleanup { tmp.cleanup() }
            val root = Path(tmp.name)
            for (patch in listOf(
                patcher(config, "DATA_DIR", root),
                patcher(config, "PUBLIC_HOST", "127.0.0.1"),
                patcher(renderers, "SETTINGS_FILE", root / "settings.json"),
                patcher(player, "POLL_ZONES", false),
                patcher(player, "player", null),
                patcher(devicetest, "TICK", 0.02),
                patcher(devicetest, "PAUSED", 0.1),
                patcher(devicetest, "STARTS", 0.6),
            )) {
                patch.start()
                addClassCleanup { patch.stop() }
            }
            database.connect(root / "library.db", root / "user.db")
            val c = database.conn()
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (1, 'A/01.flac', 'A', 0, 0, 'Song 1', 'Artist', 'Album', 1, 200, 1)")
            c.commit()
        }
    }

    fun device(vararg faults: String): FastRenderer {
        val dev = FastRenderer("uuid:test-${id().substringAfterLast(".")}", *faults)
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        capabilities._lookAt[dev.udn] = float("inf")
        capabilities._facts[dev.udn] = dictOf("volume" to true, "gapless" to ("no-next" !in faults), "seek" to true, "formats" to mutableListOf("flac", "mp3", "wav", "aiff"))

        fun gone() {
            renderers._lock.hold {
                renderers._devices.remove(dev.udn)
            }
            player._zones.remove(dev.udn)
            devicetest._runs.remove(dev.udn)
            capabilities._facts.remove(dev.udn)
            capabilities._lookAt.remove(dev.udn)
            streammagic._known.remove(dev.udn)
        }

        addCleanup { gone() }
        addCleanup { capabilities.tryVolumeAgain(dev.udn) }
        return dev
    }

    /** The person: hears what the device really plays. `says` answers a kind of question otherwise (a list: one after another). */
    fun listen(dev: FastRenderer, vararg says: Pair<String, Any>, step: String = ""): Dict {
        var res = devicetest.start(dev.udn, step)
        kinds = mutableListOf(); sounds = mutableListOf()
        val answers = says.toMap()
        val end = time.time() + 30
        while (res["state"] == "running" && time.time() < end) {
            @Suppress("UNCHECKED_CAST") val ask = res["ask"] as Dict?
            @Suppress("UNCHECKED_CAST") sounds.add(Pair((if (ask != null) ask["kind"] else res["step"]) as String, res["sound"] as Dict?))
            if (ask != null) {
                val kind = ask["kind"] as String
                if (kinds.isEmpty() || kinds.last() != Pair(kind, ask["id"] as String)) {
                    kinds.add(Pair(kind, ask["id"] as String))
                }
                val beeps = (dev.uri.split("/").last() + "-").split("-")[1]
                val right = mapOf(
                    "beeps" to beeps,
                    "again" to beeps,
                    "ready" to "play",
                    "paused" to "yes",
                    "pitch" to "high",
                    "steady" to "steady",
                    "quieter" to "yes",
                    "screen" to "yes",
                    "standby" to "yes",
                ).getValue(kind)
                val said = answers[kind] ?: right
                res = devicetest.answer(dev.udn, res["token"] as String, ask["id"] as String, (if (said is MutableList<*>) said.removeAt(0) else said) as String)
            }
            time.sleep(0.01)
            res = devicetest.status(dev.udn, res["token"] as String)
        }
        return res
    }

    @Test fun test_a_good_device_passes_and_the_music_comes_back() {
        val dev = device()
        val pl = player.zone(dev.udn)
        pl.select(dev.udn)
        pl.playTracks(listOf(1L), 0)
        dev.at = 37.0
        pl._poll()
        val res = listen(dev)
        assertEqual(Pair(res["state"], res["verdict"]), Pair("done", "pass"), res)
        assertEqual((res["results"] as Map<*, *>).filter { (_, r) -> r != "ok" }, mapOf("standby" to "no"))
        assertIn("/media/1.flac", dev.uri)
        assertEqual(dev.transport, "PLAYING")
        assertEqual(Triple(dev.level, dev.levels.max(), dev.levels.min()), Triple(40, 40, 28), "lowered, then back, never above")
        assertFalse(pl.calibrating || pl.testing)
        assertFalse(devicetest.leftVolume(dev.udn))
        val kept = devicetest.last(dev.udn)!!
        assertEqual(Triple(kept["model"], kept["verdict"], kept["counts"]), Triple("Renderer", "pass", "seconds"))
        assertNotIn(dev.udn, json.dumps(kept))
        assertNotIn(dev.name, json.dumps(kept.filter { (k, _) -> k != "maker" }))
    }

    @Test fun test_one_wrong_count_is_asked_again_two_fail() {
        val dev = device("no-aiff")
        var res = listen(dev, "beeps" to "1")  // every first count is wrong, the second right
        assertEqual(Triple(res["results"]["flac"], res["results"]["aiff"], res["verdict"]), Triple("ok", "failed", "limits"))
        res = listen(dev, "beeps" to "1", "again" to "1")
        assertEqual(Pair(res["results"]["flac"], res["verdict"]), Pair("failed", "problems"))
    }

    @Test fun test_what_fails_is_named() {
        for ((fault, step) in listOf(Pair("no-pause", "pause"), Pair("no-seek", "seek"))) {
            subTest("fault" to fault) {
                val res = listen(device(fault))
                assertEqual(Pair(res["results"][step], res["verdict"]), Pair("failed", "limits"))
            }
        }
    }

    @Test fun test_a_device_that_does_not_take_the_next_track_is_given_it() {
        val res = listen(device("no-next"))
        assertEqual(Triple(res["results"]["next"], res["results"]["gapless"], res["verdict"]), Triple("ok", "no", "pass"))
    }

    @Test fun test_a_next_track_that_is_forgotten() {
        val res = listen(device("stops"))
        assertEqual(Triple(res["results"]["next"], res["results"]["gapless"], res["verdict"]), Triple("ok", "failed", "limits"))
    }

    @Test fun test_the_pause_is_heard_too() {
        val res = listen(device(), "paused" to mutableListOf("replay", "yes"))
        assertEqual(kinds.map { (k, _) -> k }.count { it == "paused" }, 2)
        assertEqual(res["results"]["pause"], "ok")
        assertTrue(sounds.filter { (_, s) -> truthy(s) && s["kind"] == "pause" && truthy(s["paused"]) }.map { (_, s) -> s }, "the page can show it")
        assertEqual(listen(device(), "paused" to "no")["results"]["pause"], "failed", "whatever the device says")
    }

    @Test fun test_a_long_answer_does_not_turn_the_tone_high_by_itself() {
        val dev = device()
        listen(dev)
        val run = devicetest.Run(player.zone(dev.udn), dev, dictOf())
        dev.call("", "SetAVTransportURI", "CurrentURI" to run._url(testsounds.seekTone()))
        dev.at = testsounds.SEEK_TO + 5.0
        dev.call("", "Play")
        dev.calls.clear()
        patch(run, "question", { _: String -> "high" }) {
            assertEqual(run.seek(), "ok")
        }
        assertLess(dev.calls.indexOf("SetAVTransportURI"), dev.calls.indexOf("Seek"), "from its beginning, then the jump")
    }

    @Test fun test_a_gap_is_written_down() {
        val res = listen(device(), "steady" to "gap")
        assertEqual(Pair(res["results"]["gapless"], res["verdict"]), Pair("gap", "pass"))
    }

    @Test fun test_the_gap_is_explained_first_and_heard_again() {
        val dev = device()
        val res = listen(dev, "steady" to mutableListOf("replay", "steady"))
        val kinds = this.kinds.map { (k, _) -> k }
        assertEqual(kinds.drop(kinds.indexOf("ready")).take(3), listOf("ready", "steady", "steady"))
        assertEqual(Pair(res["results"]["next"], res["results"]["gapless"]), Pair("ok", "ok"))
    }

    @Test fun test_what_plays_can_be_drawn_and_tells_no_answer() {
        val dev = device()
        val res = listen(dev, "steady" to mutableListOf("replay", "steady"))
        val seen = sounds.filter { (_, s) -> truthy(s) }.associate { (kind, s) -> kind to s!! }
        assertEqual(seen.filter { (k, _) -> k in listOf("beeps", "pitch", "steady", "quieter") }.mapValues { (_, s) -> s["kind"] },
                         mapOf("beeps" to "beeps", "pitch" to "jump", "steady" to "gap", "quieter" to "quieter"))
        assertEqual(sounds.filter { (_, s) -> truthy(s) && s["kind"] == "beeps" }.map { (_, s) -> s!!.keys.toList() }.toSet(), setOf(listOf("kind", "over")), "no length: it would tell how many")
        assertEqual(Pair(seen.getValue("steady")["cut"], seen.getValue("steady")["length"]), Pair(testsounds.CUT, testsounds.STEADY))
        assertGreater(seen.getValue("pitch")["cut"], testsounds.SEEK_TO)
        assertGreater(seen.getValue("quieter")["cut"], 0)
        assertFalse(setOf("ready", "screen", "standby").intersect(seen.keys), "nothing to draw there")
        assertIsNone(res["sound"])
    }

    @Test fun test_a_position_in_whole_seconds_places_the_tone_by_its_earliest_start() {
        val run = devicetest.Run(null, device(), dictOf())
        patch(run, "_url", { f: Path -> str(f) }) { patch(time, "monotonic") { clock ->

            fun see(now: Double, state: String, at: Double, uri: String = "tone"): Any? {
                clock.returnValue = now
                run._see(state, at, uri)
                return run.json()["sound"]
            }

            run.follow("gap", Path("tone"), 14.0, 8.0)
            assertIsNone(see(100.5, "PLAYING", 0.0))
            see(101.9, "PLAYING", 1.0)  // started at 100: rounded down
            see(103.05, "PLAYING", 3.0)
            see(104.8, "PLAYING", 4.0)
            assertEqual(see(109.05, "PLAYING", 0.9, "second"), dictOf("kind" to "gap", "at" to 9.0, "cut" to 8.0, "length" to 14.0, "paused" to false))
            assertEqual(see(130.0, "STOPPED", 0.0)["at"], 14.0)
            run.follow("pause", Path("tone"), 12.0)
            see(202.0, "PLAYING", 2.0)
            assertEqual(
                listOf(204.0, 209.0).map { t -> see(t, "PAUSED_PLAYBACK", 3.0) }, listOf(dictOf("kind" to "pause", "at" to 3.0, "cut" to null, "length" to 12.0, "paused" to true)) * 2,
            )
            assertEqual(see(210.0, "PLAYING", 3.0)["at"], 3.0, "the pause is not counted")
            run.follow("beeps", Path("tone"), 4.0)
            assertEqual(listOf(Pair(301.0, 1.0), Pair(305.0, 4.0)).map { (t, at) -> see(t, "PLAYING", at)["over"] }, listOf(false, true))
        } }
    }

    @Test fun test_one_check_again_takes_the_place_of_its_answer() {
        val dev = device()
        assertRaisesRegex<UpnpError>("whole test first") {
            devicetest.start(dev.udn, "seek")
        }
        listen(dev, "steady" to "gap", "pitch" to "low")
        devicetest.reported(dev.udn)
        assertEqual(devicetest.last(dev.udn)!!["verdict"], "limits")
        for ((step, asked) in listOf(Pair("gapless", listOf("ready", "steady")), Pair("seek", listOf("pitch")))) {
            val res = listen(dev, step = step)
            assertEqual(Triple(res["state"], res["only"], kinds.map { (k, _) -> k }), Triple("done", step, asked))
        }
        val kept = devicetest.last(dev.udn)!!
        assertEqual(listOf(kept["verdict"], kept["steps"]["gapless"], kept["steps"]["seek"], kept["steps"]["flac"]), listOf("pass", "ok", "ok", "ok"))
        assertNotIn("reported", kept, "another result than the one sent")
        for (step in listOf("flac", "pause", "stop", "volume", "screen")) {  // each on its own
            assertEqual(listen(dev, step = step)["results"][step], "ok", step)
        }
        assertRaises<UpnpError> {
            devicetest.start(dev.udn, "nothing")
        }
    }

    @Test fun test_a_check_again_is_not_made_in_the_music_and_gives_it_back() {
        val dev = device()
        listen(dev)
        val pl = player.zone(dev.udn)
        pl.select(dev.udn)
        pl.playTracks(listOf(1L), 0)
        dev.at = 5.0
        pl._poll()
        var res = devicetest.start(dev.udn, "seek")
        val end = time.time() + 5
        while (!truthy(res["ask"]) && time.time() < end) {
            time.sleep(0.01)
            res = devicetest.status(dev.udn, res["token"] as String)
        }
        assertIn("/devicetest/seek", dev.uri, "the tone, not the music")
        assertEqual(devicetest.stop(dev.udn, res["token"] as String)["state"], "stopped")
        assertIn("/media/1.flac", dev.uri)
        assertEqual(devicetest.last(dev.udn)!!["steps"]["seek"], "ok", "stopped: what was found before stays")
    }

    @Test fun test_a_check_again_is_about_the_versions_of_its_test() {
        val dev = device()
        listen(dev)
        patch(config, "VERSION", "99.0.0") { assertRaisesRegex<UpnpError>("Wax Player was updated") {
            devicetest.start(dev.udn, "seek")
        } }
        patch(streammagic, "firmware", returnValue = "v2") { assertRaisesRegex<UpnpError>("${s(dev.name)} was updated") {
            devicetest.start(dev.udn, "seek")
        } }
        assertFalse(player.zone(dev.udn).testing)
    }

    fun asked(dev: FastRenderer): Dict {
        var res = devicetest.start(dev.udn)
        val end = time.time() + 5
        while (!truthy(res["ask"]) && time.time() < end) {
            time.sleep(0.01)
            res = devicetest.status(dev.udn, res["token"] as String)
        }
        return res
    }

    @Test fun test_stopped_by_the_person() {
        val dev = device()
        var res = asked(dev)
        val pl = player.zone(dev.udn)
        assertRaisesRegex<UpnpError>("another page") {
            devicetest.start(dev.udn)
        }
        assertRaisesRegex<UpnpError>("test is running") {
            Handler()._playerCommand(pl, "stop", dictOf())
        }
        assertRaisesRegex<UpnpError>("test is running") {
            player.choose("", pl, dev.udn)
        }
        res = devicetest.stop(dev.udn, res["token"] as String)
        assertEqual(Triple(res["state"], res["verdict"], dev.transport), Triple("stopped", "", "STOPPED"))
        assertFalse(pl.testing || pl.calibrating)
        assertIsNone(devicetest.last(dev.udn))
    }

    @Test fun test_a_page_that_is_gone_ends_it() {
        val dev = device()
        asked(dev)
        val run = devicetest._runs[dev.udn]!!
        run.seen -= devicetest.GONE + 1
        assertTrue(run.ended.wait(5))
        assertEqual(run.state, "stopped")
    }

    @Test fun test_a_test_left_by_its_page_makes_room_for_a_new_one() {
        val dev = device()
        val first = devicetest.start(dev.udn)
        assertRaisesRegex<UpnpError>("another page") {
            devicetest.start(dev.udn)
        }
        val old = devicetest._runs[dev.udn]!!
        old.seen -= devicetest.LEFT + 1  // reloaded: nobody asks any more
        val second = devicetest.start(dev.udn)
        assertEqual(Pair(old.state, second["state"]), Pair("stopped", "running"))
        assertNotEqual(first["token"], second["token"])
        assertTrue(player.zone(dev.udn).testing)
        devicetest.stop(dev.udn, second["token"] as String)
        assertFalse(player.zone(dev.udn).testing)
    }

    @Test fun test_another_source_is_left_alone() {
        val dev = device()
        dev.uri = "http://10.0.0.9/radio"; dev.length = 200.0; dev.transport = "PLAYING"; dev.since = time.time()
        patch(dev, "_length", returnValue = 200.0) { assertRaisesRegex<UpnpError>("another source") {
            devicetest.start(dev.udn)
        } }
        assertNotIn("Stop", dev.calls)
    }

    @Test fun test_a_group_of_rooms_is_not_tested() {
        val dev = device()
        patch(sonos, "roomNames", returnValue = listOf("Kitchen", "Patio")) { assertRaisesRegex<UpnpError>("one room only") {
            devicetest.start(dev.udn)
        } }
        assertEqual(dev.calls, listOf<String>())
    }

    @Test fun test_a_restart_in_the_middle_gives_the_volume_back() {
        val dev = device()
        renderers.saveSettings("devicetest_volume" to dictOf(dev.udn to 40))
        dev.level = 28
        val pl = player.zone(dev.udn)
        pl.select(dev.udn)
        pl._step()
        assertEqual(dev.level, 40)
        assertFalse(devicetest.leftVolume(dev.udn))
    }

    @Test fun test_over_http_at_home_only() {
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        val base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"

        fun post(cmd: String, body: Dict, vararg headers: Pair<String, String>): Pair<Int, Any?> {
            val req = urllib.request.Request("$base/api/devicetest/$cmd", json.dumps(body).encode(), mapOf("Content-Type" to "application/json", *headers))
            try {
                val r = urllib.request.urlopen(req, timeout = 10)
                try {
                    return Pair(r.status, json.loads(r.read()))
                } finally {
                    r.close()
                }
            } catch (e: urllib.error.HTTPError) {
                try {
                    return Pair(e.code, json.loads(e.read()))
                } finally {
                    e.close()
                }
            }
        }

        val dev = device()
        assertEqual(post("start", dictOf("udn" to dev.udn), "CF-Connecting-IP" to "203.0.113.9").first, 403)
        assertEqual(post("start", dictOf("udn" to "uuid:none")).first, 409)
        val (code, res) = post("start", dictOf("udn" to dev.udn))
        assertEqual(Triple(code, res["state"], res["step"]), Triple(200, "running", "flac"))
        assertEqual(post("stop", dictOf("udn" to dev.udn, "token" to "no")).first, 400)
        assertEqual(post("stop", dictOf("udn" to dev.udn, "token" to res["token"])).second["state"], "stopped")
        val f = testsounds.beeps("flac", 3)
        with_(urllib.request.urlopen("$base/devicetest/${f.name}", timeout = 5)) { r ->
            assertEqual(Pair(r.headers["Content-Type"], len(r.read())), Pair("audio/flac", f.stat().stSize))
        }
    }
}
