package server

import base.*

/** Not as Python, which makes `database.catalog` anew, and whole, for everybody who asks: with a large library each one takes some hundred MB, and after
 * a scan every client at home asks in the same seconds.
 *
 * It is made once, by the first who asks; the others wait for it. An album at a time goes into the packed answer, which alone is kept, until what it
 * is made from changes and somebody asks again. It says nothing of who asks: it is the same for every profile, at home and outside.
 * What is unpacked, and its name (ETag), are Python's to the byte. */
object catalog {
    /** `of`: what it is made from. `size`: of what is packed. */
    class Made(val of: List<Any?>, val etag: String, val packed: Pieces, val size: Long)

    val TRIES = 3  // while the library is grouped anew again and again

    val _making = threading.Lock()  // taken before the database's, never after
    @Volatile var _made: Made? = null

    /** Each grouping counts, also one that is told later, when its covers are made: what is kept is sent to those too who have none. */
    fun of(): List<Any?> = listOf(scanner.groupingCount(), scanner._regrouped, database.libraryId(), database.conn(), smaller.can())

    /** The one that is kept, when nothing has changed since. */
    fun kept(): Made? = _made?.takeIf { it.of == of() }

    fun get(): Made {
        _making.hold {
            val of = of()  // before it is read: a change meanwhile counts for the next time
            val before = _made
            if (before != null && before.of == of) {
                return before
            }
            val made = _make(of, before)
            _made = made
            return made
        }
    }

    /** While a first scan groups the albums again and again, `before` has to do: it is made from something else, so whoever asks later gets a new one. Held
     * for so long, the database's lock would stop what plays. */
    fun _make(of: List<Any?>, before: Made?): Made {
        for (i in 0 until TRIES) {
            _try(of)?.let { return it }
        }
        if (before != null && before.of.subList(2, 4) == of.subList(2, 4)) {  // of this very library
            return before
        }
        database.lock().hold {  // nobody can group it now
            return _try(of)!!
        }
    }

    fun _try(of: List<Any?>): Made? {
        val sum = hashlib.sha256(); val packer = gzip.Packer(5)
        try {
            fun say(text: String) {
                val said = text.encode()
                sum.update(said)
                packer.write(said)
            }

            say("{\"library\": ${json.dumps(database.libraryId(), ensureAscii = false)}, \"albums\": [")
            var first = true
            val whole = database.catalogAlbums { album ->
                if (!first) {
                    say(", ")
                }
                first = false
                val said = json.dumpb(album, ensureAscii = false)
                sum.update(said)
                packer.write(said)
            }
            if (!whole) {
                return null
            }
            say("]}")
            val size = packer.size
            return Made(of, "W/\"${sum.hexdigest().cut(0, 32)}\"", packer.finish(), size)
        } finally {
            packer.close()
        }
    }
}
