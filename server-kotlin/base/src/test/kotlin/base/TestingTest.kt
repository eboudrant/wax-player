package base

import org.junit.Assert.assertEquals
import org.junit.Test
import testing.Call
import testing.Mock
import testing.TestCase
import testing.call
import testing.mock
import testing.original
import testing.patch
import testing.patchDict
import testing.patchMultiple
import testing.patchStopall
import testing.patcher
import testing.redirectStdout

object shop {
    var LIMIT = 10
    var bytes = 5L
    val fixed = 1
    val worked: Int
        get() = LIMIT + 1

    var hook: (String) -> Int = { it.length }

    fun price(name: String, count: Int = 1, extra: Int = 0): Int = name.length * count + extra

    fun total() = price("ab") + price("abc", 2)

    fun ready(): Boolean = false

    fun ratio(): Double = 0.5

    fun note(text: String) {
        throw AssertionError("not replaced: $text")
    }

    fun words(vararg w: String, sep: String = " ") = w.joinToString(sep)

    fun down(n: Int): Int = if (n == 0) 0 else 1 + down(n - 1)
}

open class Elder {
    open fun hello(who: String) = "hello $who"
}

class Kid : Elder() {
    var seen = 0

    fun count() = ++seen

    fun greet() = hello("you")
}

class TestingTest : TestCase() {
    private val done = mutableListOf<String>()

    @Test
    fun replacesAFunctionOfAnObjectAndGivesItBack() {
        patch(shop, "price", returnValue = 7) { m ->
            assertEqual(14, shop.total())
            assertEqual(listOf(call("ab"), call("abc", 2)), m.callArgsList)
            assertEqual("[call('ab'), call('abc', 2)]", repr(m.mockCalls))
            assertEqual(2, m.callCount)
            assertTrue(m.called)
            m.assertCalledWith("abc", 2)
            assertEqual("abc", m.callArgs.kwargs["name"])
        }
        assertEqual(8, shop.total())
        patch(shop, "price", { name: String, _: Int, _: Int -> name.length }) {
            assertEqual(5, shop.total())
        }
        patch(shop, "price", { -> 1 }) { assertEqual(2, shop.total()) }
        patch(shop, "ready", returnValue = true) { assertTrue(shop.ready()) }
        patch(shop, "ratio", returnValue = 2) { assertEqual(2.0, shop.ratio()) }
        patch(shop, "note") { m ->
            shop.note("quiet")
            m.assertCalledOnceWith("quiet")
        }
        assertRaises<AssertionError> { shop.note("loud") }
        assertRaises<TypeError> { patch(shop, "price", returnValue = "x") { shop.price("a") } }
        assertRaises<TypeError> { patch(shop, "price", 5) {} }
    }

    @Test
    fun takesNamesOfArgumentsAndSpreadsWhatWasGathered() {
        patch(shop, "price") { m ->
            m.returnValue = 0
            shop.price("a", extra = 3)
            assertEquals(Call(listOf("a"), mapOf("extra" to 3)), m.callArgs)
        }
        patch(shop, "words", returnValue = "") { m ->
            shop.words("a", "b")
            shop.words("c", sep = "-")
            assertEquals(listOf(call("a", "b"), call("c", kwargs = mapOf("sep" to "-"))), m.calls)
        }
        patch(builtins, "print") { m ->
            print("one", 2)
            m.assertCalledOnceWith("one", 2)
        }
    }

    @Test
    fun raisesAndGivesOneByOne() {
        patch(shop, "price", sideEffect = OSError("no")) {
            assertRaisesRegex<OSError>("no") { shop.price("a") }
        }
        patch(shop, "price", sideEffect = listOf(1, ValueError("two"), 3)) { m ->
            assertEqual(1, shop.price("a"))
            assertRaises<ValueError> { shop.price("a") }
            assertEqual(3, shop.price("a"))
            assertRaises<NoSuchElementException> { shop.price("a") }
            assertEqual(4, m.callCount)
        }
        patch(
            shop,
            "price",
            returnValue = 9,
            sideEffect = { name: String -> if (name == "a") mock.DEFAULT else 2 },
        ) {
            assertEqual(9, shop.price("a"))
            assertEqual(2, shop.price("b"))
        }
    }

    @Test
    fun wrapsAndKeepsTheOriginal() {
        patch(shop, "price", wraps = original(shop, "price")) { m ->
            assertEqual(8, shop.total())
            assertEqual(2, m.callCount)
        }
        val real = original(shop, "price")
        patch(
            shop,
            "price",
            { name: String, count: Int, extra: Int -> 100 + real.invoke(name, count, extra) as Int },
        ) {
            assertEqual(102, shop.price("ab"))
            assertEqual(2, real.invoke("ab"))
            val inner = original(shop, "price")
            patch(
                shop,
                "price",
                { name: String, _: Int, _: Int -> 1000 + inner.invoke(name) as Int },
            ) {
                assertEqual(1102, shop.price("ab"))
            }
            assertEqual(102, shop.price("ab"))
        }
        val down = original(shop, "down")
        patch(shop, "down", { n: Int -> if (n == 2) 50 else down.invoke(n) }) {
            assertEqual(52, shop.down(4))
        }
    }

