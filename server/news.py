"""That the library changed, told with what plays (/api/player, and so /api/events): a client reads the library again then, and never asks on a timer.

It stands in each look of each open connection, so all of it comes from memory, no table is read."""

from __future__ import annotations

import threading
import time
import zlib

from server import scanner

GAP = 5.0  # seconds between two words while much happens, as in a scan: each one has every client read the library again

_start = time.time()  # the counts begin anew with each start: clients that come back then read once
_lock = threading.Lock()
_told: dict = {}
_told_at = 0.0


def _now() -> dict:
    library = f"{_start} {scanner.grouping_count()} {sorted(scanner.arriving_folders())}"
    return {"library_turn": zlib.crc32(library.encode("utf-8", "surrogatepass")) or 1, "scan": scanner.progress()}


def now() -> dict:
    """{"library_turn": another number each time the albums changed, or music began or ended to arrive, "scan": how far one is, or None}. A single
    change is told at once, and so are the beginning and the end of a scan; of many, one every GAP seconds, and always the last."""
    global _told, _told_at
    with _lock:
        said, at = _now(), time.monotonic()
        if said != _told and (not _told or at - _told_at >= GAP or (said["scan"] is None) != (_told["scan"] is None)):
            _told, _told_at = said, at
        return dict(_told)
