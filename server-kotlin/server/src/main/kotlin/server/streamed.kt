package server

import base.*

/** Music made smaller while it plays (GET /api/files/<id>.mp3?stream=1), for a client away from home. Off until it is turned on in
 * Settings > Wax Everywhere.
 *
 * The first track must not wait until its copy is whole, so it is sent as it is made. The format (server/streamformat.py) has a size known before:
 * to the client it is an ordinary file that comes a little late, with a length, a version and ranges. A place that is not made yet is waited for,
 * QUIET seconds at most; then the line is cut, the client asks again, and the copy goes on being made meanwhile.
 *
 * The music folders are only read. A copy lies in data/smaller/ (server/smaller.py tidies there) and is whole when it has its full size: the last
 * piece is written once ffmpeg ended well, the size is the one that was said, and the music file is still the same.
 *
 * ffmpeg is told only the file of a track of the library, in the one format. From outside one runs at a time, at home another; each person has two
 * copies that are being made, what plays and the next one; what somebody plays goes before anybody's next one. */
object streamed {
    val log = logging.getLogger("server.streamed")

    val SETTING = "small_stream"
    var LONGEST = 30 * 60  // seconds of music: a longer track is played as it is, or everybody would wait for it
    var QUIET = 6.0  // seconds without a byte, then the line is cut: a client hangs up by itself after 8
    var IDLE = 30.0  // seconds that nobody reads a copy: it is given up
    var LEFT = 1.0  // the same, when the one who wanted it waits for a track they had asked for before: the next one, say, or they only jumped in this one
    val SOON = 0.5  // a track asked for later than this before they left the other: they went on to it, and the other ends at once
    var MOST = 500_000_000L  // bytes of all these copies; those being made for outside, or at home, half of it
    val EACH = 2  // copies being made for one person
    var STARTS = 30; var WITHIN = 600.0  // copies begun for one person, in so many seconds
    var WAITING = 16  // copies being made or waiting, for home and for outside each
    var PATIENCE = 15  // seconds that a track waits behind somebody else's: longer, and the client plays the file itself
    var AGAIN = 600  // seconds after which a file that could not be made is tried again
    val HELD = 4096  // the last bytes of the music, kept back until all is well
    var CHUNK = 65_536
    val _INPUTS = mutableMapOf(".flac" to "flac", ".wav" to "wav", ".aif" to "aiff", ".aiff" to "aiff")

    var _turn = threading.Condition()  // for all that follows
    var _jobs = sharedMap<String, Job>()
    var _running: MutableMap<Boolean, Job?> = mutableMapOf(true to null, false to null)  // from outside, at home
    var _began: MutableMap<String, deque<Double>> = mutableMapOf()  // person -> when copies were begun
    val _served: MutableMap<String, Double> = mutableMapOf()  // person -> when a copy of theirs was last begun
    var _cannot: MutableMap<String, Double> = mutableMapOf()  // name -> when it could not be made
    var _order = 0
    var _speed = 0.0  // bytes a second of the last copy, 0: not known yet

    /** There is none: the client plays the file itself. */
    class No(words: String = "") : Exception(words)

    /** Asked again a little later. */
    class NotNow(words: String = "") : Exception(words)

    fun isOn(): Boolean {
        return renderers.loadSettings()[SETTING] == true
    }

    fun turnOn(on: Boolean) {
        renderers.saveSettings(*dictOf(SETTING to on).pairs)
        if (!on) {
            stop()
        }
    }

    /** Names this ffmpeg: another one may give other bytes. "": it has no encoder for the format. */
    val _encoder = lruCache(1) { ffmpeg: String ->
        val said = mutableListOf<ByteArray>()
        for (what in listOf("-version", "-encoders")) {
            val out = subprocess.run(listOf(ffmpeg, "-hide_banner", what), captureOutput = true, timeout = 20, check = false)
            said.add(out.stdout)
        }
        if (" ${streamformat.ENCODER} " in said[1].decode("latin-1")) hashlib.sha256(said[0]).hexdigest().cut(0, 8) else ""
    }

    fun encoder(): String {
        try {
            return _encoder(config.FFMPEG)
        } catch (e: Exception) { if (e !is OSError && e !is subprocess.SubprocessError) throw e
            return ""
        }
    }

    /** Whether a client may ask for it: hello says so. */
    fun ready(): Boolean {
        return isOn() && encoder().isNotEmpty()
    }

