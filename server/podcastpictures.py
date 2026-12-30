"""
wax-player: the pictures of podcasts
A page or a device never asks the publisher: the server fetches a podcast's picture once (server/outward.py), makes the sizes of it that a cover
has (server/art.py), and serves them as covers are, under what is in them. The picture itself is not kept. Which one belongs to an address is in
library.db, under a hash of the address, as that may hold somebody's key. All of it can be fetched again.

It is a picture by its first bytes, never by what the publisher calls it, and it is read as an uploaded cover is (server/covers.py): told what it
is, with a limit of pixels.
Nothing is fetched because somebody looks at a page: only when a link is looked at, and by the thread that looks for new episodes.
"""

from __future__ import annotations

import hashlib
import logging
import threading
import time

from server import art, config, covers, database, outward

log = logging.getLogger("wax-player")

AGAIN = 86_400.0  # seconds before one that could not be had is asked for again
RENEW = 30 * 86_400.0  # and before one that is here is looked at again: another picture can come to the same address
PIXELS = 25_000_000  # publishers send 3000 by 3000 at most
BUSY = 300.0  # and when it was us who had no time
WAITS = 3.0  # seconds a link that is looked at waits for its picture

_asked: dict[str, threading.Event] = {}  # what is being fetched: set once it is over
_unwritten: dict[str, float] = {}  # when one is due whose answer could not be written down: a full disk must not ask the publisher all the time
_lock = threading.Lock()


def _key(address: str) -> str:
    return hashlib.sha256(address.encode()).hexdigest()


def _whole(digest: str) -> bool:
    """Every size is here. A very thin picture has no small one: it is none."""
    return all(art.art_path(f"{digest}-{size}.jpg") for size in config.ART_SIZES)


def _row(address: str) -> tuple[str, float]:
    """(its hash, when it is due). "" too when its files are gone: nothing would answer under it."""
    rows = database.query("SELECT art_hash, due FROM podcast_pictures WHERE address = ?", (_key(address),)) if address else []
    if not rows:
        return "", 0.0
    digest, due_at = rows[0]["art_hash"], rows[0]["due"]
    if digest and not _whole(digest):
        return "", 0.0  # and it is asked for now: that writes down what became of it, and never one that is not whole (_ask)
    return digest, due_at


def known(address: str) -> str:
    """The picture's hash, as in /art/<hash>-<size>.jpg; "" when there is none here."""
    return _row(address)[0]


def due(address: str) -> bool:
    return bool(address) and max(_row(address)[1], _unwritten.get(_key(address), 0.0)) <= time.time()


def fetch(address: str) -> str:
    """Asks for it now, unless somebody else does already. One that cannot be had leaves the one that is here."""
    key = _key(address)
    with _lock:
        asked, mine = _asked.get(key), threading.Event()
        if not asked:
            _asked[key] = mine
    if asked:
        asked.wait(outward.PICTURE.seconds)
        return known(address)
    try:
        _unwritten[key] = time.time() + AGAIN
        digest, again = _ask(address)
        with database.lock():
            c = database.conn()
            digest = digest or known(address)
            c.execute("INSERT OR REPLACE INTO podcast_pictures (address, art_hash, due) VALUES (?, ?, ?)", (key, digest, time.time() + again))
            c.commit()
        del _unwritten[key]
    finally:
        with _lock:
            del _asked[key]
        mine.set()
    return digest


def _ask(address: str) -> tuple[str, float]:
    try:
        status, _, data = outward.fetch(address, outward.PICTURE)
        kind, fmt = covers.picture_type(data)
        if status == 200 and kind in covers.UPLOADS and (digest := covers.thumbnails_of(data, fmt, PIXELS)) and _whole(digest):
            return digest, RENEW
    except outward.Refused as e:
        log.info("the picture of a podcast could not be had: %s", e.why)  # never its address
        return "", BUSY if e.why == "busy" else AGAIN
    except OSError as e:
        log.warning("the picture of a podcast could not be kept: %s", e.__class__.__name__)
    return "", AGAIN


def moved(c, was: str, now: str) -> None:
    """(database.lock held) The feed names another address: the picture that is here stays until that one has come. It is asked for within a day,
    not at once: some publishers write another address each time, for the same picture."""
    if was and now and was != now:
        c.execute(
            "INSERT INTO podcast_pictures (address, art_hash, due) SELECT ?, art_hash, MIN(due, ?) FROM podcast_pictures WHERE address = ? AND art_hash != ''"
            " ON CONFLICT(address) DO UPDATE SET art_hash = excluded.art_hash WHERE art_hash = ''",
            (_key(now), time.time() + AGAIN, _key(was)),
        )


def tidy(c) -> None:
    """(database.lock held) Addresses that no podcast names any more, and links that were only looked at."""
    named = {_key(r["picture"]) for r in c.execute("SELECT picture FROM u.podcasts WHERE picture != ''")}
    gone = [(r["address"],) for r in c.execute("SELECT address FROM podcast_pictures").fetchall() if r["address"] not in named]
    c.executemany("DELETE FROM podcast_pictures WHERE address = ?", gone)


def soon(address: str) -> str:
    """For a link that is looked at: its picture when it comes quickly. "": not yet, or there is none."""
    if due(address):
        asks = threading.Thread(target=fetch, args=(address,), name="podcast-picture", daemon=True)
        asks.start()
        asks.join(WAITS)
    return known(address)
