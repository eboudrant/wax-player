/** The encodings of East Asia, by tables that Python wrote (`wideTables.kt`). */
package base

private const val NONE = '\uFFFE'

/** Characters of two bytes, as they stand in a source file: from the row `first` on, counted from 81, the second byte from `low` to `high`. */
internal class Rows(private val parts: Array<String>, private val first: Int, private val low: Int, private val high: Int) {
    fun fill(to: CharArray) {
        var n = first * 256 + low
        fun next() {
            if (n % 256 == high) n += 256 - high + low else n++
        }
        val text = parts.joinToString("")
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c == '\uffff') {
                repeat(text[i++].code) { next() }
            } else {
                to[n] = c
                next()
            }
        }
    }
}

/**
 * One encoding.
 *
 * @param ones bytes that are a character alone, others than those below 80.
 * @param three characters of three bytes, the first an 8f.
 * @param back what is written otherwise than by its first place in the tables.
 */
internal class Wide(val codec: String, ones: String, private val two: (CharArray) -> Unit, three: Rows?, back: String) {
    constructor(codec: String, ones: String, two: Rows, three: Rows?, back: String) : this(codec, ones, two::fill, three, back)

    /** As another one, but for what is `not` there, and what is there `too`. */
    constructor(codec: String, ones: String, like: Wide, not: Array<String>, too: Array<String>, three: Rows?, back: String) :
        this(
            codec, ones,
            { to ->
                like.two(to)
                Written(not).ranges { all -> for (n in all) to[n] = NONE }
                pairs(too) { n, c -> to[n] = c.toChar() }
            },
            three, back,
        )

    private val single by lazy { CharArray(256) { if (it < 0x80) it.toChar() else NONE }.also { to -> pairs(arrayOf(ones)) { n, c -> to[n] = c.toChar() } } }
    private val double by lazy { CharArray(128 * 256) { NONE }.also(two) }
    private val triple by lazy { three?.let { t -> CharArray(128 * 256) { NONE }.also(t::fill) } }

    private val written: Map<Int, Int> by lazy {
        val all = HashMap<Int, Int>()
        for ((b, c) in single.withIndex()) if (c != NONE) all.getOrPut(c.code) { b }
        for ((n, c) in double.withIndex()) if (c != NONE) all.getOrPut(c.code) { 0x8100 + n }
        triple?.let { for ((n, c) in it.withIndex()) if (c != NONE) all.getOrPut(c.code) { 0x8F8100 + n } }
        for (one in back.split(' ').filter { it.isNotEmpty() }) {
            val (c, b) = one.split('=')
            if (b.isEmpty()) all.remove(c.toInt(36)) else all[c.toInt(36)] = b.toInt(16)
        }
        all
    }

    private fun alone(a: Int) = codec in listOf("shift_jis", "cp932") && a !in 0x81..0x9F && a !in 0xE0..0xFC

    /** `put` takes each character, `wrong` each piece that is none: from where, how many bytes, and whether something is missing behind it. */
    fun read(x: ByteArray, put: (Int) -> Unit, wrong: (Int, Int, Boolean) -> Unit) {
        fun at(i: Int) = x[i].toInt() and 255
        var i = 0
        while (i < x.size) {
            val a = at(i)
            val c = single[a]
            if (c != NONE) {
                put(c.code)
                i++
                continue
            }
            val left = x.size - i
            val b = if (left > 1) at(i + 1) else -1
            val needs = if (codec == "gb18030" && b in 0x30..0x39) 4
                else if (a < 0x81 || alone(a)) 1
                else if (codec == "euc_jp" && a == 0x8F) 3
                else if (codec == "euc_kr" && a == 0xA4 && b == 0xD4) 8
                else 2
            if (needs > left) {
                wrong(i, left, true)
                return
            }
            val p = when (needs) {
                2 -> if (codec == "cp932" && a in 0xF0..0xF9 && b in 0x40..0xFC && b != 0x7F) 0xE000 + 188 * (a - 0xF0) + b - (if (b < 0x80) 0x40 else 0x41)
                    else double[(a - 0x81) * 256 + b].code
                3 -> if (b < 0xA1) -1 else triple!![(b - 0x81) * 256 + at(i + 2)].code
                4 -> four(b, at(i + 2), at(i + 3), a)
                8 -> syllable(IntArray(8) { at(i + it) })
                else -> -1
            }
            if (p < 0 || p == NONE.code) {
                wrong(i, 1, false)
                i++
            } else {
                put(p)
                i += needs
            }
        }
    }

    /** The number of this character is counted from 81 30 81 30 on. */
    private fun four(b: Int, c: Int, d: Int, a: Int): Int {
        if (a !in 0x81..0xFE || c !in 0x81..0xFE || d !in 0x30..0x39) return -1
        val n = (((a - 0x81) * 10 + b - 0x30) * 126 + c - 0x81) * 10 + d - 0x30
        if (n in 189000..1237575) return n - 189000 + 0x10000
        val row = FOUR.lastOrNull { it[1] <= n } ?: return -1
        return if (n - row[1] < row[2]) row[0] + n - row[1] else -1
    }

