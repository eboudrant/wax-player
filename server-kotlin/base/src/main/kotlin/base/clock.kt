/** Python's `time`, `datetime` and `zoneinfo`, and `email.utils.parsedate_to_datetime`. */
package base

import kotlin.math.abs

private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

private fun zoneFor(tz: String?): Zone {
    if (tz == null) return Zone.system()
    val name = tz.removePrefix(":")
    if (name.isEmpty()) return Zone.fixed(0, "UTC")
    Zone.named(name)?.let { return it }
    val m = Regex("""(?:[A-Za-z]{3,}|<[^>]*>)([+-]?)(\d{1,2})(?::(\d\d))?""").matchEntire(name) ?: return Zone.fixed(0, "UTC")
    val seconds = m.groupValues[2].toInt() * 3600 + (m.groupValues[3].toIntOrNull() ?: 0) * 60
    // a POSIX name says how far west of Greenwich
    return Zone.fixed(if (m.groupValues[1] == "-") seconds else -seconds, name.takeWhile { it != '+' && it != '-' && !it.isDigit() }.trim('<', '>'))
}

private var local: Zone = zoneFor(os.environ["TZ"])

private fun two(n: Int): String = n.toString().padStart(2, '0')

private fun digits(n: Int, width: Int): String = n.toString().padStart(width, '0')

// ── the calendar ──

/** Days since 1970-01-01, of the proleptic Gregorian calendar (H. Hinnant's way). */
private fun daysOf(year: Int, month: Int, day: Int): Long {
    val y = (if (month <= 2) year - 1 else year).toLong()
    val era = y.floorDiv(400L)
    val yoe = y - era * 400
    val doy = (153 * ((month + 9) % 12) + 2) / 5 + day - 1
    return era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468
}

/** A day and a second, as a calendar and a clock show them. */
private class Civil(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int, val micro: Int = 0) {
    val days: Long get() = daysOf(year, month, day)
    val seconds: Long get() = days * 86400 + hour * 3600 + minute * 60 + second
    val weekday: Int get() = (days + 3).mod(7L).toInt()
    val yday: Int get() = (days - daysOf(year, 1, 1)).toInt() + 1

    companion object {
        fun of(seconds: Long, micro: Int = 0): Civil {
            val days = seconds.floorDiv(86400L) + 719468
            val rest = seconds.mod(86400L).toInt()
            val era = days.floorDiv(146097L)
            val doe = days - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val doy = (doe - (365 * yoe + yoe / 4 - yoe / 100)).toInt()
            val mp = (5 * doy + 2) / 153
            val month = if (mp < 10) mp + 3 else mp - 9
            return Civil((yoe + era * 400).toInt() + (if (month <= 2) 1 else 0), month, doy - (153 * mp + 2) / 5 + 1, rest / 3600, rest / 60 % 60, rest % 60, micro)
        }
    }
}

private fun monthLength(year: Int, month: Int): Int = if (month == 2) (if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28) else if (month in listOf(4, 6, 9, 11)) 30 else 31

/** The moment at which the zone's clock shows `wall`. Shown twice: `fold` 1 is the second time. Never shown: `fold` 0 takes the offset from before the jump. */
private fun moment(zone: Zone, wall: Long, fold: Int): Long {
    val before = zone.offsetAt(wall - 86400)
    val after = zone.offsetAt(wall + 86400)
    val a = wall - before
    val b = wall - after
    if (before == after) return a
    val first = zone.offsetAt(a) == before
    val second = zone.offsetAt(b) == after
    return if (first && second) (if (fold == 1) maxOf(a, b) else minOf(a, b)) else if (first) a else if (second) b else if (fold == 1) b else a
}

private fun shownTwice(zone: Zone, wall: Long): Boolean = moment(zone, wall, 0).let { a -> moment(zone, wall, 1).let { b -> a != b && a + zone.offsetAt(a) == wall && b + zone.offsetAt(b) == wall } }

/** 1 when the clock shows this for the second time at the moment `at`. */
private fun foldOf(zone: Zone, wall: Long, at: Long): Int = if (moment(zone, wall, 0) != at && shownTwice(zone, wall)) 1 else 0

