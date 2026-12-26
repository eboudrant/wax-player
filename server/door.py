"""
wax-player: a second port, for outside only (OUTSIDE_PORT)
Not finished, and off: it opens only with OUTSIDE=1. Whoever signs in (server/signin.py) finds nothing but the door yet.

Port 8780 is home's, without a sign-in, and is never forwarded. This one asks everybody who they are, from home too: which door somebody came
through is known for sure.

One check comes before everything else (`parse_request`): before a route is looked for, and whatever the method. What it does not name it
refuses, so a function that is added to wax-player later is closed here until somebody writes it down:
- OPEN: what answers without a sign-in;
- INSIDE: what answers whoever is signed in.
While this port is wanted, port 8780 refuses what shows that it comes from outside (server/access.py own_door, Handler._safely).
"""

from __future__ import annotations

import base64
import contextlib
import html
import re
import threading
import time

from server import access, admins, config, signin
from server.handler import MAX_BODY_BYTES, Handler, Server

OPEN: tuple[tuple[str, re.Pattern], ...] = (("GET", re.compile(r"/auth|/auth/(?:google|callback)")),)  # (method, the whole path)
INSIDE: tuple[tuple[str, re.Pattern], ...] = (("GET", re.compile(r"/auth/me")), ("POST", re.compile(r"/auth/out")))

# what a visitor may say here in a header of ours. Not who listens, that they are an admin, or that they are another server of the house
THEIRS = ("x-wax-client", "x-wax-zone")

# __Host-: the browser takes such a cookie only over https, from this very name, and no other name of the same domain can set it
START, SESSION, KNOWN, REFUSED = "__Host-wax_start", "__Host-wax_session", "__Host-wax_known", "__Host-wax_refused"
KNOWN_DAYS = 400  # as long as a browser keeps a cookie
# What the sign-in page says: the title, the words (<who> is the refused address), a note over the button, the button ("": none)
ASK = ("Sign in to listen", "Only people on the list of this server get in. Google tells it only your e-mail address.")
GOOGLE = "Sign in with Google"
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
PAGE_MAY = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"  # the sign-in page
LOOK_AGAIN = 2.0  # seconds: somebody who is removed hears music no longer than this and what their browser has already

_server: Server | None = None
_following = threading.Lock()


def _plain(text: str) -> str:
    return re.sub(r"[^\x21-\x7e]", "", text)


def _colors() -> str:
    """The colours of the sign-in page, and nothing else of the design (its names and comments would say whose page this is): Black hifi, and Silver
    hifi where the system is set to light."""
    design = config.STATIC_DIR / "wax-design"

    def of(theme: str) -> str:
        said = dict(re.findall(r"(--wx-[\w-]+):\s*([^;]+);", (design / "tokens.css").read_text(encoding="utf-8")))
        said |= re.findall(r"(--wx-[\w-]+):\s*([^;]+);", (design / "themes" / f"{theme}.css").read_text(encoding="utf-8").partition("}")[0])
        out = []
        for role in ("bg", "surface-high", "on-surface", "on-surface-v", "outline", "primary"):
            value = said[f"--wx-{role}"]
            while value.startswith("var("):
                value = said[value[4:-1]]
            out.append(f"--{role}: {value};")
        return " ".join(out)

    return f"html {{ color-scheme: dark; {of('black-hifi')} }}\n@media (prefers-color-scheme: light) {{ html {{ color-scheme: light; {of('silver-hifi')} }} }}"


def _named(asked: tuple, method: str, path: str) -> bool:
    return any(method == m and pattern.fullmatch(path) for m, pattern in asked)


class _WhileSignedIn:
    """What is written goes out for as long as they are signed in: a long answer ends, as a lost line does, once they are not."""

    def __init__(self, out, who: dict):
        self._out, self._who, self._next = out, who, time.monotonic() + LOOK_AGAIN

    def write(self, data):
        if time.monotonic() >= self._next:
            if signin.by_session(self._who["session"]) != self._who:
                raise ConnectionResetError("signed out, or another profile")
            self._next = time.monotonic() + LOOK_AGAIN
        return self._out.write(data)

    def __getattr__(self, name):
        return getattr(self._out, name)


