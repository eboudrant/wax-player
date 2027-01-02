package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3. */
class ThreadingTest {
    private fun took(work: () -> Unit): Double = time.monotonic().let { began -> work(); time.monotonic() - began }

    private fun beside(work: () -> Any?): threading.Thread = threading.Thread(target = work, daemon = true).also { it.start() }

    private fun words(work: () -> Unit): String {
        val said = io.StringIO()
        val before = sys.stderr
        sys.stderr = said
        try {
            work()
        } finally {
            sys.stderr = before
        }
        return said.getvalue()
    }

    /** The disk is full, or nobody reads what is said: the thread ends, and the program does not. */
    @Test
    fun an_error_that_cannot_be_told() {
        val (out, err) = sys.stdout to sys.stderr
        val full = object : io.TextSink {
            override fun write(s: String): Int = throw OSError(28, "No space left on device")

            override fun flush() {}
        }
        sys.stdout = full
        sys.stderr = full
        try {
            repeat(3) {
                val t = beside { throw ValueError("odd") }
                t.join(5)
                assertFalse(t.isAlive())
            }
        } finally {
            sys.stdout = out
            sys.stderr = err
        }
    }

    // ── locks ──

    private fun early(lock: threading.Lock): Int {
        lock.hold { return 5 }
    }

    @Test
    fun a_lock() {
        val lock = threading.Lock()
        assertEquals("left from inside", 5, early(lock))
        assertFalse(lock.locked())
        assertTrue(lock.acquire())
        assertFalse("not twice, not by the same thread either", lock.acquire(blocking = false))
        assertTrue(took { assertFalse(lock.acquire(timeout = 0.05)) } in 0.04..1.0)
        beside { lock.release() }.join()
        assertFalse("another thread may give it back", lock.locked())
        assertEquals("release unlocked lock", assertThrows(RuntimeError::class.java) { lock.release() }.message)
        assertEquals("can't specify a timeout for a non-blocking call", assertThrows(ValueError::class.java) { lock.acquire(false, 1) }.message)
        assertEquals("timeout value must be a non-negative number", assertThrows(ValueError::class.java) { lock.acquire(timeout = -2) }.message)
        assertTrue(lock.acquire(timeout = -1))
        assertThrows(KeyError::class.java) { threading.Lock().also { l -> l.hold { throw KeyError("x") } } }
    }

    @Test
    fun a_lock_for_one_thread() {
        val lock = threading.RLock()
        lock.hold { lock.hold { assertTrue(lock.acquire(blocking = false)) } }
        beside { assertFalse(lock.acquire(timeout = 0.02)) }.join()
        var wrong: Throwable? = null
        beside { wrong = assertThrows(RuntimeError::class.java) { lock.release() } }.join()
        assertEquals("cannot release un-acquired lock", wrong?.message)
        lock.release()
        beside { assertTrue(lock.acquire(blocking = false)) }.join()
        assertTrue("whoever had it is gone, and did not give it back", lock.locked())
    }

    @Test
    fun only_one_at_a_time() {
        for (lock in listOf<Hold>(threading.Lock(), threading.RLock(), threading.Semaphore(), threading.Condition())) {
            var n = 0
            List(8) { beside { repeat(2000) { lock.hold { n++ } } } }.forEach { it.join() }
            assertEquals(16000, n)
        }
    }

    @Test
    fun waiting_for_something() {
        val turn = threading.Condition(threading.RLock())
        assertEquals("cannot wait on un-acquired lock", assertThrows(RuntimeError::class.java) { turn.wait(1) }.message)
        assertEquals("cannot notify on un-acquired lock", assertThrows(RuntimeError::class.java) { turn.notify() }.message)
        turn.hold { assertTrue(took { assertFalse(turn.wait(0.05)) } in 0.04..1.0) }
        val come = mutableListOf<Int>()
        var go = 0
        val all = List(3) { n -> beside { turn.hold { turn.hold { turn.waitFor({ go > n }) ; come.add(n) } } } }
        time.sleep(0.05)
        turn.hold {
            go = 1
            turn.notifyAll()
        }
        all[0].join(5)
        assertEquals(listOf(0), turn.hold { come.toList() })
        turn.hold {
            go = 3
            turn.notifyAll()
        }
        all.forEach { it.join(5) }
        assertEquals(setOf(0, 1, 2), come.toSet())
        turn.hold { assertFalse(turn.waitFor({ false }, 0.02)) }
    }

