"""What a podcast's publisher sends is read as plain words (server/podcastfeed.py). Every podcast here is invented."""

import contextlib
import time
import unittest
from unittest import mock

from server import podcastfeed as pf

HEAD = '<?xml version="1.0" encoding="UTF-8"?>\n'
NS = 'xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:content="http://purl.org/rss/1.0/modules/content/"'


def item(n=1, extra="", url=None, length="1:00:00", year=2026):
    url = url or f"https://files.example/walk{n}.mp3"
    return (
        f"<item><title>Night walk {n}</title><guid>walk-{n}</guid><pubDate>Mon, {n:02d} Jun {year} 20:00:00 +0200</pubDate>"
        f'<enclosure url="{url}" length="1" type="audio/mpeg"/><itunes:duration>{length}</itunes:duration>{extra}</item>'
    )


def feed(items="", channel="<title>The Tidewater Hour</title>", before=""):
    return f'{HEAD}{before}<rss version="2.0" {NS}><channel>{channel}{items}</channel></rss>'.encode()


class Feeds(unittest.TestCase):
    def test_a_feed(self):
        channel = (
            "<title>The Tidewater &amp; Hour</title><itunes:author>Radio Lantern</itunes:author><description>&lt;p&gt;Walks at night.&lt;/p&gt;</description>"
            '<image><url>https://files.example/old.jpg</url><title>Another title</title></image><itunes:image href="https://files.example/new.jpg"/>'
        )
        f = pf.read(feed(item(1) + item(2, "<description>Along the &lt;b&gt;harbour&lt;/b&gt;</description>"), channel))
        self.assertEqual((f.title, f.author, f.about, f.picture), ("The Tidewater & Hour", "Radio Lantern", "Walks at night.", "https://files.example/new.jpg"))
        self.assertEqual([e.title for e in f.episodes], ["Night walk 2", "Night walk 1"])  # the newest first
        e = f.episodes[0]
        self.assertEqual((e.url, e.notes, e.duration, e.published), ("https://files.example/walk2.mp3", "Along the harbour", 3600, 1780423200))

    def test_the_same_episode_has_the_same_key(self):
        a, b = pf.read(feed(item(1))), pf.read(feed(item(1, url="https://files.example/moved.mp3") + item(2)))
        self.assertEqual(a.episodes[0].key, b.episodes[1].key)
        self.assertEqual(len(pf.read(feed(item(1) + item(1))).episodes), 1)

    def test_what_is_no_feed(self):
        for data in (b"", b"<html><body>hello</body></html>", b"<rss><channel></channel></rss>", b"<rss><channel><title>x</title>", b"\x00\x01", feed()[:-9]):
            with self.assertRaises(pf.NoFeed):
                pf.read(data)

    def test_a_dtd_is_refused_wherever_it_stands(self):
        dtd = '<!DOCTYPE rss [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;">]>'
        for before in (dtd, f"<!-- {'x' * 3000} -->{dtd}", "<!DOCTYPE rss SYSTEM 'file:///etc/passwd'>"):
            with self.assertRaises(pf.NoFeed):
                pf.read(feed(item(), before=before))
        text = feed(item(), before=f"<!-- {'x' * 3000} -->{dtd}").decode().replace("UTF-8", "UTF-16")
        with self.assertRaises(pf.NoFeed):
            pf.read(text.encode("utf-16"))
        self.assertEqual(len(pf.read(feed(item()).decode().replace("UTF-8", "UTF-16").encode("utf-16")).episodes), 1)

    def test_feeds_as_they_really_are(self):
        good = feed(item(1)).decode()
        for name, data in {
            "a line before it": "\r\n" + good,
            "a mark before it": "\ufeff" + good,
            "a namespace for all": good.replace("<rss ", '<rss xmlns="http://backend.userland.com/rss2" '),
            "a prefix never said": good.replace("<item>", "<item><media:thumbnail url='x'/>"),
            "prefixes said otherwise": good.replace("dtds/podcast-1.0.dtd", "DTDs/Podcast-1.0.dtd"),
            "names of HTML": good.replace("Night walk", "Night&nbsp;walk &eacute;"),
            "a single &": good.replace("Night walk", "Night & walk &nonsense; &co"),
            "a control character": good.replace("Night walk", "Night\x0b\x01walk"),
        }.items():
            f = pf.read(data.encode())
            self.assertEqual((f.title, len(f.episodes), f.episodes[0].duration), ("The Tidewater Hour", 1, 3600), name)
        self.assertEqual(pf.read(good.replace("Night walk", "Q&nbsp;& A &eacute; &amp;").encode()).episodes[0].title, "Q & A é & 1")
        for code, word in (("Shift_JIS", "夜の散歩"), ("EUC-KR", "밤 산책"), ("GB2312", "夜间散步"), ("ISO-8859-1", "Été"), ("windows-1251", "Ночь")):
            data = good.replace("UTF-8", code).replace("Night walk", word).encode(code)
            self.assertEqual(pf.read(data).episodes[0].title, f"{word} 1", code)
        for code in ("unicode_escape", "utf-7", "punycode", "zip", "nonsense"):
            self.assertEqual(len(pf.read(good.replace("UTF-8", code).encode()).episodes), 1, code)  # read as UTF-8

    def test_a_dtd_is_refused_also_when_the_feed_has_to_be_repaired(self):
        with self.assertRaises(pf.NoFeed):
            pf.read(b"\n" + feed(item(1).replace("Night", "&nbsp;&x;"), before='<!DOCTYPE rss [<!ENTITY x "y">]>'))

    def test_without_a_name_of_its_own(self):
        """The address may count each request: still the same episode."""
        bare = [pf.read(feed(item(1, url=f"https://files.example/1.mp3?t={n}").replace("<guid>walk-1</guid>", ""))).episodes[0].key for n in (1, 2)]
        self.assertEqual(bare[0], bare[1])
        two = "".join(item(n, url=f"https://files.example/get?id={n}").replace(f"<guid>walk-{n}</guid>", "") for n in (1, 2))
        self.assertEqual(len(pf.read(feed(two)).episodes), 2)

    def test_a_space_in_the_address(self):
        self.assertEqual(pf.read(feed(item(1, url="https://files.example/a b.mp3"))).episodes[0].url, "https://files.example/a%20b.mp3")

    def test_all_notes_together_have_a_limit(self):
        many = "".join(item(1, f"<description>{'word ' * 3999}</description>").replace("walk-1", f"walk-{n}") for n in range(200))
        f = pf.read(feed(many))
        self.assertLess(sum(len(e.notes) for e in f.episodes), pf.MOST_NOTES + 200 * (pf.SHORT_NOTES + 1))
        self.assertGreater(len(f.episodes[0].notes), 19_000)
        self.assertEqual(len(f.episodes[-1].notes), pf.SHORT_NOTES)

    def test_a_feed_takes_no_time(self):
        long = "x" * 1_000_000
        for data in (
            feed(f'<item xmlns:a="{long}">' + "<a:b/>" * 300_000 + "</item>"),
            feed(item(1), before=f"<!DOCTYPE rss [<!ENTITY x '{long}'>" + "<!ENTITY y '%x;'>" * 100_000 + "]>"),
        ):
            began = time.monotonic()
            with contextlib.suppress(pf.NoFeed):
                pf.read(data)
            self.assertLess(time.monotonic() - began, 5)
        with mock.patch.object(pf, "SECONDS", -1), self.assertRaises(pf.NoFeed):
            pf.read(feed(item(1)))

    def test_where_the_html_reader_gives_up(self):
        with mock.patch.object(pf._Words, "close", side_effect=AssertionError):
            self.assertEqual(pf.notes("<p>Hello</p>")[0], "Hello")
        with mock.patch.object(pf._Page, "close", side_effect=AssertionError):
            self.assertEqual(pf.named_in(b'<link rel="alternate" type="application/rss+xml" href="/a">', "https://radio.example/"), ["https://radio.example/a"])
        self.assertEqual(pf.notes("<p>Hello</p><![foo[x")[0][:5], "Hello")

    def test_addresses_that_could_be_read_as_others(self):
        for c in "\u202e\u2028\u2029\u200b\u2066\x85":
            self.assertEqual(pf.an_address(f"https://files.example/{c}a"), "")
        for name in ("gro\u00dfbank", "GRO\u1e9eBANK", "\u03c3\u03bf\u03c6\u03cc\u03c2", "fi\u00adles", "fi\u200cles", "fi\u200dles", "fi%6ces"):
            self.assertEqual(pf.an_address(f"https://{name}.example/"), "", ascii(name))
        self.assertTrue(pf.an_address("https://files.example/Stra\u00dfe%20a"))  # behind the name it may stand
        self.assertEqual(pf.host("https://fіles.example/"), "xn--fles-l9d.example")  # with a letter of another alphabet
        self.assertEqual(pf.host("https://Files.example/"), "files.example")

    def test_too_deep(self):
        with self.assertRaises(pf.NoFeed):
            pf.read(feed("<a>" * 50 + "</a>" * 50))

    def test_entries_that_cannot_be_heard(self):
        bad = "".join(
            item(n, url=u)
            for n, u in enumerate(
                (
                    "file:///etc/passwd",
                    "javascript:alert(1)",
                    "https://me:word@files.example/1.mp3",
                    "/1.mp3",
                    "https://files.example/a\u0000b.mp3".replace("\0", "&quot;"),
                ),
                2,
            )
        )
        video = item(9).replace("audio/mpeg", "video/mp4")
        self.assertEqual([e.title for e in pf.read(feed(item(1) + bad + video + "<item><title>Only words</title></item>")).episodes], ["Night walk 1"])

    def test_scripts_and_quotes(self):
        nasty = "&lt;script&gt;alert(1)&lt;/script&gt;Walk &lt;img src=x onerror=alert(1)&gt; &quot;one&quot;"
        body = '<p onclick="x()">Hello <a href="javascript:alert(1)">no</a> <a href="https://files.example/more">yes</a></p><script>alert(2)</script><style>p{}</style><ul><li>one</li><li>two</li></ul>'
        entry = f"<item><title>{nasty}</title><enclosure url='https://files.example/1.mp3'/><content:encoded><![CDATA[{body}]]></content:encoded></item>"
        f = pf.read(
            feed(
                entry,
                f"<title>{nasty}</title>",
            )
        )
        for text in (f.title, f.episodes[0].title, f.episodes[0].notes):
            self.assertNotRegex(text, r"<|onerror|onclick|javascript")
        self.assertEqual(f.episodes[0].notes, "Hello no yes\n\n• one\n• two")
        self.assertEqual(f.episodes[0].links, ("https://files.example/more",))

    def test_notes_that_are_plain(self):
        self.assertEqual(
            pf.notes("One\r\nTwo &amp; three\n\n\n\nSee https://files.example/a."),
            ("One\nTwo & three\n\nSee https://files.example/a.", ("https://files.example/a",)),
        )
        self.assertEqual(pf.line("a\u202eb\u200b  c\n d"), "ab c d")  # nothing turns the text round
        self.assertEqual(pf.line("Walk &amp;lt;img src=x onerror=y&amp;gt; 1 &lt; 2"), "Walk &lt;img src=x onerror=y&gt; 1 < 2")
        self.assertEqual(pf.line("Walk &lt;img src=x onerror=y&gt; 1"), "Walk 1")

    def test_long_things_are_cut(self):
        f = pf.read(feed(item(1, f"<description>{'word ' * 100_000}</description>").replace("Night walk 1", "n" * 5000)))
        self.assertEqual((len(f.episodes[0].title), len(f.episodes[0].notes) <= pf.NOTES), (pf.TITLE, True))
        many = ""
        for n in range(3000):
            day = time.strftime("%a, %d %b %Y %H:%M:%S +0000", time.gmtime(1_600_000_000 + n * 60))
            many += f"<item><guid>{n}</guid><title>{n}</title><pubDate>{day}</pubDate><enclosure url='https://files.example/{n}.mp3'/></item>"
        f = pf.read(feed(many))
        self.assertEqual((len(f.episodes), f.episodes[0].title), (pf.MOST, "2999"))

    def test_lengths_and_dates(self):
        for text, want in (
            ("5025", 5025),
            ("83:45", 5025),
            ("1:23:45", 5025),
            ("01:23:45.5", 5025),
            ("", 0),
            ("soon", 0),
            ("-5", 0),
            ("999999999", 0),
            ("٣", 0),
        ):
            self.assertEqual(pf.duration(text), want, text)
        self.assertEqual(
            [
                pf.date(t)
                for t in ("Mon, 01 Jun 2026 20:00:00 GMT", "Mon, 01 Jun 2026 20:00:00 -0000", "Mon, 01 Jun 2026 20:00:00", "Mon, 01 Jun 2026 20:00:00 XYZT")
            ],
            [1780344000] * 4,
        )
        self.assertEqual([pf.date(t) for t in ("yesterday", "", "Mon, 01 Jun 99999 20:00:00 GMT")], [0, 0, 0])

    def test_without_dates_the_feeds_order_stays(self):
        items = "".join(item(n).replace(f"<pubDate>Mon, {n:02d} Jun 2026 20:00:00 +0200</pubDate>", "") for n in (3, 1, 2))
        self.assertEqual([e.title[-1] for e in pf.read(feed(items)).episodes], ["3", "1", "2"])

    def test_the_newest_is_no_advert(self):
        ad = item(9, length="12")
        self.assertEqual(pf.newest(pf.read(feed(ad + item(2) + item(1))).episodes).title, "Night walk 2")
        self.assertEqual(pf.newest(pf.read(feed(ad + item(1, length="40"))).episodes).title, "Night walk 9")  # they are all short
        self.assertIsNone(pf.newest(()))


