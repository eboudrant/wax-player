"""A long history must not make the library slow: the questions the pages ask do about the same work however much was listened to.
Counted in SQLite's own steps, so the speed of the computer plays no part."""

import tempfile
import unittest
from pathlib import Path

from server import database, libstats, profiles, scanner


class LongHistoryTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.c = database.connect(root / "library.db", root / "user.db")
        for a in range(30):
            for t in range(4):
                self.c.execute(
                    "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_artist, track_no, duration, codec)"
                    " VALUES (?, ?, 1, 1, ?, 'Artist', ?, 'Artist', ?, 200, 'flac')",
                    (f"A{a}/{t}.flac", f"A{a}", f"Song {t}", f"Album {a}", t + 1),
                )
        self.c.commit()
        scanner.rebuild_albums()
        self.album = self.c.execute("SELECT id, key FROM albums WHERE title = 'Album 3'").fetchone()

    def listen(self, path, key, times, who=profiles.MAIN):
        row = (path, key, "T", "Artist", "Album", 200)
        self.c.executemany(
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, renderer, profile) VALUES (?, ?, ?, ?, ?, ?, ?, '', ?)",
            [(*row, 1000 + i, who) for i in range(times)],
        )
        self.c.executemany(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, duration, started_at, ended_at, position, listened, outcome, counted,"
            " renderer, profile, began) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 200, 200, 'finished', 1, '', ?, ?)",
            [(*row, 1000 + i, 1200 + i, who, 1000 + i) for i in range(times)],
        )
        self.c.commit()

    def steps(self, ask) -> int:
        """The work of `ask` in SQLite, in tens of steps."""
        n = 0

        def count():
            nonlocal n
            n += 1

        self.c.set_progress_handler(count, 10)
        try:
            ask()
        finally:
            self.c.set_progress_handler(None, 0)
        return n

    def test_the_work_does_not_grow_with_the_history(self):
        asks = {
            "the albums": database.list_albums,
            "an album": lambda: database.get_album(self.album["id"]),
            "the tracks by their last play": lambda: database.list_tracks("played", True),
            "the statistics of the library": libstats.library_stats,
        }
        self.listen("A3/1.flac", self.album["key"], 5)
        before = {name: self.steps(ask) for name, ask in asks.items()}
        self.listen("gone/1.flac", "gone", 3000)  # of an album that is no longer there: nothing here is about it
        for name, ask in asks.items():
            with self.subTest(name):
                self.assertLess(self.steps(ask), before[name] * 1.5 + 50)

    def test_the_numbers_are_the_same(self):
        sam = profiles.add("Sam")
        self.listen("A3/1.flac", self.album["key"], 3)
        self.listen("A3/1.flac", self.album["key"], 2, sam)
        for who, times in ((profiles.MAIN, 3), (sam, 2)):
            with self.subTest(who), profiles.use(who):
                track = next(t for t in database.get_album(self.album["id"])["tracks"] if t["path"] == "A3/1.flac")
                self.assertEqual((track["plays"], track["listened"]), (times, times * 200))
                self.assertEqual(next(a["plays"] for a in database.list_albums() if a["id"] == self.album["id"]), times)
                first = database.list_tracks("played", True)["tracks"][0]
                self.assertEqual((first["plays"], first["last_played"]), (times, 1000 + times - 1))

    def test_the_album_list_reads_no_track(self):
        """Each of its questions about the tracks is answered from an index: the table itself comes from the disk."""
        said = []
        self.c.set_trace_callback(said.append)
        database.list_albums()
        self.c.set_trace_callback(None)
        plans = [r[3] for sql in said if "tracks" in sql for r in self.c.execute(f"EXPLAIN QUERY PLAN {sql}")]
        about = [p for p in plans if p.startswith(("SCAN t", "SEARCH t")) and "album_tags" not in p]
        self.assertTrue(about)
        for p in about:
            self.assertTrue("COVERING" in p or "tracks_home" in p, p)


if __name__ == "__main__":
    unittest.main()
