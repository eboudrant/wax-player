"""Release notes people read (server/releasenotes.py): the files of server/releases/, what GitHub's text tells, what is used here."""

import json
import re
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, releasenotes
from tools import make_release

ROOT = Path(__file__).resolve().parent.parent

NOTES = """<!-- wax-player 26.2.0 2026-12-20 -->

### Drive, faster
Backups go up
in one go.
<!-- show: Google Drive backups -->
<!-- for: drive -->

### For everyone
Words.

### Also
- One thing,
  on two lines.
- Two discs. <!-- for: discogs -->

### Getting ready
More.
"""


class DecisionsTest(unittest.TestCase):
    def test_a_browser_is_no_device_of_the_house(self):
        def devices(*udns):
            found = [mock.Mock(udn=u) for u in udns]
            with mock.patch.object(releasenotes.renderers, "all_devices", return_value=found):
                return releasenotes.USED["devices"](), releasenotes.USED["streamer"]()

        self.assertEqual(devices("browser:1"), (False, False))
        self.assertEqual(devices("browser:1", "uuid:a"), (False, True))
        self.assertEqual(devices("uuid:a", "uuid:b"), (True, True))

    def test_a_version_from_a_checkout_is_told_everything_newer_than_its_notes(self):
        ours = releasenotes.parse("<!-- wax-player 2.0.0 2026-01-01 -->\n### Ours\n")
        text = "".join(f"<!-- wax-player {v} 2026-01-01 -->\n### A\n" for v in ("2.0.0", "1.0.0"))
        for version, told in (("dev", ["1.0.0"]), ("0.5.0", ["1.0.0"]), ("1.0.0", [])):
            with mock.patch.object(config, "VERSION", version), mock.patch.object(releasenotes, "with_the_code", return_value=ours):
                self.assertEqual([r["version"] for r in releasenotes.public(text)["releases"] if not r["installed"]], told, version)

    def test_what_keeps_notes_from_going_out(self):
        def problems(body, version="1.0.0"):
            return releasenotes.problems(version, f"<!-- wax-player 1.0.0 2026-01-01 -->\n{body}")

        self.assertEqual(problems("### A title\nWords."), [])
        self.assertIn("the first line", problems("### A\nb", "1.0.1")[0])
        self.assertIn("the first line", problems("no entry")[0])
        self.assertIn("too long", " ".join(problems("### " + "t" * releasenotes.MAX_TITLE + "\nWords.")))
        self.assertIn("too long", " ".join(problems("### T\n" + "x" * releasenotes.MAX_TEXT)))

    def test_the_page_on_github_needs_the_notes_of_that_version(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(releasenotes, "FOLDER", Path(d)):
            with self.assertRaises(FileNotFoundError):
                releasenotes.for_github("1.0.0")
            (Path(d) / "1.0.0.md").write_text("<!-- wax-player 1.0.0 2026-01-01 -->\n### A\n")
            with self.assertRaises(FileNotFoundError):
                releasenotes.for_github("1.1.0")
            self.assertNotIn("<details>", releasenotes.for_github("1.0.0"), "nothing before it")
            (Path(d) / "2.0.0.md").write_text("<!-- wax-player 2.0.0 2026-01-02 -->\n### Later\n")
            self.assertNotIn("Later", releasenotes.for_github("1.0.0"), "nor what came after")


class NotesTest(unittest.TestCase):
    def test_the_parts(self):
        (r,) = releasenotes.parse(NOTES)
        self.assertEqual((r["version"], r["name"], r["date"], r["soon"]), ("26.2.0", "app-2026.2", "2026-12-20", "More."))
        self.assertEqual([i["title"] for i in r["items"]], ["Drive, faster", "For everyone"])
        self.assertEqual(r["items"][0], {"title": "Drive, faster", "text": "Backups go up in one go.", "show": "Google Drive backups", "for": "drive"})
        self.assertEqual([a["text"] for a in r["also"]], ["One thing, on two lines.", "Two discs."])

    def test_any_text_is_read_without_harm(self):
        for text in ("", "## What's Changed\n* x", "<!-- wax-player 1.2.3 -->\n### A\nb", "<!-- wax-player 1.2.3 2026-01-01 -->", "### A\nb", "<script>\n" * 9):
            self.assertEqual(releasenotes.parse(text), [], text)
        (r,) = releasenotes.parse("<!-- wax-player 1.2.3 2026-01-01 -->\n### " + "t" * 900 + "\n" + "x" * 9000 + "\n### B\n" * 50)
        self.assertEqual((len(r["items"]), len(r["items"][0]["title"]), len(r["items"][0]["text"])), (20, 80, 400))

    def test_what_is_not_used_here_moves_to_also(self):
        (r,) = releasenotes.parse(NOTES)
        uses = dict.fromkeys(releasenotes.USED, lambda: True)
        with mock.patch.object(releasenotes, "USED", uses):
            self.assertEqual(releasenotes.tailored(r), r)
        with mock.patch.object(releasenotes, "USED", {**uses, "drive": lambda: False}):
            t = releasenotes.tailored(r)
            self.assertEqual([i["title"] for i in t["items"]], ["For everyone"])
            self.assertEqual(t["also"][-1]["text"], "Drive, faster. Backups go up in one go.")
            alone = releasenotes.tailored({**r, "items": r["items"][:1]})
            self.assertEqual(len(alone["items"]), 1, "never empty")
        with mock.patch.object(releasenotes, "USED", {}):  # a word this version does not know yet
            self.assertEqual(releasenotes.tailored(r), r)

    def test_what_is_used_here_can_be_asked(self):
        for name, used in releasenotes.USED.items():
            self.assertIn(used(), (True, False), name)

    def test_new_ones_are_not_installed_and_only_the_newer_ones(self):
        text = NOTES + "\n<!-- wax-player 26.1.5 2026-12-19 -->\n### Old\nx\n" + "<!-- wax-player 0.0.1 2026-01-01 -->\n### Older\nx\n"
        with (
            mock.patch.object(config, "VERSION", "26.1.4"),
            mock.patch.object(releasenotes, "with_the_code", lambda: releasenotes.parse(NOTES.replace("26.2.0", "26.1.4"))),
        ):
            told = releasenotes.public(text)["releases"]
        self.assertEqual([(r["version"], r["installed"]) for r in told], [("26.2.0", False), ("26.1.5", False), ("26.1.4", True)])

    def test_two_are_told(self):
        """The owner: "limit release notes in app to 2 versions, not all"."""
        told = releasenotes.public("")["releases"]
        self.assertEqual([r["version"] for r in told], [r["version"] for r in releasenotes.with_the_code()[:2]])
        text = "".join(f"<!-- wax-player 99.{n}.0 2099-01-01 -->\n### New\nx\n" for n in range(1, 5))
        self.assertEqual([r["version"] for r in releasenotes.public(text)["releases"] if not r["installed"]], ["99.4.0", "99.3.0"])

    def test_what_cannot_go_out(self):
        self.assertEqual(releasenotes.problems("26.2.0", NOTES), [])
        self.assertIn("first line", releasenotes.problems("26.3.0", NOTES)[0])
        for change in (("Words.", "**Words**"), ("Words.", "See https://example.com"), ("Words.", "One \u2014 two"), ("Words.", "`x`"), ("Words.", ""),
                       ("Words.", "x" * 500), ("for: drive", "for: nobody")):  # fmt: skip
            self.assertTrue(releasenotes.problems("26.2.0", NOTES.replace(*change)), change)

    def test_one_line_for_each_change(self):
        def told(entry, version="26.46.0"):
            return releasenotes.problems(version, f"<!-- wax-player {version} 2026-12-31 -->\n\n### {entry}\n")

        self.assertEqual(told("Episodes in playlists\n<!-- show: Podcasts -->"), [])
        for entry in ("Episodes in playlists\nThey play among tracks.", "x" * 61, "Also\n- A smaller thing", "New\n\n### Getting ready\nMore."):
            self.assertIn("one line", " ".join(told(entry)), entry)
            self.assertIn("one line", " ".join(told(entry, "27.1.0")), entry)
        self.assertEqual(told("Episodes in playlists\nThey play among tracks.", "26.45.0"), [], "those that are out stay as they are")
        with mock.patch.object(releasenotes, "USED", {"drive": lambda: False}):
            r = releasenotes.tailored({"items": [{"title": t, "text": "", "show": "", "for": f} for t, f in (("A", ""), ("B", "drive"))], "also": []})
        self.assertEqual(([e["title"] for e in r["items"]], [e["text"] for e in r["also"]]), (["A"], ["B"]))


class FilesTest(unittest.TestCase):
    def test_every_file_can_go_out(self):
        files = sorted(releasenotes.FOLDER.glob("*.md"))
        self.assertTrue(files)
        for f in files:
            self.assertEqual(releasenotes.problems(f.stem, f.read_text()), [], f.name)
        newest = sorted((f.stem for f in files), key=releasenotes._order, reverse=True)[: releasenotes.MAX_RELEASES]  # those before are on GitHub
        self.assertEqual([r["version"] for r in releasenotes.with_the_code()], newest)

    def test_the_version_to_release_has_its_notes(self):
        version = json.loads((ROOT / ".claude-plugin" / "plugin.json").read_text())["version"]
        self.assertTrue((releasenotes.FOLDER / f"{version}.md").is_file(), f"write server/releases/{version}.md (docs/release-notes.md)")

    def test_show_me_leads_somewhere(self):
        js = (ROOT / "static" / "js" / "settings.js").read_text()
        settings = {a or b for a, b in re.findall(r"""^    \[(?:'([^']+)'|"([^"]+)"), '[a-z]+', '""", js, re.M)}
        self.assertGreater(len(settings), 20)
        places = {"#library", "#stats", "#settings", "#now"}
        for r in releasenotes.with_the_code():
            for i in r["items"]:
                if i["show"]:
                    self.assertIn(i["show"], settings | places, r["version"])

    def test_githubs_text_tells_the_same(self):
        newest = releasenotes.with_the_code()
        text = releasenotes.for_github(newest[0]["version"]) + "\n\n## What's Changed\n### not this\n* feat: x\n\n**Full Changelog**: y\n"
        self.assertEqual(releasenotes.parse(text), newest[: releasenotes.EARLIER + 1])
        with self.assertRaises(FileNotFoundError):
            releasenotes.for_github("99.9.9")

    def test_no_release_without_notes(self):
        name = "server/releases/26.2.0.md"
        make_release.check_notes({name: NOTES.encode()}, "26.2.0")
        with self.assertRaisesRegex(SystemExit, "missing"):
            make_release.check_notes({}, "26.2.0")
        with self.assertRaisesRegex(SystemExit, "plain words"):
            make_release.check_notes({name: NOTES.replace("Words.", "**Words**").encode()}, "26.2.0")


if __name__ == "__main__":
    unittest.main()
