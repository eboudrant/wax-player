"""One colour for each cover, for a client that gives what plays a hint of it: "#rrggbb", or "" for a cover without one
(black and white, nearly black). The API says null while it is not known.

It is the hue that most of the coloured part of the picture has, paler when the cover has many hues. It is found once for a cover, the
first time its album plays or is opened, and kept in library.db under the picture's hash: a new cover has a new hash. What a client
makes of it, with its theme's own colours, is in static/js/cover-colors.js and shared/cases/cover-colors.json."""

from __future__ import annotations

import logging
import math
import sqlite3
import subprocess
import threading
import time

from server import config, database

log = logging.getLogger("wax.covercolors")

SIDE = 32  # pixels: a cover this small has all its colours, and costs nothing to read
GRAY = 0.03  # chroma (OKLCH) under which a pixel has no colour to speak of
BLACK = 0.18  # and the lightness
LEAST = 0.04  # the part of the picture that must have a colour
VIVID = 0.16  # a pixel more colourful than this counts no more for it

_LINEAR = [c / 255 / 12.92 if c / 255 <= 0.04045 else ((c / 255 + 0.055) / 1.055) ** 2.4 for c in range(256)]

AGAIN = 600  # seconds before a picture that could not be read is tried again: what plays is asked for every second

_tried: dict[str, float] = {}  # when each was last asked for
_waiting: list[str] = []  # one after the other: a client may open every album in a row
_working = False
_lock = threading.Lock()


def _oklab(r: int, g: int, b: int) -> tuple[float, float, float]:
    r, g, b = _LINEAR[r], _LINEAR[g], _LINEAR[b]
    long = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b) ** (1 / 3)
    mid = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b) ** (1 / 3)
    short = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b) ** (1 / 3)
    return (
        0.2104542553 * long + 0.7936177850 * mid - 0.0040720468 * short,
        1.9779984951 * long - 2.4285922050 * mid + 0.4505937099 * short,
        0.0259040371 * long + 0.7827717662 * mid - 0.8086757660 * short,
    )


def _hex(light: float, a: float, b: float) -> str:
    long, mid, short = (
        (light + 0.3963377774 * a + 0.2158037573 * b) ** 3,
        (light - 0.1055613458 * a - 0.0638541728 * b) ** 3,
        (light - 0.0894841775 * a - 1.2914855480 * b) ** 3,
    )
    rgb = (
        4.0767416621 * long - 3.3077115913 * mid + 0.2309699292 * short,
        -1.2684380046 * long + 2.6097574011 * mid - 0.3413193965 * short,
        -0.0041960863 * long - 0.7034186147 * mid + 1.7076147010 * short,
    )
    out = []
    for c in rgb:
        c = min(1.0, max(0.0, c))
        out.append(round(255 * (12.92 * c if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055)))
    return "#{:02x}{:02x}{:02x}".format(*out)


def of_pixels(rgb: bytes) -> str:
    """The colour of a picture, from its pixels one after the other (three bytes each)."""
    count = len(rgb) // 3
    if not count:
        return ""
    bins = [[0.0, 0.0, 0.0, 0.0] for _ in range(36)]  # ten degrees of hue each: weight, and lightness, a and b times it
    coloured = 0
    for i in range(0, count * 3, 3):
        light, a, b = _oklab(rgb[i], rgb[i + 1], rgb[i + 2])
        chroma = math.hypot(a, b)
        if chroma < GRAY or light < BLACK:
            continue
        weight = min(chroma, VIVID)
        into = bins[int(math.degrees(math.atan2(b, a)) % 360 / 10) % 36]
        for k, v in enumerate((1.0, light, a, b)):
            into[k] += weight * v
        coloured += 1
    if coloured / count < LEAST:
        return ""

    def around(i: int, k: int) -> float:  # neighbours are the same colour to the eye
        return sum(bins[(i + d) % 36][k] for d in (-2, -1, 0, 1, 2))

    best = max(range(36), key=lambda i: around(i, 0))
    weight = around(best, 0)
    one = min(1.0, weight / sum(b[0] for b in bins) / 0.6)  # a cover of many hues: a paler one
    return _hex(around(best, 1) / weight, around(best, 2) / weight * one, around(best, 3) / weight * one)


def _pixels(digest: str) -> bytes:
    picture = config.ART_DIR / f"{digest}-{min(config.ART_SIZES)}.jpg"
    scale = ["-frames:v", "1", "-vf", f"scale={SIDE}:{SIDE}:flags=area", "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1"]
    try:
        out = subprocess.run([config.FFMPEG, "-v", "error", "-i", str(picture), *scale], capture_output=True, timeout=20, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return b""
    return out.stdout if out.returncode == 0 and len(out.stdout) == SIDE * SIDE * 3 else b""


def find(digest: str) -> str:
    """Finds a cover's colour and keeps it. A picture that cannot be read keeps nothing: it is tried again later."""
    pixels = _pixels(digest)
    if not pixels:
        return ""
    color = of_pixels(pixels)
    with database.lock():
        c = database.conn()
        c.execute("INSERT OR REPLACE INTO cover_colors (art_hash, color) VALUES (?, ?)", (digest, color))
        c.commit()
    return color


def known(digest: str) -> str | None:
    """The colour of a picture that is no album's; None: nobody looked for it yet."""
    rows = database.query("SELECT color FROM cover_colors WHERE art_hash = ?", (digest,))
    return rows[0]["color"] if rows else None


def soon(digest: str) -> None:
    """Finds it in the background: who asks what plays does not wait, the colour is in one of the next answers."""
    global _working
    now = time.monotonic()
    with _lock:
        if not digest or now - _tried.get(digest, -math.inf) < AGAIN:
            return
        _tried[digest] = now
        _waiting.append(digest)
        if _working:
            return
        _working = True
    threading.Thread(target=_work, name="cover-color", daemon=True).start()


def _work() -> None:
    global _working
    while True:
        with _lock:
            if not _waiting:
                _working = False
                return
            digest = _waiting.pop(0)
        try:
            find(digest)
        except sqlite3.Error as e:  # the disk is full, say: the next ones are still tried
            log.warning("A cover's colour could not be kept: %s", e)
