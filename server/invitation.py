"""
wax-player: devices that are let in by an invitation, for the port for outside (server/door.py)
An admin makes an invitation at home, for one profile; the page shows it as a square code. A device that scans it redeems it once, at the
address for outside, with a key that it made itself. From then on that key is who it is: no account, and never an admin's.

- the text of the code: "wax-player://invite/1/<name for outside>/<secret>/<address at home, or ->/<lasting name, or ->", always the same parts, nothing
  escaped, and never an https address. For home only: "wax-player://invite/2/-/<secret>/<address at home>/<lasting name>". Versions
  before wrote "wax-player 1 <the same with spaces>", which clients read as well. The cases are in shared/cases/invitation.json.
- an invitation is only in memory, as a hash: one at a time, good once, for GOOD seconds. It ends with the port, with the name for outside and with
  its profile (`end`), and at a restart.
- the name for outside often leads nowhere at home. There a device takes the invitation at home's port, with hashes only, as that port speaks plain
  http (`reserve`): from then on its key alone can redeem it, outside, for RESERVED seconds. Until then it opens nothing. It outlives a restart, and
  ends with the switch, the PIN, the name for outside and its profile (`tidy`).
- a device that knows `join` takes the invitation at home in one step instead, and is in at both ports at once. The key never goes over plain http, nor
  does what is kept of it: that comes covered with a value made of the secret, which only who has seen the code can make.
- a device's key: 32 random bytes of its own, sent with every request as X-Wax-Key. Here only its hash. It ends after signin.DAYS without use, and at
  once when it is removed.
- at home a device asks for a proof that this is the server it knows, before it uses what it finds there (`prove`). Both have the key, so no more is
  needed than a value made of it, which is noted when the key comes: only outside, by https.
- a device that a person of the list let in (server/letin.py) is kept here too, with that person and their mark (server/signin.py). It listens as the
  profile they have now, and is out once they are off the list. In a part of its own, which versions before do not read: they cannot tell whose it is.
- a device for home only (`join`, while the port for outside is not in use): it stands in a part of its own ("home"), which that port does not read, so
  opening the port later lets nobody in who was never meant to be. It needs no PIN, no name for outside, and does not end by age.
- a device that was removed is remembered ("gone"), so that this server can prove to it, at home too, that it is out (`prove`).
- "signed_out" is said only when this is sure: the device then forgets its key. A file that cannot be read, or a clock that is wrong, is "trouble".

data/devices.json (0600), in no backup, and nothing of a key goes to a page:
{"devices": {hash of the key: {"id", "name", "profile", "made", "used", "late", "shared": for `prove`, once the key was here}},
 "signed": {hash of the key: {"id", "name", "address", "mark", "made", "used", "late", "shared", "code": the hash of what it came with,
  "new": until an admin has seen it}},
 "waiting": {hash of the key: {"id", "name", "profile", "made", "invitation": the hash of its secret, "opened", "ends"}},
 "home": as "devices", without "late", for home only,
 "gone": {hash of the key: {"id", "shared", "at"}}, the last MOST_GONE that were removed}
Versions before "home" and "gone" do not read them, and write the file without them.
A file of its own: a version from before that is gone back to writes signed-in.json without what it does not know.
"""

from __future__ import annotations

import base64
import binascii
import collections
import contextlib
import hashlib
import hmac
import ipaddress
import re
import secrets
import sqlite3
import threading
import time
import unicodedata

from server import admins, config, database, profiles, signin

FILE = "devices.json"
GOOD = 15 * 60  # seconds for an invitation
RESERVED = 30 * 86400  # seconds for a device that took it at home
MOST_DEVICES = 50
MOST_WAITING = 10
MOST_SIGNED = 10  # that one person let in
MOST_GONE = 200
MOST_BODY = 2048
MOST_PROOFS = 10  # a minute, for each address that asks
NAME_LENGTH = 40
LATE = 7 * 86400  # a key that was not used for signin.DAYS is deleted so much later, if the clock still says so
AT_HOME = (".local", ".localdomain", ".lan", ".home", ".home.arpa", ".internal")  # names that only a home gives out

WHY = {  # what a device is told, and with which status. The sentences are for people
    "unclear": (400, "this is not an invitation"),
    "old": (410, "this invitation is too old: ask for a new one"),
    "used": (410, "this invitation was used already: ask for a new one"),
    "unknown": (410, "this invitation is not good any more: ask for a new one"),
    "full": (409, "there is no room for one more device: remove one first"),
    "no_proof": (404, "there is no proof for this"),
    "no_device": (404, "this server does not know this device"),
    "removed": (410, "this device was removed"),
    "later": (429, "too much at once: wait a moment"),
    "trouble": (503, "this server cannot tell right now: try again"),
    "signed_out": (401, "this device is signed out"),
}

