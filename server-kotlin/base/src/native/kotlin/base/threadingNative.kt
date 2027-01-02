/** What `threading` needs of the system. */
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package base

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.ref.createCleaner
import kotlinx.cinterop.*
import system.*

/** One thread at a time is inside, and can wait there until another one changed something. */
internal class Gate {
    private val gate = s_gate_new() ?: throw RuntimeError("no memory for a lock")

    @Suppress("unused")
    private val cleaner = createCleaner(gate) { s_gate_free(it) }

    fun enter() = s_gate_enter(gate)

    fun leave() = s_gate_leave(gate)

    /** Others come in meanwhile. Ends when told, after `nanos` (below 0: never), when [wakeMain] is called, and now and then for no reason. */
    fun await(nanos: Long) {
        if (nanos == 0L) return
        if (!onMainThread()) return s_gate_wait(gate, nanos)
        Main.waitsAt = this
        // from here on who wakes the main thread comes in through the gate, which opens only once it waits
        if (!Main.call.taken()) s_gate_wait(gate, nanos)
        Main.waitsAt = null
        Main.call.taken()
    }

    fun tellOne() = s_gate_one(gate)

    fun tellAll() = s_gate_all(gate)
}

/** Ends a wait for files and connections: a pipe that is waited for with them. Called once it stays so, until it is taken. */
internal class Call {
    private val called = AtomicInt(0)
    private val ends = twoOf { s_pipe(it) }
    val number: Int get() = ends.first

    fun call() {
        if (called.exchange(1) == 0) told(byteArrayOf(1).seen { s_write(ends.second, it, 1) })
    }

    fun taken(): Boolean {
        if (called.load() == 0) return false
        told(ByteArray(1).seen { s_read(ends.first, it, 1) })
        called.store(0)
        return true
    }
}

private object Main {
    val call = Call()

    @Volatile
    var waitsAt: Gate? = null
}

/** The main thread's own, null on every other one. */
internal fun callOfMain(): Call? = if (onMainThread()) Main.call else null

/** On the main thread: waits for something to read, and looks what came when a signal did. The others just read. */
internal fun untilReadable(number: Int) {
    val call = callOfMain() ?: return
    while (true) {
        val got = look(intArrayOf(number, call.number), intArrayOf(1, 1), -1)
        if (got[1] != 0 && call.taken()) signal.raised()
        if (got[0] != 0) return
    }
}

/** What is there of the files `numbers`, as `s_poll` has it. */
internal fun look(numbers: IntArray, want: IntArray, nanos: Long): IntArray {
    within(want.size, 0, numbers.size)
    val got = IntArray(numbers.size)
    numbers.usePinned { a -> want.usePinned { b -> got.usePinned { c -> told(s_poll(a.addressOf(0), b.addressOf(0), c.addressOf(0), numbers.size, nanos)) } } }
    return got
}

private val owns = AtomicInt(0)

@ThreadLocal
private val mine = HashMap<Int, Any>()

/** A value for each thread, null where none was put. */
internal class Own<T : Any> {
    private val number = owns.incrementAndFetch()

    @Suppress("UNCHECKED_CAST")
    var value: T?
        get() = mine[number] as T?
        set(x) {
            if (x == null) mine.remove(number) else mine[number] = x
        }
}

private val STACK = 16L shl 20

private class Work(val name: String, val work: () -> Unit)

/**
 * An ended thread leaves its pages behind, one for every size of thing it made, and the collector's schedule does not count them: 3,300 questions, each with a
 * thread of its own, were 900 MB. So a round is asked for after so many ended threads.
 */
private const val COLLECT_AFTER = 32

private val ended = AtomicInt(0)

/** Who ends with the number that is waited for asks, and does not wait for it: so it is one thread only. */
private fun threadEnded() {
    if (ended.incrementAndFetch().mod(COLLECT_AFTER) == 0) kotlin.native.runtime.GC.schedule()
}

private fun live(given: COpaquePointer?): COpaquePointer? {
    val ref = given!!.asStableRef<Work>()
    val it = ref.get()
    ref.dispose()
    try {
        cText(it.name.replace("\u0000", "")).seen { s_thread_name(it) }
        it.work()
    } catch (e: Throwable) {
        // nothing that Kotlin throws may go through C: it would end the program
        try {
            traceback.lastWords(e)
        } catch (_: Throwable) {
            // there is nowhere to tell it
        }
    }
    threadEnded()
    return null
}

/** RuntimeError when the system gives no thread. */
internal fun startThread(name: String, daemon: Boolean, work: () -> Unit) {
    val ref = StableRef.create(Work(name, work))
    if (s_thread(staticCFunction(::live), ref.asCPointer(), STACK) != 0) {
        ref.dispose()
        throw NoThread()
    }
}

private val numbers = AtomicLong(1)

@ThreadLocal
private var number = 0L

/** The thread the program began on is 1. */
internal fun threadId(): Long {
    if (number == 0L) number = if (s_on_main() == 1) 1 else numbers.incrementAndFetch()
    return number
}

internal fun onMainThread(): Boolean = threadId() == 1L

/** Ends a wait of the main thread, or its next one. */
internal fun wakeMain() {
    Main.call.call()
    Main.waitsAt?.let { gate ->
        gate.enter()
        gate.tellAll()
        gate.leave()
    }
}
