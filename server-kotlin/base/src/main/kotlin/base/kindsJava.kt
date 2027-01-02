/** What a letter is, its other forms, and the digits of a number, through Java. */
package base

import java.text.Normalizer

private val KINDS =
    arrayOf(
        "Cn", "Lu", "Ll", "Lt", "Lm", "Lo", "Mn", "Me", "Mc", "Nd", "Nl", "No", "Zs", "Zl", "Zp", "Cc", "Cf", "Cn", "Co", "Cs", "Pd", "Ps", "Pe", "Pc", "Po",
        "Sm", "Sc", "Sk", "So", "Pi", "Pf",
    )

/** "Lu", "Mn", "Cc" and the like, of a character's number. */
internal fun kindOf(point: Int): String = KINDS[Character.getType(point)]

/** `form`: NFC, NFD, NFKC or NFKD. */
internal fun normalized(form: String, x: String): String = Normalizer.normalize(x, Normalizer.Form.valueOf(form))

/** Python's number for a mark that stands on the letter before it. Java does not tell it, but puts marks in order by it: only whether it is 0 is right here. */
internal fun combiningOf(point: Int): Int {
    if (kindOf(point)[0] != 'M' || point in listOf(0xF73, 0xF75, 0xF81)) return 0 // these three are made of two marks, and have none themselves
    return if (point == 0x345 || normalized("NFD", "a\u0345" + codePointText(point)).endsWith('\u0345')) 230 else 0
}

internal fun lowered(x: String): String = x.lowercase()

internal fun uppered(x: String): String = x.uppercase()

/** To compare without large and small letters: ß is ss, but the ı without a dot is no i. Of Cherokee the large letters stay, the small ones become large. */
internal fun folded(x: String): String {
    fun odd(c: Char) = c == 'ı' || c in '\u13A0'..'\u13FD' || c in '\uAB70'..'\uABBF'
    if (x.none(::odd)) return x.uppercase().lowercase().replace("ß", "ss").replace('ς', 'σ')
    return x.chars_.joinToString("") { s ->
        val c = s[0]
        if (!odd(c)) folded(s) else (if (c in '\u13F8'..'\u13FD') c - 8 else if (c in '\uAB70'..'\uABBF') c - 0xAB70 + 0x13A0 else c).toString()
    }
}

/** The shortest digits that read back as the same number, and of those the nearest: "0.1", "1.5E-7". */
internal fun digitsOf(x: Double): String = x.toString()
