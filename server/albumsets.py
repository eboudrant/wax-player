"""
wax-player: albums the owner grouped by hand into one multi-disc album ("sets")

The scanner joins discs when their folders, titles or MusicBrainz say so (server/scanner.py, server/boxsets.py). Discs
with titles of their own stay apart, as nothing sure says that they belong together: the owner can group them.

A set is the owner's data, in user.db: u.album_sets (title, artist, year, cover) and u.album_set_discs (its discs, by
album key, in order, with a name each). Nothing of a disc is rewritten: rebuild_albums works out every track's album
as before (tracks.home_key), then lays the sets over the result. The albums of a set leave the `albums` table for
`set_discs`, their tracks go to the set's album, and their own data (tags, likes, cover, info, Discogs link,
loudness, plays and listens) stays under their own keys. Ungrouping only takes the layer away.
- The set has tags, a like, a cover and info of its own, under its own key. It starts with the discs' tags together.
- What the owner added to the set (a tag, a like) goes to its discs when they leave it.
- A disc whose folder is gone keeps its place, and is back with its folder.
- A set taken apart is kept (`ungrouped`), so Undo brings it back as it was.

Suggestions (likely sets) come from folders, never from equal titles: those are nearly always copies.
"""

from __future__ import annotations

import hashlib
import json
import re
import threading
import time
import uuid
from collections import Counter

from server import database, profiles

