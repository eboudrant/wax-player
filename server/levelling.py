"""
wax-player: volume levelling between albums (album gain), through the device's own volume
Files are never changed. When an album starts, the device's volume is set to the listener's volume plus that album's
gain (server/loudness.py: loud albums down, quiet ones up a little), within the device's max volume. Within an album
(each disc of a set the owner made is one: their levels can be far apart) the volume never moves: gapless albums and continuous mixes are untouched.

The listener's volume (`base`, dB) is what the device's volume would be without levelling: the knob, the app or the
WiimKnob move it, and the next album is levelled from there. Right after wax-player set the volume (SETTLE s) a reading
corrects the gain actually applied (the device's dB per step is only estimated where it was never seen); later readings
move the base.

When an album starts: at once when wax-player starts it (before Play), at the predicted end of the previous album when
the device goes on by itself (gapless: the precise position clock and the device's sound delay time it), or when a
poll first sees it. The gain applied is kept in settings (per device), so a restart in the middle of an album does not
take the gain for the listener's volume.
"""

from __future__ import annotations

import threading
import time

from server import capabilities, loudness, renderers, streammagic
from server.upnp.device import RC, UpnpError

RETIME = 0.5  # seconds: an album's end that moved by more than this is timed again
SETTLE = 3.0  # seconds after wax-player set the volume: readings are its own change, not the knob
# What a volume reading and a gain can be. A device once reported a volume of about 21 million dB (a placeholder for
# "unknown"): taken as a reading, it became the saved gain, and every album start then set the volume to its lowest.
DB_RANGE = (-120.0, 30.0)
MIN_GAIN = -24.0  # the loudest masters need about -12 dB; the boost is capped by loudness.MAX_BOOST


def _plausible_db(db: float | None) -> bool:
    return db is not None and DB_RANGE[0] <= db <= DB_RANGE[1]


def _plausible_gain(gain: float) -> bool:
    return MIN_GAIN - 1.0 <= gain <= loudness.MAX_BOOST + 1.0


def enabled(udn: str) -> bool:
    """Off for a client outside, also when it is on for it at home: it takes its volume along, turned down already, and would be levelled twice."""
    return bool(renderers.load_settings().get("levelling", {}).get(udn, False))


def set_enabled(udn: str, on: bool) -> None:
    with renderers._lock:
        all_on = dict(renderers.load_settings().get("levelling", {}))
        if on:
            all_on[udn] = True
        else:
            all_on.pop(udn, None)
        renderers.save_settings(levelling=all_on)


def any_enabled() -> bool:
    return any(renderers.load_settings().get("levelling", {}).values())


def _saved(udn: str) -> dict:
    return renderers.load_settings().get("levelling_applied", {}).get(udn, {})


def _save(udn: str, album_key: str, gain: float) -> None:
    with renderers._lock:
        all_applied = dict(renderers.load_settings().get("levelling_applied", {}))
        all_applied[udn] = {"album_key": album_key, "gain": round(gain, 2)}
        renderers.save_settings(levelling_applied=all_applied)


