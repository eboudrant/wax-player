package server

import base.*

/**
 * wax-player: playlists
 * Each belongs to one profile, and only that one sees it: for any other it is not there. At home that is order, not a lock: whoever chooses
 * the profile sees its playlists, as with the likes.
 *
 * Kept in user.db, so in every backup. A line names its track by path, as a like does, and follows it when its folder is renamed or moved, when
 * a duplicate copy goes away, when accents are spelled the other way, and (`follow`) what an older version of wax-player moved meanwhile. It has
 * a copy of title, artist, album and length: a track that is gone from the disk stays in its place, without a number (`id` null), and is itself
 * again when the file is back.
 *
 * A change says what is done, never how the playlist looks afterwards: "add these after line 12", "take out line 7". Two pages or devices that
 * change the same playlist do not undo each other's work, and nothing has to be asked. Lines have numbers of their own, never used again in
 * their playlist, so the same track can be in it twice.
 *
 * What is taken away can come back: a line for an hour (`put_back`, at its place), a playlist for 30 days (`restore`). Until then it counts
 * in what a profile may have.
 *
 * GET  /api/playlists?track=n    {"playlists", "deleted"}: mine, the last changed first, and how many can still come back; `has`: this track is in it
 * GET  /api/playlists?deleted=1  those that can still come back, each with `days_left`
 * GET  /api/playlists/<id>       one with its lines
 * POST /api/playlists            {"name", "track_ids" or "album_id"?, "id"?}: a new one
 * POST /api/player/play          {"playlist": id, "item"?, "shuffle"?} and queue/add {"playlist": id, "where"?}: `to_play`
 * POST /api/playlists/<id>/add   {"track_ids" or "album_id", "after"?, "once"?}: at the end, or after that line (0: at the start)
 *      .../remove {"items"}  .../put_back {"items"}  .../move {"items", "after"}  .../rename {"name"}  .../delete  .../restore
 *      .../purge                 a deleted one goes for good, to make room. Nothing else takes one away before its 30 days
 * `id` and `once` are 16 to 64 letters, digits, "-" and "_", made by chance by who asks: a request sent twice, as its answer was lost, counts once,
 * as long as what it made is still there.
 * Outside (server/door.py) it is all there too, for the profile of whoever signed in: a request has 64 KB at most, so many tracks come in parts, each
 * `add` with its own `once`; reading and changing go in turn; and a playlist of more than 20,000 tracks does not go into a queue.
 * An episode of a podcast can be a line too, by its number among `track_ids`, for whoever follows the podcast. Its line has `kind` "episode",
 * `can_play` and `why` (server/podcasts.py `as_line`), and `episodes` of a playlist says how many there are; `duration` leaves out those that cannot be
 * played. Such a line is never "gone from the disk": whoever follows the podcast again has it again.
 * Each answer is the playlist as in the list; for a new one and for `add` also `added`, the numbers of the new lines, and `missing`, how many of
 * the tracks are not in the library any more. `rev` goes up by one with each change: a page that sees it jump reads the playlist again.
 * A line that is gone already is no error. What is put after a line taken out within the hour goes to where that was, else to the end. */
