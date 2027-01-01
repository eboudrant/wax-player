"""The cover of what a device plays from another source: who is asked for it, and who is not."""

import http.server
import threading
import unittest
import urllib.error
import urllib.request
from unittest import mock

from server import config, handler, outward, player
from server.upnp import ssdp

PNG = b"\x89PNG\r\n\x1a\n" + bytes(40)


class DeviceArtTest(unittest.TestCase):
    def setUp(self):
        says, asked = {}, []

        class Device(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                asked.append(self.path)
                status, headers, data = says.get(self.path, (404, {}, b""))
                self.send_response(status)
                for k, v in headers.items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(data)

        self.says, self.asked = says, asked
        self.at, self.base = self.serve(Device), self.serve(handler.Handler)
        says["/a.png"] = 200, {"Content-Type": "image/png"}, PNG
        for p in (
            mock.patch.object(player, "zone_for"),
            mock.patch.object(handler, "_art_cache", {}),
            mock.patch.object(handler.Handler, "log_message"),
        ):
            p.start()
            self.addCleanup(p.stop)

    def serve(self, what):
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), what)
        threading.Thread(target=server.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return f"http://127.0.0.1:{server.server_port}"

    def ask(self, url, method="GET"):
        with mock.patch.object(player, "now_art_url", return_value=url):
            try:
                with urllib.request.urlopen(urllib.request.Request(f"{self.base}/api/player/art", method=method), timeout=10) as r:
                    return r.status, r.headers["Content-Type"], int(r.headers["Content-Length"]), r.read()
            except urllib.error.HTTPError as e:
                e.close()
                return e.code

    def at_home(self, *urls):
        """The pretend device is on this machine: its address counts as one at home, as those of a real one do."""
        real = ssdp.is_at_home
        return mock.patch.object(ssdp, "is_at_home", lambda url: url in urls or real(url))

    def test_from_a_device_at_home_and_fetched_once(self):
        url = f"{self.at}/a.png"
        with self.at_home(url):
            self.assertEqual(self.ask(url), (200, "image/png", len(PNG), PNG))
            self.assertEqual(self.ask(url, "HEAD"), (200, "image/png", len(PNG), b""))
        self.assertEqual(self.asked, ["/a.png"])

    def test_one_at_home_leads_nowhere_and_has_an_end(self):
        self.says["/on"] = 302, {"Location": f"{self.at}/a.png"}, b""
        self.says["/page"] = 200, {"Content-Type": "image/png"}, b"<html>"
        self.says["/words"] = 200, {"Content-Type": "text/html"}, PNG
        with mock.patch.object(ssdp, "is_at_home", return_value=True), mock.patch.object(handler, "MAX_ART_BYTES", len(PNG)):
            for path in ("/on", "/page", "/words", "/none"):
                with self.subTest(path):
                    self.assertEqual(self.ask(self.at + path), 404)
            self.assertNotIn("/a.png", self.asked)
            self.assertEqual(self.ask(f"{self.at}/a.png")[0], 200, "as large as it may be")
            handler._art_cache.clear()
            self.says["/a.png"] = 200, {"Content-Type": "image/png"}, PNG + b"x"
            self.assertEqual(self.ask(f"{self.at}/a.png"), 404)

    def test_nobody_else_is_asked(self):
        """This very machine, a name that leads home, a file, nothing."""
        port = self.at.rsplit(":", 1)[1]
        with mock.patch.object(outward, "_look_up", return_value=["192.168.1.1"]), mock.patch.object(outward, "_dial") as dial:
            for url in (
                f"{self.at}/a.png",
                f"http://localhost:{port}/a.png",
                f"http://[::1]:{port}/a.png",
                "https://pod.example/a.png",
                "file:///etc/hosts",
                "//x/a",
                "",
            ):
                with self.subTest(url):
                    self.assertEqual(self.ask(url), 404)
            dial.assert_not_called()
        self.assertEqual((self.asked, handler._art_cache), ([], {}))

    def test_from_the_internet_as_all_pictures(self):
        url = "http://covers.example/a.png"
        for answer, wanted in (
            ((200, {"Content-Type": "image/png"}, PNG), 200),
            ((404, {"Content-Type": "image/png"}, PNG), 404),
            ((200, {}, PNG), 404),
            ((200, {"Content-Type": "image/png"}, b"GIF"), 404),
        ):
            with self.subTest(answer=answer[:2]), mock.patch.object(outward, "fetch", return_value=answer) as fetch:
                got = self.ask(url)
                self.assertEqual(got if isinstance(got, int) else got[0], wanted)
                fetch.assert_called_once_with(url, outward.COVER)
                handler._art_cache.clear()
        with mock.patch.object(config, "METADATA_ONLINE", False), mock.patch.object(outward, "fetch") as fetch:
            self.assertEqual(self.ask(url), 404)
            fetch.assert_not_called()
            with self.at_home(f"{self.at}/a.png"):
                self.assertEqual(self.ask(f"{self.at}/a.png")[0], 200, "the device's own")
            handler._art_cache.clear()
        for error in (outward.Refused("address"), OSError("refused")):
            with mock.patch.object(outward, "fetch", side_effect=error):
                self.assertEqual(self.ask(url), 404)


if __name__ == "__main__":
    unittest.main()
