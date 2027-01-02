/** The whole numbers beyond a Long, which `json` reads and writes: only their digits are kept, nobody counts with them. */
package base

internal class BigNumber(private val text: String) : Number() {
    override fun toDouble() = text.toDouble()

    override fun toFloat() = text.toFloat()

    /** The last 64 bits, as Java has it. */
    override fun toLong(): Long = text.trimStart('-').fold(0L) { n, c -> n * 10 + (c - '0') }.let { if (text[0] == '-') -it else it }

    override fun toInt() = toLong().toInt()

    override fun toShort() = toLong().toShort()

    override fun toByte() = toLong().toByte()

    override fun equals(other: Any?) = other is BigNumber && other.text == text

    override fun hashCode() = text.hashCode()

    override fun toString() = text
}

internal fun bigNumber(text: String): Number {
    val digits = text.trimStart('-', '+').trimStart('0').ifEmpty { "0" }
    return BigNumber(if (text.startsWith("-") && digits != "0") "-$digits" else digits)
}

internal fun isBigNumber(x: Any): Boolean = x is BigNumber
