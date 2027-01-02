/**
 * Python's `unittest.TestCase` over JUnit 4: `setUp`, the test, `tearDown`, the cleanups, and its
 * asserts, which compare as Python does.
 */
@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package testing

import base.eq
import base.logging
import base.re
import base.repr
import base.truthy
import kotlin.contracts.contract
import org.junit.AssumptionViolatedException
import org.junit.ClassRule
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.TestRule
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement

/** What `assertLogs` saw: `output` as `LEVEL:name:message`. */
class Watcher {
    val records = mutableListOf<logging.LogRecord>()
    val output = mutableListOf<String>()
}

@org.junit.runner.RunWith(InOrder::class)
abstract class TestCase {
    private val cleanups = mutableListOf<() -> Unit>()
    private val failures = mutableListOf<Throwable>()
    private var method = ""

    open fun setUp() {}

    open fun tearDown() {}

    @get:Rule
    val around: TestRule = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                method = description.methodName
                val errors = mutableListOf<Throwable>()
                fun kept(block: () -> Unit) {
                    try {
                        block()
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
                var ready = false
                kept {
                    setUp()
                    ready = true
                }
                if (ready) {
                    kept { base.evaluate() }
                    errors.addAll(failures)
                    kept { tearDown() }
                }
                while (cleanups.isNotEmpty()) kept(cleanups.removeAt(cleanups.lastIndex))
                failures.clear()
                MultipleFailureException.assertEmpty(errors)
            }
        }
    }

    fun id(): String = "${javaClass.name}.$method"

    fun addCleanup(block: () -> Unit) {
        cleanups.add(block)
    }

    /** All that was given to [addCleanup] so far, the last one first; what goes wrong in one counts as the test's. */
    fun doCleanups() {
        while (cleanups.isNotEmpty()) {
            try {
                cleanups.removeAt(cleanups.lastIndex)()
            } catch (e: Throwable) {
                failures.add(e)
            }
        }
    }

    fun fail(msg: String = ""): Nothing = throw AssertionError(msg)

    fun skipTest(reason: String): Nothing = throw AssumptionViolatedException(reason)

    fun skipIf(condition: Any?, reason: String) {
        if (truthy(condition)) skipTest(reason)
    }

    fun skipUnless(condition: Any?, reason: String) {
        if (!truthy(condition)) skipTest(reason)
    }

    /** A failure in it is kept, and the test goes on. */
    fun subTest(vararg params: Pair<String, Any?>, msg: String? = null, block: () -> Unit) {
        try {
            block()
        } catch (e: AssumptionViolatedException) {
            throw e
        } catch (e: Throwable) {
            val about =
                (if (msg == null) "" else "[$msg] ") +
                    "(" +
                    params.joinToString(", ") { "${it.first}=${repr(it.second)}" } +
                    ")"
            failures.add(AssertionError("subTest $about: ${e.message}", e))
        }
    }

    fun subTest(msg: String, block: () -> Unit) =
        subTest(*emptyArray<Pair<String, Any?>>(), msg = msg, block = block)

    private fun check(ok: Boolean, msg: Any?, words: () -> String) {
        if (!ok) throw AssertionError(words() + if (msg == null) "" else " : $msg")
    }

    fun assertEqual(first: Any?, second: Any?, msg: Any? = null) =
        check(eq(first, second), msg) { "${repr(first)} != ${repr(second)}" }

    fun assertNotEqual(first: Any?, second: Any?, msg: Any? = null) =
        check(!eq(first, second), msg) { "${repr(first)} == ${repr(second)}" }

    fun assertTrue(expr: Any?, msg: Any? = null) {
        check(truthy(expr), msg) { "${repr(expr)} is not true" }
    }

    fun assertFalse(expr: Any?, msg: Any? = null) =
        check(!truthy(expr), msg) { "${repr(expr)} is not false" }

    private fun within(member: Any?, container: Any?): Boolean =
        when (container) {
            is String -> container.contains(member as String)
            is base.email.message.Message -> (member as String) in container
            is Map<*, *> -> container.keys.any { eq(it, member) }
            is Iterable<*> -> container.any { eq(it, member) }
            is Sequence<*> -> container.any { eq(it, member) }
            is Array<*> -> container.any { eq(it, member) }
            is Pair<*, *>,
            is Triple<*, *, *> -> items(container).any { eq(it, member) }
            is ByteArray ->
                if (member is ByteArray)
                    (0..container.size - member.size).any { at ->
                        member.indices.all { container[at + it] == member[it] }
                    }
                else container.any { eq(it.toInt() and 255, member) }
            else ->
                throw base.TypeError(
                    "argument of type '${container?.javaClass?.simpleName}' is not a container"
                )
        }

    fun assertIn(member: Any?, container: Any?, msg: Any? = null) =
        check(within(member, container), msg) { "${repr(member)} not found in ${repr(container)}" }

    fun assertNotIn(member: Any?, container: Any?, msg: Any? = null) =
        check(!within(member, container), msg) {
            "${repr(member)} unexpectedly found in ${repr(container)}"
        }

    /**
     * One and the same: for `True`, `False` and `None`, which Kotlin may hold in boxes of their
     * own, by value.
     */
    private fun same(a: Any?, b: Any?) = a === b || a is Boolean && b is Boolean && a == b

    fun assertIs(first: Any?, second: Any?, msg: Any? = null) =
        check(same(first, second), msg) { "${repr(first)} is not ${repr(second)}" }

    fun assertIsNot(first: Any?, second: Any?, msg: Any? = null) =
        check(!same(first, second), msg) { "unexpectedly identical: ${repr(first)}" }

    fun assertIsNone(x: Any?, msg: Any? = null) = check(x == null, msg) { "${repr(x)} is not None" }

    fun assertIsNotNone(x: Any?, msg: Any? = null) {
        contract { returns() implies (x != null) }
        check(x != null, msg) { "unexpectedly None" }
    }

    inline fun <reified T> assertIsInstance(x: Any?, msg: Any? = null) {
        contract { returns() implies (x is T) }
        if (x !is T)
            fail(
                "${repr(x)} is not an instance of ${T::class.simpleName}" +
                    if (msg == null) "" else " : $msg"
            )
    }

    private fun order(a: Any?, b: Any?): Int {
        if (a is Number && b is Number)
            return if (a is Double || b is Double) a.toDouble().compareTo(b.toDouble())
            else a.toLong().compareTo(b.toLong())
        val x = tuple(a)
        val y = tuple(b)
        if (x != null && y != null) {
            for (i in 0 until minOf(x.size, y.size)) if (!eq(x[i], y[i])) return order(x[i], y[i])
            return x.size.compareTo(y.size)
        }
        @Suppress("UNCHECKED_CAST")
        if (a is Comparable<*> && b != null) return (a as Comparable<Any>).compareTo(b)
        throw base.TypeError("'<' not supported between ${repr(a)} and ${repr(b)}")
    }

    private fun tuple(x: Any?): List<Any?>? =
        when (x) {
            is List<*> -> x
            is Pair<*, *> -> listOf(x.first, x.second)
            is Triple<*, *, *> -> listOf(x.first, x.second, x.third)
            else -> null
        }

    /** `a <= b` between sets is "all of a is in b". */
    private fun within(a: Set<*>, b: Set<*>) = a.all { x -> b.any { eq(it, x) } }

    fun assertLess(a: Any?, b: Any?, msg: Any? = null) =
        check(if (a is Set<*> && b is Set<*>) within(a, b) && a.size < b.size else order(a, b) < 0, msg) { "${repr(a)} not less than ${repr(b)}" }

    fun assertLessEqual(a: Any?, b: Any?, msg: Any? = null) =
        check(if (a is Set<*> && b is Set<*>) within(a, b) else order(a, b) <= 0, msg) { "${repr(a)} not less than or equal to ${repr(b)}" }

    fun assertGreater(a: Any?, b: Any?, msg: Any? = null) =
        check(if (a is Set<*> && b is Set<*>) within(b, a) && a.size > b.size else order(a, b) > 0, msg) { "${repr(a)} not greater than ${repr(b)}" }

    fun assertGreaterEqual(a: Any?, b: Any?, msg: Any? = null) =
        check(if (a is Set<*> && b is Set<*>) within(b, a) else order(a, b) >= 0, msg) { "${repr(a)} not greater than or equal to ${repr(b)}" }

    /** Seven places after the point, or `places`, or no further apart than `delta`. */
    fun assertAlmostEqual(
        first: Number,
        second: Number,
        places: Int? = null,
        msg: Any? = null,
        delta: Number? = null,
    ) {
        if (places != null && delta != null)
            throw base.TypeError("specify delta or places not both")
        if (eq(first, second)) return
        val apart = kotlin.math.abs(first.toDouble() - second.toDouble())
        if (delta != null)
            check(apart <= delta.toDouble(), msg) {
                "${repr(first)} != ${repr(second)} within ${repr(delta)} delta (${repr(apart)} difference)"
            }
        else {
            val n = places ?: 7
            check(
                java.math
                    .BigDecimal(apart)
                    .setScale(n, java.math.RoundingMode.HALF_EVEN)
                    .signum() == 0,
                msg,
            ) {
                "${repr(first)} != ${repr(second)} within $n places (${repr(apart)} difference)"
            }
        }
    }

    /** The error of that kind which the block raises; one of another kind goes on. */
    inline fun <reified E : Throwable> assertRaises(msg: Any? = null, block: () -> Unit): E {
        try {
            block()
        } catch (e: Throwable) {
            if (e is E) return e
            throw e
        }
        fail("${E::class.simpleName} not raised" + if (msg == null) "" else " : $msg")
    }

    inline fun <reified E : Throwable> assertRaisesRegex(
        pattern: String,
        msg: Any? = null,
        block: () -> Unit,
    ): E {
        val error = assertRaises<E>(msg, block)
        matches(pattern, error, msg)
        return error
    }

    fun matches(pattern: String, error: Throwable, msg: Any?) =
        check(re.search(pattern, base.s(error)) != null, msg) {
            "\"$pattern\" does not match \"${base.s(error)}\""
        }

    fun assertRegex(text: String, pattern: String, msg: Any? = null) =
        check(re.search(pattern, text) != null, msg) {
            "Regex didn't match: ${repr(pattern)} not found in ${repr(text)}"
        }

    fun assertNotRegex(text: String, pattern: String, msg: Any? = null) =
        check(re.search(pattern, text) == null, msg) {
            "Regex matched: ${repr(pattern)} found in ${repr(text)}"
        }

    /**
     * What is logged at `level` or above stays here instead of going where it would; the test fails
     * when nothing is.
     */
    fun <T> assertLogs(logger: Any? = null, level: Any = "INFO", block: (Watcher) -> T): T {
        val log = logger as? logging.Logger ?: logging.getLogger(logger as String?)
        val wanted = logging.levelOf(level)
        val watcher = Watcher()
        val handler =
            object : logging.Handler(wanted) {
                override fun emit(record: logging.LogRecord) {
                    watcher.records.add(record)
                    watcher.output.add("${record.levelname}:${record.name}:${record.getMessage()}")
                }
            }
        val handlers = log.handlers
        val was = Triple(log.level, log.propagate, handlers)
        log.handlers = mutableListOf(handler)
        log.level = wanted
        log.propagate = false
        val out =
            try {
                block(watcher)
            } finally {
                log.level = was.first
                log.propagate = was.second
                log.handlers = was.third
            }
        if (watcher.records.isEmpty())
            fail(
                "no logs of level ${logging.getLevelName(wanted)} or higher triggered on ${log.name}"
            )
        return out
    }

    companion object {
        private val classCleanups = mutableListOf<() -> Unit>()

        fun addClassCleanup(block: () -> Unit) {
            classCleanups.add(block)
        }

        @ClassRule
        @JvmField
        val once: ExternalResource =
            object : ExternalResource() {
                override fun after() {
                    while (classCleanups.isNotEmpty()) classCleanups
                        .removeAt(classCleanups.lastIndex)
                        .invoke()
                }
            }
    }
}
