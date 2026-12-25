"""End-to-end library: scan a generated music folder with ffmpeg, then query the HTTP API."""

import http.server
import json
import re
import shutil
import subprocess
import tempfile
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from unittest import mock

from server import config, database, scanner
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


def _tone(path: Path, seconds=2, tags=None, cover: Path | None = None):
    args = [FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency=440:duration={seconds}"]
    if cover:
        args += ["-i", str(cover), "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic"]
    for k, v in (tags or {}).items():
        args += ["-metadata", f"{k}={v}"]
    subprocess.run([*args, str(path)], check=True)


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class LibraryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        music = root / "music"
        cls.saved = (config.MUSIC_DIR, config.ART_DIR, config.SCAN_WORKERS, config.MUSIC_DIR_DISPLAY)
        config.MUSIC_DIR, config.ART_DIR, config.SCAN_WORKERS, config.MUSIC_DIR_DISPLAY = music, root / "art", 4, str(music)
        config.ART_DIR.mkdir()
        database.connect(root / "library.db")

        # Tagged FLAC album with embedded art
        cover = root / "cover.jpg"
        subprocess.run([FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=c=orange:s=200x200", "-frames:v", "1", str(cover)], check=True)
        a = music / "Boards of Canada - Hi Scores"
        a.mkdir(parents=True)
        for n in (1, 2):
            _tone(a / f"0{n}.flac", tags={"title": f"Song {n}", "artist": "Boards of Canada", "album": "Hi Scores", "track": n, "date": "1996"}, cover=cover)

        # Untagged WAV rip with a cue sheet and an "Artist - Album.jpg" image
        b = music / "Ken Ishii - Mix-Up, Volume 3"
        b.mkdir()
        _tone(b / "01 - Ken Ishii - Kala.wav")
        (b / "Mix-Up, Volume 3.cue").write_text(
            'PERFORMER "Ken Ishii"\nTITLE "Mix-Up, Volume 3"\nFILE "01 - Ken Ishii - Kala.wav" WAVE\n  TRACK 01 AUDIO\n    TITLE "Kala"\n'
        )
        shutil.copy(cover, b / "Ken Ishii - Mix-Up, Volume 3.jpg")

        # Two disc folders, one album
        for d in (1, 2):
            c = music / "Aphex Twin - Drukqs" / f"CD{d}"
            c.mkdir(parents=True)
            _tone(c / "01.flac", tags={"title": f"Disc {d} opener", "artist": "Aphex Twin", "album": "Drukqs", "track": 1})

        # Synology housekeeping folder: must be skipped
        (music / "@eaDir").mkdir()
        _tone(music / "@eaDir" / "junk.flac")

        cls.changes = scanner.scan(music)
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        config.MUSIC_DIR, config.ART_DIR, config.SCAN_WORKERS, config.MUSIC_DIR_DISPLAY = cls.saved
        cls.tmp.cleanup()

    def get(self, path, headers=None):
        req = urllib.request.Request(self.base + path, headers=headers or {})
        with urllib.request.urlopen(req) as r:
            return r.status, dict(r.headers), r.read()

    def albums(self):
        return {a["title"]: a for a in json.loads(self.get("/api/albums")[2])}

    def test_scan_counts(self):
        self.assertEqual(self.changes["files"], 5)  # @eaDir skipped
        self.assertEqual(self.changes["albums"], 3)

    def test_albums(self):
        albums = self.albums()
        self.assertEqual(set(albums), {"Hi Scores", "Mix-Up, Volume 3", "Drukqs"})
        hi = albums["Hi Scores"]
        self.assertEqual((hi["artist"], hi["year"], hi["track_count"], hi["format"]), ("Boards of Canada", 1996, 2, "FLAC 16/44.1"))
        self.assertTrue(hi["art_hash"])
        self.assertTrue(albums["Mix-Up, Volume 3"]["art_hash"])  # folder image with any name
        self.assertEqual(albums["Drukqs"]["track_count"], 2)

    def test_album_detail_and_discs(self):
        drukqs = json.loads(self.get(f"/api/albums/{self.albums()['Drukqs']['id']}")[2])
        self.assertEqual([(t["disc_no"], t["title"]) for t in drukqs["tracks"]], [(1, "Disc 1 opener"), (2, "Disc 2 opener")])
        mixup = json.loads(self.get(f"/api/albums/{self.albums()['Mix-Up, Volume 3']['id']}")[2])
        self.assertEqual(mixup["path"], f"{config.MUSIC_DIR}/Ken Ishii - Mix-Up, Volume 3")  # full folder path for the UI
        self.assertEqual(drukqs["path"], f"{config.MUSIC_DIR}/Aphex Twin - Drukqs")  # disc folders: the album folder
        kala = mixup["tracks"][0]
        self.assertEqual((kala["title"], kala["track_no"]), ("Kala", 1))

    def test_display_path_uses_the_host_path(self):
        saved = config.MUSIC_DIR_DISPLAY
        try:
            config.MUSIC_DIR_DISPLAY = "/volume1/music/"
            self.assertEqual(database.display_path("Artist - Album"), "/volume1/music/Artist - Album")
            self.assertEqual(database.display_path("."), "/volume1/music")  # files at the share root
        finally:
            config.MUSIC_DIR_DISPLAY = saved
        self.assertIn("folder", json.loads(self.get("/api/albums")[2])[0])  # cards and filter use it

    def search(self, q):
        return json.loads(self.get(f"/api/search?q={urllib.parse.quote(q)}")[2])["tracks"]

    def test_search_tracks(self):
        self.assertEqual([t["title"] for t in self.search("kala")], ["Kala"])  # cue-sheet title of an untagged WAV
        self.assertEqual({t["title"] for t in self.search("son")}, {"Song 1", "Song 2"})  # prefix match
        self.assertEqual([t["title"] for t in self.search("boards 2")], ["Song 2"])  # every word must match (artist + title)
        hit = self.search("disc 2 opener")[0]
        self.assertEqual((hit["album"], hit["disc_no"]), ("Drukqs", 2))  # album info for the result row
        self.assertEqual(self.search(""), [])
        self.assertEqual(self.search('"); DROP TABLE tracks; --'), [])  # quotes and operators are plain words

    def test_art_is_content_addressed_and_cached(self):
        h = self.albums()["Hi Scores"]["art_hash"]
        status, headers, body = self.get(f"/art/{h}-300.jpg")
        self.assertEqual(status, 200)
        self.assertTrue(body.startswith(b"\xff\xd8"))
        self.assertIn("immutable", headers["Cache-Control"])

    def test_media_range_and_dlna_headers(self):
        track = json.loads(self.get(f"/api/albums/{self.albums()['Hi Scores']['id']}")[2])["tracks"][0]
        status, headers, body = self.get(f"/media/{track['id']}.flac", {"Range": "bytes=0-99"})
        self.assertEqual((status, len(body)), (206, 100))
        self.assertEqual(headers["Content-Type"], "audio/flac")
        self.assertTrue(headers["Content-Range"].startswith("bytes 0-99/"))
        self.assertIn("DLNA.ORG_OP=11", headers["contentFeatures.dlna.org"], "seek by time and by bytes")

    def test_media_time_seek(self):
        track = json.loads(self.get(f"/api/albums/{self.albums()['Hi Scores']['id']}")[2])["tracks"][0]
        size = int(self.get(f"/media/{track['id']}.flac")[1]["Content-Length"])
        status, headers, body = self.get(f"/media/{track['id']}.flac", {"TimeSeekRange.dlna.org": "npt=1.000-"})
        self.assertEqual(status, 200)
        m = re.fullmatch(r"npt=([\d.]+)-([\d.*]+)/([\d.*]+) bytes=(\d+)-(\d+)/(\d+)", headers["TimeSeekRange.dlna.org"])
        self.assertIsNotNone(m, headers["TimeSeekRange.dlna.org"])
        self.assertAlmostEqual(float(m.group(1)), 1.0, delta=0.15)
        start = int(m.group(4))
        self.assertEqual((int(m.group(6)), len(body)), (size, size - start), "the file's own bytes from that frame to the end")
        self.assertEqual(body[:2], b"\xff\xf8", "a FLAC frame starts there")

    def test_after_a_seek_only_the_open_ended_request_is_corrected(self):
        """A HEAD, a bounded range or the file's tail is not the request that plays from a seek: they leave the hint."""
        from server import seektime

        self.addCleanup(seektime._hints.clear)
        tid = json.loads(self.get(f"/api/albums/{self.albums()['Hi Scores']['id']}")[2])["tracks"][0]["id"]
        seektime.hint(tid, 1.0)
        for method, rng in (("GET", "bytes=100-199"), ("GET", "bytes=-100"), ("HEAD", "bytes=100-")):
            req = urllib.request.Request(f"{self.base}/media/{tid}.flac", headers={"Range": rng}, method=method)
            with urllib.request.urlopen(req) as r:
                body = r.read()
                self.assertEqual(r.status, 206, rng)
                if method == "GET":
                    self.assertEqual(len(body), int(r.headers["Content-Length"]), rng)
                    self.assertEqual(len(body), 100, rng)
        self.assertEqual(seektime.take_hint(tid), 1.0, "still there")
        seektime.hint(tid, 1.0)
        self.get(f"/media/{tid}.flac", {"Range": "bytes=100-"})
        self.assertIsNone(seektime.take_hint(tid), "the open-ended request after the seek took it")

    def test_home_screen_app_manifest_and_icons(self):
        status, headers, body = self.get("/static/manifest.webmanifest")
        self.assertEqual((status, headers["Content-Type"].split(";")[0]), (200, "application/manifest+json"))
        manifest = json.loads(body)
        self.assertEqual((manifest["display"], manifest["start_url"]), ("standalone", "/#library"))
        for icon in manifest["icons"]:
            self.assertEqual(self.get(icon["src"])[0], 200, icon["src"])
        status, headers, body = self.get("/static/icons/icon-180.png")  # the Home Screen icon on an iPad or iPhone
        self.assertEqual((status, headers["Content-Type"], body[:4]), (200, "image/png", b"\x89PNG"))

    def test_the_component_lab_is_served(self):
        for path in ("/static/lab/", "/static/lab", "/static/lab/index.html", "/static/lab/volume.html"):
            status, headers, body = self.get(path)
            self.assertEqual((status, headers["Content-Type"].split(";")[0]), (200, "text/html"), path)

    def test_not_found_and_traversal(self):
        for path in ("/api/albums/999999", "/media/999999.flac", "/static/../server/config.py", "/static/%2e%2e/server.py", "/art/../library.db"):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.get(path)
            self.assertEqual(ctx.exception.code, 404, path)

    def test_ui_served(self):
        status, _, body = self.get("/")
        self.assertEqual(status, 200)
        self.assertIn(b"wax-player", body)

    def test_rescan_is_incremental(self):
        changes = scanner.scan(config.MUSIC_DIR)
        self.assertEqual((changes["probed"], changes["art_updated"], changes["albums"]), (0, 0, 3))
        self.assertEqual([t["title"] for t in database.search_tracks("kala")], ["Kala"])  # index kept without a rebuild

    def post(self, path, body=b"{}", content_type="application/json"):
        headers = {"Content-Type": content_type} if content_type else {}
        req = urllib.request.Request(self.base + path, data=body, method="POST", headers=headers)
        try:
            with urllib.request.urlopen(req) as r:
                return r.status
        except urllib.error.HTTPError as e:
            return e.code

    def test_posts_must_be_json(self):
        # a cross-site form or text/plain POST (no CORS preflight) is refused before it does anything
        with mock.patch.object(scanner, "request_scan") as scan:
            self.assertEqual(self.post("/api/scan", b"x=1", "application/x-www-form-urlencoded"), 415)
            self.assertEqual(self.post("/api/scan", b"{}", "text/plain"), 415)
            self.assertEqual(self.post("/api/scan", b"", None), 415)
            scan.assert_not_called()
            self.assertEqual(self.post("/api/scan"), 202)
            scan.assert_called_once()

    def test_route_error_answers_500(self):
        with mock.patch.object(database, "counts", side_effect=RuntimeError("boom")):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.get("/api/status")
        self.assertEqual(ctx.exception.code, 500)
        self.assertIn("boom", json.loads(ctx.exception.read())["error"])
        self.assertEqual(self.get("/api/status")[0], 200)  # the server is still fine

    def test_head_sends_no_body(self):
        req = urllib.request.Request(self.base + "/api/albums", method="HEAD")
        with urllib.request.urlopen(req) as r:
            self.assertEqual((r.status, r.read()), (200, b""))
            self.assertGreater(int(r.headers["Content-Length"]), 0)


if __name__ == "__main__":
    unittest.main()
