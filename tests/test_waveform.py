"""Waveform seek bar: loudness of the track computed with ffmpeg, cached, pruned, served at /api/tracks/<id>/waveform."""

import http.server
import json
import math
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from server import config, database, renderers, scanner, waveform
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


class SharedTest(unittest.TestCase):
    def test_a_queue_from_outside_keeps_neither_home_nor_what_is_there_waiting(self):
        go, began = threading.Event(), []

        def slow():
            began.append(1)
            go.wait(5)
            return {"n": 0}

        with tempfile.TemporaryDirectory() as d:
            folder = Path(d)
            (folder / "there.json").write_text('{"n": 1}')
            ask = lambda key, make: waveform.cached(folder, key, make, outside=True)  # noqa: E731
            theirs = [threading.Thread(target=ask, args=(key, slow)) for key in ("a", "b", "c")]
            for t in theirs:
                t.start()
            while not began:
                time.sleep(0.01)
            time.sleep(0.05)
            self.assertEqual(len(began), 1, "one at a time")
            self.assertEqual(ask("there", slow), {"n": 1})
            waits = next(k for k in ("b", "c", "a") if not waveform._locks[f"{folder}/{k}"].locked())
            self.assertEqual(waveform.cached(folder, waits, lambda: {"n": 2}), {"n": 2}, "home, also for a track in their queue")
            go.set()
            for t in theirs:
                t.join()
        self.assertTrue(waveform._away.acquire(blocking=False), "the turn is given back")
        waveform._away.release()


class LevelsTest(unittest.TestCase):
    def test_scaled_to_the_loudest_slice(self):
        self.assertEqual(waveform.levels([-10.0, -10.0 - waveform.RANGE_DB / 2, -80.0, -math.inf], points=4), [255, 128, 0, 0])
        self.assertEqual(waveform.levels([], points=3), [0, 0, 0])  # silence or nothing read
        self.assertEqual(len(waveform.levels([-3.0], points=5)), 5)  # padded

    def test_parse(self):
        text = "frame:0\nlavfi.astats.Overall.RMS_level=-20.5\nframe:1\nlavfi.astats.Overall.RMS_level=-inf\n"
        self.assertEqual(waveform._parse_rms(text), [-20.5, -math.inf])


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class WaveformTest(unittest.TestCase):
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
        # 3 s loud, then 3 s much quieter: the waveform must show the step
        subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=6",
                        "-af", "volume='if(lt(t,3),1,0.05)':eval=frame", "-metadata", "title=Step", str(cls.file)], check=True)  # fmt: skip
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
        w = waveform.compute(self.file, 6.0)
        points = w["points"]
        self.assertEqual(len(points), waveform.POINTS)
        loud, quiet = points[100:400], points[600:900]
        self.assertGreater(min(loud), 240)
        self.assertLess(max(quiet), 255 - 20 * 255 / waveform.RANGE_DB)  # 0.05 is -26 dB
        self.assertIsNone(waveform.compute(self.file.with_name("missing.flac"), 6.0))
        self.assertIsNone(waveform.compute(self.file, 0))

    def test_2_endpoint_and_cache(self):
        with urllib.request.urlopen(f"{self.base}/api/tracks/{self.track_id}/waveform") as r:
            data = json.loads(r.read())
        self.assertEqual(len(data["points"]), waveform.POINTS)
        self.assertAlmostEqual(data["duration"], 6.0, delta=0.1)
        cached = list(waveform.cache_dir().glob("*.json"))
        self.assertEqual(len(cached), 1)
        self.assertEqual(json.loads(cached[0].read_text()), data)
        for bad in (999999, "x"):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(f"{self.base}/api/tracks/{bad}/waveform")
            self.assertEqual(ctx.exception.code, 404)

    def test_3_prune(self):
        waveform.get(self.file, 6.0)
        self.assertEqual(waveform.prune(limit_mb=1), 0)  # under the limit: kept
        self.assertEqual(waveform.prune(limit_mb=0), 1)
        self.assertEqual(list(waveform.cache_dir().glob("*.json")), [])


if __name__ == "__main__":
    unittest.main()
