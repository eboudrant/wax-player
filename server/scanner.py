"""
wax-player: library scanner
Walks every music folder (server/libraries.py), probes new or changed files (by mtime and size) with ffprobe in a thread pool, drops deleted files,
then regroups albums and refreshes cover art. Albums are grouped by folder and album title.

New music while it is being copied (the background loop, start_background): a light check of the folders' dates every
few minutes (Settings, SCAN_CHECK_MIN) finds a folder that changed; each file is read as soon as its own copy is done
(written FILE_QUIET ago and unchanged since the last look), so an album fills in while it is copied; the folder is
"arriving", looked at every RECHECK_SECONDS, until nothing changed in it for FOLDER_QUIET: then its album is complete and
the slow work (album info, loudness, duplicates, the cover search) may look at it; a folder whose copy was over before the
look found it (the files kept the original's dates) is complete at once. A file still being written is never read.
Open pages reload the album list (grouping_count) only once the covers of what was read are made.
"""

from __future__ import annotations

import contextlib
import functools
import json
import math
import os
import re
import stat
import threading
import time
from collections import Counter
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from server import art, config, covers, database, libraries, loudness, media, moved, playlists, spelling, tags, userdata

_state_lock = threading.Lock()
_state: dict = {"running": False, "phase": "idle", "total": 0, "done": 0, "started_at": 0, "finished_at": 0, "error": "", "changes": {}}
_trigger = threading.Event()


def state() -> dict:
    """The last scan, the folder check's period and what is arriving (folders being copied into, albums)."""
    with _state_lock:
        out = dict(_state)
    folders = arriving_folders()
    out["check_min"] = check_minutes()
    out["arriving"] = {"folders": len(folders), "albums": sorted(album_ids_in(folders))}
    return out


def progress() -> dict | None:
    """Of a scan that goes on, from memory: its part, and how far that is."""
    with _state_lock:
        return {k: _state[k] for k in ("phase", "done", "total")} if _state["running"] else None


def _set(**kw):
    with _state_lock:
        _state.update(kw)


def _is_gone(e: OSError) -> bool:
    """The system says it does not exist; any other error (a share that stops answering) says nothing about it."""
    return isinstance(e, (FileNotFoundError, NotADirectoryError))


def walk(
    root: Path,
    dirs: dict[str, float] | None = None,
    unread: set[str] | None = None,
    odd: list[str] | None = None,
    other: Counter | None = None,
    cues: dict[str, str] | None = None,
) -> dict[str, tuple[float, int]]:
    """Relative path -> (mtime, size) for every audio file under root; `dirs` gets every folder's date (relative, "." for
    root), looked at before the folder is listed: what comes meanwhile gives it another one. `unread` gets the folders and
    files that could not be read, though nothing says they are gone, `odd` the folders and files left out for their name
    (libraries.readable), `other` how many music files there are of each kind that is not read,
    `cues` each folder's cue sheets (_note_cue)."""
    found: dict[str, tuple[float, int]] = {}

    def failed(e: OSError) -> None:
        if unread is not None and not _is_gone(e) and e.filename:
            unread.add(Path(e.filename).relative_to(root).as_posix())

    dates: dict[str, float] = {}  # the folders still to be listed

    def dated(folder: str) -> None:
        if dirs is not None:
            with contextlib.suppress(OSError):
                dates[folder] = os.stat(folder).st_mtime

    dated(str(root))
    for dirpath, dirnames, filenames in os.walk(root, onerror=failed):
        dirnames[:] = sorted(d for d in dirnames if d not in config.SKIP_DIRS and not libraries.hidden(d))
        if odd is not None:
            odd += [d for d in dirnames if not libraries.readable(d)]
        dirnames[:] = [d for d in dirnames if libraries.readable(d)]
        if dirs is not None and dirpath in dates:  # listed: not a link, nor a folder gone or unread meanwhile
            dirs[Path(dirpath).relative_to(root).as_posix()] = dates.pop(dirpath)
        for d in dirnames:
            dated(os.path.join(dirpath, d))
        for name in filenames:
            kind = Path(name).suffix.lower()
            if other is not None and kind in config.OTHER_AUDIO and not libraries.hidden(name):
                other[kind[1:].upper()] += 1
            if cues is not None and tags.is_cue(name):
                _note_cue(cues, Path(dirpath).relative_to(root).as_posix(), name, Path(dirpath) / name)
            if libraries.hidden(name) or kind not in config.AUDIO_EXTENSIONS:
                continue
            if not libraries.readable(name):
                if odd is not None:
                    odd.append(name)
                continue
            full = Path(dirpath) / name
            try:
                st = full.stat()
            except OSError as e:
                failed(e)
                continue
            found[full.relative_to(root).as_posix()] = (st.st_mtime, st.st_size)
    return found


def _format_label(t: dict) -> str:
    codec = {"pcm_s16le": "WAV", "pcm_s24le": "WAV", "pcm_s16be": "AIFF", "pcm_s24be": "AIFF", "mp3": "MP3", "flac": "FLAC", "aac": "AAC"}.get(t["codec"])
    codec = codec or (t["codec"].split("_")[0].upper() if t["codec"] else "")
    if codec in ("MP3", "AAC") or not t["sample_rate"]:
        return codec
    khz = f"{t['sample_rate'] / 1000:g}"
    return f"{codec} {t['bits']}/{khz}" if t["bits"] else f"{codec} {khz}"


def _probe_one(libs: list, vpath: str, cue_cache: dict, cue_lock: threading.Lock) -> dict | None:
    path = libraries.real(vpath, libs)
    if path is None:
        return None
    data = media.about(path)
    if data is None:
        return None
    t = tags.parse_probe(data)
    with cue_lock:
        cue = cue_cache.get(path.parent)
    if cue is None:
        cue = _read_cue(path.parent)
        with cue_lock:
            cue = cue_cache.setdefault(path.parent, cue)  # one answer for all tracks of a folder
    return tags.fill_fallbacks(path, t, cue[0])


def _read_cue(folder: Path) -> tuple[tuple[dict, dict], bool]:
    """What the folder's cue sheets say, and whether that is all: every sheet could be read, and there are names in them."""
    unread: list[str] = []
    try:
        cue = tags.read_cue(folder, unread)
    except Exception as e:  # noqa: BLE001 - whatever is in a sheet: it never stops a scan
        print(f"  the cue sheets in {folder} make no sense: {e!r}")
        return ({}, {}), False
    return cue, any(cue) and not unread


TRACK_FIELDS = (
    "title",
    "artist",
    "album",
    "album_artist",
    "track_no",
    "disc_no",
    "year",
    "genre",
    "duration",
    "codec",
    "sample_rate",
    "bits",
    "channels",
    "has_art",
)


_damaged: dict[str, tuple[float, int]] = {}  # files that are no music though their name says so -> (mtime, size): not read again until they
# change, or the server starts again (another ffmpeg may read them), but for a few more tries: the disk may have had a short fault
TRIES_AGAIN = (600, 3600, 6 * 3600)  # seconds after a file could not be read; then it is taken for damaged
_tries: dict[str, tuple[int, float]] = {}  # such a file -> how many of them it had, and when the next one is due


def _is_damaged(rel: str, sig: tuple[float, int]) -> None:
    n = _tries[rel][0] + 1 if _damaged.get(rel) == sig and rel in _tries else 0
    _damaged[rel] = sig
    _tries[rel] = n, time.time() + TRIES_AGAIN[n] if n < len(TRIES_AGAIN) else math.inf


def _not_damaged(rel: str) -> None:
    _damaged.pop(rel, None)
    _tries.pop(rel, None)


def _left_out() -> dict[str, tuple[str, tuple[float, int]]]:
    """The files that were left out as nothing here plays their kind: path -> (kind, (mtime, size))."""
    rows = database.query("SELECT path, kind, mtime, size FROM left_out")
    return {r["path"]: (r["kind"], (r["mtime"], r["size"])) for r in rows}


def _leave_out(kinds: dict[str, str], found: dict, over: set[str]) -> None:
    """`kinds`: what was found out now; `over`: those that are gone, or are read after all."""
    if kinds or over:
        with database.lock():
            c = database.conn()
            c.executemany("DELETE FROM left_out WHERE path = ?", [(p,) for p in over])
            c.executemany("INSERT OR REPLACE INTO left_out (path, kind, mtime, size) VALUES (?, ?, ?, ?)", [(p, k, *found[p]) for p, k in kinds.items()])
            c.commit()


def _tried_again() -> set[str]:
    """The files that seemed damaged and are due for another try."""
    now = time.time()
    return {rel for rel, (_, due) in list(_tries.items()) if due <= now}


def _opens(rel: str, libs: list) -> bool:
    """A file that gave no tags can be read: the fault is in it, not in a share that went away or an ffmpeg that is not there."""
    path = libraries.real(rel, libs)
    if path is None or not media.reads_tags():
        return False
    try:
        with open(path, "rb") as f:
            f.read(1)
    except OSError:
        return False
    return True


