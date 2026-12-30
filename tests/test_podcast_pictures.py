"""The pictures of podcasts (server/podcastpictures.py): a pretend internet, invented podcasts."""

import json
import shutil
import sqlite3
import subprocess
import threading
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
        podcastpictures._unwritten.clear()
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
        database.conn().execute("UPDATE podcast_pictures SET due = due - ?", (seconds,))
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

    def test_the_feed_names_another_address(self):
        podcasts.picture_step()
        first = self.shown()
        now = [feed(item(1)).replace(b"<item>", f'<itunes:image href="https://files.example/{n}.jpg"/><item>'.encode(), 1) for n in ("new", "newer")]
        self.server.answers["/new.jpg"] = self.server.answers["/newer.jpg"] = lambda h: h.say(500)
        for data in now:
            with mock.patch.object(podcasts, "_read", lambda address, known=None, data=data: (mock.Mock(at=address, status=200, headers={}), data)):
                podcasts.refresh(1)
            self.assertEqual(self.shown(), first, "the one that is here, until the other has come")
            self.assertFalse(podcasts.picture_step(), "not asked for at each feed")
        self.age(podcastpictures.AGAIN + 1)
        self.assertTrue(podcasts.picture_step())
        self.assertEqual(self.shown(), first)
        self.age(podcastpictures.AGAIN + 1)
        self.server.answers["/newer.jpg"] = lambda h: h.say(200, picture("blue"))
        self.assertTrue(podcasts.picture_step())
        self.assertNotIn(self.shown(), (first, ""))
        with database.lock():
            podcasts.tidy(database.conn())
        self.assertEqual(len(database.query("SELECT 1 FROM podcast_pictures")), 1)
        self.assertTrue(self.shown())

    def test_a_very_thin_picture_is_none_and_not_asked_for_again_and_again(self):
        """Some versions of ffmpeg make no small one of it."""
        self.sends(picture())
        real = art._ffmpeg_jpeg
        with mock.patch.object(art, "_ffmpeg_jpeg", lambda src, size, *a: None if size == 300 else real(src, size, *a)):
            self.assertTrue(podcasts.picture_step())
        self.assertEqual(self.shown(), "")
        self.assertFalse(podcasts.picture_step())
        self.assertEqual(len(self.server.asked), 1)

    def test_what_is_known_of_the_other_address(self):
        """One that could not be had is not kept back, and the picture that is here stays though the new address failed for somebody before."""
        new = "https://files.example/new.jpg"
        for here, there, want in (("", None, ("", True)), ("a" * 16, "", ("a" * 16, False)), ("a" * 16, "b" * 16, ("b" * 16, False))):
            with database.lock(), mock.patch.object(podcastpictures, "_whole", lambda digest: True):
                c = database.conn()
                c.execute("DELETE FROM podcast_pictures")
                for address, digest in ((PICTURE, here), (new, there)):
                    if digest is not None:
                        c.execute("INSERT INTO podcast_pictures VALUES (?, ?, ?)", (podcastpictures._key(address), digest, time.time() + 1000))
                podcastpictures.moved(c, PICTURE, new)
                self.assertEqual((podcastpictures.known(new), podcastpictures.due(new)), want)

    def test_a_full_disk_does_not_ask_again_and_again(self):
        with mock.patch.object(podcastpictures, "known", side_effect=sqlite3.OperationalError("database or disk is full")):
            self.sends(b"", 404)
            with self.assertRaises(sqlite3.OperationalError):
                podcasts.picture_step()
        self.assertFalse(podcasts.picture_step())
        self.assertEqual(len(self.server.asked), 1)
        podcastpictures._unwritten[podcastpictures._key(PICTURE)] = 0.0  # a day later
        self.assertTrue(podcasts.picture_step())
        self.assertEqual(podcastpictures._unwritten, {})

    def test_when_we_are_busy_it_is_asked_for_soon(self):
        with mock.patch.object(podcastpictures.outward, "fetch", side_effect=podcastpictures.outward.Refused("busy")):
            self.assertTrue(podcasts.picture_step())
        self.assertFalse(podcasts.picture_step())
        self.age(podcastpictures.BUSY + 1)
        self.assertTrue(podcasts.picture_step())
        self.assertTrue(self.shown())

    def test_it_is_fetched_once_at_a_time(self):
        go = threading.Event()
        self.server.answers["/cover.jpg"] = lambda h: (go.wait(5), h.say(200, picture()))
        got = []
        both = [threading.Thread(target=lambda: got.append(podcastpictures.fetch(PICTURE))) for _ in range(2)]
        for t in both:
            t.start()
        time.sleep(0.1)
        go.set()
        for t in both:
            t.join(5)
        self.assertEqual((len(self.server.asked), got), (1, [self.shown()] * 2))

    def test_its_files_are_gone(self):
        podcasts.picture_step()
        for again in (404, 200):
            for f in (self.root / "art").iterdir():
                f.unlink()
            self.assertEqual(self.shown(), "", "no address that leads nowhere")
            self.sends(picture() if again == 200 else b"", again)
            self.assertTrue(podcasts.picture_step())
            self.assertFalse(podcasts.picture_step())
            self.age(podcastpictures.AGAIN + 1)
        self.assertTrue(art.art_path(f"{self.shown()}-300.jpg"))

    def test_one_that_is_added_has_it_soon(self):
        podcasts._wake.clear()
        self.assertTrue(podcasts.remove(1))
        with mock.patch.object(podcasts, "_read", lambda address, known=None: (mock.Mock(at=address, status=200, headers={}), feed(item(1)))):
            podcasts.add(podcasts.look("https://files.example/feed")["found"])
        self.assertTrue(podcasts._wake.is_set())

    def test_a_link_that_is_looked_at_shows_it_when_it_comes_quickly(self):
        read = mock.patch.object(podcasts, "_read", lambda address, known=None: (mock.Mock(at=address, status=200, headers={}), with_picture))
        with_picture = feed(item(1)).replace(b"<item>", f'<itunes:image href="{PICTURE}"/><item>'.encode(), 1)
        with read, mock.patch.object(podcastpictures, "WAITS", 0.05):
            self.server.answers["/cover.jpg"] = lambda h: (time.sleep(0.3), h.say(200, picture()))
            self.assertEqual(podcasts.look("https://files.example/feed")["art_hash"], "")
        podcastpictures.fetch(PICTURE)  # once that one is over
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
