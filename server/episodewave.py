"""
wax-player: the outline of an episode, for its seek bar, and its sound levels, for the VU meters
What plays comes only as fast as it is heard (server/podcastrelay.py), and an outline needs all of the sound. So the first time an episode
plays at home, the whole of it is fetched once more, into a file of ours. ffmpeg reads that file twice, for the outline and then for the levels
(server/episodelevels.py), and the file goes.

- The player asks for one (`want`), after WAITS seconds of an episode that somebody plays at home who follows it, never in private listening:
  the outline is seen by the others. A page that asks for the outline is given what is here, and starts nothing.
- Or a client at home that plays one by itself, as it tells how far it is (server/outbox.py): under the same rules, with the file that it gets here.
- Or server/episodeahead.py, for a new episode that nobody has played yet, by rules of its own (`ahead`): it gives way to any play, and leaves no
  trace that a play would have to wait for.
- One at a time. Whoever plays asks again with each look at the device, so the next one starts when there is room, and one that no longer plays is
  not fetched. DAY bytes in a day at most, and one that failed waits for AGAIN, also when the server starts anew meanwhile
  (less at first when it was the publisher that did not answer: `_rest`). One that an orderly
  stop has cut off, as for an update, waits for SOON only: nothing was wrong with it.
- It must be the file that plays, by its place and its size, whole: another one can have other advertising in it, and other lengths. A line that breaks
  is taken up where it broke (GO_ON), when the publisher can name the version it sends.
- It comes in by the one way out (server/outward.py). ffmpeg never gets an address. An MP3 or AAC file, or an MP4 with its index in front, is read
  for the outline while it comes (`_Meanwhile`), when the publisher says that it has the size of the one that plays: we hand its bytes on, and the fetch
  never waits for ffmpeg.
  The part so far is in memory, for the page of the person it is made for, at home. Kept is only what comes of a whole file, all of it handed on,
  with ffmpeg at a good end: else the whole file is measured. So is every other kind, one made ahead of time, and the levels of all. A stranger made it:
  ffmpeg is told what it is, by its first bytes, and may open nothing else, read no list of other files, and decode a few kinds of sound only. It has a small
  environment, an end to its time, and the lowest priority. Nothing it says is kept but POINTS numbers.
- The outline is kept before the levels are begun, and stays when they fail. One without levels, from before there were any or as they were
  pruned, is fetched for again under the same rules: `due` says from when on. What the file itself is to blame for is not tried again.
- The outline is in library.db under a hash of the feed and the episode's own key there: numbers can be given anew once a backup was put back.
"""

from __future__ import annotations

import atexit
import contextlib
import logging
import math
import os
import re
import shutil
import signal
import sqlite3
import subprocess
import tempfile
import threading
import time
from collections.abc import Callable, Iterator
from pathlib import Path
from typing import IO

from server import config, database, episodeformat, episodelevels, meters, outward, podcastrelay, podcasts, profiles, waveform

log = logging.getLogger("wax-player")

