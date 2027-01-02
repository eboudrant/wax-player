/**
 * Python's `http.client` and `http.server`, over [socket]: the same bytes go out, in the same pieces.
 *
 * A handler has nothing in its head, and is given its request later: `class Handler : http.server.BaseHTTPRequestHandler()`, `Server(address, ::Handler)`.
 * It answers by `override fun doGET()`, `doPOST()` and so on, Python's `do_GET`: each is there already, and says 501 until it is overridden.
 * [http.server.BaseHTTPRequestHandler.method] finds it by the word in the request; to be overridden for a word that is none of the nine.
 *
 * What differs from Python: a request without a version (HTTP/0.9: `GET /` and no more) has headers here, of which there are none. Python puts a dict in
 * their place, and what asks it for more than a dict can do goes wrong.
 */
package base

import kotlin.concurrent.Volatile

object http {
    /** What each number means, in short and in a sentence. */
    val responses: Map<Int, Pair<String, String>> =
        mapOf(
            100 to ("Continue" to "Request received, please continue"),
            101 to ("Switching Protocols" to "Switching to new protocol; obey Upgrade header"),
            102 to ("Processing" to "Server is processing the request"), 103 to ("Early Hints" to "Headers sent to prepare for the response"),
            200 to ("OK" to "Request fulfilled, document follows"), 201 to ("Created" to "Document created, URL follows"),
            202 to ("Accepted" to "Request accepted, processing continues off-line"),
            203 to ("Non-Authoritative Information" to "Request fulfilled from cache"), 204 to ("No Content" to "Request fulfilled, nothing follows"),
            205 to ("Reset Content" to "Clear input form for further input"), 206 to ("Partial Content" to "Partial content follows"),
            207 to ("Multi-Status" to "Response contains multiple statuses in the body"),
            208 to ("Already Reported" to "Operation has already been reported"),
            226 to ("IM Used" to "Request completed using instance manipulations"),
            300 to ("Multiple Choices" to "Object has several resources -- see URI list"),
            301 to ("Moved Permanently" to "Object moved permanently -- see URI list"), 302 to ("Found" to "Object moved temporarily -- see URI list"),
            303 to ("See Other" to "Object moved -- see Method and URL list"), 304 to ("Not Modified" to "Document has not changed since given time"),
            305 to ("Use Proxy" to "You must use proxy specified in Location to access this resource"),
            307 to ("Temporary Redirect" to "Object moved temporarily -- see URI list"),
            308 to ("Permanent Redirect" to "Object moved permanently -- see URI list"),
            400 to ("Bad Request" to "Bad request syntax or unsupported method"),
            401 to ("Unauthorized" to "No permission -- see authorization schemes"),
            402 to ("Payment Required" to "No payment -- see charging schemes"),
            403 to ("Forbidden" to "Request forbidden -- authorization will not help"), 404 to ("Not Found" to "Nothing matches the given URI"),
            405 to ("Method Not Allowed" to "Specified method is invalid for this resource"),
            406 to ("Not Acceptable" to "URI not available in preferred format"),
            407 to ("Proxy Authentication Required" to "You must authenticate with this proxy before proceeding"),
            408 to ("Request Timeout" to "Request timed out; try again later"), 409 to ("Conflict" to "Request conflict"),
            410 to ("Gone" to "URI no longer exists and has been permanently removed"),
            411 to ("Length Required" to "Client must specify Content-Length"), 412 to ("Precondition Failed" to "Precondition in headers is false"),
            413 to ("Content Too Large" to "Content is too large"), 414 to ("URI Too Long" to "URI is too long"),
            415 to ("Unsupported Media Type" to "Entity body in unsupported format"),
            416 to ("Range Not Satisfiable" to "Cannot satisfy request range"),
            417 to ("Expectation Failed" to "Expect condition could not be satisfied"),
            418 to ("I'm a Teapot" to "Server refuses to brew coffee because it is a teapot"),
            421 to ("Misdirected Request" to "Server is not able to produce a response"),
            422 to ("Unprocessable Content" to "Server is not able to process the contained instructions"),
            423 to ("Locked" to "Resource of a method is locked"), 424 to ("Failed Dependency" to "Dependent action of the request failed"),
            425 to ("Too Early" to "Server refuses to process a request that might be replayed"),
            426 to ("Upgrade Required" to "Server refuses to perform the request using the current protocol"),
            428 to ("Precondition Required" to "The origin server requires the request to be conditional"),
            429 to ("Too Many Requests" to "The user has sent too many requests in a given amount of time (\"rate limiting\")"),
            431 to ("Request Header Fields Too Large" to "The server is unwilling to process the request because its header fields are too large"),
            451 to ("Unavailable For Legal Reasons" to "The server is denying access to the resource as a consequence of a legal demand"),
            500 to ("Internal Server Error" to "Server got itself in trouble"), 501 to ("Not Implemented" to "Server does not support this operation"),
            502 to ("Bad Gateway" to "Invalid responses from another server/proxy"),
            503 to ("Service Unavailable" to "The server cannot process the request due to a high load"),
            504 to ("Gateway Timeout" to "The gateway server did not receive a timely response"),
            505 to ("HTTP Version Not Supported" to "Cannot fulfill request"),
            506 to ("Variant Also Negotiates" to "Server has an internal configuration error"),
            507 to ("Insufficient Storage" to "Server is not able to store the representation"),
            508 to ("Loop Detected" to "Server encountered an infinite loop while processing a request"),
            510 to ("Not Extended" to "Request does not meet the resource access policy"),
            511 to ("Network Authentication Required" to "The client needs to authenticate to gain network access"),
        )

    /** A part of a line, as `latin-1`. */
    private fun latin(b: ByteArray, from: Int, to: Int): String {
        for (i in from until to) if (b[i] < 0) return CharArray(to - from) { (b[from + it].toInt() and 255).toChar() }.concatToString()
        return b.decodeToString(from, to)
    }

    object client {
        val HTTP_PORT = 80
        val HTTPS_PORT = 443
        private val MAXLINE = 65536
        private val MAXHEADERS = 100

        // ── what goes wrong ──

        /**
         * What all errors here have in common. No class: [RemoteDisconnected] is one of these and a ConnectionResetError, and Java allows one parent. So
         * `except http.client.HTTPException as e` is `catch (e: Exception) { if (e !is http.client.HTTPException) throw e`, also when it is the only one.
         */
        interface HTTPException

