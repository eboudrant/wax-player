"""Album editorial: MusicBrainz matching, Wikipedia sections, storage. Offline: HTTP answers are canned fake data."""

import http.server
import json
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.request
from pathlib import Path
from unittest import mock

from server import config, covers, database, discogs, metadata, scanner, userdata
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")

ARTICLE = """The Fake Album is the second studio album by the fictional duo Test Artist.

It was well received.

== Background ==
The duo wrote it in a lighthouse.

=== Recording ===
Recorded on a single night.

== Track listing ==
1. Song one

== Critical reception ==
Critics liked the fake songs.

== References ==
"""


def fake_http(answers: dict):
    """http_json replacement: the first key contained in the URL wins."""

    def get(url, tries=3):
        for key, value in answers.items():
            if key in url:
                if isinstance(value, Exception):
                    raise value
                return value
        return {}

    return get


def mb_search(title="The Fake Album", artist="Test Artist", score=100):
    return {"release-groups": [{"id": "rg-1", "score": score, "title": title, "primary-type": "Album",
                                "first-release-date": "1999-05-01", "artist-credit": [{"name": artist}]}]}  # fmt: skip


MB_DETAIL = {
    "first-release-date": "1999-05-01",
    "primary-type": "Album",
    "genres": [{"name": "ambient", "count": 3}, {"name": "downtempo", "count": 5}],
    "relations": [
        {"type": "wikidata", "url": {"resource": "https://www.wikidata.org/wiki/Q42"}},
        {"type": "discogs", "url": {"resource": "https://www.discogs.com/master/1"}},
        {"type": "discogs", "url": {"resource": "https://www.discogs.com/release/2"}},
        {"type": "allmusic", "url": {"resource": "https://www.allmusic.com/album/mw1"}},
        {"type": "review", "url": {"resource": "https://example.org/review-a"}},
        {"type": "review", "url": {"resource": "https://example.org/review-b"}},
        {"type": "lyrics", "url": {"resource": "https://example.org/lyrics"}},
    ],
}


def wikidata(*langs):
    return {"entities": {"Q42": {"sitelinks": {f"{lang}wiki": {"title": "The Fake Album"} for lang in langs}}}}


def wiki_page(text=ARTICLE):
    return {"query": {"pages": [{"title": "The Fake Album", "extract": text}]}}


class ParsingTest(unittest.TestCase):
    def test_clean_title(self):
        self.assertEqual(metadata.clean_title("Colours (Japan)"), "Colours")
        self.assertEqual(metadata.clean_title("Moon Safari [Deluxe Edition]"), "Moon Safari")
        self.assertEqual(metadata.clean_title("Album (2011 Remaster) [FLAC]"), "Album")
        self.assertEqual(metadata.clean_title("Pacific State - Hidden Place EP"), "Pacific State - Hidden Place EP")
        self.assertEqual(metadata.clean_title("Sea - EP"), "Sea")

    def test_sections(self):
        lead, sections = metadata.split_sections(ARTICLE)
        self.assertTrue(lead.startswith("The Fake Album is"))
        self.assertEqual([s["title"] for s in sections], ["Background", "Critical reception"])  # no track listing, no references
        self.assertIn("Recorded on a single night.", sections[0]["text"])  # sub-section merged into its section


