package server

import base.*
import server.upnp.*
import server.upnp.ssdp

typealias Name = List<ByteArray>  // its labels: a service's name may have dots in it

/**
 * Bonjour (DNS-SD over multicast DNS, RFC 6762 and 6763): the server says where it is, so that a client on the same network lists it instead of
 * asking for an address. It answers for its own names only and keeps nothing about others.
 * The port, 5353, is shared: macOS and a NAS have a Bonjour service of their own, which goes on as before. BONJOUR=0 turns this off. */
object bonjour {
    val GROUP = Pair("224.0.0.251", 5353)
    val A = 1; val PTR = 12; val TXT = 16; val SRV = 33; val ANY = 255
    val IN = 1; val FLUSH = 0x8000  // FLUSH: this record replaces what was known under its name
    val TTL = 120  // seconds a client may remember it; long ones would outlive a NAS that lost its power
    var LOOK_AGAIN = 60  // seconds between two looks at this machine's addresses

    val SERVICE: Name = listOf(b("_wax-player"), b("_tcp"), b("local"))
    val ALL_SERVICES: Name = listOf(b("_services"), b("_dns-sd"), b("_udp"), b("local"))

    /** Two names with the same bytes: a ByteArray's own `==` asks whether it is the same array. */
    fun _same(a: Name, b: Name): Boolean = a.size == b.size && a.indices.all { a[it].contentEquals(b[it]) }

    /** Python's bytes.lower(): A to Z only. */
    fun _lower(x: ByteArray): ByteArray = ByteArray(x.size) { if (x[it] in 65..90) (x[it] + 32).toByte() else x[it] }

    data class Question(
        val name: Name,
        val kind: Int,
    )

    fun _name(name: Name): ByteArray {
        return b("").join(name.map { label -> byteArrayOf(label.size.toByte()) + label }) + b("\u0000")
    }

    /** A name, and where it ends. It may go on at an earlier place of the packet; only ever earlier, so it comes to an end. */
    fun _readName(packet: ByteArray, at: Int): Pair<Name, Int> {
        var at = at
        val labels: MutableList<ByteArray> = mutableListOf()
        var end = -1; var before = at
        while (true) {
            val size = packet.at(at)
            if (size >= 0xC0) {
                val to = (struct.unpackFrom("!H", packet, at)[0] and 0x3FFF).toInt()
                if (to >= before) {
                    throw ValueError("a name that leads nowhere")
                }
                end = if (end < 0) at + 2 else end
                before = to; at = before
            } else if (size > 63) {
                throw ValueError("no name")
            } else if (size == 0) {
                return Pair(labels.toList(), if (end < 0) at + 1 else end)
            } else {
                labels.add(_lower(packet.cut(at + 1, at + 1 + size)))
                at += 1 + size
            }
        }
    }

    /** What is asked, and the servers the one who asks has heard of lately, which need no answer. Raises on a packet that is no query. */
    fun readQuery(packet: ByteArray): Pair<List<Question>, Set<Name>> {
        val top = struct.unpackFrom("!6H", packet); val flags = top[1]; val questions = top[2]; val answers = top[3]
        if (flags and 0xF800 != 0L) {
            throw ValueError("no query")
        }
        var at = 12; val asked = mutableListOf<Question>()
        for (i in 0 until questions) {
            val (name, at_) = _readName(packet, at); at = at_
            val (kind_, _) = struct.unpackFrom("!2H", packet, at); val kind = kind_.toInt()
            at += 4
            asked.add(Question(name, kind))
        }
        val known = mutableSetOf<Name>()
        for (i in 0 until answers) {
            val (name, at_) = _readName(packet, at); at = at_
            val (kind_, _, ttl, size_) = struct.unpackFrom("!2HIH", packet, at); val kind = kind_.toInt(); val size = size_.toInt()
            at += 10
            if (_same(name, SERVICE) && kind == PTR && ttl >= TTL / 2.0) {
                known.add(_readName(packet, at).first)
            }
            at += size
        }
        return Pair(asked, known)
    }

