/** Sleep, wake and the sleep timer (server/sleeptimer.py), with a pretend Cambridge device: in standby it still answers, says
 * "paused" as a CXN100 does, and has forgotten the track it had. */
package test_sleep

import base.*
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.UpnpError
import testing.*

class Sleeper(udn: String) : test_player_logic.QueueingRenderer(udn = udn) {
    @Volatile var on = true
    var asleepItSays = "PAUSED_PLAYBACK"

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (!on && action == "GetTransportInfo") {
            calls.add(action)
            return mutableMapOf("CurrentTransportState" to asleepItSays)
        }
        if (!on && action == "Play") {
            calls.add(action)  // nothing is heard
            return mutableMapOf()
        }
        if (action == "Pause") {
            transport = "PAUSED_PLAYBACK"
        }
        return super.call(serviceType, action, *args)
    }

    fun power(on: Boolean) {
        if (this.on && !on) {
            rel = 0; transport = "PAUSED_PLAYBACK"
        }
        this.on = on
    }
}


class FakeCambridge : http.server.BaseHTTPRequestHandler() {
    companion object {
        @Volatile lateinit var dev: Sleeper
        @Volatile var asked: MutableList<String> = sharedList()
        @Volatile var stuck = false
        @Volatile var turning: threading.Timer? = null
    }

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        val url = urllib.parse.urlparse(path)
        val data: Dict
        if (url.path == "/smoip/system/power") {
            val want = urllib.parse.parseQs(url.query).getValue("power")[0]
            FakeCambridge.asked.add(want)
            if (!FakeCambridge.stuck) {
                if (FakeCambridge.turning != null) {
                    FakeCambridge.turning!!.cancel()  // the last one said is what it does
                }
                FakeCambridge.turning = threading.Timer(0.1, FakeCambridge.dev::power, listOf(want == "ON"))  // it takes a moment
                FakeCambridge.turning!!.start()
            }
            data = dictOf()
        } else if (url.path == "/smoip/zone/state") {
            data = dictOf("power" to FakeCambridge.dev.on, "volume_percent" to 20)
        } else if (url.path == "/smoip/zone/play_state") {
            data = dictOf("state" to (if (FakeCambridge.dev.on) "pause" else "PROMPT"), "metadata" to dictOf())
        } else {
            data = dictOf("udn" to "uuid:sleeper")
        }
        val body = json.dumps(dictOf("data" to data)).encode()
        sendResponse(200)
        sendHeader("Content-Length", str(len(body)))
        endHeaders()
        wfile.write(body)
    }
}


class SleepTest : TestCase() {
    lateinit var dev: Sleeper
    lateinit var qfile: Path
    lateinit var pl: player.Player

    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var root: Path
        lateinit var fake: http.server.ThreadingHTTPServer
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            this.root = root
            val saved = listOf(config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS, streammagic.PORT, player.player, streammagic.POWER_TAKES)

            fun back() {
                config.PUBLIC_HOST = saved[0] as String; renderers.SETTINGS_FILE = saved[1] as Path; player.POLL_SECONDS = saved[2] as Double
                streammagic.PORT = saved[3] as Int; player.player = saved[4] as player.Player?; streammagic.POWER_TAKES = saved[5] as Double
            }

