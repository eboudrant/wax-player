"""
wax-player: devices that are let in by an invitation, for the port for outside (server/door.py)
An admin makes an invitation at home, for one profile; the page shows it as a square code. A device that scans it redeems it once, at the
address for outside, with a key that it made itself. From then on that key is who it is: no account, and never an admin's.

- the text of the code: "wax-player://invite/1/<name for outside>/<secret>/<address at home, or ->/<lasting name, or ->", always the same parts, nothing
  escaped, and never an https address. Versions before wrote "wax-player 1 <the same with spaces>", which clients read as well. The cases are in
  shared/cases/invitation.json.
- an invitation is only in memory, as a hash: one at a time, good once, for GOOD seconds. It ends with the port, with the name for outside and with
  its profile (`end`), and at a restart.
- the name for outside often leads nowhere at home. There a device takes the invitation at home's port, with hashes only, as that port speaks plain
  http (`reserve`): from then on its key alone can redeem it, outside, for RESERVED seconds. Until then it opens nothing. It outlives a restart, and
  ends with the switch, the PIN, the name for outside and its profile (`tidy`), or when the device signs out before it was in (`give_up`).
- for a device without a camera the page shows a second code beside it, 8 digits to type, for the same invitation and at home only (`take_typed`). The
  device makes the secret itself then, and sends its hash: the invitation's own is told to nobody. TRIES wrong ones, from whomever, end that code, not
  the square one. It is in memory only, told once, and in no answer of `public`.
- a device's key: 32 random bytes of its own, sent with every request as X-Wax-Key. Here only its hash. It ends after signin.DAYS without use, and at
  once when it is removed.
- at home a device asks for a proof that this is the server it knows, before it uses what it finds there (`prove`). Both have the key, so no more is
  needed than a value made of it, which is noted when the key comes: only outside, by https.
- a device that a person of the list let in (server/letin.py) is kept here too, with that person and their mark (server/signin.py). It listens as the
  profile they have now, and is out once they are off the list. In a part of its own, which versions before do not read: they cannot tell whose it is.
- "signed_out" is said only when this is sure: the device then forgets its key. A file that cannot be read, or a clock that is wrong, is "trouble".

data/devices.json (0600), in no backup, and nothing of a key goes to a page:
{"devices": {hash of the key: {"id", "name", "profile", "made", "used", "late", "shared": for `prove`, once the key was here}},
 "signed": {hash of the key: {"id", "name", "address", "mark", "made", "used", "late", "shared", "code": the hash of what it came with,
  "new": until an admin has seen it}},
 "waiting": {hash of the key: {"id", "name", "profile", "made", "invitation": the hash of its secret, "opened", "ends"}}}
A file of its own: a version from before that is gone back to writes signed-in.json without what it does not know.
"""

from __future__ import annotations

import base64
import binascii
import collections
import contextlib
import functools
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
DIGITS = 8  # of the code that is typed
TRIES = 5  # wrong ones for one invitation, whoever sends them: an address is changed easily
IDLE = 30 * 86400  # seconds without use outside, after which the settings offer to remove who is in
MOST_DEVICES = 50
MOST_WAITING = 10
MOST_SIGNED = 10  # that one person let in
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
    "wrong_code": (403, "this is not the code: look at it again"),
    "code_over": (410, "too many wrong codes: make a new invitation"),
    "not_open": (410, "there is no invitation open: make one first"),
    "full": (409, "there is no room for one more device: remove one first"),
    "no_proof": (404, "there is no proof for this"),
    "later": (429, "too much at once: wait a moment"),
    "trouble": (503, "this server cannot tell right now: try again"),
    "signed_out": (401, "this device is signed out"),
}

