"""Music made smaller while it plays (GET /api/files/<id>.mp3?stream=1), for a client away from home. An experiment: off until it is turned on
in Settings > Experimental.

The first track must not wait until its copy is whole, so it is sent as it is made. The format (server/streamformat.py) has a size known before:
to the client it is an ordinary file that comes a little late, with a length, a version and ranges. A place that is not made yet is waited for,
QUIET seconds at most; then the line is cut, the client asks again, and the copy goes on being made meanwhile.

The music folders are only read. A copy lies in data/smaller/ (server/smaller.py tidies there) and is whole when it has its full size: the last
piece is written once ffmpeg ended well, the size is the one that was said, and the music file is still the same.

ffmpeg is told only the file of a track of the library, in the one format. From outside one runs at a time, at home another; each person has two
copies that are being made, what plays and the next one; what somebody plays goes before anybody's next one."""

from __future__ import annotations

import atexit
import collections
import contextlib
import functools
import hashlib
import logging
import os
import shutil
import subprocess
import threading
import time
from pathlib import Path

from server import config, files, renderers, smaller, streamformat

log = logging.getLogger(__name__)

SETTING = "small_stream"
LONGEST = 30 * 60  # seconds of music: a longer track is played as it is, or everybody would wait for it
QUIET = 6  # seconds without a byte, then the line is cut: a client hangs up by itself after 8
IDLE = 30  # seconds that nobody reads a copy: it is given up
LEFT = 1  # the same, when the one who wanted it waits for a track they had asked for before: the next one, say, or they only jumped in this one
SOON = 0.5  # a track asked for later than this before they left the other: they went on to it, and the other ends at once
MOST = 500_000_000  # bytes of all these copies; those being made for outside, or at home, half of it
EACH = 2  # copies being made for one person
STARTS, WITHIN = 30, 600  # copies begun for one person, in so many seconds
WAITING = 16  # copies being made or waiting, for home and for outside each
PATIENCE = 15  # seconds that a track waits behind somebody else's: longer, and the client plays the file itself
AGAIN = 600  # seconds after which a file that could not be made is tried again
HELD = 4096  # the last bytes of the music, kept back until all is well
CHUNK = 65_536
_INPUTS = {".flac": "flac", ".wav": "wav", ".aif": "aiff", ".aiff": "aiff"}

_turn = threading.Condition()  # for all that follows
_jobs: dict[str, Job] = {}
_running: dict[bool, Job | None] = {True: None, False: None}  # from outside, at home
_began: dict[str, collections.deque] = {}  # person -> when copies were begun
_served: dict[str, float] = {}  # person -> when a copy of theirs was last begun
_cannot: dict[str, float] = {}  # name -> when it could not be made
_order = 0
_speed = 0.0  # bytes a second of the last copy, 0: not known yet


class No(Exception):
    """There is none: the client plays the file itself."""


class NotNow(Exception):
    """Asked again a little later."""


def is_on() -> bool:
    return renderers.load_settings().get(SETTING) is True


def turn_on(on: bool) -> None:
    renderers.save_settings(**{SETTING: on})
    if not on:
        stop()


@functools.lru_cache(maxsize=1)
def _encoder(ffmpeg: str) -> str:
    """Names this ffmpeg: another one may give other bytes. "": it has no encoder for the format."""
    said = []
    for what in ("-version", "-encoders"):
        out = subprocess.run([ffmpeg, "-hide_banner", what], capture_output=True, timeout=20, check=False)
        said.append(out.stdout)
    return hashlib.sha256(said[0]).hexdigest()[:8] if f" {streamformat.ENCODER} ".encode() in said[1] else ""


def encoder() -> str:
    try:
        return _encoder(config.FFMPEG)
    except (OSError, subprocess.SubprocessError):
        return ""


def ready() -> bool:
    """Whether a client may ask for it: hello says so."""
    return is_on() and bool(encoder())


def public() -> dict:
    """For Settings. `off`: why it cannot be turned on, "" when it can."""
    return {"on": is_on(), "off": "" if encoder() else "The ffmpeg of this server cannot make MP3."}


