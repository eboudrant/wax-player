"""
wax-player: certified models
server/devices.json comes with each version: the models whose device test reports were read and accepted on GitHub, a copy of devices.json
in eboudrant/wax-player-certified (docs/device-certification.md, tools/device_list.py brings it). Nothing is asked of GitHub from here, and
the list only says what to expect: what a device can do is found out from the device itself (server/capabilities.py).
"""

from __future__ import annotations

import json
from functools import lru_cache
from pathlib import Path

from server import devicereport, devicetest, renderers
from server.upnp.device import Device

LIST = Path(__file__).with_name("devices.json")
STATUS = ("certified", "limits")
FIELDS = ("key", "maker", "model", "status", "people", "firmware", "not_ok")


def problems(listed) -> list[str]:
    """What is wrong with a list; [] when it is good. For the tests and for tools/device_list.py."""
    if not isinstance(listed, dict) or not isinstance(listed.get("devices"), list):
        return ['not {"devices": [...]}']
    out, seen = [], set()
    for d in listed["devices"]:
        if not isinstance(d, dict) or set(d) != set(FIELDS):
            out.append(f"not the fields of a device: {d}")
            continue
        texts = [d["maker"], d["model"], *d["firmware"]]
        if not all(isinstance(t, str) and devicereport.WORDS.fullmatch(t) for t in texts):
            out.append(f"{d['key']}: not plain words")
        # a key can end with a model number (devicereport.SPLIT)
        elif not f"{d['key']}/".startswith(f"{devicereport.key(d['maker'], d['model'])}/"):
            out.append(f"{d['key']}: not the key of {d['maker']} {d['model']}")
        if d["status"] not in STATUS or type(d["people"]) is not int or d["people"] < 1:
            out.append(f"{d['key']}: status or people")
        if any(s not in devicetest.STEPS or v not in devicetest.VALUES for s, v in d["not_ok"].items()):
            out.append(f"{d['key']}: steps")
        if d["key"] in seen:
            out.append(f"{d['key']}: twice")
        seen.add(d["key"])
    return out


@lru_cache(maxsize=1)
def _models() -> dict[str, dict]:
    try:
        return {d["key"]: d for d in json.loads(LIST.read_text(encoding="utf-8"))["devices"]}
    except (OSError, ValueError, KeyError, TypeError) as e:
        print(f"  the list of certified devices could not be read: {e}", flush=True)
        return {}


def of(dev: Device) -> dict | None:
    """The model's certificate, for the page. None: not certified (yet), or a browser."""
    if dev.udn.startswith("browser:"):
        return None
    maker, model = (devicereport.words(t, dev.name) for t in (dev.manufacturer, dev.model))
    d = _models().get(devicereport.key(maker, model, devicereport.words(dev.model_number)))
    if not d:
        return None
    return {
        **{k: d[k] for k in ("status", "people", "firmware", "not_ok")},
        "url": f"https://github.com/{devicereport.REPO}",  # its table, with the reports
    }


def ask(dev: Device) -> bool:
    """Whether to offer the test for this device in the picker: not certified, not tested here, and the offer not closed."""
    if dev.udn.startswith("browser:") or of(dev) or devicetest.last(dev.udn):
        return False
    closed = renderers.load_settings().get("devicetest_closed")
    return not (isinstance(closed, list) and dev.udn in closed)


def close_ask(udn: str) -> None:
    closed = renderers.load_settings().get("devicetest_closed")
    closed = closed if isinstance(closed, list) else []
    if udn not in closed:
        renderers.save_settings(devicetest_closed=[*closed, udn])
