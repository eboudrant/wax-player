"""
wax-player: library database (sqlite3 from the standard library)
One connection shared by the HTTP threads and the scanner thread, serialized with a lock.
"""

from __future__ import annotations

import functools
import json
import re
import sqlite3
import threading
import unicodedata
from pathlib import Path

from server import config, files, smaller

SCHEMA = """
-- AUTOINCREMENT: a removed track's or album's id is never given to another, so a queue or an open page never means other music
CREATE TABLE IF NOT EXISTS tracks (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    path         TEXT NOT NULL UNIQUE,      -- virtual path: relative to its music folder, "@name/" prefix for extra folders
    folder       TEXT NOT NULL,             -- relative parent folder
    mtime        REAL NOT NULL,
    size         INTEGER NOT NULL,
    cue          TEXT NOT NULL DEFAULT '',  -- the cue sheets it was read with (scanner._note_cue)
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
    album_disc   INTEGER NOT NULL DEFAULT 0,      -- disc in its album, set when grouping (a box set renumbers its discs)
    home_key     TEXT NOT NULL DEFAULT '',        -- key of its album before the owner's sets (server/albumsets.py)
    disc_name    TEXT NOT NULL DEFAULT '',        -- name of its disc, in a set or a box set
    set_no       INTEGER,                         -- its number in a set the owner made one disc of; NULL: the tag's (track_no)
    home_disc    INTEGER,                         -- album_disc without the sets: from the folder, the title, the tag or a box set
    -- what the track shows instead of its tags, from the owner's corrections of its album (server/albumedits.py); NULL: its tags
    edit_album        TEXT,
    edit_album_artist TEXT,
    edit_title        TEXT,
    edit_artist       TEXT,
    edit_year         INTEGER,
    edit_genre        TEXT
);
CREATE INDEX IF NOT EXISTS tracks_album ON tracks(album_id);

CREATE TABLE IF NOT EXISTS albums (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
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
    art_src_mtime REAL NOT NULL DEFAULT 0,
    file_values   TEXT NOT NULL DEFAULT ''  -- JSON: title, artist, year and genre from the tags, when the owner corrected one
);

-- files of a kind that is not played (media.unplayed), as they were: not asked again what they are until they change, or their kind is played
CREATE TABLE IF NOT EXISTS left_out (
    path  TEXT PRIMARY KEY,
    kind  TEXT NOT NULL,                -- "ALAC"
    mtime REAL NOT NULL,
    size  INTEGER NOT NULL
);

-- one colour for each cover (server/covercolors.py), '' for a cover without one; no row: not looked for yet
CREATE TABLE IF NOT EXISTS cover_colors (
    art_hash TEXT PRIMARY KEY,
    color    TEXT NOT NULL
);

-- the pictures of podcasts (server/podcastpictures.py): a hash of the address, never the address
CREATE TABLE IF NOT EXISTS podcast_pictures (
    address  TEXT PRIMARY KEY,
    art_hash TEXT NOT NULL,             -- '' for one that could not be had
    due      REAL NOT NULL              -- when it is asked for again
);

-- the outlines of episodes (server/episodewave.py): a hash of the feed's address and the episode's key in it
CREATE TABLE IF NOT EXISTS podcast_outlines (
    key      TEXT PRIMARY KEY,
    duration REAL NOT NULL,
    points   BLOB,                      -- 1000 of 0 to 255; NULL for one that could not be made, or not yet
    size     INTEGER NOT NULL,          -- of the file it was made from: another one has another outline
    due      REAL NOT NULL              -- when it is tried again
);

-- the episodes whose outline was begun before anybody played them (server/episodeahead.py): each one, whatever became of it
CREATE TABLE IF NOT EXISTS podcast_ahead (
    id       INTEGER PRIMARY KEY,
    episode  TEXT NOT NULL,             -- as podcast_outlines.key
    podcast  TEXT NOT NULL,             -- a hash too
    begun    REAL NOT NULL,
    size     INTEGER NOT NULL,          -- bytes: all of them before the download, then those that came
    was      TEXT NOT NULL              -- '' begun, ready, failed, cut, later; unfit: ready, but another file played; played: given up no more
);

-- the albums the owner grouped into sets (server/albumsets.py), as they would be in `albums`
CREATE TABLE IF NOT EXISTS set_discs (
    disc_key      TEXT PRIMARY KEY,         -- their own album key: the owner's data about them stays under it
    album_key     TEXT NOT NULL,            -- the set's album
    album_id      INTEGER,                  -- the id it had in `albums`, and has again when it leaves the set
    position      INTEGER NOT NULL,         -- number of its first disc in the set
    merged        INTEGER NOT NULL DEFAULT 0, -- the set is one disc: it stands for this album everywhere
    disc_count    INTEGER NOT NULL DEFAULT 1, -- how many discs it has by itself
    name          TEXT NOT NULL,
    title         TEXT NOT NULL,
    artist        TEXT NOT NULL,
    year          INTEGER NOT NULL,
    genre         TEXT NOT NULL,
    folder        TEXT NOT NULL,
    track_count   INTEGER NOT NULL,
    duration      REAL NOT NULL,
    format        TEXT NOT NULL,
    added_at      REAL NOT NULL,
    art_hash      TEXT NOT NULL DEFAULT '',
    art_src       TEXT NOT NULL DEFAULT '',
    art_src_mtime REAL NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS set_discs_album ON set_discs(album_key);
"""

