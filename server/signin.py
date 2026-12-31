"""
wax-player: signing in with Google, for the port for outside (server/door.py)
Home never needs it. Nothing here depends on what a visitor's headers say: the way back is built from the name the owner typed.

- begin: the visitor goes to Google with three values made from one secret, which only a cookie of their browser holds. So the way back is worth
  something in that browser alone, and nothing is kept here for whoever starts and never comes back.
- finish: Google's code is changed for an identity, straight from Google over TLS, which is what makes it trustworthy without checking its
  signature (OpenID Connect Core 3.1.3.7). It counts when it was made for this client and this visit, and Google calls the address verified.
- the list: only whoever is on it comes in, each address with its one profile. No list, or one that cannot be read: nobody. The account's own number is
  noted at the first sign-in, and has to be the same from then on: an address can change hands. The mark is made then too: who left the list
  and is put there again has another one, so what they were signed in with before stays worth nothing.
- a session: a long random key in a cookie; here only its hash. It ends after DAYS without use, at once when it or its person is removed.

data/google-signin.json (0600): {"on", "by", "why", "opened", "host", "client_id", "client_secret", "people": [{"address", "profile", "number", "mark"}]}
data/signed-in.json (0600): {"sessions": {hash: {"address", "mark", "browser", "made", "used"}}, "known": {hash: {"address", "used"}}}.
Neither is in a backup, neither goes to a page. `known`: browsers that somebody of the list signed in with before. That opens nothing, but their
tries are counted apart, so strangers who try without end do not keep them out.
"""

from __future__ import annotations

import base64
import collections
import contextlib
import hashlib
import hmac
import http.client
import json
import os
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from server import access, admins, config, profiles

# Google's addresses; tests put a pretend Google in their place
CONSENT = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN = "https://oauth2.googleapis.com/token"  # noqa: S105 - an address
ISSUERS = ("https://accounts.google.com", "accounts.google.com")

DAYS = 90  # without use
START_SECONDS = 600  # to sign in at Google
CLOCK_OFF = 300  # seconds that this machine's clock may be wrong
USED_EVERY = 3600  # seconds between two notes of the last use
MOST_SESSIONS = MOST_KNOWN = 100  # for each address, the one used longest ago leaves first
MOST_ANSWER = 64 * 1024
BY = {True: "on", False: "off"}  # how the switch was left in a version where it alone opens the port. An older one that turned it did not write this
MOST_PEOPLE = 50
SHOWN = 16  # characters of a session's hash, by which the settings page names it
MAIL = re.compile(r"[^\s@<>\"',;:()\[\]\\]{1,64}@[a-z0-9](?:[a-z0-9.-]{0,250}[a-z0-9])?\.[a-z]{2,24}")
NAME = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,60}[a-z0-9]")
TRIES, TRIES_SECONDS = 30, 60  # codes taken to Google, for all strangers together: an address is easily changed. And for each known browser
GOOGLE_SAYS = ("invalid_client", "invalid_grant", "invalid_request", "redirect_uri_mismatch", "unauthorized_client")  # for the log

_lock = threading.RLock()  # one change of the files at a time
_read: dict[str, tuple] = {}  # file name -> what it looked like, and what it said
_asking, _asking_known = access.Share(4), access.Share(4)  # at once
_tried: dict[str, collections.deque[float]] = {}  # known browser ("": strangers) -> when
_ended: set[str] = set()  # sessions that were signed out here, also when that could not be written down
_noted: dict[str, float] = {}  # session -> when its use was last noted, or could not be


class SignInError(Exception):
    """`why`: a word the sign-in page has a sentence for (door.PAGES). `address`: who Google says they are, to be shown to them alone."""

    def __init__(self, why: str, address: str = ""):
        super().__init__(why)
        self.why, self.address = why, address


class Unreadable(OSError):
    pass


# ── what is kept ──


