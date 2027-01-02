"""
wax-player: timing calibration of the VU meters, per device
The meters follow the device's position, but a device keeps some sound before its speakers play it. To measure that
delay, a click track plays on the device and the listener taps along with the beat (a steady beat: taps then land
within a few hundredths of a second of what the ear hears, where reacting to a single sound would add about 200 ms of
reaction time). Each tap, on the server's clock, minus the moment the device's count passes that click, is one delay;
the median is the result, saved as the device's meter timing if the listener wants.

While it runs, the device's player stops polling (Player.calibrating): the click is not "another source", no queue
moves on, nothing is recorded. This module times the device itself with a PositionClock. Afterwards the music comes
back as it was: playing from where it stopped, paused there, or nothing.

The click file is made here (stdlib wave), once, in data/calibration/: LEAD seconds of quiet, then CLICKS clicks one
second apart, every fourth one higher, like a metronome. Never added to the library, never in the history.
"""

from __future__ import annotations

import math
import secrets
import statistics
import struct
import threading
import time
import wave
from pathlib import Path

from server import browser, config, renderers
from server.upnp.device import AVT, UpnpError, seconds
from server.upnp.didl import didl

RATE = 44100
LEAD = 4  # seconds of quiet before the first click: the position clock narrows meanwhile
CLICKS = 16
LENGTH = LEAD + CLICKS + 1  # seconds
SETTLE_TAPS = 4  # the first taps, while the listener finds the rhythm, are not counted
MIN_TAPS = 6
MAX_SPREAD = 0.06  # seconds (median absolute deviation): above, the taps were too irregular to trust
FORMAT = "1"
CLICK_TIMES = [float(LEAD + i) for i in range(CLICKS)]

_lock = threading.Lock()
_making = threading.Lock()  # the click file: two that want it at once would write over each other
_runs: dict[str, Run] = {}  # udn -> the calibration running on that device


def click_file() -> Path:
    """The click track, written once."""
    dest = config.DATA_DIR / "calibration" / f"clicks-{FORMAT}.wav"
    with _making:
        if not dest.exists():
            _make_clicks(dest)
    return dest


