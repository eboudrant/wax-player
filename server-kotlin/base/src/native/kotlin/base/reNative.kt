/**
 * The engine for patterns, where there is no Java. Kotlin's own one is not used: it keeps the text of a group that it stepped back over, and it calls
 * itself for each letter of a long text, which ends the program. This one tries the ways one after the other, as Java and Python do, and keeps what is
 * left to try in a list of its own.
 */
package base

// ── what a pattern says ──

/** Characters: some by their number, some by their kind, some by other sets; or all but these. */
internal class Letters(private val ranges: IntArray, private val sorts: Int, private val others: List<Letters>, private val negated: Boolean, private val case: Int) {
    private val near = BooleanArray(256) { slow(it) }

    private fun inside(c: Int): Boolean {
        var i = 0
        while (i < ranges.size) {
            if (c >= ranges[i] && c <= ranges[i + 1]) return true
            i += 2
        }
        if (sorts != 0 && sortOf(c) and sorts != 0) return true
        for (o in others) if (c in o) return true
        return false
    }

    private fun slow(c: Int): Boolean {
        if (case == 0) return inside(c) != negated
        val (a, b) = low(c, case) to high(c, case)
        return (inside(c) || inside(a) || inside(b)) != negated
    }

    operator fun contains(c: Int): Boolean = if (c < 256) near[c] else slow(c)

    /** Whether it is sure that no character is in both. Only told of those that are ranges and nothing else. */
    fun apartFrom(other: Letters): Boolean {
        for (x in listOf(this, other)) if (x.sorts != 0 || x.others.isNotEmpty() || x.negated || x.case != 0) return false
        for (i in ranges.indices step 2) for (k in other.ranges.indices step 2) if (ranges[i] <= other.ranges[k + 1] && other.ranges[k] <= ranges[i + 1]) return false
        return true
    }
}

/** `case`: 0 as they are, 1 large and small ones of ASCII are the same, 2 of every script. */
private fun low(c: Int, case: Int): Int = if (case == 0) c else if (c < 128) (if (c in 65..90) c + 32 else c) else if (case == 1) c else if (c == 0x130) 0x69 else lower.one(c)

private fun high(c: Int, case: Int): Int = low(c, case).let { if (it < 128) (if (it in 97..122) it - 32 else it) else if (case == 1) it else upper.one(it) }

private sealed class Said {
    object Nothing : Said()

    class Letter(val point: Int, val case: Int) : Said()

    class Any(val of: Letters) : Said()

    class Row(val all: List<Said>) : Said()

    class Either(val all: List<Said>) : Said()

    class Group(val number: Int, val what: Said) : Said()

    /** `way`: 0 as many as there are, 1 as few, 2 as many, and none is given back. */
    class Times(val what: Said, val min: Int, val max: Int, val way: Int) : Said()

    /** What comes next (or came before), or does not. */
    class Look(val what: Said, val behind: Boolean, val not: Boolean) : Said()

    /** Once it is found it stays so. */
    class Once(val what: Said) : Said()

    class Again(val number: Int, val case: Int) : Said()

    /** 0 the start, 1 the end, 2 the end or the line's end before it, 3 the edge of a word, 4 no edge; 5 and 6 start and end of each line. */
    class Place(val kind: Int) : Said()
}

private const val MANY = Int.MAX_VALUE

private class Reader(val p: String, var case: Int, val dot: Boolean, val lines: Boolean) {
    private var i = 0
    var groups = 0

    private fun bad(words: String): kotlin.Nothing = throw re.error("$words at position $i")

    private val more get() = i < p.length

    private fun eat(x: String): Boolean = p.startsWith(x, i).also { if (it) i += x.length }

    fun all(): Said = either().also { if (more) bad("unbalanced parenthesis") }

    private fun either(): Said {
        val before = case
        val all = mutableListOf(row())
        while (eat("|")) all.add(row())
        case = before
        return if (all.size == 1) all[0] else Said.Either(all)
    }

