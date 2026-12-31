"""The waveform of a new episode before its first play (server/episodeahead.py): a pretend publisher, the real ffmpeg, an invented podcast."""

import shutil
import threading
import time
import unittest
from unittest import mock

import test_episodewave
import test_podcastrelay
from test_podcastfeed import feed, item

from server import backup, config, database, episodeahead, episodewave, loudness, outward, player, podcastrelay, podcasts, scanner

DAYS = 86_400.0
IDLE, OTHERS_WORK = episodeahead._idle, episodeahead._others_work


@unittest.skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
class Ahead(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.sound = test_episodewave.mp3()
        self.uses, self.opens = False, []  # something plays; the episodes that play openly
        for obj, name, value in (
            (episodewave, "_job", None),
            (episodewave, "_done", {}),
            (episodewave, "_fetched", []),
            (episodewave, "_seen", {}),
            (episodewave, "PACE", 1e9),
            (episodeahead, "_played_at", time.monotonic() - 3600),
            (episodeahead, "_idle", lambda: True),
            (episodeahead, "_others_work", lambda: False),
            (player, "in_use", lambda: self.uses),
            (player, "heard_openly", lambda number: number in self.opens),
        ):
            p = mock.patch.object(obj, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.sql("UPDATE u.podcast_follows /* every profile */ SET since = since - 90 * 86400")
        self.new(2)
        self.listened(0)

    def sql(self, sql, *args):
        with database.lock():
            database.conn().execute(sql, args)
            database.conn().commit()

    def new(self, *names, ago=2 * 3600.0):
        """The feed has these now, seen so long ago. The last one's number."""
        with database.lock():
            podcasts._store(
                database.conn(), 1, podcasts.podcastfeed.read(feed("".join(item(n) for n in {1, *names}))), mock.Mock(headers={}), time.time() - ago
            )
            database.conn().execute("UPDATE u.podcast_episodes SET published = 0, url = ?", (test_podcastrelay.URL,))
            database.conn().execute("UPDATE u.podcast_episodes SET seen = ? WHERE id = 1", (time.time() - 80 * DAYS,))
            database.conn().commit()
        self.newest = podcasts.number(database.query("SELECT MAX(id) AS n FROM u.podcast_episodes")[0]["n"])
        return self.newest

    def listened(self, days, who="main"):
        self.sql("DELETE FROM u.podcast_heard /* every profile */")
        with database.lock():
            podcasts.heard(database.conn(), who, 1, time.time() - days * DAYS)
            database.conn().commit()

    def rows(self, what="was"):
        return [r[what] for r in database.query("SELECT * FROM podcast_ahead ORDER BY id")]

    def forget_the_times(self, seconds=DAYS + 1):
        self.sql("UPDATE podcast_ahead SET begun = begun - ?", seconds)

    def fetched(self):
        return len([r for r in self.ranges() if r is None])

    # ── which ──

    def test_a_new_one_is_ready_before_its_first_play(self):
        self.assertTrue(episodeahead.step())
        self.assertIsNotNone(episodewave.get(self.newest, mine=True))
        self.assertIsNotNone(episodewave.levels(self.newest, mine=True))
        self.assertEqual((self.rows(), self.rows("size")), (["ready"], [len(self.sound)]))
        self.assertFalse(episodeahead.step(), "the one from before is no new one")
        self.assertEqual(self.fetched(), 1)
        self.assertEqual(list(episodewave.folder().glob("*")), [])

    def test_forty_days(self):
        self.listened(41)
        self.assertFalse(episodeahead.step())
        self.sql("DELETE FROM u.podcast_heard /* every profile */")
        self.assertFalse(episodeahead.step(), "followed, and never listened to")
        self.listened(39)
        self.assertTrue(episodeahead.step())

    def test_only_what_the_listener_follows_and_has_not_played(self):
        self.sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time())
        self.assertFalse(episodeahead.step())
        self.sql("UPDATE u.podcast_follows /* every profile */ SET ended = NULL")
        podcasts.mark(self.newest, True)
        self.assertFalse(episodeahead.step())
        podcasts.mark(self.newest, False)
        self.assertTrue(episodeahead.step())

    def test_a_feed_that_suddenly_has_many(self):
        self.new(*range(2, 30))
        self.assertEqual(len(episodeahead.candidates(time.time())), episodeahead.NEWEST)
        for _ in range(5):
            episodeahead.step()
        self.assertEqual(self.fetched(), 3)

    def test_not_an_old_one_nor_in_the_first_minutes(self):
        self.new(3, ago=200)
        self.assertEqual(len(episodeahead.candidates(time.time())), 0, "nobody is at the publisher's door at once")
        self.assertEqual(len(episodeahead.candidates(time.time() + 3700)), 1)
        self.assertEqual(episodeahead.candidates(time.time() + 8 * DAYS), [])
        self.sql("UPDATE u.podcast_episodes SET published = ?", int(time.time() - 100 * DAYS))
        self.assertEqual(episodeahead.candidates(time.time() + 3700), [], "an old one under a new key")

    # ── how much ──

    def test_new_keys_each_hour(self):
        for n in range(10, 20):
            self.new(n)
            episodeahead.step()
        self.assertEqual(self.fetched(), episodeahead.A_DAY)

    def test_files_that_always_fail_end_it_until_a_play(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404, b"")
        for n in range(10, 20):
            self.new(n)
            episodeahead.step()
            self.forget_the_times()
        self.assertEqual(self.rows(), ["failed"] * episodeahead.IN_A_ROW)
        episodeahead.played(self.newest)
        self.server.answers["/walk1.mp3"] = self.publisher
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows()[-1], "ready")

    def test_what_was_cut_off_here_is_not_held_against_it(self):
        self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES (?, ?, ?, 0, 'cut')", "e", podcasts.outline_key(
            database.query("SELECT feed FROM u.podcasts")[0]["feed"], ""), time.time() - 2 * DAYS)  # fmt: skip
        for _ in range(3):
            self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) SELECT episode, podcast, begun, 0, 'later' FROM podcast_ahead LIMIT 1")
        self.assertTrue(episodeahead.step())

    def test_something_goes_wrong_while_it_is_looked_after(self):
        self.slowly(lambda: None)
        with mock.patch.object(player, "in_use", side_effect=[False, OSError, False]), self.assertRaises(OSError):
            episodeahead.step()
        self.done()
        self.assertIsNone(episodewave._job)
        self.assertIsNone(episodewave.get(self.newest, mine=True))

    def test_an_episode_is_tried_three_times_in_all(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404, b"")
        for _ in range(6):
            episodeahead.step()
            self.forget_the_times()
            episodeahead.played(podcasts.number(1))
        self.assertEqual(len(self.rows()), episodeahead.TRIES)

    def test_three_that_the_server_did_not_survive_end_it_until_a_play(self):
        podcast = podcasts.outline_key(database.query("SELECT feed FROM u.podcasts")[0]["feed"], "")
        for n in range(3):
            self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES (?, ?, ?, 9, '')", f"e{n}", podcast, time.time() - 2 * DAYS)
        self.assertFalse(episodeahead.step())
        with mock.patch.object(episodeahead, "_open", 3):
            episodeahead.played(self.newest)
        self.assertEqual(self.rows(), ["played", "played", ""], "not the one that is under way")
        self.assertTrue(episodeahead.step())

    def test_a_play_does_not_take_the_tries_of_one_that_waits(self):
        with mock.patch.object(outward, "open", side_effect=outward.Refused("busy")):
            for _ in range(3):
                self.assertTrue(episodeahead.step())
                self.forget_the_times()
        episodeahead.played(podcasts.number(1))
        self.assertEqual(self.rows(), ["later"] * 3)
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows()[-1], "ready")

    def test_no_room_today_is_room_tomorrow(self):
        self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES ('e', 'p', ?, ?, 'ready')", time.time(), episodeahead.DAY - 100)
        for _ in range(5):
            episodeahead.step()
            self.sql("UPDATE podcast_ahead SET begun = begun - 3700 WHERE was = 'later'")
        self.assertEqual(self.rows(), ["ready"] + ["later"] * episodeahead.A_DAY, "and the publisher is not asked all the time")
        self.forget_the_times()
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows()[-1], "ready")

    def test_our_own_troubles_are_not_the_publishers(self):
        with mock.patch.object(episodewave, "_fetched", [(time.monotonic(), episodewave.DAY - 5000)]):
            self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows(), ["later"])

    def test_a_play_that_gets_another_file_need_not_wait(self):
        self.assertTrue(episodeahead.step())
        self.assertLessEqual(episodewave._done.get(self.newest, 0), time.monotonic())

    def test_a_line_that_is_broken_for_some_minutes(self):
        """What failed waits a day, else three minutes without the internet end it for the podcast."""
        with mock.patch.object(outward, "open", side_effect=outward.Refused("nothing")):
            self.assertEqual([episodeahead.step() for _ in range(4)], [True, False, False, False])
        self.assertEqual(self.rows(), ["failed"])
        self.forget_the_times(DAYS - 60)
        self.assertFalse(episodeahead.step())
        self.forget_the_times(120)
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows()[-1], "ready")

    def test_a_publisher_that_is_busy_for_some_minutes(self):
        with mock.patch.object(outward, "open", side_effect=outward.Refused("busy")):
            self.assertEqual([episodeahead.step() for _ in range(4)], [True, False, False, False])
        self.assertEqual(self.rows(), ["later"])
        self.forget_the_times(3700)
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows()[-1], "ready")

    def test_one_that_failed_at_a_play_today_waits_as_the_play_said(self):
        episodewave._keep(episodewave._key(self.newest), 0.0, None, episodewave.AGAIN, 0)
        due = database.query("SELECT due FROM podcast_outlines")
        self.assertFalse(episodeahead.step())
        self.assertEqual(database.query("SELECT due FROM podcast_outlines"), due)
        self.sql("UPDATE podcast_outlines SET due = ?", time.time() + 900 * DAYS)  # a clock that was wrong
        self.assertTrue(episodeahead.step())

    def test_ready_is_ready_also_the_day_after(self):
        episodeahead.step()
        self.sql("UPDATE podcast_outlines SET due = 0")
        self.forget_the_times()
        self.assertFalse(episodeahead.step())

    def test_a_server_that_is_asked_to_stop(self):
        self.sql("INSERT INTO podcast_ahead (id, episode, podcast, begun, size, was) VALUES (1, 'before', 'p', ?, 9, ''), (2, 'now', 'p', ?, 9, '')",
                 time.time() - 100, time.time())  # fmt: skip
        episodeahead.stop()
        self.assertEqual(self.rows(), ["", ""], "nothing is under way")
        with mock.patch.object(episodeahead, "_open", 2):
            episodeahead.stop()
        self.assertEqual((self.rows(), self.rows("size")), (["", "cut"], [9, 9]))

    def test_a_stop_does_not_wait_for_the_database(self):
        held, enough = threading.Event(), threading.Event()

        def scan():
            with database.lock():
                held.set()
                enough.wait(20)

        t = threading.Thread(target=scan)
        t.start()
        held.wait(5)
        try:
            for row, most in ((0, 0.5), (2, 4)):
                began = time.monotonic()
                with mock.patch.object(episodeahead, "_open", row):
                    episodeahead.stop()
                self.assertLess(time.monotonic() - began, most)
        finally:
            enough.set()
            t.join()

    def test_a_stop_while_it_is_fetched(self):
        self.slowly(episodeahead.stop)
        self.assertTrue(episodeahead.step())
        self.assertEqual((self.rows(), episodeahead._open), (["cut"], 0))

    def test_a_server_that_dies_in_the_middle(self):
        class Dies(BaseException):
            pass

        for n in range(5):
            with mock.patch.object(episodewave, "ahead", side_effect=Dies), mock.patch.object(episodeahead, "_write", self.dying(Dies)):
                try:
                    episodeahead.step()
                except Dies:
                    pass
            self.assertEqual(self.rows("size"), [len(self.sound)] * min(n + 1, 3), "with its whole size")
            self.forget_the_times()
        self.assertEqual(self.rows(), [""] * 3)

    def dying(self, how):
        """What is written after the death is not written."""
        real = episodeahead._write

        def write(sql, args):
            if "SET was" in sql:
                raise how
            return real(sql, args)

        return write

    def test_a_day_and_a_month_have_an_end(self):
        for ago, size in ((0.5, episodeahead.DAY), *((n, episodeahead.MONTH // 20) for n in range(2, 22))):
            self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES ('e', ?, ?, ?, 'ready')", str(ago), time.time() - ago * DAYS, size)
            if ago == 0.5:
                self.assertFalse(episodeahead.step())
                self.sql("DELETE FROM podcast_ahead")
        self.assertFalse(episodeahead.step())
        self.assertEqual(self.server.asked, [])
        self.sql("DELETE FROM podcast_ahead WHERE podcast = '2'")
        with mock.patch.object(episodeahead, "MONTH", sum(self.rows("size")) + 100):
            self.assertTrue(episodeahead.step())
        self.assertEqual((self.rows()[-1], self.fetched()), ("later", 0), "too large for what is left")

    def test_another_file_at_each_request(self):
        self.assertTrue(episodeahead.step())
        self.sql("UPDATE podcast_ahead SET episode = 'one before', begun = begun - 90000, was = 'unfit'")
        self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) SELECT ?, podcast, begun, size, 'ready' FROM podcast_ahead",
                 episodewave._key(self.newest))  # fmt: skip
        podcastrelay._known[self.newest] = podcastrelay.File("a", "a", 7, "", "audio/mpeg", "v"), time.monotonic()
        episodeahead.played(self.newest)
        self.assertEqual(self.rows(), ["unfit", "unfit"])
        self.new(5)
        self.assertFalse(episodeahead.step(), "work for nothing")

    # ── when ──

    def test_only_when_all_is_quiet(self):
        for obj, name, value in ((episodeahead, "_idle", lambda: False), (episodeahead, "_others_work", lambda: True), (config, "WAVEFORM", False),
                                 (config, "METADATA_ONLINE", False), (episodeahead, "_played_at", time.monotonic() - 500),
                                 (episodewave, "_job", mock.Mock()), (podcasts, "is_on", lambda: False)):  # fmt: skip
            with self.subTest(name), mock.patch.object(obj, name, value):
                self.assertFalse(episodeahead.step())
        self.uses = True
        self.assertFalse(episodeahead.step())
        self.uses = False
        self.assertFalse(episodeahead.step(), "it played a moment ago")
        self.assertEqual((self.server.asked, self.rows()), ([], []))

    def test_the_real_signs_of_work_can_be_asked(self):
        self.assertFalse(OTHERS_WORK())
        for module, name in ((scanner, "state"), (loudness, "state"), (backup, "status")):
            with self.subTest(module.__name__), mock.patch.object(module, name, lambda: {"running": True}):
                self.assertTrue(OTHERS_WORK())
        self.assertIn("running", scanner.state())
        with mock.patch.object(episodeahead.os, "getloadavg", return_value=(0, 1000, 0), create=True):
            self.assertFalse(IDLE())
        with mock.patch.object(episodeahead.os, "getloadavg", side_effect=AttributeError, create=True):
            self.assertTrue(IDLE())

    def slowly(self, meanwhile):
        """`meanwhile` happens once the first bytes are here; the rest comes for some seconds."""

        def publisher(h):
            if h.headers.get("Range"):
                return self.publisher(h)
            h.send_response(200)
            h.send_header("Content-Length", str(len(self.sound)))
            h.end_headers()
            part = len(self.sound) // 30 + 1
            for i in range(30):
                h.wfile.write(self.sound[i * part : (i + 1) * part])
                h.wfile.flush()
                if i == 2:
                    meanwhile()
                time.sleep(0.12)

        self.server.answers["/walk1.mp3"] = publisher

    def test_a_play_ends_it_at_once_and_need_not_wait(self):
        self.slowly(lambda: setattr(self, "uses", True))
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows(), ["cut"])
        self.assertLess(self.rows("size")[0], len(self.sound))
        self.assertIsNone(episodewave.get(self.newest, mine=True))
        self.server.answers["/walk1.mp3"] = self.publisher
        episodewave.want(self.newest, "main")
        self.done()
        self.assertIsNotNone(episodewave.get(self.newest, mine=True))

    def done(self):
        until = time.monotonic() + 20
        while episodewave._job and time.monotonic() < until:
            time.sleep(0.02)

    def test_a_play_that_is_seen_first_takes_it_over(self):
        """`want`, before the thread here looks. From then on it is as if a play had begun it: written down for a server that dies now."""
        seen = []

        def begins():
            episodewave.want(self.newest, "main")
            seen.extend([episodewave._job.ahead, database.query("SELECT due FROM podcast_outlines")[0]["due"] > time.time() + 80_000])

        self.slowly(begins)
        self.assertTrue(episodeahead.step())
        self.assertEqual((seen, self.rows()), ([False, True], ["ready"]))

    def test_a_play_of_another_one_ends_it(self):
        self.slowly(lambda: episodewave.want(podcasts.number(1), "main"))
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows(), ["cut"])

    def test_one_that_ends_is_not_taken_over(self):
        job = episodewave._Job(self.newest, "k", ahead=True)
        with mock.patch.object(episodewave, "_job", job):
            job.ends = True
            self.assertFalse(episodewave.take_over(self.newest))
            job.ends = False
            self.assertTrue(episodewave.take_over(self.newest))

    def test_the_quiet_begins_after_the_play_that_took_it_over(self):
        def begins():
            self.uses, self.opens = True, [self.newest]

        self.slowly(begins)
        episodeahead.step()
        self.assertLess(time.monotonic() - episodeahead._played_at, 1.5)

    def test_the_very_one_goes_on_for_its_play(self):
        def begins():
            self.uses, self.opens = True, [self.newest]

        self.slowly(begins)
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows(), ["ready"])
        self.assertIsNotNone(episodewave.levels(self.newest, mine=True))
        self.assertEqual(self.fetched(), 1)

    def test_its_play_that_fails_waits_as_any(self):
        def begins():
            self.uses, self.opens = True, [self.newest]

        self.sound = b"ID3\x04" + bytes(300_000)
        self.slowly(begins)
        self.assertTrue(episodeahead.step())
        self.assertGreater(database.query("SELECT due FROM podcast_outlines")[0]["due"], time.time() + 80_000)

    def test_in_private_it_ends(self):
        self.slowly(lambda: setattr(self, "uses", True))  # not among those that play openly
        episodeahead.step()
        self.assertEqual(self.rows(), ["cut"])

    def test_nobody_follows_any_more(self):
        self.slowly(lambda: self.sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time()))
        episodeahead.step()
        self.assertEqual(self.rows(), ["cut"])

    def test_switched_off_in_the_middle(self):
        self.slowly(lambda: player.switch_podcasts(False))
        episodeahead.step()
        self.assertEqual(self.rows(), ["cut"])

    # ── at the publisher ──

    def test_it_takes_nobodys_place(self):
        taken = [outward.EPISODE.room.acquire(blocking=False) for _ in range(4)]
        try:
            with mock.patch.object(podcastrelay, "_make_room") as makes:
                self.assertTrue(episodeahead.step())
                makes.assert_not_called()
        finally:
            for _ in taken:
                outward.EPISODE.room.release()
        self.assertEqual((self.rows(), podcastrelay._missed), (["later"], {}))

    def test_a_play_is_not_told_that_it_was_gone(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(404, b"")
        self.assertTrue(episodeahead.step())
        self.assertEqual((self.rows(), podcastrelay._missed), (["failed"], {}))

    def test_only_kinds_that_podcasts_are(self):
        self.sound = test_episodewave.sound("-f", "flac")
        self.assertTrue(episodeahead.step())
        self.assertEqual((self.rows(), self.fetched()), (["failed"], 0))
        self.assertEqual(podcastrelay._missed, {}, "a play is not told so")

    def test_ffmpeg_has_an_end_to_its_memory(self):
        command = episodewave._command(self.root / "x", "audio/mpeg")
        self.assertEqual(command[command.index("-max_alloc") + 1], "100000000")
        self.assertLess(command.index("-max_alloc"), command.index("-i"))

    # ── what is kept of the listening ──

    def test_the_day_is_all_that_is_kept(self):
        self.sql("DELETE FROM u.podcast_heard /* every profile */")
        podcasts.heard_now(self.newest, "main")
        [row] = database.query("SELECT * FROM u.podcast_heard /* every profile */")
        self.assertEqual(row, {"profile": "main", "podcast": 1, "day": podcasts.day(time.time())})
        with database.lock():
            podcasts.heard(database.conn(), "main", 1, time.time() - 9 * DAYS)  # told late
            podcasts.heard(database.conn(), "main", 1, time.time() + 9 * DAYS)  # a clock that is wrong
            podcasts.heard(database.conn(), "nobody", 1, time.time())  # who does not follow it
            database.conn().commit()
        self.assertEqual(database.query("SELECT * FROM u.podcast_heard /* every profile */"), [row])

    def test_a_day_in_the_future_is_none(self):
        """The clock was wrong when it was written: else it would hold for ever."""
        self.sql("UPDATE u.podcast_heard /* every profile */ SET day = day + 900")
        self.assertFalse(episodeahead.step())
        podcasts.heard_now(self.newest, "main")
        self.assertEqual(database.query("SELECT day FROM u.podcast_heard /* every profile */"), [{"day": podcasts.day(time.time())}])
        self.sql("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES ('e', 'p', ?, ?, '')", time.time() + 900 * DAYS, episodeahead.DAY)
        self.assertTrue(episodeahead.step())
        self.assertEqual(self.rows(), ["ready"])

    def test_it_goes_with_the_follow(self):
        self.sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time() - 31 * DAYS)
        with database.lock():
            podcasts.tidy(database.conn())
            database.conn().commit()
        self.assertEqual(database.query("SELECT * FROM u.podcast_heard /* every profile */"), [])

    def test_the_first_start_takes_the_days_from_the_places(self):
        self.sql("DROP TABLE u.podcast_heard")
        now = time.time()
        for who, position, played, at in (
            ("main", 29, 0, now),
            ("second", 31, 0, now - 5 * DAYS),
            ("third", 0, 1, now - 9 * DAYS),
            ("fourth", 90, 0, now + DAYS),
        ):
            self.sql("INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (?, 1, ?, ?, ?)", who, position, played, at)
        self.sql("INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES ('second', 2, 40, 0, ?)", now - 7 * DAYS)
        for _ in range(2):
            with database.lock():
                podcasts.setup(database.conn())
            days = [(r["profile"], r["day"]) for r in database.query("SELECT * FROM u.podcast_heard /* every profile */ ORDER BY day")]
            self.assertEqual(days, [("third", podcasts.day(now - 9 * DAYS)), ("second", podcasts.day(now - 5 * DAYS))])
            podcasts.heard_now(self.newest, "main")  # the second start does not fill it again
            self.sql("DELETE FROM u.podcast_heard /* every profile */ WHERE profile = 'main'")


if __name__ == "__main__":
    unittest.main()
