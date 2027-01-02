package server

import base.*

/**
 * wax-player: the outline of an episode, for its seek bar, and its sound levels, for the VU meters
 * What plays comes only as fast as it is heard (server/podcastrelay.py), and an outline needs all of the sound. So the first time an episode
 * plays at home, the whole of it is fetched once more, into a file of ours. ffmpeg reads that file twice, for the outline and then for the levels
 * (server/episodelevels.py), and the file goes.
 *
 * - The player asks for one (`want`), after WAITS seconds of an episode that somebody plays at home who follows it, never in private listening:
 *   the outline is seen by the others. A page that asks for the outline is given what is here, and starts nothing.
 * - Or a client at home that plays one by itself, as it tells how far it is (server/outbox.py): under the same rules, with the file that it gets here.
 * - Or server/episodeahead.py, for a new episode that nobody has played yet, by rules of its own (`ahead`): it gives way to any play, and leaves no
 *   trace that a play would have to wait for.
 * - One at a time. Whoever plays asks again with each look at the device, so the next one starts when there is room, and one that no longer plays is
 *   not fetched. DAY bytes in a day at most, and one that failed waits for AGAIN, also when the server starts anew meanwhile
 *   (less at first when it was the publisher that did not answer: `_rest`). One that an orderly
 *   stop has cut off, as for an update, waits for SOON only: nothing was wrong with it.
 * - It must be the file that plays, by its place and its size, whole: another one can have other advertising in it, and other lengths. A line that breaks
 *   is taken up where it broke (GO_ON), when the publisher can name the version it sends.
 * - It comes in by the one way out (server/outward.py). ffmpeg never gets an address. An MP3 or AAC file, or an MP4 with its index in front, is read
 *   for the outline while it comes (`_Meanwhile`), when the publisher says that it has the size of the one that plays: we hand its bytes on, and the fetch
 *   never waits for ffmpeg.
 *   The part so far is in memory, for the page of the person it is made for, at home. Kept is only what comes of a whole file, all of it handed on,
 *   with ffmpeg at a good end: else the whole file is measured. So is every other kind, one made ahead of time, and the levels of all. A stranger made it:
 *   ffmpeg is told what it is, by its first bytes, and may open nothing else, read no list of other files, and decode a few kinds of sound only. It has a small
 *   environment, an end to its time, and the lowest priority. Nothing it says is kept but POINTS numbers.
 * - The outline is kept before the levels are begun, and stays when they fail. One without levels, from before there were any or as they were
 *   pruned, is fetched for again under the same rules: `due` says from when on. What the file itself is to blame for is not tried again.
 * - The outline is in library.db under a hash of the feed and the episode's own key there: numbers can be given anew once a backup was put back. */
object episodewave {
    val log = logging.getLogger("wax-player")

    var WAITS = 30.0  // seconds an episode has played: who looks for one through twenty of them fetches none
    var AGAIN = 86_400.0  // seconds before one that failed is tried again
    val FIRST_REST = 3600.0  // the same the first time that a publisher did not answer: see `_rest`
    val AHEAD_KINDS = listOf("audio/mpeg", "audio/aac", "audio/mp4")  // what a file may be that comes without anybody having asked for it
    val MEMORY = 100_000_000  // bytes, the largest piece that ffmpeg may ask for at once
    val SOON = 600.0  // when it was us who had no room
    var DAY = 3_000_000_000L  // bytes in 24 hours
    var PACE = 500_000.0  // bytes a second at most: what plays comes over the same line. The largest then takes 20 minutes
    var SPARE = 3  // the disk has room for so many of them
    var LOOKS = 16_000_000  // bytes between two looks at the disk
    val SLICE = 0.5  // seconds of sound that ffmpeg measures at once
    var MOST_SECONDS = 900.0  // for ffmpeg, each time
    var AFTER = 180.0  // for one that reads as the file comes, from the last piece on
    val LINES = 400  // bytes of ffmpeg's words for a frame of the levels, about twice what they are
    val ENDED = listOf(255, -signal.SIGTERM, -signal.SIGINT, -signal.SIGKILL)  // how ffmpeg ends when somebody else ends it: the system at a stop, or for want of memory
    val SEEN = 5.0  // seconds that a page's look is good for
    val FORMATS = mapOf("audio/mpeg" to "mp3", "audio/aac" to "aac", "audio/mp4" to "mov", "audio/flac" to "flac", "audio/wav" to "wav", "audio/aiff" to "aiff")
    var GO_ON = listOf(2.0, 5.0, 15.0, 30.0, 60.0)  // seconds after a line that broke, until the rest is asked for: again from the first once LOOKS more came
    var LONG = 3600.0  // seconds for all of a file, with its breaks: one that crawls must not hold the place of the others
    val STEPS = 40  // so often a page is told that there is more of one that comes
    var SHORT = 600.0  // seconds: read as it comes, a file is said to be up to a SLICE longer (what its encoder added at the end). There it counts
    var COMING = listOf("mp3", "aac", "mov")  // what can be read from its beginning on, before the end is here. An MP4 only with its index in front: `_index_first`
    val LOUD = -14.0  // dB: the loudest place of one that is not all here yet, at least. Few talk louder, and the part then keeps its heights
    val CODECS = "mp3float,mp3,aac,alac,flac,pcm_u8,pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le,pcm_s8,pcm_s16be,pcm_s24be,pcm_s32be"

