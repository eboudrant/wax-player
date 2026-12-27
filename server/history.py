"""
wax-player: listening history, one row per listen (u.listens in data/user.db)
Every time a track starts playing from our queue a row is opened; while it plays it is updated (seconds heard,
position) at most every 30 s, and it is closed when the track ends, is skipped, or playback stops. Title, artist,
album, genre and format are copied, so the history and its statistics survive files being renamed or removed.
The "plays" table (Last.fm rule: half the track or 4 minutes) stays as it is; `counted` marks the listens that are plays.
Each listen is a profile's (server/profiles.py): the one who put the track in the queue. Reading is the request's profile's.

The history goes by `began`, when the sound began, not by the order the rows were written in: a client may tell of a listen
later. `started_at` cannot say it: for a track that went on at minute 30 it is 30 minutes too early.

Outcomes: finished (reached the end), skipped (another track was started before the end), stopped (Stop, a long
pause, another source on the device, the device gone). "playing" is the open row of the current listen.
"""

from __future__ import annotations

import time

from server import database, profiles, renderers, userdata

# As it was before profiles: server/profiles.py adds the profile column once (u.user_version 2)
LISTENS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.listens (
    id          INTEGER PRIMARY KEY,
    track_path  TEXT NOT NULL,
    album_key   TEXT NOT NULL,
    title       TEXT NOT NULL,
    artist      TEXT NOT NULL,
    album       TEXT NOT NULL,
    genre       TEXT NOT NULL DEFAULT '',
    year        INTEGER NOT NULL DEFAULT 0,
    codec       TEXT NOT NULL DEFAULT '',
    sample_rate INTEGER NOT NULL DEFAULT 0,
    bits        INTEGER NOT NULL DEFAULT 0,
    duration    REAL NOT NULL DEFAULT 0,
    started_at  REAL NOT NULL,
    ended_at    REAL NOT NULL,
    position    REAL NOT NULL DEFAULT 0,   -- where it stopped (seconds into the track)
    listened    REAL NOT NULL DEFAULT 0,   -- seconds actually heard
    outcome     TEXT NOT NULL DEFAULT 'playing',
    counted     INTEGER NOT NULL DEFAULT 0,
    renderer    TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS u.listens_started ON listens(started_at);
CREATE INDEX IF NOT EXISTS u.listens_track ON listens(track_path);
CREATE INDEX IF NOT EXISTS u.listens_album ON listens(album_key);
"""

OUTCOMES = ("playing", "finished", "skipped", "stopped")
SAVE_EVERY = 30.0  # seconds between updates of the open row
END_MARGIN = 5.0  # seconds before the end of a track where one that stops has finished it
PASS_THROUGH = 5.0  # a track skipped before this many seconds was only passed through (Back, Next): not kept
ROW_BYTES = 360  # disk per listen, indexes included (measured), for the size shown in Settings and the limit
LIMITS_MB = (0, 10, 25, 50, 100, 250)  # 0: no limit

_cut: list[int] = []  # the listens that were open when the server stopped: a device may be in the middle of one still


def setup(c) -> None:
    """Create the table; once, copy the plays recorded before this history existed (one finished listen each).
    u.user_version marks the copy as done, so a history emptied later is never filled again with old plays."""
    c.executescript(LISTENS_SCHEMA)
    if c.execute("PRAGMA u.user_version").fetchone()[0] < 1:
        c.execute(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, duration, started_at, ended_at, position,"
            " listened, outcome, counted, renderer)"
            # a play was recorded when it counted: half the track or 4 minutes in (Last.fm rule), so it started that
            # much earlier; what came after is not known, it is taken as heard to the end
            " SELECT track_path, album_key, title, artist, album, duration, played_at - MIN(duration / 2, 240),"
            " played_at - MIN(duration / 2, 240) + duration, duration, duration, 'finished', 1, renderer"
            " FROM u.plays /* before profiles: every profile */ ORDER BY played_at"
        )
        c.execute("PRAGMA u.user_version = 1")
    # rows left open by a crash or a restart: the listen stopped where it was last saved
    _cut[:] = [r[0] for r in c.execute("SELECT id FROM u.listens /* every profile */ WHERE outcome = 'playing' ORDER BY id DESC LIMIT 100")]
    c.execute("UPDATE u.listens /* every profile */ SET outcome = 'stopped' WHERE outcome = 'playing'")
    c.commit()


def setup_began(c) -> None:
    """At every start: rows without `began`, all of them the first time, and those an older version wrote after "Go back".
    In one transaction: stopped half way, the file is left as it was."""
    try:
        c.execute("BEGIN")
        if "began" not in {r[1] for r in c.execute("PRAGMA u.table_info(listens)")}:
            c.execute("ALTER TABLE u.listens ADD COLUMN began REAL")
        if c.execute("SELECT 1 FROM u.listens /* every profile */ WHERE began IS NULL LIMIT 1").fetchone():
            rows = c.execute("SELECT id, profile, began, started_at, ended_at FROM u.listens /* every profile */ ORDER BY id").fetchall()
            c.executemany("UPDATE u.listens /* every profile: by id */ SET began = ? WHERE id = ?", _in_order([tuple(r) for r in rows]))
        c.execute("CREATE INDEX IF NOT EXISTS u.listens_profile_began ON listens(profile, began)")
        c.execute("COMMIT")
    except BaseException:
        c.execute("ROLLBACK")
        raise


def _in_order(rows: list[tuple]) -> list[tuple[float, int]]:
    """(began, id) for the rows (id, profile, began, started_at, ended_at) that have none: times that keep each profile's
    rows in the order they were written in. The latest start up to that row, but no later than the earliest end from it
    on: both only grow from row to row, also over a clock that was wrong for a while. And never before a row that has its
    time already."""
    end_from: dict[int, float] = {}
    ends: dict[str, float] = {}
    for n, who, began, _started, ended in reversed(rows):
        if began is None:
            ends[who] = end_from[n] = min(ended, ends.get(who, ended))
    out, start, had = [], {}, {}
    for n, who, began, started, _ended in rows:
        if began is None:
            start[who] = max(started, start.get(who, started))
            t = min(start[who], end_from[n])
            out.append((max(t, had.get(who, t)), n))
        else:
            had[who] = max(began, had.get(who, began))
    return out


def open_listen(track_id: int, position: float, renderer: str, profile: str = profiles.MAIN) -> int | None:
    """A listen starts, in `profile`'s history (who put the track in the queue)."""
    rows = database.query(
        f"SELECT t.path, t.title, {database.ARTIST} AS artist, t.genre, t.year, t.codec, t.sample_rate, t.bits, t.duration, "
        f" {database.HOME_KEY} AS key, COALESCE(d.title, a.title) AS album, a.genre AS album_genre, a.year AS album_year"  # nosec B608 - a constant
        " FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE t.id = ?",
        (track_id,),
    )
    if not rows:
        return None
    r = rows[0]
    now = time.time()
    with database.lock():
        c = database.conn()
        profile = profiles.chosen(profile)  # with the lock held: it may have been removed meanwhile
        # never before the listens already there: a clock set back or wrong for a while does not change their order
        latest = c.execute("SELECT MAX(began) FROM u.listens WHERE profile = ?", (profile,)).fetchone()[0]
        began = max(now, latest or now)
        cur = c.execute(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, genre, year, codec, sample_rate, bits, duration,"
            " started_at, ended_at, position, renderer, profile, began) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (
                r["path"], r["key"], r["title"], r["artist"], r["album"], r["genre"] or r["album_genre"] or "", r["year"] or r["album_year"] or 0,
                r["codec"] or "", r["sample_rate"] or 0, r["bits"] or 0, r["duration"] or 0, now - position, now, position, renderer, profile, began,
            ),
        )  # fmt: skip
        c.commit()
        return cur.lastrowid


