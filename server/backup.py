"""
wax-player: backups of the owner's own data.

What a backup holds (one zip, a few MB): user.db (likes, tags, plays, the listening history, album loudness, chosen
covers), the covers chosen (their images: only data/art has them), settings.json, the queue of each device and
data/.env; library.db only when asked (a scan rebuilds it). Taken consistently while wax-player runs (SQLite's backup).

Where: a local folder (BACKUP_DIR, data/backups unless Settings says otherwise; on a NAS another share mounted in
Docker), every day at a set time and on demand, the last `keep` kept. Google Drive is another destination
(server/gdrive.py), with its own count: the same zip is made once and sent to each destination that is on, and one
failing does not stop the other.

Before a new version: the first start of another released version than the last one copies the data as that one left it,
before anything opens it (before_new_version), so an update can be undone with its data.

Restore: from the LAN only, the word RESTORE typed. The current data is backed up first ("before restore"), the backup
is unpacked aside and checked, becomes data/restore-pending in one step, and the server starts itself again (the same
command, in the same process: Docker, launchd or a terminal alike); at start it moves the pending files into place before
it opens anything (apply_pending). A start cut in the middle of that is no harm: the next one moves the rest. A backup of
a newer version than this one is refused.
"""

from __future__ import annotations

import contextlib
import errno
import json
import os
import re
import shutil
import sqlite3
import sys
import tempfile
import threading
import time
import zipfile
import zlib
from pathlib import Path

from server import config, database, episodewave, gdrive, profiles, renderers, streamed, versions

PREFIX = "wax-player-backup-"
SAFETY_PREFIX = "wax-player-before-restore-"
UPDATE_PREFIX = "wax-player-before-update-"
NAME = re.compile(r"^wax-player-(?:backup|before-restore|before-update)-\d{8}-\d{6}\.zip$")
KEEP_CHOICES = (5, 10, 30, 90)
# The oldest version that understands the data as this one keeps it: an older one refuses the backup, a later one takes it, also when this version is
# newer than it is, for who goes back. Raise it to the version that is being made when data is kept in another way, or means something else
# (tests/test_backup.py has the shape of user.db, and asks; settings.json and queues/ are data too, and no test holds their shape).
READS_FROM = "27.4.0"
RESTORE_WORD = "RESTORE"
DEFAULTS = {"local_on": True, "dir": "", "keep": 30, "time": "03:30", "include_library": False, "drive_on": False, "drive_keep": 30}
DRIVE_CACHE_S = 60  # the Drive's list, read again after a minute or a change
PENDING = "restore-pending"
UNPACKING = "restore-unpacking"  # a backup being unpacked and checked, not to be applied
LAST_VERSION = "last-version"  # in the data folder: the released version that opened it last

_lock = threading.Lock()  # one backup or restore at a time
_wake = threading.Event()
_running = False


class BackupError(Exception):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


# ── settings ──────────────────────────────────────────────


def settings() -> dict:
    saved = renderers.load_settings().get("backup")
    saved = saved if isinstance(saved, dict) else {}
    out = dict(DEFAULTS)
    if isinstance(saved.get("local_on"), bool):
        out["local_on"] = saved["local_on"]
    if isinstance(saved.get("dir"), str):
        out["dir"] = saved["dir"]
    if saved.get("keep") in KEEP_CHOICES:
        out["keep"] = saved["keep"]
    if isinstance(saved.get("time"), str) and re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", saved["time"]):
        out["time"] = saved["time"]
    if isinstance(saved.get("include_library"), bool):
        out["include_library"] = saved["include_library"]
    if isinstance(saved.get("drive_on"), bool):
        out["drive_on"] = saved["drive_on"]
    if saved.get("drive_keep") in KEEP_CHOICES:
        out["drive_keep"] = saved["drive_keep"]
    return out


