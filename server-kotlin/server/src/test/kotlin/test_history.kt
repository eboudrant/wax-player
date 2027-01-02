/** Listening history: one row per listen with its outcome, resume where it stopped, Back past the start of the queue
 * into the history, playing from the history, the size limit, plays recorded before the history existed. */
package test_history

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)  // as unittest runs them: each goes on from the one before
open class HistoryTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Triple<String, Path, Double>
    lateinit var dev: ScriptedRenderer
    lateinit var pl: player.Player
    var clock: Double = 0.0
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = Triple(config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
        config.PUBLIC_HOST = "127.0.0.1"; renderers.SETTINGS_FILE = root / "settings.json"
        player.POLL_SECONDS = 3600.0
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, genre, year) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 'Jazz', 1959)")
        for (n in listOf(1, 2, 3)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, codec, sample_rate, bits)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1, 'flac', 44100, 16)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        dev = ScriptedRenderer()
        streammagic._known[dev.udn] = false
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")
        pl = player.Player(poll = false)
        pl.select(dev.udn as String)
        clock = 1_000_000.0
        val patcher = patcher(time, "time", sideEffect = { clock })
        patcher.start()
        addCleanup { patcher.stop() }
    }

    override fun tearDown() {
        renderers._lock.hold {
            renderers._devices.pop(dev.udn, null)
        }
        config.PUBLIC_HOST = saved.first; renderers.SETTINGS_FILE = saved.second; player.POLL_SECONDS = saved.third
        tmp.cleanup()
    }

    /** Polls once a second while the renderer plays, from `start` seconds into the track. */
    fun playFor(seconds: Int, transport: String = "PLAYING", start: Int = 0) {
        for (i in 0 until seconds) {
            clock += 1.0
            dev.transport = transport; dev.rel = start + i + 1; dev.dur = 200
            pl._poll()
        }
    }

    fun rows(): Any? {
        return database.query("SELECT title, outcome, position, listened, counted, genre, year, codec FROM u.listens ORDER BY id")
    }

    @Test fun test_1_each_listen_is_a_row_with_how_it_ended() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(40)
        pl.next()  // skipped at 0:40
        playFor(196)  // Song 2 to the end: the renderer stops, the server starts Song 3
        clock += 1.0
        dev.transport = "STOPPED"; dev.rel = 0
        pl._poll()
        playFor(120)
        pl.stop()  // stopped at 2:00
        clock += 1.0
        pl._poll()
        val rows = this.rows()
        assertEqual(rows.map { r -> Pair(r["title"], r["outcome"]) }, listOf(Pair("Song 1", "skipped"), Pair("Song 2", "finished"), Pair("Song 3", "stopped")))
        assertEqual(rows[0]["position"], 40)
        assertEqual(rows[2]["position"], 120)
        assertGreaterEqual(rows[1]["listened"], 190)
        assertEqual(rows.map { r -> r["counted"] }, listOf(0, 1, 1), "a play counts past half the track (as before)")
        assertEqual(Triple(rows[0]["genre"], rows[0]["year"], rows[0]["codec"]), Triple("Jazz", 1959, "flac"), "copied from the album and the file")
    }

    @Test fun test_2_an_open_listen_is_saved_while_playing_and_closed_after_a_restart() {
        pl.playTracks(listOf(1), 0)
        playFor(35)
        assertEqual(rows()[0]["outcome"], "playing")
        assertGreaterEqual(rows()[0]["position"], 30, "saved every 30 s, so a crash keeps it")
        history.setup(database.conn())  // what the next start does
        assertEqual(rows()[0]["outcome"], "stopped")
    }

    fun longTracks() {
        val c = database.conn()
        c.execute("UPDATE tracks SET duration = 1200")
        c.commit()
        pl.queueFile = Path(tmp.name) / "queue.json"
    }

    fun restart() {
        pl._saveQueue()
        history.setup(database.conn())
        pl = player.Player(queueFile = pl.queueFile as Path?, poll = false, udn = dev.udn as String?)
        pl.restore()
    }

    /** As the history's plays, and as the listening statistics add them up. */
    open fun plays(): Any? {
        val n = database.query("SELECT COUNT(*) AS n FROM u.plays")[0]["n"]
        assertEqual(items(rows()).sumOf { r -> long(r["counted"]) }, n)
        return n
    }

    /** The plays of a track of 20 minutes heard for `first` seconds, and after a restart of the server for `then` more. */
    fun restarted(first: Int, then: Int, at: Int? = null): Any? {
        longTracks()
        pl.playTracks(listOf(1, 2))
        playFor(first)
        restart()
        playFor(then, start = at ?: first)
        return plays()
    }

    @Test fun test_a_restart_in_the_middle_of_a_track_makes_no_second_play() {
        assertEqual(restarted(300, 300), 1)
        assertEqual(len(rows()), 1, "one listen")
    }

    @Test fun test_what_was_heard_before_a_restart_counts() {
        assertEqual(restarted(180, 180), 1, "4 minutes make a play, 3 before and 3 after are more")
    }

    @Test fun test_a_track_started_over_after_a_restart_is_another_play() {
        assertEqual(restarted(300, 250, at = 0), 2)
    }

    @Test fun test_too_little_before_and_after_a_restart_is_no_play() {
        assertEqual(restarted(60, 60), 0)
    }

    /** The page starts it, not the device by itself. */
    @Test fun test_a_track_picked_after_a_restart_is_another_play() {
        assertEqual(restarted(300, 0), 1)
        pl.playTracks(listOf(1))
        playFor(250, start = 300)
        assertEqual(plays(), 2)
    }

    @Test fun test_two_restarts_in_one_track() {
        assertEqual(restarted(300, 20), 1)
        restart()
        playFor(300, start = 320)
        assertEqual(plays(), 1)
    }

    @Test fun test_three_parts_that_make_one_play() {
        assertEqual(restarted(100, 100), 0)
        restart()
        playFor(100, start = 200)
        assertEqual(plays(), 1)
    }

    /** The device went on to it while the server was down, further on than it was stopped at a week ago. */
    @Test fun test_an_old_listen_of_the_next_track_is_not_what_the_restart_cut_off() {
        for ((stoppedAt, heardNow, plays) in listOf(Triple(300, 360, 2), Triple(230, 15, 0))) {
            subTest("stopped_at" to stoppedAt) {
                database.conn().execute("DELETE FROM u.listens")
                database.conn().execute("DELETE FROM u.plays")
                longTracks()
                pl.playTracks(listOf(2))
                playFor(stoppedAt)
                pl.stop()
                clock += 7 * 86400
                pl.playTracks(listOf(1, 2))
                playFor(20)
                val entry = pl.queue[1]
                restart()
                dev.uri = (dev.uri as String).replace("/media/1.", "/media/2.").rpartition("=").first + "=${s(entry.entry)}"
                playFor(heardNow, start = stoppedAt + 5)
                assertEqual(items(rows()).last()["title"], "Song 2")
                assertEqual(this.plays(), plays)
            }
        }
    }

    /** A row of its own as after any long pause, but no second play. */
    @Test fun test_paused_over_a_restart_and_for_long() {
        longTracks()
        pl.playTracks(listOf(1))
        playFor(300)
        playFor(1, "PAUSED_PLAYBACK", start = 299)
        restart()
        clock += 2 * 3600
        playFor(1, "PAUSED_PLAYBACK", start = 299)
        playFor(300, start = 300)
        assertEqual(Pair(plays(), len(rows())), Pair(1, 2))
    }

    @Test fun test_a_long_pause_without_a_restart_counts_once_in_the_statistics_too() {
        longTracks()
        pl.playTracks(listOf(1))
        playFor(300)
        playFor(1, "PAUSED_PLAYBACK", start = 299)
        clock += 2 * 3600
        playFor(1, "PAUSED_PLAYBACK", start = 299)
        playFor(300, start = 300)
        assertEqual(Pair(plays(), len(rows())), Pair(1, 2))
    }

    @Test fun test_3_a_long_pause_ends_the_listen() {
        pl.playTracks(listOf(1), 0)
        playFor(20)
        clock += 1.0
        dev.transport = "PAUSED_PLAYBACK"
        pl._poll()  // paused
        assertEqual(rows()[0]["outcome"], "playing", "a short pause keeps the listen open")
        clock += player.PAUSE_ENDS_LISTEN + 5
        pl._poll()
        assertEqual(rows()[0]["outcome"], "stopped")
        playFor(5, start = 20)  // resumed later: a new listen of the same track
        assertEqual(rows().map { r -> r["outcome"] }, listOf("stopped", "playing"))
    }

    @Test fun test_4_play_resumes_where_the_track_stopped() {
        pl.playTracks(listOf(1, 2), 0)
        playFor(95)
        pl.stop()
        clock += 1.0
        pl._poll()
        assertEqual(history.resumePoint(1), 95)
        lateinit var seek: Mock
        patch(pl, "_seekOncePlaying") { mocked ->
            seek = mocked
            pl.resume()
        }
        seek.assertCalledOnceWith(95)
        assertEqual(history.resumePoint(2), 0, "never played")
    }

    @Test fun test_5_back_goes_past_the_start_of_the_queue_into_the_history() {
        pl.playTracks(listOf(3), 0)
        playFor(10)
        pl.playTracks(listOf(2), 0)
        playFor(10)
        pl.playTracks(listOf(1), 0)  // a new queue with only Song 1; history: Song 3, Song 2
        playFor(2)
        var s = pl.previous()
        assertEqual(s["track"]["title"], "Song 2", "one step back: the previous listen")
        assertEqual(s["index"], 0)
        playFor(1)
        s = pl.previous()
        assertEqual(s["track"]["title"], "Song 3", "and further back on the next press")
        s = pl.next()
        assertEqual(s["track"]["title"], "Song 2", "Forward comes back towards the queue")
        s = pl.next()
        assertEqual(s["track"]["title"], "Song 1")
        assertTrue(pl.state()["has_previous"])
    }

    @Test fun test_6_play_from_the_history_then_the_queue_goes_on() {
        pl.playTracks(listOf(1), 0)
        playFor(150)
        pl.stop()
        clock += 1.0
        pl._poll()
        pl.playTracks(listOf(2, 3), 0)
        playFor(5)
        val song1 = database.query("SELECT id FROM u.listens WHERE title = 'Song 1'")[0]["id"]
        lateinit var seek: Mock
        var s: Any? = null
        patch(pl, "_seekOncePlaying") { mocked ->
            seek = mocked
            s = pl.playHistory(long(song1), resume = true)
        }
        seek.assertCalledOnceWith(150)
        assertEqual(s["track"]["title"], "Song 1")
        assertEqual((0 until 3).map { i -> pl.queueView()["items"][i]["title"] }, listOf("Song 2", "Song 1", "Song 3"))
    }

    @Test fun test_7_size_limit_removes_the_oldest_listens() {
        val c = database.conn()
        for (i in 0 until 100) {
            c.execute(
                "INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at, outcome)" +
                " VALUES ('A/01.flac', 'A\u001fa', ?, 'Artist', 'Album', ?, ?, 'finished')",
                "old $i", i, i,
            )
        }
        c.commit()
        var u: Any? = null
        patch(history, "ROW_BYTES", 400_000) {  // 10 MB = 25 listens
            u = history.setLimitMb(10)
        }
        assertEqual(u["listens"], 25)
        assertEqual(database.query("SELECT MIN(title) AS t FROM u.listens WHERE title LIKE 'old 7%'")[0]["t"], "old 75")
        assertRaises<ValueError> {
            history.setLimitMb(7)
        }
    }

    @Test fun test_8_plays_from_before_the_history_are_copied_once() {
        val c = database.conn()
        c.execute("DELETE FROM u.listens")
        c.execute(
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at)" +
            " VALUES ('A/01.flac', 'A\u001fa', 'Song 1', 'Artist', 'Album', 200, 5000)",
        )
        c.execute("PRAGMA u.user_version = 0")  // a user.db from before the history
        c.commit()
        history.setup(c)
        history.setup(c)
        val rows = this.rows()
        assertEqual(len(rows), 1)
        assertEqual(Triple(rows[0]["outcome"], rows[0]["counted"], rows[0]["listened"]), Triple("finished", 1, 200))
        c.execute("DELETE FROM u.listens")
        c.commit()
        history.setup(c)
        assertEqual(this.rows(), listOf<Any?>(), "an emptied history is not filled again with the old plays")
    }

    @Test fun test_10_a_refused_skip_keeps_the_listen_open() {
        pl.playTracks(listOf(1, 2), 0)
        playFor(40)
        val real = dev.call

        fun refuse(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "SetAVTransportURI") {
                throw UpnpError("busy")
            }
            return real(serviceType, action, args)
        }

        dev.call = ::refuse
        assertRaises<UpnpError> {
            pl.next()
        }
        dev.call = real
        playFor(5, start = 40)
        assertEqual(rows().map { r -> r["outcome"] }, listOf("playing"), "still the same listen of Song 1")
    }

    @Test fun test_11_back_leaves_another_source_alone() {
        pl.playTracks(listOf(1), 0)
        playFor(10)
        pl.external = true  // the device plays its own radio (no StreamMagic control here)
        val calls = len(dev.calls)
        pl.previous()
        assertEqual(dev.calls.cut(calls), listOf<Any?>(), "nothing sent to the device")
    }

    @Test fun test_12_tracks_passed_through_quickly_are_not_kept() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(20)
        pl.next()
        playFor(2)  // Song 2 for 2 s only
        pl.next()
        playFor(10)
        assertEqual(rows().map { r -> Pair(r["title"], r["outcome"]) }, listOf(Pair("Song 1", "skipped"), Pair("Song 3", "playing")))
    }

    @Test fun test_13_incognito_records_nothing() {
        pl.playTracks(listOf(1, 2, 3), 0)
        playFor(40)
        assertTrue(pl.setIncognito(true)["incognito"])
        playFor(150, start = 40)  // past half of Song 1: not a play while incognito
        pl.next()
        playFor(150)
        pl.setIncognito(false)
        playFor(30, start = 150)  // Song 2 started while incognito: still not recorded
        pl.next()
        playFor(120)
        val rows = this.rows()
        assertEqual(rows.map { r -> Triple(r["title"], r["outcome"], r["counted"]) }, listOf(Triple("Song 1", "stopped", 0), Triple("Song 3", "playing", 1)))
        assertEqual(rows[0]["position"], 40, "Song 1 kept up to where incognito was turned on")
        assertEqual(database.query("SELECT title FROM u.plays").map { p -> p["title"] }, listOf("Song 3"))
        assertTrue(renderers.loadSettings()["incognito"] == false)
        pl.setIncognito(true)
        assertTrue(player.Player(poll = false).incognito, "kept across restarts")
    }

    @Test fun test_9_history_page() {
        pl.playTracks(listOf(1, 2, 3), 0)
        for (_ in 0 until 3) {
            playFor(31)
            if (truthy(pl.state()["has_next"])) {
                pl.next()
            }
        }
        val p = history.page(limit = 2)
        assertEqual(p["items"].map { it -> it["title"] }, listOf("Song 3", "Song 2"))
        assertEqual(p.list<Any?>("items")[0]["album_id"], 1)
        val rest = history.page(before = long(p["next_before"]), limit = 2)
        assertEqual(rest["items"].map { it -> it["title"] }, listOf("Song 1"))
        assertIsNone(rest["next_before"])
        assertEqual(time.time(), clock)
    }
}


