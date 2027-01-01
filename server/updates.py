"""New versions (Settings > Updates, docs/history/app-update.md and docs/self-update.md).

The check: once a day, and when Settings is opened (at most every 10 minutes, for all pages together), GitHub's latest release of
wax-player (one request, `User-Agent: wax-player`, the last ETag; nothing about the owner or the library). Its tag is used, only as
vX.Y.Z, and its text, only as plain text (server/releasenotes.py); the release page's address is made here. Then, for a newer one, its
signed release.json: what image it needs (Base), and what kind of release it is (docs/auto-update.md). Never in offline mode
(METADATA_ONLINE), never with the switch off (settings.json "update_check"; UPDATE_CHECK=0 in the environment locks it off).

The update, in the Docker image: the page (LAN only, confirmed) asks for the latest release, or for the version before. This tells the
launcher (server/launch.py), which downloads it, checks its signature, restarts into it, and goes back when it does not start. What it
is doing and how it went come from its state file.
"""

from __future__ import annotations

import http.client
import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime
from pathlib import Path

from server import backup, config, fetching, launch, releasenotes, renderers, versions

REPO = "eboudrant/wax-player"
API = "https://api.github.com"
RELEASES = f"https://github.com/{REPO}/releases"
DOWNLOADS = os.environ.get("WAX_RELEASES_URL") or f"{RELEASES}/download"  # as the launcher's (another one for the tests)
USER_AGENT = "wax-player"  # nothing else: no version, no address
TIMEOUT = 10
CHECK_EVERY = 24 * 3600
RETRY_ERROR = 6 * 3600  # after a failed check
MAX_NOTES = 64 * 1024  # of a release's text
FIRST_DELAY = 60  # after the start, before the first check
CHECK_NOW_GAP = 20  # "Check now" at most this often
OPENED_GAP = 10 * 60  # and when Settings is opened: whoever opens it, one check in this time, a failed one too
ASKED_SECONDS = 30  # between a request and the launcher's first answer
OLD_TASK_HOURS = 36  # 0.9.4 and 0.9.5 were updated by a task on the NAS, which says once a day that it runs
IMAGE_BUILT = Path("/etc/wax-image-built")  # when the image's packages were installed (Dockerfile)
VERSION_RE = re.compile(r"v?(\d{1,3})\.(\d{1,3})\.(\d{1,3})")
BASE_RE = re.compile(r"20\d\d\.\d{1,2}")
STARTED = time.time()

_lock = threading.Lock()
_last_force = 0.0
_asked: dict | None = None  # {"to", "at"}: what the launcher was just asked for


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
        status, headers, got = fetching.ask(req, timeout=TIMEOUT, most=256 * 1024)
        body = fetching.parsed(got or b"{}")
        return status, body if isinstance(body, dict) else {}, headers.get("ETag", "")
    except urllib.error.HTTPError as e:
        if e.code == 304:
            return 304, {}, etag
        raise


def _download(version: str, name: str, limit: int) -> bytes:
    req = urllib.request.Request(f"{DOWNLOADS}/v{version}/{name}", headers={"User-Agent": USER_AGENT})
    return fetching.ask(req, timeout=TIMEOUT, most=limit)[2]


def about(version: str) -> dict | None:
    """What a release says of itself (release.json), None when not known. "runtime": the image it needs (Base), 0 when it cannot be taken
    from the page at all. "base": that image's name. "signed": the rest can be relied on. "urgent". "manual_since": its last large change,
    '' when it does not say. "way_back": {"version", "base"}, the last release that runs in the image before this one's, None when it says none.
    The launcher reads it all again before it installs anything."""
    try:
        raw = _download(version, "release.json", 256 * 1024)
        d = json.loads(raw)
        n = d["runtime"]
        if type(n) is not int or n < 1:
            return None
        signed = d.get("version") == version and launch.signed(raw, _download(version, "release.json.sig", 4096))
    except urllib.error.HTTPError as e:
        return {"runtime": 0, "base": "", "signed": False, "urgent": False, "manual_since": "", "way_back": None} if e.code == 404 else None
    except (OSError, http.client.HTTPException, ValueError, KeyError, TypeError, AttributeError):
        return None
    since = plain(d.get("manual_since", "")) if signed else ""
    base = d.get("base") if signed and isinstance(d.get("base"), str) and BASE_RE.fullmatch(d["base"]) else ""
    urgent = signed and d.get("urgent") is True
    back = _way_back(d.get("way_back"), version) if signed else None
    return {"runtime": n, "base": base, "signed": signed, "urgent": urgent, "manual_since": since, "way_back": back}


def _way_back(said, version: str) -> dict | None:
    """What a signed list says of it, whole or not at all."""
    if not isinstance(said, dict) or not isinstance(said.get("base"), str) or not BASE_RE.fullmatch(said["base"]):
        return None
    to = plain(said.get("version", ""))
    return {"version": to, "base": said["base"]} if to and newer(version, to) else None


