@file:OptIn(ExperimentalAtomicApi::class)

/**
 * What SQLite answers, as it gave it: numbers and the bytes of its texts, many rows together. A row is no more than a place in there, and its dict that place and
 * what was changed of it. A text becomes a `String` when somebody reads it, and not before: most of them only go from the database into an answer, and `json`
 * copies their bytes ([json.dumpb]).
 */
package base

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicArray
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Some rows, one behind the other. Never changed once it is made. A row that somebody keeps keeps the others of its block: so a block is small ([MOST_ROWS]).
 *
 * @property kinds of each value: [NONE], [WHOLE], [POINT], [TEXT], [ODD] or [BYTES]
 * @property cells the number itself, or the bits of one with a point; of a text or of bytes, where they begin in `bytes` (the upper half) and how many they are
 */
internal class Block(val kinds: ByteArray, val cells: LongArray, val bytes: ByteArray, private val width: Int) {
    /** A text as it was read last in each column, and where it stands. The same text in the next row stands at the same place, and is not read anew. */
    private val lately = if (kinds.size >= 8 * width) AtomicArray<Seen?>(width) { null } else null

    private class Seen(val cell: Long, val text: String)

    private fun text(at: Int, x: Long): String {
        val seen = lately ?: return read(x)
        val known = seen.loadAt(at % width)
        if (known != null && known.cell == x) return known.text
        return read(x).also { seen.storeAt(at % width, Seen(x, it)) }
    }

    private fun read(x: Long): String = bytes.decodeToString(from(x), from(x) + x.toInt())

    fun value(at: Int): Any? {
        val x = cells[at]
        return when (kinds[at]) {
            NONE -> null
            WHOLE -> if (x >= Int.MIN_VALUE && x <= Int.MAX_VALUE) x.toInt() else x
            POINT -> Double.fromBits(x)
            BYTES -> bytes.copyOfRange(from(x), from(x) + x.toInt())
            else -> if (x.toInt() == 0) "" else text(at, x)
        }
    }

    companion object {
        const val NONE: Byte = 0
        const val WHOLE: Byte = 1
        const val POINT: Byte = 3

        /** A text that JSON takes as it is. */
        const val TEXT: Byte = 4

        /** A text with a sign in it that JSON writes otherwise. */
        const val ODD: Byte = 5
        const val BYTES: Byte = 6
        const val MOST_ROWS = 128

        fun from(x: Long): Int = (x ushr 32).toInt()
    }
}

/**
 * The names of a dict's values in their order, and where each value is. One table for all rows of an answer, never changed once it is made: a dict that gets a
 * name more, or loses one, goes on with another table, and all that take the same step share that one too.
 *
 * @property all the names; a row, but not its dict, may have one twice
 * @property from of each name: its column, or, below 0, `-1 -` its place among the values that were put in later
 * @property later how many places there are for these, also those of names that are gone
 */
internal class Shape(val all: Array<String>, val from: IntArray, val later: Int) {
    val size: Int get() = all.size

    /** Place + 1 by what a name hashes to, 0 where there is none; at most a quarter of it is used. */
    private val table = IntArray(roomFor(all.size))

    /** For each name the first one that differs by its capital letters at most; null, when that is each name itself. */
    private val alike: IntArray?

    /** The names as `json` writes them one behind the other: `, "title": `. */
    @Volatile private var written: Array<ByteArray>? = null

    @Volatile private var more: Array<Shape> = NO_SHAPES

    @Volatile private var fewer: Array<Shape?>? = null

    @Volatile private var others: Array<Shape?>? = null

    @Volatile private var once: Shape? = null

    init {
        for (i in all.indices) {
            var at = spot(all[i])
            while (table[at] != 0 && all[table[at] - 1] != all[i]) at = (at + 1) and (table.size - 1)
            if (table[at] == 0) table[at] = i + 1
        }
        var odd = false
        val first = IntArray(all.size) { i ->
            var n = 0
            while (n < i && !(all[n].length == all[i].length && all[n].equals(all[i], ignoreCase = true))) n++
            if (n != i) odd = true
            n
        }
        alike = if (odd) first else null
    }

    /** The columns of an answer. */
    constructor(columns: Array<String>) : this(columns, IntArray(columns.size) { it }, 0)

    private fun spot(name: String): Int = name.hashCode().let { it xor (it ushr 15) xor (it ushr 7) } and (table.size - 1)

    /** -1: not there. */
    fun find(name: String): Int {
        var at = spot(name)
        while (true) {
            val i = table[at] - 1
            if (i < 0) return -1
            val there = all[i]
            if (there === name || there == name) return i
            at = (at + 1) and (table.size - 1)
        }
    }

