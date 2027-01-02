package server

import base.*

/**
 * wax-player: Discogs, for the link on an album's page and as a source of covers (server/covers.py)
 *
 * The link: MusicBrainz often knows the album's Discogs page (server/metadata.py keeps it). For the other albums a
 * background pass searches Discogs by artist and title, as strictly as the MusicBrainz lookup, and remembers the result
 * in user.db (u.album_discogs, keyed by album key). A link from MusicBrainz always wins.
 *
 * The API answers nothing without an account: the owner pastes a personal access token in Settings > Services. It is kept
 * in data/discogs.json (mode 0600), sent to api.discogs.com only (never to the image host, never along a redirect), and
 * never to the page or into a backup. Without a token this module does nothing but build links.
 *
 * Discogs allows 60 requests a minute, counted per address: another app on the same machine shares them. The background
 * pass stays at BACKGROUND_PER_MIN and steps back when little is left, so the cover picker always has room. */
object discogs {
    var API = "https://api.discogs.com"  // moved to a fake server in tests
    val SITE = "https://www.discogs.com"
    val PER_MIN = 55
    val BACKGROUND_PER_MIN = 30
    val LOW_REMAINING = 15  // the background pass waits a minute when Discogs says fewer requests are left than this
    val MAX_WAIT = 10  // seconds the cover picker waits for its turn before giving up
    val RETRY_NOT_FOUND_DAYS = 30
    val KEEP_OFFERED = 500  // covers whose page is known until one is picked
    val MAX_IMAGES = 6  // of a master or release: the front, then the back, the labels...

