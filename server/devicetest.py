"""
wax-player: the device test (Settings > Devices)
Plays soft sounds on a device and checks what it does with them: the formats, pause, seek, the next track without a gap, the volume, its
screen, standby. What a server can see (the state and the position the device reports) is checked here; what only an ear or an eye can
tell is asked in the page, as a count of beeps where it can be: that cannot be answered without listening.

A run is a thread: it plays, asks, waits for the answer. The page follows it with status(), about once a second; a page that is gone
for GONE seconds ends the test. Meanwhile the device's player does not poll it (Player.calibrating) and takes no command
(Player.testing). At the end the music comes back as it was (as after a timing calibration, server/calibrate.py), and the volume, which
is only ever lowered; its level is kept in settings.json until then, for a server that restarts in the middle.

One check can be done again on its own (start(udn, step)): its answer takes the place of the one in the last whole test, as long as the
device and wax-player still run the versions of that test. "next" and "gapless" are one check.

Each step ends as: ok, failed, gap (the next track plays, after a gap), off (turned off in the device's settings), no (the device has
none), skipped (the person's choice), untested (it could not be tried). The verdict:
  pass      everything REQUIRED is ok, and nothing the device says it does fails
  limits    it plays, but something of these does not work
  problems  no FLAC or no MP3, or it does not stop when told
"""

from __future__ import annotations

import contextlib
import hashlib
import random
import secrets
import threading
import time

from server import calibrate, capabilities, config, renderers, sonos, streammagic, testsounds
from server.upnp.device import AVT, RC, Device, UpnpError, hms, seconds
from server.upnp.didl import didl

TEST = 1  # the version of the test: goes up when its steps change
STEPS = ("flac", "mp3", "wav", "aiff", "hires", "pause", "seek", "next", "gapless", "stop", "volume", "screen", "standby")
REQUIRED = ("flac", "mp3", "wav", "pause", "seek", "next", "stop")
VALUES = ("ok", "failed", "gap", "off", "no", "skipped", "untested")
MIME = {".flac": "audio/flac", ".mp3": "audio/mpeg", ".wav": "audio/wav", ".aiff": "audio/aiff"}
TICK = 0.5  # seconds between two looks at the device
STARTS = 10.0  # seconds a device has to start playing, stop, pause, or move to a place
GONE = 60.0  # seconds without the page
LEFT = 5.0  # seconds without it, and a new test may take the place of this one: the page was reloaded or closed
PAUSED = 3.0  # seconds it stays paused
ASLEEP = 3.0  # seconds a device stays in standby
SHOWN = 12.0  # seconds of a long tone the page draws, where only its beginning matters

_lock = threading.Lock()
_runs: dict[str, Run] = {}  # udn -> its last run


class Stopped(Exception):
    """The person stopped the test, or their page is gone."""


