/** What Python has without an import: its kinds of values, what is true, what is equal, its errors, and its way with texts and lists. */
package base

import kotlin.math.pow
import kotlin.math.withSign

// ── dicts ──

/** An answer, a row, or what was read from JSON: Python's dict with names for keys, in the order in which they were put in. */
typealias Dict = MutableMap<String, Any?>

fun dictOf(vararg pairs: Pair<String, Any?>): Dict = if (pairs.isEmpty()) LinkedHashMap() else Fields.of(pairs) ?: linkedMapOf(*pairs)

/** To spread one into another: `dictOf(*a.pairs, "x" to 1)` is `{**a, "x": 1}`. */
val Map<String, Any?>.pairs: Array<Pair<String, Any?>> get() = (this as? Fields)?.pairs() ?: entries.map { it.toPair() }.toTypedArray()

/**
 * `{k: v for k, v in this.items() if v or k in always}`: what Python calls true, and these names whatever they have. Python has no name for it. It is here because a
 * comprehension over a row makes a `String` of each of its texts, only to see that it is not empty; this looks at how long it is.
 */
fun Map<String, Any?>.trueOnes(vararg always: String): Dict = (this as? Fields)?.trueOnes(always) ?: filterTo(LinkedHashMap()) { (k, v) -> truthy(v) || k in always }

/** `{**this, ...}` */
fun Map<String, Any?>.with(vararg more: Pair<String, Any?>): Dict = (if (this is Fields) copy(more.size) else LinkedHashMap(this)).apply { putAll(more) }

/** `d.get(key, otherwise)`: what is there, also when it is null. */
fun <K, V> Map<K, V>.get(key: K, otherwise: V): V = if (containsKey(key)) getValue(key) else otherwise

/** `d.pop(key)`: KeyError when it is not there. */
fun <K, V> MutableMap<K, V>.pop(key: K): V = if (containsKey(key)) remove(key) as V else throw KeyError(repr(key))

fun <K, V> MutableMap<K, V>.pop(key: K, otherwise: V): V = if (containsKey(key)) remove(key) as V else otherwise

@JvmName("popOrNull")
fun <K, V> MutableMap<K, V>.pop(key: K, otherwise: Nothing?): V? = remove(key)

private fun Map<String, Any?>.there(key: String): Any = if (containsKey(key)) get(key) ?: throw TypeError("'$key' is None") else throw KeyError("'$key'")

private fun wrong(key: String, v: Any?, kind: String): Nothing = throw TypeError("'$key' is no $kind: ${repr(v)}")

fun Map<String, Any?>.str(key: String): String = there(key).let { it as? String ?: wrong(key, it, "text") }

fun Map<String, Any?>.int(key: String): Int = there(key).let { if (it is Boolean || it is Number && it !is Double) int(it) else wrong(key, it, "whole number") }

fun Map<String, Any?>.long(key: String): Long = if (this is Fields) wholeAt(key).let { if (it >= 0) whole(it) else longOf(key) } else longOf(key)

private fun Map<String, Any?>.longOf(key: String): Long = there(key).let { if (it is Boolean || it is Number && it !is Double) long(it) else wrong(key, it, "whole number") }

fun Map<String, Any?>.num(key: String): Double = there(key).let { (it as? Number)?.toDouble() ?: wrong(key, it, "number") }

fun Map<String, Any?>.flag(key: String): Boolean = if (containsKey(key)) truthy(get(key)) else throw KeyError("'$key'")

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.dict(key: String): Dict = there(key).let { it as? Dict ?: wrong(key, it, "dict") }

@Suppress("UNCHECKED_CAST")
fun <T> Map<String, Any?>.list(key: String): MutableList<T> = there(key).let { it as? MutableList<T> ?: (it as? Collection<T>)?.toMutableList() ?: wrong(key, it, "list") }

/** What a loop over `x` takes in Python: of a text its letters, of a map its names. */
fun iterated(x: Any?): MutableList<Any?> =
    when (x) {
        is String -> x.chars_.toMutableList()
        is Map<*, *> -> x.keys.toMutableList()
        is Iterable<*> -> x.toMutableList()
        else -> throw TypeError("'${traceback.kindName(x)}' object is not iterable")
    }

/** `d.get(key, otherwise)`, as a value of that kind. */
fun Map<String, Any?>.str(key: String, otherwise: String): String = if (containsKey(key)) str(key) else otherwise

fun Map<String, Any?>.int(key: String, otherwise: Int): Int = if (containsKey(key)) int(key) else otherwise

fun Map<String, Any?>.long(key: String, otherwise: Long): Long = if (containsKey(key)) long(key) else otherwise

fun Map<String, Any?>.num(key: String, otherwise: Double): Double = if (containsKey(key)) num(key) else otherwise

fun Map<String, Any?>.flag(key: String, otherwise: Boolean): Boolean = if (containsKey(key)) flag(key) else otherwise

fun Map<String, Any?>.dict(key: String, otherwise: Dict): Dict = if (containsKey(key)) dict(key) else otherwise

fun Map<String, Any?>.strOrNull(key: String): String? = if (get(key) == null) null else str(key)

fun Map<String, Any?>.intOrNull(key: String): Int? = if (get(key) == null) null else int(key)

fun Map<String, Any?>.longOrNull(key: String): Long? = if (get(key) == null) null else long(key)

fun Map<String, Any?>.numOrNull(key: String): Double? = if (get(key) == null) null else num(key)

fun Map<String, Any?>.dictOrNull(key: String): Dict? = if (get(key) == null) null else dict(key)

fun <T> Map<String, Any?>.listOrNull(key: String): MutableList<T>? = if (get(key) == null) null else list(key)

