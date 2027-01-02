/** What a letter is, and its large and small ones: from the tables that Python wrote (`unicodeTables.kt`), as Kotlin alone knows too little of it. */
package base

import system.s_digits

/** On Java a name of its own for a function. Here the kinds of its parameters are enough. */
@Target(AnnotationTarget.FUNCTION)
annotation class JvmName(val name: String)

/** Reads the numbers of a table one after the other. */
internal class Written(parts: Array<String>) {
    private val text = parts.joinToString("")
    private var i = 0
    val more: Boolean get() = i < text.length

    fun sign(): Char = text[i++]

    /** False: another sign stands there. */
    fun skip(c: Char): Boolean = (i < text.length && text[i] == c).also { if (it) i++ }

    fun number(): Int {
        val minus = skip('-')
        var n = 0
        while (i < text.length) {
            val c = text[i]
            n = n * 36 + (if (c in '0'..'9') c - '0' else if (c in 'a'..'z') c - 'a' + 10 else break)
            i++
        }
        return if (minus) -n else n
    }

    /** Ranges: how far from the last one, and how many more. */
    inline fun ranges(each: (IntRange) -> Unit) {
        var at = 0
        while (more && text[i] != ';') {
            val from = at + number()
            skip('.')
            at = from + number()
            each(from..at)
            skip(' ')
        }
    }
}

private object Kinds {
    private const val NEAR = 0x3100
    private val starts: IntArray
    private val kinds: ByteArray
    private val near = ByteArray(NEAR)

    init {
        val from = IntArray(8192)
        val what = ByteArray(8192)
        val r = Written(KIND_RUNS)
        var n = 0
        var at = 0
        while (r.more) {
            at += r.number()
            from[n] = at
            what[n++] = "ABCDEFGHIJKLMNOPQRSTUVWXYZ!#%&".indexOf(r.sign()).toByte()
        }
        starts = from.copyOf(n)
        kinds = what.copyOf(n)
        for (c in 0 until NEAR) near[c] = far(c)
    }

    private fun far(point: Int): Byte {
        var low = 0
        var high = starts.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (starts[mid] <= point) low = mid else high = mid - 1
        }
        return kinds[low]
    }

    fun of(point: Int): Int = (if (point < NEAR) near[point] else far(point)).toInt()
}

/** "Lu", "Mn", "Cc" and the like, of a character's number. */
internal fun kindOf(point: Int): String = KIND_NAMES[Kinds.of(point)]

/** Letters (1) and numbers (2) of every kind, and the digits among these (4): for [ReEngine], which asks often. */
internal fun sortOf(point: Int): Int = SORTS[Kinds.of(point)]

private val SORTS = IntArray(KIND_NAMES.size) { KIND_NAMES[it].let { k -> if (k[0] == 'L') 1 else if (k == "Nd") 6 else if (k[0] == 'N') 2 else 0 } }

/** As few digits as tell a number from every other one, and of these the nearest: "245.32", "1.5e-07", with zeros behind them perhaps. */
internal fun digitsOf(x: Double): String = plainDigitsOf(x) ?: ByteArray(40).let { b -> b.decodeToString(0, b.seen { s_digits(x, it, b.size) }) }

/**
 * The same, for what is from 0.002 to 4,500 million million; null for others. The number is `m` / 2^`shift`. With each place behind the point more, the whole
 * number below `m` * 10^places / 2^`shift` and the one above it are tried: one is good when it is nearer to it than half the way to the next `m`.
 */
