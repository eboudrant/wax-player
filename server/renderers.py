"""
wax-player: renderer registry
Finds MediaRenderers on the LAN three ways, because devices differ:
  1. SSDP M-SEARCH (most renderers, e.g. a Cambridge CXN100)
  2. SSDP NOTIFY listener (the Evo 150 SE does not answer M-SEARCH but announces itself)
  3. StreamMagic probe: GET http://<ip>/smoip/system/info on the local /24, for Cambridge devices that stay quiet
Only devices matching RENDERER_FILTER are listed (default empty: every MediaRenderer; e.g. "cambridge").
The selected renderer is remembered in data/settings.json.
"""

from __future__ import annotations

import contextlib
import ipaddress
import json
import math
import os
import shutil
import threading
import time
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from server import config, sonos
from server.upnp import ssdp
from server.upnp.device import AVT, MEDIA_RENDERER, Device, Elsewhere, UpnpError, http_get, load

SETTINGS_FILE = config.DATA_DIR / "settings.json"

_lock = threading.RLock()
_devices: dict[str, Device] = {}  # udn -> device
_seen_at: dict[str, float] = {}  # udn -> last time seen
MOST_REJECTED = 500  # anybody at home can announce a new address each second
_rejected: dict[str, float] = {}  # location -> not asked again before this time (see the two delays below)
_state = {"searching": False, "last_search": 0.0, "listener_error": ""}

NOT_MATCHING_HOLD = 600.0  # seconds: it answered, and is not a renderer for us
UNREACHABLE_HOLD = 10.0  # it did not answer: short, as a device that is waking up announces itself again
RETRY_SECONDS = 15.0  # the saved device is asked for this often until it answers
RETRY_SEARCH, RETRY_SEARCH_MAX = 300.0, 3600.0  # and the whole network searched, less and less often (a new address)


# ── settings ──────────────────────────────────────────────


_known = {"file": None, "text": ""}  # the settings last read or written, and whose: what a damaged file is put right with


def _read(file: Path) -> tuple[dict, str]:
    """(settings, their text). ValueError when the file is damaged."""
    text = file.read_text()
    s = json.loads(text)
    if not isinstance(s, dict):
        raise ValueError("not a JSON object")
    return s, text


def _copy_file() -> Path:
    return SETTINGS_FILE.with_name(f"{SETTINGS_FILE.name}.bak")


def _last_good() -> dict | None:
    """The settings as they last were: from memory, else the copy beside the file. None: neither is there."""
    if _known["file"] == SETTINGS_FILE:
        return json.loads(_known["text"])
    try:
        return _read(_copy_file())[0]
    except (OSError, ValueError):
        return None


def _write(file: Path, text: str) -> None:
    """All of it or nothing, also when the power goes."""
    _written_beside(file, text).replace(file)


def _written_beside(file: Path, text: str) -> Path:
    tmp = file.with_name(f"{file.name}.tmp")
    with open(tmp, "w") as f:
        f.write(text)
        f.flush()
        os.fsync(f.fileno())
    return tmp


def _keep_copy(text: str) -> None:
    try:
        _write(_copy_file(), text)
    except OSError as e:
        print(f"  no copy of the settings could be kept: {e}", flush=True)


_later = 0.0


