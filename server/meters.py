"""
wax-player: sound levels of a track for the VU meters of the Now Playing screen
ffmpeg reads the track once (never converted) and measures each channel every 1/RATE second: RMS (what a VU meter shows)
and peak (the overload lamp). The page moves the needles from these levels, in step with the playing position, so it
works the same on any device: the Evo, another renderer or the browser itself.

Served at /api/tracks/<id>/meters as JSON: {"rate": 20, "duration": seconds, "frames": n, "levels": base64}.
`levels` holds 4 bytes per frame: RMS left, RMS right, peak left, peak right, each (dBFS + 60) * 4 (0 is silence or
below -60 dBFS, 240 is 0 dBFS). A mono file gives the same levels on both sides.
Cached in data/meters/ like the waveform (keyed by the file's path, size and mtime), pruned past METERS_CACHE_MB.
"""

from __future__ import annotations

import base64
import math
import os
import threading
from collections.abc import Iterable, Iterator
from pathlib import Path

from server import config, media, waveform

RATE = media.FRAMES
FLOOR_DB = -60.0
CACHE_MB = int(os.environ.get("METERS_CACHE_MB", 100))
FORMAT = "1"  # bump when the format changes: cached files are then made again


# one reading at a time at home: these are slow behind everything else, and must not take both places from an outline that somebody looks
# at (waveform.py). Outside has a turn of its own already, so home never waits for it
_turn = threading.Semaphore(1)


def cache_dir() -> Path:
    return config.DATA_DIR / "meters"


def encode_db(db: float) -> int:
    """dBFS -> one byte: a quarter of a dB per step, from -60 dBFS (0) up to +3.75 (255)."""
    if not math.isfinite(db):  # silence, or what a broken file says
        return 0
    return max(0, min(255, round((db - FLOOR_DB) * 4)))


graph = media.levels_graph  # for who runs ffmpeg by itself (episodewave.py)


def frames(lines: Iterable[str]) -> Iterator[bytes]:
    """What it prints then -> 4 bytes for each frame (RMS L, RMS R, peak L, peak R)."""
    return map(_four, media.levels_in(lines))


def _four(frame: tuple[float, float, float, float]) -> bytes:
    return bytes(map(encode_db, frame))


def compute(path: Path, duration: float) -> dict | None:
    """The levels of each channel in windows of 1/RATE second, or None if they cannot be had."""
    levels = b"".join(map(_four, media.levels(path))) if duration > 0 else b""
    if not levels:
        return None
    return {"rate": RATE, "duration": duration, "frames": len(levels) // 4, "levels": base64.b64encode(levels).decode()}


def get(path: Path, duration: float, outside: bool = False) -> dict | None:
    """Cached levels of a track, computed on first use (about a second for a 5 minute track)."""
    return waveform.cached(cache_dir(), waveform.file_key(path, f"meters{FORMAT}"), lambda: compute(path, duration), prune, outside, None if outside else _turn)


def prune(limit_mb: int | None = None) -> int:
    return waveform.prune_folder(cache_dir(), CACHE_MB if limit_mb is None else limit_mb)
