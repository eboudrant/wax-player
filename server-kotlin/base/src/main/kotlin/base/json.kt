/** Python's `json`, with its exact output and its words for what is wrong. */
package base

/** What `loads` refuses. `pos` counts characters as Python does. */
class JSONDecodeError(val msg: String, val doc: String, val pos: Int, val lineno: Int, val colno: Int) : ValueError("$msg: line $lineno column $colno (char $pos)")

object json {
    /** Objects come as `Dict`, lists as `MutableList`, numbers as `Int`, `Long`, `BigInteger` (beyond a Long) or `Double`. */
    fun loads(s: String): Any? {
        if (s.startsWith('\ufeff')) throw wrong("Unexpected UTF-8 BOM (decode using utf-8-sig)", s, 0)
        return Reader(s).document()
    }

    fun loads(s: ByteArray): Any? = Reader(text(s)).document()

    fun load(fp: io.Source): Any? = fp.readAll().let { if (it is ByteArray) loads(it) else loads(it as String) }

    fun dumps(
        obj: Any?,
        ensureAscii: Boolean = true,
        indent: Any? = null,
        separators: Pair<String, String>? = null,
        sortKeys: Boolean = false,
        default: ((Any?) -> Any?)? = null,
    ): String {
        val step = if (indent == null) null else if (indent is String) indent else " ".repeat(int(indent).coerceAtLeast(0))
        val between = separators ?: if (step == null) ", " to ": " else "," to ": "
        val out = Letters()
        Writer(out, ensureAscii, step, between.first, between.second, sortKeys, default).value(obj, 0)
        return out.all.toString()
    }

    /**
     * `dumps(obj, ...).encode()` in one step. Python has no such function: it is here because an answer of the server may be large. As a text and then as bytes it
     * stands in memory several times, and every text in it, which came from the database as bytes, is made a `String` only to become the same bytes again. Here
     * these are copied as they are. The same bytes come out, and the same errors.
     */
    fun dumpb(obj: Any?, ensureAscii: Boolean = true, default: ((Any?) -> Any?)? = null): Pieces {
        val out = Bytes()
        Writer(out, ensureAscii, null, ", ", ": ", false, default).value(obj, 0)
        // half a letter cannot be written in UTF-8: the long way says it in Python's words
        if (out.half) return PieceSink().also { it.write(dumps(obj, ensureAscii, default = default).encode()) }.pieces()
        return out.pieces()
    }

    fun dump(
        obj: Any?,
        fp: io.TextSink,
        ensureAscii: Boolean = true,
        indent: Any? = null,
        separators: Pair<String, String>? = null,
        sortKeys: Boolean = false,
        default: ((Any?) -> Any?)? = null,
    ) {
        fp.write(dumps(obj, ensureAscii, indent, separators, sortKeys, default))
    }

    /** As Python, which tells UTF-16 and UTF-32 from the first bytes. Half signs in UTF-8 are let through. */
    private fun text(b: ByteArray): String {
        fun at(n: Int) = b[n].toInt() and 255
        fun starts(vararg x: Int) = b.size >= x.size && x.indices.all { at(it) == x[it] }
        val (set, skip) =
            when {
                starts(0, 0, 0xfe, 0xff) -> "UTF-32BE" to 4
                starts(0xff, 0xfe, 0, 0) -> "UTF-32LE" to 4
                starts(0xfe, 0xff) -> "UTF-16BE" to 2
                starts(0xff, 0xfe) -> "UTF-16LE" to 2
                starts(0xef, 0xbb, 0xbf) -> "UTF-8" to 3
                b.size >= 4 && at(0) == 0 -> (if (at(1) != 0) "UTF-16BE" else "UTF-32BE") to 0
                b.size >= 4 && at(1) == 0 -> (if (at(2) != 0 || at(3) != 0) "UTF-16LE" else "UTF-32LE") to 0
                b.size == 2 && at(0) == 0 -> "UTF-16BE" to 0
                b.size == 2 && at(1) == 0 -> "UTF-16LE" to 0
                else -> "UTF-8" to 0
            }
        if (set != "UTF-8") return wide(b, skip, if ("32" in set) 4 else 2, set.endsWith("BE"))
        val rest = b.copyOfRange(skip, b.size)
        val quick = rest.decodeToString()
        if ('\ufffd' !in quick) return quick
        return surrogatepass(rest)
    }

