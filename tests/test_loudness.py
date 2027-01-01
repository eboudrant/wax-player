"""Album loudness (server/loudness.py) without ffmpeg: what is kept, what is asked for and the pass in the background. Measuring real
files is in test_levelling.py."""

import contextlib
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import database, libraries, loudness, media, scanner


class Library(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        database.connect(root / "library.db", root / "user.db")
        self.tracks = 0
        for what in (
            mock.patch.object(libraries, "resolve", lambda p: Path("/music") / p),
            mock.patch.object(loudness, "_not_measured", {}),
            mock.patch.object(loudness, "_wanted", []),
            mock.patch.object(loudness, "_state", {"running": False, "done": 0, "total": 0, "current": ""}),
            mock.patch.object(loudness, "_trigger"),
        ):
            what.start()
            self.addCleanup(what.stop)
        patch = mock.patch.object(media, "loudness", return_value=-20.0)
        self.measured = patch.start()
        self.addCleanup(patch.stop)
        tags = mock.patch.object(media, "about", return_value=None)
        self.about = tags.start()
        self.addCleanup(tags.stop)

    def album(self, n, tracks=2, added=0):
        """An album `n` with that many tracks of 100 seconds; its key."""
        key, c = f"A{n}", database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, added_at) VALUES (?, ?, 'T', 'Artist', ?, ?)", (n, key, key, added))
        for i in range(tracks):
            self.tracks += 1
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, home_key)"
                " VALUES (?, ?, ?, 0, 0, 'S', 'Artist', 'T', ?, 100, ?, ?)",
                (self.tracks, f"{key}/{i}.flac", key, i, n, key),
            )
        c.commit()
        return key

    def one_disc(self, key, *discs):
        """The albums `discs` are one disc: the set `key`."""
        c = database.conn()
        for i, d in enumerate(discs):
            c.execute(
                "INSERT INTO set_discs (disc_key, album_key, position, merged, name, title, artist, year, genre,"
                " folder, track_count, duration, format, added_at)"
                " VALUES (?, ?, ?, 1, '', 'T', 'Artist', 0, '', '', 2, 200, 'FLAC', 0)",
                (d, key, i),
            )
        c.commit()

    def keep(self, key, lufs, tracks=2):
        loudness._store(key, lufs, "r128", tracks)


class NumbersTest(unittest.TestCase):
    def test_what_is_no_number_gives_no_gain(self):
        self.assertIsNone(loudness.gain_for(float("-inf")), "silence")
        self.assertIsNone(loudness.gain_for(float("nan")))

    def test_a_track_without_a_length_or_a_number_does_not_count(self):
        self.assertEqual(loudness.album_lufs([(-10.0, 100), (-30.0, 0), (float("-inf"), 100)]), -10.0)

    def test_a_tag_that_cannot_be_read_is_none(self):
        for data, want in ((None, None), ({"format": {}}, None), ({"format": {"tags": None}}, None)):
            with self.subTest(data), mock.patch.object(media, "about", return_value=data):
                self.assertEqual(loudness.tag_album_gain("x"), want)
        tags = {"format": {"tags": {"ReplayGain_Album_Gain": " -7.25 dB "}}}
        with mock.patch.object(media, "about", return_value=tags):
            self.assertEqual(loudness.tag_album_gain("x"), -7.25)


class MeasureTest(Library):
    def test_tags_that_do_not_agree_are_not_used(self):
        key = self.album(1)
        for gains in (["-3.0 dB", "-5.0 dB"], ["-3.0 dB", None]):
            with self.subTest(gains):
                loudness.forget({key})
                self.about.side_effect = [{"format": {"tags": {"replaygain_album_gain": g} if g else {}}} for g in gains]
                self.assertEqual(loudness.measure_album(key), {"lufs": -20.0, "source": "r128", "tracks": 2})

    def test_an_album_with_other_tracks_is_measured_again(self):
        key = self.album(1)
        self.keep(key, -9.0, tracks=1)
        self.assertIsNone(loudness.stored(key, 2))
        self.assertEqual(loudness.measure_album(key)["lufs"], -20.0)
        self.assertEqual(loudness.stored(key, 2)["lufs"], -20.0)

    def test_an_album_that_is_not_there(self):
        self.assertIsNone(loudness.measure_album("nothing"))
        self.assertEqual(loudness.album_gain("nothing"), (None, "unknown"))
        self.assertEqual(loudness._wanted, [], "not asked for")

    def test_what_was_measured_while_waiting_is_not_measured_again(self):
        key = self.album(1)

        @contextlib.contextmanager
        def waited():
            self.keep(key, -9.0)  # by whoever had the turn
            yield

        with mock.patch.object(loudness, "_measure_lock", waited()):
            self.assertEqual(loudness.measure_album(key)["lufs"], -9.0)
        self.measured.assert_not_called()

    def test_asked_for_twice_it_waits_once(self):
        loudness.want("A1")
        loudness.want("A1")
        self.assertEqual(loudness._wanted, ["A1"])


