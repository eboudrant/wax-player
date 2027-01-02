/** Python's `collections` and `functools`, what is used of them. Nothing of `itertools` is. */
package base

// ── bytes that are put together ──

/** Bytes, one piece after the other. */
internal class ByteSink(capacity: Int = 32) {
    private var data = ByteArray(maxOf(16, capacity))
    var size = 0
        private set

    private fun room(more: Int) {
        if (size + more > data.size) data = data.copyOf(maxOf(size + more, data.size * 2))
    }

    fun write(b: Int) {
        room(1)
        data[size++] = b.toByte()
    }

    fun write(b: ByteArray, from: Int = 0, count: Int = b.size - from) {
        room(count)
        b.copyInto(data, size, from, from + count)
        size += count
    }

    /** Texts as `latin-1`, one after the other. False: one of them has a letter that is not in it, and nothing was taken. */
    fun latin(a: String, b: String = "", c: String = "", d: String = ""): Boolean {
        val before = size
        room(a.length + b.length + c.length + d.length)
        if (one(a) && one(b) && one(c) && one(d)) return true
        size = before
        return false
    }

    private fun one(x: String): Boolean {
        for (i in x.indices) {
            val c = x[i].code
            if (c > 255) return false
            data[size++] = c.toByte()
        }
        return true
    }

    /** `bytes` of a number, the smallest first. */
    fun number(bytes: Int, x: Long) {
        for (k in 0 until bytes) write((x shr (8 * k)).toInt())
    }

    fun bytes(): ByteArray = data.copyOf(size)
}

// ── collections ──

/** How often each thing was met. One that was not met counts 0. */
class Counter<K>() : AbstractMutableMap<K, Int>() {
    private val map = LinkedHashMap<K, Int>()

    constructor(items: Iterable<K>) : this() {
        update(items)
    }

    constructor(counts: Map<K, Int>) : this() {
        update(counts)
    }

    override val entries: MutableSet<MutableMap.MutableEntry<K, Int>> get() = map.entries

    override fun put(key: K, value: Int): Int? = map.put(key, value)

    override fun get(key: K): Int = map[key] ?: 0

    override fun containsKey(key: K): Boolean = map.containsKey(key)

    override fun remove(key: K): Int = map.remove(key) ?: 0

    fun update(items: Iterable<K>) {
        for (x in items) map[x] = get(x) + 1
    }

    fun update(counts: Map<K, Int>) {
        for ((k, v) in counts) map[k] = get(k) + v
    }

    fun subtract(counts: Map<K, Int>) {
        for ((k, v) in counts) map[k] = get(k) - v
    }

    /** The largest first; as large ones in the order in which they were first met. */
    fun mostCommon(n: Int? = null): MutableList<Pair<K, Int>> {
        val all = map.entries.sortedByDescending { it.value }.map { it.key to it.value }
        return (if (n == null) all else all.take(maxOf(0, n))).toMutableList()
    }

    fun total(): Int = map.values.sum()

    fun elements(): List<K> = map.entries.flatMap { e -> List(maxOf(0, e.value)) { e.key } }

    private fun positive(): Counter<K> = also { map.values.removeAll { it <= 0 } }

    /** `a + b`: only what counts above 0 stays. */
    operator fun plus(other: Counter<K>): Counter<K> = Counter(map).also { it.update(other) }.positive()

    operator fun minus(other: Counter<K>): Counter<K> = Counter(map).also { it.subtract(other) }.positive()

    /** `a += b`: as `a + b`, in place. */
    operator fun plusAssign(other: Counter<K>) {
        update(other)
        positive()
    }

    operator fun minusAssign(other: Counter<K>) {
        subtract(other)
        positive()
    }
}

/** A Counter that adds up seconds and the like. */
class FloatCounter<K> : AbstractMutableMap<K, Double>() {
    private val map = LinkedHashMap<K, Double>()

    override val entries: MutableSet<MutableMap.MutableEntry<K, Double>> get() = map.entries

    override fun put(key: K, value: Double): Double? = map.put(key, value)

    override fun get(key: K): Double = map[key] ?: 0.0

    override fun containsKey(key: K): Boolean = map.containsKey(key)

    fun mostCommon(n: Int? = null): MutableList<Pair<K, Double>> {
        val all = map.entries.sortedByDescending { it.value }.map { it.key to it.value }
        return (if (n == null) all else all.take(maxOf(0, n))).toMutableList()
    }
}

