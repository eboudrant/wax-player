package server

import base.*

/** The format of music that is made smaller while it plays (server/streamed.py): all that would change with another one is here.
 *
 * MP3 at a constant 256 kbit/s. How long such a file is to the byte follows from the number of samples, so its length can be said before the first
 * byte is made, and to a client it is a file like any other. The first frame says how much silence the encoder put at both ends: players
 * leave it out, so albums without gaps stay so. Another format needs the same: a size known before, and what stands at both ends. */
object streamformat {
    val KIND = "audio/mpeg"; val ENDING = ".mp3"
    val ENCODER = "libmp3lame"  // what ffmpeg must have
    val RECIPE = 1  // one more when the same music would give other bytes
    val BITS = 256_000  // a second
    val SAMPLES = 1152  // in a frame
    val BEFORE = 576  // samples of silence that the encoder puts before the music, as it writes them down; decoders know of 529 more
    val END = b("TAG") + ByteArray(124) + b("\u00ff")  // an empty tag of fixed size: some players look at the last 128 bytes before anything else
    val _RATES = mutableMapOf(44_100 to 0, 48_000 to 1, 32_000 to 2)

    /** Samples a second in the copy. */
    fun rate(of: Int?): Int {
        if (of != null && of in _RATES) {
            return of
        }
        return if ((of != null && of != 0) && of > 48_000 && of.mod(48_000) == 0) 48_000 else 44_100
    }

    fun frames(samples: Int): Int {
        return math.ceil(truediv(samples + SAMPLES, SAMPLES)).toInt()
    }

    /** Of the frames with music, in bytes. Some have one byte more, so that it comes out at the rate: LAME's own count, never the first one. */
    fun size(samples: Int, hz: Int): Long {
        val whole = (SAMPLES.floorDiv(8) * BITS).floorDiv(hz); val rest = (SAMPLES.floorDiv(8) * BITS).mod(hz)
        return frames(samples).toLong() * whole + math.ceil(truediv((frames(samples) - 1).toLong() * rest, hz))
    }

    fun _crc(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            for (_ in 0 until 8) {
                crc = crc shr 1 xor (if (crc and 1 != 0) 0xA001 else 0)
            }
        }
        return crc
    }

    /** The first frame, without music: how many frames and bytes follow, where each hundredth begins, and the silence at both ends. */
    fun start(samples: Int, hz: Int): ByteArray {
        val whole = (SAMPLES.floorDiv(8) * BITS).floorDiv(hz)
        val count = frames(samples); val total = whole + size(samples, hz)
        val after = count * SAMPLES - samples - BEFORE
        var f = b("\u00ff\u00fb") + byteArrayOf((0xD0 or (_RATES.getValue(hz) shl 2)).toByte(), 0x40) + ByteArray(32)  // 256 kbit/s, joint stereo
        f += b("Info") + 15.toBytes(4) + count.toBytes(4) + total.toBytes(4) + ByteArray(100) { i -> (i * 256).floorDiv(100).toByte() } + ByteArray(4)
        f += b("LAME3.100") + byteArrayOf(1, 0) + ByteArray(8) + b("\u0000\u00ff") + (BEFORE shl 12 or after).toBytes(3) + ByteArray(4) + total.toBytes(4) + ByteArray(2)
        f += _crc(f).toBytes(2)
        return f.copyOf(maxOf(whole, f.size))
    }

    /** For ffmpeg: exactly so many samples, also from a file that says something else, and nothing around the frames. */
    fun how(samples: Int, hz: Int): List<String> {
        val exact = "aresample=$hz,apad=whole_len=$samples,atrim=end_sample=$samples"
        val made = mutableListOf("-af", exact, "-ac", "2", "-c:a", ENCODER, "-b:a", str(BITS), "-abr", "0", "-joint_stereo", "1", "-fflags", "+bitexact", "-flags:a", "+bitexact")
        return (made + listOf("-write_xing", "0", "-id3v2_version", "0", "-write_id3v1", "0", "-f", "mp3"))
    }
}