def _put_right(error: ValueError) -> dict:
    """(lock held) The file is damaged: set aside, never written over, and the last good settings take its place. When the disk does not take
    them, it is tried again in a minute: this is asked many times a second."""
    global _later
    good = _last_good()
    if good is not None and time.monotonic() < _later:
        return good
    aside = SETTINGS_FILE.with_name(f"{SETTINGS_FILE.name}.damaged-{time.strftime('%Y%m%d-%H%M%S')}")
    then = "the last good settings are back" if good is not None else "no copy to go back to"
    try:
        # written before the damaged one goes: a full disk would leave no file at all, which means no settings
        new = _written_beside(SETTINGS_FILE, json.dumps(good, indent=2)) if good is not None else None
        if new:
            shutil.copyfile(SETTINGS_FILE, aside)
            new.replace(SETTINGS_FILE)  # at once: there is a file at every moment
        else:
            SETTINGS_FILE.replace(aside)
        print(f"  {SETTINGS_FILE.name} is damaged ({error}): kept as {aside.name}, {then}", flush=True)
    except OSError as e:
        _later = time.monotonic() + 60
        with contextlib.suppress(OSError):
            aside.unlink(missing_ok=True)
        print(f"  {SETTINGS_FILE.name} is damaged ({error}) and could not be put right yet: {e}", flush=True)
    return good or {}


def _load() -> dict:
    """The settings; {} only when there is no file. OSError when it cannot be read and nothing is known of it."""
    with _lock:
        try:
            s, text = _read(SETTINGS_FILE)
        except FileNotFoundError:
            return {}
        except OSError:
            good = _last_good()
            if good is None:
                raise
            return good
        except ValueError as e:
            return _put_right(e)
        _known.update(file=SETTINGS_FILE, text=text)
        return s


def load_settings() -> dict:
    try:
        return _load()
    except OSError as e:
        print(f"  {SETTINGS_FILE.name} cannot be read: {e}", flush=True)
        return {}


saves = 0  # how often, since the start (server/news.py)


def save_settings(**changes) -> dict:
    """OSError when the settings on the disk cannot be read and are not known: a save would lose them."""
    global _later, saves
    with _lock:
        _later = 0.0  # a damaged file is set aside first
        s = _load()
        if _later:
            raise OSError(f"{SETTINGS_FILE.name} is damaged and could not be put right yet: nothing is written over it")
        s.update(changes)
        text = json.dumps(s, indent=2)
        _write(SETTINGS_FILE, text)
        _known.update(file=SETTINGS_FILE, text=text)
        saves += 1
        _keep_copy(text)
        return s


def keep_settings_copy() -> None:
    """At start: a copy beside the file, for settings saved before there was one, or changed by hand."""
    if load_settings() and _known["file"] == SETTINGS_FILE:
        _keep_copy(_known["text"])


def said(udn: str) -> str:
    """A client as it knows itself: outside it is a device of its own (browser.udn_of), with the settings that it has at home (not levelling)."""
    return udn.partition("@")[0] if udn.startswith("browser:") else udn


def max_volume(udn: str) -> int:
    """Highest volume wax-player sets on this device (100: no limit). Other controls (the knob, the app) are free."""
    v = load_settings().get("max_volume", {}).get(said(udn), 100)
    return v if isinstance(v, int) and 1 <= v <= 100 else 100


def set_max_volume(udn: str, value: int) -> int:
    value = int(value)
    if not 1 <= value <= 100:
        raise ValueError("max volume must be between 1 and 100")
    with _lock:
        limits = dict(load_settings().get("max_volume", {}))
        if value == 100:
            limits.pop(udn, None)
        else:
            limits[udn] = value
        save_settings(max_volume=limits)
    return value


# Sleep when idle: a device with a standby (StreamMagic) goes to it after so many minutes without sound from wax-player or any
# other source. Its own power-down does not do it while it is asked what it plays: wax-player asks every second (server/player.py).
IDLE_SLEEP = (0, 10, 20, 30, 60, 120)  # minutes; 0: never
IDLE_SLEEP_DEFAULT = 20


def idle_sleep(udn: str) -> int:
    v = load_settings().get("idle_sleep", {}).get(said(udn), IDLE_SLEEP_DEFAULT)
    return v if v in IDLE_SLEEP else IDLE_SLEEP_DEFAULT