        open class NotConnected : Exception(""), HTTPException

        open class InvalidURL(words: String) : Exception(words), HTTPException

        open class UnknownProtocol(val version: String) : Exception(version), HTTPException

        open class TooManyHeaders(words: String) : Exception(words), HTTPException

        /** @param expected how many bytes more there should have been, null when that is not known. */
        open class IncompleteRead(val partial: ByteArray, val expected: Long? = null) :
            Exception("IncompleteRead(${partial.size} bytes read${if (expected != null) ", $expected more expected" else ""})"), HTTPException

        open class ImproperConnectionState(words: String = "") : Exception(words), HTTPException

        open class CannotSendRequest(words: String = "") : ImproperConnectionState(words)

        open class CannotSendHeader(words: String = "") : ImproperConnectionState(words)

        open class ResponseNotReady(words: String = "") : ImproperConnectionState(words)

        open class BadStatusLine(line: String) : Exception(line.ifEmpty { "''" }), HTTPException {
            val line = line.ifEmpty { "''" }
        }

        open class LineTooLong(lineType: String) : Exception("got more than $MAXLINE bytes when reading $lineType"), HTTPException

        /** The other side closed the line without a word. A BadStatusLine too in Python. */
        open class RemoteDisconnected(words: String) : ConnectionResetError(words), HTTPException {
            override val message: String? get() = strerror
        }

        // ── headers ──

        open class HTTPMessage : email.message.Message() {
            /** "text/html", in small letters and without what follows it. "text/plain" when nothing proper is said. */
            fun getContentType(): String =
                (get("content-type") ?: "text/plain").partition(";").first.strip().lower().let { if (it.count("/") == 1) it else "text/plain" }

            fun getContentMaintype(): String = getContentType().partition("/").first
        }

        /** The lines up to the first empty one, that one too. */
        private fun readHeaders(fp: IO): List<ByteArray> {
            val headers = mutableListOf<ByteArray>()
            while (true) {
                val line = fp.readline(MAXLINE + 1)
                if (line.size > MAXLINE) throw LineTooLong("header line")
                headers.add(line)
                if (headers.size > MAXHEADERS) throw TooManyHeaders("got more than $MAXHEADERS headers")
                if (line.isEmpty() || line.size == 1 && line[0] == 10.toByte() || line.size == 2 && line[0] == 13.toByte()) return headers
            }
        }

        fun parseHeaders(fp: IO): HTTPMessage = readHeaders(fp).let { plain(it) ?: parsed(it) }

        /**
         * As [parsed], for lines that are each a header like any other, which they nearly always are. Null: nothing is decided here, [parsed] looks at them.
         *
         * Taken: `name: value` up to the first empty line, each ended by \r\n or \n. The name is one or more of the characters 33 to 126 without the colon;
         * of the value the spaces and tabs in front are left out and nothing else, and its bytes are latin-1.
         *
         * Not taken: a line that begins with a space or a tab (it goes on with the one before), one without a colon or a name, a \r inside a line, headers
         * that end without an empty line, and what calls itself `multipart` or `message`.
         */
        private fun plain(lines: List<ByteArray>): HTTPMessage? {
            val it = HTTPMessage()
            for (n in lines.indices) {
                val line = lines[n]
                var end = line.size
                if (end == 0 || line[end - 1] != 10.toByte()) return null
                end--
                if (end > 0 && line[end - 1] == 13.toByte()) end--
                if (end == 0) {
                    it.setPayload("")
                    return if (n == lines.lastIndex && (it["content-type"] == null || it.getContentMaintype().let { kind -> kind != "message" && kind != "multipart" })) it else null
                }
                var colon = 0
                while (colon < end && line[colon] != 58.toByte()) if (line[colon++] !in 33..126) return null
                if (colon == 0 || colon == end) return null
                var from = colon + 1
                while (from < end && (line[from] == 32.toByte() || line[from] == 9.toByte())) from++
                for (i in from until end) if (line[i] == 13.toByte()) return null
                it[latin(line, 0, colon)] = latin(line, from, end)
            }
            return null
        }

        private val BOUNDARY = Regex("""boundary\s*=\s*"?([^";]+)""", RegexOption.IGNORE_CASE)
        private val LINES = Regex("[^\r\n]+")
        private val NAMED = Regex("""boundary\s*=""", RegexOption.IGNORE_CASE)

        private fun parsed(lines: List<ByteArray>): HTTPMessage {
            val it = email.messageFromString(lines.joinToString("") { it.decode("latin-1") }, ::HTTPMessage) as HTTPMessage
            // a lone \r ends the headers early: what came after is below them. For two kinds Python reads that again, and has a list there
            val below = it.getPayload() as? String ?: ""
            if (it["content-type"] == null) return it // most have none, and then it is no kind that has parts
            val edge = BOUNDARY.find(it["content-type"] ?: "")?.groupValues?.get(1)?.trim()
            val parts = edge != null && LINES.findAll(below).any { l -> l.value.startsWith("--$edge") }
            if (it.getContentMaintype() == "message" || it.getContentMaintype() == "multipart" && parts)
                it.setPayload(listOf(email.messageFromString(below, ::HTTPMessage)))
            if (parts && it.getContentMaintype() == "multipart" && "--$edge--" !in below) it.defects.add(email.errors.CloseBoundaryNotFoundDefect())
            if (!parts && it.getContentMaintype() == "multipart") {
                val named = NAMED.containsMatchIn(it["content-type"] ?: "")
                if (named && it.get("content-transfer-encoding", "8bit").lower() !in listOf("7bit", "8bit", "binary"))
                    it.defects.add(email.errors.InvalidMultipartContentTransferEncodingDefect())
                it.defects.add(if (named) email.errors.StartBoundaryNotFoundDefect() else email.errors.NoBoundaryInMultipartDefect())
                it.defects.add(email.errors.MultipartInvariantViolationDefect())
            }
            return it
        }

        // ── the answer ──

