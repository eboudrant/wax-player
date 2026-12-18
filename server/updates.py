"""New versions (Settings > Updates, docs/app-update.md).

The check: once a day, GitHub's latest release of wax-player (one request, `User-Agent: wax-player`, the last ETag; nothing about
the owner or the library). Only its tag is used, and only as vX.Y.Z; the release page's address is made here. Never in offline
mode (METADATA_ONLINE), never with the switch off (settings.json "update_check"; UPDATE_CHECK=0 in the environment locks it off).

The update on a NAS: the container has no Docker socket. The page (LAN only, confirmed) asks for the latest release; this writes
that number, and nothing else, into data/update/request. tools/wax-update.sh, run as root by the NAS's task scheduler from the
project folder (which the container cannot see), checks it, changes the pinned number in the project's file, pulls, restarts,
and goes back by itself when the new version does not answer. It writes in a folder of its own, data/update-nas/, which this
server only reads: agent.json (it runs, once a day), status.json (while it works) and result.json (how the last update went).
"""

from __future__ import annotations

import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime
from pathlib import Path

from server import config, renderers

REPO = "eboudrant/wax-player"
API = "https://api.github.com"
RELEASES = f"https://github.com/{REPO}/releases"
USER_AGENT = "wax-player"  # nothing else: no version, no address
TIMEOUT = 10
CHECK_EVERY = 24 * 3600
RETRY_ERROR = 6 * 3600  # after a failed check
FIRST_DELAY = 60  # after the start, before the first check
CHECK_NOW_GAP = 20  # "Check now" at most this often
SCRIPT_VERSION = 1  # tools/wax-update.sh's WAX_UPDATE_SCRIPT: the files it reads and writes
TASK_SEEN_HOURS = 36  # the script says it runs once a day
PICKUP_MINUTES = 15  # a request the task has not taken by then is dropped
VERSION_RE = re.compile(r"v?(\d{1,3})\.(\d{1,3})\.(\d{1,3})")
STARTED = time.time()

_lock = threading.Lock()
_last_force = 0.0


class UpdateError(Exception):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


def parse(version) -> tuple[int, int, int] | None:
    """(0, 9, 4) for "0.9.4" or "v0.9.4"; None for anything else ("dev", "main-<sha>", "latest", "0.9.4; rm")."""
    m = VERSION_RE.fullmatch(version) if isinstance(version, str) else None
    return tuple(int(x) for x in m.groups()) if m else None  # type: ignore[return-value]


def plain(version: str) -> str:
    v = parse(version)
    return ".".join(map(str, v)) if v else ""


def newer(a: str, b: str) -> bool:
    """a is a later release than b (both X.Y.Z)."""
    pa, pb = parse(a), parse(b)
    return bool(pa and pb and pa > pb)


def release_url(version: str) -> str:
    return f"{RELEASES}/tag/v{plain(version)}" if parse(version) else RELEASES


def in_docker() -> bool:
    return Path("/.dockerenv").exists()


# ── the check ─────────────────────────────────────────────


def _cache_file() -> Path:
    return config.DATA_DIR / "update-check.json"


def _cache() -> dict:
    try:
        d = json.loads(_cache_file().read_text())
    except (OSError, ValueError):
        return {}
    return d if isinstance(d, dict) else {}


def _save_cache(d: dict) -> None:
    f = _cache_file()
    tmp = f.with_suffix(".tmp")
    tmp.write_text(json.dumps(d, indent=2))
    tmp.replace(f)


def locked() -> bool:
    """UPDATE_CHECK=0 in the environment (or data/.env): off, and the switch cannot turn it on."""
    return os.environ.get("UPDATE_CHECK", "").strip().lower() in ("0", "false", "no", "off")


def switch_on() -> bool:
    return not locked() and renderers.load_settings().get("update_check", True) is not False


def enabled() -> bool:
    """New versions may be asked for: online, and the switch on."""
    return config.METADATA_ONLINE and switch_on()


