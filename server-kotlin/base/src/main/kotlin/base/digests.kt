/** Python's `hashlib`, `hmac`, `secrets`, `base64`, `binascii`, `uuid`, `random`, `zlib`, `gzip`, `zipfile`, `struct`, `array`, `wave`, `math` and `statistics`. */
package base

import kotlin.math.PI

private fun hexOf(b: ByteArray): String = buildString(b.size * 2) { for (x in b) append("0123456789abcdef"[(x.toInt() shr 4) and 15]).append("0123456789abcdef"[x.toInt() and 15]) }

// ── hashlib ──

object hashlib {
    abstract class Hash {
        abstract val name: String
        abstract val digestSize: Int
        abstract val blockSize: Int

        abstract fun update(data: ByteArray)

        open fun update(data: Pieces) = data.each { b, n -> update(if (n == b.size) b else b.copyOf(n)) }

        /** What was taken in so far: more can follow. */
        abstract fun digest(): ByteArray

        fun hexdigest(): String = hexOf(digest())
    }

    private class Native(override val name: String, override val digestSize: Int, private val sum: JavaDigest) : Hash() {
        override val blockSize = 64

        override fun update(data: ByteArray) = sum.update(data, data.size)

        override fun update(data: Pieces) = data.each { b, n -> sum.update(b, n) }

        override fun digest(): ByteArray = sum.digest()
    }

    private fun native(name: String, size: Int, data: ByteArray): Hash = Native(name, size, JavaDigest(name)).also { it.update(data) }

    fun sha256(data: ByteArray = ByteArray(0)): Hash = native("sha256", 32, data)

    fun sha256(data: Pieces): Hash = sha256().also { it.update(data) }

    fun sha1(data: ByteArray = ByteArray(0), usedforsecurity: Boolean = true): Hash = native("sha1", 20, data)

    fun md5(data: ByteArray = ByteArray(0), usedforsecurity: Boolean = true): Hash = native("md5", 16, data)

    fun blake2s(data: ByteArray = ByteArray(0), digestSize: Int = 32, key: ByteArray = ByteArray(0)): Hash = Blake2s(digestSize, key).also { it.update(data) }

    /** RFC 7693. */
    private class Blake2s(override val digestSize: Int, key: ByteArray) : Hash() {
        override val name = "blake2s"
        override val blockSize = 64
        private val h = IntArray(8) { IV[it] }
        private val block = ByteArray(64)
        private var held = 0
        private var count = 0L

        init {
            if (digestSize !in 1..32) throw ValueError("digest_size for blake2s must be between 1 and 32 bytes, here it is $digestSize")
            if (key.size > 32) throw ValueError("maximum key length is 32 bytes")
            h[0] = h[0] xor (0x01010000 or (key.size shl 8) or digestSize)
            if (key.isNotEmpty()) {
                key.copyInto(block)
                held = 64
            }
        }

        override fun update(data: ByteArray) {
            for (b in data) {
                if (held == 64) {
                    count += 64
                    compress(h, block, count, false)
                    held = 0
                }
                block[held++] = b
            }
        }

        override fun digest(): ByteArray {
            val last = block.copyOf()
            last.fill(0, held, 64)
            val state = h.copyOf()
            compress(state, last, count + held, true)
            return ByteArray(digestSize) { (state[it / 4] ushr (8 * (it % 4))).toByte() }
        }

        private fun compress(h: IntArray, block: ByteArray, count: Long, last: Boolean) {
            val m = IntArray(16) { i -> (0..3).fold(0) { a, k -> a or ((block[i * 4 + k].toInt() and 255) shl (8 * k)) } }
            val v = IntArray(16) { if (it < 8) h[it] else IV[it - 8] }
            v[12] = v[12] xor count.toInt()
            v[13] = v[13] xor (count ushr 32).toInt()
            if (last) v[14] = v[14].inv()
            fun g(a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
                v[a] = v[a] + v[b] + x
                v[d] = (v[d] xor v[a]).rotateRight(16)
                v[c] = v[c] + v[d]
                v[b] = (v[b] xor v[c]).rotateRight(12)
                v[a] = v[a] + v[b] + y
                v[d] = (v[d] xor v[a]).rotateRight(8)
                v[c] = v[c] + v[d]
                v[b] = (v[b] xor v[c]).rotateRight(7)
            }
            for (round in 0 until 10) {
                val s = SIGMA[round]
                fun w(n: Int) = m[s[n].digitToInt(16)]
                g(0, 4, 8, 12, w(0), w(1))
                g(1, 5, 9, 13, w(2), w(3))
                g(2, 6, 10, 14, w(4), w(5))
                g(3, 7, 11, 15, w(6), w(7))
                g(0, 5, 10, 15, w(8), w(9))
                g(1, 6, 11, 12, w(10), w(11))
                g(2, 7, 8, 13, w(12), w(13))
                g(3, 4, 9, 14, w(14), w(15))
            }
            for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
        }

        private companion object {
            val IV = intArrayOf(0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(), 0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19)
            val SIGMA = listOf("0123456789abcdef", "ea489fd61c02b753", "b8c052fdae367194", "7931dcbe265a40f8", "905724afe1bc683d", "2c6a0b834d75fe19", "c51fed4a0763928b", "db7ec13950f4862a", "6fe9b308c2d714a5", "a2847615fb9e3cd0")
        }
    }

    private fun pbkdf2(password: ByteArray, salt: ByteArray, length: Int): ByteArray {
        val out = ByteSink()
        var n = 1
        while (out.size < length) {
            val turn = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
            out.write(hmac.new(password, salt + turn, { sha256(it) }).digest())
            n++
        }
        return out.bytes().copyOf(length)
    }

    /** RFC 7914, with one round of PBKDF2. */
    fun scrypt(password: ByteArray, salt: ByteArray, n: Int, r: Int, p: Int, maxmem: Long = 0, dklen: Int = 64): ByteArray {
        if (n < 2 || n and (n - 1) != 0) throw ValueError("n must be a power of 2.")
        if (r < 1 || p < 1 || 128L * r * (n + p + 2) > (if (maxmem == 0L) 32L shl 20 else maxmem)) throw ValueError("[digital envelope routines] memory limit exceeded")
        val words = 32 * r
        val b = pbkdf2(password, salt, p * 128 * r)
        val x = IntArray(words)
        val y = IntArray(words)
        val v = Array(n) { IntArray(words) }
        for (i in 0 until p) {
            val from = i * 128 * r
            for (k in 0 until words) x[k] = (0..3).fold(0) { a, q -> a or ((b[from + k * 4 + q].toInt() and 255) shl (8 * q)) }
            for (j in 0 until n) {
                x.copyInto(v[j])
                mix(x, y, r)
            }
            for (j in 0 until n) {
                val other = v[x[(2 * r - 1) * 16] and (n - 1)]
                for (k in 0 until words) x[k] = x[k] xor other[k]
                mix(x, y, r)
            }
            for (k in 0 until words) for (q in 0..3) b[from + k * 4 + q] = (x[k] ushr (8 * q)).toByte()
        }
        return pbkdf2(password, b, dklen)
    }

