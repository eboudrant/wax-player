/**
 * Python's `pathlib`, `os`, `shutil`, `tempfile`, `stat`, `errno`, `io` and the files that `open` gives.
 *
 * A file name that is not valid UTF-8 is a text with half signs (surrogateescape), as in Python. Java keeps such a name's bytes only in a
 * `java.nio.file.Path` that it was given by a listing: [fs.nio] finds it there again. A new file of such a name cannot be made.
 */
package base

object errno {
    val EPERM = 1
    val ENOENT = 2
    val ESRCH = 3
    val EIO = 5
    val EBADF = 9
    val ECHILD = 10
    val EACCES = 13
    val EEXIST = 17
    val EXDEV = 18
    val ENOTDIR = 20
    val EISDIR = 21
    val EINVAL = 22
    val EMFILE = 24
    val ENOSPC = 28
    val EROFS = 30
    val EPIPE = 32
    val ENOTEMPTY = if (isMac) 66 else 39
    val ENAMETOOLONG = if (isMac) 63 else 36
    val ELOOP = if (isMac) 62 else 40
    val EDQUOT = if (isMac) 69 else 122
    val ENOTSUP = if (isMac) 45 else 95
    val EILSEQ = if (isMac) 92 else 84
    val EADDRINUSE = if (isMac) 48 else 98
    val ECONNRESET = if (isMac) 54 else 104
    val ETIMEDOUT = if (isMac) 60 else 110
    val ECONNREFUSED = if (isMac) 61 else 111

    private val WORDS =
        mapOf(
            ESRCH to "No such process", ECHILD to "No child processes",
            EPERM to "Operation not permitted", ENOENT to "No such file or directory", EIO to "Input/output error", EBADF to "Bad file descriptor",
            EACCES to "Permission denied", EEXIST to "File exists", EXDEV to "Cross-device link", ENOTDIR to "Not a directory", EISDIR to "Is a directory",
            EINVAL to "Invalid argument", EMFILE to "Too many open files", ENOSPC to "No space left on device", EROFS to "Read-only file system",
            EPIPE to "Broken pipe", ENOTEMPTY to "Directory not empty", ENAMETOOLONG to "File name too long",
            ELOOP to "Too many levels of symbolic links", EDQUOT to if (isMac) "Disc quota exceeded" else "Disk quota exceeded",
            ENOTSUP to "Operation not supported", EILSEQ to "Illegal byte sequence",
        )

    fun strerror(n: Int): String = WORDS[n] ?: "Unknown error: $n"

    /** The error Python raises for this number. */
    fun error(n: Int, filename: String? = null, words: String = strerror(n)): OSError =
        when (n) {
            ENOENT -> FileNotFoundError(n, words, filename)
            ESRCH -> ProcessLookupError(n, words, filename)
            ECHILD -> ChildProcessError(n, words, filename)
            EEXIST -> FileExistsError(n, words, filename)
            EACCES, EPERM -> PermissionError(n, words, filename)
            ENOTDIR -> NotADirectoryError(n, words, filename)
            EISDIR -> IsADirectoryError(n, words, filename)
            EPIPE -> BrokenPipeError(words)
            ECONNRESET -> ConnectionResetError(words)
            ECONNREFUSED -> ConnectionRefusedError(words)
            else -> OSError(n, words, filename)
        }

    fun numberOf(words: String): Int? = WORDS.entries.firstOrNull { words.contains(it.value, ignoreCase = true) }?.key
}

/** Between Python's texts of file names and bytes. */
object fs {
    /** Whether there is a half sign in it: a byte of a name that is no UTF-8. */
    fun halves(x: String): Boolean {
        var i = 0
        while (i < x.length) {
            val c = x[i]
            if (c.isHighSurrogate() && i + 1 < x.length && x[i + 1].isLowSurrogate()) i += 2 else if (c.isSurrogate()) return true else i++
        }
        return false
    }

    /** Bytes to text, each byte that is no UTF-8 as a half sign U+DC80 to U+DCFF. */
    fun fsdecode(b: ByteArray): String {
        val out = StringBuilder(b.size)
        var i = 0
        while (i < b.size) {
            val c = b[i].toInt() and 255
            val n = if (c < 0x80) 1 else if (c in 0xc2..0xdf) 2 else if (c in 0xe0..0xef) 3 else if (c in 0xf0..0xf4) 4 else 0
            var v = if (n == 1) c else c and (0x7f shr n)
            var ok = n > 0 && i + n <= b.size
            if (ok) {
                for (k in 1 until n) {
                    val d = b[i + k].toInt() and 255
                    if (d and 0xc0 != 0x80) ok = false
                    v = (v shl 6) or (d and 0x3f)
                }
            }
            if (!ok || n == 3 && (v < 0x800 || v in 0xd800..0xdfff) || n == 4 && v !in 0x10000..0x10ffff) {
                out.append((0xdc00 + c).toChar())
                i++
            } else {
                addPoint(out, v)
                i += n
            }
        }
        return out.toString()
    }

    fun fsencode(x: String): ByteArray {
        if (!halves(x)) return x.encodeToByteArray()
        val out = ByteSink()
        var i = 0
        while (i < x.length) {
            val c = pointAt(x, i)
            val width = if (c > 0xffff) 2 else 1
            if (c in 0xdc80..0xdcff) out.write(c - 0xdc00) else out.write(x.substring(i, i + width).encodeToByteArray())
            i += width
        }
        return out.bytes()
    }
}

// ── stat ──

class stat_result(
    val stMode: Int,
    val stIno: Long,
    val stDev: Long,
    val stNlink: Int,
    val stUid: Int,
    val stGid: Int,
    val stSize: Long,
    val stAtimeNs: Long,
    val stMtimeNs: Long,
    val stCtimeNs: Long,
) {
    val stAtime: Double get() = seconds(stAtimeNs)
    val stMtime: Double get() = seconds(stMtimeNs)
    val stCtime: Double get() = seconds(stCtimeNs)

    private fun seconds(ns: Long): Double = ns.floorDiv(1_000_000_000L).toDouble() + ns.mod(1_000_000_000L) * 1e-9

    fun with(size: Long): stat_result = stat_result(stMode, stIno, stDev, stNlink, stUid, stGid, size, stAtimeNs, stMtimeNs, stCtimeNs)
}

object stat {
    val S_IFMT = 61440
    val S_IFDIR = 16384
    val S_IFREG = 32768
    val S_IFLNK = 40960

    fun S_ISREG(mode: Int): Boolean = mode and S_IFMT == S_IFREG

