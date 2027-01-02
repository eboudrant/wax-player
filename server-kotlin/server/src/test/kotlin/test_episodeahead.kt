/** The waveform of a new episode before its first play (server/episodeahead.py): a pretend publisher, the real ffmpeg, an invented podcast. */
package test_episodeahead

import base.*
import org.junit.Test
import server.*
import test_outward.Pretend
import test_podcastfeed.answered
import test_podcastfeed.feed
import test_podcastfeed.item
import testing.*

val DAYS = 86_400.0


class Ahead : test_podcastrelay.Publisher() {
    val IDLE = original(episodeahead, "_idle"); val OTHERS_WORK = original(episodeahead, "_othersWork")  // here: before setUp puts others in their place
    @Volatile var uses = false
    @Volatile var opens: List<Long> = listOf()
    var newest = 0L
    override fun setUp() {
        skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
        super.setUp()
        sound = test_episodewave.mp3()
        uses = false; opens = listOf()  // something plays; the episodes that play openly
        for ((obj, name, value) in listOf(
            Triple(episodewave, "_job", null),
            Triple(episodewave, "_done", sharedMap<Long, Double>()),
            Triple(episodewave, "_fetched", listOf<Any?>()),
            Triple(episodewave, "_seen", sharedMap<Any?, Any?>()),
            Triple(episodewave, "PACE", 1e9),
            Triple(episodeahead, "_playedAt", time.monotonic() - 3600),
            Triple(episodeahead, "_idle", { true }),
            Triple(episodeahead, "_othersWork", { false }),
            Triple(player, "inUse", { uses }),
            Triple(player, "heardOpenly", { number: Long -> number in opens }),
        )) {
            val p = patcher(obj, name, value)
            p.start()
            addCleanup { p.stop() }
        }
        sql("UPDATE u.podcast_follows /* every profile */ SET since = since - 90 * 86400")
        new(2)
        listened(0)
    }

    fun sql(sql: String, vararg args: Any?) {
        database.lock().hold {
            database.conn().execute(sql, *args)
            database.conn().commit()
        }
    }

    /** The feed has these now, seen so long ago. The last one's number. */
    fun new(vararg names: Int, ago: Double = 2 * 3600.0): Long {
        database.lock().hold {
            podcasts._store(
                database.conn(), 1, podcastfeed.read(feed((listOf(1) + names.toList()).toSet().map { n -> item(n) }.joinToString(""))), answered(""), time.time() - ago,
            )
            database.conn().execute("UPDATE u.podcast_episodes SET published = 0, url = ?", test_podcastrelay.URL)
            database.conn().execute("UPDATE u.podcast_episodes SET seen = ? WHERE id = 1", time.time() - 80 * DAYS)
            database.conn().commit()
        }
        newest = podcasts.number(long(database.query("SELECT MAX(id) AS n FROM u.podcast_episodes")[0]["n"]))
        return newest
    }

    fun listened(days: Int, who: String = "main") {
        sql("DELETE FROM u.podcast_heard /* every profile */")
        database.lock().hold {
            podcasts.heard(database.conn(), who, 1, time.time() - days * DAYS)
            database.conn().commit()
        }
    }

    fun rows(what: String = "was"): List<Any?> {
        return database.query("SELECT * FROM podcast_ahead ORDER BY id").map { r -> r[what] }
    }

    fun forgetTheTimes(seconds: Number = DAYS + 1) {
        sql("UPDATE podcast_ahead SET begun = begun - ?", seconds)
    }

    fun fetched(): Int {
        return len(ranges().filter { r -> r == null })
    }

    @Test fun test_one_that_somebody_was_quicker_with_costs_nothing() {
        patch(episodewave, "ahead", returnValue = null) {
            assertTrue(episodeahead.step())
        }
        assertEqual(Pair(rows(), rows("size")), Pair(listOf("cut"), listOf(0)))
    }

    @Test fun test_an_episode_that_is_gone_meanwhile_counts_as_one_that_failed() {
        patch(podcastrelay, "file", sideEffect = podcasts.NotHere()) {
            assertTrue(episodeahead.step())
        }
        assertEqual(Pair(rows(), rows("size")), Pair(listOf("failed"), listOf(0)))
    }

    @Test fun test_a_play_of_what_was_never_begun_writes_nothing() {
        patch(episodeahead, "_write") { write ->
            episodeahead.played(podcasts.NUMBERS + 999)
            episodeahead.played(newest)
            write.assertNotCalled()
        }
    }

    // ── which ──

    @Test fun test_a_new_one_is_ready_before_its_first_play() {
        assertTrue(episodeahead.step())
        assertIsNotNone(episodewave.get(newest, mine = true))
        assertIsNotNone(episodewave.levels(newest, mine = true))
        assertEqual(Pair(rows(), rows("size")), Pair(listOf("ready"), listOf(len(sound))))
        assertFalse(episodeahead.step(), "the one from before is no new one")
        assertEqual(fetched(), 1)
        assertEqual(episodewave.folder().glob("*").toMutableList(), listOf<Any?>())
    }

