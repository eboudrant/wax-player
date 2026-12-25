"""A pretend Sonos home over HTTP, for the tests: each speaker with its description (root device ZonePlayer, the renderer
inside it) and the services wax-player uses. Written from the community's documentation (sonos.svrooij.io, SoCo), not from a real
speaker. Rooms, addresses and serial numbers are invented."""

from __future__ import annotations

import http.server
import re
import threading
from xml.sax.saxutils import escape, unescape

SERVICES = {
    "ZoneGroupTopology": "/ZoneGroupTopology/Control",
    "AVTransport": "/MediaRenderer/AVTransport/Control",
    "RenderingControl": "/MediaRenderer/RenderingControl/Control",
    "GroupRenderingControl": "/MediaRenderer/GroupRenderingControl/Control",
}


class Fault(Exception):
    pass


class Speaker:
    def __init__(self, home: Home, uid: str, room: str, invisible: bool, satellite_of: str):
        self.home, self.uid, self.room, self.invisible, self.satellite_of = home, uid, room, invisible, satellite_of
        self.leader = satellite_of or uid
        self.transport, self.uri, self.next_uri, self.volume, self.rel = "STOPPED", "", "", 20, 0
        self.calls: list[str] = []
        self.topology_fault = False
        speaker = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def _send(self, text: str, status: int = 200):
                body = text.encode()
                self.send_response(status)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                self._send(speaker.description() if self.path == "/xml/device_description.xml" else speaker.scpd())

            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"])).decode()
                service, action = re.search(r'service:(\w+):1#(\w+)"', self.headers["SOAPACTION"]).groups()
                args = {k: unescape(v) for k, v in re.findall(r"<(\w+)>([^<]*)</\1>", body)}
                try:
                    out = speaker.answer(service, action, args)
                except Fault as e:
                    return self._send(f"<Envelope><UPnPError><errorCode>{e}</errorCode></UPnPError></Envelope>", 500)
                inner = "".join(f"<{k}>{escape(str(v))}</{k}>" for k, v in out.items())
                self._send(f'<Envelope><Body><u:{action}Response xmlns:u="x">{inner}</u:{action}Response></Body></Envelope>')

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.location = f"http://127.0.0.1:{self.server.server_port}/xml/device_description.xml"
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True).start()

    @property
    def udn(self) -> str:
        return f"uuid:{self.uid}"

    def description(self) -> str:
        def services(names):
            return "".join(
                f"<service><serviceType>urn:schemas-upnp-org:service:{n}:1</serviceType><controlURL>{SERVICES[n]}</controlURL>"
                f"<eventSubURL>/e</eventSubURL><SCPDURL>/scpd.xml</SCPDURL></service>"
                for n in names
            )

        return (
            '<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>'
            "<deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>"
            f"<friendlyName>127.0.0.1 - Sonos One - {self.uid}</friendlyName><manufacturer>Sonos, Inc.</manufacturer><modelName>Sonos One</modelName>"
            f"<UDN>{self.udn}</UDN><roomName>{escape(self.room)}</roomName><serviceList>{services(['ZoneGroupTopology'])}</serviceList><deviceList><device>"
            f"<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>{escape(self.room)} - Sonos One Media Renderer</friendlyName>"
            f"<UDN>{self.udn}_MR</UDN><serviceList>{services(['AVTransport', 'RenderingControl', 'GroupRenderingControl'])}</serviceList>"
            "</device></deviceList></device></root>"
        )

    def scpd(self) -> str:
        names = ("SetNextAVTransportURI", "Seek", "GetVolume", "SetVolume")  # one list for all its services
        return f"<scpd><actionList>{''.join(f'<action><name>{n}</name></action>' for n in names)}</actionList></scpd>"

    def answer(self, service: str, action: str, args: dict) -> dict:
        self.calls.append(action)
        leads = self.leader == self.uid
        if service == "ZoneGroupTopology":
            if self.topology_fault:
                raise Fault("501")
            return {"ZoneGroupState": self.home.topology()}
        if service == "GroupRenderingControl":
            if not leads:
                raise Fault("701")  # not the coordinator
            return self._group_volume(action, args)
        if action == "GetVolume":
            return {"CurrentVolume": self.volume}
        if action == "SetVolume":
            self.volume = int(args["DesiredVolume"])
        elif action == "GetTransportInfo":
            return {"CurrentTransportState": self.transport if leads else "PLAYING"}
        elif action == "GetPositionInfo":
            return {"TrackURI": self.uri, "RelTime": f"0:00:{self.rel:02d}", "TrackDuration": "0:03:20"}
        elif action == "GetMediaInfo":
            return {"NextURI": self.next_uri}
        elif not leads:
            raise Fault("800")  # not the coordinator
        elif action == "SetAVTransportURI":
            self.uri, self.next_uri, self.rel = args["CurrentURI"], "", 0
        elif action == "SetNextAVTransportURI":
            self.next_uri = args["NextURI"]
        elif action in ("Play", "Pause", "Stop"):
            self.transport = {"Play": "PLAYING", "Pause": "PAUSED_PLAYBACK", "Stop": "STOPPED"}[action]
        return {}

    def _group_volume(self, action: str, args: dict) -> dict:
        rooms = [s for s in self.home.speakers.values() if s.leader == self.uid and not s.invisible]
        if action == "SnapshotGroupVolume":
            self.home.balance = {s.uid: s.volume for s in rooms}
        elif action == "SetGroupVolume":
            average = sum(self.home.balance.values()) / len(rooms)
            for s in rooms:
                s.volume = min(100, round(self.home.balance[s.uid] * int(args["DesiredVolume"]) / average))
        elif action == "GetGroupVolume":
            return {"CurrentVolume": round(sum(s.volume for s in rooms) / len(rooms))}
        return {}


