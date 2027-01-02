/** The server says where it is, in Bonjour's own packets (server/bonjour.py). Nothing is sent to a network. */
package test_bonjour

import base.*
import org.junit.Test
import server.*
import server.Name
import server.bonjour.A
import server.bonjour.ANY
import server.bonjour.Bonjour
import server.bonjour.IN
import server.bonjour.PTR
import server.bonjour.SERVICE
import server.bonjour.SRV
import server.bonjour.TXT
import server.upnp.ssdp
import testing.*

fun query(vararg questions: Pair<Name, Int>, known: List<Pair<Name, Int>> = listOf(), number: Int = 0): ByteArray {
    var packet = struct.pack("!6H", number, 0, questions.size, known.size, 0, 0)
    for ((name, kind) in questions) {
        packet += bonjour._name(name) + struct.pack("!2H", kind, IN)
    }
    for ((name, ttl) in known) {
        val data = bonjour._name(name)
        packet += bonjour._name(SERVICE) + struct.pack("!2HIH", PTR, IN, ttl, len(data)) + data
    }
    return packet
}


/** A name and a kind as the key of a map: a ByteArray is itself only. */
fun key(name: Name, kind: Int): Pair<List<String>, Int> = Pair(name.map { it.decode("latin-1") }, kind)


/** {kind: (name, class, ttl, data)} of an answer. */
fun records(packet: ByteArray): Map<Pair<List<String>, Int>, Triple<Int, Int, ByteArray>> {
    val top = struct.unpackFrom("!6H", packet); val questions = top[2].toInt(); val answers = top[3].toInt()
    var at = 12; val out = linkedMapOf<Pair<List<String>, Int>, Triple<Int, Int, ByteArray>>()
    for (x in 0 until questions) {
        at = bonjour._readName(packet, at).second + 4
    }
    for (x in 0 until answers) {
        val (name, at_) = bonjour._readName(packet, at); at = at_
        val (kind, klass, ttl, size_) = struct.unpackFrom("!2HIH", packet, at); val size = size_.toInt()
        out[key(name, kind.toInt())] = Triple(klass.toInt(), ttl.toInt(), packet.cut(at + 10, at + 10 + size))
        at += 10 + size
    }
    check(at == len(packet))
    return out
}


/** A socket that keeps what is sent. */
open class Heard : socket.socket(socket.AF_INET, socket.SOCK_DGRAM) {
    val sent = mutableListOf<Pair<ByteArray, Pair<String, Int>>>()

    override fun setsockopt(level: Int, optname: Int, value: Any) {
        // nothing
    }

    override fun sendto(data: ByteArray, address: Pair<String, Int>): Int {
        sent.add(Pair(data, address))
        return data.size
    }
}


class BonjourTest : TestCase() {
    lateinit var b: Bonjour
    lateinit var mine: Name
    override fun setUp() {
        b = Bonjour("Music-NAS.local", 8780, "26.12.0")
        b._ips = mutableListOf("192.168.1.5")
        mine = b.instance.map { label -> bonjour._lower(label) }
    }

    fun asks(vararg questions: Pair<Name, Int>, known: List<Pair<Name, Int>> = listOf()): Boolean {
        val (asked, had) = bonjour.readQuery(query(*questions, known = known))
        return b.concerns(asked, had)
    }

    @Test fun test_says_where_it_is() {
        val said = records(b.announcement("192.168.1.5"))
        assertEqual(b.instance[0], b("wax-player on Music-NAS"))
        assertEqual(said.getValue(key(SERVICE, PTR)).third, bonjour._name(b.instance))
        val (_, _, port) = struct.unpackFrom("!3H", said.getValue(key(mine, SRV)).third)
        assertEqual(port, 8780)
        assertEqual(said.getValue(key(mine, TXT)).third, b("\u0005api=1\u000fversion=26.12.0"))
        assertEqual(said.getValue(key(b.host, A)).third, socket.inetAton("192.168.1.5"))
    }

    @Test fun test_says_when_it_goes() {
        assertEqual(records(b.announcement("192.168.1.5", 0)).values.map { r -> r.second }.toMutableSet(), mutableSetOf(0))
    }

