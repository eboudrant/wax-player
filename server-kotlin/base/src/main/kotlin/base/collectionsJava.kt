/** What `collections` and the other parts need of Java: a lock, and a map that holds no key. */
package base

/** One at a time, and the same thread may come in again. */
internal class Guard {
    private val lock = java.util.concurrent.locks.ReentrantLock()

    fun <T> hold(work: () -> T): T {
        lock.lock()
        try {
            return work()
        } finally {
            lock.unlock()
        }
    }
}

/** What belongs to a key goes once nobody else has the key. */
internal fun <K : Any, V> weakMap(): MutableMap<K, V> = java.util.WeakHashMap()
