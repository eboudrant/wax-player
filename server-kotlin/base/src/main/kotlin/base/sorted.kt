/**
 * Python's `sorted(x, key=...)` and `x.sort(key=...)`: each key is asked for once, in the order of the things, and all of it (a tuple's second part too, whether the
 * first decides or not). Kotlin's own functions of these names ask for two keys at every comparison, which for 1,000 things are some 20,000. Stable, as both are.
 */
package base

import kotlin.collections.sortWith as sortByComparing

private class Part<T>(val key: (T) -> Any?, val order: Comparator<Any?>)

/** What things are sorted by: one key after the other. Where it is asked to compare two (`minWith`), it asks for their keys each time, as Kotlin's own. */
private class Keys<T>(val parts: List<Part<T>>) : Comparator<T> {
    override fun compare(a: T, b: T): Int {
        for (p in parts) p.order.compare(p.key(a), p.key(b)).let { if (it != 0) return it }
        return 0
    }
}

@Suppress("UNCHECKED_CAST")
private val UP = Comparator<Any?> { a, b -> compareValues(a as Comparable<Any>?, b as Comparable<Any>?) }
private val DOWN = Comparator<Any?> { a, b -> UP.compare(b, a) }

fun <T> compareBy(vararg selectors: (T) -> Comparable<*>?): Comparator<T> = Keys(selectors.map { Part(it, UP) })

fun <T> compareBy(selector: (T) -> Comparable<*>?): Comparator<T> = Keys(listOf(Part(selector, UP)))

@Suppress("UNCHECKED_CAST")
fun <T, K> compareBy(comparator: Comparator<in K>, selector: (T) -> K): Comparator<T> = Keys(listOf(Part(selector, comparator as Comparator<Any?>)))

fun <T> compareByDescending(selector: (T) -> Comparable<*>?): Comparator<T> = Keys(listOf(Part(selector, DOWN)))

/** Another comparator counts as one key, the thing itself. */
@Suppress("UNCHECKED_CAST")
private fun <T> Comparator<T>.and(next: Part<T>): Comparator<T> = Keys((if (this is Keys<T>) parts else listOf(Part<T>({ it }, this as Comparator<Any?>))) + next)

fun <T> Comparator<T>.thenBy(selector: (T) -> Comparable<*>?): Comparator<T> = and(Part(selector, UP))

fun <T> Comparator<T>.thenByDescending(selector: (T) -> Comparable<*>?): Comparator<T> = and(Part(selector, DOWN))

private fun <T> inOrder(all: List<T>, by: Keys<T>): MutableList<T> {
    val keys = List(by.parts.size) { arrayOfNulls<Any?>(all.size) }
    for (i in all.indices) for (k in keys.indices) keys[k][i] = by.parts[k].key(all[i])
    val places = all.indices.toMutableList()
    places.sortByComparing { a, b ->
        var n = 0
        var k = 0
        while (n == 0 && k < keys.size) n = by.parts[k].order.compare(keys[k][a], keys[k][b]).also { k++ }
        n
    }
    return places.mapTo(ArrayList(all.size)) { all[it] }
}

@Suppress("UNCHECKED_CAST")
fun <T> Iterable<T>.sortedWith(comparator: Comparator<in T>): List<T> {
    val all = toMutableList()
    if (comparator is Keys<*>) return inOrder(all, comparator as Keys<T>)
    return all.apply { sortByComparing(comparator) }
}

/** The list is as it was when a key throws. */
@Suppress("UNCHECKED_CAST")
fun <T> MutableList<T>.sortWith(comparator: Comparator<in T>) {
    if (comparator !is Keys<*>) return sortByComparing(comparator)
    for ((i, x) in inOrder(this, comparator as Keys<T>).withIndex()) this[i] = x
}

fun <T, R : Comparable<R>> Iterable<T>.sortedBy(selector: (T) -> R?): List<T> = sortedWith(compareBy(selector))

fun <T, R : Comparable<R>> Iterable<T>.sortedByDescending(selector: (T) -> R?): List<T> = sortedWith(compareByDescending(selector))

fun <T, R : Comparable<R>> MutableList<T>.sortBy(selector: (T) -> R?) = sortWith(compareBy(selector))

fun <T, R : Comparable<R>> MutableList<T>.sortByDescending(selector: (T) -> R?) = sortWith(compareByDescending(selector))
