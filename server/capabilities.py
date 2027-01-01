"""
wax-player: what a device can do, and what of it is on now
Found out from the device, never assumed from its name. Three questions for each: can the model do it, is it on now, and
if not, why. A model can have a volume that its owner turned off in the device's own settings (a CXN100 feeding an
amplifier): UPnP still lists SetVolume and even tells a level, and a change is refused.

Where the answers come from:
  volume     SetVolume in the device's list of actions. Cambridge devices say whether it is on (StreamMagic zone/state, read at
             every poll). Any other device shows it: a change refused, or two changes that moved nothing. Kept for a day,
             until the next start, or until "Try again".
  levelling  a volume that is on, and that the device tells in dB (server/levelling.py)
  standby    StreamMagic
  gapless, seek, formats  the lists of actions and of formats: what the device says, not a proof
Nothing here is asked with a player's lock held: `look` asks (at a poll, or in the background), the others only read.
"""

from __future__ import annotations

import threading
import time

from server import renderers, sonos, streammagic
from server.upnp.device import AVT, CM, RC, Device, UpnpError, action_names

REFUSED_FOR = 24 * 3600.0  # seconds a refused volume counts as off
LOOK_AGAIN = 600.0  # seconds before a device that did not answer is asked again
MISSES = 2  # volume changes in a row that moved nothing
FORMATS = {
    "flac": ("audio/flac", "audio/x-flac"),
    "mp3": ("audio/mpeg", "audio/mp3", "audio/x-mp3"),
    "wav": ("audio/wav", "audio/x-wav", "audio/wave"),
    "aiff": ("audio/aiff", "audio/x-aiff"),
    "aac": ("audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp", "audio/x-aac", "audio/mp4a-latm"),
}

_lock = threading.Lock()
_facts: dict[str, dict] = {}  # udn -> {"volume", "gapless", "seek": bool or None, "formats": list or None}
_look_at: dict[str, float] = {}  # udn -> not asked again before
_refused: dict[str, float] = {}  # udn -> until when its volume counts as off
_missed: dict[str, int] = {}


def _browser(dev: Device) -> bool:
    return dev.udn.startswith("browser:")


def look(dev: Device) -> None:
    """Read the device's lists, once (again after a while when it did not answer)."""
    if _browser(dev):
        return
    with _lock:
        if time.time() < _look_at.get(dev.udn, 0):
            return
        _look_at[dev.udn] = time.time() + LOOK_AGAIN
    rc, avt = action_names(dev, RC), action_names(dev, AVT)
    formats = _formats(dev)
    facts = {
        "volume": "SetVolume" in rc if rc else None,
        "gapless": "SetNextAVTransportURI" in avt if avt else None,
        "seek": "Seek" in avt if avt else None,
        "formats": formats,
    }
    with _lock:
        _facts[dev.udn] = {**_facts.get(dev.udn, {}), **{k: v for k, v in facts.items() if v is not None}}
        if avt and (rc or not dev.has(RC)) and (formats is not None or not dev.has(CM)):
            _look_at[dev.udn] = float("inf")


def look_soon(devices: list[Device]) -> None:
    """The same in the background, for devices no player follows."""
    with _lock:
        due = [d for d in devices if not _browser(d) and time.time() >= _look_at.get(d.udn, 0)]
    for dev in due:
        threading.Thread(target=look, args=(dev,), name="capabilities", daemon=True).start()


def _formats(dev: Device) -> list[str] | None:
    """The library's formats the device says it plays; None when it does not say."""
    if not dev.has(CM):
        return None
    try:
        sink = dev.call(CM, "GetProtocolInfo").get("Sink", "")
    except UpnpError:
        return None
    types = {p[2].split(";")[0].strip().lower() for p in (item.split(":") for item in sink.split(",")) if len(p) >= 3}
    if not types:
        return None
    return list(FORMATS) if "*" in types or "audio/*" in types else [f for f, mimes in FORMATS.items() if types & set(mimes)]


# ── volume ────────────────────────────────────────────────


def volume_refused(udn: str) -> None:
    with _lock:
        _refused[udn] = time.time() + REFUSED_FOR


def volume_moved(udn: str, moved: bool) -> None:
    """Whether the device's level followed a change. One miss says nothing: it may only be slow."""
    with _lock:
        _missed[udn] = 0 if moved else _missed.get(udn, 0) + 1
        if moved:
            _refused.pop(udn, None)
        elif _missed[udn] >= MISSES:
            _refused[udn] = time.time() + REFUSED_FOR


def try_volume_again(udn: str) -> None:
    with _lock:
        _refused.pop(udn, None)
        _missed.pop(udn, None)


def volume_off(dev: Device | None) -> str:
    """Why this device's volume cannot be changed from here: "none" (it has none), "off" (it says so), "refused" (it was tried).
    "": it can be."""
    if dev is None or not dev.has(RC):
        return "none"
    if _browser(dev):
        return ""
    with _lock:
        if _facts.get(dev.udn, {}).get("volume") is False:
            return "none"
        refused = time.time() < _refused.get(dev.udn, 0) and not sonos.room_names(dev.udn)  # a Sonos group: its other rooms may follow
    if streammagic.volume_off(dev):
        return "off"
    return "refused" if refused else ""


def levelling_off(dev: Device | None) -> str:
    """Why volume levelling can do nothing on this device: "volume", or "db" (it does not tell its volume in dB). "": it works."""
    if volume_off(dev):
        return "volume"
    return "" if dev and (_browser(dev) or streammagic.known(dev) or renderers.tells_db(dev.udn)) else "db"


def of(dev: Device) -> dict:
    """For the page."""
    with _lock:
        facts = dict(_facts.get(dev.udn, {}))
    return {
        "volume": volume_off(dev),  # "": on; else why not
        "levelling": levelling_off(dev),
        "standby": streammagic.known(dev),
        "gapless": facts.get("gapless"),  # None: not known
        "seek": facts.get("seek"),
        "formats": facts.get("formats"),
    }
