"""What has to look inside a file of music or a picture: its tags, the picture in it, how loud it is. ffprobe and ffmpeg do it, and only read.

One place for it: the rules (server/tags.py, art.py, covercolors.py, waveform.py, meters.py, loudness.py) ask here and get plain values, and know
no program. None or nothing means that it could not be had, whatever the reason.

Not here are those who talk with ffmpeg while it works: an episode's outline (episodewave.py), a track as MP3 (streamed.py), and copies in a
smaller format (smaller.py)."""

from __future__ import annotations

import json
import math
import os
import re
import shutil
import subprocess
from collections.abc import Iterable, Iterator
from pathlib import Path

from server import config

OUTLINE_RATE = 8000  # Hz: plenty for an outline, and a light filter
FRAMES = 20  # a second, of the levels: finer than a needle can follow
LEVELS_RATE = 44100  # windows of a fixed number of samples (a 96 kHz file is read at 44.1 kHz for this)


def _run(command: list[str], seconds: float, **how) -> subprocess.CompletedProcess | None:
    try:
        return subprocess.run(command, capture_output=True, timeout=seconds, check=False, **how)  # nosec B603 - our own words
    except (OSError, subprocess.TimeoutExpired):
        return None


def reads_tags() -> bool:
    return shutil.which(config.FFPROBE) is not None


# ── tags ──


def about(path: Path) -> dict | None:
    """What ffprobe says of a file, for tags.parse_probe; None if it is not readable audio."""
    shown = (
        "format=duration,format_name:format_tags:stream=codec_type,codec_name,sample_rate,bits_per_raw_sample,bits_per_sample,channels"
        ":stream_disposition=attached_pic"
    )
    out = _run([config.FFPROBE, "-v", "quiet", "-print_format", "json", "-show_entries", shown, str(path)], 60)
    if not out or out.returncode != 0:
        return None
    try:
        return json.loads(out.stdout or b"{}")
    except ValueError:
        return None


# ── pictures ──


def jpeg(src: Path, size: int, fmt: str = "", max_pixels: int = 0) -> bytes | None:
    """First picture of src (image file, or attached picture of an audio file), fitted into size x size, as JPEG.
    `fmt`, `max_pixels`: for a file that came from a browser: read as that format only (ffmpeg also opens playlists, which
    name other files), and not when it is huge once decoded."""
    only = ["-protocol_whitelist", "file", "-max_pixels", str(max_pixels), "-f", fmt] if fmt else []
    fitted = ["-map", "0:v:0", "-frames:v", "1", "-vf", f"scale={size}:{size}:force_original_aspect_ratio=decrease", "-map_metadata", "-1"]
    out = _run([config.FFMPEG, "-v", "error", *only, "-i", str(src), *fitted, "-q:v", "3", "-f", "mjpeg", "pipe:1"], 60)
    return out.stdout if out and out.returncode == 0 and out.stdout.startswith(b"\xff\xd8") else None


def pixels(picture: Path, side: int) -> bytes:
    """The picture as side x side pixels, three bytes each; b"" if it cannot be read."""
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


def levels_in(lines: Iterable[str]) -> Iterator[tuple[float, float, float, float]]:
    """The lines of ffmpeg's ametadata -> dBFS for each frame: RMS left and right, peak left and right."""
    frame: dict[str, float] | None = None

    def four() -> tuple[float, float, float, float]:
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


def levels(path: Path) -> Iterable[tuple[float, float, float, float]]:
    """FRAMES of them a second, as `levels_in` says. A mono file has the same on both sides."""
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
    command = [config.FFMPEG, "-hide_banner", "-nostats", "-i", str(path), "-map", "0:a:0", "-af", "ebur128=framelog=quiet", "-f", "null", "-"]
    out = _run(command, 900, preexec_fn=_nice if os.name == "posix" else None)  # only lowers the child's priority
    return _integrated(out.stderr.decode(errors="replace")) if out else None
