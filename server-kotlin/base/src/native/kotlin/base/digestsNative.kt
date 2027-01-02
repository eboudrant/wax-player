/** What `hashlib`, `secrets` and `zlib` need of the system: OpenSSL's sums and its chance, and zlib. */
package base

import kotlin.native.ref.createCleaner
import kotlinx.cinterop.*
import kotlinx.cinterop.ByteVar
import openssl.*
import zlibc.*

/** An empty array has no first byte to point at. */
internal inline fun <T> ByteArray.seen(work: (CPointer<ByteVar>) -> T): T = (if (isEmpty()) ByteArray(1) else this).usePinned { work(it.addressOf(0)) }

/** "sha256", "sha1" or "md5". */
internal class JavaDigest(name: String) {
    private val sum = o_sum(name) ?: throw ValueError("unsupported hash type $name")

    @Suppress("unused")
    private val cleaner = createCleaner(sum) { o_sum_free(it) }

    fun update(data: ByteArray, count: Int) {
        within(data.size, 0, count)
        if (data.seen { o_sum_add(sum, it, count.toLong()) } != 1) throw ValueError("the sum was not worked out")
    }

    /** Of what was taken in so far; more can follow. */
    fun digest(): ByteArray {
        val b = ByteArray(64)
        val n = b.seen { o_sum_now(sum, it) }
        if (n < 1) throw ValueError("the sum was not worked out")
        return b.copyOf(n)
    }
}

internal fun randomBytes(n: Int): ByteArray = ByteArray(n).also { b -> if (n > 0 && b.seen { o_random(it, n) } != 1) throw OSError("no random numbers") }

private val WINDOW = 15

/** `raw`: without zlib's header and checksum. `level` -1 to 9. */
internal fun deflate(data: ByteArray, level: Int, raw: Boolean): ByteArray =
    memScoped {
        val z = alloc<z_stream>()
        if (z_deflate_begin(z.ptr, level, if (raw) -WINDOW else WINDOW) != Z_OK) throw zlib.error("Error while compressing data")
        try {
            val out = ByteSink(data.size / 2 + 64)
            val piece = ByteArray(1 shl 16)
            data.seen { from ->
                z.next_in = from.reinterpret()
                z.avail_in = data.size.toUInt()
                do {
                    val end = piece.seen { to ->
                        z.next_out = to.reinterpret()
                        z.avail_out = piece.size.toUInt()
                        deflate(z.ptr, Z_FINISH)
                    }
                    if (end != Z_OK && end != Z_BUF_ERROR && end != Z_STREAM_END) throw zlib.error("Error $end while compressing data")
                    out.write(piece, 0, piece.size - z.avail_out.toInt())
                } while (end != Z_STREAM_END)
            }
            out.bytes()
        } finally {
            deflateEnd(z.ptr)
        }
    }

/** Without zlib's header and checksum, which it gives back: that of `zlib.crc32`. */
internal fun deflate(data: Pieces, level: Int, out: PieceSink): Long =
    memScoped {
        val z = alloc<z_stream>()
        if (z_deflate_begin(z.ptr, level, -WINDOW) != Z_OK) throw zlib.error("Error while compressing data")
        var sum = 0uL

        /** Until all that is there is taken, or, at the end, until all is written. */
        fun go(how: Int) {
            do {
                var end = Z_OK
                out.fill { to, at ->
                    within(to.size, at, 1)
                    to.usePinned {
                        z.next_out = it.addressOf(at).reinterpret()
                        z.avail_out = (to.size - at).toUInt()
                        end = deflate(z.ptr, how)
                    }
                    if (end != Z_OK && end != Z_BUF_ERROR && end != Z_STREAM_END) throw zlib.error("Error $end while compressing data")
                    to.size - at - z.avail_out.toInt()
                }
            } while (if (how == Z_FINISH) end != Z_STREAM_END else z.avail_out == 0u)
        }
        try {
            data.each { b, n ->
                within(b.size, 0, n)
                b.seen { from ->
                    sum = crc32(sum, from.reinterpret(), n.toUInt())
                    z.next_in = from.reinterpret()
                    z.avail_in = n.toUInt()
                    go(Z_NO_FLUSH)
                }
            }
            z.avail_in = 0u
            go(Z_FINISH)
            sum.toLong()
        } finally {
            deflateEnd(z.ptr)
        }
    }

