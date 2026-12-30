"""
wax-player: the pictures of podcasts
A page or a device never asks the publisher: the server fetches a podcast's picture once (server/outward.py), makes the sizes of it that a cover
has (server/art.py), and serves them as covers are, under what is in them. The picture itself is not kept. Which one belongs to an address is in
library.db, under a hash of the address, as that may hold somebody's key. All of it can be fetched again.

It is a picture by its first bytes, never by what the publisher calls it, and ffmpeg gets a file of ours, told what it is, with a limit of pixels.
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
WAITS = 3.0  # seconds a link that is looked at waits for its picture


def _key(address: str) -> str:
    return hashlib.sha256(address.encode()).hexdigest()


def _row(address: str) -> dict:
    rows = database.query("SELECT art_hash, tried FROM podcast_pictures WHERE address = ?", (_key(address),)) if address else []
    return rows[0] if rows else {"art_hash": "", "tried": 0.0}


def known(address: str) -> str:
    """The picture's hash, as in /art/<hash>-<size>.jpg; "" when there is none here."""
    return _row(address)["art_hash"]


def due(address: str) -> bool:
    if not address:
        return False
    row, now = _row(address), time.time()
    here = row["art_hash"] and art.art_path(f"{row['art_hash']}-{min(config.ART_SIZES)}.jpg")
    return now - row["tried"] > (RENEW if here else AGAIN)


def fetch(address: str) -> str:
    """Asks for it now. One that cannot be had leaves the one that is here."""
    digest = ""
    try:
        status, _, data = outward.fetch(address, outward.PICTURE)
        kind, fmt = covers.picture_type(data)
        if status == 200 and kind in covers.UPLOADS:
            digest = covers.thumbnails_of(data, fmt)
    except outward.Refused as e:
        log.info("the picture of a podcast could not be had: %s", e.why)  # never its address
    except OSError as e:
        log.warning("the picture of a podcast could not be kept: %s", e.__class__.__name__)
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT INTO podcast_pictures (address, art_hash, tried) VALUES (?, ?, ?) ON CONFLICT(address) DO UPDATE"
            " SET art_hash = CASE excluded.art_hash WHEN '' THEN art_hash ELSE excluded.art_hash END, tried = excluded.tried",
            (_key(address), digest, time.time()),
        )
        c.commit()
    return known(address)


def soon(address: str) -> str:
    """For a link that is looked at: its picture when it comes quickly. "": not yet, or there is none."""
    if due(address):
        asks = threading.Thread(target=fetch, args=(address,), name="podcast-picture", daemon=True)
        asks.start()
        asks.join(WAITS)
    return known(address)
