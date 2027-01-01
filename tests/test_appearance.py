"""The app's theme (server/appearance.py): one for the whole app, wax-design's themes, the old per-device Blue glow carried over."""

import json
import re
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import appearance, config, profiles, renderers

STATIC = config.STATIC_DIR


class AppearanceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved = renderers.SETTINGS_FILE
        renderers.SETTINGS_FILE = Path(self.tmp.name) / "settings.json"
        self.data = config.DATA_DIR
        config.DATA_DIR = Path(self.tmp.name)

    def tearDown(self):
        renderers.SETTINGS_FILE = self.saved
        config.DATA_DIR = self.data
        self.tmp.cleanup()

    def test_default_choice_and_bad_names(self):
        self.assertEqual(appearance.theme(), "black-hifi")
        self.assertEqual(appearance.set_theme("blue-glow"), "blue-glow")
        self.assertEqual(appearance.theme(), "blue-glow")
        for bad in ("gold", "", "../tokens"):
            with self.assertRaises(ValueError):
                appearance.set_theme(bad)
        self.assertEqual(appearance.theme(), "blue-glow")

    def test_a_device_with_blue_meters_gives_blue_glow_to_the_app_once(self):
        renderers.save_settings(meters={"uuid:evo": {"theme": "blue", "power_w": 150}, "uuid:other": {"delay_ms": 10}})
        self.assertEqual(appearance.theme(), "blue-glow")
        self.assertEqual(json.loads(renderers.SETTINGS_FILE.read_text())["theme"], "blue-glow", "saved")
        appearance.set_theme("pixel")
        self.assertEqual(appearance.theme(), "pixel", "a choice made since wins")

    def test_the_meters_look_is_kept_with_the_theme(self):
        self.assertEqual(appearance.meters(), "dark", "a theme with two starts with the first")
        self.assertEqual(appearance.choose({"meters": "light"}), {"theme": "black-hifi", "meters": "light", "cover_colors": "slight"})
        self.assertEqual(
            appearance.choose({"theme": "graphite"}), {"theme": "graphite", "meters": "light", "cover_colors": "slight"}, "kept when the theme changes"
        )
        for bad in ({"meters": "grey"}, {"theme": "graphite", "meters": "grey"}, {"theme": "gold", "meters": "dark"}, {}):
            with self.assertRaises(ValueError):
                appearance.choose(bad)
        self.assertEqual((appearance.theme(), appearance.meters()), ("graphite", "light"), "nothing saved when one of them is wrong")
        self.assertEqual(json.loads(renderers.SETTINGS_FILE.read_text())["meter_look"], "light", "in settings.json, so backups keep it")

    def test_how_much_of_the_covers_colour(self):
        self.assertEqual(appearance.cover_colors(), "slight", "a hint of it at first")
        self.assertEqual(appearance.choose({"cover_colors": "off"}), {"theme": "black-hifi", "meters": "dark", "cover_colors": "off"})
        for bad in ({"cover_colors": "lots"}, {"theme": "graphite", "cover_colors": ""}):
            with self.assertRaises(ValueError):
                appearance.choose(bad)
        self.assertEqual((appearance.theme(), appearance.cover_colors()), ("black-hifi", "off"), "nothing saved when one of them is wrong")

    def test_each_profile_has_its_own_amount(self):
        appearance.choose({"cover_colors": "more"})
        with profiles.use("someone"):
            self.assertEqual(appearance.cover_colors(), "more", "the first profile's until one is chosen")
            appearance.choose({"cover_colors": "off"})
            self.assertEqual(appearance.cover_colors(), "off")
        self.assertEqual(appearance.cover_colors(), "more")

    def saved_theme(self):
        return json.loads(renderers.SETTINGS_FILE.read_text())["theme"]

    def test_a_new_installation_begins_with_wax(self):
        appearance.at_start()
        self.assertEqual((appearance.theme(), self.saved_theme()), ("wax", "wax"))
        (config.DATA_DIR / "user.db").touch()  # its next start
        appearance.at_start()
        self.assertEqual(appearance.theme(), "wax")

    def test_an_update_keeps_the_theme_that_was_never_chosen(self):
        for file, text in (("user.db", ""), ("library.db", ""), ("settings.json", '{"setup_done": true}')):
            with self.subTest(file), tempfile.TemporaryDirectory() as tmp:
                config.DATA_DIR = Path(tmp)
                renderers.SETTINGS_FILE = Path(tmp) / "settings.json"
                (Path(tmp) / file).write_text(text)
                self.assertEqual(appearance.theme(), "black-hifi", "before it is written down too")
                appearance.at_start()
                self.assertEqual((appearance.theme(), self.saved_theme()), ("black-hifi", "black-hifi"))
                self.assertEqual(renderers.load_settings().get("setup_done"), True if "setup" in text else None, "the rest of the settings stays")

    def test_settings_that_are_lost_leave_their_copy_alone(self):
        copy = config.DATA_DIR / "settings.json.bak"
        copy.write_text('{"theme": "graphite", "setup_done": true}')
        appearance.at_start()
        self.assertEqual((copy.read_text(), renderers.SETTINGS_FILE.exists()), ('{"theme": "graphite", "setup_done": true}', False))
        self.assertEqual(appearance.theme(), "black-hifi")

    def test_the_server_asks_before_it_makes_the_databases(self):
        """After them, every folder looks like one with data in it."""
        main = Path(__file__).parent.parent / "server" / "start.py"
        said = main.read_text()
        self.assertLess(said.index("backup.at_start()"), said.index("appearance.at_start()"), "after a restore")
        self.assertLess(said.index("appearance.at_start()"), said.index("    _open(own)"))

    def test_an_update_leaves_a_choice_alone(self):
        renderers.save_settings(theme="graphite", theme_profiles={"someone": "pixel"})
        before = renderers.SETTINGS_FILE.read_text()
        appearance.at_start()
        self.assertEqual(renderers.SETTINGS_FILE.read_text(), before)
        with profiles.use("someone"):
            self.assertEqual(appearance.theme(), "pixel")

    def test_an_update_from_blue_meters_keeps_blue_glow(self):
        renderers.save_settings(meters={"uuid:evo": {"theme": "blue"}})
        appearance.at_start()
        self.assertEqual(self.saved_theme(), "blue-glow")

    def test_a_disk_that_takes_nothing_stops_no_start(self):
        with mock.patch.object(renderers, "save_settings", side_effect=OSError("read-only")), mock.patch("builtins.print"):
            appearance.at_start()
        self.assertEqual(appearance.theme(), "black-hifi")

    def test_wax_starts_without_the_covers_colour(self):
        self.assertEqual(appearance.choose({"theme": "wax"})["cover_colors"], "off")
        with profiles.use("someone"):
            self.assertEqual(appearance.choose({"theme": "graphite"})["cover_colors"], "slight", "the other themes as before")
        self.assertEqual(appearance.choose({"cover_colors": "more"})["cover_colors"], "more", "a level that was chosen stays")
        self.assertEqual(appearance.choose({"theme": "wax"})["cover_colors"], "more")

    def test_warm_meters_leave_the_default(self):
        renderers.save_settings(meters={"uuid:evo": {"theme": "warm"}})
        self.assertEqual(appearance.theme(), "black-hifi")

    def test_themes_gone_or_renamed_lead_to_their_heir(self):
        for old, new in (("warm", "black-hifi"), ("ember", "black-hifi"), ("silver-face", "silver-hifi"), ("black-face", "black-hifi")):
            renderers.save_settings(theme=old)
            self.assertEqual(appearance.theme(), new, old)
            self.assertEqual(json.loads(renderers.SETTINGS_FILE.read_text())["theme"], new, "saved once")


