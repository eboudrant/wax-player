"""How the server asks the services on the internet that it knows by name: MusicBrainz, the cover shops, Discogs, Google, GitHub.

One way for all of them, `ask`, with what each has to be sure of:
- https, at each step: an answer that leads on somewhere else is looked at before anybody is asked there, and with a list of `hosts` it may lead to
  these only. With a token or a secret along, `follow=False`: it goes to the one address that it is meant for;
- an end to the size of every answer;
- whatever goes wrong on the line is an OSError (`Broken`), so that who asks has one kind to think of. An answer that says no is urllib's HTTPError, read
  and closed already: its words are in `body`.

Addresses that a person typed or a feed named go out by server/outward.py only, which is far stricter. Devices and other servers at home have
ways of their own."""

from __future__ import annotations

import functools
import http.client
import json
import urllib.error
import urllib.parse
import urllib.request
from typing import IO

try:
    import ssl
except ImportError:  # a Python without it: see outward.lines_by
    ssl = None

PIECE = 256 * 1024
MOST = 8_000_000  # bytes of an answer, where who asks says nothing smaller


class TooLong(ValueError):
    pass


class Broken(OSError):
    """The answer could not be read, or it leads where it may not. No words of the other side."""


def allowed(url: str, hosts: tuple[str, ...] | None = None) -> bool:
    """https, and at one of these hosts or under it."""
    try:
        u = urllib.parse.urlsplit(url)
        host = (u.hostname or "").lower()
    except ValueError:
        return False
    return u.scheme == "https" and bool(host) and (hosts is None or any(host == h or host.endswith("." + h) for h in hosts))


class _Steps(urllib.request.HTTPRedirectHandler):
    """Where an answer leads on to, looked at before it is asked."""

    def __init__(self, hosts: tuple[str, ...] | None, follow: bool):
        self.hosts, self.follow = hosts, follow

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not self.follow:
            return None  # said as the HTTPError that it is then
        if not allowed(newurl, self.hosts):
            fp.close()
            raise Broken("the answer leads to another place")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


@functools.cache
def _tls() -> ssl.SSLContext:
    """The same checks as Python's own, with the certificates read once and not for each question."""
    return ssl.create_default_context()


def _open(req: urllib.request.Request, timeout: float, hosts: tuple[str, ...] | None, follow: bool):
    ways = [_Steps(hosts, follow)] + ([urllib.request.HTTPSHandler(context=_tls())] if ssl else [])
    return urllib.request.build_opener(*ways).open(req, timeout=timeout)


def _read(answer, most: int) -> bytes:
    data = answer.read(most + 1)
    if len(data) > most:
        raise TooLong("a longer answer than is read")
    if getattr(answer, "length", 0):
        raise Broken("the answer broke off")  # less than it said
    return data


def _copy(answer, most: int, to: IO[bytes]) -> bytes:
    got = 0
    while piece := answer.read(min(PIECE, most + 1 - got)):
        got += len(piece)
        if got > most:
            raise TooLong("a longer answer than is read")
        to.write(piece)
    if getattr(answer, "length", 0):
        raise Broken("the answer broke off")
    return b""


def _is_local(url: str) -> bool:
    return urllib.parse.urlsplit(url).scheme == "http" and urllib.parse.urlsplit(url).hostname == "127.0.0.1"  # a pretend service of the tests


def ask(
    req: urllib.request.Request, timeout: float = 20, most: int = MOST, hosts: tuple[str, ...] | None = None, follow: bool = True, to: IO[bytes] | None = None
):
    """(status, headers, bytes) of an answer that says yes. `to`: a file that its bytes are written into, as they come, and not kept in memory."""
    if not allowed(req.full_url, hosts) and not _is_local(req.full_url):
        raise Broken("not an address that is asked")
    try:
        with _open(req, timeout, hosts, follow) as r:
            return getattr(r, "status", 200), getattr(r, "headers", {}), _copy(r, most, to) if to else _read(r, most)
    except urllib.error.HTTPError as e:
        try:
            e.body = e.read(min(most, 1_000_000))
        except (OSError, ValueError, http.client.HTTPException):
            e.body = b""
        finally:
            e.close()
        raise
    except http.client.HTTPException as e:
        raise Broken(f"the answer could not be read ({type(e).__name__})") from None


def parsed(data: bytes):
    """JSON. What is none is a ValueError, also when it is brackets without end."""
    try:
        return json.loads(data)
    except RecursionError:
        raise ValueError("an answer that cannot be read") from None
