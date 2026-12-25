"""
wax-player: the sounds of the device test (server/devicetest.py): soft beeps to count, in each format, a long tone to seek in, and one
steady tone cut in two files, which only a player without a gap plays as one.

Made here (stdlib wave, then ffmpeg for the other formats) in data/devicetest/, once each. Quiet on purpose: LEVEL is about -20 dB, and
every sound fades in and out. Never added to the library.
"""

from __future__ import annotations

import math
import re
import struct
import subprocess  # nosec B404 - ffmpeg, with a fixed list of arguments
import wave
from pathlib import Path

from server import config

RATE = 44100
LEVEL = 0.1  # of full scale: -20 dB
MAKE = "3"  # goes up when the sounds change: they are made again
BEEPS = range(2, 6)
LEAD, BEEP, GAP, TAIL = 1.2, 0.25, 0.45, 1.0  # seconds
SEEK_LENGTH, SEEK_TO = 45.0, 30  # low before SEEK_TO, high after
# The steady tone and where it is cut. A device loads the next track some time before the end of the one that plays (the Evo: 10 seconds):
# a first part shorter than that gives a gap that music never has. It hears of the next one a second or two after the start: 15 is the least
CUT, STEADY = 15.0, 20.0
FORMATS = {  # name -> (suffix, ffmpeg's arguments)
    "flac": (".flac", ["-c:a", "flac"]),
    "mp3": (".mp3", ["-c:a", "libmp3lame", "-b:a", "192k"]),
    "wav": (".wav", []),
    "aiff": (".aiff", ["-c:a", "pcm_s16be"]),
    "hires": (".flac", ["-c:a", "flac", "-ar", "96000", "-sample_fmt", "s32", "-bits_per_raw_sample", "24"]),
}
NAME = re.compile(r"(?:(?:flac|mp3|wav|aiff|hires)-[2-5]|seek|steady-[12])-\d+\.(?:flac|mp3|wav|aiff)")


class SoundError(Exception):
    pass


def folder() -> Path:
    return config.DATA_DIR / "devicetest"


def _tone(length: float, freq, loud) -> bytes:
    """Stereo samples: `freq(t)` in Hz, `loud(t)` from 0 to 1. The phase runs on when the pitch changes: no click."""
    out, phase = bytearray(), 0.0
    for n in range(int(length * RATE)):
        t = n / RATE
        phase += 2 * math.pi * freq(t) / RATE
        s = int(32767 * LEVEL * loud(t) * math.sin(phase))
        out += struct.pack("<hh", s, s)
    return bytes(out)


def _fade(t: float, start: float, end: float, over: float = 0.03) -> float:
    return max(0.0, min(1.0, (t - start) / over, (end - t) / over))


def _write(dest: Path, frames: bytes) -> None:
    with wave.open(str(dest), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(frames)


def _convert(wav: Path, dest: Path, args: list[str]) -> None:
    tmp = dest.with_name(f"part-{dest.name}")
    try:
        done = subprocess.run(  # nosec B603 B607 - our own file and arguments
            ["ffmpeg", "-v", "error", "-y", "-i", str(wav), *args, str(tmp)], capture_output=True, timeout=60
        )
    except (OSError, subprocess.TimeoutExpired) as e:
        raise SoundError(f"ffmpeg did not run: {e}") from None
    if done.returncode:
        tmp.unlink(missing_ok=True)
        raise SoundError(f"ffmpeg could not make {dest.name}: {done.stderr.decode(errors='replace')[-200:]}")
    tmp.replace(dest)


def _make(dest: Path, frames, args: list[str]) -> Path:
    """`frames()` as a file: written beside it first, so a file that is there is whole."""
    if dest.exists():
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    wav = dest.with_name(f"part-{dest.stem}.wav")
    _write(wav, frames())
    if dest.suffix == ".wav":
        wav.replace(dest)
    else:
        try:
            _convert(wav, dest, args)
        finally:
            wav.unlink(missing_ok=True)
    return dest


def beeps_length(count: int) -> float:
    return LEAD + count * (BEEP + GAP) + TAIL


def beeps(fmt: str, count: int) -> Path:
    suffix, args = FORMATS[fmt]

    def loud(t):
        i, at = divmod(t - LEAD, BEEP + GAP)
        return _fade(at, 0, BEEP) if t >= LEAD and i < count else 0.0

    return _make(folder() / f"{fmt}-{count}-{MAKE}{suffix}", lambda: _tone(beeps_length(count), lambda t: 660, loud), args)


def seek_tone() -> Path:
    return _make(
        folder() / f"seek-{MAKE}.flac",
        lambda: _tone(SEEK_LENGTH, lambda t: 330 if t < SEEK_TO else 880, lambda t: _fade(t, 0, SEEK_LENGTH, 0.3)),
        FORMATS["flac"][1],
    )


def steady() -> tuple[Path, Path]:
    """The two halves of one tone, cut at a sample."""
    first, second = (folder() / f"steady-{i}-{MAKE}.flac" for i in (1, 2))
    if not (first.exists() and second.exists()):
        whole = _tone(STEADY, lambda t: 440, lambda t: _fade(t, 0, STEADY, 0.3))
        at = int(CUT * RATE) * 4  # 4 bytes a frame
        _make(first, lambda: whole[:at], FORMATS["flac"][1])
        _make(second, lambda: whole[at:], FORMATS["flac"][1])
    return first, second


def served(name: str) -> Path | None:
    """The file a device asks for: only one made here."""
    f = folder() / name
    return f if NAME.fullmatch(name) and f.is_file() else None
