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

import ipaddress
import threading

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
    name = host_name(headers.get("Host") or "")
    if not name or "." not in name or _is_address(name) or name.endswith(LOCAL_NAMES):
        return True  # no Host: not a browser
    if headers.get("Sec-Fetch-Site") and not own_door:
        return True
    return name in {host_name(h) for h in (*config.ALLOWED_HOSTS.split(","), config.PUBLIC_HOST) if h.strip()}


def elsewhere(headers) -> bool:
    """Home's port, asked by somebody whom the port for outside is made for."""
    return own_door and (from_outside(headers) or bool(own_name) and host_name(headers.get("Host") or "") == own_name)


def _forwarded_for(headers) -> list[str]:
    found = [a for h in ("X-Forwarded-For", "X-Real-Ip") for v in headers.get_all(h) or [] for a in v.split(",")]
    for v in headers.get_all("Forwarded") or []:
        for part in v.replace(",", ";").split(";"):
            key, _, value = part.strip().partition("=")
            if key.lower() == "for":
                found.append(value.strip('"'))
    return [host_name(a) for a in found if a.strip()]


def from_outside(headers) -> bool:
    """Through Cloudflare, or through another proxy for someone on another network."""
    if any(headers.get(h) for h in CLOUDFLARE_HEADERS):
        return True
    return any(not _is_address(a) or _elsewhere(a) for a in _forwarded_for(headers))
