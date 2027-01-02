/** What `hashlib`, `secrets` and `zlib` need of the system, through Java. */
package base

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** "sha256", "sha1" or "md5". */
internal class JavaDigest(name: String) {
    private val d = MessageDigest.getInstance(mapOf("sha256" to "SHA-256", "sha1" to "SHA-1", "md5" to "MD5").getValue(name))

    fun update(data: ByteArray, count: Int) = d.update(data, 0, count)

    /** Of what was taken in so far; more can follow. */
    fun digest(): ByteArray = (d.clone() as MessageDigest).digest()
}

private val secure = SecureRandom()

internal fun randomBytes(n: Int): ByteArray = ByteArray(n).also { secure.nextBytes(it) }

/** `raw`: without zlib's header and checksum. `level` -1 to 9. */
internal fun deflate(data: ByteArray, level: Int, raw: Boolean): ByteArray {
    val d = Deflater(level, raw)
    try {
        d.setInput(data)
        d.finish()
        val out = java.io.ByteArrayOutputStream(data.size / 2 + 64)
        val piece = ByteArray(1 shl 14)
        while (!d.finished()) out.write(piece, 0, d.deflate(piece))
        return out.toByteArray()
    } finally {
        d.end()
    }
}

/** Without zlib's header and checksum, which it gives back: that of `zlib.crc32`. */
internal fun deflate(data: Pieces, level: Int, out: PieceSink): Long {
    val d = Deflater(level, true)
    val sum = java.util.zip.CRC32()
    try {
        data.each { b, n ->
            sum.update(b, 0, n)
            d.setInput(b, 0, n)
            while (!d.needsInput()) out.fill { to, at -> d.deflate(to, at, to.size - at) }
        }
        d.finish()
        while (!d.finished()) out.fill { to, at -> d.deflate(to, at, to.size - at) }
        return sum.value
    } finally {
        d.end()
    }
}

/** One stream that is packed piece by piece, without zlib's header and checksum. At its end it is given back with [end]. */
internal class JavaDeflater(level: Int) {
    private val z = Deflater(level, true)
    private val piece = ByteArray(1 shl 14)

    /** What comes of `input`, and with `last` of all that was given before. */
    fun deflate(input: ByteArray, last: Boolean): ByteArray {
        z.setInput(input)
        if (last) z.finish()
        val out = java.io.ByteArrayOutputStream()
        while (if (last) !z.finished() else !z.needsInput()) out.write(piece, 0, z.deflate(piece))
        return out.toByteArray()
    }

    fun end() = z.end()
}

/** One stream that is unpacked piece by piece. What it refuses is a `zlib.error`. */
internal class JavaInflater(raw: Boolean) {
    private val z = Inflater(raw)

    var finished = false
        private set

    /** Of the last piece given, how many bytes were not read. */
    var remaining = 0
        private set

    /** `maxLength` 0: all there is. */
    fun inflate(input: ByteArray, maxLength: Int): ByteArray {
        if (finished) return ByteArray(0)
        z.setInput(input)
        val out = java.io.ByteArrayOutputStream()
        val piece = ByteArray(1 shl 14)
        try {
            while (maxLength == 0 || out.size() < maxLength) {
                val n = z.inflate(piece, 0, if (maxLength == 0) piece.size else minOf(piece.size, maxLength - out.size()))
                if (n == 0) break
                out.write(piece, 0, n)
            }
        } catch (e: DataFormatException) {
            throw zlib.error("Error -3 while decompressing data: ${e.message}")
        }
        if (z.needsDictionary()) throw zlib.error("Error 2 while decompressing data")
        remaining = z.remaining
        finished = z.finished()
        if (finished) z.end()
        return out.toByteArray()
    }
}

private val TABLE = IntArray(256) { n -> var c = n; repeat(8) { c = (c ushr 1) xor (0xedb88320.toInt() and -(c and 1)) }; c }

/** Of `data` behind what has the sum `value` already. */
internal fun crcOf(data: ByteArray, value: Long): Long {
    if (value == 0L) return java.util.zip.CRC32().apply { update(data) }.value
    var c = value.toInt().inv()
    for (b in data) c = TABLE[(c xor b.toInt()) and 255] xor (c ushr 8)
    return c.inv().toLong() and 0xffffffffL
}
