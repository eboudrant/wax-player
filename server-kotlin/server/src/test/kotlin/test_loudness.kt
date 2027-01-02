/** Album loudness (server/loudness.py) without ffmpeg: what is kept, what is asked for and the pass in the background. Measuring real
 * files is in test_levelling.py. */
package test_loudness

import base.*
import org.junit.Test
import server.*
import testing.*


abstract class Library : TestCase() {
    var tracks = 0
    lateinit var measured: Mock
    lateinit var about: Mock
    lateinit var waits: Mock  // of the trigger
    lateinit var sets: Mock

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        database.connect(root / "library.db", root / "user.db")
        tracks = 0
        val trigger = threading.Event()
        val wait = patcher(trigger, "wait"); val set = patcher(trigger, "set")
        for (what in listOf(
            patcher(libraries, "resolve", { p: String -> Path("/music") / p }),
            patcher(loudness, "_notMeasured", sharedMap<String, Int>()),
            patcher(loudness, "_wanted", mutableListOf<String>()),
            patcher(loudness, "_state", sharedMap<String, Any?>("running" to false, "done" to 0, "total" to 0, "current" to "")),
            patcher(loudness, "_trigger", trigger),
        )) {
            what.start()
            addCleanup { what.stop() }
        }
        waits = wait.start(); sets = set.start()
        addCleanup { wait.stop() }
        addCleanup { set.stop() }
        val patch = patcher(media, "loudness", returnValue = -20.0)
        measured = patch.start()
        addCleanup { patch.stop() }
        val tags = patcher(media, "about", returnValue = null)
        about = tags.start()
        addCleanup { tags.stop() }
    }

    /** An album `n` with that many tracks of 100 seconds; its key. */
    fun album(n: Int, tracks: Int = 2, added: Int = 0): String {
        val key = "A$n"; val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, added_at) VALUES (?, ?, 'T', 'Artist', ?, ?)", n, key, key, added)
        for (i in 0 until tracks) {
            this.tracks += 1
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, home_key)" +
                " VALUES (?, ?, ?, 0, 0, 'S', 'Artist', 'T', ?, 100, ?, ?)",
                this.tracks, "$key/$i.flac", key, i, n, key,
            )
        }
        c.commit()
        return key
    }

    /** The albums `discs` are one disc: the set `key`. */
    fun oneDisc(key: String, vararg discs: String) {
        val c = database.conn()
        for ((i, d) in discs.withIndex()) {
            c.execute(
                "INSERT INTO set_discs (disc_key, album_key, position, merged, name, title, artist, year, genre," +
                " folder, track_count, duration, format, added_at)" +
                " VALUES (?, ?, ?, 1, '', 'T', 'Artist', 0, '', '', 2, 200, 'FLAC', 0)",
                d, key, i,
            )
        }
        c.commit()
    }

    fun keep(key: String, lufs: Double, tracks: Int = 2) {
        loudness._store(key, lufs, "r128", tracks)
    }
}


class NumbersTest : TestCase() {
    @Test fun test_what_is_no_number_gives_no_gain() {
        assertIsNone(loudness.gainFor(float("-inf")), "silence")
        assertIsNone(loudness.gainFor(float("nan")))
    }

    @Test fun test_a_track_without_a_length_or_a_number_does_not_count() {
        assertEqual(loudness.albumLufs(listOf(Pair(-10.0, 100.0), Pair(-30.0, 0.0), Pair(float("-inf"), 100.0))), -10.0)
    }

    @Test fun test_a_tag_that_cannot_be_read_is_none() {
        for ((data, want) in listOf(Pair(null, null), Pair(dictOf("format" to dictOf()), null), Pair(dictOf("format" to dictOf("tags" to null)), null))) {
            subTest(msg = repr(data)) { patch(media, "about", returnValue = data) {
                assertEqual(loudness.tagAlbumGain(Path("x")), want)
            } }
        }
        val tags = dictOf("format" to dictOf("tags" to dictOf("ReplayGain_Album_Gain" to " -7.25 dB ")))
        patch(media, "about", returnValue = tags) {
            assertEqual(loudness.tagAlbumGain(Path("x")), -7.25)
        }
    }
}


class MeasureTest : Library() {
    @Test fun test_tags_that_do_not_agree_are_not_used() {
        val key = album(1)
        for (gains in listOf(listOf("-3.0 dB", "-5.0 dB"), listOf("-3.0 dB", null))) {
            subTest(msg = repr(gains)) {
                loudness.forget(setOf(key))
                about.sideEffect = gains.map { g -> dictOf("format" to dictOf("tags" to (if (g != null) dictOf("replaygain_album_gain" to g) else dictOf()))) }
                assertEqual(loudness.measureAlbum(key), dictOf("lufs" to -20.0, "source" to "r128", "tracks" to 2))
            }
        }
    }

    @Test fun test_an_album_with_other_tracks_is_measured_again() {
        val key = album(1)
        keep(key, -9.0, tracks = 1)
        assertIsNone(loudness.stored(key, 2))
        assertEqual(loudness.measureAlbum(key)!!["lufs"], -20.0)
        assertEqual(loudness.stored(key, 2)!!["lufs"], -20.0)
    }

    @Test fun test_an_album_that_is_not_there() {
        assertIsNone(loudness.measureAlbum("nothing"))
        assertEqual(loudness.albumGain("nothing"), Pair(null, "unknown"))
        assertEqual(loudness._wanted, listOf<Any?>(), "not asked for")
    }

