/** Player decisions against a scripted renderer (no network, no audio files): stop on the device, end of track,
 * duration reset, a renderer found again at a new address, a damaged queue file. */
package test_player_logic

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.handler.Handler
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.RC
import server.upnp.device.Service
import server.upnp.device.UpnpError
import testing.*

/** What stands in for a device's `call`: the service, the action, what goes with it. */
typealias Answers = (Any?, Any?, Array<out Pair<String, Any?>>) -> Any?


/** Answers GetTransportInfo / GetPositionInfo from its fields and records every action. */
open class ScriptedRenderer(udn: String = "uuid:scripted", host: String = "10.0.0.20") : Device(
        "http://$host:8050/desc.xml", udn, "Scripted", "Test", "Renderer", "",
        listOf(AVT, RC).associate { t -> t to Service(t, "http://$host/ctl", "http://$host/evt") }.toMutableMap()) {
    @Volatile var transport = "STOPPED"; @Volatile var uri = ""; @Volatile var rel = 0; @Volatile var dur = 0
    var calls: MutableList<String> = sharedList()
    @Volatile var level = 30

    /** `dev.call = other`, as Python lets one do: what answers for this one device from now on. Read: what answers now. */
    var call: Answers
        get() = original(this, "call").let { now -> { serviceType, action, args -> now(serviceType, action, args) } }
        set(other) = setattr(this, "call", other)

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        calls.add(action)
        if (action == "SetAVTransportURI") {
            uri = args.toMap()["CurrentURI"] as String; rel = 0; dur = 0  // a new track: its length is not known yet
        } else if (action == "Play") {
            transport = "PLAYING"
        } else if (action == "Stop") {
            transport = "STOPPED"
        }
        if (action == "GetTransportInfo") {
            return mutableMapOf("CurrentTransportState" to transport)
        }
        if (action == "GetPositionInfo") {
            return mutableMapOf(
                "TrackURI" to uri,
                "RelTime" to "0:${f(rel.floorDiv(60), "02d")}:${f(rel.mod(60), "02d")}",
                "TrackDuration" to "0:${f(dur.floorDiv(60), "02d")}:${f(dur.mod(60), "02d")}",
            )
        }
        if (action == "GetVolume") {
            return mutableMapOf("CurrentVolume" to str(level))
        }
        return mutableMapOf()
    }
}


/** Like the Evo: every SetNextAVTransportURI adds to its own queue (it does not replace the next one), it goes on
 * by itself through that queue, and GetMediaInfo tells the last next it was given. */
open class QueueingRenderer(udn: String = "uuid:queueing") : ScriptedRenderer(udn = udn) {
    var own: MutableList<String> = mutableListOf()
    var nextUri = ""

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action == "SetAVTransportURI") {
            own = mutableListOf(args.toMap()["CurrentURI"] as String); nextUri = ""
        } else if (action == "SetNextAVTransportURI") {
            own.add(if (uri in own) own.indexOf(uri) + 1 else len(own), args.toMap()["NextURI"] as String)
            nextUri = args.toMap()["NextURI"] as String
        } else if (action == "GetMediaInfo") {
            return mutableMapOf("NextURI" to nextUri)
        }
        return super.call(serviceType, action, *args)
    }

    /** The current track ends: on to the next of its own queue, or stopped. */
    open fun trackEnds() {
        val i = own.indexOf(uri)
        if (i + 1 < len(own)) {
            uri = own[i + 1]; rel = 1
        } else {
            transport = "STOPPED"
        }
    }
}


open class PlayerLogicTest : TestCase() {
    lateinit var dev: ScriptedRenderer
    lateinit var pl: player.Player
    var firstUri = ""
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var saved: Triple<String, Path, Double>
        @BeforeClass @JvmStatic fun setUpClass() {
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            saved = Triple(config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
            config.PUBLIC_HOST = "127.0.0.1"; renderers.SETTINGS_FILE = root / "settings.json"
            player.POLL_SECONDS = 3600.0  // the tests drive the polls
            database.connect(root / "library.db", root / "user.db")
            val c = database.conn()
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
            for (n in listOf(1, 2, 3)) {
                c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                          " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
            }
            c.commit()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            val (PUBLIC_HOST_, SETTINGS_FILE_, POLL_SECONDS_) = saved; config.PUBLIC_HOST = PUBLIC_HOST_; renderers.SETTINGS_FILE = SETTINGS_FILE_; player.POLL_SECONDS = POLL_SECONDS_
            tmp.cleanup()
        }
    }