_lock = threading.RLock()  # one change at a time
_open: dict | None = None  # the invitation there is: {"id", "hash", "seal", "profile", "opened" (None: for home only), "until", "ends", "device", "key"}
_taken: collections.deque[dict] = collections.deque(maxlen=5)  # those before that a device took by `join`: its answer may have got lost
_over: collections.deque[tuple[str, str]] = collections.deque(maxlen=50)  # (hash, why) of those before
_ended: set[str] = set()  # keys that were removed, also when that could not be written down
_removed: dict[str, dict] = {}  # of those, what "gone" has of them, until it is written down
_noted: dict[str, float] = {}
_asked: dict[str, collections.deque[float]] = {}  # address: when it asked for a proof, the last minute


class Refused(Exception):
    """`why`: a word of WHY. `more`: what the answer has beside it."""

    def __init__(self, why: str, more: dict | None = None):
        super().__init__(why)
        self.why, self.more = why, more or {}
        self.status, self.words = WHY[why]


# ── the text of the code ──


def is_secret(v) -> bool:
    """32 bytes as base64url without padding, written in the one way there is."""
    if not isinstance(v, str) or not re.fullmatch(r"[A-Za-z0-9_-]{43}", v):
        return False
    try:
        return base64.urlsafe_b64encode(base64.urlsafe_b64decode(v + "=")).decode().rstrip("=") == v
    except (ValueError, binascii.Error):
        return False


