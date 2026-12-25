"""The page asks no other site for its look: Tailwind, the icons and the fonts are in static/vendor/ (tools/vendor_files.py)."""

import importlib.util
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STATIC = ROOT / "static"
VENDOR = STATIC / "vendor"
PAGES = [STATIC / "index.html", *sorted((STATIC / "lab").glob("*.html")), ROOT / "demo" / "index.html", ROOT / "demo" / "install.html"]
# what a browser fetches by itself: not a link to follow (<a href>)
FETCHED = re.compile(r"""<(?:script|img|source|iframe)\b[^>]*?\ssrc=["']((?:https?:)?//[^"']+)|<link\b[^>]*?\shref=["']((?:https?:)?//[^"']+)""")
CSS_URL = re.compile(r"""(?:url\(\s*["']?|@import\s+["'])((?:https?:)?//[^"')\s]+)""")
HOSTS = ("cdn.tailwindcss.com", "jsdelivr.net", "unpkg.com", "cdnjs.cloudflare.com", "fonts.googleapis.com", "fonts.gstatic.com")


def tool():
    spec = importlib.util.spec_from_file_location("vendor_files", ROOT / "tools" / "vendor_files.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class VendorTest(unittest.TestCase):
    def test_nothing_is_fetched_from_another_site(self):
        for f in [*PAGES, *STATIC.rglob("*.css"), *(ROOT / "demo").glob("*.css"), *(STATIC / "js").glob("*.js"), *(STATIC / "wax-design").glob("*.js")]:
            with self.subTest(file=f.relative_to(ROOT).as_posix()):
                text = f.read_text()
                self.assertEqual([m for m in FETCHED.findall(text) if f.suffix == ".html"], [])
                self.assertEqual([u for u in CSS_URL.findall(text) if "w3.org" not in u], [])
                self.assertEqual([h for h in HOSTS if h in text], [])

    def test_an_outside_address_is_seen(self):
        self.assertTrue(FETCHED.search('<script src="https://cdn.example/x.js"></script>'))
        self.assertTrue(FETCHED.search('<link rel="stylesheet" href="//cdn.example/x.css">'))
        self.assertTrue(CSS_URL.search("src: url(https://fonts.example/a.woff2)"))
        self.assertFalse(FETCHED.search('<a href="https://example.org">read</a>'))

    def test_the_pages_have_the_versions_of_the_tool(self):
        t = tool()
        self.assertTrue((VENDOR / f"tailwind-{t.TAILWIND}.js").is_file())
        self.assertTrue((VENDOR / f"bootstrap-icons-{t.BOOTSTRAP_ICONS}" / "bootstrap-icons.min.css").is_file(), "run python3 tools/vendor_files.py")
        for page in PAGES:
            names = set(re.findall(r"vendor/((?:tailwind|bootstrap-icons)-[\d.]+\d)", page.read_text()))
            self.assertLessEqual(names, {f"tailwind-{t.TAILWIND}", f"bootstrap-icons-{t.BOOTSTRAP_ICONS}"}, page.name)

    def test_every_name_says_its_version(self):
        """Browsers keep these files for a year: another version needs another name."""
        for f in VENDOR.rglob("*"):
            if f.is_file() and "LICENSE" not in f.name and "OFL" not in f.name:
                self.assertRegex(f.relative_to(VENDOR).as_posix(), r"-(v\d+|\d+\.\d+\.\d+)([-/]|\.js$)")

    def test_the_fonts_are_those_of_the_themes(self):
        t = tool()
        css = t.FONTS_CSS.read_text()
        self.assertEqual(set(re.findall(r"url\(\.\./vendor/fonts/([^)]+)\)", css)), {f.name for f in (VENDOR / "fonts").glob("*.woff2")})
        have = {(f, s, w) for f, s, w in re.findall(r"font-family: '([^']+)'; font-style: (\w+); font-weight: (\d+)", css)}
        want = set()
        for spec in t.families():
            family, _, axes = spec.replace("+", " ").partition(":")
            for v in axes.partition("@")[2].split(";") if axes else ["400"]:
                italic, _, weight = v.rpartition(",")
                want.add((family, "italic" if italic == "1" else "normal", weight))
        self.assertEqual(have, want, "run python3 tools/vendor_files.py")

    def test_their_licenses_are_there(self):
        families = {f.name.split("-")[0] for f in (VENDOR / "fonts").glob("*.woff2")}
        self.assertEqual({f.name.split("-")[0] for f in (VENDOR / "fonts").glob("*-OFL.txt")}, families)
        for f in VENDOR.glob("**/*-OFL.txt"):
            self.assertIn("SIL OPEN FONT LICENSE", f.read_text().upper())
        for f in (VENDOR / "tailwind-LICENSE.txt", *VENDOR.glob("bootstrap-icons-*/LICENSE.txt")):
            self.assertIn("MIT", f.read_text())


if __name__ == "__main__":
    unittest.main()
