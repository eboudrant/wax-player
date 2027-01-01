"""Waveform seek bar: loudness of the track computed with ffmpeg, cached, pruned, served at /api/tracks/<id>/waveform."""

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
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from server import config, database, media, renderers, scanner, waveform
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


class SoonTest(unittest.TestCase):
    """The tracks whose files a client fetches, with an outline that waits for the test."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.go, self.made, self.most, self.now = threading.Semaphore(0), [], 0, 0
        for what in (
            mock.patch.object(config, "DATA_DIR", self.root),
            mock.patch.object(waveform, "compute", self.compute),
            mock.patch.object(config, "WAVEFORM", True),
        ):
            what.start()
            self.addCleanup(what.stop)
        self.addCleanup(self.rest)

    def compute(self, path, duration):
        self.now += 1
        self.most = max(self.most, self.now)
        self.go.acquire(timeout=10)
        self.now -= 1
        self.made.append(path.name)
        return None if "bad" in path.name else {"duration": duration, "points": [1]}

    def file(self, name):
        f = self.root / name
        f.write_bytes(name.encode())
        return f

    def until(self, what):
        for _ in range(1000):
            if what():
                return
            time.sleep(0.01)
        self.fail("it did not come to that")

    def rest(self):
        self.go.release(100)
        self.until(lambda: waveform._soon_now is None)
        waveform._cannot.clear()

    def test_a_whole_album_one_at_a_time_and_each_once(self):
        tracks = [self.file(f"{n}.flac") for n in range(4)]
        for _ in range(3):  # a request again and again: ranges, or after "not ready"
            for f in tracks:
                waveform.soon(f, 60)
        self.until(lambda: self.now)
        waveform.soon(tracks[0], 60)
        self.assertEqual([p for p, *_ in waveform._soon.values()], tracks[1:], "the one being made does not wait once more")
        self.assertTrue(waveform._compute.acquire(timeout=1), "a place is free for what plays")
        waveform._compute.release()
        self.go.release(4)
        self.until(lambda: waveform._soon_now is None)
        self.assertEqual((self.made, self.most), ([f.name for f in tracks], 1))
        self.assertEqual(len(list(waveform.cache_dir().glob("*.json"))), 4)
        waveform.soon(tracks[0], 60)
        self.assertIsNone(waveform._soon_now, "it is there already")
        self.assertEqual(waveform.get(tracks[0], 60), {"duration": 60, "points": [1]})

    def test_home_before_outside(self):
        names = ["first.flac", "away1.flac", "away2.flac", "home.flac"]
        first, away1, away2, home = (self.file(n) for n in names)
        waveform.soon(first, 60)
        self.until(lambda: self.now)
        waveform.soon(away1, 60, True)
        waveform.soon(away2, 60, True)
        waveform.soon(home, 60)
        waveform.soon(away2, 60)  # home wants this one too
        waveform.soon(home, 60, True)  # and stays home's
        self.go.release(4)
        self.until(lambda: waveform._soon_now is None)
        self.assertEqual(self.made, ["first.flac", "away2.flac", "home.flac", "away1.flac"])

    def test_what_has_none_is_tried_once(self):
        bad = self.file("bad.flac")
        self.go.release(2)
        for _ in range(3):
            waveform.soon(bad, 60)
            self.until(lambda: waveform._soon_now is None)
        self.assertEqual(self.made, ["bad.flac"])

    def test_home_does_not_wait_while_outside_has_its_turn(self):
        self.assertTrue(waveform._away.acquire(blocking=False))  # somebody outside asks for one outline after the other
        self.go.release(2)
        waveform.soon(self.file("away.flac"), 60, True)
        self.until(lambda: waveform._soon_now == "")
        waveform.soon(self.file("home.flac"), 60)
        self.until(lambda: self.made)
        self.assertEqual(self.made, ["home.flac"])
        waveform._away.release()
        self.until(lambda: waveform._soon_now is None)
        self.assertEqual(self.made, ["home.flac", "away.flac"])
        self.assertTrue(waveform._away.acquire(blocking=False), "the turn is given back")
        waveform._away.release()

    def test_what_went_wrong_once_is_tried_again_and_the_next_one_is_made(self):
        first, gone, last = (self.file(n) for n in ("first.flac", "gone_bad.flac", "last.flac"))
        self.go.release(5)
        for error in (OSError("disk full"), ValueError("something else")):
            with mock.patch.object(waveform, "get", side_effect=error), mock.patch("builtins.print") as said:
                waveform.soon(first, 60, True)
                self.until(lambda: waveform._soon_now is None)
            said.assert_called_once()
        with mock.patch.object(waveform, "get", side_effect=lambda *_: gone.unlink()):  # a share that went meanwhile
            waveform.soon(gone, 60)
            self.until(lambda: waveform._soon_now is None)
        self.assertEqual(waveform._cannot, set())
        waveform.soon(first, 60, True)
        waveform.soon(last, 60)
        self.until(lambda: waveform._soon_now is None)
        self.assertEqual(sorted(self.made), ["first.flac", "last.flac"])

    def test_so_many_wait_and_no_more(self):
        with mock.patch.object(waveform, "MOST_SOON", 2):
            waveform.soon(self.file("now.flac"), 60)
            self.until(lambda: self.now)
            for n in range(4):
                waveform.soon(self.file(f"away{n}.flac"), 60, True)
            waveform.soon(self.file("home.flac"), 60)
        self.assertEqual([p.name for p, *_ in waveform._soon.values()], ["away0.flac", "away1.flac", "home.flac"])

    def test_not_when_it_is_off_nor_without_a_thread(self):
        f = self.file("a.flac")
        with mock.patch.object(config, "WAVEFORM", False):
            waveform.soon(f, 60)
        waveform.soon(f.with_name("gone.flac"), 60)
        with mock.patch.object(threading.Thread, "start", side_effect=RuntimeError("can't start new thread")):
            waveform.soon(f, 60)
        self.assertEqual((waveform._soon_now, waveform._soon), (None, {}))


class CacheTest(unittest.TestCase):
    """What is kept, and what goes when there is too much of it."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for what in (mock.patch.object(config, "DATA_DIR", self.root),):
            what.start()
            self.addCleanup(what.stop)

    def test_a_file_that_is_not_there_has_no_outline_and_nothing_is_made(self):
        make = mock.Mock()
        self.assertIsNone(waveform.file_key(self.root / "gone.flac", "1"))
        self.assertIsNone(waveform.cached(waveform.cache_dir(), None, make))
        with mock.patch.object(waveform, "compute") as compute:
            self.assertIsNone(waveform.get(self.root / "gone.flac", 60))
        make.assert_not_called()
        compute.assert_not_called()

    def test_a_cache_that_is_damaged_is_made_again_and_nothing_is_kept_of_none(self):
        folder, after = self.root / "c", mock.Mock()
        self.assertIsNone(waveform.cached(folder, "k", lambda: None, after))
        self.assertFalse(folder.exists())
        after.assert_not_called()
        self.assertEqual(waveform.cached(folder, "k", lambda: {"n": 1}, after), {"n": 1})
        (folder / "k.json").write_text("half {")
        self.assertEqual(waveform.cached(folder, "k", lambda: {"n": 2}, after), {"n": 2})
        self.assertEqual((json.loads((folder / "k.json").read_text()), after.call_count, [p.name for p in folder.iterdir()]), ({"n": 2}, 2, ["k.json"]))

    def test_the_next_track_is_made_ahead_only_when_outlines_are_on(self):
        with mock.patch.object(waveform.threading, "Thread") as thread:
            with mock.patch.object(config, "WAVEFORM", True):
                waveform.prefetch(None, 60)
                thread.assert_not_called()
                waveform.prefetch(Path("a"), 60, True)
            thread.assert_called_once_with(target=waveform.get, args=(Path("a"), 60, True), name="waveform", daemon=True)
            thread.return_value.start.assert_called_once_with()
            with mock.patch.object(config, "WAVEFORM", False):
                waveform.prefetch(Path("a"), 60)
            self.assertEqual(thread.call_count, 1)

    def test_the_least_recently_used_go_down_to_four_fifths(self):
        for n in range(10):
            f = self.root / f"{n}.json"
            f.write_bytes(bytes(200_000))
            os.utime(f, (n, n))
        self.assertEqual(waveform.prune_folder(self.root, 2), 0)
        self.assertEqual(waveform.prune_folder(self.root, 1), 6)
        self.assertEqual(sorted(p.name for p in self.root.iterdir()), ["6.json", "7.json", "8.json", "9.json"])
        real = Path.unlink

        def unlink(p, **kw):
            if p.name == "6.json":
                raise OSError("busy")
            real(p, **kw)

        with mock.patch.object(Path, "unlink", unlink):
            self.assertEqual(waveform.prune_folder(self.root, 0), 3, "one that cannot go does not stop the others")
        self.assertEqual([p.name for p in self.root.iterdir()], ["6.json"])
        with mock.patch.object(Path, "glob", side_effect=OSError("share gone")):
            self.assertEqual(waveform.prune_folder(self.root, 0), 0)

    def test_many_that_have_none_are_forgotten_rather_than_kept_for_ever(self):
        self.addCleanup(waveform._cannot.clear)
        waveform._cannot.update(str(n) for n in range(1000))
        f = self.root / "a.flac"
        f.write_bytes(b"x")
        with mock.patch.object(config, "WAVEFORM", True), mock.patch.object(waveform, "get", return_value=None):
            waveform.soon(f, 60)
            for _ in range(500):
                if waveform._soon_now is None:
                    break
                time.sleep(0.01)
        self.assertEqual(waveform._cannot, {waveform._key(f)})


class LevelsTest(unittest.TestCase):
    def test_scaled_to_the_loudest_slice(self):
        self.assertEqual(waveform.levels([-10.0, -10.0 - waveform.RANGE_DB / 2, -80.0, -math.inf], points=4), [255, 128, 0, 0])
        self.assertEqual(waveform.levels([], points=3), [0, 0, 0])  # silence or nothing read
        self.assertEqual(len(waveform.levels([-3.0], points=5)), 5)  # padded

    def test_parse(self):
        text = "frame:0\nlavfi.astats.Overall.RMS_level=-20.5\nframe:1\nlavfi.astats.Overall.RMS_level=-inf\n"
        self.assertEqual(media._outline_in(text), [-20.5, -math.inf])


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
