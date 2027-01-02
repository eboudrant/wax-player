package server

import base.*
import kotlin.math.abs
import server.albumedits.EDITS_SCHEMA
import server.albumsets.SET_SCHEMA
import server.boxsets.BOX_SCHEMA
import server.covers.COVERS_SCHEMA
import server.covers.chosen
import server.discogs.DISCOGS_SCHEMA
import server.labels.LABELS_SCHEMA
import server.loudness.LOUDNESS_SCHEMA
import server.loudness.albumLufs
import server.metadata.INFO_SCHEMA
import server.metadata.getInfo
import server.moved.MOVED_SCHEMA
import server.outbox.OUTBOX_SCHEMA
import server.playlists.PLAYLISTS_SCHEMA
import server.playlists.tidy
import server.tracktitles.TITLES_SCHEMA
import server.userdata.USER_SCHEMA

/**
 * wax-player: library database (sqlite3 from the standard library)
 * One connection shared by the HTTP threads and the scanner thread, serialized with a lock. */
object database {
    val SCHEMA = """
-- AUTOINCREMENT: a removed track's or album's id is never given to another, so a queue or an open page never means other music
CREATE TABLE IF NOT EXISTS tracks (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    path         TEXT NOT NULL UNIQUE,      -- virtual path: relative to its music folder, "@name/" prefix for extra folders
    folder       TEXT NOT NULL,             -- relative parent folder
    mtime        REAL NOT NULL,
    size         INTEGER NOT NULL,
    cue          TEXT NOT NULL DEFAULT '',  -- the cue sheets it was read with (scanner._note_cue)
    title        TEXT NOT NULL DEFAULT '',
    artist       TEXT NOT NULL DEFAULT '',
    album        TEXT NOT NULL DEFAULT '',
    album_artist TEXT NOT NULL DEFAULT '',
    track_no     INTEGER NOT NULL DEFAULT 0,
    disc_no      INTEGER NOT NULL DEFAULT 0,      -- as tagged (or from the disc folder)
    year         INTEGER NOT NULL DEFAULT 0,
    genre        TEXT NOT NULL DEFAULT '',
    duration     REAL NOT NULL DEFAULT 0,
    codec        TEXT NOT NULL DEFAULT '',
    sample_rate  INTEGER NOT NULL DEFAULT 0,
    bits         INTEGER NOT NULL DEFAULT 0,
    channels     INTEGER NOT NULL DEFAULT 0,
    has_art      INTEGER NOT NULL DEFAULT 0,
    album_id     INTEGER,
    album_disc   INTEGER NOT NULL DEFAULT 0,      -- disc in its album, set when grouping (a box set renumbers its discs)
    home_key     TEXT NOT NULL DEFAULT '',        -- key of its album before the owner's sets (server/albumsets.py)
    disc_name    TEXT NOT NULL DEFAULT '',        -- name of its disc, in a set or a box set
    set_no       INTEGER,                         -- its number in a set the owner made one disc of; NULL: the tag's (track_no)
    home_disc    INTEGER,                         -- album_disc without the sets: from the folder, the title, the tag or a box set
    -- what the track shows instead of its tags, from the owner's corrections of its album (server/albumedits.py); NULL: its tags
    edit_album        TEXT,
    edit_album_artist TEXT,
    edit_title        TEXT,
    edit_artist       TEXT,
    edit_year         INTEGER,
    edit_genre        TEXT
);
CREATE INDEX IF NOT EXISTS tracks_album ON tracks(album_id);

CREATE TABLE IF NOT EXISTS albums (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    key           TEXT NOT NULL UNIQUE,     -- folder + album title: stable id across rescans
    title         TEXT NOT NULL,
    artist        TEXT NOT NULL,
    year          INTEGER NOT NULL DEFAULT 0,
    genre         TEXT NOT NULL DEFAULT '',
    folder        TEXT NOT NULL,
    track_count   INTEGER NOT NULL DEFAULT 0,
    duration      REAL NOT NULL DEFAULT 0,
    format        TEXT NOT NULL DEFAULT '', -- e.g. "FLAC 16/44.1"
    added_at      REAL NOT NULL DEFAULT 0,  -- newest file mtime in the album
    art_hash      TEXT NOT NULL DEFAULT '', -- content hash: art URLs change when the image changes
    art_src       TEXT NOT NULL DEFAULT '', -- file the art came from (image or track)
    art_src_mtime REAL NOT NULL DEFAULT 0,
    file_values   TEXT NOT NULL DEFAULT ''  -- JSON: title, artist, year and genre from the tags, when the owner corrected one
);

-- files of a kind that is not played (media.unplayed), as they were: not asked again what they are until they change, or their kind is played
CREATE TABLE IF NOT EXISTS left_out (
    path  TEXT PRIMARY KEY,
    kind  TEXT NOT NULL,                -- "ALAC"
    mtime REAL NOT NULL,
    size  INTEGER NOT NULL
);

-- one colour for each cover (server/covercolors.py), '' for a cover without one; no row: not looked for yet
CREATE TABLE IF NOT EXISTS cover_colors (
    art_hash TEXT PRIMARY KEY,
    color    TEXT NOT NULL
);

-- the pictures of podcasts (server/podcastpictures.py): a hash of the address, never the address
CREATE TABLE IF NOT EXISTS podcast_pictures (
    address  TEXT PRIMARY KEY,
    art_hash TEXT NOT NULL,             -- '' for one that could not be had
    due      REAL NOT NULL              -- when it is asked for again
);

-- the outlines of episodes (server/episodewave.py): a hash of the feed's address and the episode's key in it
CREATE TABLE IF NOT EXISTS podcast_outlines (
    key      TEXT PRIMARY KEY,
    duration REAL NOT NULL,
    points   BLOB,                      -- 1000 of 0 to 255; NULL for one that could not be made, or not yet
    size     INTEGER NOT NULL,          -- of the file it was made from: another one has another outline
    due      REAL NOT NULL              -- when it is tried again
);

-- the episodes whose outline was begun before anybody played them (server/episodeahead.py): each one, whatever became of it
CREATE TABLE IF NOT EXISTS podcast_ahead (
    id       INTEGER PRIMARY KEY,
    episode  TEXT NOT NULL,             -- as podcast_outlines.key
    podcast  TEXT NOT NULL,             -- a hash too
    begun    REAL NOT NULL,
    size     INTEGER NOT NULL,          -- bytes: all of them before the download, then those that came
    was      TEXT NOT NULL              -- '' begun, ready, failed, cut, later; unfit: ready, but another file played; played: given up no more
);

-- the albums the owner grouped into sets (server/albumsets.py), as they would be in `albums`
CREATE TABLE IF NOT EXISTS set_discs (
    disc_key      TEXT PRIMARY KEY,         -- their own album key: the owner's data about them stays under it
    album_key     TEXT NOT NULL,            -- the set's album
    album_id      INTEGER,                  -- the id it had in `albums`, and has again when it leaves the set
    position      INTEGER NOT NULL,         -- number of its first disc in the set
    merged        INTEGER NOT NULL DEFAULT 0, -- the set is one disc: it stands for this album everywhere
    disc_count    INTEGER NOT NULL DEFAULT 1, -- how many discs it has by itself
    name          TEXT NOT NULL,
    title         TEXT NOT NULL,
    artist        TEXT NOT NULL,
    year          INTEGER NOT NULL,
    genre         TEXT NOT NULL,
    folder        TEXT NOT NULL,
    track_count   INTEGER NOT NULL,
    duration      REAL NOT NULL,
    format        TEXT NOT NULL,
    added_at      REAL NOT NULL,
    art_hash      TEXT NOT NULL DEFAULT '',
    art_src       TEXT NOT NULL DEFAULT '',
    art_src_mtime REAL NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS set_discs_album ON set_discs(album_key);
"""

