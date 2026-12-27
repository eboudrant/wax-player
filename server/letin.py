"""
wax-player: a device that a person of the list lets in, for the port for outside (server/door.py)
The device opens /auth/device in a browser. There the person signs in as always (server/signin.py), and is asked "Let this device in?". One press, and
the device gets a code, which it changes for a place of its own in the list (server/invitation.py), with a key that it made itself.

- what the device asks with: `ask`, the hash of a proof that it keeps, and the name it calls itself. Both wait in a cookie of the browser. They are
  what anybody may have put in a link, so they only choose what the question says.
- who is asked: whoever is signed in in this browser. Who was not, signs in for this question alone: the browser gets a cookie that is good for the
  question and nothing else, not even for the next one, for ASKING seconds, and stays signed out.
- the press counts once, from the question itself: a word that is only in that page, for this browser, this person, this `ask` and this name.
- the code: one use, GOOD seconds, only for who has the proof. It goes to the one way back there is, WAY_BACK, which no request can change; beside it
  the name of this server (`from`): a device that began with another name sends nothing. Somebody between the two would get in without it.
- all of it is only in memory, as hashes, and ends with the opening of the door it was made in, and when everything is removed at home (`end`).
The shapes are in shared/cases/sign-in.json.
"""

from __future__ import annotations

import base64
import collections
import contextlib
import hashlib
import re
import secrets
import threading
import time
import urllib.parse

from server import invitation, signin

SCHEME = "io.github.eboudrant.wax-player"  # the standard's form of such a name: one that its owner holds, turned round (RFC 8252, 7.1)
WAY_BACK = f"{SCHEME}:/in"
ASKING = 600  # seconds from the question to the press, with the sign-in at Google in between
GOOD = 120  # seconds for a code
KEPT = 900  # seconds that a code is known after it was made: "used" and "old" are said so long
MOST = 100  # of each kind at once; the oldest leaves. Only who is on the list makes any
MOST_EACH = 10  # for one person: nobody pushes out what is somebody else's

_lock = threading.RLock()
_people: collections.OrderedDict[str, dict] = collections.OrderedDict()  # hash of a browser's cookie -> who signed in there for the question
_questions: collections.OrderedDict[str, dict] = collections.OrderedDict()  # the browser -> the question that is open there
_codes: collections.OrderedDict[str, dict] = collections.OrderedDict()  # hash of a code -> what it is for


def _put(kept: collections.OrderedDict, k: str, v: dict, seconds: float) -> None:
    now = time.monotonic()
    for old in [x for x, d in kept.items() if d["until"] <= now]:
        del kept[old]
    kept.pop(k, None)
    theirs = [x for x, d in kept.items() if d["address"] == v["address"]]
    for old in theirs[: max(0, len(theirs) - MOST_EACH + 1)]:
        del kept[old]
    while len(kept) >= MOST:
        kept.popitem(last=False)
    kept[k] = {**v, "until": now + seconds, "opened": signin.opened(signin._settings())}


def _get(kept: collections.OrderedDict, k: str) -> dict | None:
    """What is there and still counts, for this opening of the door."""
    d = kept.get(k)
    return d if d and d["until"] > time.monotonic() and signin.is_on() and d["opened"] == signin.opened(signin._settings()) else None


# ── the question ──


def asked(ask, device) -> str:
    """The cookie for what a device asks with, or "" when it is no question."""
    if not isinstance(ask, str) or not re.fullmatch(r"[0-9a-f]{64}", ask):
        return ""
    return ask + "." + base64.urlsafe_b64encode(invitation.device_name(device).encode()).decode().rstrip("=")


def read(cookie: str) -> tuple[str, str] | None:
    """(ask, the device's name) out of that cookie."""
    ask, _, name = cookie[:400].partition(".")
    with contextlib.suppress(ValueError):
        device = base64.b64decode(name + "=" * (-len(name) % 4), altchars=b"-_", validate=True).decode()
        if cookie and asked(ask, device) == cookie:
            return ask, device
    return None


