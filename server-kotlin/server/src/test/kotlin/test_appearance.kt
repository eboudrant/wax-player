/** The app's theme (server/appearance.py): one for the whole app, wax-design's themes, the old per-device Blue glow carried over. */
package test_appearance

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import testing.*

val STATIC = config.STATIC_DIR


open class AppearanceTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Path
    lateinit var data: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        saved = renderers.SETTINGS_FILE
        renderers.SETTINGS_FILE = Path(tmp.name) / "settings.json"
        data = config.DATA_DIR
        config.DATA_DIR = Path(tmp.name)
    }

    override fun tearDown() {
        renderers.SETTINGS_FILE = saved
        config.DATA_DIR = data
        tmp.cleanup()
    }

    @Test fun test_default_choice_and_bad_names() {
        assertEqual(appearance.theme(), "black-hifi")
        assertEqual(appearance.setTheme("blue-glow"), "blue-glow")
        assertEqual(appearance.theme(), "blue-glow")
        for (bad in listOf("gold", "", "../tokens")) {
            assertRaises<ValueError> {
                appearance.setTheme(bad)
            }
        }
        assertEqual(appearance.theme(), "blue-glow")
    }

    @Test fun test_a_device_with_blue_meters_gives_blue_glow_to_the_app_once() {
        renderers.saveSettings("meters" to dictOf("uuid:evo" to dictOf("theme" to "blue", "power_w" to 150), "uuid:other" to dictOf("delay_ms" to 10)))
        assertEqual(appearance.theme(), "blue-glow")
        assertEqual(json.loads(renderers.SETTINGS_FILE.readText())["theme"], "blue-glow", "saved")
        appearance.setTheme("pixel")
        assertEqual(appearance.theme(), "pixel", "a choice made since wins")
    }

    @Test fun test_the_meters_look_is_kept_with_the_theme() {
        assertEqual(appearance.meters(), "dark", "a theme with two starts with the first")
        assertEqual(appearance.choose(dictOf("meters" to "light")), dictOf("theme" to "black-hifi", "meters" to "light", "cover_colors" to "slight"))
        assertEqual(
            appearance.choose(dictOf("theme" to "graphite")), dictOf("theme" to "graphite", "meters" to "light", "cover_colors" to "slight"), "kept when the theme changes",
        )
        for (bad in listOf(dictOf("meters" to "grey"), dictOf("theme" to "graphite", "meters" to "grey"), dictOf("theme" to "gold", "meters" to "dark"), dictOf())) {
            assertRaises<ValueError> {
                appearance.choose(bad as Dict)
            }
        }
        assertEqual(Pair(appearance.theme(), appearance.meters()), Pair("graphite", "light"), "nothing saved when one of them is wrong")
        assertEqual(json.loads(renderers.SETTINGS_FILE.readText())["meter_look"], "light", "in settings.json, so backups keep it")
    }

    @Test fun test_how_much_of_the_covers_colour() {
        assertEqual(appearance.coverColors(), "slight", "a hint of it at first")
        assertEqual(appearance.choose(dictOf("cover_colors" to "off")), dictOf("theme" to "black-hifi", "meters" to "dark", "cover_colors" to "off"))
        for (bad in listOf(dictOf("cover_colors" to "lots"), dictOf("theme" to "graphite", "cover_colors" to ""))) {
            assertRaises<ValueError> {
                appearance.choose(bad)
            }
        }
        assertEqual(Pair(appearance.theme(), appearance.coverColors()), Pair("black-hifi", "off"), "nothing saved when one of them is wrong")
    }

    @Test fun test_each_profile_has_its_own_amount() {
        appearance.choose(dictOf("cover_colors" to "more"))
        profiles.use("someone") {
            assertEqual(appearance.coverColors(), "more", "the first profile's until one is chosen")
            appearance.choose(dictOf("cover_colors" to "off"))
            assertEqual(appearance.coverColors(), "off")
        }
        assertEqual(appearance.coverColors(), "more")
    }

    fun savedTheme(): Any? {
        return json.loads(renderers.SETTINGS_FILE.readText())["theme"]
    }

    @Test fun test_a_new_installation_begins_with_wax() {
        appearance.atStart()
        assertEqual(Pair(appearance.theme(), savedTheme()), Pair("wax", "wax"))
        (config.DATA_DIR / "user.db").touch()  // its next start
        appearance.atStart()
        assertEqual(appearance.theme(), "wax")
    }

    @Test fun test_an_update_keeps_the_theme_that_was_never_chosen() {
        for ((file, text) in listOf(Pair("user.db", ""), Pair("library.db", ""), Pair("settings.json", "{\"setup_done\": true}"))) {
            subTest(file) { with_(tempfile.TemporaryDirectory()) { tmp ->
                config.DATA_DIR = Path(tmp)
                renderers.SETTINGS_FILE = Path(tmp) / "settings.json"
                (Path(tmp) / file).writeText(text)
                assertEqual(appearance.theme(), "black-hifi", "before it is written down too")
                appearance.atStart()
                assertEqual(Pair(appearance.theme(), savedTheme()), Pair("black-hifi", "black-hifi"))
                assertEqual(renderers.loadSettings()["setup_done"], if ("setup" in text) true else null, "the rest of the settings stays")
            } }
        }
    }

    @Test fun test_settings_that_are_lost_leave_their_copy_alone() {
        val copy = config.DATA_DIR / "settings.json.bak"
        copy.writeText("{\"theme\": \"graphite\", \"setup_done\": true}")
        appearance.atStart()
        assertEqual(Pair(copy.readText(), renderers.SETTINGS_FILE.exists()), Pair("{\"theme\": \"graphite\", \"setup_done\": true}", false))
        assertEqual(appearance.theme(), "black-hifi")
    }

    /** After them, every folder looks like one with data in it. */
    @Test fun test_the_server_asks_before_it_makes_the_databases() {
        val main = Path(__test__).parent.parent / "server" / "start.py"
        val said = main.readText()
        assertLess(said.indexOf("backup.at_start()"), said.indexOf("appearance.at_start()"), "after a restore")
        assertLess(said.indexOf("appearance.at_start()"), said.indexOf("    _open(own)"))
    }

    @Test fun test_an_update_leaves_a_choice_alone() {
        renderers.saveSettings("theme" to "graphite", "theme_profiles" to dictOf("someone" to "pixel"))
        val before = renderers.SETTINGS_FILE.readText()
        appearance.atStart()
        assertEqual(renderers.SETTINGS_FILE.readText(), before)
        profiles.use("someone") {
            assertEqual(appearance.theme(), "pixel")
        }
    }

    @Test fun test_an_update_from_blue_meters_keeps_blue_glow() {
        renderers.saveSettings("meters" to dictOf("uuid:evo" to dictOf("theme" to "blue")))
        appearance.atStart()
        assertEqual(savedTheme(), "blue-glow")
    }

    @Test fun test_a_disk_that_takes_nothing_stops_no_start() {
        patch(renderers, "saveSettings", sideEffect = OSError("read-only")) { patch(builtins, "print") {
            appearance.atStart()
        } }
        assertEqual(appearance.theme(), "black-hifi")
    }

    @Test fun test_wax_starts_without_the_covers_colour() {
        assertEqual(appearance.choose(dictOf("theme" to "wax"))["cover_colors"], "off")
        profiles.use("someone") {
            assertEqual(appearance.choose(dictOf("theme" to "graphite"))["cover_colors"], "slight", "the other themes as before")
        }
        assertEqual(appearance.choose(dictOf("cover_colors" to "more"))["cover_colors"], "more", "a level that was chosen stays")
        assertEqual(appearance.choose(dictOf("theme" to "wax"))["cover_colors"], "more")
    }

    @Test fun test_warm_meters_leave_the_default() {
        renderers.saveSettings("meters" to dictOf("uuid:evo" to dictOf("theme" to "warm")))
        assertEqual(appearance.theme(), "black-hifi")
    }

    @Test fun test_themes_gone_or_renamed_lead_to_their_heir() {
        for ((old, new) in listOf(Pair("warm", "black-hifi"), Pair("ember", "black-hifi"), Pair("silver-face", "silver-hifi"), Pair("black-face", "black-hifi"))) {
            renderers.saveSettings("theme" to old)
            assertEqual(appearance.theme(), new, old)
            assertEqual(json.loads(renderers.SETTINGS_FILE.readText())["theme"], new, "saved once")
        }
    }
}


