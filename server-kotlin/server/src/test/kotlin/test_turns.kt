/** Taking turns in one queue (server/turns.py): the order, and the player on a pretend device with it. */
package test_turns

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.upnp.*
import server.upnp.device.UpnpError
import testing.*

val S = 0; val L = 1; val T = 2; val M = 3


class OrderTest : TestCase() {
    /** `songs`: letters of who added them, as they stand now; the answer says which of each one's. */
    fun of(songs: String, after: Int?, people: List<Int> = listOf(S, L, T, M)): String {
        val n = mutableMapOf<Char, Int>(); val named = mutableListOf<String>()
        for (who in songs) {
            n[who] = n.get(who, 0) + 1
            named.add("$who${n[who]}")
        }
        return " ".join(turns.order(named, { s -> "SLTM".indexOf(s[0]) }, people.toMutableList(), after))
    }

    @Test fun test_one_song_for_each_round_and_round() {
        assertEqual(of("SSLLTT", int(S)), "L1 T1 S1 L2 T2 S2")
    }

    @Test fun test_who_has_nothing_is_passed_over_and_an_album_goes_on_alone() {
        assertEqual(of("SSSSL", int(S)), "L1 S1 S2 S3 S4")
        assertEqual(of("SSSSL", int(L)), "S1 L1 S2 S3 S4")
    }

    @Test fun test_somebody_new_gets_a_turn_in_this_round() {
        assertEqual(of("SSLLM", int(S)), "L1 M1 S1 L2 S2")
    }

    @Test fun test_nobody_known_before_them() {
        assertEqual(of("LLS", null), "S1 L1 L2")
        assertEqual(of("", int(S)), "")
    }

    @Test fun test_it_is_the_same_when_asked_again_and_after_each_song() {
        val dice = random.Random(7)
        for (_ in 0 until 300) {
            val songs = (0 until dice.randrange(14)).map { n -> Pair(dice.randrange(4), n) }
            var before = dice.randrange(4)
            val told = turns.order(songs, { s -> s.first }, listOf(S, L, T, M), before).toMutableList()
            assertEqual(told.sortedWith(::compare), songs.sortedWith(::compare))
            assertEqual(told.filter { s -> s.first == L }, songs.filter { s -> s.first == L }, "each one's own order stays")
            while (told.isNotEmpty()) {
                assertEqual(turns.order(told, { s -> s.first }, listOf(S, L, T, M), before), told)
                before = told.removeAt(0).first
            }
        }
    }
}


/** On the devices and with the tracks of the queue's own cases. */
@RunWith(OwnTests::class)  // those run in their own file
class PlayerTurnsTest : test_queue_cases.QueueCasesTest() {
    lateinit var all: List<Long>
    lateinit var home: List<Long>
    var lea = 0L
    var tom = 0L

    override fun setUp() {
        past = 0.0; dealt = 0
        begin(true)
        all = ids.values.toList()
        home = all.cut(0, 4); lea = all[4]; tom = all[5]
    }

    fun start(tracks: List<Long>? = null) {
        pl.playTracks(tracks ?: home)
        look()
        pl.beginTurns()
        for (guest in listOf(L, T)) {
            pl.joins(guest)
        }
    }

    fun guests(): String {
        return pl.queue.map { e -> if (e.uncounted && e.guest == 0) "-" else "SLTM".at(e.guest) }.joinToString("")
    }

    fun adds(vararg who: Int) = who.map { g -> pl.guestAdds(if (g == L) lea else tom, g, profiles.MAIN, 10) }

    fun refuses(action: String, block: () -> Unit) {
        val call = dev.call

        fun no(service: Any?, asked: Any?, vararg args: Pair<String, Any?>): Any? {
            if (asked == action) {
                throw UpnpError("no")
            }
            return call(service, asked, args)
        }

        patch(dev, "call", ::no) { block() }
    }

    fun nextSent() = pl.queue[pl.index + 1].entry

    @Test fun test_a_guests_song_comes_after_the_one_that_plays() {
        start()
        assertTrue(pl.guestAdds(lea, L, profiles.MAIN, 10))
        assertTrue(pl.guestAdds(lea, L, profiles.MAIN, 10))
        assertTrue(pl.guestAdds(tom, T, profiles.MAIN, 10))
        assertEqual(guests(), "SLTSLSS")
        assertIn("e=${nextSent()}", dev.nextUri, "the device has the new next one")
        dev.trackEnds()
        look()
        assertEqual(Pair(pl.index, guests()), Pair(1, "SLTSLSS"))
    }

