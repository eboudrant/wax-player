package server

import base.*
import base.concurrent.futures.Future
import base.concurrent.futures.TimeoutError as Later

/** Smaller copies of music for clients that keep it (GET /api/files/<id>.m4a?small=1): AAC, made with ffmpeg when one is asked for.
 *
 * The music folders are only read. A copy lies in data/smaller/ until an hour after it was last sent: a client whose line was cut goes
 * on from where it stopped. A file that is small already has none: `size` says 0 and the client fetches the file as it is.
 *
 * AAC adds silence at both ends. The copy says how much (an edit list), and players leave it out, so albums without
 * gaps stay so. The same file always makes the same copy (bitexact). */
object smaller {
    val log = logging.getLogger("server.smaller")

    var DIR = config.DATA_DIR / "smaller"
    val BYTES = 32_000  // a second: 256 kbit/s
    var WAIT = 50.0  // seconds that a client is let wait: a proxy often cuts the line after 60, a tunnel after 100. It asks again, and the copy goes on being made
    val KEEP = 3600  // seconds after it was last sent
    var MOST = 2_000_000_000L  // bytes, all of them
    var SPARE = 500_000_000L  // bytes that stay free on the disk
    val KINDS = listOf("*.m4a", "*.mp3")  // these, and those made while they play, which keep to less by themselves (server/streamed.py)

    val _two = threading.Semaphore(2)  // copies at a time
    var _lock = threading.Lock()
    var _turn = threading.Condition(_lock)
    // copies only asked for from outside (server/access.py), and by whom, when they signed in: one of them at a time, so home never waits behind
    // a whole album
    val _away: MutableMap<String, String> = sharedMap()
    @Volatile var _awayNow = false  // one of them is being made
    var MOST_AWAY = 16  // of them waiting: the next one is asked for again later
    val MOST_EACH = 6  // of them for one person who signed in
    val _making: MutableMap<String, Future<Path?>> = sharedMap()
    var _timer: threading.Timer? = null

    /** There is a program that makes copies. */
    fun can(): Boolean {
        return shutil.which(config.FFMPEG) != null
    }

    /** About how large a track's smaller copy is, in bytes; 0: it has none, being small already, or with loss. */
    fun size(codec: String?, duration: Double?, of: Long): Long {
        if (!(duration != null && duration != 0.0) || !(codec == "flac" || (codec or { "" }).startsWith("pcm_"))) {
            return 0
        }
        val about = long(duration * (BYTES + 250)) + 4000  // the container's part
        return if (about < of * 0.8 && can()) about else 0
    }

    /** The version of a copy: the file's own, which the client knows, then the copy's. */
    fun tag(version: String, size: Long): String {
        return "$version.s${f(size, "x")}"
    }

    fun _nice() {  // pragma: no cover - runs in the child process
        try {
            os.nice(19)  // behind everything else
        } catch (e: OSError) {
            // nothing
        }
    }

    /** Samples a second in the copy: 48,000 at most. */
    fun _rate(rate: Int?): Int {
        if (!(rate != null && rate != 0) || rate <= 48_000) {
            return rate or { 44_100 }
        }
        return if (rate.mod(44_100) == 0) 44_100 else 48_000
    }

    fun _make(source: Path, version: String, rate: Int?, to: Path): Path? {
        DIR.mkdir(parents = true, existOk = true)
        sweep()
        if (shutil.diskUsage(DIR).free < SPARE) {
            log.warning("no room for a smaller copy")
            throw OSError("no room for a smaller copy")
        }
        val part = to.withSuffix(".part")
        // one sound, no picture and no names: the client has them
        val how = mutableListOf("-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1", "-ar", str(_rate(rate)), "-ac", "2", "-c:a", "aac", "-b:a", "256k")
        // where the music begins and ends is written in this unit: to the sample, not to the millisecond
        how += listOf("-movie_timescale", str(_rate(rate)))
        val same = mutableListOf("-fflags", "+bitexact", "-flags:a", "+bitexact", "-movflags", "+faststart", "-f", "ipod")
        try {
            val out = subprocess.run(
                (listOf(config.FFMPEG, "-nostdin", "-y", "-v", "error", "-threads", "1", "-i", str(source)) + how + same + listOf(str(part))), captureOutput =
                true, timeout =
                1800, check =
                false, preexecFn = if (
                os.name == "posix") ::_nice else null,
            )
            val now = source.stat()
            if (out.returncode != 0 || files.version(now.stSize, now.stMtime) != version) {  // it changed meanwhile
                log.warning("no smaller copy: %s", files.unnamed(out.stderr, source) or { "the file changed" })
                return null
            }
            part.replace(to)
            return to
        } catch (e: subprocess.TimeoutExpired) {
            log.warning("no smaller copy: it takes too long")
            return null
        } finally {
            part.unlink(missingOk = true)
            _sweepLater()
        }
    }

