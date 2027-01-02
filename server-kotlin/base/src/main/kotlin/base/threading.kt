/**
 * Python's `threading`, `concurrent.futures`, `contextvars`, `atexit` and `signal`.
 *
 * A time to wait can be any kind of number, in seconds. Java has a `notifyAll()` of its own in every object: [threading.Condition.notifyAll] is
 * written and called the same, and has a parameter that nobody gives.
 */
package base

import kotlin.concurrent.Volatile
import kotlin.reflect.KCallable
import kotlin.time.TimeSource

private val began = TimeSource.Monotonic.markNow()

/** A clock that only goes forward. */
internal fun nanos(): Long = began.elapsedNow().inWholeNanoseconds

/** When a wait of so many seconds ends, by [nanos]. Null: never. */
internal fun ends(seconds: Number?): Long? = seconds?.toDouble()?.let { if (it > 1e9) null else nanos() + (it * 1e9).toLong() }

/** What `with lock:` works on. */
interface Hold {
    /** False: it was not to be had in time. */
    fun acquire(blocking: Boolean = true, timeout: Number? = null): Boolean

    fun release()
}

/** `with lock:`. A `return` inside leaves the function around it. */
@OptIn(kotlin.contracts.ExperimentalContracts::class)
inline fun <T> Hold.hold(block: () -> T): T {
    kotlin.contracts.contract { callsInPlace(block, kotlin.contracts.InvocationKind.EXACTLY_ONCE) }
    acquire()
    try {
        return block()
    } finally {
        release()
    }
}

/** Inside the gate: waits for `ready` until `end` (null: for ever). What a signal's handler threw comes up here. */
private inline fun Gate.until(end: Long?, ready: () -> Boolean): Boolean {
    while (!ready()) {
        val left = if (end == null) -1 else end - nanos()
        if (end != null && left <= 0) return false
        await(left)
        try {
            signal.raised()
        } catch (e: Throwable) {
            tellOne() // it may have been told of something that is now for the next one
            throw e
        }
    }
    return true
}

private inline fun <T> Gate.inside(block: () -> T): T {
    enter()
    try {
        return block()
    } finally {
        leave()
    }
}

private fun call(f: Function<Any?>, args: List<Any?>): Any? =
    when (f) {
        is Function0<*> -> f()
        is Function1<*, *> -> (f as (Any?) -> Any?)(args[0])
        is Function2<*, *, *> -> (f as (Any?, Any?) -> Any?)(args[0], args[1])
        is Function3<*, *, *, *> -> (f as (Any?, Any?, Any?) -> Any?)(args[0], args[1], args[2])
        is Function4<*, *, *, *, *> -> (f as (Any?, Any?, Any?, Any?) -> Any?)(args[0], args[1], args[2], args[3])
        else -> throw TypeError("a function of no more than four arguments")
    }

object threading {
    /** What a [Condition] can be made on. */
    abstract class Locked internal constructor() : Hold {
        internal abstract fun isOwned(): Boolean

        /** Gives it back wholly, however often it was taken: that often [takeBack] takes it again. */
        internal abstract fun letGo(): Int

        internal abstract fun takeBack(times: Int)

        internal fun end(blocking: Boolean, timeout: Number?): Long? {
            val seconds = timeout?.toDouble()
            if (!blocking && seconds != null && seconds != -1.0) throw ValueError("can't specify a timeout for a non-blocking call")
            if (seconds != null && seconds < 0 && seconds != -1.0) throw ValueError("timeout value must be a non-negative number")
            return if (!blocking) nanos() else if (seconds == -1.0) null else ends(seconds)
        }
    }

    /** Taken once, also by the one who has it. Any thread may give it back. */
    class Lock : Locked() {
        private val gate = Gate()
        private var held = false

        override fun acquire(blocking: Boolean, timeout: Number?): Boolean {
            val end = end(blocking, timeout)
            return gate.inside { gate.until(end) { !held }.also { if (it) held = true } }
        }