    // full-text search over the tracks as they are shown (external content: rebuilt after each scan)
    val SEARCH_SCHEMA = """
CREATE VIEW IF NOT EXISTS tracks_shown AS
    SELECT id, COALESCE(edit_title, title) AS title, COALESCE(edit_artist, artist) AS artist, COALESCE(edit_album, album) AS album,
           COALESCE(edit_album_artist, album_artist) AS album_artist FROM tracks;
CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(
    title, artist, album, album_artist, content='tracks_shown', content_rowid='id', tokenize='unicode61 remove_diacritics 2'
);
"""

    // columns added since the first version: (table, column, type)
    val NEW_COLUMNS = listOf(
        listOf("tracks", "album_disc", "INTEGER NOT NULL DEFAULT 0"),
        listOf("tracks", "home_key", "TEXT NOT NULL DEFAULT ''"),
        listOf("tracks", "disc_name", "TEXT NOT NULL DEFAULT ''"),
        listOf("tracks", "set_no", "INTEGER"),
        listOf("tracks", "home_disc", "INTEGER"),
        listOf("tracks", "edit_album", "TEXT"),
        listOf("tracks", "edit_album_artist", "TEXT"),
        listOf("tracks", "edit_artist", "TEXT"),
        listOf("tracks", "edit_year", "INTEGER"),
        listOf("tracks", "edit_genre", "TEXT"),
        listOf("tracks", "edit_title", "TEXT"),
        listOf("tracks", "cue", "TEXT NOT NULL DEFAULT ''"),
        listOf("albums", "file_values", "TEXT NOT NULL DEFAULT ''"),
        listOf("set_discs", "merged", "INTEGER NOT NULL DEFAULT 0"),
        listOf("set_discs", "disc_count", "INTEGER NOT NULL DEFAULT 1"),
    )

    /** Once, for a library made before ids were AUTOINCREMENT: the same rows with the same ids, in tables that never give an id twice. */
    fun _neverReuseIds(c: sqlite3.Connection) {
        val made = listOf("tracks", "albums").associate { t -> t to c.execute("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", t).fetchone()!![0] as String }.toMutableMap()
        val old = made.filter { (_, sql) -> "AUTOINCREMENT" !in sql.upper() }.associate { (t, sql) -> t to sql }.toMutableMap()
        if (old.isEmpty()) {
            return
        }
        c.commit()
        c.execute("BEGIN IMMEDIATE")  // all of it or nothing: stopped halfway, the next start finds the library as it was
        try {
            c.execute("DROP VIEW IF EXISTS tracks_shown")  // it names tracks; _setup_library makes it again
            for ((table, made_) in old) {
                var sql = made_
                val indexes = c.execute("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL", table).map { r -> r[0] as String }
                sql = sql.replaceFirst("INTEGER PRIMARY KEY", "INTEGER PRIMARY KEY AUTOINCREMENT").replaceFirst(table, "${s(table)}_new")
                c.execute(sql)
                c.execute("INSERT INTO ${s(table)}_new SELECT * FROM ${s(table)}")
                c.execute("DROP TABLE ${s(table)}")
                c.execute("ALTER TABLE ${s(table)}_new RENAME TO ${s(table)}")
                for (index in indexes) {
                    c.execute(index)
                }
            }
            if ("albums" in old) {  // an album inside a set keeps its id for the day it leaves: not for another either
                val last = c.execute("SELECT MAX(id) FROM (SELECT id FROM albums UNION ALL SELECT album_id FROM set_discs)").fetchone()!![0] or { 0 }
                c.execute("DELETE FROM sqlite_sequence WHERE name = 'albums'")
                c.execute("INSERT INTO sqlite_sequence (name, seq) VALUES ('albums', ?)", last)
            }
            c.commit()
        } catch (e: Throwable) {
            c.rollback()
            throw e
        }
    }

