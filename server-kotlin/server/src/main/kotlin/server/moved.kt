package server

import base.*

/**
 * wax-player: albums whose folder was renamed or moved
 * What the owner adds (likes, tags, plays, listens, covers, corrections, sets) is kept by album key and track path, both made
 * from the folder: a renamed folder would come back as a new album with none of it.
 * So a scan writes down what leaves the library (`gone_tracks`: size, length, title), and after each change looks for the same
 * files elsewhere: an album that is gone and one album that is there, every track the same, and no other that fits as well. The
 * owner's data then goes to it. The two can come in any order (copied first, deleted later) and days apart (KEEP_DAYS).
 * Files renamed inside their album: the same, track by track. When they are numbered anew they take each other's names (02 becomes 03,
 * 03 becomes 04): `note` keeps what each file was before a scan reads it again (`read_tracks`), so the data goes with the music, not the name. Nothing
 * goes to a name before it is known what became of the file that had it: else two songs would share their likes for good.
 * Files are never read for this, nor touched. When two albums fit, nothing moves: the data stays under the old key.
 * These tables are in library.db: a library made again from nothing only forgets what went before. */
object moved {
    val MOVED_SCHEMA = """
CREATE TABLE IF NOT EXISTS gone_tracks (
    path     TEXT PRIMARY KEY,
    home_key TEXT NOT NULL,          -- its album, as in tracks
    size     INTEGER NOT NULL,
    duration REAL NOT NULL,
    title    TEXT NOT NULL,
    disc_no  INTEGER NOT NULL,
    track_no INTEGER NOT NULL,
    gone_at  REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS read_tracks (  -- what the files were that scans have read since `follow` last looked at them
    path     TEXT PRIMARY KEY,
    home_key TEXT NOT NULL,          -- '': a new file
    size     INTEGER NOT NULL DEFAULT 0,
    duration REAL NOT NULL DEFAULT 0,
    title    TEXT NOT NULL DEFAULT '',
    disc_no  INTEGER NOT NULL DEFAULT 0,
    track_no INTEGER NOT NULL DEFAULT 0,
    noted_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS moved_albums (
    id          INTEGER PRIMARY KEY,
    new_key     TEXT NOT NULL,
    title       TEXT NOT NULL,
    artist      TEXT NOT NULL,
    from_folder TEXT NOT NULL,
    to_folder   TEXT NOT NULL,
    moved_at    REAL NOT NULL
);
"""

    val KEEP_DAYS = 90  // how long what went is remembered
    val NOTE_DAYS = 1  // what a scan noted and nobody looked at since
    val TOGETHER = 86400.0  // tracks of an album deleted longer than this before the last of it: taken out by the owner, not moved
    val FEW_TRACKS = 3  // an album of fewer tracks must have the same titles too: the size of one WAV file says little
    val SHOWN = 20  // the moves Settings > Tidy up can tell

    val ASIDE = "\u001f"  // in the name under which the data of a song is kept whose file is gone while another file has its name

    val _FIELDS = "path, home_key, size, duration, title, disc_no, track_no"
    // what the owner gave an album: (table, column, extra condition). Constants, never input
    val _OWN = listOf(
        listOf("plays", "album_key", ""),
        listOf("listens", "album_key", ""),
        listOf("likes", "key", " AND kind = 'album'"),
        listOf("album_tags", "album_key", ""),
        listOf("album_covers", "album_key", " AND auto = 0"),
        listOf("album_edits", "album_key", ""),
        listOf("album_set_discs", "disc_key", ""),
    )

    // The queues, the open pages and the address that a device plays from name a track by its id. So a track that is found again keeps the one it had.
    // Nothing that knows an id outlives the server, but for a saved queue, which has the paths (database.track_ids_by_path).
    var _ids: MutableMap<String, Long> = mutableMapOf()  // path -> the id it had, of the tracks that left since the start
    var going: MutableMap<Long, String> = sharedMap()  // id -> path, of those that left in this scan and may be found again at its end: a queue saved now keeps them
    @Volatile var _queued: Set<Long> = setOf()  // ids that a queue holds: they stay
    @Volatile var _newest = 0L  // the last id given before this scan
    @Volatile var renumbered = false  // the last `follow` gave a track its id back: what goes by the ids (the search index) is made again

