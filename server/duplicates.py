"""
wax-player: duplicate albums, for the owner to clean up by hand.

Two levels:
- error: two albums in the same folder with the same title (whatever the artist): the folder's tags disagree, or it holds
  two copies of the album;
- warning: the same album (title and main artist) in different folders: a second copy, another edition, MP3 next to FLAC.

Each group suggests the copy to keep (lossless, then bit depth, then sample rate, then the most tracks, then cover art,
then the shortest folder path). wax-player never deletes, moves or retags a file: the cleanup is always manual, on disk,
and the next scan clears the warning. Albums only, not single tracks.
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
        " (SELECT MAX(codec IN ('mp3')) FROM tracks t WHERE t.album_id = a.id) AS lossy,"
        " (SELECT MIN(bits) FROM tracks t WHERE t.album_id = a.id) AS bits,"
        " (SELECT MIN(sample_rate) FROM tracks t WHERE t.album_id = a.id) AS sample_rate"
        " FROM albums a WHERE a.track_count > 0"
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


def find() -> dict:
    """Errors first, then warnings, each sorted by artist and title."""
    albums = [a for a in _albums() if title_key(a["title"]) not in _PLACEHOLDER_TITLES]
    by_folder: dict[tuple[str, str], list[dict]] = defaultdict(list)
    by_album: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for a in albums:
        by_folder[(a["folder"], title_key(a["title"]))].append(a)
        by_album[(artist_key(a["artist"]), title_key(a["title"]))].append(a)
    errors = [_group("error", g) for g in by_folder.values() if len(g) > 1]
    warnings = [_group("warning", g) for g in by_album.values() if len({a["folder"] for a in g}) > 1]
    order = lambda g: (g["artist"].casefold(), g["title"].casefold())  # noqa: E731
    errors.sort(key=order)
    warnings.sort(key=order)
    return {"errors": len(errors), "warnings": len(warnings), "groups": errors + warnings}