class Copy:
    """What a track's copy will be, before anything is made."""

    def __init__(self, track: dict, source: Path):
        now = source.stat()
        self.source, self.of = source, files.version(now.st_size, now.st_mtime)
        kind, seconds = _INPUTS.get(source.suffix.lower()), track["duration"] or 0
        if not ready() or not kind or not 0 < seconds <= LONGEST or not smaller.size(track["codec"], seconds, now.st_size):
            raise No
        if self.of != files.version(track["size"], track["mtime"]):
            raise No  # changed since the last scan: its length is not known
        self.input, self.rate = kind, streamformat.rate(track["sample_rate"])
        self.samples, self.seconds = round(seconds * self.rate), seconds
        self.head, self.tail = streamformat.start(self.samples, self.rate), streamformat.END
        self.body = streamformat.size(self.samples, self.rate)
        self.size = len(self.head) + self.body + len(self.tail)
        self.version = f"{self.of}.m{streamformat.RECIPE}{encoder()}{self.size:x}"
        self.name = f"{hashlib.sha256(str(source).encode(errors='surrogateescape')).hexdigest()[:16]}-{self.version}{streamformat.ENDING}"
        self.path = smaller.DIR / self.name


class Job:
    """A copy that waits or is being made. Everything in it is changed with `_turn` held."""

    def __init__(self, copy: Copy, outside: bool, order: int):
        self.copy, self.outside, self.order = copy, outside, order
        self.people: dict[str, int] = {}  # who wants it, and since when, as a number that goes up
        self.readers: collections.Counter = collections.Counter()
        self.left = time.monotonic()  # when the last reader went
        self.asked = time.monotonic()
        self.begun = 0.0  # when its turn came
        self.have = 0  # bytes in the file
        self.done = self.failed = self.stopped = False
        self.process: subprocess.Popen | None = None

    def idle(self) -> bool:
        """With `_turn` held."""
        alone = 0 if self.readers else time.monotonic() - self.left
        if self.readers or not self.begun:
            return alone > IDLE
        wait = [j.asked for j in _jobs.values() if j.readers and not j.begun and self.people.keys() <= j.people.keys()]
        return alone > (IDLE if not wait else 0 if max(wait) > self.left - SOON else LEFT)

    def to_go(self) -> float:
        """Seconds until it is whole, about; 0 when nothing is known yet."""
        took = time.monotonic() - self.begun
        speed = self.have / took if took > 1 and self.have > CHUNK else _speed
        return (self.copy.size - self.have) / speed if speed else 0.0

    def give_up(self) -> None:
        self.stopped = True
        if self.process:
            with contextlib.suppress(OSError):
                self.process.kill()
        elif self is not _running[self.outside]:  # it waited still
            self.failed = True
            _jobs.pop(self.copy.name, None)
        _turn.notify_all()


def _whole(copy: Copy) -> bool:
    try:
        return copy.path.stat().st_size == copy.size
    except OSError:
        return False


def _wanted(copy: Copy, who: str, outside: bool) -> Job:
    """With `_turn` held: the job that makes this copy, a new one if need be."""
    global _order
    now = time.monotonic()
    if not is_on():  # turned off since they asked
        raise No
    for j in [j for name, j in _jobs.items() if name != copy.name and j.idle() and not j.stopped]:  # not the one that is wanted now
        j.give_up()
    job = _jobs.get(copy.name)
    if job and job.stopped:
        raise NotNow
    before = _running[job.outside if job else outside]
    if before and before is not job and who not in before.people:
        if before.to_go() > PATIENCE or (job and now - job.asked > PATIENCE):
            if job and job.people.pop(who, None) and not job.people:
                job.give_up()
            raise No
    old = None
    if outside and not (job and who in job.people):
        mine = [j for j in _jobs.values() if who in j.people and not j.stopped]
        if len(mine) >= EACH:
            unread = [j for j in mine if not j.readers[who]]
            if not unread:
                raise NotNow
            old = min(unread, key=lambda j: j.people[who])
    if not job:
        if now - _cannot.get(copy.name, -AGAIN) < AGAIN:
            raise No
        if sum(j.outside == outside for j in _jobs.values()) >= WAITING:
            raise NotNow
        if outside:
            began = _began.setdefault(who, collections.deque())
            while began and now - began[0] > WITHIN:
                began.popleft()
            if len(began) >= STARTS:
                raise No
        _make_room(copy.size, outside)
        _order += 1
        job = _jobs[copy.name] = Job(copy, outside, _order)
        if outside:
            began.append(now)
    elif job.outside and not outside and job is not _running[True]:
        job.outside = False  # home wants it too: it leaves the queue of the others
    if old:  # last: whoever is refused keeps what they had
        del old.people[who]
        if not old.people:
            old.give_up()
    if who not in job.people:
        _order += 1
        job.people[who] = _order
    return job