// ── true, equal, or ──

/** What `if x:` asks in Python. */
fun truthy(x: Any?): Boolean =
    when (x) {
        null -> false
        is Boolean -> x
        is Double -> x != 0.0
        is Number -> x.toLong() != 0L
        is CharSequence -> x.isNotEmpty()
        is Collection<*> -> x.isNotEmpty()
        is Map<*, *> -> x.isNotEmpty()
        is ByteArray -> x.isNotEmpty()
        is Array<*> -> x.isNotEmpty()
        else -> true
    }

/** `a or b`: b is only worked out when a is not true in Python's sense. */
inline infix fun <T> T?.or(other: () -> T): T = if (truthy(this)) this!! else other()

/** `a == b` between values of any kind, as Python has it: 1 is 1.0 and true, maps and lists by what is in them, a pair is a list of two. */
fun eq(a: Any?, b: Any?): Boolean = eq(a, b, 0)

private fun eq(a: Any?, b: Any?, level: Int): Boolean {
    if (a === b) return !(a is Double && a.isNaN())
    if (a == null || b == null) return false
    if (a is String && b is String) return a == b
    val x = number(a)
    val y = number(b)
    if (x != null && y != null) return if (x is Double || y is Double) x.toDouble() == y.toDouble() else x.toLong() == y.toLong()
    if (x != null || y != null) return false
    if (level > DEEPEST) throw RecursionError("maximum recursion depth exceeded in comparison")
    val next = level + 1
    if (a is Map<*, *> && b is Map<*, *>) {
        if (a.size != b.size) return false
        for ((k, v) in a) if (if (b.containsKey(k)) !eq(v, b[k], next) else b.entries.none { eq(it.key, k, next) && eq(it.value, v, next) }) return false
        return true
    }
    if (a is Set<*> && b is Set<*>) return a.size == b.size && a.all { v -> v in b || b.any { eq(it, v, next) } }
    val p = row(a)
    val q = row(b)
    if (p != null && q != null) return p.size == q.size && p.indices.all { eq(p[it], q[it], next) }
    return a == b
}

private fun number(x: Any): Number? = if (x is Boolean) (if (x) 1 else 0) else x as? Number

private fun row(x: Any): List<Any?>? =
    when (x) {
        is Pair<*, *> -> listOf(x.first, x.second)
        is Triple<*, *, *> -> listOf(x.first, x.second, x.third)
        is List<*> -> x
        is ByteArray -> x.asList()
        is Array<*> -> x.asList()
        else -> null
    }

// ── numbers ──

/** `int(x)`. What does not fit in an Int is a ValueError: `long` then. */
fun int(x: Any?): Int = whole(x) { ValueError("${repr(x)} does not fit in an Int") }.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else throw ValueError("$it does not fit in an Int") }

/** `int(x)`. What does not fit in a Long is an OverflowError, as when Python gives such a number to SQLite. */
fun long(x: Any?): Long = whole(x) { OverflowError("${repr(x)} does not fit in a Long") }

/** `int(x)` of a number from outside that is limited or compared after it: the nearest Int, where it does not fit. */
fun nearInt(x: Any?): Int = nearLong(x).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

/** The same with a Long. */
fun nearLong(x: Any?): Long = whole(x, null)

/** `beyond`: what is thrown for a number that fits in no Long; null: it is the nearest that does. */
private fun whole(x: Any?, beyond: (() -> Exception)?): Long {
    fun ends(low: Boolean): Long = if (beyond != null) throw beyond() else if (low) Long.MIN_VALUE else Long.MAX_VALUE
    fun of(d: Double): Long = if (d >= -9.223372036854775808E18 && d < 9.223372036854775808E18) d.toLong() else ends(d < 0)
    return when (x) {
        is Int -> x.toLong()
        is Long -> x
        is Boolean -> if (x) 1 else 0
        is Double ->
            if (x.isNaN()) throw ValueError("cannot convert float NaN to integer")
            else if (x.isInfinite()) throw OverflowError("cannot convert float infinity to integer")
            else of(x)
        is Number -> if (x.toDouble() in -9e18..9e18) x.toLong() else ends(x.toDouble() < 0) // JSON's, which are none of the above only beyond a Long
        is String -> {
            val t = plainDigits(x.strip())
            if (!WHOLE.matches(t)) throw ValueError("invalid literal for int() with base 10: ${repr(x)}")
            t.replace("_", "").let { it.toLongOrNull() ?: ends(it.startsWith("-")) }
        }
        else -> throw TypeError("int() argument must be a string, a bytes-like object or a real number, not '${traceback.kindName(x)}'")
    }
}

private val WHOLE = Regex("""[+-]?[0-9]+(_[0-9]+)*""")
private val POINT = Regex("""[+-]?([0-9]+(_[0-9]+)*\.?([0-9]+(_[0-9]+)*)?|\.[0-9]+(_[0-9]+)*)([eE][+-]?[0-9]+(_[0-9]+)*)?""")

/** The digits of every script count, as Python has it: "٣" is 3. "²" is no digit. */
private fun plainDigits(x: String): String {
    if (x.all { it < '\u0080' }) return x
    return x.chars_.joinToString("") { c ->
        val n = if (c.length == 1) c[0].digitToIntOrNull() else (0x10000 + ((c[0].code - 0xD800) shl 10) + (c[1].code - 0xDC00)).let { p -> ZEROS.firstOrNull { p - it in 0..9 }?.let { p - it } }
        n?.toString() ?: c
    }
}

