"""
wax-player: an album's track titles from MusicBrainz, by hand

Some files say nothing useful in their tags ("Track 01"). An admin asks for the editions of one album, picks one, sees the old and the new titles
and keeps them. Nothing here runs by itself, and music files are never written.

A kept title is a row in user.db (u.track_edits), by the track's path: it survives scans, goes along with a renamed file and with a backup.
scanner.rebuild_albums lays it over the tag (tracks.edit_title); the tag stays as read, and is what albums, copies and moved files are compared by.
What is shown is read through database.TITLE.

Asked of MusicBrainz: the editions of the album it was matched with (one request), else a search by title, artist and number of tracks (and one or
two more). Nothing else is sent: the lengths are compared here. The answer stays in memory, so picking and keeping ask nothing.
"""

from __future__ import annotations

import http.client
import re
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
from collections import Counter

from server import config, database, fetching

TITLES_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.track_edits (
    track_path TEXT PRIMARY KEY,
    title      TEXT NOT NULL,
    source     TEXT NOT NULL,               -- the edition at MusicBrainz
    edited_at  REAL NOT NULL
);
"""

FIT_SECONDS = 3.0
MAX_TEXT = 300
MAX_TRACKS = 1000  # of an album that can be looked up
MAX_ANSWER = 5_000_000  # bytes
MAX_SHOWN = 12  # lines to choose from: editions with the very same titles are one
MAX_COMPARED = 10_000  # our tracks times theirs, to look for a better order by the lengths
MAX_COMPARED_ALL = 500_000  # the same for all editions together: nothing else runs for long meanwhile
GROUPS = 2  # albums of that name that are looked at after a search
KEEP_SECONDS = 1800
WAIT_SECONDS = 10.0  # for the search before
KEEP_ALBUMS = 4

_ID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")  # a number of MusicBrainz

_finding = threading.Lock()  # one search at a time
_lock = threading.Lock()  # around what is kept in memory
_found: dict[int, dict] = {}  # album id -> {"at", "editions": {id: {track id: title}}, "files": {track id: its file}}
_before: dict[int, tuple[dict, list[tuple]]] = {}  # album id -> the files and the rows before the last change: Undo


class TitlesError(ValueError):
    """Shown to the owner as is. `why` is for a client: busy, offline, off, old, or "" for what was asked wrongly."""

    def __init__(self, message: str, why: str = ""):
        super().__init__(message)
        self.why = why


# ── used by the scanner ───────────────────────────────────


def load(c) -> dict[str, str]:
    return {r[0]: r[1] for r in c.execute("SELECT track_path, title FROM u.track_edits")}


def behind() -> set[str]:
    """The folders of tracks that do not show their kept title, or still one that went along with its file: grouped again, they are right."""
    rows = database.query(
        "SELECT DISTINCT t.folder FROM tracks t LEFT JOIN u.track_edits e ON e.track_path = t.path"
        " WHERE t.edit_title IS NOT CASE WHEN e.title != COALESCE(t.title, '') THEN e.title END"
    )
    return {r["folder"] for r in rows}


# ── asking ────────────────────────────────────────────────


def _ask(what: str, **params) -> dict:
    from server import metadata

    try:
        answer = metadata.http_json(f"{metadata.MB}/{what}?{urllib.parse.urlencode({**params, 'fmt': 'json'})}", tries=3, most=MAX_ANSWER)
    except urllib.error.HTTPError as e:
        raise TitlesError("MusicBrainz is busy", "busy") from e
    except (http.client.HTTPException, fetching.Broken) as e:  # the line went in the middle of the answer
        raise TitlesError("MusicBrainz is busy", "busy") from e
    except OSError as e:
        raise TitlesError("No internet", "offline") from e
    except (ValueError, RecursionError) as e:
        raise TitlesError("MusicBrainz gave an answer that cannot be read", "busy") from e
    return answer if isinstance(answer, dict) else {}


def _is_id(v) -> bool:
    return isinstance(v, str) and _ID.fullmatch(v) is not None


def _list(d, name: str) -> list[dict]:
    """What stands there as a list of objects: an answer from outside may have anything in it."""
    found = d.get(name) if isinstance(d, dict) else None
    return [x for x in found if isinstance(x, dict)] if isinstance(found, list) else []


def _text(v) -> str:
    """One line of text, as the library writes its own."""
    if not isinstance(v, str):
        return ""
    v = "".join(" " if unicodedata.category(c) in ("Cc", "Cs", "Zl", "Zp") else c for c in v[: MAX_TEXT * 4])  # Cs: half a sign
    return unicodedata.normalize("NFC", " ".join(v.split()))[:MAX_TEXT]


def _editions_of(group: str, pages: int) -> list[dict]:
    """Of an album with many editions MusicBrainz says some at a time."""
    out: list[dict] = []
    for _ in range(pages):
        answer = _ask("release", **{"release-group": group, "inc": "recordings media", "limit": 100, "offset": len(out)})
        page = _list(answer, "releases")
        out += page
        if not page or len(out) >= _number(answer.get("release-count")):
            break
    return out


def _search(title: str, artist: str, tracks: int) -> list[str]:
    """The albums of that name, those with an edition of as many tracks first."""
    from server import metadata

    title = metadata.clean_title(title)
    words = [f'release:"{metadata._lucene(title)}"']
    if artist:
        various = artist.casefold() in metadata.VARIOUS
        words.append(f"arid:{metadata.VARIOUS_MBID}" if various else f'artist:"{metadata._lucene(artist)}"')
    groups: dict[str, bool] = {}
    for r in _list(_ask("release", query=" AND ".join(words), limit=25), "releases"):
        group = r.get("release-group")
        i = group.get("id") if isinstance(group, dict) else None
        if _is_id(i):
            groups[i] = groups.get(i, False) or r.get("track-count") == tracks
    return sorted(groups, key=lambda i: not groups[i])[:GROUPS]  # else as MusicBrainz has them: the best first


# ── reading an edition ────────────────────────────────────


def _number(v) -> int:
    return v if isinstance(v, int) and not isinstance(v, bool) and 0 <= v < 100_000_000 else 0


def _edition(r: dict) -> dict | None:
    """One edition, from MusicBrainz's words to ours. None without its number or a title."""
    tracks, formats = [], []
    for at, medium in enumerate(_list(r, "media"), 1):
        kind = _text(medium.get("format"))
        if kind and kind not in formats:
            formats.append(kind)
        for n, t in enumerate(_list(medium, "tracks"), 1):
            length = _number(t.get("length"))
            tracks.append(
                {"disc": _number(medium.get("position")) or at, "no": _number(t.get("position")) or n, "title": _text(t.get("title")), "length": length / 1000}
            )
    if not _is_id(r.get("id")) or not any(t["title"] for t in tracks) or len(tracks) > MAX_TRACKS:
        return None
    date = _text(r.get("date"))[:4]
    event = next(iter(_list(r, "release-events")), {})
    area = event.get("area")
    return {
        "id": r["id"],
        "year": int(date) if date.isdecimal() and date.isascii() and len(date) == 4 else 0,
        "country": _text(area.get("name")).strip("[]") if isinstance(area, dict) else "",  # "[Worldwide]"
        "format": " + ".join(formats[:3]),
        "tracks": tracks,
    }


