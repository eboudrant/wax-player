"""
wax-player: duplicate albums, for the owner to clean up by hand.

Two levels:
- error: two albums in the same folder with the same title (whatever the artist): the folder's tags disagree, or it holds
  two copies of the album;
- warning: the same album (title and main artist) in different folders: a second copy, another edition, MP3 next to FLAC.

Each group suggests the copy to keep (lossless, then bit depth, then sample rate, then the most tracks, then cover art,
then the shortest folder path). Nothing here touches a file: the owner cleans up on disk, or asks server/trash.py to move a
copy to the trash. The next scan clears the warning. Albums only, not single tracks.
"""

from __future__ import annotations

import re
from collections import defaultdict

from server import database

_YEAR_SUFFIX = re.compile(r"\s*[(\[]\s*(?:19|20)\d\d\s*[)\]]\s*$")
_NOT_WORD = re.compile(r"[\W_]+")
_ARTIST_SPLIT = re.compile(r"\s*(?:;|/|\bfeat\b\.?|\bft\.|\bfeaturing\b)\s*")
_PLACEHOLDER_TITLES = {"", "unknowntitle", "unknownalbum", "untitled"}


def title_key(title: str) -> str:
    """'Viva Tu (2024)' and 'viva tu', 'Compilation: Royalties' and 'Compilation- Royalties': the same title."""
    s = _YEAR_SUFFIX.sub("", title.casefold().replace("&", " and "))
    return _NOT_WORD.sub("", s)


def artist_key(artist: str) -> str:
    """The main artist: the first name of a multi-value tag, without 'The' ('Anouar Brahem;Dave Holland' -> 'anouarbrahem')."""
    first = _ARTIST_SPLIT.split(artist.casefold().strip())[0].strip()
    first = re.sub(r"^the\s+", "", first)
    return _NOT_WORD.sub("", first.replace("&", " and "))


def _albums() -> list[dict]:
    return database.query(
        "SELECT a.id, a.title, a.artist, a.year, a.folder, a.format, a.track_count, a.duration, a.art_hash,"
        " (SELECT group_concat(size) FROM (SELECT size FROM tracks t WHERE t.album_id = a.id ORDER BY size)) AS sizes,"
        " (SELECT MAX(codec IN ('mp3', 'aac')) FROM tracks t WHERE t.album_id = a.id) AS lossy,"
        " (SELECT MIN(bits) FROM tracks t WHERE t.album_id = a.id) AS bits,"
        " (SELECT MIN(sample_rate) FROM tracks t WHERE t.album_id = a.id) AS sample_rate"
        " FROM albums a WHERE a.track_count > 0 AND substr(a.key, 1, 4) != 'set' || char(31)"  # a set the owner made is not a copy
    )


def _rank(a: dict) -> tuple:
    """Smaller is better: the copy to keep comes first."""
    return (
        1 if a["lossy"] else 0,
        -(a["bits"] or 0),
        -(a["sample_rate"] or 0),
        -a["track_count"],
        0 if a["art_hash"] else 1,
        len(a["folder"]),
        a["folder"],
    )


def _group(level: str, albums: list[dict]) -> dict:
    albums = sorted(albums, key=_rank)
    same_files = len({a["sizes"] for a in albums}) == 1
    keep = albums[0]
    return {
        "level": level,
        "title": keep["title"],
        "artist": keep["artist"],
        "same_files": same_files,
        "albums": [
            {
                "id": a["id"],
                "title": a["title"],
                "artist": a["artist"],
                "year": a["year"],
                "format": a["format"],
                "track_count": a["track_count"],
                "duration": a["duration"],
                "art_hash": a["art_hash"],
                "folder": database.display_path(a["folder"]),
                "keep": a is keep,
            }
            for a in albums
        ],
    }


# ── what an error is: two copies, the discs of one set, or one album whose tags disagree ──

_FIELDS = (("album", "Album"), ("album_artist", "Album artist"), ("artist", "Artist"), ("year", "Year"))


def _ranges(numbers: list[int]) -> str:
    """[1, 2, 3, 5, 7, 8] -> '1-3, 5, 7-8'."""
    out: list[str] = []
    for n in sorted(set(numbers)):
        if out and "-" not in out[-1].split(", ")[-1] and int(out[-1]) == n - 1:
            out[-1] = f"{out[-1]}-{n}"
        elif out and "-" in out[-1] and int(out[-1].rsplit("-", 1)[1]) == n - 1:
            out[-1] = f"{out[-1].rsplit('-', 1)[0]}-{n}"
        else:
            out.append(str(n))
    return ", ".join(out)


def _summary(values: list) -> str | None:
    """The value every track has ("" for a missing tag), or None when they differ."""
    distinct = {"" if v is None else str(v) for v in values}
    return distinct.pop() if len(distinct) == 1 else None


