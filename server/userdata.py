"""
wax-player: the owner's own data (tags, likes, plays)
Likes and plays are each profile's own, tags are shared and remember who added them (server/profiles.py).
Kept in data/user.db, apart from library.db, which is only a cache of the music files and can be deleted to rescan.
Rows are keyed by album key (folder + album title) and track path, never by internal ids, so they survive rescans.
The file is attached to the library connection as schema "u", so queries can join both.
"""

from __future__ import annotations

import time

from server import database, profiles

# The tables as they were before profiles: server/profiles.py adds the profile columns once (u.user_version 2)
USER_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.this_server (id TEXT NOT NULL);
INSERT INTO u.this_server SELECT lower(hex(randomblob(16))) WHERE NOT EXISTS (SELECT 1 FROM u.this_server);
CREATE TABLE IF NOT EXISTS u.album_tags (
    album_key TEXT NOT NULL,
    tag       TEXT NOT NULL,
    created   REAL NOT NULL,
    PRIMARY KEY (album_key, tag)
);
CREATE INDEX IF NOT EXISTS u.album_tags_tag ON album_tags(tag);

CREATE TABLE IF NOT EXISTS u.likes (
    kind    TEXT NOT NULL CHECK (kind IN ('album', 'track')),
    key     TEXT NOT NULL,             -- album key or track path
    created REAL NOT NULL,
    PRIMARY KEY (kind, key)
);

