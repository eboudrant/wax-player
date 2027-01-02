/** What the player decides (server/player.py), each time from its other side too: one pretend device that says what it was told, in pretend time.
 * The devices of the house among each other are in test_player_decisions_house.py. */
package test_player_decisions

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.RC
import server.upnp.device.UpnpError
import server.upnp.ssdp
import test_mixed_queue.AT
import test_mixed_queue.BEGINS
import test_outward.Pretend
import test_podcast_play.LENGTH
import testing.*

val PATHS = mutableListOf("A/01.flac", "A/02.flac", "A/03.flac")
val RADIO = dictOf("state" to "play", "title" to "News", "artist" to "", "album" to "", "art_url" to "", "source" to "Radio", "position" to 0.0, "duration" to 0.0, "encoding" to "")


/** The device answered, and said no. */
fun refused(words: String = "Transition not available", code: String = "701", status: Int = 0): UpnpError {
    val e = UpnpError(words, code)
    e.status = status
    return e
}


/** Keeps what it was told to do, in order. `refuses`: an action and its error; `first`: what happens as that action comes, once. */
class Amp(udn: String = "uuid:amp", host: String = "10.0.0.20") : test_player_logic.ScriptedRenderer(udn, host) {
    var told: MutableList<String> = mutableListOf()
    var refuses: MutableMap<String, Throwable> = mutableMapOf()
    var first: MutableMap<String, () -> Any?> = mutableMapOf()

    init {
        name = "Amp"
    }

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        if (action in first) {
            first.remove(action)!!()
        }
        val given = args.toMap()
        val track = re.search("""/media/(\d+)""", str(given["CurrentURI"] ?: "") + str(given["NextURI"] ?: ""))?.group(1)
        val words = dictOf(
            "SetAVTransportURI" to "load ${s(track)}",
            "SetNextAVTransportURI" to "next ${s(track)}",
            "Seek" to "seek ${s(given["Target"])}",
            "SetVolume" to "volume ${s(given["DesiredVolume"])}",
        )
        if (!action.startsWith("Get")) {
            told.add(words.get(action, action.lower()) as String)
        }
        if (action in refuses) {
            throw refuses.getValue(action)
        }
        if (action == "Pause") {
            transport = "PAUSED_PLAYBACK"
        }
        return super.call(serviceType, action, *args)
    }
}


/** Songs 1, 2 and 3 are one album, 4 and 5 another one, and nobody knows how long song 6 is. The first one plays. What the player does on a
 * thread of its own waits in `later`. */
abstract class Listening : test_player_logic.PlayerLogicTest() {
    var now = 0.0
    val later = mutableListOf<() -> Any?>()
    var own: Dict? = null
    var asleep = false
    var wakes: (() -> Any?)? = null
    open val ACTIONS = listOf("SetAVTransportURI", "Play")  // no SetNext: the server goes on to the next track by itself

    /** `dev`, as what it is. */
    val amp: Amp get() = dev as Amp

    companion object {
        lateinit var bo: String
        @BeforeClass @JvmStatic fun setUpClass() {
            test_player_logic.PlayerLogicTest.setUpClass()
            val c = database.conn()
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (2, 'A\u001fb', 'Second', 'Artist', 'B')")
            for (n in listOf(4, 5)) {
                c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                          " VALUES (?, ?, 'B', 0, 0, ?, 'Artist', 'Second', ?, 200, 2)", n, "B/0$n.flac", "Song $n", n)
            }
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (3, 'A\u001fc', 'Third', 'Artist', 'C')")
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (6, 'C/06.flac', 'C', 0, 0, 'Song 6', 'Artist', 'Third', 1, 0, 3)")
            c.commit()
            bo = profiles.add("Bo", null)
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            test_player_logic.PlayerLogicTest.tearDownClass()
        }
    }

    /** A thread that does not run: what it was to do waits in `later`. */
    inner class Waits(val work: () -> Any?) : threading.Thread(name = "waits", daemon = true) {
        override fun start() {
            later.add(work)
        }
    }

    override fun setUp() {
        now = time.time(); later.clear()
        own = null; asleep = false; wakes = null  // what its own API says plays, its standby, and what is pressed while it wakes up
        patches(time, "time", { now }); patches(time, "monotonic", { now }); patches(time, "sleep", { n: Any? -> passes(n as Number) })
        patches(threading, "Thread", every { a -> Waits(if (a.size > 3) ({ run(a[0]!!, a[1] as List<Any?>) }) else ({ (a[0] as () -> Any?)() })) })
        patches(streammagic, "nowPlaying", { _: Any? -> own })
        patches(streammagic, "zone", { _: Any? -> dictOf("standby" to asleep, "volume_db" to null, "volume_percent" to null) })
        patches(streammagic, "setPower", ::power)
        patches(player, "_actionCache", sharedMap<String, Set<String>>())
        forget()
        dev = device(Amp())
        pl = aPlayer()
        pl.playTracks(listOf(1, 2, 3), 0)
        passes(60)
        poll("PLAYING", 50)
        amp.told.clear()
    }

    private fun run(f: Any, args: List<Any?>): Any? =
        when (args.size) {
            0 -> (f as () -> Any?)()
            1 -> (f as (Any?) -> Any?)(args[0])
            2 -> (f as (Any?, Any?) -> Any?)(args[0], args[1])
            else -> (f as (Any?, Any?, Any?) -> Any?)(args[0], args[1], args[2])
        }

    /** Nobody heard anything yet. */
    fun forget() {
        for (table in listOf("listens", "plays")) {
            database.conn().execute("DELETE FROM u.$table /* every profile */")
        }
        database.conn().commit()
    }

    /** Python's `self.patch`: until the test is over. */
    fun patches(target: Any, name: String, standIn: Any?) {
        val p = if (standIn is Every) patcher(target, camel(name), sideEffect = standIn) else patcher(target, camel(name), standIn)
        p.start()
        addCleanup { p.stop() }
    }

    fun <T : Device> device(dev: T): T {
        streammagic._known[dev.udn] = false  // no API of its own
        renderers._devices[dev.udn] = dev
        addCleanup { renderers._devices.pop(dev.udn, null) }
        player._actionCache[dev.udn] = ACTIONS.toMutableSet()
        return dev
    }

    /** Another player on the same device, where nothing was played yet. */
    fun aPlayer(vararg tracks: Int, queueFile: Path? = null): player.Player {
        val pl = player.Player(poll = false, queueFile = queueFile)
        pl.device = dev
        if (tracks.isNotEmpty()) {
            pl.add(tracks.map { long(it) })
        }
        return pl
    }

    fun passes(seconds: Number) {
        now += seconds.toDouble()
    }

    fun power(dev: Any?, on: Any?) {
        val pressed = wakes
        if (on == true && pressed != null) {
            wakes = null
            pressed()
        }
        asleep = on != true
    }

    /** What waited on a thread of its own. */
    fun goesOn() {
        val waiting = later.toList(); later.clear()
        for (run in waiting) {
            run()
        }
    }

    fun tracks(pl: player.Player? = null): List<Long> {
        return (pl ?: this.pl).queue.map { e -> e.track }
    }

    fun whatIsOn(): Pair<List<Long>, Int> {
        return Pair(tracks(), pl.index)
    }

    fun folder(): Path {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        return Path(tmp.name)
    }

    /** These songs are in the library no more. */
    fun gone(vararg numbers: Int) {
        val real = original(player, "_track")
        patches(player, "_track", { n: Any?, plays: Any? -> if (numbers.any { eq(it, n) }) null else real(n, plays) })
    }

    /** Heard before, until there. */
    fun listen(track: Int, position: Number = 90.0, outcome: String = "stopped"): Long {
        val n = history.openListen(long(track), 0.0, "Amp")!!
        history.updateListen(n, position.toDouble(), position.toDouble(), false, outcome)
        return n
    }
}


/** What is kept across a restart, and what of a kept queue is believed. */
@RunWith(OwnTests::class)
class KeptTest : Listening() {
    fun started(vararg kept: Pair<String, Any?>): player.Player {
        val f = folder() / "queue.json"
        f.writeText(json.dumps(dictOf("paths" to PATHS, "index" to 0, *kept)))
        return aPlayer(queueFile = f)
    }

    @Test fun test_numbers_and_names_of_another_kind_are_not_believed() {
        val again = started("entries" to listOf("41", "42", "43"), "by" to listOf(listOf("Bo"), 2, null))
        assertEqual(tracks(again), listOf(1, 2, 3))
        assertEqual(again.queue.map { e -> Pair(e.entry::class, e.by) }.toSet(), setOf(Pair(Long::class, profiles.MAIN)))
    }

    @Test fun test_an_order_of_another_kind_is_no_order_to_go_back_to() {
        val again = started("entries" to listOf(41, 42, 43), "shuffle" to true, "original" to 5)
        assertEqual(Pair(again.shuffle, tracks(again)), Pair(true, listOf(1, 2, 3)))
        again.setShuffle(false)
        assertEqual(Pair(again.shuffle, tracks(again)), Pair(false, listOf(1, 2, 3)), "as it stands")
    }

    @Test fun test_a_queue_that_never_played_comes_back_so_and_begins_with_its_first() {
        val f = folder() / "queue.json"
        aPlayer(2, 3, queueFile = f)._saveQueue()
        val again = aPlayer(queueFile = f)
        assertEqual(Pair(tracks(again), again.index), Pair(listOf(2, 3), -1))
        dev.transport = "STOPPED"
        again._poll()
        again.resume()
        assertEqual(Pair(amp.told, again.index), Pair(listOf("load 2", "play"), 0))
    }

    @Test fun test_outside_a_fault_of_ours_is_told_as_it_is() {
        pl.whose = "sam"
        for ((fault, words) in listOf(Pair(ValueError("odd"), "player error: odd"), Pair(OSError(28, "No space left", "/kept/here"), "player error: No space left"))) {
            amp.refuses["GetTransportInfo"] = fault
            pl.pollOnce()
            assertEqual(pl.error, words)
        }
    }

    @Test fun test_a_device_that_plays_ours_shows_the_place_that_was_not_kept() {
        val again = started("entries" to listOf(41, 42, 43), "index" to "x")
        assertEqual(again.index, -1)
        dev.uri = again._item(1).first
        dev.transport = "STOPPED"; dev.rel = 0
        again._poll()
        assertEqual(again.index, -1, "a device that is quiet tells nothing of the place")
        dev.transport = "PLAYING"; dev.rel = 7
        again._poll()
        assertEqual(Triple(again.index, again.state()["track"]["id"], again.state()["position"]), Triple(1, 2, 7))
    }

    @Test fun test_a_profile_that_has_this_queue_already_takes_nothing_over() {
        for (e in pl.queue) {
            e.by = bo
        }
        val version = pl.version; val listen = pl.listenId
        pl.listensAs(bo)
        assertEqual(Pair(pl.version, pl.listenId), Pair(version, listen), "the same listen goes on")
    }
}


/** Which device it is, by which address it gets our files, and what on it is ours. */
@RunWith(OwnTests::class)
open class DeviceTest : Listening() {