def _other_sound(rel: str, t: dict) -> str:
    """The key of the album whose loudness was measured with another file in this place: another length or format, not only new tags."""
    was = database.query("SELECT home_key, duration, codec, sample_rate, bits FROM tracks WHERE path = ?", (rel,))
    if not was:
        return ""
    same = abs((was[0]["duration"] or 0) - (t["duration"] or 0)) < 0.05 and all(was[0][f] == t[f] for f in ("codec", "sample_rate", "bits"))
    return "" if same else was[0]["home_key"] or ""


def scan(root: Path | None = None, settle: bool = False, folders: set[str] | None = None) -> dict:
    """Run one scan synchronously over every music folder (or only `root`); returns the change counts.
    settle: a file still being copied waits (the background loop; tests read what is there). folders: only the files
    directly in these folders (virtual, "." for the primary folder), quietly (no progress shown): the folder check."""
    libs = libraries.single(root) if root else libraries.roots()
    quiet = folders is not None
    if not quiet:
        _set(running=True, phase="walking", total=0, done=0, started_at=time.time(), error="")
    try:
        found: dict[str, tuple[float, int]] = {}
        unread: set[str] = set()
        odd: list[str] = []
        other: Counter = Counter()
        cues: dict[str, str] = {}
        cue_cache: dict = {}
        missing = [r for r in libs if not r.path.is_dir()]
        if len(missing) == len(libs):
            raise FileNotFoundError(f"music folder not found: {', '.join(str(r.path) for r in missing)}")
        if quiet:
            found = _list_folders(libs, missing, folders, unread, cues)
            marks = ",".join("?" * len(folders))
            # SQL is safe: placeholders only
            known_rows = database.query(f"SELECT path, folder, mtime, size, cue FROM tracks WHERE folder IN ({marks})", tuple(folders)) if folders else []  # nosec B608
        else:
            dirs: dict[str, float] = {}
            for r in libs:
                if r not in missing:
                    rel_dirs: dict[str, float] = {}
                    rel_unread: set[str] = set()
                    rel_cues: dict[str, str] = {}
                    found.update({r.virtual(rel): sig for rel, sig in walk(r.path, rel_dirs, rel_unread, odd, other, rel_cues).items()})
                    cues.update({_virtual_dir(r, d): c for d, c in rel_cues.items()})
                    unread |= {_virtual_dir(r, u) for u in rel_unread}
                    dirs.update({_virtual_dir(r, d): m for d, m in rel_dirs.items()})
            with _watch_lock:
                _dirs.clear()
                _dirs.update(dirs)  # the folder check starts from here
            known_rows = database.query("SELECT path, folder, mtime, size, cue FROM tracks")
        known = {r["path"]: (r["mtime"], r["size"]) for r in known_rows}
        again = _tried_again()
        left = _left_out()
        same = {p for p, (kind, sig) in left.items() if found.get(p) == sig and kind.lower() not in media.kinds()}
        changed = [rel for rel, sig in found.items() if known.get(rel) != sig and rel not in same and (_damaged.get(rel) != sig or rel in again)]

        def under(vpath: str, r) -> bool:
            return vpath.startswith(r.prefix) if r.name else libraries.in_primary(vpath)

        # a share can go away while it is read, and leaves nothing or an empty folder behind (so does a volume that is not
        # mounted in a container): looked at again now, before anything is taken for deleted
        empty = [r for r in libs if r not in missing and not _holds_something(r.path) and any(under(p, r) for p in known)]
        missing += empty
        if empty and len(missing) == len(libs):
            raise FileNotFoundError(f"music folder not available or empty: {', '.join(str(r.path) for r in missing)}")

        def unavailable(vpath: str) -> bool:
            # a folder that is not mounted right now keeps its tracks (an unplugged share must not empty the library)
            return any(under(vpath, r) for r in missing) or any(u in (vpath, ".") or vpath.startswith(f"{u}/") for u in unread)

        for rel in list(_damaged):
            if rel in found:
                fine = known.get(rel) == found[rel]  # again as the library knows it: put back with its old date
            else:
                fine = (not quiet or Path(rel).parent.as_posix() in folders) and not unavailable(rel)  # gone, not only out of reach
            if fine:
                _not_damaged(rel)

        _leave_out({}, found, {p for p in left if p not in found and (not quiet or Path(p).parent.as_posix() in folders) and not unavailable(p)})

        # gone files leave the library; so do files of a folder taken out of the settings
        removed = [rel for rel in known if rel not in found and not unavailable(rel)]
        dropped = [p for p in removed if not any(under(p, r) for r in libs)]  # of a folder taken out: nothing to doubt
        waited = bool(_doubt)
        removed, unsure = _sure_gone([p for p in removed if any(under(p, r) for r in libs)], quiet)
        removed += dropped
        if settle:
            changed = _settle(changed, found, removed, folders)
        waiting = _unread_folders() if settle else set()
        # nor the others of such a folder that the library knows: half of an album numbered anew would show songs under names that are not theirs yet
        changed = [p for p in changed if p not in known or Path(p).parent.as_posix() not in waiting]
        mine = {*changed, *_damaged, *same}  # read anyway, or not to be read
        old = [
            r for r in known_rows if cues.get(r["folder"], r["cue"]) != r["cue"] and r["folder"] not in waiting and r["path"] in found and r["path"] not in mine
        ]
        changed += _other_cue(libs, old, cues, cue_cache)
        if not quiet:
            _set(phase="reading tags", total=len(changed), done=0)

        cue_lock = threading.Lock()
        replaced: set[str] = set()  # albums with a track whose sound is another one now
        pending: list[tuple] = []
        unplayed: dict[str, str] = {}  # files of a kind that is not played
        lost: set[str] = set()  # new or changed files that could not be read, though the fault is not in them
        moved.note(changed)
        moved.begin(again=waited)

        def flush():
            with database.lock():
                c = database.conn()
                c.executemany(
                    # SQL is safe here: column names come from the TRACK_FIELDS constant, values are bound parameters
                    f"INSERT INTO tracks (path, folder, mtime, size, cue, {', '.join(TRACK_FIELDS)}) VALUES ({', '.join('?' * (5 + len(TRACK_FIELDS)))})"  # nosec B608
                    f" ON CONFLICT(path) DO UPDATE SET folder=excluded.folder, mtime=excluded.mtime, size=excluded.size, cue=excluded.cue, "
                    + ", ".join(f"{f}=excluded.{f}" for f in TRACK_FIELDS),
                    pending,
                )
                c.commit()
            pending.clear()

        with ThreadPoolExecutor(max_workers=max(1, config.SCAN_WORKERS)) as pool:
            futures = {rel: pool.submit(_probe_one, libs, rel, cue_cache, cue_lock) for rel in changed}
            for i, (rel, fut) in enumerate(futures.items(), 1):
                try:
                    t = fut.result()
                except Exception as e:  # noqa: BLE001 - one file that cannot be read must not keep the others out
                    print(f"  {rel} could not be read: {e!r}")
                    t = None
                if t is None and (kind := media.unplayed(libraries.real(rel, libs))):
                    _not_damaged(rel)
                    unplayed[rel] = kind
                elif t is None and _opens(rel, libs):
                    _is_damaged(rel, found[rel])
                elif t is None:
                    lost.add(rel)
                    _not_damaged(rel)  # nor known to be: it is looked at again as one of these
                if t is not None:
                    mtime, size = found[rel]
                    _not_damaged(rel)
                    if rel in known and (key := _other_sound(rel, t)):
                        replaced.add(key)
                    folder = Path(rel).parent.as_posix()
                    real = libraries.real(rel, libs)
                    cue = cues.get(folder, "") if real and cue_cache.get(real.parent, ((), False))[1] else ""  # not to be read now: another time
                    pending.append((rel, folder, mtime, size, cue, *[int(t[f]) if f == "has_art" else t[f] for f in TRACK_FIELDS]))
                if len(pending) >= 200:
                    flush()
                if i % 1000 == 0:  # show albums and covers while a long first scan is still running
                    flush()
                    rebuild_albums()
                    refresh_art(libs, progress=False)
                if not quiet:
                    _set(done=i)
        flush()

        def over(p: str) -> bool:
            """A file that could not be read before: it was now, or is again what the library knows, or is gone."""
            if p in lost or (quiet and Path(p).parent.as_posix() not in folders):
                return False
            return p in changed or known.get(p) == found[p] if p in found else not unavailable(p)

        soon = _still_lost(lost, over)
        _look_again(unread, lost & soon, {f for f in folders or () if _root_of(f, libs) in missing})
        changed = [p for p in changed if p not in lost]
        _leave_out(unplayed, found, {p for p in changed if p in left and p not in unplayed})
        removed += [p for p in (*unplayed, *same) if p in known]  # it was played before, and holds another sound now (`same`: a scan was cut short)
        # what moved there is told when all of it is read; what seems damaged has two more tries for it, about an hour
        waiting |= {Path(p).parent.as_posix() for p in soon | {p for p, (n, _) in _tries.items() if n < 2}}
        if replaced:
            loudness.forget(replaced)

        if removed:
            with database.lock():
                c = database.conn()
                moved.remember(c, removed)  # a folder renamed or moved: the same files are found elsewhere, now or later
                c.executemany("DELETE FROM tracks WHERE path = ?", [(r,) for r in removed])
                c.commit()

        try:
            moved.follow_places()
        except BaseException:
            if removed or changed:
                albums_changed()  # they are written already, and the next scan finds nothing new: who keeps the catalog goes by that count
            raise
        if quiet:  # the folder check: only what changed, nothing shown
            ready = moved.noted(waiting)  # also what a scan read that was stopped before its albums were grouped
            try:
                if changed or removed or ready:
                    rebuild_albums(announce=False)
                came = moved.follow(waiting, _queued_ids()) if changed or removed or ready else set()
                if came:
                    rebuild_albums(announce=False)
                    folders = folders | came  # a cover the owner chose, for an album that was here before the old one went
                if changed or removed or ready:
                    database.rebuild_search_index()
                arts = refresh_art(libs, progress=False, folders=folders)  # a cover copied after the tracks too
            except BaseException:
                if changed or removed or ready:
                    albums_changed()  # the albums may be in the library already, and the next check finds nothing new
                raise
            if changed or removed or ready or arts:
                albums_changed()  # once the covers are made: a page that reloads now shows a new album with its cover
            # read, and nothing more coming into their folders: a copy over before this look (the files kept their dates)
            complete = {Path(p).parent.as_posix() for p in changed} - arriving_folders() if settle else set()
            return {"files": len(found), "probed": len(changed), "removed": len(removed), "art_updated": arts, "complete": len(complete)}
        _set(phase="grouping albums")
        boxes = spelling.follow_files()  # a backup from another system: the same names, accents spelled its way
        ready = moved.noted(waiting)  # also what a scan read that was stopped before its albums were grouped
        grouped, empty = False, _empty_albums()
        try:
            if changed or removed or ready or boxes or empty or not database.counts()["albums"] or _grouping_version() != GROUPING_VERSION:
                grouped, albums = True, rebuild_albums(announce=False)
                database.rebuild_search_index()  # the hourly rescan of an unchanged library skips both
            else:
                albums = database.counts()["albums"]
            if spelling.follow_albums():
                grouped, albums = True, rebuild_albums(announce=False)
                database.rebuild_search_index()
            if changed or removed or ready or empty:
                if came := moved.follow(waiting, _queued_ids()):
                    albums = rebuild_albums(announce=False)
                if came or moved.renumbered:
                    database.rebuild_search_index()
        finally:
            if grouped:
                albums_changed()  # now, as `follow` gives tracks their ids back: a page that reads before would keep others
        playlists.follow()
        _set(phase="cover art")
        arts = refresh_art(libs)
        changes = {"files": len(found), "probed": len(changed), "removed": len(removed), "albums": albums, "art_updated": arts}
        warning = f"not available, kept as is: {', '.join(str(r.path) for r in missing)}" if missing else ""
        if odd:
            changes["odd_names"] = len(odd)
            what = "file or folder was left out: its name is" if len(odd) == 1 else "files or folders were left out: their names are"
            warning = warning or f"{len(odd)} {what} not valid text (UTF-8)"
        other = Counter(other) + Counter(kind for kind, _ in _left_out().values())
        if other:  # not a fault, so not in `error`: the page says it on a line of its own
            changes["left_out"] = dict(other.most_common())
        if damaged := sorted(_damaged):
            changes["damaged"] = len(damaged)
            names = [libraries.display(p) for p in damaged]
            more = f" and {len(names) - 5} more" if len(names) > 5 else ""
            said = f"{len(names)} {'file' if len(names) == 1 else 'files'} could not be read, empty or damaged: {', '.join(names[:5])}{more}"
            warning = f"{warning}. {said}" if warning else said
        if unsure:
            changes["unsure"] = unsure
            warning = f"{unsure} tracks are not in the music folder: looked for again in a minute before they leave the library"
        _set(running=False, phase="idle", finished_at=time.time(), changes=changes, error=warning)
        from server import metadata

        metadata.request_pass()  # album editorial for new albums, in the background
        return changes
    except Exception as e:  # noqa: BLE001 - report scan errors in the status, keep the server up
        if not quiet:
            _set(running=False, phase="error", finished_at=time.time(), error=str(e))
        raise


