/** Programs that are started: with fork and exec, in Python's order of steps (`s_spawn` in `system.def`). */
package base

import kotlinx.cinterop.*
import system.*

/**
 * @param stdin what it reads, as `stdout` and `stderr` what it says: [subprocess.PIPE] to have it here, [subprocess.DEVNULL], null for where ours goes, or a
 *   file's name to add to. `stderr` also [subprocess.STDOUT].
 */
internal class Child(args: List<String>, cwd: String?, env: Map<String, String>, stdin: Any?, stdout: Any?, stderr: Any?, way: Way = Way()) {
    private val guard = Guard()

    /** Our ends of the pipes: what it reads, what it says, what goes wrong. Each is open until [close]. */
    private val ends = arrayOfNulls<OpenNumber>(3)
    private var ended: Int? = null
    val pid: Int

    init {
        if (args.isEmpty()) throw IndexError("list index out of range")
        if ((listOfNotNull(way.user, way.group) + way.extraGroups.orEmpty()).any { it < 0 }) throw ValueError("a user's or a group's number cannot be below 0")
        if (way.passFds.any { it < 0 }) throw ValueError("bad value(s) in fds_to_keep")
        val theirs = mutableListOf<Int>()
        fun end(x: Any?, which: Int): Int {
            if (x == null) return -1
            if (x == subprocess.PIPE) {
                val (from, to) = twoOf { s_pipe(it) }
                ends[which] = OpenNumber(if (which == 0) to else from)
                return (if (which == 0) from else to).also { theirs.add(it) }
            }
            val name = if (x == subprocess.DEVNULL) "/dev/null" else x.toString()
            val how = if (which == 0) 1 else if (x == subprocess.DEVNULL) 2 else 2 or 4 or 32
            return told(cText(name).seen { s_open(it, how, 438) }, name).toInt().also { theirs.add(it) }
        }
        var made = -1
        try {
            val input = end(stdin, 0)
            val said = end(stdout, 1)
            val wrong = if (stderr == subprocess.STDOUT) (if (said < 0) 1 else said) else end(stderr, 2)
            if (env.keys.any { it.isEmpty() || '=' in it }) throw ValueError("illegal environment variable name")
            val places = if ('/' in args[0]) listOf(args[0]) else (env["PATH"] ?: os.defpath).split(':').map { os.path.join(it, args[0]) }
            val groups = way.extraGroups?.toIntArray()
            val stays = way.passFds.toIntArray()
            val (got, where) = start(places, args, env, cwd) { p, w, e, at, where ->
                (groups ?: IntArray(0)).plus(0).usePinned { g ->
                    stays.plus(0).usePinned { k ->
                        s_spawn(
                            p, w, e, at, input, said, wrong, if (way.startNewSession) 1 else 0, way.user ?: -1, way.group ?: -1, g.addressOf(0), groups?.size ?: -1,
                            k.addressOf(0), stays.size, where,
                        )
                    }
                }
            }
            told(got, when (where) { 0 -> args[0]; 1 -> cwd; else -> null })
            made = got.toInt()
        } finally {
            theirs.forEach { s_close(it) }
            if (made < 0) for (n in 0..2) close(n)
        }
        pid = made
    }

    private inline fun start(
        places: List<String>, args: List<String>, env: Map<String, String>, cwd: String?,
        call: (CPointer<CPointerVar<ByteVar>>, CPointer<CPointerVar<ByteVar>>, CPointer<CPointerVar<ByteVar>>, CPointer<ByteVar>?, CPointer<IntVar>) -> Long,
    ): Pair<Long, Int> =
        memScoped {
            val where = alloc<IntVar>()
            val at = cwd?.let { x -> cText(x).let { b -> allocArray<ByteVar>(b.size).also { to -> for (i in b.indices) to[i] = b[i] } } }
            call(texts(places), texts(args), texts(env.map { "${it.key}=${it.value}" }), at, where.ptr) to where.value
        }

    private fun look(): Int? =
        guard.hold {
            ended ?: memScoped {
                val status = alloc<IntVar>()
                val n = s_waitpid(pid, s_nohang(), status.ptr)
                // -10: somebody else took its answer. Python says 0 then too
                if (n == pid.toLong()) s_code(status.value) else if (n == -10L) 0 else null
            }?.also { ended = it }
        }

    /** How it ended, below 0 by which signal. Null: it runs still after `nanos` (below 0: waited for without end), or [wakeMain] was called. */
    fun code(nanos: Long): Int? {
        look()?.let { return it }
        if (nanos == 0L) return null
        val call = callOfMain()
        if (nanos < 0 && call == null) {
            s_ended(pid)
            return look()
        }
        // the system cannot wait for it with an end: it is asked again and again, at first often
        val end = if (nanos < 0) null else nanos() + nanos
        var pause = 500_000L
        while (true) {
            val left = if (end == null) pause else minOf(pause, end - nanos())
            if (left <= 0) return look()
            if (call == null) s_pause(left) else if (look(intArrayOf(call.number), intArrayOf(1), left)[0] != 0 && call.taken()) return look()
            look()?.let { return it }
            pause = minOf(pause * 2, 50_000_000L)
        }
    }

    fun end(atOnce: Boolean) {
        guard.hold {
            val said = if (ended == null) s_kill(pid, if (atOnce) 9 else 15) else 0
            if (said != -3L) told(said) // 3: it is gone already
        }
    }

    private fun number(which: Int): OpenNumber = ends[which] ?: throw OSError(9, "Bad file descriptor")

    /** What it says (1) or what goes wrong (2): how many bytes came, 0 at the end. */
    fun read(from: Int, into: ByteArray): Int =
        number(from).with { n ->
            untilReadable(n)
            told(into.seen { s_read(n, it, into.size.toLong()) }).toInt()
        }

    /** After each piece it may be closed. */
    fun write(b: ByteArray) {
        var gone = 0
        while (gone < b.size) gone += number(0).with { n -> told(b.usePinned { s_write(n, it.addressOf(gone), (b.size - gone).toLong()) }) }.toInt()
    }

    /** Who reads or writes there at this moment ends that first. */
    fun close(which: Int) {
        ends[which]?.close()
    }
}