class OneDiscTest(Library):
    """A set made one disc: its loudness comes from the albums inside."""

    def setUp(self):
        super().setUp()
        self.discs = self.album(1), self.album(2)
        self.one_disc("set", *self.discs)

    def test_worked_out_from_its_albums(self):
        for d, lufs in zip(self.discs, (-10.0, -20.0), strict=True):
            self.keep(d, lufs)
        whole = loudness.measure_album("set")
        self.assertEqual((whole["source"], whole["tracks"]), ("discs", 4))
        self.assertAlmostEqual(whole["lufs"], -12.6, delta=0.05)
        self.assertEqual(loudness.album_gain("set"), (loudness.gain_for(whole["lufs"]), "ready"))
        self.measured.assert_not_called()

    def test_asked_for_until_every_disc_was_tried(self):
        self.keep(self.discs[0], -10.0)
        self.assertEqual(loudness.album_gain("set"), (None, "measuring"))
        self.assertEqual(loudness._wanted, ["set"])
        loudness._not_measured[self.discs[1]] = 2  # tried, and nothing came of it
        self.assertEqual(loudness.album_gain("set"), (loudness.gain_for(-10.0), "ready"), "by the disc that could be")

    def test_nothing_of_it_could_be_measured(self):
        self.measured.return_value = None
        self.assertIsNone(loudness.measure_album("set"))
        self.assertEqual(loudness.album_gain("set"), (None, "unknown"))
        self.assertEqual(loudness._wanted, [])


class Enough(Exception):
    pass


class BackgroundTest(Library):
    """The worker, run here: it ends when it would wait the second time."""

    def run_it(self, enabled=lambda: False, rounds=1):
        loudness._trigger.wait.side_effect = [None] * rounds + [Enough]
        with mock.patch.object(loudness.threading, "Thread") as thread:
            loudness.start_background(enabled)
        with mock.patch("builtins.print") as said, self.assertRaises(Enough):
            thread.call_args.kwargs["target"]()
        return said

    def order(self):
        done = []
        real = loudness.measure_album

        def measure(key):
            done.append(key)
            return real(key)

        patch = mock.patch.object(loudness, "measure_album", measure)
        patch.start()
        self.addCleanup(patch.stop)
        return done

    def test_only_what_was_asked_for_while_levelling_is_off(self):
        self.album(1), self.album(2)
        loudness.want("A2")
        done = self.order()
        self.run_it()
        self.assertEqual(done, ["A2"])
        self.assertIsNotNone(loudness.stored("A2"))

    def test_the_whole_library_newest_first_while_it_is_on(self):
        self.album(1, added=1), self.album(2, added=2), self.album(3, added=3)
        done = self.order()
        with mock.patch.object(scanner, "arriving_album_ids", return_value={3}):
            self.run_it(lambda: True)
        self.assertEqual(done, ["A2", "A1"], "not the one that is still being copied")
        self.assertEqual(loudness.state(), {"running": False, "done": 2, "total": 2, "current": ""})

    def test_an_album_about_to_play_goes_first(self):
        self.album(1, added=1), self.album(2, added=2)
        done = []

        def measure(key):
            done.append(key)
            if key == "A2":
                loudness.want("A9")

        with mock.patch.object(loudness, "measure_album", measure), mock.patch.object(scanner, "arriving_album_ids", return_value=set()):
            self.run_it(lambda: True)
        self.assertEqual(done, ["A2"], "the pass is left for what is asked for")
        self.assertEqual(loudness._wanted, ["A9"])

    def test_turned_off_in_the_middle_of_a_pass_it_stops(self):
        self.album(1, added=1), self.album(2, added=2)
        done = self.order()
        with mock.patch.object(scanner, "arriving_album_ids", return_value=set()):
            self.run_it(mock.Mock(side_effect=[True, True, False]))
        self.assertEqual(done, ["A2"])
        loudness._trigger.set.assert_called_once_with()  # back to the top at once

    def test_one_that_fails_does_not_end_the_worker(self):
        self.album(1), self.album(2)
        loudness.want("A1")
        with mock.patch.object(loudness, "measure_album", side_effect=OSError("disk")) as tried:
            with mock.patch.object(scanner, "arriving_album_ids", return_value=set()):
                said = self.run_it(lambda: True)
        self.assertEqual(tried.call_count, 3)
        self.assertEqual(said.call_count, 3)
        self.assertFalse(loudness.state()["running"])


if __name__ == "__main__":
    unittest.main()
