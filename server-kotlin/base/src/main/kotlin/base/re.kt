/** Python's `re`: a pattern is written as in Python and turned into Java's here. */
package base

/** The place after the one at `i`, which may take two Chars. */
internal fun pointAt(x: String, i: Int): Int {
    val c = x[i]
    return if (isHigh(c) && i + 1 < x.length && isLow(x[i + 1])) 0x10000 + ((c.code - 0xd800) shl 10) + (x[i + 1].code - 0xdc00) else c.code
}

internal fun widthOf(point: Int): Int = if (point > 0xffff) 2 else 1

internal fun addPoint(to: StringBuilder, point: Int) {
    if (point > 0xffff) to.append((0xd800 + ((point - 0x10000) shr 10)).toChar()).append((0xdc00 + ((point - 0x10000) and 0x3ff)).toChar()) else to.append(point.toChar())
}

/** How many characters, as Python counts them, stand between two places. */
internal fun pointsIn(x: String, from: Int, to: Int): Int {
    var n = maxOf(0, to - from)
    for (i in from + 1 until to) if (isLow(x[i]) && isHigh(x[i - 1])) n--
    return n
}

object re {
    val I = 2
    val IGNORECASE = 2
    val M = 8
    val MULTILINE = 8
    val S = 16
    val DOTALL = 16
    val ASCII = 256

    class error(words: String) : Exception(words)

    /** By their text and flags. Another map takes the place of this one when a pattern comes in, so that nobody who looks has to wait. */
    @kotlin.concurrent.Volatile private var made: Map<String, List<Pattern>> = emptyMap()
    private val lock = Guard()

    fun compile(pattern: String, flags: Int = 0): Pattern {
        val known = made[pattern]
        if (known != null) for (p in known) if (p.flags == flags) return p
        val p = Pattern(pattern, flags)
        lock.hold { if (made.size < 2000) made = HashMap(made).also { it[pattern] = it[pattern].orEmpty() + p } }
        return p
    }

    fun compile(pattern: Pattern, flags: Int = 0): Pattern = if (flags == 0) pattern else throw ValueError("cannot process flags argument with a compiled pattern")

    fun compile(pattern: ByteArray, flags: Int = 0): BytesPattern = BytesPattern(pattern, flags)

    fun match(pattern: String, string: String, flags: Int = 0): Match? = compile(pattern, flags).match(string)

    fun fullmatch(pattern: String, string: String, flags: Int = 0): Match? = compile(pattern, flags).fullmatch(string)

    fun search(pattern: String, string: String, flags: Int = 0): Match? = compile(pattern, flags).search(string)

    fun match(pattern: ByteArray, string: ByteArray, flags: Int = 0): BytesMatch? = compile(pattern, flags).match(string)

    fun fullmatch(pattern: ByteArray, string: ByteArray, flags: Int = 0): BytesMatch? = compile(pattern, flags).fullmatch(string)

    fun search(pattern: ByteArray, string: ByteArray, flags: Int = 0): BytesMatch? = compile(pattern, flags).search(string)

    fun sub(pattern: String, repl: String, string: String, count: Int = 0, flags: Int = 0): String = compile(pattern, flags).sub(repl, string, count)

    fun sub(pattern: String, repl: (Match) -> String, string: String, count: Int = 0, flags: Int = 0): String = compile(pattern, flags).sub(repl, string, count)

    fun split(pattern: String, string: String, maxsplit: Int = 0, flags: Int = 0): MutableList<String> = compile(pattern, flags).split(string, maxsplit)

    fun findall(pattern: String, string: String, flags: Int = 0): MutableList<String> = compile(pattern, flags).findall(string)

    fun findallGroups(pattern: String, string: String, flags: Int = 0): MutableList<List<String>> = compile(pattern, flags).findallGroups(string)

    fun finditer(pattern: String, string: String, flags: Int = 0): Sequence<Match> = compile(pattern, flags).finditer(string)

    fun escape(pattern: String): String =
        buildString {
            for (c in pattern) {
                if (c in "()[]{}?*+-|^$\\.&~# \t\n\r\u000b\u000c") append('\\')
                append(c)
            }
        }

