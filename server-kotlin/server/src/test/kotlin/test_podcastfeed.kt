/** What a podcast's publisher sends is read as plain words (server/podcastfeed.py). Every podcast here is invented. */
package test_podcastfeed

import base.*
import org.junit.Test
import server.*
import server.podcastfeed as pf
import testing.*

val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
val NS = "xmlns:itunes=\"http://www.itunes.com/dtds/podcast-1.0.dtd\" xmlns:content=\"http://purl.org/rss/1.0/modules/content/\""


fun item(n: Int = 1, extra: String = "", url: String? = null, length: String = "1:00:00", year: Int = 2026): String {
    val url = url or { "https://files.example/walk$n.mp3" }
    return "<item><title>Night walk $n</title><guid>walk-$n</guid><pubDate>Mon, ${f(n, "02d")} Jun $year 20:00:00 +0200</pubDate>" +
        "<enclosure url=\"$url\" length=\"1\" type=\"audio/mpeg\"/><itunes:duration>$length</itunes:duration>$extra</item>"
}


fun feed(items: String = "", channel: String = "<title>The Tidewater Hour</title>", before: String = ""): ByteArray {
    return "$HEAD$before<rss version=\"2.0\" $NS><channel>$channel$items</channel></rss>".encode()
}


/** What `mock.Mock(at=address, status=200, headers=headers)` stands for elsewhere: here an answer has to be one. */
fun answered(at: String, status: Int = 200, headers: http.client.HTTPMessage = http.client.HTTPMessage()): outward.Answer {
    val (here, there) = socket.socketpair()
    there.sendall("HTTP/1.1 $status X\r\nContent-Length: 0\r\n\r\n".encode())
    val line = outward._Given(here.detach())
    line.until = math.inf
    val response = http.client.HTTPResponse(line)
    response.begin()
    val answer = outward.Answer(outward.FEED, at, line, outward._Connection("pod.example"), response)
    answer.headers = headers
    line.close()
    there.close()
    return answer
}


class Feeds : TestCase() {
    @Test fun test_a_feed() {
        val channel = 
            "<title>The Tidewater &amp; Hour</title><itunes:author>Radio Lantern</itunes:author><description>&lt;p&gt;Walks at night.&lt;/p&gt;</description>" +
            "<image><url>https://files.example/old.jpg</url><title>Another title</title></image><itunes:image href=\"https://files.example/new.jpg\"/>"
        val f = pf.read(feed(item(1) + item(2, "<description>Along the &lt;b&gt;harbour&lt;/b&gt;</description>"), channel))
        assertEqual(listOf(f.title, f.author, f.about, f.picture), listOf("The Tidewater & Hour", "Radio Lantern", "Walks at night.", "https://files.example/new.jpg"))
        assertEqual(f.episodes.map { e -> e.title }, listOf("Night walk 2", "Night walk 1"))  // the newest first
        val e = f.episodes[0]
        assertEqual(listOf(e.url, e.notes, e.duration, e.published), listOf("https://files.example/walk2.mp3", "Along the harbour", 3600, 1780423200))
    }

    @Test fun test_the_same_episode_has_the_same_key() {
        val a = pf.read(feed(item(1))); val b = pf.read(feed(item(1, url = "https://files.example/moved.mp3") + item(2)))
        assertEqual(a.episodes[0].key, b.episodes[1].key)
        assertEqual(len(pf.read(feed(item(1) + item(1))).episodes), 1)
    }

    @Test fun test_what_is_no_feed() {
        for (data in listOf(b(""), b("<html><body>hello</body></html>"), b("<rss><channel></channel></rss>"), b("<rss><channel><title>x</title>"), b("\u0000\u0001"), feed().cut(0, -9))) {
            assertRaises<pf.NoFeed> {
                pf.read(data)
            }
        }
    }

