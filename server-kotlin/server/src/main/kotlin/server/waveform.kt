package server

import base.*

/**
 * wax-player: track waveform (SoundCloud style seek bar)
 * ffmpeg measures the loudness (RMS) of POINTS equal slices of the track once, in decibels, scaled to the loudest slice.
 * The UI draws them as the seek bar: the whole track at a glance, the played part in the accent color.
 *
 * Served at /api/tracks/<id>/waveform as JSON: {"duration": seconds, "points": [0..255, ...]} (normalized per track).
 * Cached in data/waveform/, keyed by the file's path, size and mtime; the least recently used are pruned past CACHE_MB.
 * Made when it is asked for, for the next track in the queue (`prefetch`), and for a track whose file a client fetches (`soon`). */
object waveform {
    val POINTS = 1000
    val RATE = media.OUTLINE_RATE
    val CACHE_MB = int(os.environ.get("WAVEFORM_CACHE_MB", 100))

    val _compute = threading.Semaphore(2)  // at most two ffmpeg runs at a time (scans also use ffmpeg)
    val _away = threading.Semaphore(1)  // of them for a request from outside (server/access.py)
    val _locks: MutableMap<String, threading.Lock> = mutableMapOf()
    val _locksGuard = threading.Lock()

    fun cacheDir(): Path {
        return config.DATA_DIR / "waveform"
    }

    fun _key(path: Path): String? {
        return fileKey(path, "$POINTS")
    }

    /** Cache file name for a music file: changes when the file does (path, size, mtime) or the format (salt). */
    fun fileKey(path: Path, salt: String): String? {
        var path = path
        val st: stat_result
        try {
            path = path.resolve()  // one cache file per file, however it is reached
            st = path.stat()
        } catch (e: OSError) {
            return null
        }
        val sig = "${s(path)}|${s(st.stSize)}|${s(st.stMtime)}|$salt".encode()
        return hashlib.sha1(sig, usedforsecurity = false).hexdigest().cut(0, 24)  // a file name, not a security hash
    }

    val RANGE_DB = 36.0  // loudness shown, below the loudest slice of the track

    /** RMS levels in dB -> 0..255 bars, relative to the loudest slice (36 dB range), padded to `points`. `least`: the loudest counts as this at least. */
    fun levels(rmsDb: List<Double>, points: Int = POINTS, least: Double = -math.inf): List<Int> {
        var rmsDb = rmsDb
        rmsDb = (rmsDb + List(maxOf(0, points)) { -math.inf }).cut(0, points)
        var top = rmsDb.reduceOrNull { a, b -> if (b > a) b else a } ?: throw ValueError("max() arg is an empty sequence")
        if (top == -math.inf) {
            return List(points) { 0 }
        }
        top = maxOf(top, least)
        return rmsDb.map { v -> if (v != -math.inf) round(maxOf(0.0, minOf(255.0, (v - (top - RANGE_DB)) / RANGE_DB * 255))).toInt() else 0 }
    }

    /** The loudness of POINTS equal slices as the waveform, or None if it cannot be had. */
    fun compute(path: Path, duration: Double): Dict? {
        val rms = if (duration > 0.0) media.outline(path, duration, POINTS) else listOf<Double>()
        return if (rms.isNotEmpty()) dictOf("duration" to duration, "points" to levels(rms)) else null
    }

    /** Cached waveform of a track, computed on first use (well under a second per track). */
    fun get(path: Path, duration: Double, outside: Boolean = false): Dict? {
        return cached(cacheDir(), _key(path), { compute(path, duration) }, ::prune, outside)
    }

