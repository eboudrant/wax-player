"""The port for outside (server/door.py): nothing answers before a sign-in, whatever is asked and however."""

import contextlib
import email.message
import email.parser
import http.client
import io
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

from server import access, admins, config, database, door, events, handler, otherserver, outward, player, serverlog, signin
from server.handler import Handler, Server

METHODS = ("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "TRACE", "CONNECT", "ANYTHING")


def routes() -> set[str]:
    """Every address the handler's own text names, with a number where one is wanted."""
    text = Path(handler.__file__).read_text()
    found = set(re.findall(r"""["'](/(?:api|art|media|static|devicetest|calibration)[\w/.\-]*)""", text))
    found |= {re.sub(r"<[^>]+>", "1", p) for p in re.findall(r"(?:GET|POST)\s+(/[^\s?]*)", text)}
    return found | {"/", "/index.html", "/api/something/new"}


class Doors(unittest.TestCase):
    token = ""  # an admin's device, at home

    def setUp(self):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for name, value in (("DATA_DIR", self.root), ("DB_FILE", self.root / "library.db"), ("USER_DB_FILE", self.root / "user.db")):
            p = mock.patch.object(config, name, value)
            p.start()
            self.addCleanup(p.stop)
        for name, value in (("own_door", False), ("own_name", "")):
            self.addCleanup(setattr, access, name, value)
        database.connect()
        self.home, self.door = self.serve(Handler), self.serve(door.DoorHandler, door.DoorServer)

    def serve(self, cls, server=Server):
        httpd = server(("127.0.0.1", 0), cls)
        threading.Thread(target=httpd.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        return httpd.server_address

    def pin(self, pin="1357"):
        self.token = admins.set_pin(pin)

    def ask(self, where, method, path, body=None, **h):
        if self.token and where == self.home:
            h = {"X_Wax_Admin": self.token, **h}
        c = http.client.HTTPConnection(*where, timeout=10)
        try:
            c.request(method, path, body, {k.replace("_", "-"): v for k, v in h.items()})
            r = c.getresponse()
            return r.status, r.headers, r.read()
        finally:
            c.close()

    def raw(self, text: str, where=None) -> bytes:
        with socket.create_connection(where or self.door, timeout=10) as s:
            s.sendall(text.encode())
            s.shutdown(socket.SHUT_WR)
            out = b""
            while part := s.recv(4096):
                out += part
            return out


class NobodyGetsIn(Doors):
    def test_every_route_and_every_method_is_refused_before_it_is_looked_for(self):
        never = mock.Mock(side_effect=AssertionError("a route was looked for"))
        found = routes()
        self.assertGreater(len(found), 60)
        self.assertIn("/api/albums", found)
        with mock.patch.multiple(door.DoorHandler, do_GET=never, do_HEAD=never, do_POST=never, do_PUT=never, create=True):
            for path in sorted(found):
                for method in METHODS:
                    if (method, path) in (("GET", "/"), ("GET", "/api/hello"), ("HEAD", "/api/hello")):  # on to the sign-in; and the next test
                        continue
                    status, _, said = self.ask(self.door, method, path, "{}", Content_Type="application/json")
                    self.assertEqual(status, 401, f"{method} {path}")
                    if method != "HEAD":
                        self.assertEqual(json.loads(said), {"error": "sign in first", "sign_in": True})
        never.assert_not_called()

    def test_what_a_stranger_is_answered(self):
        """Besides the pages to sign in: whether this is wax-player, for a device that comes with an invitation, and that device itself."""
        opened = [(m, p) for m in METHODS for p in (*sorted(routes()), "/auth/join") if door._named(door.OPEN, m, p)]
        self.assertEqual(opened, [("GET", "/api/hello"), ("POST", "/auth/join")])
        self.assertEqual(json.loads(self.ask(self.door, "GET", "/api/hello")[2]), {"app": "wax-player", "api": 1})
        self.assertEqual(self.ask(self.door, "HEAD", "/api/hello")[2], b"")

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

    def test_one_line_asks_once(self):
        said = self.raw("GET /api/status HTTP/1.1\r\nHost: x\r\nConnection: keep-alive\r\n\r\nGET /api/albums HTTP/1.1\r\nHost: x\r\n\r\n")
        self.assertEqual(said.count(b"HTTP/1."), 1)
        self.assertNotIn(b"Python", said)

    def test_the_headers_have_an_end(self):
        """Python alone keeps a hundred lines of 64 KB each, for people nobody knows."""
        ok = "GET /api/status HTTP/1.1\r\nHost: x\r\n" + f"X-A: {'a' * 7000}\r\n" * 4 + "\r\n"
        self.assertIn(b" 401 ", self.raw(ok))
        self.assertIn(b" 431 ", self.raw("GET /api/status HTTP/1.1\r\nHost: x\r\n" + f"X-A: {'a' * 7000}\r\n" * 5 + "\r\n"))
        self.assertIn(b" 431 ", self.raw(f"GET /api/status HTTP/1.1\r\nX-A: {'a' * 40000}\r\n\r\n"))
        self.assertIn(b" 431 ", self.raw(f"GET /{'a' * 20000} HTTP/1.1\r\nX-A: {'a' * 20000}\r\n\r\n"), "the first line counts as well")

    def test_the_log_has_an_end(self):
        lines, now = door._Lines("requests of people who are not signed in"), 600.0
        with mock.patch.object(door.time, "monotonic", lambda: now), mock.patch("builtins.print") as said:
            self.assertEqual(sum(lines.one_more() for _ in range(500)), door.MOST_LINES)
            now = 661.0
            self.assertTrue(lines.one_more())
        self.assertEqual([c.args[0] for c in said.call_args_list], [f"  outside: {500 - door.MOST_LINES} more requests of people who are not signed in"])
        with mock.patch.object(door._strangers, "one_more", return_value=False), mock.patch("builtins.print") as said:
            self.ask(self.door, "GET", "/api/status")
            said.assert_not_called()

    def test_the_log_keeps_no_key(self):
        with mock.patch.object(door, "_strangers", door._Lines("requests of people who are not signed in")):
            self._the_log_keeps_no_key()

    def _the_log_keeps_no_key(self):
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
        playing, setup, status = ((("GET", re.compile(p)),) for p in ("/api/player", "/api/setup", "/api/status"))
        seen = []
        with mock.patch.object(door, "OPEN", playing), mock.patch.object(Handler, "_get", lambda h: seen.append(sorted(n.lower() for n in h.headers))):
            with self.assertRaises(http.client.HTTPException):
                self.ask(self.door, "GET", "/api/player", X_Wax_Admin="a", x_wax_profile="b", X_Wax_Relay="c", X_Wax_New="d", X_Wax_Zone="e", X_Wax_Client="f")
        self.assertEqual([n for n in seen[0] if n.startswith("x-wax")], ["x-wax-client", "x-wax-zone"])
        with mock.patch.object(door, "OPEN", setup), mock.patch.object(door, "INSIDE", status):
            self.assertEqual([self.ask(self.door, "GET", p)[0] for p in ("/api/setup", "/api/setup/more", "/api/status")], [200, 401, 401])
            self.assertEqual(self.ask(self.door, "POST", "/api/setup", "{}", Content_Type="application/json")[0], 401)
            with mock.patch.object(signin, "by_key", lambda _: {"session": "s", "address": "a@example.com", "profile": "main"}):
                with mock.patch.object(access, "own_door", True):  # as it is once the port is open
                    self.assertEqual([self.ask(self.door, "GET", p)[0] for p in ("/api/status", "/api/albums", "/api/backup")], [200, 403, 403])

    def test_it_is_never_home(self):
        """Wherever it is asked: by the handler, or by a part that looks at the headers itself."""
        said = []
        see = mock.patch.object(Handler, "_get", lambda h: (said.append((h._outside(), access.from_outside(h.headers))), h.send_json({})))
        with see, mock.patch.object(door, "OPEN", (("GET", re.compile("/api/player")),)):
            for h in ({}, {"X_Forwarded_For": "192.168.1.5"}, {"X_Real_Ip": "127.0.0.1"}):
                self.assertEqual(self.ask(self.door, "GET", "/api/player", **h)[0], 200)
        self.assertEqual(said, [(True, True)] * 3)


class EdgesTest(Doors):
    def test_room_is_counted_by_what_the_system_gives(self):
        try:
            import resource
        except ImportError:
            self.skipTest("no such limit on this system")
        for limit, room in ((16, 8), (400, min(door.MOST_OPEN, 100)), (resource.RLIM_INFINITY, door.MOST_OPEN)):
            with mock.patch.object(resource, "getrlimit", return_value=(limit, limit)):
                self.assertEqual(door.room(), room, limit)
        with mock.patch.object(resource, "getrlimit", side_effect=OSError):
            self.assertEqual(door.room(), door.MOST_OPEN)

    def test_a_connection_that_is_gone_is_not_noted(self):
        server = door.DoorServer(("127.0.0.1", 0), door.DoorHandler)
        self.addCleanup(server.server_close)
        server.known("gone")
        server.guest("gone")
        self.assertEqual((server._open, server._guests), ({}, set()))

    def test_a_switch_that_cannot_be_looked_at_or_written_opens_nothing(self):
        with mock.patch.object(signin, "carry_over", side_effect=OSError("full")), mock.patch.object(door, "follow") as follow:
            with contextlib.redirect_stdout(io.StringIO()) as log:
                door.start()
        follow.assert_called_once_with()
        self.assertIn("closed, the switch could not be looked at", log.getvalue())
        with mock.patch.object(signin, "without_a_pin", side_effect=OSError("full")), mock.patch.object(door, "_open") as opened:
            with contextlib.redirect_stdout(io.StringIO()) as log:
                door.follow()
        opened.assert_not_called()
        self.assertIn("the switch could not be written down", log.getvalue())

    def test_a_feed_that_leads_the_server_to_itself_is_turned_away(self):
        with contextlib.redirect_stdout(io.StringIO()):
            status, _, said = self.ask(self.door, "GET", "/auth/", User_Agent=outward.USER_AGENT)
        self.assertEqual((status, json.loads(said)), (403, {"error": "a podcast is not here"}))

    def test_a_body_that_stops_early_or_is_too_big_still_gets_its_no(self):
        for length, sent in ((100, b"abc"), (door.MAX_BODY_BYTES + 1, b"")):
            with contextlib.redirect_stdout(io.StringIO()), socket.create_connection(self.door, timeout=5) as s:
                s.sendall(b"POST /api/x HTTP/1.1\r\nHost: a\r\nContent-Length: %d\r\n\r\n" % length + sent)
                s.shutdown(socket.SHUT_WR)
                said = b""
                while part := s.recv(4096):
                    said += part
            self.assertEqual(said.split()[1], b"401", (length, said[:80]))


class HandlerDecisionsTest(unittest.TestCase):
    """One decision of the handler at a time, without a connection."""

    def handler(self, command="GET", path="/", server=None, headers=None, body=b"", **attrs):
        h = object.__new__(door.DoorHandler)
        h.command, h.path, h.server = command, path, server
        h.headers = email.message.Message()
        for name, value in (headers or {}).items():
            h.headers[name.replace("_", "-")] = value
        h.rfile, h.wfile, h.connection = io.BytesIO(body), io.BytesIO(), mock.Mock()
        h._who = h._guest = None
        h._device, h._cookies = False, dict.fromkeys((door.SESSION, door.START, door.ASKED, door.ASKER, door.PASS), "")
        h._counted = ""
        for name, value in attrs.items():
            setattr(h, name, value)
        h.sent = []
        h.send_response = lambda status, *a: h.sent.append(status)
        h.send_header = lambda name, value: h.sent.append((name, value))
        h.end_headers = lambda: None
        h.send_json = lambda data, status=200, *a, **k: h.sent.append((status, data))
        return h

    def test_a_line_of_headers_is_read_no_further_than_what_is_left(self):
        with mock.patch.object(door, "MOST_HEADERS", 20):
            for most, got in ((-1, b"abcdefghij\n"), (5, b"abcde")):
                self.assertEqual(door._Headers(io.BytesIO(b"abcdefghij\n")).readline(most), got)
            with self.assertRaises(http.client.LineTooLong):
                door._Headers(io.BytesIO(b"x" * 30)).readline()
            self.assertEqual(door._Headers(io.BytesIO(b"abcdefghij\n"), b"GET / X\r\n").readline(), b"abcdefghij\n")
            for first in (b"GET /a X\r\n", b"x" * 20, b"x" * 50):  # the first line counts as well, also one that is longer than all
                rest = io.BytesIO(b"abcdefghij\n" * 9)
                with self.assertRaises(http.client.LineTooLong):
                    door._Headers(rest, first).readline()
                self.assertLessEqual(rest.tell(), max(0, 20 - len(first)) + 1)

    def test_who_is_counted_as_which_person(self):
        device = {"device": "abc", "address": "", "profile": "p"}
        self.assertEqual(self.handler(_who=device, _device=True)._person(), "device abc")
        self.assertEqual(self.handler(_who={"address": "Kim@Example.com"})._person(), "kim@example.com")
        self.assertEqual(self.handler(_device=True)._person(), "")
        self.assertEqual(self.handler(_guest=object())._person(), door.GUESTS)

    def test_a_device_gets_none_of_the_sign_in_pages_and_nothing_before_it_is_known(self):
        self.assertFalse(self.handler(_device=True)._let_in("/auth/"))
        self.assertFalse(self.handler(_device=True)._let_in("/api/albums"))
        self.assertTrue(self.handler(_device=True, _who={})._let_in("/api/albums"))
        self.assertFalse(self.handler(_device=True, _who={})._let_in("/auth/"))
        self.assertTrue(self.handler()._let_in("/api/hello"))

    def test_only_a_door_is_told_that_a_connection_is_known(self):
        server = mock.Mock(spec=door.DoorServer)
        h = self.handler(server=server)
        h._stay()
        server.known.assert_called_once_with(h.connection)
        self.handler(server=mock.Mock())._stay()

    def test_a_guest_is_counted_and_noted_by_a_door_only(self):
        for server, noted in ((mock.Mock(spec=door.DoorServer), 1), (mock.Mock(spec=["guest"]), 0)):
            h = self.handler(path="/jam/now", server=server)
            h._from_this_page = lambda: True
            with mock.patch.object(door.jam, "guest", return_value=object()), mock.patch.object(door._answers, "enter", return_value=True):
                self.assertTrue(h._for_guests("s"))
            self.assertEqual((server.guest.call_count, h._counted), (noted, door.GUESTS))

    def test_what_a_guest_sends_needs_a_length_and_a_kind(self):
        for headers in ({}, {"Content_Length": "2"}):
            with self.assertRaises(door.jam.Refused):
                self.handler("POST", headers=headers, body=b"{}")._small_json()
        self.assertEqual(self.handler("POST", headers={"Content_Length": "2", "Content_Type": "application/json"}, body=b"{}")._small_json(), {})

    def test_a_device_that_comes_needs_a_length_a_size_and_a_kind(self):
        kind = "application/json"
        for headers in ({}, {"Content_Length": str(door.invitation.MOST_BODY + 1), "Content_Type": kind}, {"Content_Length": "2"}):
            h = self.handler("POST", headers=headers, body=b"{}")
            h._take_body = mock.Mock()
            h._say_no = mock.Mock()
            with mock.patch.object(door.invitation, "redeem") as redeem:
                h._join()
            redeem.assert_not_called()
            self.assertEqual(h._say_no.call_args.args[0].why, "unclear", headers)

    def test_somebody_who_joins_anew_is_said_once_and_no_more_than_the_log_holds(self):
        for guest, room, said in ((None, True, True), (None, False, False), (object(), True, False)):
            h = self.handler("POST", _guest=guest, _pass="")
            with (
                mock.patch.object(door.jam, "join", return_value=("secret", 1)),
                mock.patch.object(door._guests, "one_more", return_value=room),
                mock.patch("builtins.print") as printed,
            ):
                h._from_guest("/jam/join", {})
            self.assertEqual(printed.called, said, (guest, room))

    def test_the_jams_page_names_its_own_script_by_the_name_for_outside_when_there_is_one(self):
        for name, command in (("", "GET"), ("music.example.com", "HEAD")):
            h = self.handler(command, "/jam")
            with mock.patch.object(door.signin, "host", return_value=name):
                h._jams_file("/jam")
            rules = dict(x for x in h.sent if isinstance(x, tuple))["Content-Security-Policy"]
            self.assertIn("script-src https://music.example.com/jam/page.js;" if name else "script-src 'self';", rules)
            self.assertEqual(bool(h.wfile.getvalue()), command == "GET")

    def test_a_body_is_read_until_it_stops_or_the_time_is_up(self):
        h = self.handler("POST", headers={"Content_Length": "10"}, body=b"abc")
        h.rfile = mock.Mock(read1=mock.Mock(side_effect=[b"abc", b""]))
        h._take_body()
        self.assertEqual(h.rfile.read1.call_count, 2)
        h.rfile.read1.reset_mock()
        with mock.patch.object(door, "REST", -1):
            h._take_body()
        h.rfile.read1.assert_not_called()

    def test_a_request_that_was_counted_gives_its_place_back_and_no_other_does(self):
        for counted in ("", door.GUESTS):
            h = self.handler(_counted=counted)
            with mock.patch.object(door.Handler, "handle_one_request"), mock.patch.object(door._answers, "leave") as leave:
                h.handle_one_request()
            self.assertEqual((leave.call_count, h._counted), (1 if counted else 0, ""))
            h._counted = counted
            with mock.patch.object(door.Handler, "handle_one_request", side_effect=OSError), mock.patch.object(door._answers, "leave") as leave:
                with self.assertRaises(OSError):
                    h.handle_one_request()
            self.assertEqual((leave.call_count, h._counted), (1 if counted else 0, ""), "also when it failed")

    def test_a_press_without_its_length_says_nothing(self):
        h = self.handler("POST", headers={"Content_Type": "application/x-www-form-urlencoded"}, body=b"answer=yes")
        h._take_body, h._go = mock.Mock(), mock.Mock()
        with mock.patch.object(door.letin, "who", return_value={"address": "a"}), mock.patch.object(door.letin, "answer") as answer:
            h._pressed()
        answer.assert_not_called()
        h._go.assert_called_once_with("/auth/device?why=press")

    def test_a_sign_in_that_cannot_begin_goes_back_where_it_came_from(self):
        for path, asked, to in (("/auth/google", None, "/auth/?why=down"), ("/auth/google?for=device", ("1", "x"), "/auth/device?why=down")):
            h = self.handler(path=path, _go=mock.Mock())
            error = door.signin.SignInError("down")
            with mock.patch.object(door.letin, "read", return_value=asked), mock.patch.object(door.signin, "begin", side_effect=error):
                h._start()
            h._go.assert_called_once_with(to)

    def test_the_page_sends_only_its_headers_when_only_those_are_asked_for(self):
        for command in ("GET", "HEAD"):
            h = self.handler(command, _who={"address": "a"})
            h._takes_gzip = lambda: False
            with mock.patch.object(door.pagefiles, "page", return_value="<html >x"), mock.patch.object(door.pagefiles, "may", return_value={}):
                h._page()
            self.assertEqual(b"data-outside" in h.wfile.getvalue(), command == "GET")

    def test_only_their_own_browser_may_be_said_goodbye_to(self):
        h = self.handler(_who={"address": "kim@example.com"})
        for zone, may in ((None, False), (mock.Mock(whose="kim@example.com"), True), (mock.Mock(whose="sam@example.com"), False)):
            with mock.patch.object(door.player, "existing_zone", return_value=zone):
                self.assertEqual(h._may_say_bye("c"), may)

    def test_only_their_own_browser_is_listed_and_only_while_it_is_there(self):
        h = self.handler(_who={"address": "kim@example.com"})
        h._zone = mock.Mock()
        h._zone.return_value.zone_udn.return_value = "own"
        there = {"selected": "own", "queue_mode": "", "queue_auto": False, "renderers": [{"udn": "own"}, {"udn": "the-house"}]}
        for dev, udns in ((mock.Mock(), ["own"]), (None, [])):
            with (
                mock.patch.object(door.renderers, "status", return_value=there),
                mock.patch.object(door.renderers, "get", return_value=dev),
                mock.patch.object(door.browser, "said", side_effect=lambda u: u),
                mock.patch.object(door.capabilities, "of", return_value={}),
            ):
                self.assertEqual([r["udn"] for r in h._renderers()["renderers"]], udns)

    def test_errors_of_outside_do_not_fill_the_log(self):
        for room, said in ((True, 1), (False, 0)):
            h = self.handler()
            with mock.patch.object(door._errors, "one_more", return_value=room), mock.patch.object(door.Handler, "_tell") as tell:
                h._tell(ValueError())
            self.assertEqual(tell.call_count, said)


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
            mock.patch.object(config, "OUTSIDE_PORT", 0),
            mock.patch.multiple(signin, is_on=lambda: True, was_on=lambda: True, is_over=lambda: False),
        ):
            door.follow()
            self.assertTrue(access.own_door)
            self.assertEqual(self.ask(("127.0.0.1", door._server.server_address[1]), "GET", "/api/status")[0], 401)
            door.stop()
        self.assertEqual((door._server, access.own_door), (None, True), "what is still being answered as the server ends keeps to it")

    def test_a_port_that_is_taken_leaves_home_as_it_is(self):
        with (
            mock.patch.object(config, "OUTSIDE_PORT", self.home[1]),
            mock.patch("builtins.print"),
            mock.patch.multiple(signin, is_on=lambda: True, was_on=lambda: True, is_over=lambda: False),
        ):
            with mock.patch.object(door, "DoorServer", side_effect=OSError(48, "Address already in use")):
                door.follow()
                self.assertEqual((door.is_open(), access.own_door), (False, True), "and outside does not go through the one of home instead")
            with mock.patch.object(config, "HTTP_PORT", self.home[1]):
                door.follow()  # the same number twice is a slip
            self.assertFalse(door.is_open())
        door.stop()
        self.assertIsNone(door._server)

    def test_the_name_for_outside_does_not_lead_home(self):
        """An old proxy that says nothing of who asks: the name gives it away."""
        asks = lambda host, **h: self.ask(self.home, "GET", "/api/status", Host=host, **h)[0]  # noqa: E731
        https = {"Sec_Fetch_Site": "same-origin"}
        self.assertEqual((asks("music.example.com", **https), asks("other.example.com", **https)), (200, 200), "as before")
        with mock.patch.object(access, "own_door", True), mock.patch.object(access, "own_name", "music.example.com"):
            for h in ({}, https):
                self.assertEqual((asks("music.example.com", **h), asks("Music.example.com.:443", **h)), (403, 403))
            self.assertEqual(asks("other.example.com", **https), 421, "a name nobody gave")
            for h in ({"X_Forwarded_Host": "a.lan, music.example.com"}, {"Forwarded": 'for=172.17.0.1;host="Music.example.com:443"'}):
                self.assertEqual(asks("192.168.1.9:8780", X_Forwarded_For="172.17.0.1", **h), 403, h)
            self.assertEqual(asks("192.168.1.9:8780", X_Forwarded_Host="nas.lan"), 200, "a proxy at home")
            self.assertEqual(asks("192.168.1.9:8780", X_Forwarded_Host="old.example.com"), 421, "and one by a name nobody gave")
            for h in ({"Origin": "https://music.example.com"}, {"Referer": "https://music.example.com/x"}):  # a proxy that says nothing at all
                self.assertEqual(asks("192.168.1.9:8780", **h), 403, h)
            self.assertEqual(asks("192.168.1.9:8780", Origin="http://192.168.1.9:8780", Referer="http://192.168.1.9:8780/"), 200)
            self.assertEqual(asks("192.168.1.9:8780", Origin="null", Referer="http://[bad/"), 200, "no address at all")
            self.assertEqual(asks("8.8.8.8:8780"), 421, "a port that was opened once")
            two = "Host: 192.168.1.9\r\nHost: music.example.com"
            self.assertIn(b" 403 ", self.raw(f"GET /api/status HTTP/1.1\r\n{two}\r\n\r\n", self.home))
            with mock.patch.object(config, "ALLOWED_HOSTS", "other.example.com, music.example.com"):
                self.assertEqual((asks("other.example.com"), asks("music.example.com")), (200, 403))
            for host in ("nas.local:8780", "192.168.1.9:8780", "nas"):
                self.assertEqual(asks(host), 200, host)

    def test_a_request_with_broken_lines_is_refused(self):
        """At both ports, and whether outside has one of its own or not."""
        first = "GET /api/hello HTTP/1.1\r\n"
        broken = (
            first + "no header\r\nX-B: 1\r\n\r\n",
            first + "X-A: a\r\rb\r\nX-B: 1\r\n\r\n",
            first + "X-A: a\rX-B: 1\r\n\r\n",
            first + "X-A: a\n\nX-B: 1\r\n\r\n",
            first + "X-A: a\nX-B: 1\r\n\r\n",
            first + "X-A: a\r\n\n",
            first + "Content-Type: message/rfc822\r\nno header\r\nX-B: 1\r\n\r\n",
            first + "Content-Type: multipart/mixed; boundary=x\r\nno header\r\nX-B: 1\r\n\r\n",
            first + "Content-Type: message/external-body\r\n\r\n",
            first + " begins with a space\r\nX-B: 1\r\n\r\n",
            first + "X-A: cut off",
            "GET /api/hello HTTP/1.1\nX-B: 1\r\n\r\n",
            "GET /api/hello\rx HTTP/1.1\r\nX-B: 1\r\n\r\n",
            "GET /api/hello\r\n\r\n",
            "GET /api/hello HTTP/0.9\r\n\r\n",
            "GET\x1c/api/hello\r\n\r\n",
            "GET\x85/api/hello\r\n\r\n",
            "GET\r\n\r\n",
            "GET /api/hello x HTTP/1.1\r\n\r\n",
        )
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            for where in (self.home, self.door):
                for text in broken:
                    with self.subTest(text=text, door=where == self.door):
                        said = self.raw(text, where)
                        self.assertTrue(said.startswith(b"HTTP/1.0 400 "), said[:80])
                        self.assertNotIn(b'wax-player"', said)
        self.assertNotIn("Traceback", out.getvalue())
        self.assertNotIn(" an error", out.getvalue())
        for text in (
            first + "X-A: a\r\n\r\n",
            "GET /api/hello HTTP/1.0\nX-A: a\n\n",
            first + "X-A: a\r\n more of it\r\n\r\n",
            "GET /api/hello HTTP/1.0\r\n\r\n",
        ):
            for where in (self.home, self.door):
                self.assertIn(b" 200 ", self.raw(text, where)[:20], text)

    def test_headers_that_cannot_be_read_are_nobody_at_home(self):
        """Should one get so far after all."""
        read = email.parser.Parser(_class=http.client.HTTPMessage).parsestr
        self.assertFalse(access.from_outside(read("Host: 192.168.1.9\r\n\r\n")))
        for kind in ("", "Content-Type: message/rfc822\r\n", "Content-Type: multipart/mixed; boundary=x\r\n"):
            self.assertTrue(access.from_outside(read(f"Host: 192.168.1.9\r\n{kind}no header\r\nX-B: 1\r\n\r\n")), kind)

    def test_a_change_on_its_way_as_outside_gets_its_port_is_not_made(self):
        def late(h):
            self.addCleanup(setattr, access, "own_door", False)
            access.own_door = True
            return {}

        with mock.patch.object(Handler, "read_json", late), mock.patch.object(player.Player, "pause", side_effect=AssertionError("done")):
            self.assertEqual(self.ask(self.home, "POST", "/api/player/pause", "{}", Content_Type="application/json", **self.OUT)[0], 403)

    def _error(self, error: Exception) -> str:
        """What the log says when the server for outside fails on a connection."""
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            try:
                raise error
            except Exception:  # noqa: BLE001
                door.DoorServer.__new__(door.DoorServer).handle_error(None, ("203.0.113.9", 50123))
        return out.getvalue()

    def test_who_leaves_early_is_no_line_in_the_log(self):
        with mock.patch.object(door, "_errors", door._Lines("errors")):
            self.assertEqual(self._error(ConnectionResetError("gone")), "")

    def test_an_error_says_its_kind_and_place_and_nothing_of_who_asked(self):
        with mock.patch.object(door, "_errors", door._Lines("errors")):
            said = self._error(ValueError("203.0.113.9 sent key=hush"))
        self.assertRegex(said, r"\A  outside: an error, ValueError at test_door\.py:\d+ _error\n\Z")

    def test_so_too_when_a_real_request_fails(self):
        out = io.StringIO()

        def fails(h):
            raise ValueError(f"{h.client_address} {h.raw_requestline} {h.rfile.readline()}")

        with mock.patch.object(door, "_errors", door._Lines("errors")), mock.patch.object(door.DoorHandler, "parse_request", fails):
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
                with socket.create_connection(self.door, timeout=5) as s:
                    s.sendall(b"GET /auth/?key=hush HTTP/1.1\r\nX-Said: whisper\r\n\r\n")
                    with contextlib.suppress(ConnectionResetError):
                        self.assertEqual(s.recv(100), b"")
        said = out.getvalue()
        self.assertIn("outside: an error, ValueError at test_door.py", said)
        for theirs in ("127.0.0.1", "hush", "whisper", "/auth"):
            self.assertNotIn(theirs, said)

    def test_an_error_is_said_also_when_strangers_filled_the_log(self):
        with mock.patch.object(door._strangers, "one_more", return_value=False), mock.patch.object(door, "_errors", door._Lines("errors")):
            self.assertIn("an error, ValueError", self._error(ValueError("x")))

    def test_the_error_that_it_came_from_is_named_too(self):
        try:
            try:
                int("hush")
            except ValueError as e:
                raise KeyError("whisper") from e
        except KeyError as e:
            said = serverlog.what(e)
        self.assertRegex(said, r"\AKeyError at test_door\.py:\d+ \w+, after ValueError at test_door\.py:\d+\Z")

    def test_what_a_page_asked_for_and_failed_repeats_nothing(self):
        h = door.DoorHandler.__new__(door.DoorHandler)
        self.assertNotIn("hush", h._said_error(ValueError("hush")))

    def test_errors_do_not_fill_the_log(self):
        with mock.patch.object(door, "_errors", door._Lines("errors")), mock.patch.object(door.time, "monotonic", return_value=600.0):
            said = "".join(self._error(ValueError("again")) for _ in range(door.MOST_LINES + 20))
        self.assertEqual(said.count("an error"), door.MOST_LINES)

    def test_who_listened_at_home_from_outside_is_told_no_more(self):
        said = []

        def stream(look, write, every):
            said.append(look())
            with mock.patch.object(access, "own_door", True):
                try:
                    look()
                except player.NoPlace:
                    said.append("closed")
                    raise

        with mock.patch.object(events, "stream", stream), mock.patch.object(player.Player, "glance", lambda _: {}):
            self.assertEqual(self.ask(self.home, "GET", "/api/events", **self.OUT)[0], 200)
        self.assertEqual([set(s) if s != "closed" else s for s in said], [{"library_turn", "choices_turn", "labels_turn", "scan"}, "closed"])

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
        self.assertLess(text.index("door.start()"), text.index("httpd.serve_forever()"))
        self.assertLess(text.index("httpd.serve_forever()"), text.index("door.stop()"))


if __name__ == "__main__":
    unittest.main()
