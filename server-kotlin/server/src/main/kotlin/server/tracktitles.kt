package server

import base.*
import kotlin.math.abs

/**
 * wax-player: an album's track titles from MusicBrainz, by hand
 *
 * Some files say nothing useful in their tags ("Track 01"). An admin asks for the editions of one album, picks one, sees the old and the new titles
 * and keeps them. Nothing here runs by itself, and music files are never written.
 *
 * A kept title is a row in user.db (u.track_edits), by the track's path: it survives scans, goes along with a renamed file and with a backup.
 * scanner.rebuild_albums lays it over the tag (tracks.edit_title); the tag stays as read, and is what albums, copies and moved files are compared by.
 * What is shown is read through database.TITLE.
 *
 * Asked of MusicBrainz: the editions of the album it was matched with (one request), else a search by title, artist and number of tracks (and one or
 * two more). Nothing else is sent: the lengths are compared here. The answer stays in memory, so picking and keeping ask nothing. */
object tracktitles {
    val TITLES_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.track_edits (
    track_path TEXT PRIMARY KEY,
    title      TEXT NOT NULL,
    source     TEXT NOT NULL,               -- the edition at MusicBrainz
    edited_at  REAL NOT NULL
);
"""

    val FIT_SECONDS = 3.0
    val MAX_TEXT = 300
    var MAX_TRACKS = 1000  // of an album that can be looked up
    val MAX_ANSWER = 5_000_000  // bytes
    var MAX_SHOWN = 12  // lines to choose from: editions with the very same titles are one
    var MAX_COMPARED = 10_000  // our tracks times theirs, to look for a better order by the lengths
    var MAX_COMPARED_ALL = 500_000  // the same for all editions together: nothing else runs for long meanwhile
    val GROUPS = 2  // albums of that name that are looked at after a search
    val KEEP_SECONDS = 1800
    var WAIT_SECONDS = 10.0  // for the search before
    val KEEP_ALBUMS = 4

    val _ID = re.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")  // a number of MusicBrainz

    val _finding = threading.Lock()  // one search at a time
    val _lock = threading.Lock()  // around what is kept in memory
    val _found: MutableMap<Long, Dict> = mutableMapOf()  // album id -> {"at", "editions": {id: {track id: title}}, "files": {track id: its file}}
    val _before: MutableMap<Long, Pair<Map<String, List<Any?>>, List<List<Any?>>>> = mutableMapOf()  // album id -> the files and the rows before the last change: Undo

    /** Shown to the owner as is. `why` is for a client: busy, offline, off, old, or "" for what was asked wrongly. */
    class TitlesError(message: String, why: String = "") : ValueError(
            message) {
        var why = why
    }

    // ── used by the scanner ───────────────────────────────────

    fun load(c: sqlite3.Connection): Map<String, String> {
        return c.execute("SELECT track_path, title FROM u.track_edits").associate { r -> r.str("track_path") to r.str("title") }.toMutableMap()
    }

    /** The folders of tracks that do not show their kept title, or still one that went along with its file: grouped again, they are right. */
    fun behind(): Set<String> {
        val rows = database.query(
            "SELECT DISTINCT t.folder FROM tracks t LEFT JOIN u.track_edits e ON e.track_path = t.path" +
            " WHERE t.edit_title IS NOT CASE WHEN e.title != COALESCE(t.title, '') THEN e.title END",
        )
        return rows.map { r -> r.str("folder") }.toMutableSet()
    }

    // ── asking ────────────────────────────────────────────────

    fun _ask(what: String, vararg params: Pair<String, Any?>): Dict {
        val answer: Any?
        try {
            answer = metadata.httpJson("${metadata.MB}/$what?${urllib.parse.urlencode(dictOf(*params, "fmt" to "json"))}", tries = 3, most = MAX_ANSWER.toLong())
        } catch (e: Throwable) {
            if (e is urllib.error.HTTPError) {
                throw TitlesError("MusicBrainz is busy", "busy")
            } else if (e is http.client.HTTPException || e is fetching.Broken) {  // the line went in the middle of the answer
                throw TitlesError("MusicBrainz is busy", "busy")
            } else if (e is OSError) {
                throw TitlesError("No internet", "offline")
            } else if (e is ValueError || e is RuntimeError) {  // RecursionError
                throw TitlesError("MusicBrainz gave an answer that cannot be read", "busy")
            } else throw e
        }
        return if (answer is Map<*, *>) answer as Dict else dictOf()
    }

    fun _isId(v: Any?): Boolean {
        return (v is String) && _ID.fullmatch(v) != null
    }

    /** What stands there as a list of objects: an answer from outside may have anything in it. */
    fun _list(d: Any?, name: String): List<Dict> {
        val found = if (d is Map<*, *>) d[name] else null
        return if (found is List<*>) found.filterIsInstance<Map<*, *>>().map { x -> x as Dict } else listOf()
    }

    /** One line of text, as the library writes its own. */
    fun _text(v: Any?): String {
        var v = v
        if (v !is String) {
            return ""
        }
        v = v.cut(0, MAX_TEXT * 4).chars_.map { c -> if (unicodedata.category(c) in listOf("Cc", "Cs", "Zl", "Zp")) " " else c }.joinToString("")  // Cs: half a sign
        return unicodedata.normalize("NFC", " ".join(v.split())).cut(0, MAX_TEXT)
    }

    /** Of an album with many editions MusicBrainz says some at a time. */
    fun _editionsOf(group: String, pages: Int): List<Dict> {
        val out: MutableList<Dict> = mutableListOf()
        for (_ in 0 until pages) {
            val answer = _ask("release", "release-group" to group, "inc" to "recordings media", "limit" to 100, "offset" to len(out))
            val page = _list(answer, "releases")
            out += page
            if (page.isEmpty() || len(out) >= _number(answer["release-count"])) {
                break
            }
        }
        return out
    }

    /** The albums of that name, those with an edition of as many tracks first. */
    fun _search(title: String, artist: String, tracks: Int): List<String> {
        var title = title

        title = metadata.cleanTitle(title)
        val words = mutableListOf("release:\"${metadata._lucene(title)}\"")
        if (artist.isNotEmpty()) {
            val various = artist.casefold() in metadata.VARIOUS
            words.add(if (various) "arid:${metadata.VARIOUS_MBID}" else "artist:\"${metadata._lucene(artist)}\"")
        }
        val groups: MutableMap<String, Boolean> = mutableMapOf()
        for (r in _list(_ask("release", "query" to " AND ".join(words), "limit" to 25), "releases")) {
            val group = r["release-group"]
            val i = if (group is Map<*, *>) group["id"] else null
            if (_isId(i)) {
                groups[i as String] = (groups[i] ?: false) || eq(r["track-count"], tracks)
            }
        }
        return groups.keys.sortedBy { i -> !groups.getValue(i) }.cut(0, GROUPS)  // else as MusicBrainz has them: the best first
    }

    // ── reading an edition ────────────────────────────────────

    fun _number(v: Any?): Int {
        return if ((v is Int || v is Long) && long(v) >= 0 && long(v) < 100_000_000) int(v) else 0
    }

    /** One edition, from MusicBrainz's words to ours. None without its number or a title. */
    fun _edition(r: Dict): Dict? {
        val tracks = mutableListOf<Dict>(); val formats = mutableListOf<String>()
        for ((at_, medium) in _list(r, "media").withIndex()) {
            val at = at_ + 1
            val kind = _text(medium["format"])
            if (kind.isNotEmpty() && kind !in formats) {
                formats.add(kind)
            }
            for ((n_, t) in _list(medium, "tracks").withIndex()) {
                val n = n_ + 1
                val length = _number(t["length"])
                tracks.add(
                    dictOf("disc" to (_number(medium["position"]) or { at }), "no" to (_number(t["position"]) or { n }), "title" to _text(t["title"]), "length" to truediv(length, 1000)),
                )
            }
        }
        if (!_isId(r["id"]) || !tracks.any { t -> truthy(t["title"]) } || len(tracks) > MAX_TRACKS) {
            return null
        }
        val date = _text(r["date"]).cut(0, 4)
        val event = _list(r, "release-events").firstOrNull() ?: dictOf()
        val area = event["area"]
        return dictOf(
            "id" to r["id"],
            "year" to (if (date.isdecimal() && date.isascii() && len(date) == 4) int(date) else 0),
            "country" to (if (area is Map<*, *>) _text(area["name"]).strip("[]") else ""),   // "[Worldwide]"
            "format" to " + ".join(formats.cut(0, 3)),
            "tracks" to tracks,
        )
    }

    // ── which of their tracks is which of ours ────────────────

    /** None: one of the two lengths is not known. */
    fun _fits(ours: Dict, theirs: Dict): Boolean? {
        if (!truthy(ours["duration"]) || !truthy(theirs["length"])) {
            return null
        }
        return abs(ours.num("duration") - theirs.num("length")) <= FIT_SECONDS
    }

    fun _byNumber(ours: List<Dict>, theirs: List<Dict>): List<Dict?> {
        val at: Map<Pair<Int, Int?>, Dict> = theirs.associate { t -> Pair<Int, Int?>(t.int("disc"), t.int("no")) to t }
        val mine = ours.map { t -> Pair<Int, Int?>(int(t["disc_no"] or { 1 }), t.intOrNull("track_no")) }
        return if (len(mine.toMutableSet()) == len(mine)) mine.map { n -> at[n] } else List(len(ours)) { null }
    }

    /** The most pairs that are as long, both in their order: for an edition with other tracks in between. */
    fun _byLength(ours: List<Dict>, theirs: List<Dict>): List<Dict?> {
        val n = len(ours); val m = len(theirs)
        val best = (0 until n + 1).map { _ -> IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                best[i][j] = maxOf(best[i + 1][j], best[i][j + 1], if (_fits(ours[i], theirs[j]) == true) best[i + 1][j + 1] + 1 else 0)
            }
        }
        val out: MutableList<Dict?> = MutableList(n) { null }
        var j = 0; var i = j
        while (i < n && j < m) {
            if (best[i][j] == best[i + 1][j]) {
                i += 1
            } else if (best[i][j] == best[i][j + 1]) {
                j += 1
            } else {
                val (outi_, i_, j_) = Triple(theirs[j], i + 1, j + 1); out[i] = outi_; i = i_; j = j_
            }
        }
        return out
    }

    /** For each of our tracks the one of the edition: by disc and number, in the order they stand when there are as many, or by length,
     * whichever has the most that are as long. The first of these wins when two are as good. Not `compare`: without the last of them. */
    fun pair(ours: List<Dict>, theirs: List<Dict>, compare: Boolean = true): List<Dict?> {
        val ways: MutableList<List<Dict?>> = mutableListOf(_byNumber(ours, theirs))
        if (len(ours) == len(theirs)) {
            ways.add(theirs.toMutableList())
        }

        fun good(way: List<Dict?>): Pair<Int, Int> {
            return Pair(ours.zip(way).count { (o, t) -> !t.isNullOrEmpty() && _fits(o, t) == true }, way.count { t -> t != null })
        }

        if (compare && ways.maxOf { w -> good(w).first } < len(ours) && len(ours) * len(theirs) <= MAX_COMPARED) {
            val other = _byLength(ours, theirs)
            if (good(other).first > ways.maxOf { w -> good(w).first }) {
                return other
            }
        }
        return ways.maxWith(compareBy({ good(it).first }, { good(it).second }))
    }

    /** One line to choose: an edition, with those that have the very same titles. */
    fun _shown(ours: List<Dict>, same: List<Dict>, compare: Boolean = true): Dict {
        val edition = same[0]
        val titles = mutableListOf<Dict>()
        for ((o, t) in ours.zip(pair(ours, edition.list<Dict>("tracks"), compare))) {
            val new = if (!t.isNullOrEmpty()) t["title"] else ""
            titles.add(
                dictOf(
                    "track" to o["id"], "disc" to (o["disc_no"] or { 1 }), "no" to o["track_no"], "old" to (o["title"] or { "" }), "new" to new,
                    "duration" to (o["duration"] or { 0 }), "length" to (if (!t.isNullOrEmpty()) t["length"] else 0), "fits" to (if (!t.isNullOrEmpty()) _fits(o, t) else null), "same" to (new == (o["title"] or { "" })),
                ),
            )
        }
        val known = edition.list<Dict>("tracks").any { t -> truthy(t["length"]) }
        val years = same.filter { e -> truthy(e["year"]) }.map { e -> e.int("year") }
        return dictOf(
            "id" to edition["id"],
            "editions" to len(same),
            "from" to (years.minOrNull() ?: 0),
            "to" to (years.maxOrNull() ?: 0),
            "country" to (if (len(same) == 1) edition["country"] else ""),
            "format" to (if (len(same) == 1) edition["format"] else ""),
            "track_count" to len(edition.list<Dict>("tracks")),
            "fits" to (if (known) titles.count { t -> t["fits"] == true } else null),
            "changes" to titles.count { t -> truthy(t["new"]) && !truthy(t["same"]) },
            "first" to edition.list<Dict>("tracks").filter { t -> truthy(t["title"]) }.map { t -> t["title"] }.cut(0, 4),
            "titles" to titles,
        )
    }

    // signs that editions write in two ways: no other title
    val _SIGNS: Map<Char, String> = mapOf('’' to "'", '‘' to "'", '“' to "\"", '”' to "\"", '‐' to "-", '‑' to "-", '–' to "-", '…' to "...")

    fun _choices(ours: List<Dict>, releases: List<Dict>): List<Dict> {
        val same: MutableMap<List<Any?>, MutableList<Dict>> = mutableMapOf()
        for (e in releases.mapNotNull { r -> val e = _edition(r); if (!e.isNullOrEmpty()) e else null }) {
            same.getOrPut(e.list<Dict>("tracks").map { t -> Triple(t["disc"], t["no"], t.str("title").map { c -> _SIGNS[c] ?: c.toString() }.joinToString("")) }.toList()) { mutableListOf() }.add(e)
        }
        for (es in same.values) {
            val written = Counter(es.map { e -> e.list<Dict>("tracks").map { t -> t["title"] }.toList() })
            // one that tells the lengths speaks for them, written as most of them are
            es.sortWith(compareBy<Dict>({ e -> -e.list<Dict>("tracks").count { t -> truthy(t["length"]) } }, { e -> -written[e.list<Dict>("tracks").map { t -> t["title"] }.toList()] }))
        }
        val out = mutableListOf<Dict>(); var compared = 0
        for (es in same.values.sortedByDescending { len(it) }) {  // what most editions say first
            compared += len(ours) * len(es[0].list<Dict>("tracks"))
            out.add(_shown(ours, es, compared <= MAX_COMPARED_ALL))
        }
        // the most that fit; those that tell no lengths after them; then as many tracks as ours, and what most editions say
        out.sortWith(compareBy<Dict>({ s -> s["fits"] == null }, { s -> -(s.intOrNull("fits") ?: 0) }, { s -> s.int("track_count") != len(ours) }, { s -> -s.int("editions") }, { s -> s.int("from").let { if (it != 0) it else 9999 } }))
        return out.filter { s -> s.list<Dict>("titles").any { t -> truthy(t["new"]) } }.cut(0, MAX_SHOWN)
    }

    // ── for the page ──────────────────────────────────────────

    fun _tracks(albumId: Long): List<Dict> {
        val rows = database.query(
            "SELECT t.id, t.path, ${database.TITLE} AS title, t.title AS tag, t.duration, t.album_disc AS disc_no, ${database.TRACK_NO} AS track_no" +
            " FROM tracks t WHERE t.album_id = ? ORDER BY t.album_disc, ${database.TRACK_NO}, t.path",
            albumId,
        )
        if (rows.isEmpty()) {
            throw KeyError("album not found")
        }
        return rows
    }

    /** The editions of an album, the best first, each with its titles beside ours. `title` and `artist`: other words, typed by the person. */
    fun find(albumId: Long, title: Any? = "", artist: Any? = ""): Dict {
        val (title_, artist_) = Pair(_text(title), _text(artist))
        val album = database.query("SELECT key, title, artist FROM albums WHERE id = ?", albumId)
        if (album.isEmpty()) {
            throw KeyError("album not found")
        }
        val ours = _tracks(albumId)
        if (!truthy(config.METADATA_ONLINE)) {
            throw TitlesError("This server does not look anything up online", "off")
        }
        if (len(ours) > MAX_TRACKS) {
            throw TitlesError("this album has too many tracks to look up")
        }
        if (!_finding.acquire(timeout = WAIT_SECONDS)) {  // the same person, perhaps, who closed the window and opened it again
            throw TitlesError("Another album is being looked up", "busy")
        }
        var found: List<Dict>
        try {
            found = listOf()
            val info = if (title_.isNotEmpty() || artist_.isNotEmpty()) null else metadata.getInfo(album[0].str("key"))
            if (!info.isNullOrEmpty() && info["status"] == "found" && _isId(info["mbid"])) {
                found = _choices(ours, _editionsOf(info.str("mbid"), 3))
            }
            if (found.isEmpty()) {
                val words = if (title_.isNotEmpty() || artist_.isNotEmpty()) Pair(title_, artist_) else Pair(album[0].str("title"), album[0].str("artist"))
                if (words.first.isNotEmpty()) {
                    val releases = _search(words.first, words.second, len(ours)).flatMap { g -> _editionsOf(g, 2) }
                    found = _choices(ours, releases)
                }
            }
        } finally {
            _finding.release()
        }
        val kept = found.associate { s -> s.str("id") to s.list<Dict>("titles").filter { t -> truthy(t["new"]) }.associate { t -> t.long("track") to t.str("new") }.toMutableMap() }.toMutableMap()
        _lock.hold {
            _found.remove(albumId)
            _found[albumId] = dictOf("at" to time.monotonic(), "editions" to kept, "files" to ours.associate { t -> t.long("id") to _file(t) }.toMutableMap())
            for (old in _found.keys.toList().cut(0, -KEEP_ALBUMS)) {
                _found.remove(old)
            }
        }
        return dictOf("editions" to found)
    }

    /** The file that a track is now. Another may get its name, and with it the track's id, while somebody compares titles. */
    fun _file(t: Dict): List<Any?> {
        return listOf(t["path"], t["tag"], t["duration"])
    }

    fun _ids(v: Any?): Set<Long> {
        if (v !is List<*> || len(v) > MAX_TRACKS || v.any { i -> (i is Boolean) || (i !is Int && i !is Long) }) {
            throw TitlesError("tracks are a list of numbers")
        }
        return v.map { i -> long(i) }.toMutableSet()
    }

    /** {"edition", "tracks": [ids]}: these tracks get the titles of that edition, as `find` showed them; {"files": true or [ids]}: back to
     * the files' own; {"undo": true}: as it was before the last change. */
    fun save(albumId: Long, body: Dict) {
        val ours = _tracks(albumId).associate { t -> t.long("id") to t }.toMutableMap()
        if (body["undo"] == true) {
            return _keep(albumId, ours, null)
        }
        var which: Set<Long>
        if ("files" in body) {
            which = if (body["files"] == true) ours.keys.toSet() else _ids(body["files"]) intersect ours.keys
            return _keep(albumId, ours, which.associate { i -> ours.getValue(i).str("path") to Pair("", "") }.toMutableMap())
        }
        which = _ids(body["tracks"])
        val edition = body["edition"]
        val kept: Dict?
        val titles: Map<Long, String>?
        _lock.hold {
            kept = _found[albumId]
            titles = if (!kept.isNullOrEmpty() && (edition is String) && time.monotonic() - kept.num("at") < KEEP_SECONDS) (kept["editions"] as Map<String, Map<Long, String>>)[edition] else null
        }
        if (titles == null) {
            throw TitlesError("Look for the titles once more", "old")
        }
        which = which intersect (titles.keys intersect ours.keys)
        if (which.any { i -> _file(ours.getValue(i)) != (kept!!["files"] as Map<Long, List<Any?>>)[i] }) {
            throw TitlesError("The files changed: look for the titles once more", "old")
        }
        val new = which.associate { i -> ours.getValue(i).str("path") to Pair(titles.getValue(i), edition as String) }.toMutableMap()
        if (new.isEmpty()) {
            throw TitlesError("nothing to change")
        }
        _keep(albumId, ours, new)
    }

    /** `new`: path -> (title, edition), a title of "" for the file's own. None: Undo. */
    fun _keep(albumId: Long, ours: Map<Long, Dict>, new: Map<String, Pair<String, String>>?) {
        val tags = ours.values.associate { t -> t.str("path") to (t["tag"] or { "" }) }.toMutableMap()
        val files = ours.values.associate { t -> t.str("path") to _file(t) }.toMutableMap()
        val key: String
        database.lock().hold {
            val c = database.conn()
            val rows = c.execute("SELECT track_path, title, source, edited_at FROM u.track_edits").filter { r -> r.str("track_path") in tags }.associate { r -> r.str("track_path") to ArrayList<Any?>(r as List<Any?>) }.toMutableMap()
            val before: Pair<Map<String, List<Any?>>, List<List<Any?>>>?
            _lock.hold {
                before = _before.remove(albumId)
                if (new == null && before == null) {
                    throw TitlesError("there is nothing to undo")
                }
                if (new != null) {
                    _before[albumId] = Pair(files, new.keys.map { p -> (listOf<Any?>(p) + (rows[p] ?: listOf(p, "", "", 0.0)).drop(1)) })
                    for (old in _before.keys.toList().cut(0, -KEEP_ALBUMS)) {
                        _before.remove(old)
                    }
                }
            }
            val put: List<List<Any?>>
            if (before != null && new == null) {
                put = before.second.filter { r -> files[r[0] as String] == before.first.getValue(r[0] as String) }  // one whose file is another now stays as it is
            } else {
                put = (new ?: mapOf()).map { (p, x_) -> val (title, source) = x_; listOf(p, title, source, time.time()) }
            }
            c.executemany("DELETE FROM u.track_edits WHERE track_path = ?", put.map { r -> listOf(r[0]) })
            c.executemany("INSERT INTO u.track_edits VALUES (?, ?, ?, ?)", put.filter { r -> truthy(r[1]) && r[1] != tags.getValue(r[0] as String) })
            c.commit()
            key = (c.execute("SELECT key FROM albums WHERE id = ?", albumId).fetchone() ?: throw TypeError("'NoneType' object is not subscriptable")).str("key")
        }
        scanner.rebuildAlbums(only = if (albumsets.setIdOf(key).isNotEmpty()) albumsets.discsIn(key) else mutableSetOf(key))
        database.rebuildSearchIndex()
        player.namesChanged()
    }
}