WAITS = 30.0  # seconds an episode has played: who looks for one through twenty of them fetches none
AGAIN = 86_400.0  # seconds before one that failed is tried again
FIRST_REST = 3600.0  # the same the first time that a publisher did not answer: see `_rest`
AHEAD_KINDS = ("audio/mpeg", "audio/aac", "audio/mp4")  # what a file may be that comes without anybody having asked for it
MEMORY = 100_000_000  # bytes, the largest piece that ffmpeg may ask for at once
SOON = 600.0  # when it was us who had no room
DAY = 3_000_000_000  # bytes in 24 hours
PACE = 500_000  # bytes a second at most: what plays comes over the same line. The largest then takes 20 minutes
SPARE = 3  # the disk has room for so many of them
LOOKS = 16_000_000  # bytes between two looks at the disk
SLICE = 0.5  # seconds of sound that ffmpeg measures at once
MOST_SECONDS = 900.0  # for ffmpeg, each time
AFTER = 180.0  # for one that reads as the file comes, from the last piece on
LINES = 400  # bytes of ffmpeg's words for a frame of the levels, about twice what they are
ENDED = (255, -signal.SIGTERM, -signal.SIGINT, -signal.SIGKILL)  # how ffmpeg ends when somebody else ends it: the system at a stop, or for want of memory
SEEN = 5.0  # seconds that a page's look is good for
FORMATS = {"audio/mpeg": "mp3", "audio/aac": "aac", "audio/mp4": "mov", "audio/flac": "flac", "audio/wav": "wav", "audio/aiff": "aiff"}
GO_ON = (2.0, 5.0, 15.0, 30.0, 60.0)  # seconds after a line that broke, until the rest is asked for: again from the first once LOOKS more came
LONG = 3600.0  # seconds for all of a file, with its breaks: one that crawls must not hold the place of the others
STEPS = 40  # so often a page is told that there is more of one that comes
SHORT = 600.0  # seconds: read as it comes, a file is said to be up to a SLICE longer (what its encoder added at the end). There it counts
COMING = ("mp3", "aac", "mov")  # what can be read from its beginning on, before the end is here. An MP4 only with its index in front: `_index_first`
LOUD = -14.0  # dB: the loudest place of one that is not all here yet, at least. Few talk louder, and the part then keeps its heights
CODECS = "mp3float,mp3,aac,alac,flac,pcm_u8,pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le,pcm_s8,pcm_s16be,pcm_s24be,pcm_s32be"


class _No(Exception):
    """There is no outline to be had now. `again`: seconds until it is worth another try."""

    def __init__(self, why: str, again: float = AGAIN):
        super().__init__(why)
        self.again = again


class _Refused(_No):
    """The publisher was not to be had, or hung up. Perhaps in an hour: `_rest`."""


class _Job:
    def __init__(self, number: int, key: str = "", ahead: bool = False, who: str = ""):
        self.number, self.key, self.stopped, self.process = number, key, False, None
        self.who = who  # plays it
        self.ahead = ahead  # nobody plays it
        self.ends = False  # its work is done, or went wrong: only words are written now
        self.over = threading.Event()
        self.size = 0  # bytes of the file that is fetched
        self.part: list[float] = []  # the levels of its slices so far, while it comes
        self.was, self.got = "", 0  # what became of it (episodeahead.py), and the bytes that came

    def wait(self, again: float) -> float:
        """Seconds until it is worth another try. One that was begun ahead of time: a play need not wait, and nobody else tries by this."""
        return 0.0 if self.ahead else again


_turn = threading.Lock()
_job: _Job | None = None
_refused: dict[str, int] = {}  # how often its publisher did not answer, one time after the other
_done: dict[int, float] = {}  # a number that needs nothing now -> until when (time.monotonic)
_why: dict[int, str] = {}  # of those that went wrong last, in our words
_fetched: list[tuple[float, int]] = []  # when, and how many bytes
_seen: dict[tuple, tuple[float, dict]] = {}  # what `words` said last, and until when: every page asks each second


can = True  # there is an ffmpeg (server/start.py)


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


def levels(number: int, mine: bool) -> dict | None:
    """As meters.get gives a track's, when they are here. `mine`: only for who follows the podcast."""
    if not config.WAVEFORM or not podcasts.ready():
        return None
    if mine:
        try:
            podcasts.episode(number)
        except podcasts.NotHere:
            return None
    key = _key(number)
    points, duration, _, fits = _row(number, key)
    return episodelevels.get(key, _size(key), duration) if points and fits else None


def coming(number: int, who: str) -> list[float]:
    """The levels so far of an outline that is on its way, [] when there is none to be had. Only for whom it is made: a line that
    grows tells that somebody listens now."""
    job = _job  # looked at once: it may end, or another one begin, at any moment
    part = job.part[:] if job else []
    mine = job and job.number == number and not job.stopped and job.who == who and not profiles.setting("incognito", who)
    plays = podcastrelay.known(number)  # another file than the one that plays by now: its bars would stand in the wrong places
    fits = mine and (not plays or plays.size == job.size)
    return part if fits and config.WAVEFORM and podcasts.ready() and podcasts.follows(number, who) else []


def step(number: int, who: str, duration: float) -> int:
    """How far the part has come, from 1 to STEPS, 0 when there is none: with the state of what plays, so that nobody asks before there is more."""
    if not (levels := coming(number, who)):
        return 0
    until = len(levels) * SLICE
    return min(STEPS, 1 + int(STEPS * until / max(duration, until, 1.0)))


