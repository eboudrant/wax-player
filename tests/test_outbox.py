"""POST /api/outbox: likes, tags and listens told late count once, whatever is sent twice, lost, moved or restored meanwhile."""

import http.client
import http.server
import json
import shutil
import sqlite3
import threading
import unittest
from unittest import mock

from test_late_data import Home, key

from server import albumsets, database, history, outbox, profiles, spelling, userdata
from server.handler import Handler


class Outbox(Home):
    def setUp(self):
        super().setUp()
        self.now = 1_800_000_000.0
        self.n = 0

    def id(self) -> str:
        self.n += 1
        return f"line-{self.n:020d}"

    def like(self, k=None, on=True, at=None, who="main", kind="album"):
        return {"id": self.id(), "what": "like", "at": self.now if at is None else at, "profile": who, "kind": kind, "key": k or key(1), "on": on}

    def tag(self, tag, on=True, at=None, who="main", album=None):
        return {"id": self.id(), "what": "tag", "at": self.now if at is None else at, "profile": who, "album": album or key(1), "tag": tag, "on": on}

    def heard(self, path="F1/01.flac", ago=3600.0, heard=200.0, who="main", **more):
        at = self.now - ago
        line = {"id": self.id(), "what": "listen", "at": at, "profile": who, "track": path, "album": key(path[1]), "from": 0, "ended": at + heard}
        return {**line, "position": heard, "heard": heard, "outcome": "finished", "device": "A client", **more}

    def send(self, *lines, before=None, now=None):
        return outbox.take({"server": database.server_id(), "now": self.now if now is None else now, "before": before, "lines": list(lines)})

    def said(self, *lines, **more):
        return [a["is"] + (":" + a["why"] if "why" in a else "") for a in self.send(*lines, **more)["lines"]]

    def rows(self, sql):
        return [tuple(r.values()) for r in database.query(sql)]

    def likes(self):
        return set(self.rows("SELECT profile, kind, key FROM u.likes /* every profile */"))

    def tags(self, k=None):
        return {r[0] for r in self.rows("SELECT tag, album_key FROM u.album_tags") if r[1] == (k or key(1))}

    def everything(self):
        return {
            t: sorted(map(repr, self.rows(f"SELECT * FROM u.{t} /* every profile */")))  # noqa: S608
            for t in ("likes", "album_tags", "plays", "listens", "last_changes")
        }

    def ids_kept(self):
        return self.rows("SELECT COUNT(*) FROM u.outbox_seen")[0][0]