    /** The JSON cached under `key` in `folder`, or make() it, store it and run after() (the pruning). Shared with meters, whose `turn` is
     * waited for before one of the two places is taken. */
    fun cached(folder: Path, key: String?, make: () -> Dict?, after: (() -> Unit)? = null, outside: Boolean = false, turn: threading.Semaphore? = null): Dict? {
        if (key.isNullOrEmpty()) {
            return null
        }
        val dest = folder / "${s(key)}.json"
        var lock = threading.Lock()
        _locksGuard.hold {
            lock = _locks.getOrPut("${s(folder)}/${s(key)}") { threading.Lock() }
        }
        var data: Dict? = null
        try {
            // the turn of the others comes first: home never waits for this track behind their queue. What is there already needs none
            val away = if (outside && !dest.exists()) _away else null
            away?.acquire()
            try { lock.hold {  // two requests for the same track compute it once
                try {
                    @Suppress("UNCHECKED_CAST")
                    val data = json.loads(dest.readText()) as Dict?
                    os.utime(dest)  // recently used: pruned last
                    return data
                } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
                    // nothing
                }
                turn?.acquire()
                try { _compute.hold {
                    data = make()
                } } finally { turn?.release() }
                if (data == null) {
                    return null
                }
                dest.parent.mkdir(parents = true, existOk = true)
                val tmp = dest.withName(".${dest.name}.${s(threading.getIdent())}.tmp")
                tmp.writeText(json.dumps(data, separators = Pair(",", ":")))
                tmp.replace(dest)
            } } finally { away?.release() }
        } finally {
            _locksGuard.hold {
                _locks.remove("${s(folder)}/${s(key)}")
            }
        }
        if (after != null) {
            after()
        }
        return data
    }

    /** Compute in the background (the next track in the queue), so the waveform is ready when it starts. */
    fun prefetch(path: Path?, duration: Double, outside: Boolean = false) {
        if (path == null || !config.WAVEFORM) {
            return
        }
        threading.Thread(target = { get(path, duration, outside) }, name = "waveform", daemon = true).start()
    }

    // ── tracks whose file a client fetches: a whole album at once, maybe. One after the other, so that they take one of the two places at most ──

    var MOST_SOON = 500  // tracks waiting, at home and from outside each: the outline of one more is made when it is asked for
    val _soon: MutableMap<String, Triple<Path, Double, Boolean>> = mutableMapOf()  // by key, in the order they came
    val _soonGuard = threading.Lock()
    @Volatile var _soonNow: String? = null  // the one being made; "" between two; None: nobody works
    val _cannot: MutableSet<String> = mutableSetOf()  // files that have no outline: not tried again with each request

    /** The outline of a track is asked for before long: it is made in the background, once however often this is called. Home's first. */
    fun soon(path: Path, duration: Double, outside: Boolean = false) {
        val key = if (config.WAVEFORM) _key(path) else null
        if (key.isNullOrEmpty() || (cacheDir() / "${s(key)}.json").exists()) {
            return
        }
        _soonGuard.hold {
            val there = _soon[key]
            if (key in _cannot || key == _soonNow || there != null && (outside || !there.third)) {
                return
            }
            if (there == null && _soon.values.count { w -> w.third == outside } >= MOST_SOON) {
                return
            }
            _soon[key] = Triple(path, duration, outside)  // one that waited for outside only is home's from now on
            if (_soonNow == null) {
                try {
                    threading.Thread(target = { _work() }, name = "waveforms", daemon = true).start()
                } catch (e: NoThread) {  // it is made when it is asked for
                    _soon.remove(key)
                    return
                }
                _soonNow = ""
            }
        }
    }

    fun _work() {
        var turn = false  // that of outside (`_away`): while others there have it, home's tracks that come go first
        while (true) {
            var key: String? = null
            var wait = false
            var path: Path? = null
            var duration = 0.0
            _soonGuard.hold {
                key = _soon.entries.firstOrNull { !it.value.third }?.key ?: _soon.keys.firstOrNull()
                if (key.isNullOrEmpty()) {
                    _soonNow = null
                    return
                }
                val outside = _soon[key]!!.third
                wait = outside && !turn
                _soonNow = if (wait) "" else key
                val (path_, duration_, _) = if (wait) _soon[key]!! else _soon.pop(key!!); path = path_; duration = duration_
            }
            if (wait) {
                turn = _away.acquire(timeout = 0.2)
                continue
            }
            try {
                if (get(path!!, duration) == null && _key(path!!) == key) {  // not a file that went or changed meanwhile
                    _soonGuard.hold {
                        if (len(_cannot) >= 1000) {
                            _cannot.clear()
                        }
                        _cannot.add(key!!)
                    }
                }
            } catch (e: Throwable) { if (e is BaseException) throw e
                print("  waveform: not made ahead: ${repr(e)}")
            }
            if (turn) {
                _away.release()
                turn = false
            }
        }
    }

    /** Delete the least recently used files once the cache is over its size limit; returns how many went. */
    fun prune(limitMb: Int? = null): Int {
        return pruneFolder(cacheDir(), if (limitMb == null) CACHE_MB else limitMb)
    }

    fun pruneFolder(folder: Path, limitMb: Int): Int {
        val limit = limitMb.toLong() * 1024 * 1024
        val files: List<Pair<Path, stat_result>>
        try {
            files = folder.glob("*.json").map { p -> Pair(p, p.stat()) }
        } catch (e: OSError) {
            return 0
        }
        var total = files.sumOf { (_, st) -> st.stSize }
        if (total <= limit) {
            return 0
        }
        var removed = 0
        for ((p, st) in files.sortedBy { f -> f.second.stMtime }) {
            if (total <= limit * 0.8) {
                break
            }
            try {
                p.unlink()
            } catch (e: OSError) {
                continue
            }
            total -= st.stSize
            removed += 1
        }
        return removed
    }
}
