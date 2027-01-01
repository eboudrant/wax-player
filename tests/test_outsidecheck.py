"""Where the address for outside leads (server/outsidecheck.py): this machine asks itself, by pretend proxies on localhost."""

import contextlib
import http.client
import http.server
import json
import random
import shutil
import socket
import ssl
import subprocess
import threading
import time
import unittest
from unittest import mock

import test_door

from server import config, door, outsidecheck, signin

NAME = "music.example.com"
OUT = {"X-Forwarded-For": "203.0.113.9"}


class Proxy(http.server.BaseHTTPRequestHandler):
    """Hands a request on, as a proxy that says who asked, or as one that says nothing and writes a name of the house."""

    to = None
    says: dict = {}
    status = 0

    def log_message(self, *_):
        pass

    def do_GET(self):
        self.server.asked.append((self.path, dict(self.headers)))
        if self.status:
            self.send_response(self.status)
            self.send_header("Location", self.server.elsewhere)
            self.send_header("Content-Length", "0")
            return self.end_headers()
        c = http.client.HTTPConnection(*self.to, timeout=5)
        c.request("GET", self.path, headers={"Host": self.headers["Host"], **self.says})
        r = c.getresponse()
        data = r.read()
        c.close()
        self.send_response(r.status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def nobodys_port() -> int:
    """Nobody listens there, nor will: the system gives ports from 32768 up by itself, so no other test gets it meanwhile."""
    while True:
        with socket.socket() as s, contextlib.suppress(OSError):
            s.bind(("127.0.0.1", port := random.randrange(20000, 32000)))  # noqa: S311
            return port


class OutsideCheckTest(test_door.Doors):
    def setUp(self):
        super().setUp()
        self.pin()
        people = [{"address": "kim@example.com", "profile": "main"}]
        signin._save(
            "google-signin.json",
            {"on": True, "by": signin.BY[True], "host": NAME, "client_id": "1.apps.googleusercontent.com", "client_secret": "x", "people": people},
        )
        self.nowhere = nobodys_port()
        for p in (
            mock.patch("builtins.print"),
            mock.patch.object(config, "HTTP_PORT", self.nowhere),
            mock.patch.object(outsidecheck, "HTTP", self.nowhere),
            mock.patch.object(outsidecheck, "_secured", lambda s, host, strict: s),
            mock.patch.object(outsidecheck, "_near", lambda here, there: False),
            mock.patch.object(outsidecheck, "_addresses", lambda host: ["127.0.0.1"]),
            mock.patch.object(outsidecheck, "LONGEST", 3),
            mock.patch.object(outsidecheck, "SECONDS", 1),
            mock.patch.object(signin.access, "own_door", True),
            mock.patch.object(signin.access, "own_name", NAME),
            mock.patch.object(door, "follow"),
        ):
            p.start()
            self.addCleanup(p.stop)
        self.addCleanup(outsidecheck.last.clear)
        self.addCleanup(outsidecheck._asked.clear)

    def proxy(self, to=None, says=None, status=0):
        httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), type("P", (Proxy,), {"to": to, "says": says or {}, "status": status}))
        httpd.asked, httpd.elsewhere = [], f"http://127.0.0.1:{self.door[1]}/"
        threading.Thread(target=httpd.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        return httpd

    def https(self, httpd):
        """With a certificate that nobody trusts."""
        files = [str(self.root / n) for n in ("key.pem", "cert.pem")]
        made = ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=x", "-keyout", files[0], "-out", files[1]]
        subprocess.run(made, check=True, capture_output=True)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(files[1], files[0])
        httpd.socket = context.wrap_socket(httpd.socket, server_side=True)
        return httpd

    def look(self, port, **more):
        with mock.patch.object(outsidecheck, "HTTPS", port), contextlib.ExitStack() as s:
            for name, value in more.items():
                s.enter_context(mock.patch.object(outsidecheck, name, value))
            return outsidecheck.look(NAME)

    def test_the_right_port_and_the_wrong_one(self):
        self.assertEqual(self.look(self.proxy(self.door).server_address[1])["found"], "outside")
        for says in ({}, OUT, {"Host": "192.168.1.9:8780"}):  # refused there, or answered as home by a proxy that says nothing
            port = self.proxy(self.home, says).server_address[1]
            found = self.look(port)
            self.assertEqual((found["found"], found["port"]), ("home", port), says)

    def test_a_door_that_was_opened_once(self):
        right = self.proxy(self.door).server_address[1]
        with mock.patch.object(config, "HTTP_PORT", self.home[1]):
            found = self.look(right)
            self.assertEqual((found["found"], found["port"]), ("home", self.home[1]), "the router opens home's port")
            self.assertEqual(self.look(right, _near=lambda here, there: True)["found"], "inside", "at home that port is open anyway")
        old = self.proxy(self.home).server_address[1]
        self.assertEqual(self.look(right, HTTP=old)["port"], old, "the same name without https")

    def test_what_could_not_be_checked_is_never_well(self):
        right, other = self.proxy(self.door).server_address[1], self.proxy(status=302)
        found = self.look(other.server_address[1])
        self.assertEqual((found["found"], found["status"]), ("other", 302), "it does not go where it is sent")
        self.assertEqual(self.look(self.nowhere)["found"], "nothing")
        self.assertEqual(self.look(right, _addresses=lambda host: [])["found"], "no_name")
        self.assertEqual(self.look(right, _addresses=lambda host: ["127.0.0.1", "::1"])["found"], "partly")
        self.assertEqual(self.look(right, _near=lambda here, there: True)["found"], "inside")

    def test_no_more_than_a_number_is_told(self):
        there = self.proxy(status=404)
        self.look(there.server_address[1])
        ((path, headers),) = there.asked
        self.assertRegex(path, r"^/api/hello\?check=[\w-]{32}$")
        self.assertEqual({k: v for k, v in headers.items() if k != "Host"}, {"User-Agent": "wax-player", "Connection": "close", "Accept-Encoding": "identity"})
        self.assertEqual(headers["Host"], NAME)
        self.assertEqual(outsidecheck._asked, {}, "nothing is waited for any more")

    def test_somebody_who_does_not_end_is_not_waited_for(self):
        with socket.create_server(("127.0.0.1", 0)) as silent:
            began = time.monotonic()
            self.assertEqual(self.look(silent.getsockname()[1], LONGEST=0.4)["found"], "other")
            self.assertEqual(self.look(self.nowhere, LONGEST=0.4, _addresses=lambda host: time.sleep(2) or ["127.0.0.1"])["found"], "no_name")
            self.assertLess(time.monotonic() - began, 1.8)

    @unittest.skipUnless(shutil.which("openssl"), "needs openssl")
    def test_a_certificate_that_no_browser_trusts(self):
        for to, found in ((self.door, "outside"), (self.home, "home")):
            there = self.https(self.proxy(to))
            said = self.look(there.server_address[1], _secured=SECURED, LONGEST=9)  # it asks twice, on a machine that may be busy
            self.assertEqual((said["found"], said["trusted"]), (found, found == "home"), "what matters more is said first")
            near = self.look(there.server_address[1], _secured=SECURED, _near=lambda here, address: True)
            self.assertEqual((near["found"], near["trusted"]), ("inside", False) if found == "outside" else ("home", True))

    def test_two_addresses(self):
        right, other, silent = self.proxy(self.door).server_address[1], self.proxy(status=404).server_address[1], self.nowhere
        ports = {"a": right, "b": right}

        def connect(address, port):
            return socket.create_connection(("127.0.0.1", ports[address] if port == 1 else port), timeout=1)

        def look(b, near=(), names=("a", "b")):
            ports["b"] = b
            return self.look(1, _connect=connect, _addresses=lambda host: list(names), _near=lambda here, there: there in near)["found"]

        self.assertEqual(look(right), "outside")
        self.assertEqual((look(other), look(silent)), ("other", "partly"))
        self.assertEqual(look(right, near=("b",)), "inside")
        bad = self.https(self.proxy(self.door)).server_address[1]
        ports["b"] = bad
        tls = lambda s, host, strict: SECURED(s, host, strict) if s.getpeername()[1] == bad else s  # noqa: E731
        said = self.look(1, _connect=connect, _addresses=lambda host: ["a", "b"], _secured=tls)
        self.assertEqual((said["found"], said["trusted"]), ("outside", False), "one of the two certificates")
        self.assertEqual(look(self.proxy(self.home).server_address[1]), "home")
        with mock.patch.object(outsidecheck, "MOST_ADDRESSES", 1):
            self.assertEqual(look(right), "partly", "one more was not asked")

    def test_somebody_else_at_the_number_of_home_s_port(self):
        with mock.patch.object(config, "HTTP_PORT", self.proxy(status=400).server_address[1]):  # it may lead home by a way of its own, such as https there
            found = self.look(self.proxy(self.door).server_address[1])
            self.assertEqual((found["found"], found["port"]), ("partly", config.HTTP_PORT))

    def test_a_way_that_was_still_being_looked_at(self):
        right, late = self.proxy(self.door).server_address[1], threading.Event()
        self.addCleanup(late.set)

        def connect(address, port):
            if port == config.HTTP_PORT:
                late.wait(5)
            return CONNECT(address, port)

        with mock.patch.object(outsidecheck, "HTTP", 1):
            self.assertEqual(self.look(right, _connect=connect, LONGEST=2)["found"], "partly")

    @unittest.skipUnless(shutil.which("openssl"), "needs openssl")
    def test_nothing_goes_on_after_it(self):
        """An answer that drips in, over https too."""
        there = self.https(self.proxy(self.door))
        stopped = threading.Event()
        self.addCleanup(stopped.set)

        def drip(h):
            with contextlib.suppress(OSError):
                while not stopped.wait(0.05):
                    h.wfile.write(b"HTTP/1.1 100 Continue\r\n\r\n")

        there.RequestHandlerClass.do_GET = drip
        self.look(there.server_address[1], _secured=SECURED, LONGEST=0.5)
        slow = lambda s, host, strict: time.sleep(0.6) or SECURED(s, host, strict)  # noqa: E731 - it is over before they have agreed on a key
        self.look(there.server_address[1], _secured=slow, LONGEST=0.3)
        until = time.monotonic() + 3
        while (left := [t for t in threading.enumerate() if t.name == "outside-check"]) and time.monotonic() < until:
            time.sleep(0.02)
        self.assertEqual(left, [])

    def test_near(self):
        for here, there, near in (
            ("192.168.1.9", "203.0.114.7", False),
            ("192.168.1.9", "192.168.1.20", True),
            ("100.64.0.3", "100.64.0.4", True),
            ("2600:1::5", "2600:1::9", True),
            ("2600:1::5", "2600:2::9", False),
            ("fe80::1%en0", "fe80::2%en0", True),
        ):
            self.assertEqual(NEAR(here, there), near, (here, there))

    def test_in_settings(self):
        def ask(method, path, body=None, **h):
            status, _, said = self.ask(self.home, method, path, body, Content_Type="application/json", **h)
            return status, json.loads(said)

        self.assertIsNone(ask("GET", "/api/outside")[1]["check"])
        with mock.patch.object(outsidecheck, "HTTPS", self.proxy(self.door).server_address[1]):
            status, said = ask("POST", "/api/outside/check", "{}")
            self.assertEqual((status, said["check"]["found"], said["check"]["host"]), (200, "outside", NAME))
            self.assertEqual(ask("POST", "/api/outside/check", "{}", X_Forwarded_For="203.0.113.9")[0], 403)
            with outsidecheck._one:
                self.assertEqual(ask("POST", "/api/outside/check", "{}")[0], 400, "one at a time")
        self.assertEqual(ask("GET", "/api/outside")[1]["check"]["found"], "outside")
        ask("POST", "/api/outside/address", '{"host": "new.example.com"}')
        self.assertIsNone(ask("GET", "/api/outside")[1]["check"], "that was another name")
        ask("POST", "/api/outside/switch", '{"on": false}')
        self.assertEqual(ask("POST", "/api/outside/check", "{}")[0], 400, "nobody is there")


SECURED, NEAR, CONNECT = outsidecheck._secured, outsidecheck._near, outsidecheck._connect


class NameTest(unittest.TestCase):
    def test_a_name_that_nobody_knows_has_no_address(self):
        for fault in (OSError("no such host"), UnicodeError("label too long")):
            with mock.patch.object(outsidecheck.socket, "getaddrinfo", side_effect=fault):
                self.assertEqual(outsidecheck._addresses("nowhere.invalid"), [])
                self.assertEqual(outsidecheck.look("nowhere.invalid")["found"], "no_name")

    def test_each_address_once(self):
        found = [(0, 0, 0, "", ("192.0.2.1", 443)), (0, 0, 0, "", ("192.0.2.2", 443)), (0, 0, 0, "", ("192.0.2.1", 443))]
        with mock.patch.object(outsidecheck.socket, "getaddrinfo", return_value=found):
            self.assertEqual(outsidecheck._addresses("a.invalid"), ["192.0.2.1", "192.0.2.2"])

    def test_without_https_nothing_is_checked(self):
        with mock.patch.object(outsidecheck, "ssl", None), self.assertRaisesRegex(outsidecheck.Busy, "no https"):
            outsidecheck.look("a.invalid")

    def test_a_way_that_was_stopped_asks_nothing(self):
        way = outsidecheck._Way("a.invalid", "192.0.2.1", 443)
        way.stop()
        with mock.patch.object(outsidecheck, "_connect") as connect:
            way.go()
        connect.assert_not_called()
        self.assertFalse(way.done)

    def test_a_way_stopped_while_it_connects_sends_no_request(self):
        way = outsidecheck._Way("a.invalid", "192.0.2.1", 80)
        s = mock.MagicMock()
        s.getsockname.return_value = ("192.168.1.2", 5)

        def connect(address, port):
            way._stopped = True
            return s

        with mock.patch.object(outsidecheck, "_connect", connect), mock.patch.object(http.client.HTTPConnection, "request") as request:
            way.go()
        request.assert_not_called()
        self.assertTrue(way.answered)
        s.close.assert_called()


if __name__ == "__main__":
    unittest.main()