# ── which of their tracks is which of ours ────────────────


def _fits(ours: dict, theirs: dict) -> bool | None:
    """None: one of the two lengths is not known."""
    if not ours["duration"] or not theirs["length"]:
        return None
    return abs(ours["duration"] - theirs["length"]) <= FIT_SECONDS


def _by_number(ours: list[dict], theirs: list[dict]) -> list[dict | None]:
    at = {(t["disc"], t["no"]): t for t in theirs}
    mine = [(t["disc_no"] or 1, t["track_no"]) for t in ours]
    return [at.get(n) for n in mine] if len(set(mine)) == len(mine) else [None] * len(ours)


def _by_length(ours: list[dict], theirs: list[dict]) -> list[dict | None]:
    """The most pairs that are as long, both in their order: for an edition with other tracks in between."""
    n, m = len(ours), len(theirs)
    best = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n - 1, -1, -1):
        for j in range(m - 1, -1, -1):
            best[i][j] = max(best[i + 1][j], best[i][j + 1], best[i + 1][j + 1] + 1 if _fits(ours[i], theirs[j]) else 0)
    out: list[dict | None] = [None] * n
    i = j = 0
    while i < n and j < m:
        if best[i][j] == best[i + 1][j]:
            i += 1
        elif best[i][j] == best[i][j + 1]:
            j += 1
        else:
            out[i], i, j = theirs[j], i + 1, j + 1
    return out


