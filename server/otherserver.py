"""
wax-player: music that another wax-player of the house plays
Two servers can use the same device (one on a NAS, one on a computer). What the other one plays was "another source" here: no
waveform, no meters, no queue. But the device says the address of the file it plays (http://<host>:<port>/media/<id>.<ext>), so
the other server can be asked: `follow` gives what it plays there, and `Player.state` shows it as it shows our own.

Whose is it: the queue, the listen and the seek stay the other server's. The page's buttons are passed on to it (`tell`), and
nothing is counted here. Nothing has to be set up, and the other server needs no new version: these are the page's own requests.

Its numbers for tracks are not ours. A track that our library has too is shown as ours (`_ours`): its album opens, it can be liked.
One that we do not have gets a number from FOREIGN up, by which its waveform and levels are fetched from its server.

What is trusted: the address comes from the device, so it must be of the home network (`_home`), answer /api/hello as a wax-player,
and say itself that it plays this very track on this very device. Its answers are read field by field, with a limit on their size.
"""

from __future__ import annotations

import http.client
import ipaddress
import json
import re
import socket
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from collections import OrderedDict
from dataclasses import dataclass, field

from server import covers, database
from server.upnp.device import UpnpError

FOREIGN = 10**12  # the first number of a track of the first other server; the second one's start at twice that
TIMEOUT = 2.0  # seconds: asked at every poll of the device
TELL_TIMEOUT = 20.0  # a command: the other server waits for the device
MAX_BYTES = 8 * 1024 * 1024
KEEP = 5.0  # seconds what it played is still shown when it does not answer, or is not yet at the device's track
QUIET = 10.0  # seconds a server that did not answer is left alone
KNOWN = 600.0  # seconds a wax-player is taken for one
VERSIONS = 1_000_000_000  # added to the version of its queue: never taken for one of ours
FROM = "X-Wax-Relay"  # on what a server asks for its pages: never passed on once more

# a command, and what goes with it
COMMANDS = {
    "pause": (),
    "resume": (),
    "stop": (),
    "next": (),
    "previous": (),
    "repeat": ("mode",),
    "shuffle": ("on",),
    "incognito": ("on",),
    "sleep": ("minutes", "after"),
    "seek": ("position",),
    "queue/remove": ("pos", "entry"),
    "queue/move": ("pos", "to", "entry"),
    "queue/jump": ("pos", "entry"),
    "queue/clear": (),
}

_lock = threading.Lock()
_servers: list[str] = []  # the address of each other server seen; its place gives the numbers of its tracks
_seen: dict[str, tuple[bool, float]] = {}  # address -> a wax-player?, until when that holds
_covers: OrderedDict[str, str] = OrderedDict()  # cover -> the address of a server that has it
MOST_COVERS = 2000


class Away(Exception):
    """The other server does not answer, or not as a wax-player does."""


@dataclass
class Music:
    """What another server plays on a device."""

    base: str
    udn: str
    track: dict  # as it says, with a number of ours or from FOREIGN up
    ours: bool  # our library has it too
    playing: bool
    queue: dict = field(default_factory=dict)  # what Player.state tells of the queue
    at: float = 0.0  # when it said so


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


_opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect())


def _home(host: str) -> str | None:
    """The address of a computer of the home network; None for anything else."""
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        try:
            ip = ipaddress.ip_address(socket.gethostbyname(host))
        except (OSError, ValueError):
            return None
    good = ip.version == 4 and ip.is_private and not (ip.is_loopback or ip.is_link_local or ip.is_unspecified)
    return str(ip) if good else None


def _read(uri: str) -> tuple[str, int, int] | None:
    """The host, the port and the track's number in the address of a file of a wax-player."""
    try:
        at = urllib.parse.urlsplit(uri)
        m = re.fullmatch(r"/media/(\d{1,12})\.[a-z0-9]{1,5}", at.path)
        if at.scheme != "http" or not m or not at.hostname or at.username is not None:
            return None
        return at.hostname, at.port or 80, int(m.group(1))
    except ValueError:
        return None


def is_file(uri: str) -> bool:
    """The address of a file of a wax-player, whichever it is."""
    return _read(uri) is not None


def _request(base: str, path: str, udn: str = "", body: dict | None = None, timeout: float = TIMEOUT) -> bytes:
    headers = {"User-Agent": "wax-player", FROM: "1"}
    if udn:
        headers["X-Wax-Zone"] = udn
    data = None
    if body is not None:
        data, headers["Content-Type"] = json.dumps(body).encode(), "application/json"
    req = urllib.request.Request(base + path, data=data, headers=headers)
    try:
        with _opener.open(req, timeout=timeout) as r:
            got = r.read(MAX_BYTES + 1)
    except http.client.HTTPException as e:  # no answer that can be read: as if there was none
        raise ConnectionError(type(e).__name__) from None
    if len(got) > MAX_BYTES:
        raise ValueError("too long an answer")
    return got


