"""Album editorial: MusicBrainz matching, Wikipedia sections, storage. Offline: HTTP answers are canned fake data."""

import contextlib
import http.server
import io
import json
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

from fake_services import Services, leads_to, reply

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


class AskingTest(unittest.TestCase):
    """How often MusicBrainz and Wikipedia are asked again, and when never. No request leaves this machine and nothing sleeps."""

    def setUp(self):
        self.slept = []
        for p in (mock.patch.object(metadata.time, "sleep", self.slept.append), mock.patch.object(metadata, "_mb_last", 0.0)):
            p.start()
            self.addCleanup(p.stop)

    def get(self, *answers, url="https://www.wikidata.org/x", **more):
        with Services(*answers) as s:
            self.asked = s.asked
            return metadata.http_json(url, **more)

    def test_only_https_and_only_the_services_it_knows(self):
        with self.assertRaisesRegex(ValueError, "non-HTTPS"):
            self.get(url="http://www.wikidata.org/x")
        self.assertEqual(self.asked, [])
        for url, said in (("https://example.invalid/", "not an address that is asked"), ("https://www.wikidata.org/x", "leads to another place")):
            with self.subTest(url=url), self.assertRaisesRegex(OSError, said):
                self.get(leads_to("https://example.invalid/"), reply(200, b"{}"), url=url, tries=1)
            self.assertNotIn("https://example.invalid/", self.asked)

    def test_a_busy_server_is_asked_again_a_little_later(self):
        self.assertEqual(self.get(reply(503), reply(429), reply(200, b'{"a": 1}')), {"a": 1})
        self.assertEqual(self.slept, [2, 4])

    def test_after_the_last_try_the_failure_is_told(self):
        for fault, told in ((reply(500), urllib.error.HTTPError), (urllib.error.URLError("down"), urllib.error.URLError), (TimeoutError(), TimeoutError)):
            with self.subTest(told.__name__), self.assertRaises(told):
                self.get(*[fault] * 4)
            self.assertEqual(len(self.asked), 3, told)

    def test_what_is_not_there_is_nothing_and_what_is_refused_is_not_asked_again(self):
        self.assertEqual(self.get(reply(404)), {})
        with self.assertRaises(urllib.error.HTTPError) as e:
            self.get(reply(403), reply(200, b"{}"))
        self.assertEqual((e.exception.code, len(self.asked), self.slept), (403, 1, []))

    def test_too_long_an_answer_is_not_asked_for_again(self):
        with self.assertRaises(metadata.TooLong):
            self.get(reply(200, b'{"a": 12345}'), reply(200, b"{}"), most=4)
        self.assertEqual(len(self.asked), 1)
        self.assertEqual(self.get(reply(200, b"{}"), most=4), {})

    def test_no_tries_is_no_answer(self):
        self.assertEqual(self.get(tries=0), {})


class PassTest(unittest.TestCase):
    """The pass over the albums and the thread that runs it."""

    def setUp(self):
        for p in (mock.patch.object(metadata, "_again", set()), mock.patch.object(metadata, "_trigger", threading.Event())):
            p.start()
            self.addCleanup(p.stop)

    def test_the_found_ones_are_counted_and_a_corrected_album_comes_first(self):
        done = []

        def enrich(i):
            done.append(i)
            if i == 1:
                metadata.look_again(9)
            return {"status": "found" if i == 1 else "not_found"} if i != 3 else None

        with (
            mock.patch.object(metadata, "enrich", enrich),
            mock.patch.object(metadata, "albums_to_fetch", return_value=[1, 2, 3]),
            mock.patch.object(discogs, "refresh") as refresh,
        ):
            self.assertEqual(metadata.run_pass(), 3)
        self.assertEqual(done, [1, 9, 2, 3])
        refresh.assert_called_once_with(9)
        self.assertEqual({k: metadata._state[k] for k in ("running", "done", "total", "found")}, {"running": False, "done": 3, "total": 3, "found": 1})

    def thread(self, rounds, online=True, boxes=True, albums=2):
        from server import boxsets, labels

        class Stop(BaseException):
            pass

        with mock.patch.object(threading, "Thread") as thread:
            metadata.start_background()
        loop, left, out = thread.call_args.kwargs["target"], list(range(rounds)), io.StringIO()
        did = []

        def wait():
            if not left:
                raise Stop
            left.pop()

        def note(name, result=None):
            def call(*a, **k):
                did.append(name)
                if isinstance(result, Exception):
                    raise result
                return result

            return call

        with (
            mock.patch.object(metadata._trigger, "wait", wait),
            mock.patch.object(config, "METADATA_ONLINE", online),
            mock.patch.object(boxsets, "run_pass", note("boxes", boxes)),
            mock.patch.object(scanner, "rebuild_albums", note("regroup")),
            mock.patch.object(database, "rebuild_search_index", note("index")),
            mock.patch.object(scanner, "refresh_art", note("art")),
            mock.patch.object(metadata, "run_pass", note("info", albums)),
            mock.patch.object(labels, "request_pass", note("labels")),
            mock.patch.object(discogs, "request_pass", note("discogs")),
            mock.patch.object(covers, "run_auto_pass", note("covers", albums)),
            contextlib.redirect_stdout(out),
            self.assertRaises(Stop),
        ):
            loop()
        return did, out.getvalue()

    def test_after_a_scan_boxes_come_first_then_info_then_covers(self):
        did, said = self.thread(1)
        self.assertEqual(did, ["boxes", "regroup", "index", "art", "info", "labels", "discogs", "covers"])
        for line in ("box sets:", "looked up 2 albums", "looked for 2 albums"):
            self.assertIn(line, said)

    def test_nothing_new_is_not_regrouped_and_says_nothing(self):
        did, said = self.thread(1, boxes=False, albums=0)
        self.assertEqual((did, said), (["boxes", "info", "labels", "discogs", "covers"], ""))

    def test_offline_the_thread_asks_nothing(self):
        self.assertEqual(self.thread(2, online=False), ([], ""))

    def test_a_failed_pass_does_not_end_the_thread(self):
        did, said = self.thread(2, boxes=OSError("disk"))
        self.assertEqual(did, ["boxes", "boxes"])
        self.assertIn("album info pass failed: disk", said)