_lock = threading.RLock()  # one change at a time
# the invitation there is: {"id", "hash", "profile", "opened", "until", "ends", "device", "code", "wrong": its tries, each the code and both hashes}
_open: dict | None = None
_last: tuple[str, str] = "", ""  # the typed code of the invitation before, and why it is good no more: only who types exactly that is told
_over: collections.deque[tuple[str, str]] = collections.deque(maxlen=50)  # (hash, why) of those before
_ended: set[str] = set()  # keys that were removed, also when that could not be written down
_noted: dict[str, float] = {}
_asked: dict[str, collections.deque[float]] = {}  # address: when it asked for a proof, the last minute


class Refused(Exception):
    """`why`: a word of WHY. `more`: what else the answer says."""

    def __init__(self, why: str, **more):
        super().__init__(why)
        self.why, self.more = why, more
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
    return "wax-player://invite/" + "/".join(("1", name, secret, *((home, server) if home and server else ("-", "-"))))


# ── what is kept ──


def _devices() -> dict[str, dict]:
    """OSError: it cannot be read, or the data folder is away. That is not the same as nobody."""
    return _kept("devices", "used", "profile")


def _signed() -> dict[str, dict]:
    """Those that a person let in, also of somebody who is off the list since (`_as_now`). OSError as above."""
    return _kept("signed", "used", "address", "mark")


def _waiting() -> dict[str, dict]:
    """Those that took their invitation at home and were not in yet, over or not (`_over_for`). OSError as above."""
    return _kept("waiting", "ends", "profile", "invitation", "opened")


def _kept(what: str, when: str, *more: str) -> dict[str, dict]:
    found = signin._load(FILE, True).get(what)
    if found is None and not config.DATA_DIR.is_dir():
        raise signin.Unreadable("the data folder is away")
    if found is not None and not isinstance(found, dict):
        raise signin.Unreadable("its list is no list of devices")
    fits = lambda d: isinstance(d, dict) and all(isinstance(d.get(k), str) for k in ("id", "name", *more)) and isinstance(d.get(when), int | float)  # noqa: E731
    return {k: d for k, d in (found or {}).items() if fits(d)}


def _save(devices: dict[str, dict] | None = None, waiting: dict[str, dict] | None = None, signed: dict[str, dict] | None = None) -> None:
    """Whole, without those that were removed when that could not be written down. What is not named stays as it is."""
    kept = {
        "devices": _devices() if devices is None else devices, "waiting": _waiting() if waiting is None else waiting,
        "signed": _signed() if signed is None else signed,
    }  # fmt: skip
    signin._save(FILE, {what: {k: d for k, d in listed.items() if k not in _ended} for what, listed in kept.items()})


def _note(k: str, d: dict | None) -> None:
    """One device that is in, anew; None: it is there no more."""
    with _lock:
        anew = lambda kept: {x: d if x == k else v for x, v in kept.items() if x != k or d}  # noqa: E731
        _save(anew(_devices()), signed=anew(_signed()))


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
    """A new one, which ends the one before: {"text", "code", "id", "ends", "good": seconds}. The text and the code to type are told this once."""
    global _open, _last
    if not signin.is_on():
        raise signin.SetupError('turn on "Open to the outside" first: an invitation needs it' if admins.locked() else signin.PIN_FIRST)
    if not isinstance(profile, str) or not profiles.exists(profile):
        raise signin.SetupError("choose a profile")
    with _lock:
        if _many(_devices()):
            raise signin.SetupError(f"there is room for {MOST_DEVICES} devices: remove one first")
        if _many_wait(_waiting()):
            raise signin.SetupError(f"{MOST_WAITING} devices wait for their first time outside: remove one first")
        end()
        secret, code = secrets.token_urlsafe(32), f"{secrets.randbelow(10**DIGITS):0{DIGITS}}"
        _last = "", ""
        _open = {
            "id": secrets.token_hex(8), "hash": signin._hash(secret), "profile": profile, "opened": signin.opened(signin._settings(True)),
            "until": time.monotonic() + GOOD, "ends": int(time.time() + GOOD), "code": code, "wrong": [],
        }  # fmt: skip
        told = {"text": text(signin.host(), secret, home_address(headers), database.server_id()), "code": code}
        return {**told, "id": _open["id"], "ends": _open["ends"], "good": GOOD}