def part(number: int, who: str) -> dict | None:
    """What there is of an outline that is being made: `points` for the seconds up to `until`, evenly. For home only."""
    if not (levels := coming(number, who)):
        return None
    n = min(len(levels), waveform.POINTS)
    return {"until": len(levels) * SLICE, "points": waveform.levels(_shared_out(levels, n), n, LOUD)}


def _size(key: str) -> int:
    rows = database.query("SELECT size FROM podcast_outlines WHERE key = ?", (key,))
    return rows[0]["size"] if rows else 0


def all_there(number: int, key: str) -> bool:
    """Nothing is left to be made: the outline is here, and the levels too, or there will never be any."""
    points, duration, _, fits = _row(number, key)
    return bool(points and fits) and (duration > episodelevels.LONGEST or episodelevels.known(key, _size(key)) is not None)


def words(number: int, who: str, duration: float, outside: bool, quiet: bool) -> dict:
    """For a page that shows the meters: whether the levels are here, and whether they are to come while this plays, queued by `who`. It never says
    why they do not come: the publisher, the disk, `quiet` (private listening), or that nobody follows it."""
    asked = number, who, outside, quiet, profiles.current() == who, duration > episodelevels.LONGEST
    until, said = _seen.get(asked, (0.0, {}))
    now = time.monotonic()
    if now < until:
        return said
    if len(_seen) > 100:
        _seen.clear()
    grows = not outside and not quiet and asked[-2]
    said = {"waveform_part": step(number, who, duration) if grows else 0, "meters": False, "meters_coming": False}
    if config.WAVEFORM and podcasts.ready() and (mine := podcasts.follows(number, who) or not outside):
        key = _key(number)
        points, _, due, fits = _row(number, key)
        said["meters"] = bool(mine and points and fits and episodelevels.known(key, _size(key)))
        if can and not (said["meters"] or outside or quiet or asked[-1]) and podcasts.follows(number, who):
            job = _job
            said["meters_coming"] = bool(job and job.number == number and not job.stopped) or not (
                _done.get(number, 0.0) > now or time.time() < due <= time.time() + AGAIN or _left_today() <= 0 or all_there(number, key)
            )
    _seen[asked] = now + SEEN, said
    return said


def want(number: int, who: str) -> None:
    """An episode plays at home for this profile, who is not in private. Never waits: the player's lock is held."""
    global _job
    if (job := _job) and job.ahead and podcasts.follows(number, who) and not take_over(number):
        give_way()  # for this one, at the next look
    if not can or not config.WAVEFORM or _job or _done.get(number, 0.0) > time.monotonic() or not podcasts.ready() or not podcasts.follows(number, who):
        return
    key = _key(number)
    due = _row(number, key)[2]
    if all_there(number, key) or time.time() < due <= time.time() + AGAIN:  # further off: the clock was set back
        _done[number] = time.monotonic() + SOON
        return
    with _turn:
        if _job:
            return
        _job = job = _Job(number, key, who=who)
    try:
        threading.Thread(target=_make, args=(job, key), name="episode outline", daemon=True).start()
    except RuntimeError:  # no thread to be had
        _job = None


def waits(key: str, now: float) -> bool:
    """It is not to be tried now, by what a play of it wrote down: all is there, or it went wrong a while ago."""
    rows = database.query("SELECT due FROM podcast_outlines WHERE key = ?", (key,))
    return bool(rows) and now < rows[0]["due"] <= now + AGAIN


def at_work() -> bool:
    return _job is not None


def ahead(number: int, key: str) -> _Job | None:
    """Make those of an episode that nobody plays. For server/episodeahead.py, which has asked what the file is. None: another one is being made."""
    global _job
    with _turn:
        if _job:
            return None
        _job = job = _Job(number, key, ahead=True)
    try:
        threading.Thread(target=_make, args=(job, key), name="episode outline", daemon=True).start()
    except RuntimeError:
        _job = None
        return None
    return job