    /** A scan starts. A track that is there already has an id that somebody may use: only those that come now can take the one of a track that went.
     * again: the scan before was not sure yet what went; those that came with it can too, but for what is in a queue since (`follow`). */
    fun begin(again: Boolean = false) {
        going.clear()
        if (!again) {
            _newest = database.query("SELECT COALESCE(MAX(id), 0) AS n FROM tracks")[0].long("n")
        }
    }

    fun _keepIds(c: sqlite3.Connection, moves: Map<String, String>) {
        for ((old, new) in moves) {
            val there = c.execute("SELECT id FROM tracks WHERE path = ?", new).fetchone()
            if (c.execute("SELECT 1 FROM tracks WHERE path = ?", old).fetchone() != null) {
                continue  // another file has its name now, and with it the id; what is in _ids is of one that went before
            }
            val had = _ids[old]
            if (!(had != null && had != 0L && there != null) || had == there.long("id") || there.long("id") <= _newest || there.long("id") in _queued) {
                continue
            }
            if (c.execute("SELECT 1 FROM tracks WHERE id = ?", had).fetchone() == null) {
                c.execute("UPDATE tracks SET id = ? WHERE id = ?", had, there.long("id"))
                renumbered = true
            }
        }
    }

    /** Tracks about to leave the library. `c` is the library connection, inside the caller's lock. */
    fun remember(c: sqlite3.Connection, paths: List<String>) {
        val now = time.time()
        for (p in paths) {
            val r = c.execute("SELECT id FROM tracks WHERE path = ?", p).fetchone()
            if (r != null) {
                _ids[p] = r.long("id")
                going[r.long("id")] = p
            }
        }
        c.executemany(
            "INSERT OR REPLACE INTO gone_tracks ($_FIELDS, gone_at) SELECT $_FIELDS, ? FROM tracks WHERE path = ? AND home_key != ''",
            paths.map { p -> Pair(now, p) },
        )
    }

    /** Before the albums are grouped: what is kept about a folder (a box set found online, "not a set") goes along when that folder has another
     * name now. It is the one place where its files are, under the same names. */
    fun followPlaces() {
        with_(database.lock()) {
            val c = database.conn()
            val gone = c.execute("SELECT path, size, duration, gone_at FROM gone_tracks").fetchall()
            if (gone.isEmpty()) {
                return
            }
            var there: defaultdict<Pair<Long, Double>, MutableList<String>>? = null
            val folders: MutableSet<String> = mutableSetOf()

            fun place(folder: String): String {
                var inside = gone.filter { t -> t.str("path").startsWith("$folder/") }
                val last = inside.maxOfOrNull { t -> t.num("gone_at") } ?: 0.0
                inside = inside.filter { t -> t.num("gone_at") >= last - TOGETHER }  // others were replaced or deleted before
                val found = mutableListOf<Set<String>>()
                for (t in inside) {
                    val rest = t.str("path").cut(len(folder))
                    val places = there!!.get(_sound(t), mutableListOf()).filter { p -> p.endsWith(rest) }.map { p -> p.cut(0, -len(rest)) }.toMutableSet() - mutableSetOf("")
                    if (places.isNotEmpty()) {
                        found.add(places)
                    }
                }
                val one = if (found.size * 2 > inside.size) found.reduce { a, b -> a intersect b } else setOf()  // some may have been deleted before
                return if (one.size == 1) one.first() else ""
            }

            fun nowCalled(names: Set<String>): Map<String, String> {
                if (there == null) {
                    there = defaultdict { mutableListOf() }
                    for (t in c.execute("SELECT path, size, duration FROM tracks")) {
                        there!![_sound(t)].add(t.str("path"))
                        var folder = _in(t.str("path"))
                        while (folder !in folders) {
                            folders.add(folder)
                            folder = _in(folder)
                        }
                    }
                }
                return (names - folders).mapNotNull { f -> val new = place(f); if (new.isNotEmpty()) f to new else null }.associate { it }
            }

            spelling.followBoxes(c, ::nowCalled)
            for ((old, new) in nowCalled(c.execute("SELECT place FROM u.set_refusals").map { r -> r.str("place") }.toMutableSet())) {
                c.execute("UPDATE OR IGNORE u.set_refusals SET place = ? WHERE place = ?", new, old)
            }
            c.commit()
        }
    }

