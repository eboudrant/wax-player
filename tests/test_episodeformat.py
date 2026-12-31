"""What an episode's file is (server/episodeformat.py): real files made with ffmpeg, an invented podcast, a pretend publisher."""

import io
import os
import shutil
import struct
import unittest
from unittest import mock

import test_episodewave
import test_podcastrelay

from server import config, database, episodeformat, episodewave, outward, player, podcastrelay, podcasts
from server.episodeformat import Sound

UNKNOWN = {"codec": "", "bitrate": 0, "sample_rate": 0, "bits": 0}


def tagged(sound, much):
    """With a tag that is so long, as one with a picture."""
    return b"ID3\x04\x00\x00" + bytes(much >> n & 0x7F for n in (21, 14, 7, 0)) + bytes(much) + sound


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class Formats(unittest.TestCase):
    def both(self, sound, kind):
        return episodeformat.of(sound[: podcastrelay.HEAD], kind), episodeformat.of_file(io.BytesIO(sound), kind)

    def test_each_kind(self):
        for how, kind, wanted in (
            (("-c:a", "libmp3lame", "-id3v2_version", "0", "-f", "mp3"), "audio/mpeg", ("mp3", 44100, 0)),
            (("-c:a", "libmp3lame", "-ar", "22050", "-id3v2_version", "0", "-f", "mp3"), "audio/mpeg", ("mp3", 22050, 0)),
            (("-ar", "48000", "-f", "adts"), "audio/aac", ("aac", 48000, 0)),
            (("-ar", "22050", "-f", "adts"), "audio/aac", ("aac", 0, 0)),
            (("-movflags", "faststart", "-f", "ipod"), "audio/mp4", ("aac", 44100, 0)),
            (("-c:a", "alac", "-movflags", "faststart", "-f", "ipod"), "audio/mp4", ("alac", 44100, 0)),
            (("-sample_fmt", "s32", "-ar", "96000", "-f", "flac"), "audio/flac", ("flac", 96000, 24)),
            (("-f", "wav"), "audio/wav", ("pcm_s16le", 44100, 16)),
            (("-c:a", "pcm_s24le", "-ar", "96000", "-f", "wav"), "audio/wav", ("pcm_s24le", 96000, 24)),
            (("-c:a", "pcm_f32le", "-f", "wav"), "audio/wav", ("pcm_f32le", 44100, 32)),
            (("-c:a", "pcm_u8", "-f", "wav"), "audio/wav", ("", 0, 0)),
            (("-c:a", "pcm_s24be", "-ar", "48000", "-f", "aiff"), "audio/aiff", ("pcm_s24be", 48000, 24)),
        ):
            with self.subTest(how):
                sound = test_episodewave.sound(*how, seconds=1)
                self.assertEqual(podcastrelay.kind(sound), kind)
                self.assertEqual([s[:3] for s in self.both(sound, kind)], [wanted, wanted])

    def test_an_mp4_that_says_it_at_its_end(self):
        for codec in ("aac", "alac"):
            sound = test_episodewave.sound("-c:a", codec, "-f", "ipod")
            first, whole = self.both(sound, "audio/mp4")
            self.assertEqual((first, whole[:3]), (Sound(), (codec, 44100, 0)))
            self.assertTrue(0 < whole.lead < len(sound) / 2)
            cover = sound + struct.pack(">I4s", 100_008, b"free") + bytes(100_000)
            self.assertEqual(episodeformat.of_file(io.BytesIO(cover), "audio/mp4").lead, whole.lead + 100_008)

    def test_an_mp4_in_many_pieces(self):
        sound = test_episodewave.sound("-movflags", "frag_keyframe+empty_moov", "-frag_duration", "100000", "-f", "ipod")
        self.assertGreater(sound.count(b"mdat"), 50)
        self.assertEqual(episodeformat.of_file(io.BytesIO(sound), "audio/mp4"), Sound("aac", 44100))

    def test_a_picture_in_front_of_the_sound(self):
        sound = tagged(test_episodewave.sound("-c:a", "libmp3lame", "-id3v2_version", "0", "-f", "mp3", seconds=1), 90_000)
        self.assertEqual(self.both(sound, "audio/mpeg"), (Sound("mp3", 0, 0, 90_010), Sound("mp3", 44100, 0, 90_010)))
        self.assertEqual(self.both(tagged(sound, 50), "audio/mpeg"), (Sound("mp3", 0, 0, 90_070), Sound("mp3", 44100, 0, 90_070)))

    def test_a_tag_in_front_of_something_else(self):
        for how, wanted in ((("-ar", "48000", "-f", "adts"), "aac"), (("-f", "flac"), "flac"), (("-c:a", "mp2", "-f", "mp2"), "")):
            sound = tagged(test_episodewave.sound(*how, seconds=1), 300)
            self.assertEqual([s.codec for s in self.both(sound, "audio/mpeg")], [wanted] * 2)

    def test_a_file_that_is_anything(self):
        box = struct.pack(">I4s", 16, b"ftyp") + bytes(8)
        for start in (b"", b"ID3", b"ID3\x04", tagged(b"", 0), tagged(b"", 2**27), b"fLaC", b"RIFF1234WAVEfmt ", b"FORM1234AIFFCOMM", b"\xff\xfb", box,
                      box + struct.pack(">I4s", 1, b"free"), box + struct.pack(">I4s", 40, b"moov") + b"stsd", box * 90):  # fmt: skip
            for rest in (b"", bytes(60), b"\xff" * 60, *(os.urandom(60) for _ in range(200))):
                for kind in ("audio/mpeg", "audio/aac", "audio/mp4", "audio/flac", "audio/wav", "audio/aiff", "", "x"):
                    for codec, rate, bits, lead in self.both(start + rest, kind):
                        self.assertIsInstance(codec, str)
                        self.assertTrue(0 <= rate <= episodeformat.MOST_RATE and 0 <= bits <= 32 and lead >= 0)

    def test_the_average(self):
        hour = 3600
        for codec, size, seconds, kbps in (
            ("mp3", 128_000 / 8 * hour, hour, 128),
            ("mp3", 128_000 / 8 * hour, hour + 30, 128),  # told in whole minutes
            ("aac", 71_500 / 8 * hour, hour, 72),  # it is what it is
            ("mp3", 128_000 / 8 * hour, hour / 3, 0),  # the feed's length is wrong
            ("mp3", 320_000 / 8 * hour, hour, 320),
            ("flac", 912_400 / 8 * 100, 100, 912),
            ("mp3", 1000, 0, 0),
            ("mp3", -5, 10, 0),
            ("", 1000, 10, 0),
        ):
            with self.subTest(codec, size=size):
                self.assertEqual(episodeformat.bitrate(codec, int(size), seconds), kbps)


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class Remembered(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.plain = test_episodewave.sound("-c:a", "libmp3lame", "-b:a", "64k", "-id3v2_version", "0", "-f", "mp3")
        self.sound = tagged(self.plain, 5000)
        self.length(8)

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

    def fetched(self):
        with mock.patch.object(episodewave, "PACE", 1e9), mock.patch.object(episodewave, "_job", None):
            episodewave._make(episodewave._Job(self.number, episodewave._key(self.number)), episodewave._key(self.number))

    def test_a_look_is_told_to_nobody_but_who_plays_it(self):
        """In private listening the others must not see that somebody opened it: what the relay learns stays in memory."""
        self.assertEqual(self.told(), UNKNOWN)
        self.assertEqual(self.server.asked, [], "nobody is asked for it")
        self.look()
        self.assertEqual(self.told(), UNKNOWN)
        for entry, wanted in ((player.Entry(1, self.number, kind="audio/mpeg"), "mp3"), (player.Entry(2, self.number), "")):
            self.assertEqual(player._track(self.number, player._sent(entry))["codec"], wanted, "nor to who has it in a queue")

    def test_what_plays_is_told_and_not_the_file_of_before(self):
        self.look()
        episodewave.saw(self.number)
        self.sound = tagged(self.plain + self.plain, 5000)
        self.look()
        track = player._track(self.number, podcastrelay.known(self.number))
        self.assertEqual((track["bitrate"], self.told()["bitrate"]), (128, 64))

    def test_two_tags(self):
        self.sound = tagged(tagged(self.plain, 20_000), 5000)
        self.look()
        self.fetched()
        known = self.told()
        self.assertEqual(known["bitrate"], 64)
        episodewave.saw(self.number)
        self.assertEqual(self.told(), known)

    def test_the_whole_file_is_no_mp3(self):
        self.sound = tagged(test_episodewave.sound("-c:a", "mp2", "-f", "mp2"), 5000)
        self.look()
        episodewave.saw(self.number)
        self.assertEqual(self.told()["codec"], "mp3")
        self.fetched()
        self.assertEqual(self.told(), UNKNOWN)

    def test_listened_to(self):
        self.look()
        episodewave.saw(self.number)
        known = self.told()
        self.assertEqual(known, {"codec": "mp3", "bitrate": 64, "sample_rate": 0, "bits": 0})
        podcastrelay._known.clear()  # the server started anew
        episodewave.saw(self.number)
        self.assertEqual((self.told(), len(self.server.asked)), (known, 1))
        self.length(16)  # the feed is corrected
        self.assertEqual(self.told()["bitrate"], 32)

    def test_the_whole_file_says_more_and_that_stays(self):
        self.length(4000)
        self.look()
        episodewave.saw(self.number)
        self.fetched()
        known = self.told()
        self.assertEqual(known, {"codec": "mp3", "bitrate": 64, "sample_rate": 44100, "bits": 0}, "by its real length")
        self.look()
        episodewave.saw(self.number)
        self.assertEqual(self.told(), known, "the first bytes know less")

    def test_a_guess_gives_way(self):
        self.sound = tagged(test_episodewave.sound("-ar", "48000", "-f", "adts"), 5000)
        self.look()
        episodewave.saw(self.number)
        self.assertEqual(self.told()["codec"], "mp3")
        self.fetched()
        self.assertEqual((self.told()["codec"], self.told()["sample_rate"]), ("aac", 48000))
        episodewave.saw(self.number)
        self.assertEqual(self.told()["codec"], "aac")

    def test_another_size_is_another_file(self):
        self.look()
        self.fetched()
        self.sound = tagged(self.plain + self.plain, 5000)
        self.look()
        episodewave.saw(self.number)
        self.assertEqual((self.told()["sample_rate"], self.told()["bitrate"]), (0, 128), "by the feed's length again")

    def test_another_one_plays_before_the_first_was_read(self):
        self.look()
        real = episodewave._measure

        def measure(*a):
            self.sound = tagged(self.plain + self.plain, 5000)
            self.look()
            episodewave.saw(self.number)
            return real(*a)

        with mock.patch.object(episodewave, "_measure", measure):
            self.fetched()
        self.assertEqual(self.told()["bitrate"], 128)

    def test_the_feed_is_read_again(self):
        self.look()
        self.fetched()
        known = self.told()
        with database.lock():
            podcasts._store(database.conn(), 1, podcasts.podcastfeed.read(test_podcastrelay.feed(test_podcastrelay.item(1))), mock.Mock(headers={}), 5.0)
            database.conn().commit()
        self.assertEqual(self.told(), known)

    def test_a_publisher_that_does_not_answer(self):
        with mock.patch.object(outward, "open", side_effect=outward.Refused("nothing")), self.assertRaises(podcastrelay.Failed):
            self.look()
        episodewave.saw(self.number)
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