class OnceTest(Outbox):
    def test_the_same_request_twice_counts_once(self):
        lines = [self.heard(), self.like(), self.tag("Evening"), self.like("F1/02.flac", kind="track")]
        self.assertEqual(self.said(*lines), ["taken"] * 4)
        once = self.everything()
        self.assertEqual(self.said(*lines), ["known"] * 4)  # the answer was lost
        self.assertEqual(self.everything(), once)
        self.assertEqual((len(once["listens"]), len(once["plays"])), (1, 1))

    def test_a_line_twice_in_one_request_counts_once(self):
        line = self.heard()
        self.assertEqual(self.said(line, line), ["taken", "known"])
        self.assertEqual(len(self.everything()["plays"]), 1)

    def test_a_failure_in_the_middle_leaves_nothing_and_all_can_be_sent_again(self):
        lines = [self.heard(), self.like(), self.tag("Evening")]
        with mock.patch.object(userdata, "tag_at", side_effect=sqlite3.OperationalError("disk full")), self.assertRaises(sqlite3.OperationalError):
            self.send(*lines)
        self.assertFalse(database.conn().in_transaction)
        self.assertEqual((self.likes(), self.everything()["listens"], self.ids_kept()), (set(), [], 0))
        self.assertEqual(self.said(*lines), ["taken"] * 3)

    def test_two_requests_at_once_count_once(self):
        lines = [self.heard(ago=10_000 + 300 * n) for n in range(40)]
        answers = []
        threads = [threading.Thread(target=lambda: answers.append(self.said(*lines))) for _ in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(sorted(map(tuple, answers)), [("known",) * 40] * 3 + [("taken",) * 40])
        self.assertEqual(len(self.everything()["listens"]), 40)

    def test_a_backup_put_back_asks_for_everything_again(self):
        first, second = [self.heard(ago=9000), self.like()], [self.heard("F2/01.flac"), self.like(on=False)]
        self.now += 10
        second[1]["at"] = self.now
        self.send(*first)
        database.conn().execute("PRAGMA wal_checkpoint(TRUNCATE)")
        shutil.copy(self.root / "user.db", self.root / "backup.db")
        self.send(*second, before=first[-1]["id"])
        whole = self.everything()
        self.assertFalse(self.send(before=second[-1]["id"])["again"])
        database.conn().close()
        database._conn = None
        for end in ("-wal", "-shm"):
            (self.root / f"user.db{end}").unlink(missing_ok=True)
        shutil.copy(self.root / "backup.db", self.root / "user.db")
        self.open()
        self.assertTrue(self.send(before=second[-1]["id"])["again"])
        self.assertEqual(self.said(*first, *second), ["known", "known", "taken", "taken"])
        self.assertEqual(self.everything(), whole)

    def test_the_first_request_has_no_line_before_it(self):
        self.assertFalse(self.send()["again"])

    def test_an_older_line_is_remembered_and_a_refused_one_is_not(self):
        self.send(self.like(on=False))
        older, refused = self.like(at=self.now - 50), self.like(who="gone")
        self.assertEqual(self.said(older, refused), ["older", "refused:profile"])
        self.assertEqual(self.said(older, refused), ["known", "refused:profile"])
        self.assertFalse(self.send(before=older["id"])["again"])


class LikesAndTagsTest(Outbox):
    def test_the_last_word_wins_in_whatever_order_it_comes(self):
        for order in (1, -1):
            for last in (True, False):
                k = key(1 + last + (order == 1))
                c = database.conn()
                c.execute("DELETE FROM u.likes")
                c.execute("DELETE FROM u.last_changes")
                c.commit()
                lines = [self.like(k, on=not last, at=self.now - 100), self.like(k, on=last, at=self.now - 50)][::order]
                for line in lines:
                    self.send(line)
                self.assertEqual(self.likes(), {("main", "album", k)} if last else set(), (order, last))

    def test_what_was_done_at_home_since_stays(self):
        early = self.now - 100
        userdata.set_like("album", 1, True)
        userdata.set_like("album", 1, False)
        userdata.set_album_tags(1, ["Evening", "Rain"])
        self.now += 10
        userdata.set_album_tags(1, ["Rain"])
        lines = self.like(at=early), self.tag("evening", at=early), self.tag("RAIN", on=False, at=early)
        self.assertEqual(self.said(*lines), ["older"] * 3)
        self.assertEqual((self.likes(), self.tags()), (set(), {"Rain"}))

    def test_a_like_from_before_the_dates_were_kept_is_dated_by_itself(self):
        c = database.conn()
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('main', 'album', ?, ?)", (key(1), self.now))
        c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'Rain', ?)", (key(1), self.now))
        c.commit()
        early = self.now - 10
        self.assertEqual(self.said(self.like(on=False, at=early), self.tag("rain", on=False, at=early)), ["older", "older"])
        self.now += 10
        self.assertEqual(self.said(self.like(on=False), self.tag("rain", on=False)), ["taken", "taken"])
        self.assertEqual((self.likes(), self.tags()), (set(), set()))

    def test_a_tag_is_one_whatever_its_capitals_and_says_who_added_it(self):
        sam = profiles.add("Sam")
        self.assertEqual(self.said(self.tag(" Late   night ", who=sam)), ["taken"])
        self.now += 1
        self.assertEqual(self.said(self.tag("LATE NIGHT")), ["taken"])
        self.assertEqual(self.rows("SELECT tag, added_by FROM u.album_tags"), [("Late night", sam)])

    def test_a_tag_taken_away_late_is_not_put_back_by_an_older_line(self):
        userdata.set_album_tags(1, ["Rain"])
        early, late = self.now + 10, self.now + 20
        self.now += 30
        self.assertEqual(self.said(self.tag("rain", on=False, at=late), self.tag("Rain", at=early)), ["taken", "older"])
        self.assertEqual(self.tags(), set())

    def test_at_the_very_same_time_what_is_there_stays(self):
        userdata.set_like("album", 1, True)
        userdata.set_album_tags(1, ["Rain"])
        self.assertEqual(self.said(self.like(on=False), self.tag("Rain", on=False)), ["older", "older"])

    def test_an_older_line_for_a_full_album_is_not_asked_for_again(self):
        userdata.set_album_tags(1, ["Rain"])
        self.now += 1
        userdata.set_album_tags(1, [f"Tag {n}" for n in range(userdata.MAX_TAGS_PER_ALBUM)])
        self.assertEqual(self.said(self.tag("Rain", at=self.now - 0.5)), ["older"])

    def test_an_album_full_of_tags_takes_no_more(self):
        userdata.set_album_tags(1, [f"Tag {n}" for n in range(userdata.MAX_TAGS_PER_ALBUM)])
        self.now += 1
        one_more = self.tag("One more")
        self.assertEqual(self.said(one_more, self.tag("tag 3")), ["refused:full", "taken"])
        self.now += 1
        self.assertEqual(self.said(self.tag("Tag 3", on=False), one_more), ["taken", "taken"])  # room now
        self.assertEqual(len(self.tags()), userdata.MAX_TAGS_PER_ALBUM)

    def test_open_pages_hear_of_a_like_once_it_is_written(self):
        with mock.patch.object(userdata, "_say") as say:
            self.send(self.like(), self.like("F1/02.flac", kind="track"), self.like("gone.flac", kind="track"), self.like(at=self.now - 9))
        self.assertEqual([c.args for c in say.call_args_list], [("main", "album", 1, True), ("main", "track", 12, True)])

    def test_each_person_has_their_own(self):
        sam = profiles.add("Sam")
        self.send(self.like(who=sam), self.heard(who=sam))
        self.assertEqual(self.likes(), {(sam, "album", key(1))})
        self.assertEqual(self.rows("SELECT profile FROM u.plays /* every profile */ UNION ALL SELECT profile FROM u.listens"), [(sam,), (sam,)])