    /** At most 63 bytes, and no letter cut in two. */
    fun _label(text: String): ByteArray {
        return text.encode().cut(0, 63).decode(errors = "ignore").encode()
    }

    /** Answers for one server.
     *
     * host: this machine's name, shown to people. Two servers on one machine differ by their port. */
    class Bonjour(host: String, port: Int, version: String) : threading.Thread(name = "bonjour", daemon = true) {
        var instance: Name
        // a name of its own: the machine's is answered for by its own Bonjour service
        var host: Name
        var port = port
        var about = mutableListOf("api=${hello.API}", "version=$version")
        var _sent = 0.0
        var _ips: List<String> = listOf()
        var _stopped = threading.Event()

        init {
            val short = host.removeSuffix(".local").split(".")[0].ifEmpty { "this computer" }
            val other = if (port == 8780) "" else " ($port)"
            this.instance = listOf(_label("wax-player on $short$other")) + SERVICE
            val plain = re.sub("[^a-z0-9]+", "-", short.lower()).strip("-").cut(0, 40).ifEmpty { "server" }
            this.host = listOf("wax-player-$plain-$port".encode(), b("local"))
        }

        // ── What is said ──────────────────────────────────────────

        fun _records(ip: String, ttl: Int, flush: Int): Map<Int, ByteArray> {
            fun record(name: Name, kind: Int, klass: Int, data: ByteArray): ByteArray {
                return _name(name) + struct.pack("!2HIH", kind, klass, ttl, len(data)) + data
            }

            val about = b("").join(this.about.map { a -> _label(a) }.map { a -> byteArrayOf(a.size.toByte()) + a })
            return linkedMapOf(
                PTR to record(SERVICE, PTR, IN, _name(instance)),
                SRV to record(instance, SRV, IN or flush, struct.pack("!3H", 0, 0, port) + _name(host)),
                TXT to record(instance, TXT, IN or flush, about),
                A to record(host, A, IN or flush, socket.inetAton(ip)),
            )
        }

        /** Everything about this server, asked or not. With ttl 0: it is gone. */
        fun announcement(ip: String, ttl: Int = TTL): ByteArray {
            val records = _records(ip, ttl, FLUSH)
            return struct.pack("!6H", 0, 0x8400, 0, records.size, 0, 0) + b("").join(records.values)
        }

        /** Something of this server is asked, and the one who asks does not have it. */
        fun concerns(asked: List<Question>, known: Set<Name>): Boolean {
            val mine = instance.map { label -> _lower(label) }.toList()
            for (q in asked) {
                if (_same(q.name, SERVICE) && q.kind in listOf(PTR, ANY) && known.none { _same(it, mine) }) {
                    return true
                }
                if (_same(q.name, mine) && q.kind in listOf(SRV, TXT, ANY) || _same(q.name, host) && q.kind in listOf(A, ANY)) {
                    return true
                }
                if (_same(q.name, ALL_SERVICES) && q.kind in listOf(PTR, ANY)) {
                    return true
                }
            }
            return false
        }

        /** To everyone. */
        fun answer(asked: List<Question>, ip: String): ByteArray {
            if (asked.any { q -> _same(q.name, ALL_SERVICES) }) {
                val data = _name(SERVICE)
                val kinds = _name(ALL_SERVICES) + struct.pack("!2HIH", PTR, IN, TTL, len(data)) + data
                return struct.pack("!6H", 0, 0x8400, 0, 5, 0, 0) + kinds + b("").join(_records(ip, TTL, FLUSH).values)
            }
            return announcement(ip)
        }

        /** To one who asks as in plain DNS, from another port: with its number and its questions, and for a short time. */
        fun plainAnswer(packet: ByteArray, asked: List<Question>, ip: String): ByteArray {
            val records = _records(ip, 10, 0)
            val questions = b("").join(asked.map { q -> _name(q.name) + struct.pack("!2H", q.kind, IN) })
            return packet.cut(0, 2) + struct.pack("!5H", 0x8400, len(asked), records.size, 0, 0) + questions + b("").join(records.values)
        }

