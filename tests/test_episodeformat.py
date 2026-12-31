"""What an episode's file is (server/episodeformat.py): real files made with ffmpeg, an invented podcast, a pretend publisher."""

import io
import os
import shutil
import sqlite3
import unittest
from unittest import mock

import test_episodewave
import test_podcastrelay

from server import config, database, episodeformat, episodewave, outward, podcastrelay, podcasts

UNKNOWN = {"codec": "", "bitrate": 0, "sample_rate": 0, "bits": 0}


def tagged(sound, much):
    """With a tag that is so long, as one with a picture."""
    return b"ID3\x04\x00\x00" + bytes(much >> n & 0x7F for n in (21, 14, 7, 0)) + bytes(much) + sound


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class Formats(unittest.TestCase):
    def test_each_kind(self):
        for how, kind, wanted in (
            (("-c:a", "libmp3lame", "-f", "mp3"), "audio/mpeg", ("mp3", 44100, 0)),
            (("-c:a", "libmp3lame", "-ar", "22050", "-id3v2_version", "0", "-f", "mp3"), "audio/mpeg", ("mp3", 22050, 0)),
            (("-ar", "48000", "-f", "adts"), "audio/aac", ("aac", 48000, 0)),
            (("-f", "ipod"), "audio/mp4", ("aac", 0, 0)),
            (("-sample_fmt", "s32", "-ar", "96000", "-f", "flac"), "audio/flac", ("flac", 96000, 24)),
            (("-f", "wav"), "audio/wav", ("pcm_s16le", 44100, 16)),
            (("-c:a", "pcm_s24be", "-ar", "48000", "-f", "aiff"), "audio/aiff", ("pcm_s24be", 48000, 24)),
        ):
            with self.subTest(how):
                sound = test_episodewave.sound(*how, seconds=1)
                self.assertEqual(podcastrelay.kind(sound), kind)
                self.assertEqual(episodeformat.of(sound[: podcastrelay.HEAD], kind), wanted)
                self.assertEqual(episodeformat.of_file(io.BytesIO(sound), kind), wanted)

    def test_a_picture_in_front_of_the_sound(self):
        sound = tagged(test_episodewave.mp3(seconds=1), 90_000)
        self.assertEqual(episodeformat.of(sound[:4096], "audio/mpeg"), ("mp3", 0, 0))
        self.assertEqual(episodeformat.of_file(io.BytesIO(sound), "audio/mpeg"), ("mp3", 44100, 0))

    def test_a_file_that_is_anything(self):
        for start in (b"", b"ID3", b"ID3\x04", tagged(b"", 0), tagged(b"", 2**27), b"fLaC", b"RIFF1234WAVEfmt ", b"FORM1234AIFFCOMM", b"\xff\xfb"):
            for rest in (b"", bytes(60), b"\xff" * 60, *(os.urandom(60) for _ in range(300))):
                for kind in ("audio/mpeg", "audio/aac", "audio/mp4", "audio/flac", "audio/wav", "audio/aiff", "", "x"):
                    for codec, rate, bits in episodeformat.of(start + rest, kind), episodeformat.of_file(io.BytesIO(start + rest), kind):
                        self.assertIsInstance(codec, str)
                        self.assertTrue(0 <= rate <= episodeformat.MOST_RATE and 0 <= bits <= 32)

    def test_the_average(self):
        minutes = 3600
        for codec, size, seconds, kbps in (
            ("mp3", 128_000 / 8 * minutes, minutes, 128),
            ("mp3", 128_000 / 8 * minutes + 900_000, minutes, 128),  # a picture
            ("aac", 71_500 / 8 * minutes, minutes, 72),  # it is what it is
            ("mp3", 128_000 / 8 * minutes, 60, 0),  # the feed's length is wrong
            ("flac", 912_400 / 8 * 100, 100, 912),
            ("mp3", 1000, 0, 0),
            ("", 1000, 10, 0),
        ):
            with self.subTest(codec, size=size):
                self.assertEqual(episodeformat.bitrate(codec, int(size), seconds), kbps)


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class Remembered(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.sound = test_episodewave.mp3()

    def told(self):
        """The same in every answer about it."""
        answers = [podcasts.get(1)["items"][0], podcasts.episode(self.number), podcasts.as_track(self.number)]
        first, *others = ({k: a[k] for k in UNKNOWN} for a in answers)
        self.assertEqual(others, [first, first])
        return first

    def look(self):
        return podcastrelay.file(self.number, podcasts.address(self.number, mine=False), anew=True)

    def length(self, seconds):
        with database.lock():
            database.conn().execute("UPDATE u.podcast_episodes SET duration = ?", (seconds,))
            database.conn().commit()

    def test_known_once_it_was_asked_for_and_nobody_is_asked_for_it(self):
        self.assertEqual(self.told(), UNKNOWN)
        self.assertEqual(self.server.asked, [])
        self.length(8)
        self.look()
        known = self.told()
        self.assertEqual((known["codec"], known["sample_rate"], known["bits"]), ("mp3", 44100, 0))
        self.assertGreater(known["bitrate"], 30)
        self.assertEqual(len(self.server.asked), 1)
        podcastrelay._known.clear()  # the server started anew
        self.assertEqual(self.told(), known)
        self.assertEqual(len(self.server.asked), 1)

    def test_the_whole_file_says_more_and_that_stays(self):
        self.sound = tagged(self.sound, 5000)
        self.length(4000)
        file = self.look()
        self.assertEqual(self.told()["sample_rate"], 0)
        guessed = self.told()["bitrate"]
        with mock.patch.object(episodewave, "PACE", 1e9), mock.patch.object(episodewave, "_job", None):
            episodewave._make(episodewave._Job(self.number, episodewave._key(self.number)), episodewave._key(self.number))
        known = self.told()
        self.assertEqual(known["sample_rate"], 44100)
        self.assertAlmostEqual(known["bitrate"], file.size * 8 / 8.03 / 1000, delta=3)
        self.assertNotEqual(known["bitrate"], guessed)
        self.look()
        self.assertEqual(self.told(), known, "another look knows less")

    def test_another_size_is_another_file(self):
        self.length(8)
        self.look()
        before = self.told()
        self.sound = tagged(b"\xff\xfb\x90\x00" * 20000, 5000)
        self.look()
        self.assertEqual(self.told()["sample_rate"], 0)
        self.assertNotEqual(self.told()["bitrate"], before["bitrate"])

    def test_the_feed_is_read_again(self):
        self.length(8)
        self.look()
        known = self.told()
        with database.lock():
            podcasts._store(database.conn(), 1, podcasts.podcastfeed.read(test_podcastrelay.feed(test_podcastrelay.item(1))), mock.Mock(headers={}), 5.0)
            database.conn().commit()
        self.assertEqual(self.told(), known)

    def test_it_plays_when_it_cannot_be_written(self):
        with mock.patch.object(podcasts, "saw_file", side_effect=sqlite3.OperationalError("disk")):
            self.assertEqual(self.look().size, len(self.sound))
        with mock.patch.object(outward, "open", side_effect=outward.Refused("nothing")), self.assertRaises(podcastrelay.Failed):
            self.look()
        self.assertEqual(self.told(), UNKNOWN)

    def test_a_user_db_of_before(self):
        with database.lock():
            c = database.conn()
            for column, _ in podcasts.FILE_COLUMNS:
                c.execute(f"ALTER TABLE u.podcast_episodes DROP COLUMN {column}")
            c.commit()
            for _ in range(2):
                podcasts.setup(c)
        self.assertEqual(self.told(), UNKNOWN)


if __name__ == "__main__":
    unittest.main()
