"""Fixing duplicate copies: from the LAN, confirmed, never the copy kept, one or several at once; into a trash folder."""

import os
import shutil
import tempfile
import threading
import time
import unittest
from email import message_from_string
from email.message import Message
from pathlib import Path
from unittest import mock

from server import config, covers, database, renderers, trash, userdata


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
        self.lan = Message()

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

    def test_a_copy_made_of_links_is_none(self):
        """What the links lead to are the files of the other one: whichever is removed, both would be gone."""
        keep, _, dup, _ = self.pair()
        third, _ = self.album("Else", "Else")
        real = sorted((self.music / "Hi/Blue").iterdir())
        links = sorted((self.music / "Old/Blue").iterdir())
        for to, link in zip(real, links, strict=True):
            link.unlink()
            link.symlink_to(to)
        for one, other in ((dup, keep), (keep, dup)):
            with self.assertRaisesRegex(trash.RemoveError, "link") as e:
                trash.remove(one, other, "Blue", self.lan)
            self.assertEqual(e.exception.status, 409)
        for to, link in zip(sorted((self.music / "Else").iterdir()), links, strict=True):  # to files of an album that is neither
            link.unlink()
            link.symlink_to(to)
        with self.assertRaisesRegex(trash.RemoveError, "link"):
            trash.plan(dup, keep)
        for link in links:
            link.unlink()
        (self.music / "Old/Blue").rmdir()
        for to, link in zip(real, links, strict=True):  # the folder itself is the link
            to.rename(to.with_name(link.name))
        (self.music / "Old/Blue").symlink_to(self.music / "Hi/Blue")
        with self.assertRaisesRegex(trash.RemoveError, "link|not available"):
            trash.plan(dup, keep)
        self.assertEqual(len(list((self.music / "Hi/Blue").iterdir())), 2)
        self.assertFalse((self.music / trash.TRASH_DIR).exists())
        self.assertTrue(third)

    def test_links_that_spell_the_place_otherwise(self):
        """Another spelling of one place (upper and lower case, accents on a Mac), or one folder mounted twice: the file says that it is the same."""
        keep, _, dup, _ = self.pair()
        way = Path(self.tmp.name) / "way"
        way.symlink_to(self.music / "Old")
        real_resolve = Path.resolve

        def resolve(p, strict=False):  # as on a disk where both spellings are one place, which a test cannot count on
            done = real_resolve(p, strict)
            return way / done.relative_to(self.music / "Old") if "Hi" in p.parts and done.is_relative_to(self.music / "Old") else done

        for link, to in zip(sorted((self.music / "Hi/Blue").iterdir()), sorted((self.music / "Old/Blue").iterdir()), strict=True):
            link.unlink()
            link.symlink_to(to)
        with (
            mock.patch.object(Path, "resolve", resolve),
            mock.patch.object(Path, "is_relative_to", lambda p, base: True),
            self.assertRaisesRegex(trash.RemoveError, "only ones"),
        ):
            trash.plan(dup, keep)

    def test_one_folder_that_is_in_the_library_twice(self):
        """Mounted twice, and its files have hard links somewhere else: still one file under one name."""
        keep, _, dup, _ = self.pair()
        real, twice = self.music / "Old/Blue", self.music / "Hi/Blue"
        for f in sorted(real.iterdir()):
            os.link(f, self.music / f"elsewhere-{f.name}")
        for one, other in zip(sorted(twice.iterdir()), sorted(real.iterdir()), strict=True):
            one.unlink()
            self.c.execute("UPDATE tracks SET path = ? WHERE path = ?", (f"Hi/Blue/{other.name}", f"Hi/Blue/{one.name}"))
            os.link(other, twice / other.name)
        self.c.commit()
        self.assertTrue(trash.plan(dup, keep), "hard links in two folders")
        number = trash._number
        with mock.patch.object(trash, "_number", lambda p: number(real) if p == twice else number(p)):
            with self.assertRaisesRegex(trash.RemoveError, "only ones"):
                trash.plan(dup, keep)

    def test_hard_links_are_files_of_their_own(self):
        keep, _, dup, _ = self.pair()
        for one, other in zip(sorted((self.music / "Hi/Blue").iterdir()), sorted((self.music / "Old/Blue").iterdir()), strict=True):
            one.unlink()
            os.link(other, one)
        self.assertEqual(trash.remove(dup, keep, "Blue", self.lan)["moved"], 2)
        self.assertEqual(len([p.read_bytes() for p in (self.music / "Hi/Blue").iterdir()]), 2)

    def test_the_music_folder_itself_may_be_a_link(self):
        keep, _, dup, _ = self.pair()
        (link := Path(self.tmp.name) / "link").symlink_to(self.music)
        with mock.patch.object(config, "MUSIC_DIR", link):
            self.assertEqual(trash.remove(dup, keep, "Blue", self.lan)["moved"], 2)

    def test_a_cover_the_owner_chose_wins_over_one_found_by_itself(self):
        keep, keep_key, dup, dup_key = self.pair()
        self.c.executescript(covers.COVERS_SCHEMA)
        add = "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, 'x', '', 1, ?)"
        self.c.executemany(add, [(keep_key, "found", 1), (dup_key, "mine", 0)])
        self.c.commit()
        trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual([tuple(r.values()) for r in database.query("SELECT album_key, digest, auto FROM u.album_covers")], [(keep_key, "mine", 0)])

    def test_a_single_that_joins_an_album_leaves_its_cover(self):
        """Another album, not the same one: a cover chosen for the single is not the album's."""
        self.c.executescript(covers.COVERS_SCHEMA)
        add = "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, 'x', '', 1, ?)"
        self.c.executemany(add, [("album", "found", 1), ("single", "mine", 0)])
        userdata.move_album_keys(self.c, {"single": {"album"}})
        self.assertEqual([r["digest"] for r in database.query("SELECT digest FROM u.album_covers")], ["found"])

    def test_two_covers_the_owner_chose(self):
        keep, keep_key, dup, dup_key = self.pair()
        self.c.executescript(covers.COVERS_SCHEMA)
        add = "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, 'x', '', 1, ?)"
        self.c.executemany(add, [(keep_key, "kept", 0), (dup_key, "other", 0)])
        self.c.commit()
        trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual([r["digest"] for r in database.query("SELECT digest FROM u.album_covers")], ["kept"])

    def test_what_its_tracks_have_goes_to_the_copy_kept(self):
        """The page says that likes and plays go to the copy kept: the album's did, its tracks' were left on files that are gone."""
        keep, keep_key, dup, dup_key = self.pair()
        paths = {a: [r["path"] for r in database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", (a,))] for a in (keep, dup)}
        for path in (paths[dup][0], paths[dup][1], paths[keep][1]):  # the second one is liked in both
            self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('track', ?, 0)", (path,))
        row = (dup_key, paths[dup][0])
        self.c.execute("INSERT INTO u.plays (album_key, track_path, title, artist, album, duration, played_at) VALUES (?, ?, 'T0', 'A', 'Blue', 200, 1)", row)
        self.c.execute("INSERT INTO u.listens (album_key, track_path, title, artist, album, started_at, ended_at) VALUES (?, ?, 'T0', 'A', 'Blue', 1, 2)", row)
        self.c.commit()
        trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual(sorted(r["key"] for r in database.query("SELECT key FROM u.likes WHERE kind = 'track'")), paths[keep])
        for table in ("plays", "listens"):
            self.assertEqual(database.query(f"SELECT track_path, album_key FROM u.{table}"), [{"track_path": paths[keep][0], "album_key": keep_key}])

    def _given(self, key, paths):
        """An album with a tag, a like, a correction and a chosen cover, and a like and a play for each track."""
        self.c.executescript(covers.COVERS_SCHEMA)
        self.c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 0)", (key,))
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (key,))
        self.c.execute("INSERT INTO u.album_edits (album_key, field, value, edited_at) VALUES (?, 'year', '1971', 0)", (key,))
        self.c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'mine', 'x', '', 1, 0)", (key,))
        for path in paths:
            self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('track', ?, 0)", (path,))
            row = (key, path)
            self.c.execute("INSERT INTO u.plays (album_key, track_path, title, artist, album, duration, played_at) VALUES (?, ?, 'T', 'A', 'B', 9, 1)", row)
            self.c.execute("INSERT INTO u.listens (album_key, track_path, title, artist, album, started_at, ended_at) VALUES (?, ?, 'T', 'A', 'B', 1, 2)", row)
        self.c.commit()

    def _of_album(self):
        found = {("like", r["key"]) for r in database.query("SELECT key FROM u.likes WHERE kind = 'album'")}
        for table in ("album_tags", "album_edits", "album_covers"):
            found |= {(table, r["album_key"]) for r in database.query(f"SELECT album_key FROM u.{table}")}
        return found

    def _of_tracks(self):
        self.assertEqual(sorted(r["key"] for r in database.query("SELECT key FROM u.likes WHERE kind = 'track'")), self._plays("plays")[0])
        self.assertEqual(self._plays("plays"), self._plays("listens"))
        return self._plays("plays")[1]

    def _plays(self, table):
        rows = database.query(f"SELECT track_path, album_key FROM u.{table}")
        return sorted(r["track_path"] for r in rows), {r["track_path"]: r["album_key"] for r in rows}

    def test_a_move_that_stops_leaves_the_album_what_is_its_own(self):
        """Its tags, like, corrections and cover went to the other copy with the first file, while the album was still there."""
        keep, keep_key = self.album("Blue", "Hi/Blue", tracks=3, bits=24)
        dup, dup_key = self.album("Blue", "Old/Blue", tracks=3)
        (self.music / "Old/Blue/notes.pages").write_text("the owner's own")  # so the files go one by one
        kept, mine = ([r["path"] for r in database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", (a,))] for a in (keep, dup))
        self._given(dup_key, mine)
        before, real, left = self._of_album(), trash.shutil.move, [1]

        def failing(src, dst):
            if not left:
                raise OSError("disk full")
            left.pop()
            return real(src, dst)

        with mock.patch.object(trash.shutil, "move", failing), self.assertRaises(trash.RemoveError) as e:
            trash.remove(dup, keep, "Blue", self.lan)
        self.assertIn("stopped after 1 file", str(e.exception))
        self.assertEqual(self._of_album(), before, "the album is still there, with all that is its own")
        self.assertEqual(self._of_tracks(), {kept[0]: keep_key, mine[1]: dup_key, mine[2]: dup_key})
        self.c.execute("DELETE FROM tracks WHERE path = ?", (mine[0],))  # the scan that follows
        self.c.commit()
        with mock.patch.object(trash, "_group_of"):  # the rest by hand, or once it is found again
            trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual(self._of_album(), {(what, keep_key) for what, _ in before})
        self.assertEqual(self._of_tracks(), dict.fromkeys(kept, keep_key))

    def test_a_folder_that_was_moved_in_part(self):
        """Another disk is mounted inside the music folder: its files are copied, then deleted one by one."""
        keep, keep_key = self.album("Blue", "Hi/Blue", tracks=3, bits=24)
        dup, dup_key = self.album("Blue", "Old/Blue", tracks=3)
        kept, mine = ([r["path"] for r in database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", (a,))] for a in (keep, dup))
        self._given(dup_key, mine)
        before = self._of_album()

        def copied(src, dst):
            shutil.copytree(src, dst)
            (self.music / mine[0]).unlink()
            raise OSError("not permitted")

        with mock.patch.object(trash.shutil, "move", copied), self.assertRaises(trash.RemoveError):
            trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual(self._of_album(), before)
        self.assertEqual(self._of_tracks(), {kept[0]: keep_key, mine[1]: dup_key, mine[2]: dup_key})

    def test_corrections_go_to_the_copy_kept_whose_own_come_first(self):
        keep, keep_key, dup, dup_key = self.pair()
        rows = [(dup_key, "year", "1971"), (dup_key, "genre", "Folk"), (keep_key, "genre", "Rock")]
        self.c.executemany("INSERT INTO u.album_edits (album_key, field, value, edited_at) VALUES (?, ?, ?, 0)", rows)
        self.c.commit()
        trash.remove(dup, keep, "Blue", self.lan)
        left = {(r["album_key"], r["field"], r["value"]) for r in database.query("SELECT * FROM u.album_edits")}
        self.assertEqual(left, {(keep_key, "year", "1971"), (keep_key, "genre", "Rock")})

    def test_only_the_same_track_gets_them(self):
        keep, _ = self.album("Blue", "Hi/Blue", tracks=3, bits=24)
        dup, _ = self.album("Blue", "Old/Blue", tracks=3)
        kept = [r["path"] for r in database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", (keep,))]
        gone = [r["path"] for r in database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", (dup,))]
        titles = {kept[0]: "Intro", kept[1]: "Intro", kept[2]: "Song", gone[0]: "Intro", gone[1]: "Intro", gone[2]: "Bonus"}
        self.c.executemany("UPDATE tracks SET title = ? WHERE path = ?", [(t, p) for p, t in titles.items()])
        self.c.execute("UPDATE tracks SET track_no = 9 WHERE path = ?", (gone[1],))
        self.c.commit()
        self.assertEqual(trash._same_tracks(dup, keep), {gone[0]: kept[0]}, "a title there twice: at the same place only")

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

    def test_a_track_whose_name_begins_with_a_dot_is_music(self):
        keep, _, dup, _ = self.pair()
        (self.music / "Old/Blue/._x.mp3").write_bytes(b"the system's own")
        self.assertTrue(trash.plan(dup, keep)["whole_folder"])
        (self.music / "Old/Blue/...Bonus.mp3").write_bytes(b"other music")
        self.assertFalse(trash.plan(dup, keep)["whole_folder"])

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

    def test_an_album_without_a_title_is_not_removed_with_nothing_typed(self):
        for title in ("", "  "):
            for typed in ("", " ", None):
                with self.subTest(title=title, typed=typed), self.assertRaisesRegex(trash.RemoveError, "does not match"):
                    trash._check(self.lan, typed, title)
        trash._check(self.lan, "blue", "Blue")

    def test_the_typed_title_must_match(self):
        keep, _, dup, _ = self.pair()
        with self.assertRaises(trash.RemoveError):
            trash.remove(dup, keep, "Blu", self.lan)
        self.assertTrue((self.music / "Old/Blue").is_dir())

    def test_quotes_of_either_kind_are_the_same_title(self):
        for title, typed in (("Don't Look", "don\u2019t look"), ("Don\u2019t Look", " Don't Look"), ('The "Blue" One', "the \u201cblue\u201d one")):
            with self.subTest(typed):
                trash._check(self.lan, typed, title)
        for typed in ("Dont Look", ""):
            with self.assertRaises(trash.RemoveError):
                trash._check(self.lan, typed, "Don't Look")

    def test_never_through_the_tunnel(self):
        keep, _, dup, _ = self.pair()
        with self.assertRaises(trash.RemoveError) as e:
            trash.remove(dup, keep, "Blue", message_from_string("Cf-Connecting-Ip: 203.0.113.9\n\n"))
        self.assertEqual(e.exception.status, 403)
        with self.assertRaises(trash.RemoveError):
            trash.empty("DELETE", message_from_string("Cf-Ray: abc\n\n"))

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
            trash.remove_many(items, "REMOVE 2", message_from_string("Cf-Ray: x\n\n"))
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


class RefusalsTest(TrashTest):
    """Each reason to move nothing: after each, every file is where it was."""

    def nothing_moved(self):
        self.assertFalse((self.music / trash.TRASH_DIR).exists())
        self.assertEqual(len(list(self.music.rglob("*.mp3"))), 2)

    def refused(self, status, words, call, *a):
        with self.assertRaisesRegex(trash.RemoveError, words) as e:
            call(*a)
        self.assertEqual(e.exception.status, status)
        self.nothing_moved()

    def test_a_copy_that_is_still_arriving(self):
        keep, _, dup, _ = self.pair()
        for busy in (keep, dup):
            with mock.patch.object(trash.scanner, "arriving_album_ids", return_value={busy}):
                self.refused(409, "still being copied", trash.plan, dup, keep)

    def test_an_album_that_left_the_library_meanwhile(self):
        keep, _, dup, _ = self.pair()
        groups = trash.duplicates.find()["groups"]
        self.c.execute("DELETE FROM albums WHERE id = ?", (dup,))
        self.c.commit()
        self.refused(404, "album not found", trash.plan, dup, keep, groups)

    def test_a_file_that_is_missing_or_a_copy_without_any(self):
        keep, _, dup, _ = self.pair()
        groups = trash.duplicates.find()["groups"]
        gone = sorted((self.music / "Old/Blue").iterdir())[0]
        kept = gone.read_bytes()
        gone.unlink()
        with self.assertRaisesRegex(trash.RemoveError, "a file of this copy is missing"):
            trash.plan(dup, keep, groups)
        gone.write_bytes(kept)
        self.c.execute("DELETE FROM tracks WHERE album_id = ?", (dup,))
        self.c.commit()
        self.refused(409, "has no files", trash.plan, dup, keep, groups)

    def test_a_folder_of_a_music_folder_that_is_not_there(self):
        keep, _, dup, _ = self.pair()
        self.c.execute("UPDATE albums SET folder = '@gone/Blue' WHERE id = ?", (dup,))
        self.c.commit()
        self.refused(409, "not configured", trash.plan, dup, keep)

    def test_files_that_cannot_be_looked_at(self):
        keep, _, dup, _ = self.pair()
        with mock.patch.object(trash, "_number", side_effect=PermissionError("denied")):
            self.refused(409, "cannot be looked at right now: denied", trash.plan, dup, keep)

    def test_a_batch_of_nothing_or_of_too_much(self):
        self.pair()
        self.refused(400, "nothing selected", trash.plan_many, [])
        self.refused(400, "too many", trash.plan_many, [{"album_id": 1, "keep_id": 2}] * 1001)

    def test_a_folder_that_holds_a_trash_is_not_moved_whole(self):
        keep, _, dup, _ = self.pair()
        (self.music / "Old/Blue" / trash.TRASH_DIR).mkdir()
        p = trash.plan(dup, keep)
        self.assertFalse(p["whole_folder"])
        self.assertEqual(p["extra_files"], [])

    def test_the_trash_is_counted_and_a_link_to_elsewhere_is_not_emptied(self):
        elsewhere = Path(self.tmp.name) / "elsewhere"
        elsewhere.mkdir()
        (elsewhere / "precious").write_bytes(b"12345")
        (self.music / trash.TRASH_DIR).symlink_to(elsewhere)
        self.assertEqual(trash.empty("DELETE", self.lan), {"deleted_files": 0, "deleted_size": 0})
        self.assertTrue((elsewhere / "precious").exists())
        (self.music / trash.TRASH_DIR).unlink()
        (self.music / trash.TRASH_DIR / "a").mkdir(parents=True)
        (self.music / trash.TRASH_DIR / "a" / "f").write_bytes(b"123")
        (self.music / trash.TRASH_DIR / "a" / "broken").symlink_to(self.music / "nothing")
        self.assertEqual((trash.status()["trash_files"], trash.status()["trash_size"]), (1, 3))
        self.assertEqual(trash._size(self.music / "nothing"), 0)

    def test_a_music_folder_that_cannot_be_written_to_is_said(self):
        self.assertFalse(trash._writable(self.music / "nothing"))
        with mock.patch.object(trash.libraries, "roots", return_value=[]):
            self.assertFalse(trash.status()["writable"], "no music folder at all")
        away = trash.libraries.Root("x", self.music / "nothing", "x")
        with mock.patch.object(trash.libraries, "roots", return_value=[*trash.libraries.roots(), away]):
            status = trash.status()
        self.assertEqual((status["writable"], [f["writable"] for f in status["folders"]]), (False, [True, False]))

    def test_nothing_typed_is_no_confirmation(self):
        for exact in (False, True):
            with self.assertRaisesRegex(trash.RemoveError, "does not match"):
                trash._check(self.lan, None, "DELETE", exact)

    def test_a_title_that_is_there_twice_is_matched_by_its_place_only(self):
        keep, _, dup, _ = self.pair()
        self.c.execute("UPDATE tracks SET title = 'Same'")
        self.c.execute("UPDATE tracks SET track_no = 9 WHERE album_id = ? AND track_no = 2", (dup,))
        self.c.commit()
        self.assertEqual(trash._same_tracks(dup, keep), {f"Old/Blue/{dup}-00.mp3": f"Hi/Blue/{keep}-00.flac"})
        self.c.execute("DELETE FROM tracks WHERE album_id = ? AND track_no = 1", (keep,))
        self.c.commit()
        self.assertEqual(set(trash._same_tracks(dup, keep).values()), {f"Hi/Blue/{keep}-01.flac"}, "the only one of its title")

    def test_a_copy_kept_that_left_the_library_or_has_no_track(self):
        keep, _, dup, _ = self.pair()
        groups = trash.duplicates.find()["groups"]
        self.c.execute("DELETE FROM tracks WHERE album_id = ?", (keep,))
        self.c.commit()
        self.refused(409, "copy kept is not available", trash.plan, dup, keep, groups)
        self.c.execute("DELETE FROM albums WHERE id = ?", (keep,))
        self.c.commit()
        self.refused(404, "album not found", trash.plan, dup, keep, groups)

    def test_a_folder_that_leads_out_of_the_music_folder_is_not_touched(self):
        keep, _, dup, _ = self.pair()
        (out := Path(self.tmp.name) / "out").mkdir()
        (self.music / "Out").symlink_to(out)
        self.c.execute("UPDATE albums SET folder = 'Out' WHERE id = ?", (dup,))
        self.c.commit()
        self.refused(409, "read-only", trash.plan, dup, keep)

    def test_the_music_folder_itself_and_a_folder_without_all_the_files_are_not_moved_whole(self):
        keep, _, dup, _ = self.pair()
        for folder in (".", "", "Hi/Blue"):
            self.c.execute("UPDATE albums SET folder = ? WHERE id = ?", (folder, dup))
            self.c.commit()
            self.assertFalse(trash.plan(dup, keep)["whole_folder"], folder)

    def test_a_batch_that_stops_counts_the_copies_that_went(self):
        items = self.many()
        c_keep, _ = self.album("Sun", "Hi/Sun", bits=24)
        c_dup, _ = self.album("Sun", "Old/Sun", codec="mp3", bits=0)
        items.append({"album_id": c_dup, "keep_id": c_keep})
        move = trash._move

        def third_fails(p, stamp):
            if p["album"]["id"] == c_dup:
                raise OSError("disk full")
            return move(p, stamp)

        with mock.patch.object(trash, "_move", third_fails), self.assertRaisesRegex(trash.RemoveError, "Moved: 2 copies; not moved: 1"):
            trash.remove_many(items, "REMOVE 3", self.lan)

    def test_a_file_that_something_else_took_away_is_not_counted_as_moved(self):
        keep, keep_key, dup, dup_key = self.pair()
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (dup_key,))
        self.c.commit()
        p = trash.plan(dup, keep)
        shutil.rmtree(p["_folder"])
        with self.assertRaises(OSError):
            trash._move(p, "now")
        self.assertEqual(database.query("SELECT key FROM u.likes"), [{"key": dup_key}], "its owner's data stays with it")

    def test_a_track_the_copy_kept_lacks_takes_nothing_over_and_an_unknown_root_is_said_as_it_is(self):
        keep, _, dup, dup_key = self.pair()
        p = trash.plan(dup, keep)
        p["_same"] = {}
        with mock.patch.object(trash.libraries, "roots", return_value=[]):
            moved, shown = trash._move(p, "now")
        self.assertEqual((moved, shown), (2, str(p["_root"] / trash.TRASH_DIR / "now")))

    def test_when_the_move_says_it_failed_the_data_goes_by_what_is_in_the_trash(self):
        keep, keep_key, dup, dup_key = self.pair()
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (dup_key,))
        self.c.commit()
        move = shutil.move

        def after(src, dst):
            move(src, dst)
            raise OSError("the share answered too late")

        with mock.patch.object(trash.shutil, "move", after), self.assertRaisesRegex(trash.RemoveError, "stopped after 0"):
            trash.remove(dup, keep, "Blue", self.lan)
        self.assertEqual(database.query("SELECT key FROM u.likes"), [{"key": keep_key}], "all of it is in the trash")

    def test_a_copy_moved_in_part_keeps_what_the_album_has(self):
        keep, _, dup, dup_key = self.pair()
        self.c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", (dup_key,))
        self.c.commit()
        (self.music / "Old/Blue/bonus.ogg").write_bytes(b"other music")
        p = trash.plan(dup, keep)
        p["_same"] = {}
        move, calls = shutil.move, []

        def second_fails(src, dst):
            calls.append(src)
            if len(calls) > 1:
                raise OSError("disk full")
            return move(src, dst)

        with mock.patch.object(trash.shutil, "move", second_fails), self.assertRaises(OSError) as e:
            trash._move(p, "now")
        self.assertEqual(e.exception.moved, 1)
        self.assertEqual(database.query("SELECT key FROM u.likes"), [{"key": dup_key}])

    def test_a_kept_file_that_is_one_of_those_going_is_seen(self):
        f = self.music / "a.flac"
        f.write_bytes(b"x")
        self.assertTrue(trash._leads_to({"a.flac": f}, [f]))
        self.assertFalse(trash._leads_to({"b.flac": f}, []))

    def test_a_music_folder_without_a_trash_has_nothing_to_empty(self):
        (self.music / trash.TRASH_DIR).write_bytes(b"a file of that name")
        self.assertEqual(trash.empty("DELETE", self.lan), {"deleted_files": 0, "deleted_size": 0})
        self.assertTrue((self.music / trash.TRASH_DIR).is_file())


for name in [n for n in vars(TrashTest) if n.startswith("test_")]:
    setattr(RefusalsTest, name, None)


if __name__ == "__main__":
    unittest.main()
