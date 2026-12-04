"""
wax-player: track spectrum for the visualizer
The music plays on the renderer, not in the browser, so the browser has no audio to analyse. Instead ffmpeg computes a
spectrogram of the whole track once (showspectrumpic, log frequency scale, scaled down to BANDS rows), and the UI
animates it in step with the playback position.

Format served at /api/tracks/<id>/spectrum (little endian):
  b"WXS1", fps (float32), bands (uint16), frames (uint32), then frames x bands bytes (time major, low band first).
Files are cached in data/spectrum/, keyed by the file's path, size and mtime; the oldest are pruned past CACHE_MB.
"""

from __future__ import annotations

import hashlib
import os
import struct
import subprocess
import threading
from pathlib import Path

from server import config

MAGIC = b"WXS1"
HEADER = struct.Struct("<4sfHI")
BANDS = 32
FPS = 10.0
MAX_FRAMES = 30000  # long DJ mixes get fewer frames per second
FREQ_RANGE = (30, 16000)
CACHE_MB = int(os.environ.get("SPECTRUM_CACHE_MB", 300))

_compute = threading.Semaphore(2)  # at most two ffmpeg runs at a time (scans also use ffmpeg)
_locks: dict[str, threading.Lock] = {}
_locks_guard = threading.Lock()


def cache_dir() -> Path:
    return config.DATA_DIR / "spectrum"


def _key(path: Path) -> str | None:
    try:
        path = path.resolve()  # one cache file per file, however it is reached
        st = path.stat()
    except OSError:
        return None
    sig = f"{path}|{st.st_size}|{st.st_mtime}|{BANDS}|{FPS}".encode()
    return hashlib.sha1(sig, usedforsecurity=False).hexdigest()[:24]  # a file name, not a security hash


def frames_for(duration: float) -> tuple[int, float]:
    """(frames, fps) for a track: FPS frames per second, fewer for very long tracks."""
    frames = max(1, min(MAX_FRAMES, round(duration * FPS)))
    return frames, frames / duration


def compute(path: Path, duration: float) -> bytes | None:
    """Run ffmpeg and return the encoded spectrum, or None if the file cannot be decoded."""
    if duration <= 0:
        return None
    frames, fps = frames_for(duration)
    lo, hi = FREQ_RANGE
    graph = (
        "[0:a]aformat=channel_layouts=mono,"
        f"showspectrumpic=s={frames}x1024:legend=0:mode=combined:color=intensity:scale=log:fscale=log:start={lo}:stop={hi}:drange=70,"
        f"scale={frames}:{BANDS}:flags=area,format=gray"
    )
    try:
        out = subprocess.run(
            [config.FFMPEG, "-v", "error", "-i", str(path), "-filter_complex", graph, "-frames:v", "1", "-f", "rawvideo", "pipe:1"],
            capture_output=True,
            timeout=300,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    if out.returncode != 0 or len(out.stdout) != frames * BANDS:
        return None
    # the image has the highest frequency on top: rows reversed, then transposed to time major
    rows = [out.stdout[r * frames : (r + 1) * frames] for r in range(BANDS)][::-1]
    data = bytes(v for column in zip(*rows, strict=True) for v in column)
    return HEADER.pack(MAGIC, fps, BANDS, frames) + data


def decode(blob: bytes) -> tuple[float, int, int, bytes]:
    """(fps, bands, frames, data); raises ValueError for anything else."""
    if len(blob) < HEADER.size:
        raise ValueError("too short")
    magic, fps, bands, frames = HEADER.unpack_from(blob)
    data = blob[HEADER.size :]
    if magic != MAGIC or len(data) != bands * frames:
        raise ValueError("not a spectrum")
    return fps, bands, frames, data


def get(path: Path, duration: float) -> bytes | None:
    """Cached spectrum of a track, computed on first use (blocking: well under a second per track on the NAS)."""
    key = _key(path)
    if not key:
        return None
    dest = cache_dir() / f"{key}.bin"
    with _locks_guard:
        lock = _locks.setdefault(key, threading.Lock())
    try:
        with lock:  # two requests for the same track compute it once
            try:
                blob = dest.read_bytes()
                os.utime(dest)  # recently used: pruned last
                return blob
            except OSError:
                pass
            with _compute:
                blob = compute(path, duration)
            if blob is None:
                return None
            dest.parent.mkdir(parents=True, exist_ok=True)
            tmp = dest.with_name(f".{dest.name}.{threading.get_ident()}.tmp")
            tmp.write_bytes(blob)
            tmp.replace(dest)
    finally:
        with _locks_guard:
            _locks.pop(key, None)
    prune()
    return blob


def prefetch(path: Path | None, duration: float) -> None:
    """Compute in the background (the next track in the queue), so the visualizer is ready when it starts."""
    if path is None or not config.SPECTRUM:
        return
    threading.Thread(target=get, args=(path, duration), name="spectrum", daemon=True).start()


def prune(limit_mb: int | None = None) -> int:
    """Delete the least recently used files once the cache is over its size limit; returns how many went."""
    limit = (CACHE_MB if limit_mb is None else limit_mb) * 1024 * 1024
    try:
        files = [(p, p.stat()) for p in cache_dir().glob("*.bin")]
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