    /** For Settings. `off`: why it cannot be turned on, "" when it can. */
    fun public(): Dict {
        return dictOf("on" to isOn(), "off" to (if (encoder().isNotEmpty()) "" else "The ffmpeg of this server cannot make MP3."))
    }

    /** What a copy is to those who wait for it and read it. */
    interface Wanted {
        val name: String
        val size: Long
        val tail: ByteArray
        val path: Path
    }

    /** What a track's copy will be, before anything is made. */
    class Copy(track: Dict, source: Path) : Wanted {
        var source: Path; var of: String
        var input: String; var rate: Int
        var samples: Int; var seconds: Double
        var head: ByteArray; override var tail: ByteArray
        var body: Long
        override var size: Long
        var version: String
        override var name: String
        override var path: Path

        init {
            val now = source.stat()
            this.source = source; of = files.version(now.stSize, now.stMtime)
            val kind = _INPUTS[source.suffix.lower()]; val seconds = track.numOrNull("duration") ?: 0.0
            if (!ready() || kind == null || !(0 < seconds && seconds <= LONGEST) || smaller.size(track.strOrNull("codec"), seconds, now.stSize) == 0L) {
                throw No()
            }
            if (of != files.version(track.long("size"), track.num("mtime"))) {
                throw No()  // changed since the last scan: its length is not known
            }
            input = kind; rate = streamformat.rate(track.intOrNull("sample_rate"))
            samples = round(seconds * rate).toInt(); this.seconds = seconds
            head = streamformat.start(samples, rate); tail = streamformat.END
            body = streamformat.size(samples, rate)
            size = len(head) + body + len(tail)
            version = "$of.m${streamformat.RECIPE}${encoder()}${f(size, "x")}"
            name = "${hashlib.sha256(str(source).encode(errors = "surrogateescape")).hexdigest().cut(0, 16)}-$version${s(streamformat.ENDING)}"
            path = smaller.DIR / name
        }
    }

    /** A copy that waits or is being made. Everything in it is changed with `_turn` held. */
    class Job(copy: Wanted, outside: Boolean, order: Int) {
        var copy = copy; var outside = outside; var order = order
        var people: MutableMap<String, Int> = sharedMap()  // who wants it, and since when, as a number that goes up
        val readers = Counter<String>()
        @Volatile var left = time.monotonic()  // when the last reader went
        @Volatile var asked = time.monotonic()
        @Volatile var begun = 0.0  // when its turn came
        var have = 0L  // bytes in the file
        var done = false; var failed = false; @Volatile var stopped = false
        var process: subprocess.Popen? = null

        /** With `_turn` held. */
        fun idle(): Boolean {
            val alone = if (readers.isNotEmpty()) 0.0 else time.monotonic() - left
            if (readers.isNotEmpty() || begun == 0.0) {
                return alone > IDLE
            }
            val wait = _jobs.values.filter { j -> j.readers.isNotEmpty() && j.begun == 0.0 && j.people.keys.containsAll(people.keys) }.map { j -> j.asked }
            return alone > (if (wait.isEmpty()) IDLE else if (wait.max() > left - SOON) 0.0 else LEFT)
        }

        /** Seconds until it is whole, about; 0 when nothing is known yet. */
        fun toGo(): Double {
            val took = time.monotonic() - begun
            val speed = if (took > 1.0 && have > CHUNK) have / took else _speed
            return if (speed != 0.0) (copy.size - have) / speed else 0.0
        }

        fun giveUp() {
            stopped = true
            if (process != null) {
                suppress<OSError> {
                    process!!.kill()
                }
            } else if (this !== _running[outside]) {  // it waited still
                failed = true
                _jobs.remove(copy.name)
            }
            _turn.notifyAll()
        }
    }

    fun _whole(copy: Wanted): Boolean {
        try {
            return copy.path.stat().stSize == copy.size
        } catch (e: OSError) {
            return false
        }
    }