-- One row per listen that counted (half the track or 4 minutes). Title, artist and album are copied so the history
-- and the statistics survive files being renamed or removed.
CREATE TABLE IF NOT EXISTS u.plays (
    id         INTEGER PRIMARY KEY,
    track_path TEXT NOT NULL,
    album_key  TEXT NOT NULL,
    title      TEXT NOT NULL,
    artist     TEXT NOT NULL,
    album      TEXT NOT NULL,
    duration   REAL NOT NULL,
    played_at  REAL NOT NULL,
    renderer   TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS u.plays_track ON plays(track_path);
CREATE INDEX IF NOT EXISTS u.plays_album ON plays(album_key);
CREATE INDEX IF NOT EXISTS u.plays_time ON plays(played_at);

-- When each like and each tag was last changed, on or off: an unlike leaves no row above, and what a client says later
-- must not undo what was done after it. What is liked and tagged is only in the tables above.
CREATE TABLE IF NOT EXISTS u.last_changes (
    what    TEXT NOT NULL CHECK (what IN ('album', 'track', 'tag')),  -- a like of an album or a track, a tag of an album
    profile TEXT NOT NULL,             -- '' for a tag: they are everybody's
    key     TEXT NOT NULL,             -- album key or track path
    tag     TEXT NOT NULL DEFAULT '',  -- its casefold
    at      REAL NOT NULL,
    PRIMARY KEY (what, profile, key, tag)
);
CREATE INDEX IF NOT EXISTS u.last_changes_key ON last_changes(key);

-- What a track or an album was called before its folder moved, for what is said about it later under that name.
-- An album split into several has a row for each.
CREATE TABLE IF NOT EXISTS u.old_names (
    kind TEXT NOT NULL CHECK (kind IN ('album', 'track')),
    old  TEXT NOT NULL,
    new  TEXT NOT NULL,
    at   REAL NOT NULL,                -- when the old name was given up
    PRIMARY KEY (kind, old, new, at)
);
CREATE INDEX IF NOT EXISTS u.old_names_new ON old_names(kind, new);
"""

MAX_TAG_LENGTH = 40
MAX_TAGS_PER_ALBUM = 30
OLD_NAMES_DAYS = 365


def clean_tag(tag: str) -> str:
    return " ".join(str(tag).encode("utf-8", "ignore").decode().split())[:MAX_TAG_LENGTH]  # half a character is none


tags_count = 0  # changes of albums' tags since the start: server/news.py tells of them


def changed(c, what: str, profile: str, key: str, at: float, tag: str = "") -> None:
    """A like or a tag was changed at that time; the latest time stays. Inside the caller's lock."""
    global tags_count
    tags_count += what == "tag"
    c.execute(
        "INSERT INTO u.last_changes (what, profile, key, tag, at) VALUES (?, ?, ?, ?, ?)"
        " ON CONFLICT (what, profile, key, tag) DO UPDATE SET at = MAX(at, excluded.at)",
        (what, profile, key, tag.casefold(), at),
    )


def _new_names(c, kind: str, moves: list[tuple[str, str]]) -> None:
    """These tracks or albums have another name now, all at once. Older names that led to the one given up lead to the new
    one. A name that something else has now still leads on for what was said before it was given up, and one that is back
    where it was leads to itself."""
    now = time.time()
    c.execute("DELETE FROM u.old_names WHERE at < ?", (now - OLD_NAMES_DAYS * 86400,))
    news: dict[str, list[str]] = {}
    for old, new in moves:
        if old != new:
            news.setdefault(old, []).append(new)
    rows = [(old, new, now) for old in news for new in news[old]]
    for old in news:
        for before, at in c.execute("SELECT old, at FROM u.old_names WHERE kind = ? AND new = ?", (kind, old)).fetchall():
            rows += [(before, new, at) for new in news[old]]
    c.executemany("DELETE FROM u.old_names WHERE kind = ? AND new = ?", [(kind, old) for old in news])
    c.executemany(
        "INSERT OR IGNORE INTO u.old_names (kind, old, new, at) VALUES (?, ?, ?, ?)",
        [(kind, *r) for r in rows],
    )


def move_changes(c, kind: str, old: str, news: list[str]) -> None:
    """The dates of the likes and tags go along; the later one stays."""
    which = "what = 'track'" if kind == "track" else "what != 'track'"
    for new in news:
        c.execute(
            f"INSERT INTO u.last_changes (what, profile, key, tag, at) SELECT what, profile, ?, tag, at FROM u.last_changes WHERE key = ? AND {which}"  # nosec B608
            " ON CONFLICT (what, profile, key, tag) DO UPDATE SET at = MAX(at, excluded.at)",
            (new, old),
        )
    c.execute(f"DELETE FROM u.last_changes WHERE key = ? AND {which}", (old,))  # nosec B608 - constants


def move_album_keys(c, moves: dict[str, set[str]], track_keys: dict[str, str] | None = None, alive: set[str] = frozenset(), same_album: bool = False) -> None:
    """Albums whose tracks changed album (discs merged into one album, or a box split back into its albums): the
    owner's data follows. `moves`: old album key -> the keys its tracks have now; `track_keys`: track path -> its new
    key; `alive`: keys that still exist. `c` is the library connection, inside the caller's lock.
    - Plays follow their track. Plays of tracks no longer in the library go with the album's first new key.
    - Tags and the like go to every album the old one became, when the old one is gone (a split box keeps them on
      each disc). An album that still exists keeps them: a stray track leaving it takes nothing.
    - The cover the owner picked and album info found online follow only a plain merge or rename (one new album):
      the parts of a split album have other titles and are looked up again; misses and automatic picks are dropped.
    - same_album: the new one is the same album (its other copy, its new folder), not one that this joins: a cover that somebody chose
      wins there over one that was found by itself, and "Use my files" stays chosen."""
    track_keys = track_keys or {}
    for old, news in moves.items():
        news = sorted(news)
        c.executemany(
            "UPDATE u.plays /* every profile */ SET album_key = ? WHERE album_key = ? AND track_path = ?",
            [(new, old, path) for path, new in track_keys.items() if new in news],
        )
        c.executemany(
            "UPDATE u.listens /* every profile */ SET album_key = ? WHERE album_key = ? AND track_path = ?",
            [(new, old, path) for path, new in track_keys.items() if new in news],
        )
        if old in alive:
            continue
        _new_names(c, "album", [(old, new) for new in news])
        move_changes(c, "album", old, news)
        c.execute("UPDATE u.plays /* every profile */ SET album_key = ? WHERE album_key = ?", (news[0], old))
        c.execute("UPDATE u.listens /* every profile */ SET album_key = ? WHERE album_key = ?", (news[0], old))
        for new in news:
            c.execute(
                "INSERT OR IGNORE INTO u.album_tags (album_key, tag, created, added_by) SELECT ?, tag, created, added_by FROM u.album_tags WHERE album_key = ?",
                (new, old),
            )
            c.execute(
                "INSERT OR IGNORE INTO u.likes (profile, kind, key, created) SELECT profile, kind, ?, created FROM u.likes WHERE kind = 'album' AND key = ?",
                (new, old),
            )
        if len(news) == 1:
            if same_album and c.execute("SELECT 1 FROM u.album_covers WHERE album_key = ? AND auto = 0 AND digest != ''", (old,)).fetchone():
                c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND auto = 1", (news[0],))
            c.execute(
                "INSERT OR IGNORE INTO u.album_covers (album_key, digest, source, url, chosen_at, auto)"
                " SELECT ?, digest, source, url, chosen_at, auto FROM u.album_covers"
                " WHERE album_key = ? AND auto = 0 AND (digest != '' OR ?)",  # '': "Use my files", so none is looked for
                (news[0], old, same_album),
            )
            c.execute(
                "INSERT OR IGNORE INTO u.album_info (album_key, status, data, fetched_at, error)"
                " SELECT ?, status, data, fetched_at, error FROM u.album_info WHERE album_key = ? AND status = 'found'",
                (news[0], old),
            )
            c.execute(
                "INSERT OR IGNORE INTO u.album_discogs (album_key, kind, discogs_id, checked_at)"
                " SELECT ?, kind, discogs_id, checked_at FROM u.album_discogs WHERE album_key = ? AND kind != ''",
                (news[0], old),
            )
            c.execute(
                "INSERT OR IGNORE INTO u.album_labels (album_key, mbid, labels, released, checked_at)"
                " SELECT ?, mbid, labels, released, checked_at FROM u.album_labels WHERE album_key = ? AND labels != '[]'",
                (news[0], old),
            )
        c.execute("DELETE FROM u.album_tags WHERE album_key = ?", (old,))
        c.execute("DELETE FROM u.likes /* every profile */ WHERE kind = 'album' AND key = ?", (old,))
        c.execute("DELETE FROM u.album_covers WHERE album_key = ?", (old,))
        c.execute("DELETE FROM u.album_info WHERE album_key = ?", (old,))
        c.execute("DELETE FROM u.album_discogs WHERE album_key = ?", (old,))
        c.execute("DELETE FROM u.album_labels WHERE album_key = ?", (old,))
        c.execute("DELETE FROM u.album_loudness WHERE album_key = ?", (old,))  # other tracks now: measured again


def move_tracks(c, moves: dict[str, str]) -> None:
    """What tracks have (likes, plays, listens, places in playlists) goes to the same tracks under another name: of a folder renamed, or of the
    copy kept when another goes away. `moves`: track path -> its new one, all at once: files numbered anew take each other's names.
    `c` is the library connection, inside the caller's lock."""
    moves = {old: new for old, new in moves.items() if old != new}
    _new_names(c, "track", list(moves.items()))
    if moves.keys() & set(moves.values()):  # by way of a name that no file has
        _move_tracks(c, {old: f"{old}\x1fmoving" for old in moves})
        moves = {f"{old}\x1fmoving": new for old, new in moves.items()}
    _move_tracks(c, moves)


def _move_tracks(c, moves: dict[str, str]) -> None:
    for old, new in moves.items():
        c.execute(
            "INSERT OR IGNORE INTO u.likes (profile, kind, key, created) SELECT profile, kind, ?, created FROM u.likes WHERE kind = 'track' AND key = ?",
            (new, old),
        )
        move_changes(c, "track", old, [new])
        c.execute("DELETE FROM u.likes /* every profile */ WHERE kind = 'track' AND key = ?", (old,))
        c.execute("UPDATE u.plays /* every profile */ SET track_path = ? WHERE track_path = ?", (new, old))
        c.execute("UPDATE u.listens /* every profile */ SET track_path = ? WHERE track_path = ?", (new, old))
        c.execute("UPDATE u.playlist_tracks SET track_path = ? WHERE track_path = ?", (new, old))
        c.execute("UPDATE OR IGNORE u.album_set_tracks SET track_path = ? WHERE track_path = ?", (new, old))
        c.execute("DELETE FROM u.album_set_tracks WHERE track_path = ?", (old,))
        c.execute("UPDATE OR IGNORE u.track_edits SET track_path = ? WHERE track_path = ?", (new, old))
        c.execute("DELETE FROM u.track_edits WHERE track_path = ?", (old,))


# ── tags ──────────────────────────────────────────────────


def album_key(album_id: int) -> str:
    rows = database.query("SELECT key FROM albums WHERE id = ?", (album_id,))
    if not rows:
        raise KeyError("album not found")
    return rows[0]["key"]


def _as_written(c, key: str, tag: str) -> str:
    """The tag as other albums have it: "Late Night" is their "late night", not a second tag. (What a client tells
    later stays as it was told: `tag_at`.)"""
    r = c.execute(
        "SELECT t.tag FROM u.album_tags t JOIN albums a ON a.key = t.album_key WHERE a.key != ? AND one_case(t.tag) = ?"  # what is shown (`all_tags`)
        " GROUP BY t.tag ORDER BY COUNT(*) DESC, t.tag LIMIT 1",
        (key, database.one_case(tag)),
    ).fetchone()
    return r["tag"] if r else tag


def set_album_tags(album_id: int, tags: list[str]) -> list[str]:
    """The album's tags become `tags`: the ones already there keep who added them, new ones are the request's profile's."""
    key = album_key(album_id)
    clean: list[str] = []
    for t in tags:
        t = clean_tag(t)
        if t and t.casefold() not in {c.casefold() for c in clean}:
            clean.append(t)
    clean = clean[:MAX_TAGS_PER_ALBUM]
    now = time.time()
    with database.lock():
        c = database.conn()
        have = {r[0]: r for r in c.execute("SELECT tag, created, added_by FROM u.album_tags WHERE album_key = ?", (key,))}
        clean = [t if t in have else _as_written(c, key, t) for t in clean]
        c.execute("DELETE FROM u.album_tags WHERE album_key = ?", (key,))
        rows = [(key, t, have[t][1], have[t][2]) if t in have else (key, t, now, profiles.current()) for t in clean]
        c.executemany("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", rows)
        for t in set(have) ^ set(clean):  # added or taken away
            changed(c, "tag", "", key, now, t)
        c.commit()
    return clean


def _tags_of(c, key: str) -> dict[str, list]:
    """casefold -> the rows of an album's tags that are the same tag"""
    out: dict[str, list] = {}
    for r in c.execute("SELECT tag, created FROM u.album_tags WHERE album_key = ?", (key,)):
        out.setdefault(r["tag"].casefold(), []).append(r)
    return out


def _tag_changed(c, key: str, tag: str, same: list) -> float:
    return max([_last_change(c, "tag", "", key, tag), *(r["created"] for r in same)])


def tag_fits(c, key: str, tag: str, at: float) -> bool:
    """Whether this tag can be added: it is there, there is room, or it changes nothing any more."""
    tags = _tags_of(c, key)
    same = tags.get(tag.casefold(), [])
    return bool(same) or len(tags) < MAX_TAGS_PER_ALBUM or at <= _tag_changed(c, key, tag, same)


def tag_at(c, who: str, key: str, tag: str, on: bool, at: float) -> bool:
    """A tag added or taken away at that time and told later: False when something later was done about it already, or
    there is no room. Inside the caller's lock."""
    same = _tags_of(c, key).get(tag.casefold(), [])
    if at <= _tag_changed(c, key, tag, same) or (on and not tag_fits(c, key, tag, at)):
        return False
    changed(c, "tag", "", key, at, tag)
    if on and not same:
        c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", (key, tag, at, who))
    if not on:
        c.executemany("DELETE FROM u.album_tags WHERE album_key = ? AND tag = ?", [(key, r["tag"]) for r in same])
    return True


def all_tags() -> list[dict]:
    """Tags in use, with how many albums of the current library carry them (most used first)."""
    return database.query(
        "SELECT t.tag, COUNT(a.id) AS count FROM u.album_tags t JOIN albums a ON a.key = t.album_key GROUP BY t.tag ORDER BY count DESC, t.tag COLLATE NOCASE"
    )


# ── likes ─────────────────────────────────────────────────


LIKES_SAID = 30  # of each profile, for what is on screen elsewhere: a device away for longer reads them with its next page
_said: dict[str, list[dict]] = {}
_said_last = 0


def _say(who: str, kind: str, item_id: int, liked: bool) -> None:
    """With the database's lock held. The numbers go up, also over a restart of the server."""
    global _said_last
    _said_last = max(_said_last + 1, int(time.time() * 1000))
    before = [s for s in _said.get(who, []) if (s["kind"], s["id"]) != (kind, item_id)]
    _said[who] = [*before, {"n": _said_last, "kind": kind, "id": item_id, "liked": liked}][-LIKES_SAID:]


def likes_said(who: str) -> list[dict]:
    """The last likes of this person, the newest last: /api/player carries them, so that each screen shows a like made on another."""
    return _said.get(who, [])


def say(c, who: str, kind: str, key: str, liked: bool) -> None:
    """A like that came by its key, for the open pages, if it is in the library; an episode's by its number. With the database's lock held."""
    if kind == "episode":
        return _say(who, kind, int(key), liked)
    sql = "SELECT id FROM albums WHERE key = ?" if kind == "album" else "SELECT id FROM tracks WHERE path = ?"
    r = c.execute(sql, (key,)).fetchone()
    if r:
        _say(who, kind, r["id"], liked)


def _last_change(c, what: str, profile: str, key: str, tag: str = "") -> float:
    r = c.execute("SELECT at FROM u.last_changes WHERE what = ? AND profile = ? AND key = ? AND tag = ?", (what, profile, key, tag.casefold())).fetchone()
    return r["at"] if r else 0.0


def like_at(c, who: str, kind: str, key: str, liked: bool, at: float) -> bool:
    """A like or an unlike made at that time and told later: False when something later was done about it already.
    Inside the caller's lock."""
    r = c.execute("SELECT created FROM u.likes WHERE profile = ? AND kind = ? AND key = ?", (who, kind, key)).fetchone()
    if at <= max(_last_change(c, kind, who, key), r["created"] if r else 0.0):
        return False
    changed(c, kind, who, key, at)
    if liked:
        c.execute("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, ?, ?, ?)", (who, kind, key, at))
    else:
        c.execute("DELETE FROM u.likes WHERE profile = ? AND kind = ? AND key = ?", (who, kind, key))
    return True


def set_like(kind: str, item_id: int, liked: bool) -> bool:
    if kind == "episode":
        from server import podcasts

        with database.lock():
            podcasts.like(item_id, liked)
            _say(profiles.chosen(profiles.current()), kind, item_id, liked)
        return liked
    if kind == "album":
        key = album_key(item_id)
    elif kind == "track":
        rows = database.query("SELECT path FROM tracks WHERE id = ?", (item_id,))
        if not rows:
            raise KeyError("track not found")
        key = rows[0]["path"]
    else:
        raise ValueError("kind must be album, track or episode")
    now = time.time()
    with database.lock():
        c = database.conn()
        who = profiles.chosen(profiles.current())  # with the lock held: a profile removed meanwhile gets nothing any more
        changed(c, kind, who, key, now)
        if liked:
            c.execute("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, ?, ?, ?)", (who, kind, key, now))
        else:
            c.execute("DELETE FROM u.likes WHERE profile = ? AND kind = ? AND key = ?", (who, kind, key))
        c.commit()
        _say(who, kind, item_id, liked)
    return liked


def liked_tracks() -> list[dict]:
    """Liked tracks still in the library, most recently liked first."""
    return database.query(
        f"SELECT t.id, {database.TITLE} AS title, {database.ARTIST} AS artist, t.duration, t.album_id, a.title AS album, a.art_hash"  # nosec B608 - a constant
        " FROM u.likes l JOIN tracks t ON t.path = l.key JOIN albums a ON a.id = t.album_id"
        " WHERE l.profile = wax_profile() AND l.kind = 'track' ORDER BY l.created DESC"
    )


# ── plays ─────────────────────────────────────────────────


def counts_as_play(listened: float, duration: float) -> bool:
    """Last.fm rule: half the track or 4 minutes, whichever comes first; tracks under 30 s never count."""
    if duration and duration < 30:
        return False
    return listened >= min(duration / 2 if duration else 240, 240)


def record_play(track_id: int, renderer: str = "", profile: str = profiles.MAIN, listen_id: int | None = None) -> None:
    """A play that counted, for `profile` (who put the track in the queue); `listen_id`: the listen it is part of."""
    rows = database.query(
        f"SELECT t.path, {database.TITLE} AS title, {database.ARTIST} AS artist, t.duration, {database.HOME_KEY} AS key, {database.ALBUM} AS album"  # nosec B608 - a constant
        " FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE t.id = ?",
        (track_id,),
    )
    if not rows:
        return
    r = rows[0]
    with database.lock():
        c = database.conn()
        profile = profiles.chosen(profile)  # with the lock held: it may have been removed meanwhile
        c.execute(
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, renderer, profile, listen_id)"
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (r["path"], r["key"], r["title"], r["artist"], r["album"], r["duration"], time.time(), renderer, profile, listen_id),
        )
        c.commit()


