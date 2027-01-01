"""Box sets: folders of albums recognised as one release (MusicBrainz is replaced by fake releases)."""

import contextlib
import io
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import boxsets, config, database, scanner

FFMPEG = shutil.which("ffmpeg")


def _release(discs: list[list[str]], title="Singles 90/98", mbid="box-1") -> dict:
    return {"id": mbid, "title": title, "artist-credit": [{"name": "Massive Attack"}],
            "media": [{"position": i, "track-count": len(t), "tracks": [{"title": x} for x in t]} for i, t in enumerate(discs, 1)]}  # fmt: skip


class MatchTest(unittest.TestCase):
    ours = [("Box/Angel", 1, ["Angel", "Angel (remix)"]), ("Box/Teardrop", 1, ["Teardrop", "Teardrop (remix)", "Euro Zero"])]

    def test_discs_go_to_the_cd_with_their_tracks(self):
        rel = _release([["Teardrop", "Teardrop (Remix)", "Euro Zero Zero"], ["Angel", "Angel - Remix"]])
        self.assertEqual(boxsets.match(self.ours, rel), {"Box/Angel\x1f1": 2, "Box/Teardrop\x1f1": 1})

    def test_other_releases_refused(self):
        self.assertIsNone(boxsets.match(self.ours, _release([["Angel", "Angel (remix)"]])))  # fewer CDs
        self.assertIsNone(boxsets.match(self.ours, _release([["One", "Two"], ["Three", "Four", "Five"]])))  # same counts, other songs
        self.assertIsNone(boxsets.match(self.ours, _release([["Angel", "Angel (remix)", "x"], ["Teardrop", "y"]])))  # other counts

    def test_box_name_from_the_folder(self):
        self.assertEqual(boxsets._box_name("Cd collection/Massive Attack – Singles 90-98", "Massive Attack"), "Singles 90-98")
        self.assertEqual(boxsets._box_name("The Clash - The Singles", "The Clash"), "The Singles")
        self.assertEqual(boxsets._box_name("X/(2013) Sound System [24Bit-96kHz]", "The Clash"), "Sound System [24Bit-96kHz]")


class UpgradeTest(unittest.TestCase):
    def test_existing_library_gets_the_disc_column(self):
        with tempfile.TemporaryDirectory() as tmp:
            old = Path(tmp) / "library.db"
            import sqlite3

            c = sqlite3.connect(old)
            c.execute("CREATE TABLE tracks (id INTEGER PRIMARY KEY, path TEXT NOT NULL UNIQUE, folder TEXT NOT NULL, mtime REAL NOT NULL,"
                      " size INTEGER NOT NULL, disc_no INTEGER NOT NULL DEFAULT 0, album_id INTEGER)")  # fmt: skip
            c.execute("INSERT INTO tracks (path, folder, mtime, size, disc_no) VALUES ('a/1.flac', 'a', 0, 0, 2)")
            c.commit()
            c.close()
            conn = database.connect(old)
            self.assertEqual(conn.execute("SELECT disc_no, album_disc FROM tracks").fetchone()[:], (2, 0))
            self.assertEqual(scanner._grouping_version(), 0)  # the next scan regroups


