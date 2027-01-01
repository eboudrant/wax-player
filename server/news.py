"""That the library changed, or what /api/status says of the person and the server, told with what plays (/api/player, and so /api/events): a client
reads it again then, and never asks on a timer.

It stands in each look of each open connection, so all of it comes from memory: no table is read, and no file but after a change (that
admin.json is there is asked each time: deleting it is the way back from a forgotten PIN)."""

from __future__ import annotations

import hashlib
import math
import secrets
import threading
import time

from server import admins, labels, podcasts, profiles, renderers, scanner, userdata

GAP = 5.0  # seconds between two words while much happens, as in a scan: each one has every client read the library again

_key = secrets.token_bytes(
    16
)  # of this start, where the counts begin anew: clients that come back then read once. And nobody finds a folder's name in the number
_lock = threading.Lock()
_told: dict = {}
_told_at = 0.0
COVERS_GAP = 60.0  # seconds between two words about covers that came by themselves: a search for hundreds finds one a second, for an hour
_covers = 0  # as many were changed when it was told last
_covers_at = -math.inf
_scanned = False  # a scan went on at the last look
LABELS_GAP = 60.0  # the same for the search for record labels, which goes on for an hour or more
_labels = (0, False)  # labels.progress() when it was told last
_labels_at = -math.inf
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
    scan = scanner.progress()
    return {"library_turn": _number(f"{scanner.grouping_count()} {_covers_now(scan is not None)} {userdata.tags_count}"), "scan": scan}


def _covers_now(scans: bool) -> int:
    """(lock held) How many covers are another one, as far as it is told: those of a scan at its end, all others now and then, the last one too."""
    global _covers, _covers_at, _scanned
    n, at = scanner.covers_count(), time.monotonic()
    if not scans and n != _covers and (_scanned or at - _covers_at >= COVERS_GAP):
        _covers, _covers_at = n, at
    _scanned = scans
    return _covers


def _labels_turn() -> int:
    """(lock held) Another number when labels were found, or the search began: at its beginning, now and then while it goes on, and at its end."""
    global _labels, _labels_at
    said, at = labels.progress(), time.monotonic()
    if said[0] != _labels[0] and (not said[1] or not _labels[1] or at - _labels_at >= LABELS_GAP):
        _labels, _labels_at = said, at
    return _number(f"labels {_labels[0]}")


def regrouped() -> int:
    """For /api/status: another number when a page is to read the albums again."""
    with _lock:
        return scanner.grouping_count() + _covers_now(scanner.progress() is not None)


def now() -> dict:
    """{"library_turn": another one each time the albums, their covers or their tags changed, or music began or ended to arrive, "scan": how far one
    is, or None}. A single change is told at once, and so are the beginning and the end of a scan; of many, one every GAP seconds, and always the last.
    "choices_turn": `_choices_turn`, at once. "labels_turn": `_labels_turn`, in a time of its own: the albums need not be read again for it."""
    global _told, _told_at
    choices = {"choices_turn": _choices_turn()}
    with _lock:
        said, at = _now(), time.monotonic()
        if said != _told and (not _told or at - _told_at >= GAP or (said["scan"] is None) != (_told["scan"] is None)):
            _told, _told_at = said, at
        return _told | choices | {"labels_turn": _labels_turn()}
