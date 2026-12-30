"""Albums split over disc folders or disc titles are scanned as one album; the owner's data follows the merge."""

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import albumsets, config, database, scanner, tags

FFMPEG = shutil.which("ffmpeg")


def _tone(path: Path, tags: dict):
    args = [FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1"]
    for k, v in tags.items():
        args += ["-metadata", f"{k}={v}"]
    subprocess.run([*args, str(path)], check=True)


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class MultiDiscTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        music = root / "music"
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE)
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = music, root / "art", str(music), False
        config.ART_DIR.mkdir()
        database.connect(root / "library.db")
        # sibling disc folders, every disc tagged "disc 1"
        for d in (1, 2):
            f = music / f"Leonard Cohen - Live in London Disc {d}"
            f.mkdir(parents=True)
            for n in (1, 2):
                _tone(f / f"0{n}.flac", {"title": f"D{d} T{n}", "artist": "Leonard Cohen", "album": f"Live in London Disc {d}", "track": n, "disc": 1})
        # one folder, the disc in the album title
        f = music / "Beastie Boys - Anthology"
        f.mkdir()
        for d in (1, 2):
            _tone(f / f"{d}-01.flac", {"title": f"A{d}", "artist": "Beastie Boys", "album": f"Anthology [CD{d}]", "track": 1})
        # volumes stay separate releases
        for v in (4, 5):
            f = music / f"DJ Food - Jazz Brakes, Volume {v}"
            f.mkdir()
            _tone(f / "01.flac", {"title": f"V{v}", "artist": "DJ Food", "album": f"Jazz Brakes, Volume {v}", "track": 1})
        cls.music = music
        scanner.scan(music)

    @classmethod
    def tearDownClass(cls):
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = cls.saved
        cls.tmp.cleanup()

    def _albums(self):
        return {a["title"]: a for a in database.query("SELECT id, key, title, artist, track_count, folder FROM albums")}

    def test_discs_make_one_album(self):
        albums = self._albums()
        self.assertEqual(set(albums), {"Live in London", "Anthology", "Jazz Brakes, Volume 4", "Jazz Brakes, Volume 5"})
        live = database.get_album(albums["Live in London"]["id"])
        self.assertEqual([(t["disc_no"], t["title"]) for t in live["tracks"]], [(1, "D1 T1"), (1, "D1 T2"), (2, "D2 T1"), (2, "D2 T2")])
        self.assertEqual(albums["Live in London"]["folder"], "Leonard Cohen - Live in London Disc 1")  # a real folder, for the art
        anthology = database.get_album(albums["Anthology"]["id"])
        self.assertEqual([(t["disc_no"], t["title"]) for t in anthology["tracks"]], [(1, "A1"), (2, "A2")])

    def test_unchanged_library_regrouped_once_after_an_upgrade(self):
        self.assertEqual(scanner._grouping_version(), scanner.GROUPING_VERSION)
        with database.lock():
            database.conn().execute("PRAGMA main.user_version = 1")  # grouped by an earlier version
        with mock.patch.object(scanner, "rebuild_albums", wraps=scanner.rebuild_albums) as rebuild:
            scanner.scan(self.music)
            scanner.scan(self.music)
        self.assertEqual(rebuild.call_count, 1)  # no file changed: only the first scan regroups

    def test_owner_data_follows_the_merge(self):
        # as an earlier version scanned it: two albums, one per disc title
        album = self._albums()["Anthology"]
        old1, old2 = "Beastie Boys - Anthology\x1fanthology [cd1]", "Beastie Boys - Anthology\x1fanthology [cd2]"
        with database.lock():
            c = database.conn()
            c.execute("UPDATE albums SET key = ? WHERE id = ?", (old1, album["id"]))
            cur = c.execute(
                "INSERT INTO albums (key, title, artist, folder) VALUES (?, 'Anthology [CD2]', 'Beastie Boys', 'Beastie Boys - Anthology')", (old2,)
            )
            c.execute("UPDATE tracks SET album_id = ? WHERE album_id = ? AND title = 'A2'", (cur.lastrowid, album["id"]))
            c.execute("UPDATE tracks SET home_key = ''")
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'rap', 0), (?, 'rap', 0), (?, 'nyc', 0)", (old1, old2, old2))
            c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (old2,))
            c.execute("INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES ('x', ?, 'A1', '', '', 1, 0)", (old1,))
            c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'abc', 'apple', '', 0, 0)", (old1,))
            c.execute("INSERT INTO u.album_info (album_key, status, data, fetched_at) VALUES (?, 'not_found', '{}', 0)", (old2,))
            c.commit()
        scanner.rebuild_albums()
        key = self._albums()["Anthology"]["key"]
        rows = lambda sql: database.query(sql, (key,))  # noqa: E731
        self.assertEqual(sorted(r["tag"] for r in rows("SELECT tag FROM u.album_tags WHERE album_key = ?")), ["nyc", "rap"])
        self.assertEqual(len(rows("SELECT 1 FROM u.likes WHERE kind = 'album' AND key = ?")), 1)
        self.assertEqual(len(rows("SELECT 1 FROM u.plays WHERE album_key = ?")), 1)
        self.assertEqual(rows("SELECT digest FROM u.album_covers WHERE album_key = ?")[0]["digest"], "abc")  # the owner's pick
        self.assertEqual(rows("SELECT 1 FROM u.album_info WHERE album_key = ?"), [])  # a miss is looked up again
        left = database.query("SELECT COUNT(*) AS n FROM u.album_tags WHERE album_key IN (?, ?)", (old1, old2))[0]["n"]
        self.assertEqual(left, 0)