        /** `int(x)` of a length, which can be longer than any: then it is the longest there is. */
        private fun whole(x: String, base: Int = 10): Long? {
            val t = x.strip().removePrefix("+").let { if (base == 16) it.lower().removePrefix("0x") else it }
            if (!Regex(if (base == 16) "[0-9a-f]+(_[0-9a-f]+)*" else "[0-9]+(_[0-9]+)*").matches(t)) return null
            return t.replace("_", "").toLongOrNull(base) ?: Long.MAX_VALUE
        }

        /** An answer, to be read like a file. [length]: how much is still to come, null when nobody said. */
        open class HTTPResponse internal constructor(from: IO, private val _method: String?) : IO, With<HTTPResponse> {
            constructor(sock: socket.socket, debuglevel: Int = 0, method: String? = null) : this(sock.makefile("rb"), method)

            var fp: IO? = from
                private set
            private var heads: HTTPMessage? = null
            var headers: HTTPMessage
                get() = heads ?: throw ResponseNotReady()
                internal set(x) {
                    heads = x
                }
            var version = 0
                private set
            var status = 0
                internal set
            val code: Int get() = status
            var reason = ""
                internal set
            var chunked = false
                private set
            private var chunkLeft: Long? = null
            var length: Long? = null
                private set
            var willClose = false
                private set

            /** Where it came from in the end. Only what `urllib` opened knows it. */
            var url = ""
                internal set
            override var closed = false
                protected set

            internal fun readStatus(): Triple<String, Int, String> {
                val line = fp!!.readline(MAXLINE + 1).decode("latin-1")
                if (line.length > MAXLINE) throw LineTooLong("status line")
                if (line.isEmpty()) throw RemoteDisconnected("Remote end closed connection without response")
                val parts = line.split(null, 2)
                val version = if (parts.size < 2) "" else parts[0]
                if (!version.startsWith("HTTP/")) {
                    closeConn()
                    throw BadStatusLine(line)
                }
                val status = whole(parts[1])
                if (status == null || status !in 100..999) throw BadStatusLine(line)
                return Triple(version, status.toInt(), parts.getOrElse(2) { "" })
            }

            open fun begin() {
                if (heads != null) return
                var (version, status, reason) = readStatus()
                while (status == 100) {
                    readHeaders(fp!!)
                    readStatus().let { (v, s, r) ->
                        version = v
                        status = s
                        reason = r
                    }
                }
                this.status = status
                this.reason = reason.strip()
                this.version = if (version in listOf("HTTP/1.0", "HTTP/0.9")) 10 else if (version.startsWith("HTTP/1.")) 11 else throw UnknownProtocol(version)
                headers = parseHeaders(fp!!)
                chunked = headers["transfer-encoding"]?.lower() == "chunked"
                willClose = closes()
                length = if (chunked) null else headers["content-length"]?.let { whole(it) }
                if (status == 204 || status == 304 || status in 100..199 || _method == "HEAD") length = 0
                if (!willClose && !chunked && length == null) willClose = true
            }

            private fun closes(): Boolean {
                val conn = headers["connection"]?.lower() ?: ""
                if (version == 11) return "close" in conn
                if (!headers["keep-alive"].isNullOrEmpty() || "keep-alive" in conn) return false
                return "keep-alive" !in (headers["proxy-connection"]?.lower() ?: "")
            }

            private fun closeConn() {
                val it = fp
                fp = null
                it?.close()
            }

            override fun close() {
                closed = true
                closeConn()
            }

            /** Nothing more can come: all of it was read, or it was closed. */
            fun isclosed(): Boolean = fp == null

            override fun read(n: Int): ByteArray {
                val fp = this.fp ?: return ByteArray(0)
                if (_method == "HEAD") {
                    closeConn()
                    return ByteArray(0)
                }
                if (chunked) return readChunked(if (n < 0) null else n.toLong())
                val length = this.length
                if (n >= 0) {
                    val most = if (length != null && n > length) length.toInt() else n
                    return fp.read(most).also { took(it.size, most) }
                }
                val all = if (length == null) {
                    fp.read()
                } else {
                    try {
                        safeRead(length)
                    } catch (e: IncompleteRead) {
                        closeConn()
                        throw e
                    }
                }
                if (length != null) this.length = 0
                closeConn()
                return all
            }

            /** After `n` bytes came, where `asked` were asked for. */
            private fun took(n: Int, asked: Int) {
                if (n == 0 && asked != 0) {
                    closeConn()
                } else {
                    length?.let {
                        length = it - n
                        if (it == n.toLong()) closeConn()
                    }
                }
            }

            private fun nextChunk(): Long? {
                var left = chunkLeft
                if (left != null && left != 0L) return left
                if (left != null) safeRead(2)
                val line = fp!!.readline(MAXLINE + 1).decode("latin-1")
                if (line.length > MAXLINE) throw LineTooLong("chunk size")
                left = whole(line.partition(";").first, 16)
                if (left == null) {
                    closeConn()
                    throw IncompleteRead(ByteArray(0))
                }
                if (left == 0L) {
                    while (true) {
                        val more = fp!!.readline(MAXLINE + 1)
                        if (more.size > MAXLINE) throw LineTooLong("trailer line")
                        if (more.isEmpty() || more.decode("latin-1") in listOf("\r\n", "\n")) break
                    }
                    closeConn()
                    left = null
                }
                chunkLeft = left
                return left
            }

            private fun readChunked(amt: Long?): ByteArray {
                val value = ByteSink()
                var wanted = amt
                try {
                    while (true) {
                        val left = nextChunk() ?: break
                        if (wanted != null && wanted <= left) {
                            value.write(safeRead(wanted))
                            chunkLeft = left - wanted
                            break
                        }
                        value.write(safeRead(left))
                        if (wanted != null) wanted -= left
                        chunkLeft = 0
                    }
                } catch (e: IncompleteRead) {
                    throw IncompleteRead(value.bytes())
                }
                return value.bytes()
            }

            /** That many bytes, or an IncompleteRead with those that came. */
            private fun safeRead(amt: Long): ByteArray {
                val data = ByteSink()
                while (data.size < amt) {
                    val b = fp!!.read(minOf(amt - data.size, maxOf(data.size.toLong(), 1L shl 20)).toInt())
                    if (b.isEmpty()) throw IncompleteRead(data.bytes(), amt - data.size)
                    data.write(b)
                }
                return data.bytes()
            }

