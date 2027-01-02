package server

import base.*

/**
 * Not in Python. How much memory the server uses, over three months, for an admin to see (Settings > Updates, shared/memory.md).
 *
 * - Every EVERY seconds one number, as the kernel has it: what is this process's alone, files not counted, and what of it was put out to the disk.
 *   Linux only. Elsewhere there is none, and no chart.
 * - A week of them, and for each hour of three months the lowest, the mean and the highest: the lowest ones, in calm nights, tell whether it grows.
 * - In data/memory.txt (0600), in no backup. Written once an hour and at the end, so that disks can sleep, and at once when it is over HIGH.
 *   Who is killed loses an hour at most.
 * - It never stands in the way: what cannot be read or written is left out.
 */
object memory {
    val FILE = "memory.txt"
    val EVERY = 300.0; val HOUR = 3600L
    val WEEK = 7 * 86400L; val QUARTER = 92 * 86400L
    val MB = 1048576L
    val HIGH = 200 * MB; val CALM = 180 * MB  // and only below this one the next high one is written at once again
    val MOST_STARTS = 200
    val MOST_LINES = 9000  // then the file is made anew, from what is kept
    // the whole time, and the seconds that one point stands for: 300 points at most. A day shows each number
    val RANGES = linkedMapOf("day" to Pair(86400L, 300L), "week" to Pair(WEEK, HOUR), "month" to Pair(30 * 86400L, 3 * HOUR), "quarter" to Pair(QUARTER, 8 * HOUR))

    /** One number (`low`, `mean` and `high` are the same), or an hour's. */
    class Point(val at: Long, val low: Long, val mean: Long, val high: Long)

    /** `clean`: whether the run before this start came to its end by itself; null: nobody knows. `before`: that run's version, "": not known. */
    class Start(val at: Long, val clean: Boolean?, val version: String, val before: String) {
        val line get() = "s $at ${when (clean) { true -> 1; false -> 0; null -> 2 }} ${version.ifEmpty { "-" }}"
    }

    var PROC = "/proc/self"  // the tests have another one
    val LINE = re.compile("([pse]) ([0-9]{1,11}) ([0-9]{1,15})(?: ([0-9A-Za-z.+_-]{1,40}))?|h ([0-9]{1,11}) ([0-9]{1,15}) ([0-9]{1,15}) ([0-9]{1,15})")

    val _lock = threading.RLock()
    var _week = mutableListOf<Point>()
    var _hours = mutableListOf<Point>()
    var _starts = mutableListOf<Start>()
    var _waiting = mutableListOf<String>()  // lines that are not written yet
    var _lines = 0  // in the file
    var _written = 0L
    var _high = false
    var _running = false
    val _wake = threading.Event()

    /** In bytes; null: this system does not say. */
    fun now(): Long? {
        try {
            val said = Path("$PROC/status").readText().splitlines().associate { l -> l.substringBefore(":") to l.substringAfter(":").strip().substringBefore(" ") }
            val pages = Path("$PROC/statm").readText().split(" ")
            val all = long(pages[1]); val shared = long(pages[2])
            // not RssAnon, which kernels before 4.5 do not have. The size of a page: both files have the same number, in KB there and in pages here
            val kb = said.getValue("VmRSS").toLong().toDouble() / maxOf(all, 1)
            val page = listOf(4L, 16L, 64L).minBy { size -> kotlin.math.abs(size - kb) }
            return ((all - shared) * page + (said["VmSwap"]?.toLongOrNull() ?: 0L)) * 1024
        } catch (e: Exception) { if (e !is OSError && e !is RuntimeException) throw e
            return null
        }
    }

    // ── what is kept ──────────────────────────────────────────

    fun _read() {
        _week = mutableListOf(); _hours = mutableListOf(); _starts = mutableListOf(); _waiting = mutableListOf(); _lines = 0
        var last = ""
        val text = try {
            (config.DATA_DIR / FILE).readText(encoding = "utf-8", errors = "replace")
        } catch (e: OSError) {
            ""
        }
        val now = long(time.time())
        for (line in text.splitlines()) {
            _lines += 1
            val m = LINE.fullmatch(line) ?: continue  // a line cut off as the power went, for one
            val at = long(m.group(2) ?: m.group(5))
            if (at > now + HOUR) {  // the clock was ahead
                continue
            }
            val kind = m.group(1) ?: "h"
            when (kind) {
                "p" -> _week.add(Point(at, long(m.group(3)), long(m.group(3)), long(m.group(3))))
                "h" -> _hours.add(Point(at, long(m.group(6)), long(m.group(7)), long(m.group(8))))
                "s" -> _starts.add(Start(at, when (m.group(3)) { "1" -> true; "0" -> false; else -> null }, (m.group(4) ?: "-").removePrefix("-"), _starts.lastOrNull()?.version ?: ""))
            }
            last = kind
        }
        _starts.add(Start(now, if (last == "") null else last == "e", config.VERSION, _starts.lastOrNull()?.version ?: ""))
        _waiting.add(_starts.last().line)
        _thin(now)
    }

    /** (lock held) */
    fun _thin(now: Long) {
        _week.removeAll { p -> p.at < now - WEEK }
        _hours.removeAll { p -> p.at < now - QUARTER }
        _starts.removeAll { x -> x.at < now - QUARTER }
        while (_starts.size > MOST_STARTS) {
            _starts.removeAt(0)
        }
    }