# full-text search over the tracks as they are shown (external content: rebuilt after each scan)
SEARCH_SCHEMA = """
CREATE VIEW IF NOT EXISTS tracks_shown AS
    SELECT id, COALESCE(edit_title, title) AS title, COALESCE(edit_artist, artist) AS artist, COALESCE(edit_album, album) AS album,
           COALESCE(edit_album_artist, album_artist) AS album_artist FROM tracks;
CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(
    title, artist, album, album_artist, content='tracks_shown', content_rowid='id', tokenize='unicode61 remove_diacritics 2'
);
"""

# columns added since the first version: (table, column, type)
NEW_COLUMNS = (
    ("tracks", "album_disc", "INTEGER NOT NULL DEFAULT 0"),
    ("tracks", "home_key", "TEXT NOT NULL DEFAULT ''"),
    ("tracks", "disc_name", "TEXT NOT NULL DEFAULT ''"),
    ("tracks", "set_no", "INTEGER"),
    ("tracks", "home_disc", "INTEGER"),
    ("tracks", "edit_album", "TEXT"),
    ("tracks", "edit_album_artist", "TEXT"),
    ("tracks", "edit_artist", "TEXT"),
    ("tracks", "edit_year", "INTEGER"),
    ("tracks", "edit_genre", "TEXT"),
    ("tracks", "edit_title", "TEXT"),
    ("tracks", "cue", "TEXT NOT NULL DEFAULT ''"),
    ("albums", "file_values", "TEXT NOT NULL DEFAULT ''"),
    ("set_discs", "merged", "INTEGER NOT NULL DEFAULT 0"),
    ("set_discs", "disc_count", "INTEGER NOT NULL DEFAULT 1"),
)


def _never_reuse_ids(c) -> None:
    """Once, for a library made before ids were AUTOINCREMENT: the same rows with the same ids, in tables that never give an id twice."""
    made = {t: c.execute("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", (t,)).fetchone()[0] for t in ("tracks", "albums")}
    old = {t: sql for t, sql in made.items() if "AUTOINCREMENT" not in sql.upper()}
    if not old:
        return
    c.commit()
    c.execute("BEGIN IMMEDIATE")  # all of it or nothing: stopped halfway, the next start finds the library as it was
    try:
        c.execute("DROP VIEW IF EXISTS tracks_shown")  # it names tracks; _setup_library makes it again
        for table, sql in old.items():
            indexes = [r[0] for r in c.execute("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL", (table,))]
            sql = sql.replace("INTEGER PRIMARY KEY", "INTEGER PRIMARY KEY AUTOINCREMENT", 1).replace(table, f"{table}_new", 1)
            c.execute(sql)
            c.execute(f"INSERT INTO {table}_new SELECT * FROM {table}")  # nosec B608 - a constant
            c.execute(f"DROP TABLE {table}")
            c.execute(f"ALTER TABLE {table}_new RENAME TO {table}")
            for index in indexes:
                c.execute(index)
        if "albums" in old:  # an album inside a set keeps its id for the day it leaves: not for another either
            last = c.execute("SELECT MAX(id) FROM (SELECT id FROM albums UNION ALL SELECT album_id FROM set_discs)").fetchone()[0] or 0
            c.execute("DELETE FROM sqlite_sequence WHERE name = 'albums'")
            c.execute("INSERT INTO sqlite_sequence (name, seq) VALUES ('albums', ?)", (last,))
        c.commit()
    except BaseException:
        c.rollback()
        raise


