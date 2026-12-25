"""Every file of ours that a page asks for exists: scripts, styles, icons, the manifest. A missing style is a page without its look, and
nothing else says so."""

import re
import unittest
from pathlib import Path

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
