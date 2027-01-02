package server

import base.*

/** What the server says in its log, kept for a while in the data folder, so that an admin can save it from the page (Settings > Updates): a
 * container's own log goes with each update, and is hard to reach on a NAS.
 *
 * - Everything that is printed goes on to where it always went; a copy of each line, with its time, goes into a file for each day (`log/`).
 * - Not the lines about requests: there is one each second, and they hold what somebody searched. Nor DEBUG_MEDIA's, which say
 *   what plays. Of an error on a request only the first two words
 *   of its path are kept.
 * - DAYS days, MOST bytes a day. In no backup. The files are the server's user's alone.
 * - It never stands in the way: when a line cannot be written it is left out, and nothing is said about it. */
object serverlog {
    val DAYS = 7
    var MOST = 2_000_000  // bytes in a day: something that goes wrong each second must not fill the disk
    var LONGEST = 1000  // characters of a line
    val FULL = "the log is full for today"
    // Handler.log_message, here and at the door, and http.server's own words about a request that makes no sense
    val _REQUEST = re.compile("""\s*(?:\d\d:\d\d:\d\d  (?:outside )?\S+\s.*  ->  \S*|\".*\" \S+ \S+|code \d+, message .*|media .*)\s*""")
    val _ASKED = re.compile("""(error on \S+ (?:/[\w-]+){0,2})\S*""")  // Handler._tell: the rest can be somebody's words
    val _PERSON = re.compile("""(\S?\*\*\*@)\S*""")  // signin.hidden: what follows the @ can be a family's own name
    val _NAME = re.compile("""\d{4}-\d\d-\d\d\.log""")

    val DEPTH = 8  // places in the code that a line about an error names, the last ones

    val _lock = threading.RLock()  // Python itself can say something while a line is written, on the same thread: that one is left out
    var _writing = false
    @Volatile var _folder: Path? = null
    var _file: File? = null  // today's
    var _day = ""
    var _size = 0L

    /** An error's kind and where it happened, and of the one that it came from. */
    fun what(error: Throwable): String {
        val where = traceback.extractTb(error.__traceback__, limit = -DEPTH).reversed().map { f -> "${Path(f.filename).name}:${s(f.lineno)} ${s(f.name)}" }.joinToString(" < ")
        val before = error.cause  // Java has no __context__: only the error that this one was made from
        val last = if (before != null) traceback.extractTb(before.__traceback__, limit = -1) else listOf()
        return "${traceback.typeName(error)} at $where" + (if (last.isNotEmpty()) ", after ${traceback.typeName(before!!)} at ${Path(last[0].filename).name}:${s(last[0].lineno)}" else "")
    }

    /** In place of sys.stdout or sys.stderr: writes there, and keeps each whole line. */
    class _Copies(to: io.TextSink) : io.TextSink {
        var _to: io.TextSink = to
        var _begun = threading.local()  // .text: a line that has no end yet; print() writes the end by itself

        override fun write(text: String): Int {
            val done = try {
                _to.write(text)
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e  // nobody reads it any more, or there is no room: the request goes on, and the day's file has the line
                text.length
            }
            val lines = ((_begun.get("text", "") as String) + text).cut(-100_000).split("\n").toMutableList()
            _begun["text"] = lines.removeLast()
            for (line in lines) {
                keep(line)
            }
            return done
        }

        override fun flush() {
            try {
                _to.flush()
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
                // as above
            }
        }
    }

    /** From here on what is said is kept. */
    fun start(folder: Path) {
        _folder = folder / "log"
        _tidyUp()
        for (name in listOf("stdout", "stderr")) {
            val to = if (name == "stdout") sys.stdout else sys.stderr
            if (to !is _Copies) {
                if (name == "stdout") sys.stdout = _Copies(to) else sys.stderr = _Copies(to)
            }
        }
    }