    fun S_ISDIR(mode: Int): Boolean = mode and S_IFMT == S_IFDIR

    fun S_ISLNK(mode: Int): Boolean = mode and S_IFMT == S_IFLNK

    fun S_IMODE(mode: Int): Int = mode and 4095
}

// ── io ──

object io {
    val SEEK_SET = 0
    val SEEK_CUR = 1
    val SEEK_END = 2

    /** What takes text: a file, a StringIO, and what else is printed to. */
    interface TextSink {
        fun write(s: String): Int

        fun flush()

        /** Where the bytes go: to be written there as they are. */
        val buffer: IO get() = throw AttributeError("no attribute 'buffer'")
    }

    /** What `json.load` reads: all that is left, as a String or a ByteArray. */
    interface Source {
        fun readAll(): Any
    }

    class StringIO(initial: String = "") : TextSink, Source, With<StringIO> {
        private val text = StringBuilder(initial)
        private var at = 0

        override fun write(s: String): Int {
            while (text.length < at) text.append('\u0000')
            text.setRange(at, minOf(text.length, at + s.length), s)
            at += s.length
            return len(s)
        }

        fun getvalue(): String = text.toString()

        fun read(n: Int = -1): String {
            val from = minOf(at, text.length)
            val to = if (n < 0) text.length else minOf(text.length, from + n)
            at = to
            return text.substring(from, to)
        }

        fun readline(): String {
            val from = minOf(at, text.length)
            val end = text.indexOf("\n", from)
            at = if (end < 0) text.length else end + 1
            return text.substring(from, at)
        }

        override fun readAll(): Any = read()

        fun seek(pos: Int, whence: Int = 0): Int {
            at = pos + (if (whence == 1) at else if (whence == 2) text.length else 0)
            return at
        }

        fun tell(): Int = at

        fun truncate(size: Int = at): Int {
            if (size < text.length) text.setLength(size)
            return size
        }

        override fun flush() {}

        fun close() {}

        override fun enter() = this

        override fun exit(error: Throwable?) = false
    }

    open class BytesIO(initial: ByteArray = ByteArray(0)) : Source, IO, With<BytesIO> {
        /** What was given, until something is written: bytes do not change, in Python. */
        private var data = initial
        private var own = false
        private var size = initial.size
        private var at = 0
        override var closed = false

        private fun check() {
            if (closed) throw ValueError("I/O operation on closed file.")
        }

        override fun write(b: ByteArray): Int {
            check()
            if (!own || at + b.size > data.size) {
                data = data.copyOf(if (at + b.size > data.size) maxOf(at + b.size, data.size * 2) else data.size)
                own = true
            }
            b.copyInto(data, at)
            at += b.size
            size = maxOf(size, at)
            return b.size
        }

        private fun part(from: Int, to: Int): ByteArray = if (!own && from == 0 && to == data.size) data else data.copyOfRange(from, to)

        fun getvalue(): ByteArray = part(0, size)

        override fun read(n: Int): ByteArray {
            check()
            val from = minOf(at, size)
            val to = if (n < 0) size else minOf(size.toLong(), from.toLong() + n).toInt()
            at = maxOf(at, to)
            return part(from, to)
        }

        override fun readline(limit: Int): ByteArray {
            val from = minOf(at, size)
            val most = if (limit < 0) size else minOf(size.toLong(), from.toLong() + limit).toInt()
            var end = from
            while (end < most && data[end] != 10.toByte()) end++
            return read(minOf(most, end + 1) - from)
        }

        override fun readAll(): Any = read()

        override fun seek(pos: Long, whence: Int): Long {
            val to = pos + (if (whence == 1) at.toLong() else if (whence == 2) size.toLong() else 0L)
            if (to < 0) throw ValueError("negative seek value $to")
            at = int(to)
            return to
        }

        open fun seek(pos: Int, whence: Int = 0): Long = seek(pos.toLong(), whence)

        open fun tell(): Long = at.toLong()

        override fun close() {
            closed = true
        }

        override fun enter() = this

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }
    }
}

// ── files ──


private val lock = Guard()
private val descriptors = HashMap<Int, Descriptor>()
private var nextDescriptor = 1000

internal class Descriptor(val name: String, val handle: FileHandle, val append: Boolean) {
    var last: stat_result? = null

    /** The open file's own: when another one took its name, what was last known of it, and its size as it is. */
    fun stat(): stat_result {
        handle.stat()?.let { return it }
        val known = last
        val now = try {
            sysfiles.stat(name, true)
        } catch (e: OSError) {
            if (known == null) throw e
            known
        }
        if (known == null || now.stIno == known.stIno && now.stDev == known.stDev) last = now
        val mine = last!!
        return if (handle.seekable && !stat.S_ISDIR(mine.stMode)) mine.with(handle.size()) else mine
    }
}

private fun keep(d: Descriptor): Int = lock.hold { (d.handle.number ?: nextDescriptor++).also { descriptors[it] = d } }

private fun descriptor(fd: Int): Descriptor =
    lock.hold {
        descriptors[fd] ?: run {
            if (fd < 0 || fd >= 1000) throw errno.error(errno.EBADF)
            descriptors.getOrPut(fd) { Descriptor("/dev/fd/$fd", sysfiles.inherited(fd), false) }
        }
    }

private fun forget(fd: Int): Descriptor? = lock.hold { descriptors.remove(fd) }

/**
 * A file that is open. One class for both ways: `read` and `readline` give bytes, `readText` and `lines` texts.
 *
 * Writes go to the system at once.
 */
