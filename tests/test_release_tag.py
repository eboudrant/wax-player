"""A release that failed after its tag can be run again, and nothing else can (tools/release_tag.sh)."""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "tools" / "release_tag.sh"


class ReleaseTagTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.repo, self.bin = Path(tmp.name) / "repo", Path(tmp.name) / "bin"
        self.repo.mkdir()
        self.bin.mkdir()
        self.releases("v26.1.0")
        self.git("init", "-q")
        self.commit()

    def git(self, *args):
        who = ("-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false")
        subprocess.run(["git", *who, *args], cwd=self.repo, check=True, capture_output=True)

    def commit(self):
        self.git("commit", "-q", "--allow-empty", "-m", "x")

    def releases(self, tags: str, status: int = 0):
        """A pretend gh that lists these releases."""
        (self.bin / "gh").write_text(f"#!/bin/sh\nprintf '%s\\n' {tags}\nexit {status}\n")
        (self.bin / "gh").chmod(0o755)

    def ask(self):
        env = {**os.environ, "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}"}
        r = subprocess.run(["sh", str(SCRIPT), "26.2.0"], cwd=self.repo, env=env, capture_output=True, text=True, check=False)
        return r.returncode, r.stdout.strip()

    def test_when_a_version_may_be_released(self):
        self.assertEqual(self.ask(), (0, "there=false"))
        self.git("tag", "-a", "v26.2.0", "-m", "x")
        self.assertEqual(self.ask(), (0, "there=true"), "left by a run that failed")
        self.releases("v26.2.0 v26.1.0")
        self.assertEqual(self.ask(), (1, ""), "already released")
        self.releases("", 1)
        self.assertEqual(self.ask(), (1, ""), "GitHub does not answer")
        self.releases("v26.1.0")
        self.commit()
        self.assertEqual(self.ask(), (1, ""), "a tag on another commit")


if __name__ == "__main__":
    unittest.main()