    override fun setUp() {
        dev = ScriptedRenderer()
        streammagic._known[dev.udn] = false  // the scripted renderer has no StreamMagic API
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")  // no SetNext: the server advances
        pl = player.Player(poll = false)
        pl.select(dev.udn)
        pl.playTracks(listOf(1, 2, 3), 0)
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.pop(dev.udn, null)
        }
    }

    open fun poll(transport: String, rel: Int, dur: Int = 200): Dict {
        dev.transport = transport; dev.rel = rel; dev.dur = dur
        pl._poll()
        return pl.state()
    }

    /** Not in Python: what the file is, for the line between the times. */
    @Test fun test_what_the_file_is_that_plays() {
        database.conn().execute("UPDATE tracks SET codec = 'flac', sample_rate = 96000, bits = 24 WHERE id = 1")
        val empty = player.Player(poll = false).state()
        assertEqual(Pair(empty["track"], empty["as_it_is"]), Pair(null, false), "nothing plays")
        pl.playTracks(listOf(1, 2), 0)
        fun file(s: Dict) = listOf(s["track"]["codec"], s["track"]["sample_rate"], s["track"]["bits"], s["as_it_is"])
        assertEqual(file(pl.state()), listOf("flac", 96000, 24, true))
        pl.next()
        assertEqual(file(pl.state()), listOf("", 0, 0, true), "a file that said nothing of itself")
        assertIn("track_format", hello.answer()["can"])
    }

    @Test fun test_end_of_track_moves_on() {
        poll("PLAYING", 197)
        val s = poll("STOPPED", 0)
        assertEqual(s["index"], 1)  // the renderer finished Song 1: Song 2 started
        assertEqual(dev.transport, "PLAYING")
    }

    /** The device refuses these actions from now on. Returns its real `call`. */
    open fun refuse(vararg actions: String): Answers {
        val real = dev.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action in actions) {
                throw UpnpError("${s(action)} refused")
            }
            return real(serviceType, action, args)
        }

        dev.call = ::call
        return real
    }

    open fun queueNow(): List<Any?> {
        return listOf(pl.queue.map { e -> e.entry }, pl.index, pl._original, pl.historyCursor)
    }

    @Test fun test_a_refused_command_leaves_the_queue_as_it_was() {
        poll("PLAYING", 100)
        val listen = dictOf("id" to 7, "track_id" to 3, "outcome" to "stopped", "position" to 50, "duration" to 200)
        val commands = mapOf<String, () -> Dict>(
            "another album" to { pl.playTracks(listOf(3, 2)) },
            "back into the history" to { pl.previous() },
            "play from the history" to { pl.playHistory(7) },
        )
        for (shuffled in listOf(false, true)) {
            pl.setShuffle(shuffled)
            poll("PLAYING", 2)  // at the start of the first track: Back goes into the history
            val before = queueNow(); val playing = dev.uri
            for ((name, command) in commands) {
                for (action in listOf("SetAVTransportURI", "Play")) {
                    subTest("action" to action, "shuffled" to shuffled, msg = name) { patch(history, "get", returnValue = listen) {
                        val version = pl.version; val real = refuse(action)
                        patch(history, "previousPlayable", returnValue = listen) { assertRaises<UpnpError> {
                            command()
                        } }
                        dev.call = real
                        dev.uri = playing  // what the pretend device has, also when only Play was refused
                        assertEqual(queueNow(), before)
                        assertNotEqual(pl.version, version, "the pages read their queue again")
                    } }
                }
            }
        }
    }

    @Test fun test_a_track_gone_from_the_library_does_not_move_the_place_in_the_queue() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val f = Path(tmp) / "q.json"
            for (playing in listOf(0, 1, 2)) {  // Song 1 has gone, the one that plays or one before it
                pl.queueFile = f
                pl.playTracks(listOf(1, 2, 3), playing)
                patch(database, "trackPaths", sideEffect = { ids: List<Long> -> ids.filter { n -> n != 1L }.associate { n -> n to "A/0$n.flac" }.toMutableMap() }) {
                    pl._saveQueue()
                }
                val again = player.Player(queueFile = f, poll = false)
                assertEqual(again.queue.map { e -> e.track }, listOf(2, 3))
                assertEqual(again.index, maxOf(0, playing - 1), playing)
            }
            pl.queueFile = null
        }
    }

    /** The device stays stopped on the track it was given, that long. */
    open fun stuck(seconds: Number = player.NOT_PLAYED_SECONDS + 1): Dict {
        dev.transport = "STOPPED"
        pl._poll()
        patch(time, "time", returnValue = time.time() + seconds.toDouble()) {
            dev.transport = "STOPPED"
            pl._poll()
            return pl.state()
        }
    }

    @Test fun test_a_track_the_device_does_not_play_is_passed_over_and_said() {
        var s = stuck(2)
        assertEqual(Pair(s["index"], s["error"]), Pair(0, ""), "it may still start")
        s = stuck()
        assertEqual(s["index"], 1)
        assertIn("Scripted could not play Song 1", s["error"])
        s = poll("PLAYING", 1)
        assertIn("Song 1", s["error"], "still said while the next one plays")
        patch(time, "time", returnValue = time.time() + 60) {
            assertEqual(pl.state()["error"], "")
        }
        poll("PLAYING", 197)
        assertEqual(poll("STOPPED", 0)["index"], 2)
        s = stuck()  // the last of the queue
        assertEqual(Pair(s["index"], s["playing"]), Pair(2, false))
        assertIn("could not play Song 3", s["error"])
    }

    // ── found by reading all of it ──

    /** The player of one more device. */
    open fun other(dev: ScriptedRenderer, actions: List<String> = listOf("SetAVTransportURI", "Play")): player.Player {
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        addCleanup { renderers._devices.pop(dev.udn, null) }
        player._actionCache[dev.udn] = actions.toMutableSet()
        val pl = player.Player(poll = false, udn = dev.udn)
        pl.device = dev
        return pl
    }

    @Test fun test_the_server_started_again_while_music_plays_and_moves_on_at_the_end() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            poll("PLAYING", 100)
            pl.queueFile = Path(tmp) / "q.json"
            pl.version += 1
            pl._saveQueue()
            pl = player.Player(queueFile = pl.queueFile, poll = false)
            pl.device = dev
            poll("PLAYING", 150)
            poll("PLAYING", 197)
            assertEqual(Pair(poll("STOPPED", 0)["index"], dev.transport), Pair(1, "PLAYING"))
        }
    }

    @Test fun test_played_again_on_the_device_itself_it_moves_on_too() {
        for (how in listOf("its remote", "silent for long")) {
            subTest(how) {
                pl.playTracks(listOf(1, 2, 3), 0)
                poll("PLAYING", 100)
                if (how == "its remote") poll("STOPPED", 0) else pl._gone()
                poll("PLAYING", 100)
                poll("PLAYING", 197)
                assertEqual(poll("STOPPED", 0)["index"], 1)
            }
        }
    }

    @Test fun test_a_stop_near_the_end_stays_a_stop_also_when_the_device_says_playing_once_more() {
        poll("PLAYING", 196)
        pl.stop()
        poll("PLAYING", 197)
        assertEqual(Pair(poll("STOPPED", 0)["index"], dev.transport), Pair(0, "STOPPED"))
    }

    @Test fun test_a_track_that_left_the_library_is_passed_over() {
        addCleanup { database.conn().execute("UPDATE tracks SET id = id - 900 WHERE id > 900") }
        val gone = { n: Int -> database.conn().execute("UPDATE tracks SET id = id + 900 WHERE id = ?", n) }
        gone(2)
        poll("PLAYING", 197)
        assertEqual(Pair(poll("STOPPED", 0)["index"], dev.transport), Pair(2, "PLAYING"))
        pl.previous()
        assertEqual(pl.index, 0)
        assertEqual(pl.next()["index"], 2)
        assertFalse(pl.state()["has_next"])
        pl.playTracks(listOf(1, 2, 3), 0)
        gone(3)
        assertFalse(pl.state()["has_next"])
        poll("PLAYING", 197)
        val s = poll("STOPPED", 0)
        assertEqual(Triple(s["index"], s["error"], pl.ended), Triple(0, "", true))
    }

    @Test fun test_a_device_that_is_off_does_not_take_the_music() {
        val off = ScriptedRenderer("uuid:off", "10.0.0.33")
        off.name = "Shed"
        val dst = other(off)
        patcher(off, "call", sideEffect = UpnpError("Shed unreachable: timed out")).start()
        for (everything in listOf(false, true)) {
            poll("PLAYING", 100)
            assertRaisesRegex<UpnpError>("Shed does not answer: the music stays where it is") {
                player.transfer(pl, dst, everything)
            }
            assertEqual(Triple(dev.transport, len(pl.queue), dst.queue), Triple("PLAYING", 3, listOf<Any?>()))
        }
    }

    @Test fun test_a_stopped_queue_moves_to_a_device_with_something_paused_and_play_is_for_the_queue() {
        val two = ScriptedRenderer("uuid:two", "10.0.0.21")
        val dst = other(two)
        dst.playTracks(listOf(3), 0)
        two.transport = "PAUSED_PLAYBACK"; two.rel = 50; two.dur = 200
        dst.pollOnce()
        poll("PLAYING", 50)
        poll("STOPPED", 0)
        player.transfer(pl, dst, true)
        dst.resume()
        assertEqual(Triple(dst._queuePos(two.uri), two.transport, dst.state()["external"]), Triple(0, "PLAYING", false))
    }

    open fun later(seconds: Number, transport: String, rel: Int): Dict {
        val real = original(time, "time")
        patch(time, "time", sideEffect = { float(real()) + seconds.toDouble() }) {
            return poll(transport, rel)
        }
    }

    @Test fun test_a_pause_at_the_change_of_tracks_stays_one_when_the_device_stops_by_itself() {
        val standby = dictOf("standby" to true, "volume_db" to null, "volume_percent" to null)
        for (asleep in listOf(false, true)) {
            pl.playTracks(listOf(1, 2, 3), 0)
            poll("PLAYING", 197)
            dev.uri = pl._item(1).first
            poll("PAUSED_PLAYBACK", 0)
            if (asleep) {
                patch(streammagic, "zone", returnValue = standby) {
                    later(1300, "PAUSED_PLAYBACK", 0)
                }
            }
            for (seconds in listOf(3600, 3601, 3608)) {
                later(seconds, if (asleep) "NO_MEDIA_PRESENT" else "STOPPED", 0)
            }
            assertEqual(Pair(pl.index, dev.transport), Pair(1, if (asleep) "NO_MEDIA_PRESENT" else "STOPPED"))
        }
    }

    @Test fun test_a_track_it_cannot_play_started_while_the_device_was_paused() {
        poll("PAUSED_PLAYBACK", 50)
        pl.jump(1)
        poll("PAUSED_PLAYBACK", 50)  // from before
        var s: Any? = null
        for (seconds in listOf(2, 9)) {
            s = later(seconds, "STOPPED", 0)
        }
        assertEqual(Pair(s["index"], dev.transport), Pair(2, "PLAYING"))
    }

    @Test fun test_next_and_stop_on_the_remote_while_the_track_loads() {
        poll("PLAYING", 50)
        dev.uri = pl._item(1).first
        poll("TRANSITIONING", 0, 0)
        for (seconds in listOf(1, 3, 8)) {
            later(seconds, "STOPPED", 0)
        }
        assertEqual(Pair(pl.index, dev.transport), Pair(1, "STOPPED"))
    }

    @Test fun test_a_stop_near_the_end_that_the_device_is_slow_to_take() {
        poll("PLAYING", 196)
        val real = dev.call

        fun slow(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Stop") {
                poll("PLAYING", 197)
                poll("STOPPED", 0)
            }
            return real(serviceType, action, args)
        }

        patch(dev, "call", ::slow) {
            pl.stop()
        }
        assertEqual(Pair(pl.index, dev.transport), Pair(0, "STOPPED"))
    }

    @Test fun test_a_stop_near_the_end_and_a_device_that_is_late() {
        poll("PLAYING", 195)
        pl.stop()
        later(3.5, "PLAYING", 199)
        later(4.5, "STOPPED", 0)
        assertEqual(Pair(pl.index, dev.transport), Pair(0, "STOPPED"))
    }

    @Test fun test_a_pause_between_two_tracks_and_a_device_that_is_late() {
        poll("PLAYING", 197)
        val real = dev.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Pause") {
                dev.transport = "STOPPED"
                val refused = UpnpError("701")
                refused.code = "701"
                throw refused
            }
            return real(serviceType, action, args)
        }

        pl._said = Pair("", 0.0)  // it was started a while ago
        patch(dev, "call", ::call) {
            pl.pause()
        }
        poll("PLAYING", 199)
        poll("STOPPED", 0)
        assertEqual(Pair(pl.index, dev.transport), Pair(0, "STOPPED"))
    }

    @Test fun test_the_sleep_timers_hour_passed_while_the_server_was_away() {
        poll("PLAYING", 100)
        with_(tempfile.TemporaryDirectory()) { tmp ->
            pl.queueFile = Path(tmp) / "queue.json"
            pl.sleep.set(10.0)
            pl.sleep.at = time.time() - 3600
            pl.version += 1
            pl._saveQueue()
            pl = player.Player(queueFile = pl.queueFile, poll = false)
            pl.device = dev
            poll("PLAYING", 150)
            poll("PLAYING", 197)
            poll("STOPPED", 0)
        }
        assertEqual(Pair(pl.index, dev.transport), Pair(0, "STOPPED"))
    }

    @Test fun test_another_app_took_over_before_our_track_was_seen() {
        dev.uri = "http://10.0.0.99/x.mp3"
        later(5, "PLAYING", 5)
        dev.uri = ""
        for (seconds in listOf(6, 9, 15)) {
            later(seconds, "STOPPED", 0)
        }
        assertEqual(Pair(pl.index, dev.uri), Pair(0, ""))
    }

    @Test fun test_a_radio_is_still_on_when_one_question_has_no_answer() {
        val radio = dictOf("state" to "play", "title" to "R", "artist" to "", "album" to "", "art_url" to "", "source" to "Radio", "position" to 5, "duration" to 0, "encoding" to "")
        poll("PLAYING", 50)
        dev.uri = ""
        patch(streammagic, "nowPlaying", sideEffect = listOf(radio, null)) { patchDict(streammagic._known, mapOf(dev.udn to true)) {
            assertEqual(listOf(10, 11).map { n -> later(n, "STOPPED", 0)["external"] }, listOf(true, true))
        } }
    }

    @Test fun test_a_device_that_answers_only_once_it_is_awake_takes_the_music() {
        val two = ScriptedRenderer("uuid:two", "10.0.0.21")
        val dst = other(two)
        dst.pollOnce()
        dst.standby = true
        val awake = mutableListOf<Any?>(); val real = two.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (!truthy(awake)) {
                throw UpnpError("no answer")
            }
            return real(serviceType, action, args)
        }

        poll("PLAYING", 100)
        patch(two, "call", ::call) { patch(streammagic, "setPower", sideEffect = { dev: Any?, on: Any? -> awake.add(on) }) {
            assertTrue(player.transfer(pl, dst, false))
        } }
        assertEqual(two.transport, "PLAYING")
    }

    @Test fun test_a_next_track_taken_out_does_not_play_on_a_device_that_kept_it() {
        for ((tracks, plays) in listOf(Pair(Triple(1, 2, 3), "PLAYING"), Pair(Pair(1, 2), "STOPPED"))) {
            val dev = QueueingRenderer()
            val pl = other(dev, listOf("SetNextAVTransportURI"))
            val real = dev.call

            fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
                if (action == "SetNextAVTransportURI" && !truthy(args.toMap()["NextURI"])) {
                    throw UpnpError("402")
                }
                return real(serviceType, action, args)
            }

            dev.call = ::call
            pl.playTracks(longs(tracks.toMutableList()), 0)
            dev.transport = "PLAYING"; dev.rel = 100; dev.dur = 200
            pl._poll()
            pl.remove(1)
            dev.rel = 199
            pl._poll()
            (dev as QueueingRenderer).trackEnds()  // on to the one that was taken out
            pl._poll()
            assertEqual(Pair(dev.transport, pl.state()["external"]), Pair(plays, false))
            if (plays == "PLAYING") {
                assertEqual(Pair(pl._queuePos(dev.uri), pl.queue[pl.index].track), Pair(1, 3))
            }
        }
    }

    @Test fun test_a_next_track_that_the_device_cannot_play_is_passed_over_too() {
        poll("PLAYING", 197)
        dev.uri = pl._item(1).first  // it went on by itself
        poll("TRANSITIONING", 0, 0)
        val s = stuck()
        assertEqual(s["index"], 2)
        assertIn("could not play Song 2", s["error"])
    }

    @Test fun test_the_end_of_a_track_seen_while_the_device_changes_over() {
        poll("PLAYING", 197)
        poll("TRANSITIONING", 199)
        assertEqual(poll("STOPPED", 0)["index"], 1)
    }

    @Test fun test_after_the_sleep_timer_the_next_track_begins_at_its_start() {
        patch(player, "_resumePoint", returnValue = 120.0) { patch(pl, "_seekOncePlaying") { seek ->
            pl.setSleep(after = "track")
            poll("PLAYING", 197)
            assertEqual(poll("STOPPED", 0)["index"], 1)
            pl.resume()
            assertEqual(Pair(pl.index, seek.callCount), Pair(1, 0))
            poll("PLAYING", 60)
            poll("STOPPED", 0)
            pl.resume()
            seek.assertCalledOnceWith(120.0)  // stopped part way: from there, as ever
        } }
    }

    @Test fun test_what_another_app_played_is_over_and_our_queue_shows_again() {
        poll("PLAYING", 100)
        dev.uri = "http://10.0.0.99/x.mp3"
        assertTrue(poll("PLAYING", 5)["external"])
        dev.uri = ""
        val s = poll("NO_MEDIA_PRESENT", 0)
        assertEqual(Triple(s["external"], s["track"]["title"], s["has_next"]), Triple(false, "Song 1", true))
    }

    @Test fun test_a_queue_changed_just_before_the_server_stops_is_kept() {
        with_(tempfile.TemporaryDirectory()) { tmp -> patchDict(player._zones, mapOf(dev.udn to pl), clear = true) {
            pl.queueFile = Path(tmp) / "q.json"
            pl.add(listOf(1))
            player.keepPlaces()
            assertEqual(len(player.Player(queueFile = pl.queueFile, poll = false).queue), 4)
            pl.queueFile = null
        } }
    }

    @Test fun test_one_queue_that_cannot_be_saved_keeps_no_other_from_it() {
        val broken = player.Player(poll = false)
        val saveQueue = patcher(broken, "_saveQueue", sideEffect = sqlite3.OperationalError("database is locked")).start()
        with_(tempfile.TemporaryDirectory()) { tmp -> patchDict(player._zones, mapOf("a" to broken, dev.udn to pl), clear = true) {
            pl.queueFile = Path(tmp) / "q.json"
            pl.add(listOf(1))
            player.keepPlaces()
            assertTrue(saveQueue.called)
            assertEqual(len(player.Player(queueFile = pl.queueFile, poll = false).queue), 4)
            pl.queueFile = null
        } }
    }

    @Test fun test_two_that_save_the_queue_at_once_leave_the_newer_one() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            pl.queueFile = Path(tmp) / "q.json"
            val real = original(database, "trackPaths"); val inside = threading.Event(); val go = threading.Event()

            fun slowly(ids: Any?): Any? {
                val paths = real(ids)
                inside.set()
                go.wait(5)
                return paths
            }

            val older: threading.Thread
            patch(database, "trackPaths", sideEffect = ::slowly) {
                older = threading.Thread(target = { pl._saveQueue() })
                pl.version += 1
                older.start()
                assertTrue(inside.wait(5))
            }
            pl.add(listOf(1))
            pl._saveQueue()
            go.set()
            older.join(5)
            assertEqual(len(player.Player(queueFile = pl.queueFile, poll = false).queue), 4)
            pl.queueFile = null
        }
    }

    @Test fun test_a_few_in_a_row_and_it_stays_there() {
        pl.add(listOf(1, 2, 3))
        for (index in listOf(1, 2)) {
            assertEqual(stuck()["index"], index)
        }
        val s = stuck()
        assertEqual(s["index"], 2)
        assertIn("3 tracks in a row", s["error"])
        val plays = dev.calls.count { it == "Play" }
        stuck()
        assertEqual(dev.calls.count { it == "Play" }, plays, "nothing more is tried")
    }

    @Test fun test_a_track_shorter_than_a_look_at_the_device_was_played() {
        val real = original(database, "getTrack")
        patch(database, "getTrack", sideEffect = { n: Any? -> dictOf(*real(n).pairs, "duration" to (if (n < 3) 0.6 else 200)) }) {
            for (index in listOf(1, 2)) {
                val s = stuck(1)
                assertEqual(Pair(s["index"], s["error"]), Pair(index, ""))
            }
        }
    }

    @Test fun test_a_stop_is_no_track_that_cannot_be_played() {
        pl.stop()  // before it was seen playing
        assertEqual(Pair(stuck()["index"], pl.error), Pair(0, ""))
        pl.jump(0)
        poll("PLAYING", 50)
        assertEqual(Pair(stuck()["index"], pl.error), Pair(0, ""), "stopped on the device in the middle")
    }

    @Test fun test_a_fault_in_one_poll_is_over_with_the_next_good_one() {
        patch(pl, "_poll", sideEffect = ValueError("odd")) {
            pl.pollOnce()
        }
        assertIn("odd", pl.state()["error"])
        pl.pollOnce()
        assertEqual(pl.state()["error"], "")
    }

    @Test fun test_a_page_does_not_wait_for_a_slow_device() {
        poll("PLAYING", 100)
        val before = pl.glance()
        val there = threading.Event(); val go = threading.Event()
        val real = dev.call

        fun slow(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "SetAVTransportURI") {
                there.set()
                go.wait(10)
                throw UpnpError("no answer")
            }
            return real(serviceType, action, args)
        }

        dev.call = ::slow

        fun play() {
            assertRaises<UpnpError> {
                pl.playTracks(listOf(3, 2))
            }
        }

        val t = threading.Thread(target = { play() })
        t.start()
        there.wait(5)
        try {
            val began = time.monotonic()
            val s = pl.glance()
            assertLess(time.monotonic() - began, 2)
            assertEqual(dictOf(*s.pairs, "server_time" to 0), dictOf(*before.pairs, "server_time" to 0), "what was known just before")
            assertGreaterEqual(s["server_time"], before["server_time"])
        } finally {
            go.set()
            t.join()
            dev.call = real
        }
        assertEqual(pl.glance()["track"]["title"], "Song 1")
    }

    /** A command holds the lock, as one on its way to a slow device does. */
    open fun held(): threading.Event {
        val there = threading.Event(); val go = threading.Event()

        fun hold() {
            pl.lock.hold {
                there.set()
                go.wait(10)
            }
        }

        val t = threading.Thread(target = { hold() })
        t.start()
        there.wait(5)
        addCleanup { t.join() }
        addCleanup { go.set() }
        return go
    }

    @Test fun test_the_volume_is_the_last_known_one_also_while_a_command_is_on_its_way() {
        poll("PLAYING", 100)
        assertEqual(pl.glance()["volume"], 30)
        dev.level = 45  // and nobody looks
        pl.setVolume(45)
        held()
        assertEqual(pl.glance()["volume"], 45)
    }

    @Test fun test_a_change_of_the_volume_during_a_command_is_told_at_once() {
        poll("PLAYING", 100)
        pl.glance()
        val go = held()
        dev.level = 45
        val t = threading.Thread(target = { pl.setVolume(45) })
        t.start()
        val until = time.monotonic() + 5
        var v: Any?
        while (true) {
            v = pl.glance()["volume"]
            if (!(v != 45 && time.monotonic() < until)) break
            // nothing
        }
        val waits = t.isAlive()
        go.set()
        t.join()
        assertEqual(Pair(v, waits), Pair(45, true), "told at once; the answer to the change itself waits for the command")
    }

    @Test fun test_the_levelling_changes_the_volume_too() {
        poll("PLAYING", 100)
        pl.lev.base = -30.0; pl.volumeDb = -30.0
        patch(renderers, "dbAtStep", { _: Any?, step: Any? -> step - 60.0 }) {
            pl.lev._apply(-12.0, "an album")
        }
        assertIn("SetVolume", dev.calls)
        assertEqual(Pair(pl.volume, pl.volumeDb), Pair(18, -42.0))
    }

    @Test fun test_what_was_known_long_ago_is_not_what_was_known_just_before() {
        poll("PLAYING", 100)
        pl.glance()
        pl.pollOnce()
        assertEqual(len(pl._lastState), 1)
        patch(player, "KNOWN_FOR", 0) {
            pl.pollOnce()
        }
        assertEqual(pl._lastState, dictOf(), "who looks next waits for the lock, as at the first look")
    }

    @Test fun test_a_reading_from_before_a_change_of_the_volume_is_dropped() {
        poll("PLAYING", 100)
        val real = dev.call; val changed = mutableListOf<Any?>()

        fun slowAnswer(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val out = real(serviceType, action, args)
            if (action == "GetVolume" && !truthy(changed)) {
                changed.add(1)
                dev.level = 45
                pl.setVolume(45)  // while this poll waits for the device, which said 30
            }
            return out
        }

        patch(dev, "call", ::slowAnswer) {
            pl.pollOnce()
        }
        assertEqual(pl.state()["volume"], 45)
        dev.level = 20  // the knob
        pl.pollOnce()
        assertEqual(pl.state()["volume"], 20)
    }

    @Test fun test_a_poll_from_before_a_track_change_is_dropped() {
        poll("PLAYING", 197)
        val realCall = dev.call

        fun slowAnswer(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            val out = realCall(serviceType, action, args)
            if (action == "GetPositionInfo") {
                pl.next()  // the user skips while this poll waits for the renderer
                return dictOf(*out.pairs, "TrackURI" to firstUri, "RelTime" to "0:03:17")  // describes Song 1
            }
            return out
        }

        firstUri = dev.uri
        dev.call = ::slowAnswer
        pl._poll()
        dev.call = realCall
        assertEqual(pl.state()["index"], 1)  // still Song 2: the stale answer was ignored
    }

    @Test fun test_a_seek_shows_its_target_until_the_device_gets_there() {
        poll("PLAYING", 20)
        val realCall = dev.call
        dev.call = { st, action, a -> if (action == "Seek") dictOf() else realCall(st, action, a) }  // slow to move
        var s = pl.seek(150.0)
        assertAlmostEqual(float(s["position"]), 150, delta = 1, msg = "the target, not the old place")
        assertIsNone(s["clock"], "the precise clock waits for real readings")
        s = poll("PLAYING", 21)
        assertAlmostEqual(float(s["position"]), 150, delta = 1, msg = "the device still reports its old place")
        s = poll("PLAYING", 151)
        assertEqual(s["position"], 151, "the device is there: its own word again")
        assertIsNone(pl._seekHold)
        dev.call = realCall
    }

    @Test fun test_a_seek_the_device_never_makes_gives_way() {
        poll("PLAYING", 20)
        pl.seek(150.0)
        pl._seekHold!!.at -= player.Player.SEEK_HOLD + 1  // the hold has run out
        val s = poll("PLAYING", 25)
        assertEqual(s["position"], 25)
    }

    /** The device takes the Seek but keeps reporting its old place for a while. */
    open fun slowSeek() {
        val realCall = dev.call
        dev.call = { st, action, a -> if (action == "Seek") dictOf() else realCall(st, action, a) }
        addCleanup { setattr(dev, "call", realCall) }
    }

    /** The device starts the next track before it reports the seek: that track's own position at once, and the
     * precise clock reads it (a seek's target belongs to the track it was made in). */
    @Test fun test_a_seek_near_the_end_then_the_device_moves_on() {
        poll("PLAYING", 20)
        slowSeek()
        pl.seek(197.0)
        dev.uri = pl._item(1).first  // gapless: the device plays Song 2
        val s = poll("PLAYING", 1)
        assertEqual(Pair(s["index"], s["position"]), Pair(1, 1), "Song 2's own position, not Song 1's seek target")
        assertIsNone(pl._seekHold)
        assertIsNotNone(s["clock"], "the precise clock reads the device again")
    }

    @Test fun test_a_seek_while_paused_holds_its_target_still() {
        poll("PAUSED_PLAYBACK", 20)
        slowSeek()
        pl.seek(150.0)
        pl._seekHold!!.seen -= 2  // two seconds pass, paused
        var s = poll("PAUSED_PLAYBACK", 20)
        assertEqual(s["position"], 150, "paused: the target does not move on")
        s = poll("PAUSED_PLAYBACK", 150)
        assertEqual(s["position"], 150)
        assertIsNone(pl._seekHold, "the device is there")
    }

    @Test fun test_buffering_after_a_seek_does_not_move_the_target_on() {
        poll("PLAYING", 20)
        slowSeek()
        pl.seek(150.0)
        val hold = pl._seekHold!!
        hold.at -= 5
        hold.seen -= 5  // sent 5 s ago, the device buffering since
        var s = poll("TRANSITIONING", 20)
        assertAlmostEqual(float(s["position"]), 150, delta = 0.1, msg = "buffering: still the target")
        hold.seen -= 1  // then a second of play from the target
        s = poll("PLAYING", 151)
        assertEqual(s["position"], 151, "the device's own word: no jump back when the hold would have run out")
        assertIsNone(pl._seekHold)
    }

    /** Presses of a device that takes each seek but does not say so yet: where each one went. */
    open fun jumps(vararg by: Int): List<String> {
        val sent = mutableListOf<String>(); val realCall = dev.call

        fun call(st: Any?, action: Any?, vararg a: Pair<String, Any?>): Any? {
            if (action != "Seek") {
                return realCall(st, action, a)
            }
            sent.add(a.toMap()["Target"] as String)
            return dictOf()
        }

        patch(dev, "call", ::call) {
            for (b in by) {
                pl.jumpBy(float(b))
            }
        }
        return sent
    }

    @Test fun test_jumps_by_the_shared_rules() {
        for (c in json.loads((Path(__test__).parents[1] / "shared" / "cases" / "jump.json").readText())["cases"]) {
            subTest(c["name"] as String) {
                assertEqual(player.jumped(float(c["at"]), float(c["by"]), float(c["duration"])), c["to"])
            }
        }
    }

    @Test fun test_quick_jumps_add_up() {
        poll("PLAYING", 20)
        assertEqual(jumps(30, 30, 30, -30), listOf("0:00:50", "0:01:20", "0:01:50", "0:01:20"))
    }

    @Test fun test_small_quick_jumps_add_up_too() {
        for (state in listOf("PLAYING", "PAUSED_PLAYBACK")) {
            for ((by, there) in listOf(Pair(1, "123"), Pair(2, "246"), Pair(3, "369"), Pair(-2, "864"), Pair(5, "505"))) {
                pl._seekHold = null
                poll(state, 20)
                assertEqual(jumps(by, by, by).map { x -> x.at(-1) }.joinToString(""), there, Pair(state, by))
            }
        }
    }

    /** An episode is opened anew at its publisher for each jump: a device may say meanwhile that it stopped, or that it has nothing. */
    @Test fun test_jumps_while_the_device_is_silent_after_the_one_before() {
        val ours = dev.uri
        for ((state, uri) in listOf(Pair("STOPPED", ours), Pair("STOPPED", ""), Pair("NO_MEDIA_PRESENT", ""), Pair("TRANSITIONING", ours), Pair("TRANSITIONING", ""))) {
            subTest("state" to state, "uri" to truthy(uri)) {
                pl._seekHold = null
                dev.uri = ours
                poll("PLAYING", 20)
                val starts = dev.calls.count { it == "SetAVTransportURI" }
                var went = jumps(30)
                dev.uri = uri
                var s = poll(state, 0)
                assertAlmostEqual(float(s["position"]), 50, delta = 1)
                went += jumps(30)
                poll(state, 0)
                went += jumps(30)
                assertEqual(went, listOf("0:00:50", "0:01:20", "0:01:50"))
                dev.uri = ours
                s = poll("PLAYING", 111)
                assertEqual(Triple(s["index"], s["position"], s["transport"]), Triple(0, 111, "PLAYING"))
                assertFalse(pl.userStopped)
                assertEqual(dev.calls.count { it == "SetAVTransportURI" }, starts, "nothing was started anew")
            }
        }
    }

    @Test fun test_a_silence_after_the_device_was_there_goes_on_from_where_it_was() {
        poll("PLAYING", 20)
        jumps(30)
        poll("PLAYING", 50)
        poll("PLAYING", 58)
        val s = poll("STOPPED", 0)
        assertAlmostEqual(float(s["position"]), 58, delta = 1, msg = "not back to where the jump led")
        val heard = pl.listenHeard
        pl._lastPoll -= 3
        poll("STOPPED", 0)
        poll("PLAYING", 59)
        assertLess(pl.listenHeard - heard, 1, "a silence is not listened to")
    }

    @Test fun test_another_track_begins_while_the_device_thinks_about_a_seek() {
        poll("PLAYING", 20)
        val dev = pl.device as ScriptedRenderer
        val call = dev.call

        fun slow(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Seek") {
                pl._started += 1  // it began meanwhile
            }
            return call(service, action, args)
        }

        patch(dev, "call", ::slow) {
            pl.seek(100.0)
        }
        pl.lock.hold {
            assertFalse(pl._silentAfterASeek("STOPPED", "", null), "what was asked of the one before is not told of this one")
        }
    }

    @Test fun test_paused_and_the_device_has_nothing_after_a_seek_play_starts_it_anew() {
        poll("PAUSED_PLAYBACK", 20)
        pl.seek(100.0)
        assertEqual(poll("NO_MEDIA_PRESENT", 0)["transport"], "NO_MEDIA_PRESENT")
    }

    /** `now_playing`: our track by its name is no other source; another one is, and so is another address. */
    @Test fun test_the_devices_own_word_during_a_silence() {
        poll("PLAYING", 20)
        jumps(30)
        val (ours, theirs) = listOf(Pair("Song 1", "Artist"), Pair("The news", "")).map { (t, a) -> dictOf("state" to "play", "title" to t, "artist" to a) }
        pl.lock.hold {
            for ((state, uri, other, silent) in listOf(
                listOf("TRANSITIONING", "", ours, true), listOf("STOPPED", "", ours, true), listOf("STOPPED", "", theirs, false),
                listOf("TRANSITIONING", "http://10.0.0.9/stream", null, false), listOf("STOPPED", pl._item(1).first, null, false),
            )) {
                assertEqual(pl._silentAfterASeek(state as String, uri as String, other as Dict?), silent, Triple(state, uri, other))
            }
        }
    }

    @Test fun test_a_jump_back_from_the_end_and_a_long_silence_starts_nothing() {
        poll("PLAYING", 198)
        jumps(-60)
        poll("STOPPED", 0)
        pl._sought!!.at -= player.Player.SILENT
        val s = poll("STOPPED", 0)
        assertEqual(Pair(s["transport"], s["index"]), Pair("STOPPED", 0))
    }

    @Test fun test_a_device_that_stays_silent_after_a_jump_has_stopped() {
        poll("PLAYING", 20)
        jumps(30)
        poll("STOPPED", 0)
        pl._sought!!.at -= player.Player.SILENT
        val s = poll("STOPPED", 0)
        assertEqual(Pair(s["transport"], s["index"]), Pair("STOPPED", 0))
        assertTrue(pl.userStopped, "stopped on the device: it stays so")
        assertRaises<UpnpError> { pl.jumpBy(30.0) }
    }

    @Test fun test_stop_after_a_jump_is_a_stop() {
        poll("PLAYING", 20)
        jumps(30)
        pl.stop()
        assertEqual(poll("STOPPED", 0)["transport"], "STOPPED")
        assertRaises<UpnpError> { pl.jumpBy(30.0) }
    }

    @Test fun test_a_jump_to_the_end_and_the_track_is_over() {
        poll("PLAYING", 180)
        jumps(30)
        poll("PLAYING", 199)
        assertEqual(poll("STOPPED", 0)["index"], 1, "at once, the hold is not waited for")
    }

    @Test fun test_a_jump_just_after_the_device_went_on() {
        poll("PLAYING", 199)
        dev.uri = pl._item(1).first; dev.rel = 1  // gapless: Song 2 plays, and nobody has looked yet
        assertEqual(jumps(-30), listOf("0:00:00"), "the start of Song 2, not nearly the end of it")
        assertEqual(pl.index, 1)
    }

    @Test fun test_a_jump_before_the_device_says_how_long_the_track_is() {
        poll("PLAYING", 20)
        pl.duration = 0.0
        assertEqual(jumps(600), listOf("0:03:19"))
    }

    @Test fun test_a_jump_does_not_count_from_past_the_end() {
        poll("PAUSED_PLAYBACK", 199)
        pl.position = 204.0
        assertEqual(jumps(-30), listOf("0:02:50"))
    }

    @Test fun test_a_jump_while_a_track_is_to_go_on_somewhere() {
        poll("TRANSITIONING", 0)
        patch(time, "sleep") { patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            pl._seekOncePlaying(100.0)
            val goesOn = thread.callArgs.kwargs["target"] as () -> Any?
            assertEqual(jumps(30, 30), listOf<Any?>(), "nothing yet")
            dev.transport = "PLAYING"; pl.transport = "PLAYING"
            patch(pl, "_seekTo") { seek ->
                goesOn()
                seek.assertCalledOnceWith(160, kwargs = dictOf("byItself" to true, "only" to pl._started))
            }
            pl.seek(10.0)  // a tap on the bar meanwhile: that is the last word
            patch(pl, "_seekTo") { seek ->
                goesOn()
                seek.assertNotCalled()
            }
        } }
    }

    /** Slow to load, or paused meanwhile: a jump is a seek again. */
    @Test fun test_a_track_that_never_got_to_its_place() {
        poll("TRANSITIONING", 0)
        patch(time, "sleep") { patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            pl._seekOncePlaying(100.0)
            (thread.callArgs.kwargs["target"] as () -> Any?)()
        } }
        poll("PLAYING", 20)
        assertEqual(jumps(30), listOf("0:00:50"))
    }

    @Test fun test_a_refused_tap_leaves_the_place_to_go_on_at() {
        poll("TRANSITIONING", 0)
        patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) {
            pl._seekOncePlaying(100.0)
        }
        patch(dev, "call", sideEffect = UpnpError("busy")) { assertRaises<UpnpError> {
            pl.seek(50.0)
        } }
        assertEqual(pl._goesOn!![1], 100)
    }

    @Test fun test_a_jump_to_the_end_and_back_when_the_next_track_has_begun() {
        poll("PLAYING", 190)
        assertEqual(jumps(30), listOf("0:03:19"))
        dev.uri = pl._item(1).first; dev.rel = 1
        assertEqual(jumps(-30), listOf("0:00:00"))
    }

    @Test fun test_a_short_seek_is_held_no_longer_than_it_takes() {
        poll("PLAYING", 20)
        slowSeek()
        pl.seek(25.0)
        pl._seekHold!!.seen -= 2.8  // it says that it plays, and loads
        assertEqual(poll("PLAYING", 25)["position"], 25)
        assertIsNone(pl._seekHold)
    }

    @Test fun test_a_device_that_plays_before_it_answers() {
        for (by in listOf(-60, -4)) {
            poll("PLAYING", 100)
            pl._seekHold = null
            slowSeek()
            pl.seek(float(100 + by))
            pl._seekHold!!.sent -= 2.3  // it took so long to say yes, and played from there meanwhile
            poll("PLAYING", 102 + by)
            assertIsNone(pl._seekHold, by)
        }
    }

    @Test fun test_a_tap_refused_after_the_wait_is_over() {
        poll("TRANSITIONING", 0)
        val realCall = dev.call
        patch(time, "sleep") { patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            pl._seekOncePlaying(100.0)

            fun refusesLate(st: Any?, action: Any?, vararg a: Pair<String, Any?>): Any? {
                if (action == "Seek") {
                    dev.transport = "PLAYING"; pl.transport = "PLAYING"
                    (thread.callArgs.kwargs["target"] as () -> Any?)()
                    throw UpnpError("busy")
                }
                return realCall(st, action, a)
            }

            patch(dev, "call", ::refusesLate) { assertRaises<UpnpError> {
                pl.seek(50.0)
            } }
        } }
        poll("PLAYING", 20)
        assertEqual(jumps(30), listOf("0:00:50"))
    }

    @Test fun test_the_next_track_begins_while_it_loads_after_a_seek() {
        poll("PLAYING", 190)
        jumps(30)
        pl.transport = "TRANSITIONING"
        dev.uri = pl._item(1).first; dev.rel = 1
        assertEqual(jumps(-30), listOf("0:00:00"))
    }

    @Test fun test_a_press_reported_between_two_others() {
        poll("PAUSED_PLAYBACK", 20)
        assertEqual(jumps(2, 2), listOf("0:00:22", "0:00:24"))
        poll("PAUSED_PLAYBACK", 22)  // the first one is there
        assertEqual(jumps(2), listOf("0:00:26"))
    }

    @Test fun test_a_jump_is_for_the_track_it_was_made_in() {
        poll("PLAYING", 20)
        dev.calls.clear()
        pl._seekTo(50.0, pl.queue[1])
        assertNotIn("Seek", dev.calls)
    }

    @Test fun test_two_jumps_at_once_add_up() {
        poll("PAUSED_PLAYBACK", 20)
        val sent = mutableListOf<Any?>(); val realCall = dev.call

        fun call(st: Any?, action: Any?, vararg a: Pair<String, Any?>): Any? {
            if (action != "Seek") {
                return realCall(st, action, a)
            }
            time.sleep(0.1)  // a device takes its time: the other press comes meanwhile
            sent.add(a.toMap()["Target"] as String)
            return dictOf()
        }

        patch(dev, "call", ::call) {
            val presses = (0 until 3).map { _ -> threading.Thread(target = { pl.jumpBy(30.0) }) }
            for (t in presses) {
                t.start()
            }
            for (t in presses) {
                t.join()
            }
        }
        assertEqual(sent, listOf("0:00:50", "0:01:20", "0:01:50"))
    }

    @Test fun test_a_jump_counts_from_where_the_device_is_now() {
        poll("PLAYING", 20)
        val w = pl.clock.window!!
        pl.clock.window = player.Window(w.key, w.lo - 5, w.hi - 5, w.seen)  // it has played on since the last reading
        assertIn(jumps(30)[0], listOf("0:00:55", "0:00:56"))
    }

    @Test fun test_a_jump_past_an_end() {
        poll("PLAYING", 190)
        assertEqual(jumps(30, 30), listOf("0:03:19"), "a second before the end, and the second press moves nothing")
        assertEqual(jumps(-600), listOf("0:00:00"))
    }

    @Test fun test_a_jump_starts_nothing() {
        poll("STOPPED", 0)
        assertRaises<UpnpError> {
            pl.jumpBy(30.0)
        }
        poll("PAUSED_PLAYBACK", 20)
        pl._slept = Pair(pl.queue[0].entry, 20.0)
        assertRaises<UpnpError> {
            pl.jumpBy(30.0)
        }
        assertNotIn("Seek", dev.calls)
    }

    @Test fun test_the_seconds_of_a_jump() {
        for (good in listOf(30, -30, 0.5, 600, -600)) {
            assertEqual(player.jumpSeconds(dictOf("seconds" to good)), good)
        }
        for (bad in listOf(null, "30", true, float("nan"), float("inf"), 601, -601, listOf(30), json.loads("1" + "0".repeat(400)))) {
            assertRaises<ValueError> {
                player.jumpSeconds(dictOf("seconds" to bad))
            }
        }
    }

    @Test fun test_a_seek_hints_the_media_server_for_a_network_device_only() {
        addCleanup { seektime._hints.clear() }
        pl.seek(100.0)
        assertEqual(seektime.takeHint(1), 100.0, "Song 1: the media server corrects a lost byte request")
        dev.udn = "browser:page"  // a page plays its own files: no byte requests to correct
        addCleanup { setattr(dev, "udn", "uuid:scripted") }
        pl.seek(50.0)
        assertIsNone(seektime.takeHint(1))
    }

    @Test fun test_a_refused_seek_leaves_no_hint_and_no_hold() {
        addCleanup { seektime._hints.clear() }
        val realCall = dev.call

        fun refuse(st: Any?, action: Any?, vararg a: Pair<String, Any?>): Any? {
            if (action == "Seek") {
                throw UpnpError("device busy")
            }
            return realCall(st, action, a)
        }

        dev.call = ::refuse
        addCleanup { setattr(dev, "call", realCall) }
        assertRaises<UpnpError> {
            pl.seek(100.0)
        }
        assertIsNone(seektime.takeHint(1), "the device's next byte request is its own")
        assertIsNone(pl._seekHold)
    }

    /** The Evo switched to Aux keeps our paused track loaded (its UPnP side says paused): StreamMagic says Aux plays. */
    @Test fun test_another_input_over_a_paused_track() {
        poll("PLAYING", 60)
        val aux = dictOf("state" to "play", "title" to "", "artist" to "", "album" to "", "art_url" to "", "source" to "Aux", "position" to 0.0, "duration" to 0.0, "encoding" to "")
        val pausedOurs = dictOf(*aux.pairs, "state" to "pause", "source" to "Media Player")
        var s: Dict
        patch(streammagic, "nowPlaying", returnValue = aux) { asked ->
            s = poll("PAUSED_PLAYBACK", 60)
            assertTrue(asked.called, "a paused track: the device is asked what it plays")
        }
        assertTrue(s["external"])
        assertEqual(Pair(s["now"]["source"], s["playing"]), Pair("Aux", true))
        patch(streammagic, "nowPlaying", returnValue = pausedOurs) {
            s = poll("PAUSED_PLAYBACK", 60)
        }
        assertFalse(s["external"], "our own pause is not another source")
        assertEqual(s["track"]["title"], "Song 1")
        patch(streammagic, "nowPlaying", returnValue = aux) {
            poll("STOPPED", 0)
        }
        patch(streammagic, "nowPlaying", returnValue = null) {
            s = poll("STOPPED", 0)
        }
        assertFalse(s["external"], "the other source gone: ours again, even stopped")
        patch(streammagic, "nowPlaying", returnValue = aux) { asked ->
            s = poll("PLAYING", 61)
            assertFalse(asked.called, "our track playing: not asked (one request less per poll)")
        }
        assertFalse(s["external"])
    }

    open fun useQueueingRenderer() {
        dev = QueueingRenderer()
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play", "SetNextAVTransportURI")
        addCleanup { renderers._devices.pop(dev.udn, null) }
        pl = player.Player(poll = false)
        pl.select(dev.udn)
    }

    open fun nexts(): Int {
        return dev.calls.count { it == "SetNextAVTransportURI" }
    }

    /** The Evo kept a leftover next (a second Play, a restart): after the last track it played it, and wax-player
     * followed, so the album started over. Now the end of our queue stops the music. */
    @Test fun test_the_end_of_the_album_stops_whatever_the_renderer_kept() {
        useQueueingRenderer()
        pl.playTracks(listOf(1, 2, 3), 0)
        poll("PLAYING", 10)
        assertEqual(nexts(), 1, "Song 2 queued next")
        pl.nextQueued = null  // a restart: wax-player does not know it sent it
        poll("PLAYING", 11)
        assertEqual(nexts(), 1, "the renderer already has it next: not sent twice")
        (dev as QueueingRenderer).own.add(pl._item(1).first)  // a leftover from before (as on the Evo today)
        var s: Any? = null
        for (i in listOf(1, 2)) {
            poll("PLAYING", 198)
            (dev as QueueingRenderer).trackEnds()
            s = poll("PLAYING", 1)
            assertEqual(s["index"], i)
        }
        poll("PLAYING", 198)
        (dev as QueueingRenderer).trackEnds()  // Song 3 ends; the renderer goes on with its leftover Song 2
        s = poll("PLAYING", 1)
        assertEqual(dev.calls.last(), "Stop", "the end of the queue: stopped")
        assertEqual(Pair(s["index"], s["playing"]), Pair(2, false), "Song 3 stays the last one played")
    }

    /** Songs 1 to 3 play through on the queueing renderer, which then stops and points at its first track again (the
     * Evo does). */
    open fun playToTheEnd(): Dict {
        useQueueingRenderer()
        pl.playTracks(listOf(1, 2, 3), 0)
        for (_ in listOf(1, 2)) {
            poll("PLAYING", 10)
            poll("PLAYING", 198)
            (dev as QueueingRenderer).trackEnds()
            poll("PLAYING", 1)
        }
        poll("PLAYING", 198)
        dev.uri = (dev as QueueingRenderer).own[0]
        dev.calls.clear()
        return poll("STOPPED", 0)
    }

    /** The Evo stops after the last track and points at the first one: wax-player followed it on the second poll, so
     * Up next listed the whole album again. */
    @Test fun test_the_end_of_the_album_stays_the_end_when_the_renderer_rewinds() {
        var s = playToTheEnd()
        for (_ in 0 until 3) {
            assertEqual(Triple(s["index"], s["playing"], s["has_next"]), Triple(2, false, false), "Song 3 stays the last one: nothing next")
            assertEqual(Pair(s["track"]["title"], s["error"]), Pair("Song 3", ""))
            s = poll("STOPPED", 0)
        }
        assertNotIn("Stop", dev.calls, "already stopped: nothing to send")
        assertNotIn("Play", dev.calls)
        assertEqual(database.query("SELECT outcome FROM u.listens ORDER BY id DESC LIMIT 1")[0]["outcome"], "finished")
        // Play on the device itself: it plays Song 1, and the queue follows
        assertEqual(poll("PLAYING", 3)["index"], 0)
        assertFalse(pl.ended)
    }

    @Test fun test_play_after_the_end_starts_the_queue_over() {
        playToTheEnd()
        poll("STOPPED", 0)
        val s = pl.resume()
        assertEqual(Pair(s["index"], s["playing"]), Pair(0, true))
    }

    @Test fun test_play_after_the_end_goes_on_with_what_was_added() {
        playToTheEnd()
        pl.add(listOf(1), "end")
        assertTrue(poll("STOPPED", 0)["has_next"])
        assertEqual(pl.resume()["index"], 3, "the track added, not the album again")
    }

    @Test fun test_the_end_of_the_queue_is_kept_across_a_restart() {
        playToTheEnd()
        lateinit var pl: player.Player
        with_(tempfile.TemporaryDirectory()) { d ->
            this.pl.queueFile = Path(d) / "queue.json"
            this.pl._saveQueue()
            pl = player.Player(queueFile = this.pl.queueFile, poll = false)
        }
        pl.select(dev.udn)
        pl._poll()
        assertEqual(pl.state()["index"], 2, "the renderer still points at Song 1: not followed")
        assertEqual(pl.resume()["index"], 0)
    }

    /** Stopped part way, the device points at its first track: the queue stays where it was, and Play goes on there. */
    @Test fun test_a_stop_on_the_device_in_the_middle_keeps_the_track() {
        useQueueingRenderer()
        pl.playTracks(listOf(1, 2, 3), 1)
        poll("PLAYING", 60)
        dev.uri = pl._item(0).first
        poll("STOPPED", 0)
        val s = poll("STOPPED", 0)
        assertEqual(Pair(s["index"], s["track"]["title"]), Pair(1, "Song 2"))
        assertEqual(pl.resume()["index"], 1)
    }

    @Test fun test_repeat_all_starts_the_queue_over_gaplessly() {
        useQueueingRenderer()
        pl.playTracks(listOf(1, 2), 0)
        pl.setRepeat("all")
        poll("PLAYING", 10)
        poll("PLAYING", 198)
        (dev as QueueingRenderer).trackEnds()
        poll("PLAYING", 1)  // Song 2: the next one queued is Song 1 again
        assertEqual((dev as QueueingRenderer).nextUri, pl._item(0).first)
        poll("PLAYING", 198)
        (dev as QueueingRenderer).trackEnds()
        val s = poll("PLAYING", 1)
        assertEqual(Triple(s["index"], s["repeat"], s["has_next"]), Triple(0, "all", true))
        assertEqual(pl.next()["index"], 1)
        assertEqual(pl.next()["index"], 0, "Next at the end: the start again")
    }

    @Test fun test_repeat_one_plays_the_track_again() {
        useQueueingRenderer()
        pl.playTracks(listOf(1, 2), 0)
        pl.setRepeat("one")
        poll("PLAYING", 10)
        assertEqual(nexts(), 0, "the same track again is not chained: no next sent")
        poll("PLAYING", 198)
        (dev as QueueingRenderer).trackEnds()  // nothing next on the renderer: it stops
        val s = poll("STOPPED", 0)
        assertEqual(Pair(s["index"], dev.calls.count { it == "SetAVTransportURI" }), Pair(0, 2), "Song 1 again")
    }

    @Test fun test_shuffle_keeps_the_track_playing_and_puts_the_order_back() {
        pl.playTracks(listOf(1, 2, 3), 1)  // Song 2 plays
        val order = pl.queue.map { e -> e.entry }
        random.seed(3)
        var s = pl.setShuffle(true)
        assertTrue(s["shuffle"])
        assertEqual(pl.queue[int(s["index"])].track, 2, "the track playing goes on")
        assertEqual(pl.queue.map { e -> e.entry }.sorted(), order.sorted())
        pl.add(listOf(1), "next")  // added while shuffled: right after the current one
        s = pl.setShuffle(false)
        assertEqual(pl.queue.map { e -> e.track }, listOf(1, 2, 1, 3), "the order back, the track added after the current one")
        assertEqual(pl.queue[int(s["index"])].track, 2)
        assertRaises<ValueError> {
            pl.setRepeat("twice")
        }
    }

    @Test fun test_a_track_from_the_history_has_its_place_when_the_order_comes_back() {
        val listen = dictOf("id" to 7, "track_id" to 1, "outcome" to "stopped", "position" to 50, "duration" to 200)
        for ((name, command, beside) in listOf<Triple<String, () -> Dict, Int>>(Triple("back into the history", { pl.previous() }, -1), Triple("play from the history", { pl.playHistory(7) }, 1))) {
            for (at in listOf(0, 1)) {  // Song 1 or Song 2 plays
                subTest("at" to at, msg = name) {
                    pl.setShuffle(false)
                    pl.setShuffle(true)
                    var s = pl.playTracks(listOf(1, 2, 3), at)
                    val playing = pl.queue[int(s["index"])].entry
                    poll("PLAYING", 2)
                    val came = patch(history, "get", returnValue = listen) { patch(history, "previousPlayable", returnValue = listen) {
                        pl.queue[int(command()["index"])].entry
                    } }
                    s = pl.setShuffle(false)
                    val now = pl.queue.map { e -> e.entry }
                    assertEqual(now[int(s["index"])], came, "it plays on")
                    assertEqual(now.indexOf(came) - now.indexOf(playing), beside, "beside the track it was played from")
                    assertEqual(pl.queue.filter { e -> e.entry != came }.map { e -> e.track }, listOf(1, 2, 3))
                    assertTrue(s["has_next"], "and the music goes on after it")
                }
            }
        }
    }

    @Test fun test_a_playlist_starts_shuffled() {
        val s: Dict
        patch(random, "randrange", returnValue = 2) {
            s = pl.playTracks(listOf(1, 2, 3), null, true)
        }
        assertEqual(listOf(s["shuffle"], s["index"], pl.queue[0].track, len(pl.queue)), listOf(true, 0, 3, 3))
        assertEqual(pl.queue.sortedBy { e -> pl._original!!.indexOf(e.entry) }.map { e -> e.track }, listOf(1, 2, 3), "its order comes back")
        assertTrue(pl.playTracks(listOf(1, 2), null)["shuffle"], "as the listener left it")
        pl.setShuffle(false)
        patch(dev, "call", sideEffect = UpnpError("no")) { assertRaises<UpnpError> {
            pl.playTracks(listOf(1, 2, 3), null, true)
        } }
        assertFalse(pl.shuffle, "refused: all as it was")
    }

    @Test fun test_shuffle_on_when_an_album_starts() {
        pl.setShuffle(true)
        val s = pl.playTracks(listOf(1, 2, 3), 2)
        assertEqual(Pair(s["index"], pl.queue[0].track), Pair(0, 3), "the track asked for first, the rest after it")
        assertEqual(pl.queue.map { e -> e.track }.sorted(), listOf(1, 2, 3))
    }

    @Test fun test_repeat_and_shuffle_are_kept_across_a_restart() {
        with_(tempfile.TemporaryDirectory()) { d ->
            val f = Path(d) / "queue.json"
            val pl = player.Player(queueFile = f, poll = false)
            pl.select(dev.udn)
            pl.playTracks(listOf(1, 2, 3), 0)
            pl.setRepeat("one")
            pl.setShuffle(true)
            pl._saveQueue()
            val again = player.Player(queueFile = f, poll = false)
            assertEqual(Pair(again.repeat, again.shuffle), Pair("one", true))
            again.setShuffle(false)
            assertEqual(again.queue.map { e -> e.track }, listOf(1, 2, 3))
        }
    }

    @Test fun test_stop_on_the_device_stays_stopped() {
        poll("PLAYING", 60)
        var s = poll("STOPPED", 60)
        assertEqual(s["index"], 0)  // stopped from the remote mid-track: no next track
        assertEqual(dev.calls.count { it == "SetAVTransportURI" }, 1)
        s = poll("STOPPED", 0)
        assertEqual(s["index"], 0)  // and still nothing on the next polls
    }

    @Test fun test_duration_resets_on_a_new_track() {
        poll("PLAYING", 10, dur = 321)
        assertEqual(pl.state()["track"]["duration"], 321)
        pl.next()
        assertEqual(pl.state()["track"]["duration"], 200)  // Song 2's own length until the renderer reports
    }

    @Test fun test_follows_a_renderer_at_a_new_address() {
        pl = player.Player()  // this one needs the poll thread
        pl.select(dev.udn)
        val moved = ScriptedRenderer(host = "10.0.0.99")
        renderers._lock.hold {
            renderers._devices[moved.udn] = moved
        }
        pl._wake.set()
        val end = time.time() + 5
        while (pl.device !== moved && time.time() < end) {
            pl._wake.set()
            time.sleep(0.05)
        }
        assertIs(pl.device, moved)
    }

    @Test fun test_damaged_queue_file() {
        val qfile = Path(tmp.name) / "queue.json"
        var pl: player.Player
        for (content in listOf("{\"index\": \"x\", \"paths\": [\"A/01.flac\"]}", "{\"index\": null}", "not json")) {
            qfile.writeText(content)
            pl = player.Player(queueFile = qfile, poll = false)  // must not raise
            assertIn(pl.index, listOf(-1, 0))
        }
        qfile.writeText(json.dumps(dictOf("index" to 1, "paths" to mutableListOf("A/01.flac", "gone.flac", "A/03.flac"))))
        pl = player.Player(queueFile = qfile, poll = false)
        assertEqual(pl.queue.map { e -> e.track }, listOf(1, 3))
        assertEqual(pl.index, 1)  // the missing current track: the next one that is still there
    }

    /** After a server restart the renderer still plays our URL: the track must stay ours, not "another source". */
    @Test fun test_restart_while_the_renderer_plays() {
        val qfile = Path(tmp.name) / "queue-restart.json"
        val first = player.Player(queueFile = qfile, poll = false)
        first.select(dev.udn)
        first.playTracks(listOf(1, 2, 3), 1)  // the renderer now plays Song 2 with ?e=<entry>
        first._saveQueue()
        val entries = first.queue.map { e -> e.entry }

        val again = player.Player(queueFile = qfile, poll = false)  // the restart
        assertEqual(again.queue.map { e -> e.entry }, entries)  // same entry ids as before
        again.add(listOf(1), "end")
        assertGreater(again.queue.last().entry, entries.max())  // new entries never reuse an id
        again.select(dev.udn)
        dev.transport = "PLAYING"; dev.rel = 30; dev.dur = 200
        again._poll()
        val s = again.state()
        assertFalse(s["external"])
        assertEqual(Pair(s["index"], s["track"]["title"]), Pair(1, "Song 2"))
    }

    /** Queue files without entry ids: the playing track is still recognized by its track id. */
    @Test fun test_restart_from_an_older_queue_file() {
        val qfile = Path(tmp.name) / "queue-old.json"
        qfile.writeText(json.dumps(dictOf("index" to 1, "paths" to mutableListOf("A/01.flac", "A/02.flac", "A/03.flac"))))
        val pl = player.Player(queueFile = qfile, poll = false)
        pl.device = dev
        dev.uri = "http://127.0.0.1:${s(config.HTTP_PORT)}/media/2.flac?e=987654"  // an id from before the restart
        dev.transport = "PLAYING"; dev.rel = 30; dev.dur = 200
        pl._poll()
        val s = pl.state()
        assertFalse(s["external"])
        assertEqual(s["track"]["title"], "Song 2")
        dev.uri = "http://127.0.0.1:${s(config.HTTP_PORT)}/media/3.flac?e=987655"  // another of our tracks, not the current one
        pl._poll()
        assertTrue(pl.state()["external"])
    }

    /** Next changed the track but not the saved queue: after a restart the track before it was back. */
    @Test fun test_next_is_kept_across_a_restart() {
        with_(tempfile.TemporaryDirectory()) { d ->
            pl.queueFile = Path(d) / "queue.json"
            pl._saveQueue()
            val before = pl.state()["queue_version"]
            pl.next()
            assertGreater(pl.state()["queue_version"], before, "an open queue is read again")
            pl._saveQueue()
            assertEqual(player.Player(queueFile = pl.queueFile, poll = false).index, 1)
        }
    }

    /** Each device's queue is restored on its own: one with low ids must not bring the count back down. */
    @Test fun test_entry_ids_are_never_given_twice() {
        lateinit var first: player.Player
        with_(tempfile.TemporaryDirectory()) { d ->
            val high = Path(d) / "high.json"; val low = Path(d) / "low.json"
            val top = pl.queue.last().entry + 1000
            high.writeText(json.dumps(dictOf("index" to 0, "paths" to mutableListOf("A/01.flac", "A/02.flac"), "entries" to mutableListOf(top, top + 1))))
            low.writeText(json.dumps(dictOf("index" to 0, "paths" to mutableListOf("A/01.flac"), "entries" to mutableListOf(top - 1))))
            first = player.Player(queueFile = high, poll = false)
            player.Player(queueFile = low, poll = false)  // restored after it
            first.select(dev.udn)
            first.add(listOf(3, 3))
        }
        val ids = first.queue.map { e -> e.entry }
        assertEqual(len(ids.toMutableSet()), len(ids), ids)
    }

    /** A page closed or a streamer switched off while it played: it played for ever, so no new version was ever installed. */
    @Test fun test_a_device_that_went_away_no_longer_plays() {
        poll("PLAYING", 60)
        val listen = pl.listenId
        patchDict(player._zones, mapOf("gone" to pl), clear = true) { patch(dev, "call", sideEffect = UpnpError("gone")) {
            pl.pollOnce()
            assertTrue(player.anythingPlays(), "one poll without an answer: the network, perhaps")
            pl._silentSince = pl._silentSince!! - player.GONE_SECONDS
            pl.pollOnce()
            assertFalse(player.anythingPlays())
        } }
        val row = database.query("SELECT outcome FROM u.listens WHERE id = ?", listen)[0]
        assertEqual(row["outcome"], "stopped", "its listen is over")
        poll("PLAYING", 61)  // back: its own word again
        assertTrue(pl.state()["playing"])
    }

    /** It is asked for every second by every page. */
    @Test fun test_the_state_does_not_read_the_whole_album() {
        patch(database, "getAlbum", sideEffect = AssertionError("the whole album")) {
            assertEqual(pl.state()["track"]["album"], "Album")
        }
    }

    @Test fun test_the_poll_thread_survives_an_error() {
        val pl = player.Player(poll = false)
        val steps = mutableListOf<Any?>()

        fun step() {
            steps.add(1)
            if (len(steps) == 1) {
                throw RuntimeError("the database was busy")
            }
            throw SystemExit()  // ends the loop for the test
        }

        patch(pl, "_step", ::step) { patch(pl, "_nextPoll", { 0 }) { assertRaises<SystemExit> {
            pl._loop()
        } } }
        assertEqual(len(steps), 2)
    }

    /** `name` of the player does what it does, and in that very moment `act` comes, as from another request. Once. */
    fun then(name: String, act: () -> Unit, block: () -> Unit) {
        val real = original(pl, name); val done = mutableListOf<Int>()

        fun once() {
            if (done.isEmpty()) {
                done.add(1)
                act()
            }
        }

        when (name) {
            "_newCommand" -> patch(pl, name, { quiet: Any? -> real(quiet).also { once() } }) { block() }
            else -> patch(pl, name, { real().also { once() } }) { block() }
        }
    }

    @Test fun test_another_track_is_chosen_just_before_the_last_one_goes_on_at_its_place() {
        poll("TRANSITIONING", 0)
        patch(time, "sleep") { patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            pl._seekOncePlaying(100.0)
            val goesOn = thread.callArgs.kwargs["target"] as () -> Any?; val real = original(pl, "_seekTo")
            dev.transport = "PLAYING"; pl.transport = "PLAYING"

            fun seek(position: Any?, entry: Any?, byItself: Any?, only: Any?): Any? {
                pl.playTracks(listOf(2), 0)
                return real(position, entry, byItself, only)
            }

            patch(pl, "_seekTo", ::seek) {
                goesOn()
            }
        } }
        assertNotIn("Seek", dev.calls, "it begins at its start")
        assertIn("/media/2.", dev.uri)
    }

    @Test fun test_music_chosen_in_the_moment_of_a_stop_plays() {
        poll("PLAYING", 20)
        then("_hold", { pl.playTracks(listOf(2), 0) }) {
            pl.stop()
        }
        assertNotIn("Stop", dev.calls)
        assertEqual(Pair(dev.transport, pl.userStopped), Pair("PLAYING", false))
    }

    @Test fun test_music_chosen_in_the_moment_in_which_it_goes_to_sleep_plays() {
        for (name in listOf("_newCommand", "_poll")) {
            subTest(name) { patch(streammagic, "supported", returnValue = true) { patch(streammagic, "setPower") { power ->
                pl.playTracks(listOf(1), 0)
                poll("PLAYING", 20)
                pl.sleep.set(30.0)
                then(name, { pl.playTracks(listOf(2), 0) }) {
                    pl.goToSleep()
                }
                power.assertNotCalled()
                assertEqual(Triple(dev.transport, pl.standby, pl.sleep.armed), Triple("PLAYING", false, false))
            } } }
        }
    }

    /** The device goes on to its next track between the two. */
    @Test fun test_a_look_that_began_earlier_and_ends_later_says_nothing() {
        poll("PLAYING", 199)
        val real = dev.call; val first = dev.uri
        dev.dur = 200

        fun call(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "GetVolume" && dev.uri == first) {
                val e = pl.queue[1]
                dev.uri = first.split("/media/")[0] + "/media/${e.track}.flac?e=${e.entry}"; dev.rel = 1
                pl._poll()
                assertEqual(pl.index, 1)
            }
            return real(service, action, args)
        }

        dev.call = ::call
        pl._poll()
        assertEqual(Pair(pl.index, pl.position), Pair(1, 1.0))
    }

    @Test fun test_the_music_goes_elsewhere_while_the_device_is_put_to_sleep() {
        poll("PLAYING", 20)
        patch(streammagic, "supported", returnValue = true) { patch(streammagic, "setPower") { power ->
            then("_poll", { pl._handOver(stop = false) }) {
                pl.goToSleep()
            }
            power.assertNotCalled()
        } }
        assertEqual(Pair(pl._slept, pl.sleep.armed), Pair(null, false), "nothing of ours is there any more: the timer went with the music")
    }

    @Test fun test_a_look_that_fails_after_a_later_one_went_well() {
        poll("PLAYING", 20)
        val real = dev.call; val n = mutableListOf<Int>()

        fun call(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "GetPositionInfo" && n.isEmpty()) {
                n.add(1)
                pl.pollOnce()  // a button's look, which gets its answer
                throw UpnpError("timed out")
            }
            return real(service, action, args)
        }

        dev.call = ::call
        pl.pollOnce()
        assertEqual(Pair(pl.connected, pl.error), Pair(true, ""))
    }

    /** A seek or a pause sets it back, while the device's thread, which holds no lock then, works out when to look again. */
    @Test fun test_a_clock_that_is_set_back_while_it_is_read() {
        val clock = pl.clock

        fun spread(): Double {
            clock.reset()
            return 1.0
        }

        fun heard() {
            clock.observe(Pair(0, "x"), 10.0, time.time(), 0.01)
        }

        patch(player.Window::class, "spread", { _: Any? -> spread() }) {
            heard()
            assertTrue(pl._nextPoll() in 0.3..1.6)
            heard()
            assertAlmostEqual(pl._clockJson(true)!!.num("position"), 10.5, delta = 0.3)
        }
        assertIsNone(clock.window)
    }

    @Test fun test_the_poll_thread_survives_an_error_about_when_to_look_again() {
        val pl = player.Player(poll = false)
        patch(pl, "_nextPoll", sideEffect = listOf(TypeError("odd"), 0.0)) { patch(player, "POLL_SECONDS", 0.01) { patch(pl, "_step", sideEffect = listOf(null, SystemExit())) { step -> assertRaises<SystemExit> {
            pl._loop()
        }
            assertEqual(step.callCount, 2)
        } } }
    }

    /** Two servers of the house, the second one restored from the first one's backup: the same port, the same queue. */
    @Test fun test_another_wax_player_on_the_same_device_is_another_source() {
        val ours = dev.uri
        assertIn("127.0.0.1:${s(config.HTTP_PORT)}/media/1.", ours)
        dev.uri = ours.replace("127.0.0.1", "10.0.0.99")  // the same track of the same queue, from the other server
        dev.calls.clear()
        assertTrue(poll("PLAYING", 100)["external"])
        assertTrue(poll("PLAYING", 198)["external"])
        poll("STOPPED", 0)  // its track ends: the other server goes on with its queue, this one keeps quiet
        assertEqual(dev.calls.filter { c -> !c.startsWith("Get") }, listOf<Any?>())
        dev.uri = ours
        assertFalse(poll("PLAYING", 10)["external"])
    }

    open fun _second(): ScriptedRenderer {
        val other = ScriptedRenderer(udn = "uuid:other", host = "10.0.0.21")
        streammagic._known[other.udn] = false
        player._actionCache[other.udn] = mutableSetOf("SetAVTransportURI", "Play")
        renderers._lock.hold {
            renderers._devices[other.udn] = other
        }
        addCleanup { renderers._devices.pop(other.udn, null) }
        return other
    }

    @Test fun test_the_queue_moves_with_the_device_while_playing() {
        pl.next()
        poll("PLAYING", 90)
        val other = _second()
        val s: Dict
        val seek: Mock
        patch(pl, "_seekOncePlaying") { seek_ ->
            seek = seek_
            s = pl.select(other.udn)
        }
        assertEqual(dev.transport, "STOPPED", "the previous device stops")
        assertEqual(other.calls.cut(0, 2), listOf("SetAVTransportURI", "Play"))
        assertIn("/media/2.flac", other.uri)
        seek.assertCalledOnceWith(90)
        assertEqual(Triple(s["queue_length"], s["index"], s["track"]["title"]), Triple(3, 1, "Song 2"))
    }

    @Test fun test_a_paused_track_waits_on_the_new_device() {
        poll("PAUSED_PLAYBACK", 40)
        val other = _second()
        val s = pl.select(other.udn)
        assertEqual(dev.transport, "STOPPED")
        assertEqual(other.calls, listOf("SetAVTransportURI"), "loaded, not played")
        assertEqual(Triple(s["queue_length"], s["playing"], s["track"]["title"]), Triple(3, false, "Song 1"))
        other.call(AVT, "GetTransportInfo")
        pl._poll()
        assertFalse(pl.state()["external"], "the new device holds our track")
    }

    @Test fun test_another_source_is_left_alone_when_moving() {
        dev.transport = "PLAYING"; dev.uri = "http://radio.example/stream"
        pl._poll()
        assertTrue(pl.state()["external"])
        val other = _second()
        val calls = len(dev.calls)
        val s = pl.select(other.udn)
        assertNotIn("Stop", dev.calls.cut(calls), "the radio on the previous device goes on")
        assertEqual(other.calls, listOf<Any?>())
        assertEqual(s["queue_length"], 3, "the queue is kept")
    }
}


