/** What is decided between the devices of the house (server/player.py): which one a page is on, whose queue goes where, what a page that plays by itself
 * says, and a group of speakers that parts. Each decision from both sides; those of one device alone are in test_player_decisions.py. */
package test_player_decisions_house

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.upnp.*
import server.upnp.device.UpnpError
import test_podcast_play.LENGTH
import test_zones.MAC
import test_zones.PHONE
import testing.*

val STREAM = "http://10.0.0.99/stream"


// Of a class that is built on here its devices and its helpers are used, not its tests: `OwnTests`.


/** A page that plays by itself, in pretend time. */
@RunWith(OwnTests::class)
class PagesTest : test_late_data.SilentClientTest() {

    @Test fun test_a_song_that_a_page_cannot_play_is_passed_over_by_the_page() {
        val told = dev.cmd
        for (_ in 0 until 3) {
            second(0, "STOPPED", passed = player.NOT_PLAYED_SECONDS)
        }
        assertEqual(Triple(pl.index, dev.cmd, pl.state()["error"]), Triple(0, told, ""))
    }

    @Test fun test_how_loud_a_page_is() {
        for ((volume, db) in listOf(Pair(0, -120.0), Pair(50, -6.02), Pair(100, 0.0))) {
            pl.setVolume(volume)
            second(1)
            assertEqual(Pair(pl.volume, round(pl.volumeDb!!, 2)), Pair(volume, db))
        }
    }

    @Test fun test_back_near_the_start_after_a_silence() {
        for ((repeat, heard) in listOf(Pair("off", 180), Pair("one", 211))) {
            subTest("repeat" to repeat) {
                database.conn().execute("DELETE FROM u.listens /* every profile */")
                pl.playTracks(listOf(1, 2))
                pl.setRepeat(repeat)
                for (s in 0 until 181) {
                    second(s)
                }
                for (_ in 0 until 30) {
                    second()
                }
                second(11)
                assertAlmostEqual(this.heard()["listened"] as Number, heard, delta = 2, msg = "somebody moved it back, or it is the same song again")
            }
        }
    }
}


/** How far somebody got in an episode, by the word of a page. */
@RunWith(OwnTests::class)
class PagesWithEpisodesTest : test_podcast_play.EpisodeTest() {

    fun aPage(vararg tracks: Number): Pair<browser.BrowserDevice, player.Player> {
        val dev = browser.BrowserDevice("abcdefgh12345678", "Browser")
        val pl = player.Player(poll = false, udn = dev.udn)
        pl.device = dev; pl.queue = player._entries(tracks.map { long(it) }).toMutableList()
        return Pair(dev, pl)
    }

    @Test fun test_a_page_that_goes_on_says_so_now() {
        val (dev, pl) = aPage(number)
        pl.index = 0
        put(900)
        val report = dictOf("uri" to pl._item(0).first, "state" to "PLAYING", "position" to 1300, "duration" to LENGTH, "cmd" to 4, "load" to 2, "seek" to 0)
        assertTrue(pl.goesOn(dev, "tab", report))
        pl._poll()  // before it said anything else
        assertEqual(place(), Pair(1300, 0))
    }

    /** It is played then, for whoever it was: when that is known, and may be kept. */
    @Test fun test_an_episode_that_was_over_while_the_server_was_away() {
        for ((what, length, ear, private, place) in listOf(
            listOf("heard to its end", LENGTH, "", false, Pair(0, 1)),
            listOf("nobody knows how long it is", 0, "", false, Pair(900, 0)),
            listOf("by somebody who does not follow it", LENGTH, "bo", false, Pair(900, 0)),
            listOf("in private", LENGTH, "", true, Pair(900, 0)),
        )) {
            subTest(what as String) {
                database.lock().hold {
                    database.conn().execute("UPDATE u.podcast_episodes SET duration = ?", length)
                    database.conn().commit()
                }
                profiles.keep("incognito", private, "main")
                addCleanup { profiles.keep("incognito", false, "main") }
                put(900)
                val (dev, pl) = aPage(number, 1)
                pl.index = 0; pl._keptAt = time.time() - 20; pl.queue[0].ear = ear as String
                val uri = pl._item(0).first
                val report = dictOf("uri" to uri, "state" to "ENDED", "position" to LENGTH, "duration" to LENGTH, "cmd" to 4, "load" to 2, "seek" to 0)
                patch(podcasts, "heardAt", { _: Any?, _: Any? -> time.time() - 20 }) {
                    assertTrue(pl.goesOn(dev, "tab", report))
                }
                assertEqual(Triple(pl.index, "/media/1." in dev.uri, this.place()), Triple(1, true, place))
            }
        }
    }