def _ask(base: str, path: str, udn: str = "") -> dict:
    try:
        got = json.loads(_request(base, path, udn))
    except urllib.error.HTTPError as e:
        e.close()
        raise Away(str(e)) from e
    except (OSError, ValueError, RecursionError) as e:
        raise Away(str(e)) from e
    if not isinstance(got, dict):
        raise Away("not an answer of a Wax Player")
    return got


def _is_wax(base: str) -> bool:
    now = time.monotonic()
    known, until = _seen.get(base, (False, 0.0))
    if now < until:
        return known
    try:
        hello = _ask(base, "/api/hello")
        known = hello.get("app") == "wax-player" and hello.get("api") == 1
    except Away:
        known = False
    with _lock:
        _seen[base] = (known, now + (KNOWN if known else QUIET))
        if known and base not in _servers:
            _servers.append(base)
    return known


# ── its words, field by field ─────────────────────────────


def _text(d: dict, key: str) -> str:
    v = d.get(key)
    return v[:500] if isinstance(v, str) else ""


def _number(d: dict, key: str) -> float:
    v = d.get(key)
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) and 0 <= v < 1e12 else 0.0


def _whole(d: dict, key: str) -> int:
    return int(_number(d, key))


def _hash(d: dict) -> str:
    v = _text(d, "art_hash")
    return v if re.fullmatch(r"[0-9a-f]{16}", v) else ""


def _color(d: dict) -> str | None:
    """None: that server does not know, or is an older one that never says."""
    v = d.get("cover_color")
    return v if isinstance(v, str) and re.fullmatch(r"(#[0-9a-f]{6})?", v) else None


def _track(d: dict) -> dict:
    """A track as Player.state and the queue show one."""
    return {
        "id": _whole(d, "id"),
        "title": _text(d, "title"),
        "artist": _text(d, "artist"),
        "album": _text(d, "album"),
        "album_id": _whole(d, "album_id"),
        "disc_no": _whole(d, "disc_no") or None,
        "disc_name": _text(d, "disc_name"),
        "art_hash": _hash(d),
        "cover_color": _color(d),
        "duration": _number(d, "duration"),
    }


def _plain(s: str) -> str:
    return unicodedata.normalize("NFC", s or "").casefold().strip()


def _ours(tracks: list[dict]) -> dict[int, dict]:
    """Their number -> the same track in our library: the same names, and as long."""
    titles = sorted({form for t in tracks for form in (t["title"], *(unicodedata.normalize(f, t["title"]) for f in ("NFC", "NFD")))})
    have: dict[tuple, list[dict]] = {}
    for i in range(0, len(titles), 400):  # stay under SQLite's variable limit
        chunk = titles[i : i + 400]
        marks = ",".join("?" * len(chunk))
        rows = database.query(  # its title there may be the file's or one kept by hand (server/tracktitles.py), and so may ours
            f"SELECT t.id, t.title, t.edit_title, {database.ARTIST} AS artist, t.duration, t.album_id, a.title AS album, a.art_hash"  # nosec B608 - placeholders only
            f" FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.title IN ({marks}) OR t.edit_title IN ({marks})",
            (*chunk, *chunk),
        )
        for r in rows:
            for title in {_plain(r["title"]), _plain(r.pop("edit_title") or r["title"])}:
                have.setdefault((title, _plain(r["artist"]), _plain(r["album"])), []).append(r)
    found = {}
    for t in tracks:
        same = [r for r in have.get((_plain(t["title"]), _plain(t["artist"]), _plain(t["album"])), []) if abs((r["duration"] or 0) - t["duration"]) <= 2]
        if same:
            found[t["id"]] = min(same, key=lambda r: r["art_hash"] != t["art_hash"])  # of two copies, the one with its cover
    return found


def _numbered(base: str, track: dict, same: dict | None) -> dict:
    if same:
        return {**track, "id": same["id"], "album_id": same["album_id"], "art_hash": same["art_hash"] or ""}
    with _lock:
        first = FOREIGN * (_servers.index(base) + 1)
        if track["art_hash"]:
            _covers[track["art_hash"]] = base
            _covers.move_to_end(track["art_hash"])
            while len(_covers) > MOST_COVERS:
                _covers.popitem(last=False)
    return {**track, "id": first + track["id"], "album_id": first + track["album_id"]}


def _sleep(v) -> dict | None:
    if not isinstance(v, dict):
        return None
    after = v["after"] if v.get("after") in ("track", "album") else None
    left = _whole(v, "left") if v.get("left") is not None else None
    return {"after": after, "left": left} if after or left is not None else None


# ── what it plays ─────────────────────────────────────────