SET_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_sets (
    id        TEXT PRIMARY KEY,            -- random: the set's album key is made from it
    title     TEXT NOT NULL,
    artist    TEXT NOT NULL,
    year      INTEGER NOT NULL DEFAULT 0,
    cover     TEXT NOT NULL DEFAULT '',    -- key of the disc whose cover is the set's ('': the first one with a cover)
    inherited TEXT NOT NULL DEFAULT '{}',  -- JSON: the tags and who liked a disc (profiles; true before them)
    created   REAL NOT NULL,
    ungrouped REAL NOT NULL DEFAULT 0      -- when the owner took it apart (0: in use)
);
CREATE TABLE IF NOT EXISTS u.album_set_discs (
    set_id   TEXT NOT NULL,
    disc_key TEXT NOT NULL,                -- album key of the disc
    position INTEGER NOT NULL,
    name     TEXT NOT NULL DEFAULT '',     -- shown next to "Disc 3"
    title    TEXT NOT NULL DEFAULT '',     -- the album's own title, to name a disc that is not in the library now
    PRIMARY KEY (set_id, disc_key)
);
CREATE INDEX IF NOT EXISTS u.album_set_discs_key ON album_set_discs(disc_key);
CREATE TABLE IF NOT EXISTS u.set_refusals (
    place   TEXT PRIMARY KEY,              -- folder the owner said is not a set
    created REAL NOT NULL
);
"""

SEP = "\x1f"
KEY_PREFIX = f"set{SEP}"
MIN_DISCS, MAX_DISCS = 2, 100
MAX_TEXT = 300

_edit_lock = threading.Lock()  # one change at a time


class SetError(ValueError):
    """Shown to the owner as is."""

    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


def set_key(set_id: str) -> str:
    return f"{KEY_PREFIX}{set_id}"


def set_id_of(album_key: str) -> str:
    """The set an album key stands for, '' for an ordinary album."""
    return album_key[len(KEY_PREFIX) :] if album_key.startswith(KEY_PREFIX) else ""


def _ref(disc_key: str) -> str:
    """A disc of a set as the page names it: grouped discs have no album id."""
    return hashlib.sha1(disc_key.encode(), usedforsecurity=False).hexdigest()[:16]


def _clean(text, limit: int = MAX_TEXT) -> str:
    return " ".join(str(text or "").split())[:limit]


# ── used by the scanner, on its connection and inside its lock ──


def load(c) -> list[dict]:
    """The sets in use, each with its discs in order."""
    sets = [dict(r) for r in c.execute("SELECT * FROM u.album_sets WHERE ungrouped = 0 ORDER BY created, id")]
    discs: dict[str, list[dict]] = {}
    for r in c.execute("SELECT set_id, disc_key, position, name, title FROM u.album_set_discs ORDER BY position, disc_key"):
        discs.setdefault(r["set_id"], []).append(dict(r))
    for s in sets:
        s["discs"] = discs.get(s["id"], [])
    return sets


def whole_sets(c, keys: set[str]) -> set[str]:
    """These albums and all discs of the sets they are in: a set is never worked out from a part of it. Two sets may name the same album
    (their discs became one when they were tagged anew), so the discs of the one lead to the other."""
    keys, sets = set(keys), [{d["disc_key"] for d in s["discs"]} for s in load(c)]
    while more := {k for discs in sets if discs & keys for k in discs} - keys:
        keys |= more
    return keys


def follow(c, moves: dict[str, set[str]], alive: set[str]) -> None:
    """Albums whose key changed (retagged, joined or split by a rule of the scanner): the sets that hold them follow.
    `moves` and `alive` as in userdata.move_album_keys."""
    for old, news in moves.items():
        if old in alive:
            continue
        for row in [dict(r) for r in c.execute("SELECT * FROM u.album_set_discs WHERE disc_key = ?", (old,))]:
            c.execute("DELETE FROM u.album_set_discs WHERE set_id = ? AND disc_key = ?", (row["set_id"], old))
            for new in sorted(news):  # several when the album was split: side by side, at the old one's place
                c.execute(
                    "INSERT OR IGNORE INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES (?, ?, ?, ?, ?)",
                    (row["set_id"], new, row["position"], row["name"], row["title"]),
                )
        c.execute("UPDATE u.album_sets SET cover = ? WHERE cover = ?", (sorted(news)[0], old))


# ── suggestions ───────────────────────────────────────────

_NUMBERS = {"one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "i": 1, "ii": 2, "iii": 3, "iv": 4, "v": 5, "vi": 6, "vii": 7, "viii": 8, "ix": 9, "x": 10}
_WORD = r"(\d{1,2}|[ivx]{1,4}|one|two|three|four|five)"
DISC_MARK = re.compile(rf"(?<![a-z])(?:cd|disc|disk|disque|part|pt)\s*[-_.#]?\s*{_WORD}(?![a-z0-9])", re.IGNORECASE)
SERIES_MARK = re.compile(rf"(?<![a-z])(?:cd|disc|disk|disque|part|pt|volume|vol|no|n)\s*[-_.#]*\s*{_WORD}(?![a-z0-9])", re.IGNORECASE)
_DISC_LEAD = re.compile(r"^\s*(?:cd|disc|disk|disque)\s*[-_.#]?\s*\d{1,2}\s*[-–—:._]\s*", re.IGNORECASE)  # "CD 1 - Parallel"
_LAST_MARK = re.compile(r"[\s\-–—:,_.(\[]*(?:(?<![a-z])(?:cd|disc|disk|disque|part|pt|volume|vol|no|n)\s*[-_.#]*)?\s*$", re.IGNORECASE)
_GENERIC_TRACK = re.compile(r"^(?:track|piste|titre|untitled)?\d*$")


def _mark(text: str, pattern=DISC_MARK) -> tuple[int, str] | None:
    """'Paper Part 2' -> (2, 'paper'): the number, and what comes before it."""
    from server.scanner import _loose

    m = pattern.search(text)
    if not m:
        return None
    v = m.group(1).lower()
    n = int(v) if v.isdigit() else _NUMBERS.get(v, 0)
    return (n, _loose(text[: m.start()])) if n else None


def _units() -> dict[str, dict]:
    """Every album before the sets: the ones of the library and the discs inside sets."""
    from server.scanner import _loose, album_folder

    units = {
        r["key"]: {**r, "set_key": ""}
        for r in database.query("SELECT id, key, title, artist, year, genre, folder, track_count, duration, format, art_hash FROM albums")
        if not set_id_of(r["key"])
    }
    for r in database.query(
        "SELECT NULL AS id, disc_key AS key, title, artist, year, genre, folder, track_count, duration, format, art_hash, album_key AS set_key FROM set_discs"
    ):
        units[r["key"]] = r
    for u in units.values():
        u["songs"], u["disc_dirs"], u["discs"] = set(), {}, set()
    for t in database.query(
        "SELECT t.folder, t.title, t.album_disc, COALESCE(NULLIF(t.home_key, ''), a.key) AS key FROM tracks t JOIN albums a ON a.id = t.album_id"
    ):
        u = units.get(t["key"])
        if not u:
            continue
        u["discs"].add(t["album_disc"])
        song = _loose(t["title"])
        if not _GENERIC_TRACK.match(song):
            u["songs"].add(song)
        parent, disc = album_folder(t["folder"])
        if disc:
            u["disc_dirs"][parent] = min(disc, u["disc_dirs"].get(parent, disc))
    return units


def _copies(units: list[dict]) -> bool:
    """Two of them hold the same songs: copies of one album, not discs of a set."""
    for i, a in enumerate(units):
        for b in units[i + 1 :]:
            small = min(len(a["songs"]), len(b["songs"]))
            if small and len(a["songs"] & b["songs"]) * 2 >= small:
                return True
    return False


def _clusters(units: dict[str, dict]) -> dict[str, list[tuple[int, dict]]]:
    """Likely sets: folder -> [(disc number, album)] in order.
    - disc subfolders (CD1/, CD2/) of one folder that make several albums, each with a title of its own;
    - a folder holding nothing but folders numbered as discs or parts ("Paper/Part 1", "/Part 2")."""
    out: dict[str, list[tuple[int, dict]]] = {}
    by_dir: dict[str, list[tuple[int, dict]]] = {}
    for u in units.values():
        for parent, disc in u["disc_dirs"].items():
            by_dir.setdefault(parent, []).append((disc, u))
    for place, discs in by_dir.items():
        if len(discs) >= MIN_DISCS and len({n for n, _ in discs}) == len(discs):
            out[place] = discs
    inside: dict[str, list[dict]] = {}  # folder -> the albums anywhere under it
    for u in units.values():
        parts = u["folder"].split("/")
        for i in range(1, len(parts)):
            inside.setdefault("/".join(parts[:i]), []).append(u)
    for place, kids in inside.items():
        if len(kids) < MIN_DISCS or any(k["folder"].rpartition("/")[0] != place for k in kids):
            continue
        marks = [(_mark(k["folder"].rpartition("/")[2]), k) for k in kids]
        if all(m for m, _ in marks) and len({m[0] for m, _ in marks}) == len(marks):
            out.setdefault(place, [(m[0], k) for m, k in marks])
    out = {p: sorted(d, key=lambda x: (x[0], x[1]["folder"])) for p, d in out.items() if len(d) <= MAX_DISCS}
    return {p: d for p, d in out.items() if not _copies([u for _, u in d])}


def _folder_name(place: str, artist: str) -> str:
    """'x/2006 - Kite – Parallel [FLAC]' -> 'Parallel'."""
    name = place.rpartition("/")[2]
    year = re.compile(r"^\s*[(\[]?(?:19|20)\d\d(?:[.-]\d\d)?[)\]]?\s*[-–—.]?\s*")
    name = year.sub("", name)
    if artist:
        name = re.sub(rf"^\s*{re.escape(artist)}\s*[-–—_:]\s*", "", name, flags=re.IGNORECASE)
    name = year.sub("", name)
    while True:
        shorter = re.sub(r"\s*(?:\([^()]*\)|\[[^\[\]]*\])\s*$", "", name)
        if shorter == name or not shorter:
            return name.strip(" -–—_")
        name = shorter


def propose_title(titles: list[str], place: str, artist: str) -> str:
    """What the titles share, without a disc marking ('ORBITS: Low Tide', 'ORBITS: Remixes' -> 'ORBITS'), else the folder's name."""
    words = [t.split() for t in titles]
    shared = []
    for group in zip(*words, strict=False):
        if len({w.casefold() for w in group}) != 1:
            break
        shared.append(group[0])
    text = " ".join(shared)
    while (shorter := _LAST_MARK.sub("", text)) != text:
        text = shorter
    if len(re.sub(r"[\W_]+", "", text)) >= 3:
        return text
    return (_folder_name(place, artist) if place else "") or titles[0]


