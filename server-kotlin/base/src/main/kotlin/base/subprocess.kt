/** Python's `subprocess`, `sys`, `resource` and `fcntl`, what is used of them. */
package base

/** Bytes that come in pieces, and are given out in others: `take` fills an array as far as one look brings it, 0 at the end. */
internal class BufferedReader(private val take: (ByteArray) -> Int, private val end: () -> Unit) : IO {
    private val size = 131072
    private var ahead = ByteArray(0)
    private var at = 0
    private var to = 0
    override var closed = false
        private set

    private fun check() {
        if (closed) throw ValueError("read of closed file")
    }

    private fun more(): Boolean {
        if (at < to) return true
        if (ahead.isEmpty()) ahead = ByteArray(minOf(size, 8192)) // a request is small, and there are many
        at = 0
        to = 0
        to = take(ahead)
        return to > 0
    }

    private fun cut(n: Int): ByteArray = ahead.copyOfRange(at, at + n).also { at += n }

    private fun direct(n: Int): ByteArray = ByteArray(n).let { b -> take(b).let { if (it == n) b else b.copyOf(it) } }

    override fun read(n: Int): ByteArray {
        check()
        val out = ByteSink(if (n in 0..1_048_576) n else 8192)
        while (n < 0 || out.size < n) {
            val left = if (n < 0) 65536 else n - out.size
            val b = if (at < to) cut(minOf(left, to - at)) else if (left >= 8192) direct(minOf(left, 1_048_576)) else if (more()) continue else break
            if (b.isEmpty()) break
            out.write(b)
        }
        return out.bytes()
    }

    override fun read1(n: Int): ByteArray {
        check()
        if (n == 0) return ByteArray(0)
        if (at < to) return cut(if (n < 0) to - at else minOf(n, to - at))
        return direct(if (n < 0) size else n)
    }

    override fun readline(limit: Int): ByteArray {
        check()
        // nearly always the whole line is there
        if (limit == 0 || !more()) return ByteArray(0)
        val end = if (limit < 0 || limit > to - at) to else at + limit
        var here = at
        while (here < end && ahead[here] != 10.toByte()) here++
        if (here < end) return cut(here + 1 - at)
        if (here - at == limit) return cut(limit)
        val out = ByteSink()
        while ((limit < 0 || out.size < limit) && more()) {
            val most = if (limit < 0) to else minOf(to, at + limit - out.size)
            var i = at
            while (i < most && ahead[i] != 10.toByte()) i++
            val whole = i < most
            val some = cut((if (whole) i + 1 else i) - at)
            if (whole && out.size == 0) return some
            out.write(some)
            if (whole) break
        }
        return out.bytes()
    }

    override fun close() {
        if (closed) return
        closed = true
        end()
    }
}

/** What else a child is to have: who it is, which open files it gets under their numbers, and whether it begins a group of its own. Null: as ours. */
internal class Way(
    val user: Int? = null, val group: Int? = null, val extraGroups: List<Int>? = null, val passFds: List<Int> = listOf(), val startNewSession: Boolean = false,
)

object subprocess {
    val PIPE = -1
    val STDOUT = -2
    val DEVNULL = -3

    open class SubprocessError(words: String = "") : Exception(words)

    private val SIGNALS = mapOf(1 to "SIGHUP", 2 to "SIGINT", 3 to "SIGQUIT", 6 to "SIGABRT", 9 to "SIGKILL", 11 to "SIGSEGV", 13 to "SIGPIPE", 15 to "SIGTERM")

    private fun how(code: Int) =
        if (code >= 0) "returned non-zero exit status $code."
        else "died with " + (SIGNALS[-code]?.let { "<Signals.$it: ${-code}>" } ?: "unknown signal ${-code}") + "."

    class CalledProcessError(val returncode: Int, val cmd: Any?, val output: Any? = null, val stderr: Any? = null) :
        SubprocessError("Command '${s(cmd)}' ${how(returncode)}")

    class TimeoutExpired(val cmd: Any?, val timeout: Number, val output: Any? = null, val stderr: Any? = null) :
        SubprocessError("Command '${s(cmd)}' timed out after ${s(timeout)} seconds")