/** What goes into the history, what comes out of it again, and what stays as it was when a write fails. */
@RunWith(OwnTests::class)
class HistoryRulesTest : HistoryTest() {
    fun told(path: String = "A/01.flac", vararg more: Pair<String, Any?>): Dict {
        return dictOf("path" to path, "title" to "Told title", "artist" to "Told artist", "album" to "Told album", "key" to "k", "duration" to 200, *more)
    }

    fun add(told: Dict? = null, began: Double = 100.0, position: Double = 50.0, heard: Double = 50.0, outcome: String = "stopped", who: String = "main") {
        database.lock().hold {
            val c = database.conn()
            history.addListen(c, told ?: this.told(), who, began, began + heard, 0.0, position, heard, outcome, "phone")
            c.commit()
        }
    }

    fun all(what: String = "title, outcome, counted"): List<List<Any?>> {
        return database.query("SELECT $what FROM u.listens /* every profile */ ORDER BY id").map { r -> r.values.toList() }
    }

    override fun plays(): Any? {
        return database.query("SELECT COUNT(*) AS n FROM u.plays /* every profile */")[0]["n"]
    }

    @Test fun test_a_listen_told_later_gets_what_the_library_knows() {
        add(position = 199.0, heard = 150.0, outcome = "stopped")
        assertEqual(all("title, genre, year, outcome, counted"), listOf(listOf("Song 1", "Jazz", 1959, "finished", 1)))
        assertEqual(plays(), 1)
    }

