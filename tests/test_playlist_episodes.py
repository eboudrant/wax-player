"""Episodes of podcasts in playlists: what a line says, for whom, and what plays (server/playlists.py, server/podcasts.py)."""

import json
import time
from unittest import mock

import test_podcast_play
from test_podcastfeed import feed, item

from server import database, hello, player, playlists, podcastfeed, podcastrelay, podcasts, profiles, renderers

DAY = 86400


class PlaylistEpisodes(test_podcast_play.EpisodeTest):
    vars().update({name: None for name in dir(test_podcast_play.EpisodeTest) if name.startswith("test_")})

    def setUp(self):
        super().setUp()
        self.kim = profiles.add("Kim")
        self.sql("INSERT INTO u.podcast_follows (profile, podcast, since) VALUES (?, 1, ?)", self.kim, time.time())

    def sql(self, text, *args):
        with database.lock():
            database.conn().execute(text, args)
            database.conn().commit()

    def publishes(self, *items):
        with database.lock():
            podcasts._store(database.conn(), 1, podcastfeed.read(feed("".join(items))), mock.Mock(status=200, headers={}), time.time())
            database.conn().commit()

    def tidy(self):
        with database.lock():
            podcasts.tidy(database.conn())
            database.conn().commit()

    def make(self, *tracks, **more):
        return playlists.create({"name": "Sunday", "track_ids": [self.number if t == "E" else t for t in tracks], **more})

    def line(self, playlist, n=1):
        return playlists.get(playlist)["items"][n]

    def leaves(self, days=0):
        self.sql("UPDATE u.podcast_follows SET ended = ? WHERE profile = 'main'", time.time() - days * DAY)

    def test_a_line(self):
        self.put(1800)
        podcasts.like(self.number, True)
        made = self.make(1, "E", 2)
        self.assertEqual((made["added"], made["missing"], made["tracks"], made["episodes"]), ([1, 2, 3], 0, 3, 1))
        page = playlists.get(made["id"])
        music, one = page["items"][0], page["items"][1]
        self.assertEqual(set(music), {"item", "id", "title", "artist", "album", "album_id", "art_hash", "duration", "liked"}, "music as before")
        name = podcasts.get(1)["title"]
        self.assertEqual((one["id"], one["artist"], one["album"], one["album_id"], one["kind"]), (self.number, name, name, None, "episode"))
        self.assertEqual((one["liked"], one["position"], one["played"], one["can_play"], one["why"]), (True, 1800, False, True, ""))
        self.assertEqual(page["duration"], 400 + one["duration"])
        episode = podcasts.get(1)["items"][0]
        for word in ("title", "short_title", "published", "bookmarks", "codec", "bitrate", "sample_rate", "bits", "podcast", "duration"):
            self.assertEqual(one[word], episode[word], word)
        self.assertNotIn("files.example", json.dumps(page))

    def test_music_alone(self):
        with mock.patch.object(podcasts, "as_line", side_effect=AssertionError):
            page = playlists.get(self.make(1, 2)["id"])
        self.assertEqual((page["episodes"], page["duration"], [i["id"] for i in page["items"]]), (0, 400, [1, 2]))

    def test_a_folder_of_music_with_that_name(self):
        for path in ("episode: one/01.flac", f"episode:{'a' * 58}/1.mp3"):
            self.sql("UPDATE tracks SET path = ? WHERE id = 2", path)
            p = self.make(1, 2)
            page = playlists.get(p["id"])
            self.assertEqual((page["episodes"], page["duration"], page["items"][1]["id"], "kind" in page["items"][1]), (0, 400, 2, False))

    def test_a_line_that_went_for_good_spares_nothing(self):
        self.publishes(item(2), item(1))
        p = self.make(1, "E")["id"]
        self.sql("UPDATE u.podcast_episodes SET gone = 5 WHERE id = 1")
        self.sql("UPDATE u.playlist_tracks SET removed_at = 5 WHERE playlist = ? AND item = 2", p)
        self.tidy()
        self.publishes(item(2))
        self.assertEqual(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1"), [])

    def test_only_who_follows_it_can_add_it(self):
        bo = profiles.add("Bo")
        with profiles.use(bo):
            made = self.make(1, "E")
            self.assertEqual((made["tracks"], made["missing"]), (1, 1))
            with self.assertRaises(playlists.PlaylistError) as e:
                playlists.change(made["id"], "add", {"track_ids": [self.number]})
            self.assertEqual(e.exception.status, 404)
        renderers.save_settings(podcasts=False)
        self.assertEqual(self.make(1, "E")["missing"], 1)
        renderers.save_settings(podcasts=True)
        for wrong in (str(self.number), float(self.number), True):
            with self.assertRaises(playlists.PlaylistError):
                playlists.create({"name": "x", "track_ids": [1, wrong]})

    def test_no_publisher_is_asked(self):
        with mock.patch.object(podcastrelay, "file", side_effect=AssertionError("asked")):
            made = self.make("E", 1)
            playlists.change(made["id"], "add", {"track_ids": [self.number]})
            playlists.get(made["id"])
            self.assertEqual(playlists.to_play(made["id"])[0], [self.number, 1, self.number])

    def test_the_podcast_is_left_and_followed_again(self):
        self.put(1800)
        p = self.make(1, "E")["id"]
        podcasts.remove(1)
        one = self.line(p)
        self.assertEqual((one["id"], one["can_play"], one["why"], one["position"], one["liked"]), (self.number, False, "left", 0, False))
        self.assertTrue(one["title"])
        self.assertEqual((playlists.get(p)["duration"], playlists.get(p)["episodes"]), (200, 1))
        self.assertEqual(playlists.to_play(p), ([1], 0))
        podcasts.restore(1)
        self.assertEqual((self.line(p)["can_play"], self.line(p)["position"]), (True, 1800))

    def test_thirty_days_later_whoever_else_follows_it(self):
        p = self.make(1, "E")["id"]
        self.leaves(31)
        for _ in range(2):
            one = self.line(p)
            self.assertEqual((one["id"], one["why"], one["podcast"]), (None, "left", None))
            self.assertFalse(any(x["has"] for x in playlists.listing(track_id=self.number)["playlists"]))
            self.tidy()
        with profiles.use(self.kim):
            self.assertEqual(podcasts.get(1)["episodes"], 1, "it is still Kim's")
        self.sql("INSERT OR REPLACE INTO u.podcast_follows (profile, podcast, since) VALUES ('main', 1, ?)", time.time())
        self.assertTrue(self.line(p)["can_play"])

    def test_nobody_follows_it_for_thirty_days(self):
        """A playlist keeps neither the podcast nor its address."""
        p = self.make(1, "E")["id"]
        title = self.line(p)["title"]
        self.sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time() - 31 * DAY)
        self.tidy()
        self.assertEqual(database.query("SELECT * FROM u.podcasts") + database.query("SELECT * FROM u.podcast_episodes"), [])
        one = self.line(p)
        self.assertEqual((one["id"], one["why"], one["title"], one["can_play"]), (None, "left", title, False))
        with mock.patch.object(podcasts, "_read", lambda a, known=None: (mock.Mock(at=a, status=200, headers={}), feed(item(1)))):
            podcasts.add(podcasts.look("https://files.example/feed")["found"])
        again = podcasts.get(2)["items"][0]["id"]
        self.assertNotEqual(again, self.number)
        self.assertEqual((self.line(p)["id"], self.line(p)["can_play"]), (again, True), "the same episode under its new number")

    def test_one_that_left_its_feed(self):
        self.publishes(item(2), item(1))
        p, q = self.make(1, "E")["id"], self.make(2, "E")["id"]
        playlists.change(p, "remove", {"items": [2]})
        playlists.change(q, "delete", {})
        self.publishes(item(2))
        self.sql("UPDATE u.podcast_episodes SET gone = 5 WHERE id = 1")
        self.publishes(item(2))
        playlists.change(q, "restore", {})
        one = self.line(q)
        self.assertEqual((one["id"], one["why"], one["can_play"]), (self.number, "gone", False), "a deleted playlist spares it too")
        playlists.change(q, "remove", {"items": [2]})
        self.publishes(item(2))
        self.assertEqual(len(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1")), 1, "taken out within the hour")
        self.sql("DELETE FROM u.playlist_tracks WHERE item = 2")
        self.publishes(item(2))
        self.assertEqual(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1"), [])

    def test_the_copies_follow_the_feed_only_while_it_is_followed(self):
        mine = self.make(1, "E")["id"]
        with profiles.use(self.kim):
            theirs = self.make("E")["id"]
        podcasts.remove(1)
        self.publishes(item(1).replace("<title>", "<title>New: "))

        def kept(playlist):
            return database.query("SELECT title FROM u.playlist_tracks WHERE playlist = ? AND item = ?", (playlist, 2 if playlist == mine else 1))[0]["title"]

        self.assertTrue(kept(theirs).startswith("New: "))
        self.assertFalse(kept(mine).startswith("New: "))
        self.assertFalse(self.line(mine)["title"].startswith("New: "))

    def test_podcasts_are_off(self):
        p = self.make(1, "E")["id"]
        self.assertIn("episodes_in_lists", hello.answer()["can"])
        renderers.save_settings(podcasts=False)
        self.assertNotIn("episodes_in_lists", hello.answer()["can"])
        self.assertEqual((self.line(p)["id"], self.line(p)["why"]), (self.number, "left"))
        self.assertEqual(playlists.to_play(p), ([1], 0))

    def test_which_ones_it_is_in(self):
        p = self.make(1, "E")["id"]
        self.make(1)
        self.assertEqual([x["id"] for x in playlists.listing(track_id=self.number)["playlists"] if x["has"]], [p])
        with profiles.use(self.kim):
            self.assertEqual(playlists.listing(track_id=self.number)["playlists"], [])

    def test_covers_by_the_order_of_the_lines(self):
        self.sql("UPDATE albums SET art_hash = 'album'")
        with mock.patch("server.podcastpictures.known", lambda a: "podcast"):
            self.assertEqual(self.make("E", 1)["covers"], ["podcast", "album"])
            p = self.make(1, "E", 2)
            self.assertEqual(p["covers"], ["album", "podcast"])
            podcasts.remove(1)
            self.assertEqual(playlists.get(p["id"])["covers"], ["album"])

    def test_what_plays(self):
        p = self.make("E", 1, "E")["id"]
        self.assertEqual(playlists.to_play(p, 3), ([self.number, 1, self.number], 2))
        with self.assertRaises(playlists.PlaylistError):
            playlists.to_play(p, most=2)
        self.assertEqual(playlists.to_play(p, most=3)[1], 0)
        with mock.patch.object(player, "zone_for", lambda *a, **k: self.pl):
            for body in ({"playlist": p, "item": 2}, {"playlist": p, "shuffle": True}):
                status, _, said = self.ask(self.home, "POST", "/api/player/play", json.dumps(body), X_Wax_Client="c1", Content_Type="application/json")
                self.assertEqual((status, json.loads(said)["queue_length"]), (200, 3))
        self.until(self.answered)
        podcasts.remove(1)
        self.assertEqual(playlists.to_play(p, 1), ([1], 0), "its next one")
        self.assertEqual(playlists.to_play(p, most=1), ([1], 0))
        with self.assertRaises(playlists.PlaylistError) as e:
            playlists.to_play(p, 3)
        self.assertIn("this episode cannot be played", str(e.exception))
        with self.assertRaises(playlists.PlaylistError) as e:
            playlists.to_play(self.only_left())
        self.assertIn("nothing in this playlist can be played", str(e.exception))

    def only_left(self):
        podcasts.restore(1)
        p = self.make("E")["id"]
        podcasts.remove(1)
        return p

    def test_an_older_server_keeps_the_line(self):
        p = self.make("E", 1)["id"]
        with mock.patch.object(podcasts, "lines", lambda c, playlist: []):  # as it reads it
            self.assertEqual([i["id"] for i in playlists.get(p)["items"]], [None, 1])
        playlists.follow()
        self.assertEqual(self.line(p, 0)["id"], self.number)

    def test_a_long_one(self):
        self.publishes(*(item(n) for n in range(1, 400)))
        ids = [e["id"] for e in database.query("SELECT id + ? AS id FROM u.podcast_episodes", (podcasts.NUMBERS,))]
        p = playlists.create({"name": "Long", "track_ids": [n for i in range(10_000) for n in (1 + i % 2, ids[i % len(ids)])]})
        self.assertEqual((p["tracks"], p["episodes"], p["missing"]), (20_000, 10_000, 0))
        began = time.monotonic()
        page = playlists.get(p["id"])
        self.sql("UPDATE u.podcast_episodes SET title = title || '!'")
        self.tidy()
        self.assertLess(time.monotonic() - began, 5)
        self.assertEqual(len([i for i in page["items"] if i.get("can_play")]), 10_000)
