package server

import base.*
import kotlin.math.abs
import server.scanner._artistKey
import server.scanner._loose
import server.scanner.albumFolder

/**
 * wax-player: albums the owner grouped by hand into one multi-disc album ("sets")
 *
 * The scanner joins discs when their folders, titles or MusicBrainz say so (server/scanner.py, server/boxsets.py). Discs
 * with titles of their own stay apart, as nothing sure says that they belong together: the owner can group them.
 *
 * A set is the owner's data, in user.db: u.album_sets (title, artist, year, cover) and u.album_set_discs (its discs, by
 * album key, in order, with a name each). Nothing of a disc is rewritten: rebuild_albums works out every track's album
 * as before (tracks.home_key), then lays the sets over the result. The albums of a set leave the `albums` table for
 * `set_discs`, their tracks go to the set's album, and their own data (tags, likes, cover, info, Discogs link,
 * loudness, plays and listens) stays under their own keys. Ungrouping only takes the layer away.
 * - The set has tags, a like, a cover and info of its own, under its own key. It starts with the discs' tags together.
 * - What the owner added to the set (a tag, a like) goes to its discs when they leave it.
 * - A disc whose folder is gone keeps its place, and is back with its folder.
 * - A set taken apart is kept (`ungrouped`), so Undo brings it back as it was.
 * - A set can be one disc ("merged"): u.album_set_tracks then says the number of each of its tracks, 1 to n, by the file. It is one album
 *   everywhere: one list, one level, its own name in History. The discs, their order and their names are kept for the way back. One album
 *   alone can be such a set, when it has several discs. A file that is away keeps its number; one that came since goes to the end.
 *
 * Suggestions (likely sets) come from folders, never from equal titles: those are nearly always copies. */
