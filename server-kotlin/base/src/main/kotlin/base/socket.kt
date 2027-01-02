/**
 * Python's `socket` and `select`, what is used of them. What the system does is in `socketJava.kt`: nothing there waits but [Line.ready], so each wait
 * has its end in time, a write too.
 */
package base

import kotlin.concurrent.Volatile

/** What cannot be done at once, and was not to be waited for. */
class BlockingIOError(errno: Int? = if (systemName == "darwin") 35 else 11, strerror: String? = "Resource temporarily unavailable") : OSError(errno, strerror)

/** An address as the system has it: 4 or 16 bytes, a port, and for an IPv6 address of this net only the interface it is meant for. */
internal class At(val ip: ByteArray, val port: Int, val zone: String = "") {
    val name: String get() = if (ip.size == 4) ipaddress.IPv4Address(ip).toString() else ipaddress.IPv6Address(ip).toString()

    fun pair(): Pair<String, Int> = name + (if (zone.isEmpty()) "" else "%$zone") to port
}

/** A network interface. */
internal class Card(val index: Int, val name: String, val flags: Int, val addresses: List<ByteArray>)

/** `x.encode("idna")`: a name as it is asked for. */
internal fun idna(x: String): ByteArray {
    fun no(words: String): Nothing = throw UnicodeError("'idna' codec can't encode characters: $words")
    if (x.all { it < '\u0080' }) {
        val labels = x.split('.')
        if (x.isNotEmpty() && labels.dropLast(1).any { it.isEmpty() }) no("label empty")
        if (labels.any { it.length > 63 }) no("label too long")
        return x.encode("ascii")
    }
    val labels = x.split('.', '\u3002', '\uff0e', '\uff61').toMutableList()
    val dot = if (labels.last().isEmpty()) labels.removeAt(labels.size - 1).let { "." } else ""
    val all = labels.map { if (it.isEmpty()) "" else punycode(it) }
    if (all.any { it.isEmpty() || it.length > 63 }) no("label empty or too long")
    return (all.joinToString(".") + dot).encode("ascii")
}

object socket {
    private val mac = systemName == "darwin"

    val AF_UNIX = 1
    val AF_INET = 2
    val AF_INET6 = if (mac) 30 else 10
    val SOCK_STREAM = 1
    val SOCK_DGRAM = 2
    val SOL_SOCKET = if (mac) 0xffff else 1
    val SO_REUSEADDR = if (mac) 4 else 2
    val SO_REUSEPORT = if (mac) 0x200 else 15
    val SO_KEEPALIVE = if (mac) 8 else 9
    val SO_BROADCAST = if (mac) 0x20 else 6
    val SO_LINGER = if (mac) 0x80 else 13
    val SO_SNDBUF = if (mac) 0x1001 else 7
    val SO_RCVBUF = if (mac) 0x1002 else 8
    val IPPROTO_IP = 0
    val IPPROTO_TCP = 6
    val IPPROTO_UDP = 17
    val TCP_NODELAY = 1
    val IP_MULTICAST_IF = if (mac) 9 else 32
    val IP_MULTICAST_TTL = if (mac) 10 else 33
    val IP_MULTICAST_LOOP = if (mac) 11 else 34
    val IP_ADD_MEMBERSHIP = if (mac) 12 else 35
    val MSG_PEEK = 2
    val SHUT_RD = 0
    val SHUT_WR = 1
    val SHUT_RDWR = 2
    val SOMAXCONN = if (mac) 128 else 4096
    val EAI_NONAME = if (mac) 8 else -2
    val EAI_SERVICE = if (mac) 9 else -8

    typealias timeout = TimeoutError

    typealias error = OSError

    class gaierror(errno: Int? = null, strerror: String? = null) : OSError(errno, strerror)

