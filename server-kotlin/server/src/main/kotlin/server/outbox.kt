package server

import base.*
import kotlin.math.abs

/**
 * wax-player: what a client tells later (POST /api/outbox)
 * A client may play, like and tag while the server cannot be reached. It writes each thing down as a line with an id of its own,
 * and sends the lines when the server answers again. Each line counts once, however often it is sent: its id is written
 * together with what it changes (u.outbox_seen, in user.db, so a backup always holds the ids of exactly what it holds).
 *
 * The request: {"server", "now", "before", "lines": [...]}, up to 100 lines and 64 KB, the oldest line first (over several requests
 * too: a line whose time cannot be right is put next to the others of its request). `server` is the one of /api/hello that the
 * lines are for, `now` the client's clock as it sends them (seconds since 1970, as every time here). Refused whole: 400, not this shape; 413, too
 * large; 409, for another server. The answer: {"now", "again", "lines": [{"id", "is", "why"?, "now_at"?}]}.
 *
 * A line is a listen, a like, a tag, a place in an episode or a mark in one. It names tracks and albums by path and album key, never by number
 * (an episode has nothing else):
 *   {"id", "what": "listen", "at", "profile", "track", "album"?, "from"?, "ended", "position", "heard", "outcome", "device"?, "title"?, "artist"?,
 *    "album_title"?, "duration"?}: `at`, when the sound began, at the second `from`; `ended`, when it stopped, at `position`; `heard`: seconds of sound.
 *    The texts are for a track that is no longer in the library. Only for music of the client's own queue: what plays through
 *    /api/browser/sync is counted already
 *   {"id", "what": "like", "at", "profile", "kind": "album"|"track", "key", "on"}
 *   {"id", "what": "like", "at", "profile", "kind": "episode", "podcast", "episode", "title", "published", "on"}: an episode, named as in the line "episode"
 *    below. Only for a server whose /api/hello can "episode_likes"
 *   {"id", "what": "tag", "at", "profile", "album", "tag", "on"}
 *   {"id", "what": "episode", "at", "profile", "podcast", "episode", "title", "published", "position", "played"}: how far somebody got in an episode, or
 *    what they said of it by hand (played; or not played, position 0), at the second `at`. An episode has no name but its number, and a server that went back
 *    to a backup may give that one to another: its podcast, and its title or its date, have to be as the server said them. Not for what was
 *    heard in private. Only for a server whose /api/hello can "episode_lines": while podcasts are switched off, the client keeps them
 *   {"id", "what": "bookmark", "at", "profile", "mark", "podcast", "episode", "title", "published", "position", "color"?, "comment"?}, or with "mark"
 *    and "gone": true and nothing else about it: a mark in an episode (server/podcastmarks.py), `mark` its id. Each names the whole place: they may come in any
 *    order. Only for a server whose /api/hello can "bookmarks"
 * The answer says for each line, in the same order: taken, known (this id was here already), older (something later was said about it:
 * nothing to change), or refused with `why`: profile (it is gone: never given to another), full (all the tags or marks there can be),
 * unknown (a newer client's line), episode (it is not there, or this profile does not follow its podcast), off (podcasts are switched off: keep it),
 * line (it makes no sense). A refused line leaves no trace. "now_at": the name it goes by now;
 * an album that is a disc of a set now goes by the set's.
 *
 * `before` is the last line the client had an answer for that was not refused. A server that does not know it went back to a backup
 * and says "again": true, and the client sends what it kept. */
