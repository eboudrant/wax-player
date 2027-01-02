package server

import base.*
import base.concurrent.futures.ThreadPoolExecutor
import kotlin.math.abs

/** What a folder's cue sheets say (tags.read_cue). */
typealias CueSheets = Pair<Map<String, String>, Map<String, Map<String, String>>>

/**
 * wax-player: library scanner
 * Walks every music folder (server/libraries.py), probes new or changed files (by mtime and size) with ffprobe in a thread pool, drops deleted files,
 * then regroups albums and refreshes cover art. Albums are grouped by folder and album title.
 *
 * New music while it is being copied (the background loop, start_background): a light check of the folders' dates every
 * few minutes (Settings, SCAN_CHECK_MIN) finds a folder that changed; each file is read as soon as its own copy is done
 * (written FILE_QUIET ago and unchanged since the last look), so an album fills in while it is copied; the folder is
 * "arriving", looked at every RECHECK_SECONDS, until nothing changed in it for FOLDER_QUIET: then its album is complete and
 * the slow work (album info, loudness, duplicates, the cover search) may look at it; a folder whose copy was over before the
 * look found it (the files kept the original's dates) is complete at once. A file still being written is never read.
 * Open pages reload the album list (grouping_count) only once the covers of what was read are made. */
object scanner {
    val _stateLock = threading.Lock()
    var _state: Dict = dictOf("running" to false, "phase" to "idle", "total" to 0, "done" to 0, "started_at" to 0, "finished_at" to 0
        , "error" to "", "changes" to dictOf())
    var _trigger = threading.Event()

    /** The last scan, the folder check's period and what is arriving (folders being copied into, albums). */
    fun state(): Dict {
        val out: Dict
        _stateLock.hold {
            out = _state.toMutableMap()
        }
        val folders = arrivingFolders()
        out["check_min"] = checkMinutes()
        out["arriving"] = dictOf("folders" to len(folders), "albums" to albumIdsIn(folders).sorted())
        return out
    }

    /** Of a scan that goes on, from memory: its part, and how far that is. */
    fun progress(): Dict? {
        _stateLock.hold {
            return if (truthy(_state["running"])) listOf("phase", "done", "total").associateWith { k -> _state[k] }.toMutableMap() else null
        }
    }

    fun _set(vararg kw: Pair<String, Any?>) {
        _stateLock.hold {
            _state.putAll(kw)
        }
    }

    /** The system says it does not exist; any other error (a share that stops answering) says nothing about it. */
    fun _isGone(e: OSError): Boolean {
        return e is FileNotFoundError || e is NotADirectoryError
    }

    /** Relative path -> (mtime, size) for every audio file under root; `dirs` gets every folder's date (relative, "." for
     * root), looked at before the folder is listed: what comes meanwhile gives it another one. `unread` gets the folders and
     * files that could not be read, though nothing says they are gone, `odd` the folders and files left out for their name
     * (libraries.readable), `other` how many music files there are of each kind that is not read,
     * `cues` each folder's cue sheets (_note_cue). */
    fun walk(
        root: Path, dirs: MutableMap<String, Double>? = null, unread: MutableSet<String>? = null, odd: MutableList<String>? = null,
        other: Counter<String>? = null,
        cues: MutableMap<String, String>? = null,
        found: MutableMap<String, Pair<Double, Long>> = mutableMapOf(), named: (String) -> String = { it },  // not as Python: into one map, by the names it is to have
        words: lyrics.Found? = null,  // not in Python
    ): MutableMap<String, Pair<Double, Long>> {
        fun failed(e: OSError) {
            if (unread != null && !_isGone(e) && !e.filename.isNullOrEmpty()) {
                unread.add(Path(e.filename!!).relativeTo(root).asPosix())
            }
        }

        val dates: MutableMap<String, Double> = mutableMapOf()  // the folders still to be listed

        fun dated(folder: String) {
            if (dirs != null) {
                suppress<OSError> {
                    dates[folder] = os.stat(folder).stMtime
                }
            }
        }

        dated(str(root))
        for ((dirpath, dirnames, filenames) in os.walk(root, onerror = ::failed)) {
            dirnames.retainAll { d -> d !in config.SKIP_DIRS && !libraries.hidden(d) }
            dirnames.sort()
            if (odd != null) {
                odd.addAll(dirnames.filter { d -> !libraries.readable(d) })
            }
            dirnames.retainAll { d -> libraries.readable(d) }
            if (dirs != null && dirpath in dates) {  // listed: not a link, nor a folder gone or unread meanwhile
                dirs[Path(dirpath).relativeTo(root).asPosix()] = dates.pop(dirpath)
            }
            for (d in dirnames) {
                dated(os.path.join(dirpath, d))
            }
            for (name in filenames) {
                val kind = Path(name).suffix.lower()
                if (other != null && kind in config.OTHER_AUDIO && !libraries.hidden(name)) {
                    other[kind.cut(1).upper()] += 1
                }
                if (cues != null && tags.isCue(name)) {
                    _noteCue(cues, Path(dirpath).relativeTo(root).asPosix(), name, Path(dirpath) / name)
                }
                if (words != null && kind in lyrics.KINDS && !libraries.hidden(name) && libraries.readable(name)) {
                    words.see(named((Path(dirpath) / name).relativeTo(root).asPosix()))
                }
                if (libraries.hidden(name) || kind !in config.AUDIO_EXTENSIONS) {
                    continue
                }
                if (!libraries.readable(name)) {
                    if (odd != null) {
                        odd.add(name)
                    }
                    continue
                }
                val full = Path(dirpath) / name
                val st = try {
                    full.stat()
                } catch (e: OSError) {
                    failed(e)
                    continue
                }
                found[named(full.relativeTo(root).asPosix())] = Pair(st.stMtime, st.stSize)
            }
        }
        return found
    }

    fun _formatLabel(t: Dict): String {
        var codec: String = mapOf("pcm_s16le" to "WAV", "pcm_s24le" to "WAV", "pcm_s16be" to "AIFF", "pcm_s24be" to "AIFF", "mp3" to "MP3",
            "flac" to "FLAC", "aac" to "AAC")[t["codec"]] ?: ""
        codec = codec.ifEmpty { if (truthy(t["codec"])) t.str("codec").split("_")[0].upper() else "" }
        if (codec in listOf("MP3", "AAC") || !truthy(t["sample_rate"])) {
            return codec
        }
        val khz = "${f(truediv(t["sample_rate"] as Number, 1000), "g")}"
        return if (truthy(t["bits"])) "${s(codec)} ${s(t["bits"])}/$khz" else "${s(codec)} $khz"
    }

    fun _probeOne(libs: List<libraries.Root>, vpath: String, cueCache: MutableMap<Path, Pair<CueSheets, Boolean>>, cueLock: threading.Lock): Dict? {
        val path = libraries.real(vpath, libs)
        if (path == null) {
            return null
        }
        val data = media.about(path)
        if (data == null) {
            return null
        }
        val t = tags.parseProbe(data)
        var cue: Pair<CueSheets, Boolean>?
        cueLock.hold {
            cue = cueCache[path.parent]
        }
        if (cue == null) {
            cue = _readCue(path.parent)
            cueLock.hold {
                cue = cueCache.getOrPut(path.parent) { cue!! }  // one answer for all tracks of a folder
            }
        }
        return tags.fillFallbacks(path, t, cue!!.first)
    }

    /** What the folder's cue sheets say, and whether that is all: every sheet could be read, and there are names in them. */
    fun _readCue(folder: Path): Pair<CueSheets, Boolean> {
        val unread: MutableList<String> = mutableListOf()
        val cue: CueSheets
        try {
            cue = tags.readCue(folder, unread)
        } catch (e: Throwable) { if (e is BaseException) throw e
            print("  the cue sheets in ${s(folder)} make no sense: ${repr(e)}")
            return Pair(Pair(mapOf(), mapOf()), false)
        }
        return Pair(cue, (cue.first.isNotEmpty() || cue.second.isNotEmpty()) && unread.isEmpty())
    }

    val TRACK_FIELDS = listOf(
        "title",
        "artist",
        "album",
        "album_artist",
        "track_no",
        "disc_no",
        "year",
        "genre",
        "duration",
        "codec",
        "sample_rate",
        "bits",
        "channels",
        "has_art",
    )

    var _damaged: MutableMap<String, Pair<Double, Long>> = mutableMapOf()  // files that are no music though their name says so -> (mtime, size): not read again
    // until they change, or the server starts again (another ffmpeg may read them), but for a few more tries: the disk may have had a short fault
    val TRIES_AGAIN = listOf(600, 3600, 6 * 3600)  // seconds after a file could not be read; then it is taken for damaged
    var _tries: MutableMap<String, Pair<Int, Double>> = mutableMapOf()  // such a file -> how many of them it had, and when the next one is due

    fun _isDamaged(rel: String, sig: Pair<Double, Long>) {
        val n = if (_damaged[rel] == sig && rel in _tries) _tries[rel]!!.first + 1 else 0
        _damaged[rel] = sig
        _tries[rel] = Pair(n, if (n < len(TRIES_AGAIN)) time.time() + TRIES_AGAIN[n] else math.inf)
    }

    fun _notDamaged(rel: String) {
        _damaged.pop(rel, null)
        _tries.pop(rel, null)
    }

    /** The files that were left out as nothing here plays their kind: path -> (kind, (mtime, size)). */
    fun _leftOut(): MutableMap<String, Pair<String, Pair<Double, Long>>> {
        val rows = database.query("SELECT path, kind, mtime, size FROM left_out")
        return rows.associate { r -> r.str("path") to Pair(r.str("kind"), Pair(r.num("mtime"), r.long("size"))) }.toMutableMap()
    }

    /** `kinds`: what was found out now; `over`: those that are gone, or are read after all. */
    fun _leaveOut(kinds: Map<String, String>, found: Map<String, Pair<Double, Long>>, over: Set<String>) {
        if (kinds.isNotEmpty() || over.isNotEmpty()) {
            database.lock().hold {
                val c = database.conn()
                c.executemany("DELETE FROM left_out WHERE path = ?", over.map { p -> listOf(p) })
                c.executemany("INSERT OR REPLACE INTO left_out (path, kind, mtime, size) VALUES (?, ?, ?, ?)", kinds.map { (p, k) ->
                    found.getValue(p).let { (mtime, size) -> listOf(p, k, mtime, size) } })
                c.commit()
            }
        }
    }

    /** The files that seemed damaged and are due for another try. */
    fun _triedAgain(): Set<String> {
        val now = time.time()
        return _tries.entries.toList().filter { (_, x_) -> val (_, due) = x_; due <= now }.map { (rel, _) -> rel }.toMutableSet()
    }

    /** A file that gave no tags can be read: the fault is in it, not in a share that went away or an ffmpeg that is not there. */
    fun _opens(rel: String, libs: List<libraries.Root>): Boolean {
        val path = libraries.real(rel, libs)
        if (path == null || !media.readsTags()) {
            return false
        }
        try {
            with_(open(path, "rb")) { f ->
                f.read(1)
            }
        } catch (e: OSError) {
            return false
        }
        return true
    }

    /** The key of the album whose loudness was measured with another file in this place: another length or format, not only new tags. */
    fun _otherSound(rel: String, t: Dict): String {
        val was = database.query("SELECT home_key, duration, codec, sample_rate, bits FROM tracks WHERE path = ?", rel)
        if (was.isEmpty()) {
            return ""
        }
        val same = abs(float(was[0]["duration"] or { 0 }) - float(t["duration"] or { 0 })) < 0.05 &&
            listOf("codec", "sample_rate", "bits").all { f -> eq(was[0][f], t.getValue(f)) }
        return if (same) "" else was[0].strOrNull("home_key") ?: ""
    }

    /** Run one scan synchronously over every music folder (or only `root`); returns the change counts.
     * settle: a file still being copied waits (the background loop; tests read what is there). folders: only the files
     * directly in these folders (virtual, "." for the primary folder), quietly (no progress shown): the folder check. */
    /**
     * Not as Python, which has a second map as large as `found`: what the library knows of the files, by what is other there. Of a file that did not
     * change nothing is held but what `found` has. `found` stays as it is meanwhile.
     */
    class Known(var found: Map<String, Pair<Double, Long>>) {
        val other: MutableMap<String, Pair<Double, Long>> = mutableMapOf()  // files that are gone, or have another date or size
        val news: MutableSet<String> = found.keys.toMutableSet()  // files that the library does not know