def end(which: str = "") -> None:
    """The invitation there is, or only this one, is good no more. A device that took it stays."""
    with _lock:
        if _open and which in ("", _open["id"]):
            _close(_state(_open))


def _close(why: str) -> None:
    """Under the lock: the invitation there is, is no more. `why`: "" when it was good until now."""
    global _open, _last
    _over.append((_open["hash"], why or "unknown"))
    _last = _open["code"], why
    _open = None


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
            ours["device"] = d["id"]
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
            if k in signed or k in _devices() or k in _waiting() or k in _ended:  # a key is made new each time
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
    with _taking(given, k):
        devices, waiting = _devices(), _waiting()
        why, ours, only = _find(given, waiting)
        if why or only not in ("", k):
            raise Refused(why or "used")
        if only:
            return _reserved(ours)
        if k in devices or k in waiting or k in _signed() or k in _ended:
            raise Refused("unclear")
        return _reserved(_take(ours, given, k, name))


def take_typed(code, given, k, name) -> dict:
    """At home, by the code that a person typed: as `reserve`, but `given` is the hash of a secret that the device made itself. The answer tells what
    it would have read in the square code: {"ends", "profile", "host": the name for outside, "server": the lasting name}."""
    code = re.sub(r"\s", "", code) if isinstance(code, str) else ""
    if not re.fullmatch(rf"[0-9]{{{DIGITS}}}", code):
        raise Refused("unclear")
    with _taking(given, k):
        waiting = _waiting()
        told = {"host": signin.host(), "server": database.server_id()}
        if (w := waiting.get(k)) and secrets.compare_digest(w["invitation"], given) and k not in _ended and not _over_for(w):
            return {**_reserved(w), **told}  # its answer got lost. No try
        known = {*_devices(), *waiting, *_signed(), *_ended, *(w["invitation"] for w in waiting.values()), *(h for h, _ in _over)}
        if _open:
            known.add(_open["hash"])
        if given in known or k in known:
            raise Refused("unclear")
        ours = _typed(code, given, k)
        return {**_reserved(_take(ours, given, k, name)), **told}


def _typed(code: str, given: str, k: str) -> dict:
    """Under the lock: the open invitation, when this is its code. A wrong one counts, but not the very same request again: its
    answer may have got lost. When none is open, no code opens anything: only who has typed
    exactly the one of the last invitation is told what became of it."""
    if _open and not _state(_open):
        wrong = _open["wrong"]
        if len(wrong) < TRIES and secrets.compare_digest(_open["code"], code):
            return _open
        if len(wrong) < TRIES and (code, given, k) not in wrong:
            wrong.append((code, given, k))
        left = TRIES - len(wrong)
        raise Refused("wrong_code", left=left) if left else Refused("code_over")
    last, why = (_open["code"], _state(_open)) if _open else _last
    raise Refused(why if why and secrets.compare_digest(last, code) else "not_open")


@contextlib.contextmanager
def _taking(given, k):
    """Under the lock, with two hashes, while the port for outside is on. What cannot be written down is "trouble", and changes nothing."""
    if not all(isinstance(h, str) and re.fullmatch(r"[0-9a-f]{64}", h) for h in (given, k)) or given == k:
        raise Refused("unclear")
    with _lock:
        if not signin.is_on():
            raise Refused("trouble")
        try:
            yield
        except OSError as e:
            print(f"  outside: a device could not take its invitation at home, it cannot be written down ({e})")
            raise Refused("trouble") from None


def _take(ours: dict, given: str, k: str, name) -> dict:
    """Under the lock: the open invitation is this key's alone, with this secret."""
    devices, waiting = _devices(), _waiting()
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
    ours["device"] = w["id"]
    print("  outside: a device took its invitation at home")
    return w


def _reserved(w: dict) -> dict:
    return {"ends": w["ends"], "profile": _whose(w)}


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


