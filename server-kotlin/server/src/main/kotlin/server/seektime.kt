package server

import base.*

/**
 * wax-player: where a time is in an audio file, for seeking by time (DLNA TimeSeekRange).
 *
 * Some renderers (the Cambridge Evo) seek by guessing a byte from the file size, as if every second took the same room.
 * In a FLAC with a long silence (Nirvana's "Something in the Way / Endless, Nameless": 10 quiet minutes take almost no
 * bytes) the guess lands minutes late. With time seeking, the renderer asks for a time and wax-player answers with the
 * file's own bytes from the frame that holds it: nothing is converted, the stream just starts at the right place.
 *
 *     byte_at(path, seconds) -> (byte offset of a frame at or just before that time, the time of that frame)
 *
 * - FLAC: a binary search on frame headers (sync code, frame or sample number, header CRC-8 checked, and the next frame
 *   where it should be), with or without a seek table; the result is exact to the frame (a few hundredths of a second).
 * - MP3: the Xing/Info table of contents when there is one (VBR), else proportional (CBR), then the next frame sync.
 * - WAV, AIFF: the data chunk and the block size: exact.
 * Files are only read. */
object seektime {
    val _CRC8 = mutableListOf<Int>()
    init {
        for (_i in 0 until 256) {
            var _c = _i
            for (_ in 0 until 8) {
                _c = if (_c and 0x80 != 0) _c shl 1 xor 0x07 and 0xFF else _c shl 1 and 0xFF
            }
            _CRC8.add(_c)
        }
    }

    fun _crc8(data: ByteArray): Int {
        var c = 0
        for (b in data) {
            c = _CRC8[c xor (b.toInt() and 255)]
        }
        return c
    }

    class SeekError(words: String = "") : ValueError(words)

    data class FlacInfo(var first: Long, var rate: Long, var total: Long, var minbs: Int, var maxbs: Int)

    // ── FLAC ──────────────────────────────────────────────────────

    /** (first frame offset, sample rate, total samples, min block size, max block size). */
    fun _flacInfo(fh: IO): FlacInfo {
        fh.seek(0)
        if (!fh.read(4).contentEquals(b("fLaC"))) {
            throw SeekError("not a FLAC file")
        }
        var maxbs = 0; var rate = 0L; var total = 0L; var minbs = 0
        while (true) {
            val h = fh.read(4)
            if (len(h) < 4) {
                throw SeekError("FLAC metadata cut short")
            }
            val kind = h.at(0) and 0x7F; val n = int.fromBytes(h.cut(1), "big")
            val data = fh.read(n.toInt())
            if (kind == 0) {  // STREAMINFO
                val (minbs_, maxbs_) = struct.unpack(">HH", data.cut(0, 4)); minbs = minbs_.toInt(); maxbs = maxbs_.toInt()
                val packed = int.fromBytes(data.cut(10, 18), "big")
                rate = packed ushr 44
                total = packed and (1L shl 36) - 1
            }
            if (h.at(0) and 0x80 != 0) {
                return FlacInfo(fh.seek(0, 1), rate, total, minbs, maxbs)
            }
        }
    }

    /** FLAC's UTF-8-like coded number at buf[i] (frame or sample number): (value, length in bytes) or None. */
    fun _utf8Number(buf: ByteArray, i: Int): Pair<Long, Int>? {
        val first = buf.at(i)
        var n = 0
        while (n < 8 && first and (0x80 shr n) != 0) {
            n += 1  // leading ones: the length (0 for one byte)
        }
        if (n == 0) {
            return Pair(first.toLong(), 1)
        }
        if (n == 1 || n > 7 || i + n > len(buf)) {
            return null
        }
        var value = (first and (0x7F shr n)).toLong()
        for (b in buf.cut(i + 1, i + n)) {
            if (b.toInt() and 0xC0 != 0x80) {
                return null
            }
            value = value shl 6 or (b.toInt() and 0x3F).toLong()
        }
        return Pair(value, n)
    }

