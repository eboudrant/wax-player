/** Connections, names and addresses, as the system has them. */
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package base

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlinx.cinterop.*
import system.*

private const val PIECE = 131072
private const val CLOSED = 1 shl 30

/** What a call about a connection gave, or what went wrong as Python's error. */
private fun given(x: Long): Long = if (x >= 0) x else throw (-x).toInt().let { socket.trouble(it, wordsOf(it)) }

/** Null: there is nothing for us now. */
private fun orLater(x: Long): Int? = if (x < 0 && s_later(x) == 1) null else given(x).toInt()

/** An address, as a call takes it: its bytes, its length, its port, its interface. */
private inline fun <T> At.seen(work: (CPointer<ByteVar>, Int, Int, CPointer<ByteVar>) -> T): T = ip.seen { a -> cText(zone).seen { z -> work(a, ip.size, port, z) } }

/** An address that a call tells: `ask` fills it in and gives its length, 0 for one of another kind. */
private inline fun addressOf(ask: (CPointer<ByteVar>, CPointer<IntVar>, CPointer<ByteVar>) -> Int): At? =
    memScoped {
        val port = alloc<IntVar>()
        val (ip, zone) = ByteArray(16) to ByteArray(64)
        val n = ip.seen { a -> zone.seen { z -> ask(a, port.ptr, z) } }
        if (n == 0) null else At(ip.copyOf(n), port.value, zone.untilZero().decodeToString())
    }

/**
 * A number that the system gave for something open, and that several threads use. It belongs to the next one as soon as the system has closed it. So that is
 * done only when nobody is in a call with it any more.
 */
internal class OpenNumber(val value: Int) {
    /** How many are in a call with it, and [CLOSED]. */
    private val at = AtomicInt(0)
    private val gone = AtomicInt(0)

    val isClosed: Boolean get() = at.load() and CLOSED != 0

    /** The system has it back. */
    val isGone: Boolean get() = gone.load() != 0

    fun enter() {
        if (at.incrementAndFetch() and CLOSED == 0) return
        leave()
        throw OSError(9, "Bad file descriptor")
    }

    fun leave() {
        if (at.decrementAndFetch() == CLOSED && gone.exchange(1) == 0) s_close(value)
    }

    inline fun <T> with(work: (Int) -> T): T {
        enter()
        try {
            return work(value)
        } finally {
            leave()
        }
    }

    /** From here on nobody enters, and the last one who leaves closes it. `wake`, only when somebody is inside: the number is still this one's there. */
    fun close(wake: () -> Unit = {}) {
        while (true) {
            val now = at.load()
            if (now and CLOSED != 0) return
            if (at.compareAndSet(now, (now + 1) or CLOSED)) break
        }
        try {
            if (at.load() != CLOSED + 1) wake()
        } finally {
            leave()
        }
    }
}

/** An open connection, or a port that is listened at. None of its calls waits, but for [ready]. */
internal class Line(number: Int, private val packets: Boolean = false, connected: Boolean = false) {
    private val number = OpenNumber(number)

    /** Who waits for it at this moment. */
    private val watchers = SharedList<Call>()

    @Volatile
    var isConnected: Boolean = connected
        private set

    /** The system itself wakes those who wait for a connection that ends. */
    private val wakes get() = isConnected && !packets

    /** Of a port that is listened at, for one who waits there: then that takes no number of the system's, of which there may be none left. */
    private val own = AtomicReference<Call?>(null)

    private inline fun <T> with(work: (Int) -> T): T = number.with(work)

    /** What `setsockopt` takes: a number is 4 bytes, the smallest first. */
    fun set(level: Int, name: Int, value: ByteArray) {
        with { n -> given(value.seen { s_option(n, level, name, it, value.size) }) }
    }

    /** With a `backlog` it listens there at once. */
    fun bind(to: At, backlog: Int?) {
        with { n -> given(to.seen { ip, length, port, zone -> s_bind(n, ip, length, port, zone) }) }
        if (backlog != null) listen(backlog)
    }

    fun listen(backlog: Int) {
        if (packets) return
        with { given(s_listen(it, maxOf(0, backlog))) }
        if (own.load() == null) keep(call())
    }

    /** True: it is there already. Else it is once [ready] says so, and [connected] tells how it went. */
    fun connect(to: At): Boolean = with { n -> (given(to.seen { ip, length, port, zone -> s_connect(n, ip, length, port, zone) }) == 1L).also { if (it) isConnected = true } }

    fun connected(): Boolean = with { n -> (given(s_connected(n)) == 1L).also { if (it) isConnected = true } }

    /** Who came, and from where: null where the system does not name it. Null: nobody is there yet. */
    fun accept(): Pair<Line, At?>? {
        var come: Int? = null
        val from = with { l ->
            addressOf { ip, port, zone ->
                memScoped {
                    val length = alloc<IntVar>()
                    come = orLater(s_accept(l, ip, length.ptr, port, zone))
                    if (come == null) 0 else length.value
                }
            }
        }
        return come?.let { Line(it, connected = true) to from }
    }