    @Test fun test_a_device_that_is_not_there_is_not_taken() {
        assertRaisesRegex<UpnpError>("renderer not found") {
            pl.select("uuid:nowhere")
        }
        assertIs(pl.device, dev)
        assertEqual(Pair(whatIsOn(), amp.told), Pair(Pair(listOf(1, 2, 3), 0), listOf<Any?>()))
    }

    @Test fun test_only_a_player_without_a_device_takes_the_one_it_had() {
        var pl = player.Player(poll = false, udn = "")
        pl.restore()
        assertIsNone(pl.device, "no device was chosen")
        pl = player.Player(poll = false, udn = dev.udn as String?)
        pl.restore()
        assertIs(pl.device, dev)
        renderers._devices[dev.udn] = Amp()
        pl.restore()
        assertIs(pl.device, dev, "it has one")
    }

    @Test fun test_a_device_that_left_the_list_is_still_followed() {
        renderers._devices.pop(dev.udn)
        assertTrue(pl.follow())
        assertIs(pl.device, dev)
    }

    @Test fun test_without_a_device_nothing_starts_and_the_queue_stays_empty() {
        val pl = player.Player(poll = false)
        for (press in listOf({ pl.playTracks(listOf(1)) }, pl::resume, pl::stop)) {
            assertRaisesRegex<UpnpError>("no renderer selected") {
                press()
            }
            assertEqual(Pair(pl.queue, pl.state()["playing"]), Pair(listOf<Any?>(), false))
        }
    }

    @Test fun test_the_address_of_our_files_is_the_one_towards_the_device() {
        patches(config, "PUBLIC_HOST", "")
        patches(ssdp, "localIpTowards", { host: Any? -> mapOf(dev.host to "10.0.0.5").getValue(host as String) })
        pl.playTracks(listOf(2))
        assertTrue(dev.uri.startsWith("http://10.0.0.5:${s(config.HTTP_PORT)}/media/2.flac?e="), dev.uri)
        assertEqual(poll("PLAYING", 3)["track"]["id"], 2, "and known again as ours")
    }

    @Test fun test_a_place_in_the_queue_is_told_by_its_number_and_its_track() {
        val first = this.pl.queue[0].entry
        dev.uri = "http://127.0.0.1:${s(config.HTTP_PORT)}/media/9.flac?e=${s(first)}"
        val s = poll("PLAYING", 5)
        assertEqual(Triple(s["external"], s["track"], this.pl.index), Triple(true, null, 0), "the number of ours, and another track")
        dev.uri = "http://127.0.0.1:${s(config.HTTP_PORT)}/media/1.flac?e=999999"
        assertEqual(poll("PLAYING", 5)["track"]["id"], 1, "the track that is on, by a number from before")
        val pl = aPlayer(1)
        assertIsNone(pl._queuePos(dev.uri), "nothing is on")
    }

    @Test fun test_a_song_that_left_the_library_is_not_loaded() {
        gone(2)
        assertRaisesRegex<UpnpError>("no longer in the library") {
            pl.jump(1)
        }
        assertEqual(Pair(amp.told, whatIsOn()), Pair(listOf<Any?>(), Pair(listOf(1, 2, 3), 0)))
    }

    @Test fun test_the_name_a_device_gives_is_our_tracks_only_when_all_it_says_agrees() {
        val track = dictOf("title" to "Song 1", "artist" to "Artist")
        for ((title, artist, ours) in listOf(
            Triple("song 1", "ARTIST", true),
            Triple("Song 1", "", true),
            Triple("Song 2", "Artist", false),
            Triple("Song 1", "Another", false),
            Triple("", "", false),
        )) {
            assertEqual(player._isCalled(dictOf("title" to title, "artist" to artist), track), ours, Pair(title, artist))
        }
        assertTrue(player._isCalled(dictOf("title" to "Song 1", "artist" to "Another"), dictOf("title" to "Song 1", "artist" to "")), "we do not know the artist")
        assertFalse(player._isCalled(dictOf("title" to "None", "artist" to ""), dictOf("title" to null)), "a song of that name, and one without a name")
        assertFalse(player._isCalled(dictOf("title" to "Song 1", "artist" to ""), null))
    }

    @Test fun test_paused_under_a_radio_whose_song_has_left_the_library() {
        poll("PAUSED_PLAYBACK", 50)
        own = dictOf(*RADIO.pairs, "title" to "Song 1", "artist" to "Artist")
        passes(player.SETTLES + 1)
        assertFalse(poll("PAUSED_PLAYBACK", 50)["external"], "late: it is our song that its own API names")
        gone(1)
        assertTrue(poll("PAUSED_PLAYBACK", 50)["external"], "nobody knows it here")
    }
}


/** What plays next, and where a song goes in the queue, also when nothing plays yet. */
@RunWith(OwnTests::class)
class QueueTest : Listening() {
    fun reversed(block: () -> Unit) {
        patch(random, "shuffle", { x: Any? -> (x as MutableList<Any?>).reverse() }) { block() }
    }

    @Test fun test_shuffle_on_a_queue_that_never_played() {
        val pl = aPlayer(1, 2, 3)
        reversed {
            pl.setShuffle(true)
        }
        assertEqual(Pair(tracks(pl), pl.index), Pair(listOf(3, 2, 1), -1), "no song is on that would stay the first")
        pl.add(listOf(4), "next")
        assertEqual(tracks(pl), listOf(3, 2, 1, 4), "after nothing: at the end")
        pl.setShuffle(false)
        assertEqual(Pair(tracks(pl), pl.index), Pair(listOf(1, 2, 3, 4), -1))
    }

    @Test fun test_added_next_while_shuffled_it_stays_behind_the_song_that_was_on() {
        reversed {
            pl.setShuffle(true)
        }
        pl.add(listOf(4), "next")
        assertEqual(tracks(), listOf(1, 4, 3, 2))
        pl.setShuffle(false)
        assertEqual(tracks(), listOf(1, 4, 2, 3))
    }

    @Test fun test_a_song_of_the_history_in_a_shuffled_queue() {
        val heard = listen(5)
        val pl = aPlayer(1, 2)
        reversed {
            pl.setShuffle(true)
        }
        pl.playHistory(heard)
        pl.setShuffle(false)
        assertEqual(Pair(tracks(pl), pl.index), Pair(listOf(5, 1, 2), 0), "nothing was on: it is the first, also in the old order")
        reversed {
            this.pl.setShuffle(true)
        }
        this.pl._original!!.remove(this.pl.queue[0].entry)  // kept so by an older server
        this.pl.playHistory(heard)
        assertEqual(whatIsOn(), Pair(listOf(1, 5, 3, 2), 1))
        this.pl.setShuffle(false)
        assertEqual(whatIsOn(), Pair(listOf(5, 2, 3, 1), 0))
    }

    @Test fun test_a_place_outside_the_queue_moves_nothing() {
        for ((pos, to) in listOf(Pair(5, 0), Pair(0, -1))) {
            assertRaisesRegex<UpnpError>("no such queue entry") {
                this.pl.move(pos, to)
            }
        }
        assertEqual(whatIsOn(), Pair(listOf(1, 2, 3), 0))
        val pl = aPlayer(1, 2, 3)
        pl.move(0, 2)
        assertEqual(Pair(tracks(pl), pl.index), Pair(listOf(2, 3, 1), -1), "nothing is on there, and it stays so")
    }

    @Test fun test_what_is_chosen_for_a_place_it_has_already() {
        pl.beginTurns()
        pl.move(2, 2)
        assertEqual(whatIsOn(), Pair(listOf(1, 2, 3), 0))
        pl.move(1, 2)
        assertEqual(whatIsOn(), Pair(listOf(1, 3, 2), 0))
    }

    @Test fun test_while_people_take_turns_a_song_that_was_heard_moves_by_its_place() {
        pl.jump(1)
        pl.beginTurns()
        pl.move(0, 2)
        assertEqual(whatIsOn(), Pair(listOf(2, 3, 1), 0))
        assertRaisesRegex<UpnpError>("no such queue entry") {
            pl.move(7, 1)
        }
    }

    @Test fun test_turns_in_a_queue_that_never_played_begin_with_the_house() {
        val pl = aPlayer(1, 2)
        pl.beginTurns()
        pl.joins(7)
        pl.guestAdds(3, 7, profiles.MAIN, 5)
        pl.guestAdds(4, 7, profiles.MAIN, 5)
        assertEqual(Triple(tracks(pl), pl.index, amp.told), Triple(listOf(1, 3, 2, 4), -1, listOf<Any?>()))
    }

    @Test fun test_an_album_shuffled_while_people_take_turns_begins_anywhere() {
        pl.beginTurns()
        reversed { patch(random, "randrange", { n: Any?, _: Any?, _: Any? -> n as Int - 1 }) {
            pl.playTracks(listOf(1, 2, 3), null, shuffle = true)
        } }
        assertEqual(Pair(whatIsOn(), pl.shuffle), Pair(Pair(listOf(3, 2, 1), 0), false))
        reversed {
            pl.playTracks(listOf(1, 2, 3), 1, shuffle = true)
        }
        assertEqual(tracks(), listOf(2, 3, 1), "the one that was asked for first")
    }

    @Test fun test_a_guest_cannot_skip_what_is_none_of_ours() {
        val pl = aPlayer()
        pl.beginTurns()
        dev.uri = ""
        pl._poll()
        assertEqual(Pair(pl.transport, pl.external), Pair("PLAYING", false), "a device that plays, and does not say what")
        assertFalse(pl.guestSkips(0))
        assertEqual(amp.told, listOf<Any?>())
    }

    @Test fun test_a_guests_song_after_the_end_waits_when_the_sleep_timer_was_set_since() {
        for ((timer, starts) in listOf(Pair(false, true), Pair(true, false))) {
            subTest("timer" to timer) {
                pl.playTracks(listOf(1))
                pl.beginTurns()
                pl.joins(7)
                poll("PLAYING", 198)
                poll("STOPPED", 0)
                assertTrue(pl.ended)
                if (timer) {
                    pl.setSleep(after = "track")
                }
                amp.told.clear()
                assertIsNotNone(pl.guestAdds(2, 7, profiles.MAIN, 5))
                assertEqual(amp.told, if (starts) listOf("load 2", "play") else listOf<Any?>())
                pl.endTurns()
                pl.sleep.cancel()
            }
        }
    }

    @Test fun test_back_where_nothing_was_ever_on() {
        forget()
        val pl = aPlayer()
        dev.uri = ""; dev.rel = 10
        pl._poll()
        assertEqual(pl.previous()["index"], -1)
        assertEqual(amp.told, listOf<Any?>(), "nothing of ours to go to the start of")
        listen(2)
        listen(3)
        val s = pl.previous()
        assertEqual(Triple(tracks(pl), s["index"], amp.told), Triple(listOf(3), 0, listOf("load 3", "play")), "the last one that was heard")
    }

