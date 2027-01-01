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
from unittest import mock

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


class FoldersTest(unittest.TestCase):
    """The folders' rules without music: nothing to scan, no ffmpeg."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.music = self.root / "music"
        self.music.mkdir()
        for p in (
            mock.patch.object(config, "MUSIC_DIR", self.music),
            mock.patch.object(config, "MUSIC_DIR_DISPLAY", "/volume1/music"),
            mock.patch.object(renderers, "SETTINGS_FILE", self.root / "settings.json"),
        ):
            p.start()
            self.addCleanup(p.stop)
        database.connect(self.root / "library.db", self.root / "user.db")
        self.addCleanup(self.close)

    def close(self):
        database.conn().close()
        database._conn = None

    def folder(self, *parts):
        d = self.root.joinpath(*parts)
        d.mkdir(parents=True, exist_ok=True)
        return d

    def track(self, path):
        with database.lock():
            database.conn().execute("INSERT INTO tracks (path, folder, mtime, size, title) VALUES (?, '', 0, 1, 'T')", (path,))
            database.conn().commit()

    def test_a_name_that_is_not_text_is_not_readable(self):
        self.assertTrue(libraries.readable("Caf\u00e9"))
        self.assertFalse(libraries.readable("Caf\udce9"))

    def test_one_folder_is_shown_as_it_is_unless_it_is_the_servers(self):
        self.assertEqual(libraries.single(self.music)[0].display, "/volume1/music")
        self.assertEqual(libraries.single(self.root)[0].display, str(self.root))

    def test_a_path_of_no_known_folder_leads_nowhere(self):
        self.assertIsNone(libraries.split("@gone/a.flac"))
        self.assertIsNone(libraries.real("@gone/a.flac"))
        self.assertIsNone(libraries.resolve("@gone/a.flac"))
        self.assertEqual(libraries.display("@gone/A"), "@gone/A")
        self.assertIsNone(libraries.split("a.flac", [libraries.Root("x", self.music, "x")]))

    def test_a_file_is_given_only_from_inside_its_folder(self):
        (self.music / "a.flac").write_bytes(b"1")
        (self.root / "secret").write_bytes(b"1")
        self.assertEqual(libraries.resolve("a.flac"), self.music / "a.flac")
        self.assertIsNone(libraries.resolve("../secret"))
        self.assertIsNone(libraries.resolve("a\0b"))
        self.assertIsNone(libraries.resolve("."))
        self.assertEqual(libraries.real("."), self.music)

    def test_a_path_outside_every_folder_has_no_virtual_one(self):
        libs = libraries.roots()
        self.assertIsNone(libraries.virtual_of(self.root / "secret", libs))
        self.assertEqual(libraries.virtual_of(self.music, libs), "")
        self.assertEqual(libraries.display(""), "/volume1/music")

    def test_two_folders_of_one_name_get_two_names(self):
        libraries._save([libraries.Root("", self.music, "m")])
        names = [libraries.add(str(self.folder(d, "Vinyl"))).name for d in ("a", "b", "c")]
        self.assertEqual(names, ["vinyl", "vinyl-2", "vinyl-3"])
        self.assertEqual(libraries.add(str(self.folder("d", "\u266b"))).name, "music")

    def test_what_cannot_be_added(self):
        libraries.add(str(self.folder("other")))
        for bad in ("", "   ", str(self.root / "nope")):
            with self.assertRaisesRegex(libraries.FolderError, "not a folder"):
                libraries.add(bad)
        with self.assertRaisesRegex(libraries.FolderError, "already"):
            libraries.add(str(self.root / "other"))
        for inside in (self.folder("other", "sub"), self.root):
            with self.assertRaisesRegex(libraries.FolderError, "overlaps"):
                libraries.add(str(inside))
        with self.assertRaisesRegex(libraries.FolderError, "unknown folder"):
            libraries.remove("nope")

    def test_the_first_folder_takes_the_place_of_a_default_that_is_not_there(self):
        self.music.rmdir()
        root = libraries.add(str(self.folder("mine")))
        self.assertEqual((root.name, [r.path for r in libraries.roots()]), ("", [self.root / "mine"]))

    def test_a_missing_default_with_tracks_stays_the_main_folder(self):
        self.track("a.flac")
        self.music.rmdir()
        self.assertEqual(libraries.add(str(self.folder("mine"))).name, "mine")
        self.assertEqual([r.path for r in libraries.roots()], [self.music, self.root / "mine"])

    def test_the_tracks_of_a_folder_are_counted_by_its_exact_name(self):
        libraries._save([libraries.Root("", self.music, "m"), libraries.Root("a_b", self.folder("x"), "x")])
        self.track("@a_b/1.flac")
        self.track("@axb/2.flac")
        self.track("3.flac")
        self.assertEqual([(f["name"], f["tracks"]) for f in libraries.status()], [("", 1), ("a_b", 1)])

    def test_browsing_a_folder_that_cannot_be_listed_is_said(self):
        for name in (".hidden", "@eaDir", "B", "a"):
            self.folder("music", name)
        got = libraries.browse(str(self.music))
        self.assertEqual((got["folders"], got["parent"]), (["a", "B"], str(self.root)))
        with mock.patch.object(Path, "iterdir", side_effect=PermissionError("not allowed")), self.assertRaisesRegex(libraries.FolderError, "not allowed"):
            libraries.browse(str(self.music))


if __name__ == "__main__":
    unittest.main()