    @Test fun test_forty_days() {
        listened(41)
        assertFalse(episodeahead.step())
        sql("DELETE FROM u.podcast_heard /* every profile */")
        assertFalse(episodeahead.step(), "followed, and never listened to")
        listened(39)
        assertTrue(episodeahead.step())
    }

    @Test fun test_only_what_the_listener_follows_and_has_not_played() {
        sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time())
        assertFalse(episodeahead.step())
        sql("UPDATE u.podcast_follows /* every profile */ SET ended = NULL")
        podcasts.mark(newest, true)
        assertFalse(episodeahead.step())
        podcasts.mark(newest, false)
        assertTrue(episodeahead.step())
    }

    @Test fun test_a_feed_that_suddenly_has_many() {
        new(*(2 until 30).toList().toIntArray())
        assertEqual(len(episodeahead.candidates(time.time())), episodeahead.NEWEST)
        for (_ in 0 until 5) {
            episodeahead.step()
        }
        assertEqual(fetched(), 3)
    }

    @Test fun test_not_an_old_one_nor_in_the_first_minutes() {
        new(3, ago = 200.0)
        assertEqual(len(episodeahead.candidates(time.time())), 0, "nobody is at the publisher's door at once")
        assertEqual(len(episodeahead.candidates(time.time() + 3700)), 1)
        assertEqual(episodeahead.candidates(time.time() + 8 * DAYS), listOf<Any?>())
        sql("UPDATE u.podcast_episodes SET published = ?", int(time.time() - 100 * DAYS))
        assertEqual(episodeahead.candidates(time.time() + 3700), listOf<Any?>(), "an old one under a new key")
    }

    // ── how much ──

    @Test fun test_new_keys_each_hour() {
        for (n in 10 until 20) {
            new(n)
            episodeahead.step()
        }
        assertEqual(fetched(), episodeahead.A_DAY)
    }

    @Test fun test_files_that_always_fail_end_it_until_a_play() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404, b("")) }
        for (n in 10 until 20) {
            new(n)
            episodeahead.step()
            forgetTheTimes()
        }
        assertEqual(rows(), listOf("failed") * episodeahead.IN_A_ROW)
        episodeahead.played(newest)
        server.answers["/walk1.mp3"] = ::publisher
        assertTrue(episodeahead.step())
        assertEqual(rows().last(), "ready")
    }

    @Test fun test_what_was_cut_off_here_is_not_held_against_it() {
        sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES (?, ?, ?, 0, 'cut')", "e", podcasts.outlineKey(
            database.query("SELECT feed FROM u.podcasts")[0].str("feed"), ""), time.time() - 2 * DAYS)
        for (_ in 0 until 3) {
            sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) SELECT episode, podcast, begun, 0, 'later' FROM podcast_ahead LIMIT 1")
        }
        assertTrue(episodeahead.step())
    }

    @Test fun test_something_goes_wrong_while_it_is_looked_after() {
        slowly({ null })
        patch(player, "inUse", sideEffect = listOf(false, OSError(), false)) { assertRaises<OSError> {
            episodeahead.step()
        } }
        done()
        assertIsNone(episodewave._job)
        assertIsNone(episodewave.get(newest, mine = true))
    }

    @Test fun test_an_episode_is_tried_three_times_in_all() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404, b("")) }
        for (_ in 0 until 6) {
            episodeahead.step()
            forgetTheTimes()
            episodeahead.played(podcasts.number(1))
        }
        assertEqual(len(rows()), episodeahead.TRIES)
    }

    @Test fun test_three_that_the_server_did_not_survive_end_it_until_a_play() {
        val podcast = podcasts.outlineKey(database.query("SELECT feed FROM u.podcasts")[0].str("feed"), "")
        for (n in 0 until 3) {
            sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES (?, ?, ?, 9, '')", "e$n", podcast, time.time() - 2 * DAYS)
        }
        assertFalse(episodeahead.step())
        patch(episodeahead, "_open", 3L) {
            episodeahead.played(newest)
        }
        assertEqual(rows(), listOf("played", "played", ""), "not the one that is under way")
        assertTrue(episodeahead.step())
    }

    @Test fun test_a_play_does_not_take_the_tries_of_one_that_waits() {
        patch(outward, "open", sideEffect = outward.Refused("busy")) {
            for (_ in 0 until 3) {
                assertTrue(episodeahead.step())
                forgetTheTimes()
            }
        }
        episodeahead.played(podcasts.number(1))
        assertEqual(rows(), listOf("later") * 3)
        assertTrue(episodeahead.step())
        assertEqual(rows().last(), "ready")
    }

    @Test fun test_no_room_today_is_room_tomorrow() {
        sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES ('e', 'p', ?, ?, 'ready')", time.time(), episodeahead.DAY - 100)
        for (_ in 0 until 5) {
            episodeahead.step()
            sql("UPDATE podcast_ahead SET begun = begun - 3700 WHERE was = 'later'")
        }
        assertEqual(rows(), listOf("ready") + listOf("later") * episodeahead.A_DAY, "and the publisher is not asked all the time")
        forgetTheTimes()
        assertTrue(episodeahead.step())
        assertEqual(rows().last(), "ready")
    }

    @Test fun test_our_own_troubles_are_not_the_publishers() {
        patch(episodewave, "_fetched", listOf(Pair(time.monotonic(), episodewave.DAY - 5000L))) {
            assertTrue(episodeahead.step())
        }
        assertEqual(rows(), listOf("later"))
    }

    @Test fun test_a_play_that_gets_another_file_need_not_wait() {
        assertTrue(episodeahead.step())
        assertLessEqual(episodewave._done.get(newest, 0.0), time.monotonic())
    }

    /** What failed waits a day, else three minutes without the internet end it for the podcast. */
    @Test fun test_a_line_that_is_broken_for_some_minutes() {
        patch(outward, "open", sideEffect = outward.Refused("nothing")) {
            assertEqual((0 until 4).map { _ -> episodeahead.step() }, listOf(true, false, false, false))
        }
        assertEqual(rows(), listOf("failed"))
        forgetTheTimes(DAYS - 60)
        assertFalse(episodeahead.step())
        forgetTheTimes(120)
        assertTrue(episodeahead.step())
        assertEqual(rows().last(), "ready")
    }

    @Test fun test_a_publisher_that_is_busy_for_some_minutes() {
        patch(outward, "open", sideEffect = outward.Refused("busy")) {
            assertEqual((0 until 4).map { _ -> episodeahead.step() }, listOf(true, false, false, false))
        }
        assertEqual(rows(), listOf("later"))
        forgetTheTimes(3700)
        assertTrue(episodeahead.step())
        assertEqual(rows().last(), "ready")
    }

    @Test fun test_one_that_failed_at_a_play_today_waits_as_the_play_said() {
        episodewave._keep(episodewave._key(newest), 0.0, null, episodewave.AGAIN, 0)
        val due = database.query("SELECT due FROM podcast_outlines")
        assertFalse(episodeahead.step())
        assertEqual(database.query("SELECT due FROM podcast_outlines"), due)
        sql("UPDATE podcast_outlines SET due = ?", time.time() + 900 * DAYS)  // a clock that was wrong
        assertTrue(episodeahead.step())
    }

    @Test fun test_ready_is_ready_also_the_day_after() {
        episodeahead.step()
        sql("UPDATE podcast_outlines SET due = 0")
        forgetTheTimes()
        assertFalse(episodeahead.step())
    }

    @Test fun test_a_server_that_is_asked_to_stop() {
        sql("INSERT INTO podcast_ahead (id, episode, podcast, begun, size, was) VALUES (1, 'before', 'p', ?, 9, ''), (2, 'now', 'p', ?, 9, '')",
                 time.time() - 100, time.time())
        episodeahead.stop()
        assertEqual(rows(), listOf("", ""), "nothing is under way")
        patch(episodeahead, "_open", 2L) {
            episodeahead.stop()
        }
        assertEqual(Pair(rows(), rows("size")), Pair(listOf("", "cut"), listOf(9, 9)))
    }

    @Test fun test_a_stop_does_not_wait_for_the_database() {
        val held = threading.Event(); val enough = threading.Event()

        fun scan() {
            database.lock().hold {
                held.set()
                enough.wait(20)
            }
        }

        val t = threading.Thread(target = { scan() })
        t.start()
        held.wait(5)
        try {
            for ((row, most) in listOf(Pair(0L, 0.5), Pair(2L, 4.0))) {
                val began = time.monotonic()
                patch(episodeahead, "_open", row) {
                    episodeahead.stop()
                }
                assertLess(time.monotonic() - began, most)
            }
        } finally {
            enough.set()
            t.join()
        }
    }

    @Test fun test_a_stop_while_it_is_fetched() {
        slowly(episodeahead::stop)
        assertTrue(episodeahead.step())
        assertEqual(Pair(rows(), episodeahead._open), Pair(listOf("cut"), 0))
    }

    @Test fun test_a_server_that_dies_in_the_middle() {
        class Dies : BaseException()

        for (n in 0 until 5) {
            patch(episodewave, "ahead", sideEffect = Dies()) { patch(episodeahead, "_write", dying(Dies())) {
                try {
                    episodeahead.step()
                } catch (e: Dies) {
                    // nothing
                }
            } }
            assertEqual(rows("size"), listOf(len(sound)) * minOf(n + 1, 3), "with its whole size")
            forgetTheTimes()
        }
        assertEqual(rows(), listOf("") * 3)
    }

    /** What is written after the death is not written. */
    fun dying(how: Throwable): Any {
        val real = original(episodeahead, "_write")

        fun write(sql: String, args: Any?): Any? {
            if ("SET was" in sql) {
                throw how
            }
            return real(sql, args)
        }

        return ::write
    }

    @Test fun test_a_day_and_a_month_have_an_end() {
        for ((ago, size) in (listOf(Pair<Number, Long>(0.5, episodeahead.DAY)) + (2 until 22).map { n -> Pair<Number, Long>(n, episodeahead.MONTH.floorDiv(20)) })) {
            sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES ('e', ?, ?, ?, 'ready')", str(ago), time.time() - ago.toDouble() * DAYS, size)
            if (ago == 0.5) {
                assertFalse(episodeahead.step())
                sql("DELETE FROM podcast_ahead")
            }
        }
        assertFalse(episodeahead.step())
        assertEqual(server.asked_, listOf<Any?>())
        sql("DELETE FROM podcast_ahead WHERE podcast = '2'")
        patch(episodeahead, "MONTH", rows("size").sumOf { n -> long(n) } + 100) {
            assertTrue(episodeahead.step())
        }
        assertEqual(Pair(rows().last(), fetched()), Pair("later", 0), "too large for what is left")
    }

    @Test fun test_another_file_at_each_request() {
        assertTrue(episodeahead.step())
        sql("UPDATE podcast_ahead SET episode = 'one before', begun = begun - 90000, was = 'unfit'")
        sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) SELECT ?, podcast, begun, size, 'ready' FROM podcast_ahead",
                 episodewave._key(newest))
        podcastrelay._known[newest] = Pair(podcastrelay.File("a", "a", 7L, "", "audio/mpeg", "v"), time.monotonic())
        episodeahead.played(newest)
        assertEqual(rows(), listOf("unfit", "unfit"))
        new(5)
        assertFalse(episodeahead.step(), "work for nothing")
    }

    // ── when ──

    @Test fun test_only_when_all_is_quiet() {
        for ((obj, name, value) in listOf(Triple(episodeahead, "_idle", { false }), Triple(episodeahead, "_othersWork", { true }), Triple(config, "WAVEFORM", false),
                                 Triple(config, "METADATA_ONLINE", false), Triple(episodeahead, "_playedAt", time.monotonic() - 500),
                                 Triple(episodewave, "_job", episodewave._Job(newest, "k")), Triple(podcasts, "isOn", { false }))) {
            subTest(msg = name) { patch(obj, name, value) {
                assertFalse(episodeahead.step())
            } }
        }
        uses = true
        assertFalse(episodeahead.step())
        uses = false
        assertFalse(episodeahead.step(), "it played a moment ago")
        assertEqual(Pair(server.asked_, rows()), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_the_real_signs_of_work_can_be_asked() {
        assertFalse(OTHERS_WORK())
        for ((module, name) in listOf(Pair(scanner, "state"), Pair(loudness, "state"), Pair(backup, "status"))) {
            subTest(msg = module.toString()) { patch(module, name, { dictOf("running" to true) }) {
                assertTrue(OTHERS_WORK())
            } }
        }
        assertIn("running", scanner.state())
        patch(os, "getloadavg", returnValue = Triple(0.0, 1000.0, 0.0)) {
            assertFalse(IDLE())
        }
        patch(os, "getloadavg", sideEffect = AttributeError()) {
            assertTrue(IDLE())
        }
    }

    /** `meanwhile` happens once the first bytes are here; the rest comes for some seconds. */
    fun slowly(meanwhile: () -> Any?) {
        fun publisher(h: Pretend): Any? {
            if (!h.headers["Range"].isNullOrEmpty()) {
                return this.publisher(h)
            }
            h.sendResponse(200)
            h.sendHeader("Content-Length", str(len(sound)))
            h.endHeaders()
            val part = len(sound).floorDiv(30) + 1
            for (i in 0 until 30) {
                h.wfile.write(sound.cut(i * part, (i + 1) * part))
                h.wfile.flush()
                if (i == 2) {
                    meanwhile()
                }
                time.sleep(0.12)
            }
            return null
        }

        server.answers["/walk1.mp3"] = ::publisher
    }

    @Test fun test_a_play_ends_it_at_once_and_need_not_wait() {
        slowly({ uses = true })
        assertTrue(episodeahead.step())
        assertEqual(rows(), listOf("cut"))
        assertLess(rows("size")[0], len(sound))
        assertIsNone(episodewave.get(newest, mine = true))
        server.answers["/walk1.mp3"] = ::publisher
        episodewave.want(newest, "main")
        done()
        assertIsNotNone(episodewave.get(newest, mine = true))
    }

    fun done() {
        val until = time.monotonic() + 20
        while (episodewave._job != null && time.monotonic() < until) {
            time.sleep(0.02)
        }
    }

    /** `want`, before the thread here looks. From then on it is as if a play had begun it: written down for a server that dies now. */
    @Test fun test_a_play_that_is_seen_first_takes_it_over() {
        val seen = sharedList<Any?>()

        fun begins() {
            episodewave.want(newest, "main")
            seen.addAll(listOf(episodewave._job!!.ahead, database.query("SELECT due FROM podcast_outlines")[0].num("due") > time.time() + 80_000))
        }

        slowly(::begins)
        assertTrue(episodeahead.step())
        assertEqual(Pair(seen, rows()), Pair(listOf(false, true), listOf("ready")))
    }

    @Test fun test_a_play_of_another_one_ends_it() {
        slowly({ episodewave.want(podcasts.number(1), "main") })
        assertTrue(episodeahead.step())
        assertEqual(rows(), listOf("cut"))
    }

    @Test fun test_one_that_ends_is_not_taken_over() {
        val job = episodewave._Job(newest, "k", ahead = true)
        patch(episodewave, "_job", job) {
            job.ends = true
            assertFalse(episodewave.takeOver(newest))
            job.ends = false
            assertTrue(episodewave.takeOver(newest))
        }
    }

    @Test fun test_the_quiet_begins_after_the_play_that_took_it_over() {
        fun begins() {
            uses = true; opens = listOf(newest)
        }

        slowly(::begins)
        episodeahead.step()
        assertLess(time.monotonic() - episodeahead._playedAt, 1.5)
    }

    @Test fun test_the_very_one_goes_on_for_its_play() {
        fun begins() {
            uses = true; opens = listOf(newest)
        }

        slowly(::begins)
        assertTrue(episodeahead.step())
        assertEqual(rows(), listOf("ready"))
        assertIsNotNone(episodewave.levels(newest, mine = true))
        assertEqual(fetched(), 1)
    }

    @Test fun test_its_play_that_fails_waits_as_any() {
        fun begins() {
            uses = true; opens = listOf(newest)
        }

        sound = b("ID3\u0004") + ByteArray(300_000)
        slowly(::begins)
        assertTrue(episodeahead.step())
        assertGreater(database.query("SELECT due FROM podcast_outlines")[0]["due"], time.time() + 80_000)
    }

    @Test fun test_in_private_it_ends() {
        slowly({ uses = true })  // not among those that play openly
        episodeahead.step()
        assertEqual(rows(), listOf("cut"))
    }

    @Test fun test_nobody_follows_any_more() {
        slowly({ sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time()) })
        episodeahead.step()
        assertEqual(rows(), listOf("cut"))
    }

    @Test fun test_switched_off_in_the_middle() {
        slowly({ player.switchPodcasts(false) })
        episodeahead.step()
        assertEqual(rows(), listOf("cut"))
    }

    // ── at the publisher ──

    @Test fun test_it_takes_nobodys_place() {
        val taken = (0 until 4).map { _ -> outward.EPISODE.room.acquire(blocking = false) }
        try {
            patch(podcastrelay, "_makeRoom") { makes ->
                assertTrue(episodeahead.step())
                makes.assertNotCalled()
            }
        } finally {
            for (_ in taken) {
                outward.EPISODE.room.release()
            }
        }
        assertEqual(Pair(rows(), podcastrelay._missed), Pair(listOf("later"), dictOf()))
    }

    @Test fun test_a_play_is_not_told_that_it_was_gone() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404, b("")) }
        assertTrue(episodeahead.step())
        assertEqual(Pair(rows(), podcastrelay._missed), Pair(listOf("failed"), dictOf()))
    }

    @Test fun test_only_kinds_that_podcasts_are() {
        sound = test_episodewave.sound("-f", "flac")
        assertTrue(episodeahead.step())
        assertEqual(Pair(rows(), fetched()), Pair(listOf("failed"), 0))
        assertEqual(podcastrelay._missed, dictOf(), "a play is not told so")
    }

    @Test fun test_ffmpeg_has_an_end_to_its_memory() {
        val command = episodewave._command(root / "x", "audio/mpeg")
        assertEqual(command[command.indexOf("-max_alloc") + 1], "100000000")
        assertLess(command.indexOf("-max_alloc"), command.indexOf("-i"))
    }

    // ── what is kept of the listening ──

    @Test fun test_the_day_is_all_that_is_kept() {
        sql("DELETE FROM u.podcast_heard /* every profile */")
        podcasts.heardNow(newest, "main")
        val all = database.query("SELECT * FROM u.podcast_heard /* every profile */")
        assertEqual(len(all), 1)
        val row = all[0]
        assertEqual(row, dictOf("profile" to "main", "podcast" to 1, "day" to podcasts.day(time.time())))
        database.lock().hold {
            podcasts.heard(database.conn(), "main", 1, time.time() - 9 * DAYS)  // told late
            podcasts.heard(database.conn(), "main", 1, time.time() + 9 * DAYS)  // a clock that is wrong
            podcasts.heard(database.conn(), "nobody", 1, time.time())  // who does not follow it
            database.conn().commit()
        }
        assertEqual(database.query("SELECT * FROM u.podcast_heard /* every profile */"), listOf(row))
    }

    /** The clock was wrong when it was written: else it would hold for ever. */
    @Test fun test_a_day_in_the_future_is_none() {
        sql("UPDATE u.podcast_heard /* every profile */ SET day = day + 900")
        assertFalse(episodeahead.step())
        podcasts.heardNow(newest, "main")
        assertEqual(database.query("SELECT day FROM u.podcast_heard /* every profile */"), listOf(dictOf("day" to podcasts.day(time.time()))))
        sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES ('e', 'p', ?, ?, '')", time.time() + 900 * DAYS, episodeahead.DAY)
        assertTrue(episodeahead.step())
        assertEqual(rows(), listOf("ready"))
    }

    @Test fun test_it_goes_with_the_follow() {
        sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time() - 31 * DAYS)
        database.lock().hold {
            podcasts.tidy(database.conn())
            database.conn().commit()
        }
        assertEqual(database.query("SELECT * FROM u.podcast_heard /* every profile */"), listOf<Any?>())
    }

    @Test fun test_the_first_start_takes_the_days_from_the_places() {
        sql("DROP TABLE u.podcast_heard")
        val now = time.time()
        for ((who, position, played, at) in listOf(
            listOf("main", 29, 0, now),
            listOf("second", 31, 0, now - 5 * DAYS),
            listOf("third", 0, 1, now - 9 * DAYS),
            listOf("fourth", 90, 0, now + DAYS),
        )) {
            sql("INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (?, 1, ?, ?, ?)", who, position, played, at)
        }
        sql("INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES ('second', 2, 40, 0, ?)", now - 7 * DAYS)
        for (_ in 0 until 2) {
            database.lock().hold {
                podcasts.setup(database.conn())
            }
            val days = database.query("SELECT * FROM u.podcast_heard /* every profile */ ORDER BY day").map { r -> Pair(r["profile"], r["day"]) }
            assertEqual(days, listOf(Pair("third", podcasts.day(now - 9 * DAYS)), Pair("second", podcasts.day(now - 5 * DAYS))))
            podcasts.heardNow(newest, "main")  // the second start does not fill it again
            sql("DELETE FROM u.podcast_heard /* every profile */ WHERE profile = 'main'")
        }
    }
}