def signed_in_for_it(person: dict, ask: str, session: dict | None = None) -> str:
    """Somebody signed in only to answer this question: the cookie by which their browser is known, for that alone. `session`: who was signed in there
    already, for `end`."""
    token = secrets.token_urlsafe(32)
    with _lock:
        _put(
            _people,
            signin._hash(token),
            {"address": person["address"], "mark": person["mark"], "ask": ask, "browser": (session or {}).get("session", "")},
            ASKING,
        )
    return token


def who(token: str, session: dict | None, ask: str = "") -> dict | None:
    """Who is asked: {"by": the browser, "browser": its session or "", "address", "mark", "profile"}. `ask`: about this question, "": about whatever
    is open there. Who signed in for the question goes before who was signed in already: they chose another account."""
    by, d = signin._hash(token) if token else "", None
    with _lock:
        if by:
            d = _get(_people, by)
            d = d if d and ask in ("", d["ask"]) else None
    if not d and session and session.get("address"):
        by, d = session["session"], {"address": session["address"], "mark": session["mark"], "browser": session["session"]}
    person = signin.still(d["address"], d["mark"]) if d else None
    return {"by": by, "browser": d["browser"], **{k: person[k] for k in ("address", "mark", "profile")}} if person else None


def question(person: dict, ask: str, device: str) -> str:
    """The word for the page's two buttons. One question at a time in a browser."""
    word = secrets.token_urlsafe(32)
    with _lock:
        _put(
            _questions,
            person["by"],
            {"word": signin._hash(word), "ask": ask, "device": device, **{k: person[k] for k in ("address", "mark", "browser")}},
            ASKING,
        )
    return word


def answer(person: dict, word: str, yes: bool) -> str:
    """The press: the whole way back, or "" when it was not to the question that is open in this browser. That one is over then, either way."""
    with _lock:
        q = _get(_questions, person["by"])
        if not q or not secrets.compare_digest(q["word"], signin._hash(word)) or (q["address"], q["mark"]) != (person["address"], person["mark"]):
            return ""
        del _questions[person["by"]]
        if not yes:
            return _way_back(no="1")
        code = secrets.token_urlsafe(32)
        _put(
            _codes,
            signin._hash(code),
            {**{k: q[k] for k in ("ask", "device", "address", "mark", "browser")}, "good": time.monotonic() + GOOD, "used": False},
            KEPT,
        )
        return _way_back(code=code)


def _way_back(**says: str) -> str:
    return f"{WAY_BACK}?{urllib.parse.urlencode({**says, 'from': signin.host()})}"


def leave(token: str) -> None:
    """The question was answered: the browser that signed in for it is nobody's again."""
    with _lock:
        _people.pop(signin._hash(token), None)


def end(browser: str = "") -> None:
    """Somebody at home removed everything, or this browser (as `signin.public` names it): what is under way ends too,
    also what was pressed there with another account."""
    with _lock:
        for kept in (_people, _questions, _codes):
            for k in [k for k, d in kept.items() if not browser or d["browser"].startswith(browser)]:
                del kept[k]


# ── the device ──


def redeem(code, proof, key) -> dict:
    """The device that comes with a code, its proof and its own new key is in: the answer of `invitation.redeem`, also when it asks the same again."""
    if not all(invitation.is_secret(v) for v in (code, proof, key)) or len({code, proof, key}) < 3:
        raise invitation.Refused("unclear")
    given, k = signin._hash(code), signin._hash(key)
    with _lock:
        if not signin.is_on():
            raise invitation.Refused("trouble")
        if there := invitation.came_with(given, k):  # its answer got lost, maybe with a restart since
            return there
        d = _get(_codes, given)
        if not d:
            raise invitation.Refused("unknown")
        if not secrets.compare_digest(d["ask"], hashlib.sha256(proof.encode()).hexdigest()):
            del _codes[given]  # somebody else has it: it is worth nothing to anybody now
            raise invitation.Refused("unknown")
        if d["used"]:
            raise invitation.Refused("used")
        if time.monotonic() >= d["good"]:
            raise invitation.Refused("old")
        said = invitation.let_in(d["address"], d["mark"], d["device"], key, given)
        d["used"] = True
        return said
