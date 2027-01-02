"""
wax-player: a second port, for outside only (OUTSIDE_PORT)
Off, until an admin turns it on (Settings > Wax Everywhere), and only with an admin PIN. Whoever signs in (server/signin.py) finds the music, their
own likes, history and statistics, and plays in their own browser. No settings, no way into files or folders, no device of the house: that is
home's. A track is named by its path inside the library, as everywhere.

Port 8780 is home's, without a sign-in, and is never forwarded. This one asks everybody who they are, from home too: which door somebody came
through is known for sure.

One check comes before everything else (`parse_request`): before a route is looked for, and whatever the method. What it does not name it
refuses, so a function that is added to wax-player later is closed here until somebody writes it down:
- OPEN: what answers without a sign-in, also the question of a device that asks to be let in (server/letin.py);
- INSIDE: what answers whoever is signed in;
- GUEST: what answers a guest of a jam (server/guests.py), while there can be one, and GUESTS_PAGE what is there before they are in. Under /jam only
  their pass is looked at, and nowhere else is it: it opens nothing of INSIDE, and a sign-in or a device's key is nothing there.
While this port is wanted, port 8780 refuses what shows that it comes from outside (server/access.py own_door, Handler._safely).
"""

from __future__ import annotations

import base64
import collections
import contextlib
import gzip
import hashlib
import html
import http.client
import json
import re
import socket
import sys
import threading
import time
import urllib.parse

from server import (
    access,
    admins,
    browser,
    capabilities,
    config,
    guests,
    hello,
    invitation,
    jam,
    letin,
    outsidecheck,
    outward,
    pagefiles,
    player,
    playlists,
    profiles,
    renderers,
    serverlog,
    signin,
)
from server.handler import MAX_BODY_BYTES, MAX_QUEUE_BYTES, BadBody, Handler, Server

OPEN: tuple[tuple[str, re.Pattern], ...] = (  # (method, the whole path)
    ("GET", re.compile(r"/auth|/auth/(?:google|callback|device)|/api/hello")),
    ("POST", re.compile(r"/auth/(?:join|device)")),
)
# What there is for who signed in. A place of the page that asks for something else here shows it not (static/js/api.js OUTSIDE)
INSIDE: tuple[tuple[str, re.Pattern], ...] = (
    ("GET", re.compile(r"/|/index\.html|/auth/me|/art/[\w.-]+")),
    (
        "GET",
        re.compile(r"/static/(?!(?i:lab)(?:/|$))[\w-][\w.-]*(?:/[\w-][\w.-]*)*"),
    ),  # the page's files by their plain names; the component lab is for home only
    ("GET", re.compile(r"/api/(?:hello|status|setup|profiles|albums|tracks|catalog|search|tags|labels|liked/tracks|history|stats(?:/library|/listening)?)")),
    ("GET", re.compile(r"/api/albums/\d{1,12}|/api/tracks/\d{1,12}/(?:waveform|meters)")),
    ("GET", re.compile(r"/api/(?:playing|renderers|events|player|player/queue)")),
    ("GET", re.compile(r"/(?:media|api/files)/\d{1,12}(?:\.\w+)?")),
    ("POST", re.compile(r"/auth/out|/api/(?:like|outbox|browser/(?:sync|select|bye))|/api/albums/\d{1,12}/tags|/api/history/\d{1,12}/play")),
    ("POST", re.compile(r"/api/player/(?:play|pause|resume|stop|next|previous|seek|jump|volume|repeat|shuffle|sleep)")),
    ("POST", re.compile(r"/api/player/queue/(?:add|remove|move|jump|clear)")),
    ("GET", re.compile(rf"/api/playlists(?:/{playlists.ID_RE.pattern})?")),  # of their own profile, as every way to one (playlists._mine)
    ("POST", re.compile(rf"/api/playlists(?:/{playlists.ID_RE.pattern}/(?:add|remove|put_back|move|rename|delete|restore|purge))?")),
    (
        "GET",
        re.compile(r"/api/podcasts(?:/(?:liked|(?:episodes/)?\d{1,15}))?"),
    ),  # those this person follows. `look`, `add` and `check` make the server fetch: home only
    ("POST", re.compile(r"/api/podcasts/(?:\d{1,15}/(?:remove|restore)|episodes/\d{1,15}|bookmark)")),
)

GUESTS_PAGE: tuple[tuple[str, re.Pattern], ...] = (  # the same whether a jam runs or not
    ("GET", re.compile(r"/jam|/jam/(?:page\.js|page\.css|font/(?:michroma|barlow-(?:400|600|700))\.woff2)")),
    ("POST", re.compile(r"/jam/(?:look|join)")),
)
GUEST: tuple[tuple[str, re.Pattern], ...] = (
    ("GET", re.compile(r"/jam/(?:now|search|cover/[\w-]{16})")),
    ("POST", re.compile(r"/jam/(?:add|take|skip|leave)")),
)
FONTS = {
    "michroma": "michroma-v21-400-latin",
    "barlow-400": "barlow-v13-400-latin",
    "barlow-600": "barlow-v13-600-latin",
    "barlow-700": "barlow-v13-700-latin",
}
# what a visitor may say here in a header of ours. Not who listens, that they are an admin, or that they are another server of the house
THEIRS = ("x-wax-client", "x-wax-zone")
KEY = "X-Wax-Key"  # of a device that came in with an invitation (server/invitation.py). Never answered with another address to go to