/** A `time.struct_time`: also a list of its nine numbers. */
class struct_time(
    val tmYear: Int,
    val tmMon: Int,
    val tmMday: Int,
    val tmHour: Int,
    val tmMin: Int,
    val tmSec: Int,
    val tmWday: Int,
    val tmYday: Int,
    val tmIsdst: Int,
    val tmZone: String? = null,
    val tmGmtoff: Int? = null,
) : AbstractList<Int>() {
    override val size get() = 9

    override fun get(index: Int): Int =
        when (index) {
            0 -> tmYear
            1 -> tmMon
            2 -> tmMday
            3 -> tmHour
            4 -> tmMin
            5 -> tmSec
            6 -> tmWday
            7 -> tmYday
            8 -> tmIsdst
            else -> throw IndexError("tuple index out of range")
        }
}

private fun structOf(t: Civil, isdst: Int, zone: String?, offset: Int?) =
    struct_time(t.year, t.month, t.day, t.hour, t.minute, t.second, t.weekday, t.yday, isdst, zone, offset)

private fun cFormat(format: String, t: Civil, zone: () -> String, offset: () -> Int?, micro: Boolean = false): String {
    val out = StringBuilder()
    var i = 0
    while (i < format.length) {
        val c = format[i++]
        if (c != '%' || i == format.length) {
            out.append(c)
            continue
        }
        when (val d = format[i++]) {
            'Y' -> out.append(t.year)
            'y' -> out.append(two(t.year % 100))
            'm' -> out.append(two(t.month))
            'd' -> out.append(two(t.day))
            'e' -> out.append(t.day.toString().padStart(2, ' '))
            'H' -> out.append(two(t.hour))
            'I' -> out.append(two((t.hour + 11) % 12 + 1))
            'M' -> out.append(two(t.minute))
            'S' -> out.append(two(t.second))
            'p' -> out.append(if (t.hour < 12) "AM" else "PM")
            'a' -> out.append(DAYS[t.weekday].substring(0, 3))
            'A' -> out.append(DAYS[t.weekday])
            'b', 'h' -> out.append(MONTHS[t.month - 1].substring(0, 3))
            'B' -> out.append(MONTHS[t.month - 1])
            'j' -> out.append(digits(t.yday, 3))
            'F' -> out.append("${t.year}-${two(t.month)}-${two(t.day)}")
            'T' -> out.append("${two(t.hour)}:${two(t.minute)}:${two(t.second)}")
            'f' -> if (micro) out.append(digits(t.micro, 6)) else out.append("%f")
            'z' -> offset()?.let { out.append(if (it < 0) '-' else '+').append(two(abs(it) / 3600)).append(two(abs(it) / 60 % 60)) }
            'Z' -> out.append(zone())
            '%' -> out.append('%')
            else -> out.append('%').append(d)
        }
    }
    return out.toString()
}

/** Seconds to microseconds, CPython's way: a half goes to the even one. */
private fun microsOf(secs: Double, floor: Boolean = false): Long {
    if (secs.isNaN()) throw ValueError("Invalid value NaN (not a number)")
    if (secs.isInfinite() || abs(secs) > 3e11) throw OverflowError("timestamp out of range for platform time_t")
    val whole = kotlin.math.floor(secs)
    return whole.toLong() * 1_000_000 + if (floor) 0L else kotlin.math.round((secs - whole) * 1e6).toLong()
}

class OverflowError(words: String) : ArithmeticException(words)

object time {
    private val born = sysclock.steadyNanos()
    private val add = if (born > 0) 0L else 86_400_000_000_000L - born

    fun time(): Double = timeNs().let { it.floorDiv(1_000_000_000L).toDouble() + it.mod(1_000_000_000L) * 1e-9 }

    fun timeNs(): Long = sysclock.epochNanos()

    fun monotonicNs(): Long = sysclock.steadyNanos() + add

    fun monotonic(): Double = monotonicNs() * 1e-9

    fun perfCounter(): Double = (sysclock.steadyNanos() + add) * 1e-9  // by itself: a test that stops `monotonic` does not stop this one, as in Python

    fun sleep(secs: Number) {
        val x = secs.toDouble()
        if (x.isNaN()) throw ValueError("Invalid value NaN (not a number)")
        if (x < 0) throw ValueError("sleep length must be non-negative")
        val end = ends(x)
        do {
            sysclock.sleep(if (end == null) Long.MAX_VALUE / 2 else maxOf(0, end - nanos()))
            signal.raised()
        } while (end == null || nanos() < end)
    }

