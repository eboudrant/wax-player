"""
wax-player: admins, and their PIN
Without a PIN nothing is kept from anyone, as before. Once an admin has set one, a change needs an admin's profile on a device where the PIN
was typed, once: the device is given a long random token and sends it along (the page in a cookie it cannot read, another client in X-Wax-Admin).

`anyone` is the list of what everybody may do: play, like, choose a device, their theme, correct an album. Any other change is an admin's,
so a new one is guarded until it is written there. What only shows something is for everyone, but for the few in `ADMIN_READS`.
Who is an admin: the first profile, and those an admin made one (u.profiles.can_edit). The first may be one no longer; there always is one.

data/admin.json (mode 0600) has the PIN and the tokens as hashes, never themselves, and whether the PIN has exactly 4 digits. It is in no
backup. A forgotten PIN: delete that file, on the machine wax-player runs on; it is looked at with each request, so nothing has to be
started again. A file that cannot be read keeps the settings closed. Too many wrong PINs mean a wait, the same for everybody at home, and
for everybody else: an address is easily changed.

It keeps settings from other people of the house. Likes and history are not behind it: whoever writes requests by hand can name any profile.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import secrets
import threading
import time
from pathlib import Path

from server import config, profiles

HEADER = "X-Wax-Admin"
COOKIE_DAYS = 400  # the longest a browser keeps one
LINK_SECONDS = 120  # a browser may ask twice for what it keeps
MOST_DEVICES = 200  # tokens kept, the oldest leave first
FREE_TRIES = 5
FIRST_WAIT, LONGEST_WAIT = 30, 3600  # seconds
REFUSED = "Only an admin can change this."
PIN_RE = re.compile(r"[0-9]{4,12}")

_ANYONE = re.compile(
    r"/api/(?:"
    r"player/.+|browser/(?:select|sync|bye)|history/\d+/play|like|outbox|scan"
    r"|playlists(?:/.+)?|podcasts/.+"  # each profile's own (server/playlists.py, server/podcasts.py)
    r"|albums/\d+/(?:tags|details|info/refresh|cover(?:/reset|/upload)?|titles(?:/find)?)|sets(?:/.+)?"
    r"|renderers/(?:search|select|power|volume_again)|settings/theme"
    r"|jam/(?:start|name|code|close|away|skip|end)"  # whoever is at home (server/jam.py)
    r"|admin/(?:pin|unlock|lock)|outside/(?:reserve|prove)"  # who has an invitation is no admin
    r")"
)
ADMIN_READS = re.compile(r"/api/(?:fs|discogs|outside|log(?:/.*)?|backup(?:/.*)?)")


class AdminError(ValueError):
    def __init__(self, message: str, status: int = 400, wait: int = 0):
        super().__init__(message)
        self.status = status
        self.wait = wait


def anyone(path: str) -> bool:
    """Whether everybody may ask for this change."""
    return bool(_ANYONE.fullmatch(path))


# ── what is kept ──

_lock = threading.RLock()  # one PIN looked at, or one change of the file, at a time
_read: tuple = (None, {})  # what the file looked like, and what it said
_wrong = {False: 0, True: 0}  # tries at home, and from outside (server/access.py): neither makes the other wait
_until = {False: 0.0, True: 0.0}
_links: dict[str, tuple[str, float]] = {}  # hash of the key -> (the path it opens, until when); lost with a restart


changes = 0  # a PIN set or taken away, or its length learnt, since the start (server/news.py)


def _file() -> Path:
    return config.DATA_DIR / "admin.json"


def _load() -> dict:
    """{} without a PIN; {"broken": True} when the file is there and says nothing that can be used."""
    global _read
    try:
        st = _file().stat()
    except FileNotFoundError:
        return {}
    except OSError:
        return {"broken": True}
    seen = (str(_file()), st.st_ino, st.st_mtime_ns, st.st_size)
    was = _read
    if was[0] == seen:
        return was[1]
    try:
        d = json.loads(_file().read_text(encoding="utf-8"))
        bytes.fromhex(d["salt"]), bytes.fromhex(d["pin"])
        if not isinstance(d["devices"], dict):
            raise TypeError("devices")
    except FileNotFoundError:
        return {}
    except (OSError, ValueError, KeyError, TypeError):
        return {"broken": True}
    _read = (seen, d)
    return d


def _save(d: dict) -> None:
    f = _file()
    tmp = f.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as out:
        json.dump(d, out)
    os.replace(tmp, f)


CAN = hasattr(hashlib, "scrypt")  # a Python without OpenSSL has none: no PIN can be kept or looked at there
NO_WAY = "a PIN cannot be used here: this Python has no OpenSSL"


def _hash(pin: str, salt: bytes) -> bytes:
    return hashlib.scrypt(pin.encode(), salt=salt, n=2**14, r=8, p=1)


def _token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def _new_token(d: dict) -> str:
    token = secrets.token_urlsafe(32)
    d["devices"][_token_hash(token)] = int(time.time())
    for old in sorted(d["devices"], key=d["devices"].get)[:-MOST_DEVICES]:
        del d["devices"][old]
    return token


# ── who may ──


def locked() -> bool:
    """There is a PIN."""
    return bool(_load())


def cookie_name() -> str:
    return f"wax_admin_{config.HTTP_PORT}"  # a browser sends cookies to every port of a machine


def token_of(headers) -> str:
    if headers.get(HEADER):
        return headers[HEADER]
    return cookie_of(headers, cookie_name())


def cookie_of(headers, wanted: str) -> str:
    """By hand: SimpleCookie gives up on all of them for one it cannot read, and other programs of this machine have theirs here too."""
    for part in (headers.get("Cookie") or "").split(";"):
        name, _, value = part.partition("=")
        if name.strip(" \t") == wanted:  # no other blank: a browser takes "__Host-..." after one for another name, which any site of the domain can set
            return value.strip(" \t")
    return ""


def cookie(token: str) -> str:
    """The page's token: its scripts cannot read it, another site cannot have it sent. "" takes it away."""
    return f"{cookie_name()}={token}; Path=/; HttpOnly; SameSite=Strict; Max-Age={COOKIE_DAYS * 86400 if token else 0}"


