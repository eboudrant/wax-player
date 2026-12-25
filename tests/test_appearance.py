"""The app's theme (server/appearance.py): one for the whole app, wax-design's themes, the old per-device Blue glow carried over."""

import json
import re
import tempfile
import unittest
from pathlib import Path

from server import appearance, config, profiles, renderers

STATIC = config.STATIC_DIR


class AppearanceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved = renderers.SETTINGS_FILE
        renderers.SETTINGS_FILE = Path(self.tmp.name) / "settings.json"

    def tearDown(self):
        renderers.SETTINGS_FILE = self.saved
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


if __name__ == "__main__":
    unittest.main()
