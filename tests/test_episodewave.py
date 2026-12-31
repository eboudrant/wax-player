"""The outline of an episode (server/episodewave.py): fetched once whole from a pretend publisher, read by the real ffmpeg, an invented podcast."""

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
from pathlib import Path
from unittest import mock

import test_old_python
import test_podcastrelay

from server import config, database, episodewave, outward, player, podcastrelay, podcasts, profiles, renderers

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
        for name, value in (("_job", None), ("_done", {}), ("_fetched", []), ("PACE", 1e9)):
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
        """As if nothing was tried yet."""
        episodewave._done.clear()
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
        self.assertEqual((self.fetched(), len(self.ran)), (1, 1), "once and for all")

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
        command, kw = self.ran[0]
        self.assertEqual(set(kw["env"]), {"PATH"})
        self.assertFalse([w for w in command if "://" in w or "example" in w])
        for word, value in (("-protocol_whitelist", "file"), ("-format_whitelist", "mp3"), ("-f", "mp3"), ("-codec_whitelist", episodewave.CODECS)):
            i = command.index(word)
            self.assertEqual(command[i + 1], value)
            self.assertLess(i, command.index("-i"))
        self.assertTrue(command[command.index("-i") + 1].startswith(f"file:{episodewave.folder()}"))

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
        self.assertEqual(self.ran, [], "only a whole file is read")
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
        self.assertEqual(self.ran, [])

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
            mock.patch.object(episodewave, "MOST_SECONDS", 0.3),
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
        self.assertEqual(len(self.ran), 1)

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
        self.assertEqual((self.ran, database.query("SELECT * FROM podcast_outlines WHERE points IS NOT NULL")), ([], []))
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
        self.assertEqual(lines[3], "  an episode gets no waveform: it is no sound that is known")
        self.assertNotIn("http", said.getvalue())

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

    def test_what_a_stop_has_left(self):
        episodewave.clean()
        episodewave.folder().mkdir()
        (episodewave.folder() / "tmpabc").write_bytes(b"left")
        episodewave.clean()
        self.assertEqual(list(episodewave.folder().glob("*")), [])


if __name__ == "__main__":
    unittest.main()
