"""
wax-player: box sets, several albums sold as one release (Massive Attack "Singles 90/98", The Clash "The Singles")

Nothing in the files says that albums form a box, and a folder of singles looks like a folder of studio albums.
So a folder holding several albums of one artist is looked up on MusicBrainz: a release with as many CDs, the same
track count on each, and the same track titles is that box. The folder's albums then become one album with
numbered discs (server/scanner.py rebuild_albums), each disc keeping its own title.

Results live in user.db (u.box_sets, keyed by folder), so they survive rescans; a folder whose albums change is
looked up again. Runs in the background after scans, before the album info pass (server/metadata.py).
"""

from __future__ import annotations

import json
import re
import threading
import time
import urllib.parse
from collections import Counter

from server import config, database, metadata

BOX_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.box_sets (
    parent     TEXT PRIMARY KEY,           -- virtual folder holding the box's albums
    signature  TEXT NOT NULL,              -- its albums and their track counts when looked up
    status     TEXT NOT NULL,              -- found / not_found / error
    mbid       TEXT NOT NULL DEFAULT '',   -- MusicBrainz release
    title      TEXT NOT NULL DEFAULT '',
    artist     TEXT NOT NULL DEFAULT '',
    discs      TEXT NOT NULL DEFAULT '{}', -- JSON: "album folder<US>disc" -> position of that disc in the box
    fetched_at REAL NOT NULL
);
"""

MIN_ALBUMS, MAX_ALBUMS = 2, 40
MIN_TITLE_MATCH = 0.6  # a disc matches a CD of the release when its track titles look alike on average
MIN_DISCS_MATCHED = 0.7  # share of the folder's discs that must match
RETRY_NOT_FOUND_DAYS = 30
RETRY_ERROR_DAYS = 1
VARIOUS = ("", "various artists", "various", "va")

_state = {"running": False, "done": 0, "total": 0, "found": 0}
_retry = threading.Event()


def state() -> dict:
    return dict(_state)


def request_retry() -> None:
    """The next pass also looks again at folders where nothing was found (a re-sync asked by the owner)."""
    _retry.set()


# ── the folder's albums ───────────────────────────────────


def candidates() -> dict[str, dict]:
    """Folders that may hold a box set: 2 to 40 albums of one artist.
    folder -> {"artist", "discs": [(album folder, disc, [track titles in order])], "signature", "merged"}
    "merged": its albums already make one album, by their tags or as a box found earlier.
    "grouped": the owner put some of them in a set (server/albumsets.py): not looked up, the owner's choice stands."""
    from server import scanner

    rows = database.query(
        "SELECT folder, album, album_artist, artist, disc_no, track_no, title, path, album_id,"
        " EXISTS(SELECT 1 FROM set_discs d WHERE d.disc_key = tracks.home_key) AS grouped FROM tracks ORDER BY path"
    )
    units: dict[str, dict] = {}
    for t in rows:
        unit, disc = scanner.track_disc(t)
        u = units.setdefault(unit, {"discs": {}, "artists": Counter(), "albums": set(), "tagged": 0, "grouped": False})
        u["discs"].setdefault(disc, []).append((t["track_no"], t["path"], t["title"]))
        u["artists"][(t["album_artist"] or t["artist"]).strip()] += 1
        u["tagged"] += bool(t["album_artist"].strip())
        u["albums"].add(t["album_id"])
        u["grouped"] = u["grouped"] or bool(t["grouped"])
    by_parent: dict[str, list[str]] = {}
    for unit in units:
        parent = unit.rpartition("/")[0]
        if parent:
            by_parent.setdefault(parent, []).append(unit)
    out = {}
    for parent, kids in by_parent.items():
        if not MIN_ALBUMS <= len(kids) <= MAX_ALBUMS:
            continue
        artists = {scanner._artist_key(_unit_artist(units[k])) for k in kids}
        if len(artists) != 1:
            continue
        artist = _unit_artist(units[kids[0]])
        discs = []
        for k in sorted(kids):
            for disc, tracks in sorted(units[k]["discs"].items()):
                discs.append((k, disc, [title for _, _, title in sorted(tracks)]))
        signature = json.dumps([(k, d, len(titles)) for k, d, titles in discs])
        merged = len(set().union(*(units[k]["albums"] for k in kids))) == 1
        out[parent] = {"artist": artist, "discs": discs, "signature": signature, "merged": merged, "grouped": any(units[k]["grouped"] for k in kids)}
    return out