    @Test
    fun replacesMethodsOfOneInstanceOrOfAll() {
        val one = Kid()
        val two = Kid()
        patch(one, "count", returnValue = 40) {
            assertEqual(40, one.count())
            assertEqual(1, two.count())
        }
        patch(Kid::class, "count", { self: Kid -> self.seen + 100 }) {
            assertEqual(100, one.count())
            assertEqual(101, two.count())
        }
        patch(Kid::class, "count", returnValue = 3) { m ->
            assertEqual(3, two.count())
            m.assertCalledOnceWith()
        }
        patch(Kid::class, "hello", { _: Kid, who: String -> "bye $who" }) {
            assertEqual("bye you", one.greet())
            assertEqual("hello me", Elder().hello("me"))
        }
        patch(Elder::class, "hello", returnValue = "all") { assertEqual("all", one.greet()) }
        assertEqual("hello you", one.greet())
    }

    @Test
    fun replacesValuesAndPutsThemBack() {
        patch(shop, "LIMIT", 3) {
            assertEqual(3, shop.LIMIT)
            assertEqual(4, shop.worked)
        }
        assertEqual(10, shop.LIMIT)
        patch(shop, "bytes", 7) { assertEqual(7L, shop.bytes) }
        patch(shop, "worked", 99) { assertEqual(99, shop.worked) }
        assertEqual(11, shop.worked)
        patch(shop, "hook", { _: String -> 1 }) { assertEqual(1, shop.hook("abc")) }
        patch(shop, "hook", returnValue = 5) { m ->
            assertEqual(5, shop.hook("abc"))
            m.assertCalledOnceWith("abc")
        }
        assertEqual(3, shop.hook("abc"))
        assertRaisesRegex<TypeError>("make it a var") { patch(shop, "fixed", 2) {} }
        assertRaisesRegex<NoSuchElementException>("no function or property 'nothing'") {
            patch(shop, "nothing", 2) {}
        }
        val one = Kid()
        patch(one, "seen", 5) { assertEqual(6, one.count()) }
        assertEqual(0, one.seen)
    }

    @Test
    fun startsStopsAndPatchesSeveral() {
        val p = patcher(shop, "ready", returnValue = true)
        p.start()
        assertTrue(shop.ready())
        p.stop()
        assertFalse(shop.ready())
        patcher(shop, "LIMIT", 1).start()
        patcher(shop, "ready", { true }).start()
        patchStopall()
        assertEqual(10, shop.LIMIT)
        assertFalse(shop.ready())
        patchMultiple(shop, "LIMIT" to 2, "ready" to mock.DEFAULT) { made ->
            assertEqual(2, shop.LIMIT)
            shop.ready()
            made.getValue("ready").assertCalledOnce()
        }
        val map = mutableMapOf("a" to "1")
        patchDict(map, mapOf("b" to "2")) { assertEqual(dictOf("a" to "1", "b" to "2"), map) }
        patchDict(map, mapOf("c" to "3"), clear = true) { assertEqual(dictOf("c" to "3"), map) }
        assertEqual(dictOf("a" to "1"), map)
        val out = io.StringIO()
        redirectStdout(out) { print("hi") }
        assertEqual("hi\n", out.getvalue())
    }

    @Test
    fun mockByItself() {
        val m = Mock(returnValue = 4, name = "f")
        assertRaisesRegex<AssertionError>("Called 0 times") { m.assertCalledOnce() }
        m.assertNotCalled()
        assertEqual(4, m(1, "a"))
        m.assertCalledOnceWith(1.0, "a")
        assertRaisesRegex<AssertionError>(
            "expected call not found.\nExpected: f\\(2\\)\n  Actual: f\\(1, 'a'\\)"
        ) {
            m.assertCalledWith(2)
        }
        m.resetMock()
        assertFalse(m.called)
    }

    @Test
    fun assertsAsPython() {
        assertEqual(1, 1.0)
        assertEqual(listOf(1, 2), 1 to 2)
        assertIn("b", "abc")
        assertIn(1, mapOf(1L to 2))
        assertNotIn(3, listOf(1, 2))
        assertIsInstance<String>("x" as Any)
        assertIs(null, null)
        assertLess(1, 1.5)
        assertGreater(listOf(1, 3), listOf(1, 2))
        assertAlmostEqual(1.0, 1.00000001)
        assertAlmostEqual(10, 11, delta = 1)
        assertRegex("abc", "b.")
        assertNotRegex("abc", "z")
        assertEquals(
            "1 != 2 : why",
            assertRaises<AssertionError> { assertEqual(1, 2, "why") }.message,
        )
        assertEquals("'a' != 'b'", assertRaises<AssertionError> { assertEqual("a", "b") }.message)
        assertTrue(id().endsWith("TestingTest.assertsAsPython"))
        val log = logging.getLogger("shop.x")
        assertLogs("shop", "WARNING") { said ->
            log.warning("low %d", 3)
            log.info("not kept")
            assertEqual(listOf("WARNING:shop.x:low 3"), said.output)
        }
        assertRaisesRegex<AssertionError>("no logs of level INFO or higher triggered on shop") {
            assertLogs("shop") {}
        }
    }

    override fun tearDown() {
        done.add("down")
    }

    @Test
    fun cleansUpLastFirstAndFailsForASubTest() {
        val inner = Failing()
        val result = org.junit.runner.JUnitCore.runClasses(Failing::class.java)
        assertEqual(listOf("test", "down", "second", "first"), Failing.seen)
        assertEqual(2, result.failureCount)
        assertIn("subTest (n=1)", result.failures[0].message)
        assertIsNotNone(inner)
    }
}

class Failing : TestCase() {
    override fun setUp() {
        seen.clear()
    }

    override fun tearDown() {
        seen.add("down")
    }

    @Test
    fun twoFail() {
        addCleanup { seen.add("first") }
        addCleanup { seen.add("second") }
        for (n in 1..3) subTest("n" to n) { assertTrue(n == 2) }
        seen.add("test")
    }

    companion object {
        val seen = mutableListOf<String>()
    }
}