def _load(name: str, to_change: bool = False) -> dict:
    """{} when there is none, or when it cannot be read: then nobody is on the list, and nobody is signed in. `to_change`: what cannot be read is
    not taken for empty, or it would be written over."""
    f: Path = config.DATA_DIR / name
    try:
        st = f.stat()
        seen = (str(f), st.st_ino, st.st_mtime_ns, st.st_size)
        was = _read.get(name)
        if was and was[0] == seen:
            return was[1]
        d = json.loads(f.read_text(encoding="utf-8"))
        if not isinstance(d, dict):
            raise ValueError("no object")
    except FileNotFoundError:
        return {}
    except (OSError, ValueError) as e:
        if to_change and (isinstance(e, OSError) or name != "signed-in.json"):  # one that makes no sense: everybody signs in again
            raise Unreadable(f"{name} cannot be read ({type(e).__name__})") from None
        return {}
    _read[name] = (seen, d)
    return d


def _save(name: str, d: dict) -> None:
    f: Path = config.DATA_DIR / name
    tmp = f.with_suffix(".tmp")
    tmp.unlink(missing_ok=True)  # one that was left would keep who may read it
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as out:
        json.dump(d, out)
        out.flush()
        os.fsync(out.fileno())
    os.replace(tmp, f)
    _read.pop(name, None)


def _settings(to_change: bool = False) -> dict:
    return _load("google-signin.json", to_change)


def _sessions(to_change: bool = False, what: str = "sessions") -> dict[str, dict]:
    found = _load("signed-in.json", to_change).get(what)
    return {k: v for k, v in found.items() if isinstance(v, dict) and isinstance(v.get("address"), str)} if isinstance(found, dict) else {}


def _note(sessions: dict, known: dict | None = None) -> None:
    _save("signed-in.json", {"sessions": sessions, "known": _sessions(True, "known") if known is None else known})


def _people() -> list[dict]:
    found = _settings().get("people")
    fits = lambda p: isinstance(p, dict) and all(isinstance(p.get(k), str) and p[k] for k in ("address", "profile"))  # noqa: E731
    return [p for p in found if fits(p)] if isinstance(found, list) else []


def host() -> str:
    """The name that leads here from outside, as the owner typed it."""
    return str(_settings().get("host") or "").strip().lower()


def opened(d: dict) -> str:
    """Another one each time the door is opened anew or gets another name: what was given out before that is over, also when nobody could note it."""
    return f"{d.get('opened') or ''} {d.get('host') or ''}"


def is_on(d: dict | None = None) -> bool:
    """The port for outside may be open: an admin turned it on, there is an admin PIN, and the project's file does not forbid it. Otherwise nobody
    is signed in there, whatever they were a moment ago. `d`: the settings, when they were read already."""
    return is_switched_on(d) and configured(d) and admins.locked() and admins.CAN and not config.OUTSIDE_NEVER


def is_switched_on(d: dict | None = None) -> bool:
    """The switch, as it was left. One that an older version saved says nothing before `carry_over` looked at it."""
    d = _settings() if d is None else d
    return d.get("on") is True and d.get("by") == BY[True]


def is_over() -> bool:
    """The port has to be closed. A data folder that is away for a moment is none of that: nobody is signed in then, and it may come back."""
    try:
        return "on" in _settings(True) and not is_on()
    except Unreadable:
        return True


def why_off() -> str:
    """Why it went off by itself: "pin" (there was none), "update" (the switch was left on in a server that was closed, or had no PIN), or ""."""
    d = _settings()
    if d.get("on") is True and not admins.locked():
        return "pin"
    return why if d.get("on") is not True and (why := d.get("why")) in ("pin", "update") else ""


def carry_over() -> None:
    """Once, before the port is first opened. Until 26.22 it needed OUTSIDE=1 as well: a switch that was left on when that line was taken away
    does not open it now, and neither does one without a PIN."""
    with _lock:
        d = _settings(True)
        if d.get("on") is True and d.get("by") != BY[True]:
            if config.OUTSIDE_ASKED and admins.locked():
                _save("google-signin.json", {**d, "by": BY[True]})
            else:
                _turn_off(d, "update")


def without_a_pin() -> None:
    """There is no PIN: the switch goes off, and the next PIN does not turn it on again. Only what says "on" is written."""
    with _lock:
        d = _settings(True)
        if d.get("on") is True and not admins.locked():
            _turn_off(d, "pin")


def _turn_off(d: dict, why: str) -> None:
    _save("google-signin.json", {**d, "on": False, "by": BY[False], "why": why})