class Home:
    """One Sonos system."""

    def __init__(self, old: bool = False):
        self.speakers: dict[str, Speaker] = {}
        self.old = old  # before version 10.1: no ZoneGroups element
        self.balance: dict[str, int] = {}

    def add(self, uid: str, room: str, invisible: bool = False, satellite_of: str = "") -> Speaker:
        s = self.speakers[uid] = Speaker(self, uid, room, invisible or bool(satellite_of), satellite_of)
        return s

    def join(self, *uids: str) -> None:
        """These play together, the first leads."""
        for uid in uids:
            self.speakers[uid].leader = uids[0]

    def hand_over(self, old: str, new: str) -> None:
        """The leader leaves its group: the music goes on with another."""
        a, b = self.speakers[old], self.speakers[new]
        b.uri, b.next_uri, b.transport, b.rel = a.uri, a.next_uri, a.transport, a.rel
        for s in self.speakers.values():
            if s.leader == old and s is not a:
                s.leader = new
        a.transport, a.uri, a.next_uri = "STOPPED", "", ""

    def topology(self) -> str:
        groups = ""
        for lead in (s for s in self.speakers.values() if s.leader == s.uid):
            members = ""
            for s in (s for s in self.speakers.values() if s.leader == lead.uid and not s.satellite_of):
                satellites = "".join(
                    f'<Satellite UUID="{x.uid}" Location="{x.location}" ZoneName="{escape(x.room)}" Invisible="1"/>'
                    for x in self.speakers.values()
                    if x.satellite_of == s.uid
                )
                invisible = ' Invisible="1"' if s.invisible else ""
                members += f'<ZoneGroupMember UUID="{s.uid}" Location="{s.location}" ZoneName="{escape(s.room)}"{invisible}>{satellites}</ZoneGroupMember>'
            groups += f'<ZoneGroup Coordinator="{lead.uid}" ID="{lead.uid}:46">{members}</ZoneGroup>'
        return f"<ZoneGroupState>{groups if self.old else f'<ZoneGroups>{groups}</ZoneGroups><VanishedDevices/>'}</ZoneGroupState>"

    def close(self) -> None:
        for s in self.speakers.values():
            s.server.shutdown()
            s.server.server_close()