private fun plainDigitsOf(x: Double): String? {
    val bits = x.toRawBits()
    val shift = 1075 - (bits ushr 52).toInt()
    if (bits < 0 || shift !in 1..61) return null
    val m = ((bits and ((1L shl 52) - 1)) or (1L shl 52)).toULong()
    val even = m and 1uL == 0uL
    val below = if (m == 1uL shl 52) 4uL else 2uL // the next one down is nearer there
    var ten = 1uL
    for (places in 0..19) {
        val (mLow, mHigh) = (m and 0xffffffffuL) to (m shr 32)
        val (tLow, tHigh) = (ten and 0xffffffffuL) to (ten shr 32)
        val a = mHigh * tLow + ((mLow * tLow) shr 32)
        val b = mLow * tHigh + (a and 0xffffffffuL)
        val high = mHigh * tHigh + (a shr 32) + (b shr 32)
        val low = m * ten
        val whole = (high shl (64 - shift)) or (low shr shift)
        val down = low and ((1uL shl shift) - 1uL)
        val up = (1uL shl shift) - down
        val downGood = down * below < ten || even && down * below == ten
        val upGood = up * 2uL < ten || even && up * 2uL == ten
        if (downGood || upGood) {
            val digits = (if (!upGood || downGood && (down < up || down == up && whole and 1uL == 0uL)) whole else whole + 1uL).toString()
            if (places == 0) return digits
            return digits.padStart(places + 1, '0').let { it.dropLast(places) + "." + it.takeLast(places) }
        }
        ten *= 10uL
    }
    return null
}

// ── large and small ──

/** What a letter becomes. */
internal class Change(runs: Array<String>, more: Array<String>) {
    private val near = IntArray(0x600) { it }
    private val far = HashMap<Int, Int>()
    private val several = HashMap<Int, IntArray>()

    init {
        val r = Written(runs)
        while (r.more) {
            val from = r.number()
            r.skip('.')
            val many = r.number()
            r.skip('.')
            val step = r.number()
            r.skip('.')
            val by = r.number()
            r.skip(' ')
            for (i in 0 until many) (from + i * step).let { if (it < near.size) near[it] = it + by else far[it] = it + by }
        }
        val m = Written(more)
        while (m.more) {
            val from = m.number()
            val to = mutableListOf<Int>()
            while (m.skip('=') || m.skip('.')) to.add(m.number())
            m.skip(' ')
            several[from] = to.toIntArray()
            if (from < near.size) near[from] = -1
        }
    }

    /** The one character it becomes, or itself when it becomes several. */
    fun one(point: Int): Int = if (point < near.size) near[point].let { if (it < 0) point else it } else far[point] ?: point

    fun put(point: Int, to: StringBuilder) {
        val c = if (point < near.size) near[point] else far[point] ?: if (point in several) -1 else point
        if (c >= 0) addPoint(to, c) else several.getValue(point).forEach { addPoint(to, it) }
    }

    inline fun all(x: String, other: (Int, Int, StringBuilder) -> Boolean = { _, _, _ -> false }): String {
        var i = 0
        while (i < x.length && x[i].code.let { it < near.size && near[it] == it }) i++
        if (i == x.length) return x
        val out = StringBuilder(x.length + 8).append(x, 0, i)
        while (i < x.length) {
            val c = pointAt(x, i)
            if (!other(c, i, out)) put(c, out)
            i += widthOf(c)
        }
        return out.toString()
    }
}

internal val lower by lazy { Change(LOWER_RUNS, LOWER_MORE) }
internal val upper by lazy { Change(UPPER_RUNS, UPPER_MORE) }
private val fold by lazy { Change(FOLD_RUNS, FOLD_MORE) }

private fun those(table: Array<String>): Set<Int> = HashSet<Int>().also { all -> Written(table).ranges { all.addAll(it) } }

private val cased by lazy { those(CASED) }
private val ignored by lazy { those(IGNORED) }

/** Whether the sigma at `at` ends a word: it is written otherwise then. */
private fun last(x: String, at: Int): Boolean {
    var i = at
    while (i > 0) {
        i -= if (i > 1 && x[i - 1].isLowSurrogate() && x[i - 2].isHighSurrogate()) 2 else 1
        if (pointAt(x, i) !in ignored) break
        if (i == 0) return false
    }
    if (i == at || pointAt(x, i) !in cased) return false
    i = at + 1
    while (i < x.length) {
        val c = pointAt(x, i)
        if (c !in ignored) return c !in cased
        i += widthOf(c)
    }
    return true
}

internal fun lowered(x: String): String = lower.all(x) { c, at, out -> (c == 0x3A3).also { if (it) out.append(if (last(x, at)) '\u03c2' else '\u03c3') } }

internal fun uppered(x: String): String = upper.all(x)

/** To compare: one for the large and the small ones. */
internal fun folded(x: String): String = fold.all(x)

// ── made of several ──

