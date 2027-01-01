"""
wax-player: removing a duplicate album copy from the UI, through a trash folder.

The only place where wax-player changes the music folders: a duplicate copy the owner fixes from the Review list, one
by one or several selected at once. Every other part of wax-player only reads the music files. There is no switch to
allow it (the owner did not want one): the safeguards are the ones below, and a music folder mounted read-only.

- Only a copy listed by the duplicate check (server/duplicates.py), never the copy kept, never the last copy: the
  request names the copy kept, and both must be in the same duplicate group.
- The owner confirms twice in the page: the files first, then a typed word the server checks again (the album title for
  one copy, "REMOVE <count>" for several). Several copies are all checked before anything moves.
- Refused through a tunnel or a proxy from outside (server/access.py): only the LAN removes files.
- Files are moved, not deleted: into `.wax-trash/<time>/` at the top of their music folder (the same share: a rename,
  instant on the NAS; the scan skips dot folders). The album's folder goes as a whole when nothing else is in it but
  cover images and rip files (cue, log, m3u, nfo...); a folder that holds anything else keeps it, only the album's
  tracks move. Emptying the trash (deleting for good) is a separate action, confirmed twice too.
- The owner's data of the removed copy (likes, tags, plays, history, corrections) goes to the copy kept; then the library rescans.
"""

from __future__ import annotations

import os
import shutil
import threading
import time
from pathlib import Path

from server import access, albumedits, config, database, duplicates, libraries, scanner, userdata

TRASH_DIR = ".wax-trash"
# one removal or emptying at a time: two pages fixing one group both ways must not each see the other copy still there,
# and emptying the trash must not delete what is being moved into it
_lock = threading.Lock()
SIDECARS = {
    ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".tif", ".tiff",
    ".cue", ".log", ".m3u", ".m3u8", ".nfo", ".txt", ".sfv", ".md5", ".ffp", ".accurip", ".pdf", ".url",
}  # fmt: skip


class RemoveError(Exception):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


def through_tunnel(headers) -> bool:
    """A request from outside the home (server/access.py): never allowed to remove files."""
    return access.from_outside(headers)


def _writable(path: Path) -> bool:
    return path.is_dir() and os.access(path, os.W_OK)


def _trash_files(root: Path) -> tuple[int, int]:
    trash = root / TRASH_DIR
    files = size = 0
    if trash.is_dir():
        for dirpath, _, names in os.walk(trash):
            for n in names:
                try:
                    size += (Path(dirpath) / n).stat().st_size
                    files += 1
                except OSError:
                    pass
    return files, size


def status() -> dict:
    """For Settings and the Review list: whether the music folders can be written to, what is in the trash."""
    folders = []
    for r in libraries.roots():
        files, size = _trash_files(r.path)
        folders.append({"display": r.display, "writable": _writable(r.path), "trash_files": files, "trash_size": size})
    return {
        "writable": bool(folders) and all(f["writable"] for f in folders),
        "folders": folders,
        "trash_files": sum(f["trash_files"] for f in folders),
        "trash_size": sum(f["trash_size"] for f in folders),
    }


_QUOTES = str.maketrans("\u2018\u2019\u02bc\u201c\u201d", "'''" + '""')  # a phone types curly ones where a title has straight ones, or the other way round


def _plain(title: str) -> str:
    """A title as it is compared with what somebody typed. The page does the same: `_plainTitle` in settings.js."""
    return title.strip().translate(_QUOTES).casefold()


def _check(headers, typed: str, expected: str, exact: bool = False) -> None:
    """exact: the word typed as shown (DELETE, to delete for good); else the album title, in any case and with quotes of either kind."""
    if through_tunnel(headers):
        raise RemoveError("files can only be removed from the local network", 403)
    same = (typed or "").strip() == expected if exact else _plain(typed or "") == _plain(expected)
    if not same or not (typed or "").strip():  # an album without a title is no reason to go on with nothing typed
        raise RemoveError("the confirmation does not match", 400)