    /** With `_turn` held: the job that makes this copy, a new one if need be. */
    fun _wanted(copy: Wanted, who: String, outside: Boolean): Job {
        val now = time.monotonic()
        if (!isOn()) {  // turned off since they asked
            throw No()
        }
        for (j in _jobs.filter { (name, j) -> name != copy.name && j.idle() && !j.stopped }.map { (name, j) -> j }) {  // not the one that is wanted now
            j.giveUp()
        }
        var job = _jobs[copy.name]
        if (job != null && job.stopped) {
            throw NotNow()
        }
        val before = _running[if (job != null) job.outside else outside]
        if (before != null && before !== job && who !in before.people) {
            if (before.toGo() > PATIENCE || (job != null && now - job.asked > PATIENCE)) {
                if (job != null && job.people.remove(who) != null && job.people.isEmpty()) {
                    job.giveUp()
                }
                throw No()
            }
        }
        var old: Job? = null
        if (outside && !(job != null && who in job.people)) {
            val mine = _jobs.values.filter { j -> who in j.people && !j.stopped }
            if (len(mine) >= EACH) {
                val unread = mine.filter { j -> j.readers[who] == 0 }
                if (unread.isEmpty()) {
                    throw NotNow()
                }
                old = unread.minBy { j -> j.people.getValue(who) }
            }
        }
        if (job == null) {
            if (now - (_cannot[copy.name] ?: -AGAIN.toDouble()) < AGAIN) {
                throw No()
            }
            if (_jobs.values.count { j -> j.outside == outside } >= WAITING) {
                throw NotNow()
            }
            var began: deque<Double>? = null
            if (outside) {
                began = _began.getOrPut(who) { deque() }
                while (began!!.isNotEmpty() && now - began[0] > WITHIN) {
                    began.removeFirst()
                }
                if (len(began!!) >= STARTS) {
                    throw No()
                }
            }
            _makeRoom(copy.size, outside)
            _order += 1
            job = Job(copy, outside, _order); _jobs[copy.name] = job
            if (outside) {
                began!!.add(now)
            }
        } else if (job.outside && !outside && job !== _running[true]) {
            job.outside = false  // home wants it too: it leaves the queue of the others
        }
        if (old != null) {  // last: whoever is refused keeps what they had
            old.people.pop(who)
            if (old.people.isEmpty()) {
                old.giveUp()
            }
        }
        if (who !in job.people) {
            _order += 1
            job.people[who] = _order
        }
        return job
    }

    /** The oldest copies go for a new one. NotNow: too much is being made. No: the disk has little left, and that will not change soon. */
    fun _makeRoom(size: Long, outside: Boolean) {
        val coming = _jobs.values.map { j -> j.copy.size }
        if (coming.sum() + size > MOST || _jobs.values.filter { j -> j.outside == outside }.sumOf { j -> j.copy.size } + size > MOST.floorDiv(2)) {
            throw NotNow()
        }
        val there = mutableListOf<Triple<Double, Long, Path>>()
        try {
            smaller.DIR.mkdir(parents = true, existOk = true)
            for (f in smaller.DIR.glob("*${s(streamformat.ENDING)}")) {
                if (f.name !in _jobs) {
                    suppress<FileNotFoundError> {
                        there.add(Triple(f.stat().stMtime, f.stat().stSize, f))
                    }
                }
            }
            val free = shutil.diskUsage(smaller.DIR).free - _jobs.values.sumOf { j -> j.copy.size - j.have }
            there.sortWith(compareByDescending<Triple<Double, Long, Path>> { it.first }.thenByDescending { it.second }.thenByDescending { it.third })
            var have = there.sumOf { t -> t.second }; val go = mutableListOf<Triple<Double, Long, Path>>()
            while (there.isNotEmpty() && have + coming.sum() + size > MOST) {
                go.add(there.removeAt(there.size - 1))
                have -= go.last().second
            }
            if (free + go.sumOf { t -> t.second } - size < smaller.SPARE) {
                throw No()
            }
            for ((_, _, f) in go) {
                f.unlink(missingOk = true)
            }
        } catch (e: OSError) {  // nothing can be written there
            log.warning("no room for music made smaller: %s", e)
            throw No()
        }
    }

    data class Turn(val unread: Boolean, val before: Int, val served: Double, val order: Int) : Comparable<Turn> {
        override fun compareTo(other: Turn): Int = compareValuesBy(this, other, { it.unread }, { it.before }, { it.served }, { it.order })
    }