class ListensTest(Outbox):
    def test_a_listen_is_as_the_server_would_have_written_it(self):
        self.send(self.heard(ago=3600, title="Not this", device="  A   client "))
        (r,) = database.query("SELECT * FROM u.listens /* every profile */")
        self.assertEqual((r["title"], r["album"], r["album_key"], r["duration"], r["renderer"]), ("Song 11", "Album 1", key(1), 200, "A client"))
        self.assertEqual((r["began"], r["started_at"], r["ended_at"], r["counted"]), (self.now - 3600, self.now - 3600, self.now - 3400, 1))
        (p,) = database.query("SELECT * FROM u.plays /* every profile */")
        self.assertEqual((p["listen_id"], p["played_at"]), (r["id"], self.now - 3500))  # at half of it, as at home

    def test_a_resumed_listen_keeps_its_place(self):
        self.send(self.heard(ago=3600, heard=50.0, **{"from": 100, "position": 150, "outcome": "stopped"}))
        (r,) = database.query("SELECT * FROM u.listens /* every profile */")
        self.assertEqual((r["began"] - r["started_at"], r["position"], r["listened"], r["counted"]), (100, 150, 50, 0))

    def test_the_server_says_what_a_play_is(self):
        self.send(self.heard(heard=20.0, outcome="stopped"), self.heard(heard=3.0, outcome="skipped"), self.heard(heard=4.0, outcome="stopped"))
        self.assertEqual(len(self.everything()["plays"]), 0)
        self.assertEqual([r[0] for r in self.rows("SELECT outcome FROM u.listens /* every profile */")], ["stopped", "stopped"])
        self.assertEqual(self.ids_kept(), 3)  # the one passed through is known too

    def test_one_that_stops_at_the_end_is_finished(self):
        self.send(self.heard(heard=198.0, outcome="stopped"))
        self.assertEqual(self.rows("SELECT outcome FROM u.listens /* every profile */"), [("finished",)])

    def test_numbers_that_make_no_sense(self):
        self.send(self.heard("F9/01.flac", heard=1e9, duration=-5000, **{"from": 1e11}))
        ((heard, duration, started),) = self.rows("SELECT listened, duration, started_at FROM u.listens /* every profile */")
        self.assertEqual((heard, duration), (outbox.LONGEST, 0))
        self.assertGreater(started, self.now - 3 * outbox.LONGEST)

    def test_a_late_listen_takes_its_place_in_the_history(self):
        self.now += 1000
        a = self.listen(21)
        self.now += 5000
        b = self.listen(22)
        self.send(self.heard(ago=2000))
        ids = self.ids()
        self.assertEqual((ids[0], ids[2], len(ids)), (b, a, 3))

    def test_a_track_that_is_gone_keeps_the_words_of_the_line(self):
        self.send(self.heard("F9/01.flac", title="Gone", artist="Somebody", album_title="Away", duration=180))
        self.assertEqual(self.rows("SELECT track_path, title, artist, album, duration, album_key, counted FROM u.listens /* every profile */"),
                         [("F9/01.flac", "Gone", "Somebody", "Away", 180, key(9), 1)])  # fmt: skip

    def test_the_size_limit_holds(self):
        with mock.patch.object(history, "prune") as prune:
            self.send(self.like())
            prune.assert_not_called()
            self.send(self.heard())
            prune.assert_called_once()