@Suppress("ClassName")
class deque<T>(items: Iterable<T> = emptyList(), val maxlen: Int? = null) : AbstractMutableList<T>() {
    private val all = ArrayDeque<T>()

    init {
        if (maxlen != null && maxlen < 0) throw ValueError("maxlen must be non-negative")
        extend(items)
    }

    override val size: Int get() = all.size

    override fun get(index: Int): T = all[if (index < 0) index + size else index]

    override fun set(index: Int, element: T): T = all.set(if (index < 0) index + size else index, element)

    override fun add(index: Int, element: T) {
        if (maxlen != null && size >= maxlen) throw IndexError("deque already at its maximum size")
        all.add(index, element)
    }

    override fun add(element: T): Boolean {
        append(element)
        return true
    }

    override fun removeAt(index: Int): T = all.removeAt(if (index < 0) index + size else index)

    fun append(x: T) {
        all.addLast(x)
        if (maxlen != null && size > maxlen) all.removeFirst()
    }

    fun appendleft(x: T) {
        all.addFirst(x)
        if (maxlen != null && size > maxlen) all.removeLast()
    }

    fun extend(items: Iterable<T>) {
        for (x in items) append(x)
    }

    fun extendleft(items: Iterable<T>) {
        for (x in items) appendleft(x)
    }

    fun pop(): T = if (all.isEmpty()) throw IndexError("pop from an empty deque") else all.removeLast()

    fun popleft(): T = if (all.isEmpty()) throw IndexError("pop from an empty deque") else all.removeFirst()

    override fun clear() = all.clear()
}

class OrderedDict<K, V> private constructor(private val map: LinkedHashMap<K, V>) : MutableMap<K, V> by map {
    constructor() : this(LinkedHashMap<K, V>())

    constructor(from: Map<K, V>) : this(LinkedHashMap<K, V>(from))

    override fun equals(other: Any?): Boolean = map == other

    override fun hashCode(): Int = map.hashCode()

    override fun toString(): String = map.toString()

    fun moveToEnd(key: K, last: Boolean = true) {
        if (!containsKey(key)) throw KeyError(repr(key))
        @Suppress("UNCHECKED_CAST")
        val value = remove(key) as V
        if (last) {
            put(key, value)
        } else {
            val rest = LinkedHashMap<K, V>(map)
            clear()
            put(key, value)
            putAll(rest)
        }
    }

    /** The one that was put in last, or with `last = false` the first. */
    fun popitem(last: Boolean = true): Pair<K, V> {
        if (isEmpty()) throw KeyError("'dictionary is empty'")
        val e = if (last) entries.last() else entries.first()
        val out = e.key to e.value
        remove(out.first)
        return out
    }
}

/** `d[key]` makes what is missing and keeps it; `get(key, otherwise)` does not. */
@Suppress("ClassName")
class defaultdict<K, V>(private val defaultFactory: () -> V) : AbstractMutableMap<K, V>() {
    private val map = LinkedHashMap<K, V>()

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = map.entries

    override fun put(key: K, value: V): V? = map.put(key, value)

    override fun containsKey(key: K): Boolean = map.containsKey(key)

    override fun remove(key: K): V? = map.remove(key)

    @Suppress("UNCHECKED_CAST")
    override fun get(key: K): V & Any = (if (map.containsKey(key)) map[key] as V else defaultFactory().also { map[key] = it }) as (V & Any)
}

/** For who writes `collections.deque()`. */
object collections {
    fun <T> deque(items: Iterable<T> = emptyList(), maxlen: Int? = null): base.deque<T> = base.deque(items, maxlen)

    fun <K> Counter(): base.Counter<K> = base.Counter()

    fun <K> Counter(items: Iterable<K>): base.Counter<K> = base.Counter(items)

    fun <K, V> OrderedDict(): base.OrderedDict<K, V> = base.OrderedDict()

    fun <K, V> defaultdict(defaultFactory: () -> V): base.defaultdict<K, V> = base.defaultdict(defaultFactory)
}

// ── functools ──

/** What `lru_cache` gives: the function, and what it remembers. */
open class Cached<R>(private val maxsize: Int?) {
    /** One answer, between the one that was used before it and the one that was used after it. */
    private class Kept<R>(val key: Any?, val value: R) {
        var older: Kept<R>? = null
        var newer: Kept<R>? = null
    }

    private var kept = HashMap<Any?, Kept<R>>()
    private var oldest: Kept<R>? = null
    private var newest: Kept<R>? = null
    private val lock = Guard()