def explain(albums: list[dict]) -> dict:
    """Why albums of one folder share a title: kind (copies, discs, split) and the tags that differ between them.
    "discs" (the discs of one set in their own subfolders or with their own disc tags, other tracks) is not a duplicate:
    find() leaves it out."""
    from server import scanner

    ids = [a["id"] for a in albums]
    rows = database.query(
        f"SELECT album_id, path, folder, title, album, album_artist, artist, year, disc_no, track_no FROM tracks"
        f" WHERE album_id IN ({','.join('?' * len(ids))}) ORDER BY disc_no, track_no, path",  # nosec B608 - placeholders only
        tuple(ids),
    )
    per = {i: [r for r in rows if r["album_id"] == i] for i in ids}
    titles = {i: {title_key(r["title"]) for r in per[i] if title_key(r["title"])} for i in ids}
    smaller = min(ids, key=lambda i: len(per[i]))
    others = [i for i in ids if i != smaller]
    shared = sum(1 for t in titles[smaller] if any(t in titles[o] for o in others))  # the same songs (file sizes can match by chance)
    if per[smaller] and shared * 2 >= len(per[smaller]):
        kind = "copies"
    else:
        subfolders = {i: {r["folder"] for r in per[i]} for i in ids}
        tag_discs = {i: {scanner.strip_disc(r["album"])[1] for r in per[i]} for i in ids}
        disc_nos = {i: {r["disc_no"] for r in per[i]} for i in ids}
        apart = lambda d: all(not (d[a] & d[b]) for a in ids for b in ids if a < b)  # noqa: E731
        if apart(subfolders) or (all(0 not in tag_discs[i] for i in ids) and apart(tag_discs)) or (all(0 not in disc_nos[i] for i in ids) and apart(disc_nos)):
            kind = "discs"
        else:
            kind = "split"
    differences = []
    for field, label in _FIELDS:
        values = {i: _summary([r[field] for r in per[i]]) for i in ids}
        if None in values.values() or len(set(values.values())) < 2:
            continue  # the same everywhere, or varying inside an album (a compilation's artists): not the discrepancy
        differences.append({"field": field, "label": label, "values": [{"album_id": i, "value": values[i]} for i in ids]})
    return {
        "kind": kind,
        "differences": differences,
        "tracks": {
            str(i): {
                "count": len(per[i]),
                "numbers": _ranges([r["track_no"] for r in per[i] if r["track_no"]]),
                "files": [r["path"].rsplit("/", 1)[-1] for r in per[i]][:6],
                "subfolders": sorted({r["folder"].rsplit("/", 1)[-1] for r in per[i]} - {a["folder"].rsplit("/", 1)[-1] for a in albums}),
            }
            for i in ids
        },
    }


def _year_said(title: str) -> str:
    m = _YEAR_SUFFIX.search(title)
    return m[0].strip(" ()[]") if m else ""


def _same_songs(groups: list[list[dict]]) -> list[list[dict]]:
    """Each group, parted where the titles say different years, "Name (1994)" and "Name (2001)", and less than half of the smaller album's songs are
    the same: two albums, not two copies. Without two years nothing is told by the songs, whose titles differ between copies too (no tags, a remaster)."""
    ids = [a["id"] for g in groups if len({_year_said(a["title"]) for a in g} - {""}) > 1 for a in g]
    songs: dict[int, set[str]] = defaultdict(set)
    for n in range(0, len(ids), 500):
        some = ids[n : n + 500]
        for r in database.query(f"SELECT album_id, title FROM tracks WHERE album_id IN ({','.join('?' * len(some))})", tuple(some)):  # nosec B608 - placeholders only
            songs[r["album_id"]].add(title_key(r["title"]))

    def shared(a: dict, b: dict) -> float:
        x, y = songs[a["id"]], songs[b["id"]]
        return len(x & y) / max(1, min(len(x), len(y)))

    def apart(a: dict, b: dict) -> bool:
        x, y = _year_said(a["title"]), _year_said(b["title"])
        return bool(x and y and x != y) and shared(a, b) < 0.5

    out: list[list[dict]] = []
    for g in groups:
        parts: list[list[dict]] = []
        # those that say a year first: one without goes to the one it has the most songs in common with
        for a in sorted(g, key=lambda a: (not _year_said(a["title"]), _rank(a))):
            fits = [p for p in parts if not apart(p[0], a)]
            if fits:
                max(fits, key=lambda p: shared(p[0], a)).append(a)
            else:
                parts.append([a])
        out += parts
    return out


def find() -> dict:
    """Errors first, then warnings, each sorted by artist and title. An album still being copied is not looked at yet."""
    from server import scanner

    arriving = scanner.arriving_album_ids()
    albums = [a for a in _albums() if title_key(a["title"]) not in _PLACEHOLDER_TITLES and a["id"] not in arriving]
    by_folder: dict[tuple[str, str], list[dict]] = defaultdict(list)
    by_album: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for a in albums:
        by_folder[(a["folder"], title_key(a["title"]))].append(a)
        by_album[(artist_key(a["artist"]), title_key(a["title"]))].append(a)
    explained = [{**_group("error", g), **explain(g)} for g in by_folder.values() if len(g) > 1]
    errors = [g for g in explained if g["kind"] != "discs"]  # CD1/ and CD2/ with other tracks: one set, not a duplicate
    apart = lambda g: len({a["folder"] for a in g}) > 1  # noqa: E731
    warnings = [_group("warning", g) for g in _same_songs([g for g in by_album.values() if apart(g)]) if apart(g)]
    order = lambda g: (g["artist"].casefold(), g["title"].casefold())  # noqa: E731
    errors.sort(key=order)
    warnings.sort(key=order)
    return {"errors": len(errors), "warnings": len(warnings), "groups": errors + warnings}
