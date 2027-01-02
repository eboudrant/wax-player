package server

import base.*

// media.Frame: an object cannot hold a typealias
typealias Frame = List<Double>  // dBFS: RMS left and right, peak left and right

/** What has to look inside a file of music or a picture: its tags, the picture in it, how loud it is. ffprobe and ffmpeg do it, and only read.
 *
 * One place for it: the rules (server/tags.py, art.py, covercolors.py, waveform.py, meters.py, loudness.py) ask here and get plain values, and know
 * no program. None or nothing means that it could not be had, whatever the reason.
 *
 * A program that runs the server inside itself, where none can be started, may give a decoder of its own (`by`). It says what the sound and the pictures
 * hold; the tags are read by server/tagread.py then.
 *
 * Not here are those who talk with ffmpeg while it works: an episode's outline (episodewave.py), a track as MP3 (streamed.py), and copies in a
 * smaller format (smaller.py). */
object media {
    val OUTLINE_RATE = 8000  // Hz: plenty for an outline, and a light filter
    val FRAMES = 20  // a second, of the levels: finer than a needle can follow
    val LEVELS_RATE = 44100  // windows of a fixed number of samples (a 96 kHz file is read at 44.1 kHz for this)

    val PARTS = 1000  // of an outline that a given decoder measures
    val KEPT = 4  // tracks whose sound is remembered: outline, levels and loudness are asked for one after the other, and come of one pass
    var KEPT_SECONDS = 1800.0  // and so much of them in all, but for the one asked for last
    var LARGEST = 40_000_000  // bytes of a picture's file
    val MOST_PIXELS = 50_000_000  // of a picture that says no limit of its own

    data class Sound(
        var outline: List<Double>,  // dBFS (RMS, both sides as one) of equal parts, from the beginning to the end
        var levels: List<Frame>,  // FRAMES of them a second
        var loudness: Any?,  // LUFS (EBU R128), a number; None: silence
    )

    /** What another program gives. Each may raise what it likes: then there is nothing, and its words are repeated nowhere.
     *
     * `picture` and `pixels` get the bytes of files that strangers made: they look at the first of them, and open a JPEG or a PNG, nothing else that
     * the system could open. `sound` is one pass, one at a time, and who looks at a track waits for the one before:
     * it has to be short, and to end by itself. The others may be asked from several threads at once. */
    interface Decoder {
        val kinds: Set<String>  // what it plays beside FLAC, MP3, WAV and AIFF, by ffprobe's names: "aac", "alac"

        fun seconds(path: String): Any?  // a number: the length, asked for where the file does not say it
        fun sound(path: String, seconds: Double, parts: Int): Any?  // a Sound: whatever else it gives counts as nothing
        fun picture(data: ByteArray, size: Int, most: Int): ByteArray  // as a JPEG that fits into size x size; none of more than `most` pixels
        fun pixels(data: ByteArray, side: Int): ByteArray  // side x side of them, three bytes each
    }

    /** What is no number, or endlessly loud, counts as silence. */
    fun _level(db: Double): Double {
        return if (db < math.inf) db else -math.inf
    }

    /** A Sound in a fifth of the room: each number is 8 bytes. Whatever has another shape raises. */
    class _Kept(sound: Sound, seconds: Double) {
        var outline = sound.outline.map { _level(it) }.toDoubleArray()
        init {
            if (outline.size == 0) {
                throw ValueError()
            }
        }
        var _levels: DoubleArray
        init {
            val all = mutableListOf<Double>()
            for (frame in sound.levels) {
                if (len(frame) != 4) {
                    throw ValueError("not four values of a frame")
                }
                val (rmsLeft, rmsRight, peakLeft, peakRight) = frame
                all.addAll(listOf(rmsLeft, rmsRight, peakLeft, peakRight).map { _level(it) })
            }
            _levels = all.toDoubleArray()
        }
        var loudness = sound.loudness?.let { (it as Number).toDouble() }?.let { if (math.isfinite(it)) it else null }
        var seconds = seconds

        fun levels(): Sequence<Frame> {
            return _levels.asList().chunked(4).asSequence()
        }
    }

    var _own: Decoder? = null
    var _sounds: MutableMap<Triple<String, Long, Double>, _Kept> = mutableMapOf()
    val _unplayed: MutableMap<String, String> = sharedMap()  // a file -> its kind, that the decoder does not play
    val _looks = threading.Lock()  // for _sounds: held for a moment only
    val _one = threading.Lock()  // pass at a time
    var AAC = setOf("aac")
    val PLAIN = re.compile("flac|mp3|pcm_.+")  // what every decoder plays; anything else has to be in its `kinds`

