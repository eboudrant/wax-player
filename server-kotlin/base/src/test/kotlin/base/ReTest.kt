package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** `re_cases.json`: what Python 3.14 answers for every pattern of the server, on a few texts. A text without a match is only its number. */
class ReTest {
    private fun bytes(x: String) = x.toByteArray(Charsets.ISO_8859_1)

    private fun latin(x: ByteArray?) = x?.let { String(it, Charsets.ISO_8859_1) }

    private fun seen(m: re.Match?): Any? = m?.let { listOf(it.start(), it.end(), it.group(), it.groups()) }

    private fun seen(m: re.BytesMatch?): Any? = m?.let { listOf(it.start(), it.end(), latin(it.group()), it.groups().map(::latin)) }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun every_pattern_of_the_server() {
        val table = json.loads(javaClass.getResourceAsStream("/re_cases.json")!!.readBytes()) as Dict
        val texts = table.list<String>("texts")
        val wrong = mutableListOf<String>()
        var checked = 0
        for (row in table.list<List<Any?>>("patterns")) {
            val pattern = row[0] as String
            val flags = row[1] as Int
            val cases = row[4] as List<Any?>
            fun check(what: String, text: String, expected: Any?, got: () -> Any?) {
                checked++
                val g = try { got() } catch (e: Exception) { e.toString() }
                if (!eq(expected, g)) wrong.add("${repr(pattern)} flags=$flags $what ${repr(text)}: Python ${repr(expected)}, here ${repr(g)}")
            }
            if (row[2] as Boolean) {
                val c = re.compile(bytes(pattern), flags)
                for (case in cases) {
                    val one = case as? List<Any?>
                    val t = texts[(one?.get(0) ?: case) as Int]
                    val b = if (t.all { it.code < 256 }) bytes(t) else t.toByteArray()
                    check("search", t, one?.get(1)) { seen(c.search(b)) }
                    if (one != null) {
                        check("match", t, one[2]) { seen(c.match(b)) }
                        check("fullmatch", t, one[3]) { seen(c.fullmatch(b)) }
                    }
                }
                continue
            }
            val c = re.compile(pattern, flags)
            assertEquals(pattern, row[3], c.groups)
            for (case in cases) {
                val one = case as? List<Any?>
                val t = texts[(one?.get(0) ?: case) as Int]
                check("search", t, one?.get(1)) { seen(c.search(t)) }
                if (one == null) continue
                check("match", t, one[2]) { seen(c.match(t)) }
                check("fullmatch", t, one[3]) { seen(c.fullmatch(t)) }
                check("findall", t, one[4]) { if (c.groups > 1) c.findallGroups(t) else c.findall(t) }
                check("sub", t, one[5]) { c.sub("<\\g<0>>" + if (c.groups > 0) "\\1" else "", t) }
                check("split", t, one[6]) { c.split(t) }
            }
        }
        assertEquals("of $checked:\n" + wrong.take(60).joinToString("\n"), 0, wrong.size)
    }

    @Test
    fun the_ways_of_python() {
        assertEquals("ab\\ c\\.d\\-e\\#\\&\\~", re.escape("ab c.d-e#&~"))
        assertEquals("-a-b--d-", re.sub("x*", "-", "abxd"))
        assertEquals("abXX", re.sub("""\s*$""", "X", "ab  "))
        assertEquals(">a\n>", re.sub("^", ">", "a\n", flags = re.M))
        assertEquals("b a \\ \n", re.sub("""(?P<x_1>a) (b)""", """\2 \g<x_1> \\ \n""", "a b"))
        assertEquals("Xaaa", re.sub("a", "X", "aaaa", count = 1))
        assertEquals(listOf("a", ",", "b", ";", "c"), re.split("([,;])", "a,b;c"))
        assertEquals(listOf("a", "b,c"), re.split(",", "a,b,c", maxsplit = 1))
        val m = re.search("""(?P<first_name>\w+) (?P=first_name)""", "\ud835\udd4f hey hey")!!
        assertEquals("hey", m.group("first_name"))
        assertEquals(2, m.start())
        assertEquals(9, m.end())
        assertEquals(listOf("hey hey", "hey"), m.group(0, 1))
        assertNull(re.match("""(a)?b""", "b")!![1])
        assertEquals("d", re.match("""(a)?b""", "b")!!.groups("d")[0])
        assertThrows(re.error::class.java) { re.compile("(a") }
    }