def propose_name(title: str, set_title: str) -> str:
    """A disc's name in its set: 'ORBITS: Low Tide' in 'ORBITS' -> 'Low Tide', 'CD 1 - Parallel' -> 'Parallel'."""
    name = _DISC_LEAD.sub("", title).strip()
    if set_title and name.casefold().startswith(set_title.casefold()):
        rest = name[len(set_title) :]
        if rest[:1] == "" or not rest[0].isalnum():
            name = rest.strip(" -–—:,._") or name
    return name or title


def _proposal(place: str, units: list[dict]) -> dict:
    """Title, artist, year and disc names for these albums."""
    count = Counter(u["artist"] for u in units)
    artist, n = count.most_common(1)[0]
    if n * 2 <= len(units):  # no main artist: the one the folder names, else the first disc's
        folder = place.rpartition("/")[2].casefold()
        artist = next((a for a in count if a and a.casefold() in folder), units[0]["artist"])
    title = propose_title([u["title"] for u in units], place, artist)
    years = Counter(u["year"] for u in units if u["year"])
    return {
        "title": title,
        "artist": artist,
        "year": years.most_common(1)[0][0] if years else 0,
        "genre": _genre_of(units),
        "discs": [_unit_json(u, propose_name(u["title"], title)) for u in units],
    }