def known_device(headers) -> bool:
    """The PIN was typed on this device."""
    token = token_of(headers)
    return CAN and bool(token) and _token_hash(token) in _load().get("devices", {})


def may(headers) -> bool:
    """Whether this request may change what is an admin's."""
    return not locked() or (profiles.is_admin(profiles.current()) and known_device(headers))


def link(path: str) -> str:
    """`path` with a key that opens it alone, for two minutes: for a client that has a browser keep a file, which sends no token along."""
    now = time.monotonic()
    key = secrets.token_urlsafe(32)
    with _lock:
        for old in [k for k, (_, until) in _links.items() if until <= now]:
            del _links[old]
        _links[_token_hash(key)] = (path, now + LINK_SECONDS)
    return f"{path}?key={key}"


def opens(path: str, key: str) -> bool:
    """Whether `key` was given for this path, a moment ago."""
    with _lock:
        known = _links.get(_token_hash(key)) if key else None
    return bool(known) and known[0] == path and time.monotonic() < known[1]


def public(headers, outside: bool) -> dict:
    """For the page and other clients. pin: there is one; device: it was typed on this one; may: everything can be changed from here now."""
    return state(known_device(headers), may(headers), outside)


def state(device: bool, may: bool, outside: bool) -> dict:
    """four_digits, at home only: the PIN is known to have exactly 4, so that a client can draw a box for each. A longer one and one whose
    length is not known yet are the same answer, and the length is said nowhere."""
    return {"pin": locked(), "device": device, "may": may} | ({} if outside else {"four_digits": _load().get("four_digits") is True})


# ── the PIN ──