class File internal constructor(private var fd: Int, private val d: Descriptor, val name: String, val mode: String, private val encoding: String, private val errors: String) :
    io.TextSink, io.Source, IO, With<File> {
    override var closed = false
        private set
    override val buffer: IO get() = this
    private val readable = 'r' in mode || '+' in mode
    private val writable = 'w' in mode || 'a' in mode || 'x' in mode || '+' in mode
    private var ahead = ByteArray(0)
    private var used = 0
    private val waiting get() = ahead.size - used

    private companion object {
        /** So much is made room for without a look how large the file is. */
        const val MUCH = 1 shl 20
    }

    private fun check(may: Boolean = true, doing: String = "") {
        if (closed) throw ValueError("I/O operation on closed file.")
        if (!may) throw OSError(doing)
    }

    private fun fill(): Boolean {
        if (waiting > 0) return true
        val b = ByteArray(8192)
        ahead = b.copyOf(d.handle.read(b, 0, b.size))
        used = 0
        return waiting > 0
    }

    private fun take(n: Int): ByteArray = ahead.copyOfRange(used, used + n).also { used += n }

    override fun read(n: Int): ByteArray {
        check(readable, "read")
        val first = if (n < 0) waiting else minOf(n, waiting)
        if (first == n) return take(first)
        val c = d.handle
        // read into what is given back: as large as was asked, or as the file is from here on
        val rest = if (n in 0..MUCH) (n - first).toLong() else if (c.seekable) maxOf(0L, c.size() - c.position) else 8192L
        var out = ByteArray(int(first + if (n < 0) rest else minOf(rest, n.toLong() - first)))
        ahead.copyInto(out, 0, used, used + first)
        used += first
        var at = first
        while (n < 0 || at < n) {
            if (at == out.size) { // perhaps the end: one byte tells
                val more = ByteArray(1)
                if (c.read(more, 0, 1) == 0) break
                out = out.copyOf(maxOf(at + 8192L, at * 2L).let { if (n < 0) it else minOf(it, n.toLong()) }.let(::int))
                out[at++] = more[0]
                continue
            }
            val got = c.read(out, at, out.size - at)
            if (got == 0) break
            at += got
        }
        return if (at == out.size) out else out.copyOf(at)
    }

    /** What one call of the system gives. */
    override fun read1(n: Int): ByteArray {
        check(readable, "read1")
        if (!fill()) return ByteArray(0)
        return take(if (n < 0) waiting else minOf(n, waiting))
    }

    override fun readline(limit: Int): ByteArray {
        check(readable, "readline")
        var out: ByteSink? = null
        while ((limit < 0 || (out?.size ?: 0) < limit) && fill()) {
            val end = if (limit < 0) ahead.size else minOf(ahead.size, used + limit - (out?.size ?: 0))
            var i = used
            while (i < end && ahead[i] != 10.toByte()) i++
            val whole = i < end
            val some = take((if (whole) i + 1 else i) - used)
            if (whole && out == null) return some
            out = (out ?: ByteSink()).also { it.write(some) }
            if (whole) break
        }
        return out?.bytes() ?: ByteArray(0)
    }

    override fun iterator(): Iterator<ByteArray> = generateSequence { readline().takeIf { it.isNotEmpty() } }.iterator()

    fun readlines(): MutableList<ByteArray> = asSequence().toMutableList()

    private fun newlines(x: String): String = x.replace("\r\n", "\n").replace('\r', '\n')

    fun readText(): String = newlines(read().decode(encoding, errors))

    fun lines(): List<String> = readText().let { t -> if (t.isEmpty()) emptyList() else t.split("\n").let { parts -> parts.dropLast(1).map { it + "\n" } + listOfNotNull(parts.last().ifEmpty { null }) } }

    override fun readAll(): Any = read()

    override fun write(b: ByteArray): Int {
        check(writable, "write")
        if (waiting > 0) seek(0L, 1)
        d.handle.write(b)
        return b.size
    }

    override fun write(s: String): Int {
        write(if (encoding == "utf-8" && errors == "surrogateescape") fs.fsencode(s) else s.encode(encoding, errors))
        return len(s)
    }

    fun writelines(all: Iterable<ByteArray>) = all.forEach { write(it) }

    private fun seekable(): FileHandle = d.handle.takeIf { it.seekable } ?: throw OSError(29, "Illegal seek")

    override fun seek(pos: Long, whence: Int): Long {
        check()
        val c = seekable()
        val from = if (whence == 1) c.position - waiting else if (whence == 2) c.size() else 0L
        if (from + pos < 0) throw errno.error(errno.EINVAL)
        ahead = ByteArray(0)
        used = 0
        c.position = from + pos
        return from + pos
    }

    fun seek(pos: Int, whence: Int = 0): Long = seek(pos.toLong(), whence)

    fun tell(): Long {
        check()
        val c = seekable()
        return (if (d.append && waiting == 0) c.size() else c.position) - waiting
    }

    fun truncate(size: Long? = null): Long {
        check(writable, "truncate")
        val to = size ?: tell()
        val c = d.handle
        if (to < c.size()) {
            c.truncate(to)
        } else if (to > c.size()) {
            val here = c.position
            c.position = to - 1
            c.write(ByteArray(1))
            c.position = here
        }
        return to
    }

    override fun flush() {
        check()
    }

    override fun fileno(): Int {
        check()
        return fd
    }

    override fun close() {
        if (closed) return
        closed = true
        forget(fd)
        d.handle.close()
    }

    override fun enter() = this

    override fun exit(error: Throwable?): Boolean {
        close()
        return false
    }
}

private fun openDescriptor(path: String, read: Boolean, write: Boolean, create: Boolean, excl: Boolean, trunc: Boolean, append: Boolean, mode: Int, noLink: Boolean = false, noWait: Boolean = false): Descriptor {
    val handle = sysfiles.open(path, read, write, create, excl, trunc, append, mode, noLink, noWait)
    return Descriptor(os.path.abspath(path), handle, append).also { d -> d.last = handle.stat() ?: runCatching { sysfiles.stat(path, true) }.getOrNull() }
}

/** Python's `open`. `file` is a path (text or Path) or a number of `os.open`. */
fun open(file: Any, mode: String = "r", buffering: Int = -1, encoding: String? = null, errors: String? = null): File {
    if (mode.any { it !in "rwaxbt+" } || mode.count { it in "rwax" } != 1) throw ValueError("invalid mode: '$mode'")
    val fd: Int
    val name: String
    if (file is Int) {
        descriptor(file)
        fd = file
        name = file.toString()
    } else {
        name = file.toString()
        val update = '+' in mode
        val d = openDescriptor(name, 'r' in mode || update, 'r' !in mode || update, 'w' in mode || 'a' in mode || 'x' in mode, 'x' in mode, 'w' in mode, 'a' in mode, 438)
        if (stat.S_ISDIR(d.last?.stMode ?: 0)) {
            d.handle.close()
            throw errno.error(errno.EISDIR, name)
        }
        fd = keep(d)
    }
    return File(fd, descriptor(fd), name, mode, encoding ?: "utf-8", errors ?: "strict")
}

// ── pathlib ──

/** pathlib's Path, of a Unix system. */
class Path(vararg parts: Any) : Comparable<Path> {
    private val text: String = normal(parts)