    /** With `_turn` held: begins the next copy, when none is being made there. */
    fun _next(outside: Boolean) {
        if (_running[outside] != null) {
            return
        }
        val waiting = _jobs.values.filter { j -> j.outside == outside && !j.stopped && !j.idle() }

        /** What somebody plays (the first they asked for of those that they read), then who waited longest since their last one. */
        fun turn(j: Job): Turn {
            return j.people.map { (who, since) -> Turn(j.readers[who] == 0, _jobs.values.filter { o -> !o.stopped }.count { o -> o.readers[who] != 0 && o.people.get(who, since) < since }, _served.get(who, 0.0), j.order) }.min()
        }

        if (waiting.isEmpty()) {
            return
        }
        val job = waiting.minBy { turn(it) }
        val who = job.people.keys.minBy { job.people.getValue(it) }
        _running[outside] = job; job.begun = time.monotonic()
        try {
            threading.Thread(target = { _work(job, outside) }, daemon = true, name = "streamed").start()
        } catch (e: NoThread) {
            _running[outside] = null
            job.giveUp()
            return
        }
        _served[who] = time.monotonic()
        if (len(_served) > 1000) {
            _served.remove(_served.keys.minBy { _served.getValue(it) })
        }
    }

    fun _work(job: Job, lane: Boolean) {
        var ok = false; var why = ""
        try {
            why = _make(job)
            ok = why.isEmpty()
        } catch (e: OSError) {  // a full disk, say: another time it may go
            log.warning("music made smaller while it plays: %s", e.strerror or { traceback.typeName(e) })  // not the file's name
        } finally {
            _turn.hold {
                job.done = ok; job.failed = !ok
                if (ok) {
                    _speed = truediv(job.copy.size, maxOf(time.monotonic() - job.begun, 0.001))
                }
                if (why.isNotEmpty() && !job.stopped) {
                    log.warning("no smaller music of a track: %s", why)
                    if (len(_cannot) >= 1000) {
                        _cannot.clear()
                    }
                    _cannot[job.copy.name] = time.monotonic()
                }
                if (!ok) {
                    suppress<OSError> {
                        job.copy.path.unlink(missingOk = true)
                    }
                }
                _jobs.remove(job.copy.name)
                _running[lane] = null
                for (there in listOf(true, false)) {
                    _next(there)
                }
                _turn.notifyAll()
            }
            smaller._sweepLater()
        }
    }

    fun _command(copy: Copy): List<String> {
        val read = mutableListOf("-protocol_whitelist", "file", "-f", copy.input, "-i", "file:${s(copy.source)}")
        val only = mutableListOf("-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1")
        return (listOf(config.FFMPEG, "-nostdin", "-v", "error", "-threads", "1") + read + only + streamformat.how(copy.samples, copy.rate) + listOf("pipe:1"))
    }

    /** Writes the copy as it comes; returns why there is none, "" when it is whole. */
    fun _make(job: Job): String {
        val copy = job.copy as Copy
        val p = _turn.hold {
            if (job.stopped) {
                return "stopped"
            }
            subprocess.Popen(
                _command(copy), stdin =
                subprocess.DEVNULL, stdout =
                subprocess.PIPE, stderr =
                subprocess.PIPE,
            ).also { job.process = it }
        }
        try {  // not with preexec_fn: that can hang where there are many threads, and here all would wait
            os.setpriority(os.PRIO_PROCESS, p.pid, 19)
        } catch (e: Exception) { if (e !is OSError && e !is AttributeError) throw e }
        val said = deque<ByteArray>(maxlen = 5)  // read as it comes, or ffmpeg would stop when nobody takes it
        val listener = threading.Thread(target = { said.addAll(p.stderr) }, daemon = true)
        listener.start()
        val late = threading.Timer(copy.seconds + 60, { p.kill() })  // slower than it plays: of no use to anybody
        late.daemon = true
        late.start()
        var held = b(""); var came = 0L
        try {
            with_(copy.path.open("wb", buffering = 0)) { out ->
                _write(job, out, copy.head)
                while (true) {
                    val piece = p.stdout.read1(CHUNK)
                    if (!(piece.isNotEmpty())) break
                    came += len(piece)
                    if (came > copy.body) {
                        return "it became longer than it was said to be"
                    }
                    held += piece
                    if (len(held) > HELD) {
                        _write(job, out, held.cut(0, -HELD))
                        held = held.cut(-HELD)
                    }
                    _turn.hold {
                        if (job.idle()) {
                            job.stopped = true
                            return "stopped"
                        }
                    }
                }
                val status = p.wait()
                val now = copy.source.stat()
                if (job.stopped) {
                    return "stopped"
                }
                if (status != 0 || came != copy.body) {
                    listener.join(1)
                    return files.unnamed(b(" ").join(said), copy.source) or { "$came bytes, not ${s(copy.body)}" }
                }
                if (files.version(now.stSize, now.stMtime) != copy.of) {
                    return "the file changed"
                }
                _write(job, out, held + copy.tail)
            }
            return ""
        } finally {
            late.cancel()
            suppress<OSError> {
                p.kill()
            }
            p.wait()
            listener.join(1)
            p.stdout.close()
            p.stderr.close()
        }
    }

