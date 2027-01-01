"""What has to look inside a file of music or a picture: its tags, the picture in it, how loud it is. ffprobe and ffmpeg do it, and only read.

One place for it: the rules (server/tags.py, art.py, covercolors.py, waveform.py, meters.py, loudness.py) ask here and get plain values, and know
no program. None or nothing means that it could not be had, whatever the reason.

A program that runs the server inside itself, where none can be started, may give a decoder of its own (`by`). It says what the sound and the pictures
hold; the tags are read by server/tagread.py then.

Not here are those who talk with ffmpeg while it works: an episode's outline (episodewave.py), a track as MP3 (streamed.py), and copies in a
smaller format (smaller.py)."""

from __future__ import annotations

import json
import math
import os
import re
import shutil
import subprocess
import threading
from array import array
from collections.abc import Iterable, Iterator
from pathlib import Path
from typing import NamedTuple, Protocol

from server import config, tagread

OUTLINE_RATE = 8000  # Hz: plenty for an outline, and a light filter
FRAMES = 20  # a second, of the levels: finer than a needle can follow
LEVELS_RATE = 44100  # windows of a fixed number of samples (a 96 kHz file is read at 44.1 kHz for this)


PARTS = 1000  # of an outline that a given decoder measures
KEPT = 4  # tracks whose sound is remembered: outline, levels and loudness are asked for one after the other, and come of one pass
KEPT_SECONDS = 1800.0  # and so much of them in all, but for the one asked for last
LARGEST = 40_000_000  # bytes of a picture's file
MOST_PIXELS = 50_000_000  # of a picture that says no limit of its own

Frame = tuple[float, float, float, float]  # dBFS: RMS left and right, peak left and right


class Sound(NamedTuple):
    outline: list[float]  # dBFS (RMS, both sides as one) of equal parts, from the beginning to the end
    levels: list[Frame]  # FRAMES of them a second
    loudness: float | None  # LUFS (EBU R128); None: silence


class Decoder(Protocol):
    """What another program gives. Each may raise what it likes: then there is nothing, and its words are repeated nowhere.

    `picture` and `pixels` get the bytes of files that strangers made: they look at the first of them, and open a JPEG or a PNG, nothing else that
    the system could open. `sound` is one pass, one at a time, and who looks at a track waits for the one before:
    it has to be short, and to end by itself. The others may be asked from several threads at once."""

    kinds: frozenset[str]  # what it plays beside FLAC, MP3, WAV and AIFF, by ffprobe's names: "aac", "alac"

    def seconds(self, path: str) -> float: ...  # the length, asked for where the file does not say it
    def sound(self, path: str, seconds: float, parts: int) -> Sound: ...
    def picture(self, data: bytes, size: int, most: int) -> bytes: ...  # as a JPEG that fits into size x size; none of more than `most` pixels
    def pixels(self, data: bytes, side: int) -> bytes: ...  # side x side of them, three bytes each


def _level(db: float) -> float:
    """What is no number, or endlessly loud, counts as silence."""
    return db if db < math.inf else -math.inf


class _Kept:
    """A Sound in a fifth of the room: each number is 8 bytes. Whatever has another shape raises."""

    def __init__(self, sound: Sound, seconds: float):
        self.outline = array("d", map(_level, sound.outline))
        if not self.outline:
            raise ValueError
        self._levels = array("d")
        for rms_left, rms_right, peak_left, peak_right in sound.levels:
            self._levels.extend(map(_level, (rms_left, rms_right, peak_left, peak_right)))
        self.loudness = float(sound.loudness) if sound.loudness is not None and math.isfinite(sound.loudness) else None
        self.seconds = seconds

    def levels(self) -> Iterator[Frame]:
        return zip(*[iter(self._levels)] * 4, strict=True)


_own: Decoder | None = None
_sounds: dict[tuple, _Kept] = {}
_unplayed: dict[str, str] = {}  # a file -> its kind, that the decoder does not play
_looks = threading.Lock()  # for _sounds: held for a moment only
_one = threading.Lock()  # pass at a time
AAC = frozenset({"aac"})
PLAIN = re.compile(r"flac|mp3|pcm_.+")  # what every decoder plays; anything else has to be in its `kinds`


def by(own: Decoder) -> None:
    """From now on `own` instead of ffprobe and ffmpeg. Said once, before start.data."""
    global _own
    if _own:
        raise RuntimeError("there is a decoder already")
    _own = own


def given() -> bool:
    return _own is not None


def kinds() -> frozenset[str]:
    """What is played beside the plain ones. An .m4a holds AAC or Apple Lossless (ALAC). Many players and browsers have no ALAC: it is left out, and told."""
    return _own.kinds if _own else AAC


def unplayed(path: Path | None) -> str:
    """The kind of a file that gave no tags only because the decoder does not play it: "ALAC"; "" for any other."""
    return _unplayed.get(str(path), "")


