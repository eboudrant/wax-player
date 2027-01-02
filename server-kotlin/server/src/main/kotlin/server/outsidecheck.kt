package server

import base.*

/**
 * wax-player: where the address for outside leads (Settings > Wax Everywhere)
 * A proxy or a router may still send that name to home's port, or nowhere. So this server asks its own address, as a browser would, with a number
 * that nobody else knows, and looks at which of its two ports that number arrives. What the answer says does not matter: anybody could write it.
 * - It asks the name typed in Settings and no other: each of its addresses by https, and by http at port 80 and at home's port, for a door
 *   that was opened once. It follows no redirect, goes through no proxy of this machine, and says nothing but that number.
 * - It sees the way from inside the house only. Many routers do not lead back to their own home, and a name may lead elsewhere from there: then
 *   the answer is that it could not be checked, never that all is well. */
object outsidecheck {
    // Python's `import ssl` can fail; a Python without it: nothing is checked then. Here it is always there (base).

    var HTTPS = 443; var HTTP = 80
    var SECONDS = 6  // for one address to answer
    var LONGEST = 9.0  // for all of it, also when an answer drips in
    var MOST_ADDRESSES = 4

    val _one = threading.Lock()  // one check at a time
    val _asked: MutableMap<String, MutableList<String>> = sharedMap()  // the numbers on their way -> the ports they came to: "home", "outside"
    var last: Dict = sharedMap<String, Any?>()  // what the last one found

    class Busy(words: String = "") : ValueError(words)

    /** Every GET passes here, at both ports, before anything else is looked at. */
    fun seen(path: String, port: String) {
        val came = if (_asked.isNotEmpty()) _asked[path.partition("?check=").third] else null
        if (came != null) {
            came.add(port)
        }
    }

    /** {"host", "found", "port", "status", "trusted", "at"}. `found`:
     * home: it came to home's port, by `port`; outside: to the right one, by every way; partly: by one, but another could not be looked at, or
     * somebody is there at `port`; inside: to the right one, but the name leads straight into the house here; other: somebody else answered, with
     * `status`; no_name: nobody knows this name; nothing: nobody answered. `trusted`: no browser will mind the certificate, as far as it was seen. */
    fun look(host: String): Dict {
        if (!truthy(ssl)) {
            throw Busy("it cannot be checked here: this Python has no https")
        }
        if (!_one.acquire(blocking = false)) {
            throw Busy("it is being checked already")
        }
        try {
            val found = dictOf("host" to host, "port" to 0, "status" to 0, "trusted" to true, *_look(host).pairs, "at" to time.time())
            last.clear()
            last.putAll(found)
            return found
        } finally {
            _one.release()
        }
    }

    fun _look(host: String): Dict {
        val until = time.monotonic() + LONGEST
        var addresses: MutableList<String> = mutableListOf()
        _together(listOf({ addresses.addAll(_addresses(host)) }), until)
        if (addresses.isEmpty()) {
            return dictOf("found" to "no_name")
        }
        addresses = addresses.toMutableList()  // a late answer adds nothing any more
        val ways = addresses.cut(0, MOST_ADDRESSES).flatMap { address -> listOf(HTTPS, HTTP, config.HTTP_PORT).distinct().map { port -> _Way(host, address, port) } }
        _asked.putAll(ways.associate { w -> w.number to w.came })
        try {
            _together(ways.map { w -> { w.go() } }, until)
        } finally {
            for (w in ways) {
                w.stop()
                _asked.remove(w.number)
            }
        }
        val home = ways.firstOrNull { w -> "home" in w.came }
        if (home != null) {
            return dictOf("found" to "home", "port" to home.port)
        }
        val front = ways.filter { w -> w.port == HTTPS }
        val other = front.firstOrNull { w -> w.answered && w.came.isEmpty() }
        if (other != null) {
            return dictOf("found" to "other", "status" to other.status)
        }
        val right = front.filter { w -> truthy(w.came) }
        if (right.isEmpty()) {
            return dictOf("found" to "nothing")
        }
        val trusted = right.all { w -> truthy(w.trusted) }
        if (right.any { w -> truthy(w.near) }) {
            return dictOf("found" to "inside", "trusted" to trusted)
        }
        val somebody = ways.filter { w -> w.port == config.HTTP_PORT }.any { w -> truthy(w.answered) && !truthy(w.near) }  // somebody is there, but did not hand the number on
        val every = len(right) == len(front) && len(addresses) <= MOST_ADDRESSES && ways.all { w -> truthy(w.done) }
        return dictOf("found" to (if (every && !somebody) "outside" else "partly"), "trusted" to trusted, "port" to (if (somebody) config.HTTP_PORT else 0))
    }

