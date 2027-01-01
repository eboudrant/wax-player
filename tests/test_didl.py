"""The description of a track sent to a renderer: always valid XML, whatever its tags hold."""

import unittest
import xml.etree.ElementTree as ET
from unittest import mock

from server import config
from server.upnp.didl import didl


class TestDidl(unittest.TestCase):
    def test_tags_with_characters_xml_cannot_write(self):
        bad = "".join(chr(n) for n in range(32)) + "\ufffe\uffff\ud800"
        root = ET.fromstring(didl("http://x/media/1.flac?e=1&b=2", "audio/flac", f"A{bad}B", "R & <B>", "Été \U0001f3b5", "http://x/a.jpg", 12))
        title = root.find(".//{http://purl.org/dc/elements/1.1/}title").text
        self.assertEqual(title.split(), ["A", "B"], "a tab and a new line are allowed, the others are gone")
        self.assertEqual(root.find(".//{http://purl.org/dc/elements/1.1/}creator").text, "R & <B>")
        self.assertEqual(root.find(".//{urn:schemas-upnp-org:metadata-1-0/upnp/}album").text, "Été \U0001f3b5")

    def test_what_is_not_known_is_left_out(self):
        root = ET.fromstring(didl("http://x/1.flac", "audio/flac", "T", "A", "B"))
        self.assertIsNone(root.find(".//{urn:schemas-upnp-org:metadata-1-0/upnp/}albumArtURI"))
        self.assertNotIn("duration", root.find(".//{urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/}res").attrib)

    def test_seek_by_time_is_said_only_when_it_works(self):
        for asked, setting, op in ((True, True, "11"), (False, True, "01"), (True, False, "01")):
            with self.subTest(asked=asked, setting=setting), mock.patch.object(config, "DLNA_TIME_SEEK", setting):
                root = ET.fromstring(didl("http://x/1.flac", "audio/flac", "T", "A", "B", by_time=asked))
                info = root.find(".//{urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/}res").get("protocolInfo")
                self.assertTrue(info.startswith(f"http-get:*:audio/flac:DLNA.ORG_OP={op};"), info)


if __name__ == "__main__":
    unittest.main()
