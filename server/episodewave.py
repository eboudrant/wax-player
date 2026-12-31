"""
wax-player: the outline of an episode, for its seek bar
What plays comes only as fast as it is heard (server/podcastrelay.py), and an outline needs all of the sound. So the first time an episode
plays at home, the whole of it is fetched once more, into a file of ours. ffmpeg reads that file, the file goes, and the outline stays.

- Only the player asks for one (`want`), after WAITS seconds of an episode that somebody plays at home who follows it, never in private listening:
  the outline is seen by the others. A page that asks for the outline is given what is here, and starts nothing.
- One at a time. Whoever plays asks again with each look at the device, so the next one starts when there is room, and one that no longer plays is
  not fetched. DAY bytes in a day at most, and one that failed waits for AGAIN, also when the server starts anew meanwhile. One that an orderly
  stop has cut off, as for an update, waits for SOON only: nothing was wrong with it.
- It must be the file that plays, by its place and its size, whole: another one can have other advertising in it, and other lengths.
- It comes in by the one way out (server/outward.py). ffmpeg never gets an address, only a file that is whole. A stranger made that file: ffmpeg is
  told what it is, by its first bytes, and may open nothing else, read no list of other files, and decode a few kinds of sound only. It has a small
  environment, an end to its time, and the lowest priority. Nothing it says is kept but POINTS numbers.
- The outline is in library.db under a hash of the feed and the episode's own key there: numbers can be given anew once a backup was put back.
"""

from __future__ import annotations

import atexit
import contextlib
import logging
import math
import os
import shutil
import sqlite3
import subprocess
import tempfile
import threading
import time
from pathlib import Path

from server import config, database, outward, podcastrelay, podcasts, waveform

log = logging.getLogger("wax-player")

WAITS = 30.0  # seconds an episode has played: who looks for one through twenty of them fetches none
AGAIN = 86_400.0  # seconds before one that failed is tried again
SOON = 600.0  # when it was us who had no room
DAY = 3_000_000_000  # bytes in 24 hours
PACE = 500_000  # bytes a second at most: what plays comes over the same line. The largest then takes 20 minutes
SPARE = 3  # the disk has room for so many of them
LOOKS = 16_000_000  # bytes between two looks at the disk
SLICE = 0.5  # seconds of sound that ffmpeg measures at once
MOST_SECONDS = 900.0  # for ffmpeg
FORMATS = {"audio/mpeg": "mp3", "audio/aac": "aac", "audio/mp4": "mov", "audio/flac": "flac", "audio/wav": "wav", "audio/aiff": "aiff"}
CODECS = "mp3float,mp3,aac,alac,flac,pcm_u8,pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le,pcm_s8,pcm_s16be,pcm_s24be,pcm_s32be"


class _No(Exception):
    """There is no outline to be had now. `again`: seconds until it is worth another try."""

    def __init__(self, why: str, again: float = AGAIN):
        super().__init__(why)
        self.again = again


class _Refused(_No):
    """The publisher was not to be had, or hung up."""


class _Job:
    def __init__(self, number: int, key: str = ""):
        self.number, self.key, self.stopped, self.process = number, key, False, None


_turn = threading.Lock()
_job: _Job | None = None
_done: dict[int, float] = {}  # a number that needs nothing now -> until when (time.monotonic)
_fetched: list[tuple[float, int]] = []  # when, and how many bytes


def folder() -> Path:
    return config.DATA_DIR / "episode"


def _key(number: int) -> str:
    """ "" when there is no such episode."""
    rows = database.query("SELECT p.feed, e.key FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast WHERE e.id = ?", (number - podcasts.NUMBERS,))
    return podcasts.outline_key(rows[0]["feed"], rows[0]["key"]) if rows else ""


def _row(number: int, key: str):
    """What is kept of it: (points, duration, due, whether it is of the file that plays). Publishers may send another file each time, with other
    advertising in it: its outline would stand in the wrong places."""
    rows = database.query("SELECT points, duration, due, size FROM podcast_outlines WHERE key = ?", (key,))
    if not rows:
        return None, 0.0, 0.0, False
    plays = podcastrelay.known(number)
    return rows[0]["points"], rows[0]["duration"], rows[0]["due"], not plays or plays.size == rows[0]["size"]


def there(number: int) -> bool:
    """Whether there is one: a page then asks for it."""
    if not config.WAVEFORM:
        return False
    points, _, _, fits = _row(number, _key(number))
    return points is not None and fits