    private fun wide(b: ByteArray, from: Int, width: Int, big: Boolean): String {
        if ((b.size - from) % width != 0) throw UnicodeError("'utf-${8 * width}' codec can't decode: truncated data")
        val out = StringBuilder()
        for (at in from until b.size step width) {
            var v = 0
            for (k in 0 until width) v = (v shl 8) or (b[at + if (big) k else width - 1 - k].toInt() and 255)
            if (v < 0 || v > 0x10ffff) throw UnicodeError("'utf-32' codec can't decode: code point not in range")
            addPoint(out, v)
        }
        return out.toString()
    }

    private fun surrogatepass(b: ByteArray): String {
        val out = StringBuilder()
        var i = 0
        while (i < b.size) {
            val c = b[i].toInt() and 255
            val n = if (c < 0x80) 1 else if (c in 0xc2..0xdf) 2 else if (c in 0xe0..0xef) 3 else if (c in 0xf0..0xf4) 4 else 0
            var v = if (n == 1) c else c and (0x7f shr n)
            var ok = n > 0 && i + n <= b.size
            if (ok) {
                for (k in 1 until n) {
                    val d = b[i + k].toInt() and 255
                    if (d and 0xc0 != 0x80) ok = false
                    v = (v shl 6) or (d and 0x3f)
                }
            }
            if (!ok || n == 3 && v < 0x800 || n == 4 && v !in 0x10000..0x10ffff) throw UnicodeError("'utf-8' codec can't decode byte 0x${c.toString(16).padStart(2, '0')} in position $i: invalid utf-8")
            addPoint(out, v)
            i += n
        }
        return out.toString()
    }

    private fun wrong(msg: String, doc: String, at: Int): JSONDecodeError {
        val before = doc.substring(0, at)
        val pos = pointsIn(doc, 0, at)
        val line = before.count { it == '\n' } + 1
        val last = before.lastIndexOf('\n')
        val col = if (last < 0) pos + 1 else pointsIn(doc, last, at)
        return JSONDecodeError(msg, doc, pos, line, col)
    }

    /** An object with more names than these becomes a [Names] (a query too: urllib.parse.parseQs), and no more than these of a text's names are kept to be used again. */
    internal const val MANY = 256

    /**
     * The dict of an object with many names, in their order. Where a name lies in it follows from all its letters and from a number that is drawn anew for each
     * run of the program, as in Python's dict; in Kotlin's own map it follows from `hashCode`, which is the same in every run.
     */
    internal class Names<V>(first: Map<String, V>) : AbstractMutableMap<String, V>() {
        private val own = LinkedHashMap<Name, V>(4 * first.size)

        init {
            for ((k, v) in first) own[Name(k)] = v
        }

        override val size get() = own.size

        override fun containsKey(key: String) = own.containsKey(Name(key))

        override fun get(key: String): V? = own[Name(key)]

        override fun put(key: String, value: V): V? = own.put(Name(key), value)

        override fun remove(key: String): V? = own.remove(Name(key))

        override fun clear() = own.clear()

        override val entries: MutableSet<MutableMap.MutableEntry<String, V>> =
            object : AbstractMutableSet<MutableMap.MutableEntry<String, V>>() {
                override val size get() = own.size

                override fun add(element: MutableMap.MutableEntry<String, V>) = throw UnsupportedOperationException()

                override fun iterator() =
                    object : MutableIterator<MutableMap.MutableEntry<String, V>> {
                        private val all = own.entries.iterator()

                        override fun hasNext() = all.hasNext()

                        override fun next() = Entry(all.next())

                        override fun remove() = all.remove()
                    }
            }

        private class Entry<V>(private val of: MutableMap.MutableEntry<Name, V>) : MutableMap.MutableEntry<String, V> {
            override val key get() = of.key.text
            override val value get() = of.value

            override fun setValue(newValue: V): V = of.setValue(newValue)

            override fun equals(other: Any?) = other is Map.Entry<*, *> && other.key == key && other.value == value

            override fun hashCode() = key.hashCode() xor value.hashCode()

            override fun toString() = "$key=$value"
        }

        private class Name(val text: String) {
            private val place = placeOf(text)

            override fun equals(other: Any?) = other is Name && other.place == place && other.text == text

            override fun hashCode() = place
        }

