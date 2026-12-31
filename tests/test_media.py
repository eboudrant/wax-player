"""The one place that looks inside files of music and pictures (server/media.py): what it answers when it cannot, and that nobody else does it."""

import math
import os
import re
import subprocess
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

    def test_nobody_else_does_it(self):
        starts = re.compile(r"\bsubprocess\b|config\.(FFMPEG|FFPROBE)")
        found = {f.stem for f in SERVER.rglob("*.py") if starts.search(f.read_text())}
        self.assertEqual(found - TALK_WITH_IT, {"media", "start"}, "start only asks whether it is there")


if __name__ == "__main__":
    unittest.main()
