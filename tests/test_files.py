"""A music file with its version, for a client that plays or keeps it (GET /api/files/<id>), and the network players' own route,
/media/, which stays as it was to the letter."""

import http.client
import http.server
import json
import os
import tempfile
import threading
import unittest
import urllib.parse
from pathlib import Path
from unittest import mock

from server import database, files, handler, libraries, seektime, waveform
from server.handler import Handler

SOUND = bytes(range(256)) * 4  # 1024 bytes


class Quiet(Handler):
    def log_message(self, *args):
        pass


class VersionTest(unittest.TestCase):
    def test_of_the_size_and_the_date(self):
        self.assertEqual(files.version(1024, 5.0), "400-1388")
        self.assertNotEqual(files.version(1024, 5.0), files.version(1024, 5.001))
        self.assertNotEqual(files.version(1024, 5.0), files.version(1025, 5.0))

    def test_part(self):
        for header, part in (
            ("", None),
            ("bytes=0-", (0, 99)),
            ("bytes=10-19", (10, 19)),
            ("bytes=10-500", (10, 99)),
            ("bytes=-10", (90, 99)),
            ("bytes=-500", (0, 99)),
            ("bytes=20-10", None),
            ("bytes=0-1,5-6", None),
            ("lines=1-2", None),
        ):
            self.assertEqual(files.part(header, 100), part, header)
        for header in ("bytes=100-", "bytes=-0"):
            with self.assertRaises(ValueError, msg=header):
                files.part(header, 100)