    /** There is no outline to be had now. `again`: seconds until it is worth another try. */
    open class _No(why: String, var again: Double = AGAIN) : Exception(why)

    /** The publisher was not to be had, or hung up. Perhaps in an hour: `_rest`. */
    class _Refused(why: String, again: Double = AGAIN) : _No(why, again)

    class _Job(number: Long, key: String = "", ahead: Boolean = false, who: String = "") {
        var number = number; var key = key; @Volatile var stopped = false; @Volatile var process: subprocess.Popen? = null
        var who = who  // plays it
        @Volatile var ahead = ahead  // nobody plays it
        var ends = false  // its work is done, or went wrong: only words are written now
        var over = threading.Event()
        @Volatile var size = 0L  // bytes of the file that is fetched
        @Volatile var part = sharedList<Double>()  // the levels of its slices so far, while it comes
        @Volatile var was = ""; @Volatile var got = 0L  // what became of it (episodeahead.py), and the bytes that came

        /** Seconds until it is worth another try. One that was begun ahead of time: a play need not wait, and nobody else tries by this. */
        fun wait(again: Double): Double {
            return if (ahead) 0.0 else again
        }
    }

    var _turn = threading.Lock()
    @Volatile var _job: _Job? = null
    val _refused = sharedMap<String, Int>()  // how often its publisher did not answer, one time after the other
    var _done = sharedMap<Long, Double>()  // a number that needs nothing now -> until when (time.monotonic)
    val _why = sharedMap<Long, String>()  // of those that went wrong last, in our words
    @Volatile var _fetched: List<Pair<Double, Long>> = listOf()  // when, and how many bytes
    var _seen = sharedMap<List<Any?>, Pair<Double, Dict>>()  // what `words` said last, and until when: every page asks each second

    @Volatile var can = true  // there is an ffmpeg (server/start.py)

    fun folder(): Path {
        return config.DATA_DIR / "episode"
    }

    /** "" when there is no such episode. */
    fun _key(number: Long): String {
        val rows = database.query("SELECT p.feed, e.key FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast WHERE e.id = ?", number - podcasts.NUMBERS)
        return if (rows.isNotEmpty()) podcasts.outlineKey(rows[0].str("feed"), rows[0].str("key")) else ""
    }

    data class _Kept(val points: ByteArray?, val duration: Double, val due: Double, val fits: Boolean)

    /** What is kept of it: (points, duration, due, whether it is of the file that plays). Publishers may send another file each time, with other
     * advertising in it: its outline would stand in the wrong places. */
    fun _row(number: Long, key: String): _Kept {
        val rows = database.query("SELECT points, duration, due, size FROM podcast_outlines WHERE key = ?", key)
        if (rows.isEmpty()) {
            return _Kept(null, 0.0, 0.0, false)
        }
        val plays = podcastrelay.known(number)
        return _Kept(rows[0]["points"] as ByteArray?, rows[0].num("duration"), rows[0].num("due"), plays == null || plays.size == rows[0].long("size"))
    }

    /** Whether there is one: a page then asks for it. */
    fun there(number: Long): Boolean {
        if (!config.WAVEFORM) {
            return false
        }
        val (points, _, _, fits) = _row(number, _key(number))
        return points != null && fits
    }

    /** The outline, as waveform.get gives a track's, when it is here. `mine`: only for who follows the podcast. */
    fun get(number: Long, mine: Boolean): Dict? {
        if (!config.WAVEFORM || !podcasts.ready()) {
            return null
        }
        if (mine) {
            try {
                podcasts.episode(number)
            } catch (e: podcasts.NotHere) {
                return null
            }
        }
        val (points, duration, _, fits) = _row(number, _key(number))
        return if (points != null && points.isNotEmpty() && fits) dictOf("duration" to duration, "points" to points.map { it.toInt() and 255 }) else null
    }

    /** As meters.get gives a track's, when they are here. `mine`: only for who follows the podcast. */
    fun levels(number: Long, mine: Boolean): Dict? {
        if (!config.WAVEFORM || !podcasts.ready()) {
            return null
        }
        if (mine) {
            try {
                podcasts.episode(number)
            } catch (e: podcasts.NotHere) {
                return null
            }
        }
        val key = _key(number)
        val (points, duration, _, fits) = _row(number, key)
        return if (points != null && points.isNotEmpty() && fits) episodelevels.get(key, _size(key), duration) else null
    }

    /** The levels so far of an outline that is on its way, [] when there is none to be had. Only for whom it is made: a line that
     * grows tells that somebody listens now. */
    fun coming(number: Long, who: String): List<Double> {
        val job = _job  // looked at once: it may end, or another one begin, at any moment
        val part = if (job != null) job.part.copy() else listOf()
        val mine = job != null && job.number == number && !job.stopped && job.who == who && !truthy(profiles.setting("incognito", who))
        val plays = podcastrelay.known(number)  // another file than the one that plays by now: its bars would stand in the wrong places
        val fits = mine && (plays == null || plays.size == job!!.size)
        return if (fits && config.WAVEFORM && podcasts.ready() && podcasts.follows(number, who)) part else listOf()
    }