# __Host-: the browser takes such a cookie only over https, from this very name, and no other name of the same domain can set it
START, SESSION, KNOWN, REFUSED = "__Host-wax_start", "__Host-wax_session", "__Host-wax_known", "__Host-wax_refused"
ASKED, ASKER = "__Host-wax_asked", "__Host-wax_asker"  # a device that asks to be let in, and who signed in to answer that (server/letin.py)
PASS = "__Host-wax_jam"  # of a guest
FOR_DEVICE = "device."  # before the question and the secret in START: this sign-in is for that one alone
KNOWN_DAYS = 400  # as long as a browser keeps a cookie
# A browser that was here goes to this name by https only, also when somebody types it without: from the first visit on, nobody on the way can answer in
# our place. It holds for every port of the name and outlasts the switch, so for half a year only, and for no other name of the domain.
ONLY_HTTPS = f"max-age={180 * 86400}"
# What the sign-in page says: the title, the words (<who> is the refused address), a note over the button, the button ("": none)
ASK = ("Sign in to listen", "Only people on the list of this server get in. Google tells it only your e-mail address.")
GOOGLE = "Sign in with Google"
ASK_IN_A_JAM = "Only people on the list of this server get in, and guests of a jam while it runs. Google tells it only your e-mail address."
PAGES = {
    "": (*ASK, "", GOOGLE),
    "out": (*ASK, "You are signed out here. Sign in again to go on.", GOOGLE),
    "again": (*ASK, "The sign-in was not finished. Begin again.", GOOGLE),
    "stopped": (*ASK, "The sign-in was not finished. Begin again.", GOOGLE),
    "not_listed": (
        "This account is not on the list",
        "You are signed in at Google as <who>. Ask the person whose music this is to add this e-mail address.",
        "",
        "Use another account",
    ),
    "not_verified": ("Google has not confirmed this address", "Confirm it in your Google account, then sign in again.", "", "Use another account"),
    "no_google": (
        "Google does not answer",
        "The sign-in needs Google. Try again in a few minutes. Who is signed in already can go on listening.",
        "",
        "Try again",
    ),
    "busy": ("Too many tries", "Wait a few minutes, then try again.", "", ""),
    "not_ready": ("Closed at the moment", "Nobody can sign in here now. Ask the person whose music this is.", "", ""),
    "trouble": ("The sign-in does not work now", "Something has to be put right at home. Tell the person whose music this is.", "", "Try again"),
}
# The question of a device that asks to be let in
QUESTION = (
    "Let this device in?",
    "It calls itself <device>, and hears music as <who>, with the account <address>. Only if you have just begun this on the device yourself.",
)
ASKS = "A device asks to be let in. Sign in first, then you are asked."
OVER = ("This is over", "It took too long, or was answered already. Begin again on the device.", "", "")
FULL = ("There is no room for one more", f"You have let in {invitation.MOST_SIGNED} devices. One of them has to be removed first, at home.", "", "")
PAGE_MAY = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"  # the sign-in page
QUESTION_MAY = PAGE_MAY.replace("form-action 'none'", f"form-action 'self' {letin.SCHEME}:")  # the press leads on to the device
# Our pages, whole. Cloudflare writes "[email protected]" where an address stands, and adds a script that puts it back, which PAGE_MAY keeps out.
# no-transform forbids that and any other change; <!--email_off--> round an address is Cloudflare's own word for it
AS_IT_IS = "no-store, no-transform"
NOBODY = {"pin": True, "device": False, "may": False}  # there is nothing for an admin here
GUESTS_COLORS = ("surface", "surface-top", "danger", "on-primary", "on-person", *(f"person-{c}" for c in jam.COLORS))
JAM_FILES = {"/jam": ("page.html", "text/html"), "/jam/page.js": ("page.js", "text/javascript"), "/jam/page.css": ("page.css", "text/css")}
# its own script by the whole address: no other file of ours runs there, as whoever is signed in on that phone has the same origin
JAM_MAY = (
    "default-src 'none'; script-src {script}; style-src {style}; img-src 'self'; font-src 'self'; connect-src 'self';"
    " base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
)
LOOK_AGAIN = 2.0  # seconds: somebody who is removed hears music no longer than this and what their browser has already

REST = 1.0  # seconds for what a stranger sends along with a request that is refused
COMING = 20.0  # seconds for a request to arrive whole and be known as somebody's: it is a stranger's until then
MOST_COMING = 40  # of those at once
NOT_KEPT = "signed out, but this server could not write it down"
MOST_OPEN = 200  # connections at once, all of them. Home has its own, and what the system has left
MOST_EACH = 120  # answers at once for one person: a page asks for each cover by itself
MOST_HEADERS = 32 * 1024  # bytes of one request, before its body, its first line too
MOST_LINES = 60  # in the log, a minute, about people who are not signed in
MOST_FILES = 8  # of those that are music
MOST_HEAVY = 12  # of those that read a lot of the library, being made or waiting for their turn
HEAVY = re.compile(
    r"/api/(?:albums(?:/\d+)?|tracks|catalog|search|tags|labels|liked/tracks|history|stats(?:/\w+)?|player/queue|playlists(?:/[\w-]+)?|podcasts(?:/.+)?)"
)  # what is read; a change of a playlist: _playlists_post
HEAVY_WAIT = 20.0  # seconds for such a turn
GUESTS = "guests of the jam"  # one person, all of them, in every count here. No address has a space
BUSY = "too much at once: wait a moment"
DRAWN = re.compile(r"/api/tracks/\d+/(?:waveform|meters)")
MOST_DRAWN = 8  # of those, for one person: they are made one at a time for all of outside
MOST_GUESTS = 20  # answers at once for all guests together, so the house always has room
MOST_GUESTS_HEAVY = 2  # of those that search
MOST_FROM_GUEST = 1024  # bytes
MOST_LISTENING = 6  # of those that say what plays (/api/events)

_server: DoorServer | None = None
_following = threading.Lock()
LOOK = 2  # seconds between two looks whether it may still be open
LONGEST = 60  # seconds at most between two tries to open one that stopped by itself
_looker: object | None = None  # who looks after the port that was opened last, also while it waits for its next try. None: nobody, it is closed


class _Headers:
    """What is read before anybody is known has an end: Python alone would keep some megabytes for each."""

    def __init__(self, rfile, first: bytes = b""):  # first: the request's own line, read already
        self.rfile, self.left = rfile, max(0, MOST_HEADERS - len(first))

    def readline(self, most: int = -1) -> bytes:
        line = self.rfile.readline(min(most, self.left + 1) if most >= 0 else self.left + 1)
        self.left -= len(line)
        if self.left < 0:
            raise http.client.LineTooLong("the headers")
        return line