def _setup_library(c) -> None:
    """The tables of library.db, also for a library made by an earlier version."""
    c.executescript(SCHEMA)
    for table, name, kind in NEW_COLUMNS:
        if name not in {r[1] for r in c.execute(f"PRAGMA table_info({table})")}:
            c.execute(f"ALTER TABLE {table} ADD COLUMN {name} {kind}")
    _never_reuse_ids(c)
    c.execute("CREATE TABLE IF NOT EXISTS this_library (id TEXT NOT NULL)")
    if not c.execute("SELECT 1 FROM this_library").fetchone():
        c.execute("INSERT INTO this_library VALUES (lower(hex(randomblob(8))))")
        c.commit()
    c.execute("CREATE INDEX IF NOT EXISTS tracks_home ON tracks(home_key)")
    # the album list reads these two and no track: with the whole table to go through, it came from the disk each time
    c.execute("CREATE INDEX IF NOT EXISTS tracks_disc ON tracks(album_id, album_disc)")
    c.execute("CREATE INDEX IF NOT EXISTS tracks_disc_name ON tracks(album_id, album_disc, disc_name) WHERE disc_name != ''")
    fts = c.execute("SELECT sql FROM sqlite_master WHERE name = 'tracks_fts'").fetchone()
    old = fts is not None and "tracks_shown" not in fts[0]  # it indexed the tags, not what is shown
    if old:
        c.execute("DROP TABLE tracks_fts")
    view = c.execute("SELECT sql FROM sqlite_master WHERE name = 'tracks_shown'").fetchone()
    if view and "edit_title" not in view[0]:
        c.execute("DROP VIEW tracks_shown")
    c.executescript(SEARCH_SCHEMA)
    if old:
        c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
        c.commit()


@functools.lru_cache(65536)
def one_case(name: str | None) -> str:
    """What two spellings of one name have in common: "BICEP" and "Bicep" are one artist, as on the page (library.js `artistKey`)."""
    return (name or "").strip().casefold()


def one_spelling(counts: dict[str, float]) -> dict[str, float]:
    """Names with how much there is of each: those that differ by their capital letters only become one, called as most of it is."""
    out: dict[str, list] = {}
    for name, n in counts.items():
        same = out.setdefault(one_case(name), [name, n, 0])
        if n > same[1]:
            same[:2] = name, n
        same[2] += n
    return {name: total for name, _, total in out.values()}


@functools.lru_cache(65536)
def name_order(name: str | None) -> str | None:
    """What a name is sorted by, as the page sorts the albums: no accents, no case, and numbers by their value ("Volume 2" before "Volume 10")."""
    if not name:
        return None
    if not name.isascii():
        name = "".join(c for c in unicodedata.normalize("NFD", name) if not unicodedata.combining(c))
    return re.sub(r"[0-9]+", lambda m: m[0].lstrip("0").zfill(12), name.lower())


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
        _conn.create_function("name_order", 1, name_order, deterministic=True)
        _conn.create_function("one_case", 1, one_case, deterministic=True)
        _conn.execute("PRAGMA journal_mode=WAL")
        _setup_library(_conn)
        _conn.execute("ATTACH DATABASE ? AS u", (str(user_db_file),))
        _conn.execute("PRAGMA u.journal_mode=WAL")
        _conn.executescript(USER_SCHEMA)
        from server import history

        history.setup(_conn)
        from server import profiles

        profiles.setup(_conn)  # the one migration of profiles, and wax_profile() for the queries below
        history.setup_began(_conn)
        from server.outbox import OUTBOX_SCHEMA

        _conn.executescript(OUTBOX_SCHEMA)
        from server.playlists import PLAYLISTS_SCHEMA, tidy

        _conn.executescript(PLAYLISTS_SCHEMA)
        tidy(_conn)
        from server import podcasts

        podcasts.setup(_conn)
        podcasts.tidy(_conn)
        _conn.commit()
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
        from server.labels import LABELS_SCHEMA

        _conn.executescript(LABELS_SCHEMA)
        from server.albumsets import SET_SCHEMA

        _conn.executescript(SET_SCHEMA)
        from server.albumedits import EDITS_SCHEMA

        _conn.executescript(EDITS_SCHEMA)
        from server.tracktitles import TITLES_SCHEMA

        _conn.executescript(TITLES_SCHEMA)
        from server.moved import MOVED_SCHEMA

        _conn.executescript(MOVED_SCHEMA)
        return _conn


def conn() -> sqlite3.Connection:
    return _conn or connect()


def _changing() -> bool:
    """A change has begun and is not kept yet."""
    try:
        return bool(_conn and _conn.in_transaction)
    except sqlite3.ProgrammingError:  # closed
        return False


class _Work:
    """The lock, for writing: a change that failed half way is taken back, so that the next one does not keep it. Only what began here."""

    def __enter__(self):
        _lock.acquire()
        self.mine = not _changing()

    def __exit__(self, kind, error, trace):
        try:
            if kind and self.mine and _changing():
                _conn.rollback()
        finally:
            _lock.release()


def lock() -> _Work:
    return _Work()


def query(sql: str, args: tuple = ()) -> list[dict]:
    with _lock:
        return [dict(r) for r in conn().execute(sql, args).fetchall()]