    /** Null: it cannot be written. */
    fun write(c: Int): ByteArray? {
        if (codec == "cp932" && c in 0xE000..0xE757) return (c - 0xE000).let { bytes(listOf(0xF0 + it / 188, it % 188 + (if (it % 188 < 63) 0x40 else 0x41))) }
        val n = written[c]
        if (n != null) return n.toBytes(if (n > 0xFFFF) 3 else if (n > 0xFF) 2 else 1)
        if (codec == "euc_kr" && c in 0xAC00..0xD7A3) {
            val k = c - 0xAC00
            return bytes(listOf(0xA4, 0xD4, 0xA4, FIRST[k / 588], 0xA4, 0xBF + k % 588 / 28, 0xA4, LAST[k % 28]))
        }
        if (codec != "gb18030") return null
        val m = if (c > 0xFFFF) c - 0x10000 + 189000 else (FOUR.lastOrNull { it[0] <= c } ?: return null).let { if (c - it[0] < it[2]) c - it[0] + it[1] else return null }
        return bytes(listOf(0x81 + m / 12600, 0x30 + m / 1260 % 10, 0x81 + m / 10 % 126, 0x30 + m % 10))
    }

    /** One that is written by its parts, each after an a4. */
    private fun syllable(b: IntArray): Int {
        val (first, last) = FIRST.indexOf(b[3]) to LAST.indexOf(b[7])
        if (b[2] != 0xA4 || b[4] != 0xA4 || b[6] != 0xA4 || first < 0 || last < 0 || b[5] !in 0xBF..0xD3) return -1
        return 0xAC00 + first * 588 + (b[5] - 0xBF) * 28 + last
    }

    private companion object {
        val FIRST = intArrayOf(0xA1, 0xA2, 0xA4, 0xA7, 0xA8, 0xA9, 0xB1, 0xB2, 0xB3, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xBB, 0xBC, 0xBD, 0xBE)
        val LAST = intArrayOf(0xD4) + ((0xA1..0xA7) + (0xA9..0xB2) + (0xB4..0xB8) + (0xBA..0xBE)).toIntArray()
        val FOUR by lazy {
            val r = Written(GB_FOUR)
            val all = mutableListOf<IntArray>()
            while (r.more) all.add(IntArray(3) { r.number().also { r.skip('.') } }).also { r.skip(' ') }
            all
        }
    }
}

private inline fun pairs(table: Array<String>, each: (Int, Int) -> Unit) {
    val r = Written(table)
    while (r.more) {
        val n = r.number()
        r.skip('=')
        each(n, r.number())
        r.skip(' ')
    }
}

private fun wide(name: String): Wide =
    when (name) {
        "shift-jis", "sjis", "s-jis", "csshiftjis" -> SHIFTJIS
        "cp932", "windows-31j", "ms932", "ms-kanji" -> CP932
        "euc-jp", "eucjp", "ujis" -> EUCJP
        "euc-kr", "euckr", "ks-c-5601-1987" -> EUCKR
        "gb2312", "gb-2312-80", "euc-cn" -> GB2312
        "gbk", "cp936", "ms936" -> GBK
        "gb18030", "gb18030-2000" -> GB18030
        "big5", "big5-tw", "csbig5" -> BIG5
        else -> throw LookupError("unknown encoding: $name")
    }

internal fun decodeWide(x: ByteArray, name: String, errors: String): String {
    val from = wide(name)
    val out = StringBuilder(x.size)
    from.read(x, { addPoint(out, it) }) { at, many, missing ->
        when (errors) {
            "ignore" -> {}
            "replace" -> out.append('\uFFFD')
            "surrogateescape" -> for (i in at until at + many) out.append((0xDC00 + (x[i].toInt() and 255)).toChar())
            "strict" -> {
                val which = if (many == 1) "byte 0x${(x[at].toInt() and 255).toString(16).padStart(2, '0')} in position $at" else "bytes in position $at-${at + many - 1}"
                throw UnicodeError("'${from.codec}' codec can't decode $which: ${if (missing) "incomplete" else "illegal"} multibyte sequence")
            }
            else -> throw LookupError("unknown error handler name '$errors'")
        }
    }
    return out.toString()
}

internal fun encodeWide(x: String, name: String, errors: String): ByteArray {
    val to = wide(name)
    val out = ByteSink(x.length * 2)
    var i = 0
    var n = 0
    while (i < x.length) {
        val c = pointAt(x, i)
        val b = to.write(c)
        when {
            b != null -> out.write(b)
            errors == "ignore" -> {}
            errors == "replace" -> out.write('?'.code)
            errors == "surrogateescape" && c in 0xDC80..0xDCFF -> out.write(c - 0xDC00)
            errors !in listOf("strict", "surrogateescape") -> throw LookupError("unknown error handler name '$errors'")
            else -> {
                val hex = c.toString(16)
                val said = if (c < 0x100) "\\x${hex.padStart(2, '0')}" else if (c < 0x10000) "\\u${hex.padStart(4, '0')}" else "\\U${hex.padStart(8, '0')}"
                throw UnicodeError("'${to.codec}' codec can't encode character '$said' in position $n: illegal multibyte sequence")
            }
        }
        i += widthOf(c)
        n++
    }
    return out.bytes()
}
