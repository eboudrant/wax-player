/** One player per device (zones): each page chooses its device, a browser plays only for itself, music that plays
 * goes along to the device chosen next, and the "shared" mode keeps one queue for every page, on a device of the house. */
package test_zones

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

val MAC = "mac-browser-0001"; val PHONE = "phone-browser-0002"


open class Zones : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: List<Any>
    lateinit var evo: ScriptedRenderer
    lateinit var mac: browser.BrowserDevice
    lateinit var phone: browser.BrowserDevice

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = listOf(renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR, config.PUBLIC_HOST, player.POLL_ZONES)
        renderers.SETTINGS_FILE = root / "settings.json"; player.POLL_SECONDS = 3600.0; config.DATA_DIR = root; config.PUBLIC_HOST = "127.0.0.1"
        player.POLL_ZONES = false
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in listOf(1, 2, 3)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        evo = ScriptedRenderer(udn = "uuid:evo")
        streammagic._known[evo.udn] = false
        player._actionCache[evo.udn] = mutableSetOf("SetAVTransportURI", "Play")
        renderers._lock.hold {
            renderers._devices[evo.udn] = evo
        }
        mac = _browser(MAC, "Chrome on Mac")
        phone = _browser(PHONE, "Safari on iPhone")
    }

    override fun tearDown() {
        renderers._lock.hold {
            for (udn in listOf(evo.udn, browser.udnOf(MAC), browser.udnOf(PHONE))) {
                renderers._devices.pop(udn, null)
            }
        }
        player._zones.clear()
        player._chosen.clear()
        renderers.SETTINGS_FILE = saved[0] as Path; player.POLL_SECONDS = saved[1] as Double; config.DATA_DIR = saved[2] as Path; config.PUBLIC_HOST = saved[3] as String; player.POLL_ZONES = saved[4] as Boolean
        tmp.cleanup()
    }

    open fun _browser(client: String, name: String): browser.BrowserDevice {
        val dev = browser.register(client, name)
        dev.sync("tab", dictOf(), claim = true)
        return dev
    }

    open fun _room(udn: String, name: String): ScriptedRenderer {
        val dev = ScriptedRenderer(udn = udn, host = "10.0.0.21")
        dev.name = name
        streammagic._known[udn] = false
        player._actionCache[udn] = mutableSetOf("SetAVTransportURI", "Play")
        renderers._lock.hold {
            renderers._devices[udn] = dev
        }
        addCleanup { renderers._devices.pop(udn, null) }
        return dev
    }
}


open class ZonesTest : Zones() {
    lateinit var had: List<String>
    lateinit var kitchen: ScriptedRenderer

    @Test fun test_each_browser_plays_for_itself() {
        val mac = player.zoneFor(MAC, browser.udnOf(MAC))
        player.choose(MAC, mac, browser.udnOf(MAC))
        mac.playTracks(listOf(1, 2), 0)
        assertEqual(player.zoneFor(PHONE, browser.udnOf(MAC)).zoneUdn(), "", "another browser cannot use it")
        val phone = player.zoneFor(PHONE, browser.udnOf(PHONE))
        player.choose(PHONE, phone, browser.udnOf(PHONE))
        phone.playTracks(listOf(3), 0)
        assertEqual(Pair(mac.state()["track"]["title"], phone.state()["track"]["title"]), Pair("Song 1", "Song 3"), "two queues")
        assertEqual(this.mac.want, "PLAYING")
        assertRaises<UpnpError> {
            player.choose(PHONE, phone, browser.udnOf(MAC))
        }
        val listed = renderers.status(phone.zoneUdn(), browser.udnOf(PHONE))["renderers"].map { r -> r["udn"] }
        assertIn(browser.udnOf(PHONE), listed)
        assertIn(evo.udn, listed)
        assertNotIn(browser.udnOf(MAC), listed, "the other browser is not listed")
    }

