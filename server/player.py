"""
wax-player: player engine
The queue lives on the server, so playback continues with the phone asleep. Gapless (docs/PLAN.md, Phase 0):
each time the renderer starts a track from our queue, the following one is queued with SetNextAVTransportURI and the
renderer chains on its own. Renderers without SetNext, or that stop anyway, are advanced by the server on STOPPED.
A poll thread (GetTransportInfo + GetPositionInfo, every second) follows the renderer. Queue entries have stable ids
and media URLs carry them (?e=<entry>), so the current track maps back to the queue even when a track appears twice
and after the queue is edited. Editing what comes next re-sends SetNextAVTransportURI, so gapless follows the new order.
"""

from __future__ import annotations

import hashlib
import itertools
import json
import math
import random
import re
import threading
import time
import urllib.parse
from dataclasses import dataclass
from pathlib import Path

from server import browser, config, database, history, levelling, libraries, loudness, profiles, renderers, seektime, streammagic, userdata, waveform
from server.upnp import ssdp
from server.upnp.device import AVT, RC, Device, UpnpError, action_names, hms, seconds
from server.upnp.didl import didl

MIME = {".flac": "audio/flac", ".mp3": "audio/mpeg", ".wav": "audio/wav", ".aif": "audio/aiff", ".aiff": "audio/aiff"}
POLL_SECONDS = 1.0
ACTIVE_STATES = {"play", "pause", "buffering", "connecting"}  # StreamMagic states where another source is on
REPEAT_MODES = ("off", "all", "one")
END_MARGIN = 5.0  # seconds before the end of a track where a STOPPED renderer is taken as "finished the track"
PAUSE_ENDS_LISTEN = 30 * 60  # a pause longer than this closes the listen in the history (stopped)
_entry_ids = itertools.count(1)


@dataclass
class SeekHold:
    """A seek sent to the device, shown until the device reports it: its target, when it was sent, the queue entry it
    was made in, how long the device has played since, and the last poll that looked."""

    target: float
    at: float
    index: int
    seen: float
    played: float = 0.0


@dataclass
class Entry:
    entry: int  # stable id, carried in the media URL
    track: int  # library track id
    by: str = profiles.MAIN  # the profile that put it in the queue: its listen and play are theirs (server/profiles.py)


def _entries(track_ids: list[int]) -> list[Entry]:
    """New queue entries, put there by the request's profile."""
    return [Entry(next(_entry_ids), int(t), profiles.current()) for t in track_ids]


def _reserve_entry_ids(used: list[int]) -> None:
    """New entries get ids above the restored ones, so no two entries ever share an id."""
    global _entry_ids
    _entry_ids = itertools.count(max([*used, 0]) + 1)


class PositionClock:
    """Where the track really is, to a few hundredths of a second, from positions given in whole seconds.

    The Evo reports 0:04:24 for anything from 264.0 to 264.99 s. Each reading, taken at a known time, bounds the moment
    the track started: between `at - pos - 1` and `at - pos`. The player then times its next reading for the moment the
    device's count should tick over if the track started in the middle of that window (`next_tick`): whichever second
    it reports, half the window goes. After 6 to 8 readings the position is known to a few hundredths of a second. A
    reading outside the window (a seek, a pause, another track) starts a new one. The window also widens a little with
    time, for clocks that drift apart over a long track. The VU meters use it to move with the sound."""

    DRIFT = 0.002  # seconds of widening per second (2000 ppm: far more than any clock drifts)

    def __init__(self):
        self.reset()

    def reset(self):
        self.key = None
        self.lo = self.hi = None  # bounds on the start time of the track (epoch seconds)
        self.seen = 0.0

    def observe(self, key, pos: float, at: float, spread: float = 0.0) -> None:
        """A reading: position `pos` (whole seconds or not) for track `key`, taken at `at` (+/- spread)."""
        whole = float(pos).is_integer()
        lo, hi = at - pos - (1.0 if whole else 0.0) - spread, at - pos + spread
        if self.lo is not None and key == self.key:
            grow = self.DRIFT * max(0.0, at - self.seen)
            cur_lo, cur_hi = self.lo - grow, self.hi + grow
            if lo <= cur_hi and hi >= cur_lo:  # consistent: narrow the window
                self.lo, self.hi, self.seen = max(cur_lo, lo), min(cur_hi, hi), at
                return
        self.key, self.lo, self.hi, self.seen = key, lo, hi, at

    def position(self, now: float) -> float | None:
        return None if self.lo is None else now - (self.lo + self.hi) / 2

    def spread(self) -> float | None:
        return None if self.lo is None else self.hi - self.lo

    def next_tick(self, after: float) -> float | None:
        """The first moment from `after` when the device's count ticks over, if the track started in the middle of
        the window: a reading then splits the window in two."""
        if self.lo is None:
            return None
        mid = (self.lo + self.hi) / 2
        return mid + math.ceil(after - mid)