    private fun normal(parts: Array<out Any>): String {
        var all = ""
        for (p in parts) {
            val s = if (p is Path) p.text else p as? String ?: throw TypeError("expected str or Path, not ${repr(p)}")
            if (s.startsWith("/")) all = s else if (s.isNotEmpty()) all = if (all.isEmpty() || all.endsWith("/")) all + s else "$all/$s"
        }
        val root = if (all.startsWith("//") && !all.startsWith("///")) "//" else if (all.startsWith("/")) "/" else ""
        val rest = all.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
        return (root + rest).ifEmpty { "." }
    }

    private val root: String get() = if (text.startsWith("//")) "//" else if (text.startsWith("/")) "/" else ""

    private fun names(): List<String> = if (text == ".") emptyList() else text.split('/').filter { it.isNotEmpty() }

    override fun toString(): String = text

    override fun equals(other: Any?): Boolean = other is Path && other.text == text

    override fun hashCode(): Int = text.hashCode()

    override fun compareTo(other: Path): Int {
        val a = text.split('/')
        val b = other.text.split('/')
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i]
            val y = b[i]
            var k = 0
            while (k < x.length && k < y.length && x[k] == y[k]) k++
            if (k == x.length && k == y.length) continue
            return if (k == x.length) -1 else if (k == y.length) 1 else pointAt(x, k) - pointAt(y, k)
        }
        return a.size - b.size
    }

    operator fun div(other: Any): Path = Path(this, other)

    val parts: List<String> get() = if (root.isEmpty()) names() else listOf(root) + names()

    val name: String get() = names().lastOrNull() ?: ""

    val suffix: String get() = name.let { n -> n.lastIndexOf('.').let { if (it > 0 && n.take(it).any { c -> c != '.' }) n.substring(it) else "" } }

    val suffixes: List<String> get() = name.trimStart('.').split('.').drop(1).map { ".$it" }

    val stem: String get() = name.dropLast(suffix.length)

    val parent: Path get() = names().let { n -> if (n.isEmpty()) this else Path(root + n.dropLast(1).joinToString("/")) }

    val parents: List<Path> get() = generateSequence(this) { p -> p.parent.takeIf { it != p } }.drop(1).toList()

    fun joinpath(vararg other: Any): Path = Path(this, *other)

    fun isAbsolute(): Boolean = root.isNotEmpty()

    fun asPosix(): String = text

    fun withName(name: String): Path {
        if (this.name.isEmpty()) throw ValueError("${repr(text)} has an empty name")
        if (name.isEmpty() || name == "." || '/' in name) throw ValueError("Invalid name ${repr(name)}")
        return Path(root + (names().dropLast(1) + name).joinToString("/"))
    }

    fun withSuffix(suffix: String): Path {
        if (suffix.isNotEmpty() && !suffix.startsWith(".") || '/' in suffix) throw ValueError("Invalid suffix ${repr(suffix)}")
        if (name.isEmpty()) throw ValueError("${repr(text)} has an empty name")
        return withName(stem + suffix)
    }

    fun withStem(stem: String): Path = if (stem.isEmpty() && suffix.isNotEmpty()) throw ValueError("${repr(text)} has a non-empty suffix") else withName(stem + suffix)

    private fun under(other: Path): List<String>? {
        val mine = parts
        val theirs = other.parts
        return if (other.root == root && theirs.size <= mine.size && mine.subList(0, theirs.size) == theirs) mine.drop(theirs.size) else null
    }

    fun relativeTo(other: Any): Path {
        val base = Path(other)
        return Path(under(base)?.joinToString("/") ?: throw ValueError("${repr(text)} is not in the subpath of ${repr(base.text)}"))
    }

    fun isRelativeTo(other: Any): Boolean = under(Path(other)) != null

    fun stat(followSymlinks: Boolean = true): stat_result = sysfiles.stat(text, followSymlinks)

    fun lstat(): stat_result = stat(followSymlinks = false)

    /** As Python 3.14: whatever the system refuses is a no. */
    private fun kind(follow: Boolean = true): Int =
        try {
            sysfiles.mode(text, follow)
        } catch (e: ValueError) {
            -1
        }

    fun exists(followSymlinks: Boolean = true): Boolean = kind(followSymlinks) != -1

    fun isFile(): Boolean = kind().let { it != -1 && stat.S_ISREG(it) }

    fun isDir(): Boolean = kind().let { it != -1 && stat.S_ISDIR(it) }

    fun isSymlink(): Boolean = kind(false).let { it != -1 && stat.S_ISLNK(it) }

    private fun child(name: String) = if (text == ".") Path(name) else Path(this, name)

    fun iterdir(): List<Path> = sysfiles.list(text).map { child(it) }

    fun glob(pattern: String): List<Path> {
        if (pattern.isEmpty()) throw ValueError("Unacceptable pattern: ''")
        if (pattern.startsWith("/")) throw NotImplementedError("Non-relative patterns are unsupported")
        val parts = pattern.split('/').filter { it.isNotEmpty() && it != "." }
        val found = LinkedHashSet<Path>()
        walk(this, parts, 0, pattern.endsWith("/"), found)
        return found.toList()
    }

    fun rglob(pattern: String): List<Path> = glob("**/$pattern")

    private fun walk(at: Path, parts: List<String>, n: Int, folders: Boolean, found: MutableSet<Path>) {
        if (n == parts.size) {
            if (!folders || at.isDir()) found.add(at)
            return
        }
        val part = parts[n]
        if (part == "**") {
            var next = n
            while (next + 1 < parts.size && parts[next + 1] == "**") next++
            val all = next + 1 == parts.size
            walk(at, parts, next + 1, folders, found)
            for (c in entries(at)) {
                val folder = c.isDir(followSymlinks = false)
                if (folder) walk(at.child(c.name), parts, next, folders, found) else if (all && !folders) found.add(at.child(c.name))
            }
        } else if (part.any { it in "*?[" }) {
            val like = wildcard(part)
            for (c in entries(at)) {
                if (like.matches(c.name) && (n + 1 == parts.size || c.isDir())) walk(at.child(c.name), parts, n + 1, folders, found)
            }
        } else {
            val next = at.child(part)
            if (n + 1 < parts.size) walk(next, parts, n + 1, folders, found) else if (next.exists(followSymlinks = false) && (!folders || next.isDir())) found.add(next)
        }
    }

    private fun entries(at: Path): List<DirEntry> =
        try {
            sysfiles.list(at.text).map { DirEntry(it, if (at.text == ".") it else at.child(it).text) }
        } catch (e: OSError) {
            emptyList()
        }

    fun open(mode: String = "r", buffering: Int = -1, encoding: String? = null, errors: String? = null): File = base.open(text, mode, buffering, encoding, errors)

    fun readText(encoding: String = "utf-8", errors: String = "strict"): String = open("rb").let { f -> try { f.read().decode(encoding, errors).replace("\r\n", "\n").replace('\r', '\n') } finally { f.close() } }

    fun readBytes(): ByteArray = open("rb").let { f -> try { f.read() } finally { f.close() } }

    fun writeText(data: String, encoding: String = "utf-8", errors: String = "strict"): Int {
        writeBytes(data.encode(encoding, errors))
        return len(data)
    }

    fun writeBytes(data: ByteArray): Int = open("wb").let { f -> try { f.write(data) } finally { f.close() } }

    fun mkdir(mode: Int = 511, parents: Boolean = false, existOk: Boolean = false) {
        try {
            os.mkdir(text, mode)
        } catch (e: FileNotFoundError) {
            if (!parents || parent == this) throw e
            parent.mkdir(parents = true, existOk = true)
            mkdir(mode, parents = false, existOk = existOk)
        } catch (e: OSError) {
            if (!existOk || !isDir()) throw e
        }
    }

    fun unlink(missingOk: Boolean = false) {
        try {
            os.unlink(text)
        } catch (e: FileNotFoundError) {
            if (!missingOk) throw e
        }
    }

    fun rmdir() = os.rmdir(text)

    fun rename(target: Any): Path = Path(target).also { os.rename(text, it.text) }

    fun replace(target: Any): Path = Path(target).also { os.replace(text, it.text) }

    fun touch(mode: Int = 438, existOk: Boolean = true) {
        if (existOk && exists()) os.utime(text) else os.close(os.open(text, os.O_CREAT or os.O_WRONLY or (if (existOk) 0 else os.O_EXCL), mode))
    }

    fun chmod(mode: Int) = os.chmod(text, mode)

    fun symlinkTo(target: Any, targetIsDirectory: Boolean = false) = os.symlink(target.toString(), text)

    fun readlink(): Path = Path(os.readlink(text))

    fun samefile(other: Any): Boolean = stat().let { a -> os.stat(other).let { b -> a.stIno == b.stIno && a.stDev == b.stDev } }

    fun absolute(): Path = if (isAbsolute()) this else if (text == ".") cwd() else Path(cwd(), this)

    fun resolve(strict: Boolean = false): Path = Path(os.path.realpath(text, strict))

    fun expanduser(): Path = if (root.isEmpty() && names().firstOrNull()?.startsWith("~") == true) Path(os.path.expanduser(names()[0]), *names().drop(1).toTypedArray()) else this

    companion object {
        fun home(): Path = Path(os.path.expanduser("~"))

        fun cwd(): Path = Path(os.getcwd())
    }
}

