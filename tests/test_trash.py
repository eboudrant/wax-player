"""Fixing duplicate copies: from the LAN, confirmed, never the copy kept, one or several at once; into a trash folder."""

import os
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import config, database, renderers, trash


class TrashTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, renderers.SETTINGS_FILE)
        self.music = (root / "music").resolve()
        self.music.mkdir()
        config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY = self.music, "/volume1/music"
        renderers.SETTINGS_FILE = root / "settings.json"
        self.c = database.connect(root / "library.db", root / "user.db")
        self.next_id = 0
        self.lan = {}

    def tearDown(self):
        for dirpath, _dirs, _ in os.walk(self.music):
            os.chmod(dirpath, 0o755)
        self.c.close()
        database._conn = None
        config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, renderers.SETTINGS_FILE = self.saved
        self.tmp.cleanup()

    def album(self, title, folder, tracks=2, codec="flac", bits=16, sub=""):
        self.next_id += 1
        aid = self.next_id
        key = f"{folder}\x1f{title.casefold()}"
        self.c.execute(
            "INSERT INTO albums (id, key, title, artist, folder, track_count, duration, format, art_hash) VALUES (?, ?, ?, 'Artist', ?, ?, 600, 'FLAC', 'h')",
            (aid, key, title, folder, tracks),
        )
        for n in range(tracks):
            path = f"{folder}/{sub}{aid}-{n:02}.{codec}"
            (self.music / path).parent.mkdir(parents=True, exist_ok=True)
            (self.music / path).write_bytes(b"x" * (100 + aid * 10 + n))
            self.c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, codec, bits, sample_rate, album_id, track_no)"
                " VALUES (?, ?, 0, ?, ?, ?, 'Artist', ?, ?, 44100, ?, ?)",
                (path, folder, 100 + aid * 10 + n, f"T{n}", title, codec, bits, aid, n + 1),
            )
        self.c.commit()
        return aid, key

    def pair(self):
        keep, keep_key = self.album("Blue", "Hi/Blue", bits=24)
        dup, dup_key = self.album("Blue", "Old/Blue", codec="mp3", bits=0)
        return keep, keep_key, dup, dup_key

    def test_two_fixes_at_once_never_remove_both_copies(self):
        """Two pages fix one group both ways at the same moment: one wins, the other finds the copy it keeps gone."""
        keep, _, dup, _ = self.pair()
        real_move = trash._move

        def slow_move(p, stamp):
            time.sleep(0.3)  # both requests have planned before any file moves, unless they take turns
            return real_move(p, stamp)

        results = []

        def fix(album_id, keep_id):
            try:
                trash.remove(album_id, keep_id, "Blue", self.lan)
                results.append("moved")
            except trash.RemoveError as e:
                results.append(e.status)

        with mock.patch.object(trash, "_move", slow_move):
            threads = [threading.Thread(target=fix, args=(dup, keep)), threading.Thread(target=fix, args=(keep, dup))]
            for t in threads:
                t.start()
            for t in threads:
                t.join()
        self.assertEqual(sorted(results, key=str), [409, "moved"])
        self.assertEqual([(self.music / f).is_dir() for f in ("Hi/Blue", "Old/Blue")].count(True), 1, "one copy is left")

    def test_a_batch_reads_the_duplicates_once(self):
        keep, _, dup, _ = self.pair()
        keep2, _ = self.album("Red", "Hi/Red", bits=24)
        dup2, _ = self.album("Red", "Old/Red", codec="mp3", bits=0)
        real_find = trash.duplicates.find
        calls = []
        with mock.patch.object(trash.duplicates, "find", side_effect=lambda: calls.append(1) or real_find()):
            plans = trash.plan_many([{"album_id": dup, "keep_id": keep}, {"album_id": dup2, "keep_id": keep2}])
        self.assertEqual((len(plans), len(calls)), (2, 1), "the whole library is read once, not once per copy")

    def test_no_switch_the_typed_title_is_the_gate(self):
        keep, _, dup, _ = self.pair()
        with self.assertRaises(trash.RemoveError):
            trash.remove(dup, keep, "", self.lan)
        self.assertTrue((self.music / "Old/Blue").is_dir(), "nothing moved")
        self.assertNotIn("allowed", trash.status())

    def test_moves_the_whole_folder_to_the_trash_and_keeps_the_owner_data(self):
        keep, keep_key, dup, dup_key = self.pair()
        (self.music / "Old/Blue/cover.jpg").write_bytes(b"img")
        (self.music / "Old/Blue/rip.log").write_text("eac")
        thumbs = self.music / "Old/Blue/@eaDir/01.mp3"  # Synology's thumbnails, one folder per file
        thumbs.mkdir(parents=True)
        (thumbs / "SYNOPHOTO_THUMB_M.jpg.dat").write_bytes(b"t")
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (dup_key,))
        self.c.execute(
            "INSERT INTO u.plays (album_key, track_path, title, artist, album, duration, played_at) VALUES (?, 'Old/Blue/x.mp3', 'T', 'A', 'Blue', 200, 1)",
            (dup_key,),
        )
        self.c.commit()
        p = trash.public(trash.plan(dup, keep))
        self.assertTrue(p["whole_folder"])
        self.assertEqual(p["extra_files"], ["Old/Blue/@eaDir/01.mp3/SYNOPHOTO_THUMB_M.jpg.dat", "Old/Blue/cover.jpg", "Old/Blue/rip.log"])
        r = trash.remove(dup, keep, "  blue ", self.lan)
        self.assertEqual(r["moved"], 5)
        self.assertFalse((self.music / "Old/Blue").exists())
        self.assertTrue((self.music / "Hi/Blue").is_dir(), "the copy kept is untouched")
        moved = [f for f in (self.music / trash.TRASH_DIR).rglob("*.mp3") if f.is_file()]
        self.assertEqual(len(moved), 2)
        self.assertTrue(r["trash"].startswith("/volume1/music/.wax-trash/"))
        self.assertEqual(database.query("SELECT key FROM u.likes WHERE kind = 'album'"), [{"key": keep_key}])
        self.assertEqual(database.query("SELECT album_key FROM u.plays"), [{"album_key": keep_key}])
        self.assertEqual(trash.status()["trash_files"], 5)

    def test_a_folder_with_other_music_keeps_it(self):
        keep, _, dup, _ = self.pair()
        (self.music / "Old/Blue/bonus.ogg").write_bytes(b"other music")
        p = trash.plan(dup, keep)
        self.assertFalse(p["whole_folder"])
        trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual(sorted(f.name for f in (self.music / "Old/Blue").iterdir()), ["bonus.ogg"])

    def test_never_the_copy_kept_never_an_album_that_is_not_a_duplicate(self):
        keep, _, dup, _ = self.pair()
        other, _ = self.album("Other", "Other")
        for album_id, keep_id in ((keep, keep), (other, keep), (dup, other)):
            with self.assertRaises(trash.RemoveError):
                trash.remove(album_id, keep_id, "Blue", self.lan)
        self.assertTrue((self.music / "Old/Blue").is_dir() and (self.music / "Other").is_dir())

    def test_the_copy_kept_must_be_there(self):
        keep, _, dup, _ = self.pair()
        (self.music / f"Hi/Blue/{keep}-00.flac").unlink()
        with self.assertRaises(trash.RemoveError) as e:
            trash.plan(dup, keep)
        self.assertEqual(e.exception.status, 409)

    def test_the_typed_title_must_match(self):
        keep, _, dup, _ = self.pair()
        with self.assertRaises(trash.RemoveError):
            trash.remove(dup, keep, "Blu", self.lan)
        self.assertTrue((self.music / "Old/Blue").is_dir())

    def test_never_through_the_tunnel(self):
        keep, _, dup, _ = self.pair()
        with self.assertRaises(trash.RemoveError) as e:
            trash.remove(dup, keep, "Blue", {"Cf-Connecting-Ip": "203.0.113.9"})
        self.assertEqual(e.exception.status, 403)
        with self.assertRaises(trash.RemoveError):
            trash.empty("DELETE", {"Cf-Ray": "abc"})

    def test_a_read_only_folder_is_explained(self):
        keep, _, dup, _ = self.pair()
        os.chmod(self.music / "Old/Blue", 0o555)
        if os.access(self.music / "Old/Blue", os.W_OK):
            self.skipTest("running as root: permissions are not enforced")
        with self.assertRaises(trash.RemoveError) as e:
            trash.plan(dup, keep)
        self.assertIn("read-only", str(e.exception))

    def test_same_folder_error_moves_only_that_album_tracks(self):
        full, _ = self.album("Viva Tu (2024)", "M/Viva Tu", tracks=3)
        part, _ = self.album("Viva Tu", "M/Viva Tu", tracks=1)
        p = trash.plan(part, full)
        self.assertFalse(p["whole_folder"])
        trash.remove(part, full, "Viva Tu", self.lan)
        self.assertEqual(len(list((self.music / "M/Viva Tu").glob("*.flac"))), 3)

    def test_empty_the_trash(self):
        keep, _, dup, _ = self.pair()
        trash.remove(dup, keep, "Blue", self.lan)
        for typed in ("delete it", "delete"):
            with self.assertRaises(trash.RemoveError):
                trash.empty(typed, self.lan)
        r = trash.empty("DELETE", self.lan)
        self.assertEqual(r["deleted_files"], 2)
        self.assertFalse((self.music / trash.TRASH_DIR).exists())
        self.assertTrue((self.music / "Hi/Blue").is_dir())

    def many(self):
        a_keep, _, a_dup, _ = self.pair()
        b_keep, _ = self.album("Red", "Hi/Red", bits=24)
        b_dup, _ = self.album("Red", "Old/Red", codec="mp3", bits=0)
        return [{"album_id": a_dup, "keep_id": a_keep}, {"album_id": b_dup, "keep_id": b_keep}]

    def test_several_at_once(self):
        items = self.many()
        s = trash.summary(trash.plan_many(items))
        self.assertEqual((s["count"], s["files"], s["confirm"]), (2, 4, "REMOVE 2"))
        with self.assertRaises(trash.RemoveError):
            trash.remove_many(items, "remove 2", self.lan)  # exactly REMOVE 2
        with self.assertRaises(trash.RemoveError):
            trash.remove_many(items, "REMOVE 3", self.lan)
        r = trash.remove_many(items, "REMOVE 2", self.lan)
        self.assertEqual([d["moved"] for d in r["done"]], [2, 2])
        self.assertFalse((self.music / "Old/Blue").exists() or (self.music / "Old/Red").exists())
        self.assertTrue((self.music / "Hi/Blue").is_dir() and (self.music / "Hi/Red").is_dir())

    def test_one_bad_item_and_nothing_moves(self):
        items = self.many()
        other, _ = self.album("Other", "Other")
        for bad in (
            [*items, {"album_id": other, "keep_id": items[0]["keep_id"]}],  # not a duplicate
            [*items, dict(items[0])],  # twice
            [items[0], {"album_id": items[0]["keep_id"], "keep_id": items[0]["album_id"]}],  # removes the copy kept
        ):
            with self.assertRaises(trash.RemoveError):
                trash.remove_many(bad, f"REMOVE {len(bad)}", self.lan)
        self.assertTrue((self.music / "Old/Blue").is_dir() and (self.music / "Old/Red").is_dir())
        with self.assertRaises(trash.RemoveError):
            trash.remove_many(items, "REMOVE 2", {"Cf-Ray": "x"})
        self.assertTrue((self.music / "Old/Red").is_dir())

    def test_a_move_failing_part_way_says_what_moved(self):
        items = self.many()
        real_move = trash.shutil.move
        calls = []

        def failing(src, dst):
            calls.append(src)
            if len(calls) > 1:
                raise OSError("disk full")
            return real_move(src, dst)

        trash.shutil.move = failing
        try:
            with self.assertRaises(trash.RemoveError) as e:
                trash.remove_many(items, "REMOVE 2", self.lan)
        finally:
            trash.shutil.move = real_move
        self.assertIn("Moved: 1 copy; not moved: 1", str(e.exception))
        self.assertFalse((self.music / "Old/Blue").exists())
        self.assertTrue((self.music / "Old/Red").is_dir())

    def test_an_album_whose_tags_disagree_is_never_moved(self):
        full, _ = self.album("Viva Tu (2024)", "M/Viva Tu", tracks=3)
        self.c.execute("UPDATE tracks SET title = 'Other ' || title WHERE album_id = ?", (full,))
        part, _ = self.album("Viva Tu", "M/Viva Tu", tracks=1)
        self.c.commit()
        with self.assertRaises(trash.RemoveError) as e:
            trash.remove(part, full, "Viva Tu", self.lan)
        self.assertIn("tags disagree", str(e.exception))
        self.assertEqual(len(list((self.music / "M/Viva Tu").glob("*.flac"))), 4)


if __name__ == "__main__":
    unittest.main()
