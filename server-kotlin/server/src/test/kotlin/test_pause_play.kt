/** Pause and Play on a device with two APIs (UPnP, which our music comes by, and its own) that refuses what makes no sense. A client that
 * paused, and again a moment later, was told "HTTP Error 400". */
package test_pause_play

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.upnp.*
import server.upnp.device
import server.upnp.device.UpnpError
import testing.*

/** Refuses to pause what is paused and to play what plays, on both APIs. Its own one refuses everything for music sent by UPnP. */
class Strict : test_player_logic.ScriptedRenderer(udn = "uuid:strict") {
    @Volatile var lags: String? = null  // what its own API still says a moment after a change
    @Volatile var source: String? = null  // another source: its state
    var told: MutableList<String> = sharedList()
    var artist = ""
    var title = "T"  // what its own API says plays
    var refusesButDoes = false
    @Volatile var busyUntil = 0.0  // after a pause or a play it refuses everything until then
    @Volatile var busyFor = 0.0
    @Volatile var late: String? = null  // what UPnP still says of its state

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action in listOf("Pause", "Play")) {
            told.add(action)
            if (time.time() < busyUntil) {
                throw UpnpError("$action failed: Transition not available 701", "701")
            }
            if ((transport == "PLAYING") == (action == "Play")) {
                throw UpnpError("$action failed: Transition not available 701", "701")
            }
        }
        if (action == "Pause") {
            transport = "PAUSED_PLAYBACK"
            if (refusesButDoes) {
                throw UpnpError("Pause failed", "501")
            }
        }
        if (action in listOf("Pause", "Play") && busyFor != 0.0) {
            busyUntil = time.time() + busyFor
        }
        if (action == "GetTransportInfo" && !late.isNullOrEmpty()) {
            return mutableMapOf("CurrentTransportState" to late!!)
        }
        return super.call(serviceType, action, *args)
    }

    fun now(dev: Any?): Dict {
        val state = source or { lags or { mapOf("PLAYING" to "play", "PAUSED_PLAYBACK" to "pause").get(transport, "stop") } }
        return dictOf(
            "state" to state,
            "title" to title,
            "artist" to artist,
            "album" to "",
            "art_url" to "",
            "source" to "S",
            "position" to 1.0,
            "duration" to 0.0,
            "encoding" to "",
        )
    }

    fun control(dev: Any?, action: String) {
        told.add("own $action")
        if (source.isNullOrEmpty() || source == mapOf("pause" to "pause", "play" to "play").getValue(action)) {
            throw UpnpError("Strict refused $action for what it plays now", "400")
        }
        source = action
    }
}


@RunWith(OwnTests::class)  // its library and its tidying up are used here, not its tests
open class PausePlayTest : test_player_logic.PlayerLogicTest() {
    val strict: Strict get() = dev as Strict