def set_idle_sleep(udn: str, minutes) -> int:
    if minutes not in IDLE_SLEEP or isinstance(minutes, bool):
        raise ValueError(f"minutes must be one of {', '.join(map(str, IDLE_SLEEP))}")
    with _lock:
        chosen = dict(load_settings().get("idle_sleep", {}))
        chosen[udn] = minutes
        save_settings(idle_sleep=chosen)
    return minutes


# The meters show the music's own level, never the device's volume (static/js/meter-scale.js): what is kept per device
# is when the sound leaves it (delay_ms), the amplifier's rated power per channel (power_w, the blue face's watts scale)
# and how far the needles go (sensitivity, in percent: to match the device's own meters by eye).
# The faces' look follows the app's theme (appearance.py).
METER_DEFAULTS = {"delay_ms": 0, "power_w": 150, "sensitivity": 100}
METER_SENSITIVITY = (50, 130)  # percent, lowest and highest
METER_KEYS = ("delay_ms", "theme", "power_w", "sensitivity", "curve")  # saved per device; "follow_volume", of older versions, is dropped
# The volume curve (StreamMagic tells the step and its dB) serves volume levelling (levelling.py, step_for_db).
# Above the volumes seen, a volume curve flattens (the Evo: about 2 dB a step near 12%, 0.7 above 16%): beyond them the
# dB per step is never taken steeper than this, so a few low readings cannot put full scale far too high.
UPPER_DB_PER_STEP = 0.7


def _curve(udn: str) -> dict[int, float]:
    """Volumes seen on a device (StreamMagic tells the step and its dB): {step: dB}."""
    raw = load_settings().get("meters", {}).get(udn, {}).get("curve", [])
    out = {}
    for item in raw if isinstance(raw, list) else []:
        if isinstance(item, list) and len(item) == 2 and all(isinstance(v, (int, float)) for v in item):
            out[int(item[0])] = float(item[1])
    return out


def learn_volume(udn: str, step: int, db: float) -> None:
    """Note a volume step and its dB as the device reports it (saved only when new): volume levelling works out from
    these the step for a gain."""
    if not 1 <= step <= 100 or not -100 < db <= 20:
        return  # muted or at its lowest: says nothing about the curve
    with _lock:
        curve = _curve(udn)
        if curve.get(step) == round(db, 1):
            return
        curve[step] = round(db, 1)
        all_meters = dict(load_settings().get("meters", {}))
        all_meters[udn] = {**all_meters.get(udn, {}), "curve": sorted([k, v] for k, v in curve.items())}
        save_settings(meters=all_meters)


def tells_db(udn: str) -> bool:
    """Whether this device ever told its volume in dB."""
    return bool(_curve(udn))


def db_at_step(udn: str, step: int) -> float | None:
    """The device's volume in dB at a volume step. A browser's is its gain; another device's comes from the steps seen
    (between two of them a straight line; above them a flattening curve, UPPER_DB_PER_STEP at most; below them a
    steeper one). None: no step seen yet."""
    if udn.startswith("browser:"):
        return round(20 * math.log10(step / 100), 1) if step > 0 else -120.0
    curve = _curve(udn)
    if not curve:
        return None
    if step in curve:
        return curve[step]
    steps = sorted(curve)
    lower = [s for s in steps if s < step]
    upper = [s for s in steps if s > step]
    if lower and upper:  # between two steps seen: a straight line
        a, b = lower[-1], upper[0]
        db = curve[a] + (curve[b] - curve[a]) * (step - a) / (b - a)
    elif lower:  # above every step seen: the slope of the last two, at most UPPER_DB_PER_STEP
        slope = UPPER_DB_PER_STEP
        if len(lower) >= 2 and lower[-1] != lower[-2]:
            slope = max(0.2, min(UPPER_DB_PER_STEP, (curve[lower[-1]] - curve[lower[-2]]) / (lower[-1] - lower[-2])))
        db = curve[lower[-1]] + slope * (step - lower[-1])
    else:  # below every step seen: curves are steeper down there
        slope = 1.5
        if len(upper) >= 2 and upper[1] != upper[0]:
            slope = max(0.2, (curve[upper[1]] - curve[upper[0]]) / (upper[1] - upper[0]))
        db = curve[upper[0]] - slope * (upper[0] - step)
    return round(min(db, 20.0), 1)