        fun add(path: String, sig: Pair<Double, Long>) {
            news.remove(path)
            if (found[path] != sig) {
                other[path] = sig
            }
        }

        operator fun get(path: String): Pair<Double, Long>? = other[path] ?: if (path in news) null else found[path]

        operator fun contains(path: String): Boolean = path in other || path in found && path !in news

        /** All of them. */
        fun names(): Sequence<String> = other.keys.asSequence() + found.keys.asSequence().filter { p -> p !in news && p !in other }

        fun gone(): List<String> = other.keys.filter { p -> p !in found }

        fun forget() {
            found = mapOf(); other.clear(); news.clear()
        }
    }

    var KNOWN_AT_ONCE = 2000  // rows

    /** Fills `known` from the library, a part at a time, and gives the rows of files beside which another cue sheet lies now. `which`: of some folders only. */
    fun _readKnown(known: Known, cues: Map<String, String>, which: String, folders: Set<String>): List<Dict> {
        val beside: MutableList<Dict> = mutableListOf()
        if (which.isNotEmpty() && folders.isEmpty()) {
            return beside
        }
        var last = Long.MIN_VALUE
        while (true) {
            // SQL is safe: placeholders only
            val rows = database.query(
                "SELECT id, path, folder, mtime, size, cue FROM tracks WHERE id > ?${if (which.isNotEmpty()) " AND $which" else ""} ORDER BY id LIMIT ?",
                last, *folders.toTypedArray(), KNOWN_AT_ONCE,
            )
            for (r in rows) {
                known.add(r.str("path"), Pair(r.num("mtime"), r.long("size")))
                if (cues.get(r.str("folder"), r.str("cue")) != r.str("cue")) {
                    beside.add(r)
                }
            }
            if (len(rows) < KNOWN_AT_ONCE) {
                return beside
            }
            last = rows.last().long("id")
        }
    }

    var AHEAD = 256  // files that are read, or wait for it, before their turn

    fun scan(root: Path? = null, settle: Boolean = false, folders: Set<String>? = null): Dict {
        var folders: Set<String>? = folders
        val libs = if (root != null) libraries.single(root) else libraries.roots()
        val quiet = folders != null
        var untold: Int? = null  // not in Python: the count when lyrics came or went; nobody was told since, as long as it is the same
        if (!quiet) {
            _set("running" to true, "phase" to "walking", "total" to 0, "done" to 0, "started_at" to time.time(), "error" to "")
        }
        try {
            var found: MutableMap<String, Pair<Double, Long>> = mutableMapOf()
            val unread: MutableSet<String> = mutableSetOf()
            val odd: MutableList<String> = mutableListOf()
            var other: Counter<String> = Counter()
            val cues: MutableMap<String, String> = mutableMapOf()
            val cueCache: MutableMap<Path, Pair<CueSheets, Boolean>> = mutableMapOf()
            val words = if (lyrics.ready()) lyrics.Found() else null  // not in Python
            val missing = libs.filter { r -> !r.path.isDir() }.toMutableList()
            if (len(missing) == len(libs)) {
                throw FileNotFoundError(null, "music folder not found: ${missing.map { r -> str(r.path) }.joinToString(", ")}")
            }
            val which: String
            if (quiet) {
                found = _listFolders(libs, missing, folders!!, unread, cues, words)
                val marks = ",".join(List(len(folders!!)) { "?" })
                // SQL is safe: placeholders only
                which = "folder IN ($marks)"
            } else {
                val dirs: MutableMap<String, Double> = mutableMapOf()
                for (r in libs) {
                    if (r !in missing) {
                        val relDirs: MutableMap<String, Double> = mutableMapOf()
                        val relUnread: MutableSet<String> = mutableSetOf()
                        val relCues: MutableMap<String, String> = mutableMapOf()
                        walk(r.path, relDirs, relUnread, odd, other, relCues, found, { rel -> r.virtual(rel) }, words)
                        cues.putAll(relCues.entries.associate { (d, c) -> _virtualDir(r, d) to c })
                        unread.addAll(relUnread.map { u -> _virtualDir(r, u) })
                        dirs.putAll(relDirs.entries.associate { (d, m) -> _virtualDir(r, d) to m })
                    }
                }
                _watchLock.hold {
                    _dirs.clear()
                    _dirs.putAll(dirs)  // the folder check starts from here
                }
                which = ""
            }
            val known = Known(found)
            val otherCue = _readKnown(known, cues, which, folders ?: setOf())
            val again = _triedAgain()
            val left = _leftOut()
            val same = left.filter { (p, x_) -> val (kind, sig) = x_; found[p] == sig && kind.lower() !in media.kinds() }.map { (p, _) -> p }.toMutableSet()
            var changed: List<String> = found.filter { (rel, sig) ->
                known[rel] != sig && rel !in same && (_damaged[rel] != sig || rel in again) }.map { (rel, _) -> rel }

            fun under(vpath: String, r: libraries.Root): Boolean {
                return if (r.name.isNotEmpty()) vpath.startsWith(r.prefix) else libraries.inPrimary(vpath)
            }

            // a share can go away while it is read, and leaves nothing or an empty folder behind (so does a volume that is not
            // mounted in a container): looked at again now, before anything is taken for deleted
            val empty = libs.filter { r -> r !in missing && !_holdsSomething(r.path) && known.names().any { p -> under(p, r) } }
            missing.addAll(empty)
            if (empty.isNotEmpty() && len(missing) == len(libs)) {
                throw FileNotFoundError(null, "music folder not available or empty: ${missing.map { r -> str(r.path) }.joinToString(", ")}")
            }

            fun unavailable(vpath: String): Boolean {
                // a folder that is not mounted right now keeps its tracks (an unplugged share must not empty the library)
                return missing.any { r -> under(vpath, r) } || unread.any { u -> u in listOf(vpath, ".") || vpath.startsWith("$u/") }
            }

            for (rel in _damaged.keys.toList()) {
                val fine: Boolean
                if (rel in found) {
                    fine = known[rel] == found[rel]  // again as the library knows it: put back with its old date
                } else {
                    fine = (!quiet || Path(rel).parent.asPosix() in folders!!) && !unavailable(rel)  // gone, not only out of reach
                }
                if (fine) {
                    _notDamaged(rel)
                }
            }

            _leaveOut(mapOf(), found, left.keys.filter { p ->
                p !in found && (!quiet || Path(p).parent.asPosix() in folders!!) && !unavailable(p) }.toMutableSet())

            // gone files leave the library; so do files of a folder taken out of the settings
            var removed: List<String> = known.gone().filter { rel -> !unavailable(rel) }
            val dropped = removed.filter { p -> !libs.any { r -> under(p, r) } }  // of a folder taken out: nothing to doubt
            val waited = _doubt.isNotEmpty()
            val (removed_, unsure) = _sureGone(removed.filter { p -> libs.any { r -> under(p, r) } }, quiet); removed = removed_
            removed += dropped
            if (settle) {
                changed = _settle(changed, found, removed, folders)
            }
            var waiting: Set<String> = if (settle) _unreadFolders() else setOf()
            // nor the others of such a folder that the library knows: half of an album numbered anew would show songs under names that are not theirs yet
            changed = changed.filter { p -> p !in known || Path(p).parent.asPosix() !in waiting }
            val mine = if (otherCue.isEmpty()) setOf() else (changed + _damaged.keys + same).toMutableSet()  // read anyway, or not to be read
            val old = otherCue.filter { r -> r.str("folder") !in waiting && r.str("path") in found && r.str("path") !in mine }
            changed += _otherCue(libs, old, cues, cueCache)
            if (!quiet) {
                _set("phase" to "reading tags", "total" to len(changed), "done" to 0)
            }

            val cueLock = threading.Lock()
            val replaced: MutableSet<String> = mutableSetOf()  // albums with a track whose sound is another one now
            val pending: MutableList<List<Any?>> = mutableListOf()
            val unplayed: MutableMap<String, String> = mutableMapOf()  // files of a kind that is not played
            val lost: MutableSet<String> = mutableSetOf()  // new or changed files that could not be read, though the fault is not in them
            moved.note(changed)
            moved.begin(again = waited)

            fun flush() {
                database.lock().hold {
                    val c = database.conn()
                    c.executemany(
                        // SQL is safe here: column names come from the TRACK_FIELDS constant, values are bound parameters
                        "INSERT INTO tracks (path, folder, mtime, size, cue, ${", ".join(TRACK_FIELDS)})" +
                            " VALUES (${", ".join(List(5 + len(TRACK_FIELDS)) { "?" })})" +
                        " ON CONFLICT(path) DO UPDATE SET folder=excluded.folder, mtime=excluded.mtime, size=excluded.size, cue=excluded.cue, " +
                            TRACK_FIELDS.map { f -> "${s(f)}=excluded.${s(f)}" }.joinToString(
                        ", "),
                        pending,
                    )
                    c.commit()
                }
                pending.clear()
            }

            with_(ThreadPoolExecutor(maxWorkers = maxOf(1, config.SCAN_WORKERS))) { pool ->
                // not as Python, which hands out all of them at once and keeps each answer to the end: a first scan can have more than a hundred thousand
                val ahead = ArrayDeque<concurrent.futures.Future<Dict?>>(); var given = 0
                for ((n_, rel) in changed.withIndex()) {
                    val i = n_ + 1
                    while (given < len(changed) && len(ahead) < AHEAD) {
                        val next = changed[given]
                        ahead.addLast(pool.submit { _probeOne(libs, next, cueCache, cueLock) })
                        given += 1
                    }
                    val fut = ahead.removeFirst()
                    var t: Dict?
                    try {
                        t = fut.result()
                    } catch (e: Throwable) { if (e is BaseException) throw e
                        print("  $rel could not be read: ${repr(e)}")
                        t = null
                    }
                    var kind = ""
                    if (t == null && media.unplayed(libraries.real(rel, libs)).also { kind = it }.isNotEmpty()) {
                        _notDamaged(rel)
                        unplayed[rel] = kind
                    } else if (t == null && _opens(rel, libs)) {
                        _isDamaged(rel, found.getValue(rel))
                    } else if (t == null) {
                        lost.add(rel)
                        _notDamaged(rel)  // nor known to be: it is looked at again as one of these
                    }
                    if (t != null) {
                        val (mtime, size) = found.getValue(rel)
                        _notDamaged(rel)
                        var key = ""
                        if (rel in known && _otherSound(rel, t).also { key = it }.isNotEmpty()) {
                            replaced.add(key)
                        }
                        val folder = Path(rel).parent.asPosix()
                        val real = libraries.real(rel, libs)
                        val cue = if (real != null && cueCache[real.parent]?.second == true) cues.get(folder, "") else ""  // not to be read now: another time
                        pending.add((listOf<Any?>(rel, folder, mtime, size, cue) +
                            TRACK_FIELDS.map { f -> if (f == "has_art") int(t.getValue(f)) else t.getValue(f) }))
                    }
                    if (len(pending) >= 200) {
                        flush()
                    }
                    if (i.mod(1000) == 0) {  // show albums and covers while a long first scan is still running
                        flush()
                        rebuildAlbums()
                        refreshArt(libs, progress = false)
                    }
                    if (!quiet) {
                        _set("done" to i)
                    }
                }
            }
            flush()

            /** A file that could not be read before: it was now, or is again what the library knows, or is gone. */
            fun over(p: String): Boolean {
                if (p in lost || quiet && Path(p).parent.asPosix() !in folders!!) {
                    return false
                }
                return if (p in found) p in changed || known[p] == found[p] else !unavailable(p)
            }

            val soon = _stillLost(lost, ::over)
            _lookAgain(unread, lost and soon, (folders ?: setOf()).filter { f -> _rootOf(f, libs) in missing }.toMutableSet())
            changed = changed.filter { p -> p !in lost }
            _leaveOut(unplayed, found, changed.filter { p -> p in left && p !in unplayed }.toMutableSet())
            // it was played before, and holds another sound now (`same`: a scan was cut short)
            removed += (unplayed.keys.toList() + same).filter { p -> p in known }
            // what moved there is told when all of it is read; what seems damaged has two more tries for it, about an hour
            waiting = waiting or
                (soon or _tries.filter { (_, x_) -> val (n, _) = x_; n < 2 }.map { (p, _) -> p }.toMutableSet())
                    .map { p -> Path(p).parent.asPosix() }.toMutableSet()
            if (replaced.isNotEmpty()) {
                loudness.forget(replaced)
            }

            if (removed.isNotEmpty()) {
                database.lock().hold {
                    val c = database.conn()
                    moved.remember(c, removed)  // a folder renamed or moved: the same files are found elsewhere, now or later
                    c.executemany("DELETE FROM tracks WHERE path = ?", removed.map { r -> listOf(r) })
                    c.commit()
                }
            }

            if (words != null) {  // not in Python: also when no track is new
                lyrics.scanned(found.keys, words) { untold = _grouped }
            }
            val files = len(found)
            found = mutableMapOf(); known.forget()  // not as Python: nothing looks at them any more, and the steps below read the library anew
            try {
                moved.followPlaces()
            } catch (e: Throwable) {
                if (removed.isNotEmpty() || changed.isNotEmpty()) {
                    albumsChanged()  // they are written already, and the next scan finds nothing new: who keeps the catalog goes by that count
                }
                throw e
            }
            val ready: Boolean
            val came: Set<String>
            var arts: Int
            if (quiet) {  // the folder check: only what changed, nothing shown
                ready = moved.noted(waiting)  // also what a scan read that was stopped before its albums were grouped
                try {
                    if (changed.isNotEmpty() || removed.isNotEmpty() || ready) {
                        rebuildAlbums(announce = false)
                    }
                    came = if (changed.isNotEmpty() || removed.isNotEmpty() || ready) moved.follow(waiting, _queuedIds()) else setOf()
                    if (came.isNotEmpty()) {
                        rebuildAlbums(announce = false)
                        folders = folders!! or came  // a cover the owner chose, for an album that was here before the old one went
                    }
                    if (changed.isNotEmpty() || removed.isNotEmpty() || ready) {
                        database.rebuildSearchIndex()
                    }
                    arts = refreshArt(libs, progress = false, folders = folders)  // a cover copied after the tracks too
                } catch (e: Throwable) {
                    if (changed.isNotEmpty() || removed.isNotEmpty() || ready) {
                        albumsChanged()  // the albums may be in the library already, and the next check finds nothing new
                    }
                    throw e
                }
                if (changed.isNotEmpty() || removed.isNotEmpty() || ready || arts != 0) {
                    albumsChanged()  // once the covers are made: a page that reloads now shows a new album with its cover
                }
                // read, and nothing more coming into their folders: a copy over before this look (the files kept their dates)
                val complete: Set<String> = if (settle) changed.map { p -> Path(p).parent.asPosix() }.toMutableSet() - arrivingFolders() else mutableSetOf()
                return dictOf("files" to files, "probed" to len(changed), "removed" to len(removed), "art_updated" to arts, "complete" to len(complete))
            }
            _set("phase" to "grouping albums")
            val boxes = spelling.followFiles()  // a backup from another system: the same names, accents spelled its way
            ready = moved.noted(waiting)  // also what a scan read that was stopped before its albums were grouped
            var grouped = false; val empty_ = _emptyAlbums()
            var albums: Int
            try {
                if (changed.isNotEmpty() || removed.isNotEmpty() || ready || boxes || empty_ ||
                    database.counts().int("albums") == 0 || _groupingVersion() != GROUPING_VERSION) {
                    grouped = true; albums = rebuildAlbums(announce = false)
                    database.rebuildSearchIndex()  // the hourly rescan of an unchanged library skips both
                } else {
                    albums = database.counts().int("albums")
                }
                if (spelling.followAlbums()) {
                    grouped = true; albums = rebuildAlbums(announce = false)
                    database.rebuildSearchIndex()
                }
                if (changed.isNotEmpty() || removed.isNotEmpty() || ready || empty_) {
                    val came = moved.follow(waiting, _queuedIds())
                    if (came.isNotEmpty()) {
                        albums = rebuildAlbums(announce = false)
                    }
                    if (came.isNotEmpty() || moved.renumbered) {
                        database.rebuildSearchIndex()
                    }
                }
            } finally {
                if (grouped) {
                    albumsChanged()  // now, as `follow` gives tracks their ids back: a page that reads before would keep others
                }
            }
            playlists.follow()
            _set("phase" to "cover art")
            arts = refreshArt(libs)
            val changes = dictOf("files" to files, "probed" to len(changed), "removed" to len(removed), "albums" to albums, "art_updated" to arts)
            var warning = if (missing.isNotEmpty()) "not available, kept as is: ${missing.map { r -> str(r.path) }.joinToString(", ")}" else ""
            if (odd.isNotEmpty()) {
                changes["odd_names"] = len(odd)
                val what = if (len(odd) == 1) "file or folder was left out: its name is" else "files or folders were left out: their names are"
                warning = warning.ifEmpty { "${len(odd)} $what not valid text (UTF-8)" }
            }
            other = Counter(other) + Counter(_leftOut().values.map { (kind, _) -> kind })
            if (other.isNotEmpty()) {  // not a fault, so not in `error`: the page says it on a line of its own
                changes["left_out"] = other.mostCommon().toMap().toMutableMap()
            }
            val damaged = _damaged.keys.sorted()
            if (damaged.isNotEmpty()) {
                changes["damaged"] = len(damaged)
                val names = damaged.map { p -> libraries.display(p) }
                val more = if (len(names) > 5) " and ${len(names) - 5} more" else ""
                val said = "${len(names)} ${if (len(names) == 1) "file" else "files"} could not be read, empty or damaged: ${", ".join(names.cut(0, 5))}$more"
                warning = if (warning.isNotEmpty()) "$warning. $said" else said
            }
            if (unsure != 0) {
                changes["unsure"] = unsure
                warning = "${s(unsure)} tracks are not in the music folder: looked for again in a minute before they leave the library"
            }
            _set("running" to false, "phase" to "idle", "finished_at" to time.time(), "changes" to changes, "error" to warning)

            metadata.requestPass()  // album editorial for new albums, in the background
            return changes
        } catch (e: Throwable) { if (e is BaseException) throw e
            if (!quiet) {
                _set("running" to false, "phase" to "error", "finished_at" to time.time(), "error" to str(e))
            }
            throw e
        } finally {
            if (untold == _grouped) {
                albumsChanged()  // also when the scan broke off after it
            }
            if (!quiet) {
                gc.tidyUpSoon()  // not in Python, which gives back at once what nobody has: the list of all files, and all rows
            }
        }
    }