    @Test fun test_a_song_of_the_history_goes_on_only_where_it_was_left_part_way() {
        for ((position, outcome, duration, resume, at) in listOf(
            listOf(90, "stopped", 200, true, listOf("0:01:30")),
            listOf(90, "stopped", 200, false, listOf<Any?>()),
            listOf(90, "finished", 200, true, listOf<Any?>()),
            listOf(5, "stopped", 200, true, listOf<Any?>()),
            listOf(195, "stopped", 200, true, listOf<Any?>()),
            listOf(90, "stopped", null, true, listOf<Any?>()),
        )) {
            val row = dictOf("track_id" to 4, "outcome" to outcome, "position" to position, "duration" to duration)
            subTest(*row.pairs, "resume" to resume) { patch(history, "get", returnValue = row) {
                val pl = aPlayer()
                amp.told.clear()
                pl.playHistory(1, resume = resume as Boolean)
                dev.transport = "PLAYING"
                pl._poll()
                goesOn()
                assertEqual(Pair(tracks(pl), amp.told), Pair(listOf(4), (listOf("load 4", "play") + at.map { s -> "seek ${s(s)}" })))
            } }
        }
    }

    @Test fun test_one_that_is_passed_over_by_the_page_stays_with_who_queued_it() {
        profiles.use(bo) {
            this.pl.next(skipped = true)
        }
        assertEqual(Pair(this.pl.index, this.pl.queue.map { e -> e.by }.toMutableSet()), Pair(1, mutableSetOf(profiles.MAIN)), "nobody picked it")
        profiles.use(bo) {
            this.pl.next()
        }
        assertEqual(Triple(this.pl.index, this.pl.queue[2].by, this.pl.queue[0].by), Triple(2, bo, profiles.MAIN), "picked: theirs from here on")
        val pl = aPlayer(4)
        pl.next(skipped = true)
        assertEqual(pl.index, 0, "nothing was on")
    }

    @Test fun test_picking_in_a_queue_of_several_people() {
        val main = profiles.MAIN; val bo = Listening.bo
        class Case(val what: String, val by: List<String>, val on: Int, val picks: Int, val then: List<String>)
        for (c in listOf(
            Case("one back, while their own plays: that song", listOf(main, main, bo, bo), 2, 1, listOf(main, bo, bo, bo)),
            Case("further on, into what somebody else queued", listOf(main, bo, main, main), 1, 2, listOf(main, bo, main, main)),
            Case("one back, while somebody else's plays", listOf(main, main, bo, bo), 1, 0, listOf(main, main, bo, bo)),
            Case("all of it is one person's", listOf(bo, main, main, main), 1, 2, listOf(bo, main, bo, bo)),
        )) {
            subTest(c.what) {
                this.pl.playTracks(listOf(1, 2, 3, 4), c.on)
                assertEqual(len(this.pl.queue), len(c.by))
                for ((e, whose) in this.pl.queue.zip(c.by)) {
                    e.by = whose
                }
                poll("PLAYING", 20)
                profiles.use(bo) {
                    this.pl.jump(c.picks)
                }
                assertEqual(Pair(this.pl.index, this.pl.queue.map { e -> e.by }.toList()), Pair(c.picks, c.then))
            }
        }
        val pl = aPlayer(1, 2)
        pl.queue[1].by = bo
        dev.uri = ""
        pl._poll()  // the device plays, and does not say what: nothing of ours is on
        profiles.use(bo) {
            pl.jump(0)
        }
        assertEqual(pl.queue.map { e -> e.by }, listOf(main, bo))
    }
}


/** A pause or a play that the device refuses, or that another command overtakes. */
@RunWith(OwnTests::class)
class TellingTest : Listening() {

    /** The radio is on, on a device with an API of its own, which answers each command with one of these: an error, or the state it then has. */
    fun radio(vararg answers: Any?) {
        streammagic._known[dev.udn] = true
        own = dictOf(*RADIO.pairs); val said = mutableListOf(*answers)

        fun control(dev: Any?, action: Any?) {
            amp.told.add(action as String)
            val answer = if (said.isNotEmpty()) said.removeAt(0) else action
            if (answer is Throwable) {
                throw answer
            }
            own = dictOf(*RADIO.pairs, "state" to answer)
        }

        patches(streammagic, "control", ::control)
        dev.uri = ""
        assertTrue(poll("STOPPED", 0)["external"])
        passes(60)
    }

    fun NO() = refused("Amp refused pause", "", 400)

    @Test fun test_a_radio_that_refuses_a_pause_and_is_quiet_already_is_no_error() {
        radio(NO())
        own!!["state"] = "pause"
        assertFalse(pl.pause()["playing"])
        assertEqual(Pair(amp.told, pl.error), Pair(listOf("pause"), ""))
    }

    @Test fun test_a_radio_that_plays_on_has_refused() {
        radio(NO())
        assertRaisesRegex<UpnpError>("refused pause") {
            pl.pause()
        }
        assertEqual(amp.told, listOf("pause"), "the command before was long ago: once is enough")
    }

    @Test fun test_right_after_a_play_a_refused_pause_is_said_again() {
        radio("play", NO(), NO())
        pl.resume()
        passes(1)
        val log = io.StringIO()
        redirectStdout(log) { pl.times.client("pause") {
            assertFalse(pl.pause()["playing"])
        } }
        assertEqual(amp.told, listOf("play", "pause", "pause", "pause"))
        assertIn("refused 2 times", log.getvalue(), "the server's own log tells why it took so long")
    }

    @Test fun test_refused_right_after_the_same_command_it_is_not_said_again() {
        radio("pause", NO())
        pl.pause()
        own!!["state"] = "play"
        passes(1)
        assertRaisesRegex<UpnpError>("refused pause") {
            pl.pause()
        }
        assertEqual(amp.told, listOf("pause", "pause"))
    }

    @Test fun test_a_radio_that_does_not_say_how_it_is_has_refused() {
        radio(NO())
        own = null; val began = now
        assertRaisesRegex<UpnpError>("refused pause") {
            pl.pause()
        }
        assertEqual(now - began, player.LOOK_AGAIN.sum(), "it was looked at three times")
    }

    /** The device is awake, so that Pause is told to it at once. Play gives way; a step in the queue is made all the same. */
    @Test fun test_a_pause_pressed_just_after_play_or_next() {
        class Case(val name: String, val told: List<String>, val on: Int, val press: () -> Any?)
        for (c in listOf(
            Case("Play", listOf("pause"), 0) { pl.resume() },
            Case("Next", listOf("pause", "load 2"), 1) { pl.next() },
            Case("Back", listOf("pause", "seek 0:00:00"), 0) { pl.previous() },
        )) {
            subTest(c.name) {
                pl.playTracks(listOf(1, 2, 3), 0)
                passes(60)
                poll("PLAYING", 50)
                val wakes = original(pl, "_wakeFor")

                fun thenPause(number: Any?, starts: Any?): Any? {
                    val waited = wakes(number, starts)
                    patch(pl, "_wakeFor", { n: Any?, s: Any? -> wakes(n, s) }) {
                        pl.pause()
                    }
                    return waited
                }

                amp.told.clear()
                patch(pl, "_wakeFor", ::thenPause) {
                    c.press()
                }
                assertEqual(Pair(amp.told.cut(0, 2), pl.index), Pair(c.told, c.on))
            }
        }
    }

    /** The first one gives way to the second, which is still being tried: the music goes to the next device paused. */
    @Test fun test_two_pauses_and_the_music_taken_away_between_them() {
        pl._said = Pair("play", now)
        amp.refuses["Pause"] = refused()
        val tries = mutableListOf<Any?>()

        fun whileItWaits(seconds: Any?) {
            passes(seconds as Number)
            tries.add(pl._pausing)
            if (len(tries) == 1) {
                val second = pl._newCommand()
                pl._pausing = second  // another thread has just begun its own
            }
            amp.refuses.clear()
        }

        patch(player, "LOOK_AGAIN", listOf<Double>()) { patch(time, "sleep", ::whileItWaits) {
            pl._pause(pl._hold())
        } }
        assertEqual(Pair(len(tries), pl._pausing), Pair(1, pl._commands), "the second one's, not the first one's, to end")
        assertEqual(pl._handOver()["mode"], "pause")
    }

    @Test fun test_a_pause_that_fails_ends_only_its_own_word() {
        for (overtaken in listOf(false, true)) {
            pl.playTracks(listOf(1, 2, 3))
            passes(60)
            poll("PLAYING", 50)
            amp.refuses["Pause"] = UpnpError("no answer")
            if (overtaken) {
                amp.first["Pause"] = { pl._pausing = 999 }
            }
            assertRaisesRegex<UpnpError>("no answer") {
                pl.pause()
            }
            assertEqual(pl._pausing, if (overtaken) 999 else -1)
            amp.refuses.clear()
        }
    }

    @Test fun test_paused_before_the_device_was_heard_after_a_seek() {
        pl.seek(120.0)
        pl.transport = "PLAYING"
        passes(0.2)
        val s = pl.pause()
        assertEqual(Triple(s["position"], s["playing"], amp.told), Triple(120, false, listOf("seek 0:02:00", "pause")))
    }

    /** Ten seconds after the press it still plays, and is looked at: the press is still the last word, and no guest's song comes after it. */
    @Test fun test_a_slow_device_while_it_is_told_to_pause() {
        fun slow() {
            passes(10)
            poll("PLAYING", 60)
        }

        amp.first["Pause"] = ::slow
        pl.pause()
        assertGreater(pl._silenced, 0)
        poll("PLAYING", 70)  // somebody presses Play on its remote, later
        assertEqual(pl._silenced, 0)
    }

    @Test fun test_an_older_press_does_not_choose_over_a_newer_one() {
        val older = pl._newCommand(); val newer = pl._newCommand()
        pl._chooses(newer)
        pl._waiting.add(newer)
        pl._chooses(older)
        assertEqual(Pair(pl._chosen, pl._waiting), Pair(newer, mutableSetOf(newer)), "the newer one still waits for its device")
        pl.playTracks(listOf(4), number = older)
        assertEqual(Pair(whatIsOn(), amp.told), Pair(Pair(listOf(1, 2, 3), 0), listOf<Any?>()))
    }

    @Test fun test_an_album_chosen_while_next_or_back_wakes_the_device() {
        for ((name, press) in listOf<Pair<String, () -> Any?>>(Pair("next") { pl.next() }, Pair("previous") { pl.previous() })) {
            subTest(name) {
                pl.playTracks(listOf(1, 2, 3), 1)
                poll("PAUSED_PLAYBACK", 2)
                asleep = true
                poll("PAUSED_PLAYBACK", 2)
                val control = original(pl, "_deviceControl")

                fun meanwhile(action: Any?, number: Any?): Any? {
                    patch(pl, "_deviceControl", { a: Any?, n: Any? -> control(a, n) }) {
                        pl.playTracks(listOf(4, 5), 0)
                    }
                    return control(action, number)
                }

                amp.told.clear()
                patch(pl, "_deviceControl", ::meanwhile) {
                    press()
                }
                assertEqual(Pair(whatIsOn(), amp.told), Pair(Pair(listOf(4, 5), 0), listOf("load 4", "play")))
            }
        }
    }