            addClassCleanup { tmp.cleanup() }
            addClassCleanup { back() }
            config.PUBLIC_HOST = "127.0.0.1"; renderers.SETTINGS_FILE = root / "settings.json"; player.POLL_SECONDS = 3600.0
            streammagic.POWER_TAKES = 2.0
            database.connect(root / "library.db", root / "user.db")
            val c = database.conn()
            for (a in listOf(1, 2)) {
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', 'A')", a, "A\u001f$a", "Album $a")
            }
            for (n in listOf(1, 2, 3, 4)) {  // two songs on each album
                c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                          " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, ?)", n, "A/0$n.flac", "Song $n", n, (n + 1).floorDiv(2))
            }
            c.commit()
            for ((attr, handler) in listOf<Pair<String, () -> http.server.BaseRequestHandler>>(Pair("fake", ::FakeCambridge), Pair("httpd", ::Handler))) {
                val srv = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), handler)
                if (attr == "fake") fake = srv else httpd = srv
                threading.Thread(target = { srv.serveForever() }, daemon = true).start()
                addClassCleanup { srv.serverClose() }
                addClassCleanup { srv.shutdown() }
            }
            streammagic.PORT = fake.serverAddress.second
            base = "http://127.0.0.1:${httpd.serverAddress.second}"
        }
    }

    override fun setUp() {
        database.conn().execute("DELETE FROM u.listens")
        database.conn().commit()
        dev = device("uuid:sleeper")
        FakeCambridge.dev = dev; FakeCambridge.asked = sharedList(); FakeCambridge.stuck = false
        streammagic._known[dev.udn] = true
        qfile = root / "queue.json"
        qfile.unlink(missingOk = true)
        pl = player.Player(queueFile = qfile, poll = false); player.player = pl
        player._zones[dev.udn] = pl
        pl.select(dev.udn)
        pl.playTracks(listOf(1, 2, 3, 4), 0)
        poll("PLAYING", 50)
    }

    fun device(udn: String): Sleeper {
        val dev = Sleeper(udn = udn)
        dev.location = dev.location.replace("10.0.0.20", "127.0.0.1")
        renderers._lock.hold {
            renderers._devices[udn] = dev
        }
        player._actionCache[udn] = mutableSetOf("SetAVTransportURI", "Play", "SetNextAVTransportURI")

        fun gone() {
            renderers._lock.hold {
                renderers._devices.pop(udn, null)
            }
            player._zones.pop(udn, null)
        }

        addCleanup { gone() }
        return dev
    }

    fun poll(transport: String, rel: Int, dur: Int = 200): Dict {
        dev.transport = transport; dev.rel = rel; dev.dur = dur
        pl._step()
        return pl.state()
    }

    fun post(path: String, body: Any?): Pair<Int, Dict> {
        val req = urllib.request.Request(base + path, data = json.dumps(body).encode(), method = "POST", headers = mapOf("Content-Type" to "application/json"))
        try {
            return with_(urllib.request.urlopen(req, timeout = 10)) { r ->
                Pair(r.status, json.loads(r.read()) as Dict)
            }!!
        } catch (e: urllib.error.HTTPError) {
            return with_(e) {
                Pair(e.code, json.loads(e.read()) as Dict)
            }!!
        }
    }

    /** Where the player seeks once the track plays (it waits for that in a thread). */
    fun seeks(block: (Mock) -> Unit): Mock {
        return patch(pl, "_seekOncePlaying") { seek ->
            block(seek)
            seek
        }
    }

    // ── sleep and wake ──

    @Test fun test_sleep_pauses_and_play_wakes_it_where_it_was() {
        poll("PLAYING", 90)
        var (code, s) = post("/api/renderers/power", dictOf("udn" to dev.udn, "on" to false))
        assertEqual(Pair(code, FakeCambridge.asked), Pair(200, listOf("NETWORK")))
        assertEqual(s["renderers"].filter { r -> r["udn"] == dev.udn }.map { r -> r["power"] }, listOf("standby"))
        assertIn("Pause", dev.calls)
        s = pl.state()
        assertEqual(listOf(s["standby"], s["playing"], s["position"], s["can_sleep"]), listOf(true, false, 90, true), "its place is kept, the device says 0")
        assertEqual(database.query("SELECT outcome, position FROM u.listens ORDER BY id DESC LIMIT 1")[0]["outcome"], "stopped")
        dev.calls.clear()
        val seek = seeks {
            val (code_, s_) = post("/api/player/resume", dictOf()); code = code_; s = s_
        }
        assertEqual(Pair(code, FakeCambridge.asked), Pair(200, listOf("NETWORK", "ON")))
        assertIn("SetAVTransportURI", dev.calls, "the device had forgotten the track")
        seek.assertCalledOnceWith(90)
        assertEqual(Triple(s["index"], s["standby"], s["playing"]), Triple(0, false, true))
    }

    @Test fun test_wake_alone_plays_nothing() {
        pl.goToSleep()
        dev.calls.clear()
        val (_, s) = post("/api/renderers/power", dictOf("udn" to dev.udn, "on" to true))
        assertEqual(s["renderers"].filter { r -> r["udn"] == dev.udn }.map { r -> r["power"] }, listOf("on"))
        assertNotIn("Play", dev.calls)
        assertEqual(pl.state()["position"], 50)
    }

    @Test fun test_put_to_sleep_at_the_end_of_a_track() {
        dev.asleepItSays = "STOPPED"  // as it says at the end of a track that has no next one
        poll("PLAYING", 198)
        dev.power(false)
        dev.calls.clear()
        pl._step()
        pl._step()
        val s = pl.state()
        assertEqual(dev.calls.filter { c -> !c.startsWith("Get") }, listOf<Any?>(), "nobody asked for the next track")
        assertEqual(listOf(s["standby"], s["playing"], s["index"], s["position"]), listOf(true, false, 0, 198))
        seeks {
            pl.resume()
        }
        assertEqual(pl.state()["index"], 0, "Play goes on where it was")
    }

    @Test fun test_put_to_sleep_with_its_own_remote() {
        poll("PLAYING", 120)
        dev.power(false)
        pl._step()
        val s = pl.state()
        assertEqual(Triple(s["standby"], s["index"], s["position"]), Triple(true, 0, 120))
        val seek = seeks {
            pl.resume()
        }
        seek.assertCalledOnceWith(120)
    }

    @Test fun test_an_album_chosen_while_it_sleeps_wakes_it() {
        pl.goToSleep()
        val s = pl.playTracks(listOf(3), 0)
        assertEqual(Pair(FakeCambridge.asked, s["track"]["title"]), Pair(listOf("NETWORK", "ON"), "Song 3"))
    }

    /** The queue is changed meanwhile, or another track is tapped: a place counted before is another track after. */
    @Test fun test_a_track_tapped_while_the_device_wakes_up_is_the_one_that_plays() {
        val playing = { pl.queue[pl.index].track }
        patch(pl, "wake", sideEffect = { pl.remove(1); true }) {
            pl.jump(2)
        }
        assertEqual(playing(), 3)
        patch(pl, "wake") { wake ->
            wake.sideEffect = { wake.sideEffect = null; wake.returnValue = true; pl.jump(2); true }  // tapped a moment later, and awake first
            pl.jump(0)
        }
        assertEqual(playing(), 4, "the last tap")
        patch(pl, "wake", sideEffect = { pl.remove(0); true }) { assertRaisesRegex<UpnpError>("no longer in the queue") {
            pl.jump(0)
        } }
        assertEqual(playing(), 4)
    }

    /** Also while the player is busy with something else, and the tap has to wait for it. */
    @Test fun test_a_pause_right_after_a_tapped_track_is_the_last_word() {
        val jump: threading.Thread
        pl.lock.hold {
            jump = threading.Thread(target = { pl.jump(2) })
            val before = pl._commands
            jump.start()
            val end = time.monotonic() + 5
            while (pl._commands == before && time.monotonic() < end) {
                time.sleep(0.01)
            }
            assertGreater(pl._commands, before, "the tap has its number before the lock is free")
            pl._newCommand()  // the pause
        }
        jump.join(5)
        assertEqual(pl.queue[pl.index].track, 1, "it does not start after the pause")
    }

    /** `command` comes while the device wakes up for the one before, and is done first: it finds the device awake. */
    fun meanwhile(command: () -> Any?) {
        val wake = patcher(pl, "wake", returnValue = true)
        val w = wake.start()
        addCleanup { wake.stop() }
        w.sideEffect = { w.sideEffect = null; command(); true }
    }

    fun tracks(): Pair<List<Long>, Int> {
        return Pair(pl.queue.map { e -> e.track }, pl.index)
    }

    @Test fun test_the_album_chosen_last_while_the_device_wakes_up_is_the_one_that_plays() {
        meanwhile({ pl.playTracks(listOf(4, 3), 1) })
        val state = pl.playTracks(listOf(1, 2), 0)
        assertEqual(Pair(tracks(), state["track"]["title"]), Pair(Pair(listOf(4, 3), 1), "Song 3"))
        meanwhile({ pl.playTracks(listOf(1, 2), 0) })
        patch(history, "get", returnValue = dictOf("track_id" to 4, "outcome" to "finished", "position" to 0, "duration" to 9)) {
            pl.playHistory(1)
        }
        assertEqual(tracks(), Pair(listOf(1, 2), 0), "a track of the history was asked for before")
    }

    @Test fun test_a_tap_on_a_track_that_is_gone_does_not_keep_the_album_from_playing() {
        pl.playTracks(listOf(1, 2), 0)

        fun tap() {
            assertRaisesRegex<UpnpError>("no longer in the queue") {
                pl.jump(1, entry = 1_000_000_000)
            }
        }

        meanwhile(::tap)
        pl.playTracks(listOf(4, 3), 0)
        assertEqual(tracks(), Pair(listOf(4, 3), 0))
        meanwhile({ pl.jump(1) })
        pl.playTracks(listOf(1, 2), 0)
        assertEqual(tracks(), Pair(listOf(4, 3), 1), "one that is there was chosen last")
    }

    /** What is pressed while the device wakes up, and before it says that it is awake. */
    fun asItWakes(vararg commands: () -> Any?, block: () -> Unit) {
        val power = original(streammagic, "setPower"); val pressed = commands.toMutableList()

        fun slow(dev: Any?, on: Boolean) {
            power(dev, on)
            while (on && pressed.isNotEmpty()) {
                pressed.removeAt(0)()
            }
        }

        dev.calls.clear()
        patch(streammagic, "setPower", sideEffect = ::slow) { block() }
    }

    /** A Pause, a Stop: nobody asks for music. An album does. */
    @Test fun test_pause_as_it_goes_to_sleep_does_not_keep_it_awake() {
        for ((what, press, asleep) in listOf<Triple<String, () -> Any?, Boolean>>(
            Triple("pause", { pl.pause() }, true), Triple("stop", { pl.stop() }, true), Triple("an album", { pl.playTracks(listOf(4, 3), 0) }, false),
        )) {
            subTest(what) {
                pl.playTracks(listOf(1, 2), 0)
                poll("PLAYING", 50)
                val look = original(pl, "_poll"); val pressed = mutableListOf(press)

                fun looks(): Any? {
                    if (pressed.isNotEmpty()) {
                        pressed.removeAt(0)()
                    }
                    return look()
                }

                patch(pl, "_poll", sideEffect = ::looks) {
                    pl.goToSleep()
                }
                assertEqual(pl.state()["standby"], asleep)
            }
        }
    }

    /** Chosen while its place is written down, or while the power goes: it waits, and wakes the device. */
    @Test fun test_an_album_chosen_as_it_goes_to_sleep_wakes_it_again() {
        for (at in listOf("its place is written down", "the power goes")) {
            subTest(at) {
                pl.playTracks(listOf(1, 2), 0)
                poll("PLAYING", 50)
                val power = original(streammagic, "setPower"); val close = original(pl, "_closeListen")
                val said = mutableListOf<Boolean>(); val others = mutableListOf<threading.Thread>()

                fun choose() {
                    others.add(threading.Thread(target = { pl.playTracks(listOf(4, 3), 0) }))
                    others[0].start()
                    val until = time.monotonic() + 5
                    while (pl._waiting.isEmpty() && time.monotonic() < until) {
                        time.sleep(0.01)
                    }
                }

                fun write(how: Any?): Any? {
                    if (at == "its place is written down" && others.isEmpty()) {
                        choose()
                    }
                    return close(how)
                }

                fun slow(dev: Any?, on: Boolean) {
                    said.add(on)
                    if (!on && at == "the power goes") {
                        choose()
                        assertTrue(pl.lock.acquire(timeout = 1), "the other buttons do not wait for the power")
                        pl.lock.release()
                    }
                    power(dev, on)
                }

                patch(streammagic, "setPower", sideEffect = ::slow) { patch(pl, "_closeListen", sideEffect = ::write) {
                    pl.goToSleep()
                    others[0].join(10)
                } }
                assertEqual(Pair(said, tracks()), Pair(listOf(false, true), Pair(listOf(4L, 3L), 0)))
                assertEqual(Triple(pl.state()["standby"], pl.state()["playing"], pl._going), Triple(false, true, false))
            }
        }
    }

    @Test fun test_pause_while_the_device_wakes_up_wins() {
        val listen = dictOf("track_id" to 3, "outcome" to "stopped", "position" to 60, "duration" to 200)
        for ((what, starts_, tracks_, place) in listOf(
            listOf("an album", { pl.playTracks(listOf(4, 3), 1) }, Pair(listOf(4, 3), 1), 0),
            listOf("a track of the queue", { pl.jump(1) }, Pair(listOf(4, 3), 1), 0),
            listOf("one of the history", { pl.playHistory(1) }, Pair(listOf(4, 3, 3), 2), 0),
            listOf("one of the history, where it was", { pl.playHistory(1, resume = true) }, Pair(listOf(4, 3, 3, 3), 3), 60),
        )) {
            val starts = starts_ as () -> Dict; val tracks = tracks_ as Pair<*, *>
            for ((by, hold) in listOf(Pair("pause", { pl.pause() }), Pair("stop", { pl.stop() }))) {
                subTest("by" to by, msg = what as String) { patch(history, "get", returnValue = listen) {
                    lateinit var queue: Pair<MutableList<player.Entry>, Int>
                    patch(history, "resumePoint", returnValue = 77) { seeks { seek ->
                        pl.goToSleep()
                        queue = Pair(pl.queue.toMutableList(), pl.index)
                        lateinit var s: Dict
                        asItWakes(hold) {
                            s = starts()
                        }
                        assertFalse(setOf("Play", "SetAVTransportURI") and dev.calls.toSet())
                        assertEqual(listOf(s["standby"], s["playing"], s["position"], this.tracks()), listOf(false, false, place, tracks))
                        pl._step()
                        s = pl.state()
                        assertEqual(Triple(s["playing"], s["position"], s["index"]), Triple(false, place, tracks.second), "and it stays so")
                        assertNotIn("Play", dev.calls)
                        s = pl.resume()
                        assertEqual(Pair(s["playing"], this.tracks()), Pair(true, tracks))
                        assertEqual(seek.callArgsList.map { c -> c.args }, if (truthy(place)) listOf(listOf(place)) else listOf<Any?>(), "from its beginning")
                    } }
                    if (by == "pause") {
                        pl.queue = queue.first; pl.index = queue.second
                    }
                } }
                poll("PLAYING", 5)
            }
        }
    }

    @Test fun test_play_after_the_pause_or_other_music_starts_all_the_same() {
        pl.goToSleep()
        asItWakes({ pl.pause() }, { pl.resume() }) {
            assertTrue(pl.playTracks(listOf(4, 3), 0)["playing"])
        }
        assertEqual(tracks(), Pair(listOf(4, 3), 0))
        pl.goToSleep()
        asItWakes({ pl.pause() }) {
            pl.playTracks(listOf(4, 3), 0)
        }
        assertTrue(pl.playTracks(listOf(1, 2), 1)["playing"], "chosen after it")
        assertEqual(tracks(), Pair(listOf(1, 2), 1))
        poll("PLAYING", 5)
        pl.pause()
        assertIn("Pause", dev.calls, "a Pause is told to the device again")
    }

    @Test fun test_play_next_and_back_that_wake_it_can_be_paused_too() {
        for ((name, starts) in listOf(Pair("resume", { pl.resume() }), Pair("next", { pl.next() }), Pair("previous", { pl.previous() }))) {
            subTest(name) {
                pl.goToSleep()
                lateinit var s: Dict
                asItWakes({ pl.pause() }) {
                    s = starts()
                }
                assertEqual(listOf(s["standby"], s["playing"], s["index"], s["position"]), listOf(false, false, 0, 50))
                assertNotIn("Play", dev.calls)
                val seek = seeks {
                    assertTrue(pl.resume()["playing"])
                }
                seek.assertCalledOnceWith(50)
                poll("PLAYING", 50)
            }
        }
    }

    @Test fun test_what_was_held_does_not_silence_what_was_asked_for_since() {
        val album = { pl.playTracks(listOf(4, 3), 0) }
        for ((name, starts_, then_, plays) in listOf(
            listOf("Play, then an album", { pl.resume() }, album, Pair(listOf(4, 3), 0)),
            listOf("Next, then an album", { pl.next() }, album, Pair(listOf(4, 3), 0)),
            listOf("an album, then another", { pl.playTracks(listOf(1, 2), 0) }, album, Pair(listOf(4, 3), 0)),
            listOf("an album, then Next", album, { pl.next() }, Pair(listOf(4, 3), 0)),
        )) {
            val starts = starts_ as () -> Dict; val then = then_ as () -> Dict
            for (byItself in listOf("STOPPED", "PLAYING")) {
                subTest("device" to byItself, msg = name as String) {
                    pl.playTracks(listOf(1, 2, 3), 0)
                    poll("PLAYING", 5)
                    pl.goToSleep()
                    dev.calls.clear()
                    asItWakes({ dev.transport = byItself }, { pl.pause() }, then) {
                        starts()
                    }
                    assertEqual(Triple(dev.transport, pl.state()["playing"], tracks()), Triple("PLAYING", true, plays))
                    assertNotIn("Pause", dev.calls.cut(dev.calls.indexOf("Play")), "none after it")
                }
            }
        }
    }

    @Test fun test_play_after_a_pause_is_for_the_music_that_was_held_not_for_the_radio_it_woke_up_on() {
        val radio = dictOf("title" to "", "artist" to "", "album" to "", "art_url" to "", "source" to "Radio", "position" to 0.0, "duration" to 0.0, "encoding" to "")
        val on = dictOf("state" to "stop")
        val told = { _: Any?, action: Any? -> on.put("state", if (action == "pause") "pause" else "play") }
        val listen = dictOf("track_id" to 3, "outcome" to "stopped", "position" to 60, "duration" to 200)
        for ((what, starts, place) in listOf<Triple<String, () -> Dict, Int>>(
            Triple("an album", { pl.playTracks(listOf(4, 3), 0) }, 0),
            Triple("one of the history, where it was", { pl.playHistory(1, resume = true) }, 60),
            Triple("Play", { pl.resume() }, 50),
        )) {
            subTest(what) { patch(history, "get", returnValue = listen) {
                patch(streammagic, "nowPlaying", sideEffect = { _: Any? -> dictOf(*radio.pairs, *on.pairs) }) { patch(streammagic, "control", sideEffect = told) { seeks { seek ->
                poll("PLAYING", 50)
                pl.goToSleep()
                dev.uri = ""
                asItWakes({ on.put("state", "play") }, { pl.pause() }) {
                    starts()
                }
                assertEqual(on["state"], "pause")
                dev.calls.clear()
                pl.resume()
                assertEqual(Pair(seek.callArgsList.map { c -> c.args }, "Play" in dev.calls), Pair(if (truthy(place)) listOf(listOf(place)) else listOf<Any?>(), true))
                assertEqual(on["state"], "pause", "the radio stays off")
                on["state"] = "stop"
            } } } } }
        }
    }

    @Test fun test_pause_is_told_to_the_device_when_one_of_two_presses_already_plays() {
        for ((name, first) in listOf(Pair("Play", { pl.resume() }), Pair("Next", { pl.next() }), Pair("an album", { pl.playTracks(listOf(4, 3), 0) }))) {
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), 0)
                poll("PLAYING", 5)
                pl.goToSleep()
                val wake = original(pl, "wake")
                val (came, awake) = (0 until 2).map { _ -> listOf("first", "Next").associate { k -> k to threading.Event() }.toMutableMap() }

                fun slow(): Boolean {
                    val me = threading.currentThread().name
                    came.getValue(me).set()
                    awake.getValue(me).wait(5)
                    wake()
                    return true
                }

                patch(pl, "wake", sideEffect = ::slow) {
                    val presses = mutableListOf(threading.Thread(target = { first() }, name = "first"), threading.Thread(target = { pl.next() }, name = "Next"))
                    for (t in presses) {
                        t.start()
                        came.getValue(t.name).wait(5)
                    }
                    awake.getValue("Next").set()
                    presses[1].join(5)
                    assertEqual(dev.transport, "PLAYING")
                    pl.pause()
                    awake.getValue("first").set()
                    presses[0].join(5)
                }
                assertEqual(Pair(dev.transport, pl.state()["playing"]), Pair("PAUSED_PLAYBACK", false))
            }
        }
    }

    @Test fun test_a_pause_that_looks_what_plays_is_not_for_an_album_chosen_meanwhile() {
        for ((name, hold) in listOf(Pair("pause", { pl.pause() }), Pair("stop", { pl.stop() }))) {
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), 0)
                poll("PLAYING", 5)
                val sounds = original(pl, "sounds"); val chosen = mutableListOf<Any?>()

                fun meanwhile(): Any? {
                    if (chosen.isEmpty()) {
                        chosen.add(true)
                        val t = threading.Thread(target = { pl._chooses(pl._newCommand()) })  // it goes on when the lock is free
                        t.start()
                        t.join(5)
                    }
                    return sounds()
                }

                pl._waiting.add(0)  // an earlier press still waits
                dev.calls.clear()
                patch(pl, "sounds", sideEffect = ::meanwhile) {
                    hold()
                }
                assertFalse(setOf("Pause", "Stop") and dev.calls.toSet())
            }
        }
    }

    @Test fun test_an_awake_device_does_not_lose_next() {
        pl.playTracks(listOf(1, 2, 3), 0)
        poll("PLAYING", 5)
        val control = original(pl, "_deviceControl"); val pressed = mutableListOf<Any?>()

        fun quick(action: String, number: Int): Any? {
            if (action == "next" && pressed.isEmpty()) {
                pressed.add(true)
                pl.pause()
                pl.resume()
            }
            return control(action, number)
        }

        patch(pl, "_deviceControl", ::quick) {
            pl.next()
        }
        assertEqual(Pair(dev.transport, tracks()), Pair("PLAYING", Pair(listOf(1, 2, 3), 1)))
    }

    @Test fun test_a_pause_right_before_the_music_starts_is_not_lost() {
        for ((name, starts) in listOf(Pair("Play", { pl.resume() }), Pair("Next", { pl.next() }), Pair("Back", { pl.previous() }))) {
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), 1)
                poll("PLAYING", 50)
                pl.goToSleep()
                val holds = original(pl, "_holds"); val pressed = mutableListOf<Any?>()

                fun thenPause(number: Int): Any? {
                    val held = holds(number)
                    if (pressed.isEmpty()) {
                        pressed.add(true)
                        pl.pause()
                    }
                    return held
                }

                patch(pl, "_holds", sideEffect = ::thenPause) {
                    starts()
                }
                assertEqual(Pair(dev.transport, tracks()), Pair("PAUSED_PLAYBACK", Pair(listOf(1, 2, 3), 1)))
            }
        }
    }

    @Test fun test_play_is_not_lost_behind_a_press_that_starts_nothing() {
        for ((name, first, then) in listOf<Triple<String, () -> Dict, List<() -> Dict>>>(
            Triple("Back, Play", { pl.previous() }, listOf({ pl.resume() })),
            Triple("Back, Pause, Play", { pl.previous() }, listOf({ pl.pause() }, { pl.resume() })),
            Triple("a track, Back, Play", { pl.jump(2) }, listOf({ pl.previous() }, { pl.resume() })),
            Triple("Next, Play", { pl.next() }, listOf({ pl.resume() })),
            Triple("an album, Back, Play", { pl.playTracks(listOf(4, 3), 0) }, listOf({ pl.previous() }, { pl.resume() })),
        )) {
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), 1)
                poll("PLAYING", 50)
                pl.goToSleep()
                asItWakes(*then.toTypedArray()) {
                    first()
                }
                assertEqual(Pair(dev.transport, pl.state()["playing"]), Pair("PLAYING", true))
            }
        }
    }

    @Test fun test_play_is_not_lost_behind_a_press_that_fails() {
        val gone = { pl.remove(2) }
        for ((name_, first_, then_, plays) in listOf(
            listOf("Next at the end, Play", { pl.next() }, listOf({ pl.resume() }), true),
            listOf("Next at the end, Pause, Play", { pl.next() }, listOf({ pl.pause() }, { pl.resume() }), true),
            listOf("Next at the end, Play, Pause", { pl.next() }, listOf({ pl.resume() }, { pl.pause() }), false),
            listOf("Next at the end", { pl.next() }, listOf<() -> Dict>(), false),
            listOf("a track that goes, Play", { pl.jump(2) }, listOf(gone, { pl.resume() }), true),
        )) {
            val name = name_ as String; val first = first_ as () -> Dict; val then = then_ as List<() -> Dict>
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), if ("goes" in name) 1 else 2)
                poll("PLAYING", 50)
                pl.goToSleep()
                asItWakes(*then.toTypedArray()) { suppress<UpnpError> {
                    first()
                } }
                assertEqual(Pair(dev.transport == "PLAYING", pl.state()["playing"]), Pair(plays, plays))
            }
        }
    }

    @Test fun test_next_and_back_from_before_do_not_change_an_album_chosen_since() {
        for ((name, press) in listOf(Pair("next", { pl.next() }), Pair("previous", { pl.previous() }))) {
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), 0)
                poll("PLAYING", 50)
                pl.goToSleep()
                asItWakes({ pl.playTracks(listOf(4, 3, 1), 1) }) {
                    press()
                }
                assertEqual(Pair(dev.transport, tracks()), Pair("PLAYING", Pair(listOf(4, 3, 1), 1)))
            }
        }
    }

    @Test fun test_an_album_held_twice_still_starts_from_its_beginning() {
        asItWakes({ pl.pause() }) {
            pl.goToSleep()
            pl.playTracks(listOf(4, 3), 0)
        }
        pl.goToSleep()
        asItWakes({ pl.pause() }) {
            pl.resume()
        }
        val seek = patch(history, "resumePoint", returnValue = 77) { seeks {
            pl.resume()
        } }
        assertEqual(Pair(dev.transport, seek.called), Pair("PLAYING", false))
    }

    @Test fun test_which_music_the_buttons_are_for_when_the_radio_was_on_too() {
        val on = dictOf("state" to "stop", "title" to "", "artist" to "", "album" to "", "art_url" to "", "source" to "Radio", "position" to 0.0, "duration" to 0.0, "encoding" to "")
        val told = mutableListOf<Any?>()

        fun tell(dev: Any?, action: Any?) {
            told.add(action)
            on["state"] = if (action in listOf("play", "pause")) action else on["state"]
        }

        fun bySomebody() {
            pl._hushed = 0.0; pl._switchedAt = 0.0; pl._startedAt = 0.0  // some time later
            for (state in listOf("play", "pause")) {
                on["state"] = state
                poll("STOPPED", 0)
            }
        }

        for ((name, before_, press_, plays) in listOf(
            listOf("Next", null, { pl.next() }, Pair(listOf(4, 3), 1)),
            listOf("Back", null, { pl.previous() }, Pair(listOf(4, 3), 0)),
            listOf("Pause again, then Play", { pl.pause() }, { pl.resume() }, Pair(listOf(4, 3), 0)),
            listOf("the radio put on since, then Play", ::bySomebody, { pl.resume() }, null),
        )) {
            val before = before_ as (() -> Any?)?; val press = press_ as () -> Dict
            subTest(name as String) { patch(streammagic, "nowPlaying", sideEffect = { _: Any? -> on.toMutableMap() }) {
                patch(streammagic, "control", sideEffect = ::tell) { patch(history, "previousPlayable", returnValue = null) {
                on["state"] = "stop"
                pl.playTracks(listOf(1, 2), 0)
                poll("PLAYING", 5)
                pl.goToSleep()
                dev.uri = ""
                asItWakes({ on.put("state", "play") }, { pl.pause() }) {
                    pl.playTracks(listOf(4, 3), 0)
                }
                assertEqual(on["state"], "pause")
                if (before != null) {
                    before()
                }
                told.clear()
                dev.calls.clear()
                press()
                if (plays != null) {
                    assertEqual(Triple(told, "Play" in dev.calls, tracks()), Triple(listOf<Any?>(), true, plays))
                } else {
                    assertEqual(Pair(told, "Play" in dev.calls), Pair(listOf("play"), false), "it is for the radio then")
                }
            } } } }
        }
    }

    @Test fun test_what_the_device_plays_by_itself_as_it_wakes_up_is_paused_too() {
        pl.goToSleep()

        fun byItself() {
            dev.transport = "PLAYING"
            pl.pause()
        }

        asItWakes(::byItself) {
            pl.playTracks(listOf(4, 3), 0)
        }
        assertEqual(Pair(dev.calls.count { it == "Pause" }, "Play" in dev.calls), Pair(1, false))
    }

    @Test fun test_a_device_that_does_not_wake_holds_nothing_for_later() {
        pl.goToSleep()
        patch(pl, "wake", sideEffect = UpnpError("away")) { assertRaises<UpnpError> {
            pl.playTracks(listOf(4), 0)
        } }
        assertEqual(pl._waiting, setOf<Int>())
        assertTrue(pl.playTracks(listOf(4), 0)["playing"])
    }

    @Test fun test_next_while_the_device_wakes_up_is_a_step_in_the_album_asked_for() {
        meanwhile { pl._newCommand() }  // a Next waits for the device as well, and comes after
        pl.playTracks(listOf(4, 3), 0)
        assertEqual(tracks(), Pair(listOf(4, 3), 0))
    }

    @Test fun test_a_device_that_does_not_wake_is_told_and_keeps_the_queue() {
        pl.goToSleep()
        FakeCambridge.stuck = true
        val (code, s) = post("/api/player/play", dictOf("track_ids" to mutableListOf(4)))
        assertEqual(Pair(code, s["error"]), Pair(409, "Scripted did not wake up"))
        assertEqual(s["queue_length"], 4)
    }

    @Test fun test_music_taken_to_a_sleeping_device_wakes_it() {
        val other = test_player_logic.ScriptedRenderer(udn = "uuid:plain", host = "127.0.0.2")
        streammagic._known[other.udn] = false
        val src = player.Player(poll = false, udn = other.udn); val dst = pl
        src.device = other
        player._actionCache[other.udn] = mutableSetOf("SetAVTransportURI", "Play")
        dst.goToSleep()
        src.playTracks(listOf(1), 0)
        FakeCambridge.stuck = true
        assertRaises<UpnpError> {
            player.transfer(src, dst, everything = false)
        }
        assertTrue(src._playingOurs(), "it does not wake: the music stays where it is")
        FakeCambridge.stuck = false
        assertTrue(player.transfer(src, dst, everything = false))
        assertTrue(dev.on)
    }

    @Test fun test_a_sleeping_device_is_chosen_for_the_first_time_and_plays_at_once() {
        val nowhere = player.Player(poll = false, udn = "")
        for ((everything, same) in listOf(
            Pair(true, false),
            Pair(false, false),
            Pair(true, true),
            Pair(false, true),
        )) {  // one queue for all, or each its own; or it was the page's already
            dev.power(false)
            FakeCambridge.asked.clear()
            val dst = player.Player(poll = false, udn = dev.udn)
            dst.device = dev  // chosen, and never asked how it is
            player.transfer(if (same) dst else nowhere, dst, everything)
            assertTrue(dst.state()["standby"])
            dst.playTracks(listOf(1), 0)
            assertEqual(Pair(FakeCambridge.asked, dev.on), Pair(listOf("ON"), true))
        }
    }

    @Test fun test_other_brands_have_no_power_button() {
        val other = test_player_logic.ScriptedRenderer(udn = "uuid:plain", host = "127.0.0.2")
        streammagic._known[other.udn] = false
        renderers._lock.hold {
            renderers._devices[other.udn] = other
        }
        addCleanup { renderers._devices.pop(other.udn, null) }
        assertEqual(player.powers(listOf(other, dev)), dictOf(other.udn to "", dev.udn to "on"))
        val (code, s) = post("/api/renderers/power", dictOf("udn" to other.udn, "on" to false))
        assertEqual(Pair(code, s["error"]), Pair(409, "Scripted cannot be put to sleep from here"))
        assertEqual(post("/api/renderers/power", dictOf("udn" to "uuid:nobody", "on" to true)).first, 409)
    }

    // ── asleep when idle ──

    fun idle(minutesAgo: Int) {
        pl._quietSince = time.time() - minutesAgo * 60
    }

    @Test fun test_asleep_after_twenty_minutes_of_nothing() {
        pl.pause()
        poll("PAUSED_PLAYBACK", 50)
        assertIsNotNone(pl._quietSince, "paused counts as nothing")
        idle(19)
        pl._step()
        assertEqual(FakeCambridge.asked, listOf<Any?>(), "not yet")
        idle(21)
        dev.transport = "PAUSED_PLAYBACK"
        pl._step()
        val s = pl.state()
        assertEqual(Triple(FakeCambridge.asked, s["standby"], s["position"]), Triple(listOf("NETWORK"), true, 50))
        val seek = seeks {
            pl.resume()
        }
        seek.assertCalledOnceWith(50)
    }

    @Test fun test_music_or_another_source_keeps_it_awake() {
        idle(60)
        poll("PLAYING", 60)
        assertIsNone(pl._quietSince, "ours playing")
        dev.call(AVT, "Stop")
        val aux = dictOf("state" to "play", "title" to "", "artist" to "", "album" to "", "art_url" to "", "source" to "Aux", "position" to 0.0, "duration" to 0.0, "encoding" to "")
        patch(streammagic, "nowPlaying", returnValue = aux) {
            pl._step()
            idle(60)
            pl._step()
        }
        assertEqual(FakeCambridge.asked, listOf<Any?>(), "an input that is on plays")
    }

    @Test fun test_the_minutes_per_device_and_never() {
        val (code, s) = post("/api/renderers/idle_sleep", dictOf("udn" to dev.udn, "minutes" to 0))
        assertEqual(Pair(code, s["renderers"].filter { r -> r["udn"] == dev.udn }.map { r -> r["idle_sleep"] }), Pair(200, listOf(0)))
        dev.call(AVT, "Stop")
        pl._step()
        idle(600)
        pl._step()
        assertEqual(FakeCambridge.asked, listOf<Any?>(), "never")
        renderers.setIdleSleep(dev.udn, 10)
        idle(11)
        pl._step()
        assertEqual(FakeCambridge.asked, listOf("NETWORK"))
        for (bad in listOf(5, "20", true, null)) {
            assertEqual(post("/api/renderers/idle_sleep", dictOf("udn" to dev.udn, "minutes" to bad)).first, 400, bad)
        }
        assertEqual(renderers.idleSleep("uuid:another"), 20, "20 minutes when nothing was chosen")
    }

    @Test fun test_a_device_without_standby_or_with_a_timer_is_left_alone() {
        dev.call(AVT, "Stop")
        pl.setSleep(90.0)
        pl._step()
        idle(60)
        pl._step()
        assertEqual(FakeCambridge.asked, listOf<Any?>(), "the sleep timer decides")
        pl.setSleep()
        streammagic._known[dev.udn] = false
        pl._step()
        idle(60)
        pl._step()
        assertEqual(FakeCambridge.asked, listOf<Any?>())
    }

    // ── the timer ──

    @Test fun test_in_so_many_minutes() {
        var (code, s) = post("/api/player/sleep", dictOf("minutes" to 30))
        assertEqual(Pair(code, s["sleep"]), Pair(200, dictOf("after" to "", "left" to 1800)))
        poll("PLAYING", 60)
        assertEqual(FakeCambridge.asked, listOf<Any?>(), "not yet")
        pl.sleep.at = time.time() - 1
        s = poll("PLAYING", 70)
        assertEqual(listOf(FakeCambridge.asked, s["standby"], s["sleep"], s["position"]), listOf(listOf("NETWORK"), true, null, 70))
    }

    @Test fun test_off_again_and_bad_values() {
        pl.setSleep(30.0)
        assertIsNone(post("/api/player/sleep", dictOf()).second["sleep"])
        for (bad in listOf(dictOf("minutes" to 0.5), dictOf("minutes" to 100000), dictOf("after" to "year"))) {
            assertEqual(post("/api/player/sleep", bad).first, 400, bad)
        }
    }

    @Test fun test_after_the_album_then_play_goes_on_with_the_next() {
        pl.setSleep(after = "album")
        poll("PLAYING", 198)
        dev.trackEnds()
        var s = poll("PLAYING", 1)
        assertEqual(Triple(s["index"], s["playing"], FakeCambridge.asked), Triple(1, true, listOf<Any?>()), "Song 2, the same album, goes on")
        assertNotIn(pl._item(2).first, dev.own, "Song 3 is not given to the device")
        poll("PLAYING", 198)
        dev.trackEnds()
        s = poll("STOPPED", 0)
        assertEqual(Triple(FakeCambridge.asked, s["standby"], s["sleep"]), Triple(listOf("NETWORK"), true, null))
        assertEqual(Triple(s["index"], s["track"]["title"], s["position"]), Triple(2, "Song 3", 0), "what Play goes on with")
        assertEqual(database.query("SELECT outcome FROM u.listens ORDER BY id DESC LIMIT 1")[0]["outcome"], "finished")
        val seek = seeks {
            s = pl.resume()
        }
        assertEqual(Triple(s["track"]["title"], s["playing"], seek.called), Triple("Song 3", true, false))
    }

    /** The Evo does not give a next track back: it starts it, and is stopped there. */
    @Test fun test_chosen_when_the_device_already_has_the_next_track() {
        assertIn(pl._item(1).first, dev.own)
        pl.setSleep(after = "track")
        poll("PLAYING", 198)
        dev.uri = pl._item(1).first  // it goes on by itself
        pl._step()
        val s = pl.state()
        assertIn("Stop", dev.calls)
        assertEqual(Triple(FakeCambridge.asked, s["index"], s["playing"]), Triple(listOf("NETWORK"), 1, false))
    }

    @Test fun test_after_the_album_whatever_repeats() {
        pl.playTracks(listOf(1, 2), 1)
        pl.setRepeat("all")
        pl.setSleep(after = "album")
        assertIsNone(pl._nextPos())
        poll("PLAYING", 198)
        val s = poll("STOPPED", 0)
        assertEqual(Pair(s["index"], FakeCambridge.asked), Pair(0, listOf("NETWORK")), "Play starts the queue again, as repeat does")
    }

    @Test fun test_at_the_end_of_the_queue() {
        pl.playTracks(listOf(3, 4), 1)
        pl.setSleep(after = "album")
        poll("PLAYING", 198)
        poll("STOPPED", 0)
        assertEqual(Triple(pl.index, pl.ended, FakeCambridge.asked), Triple(1, true, listOf("NETWORK")))
        val s = pl.resume()
        assertEqual(Pair(s["index"], s["playing"]), Pair(0, true), "the queue from its start, as after any end")
    }

    @Test fun test_a_device_without_standby_goes_quiet() {
        streammagic._known[dev.udn] = false
        pl.setSleep(10.0)
        pl.sleep.at = time.time() - 1
        val s = poll("PLAYING", 70)
        assertEqual(listOf(FakeCambridge.asked, s["transport"], s["sleep"], s["can_sleep"]), listOf(listOf<Any?>(), "PAUSED_PLAYBACK", null, false))
        dev.calls.clear()
        pl.resume()
        assertNotIn("SetAVTransportURI", dev.calls, "paused only: a Play is enough")
    }

    @Test fun test_a_device_that_does_not_answer_is_asked_again_for_a_while() {
        pl.setSleep(10.0)
        pl.sleep.at = time.time() - 1
        val real = dev.call
        dev.call = { st, action, a -> if (action == "Pause") throw UpnpError("no answer") else real(st, action, a) }
        val s = poll("PLAYING", 70)
        assertIsNotNone(s["sleep"])
        assertIn("no answer", s["error"])
        pl.sleep.at = time.time() - 1000
        assertIsNone(poll("PLAYING", 71)["sleep"], "given up")
    }

    @Test fun test_kept_across_a_restart() {
        pl.setSleep(30.0)
        pl._saveQueue()
        val at = pl.sleep.at
        assertEqual(player.Player(queueFile = qfile, poll = false).sleep.at, at)
        pl.setSleep(after = "album")
        pl._saveQueue()
        assertEqual(player.Player(queueFile = qfile, poll = false).sleep.after, "album")
        val saved = json.loads(qfile.readText()) as Dict
        qfile.writeText(json.dumps(dictOf(*saved.pairs, "sleep" to dictOf("at" to time.time() - 3600, "after" to ""))))
        assertFalse(player.Player(queueFile = qfile, poll = false).sleep.armed, "its hour passed while the server was off: not now")
        qfile.writeText(json.dumps(dictOf(*saved.pairs, "sleep" to mutableListOf("nonsense"))))
        assertFalse(player.Player(queueFile = qfile, poll = false).sleep.armed)
    }

    @Test fun test_it_goes_with_the_music_to_another_device() {
        val other = test_player_logic.ScriptedRenderer(udn = "uuid:plain", host = "127.0.0.2")
        streammagic._known[other.udn] = false
        player._actionCache[other.udn] = mutableSetOf("SetAVTransportURI", "Play")
        val dst = player.Player(poll = false, udn = other.udn)
        dst.device = other
        pl.setSleep(after = "album")
        assertTrue(player.transfer(pl, dst, everything = false))
        assertEqual(Pair(pl.sleep.armed, dst.sleep.after), Pair(false, "album"))
    }

    @Test fun test_no_timer_for_a_device_asleep() {
        pl.setSleep(30.0)
        dev.power(false)
        assertIsNone(poll("PLAYING", 0)["sleep"], "it sleeps already")
        val (code, s) = post("/api/player/sleep", dictOf("minutes" to 10))
        assertEqual(Pair(code, s["error"]), Pair(409, "Scripted is asleep already"))
    }

    @Test fun test_another_source_goes_to_sleep_too() {
        pl.external = true; pl.now = null
        dev.call(AVT, "Stop")
        patch(pl, "_poll") {
            pl.goToSleep()
        }
        assertEqual(FakeCambridge.asked, listOf("NETWORK"))
        assertNotIn("Pause", dev.calls)
    }
}