/** The digit 0 of each script beyond the first 65 thousand characters. */
private val ZEROS =
    listOf(
        0x104A0, 0x10D30, 0x10D40, 0x11066, 0x110F0, 0x11136, 0x111D0, 0x112F0, 0x11450, 0x114D0, 0x11650, 0x116C0, 0x116D0, 0x116DA, 0x11730, 0x118E0, 0x11950,
        0x11BF0, 0x11C50, 0x11D50, 0x11DA0, 0x11F50, 0x16130, 0x16A60, 0x16AC0, 0x16B50, 0x16D70, 0x1CCF0, 0x1D7CE, 0x1D7D8, 0x1D7E2, 0x1D7EC, 0x1D7F6, 0x1E140,
        0x1E2F0, 0x1E4F0, 0x1E5F1, 0x1E950, 0x1FBF0,
    )

fun float(x: Any?): Double =
    when (x) {
        is Number -> x.toDouble()
        is Boolean -> if (x) 1.0 else 0.0
        is String -> {
            val t = plainDigits(x.strip()).lowercase()
            when {
                POINT.matches(t) -> t.replace("_", "").toDouble()
                t.trimStart('+', '-') in listOf("inf", "infinity") && t.length - t.trimStart('+', '-').length < 2 -> if (t[0] == '-') Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
                t.trimStart('+', '-') == "nan" && t.length < 5 -> Double.NaN
                else -> throw ValueError("could not convert string to float: ${repr(x)}")
            }
        }
        else -> throw TypeError("float() argument must be a string or a real number, not '${traceback.kindName(x)}'")
    }

/** `round(x)`: a half goes to the even one, as in Python. */
fun round(x: Double): Long = long(kotlin.math.round(x))

fun round(x: Double, digits: Int): Double = roundOf(x, digits)

/** `a / b`: always with what is behind the point. */
fun truediv(a: Number, b: Number): Double = if (b.toDouble() == 0.0) throw ZeroDivisionError("division by zero") else a.toDouble() / b.toDouble()

// ── errors ──

typealias ValueError = IllegalArgumentException

typealias KeyError = NoSuchElementException

typealias TypeError = ClassCastException

typealias AttributeError = NullPointerException

typealias IndexError = IndexOutOfBoundsException

typealias ZeroDivisionError = ArithmeticException

typealias RuntimeError = RuntimeException

/** No thread can be started. Its own class, as `RuntimeError` is the parent of most errors here. */
class NoThread : RuntimeError("can't start new thread")

/** Something holds itself, or too much is in one another. Said well before the stack is full: see `json`. */
open class RecursionError(words: String = "maximum recursion depth exceeded") : RuntimeError(words)

/** What the system refuses. `base` makes one of these of all that Java says there; `strerror` is without the file's name, `errno` as in `errno`. */
open class OSError(val errno: Int?, words: String?, val filename: String? = null, cause: Throwable? = null) :
    Exception(if (errno == null) words else "[Errno $errno] $words" + if (filename == null) "" else ": ${repr(filename)}", cause) {
    /** The system's words; null, as in Python, for an error that was made of words alone. */
    val strerror: String? = if (errno == null) null else words

    constructor(words: String = "") : this(null, words)
}

open class FileNotFoundError(errno: Int? = 2, strerror: String? = "No such file or directory", filename: String? = null) : OSError(errno, strerror, filename)

open class FileExistsError(errno: Int? = 17, strerror: String? = "File exists", filename: String? = null) : OSError(errno, strerror, filename)

open class PermissionError(errno: Int? = 13, strerror: String? = "Permission denied", filename: String? = null) : OSError(errno, strerror, filename)

open class NotADirectoryError(errno: Int? = 20, strerror: String? = "Not a directory", filename: String? = null) : OSError(errno, strerror, filename)

open class IsADirectoryError(errno: Int? = 21, strerror: String? = "Is a directory", filename: String? = null) : OSError(errno, strerror, filename)

open class ProcessLookupError(errno: Int? = 3, strerror: String? = "No such process", filename: String? = null) : OSError(errno, strerror, filename)

open class ChildProcessError(errno: Int? = 10, strerror: String? = "No child processes", filename: String? = null) : OSError(errno, strerror, filename)

open class TimeoutError(words: String = "timed out") : OSError(null, words)

open class ConnectionError(errno: Int? = null, strerror: String? = "connection error") : OSError(errno, strerror)

open class ConnectionRefusedError(strerror: String? = "Connection refused") : ConnectionError(errno.ECONNREFUSED, strerror)

open class ConnectionResetError(strerror: String? = "Connection reset by peer") : ConnectionError(errno.ECONNRESET, strerror)

open class BrokenPipeError(strerror: String? = "Broken pipe") : ConnectionError(32, strerror)

open class EOFError(words: String = "") : Exception(words)

/** Ends the program, or the work: caught by nobody who catches an Exception. */
open class BaseException(words: String? = null) : Error(words)

class KeyboardInterrupt : BaseException()

class SystemExit(val code: Any? = null) : BaseException(code?.toString())

/** `with contextlib.suppress(E):` */
inline fun <reified E : Throwable> suppress(block: () -> Unit) {
    try {
        block()
    } catch (e: Throwable) {
        if (e !is E) throw e
    }
}

/** What `with x:` works on. `exit` is told what went wrong, and says true when it is not to go further. */
interface With<T> {
    fun enter(): T

    fun exit(error: Throwable?): Boolean
}

inline fun <T, R> with_(what: With<T>, block: (T) -> R): R? {
    val x = what.enter()
    var ended = false
    try {
        val r = block(x)
        return r
    } catch (e: Throwable) {
        ended = true
        if (!what.exit(e)) throw e
        return null
    } finally {
        if (!ended) what.exit(null)
    }
}