    override fun setUp() {
        dev = Strict()
        streammagic._known[dev.udn] = true
        addCleanup { streammagic._known.remove(dev.udn) }
        for (p in listOf(
            patcher(streammagic, "nowPlaying", strict::now),
            patcher(streammagic, "control", strict::control),
            patcher(streammagic, "setPower"),
            patcher(device, "httpGet", sideEffect = AssertionError("a pretend device is not asked over the network")),
            patcher(streammagic, "zone", returnValue = dictOf("standby" to false, "volume_db" to null, "volume_percent" to null)),
            patcher(player, "LOOK_AGAIN", listOf(0.0, 0.0)),
            patcher(player, "TRY_AGAIN", 0.01),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")
        pl = player.Player(poll = false)
        pl.select(dev.udn)
        dev.transport = "STOPPED"
        pl.playTracks(listOf(1, 2, 3), 0)
        poll("PLAYING", 20)
        strict.told.clear()
        settled()
    }

    /** Some seconds later: the last command is over, and both APIs would say the same. */
    open fun settled() {
        pl._said = Pair(pl._said.first, 0.0); pl._switchedAt = 0.0
    }

    // ── our own music ──

    @Test fun test_twice() {
        for (_ in 0 until 2) {
            assertFalse(pl.pause()["playing"])
        }
        for (_ in 0 until 2) {
            assertTrue(pl.resume()["playing"])
        }
        assertEqual(strict.told, listOf("Pause", "Pause", "Play", "Play"), "always sent: the device knows best")
    }

    @Test fun test_its_own_api_still_says_it_plays() {
        strict.lags = "play"
        val s = pl.pause()
        assertEqual(Pair(s["external"], s["playing"]), Pair(false, false), "our own pause is not another source")
        pl.pause()
        assertTrue(pl.resume()["playing"])
        assertEqual(strict.told, listOf("Pause", "Pause", "Play"))
    }

    /** Its answer is late after a Play: a pause then is sent all the same. */
    @Test fun test_upnp_still_says_it_is_paused() {
        pl.pause()
        strict.late = "PAUSED_PLAYBACK"
        assertFalse(pl.resume()["external"])
        pl.pause()
        assertEqual(Pair(strict.told, dev.transport), Pair(listOf("Pause", "Play", "Pause"), "PAUSED_PLAYBACK"))
    }

    @Test fun test_a_track_just_started_and_the_device_still_says_stopped() {
        strict.late = "STOPPED"; dev.transport = "STOPPED"
        pl.playTracks(listOf(1, 2, 3), 0)
        pl._poll()
        pl.pause()
        assertEqual(dev.transport, "PAUSED_PLAYBACK")
    }

    /** Its answer can be from before: "paused", and the music starts a moment later. */
    @Test fun test_refused_right_after_a_play_the_devices_word_is_not_enough() {
        val no = UpnpError("no", "701")
        pl.pause()
        pl.resume()
        strict.late = "PAUSED_PLAYBACK"
        assertEqual(pl._soAlready("pause", no, pl::_fileState, pl._commands), "")
        settled()
        assertEqual(pl._soAlready("pause", no, pl::_fileState, pl._commands), "PAUSED_PLAYBACK")
        strict.late = null
        dev.transport = "STOPPED"
        pl.playTracks(listOf(1, 2, 3), 0)
        strict.late = "STOPPED"
        assertEqual(pl._soAlready("pause", no, pl::_fileState, pl._commands), "", "a track just started, too")
    }

    @Test fun test_a_clock_that_was_set_back_is_no_endless_try() {
        pl.pause()
        val now = time.time() - 3600
        val tries = mutableListOf<Any?>()

        fun refuse(action: Any?) {
            tries.add(action)
            if (len(tries) > 100) {
                throw AssertionError("for ever")
            }
            throw UpnpError("no", "701")
        }

        patch(time, "time", { now }) { patch(player, "TRY_AGAIN", 0.3) { patch(time, "sleep") { assertRaises<UpnpError> {
            pl._command("play", ::refuse, pl::_fileState, pl._commands)
        } } } }
        assertLessEqual(len(tries), 10)
    }

    /** A tap to pause and one to play, the second 0.2 to 3 s later: the music starts, whatever the device still says of the pause. */
    @Test fun test_play_soon_after_a_pause() {
        val says = mapOf<String, Triple<String?, String?, String>>(
            "both agree" to Triple(null, null, "T"),
            "its own API is late" to Triple("play", null, "T"),
            "and later than ever, but it names our track" to Triple("play", null, "song 1"),
            "UPnP is late" to Triple(null, "PLAYING", "T"),
            "between the two" to Triple(null, "TRANSITIONING", "T"),
            "both are late" to Triple("play", "PLAYING", "T"),
        )
        for ((name, it) in says) {
            strict.lags = it.first; val late = it.second; strict.title = it.third
            for (wait in if (strict.title == "T") listOf(0.2, 0.5, 1.0, 2.0, 2.9) else listOf(0.2, 3.0, 9.0)) {
                var clock = time.time()  // stands still but for the wait: on a busy machine 2.9 s would else become more than the 3 s that count
                subTest("wait" to wait, msg = name) { patch(time, "time", { clock }) {
                    strict.late = null; dev.transport = "PLAYING"
                    pl._poll()
                    strict.late = late
                    pl.pause()
                    assertEqual(dev.transport, "PAUSED_PLAYBACK")
                    for (i in 0 until 2) {  // the poll goes on meanwhile
                        clock += wait / 2
                        pl._poll()
                    }
                    pl.resume()
                    assertEqual(dev.transport, "PLAYING")
                } }
            }
        }
    }

    /** Seen on a real one: for 0.4 to 1.2 s after a pause its own API still said that it plays, our paused track passed for another
     * source that plays, and the next command went the wrong way. */
    @Test fun test_as_it_was_seen_on_a_device() {
        val real = original(time, "time")
        for (passed in listOf(0.0, 0.4, 0.8, 1.2)) {
            subTest("passed" to passed) {
                strict.told.clear()
                strict.lags = "play"
                assertEqual(Pair(pl.pause()["playing"], pl.state()["external"]), Pair(false, false))
                patch(time, "time", { float(real()) + passed }) {
                    for (_ in 0 until 3) {
                        pl._poll()
                        val s = pl.state()
                        assertEqual(Triple(s["transport"], s["playing"], s["external"]), Triple("PAUSED_PLAYBACK", false, false))
                    }
                    assertFalse(pl.pause()["playing"], "a second tap on a page that is late")
                    strict.lags = null
                    for (_ in 0 until 3) {
                        pl._poll()
                    }
                }
                assertEqual(Pair(strict.told, dev.transport), Pair(listOf("Pause", "Pause"), "PAUSED_PLAYBACK"), "nothing starts it again by itself")
                assertTrue(pl.resume()["playing"])
            }
        }
    }

    @Test fun test_on_a_slow_device_our_own_questions_do_not_use_up_the_time() {
        val clock = mutableListOf(time.time())
        val real = dev.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            clock[0] += 0.7
            return real(serviceType, action, args)
        }

        fun now(dev: Any?): Any? {
            clock[0] += 0.7
            return dictOf(*strict.now(dev).pairs, "state" to "play")
        }

        strict.source = null
        patch(time, "time", { clock[0] }) { patch(dev, "call", ::call) { patch(streammagic, "nowPlaying", ::now) {
            val zone = dictOf("standby" to false, "volume_db" to null, "volume_percent" to null)
            patch(streammagic, "zone", sideEffect = { _: Any? -> clock[0] += 0.7; zone }) {
                assertFalse(pl.pause()["external"])
            }
        } } }
    }

    @Test fun test_a_track_that_started_meanwhile_is_not_stopped() {
        fun look(): String {
            pl._started += 1  // the poll saw the end of the track too
            return "STOPPED"
        }

        dev.transport = "STOPPED"
        patch(pl, "_fileState", ::look) { patch(pl, "_refresh") {
            pl.pause()
        } }
        assertFalse(pl.userStopped)
    }

    @Test fun test_a_pause_by_another_server_counts_too() {
        pl.external = true; pl.other = otherserver.Music("", "", dictOf(), ours = false, playing = true)
        patch(otherserver, "tell") { patch(pl, "_refresh") {
            pl.tellOther("pause", dictOf())
        } }
        assertEqual(pl._said.first, "pause")
        assertLess(time.time() - pl._switchedAt, 1)
    }

    @Test fun test_play_while_the_device_is_still_busy_with_the_pause() {
        for (lags in listOf(null, "play")) {
            subTest("lags" to lags) {
                dev.transport = "PLAYING"; strict.lags = lags; strict.busyFor = 0.1
                strict.busyUntil = 0.0
                pl._poll()
                strict.told.clear()
                pl.pause()
                assertTrue(pl.resume()["playing"])
                assertGreater(strict.told.count { it == "Play" }, 1)
                time.sleep(0.11)
                pl.pause()
                assertEqual(dev.transport, "PAUSED_PLAYBACK")
                time.sleep(0.11)
            }
        }
    }

    @Test fun test_the_radio_refuses_a_play_right_after_a_pause() {
        radio("play")
        pl.pause()
        val real = strict::control; val tries = mutableListOf<Any?>()

        fun control(dev: Any?, action: String) {
            tries.add(action)
            if (len(tries) < 3) {
                throw UpnpError("busy", "400")
            }
            real(dev, action)
        }

        patch(streammagic, "control", ::control) {
            pl.resume()
        }
        assertEqual(Pair(tries, strict.source), Pair(listOf("play", "play", "play"), "play"))
    }

    @Test fun test_another_command_meanwhile_is_the_last_word() {
        pl.pause()
        val tries = mutableListOf<Any?>()

        fun refuse(action: Any?) {
            tries.add(action)
            pl._newCommand()  // another client's
            throw UpnpError("busy", "701")
        }

        assertIsNone(pl._command("play", ::refuse, pl::_fileState, pl._commands))
        assertEqual(len(tries), 1)
    }

    /** On a device that is slow to answer, and busy for a while after each command. */
    @Test fun test_two_that_cross_each_other_the_last_one_wins() {
        val real = dev.call

        fun slow(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            time.sleep(0.02)
            return real(serviceType, action, args)
        }

        val does = mapOf<String, () -> Any?>("pause" to { pl.pause() }, "resume" to { pl.resume() })
        for ((first, last, wanted) in listOf(Triple("resume", "pause", "PAUSED_PLAYBACK"), Triple("pause", "resume", "PLAYING"))) {
            for (gap in listOf(0.0, 0.01, 0.03, 0.06, 0.1, 0.15)) {
                subTest("first" to first, "gap" to gap) { patch(dev, "call", ::slow) {
                    strict.busyFor = 0.1; strict.busyUntil = 0.0; dev.transport = if (first == "resume") "PLAYING" else "PAUSED_PLAYBACK"
                    pl._poll()
                    does.getValue(last)()  // what the first one then turns round
                    val threads = listOf(first, last).map { name -> threading.Thread(target = quietly(does.getValue(name))) }
                    val before = pl._commands; val until = time.monotonic() + 5
                    threads[0].start()
                    while (pl._commands == before && time.monotonic() < until) {
                        time.sleep(0.001)  // its number, or a busy machine may begin with the other one
                    }
                    time.sleep(gap)
                    threads[1].start()
                    for (t in threads) {
                        t.join()
                    }
                    assertEqual(dev.transport, wanted)
                    time.sleep(0.11)
                } }
            }
        }
    }

    @Test fun test_a_pause_waits_until_the_device_has_answered_the_play() {
        pl.pause()
        val real = dev.call; val threads = mutableListOf<threading.Thread>(); val sent = mutableListOf<Any?>()

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            sent.add(action)
            if (action == "Play") {
                threads.add(threading.Thread(target = { pl.pause() }))
                threads[0].start()
                time.sleep(0.05)
                assertNotIn("Pause", sent, "else its refusal is judged by a device that is about to play")
            }
            return real(serviceType, action, args)
        }

        patch(dev, "call", ::call) {
            pl.resume()
            threads[0].join()
        }
        assertEqual(dev.transport, "PAUSED_PLAYBACK")
    }

