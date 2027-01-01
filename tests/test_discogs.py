"""Discogs (server/discogs.py) against a pretend Discogs on localhost: token, matching, links, covers, rate limit."""

import http.server
import json
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path
from unittest import mock

from server import backup, config, covers, database, discogs, metadata, renderers, userdata
from server.handler import Handler

TOKEN = "fakeTokenFakeTokenFakeToken1234"
IMG = "https://i.discogs.com/fake"


class FakeDiscogs(http.server.BaseHTTPRequestHandler):
    d = None  # the state, set per test

    def log_message(self, *a):
        pass

    def do_GET(self):
        d, url = self.d, urllib.parse.urlparse(self.path)
        params = dict(urllib.parse.parse_qsl(url.query))
        d["asked"].append((url.path, params))
        if d.get("redirect") and url.path != "/elsewhere":
            self.send_response(302)
            self.send_header("Location", "/elsewhere")
            self.end_headers()
            return None
        if url.path == "/elsewhere":
            d["elsewhere_auth"] = self.headers.get("Authorization")
            return self._send(200, {})
        if d.get("status"):
            return self._send(d["status"], {"message": "no"})
        if self.headers.get("Authorization") != f"Discogs token={TOKEN}":
            return self._send(401, {"message": "You must authenticate to access this resource."})
        if url.path == "/oauth/identity":
            return self._send(200, {"id": 1, "username": "example_listener"})
        if url.path == "/database/search":
            return self._send(200, {"results": d["search"](params)})
        body = d["pages"].get(url.path)
        return self._send(200 if body else 404, body or {"message": "not found"})

    def _send(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("X-Discogs-Ratelimit-Remaining", str(self.d.get("remaining", 59)))
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class DiscogsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fake = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeDiscogs)
        cls.app = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        for s in (cls.fake, cls.app):
            threading.Thread(target=s.serve_forever, daemon=True).start()
        cls.base = f"http://127.0.0.1:{cls.app.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        for s in (cls.fake, cls.app):
            s.shutdown()
            s.server_close()

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        for target, name, value in (
            (config, "DATA_DIR", root),
            (config, "ART_DIR", root / "art"),
            (config, "METADATA_ONLINE", True),
            (renderers, "SETTINGS_FILE", root / "settings.json"),
            (discogs, "API", f"http://127.0.0.1:{self.fake.server_address[1]}"),
            (discogs, "request_pass", lambda: None),
            (discogs, "_refused", False),
        ):
            p = mock.patch.object(target, name, value)
            p.start()
            self.addCleanup(p.stop)
        (root / "art").mkdir()
        discogs._sent.clear()
        discogs._hold.update(all=0.0, background=0.0)
        self.d = FakeDiscogs.d = {"asked": [], "pages": {}, "search": lambda q: []}
        self.c = database.connect(root / "library.db")

    def album(self, title="The Fake Album", artist="Test Artist", folder="", year=0, info=None):
        key = f"{folder}\x1f{title}"
        self.c.execute("INSERT INTO albums (key, title, artist, folder, year, added_at) VALUES (?, ?, ?, ?, ?, 1)", (key, title, artist, folder, year))
        self.c.commit()
        if info is not None:
            metadata.store(key, info)
        return database.query("SELECT * FROM albums WHERE key = ?", (key,))[0]

    def connect(self):
        discogs.set_token(TOKEN)
        self.d["asked"].clear()

    # ── the token ──

    def test_token_checked_kept_private_and_never_shown(self):
        self.assertFalse(discogs.enabled())
        with self.assertRaises(ValueError):
            discogs.set_token("short")
        with self.assertRaises(ValueError):
            discogs.set_token(f"{TOKEN}\r\nX-Other: 1")  # nothing but a token goes into the header
        self.assertEqual(self.d["asked"], [])
        with self.assertRaisesRegex(ValueError, "refused"):
            discogs.set_token("anotherTokenanotherToken12345")
        self.assertFalse(discogs.configured())
        discogs.set_token(f"  {TOKEN}\n")  # as pasted
        f = config.DATA_DIR / "discogs.json"
        self.assertEqual(f.stat().st_mode & 0o777, 0o600)
        s = discogs.state()
        self.assertEqual((s["configured"], s["username"], s["error"]), (True, "example_listener", ""))
        self.assertNotIn(TOKEN, json.dumps(s))
        discogs.forget_token()
        self.assertFalse(f.exists() or discogs.configured())

    def test_token_never_in_a_backup(self):
        self.connect()
        (config.DATA_DIR / "settings.json").write_text("{}")
        with zipfile.ZipFile(backup.make_zip(config.DATA_DIR / "backups")) as zf:
            self.assertIn("settings.json", zf.namelist())
            self.assertFalse([n for n in zf.namelist() if "discogs" in n or TOKEN.encode() in zf.read(n)])

    def test_token_does_not_follow_a_redirect(self):
        self.connect()
        self.d["redirect"] = True
        with self.assertRaises(discogs.DiscogsError):
            discogs.request("/masters/1")
        self.assertNotIn("/elsewhere", [path for path, _ in self.d["asked"]])

    def test_token_revoked_later(self):
        self.connect()
        self.d["status"] = 401
        with self.assertRaises(discogs.DiscogsError):
            discogs.request("/masters/1")
        self.assertIn("refuses", discogs.state()["error"])
        self.d["status"] = 0
        discogs.set_token(TOKEN)
        self.assertEqual(discogs.state()["error"], "")

    # ── matching ──

    def test_find_is_strict(self):
        self.connect()
        self.d["search"] = lambda q: (
            [
                {"id": 1, "title": "Someone Else - The Fake Album"},
                {"id": 2, "title": "Test Artist (3)* - Another Record"},
                {"id": 3, "title": "Test Artist (3)* - The Fake Album", "year": "2004"},
                {"id": 4, "title": "Test Artist - The Fake Album", "year": "1999"},
            ]
            if q["type"] == "master"
            else []
        )
        self.assertEqual(discogs.find("The Fake Album (Remastered)", "Test Artist"), ("master", 3))
        self.assertEqual(self.d["asked"][0][1]["release_title"], "The Fake Album")
        self.assertEqual(discogs.find("The Fake Album", "Test Artist", year=1999), ("master", 4))  # same title twice: the year
        self.assertEqual(discogs.find("The Fake Album", "Unknown Band"), ("", 0))
        self.assertEqual(discogs.find("Other", "Test Artist"), ("", 0))

    def test_find_release_without_master_and_dashes_in_names(self):
        self.connect()
        self.d["search"] = lambda q: [{"id": 9, "title": "Jay - Kay - Night - Day"}] if q["type"] == "release" else []
        self.assertEqual(discogs.find("Night - Day", "Jay - Kay"), ("release", 9))

    def test_find_compilation(self):
        """Only Various Artists, or the artist the folder names."""
        self.connect()
        self.d["search"] = lambda q: [{"id": 5, "title": "Some Band - On The Way Home"}]
        self.assertEqual(discogs.find("On The Way Home", "Various Artists", "Mixes/Fake DJ - On The Way Home"), ("", 0))
        self.d["search"] = lambda q: [{"id": 5, "title": "Some Band - On The Way Home"}, {"id": 6, "title": "Fake DJ - On The Way Home"}]
        self.assertEqual(discogs.find("On The Way Home", "Various Artists", "Mixes/Fake DJ - On The Way Home"), ("master", 6))
        self.d["search"] = lambda q: [{"id": 7, "title": "Various - On The Way Home"}]
        self.assertEqual(discogs.find("On The Way Home", "", ""), ("master", 7))

    # ── links ──

    def test_parse(self):
        self.assertEqual(discogs.parse("https://www.discogs.com/master/333041-A-B"), ("master", 333041))
        self.assertEqual(discogs.parse("https://www.discogs.com/fr/release/12-A"), ("release", 12))
        self.assertEqual(discogs.parse("https://www.discogs.com/label/12"), ("", 0))
        self.assertEqual(discogs.parse("https://evil.example/www.discogs.com/master/1"), ("", 0))

    def test_link_from_musicbrainz_wins_and_needs_no_token(self):
        a = self.album(info={"status": "found", "links": [{"type": "Discogs", "url": "https://www.discogs.com/master/7"}]})
        self.c.execute("INSERT INTO u.album_discogs VALUES (?, 'release', 99, 0)", (a["key"],))
        got = database.get_album(a["id"])
        self.assertEqual((got["discogs_url"], got["discogs_covers"]), ("https://www.discogs.com/master/7", False))
        self.connect()
        self.assertTrue(database.get_album(a["id"])["discogs_covers"])
        discogs.refresh(a["id"])
        self.assertEqual(self.d["asked"], [])  # nothing to search

    def test_pass_searches_only_albums_without_a_link_and_once(self):
        self.album("Linked", info={"status": "found", "links": [{"type": "Discogs", "url": "https://www.discogs.com/master/7"}]})
        self.album("Not looked up yet")
        found = self.album("Found Here", info={"status": "not_found"})
        missed = self.album("Nowhere", info={"status": "found", "links": []})
        self.d["search"] = lambda q: [{"id": 11, "title": "Test Artist - Found Here"}]
        self.connect()
        self.assertEqual(discogs.run_pass(), 2)
        self.assertEqual(database.get_album(found["id"])["discogs_url"], "https://www.discogs.com/master/11")
        self.assertEqual(database.get_album(missed["id"])["discogs_url"], "")
        self.assertEqual(discogs.albums_to_find(), [])
        self.c.execute("UPDATE u.album_discogs SET checked_at = 0")
        self.assertEqual([a["title"] for a in discogs.albums_to_find()], ["Nowhere"])  # a miss, a month later

    def test_pass_stops_when_discogs_fails_and_records_nothing(self):
        for n in range(6):
            self.album(f"Album {n}", info={"status": "not_found"})
        self.connect()
        self.d["status"] = 500
        discogs.run_pass()
        self.assertEqual(len(self.d["asked"]), 3)
        self.assertEqual(len(discogs.albums_to_find()), 6)
        self.d.update(status=401, asked=[])
        discogs.run_pass()
        self.assertEqual(len(self.d["asked"]), 1)
        self.assertFalse(discogs.state()["search"]["running"])

    def test_offline_asks_nothing(self):
        a = self.album(info={"status": "not_found"})
        self.connect()
        with mock.patch.object(config, "METADATA_ONLINE", False):
            discogs.run_pass()
            discogs.refresh(a["id"])
            self.assertEqual(covers.candidates(a["id"], "discogs"), [])
        self.assertEqual(self.d["asked"], [])

    def test_link_follows_a_renamed_album(self):
        a = self.album(info={"status": "not_found"})
        self.c.execute("INSERT INTO u.album_discogs VALUES (?, 'master', 5, 0)", (a["key"],))
        userdata.move_album_keys(self.c, {a["key"]: {"new"}})
        self.assertEqual([tuple(r) for r in self.c.execute("SELECT album_key, discogs_id FROM u.album_discogs")], [("new", 5)])

    # ── covers ──

    def test_covers_of_a_master_and_its_pressings(self):
        a = self.album(info={"status": "found", "links": [{"type": "Discogs", "url": "https://www.discogs.com/master/7"}]})
        self.assertEqual(covers.candidates(a["id"], "discogs"), [])  # no token
        self.connect()
        self.d["pages"] = {
            "/masters/7": {
                "title": "The Fake Album",
                "images": [
                    {"type": "secondary", "uri": f"{IMG}/back.jpeg", "uri150": f"{IMG}/back-s.jpeg", "width": 600, "height": 590},
                    {"type": "primary", "uri": f"{IMG}/front.jpeg", "uri150": f"{IMG}/front-s.jpeg", "width": 600, "height": 600},
                ],
            },
            "/masters/7/versions": {
                "versions": [
                    {"id": 70, "title": "The Fake Album", "thumb": f"{IMG}/v70.jpeg", "released": "1999-05-01", "country": "UK", "format": "LP, Album"},
                    {"id": 71, "title": "The Fake Album", "thumb": "", "released": "2000", "country": "US", "format": "CD"},
                ]
            },
            "/releases/70": {"title": "The Fake Album", "images": [{"type": "primary", "uri": f"{IMG}/r70.jpeg", "uri150": f"{IMG}/r70-s.jpeg"}]},
        }
        got = covers.candidates(a["id"], "discogs")
        self.assertEqual([c["url"] for c in got], [f"{IMG}/front.jpeg", f"{IMG}/back.jpeg", "discogs:release/70"])
        self.assertEqual([c["detail"] for c in got], ["600 × 600", "600 × 590", "1999 · UK · LP, Album"])
        fetched = []

        def fetch(url):
            fetched.append(url)
            return "image/jpeg", b"\xff\xd8\xff"

        with mock.patch.object(covers, "fetch_image", fetch), mock.patch.object(covers.art, "make_thumbnails", return_value="abc"):
            covers.choose(a["id"], url="discogs:release/70", source="discogs")
            self.assertEqual(fetched, [f"{IMG}/r70.jpeg"])  # the pressing's full image, asked for now
            with self.assertRaises(covers.CoverError):
                covers.choose(a["id"], url="discogs:release/71", source="discogs")
            with self.assertRaises(covers.CoverError):
                covers.choose(a["id"], url="discogs:../oauth", source="discogs")
        self.assertEqual(database.get_album(a["id"])["cover_source"], "discogs")

    def test_covers_by_words_or_without_a_link(self):
        a = self.album(title="Rare", info={"status": "not_found"})
        self.connect()
        self.d["search"] = lambda q: [
            {
                "id": 1,
                "title": "Test Artist - Rare",
                "year": "1999",
                "country": "UK",
                "format": ["Vinyl", "LP", "LP"],
                "thumb": "",
                "cover_image": f"{IMG}/c.jpeg",
            },
            {"id": 2, "title": "No image", "cover_image": "https://st.discogs.com/x/images/spacer.gif"},
        ]
        got = covers.candidates(a["id"], "discogs")
        self.assertEqual([(c["detail"], c["thumb"]) for c in got], [("1999 · UK · Vinyl, LP", f"{IMG}/c.jpeg")])
        self.assertEqual(self.d["asked"][-1][1]["q"], "Test Artist Rare")
        covers.candidates(a["id"], "discogs", "Other - Words")
        self.assertEqual(self.d["asked"][-1][1]["q"], "Other - Words")

    def test_a_cover_names_the_page_it_is_from(self):
        """As Discogs' API terms ask for: the cover's own page, else the album's, else Discogs."""
        a = self.album(title="Rare", info={"status": "not_found"})
        self.connect()
        self.d["search"] = lambda q: [
            {"id": 12, "title": "Rare", "cover_image": f"{IMG}/c.jpeg"},
            {"id": "x/../y", "title": "Rare", "cover_image": f"{IMG}/d.jpeg"},
        ]
        covers.candidates(a["id"], "discogs")

        def page(url, source="discogs"):
            with (
                mock.patch.object(covers, "fetch_image", return_value=("image/jpeg", b"\xff\xd8\xff")),
                mock.patch.object(covers.art, "make_thumbnails", return_value="abc"),
            ):
                covers.choose(a["id"], url=url, source=source)
            return database.get_album(a["id"])["cover_page"]

        self.assertEqual(page(f"{IMG}/c.jpeg"), "https://www.discogs.com/release/12")
        self.assertEqual(page(f"{IMG}/d.jpeg"), "https://www.discogs.com", "a number that is none")
        self.assertEqual(page(f"{IMG}/c.jpeg", "apple"), "", "nothing beside another's cover")
        discogs._from.clear()  # the server started anew between the picker and the choice, or it was chosen by an older one
        self.assertEqual(page(f"{IMG}/c.jpeg"), "https://www.discogs.com")
        b = self.album(title="Known", info={"status": "found", "links": [{"type": "Discogs", "url": "https://www.discogs.com/master/7"}]})
        covers._store(userdata.album_key(b["id"]), "abd", "discogs", f"{IMG}/old.jpeg")
        database.conn().execute("UPDATE albums SET art_hash = 'abd' WHERE id = ?", (b["id"],))
        self.assertEqual(database.get_album(b["id"])["cover_page"], "https://www.discogs.com/master/7")

    def test_a_set_that_shows_a_cover_picked_for_its_disc(self):
        disc, other = self.album(title="Disc", info={"status": "not_found"}), self.album(title="Together", info={"status": "not_found"})
        covers._store(userdata.album_key(disc["id"]), "abe", "discogs", "discogs:release/12")
        self.assertEqual(database.get_album(other["id"])["cover_page"], "")
        database.conn().execute("UPDATE albums SET art_hash = 'abe' WHERE id = ?", (other["id"],))
        self.assertEqual(database.get_album(other["id"])["cover_page"], "https://www.discogs.com/release/12")

    def test_discogs_image_host_allowed(self):
        self.assertTrue(covers.allowed_image_url(f"{IMG}/a.jpeg"))
        self.assertFalse(covers.allowed_image_url("https://www.discogs.com/a.jpeg"))

    # ── the rate limit ──

    def test_background_leaves_room_for_the_picker(self):
        self.connect()
        now = time.monotonic()
        discogs._sent.extend([now] * discogs.BACKGROUND_PER_MIN)
        waits = []

        def sleep(s):
            waits.append(s)
            discogs._sent.clear()  # a minute later

        # the module's own clock: time.sleep itself is also used by threads other tests left behind
        with mock.patch.object(discogs, "time", mock.Mock(wraps=time, sleep=sleep)):
            discogs.request("/masters/1")
            self.assertEqual(waits, [])  # the picker goes first
            discogs.request("/masters/1", background=True)
            self.assertEqual(len(waits), 1)
            self.d["remaining"] = 3  # another app uses the same allowance
            discogs.request("/masters/1")
            self.assertGreater(discogs._hold["background"], now + 30)

    def test_slow_down(self):
        self.connect()
        self.d["status"] = 429
        with self.assertRaises(discogs.DiscogsError) as e:
            discogs.request("/masters/1")
        self.assertEqual(e.exception.status, 429)
        self.d["asked"].clear()
        with self.assertRaises(discogs.DiscogsError):
            discogs.request("/masters/1")
        self.assertEqual(self.d["asked"], [])  # not even asked for a minute

    # ── HTTP ──

    def _post(self, path, body, headers=None):
        req = urllib.request.Request(
            self.base + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json", **(headers or {})}, method="POST"
        )
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())

    def test_routes(self):
        status, r = self._post("/api/discogs/token", {"token": TOKEN}, {"CF-Ray": "x", "CF-Connecting-IP": "203.0.113.1"})
        self.assertEqual(status, 403)  # through the tunnel
        status, r = self._post("/api/discogs/token", {"token": "no"})
        self.assertEqual(status, 400)
        status, r = self._post("/api/discogs/token", {"token": TOKEN})
        self.assertEqual((status, r["configured"], r["username"]), (200, True, "example_listener"))
        with urllib.request.urlopen(f"{self.base}/api/discogs") as res:
            self.assertNotIn(TOKEN, res.read().decode())
        a = self.album(info={"status": "found", "links": [{"type": "Discogs", "url": "https://www.discogs.com/master/7"}]})
        self.d["status"] = 500
        with urllib.request.urlopen(f"{self.base}/api/albums/{a['id']}/covers?source=discogs") as res:
            r = json.loads(res.read())
        self.assertEqual(r["candidates"], [])
        self.assertIn("Discogs", r["error"])
        status, r = self._post("/api/discogs/forget", {})
        self.assertEqual((status, r["configured"]), (200, False))


if __name__ == "__main__":
    unittest.main()
