/** The whole numbers beyond a Long, which `json` reads and writes. */
package base

internal fun bigNumber(text: String): Number = java.math.BigInteger(text)

internal fun isBigNumber(x: Any): Boolean = x is java.math.BigInteger
