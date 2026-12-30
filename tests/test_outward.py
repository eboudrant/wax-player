"""The one way out to an address that somebody typed or a feed named (server/outward.py), against a pretend internet on this machine."""

import gzip
import http.server
import re
import shutil
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from server import outward
from server.outward import EPISODE, FEED, PAGE, Refused

PUBLIC = "93.184.216.34"
SERVER = Path(outward.__file__).parent


class Pretend(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def do_GET(self):  # noqa: N802
        self.server.asked.append((self.headers["Host"], self.path, dict(self.headers)))
        self.server.answers[self.path.split("?")[0]](self)

    def say(self, status=200, body=b"", length=None, **headers):
        self.send_response(status)
        for k, v in headers.items():
            self.send_header(k.replace("_", "-"), v)
        self.send_header("Content-Length", str(len(body) if length is None else length))
        self.end_headers()
        self.wfile.write(body)


class Quiet(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, *_):
        pass  # a test hung up


@unittest.skipUnless(shutil.which("openssl"), "needs openssl")
class Fetching(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        key, cert, names = (str(Path(cls.dir.name, n)) for n in ("key.pem", "cert.pem", "names.cnf"))
        Path(names).write_text(
            "[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=pretend\n[ext]\nsubjectAltName=DNS:pod.example,DNS:files.example\n"
        )
        made = ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-config", names, "-keyout", key, "-out", cert]
        subprocess.run(made, check=True, capture_output=True)
        cls.trusts = ssl.create_default_context(cafile=cert)
        cls.trusts.sslsocket_class = outward._Timed
        cls.server = Quiet(("127.0.0.1", 0), Pretend)
        shows = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        shows.load_cert_chain(cert, key)
        cls.server.socket = shows.wrap_socket(cls.server.socket, server_side=True, do_handshake_on_connect=False)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.dir.cleanup()

    def setUp(self):
        self.server.asked, self.server.answers = [], {}
        self.names = {"pod.example": [PUBLIC], "files.example": ["93.184.216.35"], "other.example": [PUBLIC]}
        self.looked_up, self.dialled = [], []

        def look_up(host):
            self.looked_up.append(host)
            got = self.names.get(host, [])
            return got.pop(0) if got and isinstance(got[0], list) else got

        def dial(ip, seconds):
            self.dialled.append(ip)
            return socket.create_connection(self.server.server_address, timeout=seconds)

        self.dial = dial
        for name, put in (("_look_up", look_up), ("_dial", dial), ("_is_ourselves", lambda sock: False), ("_tls", lambda: self.trusts)):
            p = mock.patch.object(outward, name, put)
            p.start()
            self.addCleanup(p.stop)

    def refused(self, address, why, kind=FEED, headers=None):
        with self.assertRaises(Refused) as e:
            outward.fetch(address, kind, headers)
        self.assertEqual(e.exception.why, why, address if len(address) < 200 else "")
        for said in (str(e.exception), repr(e.exception), repr(e.exception.__cause__)):
            self.assertNotIn("example", said)
        return e.exception

    def answers(self, path, *args, **kwargs):
        self.server.answers[path] = lambda h: h.say(*args, **kwargs)

    # ── where it goes ──

    def test_a_feed(self):
        self.answers("/feed", body=b"<rss/>", ETag='"1"')
        status, headers, body = outward.fetch("https://pod.example/feed?key=1#there", FEED, {"If-None-Match": '"0"'})
        self.assertEqual((status, headers["ETag"], body), (200, '"1"', b"<rss/>"))
        host, path, sent = self.server.asked[0]
        self.assertEqual((host, path, self.dialled), ("pod.example", "/feed?key=1", [PUBLIC]))
        self.assertEqual(set(sent), {"Host", "User-Agent", "Accept-Encoding", "If-None-Match"})  # nothing else of ours

    def test_addresses_that_are_none(self):
        for address in (
            "",
            "pod.example/feed",
            "ftp://pod.example/",
            "file:///etc/passwd",
            "https://me:word@pod.example/",
            "https://pod.example@files.example/",
            "https://pod.example:8780/",
            "https://pod.example:80/",
            "https://pod.example:99999/",
            "https://pod.example\\@files.example/",
            "https://pod.example/a b",
            "https://pod.example/\r\nX: 1",
            "https://pod.example/\t",
            "https://nas/",
            "https://localhost/",
            "https://pod..example/",
            "https://[::1]/",
            "https://[::ffff:10.0.0.1]/",
            "https://[fd00::1]/",
            "https://127.0.0.1/",
            "https://127.1/",
            "https://2130706433/",
            "https://0x7f000001/",
            "https://0x7f.1/",
            "https://0177.0.0.1/",
            "https://93.184.216.34/",
            "https://127。0。0。1/",
            "https://pod.example/" + "a" * 2000,
        ):
            self.refused(address, "address")
        self.assertEqual((self.looked_up, self.dialled), ([], []))

    def test_an_address_at_home_is_never_called(self):
        for ip in (
            "127.0.0.1",
            "0.0.0.0",
            "10.0.0.8",
            "172.16.3.4",
            "192.168.1.1",
            "169.254.169.254",
            "100.64.0.9",
            "224.0.0.251",
            "255.255.255.255",
            "240.0.0.1",
            "::1",
        ):
            self.names["pod.example"] = [ip]
            self.refused("https://pod.example/feed", "nothing")
            self.names["pod.example"] = [PUBLIC, ip]  # one good, one at home
            self.refused("https://pod.example/feed", "nothing")
        self.refused("https://nobody.example/", "nothing")  # the same words
        self.assertEqual(self.dialled, [])

    def test_only_ipv4_is_looked_up(self):
        with mock.patch.object(outward.socket, "getaddrinfo", return_value=[(2, 1, 6, "", (PUBLIC, 443))]) as asked:
            mock.patch.stopall()
            self.assertEqual(outward._look_up("pod.example"), [PUBLIC])
        self.assertEqual(asked.call_args.args, ("pod.example", 443, socket.AF_INET, socket.SOCK_STREAM))

    def test_a_name_that_answers_otherwise_the_second_time(self):
        self.names["pod.example"] = [[PUBLIC], ["192.168.1.1"]]
        self.answers("/feed", body=b"x")
        outward.fetch("https://pod.example/feed", FEED)
        self.assertEqual((self.looked_up, self.dialled), (["pod.example"], [PUBLIC]))  # looked up once, and that one is called
        self.refused("https://pod.example/feed", "nothing")

    def test_the_other_side_has_to_be_who_the_name_says(self):
        self.answers("/feed", body=b"x")
        self.refused("https://other.example/feed", "nothing")
        self.assertEqual(self.server.asked, [])

    def test_http_is_asked_by_https(self):
        self.answers("/feed", body=b"x")
        self.assertEqual(outward.fetch("http://pod.example/feed", FEED)[2], b"x")
        self.assertEqual(outward.fetch("http://pod.example:80/feed", FEED)[2], b"x")

    def test_not_to_ourselves(self):
        with mock.patch.object(outward.signin, "host", lambda: "pod.example"):
            self.refused("https://POD.example./feed", "nothing")
        self.assertEqual(self.looked_up, [])
        mock.patch.stopall()
        with socket.create_server(("127.0.0.1", 0)) as there, socket.create_connection(there.getsockname()) as sock:
            self.assertTrue(outward._is_ourselves(sock))
        with (
            mock.patch.multiple(outward, _look_up=lambda host: [PUBLIC], _dial=self.dial, _tls=lambda: self.trusts),
            mock.patch.object(outward.signin, "host", lambda: ""),
        ):
            self.refused("https://pod.example/feed", "nothing")

    def test_accents_in_an_address(self):
        self.answers("/%C3%A9t%C3%A9", body=b"x")
        self.assertEqual(outward.fetch("https://pod.example/été", FEED)[2], b"x")
        self.names["xn--t-9fab.example"] = ["10.0.0.1"]
        self.refused("https://été.example/", "nothing")
        self.assertEqual(self.looked_up[-1], "xn--t-9fab.example")

    # ── redirects ──

    def test_a_redirect_to_another_name(self):
        self.answers("/feed", 302, Location="//files.example/new")
        self.answers("/new", 307, Location="last?a=1")
        self.answers("/last", body=b"x")
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[2], b"x")
        self.assertEqual([a[:2] for a in self.server.asked], [("pod.example", "/feed"), ("files.example", "/new"), ("files.example", "/last?a=1")])

    def test_each_redirect_is_looked_at_anew(self):
        self.names["home.example"] = ["192.168.1.1"]
        for to, why in (
            ("https://home.example/", "nothing"),
            ("https://192.168.1.1/", "address"),
            ("https://[::1]/", "address"),
            ("https://pod.example:8780/", "address"),
            ("file:///etc/passwd", "address"),
            ("https://pod.example/a b", "address"),
            ("", "answer"),
            ("/feed", "answer"),  # round and round
        ):
            self.answers("/feed", 301, Location=to)
            self.server.asked.clear()
            self.refused("https://pod.example/feed", why)
        self.assertEqual(len(self.server.asked), outward.REDIRECTS + 1)
        self.assertEqual(set(self.dialled), {PUBLIC})

    def test_a_redirect_to_http_goes_by_https(self):
        self.answers("/feed", 301, Location="http://files.example/new")
        self.answers("/new", body=b"x")
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[2], b"x")

    # ── what comes back ──

    def test_answers_that_are_none(self):
        for status, why in ((404, "gone"), (410, "gone"), (403, "answer"), (500, "answer"), (204, "answer")):
            self.answers("/feed", status, body=b"" if status == 204 else b"their words")
            self.refused("https://pod.example/feed", why)
        self.answers("/feed", 304)
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[0], 304)

    def test_packed(self):
        self.answers("/feed", body=gzip.compress(b"<rss/>" * 50_000), Content_Encoding="gzip")
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[2], b"<rss/>" * 50_000)
        self.refused("https://pod.example/feed", "answer", EPISODE)
        for body in (gzip.compress(b"a") + b"more", b"no gzip"):
            self.answers("/feed", body=body, Content_Encoding="gzip")
            self.refused("https://pod.example/feed", "answer")
        self.answers("/feed", body=gzip.compress(b"abc" * 1000)[:-9], Content_Encoding="gzip")
        self.refused("https://pod.example/feed", "broken")
        self.answers("/feed", body=b"x", Content_Encoding="br")
        self.refused("https://pod.example/feed", "answer")

    def test_too_large(self):
        self.answers("/said", body=b"", length=PAGE.most + 1)
        self.answers("/packed", body=gzip.compress(bytes(200_000_000), 9), Content_Encoding="gzip")  # 200 KB that become 200 MB
        for path in ("/said", "/packed"):
            self.refused(f"https://pod.example{path}", "big", PAGE)

        def on_and_on(h):
            h.send_response(200)
            h.send_header("Connection", "close")
            h.end_headers()
            while True:
                h.wfile.write(bytes(100_000))

        self.server.answers["/endless"] = on_and_on
        self.refused("https://pod.example/endless", "big", PAGE)

    def test_it_breaks_off(self):
        def short(h):
            h.say(body=b"half", length=100)
            h.close_connection = True

        self.server.answers["/feed"] = short
        self.refused("https://pod.example/feed", "broken")

    def test_a_byte_now_and_then(self):
        def drip(before):
            def answer(h):
                h.wfile.write(b"HTTP/1.1 200 OK\r\nX: ")
                if not before:
                    h.wfile.write(b"1\r\n\r\n")
                for _ in range(100):
                    h.wfile.write(b"a")
                    time.sleep(0.05)

            return answer

        for before in (True, False):  # in the headers, in the body
            self.server.answers["/feed"] = drip(before)
            began = time.monotonic()
            self.refused("https://pod.example/feed", "slow", outward.dataclasses.replace(FEED, seconds=0.6))
            self.assertLess(time.monotonic() - began, 3)

    def test_a_lookup_that_never_ends(self):
        with mock.patch.object(outward, "_look_up", lambda host: time.sleep(5)):
            self.refused("https://pod.example/feed", "slow", outward.dataclasses.replace(FEED, seconds=0.3))

    def test_an_episode_may_take_long_but_not_be_silent(self):
        def slowly(h):
            h.say(206, b"", 30, Content_Range="bytes 5-34/40")
            for _ in range(10):
                h.wfile.write(b"abc")
                time.sleep(0.1)

        self.server.answers["/1.mp3"] = slowly
        quick = outward.dataclasses.replace(EPISODE, seconds=0.5)
        with outward.open("https://pod.example/1.mp3", quick, {"Range": "bytes=5-"}) as answer:
            self.assertEqual((answer.status, answer.headers["Content-Range"]), (206, "bytes 5-34/40"))
            self.assertEqual(b"".join(iter(answer.read, b"")), b"abc" * 10)
        self.assertEqual(self.server.asked[0][2]["Range"], "bytes=5-")
        self.server.answers["/1.mp3"] = lambda h: (h.say(length=10), time.sleep(2))
        with mock.patch.object(outward, "SILENCE", 0.3), outward.open("https://pod.example/1.mp3", EPISODE) as answer:
            with self.assertRaises(Refused) as e:
                answer.read()
            self.assertEqual(e.exception.why, "slow")

    def test_so_many_at_once(self):
        self.answers("/1.mp3", body=b"x")
        held = [outward.open("https://pod.example/1.mp3", EPISODE) for _ in range(4)]
        self.refused("https://pod.example/1.mp3", "busy", EPISODE)
        held.pop().close()
        self.assertEqual(outward.fetch("https://pod.example/1.mp3", EPISODE)[2], b"x")
        for a in held:
            a.close()
            a.close()  # once is enough
        for _ in range(9):  # one that failed gives its place back
            self.refused("https://pod.example:1/", "address", EPISODE)
            self.refused("https://nobody.example/", "nothing", EPISODE)


class OnlyWay(unittest.TestCase):
    def test_nothing_turns_a_check_off(self):
        text = (SERVER / "outward.py").read_text()
        self.assertIsNone(re.search(r"environ|getenv|config\.|settings|check_hostname|CERT_NONE|_create_unverified", text))

    def test_no_second_way_for_podcasts(self):
        for f in SERVER.glob("podcast*.py"):
            self.assertIsNone(re.search(r"urlopen|http\.client|urllib\.request|create_connection|http_json|subprocess", f.read_text()), f.name)

    def test_a_certificate_is_asked_for(self):
        context = outward._tls()
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)


if __name__ == "__main__":
    unittest.main()
