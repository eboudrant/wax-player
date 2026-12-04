"""
SSDP: active M-SEARCH and a passive NOTIFY listener (UDP sockets, standard library).
The Evo 150 SE ignores M-SEARCH but announces itself with NOTIFY, so both are needed (docs/PLAN.md, Phase 0).
Sockets are bound to a concrete LAN IP: with two interfaces on one subnet, macOS refuses multicast from 0.0.0.0.
"""

from __future__ import annotations

import re
import socket
import threading
import time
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


def _header(text: str, name: str) -> str:
    m = re.search(rf"(?im)^{name}:\s*(.+?)\s*$", text)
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

    def run(self):
        source_ip = self.source_ip or local_ip_towards()
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        try:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            if hasattr(socket, "SO_REUSEPORT"):
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)  # Synology Media Server also listens on 1900
            s.bind(("", GROUP[1]))  # nosec B104 - multicast listener must bind the any address
            s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton(GROUP[0]) + socket.inet_aton(source_ip))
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
