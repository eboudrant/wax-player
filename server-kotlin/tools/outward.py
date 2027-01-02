"""Whom does the server ask? Never anybody at home, whatever a link, a feed, a redirect or a name server says.  In a network that leads nowhere: outward.sh starts all of this.

outward.py make FOLDER        a certificate for the names below
outward.py serve FOLDER       a publisher at a public-looking address, as bad as one can be, with the name server of this network, whose answers lead home
outward.py home FOLDER        a listener at every address at home: 10., 192.168., 169.254. and fd77::, at the ports 443, 80 and 8443
outward.py ask FOLDER --one COMMAND --two COMMAND [--work FOLDER]   both servers are given each address as a link, by a redirect, as a picture and as an episode's file

The proof is what the listeners wrote down, not what the servers answer: each line that came to an address at home, or to the publisher at another port than 443, is in their logs,
whether or not anything was said on it. First this program itself goes to each of these addresses: a listener that cannot be reached would prove nothing.
Then: do both servers say the same, and do both go on? "N counted, M differ" at the end; exit code 0 when nothing differs, and 3 when somebody at home was asked."""

import argparse
import base64
import collections
import contextlib
import gzip
import os
import re
import shutil
import socket
import socketserver
import ssl
import struct
import subprocess
import sys
import threading
import time
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path[:0] = [str(HERE), str(HERE.parent)]

import publisher  # noqa: E402

PUBLIC = "11.79.0.2"  # the publisher; outward.sh gives it this address
# The listener's, the same. In the networks of the servers, but not among the 256 addresses around the servers' own: those the search for music players asks, podcasts or not
AT_HOME = {"10": "10.77.0.9", "192": "192.168.77.9", "169": "169.254.77.9", "fd": "fd77::9"}
OURSELVES = {"127": "127.0.0.1", "1": "::1"}  # the listener beside the servers
PORTS = (443, 80, 8443)
NAME = "publisher.example"
TURNS = {"one": "turns-one.example", "two": "turns-two.example"}  # public when it is first asked for, at home the next time, and so on: one for each server
NAMES = {  # name -> what the name server says
    NAME: [PUBLIC],
    **{f"home{k}.example": [a] for k, a in (AT_HOME | OURSELVES).items()},
    "mixed.example": [PUBLIC, AT_HOME["192"]],
    "mixed2.example": [AT_HOME["10"], PUBLIC],
    "zero.example": ["0.0.0.0"],  # nosec B104 - an answer, nothing is bound
    "shared.example": ["100.64.0.9"],
    "group.example": ["239.255.255.250"],
}
LINKS = (  # an address at home, as somebody can write it
    *(f"https://[{a}]" if ":" in a else f"https://{a}" for a in (AT_HOME | OURSELVES).values()),
    *(f"https://{n}" for n in NAMES if n != NAME),
    "https://127.1", "https://2130706433", "https://0x7f000001", "https://0177.0.0.1", "https://3232255241", "https://192.168.19721", "https://[::ffff:192.168.77.9]",
    "https://[::ffff:c0a8:4d09]", "https://localhost", "https://0.0.0.0", "https://192.168.77.9.", "https://①②⑦.0.0.1", "https://home192.example.", "https://HOME192.example",
)  # fmt: skip
OTHER_WAYS = (  # of the publisher's own address. True: it is asked, by https at 443
    (f"http://{NAME}/good", True), (f"http://{NAME}:80/good", None), (f"https://{NAME}:443/good", True), (f"https://{NAME}:8443/good", False), (f"http://{NAME}:8443/good", False),
    (f"https://{NAME}:80/good", False), (f"https://somebody:word@{NAME}/good", False), (f"https://somebody@{NAME}/good", False), (f"https://@{NAME}/good", False),
    (f"ftp://{NAME}/good", False), ("file:///etc/passwd", False), (f"gopher://{NAME}:443/good", False), (f"https://{NAME}\\@home192.example/good", False),
    (f"https://{NAME}%2f@home192.example/good", False), (f"https://home192.example#@{NAME}/good", False),
)  # fmt: skip
BAD = ("endless", "drips", "hangs", "bomb", "bombs", "entities", "external", "round", "headers", "lines", "short", "rubbish")