    @Test fun test_a_dtd_is_refused_wherever_it_stands() {
        val dtd = "<!DOCTYPE rss [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;\">]>"
        for (before in listOf(dtd, "<!-- ${s("x".repeat(3000))} -->$dtd", "<!DOCTYPE rss SYSTEM 'file:///etc/passwd'>")) {
            assertRaises<pf.NoFeed> {
                pf.read(feed(item(), before = before))
            }
        }
        val text = feed(item(), before = "<!-- ${s("x".repeat(3000))} -->$dtd").decode().replace("UTF-8", "UTF-16")
        assertRaises<pf.NoFeed> {
            pf.read(text.encode("utf-16"))
        }
        assertEqual(len(pf.read(feed(item()).decode().replace("UTF-8", "UTF-16").encode("utf-16")).episodes), 1)
    }

    @Test fun test_feeds_as_they_really_are() {
        val good = feed(item(1)).decode()
        for ((name, data) in mapOf(
            "a line before it" to "\r\n" + good,
            "a mark before it" to "\ufeff" + good,
            "a namespace for all" to good.replace("<rss ", "<rss xmlns=\"http://backend.userland.com/rss2\" "),
            "a prefix never said" to good.replace("<item>", "<item><media:thumbnail url='x'/>"),
            "prefixes said otherwise" to good.replace("dtds/podcast-1.0.dtd", "DTDs/Podcast-1.0.dtd"),
            "names of HTML" to good.replace("Night walk", "Night&nbsp;walk &eacute;"),
            "a single &" to good.replace("Night walk", "Night & walk &nonsense; &co"),
            "a control character" to good.replace("Night walk", "Night\u000b\u0001walk"),
        )) {
            val f = pf.read(data.encode())
            assertEqual(Triple(f.title, len(f.episodes), f.episodes[0].duration), Triple("The Tidewater Hour", 1, 3600), name)
        }
        assertEqual(pf.read(good.replace("Night walk", "Q&nbsp;& A &eacute; &amp;").encode()).episodes[0].title, "Q & A é & 1")
        for ((code, word) in listOf(Pair("Shift_JIS", "夜の散歩"), Pair("EUC-KR", "밤 산책"), Pair("GB2312", "夜间散步"), Pair("ISO-8859-1", "Été"), Pair("windows-1251", "Ночь"))) {
            val data = good.replace("UTF-8", code).replace("Night walk", word).encode(code)
            assertEqual(pf.read(data).episodes[0].title, "$word 1", code)
        }
        for (code in listOf("unicode_escape", "utf-7", "punycode", "zip", "nonsense")) {
            assertEqual(len(pf.read(good.replace("UTF-8", code).encode()).episodes), 1, code)  // read as UTF-8
        }
    }

    @Test fun test_a_dtd_is_refused_also_when_the_feed_has_to_be_repaired() {
        assertRaises<pf.NoFeed> {
            pf.read(b("\u000a") + feed(item(1).replace("Night", "&nbsp;&x;"), before = "<!DOCTYPE rss [<!ENTITY x \"y\">]>"))
        }
    }

    /** The address may count each request: still the same episode. */
    @Test fun test_without_a_name_of_its_own() {
        val bare = listOf(1, 2).map { n -> pf.read(feed(item(1, url = "https://files.example/1.mp3?t=$n").replace("<guid>walk-1</guid>", ""))).episodes[0].key }
        assertEqual(bare[0], bare[1])
        val two = listOf(1, 2).map { n -> item(n, url = "https://files.example/get?id=$n").replace("<guid>walk-$n</guid>", "") }.joinToString("")
        assertEqual(len(pf.read(feed(two)).episodes), 2)
    }

    @Test fun test_a_space_in_the_address() {
        assertEqual(pf.read(feed(item(1, url = "https://files.example/a b.mp3"))).episodes[0].url, "https://files.example/a%20b.mp3")
    }

    @Test fun test_all_notes_together_have_a_limit() {
        val many = (0 until 200).map { n -> item(1, "<description>${s("word ".repeat(3999))}</description>").replace("walk-1", "walk-$n") }.joinToString("")
        val f = pf.read(feed(many))
        assertLess(f.episodes.sumOf { e -> len(e.notes) }, pf.MOST_NOTES + 200 * (pf.SHORT_NOTES + 1))
        assertGreater(len(f.episodes[0].notes), 19_000)
        assertEqual(len(f.episodes.last().notes), pf.SHORT_NOTES)
    }