    /** What was not asked for is empty, where Python has None. */
    class CompletedProcess(val args: Any?, val returncode: Int, val stdout: ByteArray = ByteArray(0), val stderr: ByteArray = ByteArray(0)) {
        fun checkReturncode() {
            if (returncode != 0) throw CalledProcessError(returncode, args, stdout, stderr)
        }
    }

    /** As [CompletedProcess], of a [run] with `text = true`. */
    class CompletedText(val args: Any?, val returncode: Int, val stdout: String = "", val stderr: String = "") {
        fun checkReturncode() {
            if (returncode != 0) throw CalledProcessError(returncode, args, stdout, stderr)
        }
    }

    /** What a `preexec_fn` asks for. */
    class Before internal constructor() {
        var nice = 0
    }

    private val preparing = Own<Before>()

    /**
     * Not null while a `preexec_fn` runs. Python calls it in the child, before the program begins there. Here there is no such moment: it is called before
     * the child is made, and what it does must be noted in this. `os.nice` has to add to [Before.nice], and not touch this program.
     */
    val before: Before? get() = preparing.value

    private fun words(args: Any?, preexecFn: (() -> Any?)?): List<String> {
        val all = if (args is Iterable<*>) args.map { s(it) } else listOf(s(args))
        if (preexecFn == null) return all
        val asked = Before()
        preparing.value = asked
        try {
            preexecFn()
        } finally {
            preparing.value = null
        }
        if (asked.nice == 0) return all
        if ('/' !in all[0]) shutil.which(all[0]) ?: throw FileNotFoundError(filename = all[0]) // else it would be `nice` that misses it
        return listOf("nice", "-n", asked.nice.toString()) + all
    }

    /** A file to write on goes by its name. */
    private fun way(x: Any?): Any? = if (x is File) x.name else x

    open class Popen protected constructor(
        val args: Any?, stdin: Any?, stdout: Any?, stderr: Any?, preexecFn: (() -> Any?)?, cwd: Any?, env: Map<String, String>?,
        user: Int?, group: Int?, extraGroups: List<Int>?, passFds: List<Int>, startNewSession: Boolean, before: Unit,
    ) : With<Popen> {
        private val child =
            Child(
                words(args, preexecFn), cwd?.toString(), env ?: os.environ, way(stdin), way(stdout), way(stderr),
                Way(user, group, extraGroups, passFds, startNewSession),
            )
        val pid: Int get() = child.pid

        /** Null as long as it runs, as far as [poll] or [wait] saw it. */
        var returncode: Int? = null
            private set

        private inner class Input : IO {
            override var closed = false

            override fun write(b: ByteArray): Int {
                if (closed) throw ValueError("write to closed file")
                child.write(b)
                return b.size
            }

            override fun close() {
                if (closed) return
                closed = true
                child.close(0)
            }
        }

        /** Our ends of its pipes close when nobody holds this any more: it then hears the end, or cannot go on, and does not wait for ever. */
        private val dropped = child.let { its -> whenDropped(this) { for (which in 0..2) suppress<OSError> { its.close(which) } } }

        private val input = if (stdin == PIPE) Input() else null
        private val said = if (stdout == PIPE) BufferedReader({ child.read(1, it) }, { child.close(1) }) else null
        private val wrong = if (stderr == PIPE) BufferedReader({ child.read(2, it) }, { child.close(2) }) else null

        /** As [stdout] and [stderr]: there only when PIPE was asked for. */
        val stdin: IO get() = input ?: throw AttributeError("stdin is None")
        val stdout: IO get() = said ?: throw AttributeError("stdout is None")
        val stderr: IO get() = wrong ?: throw AttributeError("stderr is None")

        open fun poll(): Int? = returncode ?: child.code(0)?.also { returncode = it }

        open fun wait(timeout: Number? = null): Int {
            val end = ends(timeout)
            while (true) {
                returncode?.let { return it }
                returncode = child.code(if (end == null) -1 else maxOf(0, end - nanos()))
                signal.raised()
                if (returncode == null && end != null && nanos() >= end) throw TimeoutExpired(args, timeout!!)
            }
        }

        open fun terminate() {
            if (poll() == null) child.end(atOnce = false)
        }

        open fun kill() {
            if (poll() == null) child.end(atOnce = true)
        }

        /** Takes what comes, in a thread of its own. */
        private class Heard(from: IO?) {
            private val all = ByteSink()
            private val lock = threading.Lock()
            val over = threading.Event()
            val what: ByteArray get() = lock.hold { all.bytes() }

            init {
                if (from == null) over.set() else startThread("a program's words", true) { listen(from) }
            }

            private fun listen(from: IO) {
                try {
                    while (true) {
                        val b = from.read1(65536)
                        if (b.isEmpty()) break
                        lock.hold { all.write(b) }
                    }
                } catch (e: Exception) {
                    // closed meanwhile
                } finally {
                    over.set()
                }
            }
        }

        private var heard: List<Heard>? = null

        private fun hear(input: ByteArray?): List<Heard> {
            val to = this.input
            if (to != null) startThread("a program's input", true) {
                suppress<OSError> {
                    if (input != null && input.isNotEmpty()) to.write(input)
                    to.close()
                }
            }
            return listOf(Heard(said), Heard(wrong))
        }

        /** What it said, and what went wrong. Gives it `input` and waits for its end. */
        open fun communicate(input: ByteArray? = null, timeout: Number? = null): Pair<ByteArray, ByteArray> {
            val end = ends(timeout)
            val all = heard ?: hear(input).also { heard = it }
            fun left() = if (end == null) null else maxOf(0.0, (end - nanos()) / 1e9)
            val whole = all.all { it.over.wait(left()) }
            try {
                if (whole) wait(left())
            } catch (e: TimeoutExpired) {
                // told below
            }
            if (!whole || returncode == null) throw TimeoutExpired(args, timeout!!, all[0].what, all[1].what)
            said?.close()
            wrong?.close()
            return all[0].what to all[1].what
        }

        override fun enter() = this

        override fun exit(error: Throwable?): Boolean {
            said?.close()
            wrong?.close()
            try {
                input?.close()
            } finally {
                wait()
            }
            return false
        }
    }