    private fun mix(b: IntArray, y: IntArray, r: Int) {
        val x = b.copyOfRange((2 * r - 1) * 16, 2 * r * 16)
        val z = IntArray(16)
        for (i in 0 until 2 * r) {
            for (k in 0 until 16) x[k] = x[k] xor b[i * 16 + k]
            x.copyInto(z)
            fun turn(a: Int, c: Int, d: Int, by: Int) {
                z[a] = z[a] xor (z[c] + z[d]).rotateLeft(by)
            }
            repeat(4) {
                turn(4, 0, 12, 7); turn(8, 4, 0, 9); turn(12, 8, 4, 13); turn(0, 12, 8, 18)
                turn(9, 5, 1, 7); turn(13, 9, 5, 9); turn(1, 13, 9, 13); turn(5, 1, 13, 18)
                turn(14, 10, 6, 7); turn(2, 14, 10, 9); turn(6, 2, 14, 13); turn(10, 6, 2, 18)
                turn(3, 15, 11, 7); turn(7, 3, 15, 9); turn(11, 7, 3, 13); turn(15, 11, 7, 18)
                turn(1, 0, 3, 7); turn(2, 1, 0, 9); turn(3, 2, 1, 13); turn(0, 3, 2, 18)
                turn(6, 5, 4, 7); turn(7, 6, 5, 9); turn(4, 7, 6, 13); turn(5, 4, 7, 18)
                turn(11, 10, 9, 7); turn(8, 11, 10, 9); turn(9, 8, 11, 13); turn(10, 9, 8, 18)
                turn(12, 15, 14, 7); turn(13, 12, 15, 9); turn(14, 13, 12, 13); turn(15, 14, 13, 18)
            }
            for (k in 0 until 16) x[k] += z[k]
            // even ones first, then the odd ones
            x.copyInto(y, (i / 2 + (i % 2) * r) * 16)
        }
        y.copyInto(b)
    }
}

// ── hmac ──

object hmac {
    class HMAC(key: ByteArray, private val digestmod: (ByteArray) -> hashlib.Hash) {
        private val inner: hashlib.Hash
        private val outer: ByteArray

        init {
            val size = digestmod(ByteArray(0)).blockSize
            val k = (if (key.size > size) digestmod(key).digest() else key).copyOf(size)
            inner = digestmod(ByteArray(size) { (k[it].toInt() xor 0x36).toByte() })
            outer = ByteArray(size) { (k[it].toInt() xor 0x5c).toByte() }
        }

        fun update(msg: ByteArray) = inner.update(msg)

        fun digest(): ByteArray = digestmod(outer).also { it.update(inner.digest()) }.digest()

        fun hexdigest(): String = hexOf(digest())
    }

    fun new(key: ByteArray, msg: ByteArray? = null, digestmod: (ByteArray) -> hashlib.Hash): HMAC = HMAC(key, digestmod).also { if (msg != null) it.update(msg) }

    /** In a time that does not tell where they differ. */
    fun compareDigest(a: ByteArray, b: ByteArray): Boolean {
        var differs = a.size xor b.size
        for (i in a.indices) differs = differs or (a[i].toInt() xor if (b.isEmpty()) 0 else b[i % b.size].toInt())
        return differs == 0
    }

    fun compareDigest(a: String, b: String): Boolean {
        if (a.any { it > '\u007f' } || b.any { it > '\u007f' }) throw TypeError("comparing strings with non-ASCII characters is not supported")
        return compareDigest(a.encodeToByteArray(), b.encodeToByteArray())
    }
}

// ── secrets ──

object secrets {
    fun tokenBytes(nbytes: Int = 32): ByteArray = randomBytes(nbytes)

    fun tokenHex(nbytes: Int = 32): String = hexOf(tokenBytes(nbytes))

    fun tokenUrlsafe(nbytes: Int = 32): String = base64.urlsafeB64encode(tokenBytes(nbytes)).decodeToString().trimEnd('=')

    fun compareDigest(a: ByteArray, b: ByteArray): Boolean = hmac.compareDigest(a, b)

    fun compareDigest(a: String, b: String): Boolean = hmac.compareDigest(a, b)

    private fun below(n: Long): Long {
        if (n <= 0) throw ValueError("Upper bound must be positive.")
        val bits = 64 - n.countLeadingZeroBits()
        while (true) {
            val r = randomBytes(8).fold(0L) { a, x -> (a shl 8) or (x.toLong() and 255) } ushr (64 - bits)
            if (r < n) return r
        }
    }

    fun randbelow(exclusiveUpperBound: Int): Int = below(exclusiveUpperBound.toLong()).toInt()

    fun randbelow(exclusiveUpperBound: Long): Long = below(exclusiveUpperBound)

    fun <T> choice(seq: List<T>): T = if (seq.isEmpty()) throw IndexError("Cannot choose from an empty sequence") else seq[randbelow(seq.size)]
}

// ── binascii, base64 ──

object binascii {
    class Error(words: String) : ValueError(words)

    private const val HEX = "0123456789abcdef"
    private const val SIXTY_FOUR = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private fun encoded(data: ByteArray): ByteArray {
        val out = ByteArray((data.size + 2) / 3 * 4) { '='.code.toByte() }
        var to = 0
        for (from in data.indices step 3) {
            val n = minOf(3, data.size - from)
            var v = 0
            for (k in 0 until 3) v = (v shl 8) or (if (k < n) data[from + k].toInt() and 255 else 0)
            for (k in 0..n) out[to + k] = SIXTY_FOUR[(v shr (18 - 6 * k)) and 63].code.toByte()
            to += 4
        }
        return out
    }

    fun hexlify(data: ByteArray): ByteArray = hexOf(data).encodeToByteArray()

    fun unhexlify(x: String): ByteArray {
        if (x.length % 2 != 0) throw Error("Odd-length string")
        return ByteArray(x.length / 2) { i ->
            val a = HEX.indexOf(x[2 * i].lowercaseChar())
            val c = HEX.indexOf(x[2 * i + 1].lowercaseChar())
            if (a < 0 || c < 0) throw Error("Non-hexadecimal digit found")
            (a * 16 + c).toByte()
        }
    }

    fun b2aBase64(data: ByteArray, newline: Boolean = true): ByteArray = encoded(data).let { if (newline) it + 10 else it }

    private fun value(c: Int): Int = if (c in 65..90) c - 65 else if (c in 97..122) c - 71 else if (c in 48..57) c + 4 else if (c == 43) 62 else if (c == 47) 63 else -1

    /** CPython's own reading, step for step. */
    fun a2bBase64(data: ByteArray, strictMode: Boolean = false): ByteArray {
        val out = ByteSink(data.size / 4 * 3 + 3)
        var quad = 0
        var left = 0
        var pads = 0
        if (strictMode && data.isNotEmpty() && data[0] == '='.code.toByte()) throw Error("Leading padding not allowed")
        var i = 0
        while (i < data.size) {
            val c = data[i++].toInt() and 255
            if (c == '='.code) {
                pads++
                if (quad >= 2 && quad + pads >= 4) {
                    if (strictMode && i < data.size) throw Error("Excess data after padding")
                    return out.bytes()
                }
                continue
            }
            val v = value(c)
            if (v < 0) {
                if (strictMode) throw Error("Only base64 data is allowed")
                continue
            }
            if (strictMode && pads > 0) throw Error("Discontinuous padding not allowed")
            pads = 0
            when (quad) {
                0 -> { quad = 1; left = v }
                1 -> { quad = 2; out.write((left shl 2) or (v shr 4)); left = v and 15 }
                2 -> { quad = 3; out.write((left shl 4) or (v shr 2)); left = v and 3 }
                else -> { quad = 0; out.write((left shl 6) or v); left = 0 }
            }
        }
        if (quad == 1) throw Error("Invalid base64-encoded string: number of data characters (${out.size / 3 * 4 + 1}) cannot be 1 more than a multiple of 4")
        if (quad != 0) throw Error("Incorrect padding")
        return out.bytes()
    }
}