class Player:
    def __init__(self, queue_file: Path | None = None, poll: bool = True, udn: str | None = None):
        self.lock = threading.RLock()
        self.udn = udn  # the device of this zone (None: the saved one; "": no device chosen)
        self.queue_file = queue_file  # where the queue is kept across restarts (None: not kept, e.g. in tests)
        self._saved_version = -1
        self.device: Device | None = None
        self.queue: list[Entry] = []
        self.version = 0  # bumped on every queue change, so the UI knows when to reload the list
        self.index = -1
        self.transport = "NO_MEDIA_PRESENT"
        self.position = 0.0
        self.duration = 0.0
        self.volume: int | None = None
        self.error = ""
        self._poll_error = ""  # the error the last failed poll set, cleared when the device answers again
        self.connected = False  # the last poll of the device answered
        self.standby = False  # the device says it is in standby (StreamMagic devices)
        self.external = False  # renderer playing something that is not ours (StreamMagic app, radio, ...)
        self.now: dict | None = None  # what the device says it plays when it is not ours (StreamMagic devices)
        self.user_stopped = True
        self.ended = False  # the queue played to its end: Play goes on with what was added since, or starts it over
        self.next_queued: int | None = None  # entry id already sent with SetNextAVTransportURI
        self.was_playing = False
        self.last_playing_position = 0.0  # where the renderer was at the last poll that saw it playing
        # play counting: time actually heard of the current entry, counted once per start
        self.listen_entry: int | None = None
        self.listened = 0.0
        self.counted = False
        # listening history (server/history.py): the open row of the current listen
        self.listen_id: int | None = None
        self.listen_pos = 0.0  # position of that listen at the last poll that saw it playing
        self.listen_dur = 0.0
        self.listen_heard = 0.0  # seconds heard since the row was opened
        self._listen_saved = 0.0
        self._paused_since: float | None = None
        self.history_cursor: int | None = None  # Back past the start of the queue: the history row played last
        # incognito: nothing is recorded (no history, no plays, no resume point) until it is turned off; kept across restarts
        self.incognito = bool(renderers.load_settings().get("incognito", False))
        self._quiet_entry: int | None = None  # the queue entry that started playing while incognito
        self._last_poll = time.time()
        self._wake = threading.Event()
        self._started = 0  # bumped on every start of a track: a poll begun before it is out of date
        self.clock = PositionClock()  # the precise position, for the VU meters
        self._seek_hold: SeekHold | None = None  # a seek the device has not reported yet
        self.calibrating = False  # a timing calibration has the device (server/calibrate.py): no polling meanwhile
        self.lev = levelling.Leveller(self)  # volume levelling between albums (server/levelling.py)
        self._lead = 0.02
        self.volume_db: float | None = None  # the device's volume in dB, when it says (StreamMagic, a browser)
        # repeat (off, all: the queue starts over, one: the track again) and shuffle (the tracks after the current one in
        # a random order; _original keeps the order to go back to), kept with the queue
        self.repeat = "off"
        self.shuffle = False
        self._original: list[int] | None = None
        self._load_queue()
        if poll:  # tests drive _poll() themselves
            threading.Thread(target=self._loop, name="player", daemon=True).start()

    # ── queue persistence ─────────────────────────────────

    def _load_queue(self):
        """Restore the queue saved before a restart, at the same position, paused (never starts playing by itself)."""
        if not self.queue_file:
            return
        try:
            saved = json.loads(self.queue_file.read_text())
        except (OSError, ValueError):
            return
        paths = [p for p in saved.get("paths", []) if isinstance(p, str)]
        saved_entries = saved.get("entries")
        if not (isinstance(saved_entries, list) and len(saved_entries) == len(paths) and all(isinstance(e, int) for e in saved_entries)):
            saved_entries = None  # queue files from before entry ids were kept
        saved_by = saved.get("by")
        if not (isinstance(saved_by, list) and len(saved_by) == len(paths) and all(isinstance(b, str) for b in saved_by)):
            saved_by = [profiles.MAIN] * len(paths)  # queue files from before profiles: the first profile's
        ids = database.track_ids_by_path(paths)
        try:
            index = int(saved.get("index", -1))
        except (TypeError, ValueError):
            index = -1
        queue, kept_entries, kept_by, new_index = [], [], [], -1
        for i, p in enumerate(paths):
            if p in ids:
                if i == index:
                    new_index = len(queue)
                queue.append(ids[p])
                kept_by.append(profiles.chosen(saved_by[i]))  # a profile deleted since: the first one
                if saved_entries:
                    kept_entries.append(saved_entries[i])
        if saved_entries:
            # same entry ids as before the restart: the renderer may still be playing one of our URLs (?e=<entry>)
            _reserve_entry_ids(kept_entries)
            self.queue = [Entry(e, t, b) for e, t, b in zip(kept_entries, queue, kept_by, strict=True)]
        else:
            self.queue = [Entry(next(_entry_ids), t, b) for t, b in zip(queue, kept_by, strict=True)]
        self.index = new_index if new_index >= 0 else (min(index, len(queue) - 1) if queue and index >= 0 else -1)
        self.ended = saved.get("ended") is True
        self.repeat = saved.get("repeat") if saved.get("repeat") in REPEAT_MODES else "off"
        self.shuffle = saved.get("shuffle") is True
        original = saved.get("original")
        self._original = [e for e in original if isinstance(e, int)] if self.shuffle and isinstance(original, list) else None
        self.version += 1
        self._saved_version = self.version

    def _save_queue(self):
        if not self.queue_file or self.version == self._saved_version:
            return
        with self.lock:
            entries = list(self.queue)
            index, version = self.index, self.version
            modes = {"repeat": self.repeat, "shuffle": self.shuffle, "original": self._original, "ended": self.ended}
        paths = database.track_paths([e.track for e in entries])
        kept = [e for e in entries if e.track in paths]
        data = {
            "udn": self.udn or "",
            "index": index,
            "paths": [paths[e.track] for e in kept],
            "entries": [e.entry for e in kept],
            "by": [e.by for e in kept],
            **modes,
        }
        tmp = self.queue_file.with_suffix(".tmp")
        try:
            tmp.parent.mkdir(parents=True, exist_ok=True)
            tmp.write_text(json.dumps(data))
            tmp.replace(self.queue_file)
            self._saved_version = version
        except OSError as e:
            self.error = f"could not save the queue: {e}"

    # ── renderer selection ────────────────────────────────

    def select(self, udn: str) -> dict:
        """Move this player to another device. The queue goes with it: what was playing goes on there from about the
        same point and the previous device stops; a paused track waits on the new device (Play resumes where it was)."""
        dev = renderers.get(udn)
        if not dev:
            raise UpnpError("renderer not found, search again")
        with self.lock:
            moved = self._hand_over() if self.device is not None and self.device.udn != udn else None
            if self.device is not dev:
                self.connected = False  # until the first poll of the new device answers
            self.device = dev
            self.error = ""
            self.next_queued = None
            if moved:
                self._take_over(moved)
        renderers.save_settings(renderer_udn=dev.udn, renderer_location=dev.location)
        self._wake.set()
        return self.state()

    def _playing_ours(self) -> bool:
        return not self.external and 0 <= self.index < len(self.queue) and self.transport in ("PLAYING", "TRANSITIONING")

    def _busy(self) -> bool:
        """The device plays something: our queue, or another source."""
        return self._playing_ours() or (self.external and (self.now or {}).get("state", "play") == "play")

    def _hand_over(self) -> dict:
        """(lock held) Give the queue away to another device: our track stops here (another source is left alone), what
        was heard stays in the history, and this player is left empty. Returns what goes on elsewhere."""
        ours = not self.external and 0 <= self.index < len(self.queue)
        mode = ""
        if ours and self.transport in ("PLAYING", "TRANSITIONING"):
            mode = "play"
        elif ours and self.transport == "PAUSED_PLAYBACK":
            mode = "pause"
        if mode and self.device:
            try:
                self.device.call(AVT, "Stop", InstanceID=0)  # the music moves: this device goes quiet
            except UpnpError:
                pass  # unreachable: nothing to stop
        moved = {
            "queue": list(self.queue),
            "index": self.index,
            "cursor": self.history_cursor,
            "at": self.position,
            "mode": mode,
            "repeat": self.repeat,
            "shuffle": self.shuffle,
            "original": self._original,
            "ended": self.ended,
        }
        self._close_listen("stopped")  # Play resumes from it
        self.listen_entry = None
        self._started += 1  # a poll still in flight is out of date
        self.queue, self.index, self.history_cursor, self.ended = [], -1, None, False
        self.version += 1
        self.transport, self.position, self.duration = "NO_MEDIA_PRESENT", 0.0, 0.0
        self.external, self.now, self.was_playing, self.user_stopped, self.next_queued = False, None, False, True, None
        return moved

    def _take_over(self, moved: dict):
        """(lock held) Take a queue handed over by _hand_over: it plays on from about the same point, or waits paused."""
        self._close_listen("stopped")
        self.listen_entry = None
        self.queue, self.index, self.history_cursor = moved["queue"], moved["index"], moved["cursor"]
        self.repeat, self.shuffle, self._original = moved.get("repeat", "off"), moved.get("shuffle", False), moved.get("original")
        self.ended = moved.get("ended", False)
        self.version += 1
        self.error, self.next_queued = "", None
        try:
            if moved["mode"] == "play":
                self._play_at(self.index)
                if moved["at"] >= 5:
                    self._seek_once_playing(moved["at"])
            elif moved["mode"] == "pause":  # the track waits on this device, stopped, and Play resumes where it was
                url, meta = self._item(self.index)
                self._dev().call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
                self._started += 1
                self.transport, self.user_stopped = "STOPPED", True
        except UpnpError as e:
            self.error = str(e)

    def restore(self):
        """Take this player's device (or the saved one) once discovery has found it."""
        udn = self.udn if self.udn is not None else renderers.load_settings().get("renderer_udn")
        if udn and not self.device and renderers.get(udn):
            self.device = renderers.get(udn)

    def _dev(self) -> Device:
        if not self.device:
            raise UpnpError("no renderer selected")
        return self.device

    # ── URLs and metadata ─────────────────────────────────

    def _base_url(self) -> str:
        if browser.is_browser(self.device):
            return ""  # the page fetches from the server it was loaded from: relative URLs
        host = config.PUBLIC_HOST or ssdp.local_ip_towards(self._dev().host)
        return f"http://{host}:{config.HTTP_PORT}"

    def _item(self, pos: int) -> tuple[str, str]:
        """(url, DIDL-Lite) for queue position pos."""
        e = self.queue[pos]
        t = database.get_track(e.track)
        if not t:
            raise UpnpError("track no longer in the library")
        album = database.get_album(t["album_id"]) or {}
        ext = "." + t["path"].rsplit(".", 1)[-1].lower()
        base = self._base_url()
        url = f"{base}/media/{t['id']}{ext}?e={e.entry}"
        art = f"{base}/art/{album['art_hash']}-800.jpg" if album.get("art_hash") else ""
        meta = didl(url, MIME.get(ext, "audio/*"), t["title"], t["artist"], album.get("title", t["album"]), art, t["duration"], item_id=str(t["id"]))
        waveform.prefetch(libraries.resolve(t["path"]), t["duration"])  # the seek bar is ready when the track starts
        return url, meta

    def _queue_pos(self, uri: str) -> int | None:
        """Queue position of the entry a media URL points to, or None if it is not (or no longer) in the queue."""
        m = re.search(r"/media/(\d+)\.\w+\?e=(\d+)", uri or "")
        if not m:
            return None
        track, entry = int(m.group(1)), int(m.group(2))
        pos = next((i for i, e in enumerate(self.queue) if e.entry == entry), None)
        if pos is not None and self.queue[pos].track == track:
            return pos
        # an entry id we do not know (queue restored from an older file): the current track if it is that track
        if 0 <= self.index < len(self.queue) and self.queue[self.index].track == track:
            return self.index
        return None

    # ── commands ──────────────────────────────────────────

    def play_tracks(self, track_ids: list[int], start: int = 0) -> dict:
        if not track_ids:
            raise UpnpError("nothing to play")
        with self.lock:
            self.queue = _entries(track_ids)
            self.version += 1
            self.history_cursor = None
            start = max(0, min(start, len(self.queue) - 1))
            if self.shuffle:  # the track asked for first, the others after it in a random order
                self._original = [e.entry for e in self.queue]
                first = self.queue.pop(start)
                random.shuffle(self.queue)
                self.queue.insert(0, first)
                start = 0
            return self._play_at(start)

    def play_album(self, album_id: int, start: int = 0, track_id: int | None = None) -> dict:
        """Play an album from position start, or from track_id when given (e.g. a search result)."""
        album = database.get_album(album_id)
        if not album:
            raise UpnpError("album not found")
        ids = [t["id"] for t in album["tracks"]]
        if track_id is not None and track_id in ids:
            start = ids.index(track_id)
        return self.play_tracks(ids, start)

    def _play_at(self, pos: int) -> dict:
        dev = self._dev()
        url, meta = self._item(pos)
        self.lev.cancel()
        self._seek_hold = None  # another track: a seek made in the previous one is over
        album = self._album_of(pos)
        if album is not None and album != self.lev.album_key:
            self.lev.album_starts(album)  # before Play: the album starts at its level
        dev.call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
        dev.call(AVT, "Play", InstanceID=0, Speed="1")
        # the renderer took the new track: the previous listen ends (skipped, or finished when it was at the end)
        self._close_listen("skipped")
        self.index, self.position, self.duration, self.next_queued = pos, 0.0, 0.0, None
        self.transport = "TRANSITIONING"  # until a poll sees the new track: a resume seek must not hit the previous one
        self.last_playing_position = 0.0
        self.listen_entry = None  # a new start of the same entry counts again
        self._started += 1
        self.user_stopped, self.external, self.error, self.ended = False, False, "", False
        self._wake.set()
        return self.state()

    def _next_pos(self) -> int | None:
        """(lock held) The queue position that plays after the current one: the next, the first again (repeat all), the
        same one (repeat one), or None at the end."""
        if not 0 <= self.index < len(self.queue):
            return None
        if self.repeat == "one":
            return self.index
        if self.index + 1 < len(self.queue):
            return self.index + 1
        return 0 if self.repeat == "all" else None

    def _queue_next(self):
        """Send the following entry with SetNextAVTransportURI, again whenever the queue edit changed it. The same track
        again (repeat one, a queue of one) is not chained: the end-of-track fallback starts it again."""
        dev = self.device
        nxt = self._next_pos()
        if not dev or not dev.has(AVT) or "SetNextAVTransportURI" not in _actions(dev):
            return
        wanted = self.queue[nxt].entry if nxt is not None and nxt != self.index else None
        if wanted == self.next_queued:
            return
        current = self.queue[self.index].entry if 0 <= self.index < len(self.queue) else None
        if wanted is None and self.next_queued in (None, current):
            self.next_queued = None  # natural end of the queue: nothing was queued beyond it, nothing to clear
            return
        try:
            if wanted is None:  # the next entry was removed: clear it on the renderer
                dev.call(AVT, "SetNextAVTransportURI", InstanceID=0, NextURI="", NextURIMetaData="")
            else:
                url, meta = self._item(nxt)
                # some renderers (the Evo) add a next track to their own queue instead of replacing the one they have:
                # never send the one they already have next (after a restart, a second Play), or it plays twice
                if self._renderer_next(dev) != url:
                    dev.call(AVT, "SetNextAVTransportURI", InstanceID=0, NextURI=url, NextURIMetaData=meta)
        except UpnpError as e:
            if wanted is not None:
                self.error = str(e)  # some renderers refuse an empty NextURI: harmless, the queue ends there anyway
        self.next_queued = wanted  # once per change; the STOPPED fallback still advances if the renderer refused

    @staticmethod
    def _renderer_next(dev) -> str | None:
        """The next track the renderer has (GetMediaInfo NextURI), or None when it does not say."""
        try:
            return dev.call(AVT, "GetMediaInfo", InstanceID=0).get("NextURI") or None
        except UpnpError:
            return None

    # ── repeat and shuffle ────────────────────────────────

    def set_repeat(self, mode: str) -> dict:
        if mode not in REPEAT_MODES:
            raise ValueError(f"repeat must be one of {', '.join(REPEAT_MODES)}")
        with self.lock:
            self.repeat = mode
            return self._edited()  # the next track may change (the first again, the same one)

    def set_shuffle(self, on: bool) -> dict:
        """On: the tracks after the current one in a random order (the one playing goes on). Off: the queue back in its
        order, from where it is."""
        with self.lock:
            if on == self.shuffle:
                return self.state()
            current = self.queue[self.index].entry if 0 <= self.index < len(self.queue) else None
            if on:
                self._original = [e.entry for e in self.queue]
                rest = self.queue[self.index + 1 :]
                random.shuffle(rest)
                self.queue[self.index + 1 :] = rest
            else:
                rank = {e: i for i, e in enumerate(self._original or [])}
                self.queue.sort(key=lambda e: rank.get(e.entry, len(rank)))  # stable: tracks added since keep their order, at the end
                self._original = None
                if current is not None:
                    self.index = next(i for i, e in enumerate(self.queue) if e.entry == current)
            self.shuffle = on
            return self._edited()

    # ── queue editing ─────────────────────────────────────

    def _edited(self) -> dict:
        self.version += 1
        if self.transport in ("PLAYING", "PAUSED_PLAYBACK", "TRANSITIONING") and not self.external:
            try:
                self._queue_next()
            except UpnpError as e:
                self.error = str(e)
        return self.state()

    def add(self, track_ids: list[int], where: str = "end") -> dict:
        """Add tracks after the current one ("next") or at the end ("end")."""
        if not track_ids:
            raise UpnpError("nothing to add")
        with self.lock:
            items = _entries(track_ids)
            at = self.index + 1 if where == "next" and self.index >= 0 else len(self.queue)
            self.queue[at:at] = items
            if self._original is not None:  # shuffled: they keep that place when the order comes back
                current = self.queue[self.index].entry if where == "next" and 0 <= self.index < len(self.queue) else None
                spot = self._original.index(current) + 1 if current in self._original else len(self._original)
                self._original[spot:spot] = [e.entry for e in items]
            return self._edited()

    def add_album(self, album_id: int, where: str = "end") -> dict:
        album = database.get_album(album_id)
        if not album:
            raise UpnpError("album not found")
        return self.add([t["id"] for t in album["tracks"]], where)

    def remove(self, pos: int) -> dict:
        with self.lock:
            if not 0 <= pos < len(self.queue):
                raise UpnpError("no such queue entry")
            if pos == self.index:
                raise UpnpError("this track is playing; skip it instead")
            del self.queue[pos]
            if pos < self.index:
                self.index -= 1
            return self._edited()

    def move(self, pos: int, to: int) -> dict:
        with self.lock:
            n = len(self.queue)
            if not (0 <= pos < n and 0 <= to < n):
                raise UpnpError("no such queue entry")
            current = self.queue[self.index].entry if 0 <= self.index < n else None
            self.queue.insert(to, self.queue.pop(pos))
            if current is not None:
                self.index = next(i for i, e in enumerate(self.queue) if e.entry == current)
            return self._edited()

    def jump(self, pos: int) -> dict:
        with self.lock:
            if not 0 <= pos < len(self.queue):
                raise UpnpError("no such queue entry")
            return self._play_at(pos)

    def clear_upcoming(self) -> dict:
        with self.lock:
            del self.queue[self.index + 1 :]
            return self._edited()

    def queue_view(self) -> dict:
        with self.lock:
            entries = list(self.queue)
            index, version = self.index, self.version
        tracks = database.get_tracks([e.track for e in entries])
        items = []
        for pos, e in enumerate(entries):
            t = tracks.get(e.track)
            if t:
                items.append({"pos": pos, "entry": e.entry, **t, "current": pos == index})
        return {"index": index, "version": version, "items": items}

    def _device_control(self, action: str) -> dict | None:
        """Another source plays (radio, Spotify...): drive the device itself when it allows it."""
        if not (self.external and streammagic.supported(self.device)):
            return None
        streammagic.control(self._dev(), action)
        return self._refresh()

    def pause(self) -> dict:
        if (done := self._device_control("pause")) is not None:
            return done
        self._dev().call(AVT, "Pause", InstanceID=0)
        return self._refresh()

    def resume(self) -> dict:
        if (done := self._device_control("play")) is not None:
            return done
        with self.lock:
            if self.transport in ("STOPPED", "NO_MEDIA_PRESENT") and self.queue:
                if self.ended:  # what was added after the end, or the queue from its start
                    return self._play_at(self._next_pos() or 0)
                pos = min(max(self.index, 0), len(self.queue) - 1)
                state = self._play_at(pos)
                at = history.resume_point(self.queue[pos].track, self.queue[pos].by)  # where this track last stopped, if part way
                if at:
                    self._seek_once_playing(at)
                return state
        self._dev().call(AVT, "Play", InstanceID=0, Speed="1")
        self.user_stopped = False
        return self._refresh()

    def set_incognito(self, on: bool) -> dict:
        """Incognito on: the current listen ends where it is (what was heard before stays), and nothing more is
        recorded. The track playing when it is turned off is not recorded either; the next one is."""
        renderers.save_settings(incognito=bool(on))
        for pl in {self, *_zones.values()}:  # one setting for every device
            with pl.lock:
                pl.incognito = bool(on)
                if pl.incognito:
                    pl._close_listen("stopped")
        return self.state()

    def dev_stop(self):
        """(lock held) Stop the renderer at the end of our queue; the last track stays the current one."""
        if self.transport not in ("STOPPED", "NO_MEDIA_PRESENT"):  # it may have stopped by itself
            self._dev().call(AVT, "Stop", InstanceID=0)
            self.transport = "STOPPED"
        self._end_of_queue()
        self._close_listen("finished")
        self._started += 1  # a poll still in flight describes the leftover

    def _end_of_queue(self):
        """(lock held) The last track is over."""
        self.user_stopped = self.ended = True
        self.version += 1  # saved with the queue

    def stop(self) -> dict:
        with self.lock:
            self.user_stopped = True
        self._dev().call(AVT, "Stop", InstanceID=0)
        return self._refresh()

    def next(self) -> dict:
        if (done := self._device_control("next")) is not None:
            return done
        with self.lock:
            if self.index + 1 < len(self.queue):
                return self._play_at(self.index + 1)
            if self.repeat != "off" and self.queue:
                return self._play_at(0)  # repeat: past the end is the start again
            raise UpnpError("end of the queue")

    def previous(self) -> dict:
        if (done := self._device_control("previous")) is not None:
            return done
        with self.lock:
            if self.external:
                return self.state()  # another source plays and the device cannot be driven: leave it alone
            if self.position > 3 and 0 <= self.index < len(self.queue):
                return self.seek(0)
            if self.index > 0:
                return self._play_at(self.index - 1)
            # the start of the queue: go on into the history, one listen further back on each press
            current = self.queue[self.index].track if 0 <= self.index < len(self.queue) else None
            before = self.history_cursor or self.listen_id
            r = history.previous_playable(before, skip_track=current)
            if not r:
                return self.seek(0) if current else self.state()
            self.queue.insert(0, Entry(next(_entry_ids), r["track_id"], profiles.current()))
            self.index += 1 if self.index >= 0 else 0
            self.version += 1
            self.history_cursor = r["id"]
            return self._play_at(0)

    def play_history(self, listen_id: int, resume: bool = False) -> dict:
        """Play a track from the history now, then go on with the queue; `resume` continues where it stopped."""
        r = history.get(listen_id)
        if not r or not r["track_id"]:
            raise UpnpError("this track is no longer in the library")
        with self.lock:
            at = self.index + 1 if 0 <= self.index < len(self.queue) else 0
            self.queue.insert(at, Entry(next(_entry_ids), r["track_id"], profiles.current()))
            self.version += 1
            state = self._play_at(at)
            if resume and r["outcome"] == "stopped" and 10 <= r["position"] < (r["duration"] or 0) - 10:
                self._seek_once_playing(r["position"])
            return state

    def _seek_once_playing(self, position: float):
        """Seek as soon as the renderer plays the track just started (a Seek right after Play is refused by some)."""
        started = self._started

        def run():
            for _ in range(40):
                time.sleep(0.25)
                if self._started != started:
                    return  # another track started meanwhile
                if self.transport == "PLAYING":
                    try:
                        self.seek(position)
                    except UpnpError:
                        pass
                    return

        threading.Thread(target=run, name="resume-seek", daemon=True).start()

    SEEK_HOLD = 6.0  # seconds a seek's target is shown while the device still reports where it was

    def seek(self, position: float) -> dict:
        dev = self._dev()
        with self.lock:
            index = self.index
            track = self.queue[index].track if 0 <= index < len(self.queue) else None
        hinted = track is not None and not dev.udn.startswith("browser:")
        if hinted:
            seektime.hint(track, float(position))  # the media server corrects a lost byte request (before: the device asks at once)
        try:
            dev.call(AVT, "Seek", InstanceID=0, Unit="REL_TIME", Target=hms(position))
        except Exception:
            if hinted:
                seektime.drop_hint(track)  # no seek: the device's next request is its own
            raise
        with self.lock:
            self.clock.reset()
            self.position = float(position)
            now = time.time()
            self._seek_hold = SeekHold(float(position), now, index, now)  # devices take a moment to report the new place
        return self._refresh()

    def _held_position(self, reported: float, playing: bool, qpos: int | None) -> float | None:
        """(lock held) The seek target, moved on by the time the device has played since, while the device still reports
        its old place in the track the seek was made in. Another track, or the hold run out: the device's own word."""
        hold = self._seek_hold
        if not hold:
            return None
        now = time.time()
        if qpos != hold.index or now - hold.at > self.SEEK_HOLD:
            self._seek_hold = None
            return None
        if playing:
            hold.played += now - hold.seen  # buffering after the seek (TRANSITIONING) does not move it on
        hold.seen = now
        expected = hold.target + hold.played
        if abs(reported - expected) <= 3.0:
            self._seek_hold = None  # the device is there
            return None
        return expected

    def set_volume(self, volume: int) -> dict:
        dev = self._dev()
        self.lev.set_at = 0.0  # the listener's own change: the next reading is the new volume, not levelling
        volume = min(int(volume), renderers.max_volume(dev.udn))  # the limit set for this device in Settings
        if streammagic.supported(dev):
            streammagic.set_volume(dev, volume)  # UPnP SetVolume on the Evo lands at half the level
        else:
            dev.call(RC, "SetVolume", InstanceID=0, Channel="Master", DesiredVolume=max(0, min(100, int(volume))))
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
        started = self._started
        began = time.time()
        info = dev.call(AVT, "GetTransportInfo", InstanceID=0)
        asked = time.time()
        pos = dev.call(AVT, "GetPositionInfo", InstanceID=0)
        answered = time.time()
        uri = pos.get("TrackURI", "")
        # not one of our URLs, or ours but not playing: ask the device itself what it plays (any source), outside the lock.
        # A device switched to another input (the Evo on Aux) keeps our paused track loaded: its UPnP side says nothing.
        ours_loaded = self._queue_pos(uri) is not None and self._is_our_host(uri)
        idle = info.get("CurrentTransportState", "") not in ("PLAYING", "TRANSITIONING")
        other = streammagic.now_playing(dev) if not ours_loaded or idle else None
        zone = streammagic.zone(dev)
        standby = zone["standby"]
        vol = None
        if dev.has(RC):
            try:
                vol = int(dev.call(RC, "GetVolume", InstanceID=0, Channel="Master").get("CurrentVolume", ""))
            except (UpnpError, ValueError):
                vol = None
        volume_db = zone["volume_db"]
        if volume_db is None and dev.udn.startswith("browser:") and vol is not None:
            volume_db = 20 * math.log10(vol / 100) if vol > 0 else -120.0  # the page's gain: what the ear gets
        if volume_db is not None and zone.get("volume_percent") is not None:
            renderers.learn_volume(dev.udn, zone["volume_percent"], volume_db)  # the device's volume curve, for levelling
        with self.lock:
            if started != self._started:
                return  # a track was started while we asked: this answer describes the previous one
            self.transport = info.get("CurrentTransportState", "")
            self.standby = standby
            self.position = seconds(pos.get("RelTime", ""))
            self.volume = vol
            self.volume_db = volume_db
            qpos = self._queue_pos(pos.get("TrackURI", ""))
            ours = qpos is not None and qpos < len(self.queue) and self._is_our_host(pos.get("TrackURI", ""))
            held = self._held_position(self.position, self.transport == "PLAYING", qpos if ours else None)
            if held is not None:
                self.position = held
            # our track loaded but paused or stopped while the device plays something else: that source is on
            taken_over = ours and other is not None and other["state"] == "play" and self.transport not in ("PLAYING", "TRANSITIONING")
            if other is not None and (not ours or taken_over):
                self.external = other["state"] in ACTIVE_STATES
                self.now = other if self.external else None
                if self.external:
                    self.position = other["position"]
            elif ours:
                self.external = False  # back on our track (also stopped): no other source any more
            elif self.transport in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK"):
                self.external = not ours and bool(pos.get("TrackURI"))
            if ours and not taken_over:
                self.now = None
            if ours and qpos != self.index:
                finished = 0 <= self.index < len(self.queue) and (self.duration <= 0 or self.last_playing_position >= self.duration - END_MARGIN)
                if finished and qpos != self._next_pos() and not self.user_stopped:
                    # the track ended and the renderer went on with a leftover of its own queue (the Evo keeps every
                    # track it was given next): our queue decides, the next of ours or, at its end, the music stops
                    nxt = self._next_pos()
                    try:
                        if nxt is not None:
                            self._play_at(nxt)
                        else:
                            self.dev_stop()
                    except UpnpError as e:
                        self.error = str(e)
                    return
                # a stopped renderer plays nothing to follow: at the end of its queue the Evo points at its first track
                if self.transport not in ("STOPPED", "NO_MEDIA_PRESENT"):
                    self.index = qpos  # the renderer moved on by itself (gapless SetNext, its own Next button)
                    self.version += 1
            if ours and qpos == self.index:
                self.duration = seconds(pos.get("TrackDuration", ""))
                if self.duration <= 0 and 0 <= self.index < len(self.queue):
                    t = database.get_track(self.queue[self.index].track)
                    self.duration = t["duration"] if t else 0  # the Evo reports 0:00:00 for WAV
            playing = self.transport == "PLAYING" and ours
            if playing and held is None:  # a held seek target is not a reading: the precise clock waits for real ones
                self.clock.observe((self.index, uri), self.position, (asked + answered) / 2, (answered - asked) / 2)
                self._lead = (asked + answered) / 2 - began  # from the start of a poll to the moment it reads the position
            else:
                self.clock.reset()
            self._count_listening(playing)
            if playing:
                self.error, self.ended = "", False
                self._queue_next()
            # fallback: the renderer stopped at the end of a track without chaining. Only at the end: a Stop from
            # the device itself (its remote, the StreamMagic app) mid-track must not start the next track.
            near_end = self.duration <= 0 or self.last_playing_position >= self.duration - END_MARGIN
            if self.transport == "STOPPED" and self.was_playing and near_end and not self.user_stopped and not self.external:
                nxt = self._next_pos()
                if nxt is not None:
                    try:
                        self._play_at(nxt)
                    except UpnpError as e:
                        self.error = str(e)
                else:
                    self._end_of_queue()
            if self.transport == "STOPPED" and self.was_playing and not near_end:
                self.user_stopped = True  # stopped on the device: stay stopped
            if playing:
                self.last_playing_position = self.position
                self._schedule_levelling()
            self.was_playing = playing
            lev_album = self._album_of(self.index) if ours else None
            lev_position = self.position
        self.lev.observe(zone.get("volume_percent") if zone.get("volume_percent") is not None else vol, volume_db, lev_album, lev_position)

    def _album_of(self, pos: int) -> str | None:
        """The key of the album at this queue position (in a set, its disc's own), for levelling."""
        if not 0 <= pos < len(self.queue):
            return None
        return database.home_key(self.queue[pos].track) or None

    def _schedule_levelling(self):
        """(lock held) The next entry starts another album: level for it when the previous album ends, as heard (the
        precise position, the device's sound delay), so the volume changes between the two albums."""
        nxt_pos = self._next_pos()
        if not self.lev.on() or nxt_pos is None or nxt_pos == self.index:
            return
        nxt = self._album_of(nxt_pos)
        if nxt is None or nxt == self._album_of(self.index):
            return
        loudness.want(nxt)  # measured before it starts, if it was not
        now = time.time()
        pos = self.clock.position(now)
        spread = self.clock.spread()
        if pos is None or spread is None or spread > 0.2 or not self.duration:
            return  # not precise yet: the next poll schedules it (or the poll that sees the new album levels it)
        delay = renderers.meter_settings(self.device.udn)["delay_ms"] / 1000
        self.lev.schedule(self.queue[nxt_pos].entry, nxt, now + (self.duration - pos) + delay)

    def _count_listening(self, playing: bool):
        """Follow the current listen: seconds heard (one play past half the track or 4 min, as before) and its row in
        the history (opened when it starts playing, saved every 30 s, closed when it ends, is skipped or stops)."""
        now = time.time()
        elapsed = max(0.0, min(now - self._last_poll, 3.0))  # a stalled poll, or the clock set back, must not count
        self._last_poll = now
        entry = self.queue[self.index] if 0 <= self.index < len(self.queue) and not self.external else None
        if (entry.entry if entry else None) != self.listen_entry:
            self._close_listen("stopped")  # the renderer moved on by itself (finished), or another source took over
            self.listen_entry, self.listened, self.counted = (entry.entry if entry else None), 0.0, False
            self._quiet_entry = None
        if not entry:
            return
        if self.incognito or self._quiet_entry == self.listen_entry:
            # incognito: the track playing then is never recorded, even if incognito is turned off before its end
            self._quiet_entry = self.listen_entry
            return
        if not playing:
            if self.listen_id is not None:
                if self._paused_since is None:  # just paused: save where, so a restart resumes from here
                    self._paused_since = now
                    history.update_listen(self.listen_id, self.listen_pos, self.listen_heard, self.counted)
                if self.transport in ("STOPPED", "NO_MEDIA_PRESENT") or now - self._paused_since > PAUSE_ENDS_LISTEN:
                    self._close_listen("stopped")
            return
        self._paused_since = None
        self.listened += elapsed
        t = None
        if self.listen_id is None and self.listen_entry != getattr(self, "_listen_missing", None):
            t = database.get_track(entry.track)
            self.listen_id = history.open_listen(entry.track, self.position, self.device.name if self.device else "", entry.by)
            if self.listen_id is None:
                self._listen_missing = self.listen_entry  # no longer in the library: do not look it up every second
            self.listen_dur = self.duration or (t["duration"] if t else 0)
            self.listen_heard, self._listen_saved = 0.0, now
        self.listen_heard += elapsed
        self.listen_pos = self.position
        if self.duration:
            self.listen_dur = self.duration
        if not self.counted:
            t = t or database.get_track(entry.track)
            if t and userdata.counts_as_play(self.listened, t["duration"]):
                self.counted = True
                userdata.record_play(entry.track, self.device.name if self.device else "", entry.by, self.listen_id)
                self._listen_saved = 0.0  # save the row now, with counted set
        if self.listen_id is not None and now - self._listen_saved >= history.SAVE_EVERY:
            history.update_listen(self.listen_id, self.listen_pos, self.listen_heard, self.counted)
            self._listen_saved = now

    def _close_listen(self, outcome: str):
        """Close the open history row: finished when it was at the end of the track, else `outcome`."""
        if self.listen_id is None:
            return
        if self.listen_dur and self.listen_pos >= self.listen_dur - END_MARGIN:
            outcome = "finished"
        try:
            if outcome == "skipped" and self.listen_heard < history.PASS_THROUGH and not self.counted:
                history.discard(self.listen_id)  # only passed through (Back, Next pressed quickly): not a listen
            else:
                history.update_listen(self.listen_id, self.listen_pos, self.listen_heard, self.counted, outcome)
        finally:
            self.listen_id, self._paused_since = None, None

    def _is_our_host(self, uri: str) -> bool:
        if uri.startswith("/media/"):
            return True  # a browser on this server (relative URL)
        try:
            at = urllib.parse.urlparse(uri)
            if at.port != config.HTTP_PORT:
                return False
        except ValueError:
            return False
        # another wax-player of the house has the same port: its music is another source, not ours
        return at.hostname == config.PUBLIC_HOST or at.hostname in ssdp.own_ips() or at.hostname == ssdp.local_ip_towards(self._dev().host)

    def _loop(self):
        while True:
            self._wake.wait(timeout=self._next_poll())
            self._wake.clear()
            self._save_queue()
            if not self.device:
                self.restore()
                continue
            fresh = renderers.get(self.device.udn)
            if fresh is not None and fresh is not self.device:
                self.device = fresh  # found again at a new address (DHCP, reboot): follow it
            if self.calibrating:
                continue  # the clicks play: the calibration times the device itself, and gives it back after
            self.poll_once()

    def poll_once(self):
        """One poll of the device; an unreachable device is "not connected" until it answers again."""
        try:
            self._poll()
            with self.lock:
                self.connected = True
                if self.error and self.error == self._poll_error:
                    self.error = ""  # the device answers again: its "unreachable" is over (an action's own error stays)
                self._poll_error = ""
        except UpnpError as e:
            with self.lock:
                self.error = self._poll_error = str(e)
                self.connected = False
        except Exception as e:  # noqa: BLE001 - never let the poll thread die
            with self.lock:
                self.error = f"player error: {e}"

    # ── state for the UI ──────────────────────────────────

    def _has_history(self) -> bool:
        """Whether the request's profile has a history to go back into."""
        seen = self.__dict__.setdefault("_history_seen", set())
        if profiles.current() not in seen and _history_exists():
            seen.add(profiles.current())  # once true, stays true (rows are only removed by the size limit)
        return profiles.current() in seen

    def zone_udn(self) -> str:
        return self.udn if self.udn is not None else (self.device.udn if self.device else "")

    def _next_poll(self) -> float:
        """Seconds to the next poll: about POLL_SECONDS, timed to narrow the position while it is not yet precise."""
        now = time.time()
        spread = self.clock.spread()
        if spread is not None and spread > 0.02:
            tick = self.clock.next_tick(now + POLL_SECONDS * 0.6)
            if tick is not None:
                return min(1.6, max(0.3, tick - now - self._lead))
        return POLL_SECONDS * random.uniform(0.9, 1.1)  # nosec B311 - timing, not security

    def _clock_json(self, playing: bool) -> dict | None:
        now = time.time()
        pos = self.clock.position(now) if playing and not self.external else None
        if pos is None:
            return None
        if self.duration:
            pos = min(pos, self.duration)
        return {"position": round(max(0.0, pos), 3), "at": now, "spread": round(self.clock.spread(), 3)}

    def state(self) -> dict:
        with self.lock:
            track = None
            if 0 <= self.index < len(self.queue) and not self.external:
                t = database.get_track(self.queue[self.index].track)
                if t:
                    album = database.get_album(t["album_id"]) or {}
                    track = {
                        "id": t["id"],
                        "title": t["title"],
                        "artist": t["artist"],
                        "album": album.get("title", t["album"]),
                        "album_id": t["album_id"],
                        "disc_no": t["album_disc"],
                        "disc_name": t["disc_name"],
                        "art_hash": album.get("art_hash", ""),
                        "duration": self.duration or t["duration"],
                        "liked": bool(database.query("SELECT 1 FROM u.likes WHERE profile = wax_profile() AND kind = 'track' AND key = ?", (t["path"],))),
                    }
            dev = self.device
            now = None
            if self.external and self.now:
                n = self.now
                now = {k: n[k] for k in ("title", "artist", "album", "source", "duration", "encoding", "state")}
                # a short key of the cover URL: the browser asks /api/player/art?v=<key>, a new cover gets a new key
                now["art"] = hashlib.sha1(n["art_url"].encode(), usedforsecurity=False).hexdigest()[:12] if n["art_url"] else ""
            if now:
                playing = now["state"] == "play"
            else:
                playing = self.transport in ("PLAYING", "TRANSITIONING") and not self.external
            return {
                "zone": self.zone_udn(),  # the device this state is about (also before it is found again)
                "renderer": dev.to_json() if dev else None,
                "transport": self.transport,
                "playing": playing,
                "external": self.external,
                "incognito": self.incognito,
                "now": now,  # the device's own playback (another source), when it tells
                "track": track,
                "position": self.position,
                "index": self.index,
                "queue_length": len(self.queue),
                "queue_version": self.version,
                "has_next": bool(now) or (not self.external and (self.index + 1 < len(self.queue) or (self.repeat != "off" and bool(self.queue)))),
                "repeat": self.repeat,  # off, all, one
                "shuffle": self.shuffle,
                # Back also goes past the start of the queue, into the history
                "has_previous": bool(now) or (not self.external and (self.index > 0 or self._has_history())),
                "volume": self.volume,
                # no volume control while the device does not answer or sleeps: a change would not be heard
                "can_volume": bool(dev and dev.has(RC)) and self.connected and not self.standby,
                "max_volume": renderers.max_volume(dev.udn) if dev else 100,
                "volume_db": self.volume_db,  # the device's own volume in dB, when it says (shown; the meters ignore it)
                "meters": renderers.meter_settings(dev.udn) if dev else dict(renderers.METER_DEFAULTS),
                "clock": self._clock_json(playing),  # the precise position at server time `at` (VU meters)
                "server_time": time.time(),
                "calibrating": self.calibrating,
                "levelling": self.lev.json(),
                "connected": bool(dev) and self.connected and not self.standby,
                "standby": bool(dev) and self.connected and self.standby,
                "error": self.error,
            }