    /** How far the part has come, from 1 to STEPS, 0 when there is none: with the state of what plays, so that nobody asks before there is more. */
    fun step(number: Long, who: String, duration: Double): Int {
        val levels = coming(number, who)
        if (levels.isEmpty()) {
            return 0
        }
        val until = len(levels) * SLICE
        return minOf(STEPS, 1 + int(STEPS * until / maxOf(duration, until, 1.0)))
    }

    /** What there is of an outline that is being made: `points` for the seconds up to `until`, evenly. For home only. */
    fun part(number: Long, who: String): Dict? {
        val levels = coming(number, who)
        if (levels.isEmpty()) {
            return null
        }
        val n = minOf(len(levels), waveform.POINTS)
        return dictOf("until" to len(levels) * SLICE, "points" to waveform.levels(_sharedOut(levels, n), n, LOUD))
    }

    fun _size(key: String): Long {
        val rows = database.query("SELECT size FROM podcast_outlines WHERE key = ?", key)
        return if (rows.isNotEmpty()) rows[0].long("size") else 0
    }

    /** Nothing is left to be made: the outline is here, and the levels too, or there will never be any. */
    fun allThere(number: Long, key: String): Boolean {
        val (points, duration, _, fits) = _row(number, key)
        return points != null && points.isNotEmpty() && fits && (duration > episodelevels.LONGEST || episodelevels.known(key, _size(key)) != null)
    }

    /** For a page that shows the meters: whether the levels are here, and whether they are to come while this plays, queued by `who`. It never says
     * why they do not come: the publisher, the disk, `quiet` (private listening), or that nobody follows it. */
    fun words(number: Long, who: String, duration: Double, outside: Boolean, quiet: Boolean): Dict {
        val asked = listOf(number, who, outside, quiet, profiles.current() == who, duration > episodelevels.LONGEST)
        var (until, said) = _seen[asked] ?: Pair(0.0, dictOf())
        val now = time.monotonic()
        if (now < until) {
            return said
        }
        if (len(_seen) > 100) {
            _seen.clear()
        }
        val grows = !outside && !quiet && asked[4] as Boolean
        said = dictOf("waveform_part" to (if (grows) step(number, who, duration) else 0), "meters" to false, "meters_coming" to false)
        if (config.WAVEFORM && podcasts.ready() && (podcasts.follows(number, who) || !outside)) {
            val key = _key(number)
            val (points, _, due, fits) = _row(number, key)
            said["meters"] = points != null && points.isNotEmpty() && fits && episodelevels.known(key, _size(key)) == true
            if (can && !(said.flag("meters") || outside || quiet || asked[5] as Boolean) && podcasts.follows(number, who)) {
                val job = _job
                said["meters_coming"] = job != null && job.number == number && !job.stopped || !(
                    (_done[number] ?: 0.0) > now || time.time() < due && due <= time.time() + AGAIN || _leftToday() <= 0 || allThere(number, key))
            }
        }
        _seen[asked] = Pair(now + SEEN, said)
        return said
    }

    /** An episode plays at home for this profile, who is not in private. Never waits: the player's lock is held. */
    fun want(number: Long, who: String) {
        if (_job?.ahead == true && podcasts.follows(number, who) && !takeOver(number)) {
            giveWay()  // for this one, at the next look
        }
        if (!can || !config.WAVEFORM || _job != null || (_done[number] ?: 0.0) > time.monotonic() || !podcasts.ready() || !podcasts.follows(number, who)) {
            return
        }
        val key = _key(number)
        val due = _row(number, key).due
        if (allThere(number, key) || time.time() < due && due <= time.time() + AGAIN) {  // further off: the clock was set back
            _done[number] = time.monotonic() + SOON
            return
        }
        val job: _Job
        _turn.hold {
            if (_job != null) {
                return
            }
            job = _Job(number, key, who = who); _job = job
        }
        try {
            threading.Thread(target = { _make(job, key) }, name = "episode outline", daemon = true).start()
        } catch (e: NoThread) {
            _job = null
        }
    }

    /** It is not to be tried now, by what a play of it wrote down: all is there, or it went wrong a while ago. */
    fun waits(key: String, now: Double): Boolean {
        val rows = database.query("SELECT due FROM podcast_outlines WHERE key = ?", key)
        return rows.isNotEmpty() && now < rows[0].num("due") && rows[0].num("due") <= now + AGAIN
    }

    fun atWork(): Boolean {
        return _job != null
    }

    /** Make those of an episode that nobody plays. For server/episodeahead.py, which has asked what the file is. None: another one is being made. */
    fun ahead(number: Long, key: String): _Job? {
        val job: _Job
        _turn.hold {
            if (_job != null) {
                return null
            }
            job = _Job(number, key, ahead = true); _job = job
        }
        try {
            threading.Thread(target = { _make(job, key) }, name = "episode outline", daemon = true).start()
        } catch (e: NoThread) {
            _job = null
            return null
        }
        return job
    }

    /** Somebody plays the one that is being made ahead of time: it goes on, for them. */
    fun takeOver(number: Long): Boolean {
        val key: String
        _turn.hold {
            val job = _job
            if (job != null && job.ahead && job.number == number && !job.stopped && !job.ends) {
                job.ahead = false; key = job.key
            } else {
                return false
            }
        }
        _done[number] = time.monotonic() + AGAIN  // from here on as for any play: written down before anything can go wrong
        _later(key, AGAIN)
        return true
    }