def step_for_db(udn: str, db: float, top: int = 100) -> int | None:
    """The volume step (1..top) closest to `db` (volume levelling sets it); None when the device's dB are unknown."""
    best = None
    for step in range(1, max(1, top) + 1):
        at = db_at_step(udn, step)
        if at is None:
            return None
        if best is None or abs(at - db) < best[0]:
            best = (abs(at - db), step)
    return best[1] if best else None


def meter_settings(udn: str) -> dict:
    """VU meters of the Now Playing screen, per device: when the sound leaves the device (delay_ms, set by ear or by the
    calibration), the amplifier's rated power (power_w, the blue face's watts) and how far the needles go (sensitivity)."""
    saved = load_settings().get("meters", {}).get(said(udn), {})
    out = dict(METER_DEFAULTS)
    if isinstance(saved.get("delay_ms"), int) and -2000 <= saved["delay_ms"] <= 2000:
        out["delay_ms"] = saved["delay_ms"]
    if isinstance(saved.get("power_w"), int) and 1 <= saved["power_w"] <= 5000:
        out["power_w"] = saved["power_w"]
    low, high = METER_SENSITIVITY
    if isinstance(saved.get("sensitivity"), int) and low <= saved["sensitivity"] <= high:
        out["sensitivity"] = saved["sensitivity"]
    return out


def set_meter_settings(udn: str, **changes) -> dict:
    clean = {}
    if "delay_ms" in changes:
        v = int(changes["delay_ms"])
        if not -2000 <= v <= 2000:
            raise ValueError("delay must be between -2000 and 2000 ms")
        clean["delay_ms"] = v
    if "power_w" in changes:
        v = int(changes["power_w"])
        if not 1 <= v <= 5000:
            raise ValueError("power must be between 1 and 5000 W")
        clean["power_w"] = v
    if "sensitivity" in changes:
        v = int(changes["sensitivity"])
        low, high = METER_SENSITIVITY
        if not low <= v <= high:
            raise ValueError(f"sensitivity must be between {low} and {high} %")
        clean["sensitivity"] = v
    with _lock:
        all_meters = dict(load_settings().get("meters", {}))
        # "theme": the look these meters had before themes were global, kept for appearance.theme()
        kept = {k: v for k, v in all_meters.get(udn, {}).items() if k in METER_KEYS}
        all_meters[udn] = {**kept, **clean}
        save_settings(meters=all_meters)
    return meter_settings(udn)


def forget_old_meter_settings() -> int:
    """Take "follow_volume" (the needles following the volume, in older versions) out of the saved meter settings: the meters
    no longer read the volume. Run at start; returns how many devices had it."""
    with _lock:
        all_meters = load_settings().get("meters", {})
        if not isinstance(all_meters, dict):
            return 0
        old = [udn for udn, m in all_meters.items() if isinstance(m, dict) and "follow_volume" in m]
        if old:
            save_settings(meters={udn: {k: v for k, v in m.items() if k != "follow_volume"} if udn in old else m for udn, m in all_meters.items()})
        return len(old)


# ── registry ──────────────────────────────────────────────


def matches(dev: Device) -> bool:
    if not dev.has(AVT):
        return False
    f = config.RENDERER_FILTER.strip().lower()
    return not f or f in f"{dev.manufacturer} {dev.model} {dev.name}".lower()


def _reject(location: str, hold: float) -> None:
    now = time.time()
    with _lock:
        for old in [at for at, until in _rejected.items() if until <= now]:
            del _rejected[old]
        _rejected.pop(location, None)
        while len(_rejected) >= MOST_REJECTED:
            del _rejected[next(iter(_rejected))]
        _rejected[location] = now + hold