    @Test fun test_whether_an_episode_is_heard_openly() {
        val pl = this.pl
        addCleanup { profiles.keep("incognito", false, "main") }
        patch(player, "_zones", sharedMap(dev.udn to pl)) {
            pl.playTracks(listOf(number, 1))
            poll("PLAYING", 10)
            assertTrue(player.heardOpenly(long(number)))
            assertFalse(player.heardOpenly(long(number + 1)), "another one")
            patch(player, "_zones", sharedMap<String, player.Player>()) { patch(player, "player", pl) {
                assertTrue(player.heardOpenly(long(number)), "on the player of requests that name no device")
            } }
            val entry = pl.queue[0]
            for ((what, on, off) in listOf<Triple<String, () -> Any?, () -> Any?>>(
                Triple("somebody who does not follow it", { entry.ear = "bo" }, { entry.ear = "" }),
                Triple("it began in private", { pl._quietEntry = entry.entry }, { pl._quietEntry = null }),
                Triple("in private", { profiles.keep("incognito", true, "main") }, { profiles.keep("incognito", false, "main") }),
                Triple("away from home", { pl.outside = true }, { pl.outside = false }),
                Triple("paused", { pl.transport = "PAUSED_PLAYBACK" }, { pl.transport = "PLAYING" }),
            )) {
                on()
                assertFalse(player.heardOpenly(long(number)), what)
                off()
                assertTrue(player.heardOpenly(long(number)))
            }
        }
    }
}


/** What a page says that plays as the server starts. */
@RunWith(OwnTests::class)
class AfterAStartTest : test_goes_on.GoesOnTest() {

    @Test fun test_a_page_that_has_stopped_is_told_that_nothing_plays() {
        val c = test_goes_on.Client()
        plays(c)
        restart()
        c.state = "STOPPED"
        val d = sync(c)
        assertEqual(Triple(d["uri"], pl(c).index, len(pl(c).queue)), Triple("", 0, 3))
    }

    @Test fun test_a_place_that_was_not_kept_is_where_the_page_is() {
        val c = test_goes_on.Client()
        val pl = plays(c, index = 1)
        restart()
        val kept = json.loads(pl.queueFile!!.readText())
        pl.queueFile!!.writeText(json.dumps(dictOf(*kept.pairs, "index" to "x")))
        os.utime(pl.queueFile!!, (time.time() - 9 * 3600).let { at -> Pair(at, at) })  // the song began then; it was heard until a moment ago
        assertEqual(this.pl(c).index, -1)
        c.state = "TRANSITIONING"
        sync(c)
        assertEqual(Triple(this.pl(c).index, c.state, (c.uri as String).split("?")[0]), Triple(1, "PLAYING", "/media/2.flac"))
    }

    @Test fun test_a_song_that_was_over_and_has_left_the_library() {
        val c = test_goes_on.Client()
        plays(c)
        restart()
        val pl = this.pl(c)
        database.conn().execute("DELETE FROM tracks WHERE id = 1")
        c.state = "ENDED"
        assertEqual(Pair(sync(c)["uri"], pl.index), Pair("", 0), "Play goes on with the next one")
    }
}


/** Two or three rooms, a Mac and a phone. */
@RunWith(OwnTests::class)
class HouseTest : test_zones.ZonesTest() {

    fun plays(udn: String, vararg tracks: Int): player.Player {
        val pl = player.zone(udn)
        pl.device = renderers.get(udn)
        pl.playTracks(tracks.map { long(it) }, 0)
        pl.pollOnce()
        return pl
    }

    /** This browser plays for itself. */
    fun own(client: String, vararg tracks: Int): player.Player {
        val pl = player.zone(browser.udnOf(client))
        player.choose(client, pl, pl.udn!!)
        if (tracks.isNotEmpty()) {
            pl.playTracks(tracks.map { long(it) }, 0)
        }
        return pl
    }

    fun queues(vararg players: player.Player): List<List<Long>> {
        return players.map { pl -> pl.queue.map { e -> e.track } }
    }

    // ── which device a page is on ──