def take_over(number: int) -> bool:
    """Somebody plays the one that is being made ahead of time: it goes on, for them."""
    with _turn:
        if _job and _job.ahead and _job.number == number and not _job.stopped and not _job.ends:
            _job.ahead, key = False, _job.key
        else:
            return False
    _done[number] = time.monotonic() + AGAIN  # from here on as for any play: written down before anything can go wrong
    _later(key, AGAIN)
    return True


def _say_why(number: int, words: str) -> None:
    _why.pop(number, None)
    _why[number] = words  # ours, never the publisher's
    while len(_why) > 50:
        _why.pop(next(iter(_why)))


def working() -> dict:
    """What is being made now, for who looks for a fault (server/debugmcp.py)."""
    job = _job
    if not job:
        return {"running": False}
    return {
        "running": True,
        "number": job.number,
        "ahead_of_time": job.ahead,
        "megabytes": round(job.got / 1e6, 1),
        "of": round(job.size / 1e6, 1),
        "seconds_of_sound_read": len(job.part) * SLICE,
    }


def about(number: int) -> dict:
    """Where the waveform of an episode stands, and why: for the same."""
    key = _key(number)
    points, _, due, fits = _row(number, key)
    job = _job if _job and _job.number == number else None
    wait = max(0.0, due - time.time()) if 0 < due <= time.time() + AGAIN else 0.0
    return {
        "there": bool(points and fits),
        "of_another_file": bool(points and not fits),
        "levels_there": bool(points and fits and episodelevels.known(key, _size(key))),
        "being_made": working() if job else None,
        "last_trouble": _why.get(number, ""),
        "next_try_in_seconds": round(max(wait, _done.get(number, 0.0) - time.monotonic())) if not (points and fits) and (wait or number in _done) else 0,
        "turned_off": not (can and config.WAVEFORM),
        "megabytes_left_today": round(_left_today() / 1e6),
    }


def give_way() -> None:
    """One that nobody plays ends at once."""
    with _turn:
        if not _job or not _job.ahead:
            return
        _job.stopped, p = True, _job.process
        if p:
            p.kill()


def _saw(number: int, size: int, sound: episodeformat.Sound, seconds: float = 0.0) -> None:
    """The whole file was here."""
    with contextlib.suppress(sqlite3.Error):
        if (plays := podcastrelay.known(number)) is None or plays.size == size:  # else another one plays by now
            podcasts.saw_file(number, size, sound, seconds, whole=True)


def saw(number: int) -> None:
    """Somebody listened to it, not in private: what its file is may be remembered (episodeformat.py)."""
    if plays := podcastrelay.known(number):
        _, seconds, _, fits = _row(number, _key(number))
        podcasts.saw_file(number, plays.size, plays.sound, seconds if fits else 0.0)


def fits(number: int, key: str) -> bool:
    """What is kept is of the file that plays."""
    return _row(number, key)[3]


def _make(job: _Job, key: str) -> None:
    global _job
    again, began_ahead = AGAIN, job.ahead
    try:
        # Written down before anything is fetched: whatever happens now, also to this server, it is asked for again a day later at the earliest
        _done[job.number] = time.monotonic() + job.wait(AGAIN)
        with database.lock():  # a stop is before this line, or its `_sooner` after it
            points, _, _, fits = _row(job.number, key)
            if points and fits:  # only the levels are missing: what is here stays, whatever happens
                _later(key, job.wait(SOON if job.stopped else AGAIN))
            else:
                _keep(key, 0.0, None, job.wait(SOON if job.stopped else AGAIN), 0)
        try:
            plays = podcastrelay.known(job.number)
            if not plays:  # a client plays a copy of its own, or the server started anew meanwhile
                try:
                    plays = podcastrelay.file(job.number, podcasts.address(job.number, mine=False), gently=True)
                except podcastrelay.Failed as e:
                    raise (_No if e.status == 503 else _Refused)("nobody knows its file", SOON if e.status == 503 else AGAIN) from None
                except podcasts.NotHere:
                    raise _No("nobody knows its file", SOON) from None
            job.size = plays.size
            log.info("an episode is fetched for its waveform%s (%d MB)", " ahead of time" if job.ahead else "", round(plays.size / 1e6))
            try:
                _outline(job, plays, key)
            finally:
                with _turn:
                    job.ends = True
            _done[job.number] = time.monotonic() + job.wait(SOON)
            job.was = "ready"
            _refused.pop(key, None)
            _why.pop(job.number, None)
        except _No as e:
            again = e.again
            job.was = "cut" if job.stopped else "later" if e.again < AGAIN else "failed"  # later: it was us who had no room
            log.info("an episode gets no waveform or meters: %s", e)
            _say_why(job.number, str(e))
            if job.was == "failed" and isinstance(e, _Refused) and not job.ahead:
                again = _rest(key)
        if job.was != "ready" and (again < AGAIN or began_ahead):
            _later(key, job.wait(again))
            _done[job.number] = time.monotonic() + job.wait(min(again, SOON))
    except Exception as e:  # noqa: BLE001 - never its words: they may hold the address
        log.warning("an episode gets no waveform or meters: %s", e.__class__.__name__)
    finally:
        with _turn:
            _job = None
        _seen.clear()
        job.over.set()