    val DISC_FOLDER = re.compile("""(cd|disc|disk|disque)\s*[-_.]?\s*(\d+)(\b.*)?""", re.IGNORECASE)
    // a disc marker at the end of a folder name or album title: "Live in London Disc 2", "Their Law (CD1)",
    // "We Are Skint [Disc 1]", "Alive - CD2", "Logical Progression (2 of 2)". "Vol. 4" is a release of its own, not a disc.
    val DISC_SUFFIX = re.compile(
        """[\s\-_,.]*[(\[]?\s*(?<![a-z])(?:cd|disc|disk|disque)\s*[-_.#]?\s*(\d{1,2})(?:\s*(?:of|/)\s*\d{1,2})?\s*[)\]]?\s*$""" +
        """|\s*[(\[]\s*(\d{1,2})\s*(?:of|/)\s*\d{1,2}\s*[)\]]\s*$""",
        re.IGNORECASE,
    )

    /** 'Their Law (CD1)' -> ('Their Law', 1); a name without a disc marker is returned as is, with 0. */
    val stripDisc = lruCache(4096) { name: String ->  // asked for every track, folder by folder: the same few names each time
        val m = DISC_SUFFIX.search(name)
        if (m == null || m.start() == 0) {
            Pair(name, 0)
        } else {
            Pair(name.cut(0, m.start()).rstrip(" -_,([").ifEmpty { name }, int(m.group(1) ?: m.group(2)))
        }
    }

    /** 'Artist - Album/CD2' -> ('Artist - Album', 2): disc subfolders belong to one album. */
    val albumFolder = lruCache(4096) { folder: String ->
        val (parent, _, last) = folder.rpartition("/")
        val m = DISC_FOLDER.fullmatch(last)
        if (parent.isNotEmpty() && m != null) {
            Pair(parent, nearInt(m.group(2)))
        } else {
            Pair(folder, 0)
        }
    }

    val DISC_IN_NAME = re.compile("""(?<![a-z0-9])(?:cd|disc|disk|disque)\s*[-_.#]?\s*(\d{1,2})(?!\d)""", re.IGNORECASE)

    /** Where a track belongs: (grouping folder, album title, disc number or 0, grouped by the parent folder).
     * Discs split over sibling folders ("Alive - CD1", "Singles 93-03 (CD1 - Virgin)") or titles ("Anthology [CD1]") make
     * one album: such discs are grouped by their parent folder, with the album title (and artist, see rebuild_albums). */
    val albumGroup: Cached2<String, String, List<Any?>> = lruCache(4096) { folder_: String, title: String ->
        var folder = folder_
        val (folder__, disc_) = albumFolder(folder); folder = folder__; var disc = disc_
        if (disc != 0) {  // "Album/CD2": the album folder is known
            return@lruCache listOf(folder.split("/").map { p -> stripDisc(p).first }.joinToString("/"), stripDisc(title).first, disc, false)
        }
        val (parent, _, last) = folder.rpartition("/")
        val (strippedTitle, titleDisc) = stripDisc(title)
        val (lastName, lastDisc) = stripDisc(last)
        val m = DISC_IN_NAME.search(last)
        disc = lastDisc or { (if (m != null && m.start() > 0) int(m.group(1)) else 0) or { titleDisc } }
        if (disc == 0) {
            return@lruCache listOf(folder, title, 0, false)
        }
        val parts = if (parent.isNotEmpty()) parent.split("/").map { p -> stripDisc(p).first } else listOf()
        listOf("/".join(parts), strippedTitle, disc, true)
    }

    /** 'The Prodigy ' and 'Prodigy', 'The Chemical Brothers' and 'Chemical Brothers': the same artist for disc grouping. */
    fun _artistKey(artist: String): String {
        val name = " ".join(artist.casefold().split())
        return if (name.startsWith("the ")) name.cut(4) else name
    }

    fun _mostCommon(values: List<String>): String {
        var values = values
        values = values.filter { v -> v.isNotEmpty() }
        return if (values.isNotEmpty()) Counter(values).mostCommon(1)[0].first else ""
    }

    val GROUPING_VERSION = 8  // bump when the way tracks are grouped into albums changes: the next scan regroups everything

    fun _groupingVersion(): Int {
        database.lock().hold {
            return int(database.conn().execute("PRAGMA main.user_version").fetchone()!![0])
        }
    }

    /** (album folder, disc) of a track before box sets: the folder or title marker wins over the tag, as discs ripped
     * one at a time are often all tagged "disc 1". Box sets (server/boxsets.py) are keyed by these values. */
    fun trackDisc(t: Dict): Pair<String, Int> {
        return Pair(albumFolder(t.str("folder")).first, int(albumGroup(t.str("folder"), t.str("album"))[2] or { t["disc_no"] }))
    }

    /** Album folders side by side that are discs of one album by their tags alone: same album title and artist,
     * each with its own disc numbers ("Les Inrocks - 20 ans/1986-1990" disc 1 ... "/2004-2006" disc 6). */
    fun _sameTitleDiscs(rows: Iterable<Dict>): Set<String> {
        val byTitle: MutableMap<Triple<String, String, String>, MutableMap<String, MutableSet<Int>>> = mutableMapOf()
        for (t in rows) {
            val (unit, disc) = trackDisc(t)
            val parent = unit.rpartition("/").first
            if (parent.isNotEmpty()) {
                val k = Triple(parent, stripDisc(t.str("album")).first.casefold(), _artistKey(stripDisc(t.str("album_artist")).first))
                byTitle.getOrPut(k) { mutableMapOf() }.getOrPut(unit) { mutableSetOf() }.add(disc)
            }
        }
        val out: MutableSet<String> = mutableSetOf()
        for (units in byTitle.values) {
            val discs = units.values.toList()
            if (len(units) >= 2 && discs.all { d -> 0 !in d } && len(discs.flatten().toSet()) == discs.sumOf { d -> len(d) }) {
                out.addAll(units.keys)
            }
        }
        return out
    }

