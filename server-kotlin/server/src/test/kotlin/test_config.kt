/** What the server reads from the environment and data/.env: switches, ports, and what counts when both say something. */
package test_config

import base.*
import org.junit.Test
import server.*
import testing.*

/** `config` made once more, beside the one that the server has: Python executes the file again, here its class is loaded again by a loader of its own. */
class Module {
    private val loader =
        object : ClassLoader(config::class.java.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name != config::class.java.name && !name.startsWith(config::class.java.name + "$")) return super.loadClass(name, resolve)
                return findLoadedClass(name) ?: getResourceAsStream(name.replace('.', '/') + ".class")!!.use { it.readBytes() }.let { defineClass(name, it, 0, it.size) }
            }
        }
    private val made = Class.forName(config::class.java.name, true, loader).getField("INSTANCE").get(null)!!
    var environment: Map<String, String> = mapOf()
    var environmentAfter: Map<String, String> = mapOf()

    init {
        check(made.javaClass !== config::class.java)
    }

    operator fun get(name: String): Any? = getattr(made, name)

    fun forgetEnvFile() {
        made.javaClass.getMethod("forgetEnvFile").invoke(made)
    }
}


class ConfigTest : TestCase() {
    /** server/config.py read once more, as at a start, under another name. */
    fun read(envFile: String = "", vararg env: Pair<String, String>): Module {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        (Path(tmp.name) / ".env").writeText(envFile)
        patchDict(os.environ, mapOf(*env), clear = true) { patch(datafolder, "place", { Path(tmp.name) }) { _ ->
            val module = Module()
            module.environment = LinkedHashMap(os.environ)
            module.forgetEnvFile()
            module.environmentAfter = LinkedHashMap(os.environ)
            return module
        } }
    }

    @Test fun test_without_anything_said() {
        val c = read()
        assertEqual(listOf(c["MUSIC_DIR"], c["MUSIC_DIR_DISPLAY"], c["VERSION"], c["HTTP_PORT"]), listOf(Path("/music"), str(Path("/music")), "dev", 8780))
        assertEqual(Triple(c["OUTSIDE_ASKED"], c["OUTSIDE_NEVER"], c["OUTSIDE_PORT"]), Triple(false, false, 8782))
        assertEqual(listOf(c["METADATA_ONLINE"], c["BONJOUR"], c["WAVEFORM"], c["DLNA_TIME_SEEK"], c["STYLE_SCRIPT"], c["DEBUG_MEDIA"]), listOf(true, true, true, true, false, false))
        assertEqual(c["BACKUP_DIR"], c["DATA_DIR"] / "backups")
    }

    @Test fun test_the_port_for_outside_opens_only_on_a_yes_and_a_no_keeps_it_shut() {
        for ((word, asked, never) in listOf(
            Triple("1", true, false),
            Triple(" Yes ", true, false),
            Triple("on", true, false),
            Triple("0", false, true),
            Triple("maybe", false, true),
            Triple("", false, false),
        )) {
            val c = read("", "OUTSIDE" to word)
            assertEqual(Pair(c["OUTSIDE_ASKED"], c["OUTSIDE_NEVER"]), Pair(asked, never), word)
        }
    }

    @Test fun test_a_port_for_outside_that_is_no_port_is_not_believed() {
        for ((word, port) in listOf(Pair("9000", 9000), Pair("0", 8782), Pair("65536", 8782), Pair("99999999999999", 8782), Pair("-1", 8782), Pair("no", 8782), Pair(" 65535 ", 65535))) {
            assertEqual(read("", "OUTSIDE_PORT" to word)["OUTSIDE_PORT"], port, word)
        }
    }

    @Test fun test_the_switches() {
        val off = read("", "METADATA_ONLINE" to "No", "BONJOUR" to "off", "WAVEFORM" to "0", "DLNA_TIME_SEEK" to "false", "STYLE_SCRIPT" to "true", "DEBUG_MEDIA" to "1")
        assertEqual(listOf(off["METADATA_ONLINE"], off["BONJOUR"], off["WAVEFORM"], off["DLNA_TIME_SEEK"]), listOf(false, false, false, false))
        assertEqual(Pair(off["STYLE_SCRIPT"], off["DEBUG_MEDIA"]), Pair(true, true))
    }

    @Test fun test_the_file_gives_what_the_environment_does_not() {
        val c = read("# a note\n\nnot a setting\nMUSIC_DIR = \"/from/file\"\nBACKUP_DIR='/copies'\nWAX_VERSION=9\n", "WAX_VERSION" to "1.2.3")
        assertEqual(Triple(c["MUSIC_DIR"], c["BACKUP_DIR"], c["VERSION"]), Triple(Path("/from/file"), Path("/copies"), "1.2.3"))
        assertEqual(c.environment["MUSIC_DIR"], "/from/file")
        assertEqual(c.environmentAfter, dictOf("WAX_VERSION" to "1.2.3"), "a restart reads the file anew")
    }

    @Test fun test_what_is_said_counts_over_what_would_be_found() {
        var c = read("", "MUSIC_DIR" to "/music", "MUSIC_DIR_DISPLAY" to "/volume1/music", "FFPROBE" to "/a/ffprobe", "FFMPEG" to "/a/ffmpeg", "HTTP_PORT" to "9000")
        assertEqual(listOf(c["MUSIC_DIR_DISPLAY"], c["FFPROBE"], c["FFMPEG"], c["HTTP_PORT"]), listOf("/volume1/music", "/a/ffprobe", "/a/ffmpeg", 9000))
        for ((found, want) in listOf(Pair("/usr/bin/x", Pair("/usr/bin/x", "/usr/bin/x")), Pair(null, Pair("ffprobe", "ffmpeg")))) {
            patch(shutil, "which", returnValue = found) {
                c = read()
            }
            assertEqual(Pair(c["FFPROBE"], c["FFMPEG"]), want)
        }
    }

    @Test fun test_without_a_file() {
        patchDict(os.environ, clear = true) {
            config._loadEnvFile(Path("/nonexistent/.env"))
            assertEqual(LinkedHashMap(os.environ), dictOf())
        }
    }
}