    /** The tables of library.db, also for a library made by an earlier version. */
    fun _setupLibrary(c: sqlite3.Connection) {
        c.executescript(SCHEMA + lyrics.LYRICS_SCHEMA)
        for ((table, name, kind) in NEW_COLUMNS) {
            if (name !in c.execute("PRAGMA table_info(${s(table)})").map { r -> r[1] }.toMutableSet()) {
                c.execute("ALTER TABLE ${s(table)} ADD COLUMN ${s(name)} ${s(kind)}")
            }
        }
        _neverReuseIds(c)
        c.execute("CREATE TABLE IF NOT EXISTS this_library (id TEXT NOT NULL)")
        if (c.execute("SELECT 1 FROM this_library").fetchone() == null) {
            c.execute("INSERT INTO this_library VALUES (lower(hex(randomblob(8))))")
            c.commit()
        }
        c.execute("CREATE INDEX IF NOT EXISTS tracks_home ON tracks(home_key)")
        // the album list reads these two and no track: with the whole table to go through, it came from the disk each time
        c.execute("CREATE INDEX IF NOT EXISTS tracks_disc ON tracks(album_id, album_disc)")
        c.execute("CREATE INDEX IF NOT EXISTS tracks_disc_name ON tracks(album_id, album_disc, disc_name) WHERE disc_name != ''")
        val fts = c.execute("SELECT sql FROM sqlite_master WHERE name = 'tracks_fts'").fetchone()
        val old = fts != null && "tracks_shown" !in (fts[0] as String)  // it indexed the tags, not what is shown
        if (old) {
            c.execute("DROP TABLE tracks_fts")
        }
        val view = c.execute("SELECT sql FROM sqlite_master WHERE name = 'tracks_shown'").fetchone()
        if (view != null && "edit_title" !in (view[0] as String)) {
            c.execute("DROP VIEW tracks_shown")
        }
        c.executescript(SEARCH_SCHEMA)
        if (old) {
            c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
            c.commit()
        }
    }

    /** What two spellings of one name have in common: "BICEP" and "Bicep" are one artist, as on the page (library.js `artistKey`). */
    val oneCase = lruCache(65536) { name: String? ->
        (name or { "" }).strip().casefold()
    }

    /** Names with how much there is of each: those that differ by their capital letters only become one, called as most of it is. */
    fun <N : Number> oneSpelling(counts: Map<String, N>): MutableMap<String, N> {
        data class Same(var name: String, var n: N, var total: N?)
        val out: MutableMap<String, Same> = mutableMapOf()
        for ((name, n) in counts) {
            val same = out.getOrPut(oneCase(name)) { Same(name, n, null) }
            if (n.toDouble() > same.n.toDouble()) {
                same.name = name
                same.n = n
            }
            same.total = _sum(same.total, n)
        }
        return out.values.associate { (name, _, total) -> name to total!! }.toMutableMap()
    }

    /** `a + b` of two numbers of one kind, `a` null for the 0 it starts from. */
    @Suppress("UNCHECKED_CAST")
    fun <N : Number> _sum(a: N?, b: N): N = if (a == null) b else (if (b is Int) a.toInt() + b else if (b is Long) a.toLong() + b else a.toDouble() + b.toDouble()) as N

    /** What a name is sorted by, as the page sorts the albums: no accents, no case, and numbers by their value ("Volume 2" before "Volume 10"). */
    val nameOrder = lruCache(65536) { asked: String? ->
        var name = asked
        if (name.isNullOrEmpty()) {
            return@lruCache null
        }
        if (!name.isascii()) {
            name = unicodedata.normalize("NFD", name).chars_.filter { c -> unicodedata.combining(c) == 0 }.joinToString("")
        }
        re.sub("[0-9]+", { m -> m[0]!!.lstrip("0").zfill(12) }, name.lower())
    }

    var _lock = threading.RLock()
    @Volatile
    var _conn: sqlite3.Connection? = null

    /** Open (or reopen, e.g. in tests) the shared connection, with the owner's data attached as schema "u". */
    fun connect(dbFile: Path? = null, userDbFile: Path? = null): sqlite3.Connection {
        val dbFile = dbFile ?: config.DB_FILE
        val userDbFile = userDbFile ?: (if (dbFile != config.DB_FILE) dbFile.parent / "user.db" else config.USER_DB_FILE)
        _lock.hold {
            if (_conn != null) {
                _conn!!.close()
            }
            _conn = sqlite3.connect(str(dbFile), checkSameThread = false, only = _lock)
            _conn!!.rowFactory = sqlite3.Row
            _conn!!.createFunction("name_order", 1, { name: String? -> nameOrder(name) }, deterministic = true)
            _conn!!.createFunction("one_case", 1, { name: String? -> oneCase(name) }, deterministic = true)
            _conn!!.execute("PRAGMA journal_mode=WAL")
            _setupLibrary(_conn!!)
            _conn!!.execute("ATTACH DATABASE ? AS u", str(userDbFile))
            _conn!!.execute("PRAGMA u.journal_mode=WAL")
            _conn!!.executescript(USER_SCHEMA)

            history.setup(_conn!!)

            profiles.setup(_conn!!)  // the one migration of profiles, and wax_profile() for the queries below
            history.setupBegan(_conn!!)

            _conn!!.executescript(outbox.OUTBOX_SCHEMA)

            _conn!!.executescript(playlists.PLAYLISTS_SCHEMA)
            _conn!!.executescript(radio.RADIO_SCHEMA)  // not in Python
            playlists.tidy(_conn!!)

            podcasts.setup(_conn!!)
            podcasts.tidy(_conn!!)
            _conn!!.commit()

            _conn!!.executescript(metadata.INFO_SCHEMA)

            _conn!!.executescript(loudness.LOUDNESS_SCHEMA)

            _conn!!.executescript(covers.COVERS_SCHEMA)

            _conn!!.executescript(boxsets.BOX_SCHEMA)

            _conn!!.executescript(discogs.DISCOGS_SCHEMA)

            _conn!!.executescript(labels.LABELS_SCHEMA)

            _conn!!.executescript(albumsets.SET_SCHEMA)

            _conn!!.executescript(albumedits.EDITS_SCHEMA)

            _conn!!.executescript(tracktitles.TITLES_SCHEMA)

            _conn!!.executescript(moved.MOVED_SCHEMA)
            return _conn!!
        }
    }