class PeopleTest(Outbox):
    def test_what_a_person_who_is_gone_did_is_nobody_elses(self):
        sam = profiles.add("Sam")
        profiles.remove(sam)
        self.assertEqual(self.said(self.heard(who=sam), self.like(who=sam), self.tag("Rain", who=sam), self.like()), ["refused:profile"] * 3 + ["taken"])
        self.assertEqual((self.likes(), self.tags(), self.everything()["listens"]), ({("main", "album", key(1))}, set(), []))


class ClockTest(Outbox):
    def began(self):
        return [r[0] for r in self.rows("SELECT began FROM u.listens /* every profile */")]

    def test_a_clock_ahead_or_behind_is_corrected(self):
        for off in (7200.0, -7200.0):
            line = self.heard(ago=600)
            real = line["at"]
            line["at"] += off
            line["ended"] += off
            self.send(line, now=self.now + off)
            self.assertAlmostEqual(self.began()[-1], real)

    def test_a_small_difference_is_the_time_the_request_took(self):
        line = self.heard(ago=600)
        self.send(line, now=self.now - 3)
        self.assertEqual(self.began(), [line["at"]])

    def test_nothing_is_later_than_now(self):
        ahead = self.like(at=self.now + 9000)
        listen = self.heard(ago=-9000)
        self.assertEqual(self.said(ahead, listen), ["taken", "taken"])
        self.assertAlmostEqual(self.changes()[("album", "main", key(1), "")], self.now, 2)
        ((ended, began),) = self.rows("SELECT ended_at, began FROM u.listens /* every profile */")
        self.assertLessEqual(ended, self.now)
        self.assertAlmostEqual(ended, self.now, 2)
        self.assertAlmostEqual(ended - began, 200)
        self.now += 1
        self.assertEqual(self.said(self.like(on=False)), ["taken"])  # and does not win for ever

    def test_a_clock_never_set_gives_the_time_it_arrives(self):
        self.send(self.heard(ago=self.now - 50), self.like(at=60))
        self.assertAlmostEqual(self.began()[0], self.now - 200, 2)
        self.assertAlmostEqual(self.changes()[("album", "main", key(1), "")], self.now, 2)

    def test_lines_whose_times_cannot_be_right_keep_their_order(self):
        for one, two in ((60, 90), (90, 60), ("+", 100), (100, "+"), (60, "-")):
            self.now += 1000
            first, second = ({"+": self.now + 50, "-": self.now - 500, 100: self.now + 100}.get(t, t) for t in (one, two))
            lines = [self.like(at=first), self.tag("Rain", at=first), self.like(on=False, at=second), self.tag("Rain", on=False, at=second)]
            self.assertEqual(self.said(*lines), ["taken"] * 4, (first, second))
            self.assertEqual((self.likes(), self.tags()), (set(), set()))

    def test_two_words_in_the_same_second(self):
        self.assertEqual(self.said(self.like(), self.like(on=False)), ["taken", "taken"])
        self.assertEqual(self.likes(), set())

    def test_a_clock_set_right_during_a_track(self):
        for at in (50, self.now - 40 * 86400, self.now - 100):  # never set; far behind; and ahead, set back
            self.send(self.heard(at=at, ended=self.now - 100, heard=200.0))
            self.assertEqual(self.began()[-1], self.now - 300, at)

    def test_a_pause_makes_a_listen_longer_than_what_was_heard(self):
        self.send(self.heard(ago=2000, ended=self.now - 800))
        self.assertEqual(self.began(), [self.now - 2000])


