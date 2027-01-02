package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3: of its bytes, of the digits of other scripts, and of `sum`. */
class BytesTest {
    private fun same(expected: List<String>, got: List<ByteArray>) = assertEquals(expected, got.map { it.decode("latin-1") })

    private fun same(expected: String, got: ByteArray) = assertEquals(expected, got.decode("latin-1"))

    @Test
    fun how_it_begins_and_ends() {
        assertTrue(b("GIF89a..").startsWith(b("GIF87a"), b("GIF89a")))
        assertFalse(b("GI").startsWith(b("GIF87a"), b("GIF89a")))
        assertTrue(b("line\n").endsWith(b("\n")) && b("x").endsWith(b("")))
        same("x", b("data: x").removeprefix(b("data: ")))
        same("data", b("data.gz").removesuffix(b(".gz")))
        same("x", b("x").removesuffix(b("")))
    }

    @Test
    fun what_is_in_it() {
        val x = b("a--b--c")
        assertEquals(listOf(1, 4, -1, 4, -1, 1), listOf(x.find(b("--")), x.find(b("--"), 2), x.find(b("--"), 5), x.rfind(b("--")), x.find(b("--"), 2, 5), x.find(b("--"), -9, -4)))
        assertEquals(listOf(2, 8, 1), listOf(x.count(b("--")), x.count(b("")), b("aaa").count(b("aa"))))
        assertEquals("subsection not found", assertThrows(ValueError::class.java) { x.index(b("+")) }.message)
        assertTrue(b("b-") in x && b("") in x)
        assertFalse(b("bc") in x)
    }

    @Test
    fun something_in_its_place() {
        same("\u00ff\u0000a\u00ff\u0000", b("\u00ffa\u00ff").replace(b("\u00ff"), b("\u00ff\u0000")))
        same("xa", b("aa").replace(b("a"), b("x"), 1))
        same("-a-b-", b("ab").replace(b(""), b("-")))
        same("-ab", b("ab").replace(b(""), b("-"), 1))
    }

    @Test
    fun without_what_is_around_it() {
        same("a \u0000", b(" \t\r\n\u000b\u000ca \u0000\n").strip())
        same("\u001ca\u0085", b("\u001ca\u0085 ").strip())
        same("a", b("\u0000a\u0000\u0000").strip(b("\u0000")))
        same("k", b("k==").rstrip(b("=")))
        same("", b("  ").lstrip())
    }

    @Test
    fun in_parts() {
        same(listOf("a", "", "b"), b("a\u0000\u0000b").split(b("\u0000")))
        same(listOf("head", "a\r\n\r\nb"), b("head\r\n\r\na\r\n\r\nb").split(b("\r\n\r\n"), 1))
        same(listOf(""), b("").split(b(",")))
        same(listOf("a", "b"), b(" a \n b ").split())
        same(listOf("a", "b c "), b(" a  b c ").split(null, 1))
        same(listOf(), b("  ").split())
        assertEquals("empty separator", assertThrows(ValueError::class.java) { b("a").split(b("")) }.message)
        same(listOf("a", "b", "", "c\u000bd\u0085"), b("a\nb\r\n\rc\u000bd\u0085").splitlines())
        same(listOf("a\n", "b\r\n", "c"), b("a\nb\r\nc").splitlines(keepends = true))
        same(listOf("a", "=", "b=c"), b("a=b=c").partition(b("=")).toList())
        same(listOf("a=b", "=", "c"), b("a=b=c").rpartition(b("=")).toList())
        same(listOf("abc", "", ""), b("abc").partition(b("=")).toList())
        same(listOf("", "", "abc"), b("abc").rpartition(b("=")).toList())
        same("AZ{\u00e9", b("az{\u00e9").upper())
    }

    @Test
    fun digits_of_other_scripts() {
        for ((x, n) in listOf("\u0663" to 3, " \uff11\uff12 " to 12, "-\u0967_\u0968" to -12, "\ud835\udfcf" to 1, "\ud835\udfff" to 9, "1\u0663" to 13)) assertEquals(repr(x), n, int(x))
        assertEquals(3.5, float("\u0663.\u0665"), 0.0)
        assertEquals(10.0, float("1e\u0661"), 0.0)
        for (x in listOf("\u00b2", "\u2460", "\u4e09", "", "_1", "1__2")) assertThrows(x, ValueError::class.java) { int(x) }
        assertEquals("invalid literal for int() with base 10: '\u00b2\\u3000'", assertThrows(ValueError::class.java) { int("\u00b2\u3000") }.message)
    }

    @Test
    fun sums() {
        assertEquals(1.0, List(10) { 0.1 }.sum(), 0.0)
        assertEquals(2.0, listOf(1.0, 1e100, 1.0, -1e100).sum(), 0.0)
        assertEquals(0.6, sequenceOf(0.1, 0.2, 0.3).sum(), 0.0)
        assertEquals("inf", repr(listOf(1e308, 1e308, 1.0).sum()))
        assertEquals("nan", repr(listOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).sum()))
        assertEquals("0.0", repr(listOf(-0.0).sum()))
        assertEquals(1.0, (1..10).sumOf { 0.1 }, 0.0)
        assertEquals(listOf<Any>(6, 6L, 3), listOf<Any>(listOf(1, 2, 3).sumOf { it }, listOf(1, 2, 3).sumOf { it.toLong() }, mapOf(1 to 1, 2 to 2).values.sum()))
    }
}