    fun _sound(t: Map<String, Any?>): Pair<Long, Double> {
        return Pair(t.long("size"), round(t.num("duration"), 2))
    }

    fun _signature(tracks: List<sqlite3.Row>): List<Triple<Long, Double, String>> {
        return tracks.map { t -> _sound(t).let { (size, duration) -> Triple(size, duration, if (tracks.size < FEW_TRACKS) t.str("title") else "") } }
            .sortedWith(compareBy<Triple<Long, Double, String>> { it.first }.thenBy { it.second }.thenBy { it.third })
    }

    fun _inOrder(tracks: List<sqlite3.Row>): List<sqlite3.Row> {
        return tracks.sortedWith(compareBy<sqlite3.Row> { _sound(it).first }.thenBy { _sound(it).second }.thenBy { it.int("disc_no") }.thenBy { it.int("track_no") }
            .thenBy { it.str("title") }.thenBy { it.str("path") })
    }

    fun _byAlbum(rows: Iterable<sqlite3.Row>): Map<String, List<sqlite3.Row>> {
        val albums = defaultdict<String, MutableList<sqlite3.Row>> { mutableListOf() }
        for (r in rows) {
            albums[r.str("home_key")].add(r)
        }
        return albums
    }

    /** The owner added something to this album, or to one of its tracks. */
    fun _hasOwn(c: sqlite3.Connection, key: String, paths: List<String>): Boolean {
        // SQL is safe here: the names come from the constant above, values are bound parameters
        if (_OWN.any { (table, col, also) -> c.execute("SELECT 1 FROM u.$table /* every profile */ WHERE $col = ?$also LIMIT 1", key).fetchone() != null }) {
            return true
        }
        return paths.any { p ->
            c.execute("SELECT 1 FROM u.likes /* every profile */ WHERE kind = 'track' AND key = ?", p).fetchone() != null
                || c.execute("SELECT 1 FROM u.playlist_tracks WHERE track_path = ?", p).fetchone() != null
                || c.execute("SELECT 1 FROM u.track_edits WHERE track_path = ?", p).fetchone() != null
        }
    }

    /** All of the owner's data about an album, to the same album in its new place. What the new place has of its own wins,
     * but for what wax-player found by itself. */
    fun _followAlbum(c: sqlite3.Connection, old: String, new: String, was: List<sqlite3.Row>, now: List<sqlite3.Row>) {
        if (was.size != now.size) throw ValueError("zip() argument 2 is ${if (now.size < was.size) "shorter" else "longer"} than argument 1")
        val moves = _inOrder(was).zip(_inOrder(now)).associate { (a, b) -> a.str("path") to b.str("path") }.toMutableMap()
        _keepIds(c, moves)
        userdata.moveTracks(c, moves)
        c.execute("DELETE FROM u.album_info WHERE album_key = ? AND status != 'found'", new)
        c.execute("DELETE FROM u.album_discogs WHERE album_key = ? AND kind = ''", new)
        c.execute("DELETE FROM u.album_labels WHERE album_key = ? AND labels = '[]'", new)
        c.execute("UPDATE OR IGNORE u.album_loudness SET album_key = ? WHERE album_key = ?", new, old)  // the same sound: not measured again
        albumedits.follow(c, mapOf(old to setOf(new)), setOf())
        albumsets.follow(c, mapOf(old to setOf(new)), setOf())
        userdata.moveAlbumKeys(c, mapOf(old to setOf(new)), sameAlbum = true)
    }