    /** The first sample of a FLAC frame whose header starts at buf[i], or None if no valid header is there. A
     * fixed-blocksize stream numbers its frames: frame n starts at n x the block size (STREAMINFO's maximum; its minimum
     * may be the short last block). */
    fun _flacFrameAt(buf: ByteArray, i: Int, blocksize: Int): Long? {
        if (i + 6 > len(buf) || buf.at(i) != 0xFF || buf.at(i + 1) and 0xFE != 0xF8) {
            return null
        }
        val variable = buf.at(i + 1) and 1
        val bsCode = buf.at(i + 2) shr 4; val rateCode = buf.at(i + 2) and 0x0F
        if (bsCode == 0 || rateCode == 0x0F || buf.at(i + 3) shr 4 >= 0x0B || buf.at(i + 3) and 1 != 0) {
            return null
        }
        val num = _utf8Number(buf, i + 4)
        if (num == null) {
            return null
        }
        val (value, n) = num
        var j = i + 4 + n
        j += mutableMapOf(6 to 1, 7 to 2).get(bsCode, 0)
        j += mutableMapOf(12 to 1, 13 to 2, 14 to 2).get(rateCode, 0)
        if (j >= len(buf) || _crc8(buf.cut(i, j)) != buf.at(j)) {
            return null
        }
        if (variable != 0) {
            return value
        }
        return value * blocksize
    }

    /** How many samples the frame of the valid header at buf[i] holds. */
    fun _flacBlockSamples(buf: ByteArray, i: Int): Int {
        val code = buf.at(i + 2) shr 4
        if (code in listOf(6, 7)) {  // the size, less one, is after the number, in one or two bytes
            val (_, n) = _utf8Number(buf, i + 4) or { Pair(0, 1) }
            return int.fromBytes(buf.cut(i + 4 + n, i + 4 + n + code - 5), "big").toInt() + 1
        }
        if (code == 1) {
            return 192
        }
        return if (code < 6) 576 shl code - 2 else 256 shl code - 8
    }

    /** (offset, first sample, samples) of everything that looks like a frame header from `pos`, in file order. */
    fun _flacHeaders(fh: IO, pos: Long, end: Long, blocksize: Int): Sequence<Triple<Long, Long, Int>> = sequence {
        var pos = pos
        val window = 64 * 1024
        while (pos < end) {
            fh.seek(pos)
            val buf = fh.read(window + 32)
            val stop = minOf(window, maxOf(0, len(buf) - 6))
            val text = buf.decode("latin-1")  // a char for each byte: what finds in a text finds in bytes
            var i = text.indexOf('\u00ff')
            while (i >= 0 && i < stop) {
                val sample = _flacFrameAt(buf, i, blocksize)
                if (sample != null) {
                    yield(Triple(pos + i, sample, _flacBlockSamples(buf, i)))
                }
                i = text.indexOf('\u00ff', i + 1)
            }
            if (len(buf) < window) {
                return@sequence
            }
            pos += window
        }
    }

    /** Whether the frame at `offset` is followed by the one that starts at sample `after`, or ends the stream there. */
    fun _flacNextFollows(fh: IO, offset: Long, after: Long, blocksize: Int, total: Long): Boolean {
        val reach = offset + 32L * blocksize + 64  // no frame is longer: 8 channels of 32 bits, not compressed
        if (_flacHeaders(fh, offset + 1, reach, blocksize).any { (_, sample, _) -> sample == after }) {
            return true
        }
        return after == total && reach >= fh.seek(0, 2)
    }

    /** (offset, first sample) of the first frame at or after `pos`. Audio data can look like a frame header (the CRC-8
     * lets one in 256 through), and its made-up number would send the search the wrong way: a frame counts only before the
     * stream's last sample and with the next frame after it. */
    fun _flacFirstFrameAfter(fh: IO, pos: Long, end: Long, blocksize: Int, total: Long = 0): Pair<Long, Long>? {
        for ((offset, sample, count) in _flacHeaders(fh, pos, end, blocksize)) {
            if ((total == 0L || sample < total) && _flacNextFollows(fh, offset, sample + count, blocksize, total)) {
                return Pair(offset, sample)
            }
        }
        return null
    }

