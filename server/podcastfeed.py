"""Reads what a podcast's publisher sends: the page that names a feed, and the feed (RSS 2.0). Nothing is fetched here (server/outward.py does),
and nothing of it is trusted: every text comes out as plain words, short enough to keep, every address only if it may be tried.

A feed that brings a DTD of its own is refused by the parser itself, wherever in the file it stands and in whatever letters."""

from __future__ import annotations

import dataclasses
import email.utils
import hashlib
import html
import html.parser
import re
import urllib.parse
import xml.parsers.expat

MOST = 1000  # episodes kept, the newest
TITLE, NOTES, LINKS = 300, 20_000, 50  # characters, characters, links in one episode's notes
DEEP = 20  # elements inside each other
TEXT = 200_000  # characters of one element that are looked at
SHORT, LONG = 60, 600  # seconds: an entry under the first, among others over the second, is an advert
ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
CONTENT = "http://purl.org/rss/1.0/modules/content/"


class NoFeed(ValueError):
    """Not a feed, or none that can be read. Says nothing of what was in it."""


@dataclasses.dataclass(frozen=True)
class Episode:
    key: str  # the feed's own name for it, or the file's address, as a hash: the same one the next time
    url: str
    title: str
    notes: str = ""
    links: tuple[str, ...] = ()
    published: int = 0  # seconds since 1970; 0: not said
    duration: int = 0  # seconds; 0: not said


@dataclasses.dataclass(frozen=True)
class Feed:
    title: str
    author: str = ""
    about: str = ""
    picture: str = ""
    episodes: tuple[Episode, ...] = ()  # the newest first


# ── words ─────────────────────────────────────────────────

_BLOCKS = {"p", "br", "div", "li", "ul", "ol", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "hr"}
_UNSEEN = {"script", "style", "template", "noscript", "head", "title", "svg", "iframe", "object"}
_CONTROL = re.compile(r"[\x00-\x08\x0b-\x1f\x7f-\x9f\u200b\u200e\u200f\u202a-\u202e\u2060-\u2069\ufeff]")  # also those that turn the text round


def an_address(text: str, base: str = "") -> str:
    """An address of the web, or ''."""
    text = (text or "").strip()
    try:
        full = urllib.parse.urljoin(base, text) if base else text
        parts = urllib.parse.urlsplit(full)
        good = parts.scheme in ("https", "http") and parts.hostname and "@" not in parts.netloc
    except ValueError:
        return ""
    return full if good and len(full) <= 2000 and not re.search(r"[\x00-\x20\x7f\\<>\"]", full) else ""