    /** The system's number for what went wrong with a connection, as the error that Python makes of it. */
    internal fun trouble(number: Int, words: String): OSError =
        when (number) {
            13, 1 -> PermissionError(number, words)
            32 -> BrokenPipeError(words)
            if (mac) 53 else 103 -> ConnectionError(number, words)
            if (mac) 54 else 104 -> ConnectionResetError(words)
            if (mac) 61 else 111 -> ConnectionRefusedError(words)
            if (mac) 60 else 110 -> TimeoutError("[Errno $number] $words")
            else -> OSError(number, words)
        }

    internal fun notConnected() = trouble(if (mac) 57 else 107, if (mac) "Socket is not connected" else "Transport endpoint is not connected")

    internal fun notOurs() = trouble(if (mac) 49 else 99, if (mac) "Can't assign requested address" else "Cannot assign requested address")

    internal fun nobody() = gaierror(EAI_NONAME, if (mac) "nodename nor servname provided, or not known" else "Name or service not known")

    private val counting = threading.Lock()
    private var numbers = 1_000_000

    private class Given(val line: Line, val family: Int, val type: Int, val proto: Int)

    /** Those that were given out by their number (`detach`), until somebody takes them. */
    private val given = mutableMapOf<Int, Given>()

    private fun keep(line: Line, family: Int, type: Int, proto: Int): Int = counting.hold { (numbers++).also { given[it] = Given(line, family, type, proto) } }

    /** What is left of a socket that nobody holds any more: closed then, as in Python, only not at once. */
    private class Grip(@Volatile var line: Line?) {
        fun close() {
            val it = line
            line = null
            it?.close()
        }
    }

    internal val LATER = Int.MIN_VALUE

