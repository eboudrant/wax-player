"""
wax-player: a jam: friends add songs to what plays at home, from their own browser (Settings > Experimental, off at first)
Whoever is at home starts it, for the device that plays. It has a code to scan, and each guest a name of their choice; their songs take turns
(server/turns.py). One jam at a time.

- `BUILT` is False until all of it is there: then no request and no saved setting can turn it on (`ready`, the one question).
- It is there only while the port for outside may be open (server/signin.py), as guests come in that way.
- It is in memory only and ends with the server. It also ends by `end`, after LASTS, when nothing has played for QUIET, when its queue goes to a
  browser, when its player is gone for LOST, and with whatever `ready` asks for, also when that is back a moment later. Names, code and passes are gone
  at once. The songs that wait stay, and are the house's then.
- The jam says who takes part, and the player follows (`look`, each LOOK seconds): while its queue goes from one device to another, nobody has it, and
  what is asked then arrives a moment later.
- The code: 32 random bytes behind the "#" of an https address, which a browser sends to nobody. Good for GOOD seconds, for as many as come; whoever is
  in stays in. A new one ends the old one, and so does sending a guest away, who would be back with it at once.
- A guest is a number that is never given again, a name, and the hash of a pass. No profile, no device, no account.
- Nothing here is written down or logged with a name, and what somebody is told when it does not work is one of WORDS.
"""

from __future__ import annotations

import collections
import hashlib
import hmac
import math
import secrets
import threading
import time
import unicodedata
from dataclasses import dataclass, field

from server import browser, player, profiles, renderers, signin, turns

BUILT = False  # the way in for guests, and the pages, are still to come
SETTING = "jam"
GOOD = 15 * 60  # seconds for a code
LASTS = 6 * 3600
QUIET = 30 * 60
MOST_GUESTS = 10
MOST_WAITING = 10  # songs of one guest
LONGEST_NAME = 20
MOST_MARKS = 2  # on one letter: more of them would stand over the lines around it
COLORS = ("straw", "sky", "rose", "leaf", "lilac", "coral", "mint", "sand")  # of the guests, as profiles.COLORS; the host has none of them
MOST_WORDS = 5000
MOST_SEARCHES, MOST_OF_ONE, MOST_ADDS = 6, 3, 2  # a second: searches of all guests, of one, and songs that one adds or takes back
MOST_CHANGES = 4  # a second, by all guests: each may tell the device which song is next
NEW_GUESTS = 1 / 3  # a second, after the first MOST_GUESTS: whoever leaves and comes again has new limits of their own
LOOK = 5.0  # seconds between two looks
LOST = 60  # seconds that a queue may take to another device
BLANK = "\u115f\u1160\u2800\u3164\uffa0"  # letters and signs that show nothing

WORDS = {
    "off": ("A jam is not turned on here.", 404),
    "none": ("There is no jam now.", 409),
    "runs": ("A jam is on already.", 409),
    "browser": ("Choose a player at home first: a jam is not for the music in a browser.", 409),
    "busy": ("The device is being tested or timed. Try again when that is over.", 409),
    "moving": ("The music is on its way to another device. Try again.", 409),
    "private": ("Private listening is on: turn it off first.", 409),
    "name": ("A name has 1 to 20 letters.", 400),
    "code": ("This code is over. Ask for a new one.", 403),
    "full": ("This jam has as many guests as it can take.", 409),
    "guest": ("This guest is not in the jam.", 404),
    "asked": ("This cannot be asked of a jam.", 400),
    "out": ("You are not in a jam here.", 401),
    "away": ("You are no longer in this jam.", 401),
    "later": ("That was quick. Wait a moment.", 429),
    "many": (f"{MOST_WAITING} of your songs are waiting. One of them has to play first.", 409),
    "song": ("This song cannot be added now.", 409),
    "item": ("This song does not wait any more.", 409),
    "skip": ("This song cannot be skipped now.", 409),
}