            override fun read1(n: Int): ByteArray {
                val fp = this.fp ?: return ByteArray(0)
                if (_method == "HEAD") return ByteArray(0)
                if (chunked) {
                    val left = nextChunk()
                    if (left == null || n == 0) return ByteArray(0)
                    val b = this.fp!!.read1(if (n in 0..left) n else minOf(left, Int.MAX_VALUE.toLong()).toInt().coerceAtMost(1 shl 20))
                    chunkLeft = left - b.size
                    if (b.isEmpty()) throw IncompleteRead(ByteArray(0))
                    return b
                }
                val length = this.length
                val most = if (length != null && (n < 0 || n > length)) minOf(length, 1L shl 30).toInt() else n
                return fp.read1(if (most > 1 shl 20) 1 shl 20 else most).also { took(it.size, most) }
            }

            override fun readline(limit: Int): ByteArray {
                val fp = this.fp ?: return ByteArray(0)
                if (_method == "HEAD") return ByteArray(0)
                if (chunked) {
                    val line = ByteSink()
                    while (limit < 0 || line.size < limit) {
                        suppress<IncompleteRead> { nextChunk() } // Python looks ahead here, and minds nothing
                        val b = read(1)
                        if (b.isEmpty()) break
                        line.write(b)
                        if (b[0] == 10.toByte()) break
                    }
                    return line.bytes()
                }
                val length = this.length
                val most = if (length != null && (limit < 0 || limit > length)) minOf(length, Int.MAX_VALUE.toLong()).toInt() else limit
                return fp.readline(most).also { took(it.size, most) }
            }

            override fun fileno(): Int = fp?.fileno() ?: throw AttributeError("'NoneType' object has no attribute 'fileno'")

            /** All headers of that name in one text, with commas between them. */
            fun getheader(name: String, default: String? = null): String? = headers.getAll(name)?.joinToString(", ") ?: default

            fun getheaders(): List<Pair<String, String>> = headers.items()

            fun info(): HTTPMessage = headers

            fun geturl(): String = url

            fun getcode(): Int = status

            override fun enter() = this

            override fun exit(error: Throwable?): Boolean {
                close()
                return false
            }
        }

        // ── the request ──

        private fun noControl(x: String) {
            val bad = x.firstOrNull { it <= ' ' || it == '\u007f' } ?: return
            throw InvalidURL("URL can't contain control characters. ${repr(x)} (found at least ${repr(bad.toString())})")
        }

        /**
         * One line to a server, for one request after the other. A line that somebody opened already is put into [sock].
         *
         * A subclass may override [defaultPort] and [autoOpen].
         */
        open class HTTPConnection(
            host: String, port: Int? = null, var timeout: Number? = null, val sourceAddress: Pair<String, Int>? = null, val blocksize: Int = 8192,
        ) {
            open val defaultPort: Int get() = HTTP_PORT

            /** 0: a request without a line is an error, and opens none. */
            open val autoOpen: Int get() = 1

            val host: String
            private val said: Int?
            val port: Int get() = said ?: defaultPort
            var sock: socket.socket? = null
            private val buffer = mutableListOf<ByteArray>()
            private var response: HTTPResponse? = null
            private var state = "Idle"
            private var _method: String? = null
            internal var tunnel: Pair<String, Int?>? = null
                private set
            private var tunnelHeaders: Map<String, String> = emptyMap()

            init {
                val (h, p) = hostport(host, port)
                this.host = h
                said = p
                noControl(h)
            }

            private fun hostport(host: String, port: Int?): Pair<String, Int?> {
                var name = host
                var number = port
                if (port == null) {
                    val i = host.lastIndexOf(':')
                    if (i > host.lastIndexOf(']')) {
                        val last = host.substring(i + 1)
                        if (last.isNotEmpty()) number = whole(last)?.toInt() ?: throw InvalidURL("nonnumeric port: '$last'")
                        name = host.substring(0, i)
                    }
                }
                if (name.startsWith("[") && name.endsWith("]")) name = name.cut(1, -1)
                return name to number
            }

            /** The line goes to a proxy, which is to pass it on to `host`. */
            fun setTunnel(host: String, port: Int? = null, headers: Map<String, String> = emptyMap()) {
                if (sock != null) throw RuntimeError("Can't set up tunnel for established connection")
                val (h, p) = hostport(host, port)
                tunnel = h to p
                val said = "Host" to "${idna(h).decode("ascii")}:${p ?: defaultPort}"
                tunnelHeaders = if (headers.keys.any { it.lower() == "host" }) headers else headers + said
            }

            private fun wrapIpv6(ip: String) = if (':' in ip && !ip.startsWith("[")) "[$ip]" else ip

            private fun plain(name: String) = if (name.all { it < '\u0080' }) name else idna(name).decode("ascii")

            /** Python leaves out the interface of an address: "[fe80::1%en0]" is "[fe80::1]" there. */
            private fun noZone(x: String) = if ('%' in x) x.substringBefore('%') + "]" else x

            private fun openTunnel(to: Pair<String, Int?>) {
                val asked = "CONNECT ${wrapIpv6(idna(to.first).decode("ascii"))}:${to.second ?: defaultPort} HTTP/1.1\r\n"
                send((asked + tunnelHeaders.entries.joinToString("") { (k, v) -> "$k: $v\r\n" } + "\r\n").encode("latin-1"))
                val answer = HTTPResponse(sock!!, method = _method)
                try {
                    val (_, code, message) = answer.readStatus()
                    readHeaders(answer.fp!!)
                    if (code != 200) {
                        close()
                        throw OSError("Tunnel connection failed: $code ${message.strip()}")
                    }
                } finally {
                    answer.close()
                }
            }

            open fun connect() {
                val s = socket.createConnection(host to port, timeout, sourceAddress)
                sock = s
                suppress<OSError> { s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1) }
                tunnel?.let { openTunnel(it) }
            }

            open fun close() {
                state = "Idle"
                try {
                    val s = sock
                    sock = null
                    s?.close()
                } finally {
                    val r = response
                    response = null
                    r?.close()
                }
            }

            /** @param data bytes, something to read them from, or several pieces of them. */
            open fun send(data: Any) {
                if (sock == null) if (autoOpen != 0) connect() else throw NotConnected()
                val s = sock!!
                when (data) {
                    is ByteArray -> s.sendall(data)
                    is IO -> while (true) s.sendall(data.read(blocksize).ifEmpty_ { return })
                    is Iterable<*> -> data.forEach { s.sendall(it as ByteArray) }
                    else -> throw TypeError("data should be a bytes-like object or an iterable, got ${repr(data)}")
                }
            }

