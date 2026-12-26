"""
wax-player: a second port, for outside only (OUTSIDE_PORT)
Not finished, and off: it opens only with OUTSIDE=1, and lets nobody in yet.

Port 8780 is home's, without a sign-in, and is never forwarded. This one asks everybody who they are, from home too: which door somebody came
through is known for sure.

One check comes before everything else (`parse_request`): before a route is looked for, and whatever the method. What it does not name it
refuses, so a function that is added to wax-player later is closed here until somebody writes it down:
- OPEN: what answers without a sign-in;
- INSIDE: what answers whoever is signed in.
While this port is wanted, port 8780 refuses what shows that it comes from outside (server/access.py own_door, Handler._safely).
"""

from __future__ import annotations

import re
import threading
import time

from server import access, config
from server.handler import Handler, Server

OPEN: tuple[tuple[str, re.Pattern], ...] = ()  # (method, the whole path)
INSIDE: tuple[tuple[str, re.Pattern], ...] = ()

# what a visitor may say here in a header of ours. Not who listens, that they are an admin, or that they are another server of the house
THEIRS = ("x-wax-client", "x-wax-zone")

_server: Server | None = None


def _plain(text: str) -> str:
    return re.sub(r"[^\x21-\x7e]", "", text)


def _named(asked: tuple, method: str, path: str) -> bool:
    return any(method == m and pattern.fullmatch(path) for m, pattern in asked)


class DoorHandler(Handler):
    at_door = True
    sys_version = ""  # strangers are not told which Python answers

    def parse_request(self) -> bool:
        """False: answered already. The one check that nothing comes before."""
        if not super().parse_request():
            return False
        self.close_connection = True
        for name in {n.lower() for n in self.headers if n.lower().startswith("x-wax-")} - set(THEIRS):
            del self.headers[name]
        self.headers["X-Forwarded-For"] = "outside"  # wherever it is asked, this is not home, also when a proxy says nothing
        try:
            if self._let_in(self.path_only()):
                return True
            self._refuse()
        except (OSError, ValueError):  # they left, or an address that is none
            pass
        return False

    def _let_in(self, path: str) -> bool:
        method = "GET" if self.command == "HEAD" else self.command
        return _named(OPEN, method, path) or (self._signed_in() and _named(INSIDE, method, path))

    def _signed_in(self) -> bool:
        return False  # nobody can yet

    def _refuse(self) -> None:
        self.send_json({"error": "sign in first", "sign_in": True}, 401)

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


def start() -> None:
    """Opens the port, when it is wanted. A port that is taken is said, and home goes on without it."""
    global _server
    if not config.OUTSIDE or _server:
        return
    access.own_door = True  # also when it cannot be opened: outside is to come this way or not at all
    try:
        _server = Server(("0.0.0.0", config.OUTSIDE_PORT), DoorHandler)
    except OSError as e:
        print(f"  the port for outside, {config.OUTSIDE_PORT}, cannot be opened: {e.strerror}")
        return
    threading.Thread(target=_server.serve_forever, name="door", daemon=True).start()


def stop() -> None:
    global _server
    if _server:
        _server.shutdown()
        _server.server_close()
        _server = None
    access.own_door = False