// ── texts ──

/** `len(x)`: of a text, its characters as people count them, also those beyond the first 65 thousand. */
fun len(x: String): Int = pointsIn(x, 0, x.length)

fun len(x: Collection<*>): Int = x.size

fun len(x: Map<*, *>): Int = x.size

fun len(x: ByteArray): Int = x.size

/** `str(x)`. */
fun str(x: Any?): String = s(x)

/** A value as Python writes it into a text. */
fun s(x: Any?): String =
    when (x) {
        null -> "None"
        is String -> x
        is Throwable -> if (x is KeyError) repr(x.message ?: "").let { if (x.message?.startsWith("'") == true) x.message!! else it } else x.message ?: ""
        else -> repr(x)
    }

fun repr(x: Any?): String =
    when (x) {
        is String -> quoted(x)
        is Double -> reprOf(x)
        else -> buildString { repr(this, x, 0) }
    }

/** One step for each level, and an end to them: a full stack would end the whole program where there is no Java. */
private fun repr(out: StringBuilder, x: Any?, level: Int) {
    if (level > DEEPEST) throw RecursionError("maximum recursion depth exceeded while getting the repr of an object")
    fun all(items: Collection<Any?>, begin: Char, end: Char, pairs: Boolean) {
        out.append(begin)
        var first = true
        for (v in items) {
            if (!first) out.append(", ")
            first = false
            if (pairs && v is Map.Entry<*, *>) {
                repr(out, v.key, level + 1)
                out.append(": ")
                repr(out, v.value, level + 1)
            } else {
                repr(out, v, level + 1)
            }
        }
        out.append(end)
    }
    when (x) {
        null -> out.append("None")
        true -> out.append("True")
        false -> out.append("False")
        is Double -> out.append(reprOf(x))
        is String -> out.append(quoted(x))
        is ByteArray -> {
            out.append("b'")
            for (b in x) {
                val n = b.toInt() and 255
                when {
                    n == 39 || n == 92 -> out.append('\\').append(n.toChar())
                    n in 32..126 -> out.append(n.toChar())
                    n == 10 -> out.append("\\n")
                    n == 13 -> out.append("\\r")
                    n == 9 -> out.append("\\t")
                    else -> out.append("\\x").append(n.toString(16).padStart(2, '0'))
                }
            }
            out.append('\'')
        }
        is Pair<*, *> -> all(listOf(x.first, x.second), '(', ')', false)
        is Triple<*, *, *> -> all(listOf(x.first, x.second, x.third), '(', ')', false)
        is Map<*, *> -> all(x.entries, '{', '}', true)
        is Set<*> -> if (x.isEmpty()) out.append("set()") else all(x, '{', '}', false)
        is Collection<*> -> all(x, '[', ']', false)
        else -> out.append(x.toString())
    }
}

/** How deep values may stand in each other, here and in [eq]. `json` reads 1000 levels at most. */
private const val DEEPEST = 1100

private fun quoted(x: String): String {
    val mark = if ('\'' in x && '"' !in x) '"' else '\''
    if (x.all { it in ' '..'~' && it != mark && it != '\\' }) return "$mark$x$mark"
    return buildString(x.length + 2) {
        append(mark)
        for (c in x.chars_) {
            val n = if (c.length == 2) 0x10000 + ((c[0].code - 0xD800) shl 10) + (c[1].code - 0xDC00) else c[0].code
            when {
                c[0] == mark || c == "\\" -> append('\\').append(c)
                c == "\n" -> append("\\n")
                c == "\r" -> append("\\r")
                c == "\t" -> append("\\t")
                c.isprintable() -> append(c)
                n < 0x100 -> append("\\x").append(n.toString(16).padStart(2, '0'))
                n < 0x10000 -> append("\\u").append(n.toString(16).padStart(4, '0'))
                else -> append("\\U").append(n.toString(16).padStart(8, '0'))
            }
        }
        append(mark)
    }
}

private val SPEC = Regex("""(?:(.)?([<>^=]))?([+\- ])?(0)?(\d+)?([,_])?(?:\.(\d+))?([a-zA-Z%])?""")

/** The few that are written in the server, each read once. */
@kotlin.concurrent.Volatile private var specs: Map<String, List<String>> = emptyMap()

private fun partsOf(spec: String): List<String> =
    specs[spec]
        ?: (SPEC.matchEntire(spec) ?: throw ValueError("Invalid format specifier '$spec'")).groupValues.drop(1).also { if (specs.size < 100) specs = specs + (spec to it) }

/** `format(x, spec)`, which is `f"{x:spec}"`. */
fun f(x: Any?, spec: String): String {
    if (spec == "x" && (x is Int || x is Long)) return (x as Number).toLong().toString(16)
    val (fill, align, plus, zero, width, comma, digits, kind) = partsOf(spec)
    var text =
        when {
            x is Double || kind in listOf("f", "F", "e", "E", "g", "G", "%") && x is Number -> formatOf((x as Number).toDouble(), digits.toIntOrNull(), kind)
            x is Number -> if (kind == "x") x.toLong().toString(16) else if (kind == "X") x.toLong().toString(16).uppercase() else if (kind == "b") x.toLong().toString(2) else x.toString()
            else -> s(x).let { if (digits.isEmpty()) it else it.cut(0, digits.toInt()) }
        }
    if (x is Number && comma.isNotEmpty()) {
        val whole = text.takeWhile { it in "-0123456789" }
        text = whole.reversed().chunked(3).joinToString(comma).reversed().replace("-$comma", "-") + text.substring(whole.length)
    }
    if (x is Number && plus.isNotEmpty() && plus != "-" && !text.startsWith("-")) text = plus + text
    val w = width.toIntOrNull() ?: 0
    if (zero.isNotEmpty() && align.isEmpty() && x is Number) return if (text[0] in "+- ") text[0] + text.substring(1).padStart(w - 1, '0') else text.padStart(w, '0')
    val c = if (fill.isEmpty()) ' ' else fill[0]
    return when (align.ifEmpty { if (x is Number) ">" else "<" }) {
        "<" -> text.padEnd(w, c)
        "^" -> (w - text.length).coerceAtLeast(0).let { c.toString().repeat(it / 2) + text + c.toString().repeat(it - it / 2) }
        else -> text.padStart(w, c)
    }
}