    /** Files that a scan is about to read, new ones too: what the library knows of them, until `follow` has looked. What is noted already stays: a
     * scan was stopped before that, or waits for the rest of the folder. */
    fun note(paths: List<String>) {
        with_(database.lock()) {
            val c = database.conn(); val now = time.time()
            if (c.execute("SELECT 1 FROM read_tracks WHERE noted_at < ? LIMIT 1", now - NOTE_DAYS * 86400).fetchone() != null) {
                c.execute("DELETE FROM read_tracks")  // an older version scanned since: too much may have happened to say what went where
            }
            c.executemany(
                "INSERT OR IGNORE INTO read_tracks ($_FIELDS, noted_at) SELECT $_FIELDS, ? FROM tracks WHERE path = ?",
                paths.map { p -> Pair(now, p) },
            )
            c.executemany("INSERT OR IGNORE INTO read_tracks (path, home_key, noted_at) VALUES (?, '', ?)", paths.map { p -> Pair(p, now) })
            c.commit()
        }
    }

    /** Is there something for `follow` to look at? A scan was stopped, or a folder that waited is all read now. */
    fun noted(waiting: Set<String> = setOf()): Boolean {
        return database.query("SELECT path FROM read_tracks").any { r -> _in(r.str("path")) !in waiting }
    }

    fun _in(path: String): String {
        return path.rpartition("/").first.ifEmpty { "." }
    }

    /** After the albums are grouped: the owner's data follows what moved. Returns the folders of the albums it went to; the
     * caller groups the albums again when there are any (a correction or a set may be among it).
     * `queued`: the ids that the queues hold now.
     * `waiting`: folders with files that are still being written. Their files are looked at when all of them are read. */
    fun follow(waiting: Set<String> = setOf(), queued: Set<Long> = setOf()): Set<String> {
        _queued = queued.toSet()
        var folders: Set<String> = setOf()
        var numbers: Set<String> = setOf()
        with_(database.lock()) {
            val c = database.conn(); renumbered = false
            folders = _follow(c, waiting)
            numbers = albumsets.renumbered(c) union tracktitles.behind()
            c.commit()  // after an error the lock takes all of it back: what was noted is still there for the next scan
            going.clear()
        }
        if (folders.isNotEmpty()) {
            print("  moved folders: what you added follows, in ${folders.size} folder${if (folders.size > 1) "s" else ""}")
        }
        return folders union numbers
    }

    fun _follow(c: sqlite3.Connection, waiting: Set<String>): Set<String> {
        c.execute("DELETE FROM gone_tracks WHERE gone_at < ? AND instr(path, ?) = 0", time.time() - KEEP_DAYS * 86400, ASIDE)
        val read = c.execute("SELECT $_FIELDS, noted_at AS since FROM read_tracks").fetchall().filter { t -> _in(t.str("path")) !in waiting }
        if (read.isEmpty() && c.execute("SELECT 1 FROM gone_tracks LIMIT 1").fetchone() == null) {
            return mutableSetOf()
        }
        val nowThere = c.execute("SELECT $_FIELDS FROM tracks WHERE home_key != ''").associate { t -> t.str("path") to t }.toMutableMap()
        // read, and taken away before anybody looked: what it was before is what counts
        c.executemany(
            "INSERT OR REPLACE INTO gone_tracks ($_FIELDS, gone_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            read.filter { t -> t.str("home_key").isNotEmpty() && t.str("path") !in nowThere }.map { t -> (t.toList().cut(0, 7) + listOf(t["since"])) },
        )
        val gone = c.execute("SELECT $_FIELDS, gone_at AS since FROM gone_tracks").fetchall()
        _followRenamed(c, gone.filter { t -> _in(t.str("path")) !in waiting }, read, nowThere)
        c.executemany("DELETE FROM read_tracks WHERE path = ?", read.map { t -> listOf(t.str("path")) })
        c.executemany("DELETE FROM gone_tracks WHERE path = ?", gone.filter { t -> t.str("path") in nowThere && _in(t.str("path")) !in waiting }.map { t -> listOf(t.str("path")) })
        return _followAlbums(c, _byAlbum(nowThere.values))
    }

