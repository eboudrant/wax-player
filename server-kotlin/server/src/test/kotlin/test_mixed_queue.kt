/** Music and episodes of podcasts in one queue: what plays, from where, and for whom (server/player.py). */
package test_mixed_queue

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.upnp.device.UpnpError
import test_outward.Pretend
import test_podcast_play.LENGTH
import testing.*

val AT = 1800
val BEGINS = AT - podcasts.EARLIER


/** The tests of an episode alone are in their own file. */
@RunWith(OwnTests::class)
open class MixedTest : test_podcast_play.EpisodeTest() {
    var who = "main"

    /** `E`: the episode. */
    fun queue(vararg tracks: Any?, start: Int? = 0, repeat: String? = null) {
        if (repeat != null) {
            pl.repeat = repeat
        }
        pl.playTracks(tracks.map { t -> if (t == "E") number else long(t) }, start)
    }

    class Slow {
        @Volatile var asked = false
        val go = threading.Event()
    }

    /** The publisher answers when it is told to. */
    fun slow(): Slow {
        forget()
        val s = Slow()
        addCleanup { s.go.set() }

        fun answer(h: Pretend) {
            s.asked = true
            s.go.wait(5)
            publisher(h)
        }

        server.answers["/walk1.mp3"] = ::answer
        return s
    }

    fun now(): Any? {
        val t = pl.queue[pl.index].track
        return if (t == number) "E" else t
    }

    /** What plays ends by itself, and the device stops. */
    fun ends(length: Int? = null): Any? {
        val length = length ?: (if (now() == "E") LENGTH else 200)
        poll("PLAYING", length - 2, length)
        poll("STOPPED", 0, length)
        until({ answered() })
        return if (pl.ended) "stops" else now()
    }

    @Test fun test_one_after_the_other() {
        put(AT)
        queue(1, "E", 2)
        assertEqual(ends(), "E")
        assertIn("/media/$number.mp3", dev.uri)
        assertEqual(pl._goesOn[1], BEGINS)
        assertEqual(ends(), 2)
        assertNotEqual((pl._goesOn or { listOf(0) })[0], pl._started, "music begins at its start")
        assertEqual(place(), Pair(0, 1), "it was heard to its end")
        assertEqual(ends(), "stops")
        assertNotIn("SetNextAVTransportURI", dev.calls)
    }

    @Test fun test_only_music_is_sent_ahead() {
        queue(1, 2, "E")
        poll("PLAYING", 5, 200)
        assertEqual(dev.calls.count { it == "SetNextAVTransportURI" }, 1)
        pl.move(2, 1)
        assertEqual(pl.nextQueued, null, "the one that waited there is taken back")
    }

    @Test fun test_repeat_all_with_any_music() {
        for ((tracks, starts, then) in listOf(
            Triple(arrayOf<Any?>(1, "E"), 1, 1), Triple(arrayOf<Any?>("E", 1), 1, "E"), Triple(arrayOf<Any?>("E"), 0, "stops"),
            Triple(arrayOf<Any?>("E", "E"), 1, "stops"),
        )) {
            subTest(msg = tracks.joinToString(" ")) {
                put(0)
                queue(*tracks, start = starts, repeat = "all")
                assertEqual(ends(), then)
            }
        }
    }

    @Test fun test_repeat_one_is_for_music() {
        queue("E", 1, repeat = "one")
        assertEqual(ends(), 1)
        assertEqual(ends(), 1)
    }

    @Test fun test_shuffle_mixes_and_gives_the_order_back() {
        queue(1, "E", 2)
        patch(random, "shuffle", { x: MutableList<Any?> -> x.reverse() }) {
            pl.setShuffle(true)
        }
        assertEqual(pl.queue.map { e -> e.track }, listOf(1, 2, number))
        pl.setShuffle(false)
        assertEqual(pl.queue.map { e -> e.track }, listOf(1, number, 2))
    }

    @Test fun test_back_into_an_episode_goes_to_its_place() {
        put(AT)
        queue("E", 1, start = 1)
        poll("PLAYING", 1, 200)
        pl.previous()
        until({ answered() })
        assertEqual(Pair(now(), pl._goesOn[1]), Pair("E", BEGINS))
    }