    @Test fun test_a_feed_takes_no_time() {
        val long = "x".repeat(1_000_000)
        for (data in listOf(
            feed("<item xmlns:a=\"${s(long)}\">" + "<a:b/>".repeat(300_000) + "</item>"),
            feed(item(1), before = "<!DOCTYPE rss [<!ENTITY x '${s(long)}'>" + "<!ENTITY y '%x;'>".repeat(100_000) + "]>"),
        )) {
            val began = time.monotonic()
            suppress<pf.NoFeed> {
                pf.read(data)
            }
            assertLess(time.monotonic() - began, 5)
        }
        patch(pf, "SECONDS", -1.0) { assertRaises<pf.NoFeed> {
            pf.read(feed(item(1)))
        } }
    }

    @Test fun test_where_the_html_reader_gives_up() {
        patch(pf._Words::class, "close", sideEffect = AssertionError()) {
            assertEqual(pf.notes("<p>Hello</p>")[0], "Hello")
        }
        patch(pf._Page::class, "close", sideEffect = AssertionError()) {
            assertEqual(pf.namedIn(b("<link rel=\u0022alternate\u0022 type=\u0022application/rss+xml\u0022 href=\u0022/a\u0022>"), "https://radio.example/"), listOf("https://radio.example/a"))
        }
        assertEqual(pf.notes("<p>Hello</p><![foo[x")[0].cut(0, 5), "Hello")
    }

    @Test fun test_addresses_that_could_be_read_as_others() {
        for (c in "\u202e\u2028\u2029\u200b\u2066\u0085") {
            assertEqual(pf.anAddress("https://files.example/${c}a"), "")
        }
        for (name in listOf("großbank", "GRO\u1e9eBANK", "σοφός", "fi\u00adles", "fi\u200cles", "fi\u200dles", "fi%6ces")) {
            assertEqual(pf.anAddress("https://$name.example/"), "", repr(name))
        }
        assertTrue(pf.anAddress("https://files.example/Straße%20a"))  // behind the name it may stand
        assertEqual(pf.host("https://fіles.example/"), "xn--fles-l9d.example")  // with a letter of another alphabet
        assertEqual(pf.host("https://Files.example/"), "files.example")
    }

    @Test fun test_too_deep() {
        assertRaises<pf.NoFeed> {
            pf.read(feed("<a>".repeat(50) + "</a>".repeat(50)))
        }
    }

    @Test fun test_entries_that_cannot_be_heard() {
        val bad = listOf(
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://me:word@files.example/1.mp3",
            "/1.mp3",
            "https://files.example/a\u0000b.mp3".replace("\u0000", "&quot;"),
        ).withIndex().map { (n, u) -> item(n + 2, url = u) }.joinToString("")
        val video = item(9).replace("audio/mpeg", "video/mp4")
        assertEqual(pf.read(feed(item(1) + bad + video + "<item><title>Only words</title></item>")).episodes.map { e -> e.title }, listOf("Night walk 1"))
    }

    @Test fun test_scripts_and_quotes() {
        val nasty = "&lt;script&gt;alert(1)&lt;/script&gt;Walk &lt;img src=x onerror=alert(1)&gt; &quot;one&quot;"
        val body = "<p onclick=\"x()\">Hello <a href=\"javascript:alert(1)\">no</a> <a href=\"https://files.example/more\">yes</a></p><script>alert(2)</script><style>p{}</style><ul><li>one</li><li>two</li></ul>"
        val entry = "<item><title>$nasty</title><enclosure url='https://files.example/1.mp3'/><content:encoded><![CDATA[$body]]></content:encoded></item>"
        val f = pf.read(
            feed(
                entry,
                "<title>$nasty</title>",
            ),
        )
        for (text in listOf(f.title, f.episodes[0].title, f.episodes[0].notes)) {
            assertNotRegex(text, "<|onerror|onclick|javascript")
        }
        assertEqual(f.episodes[0].notes, "Hello no yes\n\n• one\n• two")
        assertEqual(f.episodes[0].links, listOf("https://files.example/more"))
    }