/** /smoip/system/info, /smoip/zone/play_state (from .play_state), /smoip/zone/play_control and volume (recorded), a cover. */
class FakeStreamMagic : http.server.BaseHTTPRequestHandler() {
    companion object {
        @Volatile var playState: Dict = dictOf()
        @Volatile var controls: MutableList<String> = sharedList()
        @Volatile var volumes: MutableList<Int> = sharedList()
        @Volatile var power = true
    }

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        val url = urllib.parse.urlparse(path)
        val body: ByteArray
        val ctype: String
        if (url.path == "/cover.jpg") {
            body = b("\u00ff\u00d8\u00fffake-jpeg"); ctype = "image/jpeg"
        } else {
            val data: Dict
            if (url.path == "/smoip/system/info") {
                data = dictOf("udn" to "uuid:sm", "name" to "Evo")
            } else if (url.path == "/smoip/zone/play_state") {
                data = FakeStreamMagic.playState
            } else if (url.path == "/smoip/zone/state") {
                FakeStreamMagic.volumes += urllib.parse.parseQs(url.query).get("volume_percent", mutableListOf()).map { v -> int(v) }
                data = dictOf("power" to FakeStreamMagic.power, "volume_percent" to (if (FakeStreamMagic.volumes.isNotEmpty()) FakeStreamMagic.volumes.last() else 0))
            } else if (url.path == "/smoip/zone/play_control") {
                FakeStreamMagic.controls.add(urllib.parse.parseQs(url.query).getValue("action")[0])
                data = dictOf()
            } else {
                sendError(404)
                return
            }
            body = json.dumps(dictOf("zone" to "ZONE1", "data" to data)).encode(); ctype = "application/json"
        }
        sendResponse(200)
        sendHeader("Content-Type", ctype)
        sendHeader("Content-Length", str(len(body)))
        endHeaders()
        wfile.write(body)
    }
}


