"""What the server keeps for what a client tells it late: when a like or a tag was last changed, a moved album's old names, and a history that
goes by the time of the listen. And a user.db from before all that, which must come through with nothing lost."""

import sqlite3
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import test_player_logic as logic

from server import browser, database, history, player, profiles, renderers, spelling, streammagic, userdata

NEW_TABLES = ("last_changes", "old_names")


def key(a) -> str:
    return f"F{a}\x1falbum {a}"


class Home(unittest.TestCase):
    """Three albums of three tracks, and a clock that the test sets."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.now = 1_790_000_000.0
        for p in (mock.patch.object(renderers, "SETTINGS_FILE", self.root / "settings.json"), mock.patch.object(time, "time", lambda: self.now)):
            p.start()
            self.addCleanup(p.stop)
        self.addCleanup(setattr, profiles, "_known", {profiles.MAIN})
        c = self.open()
        for a in (1, 2, 3):
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', ?)", (a, key(a), f"Album {a}", f"F{a}"))
            for t in (1, 2, 3):
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, home_key)"
                    " VALUES (?, ?, ?, 0, 0, ?, 'Artist', ?, ?, 200, ?, ?)",
                    (a * 10 + t, f"F{a}/0{t}.flac", f"F{a}", f"Song {a}{t}", f"Album {a}", t, a, key(a)),
                )
        c.commit()

    def open(self):
        return database.connect(self.root / "library.db", self.root / "user.db")

    def listen(self, track, position=0.0, heard=100.0, who="main", outcome="stopped"):
        n = history.open_listen(track, position, "", who)
        self.now += heard
        history.update_listen(n, position + heard, heard, True, outcome)
        return n

    def late(self, track, began, position=100.0):
        """A listen that began at `began` and is written now."""
        n = self.listen(track, 0, 0)
        c = database.conn()
        c.execute(
            "UPDATE u.listens /* every profile */ SET began = ?, started_at = ?, ended_at = ?, position = ? WHERE id = ?",
            (began, began, began + 100, position, n),
        )
        c.commit()
        return n

    def ids(self):
        return [i["id"] for i in history.page()["items"]]

    def changes(self):
        return {(r["what"], r["profile"], r["key"], r["tag"]): r["at"] for r in database.query("SELECT * FROM u.last_changes")}

    def old_names(self):
        return {(r["kind"], r["old"], r["new"]) for r in database.query("SELECT * FROM u.old_names")}


class OlderFileTest(Home):
    def file(self) -> dict:
        c = sqlite3.connect(self.root / "user.db")
        try:
            tables = [r[0] for r in c.execute("SELECT name FROM sqlite_master WHERE type = 'table'")]
            out = {}
            for t in tables:
                cur = c.execute(f'SELECT * FROM "{t}"')  # noqa: S608
                out[t] = [dict(zip([d[0] for d in cur.description], r, strict=True)) for r in cur]
            return out
        finally:
            c.close()

    def as_before(self):
        """The file as the version before this one leaves it."""
        database.conn().close()
        database._conn = None
        c = sqlite3.connect(self.root / "user.db")
        c.executescript("DROP INDEX listens_profile_began; ALTER TABLE listens DROP COLUMN began;" + "".join(f"DROP TABLE {t};" for t in NEW_TABLES))
        c.close()

    def fill(self) -> list[int]:
        sam = profiles.add("Sam")
        n = [self.listen(11), self.listen(12, who=sam), self.listen(13, position=1800), self.listen(21, heard=30)]
        self.now += 1e7  # the clock runs ahead for one listen
        n.append(self.listen(22))
        self.now -= 1e7
        n += [self.listen(23), self.listen(31, who=sam)]
        userdata.set_like("album", 1, True)
        userdata.set_like("track", 12, True)
        with profiles.use(sam):
            userdata.set_like("album", 1, True)
        userdata.set_album_tags(2, ["Evening", "Été"])
        userdata.record_play(11, "", sam, n[0])
        return n

    def test_nothing_is_lost_and_the_history_keeps_its_order(self):
        n = self.fill()
        self.as_before()
        before = self.file()
        self.open()
        after = self.file()
        for t, rows in before.items():
            self.assertEqual([{k: v for k, v in r.items() if k != "began"} for r in after[t]], rows, t)
        self.assertEqual(set(after) - set(before), set(NEW_TABLES))
        self.assertEqual([after[t] for t in NEW_TABLES], [[], []])
        mine = [i for i in n if i not in (n[1], n[6])]
        self.assertEqual(self.ids(), mine[::-1], "the order they were written in, also around a clock that ran ahead")
        self.now += 60
        newest = self.listen(11)
        self.assertEqual(self.ids()[0], newest, "what is heard now is above a listen from the clock that ran ahead")

    def test_back_to_the_older_version_and_forward_again(self):
        n = self.fill()
        c = database.conn()
        # as that version writes: it does not know the column
        c.execute(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at, profile)"
            " VALUES ('F1/01.flac', ?, '', '', '', ?, ?, 'main')",
            (key(1), self.now + 10, self.now + 20),
        )
        c.commit()
        kept = {r["id"]: r["began"] for r in database.query("SELECT id, began FROM u.listens /* every profile */")}
        last = max(kept)
        self.assertIsNone(kept.pop(last))
        self.open()
        now = {r["id"]: r["began"] for r in database.query("SELECT id, began FROM u.listens /* every profile */")}
        self.assertEqual(now.pop(last), self.now + 10)
        self.assertEqual(now, kept, "the others keep theirs")
        self.assertEqual(len(kept), len(n))

    def test_stopped_half_way_the_file_is_as_it_was(self):
        self.fill()
        self.as_before()
        before = self.file()["listens"]

        class Stops:
            def __init__(self, c):
                self.c = c

            def execute(self, sql, *args):
                if sql.startswith("CREATE INDEX"):
                    raise KeyboardInterrupt
                return self.c.execute(sql, *args)

        c = sqlite3.connect(self.root / "library.db")
        c.execute("ATTACH DATABASE ? AS u", (str(self.root / "user.db"),))
        with self.assertRaises(KeyboardInterrupt):
            history.setup_began(Stops(c))
        c.close()
        self.assertEqual(self.file()["listens"], before)
        self.open()
        self.assertEqual([{k: v for k, v in r.items() if k != "began"} for r in self.file()["listens"]], before)


class HistoryOrderTest(Home):
    def test_a_late_listen_stands_at_its_time(self):
        first, second = self.listen(11), self.listen(12)
        between = self.late(21, self.now - 50)
        self.assertEqual(self.ids(), [between, second, first])
        older = self.late(22, self.now - 1000)
        self.assertEqual(self.ids(), [between, second, first, older])

    def test_the_pages_of_the_history_leave_nothing_out(self):
        n = [self.listen(11) for _ in range(5)]
        n += [self.late(12, self.now - 250), self.late(13, self.now - 250), self.late(21, self.now - 9000)]
        seen, before = [], None
        while True:
            page = history.page(before, 2)
            seen += [i["id"] for i in page["items"]]
            before = page["next_before"]
            if not before:
                break
        self.assertEqual(seen, self.ids())
        self.assertEqual(sorted(seen), sorted(n))

    def test_a_page_after_a_listen_that_is_gone(self):
        a, b, c = self.listen(11), self.listen(12), self.listen(13)
        history.discard(b)
        self.assertEqual([i["id"] for i in history.page(b)["items"]], [a])
        self.assertEqual(history.previous_playable(b)["id"], a)
        self.assertEqual(self.ids(), [c, a])

    def test_back_and_resume_go_by_the_time_of_the_listen(self):
        self.listen(11, heard=60)
        last = self.listen(12)
        self.late(11, self.now - 5000, position=150)
        self.assertEqual(history.resume_point(11), 60, "an older listen told late does not move where the track goes on")
        self.assertEqual(history.previous_playable(None)["id"], last)
        self.late(11, self.now + 10, position=90)
        self.assertEqual(history.resume_point(11), 90, "the latest one does")

    def test_a_resumed_track_is_where_it_was_heard(self):
        a = self.listen(11)
        b = self.listen(12, position=1800)  # started_at is half an hour before the other
        self.assertEqual(self.ids(), [b, a])

    def test_the_size_limit_takes_the_oldest(self):
        n = [self.listen(11) for _ in range(3)]
        old = self.late(12, self.now - 9000)
        with mock.patch.object(history, "limit_mb", return_value=3 * history.ROW_BYTES / 1e6):
            self.assertEqual(history.prune(), 1)
        self.assertEqual(self.ids(), n[::-1])
        self.assertNotIn(old, self.ids())


class LastChangesTest(Home):
    def test_a_like_and_an_unlike_leave_their_time(self):
        sam = profiles.add("Sam")
        userdata.set_like("track", 11, True)
        liked = self.now
        self.now += 100
        with profiles.use(sam):
            userdata.set_like("album", 2, True)
            self.now += 100
            userdata.set_like("album", 2, False)
        self.assertEqual(self.changes(), {("track", "main", "F1/01.flac", ""): liked, ("album", sam, key(2), ""): self.now})

    def test_only_the_tags_that_changed(self):
        userdata.set_album_tags(1, ["Evening", "Rain"])
        first = self.now
        self.now += 100
        userdata.set_album_tags(1, ["Evening", "Loud"])
        tag = lambda t: ("tag", "", key(1), t)  # noqa: E731
        self.assertEqual(self.changes(), {tag("evening"): first, tag("rain"): self.now, tag("loud"): self.now})

    def test_a_clock_set_back_does_not_take_a_change_back_in_time(self):
        userdata.set_like("track", 11, True)
        at = self.now
        self.now -= 500
        userdata.set_like("track", 11, False)
        self.assertEqual(list(self.changes().values()), [at])

    def test_a_removed_profile_leaves_none(self):
        sam = profiles.add("Sam")
        with profiles.use(sam):
            userdata.set_like("track", 11, True)
            userdata.set_like("track", 11, False)
        profiles.remove(sam)
        self.assertEqual(self.changes(), {})


class OldNamesTest(Home):
    def move(self, tracks=None, albums=None):
        with database.lock():
            c = database.conn()
            if tracks:
                userdata.move_tracks(c, tracks)
            if albums:
                userdata.move_album_keys(c, {old: set(news) for old, news in albums.items()})
            c.commit()

    def test_the_times_go_along_and_the_old_name_is_kept(self):
        userdata.set_like("track", 11, True)
        userdata.set_like("album", 1, False)
        userdata.set_album_tags(1, ["Rain"])
        self.move({"F1/01.flac": "New/01.flac"}, {key(1): ["New"]})
        self.assertEqual({k[:3] for k in self.changes()}, {("track", "main", "New/01.flac"), ("album", "main", "New"), ("tag", "", "New")})
        self.assertEqual(self.old_names(), {("track", "F1/01.flac", "New/01.flac"), ("album", key(1), "New")})

    def test_moved_twice_the_first_name_leads_to_the_last(self):
        self.move({"a": "b"}, {"A": ["B"]})
        self.move({"b": "c"}, {"B": ["C"]})
        self.assertEqual(self.old_names(), {("track", "a", "c"), ("track", "b", "c"), ("album", "A", "C"), ("album", "B", "C")})

    def test_moved_there_and_back(self):
        self.move({"a": "b"})
        self.move({"b": "a"})
        self.assertEqual(self.old_names(), {("track", "b", "a")}, "a is in use again: no old name")

    def test_an_album_split_in_two_has_both(self):
        userdata.set_like("album", 1, True)
        self.move(albums={key(1): ["X", "Y"]})
        self.assertEqual(self.old_names(), {("album", key(1), "X"), ("album", key(1), "Y")})
        self.assertEqual({k[2] for k in self.changes()}, {"X", "Y"})

    def test_where_both_have_a_time_the_later_one_stays(self):
        userdata.set_like("track", 11, True)
        self.now += 50
        userdata.set_like("track", 12, False)
        self.move({"F1/01.flac": "F1/02.flac"})
        self.assertEqual(self.changes(), {("track", "main", "F1/02.flac", ""): self.now})

    def test_forgotten_after_a_year(self):
        self.move({"a": "b"})
        self.now += (userdata.OLD_NAMES_DAYS + 1) * 86400
        self.move({"c": "d"})
        self.assertEqual(self.old_names(), {("track", "c", "d")})

    def test_accents_spelled_the_other_way(self):
        c = database.conn()
        c.execute("UPDATE tracks SET path = 'F1/\u00e9.flac' WHERE id = 11")
        userdata.set_like("track", 11, False)
        c.execute("UPDATE tracks SET path = 'F1/e\u0301.flac' WHERE id = 11")
        spelling.follow_files()
        self.assertEqual({k[2] for k in self.changes()}, {"F1/e\u0301.flac"})


class SilentClientTest(logic.PlayerLogicTest):
    """A page or a client that plays goes silent: for two minutes the server takes it as playing, but nothing more of it is heard."""

    def setUp(self):
        self.now = time.time()
        p = mock.patch.object(time, "time", lambda: self.now)
        p.start()
        self.addCleanup(p.stop)
        database.conn().execute("DELETE FROM u.listens /* every profile */")
        database.conn().execute("DELETE FROM u.plays /* every profile */")
        self.dev = browser.BrowserDevice("client-of-the-test", "A client")
        streammagic._known[self.dev.udn] = False
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        self.dev.sync("t", {}, claim=True)
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)
        self.pl.play_tracks([1, 2, 3], 0)

    def second(self, position=None, state="PLAYING", passed=1.0):
        self.now += passed
        if position is not None:
            self.dev.sync("t", {"cmd": self.dev.cmd, "uri": self.dev.uri, "state": state, "position": position, "duration": 200})
        self.pl._poll()

    def heard(self):
        self.pl._close_listen("stopped")
        return database.query("SELECT listened, position FROM u.listens /* every profile */")[0]

    def plays(self):
        return database.query("SELECT COUNT(*) AS n FROM u.plays /* every profile */")[0]["n"]

    def test_what_it_did_not_say_is_not_heard(self):
        for s in range(61):
            self.second(s)
        for _ in range(110):
            self.second()  # not a word
        self.assertEqual(self.plays(), 0, "60 seconds of 200 are no play")
        self.assertEqual(self.heard(), {"listened": 60, "position": 60})

    def test_it_comes_back_and_had_played_on(self):
        for s in range(31):
            self.second(s)
        for _ in range(79):
            self.second()
        self.second(110)
        self.assertEqual(self.plays(), 1, "110 seconds of 200")
        self.assertEqual(self.heard()["listened"], 110)

    def test_it_comes_back_and_had_stood_still(self):
        for s in range(31):
            self.second(s)
        for _ in range(79):
            self.second()
        self.second(31)
        self.assertEqual(self.heard()["listened"], 31)

    def test_a_pause_is_not_heard(self):
        for s in range(31):
            self.second(s)
        for _ in range(20):
            self.second(30, "PAUSED_PLAYBACK")
        for s in range(31, 41):
            self.second(s)
        self.assertEqual(self.heard()["listened"], 40)


for _name in dir(logic.PlayerLogicTest):  # its library and its tidying up are used here, not its tests
    if _name.startswith("test_"):
        setattr(SilentClientTest, _name, None)


if __name__ == "__main__":
    unittest.main()
