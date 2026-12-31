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
import re
import shutil
import subprocess
import threading
from collections.abc import Iterable, Iterator
from pathlib import Path

from server import config, waveform

RATE = 20  # frames per second: finer than a needle can follow
SAMPLE_RATE = 44100  # windows of a fixed number of samples (a 96 kHz file is read at 44.1 kHz for this)
FLOOR_DB = -60.0
CACHE_MB = int(os.environ.get("METERS_CACHE_MB", 100))
FORMAT = "1"  # bump when the format changes: cached files are then made again


# one reading at a time at home: these are slow behind everything else, and must not take both places from an outline that somebody looks
# at (waveform.py). Outside has a turn of its own already, so home never waits for it
_turn = threading.Semaphore(1)


def _behind() -> list[str]:
    """Low priority for the command that follows, all its threads: playing, scans and outlines go first on a busy NAS. (With preexec_fn a
    child can hang where there are many threads.)"""
    nice = shutil.which("nice")
    return [nice, "-n", "10"] if nice else []


def cache_dir() -> Path:
    return config.DATA_DIR / "meters"


def encode_db(db: float) -> int:
    """dBFS -> one byte: a quarter of a dB per step, from -60 dBFS (0) up to +3.75 (255)."""
    if not math.isfinite(db):  # silence, or what a broken file says
        return 0
    return max(0, min(255, round((db - FLOOR_DB) * 4)))


_LINE = re.compile(r"lavfi\.astats\.([12])\.(RMS|Peak)_level=(\S+)")


def graph() -> str:
    """What ffmpeg measures, and prints for `frames`."""
    return (
        f"aformat=sample_rates={SAMPLE_RATE}:channel_layouts=stereo,asetnsamples=n={SAMPLE_RATE // RATE}:p=0,"
        "astats=metadata=1:reset=1:measure_overall=none:measure_perchannel=RMS_level+Peak_level,ametadata=print:file=-"
    )


def parse(text: str) -> bytes:
    return b"".join(frames(text.splitlines()))


def frames(lines: Iterable[str]) -> Iterator[bytes]:
    """The lines of ffmpeg's ametadata -> 4 bytes for each frame (RMS L, RMS R, peak L, peak R)."""
    frame: dict[str, float] | None = None

    def four() -> bytes:
        left_rms, left_peak = frame.get("1RMS", -math.inf), frame.get("1Peak", -math.inf)
        return bytes((encode_db(left_rms), encode_db(frame.get("2RMS", left_rms)), encode_db(left_peak), encode_db(frame.get("2Peak", left_peak))))

    for line in lines:
        if line.startswith("frame:"):
            if frame is not None:
                yield four()
            frame = {}
            continue
        m = _LINE.match(line)
        if m and frame is not None:
            try:
                frame[m.group(1) + m.group(2)] = float(m.group(3))
            except ValueError:
                frame[m.group(1) + m.group(2)] = -math.inf
    if frame is not None:
        yield four()


def compute(path: Path, duration: float) -> dict | None:
    """Run ffmpeg (astats per channel on windows of 1/RATE second) and return the levels, or None if it fails."""
    if duration <= 0:
        return None
    try:
        out = subprocess.run(
            [*_behind(), config.FFMPEG, "-nostdin", "-v", "error", "-i", str(path), "-af", graph(), "-f", "null", "-"],
            capture_output=True,
            timeout=600,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    levels = parse(out.stdout.decode(errors="replace"))
    if out.returncode != 0 or not levels:
        return None
    return {"rate": RATE, "duration": duration, "frames": len(levels) // 4, "levels": base64.b64encode(levels).decode()}


def get(path: Path, duration: float, outside: bool = False) -> dict | None:
    """Cached levels of a track, computed on first use (about a second for a 5 minute track)."""
    return waveform.cached(cache_dir(), waveform.file_key(path, f"meters{FORMAT}"), lambda: compute(path, duration), prune, outside, None if outside else _turn)


def prune(limit_mb: int | None = None) -> int:
    return waveform.prune_folder(cache_dir(), CACHE_MB if limit_mb is None else limit_mb)
