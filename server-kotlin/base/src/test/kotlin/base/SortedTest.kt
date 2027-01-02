package base

import kotlin.collections.sortedWith as kotlinsSortedWith
import kotlin.comparisons.compareBy as kotlinsCompareBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** `sorted(x, key=...)`: each key is asked for once, and what is equal stays in its order. */
class SortedTest {
    private val asked = mutableListOf<String>()

    private fun key(what: String, x: Int, value: Int?) = value.also { asked.add("$what$x") }

    @Test
    fun each_key_once_and_in_order() {
        val few = listOf(3, 1, 2, 5, 4)
        for (sort in listOf<() -> List<Int>>(
            { few.sortedBy { key("a", it, it) } }, { few.sortedByDescending { key("a", it, -it) } }, { few.toMutableList().apply { sortBy { key("a", it, it) } } },
            { few.toMutableList().apply { sortByDescending { key("a", it, -it) } } }, { few.toSet().sortedWith(compareBy { key("a", it, it) }) },
            { few.sortedWith(compareBy(kotlin.Comparator<Int> { a, b -> a - b }) { x: Int -> key("a", x, x)!! }) },
        )) {
            asked.clear()
            assertEquals(listOf(1, 2, 3, 4, 5), sort())
            assertEquals(few.map { "a$it" }, asked)
        }
        // of several all, as Python's tuple, also where the first one decides
        for (by in listOf(compareBy<Int>({ key("a", it, it) }, { key("b", it, 0) }), compareBy<Int> { key("a", it, it) }.thenBy { key("b", it, 0) }, compareBy<Int> { key("a", it, it) }.thenByDescending { key("b", it, 0) })) {
            asked.clear()
            assertEquals(listOf(1, 2, 3, 4, 5), few.sortedWith(by))
            assertEquals(few.flatMap { listOf("a$it", "b$it") }, asked)
        }
        asked.clear()
        assertEquals(listOf(7), listOf(7).sortedBy { key("a", it, it) })
        assertEquals(listOf("a7"), asked)
        assertEquals(emptyList<Int>(), emptyList<Int>().sortedBy { key("a", it, it) })
        val many = List(1000) { (it * 7919) % 1009 }
        asked.clear()
        assertEquals(many.sorted(), many.sortedBy { key("", it, it) })
        assertEquals(1000, asked.size)
    }

    @Test
    fun as_kotlins_own() {
        val chance = random.Random(3)
        repeat(300) {
            val all = List(chance.randrange(40)) { n -> Triple(listOf(null, 1, 2, 3)[chance.randrange(4)], "x${chance.randrange(3)}", n) }
            val one = kotlinsCompareBy<Triple<Int?, String, Int>>({ it.first }, { it.second })
            val here = compareBy<Triple<Int?, String, Int>>({ it.first }, { it.second })
            assertEquals(all.kotlinsSortedWith(one), all.sortedWith(here)) // the third tells whether equal ones kept their order
            assertEquals(all.kotlinsSortedWith(one), all.sortedWith(one))
            assertEquals(all.kotlinsSortedWith(one), all.toMutableList().apply { sortWith(here) })
            val down = all.withIndex().kotlinsSortedWith { a, b -> compareValues(b.value.second, a.value.second).let { if (it != 0) it else a.index - b.index } }.map { it.value }
            assertEquals(down, all.sortedByDescending { it.second }) // Python's `reverse=True` keeps the order of equal ones too
            assertEquals(all.minWithOrNull(one), all.minWithOrNull(here))
            assertEquals(all.maxWithOrNull(one), all.maxWithOrNull(here))
        }
        val backwards = kotlin.Comparator<String> { a, b -> b.length - a.length }
        assertEquals(listOf("ccc", "bb", "a", "d"), listOf("bb", "a", "d", "ccc").sortedWith(backwards.thenBy { it }))
    }

    @Test
    fun a_key_that_throws_changes_nothing() {
        val all = mutableListOf(3, 1, 2)
        assertThrows(ValueError::class.java) { all.sortBy { if (it == 2) throw ValueError("no") else it } }
        assertEquals(listOf(3, 1, 2), all)
    }
}
