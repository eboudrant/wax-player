/** What `paths` needs of the system, through Java. */
package base

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.NotLinkException
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant

internal val isMac: Boolean = System.getProperty("os.name").startsWith("Mac")

/** A file, a pipe or a stream the program was started with. */
internal interface FileHandle {
    val seekable: Boolean

    /** The system's own number for it, where that is known: Java does not tell it. */
    val number: Int? get() = null

    /** 0 at the end. */
    fun read(into: ByteArray, at: Int, count: Int): Int

    fun write(from: ByteArray)

    var position: Long

    fun size(): Long

    /** Of the open file itself. Null: Java does not tell it. */
    fun stat(): stat_result? = null

    fun truncate(size: Long)

    fun sync()

    fun close()
}

internal object sysfiles {
    /** What Java threw, as an OSError with its number. */
    private fun of(e: Throwable, filename: String?): OSError {
        if (e is OSError) return e
        val reason = (e as? FileSystemException)?.reason ?: e.message ?: ""
        val known = errno.numberOf(reason)
        val n =
            when (e) {
                is NoSuchFileException -> errno.ENOENT
                is FileAlreadyExistsException -> errno.EEXIST
                is AccessDeniedException -> known ?: errno.EACCES
                is DirectoryNotEmptyException -> errno.ENOTEMPTY
                is NotDirectoryException -> errno.ENOTDIR
                is NotLinkException -> errno.EINVAL
                is AtomicMoveNotSupportedException -> errno.EXDEV
                is java.io.FileNotFoundException -> known ?: errno.ENOENT
                is java.nio.channels.ClosedChannelException -> throw ValueError("I/O operation on closed file.")
                is java.nio.channels.NonReadableChannelException, is java.nio.channels.NonWritableChannelException -> errno.EBADF
                else -> known
            }
        return if (n == null) OSError(errno.EIO, reason.ifEmpty { e.javaClass.simpleName }, filename) else errno.error(n, filename)
    }

    /** Everything of Java's that refuses, comes out as ours. */
    private fun <T> safely(filename: String?, work: () -> T): T =
        try {
            work()
        } catch (e: java.io.IOException) {
            throw of(e, filename)
        } catch (e: java.io.UncheckedIOException) {
            throw of(e.cause!!, filename)
        } catch (e: java.nio.file.DirectoryIteratorException) {
            throw of(e.cause!!, filename)
        } catch (e: java.nio.file.InvalidPathException) {
            throw ValueError("embedded null byte")
        } catch (e: SecurityException) {
            throw errno.error(errno.EACCES, filename)
        }