    @Test fun test_notes_that_are_plain() {
        assertEqual(
            pf.notes("One\r\nTwo &amp; three\n\n\n\nSee https://files.example/a."),
            Pair("One\nTwo & three\n\nSee https://files.example/a.", listOf("https://files.example/a")),
        )
        assertEqual(pf.line("a\u202eb\u200b  c\n d"), "ab c d")  // nothing turns the text round
        assertEqual(pf.line("Walk &amp;lt;img src=x onerror=y&amp;gt; 1 &lt; 2"), "Walk &lt;img src=x onerror=y&gt; 1 < 2")
        assertEqual(pf.line("Walk &lt;img src=x onerror=y&gt; 1"), "Walk 1")
    }

    @Test fun test_long_things_are_cut() {
        var f = pf.read(feed(item(1, "<description>${s("word ".repeat(100_000))}</description>").replace("Night walk 1", "n".repeat(5000))))
        assertEqual(Pair(len(f.episodes[0].title), len(f.episodes[0].notes) <= pf.NOTES), Pair(pf.TITLE, true))
        var many = ""
        for (n in 0 until 3000) {
            val day = time.strftime("%a, %d %b %Y %H:%M:%S +0000", time.gmtime(1_600_000_000.0 + n * 60))
            many += "<item><guid>$n</guid><title>$n</title><pubDate>$day</pubDate><enclosure url='https://files.example/$n.mp3'/></item>"
        }
        f = pf.read(feed(many))
        assertEqual(Pair(len(f.episodes), f.episodes[0].title), Pair(pf.MOST, "2999"))
    }

    @Test fun test_lengths_and_dates() {
        for ((text, want) in listOf(
            Pair("5025", 5025),
            Pair("83:45", 5025),
            Pair("1:23:45", 5025),
            Pair("01:23:45.5", 5025),
            Pair("", 0),
            Pair("soon", 0),
            Pair("-5", 0),
            Pair("999999999", 0),
            Pair("٣", 0),
        )) {
            assertEqual(pf.duration(text), want, text)
        }
        assertEqual(
            listOf(
                "Mon, 01 Jun 2026 20:00:00 GMT", "Mon, 01 Jun 2026 20:00:00 -0000", "Mon, 01 Jun 2026 20:00:00", "Mon, 01 Jun 2026 20:00:00 XYZT").map { t -> pf.date(t) },
            listOf(1780344000) * 4,
        )
        assertEqual(listOf("yesterday", "", "Mon, 01 Jun 99999 20:00:00 GMT").map { t -> pf.date(t) }, listOf(0, 0, 0))
    }

    @Test fun test_without_dates_the_feeds_order_stays() {
        val items = listOf(3, 1, 2).map { n -> item(n).replace("<pubDate>Mon, ${f(n, "02d")} Jun 2026 20:00:00 +0200</pubDate>", "") }.joinToString("")
        assertEqual(pf.read(feed(items)).episodes.map { e -> e.title.cut(-1) }, listOf("3", "1", "2"))
    }

    @Test fun test_the_newest_is_no_advert() {
        val ad = item(9, length = "12")
        assertEqual(pf.newest(pf.read(feed(ad + item(2) + item(1))).episodes)!!.title, "Night walk 2")
        assertEqual(pf.newest(pf.read(feed(ad + item(1, length = "40"))).episodes)!!.title, "Night walk 9")  // they are all short
        assertIsNone(pf.newest(listOf()))
    }
}


class DecisionsTest : TestCase() {
    @Test fun test_an_address_that_is_not_one_of_the_web() {
        for (bad in listOf("ftp://files.example/a", "https:///a", "https://me@files.example/a", "https://files.example/" + "a".repeat(2000), "https://files.example/<a>")) {
            assertEqual(pf.anAddress(bad), "", bad.cut(0, 40))
        }
        assertTrue(pf.anAddress("http://files.example/a"))
        assertEqual(pf.host("https://a..example/"), "")
    }