class _Words(html.parser.HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.out: list[str] = []
        self.links: list[str] = []
        self._unseen = 0

    def handle_starttag(self, tag, attrs):
        if tag in _UNSEEN:
            self._unseen += 1
        elif tag in _BLOCKS:
            self.out.append("\n• " if tag == "li" else "\n\n" if tag == "p" else "\n")
        elif tag == "a" and (link := an_address(dict(attrs).get("href") or "")):
            self.links.append(link)

    def handle_startendtag(self, tag, attrs):
        if tag not in _UNSEEN:
            self.handle_starttag(tag, attrs)

    def handle_endtag(self, tag):
        if tag in _UNSEEN:
            self._unseen = max(0, self._unseen - 1)
        elif tag in _BLOCKS and tag not in ("br", "li"):  # the next one brings its own line
            self.out.append("\n")

    def handle_data(self, data):
        if not self._unseen:
            self.out.append(data if data.strip() else " ")


def line(text: str, most: int = TITLE) -> str:
    """One line of plain words."""
    text = _CONTROL.sub("", html.unescape(re.sub(r"</?[a-zA-Z][^<>]{0,500}>", "", text[: 10 * most])))
    return " ".join(text.split())[:most].rstrip()


def notes(text: str) -> tuple[str, tuple[str, ...]]:
    """(plain words with their lines, the addresses its links lead to)."""
    text = text[:TEXT]
    if not re.search(r"<[a-zA-Z/!]", text):  # plain already, with its own lines
        links = re.findall(r"https?://[^\s<>\"]{4,1900}", text)
        words = html.unescape(text)
    else:
        p = _Words()
        p.feed(re.sub(r"[\r\n]+", " ", text))
        p.close()
        words, links = "".join(p.out), p.links
    words = _CONTROL.sub("", words.replace("\r\n", "\n").replace("\r", "\n"))
    words = re.sub(r"\n{3,}", "\n\n", "\n".join(" ".join(row.split()) for row in words.split("\n"))).strip()
    seen = dict.fromkeys(a for x in links if (a := an_address(x.rstrip(".,;:!?)"))))
    return words[:NOTES].rstrip(), tuple(seen)[:LINKS]


def duration(text: str) -> int:
    """ "5025", "83:45" or "1:23:45" as seconds; 0 when it is none."""
    m = re.fullmatch(r"(?:(?:(\d{1,3}):)?(\d{1,4}):)?(\d{1,6})(?:\.\d+)?", (text or "").strip(), re.ASCII)
    total = sum(int(v or 0) * k for v, k in zip(m.groups(), (3600, 60, 1), strict=True)) if m else 0
    return total if total <= 7 * 86400 else 0


def date(text: str) -> int:
    try:
        when = int(email.utils.parsedate_to_datetime((text or "").strip()[:100]).timestamp())
    except (ValueError, TypeError, OverflowError, IndexError):
        return 0
    return when if 0 < when < 2**33 else 0


# ── a page that names a feed ──────────────────────────────


class _Enough(Exception):
    pass


class _Page(html.parser.HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.found = ""

    def handle_starttag(self, tag, attrs):
        if tag == "body":
            raise _Enough
        a = {k: v or "" for k, v in attrs}
        kind = a.get("type", "").split(";")[0].strip().lower()
        if tag == "link" and "alternate" in a.get("rel", "").lower().split() and kind in ("application/rss+xml", "application/atom+xml"):
            self.found = a.get("href", "")
            if self.found:
                raise _Enough

    handle_startendtag = handle_starttag


def named_in(page: bytes, address: str) -> str:
    """The address of the feed that a page at `address` names in its head, or ''."""
    p = _Page()
    try:
        p.feed(page.decode("utf-8", "replace"))
        p.close()
    except _Enough:
        pass
    return an_address(p.found, address) if p.found else ""


def looks_like_feed(data: bytes) -> bool:
    """Worth reading as one: else it is a page, in which a feed may be named."""
    head = data[:4096]
    if head[:2] in (b"\xff\xfe", b"\xfe\xff"):
        head = head.decode("utf-16", "ignore").encode()
    return bool(re.search(rb"<(rss|\w+:RDF|feed)[\s>]", head))


# ── the feed ──────────────────────────────────────────────

_FIELDS = {
    "title", "link", "description", "guid", "pubDate", f"{ITUNES} author", f"{ITUNES} summary", f"{ITUNES} duration", f"{CONTENT} encoded", "url", "language",
}  # fmt: skip


class _Reader:
    """Keeps only the few elements that are used, and of each entry only while it is read."""

    def __init__(self):
        self.path: list[str] = []
        self.channel: dict[str, str] = {}
        self.item: dict[str, str] | None = None
        self.episodes: dict[str, Episode] = {}
        self._text: list[str] | None = None
        self._long = 0
        p = self.parser = xml.parsers.expat.ParserCreate(namespace_separator=" ")
        p.StartDoctypeDeclHandler = self._refuse
        p.EntityDeclHandler = self._refuse
        p.ExternalEntityRefHandler = self._refuse
        p.StartElementHandler, p.EndElementHandler, p.CharacterDataHandler = self._start, self._end, self._data
        p.buffer_text = True

    @staticmethod
    def _refuse(*_):
        raise NoFeed

    def _start(self, tag, attrs):
        if len(self.path) >= DEEP or (not self.path and tag != "rss"):
            raise NoFeed
        self.path.append(tag)
        if self.path == ["rss", "channel", "item"]:
            self.item = {}
        elif tag == "enclosure" and self.item is not None and "enclosure" not in self.item:
            self.item["enclosure"], self.item["type"] = attrs.get("url", ""), attrs.get("type", "")
        elif tag == f"{ITUNES} image" and self.item is None:
            self.channel.setdefault("picture", attrs.get("href", ""))
        self._text, self._long = ([], 0) if tag in _FIELDS else (None, 0)

    def _data(self, data):
        if self._text is not None and self._long < TEXT:
            self._text.append(data)
            self._long += len(data)

    def _end(self, tag):
        inside = self.path[:-1]
        if self._text is not None:
            text = "".join(self._text)
            if inside == ["rss", "channel", "item"] and self.item is not None:
                self.item.setdefault(tag, text)
            elif inside == ["rss", "channel"]:
                self.channel.setdefault(tag, text)
            elif inside == ["rss", "channel", "image"] and tag == "url":
                self.channel.setdefault("image", text)
            self._text = None
        self.path.pop()
        if inside == ["rss", "channel"] and tag == "item" and self.item is not None:
            self._entry(self.item)
            self.item = None

    def _entry(self, d: dict[str, str]):
        url = an_address(d.get("enclosure", ""))
        kind = d.get("type", "").split("/")[0].strip().lower()
        if not url or kind in ("video", "image", "text"):
            return  # nothing to listen to
        key = hashlib.sha256((d.get("guid", "").strip() or url).encode("utf-8", "replace")).hexdigest()[:32]
        if key in self.episodes:
            return
        words, links = notes(d.get(f"{CONTENT} encoded") or d.get("description") or d.get(f"{ITUNES} summary") or "")
        self.episodes[key] = Episode(
            key, url, line(d.get("title", "")) or "Untitled", words, links, date(d.get("pubDate", "")), duration(d.get(f"{ITUNES} duration", ""))
        )
        if len(self.episodes) > 2 * MOST:
            self._newest()

    def _newest(self):
        """The feed's own order breaks a tie, and stays when it says no dates."""
        kept = sorted(self.episodes.items(), key=lambda e: -e[1].published)[:MOST]
        self.episodes = dict(kept)


def read(data: bytes) -> Feed:
    """NoFeed when it is none, or one with a DTD."""
    r = _Reader()
    try:
        r.parser.Parse(data, True)
    except (xml.parsers.expat.ExpatError, ValueError, LookupError):  # NoFeed is a ValueError
        raise NoFeed from None
    r._newest()
    c = r.channel
    title = line(c.get("title", ""))
    if not title:
        raise NoFeed
    picture = an_address(c.get("picture", "")) or an_address(c.get("image", ""))
    about = notes(c.get("description") or c.get(f"{ITUNES} summary") or "")[0]
    return Feed(title, line(c.get(f"{ITUNES} author", "")), about, picture, tuple(r.episodes.values()))


def newest(episodes) -> Episode | None:
    """What "Play the newest" plays: no advert of some seconds among episodes that are long."""
    known = [e for e in episodes if e.duration]
    long = sum(e.duration >= LONG for e in known) * 2 > len(known) > 0
    return next((e for e in episodes if not (long and 0 < e.duration < SHORT)), None)
