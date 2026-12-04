"""End-to-end: run the spike against the fake renderer, with and without gapless support."""

import json
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
pytestmark = pytest.mark.skipif(shutil.which("ffmpeg") is None, reason="ffmpeg needed to make test tracks")


@pytest.fixture(scope="module")
def album(tmp_path_factory):
    d = tmp_path_factory.mktemp("album")
    for i in (1, 2):
        subprocess.run(
            ["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency={440 * i}:duration=40",
             "-metadata", f"title=Tone {i}", "-metadata", "artist=Test", "-metadata", "album=Spike",
             "-c:a", "flac", str(d / f"0{i}.flac")],
            check=True)
    (d / "folder.jpg").write_bytes(b"\xff\xd8\xff\xe0" + b"\x00" * 64)
    return d


def run_spike(album: Path, tmp_path: Path, port: int, set_next: bool) -> dict:
    fake_args = [sys.executable, str(ROOT / "tests/fake_renderer.py"), "--port", str(port), "--track-seconds", "40"]
    if not set_next:
        fake_args.append("--no-set-next")
    fake = subprocess.Popen(fake_args)
    try:
        time.sleep(1.5)
        report = tmp_path / "report.json"
        subprocess.run(
            [sys.executable, str(ROOT / "tools/spike_evo.py"), "--location", f"http://127.0.0.1:{port}/description.xml",
             "--album-dir", str(album), "--yes", "--report", str(report),
             "--port", str(port + 1), "--event-port", str(port + 2)],
            check=True, timeout=120)
        return json.loads(report.read_text())
    finally:
        fake.terminate()


def test_gapless_renderer(album, tmp_path):
    r = run_spike(album, tmp_path, 9200, set_next=True)
    assert r["play_ok"] and r["events_subscribed"]
    assert r["has_set_next"] and r["set_next_accepted"] and r["gapless_transition"]
    assert r["art_source"] == "folder.jpg"
    # art URLs are content-addressed (/art/cover-<sha1>.jpg) because renderers cache art by URL
    assert any(re.search(r"/art/cover-[0-9a-f]{12}\.jpg", line) for line in r["http_requests_from_renderer"])


def test_renderer_without_set_next(album, tmp_path):
    r = run_spike(album, tmp_path, 9300, set_next=False)
    assert r["play_ok"]
    assert r["has_set_next"] is False and r["gapless_transition"] is False
