/** Programs that are started, through Java. */
package base

import java.util.concurrent.TimeUnit

/**
 * @param stdin what it reads, as `stdout` and `stderr` what it says: [subprocess.PIPE] to have it here, [subprocess.DEVNULL], null for where ours goes, or a
 *   file's name to add to. `stderr` also [subprocess.STDOUT].
 * @param way nothing of it can be done with Java: anything asked for here is an OSError.
 */
internal class Child(args: List<String>, cwd: String?, env: Map<String, String>, stdin: Any?, stdout: Any?, stderr: Any?, way: Way = Way()) {
    private val process: Process

    init {
        // never as ourselves instead
        val plain = way.user == null && way.group == null && way.extraGroups == null && way.passFds.isEmpty() && !way.startNewSession
        if (!plain) throw errno.error(errno.ENOTSUP)
        // Java looks for the program where its own PATH says, not in the one the program is to have
        val elsewhere = '/' !in args[0] && env["PATH"] != System.getenv("PATH")
        val first = if (elsewhere) shutil.which(args[0], path = env["PATH"] ?: os.defpath) ?: throw FileNotFoundError(filename = args[0]) else args[0]
        val b = ProcessBuilder(listOf(first) + args.drop(1))
        if (cwd != null) b.directory(java.io.File(cwd))
        b.environment().clear()
        try {
            b.environment().putAll(env)
            b.redirectInput(way(stdin, true)).redirectOutput(way(stdout, false))
            if (stderr == subprocess.STDOUT) b.redirectErrorStream(true) else b.redirectError(way(stderr, false))
            process = b.start()
        } catch (e: java.io.IOException) {
            // "error=2, No such file or directory", and since some version "error: 2 (No such file or directory)"
            val (n, words) = Regex("""error(?:=|: )(\d+),? \(?([^()]*)""").find(e.message ?: "")?.destructured ?: throw OSError(5, e.message)
            throw errno.error(n.toInt(), if (cwd != null && !java.io.File(cwd).isDirectory) cwd else args[0], words.trim())
        } catch (e: IllegalArgumentException) {
            throw ValueError("embedded null byte")
        }
    }

    private fun way(x: Any?, input: Boolean): ProcessBuilder.Redirect =
        when (x) {
            null -> ProcessBuilder.Redirect.INHERIT
            subprocess.PIPE -> ProcessBuilder.Redirect.PIPE
            subprocess.DEVNULL -> if (input) ProcessBuilder.Redirect.from(java.io.File("/dev/null")) else ProcessBuilder.Redirect.DISCARD
            else -> java.io.File(x.toString()).let { if (input) ProcessBuilder.Redirect.from(it) else ProcessBuilder.Redirect.appendTo(it) }
        }

    val pid: Int = process.pid().toInt()

    /**
     * How it ended, below 0 by which signal. Null: it runs still after `nanos` (below 0: waited for without end), or [wakeMain] was called.
     *
     * Java gives 128 and the signal's number in one. So a program that says 129 to 159 itself cannot be told from one that a signal ended.
     */
    fun code(nanos: Long): Int? {
        try {
            if (nanos < 0) process.waitFor() else if (!process.waitFor(nanos, TimeUnit.NANOSECONDS)) return null
        } catch (e: InterruptedException) {
            return null
        }
        return process.exitValue().let { if (it in 129..159) 128 - it else it }
    }

    /** Java's own `destroy` would close the pipes too, with what is still in them. */
    fun end(atOnce: Boolean) {
        val it = process.toHandle()
        if (atOnce) it.destroyForcibly() else it.destroy()
    }

    /** What it says (1) or what goes wrong (2): how many bytes came, 0 at the end. */
    fun read(from: Int, into: ByteArray): Int = ours { maxOf(0, (if (from == 2) process.errorStream else process.inputStream).read(into)) }

    fun write(b: ByteArray) = ours { process.outputStream.run { write(b); flush() } }

    fun close(which: Int) =
        ours {
            when (which) {
                0 -> process.outputStream.close()
                1 -> process.inputStream.close()
                else -> process.errorStream.close()
            }
        }

    private inline fun <T> ours(work: () -> T): T =
        try {
            work()
        } catch (e: java.io.IOException) {
            throw if (e.message == "Broken pipe" || e.message == "Stream closed") BrokenPipeError() else OSError(5, e.message)
        }
}
