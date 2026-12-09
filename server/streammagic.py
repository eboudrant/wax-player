"""
wax-player: Cambridge StreamMagic local API (http://<device>/smoip/...)
UPnP only describes what wax-player itself sent to the renderer: for any other source (radio, Spotify Connect,
AirPlay, the StreamMagic app) the Evo answers NOT_IMPLEMENTED for the metadata. StreamMagic reports the device's own
playback for every source, so the player bar can show what the device is really doing, and its controls work there.
Volume goes through StreamMagic too: the Evo halves the level given to UPnP SetVolume (SetVolume 8 gives step 4,
which GetVolume then reports as 4), while zone/state?volume_percent=N sets exactly N.
Only used for devices that answer /smoip/system/info (checked once per device).
"""

from __future__ import annotations

import json
import threading
import urllib.parse

from server.upnp.device import Device, UpnpError, http_get

PORT = 80  # tests point this at a fake device
TIMEOUT = 2.0
ACTIONS = {"pause", "play", "next", "previous", "stop", "toggle"}

_known: dict[str, bool] = {}  # udn -> answers StreamMagic
_lock = threading.Lock()


def _base(dev: Device) -> str:
    return f"http://{dev.host}" if PORT == 80 else f"http://{dev.host}:{PORT}"


def _get(dev: Device, path: str) -> dict | None:
    try:
        data = json.loads(http_get(f"{_base(dev)}/smoip/{path}", timeout=TIMEOUT))
    except (OSError, ValueError, UpnpError):
        return None
    return data.get("data") if isinstance(data, dict) and isinstance(data.get("data"), dict) else None


def supported(dev: Device | None) -> bool:
    if dev is None:
        return False
    with _lock:
        if dev.udn in _known:
            return _known[dev.udn]
    ok = _get(dev, "system/info") is not None
    with _lock:
        _known[dev.udn] = ok
    return ok


def standby(dev: Device) -> bool:
    """True when the device says it is in standby (powered off, still on the network). False when it does not say."""
    return zone(dev)["standby"]


def zone(dev: Device) -> dict:
    """The device's zone in one request: standby, and its volume in dB (None when it does not say), which the VU
    meters follow like an amp's. Only read: wax-player never sets the volume from here."""
    state = _get(dev, "zone/state") if supported(dev) else None
    if state is None:
        return {"standby": False, "volume_db": None, "volume_percent": None}
    db, pct = state.get("volume_db"), state.get("volume_percent")
    number = lambda v: isinstance(v, (int, float)) and not isinstance(v, bool)  # noqa: E731
    return {
        "standby": state.get("power") is False,
        "volume_db": float(db) if number(db) and -120 <= db <= 30 else None,  # not a placeholder for "unknown"
        "volume_percent": int(pct) if number(pct) else None,  # the step wax-player sets and limits (max volume)
    }


def now_playing(dev: Device) -> dict | None:
    """What the device plays right now, from any source; None when it does not say (or is not StreamMagic)."""
    if not supported(dev):
        return None
    ps = _get(dev, "zone/play_state")
    if ps is None:
        return None
    md = ps.get("metadata") if isinstance(ps.get("metadata"), dict) else {}

    def num(v) -> float:
        try:
            return max(0.0, float(v))
        except (TypeError, ValueError):
            return 0.0

    source = str(md.get("name") or md.get("source") or "")
    if md.get("playback_source") and str(md["playback_source"]) not in source:
        source = f"{source} · {md['playback_source']}" if source else str(md["playback_source"])
    return {
        "state": str(ps.get("state") or ""),  # play / pause / stop / buffering / connecting ...
        "title": str(md.get("title") or md.get("station") or ""),
        "artist": str(md.get("artist") or ""),
        "album": str(md.get("album") or ""),
        "art_url": str(md.get("art_url") or ""),
        "source": source,
        "position": num(ps.get("position")),
        "duration": num(md.get("duration")),
        "encoding": str(md.get("encoding") or ""),
    }


def control(dev: Device, action: str) -> None:
    """pause / play / next / previous / stop on the device, whatever the source."""
    if action not in ACTIONS:
        raise ValueError(f"unknown action {action}")
    if not supported(dev):
        raise UpnpError(f"{dev.name} cannot be controlled for this source")
    q = urllib.parse.urlencode({"action": action})
    try:
        http_get(f"{_base(dev)}/smoip/zone/play_control?{q}", timeout=TIMEOUT)
    except OSError as e:
        raise UpnpError(f"{dev.name} did not take {action}: {e}") from None


def set_volume(dev: Device, volume: int) -> None:
    """Volume 0-100, as the device and its own app show it."""
    q = urllib.parse.urlencode({"volume_percent": max(0, min(100, int(volume)))})
    try:
        http_get(f"{_base(dev)}/smoip/zone/state?{q}", timeout=TIMEOUT)
    except OSError as e:
        raise UpnpError(f"{dev.name} did not take the volume: {e}") from None
