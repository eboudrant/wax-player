package testing

import base.sqlite3
import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.manipulation.Filter
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener

/** `setattr(PausePlayTest, name, None)` for each test of the class it builds on: only its own tests run. `@RunWith(OwnTests::class)` */
class OwnTests(type: Class<*>) : InOrder(type) {
    override fun computeTestMethods() = super.computeTestMethods().filter { it.declaringClass == testClass.javaClass }.toMutableList()
}

/** Tests in the order of their names, as Python runs them: some count on it. Every [TestCase] has it. */
open class InOrder(type: Class<*>) : org.junit.runners.BlockJUnit4ClassRunner(type) {
    override fun computeTestMethods(): MutableList<org.junit.runners.model.FrameworkMethod> = super.computeTestMethods().sortedBy { it.name }.toMutableList()
}

/** The first `patch` in a Java takes half a second, which a test that measures time would count as its own: so it is done before. */
private object Before {
    fun nothing() = 0
}

/**
 * Makes every object of the server, as Python makes every module at the import, before any test: what is worked out at the top of one
 * (`SETTINGS_FILE = DATA_DIR / "settings.json"`) must not be worked out while a test has put another folder there.
 */
private fun makeAll() {
    val jar = runCatching { Class.forName("server.MainKt") }.getOrNull()?.protectionDomain?.codeSource?.location ?: return
    val file = java.io.File(jar.toURI())
    val names =
        if (file.isDirectory) file.walk().filter { it.extension == "class" }.map { it.relativeTo(file).path }.toList()
        else java.util.zip.ZipFile(file).use { z -> z.entries().asSequence().map { it.name }.toList() }
    for (n in names.sorted()) if (n.startsWith("server/") && n.endsWith(".class") && '$' !in n) Class.forName(n.removeSuffix(".class").replace('/', '.'))
}

private val CALL = Regex("""at (?:[\w.@]*/)*([\w.$]+)\.([\w$<>]+)\(""")

/**
 * A test looks into the library itself, or gives the connection to a function of the server that takes it, as Python's tests do: in the server who gives it on has
 * the lock. Every other use without the lock is an error, also in a function that a test calls.
 */
private fun isTests(trace: String): Boolean {
    val calls = CALL.findAll(trace).map { it.groupValues[1] to it.groupValues[2] }.toList()
    val test = calls.indexOfFirst { (type, _) -> type.startsWith("test_") || type.startsWith("fake_") }
    if (test < 0) return false // a thread of the server's own
    val (type, name) = calls.take(test).lastOrNull { it.first.startsWith("server.") } ?: return true
    return Class.forName(type).declaredMethods.any { m -> m.name.substringBefore('$') == name.substringBefore('$') && sqlite3.Connection::class.java in m.parameterTypes }
}

/** Runs one class of tests, or those of its tests whose name has a word in it; says at the end how many ran and how many failed. */
fun main(args: Array<String>) {
    val type = Class.forName(args[0])
    val word = args.getOrNull(1) ?: ""
    val none = generateSequence<Class<*>>(type) { it.superclass }.flatMap { it.declaredMethods.asSequence() }.none { it.isAnnotationPresent(org.junit.Test::class.java) }
    if (java.lang.reflect.Modifier.isAbstract(type.modifiers) || none) return println("no tests of its own")
    patch(Before, "nothing", returnValue = 1) { Before.nothing() }
    makeAll()
    sqlite3.checksLock = true
    sqlite3.isTests = ::isTests
    val core = JUnitCore()
    core.addListener(
        object : RunListener() {
            override fun testFailure(failure: Failure) {
                println("FAILED ${failure.description.methodName}: ${failure.exception}")
                failure.exception.printStackTrace(System.out)
            }
        }
    )
    val some =
        object : Filter() {
            override fun shouldRun(d: Description) = d.isSuite || word in (d.methodName ?: "")

            override fun describe() = word
        }
    val r = core.run(if (word.isEmpty() || word in type.simpleName) Request.aClass(type) else Request.aClass(type).filterWith(some))
    // in a thread of the server the error ends the thread, and no test may notice
    val places = sqlite3.withoutLock.toList().distinct()
    for (p in places) println("FAILED $p")
    println("${r.runCount} tests, ${r.failureCount + places.size} failed, ${r.assumptionFailureCount} skipped, ${r.runTime / 1000.0} s")
    System.out.flush()
    // `halt` runs no hook of JaCoCo's, which writes what ran: asked for here, and nothing when its agent is not there
    runCatching {
        val agent = Class.forName("org.jacoco.agent.rt.RT").getMethod("getAgent").invoke(null)
        Class.forName("org.jacoco.agent.rt.IAgent").getMethod("dump", Boolean::class.javaPrimitiveType).invoke(agent, false)
    }
    Runtime.getRuntime().halt(if (r.wasSuccessful() && places.isEmpty()) 0 else 1) // threads that a test left do not hold it up
}