ALBUM_LIST_COLUMNS = "id, key, title, artist, year, genre, track_count, duration, format, added_at, art_hash, folder"

# The album a track belongs to apart from the owner's sets (tracks t, albums a): what is written about a track (plays,
# listens, loudness) goes under this key, so it stays with the disc when the set is taken apart
HOME_KEY = "COALESCE(NULLIF(t.home_key, ''), a.key)"

# The name of a track's album in History and Stats (set_discs d, albums a): in a set, its disc's, which is the album it was; but a set
# made one disc is the album (server/albumsets.py)
ALBUM = "COALESCE(CASE WHEN d.merged THEN NULL ELSE d.title END, a.title)"

# The number a track shows (tracks t)
TRACK_NO = "COALESCE(t.set_no, t.track_no)"

# What a track shows (tracks t): the owner's correction of its title (server/tracktitles.py) or album (server/albumedits.py), else its tag
TITLE = "COALESCE(t.edit_title, t.title)"
ARTIST = "COALESCE(t.edit_artist, t.artist)"
YEAR = "COALESCE(t.edit_year, t.year)"
GENRE = "COALESCE(t.edit_genre, t.genre)"


def display_path(folder: str) -> str:
    """Album folder as the owner knows it, e.g. /volume1/music/Artist - Album."""
    from server import libraries

    return libraries.display(folder)


# The owner's data per album: tags (joined with the unit separator, shared), liked and play count (the request's profile)
_ALBUM_USER_COLUMNS = (
    "(SELECT group_concat(tag, char(31)) FROM u.album_tags t WHERE t.album_key = albums.key) AS tags,"
    " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'album' AND l.key = albums.key) AS liked,"
    " (SELECT COUNT(*) FROM u.plays p WHERE p.profile = wax_profile() AND p.album_key = albums.key)"
    " + (SELECT COUNT(*) FROM set_discs d CROSS JOIN u.plays p ON p.album_key = d.disc_key"
    " WHERE p.profile = wax_profile() AND d.album_key = albums.key) AS plays,"
    " (SELECT COUNT(DISTINCT album_disc) FROM tracks t WHERE t.album_id = albums.id) AS discs,"
    " (SELECT color FROM cover_colors c WHERE c.art_hash = albums.art_hash) AS cover_color"
)


def _with_user_data(album: dict) -> dict:
    album["tags"] = sorted(album["tags"].split("\x1f"), key=str.casefold) if album.get("tags") else []
    album["liked"] = bool(album.get("liked"))
    album["set"] = album["key"].startswith("set\x1f")  # grouped by the owner (server/albumsets.py)
    return album


def _disc_names() -> dict[int, list]:
    """Album id -> [[disc number, name]] for sets and box sets: the library finds an album by the names of its discs."""
    out: dict[int, list] = {}
    for r in query("SELECT DISTINCT album_id, album_disc, disc_name FROM tracks WHERE disc_name != '' ORDER BY album_id, album_disc"):
        out.setdefault(r["album_id"], []).append([r["album_disc"], r["disc_name"]])
    return out


def _loudness() -> tuple[dict[str, float], dict[int, list]]:
    """How loud the albums are (LUFS, server/loudness.py): by album key; and by album id -> [[disc number, loudness]] in the owner's sets,
    whose discs keep their own. For a client that turns loud ones down by itself."""
    from server.loudness import album_lufs

    loud = {r["album_key"]: round(r["lufs"], 2) for r in query("SELECT album_key, lufs FROM u.album_loudness WHERE abs(lufs) < 1000")}
    discs: dict[int, list] = {}
    for r in query(
        "SELECT DISTINCT t.album_id, t.album_disc, t.home_key FROM set_discs d CROSS JOIN tracks t ON t.home_key = d.disc_key WHERE NOT d.merged ORDER BY 1, 2"
    ):
        if r["home_key"] in loud:
            discs.setdefault(r["album_id"], []).append([r["album_disc"], loud[r["home_key"]]])
    merged: dict[str, list] = {}
    for r in query("SELECT album_key, disc_key, duration FROM set_discs WHERE merged"):
        merged.setdefault(r["album_key"], []).append((loud.get(r["disc_key"]), r["duration"]))
    for key, values in merged.items():  # one album: one level
        if (lufs := album_lufs(values)) is not None:
            loud[key] = lufs
    return loud, discs