    class Pattern internal constructor(val pattern: String, val flags: Int) {
        private val translated = Translator(pattern, flags).run()
        private val engine = translated.first
        val groupindex: Map<String, Int> = translated.second
        val groups: Int = engine.groups

        private fun taken(at: IntArray, string: String): Match = Match(this, string, at)

        fun match(string: String): Match? = engine.match(string)?.let { taken(it, string) }

        fun fullmatch(string: String): Match? = engine.fullmatch(string)?.let { taken(it, string) }

        fun search(string: String): Match? = engine.scan(string)()?.let { taken(it, string) }

        fun finditer(string: String): Sequence<Match> = Sequence {
            val next = engine.scan(string)
            generateSequence { next()?.let { taken(it, string) } }.iterator()
        }

        private fun part(at: IntArray, n: Int, string: String): String = if (at[2 * n] < 0) "" else string.substring(at[2 * n], at[2 * n + 1])

        fun findall(string: String): MutableList<String> {
            if (groups > 1) throw TypeError("this pattern has $groups groups: findallGroups")
            val out = mutableListOf<String>()
            val next = engine.scan(string)
            while (true) out.add(part(next() ?: return out, groups, string))
        }

        fun findallGroups(string: String): MutableList<List<String>> {
            val out = mutableListOf<List<String>>()
            val next = engine.scan(string)
            while (true) {
                val at = next() ?: return out
                out.add((1..groups).map { part(at, it, string) })
            }
        }

        fun sub(repl: String, string: String, count: Int = 0): String {
            if ('\\' !in repl) return sub({ repl }, string, count)
            val parts = template(repl)
            return sub({ m -> parts.joinToString("") { if (it is Int) m.group(it) ?: "" else it as String } }, string, count)
        }

        fun sub(repl: (Match) -> String, string: String, count: Int = 0): String {
            if (count < 0) return string
            val next = engine.scan(string)
            var out: StringBuilder? = null
            var from = 0
            var n = 0
            while (count == 0 || n < count) {
                val at = next() ?: break
                val b = out ?: StringBuilder(string.length + 16).also { out = it }
                b.append(string, from, at[0]).append(repl(taken(at, string)))
                from = at[1]
                n++
            }
            return out?.append(string, from, string.length)?.toString() ?: string
        }

        /** A group that took no part is "" here, where Python has None. */
        fun split(string: String, maxsplit: Int = 0): MutableList<String> {
            val out = mutableListOf<String>()
            val next = engine.scan(string)
            var from = 0
            var n = 0
            while (maxsplit >= 0 && (maxsplit == 0 || n < maxsplit)) {
                val at = next() ?: break
                out.add(string.substring(from, at[0]))
                for (g in 1..groups) out.add(part(at, g, string))
                from = at[1]
                n++
            }
            out.add(string.substring(from))
            return out
        }

        private fun template(repl: String): List<Any> {
            val out = mutableListOf<Any>()
            val text = StringBuilder()
            fun group(n: Int) {
                if (n > groups) throw error("invalid group reference $n")
                if (text.isNotEmpty()) out.add(text.toString())
                text.clear()
                out.add(n)
            }
            var i = 0
            while (i < repl.length) {
                val c = repl[i++]
                if (c != '\\') {
                    text.append(c)
                    continue
                }
                if (i == repl.length) throw error("bad escape (end of pattern)")
                val d = repl[i++]
                if (d == 'g') {
                    val end = repl.indexOf('>', i)
                    if (i >= repl.length || repl[i] != '<' || end < 0) throw error("missing <")
                    val name = repl.substring(i + 1, end)
                    i = end + 1
                    group(name.toIntOrNull() ?: groupindex[name] ?: throw IndexError("unknown group name '$name'"))
                } else if (d == '0') {
                    var v = 0
                    var k = 0
                    while (k < 2 && i < repl.length && repl[i] in '0'..'7') {
                        v = v * 8 + (repl[i++] - '0')
                        k++
                    }
                    text.append(v.toChar())
                } else if (d in '1'..'9') {
                    var n = d - '0'
                    if (i < repl.length && repl[i] in '0'..'9') {
                        if (d in '0'..'7' && repl[i] in '0'..'7' && i + 1 < repl.length && repl[i + 1] in '0'..'7') {
                            text.append(repl.substring(i - 1, i + 2).toInt(8).toChar())
                            i += 2
                            continue
                        }
                        n = n * 10 + (repl[i++] - '0')
                    }
                    group(n)
                } else {
                    val at = "ntrfvab\\".indexOf(d)
                    if (at >= 0) text.append("\n\t\r\u000c\u000b\u0007\b\\"[at])
                    else if (d in 'a'..'z' || d in 'A'..'Z') throw error("bad escape \\$d")
                    else text.append('\\').append(d)
                }
            }
            if (text.isNotEmpty()) out.add(text.toString())
            return out
        }

