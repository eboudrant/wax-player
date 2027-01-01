"""Smaller copies of music for clients that keep it (GET /api/files/<id>.m4a?small=1): AAC, made with ffmpeg when one is asked for.

The music folders are only read. A copy lies in data/smaller/ until an hour after it was last sent: a client whose line was cut goes
on from where it stopped. A file that is small already has none: `size` says 0 and the client fetches the file as it is.

AAC adds silence at both ends. The copy says how much (an edit list), and players leave it out, so albums without
gaps stay so. The same file always makes the same copy (bitexact)."""

import hashlib
import logging
import os
import shutil
import subprocess
import threading
import time
from concurrent.futures import Future
from concurrent.futures import TimeoutError as Later
from pathlib import Path

from server import config, files

log = logging.getLogger(__name__)

DIR = config.DATA_DIR / "smaller"
BYTES = 32_000  # a second: 256 kbit/s
WAIT = 50  # seconds that a client is let wait: a proxy often cuts the line after 60, a tunnel after 100. It asks again, and the copy goes on being made
KEEP = 3600  # seconds after it was last sent
MOST = 2_000_000_000  # bytes, all of them
SPARE = 500_000_000  # bytes that stay free on the disk
KINDS = ("*.m4a", "*.mp3")  # these, and those made while they play, which keep to less by themselves (server/streamed.py)

_two = threading.Semaphore(2)  # copies at a time
_lock = threading.Lock()
_turn = threading.Condition(_lock)
# copies only asked for from outside (server/access.py), and by whom, when they signed in: one of them at a time, so home never waits behind
# a whole album
_away: dict[str, str] = {}
_away_now = False  # one of them is being made
MOST_AWAY = 16  # of them waiting: the next one is asked for again later
MOST_EACH = 6  # of them for one person who signed in
_making: dict[str, Future] = {}
_timer: threading.Timer | None = None


def can() -> bool:
    """There is a program that makes copies."""
    return shutil.which(config.FFMPEG) is not None


def size(codec: str | None, duration: float | None, of: int) -> int:
    """About how large a track's smaller copy is, in bytes; 0: it has none, being small already, or with loss."""
    if not duration or not (codec == "flac" or (codec or "").startswith("pcm_")):
        return 0
    about = int(duration * (BYTES + 250)) + 4000  # the container's part
    return about if about < of * 0.8 and can() else 0


def tag(version: str, size: int) -> str:
    """The version of a copy: the file's own, which the client knows, then the copy's."""
    return f"{version}.s{size:x}"


def _nice():  # pragma: no cover - runs in the child process
    try:
        os.nice(19)  # behind everything else
    except OSError:
        pass


def _rate(rate: int | None) -> int:
    """Samples a second in the copy: 48,000 at most."""
    if not rate or rate <= 48_000:
        return rate or 44_100
    return 44_100 if rate % 44_100 == 0 else 48_000


def _make(source: Path, version: str, rate: int | None, to: Path) -> Path | None:
    DIR.mkdir(parents=True, exist_ok=True)
    sweep()
    if shutil.disk_usage(DIR).free < SPARE:
        log.warning("no room for a smaller copy")
        raise OSError("no room for a smaller copy")
    part = to.with_suffix(".part")
    # one sound, no picture and no names: the client has them
    how = ["-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1", "-ar", str(_rate(rate)), "-ac", "2", "-c:a", "aac", "-b:a", "256k"]
    # where the music begins and ends is written in this unit: to the sample, not to the millisecond
    how += ["-movie_timescale", str(_rate(rate))]
    same = ["-fflags", "+bitexact", "-flags:a", "+bitexact", "-movflags", "+faststart", "-f", "ipod"]
    try:
        out = subprocess.run(
            [config.FFMPEG, "-nostdin", "-y", "-v", "error", "-threads", "1", "-i", str(source), *how, *same, str(part)],
            capture_output=True,
            timeout=1800,
            check=False,
            preexec_fn=_nice if os.name == "posix" else None,  # noqa: PLW1509 - only lowers the child's priority
        )
        now = source.stat()
        if out.returncode or files.version(now.st_size, now.st_mtime) != version:  # it changed meanwhile
            log.warning("no smaller copy: %s", files.unnamed(out.stderr, source) or "the file changed")
            return None
        part.replace(to)
        return to
    except subprocess.TimeoutExpired:
        log.warning("no smaller copy: it takes too long")
        return None
    finally:
        part.unlink(missing_ok=True)
        _sweep_later()


