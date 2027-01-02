package server

import base.*

/**
 * wax-player: album editorial from open sources, fetched after each scan
 *   1. MusicBrainz identifies the album (release group) from its artist and title: release date, type, genres, and links
 *      (Wikidata, Discogs, AllMusic, published reviews). MusicBrainz asks for at most one request per second.
 *   2. Wikidata gives the Wikipedia article in the chosen language (METADATA_LANG, then English).
 *   3. Wikipedia gives the editorial: the introduction and the prose sections (background, recording, reception...).
 *      Wikipedia text is CC BY-SA: the UI always shows the source and links to the article.
 * AllMusic is not used (no public API, scraping is against its terms); it is only linked when MusicBrainz knows the page.
 * Results are stored in user.db (u.album_info), keyed by album key, so they survive rescans. */
object metadata {
    val USER_AGENT = "wax-player/0.1 (+https://github.com/eboudrant/wax-player)"
    val MB = "https://musicbrainz.org/ws/2"
    val MIN_SCORE = 90
    val RETRY_NOT_FOUND_DAYS = 30
    val RETRY_ERROR_DAYS = 1
    var MAX_EDITORIAL_CHARS = 20000
    // When the album has no article in METADATA_LANG or English, any of these is better than nothing
    val FALLBACK_LANGS = listOf("fr", "de", "es", "it", "ja", "nl", "pt", "sv")

    // Wikipedia sections worth reading next to an album (lowercase prefixes, several languages)
    val KEEP_SECTIONS = listOf(
        "background", "recording", "production", "composition", "music", "writing", "release", "promotion", "reception",
        "critical reception", "legacy", "style", "themes", "artwork", "concept", "lyrics", "accolades", "impact",
        "genèse", "enregistrement", "accueil", "réception", "contexte", "composition", "postérité", "style musical",
    )

    val _mbLock = threading.Lock()
    var _mbLast = 0.0
    var _state: MutableMap<String, Any?> = sharedMap("running" to false, "done" to 0, "total" to 0, "current" to "", "found" to 0)
    var _trigger = threading.Event()

    fun state(): Dict {
        return _state.toMutableMap()
    }

    // ── HTTP ──────────────────────────────────────────────────

    typealias TooLong = fetching.TooLong
    val HOSTS = listOf("musicbrainz.org", "wikidata.org", "wikipedia.org", "apple.com", "deezer.com")

    /** GET JSON with the project User-Agent; retries on rate limits and server errors. `most`: a longer answer is a ValueError. */
    fun httpJson(url: String, tries: Int = 3, most: Long = fetching.MOST): Any? {
        if (!url.startsWith("https://")) {
            throw ValueError("refusing non-HTTPS URL: $url")
        }
        for (attempt in 0 until tries) {
            if (url.startsWith(MB)) {
                _mbLock.hold {  // MusicBrainz: one request per second for the whole process
                    val wait = 1.1 - (time.time() - _mbLast)
                    if (wait > 0.0) {
                        time.sleep(wait)
                    }
                    _mbLast = time.time()
                }
            }
            val req = urllib.request.Request(url, headers = dictOf("User-Agent" to USER_AGENT, "Accept" to "application/json"))
            try {
                return fetching.parsed(fetching.ask(req, most = most, hosts = HOSTS).third)  // what it is, each caller judges
            } catch (e: TooLong) {
                throw e
            } catch (e: urllib.error.HTTPError) {
                if (e.code == 404) {
                    return dictOf()
                }
                if (e.code in listOf(429, 500, 502, 503, 504) && attempt + 1 < tries) {
                    time.sleep(2 * (attempt + 1))
                    continue
                }
                throw e
            } catch (e: Exception) { if (e !is urllib.error.URLError && e !is TimeoutError && e !is ValueError && e !is fetching.Broken) throw e
                if (attempt + 1 < tries) {
                    time.sleep(2 * (attempt + 1))
                    continue
                }
                throw e
            }
        }
        return dictOf()
    }