    fun _sayWhy(number: Long, words: String) {
        _why.remove(number)
        _why[number] = words  // ours, never the publisher's
        while (len(_why) > 50) {
            _why.remove(_why.keys.first())
        }
    }

    /** What is being made now, for who looks for a fault (server/debugmcp.py). */
    fun working(): Dict {
        val job = _job
        if (job == null) {
            return dictOf("running" to false)
        }
        return dictOf(
            "running" to true,
            "number" to job.number,
            "ahead_of_time" to job.ahead,
            "megabytes" to round(job.got / 1e6, 1),
            "of" to round(job.size / 1e6, 1),
            "seconds_of_sound_read" to len(job.part) * SLICE,
        )
    }

    /** Where the waveform of an episode stands, and why: for the same. */
    fun about(number: Long): Dict {
        val key = _key(number)
        val (points, _, due, fits) = _row(number, key)
        val there = points != null && points.isNotEmpty()
        val job = _job.let { job -> if (job != null && job.number == number) job else null }
        val wait = if (0 < due && due <= time.time() + AGAIN) maxOf(0.0, due - time.time()) else 0.0
        return dictOf(
            "there" to (there && fits),
            "of_another_file" to (there && !fits),
            "levels_there" to (there && fits && episodelevels.known(key, _size(key)) == true),
            "being_made" to (if (job != null) working() else null),
            "last_trouble" to (_why[number] ?: ""),
            "next_try_in_seconds" to (if (!(there && fits) && (wait != 0.0 || number in _done)) round(maxOf(wait, (_done[number] ?: 0.0) - time.monotonic())) else 0),
            "turned_off" to !(can && config.WAVEFORM),
            "megabytes_left_today" to round(_leftToday() / 1e6),
        )
    }

    /** One that nobody plays ends at once. */
    fun giveWay() {
        _turn.hold {
            val job = _job
            if (job == null || !job.ahead) {
                return
            }
            job.stopped = true; val p = job.process
            if (p != null) {
                p.kill()
            }
        }
    }

    /** The whole file was here. */
    fun _saw(number: Long, size: Long, sound: episodeformat.Sound, seconds: Double = 0.0) {
        suppress<sqlite3.Error> {
            val plays = podcastrelay.known(number)
            if (plays == null || plays.size == size) {  // else another one plays by now
                podcasts.sawFile(number, size, sound, seconds, whole = true)
            }
        }
    }

    /** Somebody listened to it, not in private: what its file is may be remembered (episodeformat.py). */
    fun saw(number: Long) {
        val plays = podcastrelay.known(number)
        if (plays != null) {
            val (_, seconds, _, fits) = _row(number, _key(number))
            podcasts.sawFile(number, plays.size, plays.sound, if (fits) seconds else 0.0)
        }
    }

    /** What is kept is of the file that plays. */
    fun fits(number: Long, key: String): Boolean {
        return _row(number, key).fits
    }

    fun _make(job: _Job, key: String) {
        var again = AGAIN; val beganAhead = job.ahead
        try {
            // Written down before anything is fetched: whatever happens now, also to this server, it is asked for again a day later at the earliest
            _done[job.number] = time.monotonic() + job.wait(AGAIN)
            database.lock().hold {  // a stop is before this line, or its `_sooner` after it
                val (points, _, _, fits) = _row(job.number, key)
                if (points != null && points.isNotEmpty() && fits) {  // only the levels are missing: what is here stays, whatever happens
                    _later(key, job.wait(if (job.stopped) SOON else AGAIN))
                } else {
                    _keep(key, 0.0, null, job.wait(if (job.stopped) SOON else AGAIN), 0)
                }
            }
            try {
                var plays = podcastrelay.known(job.number)
                if (plays == null) {  // a client plays a copy of its own, or the server started anew meanwhile
                    try {
                        plays = podcastrelay.file(job.number, podcasts.address(job.number, mine = false), gently = true)
                    } catch (e: podcastrelay.Failed) {
                        throw if (e.status == 503) _No("nobody knows its file", SOON) else _Refused("nobody knows its file", AGAIN)
                    } catch (e: podcasts.NotHere) {
                        throw _No("nobody knows its file", SOON)
                    }
                }
                job.size = plays.size
                log.info("an episode is fetched for its waveform%s (%d MB)", if (job.ahead) " ahead of time" else "", round(plays.size / 1e6))
                try {
                    _outline(job, plays, key)
                } finally {
                    _turn.hold {
                        job.ends = true
                    }
                }
                _done[job.number] = time.monotonic() + job.wait(SOON)
                job.was = "ready"
                _refused.remove(key)
                _why.remove(job.number)
            } catch (e: _No) {
                again = e.again
                job.was = if (job.stopped) "cut" else if (e.again < AGAIN) "later" else "failed"  // later: it was us who had no room
                log.info("an episode gets no waveform or meters: %s", e)
                _sayWhy(job.number, str(e))
                if (job.was == "failed" && (e is _Refused) && !job.ahead) {
                    again = _rest(key)
                }
            }
            if (job.was != "ready" && (again < AGAIN || beganAhead)) {
                _later(key, job.wait(again))
                _done[job.number] = time.monotonic() + job.wait(minOf(again, SOON))
            }
        } catch (e: Throwable) { if (e is BaseException) throw e
            log.warning("an episode gets no waveform or meters: %s", traceback.kindName(e))
        } finally {
            _turn.hold {
                _job = null
            }
            _seen.clear()
            job.over.set()
        }
    }