    @Test fun test_the_other_servers_music_is_played_and_paused_there() {
        val theirs = otherserver.Music("http://10.0.0.9:8780", dev.udn, dictOf("id" to otherserver.FOREIGN + 7, "duration" to 200), false, false)
        pl.other = theirs; pl.external = true; dev.uri = "http://10.0.0.9:8780/media/7.flac?e=1"
        patch(otherserver, "tell") { tell -> patch(otherserver, "follow", returnValue = theirs) {
            for ((command, said) in listOf(Pair("pause", "pause"), Pair("resume", "play"))) {
                passes(10)
                pl.tellOther(command, dictOf())
                assertEqual(Pair(tell.callArgs.args, pl._said), Pair(listOf(theirs, command, dictOf()), Pair(said, now)))
            }
        } }
        assertEqual(amp.told, listOf<Any?>())
    }
}


/** Play: where the music goes on, and whose place that is. */
@RunWith(OwnTests::class)
class PlayAgainTest : Listening() {

    /** Put to sleep by its own remote, paused there. */
    fun sleeps(rel: Int = 50) {
        passes(60)
        poll("PAUSED_PLAYBACK", rel)
        asleep = true
        poll("PAUSED_PLAYBACK", 0)
        amp.told.clear()
    }

    /** It was told to, and does: what it was told, with the jump to the place. */
    fun plays(): Any? {
        dev.transport = "PLAYING"
        pl._poll()
        goesOn()
        return amp.told
    }

    @Test fun test_the_first_seconds_before_a_sleep_are_heard_again() {
        for ((rel, told) in listOf(Pair(50, listOf("load 1", "play", "seek 0:00:50")), Pair(3, listOf("load 1", "play")))) {
            sleeps(rel)
            pl.resume()
            assertEqual(plays(), told)
        }
    }

    @Test fun test_after_its_end_a_queue_that_slept_goes_on_with_what_was_added() {
        for ((added, plays) in listOf(Pair(listOf(4L), "load 4"), Pair(listOf<Long>(), "load 1"))) {
            pl.playTracks(listOf(1, 2, 3), 2)
            poll("PLAYING", 198)
            poll("STOPPED", 0)
            assertTrue(pl.ended)
            sleeps()
            pl.ended = true
            if (added.isNotEmpty()) {
                pl.add(added)
            }
            pl.resume()
            assertEqual(amp.told, listOf(plays, "play"))
        }
    }

    @Test fun test_a_guests_song_has_no_place_of_anybodys() {
        for ((guests, told) in listOf(Pair(false, listOf("load 1", "play", "seek 0:01:30")), Pair(true, listOf("load 1", "play")))) {
            for (slept in listOf(true, false)) {
                subTest("guests" to guests, "slept" to slept) {
                    forget()
                    listen(1, 90)
                    pl = aPlayer(1, 2)
                    pl.index = 0; pl.queue[0].uncounted = guests
                    dev.transport = "STOPPED"; dev.rel = 0; dev.uri = ""
                    pl._poll()
                    if (slept) {
                        pl.goToSleep()
                        pl.standby = true; asleep = pl.standby
                        pl._slept = Pair(pl.queue[0].entry, 0.0)  // it had stopped: the history says where
                    }
                    amp.told.clear()
                    pl.resume()
                    assertEqual(plays(), told)
                    asleep = false
                }
            }
        }
    }

    @Test fun test_a_device_that_went_on_by_itself_after_its_sleep_keeps_what_it_has() {
        sleeps(50)
        asleep = false
        dev.uri = pl._item(1).first
        poll("TRANSITIONING", 0)
        assertEqual(pl.index, 1, "its remote: the next song")
        poll("PAUSED_PLAYBACK", 0)
        patch(pl, "_isReady", returnValue = true) {
            pl.resume()
        }
        assertEqual(amp.told, listOf("play"), "not the song it slept in")
    }

    @Test fun test_play_with_no_queue_is_for_what_the_device_has() {
        pl = aPlayer()
        dev.uri = ""
        poll("PAUSED_PLAYBACK", 0)
        pl.resume()
        passes(player.PAUSE_ENDS_LISTEN + 60)
        poll("PAUSED_PLAYBACK", 0)
        passes(player.PAUSE_ENDS_LISTEN + 60)
        poll("PAUSED_PLAYBACK", 0)
        assertTrue(pl._longPaused())
        pl.resume()
        assertEqual(amp.told, listOf("play", "play"))
    }

    @Test fun test_play_for_a_radio_that_was_paused_for_long() {
        dev.uri = "http://10.0.0.99/stream"
        poll("PAUSED_PLAYBACK", 0)
        passes(player.PAUSE_ENDS_LISTEN + 60)
        assertTrue(poll("PAUSED_PLAYBACK", 0)["external"])
        pl.queue[0].ear = bo  // of an episode: whoever follows it would begin at their own place
        patch(podcasts, "follows", returnValue = true) { patch(podcasts, "beginsAt", returnValue = 600.0) {
            pl.resume()
        } }
        assertEqual(amp.told, listOf("play"), "the radio, and nothing of ours")
    }

    @Test fun test_held_by_a_pause_and_then_started_on_the_device_itself() {
        sleeps()
        wakes = { pl.pause() }
        pl.playTracks(listOf(4, 5), 0)
        assertEqual(Pair(whatIsOn(), amp.told), Pair(Pair(listOf(4, 5), 0), listOf<Any?>()), "chosen, and held")
        dev.uri = pl._item(0).first
        assertEqual(poll("PLAYING", 50)["position"], 50)
        pl.previous()
        assertEqual(amp.told, listOf("seek 0:00:00"), "the device has it: no need to load it")
    }

    @Test fun test_back_in_a_song_that_was_held_part_way() {
        val heard = listen(4, 90)
        sleeps()
        wakes = { pl.pause() }
        assertEqual(pl.playHistory(heard, resume = true)["position"], 90)
        assertEqual(amp.told, listOf<Any?>())
        pl.previous()
        assertEqual(Pair(plays(), pl.index), Pair(listOf("load 4", "play"), 1), "from its start, and the device does not have it yet")
    }

    @Test fun test_the_radio_it_woke_up_on_is_hushed_for_a_moment_only() {
        for ((seconds, ours) in listOf(Pair(1, true), Pair(player.SETTLES + 1, false))) {
            subTest("seconds" to seconds) {
                pl.standby = true; asleep = pl.standby
                own = null
                wakes = { pl.pause() }
                pl.playTracks(listOf(4, 5), 0)
                assertTrue(pl._isReady())
                own = dictOf(*RADIO.pairs); dev.uri = ""; pl.connected = true
                passes(seconds)
                pl._over = true
                poll("STOPPED", 0)
                assertEqual(pl._isReady(), ours, "after that somebody put it on")
            }
        }
    }

    @Test fun test_private_listening_of_whoever_queued_what_plays() {
        assertFalse(pl.privateFor(profiles.MAIN))
        profiles.keep("incognito", true, bo)
        addCleanup { profiles.keep("incognito", false, bo) }
        assertTrue(pl.privateFor(bo))
        assertFalse(pl.privateFor(profiles.MAIN))
        pl.queue[1].by = bo
        assertTrue(pl.privateFor(profiles.MAIN), "theirs comes next")
        pl.queue[1].guest = 7
        assertFalse(pl.privateFor(profiles.MAIN), "a guest's song is nobody's listening")
        pl.queue[1].guest = 0; pl.index = 2
        assertFalse(pl.privateFor(profiles.MAIN), "it is over")
    }
}


/** A jump or a seek: from where it counts, for which song it is, and the silence of the device after it. */
@RunWith(OwnTests::class)
class JumpTest : Listening() {

    @Test fun test_in_a_song_of_unknown_length_a_jump_counts_from_where_it_is() {
        pl.playTracks(listOf(6))
        poll("PLAYING", 50, 0)
        for ((by, told) in listOf(Pair(30, "seek 0:01:20"), Pair(-60, "seek 0:00:20"))) {
            amp.told.clear()
            pl.jumpBy(by.toDouble())
            assertEqual(amp.told, listOf(told))
        }
    }

    @Test fun test_in_a_song_that_left_the_library_too() {
        gone(1)
        pl.duration = 0.0
        amp.told.clear()
        pl.jumpBy(500.0)
        assertEqual(amp.told, listOf("seek 0:09:10"), "no end is known that it could not pass")
    }

    @Test fun test_where_it_was_when_the_music_had_just_come_here() {
        val pl = aPlayer()
        val moved = dictOf("queue" to this.pl.queue, "index" to 1, "cursor" to null, "at" to 0.0, "mode" to "play")
        pl._playsAlready(moved, 200.0, 70.0)
        passes(2)
        assertEqual(pl.clock.position(now), null, "the device was not looked at yet")
        pl.jumpBy(10.0)
        assertEqual(amp.told, listOf("seek 0:01:20"))
    }

    @Test fun test_nothing_of_ours_is_nothing_to_jump_in() {
        val pl = aPlayer()
        dev.uri = ""
        pl._poll()
        assertEqual(Pair(pl.transport, pl.external), Pair("PLAYING", false))
        assertRaisesRegex<UpnpError>("nothing is playing that can be moved") {
            pl.jumpBy(10.0)
        }
        assertEqual(amp.told, listOf<Any?>())
    }

    @Test fun test_a_jump_for_a_song_whose_queue_has_gone_elsewhere() {
        val song = pl.queue[0]
        pl._seekTo(70.0, song)
        assertEqual(amp.told, listOf("seek 0:01:10"))
        pl._handOver(stop = false)
        pl._seekTo(90.0, song)
        assertEqual(amp.told, listOf("seek 0:01:10"))
    }

    @Test fun test_only_our_own_song_is_told_to_the_media_server() {
        patch(seektime, "hint") { hint ->
            pl.seek(30.0)
            hint.assertCalledOnceWith(1, 30.0)
            hint.resetMock()
            aPlayer().seek(40.0)  // what the device has of somebody else
            hint.assertNotCalled()
        }
        assertEqual(amp.told, listOf("seek 0:00:30", "seek 0:00:40"))
    }

    @Test fun test_a_refused_seek_does_not_take_the_place_of_a_song_begun_meanwhile() {
        val first = listen(4, 90); val second = listen(5, 120)
        pl.playHistory(first, resume = true)
        amp.refuses["Seek"] = refused("no seek")
        amp.first["Seek"] = { pl.playHistory(second, resume = true) }
        assertRaisesRegex<UpnpError>("no seek") {
            pl.seek(30.0)
        }
        amp.refuses.pop("Seek")
        amp.told.clear()
        dev.transport = "PLAYING"
        pl._poll()
        goesOn()
        assertEqual(amp.told, listOf("seek 0:02:00"))
    }

    fun afterASeek(to: Int = 100) {
        pl.seek(to.toDouble())
        amp.told.clear()
        passes(1)
    }

    /** The device says that it stopped. Whether that is taken as the silence after a seek, and nothing follows from it. */
    fun silent(): Boolean {
        val on = pl.index; val s = poll("STOPPED", 0)
        return eq(Pair(s["index"], s["transport"]), Pair(on, "TRANSITIONING"))
    }

