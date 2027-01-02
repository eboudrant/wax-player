package server

import base.*

/**
 * wax-player: the waveform and the levels of a new episode, made before anybody plays it
 * Else they come some minutes after its first play (server/episodewave.py, which does the work here too: the same fetch, the same ffmpeg, one at a time).
 * Nobody has pressed Play here, so there are more rules:
 *
 * - Which: an episode that appeared after somebody began to follow its podcast, in the last FRESH, one of the NEWEST of it, and only when that same
 *   person has listened to the podcast in the last LISTENED days: SECONDS of an episode without a pause, never in private listening. Of that
 *   the day is kept for each profile and podcast (`u.podcast_heard`), nothing else, and no answer and no log ever has it.
 * - When: nothing has played for QUIET, no scan, loudness, backup or test of a device is at work, and the machine has little to do. Something plays: the
 *   work ends at once, and begins anew another time. If it is the very episode, played at home and not in private, it goes on, as that play's.
 * - How much: DAY bytes in a day and MONTH in thirty, of the DAY that episodewave.py allows, so that a play has the rest. Each one that was *begun* counts,
 *   whatever became of it, and is written down before the publisher is asked: a feed whose files always fail, or that gives its episodes new keys all
 *   the time, comes to an end, and so does a server that dies in the middle. A podcast gets A_DAY of them in 24 hours, an episode TRIES in all, not counting
 *   those that had to wait. IN_A_ROW that
 *   gave nothing: no more for that podcast, until somebody plays it at home. UNFIT that were of another file than the one that then played (another
 *   one for each request, with other advertising): no more either.
 * - It takes no place at a publisher from anybody (`gently`), and only the kinds of file that nearly all podcasts are.
 * - No request starts one, from nowhere: `start_background` has the only thread that does. */
object episodeahead {
    val log = logging.getLogger("wax-player")

    val LISTENED = podcasts.LISTENED
    val FRESH = 7 * 86_400.0  // seconds since it was first seen
    val NEWEST = 3
    var WAIT = listOf(300.0, 3600.0)  // seconds after it was seen, by chance: not every server at the publisher's door at once
    var QUIET = 600.0
    var DAY = 1_000_000_000L
    var MONTH = 10_000_000_000L
    val A_DAY = 3
    val TRIES = 3
    val LATER = 3600.0  // seconds until an episode is tried again that was cut off or had to wait; after anything else a day
    val IN_A_ROW = 3
    val UNFIT = 2
    val REMEMBERED = 40 * 86_400.0  // seconds that one begun is known: longer than a month's count
    val TICK = 5.0
    var LOOKS = 60.0

    @Volatile var _open = 0L  // the row of the one that is under way
    @Volatile var _playedAt = 0.0  // time.monotonic() of the last time that something played
    @Volatile var _clientAt = -1e9  // the same for an episode that a client plays by itself, as it tells now and then
    val TOLD = 120.0  // seconds: so long it is taken to play on after it told

    // ── which ─────────────────────────────────────────────────

    /** By chance, and the same at each look: from the episode's own hash. */
    fun _waits(key: String): Double {
        return WAIT[0] + key.cut(0, 8).toLong(16).mod(int(WAIT[1] - WAIT[0]))
    }

    /** (its number, its key, its podcast's key) of those that may be begun now, the newest first. */
    fun candidates(now: Double): List<Triple<Long, String, String>> {
        val rows = database.query(
            "SELECT e.id, e.key, e.seen, p.feed FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast" +
            " WHERE e.gone IS NULL AND e.place < ? AND e.seen > ? AND e.seen <= ? AND (e.published = 0 OR e.published > e.seen - ?)" +
            " AND EXISTS (SELECT 1 FROM u.podcast_follows f JOIN u.podcast_heard h ON h.profile = f.profile AND h.podcast = f.podcast /* every profile */" +
            " WHERE f.podcast = e.podcast AND f.ended IS NULL AND e.seen > f.since AND h.day BETWEEN ? AND ? AND NOT EXISTS" +
            " (SELECT 1 FROM u.podcast_places s WHERE s.profile = f.profile AND s.episode = e.id AND s.played))" +
            " ORDER BY e.seen DESC, e.place LIMIT 200",
            NEWEST, now - FRESH, now, FRESH, podcasts.day(now) - LISTENED, podcasts.day(now),
        )
        val out: MutableList<Triple<Long, String, String>> = mutableListOf()
        for (r in rows) {
            val key = podcasts.outlineKey(r.str("feed"), r.str("key"))
            if (now - r.num("seen") >= _waits(key)) {
                out.add(Triple(podcasts.number(r.long("id")), key, podcasts.outlineKey(r.str("feed"), "")))
            }
        }
        return out
    }