    private fun unlink(one: Kept<R>) {
        val (older, newer) = one.older to one.newer
        if (older == null) oldest = newer else older.newer = newer
        if (newer == null) newest = older else newer.older = older
        one.older = null
        one.newer = null
    }

    private fun last(one: Kept<R>) {
        one.older = newest
        if (oldest == null) oldest = one else newest!!.newer = one
        newest = one
    }

    /** A hit becomes the newest, so that the one longest unused is the oldest, and goes when there is one too many. */
    fun remembered(key: Any?, work: () -> R): R {
        if (maxsize == 0) return work()
        val had =
            lock.hold {
                kept[key]?.also {
                    if (it !== newest) {
                        unlink(it)
                        last(it)
                    }
                }
            }
        if (had != null) return had.value
        val r = work()
        lock.hold {
            kept[key]?.let { unlink(it) } // another thread was as quick
            val one = Kept(key, r)
            kept[key] = one
            last(one)
            if (maxsize != null && kept.size > maxsize) {
                oldest!!.let {
                    unlink(it)
                    kept.remove(it.key)
                }
            }
        }
        return r
    }

    /** A new map, so that the room it took is free too. */
    fun cacheClear() =
        lock.hold {
            kept = HashMap()
            oldest = null
            newest = null
        }

    val size: Int get() = lock.hold { kept.size }
}

class Cached0<R>(maxsize: Int?, private val wrapped: () -> R) : Cached<R>(maxsize) {
    operator fun invoke(): R = remembered(Unit) { wrapped() }
}

class Cached1<A, R>(maxsize: Int?, private val wrapped: (A) -> R) : Cached<R>(maxsize) {
    operator fun invoke(a: A): R = remembered(a) { wrapped(a) }
}

class Cached2<A, B, R>(maxsize: Int?, private val wrapped: (A, B) -> R) : Cached<R>(maxsize) {
    operator fun invoke(a: A, b: B): R = remembered(a to b) { wrapped(a, b) }
}

/** `@functools.lru_cache(n)`: `val f = lruCache(n) { x: String -> ... }`. */
fun <R> lruCache(maxsize: Int? = 128, f: () -> R): Cached0<R> = Cached0(maxsize, f)

fun <A, R> lruCache(maxsize: Int? = 128, f: (A) -> R): Cached1<A, R> = Cached1(maxsize, f)

fun <A, B, R> lruCache(maxsize: Int? = 128, f: (A, B) -> R): Cached2<A, B, R> = Cached2(maxsize, f)

object functools {
    fun <R> lruCache(maxsize: Int? = 128, f: () -> R): Cached0<R> = Cached0(maxsize, f)

    fun <A, R> lruCache(maxsize: Int? = 128, f: (A) -> R): Cached1<A, R> = Cached1(maxsize, f)

    fun <A, B, R> lruCache(maxsize: Int? = 128, f: (A, B) -> R): Cached2<A, B, R> = Cached2(maxsize, f)

    fun <R> cache(f: () -> R): Cached0<R> = Cached0(null, f)

    fun <A, R> cache(f: (A) -> R): Cached1<A, R> = Cached1(null, f)
}

/**
 * A dict that several threads use without a lock. In Python one step on a dict is whole by itself (`d[k] = v`, `d.pop(k)`, `dict(d)`), in Kotlin it is
 * not: here it is. Who goes through it goes through a copy; to take out while going through, take out of the map itself. Equal as any map is.
 */
class SharedMap<K, V>(from: Map<K, V> = emptyMap()) : MutableMap<K, V> {
    private val guard = Guard()
    private val own = LinkedHashMap(from)

    override val size: Int get() = guard.hold { own.size }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = copy().entries
    override val keys: MutableSet<K> get() = copy().keys
    override val values: MutableCollection<V> get() = copy().values

    fun copy(): LinkedHashMap<K, V> = guard.hold { LinkedHashMap(own) }

    override fun isEmpty(): Boolean = size == 0

    override fun containsKey(key: K): Boolean = guard.hold { own.containsKey(key) }

    override fun containsValue(value: V): Boolean = guard.hold { own.containsValue(value) }

    override fun get(key: K): V? = guard.hold { own[key] }

    override fun put(key: K, value: V): V? = guard.hold { own.put(key, value) }

    override fun putAll(from: Map<out K, V>) = guard.hold { own.putAll(from) }

    override fun remove(key: K): V? = guard.hold { own.remove(key) }

    override fun clear() = guard.hold { own.clear() }