    val DISC_PREFIX = re.compile("""^\s*(?:cd|disc|disk|disque)\s*[-_.#]?\s*\d{1,2}\s*[-:._]\s*""", re.IGNORECASE)  // "Disc 1 - Drukqs"
    val NUMBER_SUFFIX = re.compile("""\s*[(\[]\s*\d{1,2}\s*[)\]]\s*$""")  // "Cool Ruler (1)", inside a disc folder only
    val _UNTITLED = mutableSetOf("", "unknowntitle", "unknownalbum", "untitled")

    /** A title without case, punctuation or spaces: "Mo' Wax: Royalties" and "Mo' Wax- Royalties" are the same. */
    fun _loose(title: String): String {
        return re.sub("""[\W_]+""", "", title.casefold().replace("&", " and "))
    }

    /** No title of its own: none, a program's word for none, or only the number of the disc (a rip without tags is named after "CD1"). */
    fun _untitled(title: String): Boolean {
        val m = DISC_FOLDER.fullmatch(title.strip())
        return _loose(title) in _UNTITLED || m != null && _loose(m.group(3) ?: "").isEmpty()
    }

    /** The album title of one disc without its disc marking: "Disc 1 - Drukqs", "Drukqs - CD1", "Drukqs (1)" -> "Drukqs". */
    fun discSetTitle(title: String): String {
        var t = DISC_PREFIX.sub("", stripDisc(title).first).strip()
        t = NUMBER_SUFFIX.sub("", t).strip()
        return t.ifEmpty { title }
    }

    /** Folders whose discs without a title the owner has put in a set by hand: it stays as it is, with the names given there. */
    fun _untitledDiscsInSets(c: sqlite3.Connection): Set<String> {
        val keys = c.execute("SELECT disc_key FROM u.album_set_discs").map { r -> (r[0] as String).split("\u001f") }
        return keys.filter { k -> len(k) == 2 && _untitled(k[1]) }.map { k -> k[0] }.toMutableSet()
    }

    /** Folders whose disc subfolders (CD1/, CD 2/, Disc 3/, Disk4/, "CD5 Name/") are one album: every disc's title,
     * without its disc marking, punctuation and case, is the same (an untitled disc joins them). Folder -> the album's
     * title (the one of the first disc). Discs with titles of their own (a box of albums, "Parallel" and "871") stay apart.
     * Where no disc has a title (a rip without tags), the folder's name is the album's, as for an album without disc subfolders;
     * not for one of `in_sets`. */
    fun _discFolderTitles(rows: Iterable<Dict>, inSets: Set<String> = setOf()): Map<String, String> {
        val discs: MutableMap<String, MutableMap<Int, MutableList<String>>> = mutableMapOf()
        for (t in rows) {
            val (unit, disc) = albumFolder(t.str("folder"))
            if (disc != 0) {
                discs.getOrPut(unit) { mutableMapOf() }.getOrPut(disc) { mutableListOf() }.add(discSetTitle(t.str("album")))
            }
        }
        val out: MutableMap<String, String> = mutableMapOf()
        for ((unit, byDisc) in discs) {
            val titled = byDisc.entries.associate { (d, vs) -> d to vs.filter { v -> !_untitled(v) } }
            val keys = titled.values.flatMap { vs -> vs.map { v -> _loose(v) } }.toMutableSet()
            if (keys.isEmpty() && !(unit.startsWith("@") && "/" !in unit)) {  // "@name" is a music folder of the settings, not an album
                if (unit.split("/").map { p -> stripDisc(p).first }.joinToString("/") !in inSets) {
                    out[unit] = tags.ofFolder(stripDisc(tags.nfc(unit.rpartition("/").third)).first)
                }
            }
            if (len(keys) != 1 || len(byDisc) < 2) {
                continue  // titles of their own: leave the discs as they are
            }
            val first = titled.entries.sortedBy { it.key }.filter { (_, vs) -> vs.isNotEmpty() }.map { (_, vs) -> vs }.first()
            out[unit] = _mostCommon(first)
        }
        return out
    }

    @Volatile var _grouped = 0  // albums regrouped (or their covers changed) since the server started: the browser reloads its album list when this changes.
    // It begins at 0 with each start: compare it together with the last scan's `finished_at`

    @Volatile var _regrouped = 0  // as often as the albums were grouped, told or not: server/catalog.kt reads them some at a time

    fun groupingCount(): Int {
        return _grouped
    }

    @Volatile var _covers = 0  // covers that are another one now, since the server started, whoever changed them (server/news.py)

    fun coversCount(): Int {
        return _covers
    }

    fun coverChanged() {
        _covers += 1
    }

    /** The album list changed (a regroup, a cover made or found in the background): open pages reload it. */
    fun albumsChanged() {
        _grouped += 1
    }

    val ALBUM_FIELDS = listOf("title", "artist", "year", "genre", "folder", "track_count", "duration", "format", "added_at")

    /** The owner's correction (server/albumedits.py), once laid on the track, else its tag. */
    fun _shown(t: Dict, tag: String, edit: String): Any? {
        return if (t[edit] == null) t.getValue(tag) else t[edit]
    }

    /** What an album row says, from its tracks in order. */
    fun _albumValues(tracks: List<Dict>): Dict {
        val artists = tracks.filter { t -> truthy(t["artist"]) }.map { t -> _shown(t, "artist", "edit_artist") as String }.toMutableSet()
        val formats = tracks.map { t -> _formatLabel(t) }.toMutableSet()
        return dictOf(
            "title" to _shown(tracks[0], "album", "edit_album"),
            "artist" to (_mostCommon(tracks.map { t -> _shown(t, "album_artist", "edit_album_artist") as String }).ifEmpty {
                if (len(artists) == 1) artists.first() else "Various Artists" }),
            "year" to tracks.maxOf { t -> int(_shown(t, "year", "edit_year")) },
            "genre" to _mostCommon(tracks.map { t -> _shown(t, "genre", "edit_genre") as String }),
            "folder" to tracks[0]["album_folder"],
            "track_count" to len(tracks),
            "duration" to tracks.sumOf { t -> t.num("duration") },
            "format" to (if (len(formats) == 1) formats.first() else "Mixed"),
            "added_at" to tracks.maxOf { t -> t.num("mtime") },
        )
    }

    /** The folder of a set: the one holding all its discs and nothing else, or its first disc's. `home`: the folder of every album before the sets. */
    fun _setFolder(discs: List<String>, home: Map<String, String>): String {
        val folders = discs.map { k -> home.getValue(k) }
        var common: List<String> = folders[0].split("/")
        for (f in folders.cut(1)) {
            val parts = f.split("/")
            val n = common.zip(parts).withIndex().filter { (_, x_) -> val (x, y) = x_; x != y }.map { (i, _) -> i }.firstOrNull() ?:
                minOf(len(common), len(parts))
            common = common.cut(0, n)
        }
        val place = "/".join(common)
        if (place.isEmpty() || place.startsWith("@") && "/" !in place) {
            return folders[0]
        }
        val inside = home.filter { (_, folder) -> folder == place || folder.startsWith("$place/") }.map { (k, _) -> k }.toMutableSet()
        return if (discs.toMutableSet().containsAll(inside)) place else folders[0]
    }

    /** Lay the owner's sets (server/albumsets.py) over the albums: in `groups` the discs give way to one album per set.
     * `others`: the folder of each album that is not in `groups`, as only some are worked out.
     * Returns (the sets' own title, artist, year and folder by album key, the rows of set_discs). */
    /** `here`: the albums that are in no set yet. `home`: the folder of every album before the sets. `take` gives the tracks of one of those `here`,
     * which is in no other set then; `groups` gets those of each set. */
    fun _laySets(
        c: sqlite3.Connection, here: Set<String>, home: Map<String, String>, groups: MutableMap<String, MutableList<Dict>>, take: (String) -> MutableList<Dict>,
    ): Pair<Map<String, Dict>, List<Dict>> {
        val own: MutableMap<String, Dict> = mutableMapOf()
        val rows: MutableList<Dict> = mutableListOf()
        for (s in albumsets.load(c)) {
            val discs = s.list<Dict>("discs").filter { d -> d.str("disc_key") in here }
            val order = s.dict("order")  // track path -> number
            if (discs.isEmpty()) {
                continue  // none of them in the library now: the set waits for them
            }
            val key = albumsets.setKey(s.str("id"))
            val tracks = mutableListOf<Dict>(); var number = 0
            for ((n_, d) in discs.withIndex()) {
                val n = n_ + 1
                val mine = take(d.str("disc_key"))
                val values = _albumValues(mine)
                val ownDiscs = dictOf("merged" to int(truthy(s["order"])), "disc_count" to len(mine.map { t -> t["album_disc"] }.toMutableSet()))
                rows.add(dictOf("disc_key" to d["disc_key"], "album_key" to key,
                    "position" to (if (order.isNotEmpty()) n else number + 1), "name" to d["name"], *ownDiscs.pairs, *values.pairs))
                if (order.isNotEmpty()) {  // one disc: the numbers are the owner's
                    tracks += mine
                    continue
                }
                var last: Any? = null
                for (t in mine) {  // an album of several discs takes as many numbers
                    if (!eq(t["album_disc"], last)) {
                        val (last_, number_) = Pair(t["album_disc"], number + 1); last = last_; number = number_
                    }
                    t["album_disc"] = number; t["disc_name"] = d["name"] or { values["title"] }
                }
                tracks += mine
            }
            if (order.isNotEmpty()) {
                for (t in tracks) {
                    t["album_disc"] = 0; t["disc_name"] = ""; t["set_no"] = order[t.str("path")]
                }
                var new = order.values.maxOf { int(it) }
                for (t in tracks) {  // a file that came since: at the end
                    if (t["set_no"] == null) {
                        t["set_no"] = new + 1; new = t.int("set_no")
                    }
                }
                tracks.sortBy { t -> t.int("set_no") }
            }
            groups[key] = tracks
            own[key] = dictOf("title" to s["title"], "artist" to s["artist"], "folder" to _setFolder(discs.map { d -> d.str("disc_key") }, home))
            if (truthy(s["year"])) {
                own[key]!!["year"] = s["year"]
            }
        }
        return Pair(own, rows)
    }

    val _KEPT = "art_hash, art_src, art_src_mtime"  // what an album keeps while it is in a set, with its id

    /** The albums inside sets, with the id and the cover each had as an album (and has again when it leaves the set). */
    fun _storeSetDiscs(c: sqlite3.Connection, rows: List<Dict>, only: Set<String>? = null) {
        // SQL is safe in this function: the column names are constants, values are bound parameters
        val kept: MutableMap<Any?, List<Any?>> = c.execute("SELECT key, id, $_KEPT FROM albums").associate { r -> r["key"] to r.toList().cut(1) }.toMutableMap()
        kept.putAll(c.execute("SELECT disc_key, album_id, $_KEPT FROM set_discs").associate { r -> r["disc_key"] to r.toList().cut(1) })
        if (only == null) {
            c.execute("DELETE FROM set_discs")
        } else {
            c.executemany("DELETE FROM set_discs WHERE disc_key = ?", only.map { k -> listOf(k) })
        }
        val fields = (listOf("disc_key", "album_key", "position", "name", "merged", "disc_count") + ALBUM_FIELDS)
        c.executemany(
            "INSERT INTO set_discs (${", ".join(fields)}, album_id, $_KEPT) VALUES (${", ".join(List(len(fields) + 4) { "?" })})",
            rows.map { r -> (fields.map { f -> r.getValue(f) } + kept.get(r.getValue("disc_key"), listOf(null, "", "", 0.0))) },
        )
    }

    /** The tracks of these albums, by their keys before the sets, and all that decide with them how they are grouped: those beside them
     * in their folders. None: only the whole library tells, as something in it is not grouped yet. */
    fun _around(c: sqlite3.Connection, only: Set<String>): Ids? {
        if (_groupingVersion() != GROUPING_VERSION || c.execute("SELECT 1 FROM tracks WHERE home_key = '' LIMIT 1").fetchone() != null) {
            return null  // an update or a backup brought back, and no scan since
        }
        c.execute("CREATE TEMP TABLE IF NOT EXISTS only_keys (key TEXT PRIMARY KEY)")
        c.execute("CREATE TEMP TABLE IF NOT EXISTS only_folders (folder TEXT PRIMARY KEY)")
        c.execute("DELETE FROM only_keys")
        c.execute("DELETE FROM only_folders")
        c.executemany("INSERT INTO only_keys VALUES (?)", only.map { k -> listOf(k) })
        val mine = c.execute("SELECT DISTINCT folder FROM tracks WHERE home_key IN (SELECT key FROM only_keys)").map { r -> r[0] as String }.toMutableSet()
        val units = mine.map { f -> albumFolder(f).first }.toMutableSet()
        val beside = units.map { u -> u.rpartition("/").first }.toMutableSet() - mutableSetOf("")
        val near = c.execute("SELECT DISTINCT folder FROM tracks").fetchall().mapNotNull { r ->
            val f = r[0] as String; val u = albumFolder(f).first; if ((u in units || u.rpartition("/").first in beside)) f else null }
        c.executemany("INSERT INTO only_folders VALUES (?)", (near + mine).toMutableSet().map { f -> listOf(f) })
        return Ids(c.execute("SELECT id FROM tracks WHERE folder IN (SELECT folder FROM only_folders) $_IN_ORDER"))
    }

