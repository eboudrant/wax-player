package server

import base.*

/** Reads what a podcast's publisher sends: the page that names a feed, and the feed (RSS 2.0). Nothing is fetched here (server/outward.py does),
 * and nothing of it is trusted: every text comes out as plain words, short enough to keep, every address only if it may be tried.
 *
 * A feed that brings a DTD of its own is refused by the parser itself, wherever in the file it stands and in whatever letters. */
object podcastfeed {
    val UNTITLED = "Untitled"  // an episode without a title
    var MOST = 1000  // episodes kept, the newest
    val TITLE = 300; val NOTES = 20_000; val LINKS = 50  // characters, characters, links in one episode's notes
    var PIECE = 16 * 1024; var SECONDS = 20.0  // bytes read at once, and for a whole feed
    val DEEP = 20  // elements inside each other
    var TEXT = 200_000  // characters of one element that are looked at
    var SHORT = 60; val LONG = 600  // seconds: an entry under the first, among others over the second, is an advert
    var MOST_NOTES = 1_000_000  // characters for all episodes of one podcast: after that, the older ones have SHORT_NOTES of them
    var SHORT_NOTES = 500

    /** Not a feed, or none that can be read. Says nothing of what was in it. */
    class NoFeed(words: String = "") : ValueError(words)

    data class Episode(
        val key: String,  // the feed's own name for it, or the file's address, as a hash: the same one the next time
        val url: String,
        val title: String,
        val notes: String = "",
        val links: List<String> = listOf(),
        val published: Long = 0,  // seconds since 1970; 0: not said
        val duration: Int = 0,  // seconds; 0: not said
    )

    data class Feed(
        val title: String,
        val author: String = "",
        val about: String = "",
        val picture: String = "",
        val episodes: List<Episode> = listOf(),  // the newest first
    )

    // ── words ─────────────────────────────────────────────────

    val _BLOCKS = mutableSetOf("p", "br", "div", "li", "ul", "ol", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "hr")
    val _UNSEEN = mutableSetOf("script", "style", "template", "noscript", "head", "title", "svg", "iframe", "object")
    val _CONTROL = re.compile("""[\x00-\x08\x0b-\x1f\x7f-\x9f\u200b\u200e\u200f\u202a-\u202e\u2060-\u2069\ufeff]""")  // also those that turn the text round

    val _TWO_WAYS = re.compile("[%\u00df\u03c2\u00ad\u200c\u200d]")  // in a server's name: Python and browsers go to different servers

    /** An address of the web, or ''. */
    fun anAddress(text: String, base: String = ""): String {
        var text = text
        text = text.strip().replace(" ", "%20")
        val full: String
        val good: Boolean
        try {
            full = if (base.isNotEmpty()) urllib.parse.urljoin(base, text) else text
            val parts = urllib.parse.urlsplit(full)
            good = parts.scheme in listOf("https", "http") && !parts.hostname.isNullOrEmpty() && "@" !in parts.netloc && _TWO_WAYS.search(parts.hostname!!) == null
        } catch (e: ValueError) {
            return ""
        }
        return if (good && len(full) <= 2000 && re.search("""[\x00-\x20\x7f\\<>\"\u2028\u2029]""", full) == null && _CONTROL.search(full) == null) full else ""
    }

    /** The name of its server, to be shown: one in other letters as xn--, as it could be read as another. */
    fun host(address: String): String {
        try {
            return (urllib.parse.urlsplit(address).hostname or { "" }).encode("idna").decode("ascii")
        } catch (e: ValueError) {
            return ""
        }
    }

    class _Words : html.parser.HTMLParser() {
        var out: MutableList<String> = mutableListOf()
        var links: MutableList<String> = mutableListOf()
        var _unseen = 0

        override fun handleStarttag(tag: String, attrs: List<Pair<String, String?>>) {
            var link = ""
            if (tag in _UNSEEN) {
                _unseen += 1
            } else if (tag in _BLOCKS) {
                out.add(if (tag == "li") "\n• " else if (tag == "p") "\n\n" else "\n")
            } else if (tag == "a" && anAddress(attrs.lastOrNull { it.first == "href" }?.second or { "" }).also { link = it }.isNotEmpty()) {
                links.add(link)
            }
        }

        override fun handleStartendtag(tag: String, attrs: List<Pair<String, String?>>) {
            if (tag !in _UNSEEN) {
                handleStarttag(tag, attrs)
            }
        }