    fun _mean(points: List<Point>, at: Long): Point {
        return Point(at, points.minOf { p -> p.low }, points.sumOf { p -> p.mean } / points.size, points.maxOf { p -> p.high })
    }

    /** One number more. */
    fun note(bytes: Long, at: Long = long(time.time())) {
        _lock.hold {
            val hour = at / HOUR * HOUR
            val before = _week.lastOrNull()
            if (before != null && before.at / HOUR * HOUR < hour) {  // that one is over
                val its = before.at / HOUR * HOUR
                if (_hours.none { p -> p.at == its }) {
                    val whole = _mean(_week.filter { p -> p.at / HOUR * HOUR == its }, its)
                    _hours.add(whole)
                    _waiting.add("h ${whole.at} ${whole.low} ${whole.mean} ${whole.high}")
                }
            }
            _week.add(Point(at, bytes, bytes, bytes))
            _waiting.add("p $at $bytes")
            _thin(at)
            if (kotlin.math.abs(at - _written) >= HOUR || bytes >= HIGH && !_high) {
                write()
            }
            _high = bytes >= HIGH || _high && bytes >= CALM
        }
    }

    /** What waits goes to the disk. */
    fun write() {
        _lock.hold {
            _written = long(time.time())
            if (_waiting.isEmpty()) {
                return
            }
            try {
                if (_lines + _waiting.size > MOST_LINES) {
                    _anew()
                } else {
                    val fd = os.open(config.DATA_DIR / FILE, os.O_WRONLY or os.O_CREAT or os.O_APPEND, "600".toInt(8))
                    with_(os.fdopen(fd, "ab")) { out -> out.write(("\n" + _waiting.joinToString("\n")).encode()) }  // the line feed first: what was cut off before spoils no line
                    _lines += _waiting.size
                }
                _waiting = mutableListOf()
            } catch (e: OSError) {
                while (_waiting.size > 2000) {  // a disk that is full for days
                    _waiting.removeAt(0)
                }
            }
        }
    }

    /** (lock held) The file, with nothing in it that is too old. */
    fun _anew() {
        val lines = _starts.map { x -> Pair(x.at, x.line) } +
            _hours.map { p -> Pair(p.at, "h ${p.at} ${p.low} ${p.mean} ${p.high}") } + _week.map { p -> Pair(p.at, "p ${p.at} ${p.mean}") }
        val f = config.DATA_DIR / FILE; val tmp = f.withSuffix(".tmp")
        tmp.unlink(missingOk = true)
        val fd = os.open(tmp, os.O_WRONLY or os.O_CREAT or os.O_EXCL, "600".toInt(8))
        with_(os.fdopen(fd, "wb")) { out -> out.write((lines.sortedBy { (at, _) -> at }.joinToString("\n") { (_, line) -> line } + (if (_running) "" else "\ne ${long(time.time())} 0")).encode()) }
        os.replace(tmp, f)
        _lines = lines.size
    }

    // ── what runs ─────────────────────────────────────────────

    fun startBackground() {
        if (now() == null) {
            return
        }
        _lock.hold { _read(); _running = true; _written = 0L; _high = false }
        _wake.clear()
        threading.Thread(target = {
            while (_running) {
                try {
                    now()?.let { bytes ->
                        _lock.hold {
                            if (_running) {  // the end may have been noted while this one waited: nothing stands behind it
                                note(bytes)
                            }
                        }
                    }
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  memory: ${s(e)}", flush = true)
                }
                _wake.wait(EVERY)
            }
        }, daemon = true, name = "memory").start()
    }

    /** The server ends by itself. */
    fun end() {
        _lock.hold {
            if (!_running) {
                return
            }
            _running = false
            _waiting.add("e ${long(time.time())} 0")
            write()
        }
        _wake.set()
    }

    // ── what the page gets ────────────────────────────────────

    /** null: no such range. */
    fun told(range: String): Dict? {
        val (whole, each) = RANGES[range] ?: return null
        val bytes = now()
        _lock.hold {
            val now = long(time.time())
            // the hour that goes on is not among the hours yet
            val hour = now / HOUR * HOUR
            val from = if (range == "day") _week else _hours + _week.filter { p -> p.at >= hour }
            val its = from.filter { p -> p.at in (now - whole)..now }
            val points = its.groupBy { p -> p.at / each * each }.toList().sortedBy { (at, _) -> at }.map { (at, some) -> _mean(some, if (range == "day") some.last().at else at) }
            return dictOf(
                "range" to range, "now" to now, "from" to now - whole, "every" to each, "bytes" to bytes, "high" to HIGH, "since" to (_hours.firstOrNull() ?: _week.firstOrNull())?.at,
                "lowest" to its.minOfOrNull { p -> p.low }, "mean" to (if (its.isEmpty()) null else its.sumOf { p -> p.mean } / its.size), "highest" to its.maxOfOrNull { p -> p.high },
                "points" to points.map { p -> listOf(p.at, p.low, p.mean, p.high) },
                "starts" to _starts.filter { x -> x.at >= now - whole }.map { x ->
                    dictOf("at" to x.at, "clean" to x.clean, "updated" to if (x.before.isEmpty() || x.version.isEmpty() || x.before == x.version) null else versions.name(x.version))
                },
            )
        }
    }
}
