"""
wax-player: playing in a web browser
A browser is one more renderer: BrowserDevice answers the AVTransport and RenderingControl calls of the player engine
(server/player.py) from what the browser reports, so the queue, gapless, the history, the statistics and incognito
work as they do on a network player. The page plays with <audio> elements and syncs about once a second
(POST /api/browser/sync): it sends what it plays and gets back what it should play.

The device is the reference. A command (play, pause, seek, a new track) bumps `cmd`; a report from a page that has not
applied the latest command yet is ignored, so a report in flight never undoes a command. A report about the next URL
means the page moved on by itself at the end of a track (gapless): it becomes the current one.

A client that plays on the phone or tablet it runs on is the same kind of device: it follows the same rules (shared/cases/play-here.json), says what it is
(`kind`), and plays with its own player.

One device per browser (an id kept in its localStorage). Among the tabs of that browser, the one that selected it
plays; another tab takes over only when that one has stopped syncing (closed). Media URLs are relative: the page
fetches them from the same server it was loaded from, at home or through a tunnel.
Files are sent as they are, never converted: Chrome, Firefox and Edge do not play AIFF, so the page reads those
samples itself (static/js/pcm-player.js, Web Audio). A track the browser still cannot play is skipped, with a message.
"""

from __future__ import annotations

import hashlib
import re
import threading
import time

from server import renderers, streammagic
from server.upnp.device import AVT, MEDIA_RENDERER, RC, Device, Service, UpnpError, hms, seconds

STALE = 120.0  # seconds without a sync: the page is gone. Long: a hidden tab syncs as little as once a minute
# (Chrome slows down timers of background tabs); a page that closes says so at once (POST /api/browser/bye)
FORGET = 3600.0  # a browser that has not synced for an hour leaves the registry (unless selected)
STATES = {"PLAYING", "PAUSED_PLAYBACK", "STOPPED", "TRANSITIONING"}
KINDS = {"phone": ("Phone", "on that phone"), "tablet": ("Tablet", "on that tablet")}  # what a client plays on; else a browser
BROWSER = ("Web browser", "in that browser")
CLIENT_RE = re.compile(r"[A-Za-z0-9_-]{8,64}")

_lock = threading.Lock()


def udn_of(client: str, whose: str = "") -> str:
    """`whose`: somebody who signed in from outside. There it is a device of its own, beside the one that the same client may be at home: neither takes the
    other's music or queue, and no request may name it (is_outside): a client's id has no @."""
    return f"browser:{client}" + (f"@{hashlib.sha256(whose.encode()).hexdigest()[:16]}" if whose else "")


def is_outside(udn) -> bool:
    return isinstance(udn, str) and udn != said(udn)


def said(udn: str) -> str:
    """As the client knows itself, wherever it is."""
    return udn.partition("@")[0] if udn.startswith("browser:") else udn


def is_browser(dev: Device | None) -> bool:
    return isinstance(dev, BrowserDevice)


