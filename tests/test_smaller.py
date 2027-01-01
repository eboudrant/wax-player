"""The smaller copies of music for a client that keeps it (server/smaller.py)."""

import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import database, files, smaller
from tests import test_files

FFMPEG = shutil.which("ffmpeg")


class SizeTest(unittest.TestCase):
    def test_only_for_what_is_large(self):
        with mock.patch.object(shutil, "which", return_value="/ffmpeg"):
            self.assertEqual(smaller.size("flac", 100, 60_000_000), 3_229_000)
            self.assertEqual(smaller.size("pcm_s16be", 100, 17_640_000), 3_229_000)
            for codec, duration, size in (("mp3", 100, 60_000_000), (None, 100, 60_000_000), ("flac", 0, 60_000_000), ("flac", 100, 3_500_000)):
                self.assertEqual(smaller.size(codec, duration, size), 0, (codec, duration, size))
        with mock.patch.object(shutil, "which", return_value=None):
            self.assertEqual(smaller.size("flac", 100, 60_000_000), 0, "without ffmpeg")

    def test_the_rate(self):
        for rate, copy in ((44_100, 44_100), (48_000, 48_000), (88_200, 44_100), (96_000, 48_000), (192_000, 48_000), (32_000, 32_000), (None, 44_100)):
            self.assertEqual(smaller._rate(rate), copy)


