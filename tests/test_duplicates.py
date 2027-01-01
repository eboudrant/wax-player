"""Duplicate albums: an error for one folder, a warning across folders, the copy to keep, nothing touched on disk."""

import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import database, duplicates, scanner


class WhyTwiceTest(unittest.TestCase):
    """Why two albums of one folder share a title, on their tags alone."""

    def kind(self, a: list, b: list):
        """Each track: (folder, album tag, disc number, title)."""
        rows = [
            {"album_id": i, "path": f"{folder}/{n}", "folder": folder, "title": title, "album": album, "album_artist": "A", "artist": "A",
             "year": 2000, "disc_no": disc, "track_no": n}
            for i, tracks in ((1, a), (2, b))
            for n, (folder, album, disc, title) in enumerate(tracks, 1)
        ]  # fmt: skip
        with mock.patch.object(database, "query", return_value=rows):
            return duplicates.explain([{"id": 1, "folder": "f"}, {"id": 2, "folder": "f"}])

    def test_the_same_songs_are_copies_and_songs_without_a_title_are_not_compared(self):
        self.assertEqual(self.kind([("f", "T", 0, "One")], [("f", "T", 0, "one"), ("f", "T", 0, "two")])["kind"], "copies")
        self.assertEqual(self.kind([("f", "T", 0, "")], [("f", "T", 0, "")])["kind"], "split")
        self.assertEqual(self.kind([], [("f", "T", 0, "One")])["kind"], "discs", "an album that has no track any more shares none")

    def test_discs_are_told_by_folders_or_by_tags_that_every_track_has(self):
        def of(a, b):
            return self.kind([(*t, "x") for t in a], [(*t, "y") for t in b])["kind"]

        self.assertEqual(of([("f/1", "T", 0)], [("f/2", "T", 0)]), "discs")
        self.assertEqual(of([("f", "T (Disc 1)", 0)], [("f", "T (Disc 2)", 0)]), "discs")
        self.assertEqual(of([("f", "T (Disc 1)", 0)], [("f", "T (Disc 1)", 0)]), "split")
        self.assertEqual(of([("f", "T (Disc 1)", 0)], [("f", "T", 0)]), "split", "one says no disc")
        self.assertEqual(of([("f", "T", 1)], [("f", "T", 2)]), "discs")
        self.assertEqual(of([("f", "T", 1)], [("f", "T", 1)]), "split")
        self.assertEqual(of([("f", "T", 1)], [("f", "T", 0)]), "split")

    def test_only_a_tag_that_each_album_agrees_on_and_that_differs_is_named(self):
        got = self.kind([("f", "T", 0, "x"), ("f", "U", 0, "y")], [("f", "V", 0, "z")])
        self.assertEqual(got["differences"], [], "one varies inside itself")
        got = self.kind([("f", "T", 0, "x")], [("f", "V", 0, "z")])
        self.assertEqual([d["field"] for d in got["differences"]], ["album"])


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

    def test_the_same_name_but_for_the_year_with_other_songs_is_no_copy(self):
        first = self.album("Ada (1994)", "Ada", "A/1994")
        second = self.album("Ada (2001)", "Ada", "A/2001")
        self.c.execute("UPDATE tracks SET title = 'Other ' || title WHERE album_id = ?", (second,))
        self.assertEqual(duplicates.find()["groups"], [])
        copy = self.album("Ada", "Ada", "Old/2001", codec="mp3", tracks=8)
        self.c.execute("UPDATE tracks SET title = 'Other ' || title WHERE album_id = ?", (copy,))
        groups = duplicates.find()["groups"]
        self.assertEqual([[a["id"] for a in g["albums"]] for g in groups], [[second, copy]])
        self.assertNotIn(first, [a["id"] for a in groups[0]["albums"]])

    def test_copies_stay_copies_when_their_songs_are_named_in_another_way(self):
        ids = [self.album("Orbits (2011)", "Ada", "A/1"), self.album("Orbits", "Ada", "A/2"), self.album("Orbits", "Ada", "A/3", codec="mp3")]
        self.c.execute("UPDATE tracks SET title = '01-' || title WHERE album_id = ?", (ids[1],))
        self.c.execute("UPDATE tracks SET title = title || ' - 2011 Remaster' WHERE album_id = ?", (ids[2],))
        self.assertEqual([len(g["albums"]) for g in duplicates.find()["groups"]], [3])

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