DISC_FOLDER = re.compile(r"(cd|disc|disk|disque)\s*[-_.]?\s*(\d+)(\b.*)?", re.IGNORECASE)
# a disc marker at the end of a folder name or album title: "Live in London Disc 2", "Their Law (CD1)",
# "We Are Skint [Disc 1]", "Alive - CD2", "Logical Progression (2 of 2)". "Vol. 4" is a release of its own, not a disc.
DISC_SUFFIX = re.compile(
    r"[\s\-_,.]*[(\[]?\s*(?<![a-z])(?:cd|disc|disk|disque)\s*[-_.#]?\s*(\d{1,2})(?:\s*(?:of|/)\s*\d{1,2})?\s*[)\]]?\s*$"
    r"|\s*[(\[]\s*(\d{1,2})\s*(?:of|/)\s*\d{1,2}\s*[)\]]\s*$",
    re.IGNORECASE,
)


@functools.lru_cache(4096)  # asked for every track, folder by folder: the same few names each time
def strip_disc(name: str) -> tuple[str, int]:
    """'Their Law (CD1)' -> ('Their Law', 1); a name without a disc marker is returned as is, with 0."""
    m = DISC_SUFFIX.search(name)
    if not m or m.start() == 0:
        return name, 0
    return name[: m.start()].rstrip(" -_,([") or name, int(m.group(1) or m.group(2))


@functools.lru_cache(4096)
def album_folder(folder: str) -> tuple[str, int]:
    """'Artist - Album/CD2' -> ('Artist - Album', 2): disc subfolders belong to one album."""
    parent, _, last = folder.rpartition("/")
    m = DISC_FOLDER.fullmatch(last)
    if parent and m:
        return parent, int(m.group(2))
    return folder, 0


DISC_IN_NAME = re.compile(r"(?<![a-z0-9])(?:cd|disc|disk|disque)\s*[-_.#]?\s*(\d{1,2})(?!\d)", re.IGNORECASE)


@functools.lru_cache(4096)
def album_group(folder: str, title: str) -> tuple[str, str, int, bool]:
    """Where a track belongs: (grouping folder, album title, disc number or 0, grouped by the parent folder).
    Discs split over sibling folders ("Alive - CD1", "Singles 93-03 (CD1 - Virgin)") or titles ("Anthology [CD1]") make
    one album: such discs are grouped by their parent folder, with the album title (and artist, see rebuild_albums)."""
    folder, disc = album_folder(folder)
    if disc:  # "Album/CD2": the album folder is known
        return "/".join(strip_disc(p)[0] for p in folder.split("/")), strip_disc(title)[0], disc, False
    parent, _, last = folder.rpartition("/")
    stripped_title, title_disc = strip_disc(title)
    last_name, last_disc = strip_disc(last)
    m = DISC_IN_NAME.search(last)
    disc = last_disc or (int(m.group(1)) if m and m.start() > 0 else 0) or title_disc
    if not disc:
        return folder, title, 0, False
    parts = [strip_disc(p)[0] for p in parent.split("/")] if parent else []
    return "/".join(parts), stripped_title, disc, True


def _artist_key(artist: str) -> str:
    """'The Prodigy ' and 'Prodigy', 'The Chemical Brothers' and 'Chemical Brothers': the same artist for disc grouping."""
    name = " ".join(artist.casefold().split())
    return name[4:] if name.startswith("the ") else name


def _most_common(values: list[str]) -> str:
    values = [v for v in values if v]
    return Counter(values).most_common(1)[0][0] if values else ""


GROUPING_VERSION = 8  # bump when the way tracks are grouped into albums changes: the next scan regroups everything


def _grouping_version() -> int:
    with database.lock():
        return database.conn().execute("PRAGMA main.user_version").fetchone()[0]


def track_disc(t: dict) -> tuple[str, int]:
    """(album folder, disc) of a track before box sets: the folder or title marker wins over the tag, as discs ripped
    one at a time are often all tagged "disc 1". Box sets (server/boxsets.py) are keyed by these values."""
    return album_folder(t["folder"])[0], album_group(t["folder"], t["album"])[2] or t["disc_no"]


def _same_title_discs(rows: list[dict]) -> set[str]:
    """Album folders side by side that are discs of one album by their tags alone: same album title and artist,
    each with its own disc numbers ("Les Inrocks - 20 ans/1986-1990" disc 1 ... "/2004-2006" disc 6)."""
    by_title: dict[tuple, dict[str, set[int]]] = {}
    for t in rows:
        unit, disc = track_disc(t)
        parent = unit.rpartition("/")[0]
        if parent:
            k = (parent, strip_disc(t["album"])[0].casefold(), _artist_key(strip_disc(t["album_artist"])[0]))
            by_title.setdefault(k, {}).setdefault(unit, set()).add(disc)
    out: set[str] = set()
    for units in by_title.values():
        discs = list(units.values())
        if len(units) >= 2 and all(0 not in d for d in discs) and len(set().union(*discs)) == sum(len(d) for d in discs):
            out.update(units)
    return out


DISC_PREFIX = re.compile(r"^\s*(?:cd|disc|disk|disque)\s*[-_.#]?\s*\d{1,2}\s*[-:._]\s*", re.IGNORECASE)  # "Disc 1 - Drukqs"
NUMBER_SUFFIX = re.compile(r"\s*[(\[]\s*\d{1,2}\s*[)\]]\s*$")  # "Cool Ruler (1)", inside a disc folder only
_UNTITLED = {"", "unknowntitle", "unknownalbum", "untitled"}


