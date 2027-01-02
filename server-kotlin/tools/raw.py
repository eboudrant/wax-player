#!/usr/bin/env python3
"""Odd requests, byte for byte: do two servers answer them the same?

    python3 raw.py --one PORT --two PORT [--door-one PORT --door-two PORT] [--token FILE]

both.py compares what a page or a client asks in ordinary life. This sends the rest to the running programs: broken lines, lengths that are not
true, ranges outside a file, headers of proxies, methods that are not there, wrong bodies, each at home's port and at the port for outside (the
"door"), from somebody unknown, somebody signed in, a device with a key of its own and an admin.

Both servers run on this machine (127.0.0.1), and their data has to be the same: pair.py makes such data, starts two servers on it and calls this.
Every request goes to both at the same moment, one after the other in the same order: some change what the next ones see. Without the ports of the
doors only home's is asked.

FILE names the keys that both servers know, one to a line: its name (see KEYS) and the key. A file with one word: an admin's. Without one everybody
is a stranger to both.

Compared: the first line, the headers in their order, the body. Not compared, as it differs by nature (see `Server.plain` and `seen`): the time, the
ports, the folder of the data, numbers made by chance, each under its name.

Every difference is told in two lines, at most 30 of them. What KNOWN names is not one of them: it is told after them, how many there are for each
reason. The last line is "N counted, M differ". Exit code 0: M is 0; 1: it is not; 2: this could not run.
"""

import argparse
import collections
import email.utils
import errno
import gzip
import hashlib
import json
import re
import socket
import sys
import time
from pathlib import Path

import new_features
import routes

# What differs and is meant to: (the request's name, what is told of the difference, the reason). Both are looked for from the start, as re.match does
DAYS = "a number of days beyond 2^31: Python counts with it or ends in an error, Kotlin takes the largest Int (server-kotlin/README.md, Large numbers)"
KNOWN: tuple[tuple[str, str, str], ...] = (
    (r".*/api/stats\?days=\d{10,}$", r'body: \{"days": \d{10,}(, .*) \|\| \{"days": 2147483647\1$', DAYS),
    (
        r"(door|home) (version 9|version 2\.0|no number)$",
        r"first line: HTTP/1\.0 (400 Bad request version|505 Invalid HTTP version) .*<!DOCTYPE HTML>.* \|\| <!DOCTYPE HTML>",
        "a version of HTTP that there is not: Python 3.14.11 refuses it with headers, 3.14.3, which Kotlin follows, with the page alone",
    ),
)

# The keys of a file for --token, and what is sent without one: nobody knows these
KEYS = {
    "admin": "N" * 43,  # X-Wax-Admin
    "admin_leaves": "S" * 43,  # the same, forgotten at the end
    "session": "nobody",  # the cookie of somebody who signed in
    "other": "nobody-else",  # the same, with another profile
    "leaves": "nobody-at-all",  # the same as `session`, in another browser: this one is signed out at the end
    "device": "U" * 43,  # X-Wax-Key: 32 bytes in base64, so not every letter can be the last one
    "device_leaves": "Y" * 43,  # this one signs out at the end
    "device_gone": "M" * 43,  # this one was let in for a profile that is gone
}
PIN = "1357"  # the admin's, in the data of pair.py
NAME = "music.example.com"  # the name that leads to the door there
BROWSER = "browser-number-1"  # X-Wax-Client
SHOWN = 30  # differences

# door: at which port. whole: the server need not be told that no more comes. rests: afterwards, until both have read the library
Ask = collections.namedtuple("Ask", "name door data whole rests", defaults=(True, False))


# -- sending ----------------------------------------------


def connect(port: int, wait: float = 15.0) -> socket.socket | None:
    """None: nobody is there."""
    until = time.monotonic() + 60
    while True:
        try:
            return socket.create_connection(("127.0.0.1", port), timeout=wait)
        except ConnectionError:
            return None
        except OSError as e:
            if e.errno != errno.EADDRNOTAVAIL or time.monotonic() > until:
                raise
            time.sleep(0.5)  # every port of this side is in use, or rests for half a minute after its use


def send(port: int, data: bytes, whole: bool = True) -> socket.socket | None:
    """Sends these bytes. Not `whole`: also that no more will come, or the server waits for it. (Who says that first keeps its port for a while: not always.)"""
    if (s := connect(port)) is None:
        return None
    try:
        s.sendall(data)
        if not whole:
            s.shutdown(socket.SHUT_WR)
    except OSError:
        pass  # refused before all of it was sent: the answer may be there
    return s


CUT = b"<cut>"  # at the end of an answer that may have lost something on the way


def receive(s: socket.socket | None) -> bytes:
    """What comes until the server closes. Of live events, which have no end, the head only."""
    if s is None:
        return b"<nobody there>"
    got = b""
    with s:
        try:
            while part := s.recv(1 << 18):
                got += part
                if b"\r\nContent-Type: text/event-stream" in got[:1000] and b"\r\n\r\n" in got:
                    return got.partition(b"\r\n\r\n")[0] + b"\r\n\r\n<and goes on>"
        except TimeoutError:
            got += b"<no end>"
        except OSError:  # the server closed and had not read everything
            got += CUT
    return got


def request(method: str, path: str, *heads: str, body=None, kind: str | None = "application/json", host: str | None = "x") -> bytes:
    """`body`: bytes as they are, or what becomes JSON."""
    data = b"" if body is None else body if isinstance(body, bytes) else json.dumps(body).encode()
    lines = [f"{method} {path} HTTP/1.1", *([f"Host: {host}"] if host is not None else []), *heads]
    if body is not None:
        lines += [f"Content-Type: {kind}"] if kind else []
        lines += [] if any(h.lower().startswith("content-length") for h in heads) else [f"Content-Length: {len(data)}"]
    return "".join(line + "\r\n" for line in lines).encode("latin-1") + b"\r\n" + data