    fun conn(): sqlite3.Connection {
        return _conn or { connect() }
    }

    /** A change has begun and is not kept yet. */
    fun _changing(): Boolean {
        try {
            return _conn != null && _conn!!.inTransaction
        } catch (e: sqlite3.ProgrammingError) {  // closed
            return false
        }
    }

    /** The lock, for writing: a change that failed half way is taken back, so that the next one does not keep it. Only what began here. */
    class _Work : With<Unit> {
        var mine: Boolean? = null

        override fun enter() {
            _lock.acquire()
            mine = !_changing()
        }

        override fun exit(error: Throwable?): Boolean {
            try {
                if (error != null && mine == true && _changing()) {
                    _conn!!.rollback()
                }
            } finally {
                _lock.release()
            }
            return false
        }
    }

    fun lock(): _Work {
        return _Work()
    }

    fun query(sql: String, vararg args: Any?): MutableList<Dict> {
        _lock.hold {
            return conn().execute(sql, *args).fetchall().map { r -> r.toDict() }.toMutableList()
        }
    }

    val ALBUM_LIST_COLUMNS = "id, key, title, artist, year, genre, track_count, duration, format, added_at, art_hash, folder"

    // The album a track belongs to apart from the owner's sets (tracks t, albums a): what is written about a track (plays,
    // listens, loudness) goes under this key, so it stays with the disc when the set is taken apart
    val HOME_KEY = "COALESCE(NULLIF(t.home_key, ''), a.key)"

    // The name of a track's album in History and Stats (set_discs d, albums a): in a set, its disc's, which is the album it was; but a set
    // made one disc is the album (server/albumsets.py)
    val ALBUM = "COALESCE(CASE WHEN d.merged THEN NULL ELSE d.title END, a.title)"

    // The number a track shows (tracks t)
    val TRACK_NO = "COALESCE(t.set_no, t.track_no)"

    // What a track shows (tracks t): the owner's correction of its title (server/tracktitles.py) or album (server/albumedits.py), else its tag
    val TITLE = "COALESCE(t.edit_title, t.title)"
    val ARTIST = "COALESCE(t.edit_artist, t.artist)"
    val YEAR = "COALESCE(t.edit_year, t.year)"
    val GENRE = "COALESCE(t.edit_genre, t.genre)"

    /** Album folder as the owner knows it, e.g. /volume1/music/Artist - Album. */
    fun displayPath(folder: String): String {
        return libraries.display(folder)
    }

    // The owner's data per album: tags (joined with the unit separator, shared), liked and play count (the request's profile)
    val _ALBUM_USER_COLUMNS = 
        "(SELECT group_concat(tag, char(31)) FROM u.album_tags t WHERE t.album_key = albums.key) AS tags," +
        " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'album' AND l.key = albums.key) AS liked," +
        " (SELECT COUNT(*) FROM u.plays p WHERE p.profile = wax_profile() AND p.album_key = albums.key)" +
        " + (SELECT COUNT(*) FROM set_discs d CROSS JOIN u.plays p ON p.album_key = d.disc_key" +
        " WHERE p.profile = wax_profile() AND d.album_key = albums.key) AS plays," +
        " (SELECT COUNT(DISTINCT album_disc) FROM tracks t WHERE t.album_id = albums.id) AS discs," +
        " (SELECT color FROM cover_colors c WHERE c.art_hash = albums.art_hash) AS cover_color"

    fun _withUserData(album: Dict): Dict {
        album["tags"] = if (truthy(album["tags"])) album.str("tags").split("\u001f").sortedBy { it.casefold() }.toMutableList() else mutableListOf<String>()
        album["liked"] = truthy(album["liked"])
        album["set"] = album.str("key").startsWith("set\u001f")  // grouped by the owner (server/albumsets.py)
        return album
    }

    /** Album id -> [[disc number, name]] for sets and box sets: the library finds an album by the names of its discs. */
    fun _discNames(): Map<Long, List<Any?>> {
        val out: MutableMap<Long, MutableList<Any?>> = mutableMapOf()
        for (r in query("SELECT DISTINCT album_id, album_disc, disc_name FROM tracks WHERE disc_name != '' ORDER BY album_id, album_disc")) {
            out.getOrPut(r.long("album_id")) { mutableListOf() }.add(listOf(r["album_disc"], r["disc_name"]))
        }
        return out
    }

    /** How loud the albums are (LUFS, server/loudness.py): by album key; and by album id -> [[disc number, loudness]] in the owner's sets,
     * whose discs keep their own. For a client that turns loud ones down by itself. */
    fun _loudness(): Pair<Map<String, Double>, Map<Long, List<Any?>>> {
        val loud = query("SELECT album_key, lufs FROM u.album_loudness WHERE abs(lufs) < 1000").associate { r -> r.str("album_key") to round(r.num("lufs"), 2) }.toMutableMap()
        val discs: MutableMap<Long, MutableList<Any?>> = mutableMapOf()
        for (r in query(
            "SELECT DISTINCT t.album_id, t.album_disc, t.home_key FROM set_discs d CROSS JOIN tracks t ON t.home_key = d.disc_key WHERE NOT d.merged ORDER BY 1, 2",
        )) {
            if (r.str("home_key") in loud) {
                discs.getOrPut(r.long("album_id")) { mutableListOf() }.add(listOf(r["album_disc"], loud[r.str("home_key")]!!))
            }
        }
        val merged: MutableMap<String, MutableList<Pair<Double?, Double>>> = mutableMapOf()
        for (r in query("SELECT album_key, disc_key, duration FROM set_discs WHERE merged")) {
            merged.getOrPut(r.str("album_key")) { mutableListOf() }.add(Pair(loud[r.str("disc_key")], r.num("duration")))
        }
        for ((key, values) in merged) {  // one album: one level
            val lufs = loudness.albumLufs(values)
            if (lufs != null) {
                loud[key] = lufs
            }
        }
        return Pair(loud, discs)
    }

