"""Several music folders: virtual paths, scanning, serving, adding/removing, unavailable folders, folder browser."""

import http.server
import json
import shutil
import subprocess
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from server import config, database, libraries, renderers, scanner, userdata
from server.handler import Handler

FFMPEG = shutil.which("ffmpeg")


def tone(path: Path, title: str, album: str, artist: str = "Test Artist"):
    path.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=duration=2", "-metadata", f"title={title}",
                    "-metadata", f"album={album}", "-metadata", f"artist={artist}", str(path)], check=True)  # fmt: skip


@unittest.skipIf(FFMPEG is None, "ffmpeg needed to make test files")
class LibrariesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.main, cls.extra = root / "music", root / "Other Drive"
        tone(cls.main / "Main Artist - First" / "01.flac", "Main song", "First", "Main Artist")
        tone(cls.extra / "Extra Artist - Second" / "01.flac", "Extra song", "Second", "Extra Artist")
        cls.saved = (config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.ART_DIR, renderers.SETTINGS_FILE)
        config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.ART_DIR = cls.main, "/volume1/music", root / "art"
        config.ART_DIR.mkdir()
        renderers.SETTINGS_FILE = root / "settings.json"
        database.connect(root / "library.db", root / "user.db")
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.ART_DIR, renderers.SETTINGS_FILE = cls.saved
        cls.tmp.cleanup()

    def api(self, path, body=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, headers={"Content-Type": "application/json"} if data else {})
        with urllib.request.urlopen(req) as r:
            return json.loads(r.read())

    def paths(self):
        return sorted(r["path"] for r in database.query("SELECT path FROM tracks"))

    def test_1_default_is_music_dir(self):
        self.assertEqual([(r.name, r.path) for r in libraries.roots()], [("", self.main)])
        scanner.scan()
        self.assertEqual(self.paths(), ["Main Artist - First/01.flac"])  # primary folder: plain relative paths, as before

    def test_1b_a_folder_whose_name_starts_with_an_at_sign(self):
        """It was taken for the mark of another music folder, and left out without a word."""
        for name in ("@home/Home Artist - Third", "@other-drive"):  # the second one is the name the next folder gets
            tone(self.main / name / "01.flac", "Home song", name, "Home Artist")
        try:
            scanner.scan()
            mine = ["@/@home/Home Artist - Third/01.flac", "@/@other-drive/01.flac"]
            self.assertEqual(self.paths(), [*mine, "Main Artist - First/01.flac"])
            self.assertEqual(libraries.resolve(mine[0]), (self.main / "@home/Home Artist - Third/01.flac").resolve())
            self.assertEqual(libraries.display("@/@home/Home Artist - Third"), "/volume1/music/@home/Home Artist - Third")
            self.assertEqual(libraries.virtual_of(self.main / "@home/Home Artist - Third/01.flac", libraries.roots()), mine[0])
            self.assertEqual([f["tracks"] for f in self.api("/api/libraries")["folders"]], [3])
            self.assertEqual(scanner.scan()["probed"], 0, "known from now on")
            self.assertEqual(set(scanner._list_folders(libraries.roots(), [], {"@/@home/Home Artist - Third"}, set())), {mine[0]})
            both = [libraries.Root("", self.main, "m"), libraries.Root("other-drive", self.extra, "x")]
            self.assertEqual(libraries.real(mine[1], both), self.main / "@other-drive/01.flac")
        finally:
            shutil.rmtree(self.main / "@home")
            shutil.rmtree(self.main / "@other-drive")
            scanner.scan()
        self.assertEqual(self.paths(), ["Main Artist - First/01.flac"])

    def test_2_add_a_second_folder(self):
        folders = self.api("/api/libraries/add", {"path": str(self.extra)})["folders"]
        self.assertEqual([(f["name"], f["primary"]) for f in folders], [("", True), ("other-drive", False)])
        scanner.scan()
        self.assertEqual(self.paths(), ["@other-drive/Extra Artist - Second/01.flac", "Main Artist - First/01.flac"])
        self.assertEqual([f["tracks"] for f in self.api("/api/libraries")["folders"]], [1, 1])

        second = next(a for a in self.api("/api/albums") if a["title"] == "Second")
        detail = self.api(f"/api/albums/{second['id']}")
        self.assertEqual(detail["path"], f"{self.extra.resolve()}/Extra Artist - Second")  # stored resolved (macOS: /var is /private/var)
        first = next(a for a in self.api("/api/albums") if a["title"] == "First")
        self.assertEqual(self.api(f"/api/albums/{first['id']}")["path"], "/volume1/music/Main Artist - First")
        with urllib.request.urlopen(f"{self.base}/media/{detail['tracks'][0]['id']}.flac") as r:
            self.assertEqual((r.status, r.headers["Content-Type"]), (200, "audio/flac"))  # served from the second folder

    def test_3_refused_folders(self):
        for path in (str(self.extra), str(self.extra / "Extra Artist - Second"), str(self.main.parent), "/no/such/folder", ""):
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                self.api("/api/libraries/add", {"path": path})
            self.assertEqual(ctx.exception.code, 400, path)

    def test_4_unavailable_folder_keeps_its_tracks(self):
        moved = self.extra.with_name("Other Drive (unplugged)")
        self.extra.rename(moved)
        try:
            scanner.scan()
            self.assertIn("@other-drive/Extra Artist - Second/01.flac", self.paths())
            self.assertIn("not available", scanner.state()["error"])
            self.assertFalse(self.api("/api/libraries")["folders"][1]["available"])
        finally:
            moved.rename(self.extra)

    def test_5_remove_keeps_user_data(self):
        second = next(a for a in self.api("/api/albums") if a["title"] == "Second")
        userdata.set_like("album", second["id"], True)
        self.api("/api/libraries/remove", {"name": "other-drive"})
        scanner.scan()
        self.assertEqual(self.paths(), ["Main Artist - First/01.flac"])
        with self.assertRaises(urllib.error.HTTPError):
            self.api("/api/libraries/remove", {"name": ""})  # the last folder cannot go
        self.api("/api/libraries/add", {"path": str(self.extra)})
        scanner.scan()
        self.assertTrue(next(a for a in self.api("/api/albums") if a["title"] == "Second")["liked"])  # the like came back

    def test_6_browse(self):
        r = self.api(f"/api/fs?path={urllib.request.quote(str(self.main.parent))}")
        self.assertIn("music", r["folders"])
        self.assertIn("Other Drive", r["folders"])
        self.assertNotIn("art", [f for f in r["folders"] if f.startswith(".")])
        with self.assertRaises(urllib.error.HTTPError):
            self.api("/api/fs?path=/no/such/folder")


if __name__ == "__main__":
    unittest.main()
