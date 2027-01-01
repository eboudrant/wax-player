"""
SSDP: active M-SEARCH and a passive NOTIFY listener (UDP sockets, standard library).
The Evo 150 SE ignores M-SEARCH but announces itself with NOTIFY, so both are needed (docs/PLAN.md, Phase 0).
Sockets are bound to a concrete LAN IP: with two interfaces on one subnet, macOS refuses multicast from 0.0.0.0.
Every network of the house is searched (lan_ips), not the system's preferred one: on a NAS with a VPN that one is the VPN.
"""

from __future__ import annotations

import ipaddress
import re
import socket
import struct
import sys
import threading
import time
import urllib.parse
from collections.abc import Callable

GROUP = ("239.255.255.250", 1900)


def local_ip_towards(host: str = "239.255.255.250") -> str:
    """The local IP the OS would use to reach host (no packet is sent)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((host, 9))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


# ioctl requests (address, flags) and the flags read, for Linux and macOS
_SIOCGIFADDR, _SIOCGIFFLAGS = (0xC0206921, 0xC0206911) if sys.platform == "darwin" else (0x8915, 0x8913)
_UP, _LOOPBACK, _POINT_TO_POINT = 0x1, 0x8, 0x10
_VIRTUAL = ("docker", "br-", "veth", "virbr", "cni", "vmnet", "bridge")  # containers' and virtual machines' own networks


def _interfaces() -> list[tuple[str, str, int]]:
    """(name, IPv4 address, flags) of the network interfaces that have one; [] where the system cannot be asked."""
    try:
        import fcntl
    except ImportError:  # Windows
        return []
    out = []
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        for _, name in socket.if_nameindex():
            req = struct.pack("256s", name.encode()[:15])
            try:
                address = socket.inet_ntoa(fcntl.ioctl(s.fileno(), _SIOCGIFADDR, req)[20:24])
                flags = struct.unpack("H", fcntl.ioctl(s.fileno(), _SIOCGIFFLAGS, req)[16:18])[0]
            except OSError:
                continue  # no address, or gone meanwhile
            out.append((name, address, flags))
    return out


def lan_ips() -> list[str]:
    """This machine's addresses on the networks where a player can be: not a VPN (point to point), not Docker's own
    networks. The one of the default route first. At least one address, the system's choice, when none is left."""
    preferred = local_ip_towards()
    found = [
        address
        for name, address, flags in _interfaces()
        if flags & _UP and not flags & (_LOOPBACK | _POINT_TO_POINT) and not name.startswith(_VIRTUAL) and ipaddress.ip_address(address).is_private
    ]
    found = [a for a in dict.fromkeys(found) if not ipaddress.ip_address(a).is_link_local]
    one_each: dict[str, str] = {}  # two interfaces on one network (a cable and Wi-Fi): searched once
    for a in sorted(found, key=lambda a: a != preferred):
        one_each.setdefault(a.rpartition(".")[0], a)
    return list(one_each.values()) or [preferred]


def own_ips() -> set[str]:
    """Every address of this machine, on any network."""
    return {address for _, address, _ in _interfaces()} | {"127.0.0.1"}


def is_at_home(location: str) -> bool:
    """An address that anybody may have announced: asked only when it is that of a device in a home network, in numbers, and not loopback. A player on
    this very machine, under its address at home, is one like the others."""
    if not location.isprintable() or " " in location:
        return False
    try:
        url = urllib.parse.urlsplit(location)
        ip = ipaddress.ip_address(url.hostname or "")
        if url.port == 0 or "@" in url.netloc:  # a port that is none is a ValueError
            return False
    except ValueError:
        return False
    return url.scheme == "http" and ip.is_private and not (ip.is_loopback or ip.is_unspecified or ip.is_multicast or ip.is_reserved)


def _header(text: str, name: str) -> str:
    m = re.search(rf"(?im)^{name}:[ \t]*(.*?)[ \t\r]*$", text)
    return m.group(1) if m else ""


def msearch(search_target: str, timeout: float = 3.0, source_ip: str | None = None) -> set[str]:
    """Send M-SEARCH and return the LOCATION URLs that answered."""
    source_ip = source_ip or local_ip_towards()
    msg = (
        f'M-SEARCH * HTTP/1.1\r\nHOST: {GROUP[0]}:{GROUP[1]}\r\nMAN: "ssdp:discover"\r\nMX: {max(1, int(timeout) - 1)}\r\nST: {search_target}\r\n\r\n'
    ).encode()
    found: set[str] = set()
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
        s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(source_ip))
        s.bind((source_ip, 0))
        s.settimeout(0.5)
        for _ in range(2):  # UDP: send twice
            s.sendto(msg, GROUP)
        end = time.time() + timeout
        while time.time() < end:
            try:
                data, _addr = s.recvfrom(8192)
            except TimeoutError:
                continue
            loc = _header(data.decode(errors="replace"), "location")
            if loc:
                found.add(loc)
    except OSError:
        pass
    finally:
        s.close()
    return found


class NotifyListener(threading.Thread):
    """Calls on_alive(location, nt) for every ssdp:alive NOTIFY seen on the LAN."""

    def __init__(self, on_alive: Callable[[str, str], None], source_ip: str | None = None):
        super().__init__(name="ssdp-notify", daemon=True)
        self.on_alive = on_alive
        self.source_ip = source_ip
        self.error = ""

    @staticmethod
    def _join(s: socket.socket, sources: list[str]) -> None:
        """Listen on every network; one that refuses does not stop the others."""
        joined, refused = 0, None
        for ip in sources:
            try:
                s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton(GROUP[0]) + socket.inet_aton(ip))
                joined += 1
            except OSError as e:
                refused = e
        if refused and not joined:
            raise refused

    def run(self):
        sources = [self.source_ip] if self.source_ip else lan_ips()
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        try:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            if hasattr(socket, "SO_REUSEPORT"):
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)  # Synology Media Server also listens on 1900
            s.bind(("", GROUP[1]))  # nosec B104 - multicast listener must bind the any address
            self._join(s, sources)
        except OSError as e:
            self.error = f"SSDP listener unavailable: {e}"
            print(f"  {self.error}")
            s.close()
            return
        while True:
            try:
                data, _addr = s.recvfrom(8192)
            except OSError:
                time.sleep(1)  # a broken socket must not spin a core
                continue
            text = data.decode(errors="replace")
            if not text.startswith("NOTIFY") or _header(text, "nts").lower() != "ssdp:alive":
                continue
            loc = _header(text, "location")
            if loc:
                try:
                    self.on_alive(loc, _header(text, "nt"))
                except Exception as e:  # noqa: BLE001 - keep listening whatever a callback does
                    print(f"  SSDP callback failed: {e}")