    @Test fun test_two_on_one_machine() {
        val other = Bonjour("Music-NAS", 8790, "dev")
        assertNotEqual(other.instance, b.instance)
        assertNotEqual(other.host, b.host)
    }

    @Test fun test_names_that_are_hard() {
        assertLessEqual(len(Bonjour("é".repeat(60), 8790, "dev").instance[0]), 63)
        Bonjour("é".repeat(60), 8790, "dev").instance[0].decode()
        assertEqual(Bonjour("", 8780, "dev").instance[0], b("wax-player on this computer"))
        assertEqual(Bonjour("音楽", 8780, "dev").host[0], b("wax-player-server-8780"))
    }

    @Test fun test_answers_for_itself_only() {
        assertTrue(asks(Pair(SERVICE, PTR)))
        assertTrue(asks(Pair(listOf(b("_WAX-Player"), b("_TCP"), b("Local")), PTR)))
        assertTrue(asks(Pair(b.instance, ANY)))
        assertTrue(asks(Pair(b.host, A)))
        assertTrue(asks(Pair(bonjour.ALL_SERVICES, PTR)))
        assertFalse(asks(Pair(listOf(b("_http"), b("_tcp"), b("local")), PTR)))
        assertFalse(asks(Pair(listOf(b("music-nas"), b("local")), A)))
        assertFalse(asks(Pair(b.host, 28)))
    }

    @Test fun test_not_to_one_who_knows() {
        assertFalse(asks(Pair(SERVICE, PTR), known = listOf(Pair(b.instance, 100))))
        assertTrue(asks(Pair(SERVICE, PTR), known = listOf(Pair(b.instance, 20))))
        assertTrue(asks(Pair(SERVICE, PTR), known = listOf(Pair((listOf(b("another")) + SERVICE), 100))))
    }

    @Test fun test_tells_everyone_once_a_second() {
        val s = Heard()
        for (_ in 0 until 3) {
            b._hear(s, query(Pair(SERVICE, PTR)), Pair("192.168.1.9", 5353))
        }
        assertEqual(s.sent.map { (_, to) -> to }, listOf(bonjour.GROUP))
    }

    @Test fun test_plain_dns_gets_its_own_answer() {
        val s = Heard()
        b._hear(s, query(Pair(SERVICE, PTR), number = 77), Pair("192.168.1.9", 40000))
        val (packet, to) = s.sent[0]
        assertEqual(to, Pair("192.168.1.9", 40000))
        assertEqual(struct.unpackFrom("!3H", packet).map { it.toInt() }, listOf(77, 0x8400, 1))
        assertEqual(records(packet).values.map { r -> Pair(r.first, r.second) }.toMutableSet(), mutableSetOf(Pair(IN, 10)))
    }

    @Test fun test_one_who_cannot_be_reached_stops_nothing() {
        class Refuses : Heard() {
            override fun sendto(data: ByteArray, address: Pair<String, Int>): Int {
                throw OSError("no route")
            }
        }

        b._hear(Refuses(), query(Pair(SERVICE, PTR)), Pair("192.168.1.9", 40000))
    }

    @Test fun test_nothing_to_the_internet() {
        val s = Heard()
        b._hear(s, query(Pair(SERVICE, PTR)), Pair("8.8.8.8", 40000))
        assertEqual(s.sent, listOf<Any?>())
    }

    @Test fun test_nonsense() {
        val s = Heard()
        val good = query(Pair(SERVICE, PTR))
        val loop = struct.pack("!6H", 0, 0, 1, 0, 0, 0) + b("\u00c0\u000c") + struct.pack("!2H", PTR, IN)
        for (packet in listOf(b(""), ByteArray(5), good.cut(0, 20), good.cut(0, -3), loop, b.announcement("192.168.1.5"), ByteArray(40) { -1 })) {
            b._hear(s, packet, Pair("192.168.1.9", 5353))
        }
        assertEqual(s.sent, listOf<Any?>())
    }

    @Test fun test_a_name_that_goes_on_earlier_in_the_packet() {
        val first = bonjour._name(SERVICE)
        val packet = struct.pack("!6H", 0, 0, 2, 0, 0, 0) + first + struct.pack("!2H", ANY, IN) + b("\u0001x\u00c0\u000c") + struct.pack("!2H", ANY, IN)
        val (asked, _) = bonjour.readQuery(packet)
        assertEqual(asked[1].name, (listOf(b("x")) + SERVICE))
    }