    /** Whole albums that are gone, and the one album that has the same files. */
    fun _followAlbums(c: sqlite3.Connection, here: Map<String, List<sqlite3.Row>>): Set<String> {
        val folders: MutableSet<String> = mutableSetOf()
        val lost = defaultdict<List<Triple<Long, Double, String>>, MutableList<Pair<String, List<sqlite3.Row>>>> { mutableListOf() }
        val found = defaultdict<List<Triple<Long, Double, String>>, MutableList<Pair<String, List<sqlite3.Row>>>> { mutableListOf() }
        for ((key, all) in _byAlbum(c.execute("SELECT $_FIELDS, gone_at FROM gone_tracks WHERE instr(path, ?) = 0", ASIDE).fetchall())) {
            if (key in here) {
                continue
            }
            val last = all.maxOf { t -> t.num("gone_at") }
            val tracks = all.filter { t -> t.num("gone_at") >= last - TOGETHER }
            lost[_signature(tracks)].add(Pair(key, tracks))
        }
        if (lost.isNotEmpty()) {
            for ((key, tracks) in here) {
                found[_signature(tracks)].add(Pair(key, tracks))
            }
        }
        for ((signature, olds) in lost) {
            val news = found.get(signature, mutableListOf())
            if (olds.size != 1 || news.size != 1) {
                continue
            }
            val (old, was) = olds[0]; val (new, now) = news[0]
            val told = _hasOwn(c, old, was.map { t -> t.str("path") })
            _followAlbum(c, old, new, was, now)  // its loudness and what was found online too: nothing to do again
            if (told) {
                folders.addAll(now.map { t -> _in(t.str("path")) })
                _note(c, new, was, now)
            }
            c.execute("DELETE FROM gone_tracks WHERE home_key = ? AND instr(path, ?) = 0", old, ASIDE)
            c.execute("UPDATE gone_tracks SET home_key = ? WHERE home_key = ?", new, old)  // a song missing from it may still come back
        }
        return folders
    }

    fun _sameFile(a: Map<String, Any?>, b: Map<String, Any?>): Boolean {
        return eq(a["home_key"], b["home_key"]) && _sound(a) == _sound(b) && eq(a["title"], b["title"])
    }

    fun _inPlace(t: sqlite3.Row): List<Any?> {
        return listOf(t["path"], round(t.num("duration"), 2))
    }

    // how a file is known again in its album, the surest first: the same file, its title written anew, its tags written anew where it was, or elsewhere
    val _ALIKE: List<(sqlite3.Row) -> List<Any?>> = listOf(
        { t -> (listOf(t["home_key"]) + _sound(t).toList() + listOf(t["title"])) },
        { t -> (listOf(t["home_key"]) + _sound(t).toList()) },
        ::_inPlace,
        { t -> listOf(t["home_key"], round(t.num("duration"), 2), t["title"]) },
    )
    // too little to follow a file by, enough to say that a song may still be there: a better copy of it, one of several copies, one that is in another
    // album now, in the same folder
    val _MAYBE: List<(sqlite3.Row) -> List<Any?>> = listOf<(sqlite3.Row) -> String>(
        { t -> t.str("home_key") }, { t -> _in(t.str("path")) }).flatMap { where -> listOf<(sqlite3.Row) -> List<Any?>>(
            { t -> (listOf(0, where(t)) + _sound(t).toList()) },
            { t -> listOf(1, where(t), t["title"]) },
        ) }.toList()