    /** In a thread that does not keep the server from stopping: a copy that is not whole goes at the next start. */
    fun _work(job: Future<Path?>, name: String, source: Path, version: String, rate: Int?, to: Path) {
        var away = false
        _turn.hold {
            _turn.waitFor({ name !in _away || !_awayNow })
            away = name in _away
            _awayNow = _awayNow || away
        }
        var error: Throwable? = null; var made: Path? = null
        try {
            _two.hold {
                made = _make(source, version, rate, to)
            }
        } catch (e: Throwable) { if (e is BaseException) throw e
            error = e
        }
        _turn.hold {  // before the answer: with it the name is free, and the next one to ask for it has a mark of its own
            _away.remove(name)
            if (away) {
                _awayNow = false
            }
            _turn.notifyAll()
        }
        if (error != null) {
            job.setException(error!!)
        } else {
            job.setResult(made)
        }
    }

    /** The smaller copy of a file in this version, made now if need be; None: none can be made of it. TimeoutError: not ready yet.
     * OSError: not now, as when the disk is full. */
    fun get(source: Path, version: String, rate: Int? = null, outside: Boolean = false, whose: String = ""): Path? {
        val name = "${hashlib.sha256(str(source).encode(errors = "surrogateescape")).hexdigest().cut(0, 16)}-$version.m4a"
        val there = DIR / name
        var job: Future<Path?>? = null
        _lock.hold {
            try {
                os.utime(there)  // it stays for another while
                return there
            } catch (e: OSError) {
                // nothing
            }
            job = _making[name]
            if (job != null && !outside && name in _away) {  // home wants it now: it leaves the queue of the others
                _away.remove(name)
                _turn.notifyAll()
            }
            if (job == null) {
                if (outside && (len(_away) >= MOST_AWAY || whose.isNotEmpty() && _away.values.count { it == whose } >= MOST_EACH)) {
                    throw TimeoutError()
                }
                val job_ = Future<Path?>(); _making[name] = job_; job = job_
                job_.addDoneCallback({ _ -> _forget(name) })
                if (outside) {
                    _away[name] = whose
                }
                try {
                    threading.Thread(target = { _work(job_, name, source, version, rate, there) }, daemon = true, name = "smaller").start()
                } catch (e: NoThread) {
                    _making.remove(name)
                    _away.remove(name)
                    throw OSError("no thread for a smaller copy")
                }
            }
        }
        try {
            return job!!.result(WAIT)
        } catch (e: Later) {
            throw TimeoutError()
        }
    }

    fun _forget(name: String) {
        _lock.hold {
            _making.remove(name)
        }
    }

    /** What the last run left: copies that nobody fetched since, and those that were not whole when it stopped. */
    fun start() {
        for (f in DIR.glob("*.part")) {
            f.unlink(missingOk = true)
        }
        _sweepAgain()
    }

    /** One timer for all of them, for as long as there are copies. */
    fun _sweepLater() {
        _lock.hold {
            if (_timer != null) {
                return
            }
            _timer = threading.Timer(truediv(KEEP, 4), { _sweepAgain() })
            _timer!!.daemon = true
            _timer!!.start()
        }
    }

    fun _sweepAgain() {
        sweep()
        _lock.hold {
            _timer = null
        }
        if (KINDS.flatMap { kind -> DIR.glob(kind).map { _ -> true } }.any { it }) {
            _sweepLater()
        }
    }

    /** Copies that nobody fetched for a while go, and the oldest when there are too many. */
    fun sweep() {
        for (kind in KINDS) {
            _sweep(kind)
        }
    }

    fun _sweep(kind: String) {
        val there: List<Triple<Double, Long, Path>>
        try {
            there = DIR.glob(kind).map { f -> Triple(f.stat().stMtime, f.stat().stSize, f) }.sortedWith(compareByDescending<Triple<Double, Long, Path>> { it.first }.thenByDescending { it.second }.thenByDescending { it.third })
        } catch (e: OSError) {  // none yet, or one went just now
            return
        }
        var room = MOST
        for ((used, its, f) in there) {
            room -= its
            if (used < time.time() - KEEP || room < 0) {
                _lock.hold {
                    if (f.exists() && f.stat().stMtime == used) {  // nobody asked for it just now
                        f.unlink(missingOk = true)
                    }
                }
            }
        }
    }
}
