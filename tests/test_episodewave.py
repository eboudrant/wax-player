"""The outline of an episode (server/episodewave.py): fetched once whole from a pretend publisher, read by the real ffmpeg, an invented podcast."""

import base64
import functools
import io
import json
import logging
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import zlib
from pathlib import Path
from unittest import mock

import test_old_python
import test_podcastrelay

from server import config, database, episodeahead, episodelevels, episodewave, outbox, outward, player, podcastrelay, podcasts, profiles, renderers

PLAYLIST = b"#EXTM3U\n#EXT-X-TARGETDURATION:9\n#EXTINF:9,\nhttps://files.example/part.ts\n#EXT-X-ENDLIST\n"
PACE = episodewave.PACE
CONCAT = b"ffconcat version 1.0\nfile '/etc/hosts'\n"
SVG = b'<svg xmlns="http://www.w3.org/2000/svg"><image href="file:///etc/hosts"/></svg>'


@functools.cache
def sound(*how, seconds=8, quiet=4):
    """The first half quiet, the second half loud."""
    with tempfile.TemporaryDirectory() as d:
        out = Path(d) / "out"
        tone = f"sine=frequency=300:duration={seconds}:sample_rate=44100,volume='if(lt(t,{quiet}),0.05,0.8)':eval=frame"
        subprocess.run([config.FFMPEG, "-v", "error", "-f", "lavfi", "-i", tone, *how, str(out)], check=True)
        return out.read_bytes()