def save_settings(**changes) -> dict:
    clean = {}
    if "local_on" in changes:
        clean["local_on"] = bool(changes["local_on"])
    if "keep" in changes:
        if int(changes["keep"]) not in KEEP_CHOICES:
            raise ValueError(f"keep must be one of {', '.join(map(str, KEEP_CHOICES))}")
        clean["keep"] = int(changes["keep"])
    if "time" in changes:
        if not re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", str(changes["time"])):
            raise ValueError("time must be HH:MM")
        clean["time"] = str(changes["time"])
    if "include_library" in changes:
        clean["include_library"] = bool(changes["include_library"])
    if "drive_on" in changes:
        clean["drive_on"] = bool(changes["drive_on"])
    if "drive_keep" in changes:
        if int(changes["drive_keep"]) not in KEEP_CHOICES:
            raise ValueError(f"keep must be one of {', '.join(map(str, KEEP_CHOICES))}")
        clean["drive_keep"] = int(changes["drive_keep"])
    if "dir" in changes:
        d = str(changes["dir"]).strip()
        if d:
            p = Path(d).expanduser()
            if not p.is_absolute():
                raise ValueError("the backup folder must be a full path (/volume1/backup/wax-player, /backups)")
            try:
                p.mkdir(parents=True, exist_ok=True)
            except OSError as e:
                raise ValueError(f"cannot use {p}: {e}") from e
            if not os.access(p, os.W_OK):
                raise ValueError(f"{p} is not writable by Wax Player")
        clean["dir"] = d
    with renderers._lock:
        all_settings = renderers.load_settings()
        before = all_settings.get("backup")
        renderers.save_settings(backup={**(before if isinstance(before, dict) else {}), **clean})
    _wake.set()  # another time: the scheduler looks again
    return settings()


def local_dir() -> Path:
    d = settings()["dir"]
    return Path(d).expanduser() if d else config.BACKUP_DIR


def status() -> dict:
    s = renderers.load_settings().get("backup_status", {})
    return {"running": _running, **(s if isinstance(s, dict) else {})}


def _set_status(**kw) -> None:
    """What Settings shows. Best effort: on a full disk neither a backup nor the server's start may fail over this."""
    try:
        with renderers._lock:
            s = renderers.load_settings().get("backup_status", {})
            renderers.save_settings(backup_status={**(s if isinstance(s, dict) else {}), **kw})
    except OSError as e:
        print(f"  the backup's status could not be saved: {e}", flush=True)


def restore_waits() -> bool:
    """A restore is applied at the next start."""
    return (config.DATA_DIR / PENDING / "manifest.json").is_file()


# ── making a backup ───────────────────────────────────────


def _db_paths() -> tuple[Path, Path]:
    """The library and the user database files the server has open (tests use their own)."""
    rows = database.query("PRAGMA database_list")
    files = {r["name"]: Path(r["file"]) for r in rows if r["file"]}
    return files.get("main", config.DB_FILE), files.get("u", config.USER_DB_FILE)


def _snapshot(src: Path, dst: Path) -> None:
    """A consistent copy of a SQLite file while the server writes to it."""
    s = sqlite3.connect(str(src))
    d = sqlite3.connect(str(dst))
    try:
        s.backup(d)
    finally:
        d.close()
        s.close()


def _chosen_cover_files(user_db: Path) -> list[Path]:
    """The images of covers that were chosen: their only copy is data/art. Also of a picture in the album's folder that is not the one a scan
    takes: it makes that one only."""
    c = sqlite3.connect(str(user_db))
    try:
        rows = c.execute("SELECT DISTINCT digest FROM album_covers WHERE digest != ''").fetchall()
    except sqlite3.Error:
        return []  # a user.db from before covers could be chosen
    finally:
        c.close()
    out = []
    for (digest,) in rows:
        out += sorted(config.ART_DIR.glob(f"{digest}-*.jpg"))
    return out


