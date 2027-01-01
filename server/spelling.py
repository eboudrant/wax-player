"""
wax-player: accented names, spelled two ways
Unicode can spell "é" as one character (NFC) or as "e" and an accent (NFD). macOS gives file names in the second form,
a NAS usually stores the first: the same music folder has other paths when wax-player moves from one to the other, and
the owner's data (likes, tags, plays, covers, sets: keyed by path and album key) would not be found again.
A name with a character that Windows does not allow (a "?", a space at the end) differs too: macOS stores it on a share as a
private character, U+F020 to U+F029, and shows it as it was; the NAS itself sees the private one.
After a scan, a key that is not in the library while the same name spelled the other way is, takes the library's
spelling. Files are never touched, a key that is in the library is never changed, and it works in both directions.
"""

from __future__ import annotations

import json
import unicodedata
from collections.abc import Callable

from server import database, tags, tracktitles, userdata

# (table, column, extra condition): constants, never input
TRACK_COLUMNS = (
    ("plays", "track_path", ""),
    ("listens", "track_path", ""),
    ("likes", "key", " AND kind = 'track'"),
    ("playlist_tracks", "track_path", ""),
    ("album_set_tracks", "track_path", ""),
    ("track_edits", "track_path", ""),
    ("last_changes", "key", " AND what = 'track'"),
)
ALBUM_COLUMNS = (
    ("plays", "album_key", ""),
    ("listens", "album_key", ""),
    ("likes", "key", " AND kind = 'album'"),
    ("album_tags", "album_key", ""),
    ("album_covers", "album_key", ""),
    ("album_info", "album_key", ""),
    ("album_loudness", "album_key", ""),
    ("album_discogs", "album_key", ""),
    ("album_labels", "album_key", ""),
    ("album_edits", "album_key", ""),
    ("last_changes", "key", " AND what != 'track'"),
)
SET_COLUMNS = (("album_set_discs", "disc_key", ""), ("album_sets", "cover", ""))


# what macOS writes on an SMB share for the characters Windows does not allow (the "Services for Macintosh" mapping)
_PRIVATE = {0xF020 + i: c for i, c in enumerate('"*:<>?\\| .')}


def same(name: str) -> str:
    """One form for both spellings, to compare names."""
    name = name.translate(_PRIVATE)
    return unicodedata.normalize("NFC", name) if len(name) <= tags.LONGEST else name


def respelled(wanted: set[str], have: set[str]) -> dict[str, str]:
    """Names not in `have` -> the same name as `have` spells it. Two files that differ only by their spelling (Linux
    allows it) are ambiguous: left alone."""
    lost = {n for n in wanted if n not in have}
    if not lost:
        return {}
    by_form: dict[str, list[str]] = {}
    for n in have:
        by_form.setdefault(same(n), []).append(n)
    return {n: found[0] for n in lost if len(found := by_form.get(same(n), [])) == 1}


def _follow(c, columns: tuple, have: set[str]) -> int:
    n = 0
    for table, column, also in columns:
        # SQL is safe here: the names come from the constants above, values are bound parameters
        wanted = {r[0] for r in c.execute(f"SELECT DISTINCT {column} FROM u.{table} WHERE 1{also}")}  # nosec B608
        for old, new in respelled(wanted, have).items():
            if table == "last_changes":  # the later of the two stays
                userdata.move_changes(c, "track" if columns is TRACK_COLUMNS else "album", old, [new])
                n += 1
                continue
            # OR IGNORE: what the library's spelling already has wins; the other row stays, nothing is deleted
            n += c.execute(f"UPDATE OR IGNORE u.{table} SET {column} = ? WHERE {column} = ?{also}", (new, old)).rowcount  # nosec B608
    return n


def follow_boxes(c, now_called: Callable[[set[str]], dict[str, str]]) -> int:
    """Box sets found online, keyed by folder, with the folders of their discs inside. `now_called`: of these folders, those with another name now."""
    n = 0
    for parent, signature, discs in c.execute("SELECT parent, signature, discs FROM u.box_sets").fetchall():
        sig, positions = json.loads(signature), json.loads(discs)
        names = now_called({parent} | {s[0] for s in sig} | {k.rpartition("\x1f")[0] for k in positions})
        box = names.get(parent, parent)
        names = {old: new for old, new in names.items() if old == parent or new.startswith(f"{box}/")}  # a disc elsewhere: a copy, or taken out
        if not names:
            continue
        sig = sorted([names.get(s[0], s[0]), *s[1:]] for s in sig)  # in the order of boxsets.candidates
        positions = {"\x1f".join((names.get(k.rpartition("\x1f")[0], k.rpartition("\x1f")[0]), k.rpartition("\x1f")[2])): p for k, p in positions.items()}
        n += c.execute(
            "UPDATE OR IGNORE u.box_sets SET parent = ?, signature = ?, discs = ? WHERE parent = ?",
            (names.get(parent, parent), json.dumps(sig), json.dumps(positions, ensure_ascii=False), parent),
        ).rowcount
    return n


def follow_files() -> bool:
    """Data keyed by a track or a folder. Before the albums are grouped; True when they must be grouped again."""
    with database.lock():
        c = database.conn()
        rows = c.execute("SELECT path, folder FROM tracks").fetchall()
        folders = {r[1] for r in rows}
        for f in list(folders):
            while "/" in f:
                f = f.rpartition("/")[0]
                folders.add(f)
        tracks = _follow(c, TRACK_COLUMNS, {r[0] for r in rows})
        regroup = follow_boxes(c, lambda names: respelled(names, folders)) + _follow(c, (("set_refusals", "place", ""),), folders)
        c.commit()
    if tracks or regroup:
        print(f"  accented names: {tracks + regroup} entries follow the files' spelling")
    return bool(regroup) or tracktitles.behind()


def follow_albums() -> bool:
    """Data keyed by an album. Once the albums are grouped; True when a set the owner made has its discs again, and the
    albums must be grouped again."""
    with database.lock():
        c = database.conn()
        have = {r[0] for r in c.execute("SELECT key FROM albums UNION SELECT home_key FROM tracks")}
        n, sets = _follow(c, ALBUM_COLUMNS, have), _follow(c, SET_COLUMNS, have)
        c.commit()
    if n or sets:
        print(f"  accented names: {n + sets} album entries follow the files' spelling")
    return bool(sets)
