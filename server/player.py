"""
wax-player: player engine
The queue lives on the server, so playback continues with the phone asleep. Gapless (docs/PLAN.md, Phase 0):
each time the renderer starts a track from our queue, the following one is queued with SetNextAVTransportURI and the
renderer chains on its own. Renderers without SetNext, or that stop anyway, are advanced by the server on STOPPED.
A poll thread (GetTransportInfo + GetPositionInfo, every second) follows the renderer; media URLs carry the queue
position (?q=<n>) so the current track maps back to the queue even when a track appears twice.
"""

from __future__ import annotations

import re
import threading
import urllib.parse

from server import config, database, renderers
from server.upnp import ssdp
from server.upnp.device import AVT, RC, Device, UpnpError, action_names, hms, seconds
from server.upnp.didl import didl

MIME = {".flac": "audio/flac", ".mp3": "audio/mpeg", ".wav": "audio/wav", ".aif": "audio/aiff", ".aiff": "audio/aiff"}
POLL_SECONDS = 1.0


class Player:
    def __init__(self):
        self.lock = threading.RLock()
        self.device: Device | None = None
        self.queue: list[int] = []  # track ids
        self.index = -1
        self.transport = "NO_MEDIA_PRESENT"
        self.position = 0.0
        self.duration = 0.0
        self.volume: int | None = None
        self.error = ""
        self.external = False  # renderer playing something that is not ours (StreamMagic app, radio, ...)
        self.user_stopped = True
        self.next_queued = -1  # queue position already sent with SetNextAVTransportURI
        self.was_playing = False
        self._wake = threading.Event()
        threading.Thread(target=self._loop, name="player", daemon=True).start()

    # ── renderer selection ────────────────────────────────

    def select(self, udn: str) -> dict:
        dev = renderers.get(udn)
        if not dev:
            raise UpnpError("renderer not found, search again")
        with self.lock:
            if self.device and self.device.udn != udn:
                self.queue, self.index = [], -1
            self.device = dev
            self.error = ""
            self.next_queued = -1
        renderers.save_settings(renderer_udn=dev.udn, renderer_location=dev.location)
        self._wake.set()
        return self.state()

    def restore(self):
        """Reselect the saved renderer once discovery has found it."""
        udn = renderers.load_settings().get("renderer_udn")
        if udn and not self.device and renderers.get(udn):
            self.device = renderers.get(udn)

    def _dev(self) -> Device:
        if not self.device:
            raise UpnpError("no renderer selected")
        return self.device

    # ── URLs and metadata ─────────────────────────────────

    def _base_url(self) -> str:
        host = config.PUBLIC_HOST or ssdp.local_ip_towards(self._dev().host)
        return f"http://{host}:{config.HTTP_PORT}"

    def _item(self, pos: int) -> tuple[str, str]:
        """(url, DIDL-Lite) for queue position pos."""
        t = database.get_track(self.queue[pos])
        if not t:
            raise UpnpError("track no longer in the library")
        album = database.get_album(t["album_id"]) or {}
        ext = "." + t["path"].rsplit(".", 1)[-1].lower()
        base = self._base_url()
        url = f"{base}/media/{t['id']}{ext}?q={pos}"
        art = f"{base}/art/{album['art_hash']}-800.jpg" if album.get("art_hash") else ""
        meta = didl(url, MIME.get(ext, "audio/*"), t["title"], t["artist"], album.get("title", t["album"]), art, t["duration"], item_id=str(t["id"]))
        return url, meta

    @staticmethod
    def _queue_pos(uri: str) -> int | None:
        m = re.search(r"/media/\d+\.\w+\?q=(\d+)", uri or "")
        if not m:
            return None
        return int(m.group(1))

    # ── commands ──────────────────────────────────────────

    def play_tracks(self, track_ids: list[int], start: int = 0) -> dict:
        if not track_ids:
            raise UpnpError("nothing to play")
        with self.lock:
            self.queue = list(track_ids)
            return self._play_at(max(0, min(start, len(self.queue) - 1)))

    def play_album(self, album_id: int, start: int = 0) -> dict:
        album = database.get_album(album_id)
        if not album:
            raise UpnpError("album not found")
        return self.play_tracks([t["id"] for t in album["tracks"]], start)

    def _play_at(self, pos: int) -> dict:
        dev = self._dev()
        url, meta = self._item(pos)
        dev.call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
        dev.call(AVT, "Play", InstanceID=0, Speed="1")
        self.index, self.position, self.next_queued = pos, 0.0, -1
        self.user_stopped, self.external, self.error = False, False, ""
        self._wake.set()
        return self.state()

    def _queue_next(self):
        """Send the following track with SetNextAVTransportURI (once per position)."""
        dev = self.device
        nxt = self.index + 1
        if not dev or nxt >= len(self.queue) or self.next_queued == nxt or not dev.has(AVT):
            return
        if "SetNextAVTransportURI" not in _actions(dev):
            return
        try:
            url, meta = self._item(nxt)
            dev.call(AVT, "SetNextAVTransportURI", InstanceID=0, NextURI=url, NextURIMetaData=meta)
            self.next_queued = nxt
        except UpnpError as e:
            self.error = str(e)
            self.next_queued = nxt  # do not retry every second; the STOPPED fallback still advances

    def pause(self) -> dict:
        self._dev().call(AVT, "Pause", InstanceID=0)
        return self._refresh()

    def resume(self) -> dict:
        with self.lock:
            if self.transport in ("STOPPED", "NO_MEDIA_PRESENT") and 0 <= self.index < len(self.queue):
                return self._play_at(self.index)
        self._dev().call(AVT, "Play", InstanceID=0, Speed="1")
        self.user_stopped = False
        return self._refresh()

    def stop(self) -> dict:
        with self.lock:
            self.user_stopped = True
        self._dev().call(AVT, "Stop", InstanceID=0)
        return self._refresh()

    def next(self) -> dict:
        with self.lock:
            if self.index + 1 >= len(self.queue):
                raise UpnpError("end of the queue")
            return self._play_at(self.index + 1)

    def previous(self) -> dict:
        with self.lock:
            if self.position > 3 or self.index <= 0:
                return self.seek(0)
            return self._play_at(self.index - 1)

    def seek(self, position: float) -> dict:
        self._dev().call(AVT, "Seek", InstanceID=0, Unit="REL_TIME", Target=hms(position))
        return self._refresh()

    def set_volume(self, volume: int) -> dict:
        self._dev().call(RC, "SetVolume", InstanceID=0, Channel="Master", DesiredVolume=max(0, min(100, int(volume))))
        return self._refresh()

    # ── polling ───────────────────────────────────────────

    def _refresh(self) -> dict:
        try:
            self._poll()
        except UpnpError as e:
            self.error = str(e)
        return self.state()

    def _poll(self):
        dev = self.device
        if not dev:
            return
        info = dev.call(AVT, "GetTransportInfo", InstanceID=0)
        pos = dev.call(AVT, "GetPositionInfo", InstanceID=0)
        vol = None
        if dev.has(RC):
            try:
                vol = int(dev.call(RC, "GetVolume", InstanceID=0, Channel="Master").get("CurrentVolume", ""))
            except (UpnpError, ValueError):
                vol = None
        with self.lock:
            self.transport = info.get("CurrentTransportState", "")
            self.position = seconds(pos.get("RelTime", ""))
            self.volume = vol
            qpos = self._queue_pos(pos.get("TrackURI", ""))
            ours = qpos is not None and qpos < len(self.queue) and self._is_our_host(pos.get("TrackURI", ""))
            if self.transport in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK"):
                self.external = not ours and bool(pos.get("TrackURI"))
            if ours and qpos != self.index:
                # the renderer moved on by itself (gapless SetNext)
                self.index, self.next_queued = qpos, max(self.next_queued, qpos)
            if ours:
                self.duration = seconds(pos.get("TrackDuration", ""))
                if self.duration <= 0 and 0 <= self.index < len(self.queue):
                    t = database.get_track(self.queue[self.index])
                    self.duration = t["duration"] if t else 0  # the Evo reports 0:00:00 for WAV
            playing = self.transport == "PLAYING" and ours
            if playing:
                self.error = ""
                self._queue_next()
            # fallback: the renderer stopped at the end of a track without chaining
            if self.transport == "STOPPED" and self.was_playing and not self.user_stopped and not self.external:
                if self.index + 1 < len(self.queue):
                    try:
                        self._play_at(self.index + 1)
                    except UpnpError as e:
                        self.error = str(e)
                else:
                    self.user_stopped = True  # end of the queue
            self.was_playing = playing

    def _is_our_host(self, uri: str) -> bool:
        try:
            return urllib.parse.urlparse(uri).port == config.HTTP_PORT
        except ValueError:
            return False

    def _loop(self):
        while True:
            self._wake.wait(timeout=POLL_SECONDS)
            self._wake.clear()
            if not self.device:
                self.restore()
                continue
            try:
                self._poll()
            except UpnpError as e:
                with self.lock:
                    self.error = str(e)
            except Exception as e:  # noqa: BLE001 - never let the poll thread die
                with self.lock:
                    self.error = f"player error: {e}"

    # ── state for the UI ──────────────────────────────────

    def state(self) -> dict:
        with self.lock:
            track = None
            if 0 <= self.index < len(self.queue) and not self.external:
                t = database.get_track(self.queue[self.index])
                if t:
                    album = database.get_album(t["album_id"]) or {}
                    track = {
                        "id": t["id"],
                        "title": t["title"],
                        "artist": t["artist"],
                        "album": album.get("title", t["album"]),
                        "album_id": t["album_id"],
                        "art_hash": album.get("art_hash", ""),
                        "duration": self.duration or t["duration"],
                    }
            dev = self.device
            return {
                "renderer": dev.to_json() if dev else None,
                "transport": self.transport,
                "playing": self.transport in ("PLAYING", "TRANSITIONING") and not self.external,
                "external": self.external,
                "track": track,
                "position": self.position,
                "index": self.index,
                "queue_length": len(self.queue),
                "has_next": self.index + 1 < len(self.queue),
                "has_previous": self.index > 0,
                "volume": self.volume,
                "can_volume": bool(dev and dev.has(RC)),
                "error": self.error,
            }


_action_cache: dict[str, set[str]] = {}


def _actions(dev: Device) -> set[str]:
    """AVTransport actions (cached per device). Unknown: assume SetNext, the STOPPED fallback covers a refusal."""
    if dev.udn not in _action_cache:
        _action_cache[dev.udn] = action_names(dev, AVT) or {"SetNextAVTransportURI"}
    return _action_cache[dev.udn]


player: Player | None = None


def get() -> Player:
    global player
    if player is None:
        player = Player()
    return player
