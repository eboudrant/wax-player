package server

import base.*

/**
 * wax-player: an episode of a podcast, passed on from its publisher while it plays
 * A player asks this server for an episode by our number, as for a track. The bytes come from the publisher through server/outward.py and go
 * on at once: nothing of them is kept here, and no program ever gets the publisher's address. The player never sees that address either.
 *
 * - One range is asked for and what comes back is looked at: it begins where it should, and the whole has the size it had. A publisher that
 *   cannot send a part of a file, or does not say how large it is, is not played.
 * - It is music by its first bytes, never by what the publisher calls it, and goes out under a type of ours.
 * - A pause: a player that takes nothing for LET_GO seconds holds its line to us, and we hang up at the publisher. Once it wants more, the file is
 *   opened again at the byte where it was. So a few paused devices do not take all the places.
 * - A publisher that hangs up is asked again at that byte, but not for ever (TRIES), and one that sends next to nothing comes to an end too.
 * - Two files are not put together: with another size or version, or other bytes where there is no version, the answer is cut short, and the player
 *   asks anew. Publishers may put other
 *   advertising in for each request, so the place that the first answer led to is asked first, for as long as it holds. */
object podcastrelay {
    var LET_GO = 30.0  // seconds a player takes nothing
    var WAITS = 15.0  // seconds after which it can lose its place to another one: longer than a piece of slow speech lasts
    var PATIENCE = 60.0  // seconds one that goes on waits for a place
    var LOOKS = 1.0  // how often that is looked at
    val TRIES = 5; var STEP = 1_000_000  // the publisher fails so many times without that many bytes between them: the end
    var SLOW_SECONDS = 300.0; var SLOW_BYTES = 100_000  // less than this in so many seconds of waiting: the end
    val AWAY = 3  // places for those outside, of the four there are (outward.EPISODE)
    val HEAD = 4096
    var LEAST = 12  // bytes that tell what a file is
    var FIRST = 10.0  // seconds for what is looked at before anything is passed on, and one last read (outward.SILENCE)
    var AGAIN = 10.0  // seconds one that could not be had is not asked for again
    var HOLDS = 6 * 3600.0  // seconds what is known of a file is kept, after its last use
    var KNOWN = 50

    /** It cannot be played. `status`: what the player is answered. */
    class Failed(var status: Int) : Exception(status.toString())

    /** There is another file now. */
    class Changed(words: String = "") : Exception(words)

    data class File(
        val address: String,  // the feed's
        val at: String,  // where it led: both may hold somebody's key
        val size: Long,
        val mark: String,  // the publisher's own version, for the publisher only; "" when it gives none that can be relied on
        val kind: String,
        val version: String,  // ours
        val sound: episodeformat.Sound = episodeformat.Sound(),  // as far as its first bytes say
    )

    val _lock = threading.Lock()
    var _known: MutableMap<Long, Pair<File, Double>> = mutableMapOf()  // an episode's number -> what was found, when it was last used
    var _missed: MutableMap<Long, Triple<String, Int, Double>> = mutableMapOf()  // the number of one that could not be had -> its address, what was answered, until when that holds
    var _readers: MutableSet<Reader> = mutableSetOf()
    var _minds = false

    /** The type of a file by its first bytes; "" when it is none that is played. */
    fun kind(head: ByteArray): String {
        if (head.cut(0, 4).contentEquals(b("fLaC"))) {
            return "audio/flac"
        }
        if (head.cut(4, 8).contentEquals(b("ftyp"))) {
            return "audio/mp4"
        }
        if (head.cut(0, 4).contentEquals(b("RIFF")) && head.cut(8, 12).contentEquals(b("WAVE"))) {
            return "audio/wav"
        }
        if (head.cut(0, 4).contentEquals(b("FORM")) && listOf(b("AIFF"), b("AIFC")).any { head.cut(8, 12).contentEquals(it) }) {
            return "audio/aiff"
        }
        if (head.cut(0, 3).contentEquals(b("ID3"))) {
            return "audio/mpeg"
        }
        if (len(head) > 2 && head.at(0) == 0xFF && head.at(1) and 0xF6 == 0xF0) {
            return "audio/aac"  // in ADTS
        }
        if (len(head) > 2 && head.at(0) == 0xFF && head.at(1) and 0xE6 == 0xE2 && head.at(2) shr 4 != 15 && head.at(2) and 12 != 12) {  // layer 3, with a rate that exists
            return "audio/mpeg"
        }
        return ""
    }