    @Test fun test_only_the_right_kind_of_question_is_answered() {
        for ((name, kind) in listOf(Pair(SERVICE, A), Pair(b.instance, A), Pair(b.host, SRV), Pair(bonjour.ALL_SERVICES, A))) {
            assertFalse(asks(Pair(name, kind)), Pair(name, kind))
        }
        for ((name, kind) in listOf(Pair(SERVICE, ANY), Pair(b.instance, SRV), Pair(b.instance, TXT), Pair(b.host, ANY), Pair(bonjour.ALL_SERVICES, ANY))) {
            assertTrue(asks(Pair(name, kind)), Pair(name, kind))
        }
    }

    @Test fun test_a_name_too_long_to_be_one() {
        assertRaisesRegex<ValueError>("no name") {
            bonjour.readQuery(struct.pack("!6H", 0, 0, 1, 0, 0, 0) + b("@") + b("x".repeat(64)) + b("\u0000\u0000\u000c\u0000\u0001"))
        }
    }

    @Test fun test_a_name_that_goes_on_twice() {
        val head = struct.pack("!6H", 0, 0, 3, 0, 0, 0)
        val tail = struct.pack("!2H", ANY, IN)
        val first = head + bonjour._name(listOf(b("local"))) + tail  // at 12
        val second = len(first)
        var packet = first + b("\u0001a\u00c0\u000c") + tail
        val third = len(packet)
        packet += b("\u0001b\u00c0") + bytes(listOf(second)) + tail
        val (asked, _) = bonjour.readQuery(packet)
        assertEqual(asked[2].name, listOf(b("b"), b("a"), b("local")))
        assertEqual(bonjour._readName(packet, third).second, third + 4, "it ends after the first leap")
    }

    @Test fun test_other_things_one_knows_say_nothing_about_us() {
        val data = bonjour._name(b.instance)
        val other = bonjour._name(listOf(b("_http"), b("_tcp"), b("local"))) + struct.pack("!2HIH", PTR, IN, 100, len(data)) + data
        val packet = struct.pack("!6H", 0, 0, 1, 1, 0, 0) + bonjour._name(SERVICE) + struct.pack("!2H", PTR, IN) + other
        val (asked, known) = bonjour.readQuery(packet)
        assertTrue(b.concerns(asked, known))
    }

    @Test fun test_asked_for_all_services() {
        val said = b.answer(listOf(bonjour.Question(bonjour.ALL_SERVICES, PTR)), "192.168.1.5")
        assertEqual(struct.unpackFrom("!6H", said)[3], 5)
        val (name, at) = bonjour._readName(said, 12)
        assertEqual(name, bonjour.ALL_SERVICES)
        assertEqual(bonjour._readName(said, at + 10).first, SERVICE)
        assertEqual(said.cut(-4), socket.inetAton("192.168.1.5"))
    }
}


class Done(words: String = "") : BaseException(words)


/** A pretended socket of the network: what is heard comes from a list, in which a function is something that happens. */
class Wire(heard: List<Any> = listOf(), val refuses: List<String> = listOf()) : Heard() {
    val heard = heard.toMutableList()
    val options = mutableListOf<Triple<Int, Int, Any>>(); var bound: Pair<String, Int>? = null; var closed = false

    override fun setsockopt(level: Int, optname: Int, value: Any) {
        if (optname == socket.IP_ADD_MEMBERSHIP && socket.inetNtoa((value as ByteArray).cut(4)) in refuses) {
            throw OSError("no such network")
        }
        if (optname == socket.IP_MULTICAST_IF && socket.inetNtoa(value as ByteArray) in refuses) {
            throw OSError("that network is gone")
        }
        options.add(Triple(level, optname, value))
    }

    override fun bind(address: Pair<String, Int>) {
        bound = address
    }

    override fun settimeout(value: Number?) {
        // nothing
    }

