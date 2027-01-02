/** The server starts again while a browser, or another client that plays by itself, plays: its music goes on, when what it says is a place in its own
 * queue. Anything else, and it is told that nothing plays, as before. */
package test_goes_on

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.MEDIA_RENDERER
import server.upnp.device.Service
import testing.*

val CLIENT = "client-0123456789"; val OTHER = "client-9876543210"


/** Another device of the house. */
class Room : Device(
        "http://127.0.0.1:1/d", "uuid:room", "Room", "Maker", "", MEDIA_RENDERER, mutableMapOf(AVT to Service(AVT, "", ""))) {
    var transport = "STOPPED"; var uri = ""

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action == "SetAVTransportURI") {
            uri = args.toMap()["CurrentURI"] as String
        }
        if (action in listOf("Play", "Pause", "Stop")) {
            transport = mapOf("Play" to "PLAYING", "Pause" to "PAUSED_PLAYBACK", "Stop" to "STOPPED").getValue(action)
        }
        if (action == "GetTransportInfo") {
            return mutableMapOf("CurrentTransportState" to transport)
        }
        if (action == "GetPositionInfo") {
            return mutableMapOf("TrackURI" to uri, "RelTime" to "0:00:40", "TrackDuration" to "0:03:20")
        }
        return mutableMapOf()
    }
}


/** Plays what it is told, by the rules of shared/cases/play-here.json, and counts what is heard to break. */
class Client(client: String = CLIENT, tab: String = "tab-1", says: Boolean = true) {
    var client = client; var tab = tab; var says = says
    var uri: Any? = ""; var nextUri = ""
    var state = "STOPPED"; var pos: Any? = 0.0; var cmd = 0; var load = -1; var seek = -1
    var volume = 80
    var breaks = 0  // a track loaded, a jump, or silence

    fun report(): Dict {
        val r = dictOf("cmd" to cmd, "uri" to uri, "state" to state, "position" to pos, "duration" to 200, "volume" to volume)
        return if (says) dictOf(*r.pairs, "load" to load, "seek" to seek) else r
    }

    /** The track is over: on to the next one, if it has one. */
    fun ends() {
        if (nextUri.isNotEmpty()) {
            uri = nextUri; nextUri = ""; pos = 0.0
        } else {
            state = "ENDED"
        }
    }

    fun take(d: Dict) {
        if (!truthy(d["active"])) {
            breaks += if (state == "PLAYING") 1 else 0
            uri = ""; state = "STOPPED"
            return
        }
        if (d.str("uri") != uri || d.int("load") != load) {
            breaks += 1
            pos = 0.0
        } else if (d.dict("seek").int("seq") != seek) {
            breaks += 1
            pos = d.dict("seek").num("to")
        }
        if (d.str("want") != "PLAYING" && state == "PLAYING") {
            breaks += 1
        }
        cmd = d.int("cmd"); uri = d.str("uri"); load = d.int("load"); nextUri = d.str("next_uri"); seek = d.dict("seek").int("seq")
        state = if (d.str("uri").isNotEmpty()) d.str("want") else "STOPPED"
    }
}