def prove(device, random, at, own: tuple[str, int] | str, who: str) -> dict:
    """To a device that found a server at home: that this is the one it knows. `at` is the number address and port that it is connected to, `own`
    where that connection arrived, as the system says. They differ when somebody passes the question on, or something is in between (a proxy,
    Docker's bridge): no answer then, and the same "no" whatever is the reason. What it does not tell: whether somebody took this very address over
    and passes on what is said, or reads along. Only https could. A device that never leaves home has it too, and also while the port for outside is
    closed: it lets nobody in, and is no use of the key, as whoever asks shows none. `public` lists everyone who can get one,
    to be removed there; without a PIN that list is closed, so there is no proof either."""
    if not _may_ask(who):
        raise Refused("later")
    said = all(isinstance(v, str) for v in (device, random, at)) and is_secret(random)
    if not said or not isinstance(own, tuple) or at != "{}:{}".format(*own[:2]) or home_address({"Host": at}) != at or not admins.locked():
        raise Refused("no_proof")
    try:
        d = next((d for k, d in [*_devices().items(), *_signed().items()] if d["id"] == device and k not in _ended), None)
        if d and _is_known(d) and re.fullmatch(r"[0-9a-f]{64}", str(d.get("shared"))):
            return {"proof": _mac(bytes.fromhex(d["shared"]), "\n".join(("wax-player prove 1", random, at, database.server_id())))}
    except (OSError, sqlite3.Error):
        pass
    raise Refused("no_proof")


def _is_known(d: dict) -> bool:
    """On the list, whatever became of its profile: the proof lets nobody in, and a device without one would ask its person each time whether this is
    their home. One that a person let in, for as long as they are on the list as they were."""
    return "mark" not in d or signin.is_on_list(d["address"], d["mark"])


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


def leave(*keys: str) -> None:
    """Out from now on. OSError: only until the next start, as it could not be written down."""
    with _lock:
        _ended.update(keys)
        devices, waiting, signed = _devices(), _waiting(), _signed()
        for w in (waiting[k] for k in keys if k in waiting):  # nor is its invitation anybody else's
            if _open and _open.get("device") == w["id"]:
                _close("used")
            if (w["invitation"], "unknown") not in _over:  # asked again, as it could not be written down
                _over.append((w["invitation"], "unknown"))
        if any(k in devices or k in waiting or k in signed for k in keys):
            _save(*({k: d for k, d in kept.items() if k not in keys} for kept in (devices, waiting, signed)))


def give_up(key: str) -> bool:
    """The device signs out, and `by_key` does not let it in: it took its invitation at home and was not in yet, or it signed out before and that
    could not be written down. False: there is nothing to sign out. OSError as `leave`; Refused: it cannot be told now."""
    if not is_secret(key):
        return False
    k = signin._hash(key)
    with _lock:
        try:
            was_in = k in _devices() or k in _signed()
            if not signin.is_on() or not (k in _ended if was_in else k in _waiting()):
                return False
        except OSError:
            raise Refused("trouble") from None
        leave(k)
        return True


def leave_person(address) -> None:
    """Everything that a person let in, when they are taken off the list. They are out before that already: `_as_now`."""
    address = str(address or "").strip().lower()
    with _lock:
        if gone := [k for k, d in _signed().items() if d["address"].lower() == address]:
            leave(*gone)


def remove(which) -> None:
    with _lock:
        leave(*(k for k, d in [*_devices().items(), *_waiting().items(), *_signed().items()] if d["id"] == which))


def remove_all() -> None:
    with _lock:
        end()
        leave(*_devices(), *_waiting(), *_signed())


