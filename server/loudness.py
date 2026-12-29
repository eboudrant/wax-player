"""
wax-player: album loudness, for volume levelling (album gain, like ReplayGain)
Files are never changed: levelling turns the device's volume up or down between albums (server/player.py). This
module knows how loud each album is, in LUFS (EBU R128 integrated loudness):
  1. from ReplayGain album tags, when every track has the same one (ReplayGain 2.0: gain = -18 LUFS - loudness);
  2. otherwise measured with ffmpeg's ebur128 filter (the EBU R128 reference algorithm, as libebur128), track by track,
     the album's loudness being the duration-weighted energy mean of its tracks.
Kept in user.db (u.album_loudness, by album key): measuring a whole library is slow, a rescan must not lose it.
In a set the owner made (server/albumsets.py) each disc keeps its own loudness: the discs of a box can be 7 dB apart. A set made
one disc is one album: its loudness is worked out from those of the albums inside, nothing is measured again.

Measured on demand (an album about to play goes first) and by a background pass at low priority, which only runs
while levelling is on for a device. One ffmpeg at a time.
"""

from __future__ import annotations

import math
import os
import re
import subprocess
import threading
import time

from server import config, database, libraries, tags

TARGET_LUFS = -14.0  # what levelling aims at (streaming services' level: most albums need only a few dB)
MAX_BOOST = 6.0  # a quiet album is raised this much at most (the device's max volume caps it too)
RG_REFERENCE = -18.0  # ReplayGain 2.0 reference loudness

LOUDNESS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_loudness (
    album_key   TEXT PRIMARY KEY,
    lufs        REAL,                     -- NULL: could not be measured (of an older version: measured again)
    source      TEXT NOT NULL,            -- tags / r128 / none
    tracks      INTEGER NOT NULL,         -- how many tracks it was measured on: a change measures it again
    measured_at REAL NOT NULL
);
"""

_not_measured: dict[str, int] = {}  # album key -> its tracks: ffmpeg gave nothing (it failed, or silence). Tried again at the next start
_measure_lock = threading.Lock()  # one ffmpeg at a time
_wanted: list[str] = []  # keys of the albums to measure first (about to play)
_wanted_lock = threading.Lock()
_trigger = threading.Event()
_state = {"running": False, "done": 0, "total": 0, "current": ""}


def gain_for(lufs: float | None) -> float | None:
    """dB to turn the volume by for an album this loud: down for loud ones, up at most MAX_BOOST for quiet ones."""
    if lufs is None or not math.isfinite(lufs):
        return None
    return round(min(MAX_BOOST, TARGET_LUFS - lufs), 1)


def album_lufs(track_values: list[tuple[float, float]]) -> float | None:
    """(loudness LUFS, duration s) per track -> the album's loudness: the energy mean weighted by duration."""
    parts = [(lufs, dur) for lufs, dur in track_values if lufs is not None and math.isfinite(lufs) and dur > 0]
    if not parts:
        return None
    total = sum(d for _, d in parts)
    return round(10 * math.log10(sum(d * 10 ** (lufs / 10) for lufs, d in parts) / total), 2)


_GAIN = re.compile(r"^\s*([+-]?\d+(?:\.\d+)?)\s*dB\s*$", re.IGNORECASE)


def tag_album_gain(path) -> float | None:
    """The ReplayGain album gain tag of a file, in dB (None if it has none)."""
    data = tags.probe(path)
    if not data:
        return None
    found = {k.lower(): v for k, v in (data.get("format", {}).get("tags") or {}).items()}
    m = _GAIN.match(str(found.get("replaygain_album_gain", "")))
    return float(m.group(1)) if m else None


_INTEGRATED = re.compile(r"Integrated loudness:\s*\n\s*I:\s*(-?\d+(?:\.\d+)?|-inf)\s*LUFS")


def parse_integrated(stderr: str) -> float | None:
    found = _INTEGRATED.findall(stderr)  # the summary is the last one
    if not found or found[-1] == "-inf":
        return None
    return float(found[-1])


def _nice():  # pragma: no cover - runs in the child process
    try:
        os.nice(10)  # behind playback and scans on a busy NAS
    except OSError:
        pass


def measure_track(path) -> float | None:
    """A track's integrated loudness (LUFS), read with ffmpeg's ebur128 filter; the file is only read."""
    try:
        out = subprocess.run(
            [config.FFMPEG, "-hide_banner", "-nostats", "-i", str(path), "-map", "0:a:0", "-af", "ebur128=framelog=quiet", "-f", "null", "-"],
            capture_output=True,
            timeout=900,
            check=False,
            preexec_fn=_nice if os.name == "posix" else None,  # noqa: PLW1509 - only lowers the child's priority
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    return parse_integrated(out.stderr.decode(errors="replace"))


def _tracks(key: str) -> list[dict]:
    """The tracks of an album, or of one disc of a set, by its own key."""
    order = " ORDER BY t.disc_no, t.track_no"
    rows = database.query(f"SELECT t.path, t.duration FROM tracks t WHERE t.home_key = ?{order}", (key,))  # nosec B608 - a constant
    if rows:
        return rows
    # a library not regrouped yet since an update: by the album
    return database.query(f"SELECT t.path, t.duration FROM tracks t JOIN albums a ON a.id = t.album_id WHERE a.key = ?{order}", (key,))  # nosec B608


def stored(album_key: str, tracks: int | None = None) -> dict | None:
    rows = database.query("SELECT lufs, source, tracks FROM u.album_loudness WHERE album_key = ?", (album_key,))
    if not rows or rows[0]["lufs"] is None or (tracks is not None and rows[0]["tracks"] != tracks):
        return None
    return rows[0]


def _store(album_key: str, lufs: float | None, source: str, tracks: int) -> None:
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(album_key) DO UPDATE SET lufs = excluded.lufs, source = excluded.source,"
            " tracks = excluded.tracks, measured_at = excluded.measured_at",
            (album_key, lufs, source, tracks, time.time()),
        )
        c.commit()