def was_on() -> bool:
    """The switch was used, whichever way it is now. Home's port refuses who comes from outside from then on: closed is closed for everybody.
    Settings that cannot be read say nothing about it, so it stays closed then too."""
    try:
        return "on" in _settings(True)
    except Unreadable:
        return True


def configured(d: dict | None = None) -> bool:
    d = _settings() if d is None else d
    return all(isinstance(d.get(k), str) and d[k] for k in ("host", "client_id", "client_secret"))


def _person(address: str) -> dict | None:
    """Whoever is on the list by this address, with a profile that is there: never another one in its place. Twice on the list: it is not said as whom,
    so nobody."""
    there = [p for p in _people() if p["address"].lower() == address.lower()] if address.isascii() else []  # lower() makes an ASCII letter of a few others
    return there[0] if len(there) == 1 and profiles.exists(there[0]["profile"]) else None


def still(address: str, mark: str) -> dict | None:
    """The person with this address, when they are on the list as they were: whoever left it and is there again has another mark."""
    person = _person(address)
    return person if person and mark and person.get("mark") == mark else None


def is_on_list(address: str, mark: str) -> bool:
    """The same, whatever their profile is. Unreadable: it cannot be told now."""
    d = _settings(True)
    if "on" not in d:
        raise Unreadable("google-signin.json is away")
    return any(p["address"].lower() == address.lower() and p.get("mark") == mark for p in _people())


def hidden(address: str) -> str:
    """An address as the log has it."""
    name, _, at = address.partition("@")
    return re.sub(r"[^\w.@*-]", "", f"{name[:1]}***@{at}")[:80]


# ── to Google and back ──


def _made_from(secret: str, what: str) -> str:
    return base64.urlsafe_b64encode(hashlib.sha256(f"{what}:{secret}".encode()).digest()).rstrip(b"=").decode()


def _way_back() -> str:
    return f"https://{host()}/auth/callback"


def begin() -> tuple[str, str]:
    """(where the browser goes, the secret for its cookie)."""
    if not is_on():
        raise SignInError("not_ready")
    secret = secrets.token_urlsafe(32)
    asked = {
        "client_id": _settings()["client_id"],
        "redirect_uri": _way_back(),
        "response_type": "code",
        "scope": "openid email",
        "state": _made_from(secret, "state"),
        "nonce": _made_from(secret, "nonce"),
        "code_challenge": base64.urlsafe_b64encode(hashlib.sha256(_made_from(secret, "verifier").encode()).digest()).rstrip(b"=").decode(),
        "code_challenge_method": "S256",
        "prompt": "select_account",
    }
    return f"{CONSENT}?{urllib.parse.urlencode(asked)}", secret


def finish(state: str, code: str, error: str, secret: str, browser: str, known: str = "") -> tuple[str, str]:
    """Google's answer, in the browser that asked: a session's key, and the one by which the browser is known from now on
    (`known`: the one it has). SignInError when it is worth nothing, or the person is not on the list."""
    known, who = _who_came(state, code, error, secret, known)
    try:
        key, known = _come_in(who, browser[:60], known or secrets.token_urlsafe(32))
    except OSError as e:
        print(f"  sign-in: it could not be written down ({e})")
        raise SignInError("trouble") from None
    print(f"  sign-in: {hidden(who['address'])} came in ({browser[:60]})")
    return key, known


def finish_for_a_question(state: str, code: str, error: str, secret: str, known: str = "") -> dict:
    """The same, but this browser stays signed out: only who it is, {"address", "mark", ...}, for server/letin.py."""
    who = _who_came(state, code, error, secret, known)[1]
    try:
        with _lock:
            return _listed(who)
    except OSError as e:
        print(f"  sign-in: it could not be written down ({e})")
        raise SignInError("trouble") from None


def _who_came(state: str, code: str, error: str, secret: str, known: str) -> tuple[str, dict]:
    """(`known`, or "" when it is none of ours; who Google says it is)."""
    if not is_on():
        raise SignInError("not_ready")
    if not secret or not hmac.compare_digest(state.encode(), _made_from(secret, "state").encode()):
        raise SignInError("again")
    if error or not code:
        raise SignInError("stopped")
    known = known if _hash(known) in _sessions(what="known") else ""
    return known, _identity(code[:2048], secret, _hash(known) if known else "")


