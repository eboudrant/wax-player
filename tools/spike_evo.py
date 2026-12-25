#!/usr/bin/env python3
"""Phase 0 spike: probe a UPnP MediaRenderer (Cambridge Evo) before building wax-player.

What it checks, in order:
  1. SSDP discovery of MediaRenderers (or use --location to skip discovery)
  2. Device description and available AVTransport actions
  3. ConnectionManager.GetProtocolInfo (which formats the renderer accepts)
  4. Serves two local tracks + cover art over HTTP and plays track 1 with DIDL-Lite
     metadata, including upnp:albumArtURI (check the Evo screen and StreamMagic)
  5. SetNextAVTransportURI with track 2, seeks near the end of track 1 and watches
     whether the renderer moves to track 2 on its own (gapless support)
  6. GENA event subscription on AVTransport (LastChange)

Writes a JSON report (spike-report.json by default).

Usage:
  python tools/spike_evo.py --list
  python tools/spike_evo.py --name Evo --tracks /music/Album/01.flac /music/Album/02.flac
  python tools/spike_evo.py --location http://192.168.1.50:8080/description.xml --album-dir /music/Album

Run it on the same LAN as the Evo. In Docker, use network_mode: host.
"""

from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import mimetypes
import socket
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any
from urllib.parse import urlparse
from xml.sax.saxutils import escape

from aiohttp import web
from async_upnp_client.aiohttp import AiohttpNotifyServer, AiohttpRequester
from async_upnp_client.client_factory import UpnpFactory
from async_upnp_client.search import async_search

AVT = "urn:schemas-upnp-org:service:AVTransport:1"
RC = "urn:schemas-upnp-org:service:RenderingControl:1"
CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
RENDERER_ST = "urn:schemas-upnp-org:device:MediaRenderer:1"
AUDIO_EXT = {".flac", ".mp3", ".wav", ".aif", ".aiff"}
MIME = {
    ".flac": "audio/flac",
    ".mp3": "audio/mpeg",
    ".wav": "audio/wav",
    ".aif": "audio/aiff",
    ".aiff": "audio/aiff",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
}
DLNA_FLAGS = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"


def log(msg: str) -> None:
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


# ── Discovery ──────────────────────────────────────────────────────────────


async def discover(timeout: int, source_ip: str | None = None) -> list[dict[str, str]]:
    found: dict[str, dict[str, str]] = {}

    async def on_response(headers: Any) -> None:
        loc = headers.get("location")
        if loc and loc not in found:
            found[loc] = {"location": loc, "server": headers.get("server", ""), "usn": headers.get("usn", "")}

    # Bind to a concrete LAN IP: with two interfaces on one subnet (Ethernet + Wi-Fi),
    # macOS refuses multicast sends from 0.0.0.0 with "No route to host".
    source_ip = source_ip or local_ip_towards("239.255.255.250")
    await async_search(on_response, timeout=timeout, search_target=RENDERER_ST, source=(source_ip, 0))
    return list(found.values())


async def load_devices(factory: UpnpFactory, entries: list[dict[str, str]]) -> list[Any]:
    devices = []
    for e in entries:
        try:
            devices.append(await factory.async_create_device(e["location"]))
        except Exception as ex:  # noqa: BLE001 - spike, report and move on
            log(f"  could not load {e['location']}: {ex}")
    return devices


# ── Local media server ─────────────────────────────────────────────────────


def local_ip_towards(host: str) -> str:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((host, 9))
        return s.getsockname()[0]
    finally:
        s.close()


def sniff_image_mime(data: bytes, declared: str) -> str:
    """Trust the bytes over the tag: some taggers declare the wrong MIME type."""
    if data[:3] == b"\xff\xd8\xff":
        return "image/jpeg"
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        return "image/png"
    return declared or "image/jpeg"


def extract_embedded_art(track: Path) -> tuple[bytes, str] | None:
    try:
        import mutagen
        from mutagen.flac import FLAC
        from mutagen.id3 import ID3
    except ImportError:
        return None
    try:
        f = mutagen.File(track)
        if isinstance(f, FLAC) and f.pictures:
            p = f.pictures[0]
            return p.data, sniff_image_mime(p.data, p.mime)
        tags = getattr(f, "tags", None)
        if isinstance(tags, ID3):
            for key in tags.keys():
                if key.startswith("APIC"):
                    apic = tags[key]
                    return apic.data, sniff_image_mime(apic.data, apic.mime)
    except Exception:  # noqa: BLE001
        return None
    return None