def _make_room(size: int, outside: bool) -> None:
    """The oldest copies go for a new one. NotNow: too much is being made. No: the disk has little left, and that will not change soon."""
    coming = [j.copy.size for j in _jobs.values()]
    if sum(coming) + size > MOST or sum(j.copy.size for j in _jobs.values() if j.outside == outside) + size > MOST // 2:
        raise NotNow
    there = []
    try:
        smaller.DIR.mkdir(parents=True, exist_ok=True)
        for f in smaller.DIR.glob(f"*{streamformat.ENDING}"):
            if f.name not in _jobs:
                with contextlib.suppress(FileNotFoundError):
                    there.append((f.stat().st_mtime, f.stat().st_size, f))
        free = shutil.disk_usage(smaller.DIR).free - sum(j.copy.size - j.have for j in _jobs.values())
        there.sort(reverse=True)
        have, go = sum(t[1] for t in there), []
        while there and have + sum(coming) + size > MOST:
            go.append(there.pop())
            have -= go[-1][1]
        if free + sum(t[1] for t in go) - size < smaller.SPARE:
            raise No
        for _, _, f in go:
            f.unlink(missing_ok=True)
    except OSError as e:  # nothing can be written there
        log.warning("no room for music made smaller: %s", e)
        raise No from None


def _next(outside: bool) -> None:
    """With `_turn` held: begins the next copy, when none is being made there."""
    if _running[outside]:
        return
    waiting = [j for j in _jobs.values() if j.outside == outside and not j.stopped and not j.idle()]

    def turn(j: Job):
        """What somebody plays (the first they asked for of those that they read), then who waited longest since their last one."""
        return min(
            (
                not j.readers[who],
                sum(bool(o.readers[who]) and o.people.get(who, since) < since for o in _jobs.values() if not o.stopped),
                _served.get(who, 0.0),
                j.order,
            )
            for who, since in j.people.items()
        )

    if not waiting:
        return
    job = min(waiting, key=turn)
    who = min(job.people, key=job.people.get)
    _running[outside], job.begun = job, time.monotonic()
    try:
        threading.Thread(target=_work, args=(job, outside), daemon=True, name="streamed").start()
    except RuntimeError:  # no more threads now
        _running[outside] = None
        job.give_up()
        return
    _served[who] = time.monotonic()
    if len(_served) > 1000:
        _served.pop(min(_served, key=_served.get))


def _work(job: Job, lane: bool) -> None:
    global _speed
    ok, why = False, ""
    try:
        why = _make(job)
        ok = not why
    except OSError as e:  # a full disk, say: another time it may go
        log.warning("music made smaller while it plays: %s", e.strerror or type(e).__name__)  # not the file's name
    finally:
        with _turn:
            job.done, job.failed = ok, not ok
            if ok:
                _speed = job.copy.size / max(time.monotonic() - job.begun, 0.001)
            if why and not job.stopped:
                log.warning("no smaller music of a track: %s", why)
                if len(_cannot) >= 1000:
                    _cannot.clear()
                _cannot[job.copy.name] = time.monotonic()
            if not ok:
                with contextlib.suppress(OSError):
                    job.copy.path.unlink(missing_ok=True)
            _jobs.pop(job.copy.name, None)
            _running[lane] = None
            for there in (True, False):
                _next(there)
            _turn.notify_all()
        smaller._sweep_later()


def _command(copy: Copy) -> list[str]:
    read = ["-protocol_whitelist", "file", "-f", copy.input, "-i", f"file:{copy.source}"]
    only = ["-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1"]
    return [config.FFMPEG, "-nostdin", "-v", "error", "-threads", "1", *read, *only, *streamformat.how(copy.samples, copy.rate), "pipe:1"]


