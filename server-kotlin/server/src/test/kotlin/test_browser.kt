/** Playing in a web browser: the browser is a renderer driven by its page's syncs. Commands reach the page, its
 * reports move the player (gapless included), reports from before a command are ignored, only one tab plays, a closed
 * page is "not connected", files go out as they are, and listens are recorded. */
package test_browser

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.RC
import server.upnp.device.UpnpError
import testing.*

val CLIENT = "client-0123456789"


/** A browser page: applies what the server wants, reports what it plays. */
class Page(tab: String = "tab-1") {
    var tab = tab; var cmd = 0; var uri = ""; var nextUri = ""; var state = "STOPPED"; var pos = 0.0; var seekSeq = 0
    var active: Any? = null

    fun sync(claim: Boolean = false, state: String? = null, pos: Double? = null, dur: Int = 200): Dict {
        if (!state.isNullOrEmpty()) {
            this.state = state
        }
        if (pos != null) {
            this.pos = pos
        }
        val report = dictOf("cmd" to cmd, "uri" to uri, "state" to this.state, "position" to this.pos, "duration" to dur, "volume" to 80)
        val d = browser.register(CLIENT, "Chrome on macOS").sync(tab, report, claim = claim)
        active = d["active"]
        if (truthy(d["active"])) {
            cmd = int(d["cmd"]); uri = d["uri"] as String; nextUri = d["next_uri"] as String
            this.state = if (uri.isNotEmpty()) mapOf("PLAYING" to "PLAYING", "PAUSED_PLAYBACK" to "PAUSED_PLAYBACK")[d["want"]] ?: "STOPPED" else "STOPPED"
            if (d["seek"]["seq"] > seekSeq) {
                seekSeq = int(d["seek"]["seq"]); this.pos = float(d["seek"]["to"])
            }
        }
        return d
    }

    /** The track ends: the page goes on with the preloaded next one by itself. */
    fun endOfTrack() {
        uri = nextUri; nextUri = ""; pos = 0.0
    }
}


class BrowserTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Triple<Path, Double, Path>
    lateinit var page: Page
    lateinit var pl: player.Player
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = Triple(renderers.SETTINGS_FILE, player.POLL_SECONDS, config.DATA_DIR)
        renderers.SETTINGS_FILE = root / "settings.json"; player.POLL_SECONDS = 3600.0; config.DATA_DIR = root
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for ((n, ext) in listOf(Pair(1, "flac"), Pair(2, "flac"), Pair(3, "aiff"))) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.$ext", "Song $n", n)
        }
        c.commit()
        page = Page()
        page.sync(claim = true)
        pl = player.Player(poll = false)
        pl.select(browser.udnOf(CLIENT))
    }

    /** Away from home a browser may ask for smaller music: then nobody says that it gets the file. */
    @Test fun test_the_file_as_it_is_only_at_home() {
        pl.playTracks(listOf(1), 0)
        assertEqual(pl.state()["as_it_is"], true)
        pl.outside = true
        assertEqual(pl.state()["as_it_is"], false)
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.remove(browser.udnOf(CLIENT))
        }
        renderers.SETTINGS_FILE = saved.first; player.POLL_SECONDS = saved.second; config.DATA_DIR = saved.third
        tmp.cleanup()
    }

    @Test fun test_commands_reach_the_page_and_its_reports_move_the_player() {
        pl.playTracks(listOf(1L, 2L), 0)
        val d = page.sync()
        assertEqual(Pair(d["uri"], d["want"]), Pair("/media/1.flac?e=" + (d["uri"] as String).split("=")[1], "PLAYING"), "a relative URL")
        pl._poll()
        assertEqual(pl.state()["transport"], "TRANSITIONING", "until the page says it plays")
        page.sync(state = "PLAYING", pos = 12.0)
        pl._poll()
        val s = pl.state()
        assertTrue(s["playing"])
        assertEqual(Triple(s["position"], s["track"]["title"], s["volume"]), Triple(12, "Song 1", 80))
        assertTrue((page.sync()["next_uri"] as String).startsWith("/media/2.flac"), "the next track is preloaded (gapless)")
        pl.seek(150.0)
        assertEqual(page.sync()["seek"]["to"], 150)
        pl.pause()
        assertEqual(page.sync()["want"], "PAUSED_PLAYBACK")
    }

    /** The page has nothing to play: it is not told to, and nobody is told that it plays. */
    @Test fun test_play_with_an_empty_queue_is_refused() {
        val before = page.sync()["cmd"]
        assertRaisesRegex<UpnpError>("nothing to play") {
            pl.resume()
        }
        val d = page.sync()
        assertEqual(Triple(d["want"], d["uri"], d["cmd"]), Triple("STOPPED", "", before))
        assertFalse(pl.state()["playing"])
        pl.add(listOf(1L))
        assertEqual(pl.resume()["track"]["title"], "Song 1", "with music it plays")
    }

    /** The queue went to another device: Play here does not start its old track again, without a queue. */
    @Test fun test_the_track_that_was_there_before_the_music_moved_is_no_music() {
        pl.playTracks(listOf(1L), 0)
        page.sync(state = "PLAYING", pos = 30.0)
        pl._poll()
        pl.lock.hold {
            pl._handOver()
        }
        page.sync()
        assertRaisesRegex<UpnpError>("nothing to play") {
            pl.resume()
        }
        assertEqual(page.sync()["want"], "STOPPED")
    }

    @Test fun test_a_report_from_before_a_command_does_not_undo_it() {
        pl.playTracks(listOf(1L), 0)
        page.sync(state = "PLAYING", pos = 30.0)
        val stale = page.cmd
        pl.pause()
        val report = dictOf("cmd" to stale, "uri" to page.uri, "state" to "PLAYING", "position" to 31, "duration" to 200)
        browser.register(CLIENT, "x").sync("tab-1", report)
        pl._poll()
        assertEqual(pl.state()["transport"], "PAUSED_PLAYBACK")
    }

    @Test fun test_a_jump_just_before_the_next_track_is_none_in_that_one() {
        pl.playTracks(listOf(1L, 2L), 0)
        page.sync(state = "PLAYING", pos = 30.0)
        page.sync()
        pl.seek(150.0)
        pl.playTracks(listOf(2L), 0)  // before the page has asked again
        page.sync()
        assertEqual(Pair(pl.state()["track"]["id"], page.pos), Pair(2, 0))
        pl.seek(20.0)
        page.sync()
        assertEqual(page.pos, 20)
    }

    @Test fun test_gapless_and_the_listen_is_recorded() {
        pl.playTracks(listOf(1L, 2L), 0)
        page.sync()
        for (pos in 1 until 200 step 20) {
            page.sync(state = "PLAYING", pos = pos.toDouble())
            pl._poll()
        }
        page.endOfTrack()
        page.sync(state = "PLAYING", pos = 1.0)
        pl._poll()
        assertEqual(pl.state()["track"]["title"], "Song 2", "the page moved on by itself")
        page.sync(state = "ENDED", pos = 200.0)
        pl._poll()
        assertEqual(pl.state()["transport"], "STOPPED")
        val rows = database.query("SELECT title, outcome, renderer FROM u.listens ORDER BY id")
        assertEqual(rows[0]["title"], "Song 1")
        assertEqual(rows[0]["renderer"], "Chrome on macOS")
    }

    @Test fun test_one_tab_plays_and_a_closed_page_is_not_connected() {
        val other = Page("tab-2")
        assertFalse(other.sync()["active"], "the tab that chose the browser plays, not this one")
        patch(time, "time", returnValue = time.time() + browser.STALE + 1) {
            assertTrue(other.sync()["active"], "the first tab is gone: another one takes over")
        }
        val dev = renderers.get(browser.udnOf(CLIENT)) as browser.BrowserDevice
        dev.seen = 0.0
        pl.pollOnce()
        assertFalse(pl.state()["connected"])
        assertRaises<UpnpError> {
            pl.playTracks(listOf(1L), 0)
        }
    }

    @Test fun test_a_slow_background_tab_stays_connected_and_a_closing_one_says_so() {
        pl.playTracks(listOf(1L), 0)
        page.sync(state = "PAUSED_PLAYBACK", pos = 10.0)
        patch(time, "time", returnValue = time.time() + 65) {  // a hidden tab syncs once a minute
            pl.pollOnce()
        }
        assertTrue(pl.state()["connected"])
        val dev = renderers.get(browser.udnOf(CLIENT)) as browser.BrowserDevice
        dev.bye("another-tab")
        assertTrue(dev.alive, "only the playing tab's goodbye counts")
        dev.bye("tab-1")
        pl.pollOnce()
        assertFalse(pl.state()["connected"])
        assertIn("not answering", pl.state()["error"])
        page.sync()  // reloaded: back at once
        pl.pollOnce()
        assertTrue(pl.state()["connected"])
    }

    /** Two pages open at the same moment: the second is registered before the first has said anything. And one that closed goes, as before. */
    @Test fun test_one_that_is_just_being_added_is_not_forgotten() {
        val first = browser.register("first-browser-1", "Chrome")
        browser.register("second-browser-1", "Safari")
        assertIs(renderers.get(first.udn), first)
        first.sync("tab-1", dictOf(), claim = true)
        first.bye("tab-1")
        browser.register("third-browser-1", "Firefox")
        assertIsNone(renderers.get(first.udn))
        patch(time, "time", returnValue = time.time() + browser.FORGET + 60) {  // it never said anything: not kept for ever
            browser.register("fourth-browser-1", "Firefox")
            assertIsNone(renderers.get(browser.udnOf("second-browser-1")))
        }
    }

    @Test fun test_other_browsers_are_not_listed() {
        browser.register("other-browser-1", "Safari on iPhone")
        val mine = browser.udnOf(CLIENT)
        val udns = items(renderers.status(mine, mine)["renderers"]).map { r -> r["udn"] }
        assertEqual(udns, listOf(mine), "its own browser only")
        assertEqual(renderers.status(mine, browser.udnOf("other-browser-1"))["renderers"][0]["udn"], browser.udnOf("other-browser-1"))
        assertEqual(len(renderers.status(mine, "")["renderers"]), 0, "a browser is not listed on other pages")
        assertEqual(len(renderers.status(mine, "", "shared")["renderers"]), 0, "nor with one queue for all")
        renderers._devices.remove(browser.udnOf("other-browser-1"))
        assertRaises<ValueError> {
            browser.register("bad id!", "x")
        }
    }

    @Test fun test_an_app_says_what_it_plays_on() {
        val dev = browser.register("a-phone-0001", "Fernhill 9", "phone")
        assertEqual(dev.model, "Phone")
        dev.seen = 0.0
        assertRaisesRegex<UpnpError>("on that phone") {
            dev.call(AVT, "Play")
        }
        assertEqual(browser.register("a-phone-0001", "Fernhill 9", "tablet").model, "Tablet")
        assertEqual(browser.register("a-phone-0001", "Fernhill 9", "fridge").model, "Web browser")
        renderers._devices.remove(browser.udnOf("a-phone-0001"))
    }

    @Test fun test_the_shared_cases_are_what_the_server_says() {
        val cases = json.loads((Path(__test__).parent.parent / "shared/cases/play-here.json").readText(encoding = "utf-8"))["cases"]
        val real = page.sync()
        val answers = items(cases).flatMap { case -> items(case["steps"]).mapNotNull { step -> (step as Map<*, *>)["answer"] as Map<*, *>? }.filter { answer -> truthy(answer["active"]) } }
        for (answer in answers) {
            assertEqual(real.keys.filter { k -> k !in answer.keys }.toSet(), setOf<String>(), "a field that the cases leave out")
            assertEqual(answer.keys, real.keys)
            assertIn(answer["want"], browser.STATES)
        }
    }

    @Test fun test_files_go_out_as_they_are() {
        pl.playTracks(listOf(3L), 0)
        assertTrue((page.sync()["uri"] as String).startsWith("/media/3.aiff?e="), "never converted")
        pl._poll()
        assertEqual(pl.state()["track"]["title"], "Song 3")
    }
}


