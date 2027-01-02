/** Release notes people read (server/releasenotes.py): the files of server/releases/, what GitHub's text tells, what is used here. */
package test_releasenotes

import base.*
import org.junit.Test
import server.*
import server.upnp.device.Device
import testing.*

val ROOT = Path(__test__).resolve().parent.parent

val NOTES = """<!-- wax-player 26.2.0 2026-12-20 -->

### Drive, faster
Backups go up
in one go.
<!-- show: Google Drive backups -->
<!-- for: drive -->

### For everyone
Words.

### Also
- One thing,
  on two lines.
- Two discs. <!-- for: discogs -->

### Getting ready
More.
"""


class DecisionsTest : TestCase() {
    @Test fun test_a_browser_is_no_device_of_the_house() {
        fun devices(vararg udns: String): Pair<Boolean, Boolean> {
            val found = udns.map { u -> Device(location = "", udn = u, name = "", manufacturer = "", model = "", deviceType = "") }
            patch(renderers, "allDevices", returnValue = found) {
                return Pair(releasenotes.USED["devices"]!!(), releasenotes.USED["streamer"]!!())
            }
        }

        assertEqual(devices("browser:1"), Pair(false, false))
        assertEqual(devices("browser:1", "uuid:a"), Pair(false, true))
        assertEqual(devices("uuid:a", "uuid:b"), Pair(true, true))
    }

    @Test fun test_a_version_from_a_checkout_is_told_everything_newer_than_its_notes() {
        val ours = releasenotes.parse("<!-- wax-player 2.0.0 2026-01-01 -->\n### Ours\n")
        val text = listOf("2.0.0", "1.0.0").map { v -> "<!-- wax-player $v 2026-01-01 -->\n### A\n" }.joinToString("")
        for ((version, told) in listOf(Pair("dev", listOf("1.0.0")), Pair("0.5.0", listOf("1.0.0")), Pair("1.0.0", listOf<Any?>()))) {
            patch(config, "VERSION", version) { patch(releasenotes, "withTheCode", returnValue = ours) {
                assertEqual(releasenotes.public(text)["releases"].filter { r -> !truthy(r["installed"]) }.map { r -> r["version"] }, told, version)
            } }
        }
    }

    @Test fun test_what_keeps_notes_from_going_out() {
        fun problems(body: String, version: String = "1.0.0"): List<String> {
            return releasenotes.problems(version, "<!-- wax-player 1.0.0 2026-01-01 -->\n$body")
        }

        assertEqual(problems("### A title\nWords."), listOf<Any?>())
        assertIn("the first line", problems("### A\nb", "1.0.1")[0])
        assertIn("the first line", problems("no entry")[0])
        assertIn("too long", " ".join(problems("### " + "t".repeat(releasenotes.MAX_TITLE) + "\nWords.")))
        assertIn("too long", " ".join(problems("### T\n" + "x".repeat(releasenotes.MAX_TEXT))))
    }

    @Test fun test_the_page_on_github_needs_the_notes_of_that_version() {
        with_(tempfile.TemporaryDirectory()) { d -> patch(releasenotes, "FOLDER", Path(d)) {
            assertRaises<FileNotFoundError> {
                releasenotes.forGithub("1.0.0")
            }
            (Path(d) / "1.0.0.md").writeText("<!-- wax-player 1.0.0 2026-01-01 -->\n### A\n")
            assertRaises<FileNotFoundError> {
                releasenotes.forGithub("1.1.0")
            }
            assertNotIn("<details>", releasenotes.forGithub("1.0.0"), "nothing before it")
            (Path(d) / "2.0.0.md").writeText("<!-- wax-player 2.0.0 2026-01-02 -->\n### Later\n")
            assertNotIn("Later", releasenotes.forGithub("1.0.0"), "nor what came after")
        } }
    }
}


