/** Runs base's tests where there is no JUnit and no Java. Put beside them by `cases.py`; no part of `base`. */
package testing

import base.*
import kotlin.reflect.KClass

annotation class Test

annotation class Before

annotation class After

annotation class BeforeClass

annotation class AfterClass

annotation class JvmStatic

class Cases(
    val name: String, val made: () -> Any, val before: () -> Unit, val after: () -> Unit, val each: (Any) -> Unit, val then: (Any) -> Unit,
    val tests: List<Pair<String, (Any) -> Unit>>,
)

class Skipped : Exception()

/** The function that stands at this place in the source. */
fun written(at: traceback.FrameSummary): String =
    PLACES[at.filename]?.split(' ')?.lastOrNull { it.substringBefore(':').toInt() <= at.lineno }?.substringAfter(':') ?: at.name

/** `tests.kexe [-k word] [class...]`; each class should have a program of its own, as what one remembers must not reach the next. */
fun main(words: Array<String>) {
    if (words.firstOrNull() == "-cp") return ThreadingProgram.main(words.drop(3).toTypedArray())
    if (words.firstOrNull() == "-l") return ALL.forEach { println(it.name) }
    val word = if (words.firstOrNull() == "-k") words[1] else ""
    val names = if (word.isEmpty()) words.toList() else words.drop(2)
    var bad = 0
    for (c in ALL.filter { names.isEmpty() || it.name in names }) {
        val (good, began) = mutableListOf<String>() to time.monotonic()
        val wrong = mutableListOf<String>()
        try {
            c.before()
            for ((name, test) in c.tests.filter { word in it.first }) {
                try {
                    val x = c.made()
                    c.each(x)
                    try {
                        test(x)
                    } finally {
                        c.then(x)
                    }
                    good.add(name)
                } catch (e: Throwable) {
                    wrong.add(name)
                    println("  FAIL ${c.name}.$name: ${traceback.typeName(e)}: ${e.message?.take(1500)}\n" + (if (e is AssertionError && word.isEmpty()) "" else e.stackTraceToString().lines().take(30).joinToString("\n")))
                }
            }
            c.after()
        } catch (e: Skipped) {
            println("  skipped ${c.name}")
        }
        bad += wrong.size
        println("${if (wrong.isEmpty()) "ok  " else "FAIL"} ${c.name}: ${good.size} good, ${wrong.size} wrong, ${f(time.monotonic() - began, ".2f")} s")
    }
    sys.main { sys.exit(if (bad > 0) 1 else 0) }
}

// ── what the tests use of JUnit ──

private fun shown(x: Any?): String = if (x is ByteArray) repr(x) else "<$x>" + (if (x == null) "" else " (${x::class.simpleName})")

private fun no(message: String?, a: Any?, b: Any?): Nothing = throw AssertionError((if (message == null) "" else "$message ") + "expected: ${shown(a)} but was: ${shown(b)}")

fun assertEquals(a: Any?, b: Any?) = if (a != b) no(null, a, b) else Unit

fun assertEquals(a: Long, b: Long) = if (a != b) no(null, a, b) else Unit

fun assertEquals(a: Double, b: Double, by: Double) = if (!(kotlin.math.abs(a - b) <= by) && a != b) no(null, a, b) else Unit

fun assertEquals(message: String, a: Any?, b: Any?) = if (a != b) no(message, a, b) else Unit

fun assertEquals(message: String, a: Long, b: Long) = if (a != b) no(message, a, b) else Unit

fun assertNotEquals(a: Any?, b: Any?) = if (a == b) throw AssertionError("both are ${shown(a)}") else Unit

fun assertArrayEquals(a: ByteArray, b: ByteArray) = if (!a.contentEquals(b)) no(null, a, b) else Unit

fun assertArrayEquals(message: String, a: ByteArray, b: ByteArray) = if (!a.contentEquals(b)) no(message, a, b) else Unit

