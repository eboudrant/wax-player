/**
 * Between texts and bytes, as Python does it: which bytes are wrong, what stands in their place, and the words about it. The encodings of one byte for each
 * letter are tables of Python's. Those of East Asia, which a feed may be written in, come from the system: `encodingsJava.kt`.
 */
package base

object texts {
    private fun nameOf(encoding: String): String {
        if (encoding == "utf-8") return encoding
        val x = encoding.lowercase().replace('_', '-').replace(' ', '-')
        return when (x) {
            "utf8", "u8" -> "utf-8"
            "utf16", "u16" -> "utf-16"
            "utf-16le" -> "utf-16-le"
            "utf-16be" -> "utf-16-be"
            "us-ascii", "646" -> "ascii"
            "latin1", "l1", "iso-8859-1", "iso8859-1", "8859" -> "latin-1"
            else -> if (x.startsWith("iso8859-")) "iso-8859-" + x.drop(8) else if (x.length == 6 && x.startsWith("cp125")) "windows-" + x.drop(2) else x
        }
    }

    // ── to bytes ──

    fun encode(x: String, encoding: String, errors: String): ByteArray =
        when (val name = nameOf(encoding)) {
            "idna" -> idna(x)
            "utf-8" -> if (whole(x)) x.encodeToByteArray() else utf8(x, errors)
            "utf-8-sig" -> SIGN + encode(x, "utf-8", errors)
            "ascii", "latin-1" -> {
                val end = if (name == "ascii") 0x80 else 0x100
                val why = "ordinal not in range(${end.toString(10)})"
                if (x.all { it.code < end }) ByteArray(x.length) { x[it].code.toByte() }
                else each(x, name, why, errors) { c, out -> (c < end).also { if (it) out.write(c) } }
            }
            "utf-16" -> byteArrayOf(-1, -2) + utf16(x, name, false, errors)
            "utf-16-le" -> utf16(x, name, false, errors)
            "utf-16-be" -> utf16(x, name, true, errors)
            else -> {
                val table = TABLES[name] ?: return encodeWide(x, name, errors)
                val back = table.withIndex().associate { (n, c) -> c.code to n + 128 }
                each(x, "charmap", "character maps to <undefined>", errors) { c, out ->
                    val b = if (c < 128) c else if (c == NONE.code) null else back[c]
                    if (b != null) out.write(b)
                    b != null
                }
            }
        }

    private val SIGN = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /** No half of a character that needs two stands alone. */
    private fun whole(x: String): Boolean {
        var i = 0
        while (i < x.length) {
            if (x[i].isSurrogate()) {
                if (!x[i].isHighSurrogate() || i + 1 == x.length || !x[i + 1].isLowSurrogate()) return false
                i++
            }
            i++
        }
        return true
    }


    /** `put` writes one character, or says that it cannot. `apart`: each wrong one is told by itself, not with those that follow. */
    private fun each(x: String, codec: String, why: String, errors: String, apart: Boolean = false, put: (Int, ByteSink) -> Boolean): ByteArray {
        val all = pointsOf(x)
        val out = ByteSink(x.length)
        var n = 0
        while (n < all.size) {
            val c = all[n++]
            if (put(c, out)) continue
            val last = if (apart) n - 1 else (n - 1 until all.size).takeWhile { !put(all[it], ByteSink()) }.last()
            when {
                errors == "ignore" -> {}
                errors == "replace" -> put('?'.code, out)
                // the tables' way: all of a row, or none of it
                errors == "surrogateescape" && !apart && (n - 1..(if (codec == "charmap") last else n - 1)).all { all[it] in 0xDC80..0xDCFF } -> out.write(c and 255)
                errors !in listOf("strict", "surrogateescape", "surrogatepass") -> throw LookupError("unknown error handler name '$errors'")
                else -> {
                    val hex = c.toString(16)
                    val said = if (c < 0x100) "\\x${hex.padStart(2, '0')}" else if (c < 0x10000) "\\u${hex.padStart(4, '0')}" else "\\U${hex.padStart(8, '0')}"
                    val which = if (last == n - 1) "character '$said' in position $last" else "characters in position ${n - 1}-$last"
                    throw UnicodeError("'$codec' codec can't encode $which: $why")
                }
            }
        }
        return out.bytes()
    }