class DecisionsTest(unittest.TestCase):
    def test_an_address_that_is_not_one_of_the_web(self):
        for bad in ("ftp://files.example/a", "https:///a", "https://me@files.example/a", "https://files.example/" + "a" * 2000, "https://files.example/<a>"):
            self.assertEqual(pf.an_address(bad), "", bad[:40])
        self.assertTrue(pf.an_address("http://files.example/a"))
        self.assertEqual(pf.host("https://a..example/"), "")

    def test_only_a_link_with_an_address_is_one(self):
        words, links = pf.notes('<a name="top">Top</a> <a href="">none</a> <a href="https://files.example/">yes</a><br/>end<svg/>after')
        self.assertEqual((words, links), ("Top none yes\nendafter", ("https://files.example/",)))
        self.assertEqual(pf.notes("See https://me@files.example/a")[1], ())
        self.assertEqual(pf.host("/only/a/path"), "")

    def test_an_address_that_is_not_said(self):
        page = b'<link rel="alternate" type="application/rss+xml" href><link rel="alternate" type="application/rss+xml" href=" ">'
        self.assertEqual(pf.named_in(page, Pages.AT), [])

    def test_the_other_name_for_what_it_is_about_and_no_title_at_all(self):
        entry = "<item><itunes:summary>Along the harbour</itunes:summary><enclosure url='https://files.example/1.mp3'/></item>"
        f = pf.read(feed("\n  " + entry, "<title>The Tidewater Hour</title>\n<image>\n </image><itunes:summary>Walks</itunes:summary>"))
        self.assertEqual((f.about, f.episodes[0].title, f.episodes[0].notes), ("Walks", pf.UNTITLED, "Along the harbour"))

    def test_a_length_of_more_than_a_week_and_a_date_before_1970_are_none(self):
        self.assertEqual((pf.duration("168:00:00"), pf.duration("168:00:01")), (7 * 86400, 0))
        self.assertEqual((pf.date("Mon, 01 Jan 1900 00:00:00 GMT"), pf.date("Mon, 01 Jun 2900 00:00:00 GMT")), (0, 0))

    def test_a_page_is_read_no_further_than_twenty_feeds(self):
        page = "".join(f'<link rel="alternate" type="application/rss+xml" href="/{n}"/>' for n in range(30))
        self.assertEqual(len(pf.named_in(page.encode(), Pages.AT)), 20)

    def test_the_first_of_what_is_said_twice_counts_and_only_where_it_belongs(self):
        channel = (
            "<title>The Tidewater Hour</title><title>Another</title><image><title>Not this</title><url>https://files.example/old.jpg</url></image>"
            '<owner><title>Nor this</title><url>https://files.example/owner.jpg</url></owner><media:group><enclosure url="x"/></media:group>'
            "<item><title>Night walk 1</title><title>Again</title><source><description>deeper</description></source>"
            '<enclosure url="https://files.example/1.mp3"/><enclosure url="https://files.example/2.mp3"/>'
            '<itunes:image href="https://files.example/episode.jpg"/></item><other><item><title>elsewhere</title></item></other>'
        )
        f = pf.read(feed("", channel))
        self.assertEqual((f.title, f.picture), ("The Tidewater Hour", "https://files.example/old.jpg"))
        (e,) = f.episodes
        self.assertEqual((e.title, e.url, e.notes), ("Night walk 1", "https://files.example/1.mp3", ""))

    def test_a_field_that_is_too_long_is_read_no_further(self):
        with mock.patch.object(pf, "TEXT", 4), mock.patch.object(pf, "PIECE", 8):
            r = pf._Reader(None)
            for piece in (b"<rss><channel><title>abcdef", b"ghij</title></channel></rss>"):
                r.parser.Parse(piece)
        self.assertEqual(r.channel["title"], "abcdef")

    def test_a_feed_in_two_bytes_that_has_to_be_repaired(self):
        bad = feed(item(1)).decode().replace("UTF-8", "UTF-16").replace("Night walk", "Night & walk")
        for order in ("utf-16-le", "utf-16-be"):
            self.assertEqual(pf.read(("\ufeff" + bad).encode(order)).episodes[0].title, "Night & walk 1", order)

    def test_what_was_written_as_a_number_or_in_xml_stays_so(self):
        f = pf.read(feed(item(1), "<title>A &#38; B &lt;3 & &hellip;</title>"))
        self.assertEqual(f.title, "A & B <3 & …")

    def test_the_notes_of_all_stop_at_their_limit_but_short_ones_stay(self):
        with mock.patch.object(pf, "MOST_NOTES", 10), mock.patch.object(pf, "SHORT_NOTES", 5):
            f = pf.read(feed("".join(item(n, f"<description>{words}</description>") for n, words in ((3, "abcdefgh"), (2, "abc"), (1, "abcdefgh")))))
        self.assertEqual([e.notes for e in f.episodes], ["abcdefgh", "abc", "abcde…"])

    def test_the_newest_when_no_length_is_said_or_few_are_long(self):
        said = pf.read(feed(item(2, length="12") + item(1))).episodes
        self.assertEqual(pf.newest(said).title, "Night walk 2", "half are long: that is no rule")
        self.assertEqual(pf.newest([pf.Episode("k", "u", "t")]).title, "t")
        unsaid = [pf.Episode("a", "u", "no length"), pf.Episode("b", "u", "long", duration=pf.LONG)]
        self.assertEqual(pf.newest(unsaid).title, "no length", "an advert says how short it is")


