"""
wax-player: the owner's corrections of an album (title, artist, year, genres)

Three layers: what the owner wrote, the files' tags, and what MusicBrainz says, which is only offered. Music files are never
written. A correction is a row in user.db (u.album_edits), keyed by album key, so it survives scans and goes with a backup.

The album key is the folder and the title in the files' tags. It never comes from a correction, so nothing moves when an
album is corrected or the correction is undone: likes, tags, plays, listens, loudness and sets stay where they are.
rebuild_albums groups the tracks by their tags as before, then lays the corrections over the result:
- `albums` (and `set_discs`, for an album inside a set) say the corrected values; albums.file_values keeps the files' own;
- tracks.edit_* hold what a track shows instead of its tags (NULL: its tags). The tag columns are never changed: the code
  that groups albums reads those. What is shown is read through database.ARTIST, YEAR and GENRE.
- a track whose artist is the album's follows the album's new artist; guests and the artists of a compilation do not.
A set the owner made has its title, artist and year in u.album_sets: only its genres are kept here.
"""

from __future__ import annotations

import json
import re
import threading
import time

from server import database, spelling

EDITS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_edits (
    album_key TEXT NOT NULL,
    field     TEXT NOT NULL,               -- title, artist, year, genre
    value     TEXT NOT NULL,               -- '' for no genre, '0' for no year
    edited_at REAL NOT NULL,
    PRIMARY KEY (album_key, field)
);
"""

FIELDS = ("title", "artist", "year", "genre")
TRACK_COLUMNS = ("edit_album", "edit_album_artist", "edit_artist", "edit_year", "edit_genre")
MAX_TEXT = 300
ONLINE_GENRES = 3  # MusicBrainz lists many, the most used first
_VARIOUS = ("various artists", "various", "va")

_edit_lock = threading.Lock()  # one change at a time


class EditError(ValueError):
    """Shown to the owner as is."""


# ── used by the scanner, on its connection and inside its lock ──


def load(c) -> dict[str, dict]:
    """album key -> {field: value}"""
    out: dict[str, dict] = {}
    for key, field, value in c.execute("SELECT album_key, field, value FROM u.album_edits"):
        if field in FIELDS:
            out.setdefault(key, {})[field] = (int(value) if value.isdigit() else 0) if field == "year" else value
    return out


def follow(c, moves: dict[str, set[str]], alive: set[str]) -> None:
    """Albums whose key changed (retagged, joined or split by a rule of the scanner): their corrections follow, before the
    albums are written. `moves` and `alive` as in userdata.move_album_keys. The parts of a split album have titles of
    their own: the title stays behind."""
    for old, news in moves.items():
        if old in alive:
            continue
        for new in news:
            c.execute(
                "INSERT OR IGNORE INTO u.album_edits (album_key, field, value, edited_at)"
                " SELECT ?, field, value, edited_at FROM u.album_edits WHERE album_key = ? AND (field != 'title' OR ?)",
                (new, old, len(news) == 1),
            )
        c.execute("DELETE FROM u.album_edits WHERE album_key = ?", (old,))


def _same_artist(name: str) -> str:
    from server.scanner import _artist_key

    return _artist_key(spelling.same(name))


def lay(tracks: list[dict], files: dict, mine: dict) -> None:
    """Write an album's corrections on its tracks (edit_*). `files`: the album's values from the tags."""
    artist, old = mine.get("artist"), _same_artist(files["artist"])
    to_tracks = artist is not None and artist.casefold() not in _VARIOUS  # "Various Artists" is no track's artist
    for t in tracks:
        t["edit_album"], t["edit_album_artist"] = mine.get("title"), artist
        t["edit_year"], t["edit_genre"] = mine.get("year"), mine.get("genre")
        t["edit_artist"] = artist if to_tracks and t["artist"] and _same_artist(t["artist"]) == old else None


def file_values(values: dict) -> str:
    return json.dumps({f: values[f] for f in FIELDS}, ensure_ascii=False)


# ── reading ───────────────────────────────────────────────


def _row(album_id: int) -> dict:
    rows = database.query("SELECT id, key, title, artist, year, genre, file_values FROM albums WHERE id = ?", (album_id,))
    if not rows:
        raise KeyError("album not found")
    return rows[0]


def _files(album: dict) -> dict:
    """The album's values from the tags: the row's own when nothing is corrected."""
    return {**{f: album[f] for f in FIELDS}, **json.loads(album["file_values"] or "{}")}


def _online(info: dict | None) -> dict:
    """What MusicBrainz says of the album, for the fields it knows."""
    if not info or info.get("status") != "found":
        return {}
    genres = [g[:1].upper() + g[1:] for g in info.get("genres", [])[:ONLINE_GENRES]]
    year = info.get("first_release_date", "")[:4]
    found = {"title": info.get("title", ""), "artist": info.get("artist", ""), "year": int(year) if year.isdigit() else 0, "genre": ", ".join(genres)}
    return {f: v for f, v in found.items() if v}


def details(album_id: int, names: bool = False) -> dict:
    """What the edit form shows: for each field its value, the files' and MusicBrainz's. `names`: ask MusicBrainz for the
    title and artist of an album looked up before they were kept (one request)."""
    from server import albumsets, config, metadata

    album = _row(album_id)
    info = metadata.get_info(album["key"])
    missing = bool(config.METADATA_ONLINE and info and info.get("mbid") and "title" not in info)
    if missing and names:
        info, missing = metadata.add_names(album["key"], info), False
    files, online = _files(album), _online(info)
    edited = load_one(album["key"])
    return {
        "id": album_id,
        "set": bool(albumsets.set_id_of(album["key"])),
        "fields": {f: {"value": album[f], "files": files[f], "online": online.get(f), "edited": f in edited and album[f] != files[f]} for f in FIELDS},
        "names_missing": missing,
    }


def load_one(key: str) -> set[str]:
    return {r["field"] for r in database.query("SELECT field FROM u.album_edits WHERE album_key = ?", (key,))}


# ── correcting ────────────────────────────────────────────


def clean_text(value) -> str:
    if not isinstance(value, str):
        raise EditError("the title, the artist and the genres are text")
    value = " ".join(re.sub(r"[\x00-\x1f\x7f]", " ", value).split())
    if len(value) > MAX_TEXT:
        raise EditError(f"at most {MAX_TEXT} characters")
    return value


def clean_genres(value) -> str:
    """ "Folk,, chamber pop , folk" -> "Folk, chamber pop"."""
    seen: dict[str, str] = {}
    for g in re.split(r"[,;]", clean_text(value)):
        if g.strip():
            seen.setdefault(g.strip().casefold(), g.strip())
    return ", ".join(seen.values())


def clean_year(value) -> int:
    text = str(value).strip()
    if text in ("", "0"):
        return 0
    if not re.fullmatch(r"[0-9]{4}", text) or int(text) < 1000:
        raise EditError("the year must have four digits")
    return int(text)


def put(c, key: str, field: str, value, files_value) -> None:
    """Keep one correction, or forget it when it says what the files say. On the caller's connection, not committed."""
    if value == files_value:
        c.execute("DELETE FROM u.album_edits WHERE album_key = ? AND field = ?", (key, field))
    else:
        c.execute(
            "INSERT INTO u.album_edits (album_key, field, value, edited_at) VALUES (?, ?, ?, ?)"
            " ON CONFLICT(album_key, field) DO UPDATE SET value = excluded.value, edited_at = excluded.edited_at",
            (key, field, str(value), time.time()),
        )