def list_albums() -> list[dict]:
    # SQL is safe here: column lists are module constants, values are bound parameters
    rows = query(f"SELECT {ALBUM_LIST_COLUMNS}, {_ALBUM_USER_COLUMNS} FROM albums ORDER BY name_order(artist), year, name_order(title)")  # nosec B608
    names, loud, loud_discs = _disc_names(), *_loudness()
    out = []
    for r in rows:
        a = _with_user_data(r)
        key = a.pop("key")
        if key in loud:
            a["loudness"] = loud[key]
        if a["id"] in loud_discs:
            a["disc_loudness"] = loud_discs[a["id"]]
        if a["id"] in names:
            a["disc_names"] = names[a["id"]]
        out.append(a)
    return out


def album_head(album_id: int) -> dict:
    """An album's title and cover, for what plays: get_album reads all its tracks, plays and info. {} when it is gone.
    `cover_color` is None when nobody looked for it yet (server/covercolors.py)."""
    rows = query("SELECT title, a.art_hash, color AS cover_color FROM albums a LEFT JOIN cover_colors c ON c.art_hash = a.art_hash WHERE id = ?", (album_id,))
    return rows[0] if rows else {}


def get_album(album_id: int) -> dict | None:
    rows = query(f"SELECT {ALBUM_LIST_COLUMNS}, {_ALBUM_USER_COLUMNS} FROM albums WHERE id = ?", (album_id,))  # nosec B608
    if not rows:
        return None
    album = _with_user_data(rows[0])
    from server import discogs, labels
    from server.covers import chosen
    from server.metadata import get_info

    key = album.pop("key")
    album["info"] = get_info(key)
    album["labels"] = labels.named(album_id)
    album["discogs_url"] = discogs.page_url(key, album["info"] or {})
    album["discogs_covers"] = discogs.enabled()  # the cover picker asks Discogs too
    album["cover_source"] = (chosen(key) or {}).get("source", "")  # set when the owner picked the cover
    album["cover_page"] = discogs.credit(key, album["art_hash"])
    album["path"] = display_path(album["folder"])
    album["tracks"] = query(
        "SELECT id, COALESCE(edit_title, title) AS title, COALESCE(edit_artist, artist) AS artist,"
        " COALESCE(set_no, track_no) AS track_no, album_disc AS disc_no,"
        " COALESCE(NULLIF(disc_name, ''), edit_album, album) AS disc_title,"
        " duration, codec, sample_rate, bits, path,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = tracks.path) AS liked,"
        " (SELECT COUNT(*) FROM u.plays p WHERE p.profile = wax_profile() AND p.track_path = tracks.path) AS plays,"
        " (SELECT COALESCE(SUM(l.listened), 0) FROM u.listens l WHERE +l.profile = wax_profile() AND l.track_path = tracks.path) AS listened"
        " FROM tracks WHERE album_id = ? ORDER BY album_disc, COALESCE(set_no, track_no), path",
        (album_id,),
    )
    for t in album["tracks"]:
        t["liked"] = bool(t["liked"])  # as everywhere else: a client reads true or false, not 0 or 1
    album["listened"] = sum(t["listened"] for t in album["tracks"])  # time spent listening to this album, all listens
    album["titles_edited"] = query("SELECT COUNT(edit_title) AS n FROM tracks WHERE album_id = ?", (album["id"],))[0]["n"]  # server/tracktitles.py
    if album["set"]:
        _add_set(album, key)
    return album


def _add_set(album: dict, key: str) -> None:
    """What the page of a set shows besides an album: its discs' covers, its folders, the discs not in the library now."""
    discs = query("SELECT disc_key, position, merged, art_hash, folder FROM set_discs WHERE album_key = ? ORDER BY position", (key,))
    set_id = key.partition("\x1f")[2]
    known = query("SELECT disc_key, name, title FROM u.album_set_discs WHERE set_id = ? ORDER BY position", (set_id,))
    here = {d["disc_key"] for d in discs}
    album["set_id"] = set_id
    album["merged"] = any(d["merged"] for d in discs)
    if album["merged"]:  # no discs to tell apart, and the names of the albums it came from are not shown
        for t in album["tracks"]:
            t["disc_title"] = album["title"]
    album["disc_art"] = {} if album["merged"] else {d["position"]: d["art_hash"] for d in discs}
    album["missing_discs"] = [d["name"] or d["title"] for d in known if d["disc_key"] not in here]
    if any(d["folder"] != album["folder"] and not d["folder"].startswith(f"{album['folder']}/") for d in discs):
        album["paths"] = list(dict.fromkeys(display_path(d["folder"]) for d in discs))


def rebuild_search_index() -> None:
    with _lock:
        c = conn()
        c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
        c.commit()