def get(number: int, mine: bool) -> dict | None:
    """The outline, as waveform.get gives a track's, when it is here. `mine`: only for who follows the podcast."""
    if not config.WAVEFORM or not podcasts.ready():
        return None
    if mine:
        try:
            podcasts.episode(number)
        except podcasts.NotHere:
            return None
    points, duration, _, fits = _row(number, _key(number))
    return {"duration": duration, "points": list(points)} if points and fits else None


def want(number: int, who: str) -> None:
    """An episode plays at home for this profile, who is not in private. Never waits: the player's lock is held."""
    global _job
    if not config.WAVEFORM or _job or _done.get(number, 0.0) > time.monotonic() or not podcasts.ready() or not podcasts.follows(number, who):
        return
    key = _key(number)
    points, _, due, fits = _row(number, key)
    if points and fits or time.time() < due <= time.time() + AGAIN:  # further off: the clock was set back
        _done[number] = time.monotonic() + SOON
        return
    with _turn:
        if _job:
            return
        _job = job = _Job(number, key)
    try:
        threading.Thread(target=_make, args=(job, key), name="episode outline", daemon=True).start()
    except RuntimeError:  # no thread to be had
        _job = None


def _make(job: _Job, key: str) -> None:
    global _job
    again, size, seconds, points = AGAIN, 0, 0.0, None
    try:
        # Written down before anything is fetched: whatever happens now, also to this server, it is asked for again a day later at the earliest
        _done[job.number] = time.monotonic() + AGAIN
        with database.lock():  # a stop is before this line, or its `_sooner` after it
            _keep(key, 0.0, None, SOON if job.stopped else AGAIN, 0)
        try:
            plays = podcastrelay.known(job.number)
            if not plays:
                raise _No("nobody knows its file", SOON)
            size = plays.size
            log.info("an episode is fetched for its waveform (%d MB)", round(size / 1e6))
            seconds, points = _outline(job, plays)
        except _No as e:
            again = e.again
            log.info("an episode gets no waveform: %s", e)
        if points or again < AGAIN:
            _keep(key, seconds, points, again, size)
            _done[job.number] = time.monotonic() + min(again, SOON)
        if points:
            log.info("an episode has its waveform")
    except Exception as e:  # noqa: BLE001 - never its words: they may hold the address
        log.warning("an episode gets no waveform: %s", e.__class__.__name__)
    finally:
        with _turn:
            _job = None


def _keep(key: str, seconds: float, points: bytes | None, again: float, size: int) -> None:
    with database.lock():
        c = database.conn()
        try:
            c.execute(
                "INSERT OR REPLACE INTO podcast_outlines (key, duration, points, due, size) VALUES (?, ?, ?, ?, ?)",
                (key, round(seconds, 1), points, time.time() + again, size),
            )
            c.commit()
        except Exception:
            c.rollback()
            raise


def _outline(job: _Job, plays: podcastrelay.File) -> tuple[float, bytes]:
    if not podcasts.ready():
        raise _No("stopped", SOON)
    where = folder()
    where.mkdir(mode=0o700, parents=True, exist_ok=True)
    fd, name = tempfile.mkstemp(dir=where)  # for the server's user only
    try:
        with os.fdopen(fd, "wb") as out:
            try:
                kind = _fetch(job, plays.at, plays.size, out)  # where the one that plays comes from
            except _Refused:
                if plays.at == plays.address or out.tell():
                    raise
                kind = _fetch(job, plays.address, plays.size, out)  # that place held for a while only
        return _measure(job, Path(name), kind)
    finally:
        with contextlib.suppress(OSError):
            os.unlink(name)


def _left_today() -> int:
    now = time.monotonic()
    _fetched[:] = [f for f in _fetched if now - f[0] < 86_400]
    return DAY - sum(size for _, size in _fetched)


def _fetch(job: _Job, address: str, size: int, out) -> str:
    """The whole file, the one of that size, and what it is."""
    if _left_today() <= 0:
        raise _No("enough was fetched today", SOON)
    got, looked, head, kind = 0, -LOOKS, b"", ""
    try:
        with outward.open(address, outward.SOUND) as answer:
            said = answer.headers.get("Content-Length") or ""
            if answer.status != 200:
                raise _No("the publisher sent something else")
            if said and said != str(size):
                raise _No("it is another file than the one that plays")
            if size > _left_today():
                raise _No("enough was fetched today", SOON)
            began = time.monotonic()
            while piece := answer.read():
                if job.stopped:
                    raise _No("stopped", SOON)
                got += len(piece)
                if got > size:
                    break
                if not kind:
                    head += piece
                    kind = podcastrelay.kind(head)
                    if not kind and len(head) >= podcastrelay.LEAST:
                        raise _No("it is no sound that is known")
                if got - looked >= LOOKS:
                    looked = got
                    if shutil.disk_usage(folder()).free + got < SPARE * size:
                        raise _No("the disk is too full", SOON)
                out.write(piece)
                time.sleep(max(0.0, min(1.0, got / PACE - (time.monotonic() - began))))
    except outward.Refused as e:
        raise _Refused(e.why, SOON if e.why == "busy" else AGAIN) from None
    finally:
        _fetched.append((time.monotonic(), got))
    if got != size:  # also one that was cut off, by a publisher that says no length
        raise _No("it is another file than the one that plays")
    if not kind:
        raise _No("it is no sound that is known")
    return kind


