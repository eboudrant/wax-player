"""
wax-player: podcasts
A podcast is one row for the house and is fetched once, however many follow it. Who follows it, where somebody stopped in an episode and what
was played are each profile's own. For a profile that does not follow it, a podcast and its episodes are not there (NotHere), the same as for
a number that does not exist: at home that is order, not a lock.

A podcast is added in two steps: `look` fetches what is at an address and says what it is, with a word (`found`) for `add`. So what is added
is what was looked at, and only one request in the whole server takes an address. The feed's address may hold somebody's own key: it is in no
log and no error, and only a follower is told it.

An episode's number (from NUMBERS up, `number`) is never used again, as a place must not land on another episode. One that left its feed stays
as long as somebody has a place in it. A feed that fails, or that is suddenly empty, takes nothing away.
A podcast no longer followed can come back with its places for 30 days.

What the publisher sends: server/outward.py fetches it, server/podcastfeed.py makes plain words of it.
"""

from __future__ import annotations

import logging
import random
import re
import secrets
import threading
import time
import urllib.parse

from server import config, database, outward, podcastfeed, profiles

log = logging.getLogger("wax-player")

PODCASTS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.podcasts (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    feed      TEXT NOT NULL UNIQUE,           -- may hold somebody's key
    title     TEXT NOT NULL,
    author    TEXT NOT NULL DEFAULT '',
    about     TEXT NOT NULL DEFAULT '',
    picture   TEXT NOT NULL DEFAULT '',       -- its address
    etag      TEXT NOT NULL DEFAULT '',       -- of the feed, as the publisher said it
    modified  TEXT NOT NULL DEFAULT '',
    looked    REAL NOT NULL DEFAULT 0,        -- when it was last read
    due       REAL NOT NULL DEFAULT 0,        -- when to look again
    failures  INTEGER NOT NULL DEFAULT 0      -- in a row
);
CREATE TABLE IF NOT EXISTS u.podcast_episodes (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    podcast   INTEGER NOT NULL,
    key       TEXT NOT NULL,                  -- podcastfeed.Episode.key
    url       TEXT NOT NULL,
    title     TEXT NOT NULL,
    notes     TEXT NOT NULL,
    links     TEXT NOT NULL,                  -- one a line
    published INTEGER NOT NULL,
    duration  INTEGER NOT NULL,
    seen      REAL NOT NULL,                  -- first
    place     INTEGER NOT NULL,               -- in the feed, 0 the newest
    gone      INTEGER NOT NULL DEFAULT 0,     -- no longer in the feed
    UNIQUE (podcast, key)
);
CREATE TABLE IF NOT EXISTS u.podcast_follows (
    profile   TEXT NOT NULL,
    podcast   INTEGER NOT NULL,
    since     REAL NOT NULL,                  -- what came later is new
    first     INTEGER NOT NULL DEFAULT 0,     -- and the one that was the newest then
    ended     REAL,                           -- no longer followed
    PRIMARY KEY (profile, podcast)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_follows_podcast ON podcast_follows(podcast);
CREATE TABLE IF NOT EXISTS u.podcast_places (
    profile   TEXT NOT NULL,
    episode   INTEGER NOT NULL,
    position  REAL NOT NULL DEFAULT 0,
    played    INTEGER NOT NULL DEFAULT 0,
    changed   REAL NOT NULL,
    PRIMARY KEY (profile, episode)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_places_episode ON podcast_places(episode);
"""

NUMBERS = 100_000_000_000  # an episode's number for the player: above every track, below those of another server (otherserver.FOREIGN)
MOST_OF_ONE, MOST = 50, 200  # podcasts of a profile, podcasts of the server
KEEP_DAYS = 30  # one that is no longer followed
WORD_SECONDS, WORDS = 600, 5  # how long what was found can be added, and how many of a profile wait
PAGE = 50  # episodes in one answer
HOUR = 3600.0
CHECK_SECONDS = 60.0  # one podcast is looked at by hand no more often than this


class PodcastError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


class NotHere(KeyError):
    """There is no such podcast or episode, or this profile does not follow it: the answer never says which."""


def number(episode: int) -> int:
    return NUMBERS + episode


def _row(asked) -> int:
    """The row of an episode's number."""
    if type(asked) is not int or not NUMBERS < asked < 2 * NUMBERS:
        raise NotHere
    return asked - NUMBERS


# ── what the publisher has ────────────────────────────────

NO_FEED = "No podcast was found at this address"


def _read(address: str, known: dict[str, str] | None = None) -> tuple[outward.Answer, bytes]:
    with outward.open(address, outward.FEED, known) as answer:
        return answer, b"".join(iter(answer.read, b""))


def _find(link: str) -> tuple[str, podcastfeed.Feed, outward.Answer]:
    """(the feed's address, the feed): at this address, or named by the page there."""
    link = link.strip()
    link = re.sub(r"^http://", "https://", link if "://" in link else f"https://{link}", flags=re.I)  # one address, one podcast
    answer, data = _read(link)
    if not podcastfeed.looks_like_feed(data):
        link = podcastfeed.named_in(data[: outward.PAGE.most], answer.at)
        if not link:
            raise PodcastError(NO_FEED, 404)
        answer, data = _read(link)
    try:
        return link, podcastfeed.read(data), answer
    except podcastfeed.NoFeed:
        raise PodcastError(NO_FEED, 404) from None


_found: dict[str, tuple[str, str, float]] = {}  # word -> (profile, the feed's address, until)
_found_lock = threading.Lock()


def look(link) -> dict:
    """What is at an address. Nothing is stored, and nothing is said of others who have it."""
    if not isinstance(link, str) or not link.strip():
        raise PodcastError("a link is needed")
    try:
        address, feed, _ = _find(link)
    except outward.Refused as e:
        raise PodcastError(str(e), 503 if e.why == "busy" else 502) from None
    if not feed.episodes:
        raise PodcastError("There is nothing to listen to in this podcast", 404)
    me, now, word = profiles.current(), time.time(), secrets.token_urlsafe(24)
    with _found_lock:
        for w in [w for w, f in _found.items() if f[2] < now]:
            del _found[w]
        for w in [w for w, f in _found.items() if f[0] == me][: -(WORDS - 1)]:  # the oldest go
            del _found[w]
        _found[word] = (me, address, now + WORD_SECONDS)
    return {"found": word, "title": feed.title, "author": feed.author, "about": feed.about, "episodes": len(feed.episodes)}


def add(found) -> dict:
    """This profile follows what `look` found."""
    with _found_lock:
        waits = _found.get(found) if isinstance(found, str) else None
        if not waits or waits[0] != profiles.current() or waits[2] < time.time():
            raise PodcastError("Look at the link again first", 410)
        del _found[found]
    address = waits[1]
    if not database.query("SELECT 1 FROM u.podcasts WHERE feed = ?", (address,)):
        _room()  # before it is asked for
        try:
            _, feed, answer = _find(address)
        except outward.Refused as e:
            raise PodcastError(str(e), 502) from None
    else:
        feed = answer = None
    with database.lock():
        _room(known=address)
        c = database.conn()
        now = time.time()
        row = c.execute("SELECT id FROM u.podcasts WHERE feed = ?", (address,)).fetchone()
        if row:
            podcast = row["id"]
        elif feed is None:
            raise PodcastError("Look at the link again first", 410)  # it went away this very moment
        else:
            podcast = c.execute("INSERT INTO u.podcasts (feed, title) VALUES (?, ?)", (address, feed.title)).lastrowid
            _store(c, podcast, feed, answer, now)
        newest = _newest(c, podcast)
        c.execute(
            "INSERT INTO u.podcast_follows (profile, podcast, since, first) VALUES (wax_profile(), ?, ?, ?)"
            " ON CONFLICT(profile, podcast) DO UPDATE SET ended = NULL",  # once more: with its places, and what was new stays so
            (podcast, now, newest),
        )
        c.commit()
        return _brief(c, _mine(c, podcast))


def _room(known: str | None = "") -> None:
    """`known`: a feed that needs no room when the server has it already; None: the podcast is here."""
    c = database.conn()
    with database.lock():
        if c.execute("SELECT COUNT(*) FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL").fetchone()[0] >= MOST_OF_ONE:
            raise PodcastError(f"There can be {MOST_OF_ONE} podcasts at most: take one away first", 409)
        if known is None or c.execute("SELECT 1 FROM u.podcasts WHERE feed = ?", (known,)).fetchone():
            return
        if c.execute("SELECT COUNT(*) FROM u.podcasts").fetchone()[0] >= MOST:
            raise PodcastError("There is no room for another podcast", 409)


def _newest(c, podcast: int) -> int:
    rows = c.execute("SELECT id, duration FROM u.podcast_episodes WHERE podcast = ? AND NOT gone ORDER BY place", (podcast,)).fetchall()
    found = podcastfeed.newest([podcastfeed.Episode(str(r["id"]), "", "", duration=r["duration"]) for r in rows])
    return int(found.key) if found else 0


_PLAIN = re.compile(r"[\x20-\x7e]{1,300}")


def _said(answer: outward.Answer, name: str) -> str:
    """A header that goes back to the publisher as it came, when it is one that can."""
    text = answer.headers.get(name) or ""
    return text if _PLAIN.fullmatch(text) else ""


def _store(c, podcast: int, feed: podcastfeed.Feed, answer: outward.Answer, now: float) -> None:
    c.execute(
        "UPDATE u.podcasts SET title = ?, author = ?, about = ?, picture = ?, etag = ?, modified = ? WHERE id = ?",
        (feed.title, feed.author, feed.about, feed.picture, _said(answer, "ETag"), _said(answer, "Last-Modified"), podcast),
    )
    if feed.episodes:  # an empty one takes nothing away
        c.execute("UPDATE u.podcast_episodes SET gone = 1 WHERE podcast = ?", (podcast,))
        c.executemany(
            "INSERT INTO u.podcast_episodes (podcast, key, url, title, notes, links, published, duration, seen, place) VALUES (?,?,?,?,?,?,?,?,?,?)"
            " ON CONFLICT(podcast, key) DO UPDATE SET url = excluded.url, title = excluded.title, notes = excluded.notes, links = excluded.links,"
            " published = excluded.published, duration = CASE excluded.duration WHEN 0 THEN duration ELSE excluded.duration END,"
            " place = excluded.place, gone = 0",
            [(podcast, e.key, e.url, e.title, e.notes, "\n".join(e.links), e.published, e.duration, now, i) for i, e in enumerate(feed.episodes)],
        )
        c.execute(
            "DELETE FROM u.podcast_episodes WHERE podcast = ? AND gone"
            " AND NOT EXISTS (SELECT 1 FROM u.podcast_places p /* every profile */ WHERE p.episode = podcast_episodes.id)",
            (podcast,),
        )
    c.execute("UPDATE u.podcasts SET looked = ?, due = ?, failures = 0 WHERE id = ?", (now, now + HOUR * random.uniform(1, 1.5), podcast))  # noqa: S311  # nosec B311


# ── looking for new episodes ──────────────────────────────


def refresh(podcast: int) -> None:
    """Reads its feed again. A feed that fails is asked less and less often, a day apart at most."""
    rows = database.query("SELECT * FROM u.podcasts WHERE id = ?", (podcast,))
    if not rows:
        return
    p = rows[0]
    feed = answer = None
    why = ""
    try:
        answer, data = _read(p["feed"], {"If-None-Match": p["etag"] or None, "If-Modified-Since": p["modified"] or None})
        if answer.status == 200:
            feed = podcastfeed.read(data)
        elif answer.status != 304:
            why = "answer"
    except outward.Refused as e:
        why = e.why
    except podcastfeed.NoFeed:
        why = "no feed"
    now = time.time()
    with database.lock():
        c = database.conn()
        if why:
            c.execute(
                "UPDATE u.podcasts SET failures = failures + 1, due = ? WHERE id = ?",
                (now + HOUR * min(24, 2 ** min(p["failures"] + 1, 5)) * random.uniform(1, 1.1), podcast),  # noqa: S311  # nosec B311
            )
            log.info("podcast %d could not be read: %s", podcast, why)  # never its address
        elif feed:
            _store(c, podcast, feed, answer, now)
        else:  # nothing new
            c.execute("UPDATE u.podcasts SET looked = ?, due = ?, failures = 0 WHERE id = ?", (now, now + HOUR * random.uniform(1, 1.5), podcast))  # noqa: S311  # nosec B311
        c.commit()


def due_step() -> bool:
    """The feed that waits longest is read, if one is due. Only of podcasts that somebody follows."""
    rows = database.query(
        "SELECT id FROM u.podcasts p WHERE due <= ? AND EXISTS (SELECT 1 FROM u.podcast_follows f /* every profile */"
        " WHERE f.podcast = p.id AND f.ended IS NULL) ORDER BY due LIMIT 1",
        (time.time(),),
    )
    if rows:
        refresh(rows[0]["id"])
    return bool(rows)


def start_background() -> None:
    def loop():
        while True:
            time.sleep(20)
            try:
                due_step()
            except Exception as e:  # noqa: BLE001 - one bad feed must not end the others
                log.warning("podcasts: %s", e.__class__.__name__)  # not its words, which may hold an address

    if config.METADATA_ONLINE:
        threading.Thread(target=loop, daemon=True, name="podcasts").start()


def check() -> dict:
    """Mine are looked at soon, not only when they are due."""
    with database.lock():
        c = database.conn()
        now = time.time()
        c.execute(
            "UPDATE u.podcasts SET due = ? WHERE due > ? AND looked < ? AND failures = 0"
            " AND id IN (SELECT podcast FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL)",
            (now, now, now - CHECK_SECONDS),
        )
        c.commit()
    return {"ok": True}


def tidy(c) -> None:
    """At the start: what nobody has followed for KEEP_DAYS goes, with the places in it."""
    c.execute("DELETE FROM u.podcast_follows /* every profile */ WHERE ended < ?", (time.time() - KEEP_DAYS * 86400,))
    c.execute(
        "DELETE FROM u.podcast_places /* every profile */ WHERE NOT EXISTS (SELECT 1 FROM u.podcast_episodes e"
        " JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = podcast_places.episode AND f.profile = podcast_places.profile)"
    )
    c.execute("DELETE FROM u.podcasts WHERE id NOT IN (SELECT podcast FROM u.podcast_follows /* every profile */)")
    c.execute("DELETE FROM u.podcast_episodes WHERE podcast NOT IN (SELECT id FROM u.podcasts)")


# ── reading ───────────────────────────────────────────────

_NEW = "(NOT e.gone AND s.episode IS NULL AND (e.seen > f.since OR e.id = f.first))"  # no place yet, and it came after one began to follow
_FROM = (
    " FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = wax_profile() AND f.ended IS NULL"
    " LEFT JOIN u.podcast_places s ON s.episode = e.id AND s.profile = wax_profile()"
)
_EPISODE = f"SELECT e.*, COALESCE(s.position, 0) AS position, COALESCE(s.played, 0) AS played, {_NEW} AS new{_FROM}"  # nosec B608 - constants


def _mine(c, podcast) -> dict:
    row = (
        c.execute(
            "SELECT p.* FROM u.podcasts p JOIN u.podcast_follows f ON f.podcast = p.id WHERE p.id = ? AND f.profile = wax_profile() AND f.ended IS NULL",
            (podcast,),
        ).fetchone()
        if type(podcast) is int and 0 < podcast < 2**62
        else None
    )
    if not row:
        raise NotHere
    return dict(row)


def _brief(c, p: dict) -> dict:
    n = c.execute(f"SELECT COUNT(*) AS episodes, COALESCE(SUM({_NEW}), 0) AS new{_FROM} WHERE e.podcast = ?", (p["id"],)).fetchone()  # nosec B608 - constants
    return {"id": p["id"], "title": p["title"], "author": p["author"], "episodes": n["episodes"], "new": n["new"], "trouble": p["failures"] >= 3}


def _episode(row) -> dict:
    return {
        "id": number(row["id"]),
        "podcast": row["podcast"],
        "title": row["title"],
        "published": row["published"],
        "duration": row["duration"],
        "position": row["position"],
        "played": bool(row["played"]),
        "new": bool(row["new"]),
        "gone": bool(row["gone"]),
    }


def listing() -> dict:
    """Mine by name, and the episode to go on with: the last one that was begun and is not over."""
    with database.lock():
        c = database.conn()
        rows = c.execute(
            "SELECT p.* FROM u.podcasts p JOIN u.podcast_follows f ON f.podcast = p.id WHERE f.profile = wax_profile() AND f.ended IS NULL"
            " ORDER BY name_order(p.title), p.id"
        ).fetchall()
        on = c.execute(_EPISODE + " WHERE s.position > 0 AND NOT s.played ORDER BY s.changed DESC LIMIT 1").fetchone()
        return {"podcasts": [_brief(c, dict(r)) for r in rows], "go_on": _episode(on) if on else None}


def get(podcast: int, start: int = 0, only_new: bool = False, outside: bool = False) -> dict:
    """One with PAGE of its episodes, the newest first. Its whole address is told at home only: outside, the name of its server."""
    with database.lock():
        c = database.conn()
        p = _mine(c, podcast)
        rows = c.execute(
            _EPISODE + " WHERE e.podcast = ?" + (f" AND {_NEW}" if only_new else "") + " ORDER BY e.gone, e.place, e.id DESC LIMIT ? OFFSET ?",
            (podcast, PAGE + 1, max(0, min(start, 1_000_000))),
        ).fetchall()
        where = {"host": urllib.parse.urlsplit(p["feed"]).hostname or ""} | ({} if outside else {"feed": p["feed"]})
        return {**_brief(c, p), "about": p["about"], **where, "items": [_episode(r) for r in rows[:PAGE]], "more": len(rows) > PAGE}


def episode(asked) -> dict:
    """One with its notes, and where its links really lead."""
    with database.lock():
        row = database.conn().execute(_EPISODE + " WHERE e.id = ?", (_row(asked),)).fetchone()
        if not row:
            raise NotHere
        links = [{"url": u, "host": urllib.parse.urlsplit(u).hostname or ""} for u in row["links"].split("\n") if u]
        return {**_episode(row), "notes": row["notes"], "links": links}


# ── changes ───────────────────────────────────────────────


def mark(asked, played) -> dict:
    """Played or not, by hand. Not played: from its start, and not new again."""
    if type(played) is not bool:
        raise PodcastError("played is true or false")
    with database.lock():
        episode(asked)  # only one of mine
        c = database.conn()
        c.execute(
            "INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (wax_profile(), ?, 0, ?, ?)"
            " ON CONFLICT(profile, episode) DO UPDATE SET position = 0, played = excluded.played, changed = excluded.changed",
            (_row(asked), played, time.time()),
        )
        c.commit()
        return episode(asked)


def remove(podcast) -> dict:
    """No longer followed. With its places it can come back for KEEP_DAYS (`restore`, or when it is added again)."""
    with database.lock():
        c = database.conn()
        _mine(c, podcast)
        c.execute("UPDATE u.podcast_follows SET ended = ? WHERE profile = wax_profile() AND podcast = ?", (time.time(), podcast))
        c.commit()
    return {"ok": True}


def restore(podcast) -> dict:
    with database.lock():
        _room(known=None)
        c = database.conn()
        if type(podcast) is int and 0 < podcast < 2**62:
            c.execute("UPDATE u.podcast_follows SET ended = NULL WHERE profile = wax_profile() AND podcast = ?", (podcast,))
            c.commit()
        return _brief(c, _mine(c, podcast))