def _fts_query(text: str) -> str:
    """User text -> FTS5 query: every word must match, as a prefix ("digi lov" finds "Digital Love"). An accent may be written apart from
    its letter, in the text or in a title: it does not end the word, and both ways are asked for. "_" alone is no word: nothing would be found."""
    words = [w for w in re.findall(r"\w[\w\u0300-\u036f]*", unicodedata.normalize("NFC", text).lower()) if any(ch.isalnum() for ch in w)]
    words = list(dict.fromkeys(words))[:32]  # each is compared with each
    words = [w for w in words if not any(o != w and o.startswith(w) for o in words)]  # "love lo love" is "love": each is a look of its own
    return " AND ".join(f'("{w}"* OR "{unicodedata.normalize("NFD", w)}"*)' for w in words[:8])


_GUEST = re.compile(r"\s[(\[]?(?:feat\.?|ft\.?|featuring)\s.*$")


def _spoken(name: str) -> str:
    """A name as it is typed in a search: no accents, no case, no leading "The" (the page has the same, library.js `foldText`)."""
    plain = "".join(c for c in unicodedata.normalize("NFD", name) if not unicodedata.combining(c))
    return re.sub(r"^the\s+", "", plain.lower().replace("\u2019", "'").strip(" ,.;:"))


def _artists_called(text: str, fts: str) -> list[str]:
    """The artists, as shown, whose whole name is the search text: "mira" is Mira and "Mira feat. Someone", not "Mirabel"."""
    name = _spoken(text)
    rows = query(
        f"SELECT DISTINCT {ARTIST} AS artist, a.artist AS album_artist FROM tracks_fts f JOIN tracks t ON t.id = f.rowid JOIN albums a ON a.id = t.album_id"  # nosec B608 - a constant
        " WHERE tracks_fts MATCH ?",
        (fts,),
    )
    return [n for n in {n for r in rows for n in r.values()} if name in (_spoken(n), _GUEST.sub("", _spoken(n)))]


LONGEST_NAME = 500  # letters: nothing longer is looked for as a name


def _called(text: str, column: str) -> list[int]:
    """The tracks whose whole title, or whole album's title (`column`, as shown), is the search text."""
    name = _spoken(text)
    words = " ".join(re.findall(r"\w[\w\u0300-\u036f]*", unicodedata.normalize("NFC", name)))
    if not 2 <= len(name) <= LONGEST_NAME or not words:
        return []
    begins = " OR ".join(f'^ "{the}{unicodedata.normalize(form, words)}"' for the in ("", "the ") for form in ("NFC", "NFD"))
    rows = query(
        f"SELECT id, {column} AS name FROM tracks_shown WHERE id IN (SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?)",  # nosec B608 - a constant
        (f"{{{column}}} : ({begins})",),
    )
    return [r["id"] for r in rows if _spoken(r["name"]) == name]


def _liked(rows: list[dict]) -> list[dict]:
    """`liked` as the API says it: true or false, where SQLite has 1 or 0."""
    return [{**r, "liked": bool(r["liked"])} for r in rows]


def search_tracks(text: str, limit: int = 50, tag: str = "", liked: bool = False) -> list[dict]:
    """Tracks matching every word (`shared/cases/search.json`). When the text is an artist's name, the tracks of that artist before those that mention it.
    Then those of an album that is called so, together and in its order; songs that are called so; others with the words in their title; those of an album
    with the words in its title, together and in its order, the shortest title first; the rest. Else the best match first.
    `tag`: only on albums with this tag; `liked`: only the tracks liked."""
    q = _fts_query(text)
    if not q:
        return []
    artists, album, songs = json.dumps(_artists_called(text, q)), json.dumps(_called(text, "album")), json.dumps(_called(text, "title"))
    rows = query(
        "WITH named AS MATERIALIZED (SELECT rowid AS id FROM tracks_fts WHERE tracks_fts MATCH ?),"  # nosec B608 - constants
        " titled AS MATERIALIZED (SELECT rowid AS id FROM tracks_fts WHERE tracks_fts MATCH ?),"
        " hit AS MATERIALIZED (SELECT rowid AS id, bm25(tracks_fts, 10.0, 4.0, 2.0, 1.0) AS far,"
        " CASE WHEN rowid IN (SELECT value FROM json_each(?)) THEN 0 WHEN rowid IN (SELECT value FROM json_each(?)) THEN 1"
        " WHEN rowid IN named THEN 3 WHEN rowid IN titled THEN 2 ELSE 4 END AS place FROM tracks_fts WHERE tracks_fts MATCH ?)"
        f" SELECT t.id, {TITLE} AS title, {ARTIST} AS artist, t.duration, {TRACK_NO} AS track_no, t.album_disc AS disc_no,"
        " t.disc_name, t.album_id, a.title AS album, a.art_hash,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked"
        " FROM hit JOIN tracks t ON t.id = hit.id JOIN albums a ON a.id = t.album_id"
        " WHERE (? = '' OR EXISTS(SELECT 1 FROM u.album_tags g WHERE g.album_key = a.key AND g.tag = ?))"
        " AND (? = 0 OR EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path))"
        f" ORDER BY {ARTIST} IN (SELECT value FROM json_each(?)) DESC, a.artist IN (SELECT value FROM json_each(?)) DESC, place,"
        " CASE WHEN place IN (0, 3) THEN LENGTH(a.title) END, CASE WHEN place IN (0, 3) THEN t.album_id END,"
        f" CASE WHEN place IN (0, 3) THEN t.album_disc END, CASE WHEN place IN (0, 3) THEN {TRACK_NO} END,"
        " far, t.album_id, t.path LIMIT ?",
        (f"{{album}} : ({q})", f"{{title}} : ({q})", album, songs, q, tag, tag, int(liked), artists, artists, int(limit)),
    )
    return _liked(rows)