def add_location(location: str, force: bool = False) -> Device | None:
    """Load a description URL and register it if it is a matching renderer."""
    with _lock:
        for dev in _devices.values():
            if dev.location == location:
                _seen_at[dev.udn] = time.time()
                return dev
        if not force and time.time() < _rejected.get(location, 0):
            return None
    try:
        dev = load(location)
    except (UpnpError, OSError, ValueError) as e:
        _reject(location, UNREACHABLE_HOLD)
        if force or isinstance(e, Elsewhere):
            print(f"  renderer at {location} not usable: {e}")
        return None
    if not matches(dev):
        _reject(location, NOT_MATCHING_HOLD)
        return None
    if sonos.is_sonos(dev) and dev.room:
        dev.name = dev.room  # its own name is an address and a serial number
    with _lock:
        _devices[dev.udn] = dev
        _seen_at[dev.udn] = time.time()
    print(f"  renderer found: {dev.name} ({dev.manufacturer} {dev.model}) at {dev.host}")
    return dev


def get(udn: str) -> Device | None:
    with _lock:
        return _devices.get(udn)


def all_devices() -> list[Device]:
    with _lock:
        return sorted(_devices.values(), key=lambda d: d.name.lower())


def refresh_groups(now: bool = False) -> None:
    """Which Sonos speakers play together (server/sonos.py); nothing without one. Not under the lock: it asks a speaker."""
    for location in sonos.refresh(all_devices(), now):
        add_location(location)


def plays_for(udn: str) -> str:
    """The device that plays for this one: itself, or the leader of its Sonos group."""
    lead = sonos.leader(udn)
    return lead if lead == udn or get(lead) else udn


def status(selected: str | None = None, own: str = "", queue_mode: str = "device", queue_auto: bool = False) -> dict:
    """Devices for a page. `selected`: the device that page plays on; `own`: that browser's own device. A browser is
    listed only on its own page ("This browser"), in every mode."""
    refresh_groups()
    if selected is None:
        selected = load_settings().get("renderer_udn", "")
    selected = plays_for(selected)

    def listed(d: Device) -> bool:
        if plays_for(d.udn) != d.udn or sonos.unseen(d.udn):
            return False  # it plays with its group, which has a line
        return not d.udn.startswith("browser:") or d.udn == own

    with _lock:
        return {
            "renderers": [
                {
                    **d.to_json(),
                    "rooms": sonos.room_names(d.udn),  # a group of rooms: their names
                    "selected": d.udn == selected,
                    "last_seen": _seen_at.get(d.udn, 0),
                    "max_volume": max_volume(d.udn),
                    "idle_sleep": idle_sleep(d.udn),
                    "meters": meter_settings(d.udn),
                    "levelling": bool(load_settings().get("levelling", {}).get(d.udn)),  # server/levelling.py
                }
                for d in all_devices()
                if listed(d)
            ],
            "selected": selected,
            "queue_mode": queue_mode,
            "queue_auto": queue_auto,
            "searching": _state["searching"],
            "last_search": _state["last_search"],
            "filter": config.RENDERER_FILTER,
            "listener_error": _state["listener_error"],
        }


# ── discovery ─────────────────────────────────────────────


def streammagic_location(ip: str, timeout: float = 0.8) -> str | None:
    """Cambridge StreamMagic API -> UPnP description URL, or None if ip is not a StreamMagic device."""
    try:
        answer = json.loads(http_get(f"http://{ip}/smoip/system/info", timeout=timeout))
    except (OSError, ValueError, UpnpError):
        return None
    info = answer.get("data") if isinstance(answer, dict) else None
    udn = info.get("udn") if isinstance(info, dict) else None
    if not udn or not isinstance(udn, str):  # every address is asked: something else may answer anything
        return None
    return f"http://{ip}:8050/{urllib.parse.quote(udn)}/description.xml"


