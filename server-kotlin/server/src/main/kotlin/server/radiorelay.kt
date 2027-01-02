package server

import base.*

/** Not in Python. A radio station, passed on while somebody at home listens to it (server/radio.kt knows the stations).
 *
 * The sound comes through server/outward.kt and goes on at once. Nothing is written anywhere: what stands in memory is the last KEPT seconds, so that a device has
 * something to begin with and a short stop of the line is not heard.
 *
 * - One line to a station, however many rooms play it, and LINES at most in all. It closes LINGER seconds after the last one has gone.
 * - Only MP3 and AAC, by what the bytes are (radiosound.kt), from the first whole frame on. An answer with a length is a file and no station.
 * - A line that breaks is called again, from the address that was added and only while somebody listens: after a second, two, four ..., for GIVE_UP seconds.
 * - A room that takes less than the station sends loses sound; it never makes this larger, and holds nobody up.
 * - What the station calls its songs is cut out of the sound and kept as `title`: text of a stranger.
 * - No address and no name is in an error, in the log or in the debug access. */
object radiorelay {
    val LINES = 2  // stations at once
    val LISTENERS = 8  // of one station
    val KEPT = 5.0  // seconds
    val LEAST_KEPT = 65_536  // bytes: a slow station's five seconds are too few for some devices
    var LINGER = 10.0
    var NOTHING = 2.0  // seconds
    var WAITS = listOf(1.0, 2.0, 4.0, 8.0, 16.0, 30.0)
    var GIVE_UP = 300.0
    var PLAYED = 30.0  // seconds of sound, before a break counts as a new one: a station that gives a little each time is called less and less often
    val FASTEST = 1_000_000  // bytes a second, on average over FAST_SECONDS: stations send more at the beginning
    val FAST_SECONDS = 10.0
    val TITLE_EVERY = 5.0  // seconds between two titles that are told
    val LIST = 65_536  // bytes of a file that only holds the address
    val STEP = 4096  // bytes more, before the beginning of a stream is looked at again
    val ASKS = mapOf<String, String?>("Icy-MetaData" to "1")

    /** Why it does not play; one of these words and nothing else. */
    val WHY = mapOf(
        "address" to "Only addresses that begin with https and have no number after the name can be played.",
        "page" to "This is a web page, not a stream. Look for the address of the stream on it.",
        "nothing" to "The station does not answer. Try again later.",
        "kind" to "This kind of stream does not play here. MP3 and AAC do.",
        "refused" to "The station does not allow it from here.",
        "busy" to "Two stations play already. Stop one first.",
    )

    class Failed(val why: String) : Exception(WHY.getValue(why))

    /** outward's words in ours. */
    fun _failed(e: outward.Refused): Failed {
        return Failed(if (e.status in listOf(401, 402, 403, 407, 451)) "refused" else if (e.why == "big") "kind" else if (e.why in listOf("address", "busy")) e.why else "nothing")
    }

    fun _looksLikeAPage(type: String, head: ByteArray): Boolean {
        return type.startsWith("text/html") || re.match("""\s*<(?:!doctype|html|head|\?xml)""", head.cut(0, 200).decode("latin-1"), re.IGNORECASE) != null
    }

    /** The bytes of an answer as sound: without its titles, from the first whole frame on. */
    class Stream(val answer: outward.Answer) {
        val titles: radiosound.Titles?
        lateinit var sound: radiosound.Sound
        var _first = b("")

        init {
            if (answer.status != 200 || answer.headers["Content-Length"] != null || answer.headers["Content-Range"] != null) {
                throw Failed("kind")  // a file: "once more after a break" would fetch it round and round
            }
            val every = radiosound.every(answer.headers["icy-metaint"]) ?: throw Failed("kind")
            titles = if (every > 0) radiosound.Titles(every) else null
        }

        fun _next(): ByteArray {
            val piece = answer.read()
            if (piece.isEmpty()) {
                throw outward.Refused("broken")
            }
            return titles?.sound(piece) ?: piece
        }

        /** What it is. Failed: no sound that is passed on. */
        fun look(): radiosound.Sound {
            var head = b("")
            val until = time.monotonic() + outward.LIVE.seconds
            var looked = 0
            while (true) {
                head += _next()
                if (len(head) < looked + STEP && len(head) < radiosound.LOOK && time.monotonic() <= until) {
                    continue  // not after every small piece: each look is at all of it
                }
                looked = len(head)
                val found = radiosound.of(head)
                if (found != null) {
                    sound = found
                    _first = head.cut(found.at)
                    return found
                }
                if (len(head) >= radiosound.LOOK || time.monotonic() > until) {
                    throw Failed(if (_looksLikeAPage(answer.headers["Content-Type"] or { "" }, head)) "page" else "kind")
                }
            }
        }