def _unit_artist(u: dict) -> str:
    """The artist of one album of the folder, '' for a compilation: tagged "Various Artists" (or "VA", "Various"), or
    without an album artist tag and no artist on most of its tracks."""
    name, n = u["artists"].most_common(1)[0]
    total = sum(u["artists"].values())
    if name.casefold() in VARIOUS or (not u["tagged"] and n * 2 < total):
        return ""
    return name


# ── MusicBrainz ───────────────────────────────────────────


def _box_name(parent: str, artist: str) -> str:
    """'Cd collection/Massive Attack – Singles 90-98' -> 'Singles 90-98'."""
    name = parent.rpartition("/")[2]
    if artist:
        name = re.sub(rf"^\s*{re.escape(artist)}\s*[-–—_:]\s*", "", name, flags=re.IGNORECASE)
    name = re.sub(r"^\s*[\(\[]?\d{4}[\)\]]?\s*[-–—.]?\s*", "", name)  # a leading year
    return metadata.clean_title(name)


def _search(query: str) -> list[dict]:
    url = f"{metadata.MB}/release/?{urllib.parse.urlencode({'query': query, 'fmt': 'json', 'limit': 25})}"
    return metadata.http_json(url).get("releases", [])


def _titles_alike(ours: list[str], theirs: list[str]) -> float:
    if not ours or not theirs:
        return 0.0
    return sum(max(metadata._similar(a, b) for b in theirs) for a in ours) / len(ours)


def match(discs: list[tuple], release: dict) -> dict[str, int] | None:
    """Our discs -> positions on the release's CDs, or None when they are not that release.
    Each disc goes to a CD with the same number of tracks and alike titles."""
    media = [m for m in release.get("media", []) if m.get("tracks")]
    if len(media) != len(discs):
        return None
    pairs = []
    for i, (_, _, titles) in enumerate(discs):
        for m in media:
            if len(m["tracks"]) == len(titles):
                pairs.append((_titles_alike(titles, [t.get("title", "") for t in m["tracks"]]), i, int(m.get("position", 0))))
    used_discs, used_media, out, matched = set(), set(), {}, 0
    for score, i, pos in sorted(pairs, reverse=True):
        if i in used_discs or pos in used_media:
            continue
        used_discs.add(i)
        used_media.add(pos)
        unit, disc, _ = discs[i]
        out[f"{unit}\x1f{disc}"] = pos
        matched += score >= MIN_TITLE_MATCH
    if len(out) != len(discs) or matched < MIN_DISCS_MATCHED * len(discs):
        return None
    return out


def lookup(parent: str, cand: dict) -> dict | None:
    """The MusicBrainz release this folder is, or None."""
    discs, artist = cand["discs"], cand["artist"]
    counts = sorted(len(titles) for _, _, titles in discs)
    name = _box_name(parent, artist)
    queries = []
    if artist:
        queries.append(f'artist:"{metadata._lucene(artist)}" AND mediums:{len(discs)}')
    if name:
        queries.append(f"release:({metadata._lucene(name)}) AND mediums:{len(discs)}" + (f' AND artist:"{metadata._lucene(artist)}"' if artist else ""))
    seen, shortlist = set(), []
    for q in queries:
        for r in _search(q):
            if r["id"] in seen or sorted(int(m.get("track-count", 0)) for m in r.get("media", [])) != counts:
                continue
            seen.add(r["id"])
            shortlist.append(r)
    # the closest title first: several pressings of a box often share the track counts
    shortlist.sort(key=lambda r: metadata._similar(r.get("title", ""), name), reverse=True)
    for r in shortlist[:3]:
        full = metadata.http_json(f"{metadata.MB}/release/{r['id']}?{urllib.parse.urlencode({'inc': 'recordings artist-credits', 'fmt': 'json'})}")
        positions = match(discs, full)
        if positions:
            credit = "".join(a.get("name", "") + a.get("joinphrase", "") for a in full.get("artist-credit", [])) or artist
            return {"mbid": r["id"], "title": full.get("title") or r.get("title", ""), "artist": credit, "discs": positions}
    return None


