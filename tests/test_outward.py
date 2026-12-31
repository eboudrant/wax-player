"""The one way out to an address that somebody typed or a feed named (server/outward.py), against a pretend internet on this machine."""

import contextlib
import gzip
import http.client
import http.server
import re
import select
import shutil
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import traceback
import unittest
from pathlib import Path
from unittest import mock

from server import outward
from server.outward import EPISODE, FEED, PAGE, Refused

PUBLIC = "93.184.216.34"
SERVER = Path(outward.__file__).parent
DIAL, CONNECT, OURSELVES = outward._dial, outward._connect, outward._is_ourselves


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
class Internet(unittest.TestCase):
    """A pretend one, for server/outward.py: names, a certificate, and a server that says what a test has it say."""

    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        key, cert, names = (str(Path(cls.dir.name, n)) for n in ("key.pem", "cert.pem", "names.cnf"))
        Path(names).write_text(
            "[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=pretend\n[ext]\nsubjectAltName=DNS:pod.example,DNS:files.example\n"
        )
        made = ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-config", names, "-keyout", key, "-out", cert]
        subprocess.run(made, check=True, capture_output=True)
        cls.trusts_file = cert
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
        super().setUp()
        self.server.asked, self.server.answers = [], {}
        self.names = {"pod.example": [PUBLIC], "files.example": ["93.184.216.35"], "other.example": [PUBLIC]}
        self.looked_up, self.dialled, self.lines = [], [], []

        def look_up(host):
            self.looked_up.append(host)
            got = self.names.get(host, [])
            return got.pop(0) if got and isinstance(got[0], list) else got

        def dial(ip, seconds):
            self.dialled.append(ip)
            return socket.create_connection(self.server.server_address, timeout=seconds)

        def connect(host, until):
            self.lines.append(CONNECT(host, until))
            return self.lines[-1]

        self.dial = dial
        self.addCleanup(lambda: self.assertEqual([x.fileno() for x in self.lines], [-1] * len(self.lines), "a line stayed open"))
        for name, put in (("_connect", connect), ("_look_up", look_up), ("_dial", dial), ("_is_ourselves", lambda sock: False), ("_tls", lambda: self.trusts)):
            p = mock.patch.object(outward, name, put)
            p.start()
            self.addCleanup(p.stop)