def _loose(title: str) -> str:
    """A title without case, punctuation or spaces: "Mo' Wax: Royalties" and "Mo' Wax- Royalties" are the same."""
    return re.sub(r"[\W_]+", "", title.casefold().replace("&", " and "))


def _untitled(title: str) -> bool:
    """No title of its own: none, a program's word for none, or only the number of the disc (a rip without tags is named after "CD1")."""
    m = DISC_FOLDER.fullmatch(title.strip())
    return _loose(title) in _UNTITLED or bool(m and not _loose(m.group(3) or ""))


def disc_set_title(title: str) -> str:
    """The album title of one disc without its disc marking: "Disc 1 - Drukqs", "Drukqs - CD1", "Drukqs (1)" -> "Drukqs"."""
    t = DISC_PREFIX.sub("", strip_disc(title)[0]).strip()
    t = NUMBER_SUFFIX.sub("", t).strip()
    return t or title


def _untitled_discs_in_sets(c) -> set[str]:
    """Folders whose discs without a title the owner has put in a set by hand: it stays as it is, with the names given there."""
    keys = [r[0].split("\x1f") for r in c.execute("SELECT disc_key FROM u.album_set_discs")]
    return {k[0] for k in keys if len(k) == 2 and _untitled(k[1])}


def _disc_folder_titles(rows: list[dict], in_sets: set[str] | frozenset = frozenset()) -> dict[str, str]:
    """Folders whose disc subfolders (CD1/, CD 2/, Disc 3/, Disk4/, "CD5 Name/") are one album: every disc's title,
    without its disc marking, punctuation and case, is the same (an untitled disc joins them). Folder -> the album's
    title (the one of the first disc). Discs with titles of their own (a box of albums, "Parallel" and "871") stay apart.
    Where no disc has a title (a rip without tags), the folder's name is the album's, as for an album without disc subfolders;
    not for one of `in_sets`."""
    discs: dict[str, dict[int, list[str]]] = {}
    for t in rows:
        unit, disc = album_folder(t["folder"])
        if disc:
            discs.setdefault(unit, {}).setdefault(disc, []).append(disc_set_title(t["album"]))
    out: dict[str, str] = {}
    for unit, by_disc in discs.items():
        titled = {d: [v for v in vs if not _untitled(v)] for d, vs in by_disc.items()}
        keys = {_loose(v) for vs in titled.values() for v in vs}
        if not keys and not (unit.startswith("@") and "/" not in unit):  # "@name" is a music folder of the settings, not an album
            if "/".join(strip_disc(p)[0] for p in unit.split("/")) not in in_sets:
                out[unit] = tags.of_folder(strip_disc(tags.nfc(unit.rpartition("/")[2]))[0])
        if len(keys) != 1 or len(by_disc) < 2:
            continue  # titles of their own: leave the discs as they are
        first = next(vs for _, vs in sorted(titled.items()) if vs)
        out[unit] = _most_common(first)
    return out


_grouped = 0  # albums regrouped (or their covers changed) since the server started: the browser reloads its album list when this changes.
# It begins at 0 with each start: compare it together with the last scan's `finished_at`


def grouping_count() -> int:
    return _grouped


_covers = 0  # covers that are another one now, since the server started, whoever changed them (server/news.py)


def covers_count() -> int:
    return _covers


def cover_changed() -> None:
    global _covers
    _covers += 1


def albums_changed() -> None:
    """The album list changed (a regroup, a cover made or found in the background): open pages reload it."""
    global _grouped
    _grouped += 1


ALBUM_FIELDS = ("title", "artist", "year", "genre", "folder", "track_count", "duration", "format", "added_at")


def _shown(t: dict, tag: str, edit: str):
    """The owner's correction (server/albumedits.py), once laid on the track, else its tag."""
    return t[tag] if t.get(edit) is None else t[edit]


def _album_values(tracks: list[dict]) -> dict:
    """What an album row says, from its tracks in order."""
    artists = {_shown(t, "artist", "edit_artist") for t in tracks if t["artist"]}
    formats = {_format_label(t) for t in tracks}
    return {
        "title": _shown(tracks[0], "album", "edit_album"),
        "artist": _most_common([_shown(t, "album_artist", "edit_album_artist") for t in tracks]) or (artists.pop() if len(artists) == 1 else "Various Artists"),
        "year": max(_shown(t, "year", "edit_year") for t in tracks),
        "genre": _most_common([_shown(t, "genre", "edit_genre") for t in tracks]),
        "folder": tracks[0]["album_folder"],
        "track_count": len(tracks),
        "duration": sum(t["duration"] for t in tracks),
        "format": formats.pop() if len(formats) == 1 else "Mixed",
        "added_at": max(t["mtime"] for t in tracks),
    }


def _set_folder(discs: list[str], home: dict[str, str]) -> str:
    """The folder of a set: the one holding all its discs and nothing else, or its first disc's. `home`: the folder of every album before the sets."""
    folders = [home[k] for k in discs]
    common = folders[0].split("/")
    for f in folders[1:]:
        parts = f.split("/")
        n = next((i for i, (x, y) in enumerate(zip(common, parts, strict=False)) if x != y), min(len(common), len(parts)))
        common = common[:n]
    place = "/".join(common)
    if not place or (place.startswith("@") and "/" not in place):
        return folders[0]
    inside = {k for k, folder in home.items() if folder == place or folder.startswith(f"{place}/")}
    return place if inside <= set(discs) else folders[0]


def _lay_sets(c, groups: dict[str, list[dict]], others: dict[str, str]) -> tuple[dict[str, dict], list[dict]]:
    """Lay the owner's sets (server/albumsets.py) over the albums: in `groups` the discs give way to one album per set.
    `others`: the folder of each album that is not in `groups`, as only some are worked out.
    Returns (the sets' own title, artist, year and folder by album key, the rows of set_discs)."""
    from server import albumsets

    own: dict[str, dict] = {}
    rows: list[dict] = []
    home = {**others, **{k: tracks[0]["album_folder"] for k, tracks in groups.items()}}  # the albums before the sets
    for s in albumsets.load(c):
        discs = [d for d in s["discs"] if d["disc_key"] in groups]
        if not discs:
            continue  # none of them in the library now: the set waits for them
        key = albumsets.set_key(s["id"])
        tracks, number = [], 0
        for n, d in enumerate(discs, 1):
            mine = groups.pop(d["disc_key"])
            values = _album_values(mine)
            own_discs = {"merged": int(bool(s["order"])), "disc_count": len({t["album_disc"] for t in mine})}
            rows.append({"disc_key": d["disc_key"], "album_key": key, "position": n if s["order"] else number + 1, "name": d["name"], **own_discs, **values})
            if s["order"]:  # one disc: the numbers are the owner's
                tracks += mine
                continue
            last = None
            for t in mine:  # an album of several discs takes as many numbers
                if t["album_disc"] != last:
                    last, number = t["album_disc"], number + 1
                t["album_disc"], t["disc_name"] = number, d["name"] or values["title"]
            tracks += mine
        if s["order"]:
            for t in tracks:
                t["album_disc"], t["disc_name"], t["set_no"] = 0, "", s["order"].get(t["path"])
            new = max(s["order"].values())
            for t in tracks:  # a file that came since: at the end
                if t["set_no"] is None:
                    new = t["set_no"] = new + 1
            tracks.sort(key=lambda t: t["set_no"])
        groups[key] = tracks
        own[key] = {"title": s["title"], "artist": s["artist"], "folder": _set_folder([d["disc_key"] for d in discs], home)}
        if s["year"]:
            own[key]["year"] = s["year"]
    return own, rows


_KEPT = "art_hash, art_src, art_src_mtime"  # what an album keeps while it is in a set, with its id


def _store_set_discs(c, rows: list[dict], only: set[str] | None = None) -> None:
    """The albums inside sets, with the id and the cover each had as an album (and has again when it leaves the set)."""
    # SQL is safe in this function: the column names are constants, values are bound parameters
    kept = {r["key"]: tuple(r)[1:] for r in c.execute(f"SELECT key, id, {_KEPT} FROM albums")}  # nosec B608
    kept.update({r["disc_key"]: tuple(r)[1:] for r in c.execute(f"SELECT disc_key, album_id, {_KEPT} FROM set_discs")})  # nosec B608
    if only is None:
        c.execute("DELETE FROM set_discs")
    else:
        c.executemany("DELETE FROM set_discs WHERE disc_key = ?", [(k,) for k in only])
    fields = ("disc_key", "album_key", "position", "name", "merged", "disc_count", *ALBUM_FIELDS)
    c.executemany(
        f"INSERT INTO set_discs ({', '.join(fields)}, album_id, {_KEPT}) VALUES ({', '.join('?' * (len(fields) + 4))})",  # nosec B608
        [(*(r[f] for f in fields), *kept.get(r["disc_key"], (None, "", "", 0.0))) for r in rows],
    )