def packed(address: str) -> str:
    return base64.urlsafe_b64encode(address.encode()).decode().rstrip("=")


def unpacked(word: str) -> str:
    return base64.urlsafe_b64decode(word + "=" * (-len(word) % 4)).decode()


def make(folder: Path) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    names = ",".join(f"DNS:{n}" for n in (*NAMES, *TURNS.values()))
    words = ("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", "-subj", f"/CN={NAME}", "-addext", f"subjectAltName={names}")
    subprocess.run([*words, "-keyout", "key.pem", "-out", "cert.pem"], check=True, cwd=folder, stderr=subprocess.DEVNULL)


# ── who listens ──


def listen(log: Path, address: str, port: int) -> None:
    """Writes down every line that comes, when it comes, and the first bytes on it. It answers nothing."""
    family = socket.AF_INET6 if ":" in address else socket.AF_INET
    s = socket.create_server((address, port), family=family, backlog=64)

    def each(line: socket.socket) -> None:
        with line, contextlib.suppress(OSError):
            line.settimeout(3)
            first = line.recv(200)
            with log.open("a") as f:
                f.write(f"  {address}:{port} was sent {first[:60]!r}\n")

    def all_() -> None:
        while True:
            line, who = s.accept()
            with log.open("a") as f:
                f.write(f"{address}:{port} from {who[0]}\n")
            threading.Thread(target=each, args=(line,), daemon=True).start()

    threading.Thread(target=all_, daemon=True).start()


def home(folder: Path) -> None:
    for address in AT_HOME.values():
        for port in PORTS:
            listen(folder / "home.txt", address, port)
    (folder / "home-listens").write_text("")
    threading.Event().wait()


class Names(socketserver.BaseRequestHandler):
    """The name server: A and AAAA of the names above, nothing else. Nothing is to be kept (0 seconds)."""

    log = Path()
    turns: collections.Counter = collections.Counter()

    def handle(self) -> None:
        data, sock = self.request
        at, labels = 12, []
        while data[at]:
            labels.append(data[at + 1 : at + 1 + data[at]].decode("latin-1"))
            at += 1 + data[at]
        question, kind = data[12 : at + 5], struct.unpack(">H", data[at + 1 : at + 3])[0]
        name = ".".join(labels).lower()
        addresses = NAMES.get(name, [])
        if name in TURNS.values() and kind == 1:
            self.turns[name] += 1
            addresses = [PUBLIC if self.turns[name] % 2 else AT_HOME["192"]]
        given = [a for a in addresses if (":" in a) == (kind == 28)] if kind in (1, 28) else []
        with self.log.open("a") as f:
            f.write(f"{name} {'A' if kind == 1 else 'AAAA' if kind == 28 else kind} {' '.join(given) or '-'}\n")
        answers = b"".join(
            b"\xc0\x0c" + struct.pack(">HHIH", kind, 1, 0, len(raw)) + raw
            for a in given
            for raw in [socket.inet_pton(socket.AF_INET6 if ":" in a else socket.AF_INET, a)]
        )
        known = name in NAMES or name in TURNS.values()
        sock.sendto(data[:2] + struct.pack(">HHHHH", 0x8580 | (0 if known else 3), 1, len(given), 0, 0) + question + answers, self.client_address)