        override fun release() =
            gate.inside {
                if (!held) throw RuntimeError("release unlocked lock")
                held = false
                gate.tellOne()
            }

        fun locked(): Boolean = gate.inside { held }

        override fun isOwned() = locked()

        override fun letGo(): Int {
            release()
            return 1
        }

        override fun takeBack(times: Int) =
            gate.inside {
                while (held) gate.await(-1)
                held = true
            }
    }

    /** Taken as often as its thread likes, and given back as often, by that thread only. */
    class RLock : Locked() {
        private val gate = Gate()
        private var owner = 0L
        private var times = 0

        override fun acquire(blocking: Boolean, timeout: Number?): Boolean {
            val end = end(blocking, timeout)
            val me = threadId()
            return gate.inside {
                gate.until(end) { times == 0 || owner == me }.also {
                    if (it) {
                        owner = me
                        times++
                    }
                }
            }
        }

        override fun release() =
            gate.inside {
                if (times == 0 || owner != threadId()) throw RuntimeError("cannot release un-acquired lock")
                if (--times == 0) gate.tellOne()
            }

        fun locked(): Boolean = gate.inside { times > 0 }

        override fun isOwned() = gate.inside { times > 0 && owner == threadId() }

        override fun letGo(): Int =
            gate.inside {
                val all = times
                times = 0
                gate.tellOne()
                all
            }

        override fun takeBack(times: Int) =
            gate.inside {
                while (this.times > 0) gate.await(-1)
                owner = threadId()
                this.times = times
            }
    }

    class Condition(private val lock: Locked = RLock()) : Hold by lock {
        private class Waiter(var told: Boolean = false)

        private val gate = Gate()
        private val waiters = ArrayDeque<Waiter>()

        /** False: nobody told it in time. */
        fun wait(timeout: Number? = null): Boolean {
            if (!lock.isOwned()) throw RuntimeError("cannot wait on un-acquired lock")
            val end = ends(timeout)
            val me = Waiter()
            gate.inside { waiters.addLast(me) }
            val times = lock.letGo()
            try {
                return gate.inside {
                    try {
                        gate.until(end) { me.told }
                    } finally {
                        if (!me.told) waiters.remove(me)
                    }
                }
            } finally {
                lock.takeBack(times)
            }
        }

        fun waitFor(predicate: () -> Boolean, timeout: Number? = null): Boolean {
            val end = ends(timeout)
            var result = predicate()
            while (!result) {
                val left = if (end == null) null else (end - nanos()) / 1e9
                if (left != null && left <= 0) break
                wait(left)
                result = predicate()
            }
            return result
        }

        fun notify(n: Int = 1) {
            if (!lock.isOwned()) throw RuntimeError("cannot notify on un-acquired lock")
            gate.inside {
                repeat(minOf(n, waiters.size)) { waiters.removeFirst().told = true }
                gate.tellAll()
            }
        }

        fun notifyAll(n: Int = Int.MAX_VALUE) = notify(n)
    }

    class Event {
        private val gate = Gate()

        @Volatile
        private var flag = false

        fun isSet(): Boolean = flag

        fun set() =
            gate.inside {
                flag = true
                gate.tellAll()
            }

        fun clear() = gate.inside { flag = false }

        /** False: it was not set in time. */
        fun wait(timeout: Number? = null): Boolean {
            val end = ends(timeout)
            return gate.inside { gate.until(end) { flag } }
        }
    }

    open class Semaphore(value: Int = 1) : Hold {
        private val gate = Gate()
        private val first = value
        internal open val bounded get() = false
        var _value = value
            private set

        init {
            if (value < 0) throw ValueError("semaphore initial value must be >= 0")
        }

        override fun acquire(blocking: Boolean, timeout: Number?): Boolean {
            if (!blocking && timeout != null) throw ValueError("can't specify timeout for non-blocking acquire")
            val end = if (blocking) ends(timeout) else nanos()
            return gate.inside { gate.until(end) { _value > 0 }.also { if (it) _value-- } }
        }