object playlists {
    val PLAYLISTS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.playlists (
    id         TEXT PRIMARY KEY,           -- by chance, never used again
    profile    TEXT NOT NULL,
    name       TEXT NOT NULL,
    created    REAL NOT NULL,
    changed    REAL NOT NULL,
    rev        INTEGER NOT NULL DEFAULT 1,
    next_item  INTEGER NOT NULL DEFAULT 1, -- the number of the next line
    deleted_at REAL
);
CREATE INDEX IF NOT EXISTS u.playlists_profile ON playlists(profile);
CREATE TABLE IF NOT EXISTS u.playlist_tracks (
    playlist   TEXT NOT NULL,
    item       INTEGER NOT NULL,
    place      INTEGER NOT NULL,           -- among all the lines, those taken out too: they come back where they were
    track_path TEXT NOT NULL,
    title      TEXT NOT NULL,              -- these four as they were last seen, for a track that is gone
    artist     TEXT NOT NULL,
    album      TEXT NOT NULL,
    duration   REAL NOT NULL,
    added      REAL NOT NULL,
    once       TEXT NOT NULL DEFAULT '',   -- the request that added it
    removed_at REAL,
    PRIMARY KEY (playlist, item)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.playlist_tracks_place ON playlist_tracks(playlist, place);
CREATE INDEX IF NOT EXISTS u.playlist_tracks_path ON playlist_tracks(track_path);
CREATE INDEX IF NOT EXISTS u.playlist_tracks_removed ON playlist_tracks(removed_at) WHERE removed_at IS NOT NULL;
"""

    val ID_RE = re.compile("[A-Za-z0-9_-]{16,64}")
    val CHANGES = listOf("add", "remove", "put_back", "move", "rename", "delete", "restore", "purge")
    var MOST_LISTS = 500  // of a profile, deleted ones too
    var MOST_LINES = 50_000  // in all of a profile's playlists together
    val MOST_NAME = 200
    val KEEP_DAYS = 30  // a deleted playlist
    val KEEP_LINES = 3600.0  // seconds, a line that was taken out
    val COVERS = 4
    val LOOK_FOR_COVERS = 200  // lines, from the first one

    class PlaylistError(message: String, status: Int = 400) : ValueError(message) {
        var status = status
    }

    /** There is no such playlist, or not of this profile, or it is deleted: the answer never says which. */
    class NotHere(words: String = "") : KeyError(words)

    // ── reading ───────────────────────────────────────────────

    /** The covers of its first albums, and the pictures of its podcasts. */
    fun _covers(c: sqlite3.Connection, playlist: String, episodes: List<Dict>): List<String> {
        if (episodes.any { e -> truthy(e["art_hash"]) }) {
            return _mixedCovers(c, playlist, episodes.associate { e -> e.int("item") to e.strOrNull("art_hash") })
        }
        val found: MutableMap<Long, String> = mutableMapOf()
        for (r in c.execute(
            "SELECT a.id, a.art_hash FROM (SELECT track_path, place FROM u.playlist_tracks WHERE playlist = ? AND removed_at IS NULL ORDER BY place LIMIT ?) p" +
            " JOIN tracks t ON t.path = p.track_path JOIN albums a ON a.id = t.album_id WHERE a.art_hash != '' ORDER BY p.place",
            playlist, LOOK_FOR_COVERS,
        )) {
            found.getOrPut(r.long("id")) { r.str("art_hash") }
            if (len(found) == COVERS) {
                break
            }
        }
        return found.values.toMutableList()
    }

    fun _mixedCovers(c: sqlite3.Connection, playlist: String, pictures: Map<Int, String?>): List<String> {
        val found: MutableMap<Any?, String> = mutableMapOf()
        for (r in c.execute(
            "SELECT p.item, a.id, a.art_hash FROM u.playlist_tracks p LEFT JOIN tracks t ON t.path = p.track_path LEFT JOIN albums a ON a.id = t.album_id" +
            " WHERE p.playlist = ? AND p.removed_at IS NULL ORDER BY p.place LIMIT ?",
            playlist, LOOK_FOR_COVERS,
        )) {
            val picture = pictures[r.int("item")]?.ifEmpty { null } ?: r.strOrNull("art_hash")
            if (!picture.isNullOrEmpty()) {
                found.getOrPut(r["id"] or { picture }) { picture }
            }
            if (len(found) == COVERS) {
                break
            }
        }
        return found.values.toMutableList()
    }

    /** `episodes`: its lines that are episodes, when they were read already. */
    fun _brief(c: sqlite3.Connection, row: Map<String, Any?>, episodes: List<Dict>? = null): Dict {
        var episodes = episodes
        val decade = decades.ofId(row.str("id"))  // not in Python: it has no lines of its own (server/decades.kt)
        val n = c.execute(
            "SELECT COUNT(*) AS tracks, COALESCE(SUM(duration), 0) AS duration, " +
            "COALESCE(SUM(${podcasts.isLine("track_path")}), 0) AS episodes" +
            " FROM u.playlist_tracks WHERE playlist = ? AND removed_at IS NULL",
            row["id"],
        ).fetchone()!!
        var seconds = n["duration"] as Number
        if (truthy(n["episodes"])) {  // as they are now, and only those that can be played
            episodes = if (episodes == null) podcasts.lines(c, row.str("id")) else episodes
            if (episodes!!.isNotEmpty()) seconds = seconds.toDouble() + episodes.sumOf { e -> (if (truthy(e["why"])) 0.0 else e.num("duration")) - e.num("kept_duration") }
        }
        return dictOf(
            "id" to row["id"],
            "name" to row["name"],
            "tracks" to n["tracks"],
            "episodes" to n["episodes"],
            "duration" to seconds,
            "covers" to if (decade != null) listOf() else _covers(c, row.str("id"), episodes ?: listOf()),
            "created" to row["created"],
            "changed" to row["changed"],
            "deleted_at" to row["deleted_at"],
            "rev" to row["rev"], *(if (
            row["deleted_at"] == null) dictOf() else dictOf("days_left" to maxOf(0L, math.ceil(truediv(row.num("deleted_at") - time.time(), 86400) + KEEP_DAYS)))).pairs,
            *(if (decade != null) decades.brief(c, row, decade) else dictOf()).pairs,
        )
    }

    fun listing(deleted: Boolean = false, trackId: Long? = null): Dict {
        var gone: Any? = null
        var out: List<Dict> = listOf()
        database.lock().hold {
            val c = database.conn()
            val since = time.time() - KEEP_DAYS * 86400
            gone = c.execute("SELECT COUNT(*) FROM u.playlists WHERE profile = wax_profile() AND deleted_at > ?", since).fetchone()!![0]
            val rows = c.execute(
                "SELECT * FROM u.playlists WHERE profile = wax_profile() AND" + (if (
                deleted) " deleted_at > ? ORDER BY deleted_at DESC, id" else " deleted_at IS NULL AND ? ORDER BY changed DESC, id"),
                since,
            ).fetchall()
            out = rows.map { r -> _brief(c, r) }
            if (trackId != null) {
                val sql = "SELECT p.playlist FROM tracks t JOIN u.playlist_tracks p ON p.track_path = t.path WHERE t.id = ? AND p.removed_at IS NULL"
                val has = if (podcasts.isOne(trackId)) podcasts.listsWith(c, trackId) else c.execute(sql, trackId).map { r -> r[0] as String }.toMutableSet()
                out = out.filter { p -> "decade" !in p }.map { p -> dictOf(*p.pairs, "has" to (p["id"] in has)) }  // nothing can be added to one of a decade
            }
        }
        return dictOf("playlists" to out, "deleted" to gone)
    }

    /** The one way to a playlist, for whatever is done with it: this profile's own. `deleted`: one that can still come back, None: either.
     * NotHere: there is none, or it is somebody else's. The answer never says which. */
    fun _mine(c: sqlite3.Connection, playlist: String, deleted: Boolean? = false): sqlite3.Row {
        val row = c.execute("SELECT * FROM u.playlists WHERE id = ? AND profile = wax_profile()", playlist).fetchone()
        if (row == null || row["deleted_at"] != null && row.num("deleted_at") <= time.time() - KEEP_DAYS * 86400) {
            throw NotHere(playlist)
        }
        if (deleted != null && deleted != (row["deleted_at"] != null)) {
            throw NotHere(playlist)
        }
        return row
    }

    fun get(playlist: String): Dict {
        val decade = decades.ofId(playlist)
        if (decade != null) {  // also before it was made
            database.lock().hold {
                val c = database.conn()
                val row = c.execute("SELECT * FROM u.playlists WHERE id = ? AND profile = wax_profile() AND deleted_at IS NULL", playlist).fetchone()
                return dictOf(*_brief(c, row ?: decades.unmade(decade)).pairs, "items" to decades.lines(c, decade))
            }
        }
        val items: List<sqlite3.Row>
        val episodes: List<Dict>
        val brief: Dict
        database.lock().hold {
            val c = database.conn()
            val row = _mine(c, playlist)
            items = c.execute(
                "SELECT p.item, t.id, COALESCE(${database.TITLE}, p.title) AS title, CASE WHEN t.id IS NULL THEN p.artist ELSE ${database.ARTIST} END AS artist," +
                " COALESCE(a.title, p.album) AS album, t.album_id, COALESCE(a.art_hash, '') AS art_hash, COALESCE(t.duration, p.duration) AS duration," +
                " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked" +
                " FROM u.playlist_tracks p LEFT JOIN tracks t ON t.path = p.track_path LEFT JOIN albums a ON a.id = t.album_id" +
                " WHERE p.playlist = ? AND p.removed_at IS NULL ORDER BY p.place",
                playlist,
            ).fetchall()
            episodes = podcasts.lines(c, playlist)
            brief = _brief(c, row, episodes)
        }
        val told = episodes.associate { e -> e.int("item") to podcasts.asLine(e) }
        return dictOf(*brief.pairs, "items" to items.map { r -> told[r.int("item")] or { dictOf(*r.toDict().pairs, "liked" to truthy(r["liked"])) } }.toMutableList())
    }

    fun _plays(line: Dict): Boolean {
        return line["id"] != null && truthy(line.get("can_play", true as Any?))
    }

    /** The numbers of its tracks for the queue, those whose file is gone left out, and where that line is among them (its next one, when its own
     * file is gone). `most`: with more it is refused before they are read. NotHere: there is no such playlist of this profile. */
    fun toPlay(playlist: String, item: Any? = null, most: Int? = null): Pair<List<Long>, Int> {
        val decade = decades.ofId(playlist)
        if (decade != null) {
            if (most != null && decades.count(decade) > most) {
                throw PlaylistError("from outside, a queue holds ${s(most)} tracks at most", 409)
            }
            val ids = decades.tracks(decade)
            if (ids.isEmpty()) {
                throw PlaylistError("this playlist is empty", 409)
            }
            val at = if (item == null) 0 else ids.indexOf(_whole(item, "item"))
            if (at < 0) {
                throw PlaylistError("this track is not in the playlist any more", 409)
            }
            return Pair(ids, at)
        }
        if (most != null) {
            database.lock().hold {
                val c = database.conn()
                _mine(c, playlist)
                val here = "SELECT COUNT(*) FROM u.playlist_tracks p JOIN tracks t ON t.path = p.track_path WHERE p.playlist = ? AND p.removed_at IS NULL"
                if (int(c.execute(here, playlist).fetchone()!![0]) + podcasts.lines(c, playlist).count { e -> !truthy(e["why"]) } > most) {
                    throw PlaylistError("from outside, a queue holds ${s(most)} tracks at most", 409)
                }
            }
        }
        val items = get(playlist).list<Dict>("items")
        val here = items.filter { i -> _plays(i) }
        if (items.isEmpty()) {
            throw PlaylistError("this playlist is empty", 409)
        }
        if (here.isEmpty()) {
            val some = items.any { i -> "kind" in i }
            throw PlaylistError(if (some) "nothing in this playlist can be played now" else "the files of this playlist are gone", 409)
        }
        if (item == null) {
            return Pair(here.map { i -> i.long("id") }, 0)
        }
        val line = _whole(item, "item")
        val at = items.withIndex().filter { (_, i) -> eq(i["item"], line) }.map { (n, _) -> n }.firstOrNull()
        if (at == null) {
            throw PlaylistError("this track is not in the playlist any more", 409)
        }
        val start = items.cut(0, at).count { _plays(it) }
        if (start == len(here)) {
            if ("kind" in items[at]) {
                throw PlaylistError("this episode cannot be played, and nothing comes after it", 409)
            }
            throw PlaylistError("the file of this track is gone, and nothing comes after it", 409)
        }
        return Pair(here.map { i -> i.long("id") }, start)
    }

    // ── what a request says ───────────────────────────────────

    /** One line, as a profile's name (profiles.py), but the same one twice is allowed. */
    fun _name(asked: Any?): String {
        val name = if (asked is String) " ".join(asked.chars_.map { ch -> if (ch.isprintable()) ch else " " }.joinToString("").split()) else ""
        if (name.isEmpty()) {
            throw PlaylistError("a playlist needs a name")
        }
        if (len(name) > MOST_NAME) {
            throw PlaylistError("a name has $MOST_NAME characters at most")
        }
        return name
    }

    fun _whole(v: Any?, what: String): Long {
        if (!(v is Int || v is Long) || !(0 <= long(v))) {  // a Boolean is none, and below 2**63 is what a Long holds
            throw PlaylistError("$what must be a number")
        }
        return long(v)
    }

    fun _numbers(v: Any?, what: String): List<Long> {
        if (v !is List<*>) {
            throw PlaylistError("$what must be a list of numbers")
        }
        return v.map { n -> _whole(n, what) }
    }

    fun _chance(v: Any?, what: String): String {
        if (v == null) {
            return ""
        }
        if (v !is String || ID_RE.fullmatch(v) == null) {
            throw PlaylistError("$what must be 16 to 64 letters, digits, - or _")
        }
        return v
    }

    /** The tracks that a request names, in its order, and how many of them are not in the library any more. */
    fun _tracks(c: sqlite3.Connection, body: Dict): Pair<List<Map<String, Any?>>, Int> {
        val names = "${database.TITLE} AS title, ${database.ARTIST} AS artist, a.title AS album"
        val shown = "SELECT t.id, t.path, $names, t.duration FROM tracks t JOIN albums a ON a.id = t.album_id"
        if (body["album_id"] != null) {
            val rows = c.execute("$shown WHERE t.album_id = ? ORDER BY t.album_disc, ${database.TRACK_NO}, t.path", _whole(body["album_id"], "album_id")).fetchall()
            if (rows.isEmpty()) {
                throw PlaylistError("the album is not in the library", 404)
            }
            return Pair(rows, 0)
        }
        val ids = _numbers(body.get("track_ids", mutableListOf<Any?>()), "track_ids")
        if (len(ids) > MOST_LINES) {
            throw _full()
        }
        val known: MutableMap<Long, Map<String, Any?>> = mutableMapOf()
        for (i in 0 until len(ids) step 500) {
            val part = ids.cut(i, i + 500)
            known.putAll(c.execute("$shown WHERE t.id IN (${",".join(List(len(part)) { "?" })})", *part.toTypedArray()).associate { r -> r.long("id") to r })
        }
        val episodes = ids.filter { i -> podcasts.isOne(i) }.toMutableSet().toMutableList()
        if (episodes.isNotEmpty()) {
            known.putAll(podcasts.forLines(c, episodes))
        }
        val found = ids.filter { i -> i in known }.map { i -> known[i]!! }
        if (ids.isNotEmpty() && found.isEmpty()) {
            throw PlaylistError("not in the library any more", 404)
        }
        return Pair(found, len(ids) - len(found))
    }

    fun _full(): PlaylistError {
        return PlaylistError("your playlists can have ${f(MOST_LINES, ",")} tracks in all, deleted ones too: delete one for good to make room", 409)
    }

    // ── changing ──────────────────────────────────────────────

    /** What can no longer come back goes for good. `c` is the library connection, inside the caller's lock. */
    fun tidy(c: sqlite3.Connection) {
        val now = time.time()
        c.execute(
            "DELETE FROM u.playlist_tracks WHERE playlist IN (SELECT id FROM u.playlists /* every profile */ WHERE deleted_at <= ?)", now - KEEP_DAYS * 86400,
        )
        c.execute("DELETE FROM u.playlists /* every profile */ WHERE deleted_at <= ?", now - KEEP_DAYS * 86400)
        c.execute("DELETE FROM u.playlist_tracks WHERE removed_at <= ?", now - KEEP_LINES)
    }

    /** After a scan. Lines whose track has another name by now, that did not go with it (an older version does not know playlists), find it
     * by the names that were given up. And what a line says of its track is as the library shows it. */
    fun follow() {
        database.lock().hold {
            val c = database.conn()
            val news: MutableMap<String, MutableSet<String>> = mutableMapOf()
            for (r in c.execute(
                "SELECT DISTINCT p.track_path AS old, o.new FROM u.playlist_tracks p" +
                " JOIN u.old_names o ON o.kind = 'track' AND o.old = p.track_path AND p.added <= o.at" +
                " JOIN tracks t ON t.path = o.new WHERE NOT EXISTS (SELECT 1 FROM tracks h WHERE h.path = p.track_path)" +
                // a line that came to this name with its file: what was said of the name until then is about the file before it
                " AND o.at > COALESCE((SELECT MAX(b.at) FROM u.old_names b WHERE b.kind = 'track' AND b.new = p.track_path), 0)",
            )) {
                news.getOrPut(r.str("old")) { mutableSetOf() }.add(r.str("new"))
            }
            for ((old, new) in news) {
                if (len(new) == 1) {
                    c.execute("UPDATE u.playlist_tracks SET track_path = ? WHERE track_path = ?", *new.toTypedArray(), old)
                }
            }
            c.execute(
                "UPDATE u.playlist_tracks AS p SET title = s.title, artist = s.artist, album = s.album, duration = s.duration" +
                " FROM (SELECT t.path, ${database.TITLE} AS title, ${database.ARTIST} AS artist, a.title AS album, t.duration" +
                " FROM tracks t JOIN albums a ON a.id = t.album_id) s" +
                " WHERE s.path = p.track_path AND (p.title, p.artist, p.album, p.duration) IS NOT (s.title, s.artist, s.album, s.duration)",
            )
            c.commit()
        }
    }

    /** New lines at the end, numbered from `first`. */
    fun _put(c: sqlite3.Connection, playlist: String, rows: List<Map<String, Any?>>, first: Long, once: String): List<Long> {
        val who = profiles.current()
        val have = c.execute("SELECT COUNT(*) FROM u.playlists p JOIN u.playlist_tracks t ON t.playlist = p.id WHERE p.profile = ?", who).fetchone()!![0]
        if (long(have) + len(rows) > MOST_LINES) {
            throw _full()
        }
        val place = c.execute("SELECT COALESCE(MAX(place), -1) + 1 FROM u.playlist_tracks WHERE playlist = ?", playlist).fetchone()!![0]
        val now = time.time()
        c.executemany(
            "INSERT INTO u.playlist_tracks (playlist, item, place, track_path, title, artist, album, duration, added, once) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            rows.withIndex().map { (n, r) -> listOf(playlist, first + n, long(place) + n, r["path"], r["title"], r["artist"], r["album"], r["duration"], now, once) },
        )
        return (first until first + len(rows)).toMutableList()
    }

    /** These lines, in this order, right after that one (0: at the start; one gone for good, or None: at the end). Whether anything changed. */
    fun _order(c: sqlite3.Connection, playlist: String, moved: List<Long>, after: Long?): Boolean {
        val before = c.execute("SELECT item FROM u.playlist_tracks WHERE playlist = ? ORDER BY place", playlist).map { r -> long(r[0]) }
        val going = moved.toMutableSet()
        val stay = before.filter { i -> i !in going }
        val at: Int
        if (after == 0L) {
            at = 0
        } else if (after != null && after in going) {  // after itself: where that line was, among those that stay
            at = before.cut(0, before.indexOf(after)).count { i -> i !in going }
        } else {
            at = if (after != null && after in stay) stay.indexOf(after) + 1 else len(stay)
        }
        val now = (stay.cut(0, at) + moved + stay.cut(at)).toMutableList()
        if (now != before) {  // all of them anew: there are gaps where a line went for good
            c.executemany("UPDATE u.playlist_tracks SET place = ? WHERE playlist = ? AND item = ?", now.withIndex().map { (n, i) -> Triple(n, playlist, i) })
        }
        return now != before
    }

    fun create(body: Dict): Dict {
        val name = _name(body["name"]); val playlist = _chance(body["id"], "id").ifEmpty { uuid.uuid4().hex }
        if (playlist.startsWith("decade-")) {  // those are the server's (server/decades.kt)
            throw PlaylistError("choose another id", 409)
        }
        database.lock().hold {
            val c = database.conn()
            if (!profiles.exists(profiles.current())) {  // removed while this was on its way
                throw PlaylistError("this profile is gone", 409)
            }
            tidy(c)
            val there = c.execute("SELECT * FROM u.playlists /* every profile */ WHERE id = ?", playlist).fetchone()
            if (there != null) {  // asked before, and the answer was lost
                if (there.str("profile") != profiles.current() || there["deleted_at"] != null) {
                    throw PlaylistError("choose another id", 409)
                }
                c.commit()
                return dictOf(*_brief(c, there).pairs, "added" to mutableListOf<Any?>(), "missing" to 0)
            }
            val (rows, missing) = _tracks(c, body)
            if (int(c.execute("SELECT COUNT(*) FROM u.playlists WHERE profile = wax_profile()").fetchone()!![0]) >= MOST_LISTS) {
                throw PlaylistError("you can have $MOST_LISTS playlists, deleted ones too: delete one for good to make room", 409)
            }
            val now = time.time()
            c.execute(
                "INSERT INTO u.playlists (id, profile, name, created, changed, next_item) VALUES (?, ?, ?, ?, ?, ?)",
                playlist, profiles.current(), name, now, now, len(rows) + 1,
            )
            val added = _put(c, playlist, rows, 1L, "")
            c.commit()
            return dictOf(*_brief(c, _mine(c, playlist)).pairs, "added" to added, "missing" to missing)
        }
    }

    /** These lines are taken out, or put back. Whether anything changed. */
    fun _mark(c: sqlite3.Connection, playlist: String, items: List<Long>, out: Boolean): Boolean {
        val now = if (out) time.time() else null
        val sql = "UPDATE u.playlist_tracks SET removed_at = ? WHERE playlist = ? AND item = ? AND (removed_at IS NULL) = ?"
        return items.distinct().sumOf { i -> c.execute(sql, now, playlist, i, out).rowcount } > 0
    }

    /** NotHere: there is no such playlist of this profile. */
    fun change(playlist: String, what: String, body: Dict): Dict {
        database.lock().hold {
            val c = database.conn()
            tidy(c)
            val row = _mine(c, playlist, mapOf<String, Boolean?>("delete" to null, "restore" to null, "purge" to true).get(what, false))
            if (what == "purge") {
                c.execute("DELETE FROM u.playlist_tracks WHERE playlist = ?", playlist)
                c.execute("DELETE FROM u.playlists WHERE id = ? AND profile = wax_profile()", playlist)
                c.commit()
                return dictOf("id" to playlist, "purged" to true)
            }
            if (decades.ofId(playlist) != null && what in listOf("add", "remove", "put_back", "move")) {
                throw PlaylistError(decades.FOLLOWS, 409)
            }
            val more: Dict = dictOf()
            val now = time.time()
            val changed: Boolean
            if (what == "add") {
                changed = _add(c, row, body, more)
            } else if (what in listOf("remove", "put_back")) {
                changed = _mark(c, playlist, _numbers(body["items"], "items"), what == "remove")
            } else if (what == "move") {
                val asked = _numbers(body["items"], "items").distinct()
                val here = c.execute("SELECT item FROM u.playlist_tracks WHERE playlist = ? AND removed_at IS NULL", playlist).map { r -> long(r[0]) }.toMutableSet()
                val going = asked.filter { i -> i in here }
                changed = going.isNotEmpty() && _order(c, playlist, going, _whole(body["after"], "after"))
            } else if (what == "rename") {
                val name = _name(body["name"])
                changed = name != row["name"]
                c.execute("UPDATE u.playlists SET name = ? WHERE id = ? AND profile = wax_profile()", name, playlist)
            } else if (what in listOf("delete", "restore")) {
                changed = (row["deleted_at"] == null) == (what == "delete")
                if (changed) {
                    c.execute("UPDATE u.playlists SET deleted_at = ? WHERE id = ? AND profile = wax_profile()", if (what == "delete") now else null, playlist)
                }
            } else {
                throw KeyError(what)
            }
            if (changed) {
                c.execute("UPDATE u.playlists SET rev = rev + 1, changed = ? WHERE id = ? AND profile = wax_profile()", now, playlist)
            }
            c.commit()
            return dictOf(*_brief(c, _mine(c, playlist, null)).pairs, *more.pairs)
        }
    }

    fun _add(c: sqlite3.Connection, row: Map<String, Any?>, body: Dict, more: Dict): Boolean {
        val playlist = row.str("id"); val once = _chance(body["once"], "once")
        val after = if (body["after"] == null) null else _whole(body["after"], "after")
        if (once.isNotEmpty()) {
            val there = c.execute("SELECT item FROM u.playlist_tracks WHERE playlist = ? AND once = ? ORDER BY item", playlist, once).map { r -> long(r[0]) }
            if (there.isNotEmpty()) {
                more.putAll(dictOf("added" to there, "missing" to 0))
                return false
            }
        }
        val (rows, missing) = _tracks(c, body)
        if (rows.isEmpty()) {
            throw PlaylistError("say which tracks: track_ids or album_id")
        }
        val added = _put(c, playlist, rows, row.long("next_item"), once)
        c.execute("UPDATE u.playlists SET next_item = next_item + ? WHERE id = ? AND profile = wax_profile()", len(rows), playlist)
        if (after != null) {
            _order(c, playlist, added, after)
        }
        more.putAll(dictOf("added" to added, "missing" to missing))
        return true
    }
}
