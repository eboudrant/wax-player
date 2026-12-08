"""Seeking by time: the byte where a time starts, in FLAC (a long silence in the middle, like a hidden track), MP3, WAV, AIFF."""

import io
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

from server import seektime

FFMPEG = shutil.which("ffmpeg")


def _make(path: Path, filters: str, *args: str):
    subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", filters, *args, str(path)], check=True)


# 5 s of noise, 40 s of silence, 5 s of noise: the silence takes almost no bytes, so a guess from the file size is wrong
HIDDEN_TRACK = "anoisesrc=d=5:a=0.5[a];anullsrc=r=44100:cl=mono,atrim=0:40[b];anoisesrc=d=5:a=0.5[c];[a][b][c]concat=n=3:v=0:a=1"


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class SeekTimeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        d = Path(cls.tmp.name)
        cls.flac = d / "hidden.flac"
        subprocess.run([FFMPEG, "-v", "error", "-y", "-filter_complex", HIDDEN_TRACK, "-ar", "44100", str(cls.flac)], check=True)
        cls.flac_no_table = d / "no-table.flac"
        subprocess.run([FFMPEG, "-v", "error", "-y", "-i", str(cls.flac), "-c", "copy", "-write_seektable", "0", str(cls.flac_no_table)], check=False)
        cls.mp3_cbr, cls.mp3_vbr = d / "cbr.mp3", d / "vbr.mp3"
        _make(cls.mp3_cbr, "sine=frequency=440:duration=20", "-b:a", "128k")
        _make(cls.mp3_vbr, "anoisesrc=d=20:a=0.3", "-q:a", "2")
        cls.wav, cls.aiff = d / "a.wav", d / "a.aiff"
        _make(cls.wav, "sine=frequency=440:duration=10", "-ac", "2")
        _make(cls.aiff, "sine=frequency=440:duration=10", "-ac", "2", "-c:a", "pcm_s24be")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_flac_lands_on_the_frame_of_that_time(self):
        size = self.flac.stat().st_size
        for t in (0, 3, 20, 46, 49.5):
            offset, at = seektime.byte_at(self.flac, t)
            self.assertLessEqual(at, t + 0.001)
            self.assertGreater(at, t - 0.2, f"{t}s: the frame that holds it")
            with self.flac.open("rb") as fh:
                fh.seek(offset)
                self.assertEqual(fh.read(2)[:1], b"\xff", "a frame header")
        # a guess from the file size would land in the last noise for 25 s (the middle of the silence): far too late
        mid, _ = seektime.byte_at(self.flac, 25)
        self.assertLess(mid, size * 0.6)

    def test_flac_without_a_seek_table(self):
        if not self.flac_no_table.exists():
            self.skipTest("this ffmpeg cannot write a FLAC without a seek table")
        offset, at = seektime.byte_at(self.flac_no_table, 46)
        self.assertAlmostEqual(at, 46, delta=0.2)

    def test_mp3(self):
        for f, dur in ((self.mp3_cbr, 20.0), (self.mp3_vbr, 20.0)):
            size = f.stat().st_size
            last = 0
            for t in (2, 10, 18):
                offset, _ = seektime.byte_at(f, t, dur)
                self.assertGreater(offset, last, f.name)
                self.assertLess(offset, size)
                with f.open("rb") as fh:
                    fh.seek(offset)
                    head = fh.read(2)
                self.assertEqual((head[0], head[1] & 0xE0), (0xFF, 0xE0), f"{f.name} {t}s: a frame sync")
                last = offset
        offset, _ = seektime.byte_at(self.mp3_cbr, 10, 20.0)
        self.assertAlmostEqual(offset / self.mp3_cbr.stat().st_size, 0.5, delta=0.05, msg="constant bitrate: half way")

    def test_wav_and_aiff_are_exact(self):
        for f, frame_bytes in ((self.wav, 4), (self.aiff, 6)):  # stereo 16 bit, stereo 24 bit
            data, at0 = seektime.byte_at(f, 0)
            offset, at = seektime.byte_at(f, 2.5)
            self.assertEqual((at0, at), (0, 2.5), f.name)
            self.assertEqual(offset - data, int(2.5 * 44100) * frame_bytes, f.name)

    def test_a_lost_byte_request_after_a_seek_is_corrected(self):
        """The Evo picks a seek's byte itself and gets lost in a long silence: the next request is answered from the
        frame of the time wax-player asked for."""
        from server.handler import Handler

        lost, _ = seektime.byte_at(self.flac, 46)  # where the renderer's pick lands: the last noise
        seektime.hint(7, 25.0)  # wax-player asked for 25 s, in the silence
        start = Handler._corrected_start(None, self.flac, 7, lost, 50.0)
        exact, at = seektime.byte_at(self.flac, 25)
        self.assertEqual(start, exact)
        self.assertAlmostEqual(at, 25, delta=0.2)
        self.assertEqual(Handler._corrected_start(None, self.flac, 7, lost, 50.0), lost, "once: later requests are the renderer's")
        near, _ = seektime.byte_at(self.flac, 46.5)
        seektime.hint(7, 47.0)
        self.assertEqual(Handler._corrected_start(None, self.flac, 7, near, 50.0), near, "close enough: left as it is")
        seektime.hint(7, 25.0)
        self.assertEqual(Handler._corrected_start(None, self.flac, 8, lost, 50.0), lost, "another track: not touched")
        seektime._hints.clear()

    def test_other_files(self):
        with self.assertRaises(seektime.SeekError):
            seektime.byte_at(Path(__file__), 1)