# -- comparing --------------------------------------------


# What a server makes by chance, or counts by the second: each by the place where it stands
PLAIN = [
    (re.compile(what), name)
    for what, name in (
        (r'(?<="token": ")[\w-]{43}(?=")', "<token>"),  # an admin's, new each time
        (r'(wax-player://invite/1/[^/]+/)[\w-]{43}(.*?"code": ")\d{8}(?=")', r"\1<secret>\2<digits>"),  # an invitation
        (r'(?<=name="word" value=")[\w-]{43}(?=")', "<word>"),  # of the question of a device
        (r"(?<=[?&]state=)[\w-]{43}|(?<=&nonce=)[\w-]{43}|(?<=&code_challenge=)[\w-]{43}", "<chance>"),  # of a sign-in that begins
        (r"(__Host-wax_start=(?:device\.\w+\.)?)[\w-]{43}(?=;)", r"\1<chance>"),
        (r"\b\d\d:\d\d:\d\d\b", "<time of day>"),  # in the log
        (r"try again in \d+ seconds", "try again in <some> seconds"),  # after wrong PINs
        (r'(?<="wait": )[1-9]\d*|(?<=^Retry-After: )(?:29|30|59|60)$', "<some>"),
        (r"(wax-player-(?:backup|before-\w+)-)\d{8}-\d{6}", r"\1<stamp>"),
        (r"(wax-player-log-)\d{4}-\d\d-\d\d-\d{4}", r"\1<stamp>"),
    )
]
BY_ORDER = re.compile(r'"(id|made|library_turn|choices_turn|labels_turn)": "?([0-9a-f]{32}|[0-9a-f]{16}|\d+)(?=[",}])')
TURNS = re.compile(r'"(library_turn|choices_turn|labels_turn)": (\d+)(?=[,}])')


class Server:
    """One of the two: where it is, and what in its answers is its own."""

    def __init__(self, home: int, door: int = 0, folder: str = ""):
        self.home, self.door, self.folder = home, door, folder
        self.began = time.time() - 86400
        self.made: dict[str, dict[str, int]] = {}  # ids and counts that begin anywhere: which one it is, by the order in which they came

    def port(self, door: bool) -> int:
        return self.door if door else self.home

    def _time(self, m) -> str:
        value = float(m[0]) / (1000 if len(m[0].partition(".")[0]) == 13 else 1)
        return "<time>" if self.began <= value <= time.time() + 400 * 86400 else m[0]

    def _order(self, m) -> str:
        if m[1] == "id" and m[2].isdigit() and len(m[2]) < 16:
            return m[0]  # of a track, an album and so on: the same in both
        came = self.made.setdefault(m[1], {})
        return f'"{m[1]}": <number {came.setdefault(m[2], len(came))}>'

    def plain(self, text: str) -> str:
        """Without what is this server's own, each thing by its name."""
        if self.folder:
            text = text.replace(self.folder, "<data>")
        for port, name in ((self.home, "<home>"), (self.door, "<door>")):
            text = re.sub(rf"(?<!\d){port}(?!\d)", name, text) if port else text
        text = TURNS.sub(self._order, text)  # first: some of them look like a time
        text = re.sub(r"(?<![\w.-])1\d{9}(?:\d{3})?(?:\.\d+)?(?![\w.-])", self._time, text)
        text = BY_ORDER.sub(self._order, text)
        for what, name in PLAIN:
            text = what.sub(name, text)
        return text


def seen(server: Server, answer: bytes, other: bytes, asked: bytes, without=lambda x: x) -> tuple[str, list[str], str]:
    """The first line, the headers and the body of an answer, without what differs by nature. `other`: the other server's. `without`: takes out what new.txt names."""
    head, _, body = answer.partition(b"\r\n\r\n")
    first, *lines = head.decode("latin-1").split("\r\n")
    nothing_follows = asked.startswith(b"HEAD ") or " 304 " in first
    packed = any(re.fullmatch(r"(?i)content-encoding: gzip", line) for line in lines)
    sent, moved = len(body), body != other.partition(b"\r\n\r\n")[2]
    if packed and body:
        try:
            body = gzip.decompress(body)
        except (OSError, EOFError):
            body = b"<not packed> " + body
    out = []
    for line in lines:
        name, _, value = line.partition(": ")
        if name == "Date":
            value = "<date>" if email.utils.parsedate_tz(value) else value
        elif name == "Server":
            value = re.sub(r"Python/3\.\d+\.\d+\S*$", "<version>", value)
        elif name == "Content-Length" and moved and not nothing_follows:  # the bodies are not the same bytes: whether it is right is what counts
            value = "<as long as it is>" if value == str(sent) else f"{value}, and {sent} came"
        elif name == "ETag" and moved and value == f'W/"{hashlib.sha256(body).hexdigest()[:32]}"':
            value = "<made of its body>"
        out.append(server.plain(f"{name}: {value}"))
    # last, as length and name of an answer are those of all of it
    body = without(body)
    if b" /api/browser/select " in asked[:60]:  # its player looks at the new device in the same moment, and the answer is made before that or after
        body = re.sub(rb'(?<="can_volume": )(?:true|false)', b"<at this moment>", body)
    if not lines:  # HTTP/0.9: an answer without headers
        first = without(head).decode("latin-1")
    return server.plain(first), out, server.plain(body.decode("utf-8", "backslashreplace"))


def unpacked(answer: bytes) -> bytes:
    """The body of an answer; all of it, when it has no headers."""
    _, headers, body = answer.partition(b"\r\n\r\n")
    if not headers:
        return answer
    try:
        return gzip.decompress(body) if body[:2] == b"\x1f\x8b" else body
    except (OSError, EOFError):
        return body