        override fun handleEndtag(tag: String) {
            if (tag in _UNSEEN) {
                _unseen = maxOf(0, _unseen - 1)
            } else if (tag in _BLOCKS && tag !in listOf("br", "li")) {  // the next one brings its own line
                out.add("\n")
            }
        }

        override fun handleData(data: String) {
            if (_unseen == 0) {
                out.add(if (data.strip().isNotEmpty()) data else " ")
            }
        }
    }

    val _TAG = re.compile("</?[a-zA-Z][^<>]{0,500}>")

    /** One line of plain words. */
    fun line(text: String, most: Int = TITLE): String {
        var text = text
        text = html.unescape(_TAG.sub("", text.cut(0, 10 * most)))
        text = _CONTROL.sub("", _TAG.sub("", text))  // some write their tags twice as text
        return " ".join(text.split()).cut(0, most).rstrip()
    }

    /** (plain words with their lines, the addresses its links lead to). */
    fun notes(text: String): Pair<String, List<String>> {
        var text = text
        text = text.cut(0, TEXT)
        val links: List<String>
        var words: String
        if (re.search("<[a-zA-Z/!]", text) == null) {  // plain already, with its own lines
            links = re.findall("""https?://[^\s<>\"]{4,1900}""", text)
            words = html.unescape(text)
        } else {
            val p = _Words()
            suppress<AssertionError> {  // html.parser of some Pythons, at "<![x[": what was read until there stays
                p.feed(re.sub("""[\r\n]+""", " ", text))
                p.close()
            }
            words = "".join(p.out); links = p.links
        }
        words = _CONTROL.sub("", words.replace("\r\n", "\n").replace("\r", "\n"))
        words = re.sub("""\n{3,}""", "\n\n", words.split("\n").map { row -> " ".join(row.split()) }.joinToString("\n")).strip()
        val seen = links.asSequence().mapNotNull { x -> val a = anAddress(x.rstrip(".,;:!?)")); if (a.isNotEmpty()) a else null }.distinct().take(LINKS)
        return Pair(words.cut(0, NOTES).rstrip(), seen.toList())
    }

    /** "5025", "83:45" or "1:23:45" as seconds; 0 when it is none. */
    fun duration(text: String): Int {
        val m = re.fullmatch("""(?:(?:(\d{1,3}):)?(\d{1,4}):)?(\d{1,6})(?:\.\d+)?""", text.strip(), re.ASCII)
        val total = if (m != null) m.groups().zip(listOf(3600, 60, 1)).sumOf { (v, k) -> int(v or { "0" }) * k } else 0
        return if (total <= 7 * 86400) total else 0
    }

    fun date(text: String): Long {
        val when_: Long
        try {
            val day = parsedateToDatetime(text.strip().cut(0, 100))
            when_ = long((if (day.tzinfo != null) day else day.replace(tzinfo = datetime.UTC)).timestamp())  // a zone that is none: not the server's own
        } catch (e: Exception) { if (e !is ValueError && e !is TypeError && e !is OverflowError && e !is IndexError) throw e
            return 0
        }
        return if (0 < when_ && when_ < (1L shl 33)) when_ else 0
    }

    // ── a page that names a feed ──────────────────────────────

    class _Enough(words: String = "") : Exception(words)

    class _Page : html.parser.HTMLParser() {
        var found: MutableList<String> = mutableListOf()

        override fun handleStarttag(tag: String, attrs: List<Pair<String, String?>>) {
            if (tag == "body" || len(found) >= 20) {
                throw _Enough()
            }
            val a = { name: String -> attrs.lastOrNull { (k, _) -> k == name }?.second ?: "" }
            if (tag == "link" && "alternate" in a("rel").lower().split() && a("type").split(";")[0].strip().lower() == "application/rss+xml") {
                found.add(a("href"))
            }
        }

        override fun handleStartendtag(tag: String, attrs: List<Pair<String, String?>>) = handleStarttag(tag, attrs)
    }

    /** The addresses of the feeds that a page at `address` names in its head. A page of news may name those of its articles too. */
    fun namedIn(page: ByteArray, address: String): List<String> {
        val p = _Page()
        try {
            p.feed(page.decode("utf-8", "replace"))
            p.close()
        } catch (e: Throwable) { if (e !is _Enough && e !is AssertionError) throw e
            // nothing
        }
        return p.found.mapNotNull { x -> val a = if (x.strip().isNotEmpty()) anAddress(x, address) else ""; if (a.isNotEmpty()) a else null }.distinct()
    }

