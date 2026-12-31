"""
wax-player: the sound levels of episodes, for the VU meters, as they are kept
server/episodewave.py measures them in the file it fetched for the outline. They are what server/meters.py makes of a track: 4 bytes a frame,
meters.RATE frames a second.

One file each in data/episode-meters, packed, named by the hash under which the outline is kept and the size of the file it was made from:
another file can have other advertising in it. An empty one says that there are none to be had, so that nobody downloads the episode again for
them. LIMIT bytes in all, then those go that were not asked for the longest. In no backup.
"""

from __future__ import annotations

import base64
import contextlib
import os
import tempfile
import zlib
from pathlib import Path

from server import config, meters

LONGEST = 6 * 3600  # seconds of an episode that gets levels
MOST = LONGEST * meters.RATE * 4  # bytes of them
LIMIT = 50_000_000  # bytes on the disk
LEAST = 4096  # what a file takes at least, an empty one too


def folder() -> Path:
    return config.DATA_DIR / "episode-meters"


def _path(key: str, size: int) -> Path:
    return folder() / f"{key}-{size}"


def known(key: str, size: int) -> bool | None:
    """Whether there are levels. False: none to be had, None: nobody has looked yet."""
    try:
        return _path(key, size).stat().st_size > 0
    except OSError:
        return None


def keep(key: str, size: int, levels: bytes) -> None:
    """`levels` empty: there are none to be had. Those of another file of this episode go."""
    where = folder()
    where.mkdir(mode=0o700, parents=True, exist_ok=True)
    fd, name = tempfile.mkstemp(prefix=".", dir=where)  # for the server's user only
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(zlib.compress(levels) if levels else b"")
        os.replace(name, _path(key, size))
    except BaseException:
        with contextlib.suppress(OSError):
            os.unlink(name)
        raise
    for old in where.glob(f"{key}-*"):
        if old != _path(key, size):
            _gone(old)
    prune()


def get(key: str, size: int, duration: float) -> dict | None:
    """As meters.get gives a track's."""
    path = _path(key, size)
    try:
        packed = path.read_bytes()
        levels = zlib.decompressobj().decompress(packed, MOST + 1) if packed else b""
    except (OSError, zlib.error):
        return None
    if not levels or len(levels) > MOST or len(levels) % 4:
        return None
    with contextlib.suppress(OSError):
        os.utime(path)  # used now
    return {"rate": meters.RATE, "duration": duration, "frames": len(levels) // 4, "levels": base64.b64encode(levels).decode()}


def prune(limit: int | None = None) -> None:
    limit = LIMIT if limit is None else limit
    files = []
    for f in _files():
        with contextlib.suppress(OSError):
            st = f.stat()
            files.append((st.st_mtime, max(LEAST, st.st_size), f))
    total = sum(size for _, size, _ in files)
    if total <= limit:
        return
    for _, size, f in sorted(files, key=lambda x: x[0]):
        if total <= limit * 0.8:
            break
        _gone(f)
        total -= size


def tidy(named: set[str]) -> None:
    """Those of episodes that are not here any more go."""
    for f in _files():
        if f.name.partition("-")[0] not in named:
            _gone(f)


def clean() -> None:
    """At the start: what a stop has left half written goes."""
    folder().mkdir(mode=0o700, parents=True, exist_ok=True)
    for f in folder().glob(".*"):
        _gone(f)


def _files() -> list[Path]:
    return [f for f in folder().glob("*") if not f.name.startswith(".")] if folder().is_dir() else []


def _gone(f: Path) -> None:
    with contextlib.suppress(OSError):
        f.unlink()