def set_switch(on: bool) -> None:
    if locked():
        raise UpdateError("UPDATE_CHECK=0 is set for this server: the check stays off")
    renderers.save_settings(update_check=bool(on))
    if on:
        threading.Thread(target=check, daemon=True).start()


def _ask(etag: str) -> tuple[int, dict, str]:
    """GitHub's latest release: (status, the answer, its ETag). 304 when it did not change."""
    req = urllib.request.Request(
        f"{API}/repos/{REPO}/releases/latest",
        headers={"User-Agent": USER_AGENT, "Accept": "application/vnd.github+json", **({"If-None-Match": etag} if etag else {})},
    )
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as r:  # nosec B310 - a fixed https address
            body = json.loads(r.read(256 * 1024) or b"{}")
            return r.status, body if isinstance(body, dict) else {}, r.headers.get("ETag", "")
    except urllib.error.HTTPError as e:
        if e.code == 304:
            return 304, {}, etag
        raise


def _published(value) -> float:
    if not isinstance(value, str):
        return 0.0
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
    except ValueError:
        return 0.0


def check(force: bool = False) -> dict:
    """Ask GitHub when the last check is a day old (6 hours after a failure), or now when forced. Returns the cache."""
    with _lock:
        d = _cache()
        if not enabled():
            return d
        now = time.time()
        due = d.get("checked", 0) + (RETRY_ERROR if d.get("error") else CHECK_EVERY)
        if not force and now < due:
            return d
        try:
            status, body, etag = _ask(d.get("etag", "") if d.get("latest") else "")
            if status != 304:
                latest = plain(str(body.get("tag_name", "")))
                if not latest:
                    raise ValueError("the latest release has no version number")
                d.update(latest=latest, published=_published(body.get("published_at")), etag=etag)
            d.update(checked=now, error="")
        except (OSError, ValueError) as e:  # urllib's errors are OSErrors
            d.update(checked=now, error=str(getattr(e, "reason", "") or e)[:200])
            print(f"  new versions: GitHub did not answer ({d['error']}), again later", flush=True)
        _save_cache(d)
        return d


def check_now() -> dict:
    global _last_force
    if not enabled():
        raise UpdateError("the check is off" if config.METADATA_ONLINE else "offline mode: wax-player does not go online")
    if time.time() - _last_force < CHECK_NOW_GAP:
        return _cache()
    _last_force = time.time()
    return check(force=True)


def start_background() -> None:
    def loop():
        time.sleep(FIRST_DELAY)
        while True:
            check()
            time.sleep(3600)  # check() itself waits for the day to pass

    threading.Thread(target=loop, daemon=True, name="update-check").start()


# ── the NAS task ──────────────────────────────────────────


def _dir() -> Path:
    """Ours: the request, and the note of a request the task never took."""
    return config.DATA_DIR / "update"


def _nas_dir() -> Path:
    """The script's (root's): read only."""
    return config.DATA_DIR / "update-nas"


def _read(name: str, folder: Path | None = None) -> dict:
    f = (folder or _nas_dir()) / name
    try:
        if f.is_symlink() or not f.is_file() or f.stat().st_size > 64 * 1024:
            return {}
        d = json.loads(f.read_text())
    except (OSError, ValueError):
        return {}
    return d if isinstance(d, dict) else {}


def _text(value, limit: int = 300) -> str:
    return str(value)[:limit] if isinstance(value, (str, int, float)) else ""


def _num(value) -> float:
    return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else 0.0


def task() -> dict:
    """The script on the NAS: seen in the last day and a half, and which version of it."""
    a = _read("agent.json")
    seen, script = _num(a.get("seen")), int(_num(a.get("script")))
    present = seen > 0 and time.time() - seen < TASK_SEEN_HOURS * 3600
    return {"present": present, "seen": seen, "script": script, "outdated": present and script < SCRIPT_VERSION}