def make_zip(dest_dir: Path, prefix: str = PREFIX, include_library: bool | None = None, dbs: tuple[Path, Path] | None = None) -> Path:
    """Write one backup zip into dest_dir (atomically: a hidden file renamed at the end). Returns its path.
    dbs: the library and user databases, when the server has not opened them yet."""
    include_library = settings()["include_library"] if include_library is None else include_library
    if dest_dir != config.BACKUP_DIR and dest_dir == local_dir() and not dest_dir.is_dir():
        # made when it was chosen, so its disk or share is away: a folder made in its place would hold backups that nobody finds later
        raise FileNotFoundError(f"the backup folder {dest_dir} is not there: connect its disk or share, or choose the folder again")
    dest_dir.mkdir(parents=True, exist_ok=True)
    with contextlib.suppress(OSError):
        for left in dest_dir.glob(".wax-player-*.zip.part"):  # the server was killed while it wrote
            if NAME.match(left.name[1:-5]) and left.stat().st_mtime < time.time() - 86400:
                left.unlink()
    stamp = time.strftime("%Y%m%d-%H%M%S")
    final = dest_dir / f"{prefix}{stamp}.zip"
    if final.exists():  # two in the same second
        time.sleep(1.1)
        return make_zip(dest_dir, prefix, include_library, dbs)
    library_db, user_db = dbs or _db_paths()
    tmp = dest_dir / f".{final.name}.part"
    try:
        _write_zip(tmp, library_db if include_library else None, user_db)
        _on_disk(tmp)
        tmp.replace(final)
        _on_disk(dest_dir)
    except BaseException:
        tmp.unlink(missing_ok=True)  # half written (a full disk): not left there
        raise
    return final


def _write_zip(tmp: Path, library_db: Path | None, user_db: Path) -> None:
    files = []
    with tempfile.TemporaryDirectory() as work:
        w = Path(work)
        _snapshot(user_db, w / "user.db")
        if library_db:
            _snapshot(library_db, w / "library.db")
            with contextlib.closing(sqlite3.connect(w / "library.db")) as c:
                c.execute("DROP TABLE IF EXISTS this_library")  # once restored it is another library: database.library_id
                c.commit()
        # a zip knows the years from 1980 to 2107 only: other files get the first or the last day it knows
        with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED, strict_timestamps=False) as z:
            for name in ("user.db", "library.db"):
                if (w / name).exists():
                    z.write(w / name, name)
                    files.append(name)
            for p in (renderers.SETTINGS_FILE, config.DATA_DIR / ".env"):
                if p.is_file():
                    z.write(p, p.name)
                    files.append(p.name)
            for p in sorted((config.DATA_DIR / "queues").glob("*.json")):
                z.write(p, f"queues/{p.name}")
                files.append(f"queues/{p.name}")
            for p in _chosen_cover_files(w / "user.db"):
                z.write(p, f"covers/{p.name}")
                files.append(f"covers/{p.name}")
            manifest = {"app": "wax-player", "version": config.VERSION, "reads_from": READS_FROM, "created": time.time(), "files": files}
            if data_from or _newer(_newest(), config.VERSION):  # data that a newer one has written in: who else understands it, this one cannot know
                del manifest["reads_from"]
            now = time.localtime()
            about = zipfile.ZipInfo("manifest.json", now[:6] if 1980 <= now.tm_year <= 2107 else (1980, 1, 1, 0, 0, 0))
            about.external_attr = 0o600 << 16
            z.writestr(about, json.dumps(manifest, indent=2), compress_type=zipfile.ZIP_DEFLATED)


CLOCK_SET = 1767225600  # 1 January 2026: a clock that says an earlier day was never set


def _old(names: list[str], keep: int) -> list[int]:
    """Which of these backups are more than the newest `keep`, by their place in the list. A name from more than a day ahead was given while the clock ran
    ahead: it pushes no other one out, and until its day has come `keep` of such names stay beside the others, the nearest. With a clock that was
    never set nearly every name is ahead: then none of them is removed."""
    if keep <= 0:
        return []
    tomorrow = time.strftime("%Y%m%d-%H%M%S", time.localtime(time.time() + 86400))
    by_day = sorted(range(len(names)), key=lambda i: names[i])
    ahead = [i for i in by_day if names[i][-19:-4] > tomorrow]
    return [i for i in by_day if i not in ahead][:-keep] + (ahead[keep:] if time.time() > CLOCK_SET else [])