    private fun row(): Said {
        val all = mutableListOf<Said>()
        while (more && p[i] != '|' && p[i] != ')') {
            if (p[i] in "*+?" || p[i] == '{' && times() != null) bad("nothing to repeat")
            val one = one()
            all.add(if (one == null) Said.Nothing else repeated(one))
        }
        return if (all.size == 1) all[0] else if (all.isEmpty()) Said.Nothing else Said.Row(all)
    }

    /** "{2,3}": the two numbers and where it ends. */
    private fun times(): Triple<Int, Int, Int>? {
        val end = p.indexOf('}', i)
        if (end < 0) return null
        val (a, comma, b) = p.substring(i + 1, end).partition(",")
        if ((a + b).any { it !in '0'..'9' } || a.isEmpty()) return null
        fun number(x: String) = x.toIntOrNull() ?: bad("the repetition number is too large")
        return Triple(number(a), if (comma.isEmpty()) number(a) else if (b.isEmpty()) MANY else number(b), end + 1)
    }

    private fun repeated(one: Said): Said {
        if (!more) return one
        val (min, max, end) = when (p[i]) {
            '*' -> Triple(0, MANY, i + 1)
            '+' -> Triple(1, MANY, i + 1)
            '?' -> Triple(0, 1, i + 1)
            '{' -> times() ?: return one
            else -> return one
        }
        if (min > max) bad("min repeat greater than max repeat")
        i = end
        val way = if (eat("?")) 1 else if (eat("+")) 2 else 0
        if (more && (p[i] in "*+?" || p[i] == '{' && times() != null)) bad("multiple repeat")
        return Said.Times(one, min, max, way)
    }

    /** Null: nothing but other flags from here on. */
    private fun one(): Said? {
        val c = pointAt(p, i)
        i += widthOf(c)
        return when (c.toChar().takeIf { c < 128 }) {
            '(' -> group()
            '[' -> Said.Any(set())
            '.' -> Said.Any(Letters(if (dot) intArrayOf(0, 0x10FFFF) else intArrayOf(0, 9, 11, 12, 14, 0x84, 0x86, 0x2027, 0x202A, 0x10FFFF), 0, emptyList(), false, 0))
            '^' -> Said.Place(if (lines) 5 else 0)
            '$' -> Said.Place(if (lines) 6 else 2)
            '\\' -> escape()
            else -> Said.Letter(c, case)
        }
    }

    private fun group(): Said? {
        if (!eat("?")) {
            val n = ++groups
            return Said.Group(n, either()).also { end() }
        }
        val (behind, not) = (p.startsWith("<=", i) || p.startsWith("<!", i)) to (p.startsWith("!", i) || p.startsWith("<!", i))
        if (eat(":")) return either().also { end() }
        if (eat(">")) return Said.Once(either()).also { end() }
        if (eat("=") || eat("!") || eat("<=") || eat("<!")) return Said.Look(either(), behind, not).also { end() }
        var on = true
        var now = case
        while (more && p[i] != ':' && p[i] != ')') {
            when (p[i++]) {
                '-' -> on = false
                'i' -> now = if (!on) 0 else maxOf(now, 1)
                'u' -> if (on && now > 0) now = 2
                else -> bad("unknown extension")
            }
        }
        if (eat(")")) return null.also { case = now } // until the group around it ends
        if (!eat(":")) bad("missing :")
        val before = case
        case = now
        return either().also { case = before; end() }
    }

    private fun end() {
        if (!eat(")")) bad("missing ), unterminated subpattern")
    }

    /** The character that is written in another way; null when it is none. The backslash was read. */
    private fun character(): Int? {
        val c = p[i]
        fun hex(n: Int): Int = (p.substring(i, minOf(p.length, i + n)).takeIf { it.length == n }?.toIntOrNull(16) ?: bad("incomplete escape")).also { i += n }
        when (c) {
            'x' -> {
                i++
                if (!eat("{")) return hex(2)
                val end = p.indexOf('}', i)
                return (p.substring(i, maxOf(i, end)).toIntOrNull(16) ?: bad("incomplete escape")).also { i = end + 1 }
            }
            'u' -> return i++.let { hex(4) }
            'n' -> return 10.also { i++ }
            't' -> return 9.also { i++ }
            'r' -> return 13.also { i++ }
            'f' -> return 12.also { i++ }
            'a' -> return 7.also { i++ }
        }
        if (c.code < 128 && c.isLetterOrDigit()) return null
        return pointAt(p, i).also { i += widthOf(it) }
    }

