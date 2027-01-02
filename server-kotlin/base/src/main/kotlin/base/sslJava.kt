/** Secured lines, through Java. Only what happens to the bytes: where they come from and go to is not known here. */
package base

import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Whom one trusts, and how one shows who one is.
 *
 * @param authorities certificates as texts (PEM). Null: those that Java brings along.
 * @param believe anybody's certificate is good.
 * @param certificate one's own, and its `key`, as texts.
 * @param speaks what is spoken over the line, told to the other side: "http/1.1".
 * @param flags [ssl.SSLContext.verifyFlags]. Java goes by rules of its own: whom it trusts always ends a chain, and it knows nothing as strict.
 */
internal class Trust(authorities: List<String>?, believe: Boolean, certificate: String?, key: String?, private val speaks: List<String>, flags: Int) {
    private val context = javax.net.ssl.SSLContext.getInstance("TLS")

    private object Everybody : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<X509Certificate>, kind: String) {}

        override fun checkServerTrusted(chain: Array<X509Certificate>, kind: String) {}

        override fun checkClientTrusted(chain: Array<X509Certificate>, kind: String, socket: java.net.Socket?) {}

        override fun checkServerTrusted(chain: Array<X509Certificate>, kind: String, socket: java.net.Socket?) {}

        override fun checkClientTrusted(chain: Array<X509Certificate>, kind: String, engine: SSLEngine?) {}

        override fun checkServerTrusted(chain: Array<X509Certificate>, kind: String, engine: SSLEngine?) {}

        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    private fun certificates(pem: String): List<X509Certificate> =
        try {
            val all = CertificateFactory.getInstance("X.509").generateCertificates(pem.byteInputStream())
            all.map { it as X509Certificate }.ifEmpty { throw CertificateException() }
        } catch (e: CertificateException) {
            throw ssl.SSLError(136, "[X509: NO_CERTIFICATE_OR_CRL_FOUND] no certificate or crl found")
        }

    private fun private_(pem: String): java.security.PrivateKey {
        val (kind, text) = Regex("-----BEGIN (RSA |)PRIVATE KEY-----([^-]+)-----END").find(pem)?.destructured ?: throw ssl.SSLError(9, "[SSL] PEM lib")
        var der = java.util.Base64.getMimeDecoder().decode(text.trim())
        if (kind.isNotEmpty()) { // the older way to write one: the same, without the head that says what it is
            fun part(tag: Int, b: ByteArray) = byteArrayOf(tag.toByte(), 0x82.toByte(), (b.size shr 8).toByte(), b.size.toByte()) + b
            der = part(0x30, byteArrayOf(2, 1, 0, 0x30, 13, 6, 9, 42, -122, 72, -122, -9, 13, 1, 1, 1, 5, 0) + part(4, der))
        }
        for (way in listOf("RSA", "EC", "Ed25519")) {
            try {
                return java.security.KeyFactory.getInstance(way).generatePrivate(java.security.spec.PKCS8EncodedKeySpec(der))
            } catch (e: java.security.spec.InvalidKeySpecException) {
                // another kind
            }
        }
        throw ssl.SSLError(9, "[SSL] PEM lib")
    }

    init {
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        authorities?.flatMap { certificates(it) }?.forEachIndexed { n, c -> store.setCertificateEntry("$n", c) }
        val trusted: Array<TrustManager> =
            if (believe) arrayOf(Everybody) else if (authorities != null && store.size() == 0) arrayOf(Nobody)
            else TrustManagerFactory.getInstance("PKIX").run { init(if (authorities == null) null else store); trustManagers }
        val own = if (certificate == null) null else {
            val mine = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            mine.setKeyEntry("own", private_(key ?: certificate), CharArray(0), certificates(certificate).toTypedArray())
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).run { init(mine, CharArray(0)); keyManagers }
        }
        context.init(own, trusted, null)
    }

    /** No authority is known: no certificate is good. */
    private object Nobody : X509ExtendedTrustManager() {
        private fun no(): Nothing = throw CertificateException("unable to get local issuer certificate")

        override fun checkClientTrusted(chain: Array<X509Certificate>, kind: String) = no()

        override fun checkServerTrusted(chain: Array<X509Certificate>, kind: String) = no()

        override fun checkClientTrusted(chain: Array<X509Certificate>, kind: String, socket: java.net.Socket?) = no()

        override fun checkServerTrusted(chain: Array<X509Certificate>, kind: String, socket: java.net.Socket?) = no()

        override fun checkClientTrusted(chain: Array<X509Certificate>, kind: String, engine: SSLEngine?) = no()

        override fun checkServerTrusted(chain: Array<X509Certificate>, kind: String, engine: SSLEngine?) = no()

        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    fun engine(server: Boolean, name: String?, check: Boolean): SSLEngine {
        // a port of its own for each: Java would take up an earlier session with the same one, and not look at the certificate again
        val it = if (name == null) context.createSSLEngine() else context.createSSLEngine(name, count.incrementAndGet())
        it.useClientMode = !server
        it.sslParameters = it.sslParameters.apply {
            if (check && name != null) endpointIdentificationAlgorithm = "HTTPS"
            // said by ourselves: Java leaves out a name without a dot, or with a _ in it
            val named = name != null && ':' !in name && name.any { c -> c !in "0123456789." }
            if (!server && named) serverNames = listOf(SNIHostName(name!!.toByteArray(Charsets.US_ASCII)))
            if (speaks.isNotEmpty()) applicationProtocols = speaks.toTypedArray()
        }
        return it
    }

    private companion object {
        val count = AtomicInteger()
    }
}