class Leveller:
    """The levelling of one zone (one device)."""

    def __init__(self, pl):
        self.pl = pl
        self.album_key: str | None = None  # the album the volume is levelled for
        self.seen: tuple[int | None, str | None] = (None, None)  # the queue entry of the last reading, and its album
        self.gain = 0.0  # dB applied now (0: none)
        self.carried = False  # that gain is of the album this one was before (`_regrouped`): set anew when it is started again
        self.base: float | None = None  # the listener's volume, in dB
        self.set_at = 0.0
        self.status = "off"  # off, ready, measuring, unknown, no_volume
        self.timer_for: int | None = None  # the queue entry whose start a timer waits for
        self._timer: threading.Timer | None = None
        self._timer_at = 0.0  # when it fires
        self.lock = threading.RLock()

    def _udn(self) -> str:
        return self.pl.device.udn if self.pl.device else ""

    def on(self) -> bool:
        return bool(self.pl.device) and enabled(self._udn()) and not capabilities.levelling_off(self.pl.device)

    # ── readings ──────────────────────────────────────────

    def observe(self, step: int | None, db: float | None, album_key: str | None, position: float, entry: int | None = None) -> None:
        """A poll's reading of the device's volume, the album it plays and its queue entry."""
        self._regrouped(entry, album_key)
        if not _plausible_db(db):
            return  # no reading, or not a volume (a device's placeholder)
        with self.lock:
            if not _plausible_gain(self.gain) or (self.base is not None and not _plausible_db(self.base)):
                self.base, self.gain = None, 0.0  # a bad number from before: start again from this reading
            if self.base is None:  # first reading: after a restart, the device's volume still holds the gain set last
                saved = _saved(self._udn())
                gain = saved.get("gain", 0.0) if saved else 0.0
                if saved and self.on() and isinstance(gain, (int, float)) and _plausible_gain(gain):
                    self.gain = float(gain)
                    if album_key and saved.get("album_key") == album_key:
                        self.album_key = album_key  # the same album plays on: nothing to change
                self.base = db - self.gain
            elif time.time() - self.set_at < SETTLE:
                if _plausible_gain(db - self.base):
                    self.gain = db - self.base  # what our change really gave (the dB per step is often estimated)
            else:
                self.base = db - self.gain  # the knob, the app: the listener's new volume
        if self.on() and album_key and album_key != self.album_key and position >= 0:
            self.album_starts(album_key)  # an album the player did not start itself (another page, the device)

    def _regrouped(self, entry: int | None, album_key: str | None) -> None:
        """What plays may become part of another album while it plays (discs made one, or taken apart): its volume stays, also when the
        new album has another gain. What was timed for the next one is timed again."""
        with self.lock:
            before, self.seen = self.seen, (entry, album_key)
            if entry is None or not album_key or before[0] != entry or before[1] in (None, album_key) or self.album_key != before[1]:
                return
            self.album_key, self.carried = album_key, True
            self.cancel()
            if self.on():
                _save(self._udn(), album_key, self.gain)

    # ── changes ───────────────────────────────────────────

    def album_starts(self, album_key: str) -> None:
        """Set the device's volume for this album (the listener's volume + its gain)."""
        with self.lock:
            if not self.on():
                self.status = "off"
                return
            if self.base is None:
                self.status = "no_volume"  # the device's volume is not known yet: next album
                return
            gain, status = loudness.album_gain(album_key)
            self.status = status
            self.album_key, self.carried = album_key, False
            if gain is None:
                gain = 0.0  # not measured yet: the listener's volume as it is
            self._apply(gain, album_key)

    def nothing_to_level(self) -> None:
        """What starts has no loudness of its own (an episode): the listener's volume as it is."""
        with self.lock:
            self.cancel()
            if self.on() and self.album_key is not None and abs(self.gain) >= 0.5:
                self._apply(0.0, None)
            self.album_key, self.carried = None, False

    def _apply(self, gain: float, album_key: str | None) -> None:
        dev = self.pl.device
        udn = self._udn()
        top = renderers.max_volume(udn)
        gain = max(MIN_GAIN, min(loudness.MAX_BOOST, gain))
        if not _plausible_db(self.base):
            self.status = "no_volume"
            return
        step = renderers.step_for_db(udn, self.base + gain, top)
        if step is None:
            self.status = "no_volume"
            return
        try:
            if streammagic.supported(dev):
                streammagic.set_volume(dev, step)
            elif dev.has(RC):
                dev.call(RC, "SetVolume", InstanceID=0, Channel="Master", DesiredVolume=step)
            else:
                self.status = "no_volume"
                return
        except UpnpError as e:
            self.pl.error = str(e)
            return
        self.pl.volume_is(step)
        self.set_at = time.time()
        db = renderers.db_at_step(udn, step)
        self.gain = (db - self.base) if db is not None and _plausible_gain(db - self.base) else gain
        _save(udn, album_key or "", self.gain)

    def schedule(self, entry: int, album_key: str, at: float) -> None:
        """Level for this album at time `at` (the end of the previous album as heard), once per queue entry. Asked at every poll:
        an end that moved (a seek on the device itself) is timed again."""
        with self.lock:
            if not self.on():
                return
            if self.timer_for == entry and (self._timer is None or abs(at - self._timer_at) < RETIME):
                return  # done already, or waiting for that time
            if self._timer:
                self._timer.cancel()
            self.timer_for, self._timer_at = entry, at
            self._timer = threading.Timer(max(0.0, at - time.time()), self._at_boundary, args=(entry, album_key))
            self._timer.daemon = True
            self._timer.start()

    def _at_boundary(self, entry: int, album_key: str) -> None:
        """The timer: the previous album ends now, as heard. Not when the music paused or stopped meanwhile, when another source
        is on (its volume is not ours to change), or when that album is no longer what comes next: a poll times it again."""
        goes_on = self.pl.reaches(entry)
        with self.lock:
            if self.timer_for != entry or self._timer is not threading.current_thread():
                return  # timed again, or called off, since
            self._timer = None
            if not goes_on:
                self.timer_for = None
                return
        self.album_starts(album_key)

    def cancel(self) -> None:
        with self.lock:
            if self._timer:
                self._timer.cancel()
            self._timer, self.timer_for = None, None

    def turned_off(self) -> None:
        """Levelling turned off: the listener's own volume back."""
        with self.lock:
            self.cancel()
            if self.base is not None and abs(self.gain) >= 0.5 and self.pl.device:
                self._apply(0.0, self.album_key)
            self.gain, self.album_key, self.status = 0.0, None, "off"

    def json(self) -> dict:
        return {"on": self.on(), "gain_db": round(self.gain, 1) if self.album_key is not None else None, "status": self.status if self.on() else "off"}