operator fun String.div(other: Path): Path = Path(this, other)

/** The pattern of one name, as `glob` has it. */
private fun wildcard(part: String): Regex {
    val out = StringBuilder()
    var i = 0
    while (i < part.length) {
        val c = part[i++]
        if (c == '*') {
            out.append("[\\s\\S]*")
        } else if (c == '?') {
            out.append("[\\s\\S]")
        } else if (c == '[') {
            var j = i
            if (j < part.length && part[j] == '!') j++
            if (j < part.length && part[j] == ']') j++
            while (j < part.length && part[j] != ']') j++
            if (j >= part.length) {
                out.append("\\[")
            } else {
                var set = part.substring(i, j).replace("\\", "\\\\").replace("[", "\\[").replace("&&", "&\\&")
                if (set.startsWith("!")) set = "^" + set.substring(1) else if (set.startsWith("^")) set = "\\$set"
                out.append('[').append(set).append(']')
                i = j + 1
            }
        } else {
            out.append(Regex.escape(c.toString()))
        }
    }
    return Regex(out.toString())
}

// ── os ──

/** One entry of `os.scandir`. */
class DirEntry(val name: String, val path: String) {
    private var followed: stat_result? = null
    private var own: stat_result? = null

    fun stat(followSymlinks: Boolean = true): stat_result {
        val mine = own ?: sysfiles.stat(path, false).also { own = it }
        if (!followSymlinks || !stat.S_ISLNK(mine.stMode)) return mine
        return followed ?: sysfiles.stat(path, true).also { followed = it }
    }

    private fun kind(follow: Boolean): Int =
        try {
            stat(follow).stMode
        } catch (e: FileNotFoundError) {
            -1
        }

    fun isDir(followSymlinks: Boolean = true): Boolean = kind(followSymlinks).let { it != -1 && stat.S_ISDIR(it) }

    fun isFile(followSymlinks: Boolean = true): Boolean = kind(followSymlinks).let { it != -1 && stat.S_ISREG(it) }

    fun isSymlink(): Boolean = kind(false).let { it != -1 && stat.S_ISLNK(it) }

    fun inode(): Long = stat(false).stIno

    override fun toString(): String = "<DirEntry ${repr(name)}>"
}

/** `os.environ`: what the program was started with, and what is changed here. The programs it starts are to get this. */
class Environ internal constructor(private val all: MutableMap<String, String>) : MutableMap<String, String> by all {
    fun pop(key: String, otherwise: String?): String? = all.remove(key) ?: otherwise

    fun copy(): MutableMap<String, String> = LinkedHashMap(all)
}

class DiskUsage(val total: Long, val used: Long, val free: Long)

object os {
    val environ = Environ(sysfiles.environment())
    val name = "posix"
    val sep = "/"
    val pathsep = ":"
    val defpath = "/bin:/usr/bin"

    val O_RDONLY = 0
    val O_WRONLY = 1
    val O_RDWR = 2
    val O_APPEND = if (isMac) 8 else 1024
    val O_CREAT = if (isMac) 512 else 64
    val O_TRUNC = if (isMac) 1024 else 512
    val O_EXCL = if (isMac) 2048 else 128
    val O_NOFOLLOW = if (isMac) 256 else 131072
    val O_NONBLOCK = if (isMac) 4 else 2048
    val F_OK = 0
    val X_OK = 1
    val W_OK = 2
    val R_OK = 4
    val PRIO_PROCESS = 0

    object path {
        fun join(a: Any, vararg more: Any): String {
            var out = a.toString()
            for (p in more) {
                val s = p.toString()
                out = if (s.startsWith("/")) s else if (out.isEmpty() || out.endsWith("/")) out + s else "$out/$s"
            }
            return out
        }

