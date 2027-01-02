/** What `paths` needs of the system. A file name is bytes there, and may be no UTF-8. */
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package base

import kotlin.concurrent.atomics.AtomicArray
import kotlinx.cinterop.*
import system.*

internal val isMac: Boolean = s_mac() == 1

/** The system's own words for what went wrong. */
internal fun wordsOf(number: Int): String {
    val known = number in 0 until KNOWN.size
    if (known) KNOWN.loadAt(number)?.let { return it }
    return ByteArray(256).let { b -> b.seen { s_words(number, it, b.size) }; b.untilZero().decodeToString() }.also { if (known) KNOWN.storeAt(number, it) }
}

private val KNOWN = AtomicArray<String?>(160) { null }

internal fun ByteArray.untilZero(from: Int = 0): ByteArray {
    var end = from
    while (end < size && this[end] != 0.toByte()) end++
    return copyOfRange(from, end)
}

/** A text as C has it: its bytes and a 0. */
internal fun cText(x: String): ByteArray {
    if ('\u0000' in x) throw ValueError("embedded null byte")
    val b = fs.fsencode(x)
    return b.copyOf(b.size + 1)
}

/** What a call of the system gave, below 0 what went wrong. */
internal fun told(given: Long, filename: String? = null): Long = if (given >= 0) given else throw (-given).toInt().let { errno.error(it, filename, wordsOf(it)) }

/** IndexError when `n` bytes from `from` on are not all in an array of `size`. */
internal fun within(size: Int, from: Int, n: Int) {
    if (from < 0 || n < 0 || n > size - from) throw IndexError("$n bytes from $from on are not in an array of $size")
}

/** A file, a pipe or a stream the program was started with. */
internal interface FileHandle {
    /** The system's number for it. */
    val number: Int?
    val seekable: Boolean

    /** 0 at the end. */
    fun read(into: ByteArray, at: Int, count: Int): Int

    fun write(from: ByteArray)

    var position: Long

    fun size(): Long

    /** Of the open file itself, whatever its name leads to by now. */
    fun stat(): stat_result?

    fun truncate(size: Long)

    fun sync()

    fun close()
}

internal object sysfiles {
    private class Opened(override val number: Int, override val seekable: Boolean, val name: String?) : FileHandle {
        override fun read(into: ByteArray, at: Int, count: Int): Int {
            within(into.size, at, count)
            if (count == 0) return 0
            if (!seekable) untilReadable(number)
            return told(into.usePinned { s_read(number, it.addressOf(at), count.toLong()) }, name).toInt()
        }

        override fun write(from: ByteArray) {
            var gone = 0
            while (gone < from.size) gone += told(from.usePinned { s_write(number, it.addressOf(gone), (from.size - gone).toLong()) }, name).toInt()
        }

        override var position: Long
            get() = told(s_seek(number, 0, 1), name)
            set(value) {
                told(s_seek(number, value, 0), name)
            }

        override fun size(): Long = if (seekable) stat().stSize else 0

        override fun stat(): stat_result = known { s_fstat(number, it) }

        override fun truncate(size: Long) {
            told(s_truncate(number, size), name)
        }

        override fun sync() {
            told(s_sync(number), name)
        }

        override fun close() {
            told(s_close(number), name)
        }
    }

    /** An error is thrown out here: each `finally` on its way would throw it once more. */
    private inline fun known(filename: String? = null, ask: (CPointer<LongVar>) -> Long): stat_result {
        var said = 0L
        val it = memScoped {
            val a = allocArray<LongVar>(10)
            said = ask(a)
            if (said < 0) null else stat_result(a[0].toInt(), a[1], a[2], a[3].toInt(), a[4].toInt(), a[5].toInt(), a[6], a[7], a[8], a[9])
        }
        if (it == null) told(said, filename)
        return it!!
    }

    /** One call that is told a path, and its answer. */
    private inline fun at(path: String, call: (CPointer<ByteVar>) -> Long): Long = told(cText(path).seen(call), path)

