package server

import base.*

/**
 * wax-player: album loudness, for volume levelling (album gain, like ReplayGain)
 * Files are never changed: levelling turns the device's volume up or down between albums (server/player.py). This
 * module knows how loud each album is, in LUFS (EBU R128 integrated loudness):
 *   1. from ReplayGain album tags, when every track has the same one (ReplayGain 2.0: gain = -18 LUFS - loudness);
 *   2. otherwise measured with ffmpeg's ebur128 filter (the EBU R128 reference algorithm, as libebur128), track by track,
 *      the album's loudness being the duration-weighted energy mean of its tracks.
 * Kept in user.db (u.album_loudness, by album key): measuring a whole library is slow, a rescan must not lose it.
 * In a set the owner made (server/albumsets.py) each disc keeps its own loudness: the discs of a box can be 7 dB apart. A set made
 * one disc is one album: its loudness is worked out from those of the albums inside, nothing is measured again.
 *
 * Measured on demand (an album about to play goes first) and by a background pass at low priority, which only runs
 * while levelling is on for a device. One ffmpeg at a time. */
object loudness {
    val TARGET_LUFS = -14.0  // what levelling aims at (streaming services' level: most albums need only a few dB)
    val MAX_BOOST = 6.0  // a quiet album is raised this much at most (the device's max volume caps it too)
    val RG_REFERENCE = -18.0  // ReplayGain 2.0 reference loudness