    @Test fun test_music_that_plays_goes_along() {
        val mac = player.zone(browser.udnOf(MAC))
        player.choose(MAC, mac, browser.udnOf(MAC))
        mac.playTracks(listOf(1, 2, 3), 1)
        this.mac.sync("tab", dictOf("cmd" to this.mac.cmd, "uri" to this.mac.uri, "state" to "PLAYING", "position" to 42, "duration" to 200))
        mac._poll()
        val s = player.choose(MAC, mac, evo.udn)
        assertEqual(Triple(s["zone"], s.dict("track")["title"], s["queue_length"]), Triple(evo.udn, "Song 2", 3))
        assertEqual(evo.transport, "PLAYING")
        assertEqual(this.mac.want, "STOPPED", "the browser went quiet")
        assertEqual(mac.state()["queue_length"], 0)
        assertEqual(player.defaultUdn(PHONE), evo.udn, "a new page starts on the last network device")
    }

    /** The page still names the device it was on: its queue has gone to the one of the first tap. */
    @Test fun test_a_tap_put_right_at_once_takes_the_music_along() {
        val room = _room("uuid:room", "Kitchen")
        val mac = player.zone(browser.udnOf(MAC))
        player.choose(MAC, mac, browser.udnOf(MAC))
        mac.playTracks(listOf(1, 2, 3), 1)
        this.mac.sync("tab", dictOf("cmd" to this.mac.cmd, "uri" to this.mac.uri, "state" to "PLAYING", "position" to 42, "duration" to 200))
        mac._poll()
        player.choose(MAC, mac, evo.udn)
        val s = player.choose(MAC, mac, room.udn)
        assertEqual(Triple(s["zone"], s.dict("track")["title"], s["queue_length"]), Triple(room.udn, "Song 2", 3))
        assertEqual(Pair(room.transport, evo.transport), Pair("PLAYING", "STOPPED"))
    }

    /** Nothing went along with the first tap: what plays there is somebody else's, and stays. */
    @Test fun test_a_tap_put_right_at_once_leaves_the_music_of_others() {
        val room = _room("uuid:room", "Kitchen"); val living = player.zone(evo.udn)
        living.device = evo
        for (to in listOf(room.udn, browser.udnOf(MAC))) {
            subTest("to" to to) {
                val mac = player.zone(browser.udnOf(MAC))
                player.choose(MAC, mac, browser.udnOf(MAC))
                living.playTracks(listOf(3), 0)  // in the living room
                player.choose(MAC, mac, evo.udn)
                val s = player.choose(MAC, mac, to)
                assertEqual(Pair(s["zone"], s["queue_length"]), Pair(to, 0))
                assertEqual(Pair(evo.transport, living.queue.map { e -> e.track }), Pair("PLAYING", listOf(3L)))
            }
        }
    }

    @Test fun test_an_album_begun_there_while_the_music_was_on_its_way_stays() {
        val mac = player.zone(browser.udnOf(MAC))
        player.choose(MAC, mac, browser.udnOf(MAC))
        mac.playTracks(listOf(1, 2), 0)
        this.mac.sync("tab", dictOf("cmd" to this.mac.cmd, "uri" to this.mac.uri, "state" to "PLAYING", "position" to 10, "duration" to 200))
        mac._poll()
        val evo = player.zone(this.evo.udn); val real = original(mac, "_handOver")

        fun handOver(stop: Any?): Any? {
            val moved = real(stop)
            evo.device = this.evo
            evo.playTracks(listOf(3), 0)  // somebody else, in the living room
            return moved
        }

        patch(mac, "_handOver", ::handOver) {
            val s = player.choose(MAC, mac, this.evo.udn)
            assertEqual(Pair(s.dict("track")["title"], evo.queue.map { e -> e.track }), Pair("Song 3", listOf(3)))
        }
        assertEqual(Pair(mac.queue.map { e -> e.track }, this.mac.want), Pair(listOf(1, 2), "PLAYING"), "the music that was on its way goes on where it was")
    }