    fun list(path: String): List<String> =
        memScoped {
            val all = alloc<CPointerVar<ByteVar>>()
            val size = at(path) { s_list(it, all.ptr) }.toInt()
            val b = all.value!!.readBytes(size)
            s_free(all.value)
            val out = ArrayList<String>()
            var from = 0
            while (from < size) {
                var end = from
                while (b[end] != 0.toByte()) end++
                out.add(fs.fsdecode(b.copyOfRange(from, end)))
                from = end + 1
            }
            out
        }

    fun stat(path: String, follow: Boolean): stat_result = known(path) { cText(path).seen { p -> s_stat(p, if (follow) 1 else 0, it) } }

    /** What kind of file it is and who may do what with it (`st_mode`). -1: the system refuses, mostly as nothing is there. */
    fun mode(path: String, follow: Boolean): Int = cText(path).seen { s_mode(it, if (follow) 1 else 0) }

    fun open(path: String, read: Boolean, write: Boolean, create: Boolean, excl: Boolean, trunc: Boolean, append: Boolean, mode: Int, noLink: Boolean = false, noWait: Boolean = false): FileHandle {
        fun bit(on: Boolean, n: Int) = if (on) n else 0
        val how = bit(read, 1) or bit(write || append, 2) or bit(create, 4) or bit(excl, 8) or bit(trunc, 16) or bit(append, 32) or bit(noLink, 64) or bit(noWait, 128)
        val n = at(path) { s_open(it, how, mode) }.toInt()
        return Opened(n, s_seek(n, 0, 1) >= 0, path)
    }

    /** One of those the program was started with. */
    fun inherited(fd: Int): FileHandle = Opened(fd, s_seek(fd, 0, 1) >= 0, null)

    fun pipe(): Pair<FileHandle, FileHandle> = twoOf { s_pipe(it) }.let { (a, b) -> Opened(a, false, null) to Opened(b, false, null) }

    fun mkdir(path: String, mode: Int) {
        at(path) { s_mkdir(it, mode) }
    }

    /** A file or an empty folder. */
    fun delete(path: String) {
        val folder = if (base.stat.S_ISDIR(stat(path, false).stMode)) 1 else 0
        at(path) { s_remove(it, folder) }
    }

    /** rename(2). */
    fun rename(src: String, dst: String) {
        cText(dst).seen { to -> at(src) { s_rename(it, to) } }
    }

    fun link(src: String, dst: String) {
        cText(dst).seen { to -> at(src) { s_link(it, to) } }
    }

    fun symlink(target: String, at: String) {
        cText(target).seen { what -> this.at(at) { s_symlink(what, it) } }
    }

    fun readlink(path: String): String {
        val b = ByteArray(8192)
        val n = b.seen { to -> at(path) { s_readlink(it, to, b.size.toLong()) } }.toInt()
        if (n >= b.size) throw errno.error(errno.ENAMETOOLONG, path)
        return fs.fsdecode(b.copyOf(n))
    }

    fun chmod(path: String, mode: Int) {
        at(path) { s_chmod(it, mode) }
    }

    fun chown(path: String, uid: Int, gid: Int) {
        at(path) { s_chown(it, uid, gid) }
    }

    fun umask(mask: Int): Int = s_umask(mask)

    fun utime(path: String, atimeNs: Long, mtimeNs: Long) {
        at(path) { s_utime(it, atimeNs, mtimeNs) }
    }

    fun access(path: String, read: Boolean, write: Boolean, execute: Boolean): Boolean =
        cText(path).seen { s_access(it, (if (read) 4 else 0) or (if (write) 2 else 0) or (if (execute) 1 else 0)) } == 0L

    /** Total, free for root too, free for this user. */
    fun space(path: String): Triple<Long, Long, Long> =
        memScoped {
            val three = allocArray<LongVar>(3)
            at(path) { s_space(it, three) }
            Triple(three[0], three[1], three[2])
        }