class Served(unittest.TestCase):
    """One track, and a server that has it."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.file = root / "1.flac"
        self.write(SOUND, 1_700_000_000.25)
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 1)")
        st = self.file.stat()
        c.execute(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, album_id, duration) VALUES (1, 'A/1.flac', 'A', ?, ?, 'Song', 1, 60.5)",
            (st.st_mtime, st.st_size),
        )
        c.commit()
        there = mock.patch.object(libraries, "resolve", lambda path: self.file if self.file.exists() else None)
        there.start()
        self.addCleanup(there.stop)
        outline = mock.patch.object(waveform, "soon")  # it would work on after the test, in data/
        self.outline = outline.start()
        self.addCleanup(outline.stop)
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Quiet)
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        self.address = httpd.server_address

    def write(self, sound: bytes, date: float):
        self.file.write_bytes(sound)
        os.utime(self.file, (date, date))

    def ask(self, path="/api/files/1.flac", method="GET", **headers):
        c = http.client.HTTPConnection(*self.address, timeout=10)
        self.addCleanup(c.close)
        c.request(method, path, headers={k.replace("_", "-"): v for k, v in headers.items()})
        r = c.getresponse()
        return r, r.read()


class FilesTest(Served):
    def test_the_version_is_the_one_of_the_list(self):
        r, body = self.ask()
        self.assertEqual((r.status, body), (200, SOUND))
        track = json.loads(self.ask("/api/catalog")[1])["albums"][0]["tracks"][0]
        self.assertEqual(r.headers["ETag"], f'"{track["version"]}"')
        self.assertEqual((track["size"], track["path"]), (1024, "A/1.flac"))

    def test_the_rest_of_the_same_file(self):
        tag = self.ask()[0].headers["ETag"]
        for more in ({}, {"If_Match": tag}, {"If_Range": tag}, {"If_Match": tag, "If_Range": tag}, {"If_Match": "*"}):
            r, body = self.ask(Range="bytes=1000-", **more)
            self.assertEqual((r.status, body, r.headers["Content-Range"]), (206, SOUND[1000:], "bytes 1000-1023/1024"), more)
            self.assertEqual(r.headers["ETag"], tag)
        self.assertEqual(self.ask(Range="bytes=5000-")[0].status, 416)

    def test_a_file_that_is_another_one_by_now(self):
        tag = self.ask()[0].headers["ETag"]
        self.write(SOUND[::-1], 1_700_000_001)  # as long as the one before
        r, body = self.ask(Range="bytes=1000-", If_Match=tag)
        self.assertEqual((r.status, body), (412, b""))
        self.assertNotEqual(r.headers["ETag"], tag)
        r, body = self.ask(Range="bytes=1000-", If_Range=tag)
        self.assertEqual((r.status, body), (200, SOUND[::-1]), "the whole new file")
        self.assertEqual(self.ask(If_Match=f"W/{tag}")[0].status, 412)

    def test_who_has_it_is_not_sent_it_again(self):
        r, _ = self.ask()
        tag = r.headers["ETag"]
        self.assertEqual(r.headers["Cache-Control"], "private, no-cache")
        for has in (tag, f"W/{tag}", f'"other", {tag}', "*"):
            for more in ({}, {"Range": "bytes=10-"}):
                r, body = self.ask(If_None_Match=has, **more)
                self.assertEqual((r.status, body, r.headers["ETag"]), (304, b"", tag), has)
        self.assertEqual(self.ask(If_None_Match='"other"')[0].status, 200)
        self.assertEqual(self.ask(If_None_Match=tag, If_Match='"other"')[0].status, 412)

    def test_the_outline_is_made_for_whoever_fetches_it(self):
        self.ask(method="HEAD")
        self.ask(If_Match='"old"')
        self.ask(If_None_Match=self.ask(method="HEAD")[0].headers["ETag"])
        self.ask("/media/1.flac")
        self.outline.assert_not_called()
        self.ask()
        self.outline.assert_called_once_with(self.file, 60.5, False)
        self.ask(X_Forwarded_For="8.8.8.8")
        self.outline.assert_called_with(self.file, 60.5, True)

    def test_a_number_that_no_track_has(self):
        for way in ("/api/files/", "/media/"):
            for number in ("9" * 18, "9" * 19, "9" * 5000, "\u0661"):
                path = way + urllib.parse.quote(number)
                self.assertEqual(self.ask(path + ".flac")[0].status, 404, path[:40])

    def test_a_file_that_goes_just_then(self):
        with mock.patch.object(libraries, "resolve", lambda path: self.file.with_name("gone.flac")):
            self.assertEqual(self.ask()[0].status, 404)

    def test_head_and_nothing_there(self):
        r, body = self.ask(method="HEAD")
        self.assertEqual((r.status, body, r.headers["Content-Length"]), (200, b"", "1024"))
        self.assertEqual(self.ask("/api/files/99.flac")[0].status, 404)
        self.assertEqual(self.ask("/api/files/x")[0].status, 404)
        self.file.unlink()
        self.assertEqual(self.ask()[0].status, 404)

    def test_written_over_while_it_is_sent(self):
        self.write(SOUND * 64, 1_700_000_000)
        real, seen = files.version, []

        def version(size, mtime):
            seen.append(1)
            return real(size, mtime + (len(seen) > 3))  # another date after two pieces

        with mock.patch.object(handler, "CHUNK", 8192), mock.patch.object(files, "version", version):
            c = http.client.HTTPConnection(*self.address, timeout=10)
            self.addCleanup(c.close)
            c.request("GET", "/api/files/1.flac")
            with self.assertRaises(http.client.IncompleteRead) as cut:
                c.getresponse().read()
        self.assertEqual(len(cut.exception.partial), 16384)

    def test_a_seek_of_a_network_player_does_not_move_it(self):
        with mock.patch.object(seektime, "time_of_byte", return_value=1.0), mock.patch.object(seektime, "byte_at", return_value=(200, 30.0)):
            seektime.hint(1, 30.0)
            self.addCleanup(seektime.drop_hint, 1)
            r, body = self.ask(Range="bytes=100-")
            self.assertEqual(r.headers["Content-Range"], "bytes 100-1023/1024")
            r, body = self.ask("/media/1.flac", Range="bytes=100-")
            self.assertEqual((r.headers["Content-Range"], body), ("bytes 200-1023/1024", SOUND[200:]), "a player still gets its place")

    def test_the_network_players_get_what_they_always_did(self):
        dlna = [("contentFeatures.dlna.org", handler.didl.dlna_features()), ("transferMode.dlna.org", "Streaming")]

        def expected(length, part=None):
            head = [("X-Content-Type-Options", "nosniff"), ("Content-Type", "audio/flac"), ("Content-Length", str(length)), ("Accept-Ranges", "bytes")]
            return head + ([("Content-Range", part)] if part else []) + dlna

        for headers, status, length, part in (
            ({}, 200, 1024, None),
            ({"Range": "bytes=0-"}, 206, 1024, "bytes 0-1023/1024"),
            ({"Range": "bytes=1000-"}, 206, 24, "bytes 1000-1023/1024"),
            ({"Range": "bytes=0-99"}, 206, 100, "bytes 0-99/1024"),
            ({"Range": "bytes=-4"}, 206, 4, "bytes 1020-1023/1024"),
            ({"Range": "bytes=0-99", "If_Match": '"another"', "If_Range": '"another"'}, 206, 100, "bytes 0-99/1024"),
        ):
            for method in ("GET", "HEAD"):
                r, body = self.ask("/media/1.flac?e=7", method, **headers)
                got = [(k, v) for k, v in r.getheaders() if k not in ("Server", "Date", "Connection")]
                self.assertEqual((r.status, got), (status, expected(length, part)), (method, headers))
                self.assertEqual(len(body), length if method == "GET" else 0)
        self.assertEqual(self.ask("/media/1.flac", Range="bytes=5000-")[0].status, 416)


class LoudnessTest(unittest.TestCase):
    def test_the_list_says_how_loud_an_album_is(self):
        with tempfile.TemporaryDirectory() as d:
            database.connect(Path(d) / "library.db", Path(d) / "user.db")
            c = database.conn()
            for i, key in ((1, "a"), (2, "b"), (3, "set\x1f1")):
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'X', ?)", (i, key, key, key))
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, album_id, album_disc, home_key) VALUES (1, 'd/1', 'd', 1, 1, 3, 2, 'd')")
            c.execute(
                "INSERT INTO set_discs (disc_key, album_key, album_id, position, name, title, artist, year, genre, folder, track_count, duration,"
                " format, added_at) VALUES ('d', 'set\x1f1', 9, 2, '', '', '', 0, '', 'd', 1, 1, '', 1)"
            )
            for key, lufs in (("a", -9.876), ("b", None), ("d", -20.0)):
                c.execute("INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, ?, 'r128', 1, 1)", (key, lufs))
            c.commit()
            albums = {a["id"]: a for a in database.list_albums()}
        self.assertEqual(albums[1]["loudness"], -9.88)
        self.assertNotIn("loudness", albums[2])
        self.assertEqual(albums[3]["disc_loudness"], [[2, -20.0]])


if __name__ == "__main__":
    unittest.main()