/** The device plays something wax-player did not send (radio, Spotify...): the bar shows it, controls go to it. */
class OtherSourceTest : TestCase() {
    lateinit var dev: ScriptedRenderer
    lateinit var pl: player.Player

    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var saved: List<Any?>
        lateinit var fake: http.server.ThreadingHTTPServer
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            saved = listOf(config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS, streammagic.PORT, player.player)
            config.PUBLIC_HOST = "127.0.0.1"; renderers.SETTINGS_FILE = root / "settings.json"
            player.POLL_SECONDS = 3600.0
            database.connect(root / "library.db", root / "user.db")
            val c = database.conn()
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (1, 'A/01.flac', 'A', 0, 0, 'Song 1', 'Artist', 'Album', 1, 200, 1)")
            c.commit()
            fake = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::FakeStreamMagic)
            streammagic.PORT = fake.serverAddress.second
            threading.Thread(target = { fake.serveForever() }, daemon = true).start()
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${httpd.serverAddress.second}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            fake.shutdown()
            httpd.shutdown()
            config.PUBLIC_HOST = saved[0] as String; renderers.SETTINGS_FILE = saved[1] as Path; player.POLL_SECONDS = saved[2] as Double; streammagic.PORT = saved[3] as Int; player.player = saved[4] as player.Player?
            tmp.cleanup()
        }
    }

    override fun setUp() {
        dev = ScriptedRenderer(udn = "uuid:sm", host = "127.0.0.1")
        streammagic._known.pop(dev.udn, null)
        pl = player.Player(poll = false)
        pl.device = dev
        player.player = pl
        FakeStreamMagic.controls = sharedList()
        FakeStreamMagic.volumes = sharedList()
        FakeStreamMagic.power = true
        FakeStreamMagic.playState = dictOf(
            "state" to "play",
            "position" to 42,
            "metadata" to dictOf("source" to "IR", "name" to "Internet Radio", "title" to "Morning Show", "artist" to "FIP",
                         "art_url" to "http://127.0.0.1:${streammagic.PORT}/cover.jpg", "duration" to 0),
        )
    }

    @Test fun test_volume_goes_through_streammagic() {
        // the Evo halves UPnP SetVolume; its own API sets the level the device shows
        pl.setVolume(42)
        assertEqual(FakeStreamMagic.volumes, listOf(42))
        assertNotIn("SetVolume", dev.calls)
        pl.setVolume(150)
        assertEqual(FakeStreamMagic.volumes.last(), 100)
    }

    @Test fun test_volume_limit_per_device() {
        renderers.setMaxVolume(dev.udn, 50)
        try {
            pl.setVolume(80)
            assertEqual(FakeStreamMagic.volumes.last(), 50)
            pl.setVolume(30)
            assertEqual(FakeStreamMagic.volumes.last(), 30)
            assertEqual(pl.state()["max_volume"], 50)
            assertEqual(renderers.maxVolume("uuid:another"), 100)  // per device
            assertRaises<ValueError> {
                renderers.setMaxVolume(dev.udn, 0)
            }
        } finally {
            renderers.setMaxVolume(dev.udn, 100)  // 100 removes the limit
        }
        assertNotIn(dev.udn, renderers.loadSettings().get("max_volume", dictOf()))
        pl.setVolume(80)
        assertEqual(FakeStreamMagic.volumes.last(), 80)
    }

    @Test fun test_connected_only_while_the_device_answers() {
        assertFalse(pl.state()["connected"])  // not polled yet
        assertFalse(pl.state()["can_volume"])
        pl.pollOnce()
        assertTrue(pl.state()["connected"])
        assertTrue(pl.state()["can_volume"])
        patch(dev, "call", sideEffect = UpnpError("Scripted unreachable")) {
            pl.pollOnce()
        }
        assertFalse(pl.state()["connected"])
        assertFalse(pl.state()["can_volume"])  // no volume control without the device
        assertIn("Scripted unreachable", pl.state()["error"])
        pl.pollOnce()
        assertTrue(pl.state()["connected"])
        assertEqual(pl.state()["error"], "")  // answering again clears the poll's own error
        pl.error = "Could not play this track"  // an action's error is not the poll's: it stays
        pl.pollOnce()
        assertEqual(pl.state()["error"], "Could not play this track")
        pl.error = ""
        FakeStreamMagic.power = false  // standby: still on the network, but nothing would be heard
        pl.pollOnce()
        assertFalse(pl.state()["connected"])
        assertTrue(pl.state()["standby"])
        assertFalse(pl.state()["can_volume"])
        FakeStreamMagic.power = true
        pl.pollOnce()
        assertTrue(pl.state()["connected"])
        assertFalse(pl.state()["standby"])
    }

    @Test fun test_volume_on_other_renderers_uses_upnp() {
        val dev = ScriptedRenderer(udn = "uuid:other", host = "127.0.0.2")  // nothing answers StreamMagic there
        streammagic._known[dev.udn] = false
        pl.device = dev
        pl.setVolume(42)
        assertIn("SetVolume", dev.calls)
        assertEqual(FakeStreamMagic.volumes, listOf<Any?>())
    }

    @Test fun test_radio_is_shown() {
        dev.transport = "STOPPED"; dev.uri = ""  // UPnP knows nothing about the radio
        pl._poll()
        val s = pl.state()
        assertTrue(s["external"])
        assertTrue(s["playing"])  // the device plays: the button shows pause
        assertEqual(Triple(s["now"]["title"], s["now"]["artist"], s["now"]["source"]), Triple("Morning Show", "FIP", "Internet Radio"))
        assertEqual(s["position"], 42)
        assertIsNone(s["track"])
        assertTrue(truthy(s["has_next"]) && truthy(s["has_previous"]))
        patch(ssdp, "isAtHome", returnValue = true) {  // where the pretend one is
            with_(urllib.request.urlopen("$base/api/player/art?v=${s(s["now"]["art"])}")) { r ->  // the cover, via the server
                assertEqual(Pair(r.headers["Content-Type"], r.read()), Pair("image/jpeg", b("\u00ff\u00d8\u00fffake-jpeg")))
            }
        }
    }

    @Test fun test_controls_go_to_the_device() {
        pl._poll()
        pl.pause()
        FakeStreamMagic.playState["state"] = "pause"
        pl._poll()
        assertFalse(pl.state()["playing"])
        pl.resume()
        pl.next()
        pl.previous()
        assertEqual(FakeStreamMagic.controls, listOf("pause", "play", "next", "previous"))
        assertNotIn("Pause", dev.calls)  // not through UPnP
    }

    @Test fun test_idle_device_is_not_another_source() {
        FakeStreamMagic.playState = dictOf("state" to "stop", "metadata" to dictOf())
        pl._poll()
        val s = pl.state()
        assertFalse(s["external"])
        assertIsNone(s["now"])
        assertRaises<urllib.error.HTTPError> {
            urllib.request.urlopen("$base/api/player/art")
        }
    }

    @Test fun test_back_to_our_queue() {
        pl._poll()
        assertTrue(pl.state()["external"])
        pl.playTracks(listOf(1), 0)  // wax-player takes over
        dev.transport = "PLAYING"; dev.rel = 5; dev.dur = 200
        pl._poll()
        val s = pl.state()
        assertFalse(s["external"])
        assertIsNone(s["now"])
        assertEqual(s["track"]["title"], "Song 1")
    }
}