def _listed(who: dict) -> dict:
    """The person of the list that Google's answer is about. At their first time the account's number is noted, and their mark made."""
    there = person = _person(who["address"])
    if not person or person.get("number") not in (None, "", who["number"]):
        print(f"  sign-in: {hidden(who['address'])} is not on the list")
        raise SignInError("not_listed", who["address"])
    if not person.get("number") or not person.get("mark"):
        person = {**person, "number": who["number"], "mark": secrets.token_hex(8)}
        d = _settings(True)
        _save("google-signin.json", {**d, "people": [person if p is there else p for p in d["people"]]})
    return person


def _come_in(who: dict, browser: str, known: str) -> tuple[str, str]:
    with _lock:  # nobody leaves the list between the look at it and the session
        person = _listed(who)
        key, now = secrets.token_urlsafe(32), int(time.time())
        kept = _alive(_sessions(True), now)
        theirs = sorted((k for k, s in kept.items() if s["address"] == person["address"]), key=lambda k: kept[k]["used"])
        for old in theirs[: max(0, len(theirs) - MOST_SESSIONS + 1)]:
            del kept[old]
        kept[_hash(key)] = {"address": person["address"], "mark": person["mark"], "browser": browser, "made": now, "used": now}
        by_age = sorted(_sessions(True, "known").items(), key=lambda b: _number(b[1].get("used")), reverse=True)
        browsers = {_hash(known): {"address": person["address"], "used": now}, **{k: b for k, b in by_age[: MOST_KNOWN - 1] if k != _hash(known)}}
        _note(kept, browsers)
    return key, known


def _number(v) -> float:
    return v if isinstance(v, int | float) else 0


# ── what the owner sets, at home (Handler._door_post) ──


PIN_FIRST = "set an admin PIN first: Settings > Profiles"


class SetupError(ValueError):
    pass


def set_address(name, but=lambda name: False) -> None:
    """The name that leads here from outside, as typed in a browser there. `but`: whether this page itself was opened by it."""
    name = re.sub(r"^https://", "", str(name or "").strip().lower()).rstrip("/")
    if len(name) > 253 or not NAME.fullmatch(name) or name.endswith(access.LOCAL_NAMES):
        raise SetupError("the address is what you type in a browser outside, like https://music.example.com: no number, no port")
    if name == access.host_name(config.PUBLIC_HOST):
        raise SetupError("your players fetch their music by this name (PUBLIC_HOST), so it has to lead home: use another one for outside")
    if but(name):
        raise SetupError("you opened this page by that name, and it would shut you out: open it by the server's IP address, or use another name for outside")
    with _lock:
        d = _settings(True)
        _save("google-signin.json", {**d, "host": name, "opened": d.get("opened") if d.get("host") == name else secrets.token_hex(8)})


def set_client(client_id, secret) -> None:
    """The client made at Google. An empty secret keeps the one there is, for the same client."""
    client_id, secret = str(client_id or "").strip(), str(secret or "").strip()
    if not re.fullmatch(r"[\w.-]{1,200}\.apps\.googleusercontent\.com", client_id):
        raise SetupError("the client ID ends with .apps.googleusercontent.com")
    with _lock:
        d = _settings(True)
        secret = secret or (d.get("client_secret", "") if d.get("client_id") == client_id else "")
        if not re.fullmatch(r"[\x21-\x7e]{1,200}", secret):
            raise SetupError("paste the client's secret as well")
        _save("google-signin.json", {**d, "client_id": client_id, "client_secret": secret})


def switch(on: bool) -> None:
    with _lock:
        d = _settings(True)
        if not on and "on" not in d:
            if access.own_door:
                raise Unreadable("google-signin.json is away")  # it was on: "off" would not be kept
            return  # it never was: home's port stays as it is (was_on)
        if on and config.OUTSIDE_NEVER:
            raise SetupError("OUTSIDE in the project's file forbids it: take that line away first")
        if on and not admins.locked():
            raise SetupError(PIN_FIRST)
        if on and not (configured() and _people()):
            raise SetupError("first the address, Google, and who may come in")
        anew = {"opened": secrets.token_hex(8)} if on and not (d.get("on") is True and d.get("by") == BY[True]) else {}
        _save("google-signin.json", {**{k: v for k, v in d.items() if k != "why"}, "on": on, "by": BY[on], **anew})


