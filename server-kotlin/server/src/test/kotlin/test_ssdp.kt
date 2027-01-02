/** Finding players with SSDP (server/upnp/ssdp.py): which networks are searched, the search itself and what is heard. Every socket is pretended. */
package test_ssdp

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.ssdp
import testing.*

/** Ends a listener that would listen for ever. */
class Done(words: String = "") : BaseException(words)


/** A socket that keeps what is done to it and answers with what it was given: bytes, or an error to raise. */
class Socket(heard: List<Any> = listOf(), val refuses: List<String> = listOf(), val name: String = "192.168.1.5") : socket.socket(socket.AF_INET, socket.SOCK_DGRAM) {
    val heard = heard.toMutableList()
    val sent = mutableListOf<Pair<ByteArray, Pair<String, Int>>>(); val options = mutableListOf<Pair<Int, Any>>(); var bound: Pair<String, Int>? = null; var closed = false
    var to: Pair<String, Int>? = null

    init {
        super.close()  // the system's own is not used
    }

    override fun enter(): Socket {
        return this
    }

    override fun exit(error: Throwable?): Boolean {
        closed = true
        return false
    }

    override fun connect(address: Pair<String, Int>) {
        if ("connect" in refuses) {
            throw OSError("no route")
        }
        to = address
    }

    override fun getsockname(): Pair<String, Int> {
        return Pair(name, 50000)
    }

    override fun fileno(): Int {
        return 3
    }

    override fun setsockopt(level: Int, optname: Int, value: Any) {
        if (optname == socket.IP_ADD_MEMBERSHIP && socket.inetNtoa((value as ByteArray).cut(4)) in refuses) {
            throw OSError("no such network")
        }
        options.add(Pair(optname, value))
    }

    override fun settimeout(value: Number?) {
        // nothing
    }

    override fun bind(address: Pair<String, Int>) {
        if ("bind" in refuses) {
            throw OSError("address in use")
        }
        bound = address
    }

    override fun sendto(data: ByteArray, address: Pair<String, Int>): Int {
        sent.add(Pair(data, address))
        return data.size
    }

    override fun recvfrom(bufsize: Int, flags: Int): Pair<ByteArray, Pair<String, Int>> {
        if (heard.isEmpty()) {
            throw Done()
        }
        val said = heard.removeAt(0)
        if (said is Throwable) {
            throw said
        }
        return Pair(said as ByteArray, Pair("192.168.1.9", 1900))
    }

    override fun close() {
        closed = true
    }
}


fun notify(location: String = "http://192.168.1.9:8050/d.xml", nts: String = "ssdp:alive", first: String = "NOTIFY * HTTP/1.1", nt: String = "urn:x"): ByteArray {
    return "$first\r\nHOST: 239.255.255.250:1900\r\nLOCATION: $location\r\nNT: $nt\r\nNTS: $nts\r\n\r\n".encode()
}


class AddressTest : TestCase() {
    @Test fun test_the_address_the_system_would_use() {
        val s = Socket(name = "192.168.7.7")
        patch(socket, "socket", { s }) {
            assertEqual(ssdp.localIpTowards("192.168.7.1"), "192.168.7.7")
        }
        assertEqual(Triple(s.to, s.sent, s.closed), Triple(Pair("192.168.7.1", 9), listOf<Any?>(), true))
    }

    @Test fun test_without_a_route_it_is_this_machine() {
        val s = Socket(refuses = listOf("connect"))
        patch(socket, "socket", { s }) {
            assertEqual(ssdp.localIpTowards(), "127.0.0.1")
        }
        assertTrue(s.closed)
    }

    @Test fun test_the_interfaces_with_an_address() {
        fun ioctl(fd: Int, request: Number, req: ByteArray): ByteArray {
            val name = req.rstrip(b("\u0000")).decode()
            if (name == "bare0") {
                throw OSError("no address")
            }
            if (request == ssdp._SIOCGIFADDR) {
                return ByteArray(20) + socket.inetAton("192.168.1.5") + ByteArray(232)
            }
            return ByteArray(16) + struct.pack("H", ssdp._UP) + ByteArray(238)
        }

        patch(
            fcntl, "ioctl", ::ioctl) { patch(socket, "socket",
            { Socket() }) { patch(socket, "ifNameindex",
            { listOf(Pair(1, "bare0"), Pair(2, "en0")) }) {
            assertEqual(ssdp._interfaces(), listOf(Triple("en0", "192.168.1.5", ssdp._UP)))
            assertEqual(ssdp.ownIps(), mutableSetOf("192.168.1.5", "127.0.0.1"))
        } } }
    }

    @Test fun test_a_system_that_cannot_be_asked() {
        patch(fcntl, "ioctl", sideEffect = OSError("cannot be asked")) { patch(ssdp, "localIpTowards", { "192.168.1.5" }) {
            assertEqual(ssdp._interfaces(), listOf<Any?>())
            assertEqual(ssdp.lanIps(), listOf("192.168.1.5"))
            assertEqual(ssdp.ownIps(), mutableSetOf("127.0.0.1"))
        } }
    }

    @Test fun test_only_the_networks_of_the_house() {
        val up = ssdp._UP
        val there = mutableListOf(
            Triple("en1", "192.168.1.6", up),
            Triple("en0", "192.168.1.5", up),
            Triple("down0", "192.168.2.5", 0),
            Triple("lo0", "127.0.0.1", up or ssdp._LOOPBACK),
            Triple("utun0", "10.8.0.2", up or ssdp._POINT_TO_POINT),
            Triple("docker0", "172.17.0.1", up),
            Triple("en2", "169.254.3.3", up),
            Triple("en3", "8.8.4.4", up),
            Triple("en4", "10.0.0.5", up),
        )
        patch(ssdp, "_interfaces", { there }) { patch(ssdp, "localIpTowards", { "192.168.1.5" }) {
            assertEqual(ssdp.lanIps(), listOf("192.168.1.5", "10.0.0.5"), "one for each network, the default route's first")
        } }
    }
}