    /** The tags read before tags.parse_probe spelled accents one way (NFC): an album whose files spell them in two ways was two albums.
     * The same for what is remembered of files that went (server/moved.py). Returns the album keys these had -> the ones they have now. */
    fun _oneSpelling(c: sqlite3.Connection): Map<String, String> {
        val names = listOf("title", "artist", "album", "album_artist", "genre")
        // SQL is safe here: the names are the constants above and below
        for (r in c.execute("SELECT id, ${", ".join(names)} FROM tracks").fetchall()) {
            val now = names.map { n -> tags.nfc(r.str(n)) }
            if (now != names.map { n -> r[n] }) {
                c.execute("UPDATE tracks SET ${names.map { n -> "${s(n)}=?" }.joinToString(", ")} WHERE id=?", *now.toTypedArray(), r["id"])
            }
        }
        val keys: MutableMap<String, String> = mutableMapOf()
        for (table in listOf("gone_tracks", "read_tracks")) {
            for (r in c.execute("SELECT path, home_key, title FROM $table").fetchall()) {
                val (folder, sep, names_) = r.str("home_key").partition("\u001f")
                val key = "${s(folder)}${s(sep)}${tags.nfc(names_).casefold()}"; val title = tags.nfc(r.str("title"))
                if (!eq(Pair(key, title), Pair(r["home_key"], r["title"]))) {
                    c.execute("UPDATE $table SET home_key = ?, title = ? WHERE path = ?", key, title, r["path"])
                }
                if (key != r["home_key"]) {
                    keys[r.str("home_key")] = key
                }
            }
        }
        return keys
    }

    /** The album under its new key is the one it was, in its folder: its title is read in another way, or was two for its files. */
    fun _sameAlbum(old: String, new: String): Boolean {
        return old.partition("\u001f").first == new.partition("\u001f").first && !new.endsWith("\u001fbox")
    }

    /** Numbers of tracks, a long one each. */
    class Ids(rows: Iterable<sqlite3.Row> = listOf()) {
        private var all = LongArray(4)
        var size = 0
            private set

        init {
            for (r in rows) {
                add(long(r[0]))
            }
        }

        fun add(id: Long) {
            if (size == all.size) {
                all = all.copyOf(size * 2)
            }
            all[size++] = id
        }

        fun part(from: Int, to: Int): List<Long> = (from until minOf(to, size)).map { i -> all[i] }
    }

    val _IN_ORDER = "ORDER BY folder, disc_no, track_no, path"
    var TRACKS_AT_ONCE = 2000

    /** These tracks, in that order, a part of them at a time. */
    fun _tracks(c: sqlite3.Connection, columns: String, ids: Ids): Sequence<Dict> = sequence {
        for (from in 0 until ids.size step TRACKS_AT_ONCE) {
            val part = ids.part(from, from + TRACKS_AT_ONCE)
            // SQL is safe here: the columns are constants
            val rows = c.execute("SELECT $columns FROM tracks t LEFT JOIN albums a ON a.id = t.album_id WHERE t.id IN (${", ".join(List(len(part)) { "?" })})", *part.toTypedArray())
                .associate { r -> long(r["id"]) to r.toDict() }
            yieldAll(part.map { id -> rows.getValue(id) })
        }
    }

    /** What decides, with its own tags, in which album a track is. */
    class Beside(val boxes: Map<String, Dict>, val discSets: Map<String, String>, val sideBySide: Set<String>)

    /** The key of the track's album. The track gets what it shows in it. */
    fun _place(t: Dict, by: Beside): String {
        val g = albumGroup(t.str("folder"), t.str("album")); var group = g[0] as String; var title = g[1] as String; var byParent = g[3] as Boolean
        val (unit, disc) = trackDisc(t)
        t["album_folder"] = unit
        t["album_artist"] = stripDisc(t.str("album_artist")).first
        t["disc_name"] = ""; t["set_no"] = null
        val box = by.boxes.get("${s(unit)}\u001f${s(disc)}")
        if (box != null) {  // one disc of a box set: the box is the album
            t["disc_name"] = t["album"]
            t["album"] = box["title"]; t["album_artist"] = box["artist"]; t["album_disc"] = box["position"]
            return "${s(box["parent"])}\u001f${box.str("title").casefold()}\u001fbox"
        }
        t["album_disc"] = disc
        if (unit in by.discSets && albumFolder(t.str("folder")).second != 0) {
            title = by.discSets.getValue(unit)  // a disc of a set in disc subfolders: the set's one title
        }
        t["album"] = title
        if (unit in by.sideBySide) {
            group = unit.rpartition("/").first.split("/").map { p -> stripDisc(p).first }.joinToString("/"); byParent = true
        }
        var key = "$group\u001f${title.casefold()}"
        if (byParent) {  // discs of one album sit side by side: another artist's album of the same title stays apart
            key += "\u001f${_artistKey(t.str("album_artist"))}"
        }
        return key
    }

    /** A track's place in its album. */
    class Place(val disc: Int, val no: Int, val path: String, val said: String)

    /** An album while it is put together: which tracks, and what is asked of all albums before one of them is written. */
    class Group {
        val ids = Ids()
        private var numbered = false  // one of them has the number of a disc: then those without one are of the first ("Xen Cuts" next to "Xen Cuts - CD2")
        private val first = arrayOfNulls<Place>(2)  // of those without the number of a disc, and of the others: `said` is the folder
        private val moved: MutableList<Place> = mutableListOf()  // those that were in another album: `said` is its key

        fun add(t: Dict, was: String) {
            val at = Place(int(t["album_disc"]), t.int("track_no"), t.str("path"), t.str("album_folder"))
            ids.add(t.long("id"))
            val i = if (at.disc == 0) 0 else 1
            numbered = numbered || i == 1
            if (first[i] == null || ORDER.compare(at, first[i]!!) < 0) {
                first[i] = at
            }
            if (was.isNotEmpty()) {
                moved.add(Place(at.disc, at.no, at.path, was))
            }
        }

        private fun last(p: Place) = if (numbered && p.disc == 0) Place(1, p.no, p.path, p.said) else p

        fun folder(): String = first.filterNotNull().map(::last).minWithOrNull(ORDER)!!.said

        fun moved(): List<Place> = moved.map(::last).sortedWith(ORDER)

        companion object {
            val ORDER = compareBy<Place>({ p -> p.disc }, { p -> p.no }, { p -> p.path })
        }
    }

