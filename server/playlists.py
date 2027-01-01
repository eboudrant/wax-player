"""
wax-player: playlists
Each belongs to one profile, and only that one sees it: for any other it is not there. At home that is order, not a lock: whoever chooses
the profile sees its playlists, as with the likes.

Kept in user.db, so in every backup. A line names its track by path, as a like does, and follows it when its folder is renamed or moved, when
a duplicate copy goes away, when accents are spelled the other way, and (`follow`) what an older version of wax-player moved meanwhile. It has
a copy of title, artist, album and length: a track that is gone from the disk stays in its place, without a number (`id` null), and is itself
again when the file is back.

A change says what is done, never how the playlist looks afterwards: "add these after line 12", "take out line 7". Two pages or devices that
change the same playlist do not undo each other's work, and nothing has to be asked. Lines have numbers of their own, never used again in
their playlist, so the same track can be in it twice.

What is taken away can come back: a line for an hour (`put_back`, at its place), a playlist for 30 days (`restore`). Until then it counts
in what a profile may have.

GET  /api/playlists?track=n    {"playlists", "deleted"}: mine, the last changed first, and how many can still come back; `has`: this track is in it
GET  /api/playlists?deleted=1  those that can still come back, each with `days_left`
GET  /api/playlists/<id>       one with its lines
POST /api/playlists            {"name", "track_ids" or "album_id"?, "id"?}: a new one
POST /api/player/play          {"playlist": id, "item"?, "shuffle"?} and queue/add {"playlist": id, "where"?}: `to_play`
POST /api/playlists/<id>/add   {"track_ids" or "album_id", "after"?, "once"?}: at the end, or after that line (0: at the start)
     .../remove {"items"}  .../put_back {"items"}  .../move {"items", "after"}  .../rename {"name"}  .../delete  .../restore
     .../purge                 a deleted one goes for good, to make room. Nothing else takes one away before its 30 days
`id` and `once` are 16 to 64 letters, digits, "-" and "_", made by chance by who asks: a request sent twice, as its answer was lost, counts once,
as long as what it made is still there.
Outside (server/door.py) it is all there too, for the profile of whoever signed in: a request has 64 KB at most, so many tracks come in parts, each
`add` with its own `once`; reading and changing go in turn; and a playlist of more than 20,000 tracks does not go into a queue.
An episode of a podcast can be a line too, by its number among `track_ids`, for whoever follows the podcast. Its line has `kind` "episode",
`can_play` and `why` (server/podcasts.py `as_line`), and `episodes` of a playlist says how many there are; `duration` leaves out those that cannot be
played. Such a line is never "gone from the disk": whoever follows the podcast again has it again.
Each answer is the playlist as in the list; for a new one and for `add` also `added`, the numbers of the new lines, and `missing`, how many of
the tracks are not in the library any more. `rev` goes up by one with each change: a page that sees it jump reads the playlist again.
A line that is gone already is no error. What is put after a line taken out within the hour goes to where that was, else to the end.
"""

from __future__ import annotations

import math
import re
import time
import uuid

from server import database, podcasts, profiles

