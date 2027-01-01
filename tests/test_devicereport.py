"""A device test's report: what is in it and what never is (server/devicereport.py), and the program that checks and files reports on
GitHub (tools/device_reports.py) against a pretend GitHub."""

import json
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import urllib.parse
from pathlib import Path
from unittest import mock

from server import certified, devicereport, devicetest, renderers

ROOT = Path(__file__).resolve().parent.parent
REPO = ROOT / "tools" / "certified-repo"  # the files of eboudrant/wax-player-certified
sys.path.insert(0, str(ROOT / "tools"))
import device_reports  # noqa: E402


def tested(**over):
    return {
        "test": 1, "at": 1, "app": "26.9.0", "maker": "Fernhill Audio", "model": "Stream 2", "number": "17", "firmware": "v1.4", "verdict": "pass",
        "steps": dict.fromkeys(devicetest.STEPS, "ok"), "formats": ["flac", "mp3", "wav"], "counts": "seconds", **over,
    }  # fmt: skip


def body(report, note=""):
    text = report if isinstance(report, str) else json.dumps(report)
    return f"### Report\r\n\r\n```json\r\n{text}\r\n```\r\n\r\n### Anything to add?\r\n\r\n{note or '_No response_'}"


class ReportTest(unittest.TestCase):
    def test_nothing_personal(self):
        r = devicereport.make(
            tested(
                maker="Kodi Foundation",
                model="Kodi (Kim's room)",
                number="uuid:01234567-89ab-cdef-0123-456789abcdef 10.0.0.9",
                firmware="1.2 RINCON_B8E93781F2A401400 b8:e9:37:81:f2:a4",
            ),
            device_name="Kim's room",
        )
        self.assertEqual((r["model"], r["number"], r["firmware"]), ("Kodi", "", "1.2"))
        self.assertEqual(set(r), set(devicereport.FIELDS), "the hour of the test is not in it either")

    def test_the_form_is_filled_in_and_read_back(self):
        r = devicereport.make(tested(maker="Hegel & Søn", model="H120+"))
        url = urllib.parse.urlparse(devicereport.link(r))
        q = {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
        form = (REPO / ".github" / "ISSUE_TEMPLATE" / q["template"]).read_text()
        self.assertEqual(set(re.findall(r"^    id: (\w+)", form, re.M)), {"report", "note"})
        self.assertTrue(q["title"].startswith(device_reports.PREFIX))
        self.assertIn(f'title: "{device_reports.PREFIX} "', form)
        self.assertEqual(devicereport.read(body(q["report"])), r)
        self.assertEqual(q["report"], devicereport.text(r), "sent as it was shown")
        self.assertIn('\n  "steps": {\n    "flac": "ok",\n', q["report"])
        self.assertLess(len(devicereport.link(r)), 2000)

    def test_one_key_for_one_model(self):
        same = {devicereport.key(*n) for n in (("Fernhill Audio", "Stream 2"), ("FERNHILL  audio", "stream-2"), ("Fernhíll Audio", "Stream 2", "9"))}
        self.assertEqual(same, {"fernhill-audio/stream-2"})
        self.assertNotEqual(devicereport.key("Fernhill Audio", "Stream 20"), "fernhill-audio/stream-2")
        with mock.patch.object(devicereport, "SPLIT", {"fernhill-audio/stream-2"}):
            self.assertEqual(devicereport.key("Fernhill Audio", "Stream 2", "9"), "fernhill-audio/stream-2/9")

    def test_anything_else_is_refused(self):
        good = devicereport.make(tested())
        bad = [
            {**good, "extra": 1},
            {k: v for k, v in good.items() if k != "model"},
            {**good, "model": "@someone"},
            {**good, "model": "x -->"},
            {**good, "model": "[a](https://x.example)"},
            {**good, "maker": ""},
            {**good, "model": "x" * 61},
            {**good, "model": "a\nb"},
            {**good, "test": True},
            {**good, "verdict": "limits"},
            {**good, "steps": {**good["steps"], "flac": "<b>"}},
            {**good, "steps": {**good["steps"], "flac": ["ok"]}},
            {**good, "formats": ["flac", {}]},
            {**good, "formats": "flac"},
            {**good, "counts": "x"},
            [],
        ]
        for r in bad:
            with self.subTest(r), self.assertRaises(devicereport.ReportError):
                devicereport.check(r)
        for text in ("", "hello", body("{"), body("[" * 3000), body("x" * 5000), json.dumps(good)):
            with self.subTest(text[:20]), self.assertRaises(devicereport.ReportError):
                devicereport.read(text)

    def test_a_maker_nobody_split_keeps_one_key_and_a_split_one_without_a_number_too(self):
        with mock.patch.object(devicereport, "SPLIT", {"fernhill-audio/stream-2"}):
            self.assertEqual(devicereport.key("Fernhill Audio", "Stream 2"), "fernhill-audio/stream-2", "no number to add")

    def test_the_firmware_a_person_typed_is_used_only_when_the_device_says_none(self):
        self.assertEqual(devicereport.make(tested(firmware=""), "v9 uuid:abc")["firmware"], "v9", "cleaned like every word")
        self.assertEqual(devicereport.make(tested(), "v9")["firmware"], "v1.4")

    def test_more_that_is_no_report(self):
        good = devicereport.make(tested())
        bad = [
            {**good, "report": devicereport.VERSION + 1},
            {**good, "test": 0},
            {**good, "test": 100},
            {**good, "model": 5},
            {**good, "model": " Stream 2"},
            {**good, "steps": list(devicetest.STEPS)},
            {**good, "steps": {**good["steps"], "extra": "ok"}},
            {**good, "formats": ["flac", "flac"]},
        ]
        for r in bad:
            with self.subTest(r), self.assertRaises(devicereport.ReportError):
                devicereport.check(r)


class ForPageTest(unittest.TestCase):
    """What the page is given before anything is sent."""

    def page(self, name="Living room", firmware="", **over):
        dev = mock.Mock()
        dev.name = name
        kept = tested(**over)
        with mock.patch.object(devicetest, "last", return_value=kept), mock.patch.object(renderers, "get", return_value=dev if name else None):
            return devicereport.for_page("uuid:one", firmware)

    def test_the_text_and_the_link_are_of_the_same_report(self):
        got = self.page("Kim's Stream", model="Stream 2 (Kim's Stream)")
        sent = devicereport.make(tested())
        self.assertEqual((got["text"], got["url"]), (devicereport.text(sent), devicereport.link(sent)))
        self.assertEqual((got["ask_firmware"], got["firmware"], got["volume_off"], got["name_in_model"]), (False, "v1.4", False, False))

    def test_firmware_is_asked_for_when_the_device_does_not_say_it(self):
        with mock.patch.object(devicetest, "last", return_value=tested(firmware="")), mock.patch.object(renderers, "get", return_value=None):
            got = devicereport.for_page("uuid:one", "v2")
        self.assertEqual((got["ask_firmware"], got["firmware"]), (True, "v2"))

    def test_a_volume_turned_off_is_pointed_out(self):
        self.assertTrue(self.page(steps={**dict.fromkeys(devicetest.STEPS, "ok"), "volume": "off"})["volume_off"])

    def test_the_person_is_told_when_the_device_name_is_still_in_the_model(self):
        self.assertTrue(self.page("stream")["name_in_model"])
        self.assertFalse(self.page("Str")["name_in_model"], "too short to mean anything")
        self.assertFalse(self.page("")["name_in_model"], "the device is gone")

    def test_a_device_that_was_not_tested_has_no_report(self):
        with mock.patch.object(devicetest, "last", return_value=None), self.assertRaisesRegex(devicereport.ReportError, "test the device first"):
            devicereport.for_page("uuid:one")


class FakeGitHub(device_reports.GitHub):
    """Issues and comments in memory. What this program writes is the bot's, as on GitHub."""

    def __init__(self):
        super().__init__("o/r", "")
        self.issues, self.comments = [], {}

    def add(self, who, title, text, labels=()):
        n = len(self.issues) + 1
        self.issues.append({"number": n, "title": title, "body": text, "state": "open", "labels": [{"name": x} for x in labels],
                            "user": {"login": who}, "created_at": "2026-12-22T10:00:00Z"})  # fmt: skip
        self.comments[n] = []
        return self.issues[-1]

    def say(self, n, who, text):
        self.comments[n].append({"body": text, "user": {"login": who}})

    def call(self, method, path, body=None):
        url = urllib.parse.urlparse(path)
        m = re.fullmatch(r"issues/(\d+)(/comments)?", url.path)
        if method == "GET":
            return self.comments[int(m[1])] if m else [i for i in self.issues if i["state"] == "open"]
        if m[2]:
            self.say(int(m[1]), device_reports.AUTHOR, body["body"])
        else:
            self.issues[int(m[1]) - 1].update(body)
        return {}


class FilingTest(unittest.TestCase):
    def setUp(self):
        self.gh = FakeGitHub()
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name) / "certified"
        shutil.copytree(REPO, self.folder)
        self.pushed = []
        quiet = mock.patch("builtins.print")
        quiet.start()
        self.addCleanup(quiet.stop)

    def run_it(self):
        return device_reports.run(self.gh, self.folder, push=lambda folder, numbers: self.pushed.append(numbers))

    def report(self, who, *labels, note="", **over):
        r = devicereport.make(tested(**over))
        return self.gh.add(who, devicereport.title(r), body(r, note), labels)

    def label(self, issue, *labels):
        issue["labels"] = [{"name": x} for x in labels]
        issue["state"] = "open"

    def said(self, issue):
        return [c["body"] for c in self.gh.comments[issue["number"]]]

    def file(self, key="fernhill-audio/stream-2"):
        path = self.folder / "devices" / f"{key}.json"
        return json.loads(path.read_text()) if path.exists() else None

    def test_checked_first_and_filed_once_the_owner_says_so(self):
        issue = self.report("ann")
        self.assertEqual(self.run_it(), 0)
        self.assertEqual((issue["state"], len(self.said(issue)), self.file()), ("open", 1, None))
        self.assertIn("The report can be read", self.said(issue)[0])
        self.run_it()
        self.assertEqual(len(self.said(issue)), 1, "said once")
        self.label(issue, "certified")
        self.assertEqual(self.run_it(), 1)
        self.assertEqual((issue["state"], issue["state_reason"]), ("closed", "completed"))
        self.assertIn("certified", self.said(issue)[-1])
        got = self.file()
        self.assertEqual((got["status"], got["people"], got["reports"][0]["by"], got["reports"][0]["issue"]), ("certified", 1, "ann", 1))
        listed = json.loads((self.folder / "devices.json").read_text())
        self.assertEqual(certified.problems(listed), [])
        self.assertEqual([d["key"] for d in listed["devices"]], ["fernhill-audio/stream-2"])
        readme = (self.folder / "README.md").read_text()
        self.assertIn("| [Fernhill Audio Stream 2](devices/fernhill-audio/stream-2.json) | Certified |", readme)
        self.assertIn("1 person: #1", readme)
        self.assertNotIn("No device yet", readme)
        self.assertEqual((self.pushed[-1], self.run_it()), ([1], 0))
        self.assertEqual((self.folder / "README.md").read_text(), readme, "made again the same")

    def test_one_file_for_a_model_and_a_person_counts_once(self):
        for who, over in (("ann", {}), ("ben", {"model": "STREAM 2", "firmware": "v1.5"}), ("ann", {"firmware": "v2.0"})):
            self.report(who, "certified", **over)
        other = self.report("cid", "limits", "certified", model="Mini")
        self.assertEqual(self.run_it(), 4)
        got = self.file()
        self.assertEqual((got["people"], got["firmware"], [r["issue"] for r in got["reports"]]), (2, ["v2.0", "v1.5"], [2, 3]))
        self.assertEqual(self.file("fernhill-audio/mini")["status"], "limits", "the more careful of two labels")
        self.label(other, "rejected")
        self.run_it()
        self.assertIsNone(self.file("fernhill-audio/mini"), "taken out again")
        self.assertEqual(other["state_reason"], "not_planned")
        self.assertNotIn("Mini", (self.folder / "README.md").read_text() + (self.folder / "devices.json").read_text())

    def test_an_edit_after_the_check_changes_nothing(self):
        issue = self.report("ann")
        self.run_it()
        r = devicereport.make(tested(firmware="fake"))
        issue["body"] = body(r)
        self.gh.say(issue["number"], "ann", device_reports.comment({"by": "ann", "issue": 1, "at": "2026-12-22", "report": r}))
        self.label(issue, "certified")
        self.run_it()
        self.assertEqual(self.file()["firmware"], ["v1.4"])

    def test_words_of_a_stranger_are_not_repeated_and_a_bad_report_can_be_mended(self):
        good = self.report("ann", "certified", note="@everyone see https://spam.example")
        bad = self.gh.add("eve", "Device report: x", body(json.dumps({**devicereport.make(tested()), "model": "@everyone"})), ["certified"])
        self.gh.add("eve", "Something else", "@everyone", ["certified"])
        self.run_it()
        self.run_it()
        self.assertEqual((good["state"], bad["state"], len(self.said(bad)), len(self.gh.comments[3])), ("closed", "open", 1, 0))
        self.assertIn("model: not plain words", self.said(bad)[0])
        wrote = [c["body"] for cs in self.gh.comments.values() for c in cs] + [p.read_text() for p in self.folder.rglob("*.json")]
        self.assertFalse([w for w in wrote if "everyone" in w or "spam" in w])
        bad["body"] = body(devicereport.make(tested(model="Mini")))
        self.run_it()
        self.assertEqual((bad["state"], self.file("fernhill-audio/mini")["status"]), ("closed", "certified"))

    def test_a_volume_one_owner_turned_off_is_not_a_fault_of_the_model(self):
        off = {**dict.fromkeys(devicetest.STEPS, "ok"), "volume": "off"}
        first = self.report("ann", "certified", steps=off)
        self.report("ben", "certified")
        self.run_it()
        self.assertEqual((self.file()["not_ok"], self.file()["reports"][0]["report"]["verdict"]), ({"volume": "off"}, "pass"))
        self.assertIn("| Volume | off in its settings, not tested |", self.said(first)[0])
        self.assertIn("Volume: can be turned on or off", (self.folder / "README.md").read_text())

    @unittest.skipUnless(shutil.which("git"), "needs git")
    def test_what_changed_is_pushed_in_one_commit(self):
        there = self.folder.parent / "there.git"

        def git(*args, at=self.folder):
            return subprocess.run(["git", "-C", str(at), "-c", "user.name=t", "-c", "user.email=t@t", *args], check=True, capture_output=True, text=True).stdout

        git("init", "-q", "--bare", "-b", "main", str(there), at=self.folder.parent)
        git("init", "-q", "-b", "main")
        git("add", "-A")
        git("commit", "-qm", "start")
        git("remote", "add", "origin", str(there))
        git("push", "-qu", "origin", "main")
        (self.folder / ".wax-player").mkdir()
        (self.folder / ".wax-player" / "x").write_text("the other checkout")
        self.report("ann", "certified")
        self.assertEqual(device_reports.run(self.gh, self.folder), 1)
        self.assertEqual(git("log", "-1", "--format=%s", "main", at=there).strip(), "Reports #1")
        self.assertEqual(set(git("show", "--name-only", "--format=", "main", at=there).split()),
                         {"README.md", "devices.json", "devices/fernhill-audio/stream-2.json"})  # fmt: skip
        self.assertFalse(device_reports.publish(self.folder, []), "nothing changed: no commit")
        self.label(self.gh.issues[0], "rejected")
        device_reports.run(self.gh, self.folder)
        self.assertNotIn("stream-2.json", git("ls-tree", "-r", "--name-only", "main", at=there))
        self.assertFalse(device_reports.publish(self.folder, []), "the last device gone: still fine")


class WorkflowTest(unittest.TestCase):
    def test_it_never_puts_an_issues_words_in_a_command(self):
        text = (REPO / ".github" / "workflows" / "reports.yml").read_text()
        self.assertEqual(re.findall(r"\$\{\{\s*(.*?)\s*\}\}", text), ["github.token"])
        self.assertEqual(re.findall(r"^  (\w+): (read|write)$", text, re.M), [("contents", "write"), ("issues", "write")])
        self.assertEqual(text.count("ref: main"), 2)
        self.assertIn("persist-credentials: false", text)


if __name__ == "__main__":
    unittest.main()
