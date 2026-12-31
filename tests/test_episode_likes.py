"""Liking an episode: at home, told later through the outbox, for two people, and when the episode or its podcast goes."""

import json
import time

import test_podcastrelay
from test_podcastfeed import feed, item

from server import database, hello, outbox, player, podcastfeed, podcasts, profiles, renderers, userdata

TITLE, WHEN = "Harbour lights", 1_795_000_000


class LikesBase(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        self.n = 0
        self.other = self.number + 1
        self.publishes(item(2), item(1))
        self.change("UPDATE u.podcast_episodes SET title = ?, published = ? WHERE id = 1", TITLE, WHEN)
        userdata._said.clear()

    def publishes(self, *items):
        with database.lock():
            podcasts._store(
                database.conn(),
                1,
                podcastfeed.read(feed("".join(items))),
                test_podcastrelay.mock.Mock(status=200, headers={}),
                time.time(),
            )
            database.conn().commit()

    def change(self, sql, *values):
        with database.lock():
            database.conn().execute(sql, values)
            database.conn().commit()

    def tidy(self):
        with database.lock():
            podcasts.tidy(database.conn())
            database.conn().commit()

    def somebody_else(self, name="Kim"):
        who = profiles.add(name)
        self.change("INSERT INTO u.podcast_follows (profile, podcast, since) VALUES (?, 1, ?)", who, time.time())
        return who

    def like(self, on=True, number=None, who="main"):
        told = json.dumps({"kind": "episode", "id": self.number if number is None else number, "liked": on})
        return self.ask(self.home, "POST", "/api/like", told, Content_Type="application/json", X_Wax_Profile=who)

    def liked(self, who="main"):
        with profiles.use(who):
            return [e["id"] for e in podcasts.liked()["items"]]

    def rows(self):
        return database.query("SELECT profile, episode, liked FROM u.podcast_likes /* every profile */ ORDER BY profile, episode")

    def line(self, on=True, ago=60.0, **more):
        self.n += 1
        line = {"id": f"line-{self.n:020d}", "what": "like", "kind": "episode", "at": time.time() - ago, "profile": "main", "podcast": 1}
        return {**line, "episode": self.number, "title": TITLE, "published": WHEN, "on": on, **more}

    def said(self, *lines, only=""):
        got = outbox.take({"server": database.server_id(), "now": time.time(), "before": None, "lines": list(lines)}, only)
        return [a["is"] + (":" + a["why"] if "why" in a else "") for a in got["lines"]]


class EpisodeLikesTest(LikesBase):
    # ── by hand ──

    def test_everywhere_it_is_shown(self):
        self.assertEqual(self.like()[0], 200)
        self.assertEqual([(e["id"], e["liked"]) for e in podcasts.get(1)["items"]], [(self.other, False), (self.number, True)])
        self.assertIs(podcasts.episode(self.number)["liked"], True)
        self.assertTrue(podcasts.likes(self.number))
        podcasts.keep_place(self.number, "main", 600, 3600, 0)
        self.assertIs(podcasts.listing()["go_on"]["liked"], True)
        got = podcasts.liked()
        self.assertEqual((got["total"], got["more"], got["items"][0]["id"]), (1, False, self.number))
        self.assertEqual((got["items"][0]["podcast_title"], "art_hash" in got["items"][0]), (podcasts.get(1)["title"], True))
        self.assertEqual(self.like(False)[0], 200)
        self.assertEqual(podcasts.liked(), {"total": 0, "items": [], "more": False})

    def test_the_last_liked_first(self):
        self.like()
        self.like(number=self.other)
        self.assertEqual(self.liked(), [self.other, self.number])
        self.like()
        self.assertEqual(self.liked(), [self.other, self.number], "it was liked already")
        self.like(False)
        self.like()
        self.assertEqual(self.liked(), [self.number, self.other])

    def test_not_among_the_music(self):
        self.like()
        self.assertEqual(userdata.liked_tracks(), [])
        self.assertEqual(database.query("SELECT COUNT(*) AS n FROM u.likes /* every profile */")[0]["n"], 0)
        self.assertEqual(
            self.ask(self.home, "POST", "/api/like", json.dumps({"kind": "track", "id": self.number, "liked": True}), Content_Type="application/json")[0], 404
        )

    def test_the_other_pages_of_the_same_person_are_told(self):
        kim = self.somebody_else()
        self.like()
        self.assertEqual([(s["kind"], s["id"], s["liked"]) for s in userdata.likes_said("main")], [("episode", self.number, True)])
        self.assertEqual(self.said(self.line(False, ago=-1)), ["taken"])
        self.assertEqual([(s["kind"], s["id"], s["liked"]) for s in userdata.likes_said("main")], [("episode", self.number, False)])
        self.assertEqual(userdata.likes_said(kim), [])

    def test_what_cannot_be_liked(self):
        kim = profiles.add("Kim")
        for number, who in ((self.other + 1, "main"), (1, "main"), (0, "main"), (self.number, kim)):
            self.assertEqual(self.like(number=number, who=who)[0], 404, (number, who))
        self.assertEqual(self.like(number="x")[0], 400)
        renderers.save_settings(podcasts=False)
        self.assertEqual((self.like()[0], self.ask(self.home, "GET", "/api/podcasts/liked")[0]), (404, 404))
        self.assertEqual(self.rows(), [])

    def test_a_long_list_in_parts(self):
        with test_podcastrelay.mock.patch.object(podcasts, "PAGE", 1):
            self.like()
            self.like(number=self.other)
            first, second = (self.ask(self.home, "GET", f"/api/podcasts/liked?start={n}")[2] for n in (0, 1))
        for got, number, more in ((first, self.other, b"true"), (second, self.number, b"false")):
            self.assertIn(str(number).encode(), got)
            self.assertIn(b'"more": ' + more, got)
            self.assertIn(b'"total": 2', got)

    # ── who sees it ──

    def test_each_their_own(self):
        kim = self.somebody_else()
        self.like(who=kim)
        self.assertEqual((self.liked(), self.liked(kim)), ([], [self.number]))
        self.assertFalse(podcasts.likes(self.number))
        self.assertIs(podcasts.episode(self.number)["liked"], False)

    def test_one_that_left_the_feed_is_there_for_who_likes_it(self):
        kim = self.somebody_else()
        self.like()
        self.publishes(item(2))
        self.change("UPDATE u.podcast_episodes SET gone = 1 WHERE id = 1")
        self.publishes(item(2))
        self.assertEqual(self.liked(), [self.number], "not cleaned away after the 30 days")
        self.assertIs(podcasts.episode(self.number)["gone"], True)
        with profiles.use(kim), self.assertRaises(podcasts.NotHere):
            podcasts.episode(self.number)
        self.like(False)
        self.publishes(item(2))
        self.assertEqual(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1"), [], "nobody likes it any more")

    # ── no longer followed ──

    def test_one_of_two_stops(self):
        kim = self.somebody_else()
        self.like()
        self.like(who=kim)
        podcasts.remove(1)
        self.tidy()
        self.assertEqual((self.liked(), podcasts.likes(self.number)), ([], False))
        podcasts.restore(1)
        self.assertEqual(self.liked(), [self.number], "within 30 days it is there again")
        podcasts.remove(1)
        self.change("UPDATE u.podcast_follows SET ended = 1 WHERE profile = 'main'")
        self.tidy()
        self.assertEqual(self.rows(), [{"profile": kim, "episode": 1, "liked": 1}], "the podcast stays, for who follows it")

    def test_the_last_one_stops(self):
        self.like()
        podcasts.remove(1)
        self.change("UPDATE u.podcast_follows SET ended = 1")
        self.tidy()
        self.assertEqual(self.rows(), [])

    def test_a_profile_with_a_like_is_not_empty(self):
        kim = self.somebody_else()
        self.like(who=kim)
        self.change("DELETE FROM u.podcast_follows WHERE profile = ?", kim)
        with self.assertRaises(profiles.ProfileError):
            profiles.remove(kim)

    # ── told later ──

    def test_the_last_word_wins_in_whatever_order_it_comes(self):
        line = self.line(ago=100)
        self.assertEqual(self.said(line, line), ["taken", "known"])
        self.assertEqual(self.said(self.line(False, ago=200)), ["older"])
        self.assertEqual(self.liked(), [self.number])
        self.assertEqual(self.said(self.line(False, ago=50), self.line(True, ago=70)), ["taken", "older"], "taken back is a word too")
        self.assertEqual(self.liked(), [])
        self.like()
        self.assertEqual(self.said(self.line(False, ago=20)), ["older"], "what was done here since stays")
        self.assertEqual(self.liked(), [self.number])

    def test_for_who_follows_it(self):
        kim = profiles.add("Kim")
        self.assertEqual(self.said(self.line(profile=kim)), ["refused:episode"])
        self.assertEqual(self.said(self.line(), only=kim), ["refused:profile"])
        self.assertEqual(self.said(self.line(episode=self.number + 5), self.line(podcast=2), self.line(title="Another", published=5)), ["refused:episode"] * 3)
        self.assertEqual(self.said(self.line(on="yes"), self.line(at=None)), ["refused:line"] * 2)
        podcasts.remove(1)
        self.assertEqual(self.said(self.line()), ["refused:episode"])
        self.assertEqual(self.rows(), [])

    def test_while_podcasts_are_off_the_client_keeps_it(self):
        self.assertIn("episode_likes", hello.answer()["can"])
        renderers.save_settings(podcasts=False)
        self.assertNotIn("episode_likes", hello.answer()["can"])
        line = self.line()
        self.assertEqual(self.said(line), ["refused:off"])
        renderers.save_settings(podcasts=True)
        self.assertEqual(self.said(line), ["taken"])

    # ── while it plays ──

    def test_taken_back_always_works(self):
        self.like()
        self.publishes(item(2))
        self.assertEqual([self.like(on)[0] for on in (False, False, True, False)], [200] * 4, "it left its feed: twice, and given again")
        self.publishes(item(2), item(1))
        self.like()
        self.change("UPDATE u.podcast_episodes SET title = ?, published = ? WHERE id = 1", TITLE, WHEN)
        podcasts.remove(1)
        self.assertEqual(self.said(self.line(True, ago=-1)), ["refused:episode"])
        self.assertEqual([self.like(on)[0] for on in (False, True)], [200, 404])
        podcasts.restore(1)
        self.assertEqual(self.liked(), [])
        self.like()
        podcasts.remove(1)
        self.assertEqual(self.said(self.line(False, ago=0)), ["taken"])
        podcasts.restore(1)
        self.assertEqual(self.liked(), [])

    def test_by_hand_after_the_clock_was_set_back(self):
        self.like()
        self.change("UPDATE u.podcast_likes SET changed = ? WHERE profile = 'main'", time.time() + 3600)
        self.like(False)
        self.assertEqual(self.liked(), [])

    def test_the_player_says_it_for_who_asks(self):
        kim = self.somebody_else()
        self.like(who=kim)
        pl = player.Player(poll=False)
        pl.queue = [player.Entry(1, self.number)]
        pl.index = 0
        self.assertIs(pl.state()["track"]["liked"], False)
        with profiles.use(kim):
            self.assertIs(pl.state()["track"]["liked"], True)