        // ── The network ───────────────────────────────────────────

        fun _open(): socket.socket {
            val s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            try {
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)  // there is one here, always
                // On Linux only what is sent to the group: what is sent to this machine is for the NAS's own service
                s.bind(Pair(if (sys.platform == "linux") GROUP.first else "", GROUP.second))
                s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 255)
                var joined = 0
                for (ip in _ips) {
                    try {
                        s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inetAton(GROUP.first) + socket.inetAton(ip))
                        joined += 1
                    } catch (e: OSError) {
                        continue
                    }
                }
                if (joined == 0) {
                    throw OSError("no network takes part")
                }
                s.settimeout(1)
            } catch (e: OSError) {
                s.close()
                throw e
            }
            return s
        }

        /** message(ip) to each network, with the address this machine has there. */
        fun _tell(s: socket.socket, message: (String) -> ByteArray) {
            for (ip in _ips) {
                try {
                    s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inetAton(ip))
                    s.sendto(message(ip), GROUP)
                } catch (e: OSError) {
                    continue  // that network is gone: seen at the next look
                }
            }
        }

        fun _hear(s: socket.socket, packet: ByteArray, sender: Pair<String, Int>) {
            val asked: List<Question>
            val known: Set<Name>
            try {
                val query = readQuery(packet); asked = query.first; known = query.second
            } catch (e: Exception) { if (e !is ValueError && e !is IndexError && e !is struct.error) throw e
                return  // an answer of someone else, or nonsense
            }
            if (!concerns(asked, known) || !ipaddress.ipAddress(sender.first).isPrivate) {
                return
            }
            if (sender.second != GROUP.second) {
                try {
                    s.sendto(plainAnswer(packet, asked.take(4), ssdp.localIpTowards(sender.first)), sender)
                } catch (e: OSError) {
                    // it cannot be reached: the others still can
                }
            } else if (time.monotonic() - _sent >= 1.0) {  // one answer is heard by everyone
                _sent = time.monotonic()
                _tell(s, { ip -> answer(asked, ip) })
            }
        }

        /** Until this machine's addresses change. */
        fun _serve(s: socket.socket) {
            for (wait in listOf(0, 1)) {  // twice: a packet may be lost
                if (_stopped.wait(wait)) {
                    return
                }
                _tell(s, ::announcement)
            }
            var look = time.monotonic() + LOOK_AGAIN
            while (!_stopped.isSet()) {
                try {
                    val (packet, sender) = s.recvfrom(9000)
                    _hear(s, packet, sender)
                } catch (e: TimeoutError) {
                    // nothing
                }
                if (time.monotonic() >= look) {
                    if (ssdp.lanIps() != _ips) {
                        return
                    }
                    look = time.monotonic() + LOOK_AGAIN
                }
            }
        }

        override fun run() {
            var told = false
            while (!_stopped.isSet()) {
                _ips = ssdp.lanIps()
                val s: socket.socket
                try {
                    s = _open()
                } catch (e: OSError) {
                    if (!told) {
                        print("  clients will not find this server by themselves: ${s(e)}")
                    }
                    told = true
                    _stopped.wait(LOOK_AGAIN)
                    continue
                }
                told = false
                try {
                    _serve(s)
                    if (_stopped.isSet()) {
                        _tell(s, { ip -> announcement(ip, 0) })
                    }
                } catch (e: OSError) {
                    print("  Bonjour: ${s(e)}")
                    _stopped.wait(LOOK_AGAIN)
                } finally {
                    s.close()
                }
            }
        }

        /** The server is about to end: clients take it off their list. */
        fun stop() {
            _stopped.set()
            join(2)
        }
    }

    @Volatile var _running: Bonjour? = null

    fun start() {
        if (config.BONJOUR) {
            _running = Bonjour(socket.gethostname(), config.HTTP_PORT, config.VERSION)
            _running!!.start()
        }
    }

    fun stop() {
        if (_running != null) {
            _running!!.stop()
        }
    }
}