    // ── matching ──────────────────────────────────────────────

    val _NOISE = re.compile(
        """\s*[\(\[\{][^\)\]\}]*(remaster|deluxe|edition|expanded|bonus|flac|mp3|320|web|cd|vinyl|japan|anniversary|reissue|pre-order)[^\)\]\}]*[\)\]\}]""",
        re.I,
    )

    val LONGEST_TITLE = 300  // for matching: more brackets than that take the patterns long, and no album is called so

    /** 'Colours (Japan)' -> 'Colours'; 'Moon Safari [Deluxe Edition]' -> 'Moon Safari'. */
    fun cleanTitle(title: String): String {
        var title = title
        title = title.cut(0, LONGEST_TITLE)
        var t = _NOISE.sub("", title)
        t = re.sub("""\s*-\s*(EP|Single)$""", "", t, flags = re.I)
        return " ".join(t.split()) or { title }
    }

    fun _norm(s: String): String {
        return re.sub("""[^\w]+""", " ", s.casefold()).strip()
    }

    fun _similar(a: String, b: String): Double {
        val x = _norm(a); val y = _norm(b)
        if (x.isEmpty() || y.isEmpty()) {  // "+" and "=": without words the signs are the title; "( )" is "()", and "…" is "..."
            val (p, q) = listOf(a, b).map { s -> "".join(unicodedata.normalize("NFKC", s).split()) }
            return float(p == q)
        }
        return difflib.SequenceMatcher(null, x, y).ratio()
    }

    val _YEAR = """(?:19|20)\d\d"""
    val _ROMAN = "x{0,3}(?:ix|iv|v?i{0,3})"
    val _SHORT_YEARS = re.compile("""(?<![\d-])($_YEAR|\d\d)\s*[-–/]\s*(\d\d)(?![\d-])|['’](\d\d)\b|\b(\d\d)s\b""")  // "85-92", "1985-92", "'69", "80s"

    /** Up to 39: "xiv" -> "14". What is no such number stays as it is. */
    fun _roman(said: String): String {
        if (said.isEmpty() || re.fullmatch(_ROMAN, said) == null) {
            return said
        }
        val worth = said.map { c -> mapOf('x' to 10, 'v' to 5, 'i' to 1).getValue(c) }
        return str(worth.withIndex().sumOf { (i, n) -> if (n < worth.cut(i).max()) -n else n })
    }

    /** A title with its numbers as they are written most: "10,000", "Volume V" and "Night Bus XIV" are 10000, 5 and 14. Without which of its discs it is,
     * and without the words about the edition. */
    fun _inDigits(title: String): String {
        var t = unicodedata.normalize("NFKC", cleanTitle(title)).casefold()
        t = re.sub("""(?<=\d),(?=\d{3}\b)""", "", t)
        t = re.sub("""[(\[]\s*(?:disc|disk|cd)\s*\d+\s*[)\]]|(?:\s-|,)\s*cd\s*\d+\s*$|[\s,-]+(?:disc|disk)\s*\d+\s*$""", " ", t)
        t = re.sub("""\b(vol\.?|volume|part|pt\.?|book|no\.?)\s*([ivx]+)\b""", { m -> "${s(m[1])} ${_roman(m[2]!!)}" }, t)
        return re.sub("""\b[ivx]{2,}\b""", { m -> _roman(m[0]!!) }, t)
    }

    /** The numbers that only one of the two has, both as `_in_digits` writes them. A year may be written short in a range, after an apostrophe, or as "80s". */
    fun _unlike(a: String, b: String): Pair<Set<Int>, Set<Int>> {
        val (x, y) = listOf(a, b).map { t -> re.findall("""\d{1,9}""", t).map { n -> int(n) }.toMutableSet() }
        val onlyA = (x - y).toMutableSet(); val onlyB = (y - x).toMutableSet()
        for ((text, mine, theirs) in listOf(Triple(a, onlyA, onlyB), Triple(b, onlyB, onlyA))) {
            for (short in _SHORT_YEARS.finditer(text).flatMap { m -> m.groups().filter { n -> !n.isNullOrEmpty() && len(n) == 2 }.map { n -> int(n) } }.toMutableSet() and mine) {
                val year = theirs.firstOrNull { n -> 1930 <= n && n < 2030 && n.mod(100) == short } ?: 0
                if (year != 0) {
                    mine.remove(short)
                    theirs.remove(year)
                }
            }
        }
        return Pair(onlyA, onlyB)
    }

