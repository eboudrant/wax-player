"""Bookmarks in episodes: made, changed and taken away, told later in any order, for two people, and when the episode or its podcast goes."""

import json
import time
from unittest import mock

import test_episode_likes
from test_podcastfeed import item

from server import database, hello, podcastmarks, podcasts, profiles

TITLE, WHEN = test_episode_likes.TITLE, test_episode_likes.WHEN
A, B = "a" * 32, "B0" * 16


class MarksTest(test_episode_likes.LikesBase):
    def post(self, body, who="main"):
        got = self.ask(self.home, "POST", "/api/podcasts/bookmark", json.dumps(body), Content_Type="application/json", X_Wax_Profile=who)
        return got[0], json.loads(got[2])

    def make(self, mark=A, who="main", **more):
        return self.post({"id": mark, "episode": self.number, "position": 61.26, **more}, who)

    def marks(self, who="main", number=None):
        with profiles.use(who):
            return [(m["id"], m["position"], m["color"], m["comment"]) for m in podcasts.episode(number or self.number)["marks"]]

    def mark_line(self, mark=A, ago=60.0, **more):
        line = self.line(ago=ago, what="bookmark", mark=mark, **({} if "gone" in more else {"position": 61.26}) | more)
        return {k: v for k, v in line.items() if k not in ("kind", "on")}

    def rows(self):
        return [
            tuple(dict(r).values())
            for r in database.query("SELECT profile, id, episode, comment FROM u.podcast_marks /* every profile */ ORDER BY profile, id")
        ]

    # ── by hand ──

    def test_made_changed_and_taken_away(self):
        self.assertEqual(self.make(), (200, {"id": A, "episode": self.number, "position": 61.3, "color": "", "comment": ""}))
        self.assertEqual(self.make(B, position=5)[0], 200)
        self.assertEqual([m[0] for m in self.marks()], [B, A])
        self.assertEqual({e["id"]: e["bookmarks"] for e in podcasts.get(1)["items"]}, {self.number: 2, self.other: 0})
        self.assertEqual(self.post({"id": A, "color": "blue"})[1]["color"], "blue")
        self.assertEqual(
            self.post({"id": A, "comment": " one\r\ntwo\x00\x1b "})[1],
            {"id": A, "episode": self.number, "position": 61.3, "color": "blue", "comment": "one\ntwo"},
        )
        self.assertEqual(self.post({"id": A, "comment": "", "color": ""})[1]["comment"], "")
        self.assertEqual(self.post({"id": A, "gone": True}), (200, {"id": A, "gone": True}))
        self.assertEqual([m[0] for m in self.marks()], [B])
        self.assertEqual(self.make(), (200, {"id": A, "gone": True}), "for good")
        self.assertEqual(self.post({"id": A, "color": "pink"})[1], {"id": A, "gone": True})

    def test_a_number_tells_that_they_changed(self):
        kim = self.somebody_else()

        def turn(who="main"):
            with profiles.use(who):
                return podcastmarks.turn(self.number - podcasts.NUMBERS)

        self.assertEqual((turn(), turn(kim)), (0, 0))
        seen = [0]
        for change in (
            lambda: self.make(),
            lambda: self.post({"id": A, "color": "blue"}),
            lambda: self.post({"id": A, "color": ""}),
            lambda: self.post({"id": A, "comment": "x"}),
            lambda: self.said(self.mark_line(B, position=5)),
            lambda: self.said(self.mark_line(B, ago=30, position=5, comment="later")),
            lambda: self.post({"id": A, "gone": True}),
        ):
            time.sleep(0.002)
            change()
            self.assertNotIn(turn(), seen)
            seen.append(turn())
            self.assertEqual(turn(), seen[-1], "and stays until the next")
        self.assertEqual(turn(kim), 0, "nobody else learns of it")
        self.make("c" * 32, kim)
        self.assertEqual(turn(), seen[-1])
        self.post({"id": B, "gone": True})
        self.assertEqual(turn(), 0)

    def test_taken_away_before_it_is_known(self):
        self.assertEqual(self.post({"id": B, "gone": True}), (200, {"id": B, "gone": True}))
        self.said(self.mark_line(B))
        self.assertEqual(self.marks(), [], "told later: it stays away")

    def test_ids_that_nobody_knows_do_not_fill_the_data(self):
        kim = self.somebody_else()
        self.post({"id": A, "gone": True}, kim)
        self.make()
        with mock.patch.object(podcastmarks, "MOST", 3):
            for n in range(6):
                self.post({"id": f"{n:032d}", "gone": True})
            self.said(self.mark_line("9" * 32, gone=True, ago=0))
        self.assertEqual(sorted(r[1][-1] for r in self.rows() if r[0] == "main" and not r[2]), ["4", "5", "9"])
        self.assertEqual((len(self.marks()), len([r for r in self.rows() if r[0] == kim])), (1, 1))

    def test_a_tab_keeps_two_words_apart(self):
        self.assertEqual(self.make(comment="one\ttwo\nthree")[1]["comment"], "one two\nthree")

    def test_an_absurd_place_stops_no_batch(self):
        self.assertEqual(self.said(self.mark_line(B, position=10**400), self.mark_line()), ["refused:line", "taken"])

    def test_undo_in_an_episode_that_left_its_feed(self):
        kim = self.somebody_else()
        self.make()
        self.change("UPDATE u.podcast_episodes SET gone = 5 WHERE id = ?", self.number - podcasts.NUMBERS)
        self.post({"id": A, "gone": True})
        self.assertEqual(self.make(B)[0], 404, "by its number alone: none")
        self.assertEqual(self.make(B, podcast=1, title="Another")[0], 404)
        self.assertEqual(self.make(B, podcast=1, title=TITLE)[0], 200)
        self.assertEqual([m[0] for m in self.marks()], [B])
        self.assertEqual(self.make(B, who=profiles.add("Lee"), podcast=1, title=TITLE)[0], 404, "does not follow it")
        self.assertEqual(self.make(B, who=kim)[0], 404)

    def test_an_id_stays_where_it_is(self):
        self.make()
        got = self.post({"id": A, "episode": self.other, "position": 900, "comment": "here"})[1]
        self.assertEqual((got["episode"], got["position"], got["comment"]), (self.number, 61.3, "here"))
        self.assertEqual(self.said(self.mark_line(position=900, ago=0, color="green")), ["taken"])
        self.assertEqual([m[:2] for m in self.marks()], [(A, 61.3)])

    def test_what_is_refused(self):
        for more in (
            {"id": "short"},
            {"id": 5},
            {"position": -1},
            {"position": "5"},
            {"position": True},
            {"position": 1e9},
            {"position": 10**400},
            {"color": "red"},
            {"color": 5},
        ):
            self.assertEqual(self.make(**{"mark": more.pop("id", A), **more})[0], 400, more)
        self.assertEqual(self.make(comment="x" * 201)[0], 400)
        self.assertEqual(self.make(comment=["x"])[0], 400)
        self.assertEqual(self.make(comment="\ud800x")[0], 200, "half of a character goes")
        self.assertEqual(self.post({"id": B, "color": "blue"})[0], 404)
        self.assertEqual(self.make(B, episode=self.number + 9)[0], 404)
        self.assertEqual(self.make(B, who=profiles.add("Kim"))[0], 404, "does not follow it")

    def test_not_without_end(self):
        now = time.time()
        rows = [("main", f"{i:032d}", 1, i, now) for i in range(podcastmarks.IN_ONE - 1)]
        with database.lock():
            database.conn().executemany("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, ?, ?, ?)", rows)
            database.conn().commit()
        self.assertEqual(self.make()[0], 200)
        self.assertEqual(self.make(B), (400, {"error": podcastmarks.FULL}))
        self.assertEqual(self.said(self.mark_line(B)), ["refused:full"])
        self.assertEqual(self.said(self.mark_line(A, color="pink", ago=0)), ["taken"], "a change is never too much")
        self.assertEqual(self.said(self.mark_line(A, gone=True)), ["taken"])
        self.assertEqual(self.make(B)[0], 200)

    # ── two people ──

    def test_each_has_their_own(self):
        kim = self.somebody_else()
        self.make(comment="mine")
        self.assertEqual(self.make(who=kim, comment="Kim's")[0], 200, "the same id, another person's")
        self.assertEqual([m[3] for m in self.marks(kim)], ["Kim's"])
        self.post({"id": A, "gone": True}, kim)
        self.assertEqual([m[3] for m in self.marks()], ["mine"])
        self.assertNotIn("mine", json.dumps(self.ask(self.home, "GET", "/api/podcasts/1", X_Wax_Profile=kim)[2].decode()))
        self.assertEqual(self.post({"id": A, "color": "blue"}, kim)[1], {"id": A, "gone": True})

    def test_a_profile_with_a_mark_stays(self):
        kim = profiles.add("Kim")
        self.change("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, 1, 5, 1)", kim, A)
        with self.assertRaises(profiles.ProfileError):
            profiles.remove(kim)
        self.change("UPDATE u.podcast_marks SET episode = 0 WHERE profile = ?", kim)
        profiles.remove(kim)
        self.assertEqual(self.rows(), [])

    # ── it goes and comes back ──

    def test_by_hand_after_the_clock_was_set_back(self):
        self.post({"id": A, "episode": self.number, "position": 5, "color": "blue", "comment": "old"})
        c = database.conn()
        c.execute("UPDATE u.podcast_marks /* every profile */ SET color_at = color_at + 3600, comment_at = comment_at + 3600")
        c.commit()
        self.assertEqual(self.post({"id": A, "comment": "new"})[1]["comment"], "new")
        self.assertEqual(self.post({"id": A, "color": "pink"})[1], {"id": A, "episode": self.number, "position": 5.0, "color": "pink", "comment": "new"})

    def test_thirty_days_for_each(self):
        kim = self.somebody_else()
        self.make()
        self.make(who=kim)
        self.make(B, who=kim)
        self.post({"id": B, "gone": True}, kim)
        podcasts.remove(1)
        self.tidy()
        self.assertEqual(len(self.rows()), 3)
        self.assertEqual(self.said(self.mark_line(color="blue")), ["refused:episode"])
        self.change("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 WHERE profile = 'main'")
        self.tidy()
        self.assertEqual([r[:2] for r in self.rows()], [(kim, B), (kim, A)])
        self.change("UPDATE u.podcast_marks SET changed = changed - 366 * 86400 WHERE id = ?", B)
        self.tidy()
        self.assertEqual([r[:2] for r in self.rows()], [(kim, A)])

    def test_taken_away_when_it_is_off_or_not_followed(self):
        self.make()
        self.make(B)
        podcasts.remove(1)
        self.assertEqual(self.post({"id": A, "gone": True})[0], 200)
        podcasts.turn_on(False)
        self.assertNotIn("bookmarks", hello.answer()["can"])
        self.assertEqual(self.make("c" * 32)[0], 404)
        self.assertEqual(self.said(self.mark_line("c" * 32), self.mark_line(B, gone=True)), ["refused:off", "taken"])
        self.assertEqual([r[2:] for r in self.rows()], [(0, ""), (0, "")])

    def test_an_episode_that_left_its_feed(self):
        kim = self.somebody_else()
        self.make()
        self.publishes(item(2))
        self.assertEqual([m[0] for m in self.marks()], [A])
        with profiles.use(kim), self.assertRaises(podcasts.NotHere):
            podcasts.episode(self.number)

    # ── told later ──

    def test_in_any_order_the_later_word_wins(self):
        self.assertEqual(
            self.said(self.mark_line(ago=20, color="blue"), self.mark_line(ago=30, color="green", comment="first"), self.mark_line(ago=40)),
            ["taken", "taken", "older"],
        )
        self.assertEqual(self.marks(), [(A, 61.3, "blue", "first")])
        self.assertEqual(self.said(self.mark_line(ago=10, comment="x" * 300, color="violet")), ["taken"])
        self.assertEqual(self.marks(), [(A, 61.3, "", "x" * 200)])
        again = self.mark_line(ago=5, comment="new")
        self.assertEqual(self.said(again, again), ["taken", "known"])

    def test_gone_before_it_came(self):
        self.assertEqual(self.said(self.mark_line(ago=10, gone=True), self.mark_line(ago=20, comment="late")), ["taken", "older"])
        self.assertEqual(self.rows(), [("main", A, 0, "")])
        self.assertEqual(self.said(self.mark_line(ago=1, gone=True)), ["older"])

    def test_lines_that_make_no_sense(self):
        for more in ({"mark": "x"}, {"position": None}, {"position": -1}, {"color": 5}, {"comment": 5}, {"gone": False}):
            self.assertEqual(self.said({**self.mark_line(), **more}), ["refused:line"], more)
        self.assertEqual(self.said(self.mark_line(title="Another", published=5)), ["refused:episode"])
        self.assertEqual(self.said(self.mark_line(), only="kim"), ["refused:profile"])
        self.assertEqual(self.rows(), [])