    @Test fun test_a_choice_waits_for_one_that_leaves_the_same_device_and_for_no_other() {
        val mac = player.zone(browser.udnOf(MAC)); val phone = player.zone(browser.udnOf(PHONE))
        mac.leaving.acquire()  // a choice from there waits for a silent device
        val done: MutableList<Any?> = sharedList()
        val same = threading.Thread(target = { done.add(player.choose(MAC, mac, evo.udn)["zone"]) })
        same.start()
        player.choose(PHONE, phone, browser.udnOf(PHONE))  // another room: at once
        same.join(0.2)
        assertEqual(done, listOf<Any?>())
        mac.leaving.release()
        same.join(10)
        assertEqual(done, listOf(evo.udn))
    }

    @Test fun test_a_device_that_plays_keeps_its_music() {
        val evo = player.zone(this.evo.udn)
        player.choose(PHONE, evo, this.evo.udn)
        evo.playTracks(listOf(3), 0)
        evo._poll()
        val mac = player.zone(browser.udnOf(MAC))
        player.choose(MAC, player.zone(""), browser.udnOf(MAC))
        mac.playTracks(listOf(1, 2), 0)
        this.mac.sync("tab", dictOf("cmd" to this.mac.cmd, "uri" to this.mac.uri, "state" to "PLAYING", "position" to 10, "duration" to 200))
        mac._poll()
        val s = player.choose(MAC, mac, this.evo.udn)
        assertEqual(s.dict("track")["title"], "Song 3", "the Evo goes on with its own music")
        assertEqual(mac.state()["track"]["title"], "Song 1", "and the browser's music stays there")
    }

    @Test fun test_a_paused_queue_stays_where_it_is() {
        val mac = player.zone(browser.udnOf(MAC))
        player.choose(MAC, mac, browser.udnOf(MAC))
        mac.playTracks(listOf(1), 0)
        mac.pause()
        val s = player.choose(MAC, mac, evo.udn)
        assertEqual(s["queue_length"], 0)
        assertEqual(mac.state()["queue_length"], 1)
    }

    @Test fun test_shared_mode_is_one_queue_for_every_page() {
        val kitchen = _room("uuid:kitchen", "Kitchen")
        player.setQueueMode("shared")
        player.choose(PHONE, player.zoneFor(PHONE, ""), this.evo.udn)
        val evo = player.zoneFor(PHONE, "uuid:kitchen")
        assertIs(evo, player.zone(this.evo.udn), "the page's own choice among the devices of the house does not count")
        evo.playTracks(listOf(1, 2), 0)
        this.evo.transport = "PAUSED_PLAYBACK"
        evo._poll()
        val s = player.choose(MAC, player.zoneFor(MAC, ""), kitchen.udn)
        assertEqual(Triple(s["zone"], s["queue_length"], s["transport"]), Triple(kitchen.udn, 2, "STOPPED"), "paused, moved")
        assertIs(player.zoneFor(PHONE, ""), player.zone(kitchen.udn), "every page follows")
        assertRaises<ValueError> {
            player.setQueueMode("other")
        }
    }

    // one queue for all, and a device that has given it away plays on by its own remote with what it still had

    /** The queue was on the network device, 0:42 into its first track, and went to another one, where it waits. */
    fun _givenAway(): Pair<player.Player, player.Player> {
        player.setQueueMode("shared")
        player.choose(PHONE, player.zoneFor(PHONE, ""), this.evo.udn)
        val evo = player.zone(this.evo.udn)
        evo.playTracks(listOf(1, 2, 3), 0)
        had = (0 until 3).map { i -> evo._item(i).first }
        this.evo.rel = 42; this.evo.transport = "PAUSED_PLAYBACK"
        evo._poll()
        kitchen = _room("uuid:kitchen", "Kitchen")
        player.choose(PHONE, player.zoneFor(PHONE, ""), kitchen.udn)
        evo._poll()
        this.evo.calls.clear()
        return Pair(evo, player.zone(kitchen.udn))
    }

