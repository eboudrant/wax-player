"""Visualizer spectrum: computed with ffmpeg, cached, pruned, served at /api/tracks/<id>/spectrum."""

import http.server
import json
import shutil
import subprocess
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from server import config, database, renderers, scanner, spectrum
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class SpectrumTest(unittest.TestCase):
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
        # 1 kHz for 4 s: one band lights up
        subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=1000:duration=4", "-metadata", "title=Tone",
                        str(cls.file)], check=True)  # fmt: skip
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
        fps, bands, frames, data = spectrum.decode(spectrum.compute(self.file, 4.0))
        self.assertEqual((bands, frames), (spectrum.BANDS, 40))
        self.assertAlmostEqual(fps, 10.0, places=3)
        middle = data[20 * bands : 21 * bands]
        loudest = max(range(bands), key=lambda b: middle[b])
        # 1 kHz on a log scale from 30 Hz to 16 kHz: about 56% of the way up
        self.assertIn(loudest, range(15, 21), list(middle))
        self.assertLess(middle[2], middle[loudest] / 2)  # the bass stays quiet
        self.assertIsNone(spectrum.compute(self.file.with_name("missing.flac"), 4.0))

    def test_2_frames_for_long_tracks(self):
        self.assertEqual(spectrum.frames_for(300)[0], 3000)
        frames, fps = spectrum.frames_for(6 * 3600)  # a six-hour mix
        self.assertEqual(frames, spectrum.MAX_FRAMES)
        self.assertAlmostEqual(frames / fps, 6 * 3600)

    def test_3_endpoint_and_cache(self):
        with urllib.request.urlopen(f"{self.base}/api/tracks/{self.track_id}/spectrum") as r:
            blob = r.read()
            self.assertEqual(r.headers["Content-Type"], "application/octet-stream")
        self.assertEqual(spectrum.decode(blob)[1:3], (spectrum.BANDS, 40))
        cached = list(spectrum.cache_dir().glob("*.bin"))
        self.assertEqual(len(cached), 1)
        self.assertEqual(cached[0].read_bytes(), blob)
        for bad in (999999, "x"):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(f"{self.base}/api/tracks/{bad}/spectrum")
            self.assertEqual(ctx.exception.code, 404)

    def test_4_prune(self):
        spectrum.get(self.file, 4.0)
        self.assertEqual(spectrum.prune(limit_mb=1), 0)  # under the limit: kept
        self.assertEqual(spectrum.prune(limit_mb=0), 1)
        self.assertEqual(list(spectrum.cache_dir().glob("*.bin")), [])

    def test_5_decode_refuses_garbage(self):
        for blob in (b"", b"WXS1", json.dumps({"a": 1}).encode()):
            with self.assertRaises(ValueError):
                spectrum.decode(blob)


if __name__ == "__main__":
    unittest.main()