def _genre_of(units: list[dict]) -> str:
    """The genres most of the tracks have: what a set says until the owner writes others."""
    count: Counter = Counter()
    for u in units:
        if u["genre"]:
            count[u["genre"]] += u["track_count"]
    return count.most_common(1)[0][0] if count else ""


def _unit_json(u: dict, name: str = "") -> dict:
    return {
        "id": u["id"],
        "ref": _ref(u["key"]),
        "name": name,
        "title": u["title"],
        "artist": u["artist"],
        "year": u["year"],
        "track_count": u["track_count"],
        "duration": u["duration"],
        "art_hash": u["art_hash"],
        "disc_count": max(1, len(u["discs"])),
    }


_cache: tuple | None = None
_cache_lock = threading.Lock()


def forget() -> None:
    """The albums changed: likely sets are looked for again."""
    global _cache
    with _cache_lock:
        _cache = None


def _found() -> tuple[dict, dict]:
    """(albums before the sets, likely sets), kept until the albums are regrouped."""
    global _cache
    from server import scanner

    stamp = (scanner.grouping_count(), database.counts()["albums"])
    with _cache_lock:
        if _cache and _cache[0] == stamp:
            return _cache[1], _cache[2]
    units = _units()
    clusters = _clusters(units)
    with _cache_lock:
        _cache = (stamp, units, clusters)
    return units, clusters


def _refused() -> set[str]:
    return {r["place"] for r in database.query("SELECT place FROM u.set_refusals")}


def _open_clusters() -> list[tuple[str, list[tuple[int, dict]], str]]:
    """Likely sets with something left to do: (folder, discs, key of the set some of them are in already, or '')."""
    from server import scanner

    _, clusters = _found()
    refused = _refused()
    arriving = scanner.arriving_album_ids()
    out = []
    for place, discs in clusters.items():
        if place in refused or any(u["id"] in arriving for _, u in discs):
            continue
        grouped = {u["set_key"] for _, u in discs if u["set_key"]}
        left = [d for d in discs if not d[1]["set_key"]]
        if not left or len(grouped) > 1:
            continue
        if grouped:
            out.append((place, left, grouped.pop()))
        else:
            out.append((place, discs, ""))
    return out


def suggestions() -> list[dict]:
    """Likely sets for Settings > Tidy up, by artist and title. "album": the set to add the discs to, when there is one."""
    out = []
    for place, discs, key in _open_clusters():
        s = {"place": place, "folder": database.display_path(place), **_proposal(place, [u for _, u in discs]), "album": None}
        if key:
            rows = database.query("SELECT id, title, artist FROM albums WHERE key = ?", (key,))
            if not rows:
                continue
            s.update(album=rows[0]["id"], title=rows[0]["title"], artist=rows[0]["artist"])
        out.append(s)
    return sorted(out, key=lambda s: (s["artist"].casefold(), s["title"].casefold()))


def suggestion_for(album_id: int) -> dict | None:
    """The likely set this album is a disc of, for its page: {"place", "disc", "count", "album", "title"}."""
    for place, discs, key in _open_clusters():
        for number, u in discs:
            if u["id"] == album_id:
                rows = database.query("SELECT id, title FROM albums WHERE key = ?", (key,)) if key else []
                return {
                    "place": place,
                    "disc": number,
                    "count": len(discs),
                    "album": rows[0]["id"] if rows else None,
                    "title": rows[0]["title"] if rows else "",
                }
    return None


def _series(units: dict[str, dict], album: dict) -> list[dict]:
    """Albums that may go with this one (volumes of a series), only offered in the grouping step: the same artist and
    the same title before another number, or folders side by side that differ by a number."""
    from server.scanner import _artist_key

    def marks(u: dict) -> list[tuple]:
        parent, _, last = u["folder"].rpartition("/")
        found = []
        for where, scope, text in (("title", _artist_key(u["artist"]), u["title"]), ("folder", parent, last)):
            m = _mark(text, SERIES_MARK)
            if m and m[1]:
                found.append(((where, scope, m[1]), m[0]))
        return found

    mine = dict(marks(album))
    out: dict[str, tuple[int, dict]] = {}
    for u in units.values():
        if u["key"] == album["key"] or u["set_key"] or _copies([u, album]):
            continue
        for k, n in marks(u):
            if k in mine and n != mine[k]:
                out[u["key"]] = (n, u)
    found = [u for _, u in sorted(out.values(), key=lambda x: (x[0], x[1]["title"]))]
    return [u for i, u in enumerate(found) if not any(_copies([u, v]) for v in found[:i])][:12]