    /** From now on `own` instead of ffprobe and ffmpeg. Said once, before start.data. */
    fun by(own: Decoder) {
        if (_own != null) {
            throw RuntimeError("there is a decoder already")
        }
        _own = own
    }

    fun given(): Boolean {
        return _own != null
    }

    /** What is played beside the plain ones. An .m4a holds AAC or Apple Lossless (ALAC). Many players and browsers have no ALAC: it is left out, and told. */
    fun kinds(): Set<String> {
        return _own?.kinds ?: AAC
    }

    /** The kind of a file that gave no tags only because the decoder does not play it: "ALAC"; "" for any other. */
    fun unplayed(path: Path?): String {
        return _unplayed.get(str(path), "")
    }

    fun _plays(path: Path, codec: String): Boolean {
        if (truthy(PLAIN.fullmatch(codec)) || codec in kinds()) {
            return true
        }
        if (codec.isNotEmpty()) {
            _unplayed[str(path)] = codec.upper().cut(0, 12)
        }
        return false
    }

    /** The decoder's answer; None when it has none, whatever went wrong there. */
    fun _asked(what: String, vararg of: Any?): Any? {
        try {
            val own = _own!!
            return when (what) {  // getattr(_own, what)(*of)
                "seconds" -> own.seconds(of[0] as String)
                "sound" -> own.sound(of[0] as String, of[1] as Double, of[2] as Int)
                "picture" -> own.picture(of[0] as ByteArray, of[1] as Int, of[2] as Int)
                else -> own.pixels(of[0] as ByteArray, of[1] as Int)
            }
        } catch (e: Throwable) { if (e is BaseException) throw e
            return null
        }
    }

    fun _read(path: Path, picture: Boolean = true): Pair<Dict?, ByteArray> {
        try {
            return tagread.read(path, picture)
        } catch (e: tagread.No) {
            return Pair(null, b(""))
        }
    }

    fun _about(path: Path): Dict? {
        val (data, _) = _read(path, picture = false)
        _unplayed.pop(str(path), null)
        if (data.isNullOrEmpty()) {
            return null
        }
        if (!_plays(path, data.list<Dict>("streams")[0].str("codec_name"))) {
            return null
        }
        if (truthy(data.dict("format").pop("guessed", false))) {
            val seconds = _asked("seconds", str(path))
            if (seconds is Number && 0 < seconds.toDouble() && seconds.toDouble() <= tagread.LONGEST) {
                data.dict("format")["duration"] = float(seconds)
            }
        }
        return data
    }

    fun _sound(path: Path): _Kept? {
        val st: stat_result
        try {
            st = path.stat()
        } catch (e: OSError) {
            return null
        }
        val key = Triple(str(path), st.stSize, st.stMtime)
        var there = _known(key)
        if (there != null) {
            return there
        }
        _one.hold {
            there = _known(key)
            if (there != null) {  // who had the turn before asked for the same
                return there
            }
            val data = _about(path)
            val seconds = if (!data.isNullOrEmpty()) data.dict("format").num("duration") else 0.0
            val said = if (seconds > 0) _asked("sound", str(path), seconds, PARTS) else null
            val got: _Kept
            try {
                got = _Kept(said as Sound, seconds)
            } catch (e: Throwable) { if (e is BaseException) throw e
                return null
            }
            _looks.hold {
                _sounds[key] = got
                while (len(_sounds) > KEPT || len(_sounds) > 1 && _sounds.values.sumOf { s -> s.seconds } > KEPT_SECONDS) {
                    _sounds.remove(_sounds.keys.first())
                }
            }
            return got
        }
    }

    fun _known(key: Triple<String, Long, Double>): _Kept? {
        _looks.hold {
            val there = _sounds.pop(key, null)
            if (there != null) {
                _sounds[key] = there  // used last
            }
            return there
        }
    }

    fun _run(command: List<String>, seconds: Double, preexecFn: (() -> Any?)? = null): subprocess.CompletedProcess? {
        try {
            return subprocess.run(command, captureOutput = true, timeout = seconds, check = false, preexecFn = preexecFn)
        } catch (e: Exception) { if (e !is OSError && e !is subprocess.TimeoutExpired) throw e
            return null
        }
    }