    /** Files renamed inside their album: what the owner gave each goes to its new name. `gone`: what left the library, `read`: what the files were
     * that were read since, `now`: the library, by path. */
    fun _followRenamed(c: sqlite3.Connection, gone: List<sqlite3.Row>, read: List<sqlite3.Row>, now: Map<String, sqlite3.Row>) {
        val fresh = read.map { t -> t.str("path") }.toMutableSet()  // with another content than before
        val was: MutableMap<String, sqlite3.Row> = mutableMapOf()
        for (t in (gone + read)) {
            val there = now[t.str("path")]
            if (t.str("home_key").isNotEmpty() && there != null && _sameFile(t, there)) {
                fresh.remove(t.str("path"))
            } else if (t.str("home_key").isNotEmpty() && (there == null || t.str("path") in fresh)) {
                was[t.str("path")] = t
            }
        }
        if (was.isEmpty()) {
            return
        }
        val keys = was.values.map { t -> t.str("home_key") }.toMutableSet()
        val left = was.toMutableMap(); val free = now.filter { (_, t) -> t.str("home_key") in keys }.toMutableMap()
        var pairs: MutableMap<String, String> = mutableMapOf()
        for (alike in _ALIKE) {
            val lost = defaultdict<List<Any?>, MutableList<String>> { mutableListOf() }; val found = defaultdict<List<Any?>, MutableList<String>> { mutableListOf() }
            for ((tracks, by) in listOf(Pair(left, lost), Pair(free, found))) {
                for ((p, t) in tracks) {
                    by[alike(t)].add(p)
                }
            }
            for ((what, olds) in lost) {
                val news = found.get(what, mutableListOf())
                if (olds.size != 1) {
                    continue
                }
                val old = olds[0]
                var new: List<String> = news.filter { p -> p in fresh }
                if (new.size != 1) {
                    if (news.size != 1 || old in now) {  // a copy that was there all the time takes only what a deleted file had
                        continue
                    }
                    new = news
                }
                pairs[old] = new[0]
                left.pop(old); free.pop(new[0])
            }
        }

        // an album with a song that may still be somewhere, nobody can say where: nothing of it is moved but what was moved before there were notes. The
        // same for an album whose names one of its moves would need, and for one that is done (see _done)
        val foundAgain = pairs.values.toMutableSet()
        val rest = fresh.filter { p -> p in now && p !in foundAgain }.flatMap { p -> _MAYBE.map { f -> f(now[p]!!) } }.toMutableSet()
        val done = _done(c, was)
        var held = done union left.filter { (p, t) -> p in now && _MAYBE.any { f -> f(t) in rest } }.map { (_, t) -> t.str("home_key") }.toMutableSet()
        var more = held
        while (more.isNotEmpty()) {
            val names = was.filter { (p, t) -> p in now && t.str("home_key") in held }.map { (p, _) -> p }.toMutableSet()
            more = pairs.filter { (old, new) -> old != new && new in names }.map { (old, _) -> was[old]!!.str("home_key") }.toMutableSet() - held
            held = held union more
        }
        pairs = (pairs.filter { (old, _) -> was[old]!!.str("home_key") !in held } + _onlyGone(was, now, held - done)).toMutableMap()

        val at = time.time()
        val aside = left.keys.filter { p -> p in now && left[p]!!.str("home_key") !in held }.toMutableSet() intersect pairs.filter { (old, new) -> old != new }.map { (_, new) -> new }.toMutableSet()
        for (p in aside) {  // its file is gone, and its name went to another song
            val name = "$p$ASIDE${f(at, ".6f")}"
            userdata.moveTracks(c, mapOf(p to name))
            _keep(c, name, left[p]!!, at)
        }
        _keepIds(c, pairs)
        userdata.moveTracks(c, pairs)
        c.executemany("DELETE FROM gone_tracks WHERE path = ?", pairs.keys.map { p -> listOf(p) })
    }