    val LOUDNESS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_loudness (
    album_key   TEXT PRIMARY KEY,
    lufs        REAL,                     -- NULL: could not be measured (of an older version: measured again)
    source      TEXT NOT NULL,            -- tags / r128 / none
    tracks      INTEGER NOT NULL,         -- how many tracks it was measured on: a change measures it again
    measured_at REAL NOT NULL
);
"""

    var _notMeasured: MutableMap<String, Int> = sharedMap()  // album key -> its tracks: ffmpeg gave nothing (it failed, or silence). Tried again at the next start
    var _measureLock = threading.Lock()  // one ffmpeg at a time
    var _wanted: MutableList<String> = mutableListOf()  // keys of the albums to measure first (about to play)
    val _wantedLock = threading.Lock()
    var _trigger = threading.Event()
    var _state: Dict = sharedMap("running" to false, "done" to 0, "total" to 0, "current" to "")

    /** dB to turn the volume by for an album this loud: down for loud ones, up at most MAX_BOOST for quiet ones. */
    fun gainFor(lufs: Double?): Double? {
        if (lufs == null || !math.isfinite(lufs)) {
            return null
        }
        return round(minOf(MAX_BOOST, TARGET_LUFS - lufs), 1)
    }

    /** (loudness LUFS, duration s) per track -> the album's loudness: the energy mean weighted by duration. */
    fun albumLufs(trackValues: List<Pair<Double?, Double>>): Double? {
        val parts = trackValues.mapNotNull { (lufs, dur) -> if (lufs != null && math.isfinite(lufs) && dur > 0.0) Pair(lufs, dur) else null }
        if (parts.isEmpty()) {
            return null
        }
        val total = parts.sumOf { (_, d) -> d }
        return round(10 * math.log10(parts.sumOf { (lufs, d) -> d * pow(10, lufs / 10) } / total), 2)
    }

    val _GAIN = re.compile("""^\s*([+-]?\d+(?:\.\d+)?)\s*dB\s*$""", re.IGNORECASE)

    /** The ReplayGain album gain tag of a file, in dB (None if it has none). */
    fun tagAlbumGain(path: Path): Double? {
        val data = media.about(path)
        if (data.isNullOrEmpty()) {
            return null
        }
        val found = (data.dict("format", dictOf()).dictOrNull("tags") ?: dictOf()).entries.associate { (k, v) -> k.lower() to v }.toMutableMap()
        val m = _GAIN.match(str(found.get("replaygain_album_gain", "")))
        return if (m != null) float(m.group(1)) else null
    }

    /** A track's integrated loudness (LUFS); the file is only read. */
    fun measureTrack(path: Path): Double? {
        return media.loudness(path)
    }

    /** The tracks of an album, or of one disc of a set, by its own key. */
    fun _tracks(key: String): List<Dict> {
        val order = " ORDER BY t.disc_no, t.track_no"
        val rows = database.query("SELECT t.path, t.duration FROM tracks t WHERE t.home_key = ?$order", key)
        if (rows.isNotEmpty()) {
            return rows
        }
        // a library not regrouped yet since an update: by the album
        return database.query("SELECT t.path, t.duration FROM tracks t JOIN albums a ON a.id = t.album_id WHERE a.key = ?$order", key)
    }

    fun stored(albumKey: String, tracks: Int? = null): Dict? {
        val rows = database.query("SELECT lufs, source, tracks FROM u.album_loudness WHERE album_key = ?", albumKey)
        if (rows.isEmpty() || rows[0]["lufs"] == null || tracks != null && !eq(rows[0]["tracks"], tracks)) {
            return null
        }
        return rows[0]
    }

    fun _store(albumKey: String, lufs: Double?, source: String, tracks: Int) {
        with_(database.lock()) {
            val c = database.conn()
            c.execute(
                "INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, ?, ?, ?, ?)" +
                " ON CONFLICT(album_key) DO UPDATE SET lufs = excluded.lufs, source = excluded.source," +
                " tracks = excluded.tracks, measured_at = excluded.measured_at",
                albumKey, lufs, source, tracks, time.time(),
            )
            c.commit()
        }
    }

    /** Albums with other files now, as many as before: measured again. */
    fun forget(keys: Set<String>) {
        with_(database.lock()) {
            val c = database.conn()
            c.executemany("DELETE FROM u.album_loudness WHERE album_key = ?", keys.map { k -> listOf(k) })
            c.commit()
        }
        for (k in keys) {
            _notMeasured.pop(k, null)
        }
    }

    /** The albums of a set made one disc; [] for all others. */
    fun _inside(key: String): List<Dict> {
        return database.query("SELECT disc_key, duration, track_count FROM set_discs WHERE album_key = ? AND merged ORDER BY position", key)
    }

    fun _together(inside: List<Dict>, found: List<Dict?>): Dict? {
        val lufs = albumLufs(inside.zip(found).mapNotNull { (d, f) -> if (!f.isNullOrEmpty()) Pair(f.numOrNull("lufs"), d.num("duration")) else null })
        return if (lufs == null) null else dictOf("lufs" to lufs, "source" to "discs", "tracks" to inside.sumOf { d -> d.int("track_count") })
    }

    /** Loudness of an album: kept, from its tags, or measured now (slow: the whole album is decoded). */
    fun measureAlbum(key: String): Dict? {
        val inside = _inside(key)
        if (inside.isNotEmpty()) {
            return _together(inside, inside.map { d -> measureAlbum(d.str("disc_key")) })
        }
        val tracks = _tracks(key)
        if (tracks.isEmpty()) {
            return null
        }
        var have = stored(key, tracks.size)
        if (!have.isNullOrEmpty()) {
            return have
        }
        var lufs: Double? = null
        var source = ""
        _measureLock.hold {
            have = stored(key, tracks.size)  // measured while waiting
            if (!have.isNullOrEmpty()) {
                return have
            }
            val files = tracks.map { t -> Pair(libraries.resolve(t.str("path")), t.num("duration")) }
            if (files.isEmpty() || !files.all { (f, _) -> f != null }) {
                return null  // a folder not available (a share not mounted): measured when it is back, not marked "none"
            }
            val gains = files.filter { (f, _) -> f != null }.map { (f, _) -> tagAlbumGain(f!!) }.toMutableSet()
            if (gains.size == 1 && null !in gains) {
                lufs = round(RG_REFERENCE - gains.first()!!, 2); source = "tags"
            } else {
                _state["current"] = key
                lufs = albumLufs(files.map { (f, d) -> Pair(measureTrack(f!!), d) }); source = "r128"
                if (lufs == null) {
                    _notMeasured[key] = tracks.size
                    return null
                }
            }
            _store(key, lufs, source, tracks.size)
        }
        return dictOf("lufs" to lufs, "source" to source, "tracks" to tracks.size)
    }

    /** (dB to turn the volume by, status) without waiting: status is ready, measuring (asked for) or unknown. */
    fun albumGain(key: String): Pair<Double?, String> {
        val inside = _inside(key)
        if (inside.isNotEmpty()) {
            val found = inside.map { d -> stored(d.str("disc_key"), d.int("track_count")) }
            if (inside.zip(found).any { (d, f) -> f == null && _notMeasured[d.str("disc_key")] != d.int("track_count") }) {
                want(key)
                return Pair(null, "measuring")
            }
            val whole = _together(inside, found)
            return if (!whole.isNullOrEmpty()) Pair(gainFor(whole.numOrNull("lufs")), "ready") else Pair(null, "unknown")
        }
        val tracks = _tracks(key)
        if (tracks.isEmpty()) {
            return Pair(null, "unknown")
        }
        val have = stored(key, tracks.size)
        if (!have.isNullOrEmpty()) {
            return Pair(gainFor(have.numOrNull("lufs")), "ready")
        }
        if (_notMeasured[key] == tracks.size) {
            return Pair(null, "unknown")
        }
        want(key)
        return Pair(null, "measuring")
    }

    /** Measure this album before the others (it is about to play). */
    fun want(key: String) {
        _wantedLock.hold {
            if (key !in _wanted) {
                _wanted.add(key)
            }
        }
        _trigger.set()
    }

    /** Levelling was turned on: start the background pass now. */
    fun wake() {
        _trigger.set()
    }

    fun state(): Dict {
        return _state.toMutableMap()
    }

    fun _todo(): List<String> {
        val rows = database.query(
            "SELECT x.key, x.id, x.n FROM (SELECT ${database.HOME_KEY} AS key, a.id, a.added_at, COUNT(*) AS n" +
            " FROM tracks t JOIN albums a ON a.id = t.album_id GROUP BY 1) x" +
            " WHERE NOT EXISTS (SELECT 1 FROM u.album_loudness l WHERE l.album_key = x.key AND l.tracks = x.n AND l.lufs IS NOT NULL) ORDER BY x.added_at DESC",
        )

        val arriving = scanner.arrivingAlbumIds()  // still being copied: measured once complete (the scanner wakes this pass)
        return rows.filter { r -> r.long("id") !in arriving && _notMeasured[r.str("key")] != r.int("n") }.map { r -> r.str("key") }
    }

    /** Measure the albums asked for at once, and the rest of the library while `enabled()` (levelling is on for a
     * device), one album at a time. */
    fun startBackground(enabled: () -> Boolean) {
        fun loop() {
            while (true) {
                _trigger.wait(timeout = 600)
                _trigger.clear()
                while (true) {
                    var key: String? = null
                    _wantedLock.hold {
                        key = if (_wanted.isNotEmpty()) _wanted.removeAt(0) else null
                    }
                    if (key == null) {
                        break
                    }
                    try {
                        measureAlbum(key!!)
                    } catch (e: Throwable) { if (e is BaseException) throw e
                        print("  loudness of ${repr(key)} failed: ${s(e)}")
                    }
                }
                if (!enabled()) {
                    continue
                }
                val todo = _todo()
                _state.putAll(dictOf("running" to todo.isNotEmpty(), "done" to 0, "total" to todo.size))
                for ((i, key) in todo.withIndex().map { (n, k) -> Pair(n + 1, k) }) {
                    var urgent = false
                    _wantedLock.hold {
                        urgent = _wanted.isNotEmpty()
                    }
                    if (urgent || !enabled()) {
                        _trigger.set()  // an album to play first (or levelling turned off): back to the top
                        break
                    }
                    try {
                        measureAlbum(key)
                    } catch (e: Throwable) { if (e is BaseException) throw e
                        print("  loudness of ${repr(key)} failed: ${s(e)}")
                    }
                    _state["done"] = i
                }
                _state.putAll(dictOf("running" to false, "current" to ""))
            }
        }

        threading.Thread(target = { loop() }, name = "loudness", daemon = true).start()
    }
}