/** BrowserDevice without a player: what a report and a command do to it. The time is ours. */
class DeviceAloneTest : TestCase() {
    @Volatile var now: Double = 0.0
    lateinit var said: io.StringIO
    lateinit var dev: browser.BrowserDevice

    override fun setUp() {
        now = 10_000.0
        said = io.StringIO()
        for (p in listOf(
            patcher(time, "time", { now }),
            patcher(sys, "stdout", said),
            patcher(renderers, "_devices", sharedMap<String, Device>()),
            patcher(renderers, "_seenAt", sharedMap<String, Double>()),
            patcher(streammagic, "_known", sharedMap<String, Boolean>().also { it.putAll(streammagic._known) }),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        dev = browser.register("alone-0123456789", "Firefox")
    }

    fun sync(vararg said: Pair<String, Any?>, tab: String = "tab-1", claim: Boolean = false): Dict {
        val report = dictOf(*said)
        report.getOrPut("cmd") { dev.cmd }
        report.getOrPut("uri") { dev.uri }
        return dev.sync(tab, report, claim = claim)
    }

    fun call(action: String, service: String = AVT, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        return dev.call(service, action, *args)
    }

    fun playing() {
        sync("state" to "STOPPED")
        call("SetAVTransportURI", args = arrayOf("CurrentURI" to "/media/1.flac"))
        call("Play")
        sync("state" to "PLAYING", "position" to 10)
    }

    @Test fun test_a_silence_is_written_down_once_and_why() {
        sync()
        now += browser.STALE
        for (_ in 0 until 3) {
            assertRaisesRegex<UpnpError>("is Wax Player still open in that browser") {
                call("Play")
            }
        }
        sync()
        dev.bye("tab-1")
        assertRaises<UpnpError> {
            call("Play")
        }
        assertEqual(
            said.getvalue().splitlines(),
            listOf("  Firefox: no sync for ${f(browser.STALE, ".0f")} s (it was no_media_present): taken as closed",
             "  Firefox: its page closed (it was no_media_present): taken as closed"),
        )
    }

    @Test fun test_the_commands_and_what_they_leave() {
        playing()
        var cmd = dev.cmd
        call("SetNextAVTransportURI", args = arrayOf("NextURI" to "/media/2.flac"))
        assertEqual(Pair(dev.cmd, dev.nextUri), Pair(cmd, "/media/2.flac"), "no command for the page")
        call("Play")
        assertEqual(dev.transport, "PLAYING", "it already plays")
        assertEqual(call("GetTransportInfo"), dictOf("CurrentTransportState" to "PLAYING"))
        assertEqual(call("GetPositionInfo")["RelTime"], "0:00:10")
        call("Stop")
        assertEqual(Triple(dev.want, dev.transport, dev.position), Triple("STOPPED", "STOPPED", 0.0))
        assertEqual(call("GetVolume", RC), dictOf("CurrentVolume" to ""))
        call("SetVolume", RC, "DesiredVolume" to 130)
        assertEqual(call("GetVolume", RC), dictOf("CurrentVolume" to "100"))
        call("SetVolume", RC, "DesiredVolume" to -1)
        assertEqual(dev.volume, 0)
        cmd = dev.cmd
        assertRaisesRegex<UpnpError>("Next is not supported in that browser") {
            call("Next")
        }
        assertEqual(dev.cmd, cmd)
    }

    @Test fun test_told_to_be_quiet() {
        playing()
        val cmd = dev.cmd
        dev.beQuiet()
        assertEqual(sync()["want"], "PAUSED_PLAYBACK")
        assertEqual(dev.cmd, cmd + 1)
    }

    @Test fun test_what_a_report_may_say() {
        playing()
        for ((report, kept) in listOf(
            Pair(dictOf("position" to -5, "duration" to "x", "state" to "DANCING"), Triple(0.0, 0.0, "PLAYING")),
            Pair(dictOf("position" to float("inf"), "duration" to float("nan"), "state" to ""), Triple(0.0, 0.0, "PLAYING")),
            Pair(dictOf("position" to json.loads("1" + "0".repeat(999)), "duration" to null), Triple(0.0, 0.0, "PLAYING")),
            Pair(dictOf("position" to "7", "duration" to 20, "state" to "PAUSED_PLAYBACK", "error" to "x".repeat(300)), Triple(7.0, 20.0, "PAUSED_PLAYBACK")),
        )) {
            subTest("report" to report) {
                sync(*report.pairs)
                assertEqual(Triple(dev.position, dev.duration, dev.transport), kept)
            }
        }
        assertEqual(len(dev.error), 200)
        sync("uri" to "/media/9.flac", "position" to 99)
        assertEqual(dev.position, 7.0, "about a track it was told to leave")
    }

    @Test fun test_the_volume_of_the_page_counts_until_one_is_set() {
        playing()
        sync("volume" to 140)
        assertEqual(dev.volume, 100)
        sync("volume" to 3)
        assertEqual(dev.volume, 100)
    }

    @Test fun test_opened_again_after_a_while_it_is_paused() {
        for ((report, kept) in listOf(
            Pair(dictOf("state" to "STOPPED", "uri" to ""), 10.0),   // reloaded: it has nothing, and its place stays
            Pair(dictOf("state" to "PAUSED_PLAYBACK", "position" to 12), 12.0),
        )) {
            subTest("report" to report) {
                playing()
                val cmd = dev.cmd
                now += browser.STALE
                val d = sync(*report.pairs)
                assertEqual(Triple(d["want"], d["cmd"], d["position"]), Triple("PAUSED_PLAYBACK", cmd + 1, kept))
            }
        }
    }

    @Test fun test_one_that_played_on_goes_on() {
        class Case(val name: String, val report: Dict, val away: Double, val goesOn: Boolean)
        for (x in listOf(
            Case("sounds", dictOf("state" to "PLAYING"), 5000.0, true),
            Case("sounds, nothing named", dictOf("state" to "PLAYING", "uri" to ""), 200.0, false),
            Case("loading, not long away", dictOf("state" to "TRANSITIONING"), browser.AWAY_SHORT, true),
            Case("loading, long away", dictOf("state" to "TRANSITIONING"), browser.AWAY_SHORT + 1, false),
            Case("its track ended", dictOf("state" to "ENDED"), 200.0, true),
            Case("ended before a command", dictOf("state" to "ENDED", "cmd" to 0), 200.0, false),
            Case("another track", dictOf("state" to "TRANSITIONING", "uri" to "/media/9.flac"), 200.0, false),
            Case("paused", dictOf("state" to "PAUSED_PLAYBACK"), 200.0, false),
        )) {
            subTest(x.name) {
                playing()
                now += x.away
                assertEqual(sync(*x.report.pairs)["want"] != "PAUSED_PLAYBACK", x.goesOn)
            }
        }
    }

    @Test fun test_a_page_that_said_goodbye_does_not_start_by_itself() {
        playing()
        dev.bye("tab-1")
        now += browser.STALE
        assertEqual(sync("state" to "TRANSITIONING")["want"], "PAUSED_PLAYBACK")
        assertFalse(dev.closed, "it reported again")
    }

    @Test fun test_chosen_again_after_a_while_it_is_not_taken_for_busy() {
        playing()
        now += browser.STALE
        val d = sync("state" to "STOPPED", claim = true)
        assertEqual(Pair(d["want"], dev.transport), Pair("PLAYING", "PAUSED_PLAYBACK"))
    }

    @Test fun test_a_page_is_taken_by_its_word_only_when_nothing_was_told() {
        val report = dictOf("cmd" to 4, "load" to 2, "seek" to 0, "position" to 30, "duration" to 100, "state" to "PLAYING", "volume" to 120)
        assertTrue(dev.untouched)
        assertTrue(dev.takeWord("tab-9", report, "/media/3.flac", true))
        assertEqual(listOf(dev.tab, dev.uri, dev.cmd, dev.load), listOf("tab-9", "/media/3.flac", 4, 2))
        assertEqual(listOf(dev.want, dev.transport, dev.position, dev.volume), listOf("PLAYING", "PLAYING", 30.0, 100))
        assertFalse(dev.takeWord("tab-8", report, "/media/4.flac", true))
        assertEqual(dev.uri, "/media/3.flac")
    }

    @Test fun test_anything_told_counts() {
        for ((name, set) in listOf<Pair<String, (browser.BrowserDevice) -> Unit>>(
            Pair("cmd", { it.cmd = 1 }), Pair("load", { it.load = 1 }), Pair("uri", { it.uri = "/media/1.flac" }), Pair("next_uri", { it.nextUri = "/media/2.flac" }),
        )) {
            subTest(name) {
                val dev = browser.BrowserDevice("told-0123456789", "x")
                set(dev)
                assertFalse(dev.untouched)
                assertFalse(dev.takeWord("t", dictOf("cmd" to 4, "load" to 1, "seek" to 0, "state" to "PLAYING"), "/media/3.flac", true))
                assertEqual(dev.tab, "")
            }
        }
    }

    @Test fun test_one_that_does_not_play_is_told_to_be_quiet() {
        for ((state, cmd) in listOf(Pair("PAUSED_PLAYBACK", 4), Pair("TRANSITIONING", 5))) {
            subTest("state" to state) {
                val dev = browser.BrowserDevice("word-0123456789", "x")
                assertTrue(dev.takeWord("t", dictOf("cmd" to 4, "load" to 1, "seek" to 0, "state" to state), "/media/1.flac", false))
                assertEqual(listOf(dev.want, dev.transport, dev.cmd, dev.volume), listOf("PAUSED_PLAYBACK", "PAUSED_PLAYBACK", cmd, null))
            }
        }
    }

    @Test fun test_the_numbers_a_page_holds() {
        val held = dictOf("cmd" to 1, "load" to 1, "seek" to 0)
        assertEqual(browser.counters(held), Triple(1, 1, 0))
        for (bad in listOf(dictOf("cmd" to 0), dictOf("load" to 0), dictOf("seek" to -1), dictOf("cmd" to true), dictOf("load" to 1.0), dictOf("seek" to "0"), dictOf("cmd" to browser.COUNT_MOST + 1))) {
            assertIsNone(browser.counters(dictOf(*held.pairs, *bad.pairs)), bad)
        }
        assertIsNone(browser.counters(dictOf("cmd" to 1, "load" to 1)))
    }

    @Test fun test_names_and_outside_devices() {
        assertEqual(browser._cleanName("  a \n\t b " + "\ud800" + "x".repeat(80)), ("a b " + "x".repeat(80)).cut(0, 60))
        assertEqual(browser._cleanName(null), "Web browser")
        val udn = browser.udnOf("alone-0123456789", "somebody")
        assertTrue(browser.isOutside(udn))
        assertFalse(browser.isOutside(dev.udn))
        assertFalse(browser.isOutside(null))
        assertEqual(dev.toJson()["udn"], dev.udn)
        assertTrue(browser.isBrowser(dev))
        assertFalse(browser.isBrowser(null))
    }

    @Test fun test_browsers_long_gone_leave_the_list() {
        val other = Device("http://x/d.xml", "uuid:amp", "Amp", "", "", "", mutableMapOf())
        renderers._devices["uuid:amp"] = other
        browser.forget("uuid:amp")
        assertIn("uuid:amp", renderers._devices, "only a browser is forgotten so")
        now += browser.FORGET + 1
        val new = browser.register("newer-0123456789", "Safari")
        assertEqual(renderers._devices.keys.toSet(), setOf("uuid:amp", new.udn))
        browser.forget(new.udn)
        assertEqual(renderers._devices.keys.toSet(), setOf("uuid:amp"))
        assertRaisesRegex<ValueError>("bad browser id") {
            browser.register(null, "x")
        }
    }
}
