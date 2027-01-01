"""Every file of ours that a page asks for exists: scripts, styles, icons, the manifest. A missing style is a page without its look, and
nothing else says so."""

import contextlib
import io
import re
import tempfile
import threading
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


class TestVersions(unittest.TestCase):
    """The address of a file says what is in it (server/pagefiles.py)."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.static = Path(tmp.name)
        (self.static / "a.js").write_text("one")
        (self.static / "index.html").write_text('<script src="/static/a.js"></script><script src="/static/gone.js"></script>')
        for p in (mock.patch.object(config, "STATIC_DIR", self.static), mock.patch.dict(pagefiles._made, clear=True)):
            p.start()
            self.addCleanup(p.stop)

    def test_a_changed_file_has_another_address_and_a_missing_one_none(self):
        one = pagefiles.page()
        self.assertEqual(one, f'<script src="/static/a.js?v={pagefiles.content(b"one")}"></script><script src="/static/gone.js"></script>')
        (self.static / "a.js").write_text("two, and longer")
        self.assertIn(f"v={pagefiles.content(b'two, and longer')}", pagefiles.page())

    def test_a_file_that_did_not_change_is_not_read_again(self):
        first = pagefiles.version(self.static / "a.js")
        with mock.patch.object(Path, "read_bytes", side_effect=AssertionError("read again")):
            self.assertEqual(pagefiles.version(self.static / "a.js"), first)

    def test_a_release_makes_the_page_once_and_at_its_start(self):
        with mock.patch.object(config, "VERSION", "1.2.3"):
            pagefiles.start()
            for t in threading.enumerate():
                if t.name == "page-files":
                    t.join(5)
            self.assertIn(self.static, pagefiles._made)
            (self.static / "a.js").write_text("changed afterwards")
            self.assertIn(f"v={pagefiles.content(b'one')}", pagefiles.page())

    def test_a_checkout_makes_nothing_ahead(self):
        with mock.patch.object(config, "VERSION", "dev"), mock.patch.object(threading, "Thread") as thread:
            pagefiles.start()
        thread.assert_not_called()

    def test_a_page_that_cannot_be_read_at_the_start_is_said(self):
        (self.static / "index.html").unlink()
        out = io.StringIO()
        with mock.patch.object(config, "VERSION", "1.2.3"), contextlib.redirect_stdout(out):
            pagefiles._ahead()
        self.assertIn("the page could not be read", out.getvalue())
        self.assertEqual(pagefiles._made, {})


if __name__ == "__main__":
    unittest.main()