    fun Popen(
        args: Any?, stdin: Any? = null, stdout: Any? = null, stderr: Any? = null, preexecFn: (() -> Any?)? = null, cwd: Any? = null,
        env: Map<String, String>? = null, user: Int? = null, group: Int? = null, extraGroups: List<Int>? = null, passFds: List<Int> = listOf(),
        startNewSession: Boolean = false,
    ): Popen = object : Popen(args, stdin, stdout, stderr, preexecFn, cwd, env, user, group, extraGroups, passFds, startNewSession, Unit) {}

    /** A program whose words are texts: [Popen] with `text = true`. */
    class TextPopen internal constructor(private val p: Popen, private val encoding: String, private val errors: String) : With<TextPopen> {
        val args get() = p.args
        val pid get() = p.pid
        val returncode get() = p.returncode

        class Reader internal constructor(private val from: IO, private val encoding: String, private val errors: String) : Iterable<String> {
            fun read(): String = plain(from.read().decode(encoding, errors))

            fun readline(): String = plain(from.readline().decode(encoding, errors))

            override fun iterator() = generateSequence { readline().ifEmpty { null } }.iterator()

            fun close() = from.close()
        }

        inner class Writer internal constructor() : io.TextSink {
            override fun write(s: String): Int {
                p.stdin.write(s.encode(encoding, errors))
                return len(s)
            }

            override fun flush() {}

            fun close() = p.stdin.close()
        }

        val stdin: Writer get() = Writer()
        val stdout: Reader get() = Reader(p.stdout, encoding, errors)
        val stderr: Reader get() = Reader(p.stderr, encoding, errors)

        fun poll() = p.poll()

        fun wait(timeout: Number? = null) = p.wait(timeout)

        fun kill() = p.kill()

        fun terminate() = p.terminate()

        fun communicate(input: String? = null, timeout: Number? = null): Pair<String, String> =
            p.communicate(input?.encode(encoding, errors), timeout).let { (a, b) -> plain(a.decode(encoding, errors)) to plain(b.decode(encoding, errors)) }

        override fun enter() = this

        override fun exit(error: Throwable?) = p.exit(error)
    }

    private fun plain(x: String) = x.replace("\r\n", "\n").replace('\r', '\n')

