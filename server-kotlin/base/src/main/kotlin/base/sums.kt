/** Python's `sum` of numbers with a point: what gets lost at each step is kept apart and added at the end, so the last digits are others than Kotlin's. */
@file:OptIn(kotlin.experimental.ExperimentalTypeInference::class)

package base

import kotlin.math.abs

/** Adds up as Python does since 3.12 (Neumaier). */
@PublishedApi
internal class Sum {
    private var all = 0.0
    private var lost = 0.0

    fun add(x: Double) {
        val t = all + x
        lost += if (abs(all) >= abs(x)) all - t + x else x - t + all
        all = t
    }

    /** What was lost is no number once the sum is beyond all numbers: it is left out then. */
    val result: Double get() = if (lost != 0.0 && lost.isFinite()) all + lost else all
}

fun Iterable<Double>.sum(): Double = Sum().also { s -> forEach { s.add(it) } }.result

fun Sequence<Double>.sum(): Double = Sum().also { s -> forEach { s.add(it) } }.result

fun DoubleArray.sum(): Double = Sum().also { s -> forEach { s.add(it) } }.result

@OverloadResolutionByLambdaReturnType
@JvmName("sumOfDouble")
inline fun <T> Iterable<T>.sumOf(selector: (T) -> Double): Double {
    val sum = Sum()
    for (x in this) sum.add(selector(x))
    return sum.result
}

/** Beside the one above, so that the compiler looks at all three: as Kotlin's own. */
@OverloadResolutionByLambdaReturnType
@JvmName("sumOfInt")
inline fun <T> Iterable<T>.sumOf(selector: (T) -> Int): Int {
    var sum = 0
    for (x in this) sum += selector(x)
    return sum
}

@OverloadResolutionByLambdaReturnType
@JvmName("sumOfLong")
inline fun <T> Iterable<T>.sumOf(selector: (T) -> Long): Long {
    var sum = 0L
    for (x in this) sum += selector(x)
    return sum
}