    override fun recvfrom(bufsize: Int, flags: Int): Pair<ByteArray, Pair<String, Int>> {
        if (heard.isEmpty()) {
            throw Done()
        }
        val next_ = heard.removeAt(0)
        if (next_ is Function0<*>) {
            next_()
            throw TimeoutError()
        }
        if (next_ is Throwable) {
            throw next_
        }
        return next_ as Pair<ByteArray, Pair<String, Int>>
    }

    override fun close() {
        closed = true
    }
}


/** The event that stops the thread, which waits no time. */
class Waits(test: TestCase) {
    val waited = mutableListOf<Any?>(); val stopped = threading.Event()

    init {
        val p = patcher(stopped, "wait", { seconds: Number? -> waited.add(seconds); stopped.isSet() })
        p.start()
        test.addCleanup { p.stop() }
    }
}


fun gone(packet: ByteArray): Boolean {
    return records(packet).values.map { r -> r.second }.toSet() == setOf(0)
}


class NetworkTest : TestCase() {
    lateinit var b: Bonjour
    override fun setUp() {
        b = Bonjour("Music-NAS", 8780, "dev")
        b._ips = mutableListOf("192.168.1.5", "10.0.0.5")
    }

    fun open(wire: Wire, platform: String = "darwin"): socket.socket {
        patch(socket, "socket", { wire }) { patch(sys, "getPlatform", returnValue = platform) {  // a val of base: its getter
            return b._open()
        } }
    }

    @Test fun test_the_port_is_shared_and_every_network_joined() {
        val wire = Wire(refuses = listOf("10.0.0.5"))
        assertIs(open(wire), wire)
        assertEqual(wire.bound, Pair("", 5353))
        assertIn(Triple(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1), wire.options)
        assertEqual(wire.options.filter { (_, o, v) -> o == socket.IP_ADD_MEMBERSHIP }.map { (_, o, v) -> socket.inetNtoa((v as ByteArray).cut(4)) }, listOf("192.168.1.5"))
        assertFalse(wire.closed)
    }

    @Test fun test_on_linux_only_what_is_sent_to_the_group() {
        val wire = Wire()
        open(wire, "linux")
        assertEqual(wire.bound, Pair("224.0.0.251", 5353))
    }

    @Test fun test_no_network_takes_part() {
        val wire = Wire(refuses = listOf("192.168.1.5", "10.0.0.5"))
        assertRaisesRegex<OSError>("no network") {
            open(wire)
        }
        assertTrue(wire.closed)
    }

    @Test fun test_each_network_is_told_its_own_address() {
        var wire = Wire()
        b._tell(wire, b::announcement)
        assertEqual(wire.sent.map { (p, _) -> records(p).getValue(key(b.host, A)).third }, listOf(socket.inetAton("192.168.1.5"), socket.inetAton("10.0.0.5")))
        wire = Wire(refuses = listOf("192.168.1.5"))
        b._tell(wire, b::announcement)
        assertEqual(len(wire.sent), 1, "the network that is still there")
    }

    fun serve(wire: Wire, clock: () -> Double = { 0.0 }, ips: List<String>? = null): Waits {
        val waits = Waits(this); b._stopped = waits.stopped
        patch(time, "monotonic", clock) { patch(ssdp, "lanIps", { ips ?: b._ips }) {
            b._serve(wire)
        } }
        return waits
    }

    @Test fun test_says_it_twice_then_listens() {
        val now = mutableListOf(10.0)
        val wire = Wire(listOf(Pair(query(Pair(SERVICE, PTR)), Pair("192.168.1.9", 5353)), { b._stopped.set() }))
        val waits = serve(wire, { now[0] })
        assertEqual(waits.waited, listOf(0, 1))
        assertEqual(len(wire.sent), 6, "twice on two networks, then the answer on both")
    }

    @Test fun test_stopped_before_it_said_anything() {
        val wire = Wire()
        b._stopped.set()
        b._serve(wire)
        assertEqual(wire.sent, listOf<Any?>())
    }

    @Test fun test_looks_again_for_new_addresses() {
        val now = mutableListOf(0.0)

        fun later() {
            now[0] += bonjour.LOOK_AGAIN
        }

        val wire = Wire(listOf(::later, ::later))
        val answers = mutableListOf(b._ips.toList(), listOf("192.168.1.6"))
        b._stopped = Waits(this).stopped
        patch(time, "monotonic", { now[0] }) { patch(ssdp, "lanIps", { answers.removeAt(0) }) {
            b._serve(wire)  // returns, without an end of its own
        } }
        assertEqual(Pair(wire.heard, answers), Pair(listOf<Any?>(), listOf<Any?>()), "once the same, then another")
    }