    fun tzset() {
        local = zoneFor(os.environ["TZ"])
    }

    fun gmtime(secs: Double? = null): struct_time = structOf(Civil.of(microsOf(secs ?: time(), floor = true) / 1_000_000), 0, "UTC", 0)

    fun localtime(secs: Double? = null): struct_time {
        val at = microsOf(secs ?: time(), floor = true) / 1_000_000
        val offset = local.offsetAt(at)
        return structOf(Civil.of(at + offset), if (local.isDst(at)) 1 else 0, local.abbreviation(at), offset)
    }

    fun mktime(t: List<Int>): Double {
        if (t.size != 9) throw TypeError("mktime(): illegal time tuple argument")
        val wall = daysOf(t[0] + (t[1] - 1).floorDiv(12), (t[1] - 1).mod(12) + 1, 1) * 86400 + (t[2] - 1L) * 86400 + t[3] * 3600L + t[4] * 60L + t[5]
        return moment(local, wall, if (t[8] == 0 && shownTwice(local, wall)) 1 else 0).toDouble()
    }

    fun strftime(format: String, t: List<Int>? = null): String {
        val s = t?.let { it as? struct_time ?: struct_time(it[0], it[1], it[2], it[3], it[4], it[5], it[6], it[7], it[8]) } ?: localtime()
        val at = Civil(s.tmYear, s.tmMon, s.tmMday, s.tmHour, s.tmMin, s.tmSec)
        val moment = { moment(local, at.seconds, 0) }
        return cFormat(format, at, { s.tmZone ?: local.abbreviation(moment()) }, { s.tmGmtoff ?: local.offsetAt(moment()) })
    }

    fun strptime(string: String, format: String = "%a %b %d %H:%M:%S %Y"): struct_time {
        val pattern = StringBuilder()
        val fields = mutableListOf<Char>()
        var i = 0
        while (i < format.length) {
            val c = format[i++]
            if (c.isWhitespace()) {
                while (i < format.length && format[i].isWhitespace()) i++
                pattern.append("\\s+")
            } else if (c != '%') {
                pattern.append(Regex.escape(c.toString()))
            } else {
                if (i == format.length) throw ValueError("stray % in format '$format'")
                val d = format[i++]
                if (d == '%') {
                    pattern.append('%')
                    continue
                }
                fields.add(d)
                pattern.append(
                    when (d) {
                        'Y' -> "(\\d\\d\\d\\d)"
                        'y' -> "(\\d\\d)"
                        'm' -> "(1[0-2]|0[1-9]|[1-9])"
                        'd' -> "(3[01]|[12]\\d|0[1-9]|[1-9]| [1-9])"
                        'H' -> "(2[0-3]|[01]\\d|\\d)"
                        'M' -> "([0-5]\\d|\\d)"
                        'S' -> "(6[01]|[0-5]\\d|\\d)"
                        'b' -> "(${MONTHS.joinToString("|") { it.substring(0, 3) }})"
                        'B' -> "(${MONTHS.joinToString("|")})"
                        'a' -> "(${DAYS.joinToString("|") { it.substring(0, 3) }})"
                        'A' -> "(${DAYS.joinToString("|")})"
                        else -> throw ValueError("'$d' is a bad directive in format '$format'")
                    },
                )
            }
        }
        val m = Regex(pattern.toString(), RegexOption.IGNORE_CASE).matchAt(string, 0) ?: throw ValueError("time data ${repr(string)} does not match format ${repr(format)}")
        if (m.value.length != string.length) throw ValueError("unconverted data remains: ${string.substring(m.value.length)}")
        var year = 1900
        var month = 1
        var day = 1
        var hour = 0
        var minute = 0
        var second = 0
        for ((n, f) in fields.withIndex()) {
            val x = m.groupValues[n + 1].trim()
            when (f) {
                'Y' -> year = x.toInt()
                'y' -> year = x.toInt().let { if (it <= 68) 2000 + it else 1900 + it }
                'm' -> month = x.toInt()
                'd' -> day = x.toInt()
                'H' -> hour = x.toInt()
                'M' -> minute = x.toInt()
                'S' -> second = x.toInt()
                'b', 'B' -> month = MONTHS.indexOfFirst { it.startsWith(x, ignoreCase = true) } + 1
            }
        }
        datetime.date(year, month, day)
        val date = Civil(year, month, day, hour, minute, second)
        return struct_time(year, month, day, hour, minute, second, date.weekday, date.yday, -1)
    }
}

