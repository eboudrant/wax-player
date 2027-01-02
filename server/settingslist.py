"""The simple settings as a list (GET /api/settings): what each is called, what it may be, what it is now and where a change goes.

For clients: they draw what is listed, so a new setting shows in a client that was made before it. What a page of Settings needs beyond that
(the folders, the backups, a device test) is a screen of the client's own, on the page of the same id. The names and texts are in settingslist.json;
here is only what changes: the values, and why one cannot be changed now. The web page has its own (static/js/settings.js).

kind: switch (true, false), choice (one of `choices`), range (a slider: min, max, step), number (typed), time ("HH:MM").
says: how a number is said: for that very number, else "+" or "-" by its sign, "{}" being the number without it.
large: of use in a large window only (the meters). off: why it cannot be changed now, "" when it can.
Not listed: the switch for podcasts (/api/settings/podcasts), which would do nothing in a client that has none. One that has them asks for it itself.
A change is a POST to `path` with `with` and {field: the value}; then the list is asked again. A choice with `ask` is confirmed first."""

from __future__ import annotations

import json
from pathlib import Path

from server import autoupdate, backup, config, history, scanner, streamed, updates

PAGES = json.loads((Path(__file__).parent / "settingslist.json").read_text(encoding="utf-8"))
EMPTY = {"help": "", "words": "", "choices": [], "min": 0, "max": 0, "step": 0, "says": {}, "large": False, "off": "", "with": {}}
NOT_ADMIN = "Only an admin can change this."
NOT_HOME = "Can only be changed from your home network."
VOLUME_OFF = {
    "none": "This device has no volume to change from here: use the amplifier it plays through.",
    "off": "Volume is turned off in this device's own settings.",
    "refused": "This device did not take a volume change. It may be turned off in its own settings.",
}
LEVELLING_OFF = {"volume": "Needs a volume that can be changed from here."}
NO_DB = "Not available: this device does not tell its volume in dB."


def _device(r: dict) -> tuple[dict, dict]:
    """A device's values, and what is off. Without a value, a setting is not listed."""
    can, meters = r.get("capabilities") or {}, r["meters"]
    values = {
        "max_volume": r["max_volume"],
        "levelling": r["levelling"],
        "meter_delay": meters["delay_ms"],
        "meter_sensitivity": meters["sensitivity"],
        "meter_power": meters["power_w"],
    }
    if r.get("power"):
        values["idle_sleep"] = r["idle_sleep"]
    volume, levelling = can.get("volume", ""), can.get("levelling", "")
    return values, {"max_volume": VOLUME_OFF.get(volume, ""), "levelling": LEVELLING_OFF.get(levelling, NO_DB) if levelling else ""}


def _own(queue_mode: str) -> tuple[dict, dict, dict]:
    """The server's values, what is off, and the questions before a choice: {id: {value: question}}."""
    b, u, h = backup.settings(), updates.public(), history.usage()
    values = {
        "queue_mode": queue_mode,
        "scan_check": scanner.check_minutes(),
        "history_limit": h["limit_mb"],
        "backup_daily": b["local_on"],
        "backup_time": b["time"],
        "backup_keep": b["keep"],
        "backup_library": b["include_library"],
        "update_check": u["check"]["on"] and not u["check"]["offline"],
    }
    small = streamed.public()
    values["small_stream"] = small["on"]
    off = {"small_stream": small["off"]}
    if u["check"]["locked"]:
        off["update_check"] = "Turned off for this server (UPDATE_CHECK=0)."
    elif u["check"]["offline"]:
        off["update_check"] = config.stays_offline("To look for new versions")
    if u["self_update"] and u["release"]:
        night = autoupdate.settings()
        values["update_auto"] = night["on"] and autoupdate.available()
        if values["update_auto"]:
            values["update_time"] = night["time"]
        elif not autoupdate.available():
            off["update_auto"] = "Needs “Tell me about new versions”."
    gone = {mb: h["listens"] - int(mb * 1e6 / history.ROW_BYTES) for mb in history.LIMITS_MB if mb}
    ask = {"history_limit": {mb: f"This removes your {n:,} oldest listens." for mb, n in gone.items() if n > 0}}
    return values, off, ask


def _filled(settings: list[dict], values: dict, off: dict, ask: dict, extra: dict, at_home: bool, admin: bool) -> list[dict]:
    out = []
    for s in settings:
        if s["id"] not in values:
            continue
        questions = ask.get(s["id"], {})
        choices = [{"help": "", "ask": questions.get(c["value"], ""), **c} for c in s.get("choices", [])]
        why = NOT_ADMIN if not admin else NOT_HOME if s.get("home") and not at_home else off.get(s["id"], "")
        out.append({**EMPTY, **{k: v for k, v in s.items() if k != "home"}, "choices": choices, "value": values[s["id"]], "off": why, "with": extra})
    return out


def answer(devices: list[dict], queue_mode: str, at_home: bool, admin: bool = True) -> dict:
    """`devices`: as /api/renderers lists them."""
    values, off, ask = _own(queue_mode)
    pages = []
    for page in PAGES:
        groups = []
        for g in page["groups"]:
            if g.get("each") == "device":
                for r in devices:
                    its, its_off = _device(r)
                    about = " ".join(x for x in (r["manufacturer"], r["model"]) if x)
                    groups.append(
                        {
                            "name": r["name"],
                            "about": about,
                            "device": r["udn"],
                            "settings": _filled(g["settings"], its, its_off, {}, {"udn": r["udn"]}, at_home, admin),
                        }
                    )
            else:
                groups.append({"name": "", "about": "", "device": "", "settings": _filled(g["settings"], values, off, ask, {}, at_home, admin)})
        pages.append({"id": page["id"], "name": page["name"], "groups": groups})
    return {"at_home": at_home, "pages": pages}
