"""POST /api/outbox, the line "episode": how far somebody got in an episode without the server. The last word by time, for who follows it only."""

import time
from unittest import mock

import test_podcastrelay

from server import database, episodeahead, episodewave, hello, outbox, player, podcasts, profiles, renderers

TITLE, WHEN, LENGTH = "Harbour lights", 1_795_000_000, 3600


class EpisodeLineTest(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.n = 0
        for what, value in ((episodeahead, "_client_at"), (outbox, "_plays")):
            p = mock.patch.object(what, value, -1e9 if what is episodeahead else {})
            p.start()
            self.addCleanup(p.stop)
        self.change("UPDATE u.podcast_episodes SET title = ?, published = ?, duration = ? WHERE id = 1", TITLE, WHEN, LENGTH)

    def change(self, sql, *values):
        with database.lock():
            database.conn().execute(sql, values)
            database.conn().commit()

    def line(self, position=600.0, ago=60.0, **more):
        self.n += 1
        line = {"id": f"line-{self.n:020d}", "what": "episode", "at": time.time() - ago, "profile": "main", "podcast": 1, "episode": self.number}
        return {**line, "title": TITLE, "published": WHEN, "position": position, "played": False, **more}

    def said(self, *lines, only=""):
        got = outbox.take({"server": database.server_id(), "now": time.time(), "before": None, "lines": list(lines)}, only)
        return [a["is"] + (":" + a["why"] if "why" in a else "") for a in got["lines"]]

    def place(self, who="main"):
        rows = database.query("SELECT position, played FROM u.podcast_places WHERE profile = ? AND episode = 1", (who,))
        return (rows[0]["position"], rows[0]["played"]) if rows else None

    def test_a_place_is_taken_once(self):
        line = self.line(600.04)
        self.assertEqual(self.said(line), ["taken"])
        self.assertEqual(self.place(), (600.0, 0))
        self.assertEqual(self.said(line), ["known"])
        self.assertEqual(podcasts.begins_at(self.number, "main"), 595)
        self.assertFalse(podcasts.episode(self.number)["new"])

    def test_the_last_word_wins_in_whatever_order_it_comes(self):
        self.assertEqual(self.said(self.line(900, ago=100)), ["taken"])
        self.assertEqual(self.said(self.line(600, ago=200)), ["older"])
        self.assertEqual(self.place(), (900, 0))
        self.assertEqual(self.said(self.line(300, ago=50)), ["taken"], "going back is a word too")
        self.assertEqual(self.place(), (300, 0))

    def test_what_was_done_at_home_since_stays(self):
        podcasts.keep_place(self.number, "main", 1200, LENGTH, 0)
        self.assertEqual(self.said(self.line(600)), ["older"])
        podcasts.mark(self.number, True)
        self.assertEqual(self.said(self.line(700, ago=30)), ["older"])
        self.assertEqual(self.place(), (0, 1))

    def test_played(self):
        self.assertEqual(self.said(self.line(LENGTH - 60, ago=90)), ["taken"])
        self.assertEqual(self.place(), (0, 1), "the last minute is the end, as at home")
        self.assertEqual(self.said(self.line(0, ago=80)), ["taken"])
        self.assertEqual(self.place(), (0, 0), "said by hand: not played")
        self.assertEqual(self.said(self.line(100, ago=70, played=True)), ["taken"])
        self.assertEqual(self.place(), (0, 1))

    def test_the_day_it_was_listened_to(self):
        def day():
            rows = database.query("SELECT day FROM u.podcast_heard /* every profile */")
            return rows[0]["day"] if rows else None

        self.said(self.line(20, ago=90))
        self.assertIsNone(day(), "not half a minute")
        self.said(self.line(400, ago=3 * 86400))
        self.assertEqual(day(), podcasts.day(time.time() - 3 * 86400), "when it was, not when it is told")
        self.said(self.line(0, ago=10, played=True))
        self.assertEqual(day(), podcasts.day(time.time() - 10))

    def wanted(self, *steps, only="", who="main"):
        """What is asked for when these places are told one after the other: (seconds ago, position)."""
        outbox._plays.clear()
        self.change("DELETE FROM u.podcast_places /* every profile */")  # the last word by time is of this time
        with mock.patch.object(episodewave, "want") as want:
            for ago, position in steps:
                self.said(self.line(position, ago=ago, profile=who), only=only)
        return [c.args for c in want.call_args_list]

    def test_one_that_a_client_plays_by_itself_gets_its_waveform(self):
        """The server plays nothing then, and would never make one."""
        self.assertEqual(self.wanted((62, 1000), (31, 1031)), [(self.number, "main")])

    def test_a_place_alone_gets_none(self):
        self.assertEqual(self.wanted((1, 1000)), [])
        self.assertEqual(self.wanted((20, 1000), (1, 1018)), [], "not half a minute yet")
        self.assertEqual(self.wanted((20, 1000), (10, 2400), (1, 2410)), [], "moved by hand")
        self.assertEqual(self.wanted((20, 1000), (11, 1032)), [], "faster than anybody listens")
        self.assertEqual(self.wanted((15, 1000), (10, 1011), (5, 1022), (1, 1033)), [], "with two jumps in it")
        self.assertEqual(self.wanted((62, 1000), (31, 1000), (1, 1000)), [], "paused")
        self.assertEqual(self.wanted((900, 1000), (1, 1031)), [], "paused for long between them")
        self.assertEqual(self.wanted((9031, 1000), (9000, 1031)), [], "told later")

    def test_what_is_made_ahead_of_time_waits_while_a_client_plays(self):
        """Else its next place would end each one that was begun, and they count."""
        with mock.patch.object(episodeahead, "_client_at", -1e9), mock.patch.object(player, "in_use", return_value=False):
            self.assertEqual(self.wanted((60, 1000)), [])
            self.assertFalse(episodeahead._in_use())
            self.assertEqual(self.wanted((20, 1000), (1, 1018)), [])
            self.assertTrue(episodeahead._in_use())

    def test_nor_from_outside_nor_in_private(self):
        self.assertEqual(self.wanted((62, 1000), (31, 1031), only="main"), [])
        with mock.patch.object(profiles, "setting", return_value=True):
            self.assertEqual(self.wanted((62, 1100), (31, 1131)), [])

    def test_a_clock_ahead_is_never_the_last_word_for_good(self):
        self.assertEqual(self.said(self.line(600, ago=-9e6)), ["taken"])
        podcasts.keep_place(self.number, "main", 1200, LENGTH, time.time())
        self.assertEqual(self.place(), (1200, 0))
        self.assertLessEqual(database.query("SELECT changed FROM u.podcast_places /* every profile */")[0]["changed"], time.time())

    def test_only_who_follows_it(self):
        robin = profiles.add("Robin")
        self.assertEqual(self.said(self.line(profile=robin)), ["refused:episode"])
        self.assertIsNone(self.place(robin))
        self.assertEqual(self.said(self.line(profile="gone")), ["refused:profile"])
        self.assertEqual(self.said(self.line(), only=robin), ["refused:profile"], "from outside: one's own only")
        podcasts.remove(1)
        self.assertEqual(self.said(self.line()), ["refused:episode"])
        self.assertIsNone(self.place())

    def test_a_number_given_to_another_episode_since(self):
        """After a backup was put back, numbers can be given anew."""
        self.assertEqual(self.said(self.line(title="Another", published=WHEN + 1)), ["refused:episode"])
        self.assertEqual(self.said(self.line(podcast=2)), ["refused:episode"])
        self.assertIsNone(self.place())
        self.assertEqual(self.said(self.line(title="Harbour light")), ["taken"], "the publisher corrected its title")
        self.assertEqual(self.said(self.line(published=0, ago=10)), ["taken"], "or its date")

    def test_no_date_is_no_proof(self):
        self.change("UPDATE u.podcast_episodes SET published = 0 WHERE id = 1")
        self.assertEqual(self.said(self.line(title="Another", published=0)), ["refused:episode"])

    def test_no_title_is_no_proof(self):
        self.change("UPDATE u.podcast_episodes SET title = 'Untitled' WHERE id = 1")
        self.assertEqual(self.said(self.line(title="Untitled", published=1)), ["refused:episode"])
        self.assertEqual(self.said(self.line(title="Untitled")), ["taken"], "its date is")

    def test_one_that_left_the_feed_keeps_its_place(self):
        self.change("UPDATE u.podcast_episodes SET gone = ? WHERE id = 1", time.time())
        self.assertEqual(self.said(self.line()), ["taken"])
        self.assertEqual(podcasts.episode(self.number)["position"], 600)

    def test_what_makes_no_sense_leaves_no_trace(self):
        odd = [{"position": p} for p in (-1, "600", None, True, float("nan"), float("inf"), [])] + [{"played": p} for p in (1, None, "yes")] + [{"at": None}]
        self.assertEqual(self.said(*(self.line(**o) for o in odd)), ["refused:line"] * len(odd))
        odd = [{"episode": e} for e in (1, 0, -1, "1", None, True, 2**70, self.number + 1, float(self.number))]
        odd += [{"podcast": p} for p in ("1", None, True, 0, 2**70, 1.0)] + [{"title": t, "published": t} for t in (None, [], {}, "\ud800")]
        self.assertEqual(self.said(*(self.line(**o) for o in odd)), ["refused:episode"] * len(odd))
        self.assertIsNone(self.place())
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.outbox_seen")[0]["n"], 0)

    def test_a_place_beyond_any_length(self):
        self.change("UPDATE u.podcast_episodes SET duration = 0 WHERE id = 1")
        self.assertEqual(self.said(self.line(1e11)), ["taken"])
        self.assertEqual(self.place(), (podcasts.LONGEST, 0))

    def test_while_podcasts_are_off_the_client_keeps_it(self):
        self.assertIn("episode_lines", hello.answer()["can"])
        renderers.save_settings(podcasts=False)
        self.assertNotIn("episode_lines", hello.answer()["can"])
        line = self.line()
        self.assertEqual(self.said(line), ["refused:off"])
        self.assertIsNone(self.place())
        renderers.save_settings(podcasts=True)
        self.assertEqual(self.said(line), ["taken"], "the same line, sent again")

    def test_nothing_of_it_is_in_the_history(self):
        self.said(self.line())
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.listens /* every profile */")[0]["n"], 0)