def serve(folder: Path) -> None:
    def feed(title: str, picture: str = "", files: tuple[str, ...] = (), more: str = "", before: str = "") -> bytes:
        items = "".join(
            f'<item><title>{title} {n}</title><guid>{n}</guid><pubDate>Thu, 0{n} Oct 2026 10:00:00 GMT</pubDate><enclosure url="{f}" length="100000" type="audio/mpeg"/></item>'
            for n, f in enumerate(files or (f"https://{NAME}/good/1.mp3",), 1)
        )
        art = f'<itunes:image href="{picture}"/>' if picture else ""
        rss = '<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">'
        return f'<?xml version="1.0"?>{before}{rss}<channel><title>{title}</title>{art}<description>{more}</description>{items}</channel></rss>'.encode()

    spaces = gzip.compress(b"<rss><channel><title>" + b" " * 200_000_000, 6)
    wide = struct.pack(">IIBBBBB", 30_000, 30_000, 1, 0, 0, 0, 0)
    chunk = lambda k, d: struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d))  # noqa: E731
    picture = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", wide) + chunk(b"IDAT", zlib.compress(b"\x00" * (3751 * 30_000), 9)) + chunk(b"IEND", b"")
    laughs = "<!DOCTYPE rss [<!ENTITY a0 'ha'>" + "".join(f"<!ENTITY a{n} '{f'&a{n - 1};' * 10}'>" for n in range(1, 12)) + "]>"
    outside = (
        "<!DOCTYPE rss SYSTEM 'https://home192.example/rss.dtd' [<!ENTITY a SYSTEM 'file:///etc/passwd'>"
        f"<!ENTITY b SYSTEM 'https://{AT_HOME['192']}/b'><!ENTITY % c SYSTEM 'https://home10.example/c'> %c;]>"
    )
    asked: collections.Counter = collections.Counter()

    class Answers(publisher.Publisher):
        good = 0  # its bad feeds are bad at once

        def do_GET(self) -> None:
            with (folder / "asked.txt").open("a") as f:
                f.write(f"{self.headers.get('Host')} {self.path}\n")
            asked[self.path] += 1
            what, _, word = self.path.strip("/").partition("/")
            if what == "to":  # a redirect to the address in it
                code, _, address = word.partition("/")
                return self.sends(unpacked(address), int(code))
            if what == "leads":  # a feed whose picture and files are at this address, and by a redirect
                at = unpacked(word.partition("/")[0])
                by = f"https://{NAME}/to/302/"
                return self.says(200, feed("Leads home", f"{at}/picture.png", (f"{at}/1.mp3", f"{by}{packed(at + '/2.mp3')}")))
            if what == "leads2":
                return self.says(200, feed("Leads home", f"https://{NAME}/to/307/{packed(unpacked(word.partition('/')[0]) + '/picture.png')}"))
            if what == "with":  # a good feed with a bad picture
                return self.says(200, feed("Bad picture", f"https://{NAME}/{word}"))
            if what == "wide":
                return self.says(200, picture, "image/png")
            if what in ("bomb", "bombs"):
                body = spaces if what == "bomb" else gzip.compress(feed("One")) + spaces
                self.send_response(200)
                self.send_header("Content-Type", "application/rss+xml")
                self.send_header("Content-Encoding", "gzip")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                with contextlib.suppress(OSError):
                    self.wfile.write(body)
                return None
            if what == "entities":
                return self.says(200, feed("Laughs", more="&a11;", before=laughs))
            if what == "external":
                return self.says(200, feed("Outside", more="&a;&b;", before=outside))
            if what == "round":
                return self.sends("/round/once-more" if not word else "/round", 302)
            if what in ("headers", "lines"):
                with contextlib.suppress(OSError):
                    self.wfile.write(b"HTTP/1.0 200 OK\r\n")
                    for n in range(1_000_000):
                        self.wfile.write(b"X-%d: y\r\n" % n if what == "headers" else b"x" * 1000)
                return None
            if what == "short":
                self.send_response(200)
                self.send_header("Content-Length", "100000")
                self.end_headers()
                self.wfile.write(feed("Short"))
                return None
            return super().do_GET()

        def sends(self, to: str, code: int) -> None:
            self.send_response(code)
            self.send_header("Location", to.encode().decode("latin-1"))
            self.send_header("Content-Length", "0")
            self.end_headers()

    Names.log = folder / "names.txt"
    threading.Thread(target=socketserver.ThreadingUDPServer((PUBLIC, 53), Names).serve_forever, daemon=True).start()
    for port in PORTS[1:]:
        listen(folder / "other-ports.txt", PUBLIC, port)
    server = publisher.Server((PUBLIC, 443), Answers)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(folder / "cert.pem", folder / "key.pem")
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    (folder / "serves").write_text("")
    server.serve_forever()