class Fetching(Internet):
    def refused(self, address, why, kind=FEED, headers=None):
        with self.assertRaises(Refused) as e:
            outward.fetch(address, kind, headers)
        self.assertEqual(e.exception.why, why, address if len(address) < 200 else "")
        for said in (str(e.exception), repr(e.exception), "".join(traceback.format_exception(e.exception))):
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
            "https://pod.example/\ud800x",
            "https://pod.example/?\ud800x",
            "https://\ud800.example/",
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

    def test_the_line_goes_to_443_and_none_is_opened_unseen(self):
        with mock.patch.object(outward.socket, "create_connection") as made:
            DIAL(PUBLIC, 5)
        self.assertEqual(made.call_args.args, ((PUBLIC, 443),))
        with self.assertRaises(http.client.NotConnected):
            outward._Connection("pod.example").request("GET", "/")
        with self.assertRaises(Refused):
            outward._Connection("pod.example").connect()

    def test_a_line_to_ourselves_is_closed(self):
        made = []
        with (
            mock.patch.object(outward, "_dial", lambda *a: made.append(self.dial(*a)) or made[-1]),
            mock.patch.object(outward, "_is_ourselves", lambda s: True),
        ):
            self.refused("https://pod.example/feed", "nothing")
        self.assertEqual([s.fileno() for s in made], [-1])

    def test_a_greeting_that_never_ends(self):
        with (
            socket.create_server(("127.0.0.1", 0)) as silent,
            mock.patch.object(outward, "_dial", lambda ip, s: socket.create_connection(silent.getsockname(), s)),
        ):
            began = time.monotonic()
            self.refused("https://pod.example/feed", "slow", outward.dataclasses.replace(FEED, seconds=0.4))
            self.assertLess(time.monotonic() - began, 3)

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

    def test_nothing_new(self):
        for status, more in ((304, {}), (304, {"Content_Encoding": "gzip"}), (304, {"Transfer_Encoding": "chunked"}), (416, {"Content_Encoding": "gzip"})):
            self.answers("/feed", status, **more)
            quick = outward.dataclasses.replace(FEED, seconds=2)
            got, _, body = outward.fetch("https://pod.example/feed", quick, {"If-None-Match": '"1"', "If-Modified-Since": None})
            self.assertEqual((got, body), (status, b""))
            self.assertNotIn("If-Modified-Since", self.server.asked[-1][2])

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

    def test_packed_and_empty_or_with_more_behind_it(self):
        self.answers("/feed", body=b"", Content_Encoding="gzip")
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[2], b"")
        one, two = gzip.compress(b"one"), gzip.compress(b"two")

        def apart(length):
            def answer(h):
                h.say(body=one, length=length, Content_Encoding="gzip")
                time.sleep(0.2)
                h.wfile.write(two)
                h.close_connection = True

            return answer

        self.server.answers["/feed"] = apart(len(one + two))  # they come one after the other
        self.refused("https://pod.example/feed", "answer")
        self.answers("/feed", body=one + two, Content_Encoding="gzip")  # or together
        self.refused("https://pod.example/feed", "answer")

        def short(h):
            h.say(body=one, length=len(one) + 9, Content_Encoding="gzip")
            h.close_connection = True

        self.server.answers["/feed"] = short
        self.refused("https://pod.example/feed", "broken")

    def test_what_comes_packed_is_counted_too(self):
        def endless_name(h):  # the head of a gzip file names it, as long as it likes
            h.send_response(200)
            h.send_header("Content-Encoding", "gzip")
            h.send_header("Connection", "close")
            h.end_headers()
            h.wfile.write(b"\x1f\x8b\x08\x08" + bytes(6))
            while True:
                h.wfile.write(b"a" * 100_000)

        self.server.answers["/feed"] = endless_name
        self.refused("https://pod.example/feed", "big", PAGE)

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

    def test_bytes_beside_the_episode_do_not_hold_it(self):
        def beside(h):  # lines after the last piece, each in time
            h.wfile.write(b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n0\r\n")
            for _ in range(100):
                h.wfile.write(b"X: 1\r\n")
                time.sleep(0.05)

        self.server.answers["/1.mp3"] = beside
        began = time.monotonic()
        with mock.patch.object(outward, "SILENCE", 0.5):
            self.refused("https://pod.example/1.mp3", "slow", EPISODE)
        self.assertLess(time.monotonic() - began, 3)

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


class ByOtherMeans(Fetching):
    """All of the above once more, with the lines made by another program (lines_by): the same rules, whoever makes them."""

    def setUp(self):
        super().setUp()
        self.made = []

        def make(ip, name, seconds):
            self.made.append((ip, name))
            there = ssl.create_default_context(cafile=self.trusts_file).wrap_socket(self.make_dial(ip, seconds), server_hostname=name)
            there.setblocking(False)
            ours, theirs = socket.socketpair()

            def carry():  # one thread for both ways: two on one secured line wait for each other
                with there, theirs, contextlib.suppress(OSError):
                    while True:
                        ready = [there] if there.pending() else select.select([there, theirs], [], [], 30)[0]
                        for s in ready:
                            try:
                                data = s.recv(65536)
                            except ssl.SSLWantReadError:
                                continue
                            if not data:
                                return
                            (theirs if s is there else there).sendall(data)
                        if not ready:
                            return

            threading.Thread(target=carry, daemon=True).start()
            return ours

        self.make_dial = self.dial
        self.by(make)

    def by(self, make):
        p = mock.patch.object(outward, "_make", None)
        p.start()
        self.addCleanup(p.stop)
        outward.lines_by(make)

    def test_there_is_only_ever_one_way(self):
        with self.assertRaises(RuntimeError):  # once
            outward.lines_by(lambda *_: None)
        with mock.patch.multiple(outward, ssl=None, _make=None):  # none: nothing is called at all
            self.refused("https://pod.example/feed", "nothing")
        self.assertEqual((self.made, self.dialled), ([], []))

    def test_to_the_address_that_was_looked_at(self):
        self.answers("/feed", 302, Location="//files.example/new")
        self.answers("/new", body=b"x")
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[2], b"x")
        self.assertEqual(self.made, [(PUBLIC, "pod.example"), ("93.184.216.35", "files.example")])

    def test_a_line_to_ourselves_is_closed(self):  # none is made, as it is asked before
        with mock.patch.object(outward, "_is_our_own", lambda ip: True):
            self.refused("https://pod.example/feed", "nothing")
        self.assertEqual(self.made, [])

    def test_not_to_ourselves(self):
        with mock.patch.object(outward, "_is_ourselves", OURSELVES):
            self.assertTrue(outward._is_our_own("127.0.0.1"))

    def test_a_greeting_that_never_ends(self):
        held = []

        def silent(ip, name, seconds):
            ours, theirs = socket.socketpair()
            held.append(theirs)
            self.addCleanup(theirs.close)
            return ours

        self.by(silent)
        self.refused("https://pod.example/feed", "slow", outward.dataclasses.replace(FEED, seconds=0.4))

    def test_the_next_address_is_tried(self):
        self.names["pod.example"] = ["93.184.216.99", PUBLIC]
        self.answers("/feed", body=b"x")
        make = outward._make

        def second(ip, name, seconds):
            if ip != PUBLIC:
                raise OSError("not there")
            return make(ip, name, seconds)

        self.by(second)
        self.assertEqual(outward.fetch("https://pod.example/feed", FEED)[2], b"x")

    def test_a_secured_socket_is_not_taken_bare(self):
        made = self.trusts.wrap_socket(socket.socket(), server_hostname="pod.example", do_handshake_on_connect=False)
        self.by(lambda *_: made)
        self.refused("https://pod.example/feed", "nothing")
        self.assertEqual(made.fileno(), -1)

    def test_one_that_cannot_be_made(self):
        def none(ip, name, seconds):
            raise ValueError("https://pod.example is not reached")

        self.by(none)
        self.refused("https://pod.example/feed", "nothing")


