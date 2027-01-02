package server

import base.*
import kotlin.math.abs
import server.upnp.*
import server.upnp.device.UpnpError

/**
 * wax-player: music that another wax-player of the house plays
 * Two servers can use the same device (one on a NAS, one on a computer). What the other one plays was "another source" here: no
 * waveform, no meters, no queue. But the device says the address of the file it plays (http://<host>:<port>/media/<id>.<ext>), so
 * the other server can be asked: `follow` gives what it plays there, and `Player.state` shows it as it shows our own.
 *
 * Whose is it: the queue, the listen and the seek stay the other server's. The page's buttons are passed on to it (`tell`), and
 * nothing is counted here. Nothing has to be set up, and the other server needs no new version: these are the page's own requests.
 *
 * Its numbers for tracks are not ours. A track that our library has too is shown as ours (`_ours`): its album opens, it can be liked.
 * One that we do not have gets a number from FOREIGN up, by which its waveform and levels are fetched from its server.
 *
 * What is trusted: the address comes from the device, so it must be of the home network (`_home`), answer /api/hello as a wax-player,
 * and say itself that it plays this very track on this very device. Its answers are read field by field, with a limit on their size. */
object otherserver {
    val FOREIGN = 1_000_000_000_000L  // the first number of a track of the first other server; the second one's start at twice that
    val TIMEOUT = 2.0  // seconds: asked at every poll of the device
    val TELL_TIMEOUT = 20.0  // a command: the other server waits for the device
    var MAX_BYTES = 8 * 1024 * 1024
    val KEEP = 5.0  // seconds what it played is still shown when it does not answer, or is not yet at the device's track
    var QUIET = 10.0  // seconds a server that did not answer is left alone
    val KNOWN = 600.0  // seconds a wax-player is taken for one
    val VERSIONS = 1_000_000_000  // added to the version of its queue: never taken for one of ours
    val FROM = "X-Wax-Relay"  // on what a server asks for its pages: never passed on once more

    // a command, and what goes with it
    val COMMANDS = linkedMapOf(
        "pause" to listOf<String>(),
        "resume" to listOf<String>(),
        "stop" to listOf<String>(),
        "next" to listOf<String>(),
        "previous" to listOf<String>(),
        "repeat" to listOf("mode"),
        "shuffle" to listOf("on"),
        "incognito" to listOf("on"),
        "sleep" to listOf("minutes", "after"),
        "seek" to listOf("position"),
        "queue/remove" to listOf("pos", "entry"),
        "queue/move" to listOf("pos", "to", "entry"),
        "queue/jump" to listOf("pos", "entry"),
        "queue/clear" to listOf<String>(),
    )

    val _lock = threading.Lock()
    val _servers = sharedList<String>()  // the address of each other server seen; its place gives the numbers of its tracks
    val _seen = sharedMap<String, Pair<Boolean, Double>>()  // address -> a wax-player?, until when that holds
    val _covers: OrderedDict<String, String> = OrderedDict()  // cover -> the address of a server that has it
    var MOST_COVERS = 2000

    /** The other server does not answer, or not as a wax-player does. */
    class Away(words: String = "") : Exception(words)

    /** What another server plays on a device. */
    data class Music(

        var base: String,
        var udn: String,
        var track: Dict,  // as it says, with a number of ours or from FOREIGN up
        var ours: Boolean,  // our library has it too
        var playing: Boolean,
        var queue: Dict = dictOf(),  // what Player.state tells of the queue
        var at: Double = 0.0,  // when it said so
    )

    class _NoRedirect : urllib.request.HTTPRedirectHandler() {
        override fun redirectRequest(
            req: urllib.request.Request, fp: http.client.HTTPResponse, code: Int, msg: String, headers: http.client.HTTPMessage, newurl: String,
        ): urllib.request.Request? {
            return null
        }
    }

    val _opener = urllib.request.buildOpener(urllib.request.ProxyHandler(emptyMap()), _NoRedirect())

