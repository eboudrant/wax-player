"""Listening history: one row per listen with its outcome, resume where it stopped, Back past the start of the queue
into the history, playing from the history, the size limit, plays recorded before the history existed."""

import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

from server import config, database, history, player, renderers, streammagic
from tests.test_player_logic import ScriptedRenderer


class HistoryTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.saved = (config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS)
        config.PUBLIC_HOST, renderers.SETTINGS_FILE = "127.0.0.1", root / "settings.json"
        player.POLL_SECONDS = 3600
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, genre, year) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 'Jazz', 1959)")
        for n in (1, 2, 3):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id, codec, sample_rate, bits)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1, 'flac', 44100, 16)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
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
        config.PUBLIC_HOST, renderers.SETTINGS_FILE, player.POLL_SECONDS = self.saved
        self.tmp.cleanup()

    def play_for(self, seconds, transport="PLAYING", start=0):
        """Polls once a second while the renderer plays, from `start` seconds into the track."""
        for i in range(seconds):
            self.clock += 1
            self.dev.transport, self.dev.rel, self.dev.dur = transport, start + i + 1, 200
            self.pl._poll()

    def rows(self):
        return database.query("SELECT title, outcome, position, listened, counted, genre, year, codec FROM u.listens ORDER BY id")

    def test_1_each_listen_is_a_row_with_how_it_ended(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(40)
        self.pl.next()  # skipped at 0:40
        self.play_for(196)  # Song 2 to the end: the renderer stops, the server starts Song 3
        self.clock += 1
        self.dev.transport, self.dev.rel = "STOPPED", 0
        self.pl._poll()
        self.play_for(120)
        self.pl.stop()  # stopped at 2:00
        self.clock += 1
        self.pl._poll()
        rows = self.rows()
        self.assertEqual([(r["title"], r["outcome"]) for r in rows], [("Song 1", "skipped"), ("Song 2", "finished"), ("Song 3", "stopped")])
        self.assertEqual(rows[0]["position"], 40)
        self.assertEqual(rows[2]["position"], 120)
        self.assertGreaterEqual(rows[1]["listened"], 190)
        self.assertEqual([r["counted"] for r in rows], [0, 1, 1], "a play counts past half the track (as before)")
        self.assertEqual((rows[0]["genre"], rows[0]["year"], rows[0]["codec"]), ("Jazz", 1959, "flac"), "copied from the album and the file")

    def test_2_an_open_listen_is_saved_while_playing_and_closed_after_a_restart(self):
        self.pl.play_tracks([1], 0)
        self.play_for(35)
        self.assertEqual(self.rows()[0]["outcome"], "playing")
        self.assertGreaterEqual(self.rows()[0]["position"], 30, "saved every 30 s, so a crash keeps it")
        history.setup(database.conn())  # what the next start does
        self.assertEqual(self.rows()[0]["outcome"], "stopped")

    def long_tracks(self):
        c = database.conn()
        c.execute("UPDATE tracks SET duration = 1200")
        c.commit()
        self.pl.queue_file = Path(self.tmp.name) / "queue.json"

    def restart(self):
        self.pl._save_queue()
        history.setup(database.conn())
        self.pl = player.Player(queue_file=self.pl.queue_file, poll=False, udn=self.dev.udn)
        self.pl.restore()

    def plays(self) -> int:
        """As the history's plays, and as the listening statistics add them up."""
        n = database.query("SELECT COUNT(*) AS n FROM u.plays")[0]["n"]
        self.assertEqual(sum(r["counted"] for r in self.rows()), n)
        return n

    def restarted(self, first, then, at=None) -> int:
        """The plays of a track of 20 minutes heard for `first` seconds, and after a restart of the server for `then` more."""
        self.long_tracks()
        self.pl.play_tracks([1, 2])
        self.play_for(first)
        self.restart()
        self.play_for(then, start=first if at is None else at)
        return self.plays()

    def test_a_restart_in_the_middle_of_a_track_makes_no_second_play(self):
        self.assertEqual(self.restarted(300, 300), 1)
        self.assertEqual(len(self.rows()), 1, "one listen")

    def test_what_was_heard_before_a_restart_counts(self):
        self.assertEqual(self.restarted(180, 180), 1, "4 minutes make a play, 3 before and 3 after are more")

    def test_a_track_started_over_after_a_restart_is_another_play(self):
        self.assertEqual(self.restarted(300, 250, at=0), 2)

    def test_too_little_before_and_after_a_restart_is_no_play(self):
        self.assertEqual(self.restarted(60, 60), 0)

    def test_a_track_picked_after_a_restart_is_another_play(self):
        """The page starts it, not the device by itself."""
        self.assertEqual(self.restarted(300, 0), 1)
        self.pl.play_tracks([1])
        self.play_for(250, start=300)
        self.assertEqual(self.plays(), 2)

    def test_two_restarts_in_one_track(self):
        self.assertEqual(self.restarted(300, 20), 1)
        self.restart()
        self.play_for(300, start=320)
        self.assertEqual(self.plays(), 1)

    def test_three_parts_that_make_one_play(self):
        self.assertEqual(self.restarted(100, 100), 0)
        self.restart()
        self.play_for(100, start=200)
        self.assertEqual(self.plays(), 1)

    def test_an_old_listen_of_the_next_track_is_not_what_the_restart_cut_off(self):
        """The device went on to it while the server was down, further on than it was stopped at a week ago."""
        for stopped_at, heard_now, plays in ((300, 360, 2), (230, 15, 0)):
            with self.subTest(stopped_at=stopped_at):
                database.conn().execute("DELETE FROM u.listens")
                database.conn().execute("DELETE FROM u.plays")
                self.long_tracks()
                self.pl.play_tracks([2])
                self.play_for(stopped_at)
                self.pl.stop()
                self.clock += 7 * 86400
                self.pl.play_tracks([1, 2])
                self.play_for(20)
                entry = self.pl.queue[1]
                self.restart()
                self.dev.uri = self.dev.uri.replace("/media/1.", "/media/2.").rpartition("=")[0] + f"={entry.entry}"
                self.play_for(heard_now, start=stopped_at + 5)
                self.assertEqual(self.rows()[-1]["title"], "Song 2")
                self.assertEqual(self.plays(), plays)

    def test_paused_over_a_restart_and_for_long(self):
        """A row of its own as after any long pause, but no second play."""
        self.long_tracks()
        self.pl.play_tracks([1])
        self.play_for(300)
        self.play_for(1, "PAUSED_PLAYBACK", start=299)
        self.restart()
        self.clock += 2 * 3600
        self.play_for(1, "PAUSED_PLAYBACK", start=299)
        self.play_for(300, start=300)
        self.assertEqual((self.plays(), len(self.rows())), (1, 2))

    def test_a_long_pause_without_a_restart_counts_once_in_the_statistics_too(self):
        self.long_tracks()
        self.pl.play_tracks([1])
        self.play_for(300)
        self.play_for(1, "PAUSED_PLAYBACK", start=299)
        self.clock += 2 * 3600
        self.play_for(1, "PAUSED_PLAYBACK", start=299)
        self.play_for(300, start=300)
        self.assertEqual((self.plays(), len(self.rows())), (1, 2))

    def test_3_a_long_pause_ends_the_listen(self):
        self.pl.play_tracks([1], 0)
        self.play_for(20)
        self.clock += 1
        self.dev.transport = "PAUSED_PLAYBACK"
        self.pl._poll()  # paused
        self.assertEqual(self.rows()[0]["outcome"], "playing", "a short pause keeps the listen open")
        self.clock += player.PAUSE_ENDS_LISTEN + 5
        self.pl._poll()
        self.assertEqual(self.rows()[0]["outcome"], "stopped")
        self.play_for(5, start=20)  # resumed later: a new listen of the same track
        self.assertEqual([r["outcome"] for r in self.rows()], ["stopped", "playing"])

    def test_4_play_resumes_where_the_track_stopped(self):
        self.pl.play_tracks([1, 2], 0)
        self.play_for(95)
        self.pl.stop()
        self.clock += 1
        self.pl._poll()
        self.assertEqual(history.resume_point(1), 95)
        with mock.patch.object(self.pl, "_seek_once_playing") as seek:
            self.pl.resume()
        seek.assert_called_once_with(95)
        self.assertEqual(history.resume_point(2), 0, "never played")

    def test_5_back_goes_past_the_start_of_the_queue_into_the_history(self):
        self.pl.play_tracks([3], 0)
        self.play_for(10)
        self.pl.play_tracks([2], 0)
        self.play_for(10)
        self.pl.play_tracks([1], 0)  # a new queue with only Song 1; history: Song 3, Song 2
        self.play_for(2)
        s = self.pl.previous()
        self.assertEqual(s["track"]["title"], "Song 2", "one step back: the previous listen")
        self.assertEqual(s["index"], 0)
        self.play_for(1)
        s = self.pl.previous()
        self.assertEqual(s["track"]["title"], "Song 3", "and further back on the next press")
        s = self.pl.next()
        self.assertEqual(s["track"]["title"], "Song 2", "Forward comes back towards the queue")
        s = self.pl.next()
        self.assertEqual(s["track"]["title"], "Song 1")
        self.assertTrue(self.pl.state()["has_previous"])

    def test_6_play_from_the_history_then_the_queue_goes_on(self):
        self.pl.play_tracks([1], 0)
        self.play_for(150)
        self.pl.stop()
        self.clock += 1
        self.pl._poll()
        self.pl.play_tracks([2, 3], 0)
        self.play_for(5)
        song1 = database.query("SELECT id FROM u.listens WHERE title = 'Song 1'")[0]["id"]
        with mock.patch.object(self.pl, "_seek_once_playing") as seek:
            s = self.pl.play_history(song1, resume=True)
        seek.assert_called_once_with(150)
        self.assertEqual(s["track"]["title"], "Song 1")
        self.assertEqual([self.pl.queue_view()["items"][i]["title"] for i in range(3)], ["Song 2", "Song 1", "Song 3"])

    def test_7_size_limit_removes_the_oldest_listens(self):
        c = database.conn()
        for i in range(100):
            c.execute(
                "INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at, outcome)"
                " VALUES ('A/01.flac', 'A\x1fa', ?, 'Artist', 'Album', ?, ?, 'finished')",
                (f"old {i}", i, i),
            )
        c.commit()
        with mock.patch.object(history, "ROW_BYTES", 400_000):  # 10 MB = 25 listens
            u = history.set_limit_mb(10)
        self.assertEqual(u["listens"], 25)
        self.assertEqual(database.query("SELECT MIN(title) AS t FROM u.listens WHERE title LIKE 'old 7%'")[0]["t"], "old 75")
        with self.assertRaises(ValueError):
            history.set_limit_mb(7)

    def test_8_plays_from_before_the_history_are_copied_once(self):
        c = database.conn()
        c.execute("DELETE FROM u.listens")
        c.execute(
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at)"
            " VALUES ('A/01.flac', 'A\x1fa', 'Song 1', 'Artist', 'Album', 200, 5000)"
        )
        c.execute("PRAGMA u.user_version = 0")  # a user.db from before the history
        c.commit()
        history.setup(c)
        history.setup(c)
        rows = self.rows()
        self.assertEqual(len(rows), 1)
        self.assertEqual((rows[0]["outcome"], rows[0]["counted"], rows[0]["listened"]), ("finished", 1, 200))
        c.execute("DELETE FROM u.listens")
        c.commit()
        history.setup(c)
        self.assertEqual(self.rows(), [], "an emptied history is not filled again with the old plays")

    def test_10_a_refused_skip_keeps_the_listen_open(self):
        self.pl.play_tracks([1, 2], 0)
        self.play_for(40)
        real = self.dev.call

        def refuse(service_type, action, **args):
            if action == "SetAVTransportURI":
                raise player.UpnpError("busy")
            return real(service_type, action, **args)

        self.dev.call = refuse
        with self.assertRaises(player.UpnpError):
            self.pl.next()
        self.dev.call = real
        self.play_for(5, start=40)
        self.assertEqual([r["outcome"] for r in self.rows()], ["playing"], "still the same listen of Song 1")

    def test_11_back_leaves_another_source_alone(self):
        self.pl.play_tracks([1], 0)
        self.play_for(10)
        self.pl.external = True  # the device plays its own radio (no StreamMagic control here)
        calls = len(self.dev.calls)
        self.pl.previous()
        self.assertEqual(self.dev.calls[calls:], [], "nothing sent to the device")

    def test_12_tracks_passed_through_quickly_are_not_kept(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(20)
        self.pl.next()
        self.play_for(2)  # Song 2 for 2 s only
        self.pl.next()
        self.play_for(10)
        self.assertEqual([(r["title"], r["outcome"]) for r in self.rows()], [("Song 1", "skipped"), ("Song 3", "playing")])

    def test_13_incognito_records_nothing(self):
        self.pl.play_tracks([1, 2, 3], 0)
        self.play_for(40)
        self.assertTrue(self.pl.set_incognito(True)["incognito"])
        self.play_for(150, start=40)  # past half of Song 1: not a play while incognito
        self.pl.next()
        self.play_for(150)
        self.pl.set_incognito(False)
        self.play_for(30, start=150)  # Song 2 started while incognito: still not recorded
        self.pl.next()
        self.play_for(120)
        rows = self.rows()
        self.assertEqual([(r["title"], r["outcome"], r["counted"]) for r in rows], [("Song 1", "stopped", 0), ("Song 3", "playing", 1)])
        self.assertEqual(rows[0]["position"], 40, "Song 1 kept up to where incognito was turned on")
        self.assertEqual([p["title"] for p in database.query("SELECT title FROM u.plays")], ["Song 3"])
        self.assertTrue(renderers.load_settings().get("incognito") is False)
        self.pl.set_incognito(True)
        self.assertTrue(player.Player(poll=False).incognito, "kept across restarts")

    def test_9_history_page(self):
        self.pl.play_tracks([1, 2, 3], 0)
        for _ in range(3):
            self.play_for(31)
            if self.pl.state()["has_next"]:
                self.pl.next()
        p = history.page(limit=2)
        self.assertEqual([it["title"] for it in p["items"]], ["Song 3", "Song 2"])
        self.assertEqual(p["items"][0]["album_id"], 1)
        rest = history.page(before=p["next_before"], limit=2)
        self.assertEqual([it["title"] for it in rest["items"]], ["Song 1"])
        self.assertIsNone(rest["next_before"])
        self.assertEqual(time.time(), self.clock)


class HistoryRulesTest(HistoryTest):
    """What goes into the history, what comes out of it again, and what stays as it was when a write fails."""

    def told(self, path="A/01.flac", **more):
        return {"path": path, "title": "Told title", "artist": "Told artist", "album": "Told album", "key": "k", "duration": 200, **more}

    def add(self, told=None, began=100.0, position=50.0, heard=50.0, outcome="stopped", who="main"):
        with database.lock():
            c = database.conn()
            history.add_listen(c, told or self.told(), who, began, began + heard, 0.0, position, heard, outcome, "phone")
            c.commit()

    def all(self, what="title, outcome, counted"):
        return [tuple(dict(r).values()) for r in database.query(f"SELECT {what} FROM u.listens /* every profile */ ORDER BY id")]

    def plays(self):
        return database.query("SELECT COUNT(*) AS n FROM u.plays /* every profile */")[0]["n"]

    def test_a_listen_told_later_gets_what_the_library_knows(self):
        self.add(position=199.0, heard=150.0, outcome="stopped")
        self.assertEqual(self.all("title, genre, year, outcome, counted"), [("Song 1", "Jazz", 1959, "finished", 1)])
        self.assertEqual(self.plays(), 1)

    def test_a_listen_of_a_track_that_left_keeps_the_words_it_came_with(self):
        self.add(self.told("gone.flac"), position=30.0, heard=30.0)
        self.assertEqual(self.all("title, artist, genre, year, outcome, counted"), [("Told title", "Told artist", "", 0, "stopped", 0)])
        self.assertEqual(self.plays(), 0)

    def test_one_that_was_only_passed_through_is_not_kept(self):
        self.add(heard=history.PASS_THROUGH - 1, position=5.0, outcome="skipped")
        self.assertEqual(self.all(), [])
        self.add(heard=history.PASS_THROUGH, position=40.0, outcome="skipped")
        self.assertEqual(len(self.all()), 1)

    def test_a_listen_of_a_track_not_in_the_library_is_not_begun(self):
        self.assertIsNone(history.open_listen(999, 0.0, "d"))
        self.assertEqual(self.all(), [])

    def test_play_goes_on_only_where_a_track_was_left_part_way(self):
        for position, outcome, expected in ((50.0, "stopped", 50.0), (50.0, "playing", 50.0), (50.0, "finished", 0.0), (9.0, "stopped", 0.0),
                                            (10.0, "stopped", 10.0), (190.0, "stopped", 0.0)):  # fmt: skip
            database.conn().execute("DELETE FROM u.listens /* every profile */")
            n = history.open_listen(1, 0.0, "d")
            history.update_listen(n, position, 20.0, False, outcome)
            self.assertEqual(history.resume_point(1), expected, (position, outcome))
        self.assertEqual(history.resume_point(2), 0.0)

    def test_back_leaves_out_the_track_that_is_on_and_those_that_left(self):
        for track in (2, 1, 1):
            history.update_listen(history.open_listen(track, 0.0, "d"), 50, 20, False, "stopped")
            self.clock += 10
        self.assertEqual(history.previous_playable(None, skip_track=1)["track_id"], 2)
        self.assertEqual(history.previous_playable(None)["track_id"], 1)
        self.assertIsNone(history.previous_playable(1, skip_track=1))

    def test_a_listen_that_the_start_cut_off_goes_on_only_where_the_device_is_past_it(self):
        n = history.open_listen(1, 0.0, "d")
        history.update_listen(n, 60.0, 60.0, False)
        self.addCleanup(history._cut.clear)
        history._cut[:] = []
        self.assertIsNone(history.cut_off(1, 70.0, "d"))
        self.assertEqual(history.cut_at(1, "d"), 0.0)
        history._cut[:] = [n]
        self.assertEqual(history.cut_at(1, "d"), self.clock)
        self.assertIsNone(history.cut_off(1, 50.0, "d"), "the track plays anew")
        self.assertIsNone(history.cut_off(1, 70.0, "other"))
        self.assertEqual(history._cut, [n])
        self.assertEqual(history.cut_off(1, 59.0, "d")["listened"], 60.0)
        self.assertEqual(history._cut, [], "once")
        history.discard(n)
        self.assertEqual(self.all(), [])

    def test_a_limit_that_is_none_of_the_choices_is_no_limit(self):
        renderers.save_settings(history_limit_mb=7)
        self.assertEqual(history.limit_mb(), 0)
        with self.assertRaises(ValueError):
            history.set_limit_mb(7)
        history.open_listen(1, 0.0, "d")
        self.assertEqual((history.prune(), len(self.all())), (0, 1))

    def test_a_start_that_fails_half_way_leaves_the_history_as_it_was(self):
        c = database.conn()
        history.open_listen(1, 0.0, "d")
        c.execute("UPDATE u.listens /* every profile */ SET began = NULL")
        c.commit()
        with mock.patch.object(history, "_in_order", side_effect=ValueError("odd")), self.assertRaises(ValueError):
            history.setup_began(c)
        self.assertFalse(c.in_transaction)
        self.assertEqual(self.all("began"), [(None,)])
        history.setup_began(c)
        self.assertEqual(self.all("began"), [(self.clock,)])


for name in [n for n in vars(HistoryTest) if n.startswith("test_")]:
    setattr(HistoryRulesTest, name, None)


if __name__ == "__main__":
    unittest.main()
