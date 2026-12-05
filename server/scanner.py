"""
wax-player: library scanner
Walks every music folder (server/libraries.py), probes new or changed files (by mtime and size) with ffprobe in a thread pool, drops deleted files,
then regroups albums and refreshes cover art. Albums are grouped by folder and album title.
"""

from __future__ import annotations

import os
import re
import threading
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from server import art, config, covers, database, libraries, tags

_state_lock = threading.Lock()
_state: dict = {"running": False, "phase": "idle", "total": 0, "done": 0, "started_at": 0, "finished_at": 0, "error": "", "changes": {}}
_trigger = threading.Event()


def state() -> dict:
    with _state_lock:
        return dict(_state)


def _set(**kw):
    with _state_lock:
        _state.update(kw)


def walk(root: Path) -> dict[str, tuple[float, int]]:
    """Relative path -> (mtime, size) for every audio file under root."""
    found: dict[str, tuple[float, int]] = {}
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in config.SKIP_DIRS and not d.startswith("."))
        for name in filenames:
            if name.startswith(".") or Path(name).suffix.lower() not in config.AUDIO_EXTENSIONS:
                continue
            full = Path(dirpath) / name
            try:
                st = full.stat()
            except OSError:
                continue
            found[full.relative_to(root).as_posix()] = (st.st_mtime, st.st_size)
    return found


def _format_label(t: dict) -> str:
    codec = {"pcm_s16le": "WAV", "pcm_s24le": "WAV", "pcm_s16be": "AIFF", "pcm_s24be": "AIFF", "mp3": "MP3", "flac": "FLAC"}.get(t["codec"])
    codec = codec or (t["codec"].split("_")[0].upper() if t["codec"] else "")
    if codec == "MP3" or not t["sample_rate"]:
        return codec
    khz = f"{t['sample_rate'] / 1000:g}"
    return f"{codec} {t['bits']}/{khz}" if t["bits"] else f"{codec} {khz}"


def _probe_one(libs: list, vpath: str, cue_cache: dict, cue_lock: threading.Lock) -> dict | None:
    path = libraries.real(vpath, libs)
    if path is None:
        return None
    data = tags.probe(path)
    if data is None:
        return None
    t = tags.parse_probe(data)
    with cue_lock:
        cue = cue_cache.get(path.parent)
    if cue is None:
        cue = tags.read_cue(path.parent)
        with cue_lock:
            cue_cache[path.parent] = cue
    return tags.fill_fallbacks(path, t, cue)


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