class MakingTest(unittest.TestCase):
    """What can go wrong while a copy is made or tidied, without ffmpeg."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.dir, self.source = root / "smaller", root / "a.flac"
        self.dir.mkdir()
        self.source.write_bytes(b"x" * 100)
        st = self.source.stat()
        self.version = files.version(st.st_size, st.st_mtime)
        for what in (mock.patch.object(smaller, "DIR", self.dir), mock.patch.object(smaller, "SPARE", 0), mock.patch.object(smaller, "_sweep_later")):
            what.start()
            self.addCleanup(what.stop)

    def made(self, run):
        with mock.patch.object(subprocess, "run", run), self.assertLogs(smaller.log, "WARNING") as log:
            self.assertIsNone(smaller._make(self.source, self.version, 44_100, self.dir / "a.m4a"))
        self.assertEqual(list(self.dir.iterdir()), [], "no copy and no half one")
        return log.output[0]

    def test_ffmpeg_that_takes_too_long_leaves_nothing(self):
        def slow(command, **kw):
            Path(command[-1]).write_bytes(b"half")
            raise subprocess.TimeoutExpired(command, 1800)

        self.assertIn("takes too long", self.made(slow))

    def test_a_music_file_that_changed_meanwhile_gives_no_copy(self):
        def run(command, **kw):
            Path(command[-1]).write_bytes(b"whole")
            os.utime(self.source, (5, 5))
            return mock.Mock(returncode=0, stderr=b"")

        self.assertIn("the file changed", self.made(run))

    def test_the_child_goes_on_when_its_priority_cannot_be_lowered(self):
        with mock.patch.object(os, "nice", side_effect=OSError) as nice:
            smaller._nice()
        nice.assert_called_once_with(19)

    def test_a_folder_that_cannot_be_looked_at_is_left_as_it_is(self):
        old = self.dir / "old.m4a"
        old.write_bytes(b"1")
        os.utime(old, (1, 1))
        os.symlink(self.dir / "nowhere", self.dir / "gone.m4a")  # one that went just now
        smaller.sweep()
        self.assertTrue(old.exists())

    def test_a_copy_that_is_asked_for_while_it_is_tidied_stays(self):
        old = self.dir / "old.m4a"
        old.write_bytes(b"1")
        os.utime(old, (1, 1))

        class Asked:
            def __enter__(self):
                os.utime(old)  # it is sent again, just before the sweep takes the lock

            def __exit__(self, *_):
                return False

        with mock.patch.object(smaller, "_lock", Asked()):
            smaller.sweep()
        self.assertTrue(old.exists())

    def test_the_tidying_stops_once_no_copy_is_left(self):
        with mock.patch.object(smaller, "_sweep_later") as later:
            smaller._sweep_again()
            later.assert_not_called()
            (self.dir / "a.mp3").write_bytes(b"1")
            smaller._sweep_again()
            later.assert_called_once_with()


class Copies(test_files.Served):
    """The server of test_files, with a real sound."""

    def setUp(self):
        super().setUp()
        self.dir = self.file.parent / "smaller"
        for what in (mock.patch.object(smaller, "DIR", self.dir), mock.patch.object(smaller, "SPARE", 0)):
            what.start()
            self.addCleanup(what.stop)

    def sound(self, seconds=2.0, rate=44_100, more=(), to=None):
        to = to or self.file
        tone = f"aevalsrc=0.4*sin(2*PI*441*t)|0.4*sin(2*PI*331*t):s={rate}:d=20"
        end = int(seconds * rate) + 789  # nothing that fits into the encoder's pieces
        how = ["-af", f"atrim=end_sample={end}", *more]
        subprocess.run([FFMPEG, "-y", "-v", "error", "-f", "lavfi", "-i", tone, *how, "-c:a", "pcm_s24le", "-f", "wav", str(to)], check=True)
        st = to.stat()
        c = database.conn()
        c.execute("UPDATE tracks SET codec = 'pcm_s24le', sample_rate = ?, duration = ?, size = ?, mtime = ?", (rate, seconds, st.st_size, st.st_mtime))
        c.commit()
        return end

    def small(self, **headers):
        return self.ask("/api/files/1.m4a?small=1", **headers)


@unittest.skipUnless(FFMPEG, "ffmpeg")
class SmallerTest(Copies):
    def music(self, body: bytes) -> tuple[int, int]:
        """What a player goes by (the edit list): samples that the encoder put before the music, and samples of music. An older
        ffmpeg does not go by it when it reads, so it is read here."""
        at = body.index(b"elst") + 4
        version, count = body[at], int.from_bytes(body[at + 4 : at + 8])
        self.assertEqual((version, count), (0, 1))
        return int.from_bytes(body[at + 12 : at + 16]), int.from_bytes(body[at + 8 : at + 12])

    def test_a_copy_as_long_as_the_music(self):
        end = self.sound()
        r, body = self.small()
        self.assertEqual((r.status, r.headers["Content-Type"]), (200, "audio/mp4"))
        self.assertLess(len(body), self.file.stat().st_size * 0.5)
        self.assertEqual(self.music(body), (1024, end), "to the sample: no gap between two tracks")
        track = json.loads(self.ask("/api/catalog")[1])["albums"][0]["tracks"][0]
        self.assertEqual(r.headers["ETag"].strip('"').split(".")[0], track["version"], "the client knows it by the file's version")
        self.assertGreater(track["small"], len(body) * 0.5)

    def test_a_high_rate_becomes_a_usual_one(self):
        end = self.sound(rate=96_000)
        before, music = self.music(self.small()[1])
        self.assertEqual(before, 1024)
        self.assertAlmostEqual(music, end / 2, delta=1)

    def test_it_goes_on_from_where_it_was_cut_also_when_it_is_made_again(self):
        self.sound()
        r, body = self.small()
        tag = r.headers["ETag"]
        shutil.rmtree(self.dir)
        r, rest = self.small(Range="bytes=5000-", If_Match=tag.split(".")[0] + '"', If_Range=tag)
        self.assertEqual((r.status, rest), (206, body[5000:]))
        r, whole = self.small(Range="bytes=5000-", If_Range='"another"')
        self.assertEqual((r.status, whole), (200, body))

    def test_the_outline_is_made_meanwhile(self):
        self.sound()
        seen = []
        with mock.patch.object(smaller, "get", side_effect=lambda *_: seen.append(self.outline.call_count) or (_ for _ in ()).throw(TimeoutError)):
            self.assertEqual(self.small()[0].status, 503)
        self.assertEqual(seen, [1], "asked for before the copy is there")
        self.outline.assert_called_once_with(self.file, 2.0, False)
        self.outline.reset_mock()
        self.assertEqual(self.small()[0].status, 200)
        self.outline.assert_called_once()  # not once more for the copy: `soon` sees to it that it is made once

    def test_a_file_that_changed(self):
        self.sound()
        with mock.patch.object(smaller, "get") as made:
            self.assertEqual(self.small(If_Match='"old"')[0].status, 412)
        made.assert_not_called()

    def test_one_that_has_none(self):
        self.sound()
        self.file.rename(self.file.with_suffix(".away"))
        self.assertEqual(self.small()[0].status, 404, "a disk that is unplugged is another matter")
        self.file.with_suffix(".away").rename(self.file)
        database.conn().execute("UPDATE tracks SET codec = 'mp3'")
        self.assertEqual(self.small()[0].status, 410)

    def test_a_file_that_ffmpeg_cannot_read(self):
        self.sound()
        self.file.write_bytes(b"x" * self.file.stat().st_size)
        with self.assertLogs(smaller.log, "WARNING"):
            self.assertEqual(self.small()[0].status, 410, "the client then asks for the file itself")
        self.assertEqual(list(self.dir.iterdir()), [])

    def test_asked_twice_it_is_made_once_and_a_long_one_is_asked_for_again(self):
        self.sound()
        go, runs, real = threading.Event(), [], smaller._make

        def slow(*args):
            runs.append(1)
            go.wait(10)
            return real(*args)

        with mock.patch.object(smaller, "_make", slow), mock.patch.object(smaller, "WAIT", 0.05):
            for _ in range(2):
                r, body = self.small()
                self.assertEqual((r.status, body, r.headers["Retry-After"]), (503, b"", "5"))
            go.set()
            with mock.patch.object(smaller, "WAIT", 20):
                self.assertEqual(self.small()[0].status, 200)
        self.assertEqual(runs, [1])

    def test_a_whole_album_from_outside_leaves_a_place_for_home(self):
        go, home = threading.Event(), Path("/home")
        with (
            mock.patch.object(smaller, "_make", lambda source, *_: source if source == home else go.wait(10) and None),
            mock.patch.object(smaller, "WAIT", 0.05),
        ):
            for n in range(4):
                with self.assertRaises(TimeoutError):
                    smaller.get(Path(f"/away{n}"), "v", outside=True)
            with mock.patch.object(smaller, "WAIT", 5):
                self.assertEqual(smaller.get(home, "v"), home)
            jobs = list(smaller._making.values())
            go.set()
            for job in jobs:
                job.result(5)

    def test_asking_again_from_outside_keeps_its_place_in_their_queue(self):
        go = threading.Event()
        with mock.patch.object(smaller, "_make", lambda *_: go.wait(10) and None), mock.patch.object(smaller, "WAIT", 0.05):
            for _ in range(2):
                with self.assertRaises(TimeoutError):
                    smaller.get(Path("/away"), "v", outside=True, whose="kim")
            self.assertEqual(list(smaller._away.values()), ["kim"])
            job = next(iter(smaller._making.values()))
            go.set()
            job.result(5)

    def test_home_goes_past_the_queue_of_the_others(self):
        go, last = threading.Event(), Path("/away3")
        with (
            mock.patch.object(smaller, "_make", lambda source, *_: source if source == last else go.wait(10) and None),
            mock.patch.object(smaller, "WAIT", 0.05),
        ):
            for n in range(4):
                with self.assertRaises(TimeoutError):
                    smaller.get(Path(f"/away{n}"), "v", outside=True)
            with mock.patch.object(smaller, "WAIT", 5):
                self.assertEqual(smaller.get(last, "v"), last, "the last one in their queue")
            with mock.patch.object(smaller, "MOST_AWAY", 3), mock.patch.object(threading, "Thread") as thread, self.assertRaises(TimeoutError):
                smaller.get(Path("/one-more"), "v", outside=True)
            thread.assert_not_called()
            jobs = list(smaller._making.values())
            go.set()
            for job in jobs:
                job.result(5)
        for _ in range(100):
            if not smaller._away and not smaller._away_now:
                break
            time.sleep(0.02)
        self.assertEqual((smaller._away, smaller._away_now), ({}, False))

    def test_the_turn_is_given_back_before_the_answer(self):
        seen = []

        class Job(smaller.Future):
            def set_exception(self, e):
                seen.append((set(smaller._away), smaller._away_now))
                super().set_exception(e)

        def broken(*_):
            raise OSError("no")

        with mock.patch.object(smaller, "Future", Job), mock.patch.object(smaller, "_make", broken), self.assertRaises(OSError):
            smaller.get(Path("/x"), "v", outside=True)
        self.assertEqual(seen, [(set(), False)], "whoever asks again at once has a mark of its own")

    def test_a_client_is_told_before_a_proxy_ends_its_line(self):
        self.assertLess(smaller.WAIT, 60)

    def test_copies_leave(self):
        self.dir.mkdir()
        for name, age in (("old", smaller.KEEP + 9), ("b", 60), ("a", 5)):
            f = self.dir / f"{name}.m4a"
            f.write_bytes(b"1234")
            os.utime(f, (time.time() - age,) * 2)
        smaller.sweep()
        self.assertEqual({f.stem for f in self.dir.iterdir()}, {"a", "b"})
        with mock.patch.object(smaller, "MOST", 5):
            smaller.sweep()
        self.assertEqual({f.stem for f in self.dir.iterdir()}, {"a"})

    def test_what_the_last_run_left(self):
        self.dir.mkdir()
        (self.dir / "half.part").write_bytes(b"1")
        (self.dir / "whole.m4a").write_bytes(b"1")
        smaller.start()
        self.assertEqual([f.name for f in self.dir.iterdir()], ["whole.m4a"])

    def test_the_server_can_stop_meanwhile(self):
        code = (
            "import time; from pathlib import Path; from server import smaller; smaller._make = lambda *a: time.sleep(60); smaller.WAIT = 0.01\n"
            "for i in range(6):\n try: smaller.get(Path(f'/{i}'), 'v')\n except TimeoutError: pass"
        )
        with tempfile.TemporaryDirectory() as data:
            subprocess.run([sys.executable, "-c", code], env={**os.environ, "DATA_DIR": data}, cwd=Path(__file__).parent.parent, timeout=20, check=True)

    def test_many_copies_need_one_timer(self):
        before = threading.active_count()
        for _ in range(20):
            smaller._sweep_later()
        self.assertLessEqual(threading.active_count(), before + 1)

    def test_no_thread_now(self):
        self.sound()
        with mock.patch.object(smaller.threading, "Thread", side_effect=RuntimeError), self.assertRaises(OSError):
            smaller.get(self.file, "v")
        self.assertEqual(smaller._making, {})

    def test_no_room(self):
        self.sound()
        with mock.patch.object(smaller, "SPARE", 1 << 60), self.assertLogs(smaller.log, "WARNING"):
            self.assertEqual(self.small()[0].status, 500)