object albumsets {
    val SET_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_sets (
    id        TEXT PRIMARY KEY,            -- random: the set's album key is made from it
    title     TEXT NOT NULL,
    artist    TEXT NOT NULL,
    year      INTEGER NOT NULL DEFAULT 0,
    cover     TEXT NOT NULL DEFAULT '',    -- key of the disc whose cover is the set's ('': the first one with a cover)
    inherited TEXT NOT NULL DEFAULT '{}',  -- JSON: the tags and who liked a disc (profiles; true before them)
    created   REAL NOT NULL,
    ungrouped REAL NOT NULL DEFAULT 0      -- when the owner took it apart (0: in use)
);
CREATE TABLE IF NOT EXISTS u.album_set_discs (
    set_id   TEXT NOT NULL,
    disc_key TEXT NOT NULL,                -- album key of the disc
    position INTEGER NOT NULL,
    name     TEXT NOT NULL DEFAULT '',     -- shown next to "Disc 3"
    title    TEXT NOT NULL DEFAULT '',     -- the album's own title, to name a disc that is not in the library now
    PRIMARY KEY (set_id, disc_key)
);
CREATE INDEX IF NOT EXISTS u.album_set_discs_key ON album_set_discs(disc_key);
CREATE TABLE IF NOT EXISTS u.album_set_tracks (  -- only for a set made one disc
    set_id     TEXT NOT NULL,
    track_path TEXT NOT NULL,
    position   INTEGER NOT NULL,           -- the number it shows
    PRIMARY KEY (set_id, track_path)
);
CREATE INDEX IF NOT EXISTS u.album_set_tracks_path ON album_set_tracks(track_path);
CREATE TABLE IF NOT EXISTS u.set_refusals (
    place   TEXT PRIMARY KEY,              -- folder the owner said is not a set
    created REAL NOT NULL
);
"""

    val SEP = "\u001f"
    val KEY_PREFIX = "set$SEP"
    val MIN_DISCS = 2; var MAX_DISCS = 100
    val MAX_TRACKS = 1_000_000  // of a set made one disc: far more than there are
    val MAX_TEXT = 300

    val _editLock = threading.Lock()  // one change at a time

    /** Shown to the owner as is. */
    class SetError(message: String, status: Int = 400) : ValueError(
            message) {
        var status = status
    }

    fun setKey(setId: String): String {
        return "${s(KEY_PREFIX)}$setId"
    }

    /** The set an album key stands for, '' for an ordinary album. */
    fun setIdOf(albumKey: String): String {
        return if (albumKey.startsWith(KEY_PREFIX)) albumKey.cut(len(KEY_PREFIX)) else ""
    }

    /** A disc of a set (its key) as the page names it: grouped discs have no album id. Also a track (its path) that is away. */
    fun _ref(name: String): String {
        return hashlib.sha1(name.encode(), usedforsecurity = false).hexdigest().cut(0, 16)
    }

    fun _clean(text: Any?, limit: Int = MAX_TEXT): String {
        return " ".join(str(text or { "" }).split()).cut(0, limit)
    }

    // ── used by the scanner, on its connection and inside its lock ──

    /** The sets in use, each with its discs in order; "order": track path -> number for a set made one disc, else {}. */
    fun load(c: sqlite3.Connection): MutableList<Dict> {
        val sets = c.execute("SELECT * FROM u.album_sets WHERE ungrouped = 0 ORDER BY created, id").map { r -> r.toDict() }.toMutableList()
        val discs: MutableMap<String, MutableList<Dict>> = mutableMapOf()
        for (r in c.execute("SELECT set_id, disc_key, position, name, title FROM u.album_set_discs ORDER BY position, disc_key")) {
            discs.getOrPut(r.str("set_id")) { mutableListOf() }.add(r.toDict())
        }
        val order: MutableMap<String, MutableMap<String, Int>> = mutableMapOf()
        for (r in c.execute(
            "SELECT set_id, track_path, position FROM u.album_set_tracks WHERE typeof(position) = 'integer' AND position BETWEEN 1 AND ?" +
            " ORDER BY position, track_path",
            MAX_TRACKS,
        )) {
            order.getOrPut(r.str("set_id")) { mutableMapOf() }[r.str("track_path")] = r.int("position")
        }
        for (s in sets) {
            s["discs"] = discs[s.str("id")] ?: mutableListOf<Dict>(); s["order"] = order[s.str("id")] ?: mutableMapOf<String, Int>()
        }
        return sets
    }

    /** These albums and all discs of the sets they are in: a set is never worked out from a part of it. Two sets may name the same album
     * (their discs became one when they were tagged anew), so the discs of the one lead to the other. */
    fun wholeSets(c: sqlite3.Connection, keys: Set<String>): Set<String> {
        val keys = keys.toMutableSet(); val sets = load(c).map { s -> s.list<Dict>("discs").map { d -> d.str("disc_key") }.toMutableSet() }
        while (true) {
            val more = sets.filter { discs -> discs.any { it in keys } }.flatMap { discs -> discs }.toMutableSet() - keys
            if (more.isEmpty()) break
            keys.addAll(more)
        }
        return keys
    }

    /** Albums whose key changed (retagged, joined or split by a rule of the scanner): the sets that hold them follow.
     * `moves` and `alive` as in userdata.move_album_keys. */
    fun follow(c: sqlite3.Connection, moves: Map<String, Set<String>>, alive: Set<String>) {
        for ((old, news) in moves) {
            if (old in alive) {
                continue
            }
            for (row in c.execute("SELECT * FROM u.album_set_discs WHERE disc_key = ?", old).map { r -> r.toDict() }) {
                c.execute("DELETE FROM u.album_set_discs WHERE set_id = ? AND disc_key = ?", row["set_id"], old)
                for (new in news.sorted()) {  // several when the album was split: side by side, at the old one's place
                    c.execute(
                        "INSERT OR IGNORE INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES (?, ?, ?, ?, ?)",
                        row["set_id"], new, row["position"], row["name"], row["title"],
                    )
                }
            }
            c.execute("UPDATE u.album_sets SET cover = ? WHERE cover = ?", news.sorted()[0], old)
        }
    }

    /** The folders of tracks that show another number than their set says, once it followed files that were renamed: grouped again, they have it. */
    fun renumbered(c: sqlite3.Connection): Set<String> {
        return c.execute(
                "SELECT DISTINCT t.folder FROM set_discs d CROSS JOIN tracks t ON t.home_key = d.disc_key JOIN u.album_set_tracks s" +
                " ON s.track_path = t.path AND d.album_key = ? || s.set_id WHERE d.merged AND t.set_no != s.position",
                KEY_PREFIX,
            ).map { r -> r[0] as String }.toMutableSet()
    }

    // ── suggestions ───────────────────────────────────────────

    val _NUMBERS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "i" to 1, "ii" to 2, "iii" to 3, "iv" to 4, "v" to 5, "vi" to 6, "vii" to 7, "viii" to 8, "ix" to 9, "x" to 10)
    val _WORD = """(\d{1,2}|[ivx]{1,4}|one|two|three|four|five)"""
    val DISC_MARK = re.compile("""(?<![a-z])(?:cd|disc|disk|disque|part|pt)\s*[-_.#]?\s*$_WORD(?![a-z0-9])""", re.IGNORECASE)
    val SERIES_MARK = re.compile("""(?<![a-z])(?:cd|disc|disk|disque|part|pt|volume|vol|no|n)\s*[-_.#]*\s*$_WORD(?![a-z0-9])""", re.IGNORECASE)
    val _DISC_LEAD = re.compile("""^\s*(?:cd|disc|disk|disque)\s*[-_.#]?\s*\d{1,2}\s*[-–—:._]\s*""", re.IGNORECASE)  // "CD 1 - Parallel"
    val _LAST_MARK = re.compile("""[\s\-–—:,_.(\[]*(?:(?<![a-z])(?:cd|disc|disk|disque|part|pt|volume|vol|no|n)\s*[-_.#]*)?\s*$""", re.IGNORECASE)
    val _GENERIC_TRACK = re.compile("""^(?:track|piste|titre|untitled)?\d*$""")

    /** 'Paper Part 2' -> (2, 'paper'): the number, and what comes before it. */
    fun _mark(text: String, pattern: re.Pattern = DISC_MARK): Pair<Int, String>? {
        val m = pattern.search(text)
        if (m == null) {
            return null
        }
        val v = m.group(1)!!.lower()
        val n = if (v.isdigit()) int(v) else _NUMBERS.get(v, 0)
        return if (n != 0) Pair(n, scanner._loose(text.cut(0, m.start()))) else null
    }

    /** Every album before the sets: the ones of the library and the discs inside sets. */
    fun _units(): Map<String, Dict> {
        val units: MutableMap<String, Dict> =
            database.query("SELECT id, key, title, artist, year, genre, folder, track_count, duration, format, art_hash FROM albums").filter { r ->
            setIdOf(r.str("key")).isEmpty() }.associate { r -> r.str("key") to dictOf(*r.pairs, "set_key" to "") }.toMutableMap()
        for (r in database.query(
            "SELECT NULL AS id, disc_key AS key, title, artist, year, genre, folder, track_count, duration, format, art_hash, album_key AS set_key," +
            " CASE WHEN merged THEN disc_count END AS disc_count FROM set_discs",
        )) {
            units[r.str("key")] = r
        }
        for (u in units.values) {
            u["songs"] = mutableSetOf<String>(); u["disc_dirs"] = mutableMapOf<String, Int>(); u["discs"] = mutableSetOf<Any?>()
        }
        for (t in database.query(
            "SELECT t.folder, t.title, t.album_disc, COALESCE(NULLIF(t.home_key, ''), a.key) AS key FROM tracks t JOIN albums a ON a.id = t.album_id",
        )) {
            val u = units[t.str("key")]
            if (u.isNullOrEmpty()) {
                continue
            }
            (u["discs"] as MutableSet<Any?>).add(t["album_disc"])
            val song = scanner._loose(t.str("title"))
            if (_GENERIC_TRACK.match(song) == null) {
                (u["songs"] as MutableSet<String>).add(song)
            }
            val (parent, disc) = scanner.albumFolder(t.str("folder"))
            if (disc != 0) {
                val dirs = u["disc_dirs"] as MutableMap<String, Int>
                dirs[parent] = minOf(disc, dirs.get(parent, disc))
            }
        }
        return units
    }

    /** Two of them hold the same songs: copies of one album, not discs of a set. */
    fun _copies(units: List<Dict>): Boolean {
        for ((i, a) in units.withIndex()) {
            for (b in units.cut(i + 1)) {
                val x = a["songs"] as Set<*>; val y = b["songs"] as Set<*>
                val small = minOf(len(x), len(y))
                if (small != 0 && len(x intersect y) * 2 >= small) {
                    return true
                }
            }
        }
        return false
    }

    /** Likely sets: folder -> [(disc number, album)] in order.
     * - disc subfolders (CD1/, CD2/) of one folder that make several albums, each with a title of its own;
     * - a folder holding nothing but folders numbered as discs or parts ("Paper/Part 1", "/Part 2"). */
    fun _clusters(units: Map<String, Dict>): Map<String, List<Pair<Int, Dict>>> {
        var out: MutableMap<String, MutableList<Pair<Int, Dict>>> = mutableMapOf()
        val byDir: MutableMap<String, MutableList<Pair<Int, Dict>>> = mutableMapOf()
        for (u in units.values) {
            for ((parent, disc) in u["disc_dirs"] as Map<String, Int>) {
                byDir.getOrPut(parent) { mutableListOf() }.add(Pair(disc, u))
            }
        }
        for ((place, discs) in byDir) {
            if (len(discs) >= MIN_DISCS && len(discs.map { (n, _) -> n }.toMutableSet()) == len(discs)) {
                out[place] = discs
            }
        }
        val inside: MutableMap<String, MutableList<Dict>> = mutableMapOf()  // folder -> the albums anywhere under it
        for (u in units.values) {
            val parts = u.str("folder").split("/")
            for (i in 1 until len(parts)) {
                inside.getOrPut("/".join(parts.cut(0, i))) { mutableListOf() }.add(u)
            }
        }
        for ((place, kids) in inside) {
            if (len(kids) < MIN_DISCS || kids.any { k -> k.str("folder").rpartition("/").first != place }) {
                continue
            }
            val marks = kids.map { k -> Pair(_mark(k.str("folder").rpartition("/").third), k) }
            if (marks.all { (m, _) -> m != null } && len(marks.map { (m, _) -> m!!.first }.toMutableSet()) == len(marks)) {
                out.getOrPut(place) { marks.map { (m, k) -> Pair(m!!.first, k) }.toMutableList() }
            }
        }
        out = out.filter { (p, d) -> len(d) <= MAX_DISCS }.mapValues { (_, d) -> d.sortedWith(compareBy({ x -> x.first }, { x -> x.second.str("folder") })).toMutableList() }.toMutableMap()
        return out.filter { (p, d) -> !_copies(d.map { (_, u) -> u }) }.toMutableMap()
    }

    /** 'x/2006 - Kite – Parallel [FLAC]' -> 'Parallel'. */
    fun _folderName(place: String, artist: String): String {
        var name = place.rpartition("/").third
        val year = re.compile("""^\s*[(\[]?(?:19|20)\d\d(?:[.-]\d\d)?[)\]]?\s*[-–—.]?\s*""")
        name = year.sub("", name)
        if (artist.isNotEmpty()) {
            name = re.sub("""^\s*${re.escape(artist)}\s*[-–—_:]\s*""", "", name, flags = re.IGNORECASE)
        }
        name = year.sub("", name)
        while (true) {
            val shorter = re.sub("""\s*(?:\([^()]*\)|\[[^\[\]]*\])\s*$""", "", name)
            if (shorter == name || shorter.isEmpty()) {
                return name.strip(" -–—_")
            }
            name = shorter
        }
    }

    /** What the titles share, without a disc marking ('ORBITS: Low Tide', 'ORBITS: Remixes' -> 'ORBITS'), else the folder's name. */
    fun proposeTitle(titles: List<String>, place: String, artist: String): String {
        val words = titles.map { t -> t.split() }
        val shared = mutableListOf<String>()
        for (group in (0 until (words.minOfOrNull { it.size } ?: 0)).map { n -> words.map { w -> w[n] } }) {
            if (len(group.map { w -> w.casefold() }.toMutableSet()) != 1) {
                break
            }
            shared.add(group[0])
        }
        var text = " ".join(shared)
        while (true) {
            val shorter = _LAST_MARK.sub("", text)
            if (shorter == text) break
            text = shorter
        }
        if (len(re.sub("""[\W_]+""", "", text)) >= 3) {
            return text
        }
        return (if (place.isNotEmpty()) _folderName(place, artist) else "").ifEmpty { titles[0] }
    }

    /** A disc's name in its set: 'ORBITS: Low Tide' in 'ORBITS' -> 'Low Tide', 'CD 1 - Parallel' -> 'Parallel'. */
    fun proposeName(title: String, setTitle: String): String {
        var name = _DISC_LEAD.sub("", title).strip()
        if (setTitle.isNotEmpty() && name.casefold().startsWith(setTitle.casefold())) {
            val rest = name.cut(len(setTitle))
            if (rest.cut(0, 1) == "" || !rest.at(0).isalnum()) {
                name = rest.strip(" -–—:,._").ifEmpty { name }
            }
        }
        return name.ifEmpty { title }
    }

    /** Title, artist, year and disc names for these albums. */
    fun _proposal(place: String, units: List<Dict>): Dict {
        val count = collections.Counter(units.map { u -> u.str("artist") })
        var (artist, n) = count.mostCommon(1)[0]
        if (n * 2 <= len(units)) {  // no main artist: the one the folder names, else the first disc's
            val folder = place.rpartition("/").third.casefold()
            artist = count.keys.firstOrNull { a -> a.isNotEmpty() && a.casefold() in folder } ?: units[0].str("artist")
        }
        val title = proposeTitle(units.map { u -> u.str("title") }, place, artist)
        val years = collections.Counter(units.filter { u -> truthy(u["year"]) }.map { u -> u["year"] })
        return dictOf(
            "title" to title,
            "artist" to artist,
            "year" to (if (years.isNotEmpty()) years.mostCommon(1)[0].first else 0),
            "genre" to _genreOf(units),
            "discs" to units.map { u -> _unitJson(u, proposeName(u.str("title"), title)) },
        )
    }

    /** The genres most of the tracks have: what a set says until the owner writes others. */
    fun _genreOf(units: List<Dict>): String {
        val count = collections.Counter<String>()
        for (u in units) {
            if (truthy(u["genre"])) {
                count[u.str("genre")] = count[u.str("genre")] + u.int("track_count")
            }
        }
        return if (count.isNotEmpty()) count.mostCommon(1)[0].first else ""
    }

    fun _unitJson(u: Dict, name: String = ""): Dict {
        return dictOf(
            "id" to u["id"],
            "ref" to _ref(u.str("key")),
            "name" to name,
            "title" to u["title"],
            "artist" to u["artist"],
            "year" to u["year"],
            "track_count" to u["track_count"],
            "duration" to u["duration"],
            "art_hash" to u["art_hash"],
            "disc_count" to (u["disc_count"] or { maxOf(1, (u["discs"] as Set<*>).size) }),  // in a set made one disc its tracks say none
        )
    }

    var _cache: Pair<Pair<Int, Any?>, Map<String, List<Pair<Int, Dict>>>>? = null
    val _cacheLock = threading.Lock()

    /** The albums changed: likely sets are looked for again. */
    fun forget() {
        _cacheLock.hold {
            _cache = null
        }
    }

    /** Likely sets, kept until the albums are regrouped. Not as Python, which keeps all albums with them (`_units`), for every page of an album: only the
     * step for grouping needs these, and makes them when it is opened. */
    fun _found(): Map<String, List<Pair<Int, Dict>>> {
        val stamp = Pair(scanner.groupingCount(), database.counts()["albums"])
        _cacheLock.hold {
            val cache = _cache
            if (cache != null && eq(cache.first, stamp)) {
                return cache.second
            }
        }
        val clusters = _clusters(_units())
        for ((_, u) in clusters.values.flatten()) {
            for (k in listOf("songs", "disc_dirs")) {  // for `_clusters` only
                u[k] = null  // a row keeps what is only taken out of it
                u.remove(k)
            }
        }
        _cacheLock.hold {
            _cache = Pair(stamp, clusters)
        }
        return clusters
    }

    fun _refused(): Set<String> {
        return database.query("SELECT place FROM u.set_refusals").map { r -> r.str("place") }.toMutableSet()
    }

    /** Likely sets with something left to do: (folder, discs, key of the set some of them are in already, or ''). */
    fun _openClusters(): List<Triple<String, List<Pair<Int, Dict>>, String>> {
        val clusters = _found()
        val refused = _refused()
        val arriving = scanner.arrivingAlbumIds()
        val out: MutableList<Triple<String, List<Pair<Int, Dict>>, String>> = mutableListOf()
        for ((place, discs) in clusters) {
            if (place in refused || discs.any { (_, u) -> u.longOrNull("id") in arriving }) {
                continue
            }
            val grouped = discs.filter { (_, u) -> truthy(u["set_key"]) }.map { (_, u) -> u.str("set_key") }.toMutableSet()
            val left = discs.filter { d -> !truthy(d.second["set_key"]) }
            if (left.isEmpty() || len(grouped) > 1) {
                continue
            }
            if (grouped.isNotEmpty()) {
                out.add(Triple(place, left, grouped.first()))
            } else {
                out.add(Triple(place, discs, ""))
            }
        }
        return out
    }

    /** Likely sets for Settings > Tidy up, by artist and title. "album": the set to add the discs to, when there is one. */
    fun suggestions(): List<Dict> {
        val out = mutableListOf<Dict>()
        for ((place, discs, key) in _openClusters()) {
            val s = dictOf("place" to place, "folder" to database.displayPath(place), *_proposal(place, discs.map { (_, u) -> u }).pairs, "album" to null)
            if (key.isNotEmpty()) {
                val rows = database.query("SELECT id, title, artist FROM albums WHERE key = ?", key)
                if (rows.isEmpty()) {
                    continue
                }
                s.putAll(dictOf("album" to rows[0]["id"], "title" to rows[0]["title"], "artist" to rows[0]["artist"]))
            }
            out.add(s)
        }
        return out.sortedWith(compareBy({ s -> s.str("artist").casefold() }, { s -> s.str("title").casefold() }))
    }

    /** The likely set this album is a disc of, for its page: {"place", "disc", "count", "album", "title"}. */
    fun suggestionFor(albumId: Long): Dict? {
        for ((place, discs, key) in _openClusters()) {
            for ((number, u) in discs) {
                if (eq(u["id"], albumId)) {
                    val rows = if (key.isNotEmpty()) database.query("SELECT id, title FROM albums WHERE key = ?", key) else listOf()
                    return dictOf(
                        "place" to place,
                        "disc" to number,
                        "count" to len(discs),
                        "album" to (if (rows.isNotEmpty()) rows[0]["id"] else null),
                        "title" to (if (rows.isNotEmpty()) rows[0]["title"] else ""),
                    )
                }
            }
        }
        return null
    }

    /** Albums that may go with this one (volumes of a series), only offered in the grouping step: the same artist and
     * the same title before another number, or folders side by side that differ by a number. */
    fun _series(units: Map<String, Dict>, album: Dict): List<Dict> {
        fun marks(u: Dict): List<Pair<Triple<String, String, String>, Int>> {
            val (parent, _, last) = u.str("folder").rpartition("/")
            val found: MutableList<Pair<Triple<String, String, String>, Int>> = mutableListOf()
            for ((where, scope, text) in listOf(Triple("title", scanner._artistKey(u.str("artist")), u.str("title")), Triple("folder", parent, last))) {
                val m = _mark(text, SERIES_MARK)
                if (m != null && m.second.isNotEmpty()) {
                    found.add(Pair(Triple(where, scope, m.second), m.first))
                }
            }
            return found
        }

        val mine = marks(album).toMap()
        val out: MutableMap<String, Pair<Int, Dict>> = mutableMapOf()
        for (u in units.values) {
            if (eq(u["key"], album["key"]) || truthy(u["set_key"]) || _copies(listOf(u, album))) {
                continue
            }
            for ((k, n) in marks(u)) {
                if (k in mine && n != mine[k]) {
                    out[u.str("key")] = Pair(n, u)
                }
            }
        }
        val found = out.values.sortedWith(compareBy({ x -> x.first }, { x -> x.second.str("title") })).map { (_, u) -> u }
        return found.withIndex().filter { (i, u) -> !found.cut(0, i).any { v -> _copies(listOf(u, v)) } }.map { (i, u) -> u }.cut(0, 12)
    }

    fun _shownGenre(key: String): String {
        val rows = database.query("SELECT genre FROM albums WHERE key = ?", key)
        return if (rows.isNotEmpty()) rows[0].str("genre") else ""
    }

    // ── one disc ──────────────────────────────────────────────

    val _FILE_NUMBER = re.compile("""\s*(\d{1,3})(?!\d)""")

    /** The number that a file's name begins with. */
    fun fileNumber(name: String): Int? {
        val m = _FILE_NUMBER.match(name)
        return if (m != null) int(m.group(1)) else null
    }

    /** Album by album, in the order of their keys, each in its own order. */
    fun asChosen(tracks: List<Dict>, discs: List<String>): List<Dict> {
        val at = discs.withIndex().associate { (i, k) -> k to i }
        return tracks.sortedWith(compareBy({ t -> at.getValue(t.str("key")) }, { t -> t.int("disc_no") }, { t -> t.int("track_no") }, { t -> t.str("path") }))
    }

    /** The tracks of these albums (their keys before the sets), as chosen: album by album, each in its own order. */
    fun _setTracks(discs: List<String>): List<Dict> {
        val rows = database.query(
            "SELECT t.id, t.path, ${database.TITLE} AS title, ${database.ARTIST} AS artist, t.duration, COALESCE(t.home_disc, t.disc_no) AS disc_no," +
            " t.track_no, COALESCE(d.art_hash, a.art_hash) AS art_hash," +
            " ${database.HOME_KEY} AS key FROM json_each(?) k CROSS JOIN tracks t ON t.home_key = k.value JOIN albums a ON a.id = t.album_id" +
            " LEFT JOIN set_discs d ON d.disc_key = t.home_key",
            json.dumps(discs),
        )
        for (r in rows) {
            r["file"] = r.str("path").rpartition("/").third
            r["file_number"] = fileNumber(r.str("file"))
        }
        return asChosen(rows, discs)
    }

    /** The orders these tracks can begin with, the best first: the numbers of the files' names and those of the tags only when every
     * track has one, and none is there twice. `tracks` as chosen, which is always one. */
    fun orders(tracks: List<Dict>): Map<String, List<Dict>> {
        val out = linkedMapOf<String, List<Dict>>(); val some = tracks.any { t -> truthy(t["disc_no"]) }  // a disc number: for all of them, or for none
        for ((name, number) in listOf<Pair<String, (Dict) -> Pair<Int, Int>?>>(
            Pair("files", { t -> t.intOrNull("file_number")?.let { Pair(it, 0) } }),
            Pair("tags", { t -> if (truthy(t["track_no"]) && truthy(t["disc_no"]) == some) Pair(t.int("disc_no"), t.int("track_no")) else null }),
        )) {
            val numbers = tracks.map { t -> number(t) }
            if (null !in numbers && len(numbers.toMutableSet()) == len(numbers)) {
                out[name] = tracks.sortedWith(compareBy({ number(it)!!.first }, { number(it)!!.second }))
            }
        }
        return LinkedHashMap(out).apply { put("albums", tracks) }
    }

    /** As the owner numbered them, those without a number after them. `order` empty: the best order there is. */
    fun _inOrder(tracks: List<Dict>, order: Map<String, Int>): List<Dict> {
        if (order.isEmpty()) {
            return orders(tracks).values.first()
        }
        return tracks.sortedBy { t -> order[t.str("path")]?.toDouble() ?: float("inf") }
    }

    /** The files of a set made one disc that are not in the library now. One that belongs to another album since is not away. */
    fun _away(c: sqlite3.Connection, order: Map<String, Int>, tracks: List<Dict>): List<String> {
        val here = tracks.map { t -> t.str("path") }.toMutableSet()
        return order.keys.filter { p -> p !in here && c.execute("SELECT 1 FROM tracks WHERE path = ?", p).fetchone() == null }
    }

    /** What the step shows of a set as one disc: its tracks in order, and which order that is ("hand": the owner's own). */
    fun _oneDisc(discs: List<String>, order: Map<String, Int>): Dict {
        val tracks = _setTracks(discs)
        val ways = orders(tracks)
        val paths = _inOrder(tracks, order).map { t -> t["path"] }
        val orderFrom = ways.entries.firstOrNull { (_, o) -> o.map { t -> t["path"] } == paths }?.key ?: "hand"
        val away = database.lock().hold {
            _away(database.conn(), order, tracks)
        }
        val lines = _inOrder(tracks, order).map { t -> Pair(order[t.str("path")]?.toDouble() ?: float("inf"), t) } + away.map { p -> Pair(order.getValue(p).toDouble(), dictOf("path" to p)) }
        return dictOf(
            "merged" to order.isNotEmpty(),
            "order_from" to orderFrom,
            "tracks" to
                lines.sortedBy { x -> x.first }.mapIndexed { i, x_ ->
                    val n = i + 1; val (_, t) = x_
                    dictOf(
                        "id" to t["id"],
                        "ref" to _ref(t.str("path")),
                        "title" to (t["title"] or { t.str("path").rpartition("/").third }),
                        "artist" to t.get("artist", ""),
                        "duration" to t.get("duration", 0),
                        "art_hash" to t.get("art_hash", ""),
                        "file" to t.str("path").rpartition("/").third,
                        "file_number" to t["file_number"],
                        "tag_disc" to t.get("disc_no", 0),
                        "tag_number" to t.get("track_no", 0),
                        "disc" to (if ("key" in t) _ref(t.str("key")) else ""),
                        "number" to n,
                        "missing" to ("id" !in t),
                    )
                },
        )
    }

    /** The files of a set in the order it gets, [] for a set of discs. `before`, `keys`: its
     * albums until now and from now on, `had`: the order it has. A client that says nothing of it leaves it as it is, and what it adds goes to the end. */
    fun _newOrder(c: sqlite3.Connection, body: Dict, before: List<String>, keys: List<String>, had: Map<String, Int>): List<String> {
        val merged = body["merged"]
        if (!(if (merged is Boolean) merged else had.isNotEmpty())) {
            return listOf()
        }
        val tracks = _setTracks(keys)
        if (body["tracks"] !is List<*>) {
            val found = c.execute("SELECT DISTINCT home_key FROM tracks WHERE home_key IN (SELECT value FROM json_each(?))", json.dumps(before + keys))
            val here = found.map { r -> r[0] }.toMutableSet()
            // an album that is not in the library was taken out, and the others are all there: what is away was its own
            val gone = before.any { k -> k !in keys && k !in here } && keys.all { k -> k in here }
            return (_inOrder(tracks, had).map { t -> t.str("path") } + (if (gone) listOf() else _away(c, had, tracks))).sortedBy { p -> had[p]?.toDouble() ?: float("inf") }
        }
        val byId = tracks.associate { t -> t.long("id") to t.str("path") }; val byRef = (had.keys.toList() + tracks.map { t -> t.str("path") }).associate { p -> _ref(p) to p }
        val out: MutableSet<String> = mutableSetOf()
        for (i_ in body.list<Any?>("tracks")) {
            val i = if (i_ is Map<*, *>) i_ as Dict else dictOf()
            val id = i["id"]
            val path = if (id is Int || id is Long || id is Boolean) byId[long(id)] else byRef[str(i["ref"] or { "" })]
            if (path.isNullOrEmpty()) {
                throw SetError("a track of this set is no longer in the library: open the page again", 409)
            }
            if (path in out) {
                throw SetError("the same track is in the set twice")
            }
            out.add(path)
        }
        return out.toList() + tracks.filter { t -> t.str("path") !in out }.map { t -> t.str("path") }
    }

    /** What the grouping step starts from (`_draft`), and the same as one disc (`_one_disc`). */
    fun draft(albumIds: List<Long>, alone: Boolean = false): Dict {
        val (found, keys, order) = _draft(albumIds, alone)
        return dictOf(*found.pairs, *_oneDisc(keys, order).pairs)
    }

    /** The step, the keys of its discs and the numbers of its tracks. The step is a set to edit (with the other albums selected added to it), one album with
     * its likely set filled in, or the albums selected on the wall, in that order. "more": albums that may belong too,
     * one tap away. `alone`: only the albums named, no likely set filled in (to make one disc of an album's own discs). */
    fun _draft(albumIds: List<Long>, alone: Boolean): Triple<Dict, List<String>, Map<String, Int>> {
        val keys = mutableListOf<String>()
        for (albumId in albumIds.distinct()) {
            val rows = database.query("SELECT key FROM albums WHERE id = ?", albumId)
            if (rows.isEmpty()) {
                throw KeyError("album not found")
            }
            keys.add(rows[0].str("key"))
        }
        val sets = keys.filter { k -> setIdOf(k).isNotEmpty() }
        if (keys.isEmpty()) {
            throw KeyError("album not found")
        }
        if (len(sets) > 1) {
            throw SetError("two of these are sets already: ungroup one of them first")
        }
        val units = _units()
        val openClusters = _openClusters()
        val key = if (sets.isNotEmpty()) sets[0] else keys[0]
        val others = keys.filter { k -> k != key && k in units }.map { k -> units.getValue(k) }
        val sid = setIdOf(key)
        if (sid.isNotEmpty()) {
            val s = database.lock().hold {
                load(database.conn()).firstOrNull { s -> s.str("id") == sid }
            }
            if (s.isNullOrEmpty()) {
                throw KeyError("set not found")
            }
            val discs = mutableListOf<Dict>()
            for (d in s.list<Dict>("discs")) {
                val u = units[d.str("disc_key")]
                if (!u.isNullOrEmpty()) {
                    discs.add(dictOf(*_unitJson(u, d.str("name")).pairs, "missing" to false))
                } else {
                    discs.add(dictOf("id" to null, "ref" to _ref(d.str("disc_key")), "name" to d["name"], "title" to d["title"], "artist" to "", "year" to 0,
                                  "track_count" to 0, "duration" to 0, "art_hash" to "", "disc_count" to 1, "missing" to true))
                }
            }
            discs += others.map { u -> dictOf(*_unitJson(u, proposeName(u.str("title"), s.str("title"))).pairs, "missing" to false) }
            val more = openClusters.filter { (_, left, k) -> k == key }.flatMap { (_, left, k) -> left.filter { (_, u) -> others.none { o -> o["key"] == u["key"] } }.map { (_, u) -> _unitJson(u, proposeName(u.str("title"), s.str("title"))) } }.toMutableList()
            val found = dictOf("set" to sid, "title" to s["title"], "artist" to s["artist"], "year" to s["year"], "genre" to _shownGenre(key),
                    "cover" to (if (truthy(s["cover"])) _ref(s.str("cover")) else ""),
                    "discs" to discs, "more" to more)
            return Triple(found, s.list<Dict>("discs").map { d -> d.str("disc_key") } + others.map { u -> u.str("key") }, s["order"] as Map<String, Int>)
        }
        val album = units[key]
        if (album.isNullOrEmpty()) {
            throw KeyError("album not found")
        }
        for ((place, discs, k) in if (!alone) openClusters else listOf()) {
            if (k.isEmpty() && (if (others.isEmpty()) discs.any { (_, u) -> u["key"] == key } else discs.map { (_, u) -> u.str("key") }.toMutableSet() == keys.toMutableSet())) {
                return Triple(dictOf("set" to "", "cover" to "", *_proposal(place, discs.map { (_, u) -> u }).pairs, "more" to mutableListOf<Any?>()), discs.map { (_, u) -> u.str("key") }, mapOf())
            }
        }
        if (others.isNotEmpty()) {
            return Triple(dictOf("set" to "", "cover" to "", *_proposal("", (listOf(album) + others)).pairs, "more" to mutableListOf<Any?>()), (listOf(album.str("key")) + others.map { u -> u.str("key") }), mapOf())
        }
        val more = if (!alone) _series(units, album) else listOf()
        val title = if (more.isNotEmpty()) proposeTitle((listOf(album) + more).map { u -> u.str("title") }, "", album.str("artist")) else album.str("title")
        val found = dictOf("set" to "", "cover" to "", *_proposal("", listOf(album)).pairs, "title" to title,
                "discs" to mutableListOf(_unitJson(album, proposeName(album.str("title"), title))),
                "more" to more.map { u -> _unitJson(u, proposeName(u.str("title"), title)) }.toMutableList())
        return Triple(found, listOf(album.str("key")), mapOf())
    }

    /** The owner said this folder is not a set: not suggested again (its albums can still be grouped by hand). */
    fun refuse(place: String, undo: Boolean = false) {
        database.lock().hold {
            val c = database.conn()
            if (undo) {
                c.execute("DELETE FROM u.set_refusals WHERE place = ?", place)
            } else {
                c.execute("INSERT OR REPLACE INTO u.set_refusals (place, created) VALUES (?, ?)", place, time.time())
            }
            c.commit()
        }
    }

    // ── grouping and ungrouping ───────────────────────────────

    /** The album's tags, each with who added it. */
    fun _tags(c: sqlite3.Connection, key: String): List<Pair<String, String>> {
        return c.execute("SELECT tag, added_by FROM u.album_tags WHERE album_key = ? ORDER BY created, tag", key).fetchall().map { r -> r.str("tag") to r.str("added_by") }
    }

    /** The profiles that like this album. */
    fun _likers(c: sqlite3.Connection, key: String): Set<String> {
        return c.execute("SELECT profile FROM u.likes WHERE kind = 'album' AND key = ?", key).map { r -> r[0] as String }.toMutableSet()
    }

    /** Who the set's like came from. Before profiles it was true or false: true was the first profile's. */
    fun _likedBy(inherited: Dict): Set<String> {
        val liked = inherited["liked"]
        if (liked == true) {
            return mutableSetOf(profiles.MAIN)
        }
        return if (liked is List<*>) liked.filterIsInstance<String>().toMutableSet() else mutableSetOf()
    }

    /** Discs joining a set: their tags and likes show on it, remembered as theirs. The set is liked by each person who
     * liked one of its discs. */
    fun _takeIn(c: sqlite3.Connection, sid: String, discKeys: List<String>, inherited: Dict): Dict {
        val key = setKey(sid); val now = time.time()
        val tags = (inherited.listOrNull<String>("tags") ?: listOf()).associate { t -> t.casefold() to t }.toMutableMap()
        val have = _tags(c, key).map { (t, _) -> t.casefold() }.toMutableSet()
        for (d in discKeys) {
            for ((t, by) in _tags(c, d)) {
                tags.getOrPut(t.casefold()) { t }
                if (t.casefold() !in have) {
                    have.add(t.casefold())
                    c.execute("INSERT OR IGNORE INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", key, t, now, by)
                }
            }
        }
        val likers = if (discKeys.isNotEmpty()) discKeys.map { d -> _likers(c, d) }.flatten().toMutableSet() else mutableSetOf<String>()
        c.executemany("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", likers.sorted().map { p -> Triple(p, key, now) })
        return dictOf("tags" to tags.values.toMutableList(), "liked" to (_likedBy(inherited) union likers).sorted())
    }

    /** The set this album is a disc of: its id, when it was made and what it took over from its discs; None without one. */
    fun setOfDisc(c: sqlite3.Connection, discKey: String): sqlite3.Row? {
        return c.execute(
            "SELECT s.id, s.created, s.inherited FROM u.album_set_discs d JOIN u.album_sets s ON s.id = d.set_id WHERE d.disc_key = ? AND s.ungrouped = 0",
            discKey,
        ).fetchone()
    }

    /** The set of this key, if it was taken apart since: its id, when, and what it took over from its discs; None otherwise. */
    fun setApart(c: sqlite3.Connection, key: String): sqlite3.Row? {
        return c.execute("SELECT id, ungrouped, inherited FROM u.album_sets WHERE id = ? AND ungrouped > 0", setIdOf(key)).fetchone()
    }

    fun discsOf(c: sqlite3.Connection, s: Map<String, Any?>): List<String> {
        return c.execute("SELECT disc_key FROM u.album_set_discs WHERE set_id = ? ORDER BY position", s["id"]).map { r -> r[0] as String }
    }

    /** The discs of the set with this album key. */
    fun discsIn(key: String): Set<String> {
        database.lock().hold {
            return discsOf(database.conn(), dictOf("id" to setIdOf(key))).toMutableSet()
        }
    }

    /** A like or a tag of the set `s` from before it was taken apart, told only now and written on the set: its discs become what
     * they would be, had it been known then (`_give_back`). What a disc had of its own stays, and what was done to a disc since.
     * The discs that changed. With the database's lock held. */
    fun apartChanged(c: sqlite3.Connection, s: Map<String, Any?>, who: String, on: Boolean, tag: String = ""): List<String> {
        val inherited = json.loads(s.str("inherited")) as Dict; val what = tag.casefold(); val when_ = s.num("ungrouped") + 0.001
        if ((if (tag.isNotEmpty()) what in (inherited.listOrNull<String>("tags") ?: listOf()).map { t -> t.casefold() }.toMutableSet() else who in _likedBy(inherited))) {
            return listOf()  // it came from a disc, and stayed there
        }
        val out: MutableList<String> = mutableListOf()
        for (d in discsOf(c, s)) {
            if (!on) {  // only what it was given then
                val sql = if (tag.isNotEmpty())
                    "SELECT tag AS t, created FROM u.album_tags WHERE album_key = ?"
                    else "SELECT profile AS t, created FROM u.likes WHERE kind = 'album' AND key = ?"
                val given = c.execute(sql, d).filter { r -> (if (tag.isNotEmpty()) r.str("t").casefold() == what else r["t"] == who) && abs(r.num("created") - s.num("ungrouped")) < 1 }
                if (given.isEmpty()) {
                    continue
                }
            }
            // the set itself refused what is older, so this line is the newest: just after the one written here before it
            val last = userdata._lastChange(c, if (tag.isNotEmpty()) "tag" else "album", if (tag.isNotEmpty()) "" else who, d, tag)
            val at = if (when_ <= last && last < s.num("ungrouped") + 1) last + 0.0001 else when_
            if ((if (tag.isNotEmpty()) userdata.tagAt(c, who, d, tag, on, at) else userdata.likeAt(c, who, "album", d, on, at))) {
                out.add(d)
            }
        }
        return out
    }

    /** A disc's like or tag from before the set `s` was made, told only now (server/outbox.py) and written on the disc: the set
     * becomes what it would be, had it been known when the set was made (`_take_in`). What was done to the set itself since stays.
     * True when the set changed. With the database's lock held. */
    fun discChanged(c: sqlite3.Connection, s: Map<String, Any?>, who: String, on: Boolean, tag: String = ""): Boolean {
        val key = setKey(s.str("id")); val inherited = json.loads(s.str("inherited")) as Dict; val what = tag.casefold()
        val discs = discsOf(c, s)
        val tags = (inherited.listOrNull<String>("tags") ?: listOf()).associate { t -> t.casefold() to t }.toMutableMap(); var liked = _likedBy(inherited)
        val still: Boolean
        val theirs: Boolean
        val shown: Any
        if (tag.isNotEmpty()) {
            still = discs.any { d -> _tags(c, d).any { (t, _) -> what == t.casefold() } }; theirs = what in tags
            shown = _tags(c, key).filter { (t, _) -> t.casefold() == what }.map { (t, _) -> t }
        } else {
            still = discs.any { d -> who in _likers(c, d) }; theirs = who in liked; shown = who in _likers(c, key)
        }
        if (on) {
            tags.putAll(if (tag.isNotEmpty()) mapOf(what to tags.get(what, tag)) else mapOf())
            liked = (liked union (if (tag.isNotEmpty()) setOf() else setOf(who))).toMutableSet()
        } else if (!still) {
            tags.remove(what)
            liked = (liked - (if (tag.isNotEmpty()) setOf() else setOf(who))).toMutableSet()
        }
        c.execute(
            "UPDATE u.album_sets SET inherited = ? WHERE id = ?",
            json.dumps(dictOf("tags" to tags.values.toMutableList(), "liked" to liked.sorted()), ensureAscii = false), s["id"],
        )
        val since = c.execute(
            "SELECT 1 FROM u.last_changes WHERE what = ? AND profile = ? AND key = ? AND tag = ?", if (tag.isNotEmpty()) "tag" else "album", if (tag.isNotEmpty()) "" else who, key, what,
        ).fetchone()
        if (since != null || truthy(shown) == on || !on && (still || !theirs)) {
            return false
        }
        if (tag.isNotEmpty() && on) {
            c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", key, tag, s["created"], who)
        } else if (tag.isNotEmpty()) {
            c.executemany("DELETE FROM u.album_tags WHERE album_key = ? AND tag = ?", (shown as List<String>).map { t -> Pair(key, t) })
        } else if (on) {
            c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", who, key, s["created"])
        } else {
            c.execute("DELETE FROM u.likes WHERE profile = ? AND kind = 'album' AND key = ?", who, key)
        }
        return true
    }

    /** Discs leaving a set: what the owner added to the set goes with them (their own data never left them). A person
     * who liked the set without it coming from a disc gives that like to the discs. */
    fun _giveBack(c: sqlite3.Connection, sid: String, discKeys: List<String>, inherited: Dict) {
        val key = setKey(sid); val now = time.time()
        val theirs = (inherited.listOrNull<String>("tags") ?: listOf()).map { t -> t.casefold() }.toMutableSet()
        val added = _tags(c, key).filter { (t, by) -> t.casefold() !in theirs }.map { (t, by) -> Pair(t, by) }
        val givers = (_likers(c, key) - _likedBy(inherited)).sorted()
        for (d in discKeys) {
            val have = _tags(c, d).map { (t, _) -> t.casefold() }.toMutableSet()
            c.executemany(
                "INSERT OR IGNORE INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)",
                added.filter { (t, by) -> t.casefold() !in have }.map { (t, by) -> listOf(d, t, now, by) },
            )
            c.executemany("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", givers.map { p -> Triple(p, d, now) })
        }
    }

    /** `disc_keys`: every disc that is in the set, or was until now. */
    fun _regroup(discKeys: List<String>) {
        forget()
        scanner.rebuildAlbums(only = discKeys.toMutableSet())
        forget()
        scanner.setCovers()
        scanner.albumsChanged()
        metadata.requestPass()  // the set's own info, and the info of discs that never had any
    }

    fun _albumId(sid: String): Long? {
        val rows = database.query("SELECT id FROM albums WHERE key = ?", setKey(sid))
        return if (rows.isNotEmpty()) rows[0].long("id") else null
    }

    /** The discs as the page sent them ({"id"} for an album, {"ref"} for a disc already in the set, "name") -> their
     * keys, names and titles. `known`: ref -> disc of the set being changed. */
    fun _resolve(items: Any?, known: Map<String, Dict>, least: Int = MIN_DISCS): List<Dict> {
        if (items !is List<*> || !items.all { i -> i is Map<*, *> }) {
            throw SetError("discs must be a list")
        }
        val arriving = scanner.arrivingAlbumIds()
        val out = mutableListOf<Dict>(); val seen = mutableSetOf<Any?>()
        for (i in items as List<Dict>) {
            val name = _clean(i["name"])
            val ref = str(i["ref"] or { "" })
            val d: Dict
            if (ref in known) {
                d = dictOf("key" to known.getValue(ref)["disc_key"], "title" to known.getValue(ref)["title"], "name" to name, "id" to null)
            } else {
                val albumId = i["id"]
                val rows = if (albumId is Int || albumId is Long || albumId is Boolean) database.query("SELECT id, key, title FROM albums WHERE id = ?", albumId) else listOf()
                if (rows.isEmpty()) {
                    throw SetError("an album of this set is no longer in the library: open the page again", 409)
                }
                if (setIdOf(rows[0].str("key")).isNotEmpty()) {
                    throw SetError("“${s(rows[0]["title"])}” is a set itself: ungroup it first")
                }
                if (long(albumId) in arriving) {
                    throw SetError("“${s(rows[0]["title"])}” is still being copied: wait until it is complete", 409)
                }
                d = dictOf("key" to rows[0]["key"], "title" to rows[0]["title"], "name" to name, "id" to albumId)
            }
            if (d["key"] in seen) {
                throw SetError("the same album is in the set twice")
            }
            seen.add(d["key"])
            out.add(d)
        }
        if (!(len(out) in least..MAX_DISCS)) {
            throw SetError("a set has ${s(MIN_DISCS)} to ${s(MAX_DISCS)} discs")
        }
        return out
    }

    fun _fields(body: Dict): Triple<String, String, Int> {
        val title = _clean(body["title"]); val artist = _clean(body["artist"])
        if (title.isEmpty()) {
            throw SetError("give the set a title")
        }
        val year: Int
        try {
            year = nearInt(body["year"] or { 0 })
        } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
            throw SetError("the year must be a number")
        }
        if (year != 0 && !(year in 1000..9999)) {
            throw SetError("the year must have four digits")
        }
        return Triple(title, artist.ifEmpty { "Various Artists" }, year)
    }