class MatchDecisionsTest(unittest.TestCase):
    def test_a_title_of_signs_is_itself_when_the_other_is_words(self):
        self.assertEqual((metadata._similar("+", "Plus"), metadata._similar("Plus", "+"), metadata._similar("+", "+")), (0.0, 0.0, 1.0))

    def test_a_year_written_short_is_that_year_and_no_other_number(self):
        for a, b, same in (
            ("Nights 85-92", "Nights 1985-1992", True),
            ("Summer of '69", "Summer of 1969", True),
            ("Hits of the 80s", "Hits of the 1980", True),
            ("Summer of '69", "Summer of 2069", False),
            ("Summer of '69", "Summer of 1929", False),
            ("Summer of '69", "Summer of 1968", False),
            ("Summer 69", "Summer 1969", False),
        ):
            with self.subTest(a=a, b=b):
                self.assertEqual(metadata.same_numbers(a, b), same)
                self.assertEqual(metadata.same_numbers(b, a), same)

    def found(self, artist, *groups, folder="", year=0):
        rgs = [{"id": i, "score": g.get("score", 100), **g} for i, g in enumerate(groups)]
        with mock.patch.object(metadata, "_search_release_groups", return_value=rgs):
            best = metadata.find_release_group("Fields", artist, folder, year)
        return best and best["id"]

    def credit(self, *names, ids=()):
        return [{"name": n, "artist": {"id": i}} for n, i in zip(names, [*ids, *[""] * len(names)], strict=False)]

    def test_an_artists_album_needs_score_title_and_artist_and_the_best_wins(self):
        good = {"title": "Fields", "artist-credit": self.credit("Pat")}
        for bad in ({**good, "score": metadata.MIN_SCORE - 1}, {**good, "title": "Meadow"}, {**good, "artist-credit": self.credit("Somebody Else")}):
            self.assertIsNone(self.found("Pat", bad), bad)
        self.assertEqual(self.found("Pat", good, dict(good)), 0, "the first of two alike")
        self.assertEqual(self.found("Pat", {**good, "title": "Fieldz"}, good), 1)

    def test_a_compilation_matches_various_artists_or_all_the_artists_its_folder_names(self):
        def rg(*names, **more):
            return {"title": "Fields", "artist-credit": self.credit(*names, **more)}

        self.assertEqual(self.found("", rg("Anybody", ids=(metadata.VARIOUS_MBID,))), 0)
        self.assertEqual(self.found("", rg("VA")), 0)
        self.assertEqual(self.found("", rg("Kim", "?", "Pat"), folder="x/Kim & Pat - Fields"), 0)
        self.assertIsNone(self.found("", rg("Kim", "Lee"), folder="x/Kim - Fields"), "not only one of them")
        self.assertIsNone(self.found("", {"title": "Fields"}, folder="x/Kim - Fields"), "nobody credited")

    def test_a_compilation_that_does_not_fit_or_is_no_better_is_passed_over(self):
        various = {"title": "Fields", "artist-credit": self.credit("Various Artists")}
        self.assertIsNone(self.found("", {**various, "score": metadata.MIN_SCORE - 1}))
        self.assertIsNone(self.found("", {**various, "title": "Meadow"}))
        self.assertEqual(self.found("", various, dict(various)), 0)


