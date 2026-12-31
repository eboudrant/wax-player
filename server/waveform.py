"""
wax-player: track waveform (SoundCloud style seek bar)
ffmpeg measures the loudness (RMS) of POINTS equal slices of the track once, in decibels, scaled to the loudest slice.
The UI draws them as the seek bar: the whole track at a glance, the played part in the accent color.

Served at /api/tracks/<id>/waveform as JSON: {"duration": seconds, "points": [0..255, ...]} (normalized per track).
Cached in data/waveform/, keyed by the file's path, size and mtime; the least recently used are pruned past CACHE_MB.
Made when it is asked for, for the next track in the queue (`prefetch`), and for a track whose file a client fetches (`soon`).
"""

from __future__ import annotations

import contextlib
import hashlib
import json
import math
import os
import re
import subprocess
import threading
from pathlib import Path

from server import config

POINTS = 1000
RATE = 8000  # Hz: plenty for an outline, and a light filter
CACHE_MB = int(os.environ.get("WAVEFORM_CACHE_MB", 100))

_compute = threading.Semaphore(2)  # at most two ffmpeg runs at a time (scans also use ffmpeg)
_away = threading.Semaphore(1)  # of them for a request from outside (server/access.py)
_locks: dict[str, threading.Lock] = {}
_locks_guard = threading.Lock()


def cache_dir() -> Path:
    return config.DATA_DIR / "waveform"


def _key(path: Path) -> str | None:
    return file_key(path, f"{POINTS}")


def file_key(path: Path, salt: str) -> str | None:
    """Cache file name for a music file: changes when the file does (path, size, mtime) or the format (salt)."""
    try:
        path = path.resolve()  # one cache file per file, however it is reached
        st = path.stat()
    except OSError:
        return None
    sig = f"{path}|{st.st_size}|{st.st_mtime}|{salt}".encode()
    return hashlib.sha1(sig, usedforsecurity=False).hexdigest()[:24]  # a file name, not a security hash


RANGE_DB = 36.0  # loudness shown, below the loudest slice of the track


def levels(rms_db: list[float], points: int = POINTS, least: float = -math.inf) -> list[int]:
    """RMS levels in dB -> 0..255 bars, relative to the loudest slice (36 dB range), padded to `points`. `least`: the loudest counts as this at least."""
    rms_db = (rms_db + [-math.inf] * points)[:points]
    top = max(rms_db)
    if top == -math.inf:
        return [0] * points
    top = max(top, least)
    return [max(0, min(255, round((v - (top - RANGE_DB)) / RANGE_DB * 255))) if v != -math.inf else 0 for v in rms_db]


def _parse_rms(text: str) -> list[float]:
    out = []
    for m in re.finditer(r"RMS_level=(\S+)", text):
        try:
            out.append(float(m.group(1)))
        except ValueError:
            out.append(-math.inf)
    return out