    fun _remote(evo: player.Player, url: String, rel: Int, polls: Int = 3) {
        this.evo.transport = "PLAYING"; this.evo.uri = url; this.evo.rel = rel
        for (_ in 0 until polls) {
            evo._poll()
        }
    }

    fun _changes(): List<String> {
        return evo.calls.filter { c -> !c.startsWith("Get") }
    }

    @Test fun test_the_queue_goes_to_the_device_that_plays_it() {
        val (evo, kitchen) = _givenAway()
        assertEqual(player.zoneFor(MAC, "").state()["zone"], this.kitchen.udn)
        patch(player, "BY_HAND", 0) {
            _remote(evo, had[0], 43)
        }
        val s = player.zoneFor(MAC, "").state()
        assertEqual(listOf(s["zone"], s["transport"], s["queue_length"], s["index"], s["position"]), listOf(this.evo.udn, "PLAYING", 3, 0, 43))
        assertEqual(Triple(s["external"], s["track"]["title"], kitchen.state()["queue_length"]), Triple(false, "Song 1", 0))
        assertEqual(_changes(), listOf<Any?>(), "nothing is played anew")
        _remote(evo, had[1], 3)
        assertEqual(player.zoneFor(MAC, "").state()["track"]["title"], "Song 2")
    }

    @Test fun test_it_goes_there_at_the_track_that_plays_and_from_a_device_that_is_gone() {
        val (evo, kitchen) = _givenAway()
        kitchen.device = null
        patch(player, "BY_HAND", 0) {
            _remote(evo, had[2], 5)
        }
        assertEqual(player.zoneFor(MAC, "").state()["track"]["title"], "Song 3")
    }

    @Test fun test_the_queue_stays_where_it_plays() {
        val (evo, kitchen) = _givenAway()
        patch(player, "BY_HAND", 0) {
            kitchen.transport = "PLAYING"; kitchen.connected = true
            _remote(evo, had[0], 43)
            assertEqual(len(kitchen.queue), 3)
            kitchen.transport = "PAUSED_PLAYBACK"
            _remote(evo, had[0], 44)
            assertEqual(len(kitchen.queue), 3, "a pause in the kitchen is no wish to hear the other room")
            this.evo.transport = "PAUSED_PLAYBACK"
            evo._poll()
            _remote(evo, had[0], 44)
            assertEqual(Pair(len(kitchen.queue), this.kitchen.transport), Pair(0, "STOPPED"), "Play was pressed there")
        }
    }

    @Test fun test_a_device_that_vanished_while_it_played_is_waited_for() {
        val (evo, kitchen) = _givenAway()
        kitchen.transport = "PLAYING"
        patch(player, "BY_HAND", 0) {
            for (connected in listOf(true, false)) {  // it is not missed at once
                kitchen.connected = connected
                _remote(evo, had[0], 43)
                assertEqual(len(kitchen.queue), 3)
            }
            kitchen.lock.hold {
                kitchen._gone()
            }
            _remote(evo, had[0], 160)
        }
        assertEqual(len(evo.queue), 3)
    }

    @Test fun test_a_device_not_asked_yet_after_a_start_may_play() {
        val (evo, _) = _givenAway()
        val other = player.zone(_room("uuid:bath", "Bath").udn)
        player.choose(PHONE, player.zoneFor(PHONE, ""), "uuid:bath")
        other.looked = false
        patch(player, "BY_HAND", 0) { patch(player, "_began", time.monotonic()) {
            _remote(evo, had[0], 43)
            assertEqual(len(other.queue), 3)
            other.looked = true
            _remote(evo, had[0], 43)
        } }
        assertEqual(len(evo.queue), 3)
    }