    /** Seconds until a publisher that did not answer is asked again for this one: an hour, then four, sixteen, and then a day. Who plays it again
     * the same evening need not wait for the next one. */
    fun _rest(key: String): Double {
        val n = _refused.pop(key, 0)
        _refused[key] = n + 1
        for (old in _refused.keys.toList().cut(0, -50)) {
            _refused.remove(old)
        }
        return minOf(AGAIN, FIRST_REST * pow(4, n))
    }

    /** When it is tried again. */
    fun _later(key: String, again: Double) {
        database.lock().hold {
            val c = database.conn()
            c.execute("UPDATE podcast_outlines SET due = ? WHERE key = ?", time.time() + again, key)
            c.commit()
        }
        _seen.clear()
    }

    fun _keep(key: String, seconds: Double, points: ByteArray?, again: Double, size: Long) {
        database.lock().hold {
            val c = database.conn()
            try {
                c.execute(
                    "INSERT OR REPLACE INTO podcast_outlines (key, duration, points, due, size) VALUES (?, ?, ?, ?, ?)",
                    key, round(seconds, 1), points, time.time() + again, size,
                )
                c.commit()
            } catch (e: Throwable) { if (e is BaseException) throw e
                c.rollback()
                throw e
            }
        }
        _seen.clear()
    }

    /** Fetch the file, and keep what is missing of the two. */
    fun _outline(job: _Job, plays: podcastrelay.File, key: String) {
        if (!podcasts.ready()) {
            throw _No("stopped", SOON)
        }
        val where = folder()
        where.mkdir(mode = "700".toInt(8), parents = true, existOk = true)
        val (fd, name) = tempfile.mkstemp(dir = where)  // for the server's user only
        var (points, _, _, fits) = _row(job.number, key)
        val meanwhile = if (job.ahead || points != null && points!!.isNotEmpty() && fits) null else _Meanwhile(job, Path(name), plays.size)
        try {
            var kind = ""
            with_(os.fdopen(fd, "wb")) { out ->
                try {
                    kind = _fetch(job, plays.at, plays.size, out, meanwhile)  // where the one that plays comes from
                } catch (e: _Refused) {
                    if (plays.at == plays.address || out.tell() != 0L) {
                        throw e
                    }
                    kind = _fetch(job, plays.address, plays.size, out, meanwhile)  // that place held for a while only
                }
            }
            val sound = with_(Path(name).open("rb")) { f ->
                episodeformat.ofFile(f, kind)
            }!!
            _saw(job.number, plays.size, sound)
            val (points_, seconds_, _, fits_) = _row(job.number, key); points = points_; var seconds = seconds_; fits = fits_
            if (!(points != null && points!!.isNotEmpty() && fits)) {
                val (seconds_, points_) = meanwhile?.allOfIt() ?: _measure(job, Path(name), kind); seconds = seconds_; points = points_
                database.lock().hold {  // as in `_make`. The levels are to come: a server that ends now does not fetch it at each start
                    _keep(key, seconds, points, job.wait(if (job.stopped) SOON else AGAIN), plays.size)
                }
                job.part = sharedList()  // all of it is there
                log.info("an episode has its waveform")
            }
            _saw(job.number, plays.size, sound, seconds)
            if (seconds > episodelevels.LONGEST) {
                return
            }
            episodelevels.keep(key, plays.size, _levels(job, Path(name), kind))
            log.info(if (episodelevels.known(key, plays.size) == true) "an episode has its meters" else "an episode gets no meters: its sound could not be read")
        } finally {
            if (meanwhile != null) {
                meanwhile.end()
            }
            suppress<OSError> {
                os.unlink(name)
            }
        }
    }

    fun _leftToday(): Long {
        val now = time.monotonic()
        return DAY - _fetched.filter { (at, _) -> now - at < 86_400.0 }.sumOf { (_, size) -> size }
    }

