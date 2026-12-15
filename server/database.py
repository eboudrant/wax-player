"""
wax-player: library database (sqlite3 from the standard library)
One connection shared by the HTTP threads and the scanner thread, serialized with a lock.
"""

from __future__ import annotations

import re
import sqlite3
import threading
from pathlib import Path

from server import config

SCHEMA = """
CREATE TABLE IF NOT EXISTS tracks (
    id           INTEGER PRIMARY KEY,
    path         TEXT NOT NULL UNIQUE,      -- virtual path: relative to its music folder, "@name/" prefix for extra folders
    folder       TEXT NOT NULL,             -- relative parent folder
    mtime        REAL NOT NULL,
    size         INTEGER NOT NULL,
    title        TEXT NOT NULL DEFAULT '',
    artist       TEXT NOT NULL DEFAULT '',
    album        TEXT NOT NULL DEFAULT '',
    album_artist TEXT NOT NULL DEFAULT '',
    track_no     INTEGER NOT NULL DEFAULT 0,
    disc_no      INTEGER NOT NULL DEFAULT 0,      -- as tagged (or from the disc folder)
    year         INTEGER NOT NULL DEFAULT 0,
    genre        TEXT NOT NULL DEFAULT '',
    duration     REAL NOT NULL DEFAULT 0,
    codec        TEXT NOT NULL DEFAULT '',
    sample_rate  INTEGER NOT NULL DEFAULT 0,
    bits         INTEGER NOT NULL DEFAULT 0,
    channels     INTEGER NOT NULL DEFAULT 0,
    has_art      INTEGER NOT NULL DEFAULT 0,
    album_id     INTEGER,
    album_disc   INTEGER NOT NULL DEFAULT 0       -- disc in its album, set when grouping (a box set renumbers its discs)
);
CREATE INDEX IF NOT EXISTS tracks_album ON tracks(album_id);

-- full-text search over tracks (external content: rebuilt after each scan)
CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(
    title, artist, album, album_artist, content='tracks', content_rowid='id', tokenize='unicode61 remove_diacritics 2'
);

CREATE TABLE IF NOT EXISTS albums (
    id            INTEGER PRIMARY KEY,
    key           TEXT NOT NULL UNIQUE,     -- folder + album title: stable id across rescans
    title         TEXT NOT NULL,
    artist        TEXT NOT NULL,
    year          INTEGER NOT NULL DEFAULT 0,
    genre         TEXT NOT NULL DEFAULT '',
    folder        TEXT NOT NULL,
    track_count   INTEGER NOT NULL DEFAULT 0,
    duration      REAL NOT NULL DEFAULT 0,
    format        TEXT NOT NULL DEFAULT '', -- e.g. "FLAC 16/44.1"
    added_at      REAL NOT NULL DEFAULT 0,  -- newest file mtime in the album
    art_hash      TEXT NOT NULL DEFAULT '', -- content hash: art URLs change when the image changes
    art_src       TEXT NOT NULL DEFAULT '', -- file the art came from (image or track)
    art_src_mtime REAL NOT NULL DEFAULT 0
);
"""

_lock = threading.RLock()
_conn: sqlite3.Connection | None = None


def connect(db_file: Path | None = None, user_db_file: Path | None = None) -> sqlite3.Connection:
    """Open (or reopen, e.g. in tests) the shared connection, with the owner's data attached as schema "u"."""
    global _conn
    from server.userdata import USER_SCHEMA

    db_file = db_file or config.DB_FILE
    user_db_file = user_db_file or (db_file.parent / "user.db" if db_file != config.DB_FILE else config.USER_DB_FILE)
    with _lock:
        if _conn is not None:
            _conn.close()
        _conn = sqlite3.connect(str(db_file), check_same_thread=False)
        _conn.row_factory = sqlite3.Row
        _conn.execute("PRAGMA journal_mode=WAL")
        _conn.executescript(SCHEMA)
        if "album_disc" not in {r[1] for r in _conn.execute("PRAGMA table_info(tracks)")}:  # libraries made before box sets
            _conn.execute("ALTER TABLE tracks ADD COLUMN album_disc INTEGER NOT NULL DEFAULT 0")
        _conn.execute("ATTACH DATABASE ? AS u", (str(user_db_file),))
        _conn.execute("PRAGMA u.journal_mode=WAL")
        _conn.executescript(USER_SCHEMA)
        from server import history

        history.setup(_conn)
        from server.metadata import INFO_SCHEMA

        _conn.executescript(INFO_SCHEMA)
        from server.loudness import LOUDNESS_SCHEMA

        _conn.executescript(LOUDNESS_SCHEMA)
        from server.covers import COVERS_SCHEMA

        _conn.executescript(COVERS_SCHEMA)
        from server.boxsets import BOX_SCHEMA

        _conn.executescript(BOX_SCHEMA)
        from server.discogs import DISCOGS_SCHEMA

        _conn.executescript(DISCOGS_SCHEMA)
        return _conn