def _history_exists() -> bool:
    return bool(database.query("SELECT 1 FROM u.listens WHERE profile = wax_profile() LIMIT 1"))


def now_art_url(pl: Player) -> str:
    with pl.lock:
        return (pl.now or {}).get("art_url", "") if pl.external else ""


_action_cache: dict[str, set[str]] = {}


def _actions(dev: Device) -> set[str]:
    """AVTransport actions (cached per device). Unknown: assume SetNext, the STOPPED fallback covers a refusal."""
    if dev.udn not in _action_cache:
        _action_cache[dev.udn] = action_names(dev, AVT) or {"SetNextAVTransportURI"}
    return _action_cache[dev.udn]


# ── zones: one player per device ──────────────────────────
# Each device has its own player (queue, what plays, the listen being recorded). How pages use them is a setting:
#   "device" (like Roon): each browser chooses its device and sees that device's queue; a browser playing for itself
#            is seen only by itself. Choosing another device while music plays takes the music along, unless that
#            device is already playing.
#   "shared" (like Spotify): one current device for every browser; choosing another one moves the queue there.

QUEUE_MODES = ("device", "shared")
POLL_ZONES = True  # tests drive the polls themselves
_zones: dict[str, Player] = {}
_zones_lock = threading.RLock()
player: Player | None = None  # tests: the player of requests that name no device (else the saved device's zone)


