"""The reader of tags in Python (server/tagread.py): the same as ffprobe on files of every kind, and an end to whatever a stranger's file asks for."""

import random
import shutil
import struct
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


def _seven(n: int) -> bytes:
    return bytes(n >> k & 127 for k in (21, 14, 7, 0))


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

    @mock.patch.object(media, "AAC", frozenset({"aac", "alac"}))  # what ffprobe says of each, also of one that is left out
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

    def alike(self, name: str, content: bytes, **said):
        """A file made by hand: as ffprobe reads it, and `said` is so."""
        f = self.dir / name
        f.write_bytes(content)
        got, wanted = tags.parse_probe(tagread.read(f)[0]), tags.parse_probe(media.about(f))
        with self.subTest(name, said=said):
            self.assertAlmostEqual(got.pop("duration"), wanted.pop("duration"), delta=0.06)
            self.assertEqual(got, wanted)
            self.assertEqual({k: got[k] for k in said}, said)

    def made(self, *how) -> bytes:
        out = self.dir / "made"
        make = [config.FFMPEG, "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=duration=2:sample_rate=44100"]
        subprocess.run([*make, *how, str(out)], check=True)
        return out.read_bytes()

    def test_tags_of_every_age(self):
        sound = self.made("-b:a", "128k", "-id3v2_version", "0", "-f", "mp3")

        def tag(kind, *frames, flags=0, plain=False):
            b = b""
            for name, text, *more in frames:
                size = _seven(len(text)) if kind == 4 and not plain else _be(len(text), 3 if kind == 2 else 4)
                b += name + size + (b"" if kind == 2 else bytes((0, *(more or (0,))))) + text
            return b"ID3" + bytes((kind, 0, flags)) + _seven(len(b)) + b

        self.alike(
            "22.mp3",
            tag(2, (b"TT2", b"\0One"), (b"TP1", b"\0Mara"), (b"TRK", b"\0" + b"3/9"), (b"TCO", b"\0(17)")) + sound,
            title="One",
            track_no=3,
            genre="Rock",
        )
        self.alike("utf16.mp3", tag(3, (b"TIT2", b"\1" + "Ágætis".encode("utf-16")), (b"TYER", b"\0" + b"2001")) + sound, title="Ágætis", year=2001)
        self.alike("group.mp3", tag(4, (b"TIT2", b"\0\0\0\4\3One", 1), (b"TPE1", b"\3Mara")) + sound, title="One", artist="Mara")
        words = ("\u00ff" * 3).encode("utf-16")
        self.alike("apart.mp3", tag(4, (b"TIT2", b"\1" + words.replace(b"\xff", b"\xff\0")), flags=0x80) + sound)
        self.alike("itunes.mp3", tag(4, (b"TIT2", b"\3" + b"t" * 200), (b"TALB", b"\3Two rooms"), plain=True) + sound, album="Two rooms")
        self.alike("own.mp3", tag(3, (b"TXXX", b"\0ALBUM ARTIST\0Various")) + sound, album_artist="Various")
        self.alike("released.mp3", tag(4, (b"TDRL", b"\0" + b"2001")) + sound)
        old = b"TAG" + b"One".ljust(30, b"\0") + b"Mara".ljust(30, b"\0") + b"Two rooms".ljust(30, b"\0") + b"1999" + bytes(29) + b"\7" + bytes((131,))
        self.alike("both.mp3", tag(3, (b"PRIV", b"x\0y")) + sound + old, title="One", year=1999, track_no=7, genre="Indie")
        late = tagread.read(self._file("late.mp3", tag(3, (b"TIT2", b"\0One")) + bytes(500_000) + sound))[0]["format"]
        self.assertAlmostEqual(late["duration"], 2, delta=0.06, msg="room left behind the tag: ffprobe counts it as sound")
        self.assertEqual(late["tags"], {"title": "One"})
        genres = [n for n in range(192) if n != 133]
        for n in genres[::9] + genres[-3:]:
            self.alike("genre.mp3", tag(3, (b"TCON", b"\0(%d)" % n)) + sound)
        self.assertEqual(tags.parse_probe(tagread.read(self.dir / "genre.mp3")[0])["genre"], "Psybient")

    def test_the_less_usual(self):
        twice = self.made("-metadata", "artist=A", "-metadata", "genre=Jazz", "-f", "flac")
        self.alike("twice.flac", twice.replace(b"genre=Jazz", b"artist=Bcd"), artist="A;Bcd")
        self.alike("sowt.aiff", self.made("-c:a", "pcm_s16le", "-f", "aiff"), codec="pcm_s16le")
        self.alike("float.aif", self.made("-c:a", "pcm_f32be", "-f", "aiff"), codec="pcm_f32be")
        self.alike("long.wav", self.made("-rf64", "always", "-f", "wav"), codec="pcm_s16le")
        self.alike("many.wav", self.made("-c:a", "pcm_s24le", "-ac", "6", "-f", "wav"), bits=24, channels=6)
        self.alike("float.wav", self.made("-c:a", "pcm_f32le", "-ac", "6", "-f", "wav"), codec="pcm_f32le")
        self.assertEqual(tagread.read(self._file("mp3.m4a", self.made("-c:a", "libmp3lame", "-f", "mp4")))[0]["streams"][0]["codec_name"], "mp3 in mp4")
        self.assertEqual(tagread.read(self._file("ac3.m4a", self.made("-c:a", "ac3", "-f", "mp4")))[0]["streams"][0]["codec_name"], "ac-3")
        with self.assertRaises(tagread.No):
            tagread.read(self._file("alaw.wav", self.made("-c:a", "pcm_alaw", "-f", "wav")))
        whole = self.made("-f", "wav")
        at = whole.index(b"data") + 4
        said = tagread.read(self._file("cut.wav", whole[:at] + bytes(4) + whole[at + 4 :]))[0]
        self.assertEqual((said["format"]["duration"], said["format"]["guessed"]), (0, True), "never finished: the decoder is asked")

    def _file(self, name, content):
        (self.dir / name).write_bytes(content)
        return self.dir / name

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