    /** Not as Python, which has every track of the library at hand meanwhile: here only their numbers are, and the tracks come a part at a time.
     *
     * Group tracks into albums, keeping album ids stable: by folder and album title, discs of one release together
     * (disc folders, also when their titles differ only by a disc marking or punctuation, disc titles, same-title discs
     * side by side, box sets found online), then over that the owner's corrections (server/albumedits.py) and the sets the
     * owner made by hand (server/albumsets.py). The grouping reads the tags only, never a correction.
     * announce: open pages reload the list now; False when the caller does once the covers are made too (the folder check).
     * only: the owner changed a set or a correction, and these are the albums (their keys before the sets; all of a set's) it is about: no
     * file was read since, so nothing else can change. When their tracks turn out to be grouped in another way than before, all is done anew. */
    fun rebuildAlbums(announce: Boolean = true, only: Set<String>? = null): Int {
        var only: Set<String>? = only

        val written = (listOf("album_id", "album_disc", "home_key", "home_disc", "disc_name", "set_no") + albumedits.TRACK_COLUMNS + listOf("edit_title"))
        val count: Int
        database.lock().hold {
            val c = database.conn()
            only = only?.let { albumsets.wholeSets(c, it) }
            var respelled: Map<String, String> = mapOf()
            var ids_: Ids? = only?.let { _around(c, it) }
            if (ids_ == null) {
                if (_groupingVersion() != GROUPING_VERSION) {
                    respelled = _oneSpelling(c)
                }
                only = null; ids_ = Ids(c.execute("SELECT id FROM tracks $_IN_ORDER"))
            }
            val ids: Ids = ids_!!
            val names = "t.id, t.folder, t.album, t.album_artist, t.disc_no"
            val rows = _tracks(c, names, ids).asIterable()
            val by = Beside(boxsets.mapping(c), _discFolderTitles(rows, _untitledDiscsInSets(c)), _sameTitleDiscs(rows))
            var groups: MutableMap<String, Group> = mutableMapOf()
            // the album each track had before, sets aside: a set is not a move
            for (t in _tracks(c, "$names, t.track_no, t.path, COALESCE(NULLIF(t.home_key, ''), a.key) AS was", ids)) {
                val was = t.strOrNull("was") ?: ""; val key = _place(t, by)
                groups.getOrPut(key) { Group() }.add(t, if (was == key) "" else was)
            }
            if (only != null) {
                groups = groups.filter { (k, _) -> k in only!! }.toMutableMap()
                val now = groups.entries.flatMap { (k, g) -> g.ids.part(0, g.ids.size).map { id -> id to k } }.toMap()
                if (!eq(now, c.execute("SELECT id, home_key FROM tracks WHERE home_key IN (SELECT key FROM only_keys)").associate { r -> long(r[0]) to r[1] })) {
                    return rebuildAlbums(announce)
                }
            }
            // album key of an earlier scan -> the keys its tracks have now (merged or split)
            val moves: MutableMap<String, MutableSet<String>> = mutableMapOf()
            val trackKeys: MutableMap<String, String> = mutableMapOf()  // track path -> its new album key, for tracks that changed album
            for ((key, g) in groups) {
                for (p in g.moved()) {
                    moves.getOrPut(p.said) { mutableSetOf() }.add(key)
                    trackKeys[p.path] = key
                }
            }
            for ((old, key) in respelled) {
                moves.getOrPut(old) { mutableSetOf(key) }  // of an album that is gone, and may be found in another folder after this
            }
            val alive = groups.keys.toMutableSet()
            if (only == null) {
                albumedits.follow(c, moves, alive)
            }
            val edits = albumedits.load(c); val files: MutableMap<String, String> = mutableMapOf(); val titles = tracktitles.load(c)
            val stored: MutableMap<Any?, List<Any?>> = mutableMapOf()  // of the tracks at hand: only what changes is written, every request waits meanwhile

            /** The tracks of these albums, in their order, as they are to be. */
            fun read(keys: List<String>): Map<String, MutableList<Dict>> {
                val all = Ids()
                for (key in keys) {
                    val mine = groups.getValue(key).ids
                    mine.part(0, mine.size).forEach(all::add)
                }
                val rows = _tracks(c, "t.*", all).iterator()
                return keys.associateWith { key ->
                    val tracks = MutableList(groups.getValue(key).ids.size) { rows.next() }
                    for (t in tracks) {
                        stored[t["id"]] = written.map { f -> t.getValue(f) }
                        _place(t, by)
                    }
                    if (tracks.any { t -> truthy(t["album_disc"]) }) {
                        for (t in tracks) {
                            t["album_disc"] = t["album_disc"] or { 1 }  // "Xen Cuts" next to "Xen Cuts - CD2": the first disc
                        }
                    }
                    tracks.sortWith(compareBy<Dict>({ t -> int(t["album_disc"]) }, { t -> t.int("track_no") }, { t -> t.str("path") }))
                    for (t in tracks) {
                        t["home_key"] = key; t["home_disc"] = t["album_disc"]
                        t.putAll(albumedits.TRACK_COLUMNS.associateWith { null })
                        val title = titles[t.str("path")]
                        t["edit_title"] = if (!eq(title, t["title"])) title else null
                    }
                    if (key in edits) {
                        val fromTags = _albumValues(tracks)
                        files[key] = albumedits.fileValues(fromTags)
                        albumedits.lay(tracks, fromTags, edits.getValue(key))
                    }
                    tracks
                }
            }

            if (only == null) {
                albumsets.follow(c, moves, alive)
            }
            val home: MutableMap<String, String> = mutableMapOf()  // the folders of the albums before the sets
            if (only != null) {
                home.putAll(c.execute("SELECT key, folder FROM albums").fetchall().filter { r -> albumsets.setIdOf(r.str("key")).isEmpty() }.associate { r -> r.str("key") to r.str("folder") })
                home.putAll(c.execute("SELECT disc_key, folder FROM set_discs").fetchall().associate { r -> r.str("disc_key") to r.str("folder") })
            }
            for ((key, g) in groups) {
                home[key] = g.folder()
            }
            val ofSets: MutableMap<String, MutableList<Dict>> = mutableMapOf(); val inSets: MutableSet<String> = mutableSetOf()
            val left = alive.toMutableSet()  // two sets may name the same album: the first one has it
            val (own, setRows) = _laySets(c, left, home, ofSets) { key -> left.remove(key); inSets.add(key); read(listOf(key)).getValue(key) }
            val existing = c.execute("SELECT id, key FROM albums").associate { r -> r.str("key") to r.long("id") }
            val wasDisc = c.execute("SELECT disc_key, album_id AS id, $_KEPT FROM set_discs").associate { r -> r.str("disc_key") to r.toDict() }
            _storeSetDiscs(c, setRows, only)
            val had: MutableSet<Any?> = mutableSetOf()  // the albums that these tracks were in

            fun store(key: String, tracks: List<Dict>) {
                val values = dictOf(*_albumValues(tracks).pairs, *(own[key] ?: dictOf()).pairs, "file_values" to (files[key] ?: ""))
                if (key in own && edits[key]?.containsKey("genre") == true) {  // a set: its genres are the only correction kept for it
                    values["file_values"] = albumedits.fileValues(values)
                    values["genre"] = edits.getValue(key)["genre"]
                }
                val albumId: Any?
                if (key in existing) {
                    val before = c.execute("SELECT * FROM albums WHERE id = ?", existing[key]).fetchone()!!
                    if (values.any { (k, v) -> !eq(before[k], v) }) {
                        // SQL is safe here: column names are the fixed keys of `values` built above, values are bound parameters
                        c.execute("UPDATE albums SET ${values.keys.map { k -> "$k=?" }.joinToString(", ")} WHERE id=?",
                            *values.values.toTypedArray(), existing[key])
                    }
                    albumId = existing[key]
                } else {
                    if (key in wasDisc) {  // out of a set: the cover it had, and its id if it is free
                        values.putAll(wasDisc.getValue(key).filter { (k, _) -> k != "disc_key" })
                        if (!truthy(values["id"]) || existing.values.any { eq(it, values["id"]) }) {
                            values.pop("id")
                        }
                    }
                    val sql = "INSERT INTO albums (key, ${", ".join(values.keys)}) VALUES (?, ${", ".join(List(len(values)) { "?" })})"
                    val cur = c.execute(sql, key, *values.values.toTypedArray())
                    albumId = cur.lastrowid
                }
                c.executemany(
                    // SQL is safe here: the column names are constants
                    "UPDATE tracks SET ${written.map { f -> "${s(f)}=?" }.joinToString(", ")} WHERE id=?",
                    tracks.mapNotNull { t -> val now = (listOf<Any?>(albumId) + written.cut(1).map { f -> t.getValue(f) }); val before = stored.pop(t["id"])
                        had.add(before[0])
                        if (!eq(now, before)) (now + listOf(t["id"])) else null },
                )
            }

            val part: MutableList<String> = mutableListOf(); var n = 0
            for ((key, g) in groups) {
                if (key in inSets) {
                    continue
                }
                if (n > 0 && n + g.ids.size > TRACKS_AT_ONCE) {
                    read(part).forEach { (k, v) -> store(k, v) }
                    part.clear(); n = 0
                }
                part.add(key); n += g.ids.size
            }
            read(part).forEach { (k, v) -> store(k, v) }
            ofSets.forEach { (k, v) -> store(k, v) }
            val shown = (alive - inSets) + ofSets.keys
            if (only == null) {
                c.executemany("DELETE FROM albums WHERE key=?", existing.keys.filter { k -> k !in shown }.map { k -> listOf(k) })
                val same = moves.filter { (old, news) -> len(news) == 1 && _sameAlbum(old, news.first()) }.map { (old, _) -> old }.toMutableSet()
                for (old in same - alive) {
                    val new: String
                    if (tags.nfc(old) == tags.nfc(
                        moves.getValue(old).first().also { new = it })) {  // the same tracks, or measured again as their number is another
                        c.execute("UPDATE OR IGNORE u.album_loudness SET album_key = ? WHERE album_key = ?", new, old)
                    }
                }
                userdata.moveAlbumKeys(c, moves.filter { (old, _) -> old in same }, trackKeys, alive = alive, sameAlbum = true)
                userdata.moveAlbumKeys(c, moves.filter { (old, _) -> old !in same }, trackKeys, alive = alive)
                c.execute("PRAGMA main.user_version = $GROUPING_VERSION")  // a constant, not input
            } else {  // the albums that these tracks were in, and are no more
                c.executemany("DELETE FROM albums WHERE id=?", existing.filter { (k, i) -> had.any { eq(it, i) } && k !in shown }.map { (_, i) -> listOf(i) })
            }
            count = int(c.execute("SELECT COUNT(*) FROM albums").fetchone()!![0])
            c.commit()
            _regrouped += 1
        }
        if (announce) {
            albumsChanged()
        }
        return count
    }

    /** An album without a track: its tracks went, and the scan was cut off before the albums were grouped. */
    fun _emptyAlbums(): Boolean {
        return database.query("SELECT 1 FROM albums a WHERE NOT EXISTS (SELECT 1 FROM tracks t WHERE t.album_id = a.id) LIMIT 1").isNotEmpty()
    }

    /** The image file or track an album's cover comes from; `album` is an album, or a disc inside a set ("disc_key"). */
    fun _artSource(libs: List<libraries.Root>, album: Dict): Path? {
        val (where, arg) = if ("disc_key" in album) Pair("home_key=?", album["disc_key"]) else Pair("album_id=?", album["id"])
        val folder = libraries.real(album.str("folder"), libs)
        if (folder == null) {
            return null
        }
        var img = art.findFolderImage(folder)
        if (img != null) {
            return img
        }
        // disc subfolders (CD1/...) may hold the image instead of the album folder: the first disc that has one, always the same
        val byDisc = "SELECT folder FROM tracks WHERE ${s(where)} GROUP BY folder ORDER BY MIN(album_disc), folder"
        for (sub in database.query(byDisc, arg).map { r -> r.str("folder") }) {
            val subDir = libraries.real(sub, libs)
            if (!eq(sub, album["folder"]) && subDir != null && art.findFolderImage(subDir).also { img = it } != null) {
                return img
            }
        }
        val rows = database.query("SELECT path FROM tracks WHERE ${s(where)} AND has_art=1 ORDER BY album_disc, track_no LIMIT 1", arg)
        return if (rows.isNotEmpty()) libraries.real(rows[0].str("path"), libs) else null
    }

    /** Write a cover where it belongs: albums, or set_discs for a disc inside a set. `src` None: only the cover. */
    fun _storeArt(album: Dict, digest: String, src: String? = null, mtime: Double = 0.0) {
        val (table, col, arg) = if ("disc_key" in album) Triple("set_discs", "disc_key", album["disc_key"]) else Triple("albums", "id", album["id"])
        val was: sqlite3.Row?
        database.lock().hold {
            val c = database.conn()
            // SQL is safe here: the table and column are the constants above
            was = c.execute("SELECT art_hash FROM ${s(table)} WHERE ${s(col)}=?", arg).fetchone()
            if (src == null) {
                c.execute("UPDATE ${s(table)} SET art_hash=? WHERE ${s(col)}=?", digest, arg)
            } else {
                c.execute("UPDATE ${s(table)} SET art_hash=?, art_src=?, art_src_mtime=? WHERE ${s(col)}=?", digest, src, mtime, arg)
            }
            c.commit()
        }
        if (was != null && !eq(was[0], digest)) {
            coverChanged()
        }
    }

    /** The cover of each set the owner made: the one picked for it, else its cover disc's, else its first disc's with one. */
    fun setCovers() {
        val chosen = covers.chosenDigests()
        val ofDisc: MutableMap<String, MutableList<Pair<String, String>>> = mutableMapOf()
        for (r in database.query("SELECT album_key, disc_key, art_hash FROM set_discs ORDER BY position")) {
            ofDisc.getOrPut(r.str("album_key")) { mutableListOf() }.add(Pair(r.str("disc_key"), r.str("art_hash")))
        }
        val wanted = database.query("SELECT id, cover FROM u.album_sets WHERE ungrouped = 0").associate { r -> albumsets.setKey(r.str("id")) to r["cover"] }
        for (a in database.query("SELECT id, key, art_hash FROM albums WHERE key IN (SELECT album_key FROM set_discs)")) {
            val discs = ofDisc.get(a.str("key"), mutableListOf())
            var digest = (discs.filter { (k, h) -> k == wanted[a["key"]] && h.isNotEmpty() }.map { (_, h) -> h }.firstOrNull() ?: "").ifEmpty {
                discs.filter { (_, h) -> h.isNotEmpty() }.map { (_, h) -> h }.firstOrNull() ?: "" }
            if (a.str("key") in chosen) {
                val (picked, auto) = chosen.getValue(a.str("key"))
                if (auto && digest.isNotEmpty()) {
                    covers.forgetAuto(a.str("key"))  // a disc has a cover now
                } else {
                    digest = picked
                }
            }
            if (!eq(digest, a["art_hash"])) {
                _storeArt(a, digest)
            }
        }
    }

    /** (Re)make thumbnails for albums whose art source is new or changed (only the albums with tracks in `folders`). */
    fun refreshArt(libs: List<libraries.Root>, progress: Boolean = true, folders: Set<String>? = null): Int {
        val columns = "folder, art_hash, art_src, art_src_mtime"
        var albums = database.query("SELECT id, key, $columns FROM albums WHERE key NOT IN (SELECT album_key FROM set_discs)")
        var inside = database.query("SELECT disc_key, disc_key AS key, $columns FROM set_discs")
        if (folders != null) {
            val ids = albumIdsIn(folders)
            albums = albums.filter { a -> a.long("id") in ids }.toMutableList()
            val rows = database.query("SELECT DISTINCT home_key, folder FROM tracks WHERE home_key IN (SELECT disc_key FROM set_discs)")
            val touched: Set<Any?> = rows.filter { r -> r.str("folder") in folders }.map { r -> r["home_key"] }.toMutableSet()
            inside = inside.filter { d -> d["disc_key"] in touched }.toMutableList()
        }
        val chosen = covers.chosenDigests()  // a cover picked by the owner wins over the files; an automatic pick does not
        val todo = mutableListOf<Triple<Dict, Path?, Double>>()
        for (a in albums + inside) {
            val src = _artSource(libs, a)
            if (a.str("key") in chosen) {
                val (digest, auto) = chosen.getValue(a.str("key"))
                if (!eq(a["art_hash"], digest)) {
                    _storeArt(a, digest)
                    a["art_hash"] = digest
                }
                if (!auto || src == null) {
                    continue
                }
                a["art_src"] = ""  // the files' picture is tried at each scan: the pick goes when it can be read
            }
            if (src == null) {
                if (truthy(a["art_hash"]) && _folderThere(a.str("folder"), libs)) {
                    todo.add(Triple(a, null, 0.0))
                }
                continue
            }
            val mtime: Double
            try {
                mtime = src.stat().stMtime
            } catch (e: OSError) {
                continue
            }
            val rel = libraries.virtualOf(src, libs)
            if (eq(a["art_src"], rel) && eq(a["art_src_mtime"], mtime)) {
                continue  // unchanged source; also covers sources ffmpeg could not decode (no retry until the file changes)
            }
            todo.add(Triple(a, src, mtime))
        }

        if (progress) {
            _set("total" to len(todo), "done" to 0)
        }

        data class Made(val a: Dict, val digest: String, val rel: String, val mtime: Double)

        fun work(item: Triple<Dict, Path?, Double>): Made {
            val (a, src, mtime) = item
            val digest = if (src != null) art.makeThumbnails(src) else ""
            return Made(a, digest, if (src != null) libraries.virtualOf(src, libs) ?: "" else "", mtime)
        }

        var updated = 0
        with_(ThreadPoolExecutor(maxWorkers = maxOf(1, config.SCAN_WORKERS))) { pool ->
            for ((n_, x_) in pool.map(::work, todo).withIndex()) {
                val i = n_ + 1
                val (a, digest, rel, mtime) = x_
                val picked: Dict?
                val shown: String
                database.lock().hold {
                    if (digest.isNotEmpty()) {
                        covers.forgetAuto(a.str("key"))  // first: broken off here, the next scan does it again
                    }
                    picked = covers.chosen(a.str("key"))  // the owner's, perhaps while the pictures were made
                    shown = if (!picked.isNullOrEmpty()) picked!!.str("digest") else digest
                    _storeArt(a, shown, rel, mtime)
                }
                updated += if (picked.isNullOrEmpty() || !eq(shown, a["art_hash"])) 1 else 0  // a pick that stayed is no news for open pages
                if (progress) {
                    _set("done" to i)
                }
            }
        }
        setCovers()
        if (updated != 0) {
            albumsets.forget()  // what it shows of the albums has their covers
        }
        return updated
    }

