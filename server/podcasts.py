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

import contextlib
import hashlib
import logging
import math
import random
import re
import secrets
import threading
import time

from server import config, database, episodeformat, episodelevels, outward, podcastfeed, podcastpictures, podcastrelay, podcasttitles, profiles, renderers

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
    gone      REAL,                           -- since when it is no longer in the feed
    size      INTEGER NOT NULL DEFAULT 0,     -- of its file, in bytes, once it was seen; what follows is of the file of that size (episodeformat.py)
    codec     TEXT NOT NULL DEFAULT '',
    sample_rate INTEGER NOT NULL DEFAULT 0,
    bits      INTEGER NOT NULL DEFAULT 0,
    lead      INTEGER NOT NULL DEFAULT 0,     -- bytes in front of its sound
    length    REAL NOT NULL DEFAULT 0,        -- seconds, once they were measured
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
CREATE TABLE IF NOT EXISTS u.podcast_likes (  -- goes with the following, as the places do: its number stays the episode's as long as the like is here
    profile   TEXT NOT NULL,
    episode   INTEGER NOT NULL,
    liked     INTEGER NOT NULL,               -- 0: taken back, which is a word too, for what is told later
    since     REAL NOT NULL,                  -- when it was liked: the order of the list
    changed   REAL NOT NULL,                  -- the last word about it
    PRIMARY KEY (profile, episode)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_likes_episode ON podcast_likes(episode);
"""
FILE_COLUMNS = (  # not in the first version
    ("size", "INTEGER NOT NULL DEFAULT 0"),
    ("codec", "TEXT NOT NULL DEFAULT ''"),
    ("sample_rate", "INTEGER NOT NULL DEFAULT 0"),
    ("bits", "INTEGER NOT NULL DEFAULT 0"),
    ("lead", "INTEGER NOT NULL DEFAULT 0"),
    ("length", "REAL NOT NULL DEFAULT 0"),
)
HEARD_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.podcast_heard (  -- the last day somebody listened to it, and nothing more: for server/episodeahead.py only, in no answer
    profile   TEXT NOT NULL,
    podcast   INTEGER NOT NULL,
    day       INTEGER NOT NULL,               -- since 1970
    PRIMARY KEY (profile, podcast)
) WITHOUT ROWID;
"""


def setup(c) -> None:
    from server import podcastmarks

    c.executescript(PODCASTS_SCHEMA + podcastmarks.MARKS_SCHEMA)
    c.create_function("wax_episode_name", 2, episode_name, deterministic=True)
    c.execute("CREATE TEMP TABLE IF NOT EXISTS episode_names (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)")  # made anew at each start: name_them
    has = {r["name"] for r in c.execute("PRAGMA u.table_info(podcast_episodes)")}
    for column, what in FILE_COLUMNS:
        if column not in has:
            c.execute(f"ALTER TABLE u.podcast_episodes ADD COLUMN {column} {what}")
    if c.execute("SELECT 1 FROM u.sqlite_master WHERE name = 'podcast_heard'").fetchone():
        return
    c.commit()
    c.execute("BEGIN")  # both or nothing: a table that is there is never filled again
    c.execute(HEARD_SCHEMA)  # its days so far: from the places, once
    c.execute(
        "INSERT OR IGNORE INTO u.podcast_heard (profile, podcast, day) SELECT s.profile, e.podcast, CAST(MAX(s.changed) / 86400 AS INTEGER)"
        " FROM u.podcast_places s JOIN u.podcast_episodes e ON e.id = s.episode"
        " WHERE (s.played OR s.position >= ?) AND s.changed <= ? GROUP BY s.profile, e.podcast",
        (HEARD, time.time()),
    )
    c.commit()


NUMBERS = 100_000_000_000  # an episode's number for the player: above every track, below those of another server (otherserver.FOREIGN)
MOST_OF_ONE, MOST = 50, 200  # podcasts of a profile, podcasts of the server
HEARD = 30.0  # seconds of an episode: that is listening
LISTENED = 40  # days: a podcast that was not listened to for longer gets nothing ahead of time (server/episodeahead.py). The owner's number
KEEP_DAYS = 30  # one that is no longer followed
WORD_SECONDS, WORDS = 600, 5  # how long what was found can be added, and how many of a profile wait
PAGE = 50  # episodes in one answer
HOUR = 3600.0
TIDY_SECONDS = 6 * HOUR
CHECK_SECONDS = 60.0  # one podcast is looked at by hand no more often than this


class PodcastError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


SETTING = "podcasts"  # in settings.json: an experiment, off until an admin turns it on in Settings > Experimental


def is_on() -> bool:
    return renderers.load_settings().get(SETTING) is True


def ready() -> bool:
    """Whether there are podcasts here. Not: nothing of them is answered, fetched or played, and what is kept stays for when they are on again."""
    return config.METADATA_ONLINE and is_on()


def public() -> dict:
    """For Settings. `off`: why it cannot be turned on, "" when it can."""
    return {"on": is_on(), "off": "" if config.METADATA_ONLINE else config.stays_offline("To use podcasts")}


def turn_on(on: bool) -> None:
    """For player.switch_podcasts only, which ends what plays."""
    renderers.save_settings(**{SETTING: on})
    if on:
        _wake.set()


class Off(Exception):
    """Podcasts are switched off."""


class NotHere(KeyError):
    """There is no such podcast or episode, or this profile does not follow it: the answer never says which."""


def number(episode: int) -> int:
    return NUMBERS + episode


def is_one(asked: int) -> bool:
    """Whether a number is an episode's, there or not: never a track's."""
    return NUMBERS < asked < 2 * NUMBERS


def _row(asked) -> int:
    """The row of an episode's number."""
    if type(asked) is not int or not is_one(asked):
        raise NotHere
    return asked - NUMBERS


# ── what the publisher has ────────────────────────────────

NO_FEED = "No podcast was found at this address"
AGAIN = "Look at the link again first"
NAMED = 3  # feeds of one page that are tried
_FOLLOWED = "EXISTS (SELECT 1 FROM u.podcast_follows f /* every profile */ WHERE f.podcast = p.id AND f.ended IS NULL)"


def _read(address: str, known: dict[str, str] | None = None) -> tuple[outward.Answer, bytes]:
    with outward.open(address, outward.FEED, known) as answer:
        return answer, b"".join(iter(answer.read, b""))


def _address(link: str) -> str:
    """One address, one podcast: also when it is written for an app, or with http."""
    link = re.sub(r"^(?:feed|itpc|pcast):(?://(?!/))?(?=\S)", "", link.strip(), flags=re.I)
    return re.sub(r"^http://", "https://", link if "://" in link else f"https://{link}", flags=re.I)


def _find(link: str) -> tuple[str, podcastfeed.Feed, outward.Answer]:
    """(the feed's address, the feed): at this address, or named by the page there."""
    link = _address(link)
    answer, data = _read(link)
    if podcastfeed.looks_like_feed(data):
        with contextlib.suppress(podcastfeed.NoFeed):
            return link, podcastfeed.read(data), answer
        raise PodcastError(NO_FEED, 404)
    empty = None
    for named in podcastfeed.named_in(data[: outward.PAGE.most], answer.at)[:NAMED]:  # the first with something to listen to
        link = _address(named)
        with contextlib.suppress(podcastfeed.NoFeed, outward.Refused):
            answer, data = _read(link)
            feed = podcastfeed.read(data)
            if feed.episodes:
                return link, feed, answer
            empty = empty or (link, feed, answer)
    if not empty:
        raise PodcastError(NO_FEED, 404)
    return empty


_found: dict[str, tuple[str, str, float]] = {}  # word -> (profile, the feed's address, until)
_found_lock = threading.Lock()


def _online() -> None:
    if not config.METADATA_ONLINE:
        raise PodcastError("offline mode: Wax Player does not go online", 409)


def look(link) -> dict:
    """What is at an address. Nothing of it is stored but its picture (server/podcastpictures.py), and nothing is said of others who have it."""
    if not isinstance(link, str) or not link.strip():
        raise PodcastError("a link is needed")
    _online()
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
    return {
        "found": word,
        "title": feed.title,
        "author": feed.author,
        "about": feed.about,
        "episodes": len(feed.episodes),
        "art_hash": podcastpictures.soon(feed.picture),
    }


def add(found) -> dict:
    """This profile follows what `look` found."""
    _online()
    with _found_lock:
        waits = _found.get(found) if isinstance(found, str) else None
        if not waits or waits[0] != profiles.current() or waits[2] < time.time():
            raise PodcastError(AGAIN, 410)
        del _found[found]
    address = waits[1]
    _room(address)  # before it is asked for
    feed = answer = None
    if not database.query(f"SELECT 1 FROM u.podcasts p WHERE feed = ? AND {_FOLLOWED}", (address,)):  # else it is looked at each hour  # nosec B608
        try:
            answer, data = _read(address)
            feed = podcastfeed.read(data)
        except outward.Refused as e:
            with _found_lock:
                _found[found] = waits  # the word was not to blame
            raise PodcastError(str(e), 503 if e.why == "busy" else 502) from None
        except podcastfeed.NoFeed:
            raise PodcastError(NO_FEED, 404) from None
    with database.lock():
        _room(address)
        c = database.conn()
        now = time.time()
        row = c.execute("SELECT id FROM u.podcasts WHERE feed = ?", (address,)).fetchone()
        if not row and not feed:
            raise PodcastError(AGAIN, 410)  # it went away this very moment
        podcast = row["id"] if row else c.execute("INSERT INTO u.podcasts (feed, title) VALUES (?, ?)", (address, feed.title)).lastrowid
        if feed:
            _store(c, podcast, feed, answer, now)
        c.execute(
            "INSERT INTO u.podcast_follows (profile, podcast, since, first) VALUES (wax_profile(), ?, ?, ?)"
            " ON CONFLICT(profile, podcast) DO UPDATE SET ended = NULL",  # once more: with its places, and what was new stays so
            (podcast, now, _newest(c, podcast)),
        )
        c.commit()
        _wake.set()  # its picture
        return _brief(c, _mine(c, podcast))


def _room(address: str = "") -> None:
    """For the podcast at this address, or for one that is here already."""
    with database.lock():
        c = database.conn()
        others = (
            "SELECT COUNT(*) FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL"
            " AND podcast NOT IN (SELECT id FROM u.podcasts WHERE feed = ?)"
        )
        if c.execute(others, (address,)).fetchone()[0] >= MOST_OF_ONE:
            raise PodcastError(f"There can be {MOST_OF_ONE} podcasts at most: take one away first", 409)
        if address and c.execute("SELECT COUNT(*) FROM u.podcasts WHERE feed != ?", (address,)).fetchone()[0] >= MOST:
            raise PodcastError("There is no room for another podcast", 409)


def _newest(c, podcast: int) -> int:
    rows = c.execute("SELECT id, duration FROM u.podcast_episodes WHERE podcast = ? AND gone IS NULL ORDER BY place", (podcast,)).fetchall()
    found = podcastfeed.newest([podcastfeed.Episode(str(r["id"]), "", "", duration=r["duration"]) for r in rows])
    return int(found.key) if found else 0


_PLAIN = re.compile(r"[\x20-\x7e]{1,300}")


def _said(answer: outward.Answer, name: str) -> str:
    """A header that goes back to the publisher as it came, when it is one that can."""
    text = answer.headers.get(name) or ""
    return text if _PLAIN.fullmatch(text) else ""


def _store(c, podcast: int, feed: podcastfeed.Feed, answer: outward.Answer, now: float) -> None:
    podcastpictures.moved(c, c.execute("SELECT picture FROM u.podcasts WHERE id = ?", (podcast,)).fetchone()["picture"], feed.picture)
    c.execute(
        "UPDATE u.podcasts SET title = ?, author = ?, about = ?, picture = ?, etag = ?, modified = ? WHERE id = ?",
        (feed.title, feed.author, feed.about, feed.picture, _said(answer, "ETag"), _said(answer, "Last-Modified"), podcast),
    )
    _begins.pop(podcast, None)
    _working.pop(podcast, None)
    if feed.episodes:  # an empty one takes nothing away
        c.execute("UPDATE u.podcast_episodes SET gone = COALESCE(gone, ?) WHERE podcast = ?", (now, podcast))
        c.executemany(
            "INSERT INTO u.podcast_episodes (podcast, key, url, title, notes, links, published, duration, seen, place) VALUES (?,?,?,?,?,?,?,?,?,?)"
            " ON CONFLICT(podcast, key) DO UPDATE SET url = excluded.url, title = excluded.title, notes = excluded.notes, links = excluded.links,"
            " published = excluded.published, duration = CASE excluded.duration WHEN 0 THEN duration ELSE excluded.duration END,"
            " place = excluded.place, gone = NULL",
            [(podcast, e.key, e.url, e.title, e.notes, "\n".join(e.links), e.published, e.duration, now, i) for i, e in enumerate(feed.episodes)],
        )
        _tell_lines(c, podcast)
        # Those that left stay for a while, without their notes: a feed that is short for a day brings them back as they were. Not without end:
        # some publishers give every episode another name each time
        left = (
            "podcast = ? AND gone IS NOT NULL AND NOT EXISTS (SELECT 1 FROM u.podcast_places p /* every profile */ WHERE p.episode = podcast_episodes.id)"
            " AND NOT EXISTS (SELECT 1 FROM u.podcast_likes l /* every profile */ WHERE l.episode = podcast_episodes.id AND l.liked)"
            " AND NOT EXISTS (SELECT 1 FROM u.podcast_marks m /* every profile */ WHERE m.episode = podcast_episodes.id)"
            " AND NOT EXISTS (SELECT 1 FROM episode_names n JOIN u.playlist_tracks t ON t.track_path = n.name WHERE n.id = podcast_episodes.id)"
        )
        c.execute(f"UPDATE u.podcast_episodes SET notes = '', links = '' WHERE {left} AND notes || links != ''", (podcast,))  # nosec B608 - constants
        c.execute(
            f"DELETE FROM u.podcast_episodes WHERE {left} AND (gone < ? OR id NOT IN"  # nosec B608 - constants
            " (SELECT id FROM u.podcast_episodes WHERE podcast = ? AND gone IS NOT NULL ORDER BY gone DESC, place LIMIT ?))",
            (podcast, now - KEEP_DAYS * 86400, podcast, podcastfeed.MOST),
        )
    c.execute("UPDATE u.podcasts SET looked = ?, due = ?, failures = 0 WHERE id = ?", (now, now + _soon(1, 1.5), podcast))  # noqa: S311  # nosec B311


def _soon(least: float, most: float) -> float:
    """An hour or so, by chance: not all of them at once."""
    return HOUR * random.uniform(least, most)  # noqa: S311  # nosec B311


# ── looking for new episodes ──────────────────────────────


_unwritten: dict[int, float] = {}  # when one is due whose answer could not be written down: a full disk must not ask the publisher all the time


def refresh(podcast: int) -> None:
    """Reads its feed again. A feed that fails is asked less and less often, a day apart at most."""
    rows = database.query("SELECT * FROM u.podcasts WHERE id = ?", (podcast,))
    if not rows:
        return
    p = rows[0]
    feed = answer = None
    why = ""
    _unwritten[podcast] = time.time() + _soon(1, 1.5)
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
    except Exception as e:  # noqa: BLE001 - not foreseen: the others still have their turn
        why = e.__class__.__name__  # not its words, which may hold an address
    now = time.time()
    if not why:
        try:
            with database.lock():
                c = database.conn()
                if feed:
                    _store(c, podcast, feed, answer, now)
                else:  # nothing new
                    c.execute("UPDATE u.podcasts SET looked = ?, due = ?, failures = 0 WHERE id = ?", (now, now + _soon(1, 1.5), podcast))
                c.commit()
            _unwritten.pop(podcast, None)
        except Exception as e:  # noqa: BLE001
            why = e.__class__.__name__
    if why:
        with database.lock():
            c = database.conn()
            later = now + _soon(1, 1.1) * min(24, 2 ** min(p["failures"] + 1, 5))
            c.execute("UPDATE u.podcasts SET failures = failures + 1, due = ? WHERE id = ?", (later, podcast))
            c.commit()
        _unwritten.pop(podcast, None)
        log.info("podcast %d could not be read: %s", podcast, why)  # never its address


def due_step() -> bool:
    """The feed that waits longest is read, if one is due. Only of podcasts that somebody follows. None is ever due more than about a day ahead:
    one that is was put there while the clock was wrong."""
    now = time.time()
    rows = database.query(f"SELECT id FROM u.podcasts p WHERE (due <= ? OR due > ?) AND {_FOLLOWED} ORDER BY due", (now, now + 48 * HOUR))  # nosec B608 - constants
    podcast = next((r["id"] for r in rows if _unwritten.get(r["id"], 0.0) <= now), None)
    if podcast is not None:
        refresh(podcast)
    return podcast is not None


def picture_step() -> bool:
    """One picture is fetched, if one is due. Of podcasts that somebody follows."""
    rows = database.query(f"SELECT picture FROM u.podcasts p WHERE picture != '' AND {_FOLLOWED}")  # nosec B608 - constants
    if address := next((r["picture"] for r in rows if podcastpictures.due(r["picture"])), ""):
        podcastpictures.fetch(address)
    return bool(address)


_wake = threading.Event()


def start_background() -> None:
    def loop():
        tidied = time.monotonic()
        while True:
            _wake.wait(20)
            _wake.clear()
            try:
                if config.METADATA_ONLINE and ready() and (due_step() | (ready() and picture_step())):
                    _wake.set()  # perhaps there is another one
            except Exception as e:  # noqa: BLE001 - one bad feed must not end the others
                log.warning("podcasts: %s", e.__class__.__name__)  # not its words, which may hold an address
            if time.monotonic() - tidied > TIDY_SECONDS:
                tidied = time.monotonic()
                _tidy_now()

    threading.Thread(target=loop, daemon=True, name="podcasts").start()


def _tidy_now() -> None:
    """Also while podcasts are off, or nothing is asked outside: what somebody left goes after KEEP_DAYS all the same."""
    try:
        with database.lock():
            c = database.conn()
            try:
                tidy(c)
                c.commit()
            except BaseException:
                c.rollback()
                raise
    except Exception as e:  # noqa: BLE001 - the next time, then
        log.warning("podcasts: %s", e.__class__.__name__)


def check() -> dict:
    """Mine are looked at soon, not only when they are due."""
    with database.lock():
        c = database.conn()
        now = time.time()
        c.execute(
            "UPDATE u.podcasts SET due = ? WHERE due > ? AND (looked < ? OR looked > ?) AND failures = 0"
            " AND id IN (SELECT podcast FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL)",
            (now, now, now - CHECK_SECONDS, now),
        )
        c.commit()
    _wake.set()
    return {"ok": True}


def tidy(c) -> None:
    """At the start and now and then: what nobody has followed for KEEP_DAYS goes, with the places, the likes and the marks in it.
    By the profile: whoever else follows it."""
    from server import playlists, podcastmarks

    playlists.tidy(c)  # a line that went for good spares no episode
    _tell_lines(c)
    c.execute("DELETE FROM u.podcast_follows /* every profile */ WHERE ended < ?", (time.time() - KEEP_DAYS * 86400,))
    for table in ("podcast_places", "podcast_likes"):
        c.execute(
            f"DELETE FROM u.{table} /* every profile */ WHERE NOT EXISTS (SELECT 1 FROM u.podcast_episodes e"  # nosec B608 - constants
            f" JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = {table}.episode AND f.profile = {table}.profile)"
        )
    podcastmarks.tidy(c)
    c.execute(
        "DELETE FROM u.podcast_heard /* every profile */ WHERE NOT EXISTS (SELECT 1 FROM u.podcast_follows f"
        " WHERE f.podcast = podcast_heard.podcast AND f.profile = podcast_heard.profile)"
    )
    c.execute("DELETE FROM u.podcasts WHERE id NOT IN (SELECT podcast FROM u.podcast_follows /* every profile */)")
    c.execute("DELETE FROM u.podcast_episodes WHERE podcast NOT IN (SELECT id FROM u.podcasts)")
    podcastpictures.tidy(c)
    named = {outline_key(r["feed"], r["key"]) for r in c.execute("SELECT p.feed, e.key FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast")}
    gone = [(r["key"],) for r in c.execute("SELECT key FROM podcast_outlines").fetchall() if r["key"] not in named]
    c.executemany("DELETE FROM podcast_outlines WHERE key = ?", gone)
    episodelevels.tidy(named)


def outline_key(feed: str, key: str) -> str:
    """Under which an episode's outline is kept (server/episodewave.py): what it is in its feed, not its number, which can be given anew."""
    return hashlib.sha256(f"{feed}\n{key}".encode()).hexdigest()


# ── in playlists (server/playlists.py) ────────────────────

LINE = "episode:"  # what a line names instead of a file: this, and what the episode is in its feed. An older server takes it for a file that is gone


def is_line(path: str) -> str:
    """Asks in SQL whether this column names an episode: the exact shape, as a folder of music can begin with the same word."""
    return f"({path} >= '{LINE}' AND {path} < 'episode;' AND length({path}) = {len(LINE) + 64} AND instr({path}, '/') = 0)"


def episode_name(feed: str, key: str) -> str:
    return LINE + outline_key(feed, key)


def name_them(c) -> None:
    """The names of the episodes that came since. Neither the feed nor the key of one ever changes, and no number is given twice."""
    if not c.execute("SELECT 1 FROM u.podcast_episodes WHERE id > (SELECT COALESCE(MAX(id), 0) FROM episode_names) LIMIT 1").fetchone():
        return
    alone = not c.in_transaction
    c.execute(
        "INSERT OR REPLACE INTO episode_names (id, name) SELECT e.id, wax_episode_name(p.feed, e.key) FROM u.podcast_episodes e"
        " JOIN u.podcasts p ON p.id = e.podcast WHERE e.id > (SELECT COALESCE(MAX(id), 0) FROM episode_names)"
    )
    if alone:
        c.commit()


def _tell_lines(c, podcast: int | None = None) -> None:
    """The copies in the lines of playlists are as the feed says it: in those of whoever follows the podcast, and not of one that left its feed."""
    if not c.execute(f"SELECT 1 FROM u.playlist_tracks WHERE {is_line('track_path')} LIMIT 1").fetchone():  # nosec B608
        return
    name_them(c)
    c.execute(
        "UPDATE u.playlist_tracks AS t SET title = s.title, artist = s.name, album = s.name, duration = s.duration FROM ("
        "SELECT n.name AS path, f.profile, e.title, p.title AS name, e.duration FROM u.podcast_episodes e JOIN episode_names n ON n.id = e.id"
        " JOIN u.podcasts p ON p.id = e.podcast JOIN u.podcast_follows f /* every profile */ ON f.podcast = p.id AND f.ended IS NULL"
        " WHERE e.gone IS NULL AND (? IS NULL OR e.podcast = ?)) s, u.playlists l /* every profile */"
        " WHERE t.track_path = s.path AND l.id = t.playlist AND l.profile = s.profile"
        " AND (t.title, t.artist, t.album, t.duration) IS NOT (s.title, s.name, s.name, s.duration)",
        (podcast, podcast),
    )


# The lines of playlists that are episodes, and what the request's profile has of them: as long as it can still follow the podcast again
_LINES = (
    " FROM u.playlist_tracks t LEFT JOIN episode_names n ON n.name = t.track_path LEFT JOIN u.podcast_episodes e ON e.id = n.id"
    " LEFT JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = wax_profile() AND (f.ended IS NULL OR f.ended > ?)"
    " LEFT JOIN u.podcasts p ON p.id = f.podcast"
    " LEFT JOIN u.podcast_places s ON s.episode = e.id AND s.profile = wax_profile()"
    " LEFT JOIN u.podcast_likes l ON l.episode = e.id AND l.profile = wax_profile() AND l.liked"
    f" WHERE {is_line('t.track_path')} AND t.removed_at IS NULL"
)


def lines(c, playlist: str) -> list[dict]:
    """The lines of a playlist that are episodes, in their order. `why`: "" when it can be played, else "left" or "gone". The lock is held."""
    name_them(c)
    rows = c.execute(
        "SELECT t.item, t.title AS kept_title, t.artist AS kept_name, t.duration AS kept_duration, e.*, p.title AS name, p.picture, f.podcast AS known,"
        f" f.ended, l.episode IS NOT NULL AS liked, COALESCE(s.position, 0) AS position, COALESCE(s.played, 0) AS played, {_MARKS} AS marks"
        f"{_LINES} AND t.playlist = ? ORDER BY t.place",  # nosec B608 - constants
        (time.time() - KEEP_DAYS * 86400, playlist),
    ).fetchall()
    on = ready()
    out = []
    for r in map(dict, rows):
        why = "left" if not on or r["known"] is None or r["ended"] is not None else "gone" if r["gone"] else ""  # none here is cleaned away before its podcast
        out.append({**r, "why": why, "art_hash": "" if why else podcastpictures.known(r["picture"])})
    return out


def as_line(r: dict) -> dict:
    """One of `lines` as it is told. Not to be called with the database's lock held (_short)."""
    here = not r["why"]
    name = r["name"] if here else r["kept_name"]
    told = {
        "item": r["item"],
        "id": None if r["known"] is None else number(r["id"]),
        "title": r["title"] if here else r["kept_title"],
        "artist": name,
        "album": name,
        "album_id": None,
        "art_hash": r["art_hash"],
        "duration": r["duration"] if here else r["kept_duration"],
        "liked": here and bool(r["liked"]),
        "kind": "episode",
        "podcast": r["known"],
        "short_title": _short(r["known"], r["title"]) if here else r["kept_title"],
        "published": r["published"] if here else 0,
        "position": r["position"] if here else 0,
        "played": here and bool(r["played"]),
        "bookmarks": r["marks"] if here else 0,
        "can_play": here,
        "why": r["why"],
    }
    return {**told, **(_quality(r) if here else {"codec": "", "bitrate": 0, "sample_rate": 0, "bits": 0})}


def lists_with(c, asked: int) -> set[str]:
    """The playlists that have this episode: "" of what this profile does not follow, as its lines show no number either."""
    name_them(c)
    since = time.time() - KEEP_DAYS * 86400
    return {r["playlist"] for r in c.execute(f"SELECT t.playlist{_LINES} AND f.podcast IS NOT NULL AND e.id = ?", (since, asked - NUMBERS))}  # nosec B608


def for_lines(c, asked: list[int]) -> dict[int, dict]:
    """Those of these episodes that this profile can put into a playlist, as a new line says them. The lock is held."""
    found = {}
    for some in _parts(asked) if ready() else []:
        name_them(c)
        for r in c.execute(
            f"SELECT e.id, n.name AS path, e.title, p.title AS name, e.duration{_FROM} JOIN episode_names n ON n.id = e.id"
            f" JOIN u.podcasts p ON p.id = e.podcast WHERE e.gone IS NULL AND e.id IN ({','.join('?' * len(some))})",  # nosec B608 - only ?
            some,
        ):
            found[number(r["id"])] = {"path": r["path"], "title": r["title"], "artist": r["name"], "album": r["name"], "duration": r["duration"]}
    return found


# ── reading ───────────────────────────────────────────────

# No place yet, and it came after one began to follow: here, and by its own date, as an old one can come back into a feed
_NEW = "(e.gone IS NULL AND s.episode IS NULL AND (e.id = f.first OR (e.seen > f.since AND (e.published = 0 OR e.published > f.since - 86400))))"
_FROM = (
    " FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = wax_profile() AND f.ended IS NULL"
    " LEFT JOIN u.podcast_places s ON s.episode = e.id AND s.profile = wax_profile()"
    " LEFT JOIN u.podcast_likes l ON l.episode = e.id AND l.profile = wax_profile() AND l.liked"
)
_MARKS = "(SELECT COUNT(*) FROM u.podcast_marks m WHERE m.profile = wax_profile() AND m.episode = e.id)"
_SHOWN = f" AND (e.gone IS NULL OR s.episode IS NOT NULL OR l.episode IS NOT NULL OR {_MARKS})"  # one that left: for who has something in it
_WORDS = f"SELECT e.*, {_MARKS} AS marks, COALESCE(s.position, 0) AS position, COALESCE(s.played, 0) AS played, l.episode IS NOT NULL AS liked, {_NEW} AS new"  # nosec B608
_EPISODE = _WORDS + _FROM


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
    n = c.execute(
        f"SELECT COUNT(*) AS episodes, COALESCE(SUM({_NEW}), 0) AS new, COALESCE(MAX(e.published), 0) AS latest{_FROM} WHERE e.podcast = ?{_SHOWN}", (p["id"],)
    ).fetchone()  # nosec B608 - constants
    return {
        "id": p["id"],
        "title": p["title"],
        "author": p["author"],
        "art_hash": podcastpictures.known(p["picture"]),
        "episodes": n["episodes"],
        "new": n["new"],
        "latest": n["latest"],
        "trouble": p["failures"] >= 3,
    }


_begins: dict[int, tuple[str, str]] = {}  # a podcast -> its name, and what nearly all of its titles begin with; until its feed is written anew
_working: dict[int, object] = {}  # a podcast -> whoever read its titles last: taken away when they are written anew meanwhile


def _short(podcast: int, title: str) -> str:
    """The title as it is shown: without what the others say too (server/podcasttitles.py). Not to be called with the database's lock held:
    a long feed takes a moment, and everybody else would wait."""
    with database.lock():
        known = _begins.get(podcast)
        if not known:
            c = database.conn()
            row = c.execute("SELECT title FROM u.podcasts WHERE id = ?", (podcast,)).fetchone()
            if not row:
                return title  # gone since its episode was read
            titles = c.execute("SELECT title FROM u.podcast_episodes WHERE podcast = ? AND gone IS NULL", (podcast,)).fetchall()
            mine = _working[podcast] = object()
    if not known:
        known = row["title"], podcasttitles.beginning([t["title"] for t in titles], row["title"])
        with database.lock():
            if _working.get(podcast) is mine:
                _begins[podcast] = known
                del _working[podcast]
    name, begins = known
    return podcasttitles.short(title, begins, name)


def _episode(row) -> dict:
    return {
        "id": number(row["id"]),
        "podcast": row["podcast"],
        "title": row["title"],
        "short_title": _short(row["podcast"], row["title"]),
        "published": row["published"],
        "duration": row["duration"],
        "position": row["position"],
        "played": bool(row["played"]),
        "new": bool(row["new"]),
        "gone": row["gone"] is not None,
        "liked": bool(row["liked"]),
        "bookmarks": row["marks"],
        **_quality(row),
    }


def _quality(row) -> dict:
    return quality(row["size"], episodeformat.Sound(row["codec"], row["sample_rate"], row["bits"], row["lead"]), row["length"] or row["duration"])


def quality(size: int, sound: episodeformat.Sound, seconds: float) -> dict:
    """What is told of a file."""
    kbps = episodeformat.bitrate(sound.codec, size - sound.lead, seconds)
    return {"codec": sound.codec, "bitrate": kbps, "sample_rate": sound.sample_rate, "bits": sound.bits}


def saw_file(asked: int, size: int, sound: episodeformat.Sound, length: float = 0.0, whole: bool = False) -> None:
    """The file of an episode was looked at: remembered, until one of another size comes. For all who follow its podcast, so never for a play in
    private. `length`: seconds, when they were measured. `whole`: all of the file was here, else only its first bytes, which may know less."""
    with database.lock():
        c = database.conn()
        try:
            row = c.execute("SELECT size, codec, sample_rate, bits, lead, length FROM u.podcast_episodes WHERE id = ?", (asked - NUMBERS,)).fetchone()
            if row:
                before = tuple(row)
                now = (size, *sound, length)
                if before[0] == size:
                    now = (*(now if whole or not before[1] else before)[:-1], length or before[-1])
                if now != before:
                    c.execute(
                        "UPDATE u.podcast_episodes SET size = ?, codec = ?, sample_rate = ?, bits = ?, lead = ?, length = ? WHERE id = ?",
                        (*now, asked - NUMBERS),
                    )
            c.commit()
        except Exception:
            c.rollback()
            raise


def listing() -> dict:
    """Mine by name, and the episode to go on with: the last one that was begun and is not over."""
    with database.lock():
        c = database.conn()
        rows = c.execute(
            "SELECT p.* FROM u.podcasts p JOIN u.podcast_follows f ON f.podcast = p.id WHERE f.profile = wax_profile() AND f.ended IS NULL"
            " ORDER BY name_order(p.title), p.id"
        ).fetchall()
        on = c.execute(_EPISODE + " WHERE s.position > 0 AND NOT s.played ORDER BY s.changed DESC LIMIT 1").fetchone()
        mine = [_brief(c, dict(r)) for r in rows]
    return {"podcasts": mine, "go_on": _episode(on) if on else None}


def get(podcast: int, start: int = 0, only_new: bool = False, outside: bool = False) -> dict:
    """One with PAGE of its episodes, the newest first. Its whole address is told at home only: outside, the name of its server."""
    with database.lock():
        c = database.conn()
        p = _mine(c, podcast)
        rows = c.execute(
            _EPISODE
            + f" WHERE e.podcast = ?{_SHOWN}"
            + (f" AND {_NEW}" if only_new else "")
            + " ORDER BY e.gone IS NOT NULL, e.place, e.id DESC LIMIT ? OFFSET ?",
            (podcast, PAGE + 1, max(0, min(start, 1_000_000))),
        ).fetchall()
        brief = _brief(c, p)
    where = {"host": podcastfeed.host(p["feed"])} | ({} if outside else {"feed": p["feed"]})
    return {**brief, "about": p["about"], **where, "items": [_episode(r) for r in rows[:PAGE]], "more": len(rows) > PAGE}


def liked(start: int = 0) -> dict:
    """The episodes this profile likes, from all its podcasts, the last liked first."""
    with database.lock():
        c = database.conn()
        total = c.execute(f"SELECT COUNT(*){_FROM} WHERE l.liked").fetchone()[0]  # nosec B608 - constants
        rows = c.execute(
            f"{_WORDS}, p.title AS podcast_title, p.picture{_FROM} JOIN u.podcasts p ON p.id = e.podcast WHERE l.liked"  # nosec B608 - constants
            " ORDER BY l.since DESC, e.id DESC LIMIT ? OFFSET ?",
            (PAGE + 1, max(0, min(start, 1_000_000))),
        ).fetchall()
        pictures = [podcastpictures.known(r["picture"]) for r in rows]
    items = [{**_episode(r), "podcast_title": r["podcast_title"], "art_hash": a} for r, a in zip(rows, pictures, strict=True)]
    return {"total": total, "items": items[:PAGE], "more": len(rows) > PAGE}


def likes(asked: int) -> bool:
    """Whether the request's profile likes it, and follows its podcast."""
    return bool(database.query(f"SELECT 1{_FROM} WHERE e.id = ? AND l.liked", (asked - NUMBERS,)))  # nosec B608 - constants


def of_mine(asked):
    """The row of an episode this profile may see."""
    with database.lock():
        row = database.conn().execute(_EPISODE + f" WHERE e.id = ?{_SHOWN}", (_row(asked),)).fetchone()
    if not row:
        raise NotHere
    return row


def episode(asked) -> dict:
    """One with its notes, and where its links really lead."""
    from server import podcastmarks

    row = of_mine(asked)
    links = [{"url": u, "host": podcastfeed.host(u)} for u in row["links"].split("\n") if u]
    return {**_episode(row), "notes": row["notes"], "links": links, "marks": podcastmarks.of(row["id"])}


# ── playing (server/player.py) ────────────────────────────

LONG = 300.0  # seconds: an episode of that length or more is over a while before its end
CLOSING = 60.0  # which is that long: thanks, music, advertising
END_MARGIN = 5.0  # a short one: only its end
LONGEST = 360_000.0  # seconds, whatever a device says
EARLIER = 5.0  # Play goes on a little before the place


def over(position: float, duration: float) -> bool:
    """Whether an episode that got this far is played. A rule of every client, as `goes_on_at`: shared/cases/podcasts.json."""
    return duration > 0 and duration - position <= (CLOSING if duration >= LONG else END_MARGIN)


def goes_on_at(position: float, played: bool) -> float:
    return 0.0 if played else max(0.0, position - EARLIER)


def as_track(asked: int, plays: podcastrelay.File | None = None) -> dict | None:
    """An episode in the shape of a track, for the player only: for whoever is in the room, as with music. Nothing that reads a file by a
    track's number asks here (database.get_track knows no episode), so no program ever gets one. `plays`: the file
    that this player was sent, for who hears it: it may be another one than what is remembered, or none is."""
    return as_tracks({asked: plays}).get(asked)


def as_tracks(asked: dict[int, podcastrelay.File | None]) -> dict[int, dict]:
    """Many of them at once, for a queue: a number -> the episode, without those that are not there."""
    rows = []
    for some in _parts(list(asked)):
        rows += database.query(
            "SELECT e.id, e.title, e.published, e.duration, e.podcast, e.codec, e.sample_rate, e.bits, e.size, e.lead, e.length, p.title AS name, p.picture"
            f" FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast WHERE e.id IN ({','.join('?' * len(some))})",  # nosec B608 - only ?
            some,
        )
    pictures = {p: podcastpictures.known(p) for p in {r["picture"] for r in rows}}
    return {number(e["id"]): _as_track(e, pictures[e["picture"]], asked[number(e["id"])]) for e in rows}


def _parts(asked: list[int]) -> list[list[int]]:
    return [[n - NUMBERS for n in asked[i : i + 500]] for i in range(0, len(asked), 500)]


def there(asked: list[int]) -> set[int]:
    """Those of these episodes that are still known here."""
    found = set()
    for some in _parts(asked):
        found |= {number(r["id"]) for r in database.query(f"SELECT id FROM u.podcast_episodes WHERE id IN ({','.join('?' * len(some))})", some)}  # nosec B608 - only ?
    return found


def followed(asked: list[int], who: str) -> set[int]:
    """Those whose podcast this profile follows."""
    found = set()
    for some in _parts(asked):
        rows = database.query(
            "SELECT e.id FROM u.podcast_follows f JOIN u.podcast_episodes e ON e.podcast = f.podcast WHERE f.profile = ? AND f.ended IS NULL"
            f" AND e.id IN ({','.join('?' * len(some))})",  # nosec B608 - only ?
            (who, *some),
        )
        found |= {number(r["id"]) for r in rows}
    return found


def shown(asked: list[int]) -> set[int]:
    """Those that the request's profile may put into a queue or a playlist: of a podcast it follows that still has them."""
    found = set()
    for some in _parts(asked) if ready() else []:
        rows = database.query(f"SELECT e.id{_FROM} WHERE e.id IN ({','.join('?' * len(some))}) AND e.gone IS NULL", some)  # nosec B608 - only ?
        found |= {number(r["id"]) for r in rows}
    return found


def to_queue(asked: list, index: int = 0) -> tuple[list[int], int, int | None]:
    """The numbers of tracks and episodes of a request: those to queue, where the one at `index` stands among them (or the next that is there), and
    how many episodes were left out; None: no episode was among them, all is as it was asked."""
    try:
        numbers = [int(n) for n in asked]
    except OverflowError:
        raise ValueError("track_ids") from None
    if any(not 0 <= n < 2**63 for n in numbers):
        raise ValueError("track_ids")
    episodes = [n for n in numbers if is_one(n)]
    if not episodes:
        return numbers, index, None
    if any(type(n) is not int for n in asked):  # True, 1.5 or "5"
        raise ValueError("track_ids")
    there = shown(list(set(episodes)))
    kept = [i for i, n in enumerate(numbers) if not is_one(n) or n in there]
    if not kept:
        raise NotHere
    return [numbers[i] for i in kept], next((at for at, i in enumerate(kept) if i >= index), len(kept) - 1), len(numbers) - len(kept)


def places(asked: list[int]) -> dict[int, dict]:
    """How far the request's profile is in these."""
    found = {}
    for some in _parts(asked):
        rows = database.query(
            f"SELECT episode, position, played FROM u.podcast_places WHERE profile = wax_profile() AND episode IN ({','.join('?' * len(some))})",  # nosec B608 - only ?
            some,
        )
        found.update({number(r["episode"]): {"position": r["position"], "played": bool(r["played"])} for r in rows})
    return found


def _as_track(e, picture: str, plays: podcastrelay.File | None) -> dict:
    return {
        "id": number(e["id"]),
        "kind": "episode",
        "podcast": e["podcast"],
        "title": e["title"],
        "short_title": _short(e["podcast"], e["title"]),
        "published": e["published"],
        "artist": e["name"],
        "album": e["name"],
        "album_id": 0,
        "disc_no": None,
        "disc_name": "",
        "art_hash": picture,
        "duration": e["duration"],
        **(quality(plays.size, plays.sound, e["duration"]) if plays and plays.size != e["size"] else _quality(e)),
    }


def begins_at(asked: int, who: str) -> float:
    """Where Play begins an episode for this profile."""
    rows = database.query("SELECT position, played FROM u.podcast_places WHERE profile = ? AND episode = ?", (who, asked - NUMBERS))
    return goes_on_at(rows[0]["position"], bool(rows[0]["played"])) if rows else 0.0


def heard_at(asked: int, who: str) -> float:
    """When this profile's place in it was last kept: while it plays, half a minute ago at most."""
    rows = database.query("SELECT changed FROM u.podcast_places WHERE profile = ? AND episode = ?", (who, asked - NUMBERS))
    return rows[0]["changed"] if rows else 0.0


def follows(asked: int, who: str) -> bool:
    return bool(
        database.query(
            "SELECT 1 FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = ? AND f.profile = ? AND f.ended IS NULL",
            (asked - NUMBERS, who),
        )
    )


def got_elsewhere(asked: int, who: str, since: float, position: float) -> bool:
    """This profile has another place in it than `position`, said or reached somewhere else after `since`. Not when it is played: Play on one
    that is paused then goes on where it is."""
    rows = database.query("SELECT position, played, changed FROM u.podcast_places WHERE profile = ? AND episode = ?", (who, asked - NUMBERS))
    return bool(rows) and not rows[0]["played"] and rows[0]["changed"] > since and abs(rows[0]["position"] - position) > 2 * EARLIER


def keep_place(asked: int, who: str, position: float, duration: float, since: float, seen: float | None = None) -> bool:
    """How far this profile got while it played. Only in what it follows, and not over what it said by hand after `since`, or got to
    elsewhere: that it is played. The last word wins otherwise: `seen`, when the device said so (None: now), which can be a while ago for one
    that has gone silent. True when it was kept."""
    if not (math.isfinite(position) and math.isfinite(duration)):
        return False
    position, ended, now = max(0.0, min(position, LONGEST)), over(position, duration), time.time()
    with database.lock():
        c = database.conn()
        try:
            kept = c.execute(
                "INSERT INTO u.podcast_places (profile, episode, position, played, changed)"
                " SELECT f.profile, e.id, ?, ?, ? FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast"
                " WHERE e.id = ? AND f.profile = ? AND f.ended IS NULL"
                " ON CONFLICT(profile, episode) DO UPDATE SET position = excluded.position, played = excluded.played, changed = excluded.changed"
                " WHERE NOT (played AND changed > ?) AND (excluded.changed >= changed OR changed > ?)",  # later than now: the clock was set back
                (0.0 if ended else round(position, 1), ended, min(now, seen or now), asked - NUMBERS, who, since, now),
            ).rowcount
            if 1 <= duration < LONGEST:  # the feed did not say it
                c.execute("UPDATE u.podcast_episodes SET duration = ? WHERE id = ? AND duration = 0", (int(duration), asked - NUMBERS))
            c.commit()
        except Exception:
            c.rollback()
            raise
    return kept > 0


# ── told later (server/outbox.py, inside its lock and its commit) ──


def day(at: float) -> int:
    return int(at // 86_400)


def heard(c, who: str, podcast: int, at: float) -> None:
    """This profile listened to it then. Not in private listening."""
    c.execute(
        "INSERT INTO u.podcast_heard (profile, podcast, day) SELECT profile, podcast, ? FROM u.podcast_follows"
        " WHERE podcast = ? AND profile = ? AND ended IS NULL"
        " ON CONFLICT(profile, podcast) DO UPDATE SET day = excluded.day WHERE excluded.day > day OR day > ?",
        (day(min(at, time.time())), podcast, who, day(time.time())),  # one in the future: a clock was wrong
    )


def heard_now(asked: int, who: str) -> None:
    with database.lock():
        c = database.conn()
        try:
            if row := c.execute("SELECT podcast FROM u.podcast_episodes WHERE id = ?", (asked - NUMBERS,)).fetchone():
                heard(c, who, row["podcast"], time.time())
            c.commit()
        except Exception:
            c.rollback()
            raise


def anybody_follows(asked: int) -> bool:
    return bool(
        database.query(
            "SELECT 1 FROM u.podcast_episodes e JOIN u.podcast_follows f /* every profile */ ON f.podcast = e.podcast WHERE e.id = ? AND f.ended IS NULL",
            (asked - NUMBERS,),
        )
    )


def said_later(c, who: str, podcast, asked, title, published, ended: bool = False) -> int | None:
    """The row of the episode that a client means, when it is the one it was: `title` or `published` still as said, as a publisher may
    correct one of them. None: not there, or this profile does not follow it; never which. `ended`: also one it stopped following."""
    if type(asked) is not int or not is_one(asked) or type(podcast) is not int or not 0 < podcast < 2**62:
        return None
    row = c.execute(
        "SELECT e.id, e.title, e.published FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast"
        " WHERE e.id = ? AND e.podcast = ? AND f.profile = ? AND (? OR f.ended IS NULL)",
        (asked - NUMBERS, podcast, who, ended),
    ).fetchone()
    same = row and ((row["title"] == title != podcastfeed.UNTITLED) or (type(published) in (int, float) and row["published"] == published != 0))
    return row["id"] if same else None


def place_at(c, who: str, row: int, position: float, played: bool, at: float) -> bool:
    """How far this profile was at that time. The last word wins, by time: True when this was it."""
    length = c.execute("SELECT duration FROM u.podcast_episodes WHERE id = ?", (row,)).fetchone()["duration"]
    ended = played or over(position, length)
    return (
        c.execute(
            "INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(profile, episode) DO UPDATE SET position = excluded.position, played = excluded.played, changed = excluded.changed"
            " WHERE excluded.changed > changed",
            (who, row, 0.0 if ended else round(position, 1), ended, at),
        ).rowcount
        > 0
    )


# ── changes ───────────────────────────────────────────────


def address(asked, mine: bool) -> str:
    """Where an episode's file is. `mine`: only for who follows it; a player at home says nothing of who listens. It may hold somebody's key."""
    row = _row(asked)
    if not ready():
        raise NotHere
    with database.lock():
        if mine:
            of_mine(asked)
        found = database.conn().execute("SELECT url FROM u.podcast_episodes WHERE id = ?", (row,)).fetchone()
    if not found:
        raise NotHere
    return found["url"]


def mark(asked, played) -> dict:
    """Played or not, by hand. Not played: from its start, and not new again."""
    if type(played) is not bool:
        raise PodcastError("played is true or false")
    with database.lock():
        of_mine(asked)
        c = database.conn()
        c.execute(
            "INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (wax_profile(), ?, 0, ?, ?)"
            " ON CONFLICT(profile, episode) DO UPDATE SET position = 0, played = excluded.played, changed = excluded.changed",
            (_row(asked), played, time.time()),
        )
        c.commit()
    return episode(asked)


def like(asked, on: bool) -> None:
    """By hand: the last word, whatever the clock says. Taking a like back always works for who has it, also twice, and when the podcast is
    no longer followed; and one that was taken back can be given again to an episode that left its feed."""
    row, who = _row(asked), profiles.chosen(profiles.current())
    with database.lock():
        c = database.conn()
        had = c.execute("SELECT 1 FROM u.podcast_likes WHERE profile = ? AND episode = ?", (who, row)).fetchone()
        if not had:
            of_mine(asked)
        elif on and not follows(asked, who):
            raise NotHere
        c.execute("UPDATE u.podcast_likes SET changed = 0 WHERE profile = ? AND episode = ?", (who, row))
        like_at(c, who, row, on, time.time())
        c.commit()


def like_at(c, who: str, row: int, on: bool, at: float) -> bool:
    """Liked, or no longer, at that time. The last word wins, by time: True when this was it. Who follows it was looked at by the caller."""
    return (
        c.execute(
            "INSERT INTO u.podcast_likes (profile, episode, liked, since, changed) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(profile, episode) DO UPDATE SET since = CASE WHEN liked AND excluded.liked THEN since ELSE excluded.since END,"
            " liked = excluded.liked, changed = excluded.changed WHERE excluded.changed > changed",
            (who, row, on, at, at),
        ).rowcount
        > 0
    )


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
        _room()
        c = database.conn()
        if type(podcast) is int and 0 < podcast < 2**62:
            c.execute(
                "UPDATE u.podcast_follows SET ended = NULL WHERE profile = wax_profile() AND podcast = ? AND ended > ?",
                (podcast, time.time() - KEEP_DAYS * 86400),
            )
            c.commit()
        return _brief(c, _mine(c, podcast))
