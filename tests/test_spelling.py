"""Accented names spelled two ways (macOS and a NAS): the owner's data follows the library's spelling after a scan."""

import json
import shutil
import subprocess
import tempfile
import unicodedata
import unittest
from pathlib import Path

from server import albumsets, backup, config, database, renderers, scanner, spelling

FFMPEG = shutil.which("ffmpeg")


def nfc(s):
    return unicodedata.normalize("NFC", s)


def nfd(s):
    return unicodedata.normalize("NFD", s)


class RespelledTest(unittest.TestCase):
    def test_only_a_lost_name_with_one_match_is_respelled(self):
        a, b = nfd("Café"), nfc("Café")
        self.assertNotEqual(a, b)
        self.assertEqual(spelling.respelled({a}, {b, "Plain"}), {a: b})
        self.assertEqual(spelling.respelled({b}, {a}), {b: a})  # the other way too
        self.assertEqual(spelling.respelled({a}, {a, b}), {})  # it is in the library: nothing to do
        self.assertEqual(spelling.respelled({"Gone", nfd("Parti é")}, {b}), {})  # not in the library at all
        both = {nfc("é") + nfd("é"), nfd("é") + nfc("é")}  # two files that differ only by their spelling
        self.assertEqual(spelling.respelled({nfd("éé")}, both), {})

    def test_characters_windows_does_not_allow(self):
        mac, nas = nfd("Beyoncé - CARTER /01 What?.flac"), nfc("Beyoncé - CARTER\uf028/01 What\uf025.flac")
        self.assertEqual(spelling.respelled({mac}, {nas, "Plain"}), {mac: nas})
        self.assertEqual(spelling.respelled({nas}, {mac, "Plain"}), {nas: mac})
        self.assertEqual(spelling.respelled({"Who?/1.flac"}, {"Who\uf025/1.flac"}), {"Who?/1.flac": "Who\uf025/1.flac"})  # all ASCII on the Mac
        shown = '"*:<>?\\| .'
        self.assertEqual(spelling.same("".join(chr(0xF020 + i) for i in range(10))), shown)


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class FollowTest(unittest.TestCase):
    """A library scanned with the names as a NAS has them (NFC), and the owner's data as macOS wrote it (NFD)."""

    FOLDER = "Zoë/Déjà vu"

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        saved = (config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE)

        def restore():
            config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE = saved

        self.addCleanup(restore)
        config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE = self.root / "music", self.root / "art", False
        renderers.SETTINGS_FILE = self.root / "settings.json"
        config.ART_DIR.mkdir()
        self.track(nfc(f"{self.FOLDER}/01 Été.flac"), "Été", "Déjà vu")
        self.track("Plain/01 One.flac", "One", "Plain")
        database.connect(self.root / "library.db", self.root / "user.db")
        scanner.scan()
        self.path = nfc(f"{self.FOLDER}/01 Été.flac")
        self.key = next(r["key"] for r in database.query("SELECT key FROM albums") if not r["key"].isascii())
        self.assertIn(self.path, {r["path"] for r in database.query("SELECT path FROM tracks")})

    def track(self, rel, title, album):
        p = config.MUSIC_DIR / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(
            [FFMPEG, "-v", "error", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono", "-t", "0.2", "-metadata", f"title={title}",
             "-metadata", "artist=Artist", "-metadata", f"album={album}", str(p)],
            check=True,
        )  # fmt: skip

    def run_sql(self, sql, *args):
        with database.lock():
            database.conn().execute(sql, args)
            database.conn().commit()

    def column(self, table, column):
        return [r[column] for r in database.query(f"SELECT {column} FROM u.{table} ORDER BY rowid")]

    def mac_data(self, path, key):
        self.run_sql("INSERT INTO u.likes (kind, key, created) VALUES ('track', ?, 1)", path)
        self.run_sql("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 1)", key)
        self.run_sql("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'calm', 1)", key)
        self.run_sql("INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, ?, 't', 'a', 'b', 9, 1)", path, key)
        self.run_sql("INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at) VALUES (?, ?, 't', 'a', 'b', 1, 2)", path, key)
        self.run_sql("INSERT INTO u.album_covers VALUES (?, 'abc', 'apple', '', 1, 0)", key)
        self.run_sql("INSERT INTO u.album_info VALUES (?, 'found', '{}', 1, '')", key)
        self.run_sql("INSERT INTO u.album_loudness VALUES (?, -12, 'r128', 1, 1)", key)
        self.run_sql("INSERT INTO u.album_discogs VALUES (?, 'master', 5, 1)", key)
        self.run_sql("INSERT INTO u.playlist_tracks VALUES (?, 1, 0, ?, 't', 'a', 'b', 9, 1, '', NULL)", key, path)
        self.run_sql("INSERT INTO u.album_set_tracks VALUES (?, ?, 1)", key, path)

    def test_everything_follows_on_a_scan_that_found_nothing_new(self):
        self.mac_data(nfd(self.path), nfd(self.key))
        scanner.scan()  # no file changed: a backup restored on a library that was already scanned
        self.assertEqual(self.column("likes", "key"), [self.path, self.key])
        for table in ("plays", "listens"):
            self.assertEqual((self.column(table, "track_path"), self.column(table, "album_key")), ([self.path], [self.key]), table)
        self.assertEqual([r["track_path"] for r in database.query("SELECT track_path FROM u.playlist_tracks")], [self.path])
        self.assertEqual([r["track_path"] for r in database.query("SELECT track_path FROM u.album_set_tracks")], [self.path])
        for table in ("album_tags", "album_covers", "album_info", "album_loudness", "album_discogs"):
            self.assertEqual(self.column(table, "album_key"), [self.key], table)

    def test_no_other_data_is_touched(self):
        plain = next(r["key"] for r in database.query("SELECT key FROM albums") if r["key"].isascii())
        self.mac_data("Plain/01 One.flac", plain)
        self.mac_data(nfd("Gone/Été.flac"), nfd("Gone\x1fété"))  # an album that is no longer there keeps its data
        before = {t: database.query(f"SELECT * FROM u.{t}") for t in ("likes", "plays", "listens", "album_tags", "album_covers")}
        lines = database.query("SELECT playlist, track_path FROM u.playlist_tracks ORDER BY 1")
        scanner.scan()
        self.assertEqual(database.query("SELECT playlist, track_path FROM u.playlist_tracks ORDER BY 1"), lines)
        self.assertEqual(before, {t: database.query(f"SELECT * FROM u.{t}") for t in before})

    def test_what_the_library_spelling_has_already_wins(self):
        self.run_sql("INSERT INTO u.album_covers VALUES (?, 'old', 'apple', '', 1, 0)", nfd(self.key))
        self.run_sql("INSERT INTO u.album_covers VALUES (?, 'new', 'apple', '', 2, 0)", self.key)
        scanner.scan()
        rows = {r["album_key"]: r["digest"] for r in database.query("SELECT * FROM u.album_covers")}
        self.assertEqual(rows, {self.key: "new", nfd(self.key): "old"})

    def test_a_set_made_by_the_owner_gets_its_discs_again(self):
        plain = next(r["key"] for r in database.query("SELECT key FROM albums") if r["key"].isascii())
        self.run_sql("INSERT INTO u.album_sets (id, title, artist, cover, created) VALUES ('s1', 'Both', 'Artist', ?, 1)", nfd(self.key))
        for i, k in enumerate((plain, nfd(self.key)), 1):
            self.run_sql("INSERT INTO u.album_set_discs (set_id, disc_key, position) VALUES ('s1', ?, ?)", k, i)
        scanner.scan()
        self.assertEqual([r["key"] for r in database.query("SELECT key FROM albums")], [albumsets.set_key("s1")])
        self.assertEqual({r["disc_key"] for r in database.query("SELECT disc_key FROM set_discs")}, {plain, self.key})
        self.assertEqual(self.column("album_sets", "cover"), [self.key])

    def test_sets_of_a_restored_backup_are_laid_though_no_file_changed(self):
        saved = (config.DATA_DIR, config.BACKUP_DIR)
        self.addCleanup(lambda: (setattr(config, "DATA_DIR", saved[0]), setattr(config, "BACKUP_DIR", saved[1])))
        config.DATA_DIR, config.BACKUP_DIR = self.root, self.root / "backups"
        self.run_sql("INSERT INTO u.album_sets (id, title, artist, created) VALUES ('s1', 'Both', 'Artist', 1)")
        for i, r in enumerate(database.query("SELECT key FROM albums"), 1):
            self.run_sql("INSERT INTO u.album_set_discs (set_id, disc_key, position) VALUES ('s1', ?, ?)", r["key"], i)
        zipped = backup.make_zip(config.BACKUP_DIR)
        self.run_sql("DELETE FROM u.album_sets")
        self.run_sql("DELETE FROM u.album_set_discs")
        scanner.scan()
        self.assertEqual(database.counts()["albums"], 2)
        backup.restore(zipped, exit_after=None)
        database.conn().close()
        database._conn = None
        self.assertTrue(backup.apply_pending())
        database.connect(self.root / "library.db", self.root / "user.db")
        scanner.scan()
        self.assertEqual([r["title"] for r in database.query("SELECT title FROM albums")], ["Both"])

    def test_a_box_found_online_keeps_its_discs(self):
        folder, parent = nfd(self.FOLDER), nfd("Zoë")
        self.run_sql(
            "INSERT INTO u.box_sets (parent, signature, status, title, artist, discs, fetched_at) VALUES (?, ?, 'found', 'The Box', 'Artist', ?, 1)",
            parent, json.dumps([[folder, 0, 1]]), json.dumps({f"{folder}\x1f0": 1, f"{folder}\x1f1": 1}),
        )  # fmt: skip
        scanner.scan()
        row = database.query("SELECT * FROM u.box_sets")[0]
        self.assertEqual(row["parent"], nfc("Zoë"))
        self.assertEqual(json.loads(row["signature"]), [[nfc(self.FOLDER), 0, 1]])
        self.assertEqual(set(json.loads(row["discs"])), {nfc(f"{self.FOLDER}\x1f0"), nfc(f"{self.FOLDER}\x1f1")})
        self.assertIn("The Box", {r["title"] for r in database.query("SELECT title FROM albums")})  # grouped again in the same scan

    def test_a_saved_queue_finds_its_tracks(self):
        ids = database.track_ids_by_path([nfd(self.path), "Plain/01 One.flac", nfd("Gone/é.flac")])
        self.assertEqual(set(ids), {nfd(self.path), "Plain/01 One.flac"})
        self.assertEqual(database.get_track(ids[nfd(self.path)])["path"], self.path)


if __name__ == "__main__":
    unittest.main()