mp3 = functools.partial(sound, "-c:a", "libmp3lame", "-f", "mp3")


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class Outlines(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.sound = mp3()
        for name, value in (("_job", None), ("_done", {}), ("_fetched", []), ("PACE", 1e9), ("SHORT", 0.0), ("GO_ON", (0.0, 0.0))):
            p = mock.patch.object(episodewave, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.ran = []
        real = subprocess.Popen

        def popen(command, **kw):
            if kw.get("env"):  # not the test's own
                self.ran.append((command, kw))
            return real(command, **kw)

        p = mock.patch.object(episodewave.subprocess, "Popen", popen)
        p.start()
        self.addCleanup(p.stop)
        self.addCleanup(self.over)

    def over(self):
        end = time.monotonic() + 20
        while episodewave._job and time.monotonic() < end:
            time.sleep(0.01)
        self.assertIsNone(episodewave._job)

    def plays(self, size=None, at=None):
        """What the relay knows of the file that plays."""
        url = test_podcastrelay.URL
        file = podcastrelay.File(url, at or url, len(self.sound) if size is None else size, "", "audio/mpeg", "v")
        podcastrelay._known[self.number] = file, time.monotonic()

    def wants(self, number=None, who="main", **file):
        self.plays(**file)
        episodewave.want(number or self.number, who)
        self.over()
        self.assertEqual(list(episodewave.folder().glob("*")) if episodewave.folder().is_dir() else [], [], "no file stays")
        return episodewave.get(self.number, mine=False)

    def again(self):
        """As if nothing was tried yet, but for how often its publisher did not answer."""
        episodewave._done.clear()
        episodewave._seen.clear()
        shutil.rmtree(episodelevels.folder(), ignore_errors=True)
        with database.lock():
            database.conn().execute("DELETE FROM podcast_outlines")
            database.conn().commit()

    def due(self):
        """Seconds until it may be tried again."""
        return database.query("SELECT due FROM podcast_outlines")[0]["due"] - time.time()

    def fetched(self):
        return len(self.server.asked)

    # ── the outline ──

    def test_quiet_then_loud(self):
        self.assertIsNone(episodewave.get(self.number, mine=False))
        self.assertFalse(episodewave.there(self.number))
        got = self.wants()
        self.assertEqual(len(got["points"]), 1000)
        self.assertAlmostEqual(got["duration"], 8, delta=0.6)
        self.assertLess(max(got["points"][20:450]), 150)
        self.assertGreater(min(got["points"][560:940]), 240)
        self.assertTrue(episodewave.there(self.number))
        self.assertEqual(self.wants(), got)
        episodewave._done.clear()  # the server started anew
        self.wants()
        self.assertEqual((self.fetched(), len(self.ran)), (1, 2), "once and for all: the outline and the levels")

    def test_played_by_a_client_itself(self):
        """The server plays nothing and has not seen the file: two places that it is told, half a minute apart, are enough."""
        podcastrelay._known.clear()
        outbox._plays.clear()
        self.addCleanup(setattr, episodeahead, "_client_at", episodeahead._client_at)
        row = database.query("SELECT podcast, title, published FROM u.podcast_episodes WHERE id = ?", (self.number - podcasts.NUMBERS,))[0]
        for n, (ago, position) in enumerate(((40, 1.0), (5, 36.0))):
            line = {"id": f"wave-{n:020d}", "what": "episode", "at": time.time() - ago, "profile": "main", "episode": self.number, "position": position}
            body = {"server": database.server_id(), "now": time.time(), "before": None, "lines": [{**line, **row, "played": False}]}
            self.assertEqual(outbox.take(body)["lines"][0]["is"], "taken")
        self.over()
        self.assertEqual(len(episodewave.get(self.number, mine=False)["points"]), 1000)

    def test_a_publisher_that_has_it_no_more_is_not_asked_all_the_time(self):
        podcastrelay._known.clear()
        rests = 3600, 4 * 3600, 16 * 3600, 86_400, 86_400
        for status, again in (*((404, r) for r in rests), (503, episodewave.SOON)):  # 503: no room here, not its fault
            self.again()
            with mock.patch.object(podcastrelay, "file", side_effect=podcastrelay.Failed(status)):
                episodewave.want(self.number, "main")
                self.over()
            self.assertAlmostEqual(self.due(), again, delta=30)
        self.again()
        self.assertIsNotNone(self.wants())
        self.assertEqual(episodewave._refused, {}, "it answered: from the beginning the next time")

    def test_a_job_that_ends_while_somebody_looks(self):
        job = episodewave._Job(self.number, who="main")
        job.part = [-20.0] * 50

        def ends(*_):
            episodewave._job, job.part = None, []
            return True

        with mock.patch.object(podcasts, "follows", side_effect=ends):
            for look in (lambda: episodewave.step(self.number, "main", 60), lambda: episodewave.part(self.number, "main")["until"]):
                episodewave._job, job.part = job, [-20.0] * 50
                self.assertGreater(look(), 0)

    def test_every_kind_that_plays(self):
        for kind, how in (
            ("audio/mp4", ("-c:a", "aac", "-movflags", "frag_keyframe+empty_moov", "-f", "mp4")),
            ("audio/aac", ("-c:a", "aac", "-f", "adts")),
            ("audio/flac", ("-f", "flac")),
            ("audio/wav", ("-f", "wav")),
            ("audio/aiff", ("-f", "aiff")),
        ):
            self.again()
            self.sound = sound(*how)
            self.assertIsNotNone(self.wants(), kind)
            self.assertIn(episodewave.FORMATS[kind], self.ran[-1][0])

    def test_with_a_picture_in_it(self):
        with tempfile.TemporaryDirectory() as d:
            plain, out = Path(d) / "a.mp3", Path(d) / "b.mp3"
            plain.write_bytes(mp3())
            picture = ("-f", "lavfi", "-i", "color=red:size=600x600", "-frames:v", "1", "-map", "0:a", "-map", "1:v", "-c:a", "copy", "-c:v", "mjpeg")
            subprocess.run([config.FFMPEG, "-v", "error", "-i", str(plain), *picture, "-disposition:v", "attached_pic", str(out)], check=True)
            self.sound = out.read_bytes()
        self.assertIsNotNone(self.wants())

    def test_a_short_one_and_silence(self):
        self.sound = mp3(seconds=1, quiet=0)
        self.assertEqual(len(self.wants()["points"]), 1000)
        self.again()
        self.sound = sound("-af", "volume=0", "-f", "wav")
        self.assertIsNone(self.wants(), "nothing to be drawn")

    def test_what_ffmpeg_is_told(self):
        with mock.patch.dict(os.environ, {"A_SECRET": "x"}):
            self.wants()
        self.assertEqual(len(self.ran), 2)
        for (command, kw), way in zip(self.ran, ("pipe", "file"), strict=True):  # the outline as it comes, the levels of the file
            self.assertEqual(set(kw["env"]), {"PATH"})
            self.assertFalse([w for w in command if "://" in w or "example" in w])
            for word, value in (("-protocol_whitelist", way), ("-format_whitelist", "mp3"), ("-f", "mp3"), ("-codec_whitelist", episodewave.CODECS)):
                i = command.index(word)
                self.assertEqual(command[i + 1], value)
                self.assertLess(i, command.index("-i"))
            self.assertTrue(command[command.index("-i") + 1].startswith(f"file:{episodewave.folder()}" if way == "file" else "pipe:0"))

    # ── while it comes ──

    def slowly(self, body, first, all_of_it=True):
        """The publisher sends `first` bytes, then waits for the gate, and sends the rest or hangs up."""
        gate = threading.Event()
        self.addCleanup(gate.set)

        def answer(h):
            h.send_response(200)
            h.send_header("Content-Length", str(len(body)))
            h.end_headers()
            h.wfile.write(body[:first])
            h.wfile.flush()
            gate.wait(10)
            if all_of_it:
                h.wfile.write(body[first:])
            h.close_connection = True

        self.server.answers["/walk1.mp3"] = answer
        return gate

    def alike(self, a, b):
        """The same but for the last slice: read as it comes, ffmpeg does not know yet which silence an encoder added at the end."""
        self.assertAlmostEqual(a["duration"], b["duration"], delta=episodewave.SLICE)
        self.assertLess(sum(abs(x - y) for x, y in zip(a["points"], b["points"], strict=True)) / 1000, 14)

    def some(self, seconds):
        end = time.monotonic() + 10
        while time.monotonic() < end:
            if (part := episodewave.part(self.number, "main")) and part["until"] >= seconds:
                return part
            time.sleep(0.01)
        self.fail(f"no part of it: {episodewave._job and vars(episodewave._job)}")

    def test_a_part_of_it_while_it_comes(self):
        for how in (("-c:a", "libmp3lame", "-f", "mp3"), ("-c:a", "aac", "-f", "adts"), ("-c:a", "aac", "-movflags", "+faststart", "-f", "mp4")):
            self.again()
            self.sound = sound(*how, seconds=40, quiet=10)
            gate = self.slowly(self.sound, len(self.sound) // 2)
            self.plays()
            episodewave.want(self.number, "main")
            part = self.some(15)
            self.assertLess(part["until"], 25)
            self.assertEqual(len(part["points"]), part["until"] / episodewave.SLICE)
            self.assertGreater(min(part["points"][22:28]), max(part["points"][2:18]) + 60)
            self.assertTrue(episodewave.coming(self.number, "main"))
            self.assertIsNone(episodewave.get(self.number, mine=False), "who does not ask for a part is not given one")
            self.assertGreaterEqual(json.loads(self.get(f"/api/tracks/{self.number}/waveform?part=1")[2])["until"], part["until"])
            self.assertEqual(self.get(f"/api/tracks/{self.number}/waveform")[0], 404)
            self.assertTrue(self.grows())
            self.assertIn("no-store", self.get(f"/api/tracks/{self.number}/waveform?part=1")[1].get_all("Cache-Control"))
            step = self.grows(duration=40.0)
            self.assertTrue(part["until"] <= step <= 1 + episodewave.part(self.number, "main")["until"], "one for each second of 40, and it grows meanwhile")
            self.assertEqual(self.grows(duration=0.0), episodewave.STEPS, "no length is known: it is as long as what came")
            gate.set()
            self.over()
            self.assertEqual(self.grows(), 0)
            self.assertIsNone(episodewave.part(self.number, "main"))
            got = episodewave.get(self.number, mine=False)
            self.assertAlmostEqual(got["duration"], 40, delta=0.6)
            self.again()
            self.server.answers["/walk1.mp3"] = self.publisher
            with mock.patch.object(episodewave, "COMING", ()):
                self.alike(self.wants(), got)

    def test_a_part_goes_when_it_breaks_off_or_is_stopped(self):
        self.sound = mp3(seconds=40, quiet=10)
        for stopped in (False, True):
            self.again()
            gate = self.slowly(self.sound, len(self.sound) // 3, all_of_it=stopped)
            self.plays()
            episodewave.want(self.number, "main")
            self.some(5)
            if stopped:
                episodewave.stop()
                self.assertFalse(episodewave.coming(self.number, "main"))
            gate.set()
            self.over()
            self.assertIsNone(episodewave.part(self.number, "main"))
            self.assertIsNone(episodewave.get(self.number, mine=False))
            self.assertFalse([t for t in threading.enumerate() if "as it comes" in t.name], "nothing goes on")
            self.assertEqual(list(episodewave.folder().glob("*")), [])

    def test_a_part_only_for_whom_it_is_made(self):
        robin = profiles.add("Robin")
        self.sound = mp3(seconds=40, quiet=10)
        gate = self.slowly(self.sound, len(self.sound) // 2)
        self.plays()
        episodewave.want(self.number, "main")
        self.some(5)
        path = f"/api/tracks/{self.number}/waveform?part=1"
        self.assertEqual(self.get(path)[0], 200)
        with profiles.use(robin):
            self.assertFalse(self.grows(), "somebody else looks at what main plays")
        self.assertIsNone(episodewave.part(self.number, robin))
        self.assertEqual(self.get(path, X_Wax_Profile=robin)[0], 404)
        self.assertNotEqual(self.get(path, where=self.door)[0], 200)
        self.assertFalse(self.grows(outside=True))
        self.assertFalse(self.grows(quiet=True))
        self.assertIsNone(episodewave.part(self.number + 1, "main"))
        self.plays(size=5)
        self.assertFalse(self.grows(), "another file plays by now")
        self.plays()
        self.assertTrue(self.grows())
        profiles.keep("incognito", True, "main")
        self.assertIsNone(episodewave.part(self.number, "main"), "in private since")
        gate.set()

    def test_only_when_the_size_is_said_before(self):
        def no_length(h):
            h.close_connection = True
            h.send_response(200)
            h.end_headers()
            h.wfile.write(self.sound)

        self.server.answers["/walk1.mp3"] = no_length
        self.assertIsNotNone(self.wants())
        self.assertFalse([c for c, _ in self.ran if "pipe:0" in c])

    def test_one_made_ahead_has_no_part(self):
        self.plays()
        job = episodewave.ahead(self.number, episodewave._key(self.number))
        self.assertTrue(job.over.wait(10))
        self.assertTrue(episodewave.there(self.number))
        self.assertFalse([c for c, _ in self.ran if "pipe:0" in c])

    def test_ffmpeg_that_was_not_given_all_of_it(self):
        """It ends well when its input ends: that says nothing of the rest."""
        self.sound = mp3(seconds=40, quiet=10)
        real = episodewave._Meanwhile.feed

        def gives_up(self, to):
            real_write, came = to.write, []

            def write(piece):
                if came:
                    raise OSError
                came.append(piece)
                return real_write(piece[: len(piece) // 2])

            real(self, mock.Mock(write=write, flush=to.flush, __enter__=lambda s: s, __exit__=lambda *a: to.close()))

        with mock.patch.object(episodewave._Meanwhile, "feed", gives_up):
            self.assertAlmostEqual(self.wants()["duration"], 40, delta=0.6)
        self.assertEqual(len(self.ran), 3, "read once more, whole")

    def test_where_the_index_of_an_mp4_stands(self):
        part = lambda name, size, more=b"": size.to_bytes(4) + name + more  # noqa: E731
        ftyp = part(b"ftyp", 16, b"M4A \0\0\0\0")
        with tempfile.TemporaryDirectory() as d:
            for body, said in ((ftyp + part(b"moov", 9000), True), (ftyp + part(b"free", 8) + part(b"moov", 9000), True), (ftyp + part(b"mdat", 9), False),
                               (ftyp, None), (ftyp[:5], None), (ftyp + part(b"free", 0), False), (ftyp + part(b"free", 2**31), False),
                               (ftyp + part(b"free", 8) * 20 + part(b"moov", 9), False), (ftyp + part(b"free", 60000), None)):  # fmt: skip
                (Path(d) / "x").write_bytes(body)
                self.assertIs(episodewave._index_first(Path(d) / "x"), said, body[:60])

    def breaks_off(self, *cuts, mark='"one"'):
        """The publisher hangs up after so many bytes, each time in turn."""
        cuts = list(cuts)

        def answer(h):
            start = int((h.headers.get("Range") or "bytes=0-")[6:-1])
            body = self.sound[start:]
            more = {"ETag": mark} if mark else {}
            if start:
                more["Content_Range"] = f"bytes {start}-{len(self.sound) - 1}/{len(self.sound)}"
            h.say(206 if start else 200, body[: cuts.pop(0) if cuts else len(body)], len(body), **more)
            h.close_connection = True

        self.server.asked.clear()
        self.server.answers["/walk1.mp3"] = answer

    def test_a_line_that_breaks_is_taken_up_where_it_broke(self):
        whole = self.wants()
        for cuts, asked in (((9000,), [None, "bytes=9000-"]), ((9000, 500), [None, "bytes=9000-", "bytes=9500-"])):
            self.again()
            self.breaks_off(*cuts)
            self.assertEqual(self.wants()["points"], whole["points"])
            self.assertEqual(self.ranges(), asked)
            self.assertEqual({sent.get("If-Range") for _, _, sent in self.server.asked[1:]}, {'"one"'}, "of the same version only")
            self.assertEqual(sum(size for _, size in episodewave._fetched[-1:]), len(self.sound), "no byte twice")

    def test_it_is_not_taken_up_for_ever_nor_as_another_file(self):
        self.breaks_off(9000, 500, 500, 500)
        self.assertIsNone(self.wants())
        self.assertEqual(len(self.ranges()), 3)
        self.again()
        with mock.patch.object(episodewave, "LOOKS", 400):  # much came each time: it is counted anew
            self.breaks_off(9000, 500, 500, 500, 500)
            self.assertIsNotNone(self.wants())
        for mark in ('W/"weak"', '"' + "x" * 200 + '"', '"caf\xe9"', ""):
            self.again()
            self.breaks_off(9000, mark=mark)
            self.assertIsNone(self.wants(), "nothing names the version")
            self.assertEqual(self.ranges(), [None])
        for said in (lambda h: h.say(200, self.sound, ETag='"two"'), lambda h: h.say(206, self.sound[9000:], Content_Range="bytes 9000-99999/100000")):
            self.again()
            self.breaks_off(9000)
            first = self.server.answers["/walk1.mp3"]
            self.server.answers["/walk1.mp3"] = lambda h, said=said, first=first: said(h) if h.headers.get("Range") else first(h)
            self.assertIsNone(self.wants(), "another one by now")
        self.again()
        self.breaks_off(9000)
        with mock.patch.object(episodewave, "GO_ON", (30.0,)):
            self.plays()
            episodewave.want(self.number, "main")
            while not (episodewave._job and episodewave._job.got >= 9000):
                time.sleep(0.01)
            began = time.monotonic()
            episodewave.stop()
            self.over()
            self.assertLess(time.monotonic() - began, 5, "a stop waits for no pause")

    def test_all_of_it_has_one_end(self):
        """However often much came: one that crawls does not hold the place of the others."""
        with mock.patch.object(episodewave, "LOOKS", 400), mock.patch.object(episodewave, "LONG", 0.5):
            self.breaks_off(*[500] * 50)
            goes_on = self.server.answers["/walk1.mp3"]
            self.server.answers["/walk1.mp3"] = lambda h: (goes_on(h), time.sleep(0.1))
            self.assertIsNone(self.wants())
        self.assertLess(len(self.ranges()), 20)
        self.again()
        gate = self.slowly(self.sound, len(self.sound) // 2)  # one line that gives a little now and then
        with mock.patch.object(episodewave, "LONG", 0.3):
            self.plays()
            episodewave.want(self.number, "main")
            time.sleep(0.5)
            gate.set()
            self.over()
        self.assertIsNone(episodewave.get(self.number, mine=False))
        self.assertGreater(self.due(), episodewave.SOON, "not at once again")

    def test_an_mp4_is_read_when_it_is_whole(self):
        self.sound = sound("-c:a", "aac", "-f", "mp4")
        self.assertIsNotNone(self.wants())
        self.assertFalse([c for c, _ in self.ran if "pipe:0" in c])

    def test_whatever_goes_wrong_meanwhile_the_whole_file_is_read(self):
        self.sound = mp3(seconds=40, quiet=10)
        got = self.wants()
        real = episodewave._command
        for ends in ("exit 1", "kill -TERM $$", "exec sleep 60", None):
            self.again()
            command = ["/bin/sh", "-c", ends] if ends else ["/nowhere/ffmpeg"]
            with (
                self.subTest(ends),
                mock.patch.object(episodewave, "_command", lambda path, kind, command=command: real(path, kind) if path else command),
                mock.patch.object(episodewave, "AFTER", 0.5),
            ):
                self.alike(self.wants(), got)

    def test_one_that_comes_late_starts_nothing(self):
        gate = threading.Event()
        real = episodewave._Meanwhile._run

        def late(self, kind):
            gate.wait(5)
            real(self, kind)

        job = episodewave._Job(self.number)
        with mock.patch.object(episodewave._Meanwhile, "_run", late):
            meanwhile = episodewave._Meanwhile(job, Path("/nowhere"), 1)
            meanwhile.begin("audio/mpeg")
            with mock.patch.object(threading.Thread, "join"):  # it was waited for long enough
                meanwhile.end()
            job.process = after = mock.Mock()
            gate.set()
            meanwhile._reads.join(5)
        self.assertEqual((self.ran, job.process), ([], after))

    def test_a_short_one_is_measured_whole(self):
        with mock.patch.object(episodewave, "SHORT", 600.0):
            self.assertEqual(self.wants()["duration"], 8)
        self.assertEqual(["pipe:0" in c for c, _ in self.ran], [True, False, False])

    def test_no_thread_to_be_had(self):
        self.sound = mp3(seconds=40, quiet=10)
        start = threading.Thread.start

        def none(thread):
            if "its bytes" in thread.name:
                raise RuntimeError("can't start new thread")
            start(thread)

        with mock.patch.object(threading.Thread, "start", none):
            self.assertAlmostEqual(self.wants()["duration"], 40, delta=0.6)

    def test_a_disk_that_fails_while_it_is_handed_on(self):
        self.sound = mp3(seconds=40, quiet=10)
        real, left = Path.open, [1]

        def opened(path, *a, **kw):
            f = real(path, *a, **kw)
            if threading.current_thread().name != "episode outline, its bytes" or not left:  # the one that hands it on, not who looks what it is
                return f
            left.clear()
            whole, reads = f.read, [None, None]

            def read(n):
                if not reads:
                    raise OSError("the disk")
                reads.pop()
                return whole(n)

            return mock.MagicMock(read=read, __enter__=lambda s: s, __exit__=lambda *_: f.close())

        with mock.patch.object(Path, "open", opened):
            self.assertAlmostEqual(self.wants()["duration"], 40, delta=0.6)
        self.assertFalse(left)
        self.assertEqual(len(self.ran), 3)

    # ── what a stranger may send ──

    def test_what_is_no_sound_is_not_even_fetched_to_its_end(self):
        for body in (PLAYLIST, CONCAT, SVG, b"\x1aE\xdf\xa3" + bytes(300), b"RIFF\0\0\0\0AVI LIST", b"tiny"):
            self.again()
            self.sound = body
            self.assertIsNone(self.wants(), body[:9])
        self.assertEqual(self.ran, [])

    def test_a_list_behind_a_right_beginning(self):
        for head in (b"ID3\x04\0\0\0\0\0\0", b"ID3\x04\0\0\0\0\0\0\n"):
            for rest in (PLAYLIST, CONCAT, SVG):
                self.again()
                self.sound = head + rest * 50
                asked = self.fetched()
                self.assertIsNone(self.wants())
                self.assertEqual(self.fetched(), asked + 1, "nothing of what is in it is asked for")

    def test_a_reference_to_another_file(self):
        """An MP4 whose sound is said to be in a file beside it."""
        whole = sound("-c:a", "aac", "-f", "mp4")
        ours, elsewhere = b"\0\0\0\x0curl \0\0\0\x01", b"\0\0\0\x0curl \0\0\0\0"
        self.assertIn(ours, whole)
        self.sound = whole.replace(ours, elsewhere) + b"file:///etc/hosts\0"
        self.wants()
        self.assertIn("-enable_drefs", self.ran[0][0])
        self.assertEqual(self.ran[0][0][self.ran[0][0].index("-enable_drefs") + 1], "0")
        self.assertEqual(self.fetched(), 1)

    def test_cut_off_and_wrong_lengths(self):
        whole = self.sound

        def hangs_up(h, body, size):
            h.say(200, body, size)
            h.close_connection = True

        self.server.answers["/walk1.mp3"] = lambda h: hangs_up(h, whole[:9000], len(whole))
        self.assertIsNone(self.wants())
        self.assertEqual(database.query("SELECT * FROM podcast_outlines WHERE points IS NOT NULL"), [], "only a whole file counts")
        self.again()
        self.server.answers["/walk1.mp3"] = lambda h: hangs_up(h, whole[:200], 700_000_000)
        self.assertIsNone(self.wants(size=700_000_000))
        self.again()
        self.server.answers["/walk1.mp3"] = lambda h: h.say(206, whole)
        self.assertIsNone(self.wants(), "a part that nobody asked for")

        def no_length(h, body):
            h.close_connection = True
            h.send_response(200)
            h.end_headers()
            h.wfile.write(body)

        for body in (whole[: len(whole) // 2], whole + b"more"):
            self.again()
            self.server.answers["/walk1.mp3"] = lambda h, body=body: no_length(h, body)
            self.assertIsNone(self.wants(), "nobody says that this is not all")
        self.assertTrue(all("pipe:0" in command for command, _ in self.ran), "and no file of it is read")

    def test_it_is_of_the_file_that_plays(self):
        self.assertIsNone(self.wants(size=len(self.sound) + 1), "with other advertising in it")
        self.assertEqual(self.ran, [])
        self.again()
        self.server.answers["/here.mp3"] = self.publisher
        self.assertIsNotNone(self.wants(at="https://files.example/here.mp3"))
        self.plays(size=5)
        self.assertFalse(episodewave.there(self.number), "another one plays now")
        self.assertIsNone(episodewave.get(self.number, mine=False))
        self.plays()
        self.assertTrue(episodewave.there(self.number))
        self.again()
        self.assertIsNotNone(self.wants(at="https://files.example/no-more.mp3"), "that place is gone: where the feed says")
        self.assertEqual([asked[1] for asked in self.server.asked], ["/walk1.mp3", "/here.mp3", "/no-more.mp3", "/walk1.mp3"])

    def test_ffmpeg_that_does_not_end(self):
        slow = "import sys, time\nprint('RMS_level=-3', flush=True)\ntime.sleep(60)"
        with (
            mock.patch.object(episodewave, "_command", lambda path, kind: [shutil.which("python3"), "-c", slow]),
            mock.patch.multiple(episodewave, MOST_SECONDS=0.3, AFTER=0.3),
        ):
            self.assertIsNone(self.wants())
        self.again()
        endless = "while True: print('RMS_level=-3' + ' ' * 5000)"
        with (
            mock.patch.object(episodewave, "_command", lambda path, kind: [shutil.which("python3"), "-c", endless]),
            mock.patch.object(podcasts, "LONGEST", 50),
        ):
            self.assertIsNone(self.wants())

    # ── how much is fetched ──

    def test_one_that_failed_waits_a_day(self):
        self.sound = SVG
        self.wants()
        self.wants()
        episodewave._done.clear()
        self.wants()
        self.assertEqual(self.fetched(), 1)
        episodewave._done.clear()
        tomorrow = time.time() + 86_401
        with mock.patch.object(time, "time", lambda: tomorrow):
            self.wants()
        self.assertEqual(self.fetched(), 2)

    def test_whatever_happens_it_waits_a_day(self):
        with mock.patch.object(episodewave, "_outline", side_effect=RuntimeError):
            self.wants()
        episodewave._done.clear()  # the server started anew
        self.assertIsNone(self.wants())
        self.again()
        with mock.patch.object(episodewave, "_keep", side_effect=sqlite3.OperationalError("disk")):
            self.wants()
        self.assertEqual(self.fetched(), 0, "it could not be written down")
        real = episodewave._keep
        with mock.patch.object(episodewave, "_keep", side_effect=lambda *a: real(*a) if a[2] is None else 1 / 0):
            episodewave._done.clear()
            self.wants()
            later = time.monotonic() + 80_000
            with mock.patch.object(episodewave.time, "monotonic", lambda: later):
                episodewave.want(self.number, "main")
        self.assertIsNone(episodewave._job)
        self.assertEqual(self.fetched(), 1)

    def test_it_leaves_room_on_the_line(self):
        self.assertLess(outward.SOUND.most / PACE, outward.SOUND.seconds)
        with mock.patch.object(episodewave, "PACE", len(self.sound) * 2):
            began = time.monotonic()
            self.assertIsNotNone(self.wants())
        self.assertGreater(time.monotonic() - began, 0.45)

    def test_a_day_has_an_end(self):
        with mock.patch.object(episodewave, "DAY", len(self.sound) + 10):
            self.assertIsNotNone(self.wants())
            self.again()
            self.assertIsNone(self.wants())
        self.assertEqual(len(self.ran), 2, "the outline and the levels, once")

    def test_a_full_disk(self):
        with mock.patch.object(episodewave.shutil, "disk_usage", lambda where: mock.Mock(free=len(self.sound))):
            self.assertIsNone(self.wants())
        self.assertEqual(self.ran, [])
        self.again()
        with mock.patch.object(episodewave.tempfile, "mkstemp", side_effect=OSError("disk is full")):
            self.assertIsNone(self.wants())

    def test_one_at_a_time(self):
        gate = threading.Event()
        whole = self.sound
        self.server.answers["/walk1.mp3"] = lambda h: (gate.wait(5), h.say(200, whole))
        self.plays()
        for _ in range(5):
            episodewave.want(self.number, "main")
        self.assertEqual(oct(episodewave.folder().stat().st_mode)[-3:] if episodewave.folder().is_dir() else "700", "700")
        gate.set()
        self.over()
        self.assertEqual(self.fetched(), 1)

    # ── who and when ──

    def test_only_who_follows_it(self):
        robin = profiles.add("Robin")
        self.assertIsNone(self.wants(who=robin))
        self.assertEqual(self.fetched(), 0)
        self.wants()
        self.assertIsNotNone(episodewave.get(self.number, mine=True))
        with profiles.use(robin):
            self.assertIsNone(episodewave.get(self.number, mine=True), "outside")
            self.assertIsNotNone(episodewave.get(self.number, mine=False), "at home, as what plays there")

    def test_looking_starts_nothing(self):
        path = f"/api/tracks/{self.number}/waveform"
        self.assertEqual(self.get(path)[0], 404)
        self.assertEqual(self.get(f"/api/tracks/{self.number + 1}/waveform")[0], 404)
        self.assertEqual((self.fetched(), episodewave._job), (0, None))
        self.wants()
        status, _, body = self.get(path)
        self.assertEqual((status, len(json.loads(body)["points"])), (200, 1000))
        renderers.save_settings(podcasts=False)
        self.assertEqual(self.get(path)[0], 404)

    def test_while_they_are_off(self):
        renderers.save_settings(podcasts=False)
        self.assertIsNone(self.wants())
        renderers.save_settings(podcasts=True)
        with mock.patch.object(config, "WAVEFORM", False):
            self.assertIsNone(self.wants())
        with mock.patch.object(config, "METADATA_ONLINE", False):
            self.assertIsNone(self.wants())
        self.assertEqual(self.fetched(), 0)

    def test_turned_off_in_the_middle(self):
        came, gate = threading.Event(), threading.Event()
        whole = self.sound

        def slowly(h):
            h.send_response(200)
            h.send_header("Content-Length", str(len(whole)))
            h.end_headers()
            h.wfile.write(whole[:9000])
            h.wfile.flush()
            came.set()
            gate.wait(5)
            h.wfile.write(whole[9000:])

        self.server.answers["/walk1.mp3"] = slowly
        self.plays()
        episodewave.want(self.number, "main")
        self.assertTrue(came.wait(5))
        player.switch_podcasts(False)
        gate.set()
        self.over()
        self.assertEqual(database.query("SELECT * FROM podcast_outlines WHERE points IS NOT NULL"), [])
        self.assertLess(len(self.ran), 2)
        player.switch_podcasts(True)
        self.server.answers["/walk1.mp3"] = self.publisher
        self.assertIsNone(self.wants(), "not at once")
        self.assertAlmostEqual(self.due(), episodewave.SOON, delta=30)
        self.again()
        self.assertIsNotNone(self.wants(), "and later it is made after all")

    def test_turned_off_while_ffmpeg_reads(self):
        slow = "import time\nprint('RMS_level=-3', flush=True)\ntime.sleep(60)"
        with mock.patch.object(episodewave, "_command", lambda path, kind: [shutil.which("python3"), "-c", slow]):
            self.plays()
            episodewave.want(self.number, "main")
            end = time.monotonic() + 5
            while not self.ran and time.monotonic() < end:
                time.sleep(0.01)
            time.sleep(0.1)
            began = time.monotonic()
            episodewave.stop()
            self.over()
        self.assertLess(time.monotonic() - began, 5)
        self.assertIsNone(episodewave.get(self.number, mine=False))
        self.assertAlmostEqual(self.due(), episodewave.SOON, delta=30)

    def test_cut_off_by_a_stop_of_the_server(self):
        """As for an update: the process ends before the thread can write anything."""
        came, gate = threading.Event(), threading.Event()

        def fetching(*_):
            came.set()
            gate.wait(5)
            raise RuntimeError  # what comes after a stop does not count here

        with mock.patch.object(episodewave, "_outline", side_effect=fetching):
            self.plays()
            episodewave.want(self.number, "main")
            self.assertTrue(came.wait(5))
            episodewave.stop()
            gate.set()
            self.over()
        episodewave._done.clear()  # the server started anew
        self.assertIsNone(self.wants(), "not at once")
        self.assertEqual(self.fetched(), 0)
        episodewave._done.clear()
        later = time.time() + episodewave.SOON + 1
        with mock.patch.object(time, "time", lambda: later):
            self.assertIsNotNone(self.wants(), "and not a day later")

    def test_a_stop_before_anything_was_written_down(self):
        self.plays()
        with database.lock(), mock.patch.object(episodewave, "_outline", side_effect=RuntimeError):
            episodewave.want(self.number, "main")
            episodewave.stop()  # the thread waits for the database
            database._lock.release()
            try:
                self.over()
            finally:
                database._lock.acquire()
        self.assertAlmostEqual(self.due(), episodewave.SOON, delta=30)

    def test_a_stop_ends_ffmpeg_before_it_waits(self):
        order = []
        job = episodewave._Job(self.number, "k")
        job.process = mock.Mock(kill=lambda: order.append("kill"), wait=lambda s: order.append("wait"))
        with mock.patch.object(episodewave, "_job", job), mock.patch.object(episodewave, "_sooner", lambda key: order.append("database")):
            episodewave.stop()
        self.assertEqual(order, ["kill", "database", "wait"])

    def test_a_stop_takes_no_outline_away(self):
        self.assertIsNotNone(self.wants())
        key = episodewave._key(self.number)
        with mock.patch.object(episodewave, "_job", episodewave._Job(self.number, key)):  # kept, and not quite over
            episodewave.stop()
        self.assertIsNotNone(episodewave.get(self.number, mine=False))

    def test_the_log_says_what_became_of_it(self):
        log = logging.getLogger("wax-player")
        was = log.handlers[:], log.level, log.propagate
        self.addCleanup(lambda: (setattr(log, "handlers", was[0]), log.setLevel(was[1]), setattr(log, "propagate", was[2])))
        log.handlers = []
        said = io.StringIO()
        with mock.patch.object(sys, "stdout", said):
            test_old_python.entry_point()._say_in_the_log()
            self.wants()
            self.again()
            self.sound = SVG
            self.wants()
        lines = said.getvalue().splitlines()
        self.assertEqual(lines[1], "  an episode has its waveform")
        self.assertEqual(lines[2], "  an episode has its meters")
        self.assertEqual(lines[4], "  an episode gets no waveform or meters: it is no sound that is known")
        self.assertNotIn("http", said.getvalue())

    # ── the levels, for the VU meters ──

    def bytes_of(self, got):
        return base64.b64decode(got["levels"])

    def words(self, who="main", duration=8.0, outside=False, quiet=False):
        episodewave._seen.clear()
        return episodewave.words(self.number, who, duration, outside, quiet)

    def grows(self, **how):
        return self.words(**how)["waveform_part"]

    def says(self, **how):
        """(there are levels, they are to come)"""
        said = self.words(**how)
        return said["meters"], said["meters_coming"]

    def no_levels(self):
        """As an older version left it."""
        shutil.rmtree(episodelevels.folder())
        episodewave.clean()
        episodewave._done.clear()

    def breaks(self, script):
        """Something else in place of ffmpeg's levels."""
        return mock.patch.object(episodewave, "_levels_command", lambda path, kind: [shutil.which("python3"), "-c", script])

    def test_levels_of_both_channels(self):
        left = "aevalsrc='0.5*sin(1900*t)|0.05*sin(1900*t)':d=8:s=44100"
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "a.wav"
            subprocess.run([config.FFMPEG, "-v", "error", "-f", "lavfi", "-i", left, str(out)], check=True)
            self.sound = out.read_bytes()
        self.wants()
        got = episodewave.levels(self.number, mine=False)
        self.assertEqual((got["rate"], got["frames"], got["duration"]), (20, 160, 8.0))
        rms_l, rms_r, peak_l, peak_r = self.bytes_of(got)[400:404]
        self.assertAlmostEqual(rms_l / 4 - 60, -9, delta=0.6)
        self.assertAlmostEqual(rms_r / 4 - 60, -29, delta=0.6)
        self.assertAlmostEqual(peak_l / 4 - 60, -6, delta=0.6)
        self.assertAlmostEqual(peak_r / 4 - 60, -26, delta=0.6)
        (kept,) = episodelevels._files()
        self.assertEqual((oct(kept.stat().st_mode)[-3:], oct(kept.parent.stat().st_mode)[-3:]), ("600", "700"))
        command = self.ran[1][0]
        self.assertEqual(command[command.index("-t") + 1], "21600")
        self.assertEqual(command[command.index("-codec_whitelist") + 1], episodewave.CODECS)

    def test_what_is_said_of_them(self):
        robin = profiles.add("Robin")
        self.assertEqual(self.says(), (False, True), "to come")
        self.assertEqual(self.says(quiet=True), (False, False))
        self.assertEqual(self.says(who=robin), (False, False))
        self.assertEqual(self.says(outside=True), (False, False))
        self.assertEqual(self.says(duration=6 * 3600 + 1), (False, False))
        gate = threading.Event()
        whole = self.sound
        self.server.answers["/walk1.mp3"] = lambda h: (gate.wait(5), h.say(200, whole))
        self.plays()
        episodewave.want(self.number, "main")
        self.assertEqual(self.says(), (False, True), "being made")
        gate.set()
        self.over()
        self.assertEqual(self.says(), (True, False))
        self.assertEqual(self.says(quiet=True), (True, False), "they are here")
        self.assertEqual(self.says(outside=True), (True, False))
        self.assertEqual(self.says(who=robin, outside=True), (False, False))
        with mock.patch.object(config, "WAVEFORM", False):
            self.assertEqual(self.says(), (False, False))

    def test_nothing_is_said_of_a_failure(self):
        self.sound = SVG
        self.wants()
        self.assertEqual(self.says(), (False, False))
        episodewave._done.clear()  # the server started anew
        self.assertEqual(self.says(), (False, False))

    def test_a_page_that_asks_each_second_reads_no_database(self):
        first = episodewave.words(self.number, "main", 8.0, False, False)
        with mock.patch.object(database, "query", side_effect=AssertionError):
            self.assertEqual(episodewave.words(self.number, "main", 8.0, False, False), first)

    def test_an_outline_from_before_gets_its_levels(self):
        before = self.wants()
        self.no_levels()
        self.assertIsNone(episodewave.levels(self.number, mine=False))
        self.assertEqual(self.says(), (False, True))
        self.assertEqual(self.wants(), before)
        self.assertEqual((self.fetched(), self.says()), (2, (True, False)))
        episodewave._done.clear()
        episodewave.clean()  # the next start
        self.wants()
        self.assertEqual(self.fetched(), 2)

    def test_an_outline_outlives_what_goes_wrong_with_the_levels(self):
        before = self.wants()
        self.no_levels()
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404, b"")
        self.assertEqual(self.wants(), before)
        self.assertAlmostEqual(self.due(), 3600, delta=30, msg="the publisher did not answer: the first time it is asked again soon")
        self.assertEqual(self.says(), (False, False))
        self.no_levels()
        self.server.answers["/walk1.mp3"] = self.publisher
        with self.breaks("import time\nprint('frame:0', flush=True)\ntime.sleep(60)"):
            self.plays()
            runs = len(self.ran)
            episodewave.want(self.number, "main")
            end = time.monotonic() + 5
            while len(self.ran) == runs and time.monotonic() < end:
                time.sleep(0.01)
            time.sleep(0.1)
            episodewave.stop()
            self.over()
        self.assertEqual(episodewave.get(self.number, mine=False), before)
        self.assertAlmostEqual(self.due(), episodewave.SOON, delta=30)
        self.assertEqual(self.says(), (False, False))

    def test_a_server_that_dies_in_the_levels_does_not_fetch_at_each_start(self):
        episodewave.clean()  # the start
        with mock.patch.object(episodewave, "_levels", side_effect=MemoryError):  # nothing is written down after it
            self.wants()
        self.assertIsNotNone(episodewave.get(self.number, mine=False), "the outline was kept before")
        episodewave._done.clear()
        episodewave.clean()
        self.wants()
        self.assertEqual(self.fetched(), 1)

    def test_a_stop_between_the_two(self):
        real = episodewave._whole

        def measured(levels):
            said = real(levels)
            episodewave.stop()
            return said

        with mock.patch.object(episodewave, "_whole", measured):
            self.wants()
        self.assertEqual(len(self.ran), 1, "no second ffmpeg")
        self.assertIsNotNone(episodewave.get(self.number, mine=False))
        self.assertAlmostEqual(self.due(), episodewave.SOON, delta=30)

    def test_a_file_that_is_to_blame_is_not_fetched_again(self):
        flood = "import sys\nfor i in range(9):\n  print('frame:1')\n  print('lavfi.astats.1.RMS_level=-3')\n  print('x' * 5000)"
        for script in ("raise SystemExit(1)", "print('frame:0')\nraise SystemExit(1)", "pass", flood):
            self.again()
            episodewave.clean()
            before = self.fetched()
            with self.breaks(script), mock.patch.object(episodelevels, "MOST", 80):
                self.assertIsNotNone(self.wants(), script)
                self.assertEqual([f.stat().st_size for f in episodelevels._files()], [0], script)
                self.assertIsNone(episodewave.levels(self.number, mine=False))
                self.assertEqual(self.says(), (False, False))
                episodewave._done.clear()
                with mock.patch.object(time, "time", return_value=time.time() + 90_000):
                    self.wants()
            self.assertEqual(self.fetched(), before + 1, script)

    def test_numbers_that_are_none(self):
        lines = [
            "frame:0",
            *(f"lavfi.astats.{n}.{w}_level={v}" for n, w, v in ((1, "RMS", "inf"), (2, "RMS", "nan"), (1, "Peak", "-inf"), (2, "Peak", "1e999"))),
        ]
        lines += ["frame:1", "lavfi.astats.1.RMS_level=-20", "y" * 3000 + "lavfi.astats.1.RMS_level=-1", "title=lavfi.astats.1.RMS_level=0"]
        with self.breaks(f"print({chr(10).join(lines)!r})"):
            self.wants()
        self.assertEqual(self.bytes_of(episodewave.levels(self.number, mine=False)), bytes([0, 0, 0, 0, 160, 160, 0, 0]))

    def test_a_long_one_has_none(self):
        with mock.patch.object(episodelevels, "LONGEST", 5):
            self.assertIsNotNone(self.wants())
            self.assertEqual((len(self.ran), episodelevels._files()), (1, []))
            self.assertEqual(self.says(), (False, False))
            later = time.time() + 90_000
            episodewave._done.clear()
            with mock.patch.object(time, "time", lambda: later):
                self.wants()
        self.assertEqual(self.fetched(), 1)

    def test_levels_only_for_who_follows_from_outside(self):
        robin = profiles.add("Robin")
        self.wants()
        self.assertIsNotNone(episodewave.levels(self.number, mine=True))
        with profiles.use(robin):
            self.assertIsNone(episodewave.levels(self.number, mine=True))
            self.assertIsNotNone(episodewave.levels(self.number, mine=False))
        self.assertIsNone(episodewave.levels(self.number + 999, mine=False))

    def test_room_for_so_many(self):
        for n in range(6):
            episodelevels.keep(f"{n}" * 64, 1, b"\1\2\3\4" if n % 2 else b"")
            os.utime(episodelevels._path(f"{n}" * 64, 1), (n, n))
        self.assertIsNotNone(episodelevels.get("1" * 64, 1, 1.0))  # used now
        episodelevels.prune(5 * 4096)
        self.assertEqual({f.name[0] for f in episodelevels._files()}, {"1", "3", "4", "5"}, "an empty one counts too")
        episodelevels.keep("5" * 64, 2, b"\1\2\3\4")
        self.assertEqual([f.name[64:] for f in episodelevels._files() if f.name[0] == "5"], ["-2"], "another file: the one before goes")
        episodelevels.tidy({"5" * 64})
        self.assertEqual([f.name[0] for f in episodelevels._files()], ["5"])
        (episodelevels.folder() / ".half").write_bytes(b"x")
        episodelevels.clean()
        self.assertEqual(len(list(episodelevels.folder().iterdir())), 1)
        episodelevels._path("5" * 64, 2).write_bytes(zlib.compress(b"\1" * (episodelevels.MOST + 40)))
        self.assertIsNone(episodelevels.get("5" * 64, 2, 1.0), "more than there can be")

    # ── what is kept ──

    def test_it_is_the_episodes_and_not_its_numbers(self):
        self.wants()
        with database.lock():
            c = database.conn()
            c.execute("UPDATE u.podcast_episodes SET key = 'another' WHERE id = 1")
            c.commit()
        self.assertIsNone(episodewave.get(self.number, mine=False))
        with database.lock():
            podcasts.tidy(c)
            c.commit()
        self.assertEqual(database.query("SELECT * FROM podcast_outlines"), [])

    def test_it_goes_with_the_podcast(self):
        self.wants()
        kept = database.query("SELECT key FROM podcast_outlines")
        self.assertNotIn("example", str(kept))
        with database.lock():
            c = database.conn()
            podcasts.tidy(c)
            self.assertEqual(len(database.query("SELECT * FROM podcast_outlines")), 1)
            c.execute("UPDATE u.podcast_follows SET ended = 1 /* every profile */")
            podcasts.tidy(c)
            c.commit()
        self.assertEqual(database.query("SELECT * FROM podcast_outlines"), [])

    def test_the_server_starts_whatever_goes_wrong(self):
        self.wants()
        shutil.rmtree(episodelevels.folder())
        with mock.patch.object(Path, "mkdir", side_effect=OSError(28, "no space")), self.assertLogs("wax-player", "WARNING"):
            episodewave.clean()
        episodelevels.folder().write_bytes(b"a file in its place")
        with self.assertLogs("wax-player", "WARNING"):
            episodewave.clean()
        episodelevels.folder().unlink()
        with mock.patch.object(database, "conn", side_effect=sqlite3.OperationalError("full")), self.assertLogs("wax-player", "WARNING"):
            episodewave.clean()
        self.assertFalse(episodelevels.folder().exists(), "the next start looks at the outlines again")
        episodewave.clean()
        self.assertTrue(episodelevels.folder().is_dir())
        self.assertLess(self.due(), 0)

    def test_ffmpeg_ended_by_the_system_says_nothing_of_the_file(self):
        for ends, says in (("exit 255", None), ("kill -TERM $$", None), ("kill -KILL $$", None), ("exit 1", False), ("kill -SEGV $$", False)):
            with self.subTest(ends), mock.patch.object(episodewave, "_levels_command", return_value=["/bin/sh", "-c", ends]):
                self.again()
                self.assertIsNotNone(self.wants(), "the outline stays")
                known = episodelevels.known(episodewave._key(self.number), len(self.sound))
                self.assertIs(known, says, "kept as one that has none only when the file is to blame")
                self.assertAlmostEqual(self.due(), episodewave.AGAIN, delta=60)

    def test_a_stop_just_before_the_outline_is_written(self):
        real = episodewave._whole
        seen = []

        def measure(*a):
            got = real(*a)
            episodewave.stop()
            return got

        def levels(job, *_):  # the server is gone before it gets here
            seen.append(self.due())
            raise episodewave._No("stopped", episodewave.SOON)

        with mock.patch.object(episodewave, "_whole", measure), mock.patch.object(episodewave, "_levels", levels):
            self.assertIsNotNone(self.wants())
        self.assertAlmostEqual(seen[0], episodewave.SOON, delta=60)

    def test_what_a_stop_has_left(self):
        episodewave.clean()
        episodewave.folder().mkdir()
        (episodewave.folder() / "tmpabc").write_bytes(b"left")
        episodewave.clean()
        self.assertEqual(list(episodewave.folder().glob("*")), [])


if __name__ == "__main__":
    unittest.main()