/** `x[from:to]`, as forgiving as Python's: from the end when below 0, and never beyond it. */
fun String.cut(from: Int = 0, to: Int? = null): String {
    // no more is looked at than what is cut off or kept: nothing counts the whole text
    val a = if (from >= 0) onwards(0, from) else backwards(length, from)
    val b = if (to == null) length else if (to < 0) backwards(length, to) else if (from < 0) onwards(0, to) else if (to <= from) a else onwards(a, to - from)
    return if (b <= a) "" else if (a == 0 && b == length) this else substring(a, b)
}

/** The place that is `points` characters further on, or the end. */
private fun String.onwards(at: Int, points: Int): Int {
    val most = if (points >= length - at) length else at + points
    var i = at
    while (i < most && !isHigh(this[i])) i++
    if (i == most) return most
    var left = points - (i - at)
    while (left > 0 && i < length) {
        i += widthOf(pointAt(this, i))
        left--
    }
    return i
}

/** The place that is so many characters (below 0) before this one, or the beginning. */
private fun String.backwards(at: Int, points: Int): Int {
    var left = -points.toLong()
    var i = at
    while (left > 0 && i > 0) {
        i -= if (i > 1 && isLow(this[i - 1]) && isHigh(this[i - 2])) 2 else 1
        left--
    }
    return i
}

/** The first or the second half of a character beyond the first 65 thousand. */
internal fun isHigh(c: Char): Boolean = c.code and 0xfc00 == 0xd800

internal fun isLow(c: Char): Boolean = c.code and 0xfc00 == 0xdc00

fun <T> List<T>.cut(from: Int = 0, to: Int? = null): MutableList<T> = ends(from, to, size).let { (a, b) -> subList(a, b).toMutableList() }

fun ByteArray.cut(from: Int = 0, to: Int? = null): ByteArray = ends(from, to, size).let { (a, b) -> copyOfRange(a, b) }

/** `del x[from:to]` */
fun <T> MutableList<T>.delCut(from: Int = 0, to: Int? = null) = ends(from, to, size).let { (a, b) -> subList(a, b).clear() }

private fun ends(from: Int, to: Int?, n: Int): Pair<Int, Int> {
    val a = (if (from < 0) from + n else from).coerceIn(0, n)
    val b = (if (to == null) n else if (to < 0) to + n else to).coerceIn(0, n)
    return a to maxOf(a, b)
}

private fun space(c: Char): Boolean = if (c < '\u0080') c == ' ' || c in '\t'..'\r' || c in '\u001c'..'\u001f' else c == '\u0085' || c.isWhitespace()

private inline fun String.without(begin: Boolean, end: Boolean, those: (Char) -> Boolean): String {
    var from = 0
    var to = length
    if (begin) while (from < to && those(this[from])) from++
    if (end) while (to > from && those(this[to - 1])) to--
    return if (from == 0 && to == length) this else substring(from, to)
}

fun String.strip(chars: String? = null): String = if (chars == null) without(true, true, ::space) else without(true, true) { it in chars }

fun String.lstrip(chars: String? = null): String = if (chars == null) without(true, false, ::space) else without(true, false) { it in chars }

fun String.rstrip(chars: String? = null): String = if (chars == null) without(false, true, ::space) else without(false, true) { it in chars }

/** `x.split()`: the words, whatever is between them. */
fun String.split(): MutableList<String> = words(-1)

/** `x.split(sep, most)`. `sep` null: as above. */
fun String.split(sep: String?, most: Int = -1): MutableList<String> = if (sep == null) words(most) else split(sep, ignoreCase = false, limit = if (most < 0) 0 else most + 1).toMutableList()

private fun String.words(most: Int): MutableList<String> {
    val out = mutableListOf<String>()
    var at = 0
    while (true) {
        while (at < length && space(this[at])) at++
        if (at == length) return out
        if (out.size == most) return out.apply { add(substring(at)) }
        val from = at
        while (at < length && !space(this[at])) at++
        out.add(substring(from, at))
    }
}

fun String.rsplit(sep: String, most: Int): MutableList<String> {
    val out = mutableListOf<String>()
    var rest = this
    while (out.size < most) {
        val at = rest.lastIndexOf(sep)
        if (at < 0) break
        out.add(0, rest.substring(at + sep.length))
        rest = rest.substring(0, at)
    }
    return out.apply { add(0, rest) }
}

fun String.splitlines(): MutableList<String> {
    val lines = mutableListOf<String>()
    var from = 0
    var i = 0
    while (i < length) {
        val c = this[i++]
        if (c !in '\n'..'\r' && c !in '\u001c'..'\u001e' && c != '\u0085' && c != '\u2028' && c != '\u2029') continue
        lines.add(substring(from, i - 1))
        if (c == '\r' && i < length && this[i] == '\n') i++
        from = i
    }
    if (from < length) lines.add(substring(from))
    return lines
}

fun String.partition(sep: String): Triple<String, String, String> = indexOf(sep).let { if (it < 0) Triple(this, "", "") else Triple(substring(0, it), sep, substring(it + sep.length)) }

