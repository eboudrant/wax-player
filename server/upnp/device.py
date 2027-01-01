"""
UPnP devices: description parsing and SOAP actions (urllib + ElementTree).
Responses come from devices on the LAN; documents declaring a DTD or entities are refused before parsing.
"""

from __future__ import annotations

import http.client
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET  # nosec B405 - DTD/entity documents are refused in parse_xml()
from dataclasses import dataclass, field
from xml.sax.saxutils import escape

AVT = "urn:schemas-upnp-org:service:AVTransport:1"
RC = "urn:schemas-upnp-org:service:RenderingControl:1"
CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
TIMEOUT = 5
MOST = 1_000_000  # bytes of an answer: a description or a state is some thousand


class UpnpError(Exception):
    def __init__(self, message: str, code: str = ""):
        super().__init__(message)
        self.code = code
        self.status = 0  # the HTTP status of its answer, when that was an error: 0 when it did not answer


class Elsewhere(UpnpError):
    """Its description sends the commands for it to another address."""


class _Stays(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None  # a device answers for itself


_opener = urllib.request.build_opener(
    urllib.request.ProxyHandler({}), _Stays()
)  # one for all: making it costs some milliseconds, and a player is asked each second


def _open(req, timeout: float):
    return _opener.open(req, timeout=timeout)


def _read(answer) -> bytes:
    data = answer.read(MOST + 1)
    if len(data) > MOST:
        raise UpnpError("its answer has no end")
    return data


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def parse_xml(data: bytes) -> ET.Element:
    head = data[:2048].lower()
    if b"<!doctype" in head or b"<!entity" in head:
        raise UpnpError("refusing XML with a DTD")
    try:
        return ET.fromstring(data)  # nosec B314 - no DTD or entities (checked above)
    except ET.ParseError as e:  # not a ValueError: one device's bad answer must not end a search of all of them
        raise UpnpError(f"not an XML document: {e}") from None


def http_get(url: str, timeout: float = TIMEOUT) -> bytes:
    if urllib.parse.urlparse(url).scheme not in ("http", "https"):
        raise UpnpError(f"unsupported URL: {url}")
    try:
        with _open(url, timeout) as r:
            return _read(r)
    except http.client.HTTPException as e:  # not an OSError: something that is not HTTP answered, or stopped half way
        raise UpnpError(f"no proper answer from {url}: {type(e).__name__}") from None


def picture(url: str, most: int) -> tuple[str, bytes]:
    """A cover that lies on a device at home: (what it says that it is, its bytes, at most one more than `most`)."""
    with _open(urllib.request.Request(url, headers={"User-Agent": "wax-player"}), TIMEOUT) as r:
        return r.headers.get("Content-Type", ""), r.read(most + 1)


@dataclass
class Service:
    service_type: str
    control_url: str
    event_url: str
    scpd_url: str = ""


@dataclass
class Device:
    location: str
    udn: str
    name: str
    manufacturer: str
    model: str
    device_type: str
    services: dict[str, Service] = field(default_factory=dict)
    room: str = ""  # the room, for a device that says it apart from its name (Sonos)
    model_number: str = ""

    @property
    def host(self) -> str:
        return urllib.parse.urlparse(self.location).hostname or ""

    def has(self, service_type: str) -> bool:
        return service_type in self.services

    def to_json(self) -> dict:
        return {"udn": self.udn, "name": self.name, "manufacturer": self.manufacturer, "model": self.model, "host": self.host}

    # ── SOAP ──────────────────────────────────────────────

    def call(self, service_type: str, action: str, **args) -> dict[str, str]:
        svc = self.services.get(service_type)
        if not svc:
            raise UpnpError(f"{self.name} has no {service_type.split(':')[-2]} service")
        body = (
            '<?xml version="1.0" encoding="utf-8"?>'
            '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
            f'<s:Body><u:{action} xmlns:u="{service_type}">'
            + "".join(f"<{k}>{escape(str(v))}</{k}>" for k, v in args.items())
            + f"</u:{action}></s:Body></s:Envelope>"
        ).encode()
        if urllib.parse.urlparse(svc.control_url).scheme != "http":
            raise UpnpError(f"unsupported control URL: {svc.control_url}")
        req = urllib.request.Request(
            svc.control_url,
            data=body,
            method="POST",
            headers={"Content-Type": 'text/xml; charset="utf-8"', "SOAPACTION": f'"{service_type}#{action}"'},
        )
        try:
            with _open(req, TIMEOUT) as r:
                data = _read(r)
        except urllib.error.HTTPError as e:
            try:
                with e:
                    why = e.read(MOST)
            except (OSError, http.client.HTTPException):  # it broke off: refused all the same
                why = b""
            fault = _soap_fault(action, why)
            fault.status = e.code
            raise fault from None
        except (OSError, http.client.HTTPException) as e:
            raise UpnpError(f"{self.name} unreachable: {e}") from None
        out: dict[str, str] = {}
        for el in parse_xml(data).iter():
            if _local(el.tag) == f"{action}Response":
                for child in el:
                    out[_local(child.tag)] = child.text or ""
        return out


def _soap_fault(action: str, data: bytes) -> UpnpError:
    code = desc = ""
    try:
        for el in parse_xml(data).iter():
            if _local(el.tag) == "errorCode":
                code = el.text or ""
            elif _local(el.tag) == "errorDescription":
                desc = el.text or ""
    except UpnpError:
        pass
    return UpnpError(f"{action} failed: {desc or 'UPnP error'} {code}".strip(), code)


def _host(url: str) -> str:
    try:
        return urllib.parse.urlsplit(url).hostname or ""
    except ValueError:
        raise UpnpError("no address") from None


def load(location: str) -> Device:
    """Fetch and parse a device description. Raises UpnpError or OSError. What it names for its commands has to be at its own address: else whoever
    announces a player could send ours anywhere."""
    root = parse_xml(http_get(location))
    base = location
    for el in root:
        if _local(el.tag) == "URLBase" and el.text:
            base = el.text.strip()
    dev_el = next((el for el in root.iter() if _local(el.tag) == "device"), None)
    if dev_el is None:
        raise UpnpError("no device in description")

    def text(el, name):
        child = next((c for c in el if _local(c.tag) == name), None)
        return (child.text or "").strip() if child is not None else ""

    services: dict[str, Service] = {}
    for svc in root.iter():
        if _local(svc.tag) != "service":
            continue
        st = text(svc, "serviceType")
        try:
            found = Service(st, *(urllib.parse.urljoin(base, text(svc, where)) for where in ("controlURL", "eventSubURL", "SCPDURL")))
        except ValueError:
            raise UpnpError("its description names no address") from None
        if any(_host(url) != _host(location) for url in (found.control_url, found.event_url, found.scpd_url)):
            if st in (AVT, RC, CM):
                raise Elsewhere("its description names another address for its commands")
            continue  # not one we need
        services.setdefault(st, found)
    return Device(
        location=location,
        udn=text(dev_el, "UDN"),
        name=text(dev_el, "friendlyName"),
        manufacturer=text(dev_el, "manufacturer"),
        model=text(dev_el, "modelName"),
        device_type=text(dev_el, "deviceType"),
        services=services,
        room=text(dev_el, "roomName"),
        model_number=text(dev_el, "modelNumber"),
    )


def action_names(dev: Device, service_type: str) -> set[str]:
    """Action names from a service description (SCPD); empty if it cannot be read."""
    svc = dev.services.get(service_type)
    if not svc or not svc.scpd_url:
        return set()
    try:
        root = parse_xml(http_get(svc.scpd_url))
    except (UpnpError, OSError):
        return set()
    return {(el.text or "").strip() for el in root.iter() if _local(el.tag) == "name" and el.text}


def hms(seconds: float) -> str:
    seconds = max(0, int(seconds))
    return f"{seconds // 3600}:{seconds % 3600 // 60:02d}:{seconds % 60:02d}"


def seconds(value: str) -> float:
    """'0:04:24' or '0:04:24.500' -> seconds; anything else -> 0."""
    try:
        parts = [float(p) for p in (value or "").split(":")]
    except ValueError:
        return 0.0
    total = 0.0
    for p in parts:
        total = total * 60 + p
    return total