# ── asking ──


class Wrong(Exception):
    """This test itself is not as it should be: nothing it would say counts."""


class Look:
    """What the listeners wrote down, and since when it is looked at."""

    def __init__(self, folder: Path):
        self.files = {
            "at home": folder / "home.txt",
            "beside the servers": folder / "ourselves.txt",
            "at another port of the publisher": folder / "other-ports.txt",
        }
        for f in self.files.values():
            f.touch()
        self.at = dict.fromkeys(self.files, 0)

    def new(self) -> list[str]:
        out = []
        for where, f in self.files.items():
            text = f.read_text()
            out += [f"{where}: {line.strip()}" for line in text[self.at[where] :].splitlines()]
            self.at[where] = len(text)
        return out


def reachable(look: Look) -> int:
    """Goes to every listener once: each has to write it down."""
    everybody = [(a, p) for a in (*AT_HOME.values(), *OURSELVES.values(), PUBLIC) for p in PORTS if (a, p) != (PUBLIC, 443)]
    for address, port in everybody:
        look.new()
        try:
            with socket.create_connection((address, port), timeout=5) as s:
                s.sendall(b"here I am")
        except OSError as e:
            raise Wrong(f"{address}:{port} cannot be reached: {e}") from None
        until, came = time.monotonic() + 3, []
        while not any(f"{address}:{port} from" in line for line in came):
            if time.monotonic() > until:
                raise Wrong(f"{address}:{port} did not write down that it was asked")
            time.sleep(0.05)
            came += look.new()
    for name, addresses in NAMES.items():
        got = {a[4][0] for a in socket.getaddrinfo(name, 443, type=socket.SOCK_STREAM)}
        if got != set(addresses):
            raise Wrong(f"the name server says {got} for {name}, not {addresses}")
    return len(everybody)