    @Test fun test_a_button_for_the_chosen_one_counts() {
        val (evo, kitchen) = _givenAway()
        _remote(evo, had[0], 43)
        time.sleep(0.15)
        kitchen._newCommand()
        patch(player, "BY_HAND", 0.1) {
            evo._poll()
            assertEqual(len(kitchen.queue), 3, "counted anew")
            time.sleep(0.15)
            evo._poll()
        }
        assertEqual(len(evo.queue), 3)
    }

    @Test fun test_a_full_disk_loses_no_queue() {
        val (evo, kitchen) = _givenAway()
        val said: Mock
        patch(player, "BY_HAND", 0) { patch(renderers, "saveSettings", sideEffect = OSError(28, "No space left on device")) { patch(builtins, "print") { said_ ->
            said = said_
            _remote(evo, had[0], 43)
        } } }
        assertEqual(Pair(len(kitchen.queue), len(evo.queue)), Pair(0, 3))
        assertIn("No space left", str(said.callArgsList))
    }

    @Test fun test_a_speaker_that_once_left_its_group() {
        val (evo, _) = _givenAway()
        player._movedTo[this.evo.udn] = "uuid:elsewhere"
        addCleanup { player._movedTo.clear() }
        patch(player, "BY_HAND", 0) {
            _remote(evo, had[0], 43)
        }
        assertEqual(player.zoneFor(MAC, "").state()["queue_length"], 3)
    }

    @Test fun test_what_is_not_of_this_queue_does_not_take_it() {
        val (evo, kitchen) = _givenAway()
        patch(player, "BY_HAND", 0) {
            for (url in listOf(had[0].replace("127.0.0.1", "10.0.0.77"), "http://radio.test/stream", had[0].split("?")[0] + "?e=999999")) {
                _remote(evo, url, 43)
                assertEqual(len(kitchen.queue), 3, url)
            }
            renderers.saveSettings("queue_mode" to "device")
            _remote(evo, had[0], 43)
            assertEqual(len(kitchen.queue), 3, "a queue for each device: each keeps its own")
        }
    }

    @Test fun test_a_moment_between_two_tracks_moves_nothing() {
        val (evo, kitchen) = _givenAway()
        _remote(evo, had[0], 43)
        assertEqual(len(kitchen.queue), 3, "not at once")
        kitchen.transport = "PLAYING"; kitchen.connected = false
        evo._poll()
        kitchen.transport = "STOPPED"
        patch(player, "BY_HAND", 0.1) {
            evo._poll()
            assertEqual(len(kitchen.queue), 3, "counted anew")
            time.sleep(0.15)
            evo._poll()
        }
        assertEqual(len(kitchen.queue), 0)
    }

    /** The queue goes to another device, and the first has not heard, or not done, the Stop. */
    @Test fun test_a_device_that_has_not_stopped_yet_does_not_take_it_back() {
        player.setQueueMode("shared")
        player.choose(PHONE, player.zoneFor(PHONE, ""), this.evo.udn)
        val evo = player.zone(this.evo.udn)
        evo.playTracks(listOf(1, 2), 0)
        evo._poll()
        val real = this.evo.call
        patch(this.evo, "call", { s: Any?, a: Any?, k: Array<out Pair<String, Any?>> -> if (a == "Stop") dictOf() else real(s, a, k) }) { patch(player, "BY_HAND", 0) {
            player.choose(PHONE, player.zoneFor(PHONE, ""), _room("uuid:kitchen", "Kitchen").udn)
            val kitchen = player.zone("uuid:kitchen")
            kitchen.transport = "STOPPED"
            for (_ in 0 until 3) {
                evo._poll()
            }
            assertEqual(len(kitchen.queue), 2)
        } }
    }