    @Test fun test_a_listen_of_a_track_that_left_keeps_the_words_it_came_with() {
        add(told("gone.flac"), position = 30.0, heard = 30.0)
        assertEqual(all("title, artist, genre, year, outcome, counted"), listOf(listOf("Told title", "Told artist", "", 0, "stopped", 0)))
        assertEqual(plays(), 0)
    }

    @Test fun test_one_that_was_only_passed_through_is_not_kept() {
        add(heard = history.PASS_THROUGH - 1, position = 5.0, outcome = "skipped")
        assertEqual(all(), listOf<Any?>())
        add(heard = history.PASS_THROUGH, position = 40.0, outcome = "skipped")
        assertEqual(len(all()), 1)
    }

    @Test fun test_a_listen_of_a_track_not_in_the_library_is_not_begun() {
        assertIsNone(history.openListen(999, 0.0, "d"))
        assertEqual(all(), listOf<Any?>())
    }

    @Test fun test_play_goes_on_only_where_a_track_was_left_part_way() {
        for ((position, outcome, expected) in listOf(Triple(50.0, "stopped", 50.0), Triple(50.0, "playing", 50.0), Triple(50.0, "finished", 0.0), Triple(9.0, "stopped", 0.0),
                                            Triple(10.0, "stopped", 10.0), Triple(190.0, "stopped", 0.0))) {
            database.conn().execute("DELETE FROM u.listens /* every profile */")
            val n = history.openListen(1, 0.0, "d")!!
            history.updateListen(n, position, 20.0, false, outcome)
            assertEqual(history.resumePoint(1), expected, Pair(position, outcome))
        }
        assertEqual(history.resumePoint(2), 0.0)
    }