def _rest(key: str) -> float:
    """Seconds until a publisher that did not answer is asked again for this one: an hour, then four, sixteen, and then a day. Who plays it again
    the same evening need not wait for the next one."""
    n = _refused.pop(key, 0)
    _refused[key] = n + 1
    for old in list(_refused)[:-50]:
        _refused.pop(old, None)
    return min(AGAIN, FIRST_REST * 4**n)


def _later(key: str, again: float) -> None:
    """When it is tried again."""
    with database.lock():
        c = database.conn()
        c.execute("UPDATE podcast_outlines SET due = ? WHERE key = ?", (time.time() + again, key))
        c.commit()
    _seen.clear()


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
    _seen.clear()


def _outline(job: _Job, plays: podcastrelay.File, key: str) -> None:
    """Fetch the file, and keep what is missing of the two."""
    if not podcasts.ready():
        raise _No("stopped", SOON)
    where = folder()
    where.mkdir(mode=0o700, parents=True, exist_ok=True)
    fd, name = tempfile.mkstemp(dir=where)  # for the server's user only
    points, _, _, fits = _row(job.number, key)
    meanwhile = None if job.ahead or points and fits else _Meanwhile(job, Path(name), plays.size)
    try:
        with os.fdopen(fd, "wb") as out:
            try:
                kind = _fetch(job, plays.at, plays.size, out, meanwhile)  # where the one that plays comes from
            except _Refused:
                if plays.at == plays.address or out.tell():
                    raise
                kind = _fetch(job, plays.address, plays.size, out, meanwhile)  # that place held for a while only
        with Path(name).open("rb") as f:
            sound = episodeformat.of_file(f, kind)
        _saw(job.number, plays.size, sound)
        points, seconds, _, fits = _row(job.number, key)
        if not (points and fits):
            seconds, points = (meanwhile and meanwhile.all_of_it()) or _measure(job, Path(name), kind)
            with database.lock():  # as in `_make`. The levels are to come: a server that ends now does not fetch it at each start
                _keep(key, seconds, points, job.wait(SOON if job.stopped else AGAIN), plays.size)
            job.part = []  # all of it is there
            log.info("an episode has its waveform")
        _saw(job.number, plays.size, sound, seconds)
        if seconds > episodelevels.LONGEST:
            return
        episodelevels.keep(key, plays.size, _levels(job, Path(name), kind))
        log.info("an episode has its meters" if episodelevels.known(key, plays.size) else "an episode gets no meters: its sound could not be read")
    finally:
        if meanwhile:
            meanwhile.end()
        with contextlib.suppress(OSError):
            os.unlink(name)


def _left_today() -> int:
    now = time.monotonic()
    return DAY - sum(size for at, size in tuple(_fetched) if now - at < 86_400)