/** The levels as they are kept (server/episodelevels.py). */
class LevelsTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val p = patcher(config, "DATA_DIR", Path(tmp.name))
        p.start()
        addCleanup { p.stop() }
    }

    @Test fun test_kept_none_to_be_had_and_not_looked_at_yet() {
        assertIsNone(episodelevels.known("k", 1))
        episodelevels.keep("k", 1, b("abcdabcdabcd"))
        assertTrue(episodelevels.known("k", 1))
        assertEqual(episodelevels.get("k", 1, 2.5)!!["frames"], 3)
        episodelevels.keep("k", 2, b(""))
        assertIs(episodelevels.known("k", 2), false)
        assertIsNone(episodelevels.get("k", 2, 1.0))
        assertIsNone(episodelevels.known("k", 1), "those of the other file went")
    }

    @Test fun test_what_is_damaged_is_not_given_out() {
        episodelevels.keep("k", 1, b("abc"))
        assertIsNone(episodelevels.get("k", 1, 1.0), "not whole frames")
        episodelevels._path("k", 1).writeBytes(b("no zlib"))
        assertIsNone(episodelevels.get("k", 1, 1.0))
        episodelevels.keep("k", 1, b("abcdabcdabcdabcd"))
        patch(episodelevels, "MOST", 8) {
            assertIsNone(episodelevels.get("k", 1, 1.0))
        }
        assertIsNone(episodelevels.get("gone", 1, 1.0))
    }

    @Test fun test_a_write_that_fails_leaves_no_half_file() {
        patch(os, "replace", sideEffect = OSError("full")) { assertRaises<OSError> {
            episodelevels.keep("k", 1, b("abcd"))
        } }
        assertEqual(episodelevels.folder().iterdir().toList(), listOf<Any?>())
    }

    @Test fun test_those_not_asked_for_the_longest_go_first() {
        for ((i, key) in listOf("old", "mid", "new").withIndex()) {
            episodelevels.keep(key, 1, b("abcd"))
            os.utime(episodelevels._path(key, 1), Pair(100 + i, 100 + i))
        }
        episodelevels.prune(episodelevels.LEAST * 3)
        assertEqual(len(episodelevels._files()), 3)
        episodelevels.prune(episodelevels.LEAST * 2 + 100)
        assertEqual(episodelevels._files().map { f -> f.name }, listOf("new-1"))
    }

    @Test fun test_those_of_episodes_that_are_gone_and_the_half_written_go() {
        assertEqual(episodelevels._files(), listOf<Any?>())
        episodelevels.clean()
        (episodelevels.folder() / ".half").writeBytes(b("1"))
        episodelevels.keep("here", 1, b("abcd"))
        episodelevels.keep("gone", 1, b("abcd"))
        episodelevels.clean()
        episodelevels.tidy(setOf("here"))
        assertEqual(episodelevels.folder().iterdir().map { f -> f.name }.toList(), listOf("here-1"))
    }
}


