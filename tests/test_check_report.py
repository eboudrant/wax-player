"""tools/check_report.py: failed checks as a page on the pull request (no network: publishing is checked with a pretend API)."""

import base64
import importlib.util
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parent.parent
_spec = importlib.util.spec_from_file_location("check_report", ROOT / "tools" / "check_report.py")
check_report = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_report)

PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")


def _test(status, results):
    return {"projectName": "desktop", "status": status, "results": results}


def _report(tmp: Path) -> dict:
    """A report as Playwright's JSON reporter writes it, the pictures' paths as seen inside the test container."""
    out = tmp / "test-results" / "views-album-desktop-retry1"
    out.mkdir(parents=True)
    for kind in ("actual", "diff"):
        (out / f"album-{kind}.png").write_bytes(PNG)
    snaps = tmp / "tests" / "screenshots" / "desktop"
    snaps.mkdir(parents=True)
    (snaps / "album.png").write_bytes(PNG)
    pictures = [
        {"name": "album-expected.png", "contentType": "image/png", "path": "/app/tests/screenshots/desktop/album.png"},
        {"name": "album-actual.png", "contentType": "image/png", "path": "/app/test-results/views-album-desktop-retry1/album-actual.png"},
        {"name": "album-diff.png", "contentType": "image/png", "path": "/app/test-results/views-album-desktop-retry1/album-diff.png"},
    ]
    failed = {
        "status": "failed",
        "errors": [{"message": "\x1b[31mError: 12 pixels differ <b>\x1b[39m\nCall log:\n  - waiting\n> 10 |   await x;\n    at a.js:10"}],
    }
    return {
        "suites": [
            {
                "title": "views.spec.js",
                "specs": [],
                "suites": [
                    {
                        "title": "Album page",
                        "specs": [
                            {"title": "the cover", "tests": [_test("unexpected", [failed, {**failed, "attachments": pictures}])]},
                            {"title": "passed on its retry", "tests": [_test("flaky", [failed, {"status": "passed"}])]},
                            {"title": "fine", "tests": [_test("expected", [{"status": "passed"}])]},
                        ],
                    }
                ],
            }
        ]
    }


UNITTEST_LOG = """test_a (tests.test_x.T.test_a) ... ok
test_b (tests.test_x.T.test_b) ... FAIL
test_c (tests.test_x.T.test_c) ... ERROR

======================================================================
ERROR: test_c (tests.test_x.T.test_c)
----------------------------------------------------------------------
Traceback (most recent call last):
  File "tests/test_x.py", line 9, in test_c
    boom()
NameError: name 'boom' is not defined

======================================================================
FAIL: test_b (tests.test_x.T.test_b)
----------------------------------------------------------------------
Traceback (most recent call last):
  File "tests/test_x.py", line 6, in test_b
    self.assertEqual(1, 2)
AssertionError: 1 != 2

----------------------------------------------------------------------
Ran 3 tests in 0.001s

FAILED (failures=1, errors=1)
"""


class ScreenshotsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)
        self.report = _report(self.tmp)

    def tearDown(self):
        self._tmp.cleanup()

    def test_only_the_tests_that_failed_in_the_end(self):
        found = check_report.failures(self.report)
        self.assertEqual([f["title"] for f in found], ["Album page › the cover"])
        self.assertEqual(sorted(found[0]["pictures"]["album"]), ["actual", "diff", "expected"])
        self.assertNotIn("\x1b", found[0]["errors"][0])

    def test_the_tests_that_needed_a_second_try(self):
        self.assertNotIn("the cover", check_report.retried(self.report), "it failed in the end: in the other report")
        test = {"projectName": "mobile", "status": "flaky", "results": [{"errors": [{"message": "\x1b[31mError: `a`\x1b[0m\nmore"}]}, {"errors": []}]}
        report = {"suites": [{"title": "views.spec.js", "suites": [{"title": "Player", "specs": [{"title": "a swipe", "tests": [test]}]}]}]}
        self.assertEqual(check_report.retried(report), "### Passed on the second try only\n\n- **Player › a swipe** (mobile): `Error: 'a'`\n")
        self.assertEqual(check_report.retried({"suites": []}), "")

    def test_the_page_holds_its_pictures_and_escapes_the_text(self):
        page = check_report.screenshots_page(self.report, self.tmp, "https://example.test/run/1")
        self.assertEqual(page.count("data:image/png;base64,"), 3)  # each picture once
        self.assertIn("&lt;b&gt;", page)
        self.assertNotIn("<b>", page)
        self.assertNotIn("Call log", page)
        self.assertIn("&gt; 10 |", page)
        self.assertIn("1 test failed.", page)

    def test_many_failures_only_the_first_with_pictures(self):
        spec = self.report["suites"][0]["suites"][0]["specs"][0]
        self.report["suites"][0]["suites"][0]["specs"] = [{**spec, "title": f"t{i}"} for i in range(check_report.MAX_SHOWN + 3)]
        page = check_report.screenshots_page(self.report, self.tmp)
        self.assertEqual(page.count("data:image/png;base64,"), 3 * check_report.MAX_SHOWN)
        self.assertIn("3 more", page)

    def test_the_parts_of_one_run(self):
        folder = self.tmp / "test-results"
        folder.mkdir(exist_ok=True)
        other = json.loads(json.dumps(self.report).replace("the cover", "the tracks"))
        (folder / "report-1.json").write_text(json.dumps(self.report))
        (folder / "report-2.json").write_text(json.dumps(other))
        out = self.tmp / "out.html"
        self.assertEqual(check_report.main(["x", "screenshots", str(folder), str(out)]), 0)
        page = out.read_text()
        self.assertIn("2 tests failed.", page)
        self.assertTrue("the cover" in page and "the tracks" in page)
        self.assertEqual(page.count("data:image/png;base64,"), 6)
        self.assertEqual(check_report.main(["x", "screenshots", str(self.tmp / "nothing"), str(out)]), 0)
        self.assertIn("look at its log", out.read_text())

    def test_a_job_that_failed_with_no_report(self):
        self.assertIn("look at its log", check_report.screenshots_page({}, self.tmp))


class PythonTest(unittest.TestCase):
    def test_failures_and_errors_with_their_tracebacks(self):
        page = check_report.python_page(UNITTEST_LOG, "Python 3.14 tests failed")
        self.assertTrue(page.startswith("# Python 3.14 tests failed"))
        self.assertIn("2 failures (FAILED (failures=1, errors=1))", page)
        self.assertIn("## FAIL: test_b (tests.test_x.T.test_b)", page)
        self.assertIn("AssertionError: 1 != 2", page)
        self.assertIn("NameError", page)
        self.assertNotIn("Ran 3 tests", page)

    def test_a_crash_with_no_test_named(self):
        self.assertIn("No failing test was found", check_report.python_page("Traceback ...\nImportError: x\n"))


class PublishTest(unittest.TestCase):
    ENV = {"GITHUB_REPOSITORY": "owner/repo", "PR_NUMBER": "7", "GH_TOKEN": "t", "HEAD_SHA": "abc"}

    def _answer(self, status):
        r = mock.MagicMock(status=status)
        r.__enter__.return_value = r
        return r

    def test_publish_puts_html_tied_to_the_commit(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.dict(os.environ, self.ENV), mock.patch.object(check_report.urllib.request, "urlopen") as urlopen:
            page = Path(d) / "r.html"
            page.write_text("<p>x</p>")
            urlopen.return_value = self._answer(201)
            self.assertTrue(check_report.publish("Screenshot diffs", page))
            req = urlopen.call_args[0][0]
        self.assertEqual(req.get_method(), "PUT")
        self.assertEqual(req.full_url, "https://api.github.com/repos/owner/repo/pulls/7/artifacts/Screenshot%20diffs")
        self.assertEqual(json.loads(req.data), {"type": "embedded_html", "body": "<p>x</p>", "commit_oid": "abc"})

    def test_remove_is_fine_when_there_is_nothing(self):
        err = check_report.urllib.error.HTTPError("u", 404, "Not Found", {}, None)
        err.read = lambda: b"{}"
        with mock.patch.dict(os.environ, self.ENV), mock.patch.object(check_report.urllib.request, "urlopen", side_effect=err) as urlopen:
            self.assertTrue(check_report.remove("Screenshot diffs"))
        self.assertEqual(urlopen.call_args[0][0].get_method(), "DELETE")


if __name__ == "__main__":
    unittest.main()