    @Test fun test_a_short_silence_after_a_seek_is_no_stop() {
        afterASeek()
        assertTrue(silent())
        assertEqual(pl.state()["position"], 100)
    }

    @Test fun test_it_is_a_stop_when_the_clock_was_set_back() {
        afterASeek()
        passes(-60)
        assertFalse(silent())
    }

    @Test fun test_it_is_a_stop_when_another_source_came() {
        streammagic._known[dev.udn] = true
        afterASeek()
        own = dictOf(*RADIO.pairs); dev.uri = ""
        assertFalse(silent())
        assertTrue(pl.state()["external"])
        own = null  // one question without an answer
        assertFalse(silent())
        assertTrue(pl.state()["external"], "and it still is that one")
        streammagic._known[dev.udn] = false
        pl.playTracks(listOf(1))
        poll("PLAYING", 50)
        afterASeek()
        dev.uri = "http://10.0.0.99/x.mp3"
        assertTrue(poll("PLAYING", 5)["external"])
        dev.uri = ""
        assertFalse(silent(), "another app's music is over")
    }

    @Test fun test_it_is_a_silence_when_its_own_api_says_that_nothing_plays() {
        own = dictOf(*RADIO.pairs, "state" to "stop")
        afterASeek()
        assertTrue(silent())
    }

    @Test fun test_a_silence_before_the_device_said_how_long_the_song_is() {
        for ((to, silence) in listOf(Pair(100, true), Pair(197, false))) {
            subTest("to" to to) {
                pl.playTracks(listOf(1, 2))
                pl.seek(to.toDouble())
                pl.transport = "PLAYING"; pl.duration = 0.0
                assertEqual(silent(), silence, "the library knows its end")
            }
        }
        pl.playTracks(listOf(6))
        poll("PLAYING", 5, 0)
        afterASeek(900)
        assertTrue(silent(), "nobody knows its end")
        pl.playTracks(listOf(1))
        poll("PLAYING", 5, 0)
        pl.duration = 0.0
        gone(1)
        afterASeek(900)
        assertTrue(silent())
    }

    @Test fun test_a_silence_after_the_device_was_there_already() {
        afterASeek()
        dev.rel = 100
        poll("TRANSITIONING", 100)
        assertIsNone(pl._seekHold, "it says so itself")
        assertTrue(silent())
        pl.jumpBy(10.0)
        assertEqual(amp.told, listOf("seek 0:01:50"), "from where it was")
    }
}


@RunWith(OwnTests::class)
class VolumeTest : Listening() {
    @Test fun test_a_device_without_a_volume() {
        dev.services.pop(RC)
        assertRaisesRegex<UpnpError>("Amp has no volume to change") {
            pl.setVolume(40)
        }
        assertEqual(Pair(amp.told, pl.state()["can_volume"]), Pair(listOf<Any?>(), false))
    }

    @Test fun test_whether_the_device_follows_is_judged_by_the_first_of_two_changes() {
        patch(capabilities, "volumeMoved") { moved ->
            pl.setVolume(40)
            amp.refuses["GetVolume"] = refused()
            poll("PLAYING", 51)
            assertIsNone(pl.volume)
            passes(1)
            pl.setVolume(50)
            passes(player.VOLUME_FOLLOWS + 1)
            poll("PLAYING", 57)
            moved.assertNotCalled()  // it does not say
            amp.refuses.pop("GetVolume")
            poll("PLAYING", 58)
            moved.assertCalledOnceWith(dev.udn, false)
        }
        assertEqual(amp.told, listOf("volume 40", "volume 50"))
    }

    @Test fun test_nothing_is_judged_of_a_device_that_went_to_sleep() {
        patch(capabilities, "volumeMoved") { moved ->
            pl.setVolume(40)
            passes(player.VOLUME_FOLLOWS + 1)
            asleep = true
            poll("PAUSED_PLAYBACK", 50)
            moved.assertNotCalled()
            asleep = false; dev.level = 40
            poll("PAUSED_PLAYBACK", 50)
            moved.assertCalledOnceWith(dev.udn, true)
        }
    }
}


/** What is set while a device sleeps, what sleeps by itself, and what it keeps. */
@RunWith(OwnTests::class)
class SleepingTest : Listening() {

    fun ownApi() {
        streammagic._known[dev.udn] = true
        own = dictOf(*RADIO.pairs, "state" to "stop")
    }

    @Test fun test_a_timer_for_a_device_that_sleeps() {
        asleep = true
        poll("PAUSED_PLAYBACK", 50)
        for ((minutes, after) in listOf(Pair(10.0, ""), Pair(null, "album"))) {
            assertRaisesRegex<UpnpError>("Amp is asleep already") {
                pl.setSleep(minutes, after)
            }
        }
        assertIsNone(pl.setSleep()["sleep"], "none: that is so already")
    }

    @Test fun test_a_device_that_sleeps_with_nothing_of_ours() {
        ownApi()
        for (pl in listOf(aPlayer(), aPlayer(1))) {
            dev.uri = ""; asleep = false
            pl._poll()
            pl.goToSleep()
            assertEqual(Triple(asleep, pl.standby, pl._slept), Triple(true, true, null))
        }
    }

    @Test fun test_the_same_by_its_remote() {
        val pl = aPlayer(1)
        dev.uri = ""; asleep = true
        pl._poll()
        assertEqual(Pair(pl.standby, pl._slept), Pair(true, null))
    }

    @Test fun test_a_device_that_does_not_sleep_at_the_end_of_the_song_is_not_asked_again() {
        ownApi()
        pl.setSleep(after = "track")
        poll("PLAYING", 198)
        poll("STOPPED", 0)
        assertEqual(Triple(pl.sleep.reached, pl.index, amp.told), Triple(true, 1, listOf<Any?>()), "the next one stands ready")
        val asked = sharedList<Any?>()

        fun no(dev: Any?, on: Any?) {
            asked.add(on)
            throw UpnpError("Amp did not go to sleep")
        }

        patch(streammagic, "setPower", ::no) {
            for (_ in 0 until 3) {
                pl._sleepIfDue()
            }
        }
        assertEqual(Triple(asked, pl.error, pl.sleep.armed), Triple(listOf(false), "sleep timer: Amp did not go to sleep", false))
    }

    @Test fun test_at_its_hour_a_device_that_does_not_answer_is_asked_for_a_while() {
        ownApi()
        pl.setSleep(10.0)
        patch(streammagic, "setPower", sideEffect = UpnpError("no answer")) { power ->
            passes(601)
            pl._sleepIfDue()
            passes(sleeptimer.TRIES - 2)
            pl._sleepIfDue()
            assertEqual(Pair(power.callCount, pl.sleep.armed), Pair(2, true))
            passes(2)
            pl._sleepIfDue()
            pl._sleepIfDue()
            assertEqual(Pair(power.callCount, pl.sleep.armed), Pair(3, false))
        }
    }

    @Test fun test_the_quiet_minutes_begin_again_after_it_was_away_or_measured() {
        for ((name, value) in listOf(Pair("connected", false), Pair("calibrating", true))) {
            subTest(name) { patch(renderers, "idleSleep", returnValue = 2) {
                ownApi()
                pl.standby = false; asleep = false
                poll("PAUSED_PLAYBACK", 50)
                pl.connected = true
                for ((seconds, busy, sleeps) in listOf(
                    Triple(0, false, false),
                    Triple(119, false, false),
                    Triple(0, true, false),
                    Triple(2, false, false),
                    Triple(119, false, false),
                    Triple(2, false, true),
                )) {
                    passes(seconds)
                    patch(pl, name, if (busy) value else !value) {
                        pl._sleepIfIdle()
                    }
                    assertEqual(asleep, sleeps)
                }
            } }
        }
    }

    @Test fun test_a_player_without_a_device_puts_none_to_sleep() {
        val pl = player.Player(poll = false)
        patch(pl, "goToSleep") { sleeps ->
            pl._quietSince = 0.0
            pl._sleepIfIdle()
            sleeps.assertNotCalled()
        }
    }
}


/** What a look at the device says, and what follows from it. */
@RunWith(OwnTests::class)
class LookTest : Listening() {

    /** Another wax-player's song on this device. */
    fun theirs(track: Dict = dictOf("id" to otherserver.FOREIGN + 7, "title" to "Elsewhere", "artist" to "Somebody", "duration" to 300), ours: Boolean = false) {
        dev.uri = "http://10.0.0.9:8780/media/7.flac?e=1"
        val music = otherserver.Music("http://10.0.0.9:8780", dev.udn, track = track, ours = ours, playing = true, queue = dictOf("index" to 4))
        patches(otherserver, "follow", { udn: Any?, uri: Any?, before: Any? -> if (uri == dev.uri && "10.0.0.9" in uri as String) music else null })
    }

    @Test fun test_another_servers_song_that_was_paused_gives_way_to_what_plays() {
        theirs()
        var s = poll("PLAYING", 20)
        assertEqual(listOf(s["track"]["title"], s["index"], s["now"], s["clock"] == null), listOf("Elsewhere", 4, null, false))
        for ((its, shown) in listOf(
            Pair(null, true),
            Pair(dictOf(*RADIO.pairs, "state" to "pause"), true),
            Pair(dictOf(*RADIO.pairs, "title" to "Elsewhere", "artist" to "Somebody"), true),
            Pair(dictOf(*RADIO.pairs), false),
        )) {
            subTest(str(its)) {
                own = null
                poll("PLAYING", 20)
                own = its
                passes(1)
                s = poll("PAUSED_PLAYBACK", 20)
                if (shown) {
                    assertEqual(listOf(s["track"]["title"], s["now"], s["external"], s["clock"]), listOf("Elsewhere", null, false, null))
                    assertIsNone(pl.clock.position(now), "its seconds stand still")
                } else {
                    assertEqual(listOf(s["track"], s["now"]["title"], s["external"], s["index"]), listOf(null, "News", true, 0))
                }
            }
        }
    }

    @Test fun test_another_servers_song_that_left_our_library() {
        theirs(dictOf("id" to 2, "duration" to 200), ours = true)
        var s = poll("PLAYING", 20)
        assertEqual(Pair(s["track"]["title"], s["index"]), Pair("Song 2", 4), "their queue")
        gone(2)
        s = pl.state()
        assertEqual(Triple(s["track"], s["external"], s["index"]), Triple(null, true, 0), "not known: our own queue is shown")
    }

    @Test fun test_a_leftover_of_the_devices_own_queue_does_not_play() {
        poll("PLAYING", 198)
        dev.uri = pl._item(2).first
        var s = poll("PLAYING", 0)
        assertEqual(Pair(s["index"], amp.told), Pair(1, listOf("load 2", "play")), "the next one of ours")
        for ((index, refuses, told) in listOf(Triple(0, "SetAVTransportURI", listOf("load 2")), Triple(2, "Stop", listOf("stop")))) {
            subTest("index" to index) {
                pl.playTracks(listOf(1, 2, 3), index)
                poll("PLAYING", 198)
                dev.uri = pl._item(2 - index).first
                amp.told.clear()
                amp.refuses[refuses] = refused("Amp says no")
                s = poll("PLAYING", 0)
                assertEqual(Triple(s["index"], s["error"], amp.told), Triple(index, "Amp says no", told))
                amp.refuses.clear()
            }
        }
    }

