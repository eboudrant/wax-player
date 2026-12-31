"""Music made smaller while it plays (server/streamed.py, server/streamformat.py)."""

import os
import shutil
import socket
import subprocess
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import database, files, hello, renderers, smaller, streamed, streamformat
from tests import test_smaller

FFMPEG = shutil.which("ffmpeg")
LAME = bool(FFMPEG and streamed.encoder())


def fresh(test: unittest.TestCase) -> None:
    """Nothing left of another test."""
    for there in (streamed._jobs, streamed._began, streamed._served, streamed._cannot):
        there.clear()
    streamed._running.update({True: None, False: None})
    streamed._speed = 0.0
    test.addCleanup(until, test, lambda: not streamed._jobs)
    test.addCleanup(streamed.stop)


def until(test: unittest.TestCase, true, seconds=10):
    end = time.monotonic() + seconds
    while not true():
        test.assertLess(time.monotonic(), end, "it did not come")
        time.sleep(0.01)


class FormatTest(unittest.TestCase):
    def test_the_rate(self):
        for rate, copy in ((44_100, 44_100), (48_000, 48_000), (32_000, 32_000), (88_200, 44_100), (96_000, 48_000), (22_050, 44_100), (None, 44_100)):
            self.assertEqual(streamformat.rate(rate), copy)

    @unittest.skipUnless(LAME, "ffmpeg with LAME")
    def test_the_size_said_before_is_the_size_and_no_sample_is_lost(self):
        for hz, lengths in ((44_100, (3_000, 34_559, 34_560, 34_561, 125_856, 196_963, 400_003)), (48_000, (100_001,)), (32_000, (100_001,))):
            for n in lengths:
                tone = ["-f", "lavfi", "-i", f"aevalsrc=0.4*sin(2*PI*441*t)|0.3*sin(2*PI*331*t):s={hz}:d={n / hz + 1}"]
                made = subprocess.run([FFMPEG, "-nostdin", "-v", "error", *tone, *streamformat.how(n, hz), "-"], capture_output=True, check=True).stdout
                self.assertEqual(len(made), streamformat.size(n, hz), (n, hz))
                whole = streamformat.start(n, hz) + made + streamformat.END
                heard = subprocess.run([FFMPEG, "-v", "error", "-f", "mp3", "-i", "-", "-f", "s16le", "-"], input=whole, capture_output=True, check=True)
                self.assertEqual((len(heard.stdout) // 4, heard.stderr), (n, b""), (n, hz))


class Streams(test_smaller.Copies):
    def setUp(self):
        super().setUp()
        self.file = self.file.with_suffix(".wav")  # what it is: ffmpeg is told the kind of file
        fresh(self)
        on = mock.patch.object(streamed, "is_on", return_value=True)
        on.start()
        self.addCleanup(on.stop)

    def stream(self, method="GET", **headers):
        r, body = self.ask("/api/files/1.mp3?stream=1", method, **headers)
        self.assertEqual(r.headers["Cache-Control"], "private, no-store", r.status)
        return r, body


@unittest.skipUnless(LAME, "ffmpeg with LAME")
class StreamedTest(Streams):
    def test_a_file_like_any_other(self):
        end = self.sound(3)
        # the scan's own number: the sound is a little longer than the seconds it was asked for
        database.conn().execute("UPDATE tracks SET duration = ?", (end / 44_100,))
        head, nothing = self.stream("HEAD")
        self.assertEqual((head.status, nothing, streamed._jobs), (200, b"", {}), "nothing is made for it")
        r, body = self.stream()
        self.assertEqual((r.status, r.headers["Content-Type"], r.headers["ETag"]), (200, "audio/mpeg", head.headers["ETag"]))
        self.assertEqual({len(body)}, {int(head.headers["Content-Length"]), int(r.headers["Content-Length"])})
        heard = subprocess.run([FFMPEG, "-v", "error", "-f", "mp3", "-i", "-", "-f", "s16le", "-"], input=body, capture_output=True, check=True)
        self.assertEqual(len(heard.stdout) // 4, end, "to the sample: no gap between two tracks")
        for piece, part in (("bytes=5000-", body[5000:]), ("bytes=-128", streamformat.END), ("bytes=100-199", body[100:200])):
            r, got = self.stream(Range=piece, If_Match=r.headers["ETag"])
            self.assertEqual((r.status, got), (206, part), piece)
        self.assertEqual(self.stream(Range=f"bytes={len(body)}-")[0].status, 416)
        self.assertEqual(self.stream(If_Match='"old"')[0].status, 412)
        r, _ = self.stream(If_None_Match=head.headers["ETag"])
        self.assertEqual((r.status, r.headers["Content-Length"]), (304, None))
        self.assertEqual(self.stream(If_Match=f'"{files.version(self.file.stat().st_size, self.file.stat().st_mtime)}"')[0].status, 200)
        shutil.rmtree(self.dir)
        self.assertEqual(self.stream()[1], body, "made again it is the same")

    def test_the_end_is_known_and_starts_nothing(self):
        self.sound()
        self.assertEqual(self.stream(Range="bytes=-128")[1], streamformat.END)
        self.assertFalse(self.dir.exists())

    def test_it_is_sent_while_it_is_made_and_a_line_without_bytes_is_cut(self):
        self.sound(6)
        go, real = threading.Event(), streamed._write
        self.addCleanup(go.set)

        def slow(job, out, data):
            if job.have > 50_000:
                go.wait(20)
            real(job, out, data)

        with mock.patch.object(streamed, "_write", slow), mock.patch.object(streamed, "CHUNK", 8192), mock.patch.object(streamed, "QUIET", 0.3):
            size = int(self.stream("HEAD")[0].headers["Content-Length"])
            r, first = self.cut()
            self.assertEqual((r.status, int(r.headers["Content-Length"])), (200, size))
            self.assertGreater(len(first), 50_000)
            self.assertLess(len(first), size)
            self.assertEqual(len(streamed._jobs), 1, "it goes on being made")
            r, nothing = self.cut(Range=f"bytes={size - 5000}-")
            self.assertEqual((r.status, nothing), (206, b""), "a place that is not there yet is answered, and not 416")
            go.set()
            r, rest = self.stream(Range=f"bytes={len(first)}-", If_Match=r.headers["ETag"])
            self.assertEqual((r.status, len(first) + len(rest)), (206, size))
        self.assertEqual(first + rest, self.stream()[1])

    def cut(self, **headers):
        """An answer that ends before its time."""
        import http.client

        c = http.client.HTTPConnection(*self.address, timeout=20)
        self.addCleanup(c.close)
        c.request("GET", "/api/files/1.mp3?stream=1", headers={k.replace("_", "-"): v for k, v in headers.items()})
        r = c.getresponse()
        try:
            body = r.read()
        except http.client.IncompleteRead as e:
            return r, e.partial
        self.fail(f"it was not cut: {len(body)} bytes")

    def test_a_file_that_changes_meanwhile_never_gets_its_end(self):
        self.sound(6)
        real = streamed._write

        def change(job, out, data):
            if job.have:
                os.utime(self.file, (5, 5))
            real(job, out, data)

        with mock.patch.object(streamed, "_write", change), self.assertLogs(streamed.log, "WARNING"):
            r, body = self.cut()
        self.assertLess(len(body), int(r.headers["Content-Length"]) - len(streamformat.END))
        until(self, lambda: not streamed._jobs)
        self.assertEqual(list(self.dir.glob("*.mp3")), [])
        self.assertEqual(self.stream()[0].status, 410, "and until the next scan its length is not known")

    def test_a_file_that_cannot_be_read(self):
        self.sound()
        self.file.write_bytes(b"RIFF" + b"x" * (self.file.stat().st_size - 4))
        st = self.file.stat()
        database.conn().execute("UPDATE tracks SET size = ?, mtime = ?", (st.st_size, st.st_mtime))
        with self.assertLogs(streamed.log, "WARNING"):
            self.cut()
            until(self, lambda: not streamed._jobs)
        self.assertEqual(self.stream()[0].status, 410, "the client plays the file itself, and nothing is tried again and again")
        self.assertEqual(list(self.dir.glob("*.mp3")), [])

    def test_a_length_that_is_not_true(self):
        """A damaged file can say anything: the copy is as long as it was said to be."""
        self.sound(2)
        for says in (1.0, 5.0):
            database.conn().execute("UPDATE tracks SET duration = ?", (says,))
            r, body = self.stream()
            self.assertEqual((r.status, len(body)), (200, int(r.headers["Content-Length"])), says)

    def test_who_gets_none(self):
        self.sound()
        c = database.conn()
        for change in ("codec = 'mp3'", f"duration = {streamed.LONGEST + 1}", "duration = 0", "mtime = mtime + 1"):
            before = tuple(database.query("SELECT codec, duration, mtime FROM tracks")[0].values())
            c.execute(f"UPDATE tracks SET {change}")
            self.assertEqual(self.stream()[0].status, 410, change)
            c.execute("UPDATE tracks SET codec = ?, duration = ?, mtime = ?", before)
        with mock.patch.object(streamed, "encoder", return_value=""):
            self.assertEqual(self.stream()[0].status, 410, "an ffmpeg without it")
        with mock.patch.object(streamed, "is_on", return_value=False):
            self.assertEqual(self.stream()[0].status, 410, "turned off")
        with mock.patch.object(shutil, "disk_usage", return_value=mock.Mock(free=10)), mock.patch.object(smaller, "SPARE", 100):
            self.assertEqual(self.stream()[0].status, 410, "no room, and in five seconds neither")
        with mock.patch.object(streamed, "MOST", 1000):
            r, _ = self.stream()
            self.assertEqual((r.status, r.headers["Retry-After"]), (503, "5"), "too much is being made")
        self.assertEqual(self.ask("/api/files/9.mp3?stream=1")[0].status, 404)
        self.assertEqual(self.stream()[0].status, 200)

    def test_ffmpeg_that_hangs_is_ended_and_so_is_one_that_nobody_listens_to(self):
        self.sound()
        made = []
        real = subprocess.Popen

        def hangs(command, **kw):
            made.append(real(["/bin/sh", "-c", "echo mistake >&2; printf x; exec sleep 60"], **kw))
            return made[-1]

        with mock.patch.object(subprocess, "Popen", hangs), mock.patch.object(streamed, "QUIET", 0.2):
            self.cut()
            streamed.stop()
        until(self, lambda: not streamed._jobs)
        self.assertIsNotNone(made[0].poll(), "gone, and waited for")
        self.assertEqual(list(self.dir.glob("*.mp3")), [])

    def test_somebody_who_hangs_up_while_they_wait_is_no_reader(self):
        self.sound()
        go = threading.Event()
        self.addCleanup(go.set)

        def make(job):
            go.wait(10)
            return "stopped"

        with mock.patch.object(streamed, "_make", make):
            line = socket.create_connection(self.address)
            line.sendall(b"GET /api/files/1.mp3?stream=1 HTTP/1.0\r\n\r\n")
            until(self, lambda: any(j.readers for j in streamed._jobs.values()))
            line.close()
            until(self, lambda: not any(j.readers for j in streamed._jobs.values()), 3)
            go.set()
            until(self, lambda: not streamed._jobs)

    def test_only_a_file_and_only_its_first_sound(self):
        self.sound()
        copy = streamed.Copy(database.get_track(1), self.file)
        said = streamed._command(copy)
        before = said[: said.index("-i")]
        self.assertEqual(before[before.index("-protocol_whitelist") + 1], "file")
        self.assertEqual(before[before.index("-f") + 1], "wav")
        self.assertEqual(said[said.index("-i") + 1], f"file:{self.file}")


class SettingTest(unittest.TestCase):
    def test_off_until_it_is_turned_on(self):
        with mock.patch.object(renderers, "load_settings", return_value={}):
            self.assertFalse(streamed.is_on())
        for on, can in ((True, True), (False, False)):
            with (
                mock.patch.object(renderers, "load_settings", return_value={streamed.SETTING: on}),
                mock.patch.object(streamed, "encoder", return_value="1"),
                mock.patch.object(database, "library_id", return_value="l"),
                mock.patch.object(database, "server_id", return_value="s"),
            ):
                self.assertEqual("small_stream" in hello.answer()["can"], can)


class FakeCopy:
    def __init__(self, name, size=1000):
        self.name, self.size, self.tail = name, size, b"tail"
        self.path = smaller.DIR / name


class TurnsTest(unittest.TestCase):
    """Who is next, without ffmpeg."""

    def setUp(self):
        import tempfile

        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        for what in (mock.patch.object(smaller, "DIR", Path(tmp.name)), mock.patch.object(smaller, "SPARE", 0), mock.patch.object(smaller, "_sweep_later")):
            what.start()
            self.addCleanup(what.stop)
        on = mock.patch.object(streamed, "is_on", return_value=True)
        self.on = on.start()
        self.addCleanup(on.stop)
        fresh(self)
        self.made, self.go = [], threading.Semaphore(0)

        def make(job):
            self.made.append(job.copy.name)
            while not self.go.acquire(timeout=0.02):
                if job.stopped or job.idle():
                    return "stopped"
            job.copy.path.write_bytes(b"x" * job.copy.size)
            return ""

        making = mock.patch.object(streamed, "_make", make)
        making.start()
        self.addCleanup(making.stop)

    def ask(self, name, who="kim", outside=True):
        r = streamed.Reader(FakeCopy(name), who, outside, 0, 999)
        r.__enter__()
        return r

    def test_what_plays_goes_before_a_next_one_and_everybody_has_a_turn(self):
        self.ask("kim-1")
        until(self, lambda: self.made == ["kim-1"])
        for name, who in (("kim-2", "kim"), ("sam-1", "sam"), ("sam-2", "sam"), ("lou-1", "lou")):
            self.ask(name, who)
        for n in range(2, 6):
            self.go.release()
            until(self, lambda n=n: len(self.made) == n)
        self.assertEqual(self.made[:3], ["kim-1", "sam-1", "lou-1"])
        self.assertEqual(self.made[3:], ["kim-2", "sam-2"], "then the one who waited longest")
        self.go.release()

    def test_nobody_waits_long_behind_a_long_track(self):
        self.ask("long")
        until(self, lambda: self.made == ["long"])
        self.ask("sam-1", "sam")
        with mock.patch.object(streamed, "PATIENCE", 0), self.assertRaises(streamed.No):
            self.ask("sam-1", "sam")
        self.assertEqual(set(streamed._jobs), {"long"})
        streamed._speed = 1000 / (streamed.PATIENCE + 1)  # known by now: it takes longer than that
        with self.assertRaises(streamed.No):
            self.ask("sam-1", "sam")
        self.assertEqual((set(streamed._jobs), len(streamed._began["sam"])), ({"long"}, 1), "nothing is begun for it")
        self.ask("next")  # their own next one waits for it, whatever it takes
        self.ask("long", "sam")
        self.ask("at home", "", False)

    def test_home_does_not_wait_for_outside(self):
        self.ask("kim-1")
        until(self, lambda: self.made == ["kim-1"])
        self.ask("sam-1", "sam")
        self.ask("sam-1", "", False)  # the same one, wanted at home too
        until(self, lambda: self.made == ["kim-1", "sam-1"])

    def test_two_for_each_and_a_third_in_the_place_of_one_that_nobody_reads(self):
        one, two = self.ask("1"), self.ask("2")
        with self.assertRaises(streamed.NotNow):
            self.ask("3")
        one.__exit__()
        self.ask("3")
        until(self, lambda: "1" not in streamed._jobs)
        self.assertEqual(set(streamed._jobs), {"2", "3"})
        two.__exit__()
        self.ask("2", "sam")
        self.ask("4")
        self.assertEqual(set(streamed._jobs), {"2", "3", "4"}, "one that somebody else wants is not ended")

    def test_who_goes_on_to_another_track_does_not_wait_for_the_one_they_left(self):
        self.ask("next").__exit__()
        until(self, lambda: self.made == ["next"])
        with mock.patch.object(streamed, "LEFT", 0.3):
            time.sleep(0.4)
            self.assertEqual(set(streamed._jobs), {"next"}, "a line that is cut for a moment ends nothing")
            self.ask("picked")
            until(self, lambda: self.made == ["next", "picked"], 3)
        self.assertEqual(set(streamed._jobs), {"picked"})

    def test_another_track_that_is_tapped_begins_at_once(self):
        with mock.patch.object(streamed, "LEFT", 60):
            playing = self.ask("playing")
            until(self, lambda: self.made == ["playing"])
            playing.__exit__()
            first = self.ask("tapped")
            until(self, lambda: self.made == ["playing", "tapped"], 0.5)
            self.ask("again")  # a client that opens the new one before it closes the old one
            first.__exit__()
            until(self, lambda: self.made == ["playing", "tapped", "again"], 0.5)

    def test_a_jump_in_what_plays_does_not_end_it_while_the_next_one_waits(self):
        playing = self.ask("playing")
        until(self, lambda: self.made == ["playing"])
        self.ask("next")
        streamed._jobs["next"].asked -= 20  # fetched ahead a while ago
        playing.__exit__()
        time.sleep(0.3)
        self.ask("playing")
        time.sleep(streamed.LEFT)
        self.assertEqual((self.made, set(streamed._jobs)), (["playing"], {"playing", "next"}))

    def test_somebody_elses_track_is_not_ended_by_it(self):
        both = self.ask("playing")
        self.ask("playing", "sam").__exit__()
        until(self, lambda: self.made == ["playing"])
        both.__exit__()
        self.ask("tapped")
        time.sleep(0.2)
        self.assertEqual(self.made, ["playing"], "sam may only have jumped in it")

    def test_the_one_they_listen_to_goes_first(self):
        self.ask("sams", "sam")
        until(self, lambda: self.made == ["sams"])
        self.ask("next").__exit__()
        self.ask("picked")
        self.go.release()
        until(self, lambda: self.made == ["sams", "picked"])

    def test_whoever_is_refused_keeps_what_they_had(self):
        self.ask("1")
        self.ask("2").__exit__()
        (smaller.DIR / "old.mp3").write_bytes(b"x" * 1000)
        for what, value, no in (("STARTS", 2, streamed.No), ("WAITING", 2, streamed.NotNow), ("MOST", 2500, streamed.NotNow)):
            with mock.patch.object(streamed, what, value), self.assertRaises(no):
                self.ask("3")
        streamed._cannot["3"] = time.monotonic()
        with self.assertRaises(streamed.No):
            self.ask("3")
        streamed._cannot.clear()
        with mock.patch.object(streamed, "MOST", 3000), mock.patch.object(shutil, "disk_usage", return_value=mock.Mock(free=10)):
            for name, outside in (("3", True), ("at home", False)):
                with self.assertRaises((streamed.No, streamed.NotNow)):
                    self.ask(name, "sam", outside)
        self.assertEqual(set(streamed._jobs), {"1", "2"})
        self.assertTrue((smaller.DIR / "old.mp3").exists(), "no copy goes for one that is not made")
        self.on.return_value = False
        with self.assertRaises(streamed.No):
            self.ask("turned off meanwhile")

    def test_a_copy_that_is_tidied_away_while_it_is_read(self):
        copy = FakeCopy("1")
        copy.path.write_bytes(b"x" * 1000)
        reader = streamed.Reader(copy, "kim", True, 0, 899)
        copy.path.unlink()
        self.assertEqual(b"".join(reader.pieces(lambda: None)), b"x" * 900)
        reader.__exit__()

    def test_a_line_that_is_cut_ends_nothing_by_itself(self):
        self.ask("1").__exit__()
        self.assertEqual(set(streamed._jobs), {"1"})
        with mock.patch.object(streamed, "IDLE", 0):
            until(self, lambda: not streamed._jobs)

    def test_not_without_end(self):
        with mock.patch.object(streamed, "STARTS", 3), mock.patch.object(streamed, "WITHIN", 0.6):
            for n in range(3):
                self.ask(str(n)).__exit__()
            with self.assertRaises(streamed.No):
                self.ask("one more")
            self.ask("sams", "sam")
            time.sleep(0.7)
            self.ask("later")

    def test_the_oldest_copy_goes_for_a_new_one(self):
        for n in range(3):
            f = smaller.DIR / f"{n}.mp3"
            f.write_bytes(b"x" * 1000)
            os.utime(f, (1000 + n, 1000 + n))
        with mock.patch.object(streamed, "MOST", 3000):
            self.ask("new.mp3")
        self.assertEqual({f.name for f in smaller.DIR.glob("*.mp3")}, {"1.mp3", "2.mp3"})
        with mock.patch.object(streamed, "MOST", 1500), self.assertRaises(streamed.NotNow):
            self.ask("another.mp3")

    def test_somebody_removed_is_not_kept_waiting(self):
        reader = self.ask("1")

        def gone():
            raise ConnectionResetError

        began = time.monotonic()
        with self.assertRaises(ConnectionResetError):
            list(reader.pieces(gone))
        self.assertLess(time.monotonic() - began, 3)

    def test_what_the_last_run_left(self):
        size = streamformat.RECIPE
        whole, half, other = (smaller.DIR / n for n in (f"a-1-2.m{size}abcdef01{10:x}.mp3", f"b-1-2.m{size}abcdef01{99:x}.mp3", "c.m4a"))
        for f in (whole, half, other):
            f.write_bytes(b"x" * 10)
        streamed.tidy_up()
        self.assertEqual({f.name for f in smaller.DIR.iterdir()}, {whole.name, other.name})


if __name__ == "__main__":
    unittest.main()
