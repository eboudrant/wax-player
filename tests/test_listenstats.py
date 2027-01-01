"""Listening statistics from the history: days, streaks, sessions, the weekday by hour grid in the listener's time
zone, what was heard (genre, decade, format, age of the music), skips and albums played start to finish."""

import datetime
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import database, history, libstats, listenstats

UTC = datetime.UTC


def ts(y, m, d, h=12, mi=0):
    return datetime.datetime(y, m, d, h, mi, tzinfo=UTC).timestamp()


def row(n, start, outcome="finished", heard=200, album="K1", track=None, year=1999, genre="Jazz", codec="flac", rate=44100, bits=16):
    return {
        "id": n, "track_path": track or f"{album}/{n:02}.flac", "album_key": album, "title": f"Song {n}", "artist": "Artist", "album": album,
        "duration": 200, "started_at": start, "ended_at": start + heard, "listened": heard, "outcome": outcome,
        "counted": int(heard >= 100), "genre": genre, "year": year, "codec": codec, "sample_rate": rate, "bits": bits,
        "track_id": n, "album_id": 1, "art_hash": "h", "album_artist": "Artist",
    }  # fmt: skip


LIB = {"albums": 10, "tracks": 100, "album_tracks": {"K1": 3, "K2": 3}}


class ListenStatsTest(unittest.TestCase):
    def test_days_streaks_and_sessions(self):
        rows = [
            row(1, ts(2026, 12, 1, 20)),
            row(2, ts(2026, 12, 1, 20, 4)),  # same session: starts right after
            row(3, ts(2026, 12, 2, 9)),
            row(4, ts(2026, 12, 3, 9)),
            row(5, ts(2026, 12, 5, 9)),  # gap on the 4th: the streak starts again
        ]
        s = listenstats.compute(rows, LIB, now=ts(2026, 12, 6, 8))
        self.assertEqual([d["day"] for d in s["per_day"]], ["2026-12-01", "2026-12-02", "2026-12-03", "2026-12-05"])
        self.assertEqual(s["busiest_day"]["day"], "2026-12-01")
        self.assertEqual(s["streak"], {"current": 1, "longest": 3, "longest_end": "2026-12-03"})
        self.assertEqual(s["sessions"], 4)
        self.assertEqual(s["longest_session"]["listens"], 2)
        self.assertEqual(s["totals"]["seconds"], 1000)
        later = listenstats.compute(rows, LIB, now=ts(2026, 12, 8, 8))
        self.assertEqual(later["streak"]["current"], 0, "no listening yesterday or today")

    def test_time_zone_moves_days_and_hours(self):
        rows = [row(1, ts(2026, 12, 2, 3))]  # Wednesday 03:00 UTC = Tuesday 19:00 in California
        s = listenstats.compute(rows, LIB, now=ts(2026, 12, 2, 4), zone=listenstats.zone_of("", -480))
        self.assertEqual(s["per_day"][0]["day"], "2026-12-01")
        self.assertEqual(s["heatmap"][1][19], 200, "Tuesday, 7 pm")

    def test_summer_has_its_own_time(self):
        paris = listenstats.zone_of("Europe/Paris")
        s = listenstats.compute([row(1, ts(2026, 6, 30, 22, 30))], LIB, now=ts(2026, 12, 2), zone=paris)  # 1 July, 00:30 in Paris
        self.assertEqual(s["per_day"][0]["day"], "2026-07-01")
        self.assertEqual(s["heatmap"][2][0], 200, "Wednesday, midnight")
        self.assertEqual(s["tz"], 60, "today's")

    def test_a_zone_that_is_none(self):
        for name in ("", "Europe", "Mars/Olympus", "../../etc/passwd", "/etc/passwd", "a" * 5000, "GMT+02:00"):
            self.assertEqual(listenstats.zone_of(name, 120).utcoffset(None), datetime.timedelta(hours=2), name)

    def test_what_was_heard(self):
        rows = [
            row(1, ts(2026, 1, 1), year=2026, genre="Jazz; Bop"),
            row(2, ts(2026, 1, 2), year=1975, genre="", codec="mp3", rate=44100, bits=0, track="K1/02.mp3"),
            row(3, ts(2026, 1, 3), year=0, heard=50, outcome="skipped", rate=96000, bits=24),
        ]
        s = listenstats.compute(rows, LIB, now=ts(2026, 1, 4))
        self.assertEqual({g["label"]: g["seconds"] for g in s["genres"]}, {"Jazz": 250, "Unknown": 200})
        self.assertEqual([d["label"] for d in s["decades"]], ["1970s", "2020s", "Unknown"])
        self.assertEqual({q["label"] for q in s["quality"]}, {"CD quality", "Lossy", "Hi-res"})
        self.assertEqual({f["label"] for f in s["formats"]}, {"FLAC", "MP3"})
        self.assertEqual([a["label"] for a in s["ages"]], ["Same year", "50 years or more"])

    def test_names_in_other_capital_letters_are_one(self):
        rows = [row(1, ts(2026, 1, 1), genre="Hip Hop", heard=150), row(2, ts(2026, 1, 2), genre="HIP HOP"), row(3, ts(2026, 1, 3), genre="hip hop", heard=100)]
        for r, name in zip(rows, ("Bicep", "BICEP", "bicep"), strict=True):
            r["album_artist"] = name
        s = listenstats.compute(rows, LIB, now=ts(2026, 1, 4))
        self.assertEqual(s["genres"], [{"label": "HIP HOP", "seconds": 450}], "called as it was heard most")
        self.assertEqual(s["totals"]["artists"], 1)

    def test_skips_and_full_albums(self):
        t = ts(2026, 3, 1)
        rows = [
            row(1, t, track="K1/01"), row(2, t + 300, track="K1/02"), row(3, t + 600, track="K1/03"),  # K1 start to finish
            row(4, t + 900, album="K2", track="K2/01"), row(5, t + 1200, album="K2", track="K2/02", outcome="skipped", heard=20),
            row(6, t + 1300, album="K2", track="K2/03"),  # K2 had a skip: not played start to finish
            row(7, t + 1600, album="K2", track="K2/02", outcome="skipped", heard=10),
        ]  # fmt: skip
        s = listenstats.compute(rows, LIB, now=t + 2000)
        self.assertEqual(s["full_albums"], 1)
        self.assertEqual(s["top_full_albums"][0]["album"], "K1")
        self.assertAlmostEqual(s["skip_rate"], 2 / 7)
        self.assertEqual(s["most_skipped"][0]["title"], "Song 5")
        self.assertEqual((s["most_skipped"][0]["skips"], s["most_skipped"][0]["listens"]), (2, 2))
        self.assertAlmostEqual(s["completion"], (5 * 1 + 0.1 + 0.05) / 7)

    def test_empty(self):
        s = listenstats.compute([], LIB, now=ts(2026, 1, 1))
        self.assertEqual(s["totals"]["listens"], 0)
        self.assertIsNone(s["busiest_day"])
        self.assertIsNone(s["skip_rate"])

    def test_a_list_of_genres_counts_for_its_first(self):
        rows = [row(1, ts(2026, 1, 1), genre="Folk"), row(2, ts(2026, 1, 2), genre="Folk, Chamber pop"), row(3, ts(2026, 1, 3), genre="Folk/Jazz")]
        self.assertEqual([g["label"] for g in listenstats.compute(rows, LIB, now=ts(2026, 1, 4))["genres"]], ["Folk"])

    def test_a_clock_that_was_ahead_does_not_move_the_days_after(self):
        with tempfile.TemporaryDirectory() as tmp:
            c = database.connect(Path(tmp) / "library.db", Path(tmp) / "user.db")
            try:
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'k', 'Mixes', 'Ada', '.')")
                c.execute("INSERT INTO tracks (path, folder, mtime, size, title, duration, album_id, home_key) VALUES ('a.flac', '.', 0, 1, 'A', 200, 1, 'k')")
                track = c.execute("SELECT id FROM tracks").fetchone()[0]
                for at in (ts(2027, 12, 1), ts(2026, 12, 1), ts(2026, 12, 2), ts(2026, 12, 3)):
                    with mock.patch("server.history.time.time", lambda at=at: at):
                        listen = history.open_listen(track, 0.0, "x")
                    with mock.patch("server.history.time.time", lambda at=at: at + 200):
                        history.update_listen(listen, 200.0, 200.0, True, "finished")
                s = listenstats.listening_stats(now=ts(2026, 12, 3, 1))
            finally:
                c.close()
                database._conn = None
        self.assertEqual([d["day"] for d in s["per_day"]], ["2026-12-01", "2026-12-02", "2026-12-03", "2027-12-01"])

    def test_a_long_track_that_goes_on_counts_from_when_its_sound_began(self):
        with tempfile.TemporaryDirectory() as tmp:
            c = database.connect(Path(tmp) / "library.db", Path(tmp) / "user.db")
            try:
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'k', 'Mixes', 'Ada', '.')")
                c.execute(
                    "INSERT INTO tracks (path, folder, mtime, size, title, duration, album_id, home_key) VALUES ('a.flac', '.', 0, 1, 'Mix', 7200, 1, 'k')"
                )
                began = ts(2026, 12, 20, 0, 10)
                with mock.patch("server.history.time.time", lambda: began):
                    listen = history.open_listen(c.execute("SELECT id FROM tracks").fetchone()[0], 6600.0, "x")
                with mock.patch("server.history.time.time", lambda: began + 300):
                    history.update_listen(listen, 6900.0, 300.0, True, "stopped")
                s = listenstats.listening_stats(now=began + 400)
            finally:
                c.close()
                database._conn = None
        self.assertEqual([d["day"] for d in s["per_day"]], ["2026-12-20"])
        self.assertEqual(s["longest_session"]["end"] - s["longest_session"]["start"], 300)


