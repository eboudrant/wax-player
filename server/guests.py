"""
wax-player: what a guest of a jam (server/jam.py) may ask, and the whole of what they are answered. The list at the door is server/door.py GUEST
Every answer is made here field by field, from none of the answers of the page. A guest hears titles, artists and who added what: no path, number,
album, like, device or other person of the house, and no sound at all. A song, a line of the queue and a cover have a random word
(jam.Words) for as long as the jam lasts.
What does not work is told in one of jam.WORDS, never in an error's own words.
"""

from __future__ import annotations

import threading
import time
from pathlib import Path

from server import art, browser, config, database, jam, player, podcasts, turns
from server.upnp.device import UpnpError

MOST_NEXT = 50  # songs that are shown
MOST_FOUND = 30
SOME, SOME_STAY = 4, 60.0  # songs by chance, and the seconds for which one guest gets the same ones
SHORTEST, LONGEST = 2, 100  # letters of a search
FRESH = 1.0  # seconds that all guests are shown one look at the queue
PATIENCE = 1.0  # seconds for that look: the player may be busy with its device
EACH_SKIP = 10.0  # seconds between two, whoever skips
_looking = threading.Lock()


def look(code) -> dict:
    """Whose jam it is, for who has the code. Nothing of it is told before."""
    return {"host": jam.comes_in(code).host}


def _line(j: jam.Jam, e: player.Entry, private: bool) -> dict:
    said = {"item": j.words.word("item", e.entry), "by": e.guest, "title": "", "artist": "", "cover": ""}
    if podcasts.is_one(e.track):  # what somebody follows is theirs
        return {**said, "title": "A podcast"}
    if private and e.guest == turns.HOUSE:
        return {**said, "title": "A song"}
    t = database.get_track(e.track)
    if not t:
        return {**said, "title": "A song"}
    album = database.query("SELECT art_hash FROM albums WHERE id = ?", (t["album_id"],))
    art_hash = album[0]["art_hash"] if album else ""
    return {**said, "title": t["title"] or "", "artist": t["artist"] or "", "cover": j.words.word("cover", art_hash) if art_hash else ""}


def _look(j: jam.Jam, pl: player.Player) -> tuple[dict, set[int]]:
    """(pl.lock held) What plays and what waits, and which songs of the library it names: only those that a guest may know of."""
    if pl.device is None or browser.is_browser(pl.device):
        return {"now": None, "playing": False, "next": []}, set()
    if pl.external:
        return {"now": {"item": "", "by": turns.HOUSE, "title": "Something else plays", "artist": "", "cover": ""}, "playing": pl.sounds(), "next": []}, set()
    private = pl.private_for(j.by)
    here = pl.index if 0 <= pl.index < len(pl.queue) and not pl.ended else None
    waits = pl.queue[pl.index + 1 :][:MOST_NEXT]
    named = {e.track for e in ([pl.queue[here]] if here is not None else []) + waits if not (private and e.guest == turns.HOUSE)}
    return {
        "now": _line(j, pl.queue[here], private) if here is not None else None,
        "playing": pl.transport in ("PLAYING", "TRANSITIONING") and not pl.ended,
        "next": [_line(j, e, private) for e in waits],
    }, named


def _view(j: jam.Jam, pl: player.Player | None) -> dict:
    """One look for all of them. While the player is busy, or its queue on the way to another device, the one before."""
    before, changes = j.view, j.changes
    if before and before[1] == changes and time.monotonic() - before[0] < FRESH:
        return before[2]
    last = before[2] if before else {"now": None, "playing": False, "next": []}
    if pl is None or not (_looking.acquire(blocking=False) if before else _looking.acquire(timeout=PATIENCE)):
        return last
    try:
        if not pl.lock.acquire(timeout=PATIENCE):
            return last
        try:
            seen, named = _look(j, pl)
        finally:
            pl.lock.release()
        j.words.keep({line[k] for line in (seen["now"], *seen["next"]) if line for k in ("cover", "item") if line[k]})
        j.view = time.monotonic(), changes, seen, named
        return seen
    finally:
        _looking.release()