    /** The whole file, the one of that size, and what it is. */
    fun _fetch(job: _Job, address: String, size: Long, out: File, meanwhile: _Meanwhile? = null): String {
        if (_leftToday() <= 0) {
            throw _No("enough was fetched today", SOON)
        }
        var got = 0L; var looked = -LOOKS.toLong(); var head = b(""); var kind = ""; var fails = 0; var failedAt = 0L; var mark = ""
        val ends = time.monotonic() + LONG
        try {
            while (true) {
                try {
                    with_(outward.open(address, outward.SOUND, if (got != 0L) mapOf("Range" to "bytes=$got-", "If-Range" to mark) else null)) { answer ->
                        val said = answer.headers["Content-Length"] or { "" }
                        if (
                            answer.status != (if (got != 0L) 206 else 200) ||
                            got != 0L &&
                            (answer.headers["Content-Range"] or { "" }).strip() != "bytes $got-${size - 1}/$size"
                        ) {
                            throw _No("the publisher sent something else")
                        }
                        if (got == 0L && said.isNotEmpty() && said != str(size)) {
                            throw _No("it is another file than the one that plays")
                        }
                        if (size > _leftToday()) {
                            throw _No("enough was fetched today", SOON)
                        }
                        mark = mark.ifEmpty { _mark(answer.headers) }
                        val began = time.monotonic(); val before = got
                        while (true) {
                            val piece = answer.read()
                            if (piece.isEmpty()) break
                            if (job.stopped) {
                                throw _No("stopped", SOON)
                            }
                            if (time.monotonic() > ends) {
                                throw _No("it took too long")
                            }
                            got += len(piece)
                            job.got = got
                            if (got > size) {
                                break
                            }
                            if (kind.isEmpty()) {
                                head += piece
                                kind = podcastrelay.kind(head)
                                if (kind.isEmpty() && len(head) >= podcastrelay.LEAST) {
                                    throw _No("it is no sound that is known")
                                }
                                if (kind.isNotEmpty() && job.ahead && kind !in AHEAD_KINDS) {
                                    throw _No("it is no kind that is fetched ahead of time")
                                }
                            }
                            if (got - looked >= LOOKS) {
                                looked = got
                                if (shutil.diskUsage(folder()).free + got < SPARE * size) {
                                    throw _No("the disk is too full", SOON)
                                }
                            }
                            out.write(piece)
                            if (meanwhile != null && kind.isNotEmpty() && said.isNotEmpty()) {
                                out.flush()
                                meanwhile.begin(kind)
                            }
                            time.sleep(maxOf(0.0, minOf(1.0, truediv(got - before, PACE) - (time.monotonic() - began))))
                        }
                    }
                    break
                } catch (e: outward.Refused) {
                    if (got - failedAt >= LOOKS) {
                        fails = 0  // much came since the last time
                    }
                    if (got == 0L || mark.isEmpty() || e.why !in listOf("broken", "slow", "nothing") || fails >= len(GO_ON) || time.monotonic() + GO_ON[fails] > ends) {
                        throw e
                    }
                    log.info("an episode broke off at %d of %d MB, going on", round(got / 1e6), round(size / 1e6))
                    _pause(job, GO_ON[fails])
                    fails += 1; failedAt = got
                }
            }
        } catch (e: outward.Refused) {
            throw _Refused(e.why, if (e.why == "busy") SOON else AGAIN)
        } finally {
            val now = time.monotonic()
            _fetched = _fetched.filter { f -> now - f.first < 86_400.0 } + listOf(Pair(now, got))  // one at a time: nobody else writes it
        }
        if (got != size) {  // also one that was cut off, by a publisher that says no length
            throw _No("it is another file than the one that plays")
        }
        if (kind.isEmpty()) {
            throw _No("it is no sound that is known")
        }
        return kind
    }

    /** What names this very version of the file, so that the rest of it is asked for and never that of another one. "": nothing does. */
    fun _mark(headers: email.message.Message): String {
        val tag = (headers["ETag"] or { "" }).strip()
        val mark = if (tag.startsWith("\"")) tag else (headers["Last-Modified"] or { "" }).strip()
        return if (re.fullmatch("""[\x20-\x7e]{1,200}""", mark) != null) mark else ""  // their word, and we send it back
    }

    fun _pause(job: _Job, seconds: Double) {
        val until = time.monotonic() + seconds
        while (true) {
            val left = until - time.monotonic()
            if (!(left > 0 && !job.stopped)) break
            time.sleep(minOf(0.5, left))
        }
        if (job.stopped) {
            throw _No("stopped", SOON)
        }
    }

    fun _command(path: Path?, kind: String): List<String> {
        return _ffmpeg(
            path,
            kind,
            podcasts.LONGEST,
            "aformat=channel_layouts=mono,aresample=${s(waveform.RATE)},asetnsamples=n=${int(waveform.RATE * SLICE)}:p=0," +
            "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:key=lavfi.astats.Overall.RMS_level:file=-" +
            (if (path != null) "" else ":direct=1"),  // said at once
        )
    }

    fun _levelsCommand(path: Path, kind: String): List<String> {
        return _ffmpeg(path, kind, episodelevels.LONGEST.toDouble(), meters.graph())
    }

    /** `path`: None for bytes that we hand to it. */
    fun _ffmpeg(path: Path?, kind: String, most: Double, graph: String): List<String> {
        val form = FORMATS.getValue(kind)
        return (
            listOf(config.FFMPEG, "-v", "quiet", "-nostats", "-nostdin", "-threads", "1", "-filter_threads", "1", "-max_alloc", str(MEMORY)) +
            listOf("-protocol_whitelist", if (path != null) "file" else "pipe", "-format_whitelist", form, "-codec_whitelist", CODECS) +
            (if (form == "mov") listOf("-enable_drefs", "0") else listOf()) +  // a part of it in another file
            listOf("-f", form, "-i", if (path != null) "file:${s(path)}" else "pipe:0", "-map", "0:a:0", "-vn", "-sn", "-dn", "-t", str(int(most)), "-af", graph, "-f", "null", "-"))
    }