def _fetch(job: _Job, address: str, size: int, out, meanwhile: _Meanwhile | None = None) -> str:
    """The whole file, the one of that size, and what it is."""
    if _left_today() <= 0:
        raise _No("enough was fetched today", SOON)
    got, looked, head, kind, fails, failed_at, mark = 0, -LOOKS, b"", "", 0, 0, ""
    ends = time.monotonic() + LONG
    try:
        while True:
            try:
                with outward.open(address, outward.SOUND, {"Range": f"bytes={got}-", "If-Range": mark} if got else None) as answer:
                    said = answer.headers.get("Content-Length") or ""
                    if (
                        answer.status != (206 if got else 200)
                        or got
                        and (answer.headers.get("Content-Range") or "").strip() != f"bytes {got}-{size - 1}/{size}"
                    ):
                        raise _No("the publisher sent something else")
                    if not got and said and said != str(size):
                        raise _No("it is another file than the one that plays")
                    if size > _left_today():
                        raise _No("enough was fetched today", SOON)
                    mark = mark or _mark(answer.headers)
                    began, before = time.monotonic(), got
                    while piece := answer.read():
                        if job.stopped:
                            raise _No("stopped", SOON)
                        if time.monotonic() > ends:
                            raise _No("it took too long")
                        got += len(piece)
                        job.got = got
                        if got > size:
                            break
                        if not kind:
                            head += piece
                            kind = podcastrelay.kind(head)
                            if not kind and len(head) >= podcastrelay.LEAST:
                                raise _No("it is no sound that is known")
                            if kind and job.ahead and kind not in AHEAD_KINDS:
                                raise _No("it is no kind that is fetched ahead of time")
                        if got - looked >= LOOKS:
                            looked = got
                            if shutil.disk_usage(folder()).free + got < SPARE * size:
                                raise _No("the disk is too full", SOON)
                        out.write(piece)
                        if meanwhile and kind and said:
                            out.flush()
                            meanwhile.begin(kind)
                        time.sleep(max(0.0, min(1.0, (got - before) / PACE - (time.monotonic() - began))))
                break
            except outward.Refused as e:
                if got - failed_at >= LOOKS:
                    fails = 0  # much came since the last time
                if not got or not mark or e.why not in ("broken", "slow", "nothing") or fails >= len(GO_ON) or time.monotonic() + GO_ON[fails] > ends:
                    raise
                log.info("an episode broke off at %d of %d MB, going on", round(got / 1e6), round(size / 1e6))
                _pause(job, GO_ON[fails])
                fails, failed_at = fails + 1, got
    except outward.Refused as e:
        raise _Refused(e.why, SOON if e.why == "busy" else AGAIN) from None
    finally:
        now = time.monotonic()
        _fetched[:] = [*(f for f in _fetched if now - f[0] < 86_400), (now, got)]  # one at a time: nobody else writes it
    if got != size:  # also one that was cut off, by a publisher that says no length
        raise _No("it is another file than the one that plays")
    if not kind:
        raise _No("it is no sound that is known")
    return kind


def _mark(headers) -> str:
    """What names this very version of the file, so that the rest of it is asked for and never that of another one. "": nothing does."""
    tag = (headers.get("ETag") or "").strip()
    mark = tag if tag.startswith('"') else (headers.get("Last-Modified") or "").strip()
    return mark if re.fullmatch(r"[\x20-\x7e]{1,200}", mark) else ""  # their word, and we send it back


def _pause(job: _Job, seconds: float) -> None:
    until = time.monotonic() + seconds
    while (left := until - time.monotonic()) > 0 and not job.stopped:
        time.sleep(min(0.5, left))
    if job.stopped:
        raise _No("stopped", SOON)


def _command(path: Path | None, kind: str) -> list[str]:
    return _ffmpeg(
        path,
        kind,
        podcasts.LONGEST,
        f"aformat=channel_layouts=mono,aresample={waveform.RATE},asetnsamples=n={int(waveform.RATE * SLICE)}:p=0,"
        "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:key=lavfi.astats.Overall.RMS_level:file=-"
        + ("" if path else ":direct=1"),  # said at once
    )


def _levels_command(path: Path, kind: str) -> list[str]:
    return _ffmpeg(path, kind, episodelevels.LONGEST, meters.graph())


