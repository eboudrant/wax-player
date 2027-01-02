/** Every file of ours that a page asks for exists: scripts, styles, icons, the manifest. A missing style is a page without its look, and
 * nothing else says so. */
package test_page_files

import base.*
import org.junit.Test
import server.*
import testing.*

val STATIC = Path(__test__).resolve().parent.parent / "static"
val REF = re.compile("""<(?:link|script|img|source)\b[^>]*?\s(?:href|src)=["']([^"']+)["']""")


fun missing(page: Path, html: String): List<String> {
    val out: MutableList<String> = mutableListOf()
    for (ref in REF.findall(re.sub("<!--.*?-->", "", html, flags = re.DOTALL))) {
        val path = ref.split("?")[0].split("#")[0]
        if (truthy(re.match("[a-z]+:|//", ref)) || path.isEmpty() || "\${" in ref) {  // another site, data:, made by a script
            continue
        }
        val file = if (
            path.startsWith("/static/")) STATIC / path.removePrefix("/static/") else if (path.startsWith("/")) STATIC.parent / path.cut(1) else page.parent / path
        if (!file.isFile()) {
            out.add(ref)
        }
    }
    return out
}


class TestPageFiles : TestCase() {
    @Test fun test_every_file_a_page_asks_for_is_there() {
        val pages = (listOf(STATIC / "index.html") + (STATIC / "lab").glob("*.html").sorted()).toMutableList()
        assertGreater(len(pages), 3)
        for (page in pages) {
            subTest("page" to page.relativeTo(STATIC).asPosix()) {
                assertGreater(len(REF.findall(page.readText())), 5, "the files it asks for are found")
                assertEqual(missing(page, page.readText()), listOf<Any?>())
            }
        }
    }

    @Test fun test_a_missing_one_is_seen() {
        val html = """<link rel="stylesheet" href="/static/wax-design/themes/gone.css"><link href="../nowhere.css" rel="stylesheet">
        <script src="/static/js/none.js"></script><script src="https://cdn.example/x.js"></script><!-- <img src="/static/old.png"> -->"""
        assertEqual(missing(STATIC / "lab" / "x.html", html), listOf("/static/wax-design/themes/gone.css", "../nowhere.css", "/static/js/none.js"))
    }
}


/** Tailwind's CSS is a ready file (tools/page_style.js); its script makes it in the browser only for whoever asks for that at the start. */
class TestStyle : TestCase() {
    @Test fun test_the_page_takes_the_file_a_checkout_too() {
        assertFalse(config.STYLE_SCRIPT)
        val page = pagefiles._make()
        assertRegex(page, """href="/static/page-style\.css\?v=[0-9a-f]{12}"""")
        assertNotIn("tailwind-", re.sub("<!--.*?-->", "", page, flags = re.DOTALL))
        assertLess(page.indexOf("/static/styles.css"), page.indexOf("/static/page-style.css"), "where the script puts its own: after the app's")
    }

    @Test fun test_the_browser_runs_our_files_only() {
        assertEqual(pagefiles.may(), dictOf("Content-Security-Policy" to "script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'"))
        assertIn("; frame-ancestors 'none'", pagefiles.may(outside = true)["Content-Security-Policy"])
    }

    @Test fun test_the_script_when_it_is_asked_for() {
        val page: String = patch(config, "STYLE_SCRIPT", true) {
            val page = pagefiles._make()
            assertEqual(pagefiles.may(), dictOf(), "it makes scripts of its own")
            assertTrue(pagefiles.may(outside = true), "at the port for outside always")
            page
        }
        assertNotIn("page-style.css", page)
        assertRegex(page, """src="/static/vendor/tailwind-[\d.]+\.js"""")
        assertRegex(page, """src="/static/wax-design/tailwind-preset\.js\?v=""")
        assertEqual(missing(STATIC / "index.html", page), listOf<Any?>())
    }
}


/** The address of a file says what is in it (server/pagefiles.py). */
class TestVersions : TestCase() {
    lateinit var static: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        static = Path(tmp.name)
        (static / "a.js").writeText("one")
        (static / "index.html").writeText("<script src=\"/static/a.js\"></script><script src=\"/static/gone.js\"></script>")
        val p = patcher(config, "STATIC_DIR", static)
        p.start()
        addCleanup { p.stop() }
        val made = LinkedHashMap(pagefiles._made)
        pagefiles._made.clear()
        addCleanup { pagefiles._made.clear(); pagefiles._made.putAll(made) }
    }

    @Test fun test_a_changed_file_has_another_address_and_a_missing_one_none() {
        val one = pagefiles.page()
        assertEqual(one, "<script src=\"/static/a.js?v=${pagefiles.content(b("one"))}\"></script><script src=\"/static/gone.js\"></script>")
        (static / "a.js").writeText("two, and longer")
        assertIn("v=${pagefiles.content(b("two, and longer"))}", pagefiles.page())
    }

    @Test fun test_a_file_that_did_not_change_is_not_read_again() {
        val first = pagefiles.version(static / "a.js")
        patch(Path::class, "readBytes", sideEffect = AssertionError("read again")) {
            assertEqual(pagefiles.version(static / "a.js"), first)
        }
    }

    @Test fun test_a_release_makes_the_page_once_and_at_its_start() {
        patch(config, "VERSION", "1.2.3") {
            pagefiles.start()
            for (t in threading.enumerate()) {
                if (t.name == "page-files") {
                    t.join(5)
                }
            }
            assertIn(static, pagefiles._made)
            (static / "a.js").writeText("changed afterwards")
            assertIn("v=${pagefiles.content(b("one"))}", pagefiles.page())
        }
    }

    @Test fun test_a_checkout_makes_nothing_ahead() {
        patch(config, "VERSION", "dev") { patch(threading, "Thread") { thread ->
            pagefiles.start()
            thread.assertNotCalled()
        } }
    }

    @Test fun test_a_page_that_cannot_be_read_at_the_start_is_said() {
        (static / "index.html").unlink()
        val out = io.StringIO()
        patch(config, "VERSION", "1.2.3") { redirectStdout(out) {
            pagefiles._ahead()
        } }
        assertIn("the page could not be read", out.getvalue())
        assertEqual(pagefiles._made, dictOf())
    }
}