class Run:
    def __init__(self, pl, dev: Device, saved: dict, only: str = "", before: dict | None = None):
        self.pl, self.dev, self.saved = pl, dev, saved
        self.token = secrets.token_hex(8)
        self.state = "running"  # running, done, stopped, error
        self.error = ""
        self.only = only  # the one check to do again, on top of the results of `before`
        self.step = only or STEPS[0]
        self.results: dict[str, str] = {s: r for s, r in before["steps"].items() if s not in _with(only)} if before else {}
        self.ask: dict | None = None  # {"id", "kind"}: what the page asks now
        self.answer: str | None = None
        self.answered = threading.Event()
        self.tone: dict | None = None  # what the page draws while it plays: see follow()
        self.began: float | None = None  # when it began to play (time.monotonic), from the positions the device gives
        self.held: float | None = None  # where it is paused
        self.seen = time.time()
        self.stop_asked = False
        self.whole_seconds = not before or before.get("counts") != "fractions"  # the device counts in whole seconds only
        self.volume_before: int | None = None
        self.verdict = ""
        self.ended = threading.Event()

    def json(self) -> dict:
        return {
            "sound": self._sound(),
            "token": self.token,
            "state": self.state,
            "error": self.error,
            "step": self.step,
            "only": self.only,
            "steps": list(STEPS),
            "results": dict(self.results),
            "ask": self.ask,
            "verdict": self.verdict,
        }

    # ── what the page draws of the sound ──────────────────

    def follow(self, kind: str, f, length: float, cut: float | None = None) -> None:
        """`f` is about to play: the page draws `length` seconds of it, with a mark at `cut`."""
        self.tone = {"kind": kind, "uri": self._url(f), "length": length, "cut": cut}
        self.began = self.held = None

    def _see(self, state: str, at: float, uri: str) -> None:
        if not self.tone or uri != self.tone["uri"]:
            return
        if state == "PAUSED_PLAYBACK":
            self.held, self.began = at, None
        elif state == "PLAYING" and at > 0:
            began = time.monotonic() - at  # a position in whole seconds is up to one second behind: the earliest is the closest
            self.began = began if self.began is None else min(self.began, began)
            self.held = None

    def _sound(self) -> dict | None:
        tone, began, held = self.tone, self.began, self.held
        if not tone or (began is None and held is None):
            return None
        at = held if began is None else max(time.monotonic() - began, 0.0)
        if tone["kind"] == "beeps":
            return {"kind": "beeps", "over": at > tone["length"] + 0.5}  # never how long: that would tell how many
        return {"kind": tone["kind"], "at": round(min(at, tone["length"]), 2), "cut": tone["cut"], "length": tone["length"], "paused": held is not None}

    # ── the device ────────────────────────────────────────

    def _alive(self) -> None:
        if self.stop_asked or time.time() - self.seen > GONE:
            raise Stopped

    def _wait(self, secs: float | None = None) -> None:
        self._alive()
        time.sleep(TICK if secs is None else secs)

    def _url(self, f) -> str:
        return f"{self.pl._base_url()}/devicetest/{f.name}"

    def _meta(self, f, length: float) -> str:
        # a device keeps a picture by its address: another icon has another one
        art = f"{self.pl._base_url()}/static/icons/icon-512.png"
        with contextlib.suppress(OSError):  # no picture is no reason to end the test
            art += f"?v={hashlib.sha256((config.STATIC_DIR / 'icons' / 'icon-512.png').read_bytes()).hexdigest()[:12]}"
        return didl(self._url(f), MIME[f.suffix], "Device test", "Wax Player", "Soft beeps", art, length, item_id=f.stem)

    def play(self, f, length: float) -> None:
        self.dev.call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=self._url(f), CurrentURIMetaData=self._meta(f, length))
        self.dev.call(AVT, "Play", InstanceID=0, Speed="1")

    def look(self) -> tuple[str, float, str]:
        """(transport state, position, URI)."""
        state = self.dev.call(AVT, "GetTransportInfo", InstanceID=0).get("CurrentTransportState", "")
        pos = self.dev.call(AVT, "GetPositionInfo", InstanceID=0)
        at = seconds(pos.get("RelTime", ""))
        if not at.is_integer():
            self.whole_seconds = False
        self._see(state, at, pos.get("TrackURI", ""))
        return state, at, pos.get("TrackURI", "")

    def until(self, there, secs: float | None = None) -> bool:
        """Look until `there(state, position, uri)`; False after `secs`."""
        end = time.time() + (STARTS if secs is None else secs)
        while time.time() < end:
            if there(*self.look()):
                return True
            self._wait()
        return False

    def quiet(self) -> bool:
        self.dev.call(AVT, "Stop", InstanceID=0)
        return self.until(lambda state, at, uri: state in ("STOPPED", "NO_MEDIA_PRESENT"))

    # ── the person ────────────────────────────────────────

    def question(self, kind: str) -> str:
        self.answer = None
        self.answered.clear()
        self.ask = {"id": secrets.token_hex(4), "kind": kind}
        try:
            while not self.answered.wait(TICK):
                self._alive()
            self._alive()
        finally:
            self.ask = None
        return self.answer or ""

    # ── the steps ─────────────────────────────────────────

    def format(self, fmt: str) -> str:
        """Beeps to count. A second try after a wrong count: an ear can be distracted."""
        count = 0
        for _ in range(2):
            count = random.choice([n for n in testsounds.BEEPS if n != count])  # nosec B311 - beeps to count, no secret
            try:
                f = testsounds.beeps(fmt, count)
            except testsounds.SoundError as e:
                print(f"  device test: {e}", flush=True)
                return "untested"
            self.follow("beeps", f, testsounds.beeps_length(count))
            try:
                self.play(f, testsounds.beeps_length(count))
                moves = self.until(lambda state, at, uri: state == "PLAYING" and at > 0)
            except UpnpError:
                return "failed"  # refused
            said = self.question("again" if self.results.get(fmt) == "again" else "beeps")
            if said == str(count) and moves:
                return "ok"
            self.results[fmt] = "again"
        return "failed"

    def pause(self) -> str:
        while (out := self._pause_once()) is None:
            self.quiet()
        return out

    def _pause_once(self) -> str | None:
        """None: the person wants to hear it again."""
        self.follow("pause", testsounds.seek_tone(), SHOWN)
        self.play(testsounds.seek_tone(), testsounds.SEEK_LENGTH)
        if not self.until(lambda state, at, uri: state == "PLAYING" and at >= 3):  # long enough to know the tone, and to read what comes
            return "failed"
        self.dev.call(AVT, "Pause", InstanceID=0)
        if not self.until(lambda state, at, uri: state == "PAUSED_PLAYBACK"):
            return "failed"
        _, held, _ = self.look()
        self.tone = {**(self.tone or {}), "cut": held}
        self._wait(PAUSED)
        state, still, _ = self.look()
        if state != "PAUSED_PLAYBACK" or abs(still - held) > 1:
            return "failed"
        self.dev.call(AVT, "Play", InstanceID=0, Speed="1")
        if not self.until(lambda state, at, uri: state == "PLAYING" and held - 1 <= at <= held + STARTS):
            return "failed"
        self._wait(4 * TICK)  # heard again, then asked
        said = self.question("paused")
        return None if said == "replay" else "ok" if said == "yes" else "failed"

    def seek(self) -> str:
        """In the tone that plays since pause(): low, and high from SEEK_TO."""
        to = testsounds.SEEK_TO + 2  # the pitch changed there: one heard low is a seek that landed too early
        self.follow("jump", testsounds.seek_tone(), testsounds.SEEK_LENGTH, to)
        state, at, uri = self.look()
        # this check alone: the music may play. Or the last answer took long: the tone is about to get high by itself
        if state != "PLAYING" or uri != self._url(testsounds.seek_tone()) or at > testsounds.SEEK_TO - 10:
            self.play(testsounds.seek_tone(), testsounds.SEEK_LENGTH)
            if not self.until(lambda state, at, uri: state == "PLAYING" and at >= 1):
                return "failed"
        self.dev.call(AVT, "Seek", InstanceID=0, Unit="REL_TIME", Target=hms(to))
        if not self.until(lambda state, at, uri: state == "PLAYING" and to - 1 <= at <= to + STARTS):
            return "failed"
        return "ok" if self.question("pitch") == "high" else "failed"

    def next(self) -> tuple[str, str]:
        """(the next track, without a gap). What to listen for is said first, and it plays when the person is ready; again if they like."""
        self.question("ready")
        while (out := self._next_once()) is None:
            self.quiet()
        return out

    def _next_once(self) -> tuple[str, str] | None:
        """None: the person wants to hear it again. A device without SetNextAVTransportURI is given it when the first one stops."""
        first, second = testsounds.steady()
        rest = testsounds.STEADY - testsounds.CUT
        url = self._url(second)
        self.follow("gap", first, testsounds.STEADY, testsounds.CUT)
        self.play(first, testsounds.CUT)
        if not self.until(lambda state, at, uri: state == "PLAYING" and at > 0):
            return "failed", "untested"
        has_next = capabilities.of(self.dev)["gapless"] is not False
        gapless = "no"
        if has_next:
            try:
                self.dev.call(AVT, "SetNextAVTransportURI", InstanceID=0, NextURI=self._url(second), NextURIMetaData=self._meta(second, rest))
            except UpnpError:
                has_next = False
                gapless = "failed"

        def over(state, at, uri):
            return uri == url or state in ("STOPPED", "NO_MEDIA_PRESENT")

        if not self.until(over, testsounds.CUT + STARTS):
            return "failed", "untested"
        state, _, uri = self.look()
        if uri != url or state in ("STOPPED", "NO_MEDIA_PRESENT"):  # it does not go on by itself: the player does it, as with the music
            self.play(second, rest)
            ok = self.until(lambda state, at, uri: state == "PLAYING" and uri == url)
            return "ok" if ok else "failed", "failed" if has_next else gapless
        self._wait(4 * TICK)  # a little of the second one: the question comes once there was something to hear
        said = self.question("steady")
        if said == "replay":
            return None
        return ("ok", {"steady": "ok", "gap": "gap"}[said]) if said in ("steady", "gap") else ("failed", "failed")

    def volume(self) -> str:
        why = capabilities.volume_off(self.dev)
        if why:
            return "no" if why == "none" else "off"
        level = self._level()
        if level is None:
            return "untested"
        if level < 4:
            return "untested"  # nothing to lower
        self.volume_before = level
        renderers.save_settings(devicetest_volume={**renderers.load_settings().get("devicetest_volume", {}), self.dev.udn: level})
        self.follow("quieter", testsounds.seek_tone(), SHOWN)
        self.play(testsounds.seek_tone(), testsounds.SEEK_LENGTH)
        if not self.until(lambda state, at, uri: state == "PLAYING" and at >= 3):  # long enough to know how loud it was
            return "untested"
        lower = level - max(2, round(level * 0.3))
        _set_volume(self.dev, lower)
        if self.tone and self.began is not None:
            self.tone = {**self.tone, "cut": round(time.monotonic() - self.began, 2)}
        moved = False
        for _ in range(8):
            self._wait()
            if self._level() == lower:
                moved = True
                break
        heard = self.question("quieter")
        self.volume_back()
        return "ok" if moved and heard == "yes" else "failed"

    def _level(self) -> int | None:
        zone = streammagic.zone(self.dev)
        if zone["volume_percent"] is not None:
            return zone["volume_percent"]
        try:
            return int(self.dev.call(RC, "GetVolume", InstanceID=0, Channel="Master").get("CurrentVolume", ""))
        except (UpnpError, ValueError):
            return None

    def volume_back(self) -> None:
        if self.volume_before is not None and give_volume_back(self.dev):
            self.volume_before = None

    def screen(self) -> str:
        f = testsounds.seek_tone()
        self.play(f, testsounds.SEEK_LENGTH)
        said = self.question("screen")
        return {"yes": "ok", "no": "failed"}.get(said, "no")  # else: it has no screen

    def standby(self) -> str:
        if not streammagic.supported(self.dev):
            return "no"
        if self.question("standby") != "yes":
            return "skipped"
        self.quiet()  # this check alone: the music may play
        try:
            streammagic.set_power(self.dev, False)
            self._wait(ASLEEP)
        finally:
            streammagic.set_power(self.dev, True)  # also when the test was stopped meanwhile
        return "ok"

    def _step(self, name: str, does) -> None:
        self.step = name
        try:
            out = does()
        except UpnpError as e:
            print(f"  device test: {name}: {e}", flush=True)
            out = "failed"
        self.tone = None
        self.results[name] = out

    def stops(self) -> str:
        if self.only:  # nothing of ours plays yet
            self.play(testsounds.seek_tone(), testsounds.SEEK_LENGTH)
            if not self.until(lambda state, at, uri: state == "PLAYING" and at >= 1):
                return "failed"
        return "ok" if self.quiet() else "failed"

    def steps(self) -> None:
        checks = {
            **{fmt: lambda fmt=fmt: self.format(fmt) for fmt in testsounds.FORMATS},
            "pause": self.pause,
            "seek": self.seek,
            "next": None,  # two results
            "volume": self.volume,
            "screen": self.screen,
            "stop": self.stops,
            "standby": self.standby,
        }
        for name, does in checks.items():
            if self.only and name not in _with(self.only):
                continue
            if does:
                self._step(name, does)
            else:
                self._next_step()

    def _next_step(self) -> None:
        self.step = "next"
        try:
            self.results["next"], self.results["gapless"] = self.next()
        except UpnpError as e:
            print(f"  device test: next: {e}", flush=True)
            self.results["next"], self.results["gapless"] = "failed", "untested"
        self.tone = None

    def go(self) -> None:
        end = "done"
        try:
            self.steps()
            self.verdict = verdict(self.results, capabilities.of(self.dev))
            save(self)
        except Stopped:
            end = "stopped"
        except Exception as e:  # noqa: BLE001 - whatever happens the music and the volume come back
            print(f"  device test: {e!r}", flush=True)
            end, self.error = "error", str(e)
        finally:
            self._give_back()
            self.state = end
            self.ended.set()

    def _give_back(self) -> None:
        try:
            self.volume_back()
        except Exception as e:  # noqa: BLE001 - the music still has to come back
            print(f"  device test: the volume: {e}", flush=True)
        back = calibrate.Restore(self.pl, self.saved)
        try:
            calibrate._restore(back)
        finally:
            self.pl.testing = self.pl.calibrating = False
            self.pl._wake.set()