def _check(pin, outside: bool = False) -> dict:
    """What is kept, once `pin` is the right one."""
    d = _load()
    if d.get("broken"):
        raise AdminError("the PIN cannot be read: delete admin.json in Wax Player's data folder, then set a new one", 409)
    if not d:
        raise AdminError("there is no PIN", 409)
    if not CAN:
        raise AdminError(NO_WAY, 409)
    wait = int(_until[outside] - time.monotonic()) + 1
    if _until[outside] and wait > 0:
        raise AdminError(f"too many wrong PINs: try again in {_words(wait)}", 429, wait)
    if isinstance(pin, str) and PIN_RE.fullmatch(pin) and hmac.compare_digest(_hash(pin, bytes.fromhex(d["salt"])), bytes.fromhex(d["pin"])):
        _wrong[outside], _until[outside] = 0, 0.0
        return d
    _wrong[outside] += 1
    if _wrong[outside] < FREE_TRIES:
        raise AdminError("this is not the PIN", 403)
    wait = min(LONGEST_WAIT, FIRST_WAIT * 2 ** min(_wrong[outside] - FREE_TRIES, 10))
    _until[outside] = time.monotonic() + wait
    raise AdminError(f"this is not the PIN: try again in {_words(wait)}", 429, wait)


def _words(seconds: int) -> str:
    if seconds < 90:
        return f"{seconds} seconds"
    return f"{-(-seconds // 60)} minutes"


def unlock(pin, outside: bool = False) -> str:
    """The PIN typed on a device: its token."""
    global changes
    with _lock:
        d = _copy(_check(pin, outside))
        new = d.get("four_digits") != (len(pin) == 4)
        d["four_digits"] = len(pin) == 4  # a PIN from before this was noted
        token = _new_token(d)
        _save(d)
        changes += new
        return token


def _easy(pin: str) -> bool:
    """Four times the same digit, or a row up or down. Only a new PIN is asked this: one in use goes on working, and nothing says that it is easy."""
    return len(pin) == 4 and (len(set(pin)) == 1 or pin in "0123456789" or pin in "9876543210")


def set_pin(pin, current=None) -> str:
    """The first PIN, or another one: every other device is asked for it again. The token of the device that set it."""
    global changes
    if not isinstance(pin, str) or not PIN_RE.fullmatch(pin):
        raise AdminError("a PIN is 4 to 12 digits")
    if not CAN:
        raise AdminError(NO_WAY, 409)
    if _easy(pin):  # before the one now is looked at: this is no try of it
        raise AdminError("That one is easy to guess. Choose another.")
    if not profiles.is_admin(profiles.current()):
        raise AdminError(REFUSED, 403)
    with _lock:
        if locked():
            _check(current)
        else:
            try:
                _outside().without_a_pin()  # the last PIN's door does not open with this one
            except OSError as e:
                raise AdminError(f"no PIN was set, because Settings > Wax Everywhere could not be turned off first ({e})", 500) from None
        salt = secrets.token_bytes(16)
        _links.clear()
        d = {"salt": salt.hex(), "pin": _hash(pin, salt).hex(), "four_digits": len(pin) == 4, "devices": {}}
        token = _new_token(d)
        _save(d)
        changes += 1
        return token


def remove_pin(current) -> None:
    """No PIN any more: everybody can change everything, as before there was one."""
    global changes
    with _lock:
        _check(current)
        if _outside().is_switched_on():
            raise AdminError("turn off Settings > Wax Everywhere first: without a PIN it cannot be open", 409)
        _file().unlink(missing_ok=True)
        changes += 1
        _links.clear()


def _outside():
    from server import signin  # it asks here whether there is a PIN

    return signin


def forget(headers) -> None:
    """This device is asked for the PIN again."""
    with _lock:
        if known_device(headers):
            d = _copy(_load())
            del d["devices"][_token_hash(token_of(headers))]
            _save(d)


def _copy(d: dict) -> dict:
    return {**d, "devices": dict(d["devices"])}  # what others read meanwhile stays whole