    @Test fun test_a_song_taken_out_that_the_device_kept_is_another_source_when_somebody_skips_to_it_there() {
        player._actionCache[dev.udn] = (ACTIONS + "SetNextAVTransportURI").toSet()
        poll("PLAYING", 51)
        val kept = pl._item(1).first
        pl.remove(1)
        assertEqual(amp.told, listOf("next 2", "next 3"))
        dev.uri = kept
        val s = poll("PLAYING", 1)
        assertEqual(listOf(s["external"], s["track"], s["index"], amp.told), listOf(true, null, 0, listOf("next 2", "next 3")))
    }

    @Test fun test_a_next_song_that_the_device_refuses_is_said_and_plays_all_the_same() {
        player._actionCache[dev.udn] = (ACTIONS + "SetNextAVTransportURI").toSet()
        amp.refuses["SetNextAVTransportURI"] = refused("Amp takes no next")
        assertEqual(poll("PLAYING", 51)["error"], "Amp takes no next")
        assertEqual(poll("PLAYING", 198)["error"], "", "told once for each song")
        poll("STOPPED", 0)
        assertEqual(amp.told, listOf("next 2", "load 2", "play"))
    }

    @Test fun test_an_empty_next_that_the_device_refuses_is_no_error() {
        player._actionCache[dev.udn] = (ACTIONS + "SetNextAVTransportURI").toSet()
        pl.playTracks(listOf(1, 2))
        poll("PLAYING", 51)
        amp.refuses["SetNextAVTransportURI"] = refused("Amp takes no empty next")
        assertEqual(pl.clearUpcoming()["error"], "")
        assertEqual(amp.told.last(), "next None")
    }

    @Test fun test_how_long_a_radio_took_to_sound_is_noted_while_it_loads_ours() {
        streammagic._known[dev.udn] = true
        for ((its, seen) in listOf(Pair(dictOf(*RADIO.pairs), true), Pair(null, false))) {
            own = its; dev.uri = if (its != null) "http://10.0.0.99/x" else pl._item(0).first
            patch(pl.times, "seen") { times ->
                poll("TRANSITIONING", 0)
                assertEqual(times.calls.map { c -> c.args[0] }, if (seen) listOf(true) else listOf<Any?>())
            }
        }
    }

    /** The device stays stopped on the song it was given: one of these, or what it has. */
    fun silent(vararg tracks: Int, repeat: String? = null): Dict {
        if (repeat != null) {
            pl.repeat = repeat
        }
        if (tracks.isNotEmpty()) {
            pl.playTracks(tracks.map { long(it) })
        }
        amp.told.clear()
        var s: Dict = dictOf()
        for (seconds in listOf<Number>(1, 3, player.NOT_PLAYED_SECONDS)) {
            assertEqual(amp.told, listOf<Any?>(), "it may still begin")
            passes(seconds)
            s = poll("STOPPED", 0)
        }
        return s
    }

    @Test fun test_a_song_that_left_the_library_and_cannot_be_played() {
        pl.playTracks(listOf(1, 2))
        gone(1)
        val s = silent()
        assertEqual(Pair(s["error"], amp.told), Pair("Amp could not play a track: on to the next track", listOf("load 2", "play")))
    }

    @Test fun test_one_of_unknown_length_was_not_too_short_to_be_seen() {
        val s = silent(6, 1)
        assertEqual(Pair(s["error"], amp.told), Pair("Amp could not play Song 6: on to the next track", listOf("load 1", "play")))
    }

    @Test fun test_the_same_song_again_is_not_tried_for_ever() {
        val s = silent(1, 2, repeat = "one")
        assertEqual(listOf(s["error"], s["index"], s["playing"], amp.told), listOf("Amp could not play Song 1", 0, false, listOf<Any?>()))
    }

    @Test fun test_a_device_with_a_radio_on_that_went_away() {
        dev.uri = "http://10.0.0.99/stream"
        pl.transport = ""
        poll("PLAYING", 0)
        pl.transport = "STOPPED"  // as one says it whose own API tells what plays
        amp.refuses["GetTransportInfo"] = UpnpError("no answer")
        for ((seconds, external) in listOf<Pair<Number, Boolean>>(Pair(0, true), Pair(player.GONE_SECONDS - 1, true), Pair(2, false))) {
            passes(seconds)
            pl.pollOnce()
            assertEqual(pl.state()["external"], external)
        }
        assertEqual(pl.state()["error"], "no answer")
    }

    @Test fun test_when_the_next_look_comes() {
        patch(random, "uniform", { a: Any?, b: Any? -> (float(a) + float(b)) / 2 }) {
            pl.clock.reset()
            assertEqual(pl._nextPoll(), player.POLL_SECONDS)
            assertIsNone(pl.clock.nextTick(now))
            pl.clock.observe("x", 50.0, now)
            assertNotEqual(pl._nextPoll(), player.POLL_SECONDS, "timed for its next second")
            pl.clock.observe("x", 50.5, now + 0.5)
            assertEqual(Pair(pl.clock.spread(), pl._nextPoll()), Pair(0, player.POLL_SECONDS), "known well enough")
        }
    }

    @Test fun test_a_browser_that_left_is_not_looked_at_once_more() {
        val looks = mutableListOf<Any?>()
        patches(pl._wake, "wait", { timeout: Any? -> looks.add(timeout); pl.end(); false })
        pl._loop()
        assertEqual(len(looks), 1)
        patch(pl, "_step") { step ->
            pl._endedForGood = false
            pl._loop()
            step.assertNotCalled()
        }
    }

    @Test fun test_a_device_that_is_measured_is_left_alone() {
        patch(pl, "pollOnce") { look ->
            for ((calibrating, looks) in listOf(Pair(true, 0), Pair(false, 1))) {
                pl.calibrating = calibrating
                pl._step()
                assertEqual(look.callCount, looks)
            }
        }
    }
}


/** The volume of an album: when it is set for the next one. */
@RunWith(OwnTests::class)
class LevelTest : Listening() {
    lateinit var first: String
    lateinit var second: String
    lateinit var on: Mock
    lateinit var want: Mock
    lateinit var schedule: Mock
    lateinit var albumStarts: Mock
    lateinit var nothingToLevel: Mock

    override fun setUp() {
        super.setUp()
        fun stands(target: Any, name: String): Mock {
            val p = patcher(target, name, returnValue = true)
            addCleanup { p.stop() }
            return p.start()
        }

        on = stands(pl.lev, "on")
        want = stands(loudness, "want")
        schedule = stands(pl.lev, "schedule")
        albumStarts = stands(pl.lev, "albumStarts")
        nothingToLevel = stands(pl.lev, "nothingToLevel")
        first = database.levelKey(1); second = database.levelKey(4)
    }

    /** Plays these, and is looked at twice: just after a second began, and just before the next one. */
    fun looks(vararg tracks: Int, index: Int = 0, rel: Int = 150, precise: Boolean = true, dur: Int = 200): List<Any?> {
        pl.playTracks(tracks.map { long(it) }, index)
        schedule.resetMock()
        poll("PLAYING", rel, dur)
        passes(if (precise) 0.9 else 0.1)
        poll("PLAYING", rel, dur)
        return schedule.calls.map { c -> Triple(c.args[0], c.args[1], round(c.args[2] as Double - now)) }
    }

    @Test fun test_it_is_timed_for_the_end_of_an_album_and_for_nothing_else() {
        renderers.setMeterSettings(dev.udn, "delay_ms" to 2000)
        val told = looks(3, 4)
        assertEqual(told, listOf(Triple(pl.queue[1].entry, second, 200 - 151 + 2)), "as it is heard")
        want.assertCalledWith(second)
        for ((what, tracks, precise) in listOf(
            Triple("the same album goes on", intArrayOf(2, 3), true),
            Triple("nothing comes", intArrayOf(3), true),
            Triple("the device's seconds are too coarse yet", intArrayOf(3, 4), false),
        )) {
            subTest(what) {
                assertEqual(looks(*tracks, precise = precise), listOf<Any?>())
            }
        }
        pl.repeat = "one"
        assertEqual(looks(3, 4), listOf<Any?>(), "the same song again")
        pl.repeat = "off"
        assertEqual(looks(6, 4, dur = 0), listOf<Any?>(), "nobody knows when it ends")
        patch(database, "levelKey", { n: Any? -> if (eq(n, 3)) first else "" }) {
            assertEqual(looks(3, 4), listOf<Any?>(), "a song of no album")
        }
        on.returnValue = false
        assertEqual(looks(3, 4), listOf<Any?>(), "levelling is off")
    }

    @Test fun test_not_while_a_seek_is_on_its_way() {
        looks(3, 4)
        pl.seek(190.0)
        schedule.resetMock()
        passes(1)
        poll("PLAYING", 152)
        schedule.assertNotCalled()
    }

    @Test fun test_an_album_that_goes_on_keeps_its_volume() {
        pl.lev.albumKey = first; pl.lev.carried = false
        albumStarts.resetMock()
        pl.jump(1)
        albumStarts.assertNotCalled()
        pl.lev.carried = true  // it plays with the level of the album it was part of before
        pl.jump(2)
        albumStarts.assertCalledOnceWith(first)
        nothingToLevel.assertNotCalled()
        assertEqual(listOf(-1, 0, 2, 3).map { n -> pl._albumOf(n) }, listOf(null, first, first, null))
        patch(database, "levelKey", { n: Any? -> "" }) {
            pl.jump(0)
        }
        assertEqual(Pair(albumStarts.callCount, nothingToLevel.callCount), Pair(1, 0), "a song of no album leaves it as it is")
    }

    @Test fun test_what_comes_next_is_reached_only_while_ours_plays() {
        val (first, second, third) = pl.queue.map { e -> e.entry }
        assertEqual(listOf(first, second, third).map { n -> pl.reaches(n) }, listOf(true, true, false))
        pl.jump(2)
        assertEqual(listOf(first, second, third).map { n -> pl.reaches(n) }, listOf(false, false, true))
        pl.pause()
        assertFalse(pl.reaches(third))
    }
}


/** What the history keeps. */
@RunWith(OwnTests::class)
class HeardTest : Listening() {
    fun rows(): Any? {
        val rows = database.query("SELECT title, outcome, position, counted FROM u.listens /* every profile */ ORDER BY id")
        return rows.map { r -> listOf(r["title"], r["outcome"], round(r.num("position")), r["counted"]) }
    }

    fun hears(vararg seconds: Int, dur: Int = 200) {
        for (at in seconds) {
            passes(3)
            poll("PLAYING", at, dur)
        }
    }

    @Test fun test_a_song_of_unknown_length_is_never_called_finished() {
        forget()
        pl.playTracks(listOf(6, 1))
        hears(1, 4, 7, dur = 0)
        pl.next()
        assertEqual(rows(), listOf(listOf("Song 6", "skipped", 7, 0)))
    }