class Stop : BaseException()


/** What needs no publisher: the limits, the machine, and the thread. */
class AheadRulesTest : TestCase() {
    var now = 0.0

    fun row(was: String, age: Number, episode: String = "e", podcast: String = "p"): Dict {
        return dictOf("was" to was, "begun" to 1_000_000 - age.toDouble(), "episode" to episode, "podcast" to podcast)
    }

    fun may(rows: List<Dict>): Boolean {
        return episodeahead._may(rows, "e", "p", 1_000_000.0)
    }

    @Test fun test_how_often_one_episode_and_one_podcast_are_tried() {
        val old = 2 * DAYS
        assertTrue(may(listOf()))
        assertFalse(may(List(episodeahead.TRIES) { row("failed", old) }))
        assertTrue(may(List(episodeahead.TRIES) { row("later", old) }), "those that had to wait are not counted")
        assertFalse(may(listOf(row("cut", 10))))
        assertTrue(may(listOf(row("cut", episodeahead.LATER + 1))))
        val failed = (0 until episodeahead.IN_A_ROW).map { i -> row("failed", old, episode = str(i)) }
        assertFalse(may(failed))
        assertTrue(may(listOf(row("played", old, episode = "x")) + failed.cut(1)))
        val unfit = (0 until episodeahead.UNFIT).map { i -> row("unfit", old, episode = str(i)) }
        assertFalse(may(unfit))
        assertTrue(may(listOf(row("ready", old, episode = "x")) + unfit.cut(1)))
    }