    /** `\w` and the like; null when it is none of them. */
    private fun kind(): Letters? {
        val c = p[i]
        val ranges = when (c.lowercaseChar()) {
            'd' -> intArrayOf(48, 57)
            'w' -> intArrayOf(48, 57, 65, 90, 95, 95, 97, 122)
            's' -> intArrayOf(9, 13, 32, 32)
            'p' -> {
                i++
                if (!eat("{")) bad("missing {")
                val end = p.indexOf('}', i)
                val name = p.substring(i, maxOf(i, end))
                i = end + 1
                return Letters(IntArray(0), when (name) { "L" -> 1; "N" -> 2; "Nd" -> 4; else -> bad("unknown kind '$name'") }, emptyList(), c == 'P', 0)
            }
            else -> return null
        }
        i++
        return Letters(ranges, 0, emptyList(), c.isUpperCase(), 0)
    }

    private fun escape(): Said {
        if (!more) bad("bad escape (end of pattern)")
        kind()?.let { return Said.Any(it) }
        character()?.let { return Said.Letter(it, case) }
        val c = p[i++]
        if (c in '1'..'9') {
            var n = c - '0'
            while (more && p[i] in '0'..'9' && n * 10 + (p[i] - '0') <= groups) n = n * 10 + (p[i++] - '0')
            return Said.Again(n, case)
        }
        return Said.Place(when (c) { 'A' -> 0; 'z' -> 1; 'Z' -> 2; 'b' -> 3; 'B' -> 4; else -> bad("bad escape \\$c") })
    }

    /** What stands in brackets; the first of them was read. */
    private fun set(): Letters {
        val not = eat("^")
        val ranges = mutableListOf<Int>()
        val others = mutableListOf<Letters>()
        var first = true
        while (true) {
            if (!more) bad("unterminated character set")
            if (p[i] == ']' && !first) break
            first = false
            if (eat("[")) {
                others.add(set())
                continue
            }
            fun member(): Int? {
                if (eat("\\")) {
                    kind()?.let { others.add(it); return null }
                    return character() ?: bad("bad escape in a set")
                }
                return pointAt(p, i).also { i += widthOf(it) }
            }
            val a = member() ?: continue
            var b = a
            if (i + 1 < p.length && p[i] == '-' && p[i + 1] != ']' && p[i + 1] != '[') {
                i++
                b = member() ?: bad("bad character range")
                if (b < a) bad("bad character range")
            }
            ranges.add(a)
            ranges.add(b)
        }
        i++
        return Letters(ranges.toIntArray(), 0, others, not, case)
    }
}

// ── the steps that are made of it ──

private const val LETTER = 0 // point, case
private const val ANY = 1 // which set
private const val ONE_OF = 2 // how many, and where each goes on
private const val GO = 3 // where to
private const val KEEP = 4 // which place is noted
private const val AGAIN = 5 // which group, case
private const val PLACE = 6 // which
private const val LOOK = 7 // behind: how many characters, else -1; not: 1; where it goes on
private const val ONCE = 8 // where it goes on
private const val INNER_END = 9
private const val ROW = 10 // of one set or letter: which, min, max, way
private const val BEGIN = 11 // a loop: its two notes
private const val LOOP = 12 // its notes, min, max, way, where it goes on
private const val FOUND = 13

private class Steps(val groups: Int) {
    val code = ArrayList<Int>()
    val sets = ArrayList<Letters>()
    var notes = 2 * groups + 2

    private fun add(vararg x: Int): Int = code.size.also { code.addAll(x.asList()) }

    private fun set(x: Said): Int? {
        val it = when (x) {
            is Said.Any -> x.of
            is Said.Letter -> Letters(intArrayOf(x.point, x.point), 0, emptyList(), false, x.case)
            else -> return null
        }
        sets.add(it)
        return sets.size - 1
    }