def _ffmpeg(path: Path | None, kind: str, most: float, graph: str) -> list[str]:
    """`path`: None for bytes that we hand to it."""
    form = FORMATS[kind]
    return [
        *(config.FFMPEG, "-v", "quiet", "-nostats", "-nostdin", "-threads", "1", "-filter_threads", "1", "-max_alloc", str(MEMORY)),
        *("-protocol_whitelist", "file" if path else "pipe", "-format_whitelist", form, "-codec_whitelist", CODECS),
        *(("-enable_drefs", "0") if form == "mov" else ()),  # a part of it in another file
        *("-f", form, "-i", f"file:{path}" if path else "pipe:0", "-map", "0:a:0", "-vn", "-sn", "-dn", "-t", str(int(most)), "-af", graph, "-f", "null", "-"),
    ]


def _read(job: _Job, command: list[str], take: Callable[[IO[bytes]], bool], meanwhile: _Meanwhile | None = None) -> bool:
    """Run ffmpeg and give `take` what it says. Whether all went well: it ended by itself, and `take` found nothing wrong. `meanwhile` hands it the file."""
    with _turn:
        if job.stopped or meanwhile and meanwhile.over:
            raise _No("stopped", SOON)
        job.process = p = subprocess.Popen(  # nosec B603 - our own words, and a name of ours
            command,
            stdin=subprocess.PIPE if meanwhile else subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            env={"PATH": os.environ.get("PATH", os.defpath)},
        )
    with contextlib.suppress(OSError, AttributeError):
        os.setpriority(os.PRIO_PROCESS, p.pid, 19)
    long = threading.Event()
    late = threading.Timer(MOST_SECONDS + (LONG if meanwhile else 0), lambda: (long.set(), p.kill()))
    late.daemon = True
    late.start()
    well = False
    try:
        if meanwhile:
            threading.Thread(target=meanwhile.feed, args=(p.stdin,), name="episode outline, its bytes", daemon=True).start()
        well = take(p.stdout)
    finally:
        late.cancel()
        if not well:
            p.kill()
        p.stdout.close()
        code = p.wait()
        with _turn:
            if job.process is p:
                job.process = None
    if job.stopped:
        raise _No("stopped", SOON)
    if well and code in ENDED and not long.is_set():  # it says nothing about the file. Only a day later, should a file do it after all
        raise _No("ffmpeg was told to end")
    return well and code == 0


def _into(levels: list[float]) -> Callable[[IO[bytes]], bool]:
    def take(said: IO[bytes]) -> bool:
        most = int(podcasts.LONGEST / SLICE) + 2
        while len(levels) < most and (line := said.readline(1000)):
            if b"RMS_level=" in line:
                levels.append(_db(line.rpartition(b"=")[2]))
        return len(levels) < most

    return take


def _whole(levels: list[float]) -> tuple[float, bytes]:
    return len(levels) * SLICE, bytes(waveform.levels(_shared_out(levels)))


def _measure(job: _Job, path: Path, kind: str) -> tuple[float, bytes]:
    levels: list[float] = []
    if not _read(job, _command(path, kind), _into(levels)) or not levels or max(levels) == -math.inf:
        raise _No("its sound could not be read")
    return _whole(levels)


def _index_first(path: Path) -> bool | None:
    """Whether the index of this MP4 stands before its sound, as in one made to be played from a line. None: too little of it is here to say."""
    with path.open("rb") as f:
        for _ in range(10):  # a few parts stand before it, each with its length
            at, head = f.tell(), f.read(8)
            if len(head) < 8:
                return None
            size, name = int.from_bytes(head[:4]), head[4:]
            if name in (b"moov", b"mdat"):
                return name == b"moov"
            if not 8 <= size <= outward.PIECE:
                return False
            f.seek(at + size)
    return False


