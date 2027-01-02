package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected texts are what Python 3.14 answers. */
class JsonTest {
    private val v =
        linkedMapOf<Any?, Any?>(
            "a" to 1, "b" to listOf(1.0, 2.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e16, 1e-7, -0.0, true, null),
            "é" to "é\u2028\u007f\u0001\"\\/\n\ud835\udd4f\udcff", 1 to 2, 2.5 to 3, true to 4, null to 5, "t" to Pair(1, 2), "e" to emptyMap<String, Any?>(), "l" to emptyList<Any?>(),
        )

    @Test
    fun dumps_as_python() {
        assertEquals("""{"a": 1, "b": [1.0, 2.5, NaN, Infinity, -Infinity, 1e+16, 1e-07, -0.0, true, null], "\u00e9": "\u00e9\u2028\u007f\u0001\"\\/\n\ud835\udd4f\udcff", "1": 4, "2.5": 3, "null": 5, "t": [1, 2], "e": {}, "l": []}""".let { it }, json.dumps(v.filterKeys { it != true }.let { m -> LinkedHashMap<Any?, Any?>().apply { for ((k, x) in v) if (k != true) put(k, if (k == 1) 4 else x) } }))
        assertEquals("{\"é\": \"é\u2028\u007f\\u0001\\\"\\\\/\\n\ud835\udd4f\"}", json.dumps(mapOf("é" to "é\u2028\u007f\u0001\"\\/\n\ud835\udd4f"), ensureAscii = false))
        val nested = linkedMapOf("b" to listOf(1, linkedMapOf("c" to 2, "a" to listOf<Int>())), "a" to mapOf<String, Int>())
        assertEquals("{\n  \"a\": {},\n  \"b\": [\n    1,\n    {\n      \"a\": [],\n      \"c\": 2\n    }\n  ]\n}", json.dumps(nested, indent = 2, sortKeys = true))
        assertEquals("[1,{\"a\":2}]", json.dumps(listOf(1, mapOf("a" to 2)), separators = "," to ":"))
        assertEquals("[\n1\n]", json.dumps(listOf(1), indent = 0))
        assertEquals("12345678901234567890", json.dumps(json.loads("12345678901234567890")))
        assertEquals("[3]", json.dumps(listOf(setOf(1, 2)), default = { 3 }))
        assertEquals("Object of type set is not JSON serializable", assertThrows(TypeError::class.java) { json.dumps(setOf(1)) }.message)
        assertThrows(TypeError::class.java) { json.dumps(mapOf(Pair(1, 2) to 3)) }
    }

    @Test
    fun loads_as_python() {
        val wrong =
            listOf(
                "" to "Expecting value: line 1 column 1 (char 0)",
                "  " to "Expecting value: line 1 column 3 (char 2)",
                "{" to "Expecting property name enclosed in double quotes: line 1 column 2 (char 1)",
                "{\"a\"" to "Expecting ':' delimiter: line 1 column 5 (char 4)",
                "{\"a\":}" to "Expecting value: line 1 column 6 (char 5)",
                "{\"a\":1,}" to "Illegal trailing comma before end of object: line 1 column 7 (char 6)",
                "[1,]" to "Illegal trailing comma before end of array: line 1 column 3 (char 2)",
                "[1 2]" to "Expecting ',' delimiter: line 1 column 4 (char 3)",
                "\"abc" to "Unterminated string starting at: line 1 column 1 (char 0)",
                "\"\\x\"" to "Invalid \\escape: line 1 column 2 (char 1)",
                "\"\\u12g4\"" to "Invalid \\uXXXX escape: line 1 column 3 (char 2)",
                "\"a\nb\"" to "Invalid control character at: line 1 column 3 (char 2)",
                "nul" to "Expecting value: line 1 column 1 (char 0)",
                "01" to "Extra data: line 1 column 2 (char 1)",
                "1." to "Extra data: line 1 column 2 (char 1)",
                "-" to "Expecting value: line 1 column 1 (char 0)",
                "{1:2}" to "Expecting property name enclosed in double quotes: line 1 column 2 (char 1)",
                "\n\n {\"a\": tru}" to "Expecting value: line 3 column 8 (char 9)",
                "\ufeff1" to "Unexpected UTF-8 BOM (decode using utf-8-sig): line 1 column 1 (char 0)",
                "{\"a\":1}x" to "Extra data: line 1 column 8 (char 7)",
                "\ud835\udd4f" to "Expecting value: line 1 column 1 (char 0)",
            )
        for ((text, words) in wrong) assertEquals(text, words, assertThrows(JSONDecodeError::class.java) { json.loads(text) }.message)
        assertEquals("RecursionError", traceback.typeName(assertThrows(RecursionError::class.java) { json.loads("[".repeat(100_000)) }))
        val right =
            listOf(
                "1e5" to "100000.0", "-0" to "0", "-0.0" to "-0.0", "12345678901234567890" to "12345678901234567890", "NaN" to "nan", "-Infinity" to "-inf",
                "{\"a\":1,\"b\":2,\"a\":3}" to "{'a': 3, 'b': 2}", "\"\\ud835\\udd4f\"" to "'\ud835\udd4f'", " [ ] " to "[]", "{ \"x\" : [ { } ] }" to "{'x': [{}]}",
            )
        for ((text, shown) in right) assertEquals(text, shown, repr(json.loads(text)))
        assertEquals(3_000_000_000L, json.loads("3000000000"))
        assertEquals(mapOf("a" to 1), json.loads(byteArrayOf(-17, -69, -65) + "{\"a\":1}".toByteArray()))
        assertEquals(mapOf("a" to "é"), json.loads("{\"a\":\"é\"}".toByteArray(Charsets.UTF_16)))
        assertThrows(ValueError::class.java) { json.loads(byteArrayOf(34, -1, 34)) }
        assertThrows(RuntimeError::class.java) { json.loads("[".repeat(100000)) }
        val out = io.StringIO()
        json.dump(listOf(1), out)
        assertEquals(listOf(1), json.load(io.StringIO(out.getvalue())))
    }

