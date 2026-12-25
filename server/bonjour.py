"""
Bonjour (DNS-SD over multicast DNS, RFC 6762 and 6763): the server says where it is, so that a client on the same network lists it instead of
asking for an address. It answers for its own names only and keeps nothing about others.
The port, 5353, is shared: macOS and a NAS have a Bonjour service of their own, which goes on as before. BONJOUR=0 turns this off.
"""

from __future__ import annotations

import ipaddress
import re
import socket
import struct
import sys
import threading
import time
from dataclasses import dataclass

from server import config, hello
from server.upnp import ssdp

GROUP = ("224.0.0.251", 5353)
A, PTR, TXT, SRV, ANY = 1, 12, 16, 33, 255
IN, FLUSH = 1, 0x8000  # FLUSH: this record replaces what was known under its name
TTL = 120  # seconds a client may remember it; long ones would outlive a NAS that lost its power
LOOK_AGAIN = 60  # seconds between two looks at this machine's addresses

Name = tuple[bytes, ...]  # its labels: a service's name may have dots in it
SERVICE: Name = (b"_wax-player", b"_tcp", b"local")
ALL_SERVICES: Name = (b"_services", b"_dns-sd", b"_udp", b"local")


@dataclass(frozen=True)
class Question:
    name: Name
    kind: int


def _name(name: Name) -> bytes:
    return b"".join(bytes([len(label)]) + label for label in name) + b"\0"


def _read_name(packet: bytes, at: int) -> tuple[Name, int]:
    """A name, and where it ends. It may go on at an earlier place of the packet; only ever earlier, so it comes to an end."""
    labels: list[bytes] = []
    end, before = -1, at
    while True:
        size = packet[at]
        if size >= 0xC0:
            to = struct.unpack_from("!H", packet, at)[0] & 0x3FFF
            if to >= before:
                raise ValueError("a name that leads nowhere")
            end = at + 2 if end < 0 else end
            at = before = to
        elif size > 63:
            raise ValueError("no name")
        elif size == 0:
            return tuple(labels), at + 1 if end < 0 else end
        else:
            labels.append(packet[at + 1 : at + 1 + size].lower())
            at += 1 + size


def read_query(packet: bytes) -> tuple[list[Question], set[Name]]:
    """What is asked, and the servers the one who asks has heard of lately, which need no answer. Raises on a packet that is no query."""
    _, flags, questions, answers, _, _ = struct.unpack_from("!6H", packet)
    if flags & 0xF800:
        raise ValueError("no query")
    at, asked = 12, []
    for _ in range(questions):
        name, at = _read_name(packet, at)
        kind, _ = struct.unpack_from("!2H", packet, at)
        at += 4
        asked.append(Question(name, kind))
    known = set()
    for _ in range(answers):
        name, at = _read_name(packet, at)
        kind, _, ttl, size = struct.unpack_from("!2HIH", packet, at)
        at += 10
        if name == SERVICE and kind == PTR and ttl >= TTL / 2:
            known.add(_read_name(packet, at)[0])
        at += size
    return asked, known


def _label(text: str) -> bytes:
    """At most 63 bytes, and no letter cut in two."""
    return text.encode()[:63].decode(errors="ignore").encode()