    @Test fun test_after_this_album_is_after_the_episode() {
        queue("E", 1, 2)
        poll("PLAYING", 10)
        pl.setSleep(null, "album")
        poll("PLAYING", LENGTH - 2)
        val plays = dev.calls.count { it == "Play" }
        poll("STOPPED", 0)
        assertEqual(Pair(dev.calls.count { it == "Play" }, pl.state()["playing"]), Pair(plays, false))
    }

    // ── one that cannot be had ──

    @Test fun test_passed_over() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404) }
        queue(1, "E", 2)
        poll("PLAYING", 198, 200)
        poll("STOPPED", 0, 200)
        until({ eq(now(), 2) })
        assertNotIn("/media/$number", dev.uri)
        assertIn("could not be had", pl.state()["error"])
    }

    @Test fun test_all_of_them_gone_it_stops_and_says_why() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404) }
        queue(1, "E", "E", "E")
        poll("PLAYING", 198, 200)
        poll("STOPPED", 0, 200)
        until({ "3 episodes in a row could not be had" in pl.state().str("error") })
        assertFalse(pl.state()["playing"])
    }

    @Test fun test_the_later_word_wins_while_its_publisher_is_asked() {
        for ((name, press, left) in listOf(
            Triple("stop", { pl.stop() }, null),
            Triple("pause", { pl.pause() }, null),
            Triple("other music", { pl.playTracks(listOf(2L)) }, 2),
        )) {
            subTest(msg = name) {
                val slow = this.slow()
                queue(1, "E")
                poll("PLAYING", 198, 200)
                poll("STOPPED", 0, 200)
                until({ slow.asked })
                val began = time.monotonic()
                press()
                assertLess(time.monotonic() - began, 1, "no lock is held")
                assertFalse(if (left == null) pl.state()["playing"] else false, "shown as it is wanted at once")
                slow.go.set()
                time.sleep(0.2)
                assertNotIn("/media/$number", dev.uri)
                if (left != null) {
                    assertEqual(now(), left)
                }
            }
        }
    }

    @Test fun test_nobody_is_asked_before_its_turn() {
        patch(podcastrelay, "file", sideEffect = AssertionError("asked")) {
            queue(1, "E", 2)
            pl.add(listOf(number))
            pl.setShuffle(true)
            pl.setShuffle(false)
            pl.queueView()
            poll("PLAYING", 20, 200)
        }
    }

    // ── two people ──

    @Test fun test_who_does_not_follow_it_leaves_no_trace() {
        val other = profiles.add("Bo", null)
        put(AT)
        queue("E", 1)
        pl.transport = "STOPPED"
        profiles.use(other) {
            pl.resume()
        }
        poll("PLAYING", 900)
        later()
        poll("PLAYING", 940)
        poll("PAUSED_PLAYBACK", 950)
        assertEqual(Pair(place(), place(other)), Pair(Pair(AT, 0), null))
        assertEqual(pl.queue[1].by, other, "the music is theirs")
    }

    @Test fun test_no_trace_also_after_a_restart() {
        val kept = root / "queue.json"; val other = profiles.add("Bo", null)
        put(AT)
        pl = aPlayer(kept)
        queue("E", 1)
        pl.transport = "STOPPED"
        profiles.use(other) {
            pl.resume()
        }
        pl._saveQueue()
        pl = aPlayer(kept)
        assertEqual(pl.queue[0].ear, other)
        for (at in listOf(900, 940, 980)) {
            poll("PLAYING", at)
            later()
        }
        poll("PAUSED_PLAYBACK", 990)
        assertEqual(Pair(place(), place(other)), Pair(Pair(AT, 0), null))
        assertNotIn("position", pl.queueView()["items"][0])
        pl._pausedAt = time.time() - player.PAUSE_ENDS_LISTEN - 1
        pl.resume()
        assertEqual(pl.queue[0].ear, "", "theirs again")
    }

    @Test fun test_position_only_for_whose_it_is() {
        val other = profiles.add("Bo", null)
        put(AT)
        queue(1, "E")
        val mine = pl.queueView()["items"]
        assertEqual(Triple(mine[1]["position"], mine[1]["played"], mine[1]["by"]), Triple(AT, false, "main"))
        assertNotIn("position", mine[0])
        val published = podcasts.episode(number)["published"]
        assertGreater(published, 0)
        assertEqual(Pair(mine[1]["published"], pl.queueView()["items"][1]["published"]), Pair(published, published), "a line says its day")
        assertNotIn("published", mine[0])
        val theirs = profiles.use(other) { pl.queueView().list<Dict>("items")[1] }
        assertFalse(setOf("position", "played").intersect(theirs.keys))
    }

    @Test fun test_only_music_is_in_the_history() {
        queue(1, "E", 2)
        for (_ in 0 until 3) {
            poll("PLAYING", 5, 200)
            ends()
        }
        assertEqual(database.query("SELECT track_path FROM u.listens /* every profile */").map { r -> r["track_path"] }.toMutableSet(), mutableSetOf("A/01.flac", "A/02.flac"))
    }

    @Test fun test_next_again_passes_the_one_that_is_asked_for() {
        val slow = this.slow()
        queue(1, "E", 2)
        poll("PLAYING", 20, 200)
        pl.next()
        until({ slow.asked })
        assertEqual(Pair(now(), pl.state()["playing"]), Pair("E", true), "what was chosen is what is shown")
        pl.next()
        slow.go.set()
        time.sleep(0.2)
        assertEqual(now(), 2)
    }

    @Test fun test_only_music_after_five_that_cannot_be_had() {
        val asked = sharedList<Any?>()
        server.answers["/walk1.mp3"] = { h: Pretend -> Pair(asked.add(1), h.say(404)) }
        patch(podcastrelay, "AGAIN", 0.0) {
            queue(1, *Array(9) { "E" }, 2)
            assertEqual(ends(), 2)
        }
        assertEqual(len(asked), player.MISSING_MOST)
    }

    @Test fun test_a_list_that_begins_with_one_that_is_gone() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404) }
        queue("E", 1, 2)
        assertEqual(Pair(now(), pl.state()["queue_length"]), Pair(1, 3))
        assertRaises<UpnpError> {
            queue("E")
        }
        assertEqual(pl.state()["queue_length"], 3, "nothing changed")
    }

    @Test fun test_turned_off_the_music_goes_on() {
        queue(1, "E", 2)
        poll("PLAYING", 20, 200)
        patch(podcasts, "ready", { false }) {
            assertEqual(ends(), 2)
        }
    }

    @Test fun test_a_long_queue_is_quick() {
        database.lock().hold {
            val c = database.conn()
            c.executemany(
                "INSERT INTO u.podcast_episodes (podcast, key, title, url, notes, links, seen, place, published, duration)" +
                " VALUES (1, ?, ?, '', '', '', 1, 9, 1, 60)",
                (0 until 5000).map { n -> Pair("k$n", "Walk $n") },
            )
            c.commit()
        }
        val episodes = database.query("SELECT id FROM u.podcast_episodes").map { r -> podcasts.number(r.long("id")) }
        pl.playTracks(listOf(1L) + List(4) { episodes }.flatten())
        database.lock().hold {
            database.conn().execute("DELETE FROM u.podcast_episodes")
        }
        val statements = sharedList<Any?>()
        database.conn().setTraceCallback { said -> statements.add(said) }
        addCleanup { database.conn().setTraceCallback(null) }
        pl.state()
        assertEqual(pl.queueView()["items"][0]["id"], 1)
        assertLess(len(statements), 300, "read in parts, not one by one")
    }

    // ── chosen, and its publisher has not answered yet ──

    /** An episode is tapped while the first track plays. The publisher takes its time. */
    fun chosen(vararg tracks: Any?, pos: Int = 1, at: Int = 60): Slow {
        val slow = this.slow()
        queue(*(if (tracks.isEmpty()) arrayOf<Any?>(1, "E", 2) else tracks))
        poll("PLAYING", at, 200)
        pl.jump(pos)
        until({ slow.asked })
        return slow
    }

    fun answers(slow: Slow) {
        slow.go.set()
        until({ answered() })
    }

    fun starts(): String {
        return if (pl.transport == "TRANSITIONING") dev.uri else ""
    }

    @Test fun test_tapped_twice_it_plays() {
        val slow = chosen()
        pl.jump(1)
        answers(slow)
        assertIn("/media/$number", starts())
        assertTrue(pl.state()["playing"])
    }

    @Test fun test_play_is_nothing_new_meanwhile() {
        val slow = chosen()
        pl.resume()
        assertEqual(now(), "E")
        answers(slow)
        assertIn("/media/$number", starts())
    }

    @Test fun test_tapped_while_another_source_plays() {
        val slow = this.slow()
        queue(1, "E")
        pl.external = true; pl.transport = "PLAYING"
        pl.jump(1)
        assertFalse(pl.state()["external"])
        answers(slow)
        assertIn("/media/$number", starts())
    }

    @Test fun test_a_look_at_the_device_changes_nothing_meanwhile() {
        val slow = chosen()
        for ((state, rel) in listOf(Pair("PLAYING", 61), Pair("STOPPED", 0), Pair("STOPPED", 0))) {
            poll(state, rel, 200)
            val s = pl.state()
            assertEqual(Triple(now(), s["playing"], s["error"]), Triple("E", true, ""))
        }
        answers(slow)
        assertIn("/media/$number", starts())
    }

    @Test fun test_paused_and_played_again_it_is_the_same_one_at_its_place() {
        for (press in listOf<() -> Any?>({ pl.pause() }, { pl.stop() }, { pl.goToSleep() })) {
            put(AT)
            val slow = chosen(1, "E")
            press()
            val s = pl.state()
            assertEqual(Triple(now(), s["playing"], s["position"]), Triple("E", false, BEGINS))
            slow.go.set()
            time.sleep(0.1)
            assertNotIn("/media/$number", dev.uri)
            pl.resume()
            until({ answered() })
            assertIn("/media/$number", starts())
            assertEqual(pl._goesOn[1], BEGINS)
        }
    }

    @Test fun test_a_seek_meanwhile_is_where_it_begins() {
        put(AT)
        val slow = chosen()
        pl.seek(600.0)
        pl.jumpBy(30.0)
        answers(slow)
        assertEqual(pl._goesOn[1], 630)
    }

    @Test fun test_it_goes_along_to_another_device() {
        put(AT)
        val slow = chosen()
        val moved: Dict
        pl.lock.hold {
            moved = pl._handOver()
        }
        slow.go.set()
        time.sleep(0.1)
        assertEqual(Triple(moved["mode"], moved["index"], moved["at"]), Triple("play", 1, BEGINS))
        assertNotIn("/media/$number", dev.uri)
        pl.lock.hold {
            pl._takeOver(moved)
        }
        until({ answered() })
        assertIn("/media/$number", starts())
        assertEqual(pl._goesOn[1], BEGINS)
    }

    @Test fun test_another_queue_comes_meanwhile() {
        val slow = chosen()
        val moved = dictOf("queue" to player._entries(listOf(1L, 2L)).toMutableList(), "index" to 0, "cursor" to null, "at" to 0.0, "mode" to "pause")
        pl.lock.hold {
            pl._takeOver(moved)
        }
        slow.go.set()
        time.sleep(0.1)
        assertEqual(Pair(now(), pl.state()["playing"]), Pair(1, false))
        assertIn("/media/1.", dev.uri)
    }

    @Test fun test_podcasts_are_turned_off_meanwhile() {
        val slow = chosen()
        switch(false)
        slow.go.set()
        time.sleep(0.1)
        assertEqual(Triple(pl.queue.map { e -> e.track }, now(), pl.state()["playing"]), Triple(listOf(1, 2), 2, false))
    }

    @Test fun test_it_is_what_plays_for_the_rest_of_the_server() {
        val slow = chosen()
        patch(player, "_zones", mutableMapOf("x" to pl)) {
            assertTrue(player.anythingPlays())
        }
        answers(slow)
    }

    @Test fun test_the_device_refuses_it_then() {
        val slow = chosen()
        val real = dev.call

        fun call(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "SetAVTransportURI") {
                throw UpnpError("no answer")
            }
            return real(service, action, args)
        }

        dev.call = ::call
        answers(slow)
        val s = pl.state()
        assertEqual(Triple(now(), s["playing"], s["error"]), Triple("E", false, "no answer"))
        dev.call = real
        poll("STOPPED", 0, 200)
        assertEqual(Pair(now(), pl.state()["error"]), Pair("E", "no answer"), "a look at the device does not go on with another one")
        pl.resume()
        assertIn("/media/$number", starts())
    }

    @Test fun test_a_device_that_does_not_answer_keeps_its_music() {
        slow()
        val other = profiles.add("Bo", null)
        queue(1, "E", 2)
        poll("PLAYING", 60, 200)
        patch(dev, "call", sideEffect = UpnpError("no answer")) { profiles.use(other) {
            assertRaises<UpnpError> { pl.jump(1) }
        } }
        assertEqual(Triple(now(), pl.queue.map { e -> e.by }.toMutableSet(), pl._asking), Triple(1, mutableSetOf("main"), null))
    }

    // ── said, and counted ──

    @Test fun test_a_list_says_what_it_began_without() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404) }
        queue("E", 1)
        assertIn("could not be had", pl.state()["error"])
    }

    @Test fun test_the_last_one_is_gone_and_that_stays_said() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404) }
        queue(1, "E")
        poll("PLAYING", 60, 200)
        pl.next()
        until({ answered() })
        poll("STOPPED", 0, 200)
        val s = pl.state()
        assertEqual(Pair(now(), s["playing"]), Pair("E", false))
        assertIn("could not be had", s["error"])
        pl.resume()
        assertEqual(now(), "E", "not heard yet: Play tries it again")
        until({ answered() })
    }

    @Test fun test_next_after_five_asks_again() {
        server.answers["/walk1.mp3"] = { h: Pretend -> h.say(404) }
        var at = 0
        patch(podcastrelay, "AGAIN", 0.0) {
            queue(1, *Array(9) { "E" })
            ends()
            until({ "in a row" in pl.state().str("error") })
            at = pl.index
            server.answers["/walk1.mp3"] = ::publisher
            pl.next()
            until({ answered() })
        }
        assertEqual(Pair(pl.index, pl.state()["playing"]), Pair(at + 1, true))
    }

    @Test fun test_a_track_that_cannot_be_played_before_a_slow_one() {
        val slow = this.slow()
        queue(1, "E")
        poll("STOPPED", 0, 200)
        pl.lock.hold {
            pl._silentStart = pl._silentStart!! - (player.NOT_PLAYED_SECONDS + 1)
        }
        for (_ in 0 until 4) {
            poll("STOPPED", 0, 200)
        }
        assertEqual(Triple(now(), pl.state()["playing"], pl.userStopped), Triple("E", true, false))
        answers(slow)
        assertIn("/media/$number", starts())
    }

    // ── whose place ──

    fun boListens(vararg tracks: Any?, name: String = "Bo", repeat: String? = null): String {
        val other = profiles.add(name, null)
        put(AT)
        queue(*tracks, repeat = repeat)
        pl.transport = "STOPPED"
        profiles.use(other) {
            pl.resume()
        }
        until({ answered() })
        return other
    }

    @Test fun test_who_follows_it_picks_another_one_while_somebody_else_listens() {
        boListens("E", "E", repeat = "all")
        poll("PLAYING", 300)
        val slow = this.slow()
        pl.jump(1)
        for (_ in 0 until 3) {
            later()
            poll("PLAYING", 900)
        }
        pl.pause()
        assertEqual(place(), Pair(AT, 0), "nobody else's place")
        slow.go.set()
        time.sleep(0.1)
    }

    @Test fun test_who_follows_it_goes_on_at_their_own_place() {
        for (how in listOf("paused", "slept", "stopped")) {
            subTest(msg = how) {
                boListens("E", name = how)
                poll("PLAYING", 1800)
                poll("PLAYING", 300)
                if (how == "stopped") {
                    poll("STOPPED", 0)
                } else {
                    poll("PAUSED_PLAYBACK", 300)
                    pl._pausedAt = time.time() - player.PAUSE_ENDS_LISTEN - 1
                    if (how == "slept") {
                        pl._slept = Pair(pl.queue[0].entry, 300.0)
                    }
                }
                pl.resume()
                assertEqual(Triple(pl._goesOn[1], pl.queue[0].ear, place()), Triple(BEGINS, "", Pair(AT, 0)))
            }
        }
    }

    @Test fun test_nothing_is_promised_to_who_leaves_no_trace() {
        boListens("E")
        poll("PLAYING", 1800)
        assertFalse(pl.state()["track"]["meters_coming"])
        assertEqual(pl._leadsTo, 0, "moved back on the device itself, it stays there")
    }

    /** The publisher has not answered: what is pressed, which entry is on then, for whom, and what is kept. */
    @Test fun test_that_very_moment() {
        val bo = profiles.add("Bo", null)  // does not follow the podcast

        fun playBy(who: String) {
            profiles.use(who) {
                pl.resume()
            }
        }

        fun restarts() {
            pl._saveQueue()
            pl._asking = null  // its threads end with it
            pl = aPlayer(pl.queueFile)
        }

        fun off() {
            switch(false)
        }

        class Moment(val does: () -> Any?, val on: Any, val plays: Boolean, val starts: Boolean)

        val moments = mapOf(  // what: (how, the current one, plays, it starts after all)
            "nothing" to Moment({ null }, "E", true, true),
            "stop" to Moment({ pl.stop() }, "E", false, false),
            "pause" to Moment({ pl.pause() }, "E", false, false),
            "another choice" to Moment({ pl.playTracks(listOf(2L)) }, 2, true, false),
            "next" to Moment({ pl.next() }, 2, true, false),
            "somebody else presses Play" to Moment({ playBy(if (who == "main") bo else "main") }, "E", true, true),
            "podcasts are turned off" to Moment(::off, 2, false, false),
            "the server stops" to Moment(::restarts, "E", false, false),
        )
        for ((n, x_) in moments.entries.withIndex()) {
            val (what, moment) = x_
            for (w in listOf("main", bo)) {
                who = w
                subTest("who" to who, msg = what) {
                    pl = aPlayer(root / "q$n$who.json")
                    put(AT)
                    val slow = this.slow()
                    queue(1, "E", 2)
                    poll("PLAYING", 60, 200)
                    pl.pause()
                    poll("PAUSED_PLAYBACK", 60, 200)
                    pl._pausedAt = time.time() - player.PAUSE_ENDS_LISTEN - 1  // long ago: whoever goes on takes it over
                    profiles.use(who) {
                        pl.jump(1)
                    }
                    until({ slow.asked })
                    var asked = pl.queue[1]
                    moment.does()
                    slow.go.set()
                    until({ answered() })
                    time.sleep(0.05)
                    val s = pl.state()
                    assertEqual(Pair(now(), s["playing"]), Pair(moment.on, moment.plays))
                    assertEqual("/media/${this.number}" in dev.uri, moment.starts)
                    if (moment.on == "E") {
                        asked = pl.queue[pl.index]
                    }
                    assertEqual(Pair(asked.by, asked.ear), Pair("main", if (who == "main") "" else bo), "who chose it, and nobody else")
                    assertEqual(Pair(place(), place(bo)), Pair(Pair(AT, 0), null), "not heard yet: every place is as it was")
                    if (what == "podcasts are turned off") {
                        switch(true)
                    }
                }
            }
        }
    }

    /** The device is still being stopped, or the track before has just ended: no pause is lost. */
    @Test fun test_a_pause_that_comes_as_it_is_chosen() {
        for (refused in listOf(false, true)) {
            subTest("refused" to refused) {
                val slow = this.slow()
                queue(1, "E")
                poll("PLAYING", 60, 200)
                val real = dev.call; val stops = threading.Event(); val go = threading.Event()

                fun call(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
                    if (action == "Stop") {
                        stops.set()
                        go.wait(5)
                    }
                    if (action == "Pause" && refused) {
                        throw UpnpError("not now", code = "701")
                    }
                    return real(service, action, args)
                }

                dev.call = ::call
                val tap = threading.Thread(target = { pl.jump(1) })
                tap.start()
                stops.wait(5)
                val pause = threading.Thread(target = { pl.pause() })
                pause.start()
                time.sleep(0.1)
                go.set()
                tap.join(5)
                pause.join(5)
                dev.call = real
                slow.go.set()
                time.sleep(0.2)
                assertEqual(Pair(now(), pl.state()["playing"]), Pair("E", false))
                assertNotIn("/media/$number", dev.uri)
            }
        }
    }

    @Test fun test_a_pause_on_its_way_as_the_track_ends() {
        val slow = this.slow()
        queue(1, "E")
        poll("PLAYING", 198, 200)
        val real = dev.call

        fun call(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Pause") {
                dev.call = real
                poll("STOPPED", 0, 200)  // its end is seen meanwhile
            }
            return real(service, action, args)
        }

        dev.call = ::call
        pl.pause()
        slow.go.set()
        time.sleep(0.2)
        assertFalse(pl.state()["playing"])
        assertNotIn("/media/$number", dev.uri)
    }

    @Test fun test_many_taps_are_no_missing_episode() {
        val slow = chosen()
        for (_ in 0 until 7) {
            pl.jump(1)
        }
        time.sleep(0.6)
        assertEqual(Pair(now(), pl.state()["error"]), Pair("E", ""))
        answers(slow)
        assertIn("/media/$number", starts())
    }

    @Test fun test_a_calibration_begins_meanwhile() {
        put(AT)
        val slow = chosen()
        addCleanup { calibrate._runs.pop(dev.udn, null) }
        patch(calibrate, "clickFile") { patch(calibrate, "_follow") {
            calibrate.start(pl)
        } }
        slow.go.set()
        time.sleep(0.2)
        assertIn("/calibration/", dev.uri, "the clicks play on")
        calibrate._restore(calibrate._runs[dev.udn]!!)
        until({ answered() })
        assertIn("/media/$number", dev.uri, "and it begins when the music comes back")
        assertEqual(pl._goesOn[1], BEGINS)
    }

    @Test fun test_the_device_is_late_after_a_pause() {
        val slow = chosen()
        pl.pause()
        slow.go.set()
        val old = dev.uri
        for (_ in 0 until 2) {
            poll("PLAYING", 61, 200)
            assertEqual(Pair(now(), pl.state()["playing"]), Pair("E", false))
        }
        dev.calls.clear()
        pl._unaskedAt -= player.SETTLES
        poll("PLAYING", 66, 200)
        assertEqual(Pair(dev.calls.count { it == "Pause" }, now()), Pair(1, "E"), "it did not stop: told once more")
        poll("PAUSED_PLAYBACK", 66, 200)
        assertEqual(Pair(now(), dev.uri), Pair("E", old))
        pl.resume()
        until({ answered() })
        assertIn("/media/$number", starts())
    }

    @Test fun test_played_on_the_device_itself_after_a_pause() {
        val slow = chosen()
        pl.pause()
        slow.go.set()
        poll("STOPPED", 0, 200)
        poll("PLAYING", 1, 200)
        assertEqual(Pair(now(), pl.state()["playing"]), Pair(1, true), "its own remote")
    }

    @Test fun test_the_device_was_away_after_a_pause_and_is_played_there_later() {
        val slow = chosen()
        pl.pause()
        slow.go.set()
        pl._unaskedAt -= 7200.0
        dev.calls.clear()
        poll("PLAYING", 1, 200)
        assertEqual(Triple(now(), pl.state()["playing"], dev.calls.count { it == "Pause" }), Triple(1, true, 0))
    }

    @Test fun test_the_device_is_told_to_stop_also_when_it_was_last_seen_stopped() {
        queue(1, "E")
        val slow = this.slow()
        pl.transport = "STOPPED"; dev.transport = "PLAYING"
        dev.calls.clear()
        pl.jump(1)
        assertIn("Stop", dev.calls)
        pl.stop()
        slow.go.set()
    }

    @Test fun test_a_list_is_paused_while_it_waits_for_a_place() {
        queue(1)
        patch(podcastrelay, "file", sideEffect = podcastrelay.Failed(503)) {
            val play = threading.Thread(target = { queue("E", 2) })
            play.start()
            time.sleep(0.1)
            dev.transport = "PAUSED_PLAYBACK"
            pl.pause()
            play.join(3)
        }
        assertEqual(Triple(now(), pl.state()["playing"], pl.state()["error"]), Triple("E", false, ""))
    }

    // ── asked for by a page or another client ──

    fun says(what: String, who: String, vararg body: Pair<String, Any?>): Pair<Int, Dict> {
        val (status, _, answer) = patch(player, "zoneFor", { pl }) {
            ask(
                home, "POST", "/api/player/$what", json.dumps(dictOf(*body)), "X_Wax_Client" to "c1", "X_Wax_Profile" to who, "Content_Type" to "application/json",
            )
        }
        return Pair(status, if (answer.startsWith(b("{"))) json.loads(answer) as Dict else dictOf())
    }

    /** `who`: "main", when none is named. */
    fun says(what: String, vararg body: Pair<String, Any?>) = says(what, "main", *body)

    fun tracks(): List<Any?> {
        return pl.queue.map { e -> if (e.track == number) "E" else e.track }
    }

    @Test fun test_the_request_to_play() {
        val n = number; val gone = number + 500
        for ((ids, index, queue, on, missing) in listOf(
            listOf(listOf(1, n, 2), 0, listOf(1, "E", 2), 1, 0),
            listOf(listOf(1, n, 2), 1, listOf(1, "E", 2), "E", 0),
            listOf(listOf(gone, 1, n), 0, listOf(1, "E"), 1, 1),
            listOf(listOf(1, gone, n), 1, listOf(1, "E"), "E", 1),
            listOf(listOf(1, n, gone), 2, listOf(1, "E"), "E", 1),
            listOf(listOf(gone, 2, gone), 9, listOf(2), 2, 2),
        )) {
            subTest("ids" to ids, "index" to index) {
                val (status, state) = says("play", "track_ids" to ids, "index" to index)
                assertEqual(listOf(status, tracks(), now(), state["missing"]), listOf(200, queue, on, missing))
            }
        }
    }

    @Test fun test_music_alone_is_answered_as_before() {
        for (ids in listOf(listOf(1, 2), listOf("1", 2.0))) {
            val (status, state) = says("play", "track_ids" to ids)
            assertEqual(Triple(status, tracks(), "missing" in state), Triple(200, listOf(1, 2), false))
        }
        assertNotIn("missing", says("queue/add", "track_ids" to listOf(1))[1])
    }

    @Test fun test_numbers_are_whole_when_an_episode_is_among_them() {
        queue(1)
        for (ids in listOf(listOf(1, str(number)), listOf(1, float(number)), listOf("1", number), listOf(true, number), listOf(1.5, number))) {
            for (what in listOf("play", "queue/add")) {
                subTest("ids" to ids, msg = what) {
                    assertEqual(says(what, "track_ids" to ids)[0], 400)
                }
            }
        }
        assertEqual(tracks(), listOf(1))
    }

    @Test fun test_only_numbers_that_can_be_one() {
        queue(1)
        for (n in listOf(-1, json.loads("9223372036854775808"), float("inf"), "x")) {
            for (what in listOf("play", "queue/add")) {
                subTest("n" to n, msg = what) {
                    assertEqual(says(what, "track_ids" to listOf(2, n))[0], 400)
                }
            }
        }
        assertEqual(tracks(), listOf(1))
    }

    @Test fun test_the_request_to_add() {
        patch(podcastrelay, "file", sideEffect = AssertionError("no publisher is asked")) {
            queue(1, 2)
            assertEqual(says("queue/add", "track_ids" to listOf(number, number + 500), "where" to "next")[1]["missing"], 1)
            assertEqual(tracks(), listOf(1, "E", 2))
            assertEqual(says("queue/add", "track_ids" to listOf(number))[1]["missing"], 0)
            assertEqual(tracks(), listOf(1, "E", 2, "E"))
        }
    }

    @Test fun test_only_who_follows_it_puts_it_in() {
        val other = profiles.add("Bo", null)
        queue(1)
        assertEqual(says("queue/add", other, "track_ids" to listOf(number))[0], 404)
        assertEqual(says("queue/add", other, "track_ids" to listOf(number, 2))[1]["missing"], 1)
        assertEqual(tracks(), listOf(1, 2))
        podcasts.remove(1)
        assertEqual(says("play", "track_ids" to listOf(number))[0], 404)
        podcasts.restore(1)
        renderers.saveSettings("podcasts" to false)
        assertEqual(says("play", "track_ids" to listOf(number))[0], 404)
        assertEqual(says("play", "track_ids" to listOf(number, 2))[1]["missing"], 1)
    }

    @Test fun test_one_that_left_its_feed_is_not_put_in() {
        podcasts.like(number, true)
        database.lock().hold {
            database.conn().execute("UPDATE u.podcast_episodes SET gone = 5 WHERE id = ?", number - podcasts.NUMBERS)
            database.conn().commit()
        }
        assertEqual(says("play", "track_ids" to listOf(1, number))[1]["missing"], 1)
        assertEqual(tracks(), listOf(1))
    }

    @Test fun test_a_place_is_told_only_to_whose_it_is() {
        val other = profiles.add("Bo", null)
        put(AT)
        queue(1, "E")
        for ((who, place) in listOf(Pair<String, Int?>("main", AT), Pair<String, Int?>(other, null))) {
            profiles.use(who) {
                assertEqual(pl.queueView().list<Dict>("items")[1]["position"], place)
            }
        }
    }
}