class ExplainTest(FindTest):
    """An error says what it is: two copies, the discs of one set, or one album whose tags disagree."""

    def tagged(self, folder, album_tag, artist, tracks, sub="", disc=0, size_base=None):
        """An album row and its tracks: tracks = [(track_no, title)]."""
        self.next_id += 1
        aid = self.next_id
        title = scanner.strip_disc(album_tag)[0]  # the album row has no disc marker, its tracks' tags keep it
        self.c.execute(
            "INSERT INTO albums (id, key, title, artist, folder, track_count, duration, format, art_hash) VALUES (?, ?, ?, ?, ?, ?, ?, 'FLAC', 'h')",
            (aid, f"{folder}\x1f{title}", title, artist or "Various Artists", folder, len(tracks), len(tracks) * 200.0),
        )
        for n, name in tracks:
            path = f"{folder}/{sub + '/' if sub else ''}{aid}-{n:02} - {name}.flac"
            self.c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, track_no, disc_no, codec, album_id)"
                " VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, 'flac', ?)",
                (path, f"{folder}/{sub}" if sub else folder, (size_base or aid * 1000) + n, name, album_tag, artist, n, disc, aid),
            )
        return aid

    def error(self):
        groups = [g for g in duplicates.find()["groups"] if g["level"] == "error"]
        self.assertEqual(len(groups), 1)
        return groups[0]

    def test_split_album(self):
        most = self.tagged("Viva", "Viva Tu (2024)", "", [(n, f"Song {n}") for n in (1, 2, 3, 5)])
        few = self.tagged("Viva", "Viva Tu", "Manu Chao", [(4, "Song 4"), (6, "Song 6")])
        g = self.error()
        self.assertEqual(g["kind"], "split")
        self.assertEqual({d["field"] for d in g["differences"]}, {"album", "artist"})
        self.assertEqual(g["tracks"][str(most)]["numbers"], "1-3, 5")
        self.assertEqual(g["tracks"][str(few)]["files"], [f"{few}-04 - Song 4.flac", f"{few}-06 - Song 6.flac"])

    def test_discs_of_one_set(self):
        self.tagged("Mo Wax", "Mo' Wax: Royalties - CD1", "", [(n, f"A{n}") for n in (1, 2, 3)], sub="CD1", disc=1, size_base=500)
        self.tagged("Mo Wax", "Mo' Wax- Royalties - CD2", "", [(n, f"B{n}") for n in (1, 2, 3)], sub="CD2", disc=2, size_base=500)  # same sizes by chance
        self.assertEqual(duplicates.find()["groups"], [], "CD1/ and CD2/ with other tracks: one set, not a duplicate")
        albums = database.query("SELECT * FROM albums")
        for a in albums:
            a["sizes"] = ""
        self.assertEqual(duplicates.explain(albums)["kind"], "discs")

    def test_two_copies(self):
        self.tagged("Dup", "Dup", "X", [(n, f"Song {n}") for n in (1, 2, 3)])
        self.tagged("Dup", "Dup (2001)", "X", [(n, f"Song {n}") for n in (1, 2, 3)])
        self.assertEqual(self.error()["kind"], "copies")

    def test_ranges(self):
        self.assertEqual(duplicates._ranges([1, 2, 3, 5, 7, 8, 10]), "1-3, 5, 7-8, 10")
        self.assertEqual(duplicates._ranges([]), "")

    def test_a_missing_tag_reads_empty(self):
        self.assertEqual(duplicates._summary([None, None]), "", "no year tag: empty, not 'None'")
        self.assertEqual(duplicates._summary([None, ""]), "")
        self.assertEqual(duplicates._summary([2019, "2019"]), "2019")
        self.assertIsNone(duplicates._summary([2019, None]), "they differ inside the album")


if __name__ == "__main__":
    unittest.main()
