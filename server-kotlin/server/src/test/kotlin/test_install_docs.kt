/** The compose file, the Synology guide and the install skills give the same project, for the same version. */
package test_install_docs

import base.*
import org.junit.Test
import server.*
import testing.*

val ROOT = Path(__test__).resolve().parent.parent


val GUIDE = "docs/install-synology.md"
val PLACES = Triple(GUIDE, "skills/install-wax-player/SKILL.md", "skills/install-on-synology/SKILL.md")


/** The lines of a compose file, without comments, spacing and order. */
fun settings(text: String): List<String> {
    val lines = text.splitlines().map { line -> re.sub("""\s+#.*$""", "", line).strip() }
    return lines.filter { x -> x.isNotEmpty() && !x.startsWith("#") }.sorted()
}


fun project(path: String): String {
    val found = re.findall("""```yaml\n(.*?)```""", (ROOT / path).readText(), re.S).filter { b -> "eboudrant/wax-player" in b }
    check(len(found) == 1) { "$path: ${len(found)} projects" }
    return found[0]
}


class InstallDocsTest : TestCase() {
    @Test fun test_the_same_project_everywhere() {
        val compose = settings((ROOT / "docker-compose.synology.yml").readText() as String)
        for (path in PLACES) {
            assertEqual(settings(project(path as String)), compose, path)
        }
    }

    @Test fun test_the_image_is_the_base_of_this_code() {
        val runtime = json.loads((ROOT / "launcher" / "runtime.json").readText())["runtime"]  // the short name: each fix of it too
        assertIn("image: eboudrant/wax-player:${versions.base(int(runtime))}", settings((ROOT / "docker-compose.synology.yml").readText() as String))
    }

    @Test fun test_the_music_is_read_only() {
        for (path in PLACES) {
            assertRegex(project(path as String), """- /volume1/music:/music:ro\b""", path)
        }
    }

    @Test fun test_every_skill_says_what_it_is() {
        val skills = (ROOT / "skills").glob("*/SKILL.md").sorted()
        assertEqual(len(skills), 3)
        for (s in skills) {
            val head = re.match("""---\nname: (\S+)\ndescription: (.+)\n---\n""", s.readText())
            assertIsNotNone(head, s)
            assertEqual(head.group(1), s.parent.name)
            assertLessEqual(len(head.group(2)), 1024, "the longest description an agent reads")
        }
    }
}
