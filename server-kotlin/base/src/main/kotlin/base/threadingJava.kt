/** What `threading` needs of the system, through Java. */
package base

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** One thread at a time is inside, and can wait there until another one changed something. */
internal class Gate {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    fun enter() = lock.lock()

    fun leave() = lock.unlock()

    /** Others come in meanwhile. Ends when told, after `nanos` (below 0: never), when [wakeMain] is called, and now and then for no reason. */
    fun await(nanos: Long) {
        try {
            if (nanos < 0) changed.await() else changed.await(nanos, TimeUnit.NANOSECONDS)
        } catch (e: InterruptedException) {
            // whoever waits looks what came: `signal.raised`
        }
    }

    fun tellOne() = changed.signal()

    fun tellAll() = changed.signalAll()
}

/** A value for each thread, null where none was put. */
internal class Own<T : Any> {
    private val here = ThreadLocal<T?>()

    var value: T?
        get() = here.get()
        set(x) = if (x == null) here.remove() else here.set(x)
}

/** RuntimeError when the system gives no thread. */
internal fun startThread(name: String, daemon: Boolean, work: () -> Unit) {
    val t = Thread(null, work, name)
    t.isDaemon = daemon
    try {
        t.start()
    } catch (e: OutOfMemoryError) {
        throw NoThread()
    }
}

internal fun threadId(): Long = Thread.currentThread().threadId()

/** The thread the program began on. */
private val main: Thread? = Thread.getAllStackTraces().keys.firstOrNull { it.threadId() == 1L }

internal fun onMainThread(): Boolean = Thread.currentThread().threadId() == 1L

/** Ends a wait of the main thread, or its next one. */
internal fun wakeMain() {
    main?.interrupt()
}