def _around(c, only: set[str]) -> list[dict] | None:
    """The tracks of these albums, by their keys before the sets, and all that decide with them how they are grouped: those beside them
    in their folders. None: only the whole library tells, as something in it is not grouped yet."""
    if _grouping_version() != GROUPING_VERSION or c.execute("SELECT 1 FROM tracks WHERE home_key = '' LIMIT 1").fetchone():
        return None  # an update or a backup brought back, and no scan since
    c.execute("CREATE TEMP TABLE IF NOT EXISTS only_keys (key TEXT PRIMARY KEY)")
    c.execute("CREATE TEMP TABLE IF NOT EXISTS only_folders (folder TEXT PRIMARY KEY)")
    c.execute("DELETE FROM only_keys")
    c.execute("DELETE FROM only_folders")
    c.executemany("INSERT INTO only_keys VALUES (?)", [(k,) for k in only])
    mine = {f for (f,) in c.execute("SELECT DISTINCT folder FROM tracks WHERE home_key IN (SELECT key FROM only_keys)")}
    units = {album_folder(f)[0] for f in mine}
    beside = {u.rpartition("/")[0] for u in units} - {""}
    near = [f for (f,) in c.execute("SELECT DISTINCT folder FROM tracks").fetchall() if (u := album_folder(f)[0]) in units or u.rpartition("/")[0] in beside]
    c.executemany("INSERT INTO only_folders VALUES (?)", [(f,) for f in {*near, *mine}])
    order = "ORDER BY folder, disc_no, track_no, path"
    return [dict(r) for r in c.execute(f"SELECT * FROM tracks WHERE folder IN (SELECT folder FROM only_folders) {order}")]  # nosec B608 - constants


def _one_spelling(c) -> dict[str, str]:
    """The tags read before tags.parse_probe spelled accents one way (NFC): an album whose files spell them in two ways was two albums.
    The same for what is remembered of files that went (server/moved.py). Returns the album keys these had -> the ones they have now."""
    names = ("title", "artist", "album", "album_artist", "genre")
    # SQL is safe here: the names are the constants above and below
    for r in c.execute(f"SELECT id, {', '.join(names)} FROM tracks").fetchall():  # nosec B608
        now = [tags.nfc(r[n]) for n in names]
        if now != [r[n] for n in names]:
            c.execute(f"UPDATE tracks SET {', '.join(f'{n}=?' for n in names)} WHERE id=?", (*now, r["id"]))  # nosec B608
    keys = {}
    for table in ("gone_tracks", "read_tracks"):
        for r in c.execute(f"SELECT path, home_key, title FROM {table}").fetchall():  # nosec B608
            folder, sep, names = r["home_key"].partition("\x1f")
            key, title = f"{folder}{sep}{tags.nfc(names).casefold()}", tags.nfc(r["title"])
            if (key, title) != (r["home_key"], r["title"]):
                c.execute(f"UPDATE {table} SET home_key = ?, title = ? WHERE path = ?", (key, title, r["path"]))  # nosec B608
            if key != r["home_key"]:
                keys[r["home_key"]] = key
    return keys


def _same_album(old: str, new: str) -> bool:
    """The album under its new key is the one it was, in its folder: its title is read in another way, or was two for its files."""
    return old.partition("\x1f")[0] == new.partition("\x1f")[0] and not new.endswith("\x1fbox")


def rebuild_albums(announce: bool = True, only: set[str] | None = None) -> int:
    """Group tracks into albums, keeping album ids stable: by folder and album title, discs of one release together
    (disc folders, also when their titles differ only by a disc marking or punctuation, disc titles, same-title discs
    side by side, box sets found online), then over that the owner's corrections (server/albumedits.py) and the sets the
    owner made by hand (server/albumsets.py). The grouping reads the tags only, never a correction.
    announce: open pages reload the list now; False when the caller does once the covers are made too (the folder check).
    only: the owner changed a set or a correction, and these are the albums (their keys before the sets; all of a set's) it is about: no
    file was read since, so nothing else can change. When their tracks turn out to be grouped in another way than before, all is done anew."""
    from server import albumedits, albumsets, boxsets, tracktitles

    written = ("album_id", "album_disc", "home_key", "home_disc", "disc_name", "set_no", *albumedits.TRACK_COLUMNS, "edit_title")
    with database.lock():
        c = database.conn()
        only = albumsets.whole_sets(c, only) if only is not None else None
        respelled: dict[str, str] = {}
        rows = _around(c, only) if only is not None else None
        if rows is None:
            if _grouping_version() != GROUPING_VERSION:
                respelled = _one_spelling(c)
            only, rows = None, [dict(r) for r in c.execute("SELECT * FROM tracks ORDER BY folder, disc_no, track_no, path")]
        stored = {t["id"]: tuple(t[f] for f in written) for t in rows}  # only what changes is written: every request waits meanwhile
        albums = {r["key"]: dict(r) for r in c.execute("SELECT * FROM albums")}
        # the album each track had before, sets aside: a set is not a move
        old_keys = {
            i: k for i, k in c.execute("SELECT t.id, COALESCE(NULLIF(t.home_key, ''), a.key) FROM tracks t LEFT JOIN albums a ON a.id = t.album_id") if k
        }
        boxes = boxsets.mapping(c)
        side_by_side = _same_title_discs(rows)
        disc_sets = _disc_folder_titles(rows, _untitled_discs_in_sets(c))
        groups: dict[str, list[dict]] = {}
        for t in rows:
            group, title, _, by_parent = album_group(t["folder"], t["album"])
            unit, disc = track_disc(t)
            t["album_folder"] = unit
            t["album_artist"] = strip_disc(t["album_artist"])[0]
            t["disc_name"], t["set_no"] = "", None
            box = boxes.get(f"{unit}\x1f{disc}")
            if box:  # one disc of a box set: the box is the album
                t["disc_name"] = t["album"]
                t["album"], t["album_artist"], t["album_disc"] = box["title"], box["artist"], box["position"]
                groups.setdefault(f"{box['parent']}\x1f{box['title'].casefold()}\x1fbox", []).append(t)
                continue
            t["album_disc"] = disc
            if unit in disc_sets and album_folder(t["folder"])[1]:
                title = disc_sets[unit]  # a disc of a set in disc subfolders: the set's one title
            t["album"] = title
            if unit in side_by_side:
                group, by_parent = "/".join(strip_disc(p)[0] for p in unit.rpartition("/")[0].split("/")), True
            key = f"{group}\x1f{title.casefold()}"
            if by_parent:  # discs of one album sit side by side: another artist's album of the same title stays apart
                key += f"\x1f{_artist_key(t['album_artist'])}"
            groups.setdefault(key, []).append(t)
        if only is not None:
            groups = {k: tracks for k, tracks in groups.items() if k in only}
            now = {t["id"]: k for k, tracks in groups.items() for t in tracks}
            if now != {r[0]: r[1] for r in c.execute("SELECT id, home_key FROM tracks WHERE home_key IN (SELECT key FROM only_keys)")}:
                return rebuild_albums(announce)
        moves: dict[str, set[str]] = {}  # album key of an earlier scan -> the keys its tracks have now (merged or split)
        track_keys: dict[str, str] = {}  # track path -> its new album key, for tracks that changed album
        for key, tracks in groups.items():
            if any(t["album_disc"] for t in tracks):
                for t in tracks:
                    t["album_disc"] = t["album_disc"] or 1  # "Xen Cuts" next to "Xen Cuts - CD2": the first disc
            tracks.sort(key=lambda t: (t["album_disc"], t["track_no"], t["path"]))
            for t in tracks:
                t["home_key"], t["home_disc"] = key, t["album_disc"]
                old = old_keys.get(t["id"])
                if old and old != key:
                    moves.setdefault(old, set()).add(key)
                    track_keys[t["path"]] = key
        for old, key in respelled.items():
            moves.setdefault(old, {key})  # of an album that is gone, and may be found in another folder after this
        alive = set(groups)
        if only is None:
            albumedits.follow(c, moves, alive)
        edits, files, titles = albumedits.load(c), {}, tracktitles.load(c)
        for key, tracks in groups.items():
            for t in tracks:
                t.update(dict.fromkeys(albumedits.TRACK_COLUMNS))
                title = titles.get(t["path"])
                t["edit_title"] = title if title != t["title"] else None
            if key in edits:
                from_tags = _album_values(tracks)
                files[key] = albumedits.file_values(from_tags)
                albumedits.lay(tracks, from_tags, edits[key])
        if only is None:
            albumsets.follow(c, moves, alive)
        others = {}
        if only is not None:
            others = {k: a["folder"] for k, a in albums.items() if not albumsets.set_id_of(k)}
            others.update(c.execute("SELECT disc_key, folder FROM set_discs").fetchall())
        own, set_rows = _lay_sets(c, groups, others)
        existing = {r["key"]: r["id"] for r in c.execute("SELECT id, key FROM albums")}
        was_disc = {r["disc_key"]: dict(r) for r in c.execute(f"SELECT disc_key, album_id AS id, {_KEPT} FROM set_discs")}  # nosec B608 - a constant
        _store_set_discs(c, set_rows, only)
        for key, tracks in groups.items():
            values = {**_album_values(tracks), **own.get(key, {}), "file_values": files.get(key, "")}
            if key in own and "genre" in edits.get(key, {}):  # a set: its genres are the only correction kept for it
                values["file_values"] = albumedits.file_values(values)
                values["genre"] = edits[key]["genre"]
            if key in existing:
                if any(albums[key][k] != v for k, v in values.items()):
                    # SQL is safe here: column names are the fixed keys of `values` built above, values are bound parameters
                    c.execute(f"UPDATE albums SET {', '.join(f'{k}=?' for k in values)} WHERE id=?", (*values.values(), existing[key]))  # nosec B608
                album_id = existing[key]
            else:
                if key in was_disc:  # out of a set: the cover it had, and its id if it is free
                    values.update({k: v for k, v in was_disc[key].items() if k != "disc_key"})
                    if not values["id"] or values["id"] in existing.values():
                        del values["id"]
                sql = f"INSERT INTO albums (key, {', '.join(values)}) VALUES (?, {', '.join('?' * len(values))})"  # nosec B608
                cur = c.execute(sql, (key, *values.values()))
                album_id = cur.lastrowid
            c.executemany(
                # SQL is safe here: the column names are constants
                f"UPDATE tracks SET {', '.join(f'{f}=?' for f in written)} WHERE id=?",  # nosec B608
                [(*now, t["id"]) for t in tracks if (now := (album_id, *(t[f] for f in written[1:]))) != stored[t["id"]]],
            )
        if only is None:
            c.executemany("DELETE FROM albums WHERE key=?", [(k,) for k in existing if k not in groups])
            same = {old for old, news in moves.items() if len(news) == 1 and _same_album(old, *news)}
            for old in same - alive:
                if tags.nfc(old) == tags.nfc(new := next(iter(moves[old]))):  # the same tracks, or measured again as their number is another
                    c.execute("UPDATE OR IGNORE u.album_loudness SET album_key = ? WHERE album_key = ?", (new, old))
            userdata.move_album_keys(c, {old: news for old, news in moves.items() if old in same}, track_keys, alive=alive, same_album=True)
            userdata.move_album_keys(c, {old: news for old, news in moves.items() if old not in same}, track_keys, alive=alive)
            c.execute(f"PRAGMA main.user_version = {GROUPING_VERSION}")  # a constant, not input
        else:  # the albums that these tracks were in, and are no more
            had = {stored[t["id"]][0] for tracks in groups.values() for t in tracks}
            c.executemany("DELETE FROM albums WHERE id=?", [(i,) for k, i in existing.items() if i in had and k not in groups])
        count = c.execute("SELECT COUNT(*) FROM albums").fetchone()[0]
        c.commit()
    if announce:
        albums_changed()
    return count