    fun put(x: Said) {
        when (x) {
            is Said.Nothing -> {}
            is Said.Letter -> add(LETTER, x.point, x.case)
            is Said.Any -> add(ANY, set(x)!!)
            is Said.Row -> x.all.forEach { put(it) }
            is Said.Either -> {
                val at = add(ONE_OF, x.all.size, *IntArray(x.all.size))
                val ends = x.all.mapIndexed { n, it ->
                    code[at + 2 + n] = code.size
                    put(it)
                    add(GO, 0)
                }
                for (e in ends) code[e + 1] = code.size
            }
            is Said.Group -> {
                add(KEEP, 2 * x.number)
                put(x.what)
                add(KEEP, 2 * x.number + 1)
            }
            is Said.Times -> {
                val single = set(x.what)
                if (single != null) {
                    add(ROW, single, x.min, x.max, x.way)
                } else if (x.way == 2) {
                    put(Said.Once(Said.Times(x.what, x.min, x.max, 0)))
                } else {
                    val n = notes
                    notes += 2
                    add(BEGIN, n)
                    val at = add(LOOP, n, x.min, x.max, x.way, 0)
                    put(x.what)
                    add(GO, at)
                    code[at + 5] = code.size
                }
            }
            is Said.Look -> {
                val at = add(LOOK, if (x.behind) width(x.what) else -1, if (x.not) 1 else 0, 0)
                put(x.what)
                add(INNER_END)
                code[at + 3] = code.size
            }
            is Said.Once -> {
                val at = add(ONCE, 0)
                put(x.what)
                add(INNER_END)
                code[at + 1] = code.size
            }
            is Said.Again -> if (x.number > groups) throw re.error("invalid group reference ${x.number}") else add(AGAIN, x.number, x.case)
            is Said.Place -> add(PLACE, x.kind)
        }
    }

    /** How many characters it takes, always. */
    private fun width(x: Said): Int =
        when (x) {
            is Said.Letter, is Said.Any -> 1
            is Said.Row -> x.all.sumOf { width(it) }
            is Said.Either -> x.all.map { width(it) }.distinct().singleOrNull() ?: throw re.error("look-behind requires fixed-width pattern")
            is Said.Group -> width(x.what)
            is Said.Once -> width(x.what)
            is Said.Times -> if (x.min == x.max) x.min * width(x.what) else throw re.error("look-behind requires fixed-width pattern")
            is Said.Again -> throw re.error("look-behind requires fixed-width pattern")
            else -> 0
        }

    /** What it can begin with, for letters below 256 (the last place: for the others); null: it may take nothing at all. */
    fun first(x: Said): BooleanArray? {
        fun either(a: BooleanArray, b: BooleanArray) = BooleanArray(257) { a[it] || b[it] }
        return when (x) {
            is Said.Letter -> Letters(intArrayOf(x.point, x.point), 0, emptyList(), false, x.case).let { s -> BooleanArray(257) { if (it < 256) it in s else x.point > 255 || x.case == 2 } }
            is Said.Any -> BooleanArray(257) { if (it < 256) it in x.of else true }
            is Said.Row -> {
                var all: BooleanArray? = null
                // what stands before the first that takes something takes nothing: its own beginning counts too when it can take something
                for (one in x.all) {
                    if (one is Said.Place || one is Said.Look) continue
                    val f = first(one)
                    if (f != null) return if (all == null) f else either(all, f)
                    all = maybe(one)?.let { m -> all?.let { either(it, m) } ?: m } ?: return null
                }
                null
            }
            is Said.Either -> x.all.map { first(it) ?: return null }.reduce(::either)
            is Said.Group -> first(x.what)
            is Said.Once -> first(x.what)
            is Said.Times -> if (x.min > 0) first(x.what) else null
            else -> null
        }
    }

    /** What something that may take nothing begins with when it takes something. Null: that is not known. */
    private fun maybe(x: Said): BooleanArray? =
        when (x) {
            is Said.Nothing -> BooleanArray(257)
            is Said.Times -> first(x.what)
            is Said.Group -> maybe(x.what)
            else -> null
        }
}