def follow(udn: str, uri: str, before: Music | None) -> Music | None:
    """What another wax-player plays on this device; None when the address is not of one. `before`: the last answer."""
    read = _read(uri)
    host = _home(read[0]) if read else None
    if not read or not host:
        return None
    base, number = f"http://{host}:{read[1]}", read[2]
    if not before or before.base != base or before.udn != udn or time.monotonic() - before.at > KEEP:
        before = None
    if not _is_wax(base):
        return before
    try:
        s = _ask(base, "/api/player", udn)
    except Away:
        with _lock:
            _seen[base] = (False, time.monotonic() + QUIET)
        return before
    raw = s.get("track")
    if s.get("zone") != udn or s.get("external") or not isinstance(raw, dict) or _whole(raw, "id") != number:
        return before  # it asks the device once a second too: soon it is at this track
    track = _track(raw)
    numbered = _numbered(base, track, _ours([track]).get(number))
    return Music(
        base,
        udn,
        numbered,
        numbered["id"] < FOREIGN,
        bool(s.get("playing")),
        {
            "index": _whole(s, "index"),
            "queue_length": _whole(s, "queue_length"),
            "queue_version": VERSIONS + _whole(s, "queue_version") % VERSIONS,
            "has_next": bool(s.get("has_next")),
            "has_previous": bool(s.get("has_previous")),
            "repeat": s["repeat"] if s.get("repeat") in ("off", "all", "one") else "off",
            "shuffle": bool(s.get("shuffle")),
            "incognito": bool(s.get("incognito")),
            "sleep": _sleep(s.get("sleep")),
        },
        time.monotonic(),
    )


def _line(base: str, entry: int) -> int:
    """The number of a line of its queue, for our pages: never one of ours. 0: it gave none."""
    with _lock:
        return FOREIGN * (_servers.index(base) + 1) + entry if entry else 0


def _told(music: Music, command: str, body: dict) -> dict:
    """What it is told: only what it knows of, and a line by its own number."""
    body = {k: body[k] for k in COMMANDS[command] if k in body}
    if entry := int(body.get("entry") or 0):
        at = _of(entry)
        if not at or at[0] != music.base:  # tapped while another queue was shown: that one's line, not one of its own
            raise UpnpError("this track is no longer in the queue")
        body["entry"] = at[1]
    return body


def queue(music: Music) -> dict:
    """Its queue, as Player.queue_view gives ours."""
    try:
        q = _ask(music.base, "/api/player/queue", music.udn)
    except Away:
        raise UpnpError("the other Wax Player does not answer") from None
    raw = [i for i in q.get("items") or [] if isinstance(i, dict)] if isinstance(q.get("items"), list) else []
    tracks = [_track(i) for i in raw]
    same = _ours(tracks)
    items = [
        {
            "pos": _whole(i, "pos"),
            "entry": _line(music.base, _whole(i, "entry")),
            **_numbered(music.base, t, same.get(t["id"])),
            "current": bool(i.get("current")),
        }
        for i, t in zip(raw, tracks, strict=True)
    ]
    return {"index": _whole(q, "index"), "version": VERSIONS + _whole(q, "version") % VERSIONS, "items": items}


def tell(music: Music, command: str, body: dict) -> None:
    """A button of our page, for the server whose music it is."""
    if command not in COMMANDS:
        raise UpnpError("another Wax Player plays here, with a queue of its own: press Play to play from this one")
    body = _told(music, command, body)
    try:
        _request(music.base, f"/api/player/{command}", music.udn, body, TELL_TIMEOUT)
    except urllib.error.HTTPError as e:
        try:
            with e:
                why = _text(json.loads(e.read(MAX_BYTES)), "error")
        except (OSError, ValueError, AttributeError, RecursionError, http.client.HTTPException):
            why = ""
        raise UpnpError(why or "the other Wax Player refused") from None
    except (OSError, ValueError):
        raise UpnpError("the other Wax Player does not answer") from None


# ── what goes with a track of its library ─────────────────


def _of(number: int) -> tuple[str, int] | None:
    which, track = divmod(number, FOREIGN)
    return (_servers[which - 1], track) if 1 <= which <= len(_servers) else None


def waveform(number: int) -> dict | None:
    at = _of(number)
    try:
        got = _ask(at[0], f"/api/tracks/{at[1]}/waveform") if at else {}
    except Away:
        return None
    points = got.get("points")
    if not isinstance(points, list) or not all(isinstance(p, (int, float)) for p in points):
        return None
    return {"duration": _number(got, "duration"), "points": points}


def levels(number: int) -> dict | None:
    """For the VU meters."""
    at = _of(number)
    try:
        got = _ask(at[0], f"/api/tracks/{at[1]}/meters") if at else {}
    except Away:
        return None
    if not isinstance(got.get("levels"), str) or not re.fullmatch(r"[A-Za-z0-9+/]+=*", got["levels"]):
        return None
    return {"rate": _whole(got, "rate"), "duration": _number(got, "duration"), "frames": _whole(got, "frames"), "levels": got["levels"]}


def cover(name: str) -> bytes | None:
    """A cover that only the other server has: '<hash>-<size>.jpg'."""
    m = re.fullmatch(r"([0-9a-f]{16})-(\d{2,4})\.jpg", name)
    base = _covers.get(m.group(1)) if m else None
    if not base:
        return None
    try:
        data = _request(base, f"/art/{name}")
    except urllib.error.HTTPError as e:
        e.close()
        return None
    except (OSError, ValueError):
        return None
    return data if covers.picture_type(data)[0] == "image/jpeg" else None
