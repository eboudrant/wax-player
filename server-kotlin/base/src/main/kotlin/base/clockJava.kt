/** What `time` and `zoneinfo` need of the system, through Java: the clocks, and the rules of the time zones. */
package base

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

internal object sysclock {
    /** Since 1970. */
    fun epochNanos(): Long = Instant.now().let { it.epochSecond * 1_000_000_000L + it.nano }

    /** From any start, never back. */
    fun steadyNanos(): Long = System.nanoTime()

    /** Ends early when a signal came. */
    fun sleep(nanos: Long) {
        try {
            Thread.sleep(java.time.Duration.ofNanos(nanos))
        } catch (e: InterruptedException) {
            // whoever sleeps looks what came: `signal.raised`
        }
    }
}

/** One zone: what it says at a moment, given in seconds since 1970. */
internal class Zone private constructor(private val id: ZoneId, private val label: String? = null) {
    /** Seconds east of Greenwich. */
    fun offsetAt(epochSecond: Long): Int = id.rules.getOffset(Instant.ofEpochSecond(epochSecond)).totalSeconds

    fun isDst(epochSecond: Long): Boolean = id.rules.isDaylightSavings(Instant.ofEpochSecond(epochSecond))

    fun abbreviation(epochSecond: Long): String = label ?: java.time.format.DateTimeFormatter.ofPattern("zzz", java.util.Locale.US).format(Instant.ofEpochSecond(epochSecond).atZone(id))

    companion object {
        fun system(): Zone = Zone(ZoneId.systemDefault())

        fun named(name: String): Zone? = if (name in ZoneId.getAvailableZoneIds()) Zone(ZoneId.of(name)) else null

        /** Always the same distance; without a `name` it calls itself by the distance. */
        fun fixed(seconds: Int, name: String = ""): Zone = Zone(ZoneOffset.ofTotalSeconds(seconds), name.ifEmpty { null })
    }
}