/** A pattern, ready to be used by any number of threads. */
private class Program(source: String, case: Int, dot: Boolean = false, lines: Boolean = false) {
    private val reader = Reader(source, case, dot, lines)
    private val said = reader.all()
    val groups = reader.groups
    private val steps = Steps(groups)
    val first = steps.first(said)
    val atStart = (if (said is Said.Row) said.all.firstOrNull() else said).let { it is Said.Place && it.kind == 0 }
    val code: IntArray
    val sets: Array<Letters>
    val notes: Int

    /** True: nothing in this text is what it begins with, so it is nowhere in it. Most texts hold none of what is looked for, and then nothing has to be made ready. */
    fun cannotBegin(x: String): Boolean {
        val begins = first ?: return false
        for (i in x.indices) if (begins[minOf(x[i].code, 256)]) return false
        return true
    }

    init {
        steps.put(said)
        steps.code.add(FOUND)
        code = steps.code.toIntArray()
        sets = steps.sets.toTypedArray()
        keepWhatTheyTook()
        notes = steps.notes
    }

    /**
     * A row that takes as many as there are would give them back one by one when what comes behind it does not fit: `\s*:`. Where that is one character of a kind
     * that the row takes none of, none that it gives back can be it, so it keeps what it took.
     */
    private fun keepWhatTheyTook() {
        var s = 0
        while (code[s] != FOUND) {
            val next = s + when (code[s]) { LETTER, AGAIN -> 3; ONE_OF -> 2 + code[s + 1]; LOOK -> 4; ROW -> 5; LOOP -> 6; INNER_END -> 1; else -> 2 }
            if (code[s] == ROW && code[s + 4] == 0) {
                val behind = when (code[next]) {
                    ANY -> sets[code[next + 1]]
                    LETTER -> if (code[next + 2] == 0) Letters(intArrayOf(code[next + 1], code[next + 1]), 0, emptyList(), false, 0) else null
                    ROW -> if (code[next + 2] > 0) sets[code[next + 1]] else null
                    else -> null
                }
                if (behind != null && sets[code[s + 1]].apartFrom(behind)) code[s + 4] = 2
            }
            s = next
        }
    }
}

/** Those that were made, by their text, as Python keeps the last 512: most of `base` writes its pattern where it is used. Another map takes the place of this one. */
@kotlin.concurrent.Volatile private var programs: Map<String, List<Pair<Int, Program>>> = emptyMap()

private fun programOf(source: String, case: Int, dot: Boolean, lines: Boolean): Program {
    val how = case + (if (dot) 4 else 0) + (if (lines) 8 else 0)
    val known = programs
    known[source]?.forEach { (k, p) -> if (k == how) return p }
    val made = Program(source, case, dot, lines)
    programs = HashMap(if (known.size < 512) known else emptyMap()).also { it[source] = it[source].orEmpty() + (how to made) }
    return made
}

// what is left to try stands in the list with its kind on top
private const val OTHER = 0 // where the text was, and the step
private const val NOTE = 1 // what was noted there, and where
private const val LESS = 2 // the least place, the place, the step behind: one character less
private const val MORE = 3 // how many, the place, the step: one character more

/** One text that is looked through. */
private class Search(val it: Program, val x: String) {
    private val code = it.code
    val notes = IntArray(it.notes) { -1 }
    private var left = IntArray(24)
    private var top = 0
    private var whole = false
    private var not = -1

    private fun room(n: Int) {
        if (top + n <= left.size) return
        if (left.size > 1 shl 25) throw RuntimeError("maximum recursion depth exceeded in a regular expression")
        left = left.copyOf(left.size * 2)
    }

    private fun later(a: Int, b: Int, kind: Int) {
        room(3)
        left[top++] = a
        left[top++] = b
        left[top++] = kind
    }

    private fun later(a: Int, b: Int, c: Int, kind: Int) {
        room(4)
        left[top++] = a
        later(b, c, kind)
    }

    private fun note(n: Int, value: Int) {
        later(notes[n], n, NOTE)
        notes[n] = value
    }

    private fun before(i: Int): Int = if (i > 1 && x[i - 1].isLowSurrogate() && x[i - 2].isHighSurrogate()) i - 2 else i - 1

