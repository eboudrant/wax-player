"""What the server says in its log, kept for a while in the data folder, so that an admin can save it from the page (Settings > Updates): a
container's own log goes with each update, and is hard to reach on a NAS.

- Everything that is printed goes on to where it always went; a copy of each line, with its time, goes into a file for each day (`log/`).
- Not the lines about requests: there is one each second, and they hold what somebody searched. Nor DEBUG_MEDIA's, which say
  what plays. Of an error on a request only the first two words
  of its path are kept.
- DAYS days, MOST bytes a day. In no backup. The files are the server's user's alone.
- It never stands in the way: when a line cannot be written it is left out, and nothing is said about it.
"""

from __future__ import annotations

import contextlib
import os
import re
import sys
import threading
import time
import traceback
from collections.abc import Iterator
from pathlib import Path

DAYS = 7
MOST = 2_000_000  # bytes in a day: something that goes wrong each second must not fill the disk
LONGEST = 1000  # characters of a line
FULL = "the log is full for today"
# Handler.log_message, here and at the door, and http.server's own words about a request that makes no sense
_REQUEST = re.compile(r"\s*(?:\d\d:\d\d:\d\d  (?:outside )?\S+\s.*  ->  \S*|\".*\" \S+ \S+|code \d+, message .*|media .*)\s*")
_ASKED = re.compile(r"(error on \S+ (?:/[\w-]+){0,2})\S*")  # Handler._tell: the rest can be somebody's words
_PERSON = re.compile(r"(\S?\*\*\*@)\S*")  # signin.hidden: what follows the @ can be a family's own name
_NAME = re.compile(r"\d{4}-\d\d-\d\d\.log")

DEPTH = 8  # places in the code that a line about an error names, the last ones

_lock = threading.RLock()  # Python itself can say something while a line is written, on the same thread: that one is left out
_writing = False
_folder: Path | None = None
_file = None  # today's
_day = ""
_size = 0


def what(error: BaseException) -> str:
    """An error's kind and where it happened, and of the one that it came from."""
    where = " < ".join(f"{Path(f.filename).name}:{f.lineno} {f.name}" for f in reversed(traceback.extract_tb(error.__traceback__, limit=-DEPTH)))
    before = error.__cause__ or (None if error.__suppress_context__ else error.__context__)
    last = traceback.extract_tb(before.__traceback__, limit=-1) if before else []
    return f"{type(error).__name__} at {where}" + (f", after {type(before).__name__} at {Path(last[0].filename).name}:{last[0].lineno}" if last else "")


class _Copies:
    """In place of sys.stdout or sys.stderr: writes there, and keeps each whole line."""

    def __init__(self, to):
        self._to = to
        self._begun = threading.local()  # .text: a line that has no end yet; print() writes the end by itself

    def write(self, text: str) -> int:
        try:
            done = self._to.write(text)
        except (OSError, ValueError):  # nobody reads it any more, or there is no room: the request goes on, and the day's file has the line
            done = len(text)
        *lines, self._begun.text = (getattr(self._begun, "text", "") + text)[-100_000:].split("\n")
        for line in lines:
            keep(line)
        return done

    def flush(self) -> None:
        with contextlib.suppress(OSError, ValueError):
            self._to.flush()

    def __getattr__(self, name):
        return getattr(self._to, name)


def start(folder: Path) -> None:
    """From here on what is said is kept."""
    global _folder
    _folder = folder / "log"
    _tidy_up()
    for name in ("stdout", "stderr"):
        if (to := getattr(sys, name)) is not None and not isinstance(to, _Copies):
            setattr(sys, name, _Copies(to))


def stop() -> None:
    """As before `start`. For the tests."""
    global _folder, _file, _day
    for name in ("stdout", "stderr"):
        if isinstance(to := getattr(sys, name), _Copies):
            setattr(sys, name, to._to)
    with _lock:
        if _file:
            _file.close()
        _folder, _file, _day = None, None, ""


def keep(line: str) -> None:
    global _writing
    if not line.strip() or _REQUEST.fullmatch(line):
        return
    line = line.removeprefix("  ").rstrip()[:LONGEST]
    line = _PERSON.sub(r"\1...", line)
    line = _ASKED.sub(r"\1", "".join(c if c.isprintable() else "?" for c in line))
    with contextlib.suppress(OSError, ValueError):
        with _lock:
            if _writing:
                return
            _writing = True
            try:
                _write(line)
            finally:
                _writing = False


def _write(line: str) -> None:
    """(lock held)"""
    global _file, _day, _size
    if not _folder:
        return
    now = time.localtime()
    day = time.strftime("%Y-%m-%d", now)
    if day != _day:
        if _file:
            _file.close()
        _file = None
        _folder.mkdir(mode=0o700, parents=True, exist_ok=True)
        fd = os.open(_folder / f"{day}.log", os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
        _file, _day, _size = os.fdopen(fd, "ab", buffering=0), day, os.fstat(fd).st_size
        _tidy_up()
    if not _file or _size >= MOST:
        return
    said = f"{day} {time.strftime('%H:%M:%S', now)}  {line}\n".encode(errors="replace")
    if _size + len(said) >= MOST:
        said, _size = f"{day} {time.strftime('%H:%M:%S', now)}  {FULL}\n".encode(), MOST
    _file.write(said)
    _size += len(said)


def _days() -> list[Path]:
    """The files that are there, oldest first."""
    try:
        return sorted(f for f in _folder.iterdir() if _NAME.fullmatch(f.name)) if _folder else []
    except OSError:
        return []


def _tidy_up() -> None:
    now = time.time()
    oldest, newest = (time.strftime("%Y-%m-%d", time.localtime(now + days * 86_400)) for days in (1 - DAYS, 1))
    for f in _days():
        if not oldest <= f.stem <= newest:  # later than tomorrow: the clock was wrong
            with contextlib.suppress(OSError):
                f.unlink()


def everything() -> bytes:
    """All that is kept, for a file."""
    out = []
    for f in _days():
        with contextlib.suppress(OSError):
            out.append(f.read_bytes())
    return b"".join(out)


def backwards() -> Iterator[str]:
    """Each line, the newest first, a day's file at a time."""
    for f in reversed(_days()):
        with contextlib.suppress(OSError):
            yield from reversed(f.read_text(encoding="utf-8", errors="replace").splitlines())


def last(lines: int = 6) -> dict:
    """The newest lines, for the page: [{at, text}]. `today`: the server's day, a line of another one is shown with its date."""
    found: list[str] = []
    for f in reversed(_days()):
        with contextlib.suppress(OSError), f.open("rb") as day:
            day.seek(max(0, f.stat().st_size - 50_000))
            found = day.read().decode(errors="replace").splitlines()[-(lines - len(found)) :] + found
        if len(found) >= lines:
            break
    return {"days": DAYS, "today": time.strftime("%Y-%m-%d"), "lines": [{"at": said[:19], "text": said[21:]} for said in found if len(said) > 21]}
