"""Profiles (server/profiles.py): the one migration of user.db, each profile's likes, plays and listens apart, shared tags
that remember who added them, queue entries that know who put them there, and the profile a request is about."""

import ast
import http.server
import json
import sqlite3
import tempfile
import threading
import unittest
import urllib.request
from pathlib import Path
from unittest import mock

from server import albumsets, config, database, history, player, profiles, renderers, streammagic, userdata
from server.handler import Handler
from tests.test_player_logic import ScriptedRenderer

SERVER = Path(__file__).resolve().parent.parent / "server"
SCHEMA_CHANGES = ("CREATE", "ALTER TABLE", "DROP TABLE")  # the migration and the schemas: no rows read or written

# user.db as version 0.9 left it: the tables of before profiles, the old plays already copied into the history
OLD_USER_DB = """
CREATE TABLE album_tags (album_key TEXT NOT NULL, tag TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY (album_key, tag));
CREATE TABLE likes (kind TEXT NOT NULL CHECK (kind IN ('album', 'track')), key TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY (kind, key));
CREATE TABLE plays (id INTEGER PRIMARY KEY, track_path TEXT NOT NULL, album_key TEXT NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL,
    album TEXT NOT NULL, duration REAL NOT NULL, played_at REAL NOT NULL, renderer TEXT NOT NULL DEFAULT '');
INSERT INTO album_tags VALUES ('A\x1fa', 'late night', 5);
INSERT INTO likes VALUES ('album', 'A\x1fa', 1), ('track', 'A/01.flac', 2);
INSERT INTO plays VALUES (1, 'A/01.flac', 'A\x1fa', 'Song 1', 'Artist', 'Album', 200, 100, 'Living room');
PRAGMA user_version = 1;
"""


def _sql_texts(tree: ast.AST) -> list[tuple[int, str]]:
    """Every string of the code (adjacent literals are one string; an f-string's literal parts), docstrings left out."""
    docstrings = set()
    for node in ast.walk(tree):
        body = getattr(node, "body", None)
        if isinstance(body, list) and body and isinstance(body[0], ast.Expr) and isinstance(body[0].value, ast.Constant):
            docstrings.add(id(body[0].value))
    texts = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and isinstance(node.value, str) and id(node) not in docstrings:
            texts.append((node.lineno, node.value))
        elif isinstance(node, ast.JoinedStr):
            texts.append((node.lineno, "".join(v.value for v in node.values if isinstance(v, ast.Constant))))
    return texts


class EveryQueryNamesTheProfileTest(unittest.TestCase):
    def test_sql_on_likes_plays_and_listens_names_the_profile(self):
        """A query that forgets the profile mixes people up: each one names it (wax_profile(), a profile column, or
        /* every profile */ when it is meant for all). Schema changes are the exception."""
        missing = []
        for f in sorted(SERVER.rglob("*.py")):
            for line, text in _sql_texts(ast.parse(f.read_text(encoding="utf-8"))):
                if not any(t in text for t in ("u.likes", "u.plays", "u.listens")) or text.startswith(SCHEMA_CHANGES) or "CREATE TABLE" in text:
                    continue
                if "profile" not in text:
                    missing.append(f"{f.relative_to(SERVER.parent)}:{line}: {text[:90]}")
        self.assertEqual(missing, [])


class MigrationTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        c = sqlite3.connect(self.root / "user.db")
        c.executescript(OLD_USER_DB)
        c.close()

    def tearDown(self):
        database.conn().close()
        database._conn = None
        profiles._known = {profiles.MAIN}
        self.tmp.cleanup()

    def user_db(self, sql, args=()):
        c = sqlite3.connect(self.root / "user.db")
        try:
            return c.execute(sql, args).fetchall()
        finally:
            c.close()

    def test_everything_of_before_becomes_the_first_profiles(self):
        database.connect(self.root / "library.db", self.root / "user.db")
        self.assertEqual(self.user_db("PRAGMA user_version"), [(2,)])
        self.assertEqual(
            self.user_db("SELECT profile, kind, key, created FROM likes ORDER BY created"), [("main", "album", "A\x1fa", 1), ("main", "track", "A/01.flac", 2)]
        )
        self.assertEqual(self.user_db("SELECT profile, listen_id FROM plays"), [("main", None)])
        self.assertEqual(self.user_db("SELECT tag, created, added_by FROM album_tags"), [("late night", 5, "main")])
        pk = [r[1] for r in sorted(self.user_db("PRAGMA table_info(likes)"), key=lambda r: r[5]) if r[5]]
        self.assertEqual(pk, ["profile", "kind", "key"])  # one like of each album per person
        self.assertEqual(profiles.all_profiles(), [{"id": "main", "name": "Me", "color": "", "can_edit": True}])
        self.assertEqual(self.user_db("PRAGMA integrity_check"), [("ok",)])

    def test_it_runs_once(self):
        database.connect(self.root / "library.db", self.root / "user.db")
        before = self.user_db("SELECT * FROM likes ORDER BY key")
        database.connect(self.root / "library.db", self.root / "user.db")
        self.assertEqual(self.user_db("SELECT * FROM likes ORDER BY key"), before)
        self.assertEqual(self.user_db("SELECT COUNT(*) FROM profiles"), [(1,)])

    def test_stopped_half_way_the_file_is_as_it_was(self):
        real = profiles._migrate

        def half(c):
            c.execute("ALTER TABLE u.plays ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
            raise OSError("power cut")

        with mock.patch.object(profiles, "_migrate", half), self.assertRaises(OSError):
            database.connect(self.root / "library.db", self.root / "user.db")
        database.conn().close()
        database._conn = None
        self.assertEqual(self.user_db("PRAGMA user_version"), [(1,)])
        self.assertEqual([r[1] for r in self.user_db("PRAGMA table_info(plays)")][-1], "renderer")
        self.assertEqual([r[1] for r in self.user_db("PRAGMA table_info(likes)")], ["kind", "key", "created"])
        self.assertIs(profiles._migrate, real)
        database.connect(self.root / "library.db", self.root / "user.db")  # the next start does it all
        self.assertEqual(self.user_db("PRAGMA user_version"), [(2,)])

    def test_the_older_version_can_still_write(self):
        """0.9 writes rows without naming anyone: they are the first profile's."""
        database.connect(self.root / "library.db", self.root / "user.db")
        c = sqlite3.connect(self.root / "user.db")
        c.execute("INSERT OR IGNORE INTO likes (kind, key, created) VALUES ('track', 'A/02.flac', 3)")
        c.execute("INSERT INTO plays (track_path, album_key, title, artist, album, duration, played_at) VALUES ('A/02.flac', 'k', 't', 'a', 'b', 9, 1)")
        c.execute("DELETE FROM album_tags WHERE album_key = 'A\x1fa'")
        c.execute("INSERT INTO album_tags (album_key, tag, created) VALUES ('A\x1fa', 'calm', 6)")
        c.commit()
        c.close()
        self.assertEqual(self.user_db("SELECT profile FROM likes WHERE key = 'A/02.flac'"), [("main",)])
        self.assertEqual(self.user_db("SELECT profile FROM plays WHERE track_path = 'A/02.flac'"), [("main",)])
        self.assertEqual(self.user_db("SELECT added_by FROM album_tags"), [("main",)])

    def test_a_new_install(self):
        (self.root / "user.db").unlink()
        database.connect(self.root / "library.db", self.root / "user.db")
        self.assertEqual(self.user_db("PRAGMA user_version"), [(2,)])
        self.assertIn("profile", [r[1] for r in self.user_db("PRAGMA table_info(listens)")])


class Library(unittest.TestCase):
    """One album of three tracks, the first profile and Sam's."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE = "127.0.0.1", root / "settings.json"
        player.POLL_SECONDS = 3600
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2, 3):
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, codec, sample_rate, bits)"
                " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1, 'flac', 44100, 16)",
                (n, f"A/0{n}.flac", f"Song {n}", n),
            )
        c.execute("INSERT INTO u.profiles (id, name, created) VALUES ('sam', 'Sam', 1)")
        c.commit()
        profiles._reload(c)

    def tearDown(self):
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS = self.saved
        profiles._known = {profiles.MAIN}
        self.tmp.cleanup()


class ApartTest(Library):
    def test_likes(self):
        userdata.set_like("album", 1, True)
        with profiles.use("sam"):
            self.assertFalse(database.get_album(1)["liked"])
            userdata.set_like("track", 2, True)
            userdata.set_like("album", 1, True)
            userdata.set_like("album", 1, False)
            self.assertEqual([t["id"] for t in userdata.liked_tracks()], [2])
        self.assertTrue(database.get_album(1)["liked"])  # Sam's unlike left the first profile's like
        self.assertEqual(userdata.liked_tracks(), [])
        self.assertEqual([t["liked"] for t in database.get_album(1)["tracks"]], [0, 0, 0])

    def test_plays_listens_and_stats(self):
        userdata.record_play(1, "Kitchen", "sam")
        listen = history.open_listen(2, 0, "Kitchen", "sam")
        history.update_listen(listen, 120, 120, True, "stopped")
        self.assertEqual(database.get_album(1)["plays"], 0)
        self.assertEqual(history.page()["items"], [])
        self.assertEqual(history.resume_point(2), 0.0)
        self.assertEqual(userdata.stats()["totals"]["plays"], 0)
        with profiles.use("sam"):
            self.assertEqual(database.get_album(1)["plays"], 1)
            self.assertEqual([r["title"] for r in history.page()["items"]], ["Song 2"])
            self.assertEqual(userdata.stats()["totals"]["plays"], 1)
            self.assertEqual(database.list_tracks(sort="plays", desc=True)["tracks"][0]["plays"], 1)
        self.assertEqual(history.resume_point(2, "sam"), 120)

    def test_the_size_limit_is_for_each_profile(self):
        for _ in range(5):
            history.open_listen(1, 0, "", profiles.MAIN)
        history.open_listen(1, 0, "", "sam")
        with mock.patch.object(history, "ROW_BYTES", 1_000_000 / 2), mock.patch.object(history, "limit_mb", return_value=1):
            self.assertEqual(history.prune(), 3)  # two kept for each: Sam's one listen is not pushed out
        self.assertEqual(
            database.query("SELECT profile, COUNT(*) AS n FROM u.listens GROUP BY profile ORDER BY profile"),
            [{"profile": "main", "n": 2}, {"profile": "sam", "n": 1}],
        )

    def test_tags_are_shared_and_remember_who_added_them(self):
        userdata.set_album_tags(1, ["late night"])
        with profiles.use("sam"):
            userdata.set_album_tags(1, ["late night", "road trip"])
        self.assertEqual(database.get_album(1)["tags"], ["late night", "road trip"])
        rows = database.query("SELECT tag, added_by FROM u.album_tags ORDER BY tag")
        self.assertEqual(rows, [{"tag": "late night", "added_by": "main"}, {"tag": "road trip", "added_by": "sam"}])

    def test_a_group_of_discs_is_liked_by_each_person_who_liked_a_disc(self):
        c = database.conn()
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('sam', 'album', 'D2', 1)")
        c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES ('D2', 'calm', 1, 'sam')")
        inherited = albumsets._take_in(c, "s1", ["D1", "D2"], {"liked": True})  # liked before profiles: the first profile
        key = albumsets.set_key("s1")
        self.assertEqual(inherited["liked"], ["main", "sam"])
        self.assertEqual(albumsets._likers(c, key), {"sam"})
        self.assertEqual(c.execute("SELECT added_by FROM u.album_tags WHERE album_key = ?", (key,)).fetchall()[0][0], "sam")
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('main', 'album', ?, 1)", (key,))
        albumsets._give_back(c, "s1", ["D1"], {"liked": ["sam"]})  # the first profile liked the group itself: its discs get the like
        self.assertEqual(albumsets._likers(c, "D1"), {"main"})


class QueueTest(Library):
    def setUp(self):
        super().setUp()
        self.dev = ScriptedRenderer()
        streammagic._known[self.dev.udn] = False
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"}
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)
        self.clock = 1_000_000.0
        patcher = mock.patch("time.time", side_effect=lambda: self.clock)
        patcher.start()
        self.addCleanup(patcher.stop)

    def tearDown(self):
        with renderers._lock:
            renderers._devices.pop(self.dev.udn, None)
        super().tearDown()

    def play_for(self, seconds):
        for i in range(seconds):
            self.clock += 1
            self.dev.transport, self.dev.rel, self.dev.dur = "PLAYING", i + 1, 200
            self.pl._poll()

    def test_a_track_counts_for_the_one_who_queued_it(self):
        self.pl.play_tracks([1], 0)
        with profiles.use("sam"):
            self.pl.add([2])
        self.assertEqual([e.by for e in self.pl.queue], ["main", "sam"])
        self.play_for(110)
        self.pl.next()
        self.play_for(110)
        rows = database.query(
            "SELECT l.title, l.profile, p.profile AS play_profile, p.listen_id = l.id AS linked"
            " FROM u.listens l JOIN u.plays p ON p.track_path = l.track_path ORDER BY l.id"
        )
        self.assertEqual(
            rows,
            [
                {"title": "Song 1", "profile": "main", "play_profile": "main", "linked": 1},
                {"title": "Song 2", "profile": "sam", "play_profile": "sam", "linked": 1},
            ],
        )

    def test_the_queue_file_keeps_who_queued_what(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "queue.json"
            self.pl.queue_file = f
            self.pl.play_tracks([1], 0)
            with profiles.use("sam"):
                self.pl.add([2, 3])
            self.pl._save_queue()
            self.assertEqual(json.loads(f.read_text())["by"], ["main", "sam", "sam"])
            again = player.Player(queue_file=f, poll=False)
            self.assertEqual([e.by for e in again.queue], ["main", "sam", "sam"])
            saved = json.loads(f.read_text())
            saved["by"] = ["main", "gone", "sam"]  # a profile deleted since
            f.write_text(json.dumps(saved))
            self.assertEqual([e.by for e in player.Player(queue_file=f, poll=False).queue], ["main", "main", "sam"])
            del saved["by"]  # a queue file from before profiles
            f.write_text(json.dumps(saved))
            self.assertEqual([e.by for e in player.Player(queue_file=f, poll=False).queue], ["main", "main", "main"])


class RequestTest(Library):
    def setUp(self):
        super().setUp()
        userdata.set_like("album", 1, True)
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.base = f"http://127.0.0.1:{self.httpd.server_address[1]}"
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        super().tearDown()

    def liked(self, headers=None, query=""):
        with urllib.request.urlopen(urllib.request.Request(f"{self.base}/api/albums/1{query}", headers=headers or {})) as r:
            return json.loads(r.read())["liked"]

    def test_the_page_chooses_the_profile(self):
        self.assertTrue(self.liked())  # none: the first profile
        self.assertFalse(self.liked({"X-Wax-Profile": "sam"}))
        self.assertFalse(self.liked(query="?profile=sam"))
        self.assertTrue(self.liked({"X-Wax-Profile": "nobody"}))  # not a profile: the first one
        self.assertEqual(profiles.current(), profiles.MAIN)  # nothing left behind for code outside a request


if __name__ == "__main__":
    unittest.main()
