package base

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3. */
class SocketTest {
    private val open = mutableListOf<socket.socket>()

    @After fun end() = open.forEach { it.close() }

    private fun <T : socket.socket> keep(s: T): T = s.also { open.add(it) }

    /** Two ends of a line by TCP on this machine: who called, and who was called. */
    private fun line(): Pair<socket.socket, socket.socket> {
        val door = keep(socket.createServer("127.0.0.1" to 0))
        val a = keep(socket.createConnection(door.getsockname(), timeout = 5))
        return a to keep(door.accept().first)
    }

    private fun took(work: () -> Unit): Double = time.monotonic().let { began -> work(); time.monotonic() - began }

    /** The system takes a part of them only: once it ends inside the first piece, once inside the second. Nobody reads before that. */
    @Test
    fun two_pieces_of_which_a_part_is_taken() {
        for ((n, m) in listOf(3_000_000 to 20, 20 to 3_000_000)) {
            val (a, b) = socket.socketpair()
            keep(a)
            keep(b)
            val (x, y) = ByteArray(n) { (it * 3).toByte() } to ByteArray(m) { (it * 7).toByte() }
            a.settimeout(0.05)
            assertThrows(TimeoutError::class.java) { a.sendall(x, y) }
            var there = 0
            b.settimeout(0.05)
            val came = ByteSink()
            suppress<TimeoutError> { while (true) came.write(b.recv(65536).also { there += it.size }) }
            assertTrue("$there of $n and $m", there in 21 until n + m && (if (n > m) there < n else there > n))
            assertTrue("what was taken is the beginning", came.bytes().contentEquals((x + y).copyOf(there)))
        }
        // the same, read slowly: all of it arrives, and once
        for ((n, m) in listOf(3_000_000 to 20, 20 to 3_000_000)) {
            val (a, b) = socket.socketpair()
            keep(a)
            keep(b)
            b.settimeout(10)
            val (x, y) = ByteArray(n) { (it * 3).toByte() } to ByteArray(m) { (it * 7).toByte() }
            val t = threading.Thread(target = { a.sendall(x, y); a.shutdown(socket.SHUT_WR) }, daemon = true).also { it.start() }
            t.join(0.1)
            assertTrue("it waits for room", t.isAlive())
            val came = ByteSink()
            while (true) came.write(b.recv(50_001).also { if (it.isEmpty()) break })
            t.join(10)
            assertTrue("$n $m", came.bytes().contentEquals(x + y))
        }
    }

    @Test
    fun two_pieces_in_one() {
        val (a, b) = socket.socketpair()
        keep(a)
        keep(b)
        b.settimeout(10)
        for ((n, m) in listOf(0 to 0, 0 to 5, 5 to 0, 200 to 3_000, 300_000 to 7, 300 to 2_000_000)) {
            val (x, y) = ByteArray(n) { it.toByte() } to ByteArray(m) { (it * 7).toByte() }
            val t = threading.Thread(target = { a.sendall(x, y) }, daemon = true).also { it.start() }
            val came = ByteSink()
            while (came.size < n + m) came.write(b.recv(65536))
            t.join()
            assertTrue("$n $m", came.bytes().contentEquals(x + y))
        }
        a.settimeout(0.05)
        assertThrows(TimeoutError::class.java) { a.sendall(ByteArray(10), ByteArray(20_000_000)) }
        b.close()
        assertThrows(OSError::class.java) { a.sendall(ByteArray(10), ByteArray(20_000_000)) }
    }

    @Test
    fun there_and_back() {
        val (a, b) = line()
        assertEquals(a.getsockname(), b.getpeername())
        assertEquals("127.0.0.1", a.getpeername().first)
        assertEquals(listOf(5.0, null), listOf(a.gettimeout(), b.gettimeout()))
        a.sendall("hello".encode())
        assertEquals("hel", b.recv(3).decode())
        val into = ByteArray(10)
        assertEquals(2, b.recvInto(into, 5))
        assertEquals("lo", into.copyOf(2).decode())
        a.shutdown(socket.SHUT_WR)
        assertEquals(0, b.recv(3).size)
        b.sendall("still".encode())
        assertEquals("still", a.recv(9).decode())
        assertThrows(BrokenPipeError::class.java) { a.sendall("x".encode()) }
    }