def prune(dest_dir: Path, keep: int, prefix: str = PREFIX, spare: tuple[Path, ...] = ()) -> int:
    """Keep the newest `keep` backups of that kind in dest_dir (`_old`; only wax-player's own zips are ever removed), and those to `spare`: the one
    just made, as with a clock that is behind its name is not the newest."""
    found = [p for p in dest_dir.glob(f"{prefix}*.zip") if NAME.match(p.name)]
    old = [found[i] for i in _old([p.name for p in found], keep) if found[i] not in spare]
    for p in old:
        p.unlink(missing_ok=True)
    return len(old)


def _local_files() -> dict[str, Path]:
    """The backups by name: of the chosen folder, and of wax-player's own, where those are from before another one was chosen."""
    out = {}
    for d in (config.BACKUP_DIR, local_dir()):
        with contextlib.suppress(OSError):  # a share that is away: the others are wanted all the more
            out.update({p.name: p for p in sorted(d.iterdir()) if NAME.match(p.name) and p.is_file()} if d.is_dir() else {})
    return out


def list_local() -> list[dict]:
    out = []
    for name, p in sorted(_local_files().items(), reverse=True):
        st = p.stat()
        out.append({"name": name, "size": st.st_size, "created": st.st_mtime, "where": "local", "safety": not name.startswith(PREFIX)})
    return out


def run(reason: str = "now") -> dict:
    """One backup to every destination that is on; a failure is reported, the others go on."""
    global _running, _tried
    with _lock:
        _running = True
        try:
            s = settings()
            _tried = time.time()
            _set_status(last_try=_tried)  # the day's attempt, made or failed: the next one is tomorrow
            done, errors = [], []
            with tempfile.TemporaryDirectory() as work:
                p = None
                if s["local_on"]:
                    try:
                        p = make_zip(local_dir())
                        prune(local_dir(), s["keep"], spare=(p,))
                        done.append({"where": "local", "name": p.name, "size": p.stat().st_size})
                        _set_status(last_ok=time.time(), last_size=p.stat().st_size, last_name=p.name, last_reason=reason, error="")
                    except (OSError, ValueError, sqlite3.Error, zipfile.BadZipFile) as e:
                        p = None
                        errors.append(f"local folder: {e}")
                        _set_status(error=f"local backup failed: {e}", error_at=time.time())
                if s["drive_on"]:
                    try:
                        p = p or make_zip(Path(work))
                        sent = gdrive.upload(p)
                        prune_drive(s["drive_keep"], spare=(sent.get("id"),))
                        done.append({"where": "drive", "name": p.name, "size": p.stat().st_size})
                        _set_status(drive_last_ok=time.time(), drive_last_size=p.stat().st_size, drive_error="")
                    except Exception as e:  # noqa: BLE001 - whatever the other side answers, it is reported
                        errors.append(f"Google Drive: {e}")
                        _set_status(drive_error=str(e), drive_error_at=time.time())
                    _drive_cache.clear()
            if errors:
                raise BackupError("the backup failed: " + "; ".join(errors), 500)
            return {"done": done, **status()}
        finally:
            _running = False


# ── Google Drive ─────────────────────────────────────────

_drive_cache: dict = {}


def prune_drive(keep: int, spare: tuple = ()) -> int:
    """Keep the newest `keep` backups on the Drive (only wax-player's own backup names; safety copies stay local), and the ids to `spare`, as in `prune`."""
    found = [f for f in gdrive.list_backups() if NAME.match(f["name"]) and f["name"].startswith(PREFIX)]
    old = [found[i] for i in _old([f["name"] for f in found], keep) if found[i]["id"] not in spare]
    for f in old:
        gdrive.delete(f["id"])
    return len(old)


def _created(name: str) -> float:
    m = re.search(r"(\d{8})-(\d{6})", name)
    return time.mktime(time.strptime(m.group(1) + m.group(2), "%Y%m%d%H%M%S")) if m else 0.0


