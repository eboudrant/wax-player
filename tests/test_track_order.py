"""The order of names in the list of all tracks: as the page sorts the albums."""

import tempfile
import unittest
from pathlib import Path

from server import database


class TrackOrderTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        c = database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'k', 'Album', 'Various', 'A', 6)")
        names = [("Zed", "Volume 10"), ("Éva", "Volume 2"), ("adam", ""), ("", "Volume 02b"), ("Eva B", "élan")]
        for n, (artist, title) in enumerate(names, 1):
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album_id) VALUES (?, ?, 'A', ?, 0, ?, ?, 1)",
                (n, f"A/{n}.flac", n, title, artist),
            )
        c.commit()

    def order(self, sort, desc=False):
        return [t[sort] for t in database.list_tracks(sort, desc)["tracks"]]

    def test_accents_and_case_do_not_count(self):
        self.assertEqual(self.order("artist"), ["adam", "Éva", "Eva B", "Zed", ""])

    def test_numbers_by_their_value_and_no_name_at_the_end_both_ways(self):
        self.assertEqual(self.order("title"), ["élan", "Volume 2", "Volume 02b", "Volume 10", ""])
        self.assertEqual(self.order("title", desc=True), ["Volume 10", "Volume 02b", "Volume 2", "élan", ""])

    def test_liked_is_true_or_false(self):
        self.assertIs(database.list_tracks()["tracks"][0]["liked"], False)


if __name__ == "__main__":
    unittest.main()