    private fun utf8(x: String, errors: String): ByteArray =
        each(x, "utf-8", "surrogates not allowed", errors) { c, out ->
            val half = c in 0xD800..0xDFFF
            if (!half || errors == "surrogatepass") {
                when {
                    c < 0x80 -> out.write(c)
                    c < 0x800 -> out.write(0xC0 or (c shr 6))
                    c < 0x10000 -> out.write(0xE0 or (c shr 12))
                    else -> {
                        out.write(0xF0 or (c shr 18))
                        out.write(0x80 or (c shr 12 and 63))
                    }
                }
                if (c >= 0x800) out.write(0x80 or (c shr 6 and 63))
                if (c >= 0x80) out.write(0x80 or (c and 63))
            }
            !half || errors == "surrogatepass"
        }

    private fun utf16(x: String, codec: String, big: Boolean, errors: String): ByteArray =
        each(x, codec, "surrogates not allowed", errors, apart = true) { c, out ->
            fun two(n: Int) {
                out.write(if (big) n shr 8 else n)
                out.write(if (big) n else n shr 8)
            }
            val half = c in 0xD800..0xDFFF
            if (c >= 0x10000) {
                two(0xD800 + ((c - 0x10000) shr 10))
                two(0xDC00 + ((c - 0x10000) and 1023))
            } else if (!half || errors == "surrogatepass") {
                two(c)
            }
            !half || errors == "surrogatepass"
        }

    // ── to a text ──

    fun decode(x: ByteArray, encoding: String, errors: String): String =
        when (val name = nameOf(encoding)) {
            "utf-8" -> x.decodeToString().let { if (GONE in it) fromUtf8(x, errors) else it } // wrong bytes or a real U+FFFD: to be looked at closely
            "utf-8-sig" -> decode(if (x.size >= 3 && x.copyOf(3).contentEquals(SIGN)) x.copyOfRange(3, x.size) else x, "utf-8", errors)
            "ascii", "latin-1" -> {
                val out = StringBuilder(x.size)
                for ((n, b) in x.withIndex()) {
                    if (b >= 0 || name == "latin-1") out.append((b.toInt() and 255).toChar())
                    else wrong(x, n, n + 1, name, "ordinal not in range(128)", errors, out)
                }
                out.toString()
            }
            "utf-16" ->
                if (x.size >= 2 && x[0] == (-1).toByte() && x[1] == (-2).toByte()) fromUtf16(x, 2, "utf-16-le", false, errors)
                else if (x.size >= 2 && x[0] == (-2).toByte() && x[1] == (-1).toByte()) fromUtf16(x, 2, "utf-16-be", true, errors)
                else fromUtf16(x, 0, "utf-16-le", false, errors)
            "utf-16-le" -> fromUtf16(x, 0, name, false, errors)
            "utf-16-be" -> fromUtf16(x, 0, name, true, errors)
            else -> {
                val table = TABLES[name] ?: return decodeWide(x, name, errors)
                val out = StringBuilder(x.size)
                for ((n, b) in x.withIndex()) {
                    val c = if (b >= 0) b.toInt().toChar() else table[b + 128]
                    if (c == NONE) wrong(x, n, n + 1, "charmap", "character maps to <undefined>", errors, out) else out.append(c)
                }
                out.toString()
            }
        }

    private const val GONE = '\uFFFD'
    private const val NONE = '\uFFFE'

    private fun wrong(x: ByteArray, from: Int, to: Int, codec: String, why: String, errors: String, out: StringBuilder) {
        when {
            errors == "ignore" -> {}
            errors == "replace" -> out.append(GONE)
            errors == "surrogateescape" && "16" !in codec -> for (i in from until to) out.append((0xDC00 + (x[i].toInt() and 255)).toChar())
            errors !in listOf("strict", "surrogateescape", "surrogatepass") -> throw LookupError("unknown error handler name '$errors'")
            else -> {
                val b = (x[from].toInt() and 255).toString(16).padStart(2, '0')
                val which = if (to - from == 1) "byte 0x$b in position $from" else "bytes in position $from-${to - 1}"
                throw UnicodeError("'$codec' codec can't decode $which: $why")
            }
        }
    }