class NamesTest(Outbox):
    def move(self, a: int, folder: str):
        """The album's folder has another name, as a scan that finds it does it."""
        c, old = database.conn(), [r[0] for r in self.rows(f"SELECT path FROM tracks WHERE album_id = {a} ORDER BY path")]  # noqa: S608
        new = [f"{folder}/{p.rpartition('/')[2]}" for p in old]
        was = self.rows(f"SELECT key FROM albums WHERE id = {a}")[0][0]  # noqa: S608
        now = f"{folder}\x1f{was.partition(chr(31))[2]}"
        with database.lock():
            for o, n in zip(old, new, strict=True):
                c.execute("UPDATE tracks SET path = ?, folder = ?, home_key = ? WHERE path = ?", (n, folder, now, o))
            c.execute("UPDATE albums SET key = ?, folder = ? WHERE id = ?", (now, folder, a))
            userdata.move_tracks(c, dict(zip(old, new, strict=True)))
            userdata.move_album_keys(c, {was: {now}}, dict.fromkeys(new, now))
            c.commit()
        return now

    def test_lines_from_before_a_move_find_the_new_name(self):
        lines = [self.heard(), self.like(), self.like("F1/02.flac", kind="track"), self.tag("Rain")]
        self.now += 10
        now = self.move(1, "G")
        got = self.send(*lines)["lines"]
        self.assertEqual([a["is"] for a in got], ["taken"] * 4)
        self.assertEqual([a["now_at"] for a in got], ["G/01.flac", now, "G/02.flac", now])
        self.assertEqual(self.likes(), {("main", "album", now), ("main", "track", "G/02.flac")})
        self.assertEqual(self.tags(now), {"Rain"})
        self.assertEqual(self.rows("SELECT track_path, album_key, title FROM u.listens /* every profile */"), [("G/01.flac", now, "Song 11")])

    def test_a_line_written_after_the_move_with_the_old_name_finds_it_too(self):
        now = self.move(1, "G")
        self.now += 10
        self.assertEqual(self.send(self.like())["lines"][0]["now_at"], now)

    def test_an_order_from_before_the_move_still_counts(self):
        early = self.now - 100
        userdata.set_like("album", 1, True)
        userdata.set_like("album", 1, False)
        self.now += 10
        self.move(1, "G")
        self.assertEqual(self.said(self.like(at=early)), ["older"])

    def test_there_and_back(self):
        self.move(1, "G")
        self.now += 10
        at_g = self.like("G\x1falbum 1")
        self.now += 10
        self.move(1, "F1")
        self.assertEqual(self.send(at_g)["lines"][0]["now_at"], key(1))
        self.now += 1
        self.assertNotIn("now_at", self.send(self.like(on=False))["lines"][0])

    def test_another_album_took_the_old_name(self):
        line = self.like(key(1))
        self.now += 10
        moved = self.move(1, "G")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (9, ?, 'Album 1', 'Another', 'F1')", (key(1),))
        c.commit()
        self.now += 10
        self.send(line)
        self.assertEqual(self.likes(), {("main", "album", moved)})
        self.assertNotIn("now_at", self.send(self.like(key(1)))["lines"][0])  # made since: of the one that has the name now

    def test_back_where_it_was_after_another_had_the_name(self):
        line = self.like("F1/01.flac", kind="track")
        for a, folder in ((1, "G"), (2, "F1"), (2, "H"), (1, "F1")):
            self.now += 10
            self.move(a, folder)
        self.assertNotIn("now_at", self.send(line)["lines"][0])
        self.assertEqual(self.likes(), {("main", "track", "F1/01.flac")})

    def test_another_tracks_folder_took_the_old_name(self):
        """Found by a review: the like of a track went to the one that has its old path now."""
        line, listen = self.like("F1/01.flac", kind="track"), self.heard()
        self.now += 10
        self.move(1, "G")
        self.now += 10
        self.move(2, "F1")
        self.now += 10
        since = self.like("F1/01.flac", kind="track")
        self.assertEqual([a.get("now_at") for a in self.send(line, listen, since)["lines"]], ["G/01.flac", "G/01.flac", None])
        self.assertEqual(self.likes(), {("main", "track", "G/01.flac"), ("main", "track", "F1/01.flac")})
        self.now += 10
        self.move(2, "H")
        late, later = self.like("F1/02.flac", kind="track", at=line["at"]), self.like("F1/02.flac", kind="track", at=since["at"])
        self.assertEqual([a.get("now_at") for a in self.send(late, later)["lines"]], ["G/02.flac", "H/02.flac"])

    def box(self):
        self.now += 10
        set_id = albumsets.save({"title": "The box", "artist": "Artist", "discs": [{"id": 1}, {"id": 2}]})
        self.now += 10
        return set_id, userdata.album_key(set_id)

    def apart(self, set_key):
        self.now += 10
        albumsets.ungroup(albumsets.set_id_of(set_key))
        return {k: (("main", "album", k) in self.likes(), self.tags(k)) for k in (key(1), key(2))}

    def test_said_before_the_set_was_made(self):
        """As if it had been known then: on the set, and only on that disc once the set is taken apart."""
        lines = self.like(), self.tag("Rain")
        set_id, set_key = self.box()
        self.assertEqual([(a["is"], a["now_at"]) for a in self.send(*lines)["lines"]], [("taken", set_key)] * 2)
        shown = database.get_album(set_id)
        self.assertEqual((shown["liked"], shown["tags"]), (True, ["Rain"]))
        self.assertEqual(self.apart(set_key), {key(1): (True, {"Rain"}), key(2): (False, set())})

    def test_taken_away_before_the_set_was_made(self):
        for other in (False, True):  # the other disc has them too: then the set keeps them
            self.setUp()
            userdata.set_like("album", 1, True)
            userdata.set_album_tags(1, ["Rain"])
            if other:
                userdata.set_like("album", 2, True)
                userdata.set_album_tags(2, ["rain"])
                with database.lock():  # as an older version wrote it, which did not look at the other albums
                    database.conn().execute("UPDATE u.album_tags SET tag = 'rain' WHERE album_key = ?", (key(2),))
                    database.conn().commit()
            self.now += 5
            lines = self.like(on=False), self.tag("RAIN", on=False)
            set_id, set_key = self.box()
            self.assertEqual(self.said(*lines), ["taken"] * 2)
            shown = database.get_album(set_id)
            self.assertEqual((shown["liked"], len(shown["tags"])), (other, int(other)))
            self.assertEqual(self.apart(set_key), {key(1): (False, set()), key(2): (other, {"rain"} if other else set())})

    def test_what_was_done_to_the_set_since_stays(self):
        lines = self.like(), self.tag("Rain")
        set_id, _ = self.box()
        userdata.set_like("album", set_id, True)
        userdata.set_like("album", set_id, False)
        userdata.set_album_tags(set_id, ["Rain"])
        userdata.set_album_tags(set_id, [])
        self.assertEqual(self.said(*lines), ["taken"] * 2)
        shown = database.get_album(set_id)
        self.assertEqual((shown["liked"], shown["tags"]), (False, []))

    def test_said_of_a_set_that_was_taken_apart_since(self):
        _, set_key = self.box()
        lines = self.like(set_key), self.tag("Rain", album=set_key)
        self.apart(set_key)
        self.assertEqual(self.said(*lines), ["taken"] * 2)
        self.assertEqual(self.likes() - {("main", "album", set_key)}, {("main", "album", key(1)), ("main", "album", key(2))})
        self.assertEqual((self.tags(key(1)), self.tags(key(2))), ({"Rain"}, {"Rain"}))

    def test_what_was_a_discs_own_stays_with_it(self):
        """Taken off the set, told after the set was taken apart; and liked again on the set, when it was a disc's like."""
        userdata.set_like("album", 2, True)
        userdata.set_album_tags(2, ["Rain"])
        self.now += 5
        _, set_key = self.box()
        lines = self.tag("rain", on=False, album=set_key), self.like(set_key, on=False)
        self.assertEqual(self.apart(set_key), {key(1): (False, set()), key(2): (True, {"Rain"})})
        self.assertEqual(self.said(*lines), ["taken"] * 2)
        self.now += 5
        self.assertEqual(
            {k: (("main", "album", k) in self.likes(), self.tags(k)) for k in (key(1), key(2))}, {key(1): (False, set()), key(2): (True, {"Rain"})}
        )

    def test_a_set_that_was_no_longer_liked_when_it_was_taken_apart(self):
        set_id, set_key = self.box()
        userdata.set_like("album", set_id, True)
        userdata.set_album_tags(set_id, ["Rain"])
        self.now += 5
        lines = self.like(set_key, on=False), self.tag("Rain", on=False, album=set_key)
        self.assertEqual(self.apart(set_key), {key(1): (True, {"Rain"}), key(2): (True, {"Rain"})})
        self.now += 5
        userdata.set_like("album", 2, True)
        userdata.set_like("album", 2, False)
        userdata.set_like("album", 2, True)  # and since then for itself
        self.assertEqual(self.said(*lines), ["taken"] * 2)
        self.assertEqual(self.likes() - {("main", "album", set_key)}, {("main", "album", key(2))})
        self.assertEqual((self.tags(key(1)), self.tags(key(2))), (set(), set()))

    def test_a_mind_changed_twice_about_a_set_taken_apart_since(self):
        for first, then, left in ((True, False, (False, set())), (False, True, (True, {"Rain"}))):
            with self.subTest(then=then):
                set_id, set_key = self.box()
                userdata.set_like("album", set_id, first is False)
                userdata.set_album_tags(set_id, [] if first else ["Rain"])
                lines = []
                for on in (first, then):
                    self.now += 5
                    lines += [self.like(set_key, on=on), self.tag("Rain", on=on, album=set_key)]
                self.now += 5
                self.apart(set_key)
                self.assertEqual(self.said(*lines), ["taken"] * 4)
                for k in (key(1), key(2)):
                    self.assertEqual((("main", "album", k) in self.likes(), self.tags(k)), left)
                    userdata.set_like("album", 1 if k == key(1) else 2, False)
                    userdata.set_album_tags(1 if k == key(1) else 2, [])
                self.now += 5

    def test_a_disc_of_a_set_is_shown_as_the_set(self):
        before = self.now - 50
        set_id, set_key = self.box()
        answers = self.send(self.like(), self.tag("Rain", at=self.now), self.heard(ago=self.now - before))["lines"]
        self.assertEqual([(a["is"], a.get("now_at")) for a in answers], [("taken", set_key), ("taken", set_key), ("taken", None)])
        shown = database.get_album(set_id)
        self.assertEqual((shown["liked"], shown["tags"]), (True, ["Rain"]))
        self.assertEqual(self.rows("SELECT album_key FROM u.listens /* every profile */"), [(key(1),)], "a listen stays the disc's")

    def test_the_librarys_names_are_read_once_for_a_request(self):
        with mock.patch.object(spelling, "same", wraps=spelling.same) as same:
            self.send(*[self.like(f"Away/{n}.flac", kind="track") for n in range(100)])
        self.assertLess(same.call_count, 250)

    def test_a_split_album_gives_its_like_to_each_part(self):
        line = self.like()
        self.now += 10
        c, parts = database.conn(), {"F1\x1fa", "F1\x1fb"}
        c.execute("DELETE FROM albums WHERE id = 1")
        for n, k in enumerate(sorted(parts)):
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, 'Part', 'Artist', 'F1')", (50 + n, k))
        userdata.move_album_keys(c, {key(1): parts})
        c.commit()
        answer = self.send(line, self.tag("Rain", at=line["at"]))["lines"][0]
        self.assertEqual((answer["is"], "now_at" in answer), ("taken", False))
        self.assertEqual({k for _p, _k, k in self.likes()}, parts)
        self.assertEqual([self.tags(k) for k in parts], [{"Rain"}, {"Rain"}])

    def test_accents_written_another_way_are_the_same_name(self):
        c = database.conn()
        c.execute("UPDATE tracks SET path = 'E\u0301te\u0301/01.flac' WHERE id = 11")
        c.commit()
        self.assertEqual(self.send(self.like("\u00c9t\u00e9/01.flac", kind="track"))["lines"][0]["now_at"], "E\u0301te\u0301/01.flac")

    def test_an_album_that_is_away_keeps_what_was_said_of_it(self):
        self.assertEqual(self.said(self.like("Away\x1faway")), ["taken"])
        self.assertEqual(self.likes(), {("main", "album", "Away\x1faway")})