# Sort orders for the track list: column expression, then ties broken by album and track order
TRACK_SORTS = {
    "title": f"name_order({TITLE})",  # NULL for tracks without the tag, which come last, either way
    "artist": f"name_order({ARTIST})",
    "album": "name_order(a.title)",
    "year": f"NULLIF({YEAR}, 0)",
    "duration": "NULLIF(t.duration, 0)",
    "added": "t.mtime",
    "plays": "plays",
    "played": "last_played",
    "quality": "NULLIF(t.sample_rate * 100 + t.bits, 0)",
}


PLAYED = {
    "plays": "(SELECT COUNT(*) FROM u.plays p WHERE p.profile = wax_profile() AND p.track_path = t.path)",
    "last_played": "(SELECT MAX(played_at) FROM u.plays p WHERE +p.profile = wax_profile() AND p.track_path = t.path)",
}


def list_tracks(sort: str = "artist", desc: bool = False, text: str = "", offset: int = 0, limit: int = 200) -> dict:
    """Every track of the library, sorted on one column, a page at a time; `text` keeps the tracks matching every word."""
    order = TRACK_SORTS.get(sort, TRACK_SORTS["artist"])
    where, args = "", []
    q = _fts_query(text)
    if q:
        where, args = " WHERE t.id IN (SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?)", [q]
    # first which ones, then all about these only: what a track's likes and plays are is looked up for none that is not shown
    by = f", {PLAYED[order]} AS {order}" if order in PLAYED else ""
    with _lock:
        total = query(f"SELECT COUNT(*) AS n FROM tracks t{where}", tuple(args))[0]["n"]  # nosec B608 - constant SQL, bound values
        ids = query(
            f"SELECT t.id{by} FROM tracks t JOIN albums a ON a.id = t.album_id{where}"  # nosec B608 - order is from TRACK_SORTS, values are bound
            f" ORDER BY {order} IS NULL, {order} {'DESC' if desc else 'ASC'}, name_order(a.title), t.album_disc, {TRACK_NO}, t.path"
            " LIMIT ? OFFSET ?",
            (*args, max(1, min(int(limit), 500)), max(0, int(offset))),
        )
        rows = {r["id"]: r for r in _about([r["id"] for r in ids])}
    return {"total": total, "offset": offset, "tracks": _liked([rows[r["id"]] for r in ids])}


def _about(ids: list[int]) -> list[dict]:
    """What the list of tracks shows of these."""
    return query(
        f"SELECT t.id, {TITLE} AS title, {ARTIST} AS artist, t.album_id, a.title AS album, a.art_hash, {YEAR} AS year, {GENRE} AS genre,"
        " t.duration, t.mtime AS added, t.codec, t.sample_rate, t.bits,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked,"
        f" {PLAYED['plays']} AS plays, {PLAYED['last_played']} AS last_played"  # nosec B608 - constants
        " FROM json_each(?) j CROSS JOIN tracks t ON t.id = j.value JOIN albums a ON a.id = t.album_id",
        (json.dumps(ids),),
    )


def library_id() -> str:
    """A lasting name of this library.db. In another one, made again or taken from a backup, the numbers of albums and tracks may be others'."""
    return query("SELECT id FROM this_library")[0]["id"]


def server_id() -> str:
    """A lasting name of this server, with the owner's data: the library may be made again or restored, it stays the same."""
    return query("SELECT id FROM u.this_server")[0]["id"]