private object Made {
    private val classes = HashMap<Int, Int>()
    private val canon = HashMap<Int, IntArray>()
    private val alike = HashMap<Int, IntArray>()
    private val together = HashMap<Long, Int>()

    private fun read(table: Array<String>, to: HashMap<Int, IntArray>) {
        val r = Written(table)
        var at = 0
        while (r.more) {
            at += r.number()
            val parts = mutableListOf<Int>()
            while (r.skip('=') || r.skip('.')) parts.add(r.number())
            r.skip(' ')
            to[at] = parts.toIntArray()
        }
    }

    init {
        val m = Written(MARKS)
        while (m.more) {
            val n = m.number()
            m.skip(':')
            m.ranges { all -> for (c in all) classes[c] = n }
            m.skip(';')
        }
        read(APART, canon)
        read(APART_ALIKE, alike)
        val alone = those(NOT_TOGETHER)
        for ((c, parts) in canon) if (parts.size == 2 && c !in alone) together[key(parts[0], parts[1])] = c
    }

    private fun key(a: Int, b: Int) = (a.toLong() shl 32) or b.toLong()

    fun combining(c: Int): Int = if (c < 0x300) 0 else classes[c] ?: 0

    fun apart(c: Int, alsoAlike: Boolean, to: MutableList<Int>) {
        if (c < 0xA0) {
            to.add(c)
        } else if (c in 0xAC00..0xD7A3) {
            val n = c - 0xAC00
            to.add(0x1100 + n / 588)
            to.add(0x1161 + n % 588 / 28)
            if (n % 28 != 0) to.add(0x11A7 + n % 28)
        } else {
            val parts = canon[c] ?: if (alsoAlike) alike[c] else null
            if (parts == null) to.add(c) else for (p in parts) apart(p, alsoAlike, to)
        }
    }

    /** The marks on one letter in the order of their classes. */
    fun order(all: MutableList<Int>) {
        for (i in 1 until all.size) {
            val c = all[i]
            val n = combining(c)
            if (n == 0) continue
            var k = i
            while (k > 0 && combining(all[k - 1]) > n) {
                all[k] = all[k - 1]
                k--
            }
            all[k] = c
        }
    }

    private fun pair(a: Int, b: Int): Int? =
        if (a in 0x1100..0x1112 && b in 0x1161..0x1175) 0xAC00 + (a - 0x1100) * 588 + (b - 0x1161) * 28
        else if (a in 0xAC00..0xD7A3 && (a - 0xAC00) % 28 == 0 && b in 0x11A8..0x11C2) a + b - 0x11A7
        else together[key(a, b)]

    fun compose(all: MutableList<Int>): List<Int> {
        val out = ArrayList<Int>(all.size)
        var start = -1 // where the last letter is that is no mark
        var before = 0
        for (c in all) {
            val n = combining(c)
            val one = if (start >= 0 && (start == out.size - 1 || before in 1 until n)) pair(out[start], c) else null
            if (one != null) {
                out[start] = one
                continue
            }
            if (n == 0) start = out.size
            out.add(c)
            before = n
        }
        return out
    }
}

/** 0 for what is no mark that stands on the letter before it. */
internal fun combiningOf(point: Int): Int = Made.combining(point)

/** `form`: NFC, NFD, NFKC or NFKD. */
internal fun normalized(form: String, x: String): String {
    val end = when (form) {
        "NFC" -> '\u0300'
        "NFD" -> '\u00c0'
        "NFKC", "NFKD" -> '\u00a0'
        else -> throw ValueError("invalid normalization form")
    }
    if (x.all { it < end }) return x
    val all = ArrayList<Int>(x.length + 16)
    var i = 0
    while (i < x.length) {
        val c = pointAt(x, i)
        Made.apart(c, form.length == 4, all)
        i += widthOf(c)
    }
    Made.order(all)
    val out = StringBuilder(all.size)
    for (c in if (form.endsWith("C")) Made.compose(all) else all) addPoint(out, c)
    return out.toString()
}

// ── what Kotlin has without an import on Java only ──

typealias Volatile = kotlin.concurrent.Volatile

fun <K, V> Map<K, V>.getOrDefault(key: K, otherwise: V): V = get(key, otherwise)

/** Never thrown here: the depth is counted where it matters, and a RuntimeError is what tells it. */
class StackOverflowError : Error()