PLAYLISTS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.playlists (
    id         TEXT PRIMARY KEY,           -- by chance, never used again
    profile    TEXT NOT NULL,
    name       TEXT NOT NULL,
    created    REAL NOT NULL,
    changed    REAL NOT NULL,
    rev        INTEGER NOT NULL DEFAULT 1,
    next_item  INTEGER NOT NULL DEFAULT 1, -- the number of the next line
    deleted_at REAL
);
CREATE INDEX IF NOT EXISTS u.playlists_profile ON playlists(profile);
CREATE TABLE IF NOT EXISTS u.playlist_tracks (
    playlist   TEXT NOT NULL,
    item       INTEGER NOT NULL,
    place      INTEGER NOT NULL,           -- among all the lines, those taken out too: they come back where they were
    track_path TEXT NOT NULL,
    title      TEXT NOT NULL,              -- these four as they were last seen, for a track that is gone
    artist     TEXT NOT NULL,
    album      TEXT NOT NULL,
    duration   REAL NOT NULL,
    added      REAL NOT NULL,
    once       TEXT NOT NULL DEFAULT '',   -- the request that added it
    removed_at REAL,
    PRIMARY KEY (playlist, item)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.playlist_tracks_place ON playlist_tracks(playlist, place);
CREATE INDEX IF NOT EXISTS u.playlist_tracks_path ON playlist_tracks(track_path);
CREATE INDEX IF NOT EXISTS u.playlist_tracks_removed ON playlist_tracks(removed_at) WHERE removed_at IS NOT NULL;
"""

ID_RE = re.compile(r"[A-Za-z0-9_-]{16,64}")
CHANGES = ("add", "remove", "put_back", "move", "rename", "delete", "restore", "purge")
MOST_LISTS = 500  # of a profile, deleted ones too
MOST_LINES = 50_000  # in all of a profile's playlists together
MOST_NAME = 200
KEEP_DAYS = 30  # a deleted playlist
KEEP_LINES = 3600.0  # seconds, a line that was taken out
COVERS = 4
LOOK_FOR_COVERS = 200  # lines, from the first one


class PlaylistError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


class NotHere(KeyError):
    """There is no such playlist, or not of this profile, or it is deleted: the answer never says which."""


# ── reading ───────────────────────────────────────────────


def _covers(c, playlist: str, episodes: list[dict]) -> list[str]:
    """The covers of its first albums, and the pictures of its podcasts."""
    if any(e["art_hash"] for e in episodes):
        return _mixed_covers(c, playlist, {e["item"]: e["art_hash"] for e in episodes})
    found: dict[int, str] = {}
    for r in c.execute(
        "SELECT a.id, a.art_hash FROM (SELECT track_path, place FROM u.playlist_tracks WHERE playlist = ? AND removed_at IS NULL ORDER BY place LIMIT ?) p"
        " JOIN tracks t ON t.path = p.track_path JOIN albums a ON a.id = t.album_id WHERE a.art_hash != '' ORDER BY p.place",
        (playlist, LOOK_FOR_COVERS),
    ):
        found.setdefault(r["id"], r["art_hash"])
        if len(found) == COVERS:
            break
    return list(found.values())


def _mixed_covers(c, playlist: str, pictures: dict[int, str]) -> list[str]:
    found: dict = {}
    for r in c.execute(
        "SELECT p.item, a.id, a.art_hash FROM u.playlist_tracks p LEFT JOIN tracks t ON t.path = p.track_path LEFT JOIN albums a ON a.id = t.album_id"
        " WHERE p.playlist = ? AND p.removed_at IS NULL ORDER BY p.place LIMIT ?",
        (playlist, LOOK_FOR_COVERS),
    ):
        picture = pictures.get(r["item"]) or r["art_hash"]
        if picture:
            found.setdefault(r["id"] or picture, picture)
        if len(found) == COVERS:
            break
    return list(found.values())


def _brief(c, row, episodes: list[dict] | None = None) -> dict:
    """`episodes`: its lines that are episodes, when they were read already."""
    n = c.execute(
        "SELECT COUNT(*) AS tracks, COALESCE(SUM(duration), 0) AS duration, "
        f"COALESCE(SUM({podcasts.is_line('track_path')}), 0) AS episodes"  # nosec B608 - constants
        " FROM u.playlist_tracks WHERE playlist = ? AND removed_at IS NULL",
        (row["id"],),
    ).fetchone()
    seconds = n["duration"]
    if n["episodes"]:  # as they are now, and only those that can be played
        episodes = podcasts.lines(c, row["id"]) if episodes is None else episodes
        seconds += sum((0 if e["why"] else e["duration"]) - e["kept_duration"] for e in episodes)
    return {
        "id": row["id"],
        "name": row["name"],
        "tracks": n["tracks"],
        "episodes": n["episodes"],
        "duration": seconds,
        "covers": _covers(c, row["id"], episodes or []),
        "created": row["created"],
        "changed": row["changed"],
        "deleted_at": row["deleted_at"],
        "rev": row["rev"],
        **({} if row["deleted_at"] is None else {"days_left": max(0, math.ceil((row["deleted_at"] - time.time()) / 86400 + KEEP_DAYS))}),
    }


def listing(deleted: bool = False, track_id: int | None = None) -> dict:
    with database.lock():
        c = database.conn()
        since = time.time() - KEEP_DAYS * 86400
        gone = c.execute("SELECT COUNT(*) FROM u.playlists WHERE profile = wax_profile() AND deleted_at > ?", (since,)).fetchone()[0]
        rows = c.execute(
            "SELECT * FROM u.playlists WHERE profile = wax_profile() AND"
            + (" deleted_at > ? ORDER BY deleted_at DESC, id" if deleted else " deleted_at IS NULL AND ? ORDER BY changed DESC, id"),  # nosec B608 - constants
            (since,),
        ).fetchall()
        out = [_brief(c, r) for r in rows]
        if track_id is not None:
            sql = "SELECT p.playlist FROM tracks t JOIN u.playlist_tracks p ON p.track_path = t.path WHERE t.id = ? AND p.removed_at IS NULL"
            has = podcasts.lists_with(c, track_id) if podcasts.is_one(track_id) else {r[0] for r in c.execute(sql, (track_id,))}
            out = [{**p, "has": p["id"] in has} for p in out]
    return {"playlists": out, "deleted": gone}


def _mine(c, playlist: str, deleted: bool | None = False):
    """The one way to a playlist, for whatever is done with it: this profile's own. `deleted`: one that can still come back, None: either.
    NotHere: there is none, or it is somebody else's. The answer never says which."""
    row = c.execute("SELECT * FROM u.playlists WHERE id = ? AND profile = wax_profile()", (playlist,)).fetchone()
    if not row or (row["deleted_at"] is not None and row["deleted_at"] <= time.time() - KEEP_DAYS * 86400):
        raise NotHere(playlist)
    if deleted is not None and deleted != (row["deleted_at"] is not None):
        raise NotHere(playlist)
    return row


def get(playlist: str) -> dict:
    with database.lock():
        c = database.conn()
        row = _mine(c, playlist)
        items = c.execute(
            f"SELECT p.item, t.id, COALESCE({database.TITLE}, p.title) AS title, CASE WHEN t.id IS NULL THEN p.artist ELSE {database.ARTIST} END AS artist,"  # nosec B608
            " COALESCE(a.title, p.album) AS album, t.album_id, COALESCE(a.art_hash, '') AS art_hash, COALESCE(t.duration, p.duration) AS duration,"
            " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked"
            " FROM u.playlist_tracks p LEFT JOIN tracks t ON t.path = p.track_path LEFT JOIN albums a ON a.id = t.album_id"
            " WHERE p.playlist = ? AND p.removed_at IS NULL ORDER BY p.place",
            (playlist,),
        ).fetchall()
        episodes = podcasts.lines(c, playlist)
        brief = _brief(c, row, episodes)
    told = {e["item"]: podcasts.as_line(e) for e in episodes}
    return {**brief, "items": [told.get(r["item"]) or {**dict(r), "liked": bool(r["liked"])} for r in items]}


def _plays(line: dict) -> bool:
    return line["id"] is not None and line.get("can_play", True)


def to_play(playlist: str, item=None, most: int | None = None) -> tuple[list[int], int]:
    """The numbers of its tracks for the queue, those whose file is gone left out, and where that line is among them (its next one, when its own
    file is gone). `most`: with more it is refused before they are read. NotHere: there is no such playlist of this profile."""
    if most is not None:
        with database.lock():
            c = database.conn()
            _mine(c, playlist)
            here = "SELECT COUNT(*) FROM u.playlist_tracks p JOIN tracks t ON t.path = p.track_path WHERE p.playlist = ? AND p.removed_at IS NULL"
            if c.execute(here, (playlist,)).fetchone()[0] + sum(not e["why"] for e in podcasts.lines(c, playlist)) > most:
                raise PlaylistError(f"from outside, a queue holds {most} tracks at most", 409)
    items = get(playlist)["items"]
    here = [i for i in items if _plays(i)]
    if not items:
        raise PlaylistError("this playlist is empty", 409)
    if not here:
        some = any("kind" in i for i in items)
        raise PlaylistError("nothing in this playlist can be played now" if some else "the files of this playlist are gone", 409)
    if item is None:
        return [i["id"] for i in here], 0
    item = _whole(item, "item")
    at = next((n for n, i in enumerate(items) if i["item"] == item), None)
    if at is None:
        raise PlaylistError("this track is not in the playlist any more", 409)
    start = sum(map(_plays, items[:at]))
    if start == len(here):
        if "kind" in items[at]:
            raise PlaylistError("this episode cannot be played, and nothing comes after it", 409)
        raise PlaylistError("the file of this track is gone, and nothing comes after it", 409)
    return [i["id"] for i in here], start


# ── what a request says ───────────────────────────────────


def _name(asked) -> str:
    """One line, as a profile's name (profiles.py), but the same one twice is allowed."""
    name = " ".join("".join(ch if ch.isprintable() else " " for ch in asked).split()) if isinstance(asked, str) else ""
    if not name:
        raise PlaylistError("a playlist needs a name")
    if len(name) > MOST_NAME:
        raise PlaylistError(f"a name has {MOST_NAME} characters at most")
    return name


def _whole(v, what: str) -> int:
    if type(v) is not int or not 0 <= v < 2**63:
        raise PlaylistError(f"{what} must be a number")
    return v


def _numbers(v, what: str) -> list[int]:
    if not isinstance(v, list):
        raise PlaylistError(f"{what} must be a list of numbers")
    return [_whole(n, what) for n in v]


def _chance(v, what: str) -> str:
    if v is None:
        return ""
    if not isinstance(v, str) or not ID_RE.fullmatch(v):
        raise PlaylistError(f"{what} must be 16 to 64 letters, digits, - or _")
    return v


def _tracks(c, body: dict) -> tuple[list, int]:
    """The tracks that a request names, in its order, and how many of them are not in the library any more."""
    names = f"{database.TITLE} AS title, {database.ARTIST} AS artist, a.title AS album"
    shown = f"SELECT t.id, t.path, {names}, t.duration FROM tracks t JOIN albums a ON a.id = t.album_id"  # nosec B608
    if body.get("album_id") is not None:
        rows = c.execute(f"{shown} WHERE t.album_id = ? ORDER BY t.album_disc, {database.TRACK_NO}, t.path", (_whole(body["album_id"], "album_id"),)).fetchall()
        if not rows:
            raise PlaylistError("the album is not in the library", 404)
        return rows, 0
    ids = _numbers(body.get("track_ids", []), "track_ids")
    if len(ids) > MOST_LINES:
        raise _full()
    known = {}
    for i in range(0, len(ids), 500):
        part = ids[i : i + 500]
        known.update({r["id"]: r for r in c.execute(f"{shown} WHERE t.id IN ({','.join('?' * len(part))})", part)})
    if episodes := list({i for i in ids if podcasts.is_one(i)}):
        known.update(podcasts.for_lines(c, episodes))
    found = [known[i] for i in ids if i in known]
    if ids and not found:
        raise PlaylistError("not in the library any more", 404)
    return found, len(ids) - len(found)


def _full() -> PlaylistError:
    return PlaylistError(f"your playlists can have {MOST_LINES:,} tracks in all, deleted ones too: delete one for good to make room", 409)


# ── changing ──────────────────────────────────────────────


def tidy(c) -> None:
    """What can no longer come back goes for good. `c` is the library connection, inside the caller's lock."""
    now = time.time()
    c.execute(
        "DELETE FROM u.playlist_tracks WHERE playlist IN (SELECT id FROM u.playlists /* every profile */ WHERE deleted_at <= ?)", (now - KEEP_DAYS * 86400,)
    )
    c.execute("DELETE FROM u.playlists /* every profile */ WHERE deleted_at <= ?", (now - KEEP_DAYS * 86400,))
    c.execute("DELETE FROM u.playlist_tracks WHERE removed_at <= ?", (now - KEEP_LINES,))


def follow() -> None:
    """After a scan. Lines whose track has another name by now, that did not go with it (an older version does not know playlists), find it
    by the names that were given up. And what a line says of its track is as the library shows it."""
    with database.lock():
        c = database.conn()
        news: dict[str, set[str]] = {}
        for r in c.execute(
            "SELECT DISTINCT p.track_path AS old, o.new FROM u.playlist_tracks p"
            " JOIN u.old_names o ON o.kind = 'track' AND o.old = p.track_path AND p.added <= o.at"
            " JOIN tracks t ON t.path = o.new WHERE NOT EXISTS (SELECT 1 FROM tracks h WHERE h.path = p.track_path)"
            # a line that came to this name with its file: what was said of the name until then is about the file before it
            " AND o.at > COALESCE((SELECT MAX(b.at) FROM u.old_names b WHERE b.kind = 'track' AND b.new = p.track_path), 0)"
        ):
            news.setdefault(r["old"], set()).add(r["new"])
        for old, new in news.items():
            if len(new) == 1:
                c.execute("UPDATE u.playlist_tracks SET track_path = ? WHERE track_path = ?", (*new, old))
        c.execute(
            "UPDATE u.playlist_tracks AS p SET title = s.title, artist = s.artist, album = s.album, duration = s.duration"  # nosec B608 - a constant
            f" FROM (SELECT t.path, {database.TITLE} AS title, {database.ARTIST} AS artist, a.title AS album, t.duration"
            " FROM tracks t JOIN albums a ON a.id = t.album_id) s"
            " WHERE s.path = p.track_path AND (p.title, p.artist, p.album, p.duration) IS NOT (s.title, s.artist, s.album, s.duration)"
        )
        c.commit()


def _put(c, playlist: str, rows: list, first: int, once: str) -> list[int]:
    """New lines at the end, numbered from `first`."""
    who = profiles.current()
    have = c.execute("SELECT COUNT(*) FROM u.playlists p JOIN u.playlist_tracks t ON t.playlist = p.id WHERE p.profile = ?", (who,)).fetchone()[0]
    if have + len(rows) > MOST_LINES:
        raise _full()
    place = c.execute("SELECT COALESCE(MAX(place), -1) + 1 FROM u.playlist_tracks WHERE playlist = ?", (playlist,)).fetchone()[0]
    now = time.time()
    c.executemany(
        "INSERT INTO u.playlist_tracks (playlist, item, place, track_path, title, artist, album, duration, added, once) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        [(playlist, first + n, place + n, r["path"], r["title"], r["artist"], r["album"], r["duration"], now, once) for n, r in enumerate(rows)],
    )
    return list(range(first, first + len(rows)))


def _order(c, playlist: str, moved: list[int], after: int | None) -> bool:
    """These lines, in this order, right after that one (0: at the start; one gone for good, or None: at the end). Whether anything changed."""
    before = [r[0] for r in c.execute("SELECT item FROM u.playlist_tracks WHERE playlist = ? ORDER BY place", (playlist,))]
    going = set(moved)
    stay = [i for i in before if i not in going]
    if after == 0:
        at = 0
    elif after in going:  # after itself: where that line was, among those that stay
        at = sum(i not in going for i in before[: before.index(after)])
    else:
        at = stay.index(after) + 1 if after in stay else len(stay)
    now = [*stay[:at], *moved, *stay[at:]]
    if now != before:  # all of them anew: there are gaps where a line went for good
        c.executemany("UPDATE u.playlist_tracks SET place = ? WHERE playlist = ? AND item = ?", [(n, playlist, i) for n, i in enumerate(now)])
    return now != before


def create(body: dict) -> dict:
    name, playlist = _name(body.get("name")), _chance(body.get("id"), "id") or uuid.uuid4().hex
    with database.lock():
        c = database.conn()
        if not profiles.exists(profiles.current()):  # removed while this was on its way
            raise PlaylistError("this profile is gone", 409)
        tidy(c)
        there = c.execute("SELECT * FROM u.playlists /* every profile */ WHERE id = ?", (playlist,)).fetchone()
        if there:  # asked before, and the answer was lost
            if there["profile"] != profiles.current() or there["deleted_at"] is not None:
                raise PlaylistError("choose another id", 409)
            c.commit()
            return {**_brief(c, there), "added": [], "missing": 0}
        rows, missing = _tracks(c, body)
        if c.execute("SELECT COUNT(*) FROM u.playlists WHERE profile = wax_profile()").fetchone()[0] >= MOST_LISTS:
            raise PlaylistError(f"you can have {MOST_LISTS} playlists, deleted ones too: delete one for good to make room", 409)
        now = time.time()
        c.execute(
            "INSERT INTO u.playlists (id, profile, name, created, changed, next_item) VALUES (?, ?, ?, ?, ?, ?)",
            (playlist, profiles.current(), name, now, now, len(rows) + 1),
        )
        added = _put(c, playlist, rows, 1, "")
        c.commit()
        return {**_brief(c, _mine(c, playlist)), "added": added, "missing": missing}


def _mark(c, playlist: str, items: list[int], out: bool) -> bool:
    """These lines are taken out, or put back. Whether anything changed."""
    now = time.time() if out else None
    sql = "UPDATE u.playlist_tracks SET removed_at = ? WHERE playlist = ? AND item = ? AND (removed_at IS NULL) = ?"
    return sum(c.execute(sql, (now, playlist, i, out)).rowcount for i in dict.fromkeys(items)) > 0


def change(playlist: str, what: str, body: dict) -> dict:
    """NotHere: there is no such playlist of this profile."""
    with database.lock():
        c = database.conn()
        tidy(c)
        row = _mine(c, playlist, {"delete": None, "restore": None, "purge": True}.get(what, False))
        if what == "purge":
            c.execute("DELETE FROM u.playlist_tracks WHERE playlist = ?", (playlist,))
            c.execute("DELETE FROM u.playlists WHERE id = ? AND profile = wax_profile()", (playlist,))
            c.commit()
            return {"id": playlist, "purged": True}
        more: dict = {}
        now = time.time()
        if what == "add":
            changed = _add(c, row, body, more)
        elif what in ("remove", "put_back"):
            changed = _mark(c, playlist, _numbers(body.get("items"), "items"), what == "remove")
        elif what == "move":
            asked = dict.fromkeys(_numbers(body.get("items"), "items"))
            here = {r[0] for r in c.execute("SELECT item FROM u.playlist_tracks WHERE playlist = ? AND removed_at IS NULL", (playlist,))}
            going = [i for i in asked if i in here]
            changed = bool(going) and _order(c, playlist, going, _whole(body.get("after"), "after"))
        elif what == "rename":
            name = _name(body.get("name"))
            changed = name != row["name"]
            c.execute("UPDATE u.playlists SET name = ? WHERE id = ? AND profile = wax_profile()", (name, playlist))
        elif what in ("delete", "restore"):
            changed = (row["deleted_at"] is None) == (what == "delete")
            if changed:
                c.execute("UPDATE u.playlists SET deleted_at = ? WHERE id = ? AND profile = wax_profile()", (now if what == "delete" else None, playlist))
        else:
            raise KeyError(what)
        if changed:
            c.execute("UPDATE u.playlists SET rev = rev + 1, changed = ? WHERE id = ? AND profile = wax_profile()", (now, playlist))
        c.commit()
        return {**_brief(c, _mine(c, playlist, None)), **more}


def _add(c, row, body: dict, more: dict) -> bool:
    playlist, once = row["id"], _chance(body.get("once"), "once")
    after = None if body.get("after") is None else _whole(body["after"], "after")
    if once:
        there = [r[0] for r in c.execute("SELECT item FROM u.playlist_tracks WHERE playlist = ? AND once = ? ORDER BY item", (playlist, once))]
        if there:
            more.update(added=there, missing=0)
            return False
    rows, missing = _tracks(c, body)
    if not rows:
        raise PlaylistError("say which tracks: track_ids or album_id")
    added = _put(c, playlist, rows, row["next_item"], once)
    c.execute("UPDATE u.playlists SET next_item = next_item + ? WHERE id = ? AND profile = wax_profile()", (len(rows), playlist))
    if after is not None:
        _order(c, playlist, added, after)
    more.update(added=added, missing=missing)
    return True
