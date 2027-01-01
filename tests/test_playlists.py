"""Playlists (server/playlists.py): each profile's own, changed by what is done and not by how they look afterwards, and what is taken away can come back."""

import contextlib
import http.client
import http.server
import json
import random
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import backup, config, database, playlists, profiles, renderers, userdata
from server.handler import Handler


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        for target, name, value in ((config, "DATA_DIR", self.root), (renderers, "SETTINGS_FILE", self.root / "settings.json")):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        database.connect(self.root / "library.db", self.root / "user.db")
        self.addCleanup(self._close)
        c = database.conn()
        for a in range(1, 7):
            c.execute(
                "INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (?, ?, ?, 'Artist', ?, ?)",
                (a, f"{a}\x1fa", f"Album {a}", str(a), f"cover{a}" if a != 2 else ""),
            )
            for n in range(1, 4):
                t = a * 10 + n
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                    " VALUES (?, ?, ?, 0, 0, ?, 'Artist', 'x', ?, 100, ?)",
                    (t, f"{a}/0{n}.flac", str(a), f"Song {t}", n, a),
                )
        c.commit()
        self.sam = profiles.add("Sam")

    @staticmethod
    def _close():
        database.conn().close()
        database._conn = None
        profiles._known = {profiles.MAIN}

    def make(self, *ids, name="Sunday", **more):
        return playlists.create({"name": name, "track_ids": list(ids), **more})

    def ids(self, playlist):
        return [i["id"] for i in playlists.get(playlist)["items"]]

    def lines(self, playlist):
        return [i["item"] for i in playlists.get(playlist)["items"]]

    def refused(self, status, asked, *args):
        with self.assertRaises(playlists.PlaylistError) as e:
            asked(*args)
        self.assertEqual(e.exception.status, status)

    def sql(self, text, *args):
        with database.lock():
            n = database.conn().execute(text, args).rowcount
            database.conn().commit()
        return n