    @Test
    fun much_at_once() {
        val (a, b) = line()
        val data = ByteArray(8_000_000) { (it * 7).toByte() }
        val t = threading.Thread(target = { a.sendall(data); a.close() })
        t.start()
        val got = b.makefile("rb").read()
        t.join()
        assertArrayEquals(data, got)
    }

    @Test
    fun each_wait_has_an_end() {
        val (a, b) = line()
        a.settimeout(0.15)
        val e = assertThrows(TimeoutError::class.java) { took { a.recv(1) } }
        assertEquals(listOf("timed out", null), listOf(e.message, e.errno))
        val all = took { assertThrows(TimeoutError::class.java) { a.sendall(ByteArray(30_000_000)) } }
        assertTrue("one time for all of it: $all", all in 0.1..2.0)
        val door = keep(socket.createServer("127.0.0.1" to 0)).also { it.settimeout(0.05) }
        assertThrows(TimeoutError::class.java) { door.accept() }
        b.settimeout(0)
        // what was sent is still on its way for a moment: until nothing has come for a while
        while (select.select(listOf(b), emptyList(), emptyList(), 0.3).first.isNotEmpty()) b.recv(1_000_000)
        assertEquals("Resource temporarily unavailable", assertThrows(BlockingIOError::class.java) { b.recv(1) }.strerror)
        assertThrows(ValueError::class.java) { b.settimeout(-1) }
    }

    @Test
    fun what_another_thread_does_wakes_who_waits() {
        for (how in listOf("shutdown", "close", "the other side")) {
            val (a, b) = line()
            a.settimeout(null)
            threading.Timer(0.1, { when (how) { "shutdown" -> a.shutdown(socket.SHUT_RDWR); "close" -> a.close(); else -> b.close() } }).start()
            val t = took { if (how == "close") assertEquals(9, assertThrows(OSError::class.java) { a.recv(1) }.errno) else assertEquals(how, 0, a.recv(1).size) }
            assertTrue("$how: $t", t < 3)
        }
    }

    @Test
    fun a_port_is_free_once_it_is_closed() {
        repeat(30) {
            val door = socket.createServer("127.0.0.1" to 0)
            val at = door.getsockname()
            val t = threading.Thread(target = { assertThrows(OSError::class.java) { door.accept() } })
            t.start()
            if (it % 2 == 0) time.sleep(0.002)
            door.close()
            assertThrows("somebody waited there", ConnectionRefusedError::class.java) { socket.createConnection(at, timeout = 5) }
            t.join()
        }
    }

