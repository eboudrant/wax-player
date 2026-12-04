#!/usr/bin/env python3
"""Play a whole album folder on a UPnP renderer, chaining tracks with SetNextAVTransportURI.

A listening test for gapless playback, built on the Phase 0 spike helpers. Tracks are ordered by
disc/track number tags (then file name). Each time the renderer moves to a new track, the one after
it is queued with SetNextAVTransportURI, so the renderer chains on its own. Every track change and
every HTTP request from the renderer is logged with a timestamp.

Usage:
  python tools/play_album.py --location http://<evo>:8050/<udn>/description.xml --album-dir "/Volumes/music/..."
  python tools/play_album.py --location ... --album-dir ... --start 10     # begin at track 10

Ctrl-C stops playback on the renderer.
"""

from __future__ import annotations

import argparse
import asyncio
import re
import sys
import time
import unicodedata
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from async_upnp_client.aiohttp import AiohttpRequester
from async_upnp_client.client_factory import UpnpFactory

sys.path.insert(0, str(Path(__file__).resolve().parent))
from spike_evo import (  # noqa: E402
    AUDIO_EXT,
    AVT,
    MIME,
    MediaServer,
    call,
    didl,
    extract_embedded_art,
    find_folder_art,
    local_ip_towards,
    log,
    read_tags,
    sniff_image_mime,
    track_duration,
)


def track_key(path: Path) -> tuple[int, int, str]:
    """(disc, track, name) from tags; works for FLAC/MP3 (easy keys) and AIFF/WAV (ID3 frames)."""
    disc = num = 0
    try:
        import mutagen

        f = mutagen.File(path)
        tags = f.tags if f is not None else None
        if tags is not None:
            if hasattr(tags, "getall"):
                trck, tpos = tags.getall("TRCK"), tags.getall("TPOS")
                t = str(trck[0].text[0]) if trck else ""
                d = str(tpos[0].text[0]) if tpos else ""
            else:
                t = str((tags.get("tracknumber") or [""])[0])
                d = str((tags.get("discnumber") or [""])[0])
            m = re.match(r"\d+", t)
            num = int(m.group()) if m else 0
            m = re.match(r"\d+", d)
            disc = int(m.group()) if m else 0
    except Exception:  # noqa: BLE001
        pass
    return disc, num, path.name


class EchoList(list):
    """Echo renderer media requests live, so a late fetch of the next track shows at the transition."""

    def append(self, line: str) -> None:
        super().append(line)
        if "/media/" in line:
            log(f"    renderer fetch: {line.split(' ua=')[0].split(' ', 1)[1]}")


def read_cue(album: Path) -> tuple[dict[str, str], dict[str, dict[str, str]]]:
    """Album-level and per-file tags from a .cue sheet (EAC-style, one FILE per track)."""
    album_tags: dict[str, str] = {}
    per_file: dict[str, dict[str, str]] = {}
    for cue in album.glob("*.cue"):
        raw = cue.read_bytes()
        try:
            text = raw.decode("utf-8-sig")
        except UnicodeDecodeError:
            text = raw.decode("latin-1")
        current: dict[str, str] | None = None
        for line in text.splitlines():
            m = re.match(r'\s*(FILE|TITLE|PERFORMER)\s+"(.*)"', line)
            if not m:
                continue
            key, val = m.groups()
            if key == "FILE":
                current = per_file.setdefault(unicodedata.normalize("NFC", val), {})
            elif current is None:
                album_tags["album" if key == "TITLE" else "albumartist"] = val
            else:
                current["title" if key == "TITLE" else "artist"] = val
        break
    return album_tags, per_file


def fill_tags(path: Path, tags: dict[str, str], cue: tuple[dict[str, str], dict[str, dict[str, str]]]) -> dict[str, str]:
    """Fill missing tags from the cue sheet, then from "NN - Artist - Title" file names and the folder name."""
    album_tags, per_file = cue
    out = dict(tags)
    untitled = not out["title"] or out["title"] == path.stem
    # NFC on both sides: the cue is NFC, while SMB/APFS can return file names as NFD
    c = per_file.get(unicodedata.normalize("NFC", path.name), {})
    if untitled and c.get("title"):
        out["title"] = c["title"]
        untitled = False
    if not out["artist"] and c.get("artist", "").strip(". "):
        out["artist"] = c["artist"]
    if not out["album"]:
        out["album"] = album_tags.get("album", "")
    m = re.match(r"\d+\s*-\s*(.+?)\s+-\s+(.+)$", unicodedata.normalize("NFC", path.stem))
    if m:
        if untitled:
            out["title"] = m.group(2)
        if not out["artist"]:
            out["artist"] = m.group(1)
    if not out["artist"]:
        out["artist"] = album_tags.get("albumartist", "")
    if not out["album"]:
        out["album"] = path.parent.name.split(" - ", 1)[-1]
    return out


