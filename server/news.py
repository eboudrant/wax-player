"""That the library changed, or what /api/status says of the person and the server, told with what plays (/api/player, and so /api/events): a client
reads it again then, and never asks on a timer.

It stands in each look of each open connection, so all of it comes from memory: no table is read, and no file but after a change (that
admin.json is there is asked each time: deleting it is the way back from a forgotten PIN)."""

from __future__ import annotations

import hashlib
import secrets
import threading
import time

from server import admins, podcasts, profiles, renderers, scanner

GAP = 5.0  # seconds between two words while much happens, as in a scan: each one has every client read the library again

_key = secrets.token_bytes(
    16
)  # of this start, where the counts begin anew: clients that come back then read once. And nobody finds a folder's name in the number
_lock = threading.Lock()
_told: dict = {}
_told_at = 0.0
_covers = 0  # as many were changed when it was told last, or when the scan began
_choices: dict[str, int] = {}  # by profile
_choices_of: tuple = ()  # the counts they were made at
SEEN = ("theme", "meter_look", "cover_colors")


def _number(of: str) -> int:
    return int.from_bytes(hashlib.blake2s(of.encode("utf-8", "surrogatepass"), key=_key, digest_size=4).digest()) or 1


def _choices_turn() -> int:
    """Another number once this profile's theme, its meters' look or its cover colours changed (the first one's, where it has not chosen), the
    profiles, whether there is a PIN, or whether podcasts are on. What somebody else chose for themselves gives nobody a new one."""
    global _choices_of
    who, counts = profiles.current(), (renderers.saves, profiles.changes, admins.changes, admins.locked())
    with _lock:
        if counts != _choices_of:
            _choices.clear()
            _choices_of = counts
        if who in _choices:
            return _choices[who]
    chosen = [profiles.setting(key, who) or profiles.setting(key, profiles.MAIN) for key in SEEN]
    turn = _number(f"{chosen} {podcasts.ready()} {counts[1:]}")
    with _lock:
        if counts == _choices_of:
            _choices[who] = turn
    return turn


def _now() -> dict:
    global _covers
    scan = scanner.progress()
    if scan is None:  # a scan can make thousands: told once, at its end
        _covers = scanner.covers_count()
    return {"library_turn": _number(f"{scanner.grouping_count()} {_covers}"), "scan": scan}


def now() -> dict:
    """{"library_turn": another one each time the albums or their covers changed, or music began or ended to arrive, "scan": how far one is, or None}. A single
    change is told at once, and so are the beginning and the end of a scan; of many, one every GAP seconds, and always the last. "choices_turn":
    `_choices_turn`, at once."""
    global _told, _told_at
    choices = {"choices_turn": _choices_turn()}
    with _lock:
        said, at = _now(), time.monotonic()
        if said != _told and (not _told or at - _told_at >= GAP or (said["scan"] is None) != (_told["scan"] is None)):
            _told, _told_at = said, at
        return _told | choices
