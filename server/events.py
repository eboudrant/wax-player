"""What plays, sent when it changes (GET /api/events), so that a client does not ask every second.

One connection stays open and carries server-sent events: "data: <the answer of /api/player>" and an empty line. The first one comes at
once, then one for each change, and one after `every` seconds without a change: the client corrects its place in the track, and knows that the
server is still there. The place itself, which moves all the time, is only sent early when it is not where it should be (a seek)."""

from __future__ import annotations

import json
import threading
import time
from collections.abc import Callable

LOOK = 0.5  # seconds between two looks; the device itself is asked every second (player.POLL_SECONDS)
EVERY, SHORTEST, LONGEST = 10, 5, 60
MOST = 40  # connections open at once: each one has a thread. One too many is refused, and the client asks as before
MOVED = 2.0  # seconds from where the track should be: somebody moved in it
MOVING = {"position", "clock", "server_time", "sleep"}
CLOCK_KNOWN = (0.5, 0.2, 0.1)  # seconds: the precise position is sent again when it is known this well

_open = 0
_lock = threading.Lock()


def enter() -> bool:
    global _open
    with _lock:
        if _open >= MOST:
            return False
        _open += 1
        return True


def leave() -> None:
    global _open
    with _lock:
        _open -= 1


def seconds(asked: str) -> int:
    return min(LONGEST, max(SHORTEST, int(asked))) if asked.isdecimal() and len(asked) < 4 else EVERY


def _still(state: dict) -> dict:
    """The part of the state that does not move by itself."""
    still = {k: v for k, v in state.items() if k not in MOVING}
    if clock := state.get("clock"):  # better known with each look at the device: the needles of the meters wait for it
        still["clock"] = sum(clock.get("spread", 0) <= known for known in CLOCK_KNOWN)
    if sleep := state.get("sleep"):  # counting down, or after the track or the album
        still["sleep"] = "timed" if sleep.get("left") is not None else sleep.get("after")
    return still


def stream(state: Callable[[], dict], write: Callable[[bytes], None], every: float = EVERY, now=time.monotonic, wait=time.sleep) -> None:
    """Until `write` raises: the client is gone."""
    last, sent, place = None, 0.0, 0.0
    while True:
        s = state()
        still, at, position = _still(s), now(), s.get("position") or 0
        expected = place + (at - sent if s.get("playing") else 0)
        if still != last or at - sent >= every or abs(position - expected) > MOVED:
            write(b"data: " + json.dumps(s, ensure_ascii=False).encode() + b"\n\n")
            last, sent, place = still, at, position
        wait(LOOK)
