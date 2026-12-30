"""Every file of ours that a page asks for exists: scripts, styles, icons, the manifest. A missing style is a page without its look, and
nothing else says so."""

import re
import unittest
from pathlib import Path
from unittest import mock

from server import config, pagefiles

STATIC = Path(__file__).resolve().parent.parent / "static"
REF = re.compile(r"""<(?:link|script|img|source)\b[^>]*?\s(?:href|src)=["']([^"']+)["']""")


def missing(page: Path, html: str) -> list[str]:
    out = []
    for ref in REF.findall(re.sub(r"<!--.*?-->", "", html, flags=re.DOTALL)):
        path = ref.split("?")[0].split("#")[0]
        if re.match(r"[a-z]+:|//", ref) or not path or "${" in ref:  # another site, data:, made by a script
            continue
        file = (
            STATIC / path.removeprefix("/static/") if path.startswith("/static/") else STATIC.parent / path[1:] if path.startswith("/") else page.parent / path
        )
        if not file.is_file():
            out.append(ref)
    return out


class TestPageFiles(unittest.TestCase):
    def test_every_file_a_page_asks_for_is_there(self):
        pages = [STATIC / "index.html", *sorted((STATIC / "lab").glob("*.html"))]
        self.assertGreater(len(pages), 3)
        for page in pages:
            with self.subTest(page=page.relative_to(STATIC).as_posix()):
                self.assertGreater(len(REF.findall(page.read_text())), 5, "the files it asks for are found")
                self.assertEqual(missing(page, page.read_text()), [])

    def test_a_missing_one_is_seen(self):
        html = """<link rel="stylesheet" href="/static/wax-design/themes/gone.css"><link href="../nowhere.css" rel="stylesheet">
        <script src="/static/js/none.js"></script><script src="https://cdn.example/x.js"></script><!-- <img src="/static/old.png"> -->"""
        self.assertEqual(missing(STATIC / "lab" / "x.html", html), ["/static/wax-design/themes/gone.css", "../nowhere.css", "/static/js/none.js"])


class TestStyle(unittest.TestCase):
    """Tailwind's CSS is a ready file (tools/page_style.js); its script makes it in the browser only for whoever asks for that at the start."""

    def test_the_page_takes_the_file_a_checkout_too(self):
        self.assertFalse(config.STYLE_SCRIPT)
        page = pagefiles._make()
        self.assertRegex(page, r'href="/static/page-style\.css\?v=[0-9a-f]{12}"')
        self.assertNotIn("tailwind-", re.sub(r"<!--.*?-->", "", page, flags=re.DOTALL))
        self.assertLess(page.index("/static/styles.css"), page.index("/static/page-style.css"), "where the script puts its own: after the app's")

    def test_the_browser_runs_our_files_only(self):
        self.assertEqual(pagefiles.may(), {"Content-Security-Policy": "script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'"})
        self.assertIn("; frame-ancestors 'none'", pagefiles.may(outside=True)["Content-Security-Policy"])

    def test_the_script_when_it_is_asked_for(self):
        with mock.patch.object(config, "STYLE_SCRIPT", True):
            page = pagefiles._make()
            self.assertEqual(pagefiles.may(), {}, "it makes scripts of its own")
            self.assertTrue(pagefiles.may(outside=True), "at the port for outside always")
        self.assertNotIn("page-style.css", page)
        self.assertRegex(page, r'src="/static/vendor/tailwind-[\d.]+\.js"')
        self.assertRegex(page, r'src="/static/wax-design/tailwind-preset\.js\?v=')
        self.assertEqual(missing(STATIC / "index.html", page), [])