    fun listAlbums(): MutableList<Dict> {
        // SQL is safe here: column lists are module constants, values are bound parameters
        val rows = query("SELECT $ALBUM_LIST_COLUMNS, $_ALBUM_USER_COLUMNS FROM albums ORDER BY name_order(artist), year, name_order(title)")
        val names = _discNames()
        val (loud, loudDiscs) = _loudness()
        val out: MutableList<Dict> = mutableListOf()
        for (r in rows) {
            val a = _withUserData(r)
            val key = a.pop("key") as String
            if (key in loud) {
                a["loudness"] = loud[key]
            }
            if (a.long("id") in loudDiscs) {
                a["disc_loudness"] = loudDiscs[a.long("id")]
            }
            if (a.long("id") in names) {
                a["disc_names"] = names[a.long("id")]
            }
            out.add(a)
        }
        return out
    }

    /** An album's title and cover, for what plays: get_album reads all its tracks, plays and info. {} when it is gone.
     * `cover_color` is None when nobody looked for it yet (server/covercolors.py). */
    fun albumHead(albumId: Long): Dict {
        val rows = query("SELECT title, a.art_hash, color AS cover_color FROM albums a LEFT JOIN cover_colors c ON c.art_hash = a.art_hash WHERE id = ?", albumId)
        return if (rows.isNotEmpty()) rows[0] else dictOf()
    }

    fun getAlbum(albumId: Long): Dict? {
        val rows = query("SELECT $ALBUM_LIST_COLUMNS, $_ALBUM_USER_COLUMNS FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty()) {
            return null
        }
        val album = _withUserData(rows[0])

        val key = album.pop("key") as String
        album["info"] = metadata.getInfo(key)
        album["labels"] = labels.named(albumId)
        album["discogs_url"] = discogs.pageUrl(key, album.dictOrNull("info") ?: dictOf())
        album["discogs_covers"] = discogs.enabled()  // the cover picker asks Discogs too
        album["cover_source"] = (covers.chosen(key) ?: dictOf()).get("source", "")  // set when the owner picked the cover
        album["cover_page"] = discogs.credit(key, album.strOrNull("art_hash"))
        album["path"] = displayPath(album.str("folder"))
        val tracks = query(
            "SELECT id, COALESCE(edit_title, title) AS title, COALESCE(edit_artist, artist) AS artist," +
            " COALESCE(set_no, track_no) AS track_no, album_disc AS disc_no," +
            " COALESCE(NULLIF(disc_name, ''), edit_album, album) AS disc_title," +
            " duration, codec, sample_rate, bits, path," +
            " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = tracks.path) AS liked," +
            " (SELECT COUNT(*) FROM u.plays p WHERE p.profile = wax_profile() AND p.track_path = tracks.path) AS plays," +
            " (SELECT COALESCE(SUM(l.listened), 0) FROM u.listens l WHERE +l.profile = wax_profile() AND l.track_path = tracks.path) AS listened" +
            " FROM tracks WHERE album_id = ? ORDER BY album_disc, COALESCE(set_no, track_no), path",
            albumId,
        )
        album["tracks"] = tracks
        lyrics.mark(albumId, tracks)  // not in Python
        for (t in tracks) {
            t["liked"] = truthy(t["liked"])  // as everywhere else: a client reads true or false, not 0 or 1
        }
        album["listened"] = tracks.map { t -> t["listened"] as Number }.fold(0L as Number) { a, b -> if (a is Double || b is Double) a.toDouble() + b.toDouble() else a.toLong() + b.toLong() }  // time spent listening to this album, all listens
        album["titles_edited"] = query("SELECT COUNT(edit_title) AS n FROM tracks WHERE album_id = ?", album["id"])[0]["n"]  // server/tracktitles.py
        if (truthy(album["set"])) {
            _addSet(album, key)
        }
        return album
    }

    /** What the page of a set shows besides an album: its discs' covers, its folders, the discs not in the library now. */
    fun _addSet(album: Dict, key: String) {
        val discs = query("SELECT disc_key, position, merged, art_hash, folder FROM set_discs WHERE album_key = ? ORDER BY position", key)
        val setId = key.partition("\u001f").third
        val known = query("SELECT disc_key, name, title FROM u.album_set_discs WHERE set_id = ? ORDER BY position", setId)
        val here = discs.map { d -> d["disc_key"] }.toMutableSet()
        album["set_id"] = setId
        album["merged"] = discs.any { d -> truthy(d["merged"]) }
        if (truthy(album["merged"])) {  // no discs to tell apart, and the names of the albums it came from are not shown
            for (t in album.list<Dict>("tracks")) {
                t["disc_title"] = album["title"]
            }
        }
        album["disc_art"] = if (truthy(album["merged"])) mutableMapOf<Any?, Any?>() else discs.associate { d -> d["position"] to d["art_hash"] }.toMutableMap()
        album["missing_discs"] = known.filter { d -> d["disc_key"] !in here }.map { d -> d["name"] or { d["title"] } }
        if (discs.any { d -> !eq(d["folder"], album["folder"]) && !d.str("folder").startsWith("${album.str("folder")}/") }) {
            album["paths"] = discs.map { d -> displayPath(d.str("folder")) }.distinct().toMutableList()
        }
    }

    fun rebuildSearchIndex() {
        _lock.hold {
            val c = conn()
            c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
            c.commit()
        }
    }