def _make_clicks(dest: Path) -> None:
    frames = bytearray()
    total = LENGTH * RATE
    click_len = int(0.03 * RATE)
    starts = {int(t * RATE): i for i, t in enumerate(CLICK_TIMES)}
    current, phase_start = None, 0
    for n in range(total):
        if n in starts:
            current, phase_start = starts[n], n
        v = 0.0
        if current is not None and n - phase_start < click_len:
            k = n - phase_start
            freq = 1760.0 if current % 4 == 0 else 1320.0
            v = 0.8 * math.exp(-k / (0.004 * RATE)) * math.sin(2 * math.pi * freq * k / RATE)  # sharp onset at the beat
        s = int(max(-1.0, min(1.0, v)) * 32767)
        frames += struct.pack("<hh", s, s)
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(".tmp")
    with wave.open(str(tmp), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(bytes(frames))
    tmp.replace(dest)


def delays(taps: list[float], start: float) -> list[float]:
    """Seconds between each tap and the click it goes with, for a track that started at `start` (device count 0)."""
    out = []
    for i, t in enumerate(sorted(taps)):
        if i < SETTLE_TAPS:
            continue
        pos = t - start
        click = math.floor(pos + 0.3)  # the click this tap goes with: up to 300 ms early, up to 700 ms late
        if LEAD <= click < LEAD + CLICKS:
            out.append(pos - click)
    return out


def summary(ds: list[float]) -> dict:
    if not ds:
        return {"taps": 0, "delay_ms": None, "spread_ms": None, "ok": False}
    med = statistics.median(ds)
    mad = statistics.median(abs(d - med) for d in ds)
    return {
        "taps": len(ds),
        "delay_ms": round(med * 1000),
        "spread_ms": round(mad * 1000),
        "ok": len(ds) >= MIN_TAPS and mad <= MAX_SPREAD,
    }


class Run:
    def __init__(self, pl, saved: dict):
        from server.player import PositionClock  # the player module imports this one

        self.pl = pl
        self.token = secrets.token_hex(8)
        self.saved = saved
        self.clock = PositionClock()
        self.taps: list[float] = []
        self.started = time.time()
        self.state = "starting"  # starting, playing, done, error
        self.error = ""
        self.done = threading.Event()  # asked to stop
        self.ended = threading.Event()  # the music is back

    def start_time(self) -> float | None:
        """When the click track started on the device's count (the middle of the clock's window)."""
        pos = self.clock.position(0.0)
        return None if pos is None else -pos

    def result(self) -> dict:
        start = self.start_time()
        out = summary(delays(self.taps, start) if start is not None else [])
        w = self.clock.window
        return {
            "token": self.token,
            "state": self.state,
            "error": self.error,
            "position": round(w.position(time.time()), 3) if w else None,
            "clicks": CLICK_TIMES,
            "length": LENGTH,
            "precision_ms": round(w.spread() * 1000) if w else None,
            **out,
        }


class Restore:
    """What _restore needs of a run, for the device test (server/devicetest.py)."""

    def __init__(self, pl, saved: dict):
        self.pl, self.saved, self.state, self.ended = pl, saved, "playing", threading.Event()


def _saved_state(pl) -> dict:
    """(lock held) What plays now, to give it back afterwards."""
    ours = not pl.external and 0 <= pl.index < len(pl.queue)
    mode = ""
    if ours and pl.transport in ("PLAYING", "TRANSITIONING"):
        mode = "play"
    elif ours and pl.transport == "PAUSED_PLAYBACK":
        mode = "pause"
    at = pl.goes_on_from()
    if mode == "play" and at == pl.position and (pos := pl.clock.position(time.time())) is not None:
        at = pos
    # the listen goes on afterwards: what was heard still counts towards one play, not a second one
    listen = {"entry": pl.listen_entry, "listened": pl.listened, "counted": pl.counted}
    return {"mode": mode, "entry": pl.queue[pl.index].entry if ours else None, "at": at, "listen": listen}


def start(pl) -> dict:
    """Play the click track on the zone's device; the run times it in the background until finish() or the end."""
    dev = pl._dev()
    with _lock:  # checked and registered at once: two quick Starts make one run
        if dev.udn in _runs and _runs[dev.udn].state in ("starting", "playing"):
            raise ValueError("a calibration is already running on this device")
        with pl.lock:
            if pl.testing:
                raise ValueError("a device test is running on this device")
            run = Run(pl, _saved_state(pl))
            pl._asking = None  # an episode whose publisher was asked: it begins when the music comes back
            pl.calibrating = True  # its poll thread leaves the device alone until the end
            pl._close_listen("stopped")  # what was heard stays in the history; Play resumes from there
            pl.listen_entry = None
            pl._started += 1
        _runs[dev.udn] = run
    try:
        url = f"{pl._base_url()}/calibration/clicks.wav"
        meta = didl(url, "audio/wav", "Timing clicks", "Wax Player", "Calibration", "", LENGTH, item_id="calibration")
        click_file()
        dev.call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
        dev.call(AVT, "Play", InstanceID=0, Speed="1")
    except (UpnpError, OSError) as e:
        run.state, run.error = "error", str(e)
        _restore(run)
        raise UpnpError(f"could not play the clicks: {e}") from None
    run.state = "playing"
    threading.Thread(target=_follow, args=(run,), name="calibration", daemon=True).start()
    return run.result()


def _follow(run: Run):
    """Time the device's position while the clicks play (as the player does), then give the music back."""
    pl = run.pl
    dev = pl.device
    try:
        while not run.done.is_set() and time.time() - run.started < LENGTH + 8:
            if browser.is_browser(dev):
                pos, at, spread = dev.position, getattr(dev, "reported_at", time.time()), 0.02
                playing = dev.transport == "PLAYING"
            else:
                asked = time.time()
                info = dev.call(AVT, "GetTransportInfo", InstanceID=0)
                p = dev.call(AVT, "GetPositionInfo", InstanceID=0)
                answered = time.time()
                pos, at, spread = seconds(p.get("RelTime", "")), (asked + answered) / 2, (answered - asked) / 2
                playing = info.get("CurrentTransportState") == "PLAYING"
            if playing:
                run.clock.observe("clicks", pos, at, spread)
                if pos >= LENGTH - 0.5:
                    break  # the end of the clicks
            elif run.clock.window and time.time() - run.started > 3:
                break  # stopped on the device (its remote, the app)
            w = run.clock.window
            tick = w.next_tick(time.time() + 0.6) if w and w.spread() > 0.02 else None
            wait = min(1.6, max(0.3, tick - time.time())) if tick else 1.0
            run.done.wait(wait)
    except UpnpError as e:
        run.error = str(e)
    finally:
        _restore(run)


def tap(pl, token: str, at: float) -> dict:
    """A tap, at server time `at` (the page converts its own clock)."""
    run = _run_of(pl, token)
    at = float(at)
    if not math.isfinite(at) or abs(at - time.time()) > 60:
        raise ValueError("a tap's time must be now, on the server's clock")
    if run.state == "playing":
        run.taps.append(at)
    return run.result()


def finish(pl, token: str) -> dict:
    """Stop the clicks now (the listener is done, or left) and give the music back."""
    run = _run_of(pl, token)
    run.done.set()
    run.ended.wait(15)  # longer than a slow request to the device
    return run.result()


def status(pl, token: str) -> dict:
    return _run_of(pl, token).result()


def save(pl, token: str) -> dict:
    """Save the measured delay as the device's meter timing."""
    run = _run_of(pl, token)
    res = run.result()
    if res["delay_ms"] is None:
        raise ValueError("no delay measured")
    renderers.set_meter_settings(pl.device.udn, delay_ms=max(-2000, min(2000, res["delay_ms"])))
    return res


def _run_of(pl, token: str) -> Run:
    with _lock:
        run = _runs.get(pl.device.udn) if pl.device else None
    if not run or run.token != token:
        raise ValueError("no such calibration")
    return run


def _restore(run: Run | Restore):
    """The clicks stop; the music comes back as it was (playing from where it was, paused there, or nothing)."""
    pl = run.pl
    dev = pl.device
    with pl.lock:
        if run.state in ("done",):
            run.ended.set()
            return
        try:
            try:
                if dev is not None:
                    dev.call(AVT, "Stop", InstanceID=0)
            except UpnpError:
                pass
            saved = run.saved
            # the queue may be a shorter one meanwhile: by its entry, and nothing when that is gone
            index = next((i for i, e in enumerate(pl.queue) if e.entry == saved["entry"]), -1)
            pl._started += 1
            pl.clock.reset()
            try:
                if saved["mode"] == "play" and index >= 0:
                    pl._play_at(index)
                    listen = saved["listen"]
                    if listen["entry"] == pl.queue[index].entry:  # the same listen goes on: no second play
                        pl.listen_entry, pl.listened, pl.counted = listen["entry"], listen["listened"], listen["counted"]
                    if saved["at"] >= 1:
                        pl._seek_once_playing(saved["at"])
                elif saved["mode"] == "pause" and index >= 0:
                    url, meta = pl._item(index)
                    dev.call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
                    pl.transport, pl.user_stopped, pl.position = "STOPPED", True, saved["at"]
                    pl.index = index
                else:
                    pl.transport, pl.user_stopped = "STOPPED", True
            except UpnpError as e:
                pl.error = str(e)
        except Exception as e:
            run.state, run.error = "error", str(e)
            raise
        finally:  # whatever fails, the device takes commands again
            pl.calibrating = False
            if run.state != "error":
                run.state = "done"
            run.ended.set()
            pl._wake.set()