        override fun release() = release(1)

        fun release(n: Int) {
            if (n < 1) throw ValueError("n must be one or more")
            gate.inside {
                if (bounded && _value + n > first) throw ValueError("Semaphore released too many times")
                _value += n
                gate.tellAll()
            }
        }
    }

    class BoundedSemaphore(value: Int = 1) : Semaphore(value) {
        override val bounded get() = true
    }

    class BrokenBarrierError : RuntimeError()

    class Barrier(val parties: Int, private val action: (() -> Unit)? = null, private val timeout: Number? = null) {
        private val gate = Gate()
        private var round = 0
        private var come = 0
        var broken = false
            private set

        val nWaiting: Int get() = gate.inside { come }

        /** Each thread's own number, from 0 up. */
        fun wait(timeout: Number? = this.timeout): Int {
            val end = ends(timeout)
            return gate.inside {
                if (broken) throw BrokenBarrierError()
                val (mine, now) = come++ to round
                if (come == parties) {
                    try {
                        action?.invoke()
                    } catch (e: Throwable) {
                        broken = true
                        throw e
                    } finally {
                        come = 0
                        round++
                        gate.tellAll()
                    }
                } else {
                    val here = gate.until(end) { round != now || broken }
                    if (!here) {
                        broken = true
                        gate.tellAll()
                    }
                    if (broken) throw BrokenBarrierError()
                }
                mine
            }
        }

        fun abort() =
            gate.inside {
                broken = true
                gate.tellAll()
            }
    }

    // ── threads ──

    private val table = Lock()
    private val running = LinkedHashMap<Long, Thread>()
    private val here = Own<Thread>()
    private var made = 0

    private fun numbered() = table.hold { "Thread-${++made}" }

    /**
     * A subclass says `threading.Thread(name = "x", daemon = true)` in its head and has a `run` of its own.
     */
    open class Thread protected constructor(target: (() -> Any?)? = null, name: String? = null, daemon: Boolean? = null, before: Unit = Unit) {
        val _target = target
        var name = name ?: numbered()
        var daemon: Boolean = daemon ?: here.value?.daemon ?: false
            set(x) {
                if (began) throw RuntimeError("cannot set daemon status of active thread")
                field = x
            }
        var ident: Long? = null
            internal set

        @Volatile
        internal var began = false
        internal val over = Event()

        open fun start() {
            if (began) throw RuntimeError("threads can only be started once")
            began = true
            val up = Event()
            try {
                startThread(name, daemon) { live(up) }
            } catch (e: RuntimeError) {
                began = false
                throw e
            }
            up.wait()
        }

        private fun live(up: Event) {
            val id = threadId()
            ident = id
            here.value = this
            table.hold { running[id] = this }
            up.set()
            try {
                run()
            } catch (e: SystemExit) {
                // ends this thread and no more
            } catch (e: Throwable) {
                excepthook(e, this)
            } finally {
                table.hold { running.remove(id) }
                over.set()
            }
        }

        open fun run() {
            _target?.invoke()
        }

        /** With a time it may still run afterwards: ask [isAlive]. */
        open fun join(timeout: Number? = null) {
            if (!began) throw RuntimeError("cannot join thread before it is started")
            if (here.value === this) throw RuntimeError("cannot join current thread")
            over.wait(timeout)
        }

        open fun isAlive(): Boolean = ident != null && !over.isSet()

        override fun toString(): String {
            val now = if (ident == null) "initial" else if (isAlive()) "started" else "stopped"
            return "<Thread($name, $now${if (daemon) " daemon" else ""}${ident?.let { " $it" } ?: ""})>"
        }
    }

    private class Main : Thread(name = "MainThread", daemon = false) {
        init {
            began = true
            ident = 1
        }
    }

    private val main: Thread = Main()

    fun Thread(target: (() -> Any?)? = null, name: String? = null, daemon: Boolean? = null): Thread = object : Thread(target, name, daemon, Unit) {}