def _group_of(album_id: int, keep_id: int, groups: list[dict] | None = None) -> dict:
    for g in duplicates.find()["groups"] if groups is None else groups:
        ids = {a["id"] for a in g["albums"]}
        if album_id in ids and keep_id in ids:
            if g["level"] == "error" and g.get("kind") != "copies":
                raise RemoveError("these are not two copies but one album whose tags disagree: fix the tags, nothing is moved", 409)
            return g
    raise RemoveError("these two albums are not duplicates of each other", 409)


def _same_tracks(album_id: int, keep_id: int) -> dict[str, str]:
    """Track path of the copy removed -> the same track's in the copy kept: the same title, at the same place when the title
    is there more than once. A track the kept copy does not have is left out."""
    rows = database.query("SELECT album_id, path, title, album_disc, track_no FROM tracks WHERE album_id IN (?, ?) ORDER BY path", (album_id, keep_id))
    kept: dict[str, list[dict]] = {}
    for t in rows:
        if t["album_id"] == keep_id:
            kept.setdefault(duplicates.title_key(t["title"]), []).append(t)
    out = {}
    for t in rows:
        same = kept.get(duplicates.title_key(t["title"]), []) if t["album_id"] == album_id else []
        there = [k for k in same if (k["album_disc"], k["track_no"]) == (t["album_disc"], t["track_no"])]
        if there or len(same) == 1:
            out[t["path"]] = (there or same)[0]["path"]
    return out


def plan(album_id: int, keep_id: int, groups: list[dict] | None = None) -> dict:
    """What removing `album_id` (keeping `keep_id`) would move: the first confirmation shows it. Raises RemoveError.
    `groups`: the duplicate check already made (a batch makes it once)."""
    if album_id == keep_id:
        raise RemoveError("the copy kept cannot be removed", 400)
    if {album_id, keep_id} & scanner.arriving_album_ids():
        raise RemoveError("this album is still being copied: wait until it is complete", 409)
    _group_of(album_id, keep_id, groups)
    album = database.query("SELECT id, key, title, artist, folder FROM albums WHERE id = ?", (album_id,))
    keep = database.query("SELECT id, key, title, artist, folder FROM albums WHERE id = ?", (keep_id,))
    if not album or not keep:
        raise RemoveError("album not found", 404)
    album, keep = album[0], keep[0]
    keep_files = {t["path"]: libraries.resolve(t["path"]) for t in database.query("SELECT path FROM tracks WHERE album_id = ?", (keep_id,))}
    if not keep_files or not all(keep_files.values()):
        raise RemoveError("the copy kept is not available right now: its files must be there first", 409)
    tracks = database.query("SELECT path, size FROM tracks WHERE album_id = ? ORDER BY album_disc, track_no, path", (album_id,))
    files: list[Path] = []
    for t in tracks:
        f = libraries.resolve(t["path"])
        if f is None:
            raise RemoveError(f"a file of this copy is missing: {t['path']}", 409)
        if _is_link(t["path"], f):  # what it leads to is another one's, and that is what would be moved
            raise RemoveError(f"a file of this copy is a link to another file: {t['path']}", 409)
        files.append(f)
    if _leads_to(keep_files, files):
        raise RemoveError("the copy kept is made of links to these files: they are the only ones", 409)
    if not files:
        raise RemoveError("this copy has no files", 409)
    parts = libraries.split(album["folder"])
    if not parts:
        raise RemoveError("its music folder is not configured", 409)
    root, rel = parts
    base = root.path.resolve()
    folder = (base / rel).resolve() if rel and rel != "." else base
    if not folder.is_relative_to(base) or not _writable(folder):
        raise RemoveError("the music folder is read-only: mount it writable to remove files (see the install guide)", 409)
    # its folder is its first disc's: the others may be beside it
    whole = folder != base and all(f.is_relative_to(folder) for f in files) and _only_album_files(folder, set(files))
    extra = []
    if whole:
        extra = sorted(p for p in folder.rglob("*") if p.is_file() and p not in set(files))
    return {
        "album": {"id": album["id"], "title": album["title"], "artist": album["artist"], "folder": libraries.display(album["folder"])},
        "keep": {"id": keep["id"], "title": keep["title"], "artist": keep["artist"], "folder": libraries.display(keep["folder"])},
        "whole_folder": whole,
        "files": [p.relative_to(base).as_posix() for p in files],
        "extra_files": [p.relative_to(base).as_posix().encode(errors="replace").decode() for p in extra],  # shown only: libraries.readable
        "size": sum(t["size"] for t in tracks) + sum(_size(p) for p in extra),
        "_root": base,
        "_folder": folder,
        "_paths": files,
        "_tracks": [t["path"] for t in tracks],  # as _paths
        "_same": _same_tracks(album_id, keep_id),
        "_album_key": album["key"],
        "_keep_key": keep["key"],
    }