def _plays(path: Path, codec: str) -> bool:
    if PLAIN.fullmatch(codec) or codec in kinds():
        return True
    if codec:
        _unplayed[str(path)] = codec.upper()[:12]
    return False


def _asked(what: str, *of):
    """The decoder's answer; None when it has none, whatever went wrong there."""
    try:
        return getattr(_own, what)(*of)
    except Exception:  # noqa: BLE001 - another program's
        return None


def _read(path: Path, picture: bool = True) -> tuple[dict | None, bytes]:
    try:
        return tagread.read(path, picture)
    except tagread.No:
        return None, b""


def _about(path: Path) -> dict | None:
    data, _ = _read(path, picture=False)
    _unplayed.pop(str(path), None)
    if not data:
        return None
    if not _plays(path, data["streams"][0]["codec_name"]):
        return None
    if data["format"].pop("guessed", False):
        seconds = _asked("seconds", str(path))
        if isinstance(seconds, int | float) and 0 < seconds <= tagread.LONGEST:
            data["format"]["duration"] = float(seconds)
    return data


def _sound(path: Path) -> _Kept | None:
    try:
        st = path.stat()
    except OSError:
        return None
    key = str(path), st.st_size, st.st_mtime
    if there := _known(key):
        return there
    with _one:
        if there := _known(key):  # who had the turn before asked for the same
            return there
        data = _about(path)
        seconds = data["format"]["duration"] if data else 0
        got = _asked("sound", str(path), seconds, PARTS) if seconds > 0 else None
        try:
            got = _Kept(got, seconds)
        except Exception:  # noqa: BLE001 - another program's: nothing, no numbers, or not four of them. Asked again the next time
            return None
        with _looks:
            _sounds[key] = got
            while len(_sounds) > KEPT or (len(_sounds) > 1 and sum(s.seconds for s in _sounds.values()) > KEPT_SECONDS):
                del _sounds[next(iter(_sounds))]
        return got


def _known(key: tuple) -> _Kept | None:
    with _looks:
        if there := _sounds.pop(key, None):
            _sounds[key] = there  # used last
        return there


def _run(command: list[str], seconds: float, **how) -> subprocess.CompletedProcess | None:
    try:
        return subprocess.run(command, capture_output=True, timeout=seconds, check=False, **how)  # nosec B603 - our own words
    except (OSError, subprocess.TimeoutExpired):
        return None


def reads_tags() -> bool:
    return given() or shutil.which(config.FFPROBE) is not None


# ── tags ──


def about(path: Path) -> dict | None:
    """What ffprobe says of a file, for tags.parse_probe; None if it is not readable audio."""
    if _own:
        return _about(path)
    shown = (
        "format=duration,format_name:format_tags:stream=codec_type,codec_name,sample_rate,bits_per_raw_sample,bits_per_sample,channels"
        ":stream_disposition=attached_pic"
    )
    out = _run([config.FFPROBE, "-v", "quiet", "-print_format", "json", "-show_entries", shown, str(path)], 60)
    _unplayed.pop(str(path), None)
    if not out or out.returncode != 0:
        return None
    try:
        data = json.loads(out.stdout or b"{}")
    except ValueError:
        return None
    if path.suffix.lower() == ".m4a":
        sound = next((s.get("codec_name", "") for s in data.get("streams", []) if s.get("codec_type") == "audio"), "")
        return data if _plays(path, sound) else None
    return data


# ── pictures ──


def jpeg(src: Path, size: int, fmt: str = "", max_pixels: int = 0) -> bytes | None:
    """First picture of src (image file, or attached picture of an audio file), fitted into size x size, as JPEG.
    `fmt`, `max_pixels`: for a file that came from a browser: read as that format only (ffmpeg also opens playlists, which
    name other files), and not when it is huge once decoded."""
    if _own:
        try:
            if fmt or src.suffix.lower() in config.IMAGE_EXTENSIONS:
                data = src.read_bytes() if src.stat().st_size <= LARGEST else b""
            else:
                data = _read(src)[1]
        except OSError:
            return None
        got = _asked("picture", data, size, max_pixels or MOST_PIXELS) if data else None
        return got if got and got.startswith(b"\xff\xd8") else None
    only = ["-protocol_whitelist", "file", "-max_pixels", str(max_pixels), "-f", fmt] if fmt else []
    fitted = ["-map", "0:v:0", "-frames:v", "1", "-vf", f"scale={size}:{size}:force_original_aspect_ratio=decrease", "-map_metadata", "-1"]
    out = _run([config.FFMPEG, "-v", "error", *only, "-i", str(src), *fitted, "-q:v", "3", "-f", "mjpeg", "pipe:1"], 60)
    return out.stdout if out and out.returncode == 0 and out.stdout.startswith(b"\xff\xd8") else None