    @Test fun test_one_queue_for_all_is_on_the_room_of_who_said_so() {
        val kitchen = _room("uuid:kitchen", "Kitchen")
        renderers.saveSettings("renderer_udn" to evo.udn)
        player.setQueueMode("shared", browser.udnOf(MAC))
        assertEqual(Pair(player.queueMode(), player.defaultUdn(PHONE)), Pair("shared", evo.udn), "a browser is nobody else's device")
        player.setQueueMode("device", kitchen.udn)
        assertEqual(Pair(player.queueMode(), player.defaultUdn(PHONE)), Pair("device", evo.udn))
        player.setQueueMode("shared", kitchen.udn)
        assertEqual(Pair(player.queueMode(), player.defaultUdn(PHONE)), Pair("shared", kitchen.udn))
    }

    @Test fun test_a_device_that_is_off_is_known_by_its_queue() {
        renderers.saveSettings("renderer_udn" to evo.udn)
        assertEqual(player.zoneFor(PHONE, "uuid:never-seen").zoneUdn(), evo.udn)
        var pl = player.Player(queueFile = player._queueFile("uuid:shed"), poll = false, udn = "uuid:shed")
        pl.add(listOf(1, 2))
        pl._saveQueue()
        pl = player.zoneFor(PHONE, "uuid:shed")
        assertEqual(Pair(pl.zoneUdn(), queues(pl)), Pair("uuid:shed", listOf(listOf(1, 2))))
    }

    @Test fun test_a_browser_from_outside_gets_its_own_player() {
        val pl = player.zoneFor(MAC, browser.udnOf(MAC), outside = true)
        assertEqual(Pair(pl.zoneUdn(), pl.outside), Pair(browser.udnOf(MAC), true))
    }

    @Test fun test_the_player_of_requests_that_name_no_device() {
        val alone = player.Player(poll = false, udn = evo.udn)
        alone.device = evo
        alone.playTracks(listOf(3), 0)
        assertEqual(Triple(player.anythingPlays(), player.inUse(), player.queuedIds()), Triple(false, false, setOf<Long>()))
        val other = own(MAC)
        patch(player, "player", alone) { patch(podcasts, "turnOn") { patch(alone, "noEpisodes") { off ->
            assertEqual(Triple(player.anythingPlays(), player.inUse(), player.queuedIds()), Triple(true, true, mutableSetOf(3)))
            assertIs(player.get(MAC), alone)
            assertIs(player.zoneFor(MAC, ""), alone)
            assertIs(player.zoneFor(MAC, other.udn!!), other, "this one is named")
            alone.beginTurns()
            assertEqual(player.inTurns(), listOf(alone))
            val versions = Pair(alone.version, other.version)
            player.namesChanged()
            assertEqual(Pair(alone.version, other.version), Pair(versions.first + 1, versions.second + 1))
            player.switchPodcasts(false)
            off.assertCalledOnceWith()
        } } }
        val version = other.version
        player.namesChanged()
        assertEqual(other.version, version + 1)
    }

    @Test fun test_what_keeps_the_server_from_a_new_version() {
        val evo = player.zone(this.evo.udn)
        for ((name, plays, used) in listOf(Triple("testing", false, true), Triple("calibrating", true, true), Triple("outside", false, false))) {
            patch(evo, name, true) {
                assertEqual(Pair(player.anythingPlays(), player.inUse()), Pair(plays, used), name)
            }
        }
    }

    @Test fun test_a_player_that_is_busy_as_the_server_stops_is_not_waited_for() {
        val busy = plays(evo.udn, 1); val free = player.zone(_room("uuid:kitchen", "Kitchen").udn)
        free.add(listOf(2))
        val held = threading.Event(); val done = threading.Event()

        fun hold() {
            busy.lock.hold {
                held.set()
                done.wait(5)
            }
        }

        val t = threading.Thread(target = { hold() })
        t.start()
        held.wait(5)
        patch(player, "GLANCE_SECONDS", 0.01) {
            player.keepPlaces()
        }
        done.set()
        t.join()
        assertEqual(Pair(busy.queueFile!!.exists(), free.queueFile!!.exists()), Pair(false, true))
    }

