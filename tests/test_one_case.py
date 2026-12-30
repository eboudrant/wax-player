"""Capital letters make no second artist, genre or tag, and no search depends on them (server/database.py one_case)."""

import tempfile
import unittest
from pathlib import Path

from server import database, libstats, userdata


class OneCaseTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        c = database.conn()
        for n, artist in enumerate(("Bicep", "BICEP", "Beyoncé", "Mira", "Bicep", "Кино"), 1):
            c.execute("INSERT INTO albums (id, key, title, artist, folder, genre) VALUES (?, ?, ?, ?, ?, 'House')", (n, f"k{n}", f"Album {n}", artist, f"F{n}"))
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, ?, 0, 0, ?, ?, ?, 1, 200, ?)", (n, f"F{n}/1.flac", f"F{n}", f"Song {n}", artist, f"Album {n}", n))  # fmt: skip
        c.execute("INSERT INTO tracks_fts (tracks_fts) VALUES ('rebuild')")
        c.commit()

    def test_most_played_artists(self):
        for track in (1, 1, 5, 2, 4):
            userdata.record_play(track, "Device")
        s = userdata.stats()
        self.assertEqual(s["top_artists"], [{"artist": "Bicep", "plays": 4, "tracks": 3}, {"artist": "Mira", "plays": 1, "tracks": 1}])
        self.assertEqual(s["totals"]["artists"], 2)

    def test_artists_of_the_library(self):
        self.assertEqual(libstats.library_stats()["artists"][0], {"label": "Bicep", "count": 3})

    def test_a_tag_that_is_there_already(self):
        userdata.set_album_tags(1, ["late night"])
        self.assertEqual(userdata.set_album_tags(2, ["Late Night", "New"]), ["late night", "New"])
        self.assertEqual(userdata.all_tags(), [{"tag": "late night", "count": 2}, {"tag": "New", "count": 1}])
        self.assertEqual(userdata.set_album_tags(2, ["late night", "NEW"]), ["late night", "NEW"], "its own spelling can be changed")

    def test_a_tag_that_nobody_can_see(self):
        """Of an album that is gone from the library, or of a disc inside a set: no spelling comes from there."""
        c = database.conn()
        c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES ('gone', 'LATE night', 0, 'main')")
        c.commit()
        self.assertEqual(userdata.set_album_tags(1, ["Late Night"]), ["Late Night"])

    def test_various_artists_are_no_artist(self):
        c = database.conn()
        c.execute("UPDATE albums SET artist = 'VARIOUS ARTISTS' WHERE id IN (1, 2, 5)")
        c.commit()
        self.assertNotIn("VARIOUS ARTISTS", [a["label"] for a in libstats.library_stats()["artists"]])

    def test_the_search_of_tracks(self):
        for name, ids in (("bicep", {1, 2, 5}), ("beyoncé", {3}), ("beyonce", {3}), ("кино", {6}), ("song mira", {4})):
            for text in (name, name.upper(), name.title()):
                self.assertEqual({t["id"] for t in database.search_tracks(text)}, ids, text)
                self.assertEqual({t["id"] for t in database.list_tracks(text=text)["tracks"]}, ids, text)