    @Test fun test_automatic_is_a_queue_per_device_for_the_server() {
        player.setQueueMode("auto")
        assertEqual(Pair(player.queueMode(), player.queueAuto()), Pair("device", true), "a client that does not know it sees what it knows")
        val status = renderers.status("", "", player.queueMode(), player.queueAuto())
        assertEqual(Pair(status["queue_mode"], status["queue_auto"]), Pair("device", true))
        assertIsNot(player.zoneFor(MAC, browser.udnOf(MAC)), player.zoneFor(PHONE, browser.udnOf(PHONE)))
        player.setQueueMode("device")
        assertFalse(player.queueAuto())
    }

    /** The one chosen last first, no device asked, nobody else's browser. */
    @Test fun test_which_devices_play() {
        val kitchen = _room("uuid:kitchen", "Kitchen"); val bath = _room("uuid:bath", "Bath")
        for (dev in listOf(kitchen, bath, evo)) {
            player.choose(PHONE, player.zone(""), dev.udn)
        }
        player.zone(kitchen.udn).playTracks(listOf(1), 0)
        player.zone(kitchen.udn).pollOnce()
        bath.uri = "http://radio.test/live.mp3"; bath.transport = "PLAYING"
        player.zone(bath.udn).pollOnce()
        val mac = player.zone(browser.udnOf(MAC))
        player.choose(MAC, mac, browser.udnOf(MAC))
        mac.playTracks(listOf(2), 0)
        val said: Dict
        patch(ScriptedRenderer::class, "call", sideEffect = AssertionError("no device is asked")) {
            said = player.nowPlaying()
        }
        assertEqual(
            said["devices"].map { d -> listOf(d["udn"], d["name"], d["playing"], d["ours"]) },
            listOf(listOf(evo.udn, "Scripted", false, false), listOf(bath.udn, "Bath", true, false), listOf(kitchen.udn, "Kitchen", true, true)),
        )
        patch(sonos, "leader", { udn: Any? -> if (udn == kitchen.udn) bath.udn else udn }) {
            assertEqual(player.nowPlaying()["devices"].map { d -> d["name"] }, listOf("Scripted", "Bath"), "a speaker plays through its leader")
        }
        val idle = player.zone(evo.udn)
        idle.external = true; idle.now = dictOf("state" to "play")  // a source of its own, which its UPnP side does not tell of
        assertEqual(listOf(idle.sounds(), idle._playingOurs()), listOf(true, false))
        idle.external = false; idle.now = null
        bath.transport = "PAUSED_PLAYBACK"
        player.zone(bath.udn).pollOnce()
        patch(kitchen, "call", sideEffect = UpnpError("switched off")) {
            player.zone(kitchen.udn).pollOnce()
        }
        assertEqual(player.nowPlaying()["devices"].map { d -> d["playing"] }, listOf(false, false, false), "paused, and one that does not answer")
    }

    @Test fun test_which_devices_play_is_not_known_right_after_a_start() {
        val pl = player.zone(evo.udn)
        patch(player, "_began", time.monotonic()) {
            assertFalse(player.nowPlaying()["known"])
            pl.device = evo
            pl.pollOnce()
            assertTrue(player.nowPlaying()["known"])
            player.zone("uuid:switched-off").pollOnce()
            assertFalse(player.nowPlaying()["known"])
        }
        patch(player, "_began", time.monotonic() - player.START_TAKES - 1) {
            assertTrue(player.nowPlaying()["known"], "a device that is off is not waited for")
        }
    }

    @Test fun test_an_answer_does_not_wait_for_a_command() {
        val pl = player.zone(evo.udn)
        pl.device = evo
        val held = threading.Event()
        val done = threading.Event()

        fun hold() {
            pl.lock.hold {
                held.set()
                done.wait(5)
            }
        }

        val t = threading.Thread(target = { hold() })
        t.start()
        held.wait(5)
        val began = time.monotonic()
        val said = player.nowPlaying()
        done.set()
        t.join()
        assertEqual(len(said["devices"]), 1)
        assertLess(time.monotonic() - began, 1)
    }