    /** `target` is a function of up to four arguments, `args` are those. */
    fun Thread(target: Function<Any?>, args: List<Any?>, name: String? = null, daemon: Boolean? = null): Thread =
        Thread({ call(target, args) }, name ?: numbered() + (target as? KCallable<*>)?.let { " (${it.name})" }.orEmpty(), daemon)

    /** Where it cannot be written it is lost, as in Python: the thread ends all the same, and no more than that. */
    fun excepthook(error: Throwable, thread: Thread) {
        try {
            print("Exception in thread ${thread.name}:", file = sys.stderr)
            traceback.printExc(error)
        } catch (_: Exception) {
            // a full disk, or nobody who reads
        }
    }

    /** Calls `function` after `interval` seconds, in a thread of its own, unless [cancel] comes first. */
    open class Timer protected constructor(var interval: Number, var function: () -> Any?, before: Unit = Unit) : Thread(before = before) {
        val finished = Event()

        open fun cancel() = finished.set()

        override fun run() {
            finished.wait(interval)
            if (!finished.isSet()) function()
            finished.set()
        }
    }

    fun Timer(interval: Number, function: () -> Any?): Timer = object : Timer(interval, function, Unit) {}

    fun Timer(interval: Number, function: Function<Any?>, args: List<Any?>): Timer = Timer(interval) { call(function, args) }

    fun mainThread(): Thread = main

    /** One that was not started here is a "Dummy". */
    fun currentThread(): Thread = here.value ?: if (onMainThread()) main else Thread(name = "Dummy", daemon = true).also { it.ident = threadId() }

    fun getIdent(): Long = threadId()

    fun enumerate(): List<Thread> = listOf(main) + table.hold { running.values.toList() }

    fun activeCount(): Int = enumerate().size

    /** What a thread puts here, only that thread finds: `mine["text"] = x`, `mine.get("text", "")`. */
    class local : AbstractMutableMap<String, Any?>() {
        private val own = Own<MutableMap<String, Any?>>()
        private val mine get() = own.value ?: mutableMapOf<String, Any?>().also { own.value = it }

        override val entries get() = mine.entries

        override fun put(key: String, value: Any?) = mine.put(key, value)

        override fun get(key: String) = mine[key]

        override fun containsKey(key: String) = mine.containsKey(key)

        override fun remove(key: String) = mine.remove(key)
    }
}

object concurrent {
    object futures {
        typealias TimeoutError = base.TimeoutError

        class CancelledError : Exception()

        class InvalidStateError(words: String) : Exception(words)

        /** An answer that comes later. */
        class Future<T> {
            private val _condition = threading.Condition()
            private var state = PENDING
            private var value: T? = null
            private var error: Throwable? = null
            private val callbacks = mutableListOf<(Future<T>) -> Unit>()

            fun done(): Boolean = _condition.hold { state >= CANCELLED }

            fun running(): Boolean = _condition.hold { state == RUNNING }

            fun cancelled(): Boolean = _condition.hold { state == CANCELLED }

            /** False: it runs already, or is over. */
            fun cancel(): Boolean {
                _condition.hold {
                    if (state == CANCELLED) return true
                    if (state != PENDING) return false
                    state = CANCELLED
                    _condition.notifyAll()
                }
                tell()
                return true
            }

            private fun over(timeout: Number?) {
                if (!_condition.waitFor({ state >= CANCELLED }, timeout)) throw base.TimeoutError("")
                if (state == CANCELLED) throw CancelledError()
            }

            fun result(timeout: Number? = null): T =
                _condition.hold {
                    over(timeout)
                    error?.let { throw it }
                    value as T
                }

            fun exception(timeout: Number? = null): Throwable? =
                _condition.hold {
                    over(timeout)
                    error
                }

            /** False: it was cancelled, and is not to be worked on. */
            fun setRunningOrNotifyCancel(): Boolean =
                _condition.hold {
                    if (state == PENDING) state = RUNNING
                    state == RUNNING
                }