    /** User text -> FTS5 query: every word must match, as a prefix ("digi lov" finds "Digital Love"). An accent may be written apart from
     * its letter, in the text or in a title: it does not end the word, and both ways are asked for. "_" alone is no word: nothing would be found. */
    fun _ftsQuery(text: String): String {
        val words = re.findall("""\w[\w\u0300-\u036f]*""", unicodedata.normalize("NFC", text).lower()).filter { w -> w.chars_.any { ch -> ch.isalnum() } }
        val first = words.distinct().cut(0, 32)  // each is compared with each
        val each = first.filter { w -> !first.any { o -> o != w && o.startsWith(w) } }  // "love lo love" is "love": each is a look of its own
        return each.cut(0, 8).map { w -> "(\"$w\"* OR \"${unicodedata.normalize("NFD", w)}\"*)" }.joinToString(" AND ")
    }

    val _GUEST = re.compile("""\s[(\[]?(?:feat\.?|ft\.?|featuring)\s.*$""")

    /** A name as it is typed in a search: no accents, no case, no leading "The" (the page has the same, library.js `foldText`). */
    fun _spoken(name: String): String {
        val plain = unicodedata.normalize("NFD", name).chars_.filter { c -> unicodedata.combining(c) == 0 }.joinToString("")
        return re.sub("""^the\s+""", "", plain.lower().replace("’", "'").strip(" ,.;:"))
    }

    /** The artists, as shown, whose whole name is the search text: "mira" is Mira and "Mira feat. Someone", not "Mirabel". */
    fun _artistsCalled(text: String, fts: String): List<String> {
        val name = _spoken(text)
        val rows = query(
            "SELECT DISTINCT $ARTIST AS artist, a.artist AS album_artist FROM tracks_fts f JOIN tracks t ON t.id = f.rowid JOIN albums a ON a.id = t.album_id" +
            " WHERE tracks_fts MATCH ?",
            fts,
        )
        return rows.flatMap { r -> r.values }.map { it as String }.toMutableSet().filter { n -> name in listOf(_spoken(n), _GUEST.sub("", _spoken(n))) }
    }

    val LONGEST_NAME = 500  // letters: nothing longer is looked for as a name

    /** The tracks whose whole title, or whole album's title (`column`, as shown), is the search text. */
    fun _called(text: String, column: String): List<Any?> {
        val name = _spoken(text)
        val words = re.findall("""\w[\w\u0300-\u036f]*""", unicodedata.normalize("NFC", name)).joinToString(" ")
        if (len(name) !in 2..LONGEST_NAME || words.isEmpty()) {
            return listOf()
        }
        val begins = listOf("", "the ").flatMap { the -> listOf("NFC", "NFD").map { form -> "^ \"$the${unicodedata.normalize(form, words)}\"" } }.joinToString(" OR ")
        val rows = query(
            "SELECT id, $column AS name FROM tracks_shown WHERE id IN (SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?)",
            "{$column} : ($begins)",
        )
        return rows.filter { r -> _spoken(r["name"] as String) == name }.map { r -> r["id"] }
    }

    /** `liked` as the API says it: true or false, where SQLite has 1 or 0. */
    fun _liked(rows: List<Dict>): MutableList<Dict> {
        return rows.map { r -> dictOf(*r.pairs, "liked" to truthy(r["liked"])) }.toMutableList()
    }

    /** Tracks matching every word (`shared/cases/search.json`). When the text is an artist's name, the tracks of that artist before those that mention it.
     * Then those of an album that is called so, together and in its order; songs that are called so; others with the words in their title; those of an album
     * with the words in its title, together and in its order, the shortest title first; the rest. Else the best match first.
     * `tag`: only on albums with this tag; `liked`: only the tracks liked. */
    fun searchTracks(text: String, limit: Int = 50, tag: String = "", liked: Boolean = false): MutableList<Dict> {
        val q = _ftsQuery(text)
        if (q.isEmpty()) {
            return mutableListOf()
        }
        val artists = json.dumps(_artistsCalled(text, q))
        val album = json.dumps(_called(text, "album"))
        val songs = json.dumps(_called(text, "title"))
        val rows = query(
            "WITH named AS MATERIALIZED (SELECT rowid AS id FROM tracks_fts WHERE tracks_fts MATCH ?)," +
            " titled AS MATERIALIZED (SELECT rowid AS id FROM tracks_fts WHERE tracks_fts MATCH ?)," +
            " hit AS MATERIALIZED (SELECT rowid AS id, bm25(tracks_fts, 10.0, 4.0, 2.0, 1.0) AS far," +
            " CASE WHEN rowid IN (SELECT value FROM json_each(?)) THEN 0 WHEN rowid IN (SELECT value FROM json_each(?)) THEN 1" +
            " WHEN rowid IN named THEN 3 WHEN rowid IN titled THEN 2 ELSE 4 END AS place FROM tracks_fts WHERE tracks_fts MATCH ?)" +
            " SELECT t.id, $TITLE AS title, $ARTIST AS artist, t.duration, $TRACK_NO AS track_no, t.album_disc AS disc_no," +
            " t.disc_name, t.album_id, a.title AS album, a.art_hash," +
            " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked" +
            " FROM hit JOIN tracks t ON t.id = hit.id JOIN albums a ON a.id = t.album_id" +
            " WHERE (? = '' OR EXISTS(SELECT 1 FROM u.album_tags g WHERE g.album_key = a.key AND g.tag = ?))" +
            " AND (? = 0 OR EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path))" +
            " ORDER BY $ARTIST IN (SELECT value FROM json_each(?)) DESC, a.artist IN (SELECT value FROM json_each(?)) DESC, place," +
            " CASE WHEN place IN (0, 3) THEN LENGTH(a.title) END, CASE WHEN place IN (0, 3) THEN t.album_id END," +
            " CASE WHEN place IN (0, 3) THEN t.album_disc END, CASE WHEN place IN (0, 3) THEN $TRACK_NO END," +
            " far, t.album_id, t.path LIMIT ?",
            "{album} : ($q)", "{title} : ($q)", album, songs, q, tag, tag, int(liked), artists, artists, int(limit),
        )
        return _liked(rows)
    }

