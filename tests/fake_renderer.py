"""Minimal fake UPnP MediaRenderer for testing without the real Evo.

Implements just enough of AVTransport, ConnectionManager and RenderingControl:
SOAP control, GENA SUBSCRIBE + NOTIFY with LastChange, and SetNextAVTransportURI
that advances when the "track" ends. It actually fetches the media and art URLs,
so the media server is exercised too.

  python tests/fake_renderer.py --port 9100 --track-seconds 20 [--no-set-next]
  -> description at http://127.0.0.1:9100/description.xml
"""

from __future__ import annotations

import argparse
import asyncio
import re
import uuid
from xml.sax.saxutils import escape

import aiohttp
from aiohttp import web

SERVICES = {
    "AVTransport": ["SetAVTransportURI", "SetNextAVTransportURI", "Play", "Stop", "Pause", "Seek", "GetPositionInfo", "GetTransportInfo"],
    "ConnectionManager": ["GetProtocolInfo"],
    "RenderingControl": ["GetVolume", "SetVolume"],
}

ARGS = {
    "SetAVTransportURI": (["InstanceID", "CurrentURI", "CurrentURIMetaData"], []),
    "SetNextAVTransportURI": (["InstanceID", "NextURI", "NextURIMetaData"], []),
    "Play": (["InstanceID", "Speed"], []),
    "Stop": (["InstanceID"], []),
    "Pause": (["InstanceID"], []),
    "Seek": (["InstanceID", "Unit", "Target"], []),
    "GetPositionInfo": (["InstanceID"], ["Track", "TrackDuration", "TrackMetaData", "TrackURI", "RelTime", "AbsTime", "RelCount", "AbsCount"]),
    "GetTransportInfo": (["InstanceID"], ["CurrentTransportState", "CurrentTransportStatus", "CurrentSpeed"]),
    "GetProtocolInfo": ([], ["Source", "Sink"]),
    "GetVolume": (["InstanceID", "Channel"], ["CurrentVolume"]),
    "SetVolume": (["InstanceID", "Channel", "DesiredVolume"], []),
}


def scpd(actions: list[str]) -> str:
    acts, vars_ = [], {"A_ARG_TYPE_InstanceID": "ui4", "LastChange": "string"}
    for a in actions:
        ins, outs = ARGS[a]
        args = []
        for n in ins:
            v = f"A_ARG_TYPE_{n}"
            vars_[v] = "ui4" if n == "InstanceID" else "string"
            args.append(f"<argument><name>{n}</name><direction>in</direction><relatedStateVariable>{v}</relatedStateVariable></argument>")
        for n in outs:
            v = f"A_ARG_TYPE_{n}"
            vars_[v] = "string"
            args.append(f"<argument><name>{n}</name><direction>out</direction><relatedStateVariable>{v}</relatedStateVariable></argument>")
        acts.append(f"<action><name>{a}</name><argumentList>{''.join(args)}</argumentList></action>")
    sv = "".join(
        f'<stateVariable sendEvents="{"yes" if k == "LastChange" else "no"}"><name>{k}</name><dataType>{t}</dataType></stateVariable>' for k, t in vars_.items()
    )
    return (
        '<?xml version="1.0"?><scpd xmlns="urn:schemas-upnp-org:service-1-0">'
        "<specVersion><major>1</major><minor>0</minor></specVersion>"
        f"<actionList>{''.join(acts)}</actionList><serviceStateTable>{sv}</serviceStateTable></scpd>"
    )