def list_drive() -> tuple[list[dict], str]:
    """The backups on the Drive (cached a minute) and an error to show, if it could not be read."""
    if not settings()["drive_on"] or not gdrive.connected():
        return [], ""
    if _drive_cache.get("at", 0) > time.time() - DRIVE_CACHE_S and _drive_cache["of"] == gdrive.changes:
        return _drive_cache["list"], _drive_cache["error"]
    try:
        of = gdrive.changes
        files = gdrive.list_backups(wait=10)  # a page waits for it
    except gdrive.DriveError as e:
        _drive_cache.update(at=time.time(), list=[], error=str(e), of=of)
        return [], str(e)
    out = [
        {"name": f["name"], "id": f["id"], "size": int(f.get("size") or 0), "created": _created(f["name"]), "where": "drive", "safety": False}
        for f in files
        if NAME.match(f["name"])
    ]
    _drive_cache.update(at=time.time(), list=out, error="", of=of)
    return out, ""


def restore_drive(file_id: str, exit_after: float | None = 1.5) -> dict:
    """Download a backup from the Drive and restore it like a local one."""
    if _drive_cache.get("error"):
        _drive_cache.clear()
    found, error = list_drive()
    match = next((f for f in found if f["id"] == file_id), None)
    if error:
        raise BackupError(error, 502)
    if not match:
        raise BackupError("no such backup on Google Drive", 404)
    size = int(match.get("size") or 0)
    with tempfile.TemporaryDirectory() as work:
        for place in (Path(work), config.DATA_DIR):  # here it arrives, and there it is unpacked, beside a backup of what is there now
            if shutil.disk_usage(place).free < 2 * size:
                raise BackupError(f"not enough free space for this backup: it needs {2 * size / 1e9:.1f} GB, and nothing was changed", 507)
        try:
            p = gdrive.download(file_id, Path(work) / match["name"], size or gdrive.LARGEST)
        except gdrive.DriveError as e:
            raise BackupError(str(e), e.status) from e
        return restore(p, exit_after)


def local_file(name: str) -> Path:
    p = _local_files().get(name or "")
    if p is None:
        raise BackupError("no such backup", 404)
    return p


# ── restoring ─────────────────────────────────────────────


def _newest() -> str:
    """The newest version that has written in this data, as far as it is known and newer than the one before this."""
    return str(renderers.load_settings().get("data_newest") or "")


def _note_newest(version: str) -> None:
    """Each released version says at its first start that it writes here now. Best effort: no backup and no start may fail over this."""
    try:
        if config.VERSION != "dev" and (not _newest() or _newer(version, _newest())):
            renderers.save_settings(data_newest=version)
    except OSError as e:
        print(f"  which version wrote this data could not be saved: {e}", flush=True)


def _keep_newest(file: Path, version: str) -> None:
    """The same, in the settings of a backup that is being restored. One that brings none leaves those that are here: then it is said in a copy of them."""
    try:
        s = json.loads((file if file.is_file() else renderers.SETTINGS_FILE).read_text())
    except FileNotFoundError:
        s = {}  # none here either
    except (OSError, ValueError):
        return  # not to be read: it stays what it is
    if isinstance(s, dict) and not _newer(str(s.get("data_newest") or ""), version):
        file.write_text(json.dumps({**s, "data_newest": version}, indent=2))


def _understood(oldest, version: str) -> bool:
    """A backup of a newer `version`: does this one understand its data? Only the one that made it can know that, and says it ("reads_from").
    Anything but a version that is not later than either of the two: no."""
    whole = isinstance(oldest, str) and re.fullmatch(r"\d{1,3}(\.\d{1,3}){2}", oldest)
    return bool(whole) and not _newer(oldest, config.VERSION) and not _newer(oldest, version)