def forget(keys: set[str]) -> None:
    """Albums with other files now, as many as before: measured again."""
    with database.lock():
        c = database.conn()
        c.executemany("DELETE FROM u.album_loudness WHERE album_key = ?", [(k,) for k in keys])
        c.commit()
    for k in keys:
        _not_measured.pop(k, None)


def _inside(key: str) -> list[dict]:
    """The albums of a set made one disc; [] for all others."""
    return database.query("SELECT disc_key, duration, track_count FROM set_discs WHERE album_key = ? AND merged ORDER BY position", (key,))


def _together(inside: list[dict], found: list[dict | None]) -> dict | None:
    lufs = album_lufs([(f["lufs"], d["duration"]) for d, f in zip(inside, found, strict=True) if f])
    return None if lufs is None else {"lufs": lufs, "source": "discs", "tracks": sum(d["track_count"] for d in inside)}


def measure_album(key: str) -> dict | None:
    """Loudness of an album: kept, from its tags, or measured now (slow: the whole album is decoded)."""
    if inside := _inside(key):
        return _together(inside, [measure_album(d["disc_key"]) for d in inside])
    tracks = _tracks(key)
    if not tracks:
        return None
    have = stored(key, len(tracks))
    if have:
        return have
    with _measure_lock:
        have = stored(key, len(tracks))  # measured while waiting
        if have:
            return have
        files = [(libraries.resolve(t["path"]), t["duration"]) for t in tracks]
        if not files or not all(f for f, _ in files):
            return None  # a folder not available (a share not mounted): measured when it is back, not marked "none"
        gains = {tag_album_gain(f) for f, _ in files if f}
        if len(gains) == 1 and None not in gains:
            lufs, source = round(RG_REFERENCE - gains.pop(), 2), "tags"
        else:
            _state["current"] = key
            lufs, source = album_lufs([(measure_track(f), d) for f, d in files]), "r128"
            if lufs is None:
                _not_measured[key] = len(tracks)
                return None
        _store(key, lufs, source, len(tracks))
    return {"lufs": lufs, "source": source, "tracks": len(tracks)}


def album_gain(key: str) -> tuple[float | None, str]:
    """(dB to turn the volume by, status) without waiting: status is ready, measuring (asked for) or unknown."""
    if inside := _inside(key):
        found = [stored(d["disc_key"], d["track_count"]) for d in inside]
        if any(f is None and _not_measured.get(d["disc_key"]) != d["track_count"] for d, f in zip(inside, found, strict=True)):
            want(key)
            return None, "measuring"
        whole = _together(inside, found)
        return (gain_for(whole["lufs"]), "ready") if whole else (None, "unknown")
    tracks = _tracks(key)
    if not tracks:
        return None, "unknown"
    have = stored(key, len(tracks))
    if have:
        return gain_for(have["lufs"]), "ready"
    if _not_measured.get(key) == len(tracks):
        return None, "unknown"
    want(key)
    return None, "measuring"


def want(key: str) -> None:
    """Measure this album before the others (it is about to play)."""
    with _wanted_lock:
        if key not in _wanted:
            _wanted.append(key)
    _trigger.set()


def wake() -> None:
    """Levelling was turned on: start the background pass now."""
    _trigger.set()


def state() -> dict:
    return dict(_state)


def _todo() -> list[str]:
    rows = database.query(
        f"SELECT x.key, x.id, x.n FROM (SELECT {database.HOME_KEY} AS key, a.id, a.added_at, COUNT(*) AS n"  # nosec B608 - a constant
        " FROM tracks t JOIN albums a ON a.id = t.album_id GROUP BY 1) x"
        " WHERE NOT EXISTS (SELECT 1 FROM u.album_loudness l WHERE l.album_key = x.key AND l.tracks = x.n AND l.lufs IS NOT NULL) ORDER BY x.added_at DESC"
    )
    from server import scanner

    arriving = scanner.arriving_album_ids()  # still being copied: measured once complete (the scanner wakes this pass)
    return [r["key"] for r in rows if r["id"] not in arriving and _not_measured.get(r["key"]) != r["n"]]


def start_background(enabled) -> None:
    """Measure the albums asked for at once, and the rest of the library while `enabled()` (levelling is on for a
    device), one album at a time."""

    def loop():
        while True:
            _trigger.wait(timeout=600)
            _trigger.clear()
            while True:
                with _wanted_lock:
                    key = _wanted.pop(0) if _wanted else None
                if key is None:
                    break
                try:
                    measure_album(key)
                except Exception as e:  # noqa: BLE001 - keep the worker alive
                    print(f"  loudness of {key!r} failed: {e}")
            if not enabled():
                continue
            todo = _todo()
            _state.update(running=bool(todo), done=0, total=len(todo))
            for i, key in enumerate(todo, 1):
                with _wanted_lock:
                    urgent = bool(_wanted)
                if urgent or not enabled():
                    _trigger.set()  # an album to play first (or levelling turned off): back to the top
                    break
                try:
                    measure_album(key)
                except Exception as e:  # noqa: BLE001
                    print(f"  loudness of {key!r} failed: {e}")
                _state["done"] = i
            _state.update(running=False, current="")

    threading.Thread(target=loop, name="loudness", daemon=True).start()