def difference(servers, one: bytes, two: bytes, asked: bytes, door: bool = False) -> tuple[str, str, str] | None:
    """Where the two answers differ, and what each says there."""
    if one == two:
        return None
    first1, heads1, body1 = seen(servers[0], one, two, asked)
    theirs = unpacked(one)
    first2, heads2, body2 = seen(servers[1], two, one, asked, lambda x: new_features.without(x, asked, door, theirs))
    if first1 != first2:
        return "first line", f"{first1}  {body1[:80]}", f"{first2}  {body2[:80]}"
    if heads1 != heads2:
        only = lambda a, b: " | ".join((collections.Counter(a) - collections.Counter(b)).elements())  # noqa: E731
        told = only(heads1, heads2), only(heads2, heads1)
        return ("headers", *told) if any(told) else ("order of headers", " | ".join(heads1), " | ".join(heads2))
    if body1 != body2:
        at = max(0, next((n for n, (a, b) in enumerate(zip(body1, body2, strict=False)) if a != b), min(len(body1), len(body2))) - 40)
        return "body", body1[at : at + 200], body2[at : at + 200]
    return None


def both(servers, door: bool, data: bytes, whole: bool = True) -> tuple[bytes, bytes]:
    """The same bytes to both at the same moment. An answer that was lost on the way is asked for again: who did not read all refused it."""
    for _ in range(6):
        one, two = [receive(s) for s in [send(server.port(door), data, whole) for server in servers]]
        if one == two or not (one.endswith(CUT) or two.endswith(CUT)):
            break
    return one.removesuffix(CUT), two.removesuffix(CUT)


OF_A_BODY = re.compile(r'(?:(?:Content-Length: \d+|ETag: W/"[0-9a-f]{32}")(?: \| |$))+')


WAIT = re.compile(rb"\r\nRetry-After: (\d+)\r\n")


def _a_second_later(one: bytes, two: bytes) -> bytes | None:
    """The first answer with the second's seconds, where both say how long to wait and are one second apart: in the header, in `wait` and in its sentence."""
    a, b = WAIT.search(one), WAIT.search(two)
    if not a or not b or abs(int(a[1]) - int(b[1])) != 1:
        return None
    head, _, body = one.partition(b"\r\n\r\n")
    body = re.sub(rb'("wait": )%s\b' % a[1], rb"\g<1>" + b[1], body)
    body = re.sub(rb"(try again in )%s( seconds?)" % a[1], rb"\g<1>" + b[1] + rb"\g<2>", body)
    return head.replace(b"Retry-After: " + a[1], b"Retry-After: " + b[1]) + b"\r\n\r\n" + body


AGAIN: collections.Counter = collections.Counter()  # the routes that were asked once more, and how often


def looked(answer: bytes) -> tuple[bool, bool]:
    """What a player has seen of its browser until now: that it is there, and that it does not answer."""
    body = unpacked(answer)
    return b'"connected": true' in body, b"is not answering" in body


def differs(servers, door: bool, data: bytes, whole: bool = True) -> tuple[str, str, str] | None:
    """Asks both, and says where they differ. A route of new.txt is asked of Kotlin's server alone: it has to answer, and not with an error inside."""
    if feature := new_features.asked(data):
        said = receive(send(servers[1].port(door), data))
        if re.match(rb"HTTP/1\.[01] [1-4]\d\d ", said):
            return "new", feature.name, ""
        return "a new route", "(not asked)", said[:200].decode("latin-1")
    one, two = both(servers, door, data, whole)
    routes.note_bytes(data, one, two)
    found = difference(servers, one, two, data, door)
    if found and (wait := _a_second_later(one, two)):  # the seconds to wait after wrong PINs are counted down: one of them may be a second further
        found = difference(servers, wait, two, data, door)
        if found:  # "1 second" beside "2 seconds", or 10 beside 9 and so another length: not in the same moment again
            AGAIN["a wait"] += 1
            one, two = both(servers, door, data, whole)
            found = difference(servers, _a_second_later(one, two) or one, two, data, door)
    chosen = found and found[0] == "body" and b" /api/browser/select " in data.partition(b"\r\n")[0]
    if chosen and looked(one) != looked(two):  # status and headers are the same
        # Its player looks at the browser in its own moment, and this answer is made before that or after: "connected" is then true or false, and a browser that
        # has left "is not answering" until the next look. In both servers, each alone as well. Choosing it makes both look at once: after that they agree
        AGAIN["/api/browser/select"] += 1
        time.sleep(0.5)
        one, two = both(servers, door, data, whole)
        found = difference(servers, one, two, data, door)
    if found and found[0] == "headers" and data.startswith(b"HEAD ") and all(OF_A_BODY.fullmatch(x) for x in found[1:]):
        # the length or the name of a body that is not sent: it may hold the time, or an id made by chance. So the body is looked at
        data = b"GET " + data.removeprefix(b"HEAD ")
        one, two = both(servers, door, data)
        if one.partition(b"\r\n\r\n")[2] != two.partition(b"\r\n\r\n")[2]:
            found = difference(servers, one, two, data, door)
    if found and found[0] in ("body", "headers") and b"/api/log" in data.partition(b"\r\n")[0]:
        return None  # what each has said until now, in the order it came
    return found


class Found:
    """What differs, and how it is told."""

    def __init__(self, known: tuple[tuple[str, str, str], ...]):
        self.known, self.counted = known, 0
        self.new: list[tuple] = []
        self.meant: collections.Counter = collections.Counter()

    def note(self, name: str, where: str, one: str, two: str) -> None:
        if where == "new":
            self.meant[f"a route that only Kotlin has, not asked of Python: {one} (new.txt)"] += 1
            return
        for named, told, reason in self.known:
            if re.match(named, name) and re.match(told, f"{where}: {one} || {two}", re.S):
                self.meant[reason] += 1
                return
        self.new.append((name, where, one, two))

    def tell(self) -> int:
        short = lambda text, most: text if len(text) <= most else text[:most] + "..."  # noqa: E731
        for name, where, one, two in self.new[:SHOWN]:
            print(f"{short(ascii(name)[1:-1], 130)}: {where}\n    one: {short(ascii(one)[1:-1], 200)}  ||  two: {short(ascii(two)[1:-1], 200)}")
        if len(self.new) > SHOWN:
            print(f"and {len(self.new) - SHOWN} more")
        for reason, n in self.meant.items():
            print(f"known, {n} more: {reason}")
        for field, n in new_features.TAKEN.items():
            print(f"new, {n} times: {field}")
        routes.keep()
        print(f"asked once more: {sum(AGAIN.values())}")
        print(f"{self.counted} counted, {len(self.new)} differ")
        return 1 if self.new else 0