    fun _addresses(host: String): List<String> {
        val found: List<socket.AddrInfo>
        try {
            found = socket.getaddrinfo(host, HTTPS, type = socket.SOCK_STREAM)
        } catch (e: Exception) { if (e !is OSError && e !is UnicodeError) throw e
            return listOf()
        }
        return found.map { f -> str(f.sockaddr.first) }.distinct().toMutableList()
    }

    /** No router in between: an address of the house, or one of the internet (IPv6) that this machine or its neighbour has. */
    fun _near(here: String, there: String): Boolean {
        val (a, b) = listOf(here, there).map { x -> ipaddress.ipAddress(x.partition("%").first) }
        return !truthy(b.isGlobal) || a == b || b.version == 6 && a.high == b.high
    }

    fun _connect(address: String, port: Int): socket.socket {
        return socket.createConnection(Pair(address, port), timeout = SECONDS)
    }

    fun _together(tasks: List<() -> Unit>, until: Double) {
        val threads = tasks.map { t -> threading.Thread(target = { t() }, name = "outside-check", daemon = true) }
        for (t in threads) {
            t.start()
        }
        for (t in threads) {
            t.join(maxOf(0.0, until - time.monotonic()))
        }
    }

    /** One address of the name, at one port. */
    class _Way(host: String, address: String, port: Int) {
        var host = host; var address = address; var port = port
        var number = secrets.tokenUrlsafe(24); var came: MutableList<String> = sharedList()
        @Volatile var answered = false
        @Volatile var status = 0
        @Volatile var trusted = true
        @Volatile var near = false
        @Volatile var done = false
        @Volatile var _stopped = false
        @Volatile var _socket: socket.socket? = null

        fun go() {
            try {
                try {
                    _ask()
                } catch (e: ssl.SSLCertVerificationError) {  // where it leads matters all the same, and nothing is told there
                    trusted = false
                    _ask()
                }
            } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is http.client.HTTPException) throw e
            }
            done = !_stopped
        }

        fun _ask() {
            if (truthy(_stopped)) {
                return
            }
            val s = _connect(address, port); _socket = s
            with_(s) {
                near = _near(s.getsockname().first, address)
                if (near && port == config.HTTP_PORT) {
                    return  // at home that port is open, as it should be: it says nothing of the internet
                }
                answered = true
                val secure = port == HTTPS
                val c = http.client.HTTPConnection(host, port)
                _socket = if (secure) _secured(s, host, trusted) else s; c.sock = _socket  // another one: the first is empty then
                val name = if (port in listOf(HTTPS, HTTP)) host else "$host:$port"
                if (truthy(_stopped)) {  // meanwhile
                    return c.sock!!.close()
                }
                with_(c.sock!!) {
                    c.request("GET", "/api/hello?check=$number", headers = dictOf("Host" to name, "User-Agent" to "wax-player", "Connection" to "close"))
                    status = c.getresponse().status
                }
            }
        }

        /** An answer that never ends is not waited for. */
        fun stop() {
            _stopped = true
            if (truthy(_socket)) {
                suppress<OSError> {
                    _socket!!.shutdown(socket.SHUT_RDWR)
                }
            }
        }
    }

    fun _secured(s: socket.socket, host: String, strict: Boolean): socket.socket {
        val context = ssl.createDefaultContext()
        if (!strict) {
            context.checkHostname = false; context.verifyMode = ssl.CERT_NONE
        }
        return context.wrapSocket(s, serverHostname = host)
    }
}