    @Test fun test_a_machine_that_cannot_say_its_load_is_idle() {
        patch(os, "getloadavg", sideEffect = OSError()) {
            assertTrue(episodeahead._idle())
        }
        patch(os, "cpuCount", returnValue = 4) { patch(os, "getloadavg") { load ->
            load.returnValue = Triple(0.0, 1.9, 0.0)
            assertTrue(episodeahead._idle())
            load.returnValue = Triple(0.0, 2.0, 0.0)
            assertFalse(episodeahead._idle())
        } }
    }

    @Test fun test_a_write_that_fails_is_taken_back() {
        val conn = sqlite3.connect(":memory:")
        addCleanup { conn.close() }
        patch(conn, "execute", sideEffect = sqlite3.OperationalError("locked")) { patch(conn, "commit") { commit -> patch(conn, "rollback") { rollback ->
            patch(database, "conn", returnValue = conn) { assertRaises<sqlite3.OperationalError> {
                episodeahead._write("UPDATE x")
            } }
            rollback.assertCalledOnceWith()
            commit.assertNotCalled()
        } } }
    }

    @Test fun test_a_stop_goes_on_when_the_note_cannot_be_written() {
        patch(episodeahead, "_open", 7L) { patch(episodewave, "giveWay") { giveWay -> patch(episodeahead, "_write", sideEffect = sqlite3.Error()) { write ->
            episodeahead.stop()
            giveWay.assertCalledOnceWith()
            write.assertCalledOnce()
        } } }
        var free = false
        val other = threading.Thread(target = {  // from a thread of its own: this one would get it again
            free = database._lock.acquire(timeout = 1)
            if (free) {
                database._lock.release()
            }
        })
        other.start()
        other.join()
        assertTrue(free, "the database is let go")
    }