def _published(value) -> float:
    if not isinstance(value, str):
        return 0.0
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
    except ValueError:
        return 0.0


def check(force: bool = False, older_than: float | None = None) -> dict:
    """Ask GitHub when the last check is a day old (6 hours after a failure) or `older_than` seconds, now when forced, or once after a start on a version
    later than the latest one known (a new image): that check is out of date. Returns the cache."""
    with _lock:
        d = _cache()
        if not enabled():
            return d
        now = time.time()
        every = older_than if older_than is not None else RETRY_ERROR if d.get("error") else CHECK_EVERY
        due = d.get("checked", 0) + every
        outdated = newer(config.VERSION, d.get("latest", "")) and d.get("checked", 0) < STARTED
        if not force and not outdated and d.get("checked", 0) <= now < due:  # a check later than now: the clock was wrong
            return d
        try:
            status, body, etag = _ask(d.get("etag", "") if d.get("latest") and "notes" in d else "")
            if status != 304:
                latest = plain(str(body.get("tag_name", "")))
                if not latest:
                    raise ValueError("the latest release has no version number")
                if latest != d.get("latest"):
                    d["about"] = None
                d.update(latest=latest, published=_published(body.get("published_at")), etag=etag, notes=str(body.get("body") or "")[:MAX_NOTES])
            if not d.get("about") and launch.present() and newer(d["latest"], config.VERSION):
                d["about"] = about(d["latest"])
            d.update(checked=now, error="")
        except (OSError, http.client.HTTPException, ValueError) as e:  # an answer cut short is not an OSError
            d.update(checked=now, error=str(getattr(e, "reason", "") or e)[:200])
            print(f"  new versions: GitHub did not answer ({d['error']}), again later", flush=True)
        _save_cache(d)
        return d


def check_now() -> dict:
    global _last_force
    if not enabled():
        raise UpdateError("the check is off" if config.METADATA_ONLINE else "offline mode: Wax Player does not go online")
    if 0 <= time.time() - _last_force < CHECK_NOW_GAP:
        return _cache()
    _last_force = time.time()
    return check(force=True)


def settings_opened() -> dict:
    """Somebody looks at the settings: what they say about new versions is fresh. Quiet: with the check off nothing is asked."""
    return check(older_than=OPENED_GAP)


def start_background() -> None:
    def loop():
        time.sleep(FIRST_DELAY)
        while True:
            try:
                check()
            except Exception as e:  # noqa: BLE001 - one bad day (a full disk) must not end the checks
                print(f"  new versions: {e}", flush=True)
            time.sleep(3600)  # check() itself waits for the day to pass

    threading.Thread(target=loop, daemon=True, name="update-check").start()


# ── the launcher ──────────────────────────────────────────


def _text(value, limit: int = 300) -> str:
    return str(value)[:limit] if isinstance(value, (str, int, float)) else ""


def _num(value) -> float:
    return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else 0.0


def _step(state: dict) -> dict | None:
    """What the launcher is doing: asked, downloading, checking, starting."""
    global _asked
    s = state.get("step")
    if isinstance(s, dict):
        _asked = None
        return {"state": _text(s.get("state"), 20), "to": plain(_text(s.get("to"), 20)), "at": _num(s.get("at"))}
    if _asked:
        r = state.get("result") or {}
        if time.time() - _asked["at"] > ASKED_SECONDS or _num(r.get("at")) >= _asked["at"]:
            _asked = None
    return {"state": "asked", **_asked} if _asked else None


def _result(state: dict) -> dict | None:
    """How the last update went."""
    r = state.get("result")
    if not isinstance(r, dict):
        return None
    log = r.get("log") if isinstance(r.get("log"), list) else []
    return {
        "from": plain(_text(r.get("from"), 20)),
        "to": plain(_text(r.get("to"), 20)),
        "outcome": _text(r.get("outcome"), 20),
        "message": versions.names_in(_text(r.get("message"), 400)),
        "at": _num(r.get("at")),
        "log": [_text(line, 200) for line in log[-12:]],
    }


def _old_task() -> bool:
    """The update task of 0.9.4 still runs on the NAS: it can be deleted."""
    f = config.DATA_DIR / "update-nas" / "agent.json"
    try:
        if f.is_symlink() or not f.is_file() or f.stat().st_size > 4096:
            return False
        return time.time() - _num(json.loads(f.read_text()).get("seen")) < OLD_TASK_HOURS * 3600
    except (OSError, ValueError, AttributeError):
        return False


def _image_built() -> float:
    try:
        return float(int(IMAGE_BUILT.read_text()[:20]))
    except (OSError, ValueError):
        return 0.0


def _ask_launcher(kind: str, version: str) -> dict:
    global _asked
    _asked = {"to": version, "at": time.time()}
    if not launch.tell(f"{kind} {version}"):
        _asked = None
        raise UpdateError("the launcher does not answer: restart the container", 409)
    return public()


