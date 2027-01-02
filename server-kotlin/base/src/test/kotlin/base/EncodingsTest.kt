package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The expected answers are those of Python 3.14.3. */
class EncodingsTest {
    private val ways = listOf("strict", "replace", "ignore", "surrogateescape", "surrogatepass")

    private fun guard(work: () -> String): String = try { work() } catch (e: UnicodeError) { "! ${e.message}" }

    @Test
    fun bytes_to_a_text() {
        for (row in READ) for ((n, expected) in row.drop(2).withIndex())
            assertEquals("${row[0]} ${repr(b(row[1]))} ${ways[n]}", expected, guard { b(row[1]).decode(row[0], ways[n]) })
    }

    @Test
    fun a_text_to_bytes() {
        for (row in WRITTEN) for ((n, expected) in row.drop(2).withIndex())
            assertEquals("${row[0]} ${repr(row[1])} ${ways[n]}", expected, guard { row[1].encode(row[0], ways[n]).decode("latin-1") })
        assertEquals("xn--t-9fab.example", "été.example".encode("idna").decode("ascii"))
    }

    @Test
    fun those_of_east_asia() {
        for ((name, x) in listOf("shift_jis" to "テスト", "Windows-31J" to "テスト", "EUC-JP" to "テスト", "euc-kr" to "한국어", "gbk" to "中文", "gb18030" to "中文", "big5" to "中文"))
            assertEquals(name, x, x.encode(name).decode(name))
        assertEquals("a\ufffd", b("a\u0081").decode("shift_jis", "replace"))
        assertThrows(UnicodeError::class.java) { b("a\u0081").decode("shift_jis") }
    }

    @Test
    fun names() {
        for (x in listOf("UTF8", "utf_8", "U8")) assertEquals("é", b("\u00c3\u00a9").decode(x))
        for (x in listOf("ISO-8859-1", "iso8859-1", "L1")) assertEquals("é", b("\u00e9").decode(x))
        assertEquals("€", b("\u0080").decode("cp1252"))
        assertEquals("unknown encoding: x", assertThrows(LookupError::class.java) { b("a").decode("x") }.message)
        assertThrows(LookupError::class.java) { b("\u00ff").decode("utf-8", "odd") }
        assertEquals("nothing is wrong, and nobody asks", "a", b("a").decode("utf-8", "odd"))
    }

