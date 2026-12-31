"""VU meters: levels per channel measured with ffmpeg, encoded in bytes, cached, served at /api/tracks/<id>/meters."""

import base64
import http.server
import json
import math
import os
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
import unittest.mock
import urllib.error
import urllib.request
from pathlib import Path

from server import config, database, media, meters, renderers, scanner, waveform
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


def frames(data: dict) -> list[tuple[float, float, float, float]]:
    b = base64.b64decode(data["levels"])
    return [tuple(v / 4 + meters.FLOOR_DB for v in b[i : i + 4]) for i in range(0, len(b), 4)]


class ParseTest(unittest.TestCase):
    def test_encode(self):
        self.assertEqual(meters.encode_db(0.0), 240)
        self.assertEqual(meters.encode_db(-60.0), 0)
        self.assertEqual(meters.encode_db(-90.0), 0)
        self.assertEqual(meters.encode_db(-math.inf), 0)
        self.assertEqual(meters.encode_db(10.0), 255)
        self.assertEqual(meters.encode_db(-14.25), 183)

    def test_parse_stereo_and_mono(self):
        text = (
            "frame:0    pts:0    pts_time:0\n"
            "lavfi.astats.1.Peak_level=-1.0\nlavfi.astats.1.RMS_level=-20.0\n"
            "lavfi.astats.2.Peak_level=-inf\nlavfi.astats.2.RMS_level=-inf\n"
            "frame:1    pts:2205    pts_time:0.05\n"
            "lavfi.astats.1.Peak_level=-3.0\nlavfi.astats.1.RMS_level=-10.0\n"
        )
        self.assertEqual(list(b"".join(meters.frames(text.splitlines()))), [160, 0, 236, 0, 200, 200, 228, 228], "one channel only: both sides")
        self.assertEqual(b"".join(meters.frames([])), b"")


