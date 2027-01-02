package server

import base.*

/** The one way out to an address that a person typed or a feed named (podcasts: the page, the feed, its picture, an episode).
 *
 * The server stands in the home network, so such an address could send it to the router, to the NAS or to itself. Nothing else in the server may
 * fetch one: no urlopen, no ffmpeg, no library (tests/test_outward.py looks for a second way). Every address, each redirect's too, goes the same way:
 *
 * - https at port 443 only, by a name, without a user and a password in it. An http address is asked by https;
 * - the name is looked up once, for IPv4 only: a device at home often has an IPv6 address that the whole world could reach. Every answer has to be
 *   a public address, and the line goes to the very one that was looked at. TLS then checks that the other side is who the name says;
 * - no proxy, no cookies, nothing of ours along but the plain name of the program, no redirect followed unseen;
 * - limits for the size, unpacked too, for the whole time with the lookup in it, and for silence.
 *
 * A program that runs the server inside itself may make the secured line by its own means (lines_by), for a Python without ssl. All of the above
 * stays here: it is told which address to call and whose certificate to ask for, and gives back a line that carries plain bytes.
 *
 * None of it can be turned off: there is no setting and no argument for it. What went wrong is said in a few words of ours (Refused.why), never
 * with the address, which may hold somebody's key, and never whether something at home answered. */
object outward {
    var ssl: ssl? = base.ssl  // a Python without it: see lines_by

    var LONGEST = 2000  // characters of an address
    val REDIRECTS = 5
    var SILENCE = 20.0  // seconds without a byte
    val TRIED = 3  // addresses of one name
    val PIECE = 64 * 1024
    val USER_AGENT = "wax-player-podcasts"  // not what the server calls itself elsewhere: the port for outside refuses it, so it never talks to itself

    val WHY = mapOf(
        "address" to "This is not an address that can be read",
        "nothing" to "Nothing answered there",   // also when the address is one at home
        "gone" to "There is nothing at this address any more",
        "answer" to "The answer could not be read",
        "big" to "This is too large",
        "slow" to "It took too long",
        "broken" to "The answer broke off",
        "busy" to "Too much is being fetched just now",
    )

    /** `why`: one of WHY. Nothing of the address or of the other side's words. `status`: its number, when that was no good; not in Python. */
    class Refused(val why: String, val status: Int = 0) : Exception(WHY.getValue(why))

    data class Kind(
        val most: Long,  // bytes, counted as they come and after unpacking
        val seconds: Double,  // until the answer begins, or until all of it is there
        val whole: Boolean,  // which of the two
        val packed: Boolean,  // gzip is taken
        val room: threading.BoundedSemaphore,  // how many at once
        val silence: Double? = null,  // not in Python: seconds without a byte, where SILENCE is too long
    )

    val _looks = threading.BoundedSemaphore(2)
    var PAGE = Kind(2_000_000, 30.0, true, true, _looks)
    val FEED = Kind(10_000_000, 30.0, true, true, _looks)
    val PICTURE = Kind(15_000_000, 30.0, true, false, threading.BoundedSemaphore(2))  // of its own: a slow picture must not hold up a feed
    val COVER = Kind(5_000_000, 8.0, true, false, threading.BoundedSemaphore(2))  // of what plays from another source: a page waits for it
    val EPISODE = Kind(1_000_000_000, 30.0, false, false, threading.BoundedSemaphore(4))

    var SOUND = Kind(600_000_000, 1800.0, true, false, threading.BoundedSemaphore(1))  // all of an episode, for its outline (server/episodewave.py)
    // not in Python: a radio station, which has no end (server/radiorelay.kt), and one that is tried before it is added. Places of their own: never a podcast's
    val LIVE = Kind(Long.MAX_VALUE, 10.0, false, false, threading.BoundedSemaphore(2), 15.0)
    val TRIED_STATION = Kind(1_000_000, 10.0, true, false, threading.BoundedSemaphore(1), 10.0)
    val TELL = Kind(1024, 10.0, true, false, threading.BoundedSemaphore(1))  // not in Python: a message for a relay (server/tell.kt). Of its answer only the status is read

    val _SAFE = "".join((0x21 until 0x7F).map { it.toChar().toString() })  // what stays as it is in an address
    val _LABEL = re.compile("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")