    /** As `sqlite3.Row` looks: the first one that is the same but for its capital letters. */
    fun findAlike(name: String): Int {
        val i = find(name)
        if (i >= 0) return if (alike == null) i else alike[i]
        return all.indexOfFirst { it.length == name.length && it.equals(name, ignoreCase = true) }
    }

    /** For a dict, which has each name once, with the first value. */
    fun once(): Shape {
        once?.let {
            return it
        }
        val first = all.indices.filter { find(all[it]) == it }
        val made = if (first.size == all.size) this else Shape(Array(first.size) { all[first[it]] }, IntArray(first.size) { from[first[it]] }, later)
        return made.also { once = it }
    }

    // Two threads at once may make the same table twice: one of the two is made again some day, and both are right. Too many different names, or too many values
    // put in, and it is no table that others share any more: null, and the dict is better a map of its own.

    /** With this name at the end, its value the last of those put in. */
    fun plus(name: String): Shape? {
        if (this === START) return begun(name)
        val known = more
        for (s in known) if (s.all[size] === name) return s
        for (s in known) if (s.all[size] == name) return s
        if (known.size >= MOST_STEPS || size >= MOST_NAMES || later >= MOST_NAMES || name.any { it.isSurrogate() }) return null
        val names = Array(size + 1) { if (it < size) all[it] else name }
        return Shape(names, from.copyOf(size + 1).also { it[size] = -1 - later }, later + 1).also { more = known + it }
    }

    /** Without the name at this place. */
    fun minus(place: Int): Shape {
        val known = fewer
        known?.get(place)?.let {
            return it
        }
        val made = Shape(Array(size - 1) { all[if (it < place) it else it + 1] }, IntArray(size - 1) { from[if (it < place) it else it + 1] }, later)
        fewer = (known?.copyOf() ?: arrayOfNulls<Shape>(size)).also { it[place] = made }
        return made
    }

    /** The value at this place is another one than the column's. */
    fun other(place: Int): Shape? {
        val known = others
        known?.get(place)?.let {
            return it
        }
        if (later >= MOST_NAMES) return null
        val made = Shape(all, from.copyOf().also { it[place] = -1 - later }, later + 1)
        others = (known?.copyOf() ?: arrayOfNulls<Shape>(size)).also { it[place] = made }
        return made
    }

    fun written(): Array<ByteArray> = written ?: Array(size) { (", " + json.dumps(all[it], ensureAscii = false) + ": ").encode() }.also { written = it }

    companion object {
        private val NO_SHAPES = arrayOf<Shape>()

        /** Of a dict that is not from the database, before its first name ([dictOf]). */
        val START = Shape(arrayOf())

        /** What begins with this name. Many do, each another: so they stand in a map. */
        @Volatile private var first: Map<String, Shape> = emptyMap()

        private fun begun(name: String): Shape? {
            val known = first
            known[name]?.let {
                return it
            }
            if (known.size >= 400 || name.any { it.isSurrogate() }) return null
            return Shape(arrayOf(name), intArrayOf(-1), 1).also { first = HashMap(known).apply { put(name, it) } }
        }

        private const val MOST_STEPS = 12
        private const val MOST_NAMES = 64

        private fun roomFor(names: Int): Int {
            var n = 8
            while (n < names * 4) n *= 2
            return n
        }
    }
}

/**
 * The dict of a row: Python's, in the order in which its names were put in. Where a table of names is no help any more ([Shape]) it becomes a `LinkedHashMap`, and
 * stays one.
 *
 * @property row where the values of the row begin in `block`
 * @property added the values that were put in
 */
internal class Fields(private var shape: Shape, private val block: Block, private val row: Int, private var added: Array<Any?>) : MutableMap<String, Any?> {
    private var map: LinkedHashMap<String, Any?>? = null

    /** `of`: the table that `place` was found in. Another thread may put another one in its place at any moment. */
    private fun at(place: Int, of: Shape = shape): Any? = of.from[place].let { if (it >= 0) block.value(row + it) else added(-1 - it) }

    /**
     * A value that was put in. Python's dicts may be read while another thread puts something into them, and some are, though here such a one should be a
     * [sharedMap]: then the table of names may be seen before the longer array is, which is there a moment later.
     */
    private fun added(n: Int): Any? {
        val some = added
        return if (n < some.size) some[n] else inAMoment(n)
    }

    private fun inAMoment(n: Int): Any? {
        repeat(1_000_000) {
            if (moments >= 0) { // asked for so that what follows is read from memory anew
                val some = added
                if (n < some.size) return some[n]
            }
        }
        return null
    }

    override val size: Int get() = map?.size ?: shape.size

    override fun isEmpty(): Boolean = size == 0

    override fun containsKey(key: String): Boolean = map?.containsKey(key) ?: (shape.find(key) >= 0)