    /** Of a series, the very same one: "Office 97" and "Office 2007" are nearly the same letters, and two albums. A year in brackets that only one of
     * them has is a word about the edition. */
    fun sameNumbers(a: String, b: String): Boolean {
        val (a_, b_) = Pair(_inDigits(a), _inDigits(b))
        val (onlyA, onlyB) = _unlike(a_, b_)
        if (onlyA.isNotEmpty() && onlyB.isNotEmpty()) {
            return false
        }
        val inBrackets = re.findall("""[(\[][^)\]]*[)\]]""", if (onlyA.isNotEmpty()) a_ else b_)
        return inBrackets.flatMap { said -> re.findall("""\b$_YEAR\b""", said).map { n -> int(n) } }.toMutableSet().containsAll(onlyA or onlyB)
    }

    /** Each title has a number that the other one lacks. One more on one side alone can be a year that somebody added. */
    fun otherNumber(a: String, b: String): Boolean {
        return _unlike(_inDigits(a), _inDigits(b)).let { (x, y) -> x.isNotEmpty() && y.isNotEmpty() }
    }

    fun _lucene(s: String): String {
        return re.sub("""([+\-&|!(){}\[\]^"~*?:\\/])""", """\\\1""", s)
    }

    val VARIOUS = listOf("various artists", "various", "va")
    // 2: compilations match only Various Artists releases or the artist their folder names. Compilations matched by an
    // older version are looked up again once (a title alone matched any album of that name).
    val MATCH_VERSION = 2
    val VARIOUS_MBID = "89ad4ac3-39f7-470e-963a-56509c546377"  // MusicBrainz's "Various Artists"

    fun _credit(rg: Dict): String {
        return (rg.get("artist-credit", listOf<Any?>()) as List<Dict>).map { a -> a.str("name", "") }.joinToString(" ")
    }

    /** The title and the artist as MusicBrainz writes them, offered where the owner corrects an album. */
    fun _names(rg: Dict): Dict {
        val artist = (rg.get("artist-credit", listOf<Any?>()) as List<Dict>).map { a -> a.str("name", "") + a.str("joinphrase", "") }.joinToString("")
        return dictOf("title" to rg.get("title", ""), "artist" to artist)
    }

    fun _searchReleaseGroups(q: String): List<Dict> {
        return (httpJson("$MB/release-group/?${urllib.parse.urlencode(dictOf("query" to q, "fmt" to "json", "limit" to 10))}") as Dict).get("release-groups", listOf<Any?>()) as List<Dict>
    }