def conn() -> sqlite3.Connection:
    return _conn or connect()


def lock() -> threading.RLock:
    return _lock


def query(sql: str, args: tuple = ()) -> list[dict]:
    with _lock:
        return [dict(r) for r in conn().execute(sql, args).fetchall()]


ALBUM_LIST_COLUMNS = "id, title, artist, year, genre, track_count, duration, format, added_at, art_hash, folder"


def display_path(folder: str) -> str:
    """Album folder as the owner knows it, e.g. /volume1/music/Artist - Album."""
    from server import libraries

    return libraries.display(folder)


# The owner's data per album: tags (joined with the unit separator), liked, play count
_ALBUM_USER_COLUMNS = (
    "(SELECT group_concat(tag, char(31)) FROM u.album_tags t WHERE t.album_key = albums.key) AS tags,"
    " EXISTS(SELECT 1 FROM u.likes l WHERE l.kind = 'album' AND l.key = albums.key) AS liked,"
    " (SELECT COUNT(*) FROM u.plays p WHERE p.album_key = albums.key) AS plays"
)


def _with_user_data(album: dict) -> dict:
    album["tags"] = sorted(album["tags"].split("\x1f"), key=str.casefold) if album.get("tags") else []
    album["liked"] = bool(album.get("liked"))
    return album


def list_albums() -> list[dict]:
    # SQL is safe here: column lists are module constants, values are bound parameters
    rows = query(f"SELECT {ALBUM_LIST_COLUMNS}, {_ALBUM_USER_COLUMNS} FROM albums ORDER BY artist COLLATE NOCASE, year, title COLLATE NOCASE")  # nosec B608
    return [_with_user_data(r) for r in rows]


def get_album(album_id: int) -> dict | None:
    rows = query(f"SELECT {ALBUM_LIST_COLUMNS}, key, {_ALBUM_USER_COLUMNS} FROM albums WHERE id = ?", (album_id,))  # nosec B608
    if not rows:
        return None
    album = _with_user_data(rows[0])
    from server import discogs
    from server.covers import chosen
    from server.metadata import get_info

    key = album.pop("key")
    album["info"] = get_info(key)
    album["discogs_url"] = discogs.page_url(key, album["info"] or {})
    album["discogs_covers"] = discogs.enabled()  # the cover picker asks Discogs too
    album["cover_source"] = (chosen(key) or {}).get("source", "")  # set when the owner picked the cover
    album["path"] = display_path(album["folder"])
    album["tracks"] = query(
        "SELECT id, title, artist, track_no, album_disc AS disc_no, album AS disc_title, duration, codec, sample_rate, bits, path,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.kind = 'track' AND l.key = tracks.path) AS liked,"
        " (SELECT COUNT(*) FROM u.plays p WHERE p.track_path = tracks.path) AS plays,"
        " (SELECT COALESCE(SUM(l.listened), 0) FROM u.listens l WHERE l.track_path = tracks.path) AS listened"
        " FROM tracks WHERE album_id = ? ORDER BY album_disc, track_no, path",
        (album_id,),
    )
    album["listened"] = sum(t["listened"] for t in album["tracks"])  # time spent listening to this album, all listens
    return album


def rebuild_search_index() -> None:
    with _lock:
        c = conn()
        c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
        c.commit()


def _fts_query(text: str) -> str:
    """User text -> FTS5 query: every word must match, as a prefix ("digi lov" finds "Digital Love")."""
    words = re.findall(r"\w+", text.lower())
    return " ".join(f'"{w}"*' for w in words[:8])