def scan(root: Path | None = None) -> dict:
    """Run one scan synchronously over every music folder (or only `root`); returns the change counts."""
    libs = libraries.single(root) if root else libraries.roots()
    _set(running=True, phase="walking", total=0, done=0, started_at=time.time(), error="")
    try:
        found: dict[str, tuple[float, int]] = {}
        missing = [r for r in libs if not r.path.is_dir()]
        if len(missing) == len(libs):
            raise FileNotFoundError(f"music folder not found: {', '.join(str(r.path) for r in missing)}")
        for r in libs:
            if r not in missing:
                found.update({r.prefix + rel: sig for rel, sig in walk(r.path).items()})
        known = {r["path"]: (r["mtime"], r["size"]) for r in database.query("SELECT path, mtime, size FROM tracks")}
        changed = [rel for rel, sig in found.items() if known.get(rel) != sig]

        def unavailable(vpath: str) -> bool:
            # a folder that is not mounted right now keeps its tracks (an unplugged share must not empty the library)
            return any((vpath.startswith(r.prefix) if r.name else not vpath.startswith("@")) for r in missing)

        # gone files leave the library; so do files of a folder taken out of the settings
        removed = [rel for rel in known if rel not in found and not unavailable(rel)]
        _set(phase="reading tags", total=len(changed), done=0)

        cue_cache: dict = {}
        cue_lock = threading.Lock()
        pending: list[tuple] = []

        def flush():
            with database.lock():
                c = database.conn()
                c.executemany(
                    # SQL is safe here: column names come from the TRACK_FIELDS constant, values are bound parameters
                    f"INSERT INTO tracks (path, folder, mtime, size, {', '.join(TRACK_FIELDS)}) VALUES ({', '.join('?' * (4 + len(TRACK_FIELDS)))})"  # nosec B608
                    f" ON CONFLICT(path) DO UPDATE SET folder=excluded.folder, mtime=excluded.mtime, size=excluded.size, "
                    + ", ".join(f"{f}=excluded.{f}" for f in TRACK_FIELDS),
                    pending,
                )
                c.commit()
            pending.clear()

        with ThreadPoolExecutor(max_workers=max(1, config.SCAN_WORKERS)) as pool:
            futures = {rel: pool.submit(_probe_one, libs, rel, cue_cache, cue_lock) for rel in changed}
            for i, (rel, fut) in enumerate(futures.items(), 1):
                t = fut.result()
                if t is not None:
                    mtime, size = found[rel]
                    folder = Path(rel).parent.as_posix()
                    pending.append((rel, folder, mtime, size, *[int(t[f]) if f == "has_art" else t[f] for f in TRACK_FIELDS]))
                if len(pending) >= 200:
                    flush()
                if i % 1000 == 0:  # show albums and covers while a long first scan is still running
                    flush()
                    rebuild_albums()
                    refresh_art(libs, progress=False)
                _set(done=i)
        flush()

        if removed:
            with database.lock():
                c = database.conn()
                c.executemany("DELETE FROM tracks WHERE path = ?", [(r,) for r in removed])
                c.commit()

        _set(phase="grouping albums")
        if changed or removed or not database.counts()["albums"]:
            albums = rebuild_albums()
            database.rebuild_search_index()  # the hourly rescan of an unchanged library skips both
        else:
            albums = database.counts()["albums"]
        _set(phase="cover art")
        arts = refresh_art(libs)
        changes = {"files": len(found), "probed": len(changed), "removed": len(removed), "albums": albums, "art_updated": arts}
        warning = f"not available, kept as is: {', '.join(str(r.path) for r in missing)}" if missing else ""
        _set(running=False, phase="idle", finished_at=time.time(), changes=changes, error=warning)
        from server import metadata

        metadata.request_pass()  # album editorial for new albums, in the background
        return changes
    except Exception as e:  # noqa: BLE001 - report scan errors in the status, keep the server up
        _set(running=False, phase="error", finished_at=time.time(), error=str(e))
        raise


DISC_FOLDER = re.compile(r"(cd|disc|disk|disque)\s*[-_.]?\s*(\d+)(\b.*)?", re.IGNORECASE)


def album_folder(folder: str) -> tuple[str, int]:
    """'Artist - Album/CD2' -> ('Artist - Album', 2): disc subfolders belong to one album."""
    parent, _, last = folder.rpartition("/")
    m = DISC_FOLDER.fullmatch(last)
    if parent and m:
        return parent, int(m.group(2))
    return folder, 0


def _most_common(values: list[str]) -> str:
    values = [v for v in values if v]
    return Counter(values).most_common(1)[0][0] if values else ""


def rebuild_albums() -> int:
    """Group tracks by (folder, album title) into albums, keeping album ids stable."""
    with database.lock():
        c = database.conn()
        rows = [dict(r) for r in c.execute("SELECT * FROM tracks ORDER BY folder, disc_no, track_no, path")]
        groups: dict[str, list[dict]] = {}
        for t in rows:
            folder, disc = album_folder(t["folder"])
            t["disc_no"] = t["disc_no"] or disc
            t["album_folder"] = folder
            groups.setdefault(f"{folder}\x1f{t['album'].casefold()}", []).append(t)
        existing = {r["key"]: r["id"] for r in c.execute("SELECT id, key FROM albums")}
        for key, tracks in groups.items():
            tracks.sort(key=lambda t: (t["disc_no"], t["track_no"], t["path"]))
            artists = {t["artist"] for t in tracks if t["artist"]}
            artist = _most_common([t["album_artist"] for t in tracks]) or (artists.pop() if len(artists) == 1 else "Various Artists")
            formats = {_format_label(t) for t in tracks}
            values = {
                "title": tracks[0]["album"],
                "artist": artist,
                "year": max(t["year"] for t in tracks),
                "genre": _most_common([t["genre"] for t in tracks]),
                "folder": tracks[0]["album_folder"],
                "track_count": len(tracks),
                "duration": sum(t["duration"] for t in tracks),
                "format": formats.pop() if len(formats) == 1 else "Mixed",
                "added_at": max(t["mtime"] for t in tracks),
            }
            if key in existing:
                # SQL is safe here: column names are the fixed keys of `values` built above, values are bound parameters
                c.execute(f"UPDATE albums SET {', '.join(f'{k}=?' for k in values)} WHERE id=?", (*values.values(), existing[key]))  # nosec B608
                album_id = existing[key]
            else:
                sql = f"INSERT INTO albums (key, {', '.join(values)}) VALUES (?, {', '.join('?' * len(values))})"  # nosec B608
                cur = c.execute(sql, (key, *values.values()))
                album_id = cur.lastrowid
            c.executemany("UPDATE tracks SET album_id=?, disc_no=? WHERE id=?", [(album_id, t["disc_no"], t["id"]) for t in tracks])
        gone = [(k,) for k in existing if k not in groups]
        c.executemany("DELETE FROM albums WHERE key=?", gone)
        c.commit()
        return len(groups)