    @Test fun test_what_was_measured_while_waiting_is_not_measured_again() {
        val key = album(1)
        val waited = threading.Lock()
        val real = original(waited, "acquire")

        patch(loudness, "_measureLock", waited) { patch(waited, "acquire", { blocking: Any?, timeout: Any? ->
            keep(key, -9.0)  // by whoever had the turn
            real(blocking, timeout)
        }) {
            assertEqual(loudness.measureAlbum(key)!!["lufs"], -9.0)
        } }
        measured.assertNotCalled()
    }

    @Test fun test_asked_for_twice_it_waits_once() {
        loudness.want("A1")
        loudness.want("A1")
        assertEqual(loudness._wanted, listOf("A1"))
    }
}


/** A set made one disc: its loudness comes from the albums inside. */
class OneDiscTest : Library() {
    lateinit var discs: List<String>

    override fun setUp() {
        super.setUp()
        discs = listOf(album(1), album(2))
        oneDisc("set", *discs.toTypedArray())
    }

    @Test fun test_worked_out_from_its_albums() {
        for ((d, lufs) in discs.zip(listOf(-10.0, -20.0))) {
            keep(d, lufs)
        }
        val whole = loudness.measureAlbum("set")!!
        assertEqual(Pair(whole["source"], whole["tracks"]), Pair("discs", 4))
        assertAlmostEqual(whole.num("lufs"), -12.6, delta = 0.05)
        assertEqual(loudness.albumGain("set"), Pair(loudness.gainFor(whole.num("lufs")), "ready"))
        measured.assertNotCalled()
    }

    @Test fun test_asked_for_until_every_disc_was_tried() {
        keep(discs[0], -10.0)
        assertEqual(loudness.albumGain("set"), Pair(null, "measuring"))
        assertEqual(loudness._wanted, listOf("set"))
        loudness._notMeasured[discs[1]] = 2  // tried, and nothing came of it
        assertEqual(loudness.albumGain("set"), Pair(loudness.gainFor(-10.0), "ready"), "by the disc that could be")
    }

    @Test fun test_nothing_of_it_could_be_measured() {
        measured.returnValue = null
        assertIsNone(loudness.measureAlbum("set"))
        assertEqual(loudness.albumGain("set"), Pair(null, "unknown"))
        assertEqual(loudness._wanted, listOf<Any?>())
    }
}


class Enough : Exception()


/** The worker, run here: it ends when it would wait the second time. */
class BackgroundTest : Library() {
    fun runIt(enabled: () -> Boolean = { false }, rounds: Int = 1): Mock {
        waits.sideEffect = List(rounds) { null } + listOf(Enough())
        val thread: Mock
        patch(threading, "Thread", returnValue = threading.Thread({})) { m ->
            thread = m
            loudness.startBackground(enabled)
        }
        patch(builtins, "print") { said ->
            assertRaises<Enough> {
                (thread.callArgs.kwargs["target"] as Function0<*>)()
            }
            return said
        }
    }

    fun order(): List<String> {
        val done = mutableListOf<String>()
        val real = original(loudness, "measureAlbum")

        fun measure(key: String): Any? {
            done.add(key)
            return real(key)
        }

        val patch = patcher(loudness, "measureAlbum", { key: String -> measure(key) })
        patch.start()
        addCleanup { patch.stop() }
        return done
    }

    @Test fun test_only_what_was_asked_for_while_levelling_is_off() {
        album(1); album(2)
        loudness.want("A2")
        val done = order()
        runIt()
        assertEqual(done, listOf("A2"))
        assertIsNotNone(loudness.stored("A2"))
    }

    @Test fun test_the_whole_library_newest_first_while_it_is_on() {
        album(1, added = 1); album(2, added = 2); album(3, added = 3)
        val done = order()
        patch(scanner, "arrivingAlbumIds", returnValue = setOf(3L)) {
            runIt({ true })
        }
        assertEqual(done, listOf("A2", "A1"), "not the one that is still being copied")
        assertEqual(loudness.state(), dictOf("running" to false, "done" to 2, "total" to 2, "current" to ""))
    }

    @Test fun test_an_album_about_to_play_goes_first() {
        album(1, added = 1); album(2, added = 2)
        val done = mutableListOf<String>()

        fun measure(key: String): Any? {
            done.add(key)
            if (key == "A2") {
                loudness.want("A9")
            }
            return null
        }

        patch(loudness, "measureAlbum", { key: String -> measure(key) }) { patch(scanner, "arrivingAlbumIds", returnValue = setOf<Long>()) {
            runIt({ true })
        } }
        assertEqual(done, listOf("A2"), "the pass is left for what is asked for")
        assertEqual(loudness._wanted, listOf("A9"))
    }

    @Test fun test_turned_off_in_the_middle_of_a_pass_it_stops() {
        album(1, added = 1); album(2, added = 2)
        val done = order()
        val enabled = Mock(sideEffect = listOf(true, true, false))
        patch(scanner, "arrivingAlbumIds", returnValue = setOf<Long>()) {
            runIt({ enabled() as Boolean })
        }
        assertEqual(done, listOf("A2"))
        sets.assertCalledOnceWith()  // back to the top at once
    }

    @Test fun test_one_that_fails_does_not_end_the_worker() {
        album(1); album(2)
        loudness.want("A1")
        val said: Mock
        patch(loudness, "measureAlbum", sideEffect = OSError("disk")) { tried ->
            patch(scanner, "arrivingAlbumIds", returnValue = setOf<Long>()) {
                said = runIt({ true })
            }
            assertEqual(tried.callCount, 3)
        }
        assertEqual(said.callCount, 3)
        assertFalse(loudness.state()["running"])
    }
}