def compute(path: Path, duration: float) -> dict | None:
    """Run ffmpeg (loudness of POINTS equal slices, astats filter) and return the waveform, or None if it fails."""
    if duration <= 0:
        return None
    per = max(1, math.ceil(duration * RATE / POINTS))
    graph = (
        f"aformat=channel_layouts=mono,aresample={RATE},asetnsamples=n={per}:p=0,"
        "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:file=-"
    )
    try:
        out = subprocess.run(
            [config.FFMPEG, "-v", "error", "-i", str(path), "-af", graph, "-f", "null", "-"],
            capture_output=True,
            timeout=300,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    rms = _parse_rms(out.stdout.decode(errors="replace"))
    if out.returncode != 0 or not rms:
        return None
    return {"duration": duration, "points": levels(rms)}


def get(path: Path, duration: float, outside: bool = False) -> dict | None:
    """Cached waveform of a track, computed on first use (well under a second per track)."""
    return cached(cache_dir(), _key(path), lambda: compute(path, duration), prune, outside)


def cached(folder: Path, key: str | None, make, after=None, outside: bool = False, turn=None) -> dict | None:
    """The JSON cached under `key` in `folder`, or make() it, store it and run after() (the pruning). Shared with meters, whose `turn` is
    waited for before one of the two places is taken."""
    if not key:
        return None
    dest = folder / f"{key}.json"
    with _locks_guard:
        lock = _locks.setdefault(f"{folder}/{key}", threading.Lock())
    try:
        # the turn of the others comes first: home never waits for this track behind their queue. What is there already needs none
        with _away if outside and not dest.exists() else contextlib.nullcontext(), lock:  # two requests for the same track compute it once
            try:
                data = json.loads(dest.read_text())
                os.utime(dest)  # recently used: pruned last
                return data
            except (OSError, ValueError):
                pass
            with turn or contextlib.nullcontext(), _compute:
                data = make()
            if data is None:
                return None
            dest.parent.mkdir(parents=True, exist_ok=True)
            tmp = dest.with_name(f".{dest.name}.{threading.get_ident()}.tmp")
            tmp.write_text(json.dumps(data, separators=(",", ":")))
            tmp.replace(dest)
    finally:
        with _locks_guard:
            _locks.pop(f"{folder}/{key}", None)
    if after:
        after()
    return data


def prefetch(path: Path | None, duration: float, outside: bool = False) -> None:
    """Compute in the background (the next track in the queue), so the waveform is ready when it starts."""
    if path is None or not config.WAVEFORM:
        return
    threading.Thread(target=get, args=(path, duration, outside), name="waveform", daemon=True).start()


# ── tracks whose file a client fetches: a whole album at once, maybe. One after the other, so that they take one of the two places at most ──

MOST_SOON = 500  # tracks waiting, at home and from outside each: the outline of one more is made when it is asked for
_soon: dict[str, tuple[Path, float, bool]] = {}  # by key, in the order they came
_soon_guard = threading.Lock()
_soon_now: str | None = None  # the one being made; "" between two; None: nobody works
_cannot: set[str] = set()  # files that have no outline: not tried again with each request


def soon(path: Path, duration: float, outside: bool = False) -> None:
    """The outline of a track is asked for before long: it is made in the background, once however often this is called. Home's first."""
    key = _key(path) if config.WAVEFORM else None
    if not key or (cache_dir() / f"{key}.json").exists():
        return
    global _soon_now
    with _soon_guard:
        there = _soon.get(key)
        if key in _cannot or key == _soon_now or (there and (outside or not there[2])):
            return
        if not there and sum(w[2] == outside for w in _soon.values()) >= MOST_SOON:
            return
        _soon[key] = (path, duration, outside)  # one that waited for outside only is home's from now on
        if _soon_now is None:
            try:
                threading.Thread(target=_work, name="waveforms", daemon=True).start()
            except RuntimeError:  # no more threads now: it is made when it is asked for
                del _soon[key]
                return
            _soon_now = ""


def _work() -> None:
    global _soon_now
    turn = False  # that of outside (`_away`): while others there have it, home's tracks that come go first
    while True:
        with _soon_guard:
            key = next((k for k, w in _soon.items() if not w[2]), None) or next(iter(_soon), None)
            if not key:
                _soon_now = None
                return
            outside = _soon[key][2]
            wait = outside and not turn
            _soon_now = "" if wait else key
            path, duration, _ = _soon[key] if wait else _soon.pop(key)
        if wait:
            turn = _away.acquire(timeout=0.2)
            continue
        try:
            if get(path, duration) is None and _key(path) == key:  # not a file that went or changed meanwhile
                with _soon_guard:
                    if len(_cannot) >= 1000:
                        _cannot.clear()
                    _cannot.add(key)
        except Exception as e:  # noqa: BLE001 - a full disk, say: the next ones are made all the same
            print(f"  waveform: not made ahead: {e!r}")
        if turn:
            _away.release()
            turn = False


def prune(limit_mb: int | None = None) -> int:
    """Delete the least recently used files once the cache is over its size limit; returns how many went."""
    return prune_folder(cache_dir(), CACHE_MB if limit_mb is None else limit_mb)


def prune_folder(folder: Path, limit_mb: int) -> int:
    limit = limit_mb * 1024 * 1024
    try:
        files = [(p, p.stat()) for p in folder.glob("*.json")]
    except OSError:
        return 0
    total = sum(st.st_size for _, st in files)
    if total <= limit:
        return 0
    removed = 0
    for p, st in sorted(files, key=lambda f: f[1].st_mtime):
        if total <= limit * 0.8:
            break
        try:
            p.unlink()
        except OSError:
            continue
        total -= st.st_size
        removed += 1
    return removed