def _art_source(libs: list, album: dict) -> Path | None:
    folder = libraries.real(album["folder"], libs)
    if folder is None:
        return None
    img = art.find_folder_image(folder)
    if img:
        return img
    # disc subfolders (CD1/...) may hold the image instead of the album folder
    for (sub,) in {(r["folder"],) for r in database.query("SELECT DISTINCT folder FROM tracks WHERE album_id=?", (album["id"],))}:
        sub_dir = libraries.real(sub, libs)
        if sub != album["folder"] and sub_dir and (img := art.find_folder_image(sub_dir)):
            return img
    rows = database.query("SELECT path FROM tracks WHERE album_id=? AND has_art=1 ORDER BY disc_no, track_no LIMIT 1", (album["id"],))
    return libraries.real(rows[0]["path"], libs) if rows else None


def refresh_art(libs: list, progress: bool = True) -> int:
    """(Re)make thumbnails for albums whose art source is new or changed."""
    albums = database.query("SELECT id, key, folder, art_hash, art_src, art_src_mtime FROM albums")
    chosen = covers.chosen_digests()  # a cover picked by the owner wins over the files; an automatic pick does not
    todo = []
    for a in albums:
        src = _art_source(libs, a)
        if a["key"] in chosen:
            digest, auto = chosen[a["key"]]
            if auto and src is not None:
                covers.forget_auto(a["key"])
                a["art_src"] = ""  # make the files' art again below
            else:
                if a["art_hash"] != digest:
                    with database.lock():
                        c = database.conn()
                        c.execute("UPDATE albums SET art_hash=? WHERE id=?", (digest, a["id"]))
                        c.commit()
                continue
        if src is None:
            if a["art_hash"]:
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
        return a["id"], digest, (libraries.virtual_of(src, libs) or "") if src else "", mtime

    updated = 0
    with ThreadPoolExecutor(max_workers=max(1, config.SCAN_WORKERS)) as pool:
        for i, (album_id, digest, rel, mtime) in enumerate(pool.map(work, todo), 1):
            with database.lock():
                c = database.conn()
                c.execute("UPDATE albums SET art_hash=?, art_src=?, art_src_mtime=? WHERE id=?", (digest, rel, mtime, album_id))
                c.commit()
            updated += 1
            if progress:
                _set(done=i)
    return updated


def refresh_album_art(album_id: int) -> str:
    """Art of one album from its files, now (after its chosen cover is forgotten). Returns the art hash or ''."""
    libs = libraries.roots()
    rows = database.query("SELECT id, folder FROM albums WHERE id = ?", (album_id,))
    if not rows:
        return ""
    src = _art_source(libs, rows[0])
    digest = art.make_thumbnails(src) if src else ""
    try:
        mtime = src.stat().st_mtime if src else 0.0
    except OSError:
        mtime = 0.0
    rel = (libraries.virtual_of(src, libs) or "") if src else ""
    with database.lock():
        c = database.conn()
        c.execute("UPDATE albums SET art_hash=?, art_src=?, art_src_mtime=? WHERE id=?", (digest, rel, mtime, album_id))
        c.commit()
    return digest


def request_scan():
    """Ask the background thread for a scan now (no-op if one is running)."""
    _trigger.set()


def start_background(interval_min: int | None = None):
    """Scan at startup, then every interval (and whenever request_scan() is called)."""
    interval = (config.SCAN_INTERVAL_MIN if interval_min is None else interval_min) * 60

    def loop():
        while True:
            try:
                changes = scan()
                print(f"  library scan: {changes}")
            except Exception as e:  # noqa: BLE001
                print(f"  library scan failed: {e}")
            _trigger.wait(timeout=interval or None)
            _trigger.clear()

    threading.Thread(target=loop, name="scanner", daemon=True).start()
