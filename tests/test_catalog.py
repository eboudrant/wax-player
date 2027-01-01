"""Every track at once, for a client to keep (GET /api/catalog): what it says, and that it is not sent twice."""

import gzip
import http.client
import http.server
import json
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path
from unittest import mock

from server import backup, config, database, scanner
from server.handler import Handler


class CatalogTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        saved = config.DATA_DIR
        self.addCleanup(setattr, config, "DATA_DIR", saved)
        config.DATA_DIR = root
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 2)")
        for n, disc, name in ((1, 2, "Low Tide"), (2, 1, "")):
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_id, track_no, album_disc, disc_name, duration, codec)"
                " VALUES (?, ?, 'A', 5, 0, ?, 'Artist', 'Album', 1, 1, ?, ?, 60.5, 'flac')",
                (n, f"A/{n}.flac", f"Song {n}", disc, name),
            )
        c.commit()
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        self.address = httpd.server_address

    def ask(self, method="GET", path="/api/catalog", body=None, **headers):
        c = http.client.HTTPConnection(*self.address, timeout=10)
        self.addCleanup(c.close)
        c.request(method, path, json.dumps(body) if body else None, {"Content-Type": "application/json", **headers})
        r = c.getresponse()
        return r, r.read()

    def test_the_tracks_in_the_order_of_the_album(self):
        _, body = self.ask()
        tracks = json.loads(body)["albums"][0]["tracks"]
        self.assertEqual([t["title"] for t in tracks], ["Song 2", "Song 1"])
        self.assertEqual(
            tracks[0],
            {"id": 2, "title": "Song 2", "artist": "Artist", "track_no": 1, "disc_no": 1, "duration": 60.5, "codec": "flac", "added": 5}
            | {"path": "A/2.flac", "size": 0, "version": "0-1388"},
        )
        self.assertEqual(json.loads(body)["albums"][0]["key"], "A\x1fa")
        self.assertEqual(tracks[1]["disc_title"], "Low Tide")

    def test_it_is_not_sent_to_who_has_it(self):
        tag = self.ask()[0].headers["ETag"]
        r, body = self.ask(**{"If-None-Match": tag})
        self.assertEqual((r.status, body, r.headers["ETag"]), (304, b"", tag))
        self.assertEqual(self.ask("POST", "/api/like", {"kind": "track", "id": 1, "liked": True})[0].status, 200)
        self.assertEqual(self.ask(**{"If-None-Match": tag})[0].status, 304, "a like changes nothing in it")
        database.conn().execute("UPDATE tracks SET edit_artist = 'Another' WHERE id = 1")
        scanner.albums_changed()  # as each change of the library says
        r, body = self.ask(**{"If-None-Match": tag, "Accept-Encoding": "gzip"})
        self.assertEqual(r.status, 200)
        if r.headers.get("Content-Encoding") == "gzip":
            body = gzip.decompress(body)
        self.assertIn(b"Another", body)

    def asked_of_the_tracks(self, tag) -> tuple[int, int]:
        """(the status, how many times the tracks were read for it)"""
        said = []
        database.conn().set_trace_callback(said.append)
        try:
            r, _ = self.ask(**{"If-None-Match": tag})
        finally:
            database.conn().set_trace_callback(None)
        return r.status, sum("FROM tracks" in s for s in said)

    def test_nothing_is_read_for_who_has_it(self):
        tag = self.ask()[0].headers["ETag"]
        self.assertEqual(self.asked_of_the_tracks(tag), (304, 0))
        self.assertEqual(self.asked_of_the_tracks('W/"of-before"'), (200, 1))
        scanner.albums_changed()
        self.assertEqual(self.asked_of_the_tracks(tag), (304, 1), "looked at anew, and nothing in it has changed")
        self.assertEqual(self.asked_of_the_tracks(tag), (304, 0))
        with mock.patch.object(config, "FFMPEG", "no-such-program"):  # no smaller copies then
            self.assertEqual(self.asked_of_the_tracks(tag)[1], 1)

    def test_its_name_is_known_before_it_is_out(self):
        known = []
        real = Handler.send_response
        with mock.patch.object(Handler, "send_response", lambda h, *a: (known.append(Handler._catalog[1]), real(h, *a))[1]):
            tag = self.ask()[0].headers["ETag"]
        self.assertEqual(known, [tag])

    def test_a_change_while_it_is_made_counts(self):
        real = database.catalog

        def meanwhile():
            said = real()
            database.conn().execute("UPDATE tracks SET title = 'Changed' WHERE id = 1")
            scanner.albums_changed()
            return said

        with mock.patch.object(database, "catalog", meanwhile):
            tag = self.ask()[0].headers["ETag"]
        r, body = self.ask(**{"If-None-Match": tag})
        self.assertEqual(r.status, 200)
        self.assertIn(b"Changed", body)


class LibraryNameTest(unittest.TestCase):
    """The name of library.db, by which a client knows whether the numbers it keeps are still good."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def open(self) -> str:
        database.connect(self.root / "library.db", self.root / "user.db")
        return database.library_id()

    def test_the_servers_own_name_lasts_longer(self):
        self.open()
        first = database.server_id()
        self.assertRegex(first, r"^[0-9a-f]{32}$")
        database.conn().close()
        for f in self.root.glob("library.db*"):
            f.unlink()
        self.open()
        self.assertEqual(database.server_id(), first)

    def test_it_lasts_as_long_as_the_library(self):
        first = self.open()
        self.assertEqual(self.open(), first)
        database.conn().close()
        for f in self.root.glob("library.db*"):
            f.unlink()
        self.assertNotEqual(self.open(), first)

    def test_one_from_a_backup_is_another(self):
        first = self.open()
        z = self.root / "b.zip"
        backup._write_zip(z, self.root / "library.db", self.root / "user.db")
        database.conn().close()
        for f in self.root.glob("library.db*"):
            f.unlink()
        with zipfile.ZipFile(z) as made:
            made.extract("library.db", self.root)
        self.assertNotIn(self.open(), ("", first))


if __name__ == "__main__":
    unittest.main()
