"""
wax-player: Sonos groups
Every Sonos speaker is a MediaRenderer of its own, named by its address and serial number. Which speakers are a room, and which
rooms play together, is in Sonos's own service, ZoneGroupTopology, which any speaker answers for its whole system. A group plays
through one speaker, its coordinator (here: the leader); the others follow it, and say they are playing whatever happens.
Used only for a device that has that service: nothing here is asked of another player. wax-player makes and changes no group.

Sonos does not document this side of its speakers. Written from https://sonos.svrooij.io and the SoCo project, not tried on a real one.
"""

from __future__ import annotations

import ipaddress
import threading
import time
import urllib.parse
from dataclasses import dataclass

from server.upnp.device import Device, UpnpError, parse_xml

ZGT = "urn:schemas-upnp-org:service:ZoneGroupTopology:1"
GRC = "urn:schemas-upnp-org:service:GroupRenderingControl:1"

MAX_AGE = 3.0  # seconds the groups are taken as known
SILENT_HOLD = 120.0  # a speaker that did not answer (switched off) is not asked for its groups again before this: the others are
REFUSED_HOLD = 600.0  # one that refused: systems of about 20 speakers and more do (HTTP 501)
SNAPSHOT_EVERY = 10.0  # seconds between two readings of the balance between rooms


@dataclass(frozen=True)
class Group:
    leader: str  # udn of the speaker that plays for the group
    rooms: tuple[tuple[str, str], ...]  # (udn, room name) of the speakers people see, the leader's first
    speakers: frozenset[str]  # every udn, with the second halves of stereo pairs and home theatre satellites
    location: str  # the leader's description URL

    @property
    def name(self) -> str:
        first = self.rooms[0][1] if self.rooms else ""
        return f"{first} + {len(self.rooms) - 1}" if len(self.rooms) > 1 else first


_lock = threading.Lock()
_asking = threading.Lock()  # one reading at a time
_groups: dict[str, Group] = {}  # udn -> the group it is in
_read_at: dict[str, float] = {}  # udn -> when its system was last read
_not_before: dict[str, float] = {}  # udn -> not asked before this time
_snapshot_at: dict[str, float] = {}  # leader udn -> when the balance of its group was last read, or its volume set


def is_sonos(dev: Device | None) -> bool:
    return bool(dev and dev.has(ZGT))


# ── the groups ────────────────────────────────────────────


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def parse(state: str) -> list[Group]:
    """The groups in a ZoneGroupState document. Before version 10.1 there was no ZoneGroups element around them."""
    out = []
    for el in parse_xml(state.encode()).iter():
        if _local(el.tag) != "ZoneGroup":
            continue
        leader = f"uuid:{el.get('Coordinator', '')}"
        rooms, speakers, location = [], set(), ""
        for m in el.iter():
            if _local(m.tag) not in ("ZoneGroupMember", "Satellite") or not m.get("UUID"):
                continue
            udn = f"uuid:{m.get('UUID')}"
            speakers.add(udn)
            if udn == leader:
                location = m.get("Location", "")
            if _local(m.tag) == "ZoneGroupMember" and m.get("Invisible") != "1":
                rooms.append((udn, m.get("ZoneName", "")))
        if leader in speakers:
            rooms.sort(key=lambda r: (r[0] != leader, r[1].lower()))
            out.append(Group(leader, tuple(rooms), frozenset(speakers), location))
    return out