    private fun word(i: Int): Boolean = i in x.indices && x[i].let { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' }

    private fun lineEnd(i: Int): Boolean = i == x.length || i == x.length - 1 && x[i] in "\n\r\u0085\u2028\u2029" && !(x[i] == '\n' && i > 0 && x[i - 1] == '\r') || i == x.length - 2 && x[i] == '\r' && x[i + 1] == '\n'

    private fun holds(place: Int, i: Int): Boolean =
        when (place) {
            0 -> i == 0
            1 -> i == x.length
            2 -> lineEnd(i)
            3 -> word(i - 1) != word(i)
            4 -> word(i - 1) == word(i)
            5 -> i == 0 || x[i - 1] == '\n' && i < x.length
            else -> i == x.length || x[i] == '\n'
        }

    private fun same(a: Int, b: Int, case: Int): Boolean = a == b || case != 0 && (low(a, case) == low(b, case) || high(a, case) == high(b, case))

    /** From `start` on: whether it is there. The places are in [notes] then. `something`: nothing at all does not count. */
    fun at(start: Int, whole: Boolean, something: Boolean = false): Boolean {
        this.whole = whole
        not = if (something) start else -1
        top = 0
        notes.fill(-1)
        notes[0] = start
        val end = run(0, start)
        if (end < 0) return false
        notes[1] = end
        return true
    }

    /** Goes from a step on until the end of what it belongs to. Gives the place in the text, or -1. */
    private fun run(from: Int, start: Int): Int {
        val bottom = top
        var s = from
        var i = start
        while (true) {
            var ok = true
            when (code[s]) {
                LETTER -> {
                    val want = code[s + 1]
                    if (i == x.length) {
                        ok = false
                    } else {
                        val c = pointAt(x, i)
                        if (c == want || code[s + 2] != 0 && same(c, want, code[s + 2])) i += widthOf(c) else ok = false
                    }
                    s += 3
                }
                ANY -> {
                    if (i == x.length) {
                        ok = false
                    } else {
                        val c = pointAt(x, i)
                        if (c in it.sets[code[s + 1]]) i += widthOf(c) else ok = false
                    }
                    s += 2
                }
                ONE_OF -> {
                    for (n in code[s + 1] - 1 downTo 1) later(i, code[s + 2 + n], OTHER)
                    s = code[s + 2]
                }
                GO -> s = code[s + 1]
                KEEP -> {
                    note(code[s + 1], i)
                    s += 2
                }
                AGAIN -> {
                    val (a, b) = notes[2 * code[s + 1]] to notes[2 * code[s + 1] + 1]
                    val case = code[s + 2]
                    if (a < 0 || b < 0 || i + b - a > x.length) ok = false
                    else if (case == 0) ok = x.regionMatches(a, x, i, b - a)
                    else for (k in 0 until b - a) if (!same(x[a + k].code, x[i + k].code, case)) ok = false
                    if (ok) i += b - a
                    s += 3
                }
                PLACE -> {
                    ok = holds(code[s + 1], i)
                    s += 2
                }
                LOOK -> {
                    val (behind, not) = code[s + 1] to (code[s + 2] == 1)
                    var at = i
                    repeat(maxOf(0, behind)) { at = if (at <= 0) -1 else before(at) }
                    ok = (at >= 0 && inner(s + 4, at, not)) != not
                    s = code[s + 3]
                }
                ONCE -> {
                    ok = inner(s + 2, i, false)
                    i = reached
                    s = code[s + 1]
                }
                ROW -> {
                    val set = it.sets[code[s + 1]]
                    val min = code[s + 2]
                    val max = code[s + 3]
                    val way = code[s + 4]
                    s += 5
                    var n = 0
                    var least = i
                    val most = if (way == 1) min else max
                    while (n < most && i < x.length) {
                        val c = pointAt(x, i)
                        if (c !in set) break
                        i += widthOf(c)
                        if (++n == min) least = i
                    }
                    if (n < min) ok = false
                    else if (way == 0 && n > min) later(least, i, s, LESS)
                    else if (way == 1 && max > min) later(max - min, i, s - 5, MORE)
                }
                BEGIN -> {
                    note(code[s + 1], 0)
                    note(code[s + 1] + 1, -1)
                    s += 2
                }
                LOOP -> {
                    val n = code[s + 1]
                    val times = notes[n]
                    if (times < code[s + 2]) {
                        note(n, times + 1)
                        note(n + 1, i)
                        s += 6
                    } else if (times >= code[s + 3] || notes[n + 1] == i) { // enough, or the last round took nothing
                        s = code[s + 5]
                    } else if (code[s + 4] == 0) {
                        later(i, code[s + 5], OTHER)
                        note(n, times + 1)
                        note(n + 1, i)
                        s += 6
                    } else {
                        later(i, -s - 1, OTHER)
                        s = code[s + 5]
                    }
                }
                INNER_END -> return i
                FOUND -> if ((!whole || i == x.length) && i != not) return i else ok = false
            }
            if (ok) continue
            // the last thing that was left to try
            while (true) {
                if (top == bottom) return -1
                val kind = left[--top]
                val b = left[--top]
                val a = left[--top]
                if (kind == NOTE) {
                    notes[b] = a
                    continue
                }
                if (kind == OTHER) {
                    i = a
                    if (b >= 0) {
                        s = b
                    } else { // one more round of a loop that wants few
                        s = -b - 1
                        val n = code[s + 1]
                        note(n, notes[n] + 1)
                        note(n + 1, i)
                        s += 6
                    }
                    break
                }
                val first = left[--top]
                s = b
                if (kind == LESS) {
                    i = before(a)
                    // the letter that must come next is looked for at once
                    if (code[s] == LETTER && code[s + 2] == 0 && code[s + 1] < 0xD800) while (i > first && x[i].code != code[s + 1]) i = before(i)
                    else if (code[s] == ANY) it.sets[code[s + 1]].let { set -> while (i > first && pointAt(x, i) !in set) i = before(i) }
                    if (i > first) later(first, i, s, LESS)
                    break
                }
                if (a < x.length) {
                    val c = pointAt(x, a)
                    if (c in it.sets[code[s + 1]]) {
                        i = a + widthOf(c)
                        if (first > 1) later(if (first > MANY / 2) first else first - 1, i, s, MORE)
                        s += 5
                        break
                    }
                }
            }
        }
    }

    private var reached = 0

    /** A part that is looked at by itself. What was left to try in it is forgotten, and what it noted stays, unless it is to be `forgotten` too. */
    private fun inner(from: Int, start: Int, forgotten: Boolean): Boolean {
        val bottom = top
        val were = notes.copyOf()
        val end = run(from, start)
        reached = end
        if (end < 0) return false
        top = bottom
        for (n in notes.indices) {
            if (notes[n] == were[n]) continue
            if (forgotten) notes[n] = were[n] else later(were[n], n, NOTE)
        }
        return true
    }

    /** The first place from `start` on. `something`: at `start` itself it must take something. */
    fun find(start: Int, something: Boolean = false): Boolean {
        var i = start
        val first = it.first
        while (i <= x.length) {
            if (first != null) {
                while (i < x.length && !first[minOf(x[i].code, 256)]) i++
                if (i == x.length) return false
            }
            if (at(i, false, something && i == start)) return true
            if (it.atStart) return false
            i += if (i < x.length) widthOf(pointAt(x, i)) else 1
        }
        return false
    }

    private var next = 0
    private var empty = false

    /** Each call finds the next one, where the one before ended. After one that took nothing it takes something, or is further on, as in Python. */
    fun next(): Boolean {
        if (next < 0 || !find(next, empty)) return false.also { next = -1 }
        next = notes[1]
        empty = notes[0] == next
        return true
    }
}

// ── who asks ──

/** A match comes as the start and end of each group, -1 for one that took no part; places are those of the String. */
internal class ReEngine(source: String, ignoreCase: Boolean, unicodeCase: Boolean) {
    private val program = Program(source, if (!ignoreCase) 0 else if (unicodeCase) 2 else 1)
    val groups: Int = program.groups