    /** (name, what is asked there) of an address that may be tried. */
    fun _read(address: Any?): Pair<String, String> {
        if (address !is String || len(address) > LONGEST || re.search("""[\x00-\x20\x7f\\]""", address) != null) {
            throw Refused("address")
        }
        val parts: urllib.parse.SplitResult
        val port: Int?
        val host: String
        val target: String
        try {
            parts = urllib.parse.urlsplit(address)
            port = parts.port
            host = (parts.hostname or { "" }).encode("idna").decode("ascii").lower().removeSuffix(".")
            target = urllib.parse.quote(parts.path or { "/" }, safe = _SAFE) + (if (parts.query.isNotEmpty()) "?${urllib.parse.quote(parts.query, safe = _SAFE)}" else "")
        } catch (e: ValueError) {  // UnicodeError is one
            throw Refused("address")
        }
        if (parts.scheme !in listOf("https", "http") || "@" in parts.netloc || port !in listOf(null, 443, if (parts.scheme == "http") 80 else 443)) {
            throw Refused("address")
        }
        val labels = host.split(".")
        // a last part that begins with a digit is no name but an address, in one of the ways to write one
        if (len(host) > 253 || len(labels) < 2 || !labels.all { _LABEL.fullmatch(it) != null } || labels.last().at(0).isdigit()) {
            throw Refused("address")
        }
        if (host == signin.host().removeSuffix(".")) {
            throw Refused("nothing")  // ourselves, by way of the internet
        }
        if (len(target) > 3 * LONGEST || !target.startsWith("/")) {
            throw Refused("address")
        }
        return Pair(host, target)
    }

    fun _left(until: Double): Double {
        val left = until - time.monotonic()
        if (left <= 0.0) {
            throw Refused("slow")
        }
        return left
    }

    fun _lookUp(host: String): List<String> {
        return socket.getaddrinfo(host, 443, socket.AF_INET, socket.SOCK_STREAM).map { a -> a.sockaddr.first }
    }

    /** The addresses of a name, all of them public ones. */
    fun _public(host: String, until: Double): List<String> {
        val found: MutableList<String> = mutableListOf()

        fun ask() {
            try {
                found.addAll(_lookUp(host))
            } catch (e: Exception) { if (e !is OSError && e !is UnicodeError) throw e
            }
        }

        val asking = threading.Thread(target = { ask() }, daemon = true)  // a lookup has no time limit of its own
        asking.start()
        asking.join(_left(until))
        if (asking.isAlive()) {
            throw Refused("slow")
        }
        for (a in found) {
            val ip = ipaddress.ipAddress(a)
            if (ip.version != 4 || !ip.isGlobal || ip.isMulticast) {  // not "not is_private": some are neither
                throw Refused("nothing")
            }
        }
        if (found.isEmpty()) {
            throw Refused("nothing")
        }
        return found.distinct().cut(0, TRIED)
    }

    fun _dial(ip: String, seconds: Double): socket.socket {
        return socket.createConnection(Pair(ip, 443), timeout = seconds)
    }

    fun _isOurselves(sock: socket.socket): Boolean {
        return sock.getpeername().first == sock.getsockname().first
    }

    /** The same before anything is sent: from which address would we call it? */
    fun _isOurOwn(ip: String): Boolean {
        return with_(socket.socket(socket.AF_INET, socket.SOCK_DGRAM)) { sock ->
            sock.connect(Pair(ip, 443))  // nothing goes out
            _isOurselves(sock)
        }!!
    }

    /** Each read has what is left of the whole time, and never more than SILENCE. */
    interface _InTime {
        var until: Double

        fun settimeout(value: Number?)

        fun recvInto(read: () -> Int): Int {
            settimeout(minOf(SILENCE, _left(until)))
            return read()
        }
    }

    /** A line that lines_by made. */
    class _Given(fileno: Int) : socket.socket(fileno = fileno), _InTime {
        override var until = 0.0

        override fun recvInto(buffer: ByteArray, nbytes: Int, flags: Int): Int = recvInto { super<socket.socket>.recvInto(buffer, nbytes, flags) }
    }

    class _Timed : ssl.SSLSocket(), _InTime {
        override var until = 0.0

        override fun recvInto(buffer: ByteArray, nbytes: Int, flags: Int): Int = recvInto { super<ssl.SSLSocket>.recvInto(buffer, nbytes, flags) }
    }

    @Volatile var _make: ((String, String, Double) -> socket.socket)? = null

    /** `make(ip, name, seconds)` makes each line from now on, not Python's ssl. Said once, before anything is answered. It calls
     * port 443 of that very `ip`, by TLS, with the certificate checked against `name` as a browser does, through no proxy,
     * and raises an error when any of it fails, in time; its words are repeated nowhere. It gives one end of a socket pair: what is written there
     * goes to the other side, what comes is read there, and the line ends when this end is closed. */
    fun linesBy(make: (String, String, Double) -> socket.socket) {
        if (_make != null) {
            throw RuntimeError("there is a way already")
        }
        _make = make
    }

