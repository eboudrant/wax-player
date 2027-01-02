/** Connections, names and addresses, through Java. */
package base

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.NetworkChannel
import java.nio.channels.SelectableChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

private const val PIECE = 131072

private val mac = systemName == "darwin"

/** The system's words, which is all that Java tells, and its number for them: on macOS, on Linux. */
private val NUMBERS =
    mapOf(
        "permission denied" to (13 to 13), "invalid argument" to (22 to 22), "too many open files" to (24 to 24), "broken pipe" to (32 to 32),
        "message too long" to (40 to 90), "address already in use" to (48 to 98), "can't assign requested address" to (49 to 99),
        "cannot assign requested address" to (49 to 99), "network is down" to (50 to 100), "network is unreachable" to (51 to 101),
        "software caused connection abort" to (53 to 103), "connection reset" to (54 to 104), "no buffer space available" to (55 to 105),
        "not connected" to (57 to 107), "operation timed out" to (60 to 110), "connection timed out" to (60 to 110), "connection refused" to (61 to 111),
        "host is down" to (64 to 112), "no route to host" to (65 to 113), "protocol not available" to (42 to 92), "operation not permitted" to (1 to 1),
        "address family not supported" to (47 to 97), "destination address required" to (39 to 89),
    )

private fun trouble(mac_: Int, linux: Int, words: String) = socket.trouble(if (mac) mac_ else linux, words)

private fun way(six: Boolean) = if (six) StandardProtocolFamily.INET6 else StandardProtocolFamily.INET

/** All that Java throws here comes out as ours. */
private inline fun <T> ours(work: () -> T): T =
    try {
        work()
    } catch (e: java.nio.channels.ClosedChannelException) {
        throw OSError(9, "Bad file descriptor")
    } catch (e: java.io.IOException) {
        val words = e.message ?: ""
        val (a, b) = NUMBERS.entries.firstOrNull { it.key in words.lowercase() }?.value ?: throw OSError(5, words)
        throw trouble(a, b, if (words == "Connection reset") "Connection reset by peer" else words.substringBefore(": no further information").removeSuffix(" (connect failed)"))
    } catch (e: java.nio.channels.NotYetConnectedException) {
        throw socket.notConnected()
    } catch (e: java.nio.channels.AlreadyConnectedException) {
        throw trouble(56, 106, if (mac) "Socket is already connected" else "Transport endpoint is already connected")
    } catch (e: java.nio.channels.ConnectionPendingException) {
        throw trouble(37, 114, "Operation already in progress")
    } catch (e: java.nio.channels.AlreadyBoundException) {
        throw OSError(22, "Invalid argument")
    } catch (e: java.nio.channels.UnsupportedAddressTypeException) {
        throw trouble(47, 97, if (mac) "Address family not supported by protocol family" else "Address family not supported by protocol")
    }

private fun of(a: At) =
    InetSocketAddress(if (a.zone.isEmpty()) InetAddress.getByAddress(a.ip) else ours { InetAddress.getByName("${a.name}%${a.zone}") }, a.port)

private fun at(a: InetAddress, port: Int): At {
    val six = a as? java.net.Inet6Address
    return At(a.address, port, six?.scopedInterface?.name ?: six?.scopeId?.takeIf { it > 0 }?.toString() ?: "")
}

private fun at(a: SocketAddress?): At? = (a as? InetSocketAddress)?.let { at(it.address, it.port) }

/** An open connection, or a port that is listened at. None of its calls waits, but for [ready]. */
internal class Line(private var channel: SelectableChannel, private val six: Boolean = false) {
    /** Who waits for it at this moment. */
    val watchers: MutableSet<Selector> = ConcurrentHashMap.newKeySet()
    private val asked = LinkedHashMap<java.net.SocketOption<*>, Any>()

    @Volatile
    private var shut = 0

    init {
        ours { channel.configureBlocking(false) }
        synchronized(all) { all.add(this) }
    }


    private val stream get() = channel as? SocketChannel ?: throw socket.notConnected()