    @Test fun test_players_of_browsers_have_a_limit() {
        fun ask(n: Int): player.Player {
            val c = "some-browser-${f(n, "02d")}"
            return player.zoneFor(c, browser.udnOf(c))
        }

        patch(player, "MAX_BROWSERS", 4) {
            val mac = player.browserZone(this.mac.udn); val phone = player.browserZone(this.phone.udn)
            val first = ask(1); val _ = ask(2)
            assertEqual(ask(3).zoneUdn(), browser.udnOf("some-browser-03"), "a silent one makes room")
            assertNotIn(first.udn, player._zones, "the longest silent")
            assertTrue(first._endedForGood)
            assertIs(player.browserZone(this.mac.udn), mac, "those whose page is open stay")
            assertIs(player.browserZone(this.phone.udn), phone)
            for (n in listOf(4, 5)) {
                _browser("some-browser-${f(n, "02d")}", "x")
                assertIsNotNone(player.browserZone(browser.udnOf("some-browser-${f(n, "02d")}")))
            }
            assertIsNone(player.browserZone(browser.udnOf("some-browser-06")), "every page is open: no more")
            assertEqual(ask(6).zoneUdn(), "", "a request goes to the player without a device")
            assertEqual(player._zones.keys.count { u -> u.startsWith("browser:") }, 4)
        }
        for (n in listOf(4, 5)) {
            renderers._devices.pop(browser.udnOf("some-browser-${f(n, "02d")}"), null)
        }
    }

    @Test fun test_browsers_from_outside_take_half_of_the_places() {
        patch(player, "MAX_BROWSERS", 4) {
            for (n in listOf(1, 2)) {
                _browser("away-browser-${f(n, "02d")}", "x")
                addCleanup { renderers._devices.pop(browser.udnOf("away-browser-${f(n, "02d")}"), null) }
                assertIsNotNone(player.browserZone(browser.udnOf("away-browser-${f(n, "02d")}"), outside = true))
            }
            assertIsNone(player.browserZone(browser.udnOf("away-browser-03"), outside = true))
            renderers.saveSettings("renderer_udn" to evo.udn)
            val late = "away-browser-03"
            assertRaises<player.NoPlace> {  // nor does it get the device at home
                player.zoneFor(late, browser.udnOf(late), true)
            }
            assertIsNotNone(player.browserZone(mac.udn))
            assertIsNotNone(player.browserZone(phone.udn))
        }
    }

    @Test fun test_the_player_of_a_browser_that_left_ends_and_its_queue_waits() {
        renderers.saveSettings("renderer_udn" to evo.udn)
        val udn = browser.udnOf(MAC)
        val pl: player.Player
        patch(player, "POLL_ZONES", true) { patch(player, "POLL_SECONDS", 0.02) {
            pl = player.zoneFor(MAC, udn)
            player.choose(MAC, pl, udn)
            pl.add(listOf(1, 2))
            time.sleep(0.2)
            assertIs(player.existingZone(udn), pl, "its page syncs")
            patch(browser, "FORGET", 0.1) {
                mac.bye("tab")
                for (_ in 0 until 100) {
                    if (player.existingZone(udn) == null) {
                        break
                    }
                    time.sleep(0.05)
                }
            }
        } }
        assertIsNone(player.existingZone(udn))
        assertIsNone(renderers.get(udn))
        assertFalse(threading.enumerate().filter { t -> (t._target as? kotlin.jvm.internal.CallableReference)?.boundReceiver === pl && t.isAlive() }, "no thread left")
        mac = _browser(MAC, "Chrome on Mac")
        assertEqual(player.browserZone(udn)!!.state()["queue_length"], 2, "the page is back: so is its queue")
    }

    @Test fun test_a_browser_that_is_gone_is_not_followed() {
        val pl = player.zone(mac.udn)
        pl._made = 0.0
        assertTrue(pl._pageLeft())
        val network = player.zone(evo.udn)
        network._made = 0.0
        assertFalse(network._pageLeft(), "a device of the network is followed for ever")
    }