def _shown_genre(key: str) -> str:
    rows = database.query("SELECT genre FROM albums WHERE key = ?", (key,))
    return rows[0]["genre"] if rows else ""


def draft(album_ids: list[int]) -> dict:
    """What the grouping step starts from: a set to edit (with the other albums selected added to it), one album with
    its likely set filled in, or the albums selected on the wall, in that order. "more": albums that may belong too,
    one tap away."""
    keys = []
    for album_id in dict.fromkeys(album_ids):
        rows = database.query("SELECT key FROM albums WHERE id = ?", (album_id,))
        if not rows:
            raise KeyError("album not found")
        keys.append(rows[0]["key"])
    sets = [k for k in keys if set_id_of(k)]
    if not keys:
        raise KeyError("album not found")
    if len(sets) > 1:
        raise SetError("two of these are sets already: ungroup one of them first")
    units, _ = _found()
    open_clusters = _open_clusters()
    key = sets[0] if sets else keys[0]
    others = [units[k] for k in keys if k != key and k in units]
    if sid := set_id_of(key):
        with database.lock():
            s = next((s for s in load(database.conn()) if s["id"] == sid), None)
        if not s:
            raise KeyError("set not found")
        discs = []
        for d in s["discs"]:
            u = units.get(d["disc_key"])
            if u:
                discs.append({**_unit_json(u, d["name"]), "missing": False})
            else:
                discs.append({"id": None, "ref": _ref(d["disc_key"]), "name": d["name"], "title": d["title"], "artist": "", "year": 0,
                              "track_count": 0, "duration": 0, "art_hash": "", "disc_count": 1, "missing": True})  # fmt: skip
        discs += [{**_unit_json(u, propose_name(u["title"], s["title"])), "missing": False} for u in others]
        more = [_unit_json(u, propose_name(u["title"], s["title"])) for _, left, k in open_clusters if k == key for _, u in left if u not in others]
        return {"set": sid, "title": s["title"], "artist": s["artist"], "year": s["year"], "genre": _shown_genre(key),
                "cover": _ref(s["cover"]) if s["cover"] else "",
                "discs": discs, "more": more}  # fmt: skip
    album = units.get(key)
    if not album:
        raise KeyError("album not found")
    for place, discs, k in open_clusters:
        if not k and (any(u["key"] == key for _, u in discs) if not others else {u["key"] for _, u in discs} == set(keys)):
            return {"set": "", "cover": "", **_proposal(place, [u for _, u in discs]), "more": []}
    if others:
        return {"set": "", "cover": "", **_proposal("", [album, *others]), "more": []}
    more = _series(units, album)
    title = propose_title([u["title"] for u in [album, *more]], "", album["artist"]) if more else album["title"]
    return {"set": "", "cover": "", **_proposal("", [album]), "title": title,
            "discs": [_unit_json(album, propose_name(album["title"], title))],
            "more": [_unit_json(u, propose_name(u["title"], title)) for u in more]}  # fmt: skip


def refuse(place: str, undo: bool = False) -> None:
    """The owner said this folder is not a set: not suggested again (its albums can still be grouped by hand)."""
    with database.lock():
        c = database.conn()
        if undo:
            c.execute("DELETE FROM u.set_refusals WHERE place = ?", (place,))
        else:
            c.execute("INSERT OR REPLACE INTO u.set_refusals (place, created) VALUES (?, ?)", (place, time.time()))
        c.commit()


# ── grouping and ungrouping ───────────────────────────────


def _tags(c, key: str) -> list[tuple[str, str]]:
    """The album's tags, each with who added it."""
    return c.execute("SELECT tag, added_by FROM u.album_tags WHERE album_key = ? ORDER BY created, tag", (key,)).fetchall()


def _likers(c, key: str) -> set[str]:
    """The profiles that like this album."""
    return {r[0] for r in c.execute("SELECT profile FROM u.likes WHERE kind = 'album' AND key = ?", (key,))}


def _liked_by(inherited: dict) -> set[str]:
    """Who the set's like came from. Before profiles it was true or false: true was the first profile's."""
    liked = inherited.get("liked")
    if liked is True:
        return {profiles.MAIN}
    return {p for p in liked if isinstance(p, str)} if isinstance(liked, list) else set()