    /** Best MusicBrainz release group for an album, or None when nothing is close enough.
     * A compilation (no album artist, or "Various Artists") only matches a release credited to Various Artists, or to an
     * artist its folder names: "fabric presents Laurent Garnier - On The Way Home" is Laurent Garnier's mix, not one of
     * the many other albums called "On The Way Home". */
    fun findReleaseGroup(title: String, artist: String, folder: String = "", year: Int = 0): Dict? {
        var title = title
        var year = year
        title = cleanTitle(title)
        var rgs: List<Dict>
        var best: Dict?
        var bestScore: Double
        if (artist.isNotEmpty() && artist.casefold() !in VARIOUS) {
            rgs = _searchReleaseGroups("releasegroup:\"${_lucene(title)}\" AND artist:\"${_lucene(artist)}\"")
            best = null; bestScore = 0.0
            for (rg in rgs) {
                val t = _similar(rg.str("title", ""), title); val c = _similar(_credit(rg), artist)
                if (otherNumber(rg.str("title", ""), title)) {
                    continue
                }
                if (nearInt(rg.get("score", 0)) >= MIN_SCORE && t >= 0.8 && c >= 0.6 && t + c > bestScore) {
                    best = rg; bestScore = t + c
                }
            }
            return best
        }

        val name = folder.rstrip("/").rpartition("/").third.replace("_", " ")  // the album's folder name, often "<artist or DJ> - <title>"
        rgs = _searchReleaseGroups("releasegroup:\"${_lucene(title)}\" AND arid:$VARIOUS_MBID")
        // the folder's words besides the title (and years): who made it
        if (year == 0) {
            val found = re.search("""\b(19[5-9]\d|20\d\d)\b""", name)  // "Foundations (2021)"
            year = if (found != null) int(found.group(1)) else 0
        }
        val words = re.findall("""[^\W_]+""", re.sub(re.escape(title), " ", name, flags = re.I)).filter { w -> !w.isdigit() }
        if (words.isNotEmpty()) {
            rgs += _searchReleaseGroups("releasegroup:\"${_lucene(title)}\" AND artist:(${words.cut(0, 8).map { w -> w.lower() }.joinToString(" ")})")
        }
        val folderWords = " ${_norm(name)} "
        best = null; bestScore = 0.0
        for (rg in rgs) {
            val credits = rg.get("artist-credit", listOf<Any?>()) as List<Dict>
            val various = credits.any { a -> a.dict("artist", dictOf())["id"] == VARIOUS_MBID || a.str("name", "").casefold() in VARIOUS }
            val named = credits.isNotEmpty() && credits.filter { a -> _norm(a.str("name", "")).isNotEmpty() }.all { a -> " ${_norm(a.str("name", ""))} " in folderWords }
            if (!(various || named) || otherNumber(rg.str("title", ""), title)) {
                continue
            }
            val t = maxOf(_similar(rg.str("title", ""), title), if (name.isNotEmpty()) _similar(rg.str("title", ""), name) else 0.0)
            var score = t + (if (named) 0.5 else 0.0)  // the artist the folder names beats the many "Various Artists" series volumes
            score += if (year != 0 && rg.str("first-release-date", "").cut(0, 4) == str(year)) 0.3 else 0.0  // same title, other year: another compilation
            if (nearInt(rg.get("score", 0)) >= MIN_SCORE && t >= 0.8 && score > bestScore) {
                best = rg; bestScore = score
            }
        }
        return best
    }

    // ── Wikipedia ─────────────────────────────────────────────

    fun _wikipediaTitle(wikidataUrl: String, langs: List<String>): Pair<String, String>? {
        val qid = wikidataUrl.rstrip("/").rsplit("/", 1).last()
        if (re.fullmatch("""Q\d+""", qid) == null) {
            return null
        }
        val data = httpJson("https://www.wikidata.org/wiki/Special:EntityData/$qid.json") as Dict
        val links = (data.dict("entities", dictOf()).values.firstOrNull() as Dict? ?: dictOf()).dict("sitelinks", dictOf())
        for (lang in langs) {
            if ("${lang}wiki" in links) {
                return Pair(lang, links.dict("${lang}wiki").str("title"))
            }
        }
        return null
    }

    /** Plain-text Wikipedia extract -> (introduction, kept sections with their sub-sections merged). */
    fun splitSections(text: String): Pair<String, List<Dict>> {
        val parts = re.split("""^(={2,})\s*(.+?)\s*\1\s*$""", text, flags = re.M)
        val lead = parts[0].strip()
        var sections: MutableList<Dict> = mutableListOf()
        var current: Dict? = null
        for (i in 1 until len(parts) step 3) {
            val level = len(parts[i]); val title = parts[i + 1].strip(); val body = parts[i + 2].strip()
            if (level == 2) {
                val keep = title.casefold().startsWith(KEEP_SECTIONS)
                current = if (keep) dictOf("title" to title, "text" to body) else null
                if (current != null) {
                    sections.add(current)
                }
            } else if (current != null && body.isNotEmpty()) {  // sub-section of a kept section
                current["text"] = "${s(current["text"])}\n\n$body".strip()
            }
        }
        sections = sections.filter { s -> truthy(s["text"]) }.toMutableList()
        var total = len(lead); val kept = mutableListOf<Dict>()
        for (s in sections) {
            if (total + len(s.str("text")) > MAX_EDITORIAL_CHARS) {
                break
            }
            kept.add(s)
            total += len(s.str("text"))
        }
        return Pair(lead, kept)
    }