# -- who asks, and of what --------------------------------


def read_keys(file: str | None) -> dict[str, str]:
    lines = [line.split() for line in Path(file).read_text(encoding="utf-8").splitlines() if line.strip()] if file else []
    if len(lines) == 1 and len(lines[0]) == 1:
        return {**KEYS, "admin": lines[0][0]}
    if any(len(line) != 2 or line[0] not in KEYS for line in lines):
        sys.exit(f"{file}: a line is a name ({', '.join(KEYS)}) and its key")
    return KEYS | dict(lines)


def answer_of(server: Server, path: str, keys: dict) -> object:
    """What home's port of one of them says, as JSON; None: nothing of the kind."""
    try:
        return json.loads(receive(send(server.home, request("GET", path, f"X-Wax-Admin: {keys['admin']}"))).partition(b"\r\n\r\n")[2])
    except ValueError:
        return None


def start(words: str) -> tuple[list[Server], dict[str, str]]:
    """The command line, the same for paths.py: both servers and the keys."""
    p = argparse.ArgumentParser(description=words, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("one", "two"):
        p.add_argument(f"--{name}", type=int, required=True, metavar="PORT", help=f"home's port of server {name}")
        p.add_argument(f"--door-{name}", type=int, default=0, metavar="PORT", help="its port for outside")
    p.add_argument("--token", metavar="FILE", help="the keys that both know")
    a = p.parse_args()
    if bool(a.door_one) != bool(a.door_two):
        p.error("the door of both, or of none")
    sys.stdout.reconfigure(line_buffering=True)
    keys = read_keys(a.token)
    servers = [Server(a.one, a.door_one), Server(a.two, a.door_two)]
    for s in servers:
        for port in (s.home, s.door):
            with socket.socket() as look:
                if port and look.connect_ex(("127.0.0.1", port)):
                    print(f"nobody answers at port {port}", file=sys.stderr)
                    sys.exit(2)
        found = answer_of(s, "/api/backup", keys)
        s.folder = str(found.get("folder") or "").removesuffix("/backups") if isinstance(found, dict) else ""
    return servers, keys


def a_song(server: Server, keys: dict) -> tuple[int, int]:
    """A track and its album: one without compression if there is one, as a place in it is found by counting. 1 and 1 in an empty library."""
    found = answer_of(server, "/api/tracks?sort=title&limit=500", keys)
    tracks = found.get("tracks") or [] if isinstance(found, dict) else []
    t = next((t for t in tracks if str(t.get("codec", "")).startswith("pcm")), tracks[0] if tracks else {"id": 1, "album_id": 1})
    return t["id"], t["album_id"]


def rest(servers, keys: dict) -> None:
    """Until both have read the library and say so."""
    until = time.monotonic() + 30
    while time.monotonic() < until:
        states = [answer_of(s, "/api/status", keys) for s in servers]
        if all(isinstance(x, dict) and not x["scan"]["running"] and x["scan"]["finished_at"] for x in states):
            return
        time.sleep(0.2)


# -- the requests -----------------------------------------

GETS = """
/ /index.html /api/hello /api/status /api/setup /api/profiles /api/albums /api/albums/{album} /api/albums/999999999999 /api/albums/{album}/covers
/api/albums/{album}/details /api/tracks /api/tracks?sort=title&desc=1&limit=1&offset=1 /api/tracks?limit=9999999999 /api/catalog /api/search?q=song
/api/search?q=song&liked=1 /api/tags /api/labels /api/liked/tracks /api/history /api/history?limit=1&before=5 /api/history/usage /api/stats
/api/stats?days=7 /api/stats?days=99999999999 /api/stats/library /api/stats/listening?days=7&tz=60 /api/playing /api/renderers /api/player
/api/player/queue /api/player/art /api/playlists /api/playlists?track={song} /api/playlists/nothing_is_called_so /api/podcasts /api/podcasts/5
/auth/me /auth /auth/ /auth?why=out /auth?why=not_listed /auth/device /auth/device?why=press /auth/google /auth/google?for=device /auth/callback
/auth/callback?state=x&code=y /auth/nothing /jam /jam/page.js /jam/page.css /jam/font/michroma.woff2 /jam/now /jam/search?q=x /jam/nothing
/static/js/player.js /static/lab/ /static/lab /static/index.html /static/../server.py /static/%2e%2e/server.py /static/page-style.css /static/vendor
/art/abc-300.jpg /art/../x /media/{song}.wav /media/999999 /media/{song} /api/files/{song} /api/files/{song}.wav?small=1
/api/files/{song}.mp3?stream=1 /api/files/100000000005 /api/files/999999999999999999 /api/settings /api/libraries /api/fs /api/backup /api/update
/api/log /api/outside /api/discogs /api/jam /api/settings/jam /api/settings/podcasts /api/settings/small_stream /api/library/duplicates
/api/library/moved /api/library/trash /api/sets/suggestions /api/sets/draft?albums={album} /api/devicetest?udn=x&token=y /api/calibration?token=z
/api/tracks/{song}/waveform /api/tracks/{song}/meters /api/tracks/999999/waveform /api/tracks/999999/meters /api/tracks/1234567890123456/meters
/api/tracks/100000000005/waveform /devicetest/x /calibration/clicks.wav /api/nothing /api/status/ //api/status /%61pi/status /api/status;x /[ //[/x *
http://x/api/status /api/covers/image?u=http://x/y.jpg /api/backup/download/x.zip /api/settings?client=browser-number-1 /api/events?x /api/events
"""
LONG_PATHS = (4000, 32000)  # the second one is about the longest line that is taken. A pattern that calls itself for each part ends in the middle of it
METHODS = ("PUT", "DELETE", "OPTIONS", "TRACE", "CONNECT", "PATCH", "ANYTHING", "get")
MANY = "9" * 22
RANGES = ("bytes=0-99", "bytes=-5", "bytes=5-", "bytes=9000000-", "bytes=7-3", "bytes=0-1,4-5", f"bytes={MANY}-", f"bytes=-{MANY}", f"bytes=3-{MANY}", "x")
ZEROS = "0" * 32

# What is posted. Mostly what makes no sense; what does changes the same in both
POSTS = [
    ("/api/like", {"kind": "track", "id": "{song}", "liked": True}),
    ("/api/like", {"kind": "x", "id": 1}),
    ("/api/like", {"kind": "track", "id": "zz", "liked": True}),
    ("/api/like", {"kind": "track", "id": 999999999999, "liked": True}),
    *(("/api/like", body) for body in ({}, [], b"{", b"")),
    ("/api/albums/{album}/tags", {"tags": ["a", "B\u00e9"]}),
    ("/api/albums/{album}/tags", {"tags": "a"}),
    ("/api/albums/999999/tags", {"tags": []}),
    ("/api/playlists", {"name": "Two", "track_ids": ["{song}"]}),
    ("/api/playlists", {"name": ""}),
    ("/api/playlists/nothing_is_called_so/add", {"track_ids": [1]}),
    ("/api/player/volume", {"volume": 20}),
    ("/api/player/nothing", {}),
    ("/api/player/play", {"album_id": "x"}),
    ("/api/player/play", {"playlist": "nothing_is_called_so"}),
    ("/api/player/play", {"track_ids": 5}),
    ("/api/player/play", {"track_ids": [999999]}),
    ("/api/player/queue/add", {"track_ids": ["{song}", 999999]}),
    ("/api/player/queue/move", {"pos": 0}),
    ("/api/player/queue/remove", {"pos": 0}),
    ("/api/player/jump", {"seconds": "x"}),
    ("/api/player/seek", {"position": None}),
    ("/api/player/sleep", {"minutes": 5}),
    ("/api/player/repeat", {"mode": "zz"}),
    ("/api/player/incognito", {"on": True}),
    ("/api/history/1/play", {}),
    ("/api/history/99/play", {"resume": True}),
    ("/api/history/limit", {"mb": 7}),
    ("/api/outbox", {"server": "x", "now": 1, "before": 0, "lines": []}),
    ("/api/outbox", {}),
    ("/api/browser/sync", {"client": BROWSER, "tab": "t", "name": "A browser", "kind": "", "report": {}}),
    ("/api/browser/sync", {"client": "x"}),
    ("/api/browser/select", {"client": BROWSER, "tab": "t", "name": "A browser"}),
    ("/api/browser/bye", {"client": BROWSER, "tab": "t"}),
    ("/api/browser/bye", {}),
    ("/auth/join", {}),
    ("/auth/join", {"code": "x"}),
    ("/auth/join", {"secret": "s", "key": "k", "device": "d"}),
    ("/auth/join", []),
    ("/auth/device", {"x": 1}),
    ("/auth/nothing", {}),
    ("/jam/look", {"code": "x"}),
    ("/jam/look", {}),
    ("/jam/join", {"code": "x", "name": "y"}),
    ("/jam/join", []),
    ("/jam/add", {"song": "x"}),
    ("/jam/leave", {}),
    ("/api/renderers/power", {}),
    ("/api/renderers/power", {"udn": "x", "on": True}),
    ("/api/renderers/max_volume", {"udn": "x", "max_volume": 500}),
    *((f"/api/renderers/{what}", {"udn": "x"}) for what in ("select", "idle_sleep", "levelling")),
    ("/api/renderers/meters", {"udn": "x", "delay_ms": "y"}),
    ("/api/library/remove/plan", {"album_id": 999998, "keep_id": 999999}),
    ("/api/library/remove", {"album_id": "q"}),
    ("/api/library/trash/empty", {}),
    ("/api/library/nothing", {}),
    ("/api/settings/theme", {"theme": "blue-glow"}),
    ("/api/settings/theme", {"theme": "zz"}),
    ("/api/settings/queue_mode", {"mode": "zz"}),
    ("/api/settings/scan_check", {"minutes": 3}),
    ("/api/settings/scan_check", {"minutes": "x"}),
    ("/api/settings/jam", {"on": 1}),
    ("/api/settings/podcasts", {"on": "x"}),
    ("/api/jam/start", {}),
    ("/api/jam/away", {"guest": 1}),
    ("/api/podcasts/check", {}),
    ("/api/podcasts/bookmark", {"id": "x", "gone": True}),
    ("/api/podcasts/zz", {}),
    ("/api/profiles", {"name": "New"}),
    ("/api/profiles", {"name": "New", "admin": "x"}),
    ("/api/profiles", {"name": 5}),
    ("/api/profiles/main", {"name": "Myself"}),
    ("/api/profiles/nobody", {"name": "Myself"}),
    ("/api/profiles/nobody/remove", {}),
    ("/api/admin/unlock", {"pin": "1111"}),
    ("/api/admin/unlock", {"pin": PIN, "token": True}),
    ("/api/admin/pin", {"pin": "12"}),
    ("/api/admin/pin", {"pin": ""}),
    ("/api/outside/people", {"address": "x", "profile": "main"}),
    ("/api/outside/people", {"address": "third@example.com", "profile": "main"}),
    ("/api/outside/people/remove", {"address": "third@example.com"}),
    ("/api/outside/address", {"host": "https://x"}),
    ("/api/outside/invite", {"profile": "main"}),
    ("/api/outside/invite", {"profile": "zz"}),
    ("/api/outside/device", {"id": "x", "name": "y"}),
    ("/api/outside/browsers/remove", {"id": "x"}),
    ("/api/outside/idle/remove", {"ids": []}),
    ("/api/outside/nothing", {}),
    ("/api/outside/reserve", {}),
    ("/api/outside/reserve", {"code": "12345678"}),
    ("/api/outside/prove", {"device": "x", "random": "y", "at": 1}),
    ("/api/backup/settings", {"keep": "x"}),
    ("/api/backup/restore", {"name": "x"}),
    ("/api/backup/restore", {"name": "x", "confirm": "RESTORE"}),
    ("/api/backup/link", {"name": "../x"}),
    ("/api/backup/nothing", {}),
    ("/api/discogs/nothing", {}),
    ("/api/update/nothing", {}),
    ("/api/update", {"version": "9.9.9"}),
    ("/api/update/auto/not", {"version": "x"}),
    ("/api/sets", {}),
    ("/api/sets/refuse", {"place": "x"}),
    (f"/api/sets/{ZEROS}", {}),
    ("/api/sets/zz", {}),
    ("/api/calibration/tap", {"token": "x"}),
    ("/api/calibration/tap", {"token": "x", "at": 1}),
    ("/api/devicetest/start", {}),
    ("/api/devicetest/answer", {"udn": "x"}),
    ("/api/devicetest/stop", {"udn": "x"}),
    ("/api/libraries/add", {"path": "/nothing/there"}),
    ("/api/libraries/remove", {"name": "x"}),
    ("/api/albums/{album}/details", {"year": "x"}),
    ("/api/albums/{album}/details", {"title": "Anew"}),
    ("/api/albums/{album}/cover", {"url": "http://x"}),
    ("/api/albums/{album}/titles", {"undo": True}),
    ("/api/albums/999999/titles", {"files": True}),
    ("/api/albums/{album}/titles/find", {"title": 5}),
    ("/api/nothing", {}),
]
SAID = (  # a header that says who somebody is, or where they come from
    *(f"Origin: {v}" for v in ("https://other.example", "null")),
    *(f"Sec-Fetch-Site: {v}" for v in ("cross-site", "same-site", "none")),
    "X-Wax-Profile: x",
    "X-Wax-Admin: {admin}",
    "X-Forwarded-For: 192.168.1.1",
    "User-Agent: wax-player",
    "X-Wax-Key: short",
    "X-Wax-Key: " + "Q" * 43,
    "Cookie: __Host-wax_session=zz",
    "Cookie: __Host-wax_jam=zz",
    "Cookie: a=b; __Host-wax_refused=a2lt",
)
PROXIES = (  # what a proxy writes, and a page that came by the name for outside
    "X-Forwarded-For: 8.8.8.8",
    "X-Forwarded-For: 192.168.1.7",
    "Cf-Ray: 1",
    f"Forwarded: for=8.8.8.8;host={NAME}",
    "X-Real-Ip: unknown",
    f"Origin: https://{NAME}",
    f"Referer: https://{NAME}/x",
    f"X-Forwarded-Host: {NAME}",
)
ONLY_HOME = (
    ("/api/libraries/add", {"path": "/x"}),
    ("/api/backup/nothing", {}),
    ("/api/outside/switch", {"on": True}),
    ("/api/admin/pin", {"pin": "0000", "current": "x"}),
    ("/api/renderers/max_volume", {"udn": "x", "max_volume": 5}),
    ("/api/history/limit", {"mb": 250}),
    ("/api/update", {}),
    ("/api/library/trash/empty", {"confirm": "x"}),
    ("/api/outside/reserve", {}),
    ("/api/discogs/token", {"token": "x"}),
    ("/api/profiles/x/remove", {}),
)
LENGTHS = (  # (what is said of the length, what comes)
    ("bad length", ["Content-Length: x"], b"{}"),
    ("below zero", ["Content-Length: -3"], b"{}"),
    ("nothing", ["Content-Length: 0"], b""),
    ("too short", ["Content-Length: 50"], b'{"kind"'),
    ("much", ["Content-Length: 70000"], b"{" + b" " * 69999),
    ("said to be much", ["Content-Length: 99999999"], b"{}"),
    ("zeros", ["Content-Length: " + "0" * 29 + "2"], b"{}"),
    ("two lengths", ["Content-Length: 2", "Content-Length: 5"], b"{}"),
    ("under_score", ["Content-Length: 1_0"], b'{"a": 1}  '),
    ("no end", ["Content-Length: " + "9" * 18], b"{}"),
    ("deep", ["Content-Length: 60000"], b"[" * 60000),
)
KINDS = ("text/plain", "application/json; charset=utf-8", "APPLICATION/JSON", "application/x-www-form-urlencoded", None)
LONG = b"X-A: " + b"a" * 70000
LINES = (  # whole requests, as they go out
    ("nothing at all", b""),
    ("an empty line", b"\r\n"),
    ("one word", b"GET\r\n\r\n"),
    ("two words", b"GET /api/hello\r\n\r\n"),
    ("two words, posted", b"POST /x\r\n\r\n"),
    ("four words", b"GET / x HTTP/1.1\r\n\r\n"),
    ("version 9", b"GET / HTTP/9\r\n\r\n"),
    ("version 2.0", b"GET / HTTP/2.0\r\nHost: x\r\n\r\n"),
    ("version 0.9", b"GET / HTTP/0.9\r\nHost: x\r\n\r\n"),
    ("version 1.0", b"GET /api/hello HTTP/1.0\r\n\r\n"),
    ("no number", b"GET / HTTP/x.y\r\nHost: x\r\n\r\n"),
    ("bytes that are no text", b"GET /\x00\xff HTTP/1.1\r\nHost: x\r\n\r\n"),
    ("odd method", b"G\x01T /<b> HTTP/1.1\r\nHost: x\r\n\r\n"),
    ("long line", b"GET /" + b"a" * 70000 + b" HTTP/1.1\r\n\r\n"),
    ("long header", b"GET / HTTP/1.1\r\n" + LONG + b"\r\n\r\n"),
    ("headers of 40 KB", b"GET /api/hello HTTP/1.1\r\n" + (LONG[:8005] + b"\r\n") * 5 + b"\r\n"),
    ("headers of 31 KB", b"GET /api/hello HTTP/1.1\r\n" + (LONG[:7705] + b"\r\n") * 4 + b"\r\n"),
    ("120 headers", b"GET /api/hello HTTP/1.1\r\n" + b"X-A: a\r\n" * 120 + b"\r\n"),
    ("two requests", b"GET /api/hello HTTP/1.1\r\nHost: x\r\nConnection: keep-alive\r\n\r\nGET /auth HTTP/1.1\r\nHost: x\r\n\r\n"),
    ("asks first", b"POST /api/like HTTP/1.1\r\nHost: x\r\nExpect: 100-continue\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}"),
    ("folded", b"GET /api/hello HTTP/1.1\r\nHost: x\r\n y\r\nno header\r\nX-Forwarded-For: 8.8.8.8\r\n\r\n"),
    ("a lone CR", b"GET /api/hello HTTP/1.1\r\nHost: x\rX-A: b\r\n\r\n"),
    ("LF alone", b"GET /api/hello HTTP/1.1\nHost: x\n\n"),
    ("LF and CR LF", b"GET /api/hello HTTP/1.1\nHost: x\r\n\r\n"),
    ("a blank before the colon", b"GET /api/hello HTTP/1.1\r\nHost : x\r\n\r\n"),
    ("no end of the headers", b"GET /api/hello HTTP/1.1\r\nHost: x\r\n"),
    ("in pieces", b"POST /api/like HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\nContent-Type: application/json\r\n\r\n2\r\n{}\r\n0\r\n\r\n"),
)


def filled(value, song: int, album: int):
    """{song} and {album} become numbers."""
    if isinstance(value, dict):
        return {k: filled(v, song, album) for k, v in value.items()}
    if isinstance(value, list):
        return [filled(v, song, album) for v in value]
    if not isinstance(value, str):
        return value
    return {"{song}": song, "{album}": album}.get(value) or value.replace("{song}", str(song)).replace("{album}", str(album))


def asks(keys: dict[str, str], song: int, album: int, with_door: bool) -> list[Ask]:
    """All of them, in their order."""
    out: list[Ask] = []
    signed_in, other, leaves = (f"Cookie: __Host-wax_session={keys[k]}" for k in ("session", "other", "leaves"))
    device, device_leaves, device_gone = (f"X-Wax-Key: {keys[k]}" for k in ("device", "device_leaves", "device_gone"))
    admin, client, origin = f"X-Wax-Admin: {keys['admin']}", f"X-Wax-Client: {BROWSER}", f"Origin: https://{NAME}"
    fill = lambda value: filled(value, song, album)  # noqa: E731

    def home(name: str, data: bytes, **more):
        out.append(Ask(f"home {name}", False, data, **more))

    def door(name: str, data: bytes, **more):
        if with_door:
            out.append(Ask(f"door {name}", True, data, **more))

    def at_both(name: str, data: bytes, **more):
        door(name, data, **more)
        home(name, data, **more)

    short = lambda body: (body if isinstance(body, bytes) else json.dumps(body).encode())[:60].decode("latin-1")  # noqa: E731

    for path in map(fill, GETS.split()):
        for who, heads in (("stranger", ()), ("signed in", (signed_in, client)), ("another", (other,)), ("device", (device, client))):
            door(f"{who} GET {path}", request("GET", path, *heads))
        door(f"signed in HEAD {path}", request("HEAD", path, signed_in, client))
        home(f"GET {path}", request("GET", path))
        home(f"admin GET {path}", request("GET", path, admin, client))
        home(f"HEAD {path}", request("HEAD", path))
    for path in ("/", "/api/albums", "/static/js/player.js", "/api/catalog", "/api/nothing"):
        at_both(f"packed GET {path}", request("GET", path, signed_in, "Accept-Encoding: gzip"))
    for path in ("/auth/me", "/", "/api/hello", "/api/status", "/api/player", "/api/nothing"):
        door(f"device without its profile GET {path}", request("GET", path, device_gone, client))
    door("device without its profile POST /api/like", request("POST", "/api/like", device_gone, client, body={"kind": "track", "id": song, "liked": True}))
    for parts in LONG_PATHS:
        door(f"signed in, a path of {parts} parts", request("GET", "/static" + "/x" * parts, signed_in))
    for method in METHODS:
        for path in ("/", "/api/status", "/jam", "/auth/join"):
            at_both(f"{method} {path}", request(method, path, signed_in))
            at_both(f"{method} {path} with a body", request(method, path, body={"a": 1}))
    for r in RANGES:
        for path in map(fill, ("/media/{song}.wav", "/api/files/{song}.wav")):
            for method in ("GET", "HEAD"):
                at_both(f"{method} {path} {r[:20]}", request(method, path, signed_in, f"Range: {r}"))
    for h in ('If-None-Match: "x"', "If-None-Match: *", 'If-Match: "x"', "If-Match: *", 'If-Range: "x"'):
        at_both(f"a file, {h}", request("GET", f"/api/files/{song}.wav", signed_in, h, "Range: bytes=0-9"))
    for at in ("2.5-", "0:00:99-", "x-", "1-2"):
        home(f"from a time, {at}", request("GET", f"/media/{song}.wav", f"TimeSeekRange.dlna.org: npt={at}"))

    for path, body in ((fill(p), fill(b)) for p, b in POSTS):
        said = f"POST {path} {short(body)}"
        for who, heads in (("stranger", ()), ("signed in", (signed_in, client, origin)), ("device", (device, client))):
            if who == "stranger" or not path.startswith("/api/outside"):
                door(f"{who} {said}", request("POST", path, *heads, body=body))
        home(said, request("POST", path, client, body=body))
        home(f"admin {said}", request("POST", path, admin, client, "X-Wax-Profile: main", body=body))
    home("admin POST /api/setup/finish", request("POST", "/api/setup/finish", admin, body={"metadata_online": "x"}), rests=True)

    like = {"kind": "track", "id": song, "liked": False}
    for h in (h.replace("{admin}", keys["admin"]) for h in SAID):
        for who, heads in (("stranger", ()), ("signed in", (signed_in,))):
            door(f"{who} like, {h[:45]}", request("POST", "/api/like", h, *heads, body=like))
            door(f"{who} /auth, {h[:45]}", request("GET", "/auth?why=not_listed", h, *heads))
            door(f"{who} jam, {h[:45]}", request("POST", "/jam/look", h, *heads, body={"code": "q"}))
        home(f"like, {h[:45]}", request("POST", "/api/like", h, body=like))
    for h in PROXIES:
        for path in ("/api/status", "/api/settings", "/api/fs", "/api/log", "/api/backup", "/api/outside", "/api/jam", f"/media/{song}.wav", "/api/hello", "/"):
            home(f"admin GET {path}, {h}", request("GET", path, h, admin))
        for path, body in ONLY_HOME:
            home(f"admin POST {path}, {h}", request("POST", path, h, admin, body=body))
    for host in (NAME, "other.example", "nas.local:8780", "192.168.1.5", "8.8.8.8", "[::1]:1", "", None):
        home(f"Host {host}", request("GET", "/api/hello", host=host))
        home(f"Host {host} by a page", request("GET", "/api/hello", "Sec-Fetch-Site: same-origin", host=host))
        door(f"Host {host}", request("GET", "/auth/", host=host))

    for name, heads, data in LENGTHS:
        for path in ("/api/like", "/auth/join", "/jam/look", "/auth/device", "/api/player/play", "/auth/out", "/api/nothing"):
            door(f"stranger POST {path}, {name}", request("POST", path, *heads, body=data), whole=False)
            if path != "/auth/out":
                door(f"device POST {path}, {name}", request("POST", path, device, *heads, body=data), whole=False)
            home(f"POST {path}, {name}", request("POST", path, *heads, body=data), whole=False)
    for kind in KINDS:
        for path in ("/api/like", "/auth/join", "/jam/look", "/auth/device"):
            at_both(f"POST {path} as {kind}", request("POST", path, signed_in, body=like, kind=kind))
    upload = f"/api/albums/{album}/cover/upload"
    at_both("a picture that is none", request("POST", upload, admin, signed_in, body=b"no picture", kind="image/jpeg"))
    home("a picture said to be large", request("POST", upload, admin, "Content-Length: 99999999", body=b"x", kind="image/png"), whole=False)
    for name, data in LINES:
        at_both(name, data, whole=False)
    door("HEAD of the events", request("HEAD", "/api/events", signed_in, client))
    door("the events, by no browser", request("GET", "/api/events", signed_in))

    door("a device asks", request("GET", f"/auth/device?ask={'a' * 64}&device=My%20tablet%20%3Cb%3E"))
    for who, heads in (("stranger", ()), ("signed in", ())):
        cookie = f"Cookie: __Host-wax_asked={'a' * 64}.QSBkZXZpY2U" + (f"; __Host-wax_session={keys['session']}" if who == "signed in" else "")
        door(f"{who}, the question of a device", request("GET", "/auth/device", cookie, *heads))
        door(f"{who}, a press without its word", request("POST", "/auth/device", cookie, origin, body=b"word=x&answer=yes", kind=KINDS[3]))
    # those who leave, and come once more
    door("a device nobody knows signs out", request("POST", "/auth/out", "X-Wax-Key: " + "Q" * 43, body={}))
    for when in ("is forgotten", "is forgotten again"):
        home(f"an admin {when}", request("POST", "/api/admin/lock", f"X-Wax-Admin: {keys['admin_leaves']}", body={}))
    for who, key in (("signed in", leaves), ("device", device_leaves)):
        door(f"{who} GET /auth/me before", request("GET", "/auth/me", key))
        for when in ("signs out", "signs out again"):
            door(f"{who} {when}", request("POST", "/auth/out", key, origin if who == "signed in" else client, body={}))
        door(f"{who} GET /auth/me after", request("GET", "/auth/me", key))
    return out


def timed(port: int, data: bytes) -> str:
    """The first line of an answer, and how long it took: the best of three."""
    said, best = b"", 1e9
    for _ in range(3):
        began = time.perf_counter()
        said = receive(send(port, data))
        best = min(best, time.perf_counter() - began)
    return f"{said.partition(b'\r')[0].decode('latin-1')[:40]} in {best * 1000:.1f} ms"


def main() -> int:
    servers, keys = start(__doc__)
    found = Found(KNOWN)
    for ask in asks(keys, *a_song(servers[0], keys), with_door=bool(servers[0].door)):
        found.counted += 1
        if told := differs(servers, ask.door, ask.data, ask.whole):
            found.note(ask.name, *told)
        if "a path of" in ask.name:
            print(f"{ask.name}: {', '.join(timed(s.port(ask.door), ask.data) for s in servers)}")
        if ask.rests:
            rest(servers, keys)
    return found.tell()


if __name__ == "__main__":
    sys.exit(main())