def _take_in(c, sid: str, disc_keys: list[str], inherited: dict) -> dict:
    """Discs joining a set: their tags and likes show on it, remembered as theirs. The set is liked by each person who
    liked one of its discs."""
    key, now = set_key(sid), time.time()
    tags = {t.casefold(): t for t in inherited.get("tags", [])}
    have = {t.casefold() for t, _ in _tags(c, key)}
    for d in disc_keys:
        for t, by in _tags(c, d):
            tags.setdefault(t.casefold(), t)
            if t.casefold() not in have:
                have.add(t.casefold())
                c.execute("INSERT OR IGNORE INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", (key, t, now, by))
    likers = set().union(*(_likers(c, d) for d in disc_keys)) if disc_keys else set()
    c.executemany("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", [(p, key, now) for p in sorted(likers)])
    return {"tags": list(tags.values()), "liked": sorted(_liked_by(inherited) | likers)}


def set_of_disc(c, disc_key: str):
    """The set this album is a disc of: its id, when it was made and what it took over from its discs; None without one."""
    return c.execute(
        "SELECT s.id, s.created, s.inherited FROM u.album_set_discs d JOIN u.album_sets s ON s.id = d.set_id WHERE d.disc_key = ? AND s.ungrouped = 0",
        (disc_key,),
    ).fetchone()


def set_apart(c, key: str):
    """The set of this key, if it was taken apart since: its id, when, and what it took over from its discs; None otherwise."""
    return c.execute("SELECT id, ungrouped, inherited FROM u.album_sets WHERE id = ? AND ungrouped > 0", (set_id_of(key),)).fetchone()


def discs_of(c, s) -> list[str]:
    return [r[0] for r in c.execute("SELECT disc_key FROM u.album_set_discs WHERE set_id = ? ORDER BY position", (s["id"],))]


def discs_in(key: str) -> set[str]:
    """The discs of the set with this album key."""
    with database.lock():
        return set(discs_of(database.conn(), {"id": set_id_of(key)}))


def apart_changed(c, s, who: str, on: bool, tag: str = "") -> list[str]:
    """A like or a tag of the set `s` from before it was taken apart, told only now and written on the set: its discs become what
    they would be, had it been known then (`_give_back`). What a disc had of its own stays, and what was done to a disc since.
    The discs that changed. With the database's lock held."""
    from server import userdata

    inherited, what, when = json.loads(s["inherited"]), tag.casefold(), s["ungrouped"] + 0.001
    if what in {t.casefold() for t in inherited.get("tags", [])} if tag else who in _liked_by(inherited):
        return []  # it came from a disc, and stayed there
    out = []
    for d in discs_of(c, s):
        if not on:  # only what it was given then
            sql = (
                "SELECT tag AS t, created FROM u.album_tags WHERE album_key = ?"
                if tag
                else "SELECT profile AS t, created FROM u.likes WHERE kind = 'album' AND key = ?"
            )
            given = [r for r in c.execute(sql, (d,)) if (r["t"].casefold() == what if tag else r["t"] == who) and abs(r["created"] - s["ungrouped"]) < 1]
            if not given:
                continue
        # the set itself refused what is older, so this line is the newest: just after the one written here before it
        last = userdata._last_change(c, "tag" if tag else "album", "" if tag else who, d, tag)
        at = last + 0.0001 if when <= last < s["ungrouped"] + 1 else when
        if userdata.tag_at(c, who, d, tag, on, at) if tag else userdata.like_at(c, who, "album", d, on, at):
            out.append(d)
    return out


def disc_changed(c, s, who: str, on: bool, tag: str = "") -> bool:
    """A disc's like or tag from before the set `s` was made, told only now (server/outbox.py) and written on the disc: the set
    becomes what it would be, had it been known when the set was made (`_take_in`). What was done to the set itself since stays.
    True when the set changed. With the database's lock held."""
    key, inherited, what = set_key(s["id"]), json.loads(s["inherited"]), tag.casefold()
    discs = discs_of(c, s)
    tags, liked = {t.casefold(): t for t in inherited.get("tags", [])}, _liked_by(inherited)
    if tag:
        still, theirs = any(what == t.casefold() for d in discs for t, _ in _tags(c, d)), what in tags
        shown = [t for t, _ in _tags(c, key) if t.casefold() == what]
    else:
        still, theirs, shown = any(who in _likers(c, d) for d in discs), who in liked, who in _likers(c, key)
    if on:
        tags.update({what: tags.get(what, tag)} if tag else {})
        liked |= set() if tag else {who}
    elif not still:
        tags.pop(what, None)
        liked -= set() if tag else {who}
    c.execute(
        "UPDATE u.album_sets SET inherited = ? WHERE id = ?",
        (json.dumps({"tags": list(tags.values()), "liked": sorted(liked)}, ensure_ascii=False), s["id"]),
    )
    since = c.execute(
        "SELECT 1 FROM u.last_changes WHERE what = ? AND profile = ? AND key = ? AND tag = ?", ("tag" if tag else "album", "" if tag else who, key, what)
    ).fetchone()
    if since or bool(shown) == on or (not on and (still or not theirs)):
        return False
    if tag and on:
        c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", (key, tag, s["created"], who))
    elif tag:
        c.executemany("DELETE FROM u.album_tags WHERE album_key = ? AND tag = ?", [(key, t) for t in shown])
    elif on:
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", (who, key, s["created"]))
    else:
        c.execute("DELETE FROM u.likes WHERE profile = ? AND kind = 'album' AND key = ?", (who, key))
    return True