class DoorHandler(Handler):
    at_door = True
    _who: dict | None = None
    _renew = ""  # the session's key, when its cookie gets new days with this answer
    sys_version = ""  # strangers are not told which Python answers

    def parse_request(self) -> bool:
        """False: answered already. The one check that nothing comes before."""
        if not super().parse_request():
            return False
        self.close_connection = True
        if self.request_version == "HTTP/0.9":  # no headers, no way to say who one is
            return False
        for name in {n.lower() for n in self.headers if n.lower().startswith("x-wax-")} - set(THEIRS):
            del self.headers[name]
        self.headers["X-Forwarded-For"] = "outside"  # wherever it is asked, this is not home, also when a proxy says nothing
        try:
            self._cookies = {name: admins.cookie_of(self.headers, name) for name in (START, SESSION, KNOWN, REFUSED)}
            del self.headers["Cookie"]  # an admin's, for one: worth nothing here
            self._who = signin.by_key(self._cookies[SESSION])
            if not self._from_this_page():
                self._take_body()
                self.send_json({"error": "this did not come from wax-player's own page"}, 403)
            elif self._let_in(self.path_only()):
                if self._who:
                    if not self.path_only().startswith("/auth"):  # there they may be signing out
                        self.wfile = _WhileSignedIn(self.wfile, self._who)
                    signin.used(self._who["session"])
                    if self.path_only() in ("/", "/auth/me"):  # answers that nothing keeps
                        self._renew = self._cookies[SESSION]
                return True
            else:
                self._refuse()
        except (OSError, ValueError):  # they left, or an address that is none
            pass
        return False

    def _let_in(self, path: str) -> bool:
        method = "GET" if self.command == "HEAD" else self.command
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
            self._go("/auth/")
        else:
            self.send_json({"error": "sign in first", "sign_in": True}, 401)

    def _take_body(self) -> None:
        """What was sent along, unread, would cut our answer off. A small one only, and not for long."""
        size = self.headers.get("Content-Length") or ""
        if size.isdecimal() and 0 < int(size[:9]) <= MAX_BODY_BYTES:
            self.connection.settimeout(5)
            self.rfile.read(int(size))

    # ── signing in and out ──

    def do_GET(self):
        return self._auth() if self.path_only().startswith("/auth") else super().do_GET()

    def do_POST(self):
        return self._auth() if self.path_only().startswith("/auth") else super().do_POST()

    def _auth(self):
        try:
            p = self.path_only()
            if p == "/auth/google":
                return self._start()
            if p == "/auth/callback":
                return self._back_from_google()
            if p == "/auth/me":
                return self.send_json({"address": self._who["address"], "profile": self._who["profile"]})
            if p == "/auth/out":
                self._take_body()
                gone = {"Set-Cookie": self._cookie(SESSION, "", 0)}
                try:
                    signin.leave(self._who["session"])
                except OSError as e:
                    print(f"  sign-in: signing out could not be written down ({e})")
                    return self.send_json({"error": "signed out, but this server could not write it down"}, 500, headers=gone)
                return self.send_json({"ok": True}, headers=gone)
            return self._sign_in_page()
        except OSError:
            return None  # they left
        except Exception as e:  # noqa: BLE001 - a file edited by hand, say: they are told, and the log says which
            print(f"  error on {self.command} {self._said_path()}: {e!r}")
            return None if self._began else self._go("/auth/?why=trouble")

    def _start(self):
        try:
            to, secret = signin.begin()
        except signin.SignInError as e:
            return self._go(f"/auth/?why={e.why}")
        return self._go(to, self._cookie(START, secret, signin.START_SECONDS))

    def _back_from_google(self):
        """Always on to another address: this one holds a code, and stays in no history."""
        done = [self._cookie(START, "", 0)]
        try:
            browser = signin.browser_name(self.headers.get("User-Agent", ""))
            key, known = signin.finish(self._query("state"), self._query("code"), self._query("error"), self._cookies[START], browser, self._cookies[KNOWN])
        except signin.SignInError as e:
            if e.address:  # shown once, to this browser only: never in the address line
                done.append(self._cookie(REFUSED, base64.urlsafe_b64encode(e.address[:254].encode()).decode().rstrip("="), 60))
            return self._go(f"/auth/?why={e.why}", *done)
        if self._who:  # signed in already: the session before this one is not left lying about
            with contextlib.suppress(OSError):
                signin.leave(self._who["session"])
        return self._go("/", *done, self._cookie(SESSION, key, signin.DAYS * 86400), self._cookie(KNOWN, known, KNOWN_DAYS * 86400))

    def _go(self, to: str, *cookies: str):
        self.send_response(303)
        self.send_header("Location", to)
        for c in cookies:
            self.send_header("Set-Cookie", c)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _sign_in_page(self):
        why = self._query("why")
        title, words, note, button = PAGES.get(why, PAGES[""])
        who = ""
        if self._cookies[REFUSED] and why == "not_listed":
            with contextlib.suppress(ValueError):
                who = base64.urlsafe_b64decode(self._cookies[REFUSED] + "=" * (-len(self._cookies[REFUSED]) % 4)).decode()
        page = re.sub(r"<!--.*?-->\n?|/\*.*?\*/\n?", "", (config.STATIC_DIR / "sign-in.html").read_text(encoding="utf-8"), flags=re.S)
        parts = {
            "colors": _colors(),
            "title": html.escape(title),
            "words": html.escape(words).replace("&lt;who&gt;", f"<b>{html.escape(who)}</b>" if who else "somebody else"),
            "note": f'<p class="note" role="status">{html.escape(note)}</p>' if note else "",
            "button": html.escape(button),
            "kind": "google" if button == GOOGLE else "plain" if button else "none",
        }
        body = re.sub(r"\{\{(\w+)\}\}", lambda m: parts[m[1]], page).encode()  # in one go: nothing that is put in is looked at again
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Security-Policy", PAGE_MAY)
        if self._cookies[REFUSED]:
            self.send_header("Set-Cookie", self._cookie(REFUSED, "", 0))
        self.send_header("Cache-Control", "no-store")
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
        super().send_header(keyword, value)

    def end_headers(self):
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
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

    def _said_path(self) -> str:
        """For the log: without what comes after the path, which may be somebody's key."""
        return _plain(getattr(self, "path", "").partition("?")[0])[:200]

    def log_message(self, fmt, *args):
        """A line of ours for whatever came, never their own words as they are."""
        print(
            f"  {time.strftime('%H:%M:%S', time.gmtime())}  outside {_plain(self.command or '?')[:10]:6s} {self._said_path()}  ->  {_plain(str(args[1]))[:3]}"
        )

    def log_error(self, fmt, *args):
        pass  # it repeats what was sent; the answer to it has its line


def is_open() -> bool:
    return _server is not None


def follow() -> None:
    """Opens or closes the port, as the owner has it now (Settings > Outside). A port that is taken is said, and home goes on without it."""
    with _following:
        wanted = config.OUTSIDE and signin.is_on()
        access.own_door = config.OUTSIDE and signin.was_on()  # also closed, or when it cannot be opened: outside comes this way or not at all
        if wanted and not _server:
            _open()
        elif not wanted and _server:
            _close()


def _open() -> None:
    global _server
    if config.OUTSIDE_PORT == config.HTTP_PORT:
        print("  the port for outside has to be another one than home's (OUTSIDE_PORT)")
        return
    try:
        _server = Server(("0.0.0.0", config.OUTSIDE_PORT), DoorHandler)
    except OSError as e:
        print(f"  the port for outside, {config.OUTSIDE_PORT}, cannot be opened: {e.strerror}")
        return
    threading.Thread(target=_server.serve_forever, name="door", daemon=True).start()


def _close() -> None:
    global _server
    server, _server = _server, None
    server.shutdown()
    server.server_close()


def stop() -> None:
    with _following:
        access.own_door = False
        if _server:
            _close()