def put_person(address, profile) -> None:
    """Somebody more on the list, or another profile for who is there: theirs from the next thing they do."""
    address = str(address or "").strip().lower()
    if not MAIL.fullmatch(address):
        raise SetupError("type the address of a Google account")
    if not isinstance(profile, str) or not profiles.exists(profile):
        raise SetupError("choose a profile")
    with _lock:
        d, people = _settings(True), _people()
        there = next((p for p in people if p["address"].lower() == address), None)
        people = [p for p in people if p is there or p["address"].lower() != address]  # twice, in a file changed by hand
        if not there and len(people) >= MOST_PEOPLE:
            raise SetupError(f"there is room for {MOST_PEOPLE} people")
        changed = [{**p, "profile": profile} if p is there else p for p in people] if there else [*people, {"address": address, "profile": profile}]
        _save("google-signin.json", {**d, "people": changed})


def remove_person(address) -> None:
    """Off the list, and out of every browser."""
    address = str(address or "").strip().lower()
    with _lock:
        _save("google-signin.json", {**_settings(True), "people": [p for p in _people() if p["address"].lower() != address]})
        _note(*({k: v for k, v in _sessions(True, what).items() if v["address"].lower() != address} for what in ("sessions", "known")))


def remove_browser(shown) -> None:
    """`shown`: as `public` names it."""
    with _lock:
        for k in [k for k in _sessions() if k[:SHOWN] == shown]:
            leave(k)


def remove_browsers() -> None:
    """Everybody out from now on. OSError: only until the next start, as it could not be written down."""
    with _lock:
        _ended.update(_sessions())
        _ended.update(_sessions(True))
        _note({})


def public() -> dict:
    """For the settings page: never the secret or a key."""
    d, now = _settings(), time.time()
    browsers = [(k, s) for k, s in _alive(_sessions(), now).items() if (p := _person(s["address"])) and s.get("mark") and s["mark"] == p.get("mark")]
    return {
        "on": is_switched_on(),
        "host": host(),
        "client_id": str(d.get("client_id") or ""),
        "has_secret": bool(d.get("client_secret")),
        "way_back": _way_back() if host() else "",
        "people": [{"address": p["address"], "profile": p["profile"], "came": bool(p.get("number"))} for p in _people()],
        "browsers": [
            {"id": k[:SHOWN], "address": s["address"], "browser": s.get("browser", ""), "made": s.get("made", 0), "used": s["used"]}
            for k, s in sorted(browsers, key=lambda b: -b[1]["used"])
        ],
    }


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None  # the client's secret goes to one address only


def _identity(code: str, secret: str, known: str) -> dict:
    """Who Google says it is: {"address", "number"}. `known`: the browser's hash, "" for a stranger's."""
    asking = _asking_known if known else _asking
    if not asking.enter():
        raise SignInError("busy")
    try:
        now = time.monotonic()
        with _lock:
            tried = _tried.setdefault(known, collections.deque(maxlen=TRIES))
            if len(tried) == TRIES and now - tried[0] < TRIES_SECONDS:
                raise SignInError("busy")
            tried.append(now)
        said = _exchange(code, secret)
    finally:
        asking.leave()
    try:
        part = said["id_token"].split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))
        right = (
            claims["iss"] in ISSUERS
            and claims["aud"] == _settings().get("client_id")
            and claims.get("azp", claims["aud"]) == claims["aud"]
            and float(claims["exp"]) > time.time() - CLOCK_OFF
            and hmac.compare_digest(str(claims["nonce"]).encode(), _made_from(secret, "nonce").encode())
        )
        address, number, verified = claims.get("email"), claims["sub"], claims.get("email_verified")
    except (KeyError, IndexError, TypeError, ValueError, AttributeError):
        raise SignInError("again") from None
    if not right or not isinstance(number, str) or not number:
        raise SignInError("again")
    if verified is not True or not isinstance(address, str) or "@" not in address:
        raise SignInError("not_verified")
    return {"address": address, "number": number}