fun String.rpartition(sep: String): Triple<String, String, String> = lastIndexOf(sep).let { if (it < 0) Triple("", "", this) else Triple(substring(0, it), sep, substring(it + sep.length)) }

fun String.join(parts: Iterable<Any?>): String = parts.joinToString(this) { it as? String ?: throw TypeError("expected str, found ${repr(it)}") }

fun String.lower(): String = plain('A', 'Z', 32) ?: lowered(this)

fun String.upper(): String = plain('a', 'z', -32) ?: uppered(this)

/** With its letters from `first` to `last` as others, when it has those of ASCII only; the text itself, when none of them is in it. Else null. */
private fun String.plain(first: Char, last: Char, by: Int): String? {
    var some = false
    for (i in indices) {
        val c = this[i]
        if (c >= '\u0080') return null
        if (c in first..last) some = true
    }
    return if (some) CharArray(length) { this[it].let { c -> if (c in first..last) c + by else c } }.concatToString() else this
}

/** To compare without large and small letters: ß is ss. */
fun String.casefold(): String = plain('A', 'Z', 32) ?: folded(this)

private inline fun String.each(ask: (Int) -> Boolean): Boolean {
    var i = 0
    while (i < length) {
        val point = pointAt(this, i)
        if (!ask(point)) return false
        i += widthOf(point)
    }
    return i > 0
}

private fun letter(c: Int) = c in 97..122 || c in 65..90

/** Also true of digits that `int` does not take: "²", "①". */
fun String.isdigit(): Boolean = each { if (it < 128) it in 48..57 else kindOf(it) == "Nd" || it >= 0xB2 && DIGITS.any { row -> it in row } }

private val DIGITS =
    listOf(
        0xB2..0xB3, 0xB9..0xB9, 0x1369..0x1371, 0x19DA..0x19DA, 0x2070..0x2070, 0x2074..0x2079, 0x2080..0x2089, 0x2460..0x2468, 0x2474..0x247C, 0x2488..0x2490,
        0x24EA..0x24EA, 0x24F5..0x24FD, 0x24FF..0x24FF, 0x2776..0x277E, 0x2780..0x2788, 0x278A..0x2792, 0x10A40..0x10A43, 0x10E60..0x10E68, 0x11052..0x1105A,
        0x1F100..0x1F10A,
    )

fun String.isalnum(): Boolean = each { if (it < 128) letter(it) || it in 48..57 else kindOf(it).let { k -> k[0] == 'L' || k[0] == 'N' } }

fun String.isprintable(): Boolean = isEmpty() || each { it in 32..126 || kindOf(it) !in NOT_PRINTED }

private val NOT_PRINTED = listOf("Cc", "Cf", "Cs", "Co", "Cn", "Zl", "Zp", "Zs")

/** The characters one by one, as Python's `for c in text`: a text each, whole also beyond the first 65 thousand. */
val String.chars_: List<String> get() = if (any(::isHigh)) pointsOf(this).map(::codePointText) else Signs(this)

/** The same, without a list of them: most are looked through once. */
private class Signs(private val x: String) : AbstractList<String>(), RandomAccess {
    override val size get() = x.length

    override fun get(index: Int): String = codePointText(x[index].code)
}

/** The number of each character of a text. */
internal fun pointsOf(x: String): IntArray {
    val out = IntArray(x.length)
    var n = 0
    var i = 0
    while (i < x.length) {
        out[n] = pointAt(x, i)
        i += widthOf(out[n++])
    }
    return out.copyOf(n)
}

/** Text to bytes. `errors`: "strict", "ignore", "replace" or "surrogateescape". */
fun String.encode(encoding: String = "utf-8", errors: String = "strict"): ByteArray =
    if (encoding == "utf-8" && none { it.isSurrogate() }) encodeToByteArray() else texts.encode(this, encoding, errors)

fun ByteArray.decode(encoding: String = "utf-8", errors: String = "strict"): String = texts.decode(this, encoding, errors)

/** `b"..."`: each character is a byte. */
fun b(x: String): ByteArray = ByteArray(x.length) { x[it].code.toByte() }

open class UnicodeError(words: String) : ValueError(words)

class LookupError(words: String) : Exception(words)

object unicodedata {
    fun normalize(form: String, x: String): String = normalized(form, x)

    /** "Mn", "Lu", "Cc" and the like. */
    fun category(c: String): String = kindOf(pointAt(c, 0))

    /** Not 0 for a mark that stands on the letter before it. */
    fun combining(c: String): Int = combiningOf(pointAt(c, 0))
}

/** What Python's `print` and others are, to be replaced by a test. */
object builtins {
    fun print(vararg x: Any?, sep: String = " ", end: String = "\n", file: Any? = null, flush: Boolean = false) = sys.say(x.joinToString(sep) { s(it) } + end, file)
}

fun print(vararg x: Any?, sep: String = " ", end: String = "\n", file: Any? = null, flush: Boolean = false) = builtins.print(*x, sep = sep, end = end, file = file, flush = flush)

/** `with x:` for what gives nothing to the block, such as `database.lock()`. */
@OptIn(kotlin.contracts.ExperimentalContracts::class)
inline fun <T> With<*>.hold(block: () -> T): T {
    kotlin.contracts.contract { callsInPlace(block, kotlin.contracts.InvocationKind.EXACTLY_ONCE) }
    enter()
    var error: Throwable? = null
    try {
        return block()
    } catch (e: Throwable) {
        error = e
        throw e
    } finally {
        exit(error)
    }
}