class Refused(Exception):
    def __init__(self, why: str):
        super().__init__(why)
        self.words, self.status = WORDS[why]
        self.why = why


class Rate:
    """So many a second, and as many at once, or `burst`."""

    def __init__(self, most: float, burst: float = 0):
        self.most, self.burst, self.at = most, float(burst or most), time.monotonic()
        self.left, self._lock = self.burst, threading.Lock()

    def one_more(self) -> bool:
        with self._lock:
            now = time.monotonic()
            self.left, self.at = min(self.burst, self.left + (now - self.at) * self.most), now
            if self.left < 1:
                return False
            self.left -= 1
            return True


class Words:
    """A random word for each song and each cover that a guest was shown: with our own numbers somebody could go through the whole library. So many
    of them, the oldest go first; what waits in the queue is `kept`."""

    def __init__(self):
        self._of: collections.OrderedDict[str, tuple[str, int | str]] = collections.OrderedDict()
        self._word: dict[tuple[str, int | str], str] = {}
        self._kept: set[str] = set()
        self._lock = threading.Lock()

    def word(self, kind: str, what: int | str) -> str:
        with self._lock:
            word = self._word.get((kind, what))
            if word is None:
                word = self._word[kind, what] = secrets.token_urlsafe(12)
                self._of[word] = (kind, what)
                while len(self._of) > MOST_WORDS and (old := next((w for w in self._of if w not in self._kept and w != word), None)):
                    del self._word[self._of.pop(old)]
            self._of.move_to_end(word)
            return word

    def keep(self, words: set[str]) -> None:
        with self._lock:
            self._kept = words

    def of(self, kind: str, word) -> int | str | None:
        with self._lock:
            known = self._of.get(word) if isinstance(word, str) else None
            return known[1] if known and known[0] == kind else None


@dataclass
class Guest:
    number: int
    name: str
    mark: str  # the hash of their pass
    color: str = COLORS[0]
    added: int = 0
    searches: Rate = field(default_factory=lambda: Rate(MOST_OF_ONE))
    some: tuple[float, list] | None = None  # songs by chance, and when they were drawn (guests.py)
    once: str = ""  # the hash of the word that their page made up to join
    adds: Rate = field(default_factory=lambda: Rate(MOST_ADDS))


@dataclass
class Jam:
    host: str  # the name that guests see
    by: str  # the profile that started it: told to no guest
    began: float  # time.monotonic, as all times here
    heard: float  # when music was last seen playing
    opened: str  # signin.opened: another one, and it is over
    guests: dict[int, Guest]
    lost: float = 0.0  # since when no player has it, 0: one has
    code: str = ""
    code_ends: float = 0.0
    may_skip: bool = False
    sent_away: set[str] = field(default_factory=set)  # hashes of their passes, to tell them so and nobody else
    words: Words = field(default_factory=lambda: Words())  # what guests are told in place of our own numbers
    view: tuple[float, int, dict, set[int]] | None = None  # when it was made, after how many `changes`, what plays and waits, which songs (guests.py)
    changes: int = 0  # by guests: the view from before one is old, and shown only while there is no other
    skipped: float = -math.inf  # when a guest last skipped
    searches: Rate = field(default_factory=lambda: Rate(MOST_SEARCHES))  # of all of them together
    adds: Rate = field(default_factory=lambda: Rate(MOST_CHANGES))  # of all of them, as `take`
    comes: Rate = field(default_factory=lambda: Rate(NEW_GUESTS, MOST_GUESTS))  # new guests


_lock = threading.RLock()  # the jam itself. The player is never asked with it held: it may be busy with its device for seconds
_changing = threading.Lock()  # one start, end, guest who comes or is sent away, or look after the other. Taken before _lock and the player's own
_jam: Jam | None = None
_numbers = turns.HOUSE  # the last one that a guest was given, in whichever jam: above the house's


# ── whether there can be one ──


def is_on() -> bool:
    return renderers.load_settings().get(SETTING) is True