// ── datetime ──

object datetime {
    class timedelta private constructor(private val us: Long, unused: Unit) : Comparable<timedelta> {
        constructor(
            days: Number = 0,
            seconds: Number = 0,
            microseconds: Number = 0,
            milliseconds: Number = 0,
            minutes: Number = 0,
            hours: Number = 0,
            weeks: Number = 0,
        ) : this(total(days, seconds, microseconds, milliseconds, minutes, hours, weeks), Unit)

        val days: Int get() = int(us.floorDiv(DAY))
        val seconds: Int get() = (us.mod(DAY) / 1_000_000).toInt()
        val microseconds: Int get() = us.mod(1_000_000L).toInt()

        fun totalSeconds(): Double = us / 1e6

        fun inMicroseconds(): Long = us

        operator fun plus(other: timedelta): timedelta = timedelta(us + other.us, Unit)

        operator fun minus(other: timedelta): timedelta = timedelta(us - other.us, Unit)

        operator fun unaryMinus(): timedelta = timedelta(-us, Unit)

        operator fun times(n: Int): timedelta = timedelta(us * n, Unit)

        override fun compareTo(other: timedelta): Int = us.compareTo(other.us)

        override fun equals(other: Any?): Boolean = other is timedelta && other.us == us

        override fun hashCode(): Int = us.hashCode()

        override fun toString(): String {
            val s = seconds
            var out = "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}"
            if (microseconds != 0) out += "." + digits(microseconds, 6)
            return if (days != 0) "$days day${if (abs(days) != 1) "s" else ""}, $out" else out
        }

        private companion object {
            const val DAY = 86_400_000_000L

            fun total(vararg parts: Number): Long {
                val each = longArrayOf(DAY, 1_000_000, 1, 1000, 60_000_000, 3_600_000_000, 7 * DAY)
                var whole = 0L
                var rest = 0.0
                for ((n, x) in parts.withIndex()) {
                    if (x is Double || x is Float) {
                        val v = x.toDouble() * each[n]
                        whole += kotlin.math.floor(v).toLong()
                        rest += v - kotlin.math.floor(v)
                    } else {
                        whole += x.toLong() * each[n]
                    }
                }
                return whole + kotlin.math.round(rest).toLong()
            }
        }
    }

    abstract class tzinfo {
        abstract fun utcoffset(dt: datetime?): timedelta?

        abstract fun tzname(dt: datetime?): String?

        /** The wall clock at this moment, and 1 when it is the second time that it shows this. */
        internal abstract fun wall(at: Long): Pair<Long, Int>
    }

    class timezone(val offset: timedelta, private val name: String? = null) : tzinfo() {
        init {
            if (abs(offset.inMicroseconds()) >= 86_400_000_000L) throw ValueError("offset must be a timedelta strictly between -timedelta(hours=24) and timedelta(hours=24).")
        }

        override fun utcoffset(dt: datetime?): timedelta = offset

        override fun tzname(dt: datetime?): String = name ?: if (offset.inMicroseconds() == 0L) "UTC" else "UTC" + offsetText(offset, ":")

        override fun wall(at: Long): Pair<Long, Int> = at + offset.inMicroseconds() / 1_000_000 to 0

        override fun equals(other: Any?): Boolean = other is timezone && other.offset == offset

        override fun hashCode(): Int = offset.hashCode()

        override fun toString(): String = tzname(null)

        companion object {
            val utc = timezone(timedelta())
        }
    }

    val UTC = timezone.utc

    internal fun offsetText(offset: timedelta, sep: String): String {
        val us = offset.inMicroseconds()
        val s = abs(us) / 1_000_000
        var out = (if (us < 0) "-" else "+") + two((s / 3600).toInt()) + sep + two((s / 60 % 60).toInt())
        if (s % 60 != 0L) out += sep + two((s % 60).toInt())
        return out
    }

    class date(val year: Int, val month: Int, val day: Int) : Comparable<date> {
        internal val value: Long

        init {
            if (year !in 1..9999) throw ValueError("year $year is out of range")
            if (month !in 1..12) throw ValueError("month must be in 1..12, not $month")
            if (day < 1 || day > monthLength(year, month)) throw ValueError("day $day must be in range 1..${monthLength(year, month)} for month $month in year $year")
            value = daysOf(year, month, day)
        }

