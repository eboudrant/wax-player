package server

import base.*

/**
 * Not in Python. Seals a short message so that only the client that gave its key can open it: ChaCha20-Poly1305 (RFC 8439), bound to the words of BOUND.
 * It only seals, so it answers nobody's guesses. Every message has the same length, whatever it says. The shape and its cases: shared/episode_news.md and
 * shared/cases/episode-news.json, for server/tell.kt.
 */
object seal {
    val SIZE = 1024  // bytes of every message before it is sealed
    val BOUND = b("wax-player tell 1")
    val LINES = 3; val LONGEST = 120  // episodes that a message names, letters of a title
    val _LOW = 0xFFFFFFFFL; val _PART = 0x3FFFFFFL
    val _QUARTERS = listOf(
        intArrayOf(0, 4, 8, 12), intArrayOf(1, 5, 9, 13), intArrayOf(2, 6, 10, 14), intArrayOf(3, 7, 11, 15),
        intArrayOf(0, 5, 10, 15), intArrayOf(1, 6, 11, 12), intArrayOf(2, 7, 8, 13), intArrayOf(3, 4, 9, 14),
    )

    /** Four bytes from there, the lowest first. */
    fun _word(x: ByteArray, at: Int): Long {
        return (0..3).sumOf { n -> (x[at + n].toLong() and 0xFF) shl (8 * n) }
    }

    fun _putWord(x: ByteArray, at: Int, word: Long) {
        for (n in 0..3) {
            x[at + n] = (word shr (8 * n)).toByte()
        }
    }

    fun _block(key: ByteArray, count: Int, nonce: ByteArray): ByteArray {
        val start = IntArray(16)
        listOf(0x61707865, 0x3320646E, 0x79622D32, 0x6B206574).forEachIndexed { n, word -> start[n] = word }
        for (n in 0..7) {
            start[4 + n] = _word(key, 4 * n).toInt()
        }
        start[12] = count
        for (n in 0..2) {
            start[13 + n] = _word(nonce, 4 * n).toInt()
        }
        val x = start.copyOf()
        for (round in 0 until 10) {
            for ((a, b, c, d) in _QUARTERS) {
                x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(16)
                x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(12)
                x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(8)
                x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(7)
            }
        }
        val out = ByteArray(64)
        for (n in 0..15) {
            _putWord(out, 4 * n, (x[n] + start[n]).toLong())
        }
        return out
    }

    fun chacha20(key: ByteArray, count: Int, nonce: ByteArray, text: ByteArray): ByteArray {
        val out = ByteArray(text.size)
        for (from in text.indices step 64) {
            val block = _block(key, count + from / 64, nonce)
            for (n in 0 until minOf(64, text.size - from)) {
                out[from + n] = (text[from + n].toInt() xor block[n].toInt()).toByte()
            }
        }
        return out
    }