def _give_back(c, sid: str, disc_keys: list[str], inherited: dict) -> None:
    """Discs leaving a set: what the owner added to the set goes with them (their own data never left them). A person
    who liked the set without it coming from a disc gives that like to the discs."""
    key, now = set_key(sid), time.time()
    theirs = {t.casefold() for t in inherited.get("tags", [])}
    added = [(t, by) for t, by in _tags(c, key) if t.casefold() not in theirs]
    givers = sorted(_likers(c, key) - _liked_by(inherited))
    for d in disc_keys:
        have = {t.casefold() for t, _ in _tags(c, d)}
        c.executemany(
            "INSERT OR IGNORE INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)",
            [(d, t, now, by) for t, by in added if t.casefold() not in have],
        )
        c.executemany("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", [(p, d, now) for p in givers])


def _regroup(disc_keys: list[str]) -> None:
    """`disc_keys`: every disc that is in the set, or was until now."""
    from server import metadata, scanner

    forget()
    scanner.rebuild_albums(only=set(disc_keys))
    forget()
    scanner.set_covers()
    metadata.request_pass()  # the set's own info, and the info of discs that never had any


def _album_id(sid: str) -> int | None:
    rows = database.query("SELECT id FROM albums WHERE key = ?", (set_key(sid),))
    return rows[0]["id"] if rows else None


def _resolve(items, known: dict[str, dict]) -> list[dict]:
    """The discs as the page sent them ({"id"} for an album, {"ref"} for a disc already in the set, "name") -> their
    keys, names and titles. `known`: ref -> disc of the set being changed."""
    from server import scanner

    if not isinstance(items, list) or not all(isinstance(i, dict) for i in items):
        raise SetError("discs must be a list")
    arriving = scanner.arriving_album_ids()
    out, seen = [], set()
    for i in items:
        name = _clean(i.get("name"))
        ref = str(i.get("ref") or "")
        if ref in known:
            d = {"key": known[ref]["disc_key"], "title": known[ref]["title"], "name": name, "id": None}
        else:
            album_id = i.get("id")
            rows = database.query("SELECT id, key, title FROM albums WHERE id = ?", (album_id,)) if isinstance(album_id, int) else []
            if not rows:
                raise SetError("an album of this set is no longer in the library: open the page again", 409)
            if set_id_of(rows[0]["key"]):
                raise SetError(f"“{rows[0]['title']}” is a set itself: ungroup it first")
            if album_id in arriving:
                raise SetError(f"“{rows[0]['title']}” is still being copied: wait until it is complete", 409)
            d = {"key": rows[0]["key"], "title": rows[0]["title"], "name": name, "id": album_id}
        if d["key"] in seen:
            raise SetError("the same album is in the set twice")
        seen.add(d["key"])
        out.append(d)
    if not MIN_DISCS <= len(out) <= MAX_DISCS:
        raise SetError(f"a set has {MIN_DISCS} to {MAX_DISCS} discs")
    return out


def _fields(body: dict) -> tuple[str, str, int]:
    title, artist = _clean(body.get("title")), _clean(body.get("artist"))
    if not title:
        raise SetError("give the set a title")
    try:
        year = int(body.get("year") or 0)
    except (TypeError, ValueError) as e:
        raise SetError("the year must be a number") from e
    if year and not 1000 <= year <= 9999:
        raise SetError("the year must have four digits")
    return title, artist or "Various Artists", year


def _cover_key(body: dict, discs: list[dict]) -> str:
    """The disc whose cover the owner picked ("cover": its ref, or its album id), '' for the first one that has a cover."""
    picked = str(body.get("cover") or "")
    return next((d["key"] for d in discs if picked in (_ref(d["key"]), str(d["id"]))), "") if picked else ""


