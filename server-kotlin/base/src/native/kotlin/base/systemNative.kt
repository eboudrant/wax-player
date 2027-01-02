/** What `sys`, `signal`, `atexit` and `resource` need of the system. */
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package base

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.ref.createCleaner
import kotlin.native.runtime.GC
import kotlinx.cinterop.*
import system.*

/** "darwin" or "linux". */
internal val systemName: String = if (s_mac() == 1) "darwin" else "linux"

/** As Python does when it begins: who writes to one that is gone gets an error, and is not ended. */
@Suppress("unused", "DEPRECATION")
@OptIn(ExperimentalStdlibApi::class)
@EagerInitialization
private val noBrokenPipes = s_signal(13, 1, -1)

/** Onto what the program says (1) or what goes wrong (2), at once. */
internal fun put(fd: Int, b: ByteArray) {
    var gone = 0
    while (gone < b.size) {
        val n = b.usePinned { s_write(fd, it.addressOf(gone), (b.size - gone).toLong()) }
        if (n < 0) throw socket.trouble((-n).toInt(), wordsOf((-n).toInt()))
        gone += n.toInt()
    }
}

/** The program that runs this, and all the words it was started with, itself the first. When another one unpacked it and gave it its place, it has no
 * file to be started from again: WAX_STARTER then says what was started (a program, and its own words, a line each), and that comes in its place. */
internal fun programWords(): List<String> {
    val b = ByteArray(1 shl 20)
    val n = told(b.seen { s_asked(it, b.size.toLong()) }).toInt()
    val words = fs.fsdecode(b.copyOf(n)).removeSuffix("\u0000").split('\u0000')
    val starter = os.environ["WAX_STARTER"]?.ifEmpty { null }?.split('\n')
    return (starter ?: listOf(os.path.normpath(written { to, size -> s_program(to, size) }))) + words.drop(1)
}

private val last = SharedList<() -> Unit>()

internal fun leave(code: Int): Nothing {
    for (work in last.copy()) {
        try {
            work()
        } catch (e: Throwable) {
            traceback.lastWords(e)
        }
    }
    s_leave(code)
    throw Error() // never
}

/** Once the program ends by itself. Not when a signal ends it that has no handler: so it is in Python too. */
internal fun atEnd(work: () -> Unit) {
    last.add(work)
}

private val tidying = AtomicInt(0)

/** Two rounds of the collector: what the first one frees goes back to the system when the second one begins. */
internal fun tidySoon() {
    if (tidying.exchange(1) != 0) return
    try {
        startThread("tidies up", true) {
            sysclock.sleep(1_000_000_000)
            tidying.store(0) // who asks from here on means something that came later
            GC.collect()
            GC.schedule()
        }
    } catch (e: NoThread) { // no thread to be had: then by itself, later
        tidying.store(0)
    }
}

private object Signals {
    val acts = SharedMap<Int, () -> Unit>()
    private val ends = twoOf { s_pipe(it) }
    val number get() = ends.second

    init {
        startThread("signals", true) {
            val b = ByteArray(1)
            while (told(b.seen { s_read(ends.first, it, 1) }) == 1L) acts[b[0].toInt()]?.invoke()
        }
    }
}

/** What happens when this signal comes: `act`, on a thread beside the others, or nothing (`ignore`), or what the system does. */
internal fun onSignal(number: Int, ignore: Boolean, act: (() -> Unit)?) {
    if (number !in 1..64) throw ValueError("signal number out of range")
    if (act != null) Signals.acts[number] = act
    told(s_signal(number, if (act != null) 2 else if (ignore) 1 else 0, if (act != null) Signals.number else -1))
}

/** How many files and connections may be open now, and how many at most. Null: no end. */
internal fun openFiles(): Pair<Long?, Long?> =
    memScoped {
        val (now, most) = alloc<LongVar>() to alloc<LongVar>()
        told(s_limit(now.ptr, most.ptr))
        now.value.takeIf { it >= 0 } to most.value.takeIf { it >= 0 }
    }

internal fun setOpenFiles(now: Long, most: Long) {
    when (val n = -s_set_limit(now, most).toInt()) {
        0 -> {}
        22 -> throw ValueError("current limit exceeds maximum limit")
        1 -> throw ValueError("not allowed to raise maximum limit")
        else -> throw OSError(n, wordsOf(n))
    }
}

/** Takes a file for this program alone. Null: another one has it. What it gives is to be kept: gone, the file is free again. */
internal fun lockFile(path: String, wait: Boolean): AutoCloseable? {
    val n = told(cText(path).seen { s_open(it, 2, 0) }, path).toInt()
    val said = s_flock(n, if (wait) 1 else 0)
    if (said < 0) s_close(n)
    if (s_later(said) == 1) return null
    told(said)
    return AutoCloseable { s_close(n) }
}

/** Does `work` some time after nobody has any more what this gives: who it is about keeps it. `work` may not hold that one itself. */
internal fun whenDropped(what: Any, work: () -> Unit): Any = createCleaner(work) { it() }
