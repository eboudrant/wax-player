/** Secured lines, through OpenSSL. Only what happens to the bytes: where they come from and go to is not known here. */
package base

import kotlin.native.ref.createCleaner
import kotlinx.cinterop.*
import openssl.*

/** The oldest error OpenSSL has to tell, as Python writes it: "[SSL: WRONG_VERSION_NUMBER] wrong version number". */
private fun wrong(otherwise: String): ssl.SSLError {
    val (reason, library) = ByteArray(256) to ByteArray(256)
    val n = reason.seen { r -> library.seen { l -> o_wrong(r, l, 256) } }
    if (n == 0) return ssl.SSLError(1, otherwise)
    val words = reason.untilZero().decodeToString()
    val from = library.untilZero().decodeToString().removeSuffix(" routines").removePrefix("digital envelope").trim().ifEmpty { "SSL" }
    val name = words.uppercase().replace(Regex("[^A-Z0-9]+"), "_")
    if (name == "UNEXPECTED_EOF_WHILE_READING") return ssl.SSLEOFError(8, "[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol")
    return ssl.SSLError(1, "[$from: $name] $words")
}

/**
 * Whom one trusts, and how one shows who one is.
 *
 * @param authorities certificates as texts (PEM). Null: those that the system trusts.
 * @param believe anybody's certificate is good.
 * @param certificate one's own, and its `key`, as texts.
 * @param speaks what is spoken over the line, told to the other side: "http/1.1".
 * @param flags [ssl.SSLContext.verifyFlags].
 */
internal class Trust(authorities: List<String>?, believe: Boolean, certificate: String?, key: String?, speaks: List<String>, flags: Int) {
    internal val context = o_context(if (believe) 1 else 0, flags) ?: throw wrong("no context")
    private val names = if (speaks.any { it.length !in 1..255 } || speaks.sumOf { it.length + 1 } > 255) throw ValueError("protocol names must be 1 to 255 in length")
        else if (speaks.isEmpty()) null else speaks.map { it.encodeToByteArray() }.fold(ByteArray(0)) { all, x -> all + x.size.toByte() + x }.let { byteArrayOf(it.size.toByte()) + it }.pin()

    @Suppress("unused")
    private val cleaner =
        createCleaner(context to names) { (c, n) ->
            o_context_free(c)
            n?.unpin()
        }

    init {
        if (authorities == null && !believe && o_trust_system(context) != 1) throw wrong("[X509] the system's certificates could not be read")
        for (pem in authorities.orEmpty()) {
            val x = b(pem)
            val n = x.seen { o_trust(context, it, x.size) }
            if (n < 0) throw ssl.SSLError(9, "[X509] PEM lib")
            if (n == 0) throw ssl.SSLError(136, "[X509: NO_CERTIFICATE_OR_CRL_FOUND] no certificate or crl found")
        }
        if (certificate != null) {
            val (mine, secret) = b(certificate) to b(key ?: certificate)
            if (mine.seen { m -> secret.seen { s -> o_own(context, m, mine.size, s, secret.size) } } != 1) throw wrong("").let { ssl.SSLError(9, "[SSL] PEM lib") }
        }
        if (names != null && o_speaks(context, names.addressOf(0)) != 1) throw wrong("[SSL] the protocols' names were not taken")
    }
}

/** The secrets of one line: what came from the other side goes in by [come], what is for it is fetched with [go]. */
internal class Secret(trust: Trust, server: Boolean, private val name: String?, check: Boolean) {
    private val guard = Guard()
    private val line = made(trust, server, check)
    private var ended = false

    /** It holds `trust` too, which must not go before the line does. */
    @Suppress("unused")
    private val cleaner = createCleaner(line to trust) { (l, _) -> o_line_free(l) }

    private fun made(trust: Trust, server: Boolean, check: Boolean): COpaquePointer {
        if (check && name == null) throw ValueError("check_hostname requires server_hostname")
        if (name != null && '\u0000' in name) throw ValueError("embedded null character")
        val address = name != null && '%' !in name && try { ipaddress.ipAddress(name); true } catch (e: ValueError) { false }
        val said = !server && name != null && !address
        return o_line(trust.context, if (server) 1 else 0, name, if (said) 1 else 0, if (!check) 0 else if (address) 2 else 1)
            ?: throw wrong("[SSL] the certificate cannot be checked for ${repr(name)}")
    }

    fun come(b: ByteArray, n: Int) {
        within(b.size, 0, n)
        guard.hold { if (b.seen { o_come(line, it, n) } != n) throw wrong("[SSL] no room for what came") }
    }

    fun go(): ByteArray =
        guard.hold {
            val b = ByteArray(o_waiting(line))
            if (b.isNotEmpty() && b.seen { o_go(line, it, b.size) } != b.size) throw wrong("[SSL] what is to be sent is not whole")
            b
        }

    /** What goes wrong is told to the other side too, as far as [go] is still asked. */
    private fun failed(): ssl.SSLError {
        val why = o_doubt(line)?.toKString()
        val e = wrong("[SSL] the line is broken")
        if (why == null || "CERTIFICATE_VERIFY_FAILED" !in (e.strerror ?: "")) return e
        val said = if (why.startsWith("hostname mismatch", ignoreCase = true)) "Hostname mismatch, certificate is not valid for '$name'."
            else if (why.startsWith("IP address mismatch", ignoreCase = true)) "IP address mismatch, certificate is not valid for '$name'." else why
        return ssl.SSLCertVerificationError(1, "[SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: $said")
    }

    /** One step of the greeting. True: done. False: more is needed from the other side. */
    fun greet(): Boolean =
        guard.hold {
            when (o_greet(line)) {
                -1 -> false
                0 -> throw ssl.SSLEOFError(8, "[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol")
                -2 -> throw failed()
                else -> true
            }
        }

    /** How many bytes came: 0 when the other side ended it, -1 when more is needed from there. */
    fun read(into: ByteArray, n: Int): Int =
        guard.hold {
            within(into.size, 0, n)
            if (ended) return@hold 0
            val got = into.seen { o_read(line, it, n) }
            if (got == -2) throw failed()
            if (got == 0) ended = true
            got
        }

    /** How many of the bytes were taken: fetch with [go] what they became. */
    fun write(b: ByteArray, from: Int, n: Int): Int =
        guard.hold {
            within(b.size, from, n)
            val most = minOf(n, 65536)
            var gone = 0
            while (gone < most) {
                val it = b.usePinned { p -> o_write(line, p.addressOf(from + gone), most - gone) }
                if (it == -2) throw failed()
                if (it == 0) throw socket.trouble(32, "Broken pipe")
                if (it < 0) break
                gone += it
            }
            gone
        }

    /** How many bytes can be read before anything more comes. */
    fun pending(): Int = guard.hold { o_pending(line) }
}