    @Test
    fun a_reset() {
        val (a, b) = line()
        a.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0))
        a.close()
        assertEquals("[Errno ${errno.ECONNRESET}] Connection reset by peer", s(assertThrows(ConnectionResetError::class.java) { b.recv(1) }))
    }

    @Test
    fun what_goes_wrong() {
        val s = keep(socket.socket())
        s.bind("127.0.0.1" to 0)
        val (_, port) = s.getsockname()
        assertTrue(port > 0)
        val free = socket.createServer("127.0.0.1" to 0).let { it.getsockname().also { _ -> it.close() } }
        assertEquals("Connection refused", assertThrows(ConnectionRefusedError::class.java) { socket.createConnection(free, timeout = 5) }.strerror)
        assertEquals(errno.EADDRINUSE, assertThrows(OSError::class.java) { keep(socket.socket()).bind("127.0.0.1" to port) }.errno)
        s.listen()
        keep(socket.createConnection("127.0.0.1" to port)).close()
        assertEquals("Address already in use (while attempting to bind on address ('127.0.0.1', $port))", assertThrows(OSError::class.java) { socket.createServer("127.0.0.1" to port) }.strerror)
        assertThrows(OverflowError::class.java) { keep(socket.socket()).connect("127.0.0.1" to 70000) }
        val none = keep(socket.socket())
        assertEquals("0.0.0.0" to 0, none.getsockname())
        for (ask in listOf<() -> Any?>({ none.getpeername() }, { none.recv(1) }, { none.shutdown(socket.SHUT_RDWR) })) assertThrows(OSError::class.java) { ask() }
        none.close()
        assertEquals(-1, none.fileno())
        assertEquals(9, assertThrows(OSError::class.java) { none.recv(1) }.errno)
        none.close()
        // EAI_AGAIN: no DNS server answered, as in Python on a machine without a network
        val again = if (sys.platform == "darwin") 2 else -3
        val unknown = assertThrows(socket.gaierror::class.java) { socket.createConnection("nobody.invalid" to 1) }
        assertTrue("a host name that does not exist: $unknown", unknown.errno in listOf(socket.EAI_NONAME, again))
    }

    @Test
    fun a_file_made_of_it() {
        val (a, b) = line()
        a.sendall("one\ntwo\r\nlast".encode())
        a.close()
        val f = b.makefile("rb", -1)
        assertEquals("one\n", f.readline().decode())
        assertEquals("tw", f.readline(2).decode())
        assertEquals("o\r\nl", f.read(4).decode())
        b.close()
        assertTrue("the file has it still", b.fileno() > 0)
        assertEquals("as", f.read1(2).decode())
        assertEquals("t", f.read(100).decode())
        assertEquals(0, f.read().size)
        f.close()
        assertEquals(-1, b.fileno())
        assertEquals("I/O operation on closed file.", assertThrows(ValueError::class.java) { f.read() }.message)
    }

    @Test
    fun a_file_after_its_time() {
        val (a, b) = line()
        b.settimeout(0.05)
        val f = b.makefile("rb")
        a.sendall("abc".encode())
        assertThrows(TimeoutError::class.java) { f.read(4) }
        a.sendall("d".encode())
        assertEquals("cannot read from timed out object", assertThrows(OSError::class.java) { f.read(4) }.message)
    }

    @Test
    fun a_second_close_ends_what_was_left() {
        val (a, b) = line()
        b.makefile("rb")
        b.close()
        b.close()
        assertEquals(0, a.recv(1).size)
    }

    /** As `server/outward.py` does: each read has what is left of the time. */
    private class InTime(fileno: Int) : socket.socket(fileno = fileno) {
        var reads = 0

        override fun recvInto(buffer: ByteArray, nbytes: Int, flags: Int): Int {
            reads++
            settimeout(2)
            return super.recvInto(buffer, nbytes, flags)
        }
    }

    @Test
    fun given_to_a_class_of_ones_own() {
        val (a, b) = socket.socketpair().also { (a, b) -> keep(a); keep(b) }
        val n = a.detach()
        assertEquals(-1, a.fileno())
        val mine = keep(InTime(n))
        assertEquals(n, mine.fileno())
        b.sendall("line\n".encode())
        assertEquals("line\n", mine.makefile("rb").readline().decode())
        assertEquals(listOf<Any?>(1, 2.0), listOf(mine.reads, mine.gettimeout()))
        assertEquals("no address", "" to 0, mine.getsockname())
        assertThrows(OSError::class.java) { InTime(n) }
        mine.close()
    }

    @Test
    fun whether_somebody_is_still_there() {
        val (a, b) = line()
        val look = select.poll()
        look.register(b, select.POLLIN)
        assertEquals(emptyList<Any>(), look.poll(0))
        a.sendall("x".encode())
        assertEquals(listOf(b.fileno() to select.POLLIN), look.poll(1000))
        assertEquals("x", b.recv(1, socket.MSG_PEEK).decode())
        assertEquals("looked at, not taken", listOf(b.fileno() to select.POLLIN), look.poll(0))
        assertEquals("x", b.recv(5).decode())
        assertEquals(emptyList<Any>(), look.poll(0))
        a.close()
        assertEquals(1, look.poll(1000).size)
        assertEquals("gone", 0, b.recv(1, socket.MSG_PEEK).size)
    }

    @Test
    fun several_at_once() {
        val (a, b) = line()
        val (c, d) = line()
        assertEquals(Triple(emptyList<Any>(), emptyList<Any>(), emptyList<Any>()), select.select(listOf(a, b, c, d), emptyList(), emptyList(), 0.02))
        c.sendall("x".encode())
        val (read, write, _) = select.select(listOf(b, d), listOf(a), emptyList(), 5)
        assertEquals(listOf(a), write)
        assertSame(d, (if (read.isEmpty()) select.select(listOf(b, d), emptyList(), emptyList(), 5).first else read).single())
    }

    // ── packets ──

    @Test
    fun packets() {
        val a = keep(socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP))
        val b = keep(socket.socket(socket.AF_INET, socket.SOCK_DGRAM))
        a.bind("127.0.0.1" to 0)
        b.bind("127.0.0.1" to 0)
        assertEquals(5, b.sendto("hello".encode(), a.getsockname()))
        a.settimeout(5)
        val (data, from) = a.recvfrom(3)
        assertEquals("what there is no room for is lost", listOf("hel", b.getsockname()), listOf(data.decode(), from))
        a.settimeout(0.05)
        assertThrows(TimeoutError::class.java) { a.recvfrom(9) }
        assertThrows(OSError::class.java) { a.sendto(ByteArray(70000), b.getsockname()) }
        b.connect(a.getsockname())
        b.send("x".encode())
        a.settimeout(5)
        assertEquals("x", a.recv(9).decode())
        assertEquals(a.getsockname(), b.getpeername())
    }

    @Test
    fun which_address_would_be_used() {
        val s = keep(socket.socket(socket.AF_INET, socket.SOCK_DGRAM))
        s.connect("127.0.0.1" to 9)
        assertEquals("127.0.0.1", s.getsockname().first)
    }

    @Test
    fun to_a_group() {
        fun one(): socket.socket = keep(socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)).also {
            it.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            it.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
        }
        val (a, b) = one() to one()
        a.bind("" to 0)
        b.bind("" to a.getsockname().second)
        val group = "239.255.77.77"
        for (s in listOf(a, b)) {
            s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inetAton(group) + socket.inetAton("127.0.0.1"))
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inetAton("127.0.0.1"))
            s.settimeout(5)
        }
        a.sendto("all".encode(), group to a.getsockname().second)
        assertEquals(listOf("all", "all"), listOf(a, b).map { it.recvfrom(100).first.decode() })
        val none = socket.inetAton(group) + socket.inetAton("203.0.113.9")
        val cannot = if (sys.platform == "darwin") "Can't assign requested address" else "No such device" // as Python on each
        assertEquals(cannot, assertThrows(OSError::class.java) { a.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, none) }.strerror)
    }

    // ── names and addresses ──

    @Test
    fun addresses() {
        assertArrayEquals(byteArrayOf(192.toByte(), 168.toByte(), 1, 5), socket.inetAton("192.168.1.5"))
        val ways = mapOf("127.1" to "127.0.0.1", "0x7f000001" to "127.0.0.1", "0177.0.0.1" to "127.0.0.1", "1.2.772" to "1.2.3.4", "4294967295" to "255.255.255.255", "1.2.3.4 x" to "1.2.3.4")
        for ((x, expected) in ways) assertEquals(x, expected, socket.inetNtoa(socket.inetAton(x)))
        for (x in listOf("", "a", "1.2.3.4.5", "256.1", "1.2.3.256", "1.2.65536", "08.1", "1..2", "-1", "4294967296"))
            assertEquals("illegal IP address string passed to inet_aton", assertThrows(x, OSError::class.java) { socket.inetAton(x) }.message)
        assertThrows(OSError::class.java) { socket.inetNtoa(ByteArray(3)) }
    }

    @Test
    fun names() {
        val (first) = socket.getaddrinfo("127.0.0.1", 443, socket.AF_INET, socket.SOCK_STREAM)
        assertEquals(socket.AddrInfo(socket.AF_INET, socket.SOCK_STREAM, 6, "", "127.0.0.1" to 443), first)
        assertEquals("fe80::1", socket.getaddrinfo("fe80:0:0::1", 1, type = socket.SOCK_STREAM).single().sockaddr.first.substringBefore("%"))
        assertEquals("127.0.0.1", socket.getaddrinfo("127.1", 1, type = socket.SOCK_STREAM).single().sockaddr.first)
        assertTrue("127.0.0.1" in socket.getaddrinfo("localhost", 1, socket.AF_INET).map { it.sockaddr.first })
        for (x in listOf("", "1.2.3.4")) assertThrows(x, socket.gaierror::class.java) { socket.getaddrinfo(x, 1, if (x.isEmpty()) 0 else socket.AF_INET6) }
        for (x in listOf("a..b", ".a", "${"a".repeat(64)}.b", "é..b")) assertThrows(x, UnicodeError::class.java) { socket.getaddrinfo(x, 1) }
        assertEquals("127.0.0.1", socket.gethostbyname("localhost"))
        assertEquals(subprocess.run(listOf("hostname"), text = true, captureOutput = true).stdout.strip(), socket.gethostname())
    }

    @Test
    fun the_cards_of_this_machine() {
        val lo = socket.ifNameindex().map { it.second }.first { it.startsWith("lo") }
        val s = keep(socket.socket(socket.AF_INET, socket.SOCK_DGRAM))
        val (address, flags) = if (sys.platform == "darwin") 0xC0206921 to 0xC0206911 else 0x8915L to 0x8913L
        val asked = lo.encode().copyOf(256)
        // the system tells the first only, and WSL puts another one before 127.0.0.1
        val all = interfaces().first { it.name == lo }.addresses.filter { it.size == 4 }.map { socket.inetNtoa(it) }
        assertTrue("$all", "127.0.0.1" in all)
        assertEquals(all.first(), socket.inetNtoa(fcntl.ioctl(s.fileno(), address, asked).cut(20, 24)))
        val f = fcntl.ioctl(s.fileno(), flags, asked).let { (it[16].toInt() and 255) or (it[17].toInt() and 255 shl 8) }
        assertEquals("it is up, it is this machine's own, and no line from one to one", listOf(1, 8, 0), listOf(f and 1, f and 8, f and 0x10))
        assertThrows(OSError::class.java) { fcntl.ioctl(s.fileno(), address, "nothing9".encode().copyOf(256)) }
        assertNull(socket.ifNameindex().firstOrNull { it.first <= 0 })
        assertFalse(s.getsockname().second != 0)
    }

    /** After a look at the first byte everything that came is read at once, and the end or an error only after it. */
    @Test
    fun read_after_a_look() {
        val (a, b) = line()
        a.sendall("next request".encode())
        assertEquals("n", b.recv(1, socket.MSG_PEEK).decode())
        assertEquals("next request", b.recv(100, socket.MSG_PEEK).decode())
        assertEquals("ne", b.recv(2).decode())
        assertEquals("xt request", b.recv(100).decode())
        a.sendall("last".encode())
        a.shutdown(socket.SHUT_WR)
        assertEquals("l", b.recv(1, socket.MSG_PEEK).decode())
        assertEquals("last", b.recv(100).decode())
        assertEquals("its end", 0, b.recv(100).size)
        val (c, d) = line()
        d.setblocking(false)
        c.sendall("x".encode())
        select.select(listOf(d), listOf(), listOf(), 5)
        assertEquals("x", d.recv(1, socket.MSG_PEEK).decode())
        assertEquals("nothing more came: it does not wait, and is no error", "x", d.recv(100).decode())
        assertThrows(BlockingIOError::class.java) { d.recv(1) }
        c.sendall("y".encode())
        select.select(listOf(d), listOf(), listOf(), 5)
        d.recv(1, socket.MSG_PEEK)
        c.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0))
        c.close()
        time.sleep(0.1)
        assertEquals("y", d.recv(100).decode())
        assertEquals("there is something to hear", listOf(d), select.select(listOf(d), listOf(), listOf(), 0).first)
        assertThrows(ConnectionResetError::class.java) { d.recv(100) }
    }

    /** Each was there, and reset the line before anybody took it: nothing of them stays open, and the next one is served. */
    @Test
    fun gone_before_they_were_taken() {
        val door = keep(socket.createServer("127.0.0.1" to 0, backlog = 20))
        door.settimeout(0.2)
        fun open() = os.listdir("/dev/fd").size
        fun hundred() = repeat(100) {
            val s = socket.createConnection(door.getsockname(), timeout = 5)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0))
            s.close()
            suppress<OSError> { door.accept().let { (it, from) -> it.close(); assertEquals("127.0.0.1", from.first) } }
        }
        hundred()
        val before = open()
        hundred()
        val after = open() // fewer, when something that the cases before dropped is closed meanwhile
        assertTrue("$after are open, $before were before", after <= before)
        val a = keep(socket.createConnection(door.getsockname(), timeout = 5))
        val (b, from) = door.accept()
        keep(b)
        assertEquals(a.getsockname(), from)
    }
}