def _empty_albums() -> bool:
    """An album without a track: its tracks went, and the scan was cut off before the albums were grouped."""
    return bool(database.query("SELECT 1 FROM albums a WHERE NOT EXISTS (SELECT 1 FROM tracks t WHERE t.album_id = a.id) LIMIT 1"))


def _art_source(libs: list, album: dict) -> Path | None:
    """The image file or track an album's cover comes from; `album` is an album, or a disc inside a set ("disc_key")."""
    where, arg = ("home_key=?", album["disc_key"]) if "disc_key" in album else ("album_id=?", album["id"])
    folder = libraries.real(album["folder"], libs)
    if folder is None:
        return None
    img = art.find_folder_image(folder)
    if img:
        return img
    # disc subfolders (CD1/...) may hold the image instead of the album folder: the first disc that has one, always the same
    by_disc = f"SELECT folder FROM tracks WHERE {where} GROUP BY folder ORDER BY MIN(album_disc), folder"  # nosec B608 - a constant
    for sub in [r["folder"] for r in database.query(by_disc, (arg,))]:
        sub_dir = libraries.real(sub, libs)
        if sub != album["folder"] and sub_dir and (img := art.find_folder_image(sub_dir)):
            return img
    rows = database.query(f"SELECT path FROM tracks WHERE {where} AND has_art=1 ORDER BY album_disc, track_no LIMIT 1", (arg,))  # nosec B608
    return libraries.real(rows[0]["path"], libs) if rows else None


def _store_art(album: dict, digest: str, src: str | None = None, mtime: float = 0.0) -> None:
    """Write a cover where it belongs: albums, or set_discs for a disc inside a set. `src` None: only the cover."""
    table, col, arg = ("set_discs", "disc_key", album["disc_key"]) if "disc_key" in album else ("albums", "id", album["id"])
    with database.lock():
        c = database.conn()
        # SQL is safe here: the table and column are the constants above
        was = c.execute(f"SELECT art_hash FROM {table} WHERE {col}=?", (arg,)).fetchone()  # nosec B608
        if src is None:
            c.execute(f"UPDATE {table} SET art_hash=? WHERE {col}=?", (digest, arg))  # nosec B608
        else:
            c.execute(f"UPDATE {table} SET art_hash=?, art_src=?, art_src_mtime=? WHERE {col}=?", (digest, src, mtime, arg))  # nosec B608
        c.commit()
    if was and was[0] != digest:
        cover_changed()


def set_covers() -> None:
    """The cover of each set the owner made: the one picked for it, else its cover disc's, else its first disc's with one."""
    from server import albumsets

    chosen = covers.chosen_digests()
    of_disc: dict[str, list[tuple[str, str]]] = {}
    for r in database.query("SELECT album_key, disc_key, art_hash FROM set_discs ORDER BY position"):
        of_disc.setdefault(r["album_key"], []).append((r["disc_key"], r["art_hash"]))
    wanted = {albumsets.set_key(r["id"]): r["cover"] for r in database.query("SELECT id, cover FROM u.album_sets WHERE ungrouped = 0")}
    for a in database.query("SELECT id, key, art_hash FROM albums WHERE key IN (SELECT album_key FROM set_discs)"):
        discs = of_disc.get(a["key"], [])
        digest = next((h for k, h in discs if k == wanted.get(a["key"]) and h), "") or next((h for _, h in discs if h), "")
        if a["key"] in chosen:
            picked, auto = chosen[a["key"]]
            if auto and digest:
                covers.forget_auto(a["key"])  # a disc has a cover now
            else:
                digest = picked
        if digest != a["art_hash"]:
            _store_art(a, digest)


def refresh_art(libs: list, progress: bool = True, folders: set[str] | None = None) -> int:
    """(Re)make thumbnails for albums whose art source is new or changed (only the albums with tracks in `folders`)."""
    columns = "folder, art_hash, art_src, art_src_mtime"
    albums = database.query(f"SELECT id, key, {columns} FROM albums WHERE key NOT IN (SELECT album_key FROM set_discs)")  # nosec B608 - a constant
    inside = database.query(f"SELECT disc_key, disc_key AS key, {columns} FROM set_discs")  # nosec B608 - the discs of sets keep theirs
    if folders is not None:
        ids = album_ids_in(folders)
        albums = [a for a in albums if a["id"] in ids]
        rows = database.query("SELECT DISTINCT home_key, folder FROM tracks WHERE home_key IN (SELECT disc_key FROM set_discs)")
        touched = {r["home_key"] for r in rows if r["folder"] in folders}
        inside = [d for d in inside if d["disc_key"] in touched]
    chosen = covers.chosen_digests()  # a cover picked by the owner wins over the files; an automatic pick does not
    todo = []
    for a in albums + inside:
        src = _art_source(libs, a)
        if a["key"] in chosen:
            digest, auto = chosen[a["key"]]
            if a["art_hash"] != digest:
                _store_art(a, digest)
                a["art_hash"] = digest
            if not auto or src is None:
                continue
            a["art_src"] = ""  # the files' picture is tried at each scan: the pick goes when it can be read
        if src is None:
            if a["art_hash"] and _folder_there(a["folder"], libs):
                todo.append((a, None, 0.0))
            continue
        try:
            mtime = src.stat().st_mtime
        except OSError:
            continue
        rel = libraries.virtual_of(src, libs)
        if a["art_src"] == rel and a["art_src_mtime"] == mtime:
            continue  # unchanged source; also covers sources ffmpeg could not decode (no retry until the file changes)
        todo.append((a, src, mtime))

    if progress:
        _set(total=len(todo), done=0)

    def work(item):
        a, src, mtime = item
        digest = art.make_thumbnails(src) if src else ""
        return a, digest, (libraries.virtual_of(src, libs) or "") if src else "", mtime

    updated = 0
    with ThreadPoolExecutor(max_workers=max(1, config.SCAN_WORKERS)) as pool:
        for i, (a, digest, rel, mtime) in enumerate(pool.map(work, todo), 1):
            with database.lock():
                if digest:
                    covers.forget_auto(a["key"])  # first: broken off here, the next scan does it again
                picked = covers.chosen(a["key"])  # the owner's, perhaps while the pictures were made
                shown = picked["digest"] if picked else digest
                _store_art(a, shown, rel, mtime)
            updated += not picked or shown != a["art_hash"]  # a pick that stayed is no news for open pages
            if progress:
                _set(done=i)
    set_covers()
    if updated:
        from server import albumsets

        albumsets.forget()  # what it shows of the albums has their covers
    return updated