def queue_mode() -> str:
    mode = renderers.load_settings().get("queue_mode")
    return mode if mode in QUEUE_MODES else "device"


def set_queue_mode(mode: str, current: str = "") -> str:
    """`current`: the device of the page that changes it; going to "shared", it becomes the device of every page."""
    if mode not in QUEUE_MODES:
        raise ValueError(f"queue mode must be one of {', '.join(QUEUE_MODES)}")
    dev = renderers.get(current) if current else None
    if mode == "shared" and dev:
        renderers.save_settings(queue_mode=mode, renderer_udn=dev.udn, renderer_location=dev.location)
    else:
        renderers.save_settings(queue_mode=mode)
    return mode


def _queue_file(udn: str) -> Path:
    return config.DATA_DIR / "queues" / f"{hashlib.sha1(udn.encode(), usedforsecurity=False).hexdigest()[:16]}.json"


def zone(udn: str) -> Player:
    """The player of a device (created on first use, with the queue it had before a restart). "": no device chosen."""
    with _zones_lock:
        pl = _zones.get(udn)
        if pl is None:
            qfile = _queue_file(udn) if udn else None
            pl = Player(queue_file=qfile, poll=bool(udn) and POLL_ZONES, udn=udn)
            _zones[udn] = pl
        return pl