    fun wikipediaArticle(lang: String, title: String): Dict {
        val params = dictOf("action" to "query", "prop" to "extracts", "explaintext" to 1, "exsectionformat" to "wiki", "titles" to title,
                  "format" to "json", "formatversion" to 2, "redirects" to 1)
        val data = httpJson("https://$lang.wikipedia.org/w/api.php?${urllib.parse.urlencode(params)}") as Dict
        val page = ((data.dict("query", dictOf())["pages"] or { listOf(dictOf()) }) as List<Dict>)[0]
        val text = page.get("extract", "" as Any?)
        if (!truthy(text) || truthy(page["missing"])) {
            return dictOf()
        }
        val (lead, sections) = splitSections(text as String)
        val real = page.str("title", title)
        return dictOf(
            "wikipedia_lang" to lang,
            "wikipedia_title" to real,
            "wikipedia_url" to "https://$lang.wikipedia.org/wiki/${urllib.parse.quote(real.replace(" ", "_"))}",
            "lead" to lead,
            "sections" to sections,
        )
    }

    // ── one album ─────────────────────────────────────────────

    val LINK_TYPES = linkedMapOf("discogs" to "Discogs", "allmusic" to "AllMusic", "review" to "Review", "wikidata" to "Wikidata")

    /** Everything we can find for one album. status: found / not_found. */
    fun fetchAlbumInfo(title: String, artist: String, folder: String = "", year: Int = 0): Dict {
        val rg = findReleaseGroup(title, artist, folder, year)
        if (rg.isNullOrEmpty()) {
            return dictOf("status" to "not_found", "match" to MATCH_VERSION)
        }
        val detail = httpJson("$MB/release-group/${s(rg["id"])}?inc=url-rels+genres&fmt=json") as Dict
        val info = dictOf(
            "status" to "found",
            "match" to MATCH_VERSION,
            "mbid" to rg["id"], *
            _names(rg).pairs,
            "first_release_date" to (detail["first-release-date"] or { rg.get("first-release-date", "") }),
            "primary_type" to (detail["primary-type"] or { rg.get("primary-type", "") }),
            "genres" to (detail.get("genres", listOf<Any?>()) as List<Dict>).sortedBy { g -> -nearInt(g.get("count", 0)).toLong() }.map { g -> g.getValue("name") }.cut(0, 8),
            "links" to mutableListOf<Dict>(dictOf("type" to "MusicBrainz", "url" to "https://musicbrainz.org/release-group/${s(rg["id"])}")),
        )
        var wikidata = ""
        for (rel in detail.get("relations", listOf<Any?>()) as List<Dict>) {
            val url = rel.dict("url", dictOf()).str("resource", "")
            if (rel["type"] == "wikidata") {
                wikidata = url
            }
            if (LINK_TYPES.containsKey(rel["type"]) && url.startsWith("https://") && info.list<Dict>("links").all { link -> link["url"] != url }) {
                info.list<Dict>("links").add(dictOf("type" to LINK_TYPES[rel["type"]], "url" to url))
            }
        }
        val kept = mutableListOf<Dict>(); val seen = mutableSetOf<Any?>()
        for (link in info.list<Dict>("links")) {  // one Discogs / AllMusic link is enough; several reviews are fine
            if (link["type"] == "Review" || link["type"] !in seen) {
                kept.add(link)
                seen.add(link["type"])
            }
        }
        info["links"] = kept
        val langs = (listOf(config.METADATA_LANG, "en") + FALLBACK_LANGS).distinct().toMutableList()
        if (wikidata.isNotEmpty()) {
            val found = _wikipediaTitle(wikidata, langs)
            if (found != null) {
                info.putAll(wikipediaArticle(found.first, found.second))
            }
        }
        return info
    }

