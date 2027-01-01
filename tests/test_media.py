"""The one place that looks inside files of music and pictures (server/media.py): what it answers when it cannot, and that nobody else does it."""

import base64
import json
import math
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, covercolors, loudness, media, meters, waveform

SERVER = Path(media.__file__).parent
TALK_WITH_IT = {"episodewave", "streamed", "smaller", "testsounds", "launch"}  # they start a program themselves, each for a reason of its own


class Media(unittest.TestCase):
    def questions(self):
        f = Path("/nowhere/a.flac")
        return media.about(f), media.jpeg(f, 300), media.pixels(f, 8), media.outline(f, 5.0, 10), list(media.levels(f)), media.loudness(f)

    def test_whatever_goes_wrong_there_is_nothing(self):
        nothing = (None, None, b"", [], [], None)
        with mock.patch.multiple(config, FFMPEG="/nowhere/ffmpeg", FFPROBE="/nowhere/ffprobe"):
            self.assertEqual(self.questions(), nothing)
            self.assertFalse(media.reads_tags())
        for wrong in (
            {"side_effect": subprocess.TimeoutExpired("ffmpeg", 1)},
            {"return_value": subprocess.CompletedProcess([], 1, b"RMS_level=-3\nframe:0\n{}", b"no")},
            {"return_value": subprocess.CompletedProcess([], 0, b"odd", b"odd")},
        ):
            with self.subTest(wrong), mock.patch.object(media.subprocess, "run", **wrong):
                self.assertEqual(self.questions(), nothing)
        with mock.patch.multiple(config, FFMPEG="/nowhere/ffmpeg"):
            self.assertEqual((waveform.compute(Path("a"), 5.0), meters.compute(Path("a"), 5.0), loudness.measure_track(Path("a"))), (None, None, None))
            self.assertEqual(covercolors.find("0" * 16), "")

    def test_no_length_is_not_even_looked_at(self):
        with mock.patch.object(media.subprocess, "run", side_effect=AssertionError("a program was started")):
            self.assertIsNone(waveform.compute(Path("a"), 0))
            self.assertIsNone(meters.compute(Path("a"), 0))

    def test_what_each_question_runs(self):
        """Word for word: other words give other numbers, other pictures under another hash, or open what a stranger's file names."""
        jpeg = "-map 0:v:0 -frames:v 1 -vf scale=300:300:force_original_aspect_ratio=decrease -map_metadata -1 -q:v 3 -f mjpeg pipe:1"
        shown = (
            "format=duration,format_name:format_tags:stream=codec_type,codec_name,sample_rate,bits_per_raw_sample,bits_per_sample,channels"
            ":stream_disposition=attached_pic"
        )
        outline = (
            "aformat=channel_layouts=mono,aresample=8000,asetnsamples=n=40:p=0,"
            "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:file=-"
        )
        levels = (
            "aformat=sample_rates=44100:channel_layouts=stereo,asetnsamples=n=2205:p=0,"
            "astats=metadata=1:reset=1:measure_overall=none:measure_perchannel=RMS_level+Peak_level,ametadata=print:file=-"
        )
        f = Path("/m/a b.flac")
        for ask, command, seconds, lowered in (
            (lambda: media.about(f), f"probe -v quiet -print_format json -show_entries {shown} FILE", 60, False),
            (lambda: media.jpeg(f, 300), f"ffmpeg -v error -i FILE {jpeg}", 60, False),
            (lambda: media.jpeg(f, 300, "png_pipe", 99), f"ffmpeg -v error -protocol_whitelist file -max_pixels 99 -f png_pipe -i FILE {jpeg}", 60, False),
            (lambda: media.pixels(f, 8), "ffmpeg -v error -i FILE -frames:v 1 -vf scale=8:8:flags=area -f rawvideo -pix_fmt rgb24 pipe:1", 20, False),
            (lambda: media.outline(f, 5.0, 1000), f"ffmpeg -v error -i FILE -af {outline} -f null -", 300, False),
            (lambda: media.levels(f), f"/bin/nice -n 10 ffmpeg -nostdin -v error -i FILE -af {levels} -f null -", 600, False),
            (lambda: media.loudness(f), "ffmpeg -hide_banner -nostats -i FILE -map 0:a:0 -af ebur128=framelog=quiet -f null -", 900, os.name == "posix"),
        ):
            with (
                self.subTest(command[:40]),
                mock.patch.multiple(config, FFMPEG="ffmpeg", FFPROBE="probe"),
                mock.patch.object(media.shutil, "which", return_value="/bin/nice"),
                mock.patch.object(media.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, b"", b"")) as run,
            ):
                ask()
                (words,), how = run.call_args
                self.assertEqual(words, [str(f) if w == "FILE" else w for w in command.split(" ")])
                self.assertEqual((how["timeout"], bool(how.get("preexec_fn"))), (seconds, lowered))

    def test_a_loudness_counts_whatever_ffmpeg_ends_with(self):
        said = b"Summary:\n\n  Integrated loudness:\n    I:         -14.2 LUFS\n"
        with mock.patch.object(media.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, b"", said)):
            self.assertEqual(media.loudness(Path("a")), -14.2)

    def test_levels_as_ffmpeg_prints_them(self):
        said = ["frame:0", "lavfi.astats.1.RMS_level=-20", "lavfi.astats.1.Peak_level=-1", "lavfi.astats.2.RMS_level=x", "lavfi.astats.2.Peak_level=-inf"]
        self.assertEqual(list(media.levels_in(said)), [(-20.0, -math.inf, -1.0, -math.inf)])
        self.assertEqual(list(media.levels_in(said[:3])), [(-20.0, -20.0, -1.0, -1.0)], "one channel: both sides")
        self.assertEqual(list(media.levels_in(["lavfi.astats.1.RMS_level=-20"])), [])

    def test_nothing_in_the_server_gives_a_decoder(self):
        for f in [SERVER.parent / "server.py", *SERVER.rglob("*.py")]:
            self.assertIsNone(re.search(r"media\.by\(", f.read_text()), f.name)

    def test_nobody_else_does_it(self):
        starts = re.compile(r"\bsubprocess\b|config\.(FFMPEG|FFPROBE)")
        found = {f.stem for f in SERVER.rglob("*.py") if starts.search(f.read_text())}
        self.assertEqual(found - TALK_WITH_IT, {"media", "start"}, "start only asks whether it is there")