    fun _begun(now: Double): List<Dict> {
        return database.query("SELECT episode, podcast, begun, size, was FROM podcast_ahead WHERE begun BETWEEN ? AND ? ORDER BY id DESC", now - REMEMBERED, now)
    }

    fun _spent(begun: List<Dict>, now: Double): Pair<Long, Long> {
        return Pair(begun.filter { r -> r.num("begun") > now - 86_400 }.sumOf { r -> r.long("size") }, begun.filter { r -> r.num("begun") > now - 30 * 86_400 }.sumOf { r -> r.long("size") })
    }

    fun _may(begun: List<Dict>, episode: String, podcast: String, now: Double): Boolean {
        val before = begun.filter { r -> r["episode"] == episode }
        if (before.count { r -> r["was"] != "later" } >= TRIES ||
            before.any { r -> now - r.num("begun") < (if (r["was"] in listOf("cut", "later")) LATER else episodewave.AGAIN) }) {
            return false
        }
        val its = begun.filter { r -> r["podcast"] == podcast }
        if (its.count { r -> r.num("begun") > now - 86_400 } >= A_DAY) {
            return false
        }
        val last = its.filter { r -> r["was"] !in listOf("cut", "later") }.map { r -> r["was"] }.cut(0, IN_A_ROW)  // those two were not the publisher's doing
        if (len(last) == IN_A_ROW && !last.any { w -> w in listOf("ready", "unfit", "played") }) {
            return false
        }
        val made = its.filter { r -> r["was"] in listOf("ready", "unfit") }.map { r -> r["was"] }.cut(0, UNFIT)
        return !(len(made) == UNFIT && made.all { w -> w == "unfit" })
    }

    // ── when ──────────────────────────────────────────────────

    /** The machine has little to do. */
    fun _idle(): Boolean {
        try {
            return os.getloadavg().second < truediv(os.cpuCount() or { 1 }, 2)
        } catch (e: Exception) { if (e !is AttributeError && e !is OSError) throw e  // Windows cannot say
            return true
        }
    }

    fun _on(): Boolean {
        return episodewave.can && config.WAVEFORM && podcasts.ready()
    }

    fun _othersWork(): Boolean {
        return scanner.state().flag("running") || loudness.state().flag("running") || backup.status().flag("running") || backup.restoreWaits()
    }

    /** Something plays, or a device is tested. */
    fun _inUse(): Boolean {
        // it asks this file too

        val used = player.inUse() || time.monotonic() - _clientAt < TOLD
        if (used) {
            _playedAt = time.monotonic()
        }
        return used
    }

    // ── one of them ───────────────────────────────────────────

    fun _write(sql: String, vararg args: Any?): Long {
        val row: Number?
        database.lock().hold {
            val c = database.conn()
            try {
                row = c.execute(sql, *args).lastrowid
                c.commit()
            } catch (e: sqlite3.Error) {
                c.rollback()
                throw e
            }
        }
        return long(row ?: 0)
    }

    /** Begin one, if one is due and all is quiet. True when one was begun, whatever became of it. */
    fun step(): Boolean {
        if (_inUse() || time.monotonic() - _playedAt < QUIET || !_on() || episodewave.atWork() || _othersWork() || !_idle()) {
            return false
        }
        val now = time.time()
        val begun = _begun(now)
        val (day, month) = _spent(begun, now)
        if (day >= DAY || month >= MONTH) {
            return false
        }
        for ((number, key, podcast) in candidates(now)) {
            if (_may(begun, key, podcast, now) && !episodewave.waits(key, now) && !episodewave.allThere(number, key)) {
                _begin(number, key, podcast, minOf(DAY - day, MONTH - month))
                return true
            }
        }
        return false
    }