    /** As before `start`. For the tests. */
    fun stop() {
        for (name in listOf("stdout", "stderr")) {
            val to = if (name == "stdout") sys.stdout else sys.stderr
            if (to is _Copies) {
                if (name == "stdout") sys.stdout = to._to else sys.stderr = to._to
            }
        }
        _lock.hold {
            if (_file != null) {
                _file!!.close()
            }
            _folder = null; _file = null; _day = ""
        }
    }

    fun keep(line: String) {
        var line = line
        if (line.strip().isEmpty() || truthy(_REQUEST.fullmatch(line))) {
            return
        }
        line = line.removePrefix("  ").rstrip().cut(0, LONGEST)
        line = _PERSON.sub("""\1...""", line)
        line = _ASKED.sub("""\1""", line.chars_.map { c -> if (c.isprintable()) c else "?" }.joinToString(""))
        try {
            _lock.hold {
                if (_writing) {
                    return
                }
                _writing = true
                try {
                    _write(line)
                } finally {
                    _writing = false
                }
            }
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
        }
    }

    /** (lock held) */
    fun _write(line: String) {
        if (_folder == null) {
            return
        }
        val now = time.localtime()
        val day = time.strftime("%Y-%m-%d", now)
        if (day != _day) {
            if (_file != null) {
                _file!!.close()
            }
            _file = null
            _folder!!.mkdir(mode = "700".toInt(8), parents = true, existOk = true)
            val fd = os.open(_folder!! / "$day.log", os.O_WRONLY or os.O_CREAT or os.O_APPEND, "600".toInt(8))
            _file = os.fdopen(fd, "ab", buffering = 0); _day = day; _size = os.fstat(fd).stSize
            _tidyUp()
        }
        if (_file == null || _size >= MOST) {
            return
        }
        var said = "$day ${time.strftime("%H:%M:%S", now)}  $line\n".encode(errors = "replace")
        if (_size + len(said) >= MOST) {
            said = "$day ${time.strftime("%H:%M:%S", now)}  $FULL\n".encode(); _size = MOST.toLong()
        }
        _file!!.write(said)
        _size += len(said)
    }

    /** The files that are there, oldest first. */
    fun _days(): List<Path> {
        try {
            return if (_folder != null) _folder!!.iterdir().filter { f -> truthy(_NAME.fullmatch(f.name)) }.sorted() else listOf()
        } catch (e: OSError) {
            return listOf()
        }
    }

    fun _tidyUp() {
        val now = time.time()
        val (oldest, newest) = listOf(1 - DAYS, 1).map { days -> time.strftime("%Y-%m-%d", time.localtime(now + days * 86_400)) }
        for (f in _days()) {
            if (!(f.stem in oldest..newest)) {  // later than tomorrow: the clock was wrong
                suppress<OSError> {
                    f.unlink()
                }
            }
        }
    }

    /** All that is kept, for a file. */
    fun everything(): ByteArray {
        val out = mutableListOf<ByteArray>()
        for (f in _days()) {
            suppress<OSError> {
                out.add(f.readBytes())
            }
        }
        return out.fold(b("")) { all, one -> all + one }
    }

    /** Each line, the newest first, a day's file at a time. */
    fun backwards(): Sequence<String> = sequence {
        for (f in _days().reversed()) {
            suppress<OSError> {
                yieldAll(f.readText(encoding = "utf-8", errors = "replace").splitlines().reversed())
            }
        }
    }

    /** The newest lines, for the page: [{at, text}]. `today`: the server's day, a line of another one is shown with its date. */
    fun last(lines: Int = 6): Dict {
        var found: List<String> = listOf()
        for (f in _days().reversed()) {
            suppress<OSError> { with_(f.open("rb")) { day ->
                day.seek(maxOf(0, f.stat().stSize - 50_000))
                found = day.read().decode(errors = "replace").splitlines().cut(-(lines - len(found))) + found
            } }
            if (len(found) >= lines) {
                break
            }
        }
        return dictOf("days" to DAYS, "today" to time.strftime("%Y-%m-%d"), "lines" to found.filter { said -> len(said) > 21 }.map { said -> dictOf("at" to said.cut(0, 19), "text" to said.cut(21)) })
    }
}
