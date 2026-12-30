"""The number of a cover for the demo's catalog (tools/build_demo_catalog.py): asked for once, and never against the archive's will."""

import sys
import unittest
import urllib.error
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "tools"))
import build_demo_catalog as tool  # noqa: E402

ONE = "11111111-2222-3333-4444-555555555555"


class CoverNumberTest(unittest.TestCase):
    def setUp(self):
        self.asked = []
        for p in (mock.patch.object(tool, "_left_alone", False), mock.patch.object(tool.time, "sleep"), mock.patch("sys.stderr")):
            p.start()
            self.addCleanup(p.stop)

    def answers(self, *all_of_them):
        answers = iter(all_of_them)

        def ask(req, timeout):
            self.asked.append(req.full_url)
            a = next(answers)
            raise a if isinstance(a, Exception) else urllib.error.HTTPError(req.full_url, a[0], "", {"Location": a[1]} if a[1] else {}, None)

        p = mock.patch.object(tool.urllib.request, "build_opener", lambda *a: mock.Mock(open=ask))
        p.start()
        self.addCleanup(p.stop)

    def test_the_number(self):
        self.answers((307, f"https://archive.org/download/mbid-{ONE}/mbid-{ONE}-77_thumb250.jpg"))
        self.assertEqual(tool.with_cover({"release": ONE}), {"release": ONE, "cover": "77"})
        self.assertEqual(tool.with_cover({"release": ONE, "cover": "77"})["cover"], "77")
        self.assertEqual(len(self.asked), 1, "never asked for again")

    def test_none_there_and_not_known(self):
        self.answers((404, ""), urllib.error.URLError("no line"), (500, ""), (307, "https://elsewhere.example/1.jpg"))
        self.assertEqual(tool.with_cover({"release": ONE})["cover"], "")
        for _ in range(3):
            self.assertNotIn("cover", tool.with_cover({"release": ONE}), "a later run asks again")

    def test_left_alone_when_it_asks_for_that(self):
        for code in (429, 503):
            with mock.patch.object(tool, "_left_alone", False):
                self.asked.clear()
                self.answers((code, ""))
                self.assertEqual([tool.with_cover({"release": ONE}) for _ in range(3)], [{"release": ONE}] * 3, "the albums stay")
                self.assertEqual(len(self.asked), 1)


if __name__ == "__main__":
    unittest.main()
