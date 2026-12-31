"""
wax-player: an episode of a podcast, passed on from its publisher while it plays
A player asks this server for an episode by our number, as for a track. The bytes come from the publisher through server/outward.py and go
on at once: nothing of them is kept here, and no program ever gets the publisher's address. The player never sees that address either.

- One range is asked for and what comes back is looked at: it begins where it should, and the whole has the size it had. A publisher that
  cannot send a part of a file, or does not say how large it is, is not played.
- It is music by its first bytes, never by what the publisher calls it, and goes out under a type of ours.
- A pause: a player that takes nothing for LET_GO seconds holds its line to us, and we hang up at the publisher. Once it wants more, the file is
  opened again at the byte where it was. So a few paused devices do not take all the places.
- A publisher that hangs up is asked again at that byte, but not for ever (TRIES), and one that sends next to nothing comes to an end too.
- Two files are not put together: with another size or version, or other bytes where there is no version, the answer is cut short, and the player
  asks anew. Publishers may put other
  advertising in for each request, so the place that the first answer led to is asked first, for as long as it holds.
"""

from __future__ import annotations

import contextlib
import dataclasses
import hashlib
import re
import sqlite3
import threading
import time

from server import config, episodeformat, outward

LET_GO = 30.0  # seconds a player takes nothing
WAITS = 15.0  # seconds after which it can lose its place to another one: longer than a piece of slow speech lasts
PATIENCE = 60.0  # seconds one that goes on waits for a place
LOOKS = 1.0  # how often that is looked at
TRIES, STEP = 5, 1_000_000  # the publisher fails so many times without that many bytes between them: the end
SLOW_SECONDS, SLOW_BYTES = 300.0, 100_000  # less than this in so many seconds of waiting: the end
AWAY = 3  # places for those outside, of the four there are (outward.EPISODE)
HEAD = 4096
LEAST = 12  # bytes that tell what a file is
FIRST = 10.0  # seconds for what is looked at before anything is passed on, and one last read (outward.SILENCE)
AGAIN = 10.0  # seconds one that could not be had is not asked for again
HOLDS = 6 * 3600.0  # seconds what is known of a file is kept, after its last use
KNOWN = 50


class Failed(Exception):
    """It cannot be played. `status`: what the player is answered."""

    def __init__(self, status: int):
        super().__init__(status)
        self.status = status


class Changed(Exception):
    """There is another file now."""


@dataclasses.dataclass(frozen=True)
class File:
    address: str  # the feed's
    at: str  # where it led: both may hold somebody's key
    size: int
    mark: str  # the publisher's own version, for the publisher only; "" when it gives none that can be relied on
    kind: str
    version: str  # ours
    sound: tuple[str, int, int] = episodeformat.NOTHING  # its codec, sample rate and bits, as far as its first bytes say


_lock = threading.Lock()
_known: dict[int, tuple[File, float]] = {}  # an episode's number -> what was found, when it was last used
_missed: dict[int, tuple[str, int, float]] = {}  # the number of one that could not be had -> its address, what was answered, until when that holds
_readers: set[Reader] = set()
_minds = False


def kind(head: bytes) -> str:
    """The type of a file by its first bytes; "" when it is none that is played."""
    if head[:4] == b"fLaC":
        return "audio/flac"
    if head[4:8] == b"ftyp":
        return "audio/mp4"
    if head[:4] == b"RIFF" and head[8:12] == b"WAVE":
        return "audio/wav"
    if head[:4] == b"FORM" and head[8:12] in (b"AIFF", b"AIFC"):
        return "audio/aiff"
    if head[:3] == b"ID3":
        return "audio/mpeg"
    if len(head) > 2 and head[0] == 0xFF and head[1] & 0xF6 == 0xF0:
        return "audio/aac"  # in ADTS
    if len(head) > 2 and head[0] == 0xFF and head[1] & 0xE6 == 0xE2 and head[2] >> 4 != 15 and head[2] & 12 != 12:  # layer 3, with a rate that exists
        return "audio/mpeg"
    return ""


def _part(address: str, start: int, end: int | None = None, mark: str = "", gently: bool = False) -> tuple[outward.Answer, int, int, str]:
    """(the answer, its last byte, the size of the whole, its version). An answer that is another part than was asked for is none."""
    asks = {"Range": f"bytes={start}-{'' if end is None else end}", "If-Range": mark or None}
    answer = outward.open(address, outward.EPISODE, asks) if gently else _with_room(lambda: outward.open(address, outward.EPISODE, asks))
    try:
        said = re.fullmatch(r"bytes ([0-9]{1,12})-([0-9]{1,12})/([0-9]{1,12})", (answer.headers.get("Content-Range") or "").strip())
        first, last, size = map(int, said.groups()) if said else (-1, -1, 0)
        if answer.status == 200 and mark:
            raise Changed  # the answer to an If-Range that is of another file
        if answer.status != 206 or first != start or not start <= last < size or end is not None and last > end:
            raise outward.Refused("answer")
        if size > outward.EPISODE.most:
            raise outward.Refused("big")
        tag = answer.headers.get("ETag") or ""  # not the date: some publishers say now, each time
        return answer, last, size, tag if re.fullmatch(r'"[\x21\x23-\x7e]{1,200}"', tag) else ""
    except BaseException:
        answer.close()
        raise