def _work(job: Future, name: str, *what):
    """In a thread that does not keep the server from stopping: a copy that is not whole goes at the next start."""
    global _away_now
    with _turn:
        _turn.wait_for(lambda: name not in _away or not _away_now)
        away = name in _away
        _away_now = _away_now or away
    made = error = None
    try:
        with _two:
            made = _make(*what)
    except Exception as e:  # noqa: BLE001 - whoever waits is told
        error = e
    with _turn:  # before the answer: with it the name is free, and the next one to ask for it has a mark of its own
        _away.pop(name, None)
        if away:
            _away_now = False
        _turn.notify_all()
    if error:
        job.set_exception(error)
    else:
        job.set_result(made)


def get(source: Path, version: str, rate: int | None = None, outside: bool = False, whose: str = "") -> Path | None:
    """The smaller copy of a file in this version, made now if need be; None: none can be made of it. TimeoutError: not ready yet.
    OSError: not now, as when the disk is full."""
    name = f"{hashlib.sha256(str(source).encode(errors='surrogateescape')).hexdigest()[:16]}-{version}.m4a"
    there = DIR / name
    with _lock:
        try:
            os.utime(there)  # it stays for another while
            return there
        except OSError:
            pass
        job = _making.get(name)
        if job and not outside and name in _away:  # home wants it now: it leaves the queue of the others
            _away.pop(name, None)
            _turn.notify_all()
        if not job:
            if outside and (len(_away) >= MOST_AWAY or (whose and list(_away.values()).count(whose) >= MOST_EACH)):
                raise TimeoutError
            job = _making[name] = Future()
            job.add_done_callback(lambda _: _forget(name))
            if outside:
                _away[name] = whose
            try:
                threading.Thread(target=_work, args=(job, name, source, version, rate, there), daemon=True, name="smaller").start()
            except RuntimeError as e:  # no more threads now
                del _making[name]
                _away.pop(name, None)
                raise OSError("no thread for a smaller copy") from e
    try:
        return job.result(WAIT)
    except Later:
        raise TimeoutError from None


def _forget(name: str):
    with _lock:
        _making.pop(name, None)


def start():
    """What the last run left: copies that nobody fetched since, and those that were not whole when it stopped."""
    for f in DIR.glob("*.part"):
        f.unlink(missing_ok=True)
    _sweep_again()


def _sweep_later():
    """One timer for all of them, for as long as there are copies."""
    global _timer
    with _lock:
        if _timer:
            return
        _timer = threading.Timer(KEEP / 4, _sweep_again)
        _timer.daemon = True
        _timer.start()


def _sweep_again():
    global _timer
    sweep()
    with _lock:
        _timer = None
    if any(True for kind in KINDS for _ in DIR.glob(kind)):
        _sweep_later()


def sweep():
    """Copies that nobody fetched for a while go, and the oldest when there are too many."""
    for kind in KINDS:
        _sweep(kind)


def _sweep(kind: str):
    try:
        there = sorted(((f.stat().st_mtime, f.stat().st_size, f) for f in DIR.glob(kind)), reverse=True)
    except OSError:  # none yet, or one went just now
        return
    room = MOST
    for used, its, f in there:
        room -= its
        if used < time.time() - KEEP or room < 0:
            with _lock:
                if f.exists() and f.stat().st_mtime == used:  # nobody asked for it just now
                    f.unlink(missing_ok=True)
