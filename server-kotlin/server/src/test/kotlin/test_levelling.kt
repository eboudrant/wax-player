/** Volume levelling between albums: album loudness (ReplayGain tags or EBU R128 with ffmpeg, kept in user.db) and the
 * device's volume set to the listener's volume plus the album's gain, within the max volume (server/loudness.py,
 * server/levelling.py). */
package test_levelling

import base.*
import server.upnp.device.UpnpError
import server.upnp.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import test_player_logic.ScriptedRenderer
import testing.*

var FFMPEG = shutil.which("ffmpeg")


class MathTest : TestCase() {
    @Test fun test_gain() {
        assertEqual(loudness.gainFor(-10.0), -4.0, "loud: turned down")
        assertEqual(loudness.gainFor(-17.0), 3.0)
        assertEqual(loudness.gainFor(-30.0), loudness.MAX_BOOST, "quiet: up, but not more than MAX_BOOST")
        assertIsNone(loudness.gainFor(null))
    }

    @Test fun test_album_loudness_is_the_energy_mean() {
        assertEqual(loudness.albumLufs(listOf(Pair(-10.0, 100.0), Pair(-10.0, 300.0))), -10.0)
        assertAlmostEqual(loudness.albumLufs(listOf(Pair(-10.0, 100.0), Pair(-20.0, 100.0)))!!, -12.6, delta = 0.05, msg = "loud parts weigh more")
        assertIsNone(loudness.albumLufs(listOf(Pair(null, 100.0))))
    }

    @Test fun test_parse_ffmpeg_summary() {
        val text = "[Parsed_ebur128_0 @ 0x1] Summary:\n\n  Integrated loudness:\n    I:         -14.2 LUFS\n    Threshold: -24.5 LUFS\n"
        assertEqual(media._integrated(text), -14.2)
        assertIsNone(media._integrated("Integrated loudness:\n    I:   -inf LUFS"))
        assertIsNone(media._integrated(""))
    }
}


class MeasureTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var saved: List<Path>
        lateinit var keys: Map<String, String>
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            saved = listOf(config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR, renderers.SETTINGS_FILE)
            config.MUSIC_DIR = root / "music"; config.ART_DIR = root / "art"; config.DATA_DIR = root
            config.ART_DIR.mkdir()
            renderers.SETTINGS_FILE = root / "settings.json"
            val loud = config.MUSIC_DIR / "Loud - Album"; val tagged = config.MUSIC_DIR / "Tagged - Album"
            loud.mkdir(parents = true)
            tagged.mkdir(parents = true)
            for (n in listOf(1, 2)) {  // a 1 kHz sine at 1/8 of full scale (-18 dBFS), made stereo by ffmpeg: about -21 LUFS
                subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=1000:duration=4", "-ac", "2",
                                "-metadata", "title=Loud $n", "-metadata", "album=Loud", str(loud / "0$n.flac")), check = true)
                subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=1000:duration=2",
                                "-metadata", "title=Tagged $n", "-metadata", "album=Tagged", "-metadata", "REPLAYGAIN_ALBUM_GAIN=-3.50 dB",
                                str(tagged / "0$n.flac")), check = true)
            }
            database.connect(root / "library.db", root / "user.db")
            scanner.scan(config.MUSIC_DIR)
            keys = database.query("SELECT key, title FROM albums").associate { r -> r["title"] as String to r["key"] as String }
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            if (!::saved.isInitialized) return
            val (MUSIC_DIR_, ART_DIR_, DATA_DIR_, SETTINGS_FILE_) = saved; config.MUSIC_DIR = MUSIC_DIR_; config.ART_DIR = ART_DIR_; config.DATA_DIR = DATA_DIR_; renderers.SETTINGS_FILE = SETTINGS_FILE_
            tmp.cleanup()
        }
    }

    @Test fun test_measured_with_ebur128_and_kept() {
        val res = loudness.measureAlbum(keys.getValue("Loud"))!!
        assertEqual(res["source"], "r128")
        assertAlmostEqual(res["lufs"] as Double, -21.0, delta = 1.0)
        assertEqual(loudness.albumGain(keys.getValue("Loud")), Pair(loudness.gainFor(res["lufs"] as Double), "ready"))
        val key = keys.getValue("Loud")
        assertEqual(loudness.stored(key)!!["lufs"], res["lufs"], "kept in user.db")
    }

    @Test fun test_replaygain_tags_are_read() {
        val res = loudness.measureAlbum(keys.getValue("Tagged"))!!
        assertEqual(Pair(res["source"], res["lufs"]), Pair("tags", loudness.RG_REFERENCE + 3.5))
    }

    @Test fun test_a_failed_measure_is_not_kept() {
        val key = keys.getValue("Loud")
        loudness.forget(mutableSetOf(key))
        patch(loudness, "measureTrack", returnValue = null) { tried ->
            assertIsNone(loudness.measureAlbum(key))
            assertEqual(loudness.albumGain(key), Pair(null, "unknown"), "not asked for again and again")
            assertNotIn(key, loudness._todo())
            assertEqual(tried.callCount, 2)
        }
        loudness._notMeasured.clear()  // the server starts again
        database.lock().hold {  // as an older version kept it
            database.conn().execute("INSERT INTO u.album_loudness VALUES (?, NULL, 'none', 2, 0)", key)
            database.conn().commit()
        }
        assertIn(key, loudness._todo())
        assertEqual(loudness.measureAlbum(key)!!["source"], "r128")
    }

    @Test fun test_other_files_in_the_same_places_are_measured_again() {
        val key = keys.getValue("Loud"); val f = config.MUSIC_DIR / "Loud - Album" / "01.flac"
        loudness.measureAlbum(key)
        for ((title, seconds, kept) in listOf(Triple("Loud 1 again", 4, true), Triple("Loud 1", 3, false))) {
            subprocess.run(listOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=1000:duration=$seconds", "-ac", "2",
                            "-metadata", "title=$title", "-metadata", "album=Loud", str(f)), check = true)
            scanner.scan(config.MUSIC_DIR)
            assertEqual(loudness.stored(key) != null, kept, title)
        }
    }

    @Test fun test_unknown_album_is_asked_for() {
        database.lock().hold {
            database.conn().execute("DELETE FROM u.album_loudness")
            database.conn().commit()
        }
        assertEqual(loudness.albumGain(keys.getValue("Loud")), Pair(null, "measuring"))
        assertIn(keys.getValue("Loud"), loudness._wanted)
        loudness._wanted.clear()
    }
}


val A1 = "A1\u001fa"; val A2 = "A2\u001fa"  // the album keys


/** A renderer with a volume: SetVolume moves it, and its dB are 1 dB a step (step 50 is -20 dB). */
class VolumeRenderer(udn: String) : ScriptedRenderer(udn = udn) {
    var step = 30

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action == "SetVolume") {
            step = int(args.toMap()["DesiredVolume"])
        }
        return super.call(serviceType, action, *args)
    }

    fun db(): Double {
        return step - 70.0
    }
}


/** A timer whose time comes when the test says so. */
class HeldTimer(interval: Number, function: () -> Any?) : threading.Timer(interval, function) {
    override fun start() {
        // nothing
    }

    fun ends() {
        interval = 0
        super.start()
        join(10)
    }
}


class LevellerTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: List<Any?>
    lateinit var dev: VolumeRenderer
    lateinit var pl: player.Player
    lateinit var lev: levelling.Leveller
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = listOf(renderers.SETTINGS_FILE, player.POLL_SECONDS, config.PUBLIC_HOST, levelling.SETTLE)
        renderers.SETTINGS_FILE = root / "settings.json"; player.POLL_SECONDS = 3600.0; config.PUBLIC_HOST = "127.0.0.1"
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        for (a in listOf(1, 2)) {
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', ?)", a, "A$a\u001fa", "Album $a", "A$a")
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                " VALUES (?, ?, ?, 0, 0, ?, 'Artist', ?, 1, 200, ?)",
                a, "A$a/01.flac", "A$a", "Song $a", "Album $a", a,
            )
            c.execute(
                "INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, ?, 'r128', 1, 0)",
                "A$a\u001fa", if (a == 1) -10.0 else -25.0,  // album 1 loud (-4 dB), album 2 quiet (+6 dB at most)
            )
        }
        c.commit()
        dev = VolumeRenderer("uuid:lev")
        streammagic._known[dev.udn] = false
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play")
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        renderers.setMaxVolume(dev.udn, 50)
        for (step in listOf(10, 20, 30, 40, 50)) {
            renderers.learnVolume(dev.udn, step, step - 70.0)
        }
        levelling.setEnabled(dev.udn, true)
        pl = player.Player(poll = false, udn = dev.udn)
        pl.select(dev.udn)
        lev = pl.lev
        lev.observe(dev.step, dev.db(), null, 0.0)  // the listener's volume: step 30, -40 dB
    }

    override fun tearDown() {
        lev.cancel()
        renderers._lock.hold {
            renderers._devices.remove(dev.udn)
        }
        renderers.SETTINGS_FILE = saved[0] as Path; player.POLL_SECONDS = saved[1] as Double; config.PUBLIC_HOST = saved[2] as String; levelling.SETTLE = saved[3] as Double
        tmp.cleanup()
    }

    @Test fun test_album_start_sets_the_volume_before_play() {
        pl.playTracks(listOf(1L), 0)
        assertEqual(dev.step, 26, "-40 dB - 4 dB: step 26")
        assertEqual(pl.state()["levelling"], dictOf("on" to true, "gain_db" to -4.0, "status" to "ready"))
        lev.setAt = 0.0  // later: the knob
        dev.step = 20
        lev.observe(dev.step, dev.db(), A1, 30.0)
        assertEqual(lev.base, -46.0, "the listener's volume is the knob's less the album's gain")
        pl.playTracks(listOf(2L), 0)
        assertEqual(dev.step, 30, "-46 dB + 6 dB")
    }

    @Test fun test_discs_made_one_while_they_play_leave_the_volume() {
        pl.playTracks(listOf(1L), 0)
        val entry = pl.queue[0].entry
        lev.observe(dev.step, dev.db(), A1, 30.0, entry)
        lev.setAt = 0.0
        lev.schedule(entry + 1, A2, time.time() + 60)
        lev.observe(dev.step, dev.db(), "a set", 31.0, entry)  // the same track, in another album now
        assertEqual(Triple(dev.step, lev.albumKey, lev.gain), Triple(26, "a set", -4.0))
        assertIsNone(lev._timer, "the next disc is of the same album now: nothing to wait for")
        patch(player.Player::class, "_albumOf", returnValue = "a set") { patch(loudness, "albumGain", returnValue = Pair(-1.0, "ready")) {
            pl.playTracks(listOf(1L), 0)  // started anew: the level of what it is now
        } }
        assertEqual(Pair(dev.step, lev.carried), Pair(29, false))
        lev.observe(dev.step, dev.db(), A2, 0.0, entry + 1)  // another track: its own level
        assertEqual(Pair(dev.step, lev.albumKey), Pair(36, A2))
    }

    @Test fun test_never_above_the_max_volume() {
        dev.step = 48
        lev.setAt = 0.0
        lev.observe(48, dev.db(), null, 0.0)
        pl.playTracks(listOf(2L), 0)
        assertEqual(dev.step, 50, "+6 dB wanted, the max volume is 50")
    }

    @Test fun test_the_gain_really_applied_is_read_back() {
        pl.playTracks(listOf(1L), 0)  // step 26, expected -44 dB
        lev.observe(26, -45.0, A1, 1.0)  // the device says -45 (its curve differs from the estimate)
        assertEqual(Pair(lev.base, lev.gain), Pair(-40.0, -5.0))
    }

    @Test fun test_turned_off_gives_the_volume_back() {
        pl.playTracks(listOf(1L), 0)
        levelling.setEnabled(dev.udn, false)
        lev.turnedOff()
        assertEqual(dev.step, 30)
        assertEqual(pl.state()["levelling"]["status"], "off")
    }

    /** Album 1 plays (step 26), album 2 comes next: its queue entry. */
    fun playingBeforeAlbum2(): Long {
        pl.playTracks(listOf(1L, 2L), 0)
        pl.transport = "PLAYING"
        assertEqual(dev.step, 26)
        return pl.queue[1].entry
    }

    /** What `schedule` set for the end of the album, which comes when the test says so. */
    fun held(entry: Long, at: Double): HeldTimer? {
        patch(threading, "Timer", { interval: Number, function: () -> Any? -> HeldTimer(interval, function) }) {
            lev.schedule(entry, A2, at = at)
        }
        return lev._timer as HeldTimer?
    }

    /** With a real timer; the others hold it, so that a slow machine changes nothing. */
    @Test fun test_a_gapless_change_is_timed() {
        val entry = playingBeforeAlbum2()
        lev.schedule(entry, A2, at = time.time() + 0.05)
        val until = time.monotonic() + 10
        while (dev.step != 36 && time.monotonic() < until) {
            time.sleep(0.01)
        }
        assertEqual(dev.step, 36, "-40 dB + 6 dB at the end of the previous album")
    }

    @Test fun test_an_end_is_timed_once() {
        val entry = playingBeforeAlbum2(); val at = time.time() + 20
        val first = held(entry, at)!!
        assertAlmostEqual(first.interval, 20, delta = 10)
        assertIs(held(entry, at), first, "once per entry")
        first.ends()
        assertEqual(dev.step, 36)
        assertIsNone(held(entry, at), "done already")
    }

    /** The listener went back in the album's last track: the volume of the next album waits for the new end. */
    @Test fun test_an_end_that_moved_is_timed_again() {
        val entry = playingBeforeAlbum2(); val now = time.time()
        val first = held(entry, now + 20)!!; val second = held(entry, now + 80)!!
        assertTrue(first.finished.isSet(), "called off")
        first.function()  // it had begun just then
        assertEqual(dev.step, 26, "not at the time that was planned first")
        val third = held(entry, now + 20)!!  // and forward again
        second.ends()
        assertEqual(dev.step, 26)
        third.ends()
        assertEqual(dev.step, 36)
    }

    @Test fun test_the_volume_of_another_source_is_left_alone() {
        val timer = held(playingBeforeAlbum2(), time.time() + 20)!!
        pl.external = true  // the radio, meanwhile
        timer.ends()
        assertEqual(dev.step, 26)
        assertIsNone(lev.timerFor)
    }

    @Test fun test_an_album_taken_out_of_the_queue_is_not_levelled_for() {
        val timer = held(playingBeforeAlbum2(), time.time() + 20)!!
        pl.clearUpcoming()
        timer.ends()
        assertEqual(dev.step, 26)
    }

    @Test fun test_a_restart_keeps_the_gain_of_the_album_playing() {
        pl.playTracks(listOf(1L), 0)  // step 26: -4 dB kept in settings
        val again = levelling.Leveller(pl)
        again.observe(26, dev.db(), A1, 60.0)  // the first reading after a restart, mid-album
        assertEqual(Triple(again.base, again.gain, again.albumKey), Triple(-40.0, -4.0, A1))
    }

    @Test fun test_a_restart_during_another_album_starts_from_the_gain_set_last() {
        pl.playTracks(listOf(2L), 0)  // step 36: +6 dB kept in settings
        val again = levelling.Leveller(pl)
        again.observe(36, dev.db(), A1, 60.0)  // after a restart the device plays album 1 (set elsewhere)
        assertEqual(again.base, -40.0, "the listener's volume, not the boosted one")
        assertEqual(dev.step, 26, "album 1 from the listener's volume: -40 - 4 dB, not +6 - 4")
    }

    @Test fun test_a_pause_before_the_end_of_an_album_waits() {
        pl.transport = "PAUSED_PLAYBACK"
        held(7L, time.time() + 20)!!.ends()
        assertEqual(dev.step, 30, "paused: the volume does not move")
        assertIsNone(lev.timerFor, "after Play the next poll times it again")
    }

    /** A device reported about 21 million dB once: it became the saved gain and every album start went to step 1. */
    @Test fun test_a_bad_reading_or_saved_gain_never_drops_the_volume() {
        lev.observe(30, 21474836.47, null, 0.0)  // a placeholder, not a volume: ignored
        assertEqual(Pair(lev.base, lev.gain), Pair(-40.0, 0.0))
        pl.playTracks(listOf(1L), 0)
        lev.observe(26, 21474836.47, A1, 1.0)  // right after our change, the same placeholder
        assertEqual(lev.gain, -4.0, "the gain applied stays what it was")
        renderers.saveSettings("levelling_applied" to dictOf(dev.udn to dictOf("album_key" to "A1\u001fa", "gain" to 21474695.5)))
        val again = levelling.Leveller(pl)
        again.observe(26, dev.db(), null, 60.0)  // a restart with that bad gain saved
        assertEqual(Pair(again.base, again.gain), Pair(-44.0, 0.0), "the bad saved gain ignored: the volume as it is")
        lev.gain = 21474728.5; lev.base = -21474768.5  // a bad number already in memory (before this fix)
        lev.setAt = 0.0
        lev.observe(26, dev.db(), A1, 61.0)
        assertEqual(Pair(lev.base, lev.gain), Pair(-44.0, 0.0), "started again from the reading")
        pl.playTracks(listOf(2L), 0)
        assertEqual(dev.step, 32, "the next album from the volume as it is: -44 dB + 6 dB, not step 1")
    }

    @Test fun test_an_unavailable_folder_is_not_marked_unmeasurable() {
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (3, 'A3\u001fa', 'Album 3', 'Artist', 'A3')")
        c.execute(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
            " VALUES (3, 'A3/01.flac', 'A3', 0, 0, 'Song 3', 'Artist', 'Album 3', 1, 200, 3)",
        )
        c.commit()
        assertIsNone(loudness.measureAlbum("A3\u001fa"), "the file is not there")
        assertIsNone(loudness.stored("A3\u001fa"), "measured when the folder is back")
    }

    // ── what is left alone ──

    @Test fun test_only_a_volume_and_a_gain_that_can_be() {
        assertFalse(levelling._plausibleDb(null))
        assertFalse(levelling._plausibleDb(-121.0))
        assertFalse(levelling._plausibleDb(31.0))
        assertFalse(levelling._plausibleGain(levelling.MIN_GAIN - 2))
        assertFalse(levelling._plausibleGain(loudness.MAX_BOOST + 2))
    }

    @Test fun test_on_for_any_device() {
        assertTrue(levelling.anyEnabled())
        levelling.setEnabled(dev.udn, false)
        assertFalse(levelling.anyEnabled())
    }

    @Test fun test_without_a_device_there_is_nothing_to_level() {
        val pl = player.Player(poll = false, udn = "")
        assertIsNone(pl.device)
        val lev = levelling.Leveller(pl)
        assertFalse(lev.on())
        lev.base = -40.0; lev.gain = -4.0
        patch(lev, "_apply") { apply ->
            lev.turnedOff()
            apply.assertNotCalled()
        }
        assertEqual(lev.gain, 0.0)
    }

    @Test fun test_a_listener_volume_that_cannot_be_is_read_anew() {
        lev.base = 900.0
        lev.observe(30, -40.0, null, 0.0)
        assertEqual(Pair(lev.base, lev.gain), Pair(-40.0, 0.0))
    }

    @Test fun test_a_saved_gain_that_is_no_number_is_ignored() {
        renderers.saveSettings("levelling_applied" to dictOf(dev.udn to dictOf("album_key" to A1, "gain" to "loud")))
        val again = levelling.Leveller(pl)
        again.observe(30, -40.0, null, 0.0)
        assertEqual(Triple(again.base, again.gain, again.albumKey), Triple(-40.0, 0.0, null))
    }

    @Test fun test_a_reading_before_the_album_begins_levels_nothing() {
        lev.observe(30, -40.0, A1, -1.0)
        assertEqual(Pair(dev.step, lev.albumKey), Pair(30, null))
    }

    @Test fun test_only_the_same_entry_in_another_album_keeps_its_level() {
        for ((before, entry, album) in listOf<Triple<Pair<Long?, String?>, Long?, String?>>(
            Triple(Pair(5L, A1), null, "set"), Triple(Pair(5L, A1), 5L, null), Triple(Pair(5L, null), 5L, "set"), Triple(Pair(5L, "other"), 5L, "set"))) {
            subTest("before" to before, "entry" to entry, "album" to album) {
                lev.seen = before; lev.albumKey = A1; lev.carried = false
                lev._regrouped(entry, album)
                assertEqual(Pair(lev.albumKey, lev.carried), Pair(A1, false))
            }
        }
    }

    @Test fun test_regrouped_while_levelling_is_off_nothing_is_kept() {
        levelling.setEnabled(dev.udn, false)
        lev.seen = Pair(5L, A1); lev.albumKey = A1
        lev._regrouped(5L, "set")
        assertEqual(lev.albumKey, "set")
        assertEqual(levelling._saved(dev.udn), dictOf())
    }

    @Test fun test_the_volume_is_not_known_yet() {
        lev.base = null
        lev.albumStarts(A1)
        assertEqual(Pair(lev.status, dev.step), Pair("no_volume", 30))
    }

    @Test fun test_an_album_not_measured_yet_gets_the_listeners_volume() {
        pl.playTracks(listOf(1L), 0)
        patch(loudness, "albumGain", returnValue = Pair(null, "measuring")) {
            lev.albumStarts(A2)
        }
        assertEqual(Triple(dev.step, lev.gain, lev.status), Triple(30, 0.0, "measuring"))
    }

    @Test fun test_an_episode_gets_the_listeners_volume_back() {
        pl.playTracks(listOf(1L), 0)
        lev.nothingToLevel()
        assertEqual(Triple(dev.step, lev.gain, lev.albumKey), Triple(30, 0.0, null))
        dev.calls.clear()
        lev.nothingToLevel()
        assertEqual(dev.calls, listOf<Any?>(), "no gain on it: nothing is sent")
        lev.gain = -4.0
        levelling.setEnabled(dev.udn, false)
        lev.nothingToLevel()
        assertEqual(dev.calls, listOf<Any?>(), "off: the volume is not ours")
    }

    @Test fun test_nothing_is_sent_when_the_volume_to_set_is_not_known() {
        for ((why, patches) in listOf(
            Pair("a volume that cannot be", listOf()),
            Pair("no step seen", listOf(patcher(renderers, "stepForDb", returnValue = null))),
            Pair("no volume control", listOf(patcher(dev, "has", returnValue = false))),
        )) {
            subTest(why) {
                lev.base = if (patches.isEmpty()) 900.0 else -40.0; lev.status = "ready"
                dev.calls.clear()
                for (p in patches) {
                    p.start()
                }
                try {
                    patch(capabilities, "levellingOff", returnValue = "") {
                        lev._apply(-4.0, A1)
                    }
                } finally {
                    for (p in patches) {
                        p.stop()
                    }
                }
                assertEqual(Triple(lev.status, dev.calls, lev.gain), Triple("no_volume", listOf<Any?>(), 0.0))
            }
        }
    }

    @Test fun test_a_streammagic_device_is_set_its_own_way() {
        patch(streammagic, "supported", returnValue = true) { patch(streammagic, "setVolume") { sent ->
            lev._apply(-4.0, A1)
            sent.assertCalledOnceWith(dev, 26)
        } }
        assertNotIn("SetVolume", dev.calls)
    }

    @Test fun test_a_device_that_refuses_keeps_the_gain_it_had() {
        patch(dev, "call", sideEffect = UpnpError("refused")) {
            lev._apply(-4.0, A1)
        }
        assertEqual(Triple(pl.error, lev.gain, levelling._saved(dev.udn)), Triple("refused", 0.0, dictOf()))
    }

    @Test fun test_without_the_dB_of_the_step_the_gain_wanted_is_kept() {
        patch(renderers, "stepForDb", returnValue = 26) { patch(renderers, "dbAtStep", returnValue = null) {
            lev._apply(-4.5, A1)
        } }
        assertEqual(Pair(dev.step, lev.gain), Pair(26, -4.5))
        assertEqual(levelling._saved(dev.udn), dictOf("album_key" to A1, "gain" to -4.5))
    }

    @Test fun test_nothing_is_timed_while_levelling_is_off() {
        levelling.setEnabled(dev.udn, false)
        lev.schedule(7L, A2, time.time() + 20)
        assertEqual(Pair(lev._timer, lev.timerFor), Pair(null, null))
    }

    @Test fun test_a_timer_for_another_entry_does_nothing() {
        val entry = playingBeforeAlbum2()
        held(entry, time.time() + 20)
        lev._atBoundary(entry + 5, A2)
        assertEqual(Pair(dev.step, lev.timerFor), Pair(26, entry))
    }

    @Test fun test_turned_off_without_a_gain_sends_nothing() {
        dev.calls.clear()
        lev.turnedOff()
        assertEqual(Pair(dev.calls, lev.status), Pair(listOf<Any?>(), "off"))
    }

    @Test fun test_a_gain_saved_before_levelling_was_turned_off_is_not_taken_for_one() {
        renderers.saveSettings("levelling_applied" to dictOf(dev.udn to dictOf("album_key" to A1, "gain" to -4.0)))
        levelling.setEnabled(dev.udn, false)
        val again = levelling.Leveller(pl)
        again.observe(30, -40.0, A1, 60.0)
        assertEqual(listOf(again.base, again.gain, again.albumKey, dev.step), listOf(-40.0, 0.0, null, 30))
    }

    @Test fun test_a_restart_before_the_album_is_known_keeps_the_gain() {
        renderers.saveSettings("levelling_applied" to dictOf(dev.udn to dictOf("album_key" to A1, "gain" to -4.0)))
        val again = levelling.Leveller(pl)
        again.observe(26, -44.0, null, 0.0)
        assertEqual(Triple(again.base, again.gain, again.albumKey), Triple(-40.0, -4.0, null))
    }

    @Test fun test_right_after_a_change_a_jump_too_large_to_be_a_gain_is_not_taken() {
        pl.playTracks(listOf(1L), 0)
        lev.observe(26, 0.0, A1, 1.0)  // 40 dB above the listener's volume
        assertEqual(Pair(lev.base, lev.gain), Pair(-40.0, -4.0))
    }

    @Test fun test_a_reading_whose_difference_cannot_be_a_gain_keeps_the_gain_wanted() {
        patch(renderers, "stepForDb", returnValue = 26) { patch(renderers, "dbAtStep", returnValue = 10.0) {
            lev._apply(-4.0, A1)
        } }
        assertEqual(lev.gain, -4.0)
    }

    @Test fun test_turned_off_before_the_volume_is_known_sends_nothing() {
        lev.base = null; lev.gain = -4.0
        dev.calls.clear()
        lev.turnedOff()
        assertEqual(Pair(dev.calls, lev.gain), Pair(listOf<Any?>(), 0.0))
    }
}