    private fun spans(s: Search): IntArray = s.notes.copyOf(2 * groups + 2).also { a -> for (n in a.indices step 2) if (a[n + 1] < 0) a[n] = -1 }

    /** At the start only. */
    fun match(string: String): IntArray? = Search(program, string).let { if (it.at(0, false)) spans(it) else null }

    fun fullmatch(string: String): IntArray? = Search(program, string).let { if (it.at(0, true)) spans(it) else null }

    /** Each call gives the next match, then null. */
    fun scan(string: String): () -> IntArray? = if (program.cannotBegin(string)) NOWHERE else Search(program, string).let { s -> { if (s.next()) spans(s) else null } }

    private companion object {
        val NOWHERE: () -> IntArray? = { null }
    }
}

/** In this package the name means this one, and not Kotlin's: with the same words, for the places where `base` itself uses a pattern. */
internal class Regex(val pattern: String, options: Set<RegexOption> = emptySet()) {
    constructor(pattern: String, option: RegexOption) : this(pattern, setOf(option))

    private val program = programOf(pattern, if (RegexOption.IGNORE_CASE in options) 2 else 0, RegexOption.DOT_MATCHES_ALL in options, RegexOption.MULTILINE in options)

    private class Found(private val program: Program, private val x: String, private val at: IntArray) : MatchResult {
        override val range get() = at[0] until at[1]
        override val value get() = x.substring(at[0], at[1])

