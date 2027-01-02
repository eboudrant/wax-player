package server.upnp

import base.*
import base.xml.sax.saxutils.escape as _escape
import server.*
import server.upnp.device.hms

/** DIDL-Lite metadata sent with SetAVTransportURI / SetNextAVTransportURI (title, artist, album, art, duration). */
object didl {
    val NOT_XML = re.compile("[^\t\n\r -퟿-�𐀀-􏿿]")  // XML 1.0 has no way to write these, not even escaped
    // as the Python writes it: [^\t\n\r\x20-\ud7ff\ue000-\ufffd\U00010000-\U0010ffff]

    fun escape(text: String): String {
        return _escape(NOT_XML.sub("", text))
    }

    /** Streaming transfer; seek by time and by bytes (OP=11), or by bytes only (OP=01, what the Phase 0 spike used). */
    fun dlnaFeatures(byTime: Boolean = true): String {
        val op = if (byTime && config.DLNA_TIME_SEEK) "11" else "01"
        return "DLNA.ORG_OP=$op;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
    }

    fun didl(url: String, mime: String, title: String, artist: String, album: String, artUrl: String = "", duration: Double = 0.0, itemId: String = "1", byTime: Boolean = true): String {
        val art = if (artUrl.isNotEmpty()) "<upnp:albumArtURI>${escape(artUrl)}</upnp:albumArtURI>" else ""
        val dur = if (duration != 0.0) " duration=\"${s(hms(duration))}.000\"" else ""
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\">" +
            "<item id=\"${escape(itemId)}\" parentID=\"0\" restricted=\"1\">" +
            "<dc:title>${escape(title)}</dc:title>" +
            "<upnp:artist>${escape(artist)}</upnp:artist>" +
            "<dc:creator>${escape(artist)}</dc:creator>" +
            "<upnp:album>${escape(album)}</upnp:album>" +
            "$art" +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:${dlnaFeatures(byTime)}\"$dur>${escape(url)}</res>" +
            "</item></DIDL-Lite>"
    }
}