    override fun containsValue(value: Any?): Boolean = map?.containsValue(value) ?: (0 until shape.size).any { at(it) == value }

    override fun get(key: String): Any? {
        val m = map
        if (m != null) return m[key]
        val s = shape
        val i = s.find(key)
        return if (i < 0) null else at(i, s)
    }

    /** For `row.long("id")`, which need not make an object of the number: where a whole number stands in the block, else -1. */
    fun wholeAt(key: String): Int {
        if (map != null) return -1
        val s = shape
        val i = s.find(key)
        if (i < 0) return -1
        val from = s.from[i]
        return if (from >= 0 && block.kinds[row + from] == Block.WHOLE) row + from else -1
    }

    fun whole(at: Int): Long = block.cells[at]

    private fun becomesMap(): LinkedHashMap<String, Any?> {
        val m = LinkedHashMap<String, Any?>(shape.size * 2 + 8)
        for (i in 0 until shape.size) m[shape.all[i]] = at(i)
        map = m
        return m // what was put in stays, for who reads at this moment
    }

    private fun keep(next: Shape, value: Any?) {
        val n = shape.later
        if (n == added.size) added = added.copyOf(if (n == 0) 3 else n * 2)
        added[n] = value
        shape = next
    }

    override fun put(key: String, value: Any?): Any? {
        val m = map
        if (m != null) return m.put(key, value)
        val i = shape.find(key)
        if (i < 0) {
            keep(shape.plus(key) ?: return becomesMap().put(key, value), value)
            return null
        }
        val was = at(i)
        val from = shape.from[i]
        if (from < 0) added[-1 - from] = value else keep(shape.other(i) ?: return becomesMap().put(key, value), value)
        return was
    }

    override fun putAll(from: Map<out String, Any?>) {
        for ((k, v) in from) put(k, v)
    }

    override fun remove(key: String): Any? {
        val m = map
        if (m != null) return m.remove(key)
        val i = shape.find(key)
        return if (i < 0) null else at(i).also { drop(i) }
    }

    /** The value stays where it is: who reads at this moment finds what was there, and its place is given to no other. */
    private fun drop(place: Int) {
        shape = shape.minus(place)
    }

    override fun clear() {
        map = LinkedHashMap()
    }

    /** One of its own, which goes its own way from here on, with room for `more`. */
    fun copy(more: Int = 0): MutableMap<String, Any?> {
        val m = map
        if (m != null) return LinkedHashMap(m)
        return Fields(shape, block, row, if (shape.later + more == 0) NOTHING else added.copyOf(shape.later + more))
    }

    /** What `truthy` says of the value at this place, for which no text of a row has to be read. */
    private fun isTrue(place: Int): Boolean {
        val from = shape.from[place]
        if (from < 0) return truthy(added(-1 - from))
        val x = block.cells[row + from]
        return when (block.kinds[row + from]) {
            Block.NONE -> false
            Block.WHOLE -> x != 0L
            Block.POINT -> Double.fromBits(x) != 0.0
            else -> x.toInt() != 0
        }
    }

    /** See the one of every dict, in kinds.kt. */
    fun trueOnes(always: Array<out String>): MutableMap<String, Any?>? {
        if (map != null) return null
        val out = Fields(shape, block, row, if (shape.later == 0) NOTHING else added.copyOf(shape.later))
        for (i in shape.size - 1 downTo 0) if (!isTrue(i) && shape.all[i] !in always) out.drop(i)
        return out
    }

    /** Null for one that is a map of its own. */
    fun pairs(): Array<Pair<String, Any?>>? = if (map != null) null else Array(shape.size) { Pair(shape.all[it], at(it)) }

    /**
     * For `{k: v for k, v in row.items()}`, in which mostly nothing but the names change or go: takes each name and value as it comes, and is a row again as long as
     * they are this one's, in its order.
     */
    internal class Anew(private val of: Fields?) {
        private val same = if (of?.map == null) of?.copy() as Fields? else null
        private val names = same?.shape
        private var at = 0
        private var other: LinkedHashMap<Any?, Any?>? = if (same == null) LinkedHashMap() else null

        /** `of`: what `key` and `value` were made from. */
        fun put(of: Map.Entry<*, *>, key: Any?, value: Any?) {
            val o = other
            if (o != null) {
                o[key] = value
            } else if (names!!.all[at] === key) {
                if (!(of is Entry && of.gave === value)) same!![names.all[at]] = value
                at++
            } else {
                other = LinkedHashMap<Any?, Any?>().also { all ->
                    for (i in 0 until at) all[names.all[i]] = same!![names.all[i]]
                    all[key] = value
                }
            }
        }

        fun done(): MutableMap<*, *> = other ?: same!!
    }