    /** Art of one album from its files, now (after its chosen cover is forgotten). Returns the art hash or ''. */
    fun refreshAlbumArt(albumId: Long): String {
        val libs = libraries.roots()
        val rows = database.query("SELECT id, folder, key IN (SELECT album_key FROM set_discs) AS is_set FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty()) {
            return ""
        }
        if (truthy(rows[0]["is_set"])) {  // a set has no files of its own: its discs' cover
            setCovers()
            return database.query("SELECT art_hash FROM albums WHERE id = ?", albumId)[0].str("art_hash")
        }
        val src = _artSource(libs, rows[0])
        val digest = if (src != null) art.makeThumbnails(src) else ""
        var mtime: Double
        try {
            mtime = if (src != null) src.stat().stMtime else 0.0
        } catch (e: OSError) {
            mtime = 0.0
        }
        _storeArt(rows[0], digest, if (src != null) libraries.virtualOf(src, libs) ?: "" else "", mtime)
        return digest
    }

    /** Ask the background thread for a scan now (no-op if one is running). */
    fun requestScan() {
        _trigger.set()
    }

    // ── new music while it is being copied ──

    val HOLD_MOST = 3600.0  // s: how long the known files of a folder wait for one that is still being written, or cannot be read
    val FILE_QUIET = 10.0  // a file written less than this long ago is still being copied
    val FOLDER_QUIET = 30.0  // a folder where nothing arrived for this long: its copy is over, the album complete
    val SCAN_RETRY = 60.0  // a full scan that failed (no music folder) is tried again after this long
    val RECHECK_SECONDS = 10.0  // a folder still arriving is looked at this often (longer when a look is slow)
    val CHECK_CHOICES = listOf(0, 1, 5, 15, 60)  // minutes between folder checks offered in Settings (0: off)

    val _watchLock = threading.Lock()
    var _held: MutableMap<String, Double> = mutableMapOf()  // a folder with such files -> since when its others wait for them
    var _seen: MutableMap<String, Pair<Double, Long>> = mutableMapOf()  // a new or changed file not read yet -> its (mtime, size) at the last look
    var _lost: MutableMap<String, Double> = mutableMapOf()  // a file that could not be read, though the fault is not in it -> since when
    var _arriving: MutableMap<String, Double> = mutableMapOf()  // a folder new music is coming into -> when something last arrived
    var _dirs: MutableMap<String, Double> = mutableMapOf()  // every folder (virtual, "." for the primary one) -> its date at the last look
    @Volatile var _lastArriving: Set<Long> = setOf()

    /** A folder of root `r` (relative, "." for the root) as tracks.folder writes it. */
    fun _virtualDir(r: libraries.Root, rel: String): String {
        if (rel in listOf("", ".")) {
            return r.prefix.rstrip("/").ifEmpty { "." }
        }
        return r.virtual(rel)
    }

    fun _join(folder: String, name: String): String {
        if (folder == "." && name.startsWith("@")) {
            return "@/$name"  // of the primary folder (libraries.Root.virtual)
        }
        return if (folder == ".") name else "$folder/$name"
    }

    fun _rootOf(folder: String, libs: List<libraries.Root>): libraries.Root? {
        val parts = libraries.split(if (folder != ".") folder else "", libs)
        return if (parts != null) parts.first else null
    }

    /** A music folder that answers and has something in it (an empty one is a mount point without its share). */
    fun _holdsSomething(root: Path): Boolean {
        try {
            return with_(os.scandir(root)) { it ->
                it.any { e -> e.name !in config.SKIP_DIRS && !libraries.hidden(e.name) }
            }!!
        } catch (e: OSError) {
            return false
        }
    }

    fun _queuedIds(): Set<Long> {
        return player.queuedIds().map { it.toLong() }.toMutableSet()
    }

    /** It can be looked into now: a share that is away says nothing about what is in it. */
    fun _folderThere(folder: String, libs: List<libraries.Root>): Boolean {
        val place = libraries.real(folder, libs)
        return place != null && _holdsSomething(place)
    }

    val MANY_TRACKS = 50; val MANY_SHARE = 0.1  // more tracks than this, and than this part of the library, gone at once: not believed at once
    @Volatile var _doubt: Dict = dictOf()  // the tracks a full scan found gone, and when: {"paths", "at"}

    /** (the tracks that leave the library, how many wait). A large part of the library gone at once is more often a share
     * going away than files deleted: two full scans, SCAN_RETRY apart, must agree. The folder check leaves it to them. */
    fun _sureGone(removed: List<String>, quiet: Boolean): Pair<List<String>, Int> {
        if (len(removed) <= MANY_TRACKS || len(removed) <= MANY_SHARE * database.counts().int("tracks")) {
            if (!quiet) {
                _doubt = dictOf()
            }
            return Pair(removed, 0)
        }
        if (quiet) {
            requestScan()
            return Pair(listOf(), len(removed))
        }
        val now = time.time()
        if (_doubt.isNotEmpty() && now - _doubt.num("at") >= SCAN_RETRY * 0.9) {
            val sure = removed.filter { p -> p in _doubt["paths"] as Set<*> }
            _doubt = dictOf()
            return Pair(sure, len(removed) - len(sure))
        }
        if (_doubt.isEmpty()) {
            _doubt = dictOf("paths" to removed.toMutableSet(), "at" to now)
        }
        return Pair(listOf(), len(removed))
    }

    val CUE_TRIES = 3  // a track that seems damaged is not read at every scan for a cue sheet that came
    val _cueTries: Counter<Pair<String, String>> = Counter()  // (track, the sheets it was read again for): how often, since the start

    /** The folder's cue sheets, as each of its tracks remembers them: names, dates and sizes. */
    fun _noteCue(cues: MutableMap<String, String>?, folder: String, name: String, path: Path) {
        if (cues == null || !libraries.readable(name)) {
            return
        }
        suppress<OSError> {  // gone, or not to be read now: as if there were none
            val st = path.stat()
            if (stat.S_ISREG(st.stMode)) {
                val sheets = (json.loads(cues.get(folder, "[]")) as List<*>).map { it as List<*> } + listOf(listOf(name, st.stMtime, st.stSize))
                cues[folder] = json.dumps(sheets.sortedWith(compareBy<List<*>>({ it[0] as String }, { float(it[1]) }, { long(it[2]) })))
            }
        }
    }

    /** Of these tracks, read with other cue sheets than those in their folder now, or with none, the ones to be read again. With none before,
     * only those the sheets know more about: a library full of them is not read anew. A sheet that cannot be read, or has no names, changes nothing. */
    fun _otherCue(libs: List<libraries.Root>, rows: List<Dict>, cues: Map<String, String>, cueCache: MutableMap<Path, Pair<CueSheets, Boolean>>): List<String> {
        if (rows.isEmpty()) {
            return listOf()
        }
        val marks = ", ".join(listOf("title", "artist", "album", "album_artist", "year"))
        val names: Map<String, Dict> = if (rows.any { r -> !truthy(r["cue"]) }) database.query("SELECT path, $marks FROM tracks WHERE cue = ''"
            ).associate { r -> r.str("path") to r } else mapOf()
        val again = mutableListOf<String>(); val known = mutableListOf<Pair<String, String>>()
        for (r in rows) {
            val path = libraries.real(r.str("path"), libs)
            if (path == null) {
                continue
            }
            if (path.parent !in cueCache) {
                cueCache[path.parent] = _readCue(path.parent)
            }
            val (cue, whole) = cueCache.getValue(path.parent)
            if (!whole || _cueTries[Pair(r.str("path"), cues.getValue(r.str("folder")))] >= CUE_TRIES) {
                continue
            }
            if (truthy(r["cue"]) || r.str("path") in names && tags.cueKnowsMore(path, names.getValue(r.str("path")), cue)) {
                if (!os.access(path, os.R_OK)) {
                    continue  // no try: later, when it can be opened
                }
                again.add(r.str("path"))
                _cueTries[Pair(r.str("path"), cues.getValue(r.str("folder")))] += 1
            } else {
                known.add(Pair(cues.getValue(r.str("folder")), r.str("path")))
            }
        }
        if (known.isNotEmpty()) {
            database.lock().hold {
                val c = database.conn()
                c.executemany("UPDATE tracks SET cue = ? WHERE path = ?", known)
                c.commit()
            }
        }
        return again
    }

    /** The audio files directly in each folder (a folder gone: none). A folder of an unmounted music folder is skipped;
     * one that cannot be read, though nothing says it is gone, goes to `unread`. */
    fun _listFolders(
        libs: List<libraries.Root>, missing: List<libraries.Root>, folders: Set<String>, unread: MutableSet<String>, cues: MutableMap<String, String>? = null,
        words: lyrics.Found? = null,  // not in Python
    ): MutableMap<String, Pair<Double, Long>> {
        val found: MutableMap<String, Pair<Double, Long>> = mutableMapOf()
        for (vf in folders) {
            val r = _rootOf(vf, libs)
            if (r == null || r in missing) {
                continue
            }
            val real = libraries.real(vf, libs)
            try {
                with_(os.scandir(real ?: ".")) { it ->
                    for (e in it) {
                        if (tags.isCue(e.name)) {
                            _noteCue(cues, vf, e.name, Path(e.path))
                        }
                        if (words != null && Path(e.name).suffix.lower() in lyrics.KINDS && !libraries.hidden(e.name) && libraries.readable(e.name)) {
                            try {
                                if (e.isFile()) {
                                    words.see(_join(vf, e.name))
                                }
                            } catch (err: OSError) {
                                words.unsure.add(vf)
                            }
                        }
                        if (libraries.hidden(e.name) || Path(e.name).suffix.lower() !in config.AUDIO_EXTENSIONS || !e.isFile()) {
                            continue
                        }
                        if (!libraries.readable(e.name)) {
                            continue
                        }
                        val st = try {
                            e.stat()
                        } catch (err: OSError) {
                            if (!_isGone(err)) {
                                unread.add(_join(vf, e.name))
                            }
                            continue
                        }
                        found[_join(vf, e.name)] = Pair(st.stMtime, st.stSize)
                    }
                }
            } catch (err: OSError) {
                if (!_isGone(err)) {
                    unread.add(vf)
                }
                continue  // gone: its tracks leave
            }
        }
        return found
    }

    /** The files that could not be read for less than HOLD_MOST: those are tried by each folder check, and their folders wait for them.
     * One that nobody may read is left to the full scans after that. `over`: what became of one that could not be read before. */
    fun _stillLost(lost: Set<String>, over: (String) -> Boolean): Set<String> {
        val now = time.time()
        _watchLock.hold {
            for (p in _lost.keys.filter { p -> over(p) }) {
                _lost.pop(p)
            }
            for (p in lost) {
                _lost.getOrPut(p) { now }
            }
            return _lost.filter { (_, since) -> now - since < HOLD_MOST }.map { (p, _) -> p }.toMutableSet()
        }
    }

    /** The next folder check looks once more at what this look could not read, though the folders' dates stay the same. */
    fun _lookAgain(unread: Set<String>, lost: Set<String>, away: Set<String>) {
        val folders = unread or (unread or lost).map { p -> Path(p).parent.asPosix() }.toMutableSet() or away
        _watchLock.hold {
            _dirs.putAll((folders and _dirs.keys).associateWith { -1.0 })
        }
    }