def home_address(headers) -> str:
    """Where the admin's page was opened, when that is an address of a home that a device can use as well; else ""."""
    host = (headers.get("Host") or "").strip().lower()
    m = re.fullmatch(r"([a-z0-9.-]{1,253})(?::(\d{1,5}))?", host)
    if not m or not 0 < int(m[2] or 80) < 65536:
        return ""
    name, port = m[1], int(m[2] or 80)
    try:
        ip = ipaddress.IPv4Address(name)
    except ValueError:
        return f"{name}:{port}" if signin.NAME.fullmatch(name) and name.endswith(AT_HOME) else ""
    home = any(ip in ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
    return f"{ip}:{port}" if home else ""


def text(name: str, secret: str, home: str = "", server: str = "") -> str:
    """Without a name: for home only. It has an address at home then."""
    if not name:
        return "wax-player://invite/" + "/".join(("2", "-", secret, home, server))
    return "wax-player://invite/" + "/".join(("1", name, secret, *((home, server) if home and server else ("-", "-"))))


# ── what is kept ──


def _devices() -> dict[str, dict]:
    """OSError: it cannot be read, or the data folder is away. That is not the same as nobody."""
    return _kept("devices", "used", "id", "name", "profile")


def _signed() -> dict[str, dict]:
    """Those that a person let in, also of somebody who is off the list since (`_as_now`). OSError as above."""
    return _kept("signed", "used", "id", "name", "address", "mark")


def _waiting() -> dict[str, dict]:
    """Those that took their invitation at home and were not in yet, over or not (`_over_for`). OSError as above."""
    return _kept("waiting", "ends", "id", "name", "profile", "invitation", "opened")


def _home() -> dict[str, dict]:
    """Those for home only. The port for outside never asks for them. OSError as above."""
    return _kept("home", "used", "id", "name", "profile")


def _gone() -> dict[str, dict]:
    """Those that were removed, the last one last, also when that could not be written down. OSError as above."""
    kept = {**{k: d for k, d in _kept("gone", "at", "id", "shared").items() if k not in _removed}, **_removed}
    return dict(list(kept.items())[-MOST_GONE:])


def _is_known(k: str) -> bool:
    """A key that is here already in some way: a device makes a new one for each invitation."""
    return k in _ended or any(k in kept for kept in (_devices(), _home(), _signed(), _waiting()))


def _kept(what: str, when: str, *words: str) -> dict[str, dict]:
    found = signin._load(FILE, True).get(what)
    if found is None and not config.DATA_DIR.is_dir():
        raise signin.Unreadable("the data folder is away")
    if found is not None and not isinstance(found, dict):
        raise signin.Unreadable("its list is no list of devices")
    fits = lambda d: isinstance(d, dict) and all(isinstance(d.get(k), str) for k in words) and isinstance(d.get(when), int | float)  # noqa: E731
    return {k: d for k, d in (found or {}).items() if fits(d)}


def _save(
    devices: dict[str, dict] | None = None,
    waiting: dict[str, dict] | None = None,
    signed: dict[str, dict] | None = None,
    home: dict[str, dict] | None = None,
) -> None:
    """Whole, without those that were removed when that could not be written down. What is not named stays as it is."""
    kept = {
        "devices": _devices() if devices is None else devices, "waiting": _waiting() if waiting is None else waiting,
        "signed": _signed() if signed is None else signed, "home": _home() if home is None else home,
    }  # fmt: skip
    signin._save(FILE, {**{what: {k: d for k, d in listed.items() if k not in _ended} for what, listed in kept.items()}, "gone": _gone()})
    _removed.clear()


def _note(k: str, d: dict | None) -> None:
    """One device that is in, anew; None: it is there no more."""
    with _lock:
        anew = lambda kept: {x: d if x == k else v for x, v in kept.items() if x != k or d}  # noqa: E731
        _save(anew(_devices()), signed=anew(_signed()), home=anew(_home()))


def _as_now(d: dict) -> dict | None:
    """A device with the profile it listens as. One that a person let in: theirs, or None when they are not on the list as they were then."""
    if "mark" not in d:
        return d if profiles.exists(d["profile"]) else None
    person = signin.still(d["address"], d["mark"])
    return {**d, "profile": person["profile"]} if person else None


def _many(devices: dict) -> bool:
    return sum(map(_alive, devices.values())) >= MOST_DEVICES


def _many_wait(waiting: dict) -> bool:
    return sum(k not in _ended and not _over_for(w) for k, w in waiting.items()) >= MOST_WAITING


def device_name(v) -> str:
    """What a device calls itself, for the list: one line, without what cannot be seen or turns the writing direction."""
    v = "".join(c if unicodedata.category(c)[0] != "C" else " " for c in v) if isinstance(v, str) else ""
    return " ".join(v.split())[:NAME_LENGTH].strip() or "A device"


# ── an invitation ──


def invite(profile, headers) -> dict:
    """A new one, which ends the one before: {"text", "id", "ends", "good": seconds, "away"}. The text is told this once. `away`: the device is in from
    outside too, as the port for outside is in use; else for home only."""
    global _open
    away = signin.is_on(signin._settings(True))  # OSError: it cannot be told, which is not the same as off
    if not isinstance(profile, str) or not profiles.exists(profile):
        raise signin.SetupError("choose a profile")
    with _lock:
        if _many(_devices()) if away else len(_home()) >= MOST_DEVICES:
            raise signin.SetupError(f"there is room for {MOST_DEVICES} devices: remove one first")
        home, server = home_address(headers), database.server_id()
        if not away and not (home and server):
            raise signin.SetupError("open this page by the server's IP address, then make an invitation")
        if away and _many_wait(_waiting()):
            raise signin.SetupError(f"{MOST_WAITING} devices wait for their first time outside: remove one first")
        end()
        secret = secrets.token_urlsafe(32)
        _open = {
            "id": secrets.token_hex(8), "hash": signin._hash(secret), "seal": seal(secret), "profile": profile,
            "opened": signin.opened(signin._settings(True)) if away else None, "until": time.monotonic() + GOOD, "ends": int(time.time() + GOOD),
        }  # fmt: skip
        said = {"text": text(signin.host() if away else "", secret, home, server), "id": _open["id"], "ends": _open["ends"], "good": GOOD, "away": away}
        return said


def end(which: str = "") -> None:
    """The invitation there is, or only this one, is good no more. A device that took it stays."""
    global _open
    with _lock:
        if _open and which in ("", _open["id"]):
            _over.append((_open["hash"], _state(_open) or "unknown"))
            if _open.get("key"):
                _taken.append(_open)
            _open = None


def end_outside() -> None:
    """The port for outside is closed. An invitation for home only does not hang on it."""
    with _lock:
        if _open and _open["opened"] is not None:
            end()


def _state(o: dict) -> str:
    return "used" if o.get("device") else "old" if time.monotonic() >= o["until"] else ""


def _find(given: str, waiting: dict[str, dict]) -> tuple[str, dict, str]:
    """An invitation by its hash: why it is good no more, or ""; what it is for; and the only key that can still redeem it, when a device took it at home."""
    for k, w in waiting.items():
        if secrets.compare_digest(w["invitation"], given) and k not in _ended:
            return _over_for(w), w, k
    if _open and secrets.compare_digest(_open["hash"], given):
        return _state(_open), _open, ""
    return next((why for h, why in reversed(_over) if secrets.compare_digest(h, given)), "unknown"), {}, ""


def redeem(secret, key, name) -> dict:
    """The device that comes with an invitation and its own new key is in: {"server", "profile", "device"}. The very same request again has the
    same answer, for a device whose answer got lost. Refused, else."""
    if not is_secret(secret) or not is_secret(key) or secret == key:
        raise Refused("unclear")
    given, k = signin._hash(secret), signin._hash(key)
    with _lock:
        if not signin.is_on():
            raise Refused("trouble")
        try:
            devices, waiting = _devices(), _waiting()
            why, ours, only = _find(given, waiting)
            if only and k != only:
                why = why or "used"
            if k in _signed():
                raise Refused("unclear")
            if k in devices or k in _ended or (k in waiting and k != only):
                if why == "" or k not in devices or k in _ended or not _alive(devices[k]):  # a key is made new for each invitation
                    raise Refused(why or "unclear")
                return _in(devices[k])
            if why:
                raise Refused(why)
            if k in _home():
                raise Refused("unclear")
            if not _still_for(ours):
                raise Refused("unknown")
            if _many(devices):
                raise Refused("later")
            now = int(time.time())
            who = (ours["id"], ours["name"]) if only else (secrets.token_hex(8), device_name(name))  # an admin may have named it meanwhile
            d = {"id": who[0], "name": who[1], "profile": ours["profile"], "made": now, "used": now, "shared": shared(key)}
            _save({**devices, k: d}, {x: w for x, w in waiting.items() if x != k})
        except OSError as e:
            print(f"  outside: a device could not be let in, its key cannot be written down ({e})")
            raise Refused("trouble") from None
        if not only:
            ours["device"], ours["key"] = d["id"], k  # `join` answers it too, when it asks at home next
        print("  outside: a device came in with an invitation")
        return _in(d)


def came_with(code: str, k: str) -> dict | None:
    """The answer once more, for a device that is in with this code and this key (both as hashes)."""
    try:
        d = _signed().get(k)
        return _in(now) if d and d.get("code") == code and k not in _ended and _alive(d) and (now := _as_now(d)) else None
    except OSError:
        raise Refused("trouble") from None


def let_in(address: str, mark: str, name: str, key: str, code: str) -> dict:
    """The device that this person of the list let in (server/letin.py) is in, with the answer of `redeem`. `code`: what it came with, as a hash."""
    k = signin._hash(key)
    with _lock:
        try:
            signed = _signed()
            if _is_known(k):  # a key is made new each time
                raise Refused("unclear")
            d = {"id": secrets.token_hex(8), "name": device_name(name), "address": address, "mark": mark, "made": int(time.time())}
            d = {**d, "used": d["made"], "shared": shared(key), "code": code, "new": True}
            if not (now := _as_now(d)):
                raise Refused("unknown")
            if has_many(address, mark):
                raise Refused("full")
            signed = {x: s for x, s in signed.items() if signin.is_on_list(s["address"], s["mark"])}  # what a full disk left of others goes
            said = _in(now)  # before it is written down: nothing can go wrong after that
            _save(signed={**signed, k: d})  # also those that look too old: the clock may be wrong (`_late`)
        except OSError as e:
            print(f"  outside: a device could not be let in, its key cannot be written down ({e})")
            raise Refused("trouble") from None
        print(f"  outside: {signin.hidden(address)} let a device in")
        return said


def has_many(address: str, mark: str) -> bool:
    """Whether this person has let in as many devices as they may. OSError: it cannot be told."""
    return sum(d["address"] == address and d["mark"] == mark and k not in _ended and _alive(d) for k, d in _signed().items()) >= MOST_SIGNED


def reserve(given, k, name) -> dict:
    """At home, where the name for outside may lead nowhere: the invitation is this key's alone from now on, until it is redeemed outside:
    {"ends", "profile"}. Both come as hashes, as `signin._hash` makes them: this port speaks plain http. The same again has the same answer."""
    if not all(isinstance(h, str) and re.fullmatch(r"[0-9a-f]{64}", h) for h in (given, k)) or given == k:
        raise Refused("unclear")
    with _lock:
        if not signin.is_on():
            raise Refused("trouble")
        try:
            devices, waiting = _devices(), _waiting()
            why, ours, only = _find(given, waiting)
            if why or only not in ("", k):
                raise Refused(why or "used")
            if only:
                return _reserved(ours)
            if _is_known(k):
                raise Refused("unclear")
            if not _still_for(ours):
                raise Refused("unknown")
            if _many(devices) or _many_wait(waiting):
                raise Refused("later")
            now = int(time.time())
            w = {
                "id": secrets.token_hex(8), "name": device_name(name), "profile": ours["profile"], "made": now, "invitation": given, "opened": ours["opened"],
                "ends": now + RESERVED,
            }  # fmt: skip
            _save(devices, {**waiting, k: w})
        except OSError as e:
            print(f"  outside: a device could not take its invitation at home, it cannot be written down ({e})")
            raise Refused("trouble") from None
        ours["device"] = w["id"]
        print("  outside: a device took its invitation at home")
        return _reserved(w)


def _reserved(w: dict) -> dict:
    return {"ends": w["ends"], "profile": _whose(w)}


def seal(secret: str) -> str:
    """What is kept of an invitation's secret for `join`, in memory only. Not its hash, which goes over plain http."""
    return _mac(secret.encode(), "wax-player join 1")


def _covered(sealed: str, k: str, value: str) -> str:
    """`shared` of the key with the hash `k`, covered or uncovered."""
    cover = _mac(bytes.fromhex(sealed), f"wax-player cover 1\n{k}")
    return bytes(a ^ b for a, b in zip(bytes.fromhex(value), bytes.fromhex(cover), strict=True)).hex()


def join(given, k, name, covered, check, before=None, before_proof=None) -> dict:
    """At home, in one step: the device is in, as the invitation says: at home only, or from outside too. {"server", "profile", "device", "away",
    "proof"}. `given` and `k` are hashes, as for `reserve`; `covered` is what `shared` makes of the key, under its cover; `check` shows that the device
    has seen the code, and goes over all that is sent. The answer's `proof` shows the same of this server. The same again has the same answer, for as
    long as the invitation would be good, but not after a restart. `before`: the device's place in the list until now, which this one replaces, with
    `before_proof`, made of what the two had in common. The lines of each value are in shared/cases/invitation.json."""
    if not all(isinstance(h, str) and re.fullmatch(r"[0-9a-f]{64}", h) for h in (given, k, covered, check)) or given == k or not isinstance(name, str):
        raise Refused("unclear")
    with _lock:
        o = next((o for o in (_open, *_taken) if o and secrets.compare_digest(o["hash"], given) and time.monotonic() < o["until"]), None)
        try:
            if not o:
                why, _, only = _find(given, _waiting())
                raise Refused(why or ("used" if only else "unknown"))
            server = database.server_id()
            try:
                right = _mac(bytes.fromhex(o["seal"]), "\n".join(("wax-player check 1", given, k, covered, server, name)))
            except UnicodeEncodeError:
                raise Refused("unclear") from None
            if not secrets.compare_digest(right, check):  # it is looked at first: whoever has not seen the code does not use it up
                raise Refused("unclear")
            away = o["opened"] is not None
            if o.get("device"):
                d = (_devices() if away else _home()).get(k)
                if o.get("key") != k or not d or k in _ended:
                    raise Refused("used")
            else:
                if away and not signin.is_on():
                    raise Refused("trouble")
                if _is_known(k) or k in _gone():
                    raise Refused("unclear")
                if not (_still_for(o) if away else profiles.exists(o["profile"])):
                    raise Refused("unknown")
                there = _devices() if away else _home()
                if _many(there) if away else len(there) >= MOST_DEVICES:
                    raise Refused("later")
                now = int(time.time())
                d = {"id": secrets.token_hex(8), "name": device_name(name), "profile": o["profile"], "made": now, "used": now}
                d["shared"] = _covered(o["seal"], k, covered)
                without = _without(before, before_proof, check)
                parts = {"devices": _devices(), "home": _home(), "signed": _signed()}
                parts["devices" if away else "home"][k] = d
                _save(**{what: {x: v for x, v in kept.items() if x != without} for what, kept in parts.items()})
                if without:
                    _ended.add(without)
                o["device"], o["key"] = d["id"], k
                print("  a device came in with an invitation, at home")
        except (OSError, sqlite3.Error) as e:
            print(f"  a device could not be let in at home, its key cannot be written down ({e})")
            raise Refused("trouble") from None
        said = {**_in(d), "away": away}
        lines = ("wax-player joined 1", check, said["server"], d["id"], d["profile"], "away" if away else "home")
        return {**said, "proof": _mac(bytes.fromhex(o["seal"]), "\n".join(lines))}


def _without(before, proof, check: str) -> str:
    """The key, as a hash, of the place that a device had until now, when it can show that it was its own; else ""."""
    if not isinstance(before, str) or not isinstance(proof, str) or not re.fullmatch(r"[0-9a-f]{64}", proof):
        return ""
    k, d = _there(before)
    return k if d and _has_shared(d) and secrets.compare_digest(_mac(bytes.fromhex(d["shared"]), f"wax-player before 1\n{check}"), proof) else ""


def _there(which) -> tuple[str, dict | None]:
    """A device that is in, by its id, with the hash of its key. OSError: it cannot be told."""
    return next(((k, d) for kept in (_devices(), _signed(), _home()) for k, d in kept.items() if d["id"] == which and k not in _ended), ("", None))


def _has_shared(d: dict) -> bool:
    return bool(re.fullmatch(r"[0-9a-f]{64}", str(d.get("shared"))))


def _still_for(o: dict) -> bool:
    """For the same opening of the same door, and a profile that is there. OSError: that cannot be told now."""
    settings = signin._settings(True)
    if "on" not in settings:  # it was a moment ago: the data folder is away
        raise signin.Unreadable("google-signin.json is away")
    return profiles.exists(o["profile"]) and signin.opened(settings) == o["opened"]


def _over_for(w: dict) -> str:
    """Why a device that took its invitation at home cannot come in with it any more, or ""."""
    return "old" if time.time() >= w["ends"] else "" if _still_for(w) else "unknown"


def tidy() -> None:
    """After each change of what is outside (door.follow): takes out of the file who took an invitation at home and can never come in with it, as the
    switch or the PIN is off, or the name or the profile is another. Not for their age: a clock may be wrong. Nor when something cannot be read."""
    try:
        with _lock:
            settings = signin._settings(True)
            if "on" not in settings:  # it never was, or the data folder is away
                return
            on, mark = signin.is_on(settings), signin.opened(settings)
            gone = [k for k, w in _waiting().items() if not on or k in _ended or w["opened"] != mark or not profiles.exists(w["profile"])]
            if gone:
                leave(*gone)
    except OSError as e:
        print(f"  outside: an invitation that a device took at home could not be ended in its file ({e})")


def _in(d: dict) -> dict:
    return {"server": database.server_id(), "profile": _whose(d), "device": d["id"]}


def _whose(d: dict) -> dict | None:
    return next(({k: p[k] for k in ("id", "name", "color")} for p in profiles.public() if p["id"] == d["profile"]), None)


# ── a device that is in ──


def _alive(d: dict) -> bool:
    """Both ways, as signin has it: a clock that was ahead for a moment locks nobody out once it is right again."""
    return abs(time.time() - d["used"]) < signin.DAYS * 86400


def by_key(key: str) -> dict:
    """Who this is, as signin.by_key says it. Refused: "signed_out" or "trouble"."""
    return by_session(signin._hash(key)) if is_secret(key) else _refuse("signed_out")


def _refuse(why: str):
    raise Refused(why)


def by_session(k: str) -> dict:
    if not signin.is_on():  # it is about to close, or its files are away
        raise Refused("trouble")
    try:
        w = _waiting().get(k)  # before the devices: while it comes in it goes from here to there
        d = _devices().get(k) or _signed().get(k)
        early = not d and w and k not in _ended and _over_for(w) != "unknown"
        unsure = d and "mark" in d and signin.is_on_list(d["address"], d["mark"])
    except OSError:
        raise Refused("trouble") from None
    if early:  # its invitation is not redeemed yet, or its days are over, if the clock is right: no reason to forget the key
        raise Refused("trouble")
    if not d or k in _ended:
        raise Refused("signed_out")
    if not (now := _as_now(d)):
        raise Refused("trouble" if unsure else "signed_out")  # unsure: the person is there, but without a profile for now
    if not _alive(d):
        raise Refused("signed_out" if _late(k, d) else "trouble")
    return {"session": k, "address": d.get("address", ""), "device": d["id"], "profile": now["profile"]}


def _late(k: str, d: dict) -> bool:
    """Whether a key that was not used for so long is deleted now. Not at once: a clock that jumps far ahead would sign everybody out for good."""
    now = time.time()
    if now < d["used"]:
        return False
    late = d.get("late")
    if isinstance(late, int | float) and 0 <= now - late < LATE:
        return False
    try:
        with _lock:
            if not (there := _devices().get(k) or _signed().get(k)):
                return True
            if isinstance(late, int | float) and now - late >= LATE:
                _note(k, None)
                return True
            _note(k, {**there, "late": int(now)})
    except OSError:
        pass
    return False


def _used_at_home(k: str, d: dict) -> None:
    """The device showed at home that it is this one (`prove`): that is a use as well. Not of one that was away for too long: its days outside are over."""
    now = int(time.time())
    if abs(now - d["used"]) < signin.USED_EVERY or abs(now - _noted.get(k, 0)) < signin.USED_EVERY / 12:
        return
    with _lock:
        _noted[k] = now
        home = k in _home()
        if (there := (_home() if home else {**_devices(), **_signed()}).get(k)) and k not in _ended and (home or _alive(there)):
            _note(k, {**{x: v for x, v in there.items() if x != "late"}, "used": now})


def used(k: str, key: str = "") -> None:
    """Notes that this key is in use, now and then; and what `prove` needs of it, once: it came in with a version that did not know that."""
    now = int(time.time())
    try:
        d = _devices().get(k) or _signed().get(k)
        new = {"shared": shared(key)} if d and key and d.get("shared") != shared(key) else {}
        # both ways: a time that a wrong clock noted is written anew
        if not d or (abs(now - d["used"]) < signin.USED_EVERY and "late" not in d and not new) or abs(now - _noted.get(k, 0)) < signin.USED_EVERY / 12:
            return
        with _lock:
            _noted[k] = now
            there = _devices().get(k) or _signed().get(k)
            if there and k not in _ended:
                _note(k, {**{x: v for x, v in there.items() if x != "late"}, "used": now, **new})
    except OSError as e:
        print(f"  outside: a device's last use could not be written down ({e})")


# ── the proof at home ──


def shared(key: str) -> str:
    """What the server keeps of a key for `prove`. Not its hash, which goes over plain http when an invitation is taken at home."""
    return _mac(key.encode(), "wax-player home 1")


def _mac(key: bytes, text: str) -> str:
    return hmac.new(key, text.encode(), hashlib.sha256).hexdigest()


def prove(device, random, at, own: tuple[str, int], who: str, gone: bool = False, mine=None) -> dict:
    """To a device that found a server at home: that this is the one it knows. `at` is the number address and port that it is connected to, `own`
    where that connection arrived, as the system says. They differ when somebody passes the question on, or something is in between (a proxy,
    Docker's bridge): no answer then, and the same "no" whatever is the reason. What it does not tell: whether somebody took this very address over
    and passes on what is said, or reads along. Only https could. A device that never leaves home has it too, and also while the port for outside is
    closed: it lets nobody in, and is no use of the key, as whoever asks shows none. `public` lists everyone who can get one,
    to be removed there; without a PIN only those for home are in it, so nobody else has a proof then.
    `gone`: the device also wants to hear that it is not in the list. "removed" comes with a proof over other words, "no_device" with none, as this
    server has nothing in common with it: anybody could say that. Everything else is "no_proof", which means that it cannot be told.
    `mine`: the device's own proof that it is used at home. It renews "last used", and so the signin.DAYS after which its key ends outside. It lets nobody
    in, as it could be recorded and sent again: outside only the key counts."""
    if not _may_ask(who):
        raise Refused("later")
    said = all(isinstance(v, str) for v in (device, random, at)) and is_secret(random)
    if not said or at != "{}:{}".format(*own[:2]) or home_address({"Host": at}) != at:
        raise Refused("no_proof")
    try:
        server = database.server_id()
        says = lambda d, what: _mac(bytes.fromhex(d["shared"]), "\n".join((f"wax-player {what} 1", random, at, server)))  # noqa: E731
        out = next((d for d in _gone().values() if d["id"] == device and _has_shared(d)), None) if gone else None
        if out:
            raise Refused("removed", {"proof": says(out, "gone")})
        k, d = _there(device)
        if d and _as_now(d) and _has_shared(d) and (admins.locked() or k in _home()):
            if isinstance(mine, str) and re.fullmatch(r"[0-9a-f]{64}", mine) and secrets.compare_digest(says(d, "here"), mine):
                with contextlib.suppress(OSError):
                    _used_at_home(k, d)
            return {"proof": says(d, "prove")}
        if gone and not any(x["id"] == device for kept in (_devices(), _signed(), _home(), _waiting()) for x in kept.values()):
            raise Refused("no_device")
    except (OSError, sqlite3.Error):
        pass
    raise Refused("no_proof")


def _may_ask(who: str) -> bool:
    now = time.monotonic()
    with _lock:
        for other in [a for a, times in _asked.items() if now - times[-1] >= 60]:
            del _asked[other]
        times = _asked.setdefault(who, collections.deque(maxlen=MOST_PROOFS))
        if len(times) == MOST_PROOFS and now - times[0] < 60:
            return False
        times.append(now)
        return True


def name_of(who: dict) -> str:
    try:
        return (_devices().get(who["session"]) or _signed().get(who["session"]) or {}).get("name", "")
    except OSError:
        return ""


def leave(*keys: str, removed: bool = False) -> None:
    """Out from now on. OSError: only until the next start, as it could not be written down. `removed`: somebody at home did that, not the device."""
    global _open
    with _lock:
        _ended.update(keys)
        devices, waiting, signed, home = _devices(), _waiting(), _signed(), _home()
        for k, d in ((k, d) for kept in (devices, signed, home) for k, d in kept.items() if removed and k in keys and _has_shared(d)):
            _removed[k] = {"id": d["id"], "shared": d["shared"], "at": int(time.time())}
        for w in (waiting[k] for k in keys if k in waiting):  # nor is its invitation anybody else's
            _over.append((w["invitation"], "unknown"))
            if _open and _open["hash"] == w["invitation"]:
                _open = None
        if any(k in kept for k in keys for kept in (devices, waiting, signed, home)):
            _save(*({k: d for k, d in kept.items() if k not in keys} for kept in (devices, waiting, signed, home)))


def leave_person(address) -> None:
    """Everything that a person let in, when they are taken off the list. They are out before that already: `_as_now`."""
    address = str(address or "").strip().lower()
    with _lock:
        if gone := [k for k, d in _signed().items() if d["address"].lower() == address]:
            leave(*gone, removed=True)


def _lists() -> tuple[dict, dict, dict, dict]:
    """What an admin may change now, in the order of `_save`. Without a PIN everybody is one: only those for home are theirs then."""
    return (_devices(), _waiting(), _signed(), _home()) if admins.locked() else ({}, {}, {}, _home())


def remove(which) -> None:
    with _lock:
        leave(*(k for kept in _lists() for k, d in kept.items() if d["id"] == which), removed=True)


def remove_all(but_home: bool = False) -> None:
    """`but_home`: those for home only stay, and their invitation."""
    with _lock:
        end_outside() if but_home else end()
        leave(*(k for kept in _lists()[: 3 if but_home else 4] for k in kept), removed=True)


def change(which, profile=None, name=None, seen=False) -> None:
    """Another profile, another name in the list, or (`seen`) no longer marked as new there."""
    if profile is not None and (not isinstance(profile, str) or not profiles.exists(profile)):
        raise signin.SetupError("choose a profile")
    new = {**({"profile": profile} if profile is not None else {}), **({"name": device_name(name)} if name is not None else {})}
    with _lock:
        lists = _lists()
        if not any(d["id"] == which for kept in lists for d in kept.values()):
            raise signin.SetupError("this device is not in the list any more")
        if "profile" in new and any(d["id"] == which for d in lists[2].values()):
            raise signin.SetupError("this device listens as the person who let it in: change the person's profile")
        anew = lambda d: {k: v for k, v in {**d, **new}.items() if k != "new" or not seen}  # noqa: E731
        new_lists = [{k: anew(d) if d["id"] == which else d for k, d in kept.items()} for kept in lists]
        _save(*new_lists) if admins.locked() else _save(home=new_lists[3])


def _may_wait(w: dict) -> bool:
    """Not over, or it cannot be told now, as google-signin.json is away: that hides nobody from the list, least of all those that are in."""
    try:
        return not _over_for(w)
    except OSError:
        return True


def public(only_home: bool = False) -> dict:
    """For the settings page: never a key, a hash or the text. `waits`: until when a device that was not in yet can come, else 0. `person`: who let
    it in, for those only. `unused`: too long not used outside, it does not get in there any more; `prove` still answers it, so it can be removed here.
    `home`: it is for home only. `only_home`: nothing but those."""
    waiting = []
    with contextlib.suppress(OSError):
        waiting = [(k, w) for k, w in _waiting().items() if k not in _ended and _may_wait(w) and not only_home]  # before the devices, as in by_session
    try:
        devices = [d for k, d in _devices().items() if k not in _ended]
        devices += [{**now, "person": d["address"]} for k, d in _signed().items() if k not in _ended and (now := _as_now(d))]
        devices = [] if only_home else devices
        devices += [{**d, "home": True} for k, d in _home().items() if k not in _ended]
    except OSError:
        devices = []
    devices += [{**w, "used": w["made"], "waits": w["ends"]} for _, w in waiting]
    with _lock:
        o = _open if _open and _state(_open) != "old" and (_open["opened"] is None or not only_home) else None
        invitation = {**{x: o[x] for x in ("id", "profile", "ends")}, "device": o.get("device", ""), "away": o["opened"] is not None} if o else None
    shown = [
        {
            **{x: d[x] for x in ("id", "name", "profile", "used")},
            "made": d.get("made", 0),
            "waits": d.get("waits", 0),
            "unused": not d.get("waits") and not d.get("home") and not _alive(d),
            "home": d.get("home") is True,
            **({"person": d["person"], "new": d.get("new") is True and _alive(d)} if "person" in d else {}),
        }
        for d in devices
    ]
    return {"devices": sorted(shown, key=lambda d: -d["used"]), "invitation": invitation}


def forget() -> None:
    """For the tests: as after a start."""
    global _open
    _open = None
    _over.clear()
    _taken.clear()
    _ended.clear()
    _removed.clear()
    _noted.clear()
    _asked.clear()