def why_not() -> str:
    """Why it cannot be turned on, "" when it can."""
    if not BUILT:
        return "This is not ready yet."
    return "" if signin.is_on() else "Needs Wax Everywhere"


def ready() -> bool:
    return BUILT and is_on() and signin.is_on()


def public() -> dict:
    """For Settings. `built`: False, and the page does not name it at all."""
    off = why_not()
    return {"on": is_on() and not off, "off": off, "built": BUILT}


def for_page() -> str:
    """For the page's look at the server, at home: "" there can be none, "can", or "runs"."""
    return "" if not ready() else "runs" if runs() else "can"


def turn_on(on: bool) -> dict:
    if on and (off := why_not()):
        raise ValueError(off)
    if not on:  # first: it ends also when that cannot be saved
        end()
    renderers.save_settings(**{SETTING: on})
    return public()


# ── names ──


def clean_name(said) -> str:
    """A name as it may be shown: plain letters and signs in one line, nothing that turns the text around it or stands over other lines."""
    if not isinstance(said, str) or len(said) > 200:
        raise Refused("name")
    out, marks = [], 0
    for c in unicodedata.normalize("NFC", said):
        kind = unicodedata.category(c)
        if kind[0] == "Z" or c in "\t\n\r":
            c, marks = " ", 0
        elif kind[0] == "C" or c in BLANK:
            continue
        elif kind[0] == "M":
            marks += 1
            if marks > MOST_MARKS or not out or out[-1] == " ":
                continue
        else:
            marks = 0
        out.append(c)
    name = " ".join("".join(out).split())
    if not 1 <= len(name) <= LONGEST_NAME:
        raise Refused("name")
    return name


def letter(name: str) -> str:
    """The one that stands for them beside a song."""
    return next((c for c in name if c.isalnum()), name[:1]).upper()[:1]


# ── starting and ending ──


def _hash(secret: str) -> str:
    return hashlib.sha256(secret.encode()).hexdigest()


def _the_one() -> Jam:
    """(lock held)"""
    if not ready():
        raise Refused("off")
    if _jam is None or _over(_jam, time.monotonic()):
        raise Refused("none")
    return _jam


def _opened() -> str:
    return signin.opened(signin._settings())


def _over(j: Jam, now: float) -> bool:
    return now - j.began >= LASTS or now - j.heard >= QUIET or j.opened != _opened()


def start(pl: player.Player, name: str = "") -> dict:
    """For what `pl` plays. `name`: what guests see, else the name of the request's profile."""
    global _jam
    if not ready():
        raise Refused("off")
    if pl.outside or pl.device is None or browser.is_browser(pl.device):
        raise Refused("browser")
    by = profiles.chosen(profiles.current())
    if pl.incognito:
        raise Refused("private")
    host = clean_name(name) if name else _own_name(by)
    handed = pl.handed
    with _changing:
        _end_if_over()
        if _jam is not None:
            raise Refused("runs")
        _forget_others(None)
        now = time.monotonic()
        j = Jam(host, by, now, now, _opened(), {})
        with pl.lock:
            if pl.testing or pl.calibrating:
                raise Refused("busy")
            if pl.handed != handed:
                raise Refused("moving")
            try:
                pl.begin_turns(j)
            except Exception:
                pl.end_turns()
                raise
        with _lock:  # only now: whoever comes in finds the turns
            _new_code(j)
            _jam = j
    threading.Thread(target=_watch, args=(j,), name="jam", daemon=True).start()
    return state()


def _own_name(profile: str) -> str:
    name = next((p["name"] for p in profiles.public() if p["id"] == profile), "")
    try:
        return clean_name(name[:LONGEST_NAME])
    except Refused:
        return "Home"


def end() -> None:
    """Whoever ends it, and for whatever reason."""
    with _changing:
        _end()


def _end() -> None:
    """(_changing held)"""
    global _jam
    with _lock:
        _jam = None
    _forget_others(None)