            private inline fun ByteArray.ifEmpty_(block: () -> ByteArray) = if (isEmpty()) block() else this

            open fun putrequest(method: String, url: String, skipHost: Boolean = false, skipAcceptEncoding: Boolean = false) {
                if (response?.isclosed() == true) response = null
                if (state != "Idle") throw CannotSendRequest(state)
                state = "Request-started"
                val bad = method.firstOrNull { it < ' ' }?.toString()
                if (bad != null) throw ValueError("method can't contain control characters. ${repr(method)} (found at least ${repr(bad)})")
                _method = method
                val at = url.ifEmpty { "/" }
                noControl(at)
                buffer.add("$method $at HTTP/1.1".encode("ascii"))
                if (!skipHost) {
                    val netloc = if (at.startsWith("http")) urllib.parse.urlsplit(at).netloc else ""
                    if (netloc.isNotEmpty()) {
                        putheader("Host", noZone(plain(netloc)))
                    } else {
                        val (h, p) = tunnel?.let { (h, p) -> h to (p ?: defaultPort) } ?: (host to port)
                        val name = wrapIpv6(plain(h)).let { if (':' in h) noZone(it) else it }
                        putheader("Host", if (p == defaultPort) name else "$name:$p")
                    }
                }
                if (!skipAcceptEncoding) putheader("Accept-Encoding", "identity")
            }

            open fun putheader(header: String, vararg values: Any?) {
                if (state != "Request-started") throw CannotSendHeader()
                val name = header.encode("ascii")
                if (!Regex("[^:\\s][^:\r\n]*").matches(header)) throw ValueError("Invalid header name ${repr(name)}")
                val all = values.map { v -> if (v is ByteArray) v else if (v is String) v.encode("latin-1") else s(v).encode("ascii") }
                for (v in all) if (Regex("\n(?![ \t])|\r(?![ \t\n])").containsMatchIn(v.decode("latin-1"))) throw ValueError("Invalid header value ${repr(v)}")
                buffer.add(name + ": ".encode() + all.reduce { a, b -> a + "\r\n\t".encode() + b })
            }

            open fun endheaders(messageBody: Any? = null, encodeChunked: Boolean = false) {
                if (state != "Request-started") throw CannotSendHeader()
                state = "Request-sent"
                val head = ByteSink()
                for (b in buffer) {
                    head.write(b)
                    head.write("\r\n".encode())
                }
                head.write("\r\n".encode())
                buffer.clear()
                send(head.bytes())
                if (messageBody == null) return
                val pieces = when (messageBody) {
                    is ByteArray -> listOf(messageBody)
                    is IO -> generateSequence { messageBody.read(blocksize).takeIf { it.isNotEmpty() } }.asIterable()
                    is Iterable<*> -> messageBody.map { it as ByteArray }
                    else -> throw TypeError("message_body should be a bytes-like object or an iterable, got ${repr(messageBody)}")
                }
                for (b in pieces) if (b.isNotEmpty()) send(if (encodeChunked) "${b.size.toString(16).upper()}\r\n".encode() + b + "\r\n".encode() else b)
                if (encodeChunked) send("0\r\n\r\n".encode())
            }

            /** @param body a text, bytes, something to read them from, or several pieces of them. Of the last two the headers have to say the length. */
            open fun request(method: String, url: String, body: Any? = null, headers: Map<String, Any?> = emptyMap(), encodeChunked: Boolean = false) {
                val names = headers.keys.map { it.lower() }
                putrequest(method, url, skipHost = "host" in names, skipAcceptEncoding = "accept-encoding" in names)
                var chunks = encodeChunked && "content-length" !in names
                val data = if (body is String) body.encode("latin-1") else body
                if ("content-length" !in names && "transfer-encoding" !in names) {
                    chunks = false
                    val n = contentLength(data, method)
                    if (n != null) {
                        putheader("Content-Length", n.toString())
                    } else if (data != null) {
                        chunks = true
                        putheader("Transfer-Encoding", "chunked")
                    }
                }
                for ((name, value) in headers) putheader(name, value)
                endheaders(data, chunks)
            }

            open fun getresponse(): HTTPResponse {
                if (response?.isclosed() == true) response = null
                if (state != "Request-sent" || response != null) throw ResponseNotReady(state)
                val r = HTTPResponse(sock!!, method = _method)
                try {
                    try {
                        r.begin()
                    } catch (e: ConnectionError) {
                        close()
                        throw e
                    }
                    state = "Idle"
                    if (r.willClose) close() else response = r // the line goes over to the answer, or is free again once that is read
                    return r
                } catch (e: Throwable) {
                    r.close()
                    throw e
                }
            }
        }

        internal fun contentLength(body: Any?, method: String): Int? =
            if (body == null) (if (method.upper() in listOf("PATCH", "POST", "PUT")) 0 else null) else (body as? ByteArray)?.size

        internal fun httpsContext(): ssl.SSLContext = ssl.createDefaultContext().apply { setAlpnProtocols(listOf("http/1.1")) }