        /** The next of its sound; "" when there was only a title in it. */
        fun read(): ByteArray {
            val first = _first
            if (first.isNotEmpty()) {
                _first = b("")
                return first
            }
            return _next()
        }
    }

    // ── one that is to be added ───────────────────────────────

    data class Found(val address: String, val name: String, val sound: radiosound.Sound)

    /** The first address in a playlist file (.m3u, .pls); null: there is none. HLS, a list of small pieces, is Failed. */
    fun _listed(data: ByteArray): String? {
        val lines = data.decode("utf-8", errors = "replace").splitlines().map { l -> l.strip().removePrefix("\uFEFF") }
        if (lines.any { l -> l.startsWith("#EXT-X-") }) {
            throw Failed("kind")
        }
        for (l in lines) {
            val said = re.fullmatch("""(?:File[0-9]{1,3}\s*=\s*)?(https?://\S+)""", l, re.IGNORECASE)
            if (said != null) {
                return said.group(1)
            }
        }
        return null
    }

    fun _isList(type: String, address: String): Boolean {
        return re.match("(?:audio|application)/(?:x-)?(?:mpegurl|scpls|vnd\\.apple\\.mpegurl|pls\\+xml)", type, re.IGNORECASE) != null ||
            re.search("""\.(?:m3u8?|pls)(?:\?|$)""", address, re.IGNORECASE) != null
    }

    /** Asks the station what it is. Failed, or what is to be kept: its own address, never that of a list that led there. */
    fun look(address: String, inAList: Boolean = false): Found {
        try {
            val led = with_(outward.open(address, outward.TRIED_STATION, ASKS)) { answer ->
                val type = (answer.headers["Content-Type"] or { "" }).strip().lower()
                if (_isList(type, address)) {
                    if (inAList) {
                        throw Failed("kind")
                    }
                    var data = b("")
                    while (len(data) < LIST) {
                        val piece = answer.read()
                        if (piece.isEmpty()) break
                        data += piece
                    }
                    _listed(data.cut(0, LIST)) ?: throw Failed(if (_looksLikeAPage(type, data)) "page" else "kind")
                } else {
                    if (type.startsWith("text/html")) {
                        throw Failed("page")
                    }
                    return Found(_secured(address), radiosound.clean(radiosound.letters((answer.headers["icy-name"] or { "" }).encode("latin-1", errors = "replace"))), Stream(answer).look())
                }
            }
            return look(led!!, inAList = true)
        } catch (e: outward.Refused) {
            throw _failed(e)
        }
    }

    /** As it is asked from now on: by https, whatever was typed. */
    fun _secured(address: String): String {
        return if (address.cut(0, 7).lower() == "http://") "https://" + address.cut(7) else address
    }

    // ── one that plays ────────────────────────────────────────

    val _lock = threading.Lock()
    var _lines: MutableMap<Long, Line> = mutableMapOf()  // a station's number -> its line

    /** The line to one station, with a thread that reads it. `kind`: what it was when it was added: a device was told so. */
    class Line(val number: Long, val address: String, val kind: String, kbps: Int) {
        val most = maxOf(LEAST_KEPT, (kbps * 125 * KEPT).toInt())
        val _has = threading.Condition()
        var _pieces = ArrayDeque<ByteArray>()
        var _from = 0L  // the number of the first piece that is here
        var _size = 0
        val _rooms: MutableList<Listener> = mutableListOf()  // who listens
        val _listeners get() = _rooms.size
        var _alone = time.monotonic()  // since when nobody listens
        @Volatile var ended = false
        @Volatile var why = ""  // one of WHY, when it ended by itself
        @Volatile var title = ""
        var _toldAt = -TITLE_EVERY

        fun _wanted(): Boolean = _has.hold { !ended && (_listeners > 0 || time.monotonic() - _alone < LINGER) }

        fun _add(piece: ByteArray) {
            _has.hold {
                _pieces.addLast(piece)
                _size += len(piece)
                while (_size > most && _pieces.size > 1) {
                    _size -= len(_pieces.removeFirst())
                    _from += 1
                }
                _has.notifyAll()
            }
        }

        fun _tell(said: String) {
            val now = time.monotonic()
            if (said != title && now - _toldAt >= TITLE_EVERY) {  // one that comes too soon is told with a later piece
                title = said; _toldAt = now
            }
        }

        /** Until it breaks, or nobody wants it any more. */
        fun _read() {
            with_(outward.open(address, outward.LIVE, ASKS)) { answer ->
                val stream = Stream(answer)
                if (stream.look().kind != kind) {
                    throw Failed("kind")
                }
                var began = time.monotonic(); var come = 0L
                while (_wanted()) {
                    val piece = stream.read()
                    if (piece.isNotEmpty()) {
                        _add(piece)
                        come += len(piece)
                    }
                    _tell(stream.titles?.title ?: "")
                    val now = time.monotonic()
                    if (come > FASTEST * FAST_SECONDS) {
                        throw Failed("kind")  // that is no radio
                    }
                    if (now - began >= FAST_SECONDS) {
                        began = now; come = 0
                    }
                }
            }
        }