/** `x[n]` of a text: a text of one character. */
fun String.at(n: Int): String = cut(n, if (n == -1) null else n + 1).ifEmpty { throw IndexError("string index out of range") }

fun String.count(part: String): Int {
    if (part.isEmpty()) return len(this) + 1
    var n = 0
    var at = indexOf(part)
    while (at >= 0) {
        n++
        at = indexOf(part, at + part.length)
    }
    return n
}

fun String.zfill(n: Int): String = if (length < n && isNotEmpty() && this[0] in "+-") this[0] + substring(1).padStart(n - 1, '0') else padStart(n, '0')

/** `a & b` and `a | b` of sets and of dicts. */
infix fun <T> Set<T>.and(other: Collection<T>): MutableSet<T> = filterTo(mutableSetOf()) { it in other }

infix fun <T> Set<T>.or(other: Collection<T>): MutableSet<T> = (this + other).toMutableSet()

infix fun <K, V> Map<K, V>.or(other: Map<K, V>): MutableMap<K, V> = (this + other).toMutableMap()

operator fun <T> List<T>.component6(): T = this[5]

operator fun <T> List<T>.component7(): T = this[6]

operator fun <T> List<T>.component8(): T = this[7]

fun pow(a: Number, b: Number): Double = a.toDouble().pow(b.toDouble())

// ── what is read and written ──

/**
 * Bytes that are read or written one after the other, Python's `IO[bytes]`: an open file, a BytesIO, the two ends of a connection, an answer, what
 * a program says. Who is one gives what it can. What it cannot fails.
 */
interface BinaryIO : Iterable<ByteArray> {
    val closed: Boolean get() = false

    /** All that is left when `n` is below 0. Empty: the end. */
    fun read(n: Int = -1): ByteArray = throw OSError("read")

    /** What is there already, or what one look brings. */
    fun read1(n: Int = -1): ByteArray = read(n)

    fun readline(limit: Int = -1): ByteArray = throw OSError("readline")

    fun write(b: ByteArray): Int = throw OSError("write")

    fun seek(pos: Long, whence: Int = 0): Long = throw OSError("seek")

    fun flush() {}

    fun fileno(): Int = throw OSError("fileno")

    fun close() {}

    /** Its lines. */
    override fun iterator(): Iterator<ByteArray> = generateSequence { readline().takeIf { it.isNotEmpty() } }.iterator()
}

/** No interface of this name: its file would be that of `object io` on a disk that takes large and small letters for the same. */
typealias IO = BinaryIO

/** `text % values`: one value, a Pair, a Triple or a List of them; a Map for `%(name)s`. */
operator fun String.rem(values: Any?): String {
    val all = if (values is Pair<*, *>) values.toList() else if (values is Triple<*, *, *>) values.toList() else values as? List<*> ?: listOf(values)
    var n = 0
    val said = PERCENT.replace(this) { m ->
        val (name, align, width, digits, kind) = m.destructured
        if (kind == "%") return@replace "%"
        val x = if (name.isNotEmpty()) (values as Map<*, *>)[name] else if (n < all.size) all[n++] else throw TypeError("not enough arguments for format string")
        val text = when (kind) {
            "s" -> s(x).let { if (digits.isEmpty()) it else it.cut(0, digits.toInt()) }
            "r" -> repr(x).let { if (digits.isEmpty()) it else it.cut(0, digits.toInt()) }
            "d", "i" -> if (x is Number || x is Boolean) long(x).toString() else throw TypeError("%$kind format: a real number is required, not ${repr(x)}")
            "x", "X" -> f(x, kind)
            else -> f(float(x), (if (digits.isEmpty()) ".6" else ".$digits") + kind)
        }
        if ('-' in align) text.padEnd(width.toIntOrNull() ?: 0) else if ('0' in align && kind !in "sr") f(x, (if (digits.isEmpty()) "0$width" else "0$width.$digits") + (if (kind == "i") "d" else kind)) else text.padStart(width.toIntOrNull() ?: 0)
    }
    if (values !is Map<*, *> && n < all.size) throw TypeError("not all arguments converted during string formatting")
    return said
}

private val PERCENT = Regex("""%(?:\((\w+)\))?([-0+ #]*)(\d+)?(?:\.(\d+))?([sridxXfeg%])""")

fun String.startsWith(any: Collection<String>): Boolean = any.any { startsWith(it) }

fun String.endsWith(any: Collection<String>): Boolean = any.any { endsWith(it) }

fun String.isascii(): Boolean = all { it.code < 128 }

fun String.isalpha(): Boolean = each { if (it < 128) letter(it) else kindOf(it)[0] == 'L' }

fun String.isdecimal(): Boolean = each { if (it < 128) it in 48..57 else kindOf(it) == "Nd" }

fun String.ljust(n: Int, fill: String = " "): String = padEnd(n, fill[0])

fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

/** A byte as Python reads it: 0 to 255. */
fun ByteArray.at(n: Int): Int = this[if (n < 0) size + n else n].toInt() and 255