        /** As [HTTPConnection], over a line that is secured once it is there. */
        open class HTTPSConnection(
            host: String, port: Int? = null, timeout: Number? = null, sourceAddress: Pair<String, Int>? = null, context: ssl.SSLContext? = null,
            blocksize: Int = 8192,
        ) : HTTPConnection(host, port, timeout, sourceAddress, blocksize) {
            private val _context = context ?: httpsContext()
            override val defaultPort: Int get() = HTTPS_PORT

            override fun connect() {
                super.connect()
                sock = _context.wrapSocket(sock!!, serverHostname = tunnel?.first ?: host)
            }
        }
    }

    object server {
        // ── who listens ──

        /**
         * Listens at an address, and has a handler for each connection.
         *
         * It is bound while it is made. So what a subclass changes of [requestQueueSize], [allowReuseAddress], [allowReusePort] and [addressFamily] is written
         * `override val requestQueueSize get() = 128`: with `= 128` it would not be there yet.
         *
         * @param RequestHandlerClass makes a handler: `::Handler`.
         */
        open class TCPServer(var serverAddress: Pair<String, Int>, val RequestHandlerClass: () -> BaseRequestHandler, bindAndActivate: Boolean = true) :
            With<TCPServer> {
            open val addressFamily: Int get() = socket.AF_INET
            open val requestQueueSize: Int get() = 5
            open val allowReuseAddress: Boolean get() = false
            open val allowReusePort: Boolean get() = false

            /** Python's `socket`: that name would hide the module's in every subclass. */
            var socket_: socket.socket = socket.socket(addressFamily, socket.SOCK_STREAM)
            private val down = threading.Event()

            @Volatile
            private var asked = false

            /** Of a subclass with threads, here because [serverClose] is called already while this is made, when the port is taken. */
            internal val threads = mutableListOf<threading.Thread>()

            init {
                if (requestQueueSize <= 0) throw RuntimeError("asked before this is made: write `override val requestQueueSize get() = ...`")
                if (bindAndActivate) {
                    try {
                        serverBind()
                        serverActivate()
                    } catch (e: Throwable) {
                        serverClose()
                        throw e
                    }
                }
            }

            open fun serverBind() {
                if (allowReuseAddress) socket_.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                if (allowReusePort) socket_.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
                socket_.listens = requestQueueSize
                socket_.bind(serverAddress)
                serverAddress = socket_.getsockname()
            }

            open fun serverActivate() = socket_.listen(requestQueueSize)

            open fun serverClose() = socket_.close()

            fun fileno(): Int = socket_.fileno()

            /** Until [shutdown], which another thread has to ask for. */
            open fun serveForever(pollInterval: Number = 0.5) {
                down.clear()
                try {
                    while (!asked) {
                        val ready = select.select(listOf(socket_), emptyList(), emptyList(), pollInterval).first
                        if (asked) break
                        if (ready.isNotEmpty()) handleRequestNoblock()
                        serviceActions()
                    }
                } finally {
                    asked = false
                    down.set()
                }
            }

            open fun shutdown() {
                asked = true
                down.wait()
            }

            /** Called after each look of [serveForever]. */
            open fun serviceActions() {}

            private fun handleRequestNoblock() {
                val (request, clientAddress) = try {
                    getRequest()
                } catch (e: OSError) {
                    return
                }
                if (!verifyRequest(request, clientAddress)) return shutdownRequest(request)
                try {
                    processRequest(request, clientAddress)
                } catch (e: Throwable) {
                    if (e !is BaseException) sys.handling(e) { handleError(request, clientAddress) }
                    shutdownRequest(request)
                    if (e is BaseException) throw e
                }
            }

            open fun getRequest(): Pair<socket.socket, Pair<String, Int>> = socket_.accept()

            open fun verifyRequest(request: socket.socket, clientAddress: Pair<String, Int>): Boolean = true

            open fun processRequest(request: socket.socket, clientAddress: Pair<String, Int>) {
                finishRequest(request, clientAddress)
                shutdownRequest(request)
            }

            open fun finishRequest(request: socket.socket, clientAddress: Pair<String, Int>) = RequestHandlerClass().answer(request, clientAddress, this)

            open fun shutdownRequest(request: socket.socket) {
                try {
                    request.shutdown(socket.SHUT_WR)
                } catch (e: OSError) {
                    // they are gone already
                }
                closeRequest(request)
            }

            open fun closeRequest(request: socket.socket) = request.close()

            /** What nobody caught: `sys.exception()` tells which error it is. */
            open fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {
                val line = "-".repeat(40)
                print(line, file = sys.stderr)
                print("Exception occurred during processing of request from", clientAddress, file = sys.stderr)
                sys.exception()?.let { traceback.printExc(it) }
                print(line, file = sys.stderr)
            }

            override fun enter() = this

            override fun exit(error: Throwable?): Boolean {
                serverClose()
                return false
            }
        }

        open class HTTPServer(serverAddress: Pair<String, Int>, RequestHandlerClass: () -> BaseRequestHandler, bindAndActivate: Boolean = true) :
            TCPServer(serverAddress, RequestHandlerClass, bindAndActivate) {
            override val allowReuseAddress get() = true

            /** Python asks the net for it at the start. */
            val serverName: String by lazy { socket.getfqdn(serverAddress.first) }
            val serverPort: Int get() = serverAddress.second
        }

        /** A thread for each connection. */
        open class ThreadingHTTPServer(serverAddress: Pair<String, Int>, RequestHandlerClass: () -> BaseRequestHandler, bindAndActivate: Boolean = true) :
            HTTPServer(serverAddress, RequestHandlerClass, bindAndActivate) {
            open val daemonThreads: Boolean get() = true
            open val blockOnClose: Boolean get() = true

            /** What the connection's thread does. */
            open fun processRequestThread(request: socket.socket, clientAddress: Pair<String, Int>) {
                try {
                    finishRequest(request, clientAddress)
                } catch (e: Throwable) {
                    if (e is BaseException) throw e
                    sys.handling(e) { handleError(request, clientAddress) }
                } finally {
                    shutdownRequest(request)
                }
            }

            override fun processRequest(request: socket.socket, clientAddress: Pair<String, Int>) {
                val t = threading.Thread(target = ::processRequestThread, args = listOf(request, clientAddress))
                t.daemon = daemonThreads
                if (blockOnClose && !t.daemon) {
                    threads.removeAll { !it.isAlive() }
                    threads.add(t)
                }
                t.start()
            }

            override fun serverClose() {
                super.serverClose()
                while (threads.isNotEmpty()) threads.removeAt(0).join()
            }
        }

        // ── who answers ──

        open class BaseRequestHandler {
            lateinit var request: socket.socket
            lateinit var clientAddress: Pair<String, Int>
            lateinit var server: TCPServer

            /** All of one connection. Python does this while the handler is made. */
            fun answer(request: socket.socket, clientAddress: Pair<String, Int>, server: TCPServer) {
                this.request = request
                this.clientAddress = clientAddress
                this.server = server
                setup()
                try {
                    handle()
                } finally {
                    finish()
                }
            }

            open fun setup() {}

            open fun handle() {}

            open fun finish() {}
        }

        /** What is written goes at once, but for the head of an answer whose body follows: both go together then. */
        private class SocketWriter(private val sock: socket.socket) : IO {
            override var closed = false

            /** What is written next is such a head. */
            var heads = false
            private var head: ByteArray? = null

            override fun write(b: ByteArray): Int {
                val before = head
                head = null
                if (heads && before == null) head = b else if (before != null) sock.sendall(before, b) else sock.sendall(b)
                return b.size
            }

            override fun flush() {
                val before = head ?: return
                head = null
                sock.sendall(before)
            }

            override fun fileno(): Int = sock.fileno()

            override fun close() {
                closed = true
            }
        }

        open class StreamRequestHandler : BaseRequestHandler() {
            /** Seconds for each wait, null for no end. */
            open val timeout: Number? get() = null
            open val disableNagleAlgorithm: Boolean get() = false
            lateinit var connection: socket.socket
            lateinit var rfile: IO
            lateinit var wfile: IO
            private var out: SocketWriter? = null

            /** Writes the head of an answer. `more`: its body comes at once. */
            internal fun writeHead(b: ByteArray, more: Boolean) {
                out?.heads = more
                try {
                    wfile.write(b)
                } finally {
                    out?.heads = false
                }
            }

            override fun setup() {
                connection = request
                timeout?.let { connection.settimeout(it) }
                if (disableNagleAlgorithm) connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, true)
                rfile = connection.makefile("rb")
                wfile = SocketWriter(connection).also { out = it }
            }

            override fun finish() {
                out?.let { if (it !== wfile) suppress<OSError> { it.flush() } }
                if (!wfile.closed) suppress<OSError> { wfile.flush() }
                wfile.close()
                rfile.close()
            }
        }

        private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        private fun two(n: Int) = n.toString().padStart(2, '0')

        private val PYTHON = "Python/${sys.version.split()[0]}"

        /** Many answers go out in one second, each with its date: the second, and how it is written. */
        @Volatile
        private var lastDate: Pair<Double, String> = -1.0 to "Wed, 31 Dec 1969 23:59:59 GMT"

        open class BaseHTTPRequestHandler : StreamRequestHandler() {
            open val sysVersion: String get() = PYTHON
            open val serverVersion: String get() = "BaseHTTP/0.6"

            /** With "HTTP/1.1" one connection brings several requests. */
            open val protocolVersion: String get() = "HTTP/1.0"
            open val defaultRequestVersion: String get() = "HTTP/0.9"
            open val errorMessageFormat: String get() = ERROR_MESSAGE
            open val errorContentType: String get() = "text/html;charset=utf-8"
            val responses: Map<Int, Pair<String, String>> get() = http.responses

            var rawRequestline = ByteArray(0)
            var requestline = ""
            var requestVersion = ""

            /** "" where Python has None: before the first line is understood. */
            var command = ""
            var closeConnection = true
            private var _path: String? = null
            private var _headers: client.HTTPMessage? = null
            private var headersBuffer = ByteSink()

            /** Of the answer that is begun: it says how long its body is, and that body is at hand. One of a file that can be asked for in parts is still to be read. */
            private var hasBody = false
            private var inParts = false

            var path: String
                get() = _path ?: throw AttributeError("'${this::class.simpleName}' object has no attribute 'path'")
                set(x) {
                    _path = x
                }

            var headers: client.HTTPMessage
                get() = _headers ?: throw AttributeError("'${this::class.simpleName}' object has no attribute 'headers'")
                set(x) {
                    _headers = x
                }

            /** Python's `hasattr(self, "path")`, and for "headers": false until a request was read so far. */
            fun hasattr(name: String): Boolean =
                if (name == "path") _path != null else if (name == "headers") _headers != null else throw ValueError("nothing is known of ${repr(name)}")

            /** Python's `self.headers = None`: nothing goes by them any more. */
            fun noHeaders() {
                _headers = null
            }

            /** False: an error was answered already, or there is nothing to answer. */
            open fun parseRequest(): Boolean {
                command = ""
                requestVersion = defaultRequestVersion
                closeConnection = true
                requestline = latin(rawRequestline, 0, rawRequestline.size).rstrip("\r\n")
                val words = requestline.split()
                if (words.isEmpty()) return false
                if (words.size >= 3) {
                    val version = words.last()
                    val numbers = if (version.startsWith("HTTP/")) version.substring(5).split(".") else emptyList()
                    if (numbers.size != 2 || numbers.any { n -> n.length !in 1..10 || n.any { it !in '0'..'9' } }) {
                        sendError(400, "Bad request version (${repr(version)})")
                        return false
                    }
                    val (major, minor) = numbers.map { it.toLong() }
                    if ((major > 1 || major == 1L && minor >= 1) && protocolVersion >= "HTTP/1.1") closeConnection = false
                    if (major >= 2) {
                        sendError(505, "Invalid HTTP version (${version.substring(5)})")
                        return false
                    }
                    requestVersion = version
                }
                if (words.size !in 2..3) {
                    sendError(400, "Bad request syntax (${repr(requestline)})")
                    return false
                }
                if (words.size == 2) {
                    closeConnection = true
                    if (words[0] != "GET") {
                        sendError(400, "Bad HTTP/0.9 request type (${repr(words[0])})")
                        return false
                    }
                }
                command = words[0]
                path = if (words[1].startsWith("//")) "/" + words[1].trimStart('/') else words[1]
                if (words.size == 2) {
                    headers = client.HTTPMessage()
                    return true
                }
                try {
                    headers = client.parseHeaders(rfile)
                } catch (e: Exception) {
                    if (e !is client.HTTPException) throw e
                    sendError(431, if (e is client.LineTooLong) "Line too long" else "Too many headers", e.message)
                    return false
                }
                val conntype = headers.get("Connection", "").lower()
                if (conntype == "close") closeConnection = true else if (conntype == "keep-alive" && protocolVersion >= "HTTP/1.1") closeConnection = false
                val waits = headers.get("Expect", "").lower() == "100-continue" && protocolVersion >= "HTTP/1.1" && requestVersion >= "HTTP/1.1"
                return if (waits) handleExpect100() else true
            }

            open fun handleExpect100(): Boolean {
                sendResponseOnly(100)
                endHeaders()
                return true
            }

            /** What answers this word of a request; null for one that nothing here knows. */
            open fun method(name: String): (() -> Unit)? =
                when (name) {
                    "GET" -> ::doGET
                    "HEAD" -> ::doHEAD
                    "POST" -> ::doPOST
                    "PUT" -> ::doPUT
                    "DELETE" -> ::doDELETE
                    "PATCH" -> ::doPATCH
                    "OPTIONS" -> ::doOPTIONS
                    "TRACE" -> ::doTRACE
                    "CONNECT" -> ::doCONNECT
                    else -> null
                }

            private fun unsupported() = sendError(501, "Unsupported method (${repr(command)})")

            open fun doGET() = unsupported()

            open fun doHEAD() = unsupported()

            open fun doPOST() = unsupported()

            open fun doPUT() = unsupported()

            open fun doDELETE() = unsupported()

            open fun doPATCH() = unsupported()

            open fun doOPTIONS() = unsupported()

            open fun doTRACE() = unsupported()

            open fun doCONNECT() = unsupported()

            open fun handleOneRequest() {
                try {
                    rawRequestline = rfile.readline(65537)
                    if (rawRequestline.size > 65536) {
                        requestline = ""
                        requestVersion = ""
                        command = ""
                        return sendError(414)
                    }
                    if (rawRequestline.isEmpty()) {
                        closeConnection = true
                        return
                    }
                    if (!parseRequest()) return wfile.flush()
                    (method(command) ?: return unsupported())()
                    wfile.flush()
                } catch (e: TimeoutError) {
                    logError("Request timed out: %s", "TimeoutError(${repr(e.message ?: "")})")
                    closeConnection = true
                }
            }

            override fun handle() {
                closeConnection = true
                do handleOneRequest() while (!closeConnection)
            }

            open fun sendError(code: Int, message: String? = null, explain: String? = null) {
                val (short, long) = responses[code] ?: ("???" to "???")
                val said = message ?: short
                logError("code %d, message %s", code, said)
                sendResponse(code, said)
                sendHeader("Connection", "close")
                val words = mapOf("code" to code, "message" to escape(said), "explain" to escape(explain ?: long))
                val body = if (code < 200 || code in listOf(204, 205, 304)) ByteArray(0) else (errorMessageFormat % words).encode("utf-8", "replace")
                if (body.isNotEmpty()) {
                    sendHeader("Content-Type", errorContentType)
                    sendHeader("Content-Length", body.size.toString())
                }
                endHeaders()
                if (command != "HEAD" && body.isNotEmpty()) wfile.write(body)
            }

            private fun escape(x: String) = x.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

            open fun sendResponse(code: Int, message: String? = null) {
                logRequest(code)
                sendResponseOnly(code, message)
                sendHeader("Server", versionString())
                sendHeader("Date", dateTimeString())
            }

            private fun line(a: String, b: String, c: String) {
                if (!headersBuffer.latin(a, b, c, "\r\n")) headersBuffer.write("$a$b$c\r\n".encode("latin-1"))
            }

            open fun sendResponseOnly(code: Int, message: String? = null) {
                hasBody = false
                inParts = code < 200 || code == 204 || code == 304
                if (requestVersion != "HTTP/0.9") line(protocolVersion, " $code ", message ?: responses[code]?.first ?: "")
            }

            open fun sendHeader(keyword: String, value: String) {
                if (requestVersion != "HTTP/0.9") line(keyword, ": ", value)
                if (keyword.length == 14 && keyword.lower() == "content-length") hasBody = value != "0"
                if (keyword.length == 13 && keyword.lower() == "accept-ranges") inParts = true
                if (keyword.length == 10 && keyword.lower() == "connection") {
                    if (value.lower() == "close") closeConnection = true else if (value.lower() == "keep-alive") closeConnection = false
                }
            }

            open fun endHeaders() {
                if (requestVersion == "HTTP/0.9") return
                headersBuffer.latin("\r\n")
                flushHeaders()
            }

            open fun flushHeaders() {
                val all = headersBuffer.bytes()
                writeHead(all, hasBody && !inParts && command != "HEAD")
                headersBuffer = ByteSink()
            }

            open fun logRequest(code: Any? = "-", size: Any? = "-") = logMessage("\"%s\" %s %s", requestline, s(code), s(size))

            open fun logError(format: String, vararg args: Any?) = logMessage(format, *args)

            open fun logMessage(format: String, vararg args: Any?) {
                val said = (format % args.toList()).replace("\\", "\\\\")
                    .map { if (it < ' ' || it in '\u007f'..'\u009f') "\\x${it.code.toString(16).padStart(2, '0')}" else it.toString() }.joinToString("")
                sys.stderr.write("${addressString()} - - [${logDateTimeString()}] $said\n")
            }

            open fun versionString(): String = "$serverVersion $sysVersion"

            /** "Mon, 04 Jan 2027 09:30:00 GMT" */
            open fun dateTimeString(timestamp: Number? = null): String {
                val second = kotlin.math.floor((timestamp ?: time.time()).toDouble())
                lastDate.let { (at, said) -> if (at == second) return said }
                val t = time.gmtime(second)
                return "${WEEKDAYS[t.tmWday]}, ${two(t.tmMday)} ${MONTHS[t.tmMon - 1]} ${clock(t)} GMT".also { lastDate = second to it }
            }

            private fun clock(t: struct_time) = "${t.tmYear.toString().padStart(4, '0')} ${two(t.tmHour)}:${two(t.tmMin)}:${two(t.tmSec)}"

            open fun logDateTimeString(): String =
                time.localtime(time.time()).let { t -> "${two(t.tmMday)}/${MONTHS[t.tmMon - 1]}/${clock(t)}" }

            open fun addressString(): String = clientAddress.first
        }

        private val ERROR_MESSAGE =
            """
            |<!DOCTYPE HTML>
            |<html lang="en">
            |    <head>
            |        <meta charset="utf-8">
            |        <style type="text/css">
            |            :root {
            |                color-scheme: light dark;
            |            }
            |        </style>
            |        <title>Error response</title>
            |    </head>
            |    <body>
            |        <h1>Error response</h1>
            |        <p>Error code: %(code)d</p>
            |        <p>Message: %(message)s.</p>
            |        <p>Error code explanation: %(code)s - %(explain)s.</p>
            |    </body>
            |</html>
            |"""
                .trimMargin()
    }
}
