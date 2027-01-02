/** What `sys`, `signal`, `atexit` and `resource` need of the system, through Java. */
package base

/** "darwin" or "linux". */
internal val systemName: String = System.getProperty("os.name").let { if (it.startsWith("Mac")) "darwin" else it.lowercase() }

private val out = java.io.FileOutputStream(java.io.FileDescriptor.out)
private val err = java.io.FileOutputStream(java.io.FileDescriptor.err)

/** Onto what the program says (1) or what goes wrong (2), at once. */
internal fun put(fd: Int, b: ByteArray) {
    try {
        (if (fd == 2) err else out).write(b)
    } catch (e: java.io.IOException) {
        throw if ("Broken pipe" in (e.message ?: "")) BrokenPipeError() else OSError(5, e.message)
    }
}

/** The program that runs this, and all the words it was started with, itself the first. */
internal fun programWords(): List<String> {
    val it = ProcessHandle.current().info()
    return listOf(it.command().orElse("${System.getProperty("java.home")}/bin/java")) + it.arguments().orElse(emptyArray<String>())
}

/** Another program is taking this one's place ([sysfiles.become]): nothing here ends it any more. */
@Volatile internal var gone = false

internal fun leave(code: Int): Nothing {
    while (gone) Thread.sleep(1000)
    Runtime.getRuntime().exit(code)
    throw Error() // never
}

/** Once the program ends, whatever ends it, but for a kill. */
internal fun atEnd(work: () -> Unit) = Runtime.getRuntime().addShutdownHook(Thread(work))

/** What happens when this signal comes: `act`, on a thread beside the others, or nothing (`ignore`), or what the system does. */
internal fun onSignal(number: Int, ignore: Boolean, act: (() -> Unit)?) {
    val name = mapOf(1 to "HUP", 2 to "INT", 13 to "PIPE", 15 to "TERM")[number] ?: throw ValueError("signal number out of range")
    val none = if (ignore) sun.misc.SignalHandler.SIG_IGN else sun.misc.SignalHandler.SIG_DFL
    try {
        sun.misc.Signal.handle(sun.misc.Signal(name), if (act == null) none else sun.misc.SignalHandler { act() })
    } catch (e: IllegalArgumentException) { // Java was told to leave this one alone
        throw OSError(22, "Invalid argument")
    }
}

/** How many files and connections may be open now, and how many at most. Null: no end. */
internal fun openFiles(): Pair<Long?, Long?> {
    try {
        val said = ProcessBuilder("/bin/sh", "-c", "ulimit -Sn; ulimit -Hn").start().inputStream.use { String(it.readAllBytes()) }.lines()
        return said[0].toLongOrNull() to said[1].toLongOrNull()
    } catch (e: java.io.IOException) {
        throw OSError(5, e.message)
    }
}

/** Java asks for as many as it may have when it starts, and cannot change it later. */
internal fun setOpenFiles(now: Long, most: Long): Unit = throw OSError(1, "Operation not permitted")

/** Takes a file for this program alone. Null: another one has it. What it gives is to be kept: gone, the file is free again. */
internal fun lockFile(path: String, wait: Boolean): AutoCloseable? {
    try {
        val channel = java.nio.channels.FileChannel.open(java.nio.file.Path.of(path), java.nio.file.StandardOpenOption.WRITE)
        val lock = try {
            if (wait) channel.lock() else channel.tryLock()
        } catch (e: java.nio.channels.OverlappingFileLockException) {
            null
        }
        if (lock == null) channel.close()
        return if (lock == null) null else channel
    } catch (e: java.io.IOException) {
        throw OSError(5, e.message)
    }
}

private val cleaner = java.lang.ref.Cleaner.create()

/** Does `work` some time after nobody has `what` any more. `work` may not hold it itself. `what` is to keep what this gives: without Java it hangs on that. */
internal fun whenDropped(what: Any, work: () -> Unit): Any = cleaner.register(what, work)

/** Java looks by itself. */
internal fun tidySoon() {}
