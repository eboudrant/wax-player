"""manual/: the user guide of the server and the web app. What it names is there, and it is a booklet that can be made."""

import importlib.util
import re
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).parent.parent
spec = importlib.util.spec_from_file_location("manual_make", ROOT / "manual" / "make.py")
make = sys.modules["manual_make"] = importlib.util.module_from_spec(spec)
spec.loader.exec_module(make)

TEXT = (ROOT / "manual" / "guide.md").read_text(encoding="utf-8")
# in quotation marks, and no words of the web app
NOT_IN_THE_APP = set(
    "Statistics and tidy up/Away from home/May not write in its data folder/--network host/git pull/:ro/docker logs wax-player/First start/docker/"
    "Create/Next/Done/Edit/Permissions/python3 --version/sudo/data".split("/")
)


def words_of_the_app() -> str:
    static = ROOT / "static"
    files = [
        static / "index.html",
        ROOT / "server" / "settingslist.json",
        *static.glob("js/*.js"),
        *static.glob("texts/*.js"),
        *(f for f in static.glob("guest/*") if f.is_file()),
    ]  # noqa: E501
    text = "".join(f.read_text(encoding="utf-8") for f in files)
    return re.sub(r"<[^>]+>", "", text).replace("&amp;", "&").replace("\N{RIGHT SINGLE QUOTATION MARK}", "'")


class ManualTest(unittest.TestCase):
    def test_what_it_quotes_is_in_the_web_app(self):
        app = words_of_the_app()
        quoted = set(re.findall(r"\u201c([^\u201d]+)\u201d", TEXT)) - NOT_IN_THE_APP
        gone = [q for q in quoted if q.replace("\N{RIGHT SINGLE QUOTATION MARK}", "'").rstrip("\N{HORIZONTAL ELLIPSIS},") not in app]
        self.assertEqual(sorted(gone), [], "the web app says it otherwise now: correct manual/guide.md")

    def test_every_variable_is_in_the_documentation(self):
        known = set(re.findall(r"`([A-Z_]+)`", (ROOT / "docs" / "configuration.md").read_text(encoding="utf-8")))
        page = TEXT[TEXT.index("# Configuration") : TEXT.index("# Controls: library")]
        named = {one for line in re.findall(r"^- ([A-Z_, ]+) ::", page, flags=re.M) for one in line.split(", ")}
        self.assertGreater(len(named), 10)
        self.assertEqual(sorted(named - known), [])

    def test_is_a_booklet(self):
        made = make.guide("1.2.3")
        places = re.findall(r'<section class="page[^"]*" id="p(\d+)"', made)
        self.assertEqual(places, [str(n) for n in range(1, len(places) + 1)])
        self.assertEqual(len(places) % 4, 0, "sheets of four pages")
        self.assertLessEqual({int(n) for n in re.findall(r'href="#p(\d+)"', made)}, set(range(1, len(places) + 1)))
        self.assertNotIn("{edition}", made)
        self.assertEqual(re.findall(r'(?:src|href)="(?!#)[^"]*"|url\((?!#)', made), [], "one file, nothing from elsewhere")

    def test_has_two_chapters_the_server_first(self):
        made = make.guide("1.2.3")
        self.assertEqual(re.findall(r'<section class="page chapter" id="p\d+"><header><h2>([^<]*)', made), ["Server", "Web app"])
        self.assertEqual(re.findall(r'class="part"[^>]*>(?:<b>\d</b> )?([^<]*)', made), ["Server", "Web app", "Help"])
        place = re.search(r'id="p(\d+)"><header><h2>Discover the web app', made)[1]
        self.assertIn(f"Your ticks on page {place} stay in your browser", made)

    def test_every_drawing_is_shown(self):
        self.assertEqual({"front", *re.findall(r"^@(?:side|wide) (\w+)$", TEXT, flags=re.M)}, set(make.DRAWINGS))
        self.assertEqual(len(re.findall(r"^@(?:side|wide) ", TEXT, flags=re.M)), len(re.findall(r"^@end$", TEXT, flags=re.M)))
        self.assertEqual(set(re.findall(r"^\* (\w+) ", TEXT, flags=re.M)), set(make.GESTURES))

    def test_the_website_has_a_page_for_each_version_and_the_script_beside_it(self):
        with tempfile.TemporaryDirectory() as folder:
            page, script = make.website(Path(folder), "1.2.3")
            self.assertEqual(page.relative_to(folder).as_posix(), "manual/server/en/1.2.3/index.html")
            self.assertRegex(script.name, r"^reader-[0-9a-f]{16}\.js$")
            self.assertEqual(
                re.findall(r"<script.*?</script>", page.read_text(encoding="utf-8"), flags=re.S), [f'<script src="/manual/{script.name}"></script>']
            )


if __name__ == "__main__":
    unittest.main()