/** What plays next, what is kept across a restart, and what an order that cannot be followed leaves alone. */
@RunWith(OwnTests::class)
class QueueRulesTest : PlayerLogicTest() {
    fun now(): Pair<List<Long>, Int> {
        return Pair(pl.queue.map { e -> e.track }, pl.index)
    }

    fun refused(words: String, call: () -> Any?) {
        val before = now()
        assertRaisesRegex<UpnpError>(words) {
            call()
        }
        assertEqual(now(), before)
    }

    /** A player started with this queue file. */
    fun loaded(data: Any?): player.Player {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val f = Path(tmp.name) / "q.json"
        f.writeText(if (data is String) data else json.dumps(data))
        return player.Player(queueFile = f, poll = false)
    }

    val PATHS = mutableListOf("A/01.flac", "A/02.flac", "A/03.flac")

    @Test fun test_a_queue_file_that_cannot_be_read_gives_an_empty_queue() {
        val again = loaded("{")
        assertEqual(Pair(again.queue, again.index), Pair(listOf<Any?>(), -1))
    }

    @Test fun test_entries_and_names_that_do_not_fit_the_paths_are_not_believed() {
        val old = loaded(dictOf("paths" to (PATHS + listOf(7)).toMutableList(), "entries" to mutableListOf(1), "by" to mutableListOf("someone"), "index" to "x", "ears" to 5, "guests" to 3))
        assertEqual(old.queue.map { e -> e.track }, listOf(1, 2, 3))
        assertEqual(old.index, -1)
        assertEqual(old.queue.map { e -> e.by }.toMutableSet(), mutableSetOf("main"))
        assertEqual(len(old.queue.map { e -> e.entry }.toMutableSet()), 3)
        assertFalse(old.queue.any { e -> e.uncounted || truthy(e.ear) })
    }