    /** Worth reading as one: else it is a page, in which a feed may be named. */
    fun looksLikeFeed(data: ByteArray): Boolean {
        var head = data.cut(0, 4096)
        if (listOf(b("\u00ff\u00fe"), b("\u00fe\u00ff")).any { head.cut(0, 2).contentEquals(it) }) {
            head = head.decode("utf-16", "ignore").encode()
        }
        return re.search(b("""<(rss|\w+:RDF|feed)[\s>]"""), head) != null
    }

    // ── the feed ──────────────────────────────────────────────

    // Names as feeds write them, without looking at what their prefixes stand for: many a feed forgets to say it, or says it wrongly
    val _FIELDS = mutableSetOf("title", "description", "guid", "pubdate", "itunes:author", "itunes:summary", "itunes:duration", "content:encoded", "url")

    /** Keeps only the few elements that are used, and of each entry only while it is read. */
    class _Reader(encoding: String?) {
        var path: MutableList<String> = mutableListOf()
        var channel: MutableMap<String, String> = mutableMapOf()
        var item: MutableMap<String, String>? = null
        var episodes: MutableMap<String, Episode> = mutableMapOf()
        var _text: MutableList<String>? = null
        var _long = 0
        val parser = xml.parsers.expat.ParserCreate(encoding)
        init {
            val p = parser
            p.StartDoctypeDeclHandler = { _, _, _, _ -> _refuse() }
            p.EntityDeclHandler = { _, _, _, _, _, _, _ -> _refuse() }
            p.ExternalEntityRefHandler = { _, _, _, _ -> _refuse() }
            p.StartElementHandler = ::_start; p.EndElementHandler = ::_end; p.CharacterDataHandler = ::_data
            p.bufferText = true
        }

        fun _refuse(): Nothing {
            throw NoFeed()
        }

        fun _start(tag: String, attrs: Map<String, String>) {
            var tag = tag
            tag = tag.lower()
            if (len(path) >= DEEP || path.isEmpty() && tag != "rss") {
                throw NoFeed()
            }
            path.add(tag)
            if (path == listOf("rss", "channel", "item")) {
                item = mutableMapOf()
            } else if (tag == "enclosure" && item != null && "enclosure" !in item!!) {
                item!!["enclosure"] = attrs.get("url", ""); item!!["type"] = attrs.get("type", "")
            } else if (tag == "itunes:image" && item == null) {
                channel.getOrPut("picture") { attrs.get("href", "") }
            }
            _text = if (tag in _FIELDS) mutableListOf() else null; _long = 0
        }

        fun _data(data: String) {
            if (_text != null && _long < TEXT) {
                _text!!.add(data)
                _long += len(data)
            }
        }

        fun _end(name: String) {
            val tag = path.last(); val inside = path.cut(0, -1)
            if (_text != null) {
                val text = "".join(_text!!)
                if (inside == listOf("rss", "channel", "item") && item != null) {
                    item!!.getOrPut(tag) { text }
                } else if (inside == listOf("rss", "channel")) {
                    channel.getOrPut(tag) { text }
                } else if (inside == listOf("rss", "channel", "image") && tag == "url") {
                    channel.getOrPut("image") { text }
                }
                _text = null
            }
            path.removeLast()
            if (inside == listOf("rss", "channel") && tag == "item" && item != null) {
                _entry(item!!)
                item = null
            }
        }

        fun _entry(d: Map<String, String>) {
            val url = anAddress(d.get("enclosure", ""))
            val kind = d.get("type", "").split("/")[0].strip().lower()
            if (url.isEmpty() || kind in listOf("video", "image", "text")) {
                return  // nothing to listen to
            }
            // without a name of its own: what stays the same when the publisher counts each request in the address
            val name = d.get("guid", "").strip() or { "${url.partition("?").first}\n${d.get("title", "").strip()}" }
            val key = hashlib.sha256(name.encode("utf-8", "replace")).hexdigest().cut(0, 32)
            if (key in episodes) {
                return
            }
            val (words, links) = notes(d.get("content:encoded") or { d.get("description") or { d.get("itunes:summary") or { "" } } })
            episodes[key] = Episode(
                key, url, line(d.get("title", "")) or { UNTITLED }, words, links, date(d.get("pubdate", "")), duration(d.get("itunes:duration", "")),
            )
            if (len(episodes) > 2 * MOST) {
                _newest()
            }
        }