    @Test fun test_a_machine_that_cannot_count_its_processors_has_one() {
        patch(os, "cpuCount", returnValue = null) { patch(os, "getloadavg") { load ->
            load.returnValue = Triple(0.0, 0.4, 0.0)
            assertTrue(episodeahead._idle())
            load.returnValue = Triple(0.0, 0.6, 0.0)
            assertFalse(episodeahead._idle())
        } }
    }

    @Test fun test_waveforms_ahead_need_the_encoder_the_switch_and_the_podcasts() {
        for ((can, waveform, ready) in listOf(Triple(true, true, true), Triple(false, true, true), Triple(true, false, true), Triple(true, true, false))) {
            patch(episodewave, "can", can) { patch(config, "WAVEFORM", waveform) { patch(podcasts, "ready", returnValue = ready) {
                assertEqual(episodeahead._on(), can && waveform && ready, Triple(can, waveform, ready))
            } } }
        }
    }

    /** What is written down of one that is begun, for this file. */
    fun begun(kind: String, size: Long, job: episodewave._Job? = null): Pair<Any?, Any?> {
        val file = podcastrelay.File("u", "u", size, "", kind, "v")
        patch(episodeahead, "_write", returnValue = 5) { write -> patch(podcasts, "address", returnValue = "u") { patch(podcastrelay, "file", returnValue = file) {
            patch(episodewave, "ahead", returnValue = job) { patch(episodewave, "giveWay") { patch(episodeahead, "_mind") {
                episodeahead._begin(1, "e", "p", 100)
            } } }
            val (_, was, got) = write.callArgs.args
            return Pair(was, got)
        } } }
    }