/** The themes the server accepts, the names theme.js shows and the files index.html loads are the same list. */
class ThemeFilesTest : TestCase() {
    @Test fun test_the_lists_agree() {
        val files = appearance.themes()
        assertIn("blue-glow", files)
        assertNotIn("ember", files)
        assertNotIn("warm", files)
        for (name in listOf("silver-hifi", "black-hifi", "graphite", "pixel")) {
            assertIn(name, files)
        }
        val listed = re.findall("""\{ id: '([\w-]+)', name: '[^']+' \}""", (STATIC / "wax-design" / "theme.js").readText())
        assertEqual(listed.sorted(), files.sorted())
        val html = (STATIC / "index.html").readText()
        for (name in files) {
            assertIn("href=\"/static/wax-design/themes/$name.css\"", html)
        }
        for (page in (STATIC / "lab").glob("*.html").sorted()) {  // the showcase shows every theme
            for (name in files) {
                assertIn("href=\"../wax-design/themes/$name.css\"", page.readText(), page.name)
            }
        }
    }

    @Test fun test_a_theme_sets_roles_only_under_its_name() {
        val roles = re.findall("""(--wx-[\w-]+):\s*var\(--wx-[\w-]+\)""", (STATIC / "wax-design" / "tokens.css").readText()).toMutableSet()
        for (f in (STATIC / "wax-design" / "themes").glob("*.css").sorted()) {
            val text = f.readText()
            assertIn("[data-theme=\"${f.stem}\"]", text)
            val setHere = re.findall("""(--wx-[\w-]+)\s*:""", text).toMutableSet()
            val tokens = (STATIC / "wax-design" / "tokens.css").readText()
            val fonts = re.findall("""(--wx-font-[\w-]+)\s*:""", tokens).toMutableSet()
            var shape = re.findall("""(--wx-(?:radius|elevation)[\w-]*)\s*:""", tokens).toMutableSet()
            shape = shape or mutableSetOf("--wx-theme-scale", "--wx-particle-shape")  // corners, shadows, a wide font's scale, particles
            assertTrue((roles or fonts or shape or mutableSetOf("--wx-color-scheme")).containsAll(setHere), /* <= of sets */ "${f.name}: a theme sets the roles, fonts and shapes of tokens.css")
        }
    }
}


/** A look that is none of the choices is not kept. */
@RunWith(OwnTests::class)
class RefusedChoiceTest : AppearanceTest() {
    @Test fun test_meters_and_cover_colours_that_are_none_of_the_choices() {
        for ((setIt, read) in listOf<Pair<(String) -> Any?, () -> Any?>>(Pair(appearance::setMeters, appearance::meters), Pair(appearance::setCoverColors, appearance::coverColors))) {
            val before = read()
            assertRaisesRegex<ValueError>("must be one of") {
                setIt("plaid")
            }
            assertEqual(read(), before)
        }
        assertFalse(renderers.SETTINGS_FILE.exists())
    }

    @Test fun test_old_meters_of_another_kind_give_no_theme() {
        renderers.saveSettings("meters" to dictOf("uuid:a" to dictOf("theme" to "dark"), "uuid:b" to "blue"))
        assertEqual(appearance.theme(), appearance.DEFAULT)
        renderers.saveSettings("meters" to listOf("blue"))
        assertEqual(appearance.theme(), appearance.DEFAULT)
    }
}