class NotesTest : TestCase() {
    @Test fun test_the_parts() {
        val (r) = releasenotes.parse(NOTES)
        assertEqual(listOf(r["version"], r["name"], r["date"], r["soon"]), listOf("26.2.0", "app-2026.2", "2026-12-20", "More."))
        assertEqual(r["items"].map { i -> i["title"] }, listOf("Drive, faster", "For everyone"))
        assertEqual(r["items"][0], dictOf("title" to "Drive, faster", "text" to "Backups go up in one go.", "show" to "Google Drive backups", "for" to "drive"))
        assertEqual(r["also"].map { a -> a["text"] }, listOf("One thing, on two lines.", "Two discs."))
    }

    @Test fun test_any_text_is_read_without_harm() {
        for (text in listOf("", "## What's Changed\n* x", "<!-- wax-player 1.2.3 -->\n### A\nb", "<!-- wax-player 1.2.3 2026-01-01 -->", "### A\nb", "<script>\n".repeat(9))) {
            assertEqual(releasenotes.parse(text as String), listOf<Any?>(), text)
        }
        val (r) = releasenotes.parse("<!-- wax-player 1.2.3 2026-01-01 -->\n### " + "t".repeat(900) + "\n" + "x".repeat(9000) + "\n### B\n".repeat(50) as String)
        assertEqual(Triple(len(r["items"]), len(r["items"][0]["title"]), len(r["items"][0]["text"])), Triple(20, 80, 400))
    }

    @Test fun test_what_is_not_used_here_moves_to_also() {
        val (r) = releasenotes.parse(NOTES)
        val uses: Map<String, () -> Boolean> = releasenotes.USED.keys.associateWith { { true } }
        patch(releasenotes, "USED", uses.toMutableMap()) { _ ->
            assertEqual(releasenotes.tailored(r as Dict), r)
        }
        patch(releasenotes, "USED", (uses + ("drive" to { false })).toMutableMap()) { _ ->
            val t = releasenotes.tailored(r as Dict)
            assertEqual(t["items"].map { i -> i["title"] }, listOf("For everyone"))
            assertEqual(items(t["also"]).last()["text"], "Drive, faster. Backups go up in one go.")
            val alone = releasenotes.tailored(dictOf(*r.pairs, "items" to r["items"].cut(0, 1)))
            assertEqual(len(alone["items"]), 1, "never empty")
        }
        patch(releasenotes, "USED", mutableMapOf<String, () -> Boolean>()) { _ ->  // a word this version does not know yet
            assertEqual(releasenotes.tailored(r as Dict), r)
        }
    }

    @Test fun test_what_is_used_here_can_be_asked() {
        for ((name, used) in releasenotes.USED) {
            assertIn(used(), Pair(true, false), name)
        }
    }

    @Test fun test_new_ones_are_not_installed_and_only_the_newer_ones() {
        val text = NOTES + "\n<!-- wax-player 26.1.5 2026-12-19 -->\n### Old\nx\n" + "<!-- wax-player 0.0.1 2026-01-01 -->\n### Older\nx\n"
        var told: Any? = null
        patch(
            config, "VERSION", "26.1.4") { _ -> patch(
            releasenotes, "withTheCode", { releasenotes.parse(NOTES.replace("26.2.0", "26.1.4")) }) { _ ->
            told = releasenotes.public(text)["releases"]
        } }
        assertEqual(told.map { r -> Pair(r["version"], r["installed"]) }, listOf(Pair("26.2.0", false), Pair("26.1.5", false), Pair("26.1.4", true)))
    }

    /** The owner: "limit release notes in app to 2 versions, not all". */
    @Test fun test_two_are_told() {
        val told = releasenotes.public("")["releases"]
        assertEqual(told.map { r -> r["version"] }, releasenotes.withTheCode().cut(0, 2).map { r -> r["version"] })
        val text = (1 until 5).map { n -> "<!-- wax-player 99.$n.0 2099-01-01 -->\n### New\nx\n" }.joinToString("")
        assertEqual(releasenotes.public(text)["releases"].filter { r -> !truthy(r["installed"]) }.map { r -> r["version"] }, listOf("99.4.0", "99.3.0"))
    }

