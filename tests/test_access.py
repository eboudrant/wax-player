"""Who a request comes from (server/access.py), and what the handler does with it: names, tunnels, pictures, slow senders."""

import contextlib
import http.client
import http.server
import io
import json
import socket
import tempfile
import threading
import time
import unittest
from email.errors import MissingHeaderBodySeparatorDefect
from email.message import Message
from pathlib import Path
from unittest import mock

from server import access, backup, browser, config, covers, database, events, fetching, gdrive, handler, libraries, meters, player, renderers, smaller, waveform
from server.handler import Handler
from server.upnp import device

SVG = b'<svg xmlns="http://www.w3.org/2000/svg"><script>1</script></svg>'
PNG = b"\x89PNG\r\n\x1a\n" + b"\0" * 20


def headers(**values):
    m = Message()
    for k, v in values.items():
        m[k.replace("_", "-")] = v
    return m


class NamesTest(unittest.TestCase):
    def test_known_names(self):
        for host in ("192.168.1.20:8780", "[fe80::1]:8780", "[::1]", "localhost:8780", "nas:8780", "NAS.local:8780", "nas.tail1234.ts.net", "nas.home.arpa."):
            with self.subTest(host=host):
                self.assertTrue(access.known_host(headers(Host=host)))
        self.assertTrue(access.known_host(headers()), "a player that sends no Host")

    def test_other_names(self):
        for host in ("evil.example:8780", "192.168.1.20.evil.example", "local", "evil.example."):
            with self.subTest(host=host):
                self.assertEqual(access.known_host(headers(Host=host)), "." not in host)
        faked = headers(Host="evil.example", Cf_Ray="1", X_Forwarded_Proto="https", Origin="https://evil.example")
        self.assertFalse(access.known_host(faked), "headers a page can set itself")

    def test_names_of_the_owners(self):
        self.assertTrue(access.known_host(headers(Host="music.example.com", Sec_Fetch_Site="same-origin")), "https, through the owner's proxy")
        with (
            mock.patch.object(config, "ALLOWED_HOSTS", "music.example.com, Other.example.com:8780"),
            mock.patch.object(config, "PUBLIC_HOST", "nas.example.com"),
        ):
            for host in ("music.example.com:8780", "other.example.com", "nas.example.com"):
                self.assertTrue(access.known_host(headers(Host=host)), host)
            self.assertFalse(access.known_host(headers(Host="example.com")))

    def test_from_outside(self):
        for h in (
            headers(Cf_Ray="1"),
            headers(X_Forwarded_For="8.8.8.8"),
            headers(X_Forwarded_For="8.8.8.8, 192.168.1.2"),
            headers(X_Forwarded_For="unknown"),
            headers(X_Real_Ip="8.8.8.8"),
            headers(X_Real_Ip="2002:808:808::1"),
            headers(X_Forwarded_For="2001:0:4136:e378:8000:63bf:3fff:fdd2"),
            headers(X_Forwarded_For="::ffff:8.8.8.8"),
            headers(Forwarded='for="[2606:4700::1]:443";proto=https, for=10.0.0.1'),
        ):
            with self.subTest(h=h.items()):
                self.assertTrue(access.from_outside(h))
        at_home = (
            "192.168.1.9",
            "100.101.1.2",
            "10.0.0.1",
            "172.31.0.9",
            "169.254.3.4",
            "127.0.0.1",
            "::1",
            "fe80::1",
            "fe80::1%en0",
            "fd12::9",
            "::ffff:192.168.1.9",
        )
        for h in (headers(), headers(Forwarded="for=10.0.0.1;proto=https"), *(headers(X_Forwarded_For=a) for a in at_home)):
            with self.subTest(h=h.items()):
                self.assertFalse(access.from_outside(h))