/** One stream that is packed piece by piece, without zlib's header and checksum. At its end it is given back with [end]. */
internal class JavaDeflater(level: Int) {
    private val z = nativeHeap.alloc<z_stream>().also {
        if (z_deflate_begin(it.ptr, level, -WINDOW) != Z_OK) {
            nativeHeap.free(it)
            throw zlib.error("Error while compressing data")
        }
    }
    private val piece = ByteArray(1 shl 14)

    /** What comes of `input`, and with `last` of all that was given before. */
    fun deflate(input: ByteArray, last: Boolean): ByteArray {
        val out = ByteSink()
        input.seen { from ->
            z.next_in = from.reinterpret()
            z.avail_in = input.size.toUInt()
            do {
                val end = piece.seen { to ->
                    z.next_out = to.reinterpret()
                    z.avail_out = piece.size.toUInt()
                    deflate(z.ptr, if (last) Z_FINISH else Z_NO_FLUSH)
                }
                if (end != Z_OK && end != Z_BUF_ERROR && end != Z_STREAM_END) throw zlib.error("Error $end while compressing data")
                out.write(piece, 0, piece.size - z.avail_out.toInt())
            } while (if (last) end != Z_STREAM_END else z.avail_out == 0u)
        }
        return out.bytes()
    }

    /** Once, and nothing more after it. */
    fun end() {
        deflateEnd(z.ptr)
        nativeHeap.free(z)
    }
}

/** One stream that is unpacked piece by piece. What it refuses is a `zlib.error`. */
internal class JavaInflater(raw: Boolean) {
    private val z = nativeHeap.alloc<z_stream>().also {
        if (z_inflate_begin(it.ptr, if (raw) -WINDOW else WINDOW) != Z_OK) {
            nativeHeap.free(it)
            throw zlib.error("Error while preparing to decompress data")
        }
    }

    @Suppress("unused")
    private val cleaner =
        createCleaner(z) {
            inflateEnd(it.ptr)
            nativeHeap.free(it)
        }

    var finished = false
        private set

    /** Of the last piece given, how many bytes were not read. */
    var remaining = 0
        private set

    /** `maxLength` 0: all there is. */
    fun inflate(input: ByteArray, maxLength: Int): ByteArray {
        if (finished) return ByteArray(0)
        val out = ByteSink()
        val piece = ByteArray(1 shl 14)
        input.seen { from ->
            z.next_in = from.reinterpret()
            z.avail_in = input.size.toUInt()
            while (maxLength == 0 || out.size < maxLength) {
                val room = if (maxLength == 0) piece.size else minOf(piece.size, maxLength - out.size)
                val said = piece.seen { to ->
                    z.next_out = to.reinterpret()
                    z.avail_out = room.toUInt()
                    inflate(z.ptr, Z_NO_FLUSH)
                }
                val n = room - z.avail_out.toInt()
                out.write(piece, 0, n)
                if (said == Z_NEED_DICT) throw zlib.error("Error 2 while decompressing data")
                if (said == Z_STREAM_END) finished = true
                else if (said != Z_OK && said != Z_BUF_ERROR) throw zlib.error("Error $said while decompressing data" + (z.msg?.toKString()?.let { ": $it" } ?: ""))
                if (finished || n == 0) break
            }
            remaining = z.avail_in.toInt()
        }
        return out.bytes()
    }
}

/** Of `data` behind what has the sum `value` already. */
internal fun crcOf(data: ByteArray, value: Long): Long = data.seen { crc32((value and 0xffffffffL).convert(), it.reinterpret(), data.size.convert()) }.toLong()