    /** The address of a computer of the home network; None for anything else. */
    fun _home(host: String): String? {
        var ip: ipaddress.Address
        try {
            ip = ipaddress.ipAddress(host)
        } catch (e: ValueError) {
            try {
                ip = ipaddress.ipAddress(socket.gethostbyname(host))
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
                return null
            }
        }
        val good = ip.version == 4 && ip.isPrivate && !(ip.isLoopback || ip.isLinkLocal || ip.isUnspecified)
        return if (good) str(ip) else null
    }

    /** The host, the port and the track's number in the address of a file of a wax-player. */
    fun _read(uri: String): Triple<String, Int, Long>? {
        try {
            val at = urllib.parse.urlsplit(uri)
            val m = re.fullmatch("""/media/(\d{1,12})\.[a-z0-9]{1,5}""", at.path)
            val hostname = at.hostname
            if (at.scheme != "http" || m == null || hostname.isNullOrEmpty() || at.username != null) {
                return null
            }
            return Triple(hostname, at.port?.takeIf { it != 0 } ?: 80, long(m.group(1)))
        } catch (e: ValueError) {
            return null
        }
    }

    /** The address of a file of a wax-player, whichever it is. */
    fun isFile(uri: String): Boolean {
        return _read(uri) != null
    }

    fun _request(base: String, path: String, udn: String = "", body: Dict? = null, timeout: Double = TIMEOUT): ByteArray {
        val headers = dictOf("User-Agent" to "wax-player", FROM to "1")
        if (udn.isNotEmpty()) {
            headers["X-Wax-Zone"] = udn
        }
        var data: ByteArray? = null
        if (body != null) {
            data = json.dumps(body).encode(); headers["Content-Type"] = "application/json"
        }
        val req = urllib.request.Request(base + path, data = data, headers = headers)
        val got = try {
            with_(_opener.open(req, timeout = timeout)) { r ->
                r.read(MAX_BYTES + 1)
            }!!
        } catch (e: Exception) { if (e !is http.client.HTTPException) throw e  // no answer that can be read: as if there was none
            throw ConnectionError(strerror = traceback.typeName(e))
        }
        if (len(got) > MAX_BYTES) {
            throw ValueError("too long an answer")
        }
        return got
    }