def stats(days: int | None = None, limit: int = 20) -> dict:
    """The request's profile's listening statistics, over everything or the last `days` days."""
    since = time.time() - days * 86400 if days else 0
    # a track still in the library shows the artist and album it has there now: its album may have been corrected since
    artist = f"CASE WHEN t.id IS NULL THEN p.artist ELSE {database.ARTIST} END"
    one = database.query(
        "SELECT COUNT(*) AS plays, COALESCE(SUM(p.duration), 0) AS seconds, COUNT(DISTINCT p.track_path) AS tracks,"
        f" COUNT(DISTINCT COALESCE(d.album_key, p.album_key)) AS albums, COUNT(DISTINCT one_case({artist})) AS artists, MIN(played_at) AS first"  # nosec B608 - a constant
        " FROM u.plays p LEFT JOIN set_discs d ON d.disc_key = p.album_key LEFT JOIN tracks t ON t.path = p.track_path"
        " WHERE p.profile = wax_profile() AND played_at >= ?",
        (since,),
    )[0]
    top_albums = database.query(
        "SELECT COALESCE(d.album_key, p.album_key) AS key, COALESCE(a.title, MAX(p.album)) AS album,"
        " COUNT(*) AS plays, a.id, a.artist, a.art_hash FROM u.plays p LEFT JOIN set_discs d ON d.disc_key = p.album_key"
        " LEFT JOIN albums a ON a.key = COALESCE(d.album_key, p.album_key) WHERE p.profile = wax_profile() AND p.played_at >= ?"
        " GROUP BY COALESCE(d.album_key, p.album_key) ORDER BY plays DESC, MAX(p.played_at) DESC LIMIT ?",
        (since, limit),
    )
    top_tracks = database.query(
        f"SELECT p.track_path, MAX(COALESCE({database.TITLE}, p.title)) AS title, MAX({artist}) AS artist,"  # nosec B608 - constants
        f" COALESCE({database.ALBUM}, MAX(p.album)) AS album, COUNT(*) AS plays, t.id, t.album_id, a.art_hash"
        " FROM u.plays p LEFT JOIN tracks t ON t.path = p.track_path"
        " LEFT JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE p.profile = wax_profile() AND p.played_at >= ?"
        " GROUP BY p.track_path ORDER BY plays DESC, MAX(p.played_at) DESC LIMIT ?",
        (since, limit),
    )
    top_artists = database.query(
        # one artist also when two albums write the name with other capital letters: called as it was played most (SQLite takes MAX's row)
        "SELECT artist, plays, tracks FROM (SELECT artist, SUM(plays) AS plays, SUM(tracks) AS tracks, MAX(plays) FROM ("
        f"SELECT artist, COUNT(*) AS plays, COUNT(DISTINCT track_path) AS tracks FROM (SELECT {artist} AS artist, p.track_path"  # nosec B608 - a constant
        " FROM u.plays p LEFT JOIN tracks t ON t.path = p.track_path WHERE p.profile = wax_profile() AND p.played_at >= ?)"
        " WHERE artist != '' GROUP BY artist) GROUP BY one_case(artist)) ORDER BY plays DESC LIMIT ?",
        (since, limit),
    )
    recent = database.query(
        f"SELECT COALESCE({database.TITLE}, p.title) AS title, {artist} AS artist,"  # nosec B608 - constants
        f" COALESCE({database.ALBUM}, p.album) AS album, p.played_at, t.id, t.album_id, a.art_hash"
        " FROM u.plays p LEFT JOIN tracks t ON t.path = p.track_path LEFT JOIN albums a ON a.id = t.album_id"
        " LEFT JOIN set_discs d ON d.disc_key = t.home_key"
        " WHERE p.profile = wax_profile() ORDER BY p.played_at DESC LIMIT ?",
        (limit,),
    )
    for row in top_albums + top_tracks:
        row.pop("key", None)
        row.pop("track_path", None)
    return {"days": days, "totals": one, "top_albums": top_albums, "top_tracks": top_tracks, "top_artists": top_artists, "recent": recent}