    /** Run ffmpeg and give `take` what it says. Whether all went well: it ended by itself, and `take` found nothing wrong. `meanwhile` hands it the file. */
    fun _read(job: _Job, command: List<String>, take: (IO) -> Boolean, meanwhile: _Meanwhile? = null): Boolean {
        val p: subprocess.Popen
        _turn.hold {
            if (job.stopped || meanwhile != null && meanwhile.over) {
                throw _No("stopped", SOON)
            }
            p = subprocess.Popen(
                command,
                stdin = if (meanwhile != null) subprocess.PIPE else subprocess.DEVNULL,
                stdout = subprocess.PIPE,
                stderr = subprocess.DEVNULL,
                env = mapOf("PATH" to os.environ.get("PATH", os.defpath)),
            ); job.process = p
        }
        try {
            os.setpriority(os.PRIO_PROCESS, p.pid, 19)
        } catch (e: Exception) { if (e !is OSError && e !is AttributeError) throw e
        }
        val long = threading.Event()
        val late = threading.Timer(MOST_SECONDS + (if (meanwhile != null) LONG else 0.0), { Pair(long.set(), p.kill()) })
        late.daemon = true
        late.start()
        var well = false
        var code = 0
        try {
            if (meanwhile != null) {
                threading.Thread(target = { meanwhile.feed(p.stdin) }, name = "episode outline, its bytes", daemon = true).start()
            }
            well = take(p.stdout)
        } finally {
            late.cancel()
            if (!well) {
                p.kill()
            }
            p.stdout.close()
            code = p.wait()
            _turn.hold {
                if (job.process === p) {
                    job.process = null
                }
            }
        }
        if (job.stopped) {
            throw _No("stopped", SOON)
        }
        if (well && code in ENDED && !long.isSet()) {  // it says nothing about the file. Only a day later, should a file do it after all
            throw _No("ffmpeg was told to end")
        }
        return well && code == 0
    }

    fun _into(levels: MutableList<Double>): (IO) -> Boolean {
        fun take(said: IO): Boolean {
            val most = int(podcasts.LONGEST / SLICE) + 2
            while (len(levels) < most) {
                val line = said.readline(1000)
                if (line.isEmpty()) break
                if (line.find(b("RMS_level=")) >= 0) {
                    levels.add(_db(line.cut(line.lastIndexOf('='.code.toByte()) + 1)))
                }
            }
            return len(levels) < most
        }

        return ::take
    }

    fun _whole(levels: List<Double>): Pair<Double, ByteArray> {
        return Pair(len(levels) * SLICE, waveform.levels(_sharedOut(levels)).map { it.toByte() }.toByteArray())
    }

    fun _measure(job: _Job, path: Path, kind: String): Pair<Double, ByteArray> {
        val levels: MutableList<Double> = mutableListOf()
        if (!_read(job, _command(path, kind), _into(levels)) || levels.isEmpty() || levels.max() == -math.inf) {
            throw _No("its sound could not be read")
        }
        return _whole(levels)
    }

    /** Whether the index of this MP4 stands before its sound, as in one made to be played from a line. None: too little of it is here to say. */
    fun _indexFirst(path: Path): Boolean? {
        with_(path.open("rb")) { f ->
            for (_n in 0 until 10) {  // a few parts stand before it, each with its length
                val at = f.tell(); val head = f.read(8)
                if (len(head) < 8) {
                    return null
                }
                val size = int.fromBytes(head.cut(0, 4)); val name = head.cut(4)
                if (name.contentEquals(b("moov")) || name.contentEquals(b("mdat"))) {
                    return name.contentEquals(b("moov"))
                }
                if (size !in 8..outward.PIECE) {
                    return false
                }
                f.seek(at + size)
            }
        }
        return false
    }

    /** Reads the outline of a file that is still coming. Whatever goes wrong here, the whole file is read afterwards as if this had not been. */
    class _Meanwhile(job: _Job, path: Path, size: Long) {
        var _job = job; var _path = path; var _size = size
        var over = false  // nobody waits for it any more: it starts nothing
        @Volatile var _given = 0L  // bytes that ffmpeg took
        var _here = threading.Event()  // all of the file, or no more of it
        @Volatile var _well = false; var _never = false
        var _reads: threading.Thread? = null

        fun begin(kind: String) {
            if (_reads != null || _never || FORMATS.getValue(kind) !in COMING) {
                return
            }
            val first = if (FORMATS.getValue(kind) == "mov") _indexFirst(_path) else true
            if (first != true) {
                _never = first == false
                return
            }
            _reads = threading.Thread(target = { _run(kind) }, name = "episode outline, as it comes", daemon = true)
            try {
                _reads!!.start()
            } catch (e: NoThread) {
                _reads = null
            }
        }

        fun _run(kind: String) {
            try {
                _well = _read(_job, _command(null, kind), _into(_job.part), this)
            } catch (e: Exception) { if (e !is _No && e !is OSError && e !is ValueError && e !is NoThread) throw e  // what nobody foresaw is said (threading.excepthook)
            }
        }

        fun feed(to: IO) {
            try { try { with_(_path.open("rb")) { f ->  // ffmpeg may be gone
                while (true) {
                    val last = _here.isSet()  // before the look: what came until then is read
                    val piece = f.read(outward.PIECE)
                    if (piece.isNotEmpty()) {
                        to.write(piece)
                        to.flush()
                        _given += len(piece)
                    } else if (last) {
                        return
                    } else {
                        _here.wait(0.2)
                    }
                }
            } } finally { to.close() } } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            }
        }