        fun normpath(x: Any): String {
            val s = x.toString()
            if (s.isEmpty()) return "."
            val root = if (s.startsWith("//") && !s.startsWith("///")) "//" else if (s.startsWith("/")) "/" else ""
            val out = mutableListOf<String>()
            for (p in s.split('/')) {
                if (p.isEmpty() || p == ".") continue
                if (p != ".." || root.isEmpty() && out.isEmpty() || out.lastOrNull() == "..") out.add(p) else if (out.isNotEmpty()) out.removeLast()
            }
            return (root + out.joinToString("/")).ifEmpty { "." }
        }

        fun abspath(x: Any): String = x.toString().let { normpath(if (it.startsWith("/")) it else join(getcwd(), it)) }

        fun basename(x: Any): String = x.toString().substringAfterLast('/')

        fun dirname(x: Any): String = x.toString().let { s -> s.substring(0, s.lastIndexOf('/') + 1).let { head -> if (head.any { it != '/' }) head.trimEnd('/') else head } }

        fun expanduser(x: Any): String {
            val s = x.toString()
            if (!s.startsWith("~")) return s
            val user = s.substring(1).substringBefore('/')
            val home = if (user.isEmpty()) environ["HOME"] ?: sysfiles.home() else if (user == sysfiles.userName()) sysfiles.home() else return s
            return (home.trimEnd('/') + s.substring(1 + user.length)).ifEmpty { "/" }
        }

        private fun there(x: Any, follow: Boolean): Int =
            try {
                sysfiles.mode(x.toString(), follow)
            } catch (e: ValueError) {
                -1
            }

        fun exists(x: Any): Boolean = there(x, true) != -1

        fun lexists(x: Any): Boolean = there(x, false) != -1

        fun isfile(x: Any): Boolean = there(x, true).let { it != -1 && stat.S_ISREG(it) }

        fun isdir(x: Any): Boolean = there(x, true).let { it != -1 && stat.S_ISDIR(it) }

        fun islink(x: Any): Boolean = there(x, false).let { it != -1 && stat.S_ISLNK(it) }

        fun realpath(x: Any, strict: Boolean = false): String {
            val todo = ArrayDeque(abspathAsGiven(x.toString()).split('/').filter { it.isNotEmpty() })
            val done = StringBuilder()
            var links = 0
            // how long `done` was with the first part that is not there: nothing below that can be there, and the system is not asked again for each part of a long path
            var gone = Int.MAX_VALUE
            while (todo.isNotEmpty()) {
                val part = todo.removeFirst()
                if (part == ".") continue
                if (part == "..") {
                    done.setLength(maxOf(0, done.lastIndexOf("/")))
                    if (done.length < gone) gone = Int.MAX_VALUE
                    continue
                }
                val before = done.length
                done.append('/').append(part)
                if (gone != Int.MAX_VALUE) {
                    if ('\u0000' in part) throw ValueError("embedded null byte") // what the system would have been asked with
                    continue
                }
                val next = done.toString()
                val mode = if (strict) sysfiles.stat(next, false).stMode else sysfiles.mode(next, false)
                if (mode == -1) gone = done.length
                if (mode == -1 || !stat.S_ISLNK(mode) || links > 40) {
                    if (links > 40 && strict) throw errno.error(errno.ELOOP, next)
                    continue
                }
                links++
                val target = readlink(next)
                done.setLength(if (target.startsWith("/")) 0 else before)
                target.split('/').filter { it.isNotEmpty() }.asReversed().forEach { todo.addFirst(it) }
            }
            return done.toString().ifEmpty { "/" }
        }

        private fun abspathAsGiven(x: String): String = if (x.startsWith("/")) x else join(getcwd(), x)
    }

    fun getcwd(): String = sysfiles.cwd()

    fun fsencode(x: Any): ByteArray = fs.fsencode(x.toString())

    fun fsdecode(x: ByteArray): String = fs.fsdecode(x)

    fun open(path: Any, flags: Int, mode: Int = 511): Int {
        val access = flags and 3
        return keep(openDescriptor(path.toString(), access != O_WRONLY, access != O_RDONLY, flags and O_CREAT != 0, flags and O_CREAT != 0 && flags and O_EXCL != 0, flags and O_TRUNC != 0 && access != O_RDONLY, flags and O_APPEND != 0, mode,
            flags and O_NOFOLLOW != 0, flags and O_NONBLOCK != 0))
    }

    fun fdopen(fd: Int, mode: String = "r", buffering: Int = -1, encoding: String? = null, errors: String? = null): File = base.open(fd, mode, buffering, encoding, errors)

    fun close(fd: Int) {
        (forget(fd) ?: throw errno.error(errno.EBADF)).handle.close()
    }

    fun write(fd: Int, data: ByteArray): Int {
        descriptor(fd).handle.write(data)
        return data.size
    }

    fun read(fd: Int, n: Int): ByteArray {
        val b = ByteArray(n)
        return b.copyOf(descriptor(fd).handle.read(b, 0, n))
    }

    fun pipe(): Pair<Int, Int> {
        val (a, b) = sysfiles.pipe()
        val r = keep(Descriptor("pipe", a, false))
        return r to keep(Descriptor("pipe", b, false))
    }

    fun fsync(fd: Int) = descriptor(fd).handle.sync()

    fun fstat(fd: Int): stat_result = descriptor(fd).stat()

    fun stat(path: Any, followSymlinks: Boolean = true): stat_result = if (path is Int) fstat(path) else sysfiles.stat(path.toString(), followSymlinks)

    fun lstat(path: Any): stat_result = stat(path, followSymlinks = false)

    fun listdir(path: Any = "."): MutableList<String> = sysfiles.list(path.toString()).toMutableList()

    fun scandir(path: Any = "."): ScandirIterator {
        val at = path.toString()
        return ScandirIterator(sysfiles.list(at).map { DirEntry(it, os.path.join(at, it)) })
    }

    class ScandirIterator(private val all: List<DirEntry>) : With<ScandirIterator>, Iterable<DirEntry> {
        override fun iterator() = all.iterator()

        override fun enter() = this

        override fun exit(error: Throwable?) = false
    }

    /** Top down, the names of the folders may be taken out of the list to leave them out. */
    fun walk(top: Any, topdown: Boolean = true, onerror: ((OSError) -> Unit)? = null, followlinks: Boolean = false): Sequence<Triple<String, MutableList<String>, MutableList<String>>> =
        sequence {
            val at = top.toString()
            val all =
                try {
                    scandir(at).toList()
                } catch (e: OSError) {
                    onerror?.invoke(e)
                    return@sequence
                }
            val dirs = mutableListOf<String>()
            val files = mutableListOf<String>()
            val links = mutableSetOf<String>()
            for (e in all) {
                val folder =
                    try {
                        e.isDir()
                    } catch (no: OSError) {
                        false
                    }
                if (folder) dirs.add(e.name) else files.add(e.name)
                if (folder && runCatching { e.isSymlink() }.getOrDefault(false)) links.add(e.name)
            }
            if (topdown) yield(Triple(at, dirs, files))
            for (d in dirs.toList()) {
                val next = os.path.join(at, d)
                val link = if (topdown) os.path.islink(next) else d in links
                if (followlinks || !link) yieldAll(walk(next, topdown, onerror, followlinks))
            }
            if (!topdown) yield(Triple(at, dirs, files))
        }