def _command(path: Path, kind: str) -> list[str]:
    form = FORMATS[kind]
    graph = (
        f"aformat=channel_layouts=mono,aresample={waveform.RATE},asetnsamples=n={int(waveform.RATE * SLICE)}:p=0,"
        "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:key=lavfi.astats.Overall.RMS_level:file=-"
    )
    return [
        *(config.FFMPEG, "-v", "quiet", "-nostats", "-nostdin", "-threads", "1", "-filter_threads", "1"),
        *("-protocol_whitelist", "file", "-format_whitelist", form, "-codec_whitelist", CODECS),
        *(("-enable_drefs", "0") if form == "mov" else ()),  # a part of it in another file
        *("-f", form, "-i", f"file:{path}", "-map", "0:a:0", "-vn", "-sn", "-dn", "-t", str(int(podcasts.LONGEST)), "-af", graph, "-f", "null", "-"),
    ]


def _measure(job: _Job, path: Path, kind: str) -> tuple[float, bytes]:
    with _turn:
        if job.stopped:
            raise _No("stopped", SOON)
        job.process = p = subprocess.Popen(  # nosec B603 - our own words, and a name of ours
            _command(path, kind),
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            env={"PATH": os.environ.get("PATH", os.defpath)},
        )
    with contextlib.suppress(OSError, AttributeError):
        os.setpriority(os.PRIO_PROCESS, p.pid, 19)
    late = threading.Timer(MOST_SECONDS, p.kill)
    late.daemon = True
    late.start()
    levels: list[float] = []
    try:
        most = int(podcasts.LONGEST / SLICE) + 2
        while len(levels) < most and (line := p.stdout.readline(1000)):
            if b"RMS_level=" in line:
                levels.append(_db(line.rpartition(b"=")[2]))
    finally:
        late.cancel()
        if len(levels) >= int(podcasts.LONGEST / SLICE) + 2:
            p.kill()
        p.stdout.close()
        code = p.wait()
    if job.stopped:
        raise _No("stopped", SOON)
    if code != 0 or not levels or max(levels) == -math.inf:
        raise _No("its sound could not be read")
    return len(levels) * SLICE, bytes(waveform.levels(_shared_out(levels)))


def _db(said: bytes) -> float:
    try:
        level = float(said)
    except ValueError:
        return -math.inf
    return level if math.isfinite(level) else -math.inf


def _shared_out(levels: list[float], points: int = waveform.POINTS) -> list[float]:
    """The levels of all slices, in dB, as `points` of them: the mean of the power in each. A short episode has fewer slices than points."""
    power = [10 ** (min(v, 60.0) / 10) for v in levels]
    out = []
    for i in range(points):
        first = i * len(power) // points
        part = power[first : max(first + 1, (i + 1) * len(power) // points)]
        mean = sum(part) / len(part)
        out.append(10 * math.log10(mean) if mean > 0 else -math.inf)
    return out


def stop() -> None:
    """Podcasts were turned off, or the server ends. What is being fetched ends with its next piece."""
    with _turn:
        job = _job
        if not job:
            return
        job.stopped, p = True, job.process
    if p:
        p.kill()  # first: a second stop does not wait for the database
    with contextlib.suppress(sqlite3.Error):
        _sooner(job.key)
    if p:
        with contextlib.suppress(subprocess.TimeoutExpired):
            p.wait(2)


def _sooner(key: str) -> None:
    """The server may be gone before the thread can write it. Not over an outline that was kept this very moment."""
    if not database._lock.acquire(timeout=2):  # a stop does not wait for a scan
        return
    try:
        with database.lock():
            c = database.conn()
            c.execute("UPDATE podcast_outlines SET due = ? WHERE key = ? AND points IS NULL", (time.time() + SOON, key))
            c.commit()
    finally:
        database._lock.release()


def clean() -> None:
    """At the start: files that a stop has left."""
    for f in folder().glob("*") if folder().is_dir() else ():
        with contextlib.suppress(OSError):
            f.unlink()


atexit.register(stop)