    @Test
    fun one_of_those_who_wait() {
        val turn = threading.Condition(threading.Lock())
        val told = threading.Semaphore(0)
        repeat(3) { beside { turn.hold { if (turn.wait(5)) told.release() } } }
        while (true) if (turn.hold { turn.notify(0); threading.enumerate().size } > 3) break
        time.sleep(0.1)
        turn.hold { turn.notify() }
        assertTrue(told.acquire(timeout = 5))
        assertFalse(told.acquire(timeout = 0.05))
        turn.hold { turn.notify(5) }
        assertTrue(told.acquire(timeout = 5) && told.acquire(timeout = 5))
    }

    @Test
    fun events() {
        val e = threading.Event()
        assertFalse(e.wait(0.02) || e.isSet())
        assertFalse(e.wait(0))
        threading.Timer(0.05, e::set).start()
        assertTrue(e.wait(5) && e.isSet() && e.wait())
        e.clear()
        assertFalse(e.isSet())
    }

    @Test
    fun places() {
        val two = threading.BoundedSemaphore(2)
        assertTrue(two.acquire() && two.acquire(blocking = false))
        assertEquals(0, two._value)
        assertTrue(took { assertFalse(two.acquire(timeout = 0.05)) } in 0.04..1.0)
        assertFalse(two.acquire(timeout = 0))
        two.release()
        two.release()
        assertEquals("Semaphore released too many times", assertThrows(ValueError::class.java) { two.release() }.message)
        assertEquals("can't specify timeout for non-blocking acquire", assertThrows(ValueError::class.java) { two.acquire(false, 1) }.message)
        val go = threading.Semaphore(0)
        go.release(3)
        assertEquals(3, go._value)
        assertThrows(ValueError::class.java) { threading.Semaphore(-1) }
    }

    @Test
    fun all_at_the_same_moment() {
        val b = threading.Barrier(3)
        val got = mutableListOf<Int>()
        List(3) { beside { b.wait(5).let { n -> synchronized(got) { got.add(n) } } } }.forEach { it.join(5) }
        assertEquals(listOf(0, 1, 2), got.sorted())
        assertThrows(threading.BrokenBarrierError::class.java) { b.wait(0.02) }
        assertTrue(b.broken)
    }

    // ── threads ──

    @Test
    fun a_thread() {
        var done = 0
        val t = threading.Thread(target = { done = 1 }, name = "one")
        assertEquals(listOf<Any?>("one", false, null, false), listOf(t.name, t.daemon, t.ident, t.isAlive()))
        assertEquals("cannot join thread before it is started", assertThrows(RuntimeError::class.java) { t.join() }.message)
        t.start()
        t.join()
        assertEquals(1, done)
        assertFalse(t.isAlive())
        assertEquals("threads can only be started once", assertThrows(RuntimeError::class.java) { t.start() }.message)
    }

    private fun add(a: Int, b: Int) = synchronized(sums) { sums.add(a + b) }

    private val sums = mutableListOf<Int>()

    @Test
    fun what_it_is_given() {
        val t = threading.Thread(target = ::add, args = listOf(2, 3))
        assertTrue(t.name, Regex("Thread-\\d+ \\(add\\)").matches(t.name))
        t.start()
        t.join()
        threading.Timer(0.01, ::add, args = listOf(4, 5)).also { it.start(); it.join() }
        assertEquals(listOf(5, 9), sums)
    }

    @Test
    fun those_that_run() {
        val go = threading.Event()
        val before = threading.activeCount()
        val t = threading.Thread(target = { go.wait(5) }, name = "waits", daemon = true)
        t.start()
        assertTrue(t.isAlive())
        assertSame(t, threading.enumerate().single { it.name == "waits" })
        assertEquals(before + 1, threading.activeCount())
        t.join(0.02)
        assertTrue("it was waited for long enough", t.isAlive())
        go.set()
        t.join(5)
        assertEquals(before, threading.activeCount())
    }

    @Test
    fun who_one_is() {
        var seen: List<Any?> = emptyList()
        val t = threading.Thread(target = { seen = listOf(threading.currentThread(), threading.getIdent(), threading.Thread().daemon) }, daemon = true)
        t.start()
        t.join()
        assertEquals("the child of a daemon is one", listOf(t, t.ident, true), seen)
        assertNotEquals(t.ident, threading.getIdent())
        if (threading.currentThread() === threading.mainThread()) assertEquals("MainThread", threading.currentThread().name)
    }

