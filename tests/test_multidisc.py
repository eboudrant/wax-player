"""Albums split over disc folders or disc titles are scanned as one album; the owner's data follows the merge."""

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from server import config, database, scanner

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


if __name__ == "__main__":
    unittest.main()