class HintAndFrameTest(unittest.TestCase):
    """No audio files needed: the seek's hint between the player and the media server, FLAC frame headers."""

    def tearDown(self):
        seektime._hints.clear()

    def test_a_hint_is_taken_once_expires_and_can_be_dropped(self):
        seektime.hint(5, 30.0)
        self.assertEqual(seektime.take_hint(5), 30.0)
        self.assertIsNone(seektime.take_hint(5), "once")
        seektime.hint(5, 30.0)
        with mock.patch("server.seektime.time.time", return_value=time.time() + seektime.HINT_SECONDS + 1):
            self.assertIsNone(seektime.take_hint(5), "too old: the request is not the seek's")
        seektime.hint(5, 30.0)
        seektime.drop_hint(5)
        self.assertIsNone(seektime.take_hint(5), "dropped: the seek was refused")

    @staticmethod
    def _frame_header(number: int) -> bytes:
        """A fixed-blocksize FLAC frame header: 4096 samples, 44.1 kHz, stereo, 16 bit, frame `number` (< 128)."""
        head = bytes([0xFF, 0xF8, 0xC9, 0x18, number])
        return head + bytes([seektime._crc8(head)])

    def test_fixed_blocksize_frames_count_in_whole_blocks(self):
        self.assertEqual(seektime._flac_frame_at(self._frame_header(100) + bytes(8), 0, 4096), 409600)

    def test_a_header_past_the_last_sample_is_a_false_sync(self):
        buf = bytes(10) + self._frame_header(100) + bytes(100)
        self.assertEqual(seektime._flac_first_frame_after(io.BytesIO(buf), 0, len(buf), 4096), (10, 409600))
        self.assertIsNone(seektime._flac_first_frame_after(io.BytesIO(buf), 0, len(buf), 4096, total=1000))

    def test_a_damaged_file_is_a_seek_error(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "cut.flac"
            f.write_bytes(b"fLaC" + bytes([0x80, 0, 0, 34]) + b"\x10")  # STREAMINFO cut after one byte
            with self.assertRaises(seektime.SeekError):
                seektime.byte_at(f, 10)
            with self.assertRaises(seektime.SeekError):
                seektime.time_of_byte(f, 100)


if __name__ == "__main__":
    unittest.main()