def _known(udn: str) -> bool:
    return udn in _zones or renderers.get(udn) is not None or _queue_file(udn).exists()


def names_changed() -> None:
    """The owner corrected an album: the pages read their queue again. Nothing is sent to a device: a renderer may add a
    next track sent twice to the one it has (_queue_next), so it shows the new names from the next track it is given."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    for pl in players:
        with pl.lock:
            pl.version += 1


def existing_zone(udn: str) -> Player | None:
    """The player of a device, if it has one (none is made)."""
    with _zones_lock:
        return _zones.get(udn)


def default_udn(client: str = "") -> str:
    """The device of a page that has not chosen one: the last network device chosen (in "shared" mode, the current one,
    a browser included)."""
    udn = str(renderers.load_settings().get("renderer_udn") or "")
    if queue_mode() == "device" and udn.startswith("browser:") and udn != browser.udn_of(client):
        return ""  # another browser: it plays for itself only
    return udn


def zone_for(client: str, wanted: str) -> Player:
    """The player a request is about: the device its page chose (X-Wax-Zone), if it may use it."""
    if player is not None and not wanted:
        return player
    if queue_mode() == "shared" or not wanted:
        return zone(default_udn(client))
    if wanted.startswith("browser:"):
        ok = bool(client) and wanted == browser.udn_of(client)  # a browser plays only for itself
    else:
        ok = _known(wanted)
    return zone(wanted if ok else default_udn(client))


def choose(client: str, current: Player, udn: str) -> dict:
    """A page chooses the device to play on (see the modes above); returns that device's state."""
    dev = renderers.get(udn)
    if not dev:
        raise UpnpError("renderer not found, search again")
    shared = queue_mode() == "shared"
    if not shared and browser.is_browser(dev) and udn != browser.udn_of(client):
        raise UpnpError("a browser plays only for itself")
    if shared:
        current = zone(default_udn(client))
    target = zone(udn)
    with target.lock:
        if target.device is not dev:
            target.device, target.connected = dev, False  # until the first poll of the device answers
    transfer(current, target, everything=shared)
    if shared or not browser.is_browser(dev):
        renderers.save_settings(renderer_udn=dev.udn, renderer_location=dev.location)
    target._wake.set()
    return target.state()


