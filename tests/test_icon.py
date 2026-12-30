"""The icon's files are all of the drawing in tools/icon/icon.svg (tools/icon_files.py)."""

import hashlib
import json
import re
import struct
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest import mock

from server import devicetest
from tools import icon_files as t

AGAIN = "run python3 tools/icon_files.py, look at the files, commit them"


class IconTest(unittest.TestCase):
    def setUp(self):
        self.drawing = t.DRAWING.read_text()

    def test_every_file_is_of_this_drawing(self):
        for name, text in t.drawn(self.drawing).items():
            self.assertEqual((t.ROOT / name).read_text(), text, f"{name}: {AGAIN}")
        made = json.loads(t.MADE.read_text())
        self.assertEqual(made["from"], t.recipe(self.drawing), AGAIN)
        self.assertEqual(made["files"], {name: hashlib.sha256((t.ROOT / name).read_bytes()).hexdigest() for name in t.PICTURES}, AGAIN)

    def test_the_pictures_are_whole_and_have_no_notes_in_them(self):
        for name, (pixels, _) in t.PICTURES.items():
            parts = t.chunks((t.ROOT / name).read_bytes())
            self.assertLessEqual({n for n, _ in parts}, {b"IHDR", b"IDAT", b"IEND"}, name)
            self.assertEqual(struct.unpack(">IIBB", parts[0][1][8:18]), (pixels, pixels, 8, 2), f"{name}: 8 bits, colours, no transparency")
        for name in t.drawn(self.drawing):
            text = (t.ROOT / name).read_text()
            self.assertIsNone(re.search(r"<!--|<metadata|<title|<script|<image|\son\w+=|url\((?!#)|href=\"(?!#)", text), name)

    def test_a_phone_may_cut_the_maskable_one_to_a_circle(self):
        self.assertLessEqual(t.MASKABLE, 0.8)
        icons = json.loads((t.ROOT / "static" / "manifest.webmanifest").read_text())["icons"]
        self.assertEqual([i["src"] for i in icons if "maskable" in i.get("purpose", "")], ["/static/icons/icon-maskable-512.png"])

    def test_a_device_that_keeps_pictures_by_their_address_shows_a_new_one(self):
        """The players' test: the page shows the icon, and asks whether the device shows it."""
        run = mock.Mock(**{"pl._base_url.return_value": "http://server", "_url.return_value": "http://server/a.flac"})
        now = devicetest.Run._meta(run, Path("a.flac"), 5.0)
        kept = hashlib.sha256((t.ROOT / "static/icons/icon-512.png").read_bytes()).hexdigest()[:12]
        self.assertIn(f"http://server/static/icons/icon-512.png?v={kept}<", now)

    def test_a_drawing_keeps_what_its_own_svg_says(self):
        """Colours and namespaces often stand on the <svg> itself; a <style> of the drawing must not paint the ground."""
        drawing = """<?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width='24' viewBox='0 0 24 24'
          fill="none" stroke="red" stroke-width="2"><title id="t">x</title><style>rect{fill:red}</style><circle id="a" cx="12" cy="12" r="9"/>
          <use xlink:href="#a"/></svg>"""
        ground, placed = ET.fromstring(t.svg(drawing, 0.5))
        self.assertIn("fill:#ffffff", ground.get("style"))
        self.assertEqual(
            [placed.get(k) for k in ("fill", "stroke", "stroke-width", "viewBox", "width", "x")], ["none", "red", "2", "0 0 24 24", "512.0", "256.0"]
        )
        self.assertEqual([e.tag.split("}")[1] for e in placed], ["style", "circle", "use"])

    def test_the_title_has_the_letters_of_its_drawing(self):
        """tools/icon/title.svg is the drawing; the pages have it in them, so that the title is there at once."""
        kept = (t.ROOT / "tools" / "icon" / "title.svg").read_text().strip().replace(' xmlns="http://www.w3.org/2000/svg"', "")
        for page in ("static/index.html", "static/lab/themes.html"):
            text = (t.ROOT / page).read_text()
            self.assertEqual(re.findall(r'<svg class="title-letters".*?</svg>', text), [kept], f"{page}: put tools/icon/title.svg in it")
            self.assertRegex(text, r'<[^>]*aria-label="Wax Player"[^>]*><svg class="title-letters"')

    def test_a_drawing_that_is_not_square_is_refused(self):
        with self.assertRaises(SystemExit):
            t.svg('<svg viewBox="0 0 10 20"></svg>', 1)


if __name__ == "__main__":
    unittest.main()