    /** What follows a match that took nothing: one that takes something at the same place, as Python has it since 3.7. */
    @Test
    fun after_nothing_comes_something() {
        val cases =
            listOf(
                listOf("^.*?(?=: )", ": a: b", "--: b", "[[0, 0], [0, 3]]"),
                listOf("x*", "axxb", "-a--b-", "[[0, 0], [1, 3], [3, 3], [4, 4]]"),
                listOf("x*?", "axx", "-a-----", "[[0, 0], [1, 1], [1, 2], [2, 2], [2, 3], [3, 3]]"),
                listOf("a|b*?", "ab", "----", "[[0, 1], [1, 1], [1, 2], [2, 2]]"),
                listOf("(?=b)|b", "abb", "a----", "[[1, 1], [1, 2], [2, 2], [2, 3]]"),
                listOf("x*?(?=y)", "xxyxy", "--y--y", "[[0, 2], [2, 2], [3, 4], [4, 4]]"),
                listOf("|ab", "ab ab", "--- ---", "[[0, 0], [0, 2], [2, 2], [3, 3], [3, 5], [5, 5]]"),
                listOf("\\b|a", "aa a", "---- ---", "[[0, 0], [0, 1], [1, 2], [2, 2], [3, 3], [3, 4], [4, 4]]"),
                listOf("^|😀", "😀😀", "---", "[[0, 0], [0, 1], [1, 2]]"),
                listOf("\$|x", "x\n", "--\n-", "[[0, 1], [1, 1], [2, 2]]"),
                listOf("x*?", "😀x😀", "-😀---😀-", "[[0, 0], [1, 1], [1, 2], [2, 2], [3, 3]]"),
                listOf("(?<=a)|b", "abab", "a--a--", "[[1, 1], [1, 2], [3, 3], [3, 4]]"),
                listOf("", "a😀b", "-a-😀-b-", "[[0, 0], [1, 1], [2, 2], [3, 3]]"),
                listOf("a*?\$", "baa", "b--", "[[1, 3], [3, 3]]"),
                listOf("(a)|(b)?", "abc", "---c-", "[[0, 1], [1, 2], [2, 2], [3, 3]]"),
            )
        for ((p, x, sub, spans) in cases) assertEquals(p, listOf(sub, spans), listOf(re.sub(p, "-", x), re.finditer(p, x).toList().joinToString(", ", "[", "]") { "[${it.start()}, ${it.end()}]" }))
    }

