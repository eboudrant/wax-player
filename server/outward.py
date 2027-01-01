"""The one way out to an address that a person typed or a feed named (podcasts: the page, the feed, its picture, an episode).

The server stands in the home network, so such an address could send it to the router, to the NAS or to itself. Nothing else in the server may
fetch one: no urlopen, no ffmpeg, no library (tests/test_outward.py looks for a second way). Every address, each redirect's too, goes the same way:

- https at port 443 only, by a name, without a user and a password in it. An http address is asked by https;
- the name is looked up once, for IPv4 only: a device at home often has an IPv6 address that the whole world could reach. Every answer has to be
  a public address, and the line goes to the very one that was looked at. TLS then checks that the other side is who the name says;
- no proxy, no cookies, nothing of ours along but the plain name of the program, no redirect followed unseen;
- limits for the size, unpacked too, for the whole time with the lookup in it, and for silence.

A program that runs the server inside itself may make the secured line by its own means (lines_by), for a Python without ssl. All of the above
stays here: it is told which address to call and whose certificate to ask for, and gives back a line that carries plain bytes.

None of it can be turned off: there is no setting and no argument for it. What went wrong is said in a few words of ours (Refused.why), never
with the address, which may hold somebody's key, and never whether something at home answered."""

from __future__ import annotations

import contextlib
import dataclasses
import functools
import http.client
import ipaddress
import re
import socket
import threading
import time
import urllib.parse
import zlib
from collections.abc import Callable

from server import signin

try:
    import ssl
except ImportError:  # a Python without it: see lines_by
    ssl = None

LONGEST = 2000  # characters of an address
REDIRECTS = 5
SILENCE = 20  # seconds without a byte
TRIED = 3  # addresses of one name
PIECE = 64 * 1024
USER_AGENT = "wax-player-podcasts"  # not what the server calls itself elsewhere: the port for outside refuses it, so it never talks to itself

WHY = {
    "address": "This is not an address that can be read",
    "nothing": "Nothing answered there",  # also when the address is one at home
    "gone": "There is nothing at this address any more",
    "answer": "The answer could not be read",
    "big": "This is too large",
    "slow": "It took too long",
    "broken": "The answer broke off",
    "busy": "Too much is being fetched just now",
}


class Refused(Exception):
    """`why`: one of WHY. Nothing of the address or of the other side's words."""

    def __init__(self, why: str):
        super().__init__(WHY[why])
        self.why = why


@dataclasses.dataclass(frozen=True)
class Kind:
    most: int  # bytes, counted as they come and after unpacking
    seconds: float  # until the answer begins, or until all of it is there
    whole: bool  # which of the two
    packed: bool  # gzip is taken
    room: threading.BoundedSemaphore  # how many at once


_looks = threading.BoundedSemaphore(2)
PAGE = Kind(2_000_000, 30, True, True, _looks)
FEED = Kind(10_000_000, 30, True, True, _looks)
PICTURE = Kind(15_000_000, 30, True, False, threading.BoundedSemaphore(2))  # of its own: a slow picture must not hold up a feed
COVER = Kind(5_000_000, 8, True, False, threading.BoundedSemaphore(2))  # of what plays from another source: a page waits for it
EPISODE = Kind(1_000_000_000, 30, False, False, threading.BoundedSemaphore(4))

SOUND = Kind(600_000_000, 1800, True, False, threading.BoundedSemaphore(1))  # all of an episode, for its outline (server/episodewave.py)

_SAFE = "".join(map(chr, range(0x21, 0x7F)))  # what stays as it is in an address
_LABEL = re.compile(r"[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")


def _read(address: str) -> tuple[str, str]:
    """(name, what is asked there) of an address that may be tried."""
    if not isinstance(address, str) or len(address) > LONGEST or re.search(r"[\x00-\x20\x7f\\]", address):
        raise Refused("address")
    try:
        parts = urllib.parse.urlsplit(address)
        port = parts.port
        host = (parts.hostname or "").encode("idna").decode("ascii").lower().removesuffix(".")
        target = urllib.parse.quote(parts.path or "/", safe=_SAFE) + (f"?{urllib.parse.quote(parts.query, safe=_SAFE)}" if parts.query else "")
    except ValueError:  # UnicodeError is one
        raise Refused("address") from None
    if parts.scheme not in ("https", "http") or "@" in parts.netloc or port not in (None, 443, 80 if parts.scheme == "http" else 443):
        raise Refused("address")
    labels = host.split(".")
    # a last part that begins with a digit is no name but an address, in one of the ways to write one
    if len(host) > 253 or len(labels) < 2 or not all(map(_LABEL.fullmatch, labels)) or labels[-1][0].isdigit():
        raise Refused("address")
    if host == signin.host().removesuffix("."):
        raise Refused("nothing")  # ourselves, by way of the internet
    if len(target) > 3 * LONGEST or not target.startswith("/"):
        raise Refused("address")
    return host, target