    /** The new or changed files whose copy is done; the others wait, their folders marked arriving. `folders`: the
     * folders this look covered (None: all of them). */
    fun _settle(changed: List<String>, found: Map<String, Pair<Double, Long>>, removed: List<String>, folders: Set<String>?): List<String> {
        val now = time.time()
        val ready: MutableList<String> = mutableListOf()
        _watchLock.hold {
            val news = changed.toMutableSet()
            for (p in _seen.keys.filter { p -> p !in news && (folders == null || Path(p).parent.asPosix() in folders) }) {
                _seen.pop(p)  // gone before it was read, or again just what the library knows (written over with itself, its date kept)
            }
            for (p in changed) {
                val sig = found.getValue(p)
                val prev = _seen[p]
                val folder = Path(p).parent.asPosix()
                val age = now - sig.first
                // a date in the future (a wrong clock) says nothing: such a file is done once a look finds it unchanged
                if (age < FILE_QUIET && !(age < 0 && prev == sig) || prev != null && prev != sig) {
                    _seen[p] = sig  // still being written (or it changed since the last look)
                    _arriving[folder] = now
                    continue
                }
                _seen.pop(p, null)
                if (prev != null) {
                    _arriving[folder] = now  // it was being copied: its folder is still arriving
                }
                ready.add(p)
            }
            for (p in removed) {
                val folder = Path(p).parent.asPosix()
                if (folder in _arriving) {
                    _arriving[folder] = now
                }
            }
        }
        return ready
    }

    /** Folders with a file whose copy is not done. Not for longer than HOLD_MOST: a recording that never ends does not hold up the rest. */
    fun _unreadFolders(): Set<String> {
        val now = time.time()
        _watchLock.hold {
            val folders = _seen.keys.map { p -> Path(p).parent.asPosix() }.toMutableSet()
            for (f in _held.keys.filter { f -> f !in folders }) {
                _held.pop(f)
            }
            return folders.filter { f -> now - _held.getOrPut(f) { now } < HOLD_MOST }.toMutableSet()
        }
    }

    fun arrivingFolders(): MutableSet<String> {
        _watchLock.hold {
            return _arriving.keys.toMutableSet() or _seen.keys.map { p -> Path(p).parent.asPosix() }.toMutableSet()
        }
    }

    /** Albums with tracks in these folders (or whose folder it is). */
    fun albumIdsIn(folders: Set<String>): Set<Long> {
        if (folders.isEmpty()) {
            return mutableSetOf()
        }
        val fl = folders.sorted()
        val marks = ",".join(List(len(fl)) { "?" })
        // SQL is safe: placeholders only
        val rows = database.query("SELECT DISTINCT album_id FROM tracks WHERE folder IN ($marks) UNION SELECT id FROM albums WHERE folder IN ($marks)",
            *fl.toTypedArray(), *fl.toTypedArray())
        return rows.filter { r -> r["album_id"] != null }.map { r -> r.long("album_id") }.toMutableSet()
    }

    /** Albums still being copied: shown as arriving, left alone by the album info, loudness and duplicate checks. */
    fun arrivingAlbumIds(): Set<Long> {
        return albumIdsIn(arrivingFolders())
    }

    /** Folders where nothing arrived for FOLDER_QUIET and nothing waits: their copy is over. */
    fun _finished(now: Double): List<String> {
        val done: List<String>
        _watchLock.hold {
            val waiting = _seen.keys.map { p -> Path(p).parent.asPosix() }.toMutableSet()
            done = _arriving.filter { (f, t) -> now - t >= FOLDER_QUIET && f !in waiting }.map { (f, _) -> f }
            for (f in done) {
                _arriving.pop(f)
            }
        }
        return done
    }

    fun _isMusicDir(e: DirEntry): Boolean {
        return e.isDir(followSymlinks = false) && e.name !in config.SKIP_DIRS && !libraries.hidden(e.name) && libraries.readable(e.name)
    }

    /** Every folder's date (folders only: no file is looked at), as the full scan records them. */
    fun _folderDates(libs: List<libraries.Root>): Map<String, Double> {
        val out: MutableMap<String, Double> = mutableMapOf()
        for (r in libs) {
            if (!r.path.isDir()) {
                continue
            }
            val stack = mutableListOf(r.path)
            while (stack.isNotEmpty()) {
                val d = stack.removeAt(stack.size - 1)
                try {
                    out[_virtualDir(r, d.relativeTo(r.path).asPosix())] = d.stat().stMtime
                    with_(os.scandir(d)) { it ->
                        for (e in it) if (_isMusicDir(e)) stack.add(Path(e.path))
                    }
                } catch (e: OSError) {
                    continue
                }
            }
        }
        return out
    }

    /** The folder check: folders new, gone, or with another date (a file added, removed or renamed in them). */
    fun _changedFolders(libs: List<libraries.Root>): Set<String> {
        val nowDates = _folderDates(libs)
        val before: Map<String, Double>
        _watchLock.hold {
            before = _dirs.toMutableMap()
            _dirs.clear()
            _dirs.putAll(nowDates)
        }
        if (before.isEmpty()) {
            return mutableSetOf()  // no earlier look to compare with (the full scan at startup records one)
        }
        val unavailable = libs.filter { r -> !r.path.isDir() }.map { r -> _virtualDir(r, ".") }.toMutableSet()
        val gone = before.keys.filter { f -> f !in nowDates && !unavailable.any { u -> f == u || f.startsWith("$u/") } }.toMutableSet()
        return nowDates.filter { (f, m) -> before[f] != m }.map { (f, _) -> f }.toMutableSet() or gone
    }

    /** The folders to look at again while music arrives: the arriving ones, and folders new beside or under them
     * (the next disc, the next album of a copy of several). */
    fun _aroundArrivals(libs: List<libraries.Root>): MutableSet<String> {
        val folders = arrivingFolders()
        val look = folders.toMutableSet()
        val parents = folders.map { f -> if ("/" !in f && (f == "." || f.startsWith("@"))) f else f.rpartition("/").first.ifEmpty { "." } }.toMutableSet()
        val known: Set<String>
        _watchLock.hold {
            known = _dirs.keys.toMutableSet()
        }
        for (f in folders or parents) {
            val r = _rootOf(f, libs)
            val real = if (r != null) libraries.real(f, libs) else null
            if (real == null) {
                continue
            }
            val subs: List<Path>
            try {
                subs = os.scandir(real).filter { e -> _isMusicDir(e) }.map { e -> Path(e.path) }
            } catch (e: OSError) {
                continue
            }
            for (sub in subs) {
                val v = _virtualDir(r!!, sub.relativeTo(r.path).asPosix())
                if (v in known) {
                    continue
                }
                for (d in (listOf(
                    sub) +

                        sub.rglob("*").filter { p ->
                        p.isDir() && !p.relativeTo(sub).parts.any { x -> x in config.SKIP_DIRS || libraries.hidden(x) || !libraries.readable(x) } })) {
                    val vd = _virtualDir(r!!, d.relativeTo(r.path).asPosix())
                    look.add(vd)
                    val date: Double
                    try {
                        date = d.stat().stMtime  // before the lock: a share that hangs would hold up who asks what arrives
                    } catch (e: OSError) {
                        continue
                    }
                    _watchLock.hold {
                        _dirs[vd] = date
                    }
                }
            }
        }
        return look
    }

    /** Minutes between folder checks: Settings, else SCAN_CHECK_MIN (0: off). */
    fun checkMinutes(): Int {
        val v = renderers.loadSettings()["scan_check_min"]
        return if ((v is Int || v is Boolean) && int(v) in CHECK_CHOICES) int(v) else config.SCAN_CHECK_MIN
    }

    /** From Settings; the background loop takes it at its next wake (30 s at most). */
    fun setCheckMinutes(minutes: Int): Int {
        if (minutes !in CHECK_CHOICES) {
            throw ValueError("minutes must be one of ${", ".join(CHECK_CHOICES.map { str(it) })}")
        }
        renderers.saveSettings("scan_check_min" to minutes)
        return minutes
    }

    /** Albums that started or finished arriving: the browser reloads its album list (the mark), as after a regroup. */
    fun _arrivalsChanged() {
        val now = arrivingAlbumIds().toSet()
        if (now != _lastArriving) {
            _lastArriving = now
            albumsChanged()
        }
    }

    /** A copy is over: the slow work for its album (album info now; loudness and duplicates skip arriving albums). */
    fun _albumsComplete() {
        metadata.requestPass()
        loudness.wake()
    }

    /** One look of the background loop: the folders arriving (and, when `check`, every folder's date); returns how
     * long it took. */
    fun watchStep(libs: List<libraries.Root>, check: Boolean): Double {
        val began = time.time()
        val folders = _aroundArrivals(libs)
        if (check) {
            folders.addAll(_changedFolders(libs))
            _watchLock.hold {
                folders.addAll(_triedAgain().map { p -> Path(p).parent.asPosix() }.filter { f -> f in _dirs }.toMutableSet())
            }
        }
        var complete = 0
        if (folders.isNotEmpty()) {
            val changes: Dict
            try {
                changes = scan(settle = true, folders = folders)
            } catch (e: Throwable) {
                _watchLock.hold {
                    _dirs.putAll(folders.associateWith { -1.0 })  // not read: the next check finds them changed again
                }
                throw e
            }
            if (truthy(changes["probed"]) || truthy(changes["removed"])) {
                print("  new music: ${s(changes)}")
            }
            complete = changes.int("complete", 0)
        }
        if (_finished(time.time()).isNotEmpty() || complete != 0) {  // a copy over, seen arriving or found already done
            _albumsComplete()
        }
        _arrivalsChanged()
        return time.time() - began
    }

    /** Scan at startup, then every interval (and whenever request_scan() is called); between scans, the folder check
     * every few minutes, and the folders new music is arriving in every RECHECK_SECONDS. */
    fun startBackground(intervalMin: Int? = null) {
        val interval = (if (intervalMin == null) config.SCAN_INTERVAL_MIN else intervalMin) * 60

        fun loop() {
            var nextFull = 0.0
            var lastCheck = time.time()
            var checkTook = 0.0
            var nextLook = 0.0
            var failed = ""
            while (true) {
                var now = time.time()
                if (_trigger.isSet() || now >= nextFull) {
                    _trigger.clear()
                    var wait: Double = if (interval != 0) interval.toDouble() else float("inf")
                    try {
                        val changes = scan(settle = true)
                        print("  library scan: ${s(changes)}")
                        failed = ""
                        if (truthy(changes["unsure"])) {
                            wait = minOf(wait, SCAN_RETRY)
                        }
                    } catch (e: Throwable) { if (e is BaseException) throw e
                        if (str(e) != failed) {  // said once, not at every try
                            failed = str(e)
                            print("  library scan failed, tried again every ${f(SCAN_RETRY, ".0f")} s: ${s(e)}")
                        }
                        wait = minOf(wait, SCAN_RETRY)  // the music folder is not mounted yet: soon after it is
                    }
                    now = time.time()
                    nextFull = now + wait
                    lastCheck = now
                    nextLook = now + RECHECK_SECONDS
                    _arrivalsChanged()
                    continue
                }
                val minutes = checkMinutes()
                val nextCheck = lastCheck + maxOf((minutes * 60).toDouble(), checkTook * 5)  // a slow look (a network share) waits longer
                val check = minutes != 0 && now >= nextCheck
                if (check || arrivingFolders().isNotEmpty() && now >= nextLook) {
                    var took: Double
                    try {
                        took = watchStep(libraries.roots(), check)
                    } catch (e: Throwable) { if (e is BaseException) throw e
                        print("  new music check failed: ${s(e)}")
                        took = 0.0
                    }
                    now = time.time()
                    if (check) {
                        lastCheck = now; checkTook = took
                    }
                    nextLook = now + maxOf(RECHECK_SECONDS, 5 * took)
                    continue
                }
                val waits = mutableListOf(nextFull - now, 30.0)  // 30 s at most: a period changed in Settings applies soon
                if (minutes != 0) {
                    waits.add(nextCheck - now)
                }
                if (arrivingFolders().isNotEmpty()) {
                    waits.add(nextLook - now)
                }
                _trigger.wait(timeout = maxOf(0.5, waits.min()))
            }
        }

        threading.Thread(target = { loop() }, name = "scanner", daemon = true).start()
    }
}