def _make(job: Job) -> str:
    """Writes the copy as it comes; returns why there is none, "" when it is whole."""
    copy = job.copy
    with _turn:
        if job.stopped:
            return "stopped"
        job.process = p = subprocess.Popen(
            _command(copy),
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
    with contextlib.suppress(OSError, AttributeError):  # not with preexec_fn: that can hang where there are many threads, and here all would wait
        os.setpriority(os.PRIO_PROCESS, p.pid, 19)
    said: collections.deque = collections.deque(maxlen=5)  # read as it comes, or ffmpeg would stop when nobody takes it
    listener = threading.Thread(target=lambda: said.extend(p.stderr), daemon=True)
    listener.start()
    late = threading.Timer(copy.seconds + 60, p.kill)  # slower than it plays: of no use to anybody
    late.daemon = True
    late.start()
    held, came = b"", 0
    try:
        with copy.path.open("wb", buffering=0) as out:
            _write(job, out, copy.head)
            while piece := p.stdout.read1(CHUNK):
                came += len(piece)
                if came > copy.body:
                    return "it became longer than it was said to be"
                held += piece
                if len(held) > HELD:
                    _write(job, out, held[:-HELD])
                    held = held[-HELD:]
                with _turn:
                    if job.idle():
                        job.stopped = True
                        return "stopped"
            status = p.wait()
            now = copy.source.stat()
            if job.stopped:
                return "stopped"
            if status or came != copy.body:
                listener.join(1)
                return files.unnamed(b" ".join(said), copy.source) or f"{came} bytes, not {copy.body}"
            if files.version(now.st_size, now.st_mtime) != copy.of:
                return "the file changed"
            _write(job, out, held + copy.tail)
        return ""
    finally:
        late.cancel()
        with contextlib.suppress(OSError):
            p.kill()
        p.wait()
        listener.join(1)
        p.stdout.close()
        p.stderr.close()


def _write(job: Job, out, data: bytes) -> None:
    view = memoryview(data)
    while view:
        view = view[out.write(view) :]
    with _turn:
        job.have += len(data)
        _turn.notify_all()


class Reader:
    """Reads a copy, also while it is made. NotNow and No when it cannot be had."""

    def __init__(self, copy: Copy, who: str, outside: bool, start: int, end: int):
        self.copy, self.who, self.at, self.end, self.job = copy, who, start, end, None
        self.file = None
        if start >= copy.size - len(copy.tail):  # known already: nothing is made for it
            return
        with _turn:
            if _whole(copy):
                with contextlib.suppress(OSError):
                    self.file = copy.path.open("rb")  # now: it may be tidied away before the first piece goes out
                    os.utime(copy.path)  # it stays for another while
            if not self.file:
                self.job = _wanted(copy, who, outside)
                self.job.readers[who] += 1
                _next(self.job.outside)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        if self.file:
            self.file.close()
        if self.job:
            with _turn:
                self.job.readers[self.who] -= 1
                self.job.readers += collections.Counter()  # without those at 0
                self.job.left = time.monotonic()

    def _ready(self, still) -> int:
        """How far it can be read now. Waits for the first byte that is missing; 0: it does not come."""
        if not self.job:
            return self.copy.size
        until = time.monotonic() + QUIET
        while True:
            with _turn:
                if self.job.have > self.at:
                    return self.job.have
                if self.job.failed or self.job.stopped or time.monotonic() >= until:
                    return 0
                _turn.wait(0.5)
            still()  # somebody who may not listen any more is not kept waiting

    def pieces(self, still):
        while self.at <= self.end:
            known = self.copy.size - len(self.copy.tail)
            if self.at >= known:
                piece = self.copy.tail[self.at - known : self.end + 1 - known]
            else:
                to = min(self._ready(still), self.end + 1, self.at + CHUNK, known)
                if to <= self.at:
                    return
                if not self.file:
                    try:
                        self.file = self.copy.path.open("rb")
                    except FileNotFoundError:  # given up just now
                        return
                self.file.seek(self.at)
                piece = self.file.read(to - self.at)
            if not piece:
                return
            self.at += len(piece)
            yield piece


def tidy_up() -> None:
    """What the last run left: copies that were not whole when it stopped. Their name ends with their size."""
    for f in smaller.DIR.glob(f"*{streamformat.ENDING}"):
        with contextlib.suppress(OSError, ValueError):
            its = f.stem.rpartition(".m")[2][len(str(streamformat.RECIPE)) + 8 :]
            if f.stat().st_size != int(its, 16):
                f.unlink()


def stop() -> None:
    """All of them, when it is turned off and when the server ends."""
    with _turn:
        going = [j.process for j in _jobs.values() if j.process]
        for j in list(_jobs.values()):
            j.give_up()
    for p in going:
        with contextlib.suppress(subprocess.TimeoutExpired):
            p.wait(2)


atexit.register(stop)