        fun weekday(): Int = (value + 3).mod(7L).toInt()

        fun isoformat(): String = "${digits(year, 4)}-${two(month)}-${two(day)}"

        fun toordinal(): Int = (value + 719163).toInt()

        fun strftime(format: String): String = cFormat(format, Civil(year, month, day, 0, 0, 0), { "" }, { null })

        operator fun minus(other: date): timedelta = timedelta(days = value - other.value)

        operator fun minus(other: timedelta): date = of(value - other.days)

        operator fun plus(other: timedelta): date = of(value + other.days)

        override fun compareTo(other: date): Int = value.compareTo(other.value)

        override fun equals(other: Any?): Boolean = other is date && other.value == value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = isoformat()

        companion object {
            internal fun of(days: Long): date = Civil.of(days * 86400).let { date(it.year, it.month, it.day) }

            fun fromisoformat(s: String): date {
                val m = Regex("""(\d{4})(-?)(\d\d)\2(\d\d)""").matchEntire(s) ?: throw ValueError("Invalid isoformat string: ${repr(s)}")
                return date(m.groupValues[1].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt())
            }

            fun today(): date = time.localtime().let { date(it.tmYear, it.tmMon, it.tmMday) }
        }
    }

    class datetime(
        val year: Int,
        val month: Int,
        val day: Int,
        val hour: Int = 0,
        val minute: Int = 0,
        val second: Int = 0,
        val microsecond: Int = 0,
        val tzinfo: tzinfo? = null,
        val fold: Int = 0,
    ) : Comparable<datetime> {
        private val value: Civil

        init {
            date(year, month, day)
            if (hour !in 0..23) throw ValueError("hour must be in 0..23, not $hour")
            if (minute !in 0..59) throw ValueError("minute must be in 0..59, not $minute")
            if (second !in 0..59) throw ValueError("second must be in 0..59, not $second")
            if (microsecond !in 0..999999) throw ValueError("microsecond must be in 0..999999, not $microsecond")
            value = Civil(year, month, day, hour, minute, second, microsecond)
        }

        fun utcoffset(): timedelta? = tzinfo?.utcoffset(this)

        fun tzname(): String? = tzinfo?.tzname(this)

        fun timestamp(): Double {
            val us =
                if (tzinfo == null) {
                    moment(local, value.seconds, fold) * 1_000_000 + microsecond
                } else {
                    value.seconds * 1_000_000 + microsecond - tzinfo.utcoffset(this)!!.inMicroseconds()
                }
            return us / 1e6
        }

        fun date(): date = date(year, month, day)

        fun weekday(): Int = value.weekday

        fun replace(
            year: Int = this.year,
            month: Int = this.month,
            day: Int = this.day,
            hour: Int = this.hour,
            minute: Int = this.minute,
            second: Int = this.second,
            microsecond: Int = this.microsecond,
            tzinfo: tzinfo? = this.tzinfo,
            fold: Int = this.fold,
        ): datetime = datetime(year, month, day, hour, minute, second, microsecond, tzinfo, fold)

        fun isoformat(sep: String = "T", timespec: String = "auto"): String {
            val t =
                when (timespec) {
                    "hours" -> two(hour)
                    "minutes" -> "${two(hour)}:${two(minute)}"
                    "seconds" -> "${two(hour)}:${two(minute)}:${two(second)}"
                    "milliseconds" -> "${two(hour)}:${two(minute)}:${two(second)}.${digits(microsecond / 1000, 3)}"
                    "microseconds" -> "${two(hour)}:${two(minute)}:${two(second)}.${digits(microsecond, 6)}"
                    "auto" -> "${two(hour)}:${two(minute)}:${two(second)}" + if (microsecond != 0) "." + digits(microsecond, 6) else ""
                    else -> throw ValueError("Unknown timespec value")
                }
            return date().isoformat() + sep + t + (utcoffset()?.let { offsetText(it, ":") } ?: "")
        }

        fun strftime(format: String): String =
            cFormat(format, value, { tzname() ?: "" }, { utcoffset()?.totalSeconds()?.toInt() }, micro = true)

        private fun moved(us: Long): datetime = (value.seconds * 1_000_000 + microsecond + us).let { of(Civil.of(it.floorDiv(1_000_000L), it.mod(1_000_000L).toInt()), tzinfo, 0) }

        operator fun plus(other: timedelta): datetime = moved(other.inMicroseconds())

        operator fun minus(other: timedelta): datetime = moved(-other.inMicroseconds())

        private fun micro(offset: Boolean): Long = value.seconds * 1_000_000 + microsecond - (if (offset) utcoffset()!!.inMicroseconds() else 0)

        private fun apart(other: datetime): Long {
            if ((tzinfo == null) != (other.tzinfo == null)) throw TypeError("can't subtract offset-naive and offset-aware datetimes")
            val offset = tzinfo !== other.tzinfo
            return micro(offset) - other.micro(offset)
        }

        operator fun minus(other: datetime): timedelta = timedelta(microseconds = apart(other))

        override fun compareTo(other: datetime): Int = apart(other).compareTo(0)

        override fun equals(other: Any?): Boolean = other is datetime && (tzinfo == null) == (other.tzinfo == null) && apart(other) == 0L

        override fun hashCode(): Int = micro(tzinfo != null).hashCode()

        override fun toString(): String = isoformat(" ")

        companion object {
            private fun of(t: Civil, tz: tzinfo?, fold: Int) = datetime(t.year, t.month, t.day, t.hour, t.minute, t.second, t.micro, tz, fold)

            fun fromtimestamp(timestamp: Number, tz: tzinfo? = null): datetime {
                val us = microsOf(timestamp.toDouble())
                val at = us.floorDiv(1_000_000L)
                val micro = us.mod(1_000_000L).toInt()
                if (tz != null) return tz.wall(at).let { of(Civil.of(it.first, micro), tz, it.second) }
                val wall = at + local.offsetAt(at)
                return of(Civil.of(wall, micro), null, foldOf(local, wall, at))
            }

            fun now(tz: tzinfo? = null): datetime = fromtimestamp(time.time(), tz)

            private val ISO =
                Regex("""(\d{4})(-?)(\d\d)\2(\d\d)(?:.(\d\d)(?:(:?)(\d\d)(?:\6(\d\d)(?:[.,](\d+))?)?)?(Z|[+-]\d\d(?::?\d\d(?::?\d\d(?:\.\d+)?)?)?)?)?""")

            fun fromisoformat(s: String): datetime {
                val m = ISO.matchEntire(s) ?: throw ValueError("Invalid isoformat string: ${repr(s)}")
                val g = m.groupValues
                fun n(k: Int) = g[k].toIntOrNull() ?: 0
                val zone =
                    g[10].let { z ->
                        if (z.isEmpty()) {
                            null
                        } else if (z == "Z") {
                            UTC
                        } else {
                            val d = z.drop(1).replace(":", "")
                            val secs = d.take(2).toInt() * 3600 + (if (d.length >= 4) d.substring(2, 4).toInt() * 60 else 0) + (if (d.length >= 6) d.substring(4, 6).toInt() else 0)
                            if (secs == 0) UTC else timezone(timedelta(seconds = if (z[0] == '-') -secs else secs))
                        }
                    }
                return datetime(n(1), n(3), n(4), n(5), n(7), n(8), g[9].take(6).padEnd(6, '0').toInt(), zone)
            }
        }
    }