    fun environment(): MutableMap<String, String> {
        val all = LinkedHashMap<String, String>()
        var n = 0
        while (true) {
            val (name, sign, value) = fs.fsdecode(bytesAt(s_environ(n++) ?: break)).partition("=")
            if (sign.isNotEmpty()) all.getOrPut(name) { value }
        }
        return SharedMap(all)
    }

    fun cwd(): String = written { to, size -> s_cwd(to, size) }

    fun home(): String = written { to, size -> s_user(1, to, size) }

    fun userName(): String = written { to, size -> s_user(0, to, size) }

    fun uid(): Long = s_uid()

    fun gid(): Long = s_gid()

    fun pid(): Long = s_pid().toLong()

    fun cpuCount(): Int = s_cpus()

    /** How busy the machine was in the last 1, 5 and 15 minutes. */
    fun loadavg(): Triple<Double, Double, Double> =
        memScoped {
            val three = allocArray<DoubleVar>(3)
            if (s_loads(three) != 3) throw OSError("Load averages are unobtainable")
            Triple(three[0], three[1], three[2])
        }

    fun getpriority(pid: Int): Int =
        memScoped {
            val n = alloc<IntVar>()
            told(s_priority(pid, n.ptr))
            n.value
        }

    fun setpriority(which: Int, who: Int, priority: Int) {
        told(s_prioritize(which, who, priority))
    }

    fun kill(pid: Int, sig: Int) {
        told(s_kill(pid, sig))
    }

    fun killpg(pgid: Int, sig: Int) {
        told(s_killpg(pgid, sig))
    }

    /** The program that ended, 0 when none has yet, and its status as C has it. */
    fun waitpid(pid: Int, options: Int): Pair<Int, Int> =
        memScoped {
            val status = alloc<IntVar>()
            told(s_waitpid(pid, options, status.ptr)).toInt() to status.value
        }

    /** Runs a program to its end: its answer and what it said. */
    fun run(words: List<String>): Pair<Int, String> {
        val it = Child(words, null, os.environ, subprocess.DEVNULL, subprocess.PIPE, subprocess.STDOUT)
        val said = ByteSink()
        val piece = ByteArray(8192)
        while (true) {
            val n = it.read(1, piece)
            if (n == 0) break
            said.write(piece, 0, n)
        }
        it.close(1)
        return it.code(-1)!! to said.bytes().decodeToString()
    }

    /** This program is that one from now on. Comes back only when it cannot. */
    fun become(words: List<String>, environment: Map<String, String>) {
        memScoped { at(words[0]) { s_exec(it, texts(words), texts(environment.map { "${it.key}=${it.value}" })) } }
    }
}

internal fun bytesAt(x: CPointer<ByteVar>): ByteArray {
    var n = 0
    while (x[n] != 0.toByte()) n++
    return x.readBytes(n)
}

/** Two numbers that a call fills in. */
internal inline fun twoOf(ask: (CPointer<IntVar>) -> Long): Pair<Int, Int> =
    memScoped {
        val two = allocArray<IntVar>(2)
        told(ask(two))
        two[0] to two[1]
    }

/** A text that a call writes, and how long it is. */
internal inline fun written(call: (CPointer<ByteVar>, Long) -> Long): String {
    val b = ByteArray(4096)
    val n = told(b.seen { call(it, b.size.toLong()) })
    if (n >= b.size) throw errno.error(errno.ENAMETOOLONG)
    return fs.fsdecode(b.copyOf(n.toInt()))
}

/** Several texts as C has them: one after the other, and nothing behind the last one. */
internal fun MemScope.texts(all: List<String>): CPointer<CPointerVar<ByteVar>> {
    val out = allocArray<CPointerVar<ByteVar>>(all.size + 1)
    for ((i, x) in all.withIndex()) {
        val b = cText(x)
        out[i] = allocArray<ByteVar>(b.size).also { to -> for (k in b.indices) to[k] = b[k] }
    }
    out[all.size] = null
    return out
}