def _tone(path: Path, tags: dict):
    args = [FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1"]
    for k, v in tags.items():
        args += ["-metadata", f"{k}={v}"]
    subprocess.run([*args, str(path)], check=True)


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class BoxSetScanTest(unittest.TestCase):
    """A box of singles, a discography of the same artist (not a box), and same-title discs side by side."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        music = root / "music"
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE)
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = music, root / "art", str(music), True
        config.ART_DIR.mkdir()
        database.connect(root / "library.db")
        cls.singles = {"Angel": ["Angel", "Angel (remix)"], "Teardrop": ["Teardrop", "Teardrop (remix)", "Euro Zero"]}
        for name, titles in cls.singles.items():
            f = music / "Massive Attack - Singles 90-98" / f"Massive Attack - {name}"
            f.mkdir(parents=True)
            for n, t in enumerate(titles, 1):
                _tone(f / f"0{n}.flac", {"title": t, "artist": "Massive Attack", "album": name, "track": n, "disc": 1})
        for name in ("Blue Lines", "Mezzanine"):
            f = music / "Massive Attack - Discography" / name
            f.mkdir(parents=True)
            _tone(f / "01.flac", {"title": f"{name} opener", "artist": "Massive Attack", "album": name, "track": 1})
        for d, sub in ((1, "1986-1990"), (2, "1991-1996")):  # same album tag, own disc numbers, plain folder names
            f = music / "Les Inrocks - 20 ans" / sub
            f.mkdir(parents=True)
            _tone(f / "01.flac", {"title": f"Song {d}", "artist": "Someone", "album_artist": "Various Artists", "album": "20 ans", "track": 1, "disc": d})
        scanner.scan(music)

    @classmethod
    def tearDownClass(cls):
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = cls.saved
        cls.tmp.cleanup()

    def _titles(self):
        return sorted(r["title"] for r in database.query("SELECT title FROM albums"))

    def _fake_lookup(self, parent, cand):
        if "Singles" not in parent:
            return None  # a discography is no single release
        rel = _release([self.singles["Teardrop"], self.singles["Angel"]])
        return {"mbid": "box-1", "title": "Singles 90/98", "artist": "Massive Attack", "discs": boxsets.match(cand["discs"], rel)}

    def test_1_same_title_discs_side_by_side(self):
        inrocks = [a for a in database.query("SELECT id, title FROM albums") if a["title"] == "20 ans"]
        self.assertEqual(len(inrocks), 1)
        tracks = database.get_album(inrocks[0]["id"])["tracks"]
        self.assertEqual([(t["disc_no"], t["title"]) for t in tracks], [(1, "Song 1"), (2, "Song 2")])

    def test_2_box_found_then_one_album(self):
        self.assertIn("Angel", self._titles())
        cands = boxsets.candidates()
        self.assertIn("Massive Attack - Singles 90-98", cands)
        self.assertIn("Massive Attack - Discography", cands)
        self.assertNotIn("Les Inrocks - 20 ans", boxsets.to_look_up(cands))  # one album already
        with mock.patch.object(boxsets, "lookup", side_effect=self._fake_lookup) as lookup:
            self.assertTrue(boxsets.run_pass())
        self.assertEqual(lookup.call_count, 2)
        scanner.rebuild_albums()
        self.assertEqual(self._titles(), ["20 ans", "Blue Lines", "Mezzanine", "Singles 90/98"])
        box = database.query("SELECT id, artist, track_count, folder FROM albums WHERE title = 'Singles 90/98'")[0]
        self.assertEqual((box["artist"], box["track_count"]), ("Massive Attack", 5))
        tracks = database.get_album(box["id"])["tracks"]
        # the box's order (Teardrop is CD 1), each disc keeps its own title; the tags' disc numbers are kept
        self.assertEqual([(t["disc_no"], t["disc_title"]) for t in tracks if t["track_no"] == 1], [(1, "Teardrop"), (2, "Angel")])
        self.assertEqual({r["disc_no"] for r in database.query("SELECT disc_no FROM tracks WHERE album IN ('Angel', 'Teardrop')")}, {1})

    def test_3_stable_after_grouping(self):
        with mock.patch.object(boxsets, "lookup") as lookup:
            self.assertFalse(boxsets.run_pass())  # nothing to look up again, the box is kept
        lookup.assert_not_called()
        keys = {r["key"] for r in database.query("SELECT key FROM albums")}
        scanner.rebuild_albums()
        self.assertEqual(keys, {r["key"] for r in database.query("SELECT key FROM albums")})

    def test_4_retry_at_resync(self):
        boxsets.request_retry()
        with mock.patch.object(boxsets, "lookup", return_value=None) as lookup:
            boxsets.run_pass()
        self.assertEqual([c.args[0] for c in lookup.call_args_list], ["Massive Attack - Discography"])  # only what was not found
        found = database.query("SELECT discs FROM u.box_sets WHERE status = 'found'")
        self.assertEqual(len(json.loads(found[0]["discs"])), 2)

    def _key(self, title):
        return database.query("SELECT key FROM albums WHERE title = ?", (title,))[0]["key"]

    def test_5_box_kept_when_musicbrainz_fails(self):
        # the folder changed (a retagged track) and MusicBrainz is down: the box stays a box until it answers
        with database.lock():
            database.conn().execute("UPDATE u.box_sets SET signature = 'changed' WHERE parent = 'Massive Attack - Singles 90-98'")
            database.conn().commit()
        with mock.patch.object(boxsets, "lookup", side_effect=OSError("MusicBrainz down")):
            boxsets.run_pass()
        row = database.query("SELECT status, signature FROM u.box_sets WHERE parent = 'Massive Attack - Singles 90-98'")[0]
        self.assertEqual((row["status"], row["signature"]), ("found", "changed"))  # looked up again at the next pass
        scanner.rebuild_albums()
        self.assertIn("Singles 90/98", self._titles())

    def test_6_split_box_shares_the_owner_data(self):
        box = self._key("Singles 90/98")
        angel = database.query("SELECT path FROM tracks WHERE album = 'Angel' ORDER BY track_no")[0]["path"]
        with database.lock():
            c = database.conn()
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'trip hop', 0)", (box,))
            c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (box,))
            c.execute(
                "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at)"
                " VALUES (?, ?, 'Angel', 'Massive Attack', 'Singles 90/98', 60, 0)",
                (angel, box),
            )
            c.execute("DELETE FROM u.box_sets WHERE parent = 'Massive Attack - Singles 90-98'")  # no longer a box
            c.commit()
        before = scanner.grouping_count()
        scanner.rebuild_albums()
        self.assertEqual(scanner.grouping_count(), before + 1)  # the browser reloads its album list
        self.assertTrue({"Angel", "Teardrop"} <= set(self._titles()))
        for title in ("Angel", "Teardrop"):  # tags and the like go to each album of the box
            key = self._key(title)
            self.assertEqual([r["tag"] for r in database.query("SELECT tag FROM u.album_tags WHERE album_key = ?", (key,))], ["trip hop"])
            self.assertEqual(len(database.query("SELECT 1 FROM u.likes WHERE kind = 'album' AND key = ?", (key,))), 1)
        self.assertEqual(database.query("SELECT album_key FROM u.plays WHERE track_path = ?", (angel,))[0]["album_key"], self._key("Angel"))
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.album_tags WHERE album_key = ?", (box,))[0]["n"], 0)

    def test_7_no_longer_a_box_the_albums_come_apart(self):
        with mock.patch.object(boxsets, "lookup", side_effect=self._fake_lookup):
            boxsets.run_pass()
        scanner.rebuild_albums()
        self.assertIn("Singles 90/98", self._titles())
        with database.lock():
            database.conn().execute("UPDATE u.box_sets SET signature = 'changed' WHERE parent = 'Massive Attack - Singles 90-98'")
            database.conn().commit()
        with mock.patch.object(boxsets, "lookup", return_value=None):
            self.assertTrue(boxsets.run_pass(), "the albums must be grouped again")
            scanner.rebuild_albums()
            self.assertTrue({"Angel", "Teardrop"} <= set(self._titles()))
            self.assertFalse(boxsets.run_pass(), "once")


class CompilationTest(unittest.TestCase):
    """A box of compilations: "Various" and "Various Artists", or no album artist tag at all, are one artist."""

    def _unit(self, artists, tagged):
        from collections import Counter

        return {"artists": Counter(artists), "tagged": tagged}

    def test_various_spellings_and_untagged_compilations(self):
        self.assertEqual(boxsets._unit_artist(self._unit({"Various": 10}, 10)), "")
        self.assertEqual(boxsets._unit_artist(self._unit({"Various Artists": 12}, 12)), "")
        self.assertEqual(boxsets._unit_artist(self._unit({"A": 2, "B": 1, "C": 1, "D": 1}, 0)), "")  # no tag, many artists
        self.assertEqual(boxsets._unit_artist(self._unit({"Massive Attack": 3, "Tricky": 1}, 0)), "Massive Attack")
        self.assertEqual(boxsets._unit_artist(self._unit({"A": 2, "B": 1, "C": 1}, 4)), "A")  # tagged: trust the tag


class LookUpTest(unittest.TestCase):
    """The folders that may be a box, and what MusicBrainz is asked about one (its answers are made up)."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        self.addCleanup(self.close)
        for p in (mock.patch.object(config, "METADATA_ONLINE", True), mock.patch.object(boxsets, "_retry", boxsets.threading.Event())):
            p.start()
            self.addCleanup(p.stop)
        self.out = io.StringIO()
        quiet = contextlib.redirect_stdout(self.out)
        quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)

    def close(self):
        database.conn().close()
        database._conn = None

    def album(self, folder, artist="Fern", titles=("One", "Two"), album_id=None):
        self.n = getattr(self, "n", 0) + 1
        with database.lock():
            for i, t in enumerate(titles, 1):
                database.conn().execute(
                    "INSERT INTO tracks (path, folder, home_key, mtime, size, title, album, artist, album_artist, disc_no, track_no, album_id)"
                    " VALUES (?, ?, ?, 0, 1, ?, ?, ?, ?, 0, ?, ?)",
                    (f"{folder}/{i:02}.flac", folder, folder, t, folder, artist, artist, i, album_id or self.n),
                )
            database.conn().commit()

    def rows(self):
        return {r["parent"]: (r["status"], r["title"]) for r in database.query("SELECT parent, status, title FROM u.box_sets")}

    def stored(self, parent, status, age_days, signature="s"):
        boxsets._store(parent, signature, status)
        with database.lock():
            database.conn().execute("UPDATE u.box_sets SET fetched_at = fetched_at - ? WHERE parent = ?", (age_days * 86400, parent))
            database.conn().commit()

    def test_which_folders_are_candidates(self):
        self.album("Box/a")
        self.album("Box/b", titles=("Three",))
        self.album("Alone/a")
        self.album("Two artists/a")
        self.album("Two artists/b", artist="Other")
        self.album("top")
        self.album("One album/a", album_id=77)
        self.album("One album/b", album_id=77)
        got = boxsets.candidates()
        self.assertEqual(sorted(got), ["Box", "One album"])
        self.assertEqual((got["Box"]["artist"], got["Box"]["merged"], got["Box"]["grouped"]), ("Fern", False, False))
        self.assertTrue(got["One album"]["merged"])
        with mock.patch.object(boxsets, "MAX_ALBUMS", 1):
            self.assertEqual(boxsets.candidates(), {})

    def test_when_a_folder_is_looked_up_again(self):
        cand = {"signature": "s", "merged": False}
        for status, age, retry, expected in (
            ("not_found", 0, False, []),
            ("not_found", 0, True, ["P"]),
            ("not_found", 31, False, ["P"]),
            ("error", 0, True, []),
            ("error", 2, False, ["P"]),
            ("found", 99, True, []),
        ):
            self.stored("P", status, age)
            self.assertEqual(boxsets.to_look_up({"P": cand}, retry), expected, (status, age, retry))
        self.assertEqual(boxsets.to_look_up({"P": {**cand, "signature": "new"}}), ["P"])
        self.assertEqual(boxsets.to_look_up({"P": {**cand, "signature": "new", "grouped": True}}), [], "the owner's set stands")
        self.assertEqual(boxsets.to_look_up({"Q": {**cand, "merged": True}}), [], "one album already")

    def test_an_offline_server_asks_nothing(self):
        self.album("Box/a")
        self.album("Box/b")
        with mock.patch.object(config, "METADATA_ONLINE", False), mock.patch.object(boxsets, "lookup") as lookup:
            self.assertFalse(boxsets.run_pass())
        lookup.assert_not_called()

    def test_a_failed_look_is_noted_and_a_folder_that_went_is_forgotten(self):
        self.album("Box/a")
        self.album("Box/b")
        boxsets._store("Gone", "s", "found", {"title": "Old"})
        with mock.patch.object(boxsets, "lookup", side_effect=OSError("down")):
            self.assertTrue(boxsets.run_pass(), "the box that went must be taken apart")
        self.assertEqual(self.rows(), {"Box": ("error", "")})
        self.assertEqual(boxsets.state(), {"running": False, "done": 1, "total": 1, "found": 0})
        self.assertIn("down", self.out.getvalue())

    def test_the_release_is_the_one_with_the_same_discs_and_the_closest_name(self):
        cand = {"artist": "Fern", "discs": [("Fern - The Boxed Years/a", 1, ["One", "Two"]), ("Fern - The Boxed Years/b", 1, ["Three"])]}

        def release(mbid, title, discs):
            media = [{"position": i, "track-count": len(t), "tracks": [{"title": x} for x in t]} for i, t in enumerate(discs, 1)]
            return {"id": mbid, "title": title, "media": media, "artist-credit": [{"name": "Fern", "joinphrase": " & "}, {"name": "Moss"}]}

        right = [["One", "Two"], ["Three"]]
        found = [
            release("short", "The Boxed Years", [["One"]]),
            release("far", "Something Else Entirely", right),
            release("near", "The Boxed Years", right),
        ]
        asked = []

        def http(url):
            asked.append(url)
            if "/release/?" in url:
                return {"releases": found}
            mbid = url.split("/release/")[1].split("?")[0]
            return next(r for r in found if r["id"] == mbid)

        with mock.patch.object(boxsets.metadata, "http_json", http):
            got = boxsets.lookup("Fern - The Boxed Years", cand)
        self.assertEqual((got["mbid"], got["title"], got["artist"]), ("near", "The Boxed Years", "Fern & Moss"))
        self.assertEqual(got["discs"], {"Fern - The Boxed Years/a\x1f1": 1, "Fern - The Boxed Years/b\x1f1": 2})
        self.assertEqual([u.split("?")[0].split("/release/")[1] for u in asked], ["", "", "near"])
        self.assertIn("artist%3A%22Fern%22+AND+mediums%3A2", asked[0])
        self.assertIn("release%3A%28", asked[1])

    def test_no_release_with_these_songs_is_not_found(self):
        cand = {"artist": "", "discs": [("Mix/a", 1, ["One", "Two"]), ("Mix/b", 1, ["Three"])]}
        other = {"id": "o", "media": [{"position": 1, "track-count": 2, "tracks": [{"title": "Zz"}, {"title": "Qq"}]},
                                      {"position": 2, "track-count": 1, "tracks": [{"title": "Xx"}]}]}  # fmt: skip
        asked = []

        def http(url):
            asked.append(url)
            return {"releases": [other]} if "/release/?" in url else other

        with mock.patch.object(boxsets.metadata, "http_json", http):
            self.assertIsNone(boxsets.lookup("Mix", cand))
        self.assertNotIn("artist", asked[0], "a compilation is asked for by its name alone")
        self.assertEqual(len(asked), 2)
        self.assertEqual(boxsets._titles_alike([], ["a"]), 0.0)
        self.assertEqual(boxsets._titles_alike(["a"], []), 0.0)

    def test_without_a_name_and_an_artist_nothing_is_asked(self):
        with mock.patch.object(boxsets.metadata, "http_json") as http:
            self.assertIsNone(boxsets.lookup("1999", {"artist": "", "discs": [("1999/a", 1, ["One"])]}))
        http.assert_not_called()


if __name__ == "__main__":
    unittest.main()