def _box(name: bytes, *parts: bytes) -> bytes:
    inside = b"".join(parts)
    return _be(8 + len(inside)) + name + inside


def _frame(head: bytes = b"\xff\xfb\x90\x00", size: int = 417) -> bytes:
    return head + bytes(size - len(head))


def _tag(kind: int, body: bytes, flags: int = 0) -> bytes:
    return b"ID3" + bytes((kind, 0, flags)) + _seven(len(body)) + body


def _said(name: bytes, value: bytes, flags: int = 0) -> bytes:
    """A frame of an ID3v2.4 tag."""
    return name + _seven(len(value)) + bytes((0, flags)) + value


def _comm(rate: int = 44100, frames: int = 44100, exponent: int = 16383 + 15, size: int = 18, kind: bytes = b"") -> bytes:
    inside = b"\0\2" + _be(frames) + b"\0\x10" + _be(exponent, 2) + _be(rate << 48, 8) + kind
    return b"COMM" + _be(size) + inside


class ByHand(unittest.TestCase):
    """Files made byte by byte, for what no program here writes: no ffmpeg needed."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.file = Path(tmp.name) / "a"

    def read(self, content: bytes, picture: bool = True):
        self.file.write_bytes(content)
        said, cover = tagread.read(self.file, picture)
        return said["streams"][0], said["format"], cover, len(said["streams"]) == 2

    def tags(self, content: bytes) -> dict:
        return self.read(content)[1]["tags"]

    def test_no_more_is_taken_than_was_asked_for_or_is_there(self):
        self.file.write_bytes(bytes(100))
        with self.file.open("rb") as opened:
            f = tagread._File(opened)
            self.assertEqual(len(f.take(10, 10)), 10)
            for n, most in ((-1, 10), (11, 10), (101, 1000)):
                with self.assertRaisesRegex(tagread.No, "too large"):
                    f.take(n, most)

    def test_a_size_written_the_old_way_is_seen_by_what_follows_it(self):
        def size(said: int, after: bytes) -> int:
            return tagread._size(b"TIT2" + _be(said) + bytes(2) + after, 0)

        self.assertEqual(size(200, bytes(200)), 200, "too high a byte for the new way")
        self.assertEqual(size(256, b"x" * 256), 256, "the old way reaches the end")
        self.assertEqual(size(256, bytes(128) + b"TALB" + bytes(200)), 128, "the new way reaches a frame")
        self.assertEqual(size(256, bytes(128) + b"\0" + bytes(200)), 128, "or empty room")
        self.assertEqual(size(256, b"x" * 128), 128, "or the end")
        self.assertEqual(size(256, b"x" * 300), 128, "neither fits: as it should be written")

    def test_the_parts_of_an_id3_tag_that_change_where_the_words_are(self):
        sound = _frame() * 3
        one = _said(b"TIT2", b"\0One")
        self.assertEqual(self.tags(_tag(4, _seven(6) + bytes(2) + one, 0x40) + sound), {"title": "One"}, "a longer head in 2.4")
        self.assertEqual(self.tags(_tag(3, _be(6) + bytes(6) + b"TIT2" + _be(4) + bytes(2) + b"\0One", 0x40) + sound), {"title": "One"}, "in 2.3")
        self.assertEqual(self.tags(_tag(2, b"TT2\0\0\4\0One", 0x40) + sound), {"title": "One"}, "2.2 has none")
        self.assertEqual(self.tags(_tag(4, b"ab", 0x40) + sound), {})
        parted = _said(b"TIT2", b"\0\xff\0\xe9", 0x02)
        self.assertEqual(self.tags(_tag(4, parted) + sound), {"title": "\u00ff\u00e9"}, "zeros put in one frame only")
        self.assertEqual(self.tags(_tag(4, _said(b"TIT2", b"\0\xff\0\xe9")) + sound), {"title": "\u00ff"}, "none were put in")

    def test_the_picture_inside_an_id3_tag(self):
        sound = _frame() * 3

        def cover(body: bytes, kind: int = 4) -> bytes:
            return self.read(_tag(kind, body) + sound)[2]

        self.assertEqual(cover(_said(b"APIC", b"\0image/png\0\3words\0PICTURE")), b"PICTURE")
        self.assertEqual(cover(_said(b"APIC", b"\1image/png\0\3" + "ab".encode("utf-16") + b"\0\0PICTURE")), b"PICTURE")
        self.assertEqual(cover(b"PIC\0\0\x0e\0JPG\3words\0JPG", 2), b"JPG")
        self.assertEqual(cover(_said(b"APIC", b"\0no end to the kind of picture")), b"")
        self.assertEqual(cover(_said(b"APIC", b"\0a/b\0\3no end to its words")), b"")
        self.assertEqual(cover(_said(b"APIC", b"\0a/b\0\3\0FRONT") + _said(b"APIC", b"\0a/b\0\4\0BACK")), b"FRONT", "the first one")
        self.assertEqual(cover(_said(b"APIC", b"\0a/b\0\3\0FRONT", 0x04)), b"", "one that is locked away")

    def test_words_of_their_own_and_numbered_genres(self):
        sound = _frame() * 3

        def tags(name: bytes, value: bytes) -> dict:
            return self.tags(_tag(4, _said(name, value)) + sound)

        self.assertEqual(tags(b"TXXX", b"\0album artist"), {}, "a name and no value")
        self.assertEqual(tags(b"TXXX", b"\0mood\0calm"), {})
        self.assertEqual(tags(b"TCON", b"\0(17)Own"), {"genre": "Own"})
        self.assertEqual(tags(b"TCON", b"\x0017"), {"genre": "Rock"})
        self.assertEqual(tags(b"TCON", b"\0(999)"), {"genre": "(999)"})
        self.assertEqual(tags(b"TCON", b"\x0017th century"), {"genre": "17th century"})

    def flac(self, *pieces: tuple, rate: int = 44100, picture: bool = True):
        about = bytes(10) + (rate << 44 | 1 << 41 | 15 << 36 | rate).to_bytes(8) + bytes(16)
        pieces = ((0, about), *pieces)
        body = b"".join(bytes((kind | (128 if n == len(pieces) - 1 else 0),)) + _be(len(b), 3) + b for n, (kind, b) in enumerate(pieces))
        return self.read(b"fLaC" + body, picture)

    def test_the_words_and_pictures_of_a_flac(self):
        def words(*said: bytes) -> bytes:
            return bytes(4) + len(said).to_bytes(4, "little") + b"".join(len(w).to_bytes(4, "little") + w for w in said)

        self.assertEqual(self.flac((4, words(b"TITLE=One", b"noequals", b"GENRE=", b"ARTIST=A")))[1]["tags"], {"title": "One", "artist": "A"})
        self.assertEqual(self.flac((4, words(b"TITLE=One")[:-13] + (9).to_bytes(4, "little") + b"TITLE=One"))[1]["tags"], {"title": "One"})
        with mock.patch.object(tagread, "TEXT", 12):
            self.assertEqual(self.flac((4, words(b"ARTIST=123456", b"ARTIST=123456", b"ARTIST=more", b"ARTIST=last")))[1]["tags"]["artist"], "12345;12345;more")

        def picture(data: bytes) -> bytes:
            return _be(3) + _be(0) + _be(0) + bytes(16) + _be(len(data)) + data

        self.assertEqual(self.flac((6, picture(b"FRONT")), (6, picture(b"BACK")))[2], b"FRONT")
        self.assertTrue(self.flac((6, bytes(40)), (6, bytes(2)), picture=False)[3], "one of the two is there")
        self.assertFalse(self.flac((6, bytes(32)), picture=False)[3], "words and no picture")
        self.assertTrue(self.flac((6, bytes(33)), picture=False)[3])
        stream, said, _, _ = self.flac(rate=1)
        self.assertEqual((stream["duration"], said["guessed"]), (1, False))
        with self.assertRaisesRegex(tagread.No, "no sound"):
            self.flac(rate=0)

    def mp3(self, content: bytes):
        stream, said, _, _ = self.read(content)
        return stream["sample_rate"], stream["channels"], said["duration"], said["guessed"]

    def test_the_count_of_pieces_of_an_mp3_is_found_in_each_layout(self):
        for head, size, rate, channels, at, each in (
            (b"\xff\xfb\x90\x00", 417, 44100, 2, 36, 1152),
            (b"\xff\xfb\x90\xc0", 417, 44100, 1, 21, 1152),
            (b"\xff\xf3\x80\x00", 208, 22050, 2, 21, 576),
            (b"\xff\xf3\x80\xc0", 208, 22050, 1, 13, 576),
        ):
            first = bytearray(_frame(head, size))
            first[at : at + 12] = b"Xing" + _be(1) + _be(100)
            got = self.mp3(bytes(first) + _frame(head, size) * 2)
            self.assertEqual(got, (rate, channels, 100 * each / rate, False), head)

    def test_the_silence_at_both_ends_is_taken_off_after_all_that_may_come_before_it(self):
        for flags, before in ((1, 0), (1 | 2, 4), (1 | 4, 100), (1 | 8, 4)):
            first = bytearray(_frame())
            words = b"Info" + _be(flags) + _be(100) + bytes(before) + b"LAME" + bytes(17) + _be(576 << 12 | 1000, 3)
            first[36 : 36 + len(words)] = words
            self.assertAlmostEqual(self.mp3(bytes(first) + _frame() * 2)[2], (115200 - 1576) / 44100, msg=flags)
        first[36 + 16 : 36 + 20] = b"????"
        self.assertAlmostEqual(self.mp3(bytes(first) + _frame() * 2)[2], 115200 / 44100, msg="no program says what to take off")

    def test_an_mp3_with_no_count_or_the_other_kind_of_count(self):
        first = bytearray(_frame())
        first[36:40] = b"VBRI"
        first[50:54] = _be(100)
        self.assertEqual(self.mp3(bytes(first) + _frame() * 2)[2:], (115200 / 44100, False))
        first[36:44] = b"Xing" + bytes(4)
        self.assertEqual(self.mp3(bytes(first) + _frame() * 2)[2:], (3 * 417 / 16000, True), "a count that is not there")

    def test_bytes_that_only_look_like_the_start_of_an_mp3_are_passed_over(self):
        mono = b"\xff\xfb\x90\xc0"
        false = b"\xff\xfb\x90\x00" + bytes(100)
        self.assertEqual(self.mp3(false + _frame(mono) * 3)[1], 1, "nothing follows where its end would be")
        other = false + bytes(313) + b"\xff\xf3" + bytes(100)
        self.assertEqual(self.mp3(other + _frame(mono) * 3)[1], 1, "a piece of another kind follows")
        self.assertEqual(self.mp3(bytes(100_000) + _frame(mono) * 3)[1], 1, "much empty room first")

    def m4a(self, before: bytes = b"", entry: bytes = b"mp4a", rate: int = 44100, mdhd: bytes = b"", extra: bytes = b"", ilst: tuple = (), other: bytes = b""):
        esds = _box(b"esds", bytes(4), b"\3\x80\x19\0\0\0\4\x11", b"\x69")
        described = bytes(16) + b"\0\2\0\x10" + bytes(4) + _be(rate, 2) + bytes(2) + (extra or esds)
        mdhd = mdhd or bytes(12) + _be(1000) + _be(2000)
        sound = _box(
            b"trak",
            _box(b"mdia", _box(b"mdhd", mdhd), _box(b"hdlr", bytes(8), b"soun"), _box(b"minf", _box(b"stbl", _box(b"stsd", bytes(8), _box(entry, described))))),
        )
        atoms = _box(b"udta", _box(b"meta", bytes(4), _box(b"free"), _box(b"ilst", *(_box(n, _box(b"data", bytes(8), v)) for n, v in ilst))))
        return self.read(_box(b"ftyp", b"M4A ") + before + _box(b"moov", other, sound, atoms))

    def test_what_an_m4a_says_of_its_sound(self):
        stream, said, _, _ = self.m4a()
        self.assertEqual((stream["codec_name"], stream["channels"], stream["sample_rate"], said["duration"]), ("mp3 in mp4", 2, 44100, 2.0))
        self.assertEqual(self.m4a(rate=0)[0]["sample_rate"], 1000, "the rate of its clock")
        long = b"\1" + bytes(19) + _be(1000) + _be(3000, 8)
        self.assertEqual(self.m4a(mdhd=long)[1]["duration"], 3.0)
        self.assertEqual(self.m4a(extra=_box(b"esds", bytes(8)))[0]["codec_name"], "aac", "a description of another shape")
        alac = self.m4a(entry=b"alac", extra=bytes(1))[0]
        self.assertEqual((alac["codec_name"], "bits_per_raw_sample" in alac), ("alac", False))
        self.assertEqual(self.m4a(other=_box(b"trak", _box(b"mdia", _box(b"hdlr", bytes(8), b"vide"))))[0]["channels"], 2, "the picture's track is not it")

    def test_an_m4a_is_looked_through_up_to_its_table_and_no_further_than_it_makes_sense(self):
        self.assertEqual(self.m4a(before=_box(b"mdat", bytes(40)))[0]["channels"], 2)
        self.assertEqual(self.read(self.file.read_bytes() + _box(b"moov") + bytes(16))[0]["channels"], 2, "the first table")
        for bad in (_be(0) + b"mdat", _be(1) + b"mdat" + _be(4, 8)):
            with self.assertRaisesRegex(tagread.No, "no sound"):
                self.m4a(before=bad)
        with self.assertRaisesRegex(tagread.No, "no sound"):
            self.read(_box(b"ftyp", b"M4A ") + _box(b"moov", _be(4) + b"trak"))
        with self.assertRaisesRegex(tagread.No, "no sound"):
            self.read(_box(b"ftyp", b"M4A ") + _box(b"mdat", bytes(40)))

    def test_the_numbers_and_the_picture_of_an_m4a(self):
        _, said, cover, has = self.m4a(ilst=((b"trkn", b"\0\0\0\3\0\x09"), (b"disk", b"\0\0\0\2"), (b"gnre", b"\0\x12"), (b"covr", b"JPG"), (b"\xa9too", b"x")))
        self.assertEqual((said["tags"], cover, has), ({"track": "3", "disc": "2", "genre": "Rock"}, b"JPG", True))
        _, said, cover, has = self.m4a(ilst=((b"trkn", b"\0\0\0"), (b"disk", b""), (b"gnre", b"\x12"), (b"covr", b"")))
        self.assertEqual((said["tags"], cover, has), ({}, b"", False))

    def wav(self, *pieces: bytes):
        return self.read(b"RIFF" + bytes(4) + b"WAVE" + b"".join(pieces))

    def fmt(self, kind: int = 1, bits: int = 16, more: bytes = b"", size: int = 16) -> bytes:
        inside = struct.pack("<HHIIHH", kind, 2, 44100, 176400, 4, bits) + more
        return b"fmt " + size.to_bytes(4, "little") + inside

    def test_the_kinds_of_wav(self):
        data = b"data" + (176400).to_bytes(4, "little") + bytes(176400)
        stream = self.wav(self.fmt(bits=8), data)[0]
        self.assertEqual((stream["codec_name"], stream["duration"]), ("pcm_u8le", 1.0))
        extended = self.fmt(0xFFFE, more=bytes(8) + b"\3\0", size=26)
        self.assertEqual(self.wav(extended, data)[0]["codec_name"], "pcm_f16le")
        with self.assertRaisesRegex(tagread.No, "another way"):
            self.wav(self.fmt(0xFFFE, more=b"\0\0"), b"data" + bytes(4))
        with self.assertRaisesRegex(tagread.No, "no sound"):
            self.wav(b"fmt \4\0\0\0" + bytes(4))

    def test_a_length_that_does_not_fit_in_a_wav_is_read_beside_it_if_it_is_there(self):
        huge = b"data\xff\xff\xff\xff" + bytes(352800)
        long = b"ds64" + (16).to_bytes(4, "little") + bytes(8) + (176400).to_bytes(8, "little")
        self.assertEqual(self.wav(long, self.fmt(), huge)[0]["duration"], 1.0)
        none = b"ds64" + (8).to_bytes(4, "little") + bytes(8)
        self.assertEqual(self.wav(none, self.fmt(), huge)[0]["duration"], 2.0, "what is there")

    def test_the_words_after_the_sound_of_a_wav(self):
        def info(*said: tuple) -> bytes:
            inside = b"INFO" + b"".join(n + len(v).to_bytes(4, "little") + v + bytes(len(v) & 1) for n, v in said)
            return b"LIST" + len(inside).to_bytes(4, "little") + inside

        data = b"data" + (4).to_bytes(4, "little") + bytes(4)
        words = info((b"INAM", b"One\0"), (b"IART", "Åsa".encode("latin-1")), (b"ICMT", b"no"))
        self.assertEqual(self.wav(self.fmt(), data, words)[1]["tags"], {"title": "One", "artist": "Åsa"})
        other = b"LIST" + (8).to_bytes(4, "little") + b"adtlINAM"
        empty = b"LIST" + (4).to_bytes(4, "little") + b"INFO"
        name = b"NAME" + (4).to_bytes(4, "little") + b"Two\0"
        tiny = b"id3 " + (10).to_bytes(4, "little") + _tag(3, b"")
        self.assertEqual(self.wav(self.fmt(), data, other, empty, name, tiny)[1]["tags"], {})
        one = _tag(3, b"TIT2" + _be(4) + bytes(2) + b"\0Six")
        inside = b"ID3 " + len(one).to_bytes(4, "little") + one
        self.assertEqual(self.wav(self.fmt(), data, inside)[1]["tags"], {"title": "Six"})
        with mock.patch.object(tagread, "MOST", 20):
            longer = _tag(3, b"TIT2" + _be(12) + bytes(2) + b"\0Six and more")
            self.assertEqual(self.wav(self.fmt(), data, b"ID3 " + len(longer).to_bytes(4, "little") + longer)[1]["tags"], {})
            self.assertEqual(self.wav(self.fmt(), data, info((b"INAM", b"a title that is long")))[1]["tags"], {})

    def aiff(self, *pieces: bytes, kind: bytes = b"AIFF"):
        return self.read(b"FORM" + bytes(4) + kind + b"".join(pieces))

    def test_the_rate_of_an_aiff_must_be_one(self):
        stream = self.aiff(_comm(), b"NAME" + _be(4) + b"One\0", b"ANNO" + _be(2) + b"no")
        self.assertEqual((stream[0]["sample_rate"], stream[0]["duration"], stream[1]["tags"]), (44100, 1.0, {"title": "One"}))
        self.assertEqual(self.aiff(_comm(), b"AUTH" + _be(4) + b"Mara")[1]["tags"], {"artist": "Mara"})
        for exponent in (16382, 16383 + 32):
            with self.assertRaisesRegex(tagread.No, "no sound"):
                self.aiff(_comm(exponent=exponent))
        with self.assertRaisesRegex(tagread.No, "no sound"):
            self.aiff(b"COMM" + _be(10) + bytes(10))
        with self.assertRaisesRegex(tagread.No, "another way"):
            self.aiff(_comm(size=22, kind=b"ima4"), kind=b"AIFC")

    def test_the_old_tag_at_the_end_of_an_mp3(self):
        def old(title=b"One", mark=b"\0", track=7, genre=17) -> dict:
            t = b"TAG" + title.ljust(30, b"\0") + bytes(60) + bytes(4) + bytes(28) + mark + bytes((track, genre))
            return self.tags(_frame() * 3 + t)

        self.assertEqual(old(), {"title": "One", "track": "7", "genre": "Rock"})
        self.assertEqual(old(b"", b"x", genre=255), {}, "the comment reaches into where the number is")
        self.assertEqual(old(track=0, genre=255), {"title": "One"})
        t = b"TAG" + b"Old".ljust(125, b"\0")
        self.assertEqual(self.tags(_tag(3, b"TIT2" + _be(4) + bytes(2) + b"\0New") + _frame() * 3 + t), {"title": "New"}, "it counts only alone")

    def test_what_is_read_must_be_sound(self):
        for about in ({"sample_rate": 44100, "channels": 0}, {"sample_rate": 0, "channels": 2}):
            with mock.patch.object(tagread, "_mp3", return_value=about), self.assertRaisesRegex(tagread.No, "no sound"):
                self.read(bytes(100))
        with mock.patch.object(tagread, "_mp3", return_value={"sample_rate": 1, "channels": 1, "duration": -1}):
            self.assertEqual(self.read(bytes(100))[1]["duration"], 0)

    def test_a_last_frame_with_nothing_behind_it_counts_and_empty_room_is_not_searched_without_end(self):
        self.assertEqual(self.mp3(_frame())[:2], (44100, 2))
        with mock.patch.object(tagread, "MOST", 100), self.assertRaisesRegex(tagread.No, "no MP3"):
            self.read(bytes(300_000) + _frame() * 3)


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
        for words in (b"REPLAYGAIN_ALBUM_GAIN\0-6.54 dB", b"replaygain_album_gain\0+3 dB"):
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