    /** How many bytes came: 0 for none yet, -1 at the end. */
    fun read(b: ByteArray, n: Int): Int {
        within(b.size, 0, n)
        val came = with { l -> orLater(b.seen { s_recv(l, it, minOf(n, PIECE).toLong()) }) }
        return if (came == null) 0 else if (came == 0 && n > 0) -1 else came
    }

    /** How many bytes were taken: 0 when there is no room now. */
    fun write(b: ByteArray, from: Int, n: Int): Int {
        within(b.size, from, n)
        return if (n == 0) 0 else with { l -> orLater(b.usePinned { s_send(l, it.addressOf(from), minOf(n, PIECE).toLong()) }) ?: 0 }
    }

    /** All of `first` and then `b` from its beginning: how many bytes of both were taken. */
    fun write(first: ByteArray, b: ByteArray): Int =
        with { l -> orLater(first.seen { x -> b.seen { y -> s_send_both(l, x, first.size.toLong(), y, minOf(b.size, PIECE).toLong()) } }) } ?: 0

    /** One packet: its length, and who sent it. What `b` has no room for is lost. Null: none yet. */
    fun receive(b: ByteArray): Pair<Int, At?>? {
        var n: Int? = null
        val from = with { l ->
            addressOf { ip, port, zone ->
                memScoped {
                    val length = alloc<IntVar>()
                    n = orLater(b.seen { s_recvfrom(l, it, b.size.toLong(), ip, length.ptr, port, zone) })
                    if (n == null) 0 else length.value
                }
            }
        }
        return n?.let { it to from }
    }

    /** One packet, `to` null for the one it is connected to. False: there is no room now. */
    fun send(b: ByteArray, to: At?): Boolean =
        with { l ->
            val n = b.seen { what ->
                if (to == null) s_send(l, what, b.size.toLong())
                else to.seen { ip, length, port, zone -> s_sendto(l, what, b.size.toLong(), ip, length, port, zone) }
            }
            orLater(n) != null
        }

    fun here(): At? = with { n -> addressOf { ip, port, zone -> given(s_name(n, 0, ip, port, zone)).toInt() } }

    fun there(): At? = if (!isConnected) null else with { n -> addressOf { ip, port, zone -> given(s_name(n, 1, ip, port, zone)).toInt() } }

    /** 0: nothing is read any more, 1: nothing is written, 2: both. Who waits for it wakes up. */
    fun shutdown(how: Int) {
        with { given(s_shutdown(it, how)) }
        watchers.copy().forEach { it.call() }
    }

    /** Who waits for it wakes up, and finds it closed. The port is free once this is done. */
    fun close() {
        if (number.isClosed) return
        number.close {
            if (wakes) s_shutdown(number.value, 2)
            watchers.copy().forEach { it.call() }
        }
        own.exchange(null)?.let { spare.add(it) }
        // the last one who leaves closes it, and all were told to
        val end = nanos() + 2_000_000_000
        while (!number.isGone && nanos() < end) s_pause(50_000)
    }

    /** For the next one who waits at this port; once it is closed, for any other. */
    private fun keep(call: Call) {
        val before = own.exchange(call)
        if (before != null) spare.add(before)
        if (number.isClosed) own.exchange(null)?.let { spare.add(it) }
    }

    /** Waits until something can be read (or taken), or written. Ends after `nanos` (below 0: never), when it is closed or shut, or when a signal came. True: it can. */
    fun ready(write: Boolean, nanos: Long): Boolean =
        watch(if (write) emptyList() else listOf(this), if (write) listOf(this) else emptyList(), nanos).let { (a, b) -> a.isNotEmpty() || b.isNotEmpty() }

    companion object {
        private val spare = SharedList<Call>()

        private fun call(): Call =
            try {
                spare.removeAt(0)
            } catch (e: IndexError) {
                Call()
            }

        /** As [ready], for several: those that can be read, and those that can be written. */
        fun watch(toRead: List<Line>, toWrite: List<Line>, nanos: Long): Pair<List<Line>, List<Line>> {
            val all = if (toRead.size + toWrite.size == 1) toRead + toWrite else (toRead + toWrite).distinct()
            val mine = callOfMain()
            val port = all.singleOrNull()
            val its = if (mine == null) port?.own?.exchange(null) else null
            val call = mine ?: its ?: if (all.all { it.wakes }) null else call()
            var inside = 0
            try {
                if (call != null) all.forEach { it.watchers.add(call) }
                for (l in all) {
                    l.number.enter()
                    inside++
                }
                val many = all.size + (if (call == null) 0 else 1)
                val numbers = IntArray(many) { if (it < all.size) all[it].number.value else call!!.number }
                val want = IntArray(many) { if (it >= all.size) 1 else (if (all[it] in toRead) 1 else 0) or (if (all[it] in toWrite) 2 else 0) }
                val got = look(numbers, want, nanos)
                if (got.all { it == 0 }) return emptyList<Line>() to emptyList()
                fun those(from: List<Line>, bit: Int) = from.filter { got[all.indexOf(it)] and (bit or 4) != 0 }
                return those(toRead, 1) to those(toWrite, 2)
            } finally {
                for (i in 0 until inside) all[i].number.leave()
                if (call != null) {
                    all.forEach { it.watchers.remove(call) }
                    call.taken()
                    if (its != null) port!!.keep(its) else if (mine == null) spare.add(call)
                }
            }
        }

        fun tcp(six: Boolean): Line = Line(given(s_socket(if (six) 1 else 0, 0)).toInt())

        fun udp(six: Boolean): Line = Line(given(s_socket(if (six) 1 else 0, 1)).toInt(), packets = true)

        /** Two ends of one line that leaves this program nowhere. */
        fun pair(): Pair<Line, Line> = twoOf { s_socketpair(it) }.let { (a, b) -> Line(a, connected = true) to Line(b, connected = true) }
    }
}

