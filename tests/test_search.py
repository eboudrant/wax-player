"""The order of the tracks a search finds: an artist's own tracks first when the text is their name."""

import json
import sys
import tempfile
import unicodedata
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from server import database

ALBUMS = [(1, "Tall Grass", "Mira"), (2, "Night Bus", "Various Artists"), (3, "Harbour Songs", "The Lanterns"), (4, "\u00c9toile", "Zo\u00e9 Blanc")]
TRACKS = [  # title, artist, album
    ("Opening", "Mira", 1),
    ("Second Wind", "Mira", 1),
    ("Duet", "Someone Else", 1),
    ("Mira", "Night Drivers", 2),
    ("Dancing with Mira", "Night Drivers", 2),
    ("A Guest Song", "Mira feat. Someone", 2),
    ("Mira Mira", "Mirabel", 2),
    ("Lanterns", "Night Drivers", 2),
    ("Slow Boat", "The Lanterns", 3),
    ("Neige", "Zo\u00e9 Blanc", 4),
]


class SearchOrderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        c = database.connect(root / "library.db", root / "user.db")
        for i, title, artist in ALBUMS:
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, ?, ?)", (i, f"{i}\x1f{title}", title, artist, str(i)))
        for n, (title, artist, album) in enumerate(TRACKS):
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id) VALUES (?, ?, 0, 0, ?, ?, ?, ?)",
                (f"{album}/{n}.flac", str(album), title, artist, ALBUMS[album - 1][1], album),
            )
        # the artist of the album, for the tracks of other artists on it
        c.execute("UPDATE tracks SET album_artist = (SELECT artist FROM albums a WHERE a.id = album_id)")
        c.commit()
        database.rebuild_search_index()

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def titles(self, text, **kw):
        return [t["title"] for t in database.search_tracks(text, **kw)]

    def test_an_artists_name_brings_their_tracks_first(self):
        found = self.titles("mira")
        self.assertEqual(set(found[:3]), {"Opening", "Second Wind", "A Guest Song"})  # theirs, with a guest too
        self.assertEqual(found[3], "Duet")  # then the rest of their album
        self.assertEqual(set(found[4:]), {"Mira", "Dancing with Mira", "Mira Mira"})  # then what mentions the name; Mirabel is someone else
        self.assertNotIn("Mira", self.titles("mira", limit=4))  # a common word in titles does not push them out

    def test_names_as_they_are_typed(self):
        for text in ("lanterns", "The Lanterns", "LANTERNS ", "lanterns,"):
            self.assertEqual(self.titles(text)[0], "Slow Boat", text)
        self.assertEqual(self.titles("zoe blanc"), ["Neige"])
        for text in ("Zo\u00e9 Blanc", "Zoe\u0301 Blanc", "E\u0301toile"):  # an accent apart from its letter: copied from a file's name on a Mac
            self.assertEqual(self.titles(text), ["Neige"], ascii(text))
            self.assertEqual(database.list_tracks(text=text)["total"], 1, ascii(text))

    def test_signs_that_are_always_apart_and_titles_that_are_kept_so(self):
        titles = ("\u0130stanbul Nights", "Spin\u0308al Column", unicodedata.normalize("NFD", "\ud55c\uad6d\uc758 \ub178\ub798"), "Harbour _ Lights")
        c = database.conn()
        for n, title in enumerate(titles):
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id) VALUES (?, '2', 0, 0, ?, 'Guests', 'Night Bus', 2)",
                (f"2/more{n}.flac", title),
            )
        c.commit()
        self.addCleanup(database.rebuild_search_index)
        self.addCleanup(c.execute, "DELETE FROM tracks WHERE artist = 'Guests'")
        database.rebuild_search_index()
        for title in titles:
            for form in ("NFC", "NFD"):
                self.assertEqual(self.titles(unicodedata.normalize(form, title)), [title], ascii(title))
        self.assertEqual(self.titles("istanbul nig"), [titles[0]])
        self.assertEqual(self.titles("harbour _\u0301 lig"), [titles[3]])  # a "_" is no word, as for the index

    def test_within_a_tag_or_the_liked_tracks(self):
        c = database.conn()
        c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES ('1\x1fTall Grass', 'late night', 0)")
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('track', '1/0.flac', 0)")
        c.commit()
        self.assertEqual(set(self.titles("mira", tag="late night")), {"Opening", "Second Wind", "Duet"})
        self.assertEqual(self.titles("lanterns", tag="late night"), [])
        self.assertEqual(self.titles("mira", tag="no such tag"), [])
        self.assertEqual(self.titles("mira", liked=True), ["Opening"])
        self.assertEqual(self.titles("mira", tag="late night", liked=True), ["Opening"])

    def test_an_albums_name_brings_its_songs_in_its_order(self):
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (8, '8', 'Paper Kites Live', 'Otto', '8'), (9, '9', 'Paper Kites', 'Otto', '9')")
        songs = [
            (9, 2, 1, "Zinc"),
            (9, 1, 2, "Paper Kites"),
            (9, 1, 1, "Quarry"),
            (9, 2, 2, "A"),
            (8, 1, 1, "Hello"),
            (2, 1, 9, "Two Paper Kites"),
            (2, 1, 8, "Paper"),
        ]
        for n, (album, disc, no, title) in enumerate(songs):
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id, album_disc, track_no)"
                " VALUES (?, 'kites', 0, 0, ?, 'Otto', (SELECT title FROM albums WHERE id = ?), ?, ?, ?)",
                (f"kites/{n}.flac", title, album, album, disc, no),
            )
        c.commit()
        self.addCleanup(database.rebuild_search_index)
        self.addCleanup(c.execute, "DELETE FROM albums WHERE id > 7")
        self.addCleanup(c.execute, "DELETE FROM tracks WHERE folder = 'kites'")
        database.rebuild_search_index()
        self.assertEqual(self.titles("paper kites"), ["Quarry", "Paper Kites", "Zinc", "A", "Two Paper Kites", "Hello"])
        self.assertEqual(self.titles("paper kit"), ["Two Paper Kites", "Quarry", "Paper Kites", "Zinc", "A", "Hello"])  # no whole name yet
        self.assertEqual(self.titles("paper kites", limit=3), ["Quarry", "Paper Kites", "Zinc"])

    def test_a_song_called_so_is_not_lost_among_many_that_have_the_word(self):
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (9, '9', 'Home Again', 'Otto', '9')")
        for n, (album, title) in enumerate([(9, "Intro"), (9, "Home"), *((2, f"Going Home {n}") for n in range(60)), (3, "Home")]):
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id, track_no)"
                " VALUES (?, 'home', 0, 0, ?, 'Otto', (SELECT title FROM albums WHERE id = ?), ?, ?)",
                (f"home/{n}.flac", title, album, album, n),
            )
        c.commit()
        self.addCleanup(database.rebuild_search_index)
        self.addCleanup(c.execute, "DELETE FROM albums WHERE id > 7")
        self.addCleanup(c.execute, "DELETE FROM tracks WHERE folder = 'home'")
        database.rebuild_search_index()
        self.assertEqual(self.titles("home")[:2], ["Home", "Home"])
        self.assertEqual(len(self.titles("home")), 50)
        self.assertEqual(database._fts_query("home ho home"), database._fts_query("home"))  # a word said twice is looked for once
        long = " ".join(f"word{n}" for n in range(8000))
        self.assertEqual(database._fts_query(long).count(" AND "), 7)
        self.assertEqual(self.titles(long), [])

    def test_other_words_rank_as_before(self):
        self.assertEqual(self.titles("dancing mira"), ["Dancing with Mira"])
        self.assertEqual(self.titles("mir")[0][:4], "Mira")  # not a whole name yet: titles first
        self.assertEqual(self.titles(""), [])


class SharedCasesTest(unittest.TestCase):
    def test_the_cases_that_every_client_follows(self):
        said = json.loads((Path(__file__).parent.parent / "shared/cases/search.json").read_text(encoding="utf-8"))
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        c = database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        for a in said["albums"]:
            c.execute(
                "INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, ?, ?)", (a["id"], str(a["id"]), a["title"], a["artist"], str(a["id"]))
            )
            for number, disc, no, title, *artist in a["tracks"]:
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_artist, album_id, album_disc, track_no)"
                    " VALUES (?, ?, '', 0, 0, ?, ?, ?, ?, ?, ?, ?)",
                    (number, f"{number}.flac", title, artist[0] if artist else a["artist"], a["title"], a["artist"], a["id"], disc, no),
                )
        c.commit()
        database.rebuild_search_index()
        for case in said["cases"]:
            ids, free = [t["id"] for t in database.search_tracks(case["search"])], case.get("any_order", 0)
            self.assertEqual(sorted(ids[:free]) + ids[free:], sorted(case["ids"][:free]) + case["ids"][free:], case["name"])


if __name__ == "__main__":
    unittest.main()