    // What `from datetime import datetime` reaches, by the same spelling.

    fun fromtimestamp(timestamp: Number, tz: tzinfo? = null): datetime = base.datetime.datetime.fromtimestamp(timestamp, tz)

    fun fromisoformat(s: String): datetime = base.datetime.datetime.fromisoformat(s)

    fun now(tz: tzinfo? = null): datetime = base.datetime.datetime.now(tz)
}

typealias timedelta = datetime.timedelta

typealias timezone = datetime.timezone

// ── zoneinfo ──

class ZoneInfoNotFoundError(words: String) : KeyError(words)

object zoneinfo {
    class ZoneInfo(val key: String) : datetime.tzinfo() {
        private val zone: Zone

        init {
            if (key.startsWith("/") || ".." in key.split('/')) throw ValueError("ZoneInfo keys may not be absolute paths or leave their folder: $key")
            val old = mapOf("EST" to -5, "MST" to -7, "HST" to -10)
            zone = Zone.named(key) ?: old[key]?.let { Zone.fixed(it * 3600) } ?: throw ZoneInfoNotFoundError("'No time zone found with key $key'")
        }

        private fun at(dt: datetime.datetime): Long = moment(zone, daysOf(dt.year, dt.month, dt.day) * 86400 + dt.hour * 3600 + dt.minute * 60 + dt.second, dt.fold)