        /** The feed's own order breaks a tie, and stays when it says no dates. */
        fun _newest() {
            val kept = episodes.toList().sortedBy { e -> -e.second.published }.cut(0, MOST)
            episodes = kept.toMap(mutableMapOf())
        }
    }

    // What a feed may be written in. Not whatever Python can decode: some of that is no writing, or slow
    val _WRITTEN = re.compile(
        b("""(?:utf-?8|utf-?16|us-ascii|iso-8859-\d{1,2}|windows-125\d|koi8-[ru]|shift[_-]jis|windows-31j|euc-(?:jp|kr)|gb2312|gbk|gb18030|big5)"""), re.I,
    )
    val _KNOWN = mutableSetOf("amp", "lt", "gt", "quot", "apos")

    /** The same in UTF-8, without what many feeds have and a strict reader stops at: names of HTML, a single &, control characters. */
    fun _repaired(data: ByteArray): ByteArray {
        val said = re.match(b("""\s*<\?xml[^>]{0,200}encoding\s*=\s*[\"']([\w-]{1,40})"""), data)
        var name = if (said != null && _WRITTEN.fullmatch(said.group(1)!!) != null) said.group(1)!! else b("utf-8")
        if (listOf(b("\u00ff\u00fe"), b("\u00fe\u00ff")).any { data.cut(0, 2).contentEquals(it) }) {
            name = b("utf-16")
        }
        var text = data.decode(name.decode(), "replace")

        fun known(m: re.Match): String {
            if (m[1] == null) {
                return "&amp;"
            }
            if (m[1]!!.at(0) == "#" || m[1]!! in _KNOWN) {
                return m[0]!!
            }
            return if ("${m[1]};" in html.entities.html5) html.unescape(m[0]!!) else "&amp;${m[1]};"
        }

        text = re.sub("""&(?:(#\d{1,7}|#x[0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{0,31});)?""", ::known, text)
        return re.sub("""[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]""", "", text).lstrip("\ufeff \t\r\n").encode("utf-8", "replace")
    }

    /** In pieces: the parser reads on to the end of what it was given, also after a refusal. */
    fun _parsed(data: ByteArray, encoding: String?, until: Double): _Reader {
        val r = _Reader(encoding)
        for (at in 0 until (len(data) or { 1 }) step PIECE) {
            if (time.monotonic() > until) {
                throw NoFeed()
            }
            r.parser.Parse(data.cut(at, at + PIECE), at + PIECE >= len(data))
        }
        return r
    }

    /** NoFeed when it is none, or one with a DTD, or one that takes too long. */
    fun read(data: ByteArray): Feed {
        val until = time.monotonic() + SECONDS
        var r: _Reader
        try {
            r = _parsed(data, null, until)
        } catch (e: NoFeed) {
            throw e
        } catch (e: Exception) { if (e !is xml.parsers.expat.ExpatError && e !is ValueError && e !is LookupError && e !is KeyError && e !is IndexError) throw e
            try {
                r = _parsed(_repaired(data), "utf-8", until)
            } catch (e: Exception) { if (e !is xml.parsers.expat.ExpatError && e !is ValueError && e !is LookupError && e !is KeyError && e !is IndexError) throw e
                throw NoFeed()
            }
        }
        r._newest()
        val c = r.channel
        val title = line(c.get("title", ""))
        if (title.isEmpty()) {
            throw NoFeed()
        }
        val picture = anAddress(c.get("picture", "")) or { anAddress(c.get("image", "")) }
        val about = notes(c["description"] or { c["itunes:summary"] or { "" } }).first
        val episodes = mutableListOf<Episode>(); var room = MOST_NOTES
        for (e in r.episodes.values) {
            room -= len(e.notes)
            episodes.add(if (room >= 0 || len(e.notes) <= SHORT_NOTES) e else e.copy(notes = e.notes.cut(0, SHORT_NOTES).rstrip() + "…"))
        }
        return Feed(title, line(c.get("itunes:author", "")), about, picture, episodes.toList())
    }

    /** What "Play the newest" plays: no advert of some seconds among episodes that are long. */
    fun newest(episodes: Collection<Episode>): Episode? {
        val known = episodes.filter { e -> e.duration != 0 }
        val long = known.count { e -> e.duration >= LONG } * 2 > len(known) && len(known) > 0
        return episodes.firstOrNull { e -> !(long && 0 < e.duration && e.duration < SHORT) }
    }
}