class ByPrograms(unittest.TestCase):
    """What ffprobe and ffmpeg say, mocked."""

    def says(self, code=0, out=b"", err=b""):
        return mock.patch.object(media.subprocess, "run", return_value=subprocess.CompletedProcess([], code, out, err))

    def test_an_m4a_is_taken_only_with_a_sound_that_plays(self):
        f = Path("/nowhere/a.m4a")
        for codec, taken in (("aac", True), ("alac", False)):
            said = {"streams": [{"codec_type": "video", "codec_name": "mjpeg"}, {"codec_type": "audio", "codec_name": codec}]}
            with self.subTest(codec), self.says(out=json.dumps(said).encode()):
                self.assertEqual(media.about(f), said if taken else None)
                self.assertEqual(media.unplayed(f), "" if taken else "ALAC")
        with self.says(out=b"{}"):
            self.assertIsNone(media.about(f))
        with self.says(out=b""):
            self.assertEqual(media.about(Path("/nowhere/a.flac")), {})

    def test_pixels_of_another_number_are_none(self):
        for code, out, want in ((0, bytes(12), bytes(12)), (0, bytes(11), b""), (1, bytes(12), b"")):
            with self.says(code, out):
                self.assertEqual(media.pixels(Path("a"), 2), want, (code, len(out)))

    def test_a_loudness_of_silence_is_none(self):
        for said, want in ((b"Integrated loudness:\n    I: -inf LUFS", None), (b"Integrated loudness:\n    I:  -9.5 LUFS", -9.5), (b"", None)):
            with self.says(err=said):
                self.assertEqual(media.loudness(Path("a")), want, said)

    def test_the_programs_child_gets_a_lower_priority_if_it_may(self):
        with mock.patch.object(media.os, "nice") as nice:
            media._nice()
        nice.assert_called_once_with(10)
        with mock.patch.object(media.os, "nice", side_effect=OSError("not allowed")):
            media._nice()

    def test_without_nice_the_command_runs_as_it_is(self):
        with mock.patch.object(media.shutil, "which", return_value=None):
            self.assertEqual(media._behind(), [])

    def test_levels_of_a_mono_file_are_the_same_on_both_sides(self):
        lines = ["lavfi.astats.1.RMS_level=-1", "frame:0", "lavfi.astats.1.RMS_level=-3", "lavfi.astats.1.Peak_level=odd", "other", "frame:1"]
        self.assertEqual(list(media.levels_in(lines)), [(-3.0, -3.0, -math.inf, -math.inf), (-math.inf,) * 4])
        self.assertEqual(list(media.levels_in([])), [])