        override val groups: MatchGroupCollection =
            object : AbstractCollection<MatchGroup?>(), MatchGroupCollection {
                override val size get() = at.size / 2

                override fun iterator() = (0 until size).asSequence().map { get(it) }.iterator()

                override fun get(index: Int): MatchGroup? = if (at[2 * index + 1] < 0) null else MatchGroup(x.substring(at[2 * index], at[2 * index + 1]), at[2 * index] until at[2 * index + 1])
            }

        override val groupValues: List<String> by lazy { List(at.size / 2) { if (at[2 * it + 1] < 0) "" else x.substring(at[2 * it], at[2 * it + 1]) } }

        override fun next(): MatchResult? {
            val s = Search(program, x)
            return if (s.find(at[1], at[0] == at[1])) of(program, s) else null
        }
    }

    companion object {
        private fun of(program: Program, s: Search) = Found(program, s.x, s.notes.copyOf(2 * program.groups + 2))

        fun escape(literal: String): String = literal.map { if (it.code < 128 && !it.isLetterOrDigit()) "\\$it" else "$it" }.joinToString("")
    }

    private inline fun <T> asked(x: String, found: (Search) -> T): T = found(Search(program, x))

    fun find(input: CharSequence, startIndex: Int = 0): MatchResult? = asked(input.toString()) { if (it.find(startIndex)) of(program, it) else null }

    fun findAll(input: CharSequence): Sequence<MatchResult> = sequence { asked(input.toString()) { while (it.next()) yield(of(program, it)) } }

    fun matchAt(input: CharSequence, index: Int): MatchResult? = asked(input.toString()) { if (it.at(index, false)) of(program, it) else null }

    fun matchEntire(input: CharSequence): MatchResult? = asked(input.toString()) { if (it.at(0, true)) of(program, it) else null }

    fun matches(input: CharSequence): Boolean = asked(input.toString()) { it.at(0, true) }

    fun containsMatchIn(input: CharSequence): Boolean = asked(input.toString()) { it.find(0) }

    fun replace(input: CharSequence, transform: (MatchResult) -> CharSequence): String {
        val x = input.toString()
        val out = StringBuilder()
        var from = 0
        for (m in findAll(x)) {
            out.append(x, from, m.range.first).append(transform(m))
            from = m.range.last + 1
        }
        return if (from == 0 && out.isEmpty()) x else out.append(x, from, x.length).toString()
    }

    /** `replacement` as it is: nobody here asks for groups in it. */
    fun replace(input: CharSequence, replacement: String): String = replace(input) { replacement }

    fun split(input: CharSequence): List<String> {
        val x = input.toString()
        val out = mutableListOf<String>()
        var from = 0
        for (m in findAll(x)) {
            out.add(x.substring(from, m.range.first))
            from = m.range.last + 1
        }
        return out.apply { add(x.substring(from)) }
    }

    override fun toString() = pattern
}

internal fun String.split(regex: Regex): List<String> = regex.split(this)

internal fun String.replace(regex: Regex, replacement: String): String = regex.replace(this, replacement)