class _Lines:
    """Lines in the log of one kind: so many a minute, then how many more there were."""

    def __init__(self, more: str):
        self.more = more
        self.minute, self.n, self._lock = 0, 0, threading.Lock()

    def one_more(self) -> bool:
        with self._lock:
            now = int(time.monotonic() // 60)
            if now != self.minute:
                if self.n > MOST_LINES:
                    print(f"  outside: {self.n - MOST_LINES} more {self.more}")
                self.minute, self.n = now, 0
            self.n += 1
            return self.n <= MOST_LINES


_strangers = _Lines("requests of people who are not signed in")
_guests = _Lines("requests of guests")
_errors = _Lines("errors")
_joining = access.Share(4)  # devices that come with an invitation, at once


def _plain(text: str) -> str:
    return re.sub(r"[^\x21-\x7e]", "", text)


def _colors(also: tuple[str, ...] = ()) -> str:
    """The colours of the sign-in page, and nothing else of the design (its names and comments would say whose page this is): Black hifi, and Silver
    hifi where the system is set to light."""
    design = config.STATIC_DIR / "wax-design"

    def of(theme: str) -> str:
        said = dict(re.findall(r"(--wx-[\w-]+):\s*([^;]+);", (design / "tokens.css").read_text(encoding="utf-8")))
        said |= re.findall(r"(--wx-[\w-]+):\s*([^;]+);", (design / "themes" / f"{theme}.css").read_text(encoding="utf-8").partition("}")[0])
        out = []
        for role in ("bg", "surface-high", "on-surface", "on-surface-v", "outline", "primary", *also):
            value = said[f"--wx-{role}"]
            while value.startswith("var("):
                value = said[value[4:-1]]
            out.append(f"--{role}: {value};")
        return " ".join(out)

    return f"html {{ color-scheme: dark; {of('black-hifi')} }}\n@media (prefers-color-scheme: light) {{ html {{ color-scheme: light; {of('silver-hifi')} }} }}"


def _named(asked: tuple, method: str, path: str) -> bool:
    return any(method == m and pattern.fullmatch(path) for m, pattern in asked)


class Each:
    """How many at once, for each person."""

    def __init__(self, most: int):
        self.most, self._now, self._lock = most, collections.Counter(), threading.Lock()

    def enter(self, who: str, most: int = 0) -> bool:
        with self._lock:
            if self._now[who] >= (most or self.most):
                return False
            self._now[who] += 1
            return True

    def leave(self, who: str) -> None:
        with self._lock:
            self._now[who] -= 1
            if self._now[who] <= 0:
                del self._now[who]


_answers, _files, _listening, _heavy, _drawing = (Each(n) for n in (MOST_EACH, MOST_FILES, MOST_LISTENING, MOST_HEAVY, MOST_DRAWN))
_reading = threading.Semaphore(1)  # one heavy answer at a time for all of outside: they and home read the library through one door


def room() -> int:
    """How many connections: never so many that the system has none left for home."""
    try:
        import resource  # not on Windows

        there = resource.getrlimit(resource.RLIMIT_NOFILE)[0]
    except (ImportError, OSError, ValueError):
        return MOST_OPEN
    return MOST_OPEN if there == resource.RLIM_INFINITY else max(8, min(MOST_OPEN, there // 4))  # a connection may hold a file as well


class DoorServer(Server):
    """Strangers can reach it: so many connections at once and no more, and one that does not say soon who it is, is cut."""

    def __init__(self, *args, **kw):
        self._lock = threading.Lock()
        self._guests: set = set()  # connections of a jam's guests: they end as a stranger's, but take no stranger's place
        self._open: dict = {}  # connection -> until when a stranger's may stay; None: somebody's
        self.most = room()
        self.each = min(MOST_EACH, self.most // 2)  # nobody fills it for all the others
        self.serves = True  # until its thread ends, for whatever reason
        super().__init__(*args, **kw)

    def serve_forever(self, poll_interval=0.5):
        try:
            super().serve_forever(poll_interval)
        finally:
            self.serves = False

    def process_request(self, request, client_address):
        with self._lock:
            strangers = sum(until is not None and r not in self._guests for r, until in self._open.items())
            full = len(self._open) >= self.most or strangers >= min(MOST_COMING, self.most // 2)
            if not full:
                self._open[request] = time.monotonic() + COMING
        if full:
            return self.shutdown_request(request)
        return super().process_request(request, client_address)

    def known(self, request) -> None:
        with self._lock:
            if request in self._open:
                self._open[request] = None

    def guest(self, request) -> None:
        with self._lock:
            if request in self._open:
                self._guests.add(request)

    def shutdown_request(self, request):
        with self._lock:
            self._open.pop(request, None)
            self._guests.discard(request)
        super().shutdown_request(request)

    def handle_error(self, request, client_address):
        """What nobody foresaw: its kind and where it happened. Not who asked, nor the error's own words, which may repeat what was sent."""
        error = sys.exception()
        if not isinstance(error, OSError) and _errors.one_more():  # somebody who left is no line in the log
            print(f"  outside: an error, {serverlog.what(error)}")

    def service_actions(self):
        """Twice a second (serve_forever)."""
        now = time.monotonic()
        with self._lock:
            late = [r for r, until in self._open.items() if until is not None and until < now]
            for r in late:
                with contextlib.suppress(OSError):
                    r.shutdown(socket.SHUT_RDWR)  # what waits for it wakes up, and ends it


def _still(who: dict) -> dict | None:
    if "device" not in who:
        return signin.by_session(who["session"])
    try:
        return invitation.by_session(who["session"])
    except invitation.Refused:
        return None


class _WhileSignedIn:
    """What is written goes out for as long as they are signed in: a long answer ends, as a lost line does, once they are not."""

    def __init__(self, out, who: dict):
        self._out, self._who, self._next = out, who, time.monotonic() + LOOK_AGAIN

    def write(self, data):
        if time.monotonic() >= self._next:
            if _still(self._who) != self._who:
                raise ConnectionResetError("signed out, or another profile")
            self._next = time.monotonic() + LOOK_AGAIN
        return self._out.write(data)

    def __getattr__(self, name):
        return getattr(self._out, name)


class DoorHandler(Handler):
    at_door = True
    _who: dict | None = None
    _guest: jam.Guest | None = None  # of a jam, looked at under /jam only. Never _who: much here takes that for somebody signed in
    _device = False  # it said who it is with a key of its own, not with a cookie
    _under_jam = False  # this request is a guest's, or of somebody who wants to be one
    _pass = ""
    _renew = ""  # the session's key, when its cookie gets new days with this answer
    _reads = False  # it holds one of the turns of _reading
    _counted = ""  # the person this answer is counted for
    _kept = False  # this answer says who may keep it
    _referrer = "no-referrer"
    sys_version = ""  # strangers are not told which Python answers

    def parse_request(self) -> bool:
        """False: answered already. The one check that nothing comes before."""
        rest, self.rfile = self.rfile, _Headers(self.rfile, self.raw_requestline)
        try:
            if not super().parse_request():
                return False
        finally:
            self.rfile = rest
        self.close_connection = True
        key = self.headers.get(KEY)
        for name in {n.lower() for n in self.headers if n.lower().startswith("x-wax-")} - set(THEIRS):
            del self.headers[name]
        outsidecheck.seen(self.path if self.command == "GET" else "", "outside")
        self.headers["X-Forwarded-For"] = "outside"  # wherever it is asked, this is not home, also when a proxy says nothing
        try:
            self._cookies = {name: admins.cookie_of(self.headers, name) for name in (START, SESSION, KNOWN, REFUSED, ASKED, ASKER)}
            jams = self._is_jams(self.path_only()) and jam.ready()
            secret = admins.cookie_of(self.headers, PASS) if jams else ""
            del self.headers["Cookie"]  # an admin's, for one: worth nothing here
            if jams:
                return self._for_guests(secret)
            if key is None or self.path_only() == "/auth/join":  # there a device is a stranger still, whatever it sends along
                self._who = signin.by_key(self._cookies[SESSION])
            elif not self._known_device(key):
                return False
            if self.headers.get("User-Agent") == outward.USER_AGENT:  # a feed led this server to itself
                self._take_body()
                self.send_json({"error": "a podcast is not here"}, 403)
            elif not self._from_this_page():
                self._take_body()
                self.send_json({"error": "this did not come from Wax Player's own page"}, 403)
            elif self._let_in(self.path_only()):
                if self._who:
                    if not _answers.enter(self._person(), getattr(self.server, "each", MOST_EACH)):
                        self._take_body()
                        self._later()
                        return False
                    self._counted = self._person()
                    if not self.headers.get("Content-Length"):  # what they send along has its time too: `read_json`
                        self._stay()
                    if not self.path_only().startswith("/auth"):  # there they may be signing out
                        self.wfile = _WhileSignedIn(self.wfile, self._who)
                    if self._device:
                        invitation.used(self._who["session"], key)
                    else:
                        signin.used(self._who["session"])
                    if not self._device and self.path_only() in ("/", "/auth/me"):  # answers that nothing keeps
                        self._renew = self._cookies[SESSION]
                return True
            else:
                self._refuse()
        except (OSError, ValueError):  # they left, or an address that is none
            pass
        return False

    @staticmethod
    def _is_jams(path: str) -> bool:
        return path == "/jam" or path.startswith("/jam/")

    def _for_guests(self, secret: str) -> bool:
        """`parse_request` for what is under /jam. Nobody is signed in here, whatever else they sent along."""
        method, path = "GET" if self.command == "HEAD" else self.command, self.path_only()
        self._cookies = dict.fromkeys(self._cookies, "")
        self._under_jam, self._pass, self._guest = True, secret, jam.guest(secret)
        if not self._from_this_page():
            self._take_body()
            self.send_json({"error": "this did not come from Wax Player's own page"}, 403)
        elif self._guest is None:
            if _named(GUESTS_PAGE, method, path):
                return True
            self._take_body()
            self._not_so(jam.Refused(jam.why_out(secret)))
        elif not _answers.enter(GUESTS, MOST_GUESTS):
            self._take_body()
            self._later()
        else:
            self._counted = GUESTS
            if isinstance(self.server, DoorServer):
                self.server.guest(self.connection)
            if _named(GUESTS_PAGE, method, path) or _named(GUEST, method, path):
                return True
            self._take_body()
            self._not_so(jam.Refused("asked"))
        return False

    def _not_so(self, e: jam.Refused) -> None:
        self.send_json({"error": e.words, "why": e.why}, e.status)

    def _jam(self):
        """What a guest asks, and who wants to be one. What goes wrong is told in our words, never in an error's own."""
        try:
            self._jams_answer(self.path_only())
        except jam.Refused as e:
            self._not_so(e)
        except OSError:
            pass  # they left
        except Exception as e:  # noqa: BLE001 - one bad request must not look like a dead server
            if _errors.one_more():
                print(f"  outside: an error, {serverlog.what(e)}")
            if not self._began:
                with contextlib.suppress(OSError):
                    self.send_json({"error": "That did not work."}, 500)

    def _jams_answer(self, p: str):
        if self.command == "POST":
            return self._from_guest(p, self._small_json())
        if p in JAM_FILES:
            return self._jams_file(p)
        if p.startswith("/jam/font/"):
            name = FONTS[p.removeprefix("/jam/font/").removesuffix(".woff2")]
            return self.send_file(config.STATIC_DIR / "vendor" / "fonts" / f"{name}.woff2", cache="public, max-age=604800")
        if p == "/jam/now":
            return self.send_json(guests.now(self._guest))
        if p == "/jam/search":
            j = guests.may_search(self._guest)
            with profiles.use(""):
                return self._in_turn(lambda: self.send_json(guests.search(j, self._query("q"))))
        f = guests.cover(self._guest, p.removeprefix("/jam/cover/"))
        return self.send_file(f, cache="private, max-age=21600") if f else self._not_so(jam.Refused("song"))

    def _small_json(self) -> dict:
        size = self.headers.get("Content-Length") or ""
        if not re.fullmatch(r"[1-9]\d{0,3}", size) or int(size) > MOST_FROM_GUEST or self.headers.get_content_type() != "application/json":
            self._take_body()
            raise jam.Refused("asked")
        try:
            body = json.loads(self.rfile.read(int(size)))
        except (ValueError, RecursionError):
            body = None
        if not isinstance(body, dict):
            raise jam.Refused("asked")
        return body

    def _from_guest(self, p: str, body: dict):
        if p in ("/jam/look", "/jam/join"):
            if not _joining.enter():
                raise jam.Refused("later")
            try:
                if p == "/jam/look":
                    return self.send_json(guests.look(body.get("code")))
                secret, _number = jam.join(body.get("code"), body.get("name"), self._pass, body.get("once"))
            finally:
                _joining.leave()
            if self._guest is None and _guests.one_more():
                print("  outside: somebody joined the jam")
            return self.send_json({"ok": True}, headers={"Set-Cookie": self._cookie(PASS, secret, jam.LASTS)})
        if p == "/jam/leave":
            jam.goes(self._guest)
            return self.send_json({"ok": True}, headers={"Set-Cookie": self._cookie(PASS, "", 0)})
        if p == "/jam/add":
            return self.send_json(guests.add(self._guest, body.get("song")))
        return self.send_json((guests.take if p == "/jam/take" else guests.skip)(self._guest, body.get("item")))

    def _jams_file(self, p: str):
        name, ctype = JAM_FILES[p]
        text = (config.STATIC_DIR / "guest" / name).read_text(encoding="utf-8")
        body = text.replace("/*colors*/", _colors(also=GUESTS_COLORS)).encode() if p == "/jam/page.css" else text.encode()
        self.send_response(200)
        self.send_header("Content-Type", f"{ctype}; charset=utf-8")
        if p == "/jam":
            home = self._home() or "'self'"
            whole = home + "/jam/page" if self._home() else home
            script, style = (f"{whole}.js", f"{whole}.css") if self._home() else (home, home)
            self.send_header("Content-Security-Policy", JAM_MAY.format(script=script, style=style))
            self.send_header("Strict-Transport-Security", ONLY_HTTPS)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", AS_IT_IS)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _known_device(self, key: str) -> bool:
        """False: answered. Only the key counts then, no cookie beside it."""
        self._device = True
        self._cookies = dict.fromkeys(self._cookies, "")
        try:
            self._who = invitation.by_key(key)
        except invitation.Refused as e:
            self._take_body()
            if self.command != "POST" or self.path_only() != "/auth/out" or not self._given_up(key):
                self._say_no(e)
            return False
        return True

    def _given_up(self, key: str) -> bool:
        """The one thing for a device that is not let in: signing out, before it was in or once more. True: answered."""
        try:
            if not invitation.give_up(key):
                return False
        except invitation.Refused as e:
            self._say_no(e)
        except OSError as e:
            print(f"  outside: a device that signed out could not be taken off the list, it cannot be written down ({e})")
            self.send_json({"error": NOT_KEPT}, 500)
        else:
            self.send_json({"ok": True})
        return True

    def _say_no(self, e: invitation.Refused) -> None:
        said = {"error": e.words, "why": e.why, **({"sign_in": True} if e.why == "signed_out" else {})}
        self.send_json(said, e.status, headers={"X-Wax-Why": e.why})

    def _stay(self) -> None:
        if isinstance(self.server, DoorServer):
            self.server.known(self.connection)

    def read_json(self) -> dict:
        try:
            body = super().read_json()
        except BadBody as e:
            if e.status == 413:  # they hear why: unread, it would cut the answer off
                self._take_body(MAX_QUEUE_BYTES)
            raise
        self._stay()
        return body

    def _let_in(self, path: str) -> bool:
        method = "GET" if self.command == "HEAD" else self.command
        if self._device:  # nothing of the sign-in pages: they lead on to other addresses
            return self._signed_in() and _named(INSIDE, method, path)
        return _named(OPEN, method, path) or (self._signed_in() and _named(INSIDE, method, path))

    def _signed_in(self) -> bool:
        return self._who is not None

    def _from_this_page(self) -> bool:
        """Another website can have a browser send something here, but not hide where it comes from. An app says nothing of the kind."""
        if self.command in ("GET", "HEAD"):
            return True
        origin = self.headers.get("Origin")
        return self.headers.get("Sec-Fetch-Site", "same-origin") in ("same-origin", "none") and origin in (None, f"https://{signin.host()}")

    def _refuse(self) -> None:
        self._take_body()
        if self._who:
            self.send_json({"error": "this is only there at home"}, 403)
        elif self.command == "GET" and self.path_only() == "/":
            self._go(f"{self._home()}/auth/")
        else:
            self.send_json({"error": "sign in first", "sign_in": True}, 401)

    def _take_body(self, most: int = MAX_BODY_BYTES) -> None:
        """What was sent along, unread, would cut our answer off. A small one only, and not for long."""
        size = self.headers.get("Content-Length") or ""
        if size.isdecimal() and 0 < int(size[:9]) <= most:
            left, until = int(size), time.monotonic() + (5 if self._who else REST)
            with contextlib.suppress(TimeoutError):  # they get their answer all the same
                while left > 0 and (wait := until - time.monotonic()) > 0:
                    self.connection.settimeout(wait)
                    if not (part := self.rfile.read1(min(left, 8192))):
                        break
                    left -= len(part)
            self.connection.settimeout(5)

    # ── signing in and out ──

    def do_GET(self):
        if self._under_jam:
            return self._jam()
        return self._auth() if self.path_only().startswith("/auth") else super().do_GET()

    def do_POST(self):
        if self._under_jam:
            return self._jam()
        return self._auth() if self.path_only().startswith("/auth") else super().do_POST()

    def handle_one_request(self):
        try:
            super().handle_one_request()
        finally:
            if self._counted:
                _answers.leave(self._counted)
                self._counted = ""

    def _auth(self):
        try:
            p = self.path_only()
            if p == "/auth/google":
                return self._start()
            if p == "/auth/callback":
                return self._back_from_google()
            if p == "/auth/join":
                return self._join()
            if p == "/auth/device":
                return self._pressed() if self.command == "POST" else self._question()
            if p == "/auth/me":
                more = {"device": invitation.name_of(self._who)} if self._device else {}
                return self.send_json({"address": self._who["address"], "profile": self._who["profile"], **more})
            if p == "/auth/out":
                self._take_body()
                gone = {} if self._device else {"Set-Cookie": self._cookie(SESSION, "", 0)}
                if self._cookies[ASKER]:  # nor does who signed in for a question stay behind
                    letin.leave(self._cookies[ASKER])
                try:
                    (invitation if self._device else signin).leave(self._who["session"])
                except OSError as e:
                    print(f"  sign-in: signing out could not be written down ({e})")
                    return self.send_json({"error": NOT_KEPT}, 500, headers=gone)
                return self.send_json({"ok": True}, headers=gone)
            if self._who and not self._query("why"):  # signed in already: they came by plain http, where that does not show
                return self._go("/")
            return self._sign_in_page()
        except OSError:
            return None  # they left
        except Exception as e:  # noqa: BLE001 - a file edited by hand, say: they are told, and the log says which
            self._tell(e)
            if self._began:
                return None
            return self._say_no(invitation.Refused("trouble")) if self._device or self.path_only() == "/auth/join" else self._go("/auth/?why=trouble")

    def _join(self):
        """A device with an invitation, or with the code that a person's press gave it (server/letin.py). It is a stranger until it is in: what it
        sends is small, and few are asked at once."""
        try:
            size = self.headers.get("Content-Length") or ""
            if not re.fullmatch(r"[1-9]\d{0,3}", size) or int(size) > invitation.MOST_BODY or self.headers.get_content_type() != "application/json":
                self._take_body()
                raise invitation.Refused("unclear")
            try:
                body = json.loads(self.rfile.read(int(size)))
            except (ValueError, RecursionError):
                body = None
            if not isinstance(body, dict):
                raise invitation.Refused("unclear")
            if not _joining.enter():
                raise invitation.Refused("later")
            try:
                if "code" in body:
                    return self.send_json(letin.redeem(body["code"] if "secret" not in body else None, body.get("proof"), body.get("key")))
                return self.send_json(invitation.redeem(body.get("secret"), body.get("key"), body.get("device")))
            finally:
                _joining.leave()
        except invitation.Refused as e:
            return self._say_no(e)

    def _question(self):
        """A device asks to be let in. What it asks with goes into a cookie, out of the address line; whoever is not signed in does that first."""
        if self._query("ask"):
            asked = letin.asked(self._query("ask"), self._query("device"))
            letin.leave(self._cookies[ASKER])  # who signed in for the question before is not who answers this one
            return self._go("/auth/device", self._cookie(ASKED, asked, letin.ASKING if asked else 0), self._cookie(ASKER, "", 0))
        asked = letin.read(self._cookies[ASKED])
        if not asked:
            return self._words_page(*OVER)
        person = letin.who(self._cookies[ASKER], self._who, asked[0])
        if not person:
            return self._sign_in_page(for_device=True)
        try:
            if invitation.has_many(person["address"], person["mark"]):
                return self._words_page(*FULL)
        except OSError:  # the list of devices cannot be read
            return self._words_page(*PAGES["trouble"], for_device=True)
        title, words = QUESTION
        name = next((p["name"] for p in profiles.public() if p["id"] == person["profile"]), "")
        form = (
            f'<form method="post" action="/auth/device"><input type="hidden" name="word" value="{letin.question(person, *asked)}">'
            '<button name="answer" value="yes">Let it in</button><button name="answer" value="no">No</button></form>'
        )
        why = self._query("why")  # of the press, or of another account that could not be used
        note = "That did not count. Look once more, then press." if why == "press" else PAGES[why][2] or f"{PAGES[why][0]}." if PAGES.get(why) and why else ""
        self._referrer = "same-origin"  # with no-referrer the browser would not say where the press comes from
        return self._words_page(
            title, words, note, "Use another account", form, for_device=True, device=f"\u201c{asked[1]}\u201d", who=name, address=person["address"]
        )

    def _pressed(self):
        """Only from the question itself: another page cannot have its word, nor say that it is this one."""
        size, said = self.headers.get("Content-Length") or "", {}
        if re.fullmatch(r"[1-9]\d{0,2}", size) and self.headers.get_content_type() == "application/x-www-form-urlencoded":
            said = dict(urllib.parse.parse_qsl(self.rfile.read(int(size)).decode("latin-1")))
        else:
            self._take_body()
        here = self.headers.get("Origin") == f"https://{signin.host()}" or self.headers.get("Sec-Fetch-Site") == "same-origin"
        person = letin.who(self._cookies[ASKER], self._who)
        to = letin.answer(person, said.get("word", ""), said["answer"] == "yes") if person and here and said.get("answer") in ("yes", "no") else ""
        if not to:
            return self._go("/auth/device?why=press")
        letin.leave(self._cookies[ASKER])
        return self._go(to, self._cookie(ASKED, "", 0), self._cookie(ASKER, "", 0))

    def _start(self):
        for_device = self._query("for") == "device"
        asked = letin.read(self._cookies[ASKED]) if for_device else None
        if for_device and not asked:
            return self._go("/auth/device")  # where it says that this is over
        try:
            to, secret = signin.begin()
        except signin.SignInError as e:
            return self._go(f"/auth/{'device' if for_device else ''}?why={e.why}")
        return self._go(to, self._cookie(START, (f"{FOR_DEVICE}{asked[0]}." if asked else "") + secret, signin.START_SECONDS))

    def _back_from_google(self):
        """Always on to another address: this one holds a code, and stays in no history."""
        done = [self._cookie(START, "", 0)]
        for_device, secret = self._cookies[START].startswith(FOR_DEVICE), self._cookies[START].rpartition(".")[2]
        try:
            if for_device:  # only to answer a question: this browser is signed in no more than before
                asked = letin.read(self._cookies[ASKED])
                if not asked:
                    return self._go("/auth/device", *done)
                if self._cookies[START] != f"{FOR_DEVICE}{asked[0]}.{secret}":  # another device asked meanwhile: they did not sign in for that one
                    return self._go("/auth/device?why=again", *done)
                person = signin.finish_for_a_question(self._query("state"), self._query("code"), self._query("error"), secret, self._cookies[KNOWN])
                return self._go("/auth/device", *done, self._cookie(ASKER, letin.signed_in_for_it(person, asked[0], self._who), letin.ASKING))
            browser = signin.browser_name(self.headers.get("User-Agent", ""))
            key, known = signin.finish(self._query("state"), self._query("code"), self._query("error"), secret, browser, self._cookies[KNOWN])
        except signin.SignInError as e:
            if e.address:  # shown once, to this browser only: never in the address line
                done.append(self._cookie(REFUSED, base64.urlsafe_b64encode(e.address[:254].encode()).decode().rstrip("="), 60))
            return self._go(f"/auth/{'device' if for_device else ''}?why={e.why}", *done)
        if self._who:  # signed in already: the session before this one is not left lying about
            with contextlib.suppress(OSError):
                signin.leave(self._who["session"])
        return self._go("/", *done, self._cookie(SESSION, key, signin.DAYS * 86400), self._cookie(KNOWN, known, KNOWN_DAYS * 86400))

    @staticmethod
    def _home() -> str:
        """The whole address: whoever came by plain http goes on with https, where the sign-in holds. Without a name, the one they came by."""
        name = signin.host()
        return f"https://{name}" if name else ""

    def _go(self, to: str, *cookies: str):
        self.send_response(303)
        self.send_header("Location", to)
        self.send_header("Strict-Transport-Security", ONLY_HTTPS)
        for c in cookies:
            self.send_header("Set-Cookie", c)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _sign_in_page(self, for_device: bool = False):
        why = self._query("why")
        title, words, note, button = PAGES.get(why, PAGES[""])
        if title == ASK[0] and jam.ready():
            words = ASK_IN_A_JAM
        who = ""
        if self._cookies[REFUSED] and why == "not_listed":
            with contextlib.suppress(ValueError):
                who = base64.urlsafe_b64decode(self._cookies[REFUSED] + "=" * (-len(self._cookies[REFUSED]) % 4)).decode()
        return self._words_page(title, words, note or (ASKS if for_device and title == ASK[0] else ""), button, for_device=for_device, who=who)

    def _words_page(self, title: str, words: str, note: str, button: str, form: str = "", for_device: bool = False, **names: str):
        """One of ours. `names`: what is put into the words. It is somebody else's text, an address or what a device calls itself."""
        shown = lambda m: f"<b><!--email_off-->{html.escape(names[m[1]])}<!--/email_off--></b>" if names.get(m[1]) else "somebody else"  # noqa: E731
        page = re.sub(r"<!--.*?-->\n?|/\*.*?\*/\n?", "", (config.STATIC_DIR / "sign-in.html").read_text(encoding="utf-8"), flags=re.S)
        parts = {
            "colors": _colors(),
            "title": html.escape(title),
            "words": re.sub(r"&lt;(who|device|address)&gt;", shown, html.escape(words)),
            "note": f'<p class="note" role="status">{html.escape(note)}</p>' if note else "",
            "button": html.escape(button),
            "form": form,
            "to": html.escape(f"{self._home()}/auth/google{'?for=device' if for_device else ''}"),
            "kind": "question" if form else "google" if button == GOOGLE else "plain" if button else "none",
        }
        body = re.sub(r"\{\{(\w+)\}\}", lambda m: parts[m[1]], page).encode()  # in one go: nothing that is put in is looked at again
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Security-Policy", QUESTION_MAY if form else PAGE_MAY)
        self.send_header("Strict-Transport-Security", ONLY_HTTPS)
        if self._cookies[REFUSED]:
            self.send_header("Set-Cookie", self._cookie(REFUSED, "", 0))
        self.send_header("Cache-Control", AS_IT_IS)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    @staticmethod
    def _cookie(name: str, value: str, seconds: int) -> str:
        """Lax, not Strict: it has to come along when Google sends the browser back. What changes something looks at where it comes from."""
        return f"{name}={value}; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age={seconds}"

    # ── what every answer here says and hides ──

    def send_header(self, keyword, value):
        if keyword.lower() == "cache-control":
            value = value.replace("public", "private")  # a proxy or a network in between keeps nothing for somebody else
            if "private" not in value and "no-store" not in value:
                value = f"private, {value}"
            self._kept = True
        elif keyword.lower() == "vary":
            value = f"{value}, Cookie, {KEY}"
        super().send_header(keyword, value)

    def end_headers(self):
        self._read()
        if not self._kept:
            self.send_header("Cache-Control", "private")
        self._kept = False
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", self._referrer)
        self._referrer = "no-referrer"
        self.send_header("X-Robots-Tag", "noindex")
        if self._renew:
            self.send_header("Set-Cookie", self._cookie(SESSION, self._renew, signin.DAYS * 86400))
            self._renew = ""
        super().end_headers()

    def _profile(self) -> str:
        """Whoever signed in, whatever the request says."""
        return self._who["profile"] if self._who else ""  # nobody's: what is asked of it is empty

    def _outside(self) -> bool:
        return True

    # ── what somebody who signed in finds here: the music, what is theirs, and their own browser to play it in ──

    def _person(self) -> str:
        if self._guest:
            return GUESTS
        if self._who and self._device:
            return f"device {self._who['device']}"  # no address has a space
        return str(self._who["address"]).lower() if self._who else ""

    def _only_for(self) -> str:
        return self._profile()

    def _get(self):
        p = self.path_only()
        if p == "/api/hello" and not self._who:  # a device asks it before it says its secret. No more than that for a stranger
            return self.send_json({"app": "wax-player", "api": hello.API})
        if p in ("/", "/index.html"):
            return self._page()
        if p == "/api/setup":
            return self.send_json({"needed": False})
        if p == "/api/profiles":
            return self.send_json({**profiles.answer(), "profiles": self._own_profile(), "admin": NOBODY})
        if p == "/api/playing":
            return self.send_json({"queue_auto": False, "known": True, "devices": []})
        if HEAVY.fullmatch(p):
            return self._in_turn(super()._get)
        if not DRAWN.fullmatch(p):
            return super()._get()
        who = self._person()
        if not _drawing.enter(who):
            return self._later()
        try:
            return super()._get()
        finally:
            _drawing.leave(who)

    def _outbox(self, body: dict):
        """A name that is not known here is looked for in the whole library."""
        return self._in_turn(lambda: super(DoorHandler, self)._outbox(body))

    def _playlists_post(self, p: str, body: dict):
        """A change may write every line of one anew."""
        return self._in_turn(lambda: super(DoorHandler, self)._playlists_post(p, body))

    def _from_playlist(self, body: dict, item=None):
        """Only the reading goes in turn, not what the player does with it."""
        who = self._person()
        if not _heavy.enter(who):
            raise playlists.PlaylistError(BUSY)
        try:
            self._reads = _reading.acquire(timeout=HEAVY_WAIT)
            if not self._reads:
                raise playlists.PlaylistError(BUSY)
            return playlists.to_play(str(body["playlist"]), item, player.MOST_OUTSIDE)
        finally:
            self._read()
            _heavy.leave(who)

    def _in_turn(self, answer):
        who = self._person()
        if not _heavy.enter(who, MOST_GUESTS_HEAVY if self._guest else 0):
            return self._later()
        try:
            self._reads = _reading.acquire(timeout=HEAVY_WAIT)
            return answer() if self._reads else self._later()
        finally:
            self._read()
            _heavy.leave(who)

    def _read(self) -> None:
        """The answer is made: how long it takes to get there keeps nobody waiting."""
        if self._reads:
            self._reads = False
            _reading.release()

    def _later(self):
        return self.send_json({"error": BUSY}, 503, headers={"Retry-After": "2"})

    def _page(self):
        """The page, told that it is outside and for whom, so that it shows what there is here (static/js/api.js OUTSIDE)."""
        mark = hashlib.sha256(self._person().encode()).hexdigest()[:12]
        text = pagefiles.page()
        body = text.replace("<html ", f'<html data-outside="{mark}" ', 1).encode()
        packed = self._takes_gzip()
        body = gzip.compress(body, 6, mtime=0) if packed else body
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        if packed:
            self.send_header("Content-Encoding", "gzip")
        self.send_header("Vary", "Accept-Encoding")
        self.send_header("Strict-Transport-Security", ONLY_HTTPS)
        for header in pagefiles.may(outside=True).items():
            self.send_header(*header)
        self.send_header("Cache-Control", AS_IT_IS)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _own_profile(self) -> list[dict]:
        return [{**p, "admin": False, "place": 0} for p in profiles.public() if p["id"] == self._profile()]

    def _status(self) -> dict:
        s = super()._status()
        scan = {**s["scan"], "error": "", "arriving": {**s["scan"]["arriving"], "folders": 0}}
        return {**s, "scan": scan, "music_dir": "", "profiles": self._own_profile(), "admin": NOBODY}

    def send_json(self, data, status: int = 200, tagged: bool = False, headers: dict | None = None):
        if isinstance(data, dict):
            if status == 500 and data.get("error") != NOT_KEPT:
                data = {"error": "server error"}  # its own words may name a folder
            elif "path" in data:  # an album: where it is on the disk, and what could be done with it
                data = {**data, "path": "", "paths": [], "set_hint": None}
            elif "folders" in data:  # the library's statistics
                data = {**data, "folders": []}
            elif "next_before" in data:  # the history: what it played on may be a device at home
                data = {**data, "items": [{**i, "renderer": ""} for i in data["items"]]}
        return super().send_json(data, status, tagged, headers)

    def _place(self, client: str) -> player.Player | None:
        pl = player.browser_zone(browser.udn_of(client, self._person()), True, self._person())
        if pl:
            pl.listens_as(self._profile())
        return pl

    def _may_say_bye(self, client: str) -> bool:
        pl = player.existing_zone(browser.udn_of(client, self._person()))
        return bool(pl) and pl.whose == self._person()

    def _zone(self) -> player.Player:
        """Their own browser's, whichever they name: no device of the house is played from here, or heard of."""
        client = self._client()
        if not client:
            raise player.NoPlace("which browser is this? (X-Wax-Client)")
        pl = self._place(client)
        if not pl:
            raise player.NoPlace("too many of your browsers are playing: close Wax Player in one of them")
        return pl

    def _play_here(self, client: str, dev) -> dict:
        return player.play_in(self._place(client), dev)

    def _renderers(self) -> dict:
        own = self._zone().zone_udn()
        there = renderers.status(own, own, "device", False)
        keep = {"selected": browser.said(there["selected"]), "queue_mode": there["queue_mode"], "queue_auto": there["queue_auto"]}
        mine = [
            {**r, "capabilities": capabilities.of(dev), "tested": None, "certified": None, "ask_test": False, "power": ""}
            for r in there["renderers"]
            if r["udn"] == browser.said(own) and (dev := renderers.get(own))
        ]
        return {**keep, "renderers": mine, "searching": False, "last_search": 0, "filter": "", "listener_error": ""}

    def _shared(self, send):
        who = self._person()
        if not _files.enter(who):
            return self._empty(503)
        try:
            return super()._shared(send)
        finally:
            _files.leave(who)

    def _events(self):
        who = self._person()
        if not _listening.enter(who):
            return self.send_json({"error": "too many clients listen already"}, 503)
        try:
            return super()._events()
        finally:
            _listening.leave(who)

    def _corrected_start(self, f, track_id: int, start: int, duration: float) -> int:
        return start  # that is for a device at home, which may be playing the same track

    def _tell(self, e: Exception) -> None:
        if _errors.one_more():
            super()._tell(e)

    def _said_error(self, e: Exception) -> str:
        return serverlog.what(e)

    def _said_path(self) -> str:
        """For the log: without what comes after the path, which may be somebody's key."""
        path = _plain(getattr(self, "path", "").partition("?")[0])[:200]
        return re.sub(r"(/api/playlists/|/jam/cover/)[^/]*", r"\1...", path)  # nor which playlist or cover

    def log_message(self, fmt, *args):
        """A line of ours for whatever came, never their own words as they are."""
        if self._guest:
            if (self._said_path() == "/jam/now" and str(args[1]) == "200") or not _guests.one_more():  # each asks it every few seconds
                return
        elif not self._who and not _strangers.one_more():
            return
        print(
            f"  {time.strftime('%H:%M:%S', time.gmtime())}  outside {_plain(self.command or '?')[:10]:6s} {self._said_path()}  ->  {_plain(str(args[1]))[:3]}"
        )

    def log_error(self, fmt, *args):
        pass  # it repeats what was sent; the answer to it has its line


def is_open() -> bool:
    server = _server
    return server is not None and server.serves


def start() -> None:
    """With the server, before anybody is answered."""
    try:
        signin.carry_over()
    except OSError as e:
        print(f"  outside: closed, the switch could not be looked at ({e})")
    follow()


def follow() -> None:
    """Opens or closes the port, as the owner has it now (Settings > Wax Everywhere). A port that is taken is said, and home goes on without it."""
    with _following:
        try:
            signin.without_a_pin()
        except OSError as e:
            print(f"  outside: closed, but the switch could not be written down ({e})")
        invitation.tidy()
        wanted = signin.is_on()
        # Also closed, or when it cannot be opened: outside comes this way or not at all. For as long as the server runs, also when the data is away
        access.own_door = access.own_door or signin.was_on()
        access.own_name = signin.host() or access.own_name
        if access.own_door and access.own_name and access.own_name == access.host_name(config.PUBLIC_HOST):
            print(f"  PUBLIC_HOST is the name for outside, {access.own_name}: the players at home get no music by it. Give one of them another name")
        if wanted and not is_open():  # also one that stopped by itself and waits for its next try: at once
            if _server:
                _shut()
            _open()
        elif signin.is_over():
            _close()  # also the invitations of a port that could not be opened


def _look(me: object) -> None:
    """While it is open: the PIN's file may be deleted by hand. Nobody is signed in from that moment (signin.is_on); this closes the port. And a port
    that stopped by itself is closed at once and opened anew, else outside stays away until the server starts again: after a pause, longer each time."""
    opened, pause, due, said = time.monotonic(), LOOK, None, False  # due: when to try again. None: it is open, as far as we know
    while True:
        time.sleep(LOOK)
        if _looker is not me:
            return
        if signin.is_over():
            follow()
            continue
        if due is None and is_open():
            if said:
                print("  outside: the port is open again")
                said = False
            continue
        with _following:
            if _looker is not me:
                return  # closed meanwhile, by the switch or with the server, or opened by it
            now = time.monotonic()
            if due is None:  # it has just stopped
                _shut()
                if not said:
                    print("  outside: the port stopped by itself, and is opened again in a moment")
                    said = True
                pause = LOOK if now - opened > LONGEST else min(LONGEST, 2 * pause)
                due = now + pause
            if now < due or not signin.is_on():
                continue
            if _serve(quiet=True):
                opened, due = now, None
            else:
                pause = min(LONGEST, 2 * pause)
                due = now + pause


def _serve(quiet: bool = False) -> bool:
    """(_following held) The port, and who answers there."""
    global _server
    if config.OUTSIDE_PORT == config.HTTP_PORT:
        print("  the port for outside has to be another one than home's (OUTSIDE_PORT)")
        return False
    server = None
    try:
        server = DoorServer(("0.0.0.0", config.OUTSIDE_PORT), DoorHandler)
        threading.Thread(target=server.serve_forever, name="door", daemon=True).start()
    except (OSError, RuntimeError) as e:  # taken, or no thread to be had: then nothing answers there, and nothing would end a wait for it (shutdown)
        if server:
            server.server_close()
        if not quiet:
            print(f"  the port for outside, {config.OUTSIDE_PORT}, cannot be opened: {getattr(e, 'strerror', None) or e}")
        return False
    _server = server
    return True


def _open() -> None:
    """(_following held)"""
    global _looker
    if not _serve():
        return  # if one is at it already, it goes on trying
    _looker = me = object()
    try:
        threading.Thread(target=_look, args=(me,), name="door-look", daemon=True).start()
    except RuntimeError as e:  # nobody would see that the PIN is gone: then it is not open either
        _close()
        print(f"  the port for outside cannot be opened: {e}")


def _shut() -> None:
    """(_following held) Nobody is answered there any more, and no invitation waits. One whose thread has ended already does not keep us."""
    global _server
    server, _server = _server, None
    invitation.end()
    if server:
        if server.serves:
            server.shutdown()  # waits for its thread
        server.server_close()


def _close() -> None:
    """(_following held) For good, until `follow` opens it."""
    global _looker
    _looker = None
    _shut()


def stop() -> None:
    """With the server: what is still being answered at home's port keeps to `own_door`."""
    with _following:
        if _server or _looker:
            _close()