def _with(step: str) -> tuple[str, ...]:
    """The results one check gives."""
    return ("next", "gapless") if step in ("next", "gapless") else (step,)


def _set_volume(dev: Device, level: int) -> None:
    if streammagic.supported(dev):
        streammagic.set_volume(dev, level)
    else:
        dev.call(RC, "SetVolume", InstanceID=0, Channel="Master", DesiredVolume=level)


def left_volume(udn: str) -> bool:
    """A test that a restart cut short left this device at a lower volume."""
    kept = renderers.load_settings().get("devicetest_volume")
    return isinstance(kept, dict) and udn in kept


def give_volume_back(dev: Device) -> bool:
    kept = dict(renderers.load_settings().get("devicetest_volume") or {})
    level = kept.pop(dev.udn, None)
    if isinstance(level, int) and 0 <= level <= 100:
        try:
            _set_volume(dev, level)
        except UpnpError as e:
            print(f"  the volume of {dev.name} before the test could not be put back: {e}", flush=True)
            return False  # kept: tried again when it answers
    renderers.save_settings(devicetest_volume=kept)
    return True


def verdict(results: dict[str, str], can: dict) -> str:
    if results.get("stop") == "failed" or "ok" not in (results.get("flac"), results.get("mp3")) or "failed" in (results.get("flac"), results.get("mp3")):
        return "problems"
    if any(results.get(step) != "ok" for step in REQUIRED):
        return "limits"
    says = set(can.get("formats") or ())
    broken = [s for s, r in results.items() if r == "failed" and (s not in ("aiff", "hires", "screen") or s in says or (s == "hires" and "flac" in says))]
    return "limits" if broken else "pass"


