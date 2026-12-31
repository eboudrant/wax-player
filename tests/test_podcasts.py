"""Podcasts (server/podcasts.py): one row for the house, and each profile its own. Every podcast here is invented."""

import http.client
import json
import sqlite3
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import config, database, outward, podcasts, podcasttitles, profiles, renderers
from tests.test_podcastfeed import feed, item

FEED = "https://files.example/feed.xml?key=secret"
PAGE = '<html><head><link rel="alternate" type="application/rss+xml" href="{}"></head><body></body></html>'


class Podcasts(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.web, self.asked = {}, []
        for target, name, value in (
            (config, "DATA_DIR", self.root),
            (renderers, "SETTINGS_FILE", self.root / "settings.json"),
            (podcasts, "_read", self._read),
            (podcasts, "_found", {}),
            (podcasts, "_unwritten", {}),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.open()
        self.addCleanup(self._close)
        self.sam = profiles.add("Sam")

    def open(self):
        database.connect(self.root / "library.db", self.root / "user.db")

    @staticmethod
    def _close():
        database.conn().close()
        database._conn = None
        profiles._known = {profiles.MAIN}

    def _read(self, address, known=None):
        """Instead of the internet: self.web says what is where, bytes or why not."""
        self.asked.append((address, known))
        there = self.web.get(address, "nothing")
        if isinstance(there, str):
            raise outward.Refused(there)
        headers = http.client.HTTPMessage()
        status = 200
        if isinstance(there, tuple):
            there, tag = there
            headers["ETag"] = tag
            status = 304 if known and known["If-None-Match"] == tag else 200
        return mock.Mock(at=address, status=status, headers=headers), b"" if status == 304 else there

    def follow(self, items=None, address=FEED):
        if items is not None:
            self.web[address] = feed(items)
        return podcasts.add(podcasts.look(address)["found"])

    def titles(self, podcast, **how):
        return [e["title"][-1] for e in podcasts.get(podcast, **how)["items"]]

    def refused(self, status, what, *args):
        with self.assertRaises(podcasts.PodcastError) as e:
            what(*args)
        self.assertEqual(e.exception.status, status)
        self.assertNotIn("example", str(e.exception))
        self.assertNotIn("secret", str(e.exception))

    # ── adding ──

    def test_a_look_that_is_asked_for_begins_at_once(self):
        self.follow(item(1))
        podcasts._wake.clear()
        podcasts.check()
        self.assertTrue(podcasts._wake.is_set())

    def test_a_page_leads_to_its_feed(self):
        self.web = {"https://radio.example/show": PAGE.format("/feed").encode(), "https://radio.example/feed": feed(item(1) + item(2))}
        seen = podcasts.look(" radio.example/show ")
        self.assertEqual((seen["title"], seen["episodes"]), ("The Tidewater Hour", 2))
        self.assertEqual(podcasts.listing()["podcasts"], [])  # nothing is stored yet
        self.assertEqual(podcasts.add(seen["found"])["episodes"], 2)
        self.assertEqual(podcasts.get(1)["feed"], "https://radio.example/feed")

    def test_one_address_one_podcast(self):
        self.web = {"https://radio.example/show": PAGE.format("http://files.example/feed").encode(), "https://files.example/feed": feed(item(1))}
        for link in (
            "radio.example/show",
            "https://files.example/feed",
            "http://files.example/feed",
            "feed://files.example/feed",
            "feed:https://files.example/feed",
            "files.example/feed",
        ):
            with mock.patch.object(podcasts, "MOST_OF_ONE", 1), mock.patch.object(podcasts, "MOST", 1):  # the same one always has room
                self.assertEqual(podcasts.add(podcasts.look(link)["found"])["id"], 1, link)

    def test_a_page_of_news_names_the_podcast_later(self):
        head = "".join(PAGE.format(f"/{n}") for n in ("gone", "news", "show"))
        self.web = {
            "https://radio.example/": head.replace("<body></body>", "").encode(),
            "https://radio.example/news": feed(),
            "https://radio.example/show": feed(item(1)),
        }
        self.assertEqual(podcasts.add(podcasts.look("radio.example/")["found"])["episodes"], 1)
        self.assertEqual(podcasts.get(1)["feed"], "https://radio.example/show")

    def test_what_is_no_podcast(self):
        self.web = {
            "https://a.example/": b"<html>",
            "https://b.example/": feed(),
            "https://c.example/": PAGE.format("/x").encode(),
            "https://c.example/x": b"<html>",
        }
        for link, status in (("a.example/", 404), ("b.example/", 404), ("c.example/", 404), ("d.example/", 502), ("", 400), (None, 400), (7, 400)):
            self.refused(status, podcasts.look, link)

    def test_the_word_counts_once_and_for_one_person(self):
        self.web[FEED] = feed(item(1))
        found = podcasts.look(FEED)["found"]
        with profiles.use(self.sam):
            self.refused(410, podcasts.add, found)
        podcasts.add(found)
        for word in (found, "", None, 3, ["x"]):
            self.refused(410, podcasts.add, word)
        words = [podcasts.look(FEED)["found"] for _ in range(7)]
        self.assertEqual(len(podcasts._found), podcasts.WORDS)
        self.refused(410, podcasts.add, words[0])
        with mock.patch.object(podcasts.time, "time", lambda: time.monotonic() + 1e10):
            self.refused(410, podcasts.add, words[-1])

    def test_limits(self):
        with mock.patch.object(podcasts, "MOST_OF_ONE", 1):
            self.follow(item(1))
            self.web["https://b.example/"] = feed(item(1))
            self.refused(409, podcasts.add, podcasts.look("https://b.example/")["found"])
        with mock.patch.object(podcasts, "MOST", 1), profiles.use(self.sam):
            self.follow()  # the server has it already
            self.refused(409, podcasts.add, podcasts.look("https://b.example/")["found"])

    # ── each their own ──

    def test_only_who_follows_it_sees_it(self):
        self.follow(item(1) + item(2))
        n = podcasts.get(1)["items"][0]["id"]
        with profiles.use(self.sam):
            for what in (
                lambda: podcasts.get(1),
                lambda: podcasts.episode(n),
                lambda: podcasts.mark(n, True),
                lambda: podcasts.remove(1),
                lambda: podcasts.restore(1),
            ):
                with self.assertRaises(podcasts.NotHere):
                    what()
            self.assertEqual(podcasts.listing(), {"podcasts": [], "go_on": None})
            self.assertNotIn("follow", json.dumps(podcasts.look(FEED)))  # nor that somebody else has it
        for wrong in (0, -1, 2, "1", None, True, 1.0, 10**30):
            with self.assertRaises(podcasts.NotHere):
                podcasts.get(wrong)
        for wrong in (0, 1, n + 9, podcasts.NUMBERS, str(n), True, 10**30):
            with self.assertRaises(podcasts.NotHere):
                podcasts.episode(wrong)

    def test_one_feed_for_two_and_places_of_their_own(self):
        self.follow(item(1) + item(2))
        with profiles.use(self.sam):
            self.assertEqual(self.follow()["id"], 1)
            podcasts.mark(podcasts.get(1)["items"][0]["id"], True)
            self.assertEqual([e["played"] for e in podcasts.get(1)["items"]], [True, False])
        self.assertEqual([e["played"] for e in podcasts.get(1)["items"]], [False, False])
        self.assertEqual(len(database.query("SELECT 1 FROM u.podcasts")), 1)

    def test_the_whole_address_stays_at_home(self):
        self.follow(item(1))
        self.assertEqual(podcasts.get(1)["feed"], FEED)
        far = podcasts.get(1, outside=True)
        self.assertEqual(far["host"], "files.example")
        self.assertNotIn("secret", json.dumps(far))

    # ── new ones ──

    def test_only_the_newest_is_new_at_first_then_what_comes(self):
        self.assertEqual(self.follow(item(1) + item(2) + item(9, length="12"))["new"], 1)  # no advert
        self.assertEqual(self.titles(1, only_new=True), ["2"])
        self.web[FEED] = feed(item(1) + item(2) + item(4) + item(3, year=2099))
        podcasts.refresh(1)
        self.assertEqual((self.titles(1), self.titles(1, only_new=True)), (["3", "4", "2", "1"], ["3", "2"]))  # 4 came late, and is old
        n = podcasts.get(1)["items"][0]["id"]
        podcasts.mark(n, True)
        self.assertEqual(podcasts.listing()["podcasts"][0]["new"], 1)
        self.assertFalse(podcasts.mark(n, False)["new"])

    def test_nothing_new_costs_nothing(self):
        self.web[FEED] = (feed(item(1)), '"v1"')
        self.follow()
        podcasts.refresh(1)
        self.assertEqual(self.asked[-1], (FEED, {"If-None-Match": '"v1"', "If-Modified-Since": None}))
        self.assertEqual(self.titles(1), ["1"])

    def test_a_feed_that_fails_takes_nothing_away(self):
        self.follow(item(1) + item(2))
        dues = []
        for bad in ("gone", b"<html>", "slow", "nothing", "nothing", "nothing", "nothing"):
            self.web[FEED] = bad
            with self.assertLogs("wax-player", "INFO") as said:
                podcasts.refresh(1)
            self.assertNotIn("example", "".join(said.output))
            dues.append(round(database.query("SELECT due FROM u.podcasts")[0]["due"] - time.time()) // 3600)
        self.assertEqual((self.titles(1), podcasts.listing()["podcasts"][0]["trouble"]), (["2", "1"], True))
        self.assertEqual(dues[:3], [2, 4, 8])
        self.assertLessEqual(max(dues), 26)
        self.web[FEED] = feed()  # there, and empty
        podcasts.refresh(1)
        self.assertEqual((self.titles(1), podcasts.listing()["podcasts"][0]["trouble"]), (["2", "1"], False))

    def test_an_episode_that_left_stays_for_who_has_a_place(self):
        self.follow(item(1) + item(2) + item(3))
        ids = {e["title"][-1]: e["id"] for e in podcasts.get(1)["items"]}
        podcasts.mark(ids["1"], True)
        self.web[FEED] = feed(item(3))
        podcasts.refresh(1)
        self.assertEqual([(e["title"][-1], e["gone"]) for e in podcasts.get(1)["items"]], [("3", False), ("1", True)])
        self.web[FEED] = feed(item(1) + item(2) + item(3))
        podcasts.refresh(1)
        now = {e["title"][-1]: e["id"] for e in podcasts.get(1)["items"]}
        self.assertEqual((now, self.titles(1, only_new=True)), (ids, ["3"]))  # the same ones, and no old one is new
        self.web[FEED] = feed(item(3))
        podcasts.refresh(1)
        database.conn().execute("UPDATE u.podcast_episodes SET gone = gone - 31 * 86400")
        podcasts.refresh(1)
        self.web[FEED] = feed(item(1) + item(2) + item(3))
        podcasts.refresh(1)
        now = {e["title"][-1]: e["id"] for e in podcasts.get(1)["items"]}
        self.assertEqual(now["1"], ids["1"])
        self.assertNotIn(now["2"], ids.values())  # a number is never used again

    def test_a_feed_that_names_its_episodes_anew_each_time(self):
        words = "<description>Along the harbour</description>"
        self.follow(item(1, words) + item(2, words) + item(3, words))
        kept = podcasts.get(1)["items"][0]["id"]
        podcasts.mark(kept, True)
        with mock.patch.object(podcasts.podcastfeed, "MOST", 4):
            for n in range(6):
                self.web[FEED] = feed("".join(item(k, words).replace(f"walk-{k}<", f"walk-{k}-{n}<") for k in (1, 2, 3)))
                podcasts.refresh(1)
        rows = database.query("SELECT id, gone, notes FROM u.podcast_episodes ORDER BY id")
        self.assertEqual([r["notes"] for r in rows if r["gone"] is None], ["Along the harbour"] * 3)
        left = [r for r in rows if r["gone"] is not None]
        self.assertEqual((len(left), [r["id"] for r in left if r["notes"]]), (5, [podcasts._row(kept)]))  # four, and the one with a place
        self.web[FEED] = feed(item(1, words).replace("walk-1<", "walk-1-4<"))
        podcasts.refresh(1)
        self.assertEqual(podcasts.episode(podcasts.get(1)["items"][0]["id"])["notes"], "Along the harbour")  # back, with its notes

    def test_an_error_while_storing_leaves_nothing_half_done(self):
        self.follow(item(1) + item(2))
        self.web[FEED] = feed(item(3))
        with mock.patch.object(podcasts, "_said", return_value=object()), self.assertLogs("wax-player", "INFO"):  # nothing that a database takes
            podcasts.refresh(1)
        self.assertFalse(database.conn().in_transaction)
        self.assertEqual(self.titles(1), ["2", "1"])
        self.assertGreater(database.query("SELECT due FROM u.podcasts")[0]["due"], time.time() + 3600)

    def test_a_podcast_that_nobody_followed_is_read_again(self):
        self.follow(item(1))
        podcasts.remove(1)
        with profiles.use(self.sam):
            self.assertEqual(self.follow(item(1) + item(2))["episodes"], 2)
            self.assertEqual(self.titles(1, only_new=True), ["2"])

    def test_one_that_fails_in_an_unforeseen_way_does_not_hold_the_others(self):
        self.follow(item(1))
        self.follow(item(1), "https://b.example/")
        for where in ("_read", "_store"):
            database.conn().execute("UPDATE u.podcasts SET due = id")
            database.conn().commit()
            with mock.patch.object(podcasts, where, side_effect=AssertionError("https://secret.example")), self.assertLogs("wax-player", "INFO") as said:
                podcasts.due_step()
                podcasts.due_step()
            self.assertFalse(podcasts.due_step(), where)
            self.assertNotIn("secret", "".join(said.output))

    def test_a_full_disk_does_not_ask_again_and_again(self):
        """And the one that waits does not hold up the others behind it."""
        self.follow(item(1))
        self.follow(item(1), "https://b.example/")
        database.conn().execute("UPDATE u.podcasts SET due = id")
        database.conn().commit()
        self.asked.clear()
        database.conn().execute("PRAGMA query_only = ON")
        for _ in range(2):
            with self.assertRaises(sqlite3.OperationalError):
                podcasts.due_step()
        self.assertFalse(podcasts.due_step())
        self.assertEqual(len(self.asked), 2)
        database.conn().execute("PRAGMA query_only = OFF")
        self.assertFalse(podcasts.due_step(), "not at once")
        for podcast in podcasts._unwritten:
            podcasts._unwritten[podcast] = 0.0  # later
        self.assertTrue(podcasts.due_step())
        self.assertTrue(podcasts.due_step())
        self.assertEqual((podcasts._unwritten, podcasts.due_step()), ({}, False))

    def test_a_server_without_the_internet(self):
        self.web[FEED] = feed(item(1))
        found = podcasts.look(FEED)["found"]
        with mock.patch.object(config, "METADATA_ONLINE", False):
            self.refused(409, podcasts.look, FEED)
            self.refused(409, podcasts.add, found)
        self.assertEqual(podcasts.add(found)["id"], 1)

    def test_the_word_stays_good_when_it_was_too_busy(self):
        self.web[FEED] = feed(item(1))
        found = podcasts.look(FEED)["found"]
        self.web[FEED] = "busy"
        self.refused(503, podcasts.add, found)
        self.web[FEED] = feed(item(1))
        self.assertEqual(podcasts.add(found)["id"], 1)

    def test_what_is_due(self):
        self.follow(item(1))
        self.assertFalse(podcasts.due_step())
        podcasts.check()
        self.assertFalse(podcasts.due_step())  # read a moment ago
        database.conn().execute("UPDATE u.podcasts SET looked = looked - 100")
        podcasts.check()
        self.assertTrue(podcasts.due_step())
        database.conn().execute("UPDATE u.podcasts SET due = 0")
        podcasts.remove(1)
        self.assertFalse(podcasts.due_step())  # nobody follows it

    # ── reading ──

    def test_pages_of_episodes(self):
        with mock.patch.object(podcasts, "PAGE", 2):
            self.follow("".join(item(n) for n in range(1, 6)))
            self.assertEqual(
                [(self.titles(1, start=s), podcasts.get(1, start=s)["more"]) for s in (0, 2, 4)], [(["5", "4"], True), (["3", "2"], True), (["1"], False)]
            )

    def test_notes_with_where_their_links_lead(self):
        self.follow(item(1, "<description>&lt;a href='https://other.example/x'&gt;files.example&lt;/a&gt;</description>"))
        e = podcasts.episode(podcasts.get(1)["items"][0]["id"])
        self.assertEqual((e["notes"], e["links"]), ("files.example", [{"url": "https://other.example/x", "host": "other.example"}]))

    # ── taking away ──

    def test_it_can_come_back_with_its_places(self):
        self.follow(item(1) + item(2))
        n = podcasts.get(1)["items"][1]["id"]
        podcasts.mark(n, True)
        podcasts.remove(1)
        self.assertEqual(podcasts.listing()["podcasts"], [])
        self.assertEqual(podcasts.restore(1)["episodes"], 2)
        self.assertTrue(podcasts.episode(n)["played"])
        podcasts.remove(1)
        self.follow()  # or by adding it again
        self.assertTrue(podcasts.episode(n)["played"])
        podcasts.remove(1)
        database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
        with self.assertRaises(podcasts.NotHere):  # too late, also before it is tidied up
            podcasts.restore(1)

    def test_after_30_days_it_goes_for_good(self):
        self.follow(item(1))
        with profiles.use(self.sam):
            self.follow()
            podcasts.mark(podcasts.get(1)["items"][0]["id"], True)
            podcasts.remove(1)
        database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
        podcasts.tidy(database.conn())
        self.assertEqual(database.query("SELECT 1 FROM u.podcast_places /* every profile */"), [])
        self.assertEqual(self.titles(1), ["1"])  # the other one follows it still
        podcasts.remove(1)
        database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
        database.conn().commit()
        self.open()  # at the start
        for table in ("podcasts", "podcast_episodes"):
            self.assertEqual(database.query(f"SELECT 1 FROM u.{table}"), [])  # noqa: S608

    def test_after_30_days_it_goes_also_while_podcasts_are_off(self):
        for on, online in ((True, True), (False, True), (True, False), (False, False)):
            with self.subTest(on=on, online=online):
                renderers.save_settings(podcasts=True)
                self.follow(item(1))
                number = podcasts.listing()["podcasts"][0]["id"]
                podcasts.mark(podcasts.get(number)["items"][0]["id"], True)
                with profiles.use(self.sam):
                    self.follow(item(1))
                    podcasts.mark(podcasts.get(number)["items"][0]["id"], True)
                    podcasts.remove(number)
                database.conn().execute("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 /* every profile */")
                database.conn().commit()
                renderers.save_settings(podcasts=on)
                clock, passes = [0.0], []

                def wait(_, clock=clock, passes=passes):
                    passes.append(len(database.query("SELECT 1 FROM u.podcast_places /* every profile */")))
                    clock[0] += podcasts.TIDY_SECONDS * 0.6
                    if len(passes) == 3:
                        raise SystemExit

                with (
                    mock.patch.object(config, "METADATA_ONLINE", online),
                    mock.patch.object(podcasts, "due_step", lambda: False),
                    mock.patch.object(podcasts, "picture_step", lambda: False),
                    mock.patch.object(podcasts, "_wake", mock.Mock(wait=wait)),
                    mock.patch.object(podcasts, "time", mock.Mock(wraps=time, monotonic=lambda clock=clock: clock[0])),
                    mock.patch.object(podcasts.threading, "Thread") as thread,
                ):
                    podcasts.start_background()
                    self.assertTrue(thread.called)
                    self.assertRaises(SystemExit, thread.call_args.kwargs["target"])
                self.assertEqual(passes, [2, 2, 1], "after six hours, and only of who left")

    def test_a_profile_with_a_podcast_stays(self):
        with profiles.use(self.sam):
            self.follow(item(1))
        with self.assertRaises(profiles.ProfileError):
            profiles.remove(self.sam)

    def test_a_shorter_title_beside_the_publishers_own(self):
        names = ["Rain", "Fog", "Road", "Hum", "Sea"]

        def items(short=()):
            return "".join(item(n).replace(f"Night walk {n}<", f"{'' if n in short else 'Tidewater - '}{name}<") for n, name in enumerate(names, 1))

        p = self.follow(items())
        got = podcasts.get(p["id"])["items"]
        self.assertEqual({(e["title"], e["short_title"]) for e in got}, {(f"Tidewater - {n}", n) for n in names})
        for e in podcasts.as_track(got[0]["id"]), podcasts.episode(got[0]["id"]):
            self.assertEqual((e["title"], e["short_title"]), (got[0]["title"], got[0]["short_title"]))
        self.web[FEED] = feed(items(short=(3, 4, 5)))  # the publisher gave that up
        podcasts.refresh(p["id"])
        self.assertEqual({e["short_title"] for e in podcasts.get(p["id"])["items"]}, {"Tidewater - Rain", "Tidewater - Fog", "Road", "Hum", "Sea"})

    def test_nobody_waits_while_the_titles_are_looked_at(self):
        p = self.follow("".join(item(n) for n in range(1, 7)))
        first = podcasts.get(p["id"])["items"][0]["id"]
        free, real = [], podcasttitles.beginning

        def slowly(titles, name):
            other = threading.Thread(target=lambda: free.append(database.query("SELECT 1 AS one")), daemon=True)
            other.start()
            other.join(5)
            self.assertTrue(free, "the database is held")
            return real(titles, name)

        with mock.patch.object(podcasttitles, "beginning", slowly), mock.patch.object(podcasts, "ready", lambda: True):
            for ask in (
                lambda: podcasts.get(p["id"]),
                lambda: podcasts.episode(first),
                lambda: podcasts.as_track(first),
                lambda: podcasts.mark(first, True),
                lambda: podcasts.remove(p["id"]) and podcasts.restore(p["id"]),
                lambda: self.assertTrue(podcasts.address(first, mine=True)),
            ):
                podcasts._begins.clear()
                free.clear()
                ask()
        podcasts.keep_place(first, "main", 60, 900, time.time())
        with mock.patch.object(podcasttitles, "beginning", slowly):
            podcasts._begins.clear()
            free.clear()
            self.assertTrue(podcasts.listing()["go_on"])
            self.assertTrue(free)

    def test_titles_written_anew_while_they_are_looked_at(self):
        names = ["Rain", "Fog", "Road", "Hum", "Sea"]

        def items(first):
            return "".join(item(n).replace(f"Night walk {n}<", f"{first}{name}<") for n, name in enumerate(names, 1))

        p = self.follow(items("Tidewater - "))
        real = podcasttitles.beginning

        def meanwhile(titles, name):
            found = real(titles, name)
            if not self.web[FEED] == feed(items("Harbour - ")):
                self.web[FEED] = feed(items("Harbour - "))
                podcasts.refresh(p["id"])
            return found

        podcasts._begins.clear()
        with mock.patch.object(podcasttitles, "beginning", meanwhile):
            podcasts.get(p["id"])
        self.assertEqual({e["short_title"] for e in podcasts.get(p["id"])["items"]}, set(names))

    def test_a_clock_that_was_ahead_does_not_hold_the_new_episodes_back(self):
        later = time.time() + 400 * 86400
        with mock.patch.object(podcasts.time, "time", lambda: later):
            self.follow(item(1))
        self.assertTrue(podcasts.due_step())
        self.assertFalse(podcasts.due_step())


if __name__ == "__main__":
    unittest.main()
