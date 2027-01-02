package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionsTest {
    @Test
    fun counters() {
        val c = Counter("abracadabra".toList())
        assertEquals(listOf('a' to 5, 'b' to 2, 'r' to 2, 'c' to 1, 'd' to 1), c.mostCommon())
        assertEquals(listOf('a' to 5), c.mostCommon(1))
        assertEquals(0, c['z'])
        c['z'] += 2
        assertEquals(2, c['z'])
        val d = Counter(mapOf("a" to 0, "b" to -1, "c" to 2))
        d += Counter()
        assertEquals(mapOf("c" to 2), d)
        val f = FloatCounter<String>()
        f["x"] += 1.5
        assertEquals(listOf("x" to 1.5), f.mostCommon())
    }

    @Test
    fun deques_and_dicts() {
        val d = deque<Int>(maxlen = 3)
        d.extend(listOf(1, 2, 3, 4))
        assertEquals(listOf(2, 3, 4), d)
        assertEquals(2, d.popleft())
        d.appendleft(0)
        assertEquals(4, d.pop())
        assertEquals(listOf(0, 3), d)
        assertThrows(IndexError::class.java) { deque<Int>().popleft() }
        val o = OrderedDict(linkedMapOf("a" to 1, "b" to 2, "c" to 3))
        o.moveToEnd("a")
        assertEquals("b" to 2, o.popitem(last = false))
        assertEquals("a" to 1, o.popitem())
        assertEquals(mapOf("c" to 3), o)
        assertThrows(KeyError::class.java) { o.moveToEnd("x") }
        val dd = defaultdict<String, MutableList<Int>> { mutableListOf() }
        assertEquals(null, dd.get("k", null as MutableList<Int>?))
        dd["k"].add(1)
        assertEquals(mapOf("k" to listOf(1)), dd)
    }

    @Test
    fun what_several_threads_use() {
        val set = sharedSet("a", "b")
        val list = sharedList<Int>()
        List(4) { k -> threading.Thread(target = { repeat(500) { set.add("$k-$it"); list.add(it); set.toList() } }).also { it.start() } }.forEach { it.join() }
        assertEquals(listOf(2002, 2000), listOf(set.size, list.size))
        for (x in set) if (x.startsWith("0-")) set.remove(x) // while going through it
        assertEquals(1502, set.size)
        set.removeAll { '-' in it }
        assertEquals(setOf("a", "b"), set)
        list.removeAll { it != 7 }
        assertEquals("out of the list itself, not of a copy", listOf(7, 7, 7, 7), list)
        set.clear()
        assertEquals(0, set.size)
        val last = sharedList(1, maxlen = 3)
        for (n in 2..5) last.add(n)
        assertEquals(listOf(3, 4, 5), last)
    }

    @Test
    fun what_goes_with_its_key() {
        val kept = Any()
        val d = weakref.WeakKeyDictionary<Any, Int>()
        d[kept] = 1
        d[Any()] = 2
        assertEquals(listOf<Int?>(1, null), listOf(d[kept], d[Any()]))
        val until = time.monotonic() + 5
        while (d.size > 1 && time.monotonic() < until) System.gc().also { time.sleep(0.01) }
        assertEquals(listOf(1), d.values.toList())
    }

    @Test
    fun what_is_remembered() {
        var calls = 0
        val twice = lruCache(2) { x: Int -> calls++; x * 2 }
        assertEquals(listOf(2, 4, 2, 6, 2, 4), listOf(1, 2, 1, 3, 1, 2).map { twice(it) })
        assertEquals(4, calls)
        twice.cacheClear()
        twice(1)
        assertEquals(5, calls)
    }

    /** One adds and takes away, the other copies: each copy is the whole of one moment. */
    @Test
    fun copied_while_it_changes() {
        val (list, set) = sharedList(1, 2, 3, 4) to sharedSet(1, 2, 3, 4)
        val over = threading.Event()
        val t = threading.Thread(target = {
            while (!over.isSet()) {
                repeat(3) { list.removeAt(list.size - 1); set.remove(4 - it) }
                for (x in 2..4) { list.add(x); set.add(x) }
            }
        })
        t.start()
        try {
            val end = time.monotonic() + 1
            while (time.monotonic() < end) {
                for (some in listOf(list.toList(), list.toMutableList(), set.toList(), set.toMutableList())) assertEquals(some.indices.map { it + 1 }, some)
                assertTrue(list.cut(0, 3).let { it.size in 1..3 && it[0] == 1 })
            }
        } finally {
            over.set()
            t.join()
        }
    }

    /** Beside one that is written down plainly: the one longest unused goes first. */
    @Test
    fun what_a_cache_keeps() {
        val chance = random.Random(9)
        for (most in listOf(0, 1, 3, 10, null)) {
            var calls = 0
            val f = lruCache(most) { x: Int? -> calls++; "said $x" }
            val plain = LinkedHashMap<Int?, String>()
            var expected = 0
            repeat(4000) {
                val x = chance.randrange(15).let { if (it == 14) null else it }
                if (x in plain) plain[x] = plain.remove(x)!!
                else {
                    expected++
                    plain[x] = "said $x"
                    if (most != null && plain.size > most) plain.remove(plain.keys.first())
                }
                assertEquals("said $x", f(x))
                assertEquals(expected, calls)
                if (it % 1000 == 999) {
                    assertEquals(plain.size, f.size)
                    f.cacheClear()
                    plain.clear()
                    assertEquals(0, f.size)
                }
            }
        }
        lateinit var fib: Cached1<Int, Long>
        fib = lruCache(5) { n: Int -> if (n < 2) n.toLong() else fib(n - 1) + fib(n - 2) } // it asks itself while it is asked
        assertEquals(12586269025L, fib(50))
    }
}