    @Test fun test_the_queue_from_before_there_were_rooms() {
        val old = config.DATA_DIR / "queue.json"
        old.writeText("old")
        player._migrateQueueFile()
        assertTrue(old.exists(), "no device was ever chosen: it is nobody's")
        renderers.saveSettings("renderer_udn" to evo.udn)
        val there = player._queueFile(evo.udn)
        there.parent.mkdir()
        there.writeText("newer")
        player._migrateQueueFile()
        assertEqual(Pair(old.exists(), there.readText()), Pair(true, "newer"), "it has one of its own since")
        there.unlink()
        player._migrateQueueFile()
        assertEqual(Pair(old.exists(), there.readText()), Pair(false, "old"))
    }

    // ── on, and asleep ──

    @Test fun test_a_device_is_woken_by_its_player_if_it_has_one() {
        streammagic._known[evo.udn] = true
        val off = dictOf("standby" to false, "volume_db" to null, "volume_percent" to null)
        patch(streammagic, "setPower") { power -> patch(streammagic, "zone", returnValue = off) { patch(
                streammagic, "nowPlaying", returnValue = null) {
            player.setPower(evo.udn, false)
            val pl = player.zone(evo.udn)
            player.setPower(evo.udn, false)
            assertEqual(power.calls, listOf(call(evo, false), call(evo, false)), "nothing plays there")
            pl.device = evo
            pl.playTracks(listOf(1), 0)
            pl.pollOnce()
            pl.testing = true
            assertRaisesRegex<UpnpError>("a device test is running") {
                player.setPower(evo.udn, false)
            }
            assertEqual(Pair(power.callCount, evo.transport), Pair(2, "PLAYING"))
            pl.testing = false
            player.setPower(evo.udn, false)
            assertEqual(Pair(power.callCount, evo.calls.count { it == "Pause" }), Pair(3, 1), "its music pauses first")
        } } }
    }

    @Test fun test_which_devices_are_on() {
        val rooms = listOf("followed", "asleep", "silent", "no standby", "alone", "alone asleep", "says nothing").associate { name -> name to _room("uuid:$name", name) }.toMutableMap()
        for (name in listOf("followed", "asleep", "silent", "no standby")) {
            val pl = player.zone("uuid:$name")
            pl.device = rooms[name]; pl.connected = name != "silent"; pl.standby = name == "asleep"
        }
        player.zone("uuid:alone")  // a page looked at it, and it was never found
        for (name in listOf("followed", "asleep")) {
            streammagic._known["uuid:$name"] = true
        }
        val asked = sharedList<String>()

        fun isOn(dev: Any?): Any? {
            val name = (dev as server.upnp.device.Device).name
            asked.add(name)
            return dictOf("silent" to true, "alone" to true, "alone asleep" to false)[name]
        }

        val said = patch(streammagic, "isOn", ::isOn) {
            player.powers(rooms.values + listOf(mac))
        }
        assertEqual(asked.sorted(), listOf("alone", "alone asleep", "says nothing", "silent"), "those that no player follows, or not now")
        assertEqual(
            said,
            dictOf("uuid:followed" to "on", "uuid:asleep" to "standby", "uuid:silent" to "on", "uuid:no standby" to "", "uuid:alone" to "on",
             "uuid:alone asleep" to "standby", "uuid:says nothing" to "", mac.udn to ""),
        )
    }

    // ── a device is chosen ──

    @Test fun test_nobody_goes_to_or_from_a_device_that_is_tested() {
        val kitchen = _room("uuid:kitchen", "Kitchen")
        player.setQueueMode("shared", evo.udn)
        val house = plays(evo.udn, 1, 2); val mac = own(MAC, 3)
        for ((tested, chosen) in listOf(Pair(house, kitchen.udn), Pair(mac, kitchen.udn), Pair(player.zone(kitchen.udn), kitchen.udn))) {
            patch(tested, "testing", true) { assertRaisesRegex<UpnpError>("a device test is running") {
                player.choose(MAC, mac, chosen)
            } }
        }
        assertEqual(queues(house, mac, player.zone(kitchen.udn)), listOf(listOf(1, 2), listOf(3), listOf<Any?>()))
        patch(house, "testing", true) {
            player.choose(MAC, mac, mac.udn!!)  // their own browser is nothing to that test
        }
    }