def change(which, profile=None, name=None, seen=False) -> None:
    """Another profile, another name in the list, or (`seen`) no longer marked as new there."""
    if profile is not None and (not isinstance(profile, str) or not profiles.exists(profile)):
        raise signin.SetupError("choose a profile")
    new = {**({"profile": profile} if profile is not None else {}), **({"name": device_name(name)} if name is not None else {})}
    with _lock:
        lists = _devices(), _waiting(), _signed()
        if not any(d["id"] == which for kept in lists for d in kept.values()):
            raise signin.SetupError("this device is not in the list any more")
        if "profile" in new and any(d["id"] == which for d in lists[2].values()):
            raise signin.SetupError("this device listens as the person who let it in: change the person's profile")
        anew = lambda d: {k: v for k, v in {**d, **new}.items() if k != "new" or not seen}  # noqa: E731
        _save(*({k: anew(d) if d["id"] == which else d for k, d in kept.items()} for kept in lists))


def _may_wait(w: dict) -> bool:
    """Not over, or it cannot be told now, as google-signin.json is away: that hides nobody from the list, least of all those that are in."""
    try:
        return not _over_for(w)
    except OSError:
        return True


def public() -> dict:
    """For the settings page: never a key, a hash or the text. `waits`: until when a device that was not in yet can come, else 0. `person`: who let
    it in, for those only. `unused`: too long not used outside, it does not get in there any more; `prove` still answers it, so it can be removed here."""
    waiting = []
    with contextlib.suppress(OSError):
        waiting = [(k, w) for k, w in _waiting().items() if k not in _ended and _may_wait(w)]  # before the devices, as in by_session
    try:
        devices = [d for k, d in _devices().items() if k not in _ended]
        devices += [{**now, "person": d["address"]} for k, d in _signed().items() if k not in _ended and (now := _as_now(d))]
    except OSError:
        devices = []
    devices += [{**w, "used": w["made"], "waits": w["ends"]} for _, w in waiting]
    with _lock:
        o = _open if _open and _state(_open) != "old" else None
        invitation = (
            {"id": o["id"], "profile": o["profile"], "ends": o["ends"], "device": o.get("device", ""), "code_over": len(o["wrong"]) >= TRIES} if o else None
        )
    shown = [
        {
            **{x: d[x] for x in ("id", "name", "profile", "used")},
            "made": d.get("made", 0),
            "waits": d.get("waits", 0),
            "unused": not d.get("waits") and not _alive(d),
            **({"person": d["person"], "new": d.get("new") is True and _alive(d)} if "person" in d else {}),
        }
        for d in devices
    ]
    return {"devices": sorted(shown, key=lambda d: -d["used"]), "invitation": invitation}


def mark_idle(lines: list[dict]) -> None:
    """Which of the browsers and devices, as `public` lists them, were not used outside for IDLE: "idle". Use at home is not known: nothing says there
    who it is. Not one that waits, that has its own end; and none at all while the clock is behind what was noted already."""
    now = time.time()
    behind = any(x["used"] > now + 60 for x in lines)
    for x in lines:
        x["idle"] = not behind and not x.get("waits") and now - x["used"] >= IDLE


def remove_idle(which) -> None:
    """Of those that an admin saw and said yes to (`which`: their ids), the ones that are idle still. OSError as `leave`."""
    if not isinstance(which, list) or not all(isinstance(w, str) for w in which):
        raise signin.SetupError("which ones?")
    with _lock, signin._lock:  # nobody notes a use in between
        browsers, devices = signin.public()["browsers"], public()["devices"]
        mark_idle(browsers + devices)
        gone = {x["id"] for x in devices if x["idle"] and x["id"] in which}
        ends = [lambda: leave(*(k for k, d in [*_devices().items(), *_signed().items()] if d["id"] in gone))]
        ends += [functools.partial(signin.remove_browser, b["id"]) for b in browsers if b["idle"] and b["id"] in which]
        trouble = None
        for end_it in ends:  # one that cannot be written down keeps none of the others in
            try:
                end_it()
            except OSError as e:
                trouble = trouble or e
        if trouble:
            raise trouble


def forget() -> None:
    """For the tests: as after a start."""
    global _open, _last
    _open, _last = None, ("", "")
    _over.clear()
    _ended.clear()
    _noted.clear()
    _asked.clear()