def _new_genre(body: dict, sid: str, keys: list[str]) -> str | None:
    """The genres the owner wrote for the set, None when they are the ones the form started with."""
    from server import albumedits

    if not isinstance(body.get("genre"), str):
        return None
    try:
        genre = albumedits.clean_genres(body["genre"])
    except albumedits.EditError as e:
        raise SetError(str(e)) from e
    units, _ = _found()
    was = _shown_genre(set_key(sid)) if sid else _genre_of([units[k] for k in keys if k in units])
    try:
        was = albumedits.clean_genres(was)  # the form's own words, written as we write them
    except albumedits.EditError:
        pass  # too long for a correction, so what was written is another one
    return genre if genre != was else None


def save(body: dict, sid: str = "") -> int | None:
    """Group albums into a new set, or change the set `sid`; returns its album id."""
    from server import albumedits

    with _edit_lock:
        title, artist, year = _fields(body)
        with database.lock():
            c = database.conn()
            known: dict[str, dict] = {}
            inherited: dict = {}
            if sid:
                s = next((s for s in load(c) if s["id"] == sid), None)
                if not s:
                    raise SetError("this set no longer exists: open the page again", 404)
                known = {_ref(d["disc_key"]): d for d in s["discs"]}
                inherited = json.loads(s["inherited"])
            discs = _resolve(body.get("discs"), known)
            cover = _cover_key(body, discs)
            before = [d["disc_key"] for d in known.values()]
            keys = [d["key"] for d in discs]
            genre = _new_genre(body, sid, keys)
            try:
                if sid:
                    _give_back(c, sid, [k for k in before if k not in keys], inherited)
                else:
                    sid = uuid.uuid4().hex
                inherited = _take_in(c, sid, [k for k in keys if k not in before], inherited)
                c.execute(
                    "INSERT INTO u.album_sets (id, title, artist, year, cover, inherited, created) VALUES (?, ?, ?, ?, ?, ?, ?)"
                    " ON CONFLICT(id) DO UPDATE SET title = excluded.title, artist = excluded.artist, year = excluded.year,"
                    " cover = excluded.cover, inherited = excluded.inherited",
                    (sid, title, artist, year, cover, json.dumps(inherited, ensure_ascii=False), time.time()),
                )
                c.execute("DELETE FROM u.album_set_discs WHERE set_id = ?", (sid,))
                c.executemany(
                    "INSERT INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES (?, ?, ?, ?, ?)",
                    [(sid, d["key"], n, d["name"], d["title"]) for n, d in enumerate(discs, 1)],
                )
                c.commit()
            except Exception:
                c.rollback()
                raise
        _regroup(before + keys)
        album_id = _album_id(sid)
        if genre is not None and album_id:
            albumedits.save(album_id, {"genre": genre})  # a set has no genres of its own: kept as a correction
        return album_id


def ungroup(sid: str) -> list[int]:
    """Take a set apart; returns the album ids of its discs, in order. The set is kept for restore()."""
    with _edit_lock:
        with database.lock():
            c = database.conn()
            s = next((s for s in load(c) if s["id"] == sid), None)
            if not s:
                raise SetError("this set no longer exists: open the page again", 404)
            keys = [d["disc_key"] for d in s["discs"]]
            _give_back(c, sid, keys, json.loads(s["inherited"]))
            c.execute("UPDATE u.album_sets SET ungrouped = ? WHERE id = ?", (time.time(), sid))
            c.commit()
        _regroup(keys)
        ids = {r["key"]: r["id"] for r in database.query("SELECT id, key FROM albums")}
        return [ids[k] for k in keys if k in ids]


def restore(sid: str) -> int | None:
    """Undo an ungrouping: the set as it was, with its title, order, names, tags and cover."""
    with _edit_lock:
        with database.lock():
            c = database.conn()
            if not c.execute("SELECT 1 FROM u.album_sets WHERE id = ? AND ungrouped > 0", (sid,)).fetchone():
                raise SetError("this set cannot be brought back", 404)
            taken = c.execute(
                "SELECT 1 FROM u.album_set_discs d JOIN u.album_set_discs o ON o.disc_key = d.disc_key AND o.set_id != d.set_id"
                " JOIN u.album_sets s ON s.id = o.set_id AND s.ungrouped = 0 WHERE d.set_id = ?",
                (sid,),
            ).fetchone()
            if taken:
                raise SetError("one of its discs is in another set now", 409)
            c.execute("UPDATE u.album_sets SET ungrouped = 0 WHERE id = ?", (sid,))
            keys = discs_of(c, {"id": sid})
            c.commit()
        _regroup(keys)
        return _album_id(sid)
