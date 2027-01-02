/** Python's `ssl`, what is used of it. The secrets are in `sslJava.kt`, which sees bytes only; the waiting is here. */
package base

object ssl {
    val CERT_NONE = 0
    val CERT_OPTIONAL = 1
    val CERT_REQUIRED = 2
    val PROTOCOL_TLS = 2
    val PROTOCOL_TLS_CLIENT = 16
    val PROTOCOL_TLS_SERVER = 17

    /** Certificates must be written wholly as the standard (RFC 5280) has them. */
    val VERIFY_X509_STRICT = 0x20
    val VERIFY_X509_TRUSTED_FIRST = 0x8000

    /** One that is trusted ends the chain, also when it is not its own authority. */
    val VERIFY_X509_PARTIAL_CHAIN = 0x80000

    open class SSLError(errno: Int? = null, strerror: String? = null) : OSError(errno, strerror) {
        override val message: String? get() = strerror
    }

    /** No ValueError beside it, as it is in Python: Java allows one parent. */
    open class SSLCertVerificationError(errno: Int? = 1, strerror: String? = null) : SSLError(errno, strerror)

    class SSLEOFError(errno: Int? = 8, strerror: String? = null) : SSLError(errno, strerror)

    class SSLWantReadError(errno: Int? = 2, strerror: String? = "The operation did not complete (read)") : SSLError(errno, strerror)

    class SSLWantWriteError(errno: Int? = 3, strerror: String? = "The operation did not complete (write)") : SSLError(errno, strerror)

    /** A program without secured lines has none of this: here they are always there. */
    class SSLContext(val protocol: Int = PROTOCOL_TLS) {
        var checkHostname: Boolean = protocol == PROTOCOL_TLS_CLIENT
            set(x) {
                if (x && verifyMode == CERT_NONE) verifyMode = CERT_REQUIRED
                field = x
            }
        var verifyMode: Int = if (protocol == PROTOCOL_TLS_CLIENT) CERT_REQUIRED else CERT_NONE
            set(x) {
                if (x == CERT_NONE && checkHostname) throw ValueError("Cannot set verify_mode to CERT_NONE when check_hostname is enabled.")
                field = x
                made = null
            }

        /** How a certificate is looked at, the numbers of OpenSSL. Java has no [VERIFY_X509_STRICT]. */
        var verifyFlags: Int = VERIFY_X509_TRUSTED_FIRST
            set(x) {
                field = x
                made = null
            }

        /** What [wrapSocket] gives: a class of one's own, `context.sslsocketClass = ::Mine`. */
        var sslsocketClass: () -> SSLSocket = { object : SSLSocket() {} }

        private var authorities: MutableList<String>? = mutableListOf()
        private var own: Pair<String, String?>? = null
        private var protocols = listOf<String>()
        private var made: Trust? = null
        internal val trust: Trust get() = made ?: Trust(authorities, verifyMode == CERT_NONE, own?.first, own?.second, protocols, verifyFlags).also { made = it }

        private fun text(file: Any): String = open(file, "rb").let { f ->
            try {
                f.read().decode("latin-1")
            } finally {
                f.close()
            }
        }

        fun loadDefaultCerts() {
            authorities = null
            made = null
        }

        fun loadVerifyLocations(cafile: Any) {
            authorities = (authorities ?: mutableListOf()).apply { add(text(cafile)) }
            made = null
            trust // a file that is none is told now
        }

        fun loadCertChain(certfile: Any, keyfile: Any? = null) {
            own = text(certfile) to keyfile?.let { text(it) }
            made = null
            trust
        }

        fun setAlpnProtocols(alpnProtocols: List<String>) {
            protocols = alpnProtocols
            made = null
        }

        /** Takes the line of `sock`, which is empty then. */
        fun wrapSocket(
            sock: socket.socket, serverSide: Boolean = false, doHandshakeOnConnect: Boolean = true, suppressRaggedEofs: Boolean = true,
            serverHostname: String? = null,
        ): SSLSocket {
            if (serverSide && serverHostname != null) throw ValueError("server_hostname can only be specified in client mode")
            if (checkHostname && serverHostname == null && !serverSide) throw ValueError("check_hostname requires server_hostname")
            if (serverHostname != null && (serverHostname.isEmpty() || serverHostname[0] == '.'))
                throw ValueError("server_hostname cannot be an empty string or start with a leading dot.")
            return sslsocketClass().also { it.begin(this, sock, serverSide, doHandshakeOnConnect, suppressRaggedEofs, serverHostname) }
        }
    }

    /** One that asks for a certificate: of the authorities in `cafile`, or of those that everybody trusts. As strict as Python since 3.13. */
    fun createDefaultContext(cafile: Any? = null): SSLContext =
        SSLContext(PROTOCOL_TLS_CLIENT).apply {
            verifyFlags = verifyFlags or VERIFY_X509_PARTIAL_CHAIN or VERIFY_X509_STRICT
            if (cafile != null) loadVerifyLocations(cafile) else loadDefaultCerts()
        }

    /** A subclass has nothing in its head: [SSLContext.wrapSocket] makes it, and gives it its line. */
    open class SSLSocket protected constructor() : socket.socket(fileno = socket.LATER) {
        private lateinit var _context: SSLContext
        val context: SSLContext get() = _context
        var serverSide = false
            private set
        var serverHostname: String? = null
            private set
        private var greetsAtOnce = true
        private var ragged = true
        private var secret: Secret? = null
        private var greeted = false
        private var over = false