def transfer(src: Player, dst: Player, everything: bool) -> bool:
    """Move the queue from one device to another. `everything` ("shared" mode): the queue always goes, playing,
    paused or not. Otherwise only music that plays goes along, and only to a device that is not playing already."""
    if src is dst:
        return False
    if not everything:
        if dst.device:
            dst.poll_once()  # is it playing? (its player may not have polled it yet)
        with dst.lock:
            if dst._busy():
                return False
    with src.lock:
        if not (src._playing_ours() if not everything else src.queue):
            return False
        moved = src._hand_over()
    with dst.lock:
        dst._take_over(moved)
    src._wake.set()
    dst._wake.set()
    return True


def _migrate_queue_file():
    """Before zones, one queue for the server (data/queue.json): it becomes the queue of the saved device."""
    old = config.DATA_DIR / "queue.json"
    udn = str(renderers.load_settings().get("renderer_udn") or "")
    if old.exists() and udn and not _queue_file(udn).exists():
        _queue_file(udn).parent.mkdir(parents=True, exist_ok=True)
        old.replace(_queue_file(udn))


def start() -> Player:
    """At startup: the players of devices that had a queue (browsers come back when their page syncs)."""
    _migrate_queue_file()
    for f in sorted((config.DATA_DIR / "queues").glob("*.json")):
        try:
            udn = str(json.loads(f.read_text()).get("udn") or "")
        except (OSError, ValueError, AttributeError):
            continue
        if udn and not udn.startswith("browser:"):
            zone(udn)
    return get()


def get(client: str = "") -> Player:
    """The player of requests that name no device."""
    return player if player is not None else zone(default_udn(client))