    fun readsTags(): Boolean {
        return given() || shutil.which(config.FFPROBE) != null
    }

    // ── tags ──

    /** What ffprobe says of a file, for tags.parse_probe; None if it is not readable audio. */
    fun about(path: Path): Dict? {
        if (_own != null) {
            return _about(path)
        }
        val shown = 
            "format=duration,format_name:format_tags:stream=codec_type,codec_name,sample_rate,bits_per_raw_sample,bits_per_sample,channels" +
            ":stream_disposition=attached_pic"
        val out = _run(listOf(config.FFPROBE, "-v", "quiet", "-print_format", "json", "-show_entries", shown, str(path)), 60.0)
        _unplayed.pop(str(path), null)
        if (out == null || out.returncode != 0) {
            return null
        }
        val data: Dict
        try {
            data = json.loads(out.stdout or { b("{}") }) as Dict
        } catch (e: ValueError) {
            return null
        }
        if (path.suffix.lower() == ".m4a") {
            val sound = data.listOrNull<Dict>("streams").orEmpty().filter { s -> s["codec_type"] == "audio" }.map { s -> s.str("codec_name", "") }.firstOrNull() ?: ""
            return if (_plays(path, sound)) data else null
        }
        return data
    }

    // ── pictures ──

    /** First picture of src (image file, or attached picture of an audio file), fitted into size x size, as JPEG.
     * `fmt`, `max_pixels`: for a file that came from a browser: read as that format only (ffmpeg also opens playlists, which
     * name other files), and not when it is huge once decoded. */
    fun jpeg(src: Path, size: Int, fmt: String = "", maxPixels: Int = 0): ByteArray? {
        if (_own != null) {
            val data: ByteArray
            try {
                if (fmt.isNotEmpty() || src.suffix.lower() in config.IMAGE_EXTENSIONS) {
                    data = if (src.stat().stSize <= LARGEST) src.readBytes() else b("")
                } else {
                    data = _read(src).second
                }
            } catch (e: OSError) {
                return null
            }
            val got = if (data.isNotEmpty()) _asked("picture", data, size, maxPixels or { MOST_PIXELS }) as ByteArray? else null
            return if (got != null && got.cut(0, 2).contentEquals(b("\u00ff\u00d8"))) got else null
        }
        val only = if (fmt.isNotEmpty()) listOf("-protocol_whitelist", "file", "-max_pixels", str(maxPixels), "-f", fmt) else listOf<String>()
        val fitted = mutableListOf("-map", "0:v:0", "-frames:v", "1", "-vf", "scale=$size:$size:force_original_aspect_ratio=decrease", "-map_metadata", "-1")
        val out = _run((listOf(config.FFMPEG, "-v", "error") + only + listOf("-i", str(src)) + fitted + listOf("-q:v", "3", "-f", "mjpeg", "pipe:1")), 60.0)
        return if (out != null && out.returncode == 0 && out.stdout.cut(0, 2).contentEquals(b("\u00ff\u00d8"))) out.stdout else null
    }

    /** The picture as side x side pixels, three bytes each; b"" if it cannot be read. */
    fun pixels(picture: Path, side: Int): ByteArray {
        if (_own != null) {
            val got: ByteArray?
            try {
                got = _asked("pixels", picture.readBytes(), side) as ByteArray?
            } catch (e: OSError) {
                return b("")
            }
            return if (got != null && len(got) == side * side * 3) got else b("")
        }
        val scale = mutableListOf("-frames:v", "1", "-vf", "scale=$side:$side:flags=area", "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1")
        val out = _run((listOf(config.FFMPEG, "-v", "error", "-i", str(picture)) + scale), 20.0)
        return if (out != null && out.returncode == 0 && len(out.stdout) == side * side * 3) out.stdout else b("")
    }

    // ── sound ──

    fun _db(said: String): Double {
        try {
            return float(said)
        } catch (e: ValueError) {
            return -math.inf
        }
    }