# ── what was found, kept for the page and for the report ──


def save(run: Run) -> None:
    dev = run.dev
    kept = dict(renderers.load_settings().get("device_tests") or {})
    kept[dev.udn] = {
        "test": TEST,
        "at": int(time.time()),
        "app": config.VERSION,
        "maker": dev.manufacturer,
        "model": dev.model,
        "number": dev.model_number,
        "firmware": streammagic.firmware(dev),
        "verdict": run.verdict,
        "steps": {s: run.results.get(s, "untested") for s in STEPS},
        "formats": capabilities.of(dev)["formats"] or [],
        "counts": "seconds" if run.whole_seconds else "fractions",
    }
    renderers.save_settings(device_tests=kept)


def last(udn: str) -> dict | None:
    kept = renderers.load_settings().get("device_tests")
    found = kept.get(udn) if isinstance(kept, dict) else None
    return found if isinstance(found, dict) else None


def reported(udn: str) -> None:
    """The page opened the form on GitHub with this test's report. Whether it was sent there is not known here."""
    kept = dict(renderers.load_settings().get("device_tests") or {})
    if isinstance(kept.get(udn), dict):
        kept[udn] = {**kept[udn], "reported": int(time.time())}
        renderers.save_settings(device_tests=kept)


# ── for the page ──────────────────────────────────────────