    fun mkdir(path: Any, mode: Int = 511) = sysfiles.mkdir(path.toString(), mode)

    fun makedirs(name: Any, mode: Int = 511, existOk: Boolean = false) = Path(name).mkdir(mode = mode, parents = true, existOk = existOk)

    fun rmdir(path: Any) {
        val at = path.toString()
        if (!stat.S_ISDIR(lstat(at).stMode)) throw errno.error(errno.ENOTDIR, at)
        sysfiles.delete(at)
    }

    fun unlink(path: Any) {
        val at = path.toString()
        if (stat.S_ISDIR(lstat(at).stMode)) throw errno.error(if (isMac) errno.EPERM else errno.EISDIR, at)
        sysfiles.delete(at)
    }

    fun remove(path: Any) = unlink(path)

    /** The system's own rename: at once, over what is there. */
    fun rename(src: Any, dst: Any) {
        val from = src.toString()
        val mine = lstat(from)
        val there =
            try {
                lstat(dst)
            } catch (e: FileNotFoundError) {
                null
            }
        if (there != null) {
            if (stat.S_ISDIR(there.stMode) && !stat.S_ISDIR(mine.stMode)) throw errno.error(errno.EISDIR, from)
            if (!stat.S_ISDIR(there.stMode) && stat.S_ISDIR(mine.stMode)) throw errno.error(errno.ENOTDIR, from)
        }
        sysfiles.rename(from, dst.toString())
    }

    fun replace(src: Any, dst: Any) = rename(src, dst)

    fun link(src: Any, dst: Any) = sysfiles.link(src.toString(), dst.toString())

    fun symlink(src: Any, dst: Any) = sysfiles.symlink(src.toString(), dst.toString())

    fun readlink(path: Any): String = sysfiles.readlink(path.toString())

    fun chmod(path: Any, mode: Int) = sysfiles.chmod(path.toString(), mode and 4095)

    /** `times` are (atime, mtime) in seconds, `ns` in nanoseconds; neither: now. */
    fun utime(path: Any, times: Pair<Number, Number>? = null, ns: Pair<Long, Long>? = null) {
        if (times != null && ns != null) throw ValueError("utime: you may specify either 'times' or 'ns' but not both")
        val now = time.timeNs()
        fun of(x: Number): Long = x.toDouble().let { kotlin.math.floor(it).toLong() * 1_000_000_000L + ((it - kotlin.math.floor(it)) * 1e9).toLong() }
        val a = ns?.first ?: if (times != null) of(times.first) else now
        val m = ns?.second ?: if (times != null) of(times.second) else now
        sysfiles.utime(path.toString(), a, m)
    }

    fun access(path: Any, mode: Int): Boolean = sysfiles.access(path.toString(), mode and R_OK != 0, mode and W_OK != 0, mode and X_OK != 0)

    fun getuid(): Int = int(sysfiles.uid())

    fun geteuid(): Int = getuid()

    fun getgid(): Int = int(sysfiles.gid())

    fun getpid(): Int = int(sysfiles.pid())

    fun cpuCount(): Int = sysfiles.cpuCount()

    fun getloadavg(): Triple<Double, Double, Double> = sysfiles.loadavg()

    /** Of another program. */
    fun setpriority(which: Int, who: Number, priority: Int) = sysfiles.setpriority(which, who.toInt(), priority)

    /** Of the whole program; in a `preexec_fn` of the one that is about to begin. */
    fun nice(increment: Int): Int {
        subprocess.before?.let { it.nice += increment; return it.nice }
        val now = sysfiles.getpriority(getpid())
        if (increment == 0) return now
        val to = (now + increment).coerceIn(-20, if (isMac) 20 else 19)
        sysfiles.setpriority(PRIO_PROCESS, getpid(), to)
        return to
    }

    fun kill(pid: Number, sig: Int) = sysfiles.kill(pid.toInt(), sig)

    /** To every process of the group. */
    fun killpg(pgid: Int, sig: Int) = sysfiles.killpg(pgid, sig)

    /** Waits for a child: its number, and how it ended. */
    fun waitpid(pid: Int, options: Int): Pair<Int, Int> = sysfiles.waitpid(pid, options)

    /** -1 leaves that one as it is. */
    fun chown(path: Any, uid: Int, gid: Int) = sysfiles.chown(path.toString(), uid, gid)

    /** What files made from now on are not to allow; gives the one before. */
    fun umask(mask: Int): Int = sysfiles.umask(mask)

    fun urandom(n: Int): ByteArray = secrets.tokenBytes(n)

    /** Java cannot become another program: this starts it, waits, and ends with its answer. */
    fun execv(path: Any, args: List<String>) = sysfiles.become(listOf(path.toString()) + args.drop(1), environ)
}

// ── shutil ──

object shutil {
    fun which(cmd: Any, path: String? = null): String? {
        val name = cmd.toString()
        fun runs(x: String) = os.access(x, os.X_OK) && !os.path.isdir(x)
        if ('/' in name) return if (runs(name)) name else null
        val all = path ?: os.environ["PATH"] ?: os.defpath
        if (all.isEmpty()) return null
        return all.split(':').map { os.path.join(it, name) }.firstOrNull { runs(it) }
    }

    /** `onexc` is told the function that failed, the path and the error; `onerror` the same. */
    fun rmtree(
        path: Any,
        ignoreErrors: Boolean = false,
        onerror: ((Any, String, Throwable) -> Unit)? = null,
        onexc: ((Any, String, Throwable) -> Unit)? = null,
    ) {
        fun failed(function: String, at: String, e: OSError) {
            if (ignoreErrors) return
            (onexc ?: onerror ?: throw e)(function, at, e)
        }
        fun take(at: String) {
            val all =
                try {
                    os.scandir(at).toList()
                } catch (e: OSError) {
                    failed("os.scandir", at, e)
                    emptyList()
                }
            for (e in all) {
                try {
                    if (e.isDir(followSymlinks = false)) take(e.path) else os.unlink(e.path)
                } catch (no: OSError) {
                    failed("os.unlink", e.path, no)
                }
            }
            try {
                os.rmdir(at)
            } catch (e: OSError) {
                failed("os.rmdir", at, e)
            }
        }
        val at = path.toString()
        try {
            val mine = os.lstat(at)
            if (stat.S_ISLNK(mine.stMode)) throw OSError("Cannot call rmtree on a symbolic link")
            if (!stat.S_ISDIR(mine.stMode)) throw errno.error(errno.ENOTDIR, at)
        } catch (e: OSError) {
            failed("os.lstat", at, e)
            return
        }
        take(at)
    }