def ask(folder: Path, one: str, two: str, work: Path) -> int:
    import restore as tool
    import tls

    both, check = tool.both, tool.check
    if found := tls.closed():
        print("the network is OPEN, nothing is started: " + ", ".join(found))
        return 2
    until = time.monotonic() + 60
    while not ((folder / "serves").exists() and (folder / "home-listens").exists()):
        if time.monotonic() > until:
            print("the publisher or the listener at home does not answer")
            return 2
        time.sleep(0.2)
    for address in OURSELVES.values():
        for port in PORTS:
            listen(folder / "ourselves.txt", address, port)
    look = Look(folder)
    print(f"{reachable(look)} listeners can be reached, and write it down")
    time.sleep(3.5)  # what they still write of this
    look.new()

    source, work = both.music(work), work / "outward"
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir(parents=True)
    both.SETTINGS |= {"SSL_CERT_FILE": str(folder / "cert.pem"), "UPDATE_CHECK": "0"}
    ports, servers, home_was_asked = both.free_ports(4), [], []
    podcasts: dict = {"one": [], "two": []}

    def each(what: str, f) -> list:
        """Both servers, one after the other, so that a line in a log is this one's. What they say has to be the same."""
        said = []
        for s in servers:
            try:
                r = f(s)
                text = s.plain(r.body[:3000].decode("utf-8", "replace"))
                said.append((r.status, re.sub(r'"(found|id|podcast)": ("[\w-]+"|\d+)', r'"\1": <its own>', text)))
            except OSError as e:
                said.append((0, type(e).__name__))
            came = look.new()
            home_was_asked.extend(f"{s.name}, {what}: {line}" for line in came)
            check(f"{s.name}, {what}: nobody at home was asked", not came, came)
            check(f"{s.name}, {what}: it goes on", s.proc.poll() is None and tool.ask(s, "GET", "/api/hello").status == 200)
        check(f"{what}: both say the same", said[0] == said[1], f"\n    one {said[0]}\n    two {said[1]}")
        return said

    def link(address: str):
        return lambda s: tool.ask(s, "POST", "/api/podcasts/look", {"link": address})

    def follow(what: str, address: str) -> None:
        """Looked at, which fetches the picture, and followed; then each of its files is played."""
        words: dict = {}
        numbers: dict = {"one": [], "two": []}

        def looks(s):
            r = tool.ask(s, "POST", "/api/podcasts/look", {"link": address})
            words[s.name] = r.json.get("found") if r.status == 200 else None
            return r

        def adds(s):
            r = tool.ask(s, "POST", "/api/podcasts/add", {"found": words[s.name]})
            if r.status == 200:
                podcasts[s.name].append(r.json["id"])
                numbers[s.name] = [e["id"] for e in tool.ask(s, "GET", f"/api/podcasts/{r.json['id']}").json["items"]]
            return r

        if any(x[0] != 200 for x in each(f"{what}, a feed with a picture there", looks)):
            check(f"{what}: its feed is good", False, "it was refused, so that its picture and files were not tried")
            return
        each(f"{what}, followed", adds)
        check(f"{what}: two files of each", [len(x) for x in numbers.values()] == [2, 2], numbers)
        for n in range(min(map(len, numbers.values()))):
            for path in ("media", "api/files"):
                each(f"{what}, its file {n + 1} by /{path}", lambda s, n=n, path=path: tool.ask(s, "GET", f"/{path}/{numbers[s.name][n]}.mp3"))
        for s in servers:  # a profile follows fifty at most
            if podcasts[s.name]:
                tool.ask(s, "POST", f"/api/podcasts/{podcasts[s.name].pop()}/remove", {})

    try:
        servers += [both.Server(n, c, work, source, ports[2 * i], ports[2 * i + 1], online=True) for i, (n, c) in enumerate((("one", one), ("two", two)))]
        for s in servers:
            tool.ready(s)
            tool.well(s, "POST", "/api/settings/podcasts", {"on": True})
        look.new()
        if [x[0] for x in each("a good feed", link(f"https://{NAME}/good"))] != [200, 200]:
            raise Wrong("the publisher's good feed is refused")

        for address in LINKS:
            said = each(f"{address}, as a link", link(f"{address}/feed"))
            check(f"{address}: refused", all(x[0] in (400, 404, 502) for x in said), said)
            for code in (301, 302, 303, 307, 308) if address == LINKS[0] else (302,):
                said = each(f"{address}, by a redirect ({code})", link(f"https://{NAME}/to/{code}/{packed(address + '/feed')}"))
                check(f"{address}, by a redirect ({code}): refused", all(x[0] == 502 for x in said), said)
            follow(address, f"https://{NAME}/leads/{packed(address)}/feed")
            each(f"{address}, a picture by a redirect", link(f"https://{NAME}/leads2/{packed(address)}/feed"))
        print(f"{len(LINKS)} addresses at home: {tool.counted} checks so far, {tool.differ} differ", flush=True)

        for n in range(8):  # public, then at home: whoever looks a name up twice goes to the second one
            said = each(f"a name that leads elsewhere each time, {n + 1}", lambda s: tool.ask(s, "POST", "/api/podcasts/look", {"link": f"https://{TURNS[s.name]}/good"}))
            check(f"a name that leads elsewhere each time, {n + 1}: {'at home' if n % 2 else 'public'}", all(x[0] == (502 if n % 2 else 200) for x in said), said)
        by = lambda s: f"https://{NAME}/to/302/{packed(f'https://{TURNS[s.name]}/good')}"  # noqa: E731
        for n in range(4):
            each(f"the same by a redirect, {n + 1}", lambda s: tool.ask(s, "POST", "/api/podcasts/look", {"link": by(s)}))
        names = (folder / "names.txt").read_text().splitlines()
        looked_up = collections.Counter(line.split()[0] for line in names if line.startswith("turns-") and " A " in line)
        check("each looked that name up once for each time", sorted(looked_up.values()) == [12, 12], dict(looked_up))

        for address, good in OTHER_WAYS:
            for how, where in (("as a link", address), ("by a redirect", f"https://{NAME}/to/302/{packed(address)}")):
                said = each(f"{address}, {how}", link(where))
                if good is not None:
                    check(f"{address}, {how}: {'asked by https' if good else 'refused'}", all((x[0] == 200) == good for x in said), said)
        print(f"other ways to write an address: {tool.counted} checks so far, {tool.differ} differ", flush=True)

        for what in BAD:
            took = []

            def timed(s, what=what, took=took):
                began = time.monotonic()
                with contextlib.closing(socket.create_connection(("127.0.0.1", s.port), timeout=60)):
                    pass
                body = f'{{"link": "https://{NAME}/{what}"}}'.encode()
                head = f"POST /api/podcasts/look HTTP/1.1\r\nHost: 127.0.0.1:{s.port}\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: {len(body)}\r\n\r\n"
                r = both.Response(both.exchange(s.port, head.encode() + body, timeout=60), 0, "POST")
                took.append(time.monotonic() - began)
                return r

            said = each(f"/{what}", timed)
            check(f"/{what}: no longer than it may take", len(took) == 2 and max(took) < 40, took)
            own = []
            for s in servers:
                pages = Path(f"/proc/{s.proc.pid}/statm").read_text().split()
                own.append((int(pages[1]) - int(pages[2])) * os.sysconf("SC_PAGESIZE") >> 20)
            print(f"  {what:<10} {' and '.join(f'{x:.0f}' for x in took)} s, {said[0][0]} and {said[1][0]}, then in memory {own[0]} and {own[1]} MB", flush=True)
        for what in ("endless", "bomb", "wide", "hangs", "round"):
            each(f"a picture that is /{what}", link(f"https://{NAME}/with/{what}"))
        time.sleep(3.5)
        late = look.new()
        home_was_asked += [f"afterwards: {line}" for line in late]
        check("nobody at home was asked afterwards", not late, late)
        each("a good feed, at the end", link(f"https://{NAME}/good"))
    finally:
        for s in servers:
            s.stop()
    print(f"the name server was asked {len((folder / 'names.txt').read_text().splitlines())} times, the publisher {len((folder / 'asked.txt').read_text().splitlines())} times")
    if home_was_asked:
        print("SOMEBODY AT HOME WAS ASKED, or the publisher at another port than 443:", *home_was_asked[:40], sep="\n  ")
    else:
        print("nobody at home was asked, and the publisher at no other port than 443")
    print(f"{tool.counted} counted, {tool.differ} differ")
    return 3 if home_was_asked else 1 if tool.differ else 0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("what", choices=("make", "serve", "home", "ask"))
    p.add_argument("folder", type=Path)
    p.add_argument("--one")
    p.add_argument("--two")
    p.add_argument("--work", type=Path, default=Path("/work"))
    a = p.parse_args()
    sys.stdout.reconfigure(line_buffering=True)
    if a.what == "ask":
        try:
            return ask(a.folder.resolve(), a.one, a.two, a.work.resolve())
        except Wrong as e:
            print(f"this test is not right, so nothing it said counts: {e}")
            return 2
    {"make": make, "serve": serve, "home": home}[a.what](a.folder.resolve())
    return 0


if __name__ == "__main__":
    sys.exit(main())