class WrongLinesTest(Outbox):
    def test_one_bad_line_does_not_hold_up_the_others(self):
        bad = [
            None, 7, {}, {"id": "short", "what": "like"}, {**self.like(), "id": "a" * 65}, {**self.like(), "on": 1}, {**self.like(), "kind": "artist"},
            {**self.like(), "at": "now"}, {**self.like(), "at": float("nan")}, {**self.like(), "at": True}, {**self.like(), "key": ""},
            {**self.like(), "key": "a\0b"}, {**self.like(), "key": "\ud800"}, {**self.like(), "key": "x" * 5000}, {**self.like(), "key": ["x"]},
            {**self.like(), "profile": None}, self.tag("  "), self.tag("\ud800"), {**self.tag("x"), "tag": 7}, self.heard(outcome="lost"),
            self.heard(heard=-1.0), {**self.heard(), "position": float("inf")}, {**self.heard(), "what": None}, {**self.heard(), "at": 10**400},
        ]  # fmt: skip
        self.assertEqual(self.said(*bad, self.like()), ["refused:line"] * len(bad) + ["taken"])
        self.assertEqual((self.ids_kept(), self.likes(), self.everything()["listens"]), (1, {("main", "album", key(1))}, []))

    def test_a_kind_of_line_from_a_newer_client_is_told_so(self):
        self.assertEqual(self.said({**self.like(), "what": "star"}), ["refused:unknown"])

    def test_odd_texts_do_no_harm(self):
        line = self.heard("F9/01.flac", title="\ud800", artist=7, album_title="x" * 9000, duration="long", device=None)
        self.assertEqual(self.said(line), ["taken"])
        self.assertEqual(self.rows("SELECT title, artist, length(album), duration FROM u.listens /* every profile */"), [("01.flac", "", 500, 0)])


