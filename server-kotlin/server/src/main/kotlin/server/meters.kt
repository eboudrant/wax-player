package server

import base.*

/**
 * wax-player: sound levels of a track for the VU meters of the Now Playing screen
 * ffmpeg reads the track once (never converted) and measures each channel every 1/RATE second: RMS (what a VU meter shows)
 * and peak (the overload lamp). The page moves the needles from these levels, in step with the playing position, so it
 * works the same on any device: the Evo, another renderer or the browser itself.
 *
 * Served at /api/tracks/<id>/meters as JSON: {"rate": 20, "duration": seconds, "frames": n, "levels": base64}.
 * `levels` holds 4 bytes per frame: RMS left, RMS right, peak left, peak right, each (dBFS + 60) * 4 (0 is silence or
 * below -60 dBFS, 240 is 0 dBFS). A mono file gives the same levels on both sides.
 * Cached in data/meters/ like the waveform (keyed by the file's path, size and mtime), pruned past METERS_CACHE_MB. */
object meters {
    var RATE = media.FRAMES
    val FLOOR_DB = -60.0
    val CACHE_MB = int(os.environ.get("METERS_CACHE_MB", 100))
    val FORMAT = "1"  // bump when the format changes: cached files are then made again

    // one reading at a time at home: these are slow behind everything else, and must not take both places from an outline that somebody looks
    // at (waveform.py). Outside has a turn of its own already, so home never waits for it
    var _turn = threading.Semaphore(1)

    fun cacheDir(): Path {
        return config.DATA_DIR / "meters"
    }

    /** dBFS -> one byte: a quarter of a dB per step, from -60 dBFS (0) up to +3.75 (255). */
    fun encodeDb(db: Double): Int {
        if (!math.isfinite(db)) {  // silence, or what a broken file says
            return 0
        }
        return round(maxOf(0.0, minOf(255.0, (db - FLOOR_DB) * 4))).toInt()  // clamped first: what is huge fits in no Int
    }

    val graph = media::levelsGraph  // for who runs ffmpeg by itself (episodewave.py)

    /** What it prints then -> 4 bytes for each frame (RMS L, RMS R, peak L, peak R). */
    fun frames(lines: Iterable<String>): Sequence<ByteArray> {
        return media.levelsIn(lines).map { _four(it) }
    }

    fun _four(frame: List<Double>): ByteArray {
        return ByteArray(frame.size) { n -> encodeDb(frame[n]).toByte() }
    }

    /** The levels of each channel in windows of 1/RATE second, or None if they cannot be had. */
    fun compute(path: Path, duration: Double): Dict? {
        val levels = if (duration > 0.0) b("").join(media.levels(path).map { _four(it) }) else b("")
        if (levels.isEmpty()) {
            return null
        }
        return dictOf("rate" to RATE, "duration" to duration, "frames" to len(levels).floorDiv(4), "levels" to base64.b64encode(levels).decode())
    }

    /** Cached levels of a track, computed on first use (about a second for a 5 minute track). */
    fun get(path: Path, duration: Double, outside: Boolean = false): Dict? {
        return waveform.cached(cacheDir(), waveform.fileKey(path, "meters$FORMAT"), { compute(path, duration) }, ::prune, outside, if (outside) null else _turn)
    }

    fun prune(limitMb: Int? = null): Int {
        return waveform.pruneFolder(cacheDir(), if (limitMb == null) CACHE_MB else limitMb)
    }
}
