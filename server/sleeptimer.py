"""
wax-player: the sleep timer. The music pauses after some minutes, or when the track or the album playing ends, and a
device that has a standby (Cambridge StreamMagic, server/streammagic.py) goes to it. Any other device only goes quiet.

One timer per player (server/player.py), kept with its queue across a restart. It is wax-player's own, not the streamer's:
that one knows nothing of albums and turns the volume down by itself. Here the volume is never touched.
"""

from __future__ import annotations

import time

from server import database

AFTER = ("track", "album")
MAX_MINUTES = 12 * 60
TRIES = 120.0  # seconds a device that does not answer at the hour is asked again


class SleepTimer:
    def __init__(self, pl):
        self.pl = pl
        self.at: float | None = None  # the hour it sleeps at
        self.after = ""  # or at the end of the "track" or the "album" that plays then
        self.reached = False  # that end has come
        self.missed = 0.0  # its hour, when that passed while the server was away (restore)

    @property
    def armed(self) -> bool:
        return self.at is not None or bool(self.after)

    def cancel(self) -> None:
        self.at, self.after, self.reached, self.missed = None, "", False, 0.0

    def set(self, minutes: float | None = None, after: str = "") -> None:
        if after:
            if after not in AFTER:
                raise ValueError(f"after must be one of {', '.join(AFTER)}")
            self.at, self.after = None, after
        else:
            if not 1 <= float(minutes or 0) <= MAX_MINUTES:
                raise ValueError(f"minutes must be between 1 and {MAX_MINUTES}")
            self.at, self.after = time.time() + float(minutes) * 60, ""
        self.reached, self.missed = False, 0.0

    def ends_here(self) -> bool:
        """(player's lock held) The music stops after the current track, whatever follows it in the queue."""
        if not self.after:
            return False
        pl = self.pl
        if self.after == "track" or pl.repeat == "one":  # the same track again and again: its album has no other end
            return True
        nxt = pl._first_there(pl.index + 1)
        if nxt is None:
            return True
        now, then = (database.get_track(pl.queue[i].track) for i in (pl.index, nxt))
        return not now or not then or now["album_id"] != then["album_id"]

    def due(self) -> bool:
        at = self.at  # somebody may turn it off in this moment
        return self.reached or (at is not None and time.time() >= at)

    def given_up(self) -> bool:
        at = self.at
        return at is not None and time.time() - at > TRIES

    # ── kept with the queue, and gone with it to another device ──

    def saved(self) -> dict | None:
        if self.missed:  # until the music goes on: the server may start once more before that
            return {"at": self.missed, "after": ""}
        return {"at": self.at, "after": self.after} if self.armed else None

    def restore(self, saved) -> None:
        self.cancel()
        if not isinstance(saved, dict):
            return
        at, after = saved.get("at"), saved.get("after")
        if after in AFTER:
            self.after = after
        elif isinstance(at, (int, float)) and not isinstance(at, bool):
            if time.time() - at < TRIES:
                self.at = float(at)
            else:
                self.missed = float(at)  # its hour passed while we were away

    def json(self) -> dict | None:
        if not self.armed:
            return None
        at = self.at
        return {"after": self.after, "left": max(0, round(at - time.time())) if at is not None else None}