    /** Writes it for `json`: false, when it is a map like others. */
    inline fun write(to: json.Bytes, value: (Any?) -> Unit): Boolean {
        if (map != null) return false
        val names = shape.written()
        val from = shape.from
        to.sign('{')
        for (i in names.indices) {
            to.ready(names[i], if (i == 0) 2 else 0)
            val f = from[i]
            if (f < 0) value(added(-1 - f)) else if (!to.cell(block, row + f)) value(block.value(row + f))
        }
        to.sign('}')
        return true
    }

    private class Entry(val of: Fields, val shape: Shape, val place: Int) : MutableMap.MutableEntry<String, Any?> {
        override val key: String get() = shape.all[place]
        override val value: Any? get() = (if (of.shape === shape && of.map == null) of.at(place) else of[key]).also { gave = it }

        /** The last value that it told. */
        var gave: Any? = this
            private set

        override fun setValue(newValue: Any?): Any? = of.put(key, newValue)

        override fun equals(other: Any?) = other is Map.Entry<*, *> && other.key == key && other.value == value

        override fun hashCode() = key.hashCode() xor value.hashCode()

        override fun toString() = "$key=$value"
    }

    /** One after the other, as long as no name comes or goes but by the iterator itself. Another value for a name is no such change. */
    private inner class Places<T>(val made: (Shape, Int) -> T) : MutableIterator<T> {
        private var of = shape
        private var next = 0
        private var given = false

        private fun look(): Shape {
            if (shape !== of) {
                if (map != null || shape.all !== of.all) throw ConcurrentModificationException("dictionary changed size during iteration")
                of = shape
            }
            return of
        }

        override fun hasNext() = next < of.size

        override fun next(): T {
            val s = look()
            if (next >= s.size) throw NoSuchElementException()
            given = true
            return made(s, next++)
        }

        override fun remove() {
            look()
            check(given)
            given = false
            drop(--next)
            of = shape
        }
    }

    override val entries: MutableSet<MutableMap.MutableEntry<String, Any?>>
        get() =
            map?.entries
                ?: object : AbstractMutableSet<MutableMap.MutableEntry<String, Any?>>() {
                    override val size get() = this@Fields.size

                    override fun add(element: MutableMap.MutableEntry<String, Any?>) = throw UnsupportedOperationException()

                    override fun iterator(): MutableIterator<MutableMap.MutableEntry<String, Any?>> = map?.entries?.iterator() ?: Places { s, i -> Entry(this@Fields, s, i) }
                }

    override val keys: MutableSet<String>
        get() =
            map?.keys
                ?: object : AbstractMutableSet<String>() {
                    override val size get() = this@Fields.size

                    override fun add(element: String) = throw UnsupportedOperationException()

                    override fun contains(element: String) = containsKey(element)

                    override fun remove(element: String) = containsKey(element).also { this@Fields.remove(element) }

                    override fun iterator(): MutableIterator<String> = map?.keys?.iterator() ?: Places { s, i -> s.all[i] }
                }

    override val values: MutableCollection<Any?>
        get() =
            map?.values
                ?: object : AbstractMutableCollection<Any?>() {
                    override val size get() = this@Fields.size

                    override fun add(element: Any?) = throw UnsupportedOperationException()

                    override fun iterator(): MutableIterator<Any?> = map?.values?.iterator() ?: Places { _, i -> at(i) }
                }

    override fun equals(other: Any?): Boolean {
        if (other === this) return true
        if (other !is Map<*, *> || other.size != size) return false
        val m = map
        if (m != null) return m == other
        for (i in 0 until shape.size) {
            val name = shape.all[i]
            val v = other[name]
            if (v != at(i) || v == null && !other.containsKey(name)) return false
        }
        return true
    }

    override fun hashCode(): Int = map?.hashCode() ?: entries.sumOf { it.hashCode() }

    override fun toString(): String = map?.toString() ?: entries.joinToString(", ", "{", "}")

    companion object {
        val NOTHING = arrayOfNulls<Any?>(0)

        @Volatile private var moments = 0
        private val NO_BLOCK = Block(ByteArray(0), LongArray(0), ByteArray(0), 1)

        /** Null, when these names are in no table and will be in none. */
        fun of(pairs: Array<out Pair<String, Any?>>): Fields? {
            var shape = Shape.START
            val values = arrayOfNulls<Any?>(pairs.size)
            for (p in pairs) {
                val i = shape.find(p.first)
                if (i >= 0) {
                    values[-1 - shape.from[i]] = p.second
                } else {
                    shape = shape.plus(p.first) ?: return null
                    values[shape.later - 1] = p.second
                }
            }
            return Fields(shape, NO_BLOCK, 0, values)
        }
    }
}