    /**
     * `fileno`: one that [detach] gave. A number here is this library's own, no number of the system.
     *
     * Closed once it and each file made of it (`makefile`) are closed. Python would also close a file that nobody holds any more, at once. So a second
     * `close` of the socket itself counts here: it ends what was left open.
     */
    open class socket protected constructor(family: Int = AF_INET, type: Int = SOCK_STREAM, proto: Int = 0, fileno: Int? = null, before: Unit = Unit) :
        With<socket> {
        var family = family
            internal set
        var type = type
            internal set
        var proto = proto
            internal set
        private val grip: Grip
        private var number = -1
        private var wait: Double? = null
        private var files = 0
        private var shut = false
        private var peeked = ByteArray(0)

        /** What went wrong while more than what was looked at was asked for: told once that is taken. */
        private var late: OSError? = null
        private val dropped: Any

        /** As many may wait to be taken, known already when it is bound. */
        internal var listens: Int? = null

        internal val line: Line get() = grip.line ?: throw OSError(9, "Bad file descriptor")

        init {
            if (fileno == null) {
                if (family != AF_INET && family != AF_INET6) throw trouble(if (mac) 47 else 97, "Address family not supported")
                grip = Grip(if (type == SOCK_STREAM) Line.tcp(family == AF_INET6) else Line.udp(family == AF_INET6))
                number = counting.hold { numbers++ }
            } else {
                grip = Grip(null)
                if (fileno != LATER) take(fileno)
            }
            val hold = grip
            dropped = whenDropped(this) { hold.close() }
        }

        /** Becomes the one that [detach] gave. */
        internal fun take(fileno: Int) {
            val it = counting.hold { given.remove(fileno) } ?: throw OSError(9, "Bad file descriptor")
            grip.line = it.line
            number = fileno
            family = it.family
            type = it.type
            proto = it.proto
        }

        open fun fileno(): Int = if (grip.line == null) -1 else number

        private fun ours() = fileno()

        /** Gives the line out of hand, by a number. This one is closed then. */
        open fun detach(): Int {
            val it = line
            shut = true
            grip.line = null
            return number.also { n -> counting.hold { given[n] = Given(it, family, type, proto) } }
        }

        open fun settimeout(value: Number?) {
            if (value != null && !(value.toDouble() >= 0)) throw ValueError("Timeout value out of range")
            wait = value?.toDouble()
        }

        open fun gettimeout(): Double? = wait

        fun setblocking(flag: Boolean) = settimeout(if (flag) null else 0.0)

        /**
         * Tries until `work` gives something, in the time that there is.
         *
         * @param end that time's end, when it is one for several pieces.
         * @param looks tries only when there is something.
         */
        internal fun <T : Any> trying(write: Boolean, end: Long? = ends(wait), looks: Boolean = false, work: (Line) -> T?): T {
            var tries = !looks || wait == 0.0
            while (true) {
                if (tries) work(line)?.let { return it }
                if (wait == 0.0) throw BlockingIOError()
                val left = if (end == null) -1 else end - nanos()
                if (end != null && left <= 0) throw TimeoutError("timed out")
                tries = line.ready(write, left) || !looks
                signal.raised()
            }
        }

        private fun at(address: Pair<String, Int>, what: String): At {
            val (host, port) = address
            if (port !in 0..65535) throw OverflowError("$what(): port must be 0-65535.")
            if (host.isEmpty()) return At(ByteArray(if (family == AF_INET6) 16 else 4), port)
            return found(host, family).first().let { At(it.ip, port, it.zone) }
        }

        open fun connect(address: Pair<String, Int>) {
            val to = at(address, "connect")
            if (line.connect(to)) return
            if (wait == 0.0) throw BlockingIOError(if (mac) 36 else 115, "Operation now in progress")
            trying(true) { if (it.connected()) true else null }
        }

        open fun bind(address: Pair<String, Int>) = line.bind(at(address, "bind"), listens)

        open fun listen(backlog: Int = 128) = line.listen(backlog)

        open fun accept(): Pair<socket, Pair<String, Int>> {
            // Linux takes a free number before it looks whether somebody is there: with none left that is an error, though nobody came
            val (come, from) = trying(false, looks = true) { it.accept() }
            try {
                if (from == null) throw notConnected() // who has no address is nobody
                return base.socket.socket(family, type, proto, keep(come, family, type, proto)) to from.pair()
            } catch (e: Throwable) {
                come.close()
                throw e
            }
        }

        private fun some(n: Int) = if (n == 0) null else n

        private fun part(buffer: ByteArray, n: Int, flags: Int): Int {
            if (n == 0) return 0
            if (peeked.isEmpty()) {
                late?.let { late = null; throw it }
                val came = if (type == SOCK_DGRAM) trying(false) { it.receive(buffer)?.first } else maxOf(0, trying(false) { some(it.read(buffer, n)) })
                if (flags and MSG_PEEK != 0) peeked = buffer.copyOf(came)
                return came
            }
            if (peeked.size < n && type != SOCK_DGRAM && late == null) { // and what has come since, without a wait
                val more = ByteArray(n - peeked.size)
                val came = try { line.read(more, more.size) } catch (e: OSError) { late = e; 0 }
                if (came > 0) peeked += more.copyOf(came)
            }
            val from = peeked
            val m = minOf(n, from.size)
            from.copyInto(buffer, 0, 0, m)
            if (flags and MSG_PEEK == 0) peeked = from.copyOfRange(m, from.size)
            return m
        }

        open fun recv(bufsize: Int, flags: Int = 0): ByteArray {
            if (bufsize < 0) throw ValueError("negative buffersize in recv")
            val b = ByteArray(minOf(bufsize, 131072))
            val n = part(b, b.size, flags)
            return if (n == b.size) b else b.copyOf(n)
        }

        /** How many bytes came into `buffer`, `nbytes` at most, 0 at the end. Files made of this socket read by it. */
        open fun recvInto(buffer: ByteArray, nbytes: Int = 0, flags: Int = 0): Int =
            part(buffer, if (nbytes == 0) buffer.size else minOf(nbytes, buffer.size), flags)

        open fun recvfrom(bufsize: Int, flags: Int = 0): Pair<ByteArray, Pair<String, Int>> {
            if (type != SOCK_DGRAM) return recv(bufsize, flags) to ("" to 0)
            val b = ByteArray(bufsize)
            val (n, from) = trying(false) { it.receive(b) }
            return b.copyOf(n) to (from?.pair() ?: ("" to 0))
        }

        open fun send(data: ByteArray, flags: Int = 0): Int {
            if (type == SOCK_DGRAM) return trying(true) { if (it.send(data, null)) data.size else null }
            return if (data.isEmpty()) 0 else piece(data, 0, ends(wait))
        }

        private fun piece(data: ByteArray, from: Int, end: Long?): Int = trying(true, end) { some(it.write(data, from, data.size - from)) }

        /** The time there is is for all of it, as in Python. */
        open fun sendall(data: ByteArray, flags: Int = 0) {
            val end = ends(wait)
            var gone = 0
            while (gone < data.size) gone += piece(data, gone, end)
        }

        /** As one `sendall` after the other. What there is room for goes out in one piece. */
        internal open fun sendall(first: ByteArray, data: ByteArray) {
            val end = ends(wait)
            var gone = if (first.isEmpty()) 0 else trying(true, end) { some(it.write(first, data)) }
            while (gone < first.size) gone += piece(first, gone, end)
            gone -= first.size
            while (gone < data.size) gone += piece(data, gone, end)
        }

        open fun sendto(data: ByteArray, address: Pair<String, Int>): Int {
            val to = at(address, "sendto")
            trying(true) { if (it.send(data, to)) true else null }
            return data.size
        }

        /** "", 0 for one end of a [socketpair]. */
        open fun getsockname(): Pair<String, Int> = line.here()?.pair() ?: (if (family == AF_INET6) "::" else if (family == AF_INET) "0.0.0.0" else "") to 0

        open fun getpeername(): Pair<String, Int> = line.there()?.pair() ?: if (family == AF_UNIX) "" to 0 else throw notConnected()

        /** `value`: a number, true or false, or the bytes of what C has there. */
        open fun setsockopt(level: Int, optname: Int, value: Any) =
            line.set(level, optname, value as? ByteArray ?: int(value).let { n -> ByteArray(4) { (n shr (8 * it)).toByte() } })

        open fun shutdown(how: Int) {
            if (how !in 0..2) throw OSError(22, "Invalid argument")
            line.shutdown(how)
        }

        open fun close() {
            val now = counting.hold { (shut || files <= 0).also { shut = true } }
            if (now) grip.close()
        }

        /**
         * A file to read from ("rb"), to write to ("wb"), or both ("rwb"). What is written goes at once.
         *
         * @param buffering as Python's. Reading looks ahead always, so that `readline` is not one call of the system for each byte.
         */
        open fun makefile(mode: String = "rb", buffering: Int = -1): IO {
            if ('b' !in mode || mode.any { it !in "rwb" }) throw ValueError("invalid mode ${repr(mode)} (only r, w, b allowed)")
            counting.hold { files++ }
            return SocketFile(mode)
        }

        /** Python's SocketIO under a BufferedReader. It holds the socket, and the socket does not hold it. */
        private inner class SocketFile(private val mode: String) : IO {
            private var late = false
            private val from = BufferedReader(::more) {}
            override var closed = false

            private fun more(b: ByteArray): Int {
                if (late) throw OSError("cannot read from timed out object")
                try {
                    return recvInto(b, b.size)
                } catch (e: TimeoutError) {
                    late = true
                    throw e
                }
            }

            private fun check(may: Char) {
                if (closed) throw ValueError("I/O operation on closed file.")
                if (may !in mode) throw OSError(if (may == 'r') "not readable" else "not writable")
            }

            override fun read(n: Int): ByteArray = check('r').let { from.read(n) }

            override fun read1(n: Int): ByteArray = check('r').let { from.read1(n) }

            override fun readline(limit: Int): ByteArray = check('r').let { from.readline(limit) }

            override fun write(b: ByteArray): Int {
                check('w')
                sendall(b)
                return b.size
            }

            override fun fileno(): Int = ours()

            override fun close() {
                if (closed) return
                closed = true
                val last = counting.hold { --files <= 0 && shut }
                if (last) grip.close()
            }
        }

        internal val looksAhead: Boolean get() = peeked.isNotEmpty() || late != null

        override fun enter() = this

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }

        override fun toString() = "<socket.socket fd=${fileno()}, family=$family, type=$type, proto=$proto>"
    }

    fun socket(family: Int = AF_INET, type: Int = SOCK_STREAM, proto: Int = 0, fileno: Int? = null): socket =
        object : socket(family, type, proto, fileno, Unit) {}

    /** The addresses of a name or of an address, of one kind when `family` is not 0. */
    private fun found(host: String, family: Int): List<At> {
        val name = idna(host).decode("ascii")
        val number = if (name.any { it.isWhitespace() }) null else atonOrNull(name)
        val all = if (number != null) listOf(At(number, 0)) else if (name.isEmpty()) emptyList() else lookUp(name)
        return all.filter { of(it, family) }.ifEmpty { throw nobody() }
    }

    private fun of(a: At, family: Int) = family == 0 || (a.ip.size == 4) == (family == AF_INET)

    private val SELF = listOf(At(ByteArray(16) { if (it == 15) 1 else 0 }, 0), At(byteArrayOf(127, 0, 0, 1), 0))

    data class AddrInfo(val family: Int, val type: Int, val proto: Int, val canonname: String, val sockaddr: Pair<String, Int>)

    fun getaddrinfo(host: String?, port: Any?, family: Int = 0, type: Int = 0, proto: Int = 0, flags: Int = 0): List<AddrInfo> {
        val n = when (port) {
            null -> 0
            is String -> port.toIntOrNull() ?: mapOf("http" to 80, "https" to 443)[port] ?: throw gaierror(EAI_SERVICE, "Service not supported")
            else -> int(port)
        }
        val kinds = listOf(SOCK_DGRAM to IPPROTO_UDP, SOCK_STREAM to IPPROTO_TCP).filter { (t, p) -> (type == 0 || t == type) && (proto == 0 || p == proto) }
        val all = if (host == null) SELF.filter { of(it, family) } else found(host, family)
        return all.flatMap { a -> kinds.map { (t, p) -> AddrInfo(if (a.ip.size == 4) AF_INET else AF_INET6, t, p, "", At(a.ip, n, a.zone).pair()) } }
    }

    fun gethostbyname(hostname: String): String = if (hostname.isEmpty()) "0.0.0.0" else found(hostname, AF_INET).first().name

    fun gethostname(): String = hostName()

    /** `timeout` is for each of the name's addresses. The last one's error when none is reached. */
    fun createConnection(address: Pair<String, Int>, timeout: Number? = null, sourceAddress: Pair<String, Int>? = null): socket {
        var wrong: OSError? = null
        for (a in getaddrinfo(address.first, address.second, 0, SOCK_STREAM)) {
            var s: socket? = null
            try {
                s = socket(a.family, a.type, a.proto)
                if (timeout != null) s.settimeout(timeout)
                if (sourceAddress != null) s.bind(sourceAddress)
                s.connect(a.sockaddr)
                return s
            } catch (e: OSError) {
                wrong = e
                s?.close()
            } catch (e: Throwable) {
                s?.close()
                throw e
            }
        }
        throw wrong ?: OSError("getaddrinfo returns an empty list")
    }

    fun createServer(address: Pair<String, Int>, family: Int = AF_INET, backlog: Int? = null, reusePort: Boolean = false): socket {
        val s = socket(family, SOCK_STREAM)
        try {
            s.setsockopt(SOL_SOCKET, SO_REUSEADDR, 1)
            if (reusePort) s.setsockopt(SOL_SOCKET, SO_REUSEPORT, 1)
            s.listens = backlog ?: 128
            s.bind(address)
            s.listen(backlog ?: 128)
            return s
        } catch (e: OSError) {
            s.close()
            throw OSError(e.errno, "${e.strerror} (while attempting to bind on address ${repr(address)})")
        }
    }

    /** Two ends of one line inside this program. Their address is "", 0. */
    fun socketpair(): Pair<socket, socket> =
        Line.pair().toList().map { socket(fileno = keep(it, AF_UNIX, SOCK_STREAM, 0)) }.let { (a, b) -> a to b }

    /** The 4 bytes of an address, which C lets one write in many ways: "127.1", "0x7f000001". */
    fun inetAton(ip: String): ByteArray = atonOrNull(ip) ?: throw OSError("illegal IP address string passed to inet_aton")

    private fun atonOrNull(ip: String): ByteArray? {
        val parts = ip.takeWhile { !it.isWhitespace() }.split('.')
        if (parts.size > 4) return null
        val all = parts.map { p ->
            val (digits, base) = if (p.startsWith("0x") || p.startsWith("0X")) p.drop(2) to 16 else if (p.length > 1 && p[0] == '0') p.drop(1) to 8 else p to 10
            (if (digits.isNotEmpty() && digits[0] in "+-") null else digits.toLongOrNull(base)) ?: return null
        }
        val last = 1L shl (8 * (5 - all.size))
        if (all.dropLast(1).any { it > 255 } || all.last() >= last) return null
        val n = all.dropLast(1).foldIndexed(all.last()) { i, sum, x -> sum or (x shl (24 - 8 * i)) }
        return ByteArray(4) { (n shr (24 - 8 * it)).toByte() }
    }

    fun inetNtoa(packed: ByteArray): String = if (packed.size == 4) ipaddress.IPv4Address(packed).toString() else throw OSError("packed IP wrong length")

    /** The network interfaces that have an address; Python tells the others too. */
    fun ifNameindex(): List<Pair<Int, String>> = interfaces().map { it.index to it.name }

    fun getfqdn(name: String = ""): String = name.strip().let { if (it.isEmpty() || it == "0.0.0.0" || it == "::") gethostname() else it }
}