# ── stored results ────────────────────────────────────────


def _store(parent: str, signature: str, status: str, found: dict | None = None) -> None:
    found = found or {}
    with database.lock():
        c = database.conn()
        c.execute(
            "INSERT OR REPLACE INTO u.box_sets (parent, signature, status, mbid, title, artist, discs, fetched_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            (
                parent,
                signature,
                status,
                found.get("mbid", ""),
                found.get("title", ""),
                found.get("artist", ""),
                json.dumps(found.get("discs", {})),
                time.time(),
            ),
        )
        c.commit()


def mapping(c) -> dict[str, dict]:
    """'album folder<US>disc' -> {"parent", "title", "artist", "position"} for every box found. `c`: the library
    connection, inside the caller's lock."""
    out = {}
    for parent, title, artist, discs in c.execute("SELECT parent, title, artist, discs FROM u.box_sets WHERE status = 'found'"):
        for key, pos in json.loads(discs).items():
            out[key] = {"parent": parent, "title": title, "artist": artist, "position": int(pos)}
    return out


def to_look_up(cands: dict[str, dict], retry: bool = False) -> list[str]:
    known = {r["parent"]: r for r in database.query("SELECT parent, signature, status, fetched_at FROM u.box_sets")}
    now = time.time()
    out = []
    for parent, cand in cands.items():
        r = known.get(parent)
        if cand.get("grouped"):
            continue
        if cand["merged"] and (r is None or r["status"] != "found"):
            continue  # one album already (discs by their tags): nothing to look up
        if r is None or r["signature"] != cand["signature"]:
            out.append(parent)
        elif r["status"] == "not_found" and (retry or r["fetched_at"] < now - RETRY_NOT_FOUND_DAYS * 86400):
            out.append(parent)
        elif r["status"] == "error" and r["fetched_at"] < now - RETRY_ERROR_DAYS * 86400:
            out.append(parent)
    return out


def run_pass() -> bool:
    """Look up the folders that may be box sets; True when the albums must be regrouped."""
    if not config.METADATA_ONLINE:
        return False
    retry = _retry.is_set()
    _retry.clear()
    cands = candidates()
    todo = to_look_up(cands, retry)
    # a box whose folder no longer qualifies (another artist's album added, all but one album removed): forget it
    found_before = {r["parent"] for r in database.query("SELECT parent FROM u.box_sets WHERE status = 'found'")}
    stale = [p for p in found_before if p not in cands]
    _state.update(running=True, done=0, total=len(todo), found=0)
    changed = bool(stale)
    try:
        if stale:
            with database.lock():
                database.conn().executemany("DELETE FROM u.box_sets WHERE parent = ?", [(p,) for p in stale])
                database.conn().commit()
        for i, parent in enumerate(todo, 1):
            cand = cands[parent]
            try:
                found = lookup(parent, cand)
            except Exception as e:  # noqa: BLE001 - MusicBrainz down: try again later
                print(f"  box set {parent!r}: {e}")
                if parent not in found_before:  # a box found earlier stays a box until MusicBrainz answers again
                    _store(parent, cand["signature"], "error")
            else:
                _store(parent, cand["signature"], "found" if found else "not_found", found)
                if found:
                    _state["found"] += 1
                changed = changed or bool(found) or parent in found_before  # a box that is none any more: its albums apart again
            _state["done"] = i
    finally:
        _state["running"] = False
    return changed
