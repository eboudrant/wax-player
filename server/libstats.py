"""
wax-player: library statistics for the Stats page (what the collection holds, as listening stats say what is played)
Everything comes from library.db and user.db; nothing touches the music files.
"""

from __future__ import annotations

import re
import time
from collections import Counter, defaultdict

from server import database, libraries

TOP = 12
LOSSY = ("MP3", "AAC")


def _format_of(path: str, codec: str) -> str:
    ext = path.rsplit(".", 1)[-1].lower() if "." in path else ""
    return {"flac": "FLAC", "mp3": "MP3", "wav": "WAV", "aif": "AIFF", "aiff": "AIFF", "aac": "AAC"}.get(codec if ext == "m4a" else ext) or (
        codec or "?"
    ).upper()


def quality_of(fmt: str, sample_rate: int, bits: int) -> str:
    """Lossy, CD quality (16 bit, 44.1/48 kHz) or hi-res (more bits or a higher rate)."""
    if fmt in LOSSY:
        return "Lossy"
    if not sample_rate:
        return "Unknown"
    if (bits and bits > 16) or sample_rate > 48000:
        return "Hi-res"
    return "CD quality"


def _resolution(sample_rate: int, bits: int) -> str:
    khz = f"{sample_rate / 1000:g} kHz" if sample_rate else "? kHz"
    return f"{bits} bit / {khz}" if bits else khz


def _pairs(counter: Counter, n: int | None = None) -> list[dict]:
    return [{"label": k, "count": v} for k, v in counter.most_common(n)]