    @Test fun test_the_place_is_brought_inside_what_is_left() {
        val again = loaded(dictOf("paths" to mutableListOf("A/01.flac", "gone.flac"), "index" to 1, "repeat" to "sometimes", "shuffle" to "yes"))
        assertEqual(listOf(again.queue.map { e -> e.track }, again.index, again.repeat, again.shuffle), listOf(listOf(1), 0, "off", false))
    }

    @Test fun test_what_was_chosen_is_kept() {
        val again = loaded(dictOf("paths" to PATHS, "entries" to mutableListOf(41, 42, 43), "index" to 2, "repeat" to "all", "shuffle" to true, "original" to mutableListOf(43, 42, 41, "x"),
                             "ended" to true, "guests" to mutableListOf(42)))
        assertEqual(listOf(again.index, again.repeat, again.shuffle, again.ended), listOf(2, "all", true, true))
        assertEqual(again._original, listOf(43, 42, 41))
        assertEqual(again.queue.map { e -> e.uncounted }, listOf(false, true, false))
    }

    @Test fun test_a_player_that_never_had_anything_writes_no_file() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val f = Path(tmp.name) / "sub" / "q.json"
        val empty = player.Player(queueFile = f, poll = false)
        empty._savedVersion = -1
        empty._saveQueue()
        assertFalse(f.exists())
    }

    @Test fun test_a_queue_that_cannot_be_saved_is_said_and_tried_again() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        pl.queueFile = Path(tmp.name) / "q.json"
        patch(Path::class, "writeText", sideEffect = OSError(28, "No space left")) {
            pl._saveQueue()
        }
        assertIn("could not save the queue", pl.error)
        pl._saveQueue()
        assertEqual(json.loads(pl.queueFile!!.readText())["paths"], PATHS)
    }

    @Test fun test_an_older_save_does_not_write_over_a_newer_one() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        pl.queueFile = Path(tmp.name) / "q.json"
        pl._savedVersion = pl.version + 1
        pl._saveQueue()
        assertFalse(pl.queueFile!!.exists())
    }

    @Test fun test_what_plays_next_under_each_repeat() {
        val pl = this.pl
        assertEqual(pl._nextPos(), 1)
        pl.index = 2
        assertIsNone(pl._nextPos())
        pl.repeat = "all"
        assertEqual(pl._nextPos(), 0)
        pl.repeat = "one"
        assertEqual(pl._nextPos(), 2)
        patch(pl.sleep, "endsHere", returnValue = true) {
            assertIsNone(pl._nextPos())
            assertEqual(pl._nextPos(sleep = false), 2)
        }
        pl.index = -1
        assertIsNone(pl._nextPos())
        pl.queue = sharedList(); pl.repeat = "all"
        assertIsNone(pl._overAgain())
    }

    @Test fun test_next_at_the_end_says_so_and_stays() {
        pl.playTracks(listOf(1, 2, 3), 2)
        refused("end of the queue") { pl.next() }
        pl.repeat = "all"
        assertEqual(pl.next()["index"], 0)
    }

    @Test fun test_nothing_to_play_and_albums_that_are_not_there() {
        refused("nothing to play") { pl.playTracks(listOf()) }
        refused("nothing to add") { pl.add(listOf()) }
        refused("album not found") { pl.playAlbum(99) }
        refused("album not found") { pl.addAlbum(99) }
    }

    @Test fun test_an_album_from_the_track_that_was_asked_for() {
        assertEqual(pl.playAlbum(1, trackId = 3)["index"], 2)
        assertEqual(pl.playAlbum(1, 1, trackId = 999)["index"], 1)
        pl.addAlbum(1, "next")
        assertEqual(now(), Pair(listOf(1, 2, 1, 2, 3, 3), 1))
    }

    @Test fun test_a_place_outside_the_queue_moves_nothing() {
        for (call in listOf({ pl.remove(3) }, { pl.remove(-1) }, { pl.jump(3) }, { pl.move(0, 3) }, { pl.move(-1, 0) })) {
            refused("no such queue entry", call)
        }
        for (call in listOf({ pl.remove(0, 999999999) }, { pl.jump(0, 999999999) }, { pl.move(0, 1, 999999999) })) {
            refused("no longer in the queue", call)
        }
        refused("is playing") { pl.remove(0) }
        refused("is playing") { pl.move(0, 1, pl.queue[0].entry) }
    }

    @Test fun test_a_track_named_by_its_number_is_moved_from_where_it_is_and_never_past_the_one_that_plays() {
        pl.playTracks(listOf(1, 2, 3), 1)
        val (first, _, last) = pl.queue.map { e -> e.entry }
        pl.move(2, 0, last)  // the list of a moment ago said place 2: two up, but not past the one that plays
        assertEqual(now(), Pair(listOf(1, 2, 3), 1))
        pl.move(0, 2, first)
        assertEqual(now(), Pair(listOf(1, 2, 3), 1))
        pl.move(0, 2)  // by places, as older clients ask
        assertEqual(now(), Pair(listOf(2, 3, 1), 0))
    }

    @Test fun test_taking_a_track_out_before_the_one_that_plays_keeps_it_playing() {
        pl.playTracks(listOf(1, 2, 3), 1)
        pl.remove(0)
        assertEqual(now(), Pair(listOf(2, 3), 0))
    }

    @Test fun test_shuffle_off_puts_the_order_back_and_the_added_ones_last() {
        pl.playTracks(listOf(1, 2, 3), 0)
        patch(random, "shuffle", { x: Any? -> (x as MutableList<Any?>).reverse() }) {
            pl.setShuffle(true)
        }
        assertEqual(now(), Pair(listOf(1, 3, 2), 0))
        pl.add(listOf(1))
        pl.jump(1)
        pl.setShuffle(false)
        assertEqual(now(), Pair(listOf(1, 2, 3, 1), 2))
        assertEqual(pl.setShuffle(false)["index"], 2)
    }

    @Test fun test_back_goes_to_the_start_first_then_to_the_track_before() {
        pl.playTracks(listOf(1, 2, 3), 1)
        poll("PLAYING", 60)
        assertEqual(pl.previous()["index"], 1)
        assertIn("Seek", dev.calls)
        poll("PLAYING", 1)
        assertEqual(pl.previous()["index"], 0)
    }

    @Test fun test_back_at_the_start_without_a_history_goes_to_the_start_of_the_track() {
        poll("PLAYING", 1)
        var s = dictOf()
        patch(history, "previousPlayable", returnValue = null) {
            dev.calls.clear()
            s = pl.previous()
        }
        assertEqual(Pair(s["index"], now().first), Pair(0, listOf(1, 2, 3)))
        assertIn("Seek", dev.calls)
    }

    @Test fun test_a_history_entry_that_left_the_library_is_not_played() {
        for (listen in listOf(null, dictOf("track_id" to null))) {
            patch(history, "get", returnValue = listen) {
                refused("no longer in the library") { pl.playHistory(7) }
            }
        }
    }

    @Test fun test_a_queue_for_a_guest_outside_holds_only_so_many() {
        pl.whose = "sam"
        patch(player, "MOST_OUTSIDE", 3) {
            refused("from outside") { pl.add(listOf(1)) }
        }
        assertEqual(pl._reason(OSError(2, "No such file", "/secret/path")), "No such file")
        assertEqual(pl._reason(OSError()), "OSError")
    }

    @Test fun test_a_profile_that_signed_in_takes_the_queue_as_its_own() {
        val before = pl.version
        pl.listensAs("sam")
        assertEqual(pl.queue.map { e -> e.by }.toMutableSet(), mutableSetOf("sam"))
        assertIsNone(pl.listenEntry)
        assertGreater(pl.version, before)
        val version = pl.version
        pl.listensAs("sam")
        assertEqual(pl.version, version)
    }
}