def _check_request(version: str, confirm: str) -> str:
    version = str(version).strip()
    if not parse(version) or version != plain(version):
        raise UpdateError("not a version number")
    if str(confirm).strip() != version:
        raise UpdateError(f"confirm with the version, {version}")
    if not launch.present() or launch.off():
        raise UpdateError("this server cannot update itself: update it the way it was installed", 409)
    return version


def request_update(version: str, confirm: str) -> dict:
    """The page's Update button: only the latest release found, newer than this one, and one this image can run."""
    version = _check_request(version, confirm)
    if not config.METADATA_ONLINE:
        raise UpdateError("offline mode: Wax Player does not go online", 409)
    s = public()
    if version != s["latest"] or not s["newer"]:
        raise UpdateError("only the latest release, when it is newer than this one, can be asked for", 409)
    if s["needs_image"]:
        raise UpdateError(f"{versions.name(version)} needs {s['needs_base_name'] or 'a new image'}", 409)
    if not s["can_update"]:
        raise UpdateError("an update is already on its way", 409)
    return _ask_launcher("update", version)


def request_back(version: str, confirm: str) -> dict:
    """The page's Go back button: only the version just before this one."""
    version = _check_request(version, confirm)
    s = public()
    if version != s["previous"]:
        raise UpdateError("only the version just before this one is kept", 409)
    if not s["can_go_back"]:
        raise UpdateError("an update is already on its way", 409)
    return _ask_launcher("back", version)


def latest_about() -> dict | None:
    """What was last read of the latest release (about()), for the page."""
    d = _cache().get("about")
    return d if isinstance(d, dict) else None


def notes() -> dict:
    """The release notes people read, of this version, those before it and a newer one (server/releasenotes.py)."""
    text = _cache().get("notes")
    return releasenotes.public(text if isinstance(text, str) else "")


def public() -> dict:
    """What the page shows (Settings > Updates, the card)."""
    d = _cache()
    current = config.VERSION
    latest = d.get("latest", "") if parse(d.get("latest", "")) else ""
    state = launch.state()
    able = launch.present() and not launch.off()
    step, trial = _step(state), bool(state.get("trial"))
    is_newer = bool(parse(current)) and newer(latest, current)
    info = d.get("about") if is_newer and isinstance(d.get("about"), dict) else {}
    needs = info.get("runtime")
    needs_image = launch.present() and type(needs) is int and (needs == 0 or needs > launch.runtime())
    known = able and enabled() and bool(parse(current) and latest)
    runs_it = not is_newer or (type(needs) is int and 0 < needs <= launch.runtime())  # the version that runs is proof enough
    last_fix = versions.base_fix(launch.runtime()) if able and not needs_image else 0  # a new Base has it too
    base_fix = versions.base(launch.runtime(), fix=last_fix) if last_fix > launch.fix() else ""
    since = plain(info.get("manual_since", ""))
    skipped = state.get("skipped") if isinstance(state.get("skipped"), dict) else {}
    previous = plain(_text(state.get("previous"), 20)) if able else ""
    idle = able and not step and not trial
    result = _result(state)
    large = since if newer(since, current) else ""
    shown = {current, latest, previous, large, backup.data_from, (step or {}).get("to", ""), *((result["from"], result["to"]) if result else ())}
    return {
        "current": current,
        "names": {v: versions.name(v) for v in sorted(shown) if versions.name(v) != v},  # how the page says them: 26.1.0 is app-2026.1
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
        "newer": is_newer,
        "self_update": able,
        "image": _text(state.get("image"), 60) if able else "",  # the number in the project's file
        "image_built": _image_built(),
        "base": launch.runtime() if able else 0,  # the image as a plain count: what it offers the app's code
        "base_name": versions.base(launch.runtime(), fix=launch.fix()) if able else "",  # base-2026.1
        "base_fix": base_fix,  # base-2026.1.1 when this image lacks that fix: to bring by hand, and no update waits for it
        "base_latest": known and runs_it and not base_fix,  # the Base the latest release asks for; False also when that is not known
        "needs_base": needs if needs_image else 0,  # the Base the latest release needs, 0 when it does not say
        "needs_base_name": versions.base(needs, _text(info.get("base"), 10)) if needs_image and needs else "",
        "needs_image": needs_image,  # the latest release
        "large_change": large,  # the last large change between this version and the latest one
        "skipped": _text(skipped.get(latest), 20) if is_newer else "",  # the latest release: "failed" here, or "left" (went back from it)
        "previous": previous,
        "data_from": backup.data_from,  # a newer version that used this data before this one
        "trial": trial,
        "step": step,
        "result": result,
        "old_task": _old_task(),
        "can_update": idle and is_newer and not needs_image and config.METADATA_ONLINE,
        "can_go_back": idle and bool(previous),
    }