def _players(j: Jam) -> list[player.Player]:
    return [pl for pl in player.in_turns() if pl.turns_of is j]


def _forget_others(j: Jam | None) -> None:
    """(_changing held) No turns but those of `j`: a queue that was on its way when its jam ended comes with them."""
    for pl in player.in_turns():
        if j is None or pl.turns_of is not j:
            pl.end_turns()


def _end_if_over() -> None:
    """(_changing held)"""
    with _lock:
        over = _jam is not None and (not ready() or _over(_jam, time.monotonic()))
    if over:
        _end()


def _watch(j: Jam) -> None:
    """Until another jam has its own, or for LOST after the end: a queue may still be on its way."""
    ended = 0.0
    while True:
        try:
            look()
        except Exception as e:  # the device or the disk: the next look may find them again
            print(f"  jam: a look failed ({type(e).__name__})")
        if _jam is not j:
            ended = ended or time.monotonic()
            if _jam is not None or time.monotonic() - ended >= LOST:
                return
        time.sleep(LOOK)


def look() -> None:
    """Is it over? Does its music play, and does its player know who takes part?"""
    with _changing:
        _end_if_over()
        j, now = _jam, time.monotonic()
        _forget_others(j)
        if j is None:
            return
        players = _players(j)
        if any(pl.device is not None and browser.is_browser(pl.device) for pl in players):
            return _end()
        for pl in players:
            pl.takes_turns_with(set(j.guests))
        j.lost = 0.0 if players else j.lost or now
        if j.lost and now - j.lost >= LOST:
            return _end()
        if any(pl.sounds() and not pl.external for pl in players):
            j.heard = now


# ── what the host does ──


def _new_code(j: Jam) -> None:
    j.code, j.code_ends = secrets.token_urlsafe(32), time.monotonic() + GOOD


def new_code() -> dict:
    with _lock:
        _new_code(_the_one())
    return state()


def close() -> dict:
    """Nobody new comes in, until there is another code."""
    with _lock:
        _the_one().code = ""
    return state()


def rename(name) -> dict:
    name = clean_name(name)
    with _lock:
        _the_one().host = name
    return state()


def let_skip(on: bool) -> dict:
    with _lock:
        _the_one().may_skip = on
    return state()


def send_away(number: int) -> dict:
    """Their pass, their songs that wait, and the code that they still have."""
    with _changing:
        with _lock:
            j = _the_one()
            if (g := j.guests.pop(number, None)) is None:
                raise Refused("guest")
            j.sent_away.add(g.mark)
            j.code = ""
        for pl in _players(j):
            pl.leaves(number)
        j.changes += 1
    return state()


def runs() -> bool:
    with _lock:
        return _jam is not None and ready() and not _over(_jam, time.monotonic())


def state() -> dict:
    """For home only: the code is in it."""
    waiting: dict[int, int] = {}
    device, j = None, _jam
    for pl in _players(j) if j else ():
        waiting, device = pl.waiting_for(), pl.device
    with _lock:
        if not runs():
            return {"running": False, "name": _own_name(profiles.chosen(profiles.current()))}
        j, now = _jam, time.monotonic()
        code = j.code if now < j.code_ends else ""
        return {
            "running": True,
            "name": j.host,
            "letter": letter(j.host),
            "by": j.by,  # whose profile: the songs of others at home are theirs
            "address": f"https://{signin.host()}/jam#{code}" if code else "",
            "code_seconds": round(j.code_ends - now) if code else 0,
            "seconds": round(LASTS - (now - j.began)),
            "may_skip": j.may_skip,
            "player": {"udn": device.udn, "name": device.name} if device else None,
            "guests": [
                {"number": g.number, "name": g.name, "letter": letter(g.name), "color": g.color, "added": g.added, "waiting": waiting.get(g.number, 0)}
                for g in j.guests.values()
            ],
        }


# ── who comes in (server/guests.py) ──