    fun job(was: String, got: Long): episodewave._Job {
        val job = episodewave._Job(1)
        job.was = was; job.got = got
        return job
    }

    @Test fun test_a_file_of_another_kind_or_too_large_is_not_fetched() {
        val kind = episodewave.AHEAD_KINDS.first()
        assertEqual(begun("audio/other", 10), Pair("failed", 0))
        patch(outward, "SOUND", outward.SOUND.copy(most = 9)) {
            assertEqual(begun(kind, 10), Pair("failed", 0))
        }
        assertEqual(begun(kind, 101), Pair("later", 0))
        assertEqual(begun(kind, 10, job(was = "", got = 7)), Pair("failed", 7))
        assertEqual(begun(kind, 10, job(was = "ready", got = 10)), Pair("ready", 10))
    }

    fun minded(used: Boolean, heard: Boolean = true, takes: Boolean = true, on: Boolean = true, follows: Boolean = true, ahead: Boolean = true): Boolean {
        val job = episodewave._Job(1, ahead = ahead)
        patch(job.over, "wait", sideEffect = listOf(false, true)) { patch(episodeahead, "_inUse", returnValue = used) { patch(episodeahead, "_on", returnValue = on) {
            patch(podcasts, "anybodyFollows", returnValue = follows) { patch(player, "heardOpenly", returnValue = heard) {
                patch(episodewave, "takeOver", returnValue = takes) { patch(episodewave, "giveWay") { giveWay ->
                    episodeahead._mind(job, 1)
                    return giveWay.called
                } }
            } }
        } } }
    }