def _with_room(what, outside: bool = False):
    try:
        return what()
    except outward.Refused as e:
        if e.why != "busy" or not _make_room(outside):
            raise
        return what()


def _take(answer: outward.Answer, least: int) -> bytes:
    """So many bytes or some more, less only at the end. Not for ever: some publisher's drip would hold a place that nobody listens to."""
    got, until = b"", time.monotonic() + FIRST
    while len(got) < least and (piece := answer.read()):
        got += piece
        if len(got) < least and time.monotonic() > until:
            raise outward.Refused("slow")
    return got


def _look(number: int, address: str, before: File | None, gently: bool = False) -> File:
    answer, last, size, mark = _part(address, 0, HEAD - 1, gently=gently)
    with answer:
        head = _take(answer, last + 1)[: last + 1]
        what = kind(head)
        if not what:
            raise outward.Refused("answer")
        if before and before.address == address and before.size == size and before.mark != mark:
            mark = ""  # another one at each request, perhaps: the bytes tell (Reader._tail)
        version = hashlib.sha256(f"{number}\n{address}\n{mark}\n{size}\n".encode() + head).hexdigest()[:32]
        return File(address, answer.at, size, mark, what, version, episodeformat.of(head, what))


def file(number: int, address: str, anew: bool = False, gently: bool = False) -> File:
    """What an episode's file is, asked of its publisher when it is not known. Failed: it cannot be played now. `gently`: nobody plays it, so no
    paused player gives its place for it, and a play is not told that it failed."""
    if not config.METADATA_ONLINE:
        raise Failed(502)
    now = time.monotonic()
    with _lock:
        f, used = _known.get(number, (None, 0.0))
        if f and not anew and f.address == address and now - used < HOLDS:
            _known[number] = f, now
            return f
        missed, status, until = _missed.get(number, ("", 0, 0.0))
        if missed == address and now < until:
            raise Failed(status)
    try:
        f = _look(number, address, f, gently)
    except outward.Refused as e:
        status = {"busy": 503, "gone": 404}.get(e.why, 502)
        if e.why != "busy" and not gently:
            with _lock:
                for n in [n for n, m in _missed.items() if m[2] <= now]:
                    del _missed[n]
                _missed[number] = address, status, time.monotonic() + AGAIN
        raise Failed(status) from None
    with _lock:
        _known.pop(number, None)
        _known[number] = f, now
        while len(_known) > KNOWN:
            del _known[min(_known, key=lambda n: _known[n][1])]
    from server import podcasts  # it is asked there what a number is

    with contextlib.suppress(sqlite3.Error):
        podcasts.saw_file(number, f.size, *f.sound)
    return f


def known(number: int) -> File | None:
    """The file of an episode that was looked at, None when it was not, or long ago. Never asks."""
    with _lock:
        return _known.get(number, (None, 0.0))[0]


def known_kind(number: int) -> str:
    f = known(number)
    return f.kind if f else ""