/** A name's addresses, in the system's order. */
internal fun lookUp(host: String): List<At> {
    val most = 64
    val b = ByteArray(84 * most)
    val n = cText(host).seen { name -> b.seen { s_lookup(name, it, most) } }.toInt()
    if (n < 0) {
        val code = -1_000_000 - n
        val number = if (isMac) code else -code
        throw if (number == socket.EAI_NONAME) socket.nobody() else socket.gaierror(number, s_lookup_words(number)?.let { bytesAt(it).decodeToString() })
    }
    return List(n) { (84 * it).let { at -> At(b.copyOfRange(at + 4, at + 4 + b[at]), 0, b.untilZero(at + 20).decodeToString()) } }.distinctBy { it.pair() }
}

/** The name this machine has for itself. */
internal fun hostName(): String = written { to, size -> s_hostname(to, size) }

/** The network interfaces that have an address. `flags` as in C. */
internal fun interfaces(): List<Card> {
    val most = 512
    val b = ByteArray(96 * most)
    val n = told(b.seen { s_interfaces(it, most) }).toInt()
    fun number(at: Int) = (3 downTo 0).fold(0) { all, i -> (all shl 8) or (b[at + i].toInt() and 255) }
    val all = List(n) { (96 * it).let { at -> Card(number(at), b.untilZero(at + 28).decodeToString(), number(at + 4), listOf(b.copyOfRange(at + 12, at + 12 + number(at + 8)))) } }
    return all.groupBy { it.index }.entries.sortedBy { it.key }.map { (index, same) -> Card(index, same[0].name, same[0].flags, same.flatMap { it.addresses }) }
}

// ── names with other letters than a to z ──

/** Taken out of a name before it is compared (RFC 3454, B.1). */
private val NOTHING = setOf(0xAD, 0x34F, 0x1806, 0x180B, 0x180C, 0x180D, 0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF) + (0xFE00..0xFE0F)

private fun prepared(label: String): String {
    val kept = pointsOf(label).filter { it !in NOTHING }.joinToString("") { codePointText(it) }
    val first = normalized("NFKC", folded(kept))
    val out = normalized("NFKC", folded(first))
    for (c in pointsOf(out)) {
        val kind = kindOf(c)
        if (c > 127 && kind in listOf("Zs", "Zl", "Zp", "Cc", "Co", "Cs") || c in 0xFFF9..0xFFFD || c in 0x2FF0..0x2FFB || c in 0x206A..0x206F || c == 0x200E || c == 0x200F)
            throw UnicodeError("'idna' codec can't encode ${repr(label)}: Invalid character ${repr(codePointText(c))}")
    }
    return out
}

/** One part of a name as the net writes it: "été" is "xn--t-9fab". */
internal fun punycode(label: String): String {
    if (label.isascii()) return label
    val x = prepared(label)
    if (x.isascii()) return x
    if (x.startsWith("xn--")) throw UnicodeError("'idna' codec can't encode ${repr(label)}: Label starts with ACE prefix")
    val all = pointsOf(x)
    val out = StringBuilder("xn--")
    for (c in all) if (c < 128) out.append(c.toChar())
    val plain = all.count { it < 128 }
    if (plain > 0) out.append('-')
    // RFC 3492
    var (n, delta, bias) = Triple(128, 0, 72)
    var done = plain
    while (done < all.size) {
        val next = all.filter { it >= n }.min()
        delta += (next - n) * (done + 1)
        n = next
        for (c in all) {
            if (c < n) delta++
            if (c != n) continue
            var q = delta
            var k = 36
            while (true) {
                val t = if (k <= bias) 1 else if (k >= bias + 26) 26 else k - bias
                if (q < t) break
                out.append("abcdefghijklmnopqrstuvwxyz0123456789"[t + (q - t) % (36 - t)])
                q = (q - t) / (36 - t)
                k += 36
            }
            out.append("abcdefghijklmnopqrstuvwxyz0123456789"[q])
            var d = if (done == plain) delta / 700 else delta / 2
            d += d / (done + 1)
            var more = 0
            while (d > 455) {
                d /= 35
                more += 36
            }
            bias = more + 36 * d / (d + 38)
            delta = 0
            done++
        }
        delta++
        n++
    }
    return out.toString()
}
