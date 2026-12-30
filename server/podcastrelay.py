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
- Two files are never put together: with another size or version the answer is cut short, and the player asks anew. Publishers may put other
  advertising in for each request, so the place that the first answer led to is asked first, for as long as it holds.
"""

from __future__ import annotations

import contextlib
import dataclasses
import hashlib
import re
import threading
import time

from server import config, outward

LET_GO = 30.0  # seconds a player takes nothing
WAITS = 5.0  # seconds after which it can lose its place to another one
LOOKS = 1.0  # how often that is looked at
TRIES, STEP = 5, 1_000_000  # the publisher fails so many times without that many bytes between them: the end
SLOW_SECONDS, SLOW_BYTES = 300.0, 100_000  # less than this in so many seconds of waiting: the end
AWAY = 3  # places for those outside, of the four there are (outward.EPISODE)
HEAD = 4096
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


_lock = threading.Lock()
_known: dict[int, tuple[File, float]] = {}  # an episode's number -> what was found, when it was last used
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


def _part(address: str, start: int, end: int | None = None, mark: str = "") -> tuple[outward.Answer, int, int, str]:
    """(the answer, its last byte, the size of the whole, its version). An answer that is another part than was asked for is none."""
    asks = {"Range": f"bytes={start}-{'' if end is None else end}", "If-Range": mark or None}
    try:
        answer = outward.open(address, outward.EPISODE, asks)
    except outward.Refused as e:
        if e.why != "busy" or not _make_room():
            raise
        answer = outward.open(address, outward.EPISODE, asks)
    try:
        said = re.fullmatch(r"bytes ([0-9]{1,12})-([0-9]{1,12})/([0-9]{1,12})", (answer.headers.get("Content-Range") or "").strip())
        first, last, size = map(int, said.groups()) if said else (-1, -1, 0)
        if answer.status == 200 and mark:
            raise Changed  # the answer to an If-Range that is of another file
        if answer.status != 206 or first != start or not start <= last < size or end is not None and last > end:
            raise outward.Refused("answer")
        if size > outward.EPISODE.most:
            raise outward.Refused("big")
        tag = answer.headers.get("ETag") or ""
        return answer, last, size, tag if re.fullmatch(r'"[\x21\x23-\x7e]{1,200}"', tag) else ""
    except BaseException:
        answer.close()
        raise


def _look(number: int, address: str) -> File:
    answer, last, size, mark = _part(address, 0, HEAD - 1)
    with answer:
        head = b""
        while len(head) <= last and (piece := answer.read()):
            head += piece
        what = kind(head)
        if not what:
            raise outward.Refused("answer")
        version = hashlib.sha256(f"{number}\n{mark}\n{size}".encode()).hexdigest()[:32]
        return File(address, answer.at, size, mark, what, version)


def file(number: int, address: str, anew: bool = False) -> File:
    """What an episode's file is, asked of its publisher when it is not known. Failed: it cannot be played now."""
    if not config.METADATA_ONLINE:
        raise Failed(502)
    now = time.monotonic()
    with _lock:
        f, used = _known.get(number, (None, 0.0))
        if f and not anew and f.address == address and now - used < HOLDS:
            _known[number] = f, now
            return f
    try:
        f = _look(number, address)
    except outward.Refused as e:
        raise Failed({"busy": 503, "gone": 404}.get(e.why, 502)) from None
    with _lock:
        _known.pop(number, None)
        _known[number] = f, now
        while len(_known) > KNOWN:
            del _known[min(_known, key=lambda n: _known[n][1])]
    return f


class Reader:
    """The bytes `start` to `end` of a file, for one player. To be closed. Changed or Failed at once when they are not to be had."""

    def __init__(self, f: File, start: int, end: int, outside: bool = False):
        self.file, self.at, self.end, self.outside = f, start, end, outside
        self._answer: outward.Answer | None = None
        self._turn = threading.Lock()  # whoever holds it may touch _answer
        self._gives: float | None = None  # since when the player is given a piece
        self._tries, self._failed_at = 0, start
        self._waited, self._waited_from = 0.0, start
        self._first = b""
        with _lock:
            if outside and sum(r.outside for r in _readers) >= AWAY:
                raise Failed(503)
            _readers.add(self)
        try:
            self._open()
            if start == 0:  # each time: what is at an address can become something else
                while len(self._first) < 12 and (piece := self._answer.read()):
                    self._first += piece
                if kind(self._first) != f.kind:
                    raise Changed
        except outward.Refused as e:
            self.close()
            if e.why == "busy":
                raise Failed(503) from None
            raise Changed from None  # where it led may hold no longer: looked for anew from the feed's address
        except BaseException:
            self.close()
            raise
        _mind()

    def _open(self) -> None:
        answer, _, size, mark = _part(self.file.at, self.at, self.end, self.file.mark)
        if size != self.file.size or mark != self.file.mark:
            answer.close()
            raise Changed
        self._answer = answer

    def _hang_up(self) -> None:
        if self._answer:
            self._answer.close()
            self._answer = None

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
        self._hang_up()
        self._tries = 1 if self.at - self._failed_at >= STEP else self._tries + 1
        self._failed_at = self.at
        return self._tries <= TRIES

    def _next(self) -> bytes:
        """The next piece; b"": there is no more to be had."""
        with self._turn:
            self._gives = None
            if self._first:
                piece, self._first = self._first, b""
                return piece
            while True:
                began, piece = time.monotonic(), b""
                try:
                    if self._answer is None:
                        if self._tries > 1:
                            time.sleep(min(self._tries - 1, 3))
                        self._open()
                    piece = self._answer.read()
                except Changed:
                    return b""
                except outward.Refused:
                    pass
                self._waited += time.monotonic() - began
                if self._waited >= SLOW_SECONDS:
                    if self.at + len(piece) - self._waited_from < SLOW_BYTES:
                        return b""
                    self._waited, self._waited_from = 0.0, self.at
                if piece:
                    return piece
                if not self._failed():
                    return b""

    def pieces(self):
        """Until the end, or until there is no more to be had: `at` then says how far it came."""
        while self.at <= self.end:
            piece = self._next()[: self.end - self.at + 1]
            if not piece:
                return
            self.at += len(piece)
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


def _make_room() -> bool:
    """All places are taken: those whose player takes nothing at the moment give theirs."""
    with _lock:
        readers = list(_readers)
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
        _minds = True
    threading.Thread(target=look, daemon=True, name="podcast pauses").start()