    @Test fun test_what_cannot_go_out() {
        assertEqual(releasenotes.problems("26.2.0", NOTES), listOf<Any?>())
        assertIn("first line", releasenotes.problems("26.3.0", NOTES)[0])
        for (change in listOf(Pair("Words.", "**Words**"), Pair("Words.", "See https://example.com"), Pair("Words.", "One — two"), Pair("Words.", "`x`"), Pair("Words.", ""),
                       Pair("Words.", "x".repeat(500)), Pair("for: drive", "for: nobody"))) {
            assertTrue(releasenotes.problems("26.2.0", NOTES.replace(change.first, change.second)), change)
        }
    }

    @Test fun test_one_line_for_each_change() {
        fun told(entry: Any?, version: String = "26.46.0"): List<String> {
            return releasenotes.problems(version, "<!-- wax-player $version 2026-12-31 -->\n\n### ${s(entry)}\n")
        }

        assertEqual(told("Episodes in playlists\n<!-- show: Podcasts -->"), listOf<Any?>())
        for (entry in listOf("Episodes in playlists\nThey play among tracks.", "x".repeat(61), "Also\n- A smaller thing", "New\n\n### Getting ready\nMore.")) {
            assertIn("one line", " ".join(told(entry)), entry)
            assertIn("one line", " ".join(told(entry, "27.1.0")), entry)
        }
        assertEqual(told("Episodes in playlists\nThey play among tracks.", "26.45.0"), listOf<Any?>(), "those that are out stay as they are")
        var r: Any? = null
        patch(releasenotes, "USED", mutableMapOf("drive" to { false })) { _ ->
            r = releasenotes.tailored(dictOf("items" to listOf(Pair("A", ""), Pair("B", "drive")).map { (t, f) -> dictOf("title" to t, "text" to "", "show" to "", "for" to f) }, "also" to mutableListOf<Any?>()))
        }
        assertEqual(Pair(r["items"].map { e -> e["title"] }, r["also"].map { e -> e["text"] }), Pair(listOf("A"), listOf("B")))
    }
}


class FilesTest : TestCase() {
    @Test fun test_every_file_can_go_out() {
        val files = releasenotes.FOLDER.glob("*.md").sorted()
        assertTrue(files)
        for (f in files) {
            assertEqual(releasenotes.problems(f.stem, f.readText() as String), listOf<Any?>(), f.name)
        }
        val newest = files.map { f -> f.stem }.sortedWith(compareByDescending(releasenotes._BY_ORDER) { v: String -> releasenotes._order(v) }).cut(0, releasenotes.MAX_RELEASES)  // those before are on GitHub
        assertEqual(releasenotes.withTheCode().map { r -> r["version"] }, newest)
    }

    @Test fun test_the_version_to_release_has_its_notes() {
        val version = json.loads((ROOT / ".claude-plugin" / "plugin.json").readText())["version"]
        assertTrue((releasenotes.FOLDER / "${s(version)}.md").isFile(), "write server/releases/${s(version)}.md (docs/release-notes.md)")
    }

    @Test fun test_show_me_leads_somewhere() {
        val js = (ROOT / "static" / "js" / "settings.js").readText()
        val settings = re.findallGroups("""^    \[(?:'([^']+)'|"([^"]+)"), '[a-z]+', '""", js, re.M).map { (a, b) -> a or { b } }.toMutableSet()
        assertGreater(len(settings), 20)
        val places = mutableSetOf("#library", "#stats", "#settings", "#now")
        for (r in releasenotes.withTheCode()) {
            for (i in r["items"]) {
                if (truthy(i["show"])) {
                    assertIn(i["show"], settings or places, r["version"])
                }
            }
        }
    }

    @Test fun test_githubs_text_tells_the_same() {
        val newest = releasenotes.withTheCode()
        val text = releasenotes.forGithub(newest[0]["version"] as String) + "\n\n## What's Changed\n### not this\n* feat: x\n\n**Full Changelog**: y\n"
        assertEqual(releasenotes.parse(text), newest.cut(0, releasenotes.EARLIER + 1))
        assertRaises<FileNotFoundError> {
            releasenotes.forGithub("99.9.9")
        }
    }

}