    @Test fun test_no_file_for_a_queue_never_used() {
        val pl = player.zone(browser.udnOf(MAC))
        pl._saveQueue()
        assertFalse(pl.queueFile!!.exists())
        pl.add(listOf(1))
        pl._saveQueue()
        assertTrue(pl.queueFile!!.exists())
    }

    @Test fun test_incognito_is_one_setting() {
        val a = player.zone(evo.udn); val b = player.zone(browser.udnOf(MAC))
        a.setIncognito(true)
        assertTrue(b.state()["incognito"])
        b.setIncognito(false)
        assertFalse(a.state()["incognito"])
    }

    @Test fun test_queues_are_kept_per_device_and_the_old_queue_file_is_taken() {
        renderers.saveSettings("renderer_udn" to evo.udn)
        (config.DATA_DIR / "queue.json").writeText(json.dumps(dictOf("index" to 0, "paths" to mutableListOf("A/01.flac", "A/02.flac"), "entries" to mutableListOf(5, 6))))
        val pl = player.start()
        assertEqual(Pair(pl.zoneUdn(), pl.state()["queue_length"]), Pair(evo.udn, 2), "before zones: the saved device's")
        assertFalse((config.DATA_DIR / "queue.json").exists())
        val mac = player.zone(browser.udnOf(MAC))
        mac.add(listOf(3))
        mac._saveQueue()
        pl._saveQueue()
        player._zones.clear()
        player.start()
        assertEqual(player.zone(evo.udn).state()["queue_length"], 2, "after a restart")
        assertNotIn(browser.udnOf(MAC), player._zones, "a browser's comes back with its page")
        assertEqual(player.zone(browser.udnOf(MAC)).state()["queue_length"], 1)
    }

    @Test fun test_requests_name_their_device() {
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        val base = "http://127.0.0.1:${s(httpd.serverAddress.second)}"

        fun call(path: String, client: String, zone: String, body: Any? = null): Any? {
            val req = urllib.request.Request(base + path, data = if (body != null) json.dumps(body).encode() else null,
                                         headers = mapOf("X-Wax-Client" to client, "X-Wax-Zone" to zone, "Content-Type" to "application/json"))
            return with_(urllib.request.urlopen(req, timeout = 5)) { r ->
                json.loads(r.read())
            }
        }

        try {
            val mac = browser.udnOf(MAC)
            assertEqual(call("/api/renderers/select", MAC, "", dictOf("udn" to mac))["zone"], mac)
            assertEqual(call("/api/player/play", MAC, mac, dictOf("track_ids" to mutableListOf(1)))["track"]["title"], "Song 1")
            assertEqual(call("/api/player", PHONE, mac)["zone"], "", "not the phone's to see")
            assertEqual(call("/api/player/queue", MAC, mac)["items"][0]["title"], "Song 1")
            val listed = call("/api/renderers", PHONE, "")["renderers"].map { r -> r["udn"] }
            assertNotIn(mac, listed)
            assertEqual(call("/api/settings/queue_mode", MAC, mac, dictOf("mode" to "auto")), dictOf("queue_mode" to "device", "queue_auto" to true))
            assertEqual(listOf("queue_auto", "devices").map { k -> call("/api/playing", PHONE, "")[k] }, listOf(true, listOf<Any?>()))
            assertEqual(call("/api/settings/queue_mode", MAC, mac, dictOf("mode" to "shared"))["queue_mode"], "shared")
            assertFalse(call("/api/renderers", PHONE, "")["queue_auto"])
            assertEqual(call("/api/renderers", PHONE, "")["queue_mode"], "shared")
            assertEqual(listOf(MAC, PHONE).map { c -> call("/api/player", c, mac)["zone"] }, listOf(mac, ""), "the page that switched plays on, for itself only")
        } finally {
            httpd.shutdown()
            httpd.serverClose()
        }
    }
}