class SearchTest : TestCase() {
    fun search(s: Socket, sourceIp: String? = null): Set<String> {
        val ticks = (0 until 100).iterator()
        return patch(socket, "socket", { s }) { patch(time, "time", { ticks.next() * 0.5 }) {
            ssdp.msearch("urn:x:renderer", timeout = 3.0, sourceIp = sourceIp)
        } }
    }

    @Test fun test_who_answers() {
        val (first, second) = listOf(b("a"), b("b")).map { where -> b("HTTP/1.1 200 OK\u000d\u000aLocation: http://") + where + b("/d.xml\u000d\u000a\u000d\u000a") }
        val s = Socket(listOf(first, TimeoutError(), b("HTTP/1.1 200 OK\u000d\u000aST: x\u000d\u000a\u000d\u000a"), second, OSError("gone"), first.replace(b("//a"), b("//c"))))
        assertEqual(search(s, sourceIp = "192.168.1.5"), mutableSetOf("http://a/d.xml", "http://b/d.xml"), "what was found stays when the network fails")
        assertEqual(s.bound, Pair("192.168.1.5", 0))
        assertEqual(s.sent.map { (_, to) -> to }, listOf(ssdp.GROUP, ssdp.GROUP))
        assertIn(b("ST: urn:x:renderer\u000d\u000a"), s.sent[0].first)
        assertIn(b("MX: 2\u000d\u000a"), s.sent[0].first)
        assertTrue(s.closed)
    }

    @Test fun test_the_search_ends_after_its_time() {
        val s = Socket(List(20) { TimeoutError() })
        patch(ssdp, "localIpTowards", { "192.168.1.5" }) {
            assertEqual(search(s), mutableSetOf<String>())
        }
        assertEqual(s.bound, Pair("192.168.1.5", 0))
        assertTrue(s.heard, "it stopped by the clock")
        assertTrue(s.closed)
    }
}


class Listened(val listener: ssdp.NotifyListener, val heard: List<Pair<String, String>>, val said: List<String>, val slept: List<Any?>)


class ListenerTest : TestCase() {
    fun listen(s: Socket, source: String? = "192.168.1.5", onAlive: ((String, String) -> Unit)? = null): Listened {
        val heard = mutableListOf<Pair<String, String>>(); val slept = mutableListOf<Any?>()
        val listener = ssdp.NotifyListener(onAlive ?: { location, nt -> heard.add(Pair(location, nt)); Unit }, source)
        val said = patch(socket, "socket",
            { s }) { patch(time, "sleep",
            { seconds: Any? -> slept.add(seconds) }) { patch(builtins, "print") { print ->
            try {
                listener.run()
            } catch (e: Done) {
                // nothing
            }
            print.calls.map { c -> c.args.joinToString(" ") }
        } } }
        return Listened(listener, heard, said, slept)
    }

    @Test fun test_only_those_who_say_they_are_there() {
        val s = Socket(
            listOf(
                notify(),
                notify(first = "HTTP/1.1 200 OK"),
                notify(nts = "ssdp:byebye"),
                b("NOTIFY * HTTP/1.1\u000d\u000aNT: urn:x\u000d\u000aNTS: ssdp:alive\u000d\u000a\u000d\u000a"),
                OSError("broken"),
                notify("http://192.168.1.8/d.xml", "SSDP:Alive"),
            ),
        )
        val got = listen(s)
        assertEqual(got.heard, listOf(Pair("http://192.168.1.9:8050/d.xml", "urn:x"), Pair("http://192.168.1.8/d.xml", "urn:x")))
        assertEqual(got.slept, listOf(1), "a broken socket is not asked again at once")
        assertEqual(s.bound, Pair("", 1900))
    }

    @Test fun test_a_callback_that_fails_does_not_end_the_listening() {
        val calls = mutableListOf<Pair<String, String>>()

        fun fails(location: String, nt: String) {
            calls.add(Pair(location, nt))
            throw ValueError("boom")
        }

        val said = listen(Socket(listOf(notify(), notify())), onAlive = ::fails).said
        assertEqual(len(calls), 2)
        assertEqual(said, List(2) { "  SSDP callback failed: boom" })
        val odd = listen(Socket(listOf(notify(), notify())), onAlive = { _, _ -> throw AssertionError("odd") }).said
        assertEqual(odd, List(2) { "  SSDP callback failed: odd" }, "what Kotlin calls an Error, and Python an Exception")
    }

    @Test fun test_one_network_that_refuses_does_not_stop_the_others() {
        val s = Socket(refuses = listOf("10.0.0.5"))
        val listener = patch(ssdp, "lanIps", { listOf("10.0.0.5", "192.168.1.5") }) {
            listen(s, source = null).listener
        }
        val joined = s.options.filter { (o, v) -> o == socket.IP_ADD_MEMBERSHIP }.map { (o, v) -> socket.inetNtoa((v as ByteArray).cut(4)) }
        assertEqual(joined, listOf("192.168.1.5"))
        assertEqual(Pair(listener.error, s.closed), Pair("", false))
    }

    @Test fun test_says_why_it_cannot_listen() {
        for (refuses in listOf(listOf("bind"), listOf("192.168.1.5"))) {
            subTest("refuses" to refuses) {
                val s = Socket(refuses = refuses)
                val got = listen(s)
                assertTrue(got.listener.error.startsWith("SSDP listener unavailable: "), got.listener.error)
                assertEqual(got.said, listOf("  ${got.listener.error}"))
                assertTrue(s.closed)
            }
        }
    }
}