class Fake:
    def __init__(self, port: int, track_seconds: int, set_next: bool):
        self.port = port
        self.track_seconds = track_seconds
        self.set_next = set_next
        self.udn = f"uuid:{uuid.uuid4()}"
        self.state = "STOPPED"
        self.uri = ""
        self.next_uri = ""
        self.pos = 0
        self.subs: dict[str, str] = {}
        self.seq = 0
        self.fetched: list[str] = []

    def description(self) -> str:
        svcs = []
        for name in SERVICES:
            if name == "AVTransport" and not self.set_next:
                pass
            svcs.append(
                f"<service><serviceType>urn:schemas-upnp-org:service:{name}:1</serviceType>"
                f"<serviceId>urn:upnp-org:serviceId:{name}</serviceId>"
                f"<SCPDURL>/{name}.xml</SCPDURL><controlURL>/ctl/{name}</controlURL>"
                f"<eventSubURL>/evt/{name}</eventSubURL></service>"
            )
        return (
            '<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0">'
            "<specVersion><major>1</major><minor>0</minor></specVersion><device>"
            "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
            "<friendlyName>Fake Evo</friendlyName><manufacturer>Test</manufacturer>"
            f"<modelName>Evo 150 Fake</modelName><UDN>{self.udn}</UDN>"
            f"<serviceList>{''.join(svcs)}</serviceList></device></root>"
        )

    async def notify(self, changes: dict[str, str]) -> None:
        inner = "".join(f'<{k} val="{escape(v, {chr(34): "&quot;"})}"/>' for k, v in changes.items())
        lc = f'<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/"><InstanceID val="0">{inner}</InstanceID></Event>'
        body = (
            '<?xml version="1.0"?><e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">'
            f"<e:property><LastChange>{escape(lc)}</LastChange></e:property></e:propertyset>"
        )
        async with aiohttp.ClientSession() as s:
            for sid, cb in list(self.subs.items()):
                try:
                    await s.request(
                        "NOTIFY",
                        cb,
                        data=body,
                        headers={"CONTENT-TYPE": 'text/xml; charset="utf-8"', "NT": "upnp:event", "NTS": "upnp:propchange", "SID": sid, "SEQ": str(self.seq)},
                    )
                    self.seq += 1
                except Exception as ex:  # noqa: BLE001
                    print("notify failed", ex)

    async def fetch(self, url: str) -> None:
        async with aiohttp.ClientSession() as s:
            async with s.get(url, headers={"Range": "bytes=0-1023", "User-Agent": "FakeEvo"}) as r:
                self.fetched.append(f"{url} -> {r.status} {r.headers.get('Content-Type')}")

    async def tick(self) -> None:
        while True:
            await asyncio.sleep(1)
            if self.state == "PLAYING":
                self.pos += 1
                if self.pos >= self.track_seconds:
                    if self.next_uri:
                        self.uri, self.next_uri, self.pos = self.next_uri, "", 0
                        await self.fetch(self.uri)
                        await self.notify({"CurrentTrackURI": self.uri, "AVTransportURI": self.uri, "TransportState": "PLAYING"})
                    else:
                        self.state = "STOPPED"
                        await self.notify({"TransportState": "STOPPED"})

    async def control(self, req: web.Request) -> web.Response:
        body = await req.text()
        action = req.headers.get("SOAPACTION", "").strip('"').split("#")[-1]
        svc = req.match_info["svc"]

        def arg(n: str) -> str:
            m = re.search(rf"<{n}>(.*?)</{n}>", body, re.S)
            return m.group(1) if m else ""

        out: dict[str, str] = {}
        if action == "SetAVTransportURI":
            self.uri = arg("CurrentURI").replace("&amp;", "&")
            meta = arg("CurrentURIMetaData")
            art = re.search(r"albumArtURI&gt;(.*?)&lt;", meta)
            await self.fetch(self.uri)
            if art:
                await self.fetch(art.group(1).replace("&amp;amp;", "&"))
            self.pos = 0
            await self.notify({"AVTransportURI": self.uri, "CurrentTrackURI": self.uri, "TransportState": "STOPPED"})
        elif action == "SetNextAVTransportURI":
            if not self.set_next:
                return web.Response(status=500, text="not supported")
            self.next_uri = arg("NextURI").replace("&amp;", "&")
            await self.notify({"NextAVTransportURI": self.next_uri})
        elif action == "Play":
            self.state = "PLAYING"
            await self.notify({"TransportState": "PLAYING"})
        elif action in ("Stop", "Pause"):
            self.state = "STOPPED" if action == "Stop" else "PAUSED_PLAYBACK"
            await self.notify({"TransportState": self.state})
        elif action == "Seek":
            h, m, s = arg("Target").split(":")
            self.pos = max(0, min(int(h) * 3600 + int(m) * 60 + int(float(s)), self.track_seconds - 1))
            # fake renderer: seeking means "a few seconds left"
            self.pos = max(self.pos, self.track_seconds - 5)
        elif action == "GetPositionInfo":
            out = {
                "Track": "1",
                "TrackDuration": "0:00:00",
                "TrackMetaData": "",
                "TrackURI": self.uri,
                "RelTime": f"0:00:{self.pos:02d}" if self.pos < 60 else "0:01:00",
                "AbsTime": "",
                "RelCount": "0",
                "AbsCount": "0",
            }
        elif action == "GetTransportInfo":
            out = {"CurrentTransportState": self.state, "CurrentTransportStatus": "OK", "CurrentSpeed": "1"}
        elif action == "GetProtocolInfo":
            out = {"Source": "", "Sink": "http-get:*:audio/flac:*,http-get:*:audio/mpeg:*,http-get:*:audio/wav:*,http-get:*:audio/aiff:*"}
        elif action == "GetVolume":
            out = {"CurrentVolume": "30"}
        resp_args = "".join(f"<{k}>{escape(v)}</{k}>" for k, v in out.items())
        xml = (
            '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
            's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>'
            f'<u:{action}Response xmlns:u="urn:schemas-upnp-org:service:{svc}:1">{resp_args}</u:{action}Response>'
            "</s:Body></s:Envelope>"
        )
        return web.Response(text=xml, content_type="text/xml")

    async def subscribe(self, req: web.Request) -> web.Response:
        if req.method == "UNSUBSCRIBE":
            self.subs.pop(req.headers.get("SID", ""), None)
            return web.Response()
        sid = req.headers.get("SID") or f"uuid:{uuid.uuid4()}"
        cb = req.headers.get("CALLBACK", "").strip("<>")
        if cb:
            self.subs[sid] = cb
        return web.Response(headers={"SID": sid, "TIMEOUT": "Second-1800"})

    def app(self) -> web.Application:
        a = web.Application()
        a.router.add_get("/description.xml", lambda r: web.Response(text=self.description(), content_type="text/xml"))
        for name, acts in SERVICES.items():
            if name == "AVTransport" and not self.set_next:
                acts = [x for x in acts if x != "SetNextAVTransportURI"]
            a.router.add_get(f"/{name}.xml", lambda r, acts=acts: web.Response(text=scpd(acts), content_type="text/xml"))
        a.router.add_post("/ctl/{svc}", self.control)
        a.router.add_route("SUBSCRIBE", "/evt/{svc}", self.subscribe)
        a.router.add_route("UNSUBSCRIBE", "/evt/{svc}", self.subscribe)
        return a


async def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=9100)
    ap.add_argument("--track-seconds", type=int, default=20)
    ap.add_argument("--no-set-next", action="store_true")
    a = ap.parse_args()
    fake = Fake(a.port, a.track_seconds, not a.no_set_next)
    runner = web.AppRunner(fake.app())
    await runner.setup()
    await web.TCPSite(runner, "0.0.0.0", a.port).start()
    print(f"fake renderer at http://127.0.0.1:{a.port}/description.xml", flush=True)
    asyncio.create_task(fake.tick())
    try:
        while True:
            await asyncio.sleep(3600)
    finally:
        print("fetched:", *fake.fetched, sep="\n  ")


if __name__ == "__main__":
    asyncio.run(main())