    private fun fromUtf8(x: ByteArray, errors: String): String {
        val out = StringBuilder(x.size)
        var i = 0
        while (i < x.size) {
            val a = x[i].toInt() and 255
            val more = if (a < 0x80) 0 else if (a in 0xC2..0xDF) 1 else if (a in 0xE0..0xEF) 2 else if (a in 0xF0..0xF4) 3 else -1
            if (more < 0) {
                wrong(x, i, i + 1, "utf-8", "invalid start byte", errors, out)
                i++
                continue
            }
            var c = if (more == 0) a else a and (0x3F shr more)
            var k = 1
            while (k <= more && i + k < x.size) {
                val b = x[i + k].toInt() and 255
                // what would be a shorter letter written long, half a letter, or beyond the last one
                val least = if (k == 1 && a == 0xE0) 0xA0 else if (k == 1 && a == 0xF0) 0x90 else 0x80
                val most = if (k == 1 && a == 0xED && errors != "surrogatepass") 0x9F else if (k == 1 && a == 0xF4) 0x8F else 0xBF
                if (b !in least..most) break
                c = c shl 6 or (b and 63)
                k++
            }
            if (k == 2 && a == 0xED && x[i + 1] >= -96) k = 1 // half a letter, and that not whole
            if (k <= more) {
                wrong(x, i, i + k, "utf-8", if (i + k == x.size) "unexpected end of data" else "invalid continuation byte", errors, out)
            } else if (c < 0x10000) {
                out.append(c.toChar())
            } else {
                out.append((0xD800 + ((c - 0x10000) shr 10)).toChar()).append((0xDC00 + ((c - 0x10000) and 1023)).toChar())
            }
            i += k
        }
        return out.toString()
    }

    private fun fromUtf16(x: ByteArray, from: Int, codec: String, big: Boolean, errors: String): String {
        val out = StringBuilder(x.size / 2)
        fun two(i: Int) = ((x[if (big) i else i + 1].toInt() and 255 shl 8) or (x[if (big) i + 1 else i].toInt() and 255)).toChar()
        var i = from
        while (i < x.size) {
            if (i + 1 == x.size) {
                wrong(x, i, i + 1, codec, "truncated data", errors, out)
                break
            }
            val c = two(i)
            if (c.isHighSurrogate() && i + 3 < x.size && two(i + 2).isLowSurrogate()) {
                out.append(c).append(two(i + 2))
                i += 4
                continue
            }
            if (!c.isSurrogate() || errors == "surrogatepass") {
                out.append(c)
            } else {
                val last = c.isHighSurrogate() && i + 4 > x.size
                val why = if (last) "unexpected end of data" else if (c.isHighSurrogate()) "illegal UTF-16 surrogate" else "illegal encoding"
                wrong(x, i, if (last) x.size else i + 2, codec, why, errors, out)
                if (last) break
            }
            i += 2
        }
        return out.toString()
    }

    private val CONTROLS = (0x80..0x9F).map { it.toChar() }.joinToString("")