    /** The disc whose cover the owner picked ("cover": its ref, or its album id), '' for the first one that has a cover. */
    fun _coverKey(body: Dict, discs: List<Dict>): String {
        val picked = str(body["cover"] or { "" })
        return if (picked.isNotEmpty()) discs.firstOrNull { d -> picked in listOf(_ref(d.str("key")), str(d["id"])) }?.str("key") ?: "" else ""
    }

    /** The genres the owner wrote for the set, None when they are the ones the form started with. */
    fun _newGenre(body: Dict, sid: String, keys: List<String>): String? {
        if (body["genre"] !is String) {
            return null
        }
        val genre: String
        try {
            genre = albumedits.cleanGenres(body["genre"])
        } catch (e: albumedits.EditError) {
            throw SetError(s(e))
        }
        val units = _units()
        var was = if (sid.isNotEmpty()) _shownGenre(setKey(sid)) else _genreOf(keys.filter { k -> k in units }.map { k -> units.getValue(k) })
        try {
            was = albumedits.cleanGenres(was)  // the form's own words, written as we write them
        } catch (e: albumedits.EditError) {
            // too long for a correction, so what was written is another one
        }
        return if (genre != was) genre else null
    }

    /** Group albums into a new set, or change the set `sid`; returns its album id. */
    fun save(body: Dict, sid: String = ""): Long? {
        var sid = sid

        _editLock.hold {
            val (title, artist, year) = _fields(body)
            val before: List<String>
            val keys: List<String>
            val genre: String?
            database.lock().hold {
                val c = database.conn()
                var known: MutableMap<String, Dict> = mutableMapOf()
                var inherited: Dict = dictOf()
                var had: Map<String, Int> = mapOf()
                if (sid.isNotEmpty()) {
                    val s = load(c).firstOrNull { s -> s.str("id") == sid }
                    if (s.isNullOrEmpty()) {
                        throw SetError("this set no longer exists: open the page again", 404)
                    }
                    known = s.list<Dict>("discs").associate { d -> _ref(d.str("disc_key")) to d }.toMutableMap()
                    inherited = json.loads(s.str("inherited")) as Dict; had = s["order"] as Map<String, Int>
                }
                val one = if (body["merged"] is Boolean) body["merged"] as Boolean else had.isNotEmpty()
                val discs = _resolve(body["discs"], known, if (one) 1 else MIN_DISCS)
                val cover = _coverKey(body, discs)
                before = known.values.map { d -> d.str("disc_key") }
                keys = discs.map { d -> d.str("key") }
                genre = _newGenre(body, sid, keys)
                val order = _newOrder(c, body, before, keys, had)
                try {
                    if (sid.isNotEmpty()) {
                        _giveBack(c, sid, before.filter { k -> k !in keys }, inherited)
                    } else {
                        sid = uuid.uuid4().hex
                    }
                    inherited = _takeIn(c, sid, keys.filter { k -> k !in before }, inherited)
                    c.execute(
                        "INSERT INTO u.album_sets (id, title, artist, year, cover, inherited, created) VALUES (?, ?, ?, ?, ?, ?, ?)" +
                        " ON CONFLICT(id) DO UPDATE SET title = excluded.title, artist = excluded.artist, year = excluded.year," +
                        " cover = excluded.cover, inherited = excluded.inherited",
                        sid, title, artist, year, cover, json.dumps(inherited, ensureAscii = false), time.time(),
                    )
                    c.execute("DELETE FROM u.album_set_discs WHERE set_id = ?", sid)
                    c.executemany(
                        "INSERT INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES (?, ?, ?, ?, ?)",
                        discs.mapIndexed { i, d -> listOf(sid, d["key"], i + 1, d["name"], d["title"]) },
                    )
                    c.execute("DELETE FROM u.album_set_tracks WHERE set_id = ?", sid)
                    c.executemany("INSERT INTO u.album_set_tracks (set_id, track_path, position) VALUES (?, ?, ?)", order.mapIndexed { i, p -> Triple(sid, p, i + 1) })
                    c.commit()
                } catch (e: Throwable) { if (e is BaseException) throw e
                    c.rollback()
                    throw e
                }
            }
            _regroup(before + keys)
            val albumId = _albumId(sid)
            if (genre != null && (albumId != null && albumId != 0L)) {
                albumedits.save(albumId, dictOf("genre" to genre))  // a set has no genres of its own: kept as a correction
            }
            return albumId
        }
    }

