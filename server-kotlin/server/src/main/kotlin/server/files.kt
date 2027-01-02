package server

import base.*

/** The music files for a client that plays or keeps them (GET /api/files/<track id>): each with a version, so that what a client has of
 * a file is never put together with a piece of another one.
 *
 * /media/ stays for the network players. Its answers do not change: a player may be particular about them, and a request just after a
 * seek may be answered from another place there (server/seektime.py), which would damage a file that is kept. */
object files {
    /** The end of what ffmpeg said about a file, for the log: without its name, which would tell what was played. */
    fun unnamed(said: ByteArray, source: Path): String {
        var words = said.decode(errors = "replace")
        for (name in listOf(str(source), source.name)) {
            words = words.replace(name, "the file")
        }
        return words.strip().cut(-300)
    }

    /** Of the size and the date, not of the path: a file that is moved keeps it. The same from library.db and from the file. */
    fun version(size: Long, mtime: Double): String {
        return "${f(size, "x")}-${f(long(round(mtime * 1000, 0)), "x")}"
    }

    /** Whether an If-Match names this file. A weak name is never good enough to put two pieces together. */
    fun names(header: String, tag: String): Boolean {
        return header.strip() == "*" || tag in header.split(",").map { t -> t.strip() }
    }

    /** Whether an If-None-Match names this file: who asks has it already. A weak name will do. */
    fun has(header: String, tag: String): Boolean {
        return header.strip() == "*" || tag in header.split(",").map { t -> t.strip().removePrefix("W/") }
    }

    /** First and last byte asked for; None: the whole file (nothing asked, or not understood: several pieces too). ValueError: not in it. */
    fun part(header: String, size: Long): Pair<Long, Long>? {
        val m = re.fullmatch("""bytes=(\d*)-(\d*)""", header.strip())
        if (m == null || (m[1].isNullOrEmpty() && m[2].isNullOrEmpty())) {
            return null
        }
        val start: Long; val end: Long
        val (first, last) = m.groups().map { it!!.toLongOrNull() ?: Long.MAX_VALUE }  // "", or more digits than a Long has
        if (m[1].isNullOrEmpty()) {  // the last bytes
            start = maxOf(0, size - last); end = size - 1
        } else {
            start = first; end = if (!m[2].isNullOrEmpty()) minOf(last, size - 1) else size - 1
            if (!m[2].isNullOrEmpty() && last < start) {
                return null  // not a range: as if nothing was asked
            }
        }
        if (start >= size || start > end) {
            throw ValueError("not in the file")
        }
        return Pair(start, end)
    }
}