    @Test fun test_a_silent_browser_brings_nothing_to_the_room_of_all() {
        val kitchen = _room("uuid:kitchen", "Kitchen")
        player.setQueueMode("shared", evo.udn)
        val house = player.zone(evo.udn)
        house.device = evo
        house.pollOnce()
        house.add(listOf(1, 2))
        val mac = own(MAC)
        mac.add(listOf(3))
        player.choose(MAC, mac, kitchen.udn)
        assertEqual(queues(house, player.zone(kitchen.udn), mac), listOf(listOf<Any?>(), listOf(1, 2), listOf(3)), "the queue of all goes there, and theirs stays")
    }

    @Test fun test_the_music_goes_to_a_browser_whose_page_is_silent() {
        val evo = plays(this.evo.udn, 1, 2); val mac = player.zone(browser.udnOf(MAC))
        this.mac.seen = 0.0
        val s = player.choose(MAC, evo, mac.udn!!)
        assertEqual(Pair(queues(evo, mac), this.evo.transport), Pair(listOf(listOf<Any?>(), listOf(1, 2)), "STOPPED"))
        assertIn("is not answering", s["error"])
        val shed = _room("uuid:shed", "Shed")
        this.mac.sync("tab", dictOf(), claim = true)
        mac.resume()
        patch(shed, "call", sideEffect = UpnpError("no answer")) { assertRaisesRegex<UpnpError>("the music stays where it is") {
            player.choose(MAC, mac, shed.udn)
        } }
        assertEqual(queues(mac), listOf(listOf(1, 2)), "a room that does not answer gets nothing")
    }

    @Test fun test_a_quiet_queue_that_comes_to_a_room_with_something_paused() {
        for ((radio, loads) in listOf(Pair(true, false), Pair(false, true))) {
            subTest("radio" to radio) {
                val room = _room("uuid:room$radio", "Room")
                val dst = plays(room.udn, 3)
                if (radio) {
                    room.uri = STREAM
                }
                room.transport = "PAUSED_PLAYBACK"
                dst.pollOnce()
                assertEqual(dst.external, radio)
                val evo = plays(this.evo.udn, 1, 2)
                this.evo.transport = "STOPPED"
                evo.pollOnce()
                room.calls.clear()
                player.transfer(evo, dst, everything = true)
                assertEqual(Pair(queues(dst), "SetAVTransportURI" in room.calls), Pair(listOf(listOf(1, 2)), loads), "a radio stays as it is")
            }
        }
    }

    /** Two parties at once cannot be; a queue that arrives with its own is taken as it is. */
    @Test fun test_the_turns_that_come_along_count() {
        val evo = player.zone(this.evo.udn); val kitchen = player.zone(_room("uuid:kitchen", "Kitchen").udn)
        for ((pl, guest, song) in listOf(Triple(evo, 1, 1), Triple(kitchen, 2, 2))) {
            pl.beginTurns(of = pl)
            pl.joins(guest)
            pl.guestAdds(long(song), guest, profiles.MAIN, 5)
        }
        var moved = evo.lock.hold {
            evo._handOver()
        }
        kitchen._takeOver(moved)
        assertEqual(Triple(queues(kitchen), kitchen.turns, kitchen.turnsOf), Triple(listOf(listOf(1)), listOf(0, 1), evo))
        evo.beginTurns(of = evo)
        evo.joins(1)
        evo.guestAdds(1, 1, profiles.MAIN, 5)
        kitchen.lock.hold {
            kitchen.endTurns()
            moved = kitchen._handOver()
        }
        evo._takeOver(moved)
        assertEqual(Triple(queues(evo), evo.turns, evo.turnsOf), Triple(listOf(listOf(1, 1)), listOf(0, 1), evo), "the songs of those who are here stay")
    }

    // ── played on the device itself, in a house with one queue ──

    fun byHand(evo: player.Player, had: Int = 0) {
        patch(player, "BY_HAND", 0.0) {
            _remote(evo, this.had[had], 43)
        }
    }

    @Test fun test_who_cannot_take_the_queue_of_all_by_its_own_remote() {
        for (what in listOf(
            "the room is tested",
            "the room is measured",
            "the chosen one is tested",
            "the chosen one is measured",
            "the chosen one is somebody's own",
        )) {
            subTest(what) {
                val (evo, kitchen) = _givenAway()
                val (pl, name, value) = mapOf<String, Triple<player.Player, String, Any>>(
                    "the room is tested" to Triple(evo, "testing", true),
                    "the room is measured" to Triple(evo, "calibrating", true),
                    "the chosen one is tested" to Triple(kitchen, "testing", true),
                    "the chosen one is measured" to Triple(kitchen, "calibrating", true),
                    "the chosen one is somebody's own" to Triple(kitchen, "whose", "sam"),
                ).getValue(what)
                patch(pl, name, value) {
                    byHand(evo)
                    assertEqual(queues(evo, kitchen), listOf(listOf<Any?>(), listOf(1, 2, 3)))
                }
                byHand(evo)
                assertEqual(queues(evo, kitchen), listOf(listOf(1, 2, 3), listOf<Any?>()))
            }
        }
    }

