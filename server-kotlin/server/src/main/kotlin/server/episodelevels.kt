package server

import base.*

/**
 * wax-player: the sound levels of episodes, for the VU meters, as they are kept
 * server/episodewave.py measures them in the file it fetched for the outline. They are what server/meters.py makes of a track: 4 bytes a frame,
 * meters.RATE frames a second.
 *
 * One file each in data/episode-meters, packed, named by the hash under which the outline is kept and the size of the file it was made from:
 * another file can have other advertising in it. An empty one says that there are none to be had, so that nobody downloads the episode again for
 * them. LIMIT bytes in all, then those go that were not asked for the longest. In no backup. */
object episodelevels {
    var LONGEST = 6 * 3600  // seconds of an episode that gets levels
    var MOST = LONGEST * meters.RATE * 4  // bytes of them
    val LIMIT = 50_000_000L  // bytes on the disk
    val LEAST = 4096L  // what a file takes at least, an empty one too

    fun folder(): Path {
        return config.DATA_DIR / "episode-meters"
    }

    fun _path(key: String, size: Long): Path {
        return folder() / "$key-$size"
    }

    /** Whether there are levels. False: none to be had, None: nobody has looked yet. */
    fun known(key: String, size: Long): Boolean? {
        try {
            return _path(key, size).stat().stSize > 0
        } catch (e: OSError) {
            return null
        }
    }

    /** `levels` empty: there are none to be had. Those of another file of this episode go. */
    fun keep(key: String, size: Long, levels: ByteArray) {
        val where = folder()
        where.mkdir(mode = "700".toInt(8), parents = true, existOk = true)
        val (fd, name) = tempfile.mkstemp(prefix = ".", dir = where)  // for the server's user only
        try {
            with_(os.fdopen(fd, "wb")) { out ->
                out.write(if (levels.isNotEmpty()) zlib.compress(levels) else b(""))
            }
            os.replace(name, _path(key, size))
        } catch (e: Throwable) {
            suppress<OSError> {
                os.unlink(name)
            }
            throw e
        }
        for (old in where.glob("$key-*")) {
            if (old != _path(key, size)) {
                _gone(old)
            }
        }
        prune()
    }

    /** As meters.get gives a track's. */
    fun get(key: String, size: Long, duration: Double): Dict? {
        val path = _path(key, size)
        val levels: ByteArray
        try {
            val packed = path.readBytes()
            levels = if (packed.isNotEmpty()) zlib.decompressobj().decompress(packed, MOST + 1) else b("")
        } catch (e: Exception) { if (e !is OSError && e !is zlib.error) throw e
            return null
        }
        if (levels.isEmpty() || len(levels) > MOST || len(levels).mod(4) != 0) {
            return null
        }
        suppress<OSError> {
            os.utime(path)  // used now
        }
        return dictOf("rate" to meters.RATE, "duration" to duration, "frames" to len(levels).floorDiv(4), "levels" to base64.b64encode(levels).decode())
    }

    fun prune(limit: Long? = null) {
        val limit = if (limit == null) LIMIT else limit
        val files = mutableListOf<Triple<Double, Long, Path>>()
        for (f in _files()) {
            suppress<OSError> {
                val st = f.stat()
                files.add(Triple(st.stMtime, maxOf(LEAST, st.stSize), f))
            }
        }
        var total = files.sumOf { (_, size, _) -> size }
        if (total <= limit) {
            return
        }
        for ((_, size, f) in files.sortedBy { x -> x.first }) {
            if (total <= limit * 0.8) {
                break
            }
            _gone(f)
            total -= size
        }
    }

    /** Those of episodes that are not here any more go. */
    fun tidy(named: Set<String>) {
        for (f in _files()) {
            if (f.name.partition("-").first !in named) {
                _gone(f)
            }
        }
    }

    /** At the start: what a stop has left half written goes. */
    fun clean() {
        folder().mkdir(mode = "700".toInt(8), parents = true, existOk = true)
        for (f in folder().glob(".*")) {
            _gone(f)
        }
    }

    fun _files(): List<Path> {
        return if (folder().isDir()) folder().glob("*").filter { f -> !f.name.startsWith(".") } else listOf()
    }

    fun _gone(f: Path) {
        suppress<OSError> {
            f.unlink()
        }
    }
}