object base64 {
    fun b64encode(s: ByteArray, altchars: ByteArray? = null): ByteArray {
        val out = binascii.b2aBase64(s, newline = false)
        if (altchars != null) for (i in out.indices) if (out[i] == '+'.code.toByte()) out[i] = altchars[0] else if (out[i] == '/'.code.toByte()) out[i] = altchars[1]
        return out
    }

    private fun ascii(s: String): ByteArray = if (s.all { it < '\u0080' }) s.encodeToByteArray() else throw ValueError("string argument should contain only ASCII characters")

    fun b64decode(s: ByteArray, altchars: ByteArray? = null, validate: Boolean = false): ByteArray {
        var data = s
        if (altchars != null) data = ByteArray(s.size) { if (s[it] == altchars[0]) '+'.code.toByte() else if (s[it] == altchars[1]) '/'.code.toByte() else s[it] }
        return binascii.a2bBase64(data, strictMode = validate)
    }

    fun b64decode(s: String, altchars: ByteArray? = null, validate: Boolean = false): ByteArray = b64decode(ascii(s), altchars, validate)

    private val URL = b("-_")

    fun urlsafeB64encode(s: ByteArray): ByteArray = b64encode(s, URL)

    fun urlsafeB64decode(s: ByteArray): ByteArray = b64decode(s, URL)

    fun urlsafeB64decode(s: String): ByteArray = urlsafeB64decode(ascii(s))
}

// ── uuid ──

object uuid {
    class UUID(val bytes: ByteArray) {
        val hex: String get() = hexOf(bytes)

        override fun toString(): String = hex.let { "${it.substring(0, 8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }

        override fun equals(other: Any?): Boolean = other is UUID && other.bytes.contentEquals(bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    fun uuid4(): UUID {
        val b = secrets.tokenBytes(16)
        b[6] = ((b[6].toInt() and 15) or 64).toByte()
        b[8] = ((b[8].toInt() and 63) or 128).toByte()
        return UUID(b)
    }
}

// ── random ──

object random {
    /** Python's Mersenne Twister: with the same whole number as seed, the same numbers. */
    class Random(x: Long? = null) {
        private val mt = IntArray(624)
        private var at = 624
        private var spare: Double? = null

        init {
            seed(x)
        }

        fun seed(a: Long? = null) {
            val key =
                if (a == null) {
                    randomBytes(2496).let { x -> IntArray(624) { (0..3).fold(0) { a, k -> (a shl 8) or (x[it * 4 + k].toInt() and 255) } } }
                } else {
                    val n = kotlin.math.abs(a)
                    if (n ushr 32 == 0L) intArrayOf(n.toInt()) else intArrayOf(n.toInt(), (n ushr 32).toInt())
                }
            mt[0] = 19650218
            for (i in 1 until 624) mt[i] = 1812433253 * (mt[i - 1] xor (mt[i - 1] ushr 30)) + i
            var i = 1
            var j = 0
            fun step() {
                i++
                if (i >= 624) {
                    mt[0] = mt[623]
                    i = 1
                }
            }
            repeat(maxOf(624, key.size)) {
                mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1664525)) + key[j] + j
                step()
                j = (j + 1) % key.size
            }
            repeat(623) {
                mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1566083941)) - i
                step()
            }
            mt[0] = Int.MIN_VALUE
            at = 624
            spare = null
        }

        private val lock = Guard()

        private fun next(): Int = lock.hold { turn() }

        private fun turn(): Int {
            if (at >= 624) {
                for (k in 0 until 624) {
                    val y = (mt[k] and Int.MIN_VALUE) or (mt[(k + 1) % 624] and Int.MAX_VALUE)
                    mt[k] = mt[(k + 397) % 624] xor (y ushr 1) xor (if (y and 1 == 1) 0x9908b0df.toInt() else 0)
                }
                at = 0
            }
            var y = mt[at++]
            y = y xor (y ushr 11)
            y = y xor ((y shl 7) and 0x9d2c5680.toInt())
            y = y xor ((y shl 15) and 0xefc60000.toInt())
            return y xor (y ushr 18)
        }

        fun random(): Double {
            val a = next() ushr 5
            val b = next() ushr 6
            return (a * 67108864.0 + b) * (1.0 / 9007199254740992.0)
        }

        fun getrandbits(k: Int): Long {
            if (k == 0) return 0
            if (k <= 32) return (next().toLong() and 0xffffffffL) ushr (32 - k)
            val low = next().toLong() and 0xffffffffL
            return ((next().toLong() and 0xffffffffL) ushr (64 - k) shl 32) or low
        }

        private fun below(n: Int): Int {
            val k = 32 - n.countLeadingZeroBits()
            var r = getrandbits(k)
            while (r >= n) r = getrandbits(k)
            return r.toInt()
        }

        fun randrange(start: Int, stop: Int? = null, step: Int = 1): Int {
            if (stop == null) {
                if (start <= 0) throw ValueError("empty range for randrange()")
                return below(start)
            }
            val width = stop - start
            val n = if (step > 0) (width + step - 1) / step else (width + step + 1) / step
            if (step == 0 || n <= 0) throw ValueError("empty range for randrange() ($start, $stop, $step)")
            return start + step * below(n)
        }

        fun randint(a: Int, b: Int): Int = randrange(a, b + 1)

        fun uniform(a: Number, b: Number): Double = a.toDouble() + (b.toDouble() - a.toDouble()) * random()

        fun gauss(mu: Double = 0.0, sigma: Double = 1.0): Double {
            var z = spare
            spare = null
            if (z == null) {
                val turn = random() * (2.0 * PI)
                val far = kotlin.math.sqrt(-2.0 * kotlin.math.ln(1.0 - random()))
                z = kotlin.math.cos(turn) * far
                spare = kotlin.math.sin(turn) * far
            }
            return mu + z * sigma
        }

        fun <T> choice(seq: List<T>): T = if (seq.isEmpty()) throw IndexError("Cannot choose from an empty sequence") else seq[below(seq.size)]

        fun choice(seq: ByteArray): Byte = seq[below(seq.size)]

        fun <T> shuffle(x: MutableList<T>) {
            for (i in x.size - 1 downTo 1) {
                val j = below(i + 1)
                x[i] = x[j].also { x[j] = x[i] }
            }
        }

        fun <T> sample(population: Iterable<T>, k: Int): MutableList<T> {
            val all = population as? List<T> ?: population.toList()
            val n = all.size
            if (k !in 0..n) throw ValueError("Sample larger than population or is negative")
            val out = mutableListOf<T>()
            var setsize = 21
            if (k > 5) setsize += 1 shl (2 * kotlin.math.ceil(kotlin.math.ln(3.0 * k) / kotlin.math.ln(4.0))).toInt()
            if (n <= setsize) {
                val pool = all.toMutableList()
                for (i in 0 until k) {
                    val j = below(n - i)
                    out.add(pool[j])
                    pool[j] = pool[n - i - 1]
                }
            } else {
                val had = HashSet<Int>()
                repeat(k) {
                    var j = below(n)
                    while (!had.add(j)) j = below(n)
                    out.add(all[j])
                }
            }
            return out
        }
    }

    private val own = Random()

    fun seed(a: Long? = null) = own.seed(a)

    fun seed(a: Int) = own.seed(a.toLong())

    fun random(): Double = own.random()

    fun randrange(start: Int, stop: Int? = null, step: Int = 1): Int = own.randrange(start, stop, step)

    fun randint(a: Int, b: Int): Int = own.randint(a, b)

    fun uniform(a: Number, b: Number): Double = own.uniform(a, b)

    fun <T> choice(seq: List<T>): T = own.choice(seq)

    fun <T> shuffle(x: MutableList<T>) = own.shuffle(x)

    fun <T> sample(population: Iterable<T>, k: Int): MutableList<T> = own.sample(population, k)
}