class BrowserDevice(Device):
    def __init__(self, client: str, name: str, whose: str = ""):
        svc = {t: Service(t, "", "") for t in (AVT, RC)}
        super().__init__(f"browser:{client}", udn_of(client, whose), name, "Web browser", "", MEDIA_RENDERER, svc)
        self.client = client
        self.where = BROWSER[1]
        self.tab = ""  # the tab that plays
        self.seen = 0.0  # last sync from that tab
        self.cmd = 0  # bumped on every command
        self.uri = ""
        self.load = 0  # bumped when a track is set: the same URL set again starts over
        self.next_uri = ""
        self.want = "STOPPED"  # what the page should do: PLAYING, PAUSED_PLAYBACK or STOPPED
        self.transport = "NO_MEDIA_PRESENT"  # what it does, as last reported (or as a command left it)
        self.position = 0.0
        self.reported_at = 0.0
        self.duration = 0.0
        self.seek_seq, self.seek_to = 0, 0.0
        self.volume: int | None = None  # the page's own level until a command sets one
        self.error = ""
        self._warned = False

    def to_json(self) -> dict:
        return {**super().to_json(), "udn": said(self.udn), "browser": True}

    @property
    def alive(self) -> bool:
        return time.time() - self.seen < STALE

    # ── the player engine's side (UPnP actions) ───────────

    def call(self, service_type: str, action: str, **args) -> dict[str, str]:
        with _lock:
            if not self.alive:
                if not self._warned:  # once per silence: the server log tells when a page stopped syncing
                    self._warned = True
                    why = "its page closed" if not self.seen else f"no sync for {time.time() - self.seen:.0f} s"
                    print(f"  {self.name}: {why} (it was {self.transport.lower()}): taken as closed")
                raise UpnpError(f"{self.name} is not answering: is wax-player still open {self.where}?")
            if action == "SetAVTransportURI":
                self.uri, self.next_uri = str(args.get("CurrentURI", "")), ""
                self.load += 1
                self.want, self.transport, self.position, self.duration, self.error = "STOPPED", "STOPPED", 0.0, 0.0, ""
            elif action == "SetNextAVTransportURI":
                self.next_uri = str(args.get("NextURI", ""))
            elif action == "Play":
                if self.transport != "PLAYING":
                    self.transport = "TRANSITIONING"  # until the page says it plays
                self.want = "PLAYING"
            elif action == "Pause":
                self.want = self.transport = "PAUSED_PLAYBACK"
            elif action == "Stop":
                self.want = self.transport = "STOPPED"
                self.position = 0.0
            elif action == "Seek":
                self.seek_seq += 1
                self.seek_to = self.position = seconds(str(args.get("Target", "")))
            elif action == "SetVolume":
                self.volume = max(0, min(100, int(args.get("DesiredVolume", 0))))
            elif action == "GetTransportInfo":
                return {"CurrentTransportState": self.transport}
            elif action == "GetPositionInfo":
                return {"TrackURI": self.uri, "RelTime": hms(self.position), "TrackDuration": hms(self.duration)}
            elif action == "GetVolume":
                return {"CurrentVolume": "" if self.volume is None else str(self.volume)}
            else:
                raise UpnpError(f"{action} is not supported {self.where}")
            if action != "SetNextAVTransportURI":
                self.cmd += 1
            return {}

    # ── the page's side ───────────────────────────────────

    def sync(self, tab: str, report: dict, claim: bool = False) -> dict:
        """A report from a page; returns what it should do. Pages of other tabs get {"active": False}."""
        now = time.time()
        with _lock:
            if claim or not self.tab or self.tab == tab or now - self.seen >= STALE:
                self.tab = tab
            if self.tab != tab:
                return {"active": False}
            self.seen = now
            self._warned = False
            if not claim and _int(report.get("cmd")) >= self.cmd:
                self._take(report)
            return {
                "active": True,
                "cmd": self.cmd,
                "uri": self.uri,
                "load": self.load,
                "position": self.position,  # where to start when the page was reloaded mid-track
                "next_uri": self.next_uri,
                "want": self.want,
                "seek": {"seq": self.seek_seq, "to": self.seek_to},
                "volume": self.volume,
            }

    def bye(self, tab: str):
        """The page that plays is closing (or reloading: it syncs again at once)."""
        with _lock:
            if tab == self.tab:
                self.seen = 0.0

    def _take(self, report: dict):
        uri = str(report.get("uri") or "")
        if uri and uri == self.next_uri and uri != self.uri:
            self.uri, self.next_uri = uri, ""  # moved on by itself at the end of the track (gapless)
        elif uri != self.uri:
            return  # about a track it was told to leave
        state = str(report.get("state") or "")
        if state == "ENDED":  # the last track of the queue ended: stopped at the end, as a renderer reports it
            self.want, state = "STOPPED", "STOPPED"
        if state in STATES:
            self.transport = state
        self.position = max(0.0, _num(report.get("position")))
        self.reported_at = time.time()  # when the page was there (timing calibration, server/calibrate.py)
        self.duration = max(0.0, _num(report.get("duration")))
        if self.volume is None and report.get("volume") is not None:
            self.volume = max(0, min(100, _int(report.get("volume"))))
        self.error = str(report.get("error") or "")[:200]


def _num(v) -> float:
    try:
        f = float(v)
    except (TypeError, ValueError):
        return 0.0
    return f if f == f and f not in (float("inf"), float("-inf")) else 0.0


def _int(v) -> int:
    return int(_num(v))


def _clean_name(name: str) -> str:
    name = re.sub(r"\s+", " ", str(name or "").encode("utf-8", "ignore").decode()).strip()[:60]
    return name or "Web browser"


def forget(udn: str) -> None:
    """Its player has ended (player.end_browser): the browser is made again when its page syncs."""
    with renderers._lock:
        if isinstance(renderers._devices.get(udn), BrowserDevice):
            renderers._devices.pop(udn)
            renderers._seen_at.pop(udn, None)


def register(client: str, name: str, kind: str = "", whose: str = "") -> BrowserDevice:
    """The device of this browser, created on its first sync (also after a restart, so the saved choice comes back)."""
    if not CLIENT_RE.fullmatch(client or ""):
        raise ValueError("bad browser id")
    udn = udn_of(client, whose)
    dev = renderers.get(udn)
    if not isinstance(dev, BrowserDevice):
        dev = BrowserDevice(client, _clean_name(name), whose)
        streammagic._known[udn] = False  # never probed as a Cambridge device
        _forget_old(keep=udn)
        with renderers._lock:
            renderers._devices[udn] = dev
            renderers._seen_at[udn] = time.time()
    dev.name = _clean_name(name)
    dev.model, dev.where = KINDS.get(kind, BROWSER)
    return dev


def _forget_old(keep: str):
    selected = renderers.load_settings().get("renderer_udn", "")
    now = time.time()
    with renderers._lock:
        for udn, d in list(renderers._devices.items()):
            if isinstance(d, BrowserDevice) and udn not in (keep, selected) and now - d.seen > FORGET:
                renderers._devices.pop(udn, None)
                renderers._seen_at.pop(udn, None)