    @Test fun test_nor_a_browser_nor_the_chosen_one_itself_nor_from_nobody() {
        val (evo, kitchen) = _givenAway()
        val mac = own(MAC)
        val uri = had[0]
        patch(player, "BY_HAND", 0.0) {
            for (pl in listOf(mac, kitchen)) {
                pl._wentQuiet = true; val version = kitchen.version
                assertFalse(player._playedByHand(pl, uri, 5.0))
                assertEqual(Pair(queues(mac, kitchen), kitchen.version), Pair(listOf(listOf<Any?>(), listOf(1, 2, 3)), version))
            }
            renderers.saveSettings("renderer_udn" to "uuid:never-used")
            assertFalse(player._playedByHand(evo, uri, 5.0))
        }
        assertEqual(queues(evo, kitchen), listOf(listOf<Any?>(), listOf(1, 2, 3)))
        assertNotIn("uuid:never-used", player._zones)
    }

    /** Just after a start it may play. A browser is asked nothing, and later nobody is waited for. */
    @Test fun test_a_chosen_one_that_was_not_looked_at_yet() {
        for ((began, moves) in listOf(Pair(1.0, false), Pair(player.START_TAKES + 1, true))) {
            subTest("began" to began) {
                val (evo, kitchen) = _givenAway()
                kitchen.looked = false
                patch(player, "_began", time.monotonic() - began) {
                    byHand(evo)
                }
                assertEqual(queues(evo, kitchen), if (moves) listOf(listOf(1, 2, 3), listOf<Any?>()) else listOf(listOf<Any?>(), listOf(1, 2, 3)))
            }
        }
        val (evo, _) = _givenAway()
        val mac = player.zone(this.mac.udn)
        mac.queue = player.zone(this.kitchen.udn).queue; mac.index = 0; mac.looked = false
        patch(player, "defaultUdn", { _: Any? -> mac.udn }) { patch(player, "_began", time.monotonic()) {
            byHand(evo)
        } }
        assertEqual(queues(evo, mac), listOf(listOf(1, 2, 3), listOf<Any?>()))
    }

    @Test fun test_a_chosen_one_that_is_being_told_something() {
        val (evo, kitchen) = _givenAway()
        val held = threading.Event(); val done = threading.Event()

        fun hold() {
            kitchen.lock.hold {
                held.set()
                done.wait(5)
            }
        }

        val t = threading.Thread(target = { hold() })
        t.start()
        held.wait(5)
        patch(player, "GLANCE_SECONDS", 0.01) {
            byHand(evo)
        }
        assertEqual(queues(evo, kitchen), listOf(listOf<Any?>(), listOf(1, 2, 3)), "perhaps to play")
        done.set()
        t.join()
        byHand(evo)
        assertEqual(queues(evo, kitchen), listOf(listOf(1, 2, 3), listOf<Any?>()))
    }

    @Test fun test_whether_the_one_it_leaves_is_told_to_stop() {
        class Case(val what: String, val connected: Boolean, val standby: Boolean, val pressed: Boolean, val stops: Boolean)
        for (c in listOf(
            Case("paused there", true, false, false, true),
            Case("it does not answer", false, false, false, false),
            Case("it sleeps", true, true, false, false),
            Case("something was pressed for it meanwhile", true, false, true, false),
        )) {
            subTest(c.what) {
                val (evo, kitchen) = _givenAway()
                kitchen.transport = "PAUSED_PLAYBACK"; kitchen.connected = c.connected; kitchen.standby = c.standby
                this.kitchen.calls.clear()
                val here = original(evo, "_playsAlready")

                fun arrives(moved: Any?, duration: Any?, position: Any?) {
                    here(moved, duration, position)
                    if (c.pressed) {
                        kitchen._newCommand()
                    }
                }

                patch(evo, "_playsAlready", ::arrives) {
                    byHand(evo)
                }
                assertEqual(Pair(queues(evo, kitchen), "Stop" in this.kitchen.calls), Pair(listOf(listOf(1, 2, 3), listOf<Any?>()), c.stops))
            }
        }
    }