    /** One step, as `dict.setdefault`. */
    fun getOrPut(key: K, made: () -> V): V = guard.hold { if (own.containsKey(key)) own.getValue(key) else made().also { own[key] = it } }

    /** One step, as `dict.pop`. */
    fun pop(key: K): V = guard.hold { own.pop(key) }

    fun pop(key: K, otherwise: V): V = guard.hold { own.pop(key, otherwise) }

    override fun equals(other: Any?): Boolean = copy() == (if (other is SharedMap<*, *>) other.copy() else other)

    override fun hashCode(): Int = copy().hashCode()

    override fun toString(): String = copy().toString()
}

/** A list that several threads use without a lock: as [SharedMap]. With `maxlen` as a deque that is added to at its end: the oldest goes. */
class SharedList<T>(from: Collection<T> = emptyList(), val maxlen: Int? = null) : AbstractMutableList<T>() {
    private val guard = Guard()
    private val own = ArrayList(from)

    override val size: Int get() = guard.hold { own.size }

    fun copy(): ArrayList<T> = guard.hold { ArrayList(own) }

    override fun get(index: Int): T = guard.hold { own[index] }

    override fun set(index: Int, element: T): T = guard.hold { own.set(index, element) }

    override fun add(index: Int, element: T) = guard.hold { own.add(index, element) }

    override fun add(element: T): Boolean = guard.hold {
        own.add(element)
        if (maxlen != null && own.size > maxlen) own.removeAt(0)
        true
    }

    override fun addAll(elements: Collection<T>): Boolean = elements.toList().let { guard.hold { own.addAll(it) } }

    override fun removeAt(index: Int): T = guard.hold { own.removeAt(index) }

    override fun remove(element: T): Boolean = guard.hold { own.remove(element) }

    override fun clear() = guard.hold { own.clear() }

    // Kotlin's own ask how many there are and take them afterwards, and in between there may be fewer

    fun toList(): List<T> = copy()

    fun toMutableList(): MutableList<T> = copy()

    fun cut(from: Int = 0, to: Int? = null): MutableList<T> = copy().cut(from, to)

    override fun iterator(): MutableIterator<T> = Walk(copy().iterator(), ::remove)

    override fun contains(element: T): Boolean = guard.hold { own.contains(element) }

    override fun indexOf(element: T): Int = guard.hold { own.indexOf(element) }
}

/** Goes through a copy; what it takes out is taken out of the collection itself. */
private class Walk<T>(private val copy: Iterator<T>, private val take: (T) -> Boolean) : MutableIterator<T> {
    private var last: List<T> = emptyList()

    override fun hasNext() = copy.hasNext()

    override fun next(): T = copy.next().also { last = listOf(it) }

    override fun remove() {
        if (last.isEmpty()) throw IllegalStateException()
        take(last[0])
        last = emptyList()
    }
}

/** A set that several threads use without a lock: as [SharedMap]. */
class SharedSet<T>(from: Collection<T> = emptyList()) : AbstractMutableSet<T>() {
    private val guard = Guard()
    private val own = LinkedHashSet(from)

    override val size: Int get() = guard.hold { own.size }

    fun copy(): LinkedHashSet<T> = guard.hold { LinkedHashSet(own) }

    fun toList(): List<T> = guard.hold { ArrayList(own) }

    fun toMutableList(): MutableList<T> = guard.hold { ArrayList(own) }

    override fun add(element: T): Boolean = guard.hold { own.add(element) }

    override fun addAll(elements: Collection<T>): Boolean = elements.toList().let { guard.hold { own.addAll(it) } }

    override fun remove(element: T): Boolean = guard.hold { own.remove(element) }

    override fun clear() = guard.hold { own.clear() }

    override fun contains(element: T): Boolean = guard.hold { own.contains(element) }

    override fun iterator(): MutableIterator<T> = Walk(copy().iterator(), ::remove)
}

fun <K, V> sharedMap(vararg pairs: Pair<K, V>): SharedMap<K, V> = SharedMap(linkedMapOf(*pairs))

fun <T> sharedList(vararg items: T, maxlen: Int? = null): SharedList<T> = SharedList(items.asList(), maxlen)

fun <T> sharedSet(vararg items: T): SharedSet<T> = SharedSet(items.asList())

object weakref {
    /** A dict that holds no key: what belongs to it goes, some time after nobody has the key any more. For one thread at a time. */
    class WeakKeyDictionary<K : Any, V> : MutableMap<K, V> by weakMap()
}
