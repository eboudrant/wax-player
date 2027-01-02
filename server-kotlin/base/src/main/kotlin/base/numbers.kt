/** Numbers with a point as texts, to the last digit as Python has them: no digit is made up, and a half goes to the even one. */
package base

import kotlin.math.abs
import kotlin.math.withSign

/** The digits of a number above 0, and where the point stands, counted from the first digit: 0.05 is "5" and -1. */
private class Digits(val all: String, val point: Int) {
    /** With `keep` digits from the first on. */
    fun rounded(keep: Int): Digits {
        if (keep >= all.length) return this
        if (keep < 0) return Digits("", point)
        val rest = all.substring(keep)
        val half = rest[0] == '5' && rest.all { it == '0' || it == '5' } && rest.drop(1).all { it == '0' }
        val up = if (half) keep > 0 && (all[keep - 1] - '0') % 2 == 1 else rest[0] >= '5'
        if (!up) return Digits(all.take(keep), point)
        val last = all.take(keep).indexOfLast { it != '9' }
        if (last < 0) return Digits("1", point + 1)
        return Digits(all.take(last) + (all[last] + 1) + "0".repeat(keep - last - 1), point)
    }

    /** With exactly `places` behind the point. */
    fun plain(places: Int): String {
        val r = rounded(point + places)
        val whole = if (r.point <= 0 || r.all.isEmpty()) "0" else r.all.take(r.point).padEnd(r.point, '0')
        val rest = if (r.all.isEmpty()) "" else if (r.point < 0) "0".repeat(-r.point) + r.all else r.all.drop(r.point)
        return if (places <= 0) whole else whole + "." + rest.padEnd(places, '0').take(places)
    }
}

/** What is in the number in truth: 0.1 has 55 digits. */
private fun exact(x: Double): Digits {
    val bits = x.toRawBits()
    val e = (bits shr 52 and 0x7FF).toInt()
    var n = (bits and ((1L shl 52) - 1)) or (if (e == 0) 0 else 1L shl 52)
    var power = (if (e == 0) 1 else e) - 1075
    if (n == 0L) return Digits("", 1)
    while (n and 1 == 0L) {
        n = n shr 1
        power++
    }
    // nine digits in each, the last ones first
    val parts = mutableListOf(n % BILLION, n / BILLION)
    fun times(by: Long) {
        var more = 0L
        for (i in parts.indices) {
            val t = parts[i] * by + more
            parts[i] = t % BILLION
            more = t / BILLION
        }
        if (more > 0) parts.add(more)
    }
    // n * 2^power, or n * 5^-power with the point moved
    var left = abs(power)
    val (one, many) = if (power > 0) 2L to 28 else 5L to 12
    while (left > 0) {
        var by = 1L
        repeat(minOf(left, many)) { by *= one }
        times(by)
        left -= many
    }
    val all = parts.asReversed().joinToString("") { it.toString().padStart(9, '0') }.trimStart('0')
    return Digits(all.trimEnd('0'), all.length - (if (power < 0) -power else 0))
}

private const val BILLION = 1_000_000_000L

/** As few digits as tell it from every other number. [digitsOf] has to find them; but Java gives two where one would do: 4.9E-324. */
private fun shortest(x: Double): Digits {
    val (number, _, power) = digitsOf(x).uppercase().partition("E")
    val (whole, _, rest) = number.partition(".")
    val all = whole + rest
    val first = all.indexOfFirst { it != '0' }
    val d = Digits(all.trimStart('0').trimEnd('0'), whole.length - first + (power.toIntOrNull() ?: 0))
    val one = if (d.all.length == 2) d.rounded(1) else d
    return if (power(one.all, one.point).toDouble() == x) one else d
}

private fun odd(x: Double): String? = if (x.isNaN()) "nan" else if (x.isInfinite()) (if (x > 0) "inf" else "-inf") else null

private fun minus(x: Double) = if (x < 0 || x == 0.0 && 1 / x < 0) "-" else ""

/** "1.5e-07" of the digits "15" and the point at -6. */
private fun power(digits: String, point: Int): String =
    digits.take(1) + (if (digits.length > 1) "." + digits.drop(1) else "") + "e" + (if (point < 1) "-" else "+") + abs(point - 1).toString().padStart(2, '0')