def now(g: jam.Guest) -> dict:
    j, pl = jam.of(g)
    seen = _view(j, pl)
    people = [{"number": turns.HOUSE, "name": j.host, "letter": jam.letter(j.host), "color": "host"}]
    people += [{"number": p.number, "name": p.name, "letter": jam.letter(p.name), "color": p.color} for p in jam.people(j)]
    return {
        "host": j.host,
        "you": g.number,
        "people": people,
        **seen,
        "may_skip": j.may_skip,
        "ends_in": max(0, round(jam.LASTS - (time.monotonic() - j.began))),
    }


def may_search(g: jam.Guest) -> jam.Jam:
    j, _pl = jam.of(g)
    if not (g.searches.one_more() and j.searches.one_more()):
        raise jam.Refused("later")
    return j


def search(j: jam.Jam, text: str) -> dict:
    """By title, artist and album, as the page's own search: never by folder, tag, label or like."""
    text = " ".join(text.split())[:LONGEST]
    if len(text) < SHORTEST:
        return {"songs": []}
    return _songs(j, database.search_tracks(text, MOST_FOUND))


def named(j: jam.Jam, g: jam.Guest) -> set[int]:
    """The songs that guests see already, playing or waiting. This may wait for the player: before a turn at the library is taken, never within."""
    _view(j, jam.of(g)[1])
    return j.view[3] if j.view else set()


def some(j: jam.Jam, g: jam.Guest, but: set[int]) -> dict:
    """A few songs by chance, before anything is typed: others when the page is opened again a while later, so nobody goes through the library with it.
    None of `but` (`named`). One that is only "A song" to them may be among these: that it never is would tell."""
    if g.some is None or time.monotonic() - g.some[0] >= SOME_STAY:
        g.some = time.monotonic(), database.some_tracks(SOME, but)
    return _songs(j, [t for t in g.some[1] if t["id"] not in but])


def _songs(j: jam.Jam, tracks: list[dict]) -> dict:
    return {
        "songs": [
            {
                "song": j.words.word("song", t["id"]),
                "title": t["title"] or "",
                "artist": t["artist"] or "",
                "cover": j.words.word("cover", t["art_hash"]) if t["art_hash"] else "",
            }
            for t in tracks
        ]
    }


def cover(g: jam.Guest, word: str) -> Path | None:
    """The small picture, of what they were shown."""
    j, _pl = jam.of(g)
    known = j.words.of("cover", word)
    return art.art_path(f"{known}-{min(config.ART_SIZES)}.jpg") if known else None


def _player(g: jam.Guest, why: str) -> tuple[jam.Jam, player.Player]:
    j, pl = jam.of(g)
    if pl is None or pl.testing or pl.calibrating:
        raise jam.Refused(why)
    return j, pl


def add(g: jam.Guest, word) -> dict:
    j, pl = _player(g, "song")
    if not (g.adds.one_more() and j.adds.one_more()):
        raise jam.Refused("later")
    track = j.words.of("song", word)
    if track is None:
        raise jam.Refused("song")
    try:
        entry = pl.guest_adds(track, g.number, j.by, jam.MOST_WAITING)
    except UpnpError:
        raise jam.Refused("song") from None
    if entry is None:
        raise jam.Refused("many")
    g.added += 1
    j.changes += 1
    return {"ok": True, "item": j.words.word("item", entry)}


def take(g: jam.Guest, item) -> dict:
    j, pl = _player(g, "item")
    if not (g.adds.one_more() and j.adds.one_more()):
        raise jam.Refused("later")
    entry = j.words.of("item", item)
    if entry is None or not pl.guest_takes_back(entry, g.number):
        raise jam.Refused("item")
    j.changes += 1
    return {"ok": True}


def skip(g: jam.Guest, item) -> dict:
    j, pl = _player(g, "skip")
    entry = j.words.of("item", item)
    if entry is None or (times := jam.one_skips(j, EACH_SKIP)) is None:
        raise jam.Refused("skip")
    done = False
    try:
        done = pl.guest_skips(entry)
    except UpnpError:
        pass
    finally:
        if not done:
            jam.none_skipped(j, times)
    if not done:
        raise jam.Refused("skip")
    j.changes += 1
    return {"ok": True}