    fun _keep(c: sqlite3.Connection, name: String, t: sqlite3.Row, at: Double) {
        c.execute(
            "INSERT OR REPLACE INTO gone_tracks ($_FIELDS, gone_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            name, *t.toList().cut(1, 7).toTypedArray(), at,
        )
    }

    /** In these albums: files whose name is gone, each to the one track of the same sound. */
    fun _onlyGone(was: Map<String, sqlite3.Row>, now: Map<String, sqlite3.Row>, albums: Set<String>): Map<String, String> {
        val lost = defaultdict<Pair<String, Pair<Long, Double>>, MutableList<String>> { mutableListOf() }
        val found = defaultdict<Pair<String, Pair<Long, Double>>, MutableList<String>> { mutableListOf() }
        for ((p, t) in was) {
            if (p !in now && t.str("home_key") in albums) {
                lost[Pair(t.str("home_key"), _sound(t))].add(p)
            }
        }
        for ((p, t) in now) {
            if (t.str("home_key") in albums) {
                found[Pair(t.str("home_key"), _sound(t))].add(p)
            }
        }
        return lost.filter { (s, olds) -> olds.size == 1 && found.get(s, mutableListOf()).size == 1 }.map { (s, olds) -> olds[0] to found[s][0] }.toMap()
    }

    /** Albums whose tracks have their new names in the owner's data already, though this library does not know: the two are two files, and one can be
     * of a moment before the other (the power went, a backup was put back). Moved again, everything would go one song too far. */
    fun _done(c: sqlite3.Connection, was: Map<String, sqlite3.Row>): Set<String> {
        val albums = mutableSetOf<String>(); val nowIs = time.time()  // a move from later than now was made while the clock was wrong: it says nothing
        for ((p, t) in was) {
            for (r in c.execute("SELECT new, at FROM u.old_names WHERE kind = 'track' AND old = ? AND at BETWEEN ? AND ?", p, t["since"], nowIs).fetchall()) {
                albums.add(t.str("home_key"))
                if (ASIDE in r.str("new")) {
                    _keep(c, r.str("new"), t, r.num("at"))
                }
                c.execute("DELETE FROM gone_tracks WHERE path = ?", p)
            }
        }
        return albums
    }

    /** The folder that holds all the tracks (the album's, over its disc folders). */
    fun _folder(tracks: List<sqlite3.Row>): String {
        val parts = tracks.map { t -> t.str("path").split("/").cut(0, -1) }
        val common = mutableListOf<String>()
        for (i in 0 until (parts.minOfOrNull { it.size } ?: 0)) {
            val level = parts.map { it[i] }
            if (level.toMutableSet().size > 1) {
                break
            }
            common.add(level[0])
        }
        return "/".join(common)
    }

    fun _note(c: sqlite3.Connection, new: String, was: List<sqlite3.Row>, now: List<sqlite3.Row>) {
        val (title, artist) = c.execute(
            "SELECT COALESCE(edit_album, album), COALESCE(edit_album_artist, NULLIF(album_artist, ''), artist) FROM tracks WHERE path = ?", now[0].str("path"),
        ).fetchone()!!
        c.execute(
            "INSERT INTO moved_albums (new_key, title, artist, from_folder, to_folder, moved_at) VALUES (?, ?, ?, ?, ?, ?)",
            new, title, artist, _folder(was), _folder(now), time.time(),
        )
        c.execute("DELETE FROM moved_albums WHERE id <= (SELECT MAX(id) FROM moved_albums) - ?", SHOWN)
    }

    /** The latest albums recognised in another folder, for Settings > Tidy up; newest first. */
    fun listing(): Dict {
        return dictOf(
            "albums" to database.query(
                "SELECT a.id AS album_id, m.title, m.artist, m.from_folder, m.to_folder, m.moved_at" +
                " FROM moved_albums m LEFT JOIN albums a ON a.key = m.new_key ORDER BY m.id DESC",
            ),
        )
    }
}