class AlbumDecisionsTest(unittest.TestCase):
    def test_only_what_is_under_a_kept_section_and_says_something_is_kept(self):
        kept = metadata.KEEP_SECTIONS[0]
        text = f"=== Before ===\nnot of any\n== Charts ==\n=== Weekly ===\nnumbers\n== {kept} ==\n=== Empty ===\n== {kept} too ==\nwords"
        self.assertEqual([s["text"] for s in metadata.split_sections(text)[1]], ["words"])

    def test_a_link_is_kept_once_and_only_over_https(self):
        relations = [
            {"type": "review", "url": {"resource": "http://example.org/plain"}},
            {"type": "review", "url": {"resource": "https://example.org/a"}},
            {"type": "review", "url": {"resource": "https://example.org/a"}},
            {"type": "lyrics", "url": {"resource": "https://example.org/b"}},
            {"type": "review"},
        ]
        rg = {"id": "rg-1", "title": "T"}
        with (
            mock.patch.object(metadata, "find_release_group", return_value=rg),
            mock.patch.object(metadata, "http_json", return_value={"relations": relations}),
        ):
            info = metadata.fetch_album_info("T", "A")
        self.assertEqual([link["url"] for link in info["links"][1:]], ["https://example.org/a"])

    def test_names_that_are_gone_meanwhile_leave_what_was_there(self):
        info = {"mbid": "m"}
        with (
            mock.patch.object(metadata, "http_json", return_value={}),
            mock.patch.object(metadata.database, "conn"),
            mock.patch.object(metadata, "get_info", return_value=None),
        ):
            self.assertEqual(metadata.add_names("k", info), info)
        with (
            mock.patch.object(metadata, "http_json", return_value={}),
            mock.patch.object(metadata.database, "conn"),
            mock.patch.object(metadata, "get_info", return_value={"mbid": "m", "title": "T"}),
        ):
            self.assertEqual(metadata.add_names("k", info)["title"], "T")

    def enriched(self, old, fetched):
        row = [{"id": 1, "key": "k", "title": "T", "artist": "A", "folder": "", "year": 0}]
        with (
            mock.patch.object(metadata.database, "query", return_value=row),
            mock.patch.object(metadata, "get_info", return_value=old),
            mock.patch.object(metadata, "fetch_album_info", side_effect=fetched),
            mock.patch.object(metadata, "store") as store,
            mock.patch("server.labels.request_pass") as labels,
            mock.patch("server.covers.forget_auto_musicbrainz") as forget,
        ):
            metadata.enrich(1)
        return store.call_args, labels.called, forget.called

    def test_another_match_asks_for_its_label_and_drops_the_old_cover(self):
        old = {"status": "found", "mbid": "a"}
        self.assertEqual(self.enriched(None, [{"status": "not_found"}])[1:], (False, False))
        self.assertEqual(self.enriched(None, [{"status": "found", "mbid": "a"}])[1:], (True, False))
        self.assertEqual(self.enriched(old, [{"status": "found", "mbid": "a"}])[1:], (False, False))
        self.assertEqual(self.enriched(old, [{"status": "found", "mbid": "b"}])[1:], (True, True))
        self.assertEqual(self.enriched(old, [{"status": "not_found"}])[1:], (False, True))

    def test_a_failure_is_written_down_unless_something_was_found_before(self):
        self.assertIsNone(self.enriched({"status": "found"}, OSError("cut"))[0])
        for old in (None, {"status": "not_found"}):
            self.assertEqual(self.enriched(old, OSError("cut"))[0].kwargs, {"error": "cut"})
        self.assertEqual(self.enriched(None, ValueError())[0].kwargs, {"error": "ValueError"})


class WikipediaEdgesTest(unittest.TestCase):
    def test_numbers_in_words_that_are_none_stay(self):
        self.assertEqual(metadata._roman(""), "")
        self.assertEqual(metadata._roman("mix"), "mix")
        self.assertEqual((metadata._roman("xiv"), metadata._roman("xxxix")), ("14", "39"))

    def test_a_page_without_the_language_is_none(self):
        data = {"entities": {"Q1": {"sitelinks": {"dewiki": {"title": "X"}}}}}
        with mock.patch.object(metadata, "http_json", return_value=data) as http:
            self.assertIsNone(metadata._wikipedia_title("https://www.wikidata.org/wiki/Q1", ["en", "fr"]))
            self.assertEqual(metadata._wikipedia_title("https://www.wikidata.org/wiki/Q1", ["en", "de"]), ("de", "X"))
        with mock.patch.object(metadata, "http_json") as http:
            self.assertIsNone(metadata._wikipedia_title("https://www.wikidata.org/wiki/Property:P1", ["en"]))
        http.assert_not_called()

    def test_sections_stop_where_they_would_be_too_long(self):
        text = f"Lead\n== {metadata.KEEP_SECTIONS[0]} ==\nshort\n== {metadata.KEEP_SECTIONS[0]} two ==\n" + "x" * 50
        with mock.patch.object(metadata, "MAX_EDITORIAL_CHARS", 20):
            lead, kept = metadata.split_sections(text)
        self.assertEqual((lead, [s["text"] for s in kept]), ("Lead", ["short"]))

    def test_a_missing_article_is_nothing(self):
        for answer in ({}, {"query": {"pages": [{"missing": True, "extract": "x"}]}}, {"query": {"pages": [{"extract": ""}]}}):
            with mock.patch.object(metadata, "http_json", return_value=answer):
                self.assertEqual(metadata.wikipedia_article("en", "Nothing"), {}, answer)


if __name__ == "__main__":
    unittest.main()