        /** One that reads and one that writes may both have something to send. */
        private val out = threading.RLock()
        private var rest = ByteArray(0)

        internal fun begin(context: SSLContext, from: socket.socket, serverSide: Boolean, greet: Boolean, ragged: Boolean, name: String?) {
            _context = context
            this.serverSide = serverSide
            serverHostname = name?.let { idna(it).decode("ascii") }
            greetsAtOnce = greet
            this.ragged = ragged
            val wait = from.gettimeout()
            take(from.detach())
            settimeout(wait)
            if (!line.isConnected) return
            try {
                secret = Secret(context.trust, serverSide, serverHostname, context.checkHostname && !serverSide)
                if (greet) {
                    if (wait == 0.0) throw ValueError("do_handshake_on_connect should not be specified for non-blocking sockets")
                    doHandshake()
                }
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

        private fun secret(): Secret = secret ?: throw socket.notConnected()

        override fun connect(address: Pair<String, Int>) {
            super.connect(address)
            secret = Secret(context.trust, false, serverHostname, context.checkHostname)
            if (greetsAtOnce) doHandshake()
        }

        override fun sendall(first: ByteArray, data: ByteArray) {
            sendall(first)
            sendall(data)
        }

        override fun accept(): Pair<socket.socket, Pair<String, Int>> =
            super.accept().let { (s, from) -> context.wrapSocket(s, serverSide = true, greetsAtOnce, ragged) to from }

        fun doHandshake() {
            val end = ends(gettimeout())
            try {
                greet(end)
            } catch (e: TimeoutError) {
                throw TimeoutError("_ssl.c: The handshake operation timed out")
            }
        }

        private fun greet(end: Long?) {
            val b = ByteArray(16709)
            while (true) {
                val done = try {
                    secret().greet()
                } catch (e: OSError) {
                    suppress<OSError> { flush(end) } // the other side hears why
                    throw e
                }
                if (!flush(end)) throw SSLWantWriteError()
                if (done) break
                if (!more(b, end)) throw SSLEOFError(8, "[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol")
            }
            greeted = true
        }

        /** Waits for bytes of the other side. False: nothing comes any more. */
        private fun more(b: ByteArray, end: Long?): Boolean {
            val n = try {
                trying(false, end) { it.read(b, b.size).let { n -> if (n == 0) null else n } }
            } catch (e: BlockingIOError) {
                throw SSLWantReadError()
            }
            if (n > 0) secret().come(b, n)
            return n > 0
        }

        /** Sends what is ready. False: not all of it found room, and nobody waits for it. */
        private fun flush(end: Long?): Boolean =
            out.hold {
                rest += secret().go()
                while (rest.isNotEmpty()) {
                    val n = try {
                        trying(true, end) { it.write(rest, 0, rest.size).let { n -> if (n == 0) null else n } }
                    } catch (e: BlockingIOError) {
                        return false
                    }
                    rest = rest.copyOfRange(n, rest.size)
                }
                true
            }

        override fun recvInto(buffer: ByteArray, nbytes: Int, flags: Int): Int {
            if (flags != 0) throw ValueError("non-zero flags not allowed in calls to recv_into() on ${this::class.simpleName}")
            val end = ends(gettimeout())
            val most = if (nbytes == 0) buffer.size else minOf(nbytes, buffer.size)
            if (most == 0 || over) return 0
            try {
                if (!greeted) greet(end)
                var b: ByteArray? = null
                while (true) {
                    val n = secret().read(buffer, most)
                    if (out.acquire(blocking = false)) { // else who writes takes along what is to be said
                        try {
                            flush(end)
                        } finally {
                            out.release()
                        }
                    }
                    if (n >= 0) return n
                    if (!more(b ?: ByteArray(16709).also { b = it }, end)) {
                        over = true
                        if (ragged) return 0 else throw SSLEOFError(8, "[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol")
                    }
                }
            } catch (e: TimeoutError) {
                throw TimeoutError("The read operation timed out")
            }
        }

        override fun recv(bufsize: Int, flags: Int): ByteArray {
            if (flags != 0) throw ValueError("non-zero flags not allowed in calls to recv() on ${this::class.simpleName}")
            val b = ByteArray(minOf(bufsize, 16384))
            return b.copyOf(recvInto(b, b.size))
        }

        override fun send(data: ByteArray, flags: Int): Int = part(data, 0, ends(gettimeout()))

        private fun part(data: ByteArray, from: Int, end: Long?): Int {
            try {
                if (!greeted) greet(end)
                return out.hold {
                    if (!flush(end)) throw SSLWantWriteError()
                    val n = if (from < data.size) secret().write(data, from, data.size - from) else 0
                    flush(end)
                    n
                }
            } catch (e: TimeoutError) {
                throw TimeoutError("The write operation timed out")
            }
        }

        override fun sendall(data: ByteArray, flags: Int) {
            val end = ends(gettimeout())
            var gone = 0
            while (gone < data.size) gone += part(data, gone, end)
        }

        override fun sendto(data: ByteArray, address: Pair<String, Int>): Int = throw ValueError("sendto not allowed on instances of ${this::class.simpleName}")

        /** How much can be read without asking the line: to be looked at before `select`, which sees the line only. */
        fun pending(): Int = if (greeted) secret().pending() else 0
    }
}
