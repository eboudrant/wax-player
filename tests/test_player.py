"""Player engine against the fake renderer: gapless chaining with SetNext, server-side advance without it, commands.

Needs ffmpeg and the fake renderer's dependency (aiohttp, from requirements.txt); skipped otherwise.
"""

import http.server
import importlib.util
import json
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import unittest.mock
from pathlib import Path

from ports import free_port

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
    apart = True  # each test stands alone: tools/run_tests.py deals them out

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

    def start_fake(self, set_next=True):
        port = free_port()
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

    def play_through(self, set_next):
        dev = self.start_fake(set_next)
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
        pl = self.play_through(set_next=True)
        self.assertIsNone(pl.next_queued)  # end of the queue: nothing left queued on the renderer
        self.assertEqual(pl.state()["track"]["title"], "Tone 3")

    def test_server_advances_without_set_next(self):
        self.play_through(set_next=False)

    def tracks(self):
        album = database.get_album(self.album_id)
        return [t["id"] for t in album["tracks"]]  # Tone 1, Tone 2, Tone 3

    def test_queue_editing_without_a_renderer(self):
        t1, t2, t3 = self.tracks()
        pl = player.Player()
        pl.add([t1, t2], "end")
        pl.add([t3], "next")  # nothing playing: "next" means at the front of what is left, i.e. the end
        self.assertEqual([e.track for e in pl.queue], [t1, t2, t3])
        pl.index = 0  # pretend Tone 1 plays
        pl.add([t3], "next")
        self.assertEqual([e.track for e in pl.queue], [t1, t3, t2, t3])
        pl.move(3, 1)  # last Tone 3 up to right after the current track
        self.assertEqual([e.track for e in pl.queue], [t1, t3, t3, t2])
        pl.move(0, 2)  # moving the current track keeps it current
        self.assertEqual((pl.index, pl.queue[pl.index].track), (2, t1))
        pl.remove(0)  # removing before the current track shifts the index
        self.assertEqual((pl.index, pl.queue[pl.index].track), (1, t1))
        with self.assertRaises(player.UpnpError):
            pl.remove(1)  # the playing track cannot be removed
        pl.clear_upcoming()
        self.assertEqual([e.track for e in pl.queue], [t3, t1])
        view = pl.queue_view()
        self.assertEqual([(i["title"], i["current"]) for i in view["items"]], [("Tone 3", False), ("Tone 1", True)])
        self.assertEqual(len({e.entry for e in pl.queue}), 2)  # entries keep their own ids

    def test_queue_survives_a_restart(self):
        t1, t2, t3 = self.tracks()
        qfile = Path(self.tmp.name) / "queue.json"
        pl = player.Player(queue_file=qfile)
        pl.add([t1, t2, t3, t1])
        pl.index = 2
        pl._save_queue()
        saved = json.loads(qfile.read_text())
        self.assertEqual(saved["index"], 2)
        self.assertTrue(all(p.endswith(".flac") for p in saved["paths"]))  # paths, not ids: survives a rebuilt library

        restored = player.Player(queue_file=qfile)
        self.assertEqual(([e.track for e in restored.queue], restored.index), ([t1, t2, t3, t1], 2))
        self.assertEqual(restored.state()["transport"], "NO_MEDIA_PRESENT")  # restored paused: nothing starts by itself

        saved["paths"][1] = "Gone Artist - Gone Album/01.flac"  # a track no longer in the library is skipped
        qfile.write_text(json.dumps(saved))
        restored = player.Player(queue_file=qfile)
        self.assertEqual(([e.track for e in restored.queue], restored.index), ([t1, t3, t1], 1))
        self.assertEqual(player.Player().queue, [])  # without a file nothing is restored (tests stay independent)

    def test_play_next_is_followed_gaplessly(self):
        t1, t2, t3 = self.tracks()
        dev = self.start_fake()
        pl = player.Player()
        pl.select(dev.udn)
        pl.play_tracks([t1, t2])
        wait_until(lambda: pl.next_queued is not None)  # Tone 2 queued on the renderer
        pl.add([t3], "next")  # Tone 3 must now come before Tone 2: SetNext is sent again
        played = []

        def follow():
            s = pl.state()
            if s["track"] and (not played or played[-1] != s["track"]["title"]):
                played.append(s["track"]["title"])
            return s["index"] == 2 and s["transport"] == "STOPPED"

        self.assertTrue(wait_until(follow, timeout=40), f"stuck at {pl.state()}")
        self.assertEqual(played, ["Tone 1", "Tone 3", "Tone 2"])

    def test_commands_and_state(self):
        dev = self.start_fake()
        pl = player.Player()
        state = pl.select(dev.udn)
        self.assertEqual(state["renderer"]["udn"], dev.udn)
        s = pl.play_album(self.album_id, track_id=self.tracks()[1])  # e.g. a search result: start at that track
        self.assertEqual((s["index"], s["track"]["title"], s["has_previous"], s["has_next"]), (1, "Tone 2", True, True))
        self.assertEqual(pl.pause()["transport"], "PAUSED_PLAYBACK")
        self.assertEqual(pl.resume()["transport"], "PLAYING")
        self.assertEqual(pl.next()["track"]["title"], "Tone 3")
        self.assertEqual(pl.stop()["transport"], "STOPPED")
        self.assertEqual(pl.state()["volume"], 30)
        self.assertEqual(renderers.load_settings()["renderer_udn"], dev.udn)  # remembered for the next start

    def test_an_answer_asked_for_before_a_command_is_dropped(self):
        """The background thread asks, Resume is tapped, then the older answer comes: "paused" stayed on the page while it played."""
        dev = self.start_fake()
        pl = player.Player()
        pl.select(dev.udn)
        pl.play_album(self.album_id)
        for before, command, after in (("pause", "resume", "PLAYING"), ("resume", "pause", "PAUSED_PLAYBACK"), ("resume", "stop", "STOPPED")):
            getattr(pl, before)()
            asked, go = threading.Event(), threading.Event()
            call = pl.device.call

            def held(service, action, *args, call=call, asked=asked, go=go, **kw):
                answer = call(service, action, *args, **kw)
                if action == "GetTransportInfo" and threading.current_thread().name == "older":
                    asked.set()
                    go.wait(10)
                return answer

            with unittest.mock.patch.object(pl.device, "call", held):
                older = threading.Thread(target=pl._poll, name="older")
                older.start()
                self.assertTrue(asked.wait(10))
                self.assertEqual(getattr(pl, command)()["transport"], after)
                go.set()
                older.join(10)
                self.assertEqual(pl.transport, after, f"{command}, then an older answer")


if __name__ == "__main__":
    unittest.main()