    data class _Came(val answer: outward.Answer, val last: Long, val size: Long, val mark: String)

    /** (the answer, its last byte, the size of the whole, its version). An answer that is another part than was asked for is none. */
    fun _part(address: String, start: Long, end: Long? = null, mark: String = "", gently: Boolean = false): _Came {
        val asks = mapOf("Range" to "bytes=$start-${if (end == null) "" else end}", "If-Range" to mark.ifEmpty { null })
        val answer = if (gently) outward.open(address, outward.EPISODE, asks) else _withRoom({ outward.open(address, outward.EPISODE, asks) })
        try {
            val said = re.fullmatch("bytes ([0-9]{1,12})-([0-9]{1,12})/([0-9]{1,12})", (answer.headers["Content-Range"] or { "" }).strip())
            val (first, last, size) = if (said != null) said.groups().map { long(it) } else listOf(-1L, -1L, 0L)
            if (answer.status == 200 && mark.isNotEmpty()) {
                throw Changed()  // the answer to an If-Range that is of another file
            }
            if (answer.status != 206 || first != start || !(start <= last && last < size) || end != null && last > end) {
                throw outward.Refused("answer")
            }
            if (size > outward.EPISODE.most) {
                throw outward.Refused("big")
            }
            val tag = answer.headers["ETag"] or { "" }  // not the date: some publishers say now, each time
            return _Came(answer, last, size, if (re.fullmatch(""""[\x21\x23-\x7e]{1,200}"""", tag) != null) tag else "")
        } catch (e: Throwable) {
            answer.close()
            throw e
        }
    }

    fun <T> _withRoom(what: () -> T, outside: Boolean = false): T {
        try {
            return what()
        } catch (e: outward.Refused) {
            if (e.why != "busy" || !_makeRoom(outside)) {
                throw e
            }
            return what()
        }
    }

    /** So many bytes or some more, less only at the end. Not for ever: some publisher's drip would hold a place that nobody listens to. */
    fun _take(answer: outward.Answer, least: Int): ByteArray {
        var got = b(""); val until = time.monotonic() + FIRST
        while (len(got) < least) {
            val piece = answer.read()
            if (piece.isEmpty()) break
            got += piece
            if (len(got) < least && time.monotonic() > until) {
                throw outward.Refused("slow")
            }
        }
        return got
    }

    fun _look(number: Long, address: String, before: File?, gently: Boolean = false): File {
        var (answer, last, size, mark) = _part(address, 0, HEAD - 1L, gently = gently)
        return with_(answer) {
            val head = _take(answer, last.toInt() + 1).cut(0, last.toInt() + 1)
            val what = kind(head)
            if (what.isEmpty()) {
                throw outward.Refused("answer")
            }
            if (before != null && before.address == address && before.size == size && before.mark != mark) {
                mark = ""  // another one at each request, perhaps: the bytes tell (Reader._tail)
            }
            val version = hashlib.sha256("$number\n$address\n$mark\n$size\n".encode() + head).hexdigest().cut(0, 32)
            File(address, answer.at, size, mark, what, version, episodeformat.of(head, what))
        }!!
    }

    /** What an episode's file is, asked of its publisher when it is not known. Failed: it cannot be played now. `gently`: nobody plays it, so no
     * paused player gives its place for it, and a play is not told that it failed. */
    fun file(number: Long, address: String, anew: Boolean = false, gently: Boolean = false): File {
        if (!config.METADATA_ONLINE) {
            throw Failed(502)
        }
        val now = time.monotonic()
        var f: File?
        _lock.hold {
            val (f_, used) = _known[number] ?: Pair(null, 0.0); f = f_
            if (f_ != null && !anew && f_.address == address && now - used < HOLDS) {
                _known[number] = Pair(f_, now)
                return f_
            }
            val (missed, status, until) = _missed[number] ?: Triple("", 0, 0.0)
            if (missed == address && now < until) {
                throw Failed(status)
            }
        }
        val found: File
        try {
            found = _look(number, address, f, gently)
        } catch (e: outward.Refused) {
            val status = mapOf("busy" to 503, "gone" to 404).get(e.why, 502)
            if (e.why != "busy" && !gently) {
                _lock.hold {
                    for (n in _missed.filter { (_, m) -> m.third <= now }.map { (n, _) -> n }) {
                        _missed.pop(n)
                    }
                    _missed[number] = Triple(address, status, time.monotonic() + AGAIN)
                }
            }
            throw Failed(status)
        }
        _lock.hold {
            _known.remove(number)
            _known[number] = Pair(found, now)
            while (len(_known) > KNOWN) {
                _known.pop(_known.keys.minBy { n -> _known[n]!!.second })
            }
        }
        return found
    }

    /** The file of an episode that was looked at, None when it was not, or long ago. Never asks. */
    fun known(number: Long): File? {
        _lock.hold {
            return _known[number]?.first
        }
    }

    fun knownKind(number: Long): String {
        val f = known(number)
        return if (f != null) f.kind else ""
    }

    /** The bytes `start` to `end` of a file, for one player. To be closed. Changed or Failed at once when they are not to be had. */
    class Reader(f: File, start: Long, end: Long, outside: Boolean = false) : With<Reader> {
        var file = f; var at = start; var end = end; var outside = outside
        @Volatile var holds = false  // a place at the publisher, or is about to
        @Volatile var ended = false  // by end_all
        var _address = f.at
        @Volatile var _answer: outward.Answer? = null
        var _until = start  // the end of the part that is open
        var _ready = b("")  // come, and not given yet
        var _tail = b("")  // the last that was given, when nothing else tells one version from another
        var _turn = threading.Lock()  // whoever holds it may touch _answer
        @Volatile var _gives: Double? = null  // since when the player is given a piece
        var _tries = 0; var _failedAt = start
        var _waited = 0.0; var _waitedFrom = start
        var _partFrom = start  // where the part that is open begins
        init {
            _lock.hold {
                _readers.add(this)
            }
            try {
                _open()
                if (start == 0L) {  // each time: what is at an address can become something else
                    _ready = _take(_answer!!, LEAST)
                    if (kind(_ready) != f.kind) {
                        throw Changed()
                    }
                }
                _mind()
            } catch (e: outward.Refused) {
                close()
                if (e.why == "busy") {
                    throw Failed(503)
                }
                throw Changed()  // where it led may hold no longer: looked for anew from the feed's address
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

        /** At `at`. Without a version of the publisher's, what comes has to begin with the end of what was there before. */
        fun _open() {
            val back = len(_tail)
            val begin = at - back
            _withRoom(::_enter, outside)
            val came: _Came
            try {
                came = _part(_address, begin, if (begin == 0L) maxOf(end, LEAST - 1L) else end, file.mark)
            } catch (e: Throwable) {
                holds = false
                throw e
            }
            val (answer, last, size, mark) = came
            _answer = answer; _partFrom = begin; _until = last + 1; _address = answer.at
            if (size != file.size || file.mark.isNotEmpty() && mark != file.mark) {
                throw Changed()
            }
            if (back != 0) {
                val again = _take(_answer!!, back)
                if (!again.cut(0, back).contentEquals(_tail)) {
                    throw Changed()
                }
                _ready = again.cut(back)
            }
        }

        fun _enter() {
            _lock.hold {
                if (outside && _readers.count { r -> r.outside && r.holds } >= AWAY) {
                    throw outward.Refused("busy")
                }
                holds = true
            }
        }

        fun _hangUp() {
            if (_answer != null) {
                _answer!!.close()
                _answer = null
            }
            holds = false
        }

        /** Hangs up at the publisher when the player has taken nothing for so long. */
        fun letGo(after: Double): Boolean {
            if (!_turn.acquire(blocking = false)) {
                return false
            }
            try {
                val gives = _gives
                if (_answer == null || gives == null || time.monotonic() - gives < after) {
                    return false
                }
                _hangUp()
                return true
            } finally {
                _turn.release()
            }
        }

        /** The publisher did not send what it should. False: that is enough. */
        fun _failed(): Boolean {
            _tries = if (at - _failedAt >= STEP) 1 else _tries + 1
            _failedAt = at
            if (_tries > TRIES) {
                return false
            }
            if (_tries > 1) {
                time.sleep(minOf(_tries - 1, 3))
            }
            return true
        }

        /** The next piece; b"": there is no more to be had. */
        fun _next(): ByteArray {
            _turn.hold {
                _gives = null
                val patience = time.monotonic() + PATIENCE
                while (!ended) {
                    var piece = _ready; _ready = b("")
                    val began = time.monotonic()
                    try {
                        if (piece.isEmpty()) {
                            if (_answer == null) {
                                _open()
                            }
                            piece = _ready or { _answer!!.read() }; _ready = b("")
                        }
                    } catch (e: Changed) {
                        return b("")
                    } catch (e: outward.Refused) {
                        if (e.why == "busy") {  // nobody's fault: a place will be free
                            if (time.monotonic() > patience) {
                                return b("")
                            }
                            time.sleep(LOOKS)
                            continue
                        }
                        if (e.why in listOf("gone", "answer") || _tries > 1) {
                            _address = file.address  // where it led holds no longer: the feed's own address may lead elsewhere now
                        }
                    }
                    _waited += time.monotonic() - began
                    piece = piece.cut(0, maxOf(0, _until - at).toInt())
                    if (_waited >= SLOW_SECONDS) {
                        if (at + len(piece) - _waitedFrom < SLOW_BYTES) {
                            return b("")
                        }
                        _waited = 0.0; _waitedFrom = at
                    }
                    if (piece.isNotEmpty()) {
                        return piece
                    }
                    val wholePart = _answer != null && at == _until && at - _partFrom >= outward.PIECE
                    _hangUp()
                    if (!wholePart && !_failed()) {  // a publisher may send less at a time than it was asked for
                        return b("")
                    }
                }
                return b("")
            }
        }

        /** Until the end, or until there is no more to be had: `at` then says how far it came. */
        fun pieces(): Sequence<ByteArray> = sequence {
            while (at <= end) {
                val piece = _next().cut(0, (end - at + 1).toInt())
                if (piece.isEmpty()) {
                    return@sequence
                }
                at += len(piece)
                if (file.mark.isEmpty()) {
                    _tail = (_tail + piece).cut(-HEAD)
                }
                _gives = time.monotonic()
                yield(piece)
            }
        }

        fun close() {
            _lock.hold {
                _readers.remove(this)
            }
            _turn.hold {
                _hangUp()
            }
        }

        override fun enter(): Reader {
            return this
        }

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }
    }

    /** Podcasts were turned off: nobody gets more of an episode. One that waits for its publisher now ends when that answers. */
    fun endAll() {
        val readers: List<Reader>
        _lock.hold {
            readers = _readers.toList()
        }
        for (r in readers) {
            r.ended = true
            r.letGo(0.0)
        }
    }

    /** All places are taken, or all of those for `outside`: those whose player takes nothing at the moment give theirs. */
    fun _makeRoom(outside: Boolean): Boolean {
        val readers: List<Reader>
        _lock.hold {
            readers = _readers.filter { r -> r.outside || !outside }
        }
        return readers.map { r -> r.letGo(WAITS) }.any { it }  // all of them, not the first one only
    }

    /** Looks after those that are paused, for as long as anybody listens. */
    fun _mind() {
        fun look() {
            while (true) {
                time.sleep(LOOKS)
                val readers: List<Reader>
                _lock.hold {
                    readers = _readers.toList()
                    if (readers.isEmpty()) {
                        _minds = false
                        return
                    }
                }
                for (r in readers) {
                    suppress<OSError> {
                        r.letGo(LET_GO)
                    }
                }
            }
        }

        _lock.hold {
            if (_minds) {
                return
            }
            threading.Thread(target = { look() }, daemon = true, name = "podcast pauses").start()
            _minds = true
        }
    }
}