    @Test fun test_a_song_that_left_the_library_is_asked_for_once() {
        pl.playTracks(listOf(2))
        forget()
        val c = database.conn()
        c.execute("UPDATE tracks SET id = 902 WHERE id = 2")
        addCleanup { c.execute("UPDATE tracks SET id = 2 WHERE id = 902") }
        patch(history, "openListen", wraps = original(history, "openListen")) { opened ->
            hears(1, 4, 7, 40, dur = 0)
            assertEqual(Triple(opened.callCount, rows(), pl.listenId), Triple(1, listOf<Any?>(), null))
        }
        assertEqual(pl.state()["position"], 40, "it plays on")
    }

    @Test fun test_a_song_that_counted_before_a_long_pause_keeps_what_was_heard_after_it() {
        forget()
        pl.playTracks(listOf(1, 2))
        hears(*(1 until 120 step 3).toList().toIntArray())
        poll("PAUSED_PLAYBACK", 120)
        passes(player.PAUSE_ENDS_LISTEN + 60)
        poll("PAUSED_PLAYBACK", 120)
        assertEqual(rows(), listOf(listOf("Song 1", "stopped", 118, 1)))
        pl.resume()
        hears(121)
        pl.next()
        assertEqual(rows().map { r -> r.cut(0, 2) }, listOf(Pair("Song 1", "stopped"), Pair("Song 1", "skipped")))
        hears(1)
        pl.playTracks(listOf(3))
        assertEqual(len(rows()), 2, "one that was only passed through leaves nothing")
    }
}


/** What a page is told. */
@RunWith(OwnTests::class)
class AnswerTest : Listening() {

    @Test fun test_the_colour_of_a_cover_is_looked_for_once() {
        val head = dictOf("title" to "Album", "art_hash" to "aaaaaaaaaaaaaaaa")
        for ((album, color, asked) in listOf(
            Triple(dictOf(*head.pairs, "cover_color" to "#112233"), "#112233", listOf<Any?>()),
            Triple(dictOf(*head.pairs, "cover_color" to null), null, listOf(call("a".repeat(16)))),
            Triple(dictOf(), null, listOf<Any?>()),
        )) {
            subTest(str(album)) { patch(database, "albumHead", returnValue = album) { patch(covercolors, "soon") { soon ->
                val track = pl.state()["track"]
                assertEqual(Triple(track["cover_color"], track["album"], soon.calls), Triple(color, "Album", asked))
            } } }
        }
    }

    @Test fun test_the_cover_of_another_source() {
        assertEqual(player.nowArtUrl(pl), "", "ours plays")
        dev.uri = "http://10.0.0.99/stream"; own = dictOf(*RADIO.pairs, "art_url" to "http://10.0.0.99/a.jpg")
        poll("PLAYING", 1)
        assertEqual(player.nowArtUrl(pl), "http://10.0.0.99/a.jpg")
        own = null
        pl.now = null
        poll("PLAYING", 1)
        assertTrue(pl.external)
        assertEqual(player.nowArtUrl(pl), "", "it does not say what")
    }
}


/** Episodes among music, on the device and with the pretend publisher of test_mixed_queue, in real time. */
@RunWith(OwnTests::class)
class EpisodesTest : test_mixed_queue.MixedTest() {
    val GONE = { h: Pretend -> h.say(404) }

    /** Nothing is known of the episode any more. */
    fun leftTheLibrary() {
        val real = original(player, "_track")
        val p = patcher(player, "_track", { n: Any?, plays: Any? -> if (eq(n, number)) null else real(n, plays) })
        p.start()
        addCleanup { p.stop() }
    }

    fun reversed(block: () -> Unit) {
        patch(random, "shuffle", { x: Any? -> (x as MutableList<Any?>).reverse() }) { block() }
    }

    // ── what comes of a queue when podcasts are off ──

    @Test fun test_a_queue_that_comes_here_while_podcasts_are_off() {
        renderers.saveSettings("podcasts" to false)
        class Case(val tracks: List<Any>, val index: Int, val music: List<Int>, val then: Int, val plays: Boolean)
        for (c in listOf(
            Case(listOf(1, "E", 2), 2, listOf(1, 2), 1, true),
            Case(listOf(1, "E", 2), 1, listOf(1, 2), 1, false),
            Case(listOf(1, 2, "E"), 2, listOf(1, 2), 1, false),
            Case(listOf("E", 1, 2), -1, listOf(1, 2), -1, false),
            Case(listOf(1, 2), 1, listOf(1, 2), 1, true),
        )) {
            subTest("tracks" to c.tracks, "index" to c.index) {
                pl = aPlayer()
                dev.uri = ""; dev.transport = "STOPPED"
                val queue = player._entries(c.tracks.map { t -> if (t == "E") long(number) else long(t) })
                val moved = dictOf("queue" to queue, "index" to c.index, "cursor" to null, "at" to 50.0, "mode" to (if (c.index >= 0) "play" else ""))
                patch(pl, "_seekOncePlaying") { to ->
                    pl._takeOver(moved)
                    assertEqual(Triple(this.tracks(), pl.index, pl._playingOurs()), Triple(c.music, c.then, c.plays))
                    assertEqual(to.calls.map { x -> x.args }, if (c.plays) listOf(listOf(50.0)) else listOf<Any?>(), "an episode's place is no song's")
                }
                assertEqual("/media/2." in dev.uri, c.plays)
            }
        }
    }

    @Test fun test_they_are_passed_over_while_podcasts_are_off() {
        queue(1, 2, "E", 2)
        pl.queue[1].track = 999  // a song that left the library
        assertEqual(pl._nextPos(), 2)
        patch(podcasts, "ready", { false }) {
            assertEqual(pl._nextPos(), 3)
        }
    }

    @Test fun test_one_that_is_tapped_as_podcasts_are_turned_off() {
        pl.playEpisode(number)  // its publisher has answered
        queue(1, "E")
        patch(podcasts, "ready", { false }) { assertRaisesRegex<UpnpError>("podcasts are turned off") {
            pl.jump(1)
        } }
        assertEqual(Pair(now(), "/media/1." in dev.uri), Pair(1, true))
    }

    @Test fun test_turned_off_before_anything_played() {
        for ((tracks, left) in listOf(Pair(longs(listOf(number, 1)), listOf(1)), Pair(longs(listOf(1, 2)), listOf(1, 2)))) {
            val pl = aPlayer()
            pl.add(tracks)
            val version = pl.version
            pl.noEpisodes()
            assertEqual(Triple(pl.queue.map { e -> e.track }, pl.index, pl.version > version), Triple(left, -1, long(number) in tracks))
        }
    }

    // ── where a queue and an episode begin ──

    @Test fun test_from_a_place_that_was_asked_for() {
        database.lock().hold {
            database.conn().execute("UPDATE u.podcast_episodes SET duration = ?", LENGTH)
            database.conn().commit()
        }
        put(AT)
        for ((at, begins) in listOf<Pair<Int?, Number>>(Pair(1200, 1200), Pair(LENGTH + 50, LENGTH - podcasts.END_MARGIN), Pair(null, BEGINS))) {
            pl.playEpisode(number, at = at?.toDouble())
            assertEqual(pl._goesOn!![1], begins)
        }
        database.lock().hold {
            database.conn().execute("UPDATE u.podcast_episodes SET duration = 0")
            database.conn().commit()
        }
        pl.playEpisode(number, at = LENGTH + 50.0)
        assertEqual(pl._goesOn!![1], LENGTH + 50, "nobody knows how long it is")
    }

    @Test fun test_why_it_cannot_be_had() {
        for ((status, words) in listOf(Pair(503, "too many episodes play at once"), Pair(404, "cannot be had from its publisher"))) {
            patch(podcastrelay, "file", sideEffect = podcastrelay.Failed(status)) { assertRaisesRegex<UpnpError>(words) {
                pl.playEpisode(number)
            } }
        }
        assertEqual(pl.queue, listOf<Any?>())
    }

    @Test fun test_a_list_without_a_place_to_start_at() {
        reversed { patch(random, "randrange", { n: Any?, _: Any?, _: Any? -> n as Int - 1 }) {
            queue("E", 1, 2, start = null)
            assertEqual(Pair(now(), tracks()), Pair("E", listOf("E", 1, 2)), "the first")
            pl.playTracks(longs(listOf(1, number, 2)), null, shuffle = true)
        } }
        assertEqual(Pair(now(), pl.shuffle), Pair(2, true), "any of them")
    }

    @Test fun test_a_list_that_begins_with_one_nobody_knows_any_more() {
        server.answers["/walk1.mp3"] = GONE
        leftTheLibrary()
        queue("E", 1)
        assertEqual(Pair(now(), pl.state()["error"]), Pair(1, "An episode could not be had: on to the next one"))
    }

    @Test fun test_only_so_many_of_a_new_list_are_asked_for() {
        val asked = sharedList<Any?>()
        server.answers["/walk1.mp3"] = { h -> asked.add(1); h.say(404) }
        patch(podcastrelay, "AGAIN", 0.0) {
            queue(*Array(9) { "E" }, 1)
        }
        assertEqual(Triple(len(asked), pl.index, now()), Triple(player.MISSING_MOST, 9, 1))
    }

    // ── one that cannot be had ──

    @Test fun test_after_five_that_repeat_the_music_begins_again() {
        val asked = sharedList<Any?>()
        server.answers["/walk1.mp3"] = { h -> asked.add(1); h.say(404) }
        patch(podcastrelay, "AGAIN", 0.0) {
            queue("E", 1, *Array(9) { "E" }, start = 1, repeat = "all")
            assertEqual(ends(), 1)
        }
        assertEqual(Pair(len(asked), pl.index), Pair(player.MISSING_MOST, 1))
    }

    @Test fun test_passed_over_by_a_page_that_cannot_play_them() {
        queue(*Array(9) { "E" }, 1)
        for (n in 1 until player.MISSING_MOST) {
            assertEqual(pl.next(skipped = true)["index"], n)
        }
        assertEqual(pl.next(skipped = true)["index"], 9, "after five in a row only music is looked for")
        queue(*Array(9) { "E" }, 1)
        for (n in 1 until player.MISSING_MOST + 2) {
            assertEqual(pl.next()["index"], n, "somebody who presses Next hears each")
        }
    }

    @Test fun test_whoever_queued_it_follows_it_no_more() {
        val asked = sharedList<Any?>()
        queue(1, "E", 2)
        pl.queue[1].by = profiles.add("Bo", null)  // of whom that is so: others follow it still
        patch(podcastrelay, "file", sideEffect = every { a -> asked.add(a) }) {
            assertEqual(ends(), 2)
        }
        assertEqual(asked, listOf<Any?>(), "its publisher is not asked")
        assertIn("could not be had", pl.state()["error"])
    }

    @Test fun test_one_that_nobody_knows_any_more() {
        queue(1, "E", 2)
        server.answers["/walk1.mp3"] = GONE
        leftTheLibrary()
        assertEqual(ends(), 2)
        assertEqual(pl.state()["error"], "An episode could not be had: on to the next one")
    }