class OnlyWay(unittest.TestCase):
    def test_nothing_in_the_server_makes_lines_by_other_means(self):
        for f in [SERVER.parent / "server.py", *SERVER.rglob("*.py")]:
            said = re.findall(r"lines_by\(", f.read_text())
            self.assertEqual(len(said), 1 if f.name == "outward.py" else 0, f.name)

    def test_nothing_turns_a_check_off(self):
        text = (SERVER / "outward.py").read_text()
        self.assertIsNone(re.search(r"environ|getenv|config\.|settings|check_hostname|CERT_NONE|_create_unverified", text))

    def test_no_second_way_for_podcasts(self):
        way = re.compile(r"urlopen|http\.client|urllib\.request|socket|http_json|subprocess|ffmpeg|ffprobe|fetch_image|covers\.choose")
        self.assertRegex((SERVER / "metadata.py").read_text(), way)  # it would be seen
        for f in SERVER.glob("podcast*.py"):
            self.assertNotRegex(f.read_text(), way, f.name)
        # the outline of an episode runs ffmpeg, on a file of ours only: tests/test_episodewave.py
        reads = re.compile(r"urlopen|http\.client|urllib|socket|http_json|ffprobe|fetch_image|shell=")
        self.assertNotRegex((SERVER / "episodewave.py").read_text(), reads)

    def test_a_certificate_is_asked_for(self):
        context = outward._tls()
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)


if __name__ == "__main__":
    unittest.main()