def refresh_album_art(album_id: int) -> str:
    """Art of one album from its files, now (after its chosen cover is forgotten). Returns the art hash or ''."""
    libs = libraries.roots()
    rows = database.query("SELECT id, folder, key IN (SELECT album_key FROM set_discs) AS is_set FROM albums WHERE id = ?", (album_id,))
    if not rows:
        return ""
    if rows[0]["is_set"]:  # a set has no files of its own: its discs' cover
        set_covers()
        return database.query("SELECT art_hash FROM albums WHERE id = ?", (album_id,))[0]["art_hash"]
    src = _art_source(libs, rows[0])
    digest = art.make_thumbnails(src) if src else ""
    try:
        mtime = src.stat().st_mtime if src else 0.0
    except OSError:
        mtime = 0.0
    _store_art(rows[0], digest, (libraries.virtual_of(src, libs) or "") if src else "", mtime)
    return digest


def request_scan():
    """Ask the background thread for a scan now (no-op if one is running)."""
    _trigger.set()


# ── new music while it is being copied ──

HOLD_MOST = 3600.0  # s: how long the known files of a folder wait for one that is still being written, or cannot be read
FILE_QUIET = 10.0  # a file written less than this long ago is still being copied
FOLDER_QUIET = 30.0  # a folder where nothing arrived for this long: its copy is over, the album complete
SCAN_RETRY = 60.0  # a full scan that failed (no music folder) is tried again after this long
RECHECK_SECONDS = 10.0  # a folder still arriving is looked at this often (longer when a look is slow)
CHECK_CHOICES = (0, 1, 5, 15, 60)  # minutes between folder checks offered in Settings (0: off)

_watch_lock = threading.Lock()
_held: dict[str, float] = {}  # a folder with such files -> since when its others wait for them
_seen: dict[str, tuple[float, int]] = {}  # a new or changed file not read yet -> its (mtime, size) at the last look
_lost: dict[str, float] = {}  # a file that could not be read, though the fault is not in it -> since when
_arriving: dict[str, float] = {}  # a folder new music is coming into -> when something last arrived
_dirs: dict[str, float] = {}  # every folder (virtual, "." for the primary one) -> its date at the last look
_last_arriving: frozenset = frozenset()


def _virtual_dir(r, rel: str) -> str:
    """A folder of root `r` (relative, "." for the root) as tracks.folder writes it."""
    if rel in ("", "."):
        return r.prefix.rstrip("/") or "."
    return r.virtual(rel)


def _join(folder: str, name: str) -> str:
    if folder == "." and name.startswith("@"):
        return f"@/{name}"  # of the primary folder (libraries.Root.virtual)
    return name if folder == "." else f"{folder}/{name}"


def _root_of(folder: str, libs: list):
    parts = libraries.split(folder if folder != "." else "", libs)
    return parts[0] if parts else None


def _holds_something(root: Path) -> bool:
    """A music folder that answers and has something in it (an empty one is a mount point without its share)."""
    try:
        with os.scandir(root) as it:
            return any(e.name not in config.SKIP_DIRS and not libraries.hidden(e.name) for e in it)
    except OSError:
        return False


def _queued_ids() -> set[int]:
    from server import player

    return player.queued_ids()


def _folder_there(folder: str, libs: list) -> bool:
    """It can be looked into now: a share that is away says nothing about what is in it."""
    place = libraries.real(folder, libs)
    return place is not None and _holds_something(place)


MANY_TRACKS, MANY_SHARE = 50, 0.1  # more tracks than this, and than this part of the library, gone at once: not believed at once
_doubt: dict = {}  # the tracks a full scan found gone, and when: {"paths", "at"}


def _sure_gone(removed: list[str], quiet: bool) -> tuple[list[str], int]:
    """(the tracks that leave the library, how many wait). A large part of the library gone at once is more often a share
    going away than files deleted: two full scans, SCAN_RETRY apart, must agree. The folder check leaves it to them."""
    global _doubt
    if len(removed) <= MANY_TRACKS or len(removed) <= MANY_SHARE * database.counts()["tracks"]:
        if not quiet:
            _doubt = {}
        return removed, 0
    if quiet:
        request_scan()
        return [], len(removed)
    now = time.time()
    if _doubt and now - _doubt["at"] >= SCAN_RETRY * 0.9:
        sure = [p for p in removed if p in _doubt["paths"]]
        _doubt = {}
        return sure, len(removed) - len(sure)
    if not _doubt:
        _doubt = {"paths": set(removed), "at": now}
    return [], len(removed)


CUE_TRIES = 3  # a track that seems damaged is not read at every scan for a cue sheet that came
_cue_tries: Counter = Counter()  # (track, the sheets it was read again for): how often, since the start


def _note_cue(cues: dict[str, str] | None, folder: str, name: str, path: Path) -> None:
    """The folder's cue sheets, as each of its tracks remembers them: names, dates and sizes."""
    if cues is None or not libraries.readable(name):
        return
    with contextlib.suppress(OSError):  # gone, or not to be read now: as if there were none
        st = path.stat()
        if stat.S_ISREG(st.st_mode):
            cues[folder] = json.dumps(sorted([*json.loads(cues.get(folder, "[]")), [name, st.st_mtime, st.st_size]]))


def _other_cue(libs: list, rows: list, cues: dict[str, str], cue_cache: dict) -> list[str]:
    """Of these tracks, read with other cue sheets than those in their folder now, or with none, the ones to be read again. With none before,
    only those the sheets know more about: a library full of them is not read anew. A sheet that cannot be read, or has no names, changes nothing."""
    if not rows:
        return []
    marks = ", ".join(("title", "artist", "album", "album_artist", "year"))
    names = {r["path"]: r for r in database.query(f"SELECT path, {marks} FROM tracks WHERE cue = ''")} if any(not r["cue"] for r in rows) else {}  # nosec B608 - constants
    again, known = [], []
    for r in rows:
        path = libraries.real(r["path"], libs)
        if path is None:
            continue
        if path.parent not in cue_cache:
            cue_cache[path.parent] = _read_cue(path.parent)
        cue, whole = cue_cache[path.parent]
        if not whole or _cue_tries[r["path"], cues[r["folder"]]] >= CUE_TRIES:
            continue
        if r["cue"] or (r["path"] in names and tags.cue_knows_more(path, names[r["path"]], cue)):
            if not os.access(path, os.R_OK):
                continue  # no try: later, when it can be opened
            again.append(r["path"])
            _cue_tries[r["path"], cues[r["folder"]]] += 1
        else:
            known.append((cues[r["folder"]], r["path"]))
    if known:
        with database.lock():
            c = database.conn()
            c.executemany("UPDATE tracks SET cue = ? WHERE path = ?", known)
            c.commit()
    return again


def _list_folders(libs: list, missing: list, folders: set[str], unread: set[str], cues: dict[str, str] | None = None) -> dict[str, tuple[float, int]]:
    """The audio files directly in each folder (a folder gone: none). A folder of an unmounted music folder is skipped;
    one that cannot be read, though nothing says it is gone, goes to `unread`."""
    found: dict[str, tuple[float, int]] = {}
    for vf in folders:
        r = _root_of(vf, libs)
        if r is None or r in missing:
            continue
        real = libraries.real(vf, libs)
        try:
            with os.scandir(real) as it:
                for e in it:
                    if tags.is_cue(e.name):
                        _note_cue(cues, vf, e.name, Path(e.path))
                    if libraries.hidden(e.name) or Path(e.name).suffix.lower() not in config.AUDIO_EXTENSIONS or not e.is_file():
                        continue
                    if not libraries.readable(e.name):
                        continue
                    try:
                        st = e.stat()
                    except OSError as err:
                        if not _is_gone(err):
                            unread.add(_join(vf, e.name))
                        continue
                    found[_join(vf, e.name)] = (st.st_mtime, st.st_size)
        except OSError as err:
            if not _is_gone(err):
                unread.add(vf)
            continue  # gone: its tracks leave
    return found


def _still_lost(lost: set[str], over: Callable[[str], bool]) -> set[str]:
    """The files that could not be read for less than HOLD_MOST: those are tried by each folder check, and their folders wait for them.
    One that nobody may read is left to the full scans after that. `over`: what became of one that could not be read before."""
    now = time.time()
    with _watch_lock:
        for p in [p for p in _lost if over(p)]:
            del _lost[p]
        for p in lost:
            _lost.setdefault(p, now)
        return {p for p, since in _lost.items() if now - since < HOLD_MOST}


def _look_again(unread: set[str], lost: set[str], away: set[str]) -> None:
    """The next folder check looks once more at what this look could not read, though the folders' dates stay the same."""
    folders = unread | {Path(p).parent.as_posix() for p in unread | lost} | away
    with _watch_lock:
        _dirs.update(dict.fromkeys(folders & set(_dirs), -1.0))


def _settle(changed: list[str], found: dict, removed: list[str], folders: set[str] | None) -> list[str]:
    """The new or changed files whose copy is done; the others wait, their folders marked arriving. `folders`: the
    folders this look covered (None: all of them)."""
    now = time.time()
    ready = []
    with _watch_lock:
        news = set(changed)
        for p in [p for p in _seen if p not in news and (folders is None or Path(p).parent.as_posix() in folders)]:
            del _seen[p]  # gone before it was read, or again just what the library knows (written over with itself, its date kept)
        for p in changed:
            sig = found[p]
            prev = _seen.get(p)
            folder = Path(p).parent.as_posix()
            age = now - sig[0]
            # a date in the future (a wrong clock) says nothing: such a file is done once a look finds it unchanged
            if (age < FILE_QUIET and not (age < 0 and prev == sig)) or (prev is not None and prev != sig):
                _seen[p] = sig  # still being written (or it changed since the last look)
                _arriving[folder] = now
                continue
            _seen.pop(p, None)
            if prev is not None:
                _arriving[folder] = now  # it was being copied: its folder is still arriving
            ready.append(p)
        for p in removed:
            folder = Path(p).parent.as_posix()
            if folder in _arriving:
                _arriving[folder] = now
    return ready