    // Sort orders for the track list: column expression, then ties broken by album and track order
    val TRACK_SORTS = linkedMapOf(
        "title" to "name_order($TITLE)",   // NULL for tracks without the tag, which come last, either way
        "artist" to "name_order($ARTIST)",
        "album" to "name_order(a.title)",
        "year" to "NULLIF($YEAR, 0)",
        "duration" to "NULLIF(t.duration, 0)",
        "added" to "t.mtime",
        "plays" to "plays",
        "played" to "last_played",
        "quality" to "NULLIF(t.sample_rate * 100 + t.bits, 0)",
    )

    val PLAYED = linkedMapOf(
        "plays" to "(SELECT COUNT(*) FROM u.plays p WHERE p.profile = wax_profile() AND p.track_path = t.path)",
        "last_played" to "(SELECT MAX(played_at) FROM u.plays p WHERE +p.profile = wax_profile() AND p.track_path = t.path)",
    )

    /** Every track of the library, sorted on one column, a page at a time; `text` keeps the tracks matching every word. */
    fun listTracks(sort: String = "artist", desc: Boolean = false, text: String = "", offset: Int = 0, limit: Int = 200): Dict {
        val order = TRACK_SORTS.get(sort, TRACK_SORTS.getValue("artist"))
        var where = ""; var args = mutableListOf<Any?>()
        val q = _ftsQuery(text)
        if (q.isNotEmpty()) {
            where = " WHERE t.id IN (SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?)"; args = mutableListOf(q)
        }
        // first which ones, then all about these only: what a track's likes and plays are is looked up for none that is not shown
        val by = if (order in PLAYED) ", ${s(PLAYED[order])} AS ${s(order)}" else ""
        var total: Any? = null
        var ids: List<Dict> = listOf()
        var rows: Map<Long, Dict> = mapOf()
        _lock.hold {
            total = query("SELECT COUNT(*) AS n FROM tracks t$where", *args.toTypedArray())[0]["n"]
            ids = query(
                "SELECT t.id$by FROM tracks t JOIN albums a ON a.id = t.album_id$where" +
                " ORDER BY ${s(order)} IS NULL, ${s(order)} ${if (desc) "DESC" else "ASC"}, name_order(a.title), t.album_disc, $TRACK_NO, t.path" +
                " LIMIT ? OFFSET ?",
                *args.toTypedArray(), maxOf(1, minOf(int(limit), 500)), maxOf(0, int(offset)),
            )
            rows = _about(ids.map { r -> r.long("id") }).associate { r -> r.long("id") to r }.toMutableMap()
        }
        return dictOf("total" to total, "offset" to offset, "tracks" to _liked(ids.map { r -> rows[r.long("id")]!! }))
    }

    /** What the list of tracks shows of these. */
    fun _about(ids: List<Long>): MutableList<Dict> {
        return query(
            "SELECT t.id, $TITLE AS title, $ARTIST AS artist, t.album_id, a.title AS album, a.art_hash, $YEAR AS year, $GENRE AS genre," +
            " t.duration, t.mtime AS added, t.codec, t.sample_rate, t.bits," +
            " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked," +
            " ${s(PLAYED["plays"])} AS plays, ${s(PLAYED["last_played"])} AS last_played" +
            " FROM json_each(?) j CROSS JOIN tracks t ON t.id = j.value JOIN albums a ON a.id = t.album_id",
            json.dumps(ids),
        )
    }

    /** A lasting name of this library.db. In another one, made again or taken from a backup, the numbers of albums and tracks may be others'. */
    fun libraryId(): String {
        return query("SELECT id FROM this_library")[0].str("id")
    }

    /** A lasting name of this server, with the owner's data: the library may be made again or restored, it stays the same. */
    fun serverId(): String {
        return query("SELECT id FROM u.this_server")[0].str("id")
    }

    /** The tracks of every album, for a client to keep. Only what the files and the owner's corrections say: it is the same for every
     * profile, and stays the same while people listen, like and tag. What is empty is left out. */
    fun catalog(): Dict {
        return dictOf("library" to libraryId(), "albums" to _catalogAlbums(query(CATALOG + CATALOG_ORDER)))
    }

    val CATALOG = "SELECT t.album_id, t.id, $TITLE AS title, $ARTIST AS artist, $TRACK_NO AS track_no, t.album_disc AS disc_no," +
        " CASE WHEN t.set_no IS NOT NULL THEN a.title ELSE COALESCE(NULLIF(t.disc_name, ''), t.edit_album, t.album) END AS disc_title," +
        " t.duration, t.codec, t.sample_rate, t.bits, $YEAR AS year, t.mtime AS added, t.path, t.size, a.title AS album, a.key AS album_key" +
        " FROM tracks t JOIN albums a ON a.id = t.album_id"
    val CATALOG_ORDER = " ORDER BY t.album_id, t.album_disc, $TRACK_NO, t.path"

    fun _catalogAlbums(rows: List<Dict>): List<Dict> {
        val albums: MutableMap<Long, Dict> = mutableMapOf()
        for (r in rows) {
            val id = long(r.pop("album_id"))
            val made = dictOf("key" to r.pop("album_key"), "tracks" to mutableListOf<Any?>())  // popped from every row, as Python's setdefault works it out
            val album = albums.getOrPut(id) { made }
            r["version"] = files.version(r.long("size"), r.num("added"))
            r["small"] = smaller.size(r.strOrNull("codec"), r.numOrNull("duration"), r.long("size"))
            if (eq(r["disc_title"], r.pop("album"))) {
                r.pop("disc_title")  // nothing the album does not say
            }
            album.list<Any?>("tracks").add(r.trueOnes("title", "size"))
        }
        return albums.map { (i, a) -> dictOf("id" to i, *a.pairs) }
    }

    val CATALOG_AT_ONCE = 100  // albums