    /** The loudness (RMS, dBFS) of `parts` equal slices, one after the other: of fewer when the file is shorter than `duration`. */
    fun outline(path: Path, duration: Double, parts: Int): List<Double> {
        if (_own != null) {
            val sound = _sound(path)
            return if (sound != null) sound.outline.toMutableList() else listOf<Double>()
        }
        val per = maxOf(1L, math.ceil(truediv(duration * OUTLINE_RATE, parts)))
        val graph = 
            "aformat=channel_layouts=mono,aresample=$OUTLINE_RATE,asetnsamples=n=${s(per)}:p=0," +
            "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:file=-"
        val out = _run(listOf(config.FFMPEG, "-v", "error", "-i", str(path), "-af", graph, "-f", "null", "-"), 300.0)
        if (out == null || out.returncode != 0) {
            return listOf<Double>()
        }
        return _outlineIn(out.stdout.decode(errors = "replace"))
    }

    fun _outlineIn(said: String): List<Double> {
        return re.finditer("""RMS_level=(\S+)""", said).map { m -> _db(m.group(1)!!) }.toList()
    }

    /** Low priority for the command that follows, all its threads: playing, scans and outlines go first on a busy NAS. (With preexec_fn a
     * child can hang where there are many threads.) */
    fun _behind(): List<String> {
        val nice = shutil.which("nice")
        return if (!nice.isNullOrEmpty()) listOf(nice, "-n", "10") else listOf<String>()
    }

    /** What ffmpeg measures, and prints for `levels_in`. */
    fun levelsGraph(): String {
        return (
            "aformat=sample_rates=$LEVELS_RATE:channel_layouts=stereo,asetnsamples=n=${LEVELS_RATE.floorDiv(FRAMES)}:p=0," +
            "astats=metadata=1:reset=1:measure_overall=none:measure_perchannel=RMS_level+Peak_level,ametadata=print:file=-")
    }

    val _LINE = re.compile("""lavfi\.astats\.([12])\.(RMS|Peak)_level=(\S+)""")

    /** The lines of ffmpeg's ametadata -> dBFS for each frame: RMS left and right, peak left and right. */
    fun levelsIn(lines: Iterable<String>): Sequence<Frame> = sequence {
        var frame: MutableMap<String, Double>? = null

        fun four(): Frame {
            val rms = frame!!.get("1RMS", -math.inf); val peak = frame!!.get("1Peak", -math.inf)
            return listOf(rms, frame!!.get("2RMS", rms), peak, frame!!.get("2Peak", peak))
        }

        for (line in lines) {
            if (line.startsWith("frame:")) {
                if (frame != null) {
                    yield(four())
                }
                frame = mutableMapOf()
                continue
            }
            val m = _LINE.match(line)
            if (m != null && frame != null) {
                frame!![m.group(1) + m.group(2)] = _db(m.group(3)!!)
            }
        }
        if (frame != null) {
            yield(four())
        }
    }

    /** FRAMES of them a second, as `levels_in` says. A mono file has the same on both sides. */
    fun levels(path: Path): Iterable<Frame> {
        if (_own != null) {
            val sound = _sound(path)
            return if (sound != null) sound.levels().asIterable() else listOf()
        }
        val out = _run((_behind() + listOf(config.FFMPEG, "-nostdin", "-v", "error", "-i", str(path), "-af", levelsGraph(), "-f", "null", "-")), 600.0)
        return if (out != null && out.returncode == 0) levelsIn(out.stdout.decode(errors = "replace").splitlines()).asIterable() else listOf()
    }

    val _INTEGRATED = re.compile("""Integrated loudness:\s*\n\s*I:\s*(-?\d+(?:\.\d+)?|-inf)\s*LUFS""")

    fun _integrated(stderr: String): Double? {
        val found = _INTEGRATED.findall(stderr)  // the summary is the last one
        if (found.isEmpty() || found.last() == "-inf") {
            return null
        }
        return float(found.last())
    }

    fun _nice() {  // pragma: no cover - runs in the child process
        try {
            os.nice(10)  // behind playback and scans on a busy NAS
        } catch (e: OSError) {
            // nothing
        }
    }

    /** A track's integrated loudness (LUFS, EBU R128). */
    fun loudness(path: Path): Double? {
        if (_own != null) {
            val sound = _sound(path)
            return if (sound != null) sound.loudness else null
        }
        val command = mutableListOf(config.FFMPEG, "-hide_banner", "-nostats", "-i", str(path), "-map", "0:a:0", "-af", "ebur128=framelog=quiet", "-f", "null", "-")
        val out = _run(command, 900.0, preexecFn = if (os.name == "posix") ::_nice else null)  // only lowers the child's priority
        return if (out != null) _integrated(out.stderr.decode(errors = "replace")) else null
    }
}
