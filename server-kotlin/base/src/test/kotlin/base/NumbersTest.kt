package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3: of numbers with a point as texts, of what a letter is, and of what stands too deep in itself. */
class NumbersTest {
    @Test
    fun repr() {
        for ((x, expected) in listOf(
            0.0 to "0.0", -0.0 to "-0.0", 1.0 to "1.0", 0.1 to "0.1", 0.3333333333333333 to "0.3333333333333333",
            0.30000000000000004 to "0.30000000000000004", 1000000000000000.0 to "1000000000000000.0", 1e+16 to "1e+16",
            1.2345678901234568e+17 to "1.2345678901234568e+17", 0.0001 to "0.0001", 1e-05 to "1e-05", 1.5e-07 to "1.5e-07", 5e-324 to "5e-324",
            1.7976931348623157e+308 to "1.7976931348623157e+308", 1e+22 to "1e+22", 1e+23 to "1e+23",
            5.684341886080802e-14 to "5.684341886080802e-14", 4503599627370496.0 to "4503599627370496.0", -2.5 to "-2.5", Double.NaN to "nan",
            Double.POSITIVE_INFINITY to "inf", Double.NEGATIVE_INFINITY to "-inf",
        )) assertEquals(expected, repr(x))
    }

    @Test
    fun format() {
        for ((x, spec, expected) in listOf(
            Triple(2.675, ".2f", "2.67"), Triple(0.125, ".2f", "0.12"), Triple(0.375, ".2f", "0.38"), Triple(2.5, ".0f", "2"),
            Triple(0.5, ".0f", "0"), Triple(1.5, ".0f", "2"), Triple(-0.04, ".1f", "-0.0"), Triple(1e+22, ".0f", "10000000000000000000000"),
            Triple(0.1, ".20f", "0.10000000000000000555"), Triple(999999.5, ".0f", "1000000"), Triple(1234567.891, ",.1f", "1,234,567.9"),
            Triple(1234567.891, ",.0f", "1,234,568"), Triple(3.14159, "+.3f", "+3.142"), Triple(3.14159, "08.3f", "0003.142"),
            Triple(3.14159, ">10.1f", "       3.1"), Triple(3.14159, "<8.1f", "3.1     "), Triple(0.256, ".0%", "26%"),
            Triple(0.12345, ".2%", "12.35%"), Triple(12345.678, "e", "1.234568e+04"), Triple(12345.678, ".2e", "1.23e+04"),
            Triple(0.0, ".2e", "0.00e+00"), Triple(9.995, ".2e", "9.99e+00"), Triple(99999.0, ".3g", "1e+05"), Triple(0.0001, "g", "0.0001"),
            Triple(1.234e-05, "g", "1.234e-05"), Triple(1000000.0, "g", "1e+06"), Triple(123456.0, "g", "123456"),
            Triple(1234567.0, "g", "1.23457e+06"), Triple(100.0, ".3g", "100"), Triple(0.0, "g", "0"), Triple(123.0, ".3", "1.23e+02"),
            Triple(100.0, ".5", "100.0"), Triple(0.5, ".3", "0.5"), Triple(Double.NaN, ".1f", "nan"),
            Triple(Double.POSITIVE_INFINITY, ".2%", "inf%"), Triple(Double.POSITIVE_INFINITY, ".1F", "INF"), Triple(1e-320, ".3e", "1.000e-320"),
        )) assertEquals("$expected by $spec", expected, f(x, spec))
    }

    @Test
    fun round() {
        for ((x, digits, expected) in listOf(
            Triple(2.675, 2, "2.67"), Triple(1.005, 2, "1.0"), Triple(0.15, 1, "0.1"), Triple(0.25, 1, "0.2"), Triple(0.35, 1, "0.3"),
            Triple(1234.5, -2, "1200.0"), Triple(1250.0, -2, "1200.0"), Triple(1350.0, -2, "1400.0"), Triple(5.0, -1, "0.0"),
            Triple(15.0, -1, "20.0"), Triple(-0.04, 1, "-0.0"), Triple(1e+22, 3, "1e+22"), Triple(0.30000000000000004, 17, "0.30000000000000004"),
            Triple(99.995, 2, "100.0"),
        )) assertEquals("${repr(x)} $digits", expected, repr(round(x, digits)))
        assertEquals(listOf(0L, 2L, 2L, 4L, -2L, 1_000_000_000_000_000L), listOf(0.5, 1.5, 2.5, 3.5, -2.5, 1e15).map { round(it) })
    }