    val DISCOGS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_discogs (
    album_key  TEXT PRIMARY KEY,
    kind       TEXT NOT NULL,               -- master / release; '' = searched, nothing close enough
    discogs_id INTEGER NOT NULL DEFAULT 0,
    checked_at REAL NOT NULL
);
"""

    class DiscogsError(message: String, status: Int = 502) : Exception(message) {
        var status = status
    }

    // ── the token ─────────────────────────────────────────────

    val _lock = threading.Lock()
    @Volatile
    var _refused = false  // Discogs said no to the saved token (revoked, or made again)

    fun _file(): Path {
        return config.DATA_DIR / "discogs.json"
    }

    fun _load(): Dict {
        try {
            val d = json.loads(_file().readText())
            return if (d is Map<*, *>) d as Dict else dictOf()
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return dictOf()
        }
    }

    fun _save(d: Dict) {
        val f = _file()
        val tmp = f.withSuffix(".tmp")
        val fd = os.open(tmp, os.O_WRONLY or os.O_CREAT or os.O_TRUNC, "600".toInt(8))
        with_(os.fdopen(fd, "w")) { out ->
            json.dump(d, out)
        }
        os.replace(tmp, f)
    }

    fun configured(): Boolean {
        return truthy(_load()["token"])
    }

    /** Discogs may be asked: there is a token, and online lookups are on. */
    fun enabled(): Boolean {
        return config.METADATA_ONLINE && configured()
    }

    /** Keep a token once Discogs has accepted it. */
    fun setToken(token: String) {
        var token = token
        token = token.strip()
        if (re.fullmatch("[A-Za-z0-9_-]{20,200}", token) == null) {
            throw ValueError("this does not look like a Discogs personal access token")
        }
        val who: Dict
        try {
            who = request("/oauth/identity", token = token)
        } catch (e: DiscogsError) {
            if (e.status == 401) {
                throw ValueError("Discogs refused this token")
            }
            throw e
        }
        _lock.hold {
            _save(dictOf("token" to token, "username" to str(who.get("username", "" as Any?))))
            _refused = false
        }
        requestPass()
    }

    /** The links found so far stay. */
    fun forgetToken() {
        _lock.hold {
            _file().unlink(missingOk = true)
            _refused = false
        }
    }

    /** What the page may see: never the token. */
    fun state(): Dict {
        val d = _load()
        val on = truthy(d["token"])
        return dictOf(
            "configured" to on,
            "username" to (if (on) d.get("username", "" as Any?) else ""),
            "error" to (if (on && _refused) "Discogs refuses the saved token: make a new one and paste it here" else ""),
            "online" to config.METADATA_ONLINE,
            "search" to _pass.toMutableMap(),
        )
    }

    // ── HTTP ──────────────────────────────────────────────────

    val _rate = threading.Lock()
    var _sent: deque<Double> = deque()  // changed and read under _rate  // when the requests of the last minute were sent
    val _hold: MutableMap<String, Double> = sharedMap("all" to 0.0, "background" to 0.0)  // no request before this time (429, or little left)

    /** Take a slot of the last minute's requests; waits for one, the cover picker only MAX_WAIT seconds. */
    fun _waitTurn(background: Boolean) {
        val limit = if (background) BACKGROUND_PER_MIN else PER_MIN
        val started = time.monotonic()
        while (true) {
            val now: Double
            var until: Double
            _rate.hold {
                now = time.monotonic()
                while (_sent.isNotEmpty() && _sent[0] <= now - 60) {
                    _sent.popleft()
                }
                until = if (background) maxOf(_hold.getValue("all"), _hold.getValue("background")) else _hold.getValue("all")
                if (len(_sent) >= limit) {
                    until = maxOf(until, _sent[len(_sent) - limit] + 60)
                }
                if (until <= now) {
                    _sent.add(now)
                    return
                }
            }
            if (!background && until - started > MAX_WAIT) {
                throw DiscogsError("Discogs allows only so many requests a minute: try again in a moment", 429)
            }
            time.sleep(minOf(until - now, 1.0) + 0.01)
        }
    }

    fun _noteRemaining(headers: email.message.Message) {
        val left: Int
        try {
            left = nearInt(headers.get("X-Discogs-Ratelimit-Remaining", ""))
        } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
            return
        }
        if (left < LOW_REMAINING) {
            _rate.hold {
                _hold["background"] = time.monotonic() + 60
            }
        }
    }

    /** GET from the API as JSON; {} when there is no such thing (404). */
    fun request(path: String, params: Map<String, Any?>? = null, background: Boolean = false, token: String = ""): Dict {
        var token = token
        val saved = token.isEmpty()
        token = token.ifEmpty { str(_load().get("token", "" as Any?) ?: "") }
        if (token.isEmpty()) {
            throw DiscogsError("no Discogs token", 409)
        }
        val url = "$API$path" + (if (!params.isNullOrEmpty()) "?${urllib.parse.urlencode(params)}" else "")
        _waitTurn(background)
        val req = urllib.request.Request(url, headers = dictOf("User-Agent" to metadata.USER_AGENT, "Accept" to "application/json"))
        req.addUnredirectedHeader("Authorization", "Discogs token=$token")
        try {
            val (_, headers, got) = fetching.ask(req, follow = false)  // the token goes to Discogs only
            _noteRemaining(headers)
            val data = fetching.parsed(got or { b("{}") })
            return if (data is Map<*, *>) data as Dict else dictOf()
        } catch (e: urllib.error.HTTPError) {
            _noteRemaining(e.headers)
            if (e.code == 404) {
                return dictOf()
            }
            if (e.code == 401) {
                if (saved) {
                    _refused = true
                }
                throw DiscogsError("Discogs refuses the token: see Settings > Services", 401)
            }
            if (e.code == 429) {
                _rate.hold {
                    _hold["all"] = time.monotonic() + 60
                }
                throw DiscogsError("Discogs asks to slow down: try again in a minute", 429)
            }
            throw DiscogsError("Discogs answered with an error (${s(e.code)})")
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            throw DiscogsError("Discogs could not be reached: ${s(if (e is urllib.error.URLError) e.reason else e)}")
        }
    }

    // ── matching ──────────────────────────────────────────────

    /** 'Air (9)*' -> 'Air': Discogs numbers artists of the same name, and stars a name written another way. */
    fun _cleanArtist(name: String): String {
        return re.sub("""\s*\(\d+\)""", "", name).replace("*", "").strip()
    }

    /** A search result's title is "Artist - Title"; either may hold a " - " of its own: every way to read it. */
    fun _splits(text: String) = sequence {
        val parts = text.split(" - ")
        for (i in 1 until len(parts)) {
            yield(Pair(_cleanArtist(" - ".join(parts.cut(0, i))), " - ".join(parts.cut(i))))
        }
    }

    fun _isVarious(name: String): Boolean {
        return name.isEmpty() || name.casefold() in metadata.VARIOUS
    }

    /** The id of the result that is the album, or 0. Same rules as metadata.find_release_group: close title and artist;
     * a compilation only matches Various Artists, or an artist its folder names. */
    fun _best(results: List<Dict>, title: String, artist: String, folderWords: String, year: Int): Long {
        var best = 0L; var bestScore = 0.0
        for (r in results) {
            for ((who, what) in _splits(str(r.get("title", "" as Any?)))) {
                val t = metadata._similar(metadata.cleanTitle(what), title)
                if (t < 0.8 || metadata.otherNumber(what, title)) {
                    continue
                }
                var score: Double
                if (_isVarious(artist)) {
                    val named = metadata._norm(who).isNotEmpty() && " ${metadata._norm(who)} " in folderWords
                    if (!(_isVarious(who) || named)) {
                        continue
                    }
                    score = t + (if (named) 0.5 else 0.0)
                } else {
                    val a = metadata._similar(who, artist)
                    if (a < 0.6) {
                        continue
                    }
                    score = t + a
                }
                score += if (year != 0 && str(r.get("year", "" as Any?)) == str(year)) 0.3 else 0.0
                if (score > bestScore && str(r.get("id", "" as Any?)).isdigit()) {
                    best = long(r["id"]); bestScore = score
                }
            }
        }
        return best
    }

    /** The album's Discogs page: ("master" or "release", id), or ("", 0) when nothing is close enough. */
    fun find(title: String, artist: String, folder: String = "", year: Int = 0, background: Boolean = false): Pair<String, Long> {
        var title = title
        title = metadata.cleanTitle(title)
        if (title.strip().isEmpty()) {
            return Pair("", 0L)
        }
        val name = folder.rstrip("/").rpartition("/").third.replace("_", " ")
        val asks = mutableListOf<Dict>(dictOf("artist" to (if (_isVarious(artist)) "Various" else artist), "release_title" to title))
        if (_isVarious(artist)) {  // then with the folder's other words: who mixed or compiled it
            val words = re.findall("""[^\W_]+""", re.sub(re.escape(title), " ", name, flags = re.I)).filter { w -> !w.isdigit() }
            if (words.isNotEmpty()) {
                asks.add(dictOf("q" to " ".join(words.cut(0, 8)), "release_title" to title))
            }
        }
        for (kind in listOf("master", "release")) {  // the album first; one that was released once has no master
            val results = mutableListOf<Any?>()
            for (ask in asks) {
                results.addAll(request("/database/search", dictOf("type" to kind, "per_page" to 15, *ask.pairs), background).get("results", listOf<Any?>()) as Iterable<Any?>)
            }
            val found = _best(results as List<Dict>, title, artist, " ${metadata._norm(name)} ", year)
            if (found != 0L) {
                return Pair(kind, found)
            }
        }
        return Pair("", 0L)
    }

    // ── the album's link ──────────────────────────────────────

    /** https://www.discogs.com/master/333041-Air-Moon-Safari -> ("master", 333041); ("", 0) for anything else. */
    fun parse(url: String): Pair<String, Long> {
        val m = re.match("""https?://(?:www\.)?discogs\.com/(?:[a-z-]+/)?(master|release)/(\d+)""", url)
        return if (m != null) Pair(m.group(1)!!, long(m.group(2))) else Pair("", 0L)
    }

    /** Where the album is on Discogs: what MusicBrainz says, else what the search found. */
    fun page(albumKey: String, info: Dict? = null): Pair<String, Long> {
        var info = info
        info = if (info == null) metadata.getInfo(albumKey) else info
        for (link in (info ?: dictOf()).get("links", listOf<Any?>()) as List<Dict>) {
            if (link["type"] == "Discogs" && parse(link.str("url", "")).first.isNotEmpty()) {
                return parse(link.str("url"))
            }
        }
        val rows = database.query("SELECT kind, discogs_id FROM u.album_discogs WHERE album_key = ? AND kind != ''", albumKey)
        return if (rows.isNotEmpty()) Pair(rows[0].str("kind"), rows[0].long("discogs_id")) else Pair("", 0L)
    }

    fun pageUrl(albumKey: String, info: Dict? = null): String {
        val (kind, n) = page(albumKey, info)
        return if (kind.isNotEmpty()) "$SITE/${s(kind)}/${s(n)}" else ""
    }

    /** Search for an album (key, title, artist, folder, year) and remember the answer; whether it was found. */
    fun lookUp(album: Dict, background: Boolean = false): Boolean {
        val (kind, n) = find(album.str("title"), album.str("artist"), album.str("folder"), album.intOrNull("year") ?: 0, background)
        database.lock().hold {
            val c = database.conn()
            c.execute(
                "INSERT INTO u.album_discogs (album_key, kind, discogs_id, checked_at) VALUES (?, ?, ?, ?)" +
                " ON CONFLICT(album_key) DO UPDATE SET kind = excluded.kind, discogs_id = excluded.discogs_id, checked_at = excluded.checked_at",
                album["key"], kind, n, time.time(),
            )
            c.commit()
        }
        return kind.isNotEmpty()
    }

    /** The owner asked for the album's info again: the search too, unless MusicBrainz has the link. Best effort. */
    fun refresh(albumId: Long) {
        val rows = database.query("SELECT key, title, artist, folder, year FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty() || !enabled() || _musicbrainzLink(rows[0].str("key"))) {
            return
        }
        try {
            lookUp(rows[0])
        } catch (e: DiscogsError) {
            print("  discogs: ${s(e)}")  // what was found before stays
        }
    }

    fun _musicbrainzLink(albumKey: String): Boolean {
        return ((metadata.getInfo(albumKey) ?: dictOf()).get("links", listOf<Any?>()) as List<Dict>).any { link -> link["type"] == "Discogs" }
    }

    // ── background pass: albums MusicBrainz gave no link for ──

    val _pass: MutableMap<String, Any?> = sharedMap("running" to false, "done" to 0, "total" to 0, "found" to 0)
    var _trigger = threading.Event()

    /** Looked up on MusicBrainz already, without a Discogs link there, never searched here (or long ago); newest first. */
    fun albumsToFind(): List<Dict> {
        val rows = database.query(
            "SELECT a.id, a.key, a.title, a.artist, a.folder, a.year FROM albums a JOIN u.album_info i ON i.album_key = a.key" +
            " LEFT JOIN u.album_discogs d ON d.album_key = a.key" +
            " WHERE (d.album_key IS NULL OR (d.kind = '' AND d.checked_at < ?))" +
            " AND NOT EXISTS (SELECT 1 FROM json_each(i.data, '\$.links') l WHERE json_extract(l.value, '\$.type') = 'Discogs')" +
            " ORDER BY a.added_at DESC",
            time.time() - RETRY_NOT_FOUND_DAYS * 86400,
        )

        val arriving = scanner.arrivingAlbumIds()
        return rows.filter { r -> r.long("id") !in arriving }
    }

    /** Search for every album without a link. Stops when Discogs refuses the token or cannot be reached: the albums
     * left are searched at the next pass. */
    fun runPass(): Int {
        val todo = albumsToFind()
        _pass.putAll(dictOf("running" to true, "done" to 0, "total" to len(todo), "found" to 0))
        var failures = 0
        try {
            for ((i, album) in todo.withIndex().map { (at, a) -> at + 1 to a }) {
                if (!enabled()) {
                    break
                }
                try {
                    _pass["found"] = _pass.int("found") + (if (lookUp(album, background = true)) 1 else 0)
                    failures = 0
                } catch (e: DiscogsError) {
                    failures += 1
                    if (e.status == 401 || failures >= 3) {
                        print("  discogs: ${s(e)}")
                        break
                    }
                }
                _pass["done"] = i
            }
        } finally {
            _pass["running"] = false
        }
        return _pass.int("done")
    }

    fun requestPass() {
        _trigger.set()
    }

    /** Its own thread: the first pass takes a while, and must not hold up the album info of new music. */
    fun startBackground() {
        fun loop() {
            while (true) {
                _trigger.wait()
                _trigger.clear()
                if (!enabled()) {
                    continue
                }
                try {
                    val n = runPass()
                    if (n != 0) {
                        print("  discogs: searched for $n albums, ${s(_pass["found"])} found")
                    }
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  discogs pass failed: ${s(e)}")
                }
            }
        }

        threading.Thread(target = { loop() }, name = "discogs", daemon = true).start()
    }

    // ── covers (server/covers.py) ─────────────────────────────

    fun _hasImage(url: String): Boolean {
        return url.startsWith("https://") && !url.split("?")[0].endsWith(".gif")  // spacer.gif: no image
    }

    /** The images of a master or release, the front first. */
    fun _images(item: Dict, title: String): List<Dict> {
        val images = ((item["images"] or { listOf<Any?>() }) as List<Dict>).filter { i -> _hasImage(i.str("uri", "")) }.toMutableList()
        images.sortBy { i -> i["type"] != "primary" }
        val out: MutableList<Dict> = mutableListOf()
        for ((n, i) in images.cut(0, MAX_IMAGES).withIndex().map { (at, i) -> at + 1 to i }) {
            val size = if (truthy(i["width"]) && truthy(i["height"])) "${s(i["width"])} × ${s(i["height"])}" else ""
            val thumb = i.str("uri150", "")
            out.add(
                dictOf(
                    "source" to "discogs",
                    "label" to (if (n == 1) title else "Image $n"),
                    "detail" to size,
                    "thumb" to (if (_hasImage(thumb)) thumb else i.getValue("uri")),
                    "url" to i.getValue("uri"),
                ),
            )
        }
        return out
    }

    fun _detail(vararg parts: Any?): String {
        return parts.filter { p -> truthy(p) }.map { p -> str(p) }.joinToString(" · ")
    }

    val _from: MutableMap<String, String> = sharedMap()  // the picture of a cover that was offered -> "release/123" or "master/123", where it stands

    fun _offered(found: List<Dict>, pages: List<String>): List<Dict> {
        for ((c, where) in found.zip(pages)) {  // as long as each other: both cut alike
            _from.pop(c.str("url"), null)
            _from[c.str("url")] = where
        }
        for (old in _from.keys.toList().cut(0, -KEEP_OFFERED)) {
            _from.pop(old, null)
        }
        return found
    }

    /** Where a cover stands that was picked: `ref` as the picker named it. "" when that is not known any more (a restart meanwhile). */
    fun coverPage(ref: String): String {
        val m = re.fullmatch("""discogs:((?:release|master)/\d{1,12})""", ref)
        return if (m != null) m.group(1)!! else _from.get(ref, "")
    }

    /** The page to name beside the cover that an album shows, "" when it is not from Discogs: the cover's own, else the album's, else Discogs.
     * Known by its picture: a set shows the cover that was picked for one of its discs. */
    fun credit(albumKey: String, artHash: String?): String {
        val rows = database.query(
            "SELECT album_key, url FROM u.album_covers WHERE digest = ? AND digest != '' AND source = 'discogs' ORDER BY album_key != ? LIMIT 1",
            artHash, albumKey,
        )
        if (rows.isEmpty()) {
            return ""
        }
        val ref = rows[0].str("url")
        val where = if (ref.startsWith("discogs:")) coverPage(ref) else ""
        return if (where.isNotEmpty()) "$SITE/$where" else pageUrl(rows[0].str("album_key")).ifEmpty { SITE }
    }

    /** Covers of the album's Discogs page: its images, then the front of each pressing. Typed words, or an album
     * Discogs does not seem to have: what a search finds. */
    fun covers(album: Dict, query: String, limit: Int): List<Dict> {
        val (kind, n) = if (query.isNotEmpty()) Pair("", 0L) else page(album.str("key"))
        var out: MutableList<Dict> = mutableListOf()
        var pages: MutableList<String> = mutableListOf()
        if (kind.isNotEmpty()) {
            val item = request("/${s(kind)}s/${s(n)}")
            out = _images(item, item.str("title", "")).toMutableList()
            pages = MutableList(len(out)) { "${s(kind)}/${s(n)}" }
            if (kind == "master" && item.isNotEmpty()) {
                for (v in request("/masters/${s(n)}/versions", dictOf("per_page" to 50)).get("versions", listOf<Any?>()) as List<Dict>) {
                    if (_hasImage(v.str("thumb", "")) && str(v.get("id", "" as Any?)).isdigit()) {
                        val detail = _detail(str(v.get("released", "" as Any?)).cut(0, 4), v["country"], v["format"])
                        // the list has small images only: the full one is asked for when the owner picks it (image_of)
                        out.add(dictOf("source" to "discogs", "label" to v.get("title", "" as Any?), "detail" to detail, "thumb" to v["thumb"], "url" to "discogs:release/${s(v["id"])}"))
                        pages.add("release/${s(v["id"])}")
                    }
                }
            }
            if (out.isNotEmpty()) {
                return _offered(out.cut(0, limit), pages.cut(0, limit))
            }
        }
        val words = query.ifEmpty { "${s(if (_isVarious(album.str("artist"))) "" else album["artist"])} ${metadata.cleanTitle(album.str("title"))}" }
        for (r in request("/database/search", dictOf("type" to "release", "q" to words.strip(), "per_page" to limit)).get("results", listOf<Any?>()) as List<Dict>) {
            if (_hasImage(r.str("cover_image", ""))) {
                val thumb = r.str("thumb", "")
                val formats = ", ".join(((r["format"] or { listOf<Any?>() }) as Iterable<Any?>).distinct())
                out.add(
                    dictOf(
                        "source" to "discogs",
                        "label" to r.get("title", "" as Any?),
                        "detail" to _detail(r["year"], r["country"], formats),
                        "thumb" to (if (_hasImage(thumb)) thumb else r["cover_image"]),
                        "url" to r["cover_image"],
                    ),
                )
                pages.add(if (str(r.get("id", "" as Any?)).isdigit()) "release/${s(r["id"])}" else "")
            }
        }
        return _offered(out.cut(0, limit), pages.cut(0, limit))
    }

    /** The image address of a pressing picked from the list ("discogs:release/123"). */
    fun imageOf(ref: String): String {
        val m = re.fullmatch("""discogs:release/(\d+)""", ref)
        val images = if (m != null) _images(request("/releases/${s(m.group(1))}"), "") else listOf()
        if (images.isEmpty()) {
            throw DiscogsError("this pressing has no image", 404)
        }
        return images[0].str("url")
    }
}