def _check(zip_path: Path, into: Path) -> dict:
    """Unpack a backup into `into` and check it: a wax-player manifest, a user.db that SQLite finds intact."""
    try:
        with zipfile.ZipFile(zip_path) as z:
            names = z.namelist()
            if "manifest.json" not in names or "user.db" not in names:
                raise BackupError("not a Wax Player backup", 409)
            for n in names:  # only the files a backup holds, nowhere else
                if n.startswith("/") or ".." in Path(n).parts or not re.fullmatch(r"[\w.\-]+(/[\w.\-]+)?", n):
                    raise BackupError("this backup has unexpected files", 409)
            z.extractall(into)
        manifest = json.loads((into / "manifest.json").read_text())
    except (zipfile.BadZipFile, zlib.error, EOFError, ValueError) as e:
        raise BackupError("the backup file is damaged", 409) from e
    if not isinstance(manifest, dict) or manifest.get("app") != "wax-player":
        raise BackupError("not a Wax Player backup", 409)
    version = str(manifest.get("version") or "")
    newer, oldest = _newer(version, config.VERSION), manifest.get("reads_from")
    later = isinstance(oldest, str) and _newer(oldest, config.VERSION)  # also of one whose own version is no number: a checkout
    if later or (newer and not _understood(oldest, version)):
        raise BackupError(f"this backup was made by {versions.name(version)}, newer than this Wax Player: update first", 409)
    c = sqlite3.connect(str(into / "user.db"))
    try:
        ok = c.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
        if ok and c.execute("PRAGMA user_version").fetchone()[0] > profiles.VERSION:  # whatever its manifest says
            raise BackupError("this backup keeps its data in a way that this Wax Player does not know: update first", 409)
    except sqlite3.DatabaseError:
        ok = False
    finally:
        c.close()
    if not ok:
        raise BackupError("the backup's database is damaged", 409)
    if newer and (into / "library.db").exists():  # READS_FROM speaks of user.db only
        (into / "library.db").unlink()
        print(f"  the library in this backup is {versions.name(version)}'s: the one that is here stays", flush=True)
    if newer:
        _keep_newest(into / renderers.SETTINGS_FILE.name, version)
    return manifest


def _same_server(user_db: Path) -> None:
    """A backup from before the server had a name of its own gets the present one: clients know it by that."""
    c = sqlite3.connect(str(user_db))
    try:
        c.execute("CREATE TABLE IF NOT EXISTS this_server (id TEXT NOT NULL)")
        if not c.execute("SELECT 1 FROM this_server").fetchone():
            c.execute("INSERT INTO this_server VALUES (?)", (database.server_id(),))
        c.commit()
    finally:
        c.close()


may_restart = True  # not inside another program (start.data): it would be that one that is started again


def _restart() -> None:
    """Start again with the same command, in this process (its sockets close: Python's are not inherited)."""
    print("  Wax Player starts again", flush=True)
    config.forget_env_file()
    streamed.stop()  # this process stays, and would have its ffmpeg as a child for good
    episodewave.stop()
    os.execv(sys.executable, sys.orig_argv)  # nosec B606: wax-player's own command line, unchanged


def restore(zip_path: Path, exit_after: float | None = 1.5) -> dict:
    """Back the current data up, unpack and check the backup into data/restore-pending, and start again, which applies
    it (exit_after None: no restart, for tests)."""
    if not may_restart:  # applied days later, it would take what was liked and played until then
        raise BackupError("a backup cannot be restored here: Wax Player runs inside another program", 409)
    with _lock:
        try:
            safety = make_zip(local_dir(), SAFETY_PREFIX, include_library=False)
        except (OSError, ValueError, sqlite3.Error, zipfile.BadZipFile) as e:
            raise BackupError(f"your data as it is now could not be backed up first, so nothing was restored: {e}", 500) from e
        prune(local_dir(), 5, SAFETY_PREFIX, spare=(safety, zip_path))  # the one to restore may be the oldest
        pending, unpacked = config.DATA_DIR / PENDING, config.DATA_DIR / UNPACKING
        for d in (pending, unpacked):
            shutil.rmtree(d, ignore_errors=True)
        unpacked.mkdir()
        try:
            manifest = _check(zip_path, unpacked)
            _same_server(unpacked / "user.db")
            _on_disk(unpacked, files=True)
            for name in ("user.db", "library.db"):
                _forget_journal(name)
            unpacked.replace(pending)  # whole and checked, or not there at all: what is in it is applied at the next start
        except BaseException:
            shutil.rmtree(unpacked, ignore_errors=True)
            raise
    if exit_after is not None:
        print(f"  restore of {zip_path.name}: Wax Player starts again with it", flush=True)
        threading.Timer(exit_after, _restart).start()  # the answer goes out first
    return {"restored": zip_path.name, "created": manifest.get("created"), "safety": safety.name, "restarting": exit_after is not None}