class RouteTest(Outbox):
    def setUp(self):
        super().setUp()
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        self.address = httpd.server_address

    def post(self, body):
        c = http.client.HTTPConnection(*self.address, timeout=10)
        c.request("POST", "/api/outbox", body if isinstance(body, str) else json.dumps(body), {"Content-Type": "application/json"})
        r = c.getresponse()
        out = r.status, json.loads(r.read())
        c.close()
        return out

    def body(self, *lines, **more):
        return {"server": database.server_id(), "now": self.now, "before": None, "lines": list(lines), **more}

    def test_it_answers_each_line(self):
        line = self.like()
        self.assertEqual(self.post(self.body(line)), (200, {"now": self.now, "again": False, "lines": [{"id": line["id"], "is": "taken"}]}))

    def test_a_line_whose_id_cannot_be_written_does_not_hold_up_the_others(self):
        status, answer = self.post(self.body({**self.like(), "id": "\ud800"}, self.like()))
        self.assertEqual((status, [a["is"] for a in answer["lines"]]), (200, ["refused", "taken"]))

    def test_what_is_refused_whole_writes_nothing(self):
        for status, body in (
            (400, "no"), (400, {}), (400, self.body(now=None)), (400, self.body(lines={})), (400, self.body(before=3)), (400, self.body(server=None)),
            (409, self.body(self.like(), server="another")), (413, self.body(*[self.like() for _ in range(101)])), (413, "x" * 70_000),
        ):  # fmt: skip
            self.assertEqual(self.post(body)[0], status, body)
        self.assertEqual((self.ids_kept(), self.likes()), (0, set()))

    def test_a_hundred_real_lines_fit(self):
        line = self.heard("Music/Somebody With a Name/A rather long album title (Deluxe)/01 - A rather long song title.flac", title="A rather long song title",
                          artist="Somebody With a Name", album_title="A rather long album title (Deluxe)", duration=200.0)  # fmt: skip
        self.assertEqual(self.post(self.body(*[{**line, "id": self.id()} for _ in range(100)]))[0], 200)


class FoundLaterTest(Outbox):
    def test_what_was_said_of_an_album_not_yet_scanned_waits_for_it(self):
        self.send(self.like("New\x1fnew"))
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (60, 'New\x1fnew', 'New', 'Artist', 'New')")
        c.commit()
        self.assertTrue(database.get_album(60)["liked"])


if __name__ == "__main__":
    unittest.main()
