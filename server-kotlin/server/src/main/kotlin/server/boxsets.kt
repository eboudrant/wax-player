package server

import base.*

/**
 * wax-player: box sets, several albums sold as one release (Massive Attack "Singles 90/98", The Clash "The Singles")
 *
 * Nothing in the files says that albums form a box, and a folder of singles looks like a folder of studio albums.
 * So a folder holding several albums of one artist is looked up on MusicBrainz: a release with as many CDs, the same
 * track count on each, and the same track titles is that box. The folder's albums then become one album with
 * numbered discs (server/scanner.py rebuild_albums), each disc keeping its own title.
 *
 * Results live in user.db (u.box_sets, keyed by folder), so they survive rescans; a folder whose albums change is
 * looked up again. Runs in the background after scans, before the album info pass (server/metadata.py). */
object boxsets {
    val BOX_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.box_sets (
    parent     TEXT PRIMARY KEY,           -- virtual folder holding the box's albums
    signature  TEXT NOT NULL,              -- its albums and their track counts when looked up
    status     TEXT NOT NULL,              -- found / not_found / error
    mbid       TEXT NOT NULL DEFAULT '',   -- MusicBrainz release
    title      TEXT NOT NULL DEFAULT '',
    artist     TEXT NOT NULL DEFAULT '',
    discs      TEXT NOT NULL DEFAULT '{}', -- JSON: "album folder<US>disc" -> position of that disc in the box
    fetched_at REAL NOT NULL
);
"""

    val MIN_ALBUMS = 2; var MAX_ALBUMS = 40
    val MIN_TITLE_MATCH = 0.6  // a disc matches a CD of the release when its track titles look alike on average
    val MIN_DISCS_MATCHED = 0.7  // share of the folder's discs that must match
    val RETRY_NOT_FOUND_DAYS = 30
    val RETRY_ERROR_DAYS = 1
    val VARIOUS = listOf("", "various artists", "various", "va")

    val _state = sharedMap<String, Any?>("running" to false, "done" to 0, "total" to 0, "found" to 0)
    var _retry = threading.Event()

    fun state(): Dict {
        return _state.toMutableMap()
    }

    /** The next pass also looks again at folders where nothing was found (a re-sync asked by the owner). */
    fun requestRetry() {
        _retry.set()
    }

    // ── the folder's albums ───────────────────────────────────

    /** Folders that may hold a box set: 2 to 40 albums of one artist.
     * folder -> {"artist", "discs": [(album folder, disc, [track titles in order])], "signature", "merged"}
     * "merged": its albums already make one album, by their tags or as a box found earlier.
     * "grouped": the owner put some of them in a set (server/albumsets.py): not looked up, the owner's choice stands. */
    fun candidates(): Map<String, Dict> {
        val rows = database.query(
            "SELECT folder, album, album_artist, artist, disc_no, track_no, title, path, album_id," +
            " EXISTS(SELECT 1 FROM set_discs d WHERE d.disc_key = tracks.home_key) AS grouped FROM tracks ORDER BY path",
        )
        val units: MutableMap<String, Dict> = mutableMapOf()
        for (t in rows) {
            val (unit, disc) = scanner.trackDisc(t)
            val u = units.getOrPut(unit) { dictOf("discs" to mutableMapOf<Int, MutableList<Triple<Int, String, String>>>(), "artists" to collections.Counter<String>(), "albums" to mutableSetOf<Any?>(), "tagged" to 0, "grouped" to false) }
            (u["discs"] as MutableMap<Int, MutableList<Triple<Int, String, String>>>).getOrPut(disc) { mutableListOf() }.add(Triple(t.int("track_no"), t.str("path"), t.str("title")))
            val artists = u["artists"] as Counter<String>
            artists[(t["album_artist"] or { t["artist"] }).let { it as String }.strip()] += 1
            u["tagged"] = u.int("tagged") + (if (t.str("album_artist").strip().isNotEmpty()) 1 else 0)
            (u["albums"] as MutableSet<Any?>).add(t["album_id"])
            u["grouped"] = truthy(u["grouped"]) || truthy(t["grouped"])
        }
        val byParent: MutableMap<String, MutableList<String>> = mutableMapOf()
        for (unit in units.keys) {
            val parent = unit.rpartition("/").first
            if (parent.isNotEmpty()) {
                byParent.getOrPut(parent) { mutableListOf() }.add(unit)
            }
        }
        val out: MutableMap<String, Dict> = mutableMapOf()
        for ((parent, kids) in byParent) {
            if (!(len(kids) in MIN_ALBUMS..MAX_ALBUMS)) {
                continue
            }
            val artists = kids.map { k -> scanner._artistKey(_unitArtist(units.getValue(k))) }.toMutableSet()
            if (len(artists) != 1) {
                continue
            }
            val artist = _unitArtist(units.getValue(kids[0]))
            val discs = mutableListOf<Triple<String, Int, List<String>>>()
            for (k in kids.sorted()) {
                for ((disc, tracks) in (units.getValue(k)["discs"] as Map<Int, List<Triple<Int, String, String>>>).entries.sortedBy { it.key }) {
                    discs.add(Triple(k, disc, tracks.sortedWith(compareBy({ it.first }, { it.second }, { it.third })).map { (_, _, title) -> title }))
                }
            }
            val signature = json.dumps(discs.map { (k, d, titles) -> listOf(k, d, len(titles)) })
            val merged = len(kids.flatMap { k -> units.getValue(k)["albums"] as Set<Any?> }.toMutableSet()) == 1
            out[parent] = dictOf("artist" to artist, "discs" to discs, "signature" to signature, "merged" to merged, "grouped" to kids.any { k -> truthy(units.getValue(k)["grouped"]) })
        }
        return out
    }

    /** The artist of one album of the folder, '' for a compilation: tagged "Various Artists" (or "VA", "Various"), or
     * without an album artist tag and no artist on most of its tracks. */
    fun _unitArtist(u: Dict): String {
        val artists = u["artists"] as Counter<String>
        val (name, n) = artists.mostCommon(1)[0]
        val total = artists.values.sum()
        if (name.casefold() in VARIOUS || !truthy(u["tagged"]) && n * 2 < total) {
            return ""
        }
        return name
    }

    // ── MusicBrainz ───────────────────────────────────────────

    /** 'Cd collection/Massive Attack – Singles 90-98' -> 'Singles 90-98'. */
    fun _boxName(parent: String, artist: String): String {
        var name = parent.rpartition("/").third
        if (artist.isNotEmpty()) {
            name = re.sub("""^\s*${re.escape(artist)}\s*[-–—_:]\s*""", "", name, flags = re.IGNORECASE)
        }
        name = re.sub("""^\s*[\(\[]?\d{4}[\)\]]?\s*[-–—.]?\s*""", "", name)  // a leading year
        return metadata.cleanTitle(name)
    }

    fun _search(query: String): List<Dict> {
        val url = "${metadata.MB}/release/?${urllib.parse.urlencode(dictOf("query" to query, "fmt" to "json", "limit" to 25))}"
        return (metadata.httpJson(url) as Dict).listOrNull<Dict>("releases") ?: listOf()
    }

    fun _titlesAlike(ours: List<String>, theirs: List<String>): Double {
        if (ours.isEmpty() || theirs.isEmpty()) {
            return 0.0
        }
        return ours.sumOf { a -> theirs.maxOf { b -> metadata._similar(a, b) } } / len(ours)
    }

    /** Our discs -> positions on the release's CDs, or None when they are not that release.
     * Each disc goes to a CD with the same number of tracks and alike titles. */
    fun match(discs: List<Triple<String, Int, List<String>>>, release: Dict): Map<String, Int>? {
        val media = (release.listOrNull<Dict>("media") ?: listOf()).filter { m -> truthy(m["tracks"]) }
        if (len(media) != len(discs)) {
            return null
        }
        val pairs = mutableListOf<Triple<Double, Int, Int>>()
        for ((i, x_) in discs.withIndex()) {
            val (_, _, titles) = x_
            for (m in media) {
                if (len(m.list<Dict>("tracks")) == len(titles)) {
                    pairs.add(Triple(_titlesAlike(titles, m.list<Dict>("tracks").map { t -> t.str("title", "") }), i, nearInt(m.get("position", 0))))
                }
            }
        }
        val usedDiscs = mutableSetOf<Int>(); val usedMedia = mutableSetOf<Int>(); val out = linkedMapOf<String, Int>(); var matched = 0
        for ((score, i, pos) in pairs.sortedWith(compareByDescending<Triple<Double, Int, Int>> { it.first }.thenByDescending { it.second }.thenByDescending { it.third })) {
            if (i in usedDiscs || pos in usedMedia) {
                continue
            }
            usedDiscs.add(i)
            usedMedia.add(pos)
            val (unit, disc, _) = discs[i]
            out["${s(unit)}\u001f${s(disc)}"] = pos
            matched += if (score >= MIN_TITLE_MATCH) 1 else 0
        }
        if (len(out) != len(discs) || matched < MIN_DISCS_MATCHED * len(discs)) {
            return null
        }
        return out
    }

    /** The MusicBrainz release this folder is, or None. */
    fun lookup(parent: String, cand: Dict): Dict? {
        val discs = cand["discs"] as List<Triple<String, Int, List<String>>>; val artist = cand.str("artist")
        val counts = discs.map { (_, _, titles) -> len(titles) }.sorted()
        val name = _boxName(parent, artist)
        val queries = mutableListOf<String>()
        if (artist.isNotEmpty()) {
            queries.add("artist:\"${metadata._lucene(artist)}\" AND mediums:${len(discs)}")
        }
        if (name.isNotEmpty()) {
            queries.add("release:(${metadata._lucene(name)}) AND mediums:${len(discs)}" + (if (artist.isNotEmpty()) " AND artist:\"${metadata._lucene(artist)}\"" else ""))
        }
        val seen = mutableSetOf<String>(); val shortlist = mutableListOf<Dict>()
        for (q in queries) {
            for (r in _search(q)) {
                if (r.str("id") in seen || (r.listOrNull<Dict>("media") ?: listOf()).map { m -> nearInt(m.get("track-count", 0)) }.sorted() != counts) {
                    continue
                }
                seen.add(r.str("id"))
                shortlist.add(r)
            }
        }
        // the closest title first: several pressings of a box often share the track counts
        shortlist.sortByDescending { r -> metadata._similar(r.str("title", ""), name) }
        for (r in shortlist.cut(0, 3)) {
            val full = metadata.httpJson("${metadata.MB}/release/${s(r["id"])}?${urllib.parse.urlencode(dictOf("inc" to "recordings artist-credits", "fmt" to "json"))}") as Dict
            val positions = match(discs, full)
            if (!positions.isNullOrEmpty()) {
                val credit = (full.listOrNull<Dict>("artist-credit") ?: listOf()).map { a -> a.str("name", "") + a.str("joinphrase", "") }.joinToString("").ifEmpty { artist }
                return dictOf("mbid" to r["id"], "title" to (full["title"] or { r.get("title", "") }), "artist" to credit, "discs" to positions)
            }
        }
        return null
    }

    // ── stored results ────────────────────────────────────────

    fun _store(parent: String, signature: String, status: String, found: Dict? = null) {
        var found = found
        found = found ?: dictOf()
        database.lock().hold {
            val c = database.conn()
            c.execute(
                "INSERT OR REPLACE INTO u.box_sets (parent, signature, status, mbid, title, artist, discs, fetched_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    parent,
                    signature,
                    status,
                    found.get("mbid", ""),
                    found.get("title", ""),
                    found.get("artist", ""),
                    json.dumps(found.get("discs", dictOf())),
                    time.time(),
            )
            c.commit()
        }
    }

    /** 'album folder<US>disc' -> {"parent", "title", "artist", "position"} for every box found. `c`: the library
     * connection, inside the caller's lock. */
    fun mapping(c: sqlite3.Connection): Map<String, Dict> {
        val out: MutableMap<String, Dict> = mutableMapOf()
        for (row in c.execute("SELECT parent, title, artist, discs FROM u.box_sets WHERE status = 'found'")) {
            val parent = row.str("parent"); val title = row.str("title"); val artist = row.str("artist")
            for ((key, pos) in json.loads(row.str("discs")) as Dict) {
                out[key] = dictOf("parent" to parent, "title" to title, "artist" to artist, "position" to int(pos))
            }
        }
        return out
    }

    fun toLookUp(cands: Map<String, Dict>, retry: Boolean = false): List<String> {
        val known = database.query("SELECT parent, signature, status, fetched_at FROM u.box_sets").associate { r -> r.str("parent") to r }.toMutableMap()
        val now = time.time()
        val out: MutableList<String> = mutableListOf()
        for ((parent, cand) in cands) {
            val r = known[parent]
            if (truthy(cand["grouped"])) {
                continue
            }
            if (truthy(cand["merged"]) && (r == null || r["status"] != "found")) {
                continue  // one album already (discs by their tags): nothing to look up
            }
            if (r == null || !eq(r["signature"], cand["signature"])) {
                out.add(parent)
            } else if (r["status"] == "not_found" && (retry || r.num("fetched_at") < now - RETRY_NOT_FOUND_DAYS * 86400)) {
                out.add(parent)
            } else if (r["status"] == "error" && r.num("fetched_at") < now - RETRY_ERROR_DAYS * 86400) {
                out.add(parent)
            }
        }
        return out
    }

    /** Look up the folders that may be box sets; True when the albums must be regrouped. */
    fun runPass(): Boolean {
        if (!truthy(config.METADATA_ONLINE)) {
            return false
        }
        val retry = _retry.isSet()
        _retry.clear()
        val cands = candidates()
        val todo = toLookUp(cands, retry)
        // a box whose folder no longer qualifies (another artist's album added, all but one album removed): forget it
        val foundBefore = database.query("SELECT parent FROM u.box_sets WHERE status = 'found'").map { r -> r.str("parent") }.toMutableSet()
        val stale = foundBefore.filter { p -> p !in cands }
        _state.putAll(dictOf("running" to true, "done" to 0, "total" to len(todo), "found" to 0))
        var changed = stale.isNotEmpty()
        try {
            if (stale.isNotEmpty()) {
                database.lock().hold {
                    database.conn().executemany("DELETE FROM u.box_sets WHERE parent = ?", stale.map { p -> listOf(p) })
                    database.conn().commit()
                }
            }
            for ((i_, parent) in todo.withIndex()) {
                val i = i_ + 1
                val cand = cands.getValue(parent)
                var found: Dict? = null
                var failed = false
                try {
                    found = lookup(parent, cand)
                } catch (e: Throwable) { if (e is BaseException) throw e
                    failed = true
                    print("  box set ${repr(parent)}: ${s(e)}")
                    if (parent !in foundBefore) {  // a box found earlier stays a box until MusicBrainz answers again
                        _store(parent, cand.str("signature"), "error")
                    }
                }
                if (!failed) {
                    _store(parent, cand.str("signature"), if (!found.isNullOrEmpty()) "found" else "not_found", found)
                    if (!found.isNullOrEmpty()) {
                        _state["found"] = int(_state["found"]) + 1
                    }
                    changed = changed || !found.isNullOrEmpty() || parent in foundBefore  // a box that is none any more: its albums apart again
                }
                _state["done"] = i
            }
        } finally {
            _state["running"] = false
        }
        return changed
    }
}
