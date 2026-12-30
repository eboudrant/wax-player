"""DIDL-Lite metadata sent with SetAVTransportURI / SetNextAVTransportURI (title, artist, album, art, duration)."""

from __future__ import annotations

import re
from xml.sax.saxutils import escape as _escape

from server.upnp.device import hms

NOT_XML = re.compile("[^\t\n\r\x20-\ud7ff\ue000-\ufffd\U00010000-\U0010ffff]")  # XML 1.0 has no way to write these, not even escaped


def escape(text: str) -> str:
    return _escape(NOT_XML.sub("", text))


def dlna_features(by_time: bool = True) -> str:
    """Streaming transfer; seek by time and by bytes (OP=11), or by bytes only (OP=01, what the Phase 0 spike used)."""
    from server import config

    op = "11" if by_time and config.DLNA_TIME_SEEK else "01"
    return f"DLNA.ORG_OP={op};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"


def didl(url: str, mime: str, title: str, artist: str, album: str, art_url: str = "", duration: float = 0, item_id: str = "1", by_time: bool = True) -> str:
    art = f"<upnp:albumArtURI>{escape(art_url)}</upnp:albumArtURI>" if art_url else ""
    dur = f' duration="{hms(duration)}.000"' if duration else ""
    return (
        '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" '
        'xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" '
        'xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/">'
        f'<item id="{escape(item_id)}" parentID="0" restricted="1">'
        f"<dc:title>{escape(title)}</dc:title>"
        f"<upnp:artist>{escape(artist)}</upnp:artist>"
        f"<dc:creator>{escape(artist)}</dc:creator>"
        f"<upnp:album>{escape(album)}</upnp:album>"
        f"{art}"
        "<upnp:class>object.item.audioItem.musicTrack</upnp:class>"
        f'<res protocolInfo="http-get:*:{mime}:{dlna_features(by_time)}"{dur}>{escape(url)}</res>'
        "</item></DIDL-Lite>"
    )