/** While people take turns: who may add and skip, and that a Stop is not undone. */
@RunWith(OwnTests::class)
class TurnsRulesTest : PlayerLogicTest() {
    override fun setUp() {
        super.setUp()
        poll("PLAYING", 100)
        pl.beginTurns()
        pl.joins(1)
    }

    fun add(track: Long = 2, most: Int = 2): Long? {
        return pl.guestAdds(track, 1, "main", most)
    }

    @Test fun test_only_who_takes_turns_adds_and_only_songs_that_are_there() {
        assertRaisesRegex<UpnpError>("take no turns") {
            pl.guestAdds(1, 2, "main", 5)
        }
        assertRaisesRegex<UpnpError>("not in the library") {
            add(999)
        }
        assertEqual(len(pl.queue), 3)
    }

    @Test fun test_only_so_many_of_ones_songs_wait() {
        assertIsNotNone(add())
        assertIsNotNone(add())
        assertIsNone(add())
        assertEqual(len(pl.queue), 5)
    }

    @Test fun test_shuffle_rests_while_turns_are_taken() {
        assertRaisesRegex<UpnpError>("takes? turns|take turns") {
            pl.setShuffle(true)
        }
        assertFalse(pl.shuffle)
    }

    @Test fun test_a_guest_skips_only_the_song_that_plays_and_not_after_a_pause() {
        val current = pl.queue[0].entry
        assertFalse(pl.guestSkips(current + 999))
        pl._silenced = time.time()
        assertFalse(pl.guestSkips(current))
        assertEqual(pl.index, 0)
        pl._silenced = 0.0
        assertTrue(pl.guestSkips(current))
        assertEqual(pl.index, 1)
    }

