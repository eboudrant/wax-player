/** Python's `queue`, what is used of it. */
package base

object queue {
    class Empty : Exception("")

    /** One puts in, another one takes out, in the same order. */
    class SimpleQueue<T> {
        private val turn = threading.Condition(threading.Lock())
        private val all = ArrayDeque<T>()

        fun put(item: T) =
            turn.hold {
                all.addLast(item)
                turn.notify()
            }

        /** [Empty] when there is nothing: at once (`block` false), or after `timeout` seconds. */
        fun get(block: Boolean = true, timeout: Number? = null): T {
            if (timeout != null && timeout.toDouble() < 0) throw ValueError("'timeout' must be a non-negative number")
            return turn.hold {
                if (!turn.waitFor({ all.isNotEmpty() }, if (block) timeout else 0)) throw Empty()
                all.removeFirst()
            }
        }

        fun getNowait(): T = get(block = false)

        fun empty(): Boolean = qsize() == 0

        fun qsize(): Int = turn.hold { all.size }
    }
}