    /** The name of a file that a listing gave, as Python would have it: its own bytes, also those that are no UTF-8. */
    private fun name(p: java.nio.file.Path): String {
        val quick = p.fileName.toString()
        if (quick.all { it < '\u0080' } && '\ufffd' !in quick) return quick
        val raw = p.toUri().rawPath.trimEnd('/').substringAfterLast('/')
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%') {
                out.write(raw.substring(i + 1, i + 3).toInt(16))
                i += 3
            } else {
                out.write(raw[i++].code)
            }
        }
        return fs.fsdecode(out.toByteArray())
    }

    private fun nio(path: String): java.nio.file.Path {
        if (path.isEmpty()) throw errno.error(errno.ENOENT, path)
        if ('\u0000' in path) throw ValueError("embedded null byte")
        if (!fs.halves(path)) return safely(path) { Paths.get(path) }
        var at = Paths.get(if (path.startsWith("/")) "/" else "")
        for (part in path.split('/').filter { it.isNotEmpty() }) {
            at =
                if (!fs.halves(part)) {
                    at.resolve(part)
                } else {
                    safely(path) { Files.newDirectoryStream(if (at.toString().isEmpty()) Paths.get(".") else at).use { all -> all.firstOrNull { name(it) == part } } }
                        ?.let { at.resolve(it.fileName) } ?: throw errno.error(errno.ENOENT, path)
                }
        }
        return at
    }

    fun list(path: String): List<String> = safely(path) { Files.newDirectoryStream(nio(path)).use { all -> all.map { name(it) } } }

    private fun nanos(t: Any?): Long = (t as FileTime).toInstant().let { it.epochSecond * 1_000_000_000L + it.nano }

    fun stat(path: String, follow: Boolean): stat_result {
        val at = nio(path)
        return safely(path) {
            val how = if (follow) arrayOf() else arrayOf(LinkOption.NOFOLLOW_LINKS)
            val a = Files.readAttributes(at, "unix:mode,ino,dev,nlink,uid,gid,size,lastAccessTime,lastModifiedTime,ctime", *how)
            stat_result(
                a["mode"] as Int, a["ino"] as Long, a["dev"] as Long, a["nlink"] as Int, a["uid"] as Int, a["gid"] as Int, a["size"] as Long,
                nanos(a["lastAccessTime"]), nanos(a["lastModifiedTime"]), nanos(a["ctime"]),
            )
        }
    }

    /** What kind of file it is and who may do what with it (`st_mode`). -1: the system refuses, mostly as nothing is there. */
    fun mode(path: String, follow: Boolean): Int =
        try {
            stat(path, follow).stMode
        } catch (e: OSError) {
            -1
        }

    private fun permissions(mode: Int): MutableSet<PosixFilePermission> = PosixFilePermission.values().filterIndexed { n, _ -> mode and (256 shr n) != 0 }.toMutableSet()

    private fun asAttribute(mode: Int) = PosixFilePermissions.asFileAttribute(permissions(mode and 511))

    private class OfChannel(val channel: FileChannel, val name: String) : FileHandle {
        override val seekable = true

        override fun read(into: ByteArray, at: Int, count: Int): Int = safely(name) { maxOf(0, channel.read(ByteBuffer.wrap(into, at, count))) }

        override fun write(from: ByteArray) =
            safely(name) {
                val buffer = ByteBuffer.wrap(from)
                while (buffer.hasRemaining()) channel.write(buffer)
            }

        override var position: Long
            get() = safely(name) { channel.position() }
            set(value) {
                safely(name) { channel.position(value) }
            }

        override fun size(): Long = safely(name) { channel.size() }

        override fun truncate(size: Long) {
            safely(name) { channel.truncate(size) }
        }

        override fun sync() = safely(name) { channel.force(true) }

        override fun close() = safely(name) { channel.close() }
    }

    private class OfStreams(val input: java.io.InputStream?, val output: java.io.OutputStream?) : FileHandle {
        override val seekable = false

        override fun read(into: ByteArray, at: Int, count: Int): Int = safely(null) { maxOf(0, (input ?: throw errno.error(errno.EBADF)).read(into, at, count)) }

        override fun write(from: ByteArray) =
            safely(null) {
                val to = output ?: throw errno.error(errno.EBADF)
                to.write(from)
                to.flush()
            }

        override var position: Long
            get() = throw OSError(29, "Illegal seek")
            set(value) = throw OSError(29, "Illegal seek")

        override fun size(): Long = 0

        override fun truncate(size: Long) = throw errno.error(errno.EINVAL)

        override fun sync() = throw errno.error(errno.EINVAL)

        override fun close() =
            safely(null) {
                input?.close()
                output?.close()
                Unit
            }
    }

    fun open(path: String, read: Boolean, write: Boolean, create: Boolean, excl: Boolean, trunc: Boolean, append: Boolean, mode: Int, noLink: Boolean = false, noWait: Boolean = false): FileHandle {
        val how = mutableSetOf<java.nio.file.OpenOption>()
        if (read) how.add(StandardOpenOption.READ)
        if (write || append) how.add(StandardOpenOption.WRITE)
        if (excl) how.add(StandardOpenOption.CREATE_NEW) else if (create) how.add(StandardOpenOption.CREATE)
        if (trunc) how.add(StandardOpenOption.TRUNCATE_EXISTING)
        if (append) how.add(StandardOpenOption.APPEND)
        if (noLink) how.add(LinkOption.NOFOLLOW_LINKS)
        val at = nio(path)
        if ((write || append) && Files.isDirectory(at)) throw errno.error(errno.EISDIR, path)
        // Java can only wait for a pipe: what is there and no plain file is not opened
        if (noWait && Files.exists(at, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS)) throw errno.error(errno.EINVAL, path)
        return OfChannel(safely(path) { FileChannel.open(at, how, asAttribute(mode)) }, path)
    }

    /** One of those the program was started with. */
    fun inherited(fd: Int): FileHandle {
        if (fd == 0) return OfStreams(System.`in`, null)
        if (fd == 1) return OfStreams(null, System.out)
        if (fd == 2) return OfStreams(null, System.err)
        return OfStreams(null, safely(null) { java.io.FileOutputStream("/dev/fd/$fd") })
    }

    fun pipe(): Pair<FileHandle, FileHandle> {
        val p = safely(null) { java.nio.channels.Pipe.open() }
        return OfStreams(java.nio.channels.Channels.newInputStream(p.source()), null) to OfStreams(null, java.nio.channels.Channels.newOutputStream(p.sink()))
    }

    fun mkdir(path: String, mode: Int) {
        val at = nio(path)
        safely(path) { Files.createDirectory(at, asAttribute(mode)) }
    }

    /** A file or an empty folder. */
    fun delete(path: String) {
        val at = nio(path)
        safely(path) { Files.delete(at) }
    }

    /** rename(2). */
    fun rename(src: String, dst: String) {
        val a = nio(src)
        val b = nio(dst)
        safely(src) { Files.move(a, b, StandardCopyOption.ATOMIC_MOVE) }
    }

    fun link(src: String, dst: String) {
        safely(src) { Files.createLink(nio(dst), nio(src)) }
    }

    fun symlink(target: String, at: String) {
        safely(at) { Files.createSymbolicLink(nio(at), Paths.get(target)) }
    }

    fun readlink(path: String): String = safely(path) { Files.readSymbolicLink(nio(path)).toString() }

    fun chmod(path: String, mode: Int) {
        safely(path) { Files.setAttribute(nio(path), "unix:mode", mode) }
    }

    fun utime(path: String, atimeNs: Long, mtimeNs: Long) {
        fun time(ns: Long) = FileTime.from(Instant.ofEpochSecond(0, ns))
        safely(path) { Files.getFileAttributeView(nio(path), BasicFileAttributeView::class.java).setTimes(time(mtimeNs), time(atimeNs), null) }
    }

    fun access(path: String, read: Boolean, write: Boolean, execute: Boolean): Boolean {
        val p =
            try {
                nio(path)
            } catch (e: OSError) {
                return false
            }
        return Files.exists(p) && (!read || Files.isReadable(p)) && (!write || Files.isWritable(p)) && (!execute || Files.isExecutable(p))
    }

    /** Total, free for root too, free for this user. */
    fun space(path: String): Triple<Long, Long, Long> {
        val at = nio(path)
        return safely(path) { Files.getFileStore(at).let { Triple(it.totalSpace, it.unallocatedSpace, it.usableSpace) } }
    }

    fun environment(): MutableMap<String, String> = java.util.Collections.synchronizedMap(LinkedHashMap(System.getenv()))

    fun cwd(): String = System.getProperty("user.dir")

    fun home(): String = System.getProperty("user.home")

    fun userName(): String = System.getProperty("user.name")

    private val user by lazy { com.sun.security.auth.module.UnixSystem() }

    fun uid(): Long = user.uid

    fun gid(): Long = user.gid

    fun pid(): Long = ProcessHandle.current().pid()

    fun cpuCount(): Int = Runtime.getRuntime().availableProcessors()

    /** Runs a program to its end: its answer and what it said. */
    fun run(words: List<String>): Pair<Int, String> =
        safely(words[0]) {
            val p = ProcessBuilder(words).redirectErrorStream(true).start()
            val said = p.inputStream.readBytes().decodeToString()
            p.waitFor() to said
        }

    private fun command(vararg words: String): String {
        val (status, said) = run(words.toList())
        if (status != 0) throw OSError(errno.EPERM, said.trim())
        return said
    }

    fun getpriority(pid: Int): Int = command("/bin/ps", "-o", "nice=", "-p", pid.toString()).trim().toInt()

    fun setpriority(which: Int, who: Int, priority: Int) {
        command("/usr/bin/env", "renice", "-n", priority.toString(), "-p", who.toString())
    }

    fun loadavg(): Triple<Double, Double, Double> {
        val said = if (isMac) command("/usr/sbin/sysctl", "-n", "vm.loadavg") else runCatching { java.io.File("/proc/loadavg").readText() }.getOrDefault("")
        val n = said.split(Regex("[^0-9.]+")).filter { it.isNotEmpty() }.map { it.toDouble() }
        if (n.size < 3) throw OSError("Load averages are unobtainable")
        return Triple(n[0], n[1], n[2])
    }

    private fun signal(to: String, sig: Int) {
        val (status, said) = run(listOf("/bin/kill", "-$sig", "--", to))
        if (status == 0) return
        throw errno.error(if ("o such process" in said) errno.ESRCH else if ("not permitted" in said) errno.EPERM else errno.EINVAL)
    }

    fun kill(pid: Int, sig: Int) = signal(pid.toString(), sig)

    fun killpg(pgid: Int, sig: Int) = signal("-$pgid", sig)

    /** Java waits for its children itself: none is left. */
    fun waitpid(pid: Int, options: Int): Pair<Int, Int> = throw errno.error(errno.ECHILD)

    fun chown(path: String, uid: Int, gid: Int) =
        safely(path) {
            if (uid != -1) Files.setAttribute(nio(path), "unix:uid", uid)
            if (gid != -1) Files.setAttribute(nio(path), "unix:gid", gid)
        }

    /** Java cannot change it: it is an error, unless it is this one already. */
    fun umask(mask: Int): Int {
        val now = run(listOf("/bin/sh", "-c", "umask")).second.trim().toInt(8)
        return if (now == mask) now else throw errno.error(errno.ENOTSUP)
    }

    fun become(words: List<String>, environment: Map<String, String>) {
        gone = true
        Line.closeAll()
        val p = safely(words[0]) { ProcessBuilder(words).inheritIO().also { it.environment().clear(); it.environment().putAll(environment) }.start() }
        Runtime.getRuntime().halt(p.waitFor())
    }
}