    fun _write(job: Job, out: File, data: ByteArray) {
        var view = data
        while (view.isNotEmpty()) {
            view = view.cut(out.write(view))
        }
        _turn.hold {
            job.have += len(data)
            _turn.notifyAll()
        }
    }

    /** Reads a copy, also while it is made. NotNow and No when it cannot be had. */
    class Reader(copy: Wanted, who: String, outside: Boolean, start: Long, end: Long) : With<Reader> {
        var copy = copy; var who = who; var at = start; var end = end; var job: Job? = null
        var file: File? = null
        init {
            if (start < copy.size - len(copy.tail)) _turn.hold {  // else known already: nothing is made for it
                if (_whole(copy)) {
                    suppress<OSError> {
                        file = copy.path.open("rb")  // now: it may be tidied away before the first piece goes out
                        os.utime(copy.path)  // it stays for another while
                    }
                }
                if (file == null) {
                    val wanted = _wanted(copy, who, outside)
                    job = wanted
                    wanted.readers[who] += 1
                    _next(wanted.outside)
                }
            }
        }

        override fun enter(): Reader {
            return this
        }

        override fun exit(error: Throwable?): Boolean {
            if (file != null) {
                file!!.close()
            }
            val job = job
            if (job != null) {
                _turn.hold {
                    job.readers[who] -= 1
                    job.readers += Counter<String>()  // without those at 0
                    job.left = time.monotonic()
                }
            }
            return false
        }

        /** How far it can be read now. Waits for the first byte that is missing; 0: it does not come. */
        fun _ready(still: () -> Any?): Long {
            val job = job
            if (job == null) {
                return copy.size
            }
            val until = time.monotonic() + QUIET
            while (true) {
                _turn.hold {
                    if (job.have > at) {
                        return job.have
                    }
                    if (job.failed || job.stopped || time.monotonic() >= until) {
                        return 0
                    }
                    _turn.wait(0.5)
                }
                still()  // somebody who may not listen any more is not kept waiting
            }
        }

        fun pieces(still: () -> Any?): Sequence<ByteArray> = sequence {
            while (at <= end) {
                val known = copy.size - len(copy.tail)
                val piece: ByteArray
                if (at >= known) {
                    piece = copy.tail.cut((at - known).toInt(), (end + 1 - known).toInt())
                } else {
                    val to = minOf(_ready(still), end + 1, at + CHUNK, known)
                    if (to <= at) {
                        return@sequence
                    }
                    if (file == null) {
                        try {
                            file = copy.path.open("rb")
                        } catch (e: FileNotFoundError) {  // given up just now
                            return@sequence
                        }
                    }
                    file!!.seek(at)
                    piece = file!!.read((to - at).toInt())
                }
                if (piece.isEmpty()) {
                    return@sequence
                }
                at += len(piece)
                yield(piece)
            }
        }
    }

    /** What the last run left: copies that were not whole when it stopped. Their name ends with their size. */
    fun tidyUp() {
        for (f in smaller.DIR.glob("*${s(streamformat.ENDING)}")) {
            try {
                val its = f.stem.rpartition(".m").third.cut(len(str(streamformat.RECIPE)) + 8)
                if (f.stat().stSize != its.toLong(16)) {
                    f.unlink()
                }
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e }
        }
    }

    /** All of them, when it is turned off and when the server ends. */
    fun stop() {
        var going: List<subprocess.Popen> = listOf()
        _turn.hold {
            going = _jobs.values.filter { j -> j.process != null }.map { j -> j.process!! }
            for (j in _jobs.values.toMutableList()) {
                j.giveUp()
            }
        }
        for (p in going) {
            suppress<subprocess.TimeoutExpired> {
                p.wait(2)
            }
        }
    }

    init {
        atexit.register(::stop)
    }
}