def refresh(devices: list[Device], now: bool = False) -> list[str]:
    """Read the groups again when they are not fresh (`now`: whatever their age), and name the speakers after their rooms.
    A house can have two systems: each is asked. Returns the description URLs of leaders that were not found yet."""
    mine = [d for d in devices if is_sonos(d)]
    if not mine:
        return []
    began = time.time()
    with _asking:
        for dev in mine:
            age = began if now else began - MAX_AGE
            if _read_at.get(dev.udn, 0) >= age or time.time() < _not_before.get(dev.udn, 0):
                continue
            try:
                groups = parse(dev.call(ZGT, "GetZoneGroupState").get("ZoneGroupState", ""))
            except UpnpError as e:
                _not_before[dev.udn] = time.time() + (REFUSED_HOLD if e.code else SILENT_HOLD)
                continue
            _keep(groups, time.time())
            _read_at[dev.udn] = time.time()  # also when it says nothing of itself
    for dev in mine:
        g = group(dev.udn)
        if g and dev.udn == g.leader and g.name:
            dev.name = g.name
        elif g:
            dev.name = dict(g.rooms).get(dev.udn) or dev.name
    known = {d.udn for d in mine}
    with _lock:
        return [g.location for g in {*_groups.values()} if g.leader not in known and _on_the_lan(g.location)]


def _keep(groups: list[Group], at: float) -> None:
    """One system's groups, in place of what was known of it."""
    told = set().union(*(g.speakers for g in groups)) if groups else set()
    with _lock:
        gone = {udn for g in {*_groups.values()} if g.speakers & told for udn in g.speakers} - told
        for udn in gone:
            _groups.pop(udn, None)
        for g in groups:
            for udn in g.speakers:
                _groups[udn], _read_at[udn] = g, at


def _on_the_lan(location: str) -> bool:
    try:
        at = urllib.parse.urlparse(location)
        return at.scheme == "http" and ipaddress.ip_address(at.hostname or "").is_private
    except ValueError:
        return False


def group(udn: str) -> Group | None:
    with _lock:
        return _groups.get(udn)


def leader(udn: str) -> str:
    """The speaker that plays for this one: itself, unless it follows another."""
    g = group(udn)
    return g.leader if g else udn


def follows(udn: str) -> bool:
    return leader(udn) != udn


def unseen(udn: str) -> bool:
    """A speaker with no line of its own in Sonos's app either, though nothing leads it (a bridge)."""
    g = group(udn)
    return bool(g and not g.rooms)


def room_names(udn: str) -> list[str]:
    """The rooms that play together through this speaker; [] when it plays for its own room only."""
    g = group(udn)
    return [name for _, name in g.rooms] if g and g.leader == udn and len(g.rooms) > 1 else []


def room_udns(udn: str) -> list[str]:
    """The speakers whose volume limits hold for this one's volume: every room's of its group."""
    g = group(udn)  # once: the speaker may leave it meanwhile
    return [u for u, _ in g.rooms] if g and g.leader == udn and len(g.rooms) > 1 else [udn]


# ── the volume of a group ─────────────────────────────────


def _is_group(dev: Device | None) -> bool:
    return is_sonos(dev) and dev.has(GRC) and bool(room_names(dev.udn))


def volume(dev: Device) -> int | None:
    """The group's volume (the average of its rooms), or None: not a group, or it does not say."""
    if not _is_group(dev):
        return None
    try:
        level = int(dev.call(GRC, "GetGroupVolume", InstanceID=0).get("CurrentVolume", ""))
        # The balance between rooms may have been changed in one of them: read again. Not right after a change from here,
        # nor at 0, where every room is equal and the balance to go back to would be lost.
        if level > 0 and time.time() - _snapshot_at.get(dev.udn, 0) >= SNAPSHOT_EVERY:
            _snapshot(dev)
            level = int(dev.call(GRC, "GetGroupVolume", InstanceID=0).get("CurrentVolume", ""))
        return level
    except (UpnpError, ValueError):
        return None


def _snapshot(dev: Device) -> None:
    dev.call(GRC, "SnapshotGroupVolume", InstanceID=0)
    _snapshot_at[dev.udn] = time.time()


def set_volume(dev: Device, level: int) -> bool:
    """Set the group's volume; Sonos moves each room in proportion. False: not a group, set the speaker's own."""
    if not _is_group(dev):
        return False
    if dev.udn not in _snapshot_at:
        _snapshot(dev)  # the proportions it keeps
    dev.call(GRC, "SetGroupVolume", InstanceID=0, DesiredVolume=max(0, min(100, int(level))))
    _snapshot_at[dev.udn] = time.time()  # a slider being dragged: one balance for all of it
    return True