def catalog() -> dict:
    """The tracks of every album, for a client to keep. Only what the files and the owner's corrections say: it is the same for every
    profile, and stays the same while people listen, like and tag. What is empty is left out."""
    rows = query(
        f"SELECT t.album_id, t.id, {TITLE} AS title, {ARTIST} AS artist, {TRACK_NO} AS track_no, t.album_disc AS disc_no,"  # nosec B608 - constants
        " CASE WHEN t.set_no IS NOT NULL THEN a.title ELSE COALESCE(NULLIF(t.disc_name, ''), t.edit_album, t.album) END AS disc_title,"
        f" t.duration, t.codec, t.sample_rate, t.bits, {YEAR} AS year, t.mtime AS added, t.path, t.size, a.title AS album, a.key AS album_key"
        f" FROM tracks t JOIN albums a ON a.id = t.album_id ORDER BY t.album_id, t.album_disc, {TRACK_NO}, t.path"
    )
    albums: dict[int, dict] = {}
    for r in rows:
        album = albums.setdefault(r.pop("album_id"), {"key": r.pop("album_key"), "tracks": []})
        r["version"] = files.version(r["size"], r["added"])
        r["small"] = smaller.size(r["codec"], r["duration"], r["size"])
        if r["disc_title"] == r.pop("album"):
            del r["disc_title"]  # nothing the album does not say
        album["tracks"].append({k: v for k, v in r.items() if v or k in ("title", "size")})
    return {"library": library_id(), "albums": [{"id": i, **a} for i, a in albums.items()]}


def get_tracks(track_ids: list[int]) -> dict[int, dict]:
    """Track id -> track with its album's title and art, for the queue view."""
    ids = sorted(set(track_ids))
    if not ids:
        return {}
    marks = ",".join("?" * len(ids))
    rows = query(
        f"SELECT t.id, {TITLE} AS title, {ARTIST} AS artist, t.duration, t.album_id, t.album_disc AS disc_no, t.disc_name, a.title AS album, a.art_hash"  # nosec B608 - placeholders only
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


def track_ids_by_path(paths: list[str], since: float | None = None) -> dict[str, int]:
    """`since`: when the paths were written down. One that was renamed later (server/moved.py) leads to where the first rename after that
    took it, also when another file has its name now."""
    out: dict[str, int] = {}
    for i in range(0, len(paths), 500):  # stay under SQLite's variable limit
        chunk = paths[i : i + 500]
        rows = query(f"SELECT id, path FROM tracks WHERE path IN ({','.join('?' * len(chunk))})", tuple(chunk))  # nosec B608
        out.update({r["path"]: r["id"] for r in rows})
    if any(p not in out for p in paths):  # a queue from another system: see server/spelling.py
        from server import spelling

        have = {r["path"]: r["id"] for r in query("SELECT id, path FROM tracks")}
        out.update({old: have[new] for old, new in spelling.respelled(set(paths), set(have)).items()})
    if since is not None and paths:
        wanted, moves = set(paths), {}
        first: dict[str, float] = {}
        for r in query("SELECT old, new, at FROM u.old_names WHERE kind = 'track' AND at > ? ORDER BY at, new", (since,)):
            if r["old"] in wanted and first.setdefault(r["old"], r["at"]) == r["at"]:
                moves.setdefault(r["old"], []).append(r["new"])
        now = track_ids_by_path([new for news in moves.values() for new in news])
        for old, news in moves.items():
            out.pop(old, None)  # what is there now is another song
            if there := [now[new] for new in news if new in now]:
                out[old] = there[0]
    return out


def get_track(track_id: int) -> dict | None:
    """A track with the names it shows (the owner's corrections over its tags)."""
    rows = query("SELECT * FROM tracks WHERE id = ?", (track_id,))
    if not rows:
        return None
    t = rows[0]
    shown = {
        "title": "edit_title",
        "artist": "edit_artist",
        "album": "edit_album",
        "album_artist": "edit_album_artist",
        "year": "edit_year",
        "genre": "edit_genre",
    }
    return {**t, **{name: t[edit] for name, edit in shown.items() if t[edit] is not None}}


def set_of_disc(album_id: int) -> int | None:
    """The set that took in the album which had this id (a link, a page opened before it was grouped)."""
    rows = query("SELECT a.id FROM set_discs d JOIN albums a ON a.key = d.album_key WHERE d.album_id = ?", (album_id,))
    return rows[0]["id"] if rows else None


def level_key(track_id: int) -> str:
    """What the volume is levelled by for this track: its album; in a set, its disc; in a set made one disc, the whole of it."""
    key = f"CASE WHEN d.merged THEN d.album_key ELSE {HOME_KEY} END"
    joined = "tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key"
    rows = query(f"SELECT {key} AS key FROM {joined} WHERE t.id = ?", (track_id,))  # nosec B608 - constants
    return rows[0]["key"] if rows else ""


def counts() -> dict:
    with _lock:
        c = conn()
        return {
            "albums": c.execute("SELECT COUNT(*) FROM albums").fetchone()[0],
            "tracks": c.execute("SELECT COUNT(*) FROM tracks").fetchone()[0],
        }