        fun _run() {
            var tries = 0; var broken: Double? = null
            try {
                while (_wanted()) {
                    val called = time.monotonic()
                    try {
                        _read()
                    } catch (e: outward.Refused) {
                        if (time.monotonic() - called >= PLAYED) {  // it played meanwhile
                            tries = 0; broken = null
                        }
                        val now = time.monotonic()
                        broken = broken ?: now
                        why = _failed(e).why
                        if (why == "refused" || now - broken >= GIVE_UP) {
                            return
                        }
                        val until = now + WAITS[minOf(tries, WAITS.size - 1)]
                        tries += 1
                        while (_wanted() && time.monotonic() < until) {
                            time.sleep(0.1)
                        }
                        why = ""
                    }
                }
            } catch (e: Failed) {
                why = e.why
            } catch (e: Throwable) { if (e is BaseException) throw e
                why = "nothing"
                print("  radio: a station ended with ${e::class.simpleName}", flush = true)  // never its words: an address may be in them
            } finally {
                _lock.hold {
                    if (_lines[number] === this) _lines.remove(number)
                }
                _has.hold {
                    ended = true
                    _pieces.clear()
                    _has.notifyAll()
                }
            }
        }
    }

    /** What one room gets: pieces of sound, from a whole frame on. To be closed. */
    class Listener(val line: Line) : With<Listener> {
        var _at = -1L  // the number of the next piece; -1: nothing was given yet
        var _closed = false
        var _got = time.monotonic()  // when it was given something last

        init {
            line._has.hold { line._rooms.add(this) }
        }

        /** The next piece; "" when the radio is over. One that was too slow goes on with the oldest that is here. */
        fun next(): ByteArray {
            while (true) {
                return soon() ?: continue
            }
        }

        /** The same; null when nothing came for NOTHING seconds, so that whoever asks can look whether anybody still listens. */
        fun soon(): ByteArray? {
            line._has.hold {
                if (!line._has.waitFor({ line.ended || _closed || line._pieces.isNotEmpty() && _at < line._from + line._pieces.size }, timeout = NOTHING)) {
                    return null
                }
                if (line.ended || _closed) {
                    return b("")
                }
                _got = time.monotonic()
                if (_at < 0) {  // all that is here at once: a device plays sooner then
                    _at = line._from + line._pieces.size
                    val all = b("").join(line._pieces)
                    return all.cut(radiosound.of(all)?.at ?: 0)
                }
                _at = maxOf(_at, line._from) + 1
                return line._pieces[(_at - 1 - line._from).toInt()]
            }
        }

        fun close() {
            line._has.hold {
                if (!_closed) {
                    _closed = true
                    line._rooms.remove(this)
                    line._alone = time.monotonic()
                }
            }
        }

        override fun enter(): Listener = this

        override fun exit(error: Throwable?): Boolean {
            close()
            return false
        }
    }

    /** Listens to a station; its line is opened when there is none. Failed: two others play. */
    fun listen(number: Long, address: String, kind: String, kbps: Int): Listener {
        _lock.hold {
            val there = _lines[number]
            if (there != null && there.address == address && !there.ended) {
                there._has.hold {
                    if (!there.ended) {
                        if (there._listeners >= LISTENERS) {
                            there._rooms.minBy { l -> l._got }.close()  // mostly an old line of a device that came again: no room is locked out by those
                            there._has.notifyAll()
                        }
                        return Listener(there)
                    }
                }
            }
            if (there == null && _lines.size >= LINES) {
                _lines.values.firstOrNull { l -> l._has.hold { l._listeners == 0 } }?.ended = true  // it only lingers
                if (_lines.values.count { l -> !l.ended } >= LINES) {
                    throw Failed("busy")
                }
            }
            there?.ended = true  // another address now
            val line = Line(number, address, kind, kbps)
            val first = Listener(line)  // before its thread looks whether anybody listens
            _lines[number] = line
            threading.Thread(target = { line._run() }, daemon = true, name = "radio").start()
            return first
        }
    }

    /** What the station says that it plays now, "" when it says nothing; and why it ended, "" while it plays or when nobody listens. */
    fun title(number: Long): String = _lock.hold { _lines[number] }?.title ?: ""

    /** Radio was turned off, or the station taken away: nobody gets more of it. */
    fun end(number: Long? = null) {
        val lines = _lock.hold { _lines.values.filter { l -> number == null || l.number == number } }
        for (l in lines) {
            l._has.hold {
                l.ended = true
                l._has.notifyAll()
            }
        }
    }
}