    /** A row gives back what it took only where that can be of use. The places are those that Python finds, one line for each of [GIVEN]. */
    @Test
    fun what_a_row_gives_back() {
        val found = listOf(
            "\\s*:" to "0,4\n\n\n\n\n\n\n0,1 1,2 2,3 3,5\n0,5\n\n\n\n\n\n5,7\n\n\n",
            "\\s+:" to "0,4\n\n\n\n\n\n\n3,5\n0,5\n\n\n\n\n\n5,7\n\n\n",
            "a*ab" to "\n0,4 5,8\n0,2 3,5\n\n\n\n\n\n\n0,3 6,8\n\n\n\n5,8\n\n0,2\n\n",
            "a*b" to "\n0,4 5,8\n0,2 3,5\n\n5,6\n4,5\n2,3\n\n\n0,3 6,8\n\n\n\n5,8\n4,5\n0,2\n\n",
            "[a-c]*c" to "\n\n0,6\n\n\n\n4,5\n\n\n\n\n\n\n0,4 5,9\n8,9\n4,5\n\n",
            "[a-c]*[x-z]" to "5,6\n\n0,7\n0,1 1,2 3,4 4,5 5,6 7,8 8,9 9,10 10,11 11,12\n\n\n\n\n\n\n\n\n\n\n\n\n30,31\n0,1 1,2 2,3 3,4 4,5 5,6",
            "\\s*\\s" to "0,3 4,5\n4,5\n\n2,3 6,7\n4,5\n3,4\n\n3,4\n0,4\n5,6\n2,3\n0,3\n\n4,5\n1,2 3,4 5,6 7,8\n3,4\n0,27 28,30\n",
            "\\s{1,3}:" to "0,4\n\n\n\n\n\n\n3,5\n1,5\n\n\n\n\n\n5,7\n\n\n",
            "\\s{2,}[:|]" to "0,4\n\n\n\n\n\n\n\n0,5\n\n\n\n\n\n\n\n\n",
            "(?:\\s*:)+" to "0,4\n\n\n\n\n\n\n0,5\n0,5\n\n\n\n\n\n5,7\n\n\n",
            "(\\s*):(\\s*)\\|" to "\n\n\n\n\n\n\n\n0,6,0,4,5,5\n\n\n\n\n\n\n\n\n",
            "\\d*[^\\d]" to "0,1 1,2 2,3 3,4 4,5 5,6\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8\n0,1 1,2 2,3 3,4 4,5 5,6 6,7\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9 9,10 10,11 11,12\n0,3 3,5 5,6\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9\n0,1 1,2 2,3 3,4\n0,1 1,2 2,3\n\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9 9,10 10,11 11,12 12,13 13,14 14,15 15,16 16,17 17,18 18,19 19,20 20,21 21,22 22,23 23,24 24,25 25,26 26,27 27,28 28,29 29,30 30,31\n0,1 1,2 2,3 3,4 4,5 5,6",
            "\\d*\\D" to "0,1 1,2 2,3 3,4 4,5 5,6\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8\n0,1 1,2 2,3 3,4 4,5 5,6 6,7\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9 9,10 10,11 11,12\n0,3 3,5 5,6\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9\n0,1 1,2 2,3 3,4\n0,1 1,2 2,3\n\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9 9,10 10,11 11,12 12,13 13,14 14,15 15,16 16,17 17,18 18,19 19,20 20,21 21,22 22,23 23,24 24,25 25,26 26,27 27,28 28,29 29,30 30,31\n0,1 1,2 2,3 3,4 4,5 5,6",
            "[0-9]*[a-z]+" to "5,6\n0,4 5,8\n0,7\n0,2 3,6 7,12\n0,3 5,6\n1,2 4,5\n0,1 2,3 4,5\n\n\n0,5 6,9\n\n\n\n0,4 5,9\n0,1 4,5 8,9\n0,2 4,5\n30,31\n0,6",
            "x{2,3}y" to "\n\n\n3,6 8,12\n\n\n\n\n\n\n\n\n\n\n\n\n\n",
            "x{0,2}x" to "5,6\n\n6,7\n0,2 3,5 7,10 10,11\n\n\n\n\n\n\n\n\n\n\n\n\n30,31\n0,3 3,6",
            "(?i)a*B" to "\n0,4 5,8\n0,2 3,5\n\n5,6\n0,3 4,5\n2,3\n\n\n0,3 6,8\n\n\n\n5,8\n4,5\n0,2\n\n",
            "(?i)[a-c]*[D-F]" to "\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n",
            "\\w*-" to "\n\n\n\n\n\n0,4\n\n\n\n\n\n\n\n2,3\n\n\n",
            "\\w*_" to "\n\n\n\n\n\n0,2 4,6\n\n\n\n\n\n\n\n\n\n\n",
            "(a*)b\\1" to "\n3,4,3,3 7,8,7,7\n1,2,1,1 4,5,4,4\n\n5,6,5,5\n4,5,4,4\n2,3,2,2\n\n\n0,5,0,2 6,9,6,7\n\n\n\n7,8,7,7\n4,5,4,4\n1,2,1,1\n\n",
            "\\s*(?=:)" to "0,3 3,3\n\n\n\n\n\n\n0,0 1,1 2,2 3,4 4,4\n0,4 4,4\n\n\n\n\n\n5,6 6,6\n\n\n",
            "(?<=\\s):\\s*[a-z]" to "3,6\n\n\n\n\n\n\n\n\n\n\n\n\n\n6,9\n\n\n",
            "[^:]*:" to "0,4\n\n\n\n\n\n\n0,1 1,2 2,3 3,5\n0,5\n\n\n\n\n\n0,7\n\n\n",
            "[ -~]*\u00e9" to "\n\n\n\n\n\n\n\n\n\n0,1 1,2 2,4\n\n\n\n\n\n\n",
            "[a-z\u00e9]*[^a-z]" to "0,1 1,2 2,3 3,4 4,5\n0,5\n\n0,3 3,7\n0,1 1,2 2,4 4,5\n0,1 1,3 3,4\n0,2 2,4 4,6\n0,1 1,2 2,3 3,4 4,5\n0,1 1,2 2,3 3,4 4,5 5,6\n0,6\n0,3 3,4\n0,1 1,2 2,3\n\n0,5\n0,2 2,3 3,4 4,6 6,7 7,8\n0,3 3,4\n0,1 1,2 2,3 3,4 4,5 5,6 6,7 7,8 8,9 9,10 10,11 11,12 12,13 13,14 14,15 15,16 16,17 17,18 18,19 19,20 20,21 21,22 22,23 23,24 24,25 25,26 26,27 27,28 28,29 29,30\n",
            "a*(?:b|ac)" to "\n0,4 5,8\n0,2 3,5\n\n5,6\n4,5\n2,3\n\n\n0,3 6,8\n\n\n\n0,4 5,8\n4,5\n0,2\n\n",
            "a*\$" to "6,6\n8,8\n7,7\n12,12\n6,6\n5,5\n6,6\n5,5\n6,6\n8,9 9,9\n4,4\n3,3\n0,0\n9,9\n9,9\n5,5\n31,31\n6,6",
            "(?:a*b)*c" to "\n\n0,3 3,6\n\n\n\n4,5\n\n\n\n\n\n\n3,4 5,9\n8,9\n4,5\n\n",
            "\\s*[:|\\u00b7\\u2022]\\s+|\\s+[-\\u2013\\u2014/]\\s+" to "0,5\n\n\n\n\n\n\n2,4\n\n\n\n\n\n\n1,4 5,8\n2,4\n0,30\n",
        )
        for ((pattern, all) in found) for ((text, places) in GIVEN.zip(all.split("\n"))) {
            val said = re.finditer(pattern, text).joinToString(" ") { m -> (0..m.re.groups).joinToString(",") { "${m.start(it)},${m.end(it)}" } }
            assertEquals("$pattern in '$text'", places, said)
        }
    }

    private val GIVEN = listOf("   : x", "aaab aab", "abcabcx", "xx xxy xxxxy", "12a3 b", "AaB b", "a_b-c_", "::: :", "  \u0009 :|", "aabaa aba", "\u00e9\u00e9 \u00e9", "   ", "", "aaac aabc", "a - b : c", "ab\u2022 c", "                           \u2014  x", "xxxxxx")
}