class BehindTest(unittest.TestCase):
    """The levels are read behind everything else: they are asked for with each track that plays."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        patch = unittest.mock.patch.object(config, "DATA_DIR", self.root)
        patch.start()
        self.addCleanup(patch.stop)

    def _song(self, name: str) -> Path:
        song = self.root / name
        song.write_bytes(name.encode())
        return song

    @unittest.skipUnless(shutil.which("nice") and shutil.which("ps"), "a system without nice, or without ps to look")
    def test_ffmpeg_has_a_low_priority(self):
        said = self.root / "said"
        ffmpeg = self.root / "ffmpeg"
        ffmpeg.write_text(f'#!/bin/sh\nps -o nice= -p $$ > "{said}"\necho "frame:0"\necho "lavfi.astats.1.RMS_level=-12.0"\n')
        ffmpeg.chmod(0o755)
        with unittest.mock.patch.object(config, "FFMPEG", str(ffmpeg)):
            data = meters.compute(self._song("a.flac"), 4.0)
        self.assertIsNotNone(data)
        self.assertEqual(int(said.read_text()), min(19, os.nice(0) + 10))

    def test_without_nice_they_are_read_all_the_same(self):
        with unittest.mock.patch("shutil.which", return_value=None):
            self.assertEqual(media._behind(), [])

    def test_one_at_a_time_so_an_outline_finds_a_place(self):
        go, at_work, most = threading.Event(), [], []
        self.addCleanup(go.set)

        def slow(path, duration):
            at_work.append(path)
            most.append(len(at_work))
            go.wait(5)
            at_work.remove(path)
            return {"levels": ""}

        with unittest.mock.patch.object(meters, "compute", slow), unittest.mock.patch.object(waveform, "compute", lambda path, duration: {"points": [1]}):
            readers = [threading.Thread(target=meters.get, args=(self._song(f"{n}.flac"), 4.0), daemon=True) for n in range(3)]
            for r in readers:
                r.start()
            until = time.monotonic() + 5
            while not at_work and time.monotonic() < until:
                time.sleep(0.01)
            outline = []
            looking = threading.Thread(target=lambda: outline.append(waveform.get(self._song("seen.flac"), 4.0)), daemon=True)
            looking.start()
            looking.join(3)
            self.assertEqual(outline, [{"points": [1]}], "it does not wait for the levels")
            go.set()
            for r in readers:
                r.join(5)
        self.assertEqual(most, [1, 1, 1])

    def test_home_does_not_wait_for_a_reading_from_outside(self):
        go, begun = threading.Event(), threading.Event()
        self.addCleanup(go.set)

        def compute(path, duration):
            if path.name == "away.flac":
                begun.set()
                go.wait(5)
            return {"levels": path.name}

        with unittest.mock.patch.object(meters, "compute", compute):
            away = threading.Thread(target=meters.get, args=(self._song("away.flac"), 4.0, True), daemon=True)
            away.start()
            self.assertTrue(begun.wait(5))
            had = []
            home = threading.Thread(target=lambda: had.append(meters.get(self._song("home.flac"), 4.0)), daemon=True)
            home.start()
            home.join(3)
            self.assertEqual(had, [{"levels": "home.flac"}])
            go.set()
            away.join(5)


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class MetersTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR, renderers.SETTINGS_FILE)
        config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR = root / "music", root / "art", root
        config.ART_DIR.mkdir()
        renderers.SETTINGS_FILE = root / "settings.json"
        cls.file = config.MUSIC_DIR / "Tone Artist - Tones" / "01.flac"
        cls.file.parent.mkdir(parents=True)
        # 4 s: loud on the left, quiet on the right; the left goes almost silent after 2 s
        subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=4", "-filter_complex",
                        "[0]asplit[a][b];[a]volume='if(lt(t,2),1,0.01)':eval=frame[l];[b]volume=0.1[r];[l][r]join=inputs=2:channel_layout=stereo",
                        "-metadata", "title=Sides", str(cls.file)], check=True)  # fmt: skip
        database.connect(root / "library.db", root / "user.db")
        scanner.scan(config.MUSIC_DIR)
        cls.track_id = database.query("SELECT id FROM tracks")[0]["id"]
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        config.MUSIC_DIR, config.ART_DIR, config.DATA_DIR, renderers.SETTINGS_FILE = cls.saved
        cls.tmp.cleanup()

    def test_1_compute(self):
        data = meters.compute(self.file, 4.0)
        self.assertEqual(data["rate"], meters.RATE)
        self.assertAlmostEqual(data["frames"], 4 * meters.RATE, delta=2)
        f = frames(data)
        rms_l, rms_r, peak_l, peak_r = f[10]  # 0.5 s
        self.assertAlmostEqual(peak_l, -18.0, delta=0.5, msg="ffmpeg's sine peaks at 1/8 of full scale")
        self.assertAlmostEqual(rms_l, -21.0, delta=0.5, msg="a sine's RMS is 3 dB below its peak")
        self.assertAlmostEqual(rms_r, -41.0, delta=0.5, msg="the right side is 20 dB lower")
        self.assertAlmostEqual(peak_r, -38.0, delta=0.5)
        self.assertEqual(f[60][0], meters.FLOOR_DB, "the left side after 2 s: below the floor")
        self.assertIsNone(meters.compute(self.file.with_name("missing.flac"), 4.0))
        self.assertIsNone(meters.compute(self.file, 0))

    def test_2_endpoint_and_cache(self):
        with urllib.request.urlopen(f"{self.base}/api/tracks/{self.track_id}/meters") as r:
            data = json.loads(r.read())
        self.assertAlmostEqual(data["duration"], 4.0, delta=0.1)
        cached = list(meters.cache_dir().glob("*.json"))
        self.assertEqual(len(cached), 1)
        self.assertEqual(json.loads(cached[0].read_text()), data)
        for bad in (999999, "x"):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(f"{self.base}/api/tracks/{bad}/meters")
            self.assertEqual(ctx.exception.code, 404)

    def test_3_prune(self):
        meters.get(self.file, 4.0)
        self.assertEqual(meters.prune(limit_mb=1), 0)
        self.assertEqual(meters.prune(limit_mb=0), 1)
        self.assertEqual(list(meters.cache_dir().glob("*.json")), [])


if __name__ == "__main__":
    unittest.main()