    /** Numbers of 130 bits, in five parts of 26. */
    fun poly1305(key: ByteArray, text: ByteArray): ByteArray {
        val r = longArrayOf(
            _word(key, 0) and 0x3FFFFFF, (_word(key, 3) shr 2) and 0x3FFFF03, (_word(key, 6) shr 4) and 0x3FFC0FF, (_word(key, 9) shr 6) and 0x3F03FFF,
            (_word(key, 12) shr 8) and 0xFFFFF,
        )
        var h = LongArray(5)
        for (from in text.indices step 16) {
            val part = ByteArray(17)
            val many = minOf(16, text.size - from)
            text.copyInto(part, 0, from, from + many)
            part[many] = 1
            h[0] += _word(part, 0) and _PART
            h[1] += (_word(part, 3) shr 2) and _PART
            h[2] += (_word(part, 6) shr 4) and _PART
            h[3] += (_word(part, 9) shr 6) and _PART
            h[4] += (_word(part, 12) shr 8) or (part[16].toLong() shl 24)
            val d = LongArray(5) { i -> (0..4).sumOf { j -> h[j] * (if (i >= j) r[i - j] else 5 * r[i - j + 5]) } }
            var more = 0L
            for (i in 0..4) {
                d[i] += more; more = d[i] shr 26; h[i] = d[i] and _PART
            }
            h[0] += more * 5; h[1] += h[0] shr 26; h[0] = h[0] and _PART
        }
        var more = 0L
        for (twice in 0..1) {
            for (i in 0..4) {
                h[i] += more; more = h[i] shr 26; h[i] = h[i] and _PART
            }
            more *= 5
        }
        h[0] += more
        val less = LongArray(5)  // h without 2^130 - 5, when it is that large
        more = 5
        for (i in 0..4) {
            less[i] = h[i] + more; more = less[i] shr 26; less[i] = less[i] and _PART
        }
        if (more != 0L) {
            h = less
        }
        val words = longArrayOf(h[0] or (h[1] shl 26), (h[1] shr 6) or (h[2] shl 20), (h[2] shr 12) or (h[3] shl 14), (h[3] shr 18) or (h[4] shl 8))
        val out = ByteArray(16)
        more = 0
        for (n in 0..3) {
            val sum = (words[n] and _LOW) + _word(key, 16 + 4 * n) + more
            more = sum shr 32
            _putWord(out, 4 * n, sum)
        }
        return out
    }

    fun _filled(x: ByteArray): ByteArray {
        return x.copyOf((x.size + 15) / 16 * 16)
    }

    /** The text, unreadable, and its 16 bytes that show a change of it or of `bound`. */
    fun lock(key: ByteArray, nonce: ByteArray, text: ByteArray, bound: ByteArray): ByteArray {
        if (key.size != 32 || nonce.size != 12) {
            throw ValueError("32 bytes of key and 12 of nonce")
        }
        val shut = chacha20(key, 1, nonce, text)
        val sizes = ByteArray(16)
        _putWord(sizes, 0, bound.size.toLong()); _putWord(sizes, 8, shut.size.toLong())
        return shut + poly1305(_block(key, 0, nonce).copyOf(32), _filled(bound) + _filled(shut) + sizes)
    }

    /** For a device that came in with an invitation: both sides know `shared` (server/invitation.py), so no key is sent. Another address has another key. */
    fun keyOf(shared: String, server: String, to: String): ByteArray {
        return bytes.fromhex(hmac.new(bytes.fromhex(shared), listOf(BOUND.decode(), server, to).joinToString("\n").encode(), { hashlib.sha256(it) }).hexdigest())
    }

    /** `news`: the newest first, {"podcast", "episode", "title"}. The longest title is cut until all of it fits; when even none fits, an error. */
    fun message(server: String, at: Long, count: Int, news: List<Dict>): ByteArray {
        val lines = news.take(LINES).map { n -> n.with("title" to n.str("title").encode("utf-8", "ignore").decode().chars_.take(LONGEST).joinToString("")) }  // no half of a character
        while (true) {
            val said = json.dumps(dictOf("v" to 1, "server" to server, "at" to at, "count" to count, "news" to lines), ensureAscii = false, separators = Pair(",", ":")).encode()
            if (said.size <= SIZE) {
                return said + ByteArray(SIZE - said.size) { 0x20 }
            }
            val long = lines.maxByOrNull { n -> n.str("title").encode().size }
            if (long == null || long.str("title").isEmpty()) {
                throw ValueError("it does not fit")
            }
            val less = long.str("title").removeSuffix("…").chars_.dropLast(1).joinToString("").rstrip()
            long["title"] = if (less.isEmpty()) "" else "$less…"
        }
    }

    /** As it is sent: always as many letters. The 12 bytes are by chance each time, never counted, never used twice. */
    fun seal(key: ByteArray, text: ByteArray): String {
        val nonce = secrets.tokenBytes(12)
        return letters(nonce, lock(key, nonce, text, BOUND))
    }

    fun letters(nonce: ByteArray, shut: ByteArray): String {
        return base64.urlsafeB64encode(byteArrayOf(1) + nonce + shut).decode().rstrip("=")
    }
}