    fun Popen(
        args: Any?, text: Boolean, stdin: Any? = null, stdout: Any? = null, stderr: Any? = null, preexecFn: (() -> Any?)? = null, cwd: Any? = null,
        env: Map<String, String>? = null, encoding: String = "utf-8", errors: String = "strict",
        user: Int? = null, group: Int? = null, extraGroups: List<Int>? = null, passFds: List<Int> = listOf(), startNewSession: Boolean = false,
    ): TextPopen =
        TextPopen(Popen(args, stdin, stdout, stderr, preexecFn, cwd, env, user, group, extraGroups, passFds, startNewSession), encoding, errors)

    fun run(
        args: Any?, stdin: Any? = null, input: ByteArray? = null, stdout: Any? = null, stderr: Any? = null, captureOutput: Boolean = false, cwd: Any? = null,
        timeout: Number? = null, check: Boolean = false, env: Map<String, String>? = null, preexecFn: (() -> Any?)? = null,
        user: Int? = null, group: Int? = null, extraGroups: List<Int>? = null, passFds: List<Int> = listOf(), startNewSession: Boolean = false,
    ): CompletedProcess {
        if (input != null && stdin != null) throw ValueError("stdin and input arguments may not both be used.")
        if (captureOutput && (stdout != null || stderr != null)) throw ValueError("stdout and stderr arguments may not be used with capture_output.")
        val (said, wrong) = if (captureOutput) PIPE to PIPE else stdout to stderr
        val p =
            Popen(args, if (input != null) PIPE else stdin, said, wrong, preexecFn, cwd, env, user, group, extraGroups, passFds, startNewSession)
        try {
            val (out, err) = p.communicate(input, timeout)
            return CompletedProcess(args, p.wait(), out, err).also { if (check) it.checkReturncode() }
        } catch (e: Throwable) {
            p.kill()
            p.exit(e)
            throw e
        }
    }

    /** Its words are texts. */
    fun run(
        args: Any?, text: Boolean, stdin: Any? = null, input: String? = null, stdout: Any? = null, stderr: Any? = null, captureOutput: Boolean = false,
        cwd: Any? = null, timeout: Number? = null, check: Boolean = false, env: Map<String, String>? = null, encoding: String = "utf-8",
        errors: String = "strict",
        user: Int? = null, group: Int? = null, extraGroups: List<Int>? = null, passFds: List<Int> = listOf(), startNewSession: Boolean = false,
    ): CompletedText {
        val bytes = input?.encode(encoding, errors)
        val r = run(args, stdin, bytes, stdout, stderr, captureOutput, cwd, timeout, false, env, null, user, group, extraGroups, passFds, startNewSession)
        val said = CompletedText(args, r.returncode, plain(r.stdout.decode(encoding, errors)), plain(r.stderr.decode(encoding, errors)))
        if (check) said.checkReturncode()
        return said
    }
}

object platform {
    fun pythonVersion(): String = sys.version.split()[0]
}

object sys {
    private class Console(private val fd: Int) : io.TextSink {
        override fun write(s: String): Int {
            put(fd, s.encode("utf-8", "replace"))
            return len(s)
        }

        override fun flush() {}

        override val buffer: IO =
            object : IO {
                override fun write(b: ByteArray): Int = b.size.also { put(fd, b) }
            }
    }

    var stdout: io.TextSink = Console(1)
    var stderr: io.TextSink = Console(2)

    val platform: String = systemName

    /** The Python whose library this is: it is what a server and a client call themselves. */
    val version = "3.14.3"
    var versionInfo: List<Int> = listOf(3, 14, 3)

    /** Java, or the program itself where there is none. */
    val executable: String by lazy { programWords()[0] }
    val origArgv: List<String> by lazy { programWords() }
    var argv: MutableList<String> = mutableListOf("")

    fun exit(code: Any? = null): Nothing = throw SystemExit(code)

    private val handled = Own<Throwable>()

    /** The error that is being handled, as far as it was said by [handling]. */
    fun exception(): Throwable? = handled.value

    /** Python knows by itself that it is in an `except`. Here it is said: who calls something that asks for [exception] does it in this. */
    fun <T> handling(error: Throwable, block: () -> T): T {
        val before = handled.value
        handled.value = error
        try {
            return block()
        } finally {
            handled.value = before
        }
    }

    fun say(text: String, file: Any? = null) {
        ((file ?: stdout) as io.TextSink).write(text)
    }

