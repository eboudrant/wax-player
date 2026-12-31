"""Install new versions by itself (Settings > Updates, docs/auto-update.md). Off until the owner turns it on.

Once a minute: is it the hour, and has nothing played for an hour? Then, once a night, GitHub is asked for the latest release, and what that
release says of itself is read again and its signature checked. It is installed only when it is not a large change for the version that runs,
has been the latest one for a day (or is urgent), and did not fail here before. The launcher does the rest, as for the Update button.
"""

from __future__ import annotations

import re
import threading
import time
from datetime import datetime, timedelta

from server import backup, config, launch, player, renderers, scanner, updates

DEFAULT_TIME = "04:00"  # after the daily backup (03:30)
WINDOW = 2 * 3600  # seconds from that time: when something plays, it waits that long, then for the next night
QUIET = 3600  # nothing has played for this long
REST = 24 * 3600  # a release has to have been the latest one for this long, unless it is urgent
RETRY = 1800  # GitHub did not answer: again in the same night
TIME_RE = re.compile(r"([01]\d|2[0-3]):[0-5]\d")

_heard = time.time()  # when something last played, as far as this server knows: not before its start
_night = 0.0  # the night (its start) that is over: installed, or nothing to install
_again = 0.0


def settings() -> dict:
    s = renderers.load_settings()
    at = s.get("auto_update_time")
    return {
        "on": s.get("auto_update") is True,
        "time": at if isinstance(at, str) and TIME_RE.fullmatch(at) else DEFAULT_TIME,
        "not": updates.plain(s.get("auto_update_not", "")),  # "Not this one"
        "last": s.get("auto_update_last") if isinstance(s.get("auto_update_last"), dict) else {},
    }


def save(on=None, at=None) -> None:
    global _night
    changes = {}
    if on is not None:
        if on and not available():
            raise updates.UpdateError("this server cannot update itself, or does not ask for new versions", 409)
        changes["auto_update"] = bool(on)
    if at is not None:
        if not TIME_RE.fullmatch(str(at)):
            raise updates.UpdateError("time must be HH:MM")
        changes["auto_update_time"] = str(at)
    renderers.save_settings(**changes)
    _night = 0.0  # another hour is another night


def leave(version: str) -> None:
    """ "Not this one": the latest release waits for a click, the next one does not."""
    if not updates.parse(version) or version != updates.public()["latest"]:
        raise updates.UpdateError("only the latest release can be left out", 409)
    renderers.save_settings(auto_update_not=version)


def available() -> bool:
    return bool(updates.parse(config.VERSION)) and launch.present() and not launch.off() and updates.enabled()


# ── when ──────────────────────────────────────────────────


def window(now: float, at: str) -> float:
    """The start of the last night's window before `now` (local time, so that the clocks may change)."""
    hh, mm = map(int, at.split(":"))
    day = datetime.fromtimestamp(now)
    start = day.replace(hour=hh, minute=mm, second=0, microsecond=0)
    if start.timestamp() > now:
        start = (day - timedelta(days=1)).replace(hour=hh, minute=mm, second=0, microsecond=0)
    return start.timestamp()


def next_window(after: float, at: str) -> float:
    """The first window that is open at `after`, or opens later."""
    start = window(after, at)
    if after < start + WINDOW:
        return start
    hh, mm = map(int, at.split(":"))
    return (datetime.fromtimestamp(start) + timedelta(days=1)).replace(hour=hh, minute=mm).timestamp()


def listen(now: float) -> bool:
    """Notes whether something plays; True when nothing has for an hour."""
    global _heard
    if player.anything_plays():
        _heard = now
    return now - _heard >= QUIET


def working() -> bool:
    """A scan, a backup or a restore is under way."""
    return bool(scanner.state()["running"] or backup.status()["running"] or (config.DATA_DIR / backup.PENDING / "manifest.json").is_file())


# ── what ──────────────────────────────────────────────────


def why_not(s: dict, about: dict | None, at: dict) -> str:
    """Why the latest release (`s`, updates.public()) is not installed by itself: '' when it can be. large: a large change, or a release that
    does not say, signed, what it is; base: needs a new image; failed, left: it did not start here, or the owner went back; not: "Not this one"."""
    if s["needs_image"]:
        return "base"
    if s["skipped"]:
        return s["skipped"]
    if at["not"] == s["latest"]:
        return "not"
    since = (about or {}).get("manual_since", "")
    if not (about or {}).get("signed") or not since or not s["published"] or updates.newer(since, s["current"]):
        return "large"
    return ""


def ready_at(s: dict, about: dict) -> float:
    return s["published"] + (0 if about.get("urgent") else REST)


def public(s: dict, about: dict | None) -> dict:
    """What the page shows: the switch, and what happens with the latest release."""
    at = settings()
    out = {"available": available(), "on": at["on"], "time": at["time"], "why": "", "next": 0.0, "urgent": False}
    r, last = s["result"], at["last"]
    out["last"] = bool(r and last.get("to") == r["to"] and abs(r["at"] - updates._num(last.get("at"))) < 1800)  # the last update came by itself
    if out["on"] and out["available"] and s["newer"] and not s["step"] and about:
        out["why"] = why_not(s, about, at)
        if not out["why"]:
            out["urgent"] = bool(about.get("urgent"))
            now = time.time()
            start = next_window(max(now, ready_at(s, about)), at["time"])
            out["next"] = next_window(start + WINDOW + 1, at["time"]) if start == _night else start
    return out


def tonight(now: float) -> str:
    """One look, every minute. Returns what it did, for the log and the tests: '' for nothing."""
    global _night, _again
    quiet = listen(now)
    at = settings()
    if not at["on"] or not available():
        return ""
    start = window(now, at["time"])
    if now >= start + WINDOW or start == _night or now < _again or not quiet or working():
        return ""
    if updates.check(force=True).get("error"):
        _again = now + RETRY
        return "GitHub did not answer"
    s = updates.public()
    if not s["newer"]:
        _night = start
        return "up to date"
    about = updates.about(s["latest"])  # read again, and its signature checked: what was kept of it is only for the page
    if about is None:
        _again = now + RETRY
        return "GitHub did not answer"
    why = why_not(s, about, at)
    if not why and about["runtime"] != 0 and about["runtime"] > launch.runtime():
        why = "base"
    if not why and now < ready_at(s, about):
        if ready_at(s, about) < start + WINDOW:
            _again = ready_at(s, about)  # later this night
            return ""
        why = "a day has not passed"
    if why or not s["can_update"]:
        _night = start
        return f"{s['latest']} waits: {why or 'another update is on its way'}"
    if player.anything_plays():  # somebody pressed Play while GitHub answered
        return ""
    _night = start
    renderers.save_settings(auto_update_last={"to": s["latest"], "at": now})
    print(f"  installing {s['latest']} by itself", flush=True)
    updates.request_update(s["latest"], s["latest"])
    return f"installing {s['latest']}"


def start_background() -> None:
    def loop():
        while True:
            time.sleep(60)
            try:
                tonight(time.time())
            except Exception as e:  # noqa: BLE001 - one bad night must not end the others
                print(f"  automatic updates: {e}", flush=True)

    if launch.present():
        threading.Thread(target=loop, daemon=True, name="auto-update").start()
