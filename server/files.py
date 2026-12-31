"""The music files for a client that plays or keeps them (GET /api/files/<track id>): each with a version, so that what a client has of
a file is never put together with a piece of another one.

/media/ stays for the network players. Its answers do not change: a player may be particular about them, and a request just after a
seek may be answered from another place there (server/seektime.py), which would damage a file that is kept."""

import re
from pathlib import Path


def unnamed(said: bytes, source: Path) -> str:
    """The end of what ffmpeg said about a file, for the log: without its name, which would tell what was played."""
    words = said.decode(errors="replace")
    for name in (str(source), source.name):
        words = words.replace(name, "the file")
    return words.strip()[-300:]


def version(size: int, mtime: float) -> str:
    """Of the size and the date, not of the path: a file that is moved keeps it. The same from library.db and from the file."""
    return f"{size:x}-{round(mtime * 1000):x}"


def names(header: str, tag: str) -> bool:
    """Whether an If-Match names this file. A weak name is never good enough to put two pieces together."""
    return header.strip() == "*" or tag in (t.strip() for t in header.split(","))


def has(header: str, tag: str) -> bool:
    """Whether an If-None-Match names this file: who asks has it already. A weak name will do."""
    return header.strip() == "*" or tag in (t.strip().removeprefix("W/") for t in header.split(","))


def part(header: str, size: int) -> tuple[int, int] | None:
    """First and last byte asked for; None: the whole file (nothing asked, or not understood: several pieces too). ValueError: not in it."""
    m = re.fullmatch(r"bytes=(\d*)-(\d*)", header.strip())
    if not m or not (m[1] or m[2]):
        return None
    if not m[1]:  # the last bytes
        start, end = max(0, size - int(m[2])), size - 1
    else:
        start, end = int(m[1]), min(int(m[2]), size - 1) if m[2] else size - 1
        if m[2] and int(m[2]) < start:
            return None  # not a range: as if nothing was asked
    if start >= size or start > end:
        raise ValueError("not in the file")
    return start, end