def _is_link(path: str, file: Path) -> bool:
    """`file`, where the track at `path` really is, is somewhere else than its path says."""
    root, rel = libraries.split(path)
    return file != root.path.resolve() / rel


def _leads_to(keep: dict[str, Path], files: list[Path]) -> bool:
    """A file of the copy kept is one of `files`, through a link or as its folder is there twice. Told by the file, as one place may be spelled in
    several ways. Hard links are files of their own: the other one stays when one goes, unless it has the same name in the same folder."""
    try:
        going = {_number(f) for f in files}
        places = {(_number(f.parent), f.name) for f in files}
        for path, f in keep.items():
            if f in files or (_number(f) in going and (f.stat().st_nlink == 1 or _is_link(path, f) or (_number(f.parent), f.name) in places)):
                return True
    except OSError as e:
        raise RemoveError(f"the files cannot be looked at right now: {e}", 409) from e
    return False


def _number(p: Path) -> tuple[int, int]:
    s = p.stat()
    return s.st_dev, s.st_ino


def _size(p: Path) -> int:
    try:
        return p.stat().st_size
    except OSError:
        return 0


def _only_album_files(folder: Path, album_files: set[Path]) -> bool:
    """Nothing in the folder (and below) but this album's tracks and its cover images and rip files."""
    for dirpath, dirnames, names in os.walk(folder):
        if any(d == TRASH_DIR for d in dirnames):
            return False
        for n in names:
            p = Path(dirpath) / n
            if p in album_files:
                continue
            in_system_dir = any(part in config.SKIP_DIRS for part in p.relative_to(folder).parts[:-1])  # @eaDir/01.flac/SYNOPHOTO_...
            if libraries.hidden(n) or in_system_dir or p.suffix.lower() in SIDECARS:
                continue
            return False
    return True


def public(p: dict) -> dict:
    return {k: v for k, v in p.items() if not k.startswith("_")}


def _move(p: dict, stamp: str) -> tuple[int, str]:
    """Move one copy's files into the trash; (files moved, the trash folder as shown). Raises OSError part way."""
    base: Path = p["_root"]
    dest_root = base / TRASH_DIR / stamp
    moved = 0
    try:
        if p["whole_folder"]:
            dest = dest_root / p["_folder"].relative_to(base)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(p["_folder"]), str(dest))
            moved = len(p["files"]) + len(p["extra_files"])
        else:
            for f in p["_paths"]:
                dest = dest_root / f.relative_to(base)
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.move(str(f), str(dest))
                moved += 1
    except OSError as e:
        e.moved = moved  # type: ignore[attr-defined]
        raise
    finally:
        # what the owner added to a track that is in the trash now goes to the copy kept. What the album has goes once none of it is left here
        gone = [t for t, f in zip(p["_tracks"], p["_paths"], strict=True) if not os.path.lexists(f) and os.path.lexists(dest_root / f.relative_to(base))]
        if gone:
            old, new = p["_album_key"], p["_keep_key"]
            stays = {old} if len(gone) < len(p["_tracks"]) else set()
            with database.lock():
                c = database.conn()
                userdata.move_tracks(c, {t: p["_same"][t] for t in gone if t in p["_same"]})
                albumedits.follow(c, {old: {new}}, stays)  # the corrections made by hand; the kept copy's own come first
                userdata.move_album_keys(c, {old: {new}}, {p["_same"].get(t, t): new for t in gone}, alive=stays, same_album=True)
                c.commit()
    root = next((r for r in libraries.roots() if r.path.resolve() == base), None)
    return moved, (f"{root.display.rstrip('/')}/{TRASH_DIR}/{stamp}" if root else str(dest_root))