object outbox {
    val OUTBOX_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.outbox_seen (
    id      TEXT PRIMARY KEY,
    seen_at REAL NOT NULL
) WITHOUT ROWID;
"""

    var MOST = 100  // lines in one request
    val ID_RE = re.compile("[A-Za-z0-9_-]{16,64}")
    val CLOCK_OFF = 5.0  // seconds a client's clock may differ before its times are corrected
    var FIRST = 1796083200.0  // 1 December 2026, before there was any of this: an earlier date is a clock that was never set
    val JUST_BEFORE = 0.0001  // seconds, between lines whose times cannot be right: they keep their order
    var LONGEST = 86400.0  // seconds of one listen
    val PAUSES = 4 * 3600.0  // the pauses of one listen, at most: longer, and the clock was set right during it
    val STRETCH = 120.0  // seconds between two places of an episode that plays, at most; and how long ago the last one may be
    val FASTEST = 3.0  // times as fast as it was spoken
    val NAME = 4096
    val TEXT = 500

    class OutboxError(message: String, status: Int = 400) : ValueError(message) {
        var status = status
    }

    class _Refused(words: String = "") : Exception(words)

    /** The answer to a client that sends its lines. `only`: the one profile they may be of, for who signed in from outside. */
    fun take(body: Dict, only: String = ""): Dict {
        val lines = body["lines"]; val before = body["before"]; val server = body["server"]
        val sent = _number(body["now"])
        if (lines !is List<*> || sent == null || server !is String || !(before == null || (before is String))) {
            throw OutboxError("send server, now, before and lines")
        }
        if (len(lines) > MOST) {
            throw OutboxError("$MOST lines at most", 413)
        }
        if (server != database.serverId()) {
            throw OutboxError("these lines are for another server", 409)
        }
        val now = time.time()
        val off = now - sent
        val batch = _Batch(now, if (abs(off) > CLOCK_OFF) off else 0.0)
        val again: Boolean
        val answers: List<Dict>
        database.lock().hold {
            val c = database.conn()
            try {
                again = before != null && !_seen(c, before)
                answers = lines.zip(batch.times(lines)).map { (line, at) -> batch.line(c, line, at, only) }
                c.commit()
            } catch (e: Throwable) {
                c.rollback()
                throw e
            }
            for ((who, kind, key, on) in batch.said) {
                userdata.say(c, who, kind, key, on)
            }
        }
        if (batch.listens != 0) {
            history.prune()
        }
        if (only.isEmpty()) {
            _outlines(batch.places, now)
        }
        return dictOf("now" to now, "again" to again, "lines" to answers)
    }

    // The episodes that clients play by themselves: (who, the episode) -> where and when this stretch of playing began, and where and when it was last.
    // The server sees only the places it is told, now and then, while one plays.
    var _plays: MutableMap<Pair<String, Long>, _Play> = sharedMap()

    data class _Play(val begun: Double, val since: Double, val was: Double, val last: Double)

    data class _Place(val who: String, val number: Long, val at: Double, val position: Double)

    data class _Said(val who: String, val kind: String, val key: String, val on: Boolean)

    /** An episode that a client at home has played for as long as one that the server plays gets its waveform and levels too
     * (server/episodewave.py), under the same rules. A place alone says nothing: it may have been set by hand, or told days later. */
    fun _outlines(places: List<_Place>, now: Double) {
        for ((who, number, at, position) in places) {
            var (begun, since, was, last) = _plays.pop(Pair(who, number), _Play(position, at, position, at))
            if (!(at - last in 0.0..STRETCH && position - was in 0.0..(at - last) * FASTEST + 5)) {
                begun = position; since = at; was = position  // paused for long, or moved
            }
            _plays[Pair(who, number)] = _Play(begun, since, position, at)
            for (old in _plays.keys.toList().cut(0, -20)) {
                _plays.pop(old, null)
            }
            if (position == was || now - at > STRETCH) {
                continue
            }
            episodeahead.clientPlays()
            if (minOf(position - begun, at - since) >= episodewave.WAITS && !truthy(profiles.setting("incognito", who))) {
                suppress<sqlite3.Error> {  // the lines are taken
                    episodewave.want(number, who)
                }
            }
        }
    }

    fun _seen(c: sqlite3.Connection, lineId: String): Boolean {
        return c.execute("SELECT 1 FROM u.outbox_seen WHERE id = ?", lineId).fetchone() != null
    }

    fun _number(v: Any?): Double? {
        return if (v is Number && abs(v.toDouble()) < 1e12 && math.isfinite(v)) float(v) else null
    }

    fun _needNumber(v: Any?, most: Double = 1e12): Double {
        val n = _number(v)
        if (n == null || n < 0) {
            throw _Refused("line")
        }
        return minOf(n, most)
    }

    fun _name(v: Any?): String {
        if (v !is String || v.isEmpty() || len(v) > NAME || "\u0000" in v || !_writable(v)) {
            throw _Refused("line")
        }
        return v
    }

    fun _writable(v: String): Boolean {
        try {
            v.encode("utf-8")
        } catch (e: UnicodeError) {  // half of a character: SQLite cannot keep it
            return false
        }
        return true
    }

    fun _text(v: Any?): String {
        return if ((v is String) && _writable(v)) " ".join(v.split()).cut(0, TEXT) else ""
    }

    fun _once(names: Iterable<String>): List<String> {
        return names.distinct()
    }

    /** The lines of one request, inside the database's lock. */
    class _Batch(now: Double, off: Double) {
        var now = now; var off = off
        var said: MutableList<_Said> = mutableListOf()  // likes for the open pages, once they are written
        var listens = 0
        var places: MutableList<_Place> = mutableListOf()  // of episodes: who, which, when, how far
        var _spellings: MutableMap<String, MutableMap<String, MutableList<String>>> = mutableMapOf()

        /** When each line was written, by the server's clock: a like's or a tag's `at`, a listen's end. The client sends them in the
         * order it wrote them, so one whose time cannot be right (a clock never set, or later than now), or is the next one's too, was just before the next. */
        fun times(lines: List<Any?>): List<Double> {
            val out = mutableListOf<Double>(); var after = now + JUST_BEFORE; var said: Double? = null
            for (line in lines.reversed()) {
                var t = if (line is Map<*, *>) _number(line[if (line["what"] == "listen") "ended" else "at"]) else null
                if (t != null) {
                    val same = t == said; said = t
                    t += off
                    after = if (t in FIRST..now && !same) t else after - JUST_BEFORE
                }
                out.add(minOf(after, now))
            }
            return out.reversed()
        }

        fun line(c: sqlite3.Connection, line: Any?, at: Double, only: String = ""): Dict {
            val lineId = if (line is Map<*, *>) line["id"] else null
            if (lineId !is String || ID_RE.fullmatch(lineId) == null) {
                return dictOf("id" to (if (lineId is String && _writable(lineId)) lineId else ""), "is" to "refused", "why" to "line")
            }
            if (_seen(c, lineId)) {
                return dictOf("id" to lineId, "is" to "known")
            }
            val (taken, was, names) = try {
                // everything that can be wrong with a line is found before its first write
                val how = mapOf("listen" to ::_listen, "like" to ::_like, "tag" to ::_tag, "episode" to ::_episode, "bookmark" to ::_bookmark)[
                    str((line as Dict)["what"])]
                if (how == null) {
                    throw _Refused(if (line["what"] is String) "unknown" else "line")
                }
                val who = line["profile"]
                if (who !is String) {
                    throw _Refused("line")
                }
                if (!profiles.exists(who) || only.isNotEmpty() && who != only) {
                    throw _Refused("profile")
                }
                how(c, line, who, at)
            } catch (e: _Refused) {
                return dictOf("id" to lineId, "is" to "refused", "why" to str(e))
            }
            c.execute("INSERT INTO u.outbox_seen (id, seen_at) VALUES (?, ?)", lineId, now)
            val answer = dictOf("id" to lineId, "is" to (if (taken) "taken" else "older"))
            if (len(names) == 1 && names[0] != was) {
                answer["now_at"] = names[0]
            }
            return answer
        }

        // ── the five kinds: (changed something, the name given, the names it goes by now) ──

        fun _like(c: sqlite3.Connection, line: Dict, who: String, at: Double): Triple<Boolean, String, List<String>> {
            _needNumber(line["at"])
            if (line["kind"] == "episode") {
                return _likeEpisode(c, line, who, at)
            }
            val kind = line["kind"]; val key = _name(line["key"]); val on = line["on"]
            if (kind !is String || kind !in listOf("album", "track") || on !is Boolean) {
                throw _Refused("line")
            }
            if (kind == "track") {
                val names = _names(c, kind, key, at)
                val taken = names.filter { k -> userdata.likeAt(c, who, kind, k, on, at) }
                said += taken.map { k -> _Said(who, kind, k, on) }
                return Triple(taken.isNotEmpty(), key, names)
            }
            var taken = false
            val albums = _albums(c, key, at)
            for ((name, shown, follow) in albums) {
                if (userdata.likeAt(c, who, kind, name, on, at)) {
                    taken = true
                    said += (if (follow != null) follow(who, on, "") else shown).map { k -> _Said(who, kind, k, on) }
                }
            }
            return Triple(taken, key, _once(albums.flatMap { (_name, shown, _follow) -> shown }))
        }

        fun _likeEpisode(c: sqlite3.Connection, line: Dict, who: String, at: Double): Triple<Boolean, String, List<String>> {
            if (!podcasts.ready()) {
                throw _Refused("off")
            }
            val on = line["on"]
            if (on !is Boolean) {
                throw _Refused("line")
            }
            val there = podcasts.saidLater(c, who, line["podcast"], line["episode"], line["title"], line["published"], ended = !on)
            if (there == null) {
                throw _Refused("episode")
            }
            val taken = podcasts.likeAt(c, who, there, on, at)
            if (taken) {
                said.add(_Said(who, "episode", str(line["episode"]), on))
            }
            return Triple(taken, "", listOf())
        }

        fun _bookmark(c: sqlite3.Connection, line: Dict, who: String, at: Double): Triple<Boolean, String, List<String>> {
            _needNumber(line["at"])
            try {
                return Triple(podcastmarks.saidLater(c, who, line, at), "", listOf())
            } catch (e: podcasts.Off) {
                throw _Refused("off")
            } catch (e: podcasts.NotHere) {
                throw _Refused("episode")
            } catch (e: podcastmarks.Full) {
                throw _Refused("full")
            } catch (e: ValueError) {
                throw _Refused("line")
            }
        }

        fun _tag(c: sqlite3.Connection, line: Dict, who: String, at: Double): Triple<Boolean, String, List<String>> {
            _needNumber(line["at"])
            val key = _name(line["album"]); val on = line["on"]; val tag_ = line["tag"]
            val tag = if (tag_ is String && _writable(tag_)) userdata.cleanTag(tag_) else ""
            if (tag.isEmpty() || on !is Boolean) {
                throw _Refused("line")
            }
            val albums = _albums(c, key, at)
            if (on && !albums.any { (name, _shown, _follow) -> userdata.tagFits(c, name, tag, at) }) {
                throw _Refused("full")
            }
            var taken = false
            for ((name, _shown, follow) in albums) {
                if (userdata.tagAt(c, who, name, tag, on, at)) {
                    taken = true
                    if (follow != null) {
                        follow(who, on, tag)
                    }
                }
            }
            return Triple(taken, key, _once(albums.flatMap { (_name, shown, _follow) -> shown }))
        }

        fun _listen(c: sqlite3.Connection, line: Dict, who: String, at: Double): Triple<Boolean, String, List<String>> {
            val path = _name(line["track"]); val outcome = line["outcome"]
            if (outcome !is String || outcome !in listOf("finished", "skipped", "stopped")) {
                throw _Refused("line")
            }
            val heard = _needNumber(line["heard"], LONGEST); val position = _needNumber(line["position"], LONGEST)
            val start = _needNumber(line.get("from", 0), LONGEST)
            val first = _needNumber(line["at"]); var length = _needNumber(line["ended"]) - _needNumber(line["at"])
            if (first + off < FIRST || !(length in heard..heard + PAUSES)) {
                length = heard  // the clock was set during it: what was heard is what is known
            }
            val ended = at; val began = at - length
            val album = line["album"]
            val names = _names(c, "track", path, began)
            val albums = if (truthy(album)) _names(c, "album", _name(album), began) else listOf("")
            val told = dictOf(
                "path" to names[0],
                "key" to albums[0],
                "title" to (_text(line["title"]) or { path.rpartition("/").third }),
                "artist" to _text(line["artist"]),
                "album" to _text(line["album_title"]),
                "duration" to maxOf(0.0, _number(line["duration"]) or { 0.0 }),
            )
            history.addListen(c, told, who, began, ended, start, position, heard, outcome, _text(line["device"]))
            listens += 1
            return Triple(true, path, names.cut(0, 1))
        }

        fun _episode(c: sqlite3.Connection, line: Dict, who: String, at: Double): Triple<Boolean, String, List<String>> {
            if (!podcasts.ready()) {
                throw _Refused("off")
            }
            _needNumber(line["at"])
            val position = _needNumber(line["position"], podcasts.LONGEST); val played = line["played"]
            if (played !is Boolean) {
                throw _Refused("line")
            }
            val there = podcasts.saidLater(c, who, line["podcast"], line["episode"], line["title"], line["published"])
            if (there == null) {
                throw _Refused("episode")
            }
            if (played || position >= podcasts.HEARD) {  // by hand or by ear: a line does not say which
                podcasts.heard(c, who, line.long("podcast"), at)
            }
            val taken = podcasts.placeAt(c, who, there, position, played, at)
            if (taken && !played) {
                places.add(_Place(who, line.long("episode"), at, position))
            }
            return Triple(taken, "", listOf())
        }

        // ── what it is called now ──

        /** The names a track or an album goes by now, of one that was called `name` at that time: several when an album was
         * split since. One found nowhere keeps its name, as the data of an album that is away does; if a scan finds it
         * in another folder later, it goes along (server/moved.py). */
        fun _names(c: sqlite3.Connection, kind: String, name: String, at: Double): List<String> {
            val olds = c.execute("SELECT new, at FROM u.old_names WHERE kind = ? AND old = ? ORDER BY new", kind, name).fetchall()
            val later = olds.filter { r -> r.num("at") > at }
            val names: List<String>
            if (later.isNotEmpty()) {  // given up after that, the first time: whatever has had this name since is something else
                names = later.filter { r -> r.num("at") == later.minOf { x -> x.num("at") } }.map { r -> r.str("new") }
            } else if (_here(c, kind, name) || olds.isEmpty()) {
                names = listOf(name)
            } else {
                names = olds.filter { r -> r.num("at") == olds.maxOf { x -> x.num("at") } }.map { r -> r.str("new") }
            }
            return names.map { n -> if (_here(c, kind, n)) n else _spelled(c, kind, n) }
        }

        fun _here(c: sqlite3.Connection, kind: String, name: String): Boolean {
            if (kind == "track") {
                return c.execute("SELECT 1 FROM tracks WHERE path = ?", name).fetchone() != null
            }
            return c.execute("SELECT 1 FROM albums WHERE key = ? UNION ALL SELECT 1 FROM tracks WHERE home_key = ? LIMIT 1", name, name).fetchone() != null
        }

        /** The albums that a like or a tag of `key` is written on: (the key, the ones the page shows for it, what has to follow). A disc
         * of a set the owner made is shown as the set, which has a like and tags of its own: said after the set was made, it is for the
         * set; said before, it is the disc's, and the set follows. The other way round for a set that was taken apart since. */
        fun _albums(c: sqlite3.Connection, key: String, at: Double): List<Triple<String, List<String>, ((String, Boolean, String) -> List<String>)?>> {
            val out: MutableList<Triple<String, List<String>, ((String, Boolean, String) -> List<String>)?>> = mutableListOf()
            for (name in _names(c, "album", key, at)) {
                val apart = albumsets.setApart(c, name)
                if (apart != null && at < apart.num("ungrouped")) {
                    out.add(Triple(name, albumsets.discsOf(c, apart), { who, on, tag -> albumsets.apartChanged(c, apart, who, on, tag) }))
                    continue
                }
                for (album in if (apart != null) albumsets.discsOf(c, apart) else listOf(name)) {
                    val r = c.execute("SELECT a.key FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.home_key = ? LIMIT 1", album).fetchone()
                    val shown = if (r != null) r.str("key") else album
                    val made = if (shown != album) albumsets.setOfDisc(c, album) else null
                    if (made != null && at < made.num("created")) {
                        out.add(Triple(album, listOf(shown), { who, on, tag -> if (albumsets.discChanged(c, made, who, on, tag)) listOf(shown) else listOf() }))
                    } else {
                        out.add(Triple(shown, listOf(shown), null))
                    }
                }
            }
            return out
        }

        /** The library's spelling of the same name (accents, server/spelling.py). All the names are read once for a request. */
        fun _spelled(c: sqlite3.Connection, kind: String, name: String): String {
            if (kind !in _spellings) {
                val sql = if (kind == "track") "SELECT path FROM tracks" else "SELECT key FROM albums UNION SELECT home_key FROM tracks"
                val forms: MutableMap<String, MutableList<String>> = mutableMapOf(); _spellings[kind] = forms
                for ((n) in c.execute(sql).fetchall()) {
                    forms.getOrPut(spelling.same(n as String)) { mutableListOf() }.add(n)
                }
            }
            val found = _spellings.getValue(kind).get(spelling.same(name), mutableListOf())
            return if (len(found) == 1) found[0] else name
        }
    }
}