def find_folder_art(track: Path) -> Path | None:
    for name in ("folder.jpg", "Folder.jpg", "cover.jpg", "Cover.jpg", "folder.png", "cover.png", "front.jpg"):
        p = track.parent / name
        if p.exists():
            return p
    # CD rips often name the image after the album ("Artist - Album.jpg"): take the largest image
    images = [p for p in track.parent.iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png") and not p.name.startswith(".")]
    return max(images, key=lambda p: p.stat().st_size) if images else None


def read_tags(track: Path) -> dict[str, str]:
    out = {"title": track.stem, "artist": "", "album": ""}
    try:
        import mutagen

        f = mutagen.File(track, easy=True)
        if f and f.tags:
            for k in out:
                v = f.tags.get(k)
                if v:
                    out[k] = str(v[0])
        # easy=True has no key mapping for AIFF/WAV: their ID3 tags come back as raw frames.
        raw = mutagen.File(track)
        id3 = {"title": ("TIT2",), "artist": ("TPE1", "TPE2"), "album": ("TALB",)}
        if raw is not None and raw.tags is not None and hasattr(raw.tags, "getall"):
            for k, frames in id3.items():
                if out[k] and out[k] != track.stem:
                    continue
                for fr in frames:
                    vals = raw.tags.getall(fr)
                    if vals and vals[0].text:
                        out[k] = str(vals[0].text[0])
                        break
    except Exception:  # noqa: BLE001
        pass
    return out


def track_duration(track: Path) -> float | None:
    try:
        import mutagen

        f = mutagen.File(track)
        # not "if f": a FileType with no tags is falsy (len(tags) == 0), e.g. an untagged WAV
        return float(f.info.length) if f is not None and f.info else None
    except Exception:  # noqa: BLE001
        return None


class MediaServer:
    """Serves tracks and art with Range support so the renderer can pull them."""

    def __init__(self, tracks: list[Path], art: tuple[bytes, str] | None, host_ip: str, port: int):
        self.tracks = tracks
        self.art = art
        self.host_ip = host_ip
        self.port = port
        self.requests: list[str] = []
        self.runner: web.AppRunner | None = None

    def track_url(self, i: int) -> str:
        return f"http://{self.host_ip}:{self.port}/media/{i}{self.tracks[i].suffix.lower()}"

    def art_url(self) -> str | None:
        if not self.art:
            return None
        ext = ".png" if "png" in self.art[1] else ".jpg"
        # Content-addressed: the Evo and StreamMagic cache art by URL, so a fixed URL shows the previous cover
        digest = hashlib.sha1(self.art[0]).hexdigest()[:12]
        return f"http://{self.host_ip}:{self.port}/art/cover-{digest}{ext}"

    async def _media(self, req: web.Request) -> web.StreamResponse:
        i = int(req.match_info["idx"])
        stamp = time.strftime("%H:%M:%S")
        self.requests.append(f"{stamp} {req.method} {req.path} range={req.headers.get('Range', '-')} ua={req.headers.get('User-Agent', '-')}")
        path = self.tracks[i]
        mime = MIME.get(path.suffix.lower(), mimetypes.guess_type(path.name)[0] or "application/octet-stream")
        resp = web.FileResponse(
            path,
            headers={
                "Content-Type": mime,
                "contentFeatures.dlna.org": DLNA_FLAGS,
                "transferMode.dlna.org": "Streaming",
                "Accept-Ranges": "bytes",
            },
        )
        return resp

    async def _art(self, req: web.Request) -> web.Response:
        self.requests.append(f"{time.strftime('%H:%M:%S')} {req.method} {req.path} ua={req.headers.get('User-Agent', '-')}")
        assert self.art
        return web.Response(body=self.art[0], content_type=self.art[1].split(";")[0])

    async def start(self) -> None:
        app = web.Application()
        app.router.add_route("GET", r"/media/{idx:\d+}{ext:\.\w+}", self._media)
        app.router.add_route("HEAD", r"/media/{idx:\d+}{ext:\.\w+}", self._media)
        app.router.add_get(r"/art/cover{ext:(-[0-9a-f]+)?\.\w+}", self._art)
        self.runner = web.AppRunner(app, access_log=None)
        await self.runner.setup()
        await web.TCPSite(self.runner, "0.0.0.0", self.port).start()
        log(f"media server on http://{self.host_ip}:{self.port}")

    async def stop(self) -> None:
        if self.runner:
            await self.runner.cleanup()


# ── DIDL-Lite ──────────────────────────────────────────────────────────────


def didl(url: str, mime: str, tags: dict[str, str], art_url: str | None, duration: float | None) -> str:
    dur = ""
    if duration:
        h, rem = divmod(int(duration), 3600)
        m, s = divmod(rem, 60)
        dur = f' duration="{h}:{m:02d}:{s:02d}.000"'
    art = f"<upnp:albumArtURI>{escape(art_url)}</upnp:albumArtURI>" if art_url else ""
    return (
        '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" '
        'xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" '
        'xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/">'
        '<item id="1" parentID="0" restricted="1">'
        f"<dc:title>{escape(tags['title'])}</dc:title>"
        f"<upnp:artist>{escape(tags['artist'])}</upnp:artist>"
        f"<dc:creator>{escape(tags['artist'])}</dc:creator>"
        f"<upnp:album>{escape(tags['album'])}</upnp:album>"
        f"{art}"
        "<upnp:class>object.item.audioItem.musicTrack</upnp:class>"
        f'<res protocolInfo="http-get:*:{mime}:{DLNA_FLAGS}"{dur}>{escape(url)}</res>'
        "</item></DIDL-Lite>"
    )


# ── Events ─────────────────────────────────────────────────────────────────


def parse_last_change(xml: str) -> dict[str, str]:
    out: dict[str, str] = {}
    try:
        root = ET.fromstring(xml)
        for el in root.iter():
            tag = el.tag.split("}")[-1]
            if "val" in el.attrib and tag not in ("Event", "InstanceID"):
                out[tag] = el.attrib["val"]
    except ET.ParseError:
        pass
    return out


class EventLog:
    def __init__(self) -> None:
        self.events: list[dict[str, Any]] = []
        self.state: dict[str, str] = {}

    def on_event(self, service: Any, variables: list[Any]) -> None:
        for var in variables:
            if var.name == "LastChange" and var.value:
                changes = parse_last_change(var.value)
                self.state.update(changes)
                interesting = {
                    k: v
                    for k, v in changes.items()
                    if k in ("TransportState", "CurrentTrackURI", "AVTransportURI", "NextAVTransportURI", "CurrentTrackDuration")
                }
                if interesting:
                    log(f"  event: {interesting}")
                self.events.append({"t": time.time(), **changes})


# ── Spike ──────────────────────────────────────────────────────────────────


async def call(service: Any, action: str, **kwargs: Any) -> dict[str, Any]:
    return dict(await service.action(action).async_call(**kwargs))


async def wait_for(pred, timeout: float, poll) -> bool:
    end = time.time() + timeout
    while time.time() < end:
        await poll()
        if pred():
            return True
        await asyncio.sleep(1)
    return False


def pick_tracks(args: argparse.Namespace) -> list[Path]:
    if args.tracks:
        tracks = [Path(t) for t in args.tracks]
    elif args.album_dir:
        tracks = sorted(p for p in Path(args.album_dir).iterdir() if p.suffix.lower() in AUDIO_EXT)[:2]
    else:
        sys.exit("give --tracks or --album-dir")
    for t in tracks:
        if not t.exists():
            sys.exit(f"not found: {t}")
    if len(tracks) == 1:
        tracks = tracks * 2
    return tracks[:2]


async def run(args: argparse.Namespace) -> int:
    requester = AiohttpRequester(timeout=10)
    factory = UpnpFactory(requester, non_strict=True)
    report: dict[str, Any] = {"started": time.strftime("%Y-%m-%dT%H:%M:%S")}

    # 1. discovery
    if args.location:
        entries = [{"location": args.location}]
    else:
        log(f"searching for MediaRenderers ({args.timeout}s)...")
        entries = await discover(args.timeout, args.host_ip)
    devices = await load_devices(factory, entries)
    log(f"found {len(devices)} renderer(s):")
    for d in devices:
        log(f"  - {d.friendly_name} | {d.manufacturer} {d.model_name} | {d.device_url}")
    report["renderers"] = [{"name": d.friendly_name, "manufacturer": d.manufacturer, "model": d.model_name, "location": d.device_url} for d in devices]
    if args.list:
        return 0

    matches = [d for d in devices if args.name.lower() in (d.friendly_name or "").lower() or args.name.lower() in (d.model_name or "").lower()]
    if not matches:
        log(f"no renderer matching '{args.name}'")
        return 1
    dev = matches[0]
    log(f"using: {dev.friendly_name}")

    # 2. services and actions
    avt = dev.service(AVT) if dev.has_service(AVT) else None
    cm = dev.service(CM) if dev.has_service(CM) else None
    rc = dev.service(RC) if dev.has_service(RC) else None
    if not avt:
        log("no AVTransport service, cannot continue")
        return 1
    actions = sorted(avt.actions.keys())
    report["avtransport_actions"] = actions
    report["has_set_next"] = "SetNextAVTransportURI" in actions
    report["rendering_control"] = sorted(rc.actions.keys()) if rc else None
    log(f"AVTransport actions: {', '.join(actions)}")

    # 3. protocol info
    if cm:
        try:
            sink = (await call(cm, "GetProtocolInfo")).get("Sink", "")
            formats = sorted({p.split(":")[2] for p in sink.split(",") if p.count(":") >= 3})
            report["sink_formats"] = formats
            report["sink_protocol_info_raw"] = sink
            log(f"accepted formats: {', '.join(formats)}")
        except Exception as ex:  # noqa: BLE001
            log(f"GetProtocolInfo failed: {ex}")

    # 4. media server
    tracks = pick_tracks(args)
    renderer_host = urlparse(dev.device_url).hostname or ""
    host_ip = args.host_ip or local_ip_towards(renderer_host)
    art = extract_embedded_art(tracks[0])
    art_source = "embedded"
    if not art and (fa := find_folder_art(tracks[0])):
        data = fa.read_bytes()
        art = (data, sniff_image_mime(data, MIME.get(fa.suffix.lower(), "image/jpeg")))
        art_source = str(fa.name)
    if not art:
        art_source = "none"
    report["art_source"] = art_source
    server = MediaServer(tracks, art, host_ip, args.port)
    await server.start()

    # 6. events (subscribe before playing)
    events = EventLog()
    notify = None
    try:
        notify = AiohttpNotifyServer(requester, source=(host_ip, args.event_port))
        await notify.async_start_server()
        avt.on_event = events.on_event
        await notify.event_handler.async_subscribe(avt)
        report["events_subscribed"] = True
        log(f"subscribed to AVTransport events via {notify.callback_url}")
    except Exception as ex:  # noqa: BLE001
        report["events_subscribed"] = False
        log(f"event subscription failed: {ex}")

    async def poll() -> None:
        try:
            pos = await call(avt, "GetPositionInfo", InstanceID=0)
            events.state["_poll_TrackURI"] = pos.get("TrackURI", "")
            events.state["_poll_RelTime"] = pos.get("RelTime", "")
        except Exception:  # noqa: BLE001
            pass

    try:
        # play track 1
        metas = []
        for i, t in enumerate(tracks):
            tags = read_tags(t)
            mime = MIME.get(t.suffix.lower(), "audio/flac")
            metas.append(didl(server.track_url(i), mime, tags, server.art_url(), track_duration(t)))
        log(f"playing track 1: {tracks[0].name} (art: {art_source})")
        await call(avt, "SetAVTransportURI", InstanceID=0, CurrentURI=server.track_url(0), CurrentURIMetaData=metas[0])
        await call(avt, "Play", InstanceID=0, Speed="1")
        playing = await wait_for(
            lambda: events.state.get("TransportState") == "PLAYING" or events.state.get("_poll_RelTime", "0:00:00") not in ("", "0:00:00", "00:00:00"), 20, poll
        )
        report["play_ok"] = playing
        log("playback started" if playing else "playback did not start within 20s")

        if not args.yes:
            ans = await asyncio.to_thread(input, ">>> Is the cover art + title showing on the Evo and in StreamMagic? [y/n] ")
            report["art_visible"] = ans.strip().lower().startswith("y")

        # 5. gapless
        if report["has_set_next"]:
            try:
                await call(avt, "SetNextAVTransportURI", InstanceID=0, NextURI=server.track_url(1), NextURIMetaData=metas[1])
                report["set_next_accepted"] = True
                log("SetNextAVTransportURI accepted")
            except Exception as ex:  # noqa: BLE001
                report["set_next_accepted"] = False
                log(f"SetNextAVTransportURI rejected: {ex}")

            dur = track_duration(tracks[0])
            if dur and dur > 30 and args.seek_lead > 0:
                target = max(1, int(dur) - args.seek_lead)
                h, rem = divmod(target, 3600)
                m, s = divmod(rem, 60)
                try:
                    await call(avt, "Seek", InstanceID=0, Unit="REL_TIME", Target=f"{h}:{m:02d}:{s:02d}")
                    report["seek_ok"] = True
                    log(f"seeked to {h}:{m:02d}:{s:02d}, waiting for automatic transition...")
                except Exception as ex:  # noqa: BLE001
                    report["seek_ok"] = False
                    log(f"seek failed ({ex}), waiting for track 1 to finish naturally")
                    target = 0
                wait = (dur - target if target else dur) + 25
            else:
                wait = (dur or 60) + 25
                log(f"no seek: letting track 1 play to its end (up to {int(wait)} s)...")

            # Use a distinct path for track 2 so a transition is detectable even if both files are the same
            t2 = server.track_url(1)
            moved = await wait_for(
                lambda: t2 in (events.state.get("CurrentTrackURI", ""), events.state.get("AVTransportURI", ""), events.state.get("_poll_TrackURI", "")),
                wait,
                poll,
            )
            report["gapless_transition"] = moved
            log(
                "renderer advanced to track 2 by itself: gapless queueing works"
                if moved
                else "renderer did NOT advance to track 2: plan on server-side advance"
            )
            if moved and not args.yes:
                ans = await asyncio.to_thread(input, ">>> Was the transition gap-free to your ears? [y/n] ")
                report["gap_free_by_ear"] = ans.strip().lower().startswith("y")
        else:
            report["gapless_transition"] = False
            log("no SetNextAVTransportURI action: plan on server-side advance")

        if rc:
            try:
                report["volume"] = (await call(rc, "GetVolume", InstanceID=0, Channel="Master")).get("CurrentVolume")
            except Exception:  # noqa: BLE001
                pass

        if not args.keep_playing:
            await call(avt, "Stop", InstanceID=0)
    finally:
        report["http_requests_from_renderer"] = server.requests
        report["events"] = events.events
        if notify:
            try:
                await notify.event_handler.async_unsubscribe_all()
                await notify.async_stop_server()
            except Exception:  # noqa: BLE001
                pass
        await server.stop()
        Path(args.report).write_text(json.dumps(report, indent=2))
        log(f"report written to {args.report}")

    summary = {
        k: report.get(k)
        for k in ("play_ok", "art_visible", "has_set_next", "set_next_accepted", "gapless_transition", "gap_free_by_ear", "events_subscribed", "sink_formats")
    }
    print(json.dumps(summary, indent=2))
    return 0


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--list", action="store_true", help="only list renderers and exit")
    ap.add_argument("--name", default="Evo", help="match renderer friendly name or model (default: Evo)")
    ap.add_argument("--location", help="device description URL, skips SSDP discovery")
    ap.add_argument("--tracks", nargs="+", help="one or two audio files")
    ap.add_argument("--album-dir", help="folder; the first two audio files are used")
    ap.add_argument("--host-ip", help="IP the renderer should use to reach this machine (auto by default)")
    ap.add_argument("--port", type=int, default=8780, help="media HTTP port (default 8780)")
    ap.add_argument("--event-port", type=int, default=8781, help="event callback port (default 8781)")
    ap.add_argument("--timeout", type=int, default=5, help="SSDP search seconds")
    ap.add_argument("--report", default="spike-report.json")
    ap.add_argument("--yes", action="store_true", help="non-interactive, skip the questions")
    ap.add_argument("--seek-lead", type=int, default=12, help="seek to this many seconds before the end of track 1; 0 = no seek, play through (default 12)")
    ap.add_argument("--keep-playing", action="store_true", help="do not Stop at the end")
    args = ap.parse_args()
    try:
        sys.exit(asyncio.run(run(args)))
    except KeyboardInterrupt:
        sys.exit(130)


if __name__ == "__main__":
    main()