def fmt(sec: float) -> str:
    h, rem = divmod(int(sec), 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}"


async def run(args: argparse.Namespace) -> int:
    album = Path(args.album_dir)
    tracks = sorted((p for p in album.iterdir() if p.suffix.lower() in AUDIO_EXT and not p.name.startswith(".")), key=track_key)
    if not tracks:
        sys.exit(f"no audio files in {album}")
    if args.end:
        tracks = tracks[: args.end]
    start = max(0, args.start - 1)
    if start >= len(tracks):
        sys.exit(f"--start {args.start} but the album has {len(tracks)} tracks")

    requester = AiohttpRequester(timeout=10)
    factory = UpnpFactory(requester, non_strict=True)
    dev = await factory.async_create_device(args.location)
    avt = dev.service(AVT)
    log(f"renderer: {dev.friendly_name} ({dev.model_name})")

    host_ip = args.host_ip or local_ip_towards(urlparse(dev.device_url).hostname or "")
    art = extract_embedded_art(tracks[0])
    if not art and (fa := find_folder_art(tracks[0])):
        data = fa.read_bytes()
        art = (data, sniff_image_mime(data, "image/jpeg"))

    server = MediaServer(tracks, art, host_ip, args.port)
    server.requests = EchoList()
    await server.start()

    cue = read_cue(album)
    tags = [fill_tags(t, read_tags(t), cue) for t in tracks]
    durs = [track_duration(t) for t in tracks]
    metas = [didl(server.track_url(i), MIME.get(t.suffix.lower(), "audio/*"), tags[i], server.art_url(), durs[i])
             for i, t in enumerate(tracks)]
    total = sum(d or 0 for d in durs[start:])
    log(f"album: {tags[0]['album'] or album.name} | {len(tracks)} tracks | playing {start + 1}..{len(tracks)} ({fmt(total)})")
    for i in range(start, len(tracks)):
        log(f"  {i + 1:2d}. {tags[i]['artist']} - {tags[i]['title']} ({fmt(durs[i] or 0)})")

    def index_of(uri: str) -> int | None:
        m = re.search(r"/media/(\d+)\.", uri or "")
        return int(m.group(1)) if m else None

    async def queue_next(i: int) -> None:
        if i + 1 < len(tracks):
            await call(avt, "SetNextAVTransportURI", InstanceID=0, NextURI=server.track_url(i + 1), NextURIMetaData=metas[i + 1])
            log(f"  queued next: {i + 2}. {tags[i + 1]['title']}")

    try:
        await call(avt, "SetAVTransportURI", InstanceID=0, CurrentURI=server.track_url(start), CurrentURIMetaData=metas[start])
        await call(avt, "Play", InstanceID=0, Speed="1")
        current = start
        log(f"▶ {current + 1}. {tags[current]['artist']} - {tags[current]['title']}")
        await asyncio.sleep(2)
        await queue_next(current)

        stopped_since: float | None = None
        while True:
            await asyncio.sleep(1)
            try:
                pos: dict[str, Any] = await call(avt, "GetPositionInfo", InstanceID=0)
                info: dict[str, Any] = await call(avt, "GetTransportInfo", InstanceID=0)
            except Exception as ex:  # noqa: BLE001
                log(f"  poll failed: {ex}")
                continue
            idx = index_of(pos.get("TrackURI", ""))
            state = info.get("CurrentTransportState", "")
            if idx is not None and idx != current:
                log(f"▶ {idx + 1}. {tags[idx]['artist']} - {tags[idx]['title']}  (renderer moved on its own)")
                current = idx
                await queue_next(current)
            if state == "STOPPED":
                stopped_since = stopped_since or time.time()
                if time.time() - stopped_since > 5:
                    log(f"renderer STOPPED on track {current + 1}" + (" (end of album)" if current == len(tracks) - 1 else ""))
                    break
            else:
                stopped_since = None
    except (KeyboardInterrupt, asyncio.CancelledError):
        log("interrupted, stopping playback")
        try:
            await call(avt, "Stop", InstanceID=0)
        except Exception:  # noqa: BLE001
            pass
    finally:
        await server.stop()
    return 0


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--location", required=True, help="renderer description URL")
    ap.add_argument("--album-dir", required=True, help="album folder")
    ap.add_argument("--start", type=int, default=1, help="track number to start from (default 1)")
    ap.add_argument("--end", type=int, default=0, help="last track number to play (default: all)")
    ap.add_argument("--host-ip", help="IP the renderer should use to reach this machine (auto by default)")
    ap.add_argument("--port", type=int, default=8784, help="media HTTP port (default 8784)")
    args = ap.parse_args()
    try:
        sys.exit(asyncio.run(run(args)))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
