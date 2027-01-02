/** The description of a track sent to a renderer: always valid XML, whatever its tags hold. */
package test_didl

import base.*
import base.xml.etree.ElementTree as ET
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.didl.didl
import testing.*

class TestDidl : TestCase() {
    @Test fun test_tags_with_characters_xml_cannot_write() {
        val bad = (0 until 32).map { n -> n.toChar().toString() }.joinToString("") + "￾￿\ud800"
        val root = ET.fromstring(didl("http://x/media/1.flac?e=1&b=2", "audio/flac", "A${bad}B", "R & <B>", "Été 🎵", "http://x/a.jpg", 12.0))
        val title = root.find(".//{http://purl.org/dc/elements/1.1/}title")!!.text!!
        assertEqual(title.split(), listOf("A", "B"), "a tab and a new line are allowed, the others are gone")
        assertEqual(root.find(".//{http://purl.org/dc/elements/1.1/}creator")!!.text, "R & <B>")
        assertEqual(root.find(".//{urn:schemas-upnp-org:metadata-1-0/upnp/}album")!!.text, "Été 🎵")
    }

    @Test fun test_what_is_not_known_is_left_out() {
        val root = ET.fromstring(didl("http://x/1.flac", "audio/flac", "T", "A", "B"))
        assertIsNone(root.find(".//{urn:schemas-upnp-org:metadata-1-0/upnp/}albumArtURI"))
        assertNotIn("duration", root.find(".//{urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/}res")!!.attrib)
    }

    @Test fun test_seek_by_time_is_said_only_when_it_works() {
        for ((asked, setting, op) in listOf<Triple<Boolean, Boolean, String>>(Triple(true, true, "11"), Triple(false, true, "01"), Triple(true, false, "01"))) {
            subTest("asked" to asked, "setting" to setting) { patch(config, "DLNA_TIME_SEEK", setting) {
                val root = ET.fromstring(didl("http://x/1.flac", "audio/flac", "T", "A", "B", byTime = asked))
                val info = root.find(".//{urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/}res")!!.get("protocolInfo")!!
                assertTrue(info.startsWith("http-get:*:audio/flac:DLNA.ORG_OP=$op;"), info)
            } }
        }
    }
}
