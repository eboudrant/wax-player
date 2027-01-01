"""The HTTP handler itself (server/handler.py): bodies that cannot be read, answers cut short, files sent once, and every route of the
page with a good and a bad request. No ffmpeg, no device."""

import gzip
import http.client
import http.server
import io
import json
import re
import socket
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from server import browser, config, database, handler, pagefiles, player, renderers, scanner, userdata
from server.handler import MAX_BODY_BYTES, Handler


class RequestsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name)
        cls.saved = (config.DATA_DIR, config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE, renderers.SETTINGS_FILE, player.POLL_ZONES)
        config.DATA_DIR, config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE = root, root / "music", str(root / "music"), False
        renderers.SETTINGS_FILE, player.POLL_ZONES = root / "settings.json", False
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A', 2)")
        (config.MUSIC_DIR / "A").mkdir(parents=True)
        for n in (1, 2):
            (config.MUSIC_DIR / f"A/0{n}.flac").write_bytes(b"x" * 600_000)
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        database.rebuild_search_index()
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()
        with player._zones_lock:
            player._zones.clear()
        config.DATA_DIR, config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE, renderers.SETTINGS_FILE, player.POLL_ZONES = cls.saved
        cls.tmp.cleanup()

    def ask(self, method, path, body=None, **headers):
        """(status, headers, body): a dict, or bytes when it is not JSON."""
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        if isinstance(body, dict):
            body = json.dumps(body).encode()
        if method == "POST":
            headers.setdefault("Content-Type", "application/json")
        c.request(method, path, body, {k.replace("_", "-"): v for k, v in headers.items()})
        r = c.getresponse()
        data = r.read()
        c.close()
        if r.headers.get("Content-Type", "").startswith("application/json") and not r.headers.get("Content-Encoding") and data:
            data = json.loads(data)
        return r.status, r.headers, data

    # ── bodies ──

    def test_a_change_that_failed_half_way_is_taken_back(self):
        """Left open, the next change of anybody kept it: the album's tags were gone."""
        userdata.set_album_tags(1, ["jazz"])
        with mock.patch.object(userdata, "changed", side_effect=ValueError("no")):
            self.assertEqual(self.ask("POST", "/api/albums/1/tags", {"tags": ["soul"]})[0], 400)
        self.assertFalse(database.conn().in_transaction)
        database.conn().commit()  # the next change
        self.assertEqual([t["tag"] for t in userdata.all_tags()], ["jazz"])
        userdata.set_album_tags(1, [])

    def test_only_what_failed_is_taken_back(self):
        with database.lock():
            database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES ('x', 'before', 1)")
        with self.assertRaises(ValueError), database.lock():  # somebody else's work, not yet kept, is not theirs to undo
            raise ValueError
        self.assertTrue(database.conn().in_transaction)
        database.conn().rollback()

    def test_half_a_character_is_left_out(self):
        self.assertEqual(self.ask("POST", "/api/albums/1/tags", b'{"tags": ["so\\ud800ul", "\\ud800"]}')[0], 200)
        self.assertEqual([t["tag"] for t in userdata.all_tags()], ["soul"])
        self.assertEqual(browser._clean_name("Pho\ud800ne"), "Phone")
        userdata.set_album_tags(1, [])

    def test_a_body_cut_short_changes_nothing(self):
        """Taken as empty, it emptied the album's tags."""
        userdata.set_album_tags(1, ["jazz"])
        for body, status in ((b'{"tags": ["ja', 400), (b"[]", 400), (b"{}", 400), (b'{"tags": "x"}', 400), (b" " * (MAX_BODY_BYTES + 1), 413)):
            with self.subTest(body=body[:20]):
                self.assertEqual(self.ask("POST", "/api/albums/1/tags", body)[0], status)
        self.assertEqual([t["tag"] for t in userdata.all_tags()], ["jazz"])
        self.assertEqual(self.ask("POST", "/api/albums/1/tags", {"tags": []})[0], 200)
        self.assertEqual(userdata.all_tags(), [])

    def test_a_long_list_to_play(self):
        """Play all on some 11,000 liked tracks was refused."""
        body = b'{"track_ids": []}' + b" " * MAX_BODY_BYTES
        for path in ("/api/player/play", "/api/player/queue/add"):
            self.assertEqual(self.ask("POST", path, body)[0], 409, "read: it has nothing to play")
        s = socket.create_connection(self.httpd.server_address, timeout=10)
        self.addCleanup(s.close)
        s.sendall(b"POST /api/player/play HTTP/1.0\r\nContent-Type: application/json\r\nContent-Length: 1048577\r\n\r\n")
        self.assertIn(b" 413 ", s.recv(100), "answered before it is read")

    def test_a_bad_length(self):
        s = socket.create_connection(self.httpd.server_address, timeout=10)
        self.addCleanup(s.close)
        s.sendall(b"POST /api/scan HTTP/1.0\r\nContent-Type: application/json\r\nContent-Length: ten\r\n\r\n")
        self.assertIn(b" 400 ", s.recv(100))

    def raw(self, text):
        with socket.create_connection(self.httpd.server_address, timeout=10) as s:
            s.sendall(text)
            got = b""
            while part := s.recv(65536):
                got += part
        return got

    def test_what_players_ask_goes_on_as_before(self):
        for text, status in (
            (b"GET /media/1.flac HTTP/1.0\r\n\r\n", b" 200 "),
            (b"GET /media/1.flac HTTP/1.0\nRange: bytes=0-9\n\n", b" 206 "),  # an old one that ends its lines so
            (b"GET /media/1.flac HTTP/1.1\r\nHost: 192.168.1.9:8780\r\nRange: bytes=0-\r\nIcy-MetaData: 1\r\ntransferMode.dlna.org: Streaming\r\n"
             b"getcontentFeatures.dlna.org: 1\r\nTimeSeekRange.dlna.org: \r\n"
             b"User-Agent: Player/1.0 (a; b) UPnP/1.0\r\nX-Empty:\r\nConnection: close\r\n\r\n", b" 206 "),
            (b"HEAD /media/1.flac HTTP/1.1\r\nHost: x\r\nAccept: */*\r\n\r\n", b" 200 "),
        ):  # fmt: skip
            with self.subTest(text=text):
                self.assertIn(status, self.raw(text)[:20])

    def test_one_answer_to_each_change_of_files(self):
        for path, body in (("remove", b"{}"), ("remove/plan", b"{}"), ("remove/batch", b"{}"), ("trash/empty", b"{}"), ("nothing", b"{}"),
                           ("remove/batch", b'{"items": [{}]}'), ("remove/batch/plan", b'{"items": [{"album_id": 1}]}')):  # fmt: skip
            with self.subTest(path=path, body=body):
                head = f"POST /api/library/{path} HTTP/1.0\r\nContent-Type: application/json\r\nContent-Length: {len(body)}\r\n\r\n"
                said = self.raw(head.encode() + body)
                self.assertEqual(said.count(b"HTTP/1.0 "), 1, said)
                self.assertRegex(said, rb"^HTTP/1.0 4\d\d ")

    def test_a_number_that_is_too_large(self):
        for path in ("/api/albums/99999999999999999999", "/api/albums/99999999999999999999/details", "/media/999999999999999999.flac"):
            self.assertEqual(self.ask("GET", path)[0], 404, path)
        self.assertEqual(self.ask("POST", "/api/albums/99999999999999999999/tags", {"tags": ["x"]})[0], 404)

    # ── answers ──

    def test_a_share_that_goes_away_while_a_track_is_sent(self):
        """The error was written after the music, and played as such."""

        class Share(io.BytesIO):
            def read(self, n=-1):
                if self.tell():
                    raise OSError(5, "Input/output error")
                return super().read(n)

        real = Path.open
        with mock.patch.object(Path, "open", lambda p, *a, **k: Share(b"x" * 600_000) if p.suffix == ".flac" else real(p, *a, **k)):
            s = socket.create_connection(self.httpd.server_address, timeout=10)
            self.addCleanup(s.close)
            s.sendall(b"GET /media/1.flac HTTP/1.0\r\n\r\n")
            got = b""
            while part := s.recv(65536):
                got += part
        body = got.partition(b"\r\n\r\n")[2]
        self.assertTrue(body)
        self.assertEqual(body.strip(b"x"), b"", "music, and nothing else")

    def test_an_error_before_the_answer_is_still_said(self):
        with mock.patch.object(Path, "stat", side_effect=OSError(5, "Input/output error")):
            self.assertIn(self.ask("HEAD", "/media/1.flac")[0], (404, 500))
            self.assertIn(self.ask("GET", "/media/1.flac")[0], (404, 500))

    def test_the_files_of_the_page_are_sent_once(self):
        status, h, body = self.ask("GET", "/static/js/settings.js", Accept_Encoding="gzip")
        plain = (config.STATIC_DIR / "js" / "settings.js").read_bytes()
        self.assertEqual((status, h["Content-Encoding"], h["Cache-Control"]), (200, "gzip", "no-cache"))
        self.assertEqual(gzip.decompress(body), plain)
        self.assertLess(len(body), len(plain) / 2)
        status, again, body = self.ask("GET", "/static/js/settings.js", Accept_Encoding="gzip", If_None_Match=h["ETag"])
        self.assertEqual((status, body, again["ETag"]), (304, b"", h["ETag"]))
        self.assertEqual(self.ask("GET", "/static/js/settings.js", If_None_Match='W/"another"')[2], plain, "another version, and no gzip")
        self.assertIsNone(self.ask("GET", "/static/icons/icon-180.png", Accept_Encoding="gzip")[1]["Content-Encoding"], "a picture is small already")
        self.assertEqual(self.ask("HEAD", "/", Accept_Encoding="gzip")[::2], (200, b""))

    def test_the_files_of_others_are_kept_by_the_browser(self):
        font = next((config.STATIC_DIR / "vendor" / "fonts").glob("*.woff2"))
        _, h, body = self.ask("GET", f"/static/vendor/fonts/{font.name}", Accept_Encoding="gzip")
        self.assertEqual((h["Content-Type"], h["Content-Encoding"], body), ("font/woff2", None, font.read_bytes()))
        self.assertIn("immutable", h["Cache-Control"], "their names say their version")
        self.assertIn("immutable", self.ask("GET", f"/static/vendor/fonts/{font.name}", If_None_Match=h["ETag"])[1]["Cache-Control"])
        self.assertEqual(self.ask("GET", "/static/wax-design/fonts.css")[1]["Cache-Control"], "no-cache", "ours: a new one is seen at once")

    def test_the_files_of_the_page_are_kept_until_they_change(self):
        _, h, body = self.ask("GET", "/")
        self.assertEqual((h["Content-Type"], h["Cache-Control"]), ("text/html", "no-cache"), "the page is asked for at every visit")
        self.assertEqual(self.ask("GET", "/", If_None_Match=h["ETag"])[::2], (304, b""))
        ours = re.findall(r'(?:src|href)="(/static/(?!vendor/)[^"]+\.(?:js|css)[^"]*)"', body.decode())
        self.assertGreater(len(ours), 50)
        for address in ours:
            self.assertRegex(address, r"\?v=[0-9a-f]{12}$")
        _, h, body = self.ask("GET", ours[-1], Accept_Encoding="gzip")
        self.assertIn("immutable", h["Cache-Control"])
        self.assertEqual(gzip.decompress(body), (config.STATIC_DIR / ours[-1][8:].split("?")[0]).read_bytes())
        for other in ("", "?v=", "?v=000000000000"):
            self.assertEqual(self.ask("GET", ours[-1].split("?")[0] + other)[1]["Cache-Control"], "no-cache", other)

    def test_a_file_of_the_page_that_changed_has_another_address(self):
        dev = mock.patch.object(config, "VERSION", "dev")  # a release looks once
        with tempfile.TemporaryDirectory() as d, dev, mock.patch.object(config, "STATIC_DIR", Path(d)):
            (Path(d) / "index.html").write_text('<script src="/static/a.js"></script><script src="/static/gone.js"></script>')
            (Path(d) / "a.js").write_text("// one\n")
            _, h, one = self.ask("GET", "/")
            (Path(d) / "a.js").write_text("// three\n")
            status, _, three = self.ask("GET", "/", If_None_Match=h["ETag"])
            old = self.ask("GET", one.decode().split('"')[1])
        self.assertEqual(status, 200)
        self.assertNotEqual(one, three)
        self.assertIn(b'"/static/gone.js"', three)
        self.assertEqual((old[1]["Cache-Control"], old[2]), ("no-cache", b"// three\n"), "the page of before gets what there is, and does not keep it")

    def test_a_release_looks_at_its_files_once(self):
        """Also when somebody comes while the page is made."""
        with (
            tempfile.TemporaryDirectory() as d,
            mock.patch.object(config, "STATIC_DIR", Path(d)),
            mock.patch.object(config, "VERSION", "1.2.3"),
            mock.patch.object(pagefiles, "_made", {}),
            mock.patch.object(pagefiles, "_known", {}),
        ):
            (Path(d) / "index.html").write_text('<script src="/static/a.js"></script>')
            (Path(d) / "a.js").write_text("// one\n")
            begun, go_on, real, looks = threading.Event(), threading.Event(), pagefiles.version, []

            def slowly(path):
                looks.append(path)
                begun.set()
                go_on.wait(5)
                return real(path)

            with mock.patch.object(pagefiles, "version", slowly):
                pagefiles.start()
                self.assertTrue(begun.wait(5))
                threading.Timer(0.2, go_on.set).start()
                first = self.ask("GET", "/")
                with mock.patch.object(Path, "read_text", side_effect=AssertionError("read again")):
                    again = self.ask("GET", "/")
                    same = self.ask("GET", "/", If_None_Match=first[1]["ETag"])
            self.assertEqual(len(looks), 1)
            self.assertEqual(first[2].decode(), f'<script src="/static/a.js?v={pagefiles.content(b"// one" + bytes([10]))}"></script>')
            self.assertEqual((again[0], again[2], again[1]["ETag"]), (200, first[2], first[1]["ETag"]))
            self.assertEqual(same[0], 304)
            address = first[2].decode().split('"')[1]
            self.assertIn("immutable", self.ask("GET", address)[1]["Cache-Control"])
            (Path(d) / "a.js").write_text("// three\n")  # changed under it, before the start that belongs to it
            _, h, body = self.ask("GET", address)
            self.assertEqual((h["Cache-Control"], body), ("no-cache", b"// three\n"))

    def test_a_file_that_changes_while_it_is_sent_is_not_kept(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(config, "STATIC_DIR", Path(d)):
            f = Path(d).resolve() / "a.js"
            f.write_text("// one\n")
            v, real = pagefiles.version(f), Path.read_bytes

            def written_again(path):
                if path == f:
                    f.write_text("// three\n")
                return real(path)

            with mock.patch.object(Path, "read_bytes", written_again):
                _, h, body = self.ask("GET", f"/static/a.js?v={v}")
        self.assertEqual((h["Cache-Control"], body), ("no-cache", b"// three\n"))

    def test_two_pages_at_once_each_with_its_own_name(self):
        """An older page that is compressed at the same time does not go out under the newer one's name."""
        old = ('W/"old"', gzip.compress(b"<html>" + b"old " * 1000))

        class Kept(dict):
            def __setitem__(self, name, value):
                super().__setitem__(name, value)
                super().__setitem__(name, old)

        with mock.patch.object(handler, "_packed", Kept()):
            _, h, body = self.ask("GET", "/", Accept_Encoding="gzip")
        self.assertEqual(h["ETag"], f'W/"{pagefiles.content(gzip.decompress(body))}"')

    def test_a_file_that_changed_is_sent_again(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(config, "STATIC_DIR", Path(d)):
            f = Path(d) / "a.js"
            f.write_text("// one\n" * 500)
            first = self.ask("GET", "/static/a.js", Accept_Encoding="gzip")
            f.write_text("// three\n" * 500)
            status, _, body = self.ask("GET", "/static/a.js", Accept_Encoding="gzip", If_None_Match=first[1]["ETag"])
        self.assertEqual((status, gzip.decompress(body)), (200, b"// three\n" * 500))

    def test_a_long_answer_is_compressed_when_asked(self):
        many = [{"id": n, "title": "Album"} for n in range(200)]
        with mock.patch.object(database, "list_albums", lambda: many):
            _, h, body = self.ask("GET", "/api/albums", Accept_Encoding="gzip")
            self.assertEqual(h["Content-Encoding"], "gzip")
            self.assertEqual(json.loads(gzip.decompress(body)), [{**a, "arriving": False} for a in many])
            self.assertEqual(len(self.ask("GET", "/api/albums")[2]), 200)
        self.assertIsNone(self.ask("GET", "/api/status", Accept_Encoding="gzip")[1]["Content-Encoding"], "a short one is not")

    # ── every route: a good request, a bad one ──

    def test_what_the_page_reads(self):
        for path in (
            "/", "/api/status", "/api/albums/1", "/api/albums/1/details", "/api/albums/1/covers?source=files", "/api/albums/1/covers?source=apple",
            "/api/renderers", "/api/player", "/api/player/queue", "/api/setup", "/api/history", "/api/history?before=3&limit=x", "/api/history/usage",
            "/api/libraries", "/api/fs", "/api/tags", "/api/labels", "/api/liked/tracks", "/api/library/duplicates", "/api/library/trash",
            "/api/library/moved", "/api/sets/suggestions",
            "/api/discogs", "/api/update", "/api/update/notes", "/api/backup", "/api/stats", "/api/stats?days=7", "/api/stats/library",
            "/api/stats/listening?days=30&tz=-120", "/api/search?q=song", "/api/tracks?sort=title&offset=1", "/calibration/clicks.wav",
        ):  # fmt: skip
            with self.subTest(path=path):
                self.assertEqual(self.ask("GET", path)[0], 200)

    def test_what_is_not_there(self):
        for path, status in {
            "/nothing": 404, "/api/albums/99": 404, "/api/albums/99/details": 404, "/api/albums/99/covers": 404,
            "/api/tracks/99/waveform": 404, "/api/tracks/99/meters": 404, "/api/fs?path=/no/such/folder": 400, "/api/covers/image?u=http://10.0.0.1/a.jpg": 404,
            "/api/sets/draft?albums=98,99": 404, "/api/backup/download/nothing.zip": 404, "/api/player/art": 404, "/media/99.flac": 404,
        }.items():  # fmt: skip
            with self.subTest(path=path):
                self.assertEqual(self.ask("GET", path)[0], status)
        self.assertEqual(self.ask("GET", "/api/calibration?token=x")[0], 404)

    def test_what_the_page_changes(self):
        with mock.patch.object(scanner, "request_scan"), mock.patch.object(renderers, "request_search"):
            for path, body in {
                "/api/like": {"kind": "track", "id": 1, "liked": True}, "/api/history/limit": {"mb": 10}, "/api/settings/scan_check": {"minutes": 5},
                "/api/settings/theme": {"theme": "black-hifi"}, "/api/settings/queue_mode": {"mode": "device"}, "/api/setup/finish": {"metadata_online": False},
                "/api/renderers/max_volume": {"udn": "uuid:x", "max_volume": 40}, "/api/renderers/levelling": {"udn": "uuid:x", "on": False},
                "/api/renderers/meters": {"udn": "uuid:x", "delay_ms": 10}, "/api/browser/bye": {"client": "nobody-here"},
                "/api/player/incognito": {"on": False}, "/api/player/repeat": {"mode": "all"}, "/api/player/shuffle": {"on": True},
                "/api/player/queue/add": {"track_ids": [1, 2]}, "/api/player/queue/move": {"pos": 0, "to": 1}, "/api/player/queue/remove": {"pos": 0},
                "/api/player/queue/clear": {}, "/api/settings/small_stream": {"on": False},
            }.items():  # fmt: skip
                with self.subTest(path=path):
                    status, _, answer = self.ask("POST", path, body)
                    self.assertEqual(status, 200, answer)
            self.assertEqual(self.ask("POST", "/api/renderers/search")[0], 202)

    def test_what_is_refused(self):
        for path, body, status in (
            ("/api/nothing", {}, 404), ("/api/like", {"kind": "track", "id": 99, "liked": True}, 404), ("/api/like", {"kind": "song", "id": 1}, 400),
            ("/api/albums/99/tags", {"tags": []}, 404), ("/api/albums/99/details", {}, 404), ("/api/albums/99/cover", {"digest": "x"}, 404),
            ("/api/albums/1/cover", {}, 400), ("/api/albums/99/info/refresh", {}, 404), ("/api/history/limit", {"mb": 3}, 400),
            ("/api/settings/scan_check", {"minutes": 7}, 400), ("/api/settings/small_stream", {"on": "yes"}, 400),
            ("/api/settings/theme", {"theme": "no"}, 400), ("/api/settings/queue_mode", {"mode": "no"}, 400),
            ("/api/libraries/add", {"path": "/no/such/folder"}, 400), ("/api/libraries/remove", {"name": "no"}, 400),
            ("/api/renderers/select", {"udn": "uuid:no"}, 409), ("/api/renderers/max_volume", {"udn": "uuid:x", "max_volume": 0}, 400),
            ("/api/renderers/max_volume", {}, 400), ("/api/renderers/meters", {"udn": "browser:someone-else", "delay_ms": 1}, 403),
            ("/api/renderers/levelling", {"udn": "browser:someone-else", "on": True}, 403), ("/api/browser/sync", {"client": "x"}, 400),
            ("/api/history/99/play", {}, 409), ("/api/player/nothing", {}, 400), ("/api/player/play", {"track_ids": []}, 409),
            ("/api/player/play", {"album_id": "x"}, 400), ("/api/player/seek", {"position": 3}, 409), ("/api/player/queue/jump", {"pos": 99}, 409),
            ("/api/calibration/start", {}, 409), ("/api/calibration/tap", {"token": "x", "at": 1}, 400), ("/api/update/nothing", {}, 404),
            ("/api/backup/nothing", {}, 404), ("/api/discogs/nothing", {}, 404), ("/api/library/remove", {"album_id": "x"}, 400),
        ):  # fmt: skip
            with self.subTest(path=path, body=body):
                got, _, answer = self.ask("POST", path, body)
                self.assertEqual(got, status, answer)
                self.assertTrue(answer["error"])


if __name__ == "__main__":
    unittest.main()