def _left(until: float) -> float:
    left = until - time.monotonic()
    if left <= 0:
        raise Refused("slow")
    return left


def _look_up(host: str) -> list[str]:
    return [str(a[4][0]) for a in socket.getaddrinfo(host, 443, socket.AF_INET, socket.SOCK_STREAM)]


def _public(host: str, until: float) -> list[str]:
    """The addresses of a name, all of them public ones."""
    found: list[str] = []

    def ask():
        with contextlib.suppress(OSError, UnicodeError):
            found.extend(_look_up(host))

    asking = threading.Thread(target=ask, daemon=True)  # a lookup has no time limit of its own
    asking.start()
    asking.join(_left(until))
    if asking.is_alive():
        raise Refused("slow")
    for a in found:
        ip = ipaddress.ip_address(a)
        if ip.version != 4 or not ip.is_global or ip.is_multicast:  # not "not is_private": some are neither
            raise Refused("nothing")
    if not found:
        raise Refused("nothing")
    return list(dict.fromkeys(found))[:TRIED]


def _dial(ip: str, seconds: float) -> socket.socket:
    return socket.create_connection((ip, 443), timeout=seconds)


def _is_ourselves(sock: socket.socket) -> bool:
    return sock.getpeername()[0] == sock.getsockname()[0]


def _is_our_own(ip: str) -> bool:
    """The same before anything is sent: from which address would we call it?"""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.connect((ip, 443))  # nothing goes out
        return _is_ourselves(sock)


class _InTime:
    """Each read has what is left of the whole time, and never more than SILENCE."""

    until = 0.0

    def recv_into(self, *args, **kwargs):
        self.settimeout(min(SILENCE, _left(self.until)))
        return super().recv_into(*args, **kwargs)


class _Given(_InTime, socket.socket):
    """A line that lines_by made."""


if ssl:

    class _Timed(_InTime, ssl.SSLSocket):
        pass


_make: Callable[[str, str, float], socket.socket] | None = None


def lines_by(make: Callable[[str, str, float], socket.socket]) -> None:
    """`make(ip, name, seconds)` makes each line from now on, not Python's ssl. Said once, before anything is answered. It calls
    port 443 of that very `ip`, by TLS, with the certificate checked against `name` as a browser does, through no proxy,
    and raises an error when any of it fails, in time; its words are repeated nowhere. It gives one end of a socket pair: what is written there
    goes to the other side, what comes is read there, and the line ends when this end is closed."""
    global _make
    if _make:
        raise RuntimeError("there is a way already")
    _make = make


@functools.cache
def _tls() -> ssl.SSLContext:
    context = ssl.create_default_context()
    context.sslsocket_class = _Timed
    return context


def _given(ip: str, host: str, until: float) -> _Given:
    if _is_our_own(ip):
        raise Refused("nothing")
    seconds = min(SILENCE, _left(until))
    try:
        made = _make(ip, host, seconds)
        if ssl and isinstance(made, ssl.SSLSocket):  # bare, it would carry everything unsecured
            made.close()
            raise TypeError
        line = _Given(fileno=made.detach())
    except Exception:  # another program's: whatever it is
        raise OSError("no line") from None
    line.until = until
    line.settimeout(seconds)
    return line


def _connect(host: str, until: float) -> _InTime:
    for ip in _public(host, until):
        sock = None
        try:
            if _make:
                return _given(ip, host, until)
            if not ssl:
                break
            sock = _dial(ip, min(SILENCE, _left(until)))
            if _is_ourselves(sock):
                raise Refused("nothing")
            sock.settimeout(min(SILENCE, _left(until)))
            line = _tls().wrap_socket(sock, server_hostname=host)
            line.until = until
            return line
        except (OSError, Refused) as e:
            if sock:
                sock.close()
            if isinstance(e, Refused):
                raise
    _left(until)
    raise Refused("nothing")


class _Connection(http.client.HTTPConnection):
    """Speaks over the line it is given, which is secured, and never opens one by itself."""

    default_port = 443

    auto_open = 0

    def connect(self):
        raise Refused("nothing")


