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

from server import art, config, covers, database, libraries, tags, userdata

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
        if changed or removed or not database.counts()["albums"] or _grouping_version() != GROUPING_VERSION:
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
# a disc marker at the end of a folder name or album title: "Live in London Disc 2", "Their Law (CD1)",
# "We Are Skint [Disc 1]", "Alive - CD2", "Logical Progression (2 of 2)". "Vol. 4" is a release of its own, not a disc.
DISC_SUFFIX = re.compile(
    r"[\s\-_,.]*[(\[]?\s*(?<![a-z])(?:cd|disc|disk|disque)\s*[-_.#]?\s*(\d{1,2})(?:\s*(?:of|/)\s*\d{1,2})?\s*[)\]]?\s*$"
    r"|\s*[(\[]\s*(\d{1,2})\s*(?:of|/)\s*\d{1,2}\s*[)\]]\s*$",
    re.IGNORECASE,
)


def strip_disc(name: str) -> tuple[str, int]:
    """'Their Law (CD1)' -> ('Their Law', 1); a name without a disc marker is returned as is, with 0."""
    m = DISC_SUFFIX.search(name)
    if not m or m.start() == 0:
        return name, 0
    return name[: m.start()].rstrip(" -_,([") or name, int(m.group(1) or m.group(2))


def album_folder(folder: str) -> tuple[str, int]:
    """'Artist - Album/CD2' -> ('Artist - Album', 2): disc subfolders belong to one album."""
    parent, _, last = folder.rpartition("/")
    m = DISC_FOLDER.fullmatch(last)
    if parent and m:
        return parent, int(m.group(2))
    return folder, 0


DISC_IN_NAME = re.compile(r"(?<![a-z0-9])(?:cd|disc|disk|disque)\s*[-_.#]?\s*(\d{1,2})(?!\d)", re.IGNORECASE)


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


GROUPING_VERSION = 4  # bump when the way tracks are grouped into albums changes: the next scan regroups everything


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


def disc_set_title(title: str) -> str:
    """The album title of one disc without its disc marking: "Disc 1 - Drukqs", "Drukqs - CD1", "Drukqs (1)" -> "Drukqs"."""
    t = DISC_PREFIX.sub("", strip_disc(title)[0]).strip()
    t = NUMBER_SUFFIX.sub("", t).strip()
    return t or title


def _disc_folder_titles(rows: list[dict]) -> dict[str, str]:
    """Folders whose disc subfolders (CD1/, CD 2/, Disc 3/, Disk4/, "CD5 Name/") are one album: every disc's title,
    without its disc marking, punctuation and case, is the same (an untitled disc joins them). Folder -> the album's
    title (the one of the first disc). Discs with titles of their own (a box of albums, "Parallel" and "871") stay apart."""
    discs: dict[str, dict[int, list[str]]] = {}
    for t in rows:
        unit, disc = album_folder(t["folder"])
        if disc:
            discs.setdefault(unit, {}).setdefault(disc, []).append(disc_set_title(t["album"]))
    out: dict[str, str] = {}
    for unit, by_disc in discs.items():
        if len(by_disc) < 2:
            continue
        titled = {d: [v for v in vs if _loose(v) not in _UNTITLED] for d, vs in by_disc.items()}
        keys = {_loose(v) for vs in titled.values() for v in vs}
        if len(keys) != 1:
            continue  # titles of their own (or no title at all): leave the discs as they are
        first = next(vs for _, vs in sorted(titled.items()) if vs)
        out[unit] = _most_common(first)
    return out


_grouped = 0  # albums regrouped since the server started: the browser reloads its album list when this changes


def grouping_count() -> int:
    return _grouped


def rebuild_albums() -> int:
    """Group tracks into albums, keeping album ids stable: by folder and album title, discs of one release together
    (disc folders, also when their titles differ only by a disc marking or punctuation, disc titles, same-title discs
    side by side, box sets found online)."""
    from server import boxsets

    with database.lock():
        c = database.conn()
        rows = [dict(r) for r in c.execute("SELECT * FROM tracks ORDER BY folder, disc_no, track_no, path")]
        old_keys = dict(c.execute("SELECT t.id, a.key FROM tracks t JOIN albums a ON a.id = t.album_id").fetchall())
        boxes = boxsets.mapping(c)
        side_by_side = _same_title_discs(rows)
        disc_sets = _disc_folder_titles(rows)
        groups: dict[str, list[dict]] = {}
        for t in rows:
            group, title, _, by_parent = album_group(t["folder"], t["album"])
            unit, disc = track_disc(t)
            t["album_folder"] = unit
            t["album_artist"] = strip_disc(t["album_artist"])[0]
            box = boxes.get(f"{unit}\x1f{disc}")
            if box:  # one disc of a box set: the box is the album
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
        existing = {r["key"]: r["id"] for r in c.execute("SELECT id, key FROM albums")}
        moves: dict[str, set[str]] = {}  # album key of an earlier scan -> the keys its tracks have now (merged or split)
        track_keys: dict[str, str] = {}  # track path -> its new album key, for tracks that changed album
        for key, tracks in groups.items():
            if any(t["album_disc"] for t in tracks):
                for t in tracks:
                    t["album_disc"] = t["album_disc"] or 1  # "Xen Cuts" next to "Xen Cuts - CD2": the first disc
            tracks.sort(key=lambda t: (t["album_disc"], t["track_no"], t["path"]))
            for t in tracks:
                old = old_keys.get(t["id"])
                if old and old != key:
                    moves.setdefault(old, set()).add(key)
                    track_keys[t["path"]] = key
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
            c.executemany("UPDATE tracks SET album_id=?, album_disc=? WHERE id=?", [(album_id, t["album_disc"], t["id"]) for t in tracks])
        gone = [(k,) for k in existing if k not in groups]
        c.executemany("DELETE FROM albums WHERE key=?", gone)
        userdata.move_album_keys(c, moves, track_keys, alive=set(groups))
        c.execute(f"PRAGMA main.user_version = {GROUPING_VERSION}")  # a constant, not input
        c.commit()
        global _grouped
        _grouped += 1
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
    rows = database.query("SELECT path FROM tracks WHERE album_id=? AND has_art=1 ORDER BY album_disc, track_no LIMIT 1", (album["id"],))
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