    fun _ask(base: String, path: String, udn: String = ""): Dict {
        val got: Any?
        try {
            got = json.loads(_request(base, path, udn))
        } catch (e: urllib.error.HTTPError) {
            e.close()
            throw Away(str(e))
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is RecursionError) throw e
            throw Away(str(e))
        }
        if (got !is Map<*, *>) {
            throw Away("not an answer of a Wax Player")
        }
        @Suppress("UNCHECKED_CAST") return got as Dict
    }

    fun _isWax(base: String): Boolean {
        val now = time.monotonic()
        var (known, until) = _seen[base] ?: Pair(false, 0.0)
        if (now < until) {
            return known
        }
        try {
            val hello = _ask(base, "/api/hello")
            known = hello["app"] == "wax-player" && eq(hello["api"], 1)
        } catch (e: Away) {
            known = false
        }
        _lock.hold {
            _seen[base] = Pair(known, now + (if (known) KNOWN else QUIET))
            if (known && base !in _servers) {
                _servers.add(base)
            }
        }
        return known
    }

    // ── its words, field by field ─────────────────────────────

    fun _text(d: Dict, key: String): String {
        val v = d[key]
        return if (v is String) v.cut(0, 500) else ""
    }

    fun _number(d: Dict, key: String): Double {
        val v = d[key]
        return if ((v is Number) && 0 <= v.toDouble() && v.toDouble() < 1e12) float(v) else 0.0
    }

    fun _whole(d: Dict, key: String): Long {
        return long(_number(d, key))
    }

    fun _hash(d: Dict): String {
        val v = _text(d, "art_hash")
        return if (re.fullmatch("[0-9a-f]{16}", v) != null) v else ""
    }

    /** None: that server does not know, or is an older one that never says. */
    fun _color(d: Dict): String? {
        val v = d["cover_color"]
        return if ((v is String) && re.fullmatch("(#[0-9a-f]{6})?", v) != null) v else null
    }

    /** A track as Player.state and the queue show one. */
    fun _track(d: Dict): Dict {
        return dictOf(
            "id" to _whole(d, "id"),
            "title" to _text(d, "title"),
            "artist" to _text(d, "artist"),
            "album" to _text(d, "album"),
            "album_id" to _whole(d, "album_id"),
            "disc_no" to _whole(d, "disc_no").takeIf { it != 0L },
            "disc_name" to _text(d, "disc_name"),
            "art_hash" to _hash(d),
            "cover_color" to _color(d),
            "duration" to _number(d, "duration"),
        )
    }

    /** Not in Python. What its file is: "" and 0 when that server does not say, as an older one. Never what ours would be: the same song can be another file there. */
    fun _format(d: Dict): Dict {
        val codec = _text(d, "codec")
        val known = re.fullmatch("[a-z0-9_]{1,20}", codec) != null
        return dictOf("codec" to (if (known) codec else ""), "sample_rate" to (if (known) _whole(d, "sample_rate") else 0L), "bits" to (if (known) _whole(d, "bits") else 0L))
    }

    fun _plain(s: String): String {
        return unicodedata.normalize("NFC", s).casefold().strip()
    }

    /** Their number -> the same track in our library: the same names, and as long. */
    fun _ours(tracks: List<Dict>): Map<Long, Dict> {
        val titles = tracks.flatMap { t -> (listOf(t.str("title")) + listOf("NFC", "NFD").map { f -> unicodedata.normalize(f, t.str("title")) }) }.toSet().sorted()
        val have: MutableMap<Triple<String, String, String>, MutableList<Dict>> = mutableMapOf()
        for (i in 0 until len(titles) step 400) {  // stay under SQLite's variable limit
            val chunk = titles.subList(i, minOf(i + 400, titles.size))
            val marks = List(chunk.size) { "?" }.joinToString(",")
            val rows = database.query(  // its title there may be the file's or one kept by hand (server/tracktitles.py), and so may ours
                "SELECT t.id, t.title, t.edit_title, ${database.ARTIST} AS artist, t.duration, t.album_id, a.title AS album, a.art_hash" +
                " FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.title IN ($marks) OR t.edit_title IN ($marks)", *
                chunk.toTypedArray(), *chunk.toTypedArray(),
            )
            for (r in rows) {
                for (title in setOf(_plain(r.str("title")), _plain((r.remove("edit_title") as String?)?.ifEmpty { null } ?: r.str("title")))) {
                    have.getOrPut(Triple(title, _plain(r.strOrNull("artist") ?: ""), _plain(r.strOrNull("album") ?: ""))) { mutableListOf() }.add(r)
                }
            }
        }
        val found: MutableMap<Long, Dict> = mutableMapOf()
        for (t in tracks) {
            val same = (have[Triple(_plain(t.str("title")), _plain(t.str("artist")), _plain(t.str("album")))] ?: listOf()).filter { r -> abs((r.numOrNull("duration") ?: 0.0) - t.num("duration")) <= 2 }
            if (same.isNotEmpty()) {
                found[t.long("id")] = same.minBy { r -> !eq(r["art_hash"], t["art_hash"]) }  // of two copies, the one with its cover
            }
        }
        return found
    }

    fun _numbered(base: String, track: Dict, same: Dict?): Dict {
        if (!same.isNullOrEmpty()) {
            return dictOf(*track.pairs, "id" to same.long("id"), "album_id" to same.long("album_id"), "art_hash" to (same["art_hash"] or { "" }))
        }
        val first: Long
        _lock.hold {
            first = FOREIGN * (_servers.indexOf(base) + 1)
            if (track.str("art_hash").isNotEmpty()) {
                _covers[track.str("art_hash")] = base
                _covers.moveToEnd(track.str("art_hash"))
                while (len(_covers) > MOST_COVERS) {
                    _covers.popitem(last = false)
                }
            }
        }
        return dictOf(*track.pairs, "id" to first + track.long("id"), "album_id" to first + track.long("album_id"))
    }

    fun _sleep(v: Any?): Dict? {
        if (v !is Map<*, *>) {
            return null
        }
        @Suppress("UNCHECKED_CAST") val said = v as Dict
        val after = if (said["after"] in listOf("track", "album")) said["after"] else null
        val left = if (said["left"] != null) _whole(said, "left") else null
        return if (after != null || left != null) dictOf("after" to after, "left" to left) else null
    }

    // ── what it plays ─────────────────────────────────────────

    /** What another wax-player plays on this device; None when the address is not of one. `before`: the last answer. */
    fun follow(udn: String, uri: String, before: Music?): Music? {
        var before = before
        val read = _read(uri)
        val host = if (read != null) _home(read.first) else null
        if (read == null || host.isNullOrEmpty()) {
            return null
        }
        val base = "http://${s(host)}:${s(read.second)}"; val number = read.third
        if (before == null || before.base != base || before.udn != udn || time.monotonic() - before.at > KEEP) {
            before = null
        }
        if (!_isWax(base)) {
            return before
        }
        val s: Dict
        try {
            s = _ask(base, "/api/player", udn)
        } catch (e: Away) {
            _lock.hold {
                _seen[base] = Pair(false, time.monotonic() + QUIET)
            }
            return before
        }
        val raw = s["track"]
        if (s["zone"] != udn || truthy(s["external"]) || raw !is Map<*, *> || _whole(s.dict("track"), "id") != number) {
            return before  // it asks the device once a second too: soon it is at this track
        }
        val track = _track(s.dict("track"))
        val numbered = dictOf(*_numbered(base, track, _ours(listOf(track))[number]).pairs, *_format(s.dict("track")).pairs)
        return Music(
            base,
            udn,
            numbered,
            numbered.long("id") < FOREIGN, truthy(
            s["playing"]),
            dictOf(
                "index" to _whole(s, "index"),
                "queue_length" to _whole(s, "queue_length"),
                "queue_version" to VERSIONS + _whole(s, "queue_version").mod(VERSIONS),
                "has_next" to truthy(s["has_next"]),
                "has_previous" to truthy(s["has_previous"]),
                "repeat" to (if (s["repeat"] in listOf("off", "all", "one")) s["repeat"] else "off"),
                "shuffle" to truthy(s["shuffle"]),
                "incognito" to truthy(s["incognito"]),
                "sleep" to _sleep(s["sleep"]),
            ),
            time.monotonic(),
        )
    }

    /** The number of a line of its queue, for our pages: never one of ours. 0: it gave none. */
    fun _line(base: String, entry: Long): Long {
        _lock.hold {
            return if (entry != 0L) FOREIGN * (_servers.indexOf(base) + 1) + entry else 0L
        }
    }

    /** What it is told: only what it knows of, and a line by its own number. */
    fun _told(music: Music, command: String, body: Dict): Dict {
        var body = body
        body = COMMANDS.getValue(command).filter { k -> k in body }.associate { k -> k to body[k] }.toMutableMap()
        val entry = nearLong(body["entry"] or { 0 })
        if (entry != 0L) {
            val at = _of(entry)
            if (at == null || at.first != music.base) {  // tapped while another queue was shown: that one's line, not one of its own
                throw UpnpError("this track is no longer in the queue")
            }
            body["entry"] = at.second
        }
        return body
    }

    /** Its queue, as Player.queue_view gives ours. */
    fun queue(music: Music): Dict {
        val q: Dict
        try {
            q = _ask(music.base, "/api/player/queue", music.udn)
        } catch (e: Away) {
            throw UpnpError("the other Wax Player does not answer")
        }
        @Suppress("UNCHECKED_CAST") val raw = if (q["items"] is List<*>) (q["items"] as List<Any?>).filter { i -> i is Map<*, *> }.map { it as Dict } else listOf<Dict>()
        val tracks = raw.map { i -> _track(i) }
        val same = _ours(tracks)
        val items = 
            raw.zip(tracks).map { (i, t) -> dictOf("pos" to _whole(i, "pos"), "entry" to _line(music.base, _whole(i, "entry")), *_numbered(music.base, t, same[t.long("id")]).pairs, "current" to truthy(i["current"])) }
        return dictOf("index" to _whole(q, "index"), "version" to VERSIONS + _whole(q, "version").mod(VERSIONS), "items" to items)
    }

    /** A button of our page, for the server whose music it is. */
    fun tell(music: Music, command: String, body: Dict) {
        var body = body
        if (command !in COMMANDS) {
            throw UpnpError("another Wax Player plays here, with a queue of its own: press Play to play from this one")
        }
        body = _told(music, command, body)
        try {
            _request(music.base, "/api/player/$command", music.udn, body, TELL_TIMEOUT)
        } catch (e: urllib.error.HTTPError) {
            var why = ""
            try {
                with_(e) {
                    val answer = json.loads(e.read(MAX_BYTES))
                    @Suppress("UNCHECKED_CAST")
                    why = if (answer is Map<*, *>) _text(answer as Dict, "error") else ""  // else Python's AttributeError, caught below
                }
            } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is RecursionError && e !is http.client.HTTPException) throw e
                why = ""
            }
            throw UpnpError(why.ifEmpty { "the other Wax Player refused" })
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            throw UpnpError("the other Wax Player does not answer")
        }
    }

    // ── what goes with a track of its library ─────────────────

    fun _of(number: Long): Pair<String, Long>? {
        val which = number.floorDiv(FOREIGN); val track = number.mod(FOREIGN)
        return if (which in 1..len(_servers)) Pair(_servers[which.toInt() - 1], track) else null
    }

    fun waveform(number: Long): Dict? {
        val at = _of(number)
        val got: Dict
        try {
            got = if (at != null) _ask(at.first, "/api/tracks/${s(at.second)}/waveform") else dictOf()
        } catch (e: Away) {
            return null
        }
        val points = got["points"]
        if (points !is List<*> || !points.all { p -> p is Number || p is Boolean }) {
            return null
        }
        return dictOf("duration" to _number(got, "duration"), "points" to points)
    }

    /** For the VU meters. */
    fun levels(number: Long): Dict? {
        val at = _of(number)
        val got: Dict
        try {
            got = if (at != null) _ask(at.first, "/api/tracks/${s(at.second)}/meters") else dictOf()
        } catch (e: Away) {
            return null
        }
        val text = got["levels"]
        if (text !is String || re.fullmatch("[A-Za-z0-9+/]+=*", text) == null) {
            return null
        }
        return dictOf("rate" to _whole(got, "rate"), "duration" to _number(got, "duration"), "frames" to _whole(got, "frames"), "levels" to got["levels"])
    }

    /** A cover that only the other server has: '<hash>-<size>.jpg'. */
    fun cover(name: String): ByteArray? {
        val m = re.fullmatch("""([0-9a-f]{16})-(\d{2,4})\.jpg""", name)
        val base = if (m != null) _lock.hold { _covers[m.group(1)!!] } else null  // the lock: an OrderedDict that others change
        if (base.isNullOrEmpty()) {
            return null
        }
        val data: ByteArray
        try {
            data = _request(base, "/art/$name")
        } catch (e: urllib.error.HTTPError) {
            e.close()
            return null
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return null
        }
        return if (covers.pictureType(data).first == "image/jpeg") data else null
    }
}
