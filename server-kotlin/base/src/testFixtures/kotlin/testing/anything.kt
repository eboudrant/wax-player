/**
 * Python's tests look into whatever a function gives back without saying what it is: `ask(...)[2]["tracks"][0]["title"]`. These let the Kotlin ones do the
 * same with an `Any?`, and fail as Python does when it is not that. For the tests only: the server says what its values are.
 */
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package testing

import base.*
import kotlin.internal.LowPriorityInOverloadResolution

/** `x[key]`: of a dict, a row, a list, a pair, a text or bytes, from the end when below 0. */
@LowPriorityInOverloadResolution
operator fun Any?.get(key: Any?): Any? =
    when (this) {
        is sqlite3.Row -> if (key is String) (this as Map<String, Any?>).getValue(key) else (this as List<Any?>).let { l -> l[int(key).let { n -> if (n < 0) n + l.size else n }] }
        is Map<*, *> -> if (containsKey(key)) (this as Map<Any?, Any?>)[key] else entries.firstOrNull { eq(it.key, key) }?.let { it.value } ?: if (entries.any { eq(it.key, key) }) null else throw KeyError(repr(key))
        is String -> at(int(key))
        is ByteArray -> at(int(key))
        null -> throw TypeError("'NoneType' object is not subscriptable")
        else -> items(this).let { l -> int(key).let { n -> if (n in -l.size until l.size) l[if (n < 0) n + l.size else n] else throw IndexError("list index out of range") } }
    }

@LowPriorityInOverloadResolution
operator fun Any?.set(key: Any?, value: Any?) {
    when (this) {
        is MutableMap<*, *> -> (this as MutableMap<Any?, Any?>)[key] = value
        is MutableList<*> -> (this as MutableList<Any?>)[int(key).let { if (it < 0) it + size else it }] = value
        else -> throw TypeError("${repr(this)} does not support item assignment")
    }
}

/** All that is in it, one after the other: of a dict its keys. */
fun items(x: Any?): List<Any?> =
    when (x) {
        is Pair<*, *> -> listOf(x.first, x.second)
        is Triple<*, *, *> -> listOf(x.first, x.second, x.third)
        is Map.Entry<*, *> -> listOf(x.key, x.value)
        is List<*> -> x
        is Map<*, *> -> x.keys.toList()
        is Iterable<*> -> x.toList()
        is Sequence<*> -> x.toList()
        is Array<*> -> x.asList()
        is ByteArray -> x.map { it.toInt() and 255 }
        is String -> x.chars_
        else -> throw TypeError("${repr(x)} is not iterable")
    }

@LowPriorityInOverloadResolution
operator fun Any?.iterator(): Iterator<Any?> = items(this).iterator()

@LowPriorityInOverloadResolution
operator fun Any?.component1(): Any? = items(this)[0]

@LowPriorityInOverloadResolution
operator fun Any?.component2(): Any? = items(this)[1]

@LowPriorityInOverloadResolution
operator fun Any?.component3(): Any? = items(this)[2]

@LowPriorityInOverloadResolution
operator fun Any?.component4(): Any? = items(this)[3]

@LowPriorityInOverloadResolution
operator fun Any?.component5(): Any? = items(this)[4]

@LowPriorityInOverloadResolution
operator fun Any?.component6(): Any? = items(this)[5]

@LowPriorityInOverloadResolution
operator fun Any?.component7(): Any? = items(this)[6]

@LowPriorityInOverloadResolution
inline fun <R> Any?.map(made: (Any?) -> R): List<R> = items(this).map(made)

@LowPriorityInOverloadResolution
inline fun Any?.filter(wanted: (Any?) -> Boolean): List<Any?> = items(this).filter(wanted)

@LowPriorityInOverloadResolution
inline fun Any?.any(wanted: (Any?) -> Boolean): Boolean = items(this).any(wanted)

@LowPriorityInOverloadResolution
inline fun Any?.all(wanted: (Any?) -> Boolean): Boolean = items(this).all(wanted)

@LowPriorityInOverloadResolution
fun Any?.sorted(): List<Any?> = items(this).sortedWith(::compare)

@LowPriorityInOverloadResolution
inline fun Any?.sortedBy(crossinline key: (Any?) -> Any?): List<Any?> = items(this).sortedWith { a, b -> compare(key(a), key(b)) }

@LowPriorityInOverloadResolution
fun Any?.cut(from: Int = 0, to: Int? = null): Any? = if (this is String) cut(from, to) else if (this is ByteArray) cut(from, to) else items(this).cut(from, to)

@LowPriorityInOverloadResolution
fun Any?.toList(): List<Any?> = items(this).toList()

@LowPriorityInOverloadResolution
fun Any?.toMutableList(): MutableList<Any?> = items(this).toMutableList()

@LowPriorityInOverloadResolution
fun Any?.toMutableSet(): MutableSet<Any?> = items(this).toMutableSet()