    private fun within(seconds: Double, work: () -> Unit) {
        val began = time.monotonic()
        work()
        val took = time.monotonic() - began
        assertTrue("${f(took, ".2f")} s, more than $seconds", took < seconds)
    }

    /** `many` names of 30 letters, all with one `hashCode`. */
    private fun alike(many: Int) = List(many) { n -> (14 downTo 0).joinToString("") { if (n shr it and 1 == 0) "Aa" else "BB" } }

    /** A megabyte each. Python takes 3 ms for the first. */
    @Test
    fun many_names_in_short_time() {
        val names = alike(29_959)
        assertEquals(1, names.map { it.hashCode() }.toSet().size)
        val one = names.joinToString(",", "{", "}") { "\"$it\":1" }
        assertEquals(1_048_566, one.length)
        within(1.0) { assertEquals(names, json.loads(one).let { it as Dict }.keys.toList()) }
        within(1.0) { assertEquals(26_000, (json.loads(names.take(26_000).joinToString(",", "[", "]") { "{\"$it\":1}" }) as List<*>).size) }
        within(1.0) { assertEquals(100, (json.loads(names.take(25_500).chunked(255).joinToString(",", "[", "]") { all -> all.joinToString(",", "{", "}") { "\"$it\":1" } }) as List<*>).size) }
    }

    /** An object with many names is a dict as every other. */
    @Test
    fun many_names_as_few() {
        val names = alike(700) + List(700) { "é$it" }
        val plain = LinkedHashMap<String, Any?>()
        for ((n, name) in names.withIndex()) plain[name] = n
        val d = json.loads(json.dumps(plain)) as Dict
        assertEquals(plain, d)
        assertEquals(d, plain)
        assertEquals(plain.hashCode(), d.hashCode())
        assertEquals(plain.toString(), d.toString())
        assertEquals(json.dumps(plain), json.dumps(d))
        assertEquals(json.dumps(plain, sortKeys = true), json.dumpb(json.loads(json.dumps(d, sortKeys = true))).bytes().decode())
        assertEquals(names, d.keys.toList())
        assertEquals(5 to 705, d[names[5]] to d.getValue("é5"))
        assertTrue(names[5] in d && "é5" in d && "é700" !in d && d["é700"] == null)
        // a name that comes twice stays at its place and has the last value
        val twice = json.loads(names.joinToString(",", "{", ",\"é3\":null}") { "\"$it\":0" }) as Dict
        assertEquals(names, twice.keys.toList())
        assertEquals(listOf(0, null), listOf(twice["é2"], twice.getValue("é3")))
        for (m in listOf(plain, d)) {
            m["new"] = 1
            assertEquals(0, m.remove(names[0]))
            assertEquals(1, m.put(names[1], "x"))
            assertEquals(null, m.remove(names[0]))
            m.entries.first().setValue("y")
            m.entries.removeAll { it.key.startsWith("é") }
            m.keys.remove(names[2])
            m.values.remove(3)
        }
        assertEquals(plain, d)
        assertEquals(listOf(names[1], names[4], "new"), d.keys.toList().let { listOf(it[0], it[1], it.last()) })
        assertEquals("y", d[names[1]])
        d.clear()
        assertEquals("{}", json.dumps(d))
    }

