"""
wax-player: who a request comes from
There is no login: wax-player answers its home network, and what comes through a tunnel or a proxy the owner set up.
- known_host: the name in the address bar. A page of another site can make its own name lead to this machine, and would then be
  taken for wax-player's page. So a name counts only when nobody outside can own it, when the owner gave it (ALLOWED_HOSTS,
  PUBLIC_HOST), or when the page came by https: wax-player itself has no certificate, so a proxy of the owner's answered. Browsers
  say so with Sec-Fetch-Site, which they send only then and which a page cannot set. Not once outside has a port of its own.
- from_outside: from another network, straight or through a tunnel or a proxy. Refused there: anything that touches files, backups, updates,
  and what cannot be undone. Music, live events, players of browsers and work for
  ffmpeg have a share there, so that home always has its own.
"""

from __future__ import annotations

import contextlib
import ipaddress
import threading
from email.errors import MissingHeaderBodySeparatorDefect
from urllib.parse import urlsplit

from server import config

LOCAL_NAMES = (".local", ".localhost", ".localdomain", ".lan", ".home", ".home.arpa", ".internal", ".ts.net")
own_door = False  # outside has a port of its own now (server/door.py): the other one is for home alone
own_name = ""  # the name that leads to that port
HOME = [  # the addresses a home gives out itself, a VPN such as Tailscale among them; every other one is elsewhere
    ipaddress.ip_network(n)
    for n in ("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fe80::/10", "fc00::/7")
]
CLOUDFLARE_HEADERS = ("Cf-Connecting-Ip", "Cf-Ray", "Cf-Visitor", "Cf-Ipcountry")


def host_name(host: str) -> str:
    """'Nas.local:8780' -> 'nas.local'; '[::1]:8780' -> '::1'."""
    host = host.strip().lower()
    if host.startswith("["):
        return host[1:].partition("]")[0]
    return (host if host.count(":") > 1 else host.partition(":")[0]).rstrip(".")


def _is_address(name: str) -> bool:
    try:
        ipaddress.ip_address(name)
    except ValueError:
        return False
    return True


def _elsewhere(address: str) -> bool:
    ip = ipaddress.ip_address(address)
    ip = getattr(ip, "ipv4_mapped", None) or ip  # "::ffff:192.168.1.5"
    return not any(ip.version == n.version and ip in n for n in HOME)


def came_from(headers, address: str) -> None:
    """The connection's own address, written where a proxy would write it: `from_outside` then knows it too, wherever it is asked.
    Only one from elsewhere: the others are home, or a proxy's."""
    if _is_address(address) and _elsewhere(address):
        headers["X-Forwarded-For"] = address  # one more, next to those that are there


class Share:
    """How many requests from outside may do something long at once."""

    def __init__(self, most: int):
        self.most, self.now, self._lock = most, 0, threading.Lock()

    def enter(self) -> bool:
        with self._lock:
            if self.now >= self.most:
                return False
            self.now += 1
            return True

    def leave(self) -> None:
        with self._lock:
            self.now -= 1


def known_host(headers) -> bool:
    if own_door:
        return all(_leads_home(name) for name in _names(headers))
    name = host_name(headers.get("Host") or "")
    if not name or "." not in name or _is_address(name) or name.endswith(LOCAL_NAMES):
        return True  # no Host: not a browser
    return bool(headers.get("Sec-Fetch-Site")) or _given(name)


def _given(name: str) -> bool:
    return name in {host_name(h) for h in (*config.ALLOWED_HOSTS.split(","), config.PUBLIC_HOST) if h.strip()}


def _leads_home(name: str) -> bool:
    """Once outside has a port of its own. An IPv4 address of the internet is the house as seen from there: a port that was opened once."""
    if _is_address(name) and "." in name:
        return not _elsewhere(name) or _given(name)
    return "." not in name or name.endswith(LOCAL_NAMES) or _given(name)


def left_out(headers, outside: str) -> str:
    """The name this page was opened by, when home's port will not answer to it any more once `outside` leads to a port of its own."""
    return outside if opened_by(headers, outside) else next((name for name in _names(headers) if not _leads_home(name)), "")


def opened_by(headers, name: str) -> bool:
    """Whether the page was opened by this name. A proxy may write another one as the Host: the browser says it too."""
    found = _names(headers)
    for h in ("Origin", "Referer"):
        with contextlib.suppress(ValueError):  # no address at all
            found.append(host_name(urlsplit(headers.get(h) or "").netloc))
    return bool(name) and name in found


def elsewhere(headers) -> bool:
    """Home's port, asked by somebody whom the port for outside is made for."""
    if not own_door:
        return False
    below = headers.get_payload()
    if any(isinstance(d, MissingHeaderBodySeparatorDefect) for d in headers.defects) or (below and isinstance(below, str)):
        return True  # the headers ended early: what a proxy wrote below that line is lost
    if from_outside(headers):
        return True
    return opened_by(headers, own_name)


def _told(headers, what: str, *others: str) -> list[str]:
    """What proxies say, in these headers and in `Forwarded` under that word."""
    found = [a for h in others for v in headers.get_all(h) or [] for a in v.split(",")]
    for v in headers.get_all("Forwarded") or []:
        for part in v.replace(",", ";").split(";"):
            key, _, value = part.strip().partition("=")
            if key.lower() == what:
                found.append(value.strip('"'))
    return [host_name(a) for a in found if a.strip()]


def _names(headers) -> list[str]:
    """The names it was asked by, here and at the proxies in front."""
    return _told(headers, "host", "Host", "X-Forwarded-Host")


def _forwarded_for(headers) -> list[str]:
    return _told(headers, "for", "X-Forwarded-For", "X-Real-Ip")


def from_outside(headers) -> bool:
    """Through Cloudflare, or through another proxy for someone on another network."""
    if any(headers.get(h) for h in CLOUDFLARE_HEADERS):
        return True
    return any(not _is_address(a) or _elsewhere(a) for a in _forwarded_for(headers))
