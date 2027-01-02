/** Bytes in several arrays. */
package base

/**
 * Many bytes that stand in several arrays, so that they never have to be put together: an answer of 50 MB is written, summed up, packed and sent one array after
 * the other. Python has only `bytes` for it. `len`, `hashlib.sha256`, `gzip.compress` and `write` take it as they take bytes.
 *
 * @property parts full up to what `counts` says
 */
class Pieces internal constructor(internal val parts: List<ByteArray>, internal val counts: List<Int>) {
    val size: Int = int(counts.sumOf { it.toLong() })

    init {
        for (i in parts.indices) if (counts[i] !in 0..parts[i].size) throw IndexError("${counts[i]} bytes are not in an array of ${parts[i].size}")
    }

    internal inline fun each(work: (ByteArray, Int) -> Unit) {
        for (i in parts.indices) if (counts[i] > 0) work(parts[i], counts[i])
    }

    /** All of it in one. */
    fun bytes(): ByteArray {
        val out = ByteArray(size)
        var at = 0
        each { b, n ->
            b.copyInto(out, at, 0, n)
            at += n
        }
        return out
    }
}

fun len(x: Pieces): Int = x.size

/**
 * By the one `write` that there is, and no other in [BinaryIO] beside it: a class that stands between (`IO by out`) and has a look at each `write`, as the door has
 * whether somebody is still signed in, would be passed by otherwise.
 */
fun BinaryIO.write(b: Pieces): Int {
    b.each { part, n -> write(if (n == part.size) part else part.copyOf(n)) }
    return b.size
}

/** Arrays that are filled one after the other, small ones first: most answers are small. */
internal open class PieceSink(first: Int = 1024) {
    var data = ByteArray(first)
    var n = 0
    private val parts = ArrayList<ByteArray>()
    private val counts = ArrayList<Int>()

    /** Room for `more` bytes at [n] in [data]. */
    fun room(more: Int) {
        if (data.size - n < more) next(more)
    }

    private fun next(more: Int) {
        if (n > 0) {
            parts.add(data)
            counts.add(n)
        }
        data = ByteArray(maxOf(more, minOf(data.size * 4, PIECE)))
        n = 0
    }

    fun write(b: ByteArray, from: Int = 0, count: Int = b.size - from) {
        var at = from
        while (at < from + count) {
            room(1)
            val some = minOf(from + count - at, data.size - n)
            b.copyInto(data, n, at, at + some)
            n += some
            at += some
        }
    }

    /** Lets `work` fill what is left of the array: it gives how many bytes it wrote. */
    inline fun fill(work: (ByteArray, Int) -> Int) {
        room(1)
        n += work(data, n)
    }

    fun pieces(): Pieces = Pieces(parts + listOf(data), counts + listOf(n))

    companion object {
        private const val PIECE = 65536
    }
}