class OwnPortTest(unittest.TestCase):
    """Home's port once the port for outside has a name of its own."""

    def setUp(self):
        for p in (
            mock.patch.object(access, "own_door", True),
            mock.patch.object(access, "own_name", "wax.example.com"),
            mock.patch.object(config, "ALLOWED_HOSTS", "nas.example.net"),
            mock.patch.object(config, "PUBLIC_HOST", ""),
        ):
            p.start()
            self.addCleanup(p.stop)

    def test_only_names_of_home_are_known_however_the_page_came(self):
        for host in ("nas", "nas.local:8780", "192.168.1.5:8780", "[::1]:8780", "fd00::5", "nas.example.net"):
            with self.subTest(host=host):
                self.assertTrue(access.known_host(headers(Host=host, Sec_Fetch_Site="same-origin")))
        for h in (
            headers(Host="wax.example.com", Sec_Fetch_Site="same-origin"),
            headers(Host="8.8.8.8:8780"),
            headers(Host="192.168.1.5", X_Forwarded_Host="evil.example"),
            headers(Host="192.168.1.5", Forwarded="for=10.0.0.1;host=evil.example"),
        ):
            with self.subTest(h=h.items()):
                self.assertFalse(access.known_host(h))
        with mock.patch.object(config, "ALLOWED_HOSTS", "8.8.8.8"):
            self.assertTrue(access.known_host(headers(Host="8.8.8.8:8780")), "a port that was opened once, named by the owner")

    def test_whom_the_port_for_outside_is_for(self):
        for h, want in (
            (headers(Host="192.168.1.5"), False),
            (headers(Host="192.168.1.5", X_Forwarded_For="8.8.8.8"), True),
            (headers(Host="wax.example.com"), True),
            (headers(Host="192.168.1.5", Origin="https://wax.example.com"), True),
            (headers(Host="192.168.1.5", Referer="https://WAX.example.com/x"), True),
            (headers(Host="192.168.1.5", Referer="http://[half"), False),
            (headers(Host="192.168.1.5", X_Forwarded_Host=" , "), False),
        ):
            with self.subTest(h=h.items()):
                self.assertEqual(access.elsewhere(h), want)
        with mock.patch.object(access, "own_door", False):
            self.assertFalse(access.elsewhere(headers(Host="wax.example.com")))

    def test_headers_that_ended_early_count_as_outside(self):
        cut = headers(Host="192.168.1.5")
        cut.set_payload("X-Forwarded-For: 8.8.8.8\r\n")
        self.assertTrue(access.elsewhere(cut))
        broken = headers(Host="192.168.1.5")
        broken.defects.append(MissingHeaderBodySeparatorDefect())
        self.assertTrue(access.elsewhere(broken))

    def test_the_name_that_this_page_would_lose(self):
        self.assertEqual(access.left_out(headers(Host="192.168.1.5"), "wax.example.com"), "")
        self.assertEqual(access.left_out(headers(Host="192.168.1.5", Origin="https://wax.example.com"), "wax.example.com"), "wax.example.com")
        self.assertEqual(access.left_out(headers(Host="other.example.org"), "wax.example.com"), "other.example.org")
        self.assertFalse(access.opened_by(headers(), ""), "no name set: nobody came by it")


class HandlerTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for p in (
            mock.patch.object(renderers, "SETTINGS_FILE", self.root / "settings.json"),
            mock.patch.object(config, "MUSIC_DIR", self.root),
            mock.patch.object(player, "POLL_ZONES", False),
            mock.patch("builtins.print"),
        ):
            p.start()
            self.addCleanup(p.stop)
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.httpd.daemon_threads = True
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.addCleanup(self.httpd.server_close)
        self.addCleanup(self.httpd.shutdown)

    def ask(self, method, path, body=None, **h):
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        self.addCleanup(c.close)
        if method == "POST":
            h.setdefault("Content_Type", "application/json")
        c.request(method, path, json.dumps(body) if body is not None else None, {k.replace("_", "-"): v for k, v in h.items()})
        r = c.getresponse()
        return r.status, r.headers, r.read()

    def test_an_unknown_name_gets_nothing_and_changes_nothing(self):
        for method, path, body in (
            ("GET", "/", None),
            ("GET", "/api/fs", None),
            ("HEAD", "/media/1/1.flac", None),
            ("POST", "/api/settings/theme", {"theme": "pixel"}),
        ):
            with self.subTest(path=path):
                self.assertEqual(self.ask(method, path, body, Host="evil.example")[0], 421)
        self.assertEqual(renderers.load_settings(), {})
        self.assertEqual(self.ask("POST", "/api/settings/theme", {"theme": "pixel"})[0], 200)

    def test_the_music_folders_only_from_home(self):
        self.assertEqual(self.ask("GET", "/api/fs")[0], 200)
        for method, path, body in (
            ("GET", "/api/fs", None),
            ("POST", "/api/libraries/add", {"path": str(self.root)}),
            ("POST", "/api/libraries/remove", {"name": "x"}),
        ):
            for h in ({"Cf_Ray": "1"}, {"X_Forwarded_For": "8.8.8.8"}):
                with self.subTest(path=path, h=h):
                    self.assertEqual(self.ask(method, path, body, **h)[0], 403)

    def test_a_public_address_is_outside_whatever_it_says(self):
        for address, outside in (("8.8.8.8", True), ("192.168.1.9", False), ("127.0.0.1", False), ("100.101.1.2", False), ("", False)):
            for h in (headers(), headers(X_Forwarded_For="192.168.1.5")):
                with self.subTest(address=address, h=h.items()):
                    access.came_from(h, address)
                    self.assertEqual(access.from_outside(h), outside)
        with mock.patch.object(Handler, "setup", self._setup()):
            self.assertEqual(self.ask("GET", "/api/fs")[0], 403)

    @staticmethod
    def _setup():
        was = Handler.setup

        def setup(h):
            was(h)
            h.client_address = ("8.8.8.8", 4711)

        return setup

    def test_what_cannot_be_undone_or_hurts_only_from_home(self):
        renderers.save_settings(history_limit_mb=0)
        for path, body in (("/api/history/limit", {"mb": 10}), ("/api/renderers/max_volume", {"udn": "uuid:x", "max_volume": 100})):
            with self.subTest(path=path):
                got, _, said = self.ask("POST", path, body, X_Forwarded_For="8.8.8.8")
                self.assertEqual(got, 403)
                self.assertIn("local network", json.loads(said)["error"])
        self.assertEqual(renderers.load_settings(), {"history_limit_mb": 0})

    def test_the_backups_are_listed_at_home_only(self):
        pending = {"user_code": "ABCD", "verification_url": "https://example.com", "expires": time.time() + 60}
        with (
            mock.patch.object(gdrive, "_pending", pending),
            mock.patch.object(gdrive, "_load", lambda: {"client_id": "c", "client_secret": "s", "email": "a@example.com"}),
            mock.patch.object(backup, "list_local", lambda: [{"name": "x.zip"}]),
            mock.patch.object(backup, "settings", lambda: {"dir": "/secret/place", "drive_on": False}),
            mock.patch.object(backup, "status", lambda: {"running": False, "last_name": "secret/place.zip", "error": "File exists: /secret/place"}),
        ):
            home, away = (json.loads(self.ask("GET", "/api/backup", **h)[2]) for h in ({}, {"X_Forwarded_For": "8.8.8.8"}))
        self.assertEqual((home["drive"]["pending"]["user_code"], home["drive"]["account"], len(home["backups"])), ("ABCD", "a@example.com", 1))
        self.assertEqual((home.keys(), home["drive"].keys()), (away.keys(), away["drive"].keys()), "the same answer, emptied")
        self.assertIn("/secret/place", json.dumps(home))
        self.assertNotIn("secret/place", json.dumps(away))
        self.assertEqual((away["local"], away["folder"], away["backups"]), (False, "", []))
        self.assertEqual(away["drive"], {"configured": True, "client_id": "", "connected": False, "account": "", "pending": None, "backups": [], "error": ""})

    def test_home_keeps_its_share(self):
        away = {"X_Forwarded_For": "8.8.8.8"}
        with mock.patch.object(handler, "_events_outside", access.Share(0)), mock.patch.object(handler, "_files_outside", access.Share(0)):
            for path in ("/api/events", "/media/1.flac", "/api/files/1.flac"):
                self.assertEqual(self.ask("GET", path, **away)[0], 503, path)
            with mock.patch.object(events, "stream", lambda *_: None):
                self.assertEqual(self.ask("GET", "/api/events")[0], 200)
        with mock.patch.object(events, "stream", lambda *_: None), mock.patch.object(database, "get_track", lambda _: None):
            for path in ("/api/events", "/media/1.flac", "/api/files/1.flac"):
                self.ask("GET", path, **away)
        until = time.monotonic() + 5  # the answer is here a moment before its place is free
        while (handler._events_outside.now or handler._files_outside.now) and time.monotonic() < until:
            time.sleep(0.01)
        self.assertEqual((handler._events_outside.now, handler._files_outside.now), (0, 0), "each place is given back")
        share = access.Share(1)
        self.assertEqual((share.enter(), share.enter()), (True, False))
        share.leave()
        self.assertTrue(share.enter())

    def test_the_handler_says_who_is_outside(self):
        said = []
        nobody = mock.Mock(zone_udn=lambda: "")
        with (
            mock.patch.object(player, "zone_for", lambda *a: said.append(a[2]) or nobody),
            mock.patch.object(player, "browser_zone", lambda _udn, outside: said.append(outside)),
        ):
            for h in ({}, {"X_Forwarded_For": "8.8.8.8"}):
                self.ask("POST", "/api/player/unknown", {}, **h)
                self.assertEqual(said.pop(0), bool(h))
                said.clear()
                self.ask("POST", "/api/browser/sync", {"client": "a-browser-of-somebody"}, **h)
                self.assertEqual(said[0], bool(h))
                said.clear()

    def test_what_is_made_is_told_who_is_outside(self):
        said = []
        (self.root / "x.flac").write_bytes(b"1")
        track = {"path": "x", "duration": 1, "codec": "flac", "sample_rate": 44_100}
        with (
            mock.patch.object(database, "get_track", lambda _: track),
            mock.patch.object(libraries, "resolve", lambda _: self.root / "x.flac"),
            mock.patch.object(waveform, "get", lambda *a: said.append(a[2])),
            mock.patch.object(waveform, "soon", lambda *a: said.append(a[2])),
            mock.patch.object(meters, "get", lambda *a: said.append(a[2])),
            mock.patch.object(smaller, "size", lambda *_: 1),
            mock.patch.object(smaller, "get", lambda *a: said.append(a[3])),
        ):
            for h in ({}, {"X_Forwarded_For": "8.8.8.8"}):
                for path in ("/api/tracks/1/waveform", "/api/tracks/1/meters", "/api/files/1.m4a?small=1"):
                    self.ask("GET", path, **h)
        self.assertEqual(said, [False] * 4 + [True] * 4)

    def test_a_browser_without_a_place_is_told_so(self):
        me = "away-browser-01"
        away = {"X_Forwarded_For": "8.8.8.8", "X_Wax_Client": me, "X_Wax_Zone": browser.udn_of(me)}
        with mock.patch.object(player, "MAX_BROWSERS", 0):
            for method, path, body in (("GET", "/api/player", None), ("POST", "/api/player/resume", {}), ("POST", "/api/browser/sync", {"client": me})):
                got, h, said = self.ask(method, path, body, **away)
                self.assertEqual((got, h["Retry-After"]), (503, "30"), path)
                self.assertNotIn("zone", json.loads(said), "nothing that the page would take for its device")
            got, _, said = self.ask("GET", "/api/events", None, **away)
            self.assertEqual((got, "error" in json.loads(said)), (503, True), "before the answer begins")
            self.assertEqual(self.ask("GET", "/api/renderers", None, **away)[0], 200, "it can choose another device")
            with mock.patch.object(player, "choose", lambda _c, now, udn: {"from": now.zone_udn(), "to": udn}):
                got, _, said = self.ask("POST", "/api/renderers/select", {"udn": "uuid:x"}, **away)
                self.assertEqual((got, json.loads(said)), (200, {"from": "", "to": "uuid:x"}))
                self.assertEqual(self.ask("POST", "/api/renderers/select", {"udn": browser.udn_of(me)}, **away)[0], 503)

    def test_a_device_that_has_just_gone_is_the_reason_also_without_a_place(self):
        me = "away-browser-01"
        away = {"X_Forwarded_For": "8.8.8.8", "X_Wax_Client": me, "X_Wax_Zone": browser.udn_of(me)}
        with mock.patch.object(player, "MAX_BROWSERS", 0):
            got, _, said = self.ask("POST", "/api/renderers/select", {"udn": "uuid:gone"}, **away)
        self.assertEqual((got, json.loads(said)["error"]), (409, "renderer not found, search again"))
        self.assertNotIn("zone", json.loads(said))

    def test_a_place_lost_while_it_listens_ends_the_stream(self):
        def lost(_state, write, *_):
            write(b"data: {}\n\n")
            raise player.NoPlace("no place")

        with mock.patch.object(events, "stream", lost):
            self.assertEqual(self.ask("GET", "/api/events", X_Forwarded_For="8.8.8.8")[::2], (200, b"data: {}\n\n"))
        self.assertEqual(handler._events_outside.now, 0)

    def test_a_line_that_stands_still(self):
        seen = []
        with mock.patch.object(handler, "STANDS_STILL", 7), mock.patch.object(Handler, "end_headers", self._waits(seen)):
            self.ask("GET", "/api/hello")
            self.ask("GET", "/api/hello", X_Forwarded_For="8.8.8.8")
        self.assertEqual(seen, [None, 7])

    @staticmethod
    def _waits(seen):
        was = Handler.end_headers

        def end_headers(h):
            seen.append(h.connection.gettimeout())
            was(h)

        return end_headers

    def online(self, data, ctype):
        r = io.BytesIO(data)
        r.headers = headers(Content_Type=ctype)
        both = contextlib.ExitStack()
        both.enter_context(mock.patch.object(device, "_open", return_value=r))
        both.enter_context(mock.patch.object(fetching, "_open", return_value=r))
        return both

    def test_pictures_are_pictures(self):
        zone = mock.patch.object(player, "now_art_url", side_effect=lambda _z: f"http://10.0.0.20/{time.monotonic_ns()}")
        for path in ("/api/covers/image?u=https://archive.org/x", "/api/player/art"):
            for data, ctype, status in ((SVG, "image/svg+xml", 404), (SVG, "image/png", 404), (PNG, "text/html", 404), (PNG, "image/svg+xml", 200)):
                with self.subTest(path=path, ctype=ctype), zone, self.online(data, ctype):
                    got, h, body = self.ask("GET", path)
                    self.assertEqual(got, status)
                    self.assertEqual(h["X-Content-Type-Options"], "nosniff")
                    if status == 200:
                        self.assertEqual((h["Content-Type"], body), ("image/png", PNG), "what it is, not what its sender says")
                        self.assertIn("sandbox", h["Content-Security-Policy"])

    def test_an_online_picture_is_read_as_its_one_format(self):
        self.assertEqual([covers.picture_type(d)[1] for d in (PNG, b"\xff\xd8\xff", b"GIF89a", b"#EXTM3U", SVG)], ["png_pipe", "jpeg_pipe", "gif", "", ""])

    def test_a_slow_sender_is_let_go_a_slow_reader_is_not(self):
        data = b"x" * 8_000_000
        with mock.patch.object(Handler, "timeout", 0.3), mock.patch.object(Handler, "_get", self.slow_answer(data)):
            s = socket.create_connection(self.httpd.server_address, timeout=5)
            self.addCleanup(s.close)
            s.sendall(b"GET / HTTP/1.1\r\n")
            self.assertEqual(s.recv(100), b"", "never finished its request")
            c = http.client.HTTPConnection(*self.httpd.server_address, timeout=5)
            self.addCleanup(c.close)
            c.request("GET", "/")
            r = c.getresponse()
            time.sleep(1)  # a paused player: it reads on later
            self.assertEqual(len(r.read()), len(data))

    @staticmethod
    def slow_answer(data):
        def get(handler):
            handler.send_response(200)
            handler.send_header("Content-Length", str(len(data)))
            handler.end_headers()
            handler.wfile.write(data)

        return get


if __name__ == "__main__":
    unittest.main()
