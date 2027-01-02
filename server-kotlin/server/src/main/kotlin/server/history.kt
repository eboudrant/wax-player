package server

import base.*

/**
 * wax-player: listening history, one row per listen (u.listens in data/user.db)
 * Every time a track starts playing from our queue a row is opened; while it plays it is updated (seconds heard,
 * position) at most every 30 s, and it is closed when the track ends, is skipped, or playback stops. Title, artist,
 * album, genre and format are copied, so the history and its statistics survive files being renamed or removed.
 * The "plays" table (Last.fm rule: half the track or 4 minutes) stays as it is; `counted` marks the listens that are plays.
 * Each listen is a profile's (server/profiles.py): the one who put the track in the queue. Reading is the request's profile's.
 *
 * The history goes by `began`, when the sound began, not by the order the rows were written in: a client may tell of a listen
 * later. `started_at` cannot say it: for a track that went on at minute 30 it is 30 minutes too early.
 *
 * Outcomes: finished (reached the end), skipped (another track was started before the end), stopped (Stop, a long
 * pause, another source on the device, the device gone). "playing" is the open row of the current listen. */
object history {
    // As it was before profiles: server/profiles.py adds the profile column once (u.user_version 2)
    val LISTENS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.listens (
    id          INTEGER PRIMARY KEY,
    track_path  TEXT NOT NULL,
    album_key   TEXT NOT NULL,
    title       TEXT NOT NULL,
    artist      TEXT NOT NULL,
    album       TEXT NOT NULL,
    genre       TEXT NOT NULL DEFAULT '',
    year        INTEGER NOT NULL DEFAULT 0,
    codec       TEXT NOT NULL DEFAULT '',
    sample_rate INTEGER NOT NULL DEFAULT 0,
    bits        INTEGER NOT NULL DEFAULT 0,
    duration    REAL NOT NULL DEFAULT 0,
    started_at  REAL NOT NULL,
    ended_at    REAL NOT NULL,
    position    REAL NOT NULL DEFAULT 0,   -- where it stopped (seconds into the track)
    listened    REAL NOT NULL DEFAULT 0,   -- seconds actually heard
    outcome     TEXT NOT NULL DEFAULT 'playing',
    counted     INTEGER NOT NULL DEFAULT 0,
    renderer    TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS u.listens_started ON listens(started_at);
CREATE INDEX IF NOT EXISTS u.listens_track ON listens(track_path);
CREATE INDEX IF NOT EXISTS u.listens_album ON listens(album_key);
"""

    val SAVE_EVERY = 30.0  // seconds between updates of the open row
    val END_MARGIN = 5.0  // seconds before the end of a track where one that stops has finished it
    val PASS_THROUGH = 5.0  // a track skipped before this many seconds was only passed through (Back, Next): not kept
    var ROW_BYTES = 360  // disk per listen, indexes included (measured), for the size shown in Settings and the limit
    val LIMITS_MB = listOf(0, 10, 25, 50, 100, 250)  // 0: no limit

    val _cut: MutableList<Long> = sharedList()  // the listens that were open when the server stopped: a device may be in the middle of one still

    /** Create the table; once, copy the plays recorded before this history existed (one finished listen each).
     * u.user_version marks the copy as done, so a history emptied later is never filled again with old plays. */
    fun setup(c: sqlite3.Connection) {
        c.executescript(LISTENS_SCHEMA)
        if (int(c.execute("PRAGMA u.user_version").fetchone()!![0]) < 1) {
            c.execute(
                "INSERT INTO u.listens (track_path, album_key, title, artist, album, duration, started_at, ended_at, position," +
                " listened, outcome, counted, renderer)" +
                // a play was recorded when it counted: half the track or 4 minutes in (Last.fm rule), so it started that
                // much earlier; what came after is not known, it is taken as heard to the end
                " SELECT track_path, album_key, title, artist, album, duration, played_at - MIN(duration / 2, 240)," +
                " played_at - MIN(duration / 2, 240) + duration, duration, duration, 'finished', 1, renderer" +
                " FROM u.plays /* before profiles: every profile */ ORDER BY played_at",
            )
            c.execute("PRAGMA u.user_version = 1")
        }
        // rows left open by a crash or a restart: the listen stopped where it was last saved
        _cut.apply { clear() }.addAll(c.execute("SELECT id FROM u.listens /* every profile */ WHERE outcome = 'playing' ORDER BY id DESC LIMIT 100").map { r -> long(r[0]) })
        c.execute("UPDATE u.listens /* every profile */ SET outcome = 'stopped' WHERE outcome = 'playing'")
        c.commit()
    }

    /** At every start: rows without `began`, all of them the first time, and those an older version wrote after "Go back".
     * In one transaction: stopped half way, the file is left as it was. */
    fun setupBegan(c: sqlite3.Connection) {
        try {
            c.execute("BEGIN")
            if ("began" !in c.execute("PRAGMA u.table_info(listens)").map { r -> r[1] as String }.toMutableSet()) {
                c.execute("ALTER TABLE u.listens ADD COLUMN began REAL")
            }
            if (c.execute("SELECT 1 FROM u.listens /* every profile */ WHERE began IS NULL LIMIT 1").fetchone() != null) {
                val rows = c.execute("SELECT id, profile, began, started_at, ended_at FROM u.listens /* every profile */ ORDER BY id").fetchall()
                c.executemany("UPDATE u.listens /* every profile: by id */ SET began = ? WHERE id = ?", _inOrder(rows.map { r -> r.toList() }))
            }
            c.execute("CREATE INDEX IF NOT EXISTS u.listens_profile_began ON listens(profile, began)")
            c.execute("COMMIT")
        } catch (e: Throwable) {
            c.execute("ROLLBACK")
            throw e
        }
    }

    /** (began, id) for the rows (id, profile, began, started_at, ended_at) that have none: times that keep each profile's
     * rows in the order they were written in. The latest start up to that row, but no later than the earliest end from it
     * on: both only grow from row to row, also over a clock that was wrong for a while. And never before a row that has its
     * time already. */
    fun _inOrder(rows: List<List<Any?>>): List<Pair<Double, Long>> {
        val endFrom: MutableMap<Long, Double> = mutableMapOf()
        val ends: MutableMap<String, Double> = mutableMapOf()
        for ((n, who, began, _started, ended) in rows.reversed()) {
            if (began == null) {
                endFrom[long(n)] = minOf(float(ended), ends.get(who as String, float(ended))); ends[who as String] = endFrom[long(n)]!!
            }
        }
        val out = mutableListOf<Pair<Double, Long>>(); val start = mutableMapOf<String, Double>(); val had = mutableMapOf<String, Double>()
        for ((n, who_, began, started, _ended) in rows) {
            val who = who_ as String
            if (began == null) {
                start[who] = maxOf(float(started), start.get(who, float(started)))
                val t = minOf(start[who]!!, endFrom[long(n)]!!)
                out.add(Pair(maxOf(t, had.get(who, t)), long(n)))
            } else {
                had[who] = maxOf(float(began), had.get(who, float(began)))
            }
        }
        return out
    }

    /** A listen starts, in `profile`'s history (who put the track in the queue). */
    fun openListen(trackId: Long, position: Double, renderer: String, profile: String = profiles.MAIN): Long? {
        var profile = profile
        val rows = database.query(
            "SELECT t.path, ${database.TITLE} AS title, ${database.ARTIST} AS artist, t.genre, t.year, t.codec, t.sample_rate, t.bits, t.duration, " +
            " ${database.HOME_KEY} AS key, ${database.ALBUM} AS album, a.genre AS album_genre, a.year AS album_year" +
            " FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE t.id = ?",
            trackId,
        )
        if (rows.isEmpty()) {
            return null
        }
        val r = rows[0]
        val now = time.time()
        database.lock().hold {
            val c = database.conn()
            profile = profiles.chosen(profile)  // with the lock held: it may have been removed meanwhile
            // never before the listens already there: a clock set back or wrong for a while does not change their order
            val latest = c.execute("SELECT MAX(began) FROM u.listens WHERE profile = ?", profile).fetchone()!![0]
            val began = maxOf(now, float(latest or { now }))
            val cur = c.execute(
                "INSERT INTO u.listens (track_path, album_key, title, artist, album, genre, year, codec, sample_rate, bits, duration," +
                " started_at, ended_at, position, renderer, profile, began) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    r["path"], r["key"], r["title"], r["artist"], r["album"], r["genre"] or { r["album_genre"] or { "" } }, r["year"] or { r["album_year"] or { 0 } }, r["codec"] or {
                    "" }, r["sample_rate"] or { 0 }, r["bits"] or { 0 }, r["duration"] or { 0 }, now - position, now, position, renderer, profile, began,
            )
            c.commit()
            return cur.lastrowid?.toLong()
        }
    }

    /** A listen that is over, told later by a client (server/outbox.py), and the play it may be. `told`: the track's path, and
     * its texts for one that is no longer in the library. Inside the caller's lock. */
    fun addListen(c: sqlite3.Connection, told: Dict, who: String, began: Double, ended: Double, start: Double, position: Double, heard: Double, outcome: String, device: String) {
        var outcome = outcome
        val r = c.execute(
            "SELECT t.path, ${database.TITLE} AS title, ${database.ARTIST} AS artist, t.genre, t.year, t.codec, t.sample_rate, t.bits, t.duration, " +
            " ${database.HOME_KEY} AS key, ${database.ALBUM} AS album, a.genre AS album_genre, a.year AS album_year" +
            " FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE t.path = ?",
            told.getValue("path"),
        ).fetchone()
        val t = dictOf("genre" to "", "album_genre" to "", "year" to 0, "album_year" to 0, "codec" to "", "sample_rate" to 0, "bits" to 0, *told.pairs, *(r?.toDict() ?: dictOf()).pairs)
        val duration = float(t.getValue("duration") or { told.getValue("duration") })
        val counted = userdata.countsAsPlay(heard, duration)
        if (duration != 0.0 && position >= duration - END_MARGIN) {
            outcome = "finished"  // as for what the server plays
        }
        if (outcome == "skipped" && heard < PASS_THROUGH && !counted) {
            return  // only passed through
        }
        val cur = c.execute(
            "INSERT INTO u.listens (track_path, album_key, title, artist, album, genre, year, codec, sample_rate, bits, duration, started_at," +
            " ended_at, position, listened, outcome, counted, renderer, profile, began) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                t.getValue("path"), t.getValue("key"), t.getValue("title"), t.getValue("artist"), t.getValue("album"), t["genre"] or { t["album_genre"] or { "" } }, t["year"] or { t["album_year"] or { 0 } }, t["codec"] or {
                "" }, t["sample_rate"] or { 0 }, t["bits"] or { 0 }, duration, began - start, ended, position, heard, outcome, int(counted), device, who, began,
        )
        if (counted) {
            val at = minOf(ended, began + minOf(if (duration != 0.0) duration / 2 else 240.0, 240.0))  // when it became one
            c.execute(
                "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, renderer, profile, listen_id)" +
                " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                t.getValue("path"), t.getValue("key"), t.getValue("title"), t.getValue("artist"), t.getValue("album"), duration, at, device, who, cur.lastrowid,
            )
        }
    }

    fun updateListen(listenId: Long, position: Double, listened: Double, counted: Boolean, outcome: String = "playing") {
        database.lock().hold {
            val c = database.conn()
            c.execute(
                "UPDATE u.listens /* every profile: by id */ SET ended_at = ?, position = ?, listened = ?, counted = ?, outcome = ? WHERE id = ?",
                time.time(), position, listened, int(counted), outcome, listenId,
            )
            c.commit()
        }
        if (outcome != "playing") {
            prune()
        }
    }

    fun discard(listenId: Long) {
        database.lock().hold {
            val c = database.conn()
            c.execute("DELETE FROM u.listens /* every profile: by id */ WHERE id = ?", listenId)
            c.commit()
        }
    }

    // ── reading ───────────────────────────────────────────────

    /** The request's profile's listens, with the artist and album the library shows now, or as they were then for a track
     * no longer in it. */
    fun _rows(where: String, args: List<Any?>, limit: Int): MutableList<Dict> {
        return database.query(
            "SELECT l.id, COALESCE(${database.TITLE}, l.title) AS title, CASE WHEN t.id IS NULL THEN l.artist ELSE ${database.ARTIST} END AS artist," +
            " COALESCE(${database.ALBUM}, l.album) AS album, l.duration, l.started_at, l.ended_at, l.position, l.listened, l.outcome," +
            " l.renderer, t.id AS track_id, a.id AS album_id, a.art_hash" +
            " FROM u.listens l LEFT JOIN tracks t ON t.path = l.track_path LEFT JOIN albums a ON a.id = t.album_id" +
            " LEFT JOIN set_discs d ON d.disc_key = t.home_key" +
            " WHERE l.profile = wax_profile()$where ORDER BY l.began DESC, l.id DESC LIMIT ?",
            *args.toTypedArray(), limit,
        )
    }

    /** The listens before that one. One that is gone (the size limit, only passed through) leaves its number: by that, then. */
    fun _before(listenId: Long): Pair<String, List<Any?>> {
        val r = database.query("SELECT began FROM u.listens /* every profile: by id */ WHERE id = ?", listenId)
        return if (r.isNotEmpty()) Pair(" AND (l.began, l.id) < (?, ?)", listOf(r[0]["began"], listenId)) else Pair(" AND l.id < ?", listOf(listenId))
    }

    /** Newest first; `before` is the id of the last row already shown. */
    fun page(before: Long? = null, limit: Int = 50): Dict {
        var limit = limit
        limit = maxOf(1, minOf(int(limit), 200))
        val items = if (before != null && before != 0L) _before(before).let { (where, args) -> _rows(where, args, limit) } else _rows("", listOf(), limit)
        return dictOf("items" to items, "next_before" to (if (len(items) == limit) items.last()["id"] else null))
    }

    fun get(listenId: Long): Dict? {
        val rows = _rows(" AND l.id = ?", listOf(listenId), 1)
        return if (rows.isNotEmpty()) rows[0] else null
    }

    /** The latest listen before `before_id` whose track is still in the library (Back past the start of the queue).
     * Several listens of the same track in a row count as one step. */
    fun previousPlayable(beforeId: Long?, skipTrack: Long? = null): Dict? {
        val (where, args) = if (beforeId != null && beforeId != 0L) _before(beforeId) else Pair("", listOf())
        val rows = _rows(" AND t.id IS NOT NULL" + where, args, 50)
        for (r in rows) {
            if (!eq(r["track_id"], skipTrack)) {
                return r
            }
        }
        return null
    }

    /** Where `profile`'s last listen of this track stopped, if it stopped part way (0 when it finished or never played). */
    fun resumePoint(trackId: Long, profile: String = profiles.MAIN): Double {
        // "+": by the index of the track; else SQLite reads the profile's whole history, newest first, until it finds one
        val rows = database.query(
            "SELECT l.position, l.duration, l.outcome FROM u.listens l JOIN tracks t ON t.path = l.track_path" +
            " WHERE l.profile = ? AND t.id = ? ORDER BY +l.began DESC, l.id DESC LIMIT 1",
            profile, trackId,
        )
        if (rows.isEmpty() || rows[0].str("outcome") !in listOf("stopped", "playing")) {
            return 0.0
        }
        val pos = rows[0].num("position"); val dur = rows[0].numOrNull("duration")
        return if (10 <= pos && pos < (dur ?: 0.0) - 10) pos else 0.0
    }

    /** When the last start of the server cut off this device's listen of that track, as last saved. 0: it was not in one, or nothing is written
     * down of it (incognito). */
    fun cutAt(trackId: Long, renderer: String, profile: String = profiles.MAIN): Double {
        val ids = _cut.toList()
        val rows = if (ids.isNotEmpty()) database.query("SELECT MAX(l.ended_at) AS at FROM u.listens l JOIN tracks t ON t.path = l.track_path WHERE +l.profile = ? AND t.id = ? AND l.renderer = ?" + " AND l.id IN (${",".join(List(len(ids)) { "?" })})", profile, trackId, renderer, *ids.toTypedArray()) else listOf()
        return if (rows.isNotEmpty()) rows[0].numOrNull("at") ?: 0.0 else 0.0
    }

    /** The listen that the last start of the server cut off, when the device is still in it: {"id", "listened", "counted", "ended_at"}.
     * Not one that had ended by itself, and not when the device is before the place where it was: the track plays anew. */
    fun cutOff(trackId: Long, position: Double, renderer: String, profile: String = profiles.MAIN): Dict? {
        val ids = _cut.toList()
        if (ids.isEmpty()) {
            return null
        }
        val rows = database.query(
            "SELECT l.id, l.position, l.listened, l.counted, l.ended_at FROM u.listens l JOIN tracks t ON t.path = l.track_path" +
            " WHERE +l.profile = ? AND t.id = ? AND l.renderer = ?" +
            " AND l.id IN (${",".join(List(len(ids)) { "?" })})",
            profile, trackId, renderer, *ids.toTypedArray(),
        )
        if (rows.isEmpty() || position < rows[0].num("position") - 2) {  // 2: a device says whole seconds, or late ones
            return null
        }
        if (!_cut.remove(rows[0].long("id"))) throw ValueError("list.remove(x): x not in list")
        return rows[0]
    }

    // ── size limit (Settings) ─────────────────────────────────

    fun limitMb(): Int {
        val v = renderers.loadSettings().get("history_limit_mb", 0)
        return if (LIMITS_MB.any { eq(it, v) }) int(v) else 0
    }

    fun setLimitMb(mb: Int): Dict {
        if (mb !in LIMITS_MB) {
            throw ValueError("limit must be one of (${LIMITS_MB.joinToString()})")
        }
        renderers.saveSettings("history_limit_mb" to mb)
        prune()
        return usage()
    }

    fun usage(): Dict {
        val r = database.query("SELECT COUNT(*) AS n, MIN(started_at) AS first FROM u.listens /* every profile: the disk used */")[0]
        return dictOf("listens" to r["n"], "bytes" to r.long("n") * ROW_BYTES, "first" to r["first"], "limit_mb" to limitMb(), "limits_mb" to LIMITS_MB.toMutableList())
    }

    /** Remove the oldest listens beyond the size limit (the plays counted per track stay in u.plays). The limit is for
     * each profile, so one who listens a lot never pushes out another's history. */
    fun prune(): Int {
        val mb = limitMb()
        if (mb == 0) {
            return 0
        }
        val keep = int(truediv(mb * 1_000_000, ROW_BYTES))
        var removed = 0
        database.lock().hold {
            val c = database.conn()
            for ((profile, n_) in c.execute("SELECT profile, COUNT(*) FROM u.listens GROUP BY profile").fetchall()) {
                val n = int(n_)
                if (n > keep) {
                    c.execute(
                        "DELETE FROM u.listens WHERE id IN (SELECT id FROM u.listens WHERE profile = ? ORDER BY began, id LIMIT ?)",
                        profile, n - keep,
                    )
                    removed += n - keep
                }
            }
            c.commit()
        }
        return removed
    }
}