def apply_pending() -> bool:
    """At start, before anything is opened: move a restore's files into place. Returns whether one was applied.

    The manifest says that a restore is waiting and goes last: a start that is cut (the power, a full disk) leaves it, and
    the next start moves what is left. A file already moved is no longer there, so nothing is done twice.
    """
    pending = config.DATA_DIR / PENDING
    if not (pending / "manifest.json").is_file():
        return False
    try:
        _put_in_place(pending)
        (pending / "manifest.json").unlink()
    except OSError as e:
        if (pending / "user.db").is_file():  # nothing of it is in place: not weeks later either, over what was liked and played since
            shutil.rmtree(pending, ignore_errors=True)
            print(f"  the backup was not restored, your data is as it was: {e}", flush=True)
            _set_status(error=f"the backup was not restored, your data is as it was: {e}", error_at=time.time())
            return False
        print(f"  the restore is not finished, the next start goes on with it: {e}", flush=True)
        _set_status(error=f"the restore is not finished, the next start goes on with it: {e}", error_at=time.time())
        _regroup_next_scan()
        return True
    shutil.rmtree(pending, ignore_errors=True)
    _regroup_next_scan()
    print("  a backup was restored", flush=True)
    return True


def _env_file() -> bytes:
    try:
        return (config.DATA_DIR / ".env").read_bytes()
    except OSError:
        return b""


def at_start() -> None:
    """A restore that waits is put in place. It can bring another data/.env, and this one was read already: once more from the start."""
    before = _env_file()
    if apply_pending() and _env_file() != before and may_restart:
        _restart()


def _replace_database(new: Path, db: Path) -> None:
    """The old journal must not be read into the restored file. It holds the last changes of the old one: it goes when that is
    replaced, and comes back when it cannot be."""
    journal, aside = Path(f"{db}-wal"), Path(f"{db}-wal.old")
    if journal.exists():
        journal.replace(aside)
    try:
        Path(f"{db}-shm").unlink(missing_ok=True)
        new.replace(db)
    except OSError:
        if aside.exists():
            aside.replace(journal)
        raise
    _on_disk(db.parent)
    aside.unlink(missing_ok=True)


def _forget_journal(name: str) -> None:
    """The one that was set aside is of a database replaced since: beside another one it would bring old data back."""
    (config.DATA_DIR / f"{name}-wal.old").unlink(missing_ok=True)


def _on_disk(folder: Path, files: bool = False) -> None:
    """The names in a folder are written to the disk, with what is in its files: a power cut can leave a new file empty until then."""
    for p in [*(p for p in folder.rglob("*") if files), folder]:
        try:
            fd = os.open(p, os.O_RDONLY)
        except OSError:  # some systems open no folder
            continue
        try:
            os.fsync(fd)
        except OSError as e:
            if p.is_file() and e.errno not in (errno.EINVAL, errno.ENOTSUP):  # a disk that cannot keep it; a share may only not know how
                raise
        finally:
            os.close(fd)


def _put_in_place(pending: Path) -> None:
    for name in ("user.db", "library.db"):
        if (pending / name).is_file():
            _replace_database(pending / name, config.DATA_DIR / name)
        else:  # not part of it, or in place since a start that was cut
            _forget_journal(name)
    for name in ("settings.json", ".env"):
        if (pending / name).is_file():
            (pending / name).replace(config.DATA_DIR / name)
    if (pending / "queues").is_dir():
        shutil.rmtree(config.DATA_DIR / "queues", ignore_errors=True)
        (pending / "queues").replace(config.DATA_DIR / "queues")
    if (pending / "covers").is_dir():
        config.ART_DIR.mkdir(parents=True, exist_ok=True)
        for p in (pending / "covers").iterdir():
            p.replace(config.ART_DIR / p.name)


