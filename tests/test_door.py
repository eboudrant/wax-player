"""The port for outside (server/door.py): nothing answers before a sign-in, whatever is asked and however."""

import http.client
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from server import access, config, database, door, handler, otherserver, signin
from server.handler import Handler, Server

METHODS = ("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "TRACE", "CONNECT", "ANYTHING")


def routes() -> set[str]:
    """Every address the handler's own text names, with a number where one is wanted."""
    text = Path(handler.__file__).read_text()
    found = set(re.findall(r"""["'](/(?:api|art|media|static|devicetest|calibration)[\w/.\-]*)""", text))
    found |= {re.sub(r"<[^>]+>", "1", p) for p in re.findall(r"(?:GET|POST)\s+(/[^\s?]*)", text)}
    return found | {"/", "/index.html", "/api/something/new"}


class Doors(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for name, value in (("DATA_DIR", self.root), ("DB_FILE", self.root / "library.db"), ("USER_DB_FILE", self.root / "user.db")):
            p = mock.patch.object(config, name, value)
            p.start()
            self.addCleanup(p.stop)
        database.connect()
        self.home, self.door = self.serve(Handler), self.serve(door.DoorHandler, door.DoorServer)

    def serve(self, cls, server=Server):
        httpd = server(("127.0.0.1", 0), cls)
        threading.Thread(target=httpd.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        return httpd.server_address

    def ask(self, where, method, path, body=None, **h):
        c = http.client.HTTPConnection(*where, timeout=10)
        try:
            c.request(method, path, body, {k.replace("_", "-"): v for k, v in h.items()})
            r = c.getresponse()
            return r.status, r.headers, r.read()
        finally:
            c.close()


class NobodyGetsIn(Doors):
    def test_every_route_and_every_method_is_refused_before_it_is_looked_for(self):
        never = mock.Mock(side_effect=AssertionError("a route was looked for"))
        found = routes()
        self.assertGreater(len(found), 60)
        self.assertIn("/api/albums", found)
        with mock.patch.multiple(door.DoorHandler, do_GET=never, do_HEAD=never, do_POST=never, do_PUT=never, create=True):
            for path in sorted(found):
                for method in METHODS:
                    if (method, path) == ("GET", "/"):  # the page: on to the sign-in
                        continue
                    status, _, said = self.ask(self.door, method, path, "{}", Content_Type="application/json")
                    self.assertEqual(status, 401, f"{method} {path}")
                    if method != "HEAD":
                        self.assertEqual(json.loads(said), {"error": "sign in first", "sign_in": True})
        never.assert_not_called()

    def test_what_a_visitor_says_opens_nothing(self):
        for h in (
            {"X_Forwarded_For": "192.168.1.5"},
            {"X_Real_Ip": "127.0.0.1"},
            {"Host": "localhost"},
            {"Sec_Fetch_Site": "same-origin"},
            {"X_Wax_Admin": "x", "X_Wax_Profile": "main"},
            {otherserver.FROM.replace("-", "_"): "a-server"},
            {"X_Original_Url": "/auth/", "X_Http_Method_Override": "GET"},
            {"Upgrade": "h2c", "Connection": "Upgrade"},
        ):
            self.assertEqual(self.ask(self.door, "GET", "/api/status", **h)[0], 401, h)

    def test_odd_addresses(self):
        for path in (
            "//api/status",
            "/./api/status",
            "/api//status",
            "/%61pi/status",
            "/api/status/",
            "/api/status;x",
            "http://x/api/status",
            "*",
            "/[",
            "//[/x",
        ):
            said = self.raw(f"GET {path} HTTP/1.1\r\nHost: x\r\n\r\n")
            self.assertTrue(said == b"" or b" 401 " in said.split(b"\r\n")[0], (path, said[:80]))  # b"": an address that cannot be read

    def raw(self, text: str) -> bytes:
        with socket.create_connection(self.door, timeout=10) as s:
            s.sendall(text.encode())
            s.shutdown(socket.SHUT_WR)
            out = b""
            while part := s.recv(4096):
                out += part
            return out

    def test_one_line_asks_once(self):
        said = self.raw("GET /api/status HTTP/1.1\r\nHost: x\r\nConnection: keep-alive\r\n\r\nGET /api/albums HTTP/1.1\r\nHost: x\r\n\r\n")
        self.assertEqual(said.count(b"HTTP/1."), 1)
        self.assertNotIn(b"Python", said)

    def test_the_log_keeps_no_key(self):
        with mock.patch("builtins.print") as said:
            self.ask(self.door, "GET", "/auth/callback?code=secret")
            self.raw("GET /auth/callback?code=secret x HTTP/1.1\r\nHost: x\r\n\r\n")
            self.raw("G\x1b[2JET /auth/callback?code=secret HTTP/1.1\r\nHost: x\r\n\r\n")
            self.raw("A" * 60000 + " / HTTP/1.1\r\nHost: x\r\n\r\n")
            self.raw("GET /" + "a" * 70000 + " HTTP/1.1\r\nHost: x\r\n\r\n")
        lines = [str(c.args[0]) for c in said.call_args_list]
        self.assertIn("/auth/callback  ->  303", lines[0])
        for line in lines:
            self.assertNotIn("secret", line)
            self.assertTrue(line.isprintable() and len(line) < 300, line[:300])

    def test_only_what_is_written_down_answers(self):
        """The two lists, with one route each: the rest stays closed, also for whoever is signed in."""
        hello, status = (("GET", re.compile("/api/hello")),), (("GET", re.compile("/api/status")),)
        seen = []
        with mock.patch.object(door, "OPEN", hello), mock.patch.object(Handler, "_get", lambda h: seen.append(sorted(n.lower() for n in h.headers))):
            with self.assertRaises(http.client.HTTPException):
                self.ask(self.door, "GET", "/api/hello", X_Wax_Admin="a", x_wax_profile="b", X_Wax_Relay="c", X_Wax_New="d", X_Wax_Zone="e", X_Wax_Client="f")
        self.assertEqual([n for n in seen[0] if n.startswith("x-wax")], ["x-wax-client", "x-wax-zone"])
        with mock.patch.object(door, "OPEN", hello), mock.patch.object(door, "INSIDE", status):
            self.assertEqual([self.ask(self.door, "GET", p)[0] for p in ("/api/hello", "/api/hello/more", "/api/status")], [200, 401, 401])
            self.assertEqual(self.ask(self.door, "POST", "/api/hello", "{}", Content_Type="application/json")[0], 401)
            with mock.patch.object(signin, "by_key", lambda _: {"session": "s", "address": "a@example.com", "profile": "main"}):
                with mock.patch.object(access, "own_door", True):  # as it is once the port is open
                    self.assertEqual([self.ask(self.door, "GET", p)[0] for p in ("/api/status", "/api/albums", "/api/backup")], [200, 403, 403])

    def test_it_is_never_home(self):
        """Wherever it is asked: by the handler, or by a part that looks at the headers itself."""
        said = []
        see = mock.patch.object(Handler, "_get", lambda h: (said.append((h._outside(), access.from_outside(h.headers))), h.send_json({})))
        with see, mock.patch.object(door, "OPEN", (("GET", re.compile("/api/hello")),)):
            for h in ({}, {"X_Forwarded_For": "192.168.1.5"}, {"X_Real_Ip": "127.0.0.1"}):
                self.assertEqual(self.ask(self.door, "GET", "/api/hello", **h)[0], 200)
        self.assertEqual(said, [(True, True)] * 3)


class HomeTest(Doors):
    OUT = {"X_Forwarded_For": "8.8.8.8"}

    def test_home_stays_as_it_is(self):
        self.assertEqual(self.ask(self.home, "GET", "/api/status")[0], 200)
        self.assertEqual(self.ask(self.home, "GET", "/api/status", **self.OUT)[0], 200, "no other door: as before")

    def test_with_a_door_of_its_own_outside_does_not_come_through_the_one_of_home(self):
        with mock.patch.object(access, "own_door", True):
            self.assertEqual(self.ask(self.home, "GET", "/api/status")[0], 200)
            for h in (self.OUT, {"Cf_Ray": "1"}, {"Forwarded": "for=8.8.8.8"}):
                for path in ("/", "/api/status", "/media/1.flac"):
                    self.assertEqual(self.ask(self.home, "GET", path, **h)[0], 403, (path, h))
                self.assertEqual(self.ask(self.home, "POST", "/api/player/pause", "{}", Content_Type="application/json", **h)[0], 403)

    def test_it_opens_only_when_wanted(self):
        door.follow()
        self.assertEqual((door._server, access.own_door), (None, False))
        self.addCleanup(door.stop)
        with (
            mock.patch.object(config, "OUTSIDE", True),
            mock.patch.object(config, "OUTSIDE_PORT", 0),
            mock.patch.multiple(signin, is_on=lambda: True, was_on=lambda: True),
        ):
            door.follow()
            self.assertTrue(access.own_door)
            self.assertEqual(self.ask(("127.0.0.1", door._server.server_address[1]), "GET", "/api/status")[0], 401)
            door.stop()
        self.assertEqual((door._server, access.own_door), (None, False))

    def test_a_port_that_is_taken_leaves_home_as_it_is(self):
        with (
            mock.patch.object(config, "OUTSIDE", True),
            mock.patch.object(config, "OUTSIDE_PORT", self.home[1]),
            mock.patch("builtins.print"),
            mock.patch.multiple(signin, is_on=lambda: True, was_on=lambda: True),
        ):
            with mock.patch.object(door, "DoorServer", side_effect=OSError(48, "Address already in use")):
                door.follow()
                self.assertEqual((door.is_open(), access.own_door), (False, True), "and outside does not go through the one of home instead")
            with mock.patch.object(config, "HTTP_PORT", self.home[1]):
                door.follow()  # the same number twice is a slip
            self.assertFalse(door.is_open())
        door.stop()
        self.assertEqual((door._server, access.own_door), (None, False))

    def test_a_slip_in_the_number_never_keeps_home_from_starting(self):
        for said, port in (("", 8782), ("abc", 8782), ("99999", 8782), ("0", 8782), ("-1", 8782), ("9" * 5000, 8782), (" 8999 ", 8999)):
            env = {**os.environ, "OUTSIDE_PORT": said, "DATA_DIR": str(self.root)}
            code = "from server import config; print(config.OUTSIDE_PORT)"
            out = subprocess.run(
                [sys.executable, "-c", code], env=env, cwd=Path(__file__).parent.parent, capture_output=True, text=True, timeout=30, check=True
            )
            self.assertEqual(int(out.stdout), port, said)

    def test_the_server_opens_and_closes_it(self):
        text = (Path(__file__).parent.parent / "server.py").read_text()
        self.assertLess(text.index("door.follow()"), text.index("httpd.serve_forever()"))
        self.assertLess(text.index("httpd.serve_forever()"), text.index("door.stop()"))


if __name__ == "__main__":
    unittest.main()
