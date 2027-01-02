package server

import base.*
import kotlin.math.abs

/**
 * wax-player: what an episode's file is, "MP3 128 kbit/s", from its first bytes and its size
 * In the names that a track has: `codec`, `sample_rate`, `bits`, and `bitrate`, the average in kbit/s. "" and 0 for what is not known: rather nothing
 * than something that is not so. Only bytes that are here for another reason are read: those the relay looks at before it plays one, and the file that
 * is fetched for its waveform. Nothing is ever asked of a publisher for this. A stranger made the file: a few numbers are read at fixed places, no
 * program is started. */
object episodeformat {
    data class Sound(
        val codec: String = "",
        val sampleRate: Int = 0,
        val bits: Int = 0,
        val lead: Long = 0,  // bytes that are no sound: a tag, often with a picture
    )

    val MUCH = 4096
    val MOST_RATE = 768_000
    val MOVIE = 2_000_000  // the most that is read of an MP4's description
    val RATES = mutableMapOf(3 to listOf(44100, 48000, 32000), 2 to listOf(22050, 24000, 16000), 0 to listOf(11025, 12000, 8000))  // MPEG 1, 2, 2.5
    val AAC_RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000)  // lower ones may be half of what is heard (HE-AAC): not told
    val USUAL = listOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    val NEAR = 0.03  // a length told in whole minutes moves the average a little
    var MOST = mapOf("mp3" to 330, "aac" to 640)  // more than that: the length is wrong

    /** The length of an ID3 tag at the start, 0 without one. */
    fun _tag(head: ByteArray): Int {
        if (!head.cut(0, 3).contentEquals(b("ID3")) || len(head) < 10 || head.cut(6, 10).any { b -> b.toInt() and 0x80 != 0 }) {
            return 0
        }
        val size = head.at(6) shl 21 or (head.at(7) shl 14) or (head.at(8) shl 7) or head.at(9)
        return size + (if (head.at(5) and 0x10 != 0) 20 else 10)
    }

    /** By the first bytes of a file of that kind (podcastrelay.kind). */
    fun of(head: ByteArray, kind: String): Sound {
        var head = head
        var lead = 0L
        for (_ in 0 until 3) {  // some have two tags
            val n = if (kind == "audio/mpeg") _tag(head) else 0
            lead += n; head = head.cut(n)
        }
        return _checked(_of(head, kind), lead)
    }

    /** The same of a file that is here whole: a picture may be longer than what the relay looks at, and an MP4 may say what it is at its end. */
    fun ofFile(f: BinaryIO, kind: String): Sound {
        if (kind == "audio/mp4") {
            val (movie, lead) = _movie(f)
            return _checked(_of(movie, kind), lead)
        }
        var at = 0L; var head = f.read(MUCH)
        for (_ in 0 until 3) {
            var n = 0
            if (kind != "audio/mpeg" || _tag(head).also { n = it } == 0) {
                break
            }
            at += n
            f.seek(at)
            head = f.read(MUCH)
        }
        return _checked(_of(head, kind), at)
    }

    fun _checked(found: Triple<String, Long, Int>, lead: Long): Sound {
        val (codec, rate, bits) = found
        return Sound(codec, if (codec.isNotEmpty() && 0 < rate && rate <= MOST_RATE) rate.toInt() else 0, if (codec.isNotEmpty() && 0 < bits && bits <= 32) bits else 0, lead)
    }

    /** The description of an MP4, wherever it stands, and how many of its bytes are no sound. */
    fun _movie(f: BinaryIO): Pair<ByteArray, Long> {
        val whole = f.seek(0, io.SEEK_END)
        var at = 0L; var movie = b(""); var sound = 0L
        var ended = false
        for (_ in 0 until 50) {
            f.seek(at)
            val box = f.read(16)
            var size = int.fromBytes(box.cut(0, 4), "big")
            if (size == 1L) {
                size = int.fromBytes(box.cut(8, 16), "big").let { if (it < 0 || it > Long.MAX_VALUE / 2) Long.MAX_VALUE / 2 else it }  // Python's have no end
            } else if (size == 0L) {
                size = whole - at  // to the end
            }
            if (len(box) < 8 || size < 8) {
                ended = true
                break
            }
            if (box.cut(4, 8).contentEquals(b("moov")) && movie.isEmpty()) {
                f.seek(at)
                movie = f.read(minOf(size, MOVIE.toLong()).toInt())
            }
            if (box.cut(4, 8).contentEquals(b("mdat"))) {
                sound += minOf(size, whole - at)
            }
            at += size
            if (at >= whole) {
                ended = true
                break
            }
        }
        if (!ended) {
            sound = 0  // in more pieces than are counted here
        }
        return Pair(movie, if (sound != 0L) whole - sound else 0)
    }

    fun _of(head: ByteArray, kind: String): Triple<String, Long, Int> {
        if (kind == "audio/mpeg") {  // or a tag, and then anything
            if (head.isEmpty()) {
                return Triple("mp3", 0, 0)  // not seen: hardly anything else has a tag
            }
            if (head.cut(0, 4).contentEquals(b("fLaC"))) {
                return _of(head, "audio/flac")
            }
            if (len(head) >= 3 && head.at(0) == 0xFF && head.at(1) and 0xF6 == 0xF0) {
                return _of(head, "audio/aac")
            }
            val rates = if (len(head) >= 3 && head.at(0) == 0xFF && head.at(1) and 0xE6 == 0xE2) RATES[head.at(1) shr 3 and 3] else null
            if (rates != null && head.at(2) shr 2 and 3 != 3) {
                return Triple("mp3", rates[head.at(2) shr 2 and 3].toLong(), 0)
            }
            return Triple("", 0, 0)
        }
        if (kind == "audio/aac") {
            val at = if (len(head) > 2) head.at(2) shr 2 and 15 else 15
            return Triple("aac", if (at < len(AAC_RATES)) AAC_RATES[at].toLong() else 0, 0)
        }
        if (kind == "audio/mp4") {
            val at = head.find(b("stsd")) + 16  // the first of its sounds
            val codec = if (at > 15) mapOf("mp4a" to "aac", "alac" to "alac").get(head.cut(at, at + 4).decode("latin-1"), "") else ""
            val rate = int.fromBytes(head.cut(at + 28, at + 30), "big")
            return Triple(codec, if (rate >= AAC_RATES.last()) rate else 0, 0)
        }
        if (kind == "audio/flac") {
            if (len(head) >= 22 && head.at(4) and 0x7F == 0) {
                return Triple("flac", (head.at(18) shl 12 or (head.at(19) shl 4) or (head.at(20) shr 4)).toLong(), (head.at(20) and 1 shl 4 or (head.at(21) shr 4)) + 1)
            }
            return Triple("flac", 0, 0)
        }
        if (kind == "audio/wav" && len(head) >= 36 && head.cut(12, 16).contentEquals(b("fmt "))) {
            val bits = int.fromBytes(head.cut(34, 36), "little").toInt(); var form = int.fromBytes(head.cut(20, 22), "little").toInt()
            if (form == 0xFFFE) {
                form = int.fromBytes(head.cut(44, 46), "little").toInt()
            }
            val how = mapOf(Pair(1, 16) to "s16", Pair(1, 24) to "s24", Pair(1, 32) to "s32", Pair(3, 32) to "f32")[Pair(form, bits)]
            return if (how != null) Triple("pcm_${how}le", int.fromBytes(head.cut(24, 28), "little"), bits) else Triple("", 0, 0)
        }
        if (kind == "audio/aiff" && len(head) >= 38 && head.cut(8, 16).contentEquals(b("AIFFCOMM"))) {
            val bits = int.fromBytes(head.cut(26, 28), "big").toInt(); val power = (int.fromBytes(head.cut(28, 30), "big").toInt() and 0x7FFF) - 16383
            val rate = if (0 <= power && power < 32) int.fromBytes(head.cut(30, 38), "big") ushr 63 - power else 0
            return if (bits in listOf(16, 24, 32)) Triple("pcm_s${bits}be", rate, bits) else Triple("", 0, 0)
        }
        return Triple("", 0, 0)
    }

    /** The average, in kbit/s. For MP3 and AAC the usual number when it is next to one. */
    fun bitrate(codec: String, size: Long, seconds: Double): Int {
        if (codec.isEmpty() || size <= 0 || seconds < 1.0) {
            return 0
        }
        val kbps = size * 8 / seconds / 1000
        if (kbps > MOST.get(codec, 100_000)) {
            return 0
        }
        if (codec in MOST) {
            val near = USUAL.minBy { u -> abs(u - kbps) }
            if (abs(near - kbps) <= near * NEAR) {
                return near
            }
        }
        return round(kbps).toInt()
    }
}