class _Meanwhile:
    """Reads the outline of a file that is still coming. Whatever goes wrong here, the whole file is read afterwards as if this had not been."""

    def __init__(self, job: _Job, path: Path, size: int):
        self._job, self._path, self._size = job, path, size
        self.over = False  # nobody waits for it any more: it starts nothing
        self._given = 0  # bytes that ffmpeg took
        self._here = threading.Event()  # all of the file, or no more of it
        self._well = self._never = False
        self._reads: threading.Thread | None = None

    def begin(self, kind: str) -> None:
        if self._reads or self._never or FORMATS[kind] not in COMING:
            return
        if FORMATS[kind] == "mov" and not (first := _index_first(self._path)):
            self._never = first is False
            return
        self._reads = threading.Thread(target=self._run, args=(kind,), name="episode outline, as it comes", daemon=True)
        try:
            self._reads.start()
        except RuntimeError:
            self._reads = None

    def _run(self, kind: str) -> None:
        with contextlib.suppress(_No, OSError, ValueError, RuntimeError):  # the last: no thread to be had
            self._well = _read(self._job, _command(None, kind), _into(self._job.part), self)

    def feed(self, to: IO[bytes]) -> None:
        with contextlib.suppress(OSError, ValueError), to, self._path.open("rb") as f:  # ffmpeg may be gone
            while True:
                last = self._here.is_set()  # before the look: what came until then is read
                if piece := f.read(outward.PIECE):
                    to.write(piece)
                    to.flush()
                    self._given += len(piece)
                elif last:
                    return
                else:
                    self._here.wait(0.2)

    def all_of_it(self) -> tuple[float, bytes] | None:
        """The file is whole: its length and points, None when it has to be read anew."""
        self._here.set()
        if not self._reads:
            return None
        self._reads.join(AFTER)
        if self._reads.is_alive():
            self.end()
            return None
        levels = self._job.part
        if self._job.stopped:
            raise _No("stopped", SOON)
        if len(levels) * SLICE < SHORT:
            return None
        # a pipe that closed too early looks to ffmpeg like a good end
        return _whole(levels) if self._well and self._given == self._size and levels and max(levels) > -math.inf else None

    def end(self) -> None:
        """Nothing is left running, before the file goes."""
        if self._reads and self._reads.is_alive():
            with _turn:
                self.over = True
                if p := self._job.process:
                    p.kill()
            self._here.set()
            self._reads.join(5)


def _levels(job: _Job, path: Path, kind: str) -> bytes:
    """4 bytes a frame. Empty: there are none to be had from this file, whatever is wrong with it. _No: we were stopped."""
    out = bytearray()

    def lines(said: IO[bytes]) -> Iterator[str]:
        left, begins = (episodelevels.MOST // 4 + 2) * LINES, True
        while left > 0 and (line := said.readline(1000)):
            left -= len(line)
            if begins:  # a line of a stranger's words can be longer than that: what comes after is no line of its own
                yield line.decode("ascii", "replace").rstrip("\r\n")
            begins = line.endswith(b"\n")
        if left <= 0:
            raise ValueError

    def take(said: IO[bytes]) -> bool:
        for four in meters.frames(lines(said)):
            out.extend(four)
            if len(out) > episodelevels.MOST + 4 * meters.RATE:
                return False
        return True

    try:
        well = _read(job, _levels_command(path, kind), take)
    except (ValueError, ArithmeticError):  # in what it said
        well = False
        if job.stopped:
            raise _No("stopped", SOON) from None
    return bytes(out[: episodelevels.MOST]) if well and any(out) else b""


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
        _sooner(job)
    if p:
        with contextlib.suppress(subprocess.TimeoutExpired):
            p.wait(2)


def _sooner(job: _Job) -> None:
    """The server may be gone before the thread can write it."""
    if not database._lock.acquire(timeout=2):  # a stop does not wait for a scan
        return
    try:
        with database.lock():
            _later(job.key, job.wait(SOON))
    finally:
        database._lock.release()


def clean() -> None:
    """At the start: files that a stop has left. And the outlines of a version that knew no levels: these are fetched when they play again.
    Whatever goes wrong, the server starts: a full disk must not stop the music for this."""
    try:
        if not episodelevels.folder().is_dir():
            with database.lock():
                c = database.conn()
                try:
                    c.execute("UPDATE podcast_outlines SET due = 0 WHERE points IS NOT NULL")
                    c.commit()
                except sqlite3.Error:
                    c.rollback()
                    raise
        episodelevels.clean()  # makes the folder last: until it is there, the next start does this again
    except (OSError, sqlite3.Error) as e:
        log.warning("the levels of episodes could not be looked after: %s", e.__class__.__name__)
    for f in folder().glob("*") if folder().is_dir() else ():
        with contextlib.suppress(OSError):
            f.unlink()


atexit.register(stop)