    @Test fun test_only_a_link_with_an_address_is_one() {
        val (words, links) = pf.notes("<a name=\"top\">Top</a> <a href=\"\">none</a> <a href=\"https://files.example/\">yes</a><br/>end<svg/>after")
        assertEqual(Pair(words, links), Pair("Top none yes\nendafter", listOf("https://files.example/")))
        assertEqual(pf.notes("See https://me@files.example/a").second, listOf<Any?>())
        assertEqual(pf.host("/only/a/path"), "")
    }

    @Test fun test_an_address_that_is_not_said() {
        val page = b("<link rel=\u0022alternate\u0022 type=\u0022application/rss+xml\u0022 href><link rel=\u0022alternate\u0022 type=\u0022application/rss+xml\u0022 href=\u0022 \u0022>")
        assertEqual(pf.namedIn(page, Pages().AT), listOf<Any?>())
    }

    @Test fun test_the_other_name_for_what_it_is_about_and_no_title_at_all() {
        val entry = "<item><itunes:summary>Along the harbour</itunes:summary><enclosure url='https://files.example/1.mp3'/></item>"
        val f = pf.read(feed("\n  " + entry, "<title>The Tidewater Hour</title>\n<image>\n </image><itunes:summary>Walks</itunes:summary>"))
        assertEqual(Triple(f.about, f.episodes[0].title, f.episodes[0].notes), Triple("Walks", pf.UNTITLED, "Along the harbour"))
    }

    @Test fun test_a_length_of_more_than_a_week_and_a_date_before_1970_are_none() {
        assertEqual(Pair(pf.duration("168:00:00"), pf.duration("168:00:01")), Pair(7 * 86400, 0))
        assertEqual(Pair(pf.date("Mon, 01 Jan 1900 00:00:00 GMT"), pf.date("Mon, 01 Jun 2900 00:00:00 GMT")), Pair(0, 0))
    }

    @Test fun test_a_page_is_read_no_further_than_twenty_feeds() {
        val page = (0 until 30).map { n -> "<link rel=\"alternate\" type=\"application/rss+xml\" href=\"/$n\"/>" }.joinToString("")
        assertEqual(len(pf.namedIn(page.encode(), Pages().AT)), 20)
    }

    @Test fun test_the_first_of_what_is_said_twice_counts_and_only_where_it_belongs() {
        val channel = 
            "<title>The Tidewater Hour</title><title>Another</title><image><title>Not this</title><url>https://files.example/old.jpg</url></image>" +
            "<owner><title>Nor this</title><url>https://files.example/owner.jpg</url></owner><media:group><enclosure url=\"x\"/></media:group>" +
            "<item><title>Night walk 1</title><title>Again</title><source><description>deeper</description></source>" +
            "<enclosure url=\"https://files.example/1.mp3\"/><enclosure url=\"https://files.example/2.mp3\"/>" +
            "<itunes:image href=\"https://files.example/episode.jpg\"/></item><other><item><title>elsewhere</title></item></other>"
        val f = pf.read(feed("", channel))
        assertEqual(Pair(f.title, f.picture), Pair("The Tidewater Hour", "https://files.example/old.jpg"))
        assertEqual(len(f.episodes), 1)
        val e = f.episodes[0]
        assertEqual(Triple(e.title, e.url, e.notes), Triple("Night walk 1", "https://files.example/1.mp3", ""))
    }

    @Test fun test_a_field_that_is_too_long_is_read_no_further() {
        val r: pf._Reader
        patch(pf, "TEXT", 4) { patch(pf, "PIECE", 8) {
            r = pf._Reader(null)
            for (piece in listOf(b("<rss><channel><title>abcdef"), b("ghij</title></channel></rss>"))) {
                r.parser.Parse(piece)
            }
        } }
        assertEqual(r.channel["title"], "abcdef")
    }

    @Test fun test_a_feed_in_two_bytes_that_has_to_be_repaired() {
        val bad = feed(item(1)).decode().replace("UTF-8", "UTF-16").replace("Night walk", "Night & walk")
        for (order in listOf("utf-16-le", "utf-16-be")) {
            assertEqual(pf.read(("\ufeff" + bad).encode(order)).episodes[0].title, "Night & walk 1", order)
        }
    }