@Suppress("UNCHECKED_CAST")
@LowPriorityInOverloadResolution
fun Any?.toMutableMap(): MutableMap<Any?, Any?> = if (this is Map<*, *>) LinkedHashMap(this as Map<Any?, Any?>) else items(this).associate { (k, v) -> k to v }.toMutableMap()

@LowPriorityInOverloadResolution
operator fun Any?.contains(x: Any?): Boolean = if (this is String) contains(x as String) else if (this is Map<*, *>) keys.any { eq(it, x) } else items(this).any { eq(it, x) }

@LowPriorityInOverloadResolution
fun len(x: Any?): Int = when (x) { is String -> base.len(x); is Map<*, *> -> x.size; else -> items(x).size }

/** As Python orders them: numbers, texts, and lists by their first difference. */
fun compare(a: Any?, b: Any?): Int {
    if (a is Number && b is Number || a is Boolean || b is Boolean) return if (a is Double || b is Double) float(a).compareTo(float(b)) else long(a).compareTo(long(b))
    if (a is String && b is String) return a.compareTo(b)
    if (a == null || b == null) throw TypeError("'<' not supported between ${repr(a)} and ${repr(b)}")
    val (x, y) = items(a) to items(b)
    for (i in 0 until minOf(x.size, y.size)) compare(x[i], y[i]).let { if (it != 0) return it }
    return x.size.compareTo(y.size)
}

@LowPriorityInOverloadResolution
operator fun Any?.compareTo(other: Any?): Int = compare(this, other)

@LowPriorityInOverloadResolution
operator fun Any?.plus(other: Any?): Any? =
    when {
        this is String && other is String -> this + other
        this is Number && other is Number -> if (this is Double || other is Double) toDouble() + other.toDouble() else small(toLong() + other.toLong())
        else -> items(this) + items(other)
    }

@LowPriorityInOverloadResolution
operator fun Any?.minus(other: Any?): Any? = if (this is Double || other is Double) float(this) - float(other) else if (this is Number) small(toLong() - long(other)) else items(this).filter { it !in other }

@LowPriorityInOverloadResolution
operator fun Any?.times(other: Any?): Any? = if (this is Double || other is Double) float(this) * float(other) else if (this is Number) small(toLong() * long(other)) else if (this is String) repeat(int(other)) else List(int(other)) { items(this) }.flatten()

private fun small(x: Long): Number = if (x in Int.MIN_VALUE..Int.MAX_VALUE) x.toInt() else x

/** The name of a function or a field as it is in Kotlin: for a `patch` whose name is worked out. */
fun camel(name: Any?): String {
    val text = name as String
    val bare = text.trim('_')
    if (bare.isEmpty() || bare[0].isUpperCase()) return text
    val words = bare.split('_')
    return text.takeWhile { it == '_' } + words[0] + words.drop(1).joinToString("") { w -> w.replaceFirstChar { it.uppercase() } }
}

/** `**x` of a dict that is not known to be one. */
@LowPriorityInOverloadResolution
val Any?.pairs: Array<Pair<String, Any?>> get() = (this as Map<*, *>).entries.map { (it.key as String) to it.value }.toTypedArray()

@LowPriorityInOverloadResolution
val Any?.entries: List<Pair<Any?, Any?>> get() = (this as Map<*, *>).entries.map { it.key to it.value }

@LowPriorityInOverloadResolution
val Any?.keys: List<Any?> get() = (this as Map<*, *>).keys.toList()

@LowPriorityInOverloadResolution
val Any?.values: List<Any?> get() = (this as Map<*, *>).values.toList()

@LowPriorityInOverloadResolution
operator fun Any?.div(name: String): Path = (this as Path) / name

fun longs(x: Any?): List<Long> = items(x).map { long(it) }

fun iter(x: Any?): Iterator<Any?> = if (x is Iterator<*>) x else items(x).iterator()

class StopIteration : Exception()

fun <T> next(x: Iterator<T>): T = if (x.hasNext()) x.next() else throw StopIteration()

/** `setattr(config, "DATA_DIR", x)`: for good, or until it is set again. */
fun setattr(target: Any, name: String, value: Any?) {
    patcher(target, name, value).start()
}

/** `getattr(x, "name")`: a field's value. */
fun getattr(target: Any?, name: String): Any? =
    generateSequence<Class<*>>(target!!.javaClass) { it.superclass }.firstNotNullOfOrNull { c -> c.declaredFields.firstOrNull { it.name == name } }?.let { it.isAccessible = true; it.get(target) }
        ?: target.javaClass.methods.firstOrNull { it.parameterCount == 0 && it.name == "get" + name.replaceFirstChar { c -> c.uppercase() } }?.invoke(target)

/** `__file__` of a test: a name in `tests/`. */
val __test__: String = base.__file__.replace("server/code", "tests/code")