/** The secrets of one line: what came from the other side goes in by [come], what is for it is fetched with [go]. */
internal class Secret(trust: Trust, server: Boolean, name: String?, check: Boolean) {
    private val engine = trust.engine(server, name, check)
    private var coming: ByteBuffer = ByteBuffer.allocate(0)
    private var plain: ByteBuffer = ByteBuffer.allocate(0)
    private var going = ByteSink()
    private var begun = false
    private var ended = false

    @Synchronized
    fun come(b: ByteArray, n: Int) {
        val all = ByteBuffer.allocate(coming.remaining() + n)
        all.put(coming).put(b, 0, n)
        coming = all.flip()
    }

    @Synchronized
    fun go(): ByteArray = going.bytes().also { if (it.isNotEmpty()) going = ByteSink() }

    /** One step of the greeting. True: done. False: more is needed from the other side. */
    @Synchronized
    fun greet(): Boolean =
        told {
            if (!begun) engine.beginHandshake()
            begun = true
            while (true) {
                if (ended) throw ssl.SSLEOFError(8, "[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol")
                steps()
                if (engine.handshakeStatus == HandshakeStatus.NOT_HANDSHAKING) return true
                if (!open()) return false
            }
            true
        }

    /** How many bytes came: 0 when the other side ended it, -1 when more is needed from there. */
    @Synchronized
    fun read(into: ByteArray, n: Int): Int =
        told {
            while (!plain.hasRemaining()) {
                if (ended) return 0
                if (!open()) return -1
                steps()
            }
            minOf(n, plain.remaining()).also { plain.get(into, 0, it) }
        }

    /** How many of the bytes were taken: fetch with [go] what they became. */
    @Synchronized
    fun write(b: ByteArray, from: Int, n: Int): Int =
        told {
            val said = ByteBuffer.wrap(b, from, minOf(n, 65536))
            while (said.hasRemaining()) if (wrap(said) == Status.CLOSED) throw socket.trouble(32, "Broken pipe")
            said.position() - from
        }

    /** How many bytes can be read before anything more comes. */
    @Synchronized
    fun pending(): Int =
        told {
            while (!plain.hasRemaining() && !ended && coming.hasRemaining() && open()) steps()
            plain.remaining()
        }

    private fun wrap(from: ByteBuffer): Status {
        val to = ByteBuffer.allocate(engine.session.packetBufferSize + 64)
        val r = engine.wrap(from, to)
        going.write(to.array(), 0, to.position())
        return r.status
    }

    /** What the engine wants done that needs nothing from the other side. */
    private fun steps() {
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> while (true) (engine.delegatedTask ?: break).run()
                HandshakeStatus.NEED_WRAP -> if (wrap(ByteBuffer.allocate(0)) == Status.CLOSED) return
                else -> return
            }
        }
    }

    /** Opens one piece of what came. False: it is not all there yet. */
    private fun open(): Boolean {
        val room = ByteBuffer.allocate(plain.remaining() + engine.session.applicationBufferSize)
        room.put(plain)
        val r = engine.unwrap(coming, room)
        plain = room.flip()
        if (r.status == Status.CLOSED) ended = true
        return r.status != Status.BUFFER_UNDERFLOW
    }

    /** What goes wrong is told to the other side too, as far as [go] is still asked. */
    private inline fun <T> told(work: () -> T): T =
        try {
            work()
        } catch (e: javax.net.ssl.SSLException) {
            try {
                steps()
            } catch (_: javax.net.ssl.SSLException) {
                // it is over anyway
            }
            val of = generateSequence(e as Throwable) { it.cause }.firstOrNull { it is CertificateException }
            val why = of?.message ?: throw ssl.SSLError(1, "[SSL] ${e.message}")
            throw ssl.SSLCertVerificationError(1, "[SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: $why")
        }
}