def save(album_id: int, changes: dict) -> bool:
    """Correct an album. `changes`: field -> its new value, None for the files' own. Returns whether the album is looked
    up online again (its title or artist is another one)."""
    from server import albumsets, config, covers, metadata, player, scanner

    with _edit_lock:
        album = _row(album_id)
        files = _files(album)
        is_set = bool(albumsets.set_id_of(album["key"]))
        new: dict = {}
        for field in FIELDS:
            if field not in changes:
                continue
            if is_set and field != "genre":
                raise EditError("the title, the artist and the year of a set are changed with Edit set")
            value = changes[field]
            if value is None:
                new[field] = files[field]
                continue
            new[field] = clean_year(value) if field == "year" else clean_genres(value) if field == "genre" else clean_text(value)
            if field in ("title", "artist") and not new[field] and files[field]:
                raise EditError(f"give the album {'a title' if field == 'title' else 'an artist'}")
        if not new:
            raise EditError("nothing to change")
        with database.lock():
            c = database.conn()
            try:
                for field, value in new.items():
                    put(c, album["key"], field, value, files[field])
                c.commit()
            except Exception:
                c.rollback()
                raise
        albumsets.forget()  # likely sets show the albums' names
        scanner.rebuild_albums(only=albumsets.discs_in(album["key"]) if is_set else {album["key"]})
        albumsets.forget()
        database.rebuild_search_index()
        player.names_changed()
        renamed = any(metadata._norm(str(new[f])) != metadata._norm(str(album[f])) for f in ("title", "artist") if f in new)
        if not renamed or not config.METADATA_ONLINE:
            return False
        covers.forget_not_found(album["key"])  # no cover was found under the old name: worth another look
        metadata.look_again(album_id)
        return True
