"""The reader of tags in Python (server/tagread.py): the same as ffprobe on files of every kind, and an end to whatever a stranger's file asks for."""

import random
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

from server import config, media, tagread, tags

SAID = {
    "title": "Ágætis 1",
    "artist": "Mara",
    "album": "Two rooms",
    "album_artist": "Various",
    "track": "3/9",
    "disc": "2/2",
    "date": "2019-05-01",
    "genre": "Jazz",
}
KINDS = {
    "a.flac": (),
    "hi.flac": ("-ar", "96000", "-sample_fmt", "s32"),
    "a.mp3": ("-b:a", "128k"),
    "v22.mp3": ("-b:a", "96k", "-ac", "1", "-id3v2_version", "3"),
    "old.mp3": ("-b:a", "128k", "-id3v2_version", "0", "-write_id3v1", "1"),
    "aac.m4a": ("-c:a", "aac"),
    "alac.m4a": ("-c:a", "alac"),
    "a.wav": ("-write_id3v2", "1"),
    "a.aiff": ("-write_id3v2", "1"),
}
WITH_PICTURE = ("a.flac", "a.mp3", "aac.m4a", "alac.m4a", "a.aiff")


def _be(n: int, size: int = 4) -> bytes:
    return n.to_bytes(size)


@unittest.skipUnless(shutil.which(config.FFMPEG) and shutil.which(config.FFPROBE), "needs ffmpeg")
class AsFfprobe(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.dir = Path(cls.tmp.name)
        cls.cover = cls.dir / "cover.jpg"
        make = [config.FFMPEG, "-nostdin", "-v", "error", "-y"]
        subprocess.run([*make, "-f", "lavfi", "-i", "color=c=orange:s=120x90", "-frames:v", "1", str(cls.cover)], check=True)
        words = [w for k, v in SAID.items() for w in ("-metadata", f"{k}={v}")]
        for name, how in KINDS.items():
            picture = ("-i", str(cls.cover), "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic") if name in WITH_PICTURE else ()
            subprocess.run([*make, "-f", "lavfi", "-i", "sine=duration=3.7:sample_rate=44100", *picture, *words, *how, str(cls.dir / name)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_the_same_words_the_same_picture(self):
        for name in KINDS:
            with self.subTest(name):
                wanted = tags.parse_probe(media.about(self.dir / name))
                said, picture = tagread.read(self.dir / name)
                got = tags.parse_probe(said)
                self.assertAlmostEqual(got.pop("duration"), wanted.pop("duration"), delta=0.06)
                self.assertEqual(got, wanted)
                self.assertEqual(picture, self.cover.read_bytes() if name in WITH_PICTURE else b"")
                self.assertEqual(tagread.read(self.dir / name, picture=False), (said, b""))

    def test_broken_ones_end_in_nothing(self):
        """Changed by chance, but the same each time: read, or No, and never long."""
        by, broken = random.Random(1), self.dir / "broken"
        for name in KINDS:
            whole = (self.dir / name).read_bytes()[:60_000]
            for _ in range(120):
                b = bytearray(whole[: by.choice((len(whole), by.randrange(12, 5000)))])
                for _ in range(by.randrange(1, 12)):
                    b[by.randrange(min(len(b), 3000))] = by.choice((0, 255, 127, by.randrange(256)))
                broken.write_bytes(b)
                began = time.monotonic()
                try:
                    tags.parse_probe(tagread.read(broken)[0])
                except tagread.No:
                    pass
                self.assertLess(time.monotonic() - began, 2, name)


class AnEnd(unittest.TestCase):
    """To the sizes, the pieces and the time."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.file = Path(tmp.name) / "a"

    def no(self, *pieces: bytes, long: int = 0):
        with self.file.open("wb") as f:
            f.write(b"".join(pieces))
            if long:
                f.truncate(long)  # a file with a hole: long, and no place taken
        began = time.monotonic()
        with self.assertRaises(tagread.No) as e:
            tagread.read(self.file)
        self.assertLess(time.monotonic() - began, tagread.SECONDS + 1)
        return str(e.exception)

    def test_sizes_that_are_only_said(self):
        for name, b in {
            "flac": b"fLaC" + b"\x04\xff\xff\xff" + b"x" * 100,
            "a tag": b"ID3\x03\0\0\x7f\x7f\x7f\x7f" + b"x" * 100,
            "m4a": _be(24) + b"ftypM4A " + bytes(12) + _be(0x7FFFFFF0) + b"moov" + bytes(100),
            "m4a, a long size": _be(24) + b"ftypM4A " + bytes(12) + _be(1) + b"moov" + _be(2**62, 8) + bytes(100),
            "wav": b"RIFF\0\0\0\0WAVE" + b"LIST\xff\xff\xff\x7fINFO",
        }.items():
            with self.subTest(name):
                self.no(b)

    def test_nothing_large_is_taken(self):
        taken = []
        real = tagread._File.some
        with mock.patch.object(tagread._File, "some", lambda f, n: taken.append(n) or real(f, n)):
            self.assertEqual(self.no(_be(24) + b"ftypM4A " + bytes(12) + _be(tagread.INDEX + 100) + b"moov", long=2 * tagread.INDEX), "too large")
            self.assertEqual(
                self.no(b"fLaC", *([b"\x04" + _be(tagread.MOST - 1, 3)] if tagread.MOST < 2**24 else [b"\x04\xff\xff\xff"]), long=10_000), "too large"
            )
        self.assertLess(max(taken), 1000)
        with mock.patch.object(tagread, "ALL", 1000):
            self.assertEqual(self.no(b"fLaC" + (b"\x04" + _be(600, 3) + bytes(600)) * 3), "too large")

    def test_a_large_picture_is_jumped_over(self):
        taken = []
        real = tagread._File.some
        about = bytes(10) + (44100 << 44 | 1 << 41 | 15 << 36 | 44100).to_bytes(8) + bytes(16)
        self.file.write_bytes(b"fLaC\0" + _be(len(about), 3) + about + b"\x86" + _be(3_000_000, 3) + bytes(3_000_000))
        with mock.patch.object(tagread._File, "some", lambda f, n: taken.append(n) or real(f, n)):
            said, _ = tagread.read(self.file, picture=False)
        self.assertLess(sum(taken), 1000)
        self.assertEqual(len(said["streams"]), 2, "and said to be there")

    def test_a_gain_written_to_be_tried_over_and_over(self):
        def mp3(words):
            frame = b"TXXX" + _be(len(words) + 1) + bytes(3) + words
            tag = bytes(len(frame) >> n & 127 for n in (21, 14, 7, 0))
            return b"ID3\x03\0\0" + tag + frame + (b"\xff\xfb\x90\x00" + bytes(413)) * 5

        self.file.write_bytes(mp3(b"replaygain_album_gain" + b"." * 99_000))
        began = time.monotonic()
        self.assertEqual(tagread.read(self.file)[0]["format"]["tags"], {})
        self.assertLess(time.monotonic() - began, 1)
        for words in (b"REPLAYGAIN_ALBUM_GAIN\0-6.54 dB", b"replaygain_album_gain\0\0+3 dB"):
            self.file.write_bytes(mp3(words))
            self.assertIn("dB", tagread.read(self.file)[0]["format"]["tags"]["replaygain_album_gain"])

    def test_a_length_that_is_nonsense(self):
        for samples, wanted in ((2**32 - 1, 0), (90, 90)):  # one a second
            comm = b"\0\2" + _be(samples) + b"\0\x10" + b"\x3f\xff\x80" + bytes(7)
            self.file.write_bytes(b"FORM" + _be(100) + b"AIFF" + b"COMM" + _be(18) + comm)
            self.assertEqual(tagread.read(self.file)[0]["format"]["duration"], wanted)
        with mock.patch.object(tagread, "_mp3", return_value={"sample_rate": 1, "channels": 1, "duration": 1e30}):
            self.file.write_bytes(bytes(100))
            self.assertEqual(tagread.read(self.file)[0]["format"]["duration"], 0)

    def test_pieces_without_end(self):
        self.assertEqual(self.no(b"fLaC", long=3_000_000), "it does not end")  # each piece is empty
        self.assertEqual(self.no(b"RIFF\0\0\0\0WAVE", long=3_000_000), "it does not end")
        self.assertEqual(self.no(_be(24) + b"ftypM4A " + bytes(12) + (_be(8) + b"free") * 60_000), "it does not end")
        self.assertEqual(self.no(_be(24) + b"ftypM4A " + bytes(12) + _be(8 + 8 * 60_000) + b"moov" + (_be(8) + b"free") * 60_000), "it does not end")
        self.assertEqual(self.no(b"ID3\x03\0\0\x00\x3f\x7f\x7f" + (b"TXXX" + bytes(6)) * 60_000), "it does not end")
        with mock.patch.object(tagread, "SECONDS", 0.0):
            self.assertEqual(self.no(b"fLaC" + bytes(100)), "it does not end")

    def test_what_is_no_file(self):
        with self.assertRaises(tagread.No):
            tagread.read(self.file)
        self.no(b"")
        self.no(b"#EXTM3U\nhttps://files.example/a.mp3\n" * 20)
        self.no(bytes(500_000))


if __name__ == "__main__":
    unittest.main()