object bytes {
    fun fromhex(x: String): ByteArray {
        val t = x.filter { it !in " \t\n\r" }
        if (t.length % 2 != 0 || t.any { it.digitToIntOrNull(16) == null }) throw ValueError("non-hexadecimal number found in fromhex() arg")
        return ByteArray(t.length / 2) { t.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}

object int {
    /** `int.from_bytes`: up to 8 bytes, as a Long. */
    fun fromBytes(x: ByteArray, order: String = "big", signed: Boolean = false): Long {
        if (x.size > 8) throw ValueError("more than 8 bytes")
        var n = 0L
        for (b in if (order == "big") x.asIterable() else x.reversed()) n = (n shl 8) or (b.toLong() and 255)
        return if (signed && x.size < 8 && x.isNotEmpty() && n shr (8 * x.size - 1) != 0L) n - (1L shl (8 * x.size)) else n
    }
}

/** `n.to_bytes(size, order)` */
fun Number.toBytes(size: Int, order: String = "big"): ByteArray = ByteArray(size) { (toLong() shr (8 * it)).toByte() }.let { if (order == "big") it.reversedArray() else it }

@Suppress("UNCHECKED_CAST")
inline fun <K, V, A, B> Map<K, V>.associate(made: (Map.Entry<K, V>) -> Pair<A, B>): Map<A, B> {
    val out = Anew(this)
    for (e in entries) made(e).let { (a, b) -> out.put(e, a, b) }
    return out.done() as Map<A, B>
}

/** As Kotlin's own; of a row, a row again, and no map of its own for each track of a library. */
inline fun <V> Map<String, V>.filter(predicate: (Map.Entry<String, V>) -> Boolean): Map<String, V> {
    val row = copyOfRow(this)
    val out = row ?: LinkedHashMap()
    for (e in entries) if (predicate(e)) { if (row == null) out[e.key] = e.value } else if (row != null) out.remove(e.key)
    return out
}

@Suppress("UNCHECKED_CAST")
fun <K, V> Map<out K, V>.toMutableMap(): MutableMap<K, V> = (this as? Fields)?.copy() as MutableMap<K, V>? ?: LinkedHashMap(this)

@PublishedApi
@Suppress("UNCHECKED_CAST")
internal fun <V> copyOfRow(x: Map<String, V>): MutableMap<String, V>? = (x as? Fields)?.copy() as MutableMap<String, V>?

@PublishedApi
internal class Anew(of: Map<*, *>) {
    private val all = Fields.Anew(of as? Fields)

    fun put(of: Map.Entry<*, *>, key: Any?, value: Any?) = all.put(of, key, value)

    fun done(): Map<*, *> = all.done()
}

/** `b"".join(parts)`, in one pass. */
fun ByteArray.join(parts: Iterable<ByteArray>): ByteArray {
    val all = parts as? Collection<ByteArray> ?: parts.toList()
    val out = ByteArray(int(all.sumOf { it.size.toLong() } + size.toLong() * maxOf(0, all.size - 1)))
    var at = 0
    for ((n, part) in all.withIndex()) {
        if (n > 0) at = size.also { copyInto(out, at) } + at
        part.copyInto(out, at)
        at += part.size
    }
    return out
}

/** `iter(read, end)`: what `read` gives, again and again, until it gives `end`. */
fun iter(read: () -> ByteArray, end: ByteArray): Iterable<ByteArray> = Iterable { generateSequence { read().takeUnless { it.contentEquals(end) } }.iterator() }

/** `a % b` and `a // b` with what is behind the point: as Python works them out, and not by rounding `a / b`, which is one too high just under a multiple. */
fun Double.mod(other: Number): Double {
    val b = other.toDouble()
    if (b == 0.0) throw ZeroDivisionError("float modulo by zero")
    val rest = this % b
    return if (rest == 0.0) 0.0.withSign(b) else if ((b < 0) != (rest < 0)) rest + b else rest
}

fun Double.floorDiv(other: Number): Double {
    val b = other.toDouble()
    if (b == 0.0) throw ZeroDivisionError("float floor division by zero")
    val rest = this % b
    var times = (this - rest) / b
    if (rest != 0.0 && (b < 0) != (rest < 0)) times -= 1.0
    if (times == 0.0) return 0.0.withSign(this / b)
    return kotlin.math.floor(times).let { if (times - it > 0.5) it + 1.0 else it }
}

/** `d[key]` where it must be there: Python's words when it is not, which some answers pass on. */
@Suppress("UNCHECKED_CAST")
fun <V> Map<String, V>.getValue(key: String): V = if (containsKey(key)) get(key) as V else throw KeyError("'$key'")

/** `[x] * n` */
operator fun <T> List<T>.times(n: Int): MutableList<T> = MutableList(size * maxOf(0, n)) { this[it % size] }

/** `bytes([1, 2])` */
fun bytes(x: Iterable<Int>): ByteArray = x.map { if (it in 0..255) it.toByte() else throw ValueError("bytes must be in range(0, 256)") }.toByteArray()

/** `"{}:{}".format(a, b)`, `"{0}"`, `"{:.1f}"`, `"{{"`. By name: `format("script" to x)`. */
fun String.format(vararg given: Any?): String {
    val out = StringBuilder()
    var next = 0
    var i = 0
    while (i < length) {
        val c = this[i]
        if ((c == '{' || c == '}') && i + 1 < length && this[i + 1] == c) {
            out.append(c)
            i += 2
        } else if (c == '{') {
            val end = indexOf('}', i).also { if (it < 0) throw ValueError("expected '}' before end of string") }
            val (name, _, spec) = substring(i + 1, end).partition(":")
            val x =
                when {
                    name.isEmpty() -> given.getOrElse(next++) { throw IndexError("Replacement index ${next - 1} out of range for positional args tuple") }
                    name.isdigit() -> given.getOrElse(int(name)) { throw IndexError("Replacement index $name out of range for positional args tuple") }
                    else -> given.filterIsInstance<Pair<*, *>>().firstOrNull { it.first == name }?.second ?: throw KeyError("'$name'")
                }
            out.append(if (spec.isEmpty()) s(x) else f(x, spec))
            i = end + 1
        } else if (c == '}') {
            throw ValueError("Single '}' encountered in format string")
        } else {
            out.append(c)
            i++
        }
    }
    return out.toString()
}
