"""
wax-player: the waveform and the levels of a new episode, made before anybody plays it
Else they come some minutes after its first play (server/episodewave.py, which does the work here too: the same fetch, the same ffmpeg, one at a time).
Nobody has pressed Play here, so there are more rules:

- Which: an episode that appeared after somebody began to follow its podcast, in the last FRESH, one of the NEWEST of it, and only when that same
  person has listened to the podcast in the last LISTENED days: SECONDS of an episode without a pause, never in private listening. Of that
  the day is kept for each profile and podcast (`u.podcast_heard`), nothing else, and no answer and no log ever has it.
- When: nothing has played for QUIET, no scan, loudness, backup or test of a device is at work, and the machine has little to do. Something plays: the
  work ends at once, and begins anew another time. If it is the very episode, played at home and not in private, it goes on, as that play's.
- How much: DAY bytes in a day and MONTH in thirty, of the DAY that episodewave.py allows, so that a play has the rest. Each one that was *begun* counts,
  whatever became of it, and is written down before the publisher is asked: a feed whose files always fail, or that gives its episodes new keys all
  the time, comes to an end, and so does a server that dies in the middle. A podcast gets A_DAY of them in 24 hours, an episode TRIES in all, not counting
  those that had to wait. IN_A_ROW that
  gave nothing: no more for that podcast, until somebody plays it at home. UNFIT that were of another file than the one that then played (another
  one for each request, with other advertising): no more either.
- It takes no place at a publisher from anybody (`gently`), and only the kinds of file that nearly all podcasts are.
- No request starts one, from nowhere: `start_background` has the only thread that does.
"""

from __future__ import annotations

import logging
import os
import sqlite3
import threading
import time

from server import backup, config, database, episodewave, loudness, outward, podcastrelay, podcasts, scanner

log = logging.getLogger("wax-player")

LISTENED = podcasts.LISTENED
FRESH = 7 * 86_400.0  # seconds since it was first seen
NEWEST = 3
WAIT = (300.0, 3600.0)  # seconds after it was seen, by chance: not every server at the publisher's door at once
QUIET = 600.0
DAY = 1_000_000_000
MONTH = 10_000_000_000
A_DAY = 3
TRIES = 3
LATER = 3600.0  # seconds until an episode is tried again that was cut off or had to wait; after anything else a day
IN_A_ROW = 3
UNFIT = 2
REMEMBERED = 40 * 86_400.0  # seconds that one begun is known: longer than a month's count
TICK = 5.0
LOOKS = 60.0

_open = 0  # the row of the one that is under way
_played_at = 0.0  # time.monotonic() of the last time that something played
_client_at = -1e9  # the same for an episode that a client plays by itself, as it tells now and then
TOLD = 120.0  # seconds: so long it is taken to play on after it told


# ── which ─────────────────────────────────────────────────


def _waits(key: str) -> float:
    """By chance, and the same at each look: from the episode's own hash."""
    return WAIT[0] + int(key[:8], 16) % int(WAIT[1] - WAIT[0])


def candidates(now: float) -> list[tuple[int, str, str]]:
    """(its number, its key, its podcast's key) of those that may be begun now, the newest first."""
    rows = database.query(
        "SELECT e.id, e.key, e.seen, p.feed FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast"
        " WHERE e.gone IS NULL AND e.place < ? AND e.seen > ? AND e.seen <= ? AND (e.published = 0 OR e.published > e.seen - ?)"
        " AND EXISTS (SELECT 1 FROM u.podcast_follows f JOIN u.podcast_heard h ON h.profile = f.profile AND h.podcast = f.podcast /* every profile */"
        " WHERE f.podcast = e.podcast AND f.ended IS NULL AND e.seen > f.since AND h.day BETWEEN ? AND ? AND NOT EXISTS"
        " (SELECT 1 FROM u.podcast_places s WHERE s.profile = f.profile AND s.episode = e.id AND s.played))"
        " ORDER BY e.seen DESC, e.place LIMIT 200",
        (NEWEST, now - FRESH, now, FRESH, podcasts.day(now) - LISTENED, podcasts.day(now)),
    )
    out = []
    for r in rows:
        key = podcasts.outline_key(r["feed"], r["key"])
        if now - r["seen"] >= _waits(key):
            out.append((podcasts.number(r["id"]), key, podcasts.outline_key(r["feed"], "")))
    return out


def _begun(now: float) -> list[sqlite3.Row]:
    return database.query("SELECT episode, podcast, begun, size, was FROM podcast_ahead WHERE begun BETWEEN ? AND ? ORDER BY id DESC", (now - REMEMBERED, now))


def _spent(begun: list, now: float) -> tuple[int, int]:
    return sum(r["size"] for r in begun if r["begun"] > now - 86_400), sum(r["size"] for r in begun if r["begun"] > now - 30 * 86_400)


def _may(begun: list, episode: str, podcast: str, now: float) -> bool:
    before = [r for r in begun if r["episode"] == episode]
    if sum(r["was"] != "later" for r in before) >= TRIES or any(
        now - r["begun"] < (LATER if r["was"] in ("cut", "later") else episodewave.AGAIN) for r in before
    ):
        return False
    its = [r for r in begun if r["podcast"] == podcast]
    if sum(r["begun"] > now - 86_400 for r in its) >= A_DAY:
        return False
    last = [r["was"] for r in its if r["was"] not in ("cut", "later")][:IN_A_ROW]  # those two were not the publisher's doing
    if len(last) == IN_A_ROW and not any(w in ("ready", "unfit", "played") for w in last):
        return False
    made = [r["was"] for r in its if r["was"] in ("ready", "unfit")][:UNFIT]
    return not (len(made) == UNFIT and all(w == "unfit" for w in made))