    // ── storage ───────────────────────────────────────────────

    val INFO_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_info (
    album_key   TEXT PRIMARY KEY,
    status      TEXT NOT NULL,              -- found / not_found / error
    data        TEXT NOT NULL DEFAULT '{}', -- JSON: mbid, dates, genres, links, wikipedia lead + sections
    fetched_at  REAL NOT NULL,
    error       TEXT NOT NULL DEFAULT ''
);
"""

    fun store(albumKey: String, info: Dict, error: String = "") {
        val status = if (error.isNotEmpty()) "error" else info.get("status", "not_found")
        val data = info.filter { (k, v) -> k != "status" }.associate { (k, v) -> k to v }.toMutableMap()
        database.lock().hold {
            val c = database.conn()
            c.execute(
                "INSERT INTO u.album_info (album_key, status, data, fetched_at, error) VALUES (?, ?, ?, ?, ?)" +
                " ON CONFLICT(album_key) DO UPDATE SET status = excluded.status, data = excluded.data," +
                " fetched_at = excluded.fetched_at, error = excluded.error",
                albumKey, status, json.dumps(data, ensureAscii = false), time.time(), error.cut(0, 500),
            )
            c.commit()
        }
    }

    fun getInfo(albumKey: String): Dict? {
        val rows = database.query("SELECT status, data, fetched_at FROM u.album_info WHERE album_key = ?", albumKey)
        if (rows.isEmpty()) {
            return null
        }
        return dictOf("status" to rows[0]["status"], "fetched_at" to rows[0]["fetched_at"], *(json.loads(rows[0].str("data")) as Dict).pairs)
    }

    /** The title and the artist for an album looked up before they were kept: one request, remembered. Best effort. */
    fun addNames(albumKey: String, info: Dict): Dict {
        val rg: Any?
        try {
            rg = httpJson("$MB/release-group/${s(info.getValue("mbid"))}?inc=artist-credits&fmt=json", tries = 1)
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            print("  MusicBrainz names: ${s(e)}")
            return info
        }
        database.lock().hold {
            val c = database.conn()
            c.execute(
                "UPDATE u.album_info SET data = json_set(data, '\$.title', ?, '\$.artist', ?) WHERE album_key = ? AND json_extract(data, '\$.mbid') = ?",
                *_names(rg as Dict).values.toTypedArray(), albumKey, info.getValue("mbid"),
            )
            c.commit()
        }
        return getInfo(albumKey) or { info }
    }

    fun enrich(albumId: Long): Dict? {
        val rows = database.query("SELECT id, key, title, artist, folder, year FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty()) {
            return null
        }
        val a = rows[0]
        try {
            val before = (getInfo(a.str("key")) ?: dictOf()).get("mbid", "" as Any?)
            val info = fetchAlbumInfo(a.str("title"), a.str("artist"), a.str("folder"), a.intOrNull("year") ?: 0)
            store(a.str("key"), info)
            if (info.get("mbid", "" as Any?) !in listOf("", before)) {
                labels.requestPass()  // another match has another label
            }
            if (truthy(before) && !eq(info.get("mbid", "" as Any?), before)) {
                covers.forgetAutoMusicbrainz(albumId)
            }
        } catch (e: Throwable) { if (e is BaseException) throw e
            val old = getInfo(a.str("key"))
            if (!old.isNullOrEmpty() && old["status"] == "found") {
                return old  // a failed refresh keeps the editorial found earlier
            }
            store(a.str("key"), dictOf(), error = str(e).ifEmpty { traceback.typeName(e) })
        }
        return getInfo(a.str("key"))
    }

    /** Albums never looked up, worth another try, or compilations matched before MATCH_VERSION; most recently added first. */
    fun albumsToFetch(): List<Long> {
        val now = time.time()
        val rows = database.query(
            "SELECT a.id FROM albums a LEFT JOIN u.album_info i ON i.album_key = a.key" +
            " WHERE i.album_key IS NULL OR (i.status = 'not_found' AND i.fetched_at < ?) OR (i.status = 'error' AND i.fetched_at < ?)" +
            " OR (i.status = 'found' AND (a.artist = '' OR lower(a.artist) IN ('various artists', 'various', 'va'))" +
            "     AND COALESCE(json_extract(i.data, '\$.match'), 1) < ?)" +
            " ORDER BY a.added_at DESC",
            now - RETRY_NOT_FOUND_DAYS * 86400, now - RETRY_ERROR_DAYS * 86400, MATCH_VERSION,
        )

        val arriving = scanner.arrivingAlbumIds()  // still being copied: looked up once complete (the scanner asks for a pass)
        return rows.filter { r -> r.long("id") !in arriving }.map { r -> r.long("id") }
    }

    var _again: MutableSet<Long> = mutableSetOf()  // albums the owner gave another title or artist
    val _againLock = threading.Lock()

    /** Look the album up under its new title and artist, in the background, before the others. What was found under the
     * old ones stays until then. */
    fun lookAgain(albumId: Long) {
        _againLock.hold {
            _again.add(albumId)
        }
        requestPass()
    }

    fun _lookAgainNow() {
        val ids: List<Long>
        _againLock.hold {
            ids = _again.sorted()
            _again.clear()
        }
        for (albumId in ids) {
            enrich(albumId)
            discogs.refresh(albumId)
        }
    }

    fun runPass(): Int {
        _lookAgainNow()
        val todo = albumsToFetch()
        _state.putAll(dictOf("running" to true, "done" to 0, "total" to len(todo), "found" to 0))
        try {
            for ((i, albumId) in todo.withIndex().map { (at, id) -> at + 1 to id }) {
                val info = enrich(albumId)
                if (!info.isNullOrEmpty() && info["status"] == "found") {
                    _state["found"] = _state.int("found") + 1
                }
                _state["done"] = i
                _lookAgainNow()  // corrected meanwhile: the owner is looking at it
            }
        } finally {
            _state.putAll(dictOf("running" to false, "current" to ""))
        }
        return len(todo)
    }

    fun requestPass() {
        _trigger.set()
    }

    /** Fetch editorial after each scan (the scanner calls request_pass). Passes are skipped while METADATA_ONLINE is
     * off; the setup wizard can turn it on without a restart. */
    fun startBackground() {
        fun loop() {
            while (true) {
                _trigger.wait()
                _trigger.clear()
                if (!config.METADATA_ONLINE) {
                    continue
                }
                try {
                    _lookAgainNow()
                    if (boxsets.runPass()) {  // before the album info: a box set is looked up as one album
                        scanner.rebuildAlbums()
                        database.rebuildSearchIndex()
                        scanner.refreshArt(libraries.roots(), progress = false)
                        print("  box sets: ${s(boxsets.state()["found"])} found, albums regrouped")
                    }
                    var n = runPass()
                    if (n != 0) {
                        print("  album info: looked up $n albums, ${s(_state["found"])} found")
                    }

                    labels.requestPass()  // a thread of its own: the label of the albums that MusicBrainz knows
                    discogs.requestPass()  // a thread of its own: the albums MusicBrainz gave no Discogs link for
                    n = covers.runAutoPass()  // after the info pass: it uses the MusicBrainz matches
                    if (n != 0) {
                        print("  covers: looked for $n albums, ${s(covers.autoState()["found"])} found")
                    }
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  album info pass failed: ${s(e)}")
                }
            }
        }

        threading.Thread(target = { loop() }, name = "album-info", daemon = true).start()
    }
}