    private class Mine : threading.Thread(name = "mine", daemon = true) {
        var error = ""

        override fun run() {
            error = "ran as $name"
        }
    }

    @Test
    fun a_class_of_ones_own() {
        val t = Mine()
        t.start()
        t.join()
        assertEquals("ran as mine", t.error)
    }

    @Test
    fun an_error_in_it() {
        val said = words { threading.Thread(target = { throw ValueError("no") }, name = "bad").also { it.start(); it.join() } }
        assertTrue(said, said.startsWith("Exception in thread bad:\nTraceback (most recent call last):\n"))
        assertTrue(said, said.endsWith("ValueError: no\n"))
        assertEquals("", words { threading.Thread(target = { sys.exit(3) }).also { it.start(); it.join() } })
    }

    private class Held(interval: Number, function: () -> Any?) : threading.Timer(interval, function) {
        override fun start() {
            interval = 0
            super.start()
        }
    }

    @Test
    fun later() {
        val go = threading.Event()
        val late = threading.Timer(60, go::set)
        late.daemon = true
        late.start()
        late.cancel()
        late.join(5)
        assertFalse(late.isAlive() || go.isSet())
        Held(60, go::set).start()
        assertTrue(go.wait(5))
    }

    @Test
    fun what_is_a_threads_own() {
        val mine = threading.local()
        mine["text"] = "here"
        var there: Any? = 0
        beside { there = mine.get("text", "none"); mine["text"] = "there" }.join()
        assertEquals(listOf<Any?>("none", "here"), listOf(there, mine["text"]))
    }

    private val current = contextvars.ContextVar("current", default = "main")

    @Test
    fun a_value_for_the_time_being() {
        assertEquals("main", current.get())
        val token = current.set("other")
        var there = ""
        beside { there = current.get() }.join()
        assertEquals("a new thread begins anew", listOf("other", "main"), listOf(current.get(), there))
        val inner = current.set("third")
        current.reset(inner)
        assertEquals("other", current.get())
        current.reset(token)
        assertEquals("main", current.get())
        assertThrows(RuntimeError::class.java) { current.reset(token) }
        assertThrows(LookupError::class.java) { contextvars.ContextVar<String>("none").get() }
        val maybe = contextvars.ContextVar<String?>("maybe", default = null)
        assertEquals(null, maybe.get())
    }

    // ── concurrent.futures ──

    @Test
    fun a_pool() {
        var most = 0
        var now = 0
        val lock = threading.Lock()
        val got = with_(concurrent.futures.ThreadPoolExecutor(maxWorkers = 3)) { pool ->
            pool.map({ n: Int ->
                lock.hold { most = maxOf(most, ++now) }
                time.sleep(0.005 * (5 - n % 5))
                lock.hold { now-- }
                n * n
            }, 0 until 12).toList()
        }
        assertEquals("in their order", (0 until 12).map { it * it }, got)
        assertEquals(3, most)
        assertFalse(threading.enumerate().any { "ThreadPoolExecutor" in it.name })
    }

    @Test
    fun what_goes_wrong_in_a_pool() {
        val pool = concurrent.futures.ThreadPoolExecutor(maxWorkers = 1)
        val f = pool.submit { throw KeyError("x") }
        assertThrows(KeyError::class.java) { f.result() }
        assertEquals("x", f.exception()?.message)
        val go = threading.Event()
        val slow = pool.submit { go.wait(5) }
        val waits = pool.submit { 1 }
        assertThrows(concurrent.futures.TimeoutError::class.java) { slow.result(0.02) }
        assertTrue(waits.cancel() && waits.cancelled() && !slow.cancel())
        assertThrows(concurrent.futures.CancelledError::class.java) { waits.result() }
        go.set()
        pool.shutdown()
        assertTrue(slow.done() && slow.result())
        assertEquals("cannot schedule new futures after shutdown", assertThrows(RuntimeError::class.java) { pool.submit { 1 } }.message)
    }

    @Test
    fun an_answer_that_comes_later() {
        val f = concurrent.futures.Future<String?>()
        threading.Timer(0.03, { f.setResult(null) }).start()
        var told = 0
        f.addDoneCallback { told++ }
        assertEquals(null, f.result(5))
        f.addDoneCallback { told++ }
        assertThrows(concurrent.futures.InvalidStateError::class.java) { f.setResult("x") }
        time.sleep(0.02)
        assertEquals(2, told)
    }

    // ── queue ──

