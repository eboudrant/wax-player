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

from server import albumsets, appearance, config, database, history, player, playlists, profiles, renderers, streammagic, userdata
from server.handler import Handler
from server.upnp.device import UpnpError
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
                if (
                    not any(
                        t in text
                        for t in (
                            "u.likes",
                            "u.plays",
                            "u.listens",
                            "u.playlists",
                            "u.podcast_follows",
                            "u.podcast_places",
                            "u.podcast_heard",
                            "u.podcast_likes",
                            "u.podcast_marks",
                        )
                    )
                    or text.startswith(SCHEMA_CHANGES)
                    or "CREATE TABLE" in text
                ):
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
        self.assertEqual(profiles.all_profiles(), [{"id": "main", "name": "Me", "color": "sand", "can_edit": True, "place": 0}])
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

    def test_play_on_a_queue_that_is_over_makes_it_theirs(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(60)
        with profiles.use("sam"):
            self.pl.seek(20)  # while it plays: still the one who queued it
        self.assertEqual([e.by for e in self.pl.queue], ["main"] * 3)
        self.pl.jump(1)
        self.play_for(80)
        self.pl.stop()
        self.dev.transport = "STOPPED"
        self.pl._poll()
        with profiles.use("sam"), mock.patch.object(self.pl, "_seek_once_playing") as seek:
            self.pl.resume()
        seek.assert_called_once_with(80)  # from where it stopped for the first one
        self.assertEqual([e.by for e in self.pl.queue], ["main", "sam", "sam"])
        self.play_for(30)
        self.assertEqual([r["title"] for r in history.page()["items"]], ["Song 2", "Song 1"])
        with profiles.use("sam"):
            self.assertEqual([(r["title"], r["outcome"]) for r in history.page()["items"]], [("Song 2", "playing")])

    def over(self, start=1, repeat="off"):
        """The first profile's queue of three, its music stopped in the track `start`."""
        self.pl.repeat = repeat
        self.pl.play_tracks([1, 2, 3], start)
        self.play_for(60)
        self.pl.stop()
        self.dev.transport = "STOPPED"
        self.pl._poll()

    def owners(self):
        return [e.by for e in self.pl.queue]

    def test_whatever_the_button_a_queue_that_is_over_is_theirs(self):
        self.over()
        listen = history.page()["items"][0]["id"]
        with profiles.use("sam"):
            self.pl.next()
        self.assertEqual(self.owners(), ["main", "main", "sam"])
        self.over()
        self.pl.position = 0
        with profiles.use("sam"):
            self.pl.previous()
        self.assertEqual(self.owners(), ["sam"] * 3)
        self.over(start=0)
        self.pl.position = 0
        with profiles.use("sam"), mock.patch.object(history, "previous_playable", return_value={"id": listen, "track_id": 2}):
            self.pl.previous()  # before the start of the queue: on into the history
        self.assertEqual(self.owners(), ["sam"] * 4)
        self.over()
        with profiles.use("sam"):
            self.pl.play_history(history.open_listen(1, 0, "Scripted", "sam"))
        self.assertEqual(self.owners(), ["main", "main", "sam", "sam"])

    def test_a_track_picked_while_it_plays_is_theirs_and_what_follows(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(60)
        with profiles.use("sam"):
            self.pl.next()
            self.assertEqual(self.owners(), ["main", "sam", "sam"])
            self.play_for(60)
            self.assertEqual([r["title"] for r in history.page()["items"]], ["Song 2"])
        self.assertEqual([(r["title"], r["outcome"]) for r in history.page()["items"]], [("Song 1", "skipped")])
        with profiles.use("sam"):
            self.pl.position = 0
            self.pl.previous()  # back in music that is theirs
        self.assertEqual(self.owners(), ["sam"] * 3)

    def test_a_track_that_cannot_be_played_is_skipped_by_nobody(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(5)
        with profiles.use("sam"):
            self.pl.next(skipped=True)
            self.assertEqual(self.owners(), ["main"] * 3)
            self.dev.error = "This track could not be played"  # as a client says it, before it skips
            self.pl.next()
        self.assertEqual(self.owners(), ["main"] * 3)

    def test_when_several_people_queued_each_keeps_their_own(self):
        self.pl.play_tracks([1, 2], 0)
        with profiles.use("sam"):
            self.pl.add([3], "end")
        self.play_for(60)
        with profiles.use("sam"):
            self.pl.next()
            self.assertEqual(self.owners(), ["main", "main", "sam"])
        self.pl.jump(2)
        self.assertEqual(self.owners(), ["main", "main", "sam"])
        self.pl.play_tracks([1, 2], 0)
        with profiles.use("sam"):
            self.pl.add([3], "next")
        self.play_for(10)
        with profiles.use("sam"):
            self.pl.jump(2)  # past their own one
        self.assertEqual(self.owners(), ["main", "sam", "main"])

    def test_a_picked_track_the_device_refuses_stays_and_goes_on_counting(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(30)
        with profiles.use("sam"), mock.patch.object(self.dev, "call", side_effect=player.UpnpError("no")), self.assertRaises(player.UpnpError):
            self.pl.next()
        self.assertEqual(self.owners(), ["main"] * 3)
        self.play_for(60)
        self.assertEqual(len(history.page()["items"]), 1)

    def test_a_queue_that_repeats_is_theirs_from_its_start(self):
        for repeat, owners in (("all", ["sam"] * 3), ("off", ["main", "sam", "sam"])):
            with self.subTest(repeat=repeat), mock.patch.object(self.pl, "_seek_once_playing"):
                self.over(repeat=repeat)
                with profiles.use("sam"):
                    self.pl.resume()
                self.assertEqual(self.owners(), owners)

    def test_a_play_the_device_refuses_leaves_the_queue_to_whom_it_was(self):
        self.over()
        refused = mock.patch.object(self.dev, "call", side_effect=UpnpError("refused"))
        self.pl.position = 0
        for button in (self.pl.resume, self.pl.next, self.pl.previous, lambda: self.pl.jump(0)):
            with profiles.use("sam"), refused, self.assertRaises(UpnpError):
                button()
            self.assertEqual(self.owners(), ["main"] * 3)
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(5)
        self.pause_for(player.PAUSE_ENDS_LISTEN + 5)
        with profiles.use("sam"), refused, self.assertRaises(UpnpError):
            self.pl.resume()
        self.assertEqual(self.owners(), ["main"] * 3)

    def pause_for(self, seconds):
        self.dev.transport = "PAUSED_PLAYBACK"
        self.pl._poll()
        self.clock += seconds
        self.pl._poll()

    def test_a_short_pause_keeps_the_person_a_long_one_does_not(self):
        self.pl.play_tracks([1, 2], 0)
        self.play_for(110)  # counted as a play of the first profile
        self.pause_for(60)
        with profiles.use("sam"):
            self.pl.resume()
        self.assertEqual([e.by for e in self.pl.queue], ["main", "main"])
        self.play_for(5)
        self.pause_for(player.PAUSE_ENDS_LISTEN + 5)
        with profiles.use("sam"):
            self.pl.resume()
        self.assertEqual([e.by for e in self.pl.queue], ["sam", "sam"])
        self.play_for(30)
        with profiles.use("sam"):
            self.assertEqual([r["outcome"] for r in history.page()["items"]], ["playing"])
            self.assertEqual(userdata.stats()["totals"]["plays"], 0, "what the first one heard of it does not count for Sam")
        self.assertEqual(userdata.stats()["totals"]["plays"], 1)

    def test_incognito_is_each_persons(self):
        self.pl.play_tracks([1], 0)
        with profiles.use("sam"):
            self.pl.add([2])
            self.assertTrue(self.pl.set_incognito(True)["incognito"])
        self.assertFalse(self.pl.state()["incognito"])
        self.play_for(30)  # Sam's incognito does not end or hide what the first profile plays
        self.assertEqual([r["outcome"] for r in history.page()["items"]], ["playing"])
        self.pl.next()
        self.play_for(150)
        with profiles.use("sam"):
            self.assertEqual(history.page()["items"], [])
            self.pl.set_incognito(False)
        saved = renderers.load_settings()
        self.assertEqual((saved.get("incognito"), saved["incognito_profiles"]), (None, {"sam": False}))

    def test_what_somebody_chooses_while_another_profile_is_removed_stays(self):
        gone, real, others = profiles.add("Gone"), renderers.load_settings, []
        profiles.keep("incognito", False, gone)

        def load():
            saved = real()
            if not others:  # read by `remove`, and not written yet
                others.append(threading.Thread(target=profiles.keep, args=("incognito", True, "sam")))
                others[0].start()
                others[0].join(0.3)
            return saved

        with mock.patch.object(renderers, "load_settings", load):
            profiles.remove(gone)
            others[0].join()
        self.assertEqual(renderers.load_settings()["incognito_profiles"], {"sam": True})

    def test_the_state_says_who_it_is_about_and_who_it_counts_for(self):
        with profiles.use("sam"):
            self.pl.play_tracks([1, 2], 0)
        s = self.pl.state()
        self.assertEqual((s["profile"], s["by"]), ("main", "sam"))
        self.assertEqual([i["by"] for i in self.pl.queue_view()["items"]], ["sam", "sam"])
        with profiles.use("sam"):
            self.assertEqual(self.pl.state()["profile"], "sam")

    def test_what_a_removed_profile_queued_counts_for_the_first_one(self):
        kim = profiles.add("Kim")
        with profiles.use(kim):
            self.pl.play_tracks([1], 0)
        profiles.remove(kim)
        self.play_for(110)
        self.assertEqual([r["title"] for r in history.page()["items"]], ["Song 1"])
        self.assertEqual(userdata.stats()["totals"]["plays"], 1)
        with profiles.use(kim):  # a page that is still open: told that it is somebody else's now
            self.assertEqual(self.pl.state()["profile"], "main")


class PeopleTest(Library):
    def names(self):
        return [p["name"] for p in profiles.public()]

    def shown(self):
        """As a page shows them."""
        return [p["name"] for p in sorted(profiles.public(), key=lambda p: p["place"] or 99)]

    def refused(self, status, do, *args):
        with self.assertRaises(profiles.ProfileError) as e:
            do(*args)
        self.assertEqual(e.exception.status, status)

    def test_each_change_of_them_is_counted(self):
        """For the open connections (server/news.py)."""
        n = profiles.changes
        kim = profiles.add("Kim")
        self.assertEqual(profiles.changes, n + 1)
        profiles.change(kim, {"color": "leaf"})
        self.assertEqual(profiles.changes, n + 2)
        profiles.remove(kim)
        self.assertEqual(profiles.changes, n + 3)
        with self.assertRaises(profiles.ProfileError):
            profiles.change(kim, {"name": "Lee"})
        self.assertEqual(profiles.changes, n + 3)

    def test_made_and_renamed_nothing_moves(self):
        userdata.set_like("album", 1, True)
        kim = profiles.add("  Kim \n Lee ", "sky")
        with profiles.use(kim):
            self.assertFalse(database.get_album(1)["liked"])
            userdata.set_like("album", 1, True)
        profiles.change(kim, {"name": "Kim"})
        profiles.change("main", {"name": "Robin", "color": "leaf"})
        self.assertEqual(self.names(), ["Robin", "Sam", "Kim"])
        self.assertEqual(profiles.public()[2], {"id": kim, "name": "Kim", "color": "sky", "admin": False, "place": 0})
        for who in ("main", kim):
            with profiles.use(who):
                self.assertTrue(database.get_album(1)["liked"])
        database.connect(Path(self.tmp.name) / "library.db", Path(self.tmp.name) / "user.db")  # and after a restart
        self.assertEqual(self.names(), ["Robin", "Sam", "Kim"])
        self.assertTrue(profiles.exists(kim))

    def test_names_and_colours(self):
        for name in ("", "   ", None, 5, "x" * 31):
            self.refused(400, profiles.add, name)
        self.refused(409, profiles.add, "SAM")
        self.refused(400, profiles.add, "Kim", "url(evil)")
        self.refused(409, profiles.change, "main", {"name": "Sam"})
        self.refused(404, profiles.change, "nobody", {"name": "Kim"})
        profiles.change("sam", {"name": "sam"})  # its own name, written otherwise
        colors = [p["color"] for p in profiles.public()]
        profiles.add("Kim")
        self.assertNotIn(profiles.public()[2]["color"], colors)
        while len(profiles.public()) < profiles.MOST:
            profiles.add(f"Guest {len(profiles.public())}")
        self.refused(409, profiles.add, "One more")

    def test_their_order(self):
        """On the screen only: the first one goes on being who a request without a profile is about."""
        kim = profiles.add("Kim")
        colors = {p["id"]: p["color"] for p in profiles.public()}
        n = profiles.changes
        profiles.order([kim, "main", "sam"])
        self.assertEqual((self.shown(), profiles.changes), (["Kim", "Me", "Sam"], n + 1))
        self.assertEqual(self.names(), ["Me", "Sam", "Kim"], "clients in use take the first of the list for main")
        self.assertEqual({p["id"]: p["color"] for p in profiles.public()}, colors, "no colour of its own: it keeps the one it was shown in")
        profiles.order([kim, "main", "sam"])
        self.assertEqual(profiles.changes, n + 1, "nothing new")
        self.assertEqual((profiles.chosen(""), profiles.chosen("nobody")), ("main", "main"))
        lee = profiles.add("Lee")
        self.assertEqual(self.shown(), ["Kim", "Me", "Sam", "Lee"], "a new one comes last")
        for ids in ([kim, "main", "sam"], [kim, "main", "sam", lee, lee], [kim, "main", "sam", "nobody"], []):
            self.refused(409, profiles.order, ids)
        for ids in (None, "main", {"main": 1}, [1, 2, 3, 4], [["main"]]):
            self.refused(400, profiles.order, ids)
        profiles.remove(kim)
        profiles.change("main", {"name": "Robin"})
        database.connect(Path(self.tmp.name) / "library.db", Path(self.tmp.name) / "user.db")  # and after a restart
        self.assertEqual(self.shown(), ["Robin", "Sam", "Lee"])
        profiles.order([lee, "sam", "main"])
        self.assertEqual(self.shown(), ["Lee", "Sam", "Robin"])

    def test_a_table_of_before_the_order_and_a_version_that_knows_none(self):
        c = database.conn()
        c.execute("ALTER TABLE u.profiles DROP COLUMN place")
        profiles.setup(c)
        self.assertEqual(self.shown(), ["Me", "Sam"])
        profiles.order(["sam", "main"])
        c.execute("INSERT INTO u.profiles (id, name, color, can_edit, created) VALUES ('kim', 'Kim', '', 0, 1)")  # as versions before it write
        profiles.setup(c)
        self.assertEqual(self.shown(), ["Sam", "Me", "Kim"])

    def test_only_an_empty_one_goes(self):
        self.refused(409, profiles.remove, "main")
        for sql in (
            "INSERT INTO u.likes (profile, kind, key, created) VALUES ('sam', 'track', 'A/01.flac', 1)",
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, profile) VALUES ('p', 'k', 't', 'a', 'b', 9, 1, 'sam')",
        ):
            database.conn().execute(sql)
            self.refused(409, profiles.remove, "sam")
            database.conn().execute("DELETE FROM u.likes /* every profile */")
            database.conn().execute("DELETE FROM u.plays /* every profile */")
        with profiles.use("sam"):
            kept = playlists.create({"name": "Mine"})["id"]
            playlists.change(kept, "delete", {})
        self.refused(409, profiles.remove, "sam")  # it can still come back
        database.conn().execute("UPDATE u.playlists /* every profile */ SET deleted_at = 1")
        playlists.tidy(database.conn())
        profiles.keep("incognito", True, "sam")
        profiles.keep("theme", "pixel", "main")
        profiles.remove("sam")
        self.assertEqual(self.names(), ["Me"])
        self.assertEqual(profiles.chosen("sam"), "main")
        self.assertEqual(renderers.load_settings(), {"incognito_profiles": {}, "theme": "pixel"})

    def test_what_a_request_writes_after_its_profile_is_removed_is_the_first_ones(self):
        kim = profiles.add("Kim")
        with profiles.use(kim):  # the request had begun
            profiles.remove(kim)
            userdata.set_like("track", 1, True)
        listen = history.open_listen(1, 0, "Scripted", kim)
        userdata.record_play(1, "Scripted", kim, listen)
        for table in ("likes", "listens", "plays"):
            with self.subTest(table):
                self.assertEqual(database.query(f"SELECT profile FROM u.{table}  /* every profile */"), [{"profile": "main"}])  # noqa: S608

    def test_a_theme_each(self):
        appearance.set_theme("graphite")
        with profiles.use("sam"):
            self.assertEqual(appearance.theme(), "graphite", "none chosen: the first profile's")
            appearance.choose({"theme": "pixel", "meters": "light"})
            self.assertEqual((appearance.theme(), appearance.meters()), ("pixel", "light"))
        self.assertEqual((appearance.theme(), appearance.meters()), ("graphite", "dark"))
        self.assertEqual(renderers.load_settings()["theme"], "graphite", "where versions before profiles read it")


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

    def ask(self, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        r = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json", **(headers or {})})
        try:
            with urllib.request.urlopen(r) as answer:
                return answer.status, json.loads(answer.read())
        except urllib.error.HTTPError as e:
            with e:
                return e.code, json.loads(e.read())

    def test_the_api(self):
        status, made = self.ask("/api/profiles", {"name": "Kim", "color": "rose"})
        kim = made["made"]
        self.assertEqual((status, made["profiles"][-1]), (200, {"id": kim, "name": "Kim", "color": "rose", "admin": False, "place": 0, "empty": True}))
        s = self.ask("/api/status", headers={"X-Wax-Profile": kim})[1]
        self.assertEqual((s["profile"], [p["name"] for p in s["profiles"]]), (kim, ["Me", "Sam", "Kim"]))
        self.assertEqual(self.ask(f"/api/profiles/{kim}", {"name": "Alex"})[1]["profiles"][-1]["name"], "Alex")
        self.assertEqual(self.ask("/api/profiles", {"name": "alex"})[0], 409)
        self.assertEqual(self.ask("/api/profiles", {})[0], 400)
        self.assertEqual(self.ask("/api/profiles/nobody", {"name": "x"})[0], 404)
        status, answer = self.ask("/api/profiles/order", {"ids": ["sam", kim, "main"]})
        self.assertEqual(status, 200)
        for said in (answer, self.ask("/api/profiles")[1], self.ask("/api/status")[1]):
            self.assertEqual([(p["id"], p["place"]) for p in said["profiles"]], [("main", 3), ("sam", 1), (kim, 2)], "main first, whatever the order")
        self.assertEqual(self.ask("/api/profiles/order", {"ids": ["sam"]})[0], 409)
        self.assertEqual(self.ask("/api/profiles/order", {"ids": ["main", "sam", kim]})[0], 200)
        self.assertEqual(self.ask(f"/api/profiles/{kim}/remove", {}, {"CF-Connecting-IP": "203.0.113.9"})[0], 403)
        self.ask("/api/like", {"kind": "track", "id": 1, "liked": True}, {"X-Wax-Profile": kim})
        self.assertEqual(self.ask(f"/api/profiles/{kim}/remove", {})[0], 409)
        self.ask("/api/like", {"kind": "track", "id": 1, "liked": False}, {"X-Wax-Profile": kim})
        self.assertEqual([p["name"] for p in self.ask(f"/api/profiles/{kim}/remove", {})[1]["profiles"]], ["Me", "Sam"])
        self.assertEqual(self.ask("/api/status", headers={"X-Wax-Profile": kim})[1]["profile"], "main", "the page asks again")


class RulesTest(Library):
    """What is refused leaves the people of the house as they were."""

    def names(self):
        return [(p["name"], p["color"], p["admin"]) for p in profiles.public()]

    def refused(self, status, call, *a, **k):
        before = self.names()
        with self.assertRaises(profiles.ProfileError) as e:
            call(*a, **k)
        self.assertEqual((e.exception.status, self.names()), (status, before))

    def test_what_is_no_name_colour_or_admin(self):
        for bad in (None, 5, "", "  \n ", "x" * (profiles.NAME_LENGTH + 1)):
            self.refused(400, profiles.add, bad)
            self.refused(400, profiles.change, "sam", {"name": bad})
        self.refused(409, profiles.add, "SAM")
        self.refused(400, profiles.add, "Kim", color="plaid")
        self.refused(400, profiles.change, "sam", {"color": "plaid"})
        self.refused(400, profiles.change, "sam", {"admin": "yes"})

    def test_a_change_of_one_thing_leaves_the_others(self):
        profiles.change("sam", {"name": "  Sam   S "})
        profiles.change("sam", {"color": profiles.COLORS[3], "admin": True})
        self.assertIn(("Sam S", profiles.COLORS[3], True), self.names())
        self.assertTrue(profiles.is_admin("sam"))
        profiles.change("sam", {"admin": False})
        self.assertFalse(profiles.is_admin("sam"))
        profiles.change("sam", {"name": "Sam S"})  # its own name is not taken

    def test_there_are_only_so_many(self):
        with mock.patch.object(profiles, "MOST", 2):
            self.refused(409, profiles.add, "Kim")

    def test_one_admin_stays_and_the_first_profile_too(self):
        self.refused(409, profiles.change, profiles.MAIN, {"admin": False})
        self.refused(409, profiles.remove, profiles.MAIN)
        self.refused(404, profiles.remove, "nobody")
        self.refused(404, profiles.change, "nobody", {"name": "x"})
        profiles.change("sam", {"admin": True})
        profiles.change(profiles.MAIN, {"admin": False})
        self.refused(409, profiles.remove, "sam")

    def test_one_with_something_in_it_stays_and_an_empty_one_goes_with_its_settings(self):
        with profiles.use("sam"):
            userdata.set_like("album", 1, True)
        self.refused(409, profiles.remove, "sam")
        kim = profiles.add("Kim")
        key, kept = next(iter(profiles.PERSONAL.items()))
        profiles.keep(key, "a", kim)
        profiles.keep(key, "b", "sam")
        profiles.keep(key, "c", profiles.MAIN)
        self.assertEqual(renderers.load_settings()[kept], {kim: "a", "sam": "b"})
        profiles.remove(kim)
        self.assertEqual((renderers.load_settings()[kept], renderers.load_settings()[key]), ({"sam": "b"}, "c"))
        self.assertFalse(profiles.exists(kim))

    def test_a_start_that_fails_half_way_leaves_the_file_as_it_was(self):
        c = database.conn()
        c.execute("PRAGMA u.user_version = 0")
        with mock.patch.object(profiles, "_migrate", side_effect=ValueError("odd")), self.assertRaises(ValueError):
            profiles.setup(c)
        self.assertFalse(c.in_transaction)
        self.assertEqual(c.execute("PRAGMA u.user_version").fetchone()[0], 0)
        profiles.setup(c)  # the columns are there already: nothing is added twice
        self.assertEqual(c.execute("PRAGMA u.user_version").fetchone()[0], profiles.VERSION)


if __name__ == "__main__":
    unittest.main()