def add_listen(c, told: dict, who: str, began: float, ended: float, start: float, position: float, heard: float, outcome: str, device: str) -> None:
    """A listen that is over, told later by a client (server/outbox.py), and the play it may be. `told`: the track's path, and
    its texts for one that is no longer in the library. Inside the caller's lock."""
    r = c.execute(
        f"SELECT t.path, t.title, {database.ARTIST} AS artist, t.genre, t.year, t.codec, t.sample_rate, t.bits, t.duration, "
        f" {database.HOME_KEY} AS key, COALESCE(d.title, a.title) AS album, a.genre AS album_genre, a.year AS album_year"  # nosec B608 - a constant
        " FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE t.path = ?",
        (told["path"],),
    ).fetchone()
    t = {"genre": "", "album_genre": "", "year": 0, "album_year": 0, "codec": "", "sample_rate": 0, "bits": 0, **told, **(dict(r) if r else {})}
    duration = t["duration"] or told["duration"]
    counted = userdata.counts_as_play(heard, duration)
    if duration and position >= duration - END_MARGIN:
        outcome = "finished"  # as for what the server plays
    if outcome == "skipped" and heard < PASS_THROUGH and not counted:
        return  # only passed through
    cur = c.execute(
        "INSERT INTO u.listens (track_path, album_key, title, artist, album, genre, year, codec, sample_rate, bits, duration, started_at,"
        " ended_at, position, listened, outcome, counted, renderer, profile, began) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        (
            t["path"], t["key"], t["title"], t["artist"], t["album"], t["genre"] or t["album_genre"] or "", t["year"] or t["album_year"] or 0,
            t["codec"] or "", t["sample_rate"] or 0, t["bits"] or 0, duration, began - start, ended, position, heard, outcome, int(counted), device, who, began,
        ),
    )  # fmt: skip
    if counted:
        at = min(ended, began + min(duration / 2 if duration else 240, 240))  # when it became one
        c.execute(
            "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, renderer, profile, listen_id)"
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (t["path"], t["key"], t["title"], t["artist"], t["album"], duration, at, device, who, cur.lastrowid),
        )