    val _tlsOnce = functools.cache { ->
        val context = ssl!!.createDefaultContext()
        context.sslsocketClass = ::_Timed
        context
    }

    fun _tls(): ssl.SSLContext = _tlsOnce()

    fun _given(ip: String, host: String, until: Double): _Given {
        if (_isOurOwn(ip)) {
            throw Refused("nothing")
        }
        val seconds = minOf(SILENCE, _left(until))
        val line: _Given
        try {
            val made = _make!!(ip, host, seconds)
            if (ssl != null && made is ssl.SSLSocket) {  // bare, it would carry everything unsecured
                made.close()
                throw TypeError()
            }
            line = _Given(fileno = made.detach())
        } catch (e: Throwable) { if (e is BaseException) throw e  // another program's: whatever it is
            throw OSError("no line")
        }
        line.until = until
        line.settimeout(seconds)
        return line
    }

    fun _connect(host: String, until: Double): _InTime {
        for (ip in _public(host, until)) {
            var sock: socket.socket? = null
            try {
                if (_make != null) {
                    return _given(ip, host, until)
                }
                if (ssl == null) {
                    break
                }
                sock = _dial(ip, minOf(SILENCE, _left(until)))
                if (_isOurselves(sock)) {
                    throw Refused("nothing")
                }
                sock.settimeout(minOf(SILENCE, _left(until)))
                val line = _tls().wrapSocket(sock, serverHostname = host) as _InTime
                line.until = until
                return line
            } catch (e: Exception) { if (e !is OSError && e !is Refused) throw e
                if (sock != null) {
                    sock.close()
                }
                if (e is Refused) {
                    throw e
                }
            }
        }
        _left(until)
        throw Refused("nothing")
    }

    /** Speaks over the line it is given, which is secured, and never opens one by itself. */
    class _Connection(host: String, port: Int? = null) : http.client.HTTPConnection(host, port) {
        override val defaultPort get() = 443

        override val autoOpen get() = 0

        override fun connect() {
            throw Refused("nothing")
        }
    }

    /** What came back: `at`, the address after the redirects (it may hold somebody's key too),
     * `status` (200, 206, 304 or 416), `headers`, and its bytes with read() until b"". To be closed. */
    class Answer(kind: Kind, at: String, line: _InTime, connection: http.client.HTTPConnection, response: http.client.HTTPResponse) : With<Answer> {
        var at = at; var status = response.status; var headers = response.headers
        var _kind = kind; var _line = line; var _connection = connection; var _response = response; var _closed = false
        var _come = 0L; var _packed = 0L
        var _unpack: zlib.Decompress? = null
        var _empty = status in listOf(304, 416)  // they say something, and bring nothing
        init {
            if (!_empty) {
                val packing = (response.headers["Content-Encoding"] or { "identity" }).strip().lower()
                if (packing != "identity") {
                    if (!kind.packed || packing !in listOf("gzip", "x-gzip")) {
                        throw Refused("answer")
                    }
                    _unpack = zlib.decompressobj(31)
                }
                if ((response.length ?: 0) > kind.most) {
                    throw Refused("big")
                }
            }
        }

        fun _raw(): ByteArray {
            if (!_kind.whole) {  // an episode may take hours, but each piece has to come in time: not only some byte beside it
                _line.until = time.monotonic() + minOf(SILENCE, _kind.silence ?: SILENCE)
            }
            val data: ByteArray
            try {
                data = _response.read1(PIECE)
            } catch (e: TimeoutError) {
                throw Refused("slow")
            } catch (e: Exception) { if (e !is OSError && e !is http.client.HTTPException && e !is ValueError) throw e
                throw Refused("broken")
            }
            if (data.isEmpty() && (_response.length ?: 0) != 0L) {
                throw Refused("broken")  // less than was said
            }
            _packed += len(data)
            if (_packed > _kind.most) {
                throw Refused("big")
            }
            return data
        }

        fun _unpacked(): ByteArray {
            val _unpack = _unpack!!
            var data = b("")
            while (data.isEmpty()) {
                if (_unpack.eof) {
                    if (_unpack.unusedData.isNotEmpty() || _raw().isNotEmpty()) {
                        throw Refused("answer")  // something more behind it
                    }
                    break
                }
                val packed = _unpack.unconsumedTail or { _raw() }
                if (packed.isEmpty() && _packed == 0L) {
                    break  // nothing at all is no broken gzip
                }
                try {
                    data = _unpack.decompress(packed, PIECE)
                } catch (e: zlib.error) {
                    throw Refused("answer")
                }
                if (packed.isEmpty() && data.isEmpty()) {
                    throw Refused("broken")
                }
            }
            return data
        }

