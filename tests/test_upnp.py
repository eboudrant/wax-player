"""UPnP helpers: time formats, DIDL-Lite escaping, XML safety, SOAP faults, SSDP headers, renderer filter."""

import http.client
import io
import time
import unittest
import urllib.error
import xml.etree.ElementTree as ET  # nosec B405 - parsing our own test output
from unittest import mock

from server import config, renderers, streammagic
from server.upnp import device, didl, ssdp
from server.upnp.device import AVT, Device, Service, UpnpError


class UpnpTest(unittest.TestCase):
    def test_an_empty_header_has_no_value(self):
        text = "NOTIFY * HTTP/1.1\r\nLOCATION:\r\nNT: upnp:rootdevice  \r\nnts:ssdp:alive\r\n\r\n"
        self.assertEqual([ssdp._header(text, n) for n in ("location", "nt", "NTS", "usn")], ["", "upnp:rootdevice", "ssdp:alive", ""])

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

    def test_a_bad_answer_is_said_as_one(self):
        """Not OSErrors nor ValueErrors: one such device ended the search for all the others."""
        with self.assertRaises(UpnpError):
            device.parse_xml(b"<html><br></html")
        with mock.patch.object(device.urllib.request, "urlopen", side_effect=http.client.BadStatusLine("?")):
            with self.assertRaises(UpnpError):
                device.http_get("http://10.0.0.9/desc.xml")
            dev = device.Device("http://10.0.0.9/desc.xml", "uuid:x", "X", "", "", "", {device.AVT: device.Service(device.AVT, "http://10.0.0.9/c", "")})
            with self.assertRaises(UpnpError):
                dev.call(device.AVT, "Stop", InstanceID=0)

    def test_one_bad_device_does_not_hide_the_others(self):
        description = (
            b'<root xmlns="urn:schemas-upnp-org:device-1-0"><device><UDN>uuid:good</UDN><friendlyName>Good</friendlyName><serviceList><service>'
            b"<serviceType>" + device.AVT.encode() + b"</serviceType><controlURL>/c</controlURL></service></serviceList></device></root>"
        )
        answers = {"http://10.0.0.8/d.xml": b"<html><br></html", "http://10.0.0.9/d.xml": description}
        with (
            mock.patch.object(device, "http_get", lambda url, **_: answers[url]),
            mock.patch.object(renderers.ssdp, "msearch", lambda *a, **k: set(answers)),
            mock.patch.object(renderers, "load_settings", dict),
            mock.patch.dict(renderers._devices, {}, clear=True),
            mock.patch.dict(renderers._rejected, {}, clear=True),
        ):
            renderers.search(sweep=False)
            self.assertIn("uuid:good", renderers._devices)

    def test_a_streamer_that_was_starting_is_asked_again(self):
        """An Evo that did not answer in time was taken for another brand until the next restart."""
        dev = device.Device("http://10.0.0.9:8050/desc.xml", "uuid:waking", "Evo", "", "", "", {})
        now = time.time()
        with (
            mock.patch.dict(streammagic._known, {}, clear=True),
            mock.patch.dict(streammagic._ask_again, {}, clear=True),
            mock.patch.object(streammagic.time, "time", lambda: now),
        ):
            with mock.patch.object(streammagic, "http_get", side_effect=TimeoutError("timed out")) as get:
                self.assertFalse(streammagic.supported(dev))
                self.assertFalse(streammagic.supported(dev))
                self.assertEqual(get.call_count, 1, "not at every poll")
            now += streammagic.ASK_AGAIN + 1
            with mock.patch.object(streammagic, "http_get", return_value=b'{"data": {"udn": "x"}}'):
                self.assertTrue(streammagic.supported(dev))

    def test_another_brand_is_asked_once(self):
        dev = device.Device("http://10.0.0.9:8050/desc.xml", "uuid:other", "Other", "", "", "", {})
        refused = urllib.error.URLError(ConnectionRefusedError())
        not_there = urllib.error.HTTPError("http://10.0.0.9", 404, "", None, None)
        for answer in ({"side_effect": refused}, {"side_effect": not_there}, {"return_value": b"<html>"}, {"return_value": b"[]"}):
            with (
                self.subTest(answer=answer),
                mock.patch.dict(streammagic._known, {}, clear=True),
                mock.patch.object(streammagic, "http_get", **answer),
            ):
                self.assertFalse(streammagic.supported(dev))
                self.assertEqual(streammagic._known, {"uuid:other": False})

    def test_soap_fault(self):
        fault = (b'<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><detail>'
                 b'<UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>701</errorCode>'
                 b"<errorDescription>Transition not available</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>")  # fmt: skip
        e = device._soap_fault("Seek", fault)
        self.assertEqual((str(e), e.code), ("Seek failed: Transition not available 701", "701"))
        self.assertEqual(str(device._soap_fault("Play", b"<html>not xml")), "Play failed: UPnP error")

    def test_a_refusal_that_breaks_off_is_still_a_refusal(self):
        """Whoever calls a device catches UpnpError, and nothing else."""

        class Body(io.BytesIO):
            def read(self, *args):
                raise error

        dev = Device("http://127.0.0.1/", "uuid:1", "Amp", "", "", "", {AVT: Service(AVT, "http://127.0.0.1/c", "")})
        for error in (ConnectionResetError("reset"), TimeoutError("timed out"), http.client.IncompleteRead(b"<s:Env")):
            refused = urllib.error.HTTPError("http://127.0.0.1/c", 500, "Error", {}, Body())
            with self.subTest(type(error).__name__), mock.patch.object(device.urllib.request, "urlopen", side_effect=refused):
                with self.assertRaisesRegex(UpnpError, "Play failed") as e:
                    dev.call(AVT, "Play", InstanceID=0)
                self.assertEqual(e.exception.status, 500)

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