def _exchange(code: str, secret: str) -> dict:
    d = _settings()
    form = {
        "grant_type": "authorization_code",
        "code": code,
        "client_id": d["client_id"],
        "client_secret": d["client_secret"],
        "redirect_uri": _way_back(),
        "code_verifier": _made_from(secret, "verifier"),
    }
    if not TOKEN.startswith(("https://", "http://127.0.0.1")):  # Google over https; a pretend one in tests
        raise SignInError("no_google")
    req = urllib.request.Request(TOKEN, data=urllib.parse.urlencode(form).encode(), headers={"User-Agent": "wax-player", "Accept": "application/json"})
    try:
        with urllib.request.build_opener(_NoRedirect).open(req, timeout=15) as r:  # nosec B310 - https only, checked above
            said = json.loads(r.read(MOST_ANSWER))
    except urllib.error.HTTPError as e:
        word = ""
        with e, contextlib.suppress(OSError, ValueError, AttributeError, http.client.HTTPException):
            word = json.loads(e.read(MOST_ANSWER)).get("error")
        word = word if word in GOOGLE_SAYS else ""  # nothing from elsewhere goes into the log as it is
        print(f"  sign-in: Google said no ({e.code}{' ' + word if word else ''})")
        if word in ("invalid_client", "unauthorized_client", "redirect_uri_mismatch"):
            raise SignInError("trouble") from None  # the owner's to put right: the client's secret, or what Google was told about it
        raise SignInError("no_google" if e.code >= 500 or e.code == 429 else "again") from None  # a code that was used, or another client's
    except (OSError, ValueError, http.client.HTTPException) as e:
        print(f"  sign-in: Google could not be reached ({type(e).__name__})")
        raise SignInError("no_google") from None
    return said if isinstance(said, dict) else {}


# ── sessions ──


def _hash(key: str) -> str:
    return hashlib.sha256(key.encode()).hexdigest()


def _alive(sessions: dict, now: float) -> dict:
    """Not one from long before, nor from long after: written by a clock that was wrong."""
    return {k: s for k, s in sessions.items() if k not in _ended and isinstance(s.get("used"), int | float) and abs(now - s["used"]) < DAYS * 86400}


def by_key(key: str) -> dict | None:
    """Who is signed in with this key: {"session", "address", "profile"}, or None."""
    return by_session(_hash(key)) if key else None


def by_session(session: str) -> dict | None:
    s = _alive(_sessions(), time.time()).get(session) if is_on() else None
    person = _person(s["address"]) if s else None
    if not person or not s.get("mark") or s["mark"] != person.get("mark"):  # off the list, or on it again since: they sign in anew
        return None
    return {"session": session, "address": person["address"], "mark": person["mark"], "profile": person["profile"]}


def used(session: str) -> None:
    """Notes that this session is in use, now and then. When it cannot be written down (a full disk), they stay in all the same."""
    now = int(time.time())
    if now - _sessions().get(session, {}).get("used", now) < USED_EVERY or now - _noted.get(session, 0) < USED_EVERY / 12:
        return
    with _lock:
        _noted[session] = now
        try:
            kept = _alive(_sessions(True), now)
            if session in kept:
                _note({**kept, session: {**kept[session], "used": now}})
        except OSError as e:
            print(f"  sign-in: the last use could not be written down ({e})")


def leave(session: str) -> None:
    """Signed out from now on. OSError: only until the next start, as it could not be written down."""
    with _lock:
        _ended.add(session)
        kept = _sessions(True)
        if kept.pop(session, None):
            _note(kept)


def browser_name(agent: str) -> str:
    """'Safari on iPhone', from what the browser says: to be recognised in a list, nothing more."""
    app = next(
        (
            n
            for part, n in (("Edg", "Edge"), ("Firefox/", "Firefox"), ("FxiOS/", "Firefox"), ("Chrome/", "Chrome"), ("CriOS/", "Chrome"), ("Safari/", "Safari"))
            if part in agent
        ),
        "A browser",
    )
    places = (("iPhone", "iPhone"), ("iPad", "iPad"), ("Android", "Android"), ("Mac OS X", "Mac"), ("Windows", "Windows"), ("Linux", "Linux"))
    place = next((n for part, n in places if part in agent), "")
    return f"{app} on {place}" if place else app