    /** Anything by chance: the bytes that [json.dumpb] writes are those of `dumps(...).encode()`, and so are its errors. */
    @Test
    fun bytes_at_once() {
        val chance = random.Random(11)
        val signs = listOf("a", "B", " ", "\"", "\\", "\n", "\u0001", "\u007f", "\u0080", "é", "߿", "ࠀ", "漢", "\uffff", "🎵", "\ud83d", "\udc00")
        fun text(odd: Int) = (0 until chance.randrange(if (chance.randrange(20) == 0) 700 else 12)).joinToString("") { signs[chance.randrange(odd)] }
        fun any(deep: Int, odd: Int): Any? =
            when (chance.randrange(if (deep > 3) 7 else 10)) {
                0 -> null
                1 -> chance.randrange(2) == 0
                2 -> chance.randrange(100) - 50
                3 -> Double.fromBits(chance.getrandbits(64).toLong())
                4 -> (chance.randrange(4_000_000) - 2_000_000) / listOf(1.0, 10.0, 1000.0, 1e6)[chance.randrange(4)]
                5 -> chance.getrandbits(63).toLong() shr chance.randrange(63)
                6 -> text(odd)
                7 -> List(chance.randrange(4)) { any(deep + 1, odd) }
                8 -> Pair(any(deep + 1, odd), any(deep + 1, odd))
                else -> dictOf(*Array(chance.randrange(5)) { text(odd) to any(deep + 1, odd) })
            }
        repeat(3000) {
            val x = any(0, 15)
            for (ascii in listOf(true, false)) assertEquals(json.dumps(x, ensureAscii = ascii), json.dumpb(x, ensureAscii = ascii).bytes().decode())
            val half = any(0, 17)
            val said = runCatching { json.dumps(half, ensureAscii = false).encode().decode() }
            val now = runCatching { json.dumpb(half, ensureAscii = false).bytes().decode() }
            assertEquals(said.exceptionOrNull()?.message ?: said.getOrNull(), now.exceptionOrNull()?.message ?: now.getOrNull())
        }
        val long = List(5000) { dictOf("title" to "x".repeat(it % 90) + "é", "n" to it) }
        val b = json.dumpb(long, ensureAscii = false)
        assertEquals(json.dumps(long, ensureAscii = false), b.bytes().decode())
        assertEquals(len(b), b.bytes().size)
        assertEquals(hashlib.sha256(b.bytes()).hexdigest(), hashlib.sha256(b).hexdigest())
        assertEquals(b.bytes().toList(), gzip.decompress(gzip.compress(b, 5, mtime = 0).bytes()).toList())
        assertEquals(gzip.compress(b.bytes(), 5, mtime = 0).toList(), gzip.compress(b, 5, mtime = 0).bytes().toList())
    }

    private class Between(out: IO) : IO by out {
        private val out = out
        var looked = 0
        var bytes = 0

        override fun write(b: ByteArray): Int {
            looked++
            bytes += b.size
            return out.write(b)
        }
    }

    /** Who stands between and has a `write` of its own is asked for every byte. */
    @Test
    fun pieces_pass_by_nobody() {
        val b = json.dumpb(List(40_000) { dictOf("n" to it, "title" to "é$it") }, ensureAscii = false)
        val out = io.BytesIO()
        val between = Between(out)
        between.write(b)
        assertEquals(len(b), between.bytes)
        assertTrue("${between.looked}", between.looked > 1)
        assertEquals(b.bytes().toList(), out.getvalue().toList())
        val one = Between(out)
        one.write(json.dumpb(dictOf("a" to 1)))
        assertEquals(1 to 8, one.looked to one.bytes)
        for (n in listOf(5, -1, Int.MAX_VALUE)) assertThrows("$n", IndexError::class.java) { Pieces(listOf(ByteArray(4)), listOf(n)) }
    }
}
