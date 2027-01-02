/** The guide for listening from outside (docs/listen-from-outside.md) uses the words and numbers of the app. */
package test_outside_guide

import base.*
import org.junit.Test
import server.*
import testing.*

val ROOT = Path(__test__).resolve().parent.parent
val GUIDE = (ROOT / "docs" / "listen-from-outside.md").readText()


class OutsideGuideTest : TestCase() {
    @Test fun test_every_way_leads_to_the_port_for_outside() {
        assertEqual(config.OUTSIDE_PORT, 8782)
        val targets = re.findall("""(?:reverse_proxy|proxy_pass|Service\s+URL|service:)\s+`?(?:http://)?([\d.]+:\d+)""", GUIDE)
        assertEqual(targets, listOf("192.168.1.20:8782") * 4)
        assertRegex(GUIDE, """\| Port \| 443 \| \*\*8782\*\* \|""")
    }

    @Test fun test_the_words_are_those_on_the_screen() {
        val page = (ROOT / "static" / "js" / "outside.js").readText()
        for (word in listOf(
            "Open to the outside",
            "Add yourself",
            "Add a person",
            "Remove",
            "The address for outside",
            "Could not be opened",
            "Signed in now",
            "Address and Google",
            "It closed by itself",
            "An update left it closed",
        )) {
            assertIn(word, page)
            assertIn(word, GUIDE)
        }
        val titles = door.PAGES.associate { (why, p) -> why to p[0] }.toMutableMap()
        for (why in listOf("", "not_listed", "not_verified", "not_ready", "trouble", "busy")) {
            assertIn("*${s(titles[why])}*", GUIDE)
        }
        val handler = (ROOT / "server" / "handler.py").readText()
        for (said in listOf("from outside, open Wax Player by the address made for that", "Wax Player does not know this address")) {
            assertIn(said, handler)
            assertIn("*$said*", GUIDE)
        }
    }

    @Test fun test_what_it_promises() {
        assertIn("used it for ${signin.DAYS} days", GUIDE)
        assertIn("https://music.example.com/auth/callback", GUIDE)
        for (name in listOf("google-signin.json", "signed-in.json", "admin.json")) {
            assertIn("`$name`", GUIDE)
        }
    }

    /** The page and the README lead there; the README and the guide say how far it was tried. The guides for an installation speak of home only. */
    @Test fun test_who_opens_it_finds_the_guide() {
        assertIn("**New, and tried in one way so far:**", GUIDE)
        assertIn("id=\"outside-guide\"", (ROOT / "static" / "index.html").readText())
        assertIn("/blob/main/docs/listen-from-outside.md", (ROOT / "static" / "index.html").readText())
        assertIn("tried in one way so far: [read the guide first](docs/listen-from-outside.md)", (ROOT / "README.md").readText())
        for (path in listOf("docs/install-synology.md", "skills/install-wax-player/SKILL.md", "skills/install-on-synology/SKILL.md", "docker-compose.synology.yml")) {
            val text = (ROOT / path).readText()
            assertNotIn("listen-from-outside", text, path)
            assertNotIn("OUTSIDE", text, path)
        }
        assertNotIn("OUTSIDE=1", GUIDE, "the switch opens it")
    }
}
