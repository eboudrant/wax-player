package server

import base.*

/**
 * wax-player: the owner's own data (tags, likes, plays)
 * Likes and plays are each profile's own, tags are shared and remember who added them (server/profiles.py).
 * Kept in data/user.db, apart from library.db, which is only a cache of the music files and can be deleted to rescan.
 * Rows are keyed by album key (folder + album title) and track path, never by internal ids, so they survive rescans.
 * The file is attached to the library connection as schema "u", so queries can join both. */
object userdata {
    // The tables as they were before profiles: server/profiles.py adds the profile columns once (u.user_version 2)
    val USER_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.this_server (id TEXT NOT NULL);
INSERT INTO u.this_server SELECT lower(hex(randomblob(16))) WHERE NOT EXISTS (SELECT 1 FROM u.this_server);
CREATE TABLE IF NOT EXISTS u.album_tags (
    album_key TEXT NOT NULL,
    tag       TEXT NOT NULL,
    created   REAL NOT NULL,
    PRIMARY KEY (album_key, tag)
);
CREATE INDEX IF NOT EXISTS u.album_tags_tag ON album_tags(tag);

CREATE TABLE IF NOT EXISTS u.likes (
    kind    TEXT NOT NULL CHECK (kind IN ('album', 'track')),
    key     TEXT NOT NULL,             -- album key or track path
    created REAL NOT NULL,
    PRIMARY KEY (kind, key)
);

-- One row per listen that counted (half the track or 4 minutes). Title, artist and album are copied so the history
-- and the statistics survive files being renamed or removed.
CREATE TABLE IF NOT EXISTS u.plays (
    id         INTEGER PRIMARY KEY,
    track_path TEXT NOT NULL,
    album_key  TEXT NOT NULL,
    title      TEXT NOT NULL,
    artist     TEXT NOT NULL,
    album      TEXT NOT NULL,
    duration   REAL NOT NULL,
    played_at  REAL NOT NULL,
    renderer   TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS u.plays_track ON plays(track_path);
CREATE INDEX IF NOT EXISTS u.plays_album ON plays(album_key);
CREATE INDEX IF NOT EXISTS u.plays_time ON plays(played_at);

-- When each like and each tag was last changed, on or off: an unlike leaves no row above, and what a client says later
-- must not undo what was done after it. What is liked and tagged is only in the tables above.
CREATE TABLE IF NOT EXISTS u.last_changes (
    what    TEXT NOT NULL CHECK (what IN ('album', 'track', 'tag')),  -- a like of an album or a track, a tag of an album
    profile TEXT NOT NULL,             -- '' for a tag: they are everybody's
    key     TEXT NOT NULL,             -- album key or track path
    tag     TEXT NOT NULL DEFAULT '',  -- its casefold
    at      REAL NOT NULL,
    PRIMARY KEY (what, profile, key, tag)
);
CREATE INDEX IF NOT EXISTS u.last_changes_key ON last_changes(key);

-- What a track or an album was called before its folder moved, for what is said about it later under that name.
-- An album split into several has a row for each.
CREATE TABLE IF NOT EXISTS u.old_names (
    kind TEXT NOT NULL CHECK (kind IN ('album', 'track')),
    old  TEXT NOT NULL,
    new  TEXT NOT NULL,
    at   REAL NOT NULL,                -- when the old name was given up
    PRIMARY KEY (kind, old, new, at)
);
CREATE INDEX IF NOT EXISTS u.old_names_new ON old_names(kind, new);
"""

    val MAX_TAG_LENGTH = 40
    val MAX_TAGS_PER_ALBUM = 30
    val OLD_NAMES_DAYS = 365

    fun cleanTag(tag: Any?): String {
        return " ".join(str(tag).encode("utf-8", "ignore").decode().split()).cut(0, MAX_TAG_LENGTH)  // half a character is none
    }

    @Volatile
    var tagsCount = 0  // changes of albums' tags since the start: server/news.py tells of them

    /** A like or a tag was changed at that time; the latest time stays. Inside the caller's lock. */
    fun changed(c: sqlite3.Connection, what: String, profile: String, key: String, at: Double, tag: String = "") {
        tagsCount += if (what == "tag") 1 else 0
        c.execute(
            "INSERT INTO u.last_changes (what, profile, key, tag, at) VALUES (?, ?, ?, ?, ?)" +
            " ON CONFLICT (what, profile, key, tag) DO UPDATE SET at = MAX(at, excluded.at)",
            what, profile, key, tag.casefold(), at,
        )
    }

    /** These tracks or albums have another name now, all at once. Older names that led to the one given up lead to the new
     * one. A name that something else has now still leads on for what was said before it was given up, and one that is back
     * where it was leads to itself. */
    fun _newNames(c: sqlite3.Connection, kind: String, moves: List<Pair<String, String>>) {
        val now = time.time()
        c.execute("DELETE FROM u.old_names WHERE at < ?", now - OLD_NAMES_DAYS * 86400)
        val news: MutableMap<String, MutableList<String>> = mutableMapOf()
        for ((old, new) in moves) {
            if (old != new) {
                news.getOrPut(old) { mutableListOf() }.add(new)
            }
        }
        val rows: MutableList<List<Any?>> = news.entries.flatMap { (old, names) -> names.map { new -> listOf(old, new, now) } }.toMutableList()
        for (old in news.keys) {
            for ((before, at) in c.execute("SELECT old, at FROM u.old_names WHERE kind = ? AND new = ?", kind, old).fetchall()) {
                rows.addAll(news[old]!!.map { new -> listOf(before, new, at) })
            }
        }
        c.executemany("DELETE FROM u.old_names WHERE kind = ? AND new = ?", news.keys.map { old -> Pair(kind, old) })
        c.executemany(
            "INSERT OR IGNORE INTO u.old_names (kind, old, new, at) VALUES (?, ?, ?, ?)",
            rows.map { r -> (listOf(kind) + r) },
        )
    }

    /** The dates of the likes and tags go along; the later one stays. */
    fun moveChanges(c: sqlite3.Connection, kind: String, old: String, news: List<String>) {
        val which = if (kind == "track") "what = 'track'" else "what != 'track'"
        for (new in news) {
            c.execute(
                "INSERT INTO u.last_changes (what, profile, key, tag, at) SELECT what, profile, ?, tag, at FROM u.last_changes WHERE key = ? AND $which" +
                " ON CONFLICT (what, profile, key, tag) DO UPDATE SET at = MAX(at, excluded.at)",
                new, old,
            )
        }
        c.execute("DELETE FROM u.last_changes WHERE key = ? AND $which", old)
    }

    /** Albums whose tracks changed album (discs merged into one album, or a box split back into its albums): the
     * owner's data follows. `moves`: old album key -> the keys its tracks have now; `track_keys`: track path -> its new
     * key; `alive`: keys that still exist. `c` is the library connection, inside the caller's lock.
     * - Plays follow their track. Plays of tracks no longer in the library go with the album's first new key.
     * - Tags and the like go to every album the old one became, when the old one is gone (a split box keeps them on
     *   each disc). An album that still exists keeps them: a stray track leaving it takes nothing.
     * - The cover the owner picked and album info found online follow only a plain merge or rename (one new album):
     *   the parts of a split album have other titles and are looked up again; misses and automatic picks are dropped.
     * - same_album: the new one is the same album (its other copy, its new folder), not one that this joins: a cover that somebody chose
     *   wins there over one that was found by itself, and "Use my files" stays chosen. */
    fun moveAlbumKeys(c: sqlite3.Connection, moves: Map<String, Set<String>>, trackKeys: Map<String, String>? = null, alive: Set<String> = setOf(), sameAlbum: Boolean = false) {
        val trackKeys = trackKeys ?: mapOf()
        for ((old, news_) in moves) {
            val news = news_.sorted()
            c.executemany(
                "UPDATE u.plays /* every profile */ SET album_key = ? WHERE album_key = ? AND track_path = ?",
                trackKeys.entries.filter { (_, new) -> new in news }.map { (path, new) -> Triple(new, old, path) },
            )
            c.executemany(
                "UPDATE u.listens /* every profile */ SET album_key = ? WHERE album_key = ? AND track_path = ?",
                trackKeys.entries.filter { (_, new) -> new in news }.map { (path, new) -> Triple(new, old, path) },
            )
            if (old in alive) {
                continue
            }
            _newNames(c, "album", news.map { new -> Pair(old, new) })
            moveChanges(c, "album", old, news)
            c.execute("UPDATE u.plays /* every profile */ SET album_key = ? WHERE album_key = ?", news[0], old)
            c.execute("UPDATE u.listens /* every profile */ SET album_key = ? WHERE album_key = ?", news[0], old)
            for (new in news) {
                c.execute(
                    "INSERT OR IGNORE INTO u.album_tags (album_key, tag, created, added_by) SELECT ?, tag, created, added_by FROM u.album_tags WHERE album_key = ?",
                    new, old,
                )
                c.execute(
                    "INSERT OR IGNORE INTO u.likes (profile, kind, key, created) SELECT profile, kind, ?, created FROM u.likes WHERE kind = 'album' AND key = ?",
                    new, old,
                )
            }
            if (len(news) == 1) {
                if (sameAlbum && c.execute("SELECT 1 FROM u.album_covers WHERE album_key = ? AND auto = 0 AND digest != ''", old).fetchone() != null) {
                    c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND auto = 1", news[0])
                }
                c.execute(
                    "INSERT OR IGNORE INTO u.album_covers (album_key, digest, source, url, chosen_at, auto)" +
                    " SELECT ?, digest, source, url, chosen_at, auto FROM u.album_covers" +
                    " WHERE album_key = ? AND auto = 0 AND (digest != '' OR ?)",   // '': "Use my files", so none is looked for
                    news[0], old, sameAlbum,
                )
                c.execute(
                    "INSERT OR IGNORE INTO u.album_info (album_key, status, data, fetched_at, error)" +
                    " SELECT ?, status, data, fetched_at, error FROM u.album_info WHERE album_key = ? AND status = 'found'",
                    news[0], old,
                )
                c.execute(
                    "INSERT OR IGNORE INTO u.album_discogs (album_key, kind, discogs_id, checked_at)" +
                    " SELECT ?, kind, discogs_id, checked_at FROM u.album_discogs WHERE album_key = ? AND kind != ''",
                    news[0], old,
                )
                c.execute(
                    "INSERT OR IGNORE INTO u.album_labels (album_key, mbid, labels, released, checked_at)" +
                    " SELECT ?, mbid, labels, released, checked_at FROM u.album_labels WHERE album_key = ? AND labels != '[]'",
                    news[0], old,
                )
            }
            c.execute("DELETE FROM u.album_tags WHERE album_key = ?", old)
            c.execute("DELETE FROM u.likes /* every profile */ WHERE kind = 'album' AND key = ?", old)
            c.execute("DELETE FROM u.album_covers WHERE album_key = ?", old)
            c.execute("DELETE FROM u.album_info WHERE album_key = ?", old)
            c.execute("DELETE FROM u.album_discogs WHERE album_key = ?", old)
            c.execute("DELETE FROM u.album_labels WHERE album_key = ?", old)
            c.execute("DELETE FROM u.album_loudness WHERE album_key = ?", old)  // other tracks now: measured again
        }
    }

    /** What tracks have (likes, plays, listens, places in playlists) goes to the same tracks under another name: of a folder renamed, or of the
     * copy kept when another goes away. `moves`: track path -> its new one, all at once: files numbered anew take each other's names.
     * `c` is the library connection, inside the caller's lock. */
    fun moveTracks(c: sqlite3.Connection, moves: Map<String, String>) {
        var moves = moves.filter { (old, new) -> old != new }
        _newNames(c, "track", moves.toList())
        if ((moves.keys and moves.values.toMutableSet()).isNotEmpty()) {  // by way of a name that no file has
            _moveTracks(c, moves.keys.associateWith { old -> "$old\u001fmoving" })
            moves = moves.entries.associate { (old, new) -> "$old\u001fmoving" to new }
        }
        _moveTracks(c, moves)
    }

    fun _moveTracks(c: sqlite3.Connection, moves: Map<String, String>) {
        for ((old, new) in moves) {
            c.execute(
                "INSERT OR IGNORE INTO u.likes (profile, kind, key, created) SELECT profile, kind, ?, created FROM u.likes WHERE kind = 'track' AND key = ?",
                new, old,
            )
            moveChanges(c, "track", old, listOf(new))
            c.execute("DELETE FROM u.likes /* every profile */ WHERE kind = 'track' AND key = ?", old)
            c.execute("UPDATE u.plays /* every profile */ SET track_path = ? WHERE track_path = ?", new, old)
            c.execute("UPDATE u.listens /* every profile */ SET track_path = ? WHERE track_path = ?", new, old)
            c.execute("UPDATE u.playlist_tracks SET track_path = ? WHERE track_path = ?", new, old)
            c.execute("UPDATE OR IGNORE u.album_set_tracks SET track_path = ? WHERE track_path = ?", new, old)
            c.execute("DELETE FROM u.album_set_tracks WHERE track_path = ?", old)
            c.execute("UPDATE OR IGNORE u.track_edits SET track_path = ? WHERE track_path = ?", new, old)
            c.execute("DELETE FROM u.track_edits WHERE track_path = ?", old)
        }
    }

    // ── tags ──────────────────────────────────────────────────

    fun albumKey(albumId: Long): String {
        val rows = database.query("SELECT key FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty()) {
            throw KeyError("album not found")
        }
        return rows[0].str("key")
    }

    /** The tag as other albums have it: "Late Night" is their "late night", not a second tag. (What a client tells
     * later stays as it was told: `tag_at`.) */
    fun _asWritten(c: sqlite3.Connection, key: String, tag: String): String {
        val r = c.execute(
            "SELECT t.tag FROM u.album_tags t JOIN albums a ON a.key = t.album_key WHERE a.key != ? AND one_case(t.tag) = ?" +  // what is shown (`all_tags`)
            " GROUP BY t.tag ORDER BY COUNT(*) DESC, t.tag LIMIT 1",
            key, database.oneCase(tag),
        ).fetchone()
        return if (r != null) r.str("tag") else tag
    }

    /** The album's tags become `tags`: the ones already there keep who added them, new ones are the request's profile's. */
    fun setAlbumTags(albumId: Long, tags: List<Any?>): List<String> {
        val key = albumKey(albumId)
        var clean: MutableList<String> = mutableListOf()
        for (t_ in tags) {
            val t = cleanTag(t_)
            if (t.isNotEmpty() && t.casefold() !in clean.map { c -> c.casefold() }.toMutableSet()) {
                clean.add(t)
            }
        }
        clean = clean.cut(0, MAX_TAGS_PER_ALBUM)
        val now = time.time()
        database.lock().hold {
            val c = database.conn()
            val have = c.execute("SELECT tag, created, added_by FROM u.album_tags WHERE album_key = ?", key).associate { r -> r[0] as String to r }.toMutableMap()
            clean = clean.map { t -> if (t in have) t else _asWritten(c, key, t) }.toMutableList()
            c.execute("DELETE FROM u.album_tags WHERE album_key = ?", key)
            val rows = clean.map { t -> if (t in have) listOf(key, t, have[t]!![1], have[t]!![2]) else listOf(key, t, now, profiles.current()) }
            c.executemany("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", rows)
            for (t in (have.keys - clean.toMutableSet()) + (clean.toMutableSet() - have.keys)) {  // added or taken away
                changed(c, "tag", "", key, now, t)
            }
            c.commit()
        }
        return clean
    }

    /** casefold -> the rows of an album's tags that are the same tag */
    fun _tagsOf(c: sqlite3.Connection, key: String): Map<String, List<sqlite3.Row>> {
        val out: MutableMap<String, MutableList<sqlite3.Row>> = mutableMapOf()
        for (r in c.execute("SELECT tag, created FROM u.album_tags WHERE album_key = ?", key)) {
            out.getOrPut(r.str("tag").casefold()) { mutableListOf() }.add(r)
        }
        return out
    }

    fun _tagChanged(c: sqlite3.Connection, key: String, tag: String, same: List<sqlite3.Row>): Double {
        return (listOf(_lastChange(c, "tag", "", key, tag)) + same.map { r -> r.num("created") }).max()
    }

    /** Whether this tag can be added: it is there, there is room, or it changes nothing any more. */
    fun tagFits(c: sqlite3.Connection, key: String, tag: String, at: Double): Boolean {
        val tags = _tagsOf(c, key)
        val same = tags.get(tag.casefold(), listOf())
        return same.isNotEmpty() || len(tags) < MAX_TAGS_PER_ALBUM || at <= _tagChanged(c, key, tag, same)
    }

    /** A tag added or taken away at that time and told later: False when something later was done about it already, or
     * there is no room. Inside the caller's lock. */
    fun tagAt(c: sqlite3.Connection, who: String, key: String, tag: String, on: Boolean, at: Double): Boolean {
        val same = _tagsOf(c, key).get(tag.casefold(), listOf())
        if (at <= _tagChanged(c, key, tag, same) || on && !tagFits(c, key, tag, at)) {
            return false
        }
        changed(c, "tag", "", key, at, tag)
        if (on && same.isEmpty()) {
            c.execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, ?)", key, tag, at, who)
        }
        if (!on) {
            c.executemany("DELETE FROM u.album_tags WHERE album_key = ? AND tag = ?", same.map { r -> Pair(key, r["tag"]) })
        }
        return true
    }

    /** Tags in use, with how many albums of the current library carry them (most used first). */
    fun allTags(): List<Dict> {
        return database.query(
            "SELECT t.tag, COUNT(a.id) AS count FROM u.album_tags t JOIN albums a ON a.key = t.album_key GROUP BY t.tag ORDER BY count DESC, t.tag COLLATE NOCASE",
        )
    }

    // ── likes ─────────────────────────────────────────────────

    val LIKES_SAID = 30  // of each profile, for what is on screen elsewhere: a device away for longer reads them with its next page
    var _said: MutableMap<String, MutableList<Dict>> = sharedMap()
    var _saidLast = 0L

    /** With the database's lock held. The numbers go up, also over a restart of the server. */
    fun _say(who: String, kind: String, itemId: Long, liked: Boolean) {
        _saidLast = maxOf(_saidLast + 1, long(time.time() * 1000))
        val before = (_said[who] ?: listOf()).filter { s -> !eq(Pair(s["kind"], s["id"]), Pair(kind, itemId)) }
        _said[who] = (before + listOf(dictOf("n" to _saidLast, "kind" to kind, "id" to itemId, "liked" to liked))).cut(-LIKES_SAID)
    }

    /** The last likes of this person, the newest last: /api/player carries them, so that each screen shows a like made on another. */
    fun likesSaid(who: String): List<Dict> {
        return _said[who] ?: listOf()
    }

    /** A like that came by its key, for the open pages, if it is in the library; an episode's by its number. With the database's lock held. */
    fun say(c: sqlite3.Connection, who: String, kind: String, key: String, liked: Boolean) {
        if (kind == "episode") {
            return _say(who, kind, long(key), liked)
        }
        val sql = if (kind == "album") "SELECT id FROM albums WHERE key = ?" else "SELECT id FROM tracks WHERE path = ?"
        val r = c.execute(sql, key).fetchone()
        if (r != null) {
            _say(who, kind, r.long("id"), liked)
        }
    }

    fun _lastChange(c: sqlite3.Connection, what: String, profile: String, key: String, tag: String = ""): Double {
        val r = c.execute("SELECT at FROM u.last_changes WHERE what = ? AND profile = ? AND key = ? AND tag = ?", what, profile, key, tag.casefold()).fetchone()
        return if (r != null) r.num("at") else 0.0
    }

    /** A like or an unlike made at that time and told later: False when something later was done about it already.
     * Inside the caller's lock. */
    fun likeAt(c: sqlite3.Connection, who: String, kind: String, key: String, liked: Boolean, at: Double): Boolean {
        val r = c.execute("SELECT created FROM u.likes WHERE profile = ? AND kind = ? AND key = ?", who, kind, key).fetchone()
        if (at <= maxOf(_lastChange(c, kind, who, key), if (r != null) r.num("created") else 0.0)) {
            return false
        }
        changed(c, kind, who, key, at)
        if (liked) {
            c.execute("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, ?, ?, ?)", who, kind, key, at)
        } else {
            c.execute("DELETE FROM u.likes WHERE profile = ? AND kind = ? AND key = ?", who, kind, key)
        }
        return true
    }

    fun setLike(kind: String, itemId: Long, liked: Boolean): Boolean {
        if (kind == "episode") {
            database.lock().hold {
                podcasts.like(itemId, liked)
                _say(profiles.chosen(profiles.current()), kind, itemId, liked)
            }
            return liked
        }
        val key: String
        if (kind == "album") {
            key = albumKey(itemId)
        } else if (kind == "track") {
            val rows = database.query("SELECT path FROM tracks WHERE id = ?", itemId)
            if (rows.isEmpty()) {
                throw KeyError("track not found")
            }
            key = rows[0].str("path")
        } else {
            throw ValueError("kind must be album, track or episode")
        }
        val now = time.time()
        database.lock().hold {
            val c = database.conn()
            val who = profiles.chosen(profiles.current())  // with the lock held: a profile removed meanwhile gets nothing any more
            changed(c, kind, who, key, now)
            if (liked) {
                c.execute("INSERT OR IGNORE INTO u.likes (profile, kind, key, created) VALUES (?, ?, ?, ?)", who, kind, key, now)
            } else {
                c.execute("DELETE FROM u.likes WHERE profile = ? AND kind = ? AND key = ?", who, kind, key)
            }
            c.commit()
            _say(who, kind, itemId, liked)
        }
        return liked
    }

    /** Liked tracks still in the library, most recently liked first. */
    fun likedTracks(): List<Dict> {
        return database.query(
            "SELECT t.id, ${database.TITLE} AS title, ${database.ARTIST} AS artist, t.duration, t.album_id, a.title AS album, a.art_hash" +
            " FROM u.likes l JOIN tracks t ON t.path = l.key JOIN albums a ON a.id = t.album_id" +
            " WHERE l.profile = wax_profile() AND l.kind = 'track' ORDER BY l.created DESC",
        )
    }

    // ── plays ─────────────────────────────────────────────────

    /** Last.fm rule: half the track or 4 minutes, whichever comes first; tracks under 30 s never count. */
    fun countsAsPlay(listened: Double, duration: Double): Boolean {
        if (duration != 0.0 && duration < 30.0) {
            return false
        }
        return listened >= minOf(if (duration != 0.0) duration / 2 else 240.0, 240.0)
    }

    /** A play that counted, for `profile` (who put the track in the queue); `listen_id`: the listen it is part of. */
    fun recordPlay(trackId: Long, renderer: String = "", profile: String = profiles.MAIN, listenId: Long? = null) {
        var profile = profile
        val rows = database.query(
            "SELECT t.path, ${database.TITLE} AS title, ${database.ARTIST} AS artist, t.duration, ${database.HOME_KEY} AS key, ${database.ALBUM} AS album" +
            " FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE t.id = ?",
            trackId,
        )
        if (rows.isEmpty()) {
            return
        }
        val r = rows[0]
        database.lock().hold {
            val c = database.conn()
            profile = profiles.chosen(profile)  // with the lock held: it may have been removed meanwhile
            c.execute(
                "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at, renderer, profile, listen_id)" +
                " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                r["path"], r["key"], r["title"], r["artist"], r["album"], r["duration"], time.time(), renderer, profile, listenId,
            )
            c.commit()
        }
    }

    /** The request's profile's listening statistics, over everything or the last `days` days. */
    fun stats(days: Int? = null, limit: Int = 20): Dict {
        val since = if (days != null && days != 0) time.time() - days * 86400.0 else 0
        // a track still in the library shows the artist and album it has there now: its album may have been corrected since
        val artist = "CASE WHEN t.id IS NULL THEN p.artist ELSE ${database.ARTIST} END"
        val one = database.query(
            "SELECT COUNT(*) AS plays, COALESCE(SUM(p.duration), 0) AS seconds, COUNT(DISTINCT p.track_path) AS tracks," +
            " COUNT(DISTINCT COALESCE(d.album_key, p.album_key)) AS albums, COUNT(DISTINCT one_case($artist)) AS artists, MIN(played_at) AS first" +
            " FROM u.plays p LEFT JOIN set_discs d ON d.disc_key = p.album_key LEFT JOIN tracks t ON t.path = p.track_path" +
            " WHERE p.profile = wax_profile() AND played_at >= ?",
            since,
        )[0]
        val topAlbums = database.query(
            "SELECT COALESCE(d.album_key, p.album_key) AS key, COALESCE(a.title, MAX(p.album)) AS album," +
            " COUNT(*) AS plays, a.id, a.artist, a.art_hash FROM u.plays p LEFT JOIN set_discs d ON d.disc_key = p.album_key" +
            " LEFT JOIN albums a ON a.key = COALESCE(d.album_key, p.album_key) WHERE p.profile = wax_profile() AND p.played_at >= ?" +
            " GROUP BY COALESCE(d.album_key, p.album_key) ORDER BY plays DESC, MAX(p.played_at) DESC LIMIT ?",
            since, limit,
        )
        val topTracks = database.query(
            "SELECT p.track_path, MAX(COALESCE(${database.TITLE}, p.title)) AS title, MAX($artist) AS artist," +
            " COALESCE(${database.ALBUM}, MAX(p.album)) AS album, COUNT(*) AS plays, t.id, t.album_id, a.art_hash" +
            " FROM u.plays p LEFT JOIN tracks t ON t.path = p.track_path" +
            " LEFT JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key WHERE p.profile = wax_profile() AND p.played_at >= ?" +
            " GROUP BY p.track_path ORDER BY plays DESC, MAX(p.played_at) DESC LIMIT ?",
            since, limit,
        )
        val topArtists = database.query(
            // one artist also when two albums write the name with other capital letters: called as it was played most (SQLite takes MAX's row)
            "SELECT artist, plays, tracks FROM (SELECT artist, SUM(plays) AS plays, SUM(tracks) AS tracks, MAX(plays) FROM (" +
            "SELECT artist, COUNT(*) AS plays, COUNT(DISTINCT track_path) AS tracks FROM (SELECT $artist AS artist, p.track_path" +
            " FROM u.plays p LEFT JOIN tracks t ON t.path = p.track_path WHERE p.profile = wax_profile() AND p.played_at >= ?)" +
            " WHERE artist != '' GROUP BY artist) GROUP BY one_case(artist)) ORDER BY plays DESC LIMIT ?",
            since, limit,
        )
        val recent = database.query(
            "SELECT COALESCE(${database.TITLE}, p.title) AS title, $artist AS artist," +
            " COALESCE(${database.ALBUM}, p.album) AS album, p.played_at, t.id, t.album_id, a.art_hash" +
            " FROM u.plays p LEFT JOIN tracks t ON t.path = p.track_path LEFT JOIN albums a ON a.id = t.album_id" +
            " LEFT JOIN set_discs d ON d.disc_key = t.home_key" +
            " WHERE p.profile = wax_profile() ORDER BY p.played_at DESC LIMIT ?",
            limit,
        )
        for (row in topAlbums + topTracks) {
            row.remove("key")
            row.remove("track_path")
        }
        return dictOf("days" to days, "totals" to one, "top_albums" to topAlbums, "top_tracks" to topTracks, "top_artists" to topArtists, "recent" to recent)
    }
}