// ── zlib, gzip ──

object zlib {
    class error(words: String) : Exception(words)

    val MAX_WBITS = 15

    fun compress(data: ByteArray, level: Int = -1, wbits: Int = MAX_WBITS): ByteArray {
        if (level !in -1..9) throw error("Bad compression level")
        return if (wbits > 15) gzip.compress(data, if (level < 0) 6 else level) else deflate(data, level, wbits < 0)
    }

    fun decompress(data: ByteArray, wbits: Int = MAX_WBITS): ByteArray {
        val d = decompressobj(wbits)
        val out = d.decompress(data)
        if (!d.eof) throw error("Error -5 while decompressing data: incomplete or truncated stream")
        return out
    }

    fun crc32(data: ByteArray, value: Long = 0): Long = crcOf(data, value)

    fun decompressobj(wbits: Int = MAX_WBITS): Decompress = Decompress(wbits)

    class Decompress internal constructor(wbits: Int) {
        var eof = false
            private set
        var unusedData = ByteArray(0)
            private set
        var unconsumedTail = ByteArray(0)
            private set
        private var gz: Boolean? = if (wbits in 25..31) true else if (wbits >= 40) null else false
        private val raw = wbits < 0
        private var inflater: JavaInflater? = null
        private var head = ByteArray(0)
        private val trailer = ByteSink(8)
        private var deflated = false
        private var check = 0L
        private var size = 0L

        /** The length of a gzip header, or null when more of it has to come. */
        private fun header(b: ByteArray): Int? {
            if (b.size >= 2 && (b[0] != 0x1f.toByte() || b[1] != 0x8b.toByte())) throw error("Error -3 while decompressing data: incorrect header check")
            if (b.size >= 3 && b[2] != 8.toByte()) throw error("Error -3 while decompressing data: unknown compression method")
            if (b.size < 10) return null
            val flags = b[3].toInt() and 255
            if (flags and 0xe0 != 0) throw error("Error -3 while decompressing data: unknown header flags set")
            var at = 10
            if (flags and 4 != 0) {
                if (b.size < at + 2) return null
                at += 2 + (b[at].toInt() and 255) + 256 * (b[at + 1].toInt() and 255)
            }
            for (bit in intArrayOf(8, 16)) {
                if (flags and bit == 0) continue
                while (at < b.size && b[at] != 0.toByte()) at++
                if (at >= b.size) return null
                at++
            }
            if (flags and 2 != 0) at += 2
            return if (at <= b.size) at else null
        }

        fun decompress(data: ByteArray, maxLength: Int = 0): ByteArray {
            if (maxLength < 0) throw ValueError("max_length must be non-negative")
            if (eof) {
                unusedData += data
                return ByteArray(0)
            }
            var input = data
            unconsumedTail = ByteArray(0)
            if (inflater == null) {
                head += data
                if (gz == null) {
                    if (head.size < 2) return ByteArray(0)
                    gz = head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte()
                }
                if (gz == true) {
                    val n = header(head) ?: return ByteArray(0)
                    input = head.copyOfRange(n, head.size)
                } else {
                    input = head
                }
                head = ByteArray(0)
                inflater = JavaInflater(gz == true || raw)
            }
            var out = ByteArray(0)
            if (!deflated) {
                val z = inflater!!
                out = z.inflate(input, maxLength)
                val rest = input.copyOfRange(input.size - z.remaining, input.size)
                if (gz == true) {
                    check = crc32(out, check)
                    size += out.size
                }
                if (!z.finished) {
                    unconsumedTail = rest
                    return out
                }
                deflated = true
                input = rest
            }
            if (gz != true) {
                eof = true
                unusedData = input
                return out
            }
            val need = 8 - trailer.size
            trailer.write(input, 0, minOf(need, input.size))
            if (trailer.size == 8) {
                val t = trailer.bytes()
                fun word(at: Int) = (0..3).fold(0L) { a, k -> a or ((t[at + k].toLong() and 255) shl (8 * k)) }
                if (word(0) != check) throw error("Error -3 while decompressing data: incorrect data check")
                if (word(4) != (size and 0xffffffffL)) throw error("Error -3 while decompressing data: incorrect length check")
                eof = true
                unusedData = input.copyOfRange(minOf(need, input.size), input.size)
            }
            return out
        }
    }
}

object gzip {
    class BadGzipFile(words: String) : OSError(words)

    fun compress(data: ByteArray, compresslevel: Int = 9, mtime: Number = 0): ByteArray {
        val out = ByteSink(data.size / 2 + 64)
        out.write(head(compresslevel, mtime))
        out.write(deflate(data, compresslevel, true))
        out.number(4, zlib.crc32(data))
        out.number(4, data.size.toLong())
        return out.bytes()
    }

    private fun head(compresslevel: Int, mtime: Number): ByteArray {
        val out = ByteSink()
        out.write(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0))
        out.number(4, mtime.toLong())
        out.write(if (compresslevel == 9) 2 else if (compresslevel == 1) 4 else 0)
        out.write(255)
        return out.bytes()
    }

    /** The same of bytes in pieces, into pieces. */
    fun compress(data: Pieces, compresslevel: Int = 9, mtime: Number = 0): Pieces {
        val out = PieceSink(maxOf(1024, minOf(65536, data.size / 4)))
        out.write(head(compresslevel, mtime))
        val sum = deflate(data, compresslevel, out)
        val end = ByteSink()
        end.number(4, sum)
        end.number(4, data.size.toLong())
        out.write(end.bytes())
        return out.pieces()
    }

    /** The bytes of one packed stream, some at a time. */
    fun unpacked(data: Pieces, take: (ByteArray) -> Unit) {
        val d = zlib.decompressobj(31)
        data.each { b, n ->
            for (at in 0 until n step (1 shl 14)) take(d.decompress(b.copyOfRange(at, minOf(n, at + (1 shl 14)))))
        }
        if (!d.eof) throw EOFError("Compressed file ended before the end-of-stream marker was reached")
    }

    /** Packs what is given to it while it comes, so that it is never there whole. Given back at its end, with [finish] or [close]. */
    class Packer(level: Int = 9) {
        private val z = JavaDeflater(level)
        private val out = PieceSink(1 shl 16)
        private var sum = 0L
        private var open = true

        /** How many bytes came so far. */
        var size = 0L
            private set

        init {
            out.write(head(level, 0))
        }

        fun write(data: ByteArray) {
            if (data.isEmpty()) return
            sum = zlib.crc32(data, sum)
            size += data.size
            out.write(z.deflate(data, false))
        }

        fun write(data: Pieces) = data.each { b, n -> write(if (n == b.size) b else b.copyOf(n)) }

        fun finish(): Pieces {
            out.write(z.deflate(ByteArray(0), true))
            val end = ByteSink()
            end.number(4, sum)
            end.number(4, size)
            out.write(end.bytes())
            close()
            return out.pieces()
        }

        fun close() {
            if (open) z.end()
            open = false
        }
    }

    fun decompress(data: ByteArray): ByteArray {
        val out = ByteSink()
        var rest = data
        while (rest.isNotEmpty()) {
            if (rest.size < 2 || rest[0] != 0x1f.toByte() || rest[1] != 0x8b.toByte()) throw BadGzipFile("Not a gzipped file (${repr(rest.copyOf(minOf(2, rest.size)))})")
            val d = zlib.decompressobj(31)
            out.write(d.decompress(rest))
            if (!d.eof) throw EOFError("Compressed file ended before the end-of-stream marker was reached")
            rest = d.unusedData.dropWhile { it == 0.toByte() }.toByteArray()
        }
        return out.bytes()
    }
}