class Pages(unittest.TestCase):
    AT = "https://radio.example/shows/tidewater"

    def test_the_feed_a_page_names(self):
        link = '<link rel="alternate" type="application/rss+xml" href="{}">'
        for href, want in (
            ("https://files.example/feed.xml", "https://files.example/feed.xml"),
            ("/feed.xml", "https://radio.example/feed.xml"),
            ("javascript:x", ""),
            ("file:///etc/passwd", ""),
        ):
            self.assertEqual(pf.named_in(f"<html><head>{link.format(href)}</head>".encode(), self.AT), [want] if want else [])

    def test_a_page_that_names_several(self):
        page = "".join(
            f'<link rel="alternate" type="application/{t}+xml" href="{h}">' for t, h in (("atom", "/a"), ("rss", "/news"), ("RSS", "/show"), ("rss", "/news"))
        )
        self.assertEqual(pf.named_in(page.encode(), self.AT), ["https://radio.example/news", "https://radio.example/show"])

    def test_other_links_are_none(self):
        for page in ('<link rel="stylesheet" type="application/rss+xml" href="/a">', '<link rel="alternate" type="text/html" href="/a">',
                     '<body><link rel="alternate" type="application/rss+xml" href="/a">', "", "\x00<<<<"):  # fmt: skip
            self.assertEqual(pf.named_in(page.encode(), self.AT), [])

    def test_a_feed_or_a_page(self):
        self.assertTrue(pf.looks_like_feed(feed()))
        self.assertTrue(pf.looks_like_feed(feed().decode().encode("utf-16")))
        self.assertFalse(pf.looks_like_feed(b"<!doctype html><html><head><title>rss</title>"))

    def test_nasty_pages_take_no_time(self):
        began = time.monotonic()
        for piece in ("<a", "<!--", "<link rel=alternate ", "&#", "<![CDATA[", "</", '<a href="'):
            pf.named_in((piece * (2_000_000 // len(piece))).encode(), self.AT)
            pf.notes(piece * 100_000)
            pf.line(piece * 100_000)
        self.assertLess(time.monotonic() - began, 20)


if __name__ == "__main__":
    unittest.main()