    /** Not as Python: the albums of `catalog`, some at a time, so that they are never there all at once. False when the library was grouped anew
     * meanwhile: then they do not belong together. */
    fun catalogAlbums(take: (Dict) -> Unit): Boolean {
        val grouped = scanner._regrouped
        for (ids in query("SELECT id FROM albums ORDER BY id").map { r -> r.long("id") }.chunked(CATALOG_AT_ONCE)) {
            val rows = query("$CATALOG WHERE t.album_id BETWEEN ? AND ?$CATALOG_ORDER", ids.first(), ids.last())
            if (scanner._regrouped != grouped) {
                return false
            }
            if (lyrics.ready()) {  // not in Python
                val kinds = lyrics.ofAlbums(ids.first(), ids.last())
                for (r in rows) {
                    kinds[r.long("id")]?.let { k -> r["lyrics"] = k }
                }
            }
            _catalogAlbums(rows).forEach(take)
        }
        return true
    }

    /** Track id -> track with its album's title and art, for the queue view. */
    fun getTracks(trackIds: List<Long>): MutableMap<Long, Dict> {
        val ids = trackIds.toMutableSet().sorted()
        if (ids.isEmpty()) {
            return mutableMapOf()
        }
        val marks = ",".join(List(len(ids)) { "?" })
        val rows = query(
            "SELECT t.id, $TITLE AS title, $ARTIST AS artist, t.duration, t.album_id, t.album_disc AS disc_no, t.disc_name, a.title AS album, a.art_hash" +
            " FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.id IN ($marks)",
            *ids.toTypedArray(),
        )
        return rows.associate { r -> r.long("id") to r }.toMutableMap()
    }

    fun trackPaths(trackIds: List<Long>): MutableMap<Long, String> {
        val ids = trackIds.toMutableSet().sorted()
        if (ids.isEmpty()) {
            return mutableMapOf()
        }
        val rows = query("SELECT id, path FROM tracks WHERE id IN (${",".join(List(len(ids)) { "?" })})", *ids.toTypedArray())
        return rows.associate { r -> r.long("id") to r.str("path") }.toMutableMap()
    }

    /** `since`: when the paths were written down. One that was renamed later (server/moved.py) leads to where the first rename after that
     * took it, also when another file has its name now. */
    fun trackIdsByPath(paths: List<String>, since: Double? = null): MutableMap<String, Long> {
        val out: MutableMap<String, Long> = mutableMapOf()
        for (i in 0 until len(paths) step 500) {  // stay under SQLite's variable limit
            val chunk = paths.cut(i, i + 500)
            val rows = query("SELECT id, path FROM tracks WHERE path IN (${",".join(List(len(chunk)) { "?" })})", *chunk.toTypedArray())
            out.putAll(rows.associate { r -> r.str("path") to r.long("id") }.toMutableMap())
        }
        if (paths.any { p -> p !in out }) {  // a queue from another system: see server/spelling.py

            val have = query("SELECT id, path FROM tracks").associate { r -> r.str("path") to r.long("id") }.toMutableMap()
            out.putAll(spelling.respelled(paths.toMutableSet(), have.keys.toMutableSet()).associate { (old, new) -> old to have[new]!! }.toMutableMap())
        }
        if (since != null && paths.isNotEmpty()) {
            val wanted = paths.toMutableSet(); val moves: MutableMap<String, MutableList<String>> = mutableMapOf()
            val first: MutableMap<String, Double> = mutableMapOf()
            for (r in query("SELECT old, new, at FROM u.old_names WHERE kind = 'track' AND at > ? ORDER BY at, new", since)) {
                if (r.str("old") in wanted && first.getOrPut(r.str("old")) { r.num("at") } == r.num("at")) {
                    moves.getOrPut(r.str("old")) { mutableListOf() }.add(r.str("new"))
                }
            }
            val now = trackIdsByPath(moves.values.flatMap { news -> news })
            for ((old, news) in moves) {
                out.pop(old, null)  // what is there now is another song
                val there = news.filter { new -> new in now }.map { new -> now[new]!! }
                if (there.isNotEmpty()) {
                    out[old] = there[0]
                }
            }
        }
        return out
    }

    /** A track with the names it shows (the owner's corrections over its tags). */
    fun getTrack(trackId: Long): Dict? {
        val rows = query("SELECT * FROM tracks WHERE id = ?", trackId)
        if (rows.isEmpty()) {
            return null
        }
        val t = rows[0]
        val shown = linkedMapOf(
            "title" to "edit_title",
            "artist" to "edit_artist",
            "album" to "edit_album",
            "album_artist" to "edit_album_artist",
            "year" to "edit_year",
            "genre" to "edit_genre",
        )
        return dictOf(*t.pairs, *shown.entries.filter { (_, edit) -> t[edit] != null }.map { (name, edit) -> name to t[edit] }.toTypedArray())
    }

    /** The set that took in the album which had this id (a link, a page opened before it was grouped). */
    fun setOfDisc(albumId: Long): Long? {
        val rows = query("SELECT a.id FROM set_discs d JOIN albums a ON a.key = d.album_key WHERE d.album_id = ?", albumId)
        return if (rows.isNotEmpty()) rows[0].long("id") else null
    }

    /** What the volume is levelled by for this track: its album; in a set, its disc; in a set made one disc, the whole of it. */
    fun levelKey(trackId: Long): String {
        val key = "CASE WHEN d.merged THEN d.album_key ELSE $HOME_KEY END"
        val joined = "tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key"
        val rows = query("SELECT $key AS key FROM $joined WHERE t.id = ?", trackId)
        return if (rows.isNotEmpty()) rows[0].str("key") else ""
    }

    fun counts(): Dict {
        _lock.hold {
            val c = conn()
            return dictOf(
                "albums" to c.execute("SELECT COUNT(*) FROM albums").fetchone()!![0],
                "tracks" to c.execute("SELECT COUNT(*) FROM tracks").fetchone()!![0],
            )
        }
    }
}