class PlaylistTest(Base):
    def test_what_clients_go_by(self):
        """The number of tracks counts every line that is shown, with or without its file. And these words tell a client to take another id."""
        p = self.make(11, 12, 11)["id"]
        self.sql("DELETE FROM tracks WHERE id = 11")
        done = playlists.change(p, "remove", {"items": [2]})
        self.assertEqual((done["tracks"], self.ids(p)), (2, [None, None]))
        mark = "a" * 32
        self.make(13, id=mark)
        playlists.change(mark, "delete", {})
        with self.assertRaisesRegex(playlists.PlaylistError, "^choose another id$"):
            self.make(13, id=mark)

    def test_made_and_read(self):
        p = self.make(11, 32, 11)
        self.assertEqual((p["name"], p["tracks"], p["duration"], p["added"], p["missing"], p["rev"]), ("Sunday", 3, 300, [1, 2, 3], 0, 1))
        self.assertEqual(p["covers"], ["cover1", "cover3"])
        got = playlists.get(p["id"])
        self.assertEqual([i["id"] for i in got["items"]], [11, 32, 11], "the same track twice")
        self.assertEqual(
            got["items"][1],
            {
                "item": 2,
                "id": 32,
                "title": "Song 32",
                "artist": "Artist",
                "album": "Album 3",
                "album_id": 3,
                "art_hash": "cover3",
                "duration": 100,
                "liked": False,
            },
        )
        self.assertEqual({k: v for k, v in p.items() if k not in ("added", "missing")}, playlists.listing()["playlists"][0])

    def test_an_album_in_its_order_and_an_empty_one(self):
        self.assertEqual(self.ids(playlists.create({"name": "One", "album_id": 3})["id"]), [31, 32, 33])
        empty = playlists.create({"name": "Two"})
        self.assertEqual((empty["tracks"], empty["duration"], empty["covers"], self.ids(empty["id"])), (0, 0, [], []))

    def test_four_covers_at_most_each_album_once(self):
        self.assertEqual(self.make(21, 11, 12, 31, 41, 51, 61)["covers"], ["cover1", "cover3", "cover4", "cover5"])

    def test_names(self):
        self.assertEqual(playlists.create({"name": "  Late \n night\ud83d "})["name"], "Late night")
        for bad in ("", "  ", "\u200b\u202e\0", None, 7, ["x"], "x" * 201):
            self.refused(400, playlists.create, {"name": bad})
        self.make(name="Same")
        self.make(name="Same")

    def test_what_is_no_request(self):
        p = self.make(11)["id"]
        for body in ({}, {"track_ids": []}, {"track_ids": "11"}, {"track_ids": [True]}, {"track_ids": [1.0]}, {"track_ids": [-1]}, {"track_ids": [2**63]},
                     {"track_ids": [11], "after": "1"}, {"track_ids": [11], "once": "short"}, {"track_ids": [11], "once": 5}, {"album_id": "1"}):  # fmt: skip
            self.refused(400, playlists.change, p, "add", body)
        self.refused(404, playlists.change, p, "add", {"album_id": 99})
        self.refused(404, playlists.change, p, "add", {"track_ids": [99]})
        self.refused(400, playlists.change, p, "move", {"items": [1]})
        self.refused(400, playlists.change, p, "remove", {"items": None})
        self.assertRaises(KeyError, playlists.change, p, "burn", {})
        self.assertEqual((self.ids(p), playlists.get(p)["rev"]), ([11], 1), "nothing changed")

    def test_added_at_the_end_after_a_line_and_at_the_start(self):
        p = self.make(11, 12)["id"]
        self.assertEqual(playlists.change(p, "add", {"track_ids": [31, 32]})["added"], [3, 4])
        playlists.change(p, "add", {"track_ids": [41, 42], "after": 1})
        playlists.change(p, "add", {"track_ids": [51], "after": 0})
        done = playlists.change(p, "add", {"track_ids": [61, 99], "after": 77})
        self.assertEqual(self.ids(p), [51, 11, 41, 42, 12, 31, 32, 61])
        self.assertEqual((done["missing"], done["tracks"], done["rev"]), (1, 8, 5))

    def test_moved(self):
        p = self.make(11, 12, 13, 21, 22)["id"]
        for items, after, then in (
            ([3], 0, [3, 1, 2, 4, 5]), ([1, 5], 4, [3, 2, 4, 1, 5]), ([5, 3], 2, [2, 5, 3, 4, 1]), ([2], 99, [5, 3, 4, 1, 2]),
            ([4, 1], 4, [5, 3, 4, 1, 2]), ([5], 5, [5, 3, 4, 1, 2]), ([1, 3], 1, [5, 4, 1, 3, 2]), ([4, 4, 88], 0, [4, 5, 1, 3, 2]),
        ):  # fmt: skip
            playlists.change(p, "move", {"items": items, "after": after})
            self.assertEqual(self.lines(p), then, (items, after))
        rev = playlists.get(p)["rev"]
        self.assertEqual(playlists.change(p, "move", {"items": [4], "after": 0})["rev"], rev, "nothing changed")
        self.assertEqual(playlists.change(p, "move", {"items": [88], "after": 0})["rev"], rev)

    def test_taken_out_and_put_back_where_it_was(self):
        p = self.make(11, 12, 13, 21)["id"]
        playlists.change(p, "remove", {"items": [2, 3, 99]})
        self.assertEqual((self.ids(p), playlists.get(p)["tracks"], playlists.get(p)["duration"]), ([11, 21], 2, 200))
        rev = playlists.get(p)["rev"]
        self.assertEqual(playlists.change(p, "remove", {"items": [2]})["rev"], rev, "twice is once")
        playlists.change(p, "move", {"items": [4], "after": 0})
        playlists.change(p, "add", {"track_ids": [31]})
        playlists.change(p, "put_back", {"items": [2, 3]})
        self.assertEqual(self.ids(p), [21, 11, 12, 13, 31])

    def test_what_was_taken_out_goes_for_good_after_an_hour_and_its_number_with_it(self):
        p = self.make(11, 12, 13)["id"]
        playlists.change(p, "remove", {"items": [2, 3]})
        self.sql("UPDATE u.playlist_tracks SET removed_at = removed_at - 3601 WHERE item = 2")
        self.assertEqual(self.ids(playlists.change(p, "put_back", {"items": [2, 3]})["id"]), [11, 13])
        playlists.change(p, "remove", {"items": [3]})
        self.sql("UPDATE u.playlist_tracks SET removed_at = 1 WHERE item = 3")
        self.assertEqual(playlists.change(p, "add", {"track_ids": [21]})["added"], [4], "never the number of another")
        playlists.change(p, "add", {"track_ids": [22], "after": 1})
        self.assertEqual(self.ids(p), [11, 22, 21], "though the places have a gap")

    def test_two_that_change_it_at_the_same_time_keep_each_others_work(self):
        p = self.make(11, 12, 13)["id"]
        ways = [("add", {"track_ids": [31], "after": 1}), ("remove", {"items": [2]}), ("move", {"items": [3], "after": 0}), ("rename", {"name": "Both"})]
        random.shuffle(ways)
        threads = [threading.Thread(target=playlists.change, args=(p, *w)) for w in ways]
        for t in threads:
            t.start()
        for t in threads:
            t.join(10)
        got = playlists.get(p)
        self.assertEqual(([i["id"] for i in got["items"]], got["name"], got["rev"]), ([13, 11, 31], "Both", 5))

    def test_sent_twice_it_counts_once(self):
        mark = "x" * 16
        p = self.make(11, id=mark)
        again = self.make(12, id=mark, name="Other")
        self.assertEqual((again["id"], again["name"], self.ids(mark)), (p["id"], "Sunday", [11]))
        first = playlists.change(mark, "add", {"track_ids": [21, 22], "once": "y" * 16})
        second = playlists.change(mark, "add", {"track_ids": [21, 22], "once": "y" * 16})
        self.assertEqual((first["added"], second["added"], first["rev"], second["rev"]), ([2, 3], [2, 3], 2, 2))
        self.assertEqual(self.ids(mark), [11, 21, 22])
        for bad in ("x" * 15, "x" * 65, "../../etc/passwd!", 5, ""):
            self.refused(400, playlists.create, {"name": "n", "id": bad})

    def test_deleted_and_back(self):
        p, other = self.make(11)["id"], self.make(12, name="Other")["id"]
        self.assertIsNotNone(playlists.change(p, "delete", {})["deleted_at"])
        self.assertEqual([x["id"] for x in playlists.listing()["playlists"]], [other])
        self.assertEqual([x["id"] for x in playlists.listing(deleted=True)["playlists"]], [p])
        self.assertRaises(KeyError, playlists.get, p)
        for what in ("add", "remove", "put_back", "move", "rename"):
            self.assertRaises(KeyError, playlists.change, p, what, {"track_ids": [11], "items": [1], "after": 0, "name": "x"})
        playlists.change(p, "delete", {})
        playlists.change(p, "restore", {})
        playlists.change(p, "restore", {})
        self.assertEqual((self.ids(p), playlists.listing(deleted=True)), ([11], {"playlists": [], "deleted": 0}))
        playlists.change(p, "delete", {})
        self.sql("UPDATE u.playlists SET deleted_at = ? WHERE id = ?", time.time() - 31 * 86400, p)
        self.assertEqual(playlists.listing(deleted=True), {"playlists": [], "deleted": 0})
        self.assertRaises(KeyError, playlists.change, p, "restore", {})
        self.make(11)
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.playlist_tracks WHERE playlist = ?", (p,))[0]["n"], 0, "gone with its lines")

    def test_deleted_for_good_makes_room(self):
        p = self.make(11, 12)["id"]
        self.assertRaises(KeyError, playlists.change, p, "purge", {})  # it has to be deleted first
        playlists.change(p, "delete", {})
        kept = playlists.listing()
        self.assertEqual((kept["playlists"], kept["deleted"], playlists.listing(deleted=True)["playlists"][0]["days_left"]), ([], 1, 30))
        self.sql("UPDATE u.playlists SET deleted_at = ?", time.time() - 29.5 * 86400)
        self.assertEqual(playlists.listing(deleted=True)["playlists"][0]["days_left"], 1)
        with profiles.use(self.sam):
            self.assertRaises(KeyError, playlists.change, p, "purge", {})
        with mock.patch.object(playlists, "MOST_LINES", 2), mock.patch.object(playlists, "MOST_LISTS", 1):
            self.refused(409, self.make, 13)
            playlists.change(p, "purge", {})
            self.make(13)
        self.assertEqual([r["n"] for r in database.query("SELECT COUNT(*) AS n FROM u.playlist_tracks")], [1])
        for what in ("restore", "purge", "delete"):
            self.assertRaises(KeyError, playlists.change, p, what, {})

    def test_two_that_fill_it_at_the_same_time(self):
        a, b = self.make(11)["id"], self.make(12)["id"]
        done = []

        def add(p):
            try:
                playlists.change(p, "add", {"track_ids": [21, 22, 23]})
                done.append(True)
            except playlists.PlaylistError:
                done.append(False)

        with mock.patch.object(playlists, "MOST_LINES", 6):
            threads = [threading.Thread(target=add, args=(p,)) for p in (a, b)]
            for t in threads:
                t.start()
            for t in threads:
                t.join(10)
        self.assertEqual(sorted(done), [False, True])

    def test_which_ones_a_track_is_in(self):
        a, b = self.make(11, 12)["id"], self.make(12, name="B")["id"]
        self.assertEqual({p["id"]: p["has"] for p in playlists.listing(track_id=11)["playlists"]}, {a: True, b: False})
        playlists.change(a, "remove", {"items": [1]})
        self.assertFalse(any(p["has"] for p in playlists.listing(track_id=11)["playlists"]))
        self.assertNotIn("has", playlists.listing()["playlists"][0])

    def test_only_its_own_profile_has_it(self):
        p = self.make(11, id="m" * 32)["id"]
        with profiles.use(self.sam):
            self.assertEqual(playlists.listing(), {"playlists": [], "deleted": 0})
            self.assertRaises(KeyError, playlists.get, p)
            for what in playlists.CHANGES:
                self.assertRaises(KeyError, playlists.change, p, what, {"track_ids": [12], "items": [1], "after": 0, "name": "Mine now"})
            self.refused(409, playlists.create, {"name": "x", "id": p})
            userdata.set_like("track", 11, True)
        self.assertEqual((self.ids(p), playlists.get(p)["name"], playlists.get(p)["items"][0]["liked"]), ([11], "Sunday", False))
        userdata.set_like("track", 11, True)
        self.assertTrue(playlists.get(p)["items"][0]["liked"])

    def test_nothing_is_written_for_a_profile_that_was_removed_meanwhile(self):
        with profiles.use(self.sam):
            profiles.remove(self.sam)
            self.refused(409, playlists.create, {"name": "x"})

    def test_as_much_as_a_profile_may_have(self):
        with mock.patch.object(playlists, "MOST_LINES", 5), mock.patch.object(playlists, "MOST_LISTS", 3):
            a = self.make(11, 12, 13)["id"]
            playlists.change(self.make(21)["id"], "delete", {})
            self.refused(409, playlists.change, a, "add", {"track_ids": [31, 32]})
            self.refused(409, playlists.create, {"name": "x", "track_ids": [31, 32]})
            self.refused(409, playlists.change, a, "add", {"track_ids": [31] * 6})
            self.assertEqual((self.ids(a), len(playlists.listing()["playlists"])), ([11, 12, 13], 1), "nothing of it is kept")
            playlists.change(a, "add", {"track_ids": [31]})
            self.make()
            self.refused(409, playlists.create, {"name": "x"})
            with profiles.use(self.sam):
                self.make(11, 12, 13, 21, 22)

    def test_a_track_that_is_gone_stays_with_its_name_and_comes_back(self):
        p = self.make(11, 12)["id"]
        row = dict(database.query("SELECT * FROM tracks WHERE id = 11")[0])
        self.sql("DELETE FROM tracks WHERE id = 11")
        first = playlists.get(p)["items"][0]
        self.assertEqual(
            (first["id"], first["title"], first["artist"], first["album"], first["album_id"], first["liked"]),
            (None, "Song 11", "Artist", "Album 1", None, False),
        )
        self.assertEqual(playlists.get(p)["tracks"], 2)
        self.sql(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, duration, album_id) VALUES (900, ?, '1', 0, 0, 'New title', 'A', 9, 1)",
            row["path"],
        )
        first = playlists.get(p)["items"][0]
        self.assertEqual((first["id"], first["title"], first["duration"]), (900, "New title", 9))

    def test_it_follows_a_copy_that_is_kept(self):
        p = self.make(11, 12)["id"]
        with database.lock():
            userdata.move_tracks(database.conn(), {"1/01.flac": "3/01.flac"})
            database.conn().commit()
        self.assertEqual(self.ids(p), [31, 12])

    def test_what_moved_while_an_older_version_ran_is_found_by_the_names_given_up(self):
        p = self.make(11, 12, 13)["id"]
        for old, new in (("1/01.flac", "9/01.flac"), ("1/02.flac", "9/02.flac")):
            self.sql("UPDATE tracks SET path = ? WHERE path = ?", new, old)
            self.sql("INSERT INTO u.old_names VALUES ('track', ?, ?, ?)", old, new, time.time() + 1)
        self.assertEqual(self.ids(p), [None, None, 13])
        self.sql("INSERT INTO u.old_names VALUES ('track', '1/02.flac', '2/02.flac', ?)", time.time() + 1)
        self.sql("INSERT INTO u.old_names VALUES ('track', '1/03.flac', '2/03.flac', ?)", time.time() + 1)
        playlists.follow()
        self.assertEqual(self.ids(p), [11, None, 13], "not when two fit, nor when it is still there")
        self.sql("UPDATE u.old_names SET at = 1")
        q = self.make(21)["id"]
        self.sql("INSERT INTO u.old_names VALUES ('track', '2/01.flac', '3/01.flac', 1)")
        self.sql("DELETE FROM tracks WHERE id = 21")
        playlists.follow()
        self.assertEqual(self.ids(q), [None], "that name meant another track, before this line was made")

    def test_a_line_says_what_the_library_shows(self):
        p = self.make(11)["id"]
        self.sql("UPDATE tracks SET title = 'Better', duration = 250, edit_artist = 'Ada' WHERE id = 11")
        playlists.follow()
        self.assertEqual(playlists.listing()["playlists"][0]["duration"], 250)
        self.sql("DELETE FROM tracks WHERE id = 11")
        playlists.follow()
        gone = playlists.get(p)["items"][0]
        self.assertEqual((gone["id"], gone["title"], gone["artist"], gone["duration"]), (None, "Better", "Ada", 250))

    def test_an_error_half_way_leaves_all_as_it_was(self):
        p = self.make(11, 12)["id"]
        with mock.patch.object(playlists, "_order", side_effect=OSError("disk")), self.assertRaises(OSError):
            playlists.change(p, "add", {"track_ids": [21], "after": 1})
        got = playlists.get(p)
        self.assertEqual(([i["id"] for i in got["items"]], got["rev"]), ([11, 12], 1))
        self.assertEqual(playlists.change(p, "add", {"track_ids": [21]})["added"], [3])

    def test_a_backup_has_them(self):
        p = self.make(11, 12)["id"]
        made = backup.make_zip(self.root / "backups", include_library=False, dbs=(self.root / "library.db", self.root / "user.db"))
        import sqlite3
        import zipfile

        with zipfile.ZipFile(made) as z:
            z.extract("user.db", self.root / "out")
        c = sqlite3.connect(self.root / "out/user.db")
        self.assertEqual(c.execute("SELECT playlist, track_path FROM playlist_tracks ORDER BY place").fetchall(), [(p, "1/01.flac"), (p, "1/02.flac")])
        c.close()

    def test_any_order_of_changes_is_that_of_a_plain_list(self):
        rnd = random.Random(5)
        p, model, out = self.make(11, 12, 13)["id"], [1, 2, 3], set()
        nxt = 4
        for _ in range(300):
            what = rnd.choice(("add", "move", "remove", "put_back"))
            after = rnd.choice([0, 999, *model])
            if what == "add" and len(model) < 25:
                new = [nxt, nxt + 1]
                nxt += 2
                at = 0 if after == 0 else model.index(after) + 1 if after in model else len(model)
                model[at:at] = new
                playlists.change(p, "add", {"track_ids": [21, 22], "after": after})
            elif what == "move":
                live = [i for i in model if i not in out]
                items = rnd.sample(live, min(len(live), 3))
                if not items:
                    continue
                rest = [i for i in model if i not in items]
                if after in items:
                    before = [i for i in model[: model.index(after)] if i not in items]
                    at = len(before)
                else:
                    at = 0 if after == 0 else rest.index(after) + 1 if after in rest else len(rest)
                model = [*rest[:at], *items, *rest[at:]]
                playlists.change(p, "move", {"items": items, "after": after})
            elif what in ("remove", "put_back") and model:
                i = rnd.choice(model)
                (out.add if what == "remove" else out.discard)(i)
                playlists.change(p, what, {"items": [i]})
            self.assertEqual(self.lines(p), [i for i in model if i not in out])