class SortingTest(unittest.TestCase):
    """How old a record was when it was heard, and what a file is."""

    def test_the_age_of_a_record_by_its_year(self):
        for age, words in ((-1, 0), (0, 0), (1, 1), (4, 1), (5, 2), (19, 2), (20, 3), (49, 3), (50, 4)):
            self.assertEqual(listenstats._age(2000 + age, 2000), listenstats.AGES[words], age)
        self.assertIsNone(listenstats._age(2000, 0))

    def test_what_a_file_is_by_its_name_and_codec(self):
        self.assertEqual([libstats._format_of(*a) for a in (("a/b.FLAC", ""), ("a.m4a", "aac"), ("a.m4a", "alac"), ("a.ogg", "vorbis"), ("noext", ""))],
                         ["FLAC", "AAC", "ALAC", "VORBIS", "?"])  # fmt: skip

    def test_lossy_cd_and_hi_res(self):
        for args, words in ((("MP3", 96000, 24), "Lossy"), (("FLAC", 0, 16), "Unknown"), (("FLAC", 44100, 16), "CD quality"),
                            (("FLAC", 48000, 0), "CD quality"), (("FLAC", 44100, 24), "Hi-res"), (("FLAC", 96000, 16), "Hi-res")):  # fmt: skip
            self.assertEqual(libstats.quality_of(*args), words, args)
        self.assertEqual(
            [libstats._resolution(*a) for a in ((44100, 16), (0, 24), (96000, 0), (0, 0))], ["16 bit / 44.1 kHz", "24 bit / ? kHz", "96 kHz", "? kHz"]
        )
        self.assertIsNone(libstats._album_ref(None))

    def test_each_named_folder_has_only_its_own_size_also_with_a_wildcard_in_its_name(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        c = database.conn()
        for n, (path, size) in enumerate((("A/1.flac", 1), ("@a_b/A/1.flac", 10), ("@axb/A/1.flac", 100)), 1):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title) VALUES (?, ?, 'A', 0, ?, 't')", (n, path, size))
        c.commit()
        self.assertEqual(libstats._folder_sizes([{"name": ""}, {"name": "a_b"}, {"name": "none"}]), {"": 1, "a_b": 10, "none": 0})


if __name__ == "__main__":
    unittest.main()