// ── zipfile ──

object zipfile {
    val ZIP_STORED = 0
    val ZIP_DEFLATED = 8

    private const val CP437 =
        "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u00a0"

    class BadZipFile(words: String) : Exception(words)

    class LargeZipFile(words: String) : Exception(words)

    class ZipInfo(var filename: String = "NoName", val dateTime: List<Int> = listOf(1980, 1, 1, 0, 0, 0)) {
        var compressType = ZIP_STORED
        var externalAttr = 0
        var fileSize = 0L
        var compressSize = 0L
        var CRC = 0L
        internal var origFilename = filename
        internal var offset = 0L

        /** Where what stands behind it in the archive begins. */
        internal var end = 0L
        internal var flags = 0

        /** Its header has room for a size of more than four bytes. */
        internal var large = false

        init {
            if (dateTime[0] < 1980) throw ValueError("ZIP does not support timestamps before 1980")
        }

        fun isDir(): Boolean = filename.endsWith("/")
    }

    /** So many bytes of a file are in memory at a time. */
    private const val PIECE = 65536

    /** A file or a place in the archive beyond this is written in the Zip64 form, as Python does it. */
    var ZIP64_LIMIT = 0x7fffffffL

    /** What stands in four bytes, or in two, when the number is in the Zip64 part. */
    private const val ELSEWHERE = 0xffffffffL
    private const val MANY = 0xffffL

    /** No file is that large: a sum with a number beyond it could turn over. */
    private const val LARGEST = 1L shl 60

    /** The list at the end of an archive is in memory as a whole: more bytes are no backup of ours. */
    private const val MOST_LIST = 256L * 1024 * 1024

    /**
     * One that is read (`r`) or written anew (`w`), of any size. What [read] gives is in memory as a whole; all
     * others go from file to file in pieces.
     */
    class ZipFile(file: Any, val mode: String = "r", val compression: Int = ZIP_STORED, val strictTimestamps: Boolean = true) : With<ZipFile> {
        private val path = file.toString()
        private var reader: File? = null
        private val found = mutableListOf<ZipInfo>()
        private var out: File? = null
        private val written = mutableListOf<ZipInfo>()
        private var closed = false

        init {
            if (mode == "w") {
                out = open(path, "wb")
            } else {
                if (mode != "r") throw ValueError("ZipFile requires mode 'r' or 'w'")
                reader = open(path, "rb")
                try {
                    list(reader!!)
                } catch (e: Throwable) {
                    reader!!.close()
                    throw e
                }
            }
        }

        private fun number(b: ByteArray, at: Int, n: Int): Long = (0 until n).fold(0L) { a, k -> a or ((b[at + k].toLong() and 255) shl (8 * k)) }

        /** (the length, the place) of the list as the Zip64 end says them, which stands before the end at `at`; null: there is none. */
        private fun largeEnd(file: File, at: Long): Pair<Long, Long>? {
            if (at < 76) return null
            file.seek(at - 76)
            val b = file.read(76)
            if (b.size < 76 || number(b, 56, 4) != 0x07064b50L) return null
            if (number(b, 60, 4) != 0L || number(b, 72, 4) > 1) throw BadZipFile("zipfiles that span multiple disks are not supported")
            if (number(b, 0, 4) != 0x06064b50L) return null
            return number(b, 40, 8) to number(b, 48, 8)
        }

        /** The numbers of a file that have no room in the list itself, from the Zip64 part behind its name. */
        private fun largeSizes(info: ZipInfo, more: ByteArray) {
            var at = 0
            while (at + 4 <= more.size) {
                val n = number(more, at + 2, 2).toInt()
                if (at + 4 + n > more.size) throw BadZipFile("Corrupt extra field")
                if (number(more, at, 2) == 1L) {
                    var from = at + 4
                    fun next(): Long {
                        if (from + 8 > at + 4 + n) throw BadZipFile("Corrupt zip64 extra field.")
                        return number(more, from, 8).also { from += 8 }.also { if (it !in 0..LARGEST) throw BadZipFile("Corrupt zip64 extra field.") }
                    }
                    if (info.fileSize == ELSEWHERE) info.fileSize = next()
                    if (info.compressSize == ELSEWHERE) info.compressSize = next()
                    if (info.offset == ELSEWHERE) info.offset = next()
                    return
                }
                at += 4 + n
            }
        }

        /** The list at the end of the archive, which may stand behind something else. */
        private fun list(file: File) {
            fun bad(): Nothing = throw BadZipFile("File is not a zip file")
            val size = file.seek(0, 2)
            if (size < 22) bad()
            val from = maxOf(0L, size - 65557)
            file.seek(from)
            val tail = file.read()
            var end = tail.size - 22
            while (end >= 0 && number(tail, end, 4) != 0x06054b50L) end--
            if (end < 0) bad()
            var length = number(tail, end + 12, 4)
            var offset = number(tail, end + 16, 4)
            var start = from + end
            val large = largeEnd(file, start)
            if (large != null) {
                start -= 76
                length = large.first
                offset = large.second
            }
            start -= length
            val before = start - offset
            if (length < 0 || offset !in 0..LARGEST || before < 0 || length > MOST_LIST) throw BadZipFile("Bad offset for central directory")
            file.seek(start)
            val all = file.read(length.toInt())
            var at = 0
            while (at < all.size) {
                if (at + 46 > all.size) throw BadZipFile("Truncated central directory")
                if (number(all, at, 4) != 0x02014b50L) throw BadZipFile("Bad magic number for central directory")
                val flags = number(all, at + 8, 2).toInt()
                val dos = number(all, at + 12, 4).toInt()
                val name = number(all, at + 28, 2).toInt()
                val next = at + 46 + name + number(all, at + 30, 2).toInt() + number(all, at + 32, 2).toInt()
                if (next > all.size) throw BadZipFile("Truncated central directory")
                val raw = all.copyOfRange(at + 46, at + 46 + name)
                val text = nameOf(raw, flags)
                val day = dos ushr 16
                val date = listOf((day shr 9) + 1980, (day shr 5) and 15, day and 31, (dos shr 11) and 31, (dos shr 5) and 63, (dos and 31) * 2)
                val info = ZipInfo(text.substringBefore('\u0000'), date)
                info.origFilename = text
                info.flags = flags
                info.compressType = number(all, at + 10, 2).toInt()
                info.CRC = number(all, at + 16, 4)
                info.compressSize = number(all, at + 20, 4)
                info.fileSize = number(all, at + 24, 4)
                info.externalAttr = number(all, at + 38, 4).toInt()
                info.offset = number(all, at + 42, 4)
                largeSizes(info, all.copyOfRange(at + 46 + name, at + 46 + name + number(all, at + 30, 2).toInt()))
                info.offset += before
                found.add(info)
                at = next
            }
            var behind = start
            for (i in found.sortedBy { it.offset }.asReversed()) {
                i.end = behind
                behind = i.offset
            }
        }

        private fun nameOf(raw: ByteArray, flags: Int): String = if (flags and 0x800 != 0) raw.decodeToString() else cp437(raw)

