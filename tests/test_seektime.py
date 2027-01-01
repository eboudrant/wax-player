"""Seeking by time: the byte where a time starts, in FLAC (a long silence in the middle, like a hidden track), MP3, WAV, AIFF."""

import io
import shutil
import struct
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
    def _frame_header(number: int, variable: bool = False) -> bytes:
        """A FLAC frame header: 4096 samples, 44.1 kHz, stereo, 16 bit, frame `number` (< 128), or sample `number` with
        the variable block size bit."""
        head = bytes([0xFF, 0xF9 if variable else 0xF8, 0xC9, 0x18, number])
        return head + bytes([seektime._crc8(head)])

    def _flac_with(self, inside: bytes, where: range, variable: bool = False) -> tuple[bytes, list[int]]:
        """A FLAC of 100 frames, with `inside` in the audio bytes of the frames in `where`, and where each frame starts.
        Frames are numbered from 0, or, with a variable block size, by their first sample (blocks of one sample, so the
        numbers stay under 128)."""
        frames = 100
        count = 1 if variable else 4096
        info = struct.pack(">HH", 16 if variable else count, 4096) + bytes(6)
        info += ((44100 << 44) | (1 << 41) | (15 << 36) | frames * count).to_bytes(8, "big") + bytes(16)
        data, starts = b"fLaC" + bytes([0x80, 0, 0, len(info)]) + info, []
        for n in range(frames):
            starts.append(len(data))
            if variable:
                head = bytes([0xFF, 0xF9, 0x69, 0x18, n, 0])  # the block size, less one, in a byte of its own
                data += head + bytes([seektime._crc8(head)])
            else:
                data += self._frame_header(n)
            data += bytes(4000) + (inside if n in where else b"") + bytes(4000)
        return data, starts

    def _assert_every_seek_lands(self, data: bytes, starts: list[int], count: int = 4096):
        for n, start in enumerate(starts):
            found = seektime._flac_byte_at(io.BytesIO(data), len(data), (n + 0.5) * count / 44100)
            self.assertEqual(found, (start, n * count / 44100), f"frame {n}")

    def test_audio_bytes_that_look_like_a_frame_of_the_other_kind(self):
        """Noise can spell a frame header, its CRC-8 too. One with the variable block size bit names a sample: 4 here, so
        it looked like a frame before any time asked for, and a seek to 3 s played from there, as if it were 0 s."""
        self._assert_every_seek_lands(*self._flac_with(self._frame_header(4, variable=True), range(100)))

    def test_audio_bytes_that_look_like_a_frame_of_the_same_kind(self):
        for number, where in ((0, range(40, 100)), (4, range(40, 100)), (50, range(60, 100)), (98, range(60)), (99, range(60))):
            with self.subTest(number=number):
                self._assert_every_seek_lands(*self._flac_with(self._frame_header(number), where))

    def test_a_variable_block_size_stream(self):
        for inside in (b"", self._frame_header(0), self._frame_header(4, variable=True)):
            with self.subTest(inside=inside):
                self._assert_every_seek_lands(*self._flac_with(inside, range(100), variable=True), count=1)

    def test_the_block_size_in_a_header(self):
        for code, more, samples in ((1, b"", 192), (2, b"", 576), (5, b"", 4608), (6, b"\x0f", 16), (7, b"\x0f\xff", 4096), (8, b"", 256), (15, b"", 32768)):
            head = bytes([0xFF, 0xF9, code << 4 | 9, 0x18, 0xC2, 0x80]) + more  # sample 128, in two bytes
            buf = head + bytes([seektime._crc8(head)]) + bytes(8)
            self.assertEqual(seektime._flac_frame_at(buf, 0, 4096), 128, f"code {code}")
            self.assertEqual(seektime._flac_block_samples(buf, 0), samples, f"code {code}")

    def test_fixed_blocksize_frames_count_in_whole_blocks(self):
        self.assertEqual(seektime._flac_frame_at(self._frame_header(100) + bytes(8), 0, 4096), 409600)

    def test_a_header_past_the_last_sample_is_a_false_sync(self):
        buf = bytes(10) + self._frame_header(100) + bytes(100) + self._frame_header(101) + bytes(100)
        self.assertEqual(seektime._flac_first_frame_after(io.BytesIO(buf), 0, len(buf), 4096), (10, 409600))
        self.assertIsNone(seektime._flac_first_frame_after(io.BytesIO(buf), 0, len(buf), 4096, total=1000))

    def test_a_header_cut_before_its_check_byte_is_none(self):
        head = bytes([0xFF, 0xF8, 0x79, 0x18, 1, 0x0F])  # a block size of two bytes, of which one is there
        self.assertIsNone(seektime._flac_frame_at(head, 0, 4096))

    @staticmethod
    def _info(rate: int, maxbs: int) -> bytes:
        info = struct.pack(">HH", 16, maxbs) + bytes(6) + ((rate << 44) | (1 << 41) | (15 << 36)).to_bytes(8, "big") + bytes(16)
        return b"fLaC" + bytes([0x80, 0, 0, len(info)]) + info

    def test_a_flac_without_a_rate_or_without_a_block_size_is_not_sought(self):
        for rate, maxbs in ((0, 4096), (44100, 0)):
            with self.assertRaisesRegex(seektime.SeekError, "without a sample rate"):
                seektime._flac_byte_at(io.BytesIO(self._info(rate, maxbs)), 100, 1.0)
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "a.flac"
            for rate, maxbs, found in ((0, 4096, (0, 0)), (44100, 0, None)):
                f.write_bytes(self._info(rate, maxbs))
                with mock.patch.object(seektime, "_flac_first_frame_after", return_value=found):
                    self.assertIsNone(seektime.time_of_byte(f, 0), (rate, maxbs))

    def test_the_walk_forward_stops_at_a_frame_that_does_not_go_forward(self):
        data = self._info(10, 4096) + bytes(100)
        first = len(data) - 100
        for nxt, want in ([(first + 5, 10), None], (first + 5, 1.0)), ([(first + 5, 0)], (first, 0.0)), ([(first + 5, 99)], (first, 0.0)):
            with mock.patch.object(seektime, "_flac_first_frame_after", side_effect=nxt):
                self.assertEqual(seektime._flac_byte_at(io.BytesIO(data), first, 2.0), want, nxt)

    def test_a_damaged_file_is_a_seek_error(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "cut.flac"
            f.write_bytes(b"fLaC" + bytes([0x80, 0, 0, 34]) + b"\x10")  # STREAMINFO cut after one byte
            with self.assertRaises(seektime.SeekError):
                seektime.byte_at(f, 10)
            with self.assertRaises(seektime.SeekError):
                seektime.time_of_byte(f, 100)


class MadeByHandTest(unittest.TestCase):
    """WAV, AIFF, MP3 and damaged files written byte for byte."""

    # an MPEG-1 layer III frame of 128 kbit/s at 44.1 kHz: 417 bytes
    FRAME = b"\xff\xfb\x90\x00" + bytes(413)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)

    def file(self, name: str, data: bytes) -> Path:
        f = self.dir / name
        f.write_bytes(data)
        return f

    def refused(self, name: str, data: bytes, words: str):
        with self.subTest(name=name, words=words), self.assertRaisesRegex(seektime.SeekError, words):
            seektime.byte_at(self.file(name, data), 1.0, 10.0)

    @staticmethod
    def chunk(cid: bytes, data: bytes, order: str = "<") -> bytes:
        return cid + struct.pack(order + "I", len(data)) + data + bytes(len(data) % 2)

    def test_what_cannot_be_sought_says_why(self):
        self.refused("a.flac", b"RIFF" + bytes(20), "not a FLAC file")
        self.refused("b.flac", b"fLaC" + bytes([1, 0, 0, 0]), "metadata cut short")
        self.refused("c.flac", b"fLaC" + bytes([0x81, 0, 0, 0]), "without a sample rate")
        self.refused("a.mp3", bytes(3000), "no MP3 frame")
        self.refused("a.wav", b"RIFF\0\0\0\0WAVE", "no data chunk")
        self.refused("b.wav", b"RIFF\0\0\0\0WAVE" + self.chunk(b"data", bytes(8)), "WAV without a format")
        self.refused("c.wav", b"RIFF\0\0\0\0WAVE" + self.chunk(b"fmt ", bytes(4)), "cannot be read for seeking")
        self.refused("a.aiff", b"FORM\0\0\0\0AIFF", "no sound data chunk")
        self.refused("b.aif", b"FORM\0\0\0\0AIFF" + self.chunk(b"SSND", bytes(16), ">"), "AIFF without a format")
        self.refused("a.m4a", bytes(20), "no time seek for .m4a")

    def test_a_short_mp3_ends_where_the_file_does(self):
        f = self.file("a.mp3", b"\xff\xfb\x10\x00" + bytes(100) + b"\xff\xfb\x10\x00")
        with mock.patch.object(seektime, "_mp3_frame", side_effect=lambda buf, i: (104, 44100, 1152) if i in (0, 104) else None):
            self.assertEqual(seektime.byte_at(f, 0, 10)[0], 0)

    def test_a_table_of_contents_that_is_cut_off_is_none(self):
        self.assertIsNone(seektime._xing_toc(b"Xing" + (4).to_bytes(4, "big") + bytes(99), 0))

    def test_a_format_with_half_of_it_missing(self):
        for name, channels, align in (("rate", 0, 2), ("align", 10, 0)):
            fmt = struct.pack("<HHIIHH", 1, 1, channels, 0, align, 16)
            self.refused(f"{name}.wav", b"RIFF\0\0\0\0WAVE" + self.chunk(b"fmt ", fmt) + self.chunk(b"data", bytes(8)), "WAV without a format")
        rate = bytes([0x40, 0x02, 0xA0]) + bytes(7)
        head = b"FORM\0\0\0\0AIFF" + self.chunk(b"COMM", struct.pack(">hIh", 0, 50, 16) + rate, ">")
        self.refused("c.aiff", head + self.chunk(b"SSND", bytes(16), ">"), "AIFF without a format")
        self.assertGreaterEqual(seektime._ieee_extended(bytes(2) + (1 << 63).to_bytes(8, "big")), 0.0)

    def test_wav_past_other_chunks_and_never_past_the_end(self):
        fmt = struct.pack("<HHIIHH", 1, 1, 10, 20, 2, 16)
        head = b"RIFF\0\0\0\0WAVE" + self.chunk(b"LIST", b"odd") + self.chunk(b"fmt ", fmt)
        f = self.file("a.wav", head + self.chunk(b"data", bytes(100)))
        data = len(head) + 8
        self.assertEqual(seektime.byte_at(f, 2.0), (data + 40, 2.0))
        self.assertEqual(seektime.byte_at(f, 100.0), (data + 98, 4.9), "the last sample")

    def test_aiff_with_an_offset_and_a_chunk_before(self):
        rate = bytes([0x40, 0x02, 0xA0]) + bytes(7)  # 10 Hz as an 80-bit number
        head = b"FORM\0\0\0\0AIFF" + self.chunk(b"NAME", b"odd", ">") + self.chunk(b"COMM", struct.pack(">hIh", 1, 50, 16) + rate, ">")
        f = self.file("a.aiff", head + self.chunk(b"SSND", struct.pack(">II", 4, 0) + bytes(104), ">"))
        data = len(head) + 16
        self.assertEqual(seektime.byte_at(f, 2.0), (data + 4 + 40, 2.0))
        self.assertEqual(seektime.byte_at(f, 100.0), (data + 4 + 98, 4.9))
        self.assertEqual(seektime._ieee_extended(bytes(10)), 0.0)

    def test_mp3_past_its_tags_by_proportion(self):
        tag = b"ID3\x03\x00\x00\x00\x00\x01\x00" + bytes(128)
        f = self.file("a.mp3", tag + self.FRAME * 100 + b"TAG" + bytes(125))
        for seconds, duration, frame in ((0, 10, 0), (5, 10, 50), (99, 10, 99), (-3, 10, 0), (5, 0, 0)):
            with self.subTest(seconds=seconds, duration=duration):
                offset, at = seektime.byte_at(f, seconds, duration)
                self.assertEqual(at, seconds)
                self.assertEqual((offset - len(tag)) % 417, 0, "the start of a frame")
                self.assertLessEqual(abs((offset - len(tag)) // 417 - frame), 1)

    def test_mp3_with_a_table_of_contents(self):
        # the table says that half the time is already three quarters of the way
        toc = bytes(i * 192 // 50 if i < 50 else 192 + (i - 50) * 63 // 50 for i in range(100))
        for flags, before in ((4, b""), (7, bytes(8))):
            head = b"Xing" + flags.to_bytes(4, "big") + before + toc
            f = self.file(f"{flags}.mp3", self.FRAME[:36] + head + self.FRAME[36 + len(head) :] + self.FRAME * 99)
            half, _ = seektime.byte_at(f, 5, 10)
            self.assertAlmostEqual(half / f.stat().st_size, 0.75, delta=0.02, msg=str(flags))
            self.assertGreaterEqual(seektime.byte_at(f, 10, 10)[0], half)
        none = self.file("none.mp3", self.FRAME[:36] + b"Info" + bytes(8) + self.FRAME[48:] + self.FRAME * 99)
        self.assertAlmostEqual(seektime.byte_at(none, 5, 10)[0] / none.stat().st_size, 0.5, delta=0.02, msg="a header without a table")

    def test_no_frame_where_the_guess_lands(self):
        f = self.file("a.mp3", self.FRAME * 2 + bytes(100_000))
        self.assertEqual(seektime.byte_at(f, 5, 10), (f.stat().st_size // 2, 5))

    def test_a_flac_that_does_not_say_its_length(self):
        data, starts = HintAndFrameTest()._flac_with(b"", range(0))
        unknown = data[:21] + bytes([data[21] & 0xF0]) + bytes(4) + data[26:]
        self.assertEqual(seektime._flac_info(io.BytesIO(unknown))[2], 0)
        f = self.file("a.flac", unknown)
        self.assertEqual(seektime.byte_at(f, 10 * 4096 / 44100 + 0.01), (starts[10], 10 * 4096 / 44100))
        self.assertIn(seektime.byte_at(f, 999.0)[0], starts[-2:], "near the end: nothing says where the last frame ends")

    def test_headers_that_are_none(self):
        for bad in (
            b"\xff\xfb",
            b"\x00\xfb\x90\x00",
            b"\xff\x1b\x90\x00",
            b"\xff\xeb\x90\x00",
            b"\xff\xfb\xf0\x00",
            b"\xff\xfb\x00\x00",
            b"\xff\xfb\x9c\x00",
            b"\xff\xfd\x90\x00",
        ):
            self.assertIsNone(seektime._mp3_frame(bad, 0), bad)
        self.assertEqual(seektime._mp3_frame(b"\xff\xf3\x90\x00", 0), (261, 22050, 576), "MPEG-2")
        good = HintAndFrameTest._frame_header(3) + bytes(8)
        self.assertEqual(seektime._flac_frame_at(good, 0, 16), 48)
        for at, value in ((0, 0), (1, 0xF0), (2, 0x09), (2, 0xCF), (3, 0xB8), (3, 0x19), (4, 0x80), (4, 0xFF), (5, good[5] ^ 1)):
            bad = bytearray(good)
            bad[at] = value
            self.assertIsNone(seektime._flac_frame_at(bytes(bad), 0, 16), (at, value))
        self.assertIsNone(seektime._flac_frame_at(good[:5], 0, 16))
        self.assertIsNone(seektime._utf8_number(b"\xc2\x00", 0), "not a following byte")
        self.assertIsNone(seektime._utf8_number(b"\xc2", 0), "cut short")

    def test_the_time_of_a_byte_is_flacs_alone(self):
        data, starts = HintAndFrameTest()._flac_with(b"", range(0))
        f = self.file("a.flac", data)
        self.assertAlmostEqual(seektime.time_of_byte(f, starts[3] + 1), 4 * 4096 / 44100)
        self.assertEqual(seektime.time_of_byte(f, 0), 0.0, "before the audio: its first frame")
        self.assertIsNone(seektime.time_of_byte(f, len(data)))
        self.assertIsNone(seektime.time_of_byte(self.file("a.mp3", self.FRAME), 10))
        self.assertIsNone(seektime.time_of_byte(self.file("b.flac", b"fLaC" + bytes([0x81, 0, 0, 0])), 10))
        self.assertEqual(seektime._flac_byte_at(io.BytesIO(data), len(data), 999.0)[0], starts[-1], "past the end: the last frame")


if __name__ == "__main__":
    unittest.main()