def pair(ours: list[dict], theirs: list[dict], compare: bool = True) -> list[dict | None]:
    """For each of our tracks the one of the edition: by disc and number, in the order they stand when there are as many, or by length,
    whichever has the most that are as long. The first of these wins when two are as good. Not `compare`: without the last of them."""
    ways = [_by_number(ours, theirs)]
    if len(ours) == len(theirs):
        ways.append(list(theirs))

    def good(way: list) -> tuple[int, int]:
        return sum(bool(t and _fits(o, t)) for o, t in zip(ours, way, strict=True)), sum(t is not None for t in way)

    if compare and max(good(w)[0] for w in ways) < len(ours) and len(ours) * len(theirs) <= MAX_COMPARED:
        other = _by_length(ours, theirs)
        if good(other)[0] > max(good(w)[0] for w in ways):
            return other
    return max(ways, key=good)


def _shown(ours: list[dict], same: list[dict], compare: bool = True) -> dict:
    """One line to choose: an edition, with those that have the very same titles."""
    edition = same[0]
    titles = []
    for o, t in zip(ours, pair(ours, edition["tracks"], compare), strict=True):
        new = t["title"] if t else ""
        titles.append(
            {
                "track": o["id"], "disc": o["disc_no"] or 1, "no": o["track_no"], "old": o["title"] or "", "new": new,
                "duration": o["duration"] or 0, "length": t["length"] if t else 0, "fits": _fits(o, t) if t else None, "same": new == (o["title"] or ""),
            }
        )  # fmt: skip
    known = any(t["length"] for t in edition["tracks"])
    years = [e["year"] for e in same if e["year"]]
    return {
        "id": edition["id"],
        "editions": len(same),
        "from": min(years, default=0),
        "to": max(years, default=0),
        "country": edition["country"] if len(same) == 1 else "",
        "format": edition["format"] if len(same) == 1 else "",
        "track_count": len(edition["tracks"]),
        "fits": sum(t["fits"] is True for t in titles) if known else None,
        "changes": sum(bool(t["new"]) and not t["same"] for t in titles),
        "first": [t["title"] for t in edition["tracks"] if t["title"]][:4],
        "titles": titles,
    }


# signs that editions write in two ways: no other title
_SIGNS = str.maketrans({"\u2019": "'", "\u2018": "'", "\u201c": '"', "\u201d": '"', "\u2010": "-", "\u2011": "-", "\u2013": "-", "\u2026": "..."})


def _choices(ours: list[dict], releases: list[dict]) -> list[dict]:
    same: dict[tuple, list[dict]] = {}
    for e in (e for r in releases if (e := _edition(r))):
        same.setdefault(tuple((t["disc"], t["no"], t["title"].translate(_SIGNS)) for t in e["tracks"]), []).append(e)
    for es in same.values():
        written = Counter(tuple(t["title"] for t in e["tracks"]) for e in es)
        # one that tells the lengths speaks for them, written as most of them are
        es.sort(key=lambda e: (-sum(bool(t["length"]) for t in e["tracks"]), -written[tuple(t["title"] for t in e["tracks"])]))
    out, compared = [], 0
    for es in sorted(same.values(), key=len, reverse=True):  # what most editions say first
        compared += len(ours) * len(es[0]["tracks"])
        out.append(_shown(ours, es, compared <= MAX_COMPARED_ALL))
    # the most that fit; those that tell no lengths after them; then as many tracks as ours, and what most editions say
    out.sort(key=lambda s: (s["fits"] is None, -(s["fits"] or 0), s["track_count"] != len(ours), -s["editions"], s["from"] or 9999))
    return [s for s in out if any(t["new"] for t in s["titles"])][:MAX_SHOWN]


# ── for the page ──────────────────────────────────────────


def _tracks(album_id: int) -> list[dict]:
    rows = database.query(
        f"SELECT t.id, t.path, {database.TITLE} AS title, t.title AS tag, t.duration, t.album_disc AS disc_no, {database.TRACK_NO} AS track_no"  # nosec B608
        f" FROM tracks t WHERE t.album_id = ? ORDER BY t.album_disc, {database.TRACK_NO}, t.path",
        (album_id,),
    )
    if not rows:
        raise KeyError("album not found")
    return rows