/** What is kept of a timer, and what a restart brings back. */
class TimerRulesTest : TestCase() {
    lateinit var t: sleeptimer.SleepTimer

    override fun setUp() {
        t = sleeptimer.SleepTimer(player.Player(poll = false, udn = ""))
        t.pl.repeat = "off"; t.pl.index = 0
        val p = patcher(time, "time", { 10_000.0 })
        p.start()
        addCleanup { p.stop() }
    }

    @Test fun test_a_time_or_a_place_that_makes_no_sense_is_refused() {
        for (minutes in listOf(null, 0.0, 0.5, sleeptimer.MAX_MINUTES + 1.0)) {
            assertRaisesRegex<ValueError>("minutes") {
                t.set(minutes)
            }
        }
        assertRaisesRegex<ValueError>("after") {
            t.set(after = "disc")
        }
        assertFalse(t.armed)
        assertIsNone(t.json())
        assertIsNone(t.saved())
    }

    @Test fun test_what_was_saved_comes_back_unless_it_makes_no_sense() {
        for (bad in listOf(null, "x", dictOf(), dictOf("at" to true), dictOf("at" to "soon", "after" to "disc"))) {
            t.set(5.0)
            t.restore(bad)
            assertFalse(t.armed, bad)
        }
        t.restore(dictOf("after" to "track"))
        assertEqual(Pair(t.json(), t.endsHere()), Pair(dictOf("after" to "track", "left" to null), true))
        t.restore(dictOf("at" to 10_060))
        assertEqual(Pair(t.saved(), t.due()), Pair(dictOf("at" to 10_060.0, "after" to ""), false))
        val past = 10_000 - sleeptimer.TRIES - 1
        t.restore(dictOf("at" to past))
        assertFalse(t.armed)
        assertEqual(t.saved(), dictOf("at" to past, "after" to ""), "the server may start once more")
        assertFalse(t.due())
    }

    @Test fun test_the_album_ends_here_when_the_track_repeats_or_nothing_follows() {
        t.set(after = "album")
        t.pl.repeat = "one"
        assertTrue(t.endsHere())
        t.pl.repeat = "off"
        patch(t.pl, "_firstThere", returnValue = null) {
            assertTrue(t.endsHere())
        }
    }
}
