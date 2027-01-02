/** What `collections` and the other parts need of the system: a lock. */
package base

import kotlin.native.ref.WeakReference
import kotlin.native.ref.createCleaner
import system.*

/** One at a time, and the same thread may come in again. */
internal class Guard {
    @PublishedApi internal val lock = s_gate_new() ?: throw RuntimeError("no memory for a lock")

    @Suppress("unused")
    private val cleaner = createCleaner(lock) { s_gate_free(it) }

    inline fun <T> hold(work: () -> T): T {
        s_gate_enter(lock)
        try {
            return work()
        } finally {
            s_gate_leave(lock)
        }
    }
}

/** A dict that keeps none of its keys alive: who nobody else has any more is gone from it. */
internal fun <K : Any, V> weakMap(): MutableMap<K, V> =
    object : AbstractMutableMap<K, V>() {
        private val guard = Guard()
        private val all = mutableListOf<Pair<WeakReference<K>, V>>()

        private fun those(): List<Pair<K, V>> = all.mapNotNull { (k, v) -> k.value?.let { it to v } }

        override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = guard.hold { those().toMap(LinkedHashMap()).entries }

        override fun get(key: K): V? = guard.hold { those().firstOrNull { it.first == key }?.second }

        override fun containsKey(key: K): Boolean = guard.hold { those().any { it.first == key } }

        override fun put(key: K, value: V): V? =
            guard.hold {
                val before = get(key)
                all.removeAll { it.first.value.let { k -> k == null || k == key } }
                all.add(WeakReference(key) to value)
                before
            }

        override fun remove(key: K): V? = guard.hold { get(key).also { all.removeAll { it.first.value == key } } }
    }