            fun setResult(result: T) = finish(result, null)

            fun setException(exception: Throwable) = finish(null, exception)

            private fun finish(result: T?, exception: Throwable?) {
                _condition.hold {
                    if (state >= CANCELLED) throw InvalidStateError("${if (state == CANCELLED) "CANCELLED" else "FINISHED"}: a result is there already")
                    value = result
                    error = exception
                    state = FINISHED
                    _condition.notifyAll()
                }
                tell()
            }

            fun addDoneCallback(fn: (Future<T>) -> Unit) {
                _condition.hold {
                    if (state < CANCELLED) {
                        callbacks.add(fn)
                        return
                    }
                }
                fn(this)
            }

            private fun tell() =
                callbacks.forEach {
                    try {
                        it(this)
                    } catch (e: Exception) {
                        traceback.lastWords(e)
                    }
                }

            private companion object {
                const val PENDING = 0
                const val RUNNING = 1
                const val CANCELLED = 2
                const val FINISHED = 3
            }
        }

        private val count = threading.Lock()
        private var pools = 0

        /** Starts a thread for each piece of work as long as none is idle and there are fewer than `maxWorkers`. */
        class ThreadPoolExecutor(maxWorkers: Int? = null, threadNamePrefix: String = "") : With<ThreadPoolExecutor> {
            private val _maxWorkers = maxWorkers ?: 8
            private val prefix = threadNamePrefix.ifEmpty { "ThreadPoolExecutor-${count.hold { pools++ }}" }
            private val turn = threading.Condition(threading.Lock())
            private val work = ArrayDeque<() -> Unit>()
            private val pending = mutableListOf<Future<*>>()
            private val threads = mutableListOf<threading.Thread>()
            private var idle = 0
            private var closed = false

            init {
                if (_maxWorkers <= 0) throw ValueError("max_workers must be greater than 0")
            }

            fun <T> submit(fn: () -> T): Future<T> {
                val f = Future<T>()
                turn.hold {
                    if (closed) throw RuntimeError("cannot schedule new futures after shutdown")
                    pending.add(f)
                    work.addLast {
                        if (f.setRunningOrNotifyCancel()) {
                            try {
                                f.setResult(fn())
                            } catch (e: Throwable) {
                                f.setException(e)
                            }
                        }
                        turn.hold { pending.remove(f) }
                    }
                    if (idle >= work.size) {
                        turn.notify()
                    } else if (threads.size < _maxWorkers) {
                        val t = threading.Thread(target = ::loop, name = "${prefix}_${threads.size}", daemon = true)
                        t.start()
                        threads.add(t)
                    }
                }
                return f
            }

            private fun loop() {
                while (true) {
                    val next = turn.hold {
                        idle++
                        try {
                            turn.waitFor({ work.isNotEmpty() || closed })
                        } finally {
                            idle--
                        }
                        work.removeFirstOrNull()
                    }
                    (next ?: return)()
                }
            }

            /** All of them are begun at once. The answers come in the order of `items`, each waited for when it is its turn. */
            fun <A, T> map(fn: (A) -> T, items: Iterable<A>, timeout: Number? = null): Iterable<T> {
                val end = ends(timeout)
                val all = items.map { submit { fn(it) } }
                return Iterable {
                    iterator {
                        var well = false
                        try {
                            for (f in all) yield(f.result(if (end == null) null else (end - nanos()) / 1e9))
                            well = true
                        } finally {
                            if (!well) all.forEach { it.cancel() }
                        }
                    }
                }
            }

            fun shutdown(wait: Boolean = true, cancelFutures: Boolean = false) {
                val left = turn.hold {
                    closed = true
                    turn.notifyAll()
                    if (cancelFutures) pending.toList() else emptyList()
                }
                left.forEach { it.cancel() }
                if (wait) threads.toList().forEach { it.join() }
            }

            override fun enter() = this

            override fun exit(error: Throwable?): Boolean {
                shutdown(wait = true)
                return false
            }
        }
    }
}

