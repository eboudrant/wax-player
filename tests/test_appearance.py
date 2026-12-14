"""The app's theme (server/appearance.py): one for the whole app, wax-design's themes, the old per-device Blue glow carried over."""

import json
import re
import tempfile
import unittest
from pathlib import Path

from server import appearance, config, renderers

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
        self.assertEqual(appearance.theme(), "warm")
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
        appearance.set_theme("warm")
        self.assertEqual(appearance.theme(), "warm", "a choice made since wins")

    def test_warm_meters_leave_the_default(self):
        renderers.save_settings(meters={"uuid:evo": {"theme": "warm"}})
        self.assertEqual(appearance.theme(), "warm")


class ThemeFilesTest(unittest.TestCase):
    """The themes the server accepts, the names theme.js shows and the files index.html loads are the same list."""

    def test_the_lists_agree(self):
        files = appearance.themes()
        self.assertIn("blue-glow", files)
        self.assertIn("ember", files)
        listed = re.findall(r"\{ id: '([\w-]+)', name: '[^']+' \}", (STATIC / "wax-design" / "theme.js").read_text())
        self.assertEqual(sorted(listed), sorted(files))
        html = (STATIC / "index.html").read_text()
        for name in files[1:]:
            self.assertIn(f'href="/static/wax-design/themes/{name}.css"', html)
        for page in sorted((STATIC / "lab").glob("*.html")):  # the showcase shows every theme
            for name in files[1:]:
                self.assertIn(f'href="../wax-design/themes/{name}.css"', page.read_text(), page.name)

    def test_a_theme_sets_roles_only_under_its_name(self):
        roles = set(re.findall(r"(--wx-[\w-]+):\s*var\(--wx-[\w-]+\)", (STATIC / "wax-design" / "tokens.css").read_text()))
        for f in sorted((STATIC / "wax-design" / "themes").glob("*.css")):
            text = f.read_text()
            self.assertIn(f'[data-theme="{f.stem}"]', text)
            set_here = set(re.findall(r"(--wx-[\w-]+)\s*:", text))
            fonts = set(re.findall(r"(--wx-font-[\w-]+)\s*:", (STATIC / "wax-design" / "tokens.css").read_text()))
            self.assertLessEqual(set_here, roles | fonts | {"--wx-color-scheme"}, f"{f.name}: a theme sets the roles and fonts of tokens.css")


if __name__ == "__main__":
    unittest.main()
