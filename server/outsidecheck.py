"""
wax-player: where the address for outside leads (Settings > Wax Everywhere)
A proxy or a router may still send that name to home's port, or nowhere. So this server asks its own address, as a browser would, with a number
that nobody else knows, and looks at which of its two ports that number arrives. What the answer says does not matter: anybody could write it.
- It asks the name typed in Settings and no other: each of its addresses by https, and by http at port 80 and at home's port, for a door
  that was opened once. It follows no redirect, goes through no proxy of this machine, and says nothing but that number.
- It sees the way from inside the house only. Many routers do not lead back to their own home, and a name may lead elsewhere from there: then
  the answer is that it could not be checked, never that all is well.
"""

from __future__ import annotations

import contextlib
import http.client
import ipaddress
import secrets
import socket
import threading
import time

from server import config

try:
    import ssl
except ImportError:  # a Python without it: nothing is checked then
    ssl = None

HTTPS, HTTP = 443, 80
SECONDS = 6  # for one address to answer
LONGEST = 9  # for all of it, also when an answer drips in
MOST_ADDRESSES = 4

_one = threading.Lock()  # one check at a time
_asked: dict[str, set] = {}  # the numbers on their way -> the ports they came to: "home", "outside"
last: dict = {}  # what the last one found


class Busy(ValueError):
    pass


def seen(path: str, port: str) -> None:
    """Every GET passes here, at both ports, before anything else is looked at."""
    if _asked and (came := _asked.get(path.partition("?check=")[2])) is not None:
        came.add(port)


def look(host: str) -> dict:
    """{"host", "found", "port", "status", "trusted", "at"}. `found`:
    home: it came to home's port, by `port`; outside: to the right one, by every way; partly: by one, but another could not be looked at, or
    somebody is there at `port`; inside: to the right one, but the name leads straight into the house here; other: somebody else answered, with
    `status`; no_name: nobody knows this name; nothing: nobody answered. `trusted`: no browser will mind the certificate, as far as it was seen."""
    if not ssl:
        raise Busy("it cannot be checked here: this Python has no https")
    if not _one.acquire(blocking=False):
        raise Busy("it is being checked already")
    try:
        found = {"host": host, "port": 0, "status": 0, "trusted": True, **_look(host), "at": time.time()}
        last.clear()
        last.update(found)
        return found
    finally:
        _one.release()


def _look(host: str) -> dict:
    until = time.monotonic() + LONGEST
    addresses: list[str] = []
    _together([lambda: addresses.extend(_addresses(host))], until)
    if not addresses:
        return {"found": "no_name"}
    addresses = list(addresses)  # a late answer adds nothing any more
    ways = [_Way(host, address, port) for address in addresses[:MOST_ADDRESSES] for port in dict.fromkeys((HTTPS, HTTP, config.HTTP_PORT))]
    _asked.update({w.number: w.came for w in ways})
    try:
        _together([w.go for w in ways], until)
    finally:
        for w in ways:
            w.stop()
            _asked.pop(w.number, None)
    if home := next((w for w in ways if "home" in w.came), None):
        return {"found": "home", "port": home.port}
    front = [w for w in ways if w.port == HTTPS]
    if other := next((w for w in front if w.answered and not w.came), None):
        return {"found": "other", "status": other.status}
    right = [w for w in front if w.came]
    if not right:
        return {"found": "nothing"}
    trusted = all(w.trusted for w in right)
    if any(w.near for w in right):
        return {"found": "inside", "trusted": trusted}
    somebody = any(w.answered and not w.near for w in ways if w.port == config.HTTP_PORT)  # somebody is there, but did not hand the number on
    every = len(right) == len(front) and len(addresses) <= MOST_ADDRESSES and all(w.done for w in ways)
    return {"found": "outside" if every and not somebody else "partly", "trusted": trusted, "port": config.HTTP_PORT if somebody else 0}


def _addresses(host: str) -> list[str]:
    try:
        found = socket.getaddrinfo(host, HTTPS, type=socket.SOCK_STREAM)
    except (OSError, UnicodeError):
        return []
    return list(dict.fromkeys(str(f[4][0]) for f in found))


def _near(here: str, there: str) -> bool:
    """No router in between: an address of the house, or one of the internet (IPv6) that this machine or its neighbour has."""
    a, b = (ipaddress.ip_address(x.partition("%")[0]) for x in (here, there))
    return not b.is_global or a == b or (b.version == 6 and int(a) >> 64 == int(b) >> 64)


def _connect(address: str, port: int) -> socket.socket:
    return socket.create_connection((address, port), timeout=SECONDS)


def _together(tasks: list, until: float) -> None:
    threads = [threading.Thread(target=t, name="outside-check", daemon=True) for t in tasks]
    for t in threads:
        t.start()
    for t in threads:
        t.join(max(0, until - time.monotonic()))


class _Way:
    """One address of the name, at one port."""

    def __init__(self, host: str, address: str, port: int):
        self.host, self.address, self.port = host, address, port
        self.number, self.came = secrets.token_urlsafe(24), set()
        self.answered, self.status, self.trusted, self.near = False, 0, True, False
        self.done = self._stopped = False
        self._socket: socket.socket | None = None

    def go(self) -> None:
        with contextlib.suppress(OSError, ValueError, http.client.HTTPException):
            try:
                self._ask()
            except ssl.SSLCertVerificationError:  # where it leads matters all the same, and nothing is told there
                self.trusted = False
                self._ask()
        self.done = not self._stopped

    def _ask(self) -> None:
        if self._stopped:
            return
        self._socket = s = _connect(self.address, self.port)
        with s:
            self.near = _near(s.getsockname()[0], self.address)
            if self.near and self.port == config.HTTP_PORT:
                return  # at home that port is open, as it should be: it says nothing of the internet
            self.answered = True
            secure = self.port == HTTPS
            c = http.client.HTTPConnection(self.host, self.port)
            c.sock = self._socket = _secured(s, self.host, self.trusted) if secure else s  # another one: the first is empty then
            name = self.host if self.port in (HTTPS, HTTP) else f"{self.host}:{self.port}"
            if self._stopped:  # meanwhile
                return c.sock.close()
            with c.sock:
                c.request("GET", f"/api/hello?check={self.number}", headers={"Host": name, "User-Agent": "wax-player", "Connection": "close"})
                self.status = c.getresponse().status

    def stop(self) -> None:
        """An answer that never ends is not waited for."""
        self._stopped = True
        if self._socket:
            with contextlib.suppress(OSError):
                self._socket.shutdown(socket.SHUT_RDWR)


def _secured(s: socket.socket, host: str, strict: bool) -> socket.socket:
    context = ssl.create_default_context()
    if not strict:
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
    return context.wrap_socket(s, server_hostname=host)