class ThemeFilesTest(unittest.TestCase):
    """The themes the server accepts, the names theme.js shows and the files index.html loads are the same list."""

    def test_the_lists_agree(self):
        files = appearance.themes()
        self.assertIn("blue-glow", files)
        self.assertNotIn("ember", files)
        self.assertNotIn("warm", files)
        for name in ("silver-hifi", "black-hifi", "graphite", "pixel"):
            self.assertIn(name, files)
        listed = re.findall(r"\{ id: '([\w-]+)', name: '[^']+' \}", (STATIC / "wax-design" / "theme.js").read_text())
        self.assertEqual(sorted(listed), sorted(files))
        html = (STATIC / "index.html").read_text()
        for name in files:
            self.assertIn(f'href="/static/wax-design/themes/{name}.css"', html)
        for page in sorted((STATIC / "lab").glob("*.html")):  # the showcase shows every theme
            for name in files:
                self.assertIn(f'href="../wax-design/themes/{name}.css"', page.read_text(), page.name)

    def test_a_theme_sets_roles_only_under_its_name(self):
        roles = set(re.findall(r"(--wx-[\w-]+):\s*var\(--wx-[\w-]+\)", (STATIC / "wax-design" / "tokens.css").read_text()))
        for f in sorted((STATIC / "wax-design" / "themes").glob("*.css")):
            text = f.read_text()
            self.assertIn(f'[data-theme="{f.stem}"]', text)
            set_here = set(re.findall(r"(--wx-[\w-]+)\s*:", text))
            tokens = (STATIC / "wax-design" / "tokens.css").read_text()
            fonts = set(re.findall(r"(--wx-font-[\w-]+)\s*:", tokens))
            shape = set(re.findall(r"(--wx-(?:radius|elevation)[\w-]*)\s*:", tokens))
            shape |= {"--wx-theme-scale", "--wx-particle-shape"}  # corners, shadows, a wide font's scale, particles
            self.assertLessEqual(set_here, roles | fonts | shape | {"--wx-color-scheme"}, f"{f.name}: a theme sets the roles, fonts and shapes of tokens.css")


class RefusedChoiceTest(AppearanceTest):
    """A look that is none of the choices is not kept."""

    def test_meters_and_cover_colours_that_are_none_of_the_choices(self):
        for set_it, read in ((appearance.set_meters, appearance.meters), (appearance.set_cover_colors, appearance.cover_colors)):
            before = read()
            with self.assertRaisesRegex(ValueError, "must be one of"):
                set_it("plaid")
            self.assertEqual(read(), before)
        self.assertFalse(renderers.SETTINGS_FILE.exists())

    def test_old_meters_of_another_kind_give_no_theme(self):
        renderers.save_settings(meters={"uuid:a": {"theme": "dark"}, "uuid:b": "blue"})
        self.assertEqual(appearance.theme(), appearance.DEFAULT)
        renderers.save_settings(meters=["blue"])
        self.assertEqual(appearance.theme(), appearance.DEFAULT)


for name in [n for n in vars(AppearanceTest) if n.startswith("test_")]:
    setattr(RefusedChoiceTest, name, None)


if __name__ == "__main__":
    unittest.main()