    @Test fun test_a_queue_of_nothing_that_is_still_there() {
        val pl = aPlayer()
        pl.add(listOf(number))
        pl.repeat = "one"
        assertTrue(pl.state()["has_next"])
        podcasts.remove(1)
        database.lock().hold {
            database.conn().execute("DELETE FROM u.podcast_episodes")
            database.conn().commit()
        }
        assertFalse(pl.state()["has_next"])
    }

    @Test fun test_a_fault_while_it_is_asked_for_does_not_stop_the_music() {
        for ((overtaken, on) in listOf(Pair(false, 2), Pair(true, 1))) {
            subTest("overtaken" to overtaken) {
                queue(1, "E", 2)
                forget()
                poll("PLAYING", 198, 200)
                val go = threading.Event(); val ended = threading.Event()

                fun fault(a: List<Any?>): Any? {
                    go.wait(5)
                    throw RuntimeError("odd")
                }

                patch(pl, "_lookAt", sideEffect = every(::fault)) { patch(threading, "excepthook", { _: Any?, _: Any? -> ended.set() }) {
                    poll("STOPPED", 0, 200)
                    assertEqual(now(), "E")
                    if (overtaken) {
                        pl.playTracks(listOf(1, 2))
                    }
                    go.set()
                    assertTrue(ended.wait(5))
                } }
                assertEqual(Pair(now(), pl.state()["playing"]), Pair(on, true))
            }
        }
    }

    @Test fun test_a_publisher_that_stays_busy_is_asked_for_so_long() {
        var now = 100.0
        patch(time, "monotonic", { now }) { patch(time, "sleep", { s: Any? -> now += float(s) }) { patch(podcastrelay, "file", sideEffect = podcastrelay.Failed(503)) { asked ->
            assertRaises<podcastrelay.Failed> {
                pl._lookAt(long(number), "", 1.0, { true })
            }
            assertEqual(Pair(asked.callCount, now), Pair(6, 101.25))
            assertRaises<podcastrelay.Failed> {
                pl._lookAt(long(number), "", 1.0, { false })
            }
            assertEqual(asked.callCount, 7, "nobody wants it any more")
        } } }
    }

    // ── while its publisher is asked ──

    @Test fun test_the_device_has_another_source_and_refuses_to_stop() {
        for ((code, status) in listOf(Pair("701", 0), Pair("", 500))) {
            subTest("code" to code, "status" to status) {
                forget()
                queue(1, "E")
                val real = original(dev, "call")
                patch(dev, "call", { service: Any?, action: Any?, args: Any? ->
                    if (action == "Stop") {
                        throw refused("no", code, status)
                    }
                    real(service, action, args)
                }) {
                    pl.jump(1)
                    until({ answered() })
                }
                assertIn("/media/${s(number)}", starts())
            }
        }
    }

    @Test fun test_from_its_start_also_when_its_publisher_is_asked_once_more() {
        put(AT)
        pl.standby = true
        patch(pl, "wake", sideEffect = { pl.pause(); true }) {
            pl.playEpisode(number, fromStart = true)
        }
        assertEqual(Pair(now(), pl.state()["playing"]), Pair("E", false), "held, as the device woke up")
        pl.standby = false
        val slow = this.slow()
        pl.resume()
        until({ slow.asked })
        assertEqual(Pair(pl.state()["playing"], pl.state()["position"]), Pair(true, 0))
        answers(slow)
        assertNotEqual((pl._goesOn or { listOf(null) })[0], pl._started, "it begins at its start")
    }

    @Test fun test_sent_to_sleep_by_its_remote_meanwhile() {
        val slow = chosen()
        patch(streammagic, "zone", { _: Any? -> dictOf("standby" to true, "volume_db" to null, "volume_percent" to null) }) {
            poll("STOPPED", 0, 200)
        }
        val s = pl.state()
        assertEqual(Triple(now(), s["playing"], pl.standby), Triple("E", false, true))
        slow.go.set()
        time.sleep(0.1)
        assertNotIn("/media/${s(number)}", dev.uri)
    }

    fun pausedAsItWasChosen() {
        val slow = chosen()
        pl.pause()
        slow.go.set()
        until({ podcastrelay.known(long(number)) })  // its publisher has answered: that is not taken for an answer to the next one
        dev.calls.clear()
    }

    @Test fun test_what_the_device_plays_just_after_that_pause() {
        for ((what, uri, external) in listOf(Triple("another app's", "http://10.0.0.99/x.mp3", true), Triple("the episode, by its remote", "", false))) {
            subTest(what) {
                pausedAsItWasChosen()
                dev.uri = uri or { pl._item(1).first }
                val paused = pl._unaskedAt
                val s = patch(time, "time", { paused + 1 }) {  // a second after it, however busy the computer is
                    poll("PLAYING", 5)
                }
                assertEqual(Triple(now(), s["external"], s["playing"]), Triple("E", external, !external))
                assertEqual(dev.calls.count { it == "Pause" }, 0, "nobody is hushed")
            }
        }
    }

    @Test fun test_the_clock_was_set_back_after_that_pause() {
        pausedAsItWasChosen()
        pl._unaskedAt += 3600
        val s = poll("PLAYING", 61, 200)
        assertEqual(Pair(now(), s["playing"]), Pair(1, true), "what it plays is taken as it is")
    }

    // ── whose place ──

    @Test fun test_who_takes_over_what_somebody_left_who_does_not_follow_it() {
        for ((who, told, ear) in listOf(Triple("bo", listOf("Play"), "bo"), Triple("cy", listOf("Play"), "cy"), Triple("main", listOf("SetAVTransportURI", "Play"), ""))) {
            subTest(who) {
                val people = dictOf("bo" to boListens("E", name = "Bo $who"), "cy" to profiles.add("Cy $who", null), "main" to "main")
                poll("PLAYING", 300)
                poll("PAUSED_PLAYBACK", 300)
                pl._pausedAt = time.time() - player.PAUSE_ENDS_LISTEN - 1
                dev.calls.clear()
                profiles.use(people[who] as String) {
                    pl.resume()
                }
                assertEqual(Pair(did(), pl.queue[0].ear), Pair(told, people.get(ear, "")))
            }
        }
    }

    @Test fun test_who_follows_it_since_they_began_goes_on_where_they_are() {
        val bo = boListens("E")
        poll("PLAYING", 300)
        poll("PAUSED_PLAYBACK", 300)
        pl._pausedAt = time.time() - player.PAUSE_ENDS_LISTEN - 1
        dev.calls.clear()
        profiles.use(bo) { patch(podcasts, "follows", returnValue = true) { patch(podcasts, "beginsAt", returnValue = 900.0) {
            pl.resume()
        } } }
        assertEqual(did(), listOf("Play"))
    }

    @Test fun test_a_pause_just_after_a_play_that_would_go_on_elsewhere() {
        pausedAt(1200)
        elsewhere(3000)
        val wakes = original(pl, "_wakeFor")

        fun thenPause(number: Any?, starts: Any?): Any? {
            pl.pause()
            return wakes(number, starts)
        }

        dev.calls.clear()
        patch(pl, "_wakeFor", ::thenPause) {
            pl.resume()
        }
        assertEqual(did(), listOf<Any?>(), "Pause was the last word")
    }

    @Test fun test_back_from_an_episode_that_is_heard_without_a_trace() {
        put(AT)
        queue(1, "E", 2, start = 1)
        pl.transport = "STOPPED"; dev.transport = "STOPPED"
        val bo = profiles.add("Bo", null)
        profiles.use(bo) {
            pl.resume()
            poll("PLAYING", 300)
            pl.jump(0)
        }
        assertEqual(pl.queue.map { e -> Pair(e.by, e.ear) }, listOf(Pair(bo, ""), Pair("main", bo), Pair(bo, "")), "their music, as they listen")
    }

    @Test fun test_in_private_nothing_is_looked_up_that_was_heard_elsewhere() {
        addCleanup { profiles.keep("incognito", false, "main") }
        for ((private, told) in listOf(Pair(false, listOf("SetAVTransportURI", "Play")), Pair(true, listOf("Play")))) {
            put(0)
            pausedAt(1200)
            elsewhere(3000)
            profiles.keep("incognito", private, "main")
            dev.calls.clear()
            pl.resume()
            assertEqual(did(), told)
        }
    }

    /** A jump is sent there, and the device says for a while where it was. Then that it never went. */
    @Test fun test_until_the_device_is_at_its_place_that_place_stays() {
        val real = dev.call

        fun late(service: Any?, action: Any?, vararg args: Pair<String, Any?>): Any? {
            if (action == "Seek") {
                sought.add(args.toMap()["Target"] as String)
                return mutableMapOf<String, String>()
            }
            return real(service, action, args)
        }

        dev.call = ::late
        for (bo in listOf(false, true)) {
            subTest("bo" to bo) {
                pl = aPlayer()
                put(AT)
                if (bo) {
                    val other = profiles.add("Bo", null)
                    queue("E")
                    pl.queue[0].ear = other
                    pl._seekOncePlaying(float(BEGINS))
                } else {
                    queue("E")
                }
                sought.clear()
                poll("PLAYING", 2)
                until({ sought })
                until({ pl._seekHold })
                assertGreater(poll("PLAYING", 3)["position"], BEGINS - 1)
                assertEqual(pl._leadsTo, BEGINS, "only the device's own word is that it is there")
                pl._seekHold!!.at -= player.Player.SEEK_HOLD + 1
                later()
                assertEqual(poll("PLAYING", 10)["position"], 10)
                assertAlmostEqual(place()!!.first as Number, if (bo) AT else BEGINS, delta = 2, msg = "not where the device is")
                poll("PLAYING", int(BEGINS) + 1)
                assertEqual(pl._leadsTo, 0)
            }
        }
    }

    @Test fun test_a_jump_is_its_place_only_when_it_plays_there() {
        pl.playEpisode(number, fromStart = true)
        poll("PLAYING", 900)
        dev.transport = "TRANSITIONING"  // it loads
        pl.seek(600.0)
        assertEqual(Pair(pl.state()["position"], place()), Pair(600, Pair(900, 0)))
        later()
        poll("PLAYING", 601)
        assertEqual(place(), Pair(601, 0))
    }

    // ── what is shown ──

    @Test fun test_a_radio_that_does_not_say_its_place_shows_none_of_ours() {
        started()
        assertEqual(pl.state()["position"], 293)
        val s = patch(streammagic, "nowPlaying", { _: Any? -> dictOf(*RADIO.pairs) }) {
            poll("STOPPED", 0)
        }
        assertEqual(Pair(s["external"], s["position"]), Pair(true, 0))
    }

    @Test fun test_the_colour_of_its_picture() {
        queue("E")
        for (color in listOf("#112233", null)) {
            patch(covercolors, "known", { _: Any? -> color }) { patch(covercolors, "soon") { soon ->
                assertEqual(pl.state()["track"]["cover_color"], color)
                assertEqual(soon.callCount, if (color == null) 1 else 0, "looked for only when nobody did")
            } }
        }
    }
}
