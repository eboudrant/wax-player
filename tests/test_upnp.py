"""UPnP helpers: time formats, DIDL-Lite escaping, XML safety, SOAP faults, SSDP headers, renderer filter."""

import http.client
import http.server
import io
import threading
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
        with self.assertRaisesRegex(UpnpError, "DTD"):
            device.parse_xml(b'<?xml version="1.0"?><!ENTITY a "aaaa"><x>&a;</x>')
        self.assertEqual(device.parse_xml(b"<x><y>1</y></x>").find("y").text, "1")

    def test_a_bad_answer_is_said_as_one(self):
        """Not OSErrors nor ValueErrors: one such device ended the search for all the others."""
        with self.assertRaises(UpnpError):
            device.parse_xml(b"<html><br></html")
        with mock.patch.object(device, "_open", side_effect=http.client.BadStatusLine("?")):
            with self.assertRaises(UpnpError):
                device.http_get("http://10.0.0.9/desc.xml")
            dev = device.Device("http://10.0.0.9/desc.xml", "uuid:x", "X", "", "", "", {device.AVT: device.Service(device.AVT, "http://10.0.0.9/c", "")})
            with self.assertRaises(UpnpError):
                dev.call(device.AVT, "Stop", InstanceID=0)

    def described(self, control, event="/e", base="", service=device.AVT):
        text = (
            f'<root xmlns="urn:schemas-upnp-org:device-1-0">{base and f"<URLBase>{base}</URLBase>"}<device><UDN>uuid:x</UDN><serviceList><service>'
            f"<serviceType>{service}</serviceType><controlURL>{control}</controlURL><eventSubURL>{event}</eventSubURL></service></serviceList></device></root>"
        )
        with mock.patch.object(device, "http_get", return_value=text.encode()):
            return device.load("http://10.0.0.9:80/d.xml").services

    def test_its_commands_stay_at_its_own_address(self):
        for control, base in (("/c", ""), ("http://10.0.0.9:8050/c", ""), ("c", "http://10.0.0.9:1400/x/")):
            self.assertTrue(self.described(control, base=base)[device.AVT].control_url.startswith("http://10.0.0.9"))
        for how in (
            {"control": "http://10.0.0.1/c"},
            {"control": "//127.0.0.1/c"},
            {"control": "/c", "base": "http://10.0.0.1/"},
            {"control": "/c", "event": "http://10.0.0.1/e"},
        ):
            with self.subTest(how=how), self.assertRaises(device.Elsewhere):
                self.described(**how)
        with self.assertRaises(UpnpError):
            self.described("http://[bad/c")
        self.assertEqual(self.described("http://10.0.0.1/c", service="urn:x:service:Shop:1"), {}, "one we do not need is left out")

    def test_an_answer_has_an_end_and_leads_nowhere(self):
        says = {}

        class Player(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                asked.append(self.path)
                self.rfile.read(int(self.headers.get("Content-Length") or 0))  # closed with something unread, the answer may be lost on its way
                self.wfile.write(says[self.path])

            do_POST = do_GET

        asked = []
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Player)
        threading.Thread(target=server.serve_forever, args=(0.02,), daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        at = f"http://127.0.0.1:{server.server_port}"
        says |= {
            "/long": b"HTTP/1.0 200 OK\r\n\r\n" + b"x" * (device.MOST + 1),
            "/on": f"HTTP/1.0 302 Found\r\nLocation: {at}/there\r\n\r\n".encode(),
            "/there": b"",
        }
        dev = device.Device(f"{at}/d.xml", "uuid:x", "X", "", "", "", {device.AVT: device.Service(device.AVT, f"{at}/long", "")})
        with self.assertRaisesRegex(UpnpError, "no end"):
            device.http_get(f"{at}/long")
        with self.assertRaisesRegex(UpnpError, "no end"):
            dev.call(device.AVT, "Stop")
        with self.assertRaises(urllib.error.HTTPError):
            device.http_get(f"{at}/on")
        dev.services[device.AVT].control_url = f"{at}/on"
        with self.assertRaises(UpnpError):
            dev.call(device.AVT, "Stop")
        self.assertNotIn("/there", asked)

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
            with self.subTest(type(error).__name__), mock.patch.object(device, "_open", side_effect=refused):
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


class Answers(io.BytesIO):
    def __enter__(self):
        return self

    def __exit__(self, *_):
        pass


def device_with(control="http://10.0.0.9/c", scpd=""):
    return Device("http://10.0.0.9/desc.xml", "uuid:x", "Amp", "Maker", "One", "", {AVT: Service(AVT, control, "", scpd)})


class DescriptionTest(unittest.TestCase):
    DESCRIPTION = (
        '<root xmlns="urn:schemas-upnp-org:device-1-0">{base}<device><deviceType>urn:t</deviceType><UDN> uuid:9 </UDN>'
        "<friendlyName>Amp</friendlyName><manufacturer>Maker</manufacturer><modelName>One</modelName><modelNumber>S1</modelNumber>"
        "<roomName>Kitchen</roomName><serviceList><service><serviceType>" + AVT + "</serviceType><controlURL>ctl</controlURL>"
        "<eventSubURL>ev</eventSubURL><SCPDURL>scpd.xml</SCPDURL></service><service><serviceType>" + AVT + "</serviceType>"
        "<controlURL>second</controlURL></service></serviceList></device></root>"
    )

    def load(self, base=""):
        answer = self.DESCRIPTION.format(base=base).encode()
        with mock.patch.object(device, "http_get", lambda *a, **k: answer):
            return device.load("http://10.0.0.9:80/up/desc.xml")

    def test_what_a_description_says(self):
        dev = self.load()
        self.assertEqual((dev.udn, dev.name, dev.manufacturer, dev.model, dev.model_number), ("uuid:9", "Amp", "Maker", "One", "S1"))
        self.assertEqual((dev.room, dev.device_type, dev.host), ("Kitchen", "urn:t", "10.0.0.9"))
        svc = dev.services[AVT]
        self.assertEqual((svc.control_url, svc.event_url), ("http://10.0.0.9:80/up/ctl", "http://10.0.0.9:80/up/ev"), "the first one counts")
        self.assertEqual(svc.scpd_url, "http://10.0.0.9:80/up/scpd.xml")
        self.assertEqual(dev.to_json(), {"udn": "uuid:9", "name": "Amp", "manufacturer": "Maker", "model": "One", "host": "10.0.0.9"})

    def test_a_base_of_its_own(self):
        self.assertEqual(self.load("<URLBase> http://10.0.0.9:81/b/ </URLBase>").services[AVT].control_url, "http://10.0.0.9:81/b/ctl")
        self.assertEqual(self.load("<URLBase/>").services[AVT].control_url, "http://10.0.0.9:80/up/ctl")

    def test_a_description_without_a_device(self):
        with mock.patch.object(device, "http_get", lambda *a, **k: b"<root/>"):
            with self.assertRaisesRegex(UpnpError, "no device"):
                device.load("http://10.0.0.9/desc.xml")

    def test_only_http_is_fetched(self):
        with mock.patch.object(device, "_open") as fetch:
            with self.assertRaisesRegex(UpnpError, "unsupported URL"):
                device.http_get("file:///etc/hosts")
            with self.assertRaisesRegex(UpnpError, "unsupported control URL"):
                device_with("file:///etc/hosts").call(AVT, "Stop")
            with self.assertRaisesRegex(UpnpError, "Amp has no RenderingControl service"):
                device_with().call(device.RC, "GetVolume")
        fetch.assert_not_called()

    def test_a_call_and_its_answer(self):
        answer = b'<s><b><u:GetXResponse xmlns:u="urn:x"><A>1</A><B/></u:GetXResponse><Other><C>3</C></Other></b></s>'
        with mock.patch.object(device, "_open", return_value=Answers(answer)) as fetch:
            self.assertEqual(device_with().call(AVT, "GetX", Name="a<&", InstanceID=0), {"A": "1", "B": ""})
        sent, wait = fetch.call_args.args
        self.assertEqual((sent.full_url, sent.get_method(), wait), ("http://10.0.0.9/c", "POST", device.TIMEOUT))
        self.assertIn(b"<Name>a&lt;&amp;</Name><InstanceID>0</InstanceID>", sent.data)
        self.assertEqual(sent.get_header("Soapaction"), f'"{AVT}#GetX"')

    def test_the_actions_a_service_names(self):
        scpd = b"<scpd><actionList><action><name> Play </name></action><action><name/></action></actionList></scpd>"
        dev = device_with(scpd="http://10.0.0.9/s.xml")
        with mock.patch.object(device, "http_get", lambda *a, **k: scpd):
            self.assertEqual(device.action_names(dev, AVT), {"Play"})
            self.assertEqual(device.action_names(dev, device.RC), set(), "no such service")
            self.assertEqual(device.action_names(device_with(), AVT), set(), "no description")
        for error in (UpnpError("no"), TimeoutError()):
            with self.subTest(type(error).__name__), mock.patch.object(device, "http_get", side_effect=error):
                self.assertEqual(device.action_names(dev, AVT), set())


if __name__ == "__main__":
    unittest.main()