    @Test fun test_near_the_end_the_next_one_stays() {
        start()
        val nxt = nextSent()
        goes(test_queue_cases.LENGTH - 10)
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        assertEqual(Pair(nextSent(), guests()), Pair(nxt, "SSLSS"))
    }

    @Test fun test_so_many_and_no_more() {
        start()
        assertEqual((0 until 3).map { _ -> truthy(pl.guestAdds(lea, L, profiles.MAIN, 2)) }, listOf(true, true, false))
        for (who in listOf(M, S, -1)) {
            assertRaises<UpnpError> {
                pl.guestAdds(lea, who, profiles.MAIN, 2)
            }
        }
    }

    @Test fun test_only_their_own_and_only_while_it_waits() {
        start()
        val e = pl.guestAdds(lea, L, profiles.MAIN, 10)!!
        assertFalse(pl.guestTakesBack(e, T))
        assertFalse(pl.guestTakesBack(pl.queue[2].entry, S))
        pl.next()
        assertFalse(pl.guestTakesBack(e, L), "it plays")
        val other = pl.guestAdds(lea, L, profiles.MAIN, 10)!!
        assertTrue(pl.guestTakesBack(other, L))
        assertEqual(guests(), "SLSSS")
    }

    @Test fun test_somebody_leaves() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.next()
        pl.leaves(L)
        assertEqual(Triple(guests(), pl.index, pl.state()["playing"]), Triple("SLSSS", 1, true))
        adds(T)
        assertEqual(guests(), "SLTSSS", "the round goes on after the place of who left")
        pl.leaves(S)
        pl.joins(L)
        for (who in listOf(L, S)) {
            assertRaises<UpnpError> {
                adds(who)
            }
        }
    }

    @Test fun test_something_else_is_played_and_the_guests_songs_stay() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.playTracks(all.cut(6, 9), 1)
        assertEqual(Pair(guests(), pl.index), Pair("SSLS", 1))
        pl.playTracks(all.cut(6, 9), 0, shuffle = true)
        assertEqual(Triple(guests(), pl.shuffle, pl.queue[0].track), Triple("SLSS", false, all[6]))
    }

    @Test fun test_a_refused_play_leaves_the_queue_as_it_was() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        val was = pl.queue.map { e -> e.entry }
        patch(pl, "_playAt", sideEffect = UpnpError("no")) { assertRaises<UpnpError> {
            pl.playTracks(all.cut(6, 9))
        } }
        assertEqual(pl.queue.map { e -> e.entry }, was)
    }

    @Test fun test_a_tap_further_down_loses_no_guests_song() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.guestAdds(tom, T, profiles.MAIN, 10)
        val wanted = pl.queue[4]
        pl.jump(4, wanted.entry)
        assertIs(pl.queue[pl.index], wanted)
        assertEqual(guests().cut(pl.index), "SLTS")
    }

    @Test fun test_moving_counts_among_ones_own() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.guestAdds(tom, T, profiles.MAIN, 10)
        val (a, b, c) = pl.queue.filter { e -> e.guest == 0 }.map { e -> e.entry }.cut(1)
        assertEqual(guests(), "SLTSSS")
        pl.move(5, 4, c)
        pl.move(4, 3, c)
        assertEqual(pl.queue.filter { e -> e.guest == 0 }.map { e -> e.entry }.cut(1), listOf(c, a, b))
        pl.move(3, 5, c)
        assertEqual(pl.queue.filter { e -> e.guest == 0 }.map { e -> e.entry }.cut(1), listOf(a, b, c))
        pl.move(3, 2, a)  // past a guest's: already the first of the house
        assertEqual(Pair(guests(), pl.queue[3].entry), Pair("SLTSSS", a))
        assertRaises<UpnpError> {
            pl.move(1, 2, pl.queue[1].entry)
        }
    }

    @Test fun test_repeat_and_shuffle_rest_and_come_back() {
        pl.playTracks(home)
        pl.setRepeat("all")
        pl.setShuffle(true)
        val order = pl.queue.map { e -> e.entry }
        pl.beginTurns()
        assertEqual(Triple(pl.repeat, pl.shuffle, pl.queue.map { e -> e.entry }), Triple("off", false, order))
        for (change in listOf({ pl.setRepeat("one") }, { pl.setShuffle(true) })) {
            assertRaises<UpnpError> {
                change()
            }
        }
        pl.endTurns()
        assertEqual(Triple(pl.repeat, pl.shuffle, pl.queue.map { e -> e.entry }), Triple("all", true, order))
        pl.setShuffle(false)
        assertEqual(pl.queue.map { e -> e.entry }, order)
    }

    @Test fun test_the_end_keeps_the_songs_and_forgets_whose() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.endTurns()
        assertEqual(guests(), "S-SSS")
        assertIsNone(pl.turns)
    }

    @Test fun test_a_guests_song_counts_for_nobody_and_ones_own_does() {
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        pl.next()
        val n = len(heardRows())
        patch(userdata, "recordPlay") { plays ->
            listenThrough()
            assertEqual(Pair(len(heardRows()), plays.callCount), Pair(n, 0))
            pl.next()
            listenThrough()
            assertEqual(Pair(len(heardRows()), plays.callCount), Pair(n + 1, 1))
        }
    }

    fun heardRows(): List<Any?> {
        return database.query("SELECT id FROM u.listens /* every profile */")
    }

    fun listenThrough() {
        look()
        for (at in 2 until 160 step 2) {
            pl._lastPoll -= 2
            dev.rel = at
            pl._poll()
        }
    }

    @Test fun test_after_a_start_nobody_takes_turns_and_it_still_does_not_count() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            pl.queueFile = Path(tmp) / "queue.json"
            pl.setRepeat("all")
            start()
            pl.guestAdds(lea, L, profiles.MAIN, 10)
            pl._saveQueue()
            val saved = json.loads(pl.queueFile!!.readText()) as Dict
            assertEqual(Pair(saved["guests"], saved["repeat"]), Pair(listOf(pl.queue[1].entry), "all"))
            val again = player.Player(pl.queueFile, poll = false)
            assertEqual(Triple(again.queue.map { e -> e.uncounted }, again.turns, again.repeat), Triple(listOf(false, true, false, false, false), null, "all"))
            assertEqual(again.queue.map { e -> e.guest }.toMutableSet(), mutableSetOf(0))
            for (odd in listOf("x", 5, null, dictOf("a" to 1))) {
                pl.queueFile!!.writeText(json.dumps(dictOf(*saved.pairs, "guests" to odd)))
                assertEqual(player.Player(pl.queueFile, poll = false).queue.map { e -> e.uncounted }.toMutableSet(), mutableSetOf(false))
            }
        }
    }

    @Test fun test_the_turns_go_along_to_another_device() {
        pl.playTracks(home)
        pl.setRepeat("all")
        start()
        pl.guestAdds(lea, L, profiles.MAIN, 10)
        val there = player.Player(poll = false)
        there.device = test_queue_cases.Renderer()
        pl.lock.hold {
            there._takeOver(pl._handOver())
        }
        assertEqual(Pair(pl.turns, there.turns), Pair(null, listOf(S, L, T)))
        assertEqual(Pair(pl.repeat, there.repeat), Pair("all", "off"))
        there.endTurns()
        assertEqual(there.repeat, "all")
        assertEqual(there.queue.map { e -> e.uncounted }, listOf(false, true, false, false, false))
    }

    @Test fun test_a_refused_tap_leaves_the_order_as_it_was() {
        start()
        adds(L, T)
        val was = pl.queue.map { e -> e.entry }
        refuses("SetAVTransportURI") { assertRaises<UpnpError> {
            pl.jump(5, was[5])
        } }
        assertEqual(Pair(pl.queue.map { e -> e.entry }, pl.index), Pair(was, 0))
    }

    @Test fun test_the_device_goes_on_to_the_one_it_had_before() {
        start()
        val old = dev.nextUri
        val e = adds(L)[0]
        dev.uri = old; dev.nextUri = ""
        look()
        assertEqual(Pair(pl.index, guests()), Pair(1, "SSLSS"))
        assertEqual(nextSent(), e, "not lost: it comes next")
    }

    @Test fun test_one_that_left_the_library_does_not_wait_for_ever() {
        start()
        val e = adds(L)[0]
        val track = original(player, "_track")
        patch(player, "_track", { n: Long, more: Any? -> if (n == lea) null else track(n, more) }) {
            pl.jump(3, pl.queue[3].entry)
        }
        assertLess(pl.queue.map { x -> x.entry }.indexOf(e), pl.index)
    }

    @Test fun test_a_song_chosen_while_a_pause_holds_it() {
        start()
        adds(L, L, T)
        pl.lock.hold {
            pl._standReady(2)
        }
        assertEqual(Pair(guests(), pl.index), Pair("SLTSLSS", 2))
        pl.queue = (pl.queue.cut(0, 3) + pl.queue.cut(3).reversed()).toMutableList()
        pl.lock.hold {
            pl._standReady(2)
        }
        assertEqual(guests(), "SLTSLSS")
    }

    @Test fun test_the_round_goes_on_after_the_one_that_stays() {
        start()
        adds(L)
        goes(test_queue_cases.LENGTH - 10)
        adds(T, L)
        assertEqual(guests(), "SLTSLSS")
    }

    /** Where somebody of the house once stopped in it says nothing here. */
    @Test fun test_play_begins_a_guests_song_anew() {
        start()
        adds(L)
        pl.next()
        look()
        pl.stop()
        patch(player, "_resumePoint", returnValue = 150.0) { patch(pl, "_seekOncePlaying") { seek ->
            pl.resume()
            seek.assertNotCalled()
            pl.next()
            look()
            pl.stop()
            pl.resume()
            seek.assertCalledOnce()
        } }
    }

    @Test fun test_only_songs_of_the_library() {
        start()
        for (n in listOf(10_000_000L, 0L, -1L, podcasts.NUMBERS + 1)) {
            assertRaises<UpnpError> {
                pl.guestAdds(n, L, profiles.MAIN, 10)
            }
        }
    }

    @Test fun test_podcasts_are_turned_off_while_an_episode_plays() {
        pl.playTracks(home)
        pl.setRepeat("all")
        start()
        pl.queue = mutableListOf(player.Entry(9_999_999, podcasts.NUMBERS + 1)); pl.index = 0
        pl.noEpisodes()
        assertEqual(Pair(pl.turns, pl.repeat), Pair(listOf(S, L, T), "off"))
        adds(L)
        pl.endTurns()
        assertEqual(pl.repeat, "all")
    }

    @Test fun test_the_next_round_finds_the_songs_of_the_last_one_as_the_houses() {
        start()
        adds(L, L)
        pl.endTurns()
        pl.beginTurns()
        pl.joins(L)
        adds(L)
        assertEqual(guests(), "SL-S-SS")
        val e = pl.queue[2].entry
        pl.move(2, 3, e)
        assertEqual(pl.queue.map { x -> x.entry }.indexOf(e), 3)
    }

    @Test fun test_a_guests_song_does_not_make_the_queue_of_one_that_of_several() {
        start()
        adds(L)
        for (e in pl.queue) {
            e.by = if (e.guest == 0) "kim" else profiles.MAIN
        }
        patch(profiles, "chosen", { p: Any? -> p }) {
            assertEqual(len(pl._picked(2, pl.queue.cut(2), "sam")), 3)
        }
    }

    @Test fun test_the_order_of_shuffle_is_not_kept_meanwhile() {
        pl.playTracks(home)
        pl.setShuffle(true)
        pl.beginTurns()
        assertIsNone(pl._original)
    }

    @Test fun test_the_place_to_begin_is_one_of_the_new_songs() {
        start()
        adds(L)
        pl.playTracks(all.cut(6, 8), 9)
        assertEqual(Pair(pl.index, guests()), Pair(1, "SSL"))
    }

    @Test fun test_without_turns_nothing_is_put_in_order() {
        pl.playTracks(home)
        pl.joins(L)
        pl.leaves(L)
        pl.endTurns()
        assertRaises<UpnpError> {
            pl.guestAdds(lea, L, profiles.MAIN, 10)
        }
        assertEqual(pl.queue.map { e -> e.track }, home)
    }
}