    fun _flacByteAt(fh: IO, size: Long, seconds: Double): Pair<Long, Double> {
        val (first, rate, total, _minbs, maxbs) = _flacInfo(fh)
        if (rate == 0L || maxbs == 0) {
            throw SeekError("FLAC without a sample rate or a block size")
        }
        var target = maxOf(0L, nearLong(seconds * rate))
        if (total != 0L) {
            target = minOf(target, maxOf(0, total - 1))
        }
        var lo = first; var hi = size
        var best = Pair(first, 0L)
        var offset: Long
        var sample: Long
        for (_ in 0 until 64) {  // bisect on bytes: each probe is the first frame after the middle
            if (hi - lo < 16) {
                break
            }
            val mid = (lo + hi).floorDiv(2)
            val found = _flacFirstFrameAfter(fh, mid, hi, maxbs, total)
            if (found == null) {
                hi = mid
                continue
            }
            val (offset_, sample_) = found; offset = offset_; sample = sample_
            if (sample <= target) {
                best = Pair(offset, sample)
                lo = offset + 1
            } else {
                hi = mid
            }
        }
        // walk forward to the last frame that starts at or before the target (bisection stops near it)
        val (offset_, sample_) = best; offset = offset_; sample = sample_
        while (true) {
            val nxt = _flacFirstFrameAfter(fh, offset + 1, size, maxbs, total)
            if (nxt == null || nxt.second > target || nxt.second <= sample) {
                break
            }
            val (offset_, sample_) = nxt; offset = offset_; sample = sample_
        }
        return Pair(offset, truediv(sample, rate))
    }

    // ── MP3 ───────────────────────────────────────────────────────

