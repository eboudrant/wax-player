"""End-to-end: run the Phase 0 spike against the fake renderer, with and without gapless support.

Needs ffmpeg (to make test tracks) and the tools' dependencies (requirements.txt); skipped otherwise.
"""

import importlib.util
import json
import re
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

from ports import free_ports

ROOT = Path(__file__).resolve().parent.parent
TOOLS_DEPS = all(importlib.util.find_spec(m) for m in ("aiohttp", "async_upnp_client", "mutagen"))


@unittest.skipIf(shutil.which("ffmpeg") is None, "ffmpeg needed to make test tracks")
@unittest.skipUnless(TOOLS_DEPS, "tools dependencies not installed (pip install -r requirements.txt)")
class SpikeEndToEndTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.album = Path(cls.tmp.name) / "album"
        cls.album.mkdir()
        for i in (1, 2):
            subprocess.run(
                [
                    "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency={440 * i}:duration=40",
                    "-metadata", f"title=Tone {i}", "-metadata", "artist=Test", "-metadata", "album=Spike",
                    "-c:a", "flac", str(cls.album / f"0{i}.flac"),
                ],
                check=True,
            )  # fmt: skip
        (cls.album / "folder.jpg").write_bytes(b"\xff\xd8\xff\xe0" + b"\x00" * 64)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_spike(self, set_next: bool) -> dict:
        port, media_port, event_port = free_ports(3)
        fake_args = [sys.executable, str(ROOT / "tests/fake_renderer.py"), "--port", str(port), "--track-seconds", "40"]
        if not set_next:
            fake_args.append("--no-set-next")
        fake = subprocess.Popen(fake_args)
        try:
            time.sleep(1.5)
            report = Path(self.tmp.name) / f"report-{port}.json"
            subprocess.run(
                [
                    sys.executable, str(ROOT / "tools/spike_evo.py"), "--location", f"http://127.0.0.1:{port}/description.xml",
                    "--album-dir", str(self.album), "--yes", "--report", str(report),
                    "--port", str(media_port), "--event-port", str(event_port),
                ],
                check=True,
                timeout=120,
            )  # fmt: skip
            return json.loads(report.read_text())
        finally:
            fake.terminate()
            fake.wait(timeout=10)

    def test_gapless_renderer(self):
        r = self.run_spike(set_next=True)
        self.assertTrue(r["play_ok"] and r["events_subscribed"])
        self.assertTrue(r["has_set_next"] and r["set_next_accepted"] and r["gapless_transition"])
        self.assertEqual(r["art_source"], "folder.jpg")
        # art URLs are content-addressed (/art/cover-<sha1>.jpg) because renderers cache art by URL
        self.assertTrue(any(re.search(r"/art/cover-[0-9a-f]{12}\.jpg", line) for line in r["http_requests_from_renderer"]))

    def test_renderer_without_set_next(self):
        r = self.run_spike(set_next=False)
        self.assertTrue(r["play_ok"])
        self.assertIs(r["has_set_next"], False)
        self.assertIs(r["gapless_transition"], False)


if __name__ == "__main__":
    unittest.main()