    @Test
    fun what_does_not_fit() {
        val big = json.loads("1" + "0".repeat(30))
        for ((x, whole) in listOf<Pair<Any, Long>>(5 to 5L, "7" to 7L, 3.9 to 3L, -3.9 to -3L, true to 1L, 1e12 to 1_000_000_000_000L, "-9223372036854775808" to Long.MIN_VALUE)) {
            assertEquals(repr(x), whole, long(x))
            assertEquals(repr(x), whole, nearLong(x))
        }
        for (x in listOf(1e19, 1e300, "9223372036854775808", "1" + "0".repeat(400), big, 9.223372036854775807E18)) {
            assertEquals(repr(x), Long.MAX_VALUE, nearLong(x))
            assertEquals(repr(x), Int.MAX_VALUE, nearInt(x))
            assertThrows(repr(x), OverflowError::class.java) { long(x) }
            assertThrows(repr(x), ValueError::class.java) { int(x) }
        }
        for (x in listOf(-1e19, "-9223372036854775809", json.loads("-1" + "0".repeat(30)))) assertEquals(repr(x), Pair(Long.MIN_VALUE, Int.MIN_VALUE), Pair(nearLong(x), nearInt(x)))
        assertEquals(listOf(Int.MAX_VALUE, Int.MIN_VALUE, 12), listOf(1e12, -3_000_000_000L, "12").map { nearInt(it) })
        for (f in listOf<(Any?) -> Any>(::int, ::long, ::nearInt, ::nearLong)) {
            assertThrows(ValueError::class.java) { f(Double.NaN) }
            assertThrows(OverflowError::class.java) { f(Double.NEGATIVE_INFINITY) }
            assertThrows(ValueError::class.java) { f("x") }
            assertThrows(TypeError::class.java) { f(null) }
        }
    }

    @Test
    fun what_a_letter_is() {
        for ((x, expected) in listOf(
            "5" to "11011 Nd", "\u0663" to "11011 Nd", "\u00b2" to "10011 No",
            "\u2460" to "10011 No", "\u1369" to "10011 No", "\ud83c\udd01" to "10011 No",
            "\u00bd" to "00011 No", "a" to "00111 Ll", "\u01c5" to "00111 Lt",
            "\u00aa" to "00111 Lo", "\u4e00" to "00111 Lo", "\u0301" to "00001 Mn", "\ud835\udfcf" to "11011 Nd", "\ud83d\ude00" to "00001 So",
            "\u2167" to "00011 Nl", "_" to "00001 Pc", " " to "00001 Zs", "\u200b" to "00000 Cf", "\u00a0" to "00000 Zs", "\u00e9" to "00111 Ll",
            "\u0e33" to "00111 Lo", "\u00ad" to "00000 Cf", "\u2028" to "00000 Zl", "\ud835\udc00" to "00111 Lu",
        )) {
            val said = listOf(x.isdigit(), x.isdecimal(), x.isalpha(), x.isalnum(), x.isprintable()).joinToString("") { if (it) "1" else "0" }
            assertEquals(repr(x), expected, said + " " + unicodedata.category(x))
        }
        assertEquals(listOf(230, 0), listOf("\u0301", "a").map { unicodedata.combining(it) })
        val forms = listOf(unicodedata.normalize("NFC", "e\u0301"), unicodedata.normalize("NFD", "\u00e9"), unicodedata.normalize("NFKC", "\ufb01"))
        assertEquals(listOf("\u00e9", "e\u0301", "fi"), forms)
        assertEquals(listOf("\ud83d\ude00b", 3), listOf("a\ud83d\ude00b".cut(1), len("a\ud83d\ude00b")))
    }

    /** On the small stack that a thread may have: an error, and not the end of everything. */
    @Test
    fun too_deep() {
        var wrong: Throwable? = null
        val t = Thread(null, {
            try {
                for (x in listOf("[", "{\"a\":", "[{\"a\":"))
                    assertEquals("maximum recursion depth exceeded while decoding a JSON value", assertThrows(RuntimeError::class.java) { json.loads(x.repeat(60_000)) }.message)
                val deep = "[".repeat(1000) + "]".repeat(1000)
                val (a, b) = json.loads(deep) to json.loads(deep)
                assertTrue(eq(a, b))
                assertEquals(deep, repr(a))
                assertEquals(deep, json.dumps(a))
                var (one, two) = a to b
                repeat(200) {
                    one = listOf(one)
                    two = listOf(two)
                }
                assertThrows(RuntimeError::class.java) { repr(one) }
                assertThrows(RuntimeError::class.java) { eq(one, two) }
                assertThrows(ValueError::class.java) { json.dumps(one) }
            } catch (e: Throwable) {
                wrong = e
            }
        }, "small", 2 * 1024 * 1024)  // an eighth of what the program gives each thread
        t.start()
        t.join()
        wrong?.let { throw it }
    }

    /** The quick ways for usual numbers say what the long ones say: `f` works with all the digits there are. */
    @Test
    fun the_quick_way_is_the_long_way() {
        val chance = random.Random(5)
        repeat(60_000) {
            val x = (chance.randrange(2_000_000_000) - 1_000_000_000) / listOf(1.0, 3.0, 10.0, 100.0, 1000.0, 1e6, 1e7, 128.0)[chance.randrange(8)]
            val said = repr(x)
            assertEquals(x, said.toDouble(), 0.0)
            val digits = said.filter { it in '0'..'9' }.trimStart('0').trimEnd('0').length
            if (digits > 1) assertTrue("$said is not the shortest", f(x, ".${digits - 1}g").toDouble() != x)
            val places = chance.randrange(8)
            assertEquals(f(x, ".${places}f").toDouble(), round(x, places), 0.0)
        }
        assertEquals("-0.0", base.repr(round(-0.4, 0)))
        assertEquals(listOf(0.0, 2.0, 2.0, 0.12, 2.67), listOf(round(0.5, 0), round(1.5, 0), round(2.5, 0), round(0.125, 2), round(2.675, 2)))
    }
}