def pending() -> dict | None:
    """A request the task has not taken yet; dropped after PICKUP_MINUTES (the task is not there)."""
    f = _dir() / "request"
    try:
        if f.is_symlink() or not f.is_file():
            return None
        at = f.stat().st_mtime
        version = plain(f.read_text()[:32].strip())
    except OSError:
        return None
    if time.time() - at > PICKUP_MINUTES * 60:
        f.unlink(missing_ok=True)
        _note_dropped(version)
        return None
    return {"version": version, "at": at}


def _note_dropped(version: str) -> None:
    _write("dropped.json", json.dumps({
        "from": plain(config.VERSION), "to": version, "outcome": "not_picked", "at": time.time(),
        "message": f"The NAS's task did not answer within {PICKUP_MINUTES} minutes. Is it there, and enabled in Task Scheduler?",
    }))  # fmt: skip


def working() -> dict | None:
    """What the script is doing now (status.json), when it said so in the last 20 minutes."""
    s = _read("status.json")
    at = _num(s.get("at"))
    if not s or time.time() - at > 20 * 60:
        return None
    return {"state": _text(s.get("state"), 20), "to": plain(_text(s.get("to"), 20)), "at": at}


def result() -> dict | None:
    """How the last update went: the script's result, or the note of a request it never took, the newer of the two."""
    r = max((_read("result.json"), _read("dropped.json", _dir())), key=lambda x: _num(x.get("at")))
    if not r:
        return None
    log = r.get("log") if isinstance(r.get("log"), list) else []
    return {
        "from": plain(_text(r.get("from"), 20)),
        "to": plain(_text(r.get("to"), 20)),
        "outcome": _text(r.get("outcome"), 20),
        "message": _text(r.get("message"), 400),
        "at": _num(r.get("at")),
        "log": [_text(line, 200) for line in log[-12:]],
    }


def _write(name: str, text: str) -> None:
    d = _dir()
    d.mkdir(exist_ok=True)
    tmp = d / f".{name}.tmp"
    tmp.write_text(text)
    tmp.replace(d / name)


def request_update(version: str, confirm: str) -> dict:
    """The page's Update button: only the latest release found, newer than this one, with the task there."""
    latest = _cache().get("latest", "")
    version = str(version).strip()
    if not parse(version) or version != plain(version):
        raise UpdateError("not a version number")
    if str(confirm).strip() != version:
        raise UpdateError(f"confirm with the version, {version}")
    if not parse(config.VERSION):
        raise UpdateError("this server is not a released version: update it the way it was installed", 409)
    if version != latest or not newer(version, config.VERSION):
        raise UpdateError("only the latest release, when it is newer than this one, can be asked for", 409)
    if not task()["present"]:
        raise UpdateError("the update task on the NAS is not set up (docs/install-synology.md, Updating)", 409)
    if pending() or working():
        raise UpdateError("an update is already on its way", 409)
    _write("request", version + "\n")
    return public()


def cancel() -> dict:
    """Takes a request back while the task has not taken it."""
    (_dir() / "request").unlink(missing_ok=True)
    return public()


def public() -> dict:
    """What the page shows (Settings > Updates, the card)."""
    d = _cache()
    current = config.VERSION
    latest = d.get("latest", "") if parse(d.get("latest", "")) else ""
    t = task()
    p, w = pending(), working()
    is_newer = bool(latest) and newer(latest, current)
    return {
        "current": current,
        "release": bool(parse(current)),  # a released version: the card is for these only
        "docker": in_docker(),
        "started": STARTED,
        "check": {
            "on": switch_on(),
            "locked": locked(),
            "offline": not config.METADATA_ONLINE,
            "checked": _num(d.get("checked")),
            "error": _text(d.get("error"), 200),
        },
        "latest": latest,
        "published": _num(d.get("published")),
        "url": release_url(latest),
        "releases": RELEASES,
        "newer": is_newer and bool(parse(current)),
        "task": t,
        "pending": p,
        "working": w,
        "result": result(),
        "can_update": is_newer and bool(parse(current)) and t["present"] and not p and not w,
    }
