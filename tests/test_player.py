"""Player engine against the fake renderer: gapless chaining with SetNext, server-side advance without it, commands.

Needs ffmpeg and the fake renderer's dependency (aiohttp, from requirements.txt); skipped otherwise.
"""

import http.server
import importlib.util
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

from server import config, database, player, renderers, scanner
from server.handler import Handler

ROOT = Path(__file__).resolve().parent.parent
FFMPEG = shutil.which("ffmpeg")
HAS_AIOHTTP = importlib.util.find_spec("aiohttp") is not None


def wait_until(pred, timeout=30.0):
    end = time.time() + timeout
    while time.time() < end:
        if pred():
            return True
        time.sleep(0.25)
    return False


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
@unittest.skipUnless(HAS_AIOHTTP, "aiohttp needed for the fake renderer (pip install -r requirements.txt)")
class PlayerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.HTTP_PORT, config.PUBLIC_HOST, config.RENDERER_FILTER, renderers.SETTINGS_FILE)
        config.MUSIC_DIR, config.ART_DIR = root / "music", root / "art"
        config.ART_DIR.mkdir()
        renderers.SETTINGS_FILE = root / "settings.json"
        database.connect(root / "library.db")
        album = config.MUSIC_DIR / "Test Artist - Three Tones"
        album.mkdir(parents=True)
        for n in (1, 2, 3):
            subprocess.run(
                [FFMPEG, "-v", "error", "-f", "lavfi", "-i", f"sine=frequency={300 * n}:duration=3",
                 "-metadata", f"title=Tone {n}", "-metadata", "artist=Test Artist", "-metadata", "album=Three Tones",
                 "-metadata", f"track={n}", str(album / f"0{n}.flac")],
                check=True,
            )  # fmt: skip
        scanner.scan(config.MUSIC_DIR)
        cls.album_id = database.list_albums()[0]["id"]

        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        config.HTTP_PORT, config.PUBLIC_HOST = cls.httpd.server_address[1], "127.0.0.1"
        config.RENDERER_FILTER = ""  # the fake renderer is not a Cambridge device
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        config.MUSIC_DIR, config.ART_DIR, config.HTTP_PORT, config.PUBLIC_HOST, config.RENDERER_FILTER, renderers.SETTINGS_FILE = cls.saved
        cls.tmp.cleanup()

    def start_fake(self, port, set_next=True):
        args = [sys.executable, str(ROOT / "tests/fake_renderer.py"), "--port", str(port), "--track-seconds", "3"]
        if not set_next:
            args.append("--no-set-next")
        proc = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.addCleanup(lambda: (proc.terminate(), proc.wait(timeout=10)))
        loc = f"http://127.0.0.1:{port}/description.xml"
        dev = None
        end = time.time() + 10
        while dev is None and time.time() < end:
            time.sleep(0.3)
            dev = renderers.add_location(loc, force=True)
        self.assertIsNotNone(dev, "fake renderer not found")
        return dev

    def play_through(self, port, set_next):
        dev = self.start_fake(port, set_next)
        pl = player.Player()
        pl.select(dev.udn)
        seen = []

        def track_index():
            s = pl.state()
            if s["track"] and (not seen or seen[-1] != s["index"]):
                seen.append(s["index"])
            return s["index"] == 2 and s["transport"] == "STOPPED"

        self.assertTrue(wait_until(lambda: (pl.play_album(self.album_id, 0), True)[1]))
        self.assertTrue(wait_until(track_index, timeout=40), f"stuck at {pl.state()}")
        self.assertEqual(seen, [0, 1, 2])
        return pl

    def test_gapless_with_set_next(self):
        pl = self.play_through(9410, set_next=True)
        self.assertEqual(pl.next_queued, 2)  # tracks 2 and 3 were queued on the renderer
        self.assertEqual(pl.state()["track"]["title"], "Tone 3")

    def test_server_advances_without_set_next(self):
        self.play_through(9420, set_next=False)

    def test_commands_and_state(self):
        dev = self.start_fake(9430)
        pl = player.Player()
        state = pl.select(dev.udn)
        self.assertEqual(state["renderer"]["udn"], dev.udn)
        s = pl.play_album(self.album_id, 1)
        self.assertEqual((s["index"], s["track"]["title"], s["has_previous"], s["has_next"]), (1, "Tone 2", True, True))
        self.assertEqual(pl.pause()["transport"], "PAUSED_PLAYBACK")
        self.assertEqual(pl.resume()["transport"], "PLAYING")
        self.assertEqual(pl.next()["track"]["title"], "Tone 3")
        self.assertEqual(pl.stop()["transport"], "STOPPED")
        self.assertEqual(pl.state()["volume"], 30)
        self.assertEqual(renderers.load_settings()["renderer_udn"], dev.udn)  # remembered for the next start


if __name__ == "__main__":
    unittest.main()