    @Test fun test_nothing_to_skip_to_or_nothing_playing() {
        pl.playTracks(listOf(1), 0)
        poll("PLAYING", 100)
        assertFalse(pl.guestSkips(pl.queue[0].entry))
        pl.transport = "PAUSED_PLAYBACK"
        assertFalse(pl.guestSkips(pl.queue[0].entry))
    }

    @Test fun test_a_song_added_just_after_the_end_starts_unless_the_device_refuses() {
        pl.playTracks(listOf(1), 0)
        pl.ended = true; pl._ranOut = time.monotonic(); pl._silenced = 0.0
        dev.transport = "STOPPED"; pl.transport = dev.transport
        val real = refuse("SetAVTransportURI")
        assertIsNotNone(add())
        assertIn("refused", pl.error)
        assertTrue(pl.userStopped)
        assertEqual(pl.index, 0)
        dev.call = real
        pl.ended = true; pl._ranOut = time.monotonic()
        pl._silenced = time.time()
        dev.calls.clear()
        assertIsNotNone(add())
        assertNotIn("SetAVTransportURI", dev.calls, "somebody pressed Stop")
    }

    @Test fun test_the_turns_go_to_those_who_are_there() {
        add()
        pl.takesTurnsWith(mutableSetOf(2))
        assertFalse(pl._takesPart(1))
        assertTrue(pl._takesPart(2))
        assertEqual(pl.queue.map { e -> e.track }, listOf(1, 2, 3))
        pl.leaves(9)
        pl.endTurns()
        pl.takesTurnsWith(mutableSetOf(3))
        pl.endTurns()
        assertIsNone(pl.turns)
        assertFalse(pl.guestSkips(pl.queue[0].entry))
    }
}


/** A device that plays nothing goes to sleep, and a track it stays silent on is passed over, only when nobody else had a say. */
@RunWith(OwnTests::class)
class IdleAndSilentTest : PlayerLogicTest() {
    /** One look at an idle device with a standby, then one that many minutes later. Whether it was sent to sleep. */
    fun idle(minutes: Int = 5): Boolean {
        val clock = mutableListOf(1000.0)
        pl.connected = true
        var early = true; var late = false
        patch(streammagic, "known", returnValue = true) { patch(renderers, "idleSleep", returnValue = minutes) { patch(time, "time", 
                { clock[0] }) { patch(pl, "goToSleep", returnValue = dictOf()) { slept ->
            pl._quietSince = null
            pl._sleepIfIdle()
            clock[0] += 299.0
            pl._sleepIfIdle()
            early = slept.called
            clock[0] += 2.0
            pl._sleepIfIdle()
            late = slept.called
        } } } }
        assertFalse(early, "not before its minutes")
        return late
    }

    @Test fun test_it_sleeps_after_its_idle_minutes_and_not_while_it_plays() {
        poll("PLAYING", 100)
        assertFalse(idle())
        poll("PAUSED_PLAYBACK", 100)
        assertTrue(idle())
        assertFalse(idle(minutes = 0), "never")
        pl.standby = true
        assertFalse(idle())
    }

    @Test fun test_a_device_that_refuses_to_sleep_is_said() {
        poll("PAUSED_PLAYBACK", 100)
        pl.connected = true
        patch(streammagic, "known", returnValue = true) { patch(renderers, "idleSleep", returnValue = 1) { patch(
                pl, "goToSleep", sideEffect = UpnpError("no")) {
            pl._quietSince = time.time() - 61
            pl._sleepIfIdle()
        } } }
        assertEqual(pl.error, "sleep when idle: no")
    }

    @Test fun test_a_silent_track_is_not_passed_over_after_a_stop_or_in_standby() {
        for (name in listOf("user_stopped", "external", "standby")) {
            pl.playTracks(listOf(1, 2, 3), 0)
            pl.transport = "STOPPED"
            setattr(pl, camel(name), true)
            pl.lock.hold {
                pl._notPlayed(0.0)
                pl._notPlayed(1000.0)
            }
            assertEqual(pl.index, 0, name)
            setattr(pl, camel(name), false)
        }
    }

    @Test fun test_a_track_so_short_that_it_played_between_two_looks_is_not_called_unplayable() {
        val real = original(player, "_track")
        for ((index, then) in listOf(Pair(0, 1), Pair(2, 2))) {
            pl.playTracks(listOf(1, 2, 3), index)
            pl.transport = "STOPPED"; pl.error = ""
            patch(player, "_track", { number: Long, plays: podcastrelay.File? -> (real(number, plays) as Dict) or dictOf("duration" to 1) }) { pl.lock.hold {
                pl._notPlayed(10.0)
                pl._notPlayed(11.0)
            } }
            assertEqual(pl.index, then)
            assertEqual(pl._unplayable, listOf<Any?>())
        }
    }
}