def find(album_id: int, title: str = "", artist: str = "") -> dict:
    """The editions of an album, the best first, each with its titles beside ours. `title` and `artist`: other words, typed by the person."""
    from server import metadata

    title, artist = _text(title), _text(artist)
    album = database.query("SELECT key, title, artist FROM albums WHERE id = ?", (album_id,))
    if not album:
        raise KeyError("album not found")
    ours = _tracks(album_id)
    if not config.METADATA_ONLINE:
        raise TitlesError("This server does not look anything up online", "off")
    if len(ours) > MAX_TRACKS:
        raise TitlesError("this album has too many tracks to look up")
    if not _finding.acquire(timeout=WAIT_SECONDS):  # the same person, perhaps, who closed the window and opened it again
        raise TitlesError("Another album is being looked up", "busy")
    try:
        found = []
        info = None if title or artist else metadata.get_info(album[0]["key"])
        if info and info.get("status") == "found" and _is_id(info.get("mbid")):
            found = _choices(ours, _editions_of(info["mbid"], 3))
        if not found:
            words = (title, artist) if title or artist else (album[0]["title"], album[0]["artist"])
            if words[0]:
                releases = [r for g in _search(words[0], words[1], len(ours)) for r in _editions_of(g, 2)]
                found = _choices(ours, releases)
    finally:
        _finding.release()
    kept = {s["id"]: {t["track"]: t["new"] for t in s["titles"] if t["new"]} for s in found}
    with _lock:
        _found.pop(album_id, None)
        _found[album_id] = {"at": time.monotonic(), "editions": kept, "files": {t["id"]: _file(t) for t in ours}}
        for old in list(_found)[:-KEEP_ALBUMS]:
            del _found[old]
    return {"editions": found}


def _file(t: dict) -> tuple:
    """The file that a track is now. Another may get its name, and with it the track's id, while somebody compares titles."""
    return t["path"], t["tag"], t["duration"]


def _ids(v) -> set[int]:
    if not isinstance(v, list) or len(v) > MAX_TRACKS or any(isinstance(i, bool) or not isinstance(i, int) for i in v):
        raise TitlesError("tracks are a list of numbers")
    return set(v)


def save(album_id: int, body: dict) -> None:
    """{"edition", "tracks": [ids]}: these tracks get the titles of that edition, as `find` showed them; {"files": true or [ids]}: back to
    the files' own; {"undo": true}: as it was before the last change."""
    ours = {t["id"]: t for t in _tracks(album_id)}
    if body.get("undo") is True:
        return _keep(album_id, ours, None)
    if "files" in body:
        which = set(ours) if body["files"] is True else _ids(body["files"]) & set(ours)
        return _keep(album_id, ours, {ours[i]["path"]: ("", "") for i in which})
    which = _ids(body.get("tracks"))
    edition = body.get("edition")
    with _lock:
        kept = _found.get(album_id)
        titles = kept["editions"].get(edition) if kept and isinstance(edition, str) and time.monotonic() - kept["at"] < KEEP_SECONDS else None
    if titles is None:
        raise TitlesError("Look for the titles once more", "old")
    which &= titles.keys() & ours.keys()
    if any(_file(ours[i]) != kept["files"][i] for i in which):
        raise TitlesError("The files changed: look for the titles once more", "old")
    new = {ours[i]["path"]: (titles[i], edition) for i in which}
    if not new:
        raise TitlesError("nothing to change")
    _keep(album_id, ours, new)


def _keep(album_id: int, ours: dict[int, dict], new: dict[str, tuple[str, str]] | None) -> None:
    """`new`: path -> (title, edition), a title of "" for the file's own. None: Undo."""
    from server import albumsets, player, scanner

    tags = {t["path"]: t["tag"] or "" for t in ours.values()}
    files = {t["path"]: _file(t) for t in ours.values()}
    with database.lock():
        c = database.conn()
        rows = {r["track_path"]: tuple(r) for r in c.execute("SELECT track_path, title, source, edited_at FROM u.track_edits") if r["track_path"] in tags}
        with _lock:
            before = _before.pop(album_id, None)
            if new is None and before is None:
                raise TitlesError("there is nothing to undo")
            if new is not None:
                _before[album_id] = files, [(p, *rows.get(p, (p, "", "", 0.0))[1:]) for p in new]
                for old in list(_before)[:-KEEP_ALBUMS]:
                    del _before[old]
        if before and new is None:
            put = [r for r in before[1] if files.get(r[0]) == before[0][r[0]]]  # one whose file is another now stays as it is
        else:
            put = [(p, title, source, time.time()) for p, (title, source) in (new or {}).items()]
        c.executemany("DELETE FROM u.track_edits WHERE track_path = ?", [(r[0],) for r in put])
        c.executemany("INSERT INTO u.track_edits VALUES (?, ?, ?, ?)", [r for r in put if r[1] and r[1] != tags[r[0]]])
        c.commit()
        key = c.execute("SELECT key FROM albums WHERE id = ?", (album_id,)).fetchone()["key"]
    scanner.rebuild_albums(only=albumsets.discs_in(key) if albumsets.set_id_of(key) else {key})
    database.rebuild_search_index()
    player.names_changed()