    @Test fun test_what_ends_one_that_is_under_way() {
        assertFalse(minded(used = false))
        assertTrue(minded(used = false, on = false))
        assertTrue(minded(used = false, follows = false))
        assertFalse(minded(used = true), "the play of this episode takes it over")
        assertTrue(minded(used = true, heard = false))
        assertTrue(minded(used = true, takes = false))
        assertFalse(minded(used = true, heard = false, ahead = false), "it is the play's by now")
    }

    @Test fun test_what_was_made_ready_is_marked_only_when_it_is_not_of_what_plays() {
        for ((fits, writes) in listOf(Pair(true, 1), Pair(false, 2))) {
            patch(database, "query", sideEffect = listOf(mutableListOf(dictOf("feed" to "f", "key" to "k")), mutableListOf(dictOf("1" to 1)))) {
                patch(episodewave, "fits", returnValue = fits) { patch(episodeahead, "_write") { write ->
                    episodeahead.played(podcasts.NUMBERS + 1)
                    assertEqual(write.callCount, writes, fits)
                } }
            }
        }
    }

    fun thread(): () -> Any? {
        patch(config, "METADATA_ONLINE", true) { patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            episodeahead.startBackground()
            return thread.callArgs.kwargs["target"] as () -> Any?
        } }
    }

    fun runLoop(clock: List<Int>, used: () -> Boolean, step: Mock) {
        val rounds = clock.iterator()

        fun sleep(): Any? {
            if (!rounds.hasNext()) {
                throw Stop()
            }
            now = rounds.next().toDouble()
            return null
        }

        now = 0.0
        patch(episodeahead, "_playedAt", 0.0) { patch(time, "monotonic", { now }) {
            val loop = thread()
            patch(time, "sleep", ::sleep) { patch(episodeahead, "_inUse", used) { assertRaises<Stop> {
                patch(episodeahead, "step", step) {
                    loop()
                }
            } } }
        } }
    }

    @Test fun test_the_thread_looks_now_and_then_only_while_nothing_plays() {
        val step = Mock()
        val uses = listOf(false, true, false, false).iterator()
        runLoop(listOf(10, 100, 101, 102), { uses.next() }, step)
        assertEqual(step.callCount, 1)
    }

    @Test fun test_a_fault_is_named_without_its_words() {
        val step = Mock(sideEffect = ValueError("https://secret.invalid/feed"))
        assertLogs("wax-player", "WARNING") { logs ->
            runLoop(listOf(100, 200), { false }, step)
            assertEqual(step.callCount, 2)
            assertNotIn("secret", logs.output.joinToString(""))
            assertIn("ValueError", logs.output[0])
        }
    }

    @Test fun test_no_thread_on_a_server_that_does_not_go_online() {
        patch(config, "METADATA_ONLINE", false) { patch(threading, "Thread") { thread ->
            episodeahead.startBackground()
            thread.assertNotCalled()
        } }
    }
}
