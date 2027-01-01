"""Cover picker: candidates from the files, choosing, rescans, the automatic pick, and the HTTP routes.
Online sources are never reached: downloads and searches are replaced by local images."""

import http.server
import json
import os
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from server import config, covers, database, libraries, metadata, news, renderers, scanner
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


def _image(path: Path, color: str) -> bytes:
    subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", f"color=c={color}:s=200x200", "-frames:v", "1", str(path)], check=True)
    return path.read_bytes()


def _tone(path: Path, tags: dict):
    args = [FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1"]
    for k, v in tags.items():
        args += ["-metadata", f"{k}={v}"]
    subprocess.run([*args, str(path)], check=True)


class UrlTest(unittest.TestCase):
    def test_only_known_https_image_hosts(self):
        self.assertTrue(covers.allowed_image_url("https://coverartarchive.org/release/x/front-250"))
        self.assertTrue(covers.allowed_image_url("https://ia800.us.archive.org/a.jpg"))
        self.assertTrue(covers.allowed_image_url("https://is1-ssl.mzstatic.com/image/a/300x300bb.jpg"))
        self.assertTrue(covers.allowed_image_url("https://cdn-images.dzcdn.net/images/cover/a/1000x1000.jpg"))
        self.assertFalse(covers.allowed_image_url("http://coverartarchive.org/release/x/front"))  # not https
        self.assertFalse(covers.allowed_image_url("https://evil.example/archive.org.jpg"))
        self.assertFalse(covers.allowed_image_url("https://notarchive.org/a.jpg"))
        self.assertFalse(covers.allowed_image_url("https://192.168.1.2/a.jpg"))
        with self.assertRaises(covers.CoverError):
            covers.fetch_image("https://example.com/a.jpg")

    def test_strict_match_for_the_automatic_pick(self):
        album = {"title": "Hi Scores (Remastered)", "artist": "Boards of Canada"}
        self.assertTrue(covers._matches({"label": "Hi Scores", "artist": "Boards of Canada"}, album))
        self.assertFalse(covers._matches({"label": "20 All-Time Greatest Hits!", "artist": "James Brown"}, album))
        self.assertFalse(covers._matches({"label": "Hi Scores", "artist": "Someone Else"}, album))
        self.assertTrue(covers._matches({"label": "Hi Scores", "artist": "Anyone"}, {"title": "Hi Scores", "artist": "Various Artists"}))

    def test_of_a_series_only_the_very_one(self):
        """Nearly the same letters, and another album."""
        for a, b, same in (
            ("Desk Lamp Office 97", "Desk Lamp Office 97", True),
            ("Desk Lamp Office 97", "Desk Lamp Office 2007", False),
            ("Desk Lamp Office 97", "Desk Lamp Office 98", False),
            ("Desk Lamp Office 97", "Desk Lamp Office", False),
            ("Night Bus Vol. 2", "Night Bus Vol. 02", True),
            ("Night Bus Vol. 2", "Night Bus Volume II", True),
            ("Night Bus Vol.\uff12", "Night Bus Vol.2", True),
            ("Orbit Rising II", "Orbit Rising III", False),
            ("Orbit Rising", "Orbit Rising II", False),
            ("10000 Nights", "10,000 Nights", True),
            ("Selected Lamp Works 85-92", "Selected Lamp Works 1985-1992", True),
            ("Live at the Old Mill '69", "Live at the Old Mill 1969", True),
            ("Songs for the Night Bus (Disc 1)", "Songs for the Night Bus", True),
            ("Songs for the Night Bus (1964)", "Songs for the Night Bus", True),
            ("Songs for the Night Bus", "Songs for the Night Bus (2009 Mix)", True),
            ("Live at the Mill (1999)", "Live at the Mill (2005)", False),
            ("Songs for the Night Bus (25th Anniversary Edition)", "Songs for the Night Bus", True),
            ("Songs for the Night Bus [2CD Deluxe]", "Songs for the Night Bus", True),
            ("Songs for the Night Bus Disc 1", "Songs for the Night Bus", True),
            ("Songs for the Night Bus - CD 1", "Songs for the Night Bus", True),
            ("Symphonies Nos. 40-41", "Symphonies Nos. 40 & 41", True),
            ("Live at the Mill 1999-07-12", "Live at the Mill 1999.07.12", True),
            ("Hits of the 80s", "Hits of the 1980s", True),
            ("Lamp Magazine Sampler CD 12", "Lamp Magazine Sampler CD 13", False),
            ("Orbit XIV", "Orbit XVI", False),
            ("Orbit XIV", "Orbit 14", True),
            ("Night Bus Vol. V", "Night Bus Vol. X", False),
            ("Night Bus Volume I", "Night Bus Volume 1", True),
        ):
            for x, y in ((a, b), (b, a)):
                self.assertEqual(metadata.same_numbers(x, y), same, (x, y))
        began = time.monotonic()
        for odd in ("(cd " * 20_000, "(" * 50_000, " " * 50_000, "1985 -" * 9_000):
            metadata.same_numbers(odd, odd + "x")
        self.assertLess(time.monotonic() - began, 2, "a title made to be searched for long")
        album = {"title": "Desk Lamp Office 97", "artist": "Various Artists"}
        self.assertFalse(covers._matches({"label": "Desk Lamp Office 2007", "artist": "Various Artists"}, album))
        self.assertTrue(covers._matches({"label": "Desk Lamp Office 97", "artist": "Various Artists"}, album))


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class CoversTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        music = root / "music"
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE)
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = music, root / "art", str(music), True
        config.ART_DIR.mkdir()
        cls.settings = mock.patch.object(renderers, "load_settings", return_value={})
        cls.settings.start()
        database.connect(root / "library.db")

        a = music / "Aphex Twin - Drukqs"  # no art at all
        a.mkdir(parents=True)
        _tone(a / "01.flac", {"title": "Jynweythek", "artist": "Aphex Twin", "album": "Drukqs", "track": 1})
        b = music / "Ken Ishii - Jelly Tones"  # two images in the folder
        b.mkdir()
        _tone(b / "01.flac", {"title": "Extra", "artist": "Ken Ishii", "album": "Jelly Tones", "track": 1})
        _image(b / "back.jpg", "blue")
        _image(b / "folder.jpg", "green")
        cls.online = _image(root / "online.jpg", "red")
        cls.music = music
        scanner.scan(music)
        cls.drukqs = database.query("SELECT id, key FROM albums WHERE title = 'Drukqs'")[0]
        cls.jelly = database.query("SELECT id, key, art_hash FROM albums WHERE title = 'Jelly Tones'")[0]
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.settings.stop()
        config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = cls.saved
        cls.tmp.cleanup()

    def setUp(self):
        with database.lock():
            database.conn().execute("DELETE FROM u.album_covers")
            database.conn().commit()
        scanner.refresh_art(libraries.roots(), progress=False)

    def _art(self, album):
        return database.get_album(album["id"])["art_hash"]

    def _fake_download(self):
        return mock.patch.object(covers, "fetch_image", return_value=("image/jpeg", self.online))

    def test_1_files_offer_every_folder_image(self):
        found = covers.candidates(self.jelly["id"], "files")
        self.assertEqual([c["label"] for c in found], ["back.jpg", "folder.jpg"])
        self.assertIn(self.jelly["art_hash"], [c["digest"] for c in found])  # folder.jpg is the automatic one
        self.assertEqual(covers.candidates(self.drukqs["id"], "files"), [])

    def test_1b_whoever_changes_a_cover_it_is_told(self):
        """To the open connections (server/news.py): once it is in the library, and only when it is another one."""
        back = covers.candidates(self.jelly["id"], "files")[0]["digest"]

        def told(what):
            n = news.now()["library_turn"]
            what()
            return news.now()["library_turn"] != n

        def choose():
            covers.choose(self.jelly["id"], digest=back)

        def lost():
            with database.lock():
                database.conn().execute("UPDATE albums SET art_hash = '' WHERE id = ?", (self.jelly["id"],))  # as in a folder with another name
                database.conn().commit()

        with mock.patch.multiple(news, GAP=0.0, COVERS_GAP=0.0):
            self.assertTrue(told(choose))
            self.assertFalse(told(lambda: scanner.refresh_art(libraries.roots(), progress=False)))
            lost()
            self.assertTrue(told(lambda: scanner.refresh_art(libraries.roots(), progress=False)), "the chosen one is laid again")
            self.assertTrue(told(lambda: covers.reset(self.jelly["id"])))
            self.assertTrue(told(lambda: covers.upload(self.jelly["id"], "image/jpeg", self.online)))
            with mock.patch.dict(scanner._state, {"running": True}):
                self.assertTrue(told(choose), "it is not the scan's: not held back until that ends")
                self.assertTrue(told(lambda: covers.reset(self.jelly["id"])))

    def test_2_chosen_cover_wins_and_survives_a_rescan(self):
        back = covers.candidates(self.jelly["id"], "files")[0]["digest"]
        covers.choose(self.jelly["id"], digest=back)
        self.assertEqual(self._art(self.jelly), back)
        self.assertEqual(database.get_album(self.jelly["id"])["cover_source"], "files")
        scanner.refresh_art(libraries.roots(), progress=False)
        self.assertEqual(self._art(self.jelly), back)
        with self._fake_download():
            online = covers.choose(self.jelly["id"], url="https://coverartarchive.org/release/x/front-1200", source="musicbrainz")
        self.assertNotIn(online, (back, self.jelly["art_hash"]))
        self.assertTrue((config.ART_DIR / f"{online}-300.jpg").is_file())
        self.assertEqual(database.get_album(self.jelly["id"])["cover_source"], "musicbrainz")
        covers.reset(self.jelly["id"])
        self.assertEqual(self._art(self.jelly), self.jelly["art_hash"])  # back to folder.jpg
        self.assertEqual(database.get_album(self.jelly["id"])["cover_source"], "")

    def test_3_unknown_digest_refused(self):
        with self.assertRaises(covers.CoverError):
            covers.choose(self.jelly["id"], digest="0123456789abcdef")

    def test_4_automatic_pick_only_for_albums_without_art(self):
        todo = covers.albums_without_cover()
        self.assertEqual([a["id"] for a in todo], [self.drukqs["id"]])
        cands = [("apple", "https://is1-ssl.mzstatic.com/a/1200x1200bb.jpg")]
        before = scanner.covers_count()
        with self._fake_download(), mock.patch.object(covers, "auto_candidates", return_value=iter(cands)), mock.patch.object(covers.time, "sleep"):
            self.assertEqual(covers.run_auto_pass(), 1)
        self.assertTrue(self._art(self.drukqs))
        self.assertGreater(scanner.covers_count(), before, "found in the background: told to open pages (news.regrouped)")
        self.assertEqual(covers.auto_state()["found"], 1)
        self.assertEqual(covers.albums_without_cover(), [])
        # files gain art later: they win over the automatic pick
        folder = self.music / "Aphex Twin - Drukqs" / "cover.jpg"
        _image(folder, "yellow")
        try:
            scanner.refresh_art(libraries.roots(), progress=False)
            self.assertEqual(self._art(self.drukqs), covers.candidates(self.drukqs["id"], "files")[0]["digest"])
            self.assertIsNone(covers.chosen(self.drukqs["key"]))
        finally:
            folder.unlink()
            scanner.refresh_art(libraries.roots(), progress=False)

    def test_4a_a_picture_that_cannot_be_read_does_not_take_the_automatic_pick_away(self):
        """A cover.jpg that is damaged: each scan dropped the found cover, and it was looked for online again."""

        def now():
            row = database.query("SELECT digest, auto FROM u.album_covers WHERE album_key = ?", (self.drukqs["key"],))
            shown = database.query("SELECT art_hash FROM albums WHERE id = ?", (self.drukqs["id"],))[0]["art_hash"]
            return (row[0]["digest"], row[0]["auto"]) if row else None, shown

        image = self.music / "Aphex Twin - Drukqs" / "folder.jpg"
        with self._fake_download():
            covers.choose(self.drukqs["id"], url="https://coverartarchive.org/release/x/front-1200", source="musicbrainz", auto=True)
        picked = now()[1]
        self.assertTrue(picked)
        try:
            image.write_bytes(b"\0" * 2000)
            for _ in range(3):
                self.assertEqual(scanner.refresh_art(libraries.roots(), progress=False), 0)
                self.assertEqual(now(), ((picked, 1), picked))
            _image(image, "white")  # and one that can be read wins, as before
            scanner.refresh_art(libraries.roots(), progress=False)
            row, shown = now()
            self.assertIsNone(row)
            self.assertNotIn(shown, ("", picked))
        finally:
            image.unlink(missing_ok=True)
            scanner.refresh_art(libraries.roots(), progress=False)

    def test_4aa_a_picture_that_can_be_read_wins_whenever_the_pick_came(self):
        """The search found one after the scan had read the file; and a file that could not be read just once."""
        image = self.music / "Aphex Twin - Drukqs" / "folder.jpg"

        def pick():
            with self._fake_download():
                covers.choose(self.drukqs["id"], url="https://coverartarchive.org/release/x/front-1200", source="musicbrainz", auto=True)

        try:
            _image(image, "white")
            scanner.refresh_art(libraries.roots(), progress=False)
            own = self._art(self.drukqs)
            pick()
            self.assertNotEqual(self._art(self.drukqs), own)
            scanner.refresh_art(libraries.roots(), progress=False)
            self.assertEqual((self._art(self.drukqs), covers.chosen(self.drukqs["key"])), (own, None))

            os.utime(image, (1, 1))
            with mock.patch.object(scanner.art, "make_thumbnails", return_value=""):
                scanner.refresh_art(libraries.roots(), progress=False)
            self.assertEqual(self._art(self.drukqs), "")
            pick()
            scanner.refresh_art(libraries.roots(), progress=False)
            self.assertEqual((self._art(self.drukqs), covers.chosen(self.drukqs["key"])), (own, None))
        finally:
            image.unlink(missing_ok=True)
            scanner.refresh_art(libraries.roots(), progress=False)

    def test_4b_a_cover_chosen_while_the_automatic_search_runs_stays(self):
        found = [("apple", "https://is1-ssl.mzstatic.com/a/1200x1200bb.jpg")]
        theirs = {
            "their own picture": lambda: covers.upload(self.drukqs["id"], "image/jpeg", self.online),
            "none at all": lambda: covers.reset(self.drukqs["id"]),
        }
        for when in ("before its turn", "while it is looked for"):
            for name, choose in theirs.items():
                for online in ([], found):
                    with self.subTest(when, chosen=name, found=bool(online)):
                        self.setUp()
                        todo = covers.albums_without_cover()
                        self.assertEqual([a["id"] for a in todo], [self.drukqs["id"]])

                        def list_made(retry, todo=todo, choose=choose):
                            choose()
                            return todo

                        def looked(album, online=online, choose=choose):
                            choose()
                            return iter(online)

                        lists = {"side_effect": list_made} if when == "before its turn" else {"return_value": todo}
                        with (
                            mock.patch.object(covers, "albums_without_cover", **lists),
                            mock.patch.object(covers, "auto_candidates", side_effect=looked) as asked,
                            mock.patch.object(covers, "fetch_image", return_value=("image/jpeg", _image(self.music.parent / "other.jpg", "white"))),
                            mock.patch.object(covers.time, "sleep"),
                        ):
                            covers.run_auto_pass()
                        self.assertEqual(asked.called, when != "before its turn", "chosen by then: nothing to look for")
                        row = database.query("SELECT digest, source, auto FROM u.album_covers WHERE album_key = ?", (self.drukqs["key"],))[0]
                        self.assertEqual((row["source"], row["auto"]), ("upload" if name == "their own picture" else "files", 0))
                        self.assertEqual(self._art(self.drukqs), row["digest"])
                        self.assertEqual(covers.auto_state()["found"], 0)

    def test_4c_a_cover_chosen_while_a_scan_makes_the_pictures_stays(self):
        make, picture = scanner.art.make_thumbnails, self.music.parent / "theirs.jpg"
        front = self.music / "Ken Ishii - Jelly Tones" / "folder.jpg"

        def meanwhile(src, *args):
            if src == front:
                covers.upload(self.jelly["id"], "image/jpeg", _image(picture, "white"))
            return make(src, *args)

        os.utime(front, (1, 1))  # another date: its picture is made again
        with mock.patch.object(scanner.art, "make_thumbnails", side_effect=meanwhile):
            scanner.refresh_art(libraries.roots(), progress=False)
        chosen = covers.chosen(self.jelly["key"])
        self.assertEqual((chosen["source"], self._art(self.jelly)), ("upload", chosen["digest"]))

    def test_5_nothing_found_or_reset_is_not_retried_at_once(self):
        with mock.patch.object(covers, "auto_candidates", return_value=iter([])), mock.patch.object(covers.time, "sleep"):
            covers.run_auto_pass()
        self.assertEqual(self._art(self.drukqs), "")
        self.assertEqual(covers.albums_without_cover(), [])  # tried again in 30 days
        self.assertEqual([a["id"] for a in covers.albums_without_cover(retry=True)], [self.drukqs["id"]])  # or at a re-sync
        with database.lock():
            database.conn().execute("DELETE FROM u.album_covers")
            database.conn().commit()
        with self._fake_download():
            covers.choose(self.drukqs["id"], url="https://coverartarchive.org/x/front-1200", source="musicbrainz", auto=True)
        covers.reset(self.drukqs["id"])  # the owner does not want it
        self.assertEqual(self._art(self.drukqs), "")
        self.assertEqual(covers.albums_without_cover(), [])
        self.assertEqual(covers.albums_without_cover(retry=True), [])  # not even at a re-sync

    def test_5b_a_title_of_signs_only_matches_no_other_one(self):
        album = {"id": 1, "key": "x", "title": "+", "artist": "Some One"}
        found = [{"label": t, "artist": "Some One", "url": f"https://is1-ssl.mzstatic.com/{n}.jpg"} for n, t in enumerate(("=", "* * *", "+ (Deluxe Edition)"))]
        with (
            mock.patch.object(metadata, "get_info", return_value=None),
            mock.patch.object(covers, "_apple", return_value=found),
            mock.patch.object(covers, "_deezer", return_value=found[:2]),
        ):
            self.assertEqual(list(covers.auto_candidates(album, [])), [("apple", found[2]["url"])])
        self.assertEqual(metadata._similar("Some One!", "some one"), 1, "with words, the signs do not count")
        self.assertEqual(metadata._similar("", "="), 0)
        for ours, theirs in (("( )", "()"), ("…", "..."), (". . .", "..."), ("+", "\uff0b")):
            self.assertEqual(metadata._similar(ours, theirs), 1, "the same signs, written another way")

    def test_6_auto_candidates_apple_first(self):
        album = {"id": self.drukqs["id"], "key": self.drukqs["key"], "title": "Drukqs", "artist": "Aphex Twin"}
        apple = [{"label": "Drukqs", "artist": "Aphex Twin", "url": "https://is1-ssl.mzstatic.com/d.jpg"}]
        with (
            mock.patch.object(metadata, "get_info", return_value={"mbid": "abc"}),
            mock.patch.object(covers, "_apple", return_value=apple),
            mock.patch.object(covers, "_deezer", return_value=[]),
        ):
            got = list(covers.auto_candidates(album, []))
        self.assertEqual(got[0], ("apple", "https://is1-ssl.mzstatic.com/d.jpg"))  # the owner's order: Apple first
        self.assertEqual(got[1], ("musicbrainz", "https://coverartarchive.org/release-group/abc/front-1200"))

    def _post(self, path, body):
        req = urllib.request.Request(self.base + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req) as r:
            return json.loads(r.read())

    def test_7_http_routes(self):
        with urllib.request.urlopen(f"{self.base}/api/albums/{self.jelly['id']}/covers?source=files") as r:
            found = json.loads(r.read())["candidates"]
        self.assertEqual(len(found), 2)
        album = self._post(f"/api/albums/{self.jelly['id']}/cover", {"digest": found[0]["digest"]})
        self.assertEqual(album["art_hash"], found[0]["digest"])
        album = self._post(f"/api/albums/{self.jelly['id']}/cover/reset", {})
        self.assertEqual(album["art_hash"], self.jelly["art_hash"])
        with self.assertRaises(urllib.error.HTTPError) as e:
            self._post(f"/api/albums/{self.jelly['id']}/cover", {"url": "https://example.com/a.jpg"})
        self.assertEqual(e.exception.code, 400)
        with self.assertRaises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(f"{self.base}/api/albums/{self.jelly['id']}/covers?source=nope")
        self.assertEqual(e.exception.code, 400)
        with self.assertRaises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(f"{self.base}/api/covers/image?u=https%3A%2F%2Fexample.com%2Fa.jpg")
        self.assertEqual(e.exception.code, 404)
        with self.assertRaises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(f"{self.base}/api/albums/99999/covers?source=files")
        self.assertEqual(e.exception.code, 404)

    def test_a_place_that_does_not_answer_is_not_the_last_one_asked(self):
        album = {"id": 1, "key": "k", "title": "Orbits", "artist": "Ada"}
        down = mock.patch.object(covers, "_apple", side_effect=OSError("refused"))
        with down, mock.patch.object(covers, "_deezer", return_value=[{"label": "Orbits", "artist": "Ada", "url": "https://x/1.jpg"}]):
            with mock.patch.object(covers, "choose", return_value="d"):
                self.assertEqual(covers.auto_pick(album), "deezer")
        with down, mock.patch.object(covers, "_deezer", return_value=[]), self.assertRaises(OSError):
            covers.auto_pick(album)  # tried again, not noted as an album without a cover


if __name__ == "__main__":
    unittest.main()