class DiscSetTitleTest(unittest.TestCase):
    def test_disc_markings_are_dropped(self):
        for title, expected in (
            ("Disc 1 - Drukqs", "Drukqs"),
            ("CD 2 - Parallel", "Parallel"),
            ("Drukqs - CD1", "Drukqs"),
            ("Cool Ruler: The Definitive Collection (2)", "Cool Ruler: The Definitive Collection"),
            ("MODE: Violator", "MODE: Violator"),
        ):
            self.assertEqual(scanner.disc_set_title(title), expected)


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class DiscFolderSetTest(unittest.TestCase):
    """CD1/, CD 2/, Disc 3/ subfolders are one album when their titles agree but for a disc marking or punctuation."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        music = root / "music"
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE)
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = music, root / "art", str(music), False
        config.ART_DIR.mkdir()
        database.connect(root / "library.db")
        sets = {
            "Mo Wax": [("CD1", "Mo' Wax: Royalties Overdue - CD1"), ("CD2", "Mo' Wax- Royalties Overdue - CD2")],  # a colon, a hyphen
            "Drukqs": [("Disc 1", "Disc 1 - Drukqs"), ("Disc 2", "Disc 2 - Drukqs")],
            "Cool Ruler": [("CD 1", "Cool Ruler (1)"), ("CD 2", "Cool Ruler (2)")],
            "Monkeytown": [("CD1", "Monkeytown"), ("CD2", "Unknown Title")],  # an untagged disc joins its set
            "Mode Box": [("CD1 Speak & Spell", "MODE: Speak & Spell"), ("CD2 A Broken Frame", "MODE: A Broken Frame")],
            "Bo - Tides (Live)": [("CD1", ""), ("CD2", "")],  # no tags at all: named after the folder, as without disc subfolders
            "Dunes": [("CD1", "Disc 1")],
            "Kites": [("CD1", "Kites, Kites"), ("CD2", "")],
            "Parallel": [("CD 1 - Parallel", "CD 1 - Parallel"), ("CD 2 - 871", "CD 2 - 871")],
        }
        for folder, discs in sets.items():
            for d, (sub, album) in enumerate(discs, 1):
                f = music / folder / sub
                f.mkdir(parents=True)
                for n in (1, 2):
                    _tone(f / f"0{n}.flac", {"title": f"{folder} {d}-{n}", "artist": "A", "album": album, "track": n})
        scanner.scan(music)

    @classmethod
    def tearDownClass(cls):
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = cls.saved
        cls.tmp.cleanup()

    def titles(self, folder):
        return sorted((a["title"], a["track_count"]) for a in database.query("SELECT title, track_count FROM albums WHERE folder = ?", (folder,)))

    def test_one_album_when_the_titles_agree(self):
        self.assertEqual(self.titles("Mo Wax"), [("Mo' Wax: Royalties Overdue", 4)], "the first disc's title")
        self.assertEqual(self.titles("Drukqs"), [("Drukqs", 4)])
        self.assertEqual(self.titles("Cool Ruler"), [("Cool Ruler", 4)])
        self.assertEqual(self.titles("Monkeytown"), [("Monkeytown", 4)])

    def test_discs_without_a_title_are_the_album_of_their_folder(self):
        self.assertEqual(self.titles("Bo - Tides (Live)"), [("Tides (Live)", 4)])
        self.assertEqual(self.titles("Dunes"), [("Dunes", 2)])
        self.assertEqual(self.titles("Kites"), [("Kites, Kites", 4)], "it joins the disc that has one")

    def test_a_folder_whose_name_is_only_the_artist(self):
        rows = [{"folder": f"{name}/CD1", "album": "CD1"} for name in ("Lu - ", "Lu -", "Bo - Tides", "CD1")]
        self.assertEqual(scanner._disc_folder_titles(rows), {"Lu - ": "Lu -", "Lu -": "Lu -", "Bo - Tides": "Tides", "CD1": "CD1"})
        self.assertEqual([tags.of_folder(n) for n in ("Lu - ", "Bo - Tides", "Tides")], ["Lu -", "Tides", "Tides"], "an album has a title")

    def test_a_set_made_by_hand_of_discs_without_a_title_stays_as_it_is(self):
        """By an earlier version, that showed them as two albums. As one disc under it, the names given to the discs would be lost."""
        folder = "Bo - Tides (Live)"
        with mock.patch.object(scanner, "_disc_folder_titles", return_value={}):
            scanner.rebuild_albums()
            discs = [r["id"] for r in database.query("SELECT id FROM albums WHERE folder = ? ORDER BY title", (folder,))]
            self.assertEqual(len(discs), 2)
            names = ["First night", "Second night"]
            made = albumsets.save({"title": "Tides, live", "artist": "Bo", "discs": [{"id": i, "name": n} for i, n in zip(discs, names, strict=True)]})
        for _ in range(2):
            scanner.rebuild_albums()
            self.assertEqual([r["name"] for r in database.query("SELECT name FROM u.album_set_discs ORDER BY position")], names)
            self.assertEqual([(a["title"], a["track_count"]) for a in database.query("SELECT * FROM albums WHERE id = ?", (made,))], [("Tides, live", 4)])
        sid = database.query("SELECT id FROM u.album_sets")[0]["id"]
        albumsets.ungroup(sid)
        self.assertEqual(self.titles(folder), [("CD1", 2), ("CD2", 2)], "taken apart, as the owner said")
        albumsets.restore(sid)
        self.assertEqual([r["name"] for r in database.query("SELECT name FROM u.album_set_discs ORDER BY position")], names, "and back")
        with database.lock():  # as it was for the other tests
            database.conn().execute("DELETE FROM u.album_sets")
            database.conn().execute("DELETE FROM u.album_set_discs")
            database.conn().commit()
        scanner.rebuild_albums()
        self.assertEqual(self.titles(folder), [("Tides (Live)", 4)])

    def test_discs_with_titles_of_their_own_stay_apart(self):
        self.assertEqual(self.titles("Mode Box"), [("MODE: A Broken Frame", 2), ("MODE: Speak & Spell", 2)])
        self.assertEqual(len(self.titles("Parallel")), 2)

    def test_the_discs_keep_their_order(self):
        rows = database.query(
            "SELECT t.title, t.album_disc FROM tracks t JOIN albums a ON a.id = t.album_id WHERE a.folder = 'Drukqs' ORDER BY t.album_disc, t.track_no"
        )
        self.assertEqual([(r["title"], r["album_disc"]) for r in rows], [("Drukqs 1-1", 1), ("Drukqs 1-2", 1), ("Drukqs 2-1", 2), ("Drukqs 2-2", 2)])


if __name__ == "__main__":
    unittest.main()