        override fun utcoffset(dt: datetime.datetime?): datetime.timedelta? = dt?.let { datetime.timedelta(seconds = zone.offsetAt(at(it))) }

        override fun tzname(dt: datetime.datetime?): String? = dt?.let { zone.abbreviation(at(it)) }

        override fun wall(at: Long): Pair<Long, Int> = (at + zone.offsetAt(at)).let { it to foldOf(zone, it, at) }

        override fun equals(other: Any?): Boolean = other is ZoneInfo && other.key == key

        override fun hashCode(): Int = key.hashCode()

        override fun toString(): String = key
    }
}

// ── email.utils ──

private val MONTH_NAMES = MONTHS.map { it.substring(0, 3).lowercase() } + MONTHS.map { it.lowercase() }
private val DAY_NAMES = DAYS.map { it.substring(0, 3).lowercase() }
private val ZONES = mapOf("UT" to 0, "UTC" to 0, "GMT" to 0, "Z" to 0, "AST" to -400, "ADT" to -300, "EST" to -500, "EDT" to -400, "CST" to -600, "CDT" to -500, "MST" to -700, "MDT" to -600, "PST" to -800, "PDT" to -700)

/** Python's `email.utils.parsedate_to_datetime`, its parser step for step. */
fun parsedateToDatetime(data: String): datetime.datetime {
    fun no(): Nothing = throw ValueError("Invalid date value or format \"$data\"")
    var d = data.split()
    if (d.isEmpty()) no()
    if (d[0].endsWith(",") || d[0].lowercase() in DAY_NAMES) d.removeAt(0) else d[0] = d[0].substring(d[0].lastIndexOf(',') + 1)
    if (d.size == 3) {
        val stuff = d[0].split("-", -1)
        if (stuff.size == 3) d = (stuff + d.drop(1)).toMutableList()
    }
    if (d.size == 4) {
        val s = d[3]
        var i = s.indexOf('+')
        if (i == -1) i = s.indexOf('-')
        if (i > 0) {
            d[3] = s.substring(0, i)
            d.add(s.substring(i))
        } else {
            d.add("")
        }
    }
    if (d.size < 5) no()
    var (dd, mm, yy, tm, tz) = d
    val zoneWritten = tz
    if (dd.isEmpty() || mm.isEmpty() || yy.isEmpty()) no()
    mm = mm.lowercase()
    if (mm !in MONTH_NAMES) {
        val was = mm
        mm = dd.lowercase()
        dd = was
    }
    if (mm !in MONTH_NAMES) no()
    var month = MONTH_NAMES.indexOf(mm) + 1
    if (month > 12) month -= 12
    dd = dd.removeSuffix(",")
    if (yy.indexOf(':') > 0) yy = tm.also { tm = yy }
    if (yy.endsWith(",")) yy = yy.dropLast(1)
    if (yy.isEmpty()) no()
    if (!yy[0].isDigit()) yy = tz.also { tz = yy }
    tm = tm.removeSuffix(",")
    var parts = tm.split(":", -1)
    if (parts.size == 1 && '.' in parts[0]) parts = parts[0].split(".", -1)
    if (parts.size == 2) parts = (parts + "0").toMutableList()
    if (parts.size != 3) no()
    fun number(x: String): Int =
        try {
            int(x)
        } catch (e: ValueError) {
            no()
        }
    var year = number(yy)
    val day = number(dd)
    val (h, m, s) = parts.map { number(it) }
    if (year < 100) year += if (year > 68) 1900 else 2000
    val upper = tz.uppercase()
    var zone: Int? = ZONES[upper] ?: runCatching { int(upper) }.getOrNull()
    // "-0000", or nothing said: the zone is not known
    if (ZONES[upper] == null && zone == 0 && zoneWritten.startsWith("-")) zone = null
    val info =
        zone?.let {
            val x = abs(it)
            val secs = (if (it < 0) -1 else 1) * (x / 100 * 3600 + x % 100 * 60)
            if (secs == 0) datetime.UTC else datetime.timezone(datetime.timedelta(seconds = secs))
        }
    return datetime.datetime(year, month, day, h, m, s, 0, info)
}
