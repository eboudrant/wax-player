/** One colour for each cover (server/covercolors.py). */
package test_covercolors

import base.*
import org.junit.Test
import server.*
import testing.*

var FFMPEG = shutil.which("ffmpeg")


/** A hundred pixels: ((r, g, b), how many), ... */
fun pixels(vararg parts: Any?): ByteArray {
    val out = bytes(parts.flatMap { (rgb, n) -> List(int(n)) { items(rgb).map { int(it) } }.flatten() })
    check(len(out) == 300)
    return out
}


fun channels(color: String): List<Int> {
    return listOf(1, 3, 5).map { i -> color.cut(i, i + 2).toInt(16) }.toList()
}


class ColorTest : TestCase() {
    @Test fun test_one_colour_is_that_colour() {
        for (rgb in listOf(Triple(30, 60, 160), Triple(200, 120, 40), Triple(40, 110, 70))) {
            for ((got, wanted) in channels(covercolors.ofPixels(pixels(Pair(rgb, 100)))).zip(rgb.toList())) {
                assertAlmostEqual(got, wanted, delta = 1)
            }
        }
    }

    @Test fun test_no_colour() {
        assertEqual(covercolors.ofPixels(b("")), "")
        assertEqual(covercolors.ofPixels(pixels(Pair(Triple(0, 0, 0), 40), Pair(Triple(128, 128, 128), 30), Pair(Triple(255, 255, 255), 30))), "", "black and white")
        assertEqual(covercolors.ofPixels(pixels(Pair(Triple(14, 4, 4), 100))), "", "nearly black")
        assertEqual(covercolors.ofPixels(pixels(Pair(Triple(128, 128, 128), 97), Pair(Triple(220, 20, 20), 3))), "", "a small sticker on it")
    }

    @Test fun test_the_hue_of_the_most_and_the_grey_does_not_count() {
        val (r, _, b) = channels(covercolors.ofPixels(pixels(Pair(Triple(240, 240, 240), 60), Pair(Triple(30, 60, 160), 30), Pair(Triple(200, 40, 40), 10))))
        assertGreater(b, r)
    }

    @Test fun test_many_hues_give_a_paler_one() {
        fun spread(color: String): Int {
            return channels(color).max() - channels(color as String).min()
        }

        val many = covercolors.ofPixels(pixels(Pair(Triple(200, 40, 40), 25), Pair(Triple(40, 160, 40), 25), Pair(Triple(40, 60, 200), 25), Pair(Triple(200, 180, 40), 25)))
        assertLess(spread(many), spread(covercolors.ofPixels(pixels(Pair(Triple(40, 60, 200), 100)))))
    }
}


class KeptTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        for (patch in listOf(patcher(config, "ART_DIR", root), patcher(covercolors, "_tried", mutableMapOf<String, Double>()))) {
            patch.start()
            addCleanup { patch.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 'abc')")
        c.commit()
    }

    @Test fun test_found_once_and_said_with_the_album() {
        assertIsNone(database.albumHead(1L)["cover_color"], "not looked for yet")
        assertIsNone(database.listAlbums()[0]["cover_color"])
        var color = ""
        patch(covercolors, "_pixels", returnValue = pixels(Pair(Triple(30, 60, 160), 100))) {
            color = covercolors.find("abc")
        }
        assertRegex(color, "^#[0-9a-f]{6}\$")
        assertEqual(database.albumHead(1L)["cover_color"], color)
        assertEqual(database.listAlbums()[0]["cover_color"], color)
        assertEqual(database.getAlbum(1L)["cover_color"], color)
    }

    @Test fun test_a_cover_without_colour_is_not_looked_for_again() {
        patch(covercolors, "_pixels", returnValue = pixels(Pair(Triple(90, 90, 90), 100))) {
            assertEqual(covercolors.find("abc"), "")
        }
        assertEqual(database.albumHead(1L)["cover_color"], "")
        assertEqual(database.getAlbum(1L)["cover_color"], "", "known: it has none")
    }

    /** The work is done where it is asked for, not in a thread. */
    fun atOnce() {
        val thread = patcher(threading, "Thread", sideEffect = { target: Any?, _: Any?, _: Any? -> Started { call(target) } })
        thread.start()
        addCleanup { thread.stop() }
    }

    @Test fun test_a_picture_that_cannot_be_read_keeps_nothing_and_is_tried_again_later() {
        atOnce()
        patch(covercolors, "_pixels", returnValue = b("")) { read ->
            for (_ in 0 until 3) {
                covercolors.soon("abc")
            }
            covercolors.soon("")
            assertEqual(read.callCount, 1)
            assertIsNone(database.albumHead(1L)["cover_color"])
            covercolors._tried["abc"] = covercolors._tried.getValue("abc") - covercolors.AGAIN
            covercolors.soon("abc")
            assertEqual(read.callCount, 2)
        }
    }

    @Test fun test_one_after_the_other_and_a_failure_does_not_stop_the_next() {
        val started = mutableListOf<Any?>()
        patch(threading, "Thread", sideEffect = { target: Any?, _: Any?, _: Any? -> Started { started.add(target) } }) {
            for (digest in listOf("a", "b", "c")) {
                covercolors.soon(digest)
            }
        }
        assertEqual(len(started), 1, "one thread")
        patch(covercolors, "find", sideEffect = listOf(sqlite3.OperationalError("full"), "", "")) { find ->
            assertLogs("wax.covercolors") {
                call(started[0])
            }
            assertEqual(find.callArgsList.map { c -> c.args[0] }, listOf("a", "b", "c"))
        }
        assertFalse(covercolors._working)
    }

    @Test fun test_a_real_picture() {
        skipUnless(FFMPEG, "needs ffmpeg")
        val picture = config.ART_DIR / "abc-300.jpg"
        subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=0x1e3ca0:s=300x300", "-frames:v", "1", str(picture)), check = true)
        val (r, g, b) = channels(covercolors.find("abc"))
        assertTrue(b > 130 && r < 60 && g < 90, Triple(r, g, b))
        assertEqual(covercolors.find("missing"), "")
    }
}


/** `mock.Mock(start=...)` for a thread: what Kotlin's `Thread` gives back has to be one. */
class Started(val instead: () -> Any?) : threading.Thread() {
    override fun start() {
        instead()
    }
}


@Suppress("UNCHECKED_CAST")
fun call(target: Any?) {
    (target as () -> Any?)()
}