object select {
    val POLLIN = 1
    val POLLPRI = 2
    val POLLOUT = 4
    val POLLERR = 8
    val POLLHUP = 16

    /** Looks at several sockets at once. */
    class Poll internal constructor() {
        private val all = LinkedHashMap<Int, Pair<socket.socket, Int>>()

        fun register(fd: socket.socket, eventmask: Int = POLLIN or POLLPRI or POLLOUT) {
            all[fd.fileno()] = fd to eventmask
        }

        fun unregister(fd: socket.socket) {
            all.remove(fd.fileno()) ?: throw KeyError(fd.toString())
        }

        /** The number of each one that is ready, and for what. `timeout` is in milliseconds, null for ever. */
        fun poll(timeout: Number? = null): List<Pair<Int, Int>> {
            fun those(mask: Int) = all.values.filter { it.second and mask != 0 }.map { it.first }
            val (read, write) = look(those(POLLIN), those(POLLOUT), timeout?.let { it.toDouble() / 1000 })
            return all.values.map { (s, _) -> s.fileno() to (if (s in read) POLLIN else 0) + (if (s in write) POLLOUT else 0) }.filter { it.second != 0 }
        }
    }

    fun poll(): Poll = Poll()

    /** Those that can be read and those that can be written, and an empty list: nothing here has the third kind. */
    fun select(
        rlist: List<socket.socket>, wlist: List<socket.socket>, xlist: List<socket.socket>, timeout: Number? = null,
    ): Triple<List<socket.socket>, List<socket.socket>, List<socket.socket>> =
        look(rlist, wlist, timeout).let { Triple(it.first, it.second, emptyList()) }

    private fun look(read: List<socket.socket>, write: List<socket.socket>, seconds: Number?): Pair<List<socket.socket>, List<socket.socket>> {
        val end = ends(seconds)
        if (read.any { it.looksAhead }) return read.filter { it.looksAhead } to emptyList()
        while (true) {
            val left = if (end == null) -1 else maxOf(0, end - nanos())
            val (r, w) = Line.watch(read.map { it.line }, write.map { it.line }, left)
            if (r.isNotEmpty() || w.isNotEmpty() || left == 0L) return read.filter { it.line in r } to write.filter { it.line in w }
            signal.raised()
        }
    }
}