class Pretend:
    """The decoder of another program, that tells what it was asked."""

    kinds = frozenset({"aac"})

    def __init__(self):
        self.asked = []

    def seconds(self, path):
        self.asked.append("seconds")
        return 9.5

    def sound(self, path, seconds, parts):
        self.asked.append(("sound", Path(path).name, seconds, parts))
        return media.Sound([-20.0] * (parts // 2) + [-14.0] * (parts // 2), [(-20.0, -21.0, -10.0, -11.0)] * int(seconds * media.FRAMES), -15.5)

    def picture(self, data, size, most):
        self.asked.append(("picture", data, size, most))
        return b"\xff\xd8small"

    def pixels(self, data, side):
        self.asked.append(("pixels", side))
        return bytes(side * side * 3)


def flac(seconds=10, picture=b"") -> bytes:
    about = bytes(10) + (44100 << 44 | 1 << 41 | 15 << 36 | 44100 * seconds).to_bytes(8) + bytes(16)
    art = b"".join(x.to_bytes(4) for x in (3, 0, 0, 1, 1, 24, 0, len(picture))) + picture
    return b"fLaC\0" + len(about).to_bytes(3) + about + b"\x86" + len(art).to_bytes(3) + art


class ByAnother(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)
        self.own = Pretend()
        for name, value in (("_own", None), ("_sounds", {})):
            p = mock.patch.object(media, name, value)
            p.start()
            self.addCleanup(p.stop)
        p = mock.patch.object(media.subprocess, "run", side_effect=AssertionError("a program was started"))
        p.start()
        self.addCleanup(p.stop)
        media.by(self.own)
        self.song = self.dir / "a.flac"
        self.song.write_bytes(flac(picture=b"\x89PNGwhat a file holds"))

    def test_once(self):
        with self.assertRaises(RuntimeError):
            media.by(self.own)
        self.assertTrue(media.reads_tags())

    def test_one_pass_for_all_three(self):
        self.assertEqual(media.about(self.song)["format"]["duration"], 10)
        self.assertEqual(waveform.compute(self.song, 10.0)["points"], [212] * 500 + [255] * 500)
        levels = meters.compute(self.song, 10.0)
        self.assertEqual((levels["frames"], base64.b64decode(levels["levels"])[:4]), (200, bytes((160, 156, 200, 196))))
        self.assertEqual(loudness.measure_track(self.song), -15.5)
        self.assertEqual(self.own.asked, [("sound", "a.flac", 10.0, waveform.POINTS)])
        for n in range(media.KEPT):
            other = self.dir / f"{n}.flac"
            other.write_bytes(flac())
            media.loudness(other)
        media.loudness(self.song)
        self.assertEqual(len(self.own.asked), media.KEPT + 2, "few are remembered")

    def test_little_is_kept(self):
        with mock.patch.object(media, "KEPT_SECONDS", 25.0):
            for n in range(3):
                (self.dir / f"{n}.flac").write_bytes(flac())
                media.loudness(self.dir / f"{n}.flac")
            self.assertEqual(len(media._sounds), 2)
        with mock.patch.object(media, "KEPT_SECONDS", 5.0):
            media.loudness(self.song)
            media.outline(self.song, 10, 1000)
            self.assertEqual((len(media._sounds), len(self.own.asked)), (1, 4), "the last one stays, however long")
        kept = next(iter(media._sounds.values()))
        self.assertEqual((kept.outline.itemsize * len(kept.outline), kept._levels.itemsize * len(kept._levels)), (8000, 32 * 200))

    def test_an_answer_of_another_shape_is_none(self):
        for odd in (media.Sound(["x"], [], None), media.Sound([1.0], [(1.0, 2.0)], None), media.Sound([1.0], [], "loud"), ("odd",), 5):
            media._sounds.clear()
            with mock.patch.object(self.own, "sound", return_value=odd):
                self.assertEqual((media.outline(self.song, 10, 1000), list(media.levels(self.song)), media.loudness(self.song)), ([], [], None))

    def test_one_that_failed_is_asked_again(self):
        with mock.patch.object(self.own, "sound", side_effect=OSError("busy")):
            self.assertIsNone(media.loudness(self.song))
        self.assertEqual(media.loudness(self.song), -15.5)

    def test_what_is_known_waits_for_nobody(self):
        media.loudness(self.song)
        with media._one:  # another track is being read
            self.assertEqual(media.loudness(self.song), -15.5)

    def test_numbers_that_are_none(self):
        nan = float("nan")
        with mock.patch.object(self.own, "sound", return_value=media.Sound([nan, math.inf, -3.0], [(nan, math.inf, -math.inf, -1.0)], nan)):
            self.assertEqual(media.outline(self.song, 10, 1000), [-math.inf, -math.inf, -3.0])
            self.assertEqual(list(media.levels(self.song)), [(-math.inf, -math.inf, -math.inf, -1.0)])
            self.assertIsNone(media.loudness(self.song))
            self.assertIsNotNone(waveform.compute(self.song, 10.0))

    def test_a_length_that_is_a_guess(self):
        piece = b"\xff\xfb\x90\x00" + bytes(413)
        song = self.dir / "a.mp3"
        song.write_bytes(piece * 100)
        self.assertEqual(media.about(song)["format"]["duration"], 9.5)
        with mock.patch.object(self.own, "seconds", side_effect=ValueError):
            self.assertAlmostEqual(media.about(song)["format"]["duration"], 2.6, delta=0.1)
        for odd in (float("nan"), math.inf, -1.0, 0, "3", None):
            with mock.patch.object(self.own, "seconds", return_value=odd):
                self.assertAlmostEqual(media.about(song)["format"]["duration"], 2.6, delta=0.1)
        media.about(self.song)
        self.assertEqual(self.own.asked, ["seconds"], "not where the file says it")

    def test_pictures(self):
        self.assertEqual(media.jpeg(self.song, 300), b"\xff\xd8small")
        cover = self.dir / "cover.PNG"
        cover.write_bytes(b"\x89PNG")
        media.jpeg(cover, 90)
        upload = self.dir / "tmpabc"
        upload.write_bytes(b"\x89PNGup")
        media.jpeg(upload, 90, "png_pipe", 1234)
        self.assertEqual(
            self.own.asked,
            [
                ("picture", b"\x89PNGwhat a file holds", 300, media.MOST_PIXELS),
                ("picture", b"\x89PNG", 90, media.MOST_PIXELS),
                ("picture", b"\x89PNGup", 90, 1234),
            ],
        )
        self.assertEqual(media.pixels(cover, 8), bytes(192))
        with mock.patch.object(media, "LARGEST", 3):
            self.assertIsNone(media.jpeg(cover, 90))
        self.assertIsNone(media.jpeg(self.dir / "gone.png", 90))
        self.assertEqual(media.pixels(self.dir / "gone.png", 8), b"")

    def test_whatever_it_raises_or_says_there_is_nothing(self):
        for wrong in ({"side_effect": ValueError("https://pod.example")}, {"return_value": None}):
            for name in ("sound", "picture", "pixels"):
                media._sounds.clear()
                with mock.patch.object(self.own, name, **wrong):
                    said = (
                        media.jpeg(self.song, 9),
                        media.pixels(self.song, 9),
                        media.outline(self.song, 10, 1000),
                        list(media.levels(self.song)),
                        media.loudness(self.song),
                    )
                    nothing = {"picture": {0}, "pixels": {1}, "sound": {2, 3, 4}}[name]
                    self.assertEqual({i for i, x in enumerate(said) if not x}, nothing)
        with mock.patch.object(self.own, "picture", return_value=b"no JPEG"), mock.patch.object(self.own, "pixels", return_value=b"few"):
            self.assertEqual((media.jpeg(self.song, 9), media.pixels(self.song, 9)), (None, b""))

    def test_a_file_that_is_no_music_or_not_there(self):
        notes = self.dir / "notes.flac"
        notes.write_bytes(b"not music at all")
        self.assertIsNone(media.about(notes))
        self.assertEqual((media.outline(notes, 10, 1000), media.loudness(notes), media.jpeg(notes, 9)), ([], None, None))
        self.assertEqual(media.outline(self.dir / "gone.flac", 10, 1000), [])
        self.assertEqual(self.own.asked, [], "the decoder is not asked about it")

    def test_a_sound_of_no_kind_is_not_named(self):
        said = {"format": {"duration": 3, "tags": {}}, "streams": [{"codec_type": "audio", "codec_name": ""}]}
        with mock.patch.object(media.tagread, "read", return_value=(said, b"")):
            self.assertIsNone(media.about(self.song))
        self.assertEqual(media.unplayed(self.song), "")

    def test_an_outline_of_no_parts_is_none(self):
        with mock.patch.object(self.own, "sound", return_value=media.Sound([], [], -9.0)):
            self.assertIsNone(media.loudness(self.song))
        self.assertEqual(media._sounds, {})

    def test_who_waited_for_the_turn_takes_what_the_other_one_read(self):
        with mock.patch.object(media, "_known", side_effect=[None, "read meanwhile"]):
            self.assertEqual(media._sound(self.song), "read meanwhile")
        self.assertEqual(self.own.asked, [])

    def test_a_kind_it_does_not_play(self):
        for codec, wanted in (("aac", True), ("alac", False), ("mp3", True), ("drms", False), ("pcm_s16le", True)):
            said = {"format": {"duration": 3, "tags": {}}, "streams": [{"codec_type": "audio", "codec_name": codec}]}
            with mock.patch.object(media.tagread, "read", return_value=(said, b"")):
                self.assertEqual(media.about(self.song) is not None, wanted, codec)
                self.assertEqual(media.unplayed(self.song), "" if wanted else codec.upper())


if __name__ == "__main__":
    unittest.main()