class FetchTest(unittest.TestCase):
    def test_found_with_links_and_wikipedia(self):
        answers = {"release-group/?": mb_search(), "release-group/rg-1": MB_DETAIL, "wikidata.org": wikidata("en", "fr"), "en.wikipedia.org": wiki_page()}
        with mock.patch.object(metadata, "http_json", fake_http(answers)):
            info = metadata.fetch_album_info("The Fake Album (Remastered)", "Test Artist")
        self.assertEqual((info["status"], info["first_release_date"], info["primary_type"]), ("found", "1999-05-01", "Album"))
        self.assertEqual(info["genres"], ["downtempo", "ambient"])  # most voted first
        self.assertEqual([link["type"] for link in info["links"]], ["MusicBrainz", "Wikidata", "Discogs", "AllMusic", "Review", "Review"])
        self.assertEqual((info["wikipedia_lang"], info["wikipedia_url"]), ("en", "https://en.wikipedia.org/wiki/The_Fake_Album"))
        self.assertEqual([s["title"] for s in info["sections"]], ["Background", "Critical reception"])

    def test_other_language_when_no_english_article(self):
        answers = {"release-group/?": mb_search(), "release-group/rg-1": MB_DETAIL, "wikidata.org": wikidata("fr"), "fr.wikipedia.org": wiki_page()}
        with mock.patch.object(metadata, "http_json", fake_http(answers)), mock.patch.object(config, "METADATA_LANG", "en"):
            info = metadata.fetch_album_info("The Fake Album", "Test Artist")
        self.assertEqual(info["wikipedia_lang"], "fr")

    def test_no_match(self):
        for search in (mb_search(score=60), mb_search(title="Something Else"), mb_search(artist="Another Band"), {}):
            with mock.patch.object(metadata, "http_json", fake_http({"release-group/?": search})):
                self.assertEqual(metadata.fetch_album_info("The Fake Album", "Test Artist")["status"], "not_found")

    def test_compilation_ignores_artist(self):
        with mock.patch.object(metadata, "http_json", fake_http({"release-group/?": mb_search(artist="Various Artists"), "release-group/rg-1": {}})):
            self.assertEqual(metadata.fetch_album_info("The Fake Album", "Various Artists")["status"], "found")

    def test_compilation_needs_various_artists_or_the_folder_artist(self):
        """A compilation called like many other albums: a same-titled album of some band is not it."""
        other = mb_search(title="On the Way Home", artist="Some Old Band")
        with mock.patch.object(metadata, "http_json", fake_http({"release-group/?": other})):
            self.assertEqual(metadata.fetch_album_info("On The Way Home", "Various Artists")["status"], "not_found")
            self.assertEqual(metadata.fetch_album_info("On The Way Home", "")["status"], "not_found")
        # the folder names the DJ: a second search with the folder's other words finds the mix credited to them
        mix = mb_search(title="Fabric Presents Fake DJ: On the Way Home", artist="Fake DJ")
        answers = {"artist%3A%28fabric+presents+fake+dj%29": mix, "release-group/?": other, "release-group/rg-1": {}}
        self.assertNotIn("on+the+way+home", "artist%3A%28fabric+presents+fake+dj%29")
        with mock.patch.object(metadata, "http_json", fake_http(answers)):
            info = metadata.fetch_album_info("On The Way Home", "Various Artists", "Bandcamp/fabric presents Fake DJ - On The Way Home")
        self.assertEqual(info["status"], "found")

    def test_of_a_series_not_another_one(self):
        def rg(title, artist):
            return {"id": title, "score": 100, "title": title, "first-release-date": "1997", "artist-credit": [{"name": artist}]}

        for artist in ("Various Artists", "Mara"):
            found = [rg("Desk Lamp Office 2007", artist), rg("Desk Lamp Office 98", artist)]
            with mock.patch.object(metadata, "http_json", fake_http({"release-group/?": {"release-groups": found}})):
                self.assertIsNone(metadata.find_release_group("Desk Lamp Office 97", artist), artist)
                self.assertEqual(metadata.find_release_group("Desk Lamp Office 98", artist)["id"], "Desk Lamp Office 98")
        self.assertFalse(metadata.other_number("Night Bus 2 2011", "Night Bus 2"), "a year that somebody added")
        results = [{"id": 7, "title": "Various - Desk Lamp Office 2007", "year": "2007"}, {"id": 8, "title": "Various - Desk Lamp Office 97", "year": "1997"}]
        self.assertEqual(discogs._best(results, "Desk Lamp Office 97", "Various Artists", "", 0), 8)
        self.assertEqual(discogs._best(results[:1], "Desk Lamp Office 97", "Various Artists", "", 0), 0)

    def test_compilation_year_picks_between_same_titles(self):
        def rg(id_, date):
            return {"id": id_, "score": 100, "title": "Fake Intelligence", "first-release-date": date, "artist-credit": [{"name": "Various Artists"}]}

        with mock.patch.object(metadata, "http_json", fake_http({"release-group/?": {"release-groups": [rg("new", "2018"), rg("old", "1992-07-06")]}})):
            self.assertEqual(metadata.find_release_group("Fake Intelligence", "Various Artists", "Warp/Fake Intelligence (1992)")["id"], "old")
            self.assertEqual(metadata.find_release_group("Fake Intelligence", "Various Artists", "x", 2018)["id"], "new")

    def test_https_only(self):
        with self.assertRaises(ValueError):
            metadata.http_json("http://musicbrainz.org/ws/2/")


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class StorageTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.MUSIC_DIR, config.ART_DIR)
        config.MUSIC_DIR, config.ART_DIR = root / "music", root / "art"
        config.ART_DIR.mkdir()
        d = config.MUSIC_DIR / "Test Artist - The Fake Album"
        d.mkdir(parents=True)
        subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=duration=2", "-metadata", "title=Song one", "-metadata", "artist=Test Artist",
                        "-metadata", "album=The Fake Album", str(d / "01.flac")], check=True)  # fmt: skip
        database.connect(root / "library.db", root / "user.db")
        with mock.patch.object(metadata, "request_pass"):
            scanner.scan(config.MUSIC_DIR)
        cls.album_id = database.list_albums()[0]["id"]
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        config.MUSIC_DIR, config.ART_DIR = cls.saved
        cls.tmp.cleanup()

    def test_1_error_then_retry_then_found(self):
        self.assertEqual(metadata.albums_to_fetch(), [self.album_id])  # never looked up
        with mock.patch.object(metadata, "http_json", fake_http({"musicbrainz.org": OSError("network down")})):
            self.assertEqual(metadata.enrich(self.album_id)["status"], "error")
        self.assertEqual(metadata.albums_to_fetch(), [])  # errors wait a day
        with mock.patch.object(metadata.time, "time", return_value=time.time() + 2 * 86400):
            self.assertEqual(metadata.albums_to_fetch(), [self.album_id])

        answers = {"release-group/?": mb_search(), "release-group/rg-1": MB_DETAIL, "wikidata.org": wikidata("en"), "en.wikipedia.org": wiki_page()}
        with mock.patch.object(metadata, "http_json", fake_http(answers)):
            req = urllib.request.Request(
                f"{self.base}/api/albums/{self.album_id}/info/refresh", data=b"{}", method="POST", headers={"Content-Type": "application/json"}
            )
            with urllib.request.urlopen(req) as r:
                album = json.loads(r.read())
        self.assertEqual(album["info"]["status"], "found")
        self.assertTrue(album["info"]["lead"].startswith("The Fake Album is"))
        self.assertNotIn("key", album)
        self.assertEqual(metadata.albums_to_fetch(), [])  # found: not looked up again

    def test_2_failed_refresh_keeps_what_was_found(self):
        with mock.patch.object(metadata, "http_json", fake_http({"musicbrainz.org": OSError("network down")})):
            info = metadata.enrich(self.album_id)
        self.assertEqual(info["status"], "found")
        self.assertTrue(info["lead"].startswith("The Fake Album is"))

    def test_4_compilations_matched_by_an_older_version_are_looked_up_again(self):
        database.conn().execute("UPDATE albums SET artist = 'Various Artists' WHERE id = ?", (self.album_id,))
        try:
            key = userdata.album_key(self.album_id)
            metadata.store(key, {"status": "found", "mbid": "old"})  # no match version: matched on the title alone
            self.assertEqual(metadata.albums_to_fetch(), [self.album_id])
            metadata.store(key, {"status": "found", "mbid": "new", "match": metadata.MATCH_VERSION})
            self.assertEqual(metadata.albums_to_fetch(), [])
        finally:
            database.conn().execute("UPDATE albums SET artist = 'Test Artist' WHERE id = ?", (self.album_id,))

    def test_5_new_match_drops_the_automatic_cover_of_the_old_one(self):
        key = userdata.album_key(self.album_id)
        answers = {"release-group/?": mb_search(), "release-group/rg-1": MB_DETAIL}
        for auto, kept in ((True, False), (False, True)):  # a cover the owner chose stays
            metadata.store(key, {"status": "found", "mbid": "some-other-album", "match": metadata.MATCH_VERSION})
            covers._store(key, "fake0123456789ab", "musicbrainz", "https://example.org/front", auto=auto)
            with mock.patch.object(metadata, "http_json", fake_http(answers)):
                self.assertEqual(metadata.enrich(self.album_id)["mbid"], "rg-1")
            self.assertEqual(covers.chosen(key) is not None, kept)
        covers._store(key, "fake0123456789ab", "musicbrainz", "https://example.org/front", auto=True)
        with mock.patch.object(metadata, "http_json", fake_http(answers)):
            metadata.enrich(self.album_id)  # same match: the cover stays
        self.assertIsNotNone(covers.chosen(key))

    def test_3_status_reports_progress(self):
        with urllib.request.urlopen(f"{self.base}/api/status") as r:
            self.assertIn("album_info", json.loads(r.read()))


if __name__ == "__main__":
    unittest.main()