def update_listen(listen_id: int, position: float, listened: float, counted: bool, outcome: str = "playing") -> None:
    with database.lock():
        c = database.conn()
        c.execute(
            "UPDATE u.listens /* every profile: by id */ SET ended_at = ?, position = ?, listened = ?, counted = ?, outcome = ? WHERE id = ?",
            (time.time(), position, listened, int(counted), outcome, listen_id),
        )
        c.commit()
    if outcome != "playing":
        prune()


def discard(listen_id: int) -> None:
    with database.lock():
        c = database.conn()
        c.execute("DELETE FROM u.listens /* every profile: by id */ WHERE id = ?", (listen_id,))
        c.commit()


# ── reading ───────────────────────────────────────────────


def _rows(where: str, args: tuple, limit: int) -> list[dict]:
    """The request's profile's listens, with the artist and album the library shows now, or as they were then for a track
    no longer in it."""
    return database.query(
        f"SELECT l.id, l.title, CASE WHEN t.id IS NULL THEN l.artist ELSE {database.ARTIST} END AS artist,"  # nosec B608 - a constant
        " COALESCE(d.title, a.title, l.album) AS album, l.duration, l.started_at, l.ended_at, l.position, l.listened, l.outcome,"
        " l.renderer, t.id AS track_id, a.id AS album_id, a.art_hash"
        " FROM u.listens l LEFT JOIN tracks t ON t.path = l.track_path LEFT JOIN albums a ON a.id = t.album_id"
        " LEFT JOIN set_discs d ON d.disc_key = t.home_key"
        f" WHERE l.profile = wax_profile(){where} ORDER BY l.began DESC, l.id DESC LIMIT ?",  # nosec B608 - `where` is one of the fixed clauses of this module
        (*args, limit),
    )


def _before(listen_id: int) -> tuple[str, tuple]:
    """The listens before that one. One that is gone (the size limit, only passed through) leaves its number: by that, then."""
    r = database.query("SELECT began FROM u.listens /* every profile: by id */ WHERE id = ?", (listen_id,))
    return (" AND (l.began, l.id) < (?, ?)", (r[0]["began"], listen_id)) if r else (" AND l.id < ?", (listen_id,))


def page(before: int | None = None, limit: int = 50) -> dict:
    """Newest first; `before` is the id of the last row already shown."""
    limit = max(1, min(int(limit), 200))
    items = _rows(*_before(before), limit) if before else _rows("", (), limit)
    return {"items": items, "next_before": items[-1]["id"] if len(items) == limit else None}


def get(listen_id: int) -> dict | None:
    rows = _rows(" AND l.id = ?", (listen_id,), 1)
    return rows[0] if rows else None


