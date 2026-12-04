"""UPnP helpers: time formats, DIDL-Lite escaping, XML safety, SOAP faults, SSDP headers, renderer filter."""

import unittest
import xml.etree.ElementTree as ET  # nosec B405 - parsing our own test output

from server import config, renderers
from server.upnp import device, didl, ssdp
from server.upnp.device import AVT, Device, Service, UpnpError


class UpnpTest(unittest.TestCase):
    def test_times(self):
        self.assertEqual(device.hms(0), "0:00:00")
        self.assertEqual(device.hms(3725.9), "1:02:05")
        self.assertEqual(device.hms(-5), "0:00:00")
        self.assertEqual(device.seconds("0:04:24"), 264)
        self.assertEqual(device.seconds("0:04:24.500"), 264.5)
        for junk in ("", "NOT_IMPLEMENTED", None):
            self.assertEqual(device.seconds(junk), 0)

    def test_didl_escapes_and_parses(self):
        meta = didl.didl("http://h/media/1.flac?e=2&x=<", "audio/flac", 'Rock & "Roll" <Live>', "A&B", "Album", "http://h/art/a-800.jpg", 61)
        root = ET.fromstring(meta)  # nosec B314 - our own output
        ns = {"dc": "http://purl.org/dc/elements/1.1/", "d": "urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"}
        self.assertEqual(root.find(".//dc:title", ns).text, 'Rock & "Roll" <Live>')
        res = root.find(".//d:res", ns)
        self.assertEqual(res.text, "http://h/media/1.flac?e=2&x=<")
        self.assertEqual(res.get("duration"), "0:01:01.000")

    def test_xml_with_a_dtd_is_refused(self):
        with self.assertRaises(UpnpError):
            device.parse_xml(b'<?xml version="1.0"?><!DOCTYPE x [<!ENTITY a "aaaa">]><x>&a;</x>')
        self.assertEqual(device.parse_xml(b"<x><y>1</y></x>").find("y").text, "1")

    def test_soap_fault(self):
        fault = (b'<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><detail>'
                 b'<UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>701</errorCode>'
                 b"<errorDescription>Transition not available</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>")  # fmt: skip
        e = device._soap_fault("Seek", fault)
        self.assertEqual((str(e), e.code), ("Seek failed: Transition not available 701", "701"))
        self.assertEqual(str(device._soap_fault("Play", b"<html>not xml")), "Play failed: UPnP error")

    def test_ssdp_header(self):
        msg = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation:  http://10.0.0.2:8050/d.xml \r\nST: x\r\n\r\n"
        self.assertEqual(ssdp._header(msg, "location"), "http://10.0.0.2:8050/d.xml")
        self.assertEqual(ssdp._header(msg, "usn"), "")

    def test_renderer_filter(self):
        def dev(manufacturer, services=(AVT,)):
            return Device("http://h/d.xml", "uuid:1", "Living Room", manufacturer, "Evo 150", "", {s: Service(s, "", "") for s in services})

        saved = config.RENDERER_FILTER
        try:
            config.RENDERER_FILTER = "cambridge"
            self.assertTrue(renderers.matches(dev("Cambridge Audio")))
            self.assertFalse(renderers.matches(dev("Other Brand")))
            self.assertFalse(renderers.matches(dev("Cambridge Audio", services=())))  # not a renderer
            config.RENDERER_FILTER = ""
            self.assertTrue(renderers.matches(dev("Other Brand")))
        finally:
            config.RENDERER_FILTER = saved


if __name__ == "__main__":
    unittest.main()