    @Test fun test_it_comes_with_a_song_that_has_left_the_library_and_a_disk_that_gives_no_reason() {
        val (evo, kitchen) = _givenAway()
        val real = original(player, "_track")
        val said = io.StringIO()
        patch(player, "_track", { n: Any?, plays: Any? -> if (eq(n, 1)) null else real(n, plays) }) { patch(
            renderers, "saveSettings", sideEffect = OSError("odd")) { redirectStdout(said) { patch(player, "BY_HAND", 0.0) {
            _remote(evo, had[0], 43, polls = 2)
            assertEqual(Triple(queues(evo, kitchen), evo.duration, evo.position), Triple(listOf(listOf(1, 2, 3), listOf<Any?>()), 0, 43))
        } } } }
        assertIn("could not be saved: odd", said.getvalue())
    }
}


/** A group of speakers that parts while its music plays. The queue goes only where that very music is. */
@RunWith(OwnTests::class)
class SpeakersTest : test_sonos.SonosTest() {

    /** One, Kitchen and Office played together, and One left: the music goes on in the kitchen. */
    fun parted(): player.Player {
        val pl = playOn("A")
        home.handOver("RINCON_A1400", "RINCON_B1400")
        return pl
    }

    @Test fun test_who_it_does_not_go_to() {
        val kitchen = "uuid:RINCON_B1400"

        fun neverFound(pl: player.Player) {
            val get = original(renderers, "get")
            val p = patcher(renderers, "get", { udn: Any? -> if (udn == kitchen) null else get(udn) })
            p.start()
            addCleanup { p.stop() }
        }

        for ((what, change) in listOf<Pair<String, ((player.Player) -> Any?)?>>(
            Pair("the kitchen is paused", { pl -> speaker("B").transport = "PAUSED_PLAYBACK" }),
            Pair("the kitchen has a radio on", { pl -> speaker("B").uri = STREAM }),
            Pair("another server plays there, by the same numbers", { pl -> speaker("B").uri = pl._item(0).first.replace("127.0.0.1", "10.0.0.9") }),
            Pair("a song of ours that is not in this queue", { pl -> speaker("B").uri = pl._item(0).first.replace("/media/1.", "/media/9.") + "9" }),
            Pair("it is some time ago", { pl -> pl._group = Pair(pl._group!!.first, time.time() - player.HANDOVER_SECONDS - 1) }),
            Pair("the kitchen was never found", ::neverFound),
            Pair("nothing of all that", null),
        )) {
            subTest(what) {
                doCleanups()
                setUp()
                house()
                val pl = parted()
                if (change != null) {
                    change(pl)
                }
                pl.pollOnce()
                val there = player.existingZone(kitchen)
                assertEqual(Triple(len(pl.queue), if (there != null) len(there.queue) else 0, pl.error), if (change != null) Triple(3, 0, "") else Triple(0, 3, ""))
            }
        }
    }

    @Test fun test_a_speaker_that_left_its_group_for_another_one_which_plays_something_else() {
        house()
        val pl = playOn("A")
        for (letter in listOf("B", "C")) {
            speaker(letter).leader = "RINCON_${letter}1400"
        }
        speaker("A").leader = "RINCON_D1400"
        speaker("D").transport = "PLAYING"; speaker("D").uri = STREAM
        pl.pollOnce()
        assertEqual(Triple(len(pl.queue), pl.transport, pl.external), Triple(3, "STOPPED", false), "its queue waits until it plays for itself")
    }

    @Test fun test_the_device_chosen_last_stays_when_it_is_another_one() {
        for ((chosen, then) in listOf(Pair("D", "D"), Pair("A", "B"))) {
            subTest("chosen" to chosen) {
                doCleanups()
                setUp()
                house()
                val pl = parted()
                renderers.saveSettings("renderer_udn" to "uuid:RINCON_${chosen}1400")
                pl.pollOnce()
                assertEqual(len(player.zone("uuid:RINCON_B1400").queue), 3)
                assertEqual(renderers.loadSettings()["renderer_udn"], "uuid:RINCON_${then}1400")
            }
        }
    }
}