def search_tracks(text: str, limit: int = 50) -> list[dict]:
    q = _fts_query(text)
    if not q:
        return []
    return query(
        "SELECT t.id, t.title, t.artist, t.duration, t.track_no, t.album_disc AS disc_no, t.album_id, a.title AS album, a.art_hash,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.kind = 'track' AND l.key = t.path) AS liked"
        " FROM tracks_fts f JOIN tracks t ON t.id = f.rowid JOIN albums a ON a.id = t.album_id"
        " WHERE tracks_fts MATCH ? ORDER BY bm25(tracks_fts, 10.0, 4.0, 2.0, 1.0) LIMIT ?",
        (q, int(limit)),
    )


# Sort orders for the track list: column expression, then ties broken by album and track order
TRACK_SORTS = {
    "title": "NULLIF(t.title, '') COLLATE NOCASE",  # NULLIF: tracks without the tag come last, either way
    "artist": "NULLIF(t.artist, '') COLLATE NOCASE",
    "album": "NULLIF(a.title, '') COLLATE NOCASE",
    "year": "NULLIF(t.year, 0)",
    "duration": "NULLIF(t.duration, 0)",
    "added": "t.mtime",
    "plays": "plays",
    "played": "last_played",
    "quality": "NULLIF(t.sample_rate * 100 + t.bits, 0)",
}


def list_tracks(sort: str = "artist", desc: bool = False, text: str = "", offset: int = 0, limit: int = 200) -> dict:
    """Every track of the library, sorted on one column, a page at a time; `text` keeps the tracks matching every word."""
    order = TRACK_SORTS.get(sort, TRACK_SORTS["artist"])
    where, args = "", []
    q = _fts_query(text)
    if q:
        where, args = " WHERE t.id IN (SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?)", [q]
    total = query(f"SELECT COUNT(*) AS n FROM tracks t{where}", tuple(args))[0]["n"]  # nosec B608 - constant SQL, bound values
    rows = query(
        "SELECT t.id, t.title, t.artist, t.album_id, a.title AS album, a.art_hash, t.year, t.genre, t.duration, t.mtime AS added,"
        " t.codec, t.sample_rate, t.bits,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.kind = 'track' AND l.key = t.path) AS liked,"
        " (SELECT COUNT(*) FROM u.plays p WHERE p.track_path = t.path) AS plays,"
        " (SELECT MAX(played_at) FROM u.plays p WHERE p.track_path = t.path) AS last_played"
        f" FROM tracks t JOIN albums a ON a.id = t.album_id{where}"  # nosec B608 - order is from TRACK_SORTS, values are bound
        f" ORDER BY {order} IS NULL, {order} {'DESC' if desc else 'ASC'}, a.title COLLATE NOCASE, t.album_disc, t.track_no, t.path"
        " LIMIT ? OFFSET ?",
        (*args, max(1, min(int(limit), 500)), max(0, int(offset))),
    )
    return {"total": total, "offset": offset, "tracks": rows}


def get_tracks(track_ids: list[int]) -> dict[int, dict]:
    """Track id -> track with its album's title and art, for the queue view."""
    ids = sorted(set(track_ids))
    if not ids:
        return {}
    marks = ",".join("?" * len(ids))
    rows = query(
        "SELECT t.id, t.title, t.artist, t.duration, t.album_id, a.title AS album, a.art_hash"  # nosec B608 - placeholders only
        f" FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.id IN ({marks})",
        tuple(ids),
    )
    return {r["id"]: r for r in rows}


def track_paths(track_ids: list[int]) -> dict[int, str]:
    ids = sorted(set(track_ids))
    if not ids:
        return {}
    rows = query(f"SELECT id, path FROM tracks WHERE id IN ({','.join('?' * len(ids))})", tuple(ids))  # nosec B608 - placeholders only
    return {r["id"]: r["path"] for r in rows}


def track_ids_by_path(paths: list[str]) -> dict[str, int]:
    out: dict[str, int] = {}
    for i in range(0, len(paths), 500):  # stay under SQLite's variable limit
        chunk = paths[i : i + 500]
        rows = query(f"SELECT id, path FROM tracks WHERE path IN ({','.join('?' * len(chunk))})", tuple(chunk))  # nosec B608
        out.update({r["path"]: r["id"] for r in rows})
    return out


def get_track(track_id: int) -> dict | None:
    rows = query("SELECT * FROM tracks WHERE id = ?", (track_id,))
    return rows[0] if rows else None


def counts() -> dict:
    with _lock:
        c = conn()
        return {
            "albums": c.execute("SELECT COUNT(*) FROM albums").fetchone()[0],
            "tracks": c.execute("SELECT COUNT(*) FROM tracks").fetchone()[0],
        }