    @Test fun test_what_was_written_as_a_number_or_in_xml_stays_so() {
        val f = pf.read(feed(item(1), "<title>A &#38; B &lt;3 & &hellip;</title>"))
        assertEqual(f.title, "A & B <3 & …")
    }

    @Test fun test_the_notes_of_all_stop_at_their_limit_but_short_ones_stay() {
        val f: pf.Feed
        patch(pf, "MOST_NOTES", 10) { patch(pf, "SHORT_NOTES", 5) {
            f = pf.read(feed(listOf(Pair(3, "abcdefgh"), Pair(2, "abc"), Pair(1, "abcdefgh")).map { (n, words) -> item(n, "<description>$words</description>") }.joinToString("")))
        } }
        assertEqual(f.episodes.map { e -> e.notes }, listOf("abcdefgh", "abc", "abcde…"))
    }

    @Test fun test_the_newest_when_no_length_is_said_or_few_are_long() {
        val said = pf.read(feed(item(2, length = "12") + item(1))).episodes
        assertEqual(pf.newest(said)!!.title, "Night walk 2", "half are long: that is no rule")
        assertEqual(pf.newest(listOf(pf.Episode("k", "u", "t")))!!.title, "t")
        val unsaid = mutableListOf(pf.Episode("a", "u", "no length"), pf.Episode("b", "u", "long", duration = pf.LONG))
        assertEqual(pf.newest(unsaid)!!.title, "no length", "an advert says how short it is")
    }
}


class Pages : TestCase() {
    val AT = "https://radio.example/shows/tidewater"

    @Test fun test_the_feed_a_page_names() {
        val link = "<link rel=\"alternate\" type=\"application/rss+xml\" href=\"{}\">"
        for ((href, want) in listOf(
            Pair("https://files.example/feed.xml", "https://files.example/feed.xml"),
            Pair("/feed.xml", "https://radio.example/feed.xml"),
            Pair("javascript:x", ""),
            Pair("file:///etc/passwd", ""),
        )) {
            assertEqual(pf.namedIn("<html><head>${link.replace("{}", href)}</head>".encode(), AT), if (want.isNotEmpty()) listOf(want) else listOf<Any?>())
        }
    }

    @Test fun test_a_page_that_names_several() {
        val page = listOf(
            Pair("atom", "/a"), Pair("rss", "/news"), Pair("RSS", "/show"), Pair("rss", "/news")).map { (t, h) -> "<link rel=\"alternate\" type=\"application/$t+xml\" href=\"$h\">" }.joinToString("")
        assertEqual(pf.namedIn(page.encode(), AT), listOf("https://radio.example/news", "https://radio.example/show"))
    }

    @Test fun test_other_links_are_none() {
        for (page in listOf("<link rel=\"stylesheet\" type=\"application/rss+xml\" href=\"/a\">", "<link rel=\"alternate\" type=\"text/html\" href=\"/a\">",
                     "<body><link rel=\"alternate\" type=\"application/rss+xml\" href=\"/a\">", "", "\u0000<<<<")) {
            assertEqual(pf.namedIn(page.encode(), AT), listOf<Any?>())
        }
    }

    @Test fun test_a_feed_or_a_page() {
        assertTrue(pf.looksLikeFeed(feed()))
        assertTrue(pf.looksLikeFeed(feed().decode().encode("utf-16")))
        assertFalse(pf.looksLikeFeed(b("<!doctype html><html><head><title>rss</title>")))
    }

    @Test fun test_nasty_pages_take_no_time() {
        val began = time.monotonic()
        for (piece in listOf("<a", "<!--", "<link rel=alternate ", "&#", "<![CDATA[", "</", "<a href=\"")) {
            pf.namedIn(piece.repeat(2_000_000.floorDiv(len(piece))).encode(), AT)
            pf.notes(piece.repeat(100_000))
            pf.line(piece.repeat(100_000))
        }
        assertLess(time.monotonic() - began, 20)
    }
}