# ── when ──────────────────────────────────────────────────


def _idle() -> bool:
    """The machine has little to do."""
    try:
        return os.getloadavg()[1] < (os.cpu_count() or 1) / 2
    except (AttributeError, OSError):  # Windows cannot say
        return True


def _on() -> bool:
    return bool(episodewave.can and config.WAVEFORM and podcasts.ready())


def _others_work() -> bool:
    return bool(scanner.state()["running"] or loudness.state()["running"] or backup.status()["running"] or backup.restore_waits())


def _in_use() -> bool:
    """Something plays, or a device is tested."""
    global _played_at
    from server import player  # it asks this file too

    used = player.in_use() or time.monotonic() - _client_at < TOLD
    if used:
        _played_at = time.monotonic()
    return used


# ── one of them ───────────────────────────────────────────


def _write(sql: str, args: tuple) -> int:
    with database.lock():
        c = database.conn()
        try:
            row = c.execute(sql, args).lastrowid
            c.commit()
        except sqlite3.Error:
            c.rollback()
            raise
    return row or 0


def step() -> bool:
    """Begin one, if one is due and all is quiet. True when one was begun, whatever became of it."""
    if _in_use() or time.monotonic() - _played_at < QUIET or not _on() or episodewave.at_work() or _others_work() or not _idle():
        return False
    now = time.time()
    begun = _begun(now)
    day, month = _spent(begun, now)
    if day >= DAY or month >= MONTH:
        return False
    for number, key, podcast in candidates(now):
        if _may(begun, key, podcast, now) and not episodewave.waits(key, now) and not episodewave.all_there(number, key):
            _begin(number, key, podcast, min(DAY - day, MONTH - month))
            return True
    return False


def _begin(number: int, key: str, podcast: str, room: int) -> None:
    global _open
    _write("DELETE FROM podcast_ahead WHERE begun NOT BETWEEN ? AND ?", (time.time() - REMEMBERED, time.time()))  # or a clock was wrong
    row = _write("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES (?, ?, ?, 0, '')", (key, podcast, time.time()))
    was, size, _open = "failed", 0, row
    try:
        file = podcastrelay.file(number, podcasts.address(number, mine=False), gently=True)
        if file.kind not in episodewave.AHEAD_KINDS or file.size > outward.SOUND.most:
            return
        if file.size > room:
            was = "later"
            return
        size = file.size
        _write("UPDATE podcast_ahead SET size = ? WHERE id = ?", (size, row))  # all of it, before the first byte: this server may die in the middle
        job = episodewave.ahead(number, key)
        if not job:  # somebody was quicker
            was, size = "cut", 0
            return
        _mind(job, number)
        was, size = job.was or "failed", job.got
    except podcastrelay.Failed as e:
        was = "later" if e.status == 503 else "failed"
    except podcasts.NotHere:
        pass
    finally:
        episodewave.give_way()  # nothing to do, unless something went wrong here
        _write("UPDATE podcast_ahead SET was = ?, size = ? WHERE id = ?", (was, size, row))
        _open = 0


def _mind(job, number: int) -> None:
    """Until it is over: it ends when something else is wanted of this server."""
    from server import player

    while not job.over.wait(1.0):
        used = _in_use()  # asked also when a play has taken it over: the quiet begins after that play
        if not job.ahead:
            continue
        if used:
            if not (player.heard_openly(number) and episodewave.take_over(number)):
                episodewave.give_way()
        elif not _on() or not podcasts.anybody_follows(number):
            episodewave.give_way()


def stop() -> None:
    """The server is asked to stop: what is under way did not kill it. Docker does not wait for long, so neither does this."""
    episodewave.give_way()
    if (row := _open) and database._lock.acquire(timeout=2):
        try:
            _write("UPDATE podcast_ahead SET was = 'cut' WHERE id = ? AND was = ''", (row,))
        except sqlite3.Error:
            pass  # it counts as one that did
        finally:
            database._lock.release()


# ── what a play says ──────────────────────────────────────


def client_plays() -> None:
    """A client at home plays an episode by itself (server/outbox.py). The publisher's line and the machine are for it, as for what the server plays."""
    global _client_at
    _client_at = time.monotonic()


def played(number: int) -> None:
    """An episode has played for a while at home, not in private: its podcast is tried again if it was given up, and what was made ready is looked
    at: was it of the file that plays?"""
    rows = database.query("SELECT p.feed, e.key FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast WHERE e.id = ?", (number - podcasts.NUMBERS,))
    if not rows:
        return
    key, podcast = podcasts.outline_key(rows[0]["feed"], rows[0]["key"]), podcasts.outline_key(rows[0]["feed"], "")
    if not database.query("SELECT 1 FROM podcast_ahead WHERE podcast = ? LIMIT 1", (podcast,)):
        return
    if not episodewave.fits(number, key):
        _write("UPDATE podcast_ahead SET was = 'unfit' WHERE episode = ? AND was = 'ready'", (key,))
    _write("UPDATE podcast_ahead SET was = 'played' WHERE podcast = ? AND was IN ('failed', '') AND id != ?", (podcast, _open))


# ── the thread ────────────────────────────────────────────


def start_background() -> None:
    global _played_at
    _played_at = time.monotonic()  # not in the first minutes after a start

    def loop():
        looked = time.monotonic()
        while True:
            time.sleep(TICK)
            try:
                if _in_use() or time.monotonic() - looked < LOOKS:
                    continue
                looked = time.monotonic()
                step()
            except Exception as e:  # noqa: BLE001 - never its words: they may hold the address
                log.warning("episodes ahead of time: %s", e.__class__.__name__)

    if config.METADATA_ONLINE:
        threading.Thread(target=loop, daemon=True, name="episodes ahead").start()