        /** The file is whole: its length and points, None when it has to be read anew. */
        fun allOfIt(): Pair<Double, ByteArray>? {
            _here.set()
            if (_reads == null) {
                return null
            }
            _reads!!.join(AFTER)
            if (_reads!!.isAlive()) {
                end()
                return null
            }
            val levels = _job.part
            if (_job.stopped) {
                throw _No("stopped", SOON)
            }
            if (len(levels) * SLICE < SHORT) {
                return null
            }
            // a pipe that closed too early looks to ffmpeg like a good end
            return if (_well && _given == _size && levels.isNotEmpty() && levels.max() > -math.inf) _whole(levels) else null
        }

        /** Nothing is left running, before the file goes. */
        fun end() {
            if (_reads != null && _reads!!.isAlive()) {
                _turn.hold {
                    over = true
                    val p = _job.process
                    if (p != null) {
                        p.kill()
                    }
                }
                _here.set()
                _reads!!.join(5)
            }
        }
    }

    /** 4 bytes a frame. Empty: there are none to be had from this file, whatever is wrong with it. _No: we were stopped. */
    fun _levels(job: _Job, path: Path, kind: String): ByteArray {
        val out = io.BytesIO()

        fun lines(said: IO): Sequence<String> = sequence {
            var left = (episodelevels.MOST.floorDiv(4) + 2L) * LINES; var begins = true
            while (left > 0) {
                val line = said.readline(1000)
                if (line.isEmpty()) break
                left -= len(line)
                if (begins) {  // a line of a stranger's words can be longer than that: what comes after is no line of its own
                    yield(line.decode("ascii", "replace").rstrip("\r\n"))
                }
                begins = line.last() == '\n'.code.toByte()
            }
            if (left <= 0) {
                throw ValueError()
            }
        }

        fun take(said: IO): Boolean {
            for (four in meters.frames(lines(said).asIterable())) {
                out.write(four)
                if (out.tell() > episodelevels.MOST + 4 * meters.RATE) {
                    return false
                }
            }
            return true
        }

        var well: Boolean
        try {
            well = _read(job, _levelsCommand(path, kind), ::take)
        } catch (e: Exception) { if (e !is ValueError && e !is ZeroDivisionError) throw e  // in what it said
            well = false
            if (job.stopped) {
                throw _No("stopped", SOON)
            }
        }
        return if (well && out.getvalue().any { it != 0.toByte() }) out.getvalue().cut(0, episodelevels.MOST) else b("")
    }

    fun _db(said: ByteArray): Double {
        val level: Double
        try {
            level = float(said.decode("ascii"))
        } catch (e: ValueError) {
            return -math.inf
        }
        return if (math.isfinite(level)) level else -math.inf
    }

    /** The levels of all slices, in dB, as `points` of them: the mean of the power in each. A short episode has fewer slices than points. */
    fun _sharedOut(levels: List<Double>, points: Int = waveform.POINTS): List<Double> {
        val power = levels.map { v -> pow(10, minOf(v, 60.0) / 10) }
        val out: MutableList<Double> = mutableListOf()
        for (i in 0 until points) {
            val first = (i * len(power)).floorDiv(points)
            val part = power.cut(first, maxOf(first + 1, ((i + 1) * len(power)).floorDiv(points)))
            val mean = truediv(part.sum(), len(part))
            out.add(if (mean > 0.0) 10 * math.log10(mean) else -math.inf)
        }
        return out
    }

    /** Podcasts were turned off, or the server ends. What is being fetched ends with its next piece. */
    fun stop() {
        val job: _Job?
        val p: subprocess.Popen?
        _turn.hold {
            job = _job
            if (job == null) {
                return
            }
            job.stopped = true; p = job.process
        }
        if (p != null) {
            p.kill()  // first: a second stop does not wait for the database
        }
        suppress<sqlite3.Error> {
            _sooner(job!!)
        }
        if (p != null) {
            suppress<subprocess.TimeoutExpired> {
                p.wait(2)
            }
        }
    }

    /** The server may be gone before the thread can write it. */
    fun _sooner(job: _Job) {
        if (!database._lock.acquire(timeout = 2)) {  // a stop does not wait for a scan
            return
        }
        try {
            database.lock().hold {
                _later(job.key, job.wait(SOON))
            }
        } finally {
            database._lock.release()
        }
    }

    /** At the start: files that a stop has left. And the outlines of a version that knew no levels: these are fetched when they play again.
     * Whatever goes wrong, the server starts: a full disk must not stop the music for this. */
    fun clean() {
        try {
            if (!episodelevels.folder().isDir()) {
                database.lock().hold {
                    val c = database.conn()
                    try {
                        c.execute("UPDATE podcast_outlines SET due = 0 WHERE points IS NOT NULL")
                        c.commit()
                    } catch (e: sqlite3.Error) {
                        c.rollback()
                        throw e
                    }
                }
            }
            episodelevels.clean()  // makes the folder last: until it is there, the next start does this again
        } catch (e: Exception) { if (e !is OSError && e !is sqlite3.Error) throw e
            log.warning("the levels of episodes could not be looked after: %s", traceback.kindName(e))
        }
        for (f in if (folder().isDir()) folder().glob("*") else listOf()) {
            suppress<OSError> {
                f.unlink()
            }
        }
    }

    init {
        atexit.register(::stop)
    }
}