def remove(album_id: int, keep_id: int, typed: str, headers) -> dict:
    """Move a duplicate copy to the trash (checks again everything the page checked)."""
    with _lock:
        p = plan(album_id, keep_id)
        _check(headers, typed, p["album"]["title"])
        try:
            moved, shown = _move(p, time.strftime("%Y-%m-%d %H%M%S"))
        except OSError as e:
            raise RemoveError(f"moving to the trash stopped after {getattr(e, 'moved', 0)} file(s): {e}", 500) from e
        finally:
            scanner.request_scan()
    return {**public(p), "moved": moved, "trash": shown}


def batch_word(count: int) -> str:
    return f"REMOVE {count}"


def plan_many(items: list[dict]) -> list[dict]:
    """Plans of several copies: every one must pass, a copy appears once, and no copy removed is one kept."""
    if not items:
        raise RemoveError("nothing selected", 400)
    if len(items) > 1000:
        raise RemoveError("too many at once", 400)
    pairs = [(int(i.get("album_id", 0)), int(i.get("keep_id", 0))) for i in items]
    removed = [a for a, _ in pairs]
    if len(set(removed)) != len(removed):
        raise RemoveError("a copy is selected twice", 400)
    if set(removed) & {k for _, k in pairs}:
        raise RemoveError("a copy to keep is also selected for removal", 409)
    groups = duplicates.find()["groups"]  # once for the batch (it reads the whole library)
    plans = []
    for album_id, keep_id in pairs:
        try:
            plans.append(plan(album_id, keep_id, groups))
        except RemoveError as e:
            raise RemoveError(f"album {album_id}: {e}", e.status) from e
    return plans


def summary(plans: list[dict]) -> dict:
    return {
        "items": [public(p) for p in plans],
        "count": len(plans),
        "files": sum(len(p["files"]) + len(p["extra_files"]) for p in plans),
        "size": sum(p["size"] for p in plans),
        "confirm": batch_word(len(plans)),
    }


def remove_many(items: list[dict], typed: str, headers) -> dict:
    """Move several duplicate copies to the trash, after checking all of them: one bad item and nothing moves."""
    with _lock:
        plans = plan_many(items)
        _check(headers, typed, batch_word(len(plans)), exact=True)
        stamp = time.strftime("%Y-%m-%d %H%M%S")
        done, shown = [], ""
        try:
            for p in plans:
                moved, shown = _move(p, stamp)
                done.append({"id": p["album"]["id"], "title": p["album"]["title"], "moved": moved})
        except OSError as e:
            left = [{"id": p["album"]["id"], "title": p["album"]["title"]} for p in plans[len(done) :]]
            raise RemoveError(
                f"moving to the trash stopped at {left[0]['title']} ({getattr(e, 'moved', 0)} of its files moved): {e}."
                f" Moved: {len(done)} cop{'y' if len(done) == 1 else 'ies'}; not moved: {len(left)}.",
                500,
            ) from e
        finally:
            scanner.request_scan()
    return {"done": done, "moved": sum(d["moved"] for d in done), "trash": shown}


def empty(typed: str, headers) -> dict:
    """Delete the trash of every music folder for good."""
    _check(headers, typed, "DELETE", exact=True)
    files = size = 0
    with _lock:  # not while a copy is being moved in
        for r in libraries.roots():
            trash = r.path / TRASH_DIR
            if not trash.is_dir() or trash.is_symlink():
                continue
            n, s = _trash_files(r.path)
            shutil.rmtree(trash)
            files, size = files + n, size + s
    return {"deleted_files": files, "deleted_size": size}
