/** First-run setup: when the wizard shows, the first folder replacing a missing MUSIC_DIR, the online choice, the CLI. */
package test_setup

import base.*
import org.junit.Test
import server.*
import server.server as cli
import testing.*

var FFMPEG = shutil.which("ffmpeg")
val ROOT = Path(__test__).resolve().parent.parent


@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)  // as unittest runs them: each goes on from the one before
class SetupTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var music: Path
    var saved: List<Any?> = listOf()
    var env: Map<String, String> = mapOf()
    lateinit var scan: Patcher<Mock>
    lateinit var requestScan: Mock
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        music = root / "My Music"
        music.mkdir()
        saved = listOf(config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE)
        config.MUSIC_DIR = root / "missing-default"  // like /music outside Docker
        config.MUSIC_DIR_DISPLAY = str(config.MUSIC_DIR)
        config.ART_DIR = root / "art"
        config.ART_DIR.mkdir()
        renderers.SETTINGS_FILE = root / "settings.json"
        database.connect(root / "library.db", root / "user.db")
        env = LinkedHashMap(os.environ)  // mock.patch.dict(os.environ)
        os.environ.pop("METADATA_ONLINE", null)
        scan = patcher(scanner, "requestScan")
        requestScan = scan.start()
    }

    override fun tearDown() {
        scan.stop()
        os.environ.clear(); os.environ.putAll(env)
        config.MUSIC_DIR = saved[0] as Path; config.MUSIC_DIR_DISPLAY = saved[1] as String; config.ART_DIR = saved[2] as Path; config.METADATA_ONLINE = saved[3] as Boolean; renderers.SETTINGS_FILE = saved[4] as Path
        tmp.cleanup()
    }

    @Test fun test_1_new_install_needs_setup_and_the_first_folder_becomes_primary() {
        assertTrue(setup.needed())
        val root = libraries.add(str(music))
        assertEqual(root.name, "", "the first folder replaces the missing default as the primary folder")
        assertEqual(libraries.roots().map { r -> r.path }, listOf(music.resolve()))
        val other = Path(tmp.name) / "Other"
        other.mkdir()
        assertEqual(libraries.add(str(other)).name, "other", "later folders get a name")
    }

    @Test fun test_2_finish_saves_the_choice_and_ends_the_wizard() {
        config.METADATA_ONLINE = true
        val state = setup.finish(metadataOnline = false)
        assertFalse(state["needed"])
        assertFalse(config.METADATA_ONLINE)
        val saved = renderers.loadSettings()
        assertTrue(saved["setup_done"])
        assertFalse(saved["metadata_online"])
        requestScan.assertCalledOnce()
        config.METADATA_ONLINE = true
        setup.applySaved()  // next start
        assertFalse(config.METADATA_ONLINE)
    }

    @Test fun test_3_the_environment_wins_over_the_wizard() {
        os.environ["METADATA_ONLINE"] = "1"
        config.METADATA_ONLINE = true
        val state = setup.finish(metadataOnline = false)
        assertTrue(config.METADATA_ONLINE)
        assertTrue(state["metadata_online_locked"])
        assertNotIn("metadata_online", renderers.loadSettings())
    }

    @Test fun test_4_existing_library_never_sees_the_wizard_and_keeps_an_unmounted_share() {
        skipIf(FFMPEG == null, "ffmpeg needed to make test files")
        config.MUSIC_DIR = music
        val tone = mutableListOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=duration=2", "-metadata", "album=A")
        subprocess.run((tone + listOf(str(music / "01.flac"))), check = true)
        scanner.scan(music)
        assertFalse(setup.needed(), "a library with tracks is already set up")
        config.MUSIC_DIR = Path(tmp.name) / "unmounted"  // the share is not mounted right now, its tracks are kept
        val other = Path(tmp.name) / "Other"
        other.mkdir()
        assertEqual(libraries.add(str(other)).name, "other", "an unmounted share with tracks stays the primary folder")
    }
}


class CliTest : TestCase() {
    @Test fun test_options_become_environment_variables() {
                patchDict(os.environ, clear = false) {
            cli.applyArgs(cli.parseArgs(listOf("--music", "~/Music", "--data", "rel/data", "--port", "9000", "--offline")))
            assertEqual(os.environ["MUSIC_DIR"], os.path.expanduser("~/Music"))
            assertEqual(os.environ["DATA_DIR"], os.path.abspath("rel/data"))
            assertEqual(os.environ["HTTP_PORT"], "9000")
            assertEqual(os.environ["METADATA_ONLINE"], "0")
        }
    }

    @Test fun test_version() {
        val env = LinkedHashMap(os.environ).apply { put("DATA_DIR", str(Path(tempfile.gettempdir()) / "wax-cli-test")) }
        val out = subprocess.run(listOf(sys.executable, "-cp", System.getProperty("java.class.path"), "server.MainKt", "--version"),  // the program itself, as `python3 server.py`
             captureOutput = true, text = true, cwd = ROOT, env = env, check = true)
        assertTrue(out.stdout.startsWith("wax-player "))
    }
}


/** The wizard's choice about the internet, and the environment that says otherwise. */
class ChoiceTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for ((target, name, value) in listOf(Triple(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), Triple(config, "METADATA_ONLINE", true))) {
            val p = patcher(target, name, value)
            p.start()
            addCleanup { p.stop() }
        }
        val env = LinkedHashMap(os.environ)  // mock.patch.dict(os.environ)
        addCleanup { os.environ.clear(); os.environ.putAll(env) }
        os.environ.pop("METADATA_ONLINE", null)
    }

    @Test fun test_the_saved_choice_counts_unless_the_environment_says() {
        renderers.saveSettings("metadata_online" to "no")
        setup.applySaved()
        assertTrue(config.METADATA_ONLINE)
        renderers.saveSettings("metadata_online" to false)
        os.environ["METADATA_ONLINE"] = "1"
        setup.applySaved()
        assertTrue(config.METADATA_ONLINE)
        os.environ.pop("METADATA_ONLINE")
        setup.applySaved()
        assertFalse(config.METADATA_ONLINE)
    }

    @Test fun test_the_wizard_cannot_change_what_the_environment_says() {
        os.environ["METADATA_ONLINE"] = "1"
        patch(scanner, "requestScan") { patch(metadata, "requestPass") { patch(setup, "state", returnValue = dictOf()) {
            setup.finish(false)
        } } }
        assertTrue(config.METADATA_ONLINE)
        assertEqual(renderers.loadSettings(), dictOf("setup_done" to true))
    }
}