class PlayTest(Base):
    def test_what_goes_in_the_queue(self):
        p = self.make(11, 12, 11, 13)["id"]
        self.assertEqual(playlists.to_play(p), ([11, 12, 11, 13], 0))
        self.assertEqual(playlists.to_play(p, 3), ([11, 12, 11, 13], 2), "that line, not the first of the same track")
        self.sql("DELETE FROM tracks WHERE id = 12")
        self.assertEqual((playlists.to_play(p), playlists.to_play(p, 2)), (([11, 11, 13], 0), ([11, 11, 13], 1)), "a file that is gone is left out")
        playlists.change(p, "remove", {"items": [1]})
        self.refused(409, playlists.to_play, p, 1)
        self.sql("DELETE FROM tracks WHERE id = 13")
        self.refused(409, playlists.to_play, p, 4)
        self.sql("DELETE FROM tracks")
        self.refused(409, playlists.to_play, p)
        self.refused(409, playlists.to_play, self.make()["id"])


class RequestTest(Base):
    def setUp(self):
        super().setUp()
        p = mock.patch.object(Handler, "log_request", lambda *a: None)
        p.start()
        self.addCleanup(p.stop)
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.addCleanup(self.httpd.server_close)
        self.addCleanup(self.httpd.shutdown)

    def ask(self, method, path, body=None, **headers):
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        c.request(
            method,
            path,
            None if body is None else json.dumps(body),
            {"Content-Type": "application/json", **{k.replace("_", "-"): v for k, v in headers.items()}},
        )
        r = c.getresponse()
        said, tag = r.read(), r.headers.get("ETag")
        c.close()
        return r.status, json.loads(said) if said else None, tag

    def test_the_way_of_a_playlist(self):
        status, p, _ = self.ask("POST", "/api/playlists", {"name": "Sunday", "track_ids": [11, 12]})
        self.assertEqual((status, p["tracks"]), (200, 2))
        at = f"/api/playlists/{p['id']}"
        self.assertEqual(self.ask("POST", f"{at}/add", {"album_id": 3})[1]["added"], [3, 4, 5])
        status, got, tag = self.ask("GET", at)
        self.assertEqual((status, len(got["items"])), (200, 5))
        self.assertEqual(self.ask("GET", at, If_None_Match=tag)[0], 304, "not sent again")
        self.ask("POST", f"{at}/remove", {"items": [1]})
        self.assertEqual(self.ask("GET", at, If_None_Match=tag)[0], 200)
        self.assertEqual([x["has"] for x in self.ask("GET", "/api/playlists?track=12")[1]["playlists"]], [True])
        self.assertEqual(self.ask("GET", at, X_Wax_Profile=self.sam)[0], 404)
        self.assertEqual(self.ask("GET", "/api/playlists", X_Wax_Profile=self.sam)[1], {"playlists": [], "deleted": 0})
        self.assertEqual(self.ask("POST", f"{at}/delete", {}, X_Wax_Profile=self.sam)[0], 404)
        self.assertEqual(self.ask("POST", f"{at}/delete", {})[0], 200)
        self.assertEqual(self.ask("GET", at)[0], 404)
        self.assertEqual(self.ask("GET", "/api/playlists?deleted=1")[1]["deleted"], 1)

    def test_what_is_refused(self):
        for path in (
            "/api/playlists/short/add",
            f"/api/playlists/{'x' * 16}/burn",
            f"/api/playlists/{'x' * 16}/add",
            f"/api/playlists/{'x' * 16}",
            "/api/playlists/a/b/c",
        ):
            self.assertEqual(self.ask("POST", path, {"track_ids": [11]})[0], 404, path)
        self.assertEqual(self.ask("POST", "/api/playlists", {"name": ""})[0], 400)
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        c.request("POST", "/api/playlists", "[" * 400_000, {"Content-Type": "application/json"})
        self.assertEqual(c.getresponse().status, 400)
        c.close()
        self.assertEqual(self.ask("GET", f"/api/playlists/{'x' * 16}")[0], 404)
        self.assertEqual(self.ask("GET", "/api/playlists?track=abc")[1]["playlists"], [])

    def test_anothers_a_deleted_and_an_invented_one_are_answered_the_same(self):
        with profiles.use(self.sam):
            theirs = self.make(11)["id"]
            gone = self.make(11)["id"]
            playlists.change(gone, "delete", {})
        mine, old = self.make(12)["id"], self.make(12)["id"]
        playlists.change(old, "delete", {})
        body = {"track_ids": [11], "items": [1], "after": 0, "name": "x"}
        for p, but in ((theirs, ()), (gone, ()), ("z" * 32, ()), (old, ("delete", "restore", "purge")), (mine, None)):
            for tag in ({}, {"If_None_Match": "*"}):
                self.assertEqual(self.ask("GET", f"/api/playlists/{p}", **tag)[:2] == (404, {"error": "not found"}), but is not None, p)
            for what in playlists.CHANGES if but is not None else ():
                if what not in but:
                    self.assertEqual(self.ask("POST", f"/api/playlists/{p}/{what}", body)[:2], (404, {"error": "not found"}), (p, what))
                    self.assertEqual(self.ask("POST", f"/api/playlists/{p}/{what}", {})[:2], (404, {"error": "not found"}), "also when it asks nothing right")
        with profiles.use(self.sam):
            self.assertEqual((self.ids(theirs), playlists.listing()["deleted"]), ([11], 1))

    def test_the_rules_that_every_client_follows(self):
        cases = json.loads((Path(__file__).parent.parent / "shared/cases/playlists.json").read_text(encoding="utf-8"))
        number = {"a": 11, "b": 12, "c": 13, "d": 21}
        p = self.ask("POST", "/api/playlists", {"name": "One", "track_ids": [number[t] for t in cases["tracks"]]})[1]
        at, rev = f"/api/playlists/{p['id']}", p["rev"]
        for step in cases["steps"]:
            body = dict(step["with"])
            if "tracks" in body:
                body["track_ids"] = [number[t] for t in body.pop("tracks")]
            with self.subTest(step=step):
                status, said, _ = self.ask("POST", f"{at}/{step['do']}", body)
                self.assertEqual(status, step.get("status", 200))
                if status != 200:
                    continue
                if step["do"] != "purge":
                    self.assertEqual(said["rev"], rev + (not step.get("same")))
                    rev = said["rev"]
                    self.assertEqual((said.get("added"), said["name"]), (step.get("added"), step.get("name", said["name"])))
                page = self.ask("GET", at)
                self.assertEqual([i["item"] for i in page[1]["items"]] if page[0] == 200 else None, step["then"])

    def test_play_shuffle_and_add(self):
        pl = mock.Mock(testing=False)
        pl.tell_other.return_value = None
        pl.times.client.return_value = contextlib.nullcontext()
        pl.play_tracks.return_value = pl.add.return_value = pl.state.return_value = {"queue_length": 3}
        p, empty = self.make(11, 12, 13)["id"], self.make()["id"]
        gone = self.make(11)["id"]
        playlists.change(gone, "delete", {})
        play, add = "/api/player/play", "/api/player/queue/add"
        with mock.patch.object(Handler, "_zone", lambda self: pl):
            for body, asked in (
                ({}, ([11, 12, 13], None, False)),
                ({"item": 2}, ([11, 12, 13], 1, False)),
                ({"shuffle": True}, ([11, 12, 13], None, True)),
                ({"shuffle": True, "item": 3}, ([11, 12, 13], 2, True)),
            ):
                self.assertEqual(self.ask("POST", play, {"playlist": p, **body})[0], 200)
                pl.play_tracks.assert_called_with(*asked)
            self.assertEqual(self.ask("POST", add, {"playlist": p, "where": "next"})[0], 200)
            pl.add.assert_called_with([11, 12, 13], "next")
            pl.reset_mock()
            for path in (play, add):
                for bad in (gone, "z" * 32, "", None, 7, ["x"], {"id": p}):
                    self.assertEqual(self.ask("POST", path, {"playlist": bad})[:2], (404, {"error": "not found"}), (path, bad))
                self.assertEqual(self.ask("POST", path, {"playlist": p}, X_Wax_Profile=self.sam)[:2], (404, {"error": "not found"}), "somebody else's")
                self.assertEqual(self.ask("POST", path, {"playlist": empty})[0], 409)
            self.assertEqual(self.ask("POST", play, {"playlist": p, "item": 9})[0], 409)
            for bad in ("x", "2", True, 2.5, float("inf"), -1, [1]):
                self.assertEqual(self.ask("POST", play, {"playlist": p, "item": bad})[0], 409, bad)
        pl.play_tracks.assert_not_called()
        pl.add.assert_not_called()

    def test_no_place_on_the_disk_in_any_answer(self):
        p = self.make(11, 12)["id"]
        self.sql("DELETE FROM tracks WHERE id = 11")
        for path in (f"/api/playlists/{p}", "/api/playlists", "/api/playlists?track=12"):
            self.assertNotIn(".flac", json.dumps(self.ask("GET", path)[1]))

    def test_a_long_one_goes_in_one_request(self):
        status, p, _ = self.ask("POST", "/api/playlists", {"name": "Long", "track_ids": [10_000_000_001] * 40_000 + [11] * 20_000})
        self.assertEqual((status, p), (409, {"error": playlists._full().args[0]}))
        status, p, _ = self.ask("POST", "/api/playlists", {"name": "Long", "track_ids": [10_000_000_001] * 20_000 + [11] * 20_000})
        self.assertEqual((status, p["tracks"], p["missing"]), (200, 20_000, 20_000))