        override fun toString(): String = "re.compile(${repr(pattern)})"
    }

    /** Where `start`, `end` and `span` tell a place, it counts characters as Python does, as `cut` takes them. */
    class Match internal constructor(val re: Pattern, val string: String, private val at: IntArray) {
        private fun index(g: Any): Int {
            val n = if (g is String) re.groupindex[g] else (g as? Int)
            if (n == null || n < 0 || n > re.groups) throw IndexError("no such group")
            return n
        }

        private fun text(n: Int): String? = if (at[2 * n] < 0) null else string.substring(at[2 * n], at[2 * n + 1])

        fun group(): String = text(0)!!

        fun group(n: Int): String? = text(index(n))

        fun group(name: String): String? = text(index(name))

        fun group(first: Any, second: Any, vararg more: Any): List<String?> = listOf(first, second, *more).map { text(index(it)) }

        operator fun get(n: Int): String? = group(n)

        operator fun get(name: String): String? = group(name)

        fun groups(default: String? = null): List<String?> = (1..re.groups).map { text(it) ?: default }

        fun groupdict(default: String? = null): Map<String, String?> = re.groupindex.mapValues { text(it.value) ?: default }

        private fun point(i: Int): Int = if (i < 0) -1 else pointsIn(string, 0, i)

        fun start(group: Int = 0): Int = point(at[2 * index(group)])

        fun end(group: Int = 0): Int = point(at[2 * index(group) + 1])

        fun span(group: Int = 0): Pair<Int, Int> = start(group) to end(group)
    }

    /** A pattern of bytes (`rb"..."`): it is matched byte by byte, and knows ASCII only. */
    class BytesPattern internal constructor(val pattern: ByteArray, flags: Int) {
        private val of = compile(latin(pattern), flags or ASCII)

        private fun text(x: ByteArray) = latin(x)

        fun match(string: ByteArray): BytesMatch? = of.match(text(string))?.let { BytesMatch(it) }

        fun fullmatch(string: ByteArray): BytesMatch? = of.fullmatch(text(string))?.let { BytesMatch(it) }

        fun search(string: ByteArray): BytesMatch? = of.search(text(string))?.let { BytesMatch(it) }
    }

    class BytesMatch internal constructor(private val m: Match) {
        private fun bytes(x: String?) = x?.let { b(it) }

        fun group(): ByteArray = bytes(m.group())!!

        fun group(n: Int): ByteArray? = bytes(m.group(n))

        operator fun get(n: Int): ByteArray? = group(n)

        fun groups(): List<ByteArray?> = m.groups().map { bytes(it) }

        fun start(group: Int = 0): Int = m.start(group)

        fun end(group: Int = 0): Int = m.end(group)
    }

    private fun latin(x: ByteArray): String = CharArray(x.size) { (x[it].toInt() and 255).toChar() }.concatToString()

    private const val SPACE = "\\x09-\\x0d\\x1c-\\x20\\x85\\xa0\\x{1680}\\x{2000}-\\x{200a}\\x{2028}\\x{2029}\\x{202f}\\x{205f}\\x{3000}"

    /** Reads Python's pattern one piece at a time and writes Java's. Anchors, classes and `\b` are all spelled out, so no flag of Java's changes them. */
    private class Translator(val p: String, flags: Int) {
        var i = 0
        var flags = flags
        val out = StringBuilder()
        val names = linkedMapOf<String, Int>()
        var count = 0

        fun bad(words: String): Nothing = throw error("$words at position $i")

        val ascii get() = flags and ASCII != 0