/**
 * For a number that has few digits, as most have (a length in thousandths of a second): `n * 16 + places`, when it is `n` divided by 10 as often as `places`
 * says, and no fewer places would do. -1: to be looked at closely. Up to 15 digits no two such numbers are the same `Double`, so that these are its shortest.
 */
internal fun fewDigits(x: Double): Long {
    if (x == 0.0) return 0
    if (!(x >= 0.001 && x < 1e15)) return -1
    var ten = 1.0
    for (places in 0..6) {
        val y = x * ten
        if (y >= 1e15) return -1
        val n = (y + 0.5).toLong()
        if (n / ten == x) return n * 16 + places
        ten *= 10
    }
    return -1
}

internal fun reprOf(x: Double): String {
    odd(x)?.let { return it }
    if (x == 0.0) return minus(x) + "0.0"
    val few = fewDigits(abs(x))
    if (few >= 0) {
        val places = (few and 15).toInt()
        val all = (few shr 4).toString().padStart(places + 1, '0')
        return minus(x) + all.substring(0, all.length - places) + "." + if (places == 0) "0" else all.substring(all.length - places)
    }
    val size = abs(x)
    if (size >= 0.001 && size < 1e15) {
        // most often these are all its digits, and the point where it belongs
        val said = digitsOf(size)
        val point = said.indexOf('.')
        if (point > 0 && said.none { it == 'E' || it == 'e' }) {
            var end = said.length
            while (end > point + 2 && said[end - 1] == '0') end--
            return minus(x) + said.substring(0, end)
        }
    }
    val d = shortest(size)
    return minus(x) + if (d.point > 16 || d.point < -3) power(d.all, d.point) else d.plain(maxOf(1, d.all.length - d.point))
}

/** `round(x, digits)`. In most cases the number of thousandths, say, is beyond doubt, and so the number nearest to it; near a half the exact digits decide. */
internal fun roundOf(x: Double, digits: Int): Double {
    val size = abs(x)
    if (digits in 0..9 && size < 1e12) {
        val ten = TENS[digits]
        val y = size * ten
        if (y < 1e12) {
            val n = y.toLong()
            val rest = y - n
            if (abs(rest - 0.5) > 0.001) return ((if (rest > 0.5) n + 1 else n) / ten).withSign(x)
        }
    }
    return exactly(x, digits)
}

private val TENS = DoubleArray(10).also { all -> all.indices.fold(1.0) { ten, i -> (ten * 10).also { all[i] = ten } } }

private fun exactly(x: Double, digits: Int): Double = if (x.isNaN() || x.isInfinite()) x else (minus(x) + exact(abs(x)).plain(digits)).toDouble()

/** `format(x, ".3f")`: the 3 and the f. */
internal fun formatOf(x: Double, digits: Int?, kind: String): String {
    odd(x)?.let { return if (kind == "%") "$it%" else if (kind in listOf("E", "F", "G")) it.uppercase() else it }
    return when (kind) {
        "f", "F" -> minus(x) + exact(abs(x)).plain(digits ?: 6)
        "%" -> formatOf(x * 100, digits ?: 6, "f") + "%"
        "e", "E" -> {
            val n = (digits ?: 6) + 1
            val d = exact(abs(x)).rounded(n)
            (minus(x) + power(d.all.padEnd(n, '0').take(n), d.point)).let { if (kind == "E") it.uppercase() else it }
        }
        "g", "G" -> {
            val most = (digits ?: 6).coerceAtLeast(1)
            val d = exact(abs(x)).rounded(most).let { Digits(it.all.trimEnd('0'), it.point) }
            val said = if (x == 0.0) "0" else if (d.point < -3 || d.point > most) power(d.all, d.point) else d.plain(maxOf(0, d.all.length - d.point))
            (minus(x) + said).let { if (kind == "G") it.uppercase() else it }
        }
        else -> {
            if (digits == null) return reprOf(x)
            // as "g", but a whole number keeps its .0, and that counts as a digit
            val most = digits.coerceAtLeast(1)
            val d = exact(abs(x)).rounded(most).let { Digits(it.all.trimEnd('0'), it.point) }
            minus(x) + if (x == 0.0) (if (most == 1) "0e+00" else "0.0") else if (d.point < -3 || d.point > most - 1) power(d.all, d.point) else d.plain(maxOf(1, d.all.length - d.point))
        }
    }
}