class RefusalTest(Base):
    """A playlist that is gone for good, and one with nothing to play."""

    def test_one_deleted_too_long_ago_is_not_there_any_more(self):
        p = self.make(11)["id"]
        playlists.change(p, "delete", {})
        self.sql("UPDATE u.playlists SET deleted_at = ? WHERE id = ?", time.time() - playlists.KEEP_DAYS * 86400 - 1, p)
        with database.lock(), self.assertRaises(playlists.NotHere):
            playlists._mine(database.conn(), p, deleted=True)
        with database.lock(), self.assertRaises(playlists.NotHere):
            playlists._mine(database.conn(), p, deleted=None)

    def test_a_deleted_one_is_only_there_to_be_taken_back(self):
        p = self.make(11)["id"]
        with database.lock(), self.assertRaises(playlists.NotHere):
            playlists._mine(database.conn(), p, deleted=True)
        playlists.change(p, "delete", {})
        with self.assertRaises(playlists.NotHere):
            playlists.get(p)

    def test_why_nothing_plays(self):
        empty = self.make()["id"]
        self.refused(409, playlists.to_play, empty)
        p = self.make(11, 12)["id"]
        self.sql("DELETE FROM tracks WHERE id = 12")
        self.assertEqual(playlists.to_play(p, most=1), ([11], 0))
        with self.assertRaisesRegex(playlists.PlaylistError, "nothing comes after it"):
            playlists.to_play(p, self.lines(p)[1])
        with self.assertRaisesRegex(playlists.PlaylistError, "not in the playlist"):
            playlists.to_play(p, 999999)
        with self.assertRaisesRegex(playlists.PlaylistError, "at most"):
            playlists.to_play(p, most=0)
        self.sql("DELETE FROM tracks WHERE id = 11")
        with self.assertRaisesRegex(playlists.PlaylistError, "files of this playlist are gone"):
            playlists.to_play(p)


if __name__ == "__main__":
    unittest.main()