        fun inside(kind: Char): String =
            when (kind) {
                'w' -> if (ascii) "a-zA-Z0-9_" else "\\p{L}\\p{N}_"
                'd' -> if (ascii) "0-9" else "\\p{Nd}"
                else -> if (ascii) "\\x09-\\x0d\\x20" else SPACE
            }

        fun set(c: Char): String = if (c.isLowerCase()) "[${inside(c)}]" else "[^${inside(c.lowercaseChar())}]"

        fun literal(c: Int): String = if (c < 128 && (c.toChar().isLetterOrDigit())) c.toChar().toString() else hexed(c)

        fun hexed(c: Int): String = "\\x{${c.toString(16)}}"

        /** The escapes that stand for one character; null for the others. `i` is at the character after the backslash. */
        fun character(c: Char): Int? {
            fun hex(n: Int): Int {
                if (i + n > p.length) bad("incomplete escape \\$c")
                return p.substring(i, i + n).toIntOrNull(16)?.also { i += n } ?: bad("incomplete escape \\$c")
            }
            return when (c) {
                'n' -> 10
                't' -> 9
                'r' -> 13
                'f' -> 12
                'v' -> 11
                'a' -> 7
                'x' -> hex(2)
                'u' -> hex(4)
                'U' -> hex(8)
                else -> null
            }
        }

        fun run(): Pair<ReEngine, Map<String, Int>> {
            sequence(false)
            if (i < p.length) bad("unbalanced parenthesis")
            return ReEngine(out.toString(), flags and IGNORECASE != 0, !ascii) to names
        }

        fun sequence(inGroup: Boolean) {
            while (i < p.length) {
                val c = p[i]
                if (c == ')') {
                    if (inGroup) return
                    bad("unbalanced parenthesis")
                }
                i++
                when (c) {
                    '\\' -> escape()
                    '[' -> klass()
                    '(' -> group()
                    '.' -> out.append(if (flags and DOTALL != 0) "[\\s\\S]" else "[^\\n]")
                    '^' -> out.append(if (flags and MULTILINE != 0) "(?<![^\\n])" else "^")
                    '$' -> out.append(if (flags and MULTILINE != 0) "(?![^\\n])" else "(?=\\n?\\z)")
                    '|', '*', '+', '?' -> out.append(c)
                    '{' -> brace()
                    else -> {
                        val point = pointAt(p, i - 1)
                        i += widthOf(point) - 1
                        out.append(literal(point))
                    }
                }
            }
        }

        fun brace() {
            var j = i
            while (j < p.length && p[j] in '0'..'9') j++
            val low = p.substring(i, j)
            var high: String? = null
            if (j < p.length && p[j] == ',') {
                var k = j + 1
                while (k < p.length && p[k] in '0'..'9') k++
                high = p.substring(j + 1, k)
                j = k
            }
            if (j < p.length && p[j] == '}' && (low.isNotEmpty() || high != null)) {
                out.append('{').append(low.ifEmpty { "0" })
                if (high != null) out.append(',').append(high)
                out.append('}')
                i = j + 1
            } else {
                out.append("\\{")
            }
        }

        fun escape() {
            if (i == p.length) bad("bad escape (end of pattern)")
            val c = p[i++]
            val one = character(c)
            val word = "[${inside('w')}]"
            when {
                one != null -> out.append(hexed(one))
                c in "wdsWDS" -> out.append(set(c))
                c == 'b' -> out.append("(?:(?<=$word)(?!$word)|(?<!$word)(?=$word))")
                c == 'B' -> out.append("(?:(?<=$word)(?=$word)|(?<!$word)(?!$word))")
                c == 'A' -> out.append("\\A")
                c == 'Z' || c == 'z' -> out.append("\\z")
                c == '0' -> {
                    var v = 0
                    var k = 0
                    while (k < 2 && i < p.length && p[i] in '0'..'7') {
                        v = v * 8 + (p[i++] - '0')
                        k++
                    }
                    out.append(hexed(v))
                }
                c in '1'..'9' -> {
                    var n = c - '0'
                    if (i < p.length && p[i] in '0'..'9') n = n * 10 + (p[i++] - '0')
                    if (n > count) bad("invalid group reference $n")
                    out.append("(?:\\$n)")
                }
                c.code < 128 && c.isLetter() -> bad("bad escape \\$c")
                else -> {
                    val point = pointAt(p, i - 1)
                    i += widthOf(point) - 1
                    out.append(literal(point))
                }
            }
        }