def _regroup_next_scan() -> None:
    """The restored user.db has sets and box sets of its own: the first scan lays them over the library kept here,
    also when no music file changed (scanner.GROUPING_VERSION, 0: not grouped yet)."""
    library = config.DATA_DIR / "library.db"
    if not library.is_file():
        return
    try:
        c = sqlite3.connect(str(library))
        try:
            c.execute("PRAGMA user_version = 0")
            c.commit()
        finally:
            c.close()
    except sqlite3.Error as e:
        print(f"  the albums are grouped again at the next change only: {e}", flush=True)


# ── before a new version ──────────────────────────────────


data_from = ""  # a newer version than this one that opened the data last (before this start), for Settings > Updates


def _newer(a: str, b: str) -> bool:
    va, vb = (tuple(int(x) for x in v.split(".")) if re.fullmatch(r"\d{1,3}(\.\d{1,3}){2}", v) else None for v in (a, b))
    return bool(va and vb and va > vb)


def before_new_version() -> Path | None:
    """At start, before anything is opened: when another released version opened this data last (or it is not known which),
    a backup of the data as it is. Not from a checkout ("dev"). A failure is reported and does not stop the server; it is
    tried again at the next start."""
    global data_from
    if config.VERSION == "dev":
        return None
    mark = config.DATA_DIR / LAST_VERSION
    made = None
    try:
        last = mark.read_text().strip() if mark.is_file() else ""
        if last == config.VERSION:
            return None
        data_from = last if _newer(last, config.VERSION) else ""
        _note_newest(data_from or config.VERSION)
        user_db = config.DATA_DIR / "user.db"
        if user_db.is_file():
            dbs = config.DATA_DIR / "library.db", user_db
            try:
                made = make_zip(local_dir(), UPDATE_PREFIX, include_library=False, dbs=dbs)
            except OSError as e:
                if local_dir() == config.BACKUP_DIR:
                    raise
                # the chosen folder is away or full, and this version may change the data now: rather a copy beside it than none
                made = make_zip(config.BACKUP_DIR, UPDATE_PREFIX, include_library=False, dbs=dbs)
                said = f"{e}. The backup before {versions.name(config.VERSION)} is in {config.BACKUP_DIR}"
                print(f"  {said}", flush=True)
                _set_status(error=said, error_at=time.time())
            prune(made.parent, 5, UPDATE_PREFIX, spare=(made,))
            print(f"  new version ({last or 'unknown'} -> {config.VERSION}): your data backed up first, {made.name}", flush=True)
        mark.write_text(config.VERSION + "\n")
    except (OSError, ValueError, sqlite3.Error, zipfile.BadZipFile) as e:
        print(f"  the backup before version {config.VERSION} failed: {e}", flush=True)
        _set_status(error=f"the backup before {versions.name(config.VERSION)} failed: {e}", error_at=time.time())
    return made


# ── every day ─────────────────────────────────────────────


_tried = 0.0  # the last try, as in the status, which a full disk does not keep


def _due(now: float, at: str, *tries: float | None) -> bool:
    """Is today's backup due: past its time and not tried since then. A try later than now was made while the clock was wrong; one that is
    no time says nothing."""
    hh, mm = (int(x) for x in at.split(":"))
    t = time.localtime(now)
    today_at = time.mktime((t.tm_year, t.tm_mon, t.tm_mday, hh, mm, 0, 0, 0, -1))
    return now >= today_at and all(t < today_at or t > now for t in tries if isinstance(t, (int, float)))


def start_background() -> None:
    def loop():
        while True:
            _wake.wait(timeout=60)
            _wake.clear()
            try:
                s = settings()
                if (s["local_on"] or s["drive_on"]) and _due(time.time(), s["time"], status().get("last_try"), _tried):
                    run("daily")
            except Exception as e:  # noqa: BLE001 - one bad day must not end the daily backups, nor a value that was changed by hand
                print(f"  daily backup: {e}", flush=True)

    threading.Thread(target=loop, name="backup", daemon=True).start()
