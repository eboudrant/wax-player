"""How the services on the internet are asked (server/fetching.py): a pretend one at 127.0.0.1, and nothing leaves this computer."""

import http.server
import io
import json
import ssl
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

from server import covers, fetching, gdrive, metadata

SERVER = Path(fetching.__file__).parent


class Pretend(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):  # noqa: N802
        self.server.asked.append((self.path, self.headers.get("Authorization")))
        self.wfile.write(self.server.says[self.path])

    do_PUT = do_POST = do_GET  # noqa: N815


def leads_to(where: str) -> bytes:
    return f"HTTP/1.0 302 Found\r\nLocation: {where}\r\n\r\n".encode()


class FetchingTest(unittest.TestCase):
    def setUp(self):
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Pretend)
        self.server.asked, self.server.says = [], {"/there": b"HTTP/1.0 200 OK\r\n\r\n{}"}
        threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.base = f"http://127.0.0.1:{self.server.server_port}"

    def ask(self, says: bytes, **how):
        self.server.says["/"] = says
        self.server.asked.clear()
        return fetching.ask(urllib.request.Request(f"{self.base}/"), timeout=5, **how)

    def asked(self):
        return [path for path, _ in self.server.asked]

    def test_where_it_leads_is_looked_at_before_it_is_asked(self):
        for where in (f"{self.base}/there", "http://example.com/", "https://example.com/", "//192.168.1.1/", "https://archive.org.example.com/"):
            with self.subTest(where=where), self.assertRaises(fetching.Broken):
                self.ask(leads_to(where), hosts=("archive.org", "127.0.0.1"))
            self.assertEqual(self.asked(), ["/"])

    def test_a_good_step_is_taken(self):
        steps = fetching._Steps(("archive.org",), True)
        step = steps.redirect_request(urllib.request.Request("https://archive.org/a"), mock.Mock(), 302, "", {}, "https://ia1.us.archive.org/b")
        self.assertEqual(step.full_url, "https://ia1.us.archive.org/b")

    def test_with_a_token_it_follows_nowhere(self):
        with self.assertRaises(urllib.error.HTTPError) as e:
            self.ask(leads_to(f"{self.base}/there"), follow=False)
        self.assertEqual((e.exception.code, self.asked()), (302, ["/"]))
        self.server.says["/"] = leads_to(f"{self.base}/there")
        self.server.asked.clear()
        self.assertEqual(gdrive._request("GET", f"{self.base}/", headers={"Authorization": "Bearer x"})[0], 302)
        self.assertEqual(self.server.asked, [("/", "Bearer x")])

    def test_certificates_are_asked_for_and_read_once(self):
        context = fetching._tls()
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
        self.assertIs(fetching._tls(), fetching._tls())
        with mock.patch.object(fetching, "ssl", None):  # a Python without it still asks the pretend one
            self.assertEqual(self.ask(b"HTTP/1.0 200 OK\r\n\r\n{}")[2], b"{}")

    def test_only_https(self):
        for url in ("http://example.com/", "file:///etc/hosts", "ftp://example.com/", "https:///x", "http://127.0.0.1.example.com/"):
            with self.subTest(url=url), mock.patch.object(fetching, "_open", side_effect=AssertionError("asked")), self.assertRaises(fetching.Broken):
                fetching.ask(urllib.request.Request(url))

    def test_an_answer_has_an_end(self):
        head = b"HTTP/1.0 200 OK\r\n\r\n"
        self.assertEqual(self.ask(head + b"x" * 100, most=100)[2], b"x" * 100)
        with self.assertRaises(fetching.TooLong):
            self.ask(head + b"x" * 101, most=100)
        self.server.says["/"] = head + b"x" * (fetching.MOST + 1)
        with self.assertRaisesRegex(gdrive.DriveError, "more than it should"):
            gdrive._request("GET", f"{self.base}/")

    def test_an_answer_goes_into_a_file(self):
        head = b"HTTP/1.0 200 OK\r\nContent-Length: 700000\r\n\r\n"
        out = io.BytesIO()
        self.assertEqual(self.ask(head + b"x" * 700_000, to=out)[2], b"")
        self.assertEqual(out.getvalue(), b"x" * 700_000)
        with self.assertRaises(fetching.TooLong):
            self.ask(head + b"x" * 700_000, most=699_999, to=io.BytesIO())
        with self.assertRaises(fetching.Broken):
            self.ask(head + b"x" * 600_000, to=io.BytesIO())

    def test_what_goes_wrong_is_an_oserror(self):
        for says in (b"what?\r\n\r\n", b"HTTP/1.0 200 OK\r\nContent-Length: 900\r\n\r\n{"):
            with self.subTest(says=says), self.assertRaises(OSError):
                self.ask(says)
        with self.assertRaises(ValueError):
            fetching.parsed(b"[" * 100_000)
        with mock.patch.object(fetching.json, "loads", side_effect=RecursionError), self.assertRaises(ValueError):  # how many it takes depends on the Python
            fetching.parsed(b"[]")

    def test_an_answer_that_says_no_brings_its_words_and_is_closed(self):
        with self.assertRaises(urllib.error.HTTPError) as e:
            self.ask(b"HTTP/1.0 400 No\r\n\r\n" + json.dumps({"error": "x"}).encode())
        self.assertEqual(e.exception.body, b'{"error": "x"}')
        self.assertTrue(e.exception.closed)

    def test_a_cover_from_a_host_that_leads_home(self):
        """The pretend one is taken for the shop: its answer leads to an address at home, which nobody asks."""
        real = fetching._open
        self.server.says["/"] = leads_to(f"{self.base}/there")

        def opened(req, *how):
            return real(urllib.request.Request(f"{self.base}/"), *how)

        with mock.patch.object(fetching, "_open", opened):
            with self.assertRaises(covers.CoverError):
                covers.fetch_image("https://example.com/a.jpg")
            self.assertEqual(self.asked(), [])
            with self.assertRaises(covers.CoverError):
                covers.fetch_image("https://coverartarchive.org/a.jpg")
        self.assertEqual(self.asked(), ["/"])

    def test_the_services_of_the_library(self):
        for url in (metadata.MB, "https://www.wikidata.org/x", "https://fr.wikipedia.org/x", "https://itunes.apple.com/x", "https://api.deezer.com/x"):
            self.assertTrue(fetching.allowed(url, metadata.HOSTS), url)

    def test_nobody_goes_another_way(self):
        """urlopen follows wherever it is led: only what asks a device at home, or has a check of its own, may have it."""
        found = {f.name for f in SERVER.rglob("*.py") if "urlopen(" in f.read_text() or "build_opener(" in f.read_text()}
        self.assertEqual(found, {"fetching.py", "handler.py", "otherserver.py", "device.py"})


if __name__ == "__main__":
    unittest.main()