        private fun cp437(b: ByteArray): String = CharArray(b.size) { (b[it].toInt() and 255).let { c -> if (c < 128) c.toChar() else CP437[c - 128] } }.concatToString()

        private fun reading(): File = reader?.takeIf { !closed } ?: throw ValueError("Attempt to use ZIP archive that was already closed")

        fun infolist(): List<ZipInfo> {
            if (mode == "r") reading()
            return (if (mode == "w") written else found).toList()
        }

        fun namelist(): List<String> = infolist().map { it.filename }

        private fun no(name: String): Nothing = throw KeyError("There is no item named ${repr(name)} in the archive")

        fun getinfo(name: String): ZipInfo = infolist().lastOrNull { it.filename == name } ?: no(name)

        /** One file of the archive, unpacked piece by piece. What its header says is looked at when it is made, what it holds while it is read. */
        private inner class ZipExtFile(private val info: ZipInfo) {
            private val file = reading()
            private var inFile = info.compressSize
            private var left = info.fileSize
            private var sum = 0L
            private val z: JavaInflater?

            /** Of what was read, what is not unpacked yet. */
            private var rest = ByteArray(0)
            private var over = false

            init {
                file.seek(info.offset)
                val head = file.read(30)
                if (head.size < 30) throw BadZipFile("Truncated file header")
                if (number(head, 0, 4) != 0x04034b50L) throw BadZipFile("Bad magic number for file header")
                val name = file.read(number(head, 26, 2).toInt())
                file.seek(number(head, 28, 2), 1)
                if (info.flags and 0x20 != 0) throw NotImplementedError("compressed patched data (flag bit 5)")
                if (info.flags and 0x40 != 0) throw NotImplementedError("strong encryption (flag bit 6)")
                if (nameOf(name, number(head, 6, 2).toInt()) != info.origFilename)
                    throw BadZipFile("File name in directory ${repr(info.origFilename)} and header ${repr(name)} differ.")
                if (file.tell() + info.compressSize > info.end && info.end != info.offset) throw BadZipFile("Overlapped entries: ${repr(info.origFilename)} (possible zip bomb)")
                if (info.flags and 1 != 0) throw RuntimeError("File ${repr(info.filename)} is encrypted, password required for extraction")
                if (info.compressType != ZIP_STORED && info.compressType != ZIP_DEFLATED) throw NotImplementedError("That compression method is not supported")
                z = if (info.compressType == ZIP_DEFLATED) JavaInflater(true) else null
            }

            /** What comes next, [PIECE] bytes at most; none at the end. Behind what the list of the archive says there must be nothing more. */
            private fun next(): ByteArray {
                if (rest.isEmpty() && inFile > 0) {
                    rest = file.read(minOf(inFile, PIECE.toLong()).toInt())
                    if (rest.isEmpty()) throw EOFError()
                    inFile -= rest.size
                }
                val most = minOf(left + 1, PIECE.toLong()).toInt()
                val got = if (z == null) rest else z.inflate(rest, most)
                rest = if (z == null) ByteArray(0) else rest.copyOfRange(rest.size - z.remaining, rest.size)
                over = if (z == null) inFile <= 0 else z.finished || inFile <= 0 && rest.isEmpty() && got.size < most
                if (got.size > left) throw bad()
                left -= got.size
                sum = zlib.crc32(got, sum)
                if (over && sum != info.CRC) throw bad()
                return got
            }

            private fun bad() = BadZipFile("Bad CRC-32 for file ${repr(info.filename)}")

            fun each(take: (ByteArray) -> Unit) {
                while (!over) next().let { if (it.isNotEmpty()) take(it) }
            }
        }

        private fun infoOf(member: Any): ZipInfo = member as? ZipInfo ?: getinfo(member as String)

        fun read(name: Any): ByteArray {
            reading()
            val all = PieceSink()
            ZipExtFile(infoOf(name)).each { all.write(it) }
            return all.pieces().bytes()
        }

        fun testzip(): String? =
            namelist().firstOrNull {
                try {
                    ZipExtFile(getinfo(it)).each {}
                    false
                } catch (e: BadZipFile) {
                    true
                }
            }

        fun extract(member: Any, path: Any? = null): String {
            val info = infoOf(member)
            val safe = info.filename.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")
            if (safe.isEmpty() && !info.isDir()) throw ValueError("Empty filename.")
            val to = os.path.join(path ?: os.getcwd(), safe)
            val above = os.path.dirname(to)
            if (above.isNotEmpty()) os.makedirs(above, existOk = true)
            if (info.isDir()) {
                if (!os.path.isdir(to)) os.mkdir(to)
            } else {
                val source = ZipExtFile(info)
                with_(open(to, "wb")) { target -> source.each { target.write(it) } }
            }
            return to
        }

        fun extractall(path: Any? = null, members: List<String>? = null) {
            for (n in members ?: namelist()) extract(n, path)
        }

        fun write(filename: Any, arcname: String? = null, compressType: Int? = null) {
            val from = filename.toString()
            val st = os.stat(from)
            val t = time.localtime(st.stMtime)
            var date = listOf(t.tmYear, t.tmMon, t.tmMday, t.tmHour, t.tmMin, t.tmSec)
            if (!strictTimestamps && t.tmYear < 1980) date = listOf(1980, 1, 1, 0, 0, 0)
            if (!strictTimestamps && t.tmYear > 2107) date = listOf(2107, 12, 31, 23, 59, 59)
            var name = os.path.normpath(arcname ?: from).trimStart('/')
            val folder = stat.S_ISDIR(st.stMode)
            if (folder) name += "/"
            val info = ZipInfo(name, date)
            info.externalAttr = (st.stMode and 0xffff) shl 16
            info.compressType = if (folder) ZIP_STORED else compressType ?: compression
            if (folder) add(info, 0) { ByteArray(0) } else with_(open(from, "rb")) { f -> add(info, st.stSize) { f.read(PIECE) } }
        }

        fun writestr(zinfoOrArcname: Any, data: ByteArray, compressType: Int? = null) {
            val info =
                zinfoOrArcname as? ZipInfo ?: time.localtime().let { t ->
                    ZipInfo(zinfoOrArcname as String, listOf(t.tmYear, t.tmMon, t.tmMday, t.tmHour, t.tmMin, t.tmSec)).also {
                        it.compressType = compression
                        it.externalAttr = 384 shl 16
                    }
                }
            if (compressType != null) info.compressType = compressType
            var at = 0
            add(info, data.size.toLong()) { data.copyOfRange(at, minOf(at + PIECE, data.size)).also { at += it.size } }
        }

        fun writestr(zinfoOrArcname: Any, data: String, compressType: Int? = null) = writestr(zinfoOrArcname, data.encode(), compressType)

        /** What both the header before a file and the list at the end say of it. */
        private fun ByteSink.common(i: ZipInfo, name: ByteArray, elsewhere: Boolean, large: Boolean = elsewhere) {
            val d = i.dateTime
            number(2, if (large) 45 else 20)
            number(2, if (name.any { it < 0 }) 0x800 else 0)
            number(2, i.compressType.toLong())
            number(2, ((d[3] shl 11) or (d[4] shl 5) or (d[5] / 2)).toLong())
            number(2, (((d[0] - 1980) shl 9) or (d[1] shl 5) or d[2]).toLong())
            number(4, i.CRC)
            number(4, if (elsewhere) ELSEWHERE else i.compressSize)
            number(4, if (elsewhere) ELSEWHERE else i.fileSize)
            number(2, name.size.toLong())
        }

