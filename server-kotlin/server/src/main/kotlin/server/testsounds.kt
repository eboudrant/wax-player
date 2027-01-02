package server

import base.*

/**
 * wax-player: the sounds of the device test (server/devicetest.py): soft beeps to count, in each format, a long tone to seek in, and one
 * steady tone cut in two files, which only a player without a gap plays as one.
 *
 * Made here (stdlib wave, then ffmpeg for the other formats) in data/devicetest/, once each. Quiet on purpose: LEVEL is about -20 dB, and
 * every sound fades in and out. Never added to the library. */
object testsounds {
    val RATE = 44100
    val LEVEL = 0.1  // of full scale: -20 dB
    val MAKE = "3"  // goes up when the sounds change: they are made again
    val BEEPS = 2 until 6
    val LEAD = 1.2; val BEEP = 0.25; var GAP = 0.45; val TAIL = 1.0  // seconds
    val SEEK_LENGTH = 45.0; val SEEK_TO = 30  // low before SEEK_TO, high after
    // The steady tone and where it is cut. A device loads the next track some time before the end of the one that plays (the Evo: 10 seconds):
    // a first part shorter than that gives a gap that music never has. It hears of the next one a second or two after the start: 15 is the least
    val CUT = 15.0; val STEADY = 20.0
    val FORMATS = linkedMapOf(  // name -> (suffix, ffmpeg's arguments)
        "flac" to Pair(".flac", listOf("-c:a", "flac")),
        "mp3" to Pair(".mp3", listOf("-c:a", "libmp3lame", "-b:a", "192k")),
        "wav" to Pair(".wav", listOf<String>()),
        "aiff" to Pair(".aiff", listOf("-c:a", "pcm_s16be")),
        "hires" to Pair(".flac", listOf("-c:a", "flac", "-ar", "96000", "-sample_fmt", "s32", "-bits_per_raw_sample", "24")),
    )
    val NAME = re.compile("""(?:(?:flac|mp3|wav|aiff|hires)-[2-5]|seek|steady-[12])-\d+\.(?:flac|mp3|wav|aiff)""")

    class SoundError(words: String = "") : Exception(words)

    fun folder(): Path {
        return config.DATA_DIR / "devicetest"
    }

    /** Stereo samples: `freq(t)` in Hz, `loud(t)` from 0 to 1. The phase runs on when the pitch changes: no click. */
    fun _tone(length: Double, freq: (Double) -> Number, loud: (Double) -> Double): ByteArray {
        val out = ByteArray(maxOf(0, int(length * RATE)) * 4); var phase = 0.0
        for (n in 0 until int(length * RATE)) {
            val t = truediv(n, RATE)
            phase += truediv(2 * math.pi * freq(t).toDouble(), RATE)
            val s = int(32767 * LEVEL * loud(t) * math.sin(phase))
            struct.pack("<hh", s, s).copyInto(out, n * 4)
        }
        return out
    }

    fun _fade(t: Double, start: Double, end: Double, over: Double = 0.03): Double {
        return maxOf(0.0, minOf(1.0, (t - start) / over, (end - t) / over))
    }

    fun _write(dest: Path, frames: ByteArray) {
        with_(wave.open(str(dest), "wb")) { w ->
            w.setnchannels(2)
            w.setsampwidth(2)
            w.setframerate(RATE)
            w.writeframes(frames)
        }
    }

    fun _convert(wav: Path, dest: Path, args: List<String>) {
        val tmp = dest.withName("part-${dest.name}")
        val done: subprocess.CompletedProcess
        try {
            done = subprocess.run(
                (listOf("ffmpeg", "-v", "error", "-y", "-i", str(wav)) + args + listOf(str(tmp))), captureOutput = true, timeout = 60,
            )
        } catch (e: Exception) { if (e !is OSError && e !is subprocess.TimeoutExpired) throw e
            throw SoundError("ffmpeg did not run: ${s(e)}")
        }
        if (done.returncode != 0) {
            tmp.unlink(missingOk = true)
            throw SoundError("ffmpeg could not make ${dest.name}: ${done.stderr.decode(errors = "replace").cut(-200)}")
        }
        tmp.replace(dest)
    }

    /** `frames()` as a file: written beside it first, so a file that is there is whole. */
    fun _make(dest: Path, frames: () -> ByteArray, args: List<String>): Path {
        if (dest.exists()) {
            return dest
        }
        dest.parent.mkdir(parents = true, existOk = true)
        val wav = dest.withName("part-${dest.stem}.wav")
        _write(wav, frames())
        if (dest.suffix == ".wav") {
            wav.replace(dest)
        } else {
            try {
                _convert(wav, dest, args)
            } finally {
                wav.unlink(missingOk = true)
            }
        }
        return dest
    }

    fun beepsLength(count: Int): Double {
        return LEAD + count * (BEEP + GAP) + TAIL
    }

    fun beeps(fmt: String, count: Int): Path {
        val (suffix, args) = FORMATS.getValue(fmt)

        fun loud(t: Double): Double {
            val at = (t - LEAD).mod(BEEP + GAP); val i = kotlin.math.floor((t - LEAD - at) / (BEEP + GAP) + 0.5)  // divmod
            return if (t >= LEAD && i < count) _fade(at, 0.0, BEEP) else 0.0
        }

        return _make(folder() / "$fmt-$count-$MAKE${s(suffix)}", { _tone(beepsLength(count), { t -> 660 }, ::loud) }, args)
    }

    fun seekTone(): Path {
        return _make(
            folder() / "seek-$MAKE.flac",
            { _tone(SEEK_LENGTH, { t -> if (t < SEEK_TO) 330 else 880 }, { t -> _fade(t, 0.0, SEEK_LENGTH, 0.3) }) },
            FORMATS.getValue("flac").second,
        )
    }

    /** The two halves of one tone, cut at a sample. */
    fun steady(): Pair<Path, Path> {
        val (first, second) = listOf(1, 2).map { i -> folder() / "steady-$i-$MAKE.flac" }
        if (!(first.exists() && second.exists())) {
            val whole = _tone(STEADY, { t -> 440 }, { t -> _fade(t, 0.0, STEADY, 0.3) })
            val at = int(CUT * RATE) * 4  // 4 bytes a frame
            _make(first, { whole.cut(0, at) }, FORMATS.getValue("flac").second)
            _make(second, { whole.cut(at) }, FORMATS.getValue("flac").second)
        }
        return Pair(first, second)
    }

    /** The file a device asks for: only one made here. */
    fun served(name: String): Path? {
        val f = folder() / name
        return if (NAME.fullmatch(name) != null && f.isFile()) f else null
    }
}