    /** What the bytes from 128 up are; U+FFFE for none. */
    private val TABLES =
        mapOf(
            "iso-8859-2" to CONTROLS + "\u00a0Ą˘Ł¤ĽŚ§¨ŠŞŤŹ\u00adŽŻ°ą˛ł´ľśˇ¸šşťź˝žżŔÁÂĂÄĹĆÇČÉĘËĚÍÎĎĐŃŇÓÔŐÖ×ŘŮÚŰÜÝŢßŕáâăäĺćçčéęëěíîďđńňóôőö÷řůúűüýţ˙",
            "iso-8859-3" to CONTROLS + "\u00a0Ħ˘£¤\ufffeĤ§¨İŞĞĴ\u00ad\ufffeŻ°ħ²³´µĥ·¸ışğĵ½\ufffeżÀÁÂ\ufffeÄĊĈÇÈÉÊËÌÍÎÏ\ufffeÑÒÓÔĠÖ×ĜÙÚÛÜŬŜßàáâ\ufffeäċĉçèéêëìíîï\ufffeñòóôġö÷ĝùúûüŭŝ˙",
            "iso-8859-4" to CONTROLS + "\u00a0ĄĸŖ¤ĨĻ§¨ŠĒĢŦ\u00adŽ¯°ą˛ŗ´ĩļˇ¸šēģŧŊžŋĀÁÂÃÄÅÆĮČÉĘËĖÍÎĪĐŅŌĶÔÕÖ×ØŲÚÛÜŨŪßāáâãäåæįčéęëėíîīđņōķôõö÷øųúûüũū˙",
            "iso-8859-5" to CONTROLS + "\u00a0ЁЂЃЄЅІЇЈЉЊЋЌ\u00adЎЏАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдежзийклмнопрстуфхцчшщъыьэюя№ёђѓєѕіїјљњћќ§ўџ",
            "iso-8859-6" to CONTROLS + "\u00a0\ufffe\ufffe\ufffe¤\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe،\u00ad\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\u061b\ufffe\ufffe\ufffe\u061f\ufffe\u0621\u0622\u0623\u0624\u0625\u0626\u0627\u0628\u0629\u062a\u062b\u062c\u062d\u062e\u062f\u0630\u0631\u0632\u0633\u0634\u0635\u0636\u0637\u0638\u0639\u063a\ufffe\ufffe\ufffe\ufffe\ufffe\u0640\u0641\u0642\u0643\u0644\u0645\u0646\u0647\u0648\u0649\u064a\u064b\u064c\u064d\u064e\u064f\u0650\u0651\u0652\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe",
            "iso-8859-7" to CONTROLS + "\u00a0‘’£€₯¦§¨©ͺ«¬\u00ad\ufffe―°±²³΄΅Ά·ΈΉΊ»Ό½ΎΏΐΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡ\ufffeΣΤΥΦΧΨΩΪΫάέήίΰαβγδεζηθικλμνξοπρςστυφχψωϊϋόύώ\ufffe",
            "iso-8859-8" to CONTROLS + "\u00a0\ufffe¢£¤¥¦§¨©×«¬\u00ad®¯°±²³´µ¶·¸¹÷»¼½¾\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe‗\u05d0\u05d1\u05d2\u05d3\u05d4\u05d5\u05d6\u05d7\u05d8\u05d9\u05da\u05db\u05dc\u05dd\u05de\u05df\u05e0\u05e1\u05e2\u05e3\u05e4\u05e5\u05e6\u05e7\u05e8\u05e9\u05ea\ufffe\ufffe\u200e\u200f\ufffe",
            "iso-8859-9" to CONTROLS + "\u00a0¡¢£¤¥¦§¨©ª«¬\u00ad®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏĞÑÒÓÔÕÖ×ØÙÚÛÜİŞßàáâãäåæçèéêëìíîïğñòóôõö÷øùúûüışÿ",
            "iso-8859-10" to CONTROLS + "\u00a0ĄĒĢĪĨĶ§ĻĐŠŦŽ\u00adŪŊ°ąēģīĩķ·ļđšŧž―ūŋĀÁÂÃÄÅÆĮČÉĘËĖÍÎÏÐŅŌÓÔÕÖŨØŲÚÛÜÝÞßāáâãäåæįčéęëėíîïðņōóôõöũøųúûüýþĸ",
            "iso-8859-11" to CONTROLS + "\u00a0กขฃคฅฆงจฉชซฌญฎฏฐฑฒณดตถทธนบปผฝพฟภมยรฤลฦวศษสหฬอฮฯะ\u0e31าำ\u0e34\u0e35\u0e36\u0e37\u0e38\u0e39\u0e3a\ufffe\ufffe\ufffe\ufffe฿เแโใไๅๆ\u0e47\u0e48\u0e49\u0e4a\u0e4b\u0e4c\u0e4d\u0e4e๏๐๑๒๓๔๕๖๗๘๙๚๛\ufffe\ufffe\ufffe\ufffe",
            "iso-8859-13" to CONTROLS + "\u00a0”¢£¤„¦§Ø©Ŗ«¬\u00ad®Æ°±²³“µ¶·ø¹ŗ»¼½¾æĄĮĀĆÄÅĘĒČÉŹĖĢĶĪĻŠŃŅÓŌÕÖ×ŲŁŚŪÜŻŽßąįāćäåęēčéźėģķīļšńņóōõö÷ųłśūüżž’",
            "iso-8859-14" to CONTROLS + "\u00a0Ḃḃ£ĊċḊ§Ẁ©ẂḋỲ\u00ad®ŸḞḟĠġṀṁ¶ṖẁṗẃṠỳẄẅṡÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏŴÑÒÓÔÕÖṪØÙÚÛÜÝŶßàáâãäåæçèéêëìíîïŵñòóôõöṫøùúûüýŷÿ",
            "iso-8859-15" to CONTROLS + "\u00a0¡¢£€¥Š§š©ª«¬\u00ad®¯°±²³Žµ¶·ž¹º»ŒœŸ¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿ",
            "iso-8859-16" to CONTROLS + "\u00a0ĄąŁ€„Š§š©Ș«Ź\u00adźŻ°±ČłŽ”¶·žčș»ŒœŸżÀÁÂĂÄĆÆÇÈÉÊËÌÍÎÏĐŃÒÓÔŐÖŚŰÙÚÛÜĘȚßàáâăäćæçèéêëìíîïđńòóôőöśűùúûüęțÿ",
            "windows-1250" to "€\ufffe‚\ufffe„…†‡\ufffe‰Š‹ŚŤŽŹ\ufffe‘’“”•–—\ufffe™š›śťžź\u00a0ˇ˘Ł¤Ą¦§¨©Ş«¬\u00ad®Ż°±˛ł´µ¶·¸ąş»Ľ˝ľżŔÁÂĂÄĹĆÇČÉĘËĚÍÎĎĐŃŇÓÔŐÖ×ŘŮÚŰÜÝŢßŕáâăäĺćçčéęëěíîďđńňóôőö÷řůúűüýţ˙",
            "windows-1251" to "ЂЃ‚ѓ„…†‡€‰Љ‹ЊЌЋЏђ‘’“”•–—\ufffe™љ›њќћџ\u00a0ЎўЈ¤Ґ¦§Ё©Є«¬\u00ad®Ї°±Ііґµ¶·ё№є»јЅѕїАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдежзийклмнопрстуфхцчшщъыьэюя",
            "windows-1252" to "€\ufffe‚ƒ„…†‡ˆ‰Š‹Œ\ufffeŽ\ufffe\ufffe‘’“”•–—˜™š›œ\ufffežŸ\u00a0¡¢£¤¥¦§¨©ª«¬\u00ad®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿ",
            "windows-1253" to "€\ufffe‚ƒ„…†‡\ufffe‰\ufffe‹\ufffe\ufffe\ufffe\ufffe\ufffe‘’“”•–—\ufffe™\ufffe›\ufffe\ufffe\ufffe\ufffe\u00a0΅Ά£¤¥¦§¨©\ufffe«¬\u00ad®―°±²³΄µ¶·ΈΉΊ»Ό½ΎΏΐΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡ\ufffeΣΤΥΦΧΨΩΪΫάέήίΰαβγδεζηθικλμνξοπρςστυφχψωϊϋόύώ\ufffe",
            "windows-1254" to "€\ufffe‚ƒ„…†‡ˆ‰Š‹Œ\ufffe\ufffe\ufffe\ufffe‘’“”•–—˜™š›œ\ufffe\ufffeŸ\u00a0¡¢£¤¥¦§¨©ª«¬\u00ad®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏĞÑÒÓÔÕÖ×ØÙÚÛÜİŞßàáâãäåæçèéêëìíîïğñòóôõö÷øùúûüışÿ",
            "windows-1255" to "€\ufffe‚ƒ„…†‡ˆ‰\ufffe‹\ufffe\ufffe\ufffe\ufffe\ufffe‘’“”•–—˜™\ufffe›\ufffe\ufffe\ufffe\ufffe\u00a0¡¢£₪¥¦§¨©×«¬\u00ad®¯°±²³´µ¶·¸¹÷»¼½¾¿\u05b0\u05b1\u05b2\u05b3\u05b4\u05b5\u05b6\u05b7\u05b8\u05b9\ufffe\u05bb\u05bc\u05bd\u05be\u05bf\u05c0\u05c1\u05c2\u05c3\u05f0\u05f1\u05f2\u05f3\u05f4\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\ufffe\u05d0\u05d1\u05d2\u05d3\u05d4\u05d5\u05d6\u05d7\u05d8\u05d9\u05da\u05db\u05dc\u05dd\u05de\u05df\u05e0\u05e1\u05e2\u05e3\u05e4\u05e5\u05e6\u05e7\u05e8\u05e9\u05ea\ufffe\ufffe\u200e\u200f\ufffe",
            "windows-1256" to "€\u067e‚ƒ„…†‡ˆ‰\u0679‹Œ\u0686\u0698\u0688\u06af‘’“”•–—\u06a9™\u0691›œ\u200c\u200d\u06ba\u00a0،¢£¤¥¦§¨©\u06be«¬\u00ad®¯°±²³´µ¶·¸¹\u061b»¼½¾\u061f\u06c1\u0621\u0622\u0623\u0624\u0625\u0626\u0627\u0628\u0629\u062a\u062b\u062c\u062d\u062e\u062f\u0630\u0631\u0632\u0633\u0634\u0635\u0636×\u0637\u0638\u0639\u063a\u0640\u0641\u0642\u0643à\u0644â\u0645\u0646\u0647\u0648çèéêë\u0649\u064aîï\u064b\u064c\u064d\u064eô\u064f\u0650÷\u0651ù\u0652ûü\u200e\u200f\u06d2",
            "windows-1257" to "€\ufffe‚\ufffe„…†‡\ufffe‰\ufffe‹\ufffe¨ˇ¸\ufffe‘’“”•–—\ufffe™\ufffe›\ufffe¯˛\ufffe\u00a0\ufffe¢£¤\ufffe¦§Ø©Ŗ«¬\u00ad®Æ°±²³´µ¶·ø¹ŗ»¼½¾æĄĮĀĆÄÅĘĒČÉŹĖĢĶĪĻŠŃŅÓŌÕÖ×ŲŁŚŪÜŻŽßąįāćäåęēčéźėģķīļšńņóōõö÷ųłśūüżž˙",
            "windows-1258" to "€\ufffe‚ƒ„…†‡ˆ‰\ufffe‹Œ\ufffe\ufffe\ufffe\ufffe‘’“”•–—˜™\ufffe›œ\ufffe\ufffeŸ\u00a0¡¢£¤¥¦§¨©ª«¬\u00ad®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂĂÄÅÆÇÈÉÊË\u0300ÍÎÏĐÑ\u0309ÓÔƠÖ×ØÙÚÛÜƯ\u0303ßàáâăäåæçèéêë\u0301íîïđñ\u0323óôơö÷øùúûüư₫ÿ",
            "koi8-r" to "─│┌┐└┘├┤┬┴┼▀▄█▌▐░▒▓⌠■∙√≈≤≥\u00a0⌡°²·÷═║╒ё╓╔╕╖╗╘╙╚╛╜╝╞╟╠╡Ё╢╣╤╥╦╧╨╩╪╫╬©юабцдефгхийклмнопярстужвьызшэщчъЮАБЦДЕФГХИЙКЛМНОПЯРСТУЖВЬЫЗШЭЩЧЪ",
            "koi8-u" to "─│┌┐└┘├┤┬┴┼▀▄█▌▐░▒▓⌠■∙√≈≤≥\u00a0⌡°²·÷═║╒ёє╔ії╗╘╙╚╛ґ╝╞╟╠╡ЁЄ╣ІЇ╦╧╨╩╪Ґ╬©юабцдефгхийклмнопярстужвьызшэщчъЮАБЦДЕФГХИЙКЛМНОПЯРСТУЖВЬЫЗШЭЩЧЪ",
        )
}