        fun klass() {
            val negated = i < p.length && p[i] == '^'
            if (negated) i++
            val items = StringBuilder()
            var first = true
            /** One member: its code point, or null after a set such as \w, which is written at once. */
            fun member(): Int? {
                val c = p[i++]
                if (c != '\\') {
                    val point = pointAt(p, i - 1)
                    i += widthOf(point) - 1
                    return point
                }
                if (i == p.length) bad("bad escape (end of pattern)")
                val d = p[i++]
                character(d)?.let { return it }
                if (d == 'b') return 8
                if (d in "wdsWDS") {
                    items.append(if (d.isLowerCase()) inside(d) else set(d))
                    return null
                }
                if (d in '0'..'7') {
                    var v = d - '0'
                    var k = 0
                    while (k < 2 && i < p.length && p[i] in '0'..'7') {
                        v = v * 8 + (p[i++] - '0')
                        k++
                    }
                    return v
                }
                if (d.code < 128 && d.isLetterOrDigit()) bad("bad escape \\$d")
                val point = pointAt(p, i - 1)
                i += widthOf(point) - 1
                return point
            }
            while (true) {
                if (i >= p.length) bad("unterminated character set")
                if (p[i] == ']' && !first) break
                first = false
                val low = member()
                if (i + 1 < p.length && p[i] == '-' && p[i + 1] != ']') {
                    i++
                    val high = member()
                    if (low == null || high == null || high < low) bad("bad character range")
                    items.append(hexed(low) + "-" + hexed(high))
                } else if (low != null) {
                    items.append(literal(low))
                }
            }
            i++
            out.append(if (negated) "[^" else "[").append(items).append(']')
        }

        fun group() {
            val before = flags
            if (i >= p.length || p[i] != '?') {
                count++
                out.append('(')
                body(before)
                return
            }
            i++
            if (i >= p.length) bad("unexpected end of pattern")
            val c = p[i++]
            when {
                c == ':' || c == '=' || c == '!' || c == '>' -> out.append("(?").append(c)
                c == '#' -> {
                    i = p.indexOf(')', i) + 1
                    if (i == 0) bad("missing ), unterminated comment")
                    return
                }
                c == '<' && i < p.length && (p[i] == '=' || p[i] == '!') -> out.append("(?<").append(p[i++])
                c == 'P' && i < p.length && p[i] == '<' -> {
                    val end = p.indexOf('>', i)
                    if (end < 0) bad("missing >, unterminated name")
                    count++
                    names[p.substring(i + 1, end)] = count
                    i = end + 1
                    out.append('(')
                }
                c == 'P' && i < p.length && p[i] == '=' -> {
                    val end = p.indexOf(')', i)
                    if (end < 0) bad("missing ), unterminated name")
                    val name = p.substring(i + 1, end)
                    out.append("(?:\\${names[name] ?: bad("unknown group name '$name'")})")
                    i = end + 1
                    return
                }
                c in "aimsux-" -> {
                    i--
                    var on = true
                    var now = flags
                    var java = ""
                    while (i < p.length && p[i] != ':' && p[i] != ')') {
                        val f = p[i++]
                        if (f == '-') {
                            on = false
                            continue
                        }
                        val bit = mapOf('i' to IGNORECASE, 'm' to MULTILINE, 's' to DOTALL, 'a' to ASCII, 'u' to 0)[f] ?: bad("unknown flag")
                        now = if (on) now or bit else now and bit.inv()
                        if (f == 'i') java = if (on) "iu" else "-iu"
                    }
                    if (i >= p.length) bad("missing -, : or )")
                    flags = now
                    if (p[i++] == ')') return
                    out.append("(?").append(java).append(':')
                }
                else -> bad("unknown extension ?$c")
            }
            body(before)
        }

        fun body(before: Int) {
            sequence(true)
            if (i >= p.length) bad("missing ), unterminated subpattern")
            i++
            out.append(')')
            flags = before
        }
    }
}
