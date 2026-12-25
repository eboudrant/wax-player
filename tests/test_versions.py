"""Version names (server/versions.py, docs/version-names.md), and the number a release may have (tools/make_release.py)."""

import json
import sys
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from launcher import launcher  # noqa: E402
from server import backup, updates, versions  # noqa: E402
from tools import make_release  # noqa: E402


class NamesTest(unittest.TestCase):
    def test_the_year_for_people(self):
        for number, said in (
            ("26.1.0", "app-2026.1"),
            ("26.1.1", "app-2026.1.1"),
            ("26.10.0", "app-2026.10"),
            ("27.1.12", "app-2027.1.12"),
            ("126.2.0", "app-2126.2"),
        ):
            self.assertEqual(versions.name(number), said)

    def test_anything_else_stays(self):
        for v in ("0.11.0", "0.9.5", "9.9.9", "dev", "main-3a818a6", "", "26.1", "v26.1.0", "2026.1.0", "26.1.0.1"):
            self.assertEqual(versions.name(v), v)

    def test_in_a_sentence(self):
        said = versions.names_in("26.1.1 could not be downloaded, so 0.11.0 stays. From 26.1.0 to 26.1.1. At 192.168.1.10, 30.1.1.1.")
        self.assertEqual(said, "app-2026.1.1 could not be downloaded, so 0.11.0 stays. From app-2026.1 to app-2026.1.1. At 192.168.1.10, 30.1.1.1.")


class BaseTest(unittest.TestCase):
    def test_its_name(self):
        self.assertEqual((versions.base(1), versions.base(1, "2031.4"), versions.base(0)), ("base-2026.1", "base-2026.1", ""))
        self.assertEqual((versions.base(99, "2031.4"), versions.base(99)), ("base-2031.4", "base-99"), "an image this code does not know")

    def test_the_image_of_today_has_one(self):
        """ "runtime" went up: give the new image its name in BASES, the year and the new image of that year (docs/version-names.md)."""
        runtime = json.loads(make_release.RUNTIME.read_text())["runtime"]
        self.assertEqual(sorted(versions.BASES), list(range(1, runtime + 1)))
        names = [tuple(map(int, n.split("."))) for _, n in sorted(versions.BASES.items())]
        self.assertEqual(names, sorted(set(names)), "each one after the one before")
        for count, n in versions.BASES.items():
            self.assertRegex(n, r"^20\d\d\.\d{1,2}(\.[1-9]\d?)?$")
            self.assertRegex(versions.base(count).removeprefix("base-"), updates.BASE_RE, "release.json: servers read two numbers there")

    def test_the_image_says_the_fix_the_app_knows(self):
        """A fix of the image (docs/version-names.md): "fix" in launcher/runtime.json, and the third number of its name in BASES."""
        d = json.loads(make_release.RUNTIME.read_text())
        self.assertEqual(d["fix"], versions.base_fix(d["runtime"]))

    def test_a_fix_of_the_image(self):
        self.assertEqual((versions.base_fix(1), versions.base_fix(99), versions.base(1, fix=2)), (0, 0, "base-2026.1.2"))
        with mock.patch.dict(versions.BASES, {1: "2026.1.3"}):
            self.assertEqual((versions.base_fix(1), versions.base(1), versions.base(1, fix=3)), (3, "base-2026.1", "base-2026.1.3"))
            self.assertEqual(make_release.title("26.5.0", 1), "app-2026.5 (base-2026.1.3)")
            self.assertEqual(make_release.base_names(1), ["base-2026.1", "base-2026.1.3"])  # both on Docker Hub, the same image
        self.assertEqual(make_release.base_names(1), ["base-2026.1"])


class OrderTest(unittest.TestCase):
    def test_across_the_change_and_the_years(self):
        order = ["0.10.1", "0.11.0", "0.11.1", "26.1.0", "26.1.1", "26.1.12", "26.2.0", "26.9.0", "26.10.0", "27.1.0", "27.1.1"]
        for newer in (launcher.newer, updates.newer, backup._newer):
            for a, b in zip(order, order[1:], strict=False):
                self.assertTrue(newer(b, a) and not newer(a, b), f"{b} after {a}")


class NextNumberTest(unittest.TestCase):
    def test_the_two_that_can_follow(self):
        for last, year, fix, new in (
            ("0.11.0", 2026, "0.11.1", "26.1.0"),  # the change of scheme
            ("0.11.1", 2027, "0.11.2", "27.1.0"),
            ("26.1.0", 2026, "26.1.1", "26.2.0"),
            ("26.9.3", 2026, "26.9.4", "26.10.0"),
            ("26.4.1", 2027, "26.4.2", "27.1.0"),  # in January, a fix keeps the year of what it corrects
        ):
            self.assertEqual(make_release.next_numbers(last, year), (fix, new))
            for version, kind in ((fix, "normal"), (fix, "urgent"), (new, "normal"), (new, "manual")):
                make_release.check_number(version, kind, last, year)

    def test_the_title_of_the_release(self):
        self.assertEqual(make_release.title("26.1.1", 1), "app-2026.1.1 (base-2026.1)")
        with mock.patch.dict(versions.BASES, {2: "2027.1"}):
            self.assertEqual(make_release.title("27.3.0", 2), "app-2027.3 (base-2027.1)")

    def test_a_wrong_one_is_refused(self):
        for version in ("62.2.0", "26.3.0", "26.2.1", "26.1.2", "27.1.0", "26.1.0", "0.12.0"):
            with self.assertRaisesRegex(SystemExit, r"26\.1\.1 for fixes only, 26\.2\.0 with anything new"):
                make_release.check_number(version, "normal", "26.1.0", 2026)
        with self.assertRaisesRegex(SystemExit, "a large change is not a fix"):
            make_release.check_number("26.1.1", "manual", "26.1.0", 2026)


if __name__ == "__main__":
    unittest.main()
