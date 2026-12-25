"""The description of a track sent to a renderer: always valid XML, whatever its tags hold."""

import unittest
import xml.etree.ElementTree as ET

from server.upnp.didl import didl


class TestDidl(unittest.TestCase):
    def test_tags_with_characters_xml_cannot_write(self):
        bad = "".join(chr(n) for n in range(32)) + "\ufffe\uffff\ud800"
        root = ET.fromstring(didl("http://x/media/1.flac?e=1&b=2", "audio/flac", f"A{bad}B", "R & <B>", "Été \U0001f3b5", "http://x/a.jpg", 12))
        title = root.find(".//{http://purl.org/dc/elements/1.1/}title").text
        self.assertEqual(title.split(), ["A", "B"], "a tab and a new line are allowed, the others are gone")
        self.assertEqual(root.find(".//{http://purl.org/dc/elements/1.1/}creator").text, "R & <B>")
        self.assertEqual(root.find(".//{urn:schemas-upnp-org:metadata-1-0/upnp/}album").text, "Été \U0001f3b5")


if __name__ == "__main__":
    unittest.main()