    private companion object {
        /** The bytes, and the text or the error: strict, replace, ignore, surrogateescape, surrogatepass. */
        val READ =
            listOf(
                listOf("utf-8", "\u00ff", "! 'utf-8' codec can't decode byte 0xff in position 0: invalid start byte", "\ufffd", "", "\udcff"),
                listOf("utf-8", "a\u00c3", "! 'utf-8' codec can't decode byte 0xc3 in position 1: unexpected end of data", "a\ufffd", "a", "a\udcc3"),
                listOf("utf-8", "\u00c3(", "! 'utf-8' codec can't decode byte 0xc3 in position 0: invalid continuation byte", "\ufffd(", "(", "\udcc3("),
                listOf("utf-8", "\u00e2\u0082", "! 'utf-8' codec can't decode bytes in position 0-1: unexpected end of data", "\ufffd", "", "\udce2\udc82"),
                listOf("utf-8", "\u00e2(\u00a1", "! 'utf-8' codec can't decode byte 0xe2 in position 0: invalid continuation byte", "\ufffd(\ufffd", "(", "\udce2(\udca1"),
                listOf("utf-8", "\u00ed\u00a0\u0080", "! 'utf-8' codec can't decode byte 0xed in position 0: invalid continuation byte", "\ufffd\ufffd\ufffd", "", "\udced\udca0\udc80", "\ud800"),
                listOf("utf-8", "\u00f0\u009f\u0098x", "! 'utf-8' codec can't decode bytes in position 0-2: invalid continuation byte", "\ufffdx", "x", "\udcf0\udc9f\udc98x"),
                listOf("utf-8", "\u00c0\u0080", "! 'utf-8' codec can't decode byte 0xc0 in position 0: invalid start byte", "\ufffd\ufffd", "", "\udcc0\udc80"),
                listOf("utf-8", "\u00f4\u0090\u0080\u0080", "! 'utf-8' codec can't decode byte 0xf4 in position 0: invalid continuation byte", "\ufffd\ufffd\ufffd\ufffd", "", "\udcf4\udc90\udc80\udc80"),
                listOf("utf-8", "\u00ef\u00bf\u00bd", "\ufffd", "\ufffd", "\ufffd", "\ufffd"),
                listOf("utf-8", "\u00f0\u009f\u0098\u0080", "\ud83d\ude00", "\ud83d\ude00", "\ud83d\ude00", "\ud83d\ude00"),
                listOf("utf-8-sig", "\u00ef\u00bb\u00bfa", "a", "a", "a", "a"),
                listOf("utf-8-sig", "a", "a", "a", "a", "a"),
                listOf("utf-8-sig", "\u00ef\u00bb\u00bf\u00ff", "! 'utf-8' codec can't decode byte 0xff in position 0: invalid start byte", "\ufffd", "", "\udcff"),
                listOf("ascii", "a\u00e9", "! 'ascii' codec can't decode byte 0xe9 in position 1: ordinal not in range(128)", "a\ufffd", "a", "a\udce9"),
                listOf("latin-1", "a\u00e9\u0085", "a\u00e9\u0085", "a\u00e9\u0085", "a\u00e9\u0085", "a\u00e9\u0085"),
                listOf("utf-16", "", "", "", ""),
                listOf("utf-16", "\u00ff\u00fe", "", "", ""),
                listOf("utf-16", "\u00ff\u00fea\u0000b", "! 'utf-16-le' codec can't decode byte 0x62 in position 4: truncated data", "a\ufffd", "a"),
                listOf("utf-16", "a\u0000", "a", "a", "a"),
                listOf("utf-16", "\u00fe\u00ff\u0000a", "a", "a", "a"),
                listOf("utf-16", "\u0000\u00d8a\u0000", "! 'utf-16-le' codec can't decode bytes in position 0-1: illegal UTF-16 surrogate", "\ufffda", "a"),
                listOf("utf-16", "=\u00d8\u0000\u00de", "\ud83d\ude00", "\ud83d\ude00", "\ud83d\ude00"),
                listOf("utf-16-le", "\u00ff\u00fea\u0000", "\ufeffa", "\ufeffa", "\ufeffa"),
                listOf("utf-16-le", "\u0000\u00dc", "! 'utf-16-le' codec can't decode bytes in position 0-1: illegal encoding", "\ufffd", ""),
                listOf("utf-16-be", "\u0000a\u00d8\u0000", "! 'utf-16-be' codec can't decode bytes in position 2-3: unexpected end of data", "a\ufffd", "a"),
                listOf("utf-16-be", "\u00d8=\u00de\u0000", "\ud83d\ude00", "\ud83d\ude00", "\ud83d\ude00"),
                listOf("windows-1252", "\u0080\u0081\u0092", "! 'charmap' codec can't decode byte 0x81 in position 1: character maps to <undefined>", "\u20ac\ufffd\u2019", "\u20ac\u2019", "\u20ac\udc81\u2019"),
                listOf("iso-8859-15", "\u00a4", "\u20ac", "\u20ac", "\u20ac", "\u20ac"),
                listOf("koi8-r", "\u00d0\u00d2\u00c9", "\u043f\u0440\u0438", "\u043f\u0440\u0438", "\u043f\u0440\u0438", "\u043f\u0440\u0438"),
                listOf("windows-1251", "\u00cf\u00f0\u00e8", "\u041f\u0440\u0438", "\u041f\u0440\u0438", "\u041f\u0440\u0438", "\u041f\u0440\u0438"),
            )

        /** The text, and the bytes or the error. */
        val WRITTEN =
            listOf(
                listOf("utf-8", "\u00e9\u20ac\ud83d\ude00", "\u00c3\u00a9\u00e2\u0082\u00ac\u00f0\u009f\u0098\u0080", "\u00c3\u00a9\u00e2\u0082\u00ac\u00f0\u009f\u0098\u0080", "\u00c3\u00a9\u00e2\u0082\u00ac\u00f0\u009f\u0098\u0080", "\u00c3\u00a9\u00e2\u0082\u00ac\u00f0\u009f\u0098\u0080"),
                listOf("utf-8", "\ud800a", "! 'utf-8' codec can't encode character '\\ud800' in position 0: surrogates not allowed", "?a", "a", "! 'utf-8' codec can't encode character '\\ud800' in position 0: surrogates not allowed"),
                listOf("utf-8", "\udcff", "! 'utf-8' codec can't encode character '\\udcff' in position 0: surrogates not allowed", "?", "", "\u00ff"),
                listOf("utf-8-sig", "a", "\u00ef\u00bb\u00bfa", "\u00ef\u00bb\u00bfa", "\u00ef\u00bb\u00bfa", "\u00ef\u00bb\u00bfa"),
                listOf("ascii", "a\u00e9\u20acb", "! 'ascii' codec can't encode characters in position 1-2: ordinal not in range(128)", "a??b", "ab", "! 'ascii' codec can't encode characters in position 1-2: ordinal not in range(128)"),
                listOf("ascii", "\udce9", "! 'ascii' codec can't encode character '\\udce9' in position 0: ordinal not in range(128)", "?", "", "\u00e9"),
                listOf("latin-1", "\u00e9\u20ac", "! 'latin-1' codec can't encode character '\\u20ac' in position 1: ordinal not in range(256)", "\u00e9?", "\u00e9", "! 'latin-1' codec can't encode character '\\u20ac' in position 1: ordinal not in range(256)"),
                listOf("utf-16", "a\ud83d\ude00", "\u00ff\u00fea\u0000=\u00d8\u0000\u00de", "\u00ff\u00fea\u0000=\u00d8\u0000\u00de", "\u00ff\u00fea\u0000=\u00d8\u0000\u00de"),
                listOf("utf-16", "\ud800", "! 'utf-16' codec can't encode character '\\ud800' in position 0: surrogates not allowed", "\u00ff\u00fe?\u0000", "\u00ff\u00fe"),
                listOf("utf-16-be", "a\u20ac", "\u0000a \u00ac", "\u0000a \u00ac", "\u0000a \u00ac"),
                listOf("windows-1252", "\u20ac\u0081", "! 'charmap' codec can't encode character '\\x81' in position 1: character maps to <undefined>", "\u0080?", "\u0080", "! 'charmap' codec can't encode character '\\x81' in position 1: character maps to <undefined>"),
                listOf("windows-1252", "\u2019", "\u0092", "\u0092", "\u0092", "\u0092"),
                listOf("iso-8859-15", "\u20ac", "\u00a4", "\u00a4", "\u00a4", "\u00a4"),
                listOf("koi8-u", "\u0454", "\u00a4", "\u00a4", "\u00a4", "\u00a4"),
            )
    }
}