        /** The next piece, PIECE bytes at most. */
        fun read(): ByteArray {
            if (_empty) {
                return b("")
            }
            val data = if (_unpack != null) _unpacked() else _raw()
            _come += len(data)
            if (_come > _kind.most) {
                throw Refused("big")
            }
            return data
        }

        fun close() {
            if (!_closed) {
                _closed = true
                _kind.room.release()
                _response.close()
                _connection.close()
            }
        }

        override fun enter(): Answer {
            return this
        }

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }
    }

    data class _Asked(val at: String, val line: _InTime, val connection: http.client.HTTPConnection, val response: http.client.HTTPResponse)

    fun _ask(address: String, kind: Kind, headers: Map<String, String>, until: Double): _Asked {
        var address = address
        for (_ in 0 until REDIRECTS + 1) {
            val (host, target) = _read(address)
            val line = _connect(host, until)
            val connection = _Connection(host, 443)
            connection.sock = line as socket.socket
            val response: http.client.HTTPResponse
            val to: String
            try {
                connection.request("GET", target, headers = dictOf("User-Agent" to USER_AGENT, "Accept-Encoding" to (if (kind.packed) "gzip" else "identity"), *headers.pairs))
                response = connection.getresponse()
                if (response.status !in listOf(301, 302, 303, 307, 308)) {
                    return _Asked("https://$host$target", line, connection, response)
                }
                to = response.headers["Location"] or { "" }
                address = urllib.parse.urljoin("https://$host$target", to.encode("latin-1").decode("utf-8"))
            } catch (e: TimeoutError) {
                connection.close()
                throw Refused("slow")
            } catch (e: Throwable) {
                connection.close()
                if (e is OSError || e is http.client.HTTPException || e is ValueError) throw Refused("answer")
                throw e
            }
            response.close()
            connection.close()
            if (to.isEmpty()) {
                throw Refused("answer")
            }
        }
        throw Refused("answer")  // round and round
    }

    /** Asks there. `headers`: Range, If-None-Match and the like, None for one that is not known; never anything of ours. */
    fun open(address: String, kind: Kind, headers: Map<String, String?>? = null): Answer {
        val until = time.monotonic() + kind.seconds
        if (!kind.room.acquire(timeout = if (kind.whole) kind.seconds else 0.0)) {
            throw Refused("busy")
        }
        var connection: http.client.HTTPConnection? = null; var response: http.client.HTTPResponse? = null
        try {
            val (at, line, connection_, response_) = _ask(address, kind, (headers ?: mapOf()).filter { (_, v) -> v != null }.mapValues { (_, v) -> v!! }, until); connection = connection_; response = response_
            if (response.status in listOf(404, 410)) {
                throw Refused("gone")
            }
            if (response.status !in listOf(200, 206, 304, 416)) {
                throw Refused("answer", response.status)
            }
            return Answer(kind, at, line, connection, response)
        } catch (e: Throwable) {
            if (response != null) {
                response.close()
            }
            if (connection != null) {
                connection.close()
            }
            kind.room.release()
            throw e
        }
    }

    /** Not in Python. Gives `data`, JSON, to an address of ours, the same strict way, and says the status that came back. No redirect is followed, and nothing of the answer
     * is read but its first line and headers. */
    fun post(address: String, data: ByteArray, kind: Kind = TELL): Int {
        val until = time.monotonic() + kind.seconds
        if (!kind.room.acquire(timeout = kind.seconds)) {
            throw Refused("busy")
        }
        var connection: http.client.HTTPConnection? = null
        try {
            val (host, target) = _read(address)
            val line = _connect(host, until)
            connection = _Connection(host, 443)
            connection.sock = line as socket.socket
            connection.request("POST", target, data, dictOf("User-Agent" to USER_AGENT, "Accept-Encoding" to "identity", "Content-Type" to "application/json"))
            val response = connection.getresponse()
            response.close()
            return response.status
        } catch (e: TimeoutError) {
            throw Refused("slow")
        } catch (e: Exception) {
            if (e is OSError || e is http.client.HTTPException || e is ValueError) throw Refused("answer")
            throw e
        } finally {
            if (connection != null) {
                connection.close()
            }
            kind.room.release()
        }
    }

    /** All of a page, a feed or a picture: (status, headers, bytes). */
    fun fetch(address: String, kind: Kind, headers: Map<String, String?>? = null): Triple<Int, http.client.HTTPMessage, ByteArray> {
        return with_(open(address, kind, headers)) { answer ->
            Triple(answer.status, answer.headers, b("").join(iter(answer::read, b(""))))
        }!!
    }
}
