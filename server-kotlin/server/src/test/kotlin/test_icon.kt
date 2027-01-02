/** The icon's files are all of the drawing in tools/icon/icon.svg (tools/icon_files.py). */
package test_icon

import base.*
import org.junit.Test
import server.*
import testing.*


class IconTest : TestCase() {
    val root = Path(__test__).resolve().parent.parent

    /** The players' test: the page shows the icon, and asks whether the device shows it. */
    @Test fun test_a_device_that_keeps_pictures_by_their_address_shows_a_new_one() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val pl = player.Player(queueFile = Path(tmp.name) / "queue.json", poll = false)
        val run = devicetest.Run(pl, null, dictOf("steps" to dictOf()))
        patch(pl, "_baseUrl", returnValue = "http://server") { patch(run, "_url", returnValue = "http://server/a.flac") {
            val now = run._meta(Path("a.flac"), 5.0)
            val kept = hashlib.sha256((root / "static/icons/icon-512.png").readBytes()).hexdigest().cut(0, 12)
            assertIn("http://server/static/icons/icon-512.png?v=$kept<", now)
        } }
    }

    /** tools/icon/title.svg is the drawing; the pages have it in them, so that the title is there at once. */
    @Test fun test_the_title_has_the_letters_of_its_drawing() {
        val kept = (root / "tools" / "icon" / "title.svg").readText().strip().replace(" xmlns=\"http://www.w3.org/2000/svg\"", "")
        for (page in listOf("static/index.html", "static/lab/themes.html")) {
            val text = (root / page).readText()
            assertEqual(re.findall("""<svg class="title-letters".*?</svg>""", text), listOf(kept), "$page: put tools/icon/title.svg in it")
            assertRegex(text, """<[^>]*aria-label="Wax Player"[^>]*><svg class="title-letters"""")
        }
    }
}