    val _MP3_RATES = mutableMapOf(
        Pair(3, 1) to mutableListOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320),   // MPEG-1 layer III
        Pair(2, 1) to mutableListOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160),  // MPEG-2/2.5 layer III
    )
    val _MP3_SAMPLE_RATES = mutableMapOf(3 to mutableListOf(44100, 48000, 32000), 2 to mutableListOf(22050, 24000, 16000), 0 to mutableListOf(11025, 12000, 8000))

    /** (frame length, sample rate, samples per frame) of an MPEG audio layer III frame header at buf[i]. */
    fun _mp3Frame(buf: ByteArray, i: Int): Triple<Int, Int, Int>? {
        if (i + 4 > len(buf) || buf.at(i) != 0xFF || buf.at(i + 1) and 0xE0 != 0xE0) {
            return null
        }
        val version = buf.at(i + 1) shr 3 and 3; val layer = buf.at(i + 1) shr 1 and 3
        val bitrateI = buf.at(i + 2) shr 4; val rateI = buf.at(i + 2) shr 2 and 3; val pad = buf.at(i + 2) shr 1 and 1
        if (version == 1 || layer != 1 || bitrateI in listOf(0, 15) || rateI == 3) {
            return null
        }
        val rates = if (version == 3) _MP3_RATES.getValue(Pair(3, 1)) else _MP3_RATES.getValue(Pair(2, 1))
        val sampleRate = _MP3_SAMPLE_RATES.getValue(version)[rateI]
        val perFrame = if (version == 3) 1152 else 576
        val length = (perFrame.floorDiv(8) * rates[bitrateI] * 1000).floorDiv(sampleRate) + pad
        return if (length > 4) Triple(length, sampleRate, perFrame) else null
    }

    fun _mp3ByteAt(fh: IO, size: Long, seconds: Double, duration: Double): Pair<Long, Double> {
        fh.seek(0)
        val head = fh.read(10)
        var start = 0
        if (head.cut(0, 3).contentEquals(b("ID3"))) {
            start = 10 + (head.at(6) shl 21 or (head.at(7) shl 14) or (head.at(8) shl 7) or head.at(9))
        }
        fh.seek(start.toLong())
        val buf = fh.read(64 * 1024)
        val first = (0 until len(buf) - 4).firstOrNull { i -> _mp3Frame(buf, i) != null && _mp3Frame(buf, i + _mp3Frame(buf, i)!!.first) != null }
        if (first == null) {
            throw SeekError("no MP3 frame found")
        }
        val audioStart = start + first
        val end = if (size > 128 && _tail(fh, size).contentEquals(b("TAG"))) size - 128 else size
        val fraction = if (duration != 0.0) (seconds / duration).let { if (it > 0.0) minOf(1.0, it) else 0.0 } else 0.0
        val toc = _xingToc(buf, first)
        val guess: Long
        if (!toc.isNullOrEmpty()) {
            val pos = int(fraction * 100)
            val a = toc[minOf(pos, 99)]; val b = if (pos + 1 < 100) toc[pos + 1] else 256
            val part = a + (b - a) * (fraction * 100 - pos)
            guess = audioStart + long(truediv(part, 256) * (end - audioStart))
        } else {
            guess = audioStart + long(fraction * (end - audioStart))
        }
        fh.seek(guess)
        val near = fh.read(16 * 1024)
        for (i in 0 until len(near) - 4) {
            val f = _mp3Frame(near, i)
            if (f != null && _mp3Frame(near, i + f.first) != null) {
                return Pair(guess + i, seconds)
            }
        }
        return Pair(guess, seconds)
    }

    fun _tail(fh: IO, size: Long): ByteArray {
        fh.seek(size - 128)
        return fh.read(3)
    }

    /** The 100-entry table of contents of a Xing/Info header in the first frame, if it has one. */
    fun _xingToc(buf: ByteArray, i: Int): List<Int>? {
        val window = buf.cut(i, i + 200)
        for (tag in listOf(b("Xing"), b("Info"))) {
            val k = window.decode("latin-1").indexOf(tag.decode("latin-1"))
            if (k >= 0) {
                val flags = int.fromBytes(window.cut(k + 4, k + 8), "big")
                val p = k + 8 + (if (flags and 1 != 0L) 4 else 0) + (if (flags and 2 != 0L) 4 else 0)
                if (flags and 4 != 0L && p + 100 <= len(window)) {
                    return window.cut(p, p + 100).map { it.toInt() and 255 }.toMutableList()
                }
            }
        }
        return null
    }

    // ── WAV, AIFF ─────────────────────────────────────────────────

    fun _wavByteAt(fh: IO, size: Long, seconds: Double): Pair<Long, Double> {
        fh.seek(12)
        var rate = 0L; var align = 0L
        while (true) {
            val h = fh.read(8)
            if (len(h) < 8) {
                throw SeekError("no data chunk")
            }
            val cid = h.cut(0, 4); val n = struct.unpack("<I", h.cut(4))[0]
            if (cid.contentEquals(b("fmt "))) {
                val fmt = fh.read(minOf(n, Int.MAX_VALUE.toLong()).toInt())
                rate = struct.unpack("<I", fmt.cut(4, 8))[0]; align = struct.unpack("<H", fmt.cut(12, 14))[0]
                fh.seek(n.mod(2).toLong(), 1)
            } else if (cid.contentEquals(b("data"))) {
                if (rate == 0L || align == 0L) {
                    throw SeekError("WAV without a format")
                }
                val frames = minOf(nearLong(seconds * rate), maxOf(0L, n.floorDiv(align) - 1))
                return Pair(fh.seek(0, 1) + frames * align, truediv(frames, rate))
            } else {
                fh.seek(n + n.mod(2), 1)
            }
        }
    }

    fun _ieeeExtended(b: ByteArray): Double {
        val exp = b.at(0) and 0x7F shl 8 or b.at(1)
        val mant = int.fromBytes(b.cut(2, 10), "big").toULong()  // all 8 bytes count: never below 0
        return if (exp != 0 || mant != 0UL) mant.toDouble() * pow(2.0, exp - 16383 - 63) else 0.0
    }

    fun _aiffByteAt(fh: IO, size: Long, seconds: Double): Pair<Long, Double> {
        fh.seek(12)
        var bits = 0L; var channels = 0L
        var rate = 0.0
        while (true) {
            val h = fh.read(8)
            if (len(h) < 8) {
                throw SeekError("no sound data chunk")
            }
            val cid = h.cut(0, 4); val n = struct.unpack(">I", h.cut(4))[0]
            if (cid.contentEquals(b("COMM"))) {
                val comm = fh.read(minOf(n, Int.MAX_VALUE.toLong()).toInt())
                channels = struct.unpack(">h", comm.cut(0, 2))[0]; bits = struct.unpack(">h", comm.cut(6, 8))[0]; rate = _ieeeExtended(comm.cut(8, 18))
                fh.seek(n.mod(2).toLong(), 1)
            } else if (cid.contentEquals(b("SSND"))) {
                val offset = struct.unpack(">I", fh.read(4))[0]
                fh.read(4)
                if (rate == 0.0 || channels == 0L) {
                    throw SeekError("AIFF without a format")
                }
                val align = channels * (bits + 7).floorDiv(8)
                val frames = minOf(nearLong(seconds * rate), maxOf(0L, (n - 8 - offset).floorDiv(align) - 1))
                return Pair(fh.seek(0, 1) + offset + frames * align, truediv(frames, rate))
            } else {
                fh.seek(n + n.mod(2), 1)
            }
        }
    }

    /** (byte offset to start sending from, the time there) for `seconds` into the file. Raises SeekError (a damaged file
     * too), OSError. */
    fun byteAt(path: Path, seconds: Double, duration: Double = 0.0): Pair<Long, Double> {
        val size = path.stat().stSize
        val ext = path.suffix.lower()
        val readers = mutableMapOf<String, (IO, Long, Double) -> Pair<Long, Double>>(".flac" to ::_flacByteAt, ".wav" to ::_wavByteAt, ".aif" to ::_aiffByteAt, ".aiff" to ::_aiffByteAt)
        if (ext !in readers && ext != ".mp3") {
            throw SeekError("no time seek for $ext files")
        }
        return with_(path.open("rb")) { fh ->
            try {
                if (ext == ".mp3") {
                    return _mp3ByteAt(fh, size, seconds, duration)
                }
                readers.getValue(ext)(fh, size, seconds)
            } catch (e: Exception) { if (e !is struct.error && e !is IndexError && e !is ZeroDivisionError && e !is OverflowError) throw e
                throw SeekError("${path.name} cannot be read for seeking: ${s(e)}")
            }
        }!!
    }

    // ── seeks wax-player sent to a renderer, for its next byte request ──
    // The Evo picks the byte of a seek itself (from the seek table) and gets lost where the table entries are close together:
    // in a long silence a seek to 10:17 asked for the bytes of 16:00. wax-player knows the time it asked for: the next range
    // request for that file, just after the seek, is answered from the frame of that time instead (Content-Range says so).

    val _hints: MutableMap<Long, Pair<Double, Double>> = mutableMapOf()  // track id -> (target seconds, when): set by the player, taken by the media server
    val _hintsLock = threading.Lock()
    val HINT_SECONDS = 8.0
    val TOLERANCE_SECONDS = 3.0

    fun hint(trackId: Long, seconds: Double) {
        _hintsLock.hold {
            _hints[trackId] = Pair(seconds, time.time())
        }
    }

    /** The seek was not sent after all (the device refused it). */
    fun dropHint(trackId: Long) {
        _hintsLock.hold {
            _hints.remove(trackId)
        }
    }

    /** The time of a seek sent for this track a moment ago (once). */
    fun takeHint(trackId: Long): Double? {
        var h: Pair<Double, Double>? = null
        _hintsLock.hold {
            h = _hints.remove(trackId)
        }
        return h.let { if (it != null && time.time() - it.second < HINT_SECONDS) it.first else null }
    }

    /** The time of the first frame at or after a byte (FLAC only), to see where a renderer's request would land.
     * Raises SeekError (a damaged file), OSError. */
    fun timeOfByte(path: Path, offset: Long): Double? {
        if (path.suffix.lower() != ".flac") {
            return null
        }
        val size = path.stat().stSize
        var rate = 0L
        var found: Pair<Long, Long>? = null
        with_(path.open("rb")) { fh ->
            try {
                val (first_, rate_, total_, minbs_, maxbs_) = _flacInfo(fh); val first = first_; rate = rate_; val total = total_; val _minbs = minbs_; val maxbs = maxbs_
                found = if (maxbs != 0) _flacFirstFrameAfter(fh, maxOf(offset, first), size, maxbs, total) else null
            } catch (e: Exception) { if (e !is struct.error && e !is IndexError) throw e
                throw SeekError("${path.name} cannot be read for seeking: ${s(e)}")
            }
        }
        return found.let { if (it != null && rate != 0L) truediv(it.second, rate) else null }
    }
}
