"""An invented publisher of podcasts, as bad as one can be (feeds.py has its feeds too):  publisher.py --cert FILE --key FILE [--port 443] [--good 3]

The server speaks to public addresses only, by https at port 443, and never to itself: no switch of it is turned off for a test. So this runs in a container
of its own, in a network that leads nowhere and has numbers that look public, and the server's container knows its name and its certificate:
    docker network create --internal --subnet 11.77.0.0/24 podcasts
    publisher:  --network podcasts --ip 11.77.0.2 --network-alias publisher.example
    server:     --network podcasts, with SSL_CERT_FILE = a file with this certificate
    openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj /CN=publisher.example -addext subjectAltName=DNS:publisher.example -keyout key.pem -out cert.pem
Each feed is good for the first answers (--good), else nobody could follow it. Then /hangs says nothing, /rubbish is no feed, /drips sends a byte a second,
/endless has no end, /gone answers 410 and 500 by turns, /changes has an episode more each time, and /good stays as it is."""

import argparse
import collections
import http.server
import os
import ssl
import time
from email.utils import formatdate

asked: collections.Counter = collections.Counter()


def feed(name: str, episodes: int) -> bytes:
    items = "".join(
        f"<item><title>Invented {n}</title><guid>{name}-{n}</guid><pubDate>{formatdate(1_790_000_000 + n * 86_400)}</pubDate>"
        f'<itunes:duration>{600 + n}</itunes:duration><enclosure url="https://publisher.example/{name}/{n}.mp3" length="1000000" type="audio/mpeg"/></item>'
        for n in range(episodes, 0, -1)
    )
    head = f"<title>The {name} podcast</title><description>Invented.</description><itunes:author>Nobody</itunes:author>"
    return f'<?xml version="1.0"?><rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>{head}{items}</channel></rss>'.encode()


class Publisher(http.server.BaseHTTPRequestHandler):
    good = 3
    timeout = 600

    def says(self, status: int, body: bytes, kind: str = "application/rss+xml") -> None:
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        name = self.path.strip("/").split("/")[0].split("?")[0]
        asked[name] += 1
        n = asked[name]
        bad = n > self.good
        if name == "changes":
            return self.says(200, feed(name, 20 + n))
        if not bad or name not in ("hangs", "rubbish", "drips", "endless", "gone"):
            return self.says(200, feed(name, 20)) if name in ("good", "hangs", "rubbish", "drips", "endless", "gone") else self.says(404, b"nothing")
        if name == "hangs":
            return time.sleep(600)
        if name == "rubbish":
            return self.says(200, [b"\x00" * 1000, b"<rss><channel><item>", os.urandom(5000), b"<html>Sorry</html>", b""][n % 5])
        if name == "gone":
            return self.says(410 if n % 2 else 500, b"gone")
        self.send_response(200)
        self.send_header("Content-Type", "application/rss+xml")
        self.end_headers()
        whole = feed(name, 20)
        if name == "drips":
            for k in range(600):
                self.wfile.write(whole[k : k + 1])
                time.sleep(1)
        else:
            while True:
                self.wfile.write(whole)

    def log_message(self, fmt, *args) -> None:
        print(f"{self.path} {asked[self.path.strip('/')]}", flush=True)


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address) -> None:
        pass  # who asked went away: that is what these feeds are for


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--cert", required=True)
    p.add_argument("--key", required=True)
    p.add_argument("--port", type=int, default=443)
    p.add_argument("--good", type=int, default=3)
    a = p.parse_args()
    Publisher.good = a.good
    server = Server(("0.0.0.0", a.port), Publisher)  # nosec B104 - in a network that leads nowhere
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(a.cert, a.key)
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    server.serve_forever()


if __name__ == "__main__":
    main()
