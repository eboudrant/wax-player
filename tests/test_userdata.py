"""The owner's data: tags, likes, play counting rule, statistics, and survival across a rebuilt library."""

import http.server
import json
import shutil
import subprocess
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from server import config, database, libstats, scanner, userdata
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


class PlayRuleTest(unittest.TestCase):
    def test_lastfm_rule(self):
        self.assertFalse(userdata.counts_as_play(10, 20))  # under 30 s: never
        self.assertFalse(userdata.counts_as_play(59, 120))
        self.assertTrue(userdata.counts_as_play(60, 120))  # half of a 2 min track
        self.assertFalse(userdata.counts_as_play(239, 1200))
        self.assertTrue(userdata.counts_as_play(240, 1200))  # 4 min of a 20 min track
        self.assertTrue(userdata.counts_as_play(240, 0))  # unknown length: 4 min


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class UserDataTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.root = Path(cls.tmp.name)
        music = cls.root / "music"
        cls.saved = (config.MUSIC_DIR, config.ART_DIR)
        config.MUSIC_DIR, config.ART_DIR = music, cls.root / "art"
        config.ART_DIR.mkdir()
        for album, artist in (("First Album", "Alpha"), ("Second Album", "Beta")):
            d = music / f"{artist} - {album}"
            d.mkdir(parents=True)
            for n in (1, 2):
                subprocess.run(
                    [FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=40", "-metadata", f"title={album} song {n}",
                     "-metadata", f"artist={artist}", "-metadata", f"album={album}", "-metadata", f"track={n}", str(d / f"0{n}.flac")],
                    check=True,
                )  # fmt: skip
        database.connect(cls.root / "library.db", cls.root / "user.db")
        scanner.scan(music)
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        config.MUSIC_DIR, config.ART_DIR = cls.saved
        cls.tmp.cleanup()

    def api(self, path, body=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json"} if data else {})
        with urllib.request.urlopen(req) as r:
            return json.loads(r.read())

    def album(self, title):
        return next(a for a in self.api("/api/albums") if a["title"] == title)

    def test_1_tags(self):
        first = self.album("First Album")
        res = self.api(f"/api/albums/{first['id']}/tags", {"tags": ["late night", "  Late   Night ", "own on vinyl", ""]})
        self.assertEqual(res["tags"], ["late night", "own on vinyl"])  # trimmed, duplicates (any case) and blanks dropped
        self.api(f"/api/albums/{self.album('Second Album')['id']}/tags", {"tags": ["late night"]})
        self.assertEqual(self.api("/api/tags"), [{"tag": "late night", "count": 2}, {"tag": "own on vinyl", "count": 1}])
        self.assertEqual(self.album("First Album")["tags"], ["late night", "own on vinyl"])
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.api("/api/albums/999999/tags", {"tags": ["x"]})
        self.assertEqual(ctx.exception.code, 404)

    def test_2_likes(self):
        first = self.album("First Album")
        track = self.api(f"/api/albums/{first['id']}")["tracks"][1]
        self.api("/api/like", {"kind": "album", "id": first["id"], "liked": True})
        self.api("/api/like", {"kind": "track", "id": track["id"], "liked": True})
        self.assertTrue(self.album("First Album")["liked"])
        self.assertTrue(self.api(f"/api/albums/{first['id']}")["tracks"][1]["liked"])
        self.assertEqual([t["title"] for t in self.api("/api/liked/tracks")], ["First Album song 2"])
        self.api("/api/like", {"kind": "track", "id": track["id"], "liked": False})
        self.assertEqual(self.api("/api/liked/tracks"), [])
        self.api("/api/like", {"kind": "track", "id": track["id"], "liked": True})  # liked again for the survival test
        said = self.api("/api/player")["likes"]  # for the other screens: the last word on each, in order
        self.assertEqual([(s["kind"], s["id"], s["liked"]) for s in said], [("album", first["id"], True), ("track", track["id"], True)])
        self.assertLess(said[0]["n"], said[1]["n"])
        found = {t["title"]: t["liked"] for t in self.api("/api/search?q=first%20song")["tracks"]}
        self.assertEqual(found, {"First Album song 1": 0, "First Album song 2": 1})  # search shows the heart too

    def test_3_plays_and_stats(self):
        first = self.api(f"/api/albums/{self.album('First Album')['id']}")
        second = self.api(f"/api/albums/{self.album('Second Album')['id']}")
        for t in (first["tracks"][0], first["tracks"][0], first["tracks"][1], second["tracks"][0]):
            userdata.record_play(t["id"], "Evo")
        s = self.api("/api/stats")
        self.assertEqual((s["totals"]["plays"], s["totals"]["tracks"], s["totals"]["albums"], s["totals"]["artists"]), (4, 3, 2, 2))
        self.assertAlmostEqual(s["totals"]["seconds"], 160, delta=1)
        self.assertEqual([(a["album"], a["plays"]) for a in s["top_albums"]], [("First Album", 3), ("Second Album", 1)])
        self.assertEqual((s["top_tracks"][0]["title"], s["top_tracks"][0]["plays"]), ("First Album song 1", 2))
        self.assertEqual(s["top_artists"][0], {"artist": "Alpha", "plays": 3, "tracks": 2})
        self.assertEqual(len(s["recent"]), 4)
        self.assertEqual(self.album("First Album")["plays"], 3)
        self.assertEqual([t["plays"] for t in self.api(f"/api/albums/{first['id']}")["tracks"]], [2, 1])
        self.assertEqual(self.api("/api/stats?days=7")["totals"]["plays"], 4)

    def test_5_library_stats(self):
        s = self.api("/api/stats/library")
        self.assertEqual({k: s["totals"][k] for k in ("albums", "tracks", "artists", "folders")}, {"albums": 2, "tracks": 4, "artists": 2, "folders": 1})
        self.assertAlmostEqual(s["totals"]["duration"], 160, delta=2)
        self.assertGreater(s["totals"]["size"], 0)
        self.assertEqual([(f["label"], f["tracks"]) for f in s["formats"]], [("FLAC", 4)])
        self.assertEqual(s["quality"], [{"label": "CD quality", "count": 4}])
        self.assertEqual(s["resolutions"], [{"label": "16 bit / 44.1 kHz", "count": 4}])
        self.assertEqual(s["decades"], [{"label": "Unknown", "count": 2}])  # no date tags
        self.assertEqual(sorted(a["label"] for a in s["artists"]), ["Alpha", "Beta"])
        self.assertEqual(s["yours"]["liked_albums"], 1)
        self.assertEqual(s["yours"]["liked_tracks"], 1)
        self.assertEqual(s["yours"]["tagged_albums"], 2)
        self.assertEqual(s["yours"]["never_played"], 0)
        self.assertEqual(s["folders"][0]["tracks"], 4)
        self.assertIn(s["longest_album"]["title"], ("First Album", "Second Album"))

    def test_6_quality_and_genres(self):
        self.assertEqual(libstats.quality_of("MP3", 44100, 0), "Lossy")
        self.assertEqual(libstats.quality_of("FLAC", 44100, 16), "CD quality")
        self.assertEqual(libstats.quality_of("FLAC", 48000, 24), "Hi-res")
        self.assertEqual(libstats.quality_of("WAV", 96000, 16), "Hi-res")
        self.assertEqual(libstats.quality_of("FLAC", 0, 0), "Unknown")
        database.conn().execute("UPDATE albums SET genre = 'electronic, Ambient' WHERE title = 'First Album'")
        database.conn().execute("UPDATE albums SET genre = 'Electronic' WHERE title = 'Second Album'")
        genres = {g["label"]: g["count"] for g in libstats.library_stats()["genres"]}
        self.assertEqual(genres, {"Electronic": 2, "Ambient": 1})  # split on commas, one genre whatever the case

    def test_7_track_list(self):
        r = self.api("/api/tracks?sort=title")
        self.assertEqual(r["total"], 4)
        self.assertEqual([t["title"] for t in r["tracks"]], ["First Album song 1", "First Album song 2", "Second Album song 1", "Second Album song 2"])
        self.assertEqual([t["title"] for t in self.api("/api/tracks?sort=title&desc=1&limit=2")["tracks"]], ["Second Album song 2", "Second Album song 1"])
        page = self.api("/api/tracks?sort=title&offset=3&limit=2")
        self.assertEqual((page["total"], [t["title"] for t in page["tracks"]]), (4, ["Second Album song 2"]))
        plays = self.api("/api/tracks?sort=plays&desc=1")["tracks"]
        self.assertEqual([(t["title"], t["plays"]) for t in plays[:2]], [("First Album song 1", 2), ("First Album song 2", 1)])  # ties: album order
        self.assertIsNone(plays[-1]["last_played"])
        self.assertEqual(plays[-1]["title"], "Second Album song 2")
        found = self.api("/api/tracks?q=second%20song%202")
        self.assertEqual((found["total"], found["tracks"][0]["album"]), (1, "Second Album"))
        self.assertEqual(self.api("/api/tracks?sort=nonsense")["total"], 4)  # unknown sort: artist order
        database.conn().execute("UPDATE tracks SET mtime = 1000 + id")  # added in the order of their ids
        newest = [t["id"] for t in self.api("/api/tracks")["tracks"]]
        self.assertEqual(newest, sorted(newest, reverse=True))  # no sort asked for: the newest first
        self.assertEqual([t["id"] for t in self.api("/api/tracks?sort=added")["tracks"]], sorted(newest))  # a sort is ascending unless desc=1

    def test_4_survives_a_rebuilt_library(self):
        """library.db is a cache: deleting it and rescanning must keep tags, likes and plays."""
        for f in self.root.glob("library.db*"):
            f.unlink()
        database.connect(self.root / "library.db", self.root / "user.db")
        scanner.scan(config.MUSIC_DIR)
        first = self.album("First Album")
        self.assertEqual((first["tags"], first["liked"], first["plays"]), (["late night", "own on vinyl"], True, 3))
        self.assertEqual([t["title"] for t in self.api("/api/liked/tracks")], ["First Album song 2"])
        self.assertEqual(self.api("/api/stats")["totals"]["plays"], 4)


class KeptTest(unittest.TestCase):
    """What is said of likes, tags, plays and old names, without music."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'k', 'Album', 'Artist', 'A')")
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, album_id, duration) VALUES (1, 'A/1.flac', 'A', 0, 0, 'One', 1, 200)")
        c.commit()

    def count(self, table):
        return database.query(f"SELECT COUNT(*) AS n FROM u.{table} /* every profile */")[0]["n"]

    def test_a_like_of_what_is_not_there_or_of_no_such_kind_is_refused(self):
        with self.assertRaises(KeyError):
            userdata.set_like("track", 9, True)
        with self.assertRaisesRegex(ValueError, "album, track or episode"):
            userdata.set_like("artist", 1, True)
        self.assertEqual(self.count("likes"), 0)

    def test_a_play_of_a_track_that_left_is_not_counted(self):
        userdata.record_play(9)
        self.assertEqual(self.count("plays"), 0)
        userdata.record_play(1, "den")
        self.assertEqual(self.count("plays"), 1)

    def test_a_tag_said_late_does_not_undo_what_was_said_after_it(self):
        with database.lock():
            c = database.conn()
            self.assertTrue(userdata.tag_at(c, "main", "k", "Jazz", True, 100.0))
            self.assertTrue(userdata.tag_at(c, "main", "k", "Jazz", False, 200.0))
            self.assertFalse(userdata.tag_at(c, "main", "k", "Jazz", True, 150.0))
            c.commit()
        self.assertEqual(database.query("SELECT tag FROM u.album_tags"), [])

    def test_a_name_moved_to_itself_is_not_an_old_one(self):
        with database.lock():
            c = database.conn()
            userdata._new_names(c, "track", [("a", "a"), ("b", "c")])
            c.commit()
        self.assertEqual([(r["old"], r["new"]) for r in database.query("SELECT old, new FROM u.old_names")], [("b", "c")])


if __name__ == "__main__":
    unittest.main()