    @Test
    fun one_after_the_other() {
        val q = queue.SimpleQueue<Int?>()
        assertThrows(queue.Empty::class.java) { q.getNowait() }
        assertThrows(queue.Empty::class.java) { q.get(timeout = 0) }
        assertTrue(took { assertThrows(queue.Empty::class.java) { q.get(timeout = 0.05) } } in 0.04..1.0)
        beside { for (n in listOf(1, null, 3)) q.put(n.also { time.sleep(0.01) }) }
        assertEquals(listOf(1, null, 3), List(3) { q.get(timeout = 5) })
        assertTrue(q.empty())
        List(4) { k -> beside { repeat(500) { q.put(k) } } }
        assertEquals(List(4) { 500 }, List(2000) { q.get(timeout = 5) }.groupingBy { it }.eachCount().values.toList())
    }

    // ── a program of its own ──

    private fun program(what: String): subprocess.Popen =
        subprocess.Popen(listOf(sys.executable, "-cp", System.getProperty("java.class.path"), "base.ThreadingProgram", what), stdout = subprocess.PIPE, stderr = subprocess.PIPE,
            // a Java says on stderr that it picked it up: a machine may set it for all of them
            env = os.environ.filterKeys { it != "JAVA_TOOL_OPTIONS" })

    private fun end(p: subprocess.Popen, sig: Int? = null): List<Any?> {
        if (sig != null) {
            assertEquals("ready\n", p.stdout.readline().decode())
            time.sleep(0.1)
            java.lang.ProcessBuilder("/bin/kill", "-$sig", p.pid.toString()).start().waitFor()
        }
        val (said, wrong) = p.communicate(timeout = 20)
        return listOf(p.returncode, said.decode(), wrong.decode().strip().lines().last())
    }

    @Test
    fun how_a_program_ends() {
        assertEquals("the last one first, after the threads", listOf(0, "done\nthread\nsecond\nfirst\n", ""), end(program("well")))
        assertEquals(listOf(3, "first\n", ""), end(program("exit")))
        assertEquals(listOf(1, "first\n", "words"), end(program("words")))
        assertEquals(listOf(1, "first\n", "ValueError: no"), end(program("error")))
    }

    @Test
    fun a_signal_comes_up_where_the_program_waits() {
        for (how in listOf("lock", "event", "join", "sleep", "serve", "accept", "child"))
            assertEquals(how, listOf(0, "stopped in $how\n", ""), end(program(how), signal.SIGTERM))
        assertEquals("Ctrl-C", listOf(0, "stopped in event\n", ""), end(program("event"), signal.SIGINT))
        assertEquals("without a handler, it is the system that ends it", listOf(-15, "", ""), end(program("plain"), signal.SIGTERM))
    }
}

/** What [ThreadingTest] starts. */
object ThreadingProgram {
    private fun waits(how: String) {
        when (how) {
            "lock" -> threading.Lock().let { it.acquire(); it.acquire() }
            "event", "plain" -> threading.Event().wait()
            "sleep" -> time.sleep(60)
            "join" -> threading.Thread(target = { threading.Event().wait() }, daemon = true).let { it.start(); it.join() }
            "serve" -> http.server.HTTPServer("127.0.0.1" to 0, { http.server.BaseHTTPRequestHandler() }).serveForever()
            "accept" -> socket.createServer("127.0.0.1" to 0).accept()
            "child" -> subprocess.run(listOf("sleep", "20"))
        }
    }

    @JvmStatic
    fun main(words: Array<String>) =
        sys.main(words) {
            val how = sys.argv[1]
            if (how in listOf("well", "exit", "words", "error")) atexit.register { print("first") }
            when (how) {
                "bytes" -> {
                    print("one")
                    sys.stdout.buffer.write(byteArrayOf(-1, 10))
                    sys.stdout.buffer.flush()
                    print("two")
                }
                "well" -> {
                    atexit.register { print("second") }
                    threading.Thread(target = { threading.Event().wait(0.1); print("thread") }).start()
                    print("done")
                }
                "exit" -> sys.exit(3)
                "words" -> sys.exit("words")
                "error" -> throw ValueError("no")
                else -> {
                    if (how != "plain") signal.signal(signal.SIGTERM) { _, _ -> throw KeyboardInterrupt() }
                    print("ready")
                    try {
                        waits(how)
                    } catch (e: KeyboardInterrupt) {
                        print("stopped in $how")
                    }
                }
            }
        }
}