    @Test fun test_a_later_command_does_not_wait_for_all_the_looks() {
        val looks = mutableListOf<Any?>()

        fun look(): String {
            looks.add(true)
            pl._newCommand()
            return "PLAYING"
        }

        assertEqual(pl._soAlready("pause", UpnpError("no", "701"), ::look, pl._commands), "")
        assertEqual(len(looks), 1)
    }

    /** Not between the two requests of a start: the device would take it before the Play. */
    @Test fun test_a_pause_while_a_track_is_being_started() {
        val real = dev.call; val threads = mutableListOf<threading.Thread>()

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val answer = real(serviceType, action, args)
            if (action == "SetAVTransportURI") {
                dev.transport = "STOPPED"
                threads.add(threading.Thread(target = quietly { pl.pause() }))
                threads[0].start()
                time.sleep(0.05)
            }
            return answer
        }

        patch(dev, "call", ::call) {
            pl.playTracks(listOf(1, 2, 3), 1)
            threads[0].join()
        }
        assertEqual(dev.transport, "PAUSED_PLAYBACK")
    }

    @Test fun test_sleep_another_device_and_a_tap_on_a_track_are_later_commands_too() {
        patch(pl, "_refresh") { patch(pl, "_playAt", returnValue = dictOf()) {
            var before: Int
            for (do_ in listOf({ pl.goToSleep() }, { pl._handOver() })) {
                before = pl._commands
                do_()
                assertGreater(pl._commands, before)
            }
            pl.playTracks(listOf(1, 2, 3), 0)
            val numbers = mutableListOf<Any?>()
            patch(pl, "wake", sideEffect = { numbers.add(pl._commands) }) {
                before = pl._commands
                pl.jump(1)
            }
            assertEqual(numbers, listOf(before + 1), "numbered as it comes, not after the device woke up")
        } }
    }

    @Test fun test_a_command_that_gave_way_tells_no_error() {
        fun refuse(action: Any?) {
            pl._newCommand()
            throw UpnpError("no", "701")
        }

        settled()  // long after the opposite one: else it would be tried again
        dev.transport = "PLAYING"
        assertIsNone(pl._command("pause", ::refuse, pl::_fileState, pl._commands))
    }

    @Test fun test_a_stop_while_the_play_waits_for_the_player() {
        pl.pause()
        strict.told.clear()
        val real = original(pl, "_command")

        fun command(action: String, tell: (String) -> Any?, state: Any?, number: Int): Any? {
            fun late(a: String): Any? {
                pl._newCommand()  // it comes just before the play has the player
                return tell(a)
            }

            return real(action, ::late, state, number)
        }

        patch(pl, "_command", ::command) {
            pl.resume()
        }
        assertEqual(strict.told, listOf<Any?>())
    }

    @Test fun test_a_pause_not_taken_yet_goes_along_to_another_device() {
        val moved = mutableListOf<Any?>()

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Pause") {
                moved.add(pl._handOver())
            }
            return dictOf()
        }

        patch(dev, "call", ::call) {
            pl.pause()
        }
        assertEqual(moved[0]["mode"], "pause")
        dev.transport = "STOPPED"
        pl.playTracks(listOf(1, 2, 3), 0)
        pl._poll()
        assertEqual(pl._handOver()["mode"], "play")
    }

    @Test fun test_a_pause_that_is_over_does_not_go_along() {
        pl.pause()
        settled()
        dev.transport = "PLAYING"  // with the device's own button
        pl._poll()
        assertEqual(pl._handOver()["mode"], "play")
    }

    @Test fun test_a_pause_that_waited_behind_a_new_album_leaves_it_alone() {
        strict.told.clear()
        val real = original(pl, "_command")

        fun command(action: String, tell: (String) -> Any?, state: Any?, number: Int): Any? {
            fun late(a: String): Any? {
                pl._newCommand()
                return tell(a)
            }

            return real(action, ::late, state, number)
        }

        patch(pl, "_command", ::command) {
            pl.pause()
        }
        assertEqual(strict.told, listOf<Any?>())
    }

    open fun quietly(do_: () -> Any?): () -> Unit {
        fun run() {
            suppress<UpnpError> {
                do_()
            }
        }

        return ::run
    }

    @Test fun test_a_play_that_gave_way_to_a_stop_leaves_it_stopped() {
        pl.pause()
        pl.userStopped = true
        patch(pl, "_command", returnValue = null) {
            pl.resume()
        }
        assertTrue(pl.userStopped)
    }

    @Test fun test_every_command_of_a_client_counts() {
        patch(pl, "_refresh") { patch(pl, "_playAt", returnValue = dictOf()) {
            for (do_ in listOf({ pl.pause() }, { pl.resume() }, { pl.stop() }, { pl.next() }, { pl.previous() }, { pl.playTracks(listOf(1, 2), 0) })) {
                val before = pl._commands
                do_()
                assertEqual(pl._commands, before + 1)
            }
        } }
    }

    @Test fun test_a_poll_while_the_pause_waits_for_its_answer() {
        val real = dev.call
        strict.lags = "play"

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val answer = real(serviceType, action, args)
            if (action == "Pause") {
                pl._poll()
                assertFalse(pl.external)
            }
            return answer
        }

        patch(dev, "call", ::call) {
            assertFalse(pl.pause()["external"])
        }
    }

    @Test fun test_a_refused_pause_does_not_hide_another_source() {
        patch(dev, "call", refusing(dev.call)) { assertRaises<UpnpError> {
            pl.pause()
        } }
        assertEqual(pl._switchedAt, 0.0)
    }

    @Test fun test_a_pause_as_the_next_track_starts_is_for_that_one() {
        pl.lastPlayingPosition = pl.duration
        dev.transport = "STOPPED"
        val real = original(pl, "_fileState"); val looked = mutableListOf<Any?>()

        fun look(): String {
            val state = real() as String
            if (looked.isEmpty()) {
                looked.add(true)
                pl._poll()  // sees the end of the track, and starts the next one
            }
            return state
        }

        patch(pl, "_fileState", ::look) {
            pl.pause()
        }
        assertEqual(Pair(pl.index, dev.transport), Pair(1, "PAUSED_PLAYBACK"))
    }

    /** The end of a track, the device goes on with an old one of its queue, and somebody pauses it there: nothing starts. */
    @Test fun test_paused_on_a_leftover_of_the_devices_own_queue() {
        pl.lastPlayingPosition = pl.duration
        dev.transport = "PAUSED_PLAYBACK"
        dev.uri = pl._item(2).first
        patch(pl, "_playAt") { start ->
            pl._poll()
            start.assertNotCalled()
        }
    }

    @Test fun test_a_stream_with_the_name_of_our_track() {
        pl.pause()
        settled()
        strict.source = "play"; strict.title = "Song 1"
        strict.artist = "Somebody Else"
        pl._poll()
        assertTrue(pl.state()["external"], "another artist")
        strict.source = "pause"; strict.artist = ""
        pl._poll()
        strict.source = "play"
        val now = time.time() + player.NAMED + 1
        patch(time, "time", { now }) {
            pl._poll()
        }
        assertTrue(pl.state()["external"], "the same song, long after")
    }

    @Test fun test_refused_right_after_a_start() {
        dev.transport = "STOPPED"
        pl.playTracks(listOf(1, 2, 3), 0)
        strict.late = "STOPPED"
        patch(player, "SETTLES", 0.1) { patch(pl, "_fileState", returnValue = "PLAYING") { patch(dev, "call", refusing(dev.call)) { assertRaises<UpnpError> {
            pl.pause()
        } } } }
    }

    @Test fun test_a_poll_from_before_a_refused_pause_is_out_of_date() {
        val real = dev.call; val told = mutableListOf<Any?>()

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val answer = real(serviceType, action, args)
            if (action == "GetTransportInfo" && !truthy(told)) {
                told.add(true)
                dev.transport = "PAUSED_PLAYBACK"  // its remote, and then a client says it too
                pl.pause()
            }
            return answer
        }

        patch(dev, "call", ::call) {
            pl._poll()
        }
        assertFalse(pl.state()["playing"])
    }

    @Test fun test_the_moment_is_short() {
        assertLessEqual(player.SETTLES, 5, "an input switched on right after a pause is shown that much later")
    }

    @Test fun test_a_pause_that_is_needed_is_never_left_out() {
        pl.pause()
        dev.transport = "PLAYING"  // its remote, a moment ago: we have not seen it
        pl.pause()
        assertEqual(Pair(strict.told, dev.transport), Pair(listOf("Pause", "Pause"), "PAUSED_PLAYBACK"))
    }

    @Test fun test_paused_on_the_device_while_we_think_it_plays() {
        dev.transport = "PAUSED_PLAYBACK"
        assertFalse(pl.pause()["playing"])
    }

    @Test fun test_refused_but_done() {
        strict.refusesButDoes = true
        assertFalse(pl.pause()["playing"])
    }

    @Test fun test_paused_between_two_tracks() {
        pl.lastPlayingPosition = pl.duration
        dev.transport = "STOPPED"
        pl.pause()
        pl._poll()
        assertEqual(Pair(strict.told, pl.state()["playing"]), Pair(listOf("Pause"), false), "the next track does not start")
    }

    @Test fun test_play_on_what_plays_keeps_whose_music_it_is() {
        val before = pl.queue.map { e -> e.by }
        patch(profiles, "current", returnValue = "zed") { patch(profiles, "chosen", sideEffect = { p: Any? -> p }) {
            pl.resume()
        } }
        assertEqual(pl.queue.map { e -> e.by }, before)
    }

    @Test fun test_a_slow_device_is_not_asked_for_ever() {
        val asked = mutableListOf<Any?>()
        patch(player, "LOOK_SECONDS", -1) { patch(pl, "_fileState", sideEffect = { asked.add(1); "PLAYING" }) {
            patch(dev, "call", refusing(dev.call)) { assertRaises<UpnpError> {
                pl.pause()
            } }
        } }
        assertEqual(len(asked), 1)
    }

    @Test fun test_a_refusal_that_matters_is_said() {
        patch(dev, "call", refusing(dev.call)) { assertRaisesRegex<UpnpError>("Pause failed") {
            pl.pause()
        } }
    }

    open fun refusing(real: test_player_logic.Answers): test_player_logic.Answers {
        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Pause") {
                throw UpnpError("Pause failed: Action failed 501", "501")
            }
            return real(serviceType, action, args)
        }

        return ::call
    }

    @Test fun test_a_device_that_does_not_answer_is_not_asked_again() {
        val asked = mutableListOf<Any?>()

        fun silent(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>) {
            asked.add(action)
            throw UpnpError("Strict unreachable")
        }

        patch(dev, "call", ::silent) { assertRaisesRegex<UpnpError>("unreachable") {
            pl.pause()
        } }
        assertEqual(asked, listOf("Pause"))
    }

    @Test fun test_a_file_that_is_not_in_the_queue_any_more() {
        dev.uri = "http://127.0.0.1:8780/media/99.flac?e=99"
        pl._poll()
        assertTrue(pl.state()["external"])
        pl.pause()
        pl.pause()
        settled()
        pl._poll()
        val owners = pl.queue.map { e -> e.by }
        patch(profiles, "current", returnValue = "zed") { patch(profiles, "chosen", sideEffect = { p: Any? -> p }) {
            pl.resume()
        } }
        assertEqual(strict.told, listOf("Pause", "Pause", "Play"))
        assertEqual(pl.queue.map { e -> e.by }, owners, "not our queue: it stays with who made it")
    }

    /** Not between the two requests of a start, whatever was on before: the music played on. */
    @Test fun test_a_pause_as_an_album_starts_over_a_file_that_is_not_in_the_queue() {
        dev.uri = "http://127.0.0.1:8780/media/99.flac?e=99"
        pl._poll()
        assertTrue(pl._fileOn)
        val real = dev.call; val threads = mutableListOf<threading.Thread>()

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val answer = real(serviceType, action, args)
            if (action == "SetAVTransportURI") {
                dev.transport = "STOPPED"
                threads.add(threading.Thread(target = quietly { pl.pause() }))
                threads[0].start()
                time.sleep(0.05)
            }
            return answer
        }

        patch(dev, "call", ::call) {
            pl.playTracks(listOf(1, 2, 3), 1)
            threads[0].join()
        }
        assertEqual(dev.transport, "PAUSED_PLAYBACK")
    }

    @Test fun test_the_radio_over_a_file_that_is_not_in_the_queue() {
        dev.uri = "http://127.0.0.1:8780/media/99.flac?e=99"; dev.transport = "PAUSED_PLAYBACK"
        strict.source = "play"
        pl._poll()
        pl.pause()
        pl.resume()
        assertEqual(strict.told, listOf("own pause", "own play"), "the radio again, not the old file under it")
    }

    @Test fun test_the_music_of_another_server_that_does_not_answer() {
        dev.uri = "http://192.0.2.9:8780/media/7.flac?e=3"
        patch(otherserver, "follow", returnValue = null) {
            pl._poll()
            pl.pause()
            pl.resume()
        }
        assertEqual(strict.told, listOf("Pause", "Play"))
    }

    @Test fun test_the_answer_does_not_wait_for_the_questions() {
        val asked = mutableListOf<Any?>()
        val real = dev.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            asked.add(action)
            return real(serviceType, action, args)
        }

        pl._wake.clear()
        val now = time.time() + 30
        val cancel: Mock
        val s: Dict
        patch(dev, "call", ::call) { patch(time, "time", { now }) { patch(pl.lev, "cancel") { cancel_ ->
            cancel = cancel_
            s = pl.pause()
        } } }
        assertEqual(Triple(asked, s["playing"], s["transport"]), Triple(listOf("Pause"), false, "PAUSED_PLAYBACK"))
        assertTrue(pl._wake.isSet(), "the poll comes right after")
        assertAlmostEqual(float(s["position"]), 50, delta = 2, msg = "where it is now, not where the last poll saw it")
        assertIsNone(pl.clock.position(now), "a Play before that poll does not go on from the old clock")
        cancel.assertCalled()
    }

    @Test fun test_a_pause_that_was_not_the_last_word_is_not_answered_as_one() {
        for (so in listOf(null, "")) {  // it gave way to a play, or was taken and the play came right after; and a refusal is looked at by the poll
            subTest("so" to so) {
                fun command(): String? {
                    pl._newCommand()
                    return so
                }

                patch(pl, "_command", ::command) {
                    assertTrue(pl.pause()["playing"])
                }
            }
        }
    }

    @Test fun test_a_refused_pause_and_a_new_track_wait_for_the_poll() {
        fun started(): String {
            pl._started += 1
            return ""
        }

        for (command in listOf({ "PAUSED_PLAYBACK" }, ::started)) {
            patch(pl, "_command", command) { patch(pl, "_refresh") { asked ->
                pl.pause()
                asked.assertCalledOnce()
            } }
        }
    }

    @Test fun test_the_place_is_never_past_the_end() {
        val now = time.time() + 3600
        patch(time, "time", { now }) {
            assertEqual(pl.pause()["position"], pl.duration)
        }
    }

    /** On a device without an API of its own, too. */
    @Test fun test_a_file_that_is_not_ours_waits_for_the_poll() {
        dev.uri = "http://192.0.2.9/radio.mp3"
        patchDict(streammagic._known, mapOf(dev.udn to false)) { patch(streammagic, "nowPlaying", returnValue = null) {
            pl._poll()
            assertTrue(pl.external)
            patch(pl, "_refresh") { asked ->
                pl.pause()
                asked.assertCalledOnce()
            }
        } }
    }

    @Test fun test_put_right_when_the_device_says_otherwise() {
        pl.pause()
        dev.transport = "PLAYING"
        pl._poll()
        assertTrue(pl.state()["playing"])
    }

    @Test fun test_a_poll_from_before_the_pause_does_not_undo_it() {
        val real = dev.call; val late = mutableListOf<Any?>()

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val answer = real(serviceType, action, args)
            if (action == "GetTransportInfo" && !truthy(late)) {
                late.add(true)
                pl.pause()
            }
            return answer
        }

        patch(dev, "call", ::call) {
            pl._poll()
        }
        assertFalse(pl.state()["playing"])
    }

    @Test fun test_paused_right_after_another_track_was_picked() {
        poll("PLAYING", 150)
        dev.transport = "STOPPED"
        pl.playTracks(listOf(1, 2, 3), 2)
        assertLess(pl.pause()["position"], 5, "not the place in the track before")
    }

    // ── another source ──

    open fun radio(state: String) {
        dev.transport = "STOPPED"; dev.uri = ""; strict.source = state
        pl._poll()
        assertTrue(pl.state()["external"])
    }

    @Test fun test_the_radio_twice() {
        radio("play")
        for (_ in 0 until 2) {
            pl.pause()
        }
        for (_ in 0 until 2) {
            pl.resume()
        }
        assertEqual(strict.told, listOf("own pause", "own pause", "own play", "own play"))
    }

    @Test fun test_the_radio_stopped() {
        radio("play")
        settled()
        strict.source = "stop"
        patch(streammagic, "control", sideEffect = no()) {
            pl.pause()
        }
    }

    @Test fun test_refused_right_after_the_radio_was_started() {
        radio("pause")
        val now = time.time()
        patch(time, "time", { now }) {  // it stands still: a busy machine would else use up the moment before the second try
            pl.resume()
            strict.source = "pause"  // its answer is late
            patch(player, "SETTLES", 0.1) { patch(streammagic, "control", sideEffect = no()) { control ->
                patch(pl, "_otherState", returnValue = "play") { assertRaises<UpnpError> {
                    pl.pause()
                } }
                assertGreater(control.callCount, 1, "tried again first")
            } }
        }
    }

    open fun no(): UpnpError {
        return UpnpError("no", "400")
    }

    /** Taken over once: a pause of ours a moment ago does not hide it again. */
    @Test fun test_another_source_with_our_track_paused_for_long() {
        pl.pause()
        settled()
        strict.source = "play"
        pl._poll()
        pl._switchedAt = time.time()
        pl._poll()
        assertTrue(pl.state()["external"])
    }

    @Test fun test_the_radio_started_again_on_the_device() {
        radio("pause")
        strict.source = "play"
        pl.pause()
        assertEqual(strict.told, listOf("own pause"))
    }

    @Test fun test_another_source_over_our_paused_track() {
        pl.pause()
        strict.source = "play"
        pl._poll()
        assertFalse(pl.state()["external"], "right after our own pause: not yet")
        val now = time.time()
        patch(time, "time", { now + player.SETTLES + 0.1 }) {
            pl._poll()
            assertTrue(pl.state()["external"])
            strict.told.clear()
            pl.pause()
        }
        assertEqual(strict.told, listOf("own pause"))
    }

    /** One "buffering" or a missed answer: it is the other source again with the next answer. */
    @Test fun test_a_hiccup_of_the_other_source() {
        pl.pause()
        settled()
        strict.source = "play"
        pl._poll()
        for (now in listOf(dictOf(*strict.now(null).pairs, "state" to "buffering"), null)) {
            patch(streammagic, "nowPlaying", returnValue = now) {
                pl._poll()
            }
            pl._poll()
            assertTrue(pl.state()["external"], now)
        }
    }

    @Test fun test_the_radio_switched_on_at_the_end_of_a_track() {
        pl.lastPlayingPosition = pl.duration
        for (justResumed in listOf(false, true)) {
            pl._switchedAt = if (justResumed) time.time() else 0.0
            pl.wasPlaying = true
            dev.transport = "STOPPED"; strict.source = "play"
            patch(pl, "_playAt") { start ->
                pl._poll()
                start.assertNotCalled()
            }
        }
    }
}


class WordsTest : TestCase() {
    @Test fun test_a_device_that_is_only_busy_has_not_turned_its_volume_off() {
        val fault = device._soapFault("SetVolume", b("<html>busy"))
        assertEqual(Pair(fault.code, fault.status), Pair("", 0), "no UPnP code: not a refusal of the volume")
    }

    @Test fun test_a_refusal_in_plain_words() {
        val dev = test_player_logic.ScriptedRenderer(udn = "uuid:words")
        val no = urllib.error.HTTPError("http://x", 400, "Bad Request", null, null)
        addCleanup { no.close() }
        patchDict(streammagic._known, mapOf(dev.udn to true)) { patch(device, "httpGet", sideEffect = no) {
            for ((action, words) in listOf(Pair("pause", "Scripted refused pause for what it plays now"), Pair("next", "Scripted refused the next track for what it plays now"))) {
                val e = assertRaises<UpnpError> {
                    streammagic.control(dev, action)
                }
                assertEqual(str(e), words)
            }
        } }
    }
}