    @Test fun test_back_leaves_out_the_track_that_is_on_and_those_that_left() {
        for (track in listOf(2, 1, 1)) {
            history.updateListen(history.openListen(long(track), 0.0, "d")!!, 50.0, 20.0, false, "stopped")
            clock += 10.0
        }
        assertEqual(history.previousPlayable(null, skipTrack = 1)["track_id"], 2)
        assertEqual(history.previousPlayable(null)["track_id"], 1)
        assertIsNone(history.previousPlayable(1, skipTrack = 1))
    }

    @Test fun test_a_listen_that_the_start_cut_off_goes_on_only_where_the_device_is_past_it() {
        val n = history.openListen(1, 0.0, "d")!!
        history.updateListen(n, 60.0, 60.0, false)
        addCleanup { history._cut.clear() }
        history._cut.clear()
        assertIsNone(history.cutOff(1, 70.0, "d"))
        assertEqual(history.cutAt(1, "d"), 0.0)
        history._cut.clear(); history._cut.add(n)
        assertEqual(history.cutAt(1, "d"), clock)
        assertIsNone(history.cutOff(1, 50.0, "d"), "the track plays anew")
        assertIsNone(history.cutOff(1, 70.0, "other"))
        assertEqual(history._cut, listOf(n))
        assertEqual(history.cutOff(1, 59.0, "d")["listened"], 60.0)
        assertEqual(history._cut, listOf<Any?>(), "once")
        history.discard(n)
        assertEqual(all(), listOf<Any?>())
    }

    @Test fun test_a_limit_that_is_none_of_the_choices_is_no_limit() {
        renderers.saveSettings("history_limit_mb" to 7)
        assertEqual(history.limitMb(), 0)
        assertRaises<ValueError> {
            history.setLimitMb(7)
        }
        history.openListen(1, 0.0, "d")
        assertEqual(Pair(history.prune(), len(all())), Pair(0, 1))
    }

    @Test fun test_a_start_that_fails_half_way_leaves_the_history_as_it_was() {
        val c = database.conn()
        history.openListen(1, 0.0, "d")
        c.execute("UPDATE u.listens /* every profile */ SET began = NULL")
        c.commit()
        patch(history, "_inOrder", sideEffect = ValueError("odd")) { assertRaises<ValueError> {
            history.setupBegan(c)
        } }
        assertFalse(c.inTransaction)
        assertEqual(all("began"), listOf(listOf(null)))
        history.setupBegan(c)
        assertEqual(all("began"), listOf(listOf(clock)))
    }
}