def previous_playable(before_id: int | None, skip_track: int | None = None) -> dict | None:
    """The latest listen before `before_id` whose track is still in the library (Back past the start of the queue).
    Several listens of the same track in a row count as one step."""
    where, args = _before(before_id) if before_id else ("", ())
    rows = _rows(" AND t.id IS NOT NULL" + where, args, 50)
    for r in rows:
        if r["track_id"] != skip_track:
            return r
    return None


def resume_point(track_id: int, profile: str = profiles.MAIN) -> float:
    """Where `profile`'s last listen of this track stopped, if it stopped part way (0 when it finished or never played)."""
    # "+": by the index of the track; else SQLite reads the profile's whole history, newest first, until it finds one
    rows = database.query(
        "SELECT l.position, l.duration, l.outcome FROM u.listens l JOIN tracks t ON t.path = l.track_path"
        " WHERE l.profile = ? AND t.id = ? ORDER BY +l.began DESC, l.id DESC LIMIT 1",
        (profile, track_id),
    )
    if not rows or rows[0]["outcome"] not in ("stopped", "playing"):
        return 0.0
    pos, dur = rows[0]["position"], rows[0]["duration"]
    return pos if 10 <= pos < (dur or 0) - 10 else 0.0


def cut_at(track_id: int, renderer: str, profile: str = profiles.MAIN) -> float:
    """When the last start of the server cut off this device's listen of that track, as last saved. 0: it was not in one, or nothing is written
    down of it (incognito)."""
    ids = tuple(_cut)
    rows = ids and database.query(
        "SELECT MAX(l.ended_at) AS at FROM u.listens l JOIN tracks t ON t.path = l.track_path WHERE +l.profile = ? AND t.id = ? AND l.renderer = ?"
        f" AND l.id IN ({','.join('?' * len(ids))})",  # nosec B608 - placeholders only
        (profile, track_id, renderer, *ids),
    )
    return (rows[0]["at"] or 0.0) if rows else 0.0


def cut_off(track_id: int, position: float, renderer: str, profile: str = profiles.MAIN) -> dict | None:
    """The listen that the last start of the server cut off, when the device is still in it: {"id", "listened", "counted", "ended_at"}.
    Not one that had ended by itself, and not when the device is before the place where it was: the track plays anew."""
    ids = tuple(_cut)
    if not ids:
        return None
    rows = database.query(
        "SELECT l.id, l.position, l.listened, l.counted, l.ended_at FROM u.listens l JOIN tracks t ON t.path = l.track_path"
        " WHERE +l.profile = ? AND t.id = ? AND l.renderer = ?"
        f" AND l.id IN ({','.join('?' * len(ids))})",  # nosec B608 - placeholders only
        (profile, track_id, renderer, *ids),
    )
    if not rows or position < rows[0]["position"] - 2:  # 2: a device says whole seconds, or late ones
        return None
    _cut.remove(rows[0]["id"])
    return rows[0]


# ── size limit (Settings) ─────────────────────────────────


def limit_mb() -> int:
    v = renderers.load_settings().get("history_limit_mb", 0)
    return v if v in LIMITS_MB else 0


def set_limit_mb(mb: int) -> dict:
    if mb not in LIMITS_MB:
        raise ValueError(f"limit must be one of {LIMITS_MB}")
    renderers.save_settings(history_limit_mb=mb)
    prune()
    return usage()


def usage() -> dict:
    r = database.query("SELECT COUNT(*) AS n, MIN(started_at) AS first FROM u.listens /* every profile: the disk used */")[0]
    return {"listens": r["n"], "bytes": r["n"] * ROW_BYTES, "first": r["first"], "limit_mb": limit_mb(), "limits_mb": list(LIMITS_MB)}


def prune() -> int:
    """Remove the oldest listens beyond the size limit (the plays counted per track stay in u.plays). The limit is for
    each profile, so one who listens a lot never pushes out another's history."""
    mb = limit_mb()
    if not mb:
        return 0
    keep = int(mb * 1_000_000 / ROW_BYTES)
    removed = 0
    with database.lock():
        c = database.conn()
        for profile, n in c.execute("SELECT profile, COUNT(*) FROM u.listens GROUP BY profile").fetchall():
            if n > keep:
                c.execute(
                    "DELETE FROM u.listens WHERE id IN (SELECT id FROM u.listens WHERE profile = ? ORDER BY began, id LIMIT ?)",
                    (profile, n - keep),
                )
                removed += n - keep
        c.commit()
    return removed
