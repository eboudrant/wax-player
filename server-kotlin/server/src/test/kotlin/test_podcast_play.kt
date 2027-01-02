/** An episode is played and its place is kept (server/player.py, server/podcasts.py): a scripted device, an invented podcast, a pretend internet. */
package test_podcast_play

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.UpnpError
import server.upnp.device.hms
import test_outward.Pretend
import test_player_logic.ScriptedRenderer
import testing.*

val CASES = json.loads((Path(__test__).parents[1] / "shared/cases/podcasts.json").readText())
val LENGTH = 3600


open class EpisodeTest : test_podcastrelay.Publisher() {
    lateinit var dev: ScriptedRenderer
    lateinit var sought: SharedList<String>
    @Volatile lateinit var pl: player.Player
    @Volatile var meta = ""
    override fun setUp() {
        super.setUp()
        dev = ScriptedRenderer()
        sought = sharedList()
        val real = dev.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Seek") {
                sought.add(args.toMap()["Target"] as String)
                val (h, m, s) = (args.toMap()["Target"] as String).split(":")
                dev.rel = int(h) * 3600 + int(m) * 60 + int(float(s))
            }
            if (action == "SetAVTransportURI") {
                meta = args.toMap()["CurrentURIMetaData"] as String
            }
            val out = real(serviceType, action, args) as MutableMap<String, String>
            if (action == "GetPositionInfo") {
                out["RelTime"] = hms(dev.rel.toDouble()); out["TrackDuration"] = hms(dev.dur.toDouble())
            }
            return out
        }

        dev.call = ::call
        streammagic._known[dev.udn] = false
        for ((obj, name, value) in listOf(
            Triple(config, "PUBLIC_HOST", "127.0.0.1"),
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"),
            Triple(player, "POLL_SECONDS", 3600.0),
            Triple(player, "_zones", sharedMap<String, player.Player>()),
        )) {
            val p = patcher(obj, name, value)
            p.start()
            addCleanup { p.stop() }
        }
        renderers.saveSettings("podcasts" to true)
        renderers._lock.hold {
            renderers._devices[dev.udn] = dev
        }
        addCleanup { renderers._devices.pop(dev.udn, null) }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play", "SetNextAVTransportURI")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in listOf(1, 2)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        pl = aPlayer()
    }

    open fun aPlayer(queueFile: Path? = null): player.Player {
        val pl = player.Player(queueFile = queueFile, poll = false, udn = dev.udn)
        pl.device = dev
        return pl
    }

    /** No publisher is asked, and what follows from its answer is done. */
    open fun answered(): Boolean {
        pl.lock.hold {
            return pl._asking == null
        }
    }

    open fun poll(transport: String, rel: Int, dur: Int = LENGTH): Dict {
        dev.transport = transport; dev.rel = rel; dev.dur = dur
        pl._poll()
        return pl.state()
    }

    /** The last time a place was kept is so long ago. */
    open fun later(seconds: Int = 31) {
        pl.lock.hold {
            pl._spotKept -= seconds
        }
    }

    open fun place(who: String = "main"): Pair<Any?, Any?>? {
        val rows = database.query("SELECT position, played FROM u.podcast_places WHERE profile = ? AND episode = 1", who)
        return if (rows.isNotEmpty()) Pair(rows[0]["position"], rows[0]["played"]) else null
    }

    open fun put(position: Int, played: Int = 0, who: String = "main") {
        database.lock().hold {
            database.conn().execute("INSERT OR REPLACE INTO u.podcast_places (profile, episode, position, played, changed) VALUES (?, 1, ?, ?, ?)",
                                    who, position, played, time.time() - 100)
            database.conn().commit()
        }
    }

    open fun until(what: () -> Any?) {
        val end = time.monotonic() + 5
        while (!truthy(what()) && time.monotonic() < end) {
            time.sleep(0.02)
        }
        assertTrue(what())
    }

    // ── the rules ──

    @Test fun test_the_shared_rules() {
        for (c in CASES["over"]) {
            assertEqual(podcasts.over(float(c["position"]), float(c["duration"])), c["over"], c["name"])
        }
        for (c in CASES["goes_on_at"]) {
            assertEqual(podcasts.goesOnAt(float(c["position"]), c["played"] as Boolean), c["at"], c["name"])
        }
    }

    // ── what the device and the page are told ──

    @Test fun test_it_plays_like_a_track() {
        pl.playTracks(listOf(1L, 2L))
        val s = pl.playEpisode(number)
        assertEqual(
            listOf(s["queue_length"], s["has_next"], s["track"]["kind"], s["track"]["id"], s["track"]["liked"]), listOf(1, false, "episode", number, false),
        )
        assertTrue(dev.uri.startsWith("http://127.0.0.1:${config.HTTP_PORT}/media/$number.mp3?e="))
        assertIn("audio/mpeg:DLNA.ORG_OP=01", meta)
        assertNotIn("files.example", meta + json.dumps(s) + json.dumps(pl.queueView()))
        val shown = pl.queueView()["items"][0]
        assertEqual(Triple(shown["kind"], shown["album_id"], shown["by"]), Triple("episode", 0, "main"))
    }

    @Test fun test_its_kind_is_by_its_bytes() {
        sound = b("\u0000\u0000\u0000 ftypM4A ") + sound.cut(12)
        pl.playEpisode(number)
        assertIn(".m4a?e=", dev.uri)
        assertIn("audio/mp4", meta)
    }

    @Test fun test_one_that_cannot_be_had_leaves_the_music() {
        pl.playTracks(listOf(1L, 2L))
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(500) }
        assertRaises<UpnpError> {
            pl.playEpisode(number)
        }
        assertEqual(Pair(pl.state()["track"]["id"], pl.state()["queue_length"]), Pair(1, 2))
    }

    @Test fun test_no_program_gets_it_and_nothing_of_music_is_written() {
        patch(subprocess, "Popen", sideEffect = AssertionError("a program was started")) {
            pl.playEpisode(number)
            for (at in 0 until 400 step 40) {
                poll("PLAYING", at)
                pl._lastPoll -= 40.0
            }
        }
        assertIsNone(database.getTrack(number))
        for (table in listOf("plays", "listens")) {
            assertEqual(database.query("SELECT 1 FROM u.$table  /* every profile */"), listOf<Any?>())
        }
    }

    // ── the place ──

    @Test fun test_its_place_is_kept_now_and_then() {
        pl.playEpisode(number)
        poll("PLAYING", 20)
        assertIsNone(place())
        later()
        poll("PLAYING", 31)
        assertEqual(place(), Pair(31, 0))
        poll("PLAYING", 40)
        assertEqual(place(), Pair(31, 0))
        poll("PAUSED_PLAYBACK", 41)
        assertEqual(place(), Pair(40, 0))
        assertEqual(podcasts.listing().dict("go_on")["position"], 40)
    }

    @Test fun test_it_is_kept_when_something_else_plays_or_the_server_stops() {
        for (name in listOf("play", "end", "keep_places", "_hand_over", "_gone")) {
            val leaves = mapOf<String, () -> Any?>(
                "play" to { pl.playTracks(listOf(1L)) }, "keep_places" to { player.keepPlaces() }, "end" to { pl.end() }, "_hand_over" to { pl._handOver() },
                "_gone" to { pl._gone() },
            ).getValue(name)
            put(0)
            pl = aPlayer()
            player._zones[dev.udn] = pl
            pl.playEpisode(number, fromStart = true)
            poll("PLAYING", 500)
            leaves()
            assertEqual(place(), Pair(500, 0), name)
        }
    }

    @Test fun test_play_goes_on_at_the_place() {
        put(1800)
        pl.playEpisode(number)
        poll("PLAYING", 0)
        poll("PAUSED_PLAYBACK", 0)
        assertEqual(place(), Pair(1800, 0), "not there yet: the place stays")
        poll("PLAYING", 1)
        until({ sought })
        assertEqual(sought, listOf("0:29:55"))
        until({ eq(place(), Pair(1795, 0)) })  // the look at the device after it
        later()
        poll("PLAYING", 1797)
        assertEqual(place(), Pair(1797, 0))
    }

    @Test fun test_from_the_start() {
        for (place in listOf(Pair(1800, 0), Pair(0, 1))) {
            put(place.first, place.second)
            pl.playEpisode(number, fromStart = place.second == 0)
            assertIsNone(pl._goesOn)
        }
    }

    @Test fun test_a_queue_that_comes_to_an_episode_begins_it_at_its_place() {
        put(1800)
        pl.playTracks(listOf(1L))
        pl.queue.addAll(player._entries(listOf(number)))
        poll("PLAYING", 197, 200)
        assertNotIn("SetNextAVTransportURI", dev.calls)
        poll("STOPPED", 0, 200)
        until({ answered() })
        assertEqual(Pair(pl.index, pl._goesOn[1]), Pair(1, 1795))
    }

    @Test fun test_the_last_minute_is_the_end() {
        pl.playEpisode(number)
        later()
        poll("PLAYING", 3541)
        assertEqual(place(), Pair(0, 1))
        pl.seek(600.0)
        poll("PLAYING", 600)
        assertEqual(place(), Pair(600, 0), "gone back: not over after all")
    }

    @Test fun test_music_stops_after_it_also_when_it_repeats() {
        for (mode in listOf("all", "one")) {
            pl.repeat = mode
            pl.playEpisode(number, fromStart = true)
            assertFalse(pl.state()["has_next"])
            poll("PLAYING", LENGTH - 2)
            val starts = dev.calls.count { it == "Play" }
            poll("STOPPED", 0)
            assertEqual(Triple(dev.calls.count { it == "Play" }, pl.ended, place()), Triple(starts, true, Pair(0, 1)))
        }
    }

    @Test fun test_what_is_said_by_hand_while_it_plays_holds() {
        pl.playEpisode(number)
        poll("PLAYING", 100)
        podcasts.mark(number, true)
        later()
        poll("PLAYING", 140)
        assertEqual(place(), Pair(0, 1))
        pl.playEpisode(number)
        later()
        poll("PLAYING", 40)
        assertEqual(place(), Pair(40, 0), "played once more")
    }

    @Test fun test_a_jump_is_kept_soon_also_while_it_is_paused() {
        pl.playEpisode(number)
        poll("PLAYING", 100)
        pl.jumpBy(300.0)
        poll("PLAYING", 401)
        assertGreaterEqual(place()[0], 400)
        poll("PAUSED_PLAYBACK", 401)
        pl.seek(1000.0)
        poll("PAUSED_PLAYBACK", 1000)
        assertEqual(place(), Pair(1000, 0))
    }

    @Test fun test_nothing_is_kept_in_private() {
        profiles.keep("incognito", true, "main")
        pl.playEpisode(number)
        for (at in listOf(10, 50, 90)) {
            later()
            poll("PLAYING", at)
        }
        poll("PAUSED_PLAYBACK", 90)
        assertIsNone(place())
    }

    @Test fun test_it_was_heard_until_private_began() {
        pl.playEpisode(number)
        poll("PLAYING", 77)
        pl.setIncognito(true)
        later()
        poll("PLAYING", 200)
        poll("PAUSED_PLAYBACK", 200)
        assertEqual(place(), Pair(77, 0))
    }

    // ── its outline (server/episodewave.py) ──

    open fun longAgo() {
        val from = pl._outlineFrom
        if (from != null) {
            pl._outlineFrom = Pair(from.first, time.monotonic() - 31)
        }
    }

    @Test fun test_an_outline_is_asked_for_after_a_while() {
        for ((outside, private, wanted) in listOf(Triple(false, false, true), Triple(true, false, false), Triple(false, true, false))) {
            profiles.keep("incognito", private, "main")
            pl = aPlayer()
            pl.outside = outside
            patch(episodewave, "want") { want ->
                pl.playEpisode(number)
                poll("PLAYING", 1)
                poll("PLAYING", 2)
                want.assertNotCalled()
                longAgo()
                poll("PAUSED_PLAYBACK", 2)
                poll("PLAYING", 3)
                want.assertNotCalled()  // a pause does not count
                longAgo()
                want.sideEffect = sqlite3.OperationalError("disk")  // and the music goes on
                poll("PLAYING", 32)
                assertEqual(want.callArgsList, if (wanted) listOf(testing.call(number, "main")) else listOf<Any?>())
            }
            val track = pl.state()["track"]
            assertEqual(Triple(track["waveform"], track["meters"], track["meters_coming"]), Triple(false, false, wanted))
        }
    }

    /** Sent by /api/events at the next look: nothing to the one who has none. */
    @Test fun test_the_state_tells_who_has_marks_that_they_changed() {
        val robin = profiles.add("Robin")
        pl.playEpisode(number)
        poll("PLAYING", 1)

        fun state(who: String): Dict {
            profiles.use(who) {
                return pl.state()
            }
        }

        val before = listOf("main", robin).associate { who -> who to state(who) }
        assertEqual(before.values.map { s -> s["track"]["marks_turn"] }, listOf(0, 0))
        podcastmarks.change(dictOf("id" to "a".repeat(32), "episode" to number, "position" to 5))
        assertNotEqual(events._still(state("main")), events._still(before.getValue("main")))
        assertEqual(events._still(state(robin)), events._still(before.getValue(robin)))
    }

    /** Only Kotlin has this test: a whole number stays one in the answer, where Python has the track's own. */
    @Test fun test_a_length_that_the_device_does_not_say_is_the_episodes_own_number() {
        pl.playEpisode(number)
        val own = podcasts.episode(number)!!["duration"]
        fun said(s: Dict) = json.dumps(s.dict("track")["duration"])
        assertEqual(said(poll("PLAYING", 10, 0)), json.dumps(own))
        assertEqual(said(poll("PLAYING", 11, 1800)), "1800.0")  // the device's own word, as a time is read
        assertEqual(said(poll("PLAYING", 12, 0)), json.dumps(own))
    }

    /** Half a minute without a pause, at home and away, never in private. At home its podcast is also tried again (server/episodeahead.py). */
    @Test fun test_the_day_somebody_listened() {
        for ((how, times) in listOf(Pair(Pair(false, true), Pair(0, 0)), Pair(Pair(true, false), Pair(1, 0)), Pair(Pair(false, false), Pair(1, 1)))) {
            val (outside, private) = how; val (heard, again) = times
            subTest("outside" to outside, "private" to private) {
                database.lock().hold {
                    database.conn().execute("DELETE FROM u.podcast_heard /* every profile */")
                }
                profiles.keep("incognito", private, "main")
                pl = aPlayer()
                pl.outside = outside
                patch(episodewave, "want") { patch(episodeahead, "played") { played -> patch(episodewave, "saw") { saw ->
                    pl.playEpisode(number)
                    poll("PLAYING", 1)
                    assertEqual(this.heard(), listOf<Any?>())
                    patch(player, "_zones", mutableMapOf(dev.udn to pl)) {
                        assertTrue(player.inUse())
                        assertEqual(player.heardOpenly(number), !outside && !private)
                    }
                    for (at in listOf(32, 33, 34)) {
                        longAgo()
                        poll("PLAYING", at)
                    }
                    assertEqual(this.heard(), listOf(dictOf("profile" to "main", "podcast" to 1, "day" to podcasts.day(time.time()))) * heard)
                    assertEqual(played.callArgsList, listOf(testing.call(number)) * again, "once")
                    assertEqual(saw.callArgsList, listOf(testing.call(number)) * heard, "what its file is, for all who follow it")
                } } }
            }
        }
    }

    open fun heard(): List<Any?> {
        return database.query("SELECT * FROM u.podcast_heard /* every profile */")
    }

    // ── heard elsewhere meanwhile ──

    /** Somewhere else this person got there, so long ago: told by a client, or in another room. */
    open fun elsewhere(position: Int, played: Int = 0, ago: Double = 0.0) {
        time.sleep(0.01)  // later than what was kept just now
        database.lock().hold {
            database.conn().execute("INSERT OR REPLACE INTO u.podcast_places (profile, episode, position, played, changed) VALUES ('main', 1, ?, ?, ?)",
                                    position, played, time.time() - ago)
            database.conn().commit()
        }
        time.sleep(0.01)
    }

    open fun pausedAt(position: Int) {
        pl.playEpisode(number, fromStart = true)
        poll("PLAYING", position)
        poll("PAUSED_PLAYBACK", position)
        assertEqual(place(), Pair(position, 0))
    }

    @Test fun test_play_after_a_pause_goes_on_where_somebody_got_elsewhere() {
        pausedAt(1200)
        elsewhere(3000)
        later()
        poll("PAUSED_PLAYBACK", 1200)
        assertEqual(place(), Pair(3000, 0))
        pl.resume()
        poll("PLAYING", 0)
        until({ sought })
        assertEqual(sought, listOf("0:49:55"))
        until({ eq(place(), Pair(2995, 0)) })
    }

    @Test fun test_play_after_a_pause_with_nothing_new_is_a_plain_play() {
        pausedAt(1200)
        val starts = dev.calls.count { it == "SetAVTransportURI" }
        pl.resume()
        poll("PLAYING", 1201)
        assertEqual(Triple(dev.calls.count { it == "SetAVTransportURI" }, sought, pl._goesOn), Triple(starts, listOf<Any?>(), null))
    }

    @Test fun test_played_elsewhere_and_heard_on_here() {
        pausedAt(1200)
        elsewhere(0, 1)
        pl.resume()
        later()
        poll("PLAYING", 1240)
        assertEqual(Pair(sought, place()), Pair(listOf<Any?>(), Pair(1240, 0)))
    }

    @Test fun test_a_device_that_slept_meanwhile() {
        for ((there, begins) in listOf(Pair<Int?, Int>(3000, 2995), Pair<Int?, Int>(null, 1200))) {
            pl = aPlayer()
            pausedAt(1200)
            pl.lock.hold {
                pl._slept = Pair(pl.queue[0].entry, 1200.0)
                pl.position = 0.0
            }
            if (there != null) {
                elsewhere(there)
            }
            patch(pl, "_wakeFor", { _: Int, _: Boolean -> true }) {
                pl.resume()
            }
            assertEqual(pl._goesOn[1], begins)
            pl._started += 1  // its thread ends
        }
    }

    @Test fun test_another_person_goes_on_where_the_one_it_played_for_got() {
        val robin = profiles.add("Robin")
        for (slept in listOf(true, false)) {
            pl = aPlayer()
            put(0)
            pausedAt(1200)
            pl.lock.hold {
                if (slept) {
                    pl._slept = Pair(pl.queue[0].entry, 1200.0); pl.position = 0.0
                }
            }
            elsewhere(3000)
            patch(pl, "_wakeFor", { _: Int, _: Boolean -> slept }) { patch(profiles, "current", { robin }) {
                pl.resume()
            } }
            assertEqual(pl._goesOn[1], 2995)
            pl._started += 1
        }
    }

    @Test fun test_a_refused_play_changes_nothing() {
        val robin = profiles.add("Robin")
        pausedAt(1200)
        elsewhere(3000)
        pl._pausedAt = time.time() - player.PAUSE_ENDS_LISTEN - 1
        patch(dev, "call", sideEffect = UpnpError("no answer")) { patch(profiles, "current", { robin }) {
            assertRaises<UpnpError> { pl.resume() }
        } }
        assertEqual(Triple(pl.queue.map { e -> e.by }, place(), place(robin)), Triple(listOf("main"), Pair(3000, 0), null))
        pl.resume()
        assertEqual(pl._goesOn[1], 2995, "asked once more, it goes on there")
        pl._started += 1
    }

    @Test fun test_moved_while_it_was_paused_after_the_server_started() {
        pausedAt(1200)
        val queue = pl.queue; val index = pl.index
        pl = aPlayer()
        pl.queue = queue; pl.index = index
        poll("PAUSED_PLAYBACK", 1200)
        pl.seek(2500.0)
        poll("PAUSED_PLAYBACK", 2500)
        val starts = dev.calls.count { it == "SetAVTransportURI" }
        pl.resume()
        assertEqual(Pair(dev.calls.count { it == "SetAVTransportURI" }, pl._goesOn), Pair(starts, null))
        elsewhere(3000)
        poll("PAUSED_PLAYBACK", 2500)
        pl.resume()
        assertEqual(pl._goesOn[1], 2995, "said since the start")
        pl._started += 1
    }

    @Test fun test_played_by_hand_stays_over_a_start_and_a_pause() {
        pl.playEpisode(number)
        poll("PLAYING", 1000)
        podcasts.mark(number, true)
        val queue = pl.queue; val index = pl.index
        pl = aPlayer()
        pl.queue = queue; pl.index = index
        for ((state, at) in listOf(Pair("PLAYING", 1100), Pair("PLAYING", 1105), Pair("PAUSED_PLAYBACK", 1105))) {
            poll(state, at)
        }
        assertEqual(place(), Pair(0, 1))
    }

    @Test fun test_what_a_silent_device_said_long_ago_is_not_the_last_word() {
        for (name in listOf("play", "keep_places", "_gone")) {
            val leaves = mapOf<String, () -> Any?>(
                "play" to { pl.playTracks(listOf(1L)) }, "keep_places" to { player.keepPlaces() }, "end" to { pl.end() }, "_hand_over" to { pl._handOver() },
                "_gone" to { pl._gone() },
            ).getValue(name)
            put(0)
            pl = aPlayer()
            player._zones[dev.udn] = pl
            pl.playEpisode(number, fromStart = true)
            poll("PLAYING", 1000)
            elsewhere(3000)
            leaves()
            assertEqual(place(), Pair(3000, 0), name)
        }
    }

    @Test fun test_a_page_that_went_silent() {
        val dev = browser.register("clientclient1", "x")
        addCleanup { renderers._devices.pop(dev.udn, null) }
        pl = player.Player(poll = false, udn = dev.udn)
        pl.device = dev
        dev.sync("tab", dictOf(), claim = true)
        pl.playEpisode(number, fromStart = true)
        dev.sync("tab", dictOf("cmd" to dev.cmd, "uri" to dev.uri, "state" to "PLAYING", "position" to 1000, "duration" to LENGTH))
        pl.pollOnce()
        val real = original(time, "time"); val start = time.time(); var off = 0
        patch(time, "time", { real() as Double + off }) {
            for (n in 5 until 100 step 5) {
                off = n
                pl.pollOnce()
            }
            val changed = database.query("SELECT changed FROM u.podcast_places WHERE profile = 'main'")[0]["changed"]
            assertLess(changed, start + 1, "when it said so, not when it was written")
            elsewhere(1050, ago = 45.0)
            for (n in 100 until 300 step 5) {
                off = n
                pl.pollOnce()
            }
        }
        assertEqual(place(), Pair(1050, 0))
    }

    @Test fun test_a_clock_that_was_set_back() {
        elsewhere(3000, ago = -7200.0)
        assertTrue(podcasts.keepPlace(number, "main", 50.0, LENGTH.toDouble(), 0.0))
        assertEqual(place(), Pair(50, 0))
    }

    @Test fun test_numbers_that_are_none() {
        for ((position, duration) in listOf(Pair(float("nan"), 10.0), Pair(5.0, float("inf")))) {
            assertFalse(podcasts.keepPlace(number, "main", position, duration, 0.0))
        }
        assertIsNone(place())
    }

    @Test fun test_a_length_the_feed_did_not_say() {
        val said = podcasts.episode(number)["duration"]
        podcasts.keepPlace(number, "main", 5.0, 1234.6, 0.0)
        assertEqual(podcasts.episode(number)["duration"], said or { 1234 })
        database.conn().execute("UPDATE u.podcast_episodes SET duration = 0")
        podcasts.keepPlace(number, "main", 6.0, 1234.6, 0.0)
        assertEqual(podcasts.episode(number)["duration"], 1234)
    }

    /** So much time has gone by since the last look. */
    open fun hears(seconds: Int) {
        pl._startedAt -= seconds
        pl._spotKept -= seconds
        pl._ledAt -= seconds
    }

    open fun refuses(times: Int): SharedList<Int> {
        val real = dev.call; val left = sharedList(times)

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Seek" && left[0] != 0) {
                left[0] = left[0] - 1
                throw UpnpError("not now")
            }
            return real(serviceType, action, args)
        }

        dev.call = ::call
        return left
    }

    @Test fun test_one_that_refuses_to_go_there_is_sent_again() {
        put(1800)
        val left = refuses(1)
        pl.playEpisode(number)
        poll("PLAYING", 0)
        until({ left[0] == 0 && pl._goesOn == null })
        hears(40)
        poll("PLAYING", 40)
        assertEqual(place(), Pair(1800, 0))
        until({ eq(sought, listOf("0:29:55")) })
    }

    @Test fun test_one_that_never_goes_there_keeps_its_place_until_somebody_moves_it() {
        put(1800)
        val left = refuses(99)
        pl.playEpisode(number)
        for (at in 0 until 300 step 40) {
            poll("PLAYING", at)
            until({ pl._goesOn == null })
            hears(40)
        }
        poll("PAUSED_PLAYBACK", 300)
        assertEqual(Pair(place(), 99 - left[0]), Pair(Pair(1800, 0), 1 + player.LED_MOST))
        left[0] = 0
        pl.seek(60.0)
        hears(40)
        poll("PLAYING", 61)
        assertEqual(place(), Pair(61, 0))
    }

    @Test fun test_taken_elsewhere_or_asleep_before_it_got_there() {
        for (way in listOf("elsewhere", "asleep")) {
            put(1800)
            pl = aPlayer()
            val left = refuses(1)
            pl.playEpisode(number)
            poll("PLAYING", 8)
            until({ left[0] == 0 && pl._goesOn == null })
            poll("PLAYING", 9)
            if (way == "elsewhere") {
                val there = aPlayer()
                there._takeOver(pl._handOver())
                assertEqual(pl._leadsTo, 0, "over here")
                pl = there
            } else {
                pl._slept = Pair(pl.queue[0].entry, pl.goesOnFrom())
                pl.standby = false; pl.transport = "STOPPED"
                pl.resume()
            }
            assertEqual(pl._leadsTo, 1795, way)
            pl._started += 1  // its thread ends
        }
    }

    /** Each says that no look sends it back meanwhile. The last one that ends must not say so for good. */
    @Test fun test_two_seeks_at_once_leave_the_wait_for_the_next() {
        val real = dev.call; val gates = mutableMapOf(600 to threading.Event(), 900 to threading.Event())
        val there = gates.keys.associateWith { threading.Event() }

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Seek") {
                val (h, m, s) = (args.toMap()["Target"] as String).split(":")
                val at = int(h) * 3600 + int(m) * 60 + int(s)
                there.getValue(at).set()
                gates.getValue(at).wait(5)
            }
            return real(serviceType, action, args)
        }

        pl.playEpisode(number)
        poll("PLAYING", 100)
        dev.call = ::call
        val both = gates.keys.map { at -> threading.Thread(target = { pl._seekTo(at.toDouble()) }) }
        for ((thread, at) in both.zip(gates.keys)) {
            thread.start()
            there.getValue(at).wait(5)
        }
        for ((thread, at) in both.zip(gates.keys)) {
            gates.getValue(at).set()
            thread.join(5)
        }
        assertLessEqual(pl._ledAt, time.time())
    }

    @Test fun test_a_tap_is_the_last_word_while_the_device_is_told() {
        put(1800)
        val left = refuses(1)
        pl.playEpisode(number)
        poll("PLAYING", 0)
        until({ left[0] == 0 && pl._goesOn == null })
        hears(40)
        val real = dev.call

        fun call(serviceType: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Seek") {
                poll("PLAYING", 12)
                assertIsNone(pl._goesOn)
            }
            return real(serviceType, action, args)
        }

        dev.call = ::call
        pl.seek(60.0)
        assertEqual(Pair(sought, pl._leadsTo), Pair(listOf("0:01:00"), 0))
        assertEqual(place()[0], 60)
    }

    @Test fun test_paused_before_it_began() {
        put(1800)
        pl.playEpisode(number)
        poll("TRANSITIONING", 0)
        pl._goesOn!![0] = -1  // it waited for long, and gave up
        until({ pl._goesOn == null })
        poll("PAUSED_PLAYBACK", 0)
        hears(60)
        poll("PLAYING", 1)
        assertEqual(place(), Pair(1800, 0))
        until({ eq(sought, listOf("0:29:55")) })
    }

    @Test fun test_from_the_start_also_when_a_pause_holds_it() {
        put(1800)
        for ((at, first) in listOf(Pair<Double?, Int?>(null, 1795), Pair<Double?, Int?>(0.0, null))) {
            pl.queue = player._entries(listOf(number)).toMutableList()
            pl._standReady(0, at)
            pl.resume()
            until({ answered() })
            assertEqual(pl._goesOn?.get(1), first)
            pl._goesOn = null
        }
    }

    @Test fun test_a_full_disk_does_not_stop_the_music() {
        pl.playEpisode(number)
        poll("PLAYING", 100)
        patch(podcasts, "keepPlace", sideEffect = sqlite3.OperationalError("disk is full")) {
            pl.playTracks(listOf(1L))
        }
        assertEqual(pl.state()["track"]["id"], 1)
    }

    // ── whose it is ──

    @Test fun test_who_goes_on_with_what_another_one_stopped() {
        val other = profiles.add("Bo", null)
        put(1800)
        pl.queue = player._entries(listOf(number)).toMutableList(); pl.index = 0; pl.transport = "STOPPED"
        profiles.use(other) {
            pl.resume()
        }
        until({ answered() })
        val here = pl.queue[0]
        assertEqual(Triple(pl._goesOn[1], here.by, here.ear), Triple(1795, "main", other), "who does not follow it leaves nothing")
        pl.transport = "STOPPED"
        pl.resume()
        assertEqual(Pair(here.by, here.ear), Pair("main", ""))
    }

    @Test fun test_only_who_follows_it_plays_it_and_has_a_place() {
        val other = profiles.add("Bo", null)
        profiles.use(other) { assertRaises<podcasts.NotHere> {
            pl.playEpisode(number)
        } }
        assertFalse(podcasts.keepPlace(number, other, 50.0, 100.0, 0.0))
        assertIsNone(place(other))
        podcasts.remove(1)
        assertFalse(podcasts.keepPlace(number, "main", 50.0, 100.0, 0.0))
    }

    @Test fun test_the_request() {
        patch(player, "zoneFor", { pl }) {
            fun said(vararg body: Pair<String, Any?>): Int {
                return ask(home, "POST", "/api/player/play", json.dumps(dictOf(*body)), "X_Wax_Client" to "c1", "Content_Type" to "application/json").first
            }

            assertEqual(said("episode" to number), 200)
            for (wrong in listOf(number + 1, 1, true, "1", null, 1.5)) {
                assertEqual(said("episode" to wrong), 404, wrong)
            }
        }
    }

    // ── a restart ──

    @Test fun test_a_saved_queue() {
        val kept = root / "queue.json"
        pl = aPlayer(kept)
        pl.playTracks(listOf(1L))
        pl.queue.addAll(player._entries(listOf(number)))
        pl.version += 1
        pl._saveQueue()
        assertEqual(aPlayer(kept).queue.map { e -> e.track }, listOf(1, number))
        val again = aPlayer(kept)
        again.queue[1].kind = "audio/mp4"
        again.version += 1
        again._saveQueue()
        podcastrelay._known.clear()
        assertIn(".m4a?e=", aPlayer(kept)._item(1)[0], "the address that a device has")
        patch(podcasts, "isOne", { _: Long -> false }) {  // as an older server reads it
            val paths = json.loads(kept.readText())["paths"] as List<String>
            assertEqual(database.trackIdsByPath(paths, since = 1.0).values.toList(), listOf(1))
        }
        database.conn().execute("DELETE FROM u.podcast_episodes")
        assertEqual(aPlayer(kept).queue.map { e -> e.track }, listOf(1))
    }

    /** A queue as it was kept, and the server just started: it stands at the episode, whose place is 298. */
    open fun started(vararg tracks: Number, index: Int = 0) {
        val kept = root / "queue.json"
        pl = aPlayer(kept)
        pl.queue = player._entries(if (tracks.isEmpty()) listOf(number) else tracks.map { n -> n.toLong() }).toMutableList(); pl.index = index
        for (e in pl.queue) {
            e.kind = if (podcasts.isOne(e.track)) "audio/mpeg" else ""
        }
        pl.version += 1
        pl._saveQueue()
        put(298)
        pl = aPlayer(kept)
        dev.uri = ""; dev.transport = "STOPPED"; dev.rel = 0
        dev.calls.clear()
        sought.clear()
    }

    open fun did(): List<String> {
        return dev.calls.filter { c -> c in listOf("SetAVTransportURI", "Play", "Seek") }
    }

    /** The server starts, and the device has nothing of ours: where it goes on is shown, five seconds before its place as always. */
    @Test fun test_its_place_is_shown_before_play() {
        started()
        assertEqual(pl.state()["position"], 293)
        dev.uri = pl._item(0).first
        assertEqual(poll("PAUSED_PLAYBACK", 0)["position"], 0, "Play alone goes on from there")
        for ((transport, ours) in listOf(Pair("STOPPED", true), Pair("NO_MEDIA_PRESENT", false), Pair("STOPPED", false))) {
            dev.uri = if (ours) pl._item(0).first else ""
            assertEqual(poll(transport, 0)["position"], 293, transport)
        }
        assertEqual(pl.position, 0, "only shown")
        put(1200)  // listened to elsewhere meanwhile
        assertEqual(pl.state()["position"], 1195)
        patchDict(player._zones, mapOf(dev.udn to pl)) {
            player.keepPlaces()
        }
        assertEqual(place(), Pair(1200, 0))
        pl.resume()
        until({ answered() })
        poll("PLAYING", 1)
        until({ sought })
        assertEqual(sought, listOf(hms(1195.0)), "Play goes where it is now, not where it was at the start")
    }

    /** It has forgotten our episode, and still says that it is paused in it, some with a position: Play wakes it, and goes to the place. */
    @Test fun test_its_place_is_shown_while_the_device_sleeps() {
        val real = original(streammagic, "zone")
        for (says in listOf(0, 310)) {
            started()
            dev.uri = pl._item(0).first
            patch(streammagic, "zone", { dev: server.upnp.device.Device -> dictOf(*(real(dev) as Dict).pairs, "standby" to true) }) {
                assertEqual(poll("PAUSED_PLAYBACK", says)["position"], 293)
            }
            assertTrue(pl.standby)
            assertEqual(poll("PAUSED_PLAYBACK", says)["position"], 293, "just awake")
        }
    }

    @Test fun test_the_device_knows_better_than_what_is_shown() {
        for (transport in listOf("PLAYING", "PAUSED_PLAYBACK")) {
            started()
            dev.uri = pl._item(0).first
            assertEqual(poll(transport, 320)["position"], 320)
            assertEqual(poll("PAUSED_PLAYBACK", 0)["position"], 0, "its beginning, since")
        }
        started(number, 1)  // it went on by itself, and was paused there
        dev.uri = pl._item(1).first
        val s = poll("PAUSED_PLAYBACK", 50, 200)
        assertEqual(Pair(s["index"], s["position"]), Pair(1, 50))
    }

    @Test fun test_what_is_shown_changes_no_command() {
        started(1, number, index = 1)
        poll("STOPPED", 0)
        pl.previous()
        assertEqual(Pair(pl.index, did()), Pair(0, listOf("SetAVTransportURI", "Play")), "Back: the song before, not the beginning of what never began")
        started()
        dev.uri = "http://radio.example/live"
        val s = poll("PAUSED_PLAYBACK", 77)
        assertEqual(Pair(s["external"], s["position"]), Pair(true, 77))
        pl.resume()
        assertEqual(did(), listOf("Play"), "Play is for the other source that it has on")
    }

    @Test fun test_a_song_and_a_queue_at_its_end_show_their_beginning() {
        started(1)
        assertEqual(pl.state()["position"], 0)
        started()
        pl.ended = true
        assertEqual(pl.state()["position"], 0)
    }

    @Test fun test_played_by_hand_also_after_a_restart() {
        pl.playEpisode(number)
        poll("PLAYING", 100)
        podcasts.mark(number, true)
        val was = pl; pl = aPlayer()
        pl.queue = was.queue; pl.index = 0
        poll("PLAYING", 140)
        poll("PAUSED_PLAYBACK", 141)
        assertEqual(place(), Pair(0, 1))
    }

    /** It began long ago, and its place was kept a moment ago. */
    @Test fun test_a_page_goes_on_after_a_restart() {
        for ((state, after) in listOf(Pair("TRANSITIONING", listOf(number)), Pair("ENDED", listOf(number, 1L)))) {
            put(900)
            val dev = browser.BrowserDevice("browser:abcdefgh", "Browser")
            val pl = player.Player(poll = false, udn = dev.udn)
            pl.queue = player._entries(longs(after)).toMutableList(); pl.index = 0; pl._keptAt = time.time() - 2500
            pl.device = dev
            val uri = pl._item(0).first
            val report = dictOf("uri" to uri, "state" to state, "position" to 900, "duration" to LENGTH, "seq" to 1)
            val word = patch(podcasts, "heardAt", { time.time() - 20 }) { patch(browser, "counters", { _: Dict -> Triple(1, 1, 1) }) {
                patch(dev, "call", returnValue = mutableMapOf<String, String>()) { patch(dev, "takeWord", returnValue = true) { word ->
                    assertTrue(pl.goesOn(dev, "tab", report), state)
                    word
                } }
            } }
            assertTrue(word.callArgs.args[3], "it sounds again")
            assertEqual(place(), if (state == "ENDED") Pair(0, 1) else Pair(900, 0))
            assertEqual(Pair(pl.index, pl.error), Pair(int(state == "ENDED"), ""))
        }
    }

    @Test fun test_a_page_that_says_the_end_of_an_episode_that_was_over() {
        val dev = browser.BrowserDevice("browser:abcdefgh", "Browser")
        val pl = player.Player(poll = false, udn = dev.udn)
        pl.queue = player._entries(listOf(number)).toMutableList(); pl.index = 0; pl._keptAt = time.time(); pl.device = dev; pl.ended = true
        val report = dictOf("uri" to pl._item(0).first, "state" to "ENDED", "position" to 900, "duration" to LENGTH)
        patch(browser, "counters", { _: Dict -> Triple(1, 1, 1) }) { patch(dev, "call", returnValue = mutableMapOf<String, String>()) {
            assertFalse(pl.goesOn(dev, "tab", report), "nothing goes on, and nothing goes wrong")
        } }
    }

    /** Its device was forgotten meanwhile, the player is still here: what was heard last counts, not what was kept last. */
    @Test fun test_a_browser_that_comes_back_goes_on_at_the_place() {
        val page = dictOf("uri" to "", "state" to "STOPPED", "position" to 0, "duration" to LENGTH, "cmd" to 0)
        var dev = browser.BrowserDevice("abcdefgh12345678", "Browser")
        dev.sync("tab", page)
        val pl = player.Player(poll = false, udn = dev.udn); this.pl = pl
        pl.device = dev
        put(600)
        pl.playEpisode(number, fromStart = true)
        for (at in listOf(100, 1800)) {
            dev.sync("tab", dictOf(*page.pairs, "uri" to dev.uri, "cmd" to dev.cmd, "state" to "PLAYING", "position" to at))
            pl._poll()
        }
        assertEqual(place(), Pair(600, 0), "kept now and then only")
        dev = browser.BrowserDevice("abcdefgh12345678", "Browser"); pl.device = dev
        dev.sync("tab", page)
        val to = patch(pl, "_seekOncePlaying") { to ->
            pl.resume()
            to
        }
        val d = dev.sync("tab", page)
        assertEqual(Pair(d["want"], str(number) in d["uri"]), Pair("PLAYING", true))
        assertEqual(to.callArgsList.map { c -> c.args[0] }.toMutableSet(), mutableSetOf(1795.0))
    }

    @Test fun test_the_volume_is_the_listeners_own() {
        for (key in listOf("A", null)) {  // None: the server has just started
            val apply = patch(pl.lev, "on", { true }) { patch(pl.lev, "_apply") { apply ->
                pl.lev.albumKey = key; pl.lev.gain = -6.0
                pl.playEpisode(number)
                apply
            } }
            apply.assertCalledOnceWith(0.0, null)
        }
    }

    // ── the switch in Settings > Experimental ──

    open fun switch(on: Boolean) {
        player._zones[dev.udn] = pl
        val (status, _, body) = ask(home, "POST", "/api/settings/podcasts", json.dumps(dictOf("on" to on)), "Content_Type" to "application/json")
        assertEqual(Pair(status, json.loads(body)), Pair(200, dictOf("on" to on, "off" to "")))
    }

    open fun says(path: String, body: Dict? = null): Triple<Int, http.client.HTTPMessage, ByteArray> {
        if (body == null) {
            return ask(home, "GET", path)
        }
        return ask(home, "POST", path, json.dumps(body), "Content_Type" to "application/json")
    }

    @Test fun test_off_at_first_also_where_podcasts_are_followed() {
        renderers.saveSettings("podcasts" to null)
        server.asked_.clear()
        for (path in listOf("/api/podcasts", "/api/podcasts/1", "/api/podcasts/episodes/$number")) {
            assertEqual(says(path)[0], 404, path)
        }
        for ((path, body) in listOf(
            Pair("look", dictOf("link" to "https://files.example/feed")), Pair("add", dictOf("found" to "x")), Pair("check", dictOf()), Pair("1/remove", dictOf()), Pair("1/restore", dictOf()),
            Pair("episodes/$number", dictOf("played" to true)),
        )) {
            assertEqual(says("/api/podcasts/$path", body)[0], 404, path)
        }
        for (path in listOf(media, "/api/files/$number")) {
            assertEqual(says(path)[0], 404, path)
        }
        assertRaises<podcasts.NotHere> {
            pl.playEpisode(number)
        }
        assertEqual(server.asked_, listOf<Any?>(), "nobody is asked anything")
        assertFalse(json.loads(says("/api/status").third)["podcasts"])
        assertNotIn("podcasts", json.loads(says("/api/hello").third)["can"])
        switch(true)
        assertEqual(json.loads(says("/api/podcasts").third)["podcasts"][0]["id"], 1, "nothing was lost")
        assertTrue(json.loads(says("/api/status").third)["podcasts"])
        assertIn("podcasts", json.loads(says("/api/hello").third)["can"])
    }

    @Test fun test_no_podcast_is_looked_at_while_they_are_off() {
        val looked = mutableListOf<Any?>(); val passes = mutableListOf<Any?>()

        fun wait(): Any? {
            passes.add(1)
            if (len(passes) > 3) {
                throw SystemExit()
            }
            return false
        }

        patch(podcasts, "dueStep", { looked.add(1); null }) { patch(podcasts, "pictureStep", { false }) { patch(podcasts._wake, "wait", ::wait) {
            patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
                podcasts.startBackground()
                for ((on, online, times) in listOf(Triple(false, true, 0), Triple(true, false, 0), Triple(true, true, 3))) {
                    renderers.saveSettings("podcasts" to on)
                    passes.clear()
                    patch(config, "METADATA_ONLINE", online) { assertRaises<SystemExit> {
                        (thread.callArgs.kwargs["target"] as () -> Any?)()
                    } }
                    assertEqual(len(looked), times, Pair(on, online))
                }
            }
        } } }
    }

    @Test fun test_turned_off_while_one_plays() {
        pl.playEpisode(number)
        poll("PLAYING", 0)
        poll("PLAYING", 700)
        switch(false)
        assertEqual(dev.calls.filter { c -> c in listOf("Play", "Pause", "Stop") }.last(), "Stop")
        assertEqual(Pair(pl.queue, pl.index), Pair(listOf<Any?>(), -1))
        assertEqual(place()[0], 700)
        val said = len(dev.calls)
        poll("STOPPED", 0)
        assertNotIn("Play", str(dev.calls.cut(said)), "no try after another")
        switch(true)
        pl.playEpisode(number)
        assertEqual(pl._leadsTo, 695)
    }

    @Test fun test_turned_off_while_music_plays_and_one_waits() {
        pl.playTracks(listOf(1L, 2L))
        pl.queue.addAll(1, player._entries(listOf(number)))
        poll("PLAYING", 20, 200)
        dev.calls.clear()
        switch(false)
        assertEqual(Pair(pl.queue.map { e -> e.track }, pl.index), Pair(listOf(1, 2), 0))
        assertNotIn("Stop", str(dev.calls), "the music goes on")
    }

    @Test fun test_turned_off_while_one_plays_before_music() {
        pl.playTracks(listOf(1L, 2L))
        pl.queue.addAll(1, player._entries(listOf(number)))
        pl._playAt(1)
        until({ answered() })
        poll("PLAYING", 30)
        dev.calls.clear()
        switch(false)
        assertEqual(Pair(pl.queue.map { e -> e.track }, pl.index), Pair(listOf(1, 2), 1))
        assertNotIn("SetAVTransportURI", str(dev.calls), "nothing begins by itself")
    }

    @Test fun test_turned_off_while_the_device_wakes_up_or_the_queue_moves() {
        val real = original(pl, "_wakeFor")

        fun wake(number: Int, starts: Boolean): Any? {
            real(number)
            pl._numbers.hold {
                pl._held = pl._commands  // Pause was pressed: it would only stand ready
            }
            renderers.saveSettings("podcasts" to false)
            return false
        }

        patch(pl, "_wakeFor", ::wake) { assertRaises<UpnpError> {
            pl.playEpisode(number)
        } }
        assertEqual(pl.queue, listOf<Any?>())
        dev.calls.clear()
        pl._takeOver(dictOf("queue" to player._entries(longs(listOf(1, number, 2))).toMutableList(), "index" to 1, "cursor" to null, "at" to 700.0, "mode" to "play"))
        assertEqual(Pair(pl.queue.map { e -> e.track }, pl.index), Pair(listOf(1, 2), 1))
        assertNotIn("Play", dev.calls)
    }

    /** What played before it comes back, or nothing: never another track. */
    @Test fun test_turned_off_during_a_calibration() {
        for ((at, back) in listOf(Pair<Int, Long?>(0, null), Pair<Int, Long?>(1, 1L))) {
            renderers.saveSettings("podcasts" to true)
            pl.queue = player._entries(longs(listOf(number, 1, 2))).toMutableList(); pl.index = at
            pl.transport = "PLAYING"; pl.external = false
            val saved = calibrate._savedState(pl)
            switch(false)
            dev.calls.clear()
            calibrate._restore(calibrate.Restore(pl, saved))
            assertEqual("Play" in dev.calls, back != null)
            if (back != null) {
                assertEqual(pl.queue[pl.index].track, back)
            }
        }
    }

    @Test fun test_a_saved_queue_while_they_are_off() {
        val saved = root / "queue.json"
        val first = aPlayer(saved)
        first.queue = player._entries(longs(listOf(1, number, 2))).toMutableList(); first.index = 0; first.version = 1
        first._saveQueue()
        renderers.saveSettings("podcasts" to false)
        assertEqual(aPlayer(saved).queue.map { e -> e.track }, listOf(1, 2))
    }

    @Test fun test_a_stream_ends_when_they_are_turned_off() {
        val f = podcastrelay.file(number, podcasts.address(number, mine = false))
        with_(podcastrelay.Reader(f, 0, f.size - 1)) { reader ->
            val pieces = reader.pieces().iterator()
            assertTrue(pieces.next())
            switch(false)
            assertEqual(pieces.asSequence().toList(), listOf<Any?>())
            assertFalse(reader.holds, "its place at the publisher is free")
        }
    }
}
