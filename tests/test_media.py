"""The one place that looks inside files of music and pictures (server/media.py): what it answers when it cannot, and that nobody else does it."""

import math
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
