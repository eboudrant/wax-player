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
import time
import urllib.error
import urllib.parse

from server.upnp.device import Device, UpnpError, http_get

PORT = 80  # tests point this at a fake device
TIMEOUT = 2.0
POWER_TAKES = 12.0  # seconds a device has to wake up or go to standby
ACTIONS = {"pause", "play", "next", "previous", "stop", "toggle"}

WORDS = {"next": "the next track", "previous": "the previous track"}  # an action, as people say it

_known: dict[str, bool] = {}  # udn -> answers StreamMagic
_volume_off: dict[str, bool] = {}  # udn -> its own settings keep the volume off, when zone/state was last read
_ask_again: dict[str, float] = {}  # udn -> when, for a device that did not answer: it may be waking up
ASK_AGAIN = 60.0  # seconds: each try can take TIMEOUT, and this is looked at on every poll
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
        if time.time() < _ask_again.get(dev.udn, 0):
            return False
    ok = _answers(dev)
    with _lock:
        if ok is None:
            _ask_again[dev.udn] = time.time() + ASK_AGAIN
        else:
            _known[dev.udn] = ok
    return bool(ok)


def _answers(dev: Device) -> bool | None:
    """Whether the device has the StreamMagic API; None when it did not answer in time. That says nothing: an Evo asked while
    it started was taken for another brand until the next restart (its volume at half the level, no standby, no radio)."""
    try:
        data = json.loads(http_get(f"{_base(dev)}/smoip/system/info", timeout=TIMEOUT))
    except urllib.error.HTTPError as e:
        return None if e.code >= 500 else False
    except urllib.error.URLError as e:
        return False if isinstance(e.reason, ConnectionRefusedError) else None  # nothing listens there
    except (ValueError, UpnpError):
        return False  # something else answers there
    except OSError:
        return None
    return isinstance(data, dict) and isinstance(data.get("data"), dict)


def firmware(dev: Device) -> str:
    """The version of the device's software, as its maker names it; "" when it does not say."""
    info = (_get(dev, "system/info") or {}) if supported(dev) else {}
    versions = info.get("versions")
    for v in versions if isinstance(versions, list) else []:
        if isinstance(v, dict) and v.get("component") == "service-pack":
            return str(v.get("version") or "")
    return ""


def standby(dev: Device) -> bool:
    """True when the device says it is in standby (powered off, still on the network). False when it does not say."""
    return zone(dev)["standby"]


def known(dev: Device | None) -> bool:
    """`supported`, as far as it was found out: nothing is asked, so it can be called with a lock held."""
    with _lock:
        return bool(dev and _known.get(dev.udn))


def _zone_state(dev: Device) -> dict | None:
    state = _get(dev, "zone/state") if supported(dev) else None
    if state is not None:
        # pre-amp mode off in the device's settings (a streamer that feeds an amplifier): it then tells no volume at all
        off = state.get("pre_amp_mode") is False and not _number(state.get("volume_percent"))
        with _lock:
            _volume_off[dev.udn] = off
    return state


def volume_off(dev: Device) -> bool:
    """Whether the volume is turned off in the device's own settings, as last read: nothing is asked."""
    with _lock:
        return _volume_off.get(dev.udn, False)


def _number(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def is_on(dev: Device) -> bool | None:
    """On, or in standby; None when the device does not say."""
    power = (_zone_state(dev) or {}).get("power")
    return power if isinstance(power, bool) else None


def set_power(dev: Device, on: bool) -> None:
    """Wake the device, or send it to its network standby: it still answers there, so it can be woken. Returns once it says so."""
    if not supported(dev):
        raise UpnpError(f"{dev.name} cannot be put to sleep from here")
    q = urllib.parse.urlencode({"power": "ON" if on else "NETWORK"})
    failed = f"{dev.name} did not {'wake up' if on else 'go to sleep'}"
    try:
        http_get(f"{_base(dev)}/smoip/system/power?{q}", timeout=TIMEOUT)
    except OSError as e:
        raise UpnpError(f"{failed}: {e}") from None
    until = time.time() + POWER_TAKES
    while is_on(dev) is not on:
        if time.time() > until:
            raise UpnpError(failed)
        time.sleep(0.3)


def zone(dev: Device) -> dict:
    """The device's zone in one request: standby, and its volume in dB (None when it does not say), which the VU
    meters follow like an amp's. Only read: wax-player never sets the volume from here."""
    state = _zone_state(dev)
    if state is None:
        return {"standby": False, "volume_db": None, "volume_percent": None}
    db, pct = state.get("volume_db"), state.get("volume_percent")
    return {
        "standby": state.get("power") is False,
        "volume_db": float(db) if _number(db) and -120 <= db <= 30 else None,  # not a placeholder for "unknown"
        "volume_percent": int(pct) if _number(pct) else None,  # the step wax-player sets and limits (max volume)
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
    except urllib.error.HTTPError as e:  # it answered, and said no
        refused = UpnpError(f"{dev.name} refused {WORDS.get(action, action)} for what it plays now")
        refused.status = e.code
        raise refused from None
    except OSError as e:
        raise UpnpError(f"{dev.name} did not take {action}: {e}") from None


def set_volume(dev: Device, volume: int) -> None:
    """Volume 0-100, as the device and its own app show it."""
    q = urllib.parse.urlencode({"volume_percent": max(0, min(100, int(volume)))})
    try:
        http_get(f"{_base(dev)}/smoip/zone/state?{q}", timeout=TIMEOUT)
    except OSError as e:
        raise UpnpError(f"{dev.name} did not take the volume: {e}") from None
