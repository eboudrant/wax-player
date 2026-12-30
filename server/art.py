"""
wax-player: cover art
Album art comes from a folder image or the first track's embedded picture, is resized with ffmpeg to JPEG thumbnails,
and is stored under a content hash: data/art/<hash>-<size>.jpg. The Evo and StreamMagic cache art by URL, so a
changed image must get a new URL (docs/PLAN.md, Phase 0 findings).
"""

from __future__ import annotations

import hashlib
import os
import subprocess
import threading
from pathlib import Path

from server import config, libraries

# Preferred folder image names, before "any image in the folder" (CD rips often use "Artist - Album.jpg")
FOLDER_NAMES = ("folder", "cover", "front", "album", "albumart")


def find_folder_image(folder: Path) -> Path | None:
    try:
        images = [p for p in folder.iterdir() if p.suffix.lower() in config.IMAGE_EXTENSIONS and not libraries.hidden(p.name) and libraries.readable(p.name)]
    except OSError:
        return None
    if not images:
        return None
    for name in FOLDER_NAMES:
        for p in images:
            if p.stem.lower() == name:
                return p

    def size(p: Path) -> int:
        try:
            return p.stat().st_size
        except OSError:
            return -1  # gone or unreadable since the listing

    return max(images, key=size)


def _ffmpeg_jpeg(src: Path, size: int, fmt: str = "", max_pixels: int = 0) -> bytes | None:
    """First picture of src (image file, or attached picture of an audio file), fitted into size x size, as JPEG.
    `fmt`, `max_pixels`: for a file that came from a browser: read as that format only (ffmpeg also opens playlists, which
    name other files), and not when it is huge once decoded."""
    only = ["-protocol_whitelist", "file", "-max_pixels", str(max_pixels), "-f", fmt] if fmt else []
    try:
        out = subprocess.run(
            [
                config.FFMPEG,
                "-v",
                "error",
                *only,
                "-i",
                str(src),
                "-map",
                "0:v:0",
                "-frames:v",
                "1",
                "-vf",
                f"scale={size}:{size}:force_original_aspect_ratio=decrease",
                "-map_metadata",
                "-1",
                "-q:v",
                "3",
                "-f",
                "mjpeg",
                "pipe:1",
            ],
            capture_output=True,
            timeout=60,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    if out.returncode != 0 or not out.stdout.startswith(b"\xff\xd8"):
        return None
    return out.stdout


def make_thumbnails(src: Path, fmt: str = "", max_pixels: int = 0) -> str:
    """Write every size of src's art; return the content hash, or '' if src has no usable picture."""
    largest = _ffmpeg_jpeg(src, max(config.ART_SIZES), fmt, max_pixels)
    if not largest:
        return ""
    digest = hashlib.sha1(largest, usedforsecurity=False).hexdigest()[:16]  # a file name, not a security hash
    for size in config.ART_SIZES:
        dest = config.ART_DIR / f"{digest}-{size}.jpg"
        if dest.exists():
            continue
        data = largest if size == max(config.ART_SIZES) else _ffmpeg_jpeg(src, size, fmt, max_pixels)
        if data:
            # unique temp name: two albums can share one image and be processed at the same time
            tmp = dest.with_name(f".{dest.name}.{os.getpid()}.{threading.get_ident()}.tmp")
            tmp.write_bytes(data)
            tmp.replace(dest)
    return digest


def art_path(name: str) -> Path | None:
    """Resolve a served art file name ('<hash>-<size>.jpg') safely inside ART_DIR."""
    stem = name[:-4] if name.endswith(".jpg") else ""
    digest, _, size = stem.partition("-")
    if not (digest.isalnum() and len(digest) == 16 and size.isdigit() and int(size) in config.ART_SIZES):
        return None
    p = config.ART_DIR / f"{digest}-{size}.jpg"
    return p if p.is_file() else None