open class GoesOnTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        val saved = listOf(renderers.SETTINGS_FILE, config.DATA_DIR, player.POLL_ZONES, player.player)
        addCleanup { _back(saved) }
        renderers.SETTINGS_FILE = root / "settings.json"; config.DATA_DIR = root; player.POLL_ZONES = false; player.player = null
        _forget()
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in 1 until 6) {
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)",
                n, "A/0$n.flac", "Song $n", n,
            )
        }
        c.commit()
    }

    fun _back(saved: List<Any?>) {
        _forget()
        renderers.SETTINGS_FILE = saved[0] as Path; config.DATA_DIR = saved[1] as Path; player.POLL_ZONES = saved[2] as Boolean; player.player = saved[3] as player.Player?
    }

    companion object {
        fun _forget() {
            player._zones.clear()
            renderers._lock.hold {
                for (udn in renderers._devices.keys.filter { u -> u.startsWith("browser:") }) {
                    renderers._devices.pop(udn)
                    renderers._seenAt.pop(udn, null)
                }
            }
        }
    }

    /** As the handler does it (server/handler.py _browser). */
    fun sync(c: Client, claim: Boolean = false, whose: String = ""): Dict {
        val pl = player.browserZone(browser.udnOf(c.client, whose), whose.isNotEmpty(), whose)!!
        val dev = browser.register(c.client, "Chrome on Mac", "", whose)
        if (!claim) {
            pl.goesOn(dev, c.tab, c.report())
        }
        val d = dev.sync(c.tab, c.report(), claim = claim)
        if (!claim) {
            pl.follow()
        }
        c.take(d)
        return d
    }

    fun pl(c: Client, whose: String = ""): player.Player {
        return player.browserZone(browser.udnOf(c.client, whose), whose.isNotEmpty(), whose)!!
    }

    fun plays(c: Client, tracks: List<Long> = listOf(1, 2, 3), index: Int = 0, pos: Double = 70.0, whose: String = ""): player.Player {
        sync(c, claim = true, whose = whose)
        val pl = this.pl(c, whose)
        pl.device = renderers.get(browser.udnOf(c.client, whose))
        pl.playTracks(tracks, index)
        sync(c, whose = whose)
        for (at in listOf(1.0, pos)) {
            c.pos = at
            sync(c, whose = whose)
            pl._poll()
        }
        sync(c, whose = whose)
        assertEqual(Pair(c.state, truthy(c.nextUri)), Pair("PLAYING", index + 1 < len(tracks)))
        c.breaks = 0
        return pl
    }

    /** The server stops, and starts again `away` seconds later. */
    fun restart(away: Number = 5.0) {
        for (pl in player._zones.values.toList()) {
            pl._saveQueue()
        }
        _forget()
        val c = database.conn()
        c.execute("UPDATE u.listens SET ended_at = ended_at - ?", away)
        for (f in (root / "queues").glob("*.json")) {
            os.utime(f, Pair(time.time() - away.toDouble(), time.time() - away.toDouble()))
        }
        c.commit()
        history.setup(c)
    }

    // ── it goes on ──

    @Test fun test_in_the_middle_of_a_track_nothing_is_heard_and_the_listen_goes_on() {
        val c = Client()
        var pl = plays(c)
        pl.seek(90.0)
        sync(c)
        c.breaks = 0; c.pos = 100.0
        sync(c)
        pl._poll()
        val listens = database.query("SELECT id FROM u.listens")
        restart()
        c.pos = 112.0
        val d = sync(c)
        assertEqual(Triple(c.breaks, c.state, d["volume"]), Triple(0, "PLAYING", 80))
        assertTrue(d.str("next_uri").startsWith("/media/2.flac"), "the next one is in the first answer already")
        pl = this.pl(c)
        pl._poll()
        val s = pl.state()
        assertEqual(listOf(s["playing"], s["position"], s["track"]["title"], s["queue_length"]), listOf(true, 112, "Song 1", 3))
        assertEqual(database.query("SELECT id FROM u.listens"), listens, "one listen, not two")
        assertEqual(database.query("SELECT outcome FROM u.listens")[0]["outcome"], "playing")
        pl.pause()
        sync(c)
        assertEqual(c.state, "PAUSED_PLAYBACK", "a command reaches it")
    }

    @Test fun test_the_next_track_began_by_itself_while_the_server_was_away() {
        val c = Client()
        plays(c)
        restart()
        c.ends()
        c.pos = 8.0
        val d = sync(c)
        assertEqual(Triple(c.breaks, str(c.uri).split("?")[0], d.str("next_uri").split("?")[0]), Triple(0, "/media/2.flac", "/media/3.flac"))
        val pl = this.pl(c)
        pl._poll()
        assertEqual(Triple(pl.index, pl.state()["track"]["title"], pl.state()["playing"]), Triple(1, "Song 2", true))
        c.ends()  // and the joint after it
        sync(c)
        pl._poll()
        assertEqual(Pair(c.breaks, pl.index), Pair(0, 2))
    }

    @Test fun test_a_place_that_is_neither_the_saved_one_nor_the_next() {
        val c = Client()
        var pl = plays(c, listOf(1, 2, 3, 4, 5), 3)
        restart()
        val f = pl.queueFile!!
        f.writeText(json.dumps(dictOf(*json.loads(f.readText()).pairs, "index" to 0)))
        sync(c)
        pl = this.pl(c)
        for (_ in 0 until 3) {
            pl._poll()
            sync(c)
        }
        assertEqual(Triple(c.breaks, pl.index, pl.state()["track"]["title"]), Triple(0, 3, "Song 4"))
    }

    @Test fun test_paused_meanwhile_it_stays_paused_at_its_place() {
        val c = Client()
        plays(c)
        restart(away = 9 * 3600)
        c.state = "PAUSED_PLAYBACK"
        sync(c)
        val pl = this.pl(c)
        pl._poll()
        assertEqual(listOf(c.breaks, c.state, pl.state()["position"], pl.state()["playing"]), listOf(0, "PAUSED_PLAYBACK", 70, false))
        pl.resume()
        sync(c)
        assertEqual(Triple(c.state, c.pos, c.breaks), Triple("PLAYING", 70, 0))
    }

    @Test fun test_the_track_was_over_and_the_page_had_no_next_one() {
        val c = Client()
        plays(c)
        restart(away = 60)
        c.nextUri = ""
        c.ends()
        val d = sync(c)
        assertEqual(Pair(d.str("uri").split("?")[0], d["want"]), Pair("/media/2.flac", "PLAYING"))
        assertEqual(pl(c).index, 1)
    }

    @Test fun test_the_last_track_was_over() {
        val c = Client()
        plays(c, listOf(1, 2), 1)
        restart(away = 60)
        c.ends()
        assertEqual(sync(c)["uri"], "")
    }

    @Test fun test_two_devices_go_on_each_with_its_own_queue() {
        val a = Client(); val b = Client(OTHER)
        plays(a)
        plays(b, listOf(4, 5), 0)
        restart()
        sync(b)
        sync(a)
        assertEqual(Pair(a.breaks, b.breaks), Pair(0, 0))
        assertEqual(listOf(a, b).map { c -> pl(c).state()["track"]["title"] }, listOf("Song 1", "Song 4"))
    }

    @Test fun test_after_an_hour_of_silence_the_device_is_made_anew_and_goes_on_the_same_way() {
        val c = Client()
        player.endBrowser(plays(c))
        assertIsNone(renderers.get(browser.udnOf(CLIENT)))
        sync(c)
        assertEqual(Pair(c.breaks, c.state), Pair(0, "PLAYING"))
    }

    // ── the queue meanwhile ──

    @Test fun test_the_queue_was_changed_before_it_came_back() {
        val c = Client()
        plays(c)
        restart()
        val pl = this.pl(c)
        pl.remove(1)
        assertTrue(sync(c).str("next_uri").startsWith("/media/3.flac"), "the next one is the new queue's")
        assertEqual(c.breaks, 0)
    }

    @Test fun test_its_track_was_taken_from_the_queue() {
        val c = Client()
        plays(c)
        restart()
        val pl = this.pl(c)
        pl.lock.hold {
            pl._handOver(stop = false)
        }
        assertEqual(Pair(sync(c)["uri"], c.state), Pair("", "STOPPED"))
    }

    @Test fun test_one_queue_for_all_is_on_another_device() {  // and this one has its own
        val c = Client()
        plays(c)
        restart()
        renderers.saveSettings("renderer_udn" to "uuid:speaker", "queue_mode" to "shared")
        sync(c)
        assertEqual(Pair(c.breaks, c.state), Pair(0, "PLAYING"))
    }

    // ── tabs ──

    @Test fun test_a_silent_tab_that_comes_first_makes_room_for_the_one_that_plays() {
        val c = Client(); val silent = Client(tab = "tab-2")
        plays(c)
        restart()
        sync(silent)
        sync(c)
        assertEqual(Pair(c.breaks, c.state), Pair(0, "PLAYING"))
        assertFalse(sync(silent)["active"])
        val both = Client(tab = "tab-3")
        both.uri = c.uri; both.state = "PLAYING"; both.load = c.load; both.seek = c.seek; both.cmd = c.cmd
        assertFalse(sync(both)["active"], "the first that says so has it")
    }

    @Test fun test_the_volume_stays_that_of_the_tab_that_plays() {
        val c = Client(); val silent = Client(tab = "tab-2")
        c.volume = 20; silent.volume = 100
        plays(c)
        restart()
        sync(silent)
        assertEqual(sync(c)["volume"], 20)
    }

    @Test fun test_a_tab_that_was_given_music_keeps_it() {
        val c = Client(); val first = Client(tab = "tab-2")
        plays(c)
        restart()
        sync(first, claim = true)
        val pl = this.pl(c)
        pl.device = renderers.get(browser.udnOf(CLIENT))
        pl.playTracks(listOf(4, 5), 0)
        sync(c)
        assertEqual(Pair(c.state, sync(first).str("uri").split("?")[0]), Pair("STOPPED", "/media/4.flac"))
    }

    // ── not taken ──

    @Test fun test_only_the_very_address_that_the_server_gave() {
        val c = Client()
        plays(c)
        restart()
        val right = c.uri as String
        val entry = right.split("e=")[1]
        for (uri in listOf(
            "http://192.0.2.5:80$right",
            "//192.0.2.5$right",
            "$right&x=1",
            "/x$right",
            "/media/1.mp3?e=$entry",
            "/media/2.flac?e=$entry",
            "/media/1.flac?e=999999",
            "",
            null,
            7,
            listOf(right),
        )) {
            c.uri = uri; c.state = "PLAYING"
            assertEqual(sync(c)["uri"], "", uri)
            assertTrue((renderers.get(browser.udnOf(CLIENT)) as browser.BrowserDevice).untouched, uri)
            c.cmd = 3; c.load = 3; c.seek = 3
        }
        c.uri = right; c.state = "PLAYING"
        assertEqual(sync(c)["uri"], right)
    }

    @Test fun test_the_numbers_have_to_be_numbers() {
        val c = Client()
        plays(c)
        val good = c.report()
        for (key in listOf("cmd", "load", "seek")) {
            for (bad in listOf(null, true, "3", 3.0, 3.5, -1, browser.COUNT_MOST + 1, json.loads("1" + "0".repeat(30)), listOf(3), float("nan"))) {
                assertIsNone(browser.counters(dictOf(*good.pairs, key to bad)), Pair(key, bad))
            }
        }
        assertIsNone(browser.counters(dictOf(*good.pairs, "load" to 0)))
        assertEqual(browser.counters(dictOf(*good.pairs, "seek" to 0)), Triple(good["cmd"], good["load"], 0))
    }

    @Test fun test_a_client_that_does_not_say_the_numbers_is_told_what_it_was_told_before() {
        val c = Client(says = false)
        plays(c)
        restart()
        val d = sync(c)
        assertEqual(listOf(d["cmd"], d["uri"], d["load"], d["want"], d.dict("seek")["seq"], d["next_uri"]), listOf(0, "", 0, "STOPPED", 0, ""))
    }

    @Test fun test_another_person_has_another_queue() {
        val c = Client()
        plays(c, whose = "kim@example.com")
        restart()
        for (whose in listOf("lee@example.com", "")) {
            val copy = Client(c.client, c.tab, c.says)
            copy.uri = c.uri; copy.nextUri = c.nextUri; copy.state = c.state; copy.pos = c.pos; copy.cmd = c.cmd; copy.load = c.load; copy.seek = c.seek
            copy.volume = c.volume; copy.breaks = c.breaks
            assertEqual(sync(copy, whose = whose)["uri"], "", whose)
        }
        sync(c, whose = "kim@example.com")
        assertEqual(Pair(c.breaks, c.state), Pair(0, "PLAYING"))
    }

    // ── nobody expects music ──

    @Test fun test_the_hour_of_the_sleep_timer_passed_while_the_server_was_away() {
        for (state in listOf("PLAYING", "ENDED")) {
            subTest(state) {
                _forget()
                val c = Client()
                var pl = plays(c)
                pl.sleep.at = time.time() - 600
                pl.version += 1
                restart(away = 900)
                c.state = state
                sync(c)
                assertNotEqual(c.state, "PLAYING")
                if (state == "PLAYING") {
                    pl = this.pl(c)
                    pl._poll()
                    assertEqual(Pair(c.state, pl.state()["position"]), Pair("PAUSED_PLAYBACK", 70), "at its place")
                }
            }
        }
    }

    @Test fun test_the_hour_that_passed_is_known_until_the_music_goes_on() {
        val c = Client()
        var pl = plays(c)
        pl.sleep.at = time.time() - 600
        pl.version += 1
        restart(away = 900)
        this.pl(c).add(listOf(5))  // the queue is saved before the page is back
        restart()
        sync(c)
        assertEqual(c.state, "PAUSED_PLAYBACK")
        pl = this.pl(c)
        pl._poll()
        assertIsNone(pl.state()["sleep"], "no timer is shown")
        pl.resume()
        sync(c)
        pl._poll()
        sync(c)
        restart()  // and then it is over: once is enough
        c.breaks = 0
        sync(c)
        assertEqual(Pair(c.breaks, c.state), Pair(0, "PLAYING"))
    }

    @Test fun test_another_browser_of_the_same_name_starts_nothing_here() {
        val c = Client(); val o = Client(OTHER)
        val pl = plays(c, listOf(1, 2, 3))
        plays(o, listOf(1, 2, 3))
        pl._closeListen("stopped")
        restart(away = 5)
        os.utime(this.pl(c).queueFile!!, Pair(time.time() - 9 * 3600, time.time() - 9 * 3600))
        _forget()
        c.state = "ENDED"
        assertEqual(sync(c)["uri"], "")
    }

    @Test fun test_what_went_quiet_sounds_again_only_when_the_server_was_away_for_a_short_time() {
        for ((state, away, then) in listOf(
            Triple("TRANSITIONING", 60, "PLAYING"),
            Triple("TRANSITIONING", 9 * 3600, "PAUSED_PLAYBACK"),
            Triple("ENDED", 60, "PLAYING"),
            Triple("ENDED", 9 * 3600, "STOPPED"),
            Triple("PLAYING", 9 * 3600, "PLAYING"),
        )) {
            subTest("$state after $away s") {
                _forget()
                val c = Client()
                plays(c)
                restart(away = away)
                c.state = state
                sync(c)
                assertEqual(c.state, then)
            }
        }
    }

    /** A page says "ENDED" for hours: that alone starts nothing. */
    @Test fun test_the_end_of_the_music_stays_the_end() {
        for (repeat in listOf("off", "one", "all")) {
            for (tracks in listOf<List<Long>>(listOf(1, 2, 3), listOf(1, 2), listOf(1))) {
                subTest("asleep after the track, repeat $repeat, ${len(tracks)} tracks") {
                    _forget()
                    for (f in (root / "queues").glob("*.json")) {  // the one before had its own repeat
                        f.unlink()
                    }
                    val c = Client()
                    val pl = plays(c, tracks)
                    pl.repeat = repeat
                    pl.setSleep(after = "track")
                    c.pos = 199.0
                    sync(c)
                    pl._poll()
                    sync(c)
                    c.ends()
                    assertEqual(c.state, "ENDED")
                    sync(c)
                    pl._poll()
                    c.state = "ENDED"
                    restart(away = 60)
                    sync(c)
                    assertEqual(c.state, "STOPPED")
                }
            }
        }
    }

    /** In incognito nobody can tell whether the music had ended before: silent, and the queue as it was. */
    @Test fun test_a_track_that_is_over_and_of_which_nothing_is_written_down() {
        val c = Client()
        plays(c)
        database.conn().execute("DELETE FROM u.listens")
        restart(away = 5)
        c.state = "ENDED"
        assertEqual(sync(c)["uri"], "")
    }

    @Test fun test_a_track_added_after_the_end_waits_for_play() {
        val c = Client()
        val pl = plays(c, listOf(1, 2), 1, pos = 199.0)
        c.ends()
        sync(c)
        pl._poll()
        assertTrue(pl.ended)
        pl.add(listOf(4))
        restart(away = 60)
        c.state = "ENDED"
        assertEqual(sync(c)["uri"], "")
        assertTrue(this.pl(c).ended, "nothing is changed by a page that is not taken by its word")
    }

    @Test fun test_music_in_another_browser_says_nothing_about_this_one() {
        val c = Client(); val o = Client(OTHER)
        plays(c)
        plays(o, listOf(4, 5), 0)
        restart(away = 9 * 3600)
        val cDb = database.conn()
        cDb.execute("UPDATE u.listens SET ended_at = ? WHERE title = 'Song 4'", time.time())
        cDb.commit()
        c.state = "TRANSITIONING"
        sync(c)
        assertEqual(c.state, "PAUSED_PLAYBACK")
    }

    @Test fun test_either_the_listen_or_the_queue_says_when_the_server_was_there() {
        for ((listen, queue, then) in listOf(Triple(60, 9000, "PLAYING"), Triple(9000, 60, "PLAYING"), Triple(9000, 9000, "PAUSED_PLAYBACK"))) {
            subTest("$listen $queue") {
                _forget()
                val c = Client()
                plays(c)
                restart(away = listen)
                os.utime((root / "queues").glob("*.json").first(), Pair(time.time() - queue, time.time() - queue))
                c.state = "TRANSITIONING"
                sync(c)
                assertEqual(c.state, then)
            }
        }
    }

    @Test fun test_what_is_told_to_be_quiet_is_told_so_as_a_command() {
        val c = Client()
        plays(c)
        restart(away = 9 * 3600)
        c.state = "TRANSITIONING"; val had = c.cmd
        assertEqual(sync(c)["cmd"], had + 1)
    }

    // ── what stays behind ──

    @Test fun test_a_command_that_was_quicker_counts() {
        val c = Client()
        plays(c)
        restart()
        val pl = this.pl(c)
        var dev = browser.register(CLIENT, "Chrome on Mac")
        val saved = Pair(pl.index, pl.version); val counters = original(browser, "counters")

        fun meanwhile(report: Any?): Any? {  // after the first look, before the word is taken
            dev.cmd += 1
            return counters(report)
        }

        patch(browser, "counters", ::meanwhile) {
            assertFalse(pl.goesOn(dev, c.tab, c.report()))
        }
        assertEqual(Triple(pl.index, pl.version, dev.uri), Triple(saved.first, saved.second, ""))
        c.ends()  // and with another place than the saved one
        browser.forget(dev.udn)
        dev = browser.register(CLIENT, "Chrome on Mac")
        patch(browser, "counters", ::meanwhile) {
            assertFalse(pl.goesOn(dev, c.tab, c.report()))
        }
        assertEqual(Pair(pl.index, pl.version), saved)
    }

    @Test fun test_the_place_that_moved_is_saved_and_the_poll_looks_at_once() {
        val c = Client()
        plays(c)
        restart()
        c.ends()
        val pl = this.pl(c)
        pl._wake.clear()
        val before = pl.version; val told = pl._told
        sync(c)
        assertGreater(pl.version, before)
        assertGreater(pl._told, told, "a poll that asked before is out of date")
        assertTrue(pl._wake.isSet())
    }

    @Test fun test_the_end_that_was_is_over_when_a_page_plays_again() {
        val c = Client()
        var pl = plays(c)
        pl.ended = true; pl.userStopped = true
        restart()
        sync(c)
        pl = this.pl(c)
        assertEqual(Pair(pl.ended, pl.userStopped), Pair(false, false))
    }

    @Test fun test_an_old_player_with_a_new_device_tells_the_next_track_again() {
        val c = Client()
        plays(c)
        browser.forget(browser.udnOf(CLIENT))
        assertTrue(sync(c).str("next_uri").startsWith("/media/2.flac"))
    }

    @Test fun test_a_number_beyond_all_numbers() {
        val c = Client()
        plays(c)
        restart()
        c.pos = json.loads("1" + "0".repeat(400))
        sync(c)
        assertEqual(Pair(c.state, (renderers.get(browser.udnOf(CLIENT)) as browser.BrowserDevice).position), Pair("PLAYING", 0.0))
    }

    // ── both at once ──

    @Test fun test_a_sync_and_the_poll_at_the_same_time() {
        val c = Client()
        plays(c)
        for (_ in 0 until 30) {
            restart()
            val pl = this.pl(c); val stop = threading.Event()
            pl.restore()

            fun poll() {
                while (!stop.isSet()) {
                    pl.pollOnce()
                }
            }

            val threads = (0 until 2).map { _ -> threading.Thread(target = { poll() }, daemon = true) }
            for (t in threads) {
                t.start()
            }
            val told = threading.Thread(target = { sync(c) }, daemon = true)
            told.start()
            told.join(5)
            assertFalse(told.isAlive(), "each waits for the other")
            stop.set()
            for (t in threads) {
                t.join(5)
                assertFalse(t.isAlive())
            }
            pl.pollOnce()
            assertEqual(Triple(c.breaks, c.state, pl.state()["playing"]), Triple(0, "PLAYING", true))
        }
    }

    /** server/handler.py: a sync asks the player, choosing this browser does not. */
    @Test fun test_the_request_goes_the_same_way() {
        val c = Client()
        plays(c)
        restart()
        val h = handler.Handler()
        patcher(h, "_place", { client: String -> player.browserZone(browser.udnOf(client)) }).start(); patcher(h, "_playHere", { dictOf() }).start()
        patcher(h, "_person", { "" }).start(); patcher(h, "_outside", { false }).start()
        val body = dictOf("client" to CLIENT, "tab" to "tab-1", "name" to "x", "report" to c.report())
        patch(player.Player::class, "goesOn") { asked ->
            h._browser(true, body)
            asked.assertNotCalled()
        }
        _forget()
        assertEqual(h._browser(false, body)["uri"], c.uri)
    }

    /** Its player has its device with the answer to its first sync, not a moment later. */
    @Test fun test_play_works_right_after_the_first_word() {
        val h = handler.Handler()
        patcher(h, "_place", { client: String -> player.browserZone(browser.udnOf(client)) }).start(); patcher(h, "_playHere", { dictOf() }).start()
        patcher(h, "_person", { "" }).start(); patcher(h, "_outside", { false }).start()
        val body = dictOf("client" to CLIENT, "tab" to "tab-1", "name" to "x", "report" to dictOf("cmd" to 0, "uri" to "", "state" to "STOPPED"))

        fun isThere(): player.Player {
            assertEqual(h._browser(false, body)["uri"], "")
            return pl(Client())
        }

        isThere().playTracks(listOf(1, 2))  // never seen before
        assertIn("/media/1.", h._browser(false, body)["uri"])
        restart()
        isThere().resume()  // the server started again: its queue is there
        assertIn("/media/1.", h._browser(false, body)["uri"])
    }

    /** Its page was closed and its device forgotten, while its player is still here and thinks that it plays. */
    @Test fun test_a_browser_that_comes_back_goes_on_in_its_track() {
        plays(Client(), pos = 70.0)
        browser.forget(browser.udnOf(CLIENT))
        val c = Client()
        val to: Mock
        val d: Dict
        patch(player.Player::class, "_seekOncePlaying") { to_ ->
            to = to_
            sync(c)
            val pl = this.pl(c)
            pl.resume()
            d = sync(c)
        }
        assertEqual(Pair("/media/1." in d["uri"], d["want"]), Pair(true, "PLAYING"))
        to.assertCalledOnceWith(70.0)
    }

    // ── the server was there all the time, the client was not ──

    /** Nothing is heard of it for so long; the player has given it up when that was long enough. */
    fun away(c: Client, seconds: Double, bye: Boolean = false): browser.BrowserDevice {
        val dev = renderers.get(browser.udnOf(c.client)) as browser.BrowserDevice
        if (bye) {
            dev.bye(c.tab)
        } else {
            dev.seen -= seconds
        }
        dev.heard -= seconds
        val pl = this.pl(c)
        val played = pl.transport == "PLAYING"
        patch(builtins, "print") {
            pl.pollOnce()
            if (seconds >= player.GONE_SECONDS) {
                pl._silentSince = time.time() - seconds
                pl.pollOnce()
                assertEqual(pl._vanished, played)
            }
        }
        return dev
    }

    @Test fun test_opened_anew_it_stays_quiet_and_play_goes_on_from_there() {
        for ((seconds, bye) in listOf(Pair(300, false), Pair(3000, false), Pair(1800, true))) {
            subTest("seconds" to seconds, "bye" to bye) {
                val pl = plays(Client(), index = 1)
                away(Client(), float(seconds), bye)
                val c = Client(tab = "tab-2")
                var d = sync(c)
                assertEqual(Triple(d["want"], d["position"], d.str("uri").split(".")[0]), Triple("PAUSED_PLAYBACK", 70.0, "/media/2"))
                c.pos = d["position"]
                sync(c)
                pl.pollOnce()
                val s = pl.state()
                assertEqual(listOf(s["playing"], s["position"], s["track"]["title"], s["queue_length"]), listOf(false, 70, "Song 2", 3))
                pl.resume()
                d = sync(c)
                assertEqual(listOf(d["want"], c.state, c.pos, str(c.uri).split(".")[0]), listOf("PLAYING", "PLAYING", 70.0, "/media/2"))
                _forget()
            }
        }
    }

    @Test fun test_a_command_right_after_it_is_here_again_counts() {
        for ((command, title) in listOf<Pair<(player.Player) -> Dict, String>>(Pair({ pl -> pl.resume() }, "Song 2"), Pair({ pl -> pl.playTracks(listOf(4, 5), 0) }, "Song 4"))) {
            val pl = plays(Client(), index = 1)
            away(Client(), 300.0)
            val c = Client()
            assertEqual(sync(c)["want"], "PAUSED_PLAYBACK")
            command(pl)  // no poll in between
            assertEqual(sync(c)["want"], "PLAYING")
            pl.pollOnce()
            assertEqual(Pair(pl.state()["playing"], pl.state()["track"]["title"]), Pair(true, title))
            _forget()
        }
    }

    @Test fun test_loaded_again_at_once_or_silent_for_a_moment_it_goes_on() {
        for ((seconds, bye) in listOf(Pair(1, true), Pair(60, false), Pair(100, true))) {
            plays(Client())
            away(Client(), float(seconds), bye)
            assertEqual(sync(Client())["want"], "PLAYING", Pair(seconds, bye))
            _forget()
        }
    }

    @Test fun test_one_that_played_on_is_not_cut() {
        for ((state, seconds, following) in listOf(Triple("PLAYING", 300, false), Triple("PLAYING", 3000, true), Triple("TRANSITIONING", 300, true), Triple("TRANSITIONING", 300, false))) {
            subTest("state" to state, "seconds" to seconds, "following" to following) {
                val c = Client()
                val pl = plays(c)
                if (following) {
                    c.ends()
                }
                c.state = state; c.pos = 33.0
                away(c, float(seconds))
                val d = sync(c)
                assertEqual(Pair(d["want"], c.breaks), Pair("PLAYING", 0))
                c.state = "PLAYING"
                sync(c)
                pl.pollOnce()
                assertEqual(Pair(pl.state()["playing"], pl.state()["track"]["title"]), Pair(true, if (following) "Song 2" else "Song 1"))
                _forget()
            }
        }
    }

    @Test fun test_what_has_gone_quiet_stays_quiet() {
        for ((state, seconds) in listOf(Pair("PAUSED_PLAYBACK", 300), Pair("TRANSITIONING", 700), Pair("STOPPED", 300))) {
            val c = Client()
            plays(c)
            c.state = state; c.pos = if (state == "STOPPED") 0.0 else 95.0
            away(c, float(seconds))
            val d = sync(c)
            assertEqual(Pair(d["want"], d["position"]), Pair("PAUSED_PLAYBACK", if (state == "STOPPED") 70.0 else 95.0), state)
            _forget()
        }
    }

    @Test fun test_told_something_while_it_was_away_it_plays_on() {
        fun moved(c: Client, pl: player.Player) {
            c.state = "TRANSITIONING"
            pl.setVolume(30)
        }

        for ((name, before_, told_, at, uri) in listOf(
            listOf("the volume", 30, { _: Client, pl: player.Player -> pl.setVolume(30) }, 95.0, "/media/1"),
            listOf("the volume, and it waits for data", 30, ::moved, 95.0, "/media/1"),
            listOf("another place", 30, { _: Client, pl: player.Player -> pl.seek(20.0) }, 20.0, "/media/1"),
            listOf("another album", 125, { _: Client, pl: player.Player -> pl.playTracks(listOf(4, 5), 0) }, 0.0, "/media/4"),
        )) {
            val before = before_ as Int; val told = told_ as (Client, player.Player) -> Any?
            subTest(name as String) {
                val c = Client()
                val pl = plays(c)
                val dev = renderers.get(browser.udnOf(c.client)) as browser.BrowserDevice
                told(c, pl)
                c.pos = 95.0
                dev.seen -= before + 100
                dev.heard -= before + 100
                val d = sync(c)
                assertEqual(Triple(d["want"], c.state, str(c.uri).split(".")[0]), Triple("PLAYING", "PLAYING", uri))
                assertEqual(c.pos, at)
                _forget()
            }
        }
    }

    /** Paused and silent for 100 seconds, then Play, and it comes back half a minute later. */
    @Test fun test_a_play_it_was_given_while_silent_counts() {
        for ((command, title) in listOf<Pair<(player.Player) -> Dict, String>>(Pair({ pl -> pl.resume() }, "Song 1"), Pair({ pl -> pl.playTracks(listOf(4, 5), 0) }, "Song 4"))) {
            val c = Client()
            val pl = plays(c)
            pl.pause()
            sync(c)
            val dev = renderers.get(browser.udnOf(c.client)) as browser.BrowserDevice
            dev.seen -= 100
            dev.heard -= 100
            command(pl)
            dev.seen -= 30
            dev.heard -= 30
            assertEqual(sync(c)["want"], "PLAYING", title)
            sync(c)
            pl.pollOnce()
            assertEqual(Pair(pl.state()["playing"], pl.state()["track"]["title"]), Pair(true, title))
            _forget()
        }
    }

    @Test fun test_chosen_as_the_device_right_after_the_silence() {
        for ((state, want) in listOf(Pair("PLAYING", "PLAYING"), Pair("STOPPED", "PAUSED_PLAYBACK"))) {
            val c = Client()
            plays(c)
            val dev = away(c, 300.0)
            c.state = state
            c.uri = if (state == "PLAYING") c.uri else ""
            dev.sync(c.tab, dictOf(), claim = true)  // it sends no report with it
            assertEqual(sync(c)["want"], want)
            _forget()
        }
    }

    /** Not its own old music, which nobody asked for, and not silence. */
    @Test fun test_chosen_while_a_room_plays_the_music_comes_here() {
        for (bye in listOf(true, false)) {
            subTest("bye" to bye) { patchDict(streammagic._known, mapOf("uuid:room" to false)) {
                val pl = plays(Client())
                val dev = away(Client(), 300.0, bye)
                val room = Room(); val there = player.zone("uuid:room")
                renderers._lock.hold {
                    renderers._devices["uuid:room"] = room
                }
                there.device = room
                patch(player.Player::class, "_isOurHost", { _: Any?, _: Any? -> true }) { patch(player.Player::class, "_baseUrl", { s: player.Player -> if (browser.isBrowser(s.device)) "" else "http://127.0.0.1:8780" }) {
                    there.playTracks(listOf(4, 5), 0)
                    there.pollOnce()
                    val c = Client(tab = "tab-2")
                    dev.sync(c.tab, dictOf(), claim = true)
                    player.choose(c.client, there, dev.udn)
                    val d = sync(c)
                    assertEqual(Triple(d["want"], d.str("uri").split(".")[0], room.transport), Triple("PLAYING", "/media/4", "STOPPED"))
                    assertEqual(pl.queue.map { e -> e.track }, listOf(4, 5))
                } }
                renderers._lock.hold {
                    renderers._devices.pop("uuid:room")
                }
                _forget()
            } }
        }
    }

    @Test fun test_a_goodbye_is_over_with_the_next_report() {
        val c = Client()
        plays(c)
        (renderers.get(browser.udnOf(c.client)) as browser.BrowserDevice).bye(c.tab)
        assertEqual(sync(c)["want"], "PLAYING")
        c.state = "TRANSITIONING"
        away(c, 300.0)
        assertEqual(Pair(sync(c)["want"], c.breaks), Pair("PLAYING", 0))
    }

    /** A client that went on somewhere else and comes back with its music, and a page that the browser kept and shows again. */
    @Test fun test_after_a_goodbye_only_what_sounds_goes_on() {
        for ((state, want) in listOf(Pair("PLAYING", "PLAYING"), Pair("TRANSITIONING", "PAUSED_PLAYBACK"), Pair("ENDED", "PAUSED_PLAYBACK"))) {
            val c = Client()
            plays(c)
            away(c, 300.0, bye = true)
            c.state = state
            assertEqual(Pair(sync(c)["want"], c.breaks), Pair(want, 0), state)
            _forget()
        }
    }

    @Test fun test_its_track_was_over_before_it_heard_of_a_command() {
        for ((volume, want) in listOf(Pair(null, "STOPPED"), Pair(30, "PAUSED_PLAYBACK"))) {
            val c = Client()
            val pl = plays(c)
            if (volume != null) {
                pl.setVolume(volume)
            }
            c.nextUri = ""
            c.ends()
            away(c, 300.0)
            assertEqual(sync(c)["want"], want)
            _forget()
        }
    }

    @Test fun test_a_report_about_no_track_of_its_own_is_not_playing_on() {
        for ((state, uri) in listOf(Pair("PLAYING", ""), Pair("TRANSITIONING", "/media/9.flac?e=x"))) {
            val c = Client()
            plays(c)
            c.state = state; c.uri = uri
            away(c, 300.0)
            assertEqual(sync(c)["want"], "PAUSED_PLAYBACK", state)
            _forget()
        }
    }

    /** What the page reports before it has heard of it does not count. */
    @Test fun test_the_pause_is_a_command_of_its_own() {
        val c = Client()
        plays(c)
        c.state = "PAUSED_PLAYBACK"
        val dev = away(c, 300.0)
        val cmd = dev.cmd; val late = dictOf(*c.report().pairs, "state" to "PLAYING")
        assertEqual(dev.sync(c.tab, c.report())["cmd"], cmd + 1)
        assertEqual(Pair(dev.sync(c.tab, late)["want"], dev.transport), Pair("PAUSED_PLAYBACK", "PAUSED_PLAYBACK"))
    }

    @Test fun test_play_was_pressed_there_while_the_server_was_away() {
        val c = Client()
        val pl = plays(c)
        pl.pause()
        sync(c)
        c.state = "PLAYING"
        val dev = away(c, 300.0)
        val cmd = dev.cmd
        val d = dev.sync(c.tab, c.report())
        assertEqual(Pair(d["want"], d["cmd"]), Pair("PAUSED_PLAYBACK", cmd), "as before: its own command follows")
        assertEqual(dev.transport, "PLAYING")
    }
}