fun assertTrue(x: Boolean) = if (!x) throw AssertionError("it is false") else Unit

fun assertTrue(message: String, x: Boolean) = if (!x) throw AssertionError(message) else Unit

fun assertFalse(x: Boolean) = assertTrue(!x)

fun assertFalse(message: String, x: Boolean) = assertTrue(message, !x)

fun assertNull(x: Any?) = if (x != null) no(null, null, x) else Unit

fun assertNull(message: String, x: Any?) = if (x != null) no(message, null, x) else Unit

fun assertSame(a: Any?, b: Any?) = if (a !== b) no(null, a, b) else Unit

fun assertSame(message: String, a: Any?, b: Any?) = if (a !== b) no(message, a, b) else Unit

fun assumeTrue(x: Boolean) = if (!x) throw Skipped() else Unit

fun <T : Throwable> assertThrows(kind: KClass<T>, work: () -> Any?): T = assertThrows("", kind, work)

@Suppress("UNCHECKED_CAST")
fun <T : Throwable> assertThrows(message: String, kind: KClass<T>, work: () -> Any?): T {
    try {
        work()
    } catch (e: Throwable) {
        if (kind.isInstance(e)) return e as T
        throw AssertionError("$message expected ${kind.simpleName}, but it was ${e::class.simpleName}: ${e.message}", e)
    }
    throw AssertionError("$message expected ${kind.simpleName}, but nothing was thrown")
}

// ── and of Java ──

val <T : Any> KClass<T>.java: KClass<T> get() = this

object Charsets {
    val ISO_8859_1 = "latin-1"
    val UTF_16 = "utf-16-be"
}

fun String.toByteArray(way: String = "utf-8"): ByteArray = (if (way == Charsets.UTF_16) byteArrayOf(-2, -1) else ByteArray(0)) + encode(way)

fun String(x: ByteArray, way: String): String = x.decode(way)

object System {
    fun gc() = kotlin.native.runtime.GC.collect()

    fun getProperty(name: String): String = if (name == "os.name") (if (sys.platform == "darwin") "Mac" else "Linux") else ""
}

private val one = threading.RLock()

fun <T> synchronized(on: Any, work: () -> T): T = one.hold { work() }

/** A thread with a stack of its own size: here every one has the same. */
class Thread(group: Any?, private val work: () -> Unit, name: String, size: Long) {
    private val it = threading.Thread(target = { work() }, name = name)

    fun start() = it.start()

    fun join() = it.join()
}

class JavaFile(val path: String) {
    constructor(folder: JavaFile, name: String) : this(folder.path + "/" + name)

    override fun toString() = path

    fun toFile() = this

    fun deleteOnExit() {
        atexit.register { deleteRecursively() }
    }

    fun deleteRecursively() = shutil.rmtree(path, ignoreErrors = true)

    fun exists() = Path(path).exists()

    fun delete() = Path(path).unlink(missingOk = true)

    fun readText() = Path(path).readText()

    fun writeText(x: String) = Path(path).writeText(x)
}

object Files {
    fun createTempDirectory(name: String) = JavaFile(tempfile.mkdtemp(prefix = name))

    fun createTempFile(name: String, end: String): JavaFile = tempfile.mkstemp(prefix = name, suffix = end).let { (n, at) -> os.close(n); JavaFile(at) }
}

class ByteArrayOutputStream {
    private val all = io.BytesIO()

    fun write(x: ByteArray) = all.write(x)

    fun toByteArray() = all.getvalue()
}

class ConcurrentLinkedQueue<T>(private val all: SharedList<T> = sharedList()) : MutableList<T> by all

class ProcessBuilder(vararg val words: String) {
    private lateinit var p: subprocess.CompletedProcess
    val inputStream get() = this

    fun redirectErrorStream(x: Boolean) = this

    fun start() = also { p = subprocess.run(words.toList(), captureOutput = true) }

    fun readBytes() = p.stdout + p.stderr

    fun waitFor() = p.returncode
}