        private companion object {
            val ONE = drawn()
            val TWO = drawn()

            fun drawn() = secrets.tokenBytes(8).fold(0L) { n, b -> (n shl 8) or (b.toLong() and 255) }

            /** SipHash-1-3 of the text in UTF-16, the function of Python's own dict: four letters in each step, then three steps for the end. */
            fun placeOf(text: String): Int {
                var a = ONE xor 0x736f6d6570736575
                var b = TWO xor 0x646f72616e646f6d
                var c = ONE xor 0x6c7967656e657261
                var d = TWO xor 0x7465646279746573
                val last = text.length / 4
                for (step in 0..last + 3) {
                    var four = 0L
                    for (at in 4 * step until minOf(4 * step + 4, text.length)) four = four or (text[at].code.toLong() shl 16 * (at and 3))
                    if (step == last) four = four or (2L * text.length shl 56)
                    if (step == last + 1) c = c xor 255
                    d = d xor four
                    a += b
                    b = b.rotateLeft(13) xor a
                    a = a.rotateLeft(32)
                    c += d
                    d = d.rotateLeft(16) xor c
                    a += d
                    d = d.rotateLeft(21) xor a
                    c += b
                    b = b.rotateLeft(17) xor c
                    c = c.rotateLeft(32)
                    a = a xor four
                }
                val all = a xor b xor c xor d
                return (all xor (all ushr 32)).toInt()
            }
        }
    }

    private class Reader(val s: String) {
        var i = 0
        var depth = 0
        val keys = HashMap<String, String>()

        fun space() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun document(): Any? {
            space()
            val v = value()
            space()
            if (i < s.length) throw wrong("Extra data", s, i)
            return v
        }

        fun value(): Any? {
            if (i >= s.length) throw wrong("Expecting value", s, i)
            return when (s[i]) {
                '"' -> string()
                '{' -> nested { dict() }
                '[' -> nested { list() }
                'n' -> word("null", null)
                't' -> word("true", true)
                'f' -> word("false", false)
                'N' -> word("NaN", Double.NaN)
                'I' -> word("Infinity", Double.POSITIVE_INFINITY)
                else -> if (s.startsWith("-Infinity", i)) word("-Infinity", Double.NEGATIVE_INFINITY) else number()
            }
        }

        /** An end well before the stack's: a full stack would end the whole program where there is no Java. */
        private inline fun <T> nested(read: () -> T): T {
            if (++depth > 1000) throw RecursionError("maximum recursion depth exceeded while decoding a JSON value")
            return read().also { depth-- }
        }

        fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) throw wrong("Expecting value", s, i)
            i += w.length
            return v
        }

        fun digit(at: Int) = at < s.length && s[at] in '0'..'9'

        fun number(): Any {
            val from = i
            var j = i
            if (s[j] == '-') j++
            if (!digit(j)) throw wrong("Expecting value", s, from)
            if (s[j] == '0') j++ else while (digit(j)) j++
            var whole = true
            if (j < s.length && s[j] == '.' && digit(j + 1)) {
                whole = false
                j++
                while (digit(j)) j++
            }
            if (j < s.length && (s[j] == 'e' || s[j] == 'E')) {
                var k = j + 1
                if (k < s.length && (s[k] == '+' || s[k] == '-')) k++
                if (digit(k)) {
                    whole = false
                    while (digit(k)) k++
                    j = k
                }
            }
            i = j
            val t = s.substring(from, j)
            if (!whole) return t.toDouble()
            if (t.length < 10) return t.toInt()
            if (t.length > 4300) throw ValueError("Exceeds the limit (4300 digits) for integer string conversion")
            val l = t.toLongOrNull() ?: return bigNumber(t)
            return if (l >= Int.MIN_VALUE && l <= Int.MAX_VALUE) l.toInt() else l
        }

        fun string(): String {
            val begin = i
            var j = ++i
            while (j < s.length && s[j] != '"' && s[j] != '\\' && s[j] >= ' ') j++
            if (j < s.length && s[j] == '"') {
                i = j + 1
                return s.substring(begin + 1, j)
            }
            val out = StringBuilder()
            while (true) {
                out.append(s, i, j)
                i = j
                if (i >= s.length) throw wrong("Unterminated string starting at", s, begin)
                val c = s[i]
                if (c == '"') break
                if (c < ' ') throw wrong("Invalid control character at", s, i)
                if (i + 1 >= s.length) throw wrong("Unterminated string starting at", s, begin)
                val d = s[i + 1]
                if (d == 'u') {
                    var v = 0
                    for (k in 2..5) {
                        val h = if (i + k < s.length) hex(s[i + k]) else -1
                        if (h < 0) throw wrong("Invalid \\uXXXX escape", s, i + 1)
                        v = v * 16 + h
                    }
                    out.append(v.toChar())
                    i += 6
                } else {
                    val at = "\"\\/bfnrt".indexOf(d)
                    if (at < 0) throw wrong("Invalid \\escape", s, i)
                    out.append("\"\\/\b\u000c\n\r\t"[at])
                    i += 2
                }
                j = i
                while (j < s.length && s[j] != '"' && s[j] != '\\' && s[j] >= ' ') j++
            }
            i++
            return out.toString()
        }

        private fun hex(c: Char): Int = if (c in '0'..'9') c - '0' else if (c in 'a'..'f') c - 'a' + 10 else if (c in 'A'..'F') c - 'A' + 10 else -1

        fun dict(): Dict {
            val out = LinkedHashMap<String, Any?>()
            var many: Names<Any?>? = null
            i++
            space()
            if (i < s.length && s[i] == '}') {
                i++
                return out
            }
            while (true) {
                if (i >= s.length || s[i] != '"') throw wrong("Expecting property name enclosed in double quotes", s, i)
                val key = string().let { keys[it] ?: it.also { if (keys.size < MANY) keys[it] = it } }
                space()
                if (i >= s.length || s[i] != ':') throw wrong("Expecting ':' delimiter", s, i)
                i++
                space()
                if (many != null) many[key] = value()
                else {
                    out[key] = value()
                    if (out.size > MANY) many = Names(out)
                }
                space()
                if (i < s.length && s[i] == '}') break
                if (i >= s.length || s[i] != ',') throw wrong("Expecting ',' delimiter", s, i)
                val comma = i++
                space()
                if (i < s.length && s[i] == '}') throw wrong("Illegal trailing comma before end of object", s, comma)
            }
            i++
            return many ?: out
        }

        fun list(): MutableList<Any?> {
            val out = ArrayList<Any?>()
            i++
            space()
            if (i < s.length && s[i] == ']') {
                i++
                return out
            }
            while (true) {
                out.add(value())
                space()
                if (i < s.length && s[i] == ']') break
                if (i >= s.length || s[i] != ',') throw wrong("Expecting ',' delimiter", s, i)
                val comma = i++
                space()
                if (i < s.length && s[i] == ']') throw wrong("Illegal trailing comma before end of array", s, comma)
            }
            i++
            return out
        }
    }

    /** What the [Writer] writes to. */
    internal interface Out {
        /** As it is. */
        fun plain(x: String)

        fun text(x: String, ascii: Boolean)

        fun number(x: Long)

        fun point(x: Double)
    }

    private fun hex(c: Int, each: (Char) -> Unit) {
        for (shift in 12 downTo 0 step 4) each("0123456789abcdef"[(c shr shift) and 15])
    }

    /** What stands for this one between quotes, null for `\\u` and its number. */
    private fun short(c: Int): String? =
        when (c) {
            0x22 -> "\\\""
            0x5c -> "\\\\"
            10 -> "\\n"
            13 -> "\\r"
            9 -> "\\t"
            8 -> "\\b"
            12 -> "\\f"
            else -> null
        }

    private class Letters : Out {
        val all = StringBuilder(256)

        override fun plain(x: String) {
            all.append(x)
        }

        override fun number(x: Long) {
            all.append(x)
        }

        override fun point(x: Double) {
            all.append(pointText(x))
        }

        override fun text(x: String, ascii: Boolean) {
            all.append('"')
            var from = 0
            for (i in x.indices) {
                val c = x[i]
                if (c >= ' ' && c != '"' && c != '\\' && (!ascii || c < '\u007f')) continue
                all.append(x, from, i)
                from = i + 1
                val s = short(c.code)
                if (s != null) all.append(s)
                else {
                    all.append("\\u")
                    hex(c.code) { all.append(it) }
                }
            }
            all.append(x, from, x.length).append('"')
        }
    }

    private fun pointText(x: Double): String = if (x.isNaN()) "NaN" else if (x.isInfinite()) (if (x > 0) "Infinity" else "-Infinity") else repr(x)

    /** UTF-8 at once. */
    internal class Bytes : PieceSink(), Out {
        /** Half of a letter beyond the first 65 thousand was met. */
        var half = false
            private set

        private val some = CharArray(256)

        fun sign(c: Char) {
            room(1)
            data[n++] = c.code.toByte()
        }

        /** What is written as it stands there, from `from` on; no more than a few letters. */
        fun ready(x: ByteArray, from: Int) {
            val many = x.size - from
            room(many)
            x.copyInto(data, n, from, x.size)
            n += many
        }

        override fun plain(x: String) {
            room(x.length)
            for (c in x) data[n++] = c.code.toByte()
        }

        override fun number(x: Long) {
            if (x == Long.MIN_VALUE) return plain(x.toString())
            room(20)
            var left = x
            if (x < 0) {
                data[n++] = MINUS
                left = -x
            }
            digits(left, sizeOf(left))
        }

        /** With zeros before it, when it has not so many. */
        private fun digits(x: Long, many: Int) {
            val begin = n
            var at = n + many
            n = at
            var left = x
            while (left > Int.MAX_VALUE) {
                val next = left / 10
                data[--at] = (48 + (left - next * 10).toInt()).toByte()
                left = next
            }
            var rest = left.toInt()
            while (at > begin) {
                val next = rest / 10
                data[--at] = (48 + (rest - next * 10)).toByte()
                rest = next
            }
        }

        private fun sizeOf(x: Long): Int {
            var size = 1
            var top = 10L
            while (size < 19 && x >= top) {
                size++
                top *= 10
            }
            return size
        }

        override fun point(x: Double) {
            val short = fewDigits(kotlin.math.abs(x))
            if (short < 0) return plain(pointText(x))
            room(32)
            if (x < 0 || x == 0.0 && 1 / x < 0) data[n++] = MINUS
            val places = (short and 15).toInt()
            val all = short shr 4
            val ten = TENS[places]
            val whole = all / ten
            digits(whole, sizeOf(whole))
            data[n++] = POINT
            digits(all - whole * ten, maxOf(1, places))
        }

        /** A value as SQLite gave it. False: bytes, which are no JSON. */
        fun cell(of: Block, at: Int): Boolean {
            val x = of.cells[at]
            when (of.kinds[at]) {
                Block.WHOLE -> number(x)
                Block.TEXT -> {
                    val many = x.toInt()
                    val from = Block.from(x)
                    room(many + 2)
                    data[n++] = QUOTE
                    of.bytes.copyInto(data, n, from, from + many)
                    n += many
                    data[n++] = QUOTE
                }
                Block.ODD -> {
                    sign('"')
                    val begin = Block.from(x)
                    val end = begin + x.toInt()
                    var from = begin
                    for (i in begin until end) {
                        val c = of.bytes[i].toInt()
                        if (c < 0 || c >= 0x20 && c != 0x22 && c != 0x5c) continue
                        write(of.bytes, from, i - from)
                        from = i + 1
                        instead(c)
                    }
                    write(of.bytes, from, end - from)
                    sign('"')
                }
                Block.POINT -> point(Double.fromBits(x))
                Block.NONE -> plain("null")
                else -> return false
            }
            return true
        }

        private fun instead(c: Int) {
            val s = short(c)
            if (s != null) return plain(s)
            plain("\\u")
            hex(c) { sign(it) }
        }

        override fun text(x: String, ascii: Boolean) {
            sign('"')
            val end = x.length
            var at = 0
            while (at < end) {
                val many = minOf(some.size, end - at)
                x.toCharArray(some, 0, at, at + many)
                var i = 0
                while (i < many) {
                    // as far as it is plain; no letter needs more than 6 bytes
                    room((many - i) * 3)
                    val to = data
                    var k = n
                    while (i < many) {
                        val c = some[i].code
                        if (c < 0x20 || c == 0x22 || c == 0x5c || c >= 0x7f && (ascii || c >= 0x80)) break
                        to[k++] = c.toByte()
                        i++
                    }
                    n = k
                    if (i == many) break
                    val c = some[i++].code
                    if (c < 0x80 || ascii) {
                        instead(c)
                        continue
                    }
                    room(4)
                    if (c < 0x800) {
                        data[n++] = (0xc0 or (c shr 6)).toByte()
                        data[n++] = (0x80 or (c and 0x3f)).toByte()
                    } else if (c !in 0xd800..0xdfff) {
                        data[n++] = (0xe0 or (c shr 12)).toByte()
                        data[n++] = (0x80 or (c shr 6 and 0x3f)).toByte()
                        data[n++] = (0x80 or (c and 0x3f)).toByte()
                    } else {
                        // the other half may be the first of the next piece
                        val low = if (at + i < end) x[at + i].code else 0
                        if (c > 0xdbff || low !in 0xdc00..0xdfff) {
                            half = true
                            continue
                        }
                        val p = 0x10000 + ((c - 0xd800) shl 10) + (low - 0xdc00)
                        data[n++] = (0xf0 or (p shr 18)).toByte()
                        data[n++] = (0x80 or (p shr 12 and 0x3f)).toByte()
                        data[n++] = (0x80 or (p shr 6 and 0x3f)).toByte()
                        data[n++] = (0x80 or (p and 0x3f)).toByte()
                        i++
                    }
                }
                at += maxOf(many, i)
            }
            sign('"')
        }

        private companion object {
            const val MINUS: Byte = 45
            const val POINT: Byte = 46
            const val QUOTE: Byte = 34
            val TENS = LongArray(16).also { all -> all.indices.fold(1L) { ten, i -> (ten * 10).also { all[i] = ten } } }
        }
    }

    private class Writer(
        val out: Out,
        val ascii: Boolean,
        val step: String?,
        val comma: String,
        val colon: String,
        val sort: Boolean,
        val default: ((Any?) -> Any?)?,
    ) {
        /** Set when a row can be written as SQLite gave it. */
        private val bytes = if (ascii || step != null || sort) null else out as? Bytes

        fun value(x: Any?, level: Int) {
            if (level > 1000) throw ValueError("Circular reference detected")
            when (x) {
                null -> out.plain("null")
                is String -> out.text(x, ascii)
                is Boolean -> out.plain(if (x) "true" else "false")
                is Int -> out.number(x.toLong())
                is Long -> out.number(x)
                is Short, is Byte -> out.plain(x.toString())
                is Double -> out.point(x)
                is Float -> out.point(x.toDouble())
                is Map<*, *> -> map(x, level)
                is List<*> -> list(x, level)
                is Pair<*, *> -> list(listOf(x.first, x.second), level)
                is Triple<*, *, *> -> list(listOf(x.first, x.second, x.third), level)
                is Array<*> -> list(x.asList(), level)
                else -> {
                    if (isBigNumber(x)) {
                        out.plain(x.toString())
                        return
                    }
                    val other = default ?: throw TypeError("Object of type ${name(x)} is not JSON serializable")
                    value(other(x), level + 1)
                }
            }
        }

        fun name(x: Any): String = if (x is Set<*>) "set" else if (x is ByteArray) "bytes" else x::class.simpleName ?: "object"

        fun line(level: Int) {
            if (step == null) return
            out.plain("\n")
            for (n in 0 until level) out.plain(step)
        }

        fun key(k: Any?): String =
            when (k) {
                is String -> k
                null -> "null"
                true -> "true"
                false -> "false"
                is Int, is Long, is Short, is Byte -> k.toString()
                is Double -> pointText(k)
                else -> if (isBigNumber(k)) k.toString() else throw TypeError("keys must be str, int, float, bool or None, not ${name(k)}")
            }

        @Suppress("UNCHECKED_CAST")
        fun map(x: Map<*, *>, level: Int) {
            if (x.isEmpty()) {
                out.plain("{}")
                return
            }
            if (bytes != null && level < 1000 && x is Fields && x.write(bytes) { value(it, level + 1) }) return
            out.plain("{")
            var entries: Iterable<Map.Entry<Any?, Any?>> = (x as Map<Any?, Any?>).entries
            if (sort) entries = entries.sortedWith { a, b -> order(a.key, b.key) }
            var first = true
            for ((k, v) in entries) {
                if (!first) out.plain(comma)
                first = false
                line(level + 1)
                out.text(key(k), ascii)
                out.plain(colon)
                value(v, level + 1)
            }
            line(level)
            out.plain("}")
        }

        /** Texts by their code points, numbers by their value; Python refuses to sort the two together. */
        fun order(a: Any?, b: Any?): Int {
            if (a is String && b is String) {
                var i = 0
                while (i < a.length && i < b.length && a[i] == b[i]) i++
                if (i == a.length || i == b.length) return a.length - b.length
                return pointAt(a, i) - pointAt(b, i)
            }
            if ((a is Number || a is Boolean) && (b is Number || b is Boolean)) return float(a).compareTo(float(b))
            throw TypeError("'<' not supported between instances of these keys")
        }

        fun list(x: List<*>, level: Int) {
            if (x.isEmpty()) {
                out.plain("[]")
                return
            }
            out.plain("[")
            var first = true
            for (v in x) {
                if (!first) out.plain(comma)
                first = false
                line(level + 1)
                value(v, level + 1)
            }
            line(level)
            out.plain("]")
        }
    }
}