        /** The header before a file, as long whatever it says. */
        private fun header(info: ZipInfo): ByteArray {
            val name = info.filename.encode()
            val head = ByteSink()
            head.number(4, 0x04034b50)
            head.common(info, name, info.large)
            head.number(2, if (info.large) 20 else 0)
            head.write(name)
            if (info.large) {
                head.number(2, 1)
                head.number(2, 16)
                head.number(8, info.fileSize)
                head.number(8, info.compressSize)
            }
            return head.bytes()
        }

        /**
         * What `next` gives, until it gives nothing. How long it is and its sum are known at its end, and written into its header then. When `next` fails, what it
         * gave before is a file of the archive, as in Python. `size`: as much is expected, and the header gets the room for it.
         */
        private fun add(info: ZipInfo, size: Long, next: () -> ByteArray) {
            val to = out?.takeIf { !closed } ?: throw ValueError("write() requires mode 'w'")
            info.fileSize = 0
            info.compressSize = 0
            info.CRC = 0
            info.offset = to.tell()
            info.large = size > ZIP64_LIMIT / 105 * 100  // packed it may be a little more
            to.write(header(info))
            fun put(b: ByteArray) {
                if (b.isNotEmpty()) to.write(b)
                info.compressSize += b.size
            }
            val z = if (info.compressType == ZIP_DEFLATED) JavaDeflater(-1) else null
            try {
                while (true) {
                    val b = next()
                    if (b.isEmpty()) break
                    info.fileSize += b.size
                    info.CRC = zlib.crc32(b, info.CRC)
                    put(z?.deflate(b, false) ?: b)
                    // it grew while it was read
                    if (!info.large && maxOf(info.fileSize, info.compressSize) > ZIP64_LIMIT) throw LargeZipFile("File size too large: it became larger while it was read")
                }
            } finally {
                try {
                    if (z != null) put(z.deflate(ByteArray(0), true))
                } finally {
                    z?.end()
                }
                val end = to.tell()
                to.seek(info.offset)
                to.write(header(info))
                to.seek(end)
                written.add(info)
            }
        }

        fun close() {
            if (closed) return
            closed = true
            reader?.close()
            val to = out ?: return
            val list = ByteSink()
            for (i in written) {
                val name = i.filename.encode()
                list.number(4, 0x02014b50)
                val sizes = maxOf(i.fileSize, i.compressSize) > ZIP64_LIMIT
                val far = i.offset > ZIP64_LIMIT
                val large = sizes || far || i.large
                list.number(2, (if (large) 45L else 20L) or (3L shl 8))
                list.common(i, name, sizes, large)
                val more = (if (sizes) 16 else 0) + (if (far) 8 else 0)
                list.number(2, if (more > 0) more + 4L else 0)
                for (none in 0 until 3) list.number(2, 0)
                list.number(4, i.externalAttr.toLong())
                list.number(4, if (far) ELSEWHERE else i.offset)
                list.write(name)
                if (more > 0) {
                    list.number(2, 1)
                    list.number(2, more.toLong())
                    if (sizes) {
                        list.number(8, i.fileSize)
                        list.number(8, i.compressSize)
                    }
                    if (far) list.number(8, i.offset)
                }
            }
            val start = to.tell()
            val size = list.size.toLong()
            val count = written.size.toLong()
            if (count > MANY || start > ZIP64_LIMIT || size > ZIP64_LIMIT) {
                list.number(4, 0x06064b50)
                list.number(8, 44)
                list.number(2, 45)
                list.number(2, 45)
                list.number(8, 0)  // the numbers of two disks
                list.number(8, count)
                list.number(8, count)
                list.number(8, size)
                list.number(8, start)
                list.number(4, 0x07064b50)
                list.number(4, 0)
                list.number(8, start + size)
                list.number(4, 1)
            }
            list.number(4, 0x06054b50)
            list.number(4, 0)
            list.number(2, minOf(count, MANY))
            list.number(2, minOf(count, MANY))
            list.number(4, minOf(size, ELSEWHERE))
            list.number(4, minOf(start, ELSEWHERE))
            list.number(2, 0)
            try {
                to.write(list.bytes())
            } finally {
                to.close()
            }
        }

        override fun enter() = this

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }
    }
}

// ── struct ──

/** Whole numbers only; all that is unpacked is a Long. */
object struct {
    class error(words: String) : Exception(words)

    private class Item(val code: Char, val size: Int, val count: Int, val pad: Int)

    private fun read(format: String): Pair<Boolean, List<Item>> {
        val mark = format.firstOrNull()?.takeIf { it in "@=<>!" }
        val native = mark == null || mark == '@'
        val little = mark != '>' && mark != '!'
        val items = mutableListOf<Item>()
        var count = -1
        var at = 0
        for (c in format.drop(if (mark == null) 0 else 1)) {
            if (c.isWhitespace()) continue
            if (c.isDigit()) {
                count = maxOf(count, 0) * 10 + (c - '0')
                continue
            }
            val size =
                when (c) {
                    'x', 'c', 'b', 'B', '?', 's' -> 1
                    'h', 'H' -> 2
                    'i', 'I' -> 4
                    'l', 'L' -> if (native) 8 else 4
                    'q', 'Q' -> 8
                    else -> throw error("bad char in struct format")
                }
            val n = if (count < 0) 1 else count
            val pad = if (native && c != 's' && at % size != 0) size - at % size else 0
            items.add(Item(c, size, n, pad))
            at += pad + size * n
            count = -1
        }
        return little to items
    }

    fun calcsize(format: String): Int = read(format).second.sumOf { it.pad + it.size * it.count }

    fun pack(format: String, vararg v: Any): ByteArray {
        val (little, items) = read(format)
        val wants = items.sumOf { if (it.code == 'x') 0 else if (it.code == 's') 1 else it.count }
        if (wants != v.size) throw error("pack expected $wants items for packing (got ${v.size})")
        val out = ByteSink()
        var next = 0
        for (item in items) {
            repeat(item.pad) { out.write(0) }
            if (item.code == 'x') {
                repeat(item.count) { out.write(0) }
            } else if (item.code == 's') {
                val b = v[next++] as? ByteArray ?: throw error("argument for 's' must be a bytes object")
                out.write(b.copyOf(item.count))
            } else {
                repeat(item.count) {
                    val x = v[next++]
                    val n = if (x is Boolean) (if (x) 1L else 0L) else if (x is Int || x is Long || x is Short || x is Byte) (x as Number).toLong() else throw error("required argument is not an integer")
                    val signed = item.code in "bhilq"
                    if (item.size < 8) {
                        val bits = 8 * item.size
                        val low = if (signed) -(1L shl (bits - 1)) else 0L
                        val high = if (signed) (1L shl (bits - 1)) - 1 else (1L shl bits) - 1
                        if (n < low || n > high) throw error("'${item.code}' format requires $low <= number <= $high")
                    } else if (!signed && n < 0) {
                        throw error("argument out of range")
                    }
                    for (k in 0 until item.size) out.write((n shr (8 * if (little) k else item.size - 1 - k)).toInt())
                }
            }
        }
        return out.bytes()
    }

    fun unpack(format: String, buffer: ByteArray): List<Long> {
        val need = calcsize(format)
        if (buffer.size != need) throw error("unpack requires a buffer of $need bytes")
        return take(format, buffer, 0)
    }

