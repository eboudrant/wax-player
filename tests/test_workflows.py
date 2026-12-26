"""The workflows use other people's actions at an exact commit: a tag can be moved to other code, and the release job holds the key that
signs what every wax-player installs by itself."""

import re
import unittest
from pathlib import Path

GITHUB = Path(__file__).resolve().parent.parent / ".github"


class WorkflowsTest(unittest.TestCase):
    def test_every_action_is_pinned_to_a_commit(self):
        seen = 0
        for f in sorted([*GITHUB.rglob("*.yml"), *GITHUB.rglob("*.yaml")]):
            for n, line in enumerate(f.read_text().splitlines(), 1):
                m = re.match(r"\s*(?:- )?uses:\s*(\S+)(.*)", line)
                if not m or m[1].startswith("./"):
                    continue
                seen += 1
                with self.subTest(file=f.name, line=n):
                    self.assertRegex(m[1], r"@[0-9a-f]{40}$", "a commit, not a tag")
                    self.assertRegex(m[2], r"# v\d+\.\d+\.\d+", "with its version, for people")
        self.assertGreater(seen, 20)

    def test_the_tools_of_the_checks_are_pinned(self):
        ci = (GITHUB / "workflows" / "ci.yml").read_text()
        for tool in ("ruff", "bandit"):
            self.assertRegex(ci, rf"pip install {tool}==\d")

    def test_one_release_at_a_time(self):
        release = (GITHUB / "workflows" / "release.yml").read_text()
        self.assertRegex(release, r"(?m)^concurrency:\n  group: release\n  cancel-in-progress: false$", "a second one waits, and stops nothing")

    def test_every_javascript_test_is_run(self):
        """All of them by a pattern: in a list of names, a new one was forgotten."""
        self.assertIn("run: node --test tests/*.test.js\n", (GITHUB / "workflows" / "ci.yml").read_text())

    def test_a_pull_request_is_checked_in_under_15_minutes(self):
        """Each job has a time limit, and what is slow is not here."""
        ci = (GITHUB / "workflows" / "ci.yml").read_text().split("\njobs:\n")[1]
        jobs = dict(re.findall(r"^  ([\w-]+):\n((?:(?:    .*|  #.*)?\n)+)", ci, re.M))
        limits = {}
        for name, job in jobs.items():
            with self.subTest(job=name):
                self.assertNotIn("runs-on: macos", job)
                m = re.search(r"^    timeout-minutes: (\d+)", job, re.M)
                self.assertTrue(m, "a time limit")
                if "if: github.event_name == 'push'" not in job:
                    limits[name] = int(m[1])
        last = limits.pop("screenshot-tests")  # waits for the others
        self.assertGreater(len(limits), 5)
        self.assertLess(max(limits.values()) + last, 15)

    def test_no_workflow_runs_on_a_mac(self):
        """A Mac's minutes cost ten times those of Linux."""
        for f in (GITHUB / "workflows").glob("*.yml"):
            with self.subTest(file=f.name):
                self.assertNotIn("runs-on: macos", f.read_text())


if __name__ == "__main__":
    unittest.main()