    /** What `setsockopt` takes: a number is 4 bytes, the smallest first. */
    fun set(level: Int, name: Int, value: ByteArray) =
        ours {
            val n = value.take(4).foldIndexed(0) { i, all, b -> all or ((b.toInt() and 255) shl (8 * i)) }
            fun card(ip: ByteArray, otherwise: OSError = socket.notOurs()) = NetworkInterface.getByInetAddress(InetAddress.getByAddress(ip)) ?: throw otherwise
            when (level to name) {
                socket.SOL_SOCKET to socket.SO_REUSEADDR -> put(StandardSocketOptions.SO_REUSEADDR, n != 0)
                socket.SOL_SOCKET to socket.SO_REUSEPORT -> put(StandardSocketOptions.SO_REUSEPORT, n != 0)
                socket.SOL_SOCKET to socket.SO_KEEPALIVE -> put(StandardSocketOptions.SO_KEEPALIVE, n != 0)
                socket.SOL_SOCKET to socket.SO_BROADCAST -> put(StandardSocketOptions.SO_BROADCAST, n != 0)
                socket.SOL_SOCKET to socket.SO_RCVBUF -> put(StandardSocketOptions.SO_RCVBUF, n)
                socket.SOL_SOCKET to socket.SO_SNDBUF -> put(StandardSocketOptions.SO_SNDBUF, n)
                socket.SOL_SOCKET to socket.SO_LINGER -> put(StandardSocketOptions.SO_LINGER, if (n == 0) -1 else value[4].toInt() and 255)
                socket.IPPROTO_TCP to socket.TCP_NODELAY -> put(StandardSocketOptions.TCP_NODELAY, n != 0)
                socket.IPPROTO_IP to socket.IP_MULTICAST_TTL -> put(StandardSocketOptions.IP_MULTICAST_TTL, n)
                socket.IPPROTO_IP to socket.IP_MULTICAST_LOOP -> put(StandardSocketOptions.IP_MULTICAST_LOOP, n != 0)
                socket.IPPROTO_IP to socket.IP_MULTICAST_IF -> put(StandardSocketOptions.IP_MULTICAST_IF, card(value))
                socket.IPPROTO_IP to socket.IP_ADD_MEMBERSHIP ->
                    (channel as DatagramChannel).join(InetAddress.getByAddress(value.copyOf(4)), card(value.copyOfRange(4, 8), if (mac) socket.notOurs() else OSError(19, "No such device")))
                else -> throw trouble(42, 92, "Protocol not available")
            }
        }

    private fun <T : Any> put(option: java.net.SocketOption<T>, value: T) {
        try {
            (channel as NetworkChannel).setOption(option, value)
        } catch (e: UnsupportedOperationException) {
            throw trouble(42, 92, "Protocol not available")
        }
        asked[option] = value
    }

    /** With a `backlog` it listens there at once. */
    fun bind(to: At, backlog: Int?) =
        ours {
            when (val c = channel) {
                is DatagramChannel -> c.bind(of(to))
                is SocketChannel -> if (backlog == null) c.bind(of(to)) else serve(of(to), backlog)
                else -> throw OSError(22, "Invalid argument")
            }
            Unit
        }

    fun listen(backlog: Int) =
        ours {
            val c = channel
            if (c is SocketChannel) serve(c.localAddress, backlog)
        }

    /** Java has a kind of its own for a port that is listened at: this one takes the place of the other, with what was set there. */
    @Suppress("UNCHECKED_CAST")
    private fun serve(to: SocketAddress?, backlog: Int) {
        val c = ServerSocketChannel.open(way(six))
        try {
            c.setOption(StandardSocketOptions.SO_REUSEADDR, false)
            for ((option, value) in asked) if (option in c.supportedOptions()) c.setOption(option as java.net.SocketOption<Any>, value)
            c.configureBlocking(false)
            channel.close()
            c.bind(to, maxOf(1, backlog))
        } catch (e: java.io.IOException) {
            c.close()
            throw e
        }
        channel = c
    }

    /** True: it is there already. Else it is once [ready] says so, and [connected] tells how it went. */
    fun connect(to: At): Boolean =
        ours {
            val c = channel
            if (c is DatagramChannel) c.connect(of(to)).let { true } else stream.connect(of(to))
        }

    fun connected(): Boolean = ours { stream.finishConnect() }

    /** Who came, and from where: null where the system does not name it. Null: nobody is there yet. */
    fun accept(): Pair<Line, At?>? =
        ours { (channel as? ServerSocketChannel ?: throw OSError(22, "Invalid argument")).accept()?.let { Line(it) to at(it.remoteAddress) } }