def library_stats() -> dict:
    tracks = database.query(
        f"SELECT t.path, {database.TITLE} AS title, t.codec, t.sample_rate, t.bits, t.duration, t.size, {database.ARTIST} AS artist, t.album_id"  # nosec B608 - a constant
        " FROM tracks t WHERE t.album_id IS NOT NULL"
    )
    albums = database.query(
        "SELECT a.id, a.title, a.artist, a.year, a.genre, a.added_at, a.art_hash, a.track_count, a.duration,"
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'album' AND l.key = a.key) AS liked,"
        " EXISTS(SELECT 1 FROM u.album_tags g WHERE g.album_key = a.key) AS tagged,"
        " EXISTS(SELECT 1 FROM u.plays p WHERE p.profile = wax_profile() AND p.album_key = a.key)"
        " OR EXISTS(SELECT 1 FROM set_discs d CROSS JOIN u.plays p ON p.album_key = d.disc_key"
        " WHERE p.profile = wax_profile() AND d.album_key = a.key) AS played,"
        " (SELECT status FROM u.album_info i WHERE i.album_key = a.key) AS info"
        " FROM albums a"
    )

    formats: dict[str, dict] = defaultdict(lambda: {"tracks": 0, "size": 0, "duration": 0.0})
    quality: Counter = Counter()
    resolutions: Counter = Counter()
    album_size: Counter = Counter()
    artists: set[str] = set()
    longest = None
    for t in tracks:
        fmt = _format_of(t["path"], t["codec"])
        f = formats[fmt]
        f["tracks"] += 1
        f["size"] += t["size"]
        f["duration"] += t["duration"]
        quality[quality_of(fmt, t["sample_rate"], t["bits"])] += 1
        if fmt not in LOSSY and t["sample_rate"]:
            resolutions[_resolution(t["sample_rate"], t["bits"])] += 1
        album_size[t["album_id"]] += t["size"]
        if t["artist"]:
            artists.add(t["artist"].casefold())
        if longest is None or t["duration"] > longest["duration"]:
            longest = t

    decades: Counter = Counter()
    added: Counter = Counter()
    genres: Counter = Counter()
    genre_names: dict[str, str] = {}
    album_artists: Counter = Counter()
    for a in albums:
        decades[f"{a['year'] // 10 * 10}s" if a["year"] else "Unknown"] += 1
        if a["added_at"]:
            added[str(_year_of(a["added_at"]))] += 1
        for g in {x.strip().casefold(): x.strip() for x in re.split(r"[,;/]", a["genre"] or "") if x.strip()}.items():
            genres[g[0]] += 1  # "Pop, Rock" counts for both; "electronic" and "Electronic" are one genre
            genre_names.setdefault(g[0], g[1][:1].upper() + g[1][1:])
        if a["artist"] and database.one_case(a["artist"]) != "various artists":
            album_artists[a["artist"]] += 1

    by_id = {a["id"]: a for a in albums}
    biggest = [
        {"id": aid, "title": by_id[aid]["title"], "artist": by_id[aid]["artist"], "art_hash": by_id[aid]["art_hash"], "size": size}
        for aid, size in album_size.most_common(5)
        if aid in by_id
    ]
    longest_album = max(albums, key=lambda a: a["duration"], default=None)
    folders = libraries.status()
    sizes = _folder_sizes(folders)

    return {
        "totals": {
            "albums": len(albums),
            "tracks": len(tracks),
            "artists": len(artists),
            "size": sum(f["size"] for f in formats.values()),
            "duration": sum(f["duration"] for f in formats.values()),
            "folders": len(folders),
        },
        "formats": sorted(({"label": k, **v} for k, v in formats.items()), key=lambda f: -f["tracks"]),
        "quality": [{"label": k, "count": quality[k]} for k in ("Hi-res", "CD quality", "Lossy", "Unknown") if quality[k]],
        "resolutions": _pairs(resolutions, 8),
        "decades": sorted(_pairs(decades), key=lambda d: (d["label"] == "Unknown", d["label"])),
        "added": sorted(_pairs(added), key=lambda d: d["label"]),
        "genres": [{"label": genre_names[k], "count": v} for k, v in genres.most_common(TOP)],
        "artists": _pairs(Counter(database.one_spelling(album_artists)), TOP),
        "folders": [{"display": f["display"], "tracks": f["tracks"], "size": sizes.get(f["name"], 0), "available": f["available"]} for f in folders],
        "yours": {
            "liked_albums": sum(a["liked"] for a in albums),
            "liked_tracks": database.query(
                "SELECT COUNT(*) AS n FROM u.likes l JOIN tracks t ON t.path = l.key WHERE l.profile = wax_profile() AND l.kind = 'track'"
            )[0]["n"],
            "tagged_albums": sum(a["tagged"] for a in albums),
            "never_played": sum(not a["played"] for a in albums),
            "no_cover": sum(not a["art_hash"] for a in albums),
            "info_found": sum(a["info"] == "found" for a in albums),
            "info_pending": sum(a["info"] is None for a in albums),
        },
        "biggest_albums": biggest,
        "longest_album": _album_ref(longest_album),
        "longest_track": {"title": longest["title"], "duration": longest["duration"], "album": _album_ref(by_id.get(longest["album_id"]))} if longest else None,
    }


def _year_of(ts: float) -> int:
    return time.localtime(ts).tm_year


def _album_ref(a: dict | None) -> dict | None:
    if not a:
        return None
    return {"id": a["id"], "title": a["title"], "artist": a["artist"], "art_hash": a["art_hash"], "duration": a["duration"]}


def _folder_sizes(folders: list[dict]) -> dict[str, int]:
    out = {}
    for f in folders:
        if f["name"]:
            prefix = "@" + f["name"].replace("_", "\\_").replace("%", "\\%") + "/%"
            row = database.query("SELECT COALESCE(SUM(size), 0) AS s FROM tracks WHERE path LIKE ? ESCAPE '\\'", (prefix,))
        else:
            row = database.query(f"SELECT COALESCE(SUM(size), 0) AS s FROM tracks WHERE {libraries.IN_PRIMARY}")  # nosec B608 - a constant
        out[f["name"]] = row[0]["s"]
    return out