object contextvars {
    private object Nothing

    class Token<T> internal constructor(internal val of: ContextVar<T>, internal val before: Any?, internal val thread: Long) {
        internal var used = false
    }

    /** A value for each thread. A new thread begins with the default, not with what the one that started it had. */
    class ContextVar<T> private constructor(val name: String, private val default: Any?, unused: Unit) {
        constructor(name: String) : this(name, Nothing, Unit)

        constructor(name: String, default: T) : this(name, default as Any?, Unit)

        private class Box(val x: Any?)

        private val own = Own<Box>()

        fun get(): T = (own.value?.let { it.x } ?: if (own.value != null) null else default).let { if (it === Nothing) throw LookupError(name) else it as T }

        fun get(default: T): T = own.value.let { if (it != null) it.x as T else if (this.default === Nothing) default else this.default as T }

        fun set(value: T): Token<T> = Token(this, own.value, threadId()).also { own.value = Box(value) }

        fun reset(token: Token<T>) {
            if (token.used) throw RuntimeError("$token has already been used once")
            if (token.of !== this) throw ValueError("$token was created by a different ContextVar")
            if (token.thread != threadId()) throw ValueError("$token was created in a different Context")
            token.used = true
            own.value = token.before as Box?
        }
    }
}

/** What is to be done once the program is over, the last one first. Also when a signal ends it that has no handler. */
object atexit {
    private val lock = threading.Lock()
    private val all = mutableListOf<() -> Any?>()
    private var hooked = false

    fun register(func: () -> Any?): () -> Any? {
        lock.hold {
            if (!hooked) atEnd(::_runExitfuncs)
            hooked = true
            all.add(func)
        }
        return func
    }

    fun unregister(func: () -> Any?) {
        lock.hold { all.removeAll { it == func } }
    }

    fun _runExitfuncs() {
        while (true) {
            val func = lock.hold { all.removeLastOrNull() } ?: return
            try {
                func()
            } catch (e: Throwable) {
                if (e !is SystemExit) traceback.lastWords(e)
            }
        }
    }
}

/**
 * A handler does not run on the main thread, as Python's does, but beside it. What it throws comes up in the main thread all the same: at once when
 * that waits for something (a lock, a thread, a connection, `time.sleep`), else at its next wait.
 */
object signal {
    val SIGHUP = 1
    val SIGINT = 2
    val SIGKILL = 9
    val SIGPIPE = 13
    val SIGTERM = 15

    /** As the system has it: these end the program, and nothing of `atexit` is done. */
    val SIG_DFL: (Int, Any?) -> Any? = { _, _frame -> null }

    val SIG_IGN: (Int, Any?) -> Any? = { _, _frame -> null }

    val defaultIntHandler: (Int, Any?) -> Any? = { _, _frame -> throw KeyboardInterrupt() }

    private val handlers = mutableMapOf<Int, (Int, Any?) -> Any?>()

    @Volatile
    private var thrown: Throwable? = null

    /** The handler before this one. */
    fun signal(signalnum: Int, handler: (Int, Any?) -> Any?): (Int, Any?) -> Any? {
        if (signalnum == SIGKILL) throw OSError(22, "Invalid argument")
        when (handler) {
            SIG_DFL -> onSignal(signalnum, ignore = false, null)
            SIG_IGN -> onSignal(signalnum, ignore = true, null)
            else ->
                onSignal(signalnum, ignore = false) {
                    try {
                        handler(signalnum, null)
                    } catch (e: Throwable) {
                        thrown = e
                        wakeMain()
                    }
                }
        }
        return handlers.put(signalnum, handler) ?: SIG_DFL
    }

    fun getsignal(signalnum: Int): (Int, Any?) -> Any? = handlers[signalnum] ?: SIG_DFL

    /** Asked after each wait: throws what a handler threw. */
    internal fun raised() {
        val e = thrown ?: return
        if (!onMainThread()) return
        thrown = null
        throw e
    }
}