def _unread_folders() -> set[str]:
    """Folders with a file whose copy is not done. Not for longer than HOLD_MOST: a recording that never ends does not hold up the rest."""
    now = time.time()
    with _watch_lock:
        folders = {Path(p).parent.as_posix() for p in _seen}
        for f in [f for f in _held if f not in folders]:
            del _held[f]
        return {f for f in folders if now - _held.setdefault(f, now) < HOLD_MOST}


def arriving_folders() -> set[str]:
    with _watch_lock:
        return set(_arriving) | {Path(p).parent.as_posix() for p in _seen}


def album_ids_in(folders: set[str]) -> set[int]:
    """Albums with tracks in these folders (or whose folder it is)."""
    if not folders:
        return set()
    fl = sorted(folders)
    marks = ",".join("?" * len(fl))
    # SQL is safe: placeholders only
    rows = database.query(f"SELECT DISTINCT album_id FROM tracks WHERE folder IN ({marks}) UNION SELECT id FROM albums WHERE folder IN ({marks})", (*fl, *fl))  # nosec B608
    return {r["album_id"] for r in rows if r["album_id"] is not None}


def arriving_album_ids() -> set[int]:
    """Albums still being copied: shown as arriving, left alone by the album info, loudness and duplicate checks."""
    return album_ids_in(arriving_folders())


def _finished(now: float) -> list[str]:
    """Folders where nothing arrived for FOLDER_QUIET and nothing waits: their copy is over."""
    with _watch_lock:
        waiting = {Path(p).parent.as_posix() for p in _seen}
        done = [f for f, t in _arriving.items() if now - t >= FOLDER_QUIET and f not in waiting]
        for f in done:
            del _arriving[f]
    return done


def _is_music_dir(e: os.DirEntry) -> bool:
    return e.is_dir(follow_symlinks=False) and e.name not in config.SKIP_DIRS and not libraries.hidden(e.name) and libraries.readable(e.name)


def _folder_dates(libs: list) -> dict[str, float]:
    """Every folder's date (folders only: no file is looked at), as the full scan records them."""
    out: dict[str, float] = {}
    for r in libs:
        if not r.path.is_dir():
            continue
        stack = [r.path]
        while stack:
            d = stack.pop()
            try:
                out[_virtual_dir(r, d.relative_to(r.path).as_posix())] = d.stat().st_mtime
                with os.scandir(d) as it:
                    stack.extend(Path(e.path) for e in it if _is_music_dir(e))
            except OSError:
                continue
    return out


def _changed_folders(libs: list) -> set[str]:
    """The folder check: folders new, gone, or with another date (a file added, removed or renamed in them)."""
    now_dates = _folder_dates(libs)
    with _watch_lock:
        before = dict(_dirs)
        _dirs.clear()
        _dirs.update(now_dates)
    if not before:
        return set()  # no earlier look to compare with (the full scan at startup records one)
    unavailable = {_virtual_dir(r, ".") for r in libs if not r.path.is_dir()}
    gone = {f for f in before if f not in now_dates and not any(f == u or f.startswith(f"{u}/") for u in unavailable)}
    return {f for f, m in now_dates.items() if before.get(f) != m} | gone


def _around_arrivals(libs: list) -> set[str]:
    """The folders to look at again while music arrives: the arriving ones, and folders new beside or under them
    (the next disc, the next album of a copy of several)."""
    folders = arriving_folders()
    look = set(folders)
    parents = {f if "/" not in f and (f == "." or f.startswith("@")) else (f.rpartition("/")[0] or ".") for f in folders}
    with _watch_lock:
        known = set(_dirs)
    for f in folders | parents:
        r = _root_of(f, libs)
        real = libraries.real(f, libs) if r is not None else None
        if real is None:
            continue
        try:
            subs = [Path(e.path) for e in os.scandir(real) if _is_music_dir(e)]
        except OSError:
            continue
        for sub in subs:
            v = _virtual_dir(r, sub.relative_to(r.path).as_posix())
            if v in known:
                continue
            for d in [
                sub,
                *(
                    p
                    for p in sub.rglob("*")
                    if p.is_dir() and not any(x in config.SKIP_DIRS or libraries.hidden(x) or not libraries.readable(x) for x in p.relative_to(sub).parts)
                ),
            ]:
                vd = _virtual_dir(r, d.relative_to(r.path).as_posix())
                look.add(vd)
                try:
                    date = d.stat().st_mtime  # before the lock: a share that hangs would hold up who asks what arrives
                except OSError:
                    continue
                with _watch_lock:
                    _dirs[vd] = date
    return look


def check_minutes() -> int:
    """Minutes between folder checks: Settings, else SCAN_CHECK_MIN (0: off)."""
    from server import renderers

    v = renderers.load_settings().get("scan_check_min")
    return v if isinstance(v, int) and v in CHECK_CHOICES else config.SCAN_CHECK_MIN


def set_check_minutes(minutes: int) -> int:
    """From Settings; the background loop takes it at its next wake (30 s at most)."""
    from server import renderers

    if minutes not in CHECK_CHOICES:
        raise ValueError(f"minutes must be one of {', '.join(map(str, CHECK_CHOICES))}")
    renderers.save_settings(scan_check_min=minutes)
    return minutes


def _arrivals_changed() -> None:
    """Albums that started or finished arriving: the browser reloads its album list (the mark), as after a regroup."""
    global _last_arriving
    now = frozenset(arriving_album_ids())
    if now != _last_arriving:
        _last_arriving = now
        albums_changed()


def _albums_complete() -> None:
    """A copy is over: the slow work for its album (album info now; loudness and duplicates skip arriving albums)."""
    from server import metadata

    metadata.request_pass()
    loudness.wake()


def watch_step(libs: list, check: bool) -> float:
    """One look of the background loop: the folders arriving (and, when `check`, every folder's date); returns how
    long it took."""
    began = time.time()
    folders = _around_arrivals(libs)
    if check:
        folders |= _changed_folders(libs)
        with _watch_lock:
            folders |= {f for f in (Path(p).parent.as_posix() for p in _tried_again()) if f in _dirs}
    complete = 0
    if folders:
        try:
            changes = scan(settle=True, folders=folders)
        except BaseException:
            with _watch_lock:
                _dirs.update(dict.fromkeys(folders, -1.0))  # not read: the next check finds them changed again
            raise
        if changes.get("probed") or changes.get("removed"):
            print(f"  new music: {changes}")
        complete = changes.get("complete", 0)
    if _finished(time.time()) or complete:  # a copy over, seen arriving or found already done
        _albums_complete()
    _arrivals_changed()
    return time.time() - began


def start_background(interval_min: int | None = None):
    """Scan at startup, then every interval (and whenever request_scan() is called); between scans, the folder check
    every few minutes, and the folders new music is arriving in every RECHECK_SECONDS."""
    interval = (config.SCAN_INTERVAL_MIN if interval_min is None else interval_min) * 60

    def loop():
        next_full = 0.0
        last_check = time.time()
        check_took = 0.0
        next_look = 0.0
        failed = ""
        while True:
            now = time.time()
            if _trigger.is_set() or now >= next_full:
                _trigger.clear()
                wait = interval or float("inf")
                try:
                    changes = scan(settle=True)
                    print(f"  library scan: {changes}")
                    failed = ""
                    if changes.get("unsure"):
                        wait = min(wait, SCAN_RETRY)
                except Exception as e:  # noqa: BLE001
                    if str(e) != failed:  # said once, not at every try
                        failed = str(e)
                        print(f"  library scan failed, tried again every {SCAN_RETRY:.0f} s: {e}")
                    wait = min(wait, SCAN_RETRY)  # the music folder is not mounted yet: soon after it is
                now = time.time()
                next_full = now + wait
                last_check = now
                next_look = now + RECHECK_SECONDS
                _arrivals_changed()
                continue
            minutes = check_minutes()
            next_check = last_check + max(minutes * 60, check_took * 5)  # a slow look (a network share) waits longer
            check = bool(minutes) and now >= next_check
            if check or (arriving_folders() and now >= next_look):
                try:
                    took = watch_step(libraries.roots(), check)
                except Exception as e:  # noqa: BLE001 - keep the loop alive
                    print(f"  new music check failed: {e}")
                    took = 0.0
                now = time.time()
                if check:
                    last_check, check_took = now, took
                next_look = now + max(RECHECK_SECONDS, 5 * took)
                continue
            waits = [next_full - now, 30.0]  # 30 s at most: a period changed in Settings applies soon
            if minutes:
                waits.append(next_check - now)
            if arriving_folders():
                waits.append(next_look - now)
            _trigger.wait(timeout=max(0.5, min(waits)))

    threading.Thread(target=loop, name="scanner", daemon=True).start()
