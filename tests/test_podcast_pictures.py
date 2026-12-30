"""The pictures of podcasts (server/podcastpictures.py): a pretend internet, invented podcasts."""

import json
import shutil
import subprocess
import time
import unittest
from unittest import mock

import test_podcastrelay
from test_podcastfeed import feed, item

from server import art, config, covercolors, database, player, podcastpictures, podcasts

PICTURE = "https://files.example/cover.jpg?key=secret"


def picture(color="red", codec="mjpeg", form="mjpeg", size="64x64"):
    made = ["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"color={color}:s={size}", "-frames:v", "1", "-c:v", codec, "-f", form, "pipe:1"]
    return subprocess.run(made, check=True, capture_output=True).stdout


@unittest.skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
class Pictures(test_podcastrelay.Publisher):
    def setUp(self):
        super().setUp()
        (self.root / "art").mkdir(exist_ok=True)
        p = mock.patch.object(config, "ART_DIR", self.root / "art")
        p.start()
        self.addCleanup(p.stop)
        self.sends(picture())
        database.conn().execute("UPDATE u.podcasts SET picture = ?", (PICTURE,))
        database.conn().commit()

    def sends(self, body, status=200, **headers):
        self.server.answers["/cover.jpg"] = lambda h: h.say(status, body, **headers)

    def shown(self):
        return podcasts.listing()["podcasts"][0]["art_hash"]

    def age(self, seconds):
        database.conn().execute("UPDATE podcast_pictures SET tried = tried - ?", (seconds,))
        database.conn().commit()

    def test_it_is_fetched_once_and_served_like_a_cover(self):
        self.assertEqual(self.shown(), "")
        self.assertTrue(podcasts.picture_step())
        self.assertFalse(podcasts.picture_step())
        digest = self.shown()
        status, headers, body = self.ask(self.home, "GET", f"/art/{digest}-300.jpg")
        self.assertEqual((status, headers["Content-Type"], body[:2]), (200, "image/jpeg", b"\xff\xd8"))
        self.assertEqual(podcasts.get(1)["art_hash"], digest)
        kept = json.dumps(database.query("SELECT * FROM podcast_pictures"))
        self.assertNotIn("files.example", kept)
        self.assertNotIn("secret", kept)

    def test_looking_at_a_page_fetches_nothing(self):
        for path in ("/api/podcasts", "/api/podcasts/1"):
            self.assertEqual(self.ask(self.home, "GET", path)[0], 200)
        self.assertEqual(self.server.asked, [])

    def test_what_is_no_picture(self):
        gif = b"GIF89a" + bytes(200)
        for body in (b"<svg xmlns='http://www.w3.org/2000/svg'/>", b"<!doctype html>", b"\xff\xd8\xff" + bytes(50), gif, b""):
            self.sends(body, Content_Type="image/jpeg")
            self.assertEqual(podcastpictures.fetch(PICTURE), "", body[:10])
        self.sends(picture(size="9000x9000", codec="png", form="image2pipe"))
        self.assertEqual(podcastpictures.fetch(PICTURE), "", "too many pixels")
        self.assertEqual(list((self.root / "art").iterdir()), [])

    def test_one_that_cannot_be_had_is_asked_for_again_a_day_later(self):
        self.sends(b"", 404)
        self.assertTrue(podcasts.picture_step())
        self.assertFalse(podcasts.picture_step())
        self.age(podcastpictures.AGAIN + 1)
        self.sends(picture())
        self.assertTrue(podcasts.picture_step())
        self.assertTrue(self.shown())

    def test_another_picture_at_the_same_address(self):
        podcasts.picture_step()
        first = self.shown()
        self.age(podcastpictures.AGAIN + 1)
        self.assertFalse(podcasts.picture_step())
        self.age(podcastpictures.RENEW)
        self.sends(b"", 500)
        self.assertTrue(podcasts.picture_step())
        self.assertEqual(self.shown(), first, "the one that is here stays")
        self.age(podcastpictures.RENEW + 1)
        self.sends(picture("blue"))
        self.assertTrue(podcasts.picture_step())
        self.assertNotIn(self.shown(), (first, ""))

    def test_its_files_are_gone(self):
        podcasts.picture_step()
        for f in (self.root / "art").iterdir():
            f.unlink()
        self.age(podcastpictures.AGAIN + 1)
        self.assertTrue(podcasts.picture_step())
        self.assertTrue(art.art_path(f"{self.shown()}-300.jpg"))

    def test_a_link_that_is_looked_at_shows_it_when_it_comes_quickly(self):
        read = mock.patch.object(podcasts, "_read", lambda address, known=None: (mock.Mock(at=address, status=200, headers={}), with_picture))
        with_picture = feed(item(1)).replace(b"<item>", f'<itunes:image href="{PICTURE}"/><item>'.encode(), 1)
        with read, mock.patch.object(podcastpictures, "WAITS", 0.05):
            self.server.answers["/cover.jpg"] = lambda h: (time.sleep(0.3), h.say(200, picture()))
            self.assertEqual(podcasts.look("https://files.example/feed")["art_hash"], "")
        with read:
            self.age(podcastpictures.RENEW)
            self.assertTrue(podcasts.look("https://files.example/feed")["art_hash"])

    def test_the_player_has_it(self):
        podcasts.picture_step()
        digest = self.shown()
        pl = player.Player(poll=False)
        pl.queue, pl.index = player._entries([self.number]), 0
        with mock.patch.object(covercolors, "soon") as soon:
            self.assertEqual(pl.state()["track"]["art_hash"], digest)
        soon.assert_called_once_with(digest)
        with mock.patch.object(pl, "_base_url", lambda: "http://home:8780"):
            self.assertIn(f"http://home:8780/art/{digest}-800.jpg", pl._item(0)[1])