def pixels(picture: Path, side: int) -> bytes:
    """The picture as side x side pixels, three bytes each; b"" if it cannot be read."""
    if _own:
        try:
            got = _asked("pixels", picture.read_bytes(), side)
        except OSError:
            return b""
        return got if got and len(got) == side * side * 3 else b""
    scale = ["-frames:v", "1", "-vf", f"scale={side}:{side}:flags=area", "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1"]
    out = _run([config.FFMPEG, "-v", "error", "-i", str(picture), *scale], 20)
    return out.stdout if out and out.returncode == 0 and len(out.stdout) == side * side * 3 else b""


# ── sound ──


def _db(said: str) -> float:
    try:
        return float(said)
    except ValueError:
        return -math.inf


def outline(path: Path, duration: float, parts: int) -> list[float]:
    """The loudness (RMS, dBFS) of `parts` equal slices, one after the other: of fewer when the file is shorter than `duration`."""
    if _own:
        return list(sound.outline) if (sound := _sound(path)) else []
    per = max(1, math.ceil(duration * OUTLINE_RATE / parts))
    graph = (
        f"aformat=channel_layouts=mono,aresample={OUTLINE_RATE},asetnsamples=n={per}:p=0,"
        "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:file=-"
    )
    out = _run([config.FFMPEG, "-v", "error", "-i", str(path), "-af", graph, "-f", "null", "-"], 300)
    if not out or out.returncode != 0:
        return []
    return _outline_in(out.stdout.decode(errors="replace"))


def _outline_in(said: str) -> list[float]:
    return [_db(m.group(1)) for m in re.finditer(r"RMS_level=(\S+)", said)]


def _behind() -> list[str]:
    """Low priority for the command that follows, all its threads: playing, scans and outlines go first on a busy NAS. (With preexec_fn a
    child can hang where there are many threads.)"""
    nice = shutil.which("nice")
    return [nice, "-n", "10"] if nice else []


def levels_graph() -> str:
    """What ffmpeg measures, and prints for `levels_in`."""
    return (
        f"aformat=sample_rates={LEVELS_RATE}:channel_layouts=stereo,asetnsamples=n={LEVELS_RATE // FRAMES}:p=0,"
        "astats=metadata=1:reset=1:measure_overall=none:measure_perchannel=RMS_level+Peak_level,ametadata=print:file=-"
    )


_LINE = re.compile(r"lavfi\.astats\.([12])\.(RMS|Peak)_level=(\S+)")


def levels_in(lines: Iterable[str]) -> Iterator[Frame]:
    """The lines of ffmpeg's ametadata -> dBFS for each frame: RMS left and right, peak left and right."""
    frame: dict[str, float] | None = None

    def four() -> Frame:
        rms, peak = frame.get("1RMS", -math.inf), frame.get("1Peak", -math.inf)
        return rms, frame.get("2RMS", rms), peak, frame.get("2Peak", peak)

    for line in lines:
        if line.startswith("frame:"):
            if frame is not None:
                yield four()
            frame = {}
            continue
        m = _LINE.match(line)
        if m and frame is not None:
            frame[m.group(1) + m.group(2)] = _db(m.group(3))
    if frame is not None:
        yield four()


def levels(path: Path) -> Iterable[Frame]:
    """FRAMES of them a second, as `levels_in` says. A mono file has the same on both sides."""
    if _own:
        return sound.levels() if (sound := _sound(path)) else ()
    out = _run([*_behind(), config.FFMPEG, "-nostdin", "-v", "error", "-i", str(path), "-af", levels_graph(), "-f", "null", "-"], 600)
    return levels_in(out.stdout.decode(errors="replace").splitlines()) if out and out.returncode == 0 else ()


_INTEGRATED = re.compile(r"Integrated loudness:\s*\n\s*I:\s*(-?\d+(?:\.\d+)?|-inf)\s*LUFS")


def _integrated(stderr: str) -> float | None:
    found = _INTEGRATED.findall(stderr)  # the summary is the last one
    if not found or found[-1] == "-inf":
        return None
    return float(found[-1])


def _nice():  # pragma: no cover - runs in the child process
    try:
        os.nice(10)  # behind playback and scans on a busy NAS
    except OSError:
        pass


def loudness(path: Path) -> float | None:
    """A track's integrated loudness (LUFS, EBU R128)."""
    if _own:
        return sound.loudness if (sound := _sound(path)) else None
    command = [config.FFMPEG, "-hide_banner", "-nostats", "-i", str(path), "-map", "0:a:0", "-af", "ebur128=framelog=quiet", "-f", "null", "-"]
    out = _run(command, 900, preexec_fn=_nice if os.name == "posix" else None)  # only lowers the child's priority
    return _integrated(out.stderr.decode(errors="replace")) if out else None