    /**
     * What Python itself does around a program: Ctrl-C is a KeyboardInterrupt, SIGTERM ends it at once, an error is told, threads that are no daemons are
     * waited for, and the program ends with the code that `sys.exit` was given. `fun main(words: Array<String>) = sys.main(words) { ... }`
     */
    fun main(words: Array<String> = emptyArray(), program: () -> Any?) {
        argv = (mutableListOf(argv[0]) + words).toMutableList()
        for (n in listOf(signal.SIGTERM, signal.SIGHUP)) suppress<OSError> { signal.signal(n, signal.SIG_DFL) }
        suppress<OSError> { signal.signal(signal.SIGINT, signal.defaultIntHandler) }
        val code = try {
            program()
            0
        } catch (e: SystemExit) {
            when (val c = e.code) {
                null -> 0
                is Int -> c
                is Boolean -> if (c) 1 else 0
                else -> 1.also { suppress<OSError> { print(c, file = stderr) } }
            }
        } catch (e: Throwable) {
            traceback.lastWords(e)
            if (e is KeyboardInterrupt) 130 else 1
        }
        for (t in threading.enumerate()) if (!t.daemon && t !== threading.mainThread()) t.join()
        leave(code)
    }
}

object gc {
    /**
     * To be said when something large is over, a scan for one. Not in Python, which gives back at once what nobody has any more: here it stays until somebody looks,
     * by itself for half a minute, and the next large thing comes on top. Waits for nothing: it is done a second later and beside the others, when whoever says
     * this has let go of everything too. Said again meanwhile, it is done once.
     */
    fun tidyUpSoon() = tidySoon()
}

object resource {
    val RLIMIT_NOFILE = if (systemName == "darwin") 8 else 7
    val RLIM_INFINITY: Long = if (systemName == "darwin") Long.MAX_VALUE else -1

    /** How many now, and how many at most. */
    fun getrlimit(resource: Int): Pair<Long, Long> {
        if (resource != RLIMIT_NOFILE) throw ValueError("invalid resource specified")
        return openFiles().let { (now, most) -> (now ?: RLIM_INFINITY) to (most ?: RLIM_INFINITY) }
    }

    /** With Java an OSError always: it has taken as many as it may have already. */
    fun setrlimit(resource: Int, limits: Pair<Number, Number>) {
        if (resource != RLIMIT_NOFILE) throw ValueError("invalid resource specified")
        setOpenFiles(limits.first.toLong(), limits.second.toLong())
    }
}

object fcntl {
    val LOCK_SH = 1
    val LOCK_EX = 2
    val LOCK_NB = 4
    val LOCK_UN = 8

    private val held = mutableListOf<Pair<Any, AutoCloseable>>()

    /** The two questions about a network interface: its IPv4 address and its flags. `arg` begins with its name, as in C's `struct ifreq`. */
    fun ioctl(fd: Int, request: Number, arg: ByteArray): ByteArray {
        if (fd < 0) throw ValueError("file descriptor cannot be a negative integer ($fd)")
        val name = arg.copyOf(minOf(16, arg.size)).takeWhile { it != 0.toByte() }.toByteArray().decode()
        val mac = systemName == "darwin"
        val it = interfaces().firstOrNull { it.name == name } ?: throw OSError(if (mac) 6 else 19, if (mac) "Device not configured" else "No such device")
        val said = arg.copyOf()
        when (request.toLong()) {
            0xC0206921L, 0x8915L -> {
                val ip = it.addresses.firstOrNull { a -> a.size == 4 } ?: throw socket.notOurs()
                ip.copyInto(said, 20)
            }
            0xC0206911L, 0x8913L -> {
                said[16] = it.flags.toByte()
                said[17] = (it.flags shr 8).toByte()
            }
            else -> throw OSError(25, "Inappropriate ioctl for device")
        }
        return said
    }

    /** `f`: an open file. Kept until the program ends, or given back with LOCK_UN. */
    fun flock(f: File, operation: Int) {
        if (operation and LOCK_UN != 0) {
            held.filter { it.first === f }.forEach { it.second.close() }
            held.removeAll { it.first === f }
            return
        }
        held.add(f to (lockFile(f.name, operation and LOCK_NB == 0) ?: throw BlockingIOError()))
    }
}