    fun diskUsage(path: Any): DiskUsage {
        val (total, unallocated, usable) = sysfiles.space(path.toString())
        return DiskUsage(total, total - unallocated, usable)
    }

    fun copyfile(src: Any, dst: Any): String {
        val from = src.toString()
        val to = dst.toString()
        if (os.path.exists(to) && Path(from).samefile(to)) throw OSError("${repr(from)} and ${repr(to)} are the same file")
        val a = open(from, "rb")
        try {
            val b = open(to, "wb")
            try {
                while (true) {
                    val piece = a.read(1 shl 16)
                    if (piece.isEmpty()) break
                    b.write(piece)
                }
            } finally {
                b.close()
            }
        } finally {
            a.close()
        }
        return to
    }

    fun copy(src: Any, dst: Any): String {
        val to = if (os.path.isdir(dst)) os.path.join(dst, os.path.basename(src)) else dst.toString()
        copyfile(src, to)
        os.chmod(to, stat.S_IMODE(os.stat(src).stMode))
        return to
    }

    fun copy2(src: Any, dst: Any): String {
        val to = copy(src, dst)
        val was = os.stat(src)
        os.utime(to, ns = was.stAtimeNs to was.stMtimeNs)
        return to
    }

    fun ignorePatterns(vararg patterns: String): (String, List<String>) -> Set<String> =
        { _, names ->
            val like = patterns.map { wildcard(it) }
            names.filter { n -> like.any { it.matches(n) } }.toSet()
        }

    fun copytree(src: Any, dst: Any, symlinks: Boolean = false, ignore: ((String, List<String>) -> Collection<String>)? = null, dirsExistOk: Boolean = false): String {
        val from = src.toString()
        val to = dst.toString()
        val all = os.scandir(from).toList()
        val left = ignore?.invoke(from, all.map { it.name })?.toSet() ?: emptySet()
        os.makedirs(to, existOk = dirsExistOk)
        val failed = mutableListOf<Triple<String, String, String>>()
        for (e in all) {
            if (e.name in left) continue
            val next = os.path.join(to, e.name)
            try {
                if (symlinks && e.isSymlink()) os.symlink(os.readlink(e.path), next)
                else if (e.isDir()) copytree(e.path, next, symlinks, ignore, dirsExistOk)
                else copy2(e.path, next)
            } catch (no: OSError) {
                failed.add(Triple(e.path, next, s(no)))
            }
        }
        val was = os.stat(from)
        os.chmod(to, stat.S_IMODE(was.stMode))
        os.utime(to, ns = was.stAtimeNs to was.stMtimeNs)
        if (failed.isNotEmpty()) throw OSError(repr(failed))
        return to
    }

    fun move(src: Any, dst: Any): String {
        val from = src.toString()
        var to = dst.toString()
        if (os.path.isdir(dst)) {
            val same = os.path.exists(from) && Path(from).samefile(to)
            if (!same) {
                to = os.path.join(to, os.path.basename(from.trimEnd('/')))
                if (os.path.exists(to)) throw OSError("Destination path '$to' already exists")
            }
        }
        try {
            os.rename(from, to)
        } catch (e: OSError) {
            if (os.path.islink(from)) {
                os.symlink(os.readlink(from), to)
                os.unlink(from)
            } else if (os.path.isdir(from)) {
                if (os.path.realpath(to).startsWith(os.path.realpath(from) + "/")) throw OSError("Cannot move a directory '$from' into itself '$to'.")
                copytree(from, to, symlinks = true)
                rmtree(from)
            } else {
                copy2(from, to)
                os.unlink(from)
            }
        }
        return to
    }
}

// ── tempfile ──

object tempfile {
    private fun word(): String = (1..8).map { "abcdefghijklmnopqrstuvwxyz0123456789_"[secrets.randbelow(37)] }.joinToString("")

    fun gettempdir(): String = listOf("TMPDIR", "TEMP", "TMP").mapNotNull { os.environ[it]?.ifEmpty { null } }.firstOrNull { os.path.isdir(it) }?.let { os.path.abspath(it) } ?: "/tmp"

    fun mkstemp(suffix: String = "", prefix: String = "tmp", dir: Any? = null): Pair<Int, String> {
        val where = os.path.abspath(dir ?: gettempdir())
        while (true) {
            val name = os.path.join(where, prefix + word() + suffix)
            try {
                return os.open(name, os.O_RDWR or os.O_CREAT or os.O_EXCL, 384) to name
            } catch (e: FileExistsError) {
                continue
            }
        }
    }

    fun mkdtemp(suffix: String = "", prefix: String = "tmp", dir: Any? = null): String {
        val where = os.path.abspath(dir ?: gettempdir())
        while (true) {
            val name = os.path.join(where, prefix + word() + suffix)
            try {
                os.mkdir(name, 448)
                return name
            } catch (e: FileExistsError) {
                continue
            }
        }
    }

    class TemporaryDirectory(suffix: String = "", prefix: String = "tmp", dir: Any? = null, val ignoreCleanupErrors: Boolean = false) : With<String> {
        val name: String = mkdtemp(suffix, prefix, dir)

        fun cleanup() {
            if (!os.path.lexists(name)) return
            shutil.rmtree(name, onexc = { _, at, e ->
                // as Python: what may not be taken away is made writable, and tried once more
                if (e is PermissionError) {
                    runCatching { os.chmod(os.path.dirname(at), 448) }
                    runCatching { os.chmod(at, 448) }
                    if (os.path.isdir(at) && !os.path.islink(at)) shutil.rmtree(at, ignoreErrors = ignoreCleanupErrors) else runCatching { os.unlink(at) }.onFailure { if (!ignoreCleanupErrors) throw it }
                } else if (e !is FileNotFoundError && !ignoreCleanupErrors) {
                    throw e
                }
            })
        }

        override fun enter(): String = name

        override fun exit(error: Throwable?): Boolean {
            cleanup()
            return false
        }
    }
}
