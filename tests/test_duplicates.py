"""Duplicate albums: an error for one folder, a warning across folders, the copy to keep, nothing touched on disk."""

import tempfile
import unittest
from pathlib import Path

from server import database, duplicates


class KeysTest(unittest.TestCase):
    def test_title_key(self):
        self.assertEqual(duplicates.title_key("Viva Tu (2024)"), duplicates.title_key("viva tu"))
        self.assertEqual(duplicates.title_key("Compilation: Royalties"), duplicates.title_key("Compilation- Royalties"))
        self.assertEqual(duplicates.title_key("Rock & Roll"), duplicates.title_key("Rock and Roll"))
        self.assertNotEqual(duplicates.title_key("Homework (Live)"), duplicates.title_key("Homework"))

    def test_artist_key(self):
        self.assertEqual(duplicates.artist_key("Anouar Brahem;Dave Holland;Jack DeJohnette"), duplicates.artist_key("Anouar Brahem"))
        self.assertEqual(duplicates.artist_key("The Prodigy"), duplicates.artist_key("Prodigy"))
        self.assertEqual(duplicates.artist_key("Daft Punk feat. Pharrell"), duplicates.artist_key("daft punk"))
        self.assertNotEqual(duplicates.artist_key("Massive Attack"), duplicates.artist_key("Portishead"))


class FindTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        d = Path(self.tmp.name)
        self.c = database.connect(d / "library.db", d / "user.db")
        self.next_id = 0

    def tearDown(self):
        self.c.close()
        database._conn = None
        self.tmp.cleanup()

    def album(self, title, artist, folder, codec="flac", bits=16, rate=44100, tracks=10, art="h", sizes=None):
        self.next_id += 1
        aid = self.next_id
        self.c.execute(
            "INSERT INTO albums (id, key, title, artist, folder, track_count, duration, format, art_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (aid, f"{folder}\x1f{title}", title, artist, folder, tracks, tracks * 200.0, codec.upper(), art),
        )
        for n in range(tracks):
            size = sizes[n] if sizes else 1000 * aid + n
            self.c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, codec, bits, sample_rate, album_id)"
                " VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?)",
                (f"{folder}/{aid}-{n:02}.{codec}", folder, size, f"T{n}", title, artist, codec, bits, rate, aid),
            )
        return aid

    def test_nothing_to_report(self):
        self.album("Blue Maqams", "Anouar Brahem", "A/Blue Maqams")
        self.album("Other", "Anouar Brahem", "A/Other")
        self.assertEqual(duplicates.find(), {"errors": 0, "warnings": 0, "groups": []})

    def test_same_folder_is_an_error_whatever_the_artist(self):
        self.album("Viva Tu (2024)", "Various Artists", "M/Viva Tu", tracks=11)
        self.album("Viva Tu", "Manu Chao", "M/Viva Tu", tracks=2)
        r = duplicates.find()
        self.assertEqual((r["errors"], r["warnings"]), (1, 0))
        self.assertEqual(r["groups"][0]["level"], "error")
        self.assertEqual([a["track_count"] for a in r["groups"][0]["albums"]], [11, 2], "the complete one first")

    def test_different_folders_is_a_warning_keep_the_best(self):
        mp3 = self.album("Blue Maqams", "Anouar Brahem", "Old/Blue Maqams", codec="mp3", bits=0)
        cd = self.album("Blue Maqams", "Anouar Brahem", "CD/Blue Maqams")
        hires = self.album("Blue Maqams", "Anouar Brahem;Dave Holland;Jack DeJohnette", "Hi/Blue Maqams", bits=24, rate=96000)
        r = duplicates.find()
        self.assertEqual((r["errors"], r["warnings"]), (0, 1))
        g = r["groups"][0]
        self.assertEqual(g["level"], "warning")
        self.assertFalse(g["same_files"])
        self.assertEqual([a["id"] for a in g["albums"]], [hires, cd, mp3])
        self.assertEqual([a["keep"] for a in g["albums"]], [True, False, False])

    def test_same_files_and_tie_breaks(self):
        sizes = [10, 20, 30]
        no_art = self.album("Source Lab 2", "Various Artists", "share/Source Lab 2", tracks=3, art="", sizes=sizes)
        deep = self.album("Source Lab 2", "Various Artists", "nico/more/Source Lab 2 (1996)", tracks=3, sizes=sizes)
        short = self.album("Source Lab 2", "Various Artists", "x/Source Lab 2", tracks=3, sizes=sizes)
        g = duplicates.find()["groups"][0]
        self.assertTrue(g["same_files"])
        self.assertEqual([a["id"] for a in g["albums"]], [short, deep, no_art], "cover art first, then the shorter path")

    def test_placeholder_titles_are_not_duplicates(self):
        self.album("Unknown Title", "Unknown Artist", "a")
        self.album("Unknown Title", "Unknown Artist", "b")
        self.assertEqual(duplicates.find()["groups"], [])

    def test_errors_come_first(self):
        self.album("Aaa", "X", "one")
        self.album("Aaa", "X", "two")
        self.album("Zzz", "Y", "same")
        self.album("Zzz (1999)", "Y", "same")
        self.assertEqual([g["level"] for g in duplicates.find()["groups"]], ["error", "warning"])


if __name__ == "__main__":
    unittest.main()