def _to_redo(dev: Device, step: str) -> dict:
    """The last whole test, for one check done again. UpnpError when it is about something else by now."""
    before = last(dev.udn)
    if step not in STEPS or not before or before.get("test") != TEST:
        raise UpnpError("do the whole test first")
    firmware = streammagic.firmware(dev)
    if before.get("app") != config.VERSION or (firmware and firmware != before.get("firmware")):  # one report is about one version
        updated = dev.name if before.get("app") == config.VERSION else "Wax Player"
        raise UpnpError(f"{updated} was updated since that test: test everything again")
    return before


def _end_left(udn: str) -> None:
    """End a test whose page was reloaded or closed. One that a page still follows goes on."""
    with _lock:
        old = _runs.get(udn)
    if old and not old.ended.is_set() and (old.stop_asked or time.time() - old.seen > LEFT):
        old.stop_asked = True
        old.answered.set()
        old.ended.wait(20)  # the music and the volume are given back first


def start(udn: str, step: str = "") -> dict:
    """The whole test, or one check of it again."""
    from server import player  # it imports this module

    dev = renderers.get(udn)
    if dev is None or udn.startswith("browser:"):
        raise UpnpError("device not found, search again")
    if sonos.room_names(udn):  # every room would beep, and the result would be about none of them
        raise UpnpError(f"{dev.name} is a group of rooms: play in one room only to test it")
    _end_left(udn)
    pl = player.zone(udn)
    with pl.lock:
        if pl.device is not dev:
            pl.device, pl.connected = dev, False
        if pl.calibrating:
            raise UpnpError(f"{dev.name} is being tested or calibrated from another page: finish that first")
    capabilities.look(dev)
    pl.poll_once()
    before = _to_redo(dev, step) if step and pl.connected and not pl.standby else None
    with pl.lock:
        if pl.calibrating:
            raise UpnpError(f"{dev.name} is being tested or calibrated from another page: finish that first")
        if pl.standby:
            raise UpnpError(f"{dev.name} is asleep: wake it first")
        if not pl.connected:
            raise UpnpError(f"{dev.name} does not answer")
        if pl.external and pl._busy():
            raise UpnpError(f"{dev.name} plays from another source: stop it first, it could not be given back")
        run = Run(pl, dev, calibrate._saved_state(pl), step, before)
        pl._asking = None  # as in calibrate.start
        pl.calibrating = pl.testing = True
        pl.lev.cancel()
        pl._close_listen("stopped")
        pl.listen_entry = None
        pl._started += 1
    with _lock:
        _runs[udn] = run
    threading.Thread(target=run.go, name="device-test", daemon=True).start()
    return run.json()


def _run_of(udn: str, token: str) -> Run:
    with _lock:
        run = _runs.get(udn)
    if run is None or not secrets.compare_digest(run.token.encode(), token.encode()):
        raise ValueError("no such test")
    return run


def status(udn: str, token: str) -> dict:
    run = _run_of(udn, token)
    run.seen = time.time()
    return run.json()


def answer(udn: str, token: str, ask: str, value: str) -> dict:
    run = _run_of(udn, token)
    run.seen = time.time()
    if run.ask and run.ask["id"] == ask:  # else an answer to a question that is over
        run.answer = value[:20]
        run.answered.set()
    return run.json()


def stop(udn: str, token: str) -> dict:
    run = _run_of(udn, token)
    run.stop_asked = True
    run.answered.set()
    run.ended.wait(20)  # longer than a slow request to the device
    return run.json()