    fun runIt(opens: List<Any>): Pair<Waits, List<String>> {
        val waits = Waits(this); b._stopped = waits.stopped
        val said = io.StringIO(); val opens = opens.toMutableList()

        fun opened(): Any? {
            val what = opens.removeAt(0)
            if (what is Function0<*>) {
                return what()
            }
            throw what as Throwable
        }

        patch(b, "_open", ::opened) { patch(ssdp, "lanIps", { listOf("192.168.1.5") }) { patch(time, "monotonic", { 0.0 }) { redirectStdout(said) {
            b.run()
        } } } }
        return Pair(waits, said.getvalue().split("\n").dropLast(1))
    }

    @Test fun test_says_goodbye_when_it_stops() {
        val wire = Wire(listOf({ b._stopped.set() }))
        runIt(listOf({ wire }))
        assertTrue(gone(wire.sent.last().first))
        assertFalse(gone(wire.sent[0].first))
        assertTrue(wire.closed)
    }

    @Test fun test_says_once_that_it_cannot_be_found_and_tries_again() {
        val wire = Wire(listOf({ b._stopped.set() }))
        val (waits, said) = runIt(listOf(OSError("in use"), OSError("in use"), { wire }))
        assertEqual(said, listOf("  clients will not find this server by themselves: in use"))
        assertEqual(waits.waited.cut(0, 2), listOf(bonjour.LOOK_AGAIN, bonjour.LOOK_AGAIN))
        assertTrue(wire.sent)
    }

    @Test fun test_a_socket_that_fails_is_opened_anew() {
        val bad = Wire(listOf(OSError("network down")))
        val good = Wire(listOf({ b._stopped.set() }))
        val (waits, said) = runIt(listOf({ bad }, { good }))
        assertEqual(said, listOf("  Bonjour: network down"))
        assertIn(bonjour.LOOK_AGAIN, waits.waited)
        assertTrue(bad.closed && good.closed)
        assertFalse(bad.sent.any { (p, _) -> gone(p) })
    }

    @Test fun test_new_addresses_open_a_new_socket_without_goodbye() {
        val first = Wire(); val second = Wire(listOf({ b._stopped.set() }))
        val serves = mutableListOf<Any?>()

        fun serve(s: socket.socket) {
            serves.add(s)
            if (s === second) {
                b._stopped.set()
            }
        }

        patch(b, "_serve", ::serve) {
            runIt(listOf({ first }, { second }))
        }
        assertEqual(serves, listOf(first, second))
        assertEqual(first.sent, listOf<Any?>())
        assertTrue(second.sent.isNotEmpty() && second.sent.all { (p, _) -> gone(p) })
    }
}


class StartTest : TestCase() {
    @Test fun test_started_and_stopped() {
        val made = mutableListOf<Bonjour>()
        var joined: Number? = null  // of made[0]

        // Python's Pretend, which is a Bonjour with its own start and join: here that class cannot be built upon, and its two functions are replaced
        patch(Bonjour::class, "start", { it: Bonjour -> made.add(it) }) { patch(Bonjour::class, "join", { it: Bonjour, timeout: Number? -> assertIs(it, made[0]); joined = timeout }) {
        patch(bonjour, "_running", null) { patch(config, "HTTP_PORT", 8790) { patch(config, "VERSION", "26.1.0") { patch(socket, "gethostname", { "nas.local" }) {
            patch(config, "BONJOUR", false) {
                bonjour.start()
                bonjour.stop()
                assertEqual(made, listOf<Any?>())
            }
            patch(config, "BONJOUR", true) {
                bonjour.start()
            }
            assertEqual(made[0].instance[0], b("wax-player on nas (8790)"))
            assertEqual(made[0].about, listOf("api=1", "version=26.1.0"))
            bonjour.stop()
            assertTrue(made[0]._stopped.isSet())
            assertEqual(joined, 2)
        } } } } } }
    }
}