    /** How many bytes came: 0 for none yet, -1 at the end. */
    fun read(b: ByteArray, n: Int): Int = ours { stream.read(ByteBuffer.wrap(b, 0, minOf(n, PIECE))) }

    /** How many bytes were taken: 0 when there is no room now. */
    fun write(b: ByteArray, from: Int, n: Int): Int {
        if (shut and 2 != 0) throw socket.trouble(32, "Broken pipe")
        return ours { stream.write(ByteBuffer.wrap(b, from, minOf(n, PIECE))) }
    }

    /** All of `first` and then `b` from its beginning: how many bytes of both were taken. */
    fun write(first: ByteArray, b: ByteArray): Int {
        if (shut and 2 != 0) throw socket.trouble(32, "Broken pipe")
        return ours { stream.write(arrayOf(ByteBuffer.wrap(first), ByteBuffer.wrap(b, 0, minOf(b.size, PIECE)))).toInt() }
    }

    /** One packet: its length, and who sent it. What `b` has no room for is lost. Null: none yet. */
    fun receive(b: ByteArray): Pair<Int, At?>? =
        ours {
            val to = ByteBuffer.wrap(b)
            (channel as DatagramChannel).receive(to)?.let { to.position() to at(it) }
        }

    /** One packet, `to` null for the one it is connected to. False: there is no room now. */
    fun send(b: ByteArray, to: At?): Boolean =
        ours {
            val c = channel as DatagramChannel
            (if (to == null) c.write(ByteBuffer.wrap(b)) else c.send(ByteBuffer.wrap(b), of(to))) > 0 || b.isEmpty()
        }

    fun here(): At? = ours { at((channel as NetworkChannel).localAddress) }

    fun there(): At? = ours { at((channel as? SocketChannel)?.remoteAddress ?: (channel as? DatagramChannel)?.remoteAddress) }

    val isConnected: Boolean get() = (channel as? SocketChannel)?.isConnected ?: (channel as? DatagramChannel)?.isConnected ?: false

    /** 0: nothing is read any more, 1: nothing is written, 2: both. Who waits for it wakes up. */
    fun shutdown(how: Int) =
        ours {
            shut = shut or (how + 1)
            if (how != 1) stream.shutdownInput()
            if (how != 0) stream.shutdownOutput()
            watchers.forEach { it.wakeup() }
        }

    /** Who waits for it wakes up, and finds it closed. Java closes it in truth only once they have let go of it: a port would be listened at till then. */
    fun close() =
        ours {
            channel.close()
            val end = nanos() + 1_000_000_000
            while (watchers.isNotEmpty() && nanos() < end) {
                watchers.forEach { it.wakeup() }
                Thread.yield()
            }
        }

    private fun ops(write: Boolean): Int =
        when (val c = channel) {
            is ServerSocketChannel -> SelectionKey.OP_ACCEPT
            is SocketChannel -> if (!write) SelectionKey.OP_READ else if (c.isConnectionPending) SelectionKey.OP_CONNECT else SelectionKey.OP_WRITE
            else -> if (write) SelectionKey.OP_WRITE else SelectionKey.OP_READ
        }

    /** Waits until something can be read (or taken), or written. Ends after `nanos` (below 0: never), when it is closed or shut, or when a signal came. True: it can. */
    fun ready(write: Boolean, nanos: Long): Boolean =
        watch(if (write) emptyList() else listOf(this), if (write) listOf(this) else emptyList(), nanos).let { (a, b) -> a.isNotEmpty() || b.isNotEmpty() }

