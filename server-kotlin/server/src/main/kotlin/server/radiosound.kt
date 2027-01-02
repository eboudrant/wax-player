package server

import base.*
import kotlin.math.abs

/** Not in Python. What a radio station sends, looked at as bytes of a stranger: where its sound begins, what it is, and the song titles between it.
 *
 * - A stream begins anywhere, mostly in the middle of a frame. It is sound only when FRAMES whole frames of MP3 (layer 3) or AAC (ADTS) stand one
 *   behind the other in the first LOOK bytes, all of one kind and rate. What is before them is left out. No program is asked.
 * - Titles stand in the sound, every so many bytes, when they were asked for: cut out here (Titles), so that a device never plays them as sound. */
object radiosound {
    val LOOK = 65_536  // bytes
    val FRAMES = 3  // two can be there by chance
    val TITLE = 200  // letters
    val EVERY = 256..1_000_000  // bytes between two titles that are believed
    val MP3_1 = listOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)  // kbit/s
    val MP3_2 = listOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)  // MPEG 2 and 2.5
    val AAC = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    data class Frame(val kind: String, val rate: Int, val size: Int, val samples: Int)

    /** `at`: where the sound begins. `kbps`: the average of what was seen, the usual number when it is next to one. */
    data class Sound(val kind: String, val at: Int, val kbps: Int) {
        val codec get() = codecOf(kind)
    }

    fun codecOf(kind: String): String = if (kind == "audio/mpeg") "mp3" else "aac"

    /** The frame whose first byte is at `at`; null when none begins there. Its end may not be here yet. */
    fun _frame(data: ByteArray, at: Int): Frame? {
        if (at + 7 > data.size || data.at(at) != 0xFF) {
            return null
        }
        val b1 = data.at(at + 1); val b2 = data.at(at + 2)
        if (b1 and 0xF6 == 0xF0) {  // ADTS
            val rate = AAC.getOrNull(b2 shr 2 and 15) ?: return null
            val size = (data.at(at + 3) and 3 shl 11) or (data.at(at + 4) shl 3) or (data.at(at + 5) shr 5)
            return if (size > 7) Frame("audio/aac", rate, size, 1024 * ((data.at(at + 6) and 3) + 1)) else null
        }
        if (b1 and 0xE6 != 0xE2) {
            return null
        }
        val version = b1 shr 3 and 3
        val rate = episodeformat.RATES[version]?.getOrNull(b2 shr 2 and 3) ?: return null
        val kbps = (if (version == 3) MP3_1 else MP3_2).getOrNull(b2 shr 4) ?: return null
        if (kbps == 0) {
            return null
        }
        val samples = if (version == 3) 1152 else 576
        return Frame("audio/mpeg", rate, samples / 8 * kbps * 1000 / rate + (b2 shr 1 and 1), samples)
    }

    /** What the first bytes of a stream are; null: no sound that is passed on. */
    fun of(data: ByteArray): Sound? {
        for (begin in 0 until minOf(data.size, LOOK)) {
            val first = _frame(data, begin) ?: continue
            var at = begin; var frames = 0; var samples = 0L
            while (true) {
                val f = _frame(data, at)
                if (f == null || f.kind != first.kind || f.rate != first.rate || at + f.size > data.size) {
                    break
                }
                at += f.size; frames += 1; samples += f.samples
            }
            if (frames >= FRAMES) {
                return Sound(first.kind, begin, _usual((at - begin) * 8.0 * first.rate / samples / 1000))
            }
        }
        return null
    }

    fun _usual(kbps: Double): Int {
        val near = episodeformat.USUAL.minBy { u -> abs(u - kbps) }
        return if (abs(near - kbps) <= near * episodeformat.NEAR) near else kbps.toInt()
    }

    /** One line of plain letters: no control characters, and none that turns the direction of the writing. */
    fun clean(text: String): String {
        return text.chars_.joinToString("") { c -> if (unicodedata.category(c)[0] in "CZ") " " else c }.split().joinToString(" ").cut(0, TITLE).strip()
    }

    /** Most stations write UTF-8, old ones Latin-1. */
    fun letters(data: ByteArray): String {
        return try {
            data.decode("utf-8")
        } catch (e: UnicodeError) {
            data.decode("latin-1")
        }
    }

    /** `StreamTitle='...';` of what stands between the sound. Every other word in it is left alone. null: nothing is said about a title. */
    fun title(said: ByteArray): String? {
        val bytes = said.cut(0, said.indexOf(0.toByte()).let { n -> if (n < 0) said.size else n })
        val text = letters(bytes)
        val begin = text.indexOf("StreamTitle='")
        if (begin < 0) {
            return null
        }
        val rest = text.substring(begin + 13)
        val end = rest.indexOf("';")
        return clean(if (end < 0) rest.removeSuffix("'") else rest.substring(0, end))
    }

    /** Takes the titles out of a stream that has one every `every` bytes. What it is given may be cut anywhere. `title`: the last one, "" for none. */
    class Titles(val every: Int) {
        var title = ""
        var _sound = every  // bytes until the next title
        var _said: ByteArray? = null  // of the one that is coming, filled up to _have
        var _have = 0

        /** The sound that is in this piece. */
        fun sound(piece: ByteArray): ByteArray {
            val out = ByteArray(piece.size); var long = 0; var at = 0
            while (at < piece.size) {
                val said = _said
                if (_sound > 0) {
                    val n = minOf(_sound, piece.size - at)
                    piece.copyInto(out, long, at, at + n)
                    long += n; at += n; _sound -= n
                } else if (said == null) {
                    _said = ByteArray(piece.at(at) * 16); _have = 0
                    at += 1
                    _over()
                } else {
                    val n = minOf(said.size - _have, piece.size - at)
                    piece.copyInto(said, _have, at, at + n)
                    _have += n; at += n
                    _over()
                }
            }
            return out.copyOf(long)
        }

        fun _over() {
            val said = _said!!
            if (_have < said.size) {
                return
            }
            if (said.isNotEmpty()) {  // an empty one: it is as it was
                title(said)?.let { title = it }
            }
            _said = null
            _sound = every
        }
    }

    /** How far apart the titles are, by the station's own word; 0: none, null: nothing that can be believed, and then its sound cannot be told from them. */
    fun every(said: String?): Int? {
        if (said.isNullOrEmpty()) {
            return 0
        }
        val n = if (re.fullmatch("[0-9]{1,7}", said.strip()) != null) int(said.strip()) else return null
        return if (n == 0 || n in EVERY) n else null
    }
}
