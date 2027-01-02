/** What `time` and `zoneinfo` need of the system: the clocks, and the rules of the time zones, which are files. */
package base

import system.*

internal object sysclock {
    /** Since 1970. */
    fun epochNanos(): Long = s_now(0)

    /** From any start, never back. */
    fun steadyNanos(): Long = s_now(1)

    private val nobody = Own<Gate>()

    /** Ends early when a signal came. */
    fun sleep(nanos: Long) {
        val gate = nobody.value ?: Gate().also { nobody.value = it }
        gate.enter()
        try {
            gate.await(nanos)
        } finally {
            gate.leave()
        }
    }
}

/** One zone: what it says at a moment, given in seconds since 1970. */
internal class Zone private constructor(private val at: LongArray, private val kinds: IntArray, private val all: List<Kind>, private val later: Later?) {
    private class Kind(val offset: Int, val dst: Boolean, val name: String)

    /** The first kind counts for what is before every change. */
    private fun kind(moment: Long): Kind {
        if (at.isEmpty() || moment < at[0]) return if (at.isEmpty() && later != null) later.kind(moment) else all.firstOrNull { !it.dst } ?: all[0]
        if (moment >= at.last() && later != null) return later.kind(moment)
        var low = 0
        var high = at.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (at[mid] <= moment) low = mid else high = mid - 1
        }
        return all[kinds[low]]
    }

    /** Seconds east of Greenwich. */
    fun offsetAt(epochSecond: Long): Int = kind(epochSecond).offset

    fun isDst(epochSecond: Long): Boolean = kind(epochSecond).dst

    fun abbreviation(epochSecond: Long): String = kind(epochSecond).name

    /** The rule for the years after the last change that is written down: "CET-1CEST,M3.5.0,M10.5.0/3". */
    private class Later(val usual: Kind, val summer: Kind?, val from: List<Int>, val to: List<Int>) {
        /** When in this year, in seconds of a clock that shows the usual or the summer's time. */
        private fun change(year: Long, rule: List<Int>): Long {
            val (kind, a, b, c, time) = rule
            val first = days(year, 1)
            val leap = days(year + 1, 1) - first == 366L
            val day = when (kind) {
                0 -> first + a - 1 + (if (leap && a >= 60) 1 else 0) // J: the 29th of February is never counted
                1 -> first + a
                else -> {
                    val month = days(year, a)
                    val end = if (a == 12) days(year + 1, 1) else days(year, a + 1)
                    val day = month + (c - (month + 4).mod(7L)).mod(7L) + (b - 1) * 7
                    if (day >= end) day - 7 else day
                }
            }
            return day * 86400 + time
        }

        fun kind(moment: Long): Kind {
            if (summer == null) return usual
            val year = yearOf(moment + usual.offset)
            val a = change(year, from) - usual.offset
            val b = change(year, to) - summer.offset
            val inside = if (a < b) moment in a until b else moment >= a || moment < b
            return if (inside) summer else usual
        }

        private fun days(year: Long, month: Int): Long {
            val y = if (month <= 2) year - 1 else year
            val era = y.floorDiv(400L)
            val yoe = y - era * 400
            return era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + (153 * ((month + 9) % 12) + 2) / 5 - 719468
        }

        private fun yearOf(seconds: Long): Long {
            val days = seconds.floorDiv(86400L)
            var year = 1970 + days.floorDiv(366L)
            while (days(year + 1, 1) <= days) year++
            return year
        }
    }

    companion object {
        private val PLACES = listOf("/usr/share/zoneinfo", "/usr/lib/zoneinfo", "/usr/share/lib/zoneinfo", "/etc/zoneinfo")
        private val kept = SharedMap<String, Zone>()

        fun system(): Zone = read("/etc/localtime") ?: fixed(0, "UTC")

        fun named(name: String): Zone? {
            if (name.isEmpty() || name.split('/').any { it == ".." || it == "." } || '\u0000' in name) return null
            return kept[name] ?: (if (name.startsWith("/")) read(name) else PLACES.firstNotNullOfOrNull { read("$it/$name") })?.also { kept[name] = it }
        }

        /** Always the same distance; without a `name` it calls itself by the distance. */
        fun fixed(seconds: Int, name: String = ""): Zone {
            val n = kotlin.math.abs(seconds)
            fun two(x: Int) = x.toString().padStart(2, '0')
            val said = name.ifEmpty { if (seconds == 0) "Z" else (if (seconds < 0) "-" else "+") + two(n / 3600) + ":" + two(n / 60 % 60) + (if (n % 60 != 0) ":" + two(n % 60) else "") }
            return Zone(LongArray(0), IntArray(0), listOf(Kind(seconds, false, said)), null)
        }

        private fun read(path: String): Zone? =
            try {
                Path(path).readBytes().let { if (it.size > 44 && it.decodeToString(0, 4) == "TZif") of(it) else null }
            } catch (e: OSError) {
                null
            }

        /** RFC 8536. */
        private fun of(b: ByteArray): Zone {
            fun number(at: Int, size: Int): Long = (0 until size).fold(0L) { n, i -> (n shl 8) or (b[at + i].toLong() and 255) }.let { if (size == 4) it.toInt().toLong() else it }
            fun counts(at: Int) = IntArray(6) { number(at + 20 + 4 * it, 4).toInt() } // utc, standard, leap, time, type, letters
            fun length(c: IntArray, size: Int) = c[3] * (size + 1) + c[4] * 6 + c[5] + c[2] * (size + 4) + c[1] + c[0]
            var head = 0
            var size = 4
            var c = counts(0)
            if (b[4] >= '2'.code) { // all of it once more, with longer numbers
                head = 44 + length(c, 4)
                size = 8
                c = counts(head)
            }
            val (_, _, _, times, types, letters) = c.toList()
            var at = head + 44
            val moments = LongArray(times) { number(at + it * size, size) }
            at += times * size
            val kinds = IntArray(times) { b[at + it].toInt() and 255 }
            at += times
            val names = b.copyOfRange(at + types * 6, at + types * 6 + letters)
            val all = List(types) { Kind(number(at + 6 * it, 4).toInt(), b[at + 6 * it + 4] != 0.toByte(), names.untilZero(b[at + 6 * it + 5].toInt() and 255).decodeToString()) }
            val end = head + 44 + length(c, size)
            val rule = if (size == 8 && end < b.size) b.decodeToString(end, b.size).trim('\n') else ""
            return Zone(moments, kinds, all, later(rule))
        }

        private val RULE = Regex("""(<[^>]+>|[A-Za-z]+)([-+0-9:]+)(?:(<[^>]+>|[A-Za-z]+)([-+0-9:]*),([^,]+),([^,]+))?""")

        private fun seconds(x: String): Int {
            val (h, m, s) = x.trimStart('+', '-').split(':').map { it.toInt() } + listOf(0, 0)
            return (h * 3600 + m * 60 + s) * (if (x.startsWith("-")) -1 else 1)
        }

        private fun later(rule: String): Later? {
            val (name, offset, summer, more, from, to) = RULE.matchEntire(rule)?.destructured ?: return null
            val usual = Kind(-seconds(offset), false, name.trim('<', '>'))
            if (summer.isEmpty()) return Later(usual, null, emptyList(), emptyList())
            fun day(x: String): List<Int> {
                val (d, _, time) = x.partition("/")
                val t = if (time.isEmpty()) 7200 else seconds(time)
                if (d[0] == 'M') return listOf(2) + d.drop(1).split('.').map { it.toInt() } + t
                return if (d[0] == 'J') listOf(0, d.drop(1).toInt(), 0, 0, t) else listOf(1, d.toInt(), 0, 0, t)
            }
            return Later(usual, Kind(if (more.isEmpty()) usual.offset + 3600 else -seconds(more), true, summer.trim('<', '>')), day(from), day(to))
        }
    }
}