    fun _begin(number: Long, key: String, podcast: String, room: Long) {
        _write("DELETE FROM podcast_ahead WHERE begun NOT BETWEEN ? AND ?", time.time() - REMEMBERED, time.time())  // or a clock was wrong
        val row = _write("INSERT INTO podcast_ahead (episode, podcast, begun, size, was) VALUES (?, ?, ?, 0, '')", key, podcast, time.time())
        var was = "failed"; var size = 0L; _open = row
        try {
            val file = podcastrelay.file(number, podcasts.address(number, mine = false), gently = true)
            if (file.kind !in episodewave.AHEAD_KINDS || file.size > outward.SOUND.most) {
                return
            }
            if (file.size > room) {
                was = "later"
                return
            }
            size = file.size
            _write("UPDATE podcast_ahead SET size = ? WHERE id = ?", size, row)  // all of it, before the first byte: this server may die in the middle
            val job = episodewave.ahead(number, key)
            if (job == null) {  // somebody was quicker
                was = "cut"; size = 0
                return
            }
            _mind(job, number)
            was = job.was or { "failed" }; size = job.got
        } catch (e: podcastrelay.Failed) {
            was = if (e.status == 503) "later" else "failed"
        } catch (e: podcasts.NotHere) {
            // nothing
        } finally {
            episodewave.giveWay()  // nothing to do, unless something went wrong here
            _write("UPDATE podcast_ahead SET was = ?, size = ? WHERE id = ?", was, size, row)
            _open = 0
        }
    }

    /** Until it is over: it ends when something else is wanted of this server. */
    fun _mind(job: episodewave._Job, number: Long) {
        while (!job.over.wait(1.0)) {
            val used = _inUse()  // asked also when a play has taken it over: the quiet begins after that play
            if (!job.ahead) {
                continue
            }
            if (used) {
                if (!(player.heardOpenly(number) && episodewave.takeOver(number))) {
                    episodewave.giveWay()
                }
            } else if (!_on() || !podcasts.anybodyFollows(number)) {
                episodewave.giveWay()
            }
        }
    }

    /** The server is asked to stop: what is under way did not kill it. Docker does not wait for long, so neither does this. */
    fun stop() {
        episodewave.giveWay()
        val row = _open
        if (row != 0L && database._lock.acquire(timeout = 2)) {
            try {
                _write("UPDATE podcast_ahead SET was = 'cut' WHERE id = ? AND was = ''", row)
            } catch (e: sqlite3.Error) {
                // it counts as one that did
            } finally {
                database._lock.release()
            }
        }
    }

    // ── what a play says ──────────────────────────────────────

    /** A client at home plays an episode by itself (server/outbox.py). The publisher's line and the machine are for it, as for what the server plays. */
    fun clientPlays() {
        _clientAt = time.monotonic()
    }

    /** An episode has played for a while at home, not in private: its podcast is tried again if it was given up, and what was made ready is looked
     * at: was it of the file that plays? */
    fun played(number: Long) {
        val rows = database.query("SELECT p.feed, e.key FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast WHERE e.id = ?", number - podcasts.NUMBERS)
        if (rows.isEmpty()) {
            return
        }
        val key = podcasts.outlineKey(rows[0].str("feed"), rows[0].str("key")); val podcast = podcasts.outlineKey(rows[0].str("feed"), "")
        if (database.query("SELECT 1 FROM podcast_ahead WHERE podcast = ? LIMIT 1", podcast).isEmpty()) {
            return
        }
        if (!episodewave.fits(number, key)) {
            _write("UPDATE podcast_ahead SET was = 'unfit' WHERE episode = ? AND was = 'ready'", key)
        }
        _write("UPDATE podcast_ahead SET was = 'played' WHERE podcast = ? AND was IN ('failed', '') AND id != ?", podcast, _open)
    }

    // ── the thread ────────────────────────────────────────────

    fun startBackground() {
        _playedAt = time.monotonic()  // not in the first minutes after a start

        fun loop() {
            var looked = time.monotonic()
            while (true) {
                time.sleep(TICK)
                try {
                    if (_inUse() || time.monotonic() - looked < LOOKS) {
                        continue
                    }
                    looked = time.monotonic()
                    step()
                } catch (e: Throwable) { if (e is BaseException) throw e
                    log.warning("episodes ahead of time: %s", traceback.kindName(e))
                }
            }
        }

        if (config.METADATA_ONLINE) {
            threading.Thread(target = { loop() }, daemon = true, name = "episodes ahead").start()
        }
    }
}