class Bonjour(threading.Thread):
    """Answers for one server.

    host: this machine's name, shown to people. Two servers on one machine differ by their port."""

    def __init__(self, host: str, port: int, version: str):
        super().__init__(name="bonjour", daemon=True)
        host = host.removesuffix(".local").split(".")[0] or "this computer"
        other = "" if port == 8780 else f" ({port})"
        self.instance: Name = (_label(f"wax-player on {host}{other}"), *SERVICE)
        # a name of its own: the machine's is answered for by its own Bonjour service
        plain = re.sub(r"[^a-z0-9]+", "-", host.lower()).strip("-")[:40] or "server"
        self.host: Name = (f"wax-player-{plain}-{port}".encode(), b"local")
        self.port = port
        self.about = [f"api={hello.API}", f"version={version}"]
        self._sent = 0.0
        self._ips: list[str] = []
        self._stopped = threading.Event()

    # ── What is said ──────────────────────────────────────────

    def _records(self, ip: str, ttl: int, flush: int) -> dict[int, bytes]:
        def record(name: Name, kind: int, klass: int, data: bytes) -> bytes:
            return _name(name) + struct.pack("!2HIH", kind, klass, ttl, len(data)) + data

        about = b"".join(bytes([len(a)]) + a for a in (_label(a) for a in self.about))
        return {
            PTR: record(SERVICE, PTR, IN, _name(self.instance)),
            SRV: record(self.instance, SRV, IN | flush, struct.pack("!3H", 0, 0, self.port) + _name(self.host)),
            TXT: record(self.instance, TXT, IN | flush, about),
            A: record(self.host, A, IN | flush, socket.inet_aton(ip)),
        }

    def announcement(self, ip: str, ttl: int = TTL) -> bytes:
        """Everything about this server, asked or not. With ttl 0: it is gone."""
        records = self._records(ip, ttl, FLUSH)
        return struct.pack("!6H", 0, 0x8400, 0, len(records), 0, 0) + b"".join(records.values())

    def concerns(self, asked: list[Question], known: set[Name]) -> bool:
        """Something of this server is asked, and the one who asks does not have it."""
        mine = tuple(label.lower() for label in self.instance)
        for q in asked:
            if q.name == SERVICE and q.kind in (PTR, ANY) and mine not in known:
                return True
            if q.name == mine and q.kind in (SRV, TXT, ANY) or q.name == self.host and q.kind in (A, ANY):
                return True
            if q.name == ALL_SERVICES and q.kind in (PTR, ANY):
                return True
        return False

    def answer(self, asked: list[Question], ip: str) -> bytes:
        """To everyone."""
        if any(q.name == ALL_SERVICES for q in asked):
            data = _name(SERVICE)
            kinds = _name(ALL_SERVICES) + struct.pack("!2HIH", PTR, IN, TTL, len(data)) + data
            return struct.pack("!6H", 0, 0x8400, 0, 5, 0, 0) + kinds + b"".join(self._records(ip, TTL, FLUSH).values())
        return self.announcement(ip)

    def plain_answer(self, packet: bytes, asked: list[Question], ip: str) -> bytes:
        """To one who asks as in plain DNS, from another port: with its number and its questions, and for a short time."""
        records = self._records(ip, 10, 0)
        questions = b"".join(_name(q.name) + struct.pack("!2H", q.kind, IN) for q in asked)
        return packet[:2] + struct.pack("!5H", 0x8400, len(asked), len(records), 0, 0) + questions + b"".join(records.values())

    # ── The network ───────────────────────────────────────────

    def _open(self) -> socket.socket:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        try:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            if hasattr(socket, "SO_REUSEPORT"):
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
            # On Linux only what is sent to the group: what is sent to this machine is for the NAS's own service
            s.bind((GROUP[0] if sys.platform == "linux" else "", GROUP[1]))
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 255)
            joined = 0
            for ip in self._ips:
                try:
                    s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton(GROUP[0]) + socket.inet_aton(ip))
                    joined += 1
                except OSError:
                    continue
            if not joined:
                raise OSError("no network takes part")
            s.settimeout(1)
        except OSError:
            s.close()
            raise
        return s

    def _tell(self, s: socket.socket, message) -> None:
        """message(ip) to each network, with the address this machine has there."""
        for ip in self._ips:
            try:
                s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(ip))
                s.sendto(message(ip), GROUP)
            except OSError:
                continue  # that network is gone: seen at the next look

    def _hear(self, s: socket.socket, packet: bytes, sender: tuple[str, int]) -> None:
        try:
            asked, known = read_query(packet)
        except (ValueError, IndexError, struct.error):
            return  # an answer of someone else, or nonsense
        if not self.concerns(asked, known) or not ipaddress.ip_address(sender[0]).is_private:
            return
        if sender[1] != GROUP[1]:
            try:
                s.sendto(self.plain_answer(packet, asked[:4], ssdp.local_ip_towards(sender[0])), sender)
            except OSError:
                pass  # it cannot be reached: the others still can
        elif time.monotonic() - self._sent >= 1:  # one answer is heard by everyone
            self._sent = time.monotonic()
            self._tell(s, lambda ip: self.answer(asked, ip))

    def _serve(self, s: socket.socket) -> None:
        """Until this machine's addresses change."""
        for wait in (0, 1):  # twice: a packet may be lost
            if self._stopped.wait(wait):
                return
            self._tell(s, self.announcement)
        look = time.monotonic() + LOOK_AGAIN
        while not self._stopped.is_set():
            try:
                packet, sender = s.recvfrom(9000)
                self._hear(s, packet, sender)
            except TimeoutError:
                pass
            if time.monotonic() >= look:
                if ssdp.lan_ips() != self._ips:
                    return
                look = time.monotonic() + LOOK_AGAIN

    def run(self) -> None:
        told = False
        while not self._stopped.is_set():
            self._ips = ssdp.lan_ips()
            try:
                s = self._open()
            except OSError as e:
                if not told:
                    print(f"  clients will not find this server by themselves: {e}")
                told = True
                self._stopped.wait(LOOK_AGAIN)
                continue
            told = False
            try:
                self._serve(s)
                if self._stopped.is_set():
                    self._tell(s, lambda ip: self.announcement(ip, 0))
            except OSError as e:
                print(f"  Bonjour: {e}")
                self._stopped.wait(LOOK_AGAIN)
            finally:
                s.close()

    def stop(self) -> None:
        """The server is about to end: clients take it off their list."""
        self._stopped.set()
        self.join(2)


_running: Bonjour | None = None


def start() -> None:
    global _running
    if config.BONJOUR:
        _running = Bonjour(socket.gethostname(), config.HTTP_PORT, config.VERSION)
        _running.start()


def stop() -> None:
    if _running:
        _running.stop()