class Reader:
    """The bytes `start` to `end` of a file, for one player. To be closed. Changed or Failed at once when they are not to be had."""

    def __init__(self, f: File, start: int, end: int, outside: bool = False):
        self.file, self.at, self.end, self.outside = f, start, end, outside
        self.holds = False  # a place at the publisher, or is about to
        self.ended = False  # by end_all
        self._address = f.at
        self._answer: outward.Answer | None = None
        self._until = start  # the end of the part that is open
        self._ready = b""  # come, and not given yet
        self._tail = b""  # the last that was given, when nothing else tells one version from another
        self._turn = threading.Lock()  # whoever holds it may touch _answer
        self._gives: float | None = None  # since when the player is given a piece
        self._tries, self._failed_at = 0, start
        self._waited, self._waited_from = 0.0, start
        self._part_from = start  # where the part that is open begins
        with _lock:
            _readers.add(self)
        try:
            self._open()
            if start == 0:  # each time: what is at an address can become something else
                self._ready = _take(self._answer, LEAST)
                if kind(self._ready) != f.kind:
                    raise Changed
            _mind()
        except outward.Refused as e:
            self.close()
            if e.why == "busy":
                raise Failed(503) from None
            raise Changed from None  # where it led may hold no longer: looked for anew from the feed's address
        except BaseException:
            self.close()
            raise

    def _open(self) -> None:
        """At `at`. Without a version of the publisher's, what comes has to begin with the end of what was there before."""
        back = len(self._tail)
        begin = self.at - back
        _with_room(self._enter, self.outside)
        try:
            answer, last, size, mark = _part(self._address, begin, max(self.end, LEAST - 1) if begin == 0 else self.end, self.file.mark)
        except BaseException:
            self.holds = False
            raise
        self._answer, self._part_from, self._until, self._address = answer, begin, last + 1, answer.at
        if size != self.file.size or self.file.mark and mark != self.file.mark:
            raise Changed
        if back:
            again = _take(self._answer, back)
            if again[:back] != self._tail:
                raise Changed
            self._ready = again[back:]

    def _enter(self) -> None:
        with _lock:
            if self.outside and sum(r.outside and r.holds for r in _readers) >= AWAY:
                raise outward.Refused("busy")
            self.holds = True

    def _hang_up(self) -> None:
        if self._answer:
            self._answer.close()
            self._answer = None
        self.holds = False

    def let_go(self, after: float) -> bool:
        """Hangs up at the publisher when the player has taken nothing for so long."""
        if not self._turn.acquire(blocking=False):
            return False
        try:
            if self._answer is None or self._gives is None or time.monotonic() - self._gives < after:
                return False
            self._hang_up()
            return True
        finally:
            self._turn.release()

    def _failed(self) -> bool:
        """The publisher did not send what it should. False: that is enough."""
        self._tries = 1 if self.at - self._failed_at >= STEP else self._tries + 1
        self._failed_at = self.at
        if self._tries > TRIES:
            return False
        if self._tries > 1:
            time.sleep(min(self._tries - 1, 3))
        return True

    def _next(self) -> bytes:
        """The next piece; b"": there is no more to be had."""
        with self._turn:
            self._gives = None
            patience = time.monotonic() + PATIENCE
            while not self.ended:
                piece, self._ready = self._ready, b""
                began = time.monotonic()
                try:
                    if not piece:
                        if self._answer is None:
                            self._open()
                        piece, self._ready = self._ready or self._answer.read(), b""
                except Changed:
                    return b""
                except outward.Refused as e:
                    if e.why == "busy":  # nobody's fault: a place will be free
                        if time.monotonic() > patience:
                            return b""
                        time.sleep(LOOKS)
                        continue
                    if e.why in ("gone", "answer") or self._tries > 1:
                        self._address = self.file.address  # where it led holds no longer: the feed's own address may lead elsewhere now
                self._waited += time.monotonic() - began
                piece = piece[: max(0, self._until - self.at)]
                if self._waited >= SLOW_SECONDS:
                    if self.at + len(piece) - self._waited_from < SLOW_BYTES:
                        return b""
                    self._waited, self._waited_from = 0.0, self.at
                if piece:
                    return piece
                whole_part = self._answer is not None and self.at == self._until and self.at - self._part_from >= outward.PIECE
                self._hang_up()
                if not whole_part and not self._failed():  # a publisher may send less at a time than it was asked for
                    return b""
            return b""

    def pieces(self):
        """Until the end, or until there is no more to be had: `at` then says how far it came."""
        while self.at <= self.end:
            piece = self._next()[: self.end - self.at + 1]
            if not piece:
                return
            self.at += len(piece)
            if not self.file.mark:
                self._tail = (self._tail + piece)[-HEAD:]
            self._gives = time.monotonic()
            yield piece

    def close(self) -> None:
        with _lock:
            _readers.discard(self)
        with self._turn:
            self._hang_up()

    def __enter__(self) -> Reader:
        return self

    def __exit__(self, *_) -> None:
        self.close()


def end_all() -> None:
    """Podcasts were turned off: nobody gets more of an episode. One that waits for its publisher now ends when that answers."""
    with _lock:
        readers = list(_readers)
    for r in readers:
        r.ended = True
        r.let_go(0)


def _make_room(outside: bool) -> bool:
    """All places are taken, or all of those for `outside`: those whose player takes nothing at the moment give theirs."""
    with _lock:
        readers = [r for r in _readers if r.outside or not outside]
    return any([r.let_go(WAITS) for r in readers])  # all of them, not the first one only


def _mind() -> None:
    """Looks after those that are paused, for as long as anybody listens."""
    global _minds

    def look():
        global _minds
        while True:
            time.sleep(LOOKS)
            with _lock:
                readers = list(_readers)
                if not readers:
                    _minds = False
                    return
            for r in readers:
                with contextlib.suppress(OSError):
                    r.let_go(LET_GO)

    with _lock:
        if _minds:
            return
        threading.Thread(target=look, daemon=True, name="podcast pauses").start()
        _minds = True