class Answer:
    """What came back: `at`, the address after the redirects (it may hold somebody's key too),
    `status` (200, 206, 304 or 416), `headers`, and its bytes with read() until b"". To be closed."""

    def __init__(self, kind: Kind, at: str, line: _InTime, connection: http.client.HTTPConnection, response: http.client.HTTPResponse):
        self.at, self.status, self.headers = at, response.status, response.headers
        self._kind, self._line, self._connection, self._response, self._closed = kind, line, connection, response, False
        self._come = self._packed = 0
        self._unpack = None
        self._empty = self.status in (304, 416)  # they say something, and bring nothing
        if self._empty:
            return
        packing = (response.headers.get("Content-Encoding") or "identity").strip().lower()
        if packing != "identity":
            if not kind.packed or packing not in ("gzip", "x-gzip"):
                raise Refused("answer")
            self._unpack = zlib.decompressobj(31)
        if (response.length or 0) > kind.most:
            raise Refused("big")

    def _raw(self) -> bytes:
        if not self._kind.whole:  # an episode may take hours, but each piece has to come in time: not only some byte beside it
            self._line.until = time.monotonic() + SILENCE
        try:
            data = self._response.read1(PIECE)
        except TimeoutError:
            raise Refused("slow") from None
        except (OSError, http.client.HTTPException, ValueError):
            raise Refused("broken") from None
        if not data and self._response.length:
            raise Refused("broken")  # less than was said
        self._packed += len(data)
        if self._packed > self._kind.most:
            raise Refused("big")
        return data

    def _unpacked(self) -> bytes:
        data = b""
        while not data:
            if self._unpack.eof:
                if self._unpack.unused_data or self._raw():
                    raise Refused("answer")  # something more behind it
                break
            packed = self._unpack.unconsumed_tail or self._raw()
            if not packed and not self._packed:
                break  # nothing at all is no broken gzip
            try:
                data = self._unpack.decompress(packed, PIECE)
            except zlib.error:
                raise Refused("answer") from None
            if not packed and not data:
                raise Refused("broken")
        return data

    def read(self) -> bytes:
        """The next piece, PIECE bytes at most."""
        if self._empty:
            return b""
        data = self._unpacked() if self._unpack else self._raw()
        self._come += len(data)
        if self._come > self._kind.most:
            raise Refused("big")
        return data

    def close(self) -> None:
        if not self._closed:
            self._closed = True
            self._kind.room.release()
            self._response.close()
            self._connection.close()

    def __enter__(self) -> Answer:
        return self

    def __exit__(self, *_) -> None:
        self.close()


def _ask(address: str, kind: Kind, headers: dict[str, str], until: float) -> tuple[str, _InTime, http.client.HTTPConnection, http.client.HTTPResponse]:
    for _ in range(REDIRECTS + 1):
        host, target = _read(address)
        line = _connect(host, until)
        connection = _Connection(host, 443)
        connection.sock = line
        try:
            connection.request("GET", target, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip" if kind.packed else "identity", **headers})
            response = connection.getresponse()
            if response.status not in (301, 302, 303, 307, 308):
                return f"https://{host}{target}", line, connection, response
            to = response.headers.get("Location") or ""
            address = urllib.parse.urljoin(f"https://{host}{target}", to.encode("latin-1").decode("utf-8"))
        except TimeoutError:
            connection.close()
            raise Refused("slow") from None
        except (OSError, http.client.HTTPException, ValueError):
            connection.close()
            raise Refused("answer") from None
        except BaseException:
            connection.close()
            raise
        response.close()
        connection.close()
        if not to:
            raise Refused("answer")
    raise Refused("answer")  # round and round


def open(address: str, kind: Kind, headers: dict[str, str] | None = None) -> Answer:
    """Asks there. `headers`: Range, If-None-Match and the like, None for one that is not known; never anything of ours."""
    until = time.monotonic() + kind.seconds
    if not kind.room.acquire(timeout=kind.seconds if kind.whole else 0):
        raise Refused("busy")
    connection = response = None
    try:
        at, line, connection, response = _ask(address, kind, {k: v for k, v in (headers or {}).items() if v is not None}, until)
        if response.status in (404, 410):
            raise Refused("gone")
        if response.status not in (200, 206, 304, 416):
            raise Refused("answer")
        return Answer(kind, at, line, connection, response)
    except BaseException:
        if response:
            response.close()
        if connection:
            connection.close()
        kind.room.release()
        raise


def fetch(address: str, kind: Kind, headers: dict[str, str] | None = None) -> tuple[int, http.client.HTTPMessage, bytes]:
    """All of a page, a feed or a picture: (status, headers, bytes)."""
    with open(address, kind, headers) as answer:
        return answer.status, answer.headers, b"".join(iter(answer.read, b""))
