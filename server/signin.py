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

data/google-signin.json (0600): {"on", "host", "client_id", "client_secret", "people": [{"address", "profile", "number", "mark"}]}
data/signed-in.json (0600): {"sessions": {hash: {"address", "mark", "browser", "made", "used"}}}. Neither is in a backup, neither goes to a page.
"""

from __future__ import annotations

import base64
import collections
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

from server import access, config, profiles

# Google's addresses; tests put a pretend Google in their place
CONSENT = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN = "https://oauth2.googleapis.com/token"  # noqa: S105 - an address
ISSUERS = ("https://accounts.google.com", "accounts.google.com")

DAYS = 90  # without use
START_SECONDS = 600  # to sign in at Google
CLOCK_OFF = 300  # seconds that this machine's clock may be wrong
USED_EVERY = 3600  # seconds between two notes of the last use
MOST_SESSIONS = 100  # for each address, the one used longest ago leaves first
MOST_ANSWER = 64 * 1024
MOST_PEOPLE = 50
SHOWN = 16  # characters of a session's hash, by which the settings page names it
MAIL = re.compile(r"[^\s@<>\"',;:()\[\]\\]{1,64}@[a-z0-9](?:[a-z0-9.-]{0,250}[a-z0-9])?\.[a-z]{2,24}")
NAME = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,60}[a-z0-9]")
TRIES, TRIES_SECONDS = 30, 60  # codes taken to Google, for everybody together: an address is easily changed

_lock = threading.RLock()  # one change of the files at a time
_read: dict[str, tuple] = {}  # file name -> what it looked like, and what it said
_asking = access.Share(4)  # at once
_tried: collections.deque[float] = collections.deque(maxlen=TRIES)


class SignInError(Exception):
    """`why`: a word the sign-in page has a sentence for (door.WHY)."""

    def __init__(self, why: str):
        super().__init__(why)
        self.why = why


# ── what is kept ──


def _load(name: str) -> dict:
    """{} when there is none, or when it cannot be read: then nobody is on the list, and nobody is signed in."""
    f: Path = config.DATA_DIR / name
    try:
        st = f.stat()
        seen = (str(f), st.st_ino, st.st_mtime_ns, st.st_size)
        was = _read.get(name)
        if was and was[0] == seen:
            return was[1]
        d = json.loads(f.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    d = d if isinstance(d, dict) else {}
    _read[name] = (seen, d)
    return d


def _save(name: str, d: dict) -> None:
    f: Path = config.DATA_DIR / name
    tmp = f.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as out:
        json.dump(d, out)
    os.replace(tmp, f)
    _read.pop(name, None)


def _settings() -> dict:
    return _load("google-signin.json")


def _sessions() -> dict[str, dict]:
    found = _load("signed-in.json").get("sessions")
    return {k: v for k, v in found.items() if isinstance(v, dict)} if isinstance(found, dict) else {}


def _people() -> list[dict]:
    found = _settings().get("people")
    return [p for p in found if isinstance(p, dict) and p.get("address") and p.get("profile")] if isinstance(found, list) else []


def host() -> str:
    """The name that leads here from outside, as the owner typed it."""
    return str(_settings().get("host") or "")


def is_on() -> bool:
    """The owner opened the port for outside. Off, nobody is signed in there, whatever they were a moment ago."""
    return _settings().get("on") is True and configured()


def configured() -> bool:
    d = _settings()
    return all(isinstance(d.get(k), str) and d[k] for k in ("host", "client_id", "client_secret"))


def _person(address: str) -> dict | None:
    """Whoever is on the list by this address, with a profile that is there: never another one in its place."""
    wanted = address.lower()
    return next((p for p in _people() if str(p["address"]).lower() == wanted and profiles.exists(p["profile"])), None)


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
        "scope": "openid email profile",
        "state": _made_from(secret, "state"),
        "nonce": _made_from(secret, "nonce"),
        "code_challenge": base64.urlsafe_b64encode(hashlib.sha256(_made_from(secret, "verifier").encode()).digest()).rstrip(b"=").decode(),
        "code_challenge_method": "S256",
        "prompt": "select_account",
    }
    return f"{CONSENT}?{urllib.parse.urlencode(asked)}", secret


def finish(state: str, code: str, error: str, secret: str, browser: str) -> str:
    """Google's answer, in the browser that asked: a session's key. SignInError when it is worth nothing, or the person is not on the list."""
    if not is_on():
        raise SignInError("not_ready")
    if not secret or not hmac.compare_digest(state.encode(), _made_from(secret, "state").encode()):
        raise SignInError("again")
    if error or not code:
        raise SignInError("stopped")
    who = _identity(code[:2048], secret)
    with _lock:  # nobody leaves the list between the look at it and the session
        person = _person(who["address"])
        if not person or person.get("number") not in (None, "", who["number"]):
            print(f"  sign-in: {hidden(who['address'])} is not on the list")
            raise SignInError("not_listed")
        if not person.get("number") or not person.get("mark"):
            person = {**person, "number": who["number"], "mark": secrets.token_hex(8)}
            d = _settings()
            _save("google-signin.json", {**d, "people": [person if p.get("address") == person["address"] else p for p in d["people"]]})
        key, now = secrets.token_urlsafe(32), int(time.time())
        kept = _alive(_sessions(), now)
        theirs = sorted((k for k, s in kept.items() if s["address"] == person["address"]), key=lambda k: kept[k]["used"])
        for old in theirs[: max(0, len(theirs) - MOST_SESSIONS + 1)]:
            del kept[old]
        kept[_hash(key)] = {"address": person["address"], "mark": person["mark"], "browser": browser[:60], "made": now, "used": now}
        _save("signed-in.json", {"sessions": kept})
    print(f"  sign-in: {hidden(who['address'])} came in ({browser[:60]})")
    return key


# ── what the owner sets, at home (Handler._door_post) ──


class SetupError(ValueError):
    pass


def set_address(name) -> None:
    """The name that leads here from outside, as typed in a browser there."""
    name = re.sub(r"^https://", "", str(name or "").strip().lower()).rstrip("/")
    if len(name) > 253 or not NAME.fullmatch(name) or name.endswith(access.LOCAL_NAMES):
        raise SetupError("the address is what you type in a browser outside, like https://music.example.com: no number, no port")
    with _lock:
        _save("google-signin.json", {**_settings(), "host": name})


def set_client(client_id, secret) -> None:
    """The client made at Google. An empty secret keeps the one there is, for the same client."""
    client_id, secret = str(client_id or "").strip(), str(secret or "").strip()
    if not re.fullmatch(r"[\w.-]{1,200}\.apps\.googleusercontent\.com", client_id):
        raise SetupError("the client ID ends with .apps.googleusercontent.com")
    with _lock:
        d = _settings()
        secret = secret or (d.get("client_secret", "") if d.get("client_id") == client_id else "")
        if not re.fullmatch(r"[\x21-\x7e]{1,200}", secret):
            raise SetupError("paste the client's secret as well")
        _save("google-signin.json", {**d, "client_id": client_id, "client_secret": secret})


def switch(on: bool) -> None:
    with _lock:
        if on and not (configured() and _people()):
            raise SetupError("first the address, Google, and who may come in")
        _save("google-signin.json", {**_settings(), "on": on})


def put_person(address, profile) -> None:
    """Somebody more on the list, or another profile for who is there: theirs from the next thing they do."""
    address = str(address or "").strip().lower()
    if not MAIL.fullmatch(address):
        raise SetupError("type the address of a Google account")
    if not isinstance(profile, str) or not profiles.exists(profile):
        raise SetupError("choose a profile")
    with _lock:
        d, people = _settings(), _people()
        there = next((p for p in people if str(p["address"]).lower() == address), None)
        if not there and len(people) >= MOST_PEOPLE:
            raise SetupError(f"there is room for {MOST_PEOPLE} people")
        changed = [{**p, "profile": profile} if p is there else p for p in people] if there else [*people, {"address": address, "profile": profile}]
        _save("google-signin.json", {**d, "people": changed})


def remove_person(address) -> None:
    """Off the list, and out of every browser."""
    address = str(address or "").strip().lower()
    with _lock:
        _save("google-signin.json", {**_settings(), "people": [p for p in _people() if str(p["address"]).lower() != address]})
        _save("signed-in.json", {"sessions": {k: s for k, s in _sessions().items() if str(s.get("address")).lower() != address}})


def remove_browser(shown) -> None:
    """`shown`: as `public` names it."""
    with _lock:
        for k in [k for k in _sessions() if k[:SHOWN] == shown]:
            leave(k)


def public() -> dict:
    """For the settings page: never the secret or a key."""
    d, now = _settings(), time.time()
    browsers = [(k, s) for k, s in _alive(_sessions(), now).items() if (p := _person(str(s["address"]))) and s.get("mark") and s["mark"] == p.get("mark")]
    return {
        "on": is_on(),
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


def _identity(code: str, secret: str) -> dict:
    """Who Google says it is: {"address", "number"}."""
    now = time.monotonic()
    with _lock:
        if len(_tried) == TRIES and now - _tried[0] < TRIES_SECONDS:
            raise SignInError("busy")
        _tried.append(now)
    if not _asking.enter():
        raise SignInError("busy")
    try:
        said = _exchange(code, secret)
    finally:
        _asking.leave()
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
        with e:
            print(f"  sign-in: Google said no ({e.code})")
        raise SignInError("no_google" if e.code >= 500 else "again") from None  # a code that was used, or another client's
    except (OSError, ValueError, http.client.HTTPException) as e:
        print(f"  sign-in: Google could not be reached ({type(e).__name__})")
        raise SignInError("no_google") from None
    return said if isinstance(said, dict) else {}


# ── sessions ──


def _hash(key: str) -> str:
    return hashlib.sha256(key.encode()).hexdigest()


def _alive(sessions: dict, now: float) -> dict:
    return {k: s for k, s in sessions.items() if isinstance(s.get("used"), int | float) and s["used"] > now - DAYS * 86400 and s.get("address")}


def by_key(key: str) -> dict | None:
    """Who is signed in with this key: {"session", "address", "profile"}, or None."""
    return by_session(_hash(key)) if key else None


def by_session(session: str) -> dict | None:
    s = _alive(_sessions(), time.time()).get(session) if is_on() else None
    person = _person(str(s["address"])) if s else None
    if not person or not s.get("mark") or s["mark"] != person.get("mark"):  # off the list, or on it again since: they sign in anew
        return None
    return {"session": session, "address": person["address"], "profile": person["profile"]}


def used(session: str) -> None:
    """Notes that this session is in use, now and then."""
    now = int(time.time())
    if now - _sessions().get(session, {}).get("used", now) < USED_EVERY:
        return
    with _lock:
        kept = _alive(_sessions(), now)
        if session in kept:
            _save("signed-in.json", {"sessions": {**kept, session: {**kept[session], "used": now}}})


def leave(session: str) -> None:
    with _lock:
        kept = _sessions()
        if kept.pop(session, None):
            _save("signed-in.json", {"sessions": kept})


def browser_name(agent: str) -> str:
    """'Safari on iPhone', from what the browser says: to be recognised in a list, nothing more."""
    app = next((n for part, n in (("Edg/", "Edge"), ("Firefox/", "Firefox"), ("Chrome/", "Chrome"), ("Safari/", "Safari")) if part in agent), "A browser")
    places = (("iPhone", "iPhone"), ("iPad", "iPad"), ("Android", "Android"), ("Mac OS X", "Mac"), ("Windows", "Windows"), ("Linux", "Linux"))
    place = next((n for part, n in places if part in agent), "")
    return f"{app} on {place}" if place else app