    /** Take a set apart; returns the album ids of its discs, in order. The set is kept for restore(). */
    fun ungroup(sid: String): List<Long> {
        _editLock.hold {
            val keys: List<String>
            database.lock().hold {
                val c = database.conn()
                val s = load(c).firstOrNull { s -> s.str("id") == sid }
                if (s.isNullOrEmpty()) {
                    throw SetError("this set no longer exists: open the page again", 404)
                }
                keys = s.list<Dict>("discs").map { d -> d.str("disc_key") }
                _giveBack(c, sid, keys, json.loads(s.str("inherited")) as Dict)
                c.execute("UPDATE u.album_sets SET ungrouped = ? WHERE id = ?", time.time(), sid)
                c.commit()
            }
            _regroup(keys)
            val ids = database.query("SELECT id, key FROM albums").associate { r -> r.str("key") to r.long("id") }
            return keys.filter { k -> k in ids }.map { k -> ids.getValue(k) }
        }
    }

    /** Undo an ungrouping: the set as it was, with its title, order, names, tags and cover. */
    fun restore(sid: String): Long? {
        _editLock.hold {
            val keys: List<String>
            database.lock().hold {
                val c = database.conn()
                if (!truthy(c.execute("SELECT 1 FROM u.album_sets WHERE id = ? AND ungrouped > 0", sid).fetchone())) {
                    throw SetError("this set cannot be brought back", 404)
                }
                val taken = c.execute(
                    "SELECT 1 FROM u.album_set_discs d JOIN u.album_set_discs o ON o.disc_key = d.disc_key AND o.set_id != d.set_id" +
                    " JOIN u.album_sets s ON s.id = o.set_id AND s.ungrouped = 0 WHERE d.set_id = ?",
                    sid,
                ).fetchone()
                if (taken != null) {
                    throw SetError("one of its discs is in another set now", 409)
                }
                c.execute("UPDATE u.album_sets SET ungrouped = 0 WHERE id = ?", sid)
                keys = discsOf(c, dictOf("id" to sid))
                c.commit()
            }
            _regroup(keys)
            return _albumId(sid)
        }
    }
}