    fun unpackFrom(format: String, buffer: ByteArray, offset: Int = 0): List<Long> {
        val need = calcsize(format)
        val at = if (offset < 0) offset + buffer.size else offset
        if (at < 0 || buffer.size - at < need) throw error("unpack_from requires a buffer of at least ${(at.toLong() + need)} bytes for unpacking $need bytes at offset $offset (actual buffer size is ${buffer.size})")
        return take(format, buffer, at)
    }

    private fun take(format: String, buffer: ByteArray, from: Int): List<Long> {
        val (little, items) = read(format)
        val out = mutableListOf<Long>()
        var at = from
        for (item in items) {
            at += item.pad
            if (item.code == 's') throw error("'s' is not unpacked here")
            if (item.code == 'x') {
                at += item.count
                continue
            }
            repeat(item.count) {
                var n = 0L
                for (k in 0 until item.size) n = n or ((buffer[at + k].toLong() and 255) shl (8 * if (little) k else item.size - 1 - k))
                if (item.code in "bhilq" && item.size < 8) n = (n shl (64 - 8 * item.size)) shr (64 - 8 * item.size)
                out.add(n)
                at += item.size
            }
        }
        return out
    }
}

// ── array ──

typealias array = MutableList<Double>

/** `array("d", ...)`, the only kind that is used. */
fun array(typecode: String, initializer: Iterable<Number> = emptyList()): MutableList<Double> =
    if (typecode == "d" || typecode == "f") initializer.mapTo(ArrayList()) { it.toDouble() } else throw ValueError("bad typecode (must be d or f here)")

// ── wave ──

/** PCM sound in a WAV file. */
object wave {
    class Error(words: String) : Exception(words)

    fun open(f: Any, mode: String? = null): Wave = Wave(f.toString(), mode ?: "rb")

    class Wave internal constructor(path: String, mode: String) : With<Wave> {
        private val writing = mode == "w" || mode == "wb"
        private val file = base.open(path, if (writing) "wb" else "rb")
        private var channels = 0
        private var width = 0
        private var rate = 0
        private var dataSize = 0L
        private var started = false
        private var left = 0L

        init {
            if (!writing) {
                try {
                    readHeader()
                } catch (e: Throwable) {
                    file.close()
                    throw e
                }
            }
        }

        private fun number(b: ByteArray, at: Int, n: Int) = (0 until n).fold(0L) { a, k -> a or ((b[at + k].toLong() and 255) shl (8 * k)) }

        private fun readHeader() {
            val top = file.read(12)
            if (top.size < 12) throw EOFError()
            if (top.decodeToString(0, 4) != "RIFF") throw Error("file does not start with RIFF id")
            if (top.decodeToString(8, 12) != "WAVE") throw Error("not a WAVE file")
            while (true) {
                val head = file.read(8)
                if (head.size < 8) break
                val size = number(head, 4, 4)
                val id = head.decodeToString(0, 4)
                val next = file.tell() + size + (size and 1)
                if (id == "fmt ") {
                    val fmt = file.read(16)
                    if (fmt.size < 16) throw EOFError()
                    val kind = number(fmt, 0, 2)
                    if (kind != 1L && kind != 0xfffeL) throw Error("unknown format: $kind")
                    channels = number(fmt, 2, 2).toInt()
                    rate = number(fmt, 4, 4).toInt()
                    width = (number(fmt, 14, 2).toInt() + 7) / 8
                    if (channels == 0) throw Error("bad # of channels")
                    if (width == 0) throw Error("bad sample width")
                } else if (id == "data") {
                    if (width == 0) throw Error("data chunk before fmt chunk")
                    dataSize = size
                    left = size
                    return
                }
                file.seek(next)
            }
            throw Error("fmt chunk and/or data chunk missing")
        }

        fun setnchannels(n: Int) {
            channels = n
        }

        fun setsampwidth(n: Int) {
            width = n
        }

        fun setframerate(n: Int) {
            rate = n
        }

        fun getnchannels(): Int = channels

        fun getsampwidth(): Int = width

        fun getframerate(): Int = rate

        fun getnframes(): Int = int(dataSize / maxOf(1, channels * width))

        fun readframes(nframes: Int): ByteArray {
            val data = file.read(int(minOf(left, nframes.toLong() * channels * width)))
            left -= data.size
            return data
        }

        private fun header(): ByteArray {
            val out = ByteSink(44)
            out.write(b("RIFF"))
            out.number(4, 36 + dataSize)
            out.write(b("WAVEfmt "))
            out.number(4, 16)
            out.number(2, 1)
            out.number(2, channels.toLong())
            out.number(4, rate.toLong())
            out.number(4, rate.toLong() * channels * width)
            out.number(2, channels.toLong() * width)
            out.number(2, width * 8L)
            out.write(b("data"))
            out.number(4, dataSize)
            return out.bytes()
        }

        private fun start() {
            if (started) return
            if (channels == 0) throw Error("# channels not specified")
            if (width == 0) throw Error("sample width not specified")
            if (rate == 0) throw Error("sampling rate not specified")
            file.write(header())
            started = true
        }

        fun writeframes(data: ByteArray) {
            start()
            file.write(data)
            dataSize += data.size
        }

        fun close() {
            if (file.closed) return
            try {
                if (writing) {
                    start()
                    file.seek(0)
                    file.write(header())
                }
            } finally {
                file.close()
            }
        }

        override fun enter() = this

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }
    }
}

// ── math, statistics ──

object math {
    val inf = Double.POSITIVE_INFINITY
    val nan = Double.NaN
    val pi = PI
    val e = kotlin.math.E

    fun isfinite(x: Number): Boolean = x.toDouble().let { !it.isNaN() && !it.isInfinite() }

    fun isinf(x: Number): Boolean = x.toDouble().isInfinite()

    fun isnan(x: Number): Boolean = x.toDouble().isNaN()

    fun ceil(x: Number): Long = long(kotlin.math.ceil(x.toDouble()))

    fun floor(x: Number): Long = long(kotlin.math.floor(x.toDouble()))

    private fun positive(x: Double): Double = if (x <= 0) throw ValueError("expected a positive input") else x

    fun log(x: Number): Double = kotlin.math.ln(positive(x.toDouble()))

    fun log10(x: Number): Double = kotlin.math.log10(positive(x.toDouble()))

    fun sqrt(x: Number): Double = x.toDouble().let { if (it < 0) throw ValueError("expected a nonnegative input, got ${repr(it)}") else kotlin.math.sqrt(it) }

    private fun finite(x: Double): Double = if (x.isInfinite()) throw ValueError("expected a finite input, got ${repr(x)}") else x

    fun sin(x: Number): Double = kotlin.math.sin(finite(x.toDouble()))

    fun cos(x: Number): Double = kotlin.math.cos(finite(x.toDouble()))

    fun exp(x: Number): Double = kotlin.math.exp(x.toDouble()).also { if (it.isInfinite() && !x.toDouble().isInfinite()) throw OverflowError("math range error") }

    fun hypot(a: Number, b: Number): Double = kotlin.math.hypot(a.toDouble(), b.toDouble())

    fun degrees(x: Number): Double = x.toDouble() * (180.0 / PI)

    fun atan2(y: Number, x: Number): Double = kotlin.math.atan2(y.toDouble(), x.toDouble())
}

object statistics {
    class StatisticsError(words: String) : ValueError(words)

    /** Always a Double here, also for whole numbers of which there is an odd count. */
    fun median(data: Iterable<Number>): Double {
        val all = data.map { it.toDouble() }.sorted()
        val n = all.size
        if (n == 0) throw StatisticsError("no median for empty data")
        return if (n % 2 == 1) all[n / 2] else (all[n / 2 - 1] + all[n / 2]) / 2
    }
}