    companion object {
        private val all: MutableSet<Line> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

        /**
         * Another program takes this one's place: its ports are free, as the system makes them free in Python. Java keeps one that is closed as long as somebody
         * watches it: so who waits is woken, and has let go of it before this ends.
         */
        fun closeAll() {
            val mine = synchronized(all) { all.toList() }
            for (l in mine) runCatching { l.channel.close() }
            val end = System.nanoTime() + 3_000_000_000
            while (mine.any { it.channel.isRegistered } && System.nanoTime() < end) {
                for (l in mine) l.watchers.toList().forEach { runCatching { it.wakeup() } }
                Thread.sleep(2)
            }
        }

        private val spare = ConcurrentLinkedDeque<Selector>()

        /** As [ready], for several: those that can be read, and those that can be written. */
        fun watch(toRead: List<Line>, toWrite: List<Line>, nanos: Long): Pair<List<Line>, List<Line>> =
            ours {
                val s = spare.poll() ?: Selector.open()
                val all = (toRead + toWrite).distinct()
                try {
                    all.forEach { it.watchers.add(s) }
                    fun ops(l: Line) = (if (l in toRead) l.ops(false) else 0) or (if (l in toWrite) l.ops(true) else 0)
                    val keys = all.associateWith { it.channel.register(s, ops(it)) }
                    if (nanos < 0) s.select() else if (nanos == 0L) s.selectNow() else s.select((nanos + 999_999) / 1_000_000)
                    Thread.interrupted() // whoever waits looks what came: `signal.raised`
                    val ready = keys.mapValues { (_, key) -> if (key.isValid && key in s.selectedKeys()) key.readyOps() else 0 }
                    val give = SelectionKey.OP_WRITE or SelectionKey.OP_CONNECT
                    toRead.filter { ready.getValue(it) and give.inv() != 0 } to toWrite.filter { ready.getValue(it) and give != 0 }
                } finally {
                    s.keys().forEach { it.cancel() }
                    s.selectedKeys().clear()
                    s.selectNow() // lets go of them
                    all.forEach { it.watchers.remove(s) }
                    spare.push(s)
                }
            }

        fun tcp(six: Boolean): Line = ours { Line(SocketChannel.open(way(six)), six) }

        fun udp(six: Boolean): Line = ours { Line(DatagramChannel.open(way(six)), six) }

        /** Two ends of one line that leaves this program nowhere. Java needs a file for it, in a folder that nobody else can look into. */
        fun pair(): Pair<Line, Line> =
            ours {
                val room = System.getProperty("java.io.tmpdir").let { if (it.length < 80) it else "/tmp" } // such a name may have 104 letters
                val folder = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of(room), "p")
                val at = java.net.UnixDomainSocketAddress.of(folder.resolve("s"))
                try {
                    ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { door ->
                        door.bind(at)
                        val a = SocketChannel.open(at)
                        Line(a) to Line(door.accept())
                    }
                } finally {
                    java.nio.file.Files.deleteIfExists(at.path)
                    java.nio.file.Files.delete(folder)
                }
            }
    }
}

/** A name's addresses, in the system's order. Java would remember them for a while. */
internal fun lookUp(host: String): List<At> {
    Names
    try {
        return InetAddress.getAllByName(host).map { at(it, 0) }
    } catch (e: java.net.UnknownHostException) {
        throw socket.nobody()
    }
}

private object Names {
    init {
        java.security.Security.setProperty("networkaddress.cache.ttl", "0")
        java.security.Security.setProperty("networkaddress.cache.negative.ttl", "0")
        if (System.getProperty("java.net.preferIPv6Addresses") == null) System.setProperty("java.net.preferIPv6Addresses", "system")
    }
}

/** The name this machine has for itself. */
internal fun hostName(): String {
    Names
    return try {
        InetAddress.getLocalHost().hostName
    } catch (e: java.net.UnknownHostException) { // nobody else knows it, but Java tells it
        e.message?.substringBefore(": ") ?: "localhost"
    }
}

/** The network interfaces that have an address. `flags` as in C, as far as Java knows them. */
internal fun interfaces(): List<Card> =
    ours {
        NetworkInterface.getNetworkInterfaces().asSequence().sortedBy { it.index }.map { i ->
            fun bit(on: Boolean, n: Int) = if (on) n else 0
            val flags = bit(i.isUp, 0x41) or bit(i.isLoopback, 8) or bit(i.isPointToPoint, 0x10) or bit(i.supportsMulticast(), if (mac) 0x8000 else 0x1000)
            Card(i.index, i.name, flags, i.inetAddresses.asSequence().map { it.address }.toList())
        }.toList()
    }

/** One part of a name as the net writes it: "été" is "xn--t-9fab". */
internal fun punycode(label: String): String =
    try {
        java.net.IDN.toASCII(label.replace("\u1e9e", "ss"), java.net.IDN.ALLOW_UNASSIGNED) // as Python: letters newer than the rule are let through
    } catch (e: IllegalArgumentException) {
        throw UnicodeError("'idna' codec can't encode ${repr(label)}: ${e.message}")
    }