def streammagic_sweep(local_ip: str) -> set[str]:
    try:
        net = ipaddress.ip_network(f"{local_ip}/24", strict=False)
    except ValueError:
        return set()
    if not net.is_private:
        return set()
    hosts = [str(h) for h in net.hosts() if str(h) != local_ip]
    with ThreadPoolExecutor(max_workers=64) as pool:
        return {loc for loc in pool.map(streammagic_location, hosts) if loc}


def search(sweep: bool = True) -> None:
    """One discovery round (blocking): M-SEARCH, saved renderer, configured IPs, StreamMagic sweep."""
    with _lock:
        if _state["searching"]:
            return
        _state["searching"] = True
    try:
        local_ips = ssdp.lan_ips()
        with ThreadPoolExecutor(max_workers=len(local_ips)) as pool:
            locations = set().union(*pool.map(lambda ip: ssdp.msearch(MEDIA_RENDERER, timeout=3, source_ip=ip), local_ips))
        locations = {loc for loc in locations if ssdp.is_at_home(loc)}
        saved = load_settings().get("renderer_location")
        if saved:
            locations.add(saved)
        for ip in filter(None, (h.strip() for h in config.RENDERER_HOSTS.split(","))):
            loc = streammagic_location(ip, timeout=3)
            if loc:
                locations.add(loc)
        if sweep:
            for ip in local_ips:
                locations |= streammagic_sweep(ip)
        with ThreadPoolExecutor(max_workers=8) as pool:
            list(pool.map(lambda loc: add_location(loc, force=True), locations))
    finally:
        with _lock:
            _state["searching"] = False
            _state["last_search"] = time.time()


def request_search(sweep: bool = True) -> None:
    threading.Thread(target=search, kwargs={"sweep": sweep}, name="renderer-search", daemon=True).start()


def _on_notify(location: str, nt: str) -> None:
    if ("MediaRenderer" in nt or nt == "upnp:rootdevice" or "AVTransport" in nt) and ssdp.is_at_home(location):
        add_location(location)


def _saved_missing() -> str | None:
    """The description URL of the device chosen last, while it has not been found since the start: "" when only its number is known
    (server/player.py start). None: there is none, or it is here."""
    s = load_settings()
    udn = str(s.get("renderer_udn") or "")
    return None if not udn or udn.startswith("browser:") or get(udn) else str(s.get("renderer_location") or "")


def _keep_location() -> None:
    """The device chosen last is here and its place was not known: from the next start on it is asked there."""
    s = load_settings()
    dev = get(str(s.get("renderer_udn") or ""))
    if dev and not dev.udn.startswith("browser:") and not s.get("renderer_location"):
        try:
            save_settings(renderer_location=dev.location)
        except OSError as e:
            print(f"  the place of {dev.name} is not kept: {e}", flush=True)


def keep_looking(sleep=time.sleep) -> None:
    """Ask for the saved device until it answers (blocking). One search at the start is not enough: after a reboot the
    server can be up before the network is, and the device can be off or asleep at that moment."""
    waited, search_every = 0.0, RETRY_SEARCH
    while (location := _saved_missing()) is not None:
        sleep(RETRY_SECONDS)
        waited += RETRY_SECONDS
        if (add_location(location) if location else None) is None and waited >= search_every:
            waited, search_every = 0.0, min(search_every * 2, RETRY_SEARCH_MAX)
            search(sweep=True)
    _keep_location()


def start() -> None:
    """Start the NOTIFY listener, then in the background a first search, and more until the saved device is found."""
    forget_old_meter_settings()
    listener = ssdp.NotifyListener(_on_notify)
    listener.start()

    def first():
        time.sleep(0.5)
        _state["listener_error"] = listener.error
        search(sweep=True)
        keep_looking()

    threading.Thread(target=first, name="renderer-first-search", daemon=True).start()