def _is_code(j: Jam, code) -> bool:
    good = j.code if time.monotonic() < j.code_ends else ""
    return isinstance(code, str) and len(code) < 100 and code.isascii() and bool(good) and hmac.compare_digest(good.encode(), code.encode())


def _whose(j: Jam, secret) -> Guest | None:
    if not isinstance(secret, str) or not 0 < len(secret) < 100 or not secret.isascii():
        return None
    mark, found = _hash(secret), None
    for g in j.guests.values():  # all of them: how long it takes says nothing
        if hmac.compare_digest(g.mark, mark):
            found = g
    return found


def comes_in(code, secret="") -> Jam:
    """The jam that this code or this pass is for. A stranger hears the same for a wrong code, an old one, and when there is no jam."""
    with _lock:
        j = _jam if runs() else None
        if j is None or not (_whose(j, secret) or _is_code(j, code)):
            raise Refused("code")
        return j


def join(code, name, secret="", once="") -> tuple[str, int]:
    """The pass and the number of somebody who comes in. With a pass that is good (`secret`) it is the same guest, under this name from now on.
    `once`: a word that their page made up. When the answer got lost and it asks again with the same, no second guest comes in: a new pass."""
    global _numbers
    name = clean_name(name)
    once = _hash(once) if isinstance(once, str) and 20 <= len(once) <= 100 and once.isascii() else ""
    comes_in(code, secret)  # a stranger with a wrong one does not wait behind the host, who may wait for a device
    with _changing:
        with _lock:
            j = comes_in(code, secret)
            if g := _whose(j, secret):
                g.name, number = name, g.number
            elif once and (g := next((g for g in j.guests.values() if g.once and hmac.compare_digest(g.once, once)), None)):
                secret = secrets.token_urlsafe(32)
                g.name, g.mark, number = name, _hash(secret), g.number
            else:
                if len(j.guests) >= MOST_GUESTS:
                    raise Refused("full")
                if not j.comes.one_more():
                    raise Refused("later")
                _numbers += 1
                number, secret = _numbers, secrets.token_urlsafe(32)
                taken = {g.color for g in j.guests.values()}
                color = next((c for c in COLORS if c not in taken), COLORS[number % len(COLORS)])
                j.guests[number] = Guest(number, name, _hash(secret), color, once=once)
        for pl in _players(j):
            pl.joins(number)
    return secret, number


def guest(secret) -> Guest | None:
    """Who has this pass, None: nobody of this jam."""
    with _lock:
        return _whose(_jam, secret) if runs() else None


def why_out(secret: str) -> str:
    """For somebody whose pass is worth nothing: "away" for whoever was sent away from the jam that runs. Anybody else hears "out", whatever there is."""
    with _lock:
        return "away" if secret and runs() and _hash(secret) in _jam.sent_away else "out"


def of(g: Guest) -> tuple[Jam, player.Player | None]:
    """Their jam and its player, None while its queue is on the way to another device."""
    with _lock:
        if not runs() or _jam.guests.get(g.number) is not g:
            raise Refused("out")
        j = _jam
    return j, next(iter(_players(j)), None)


def people(j: Jam) -> list[Guest]:
    with _lock:
        return list(j.guests.values())


def one_skips(j: Jam, each: float) -> tuple[float, float] | None:
    """A guest skips, if the host allows it and the last one was a while ago: when that was and now, for `none_skipped`, else None."""
    with _lock:
        now = time.monotonic()
        if not j.may_skip or now - j.skipped < each:
            return None
        before, j.skipped = j.skipped, now
        return before, now


def none_skipped(j: Jam, times: tuple[float, float]) -> None:
    """Nothing came of it: the next one need not wait for it."""
    with _lock:
        if j.skipped == times[1]:
            j.skipped = times[0]


def goes(g: Guest) -> None:
    """A guest who has enough. Their waiting songs go too; the code stays."""
    with _changing:
        with _lock:
            j = _jam
            if j is None or j.guests.pop(g.number, None) is None:
                return
        for pl in _players(j):
            pl.leaves(g.number)
        j.changes += 1
