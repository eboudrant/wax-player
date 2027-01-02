package server

import base.*
import server.libstats._formatOf
import server.libstats.qualityOf

/**
 * wax-player: detailed listening statistics, from the listening history (u.listens, see history.py)
 * Four groups: over time (days, streaks, sessions), when (weekday by hour), what (genres, decades, formats, quality,
 * age of the music, share of the library) and how (skips, completion, albums played start to finish).
 * Time is "seconds heard" everywhere, so a skipped track weighs what was heard of it. Days and hours are the listener's,
 * from the name of the time zone the browser sends: summer and winter each have their own time.
 * The same computation runs in the demo (demo/fake-api.js listeningStats): keep both in step. */
object listenstats {
    val SESSION_GAP = 30 * 60  // a pause longer than this starts a new listening session
    val TOP = 12
    val AGES = listOf("Same year", "1 to 4 years", "5 to 19 years", "20 to 49 years", "50 years or more")

    fun _age(listenYear: Int, year: Int): String? {
        if (year == 0) {
            return null
        }
        val n = listenYear - year
        if (n <= 0) {
            return AGES[0]
        }
        return if (n < 5) AGES[1] else if (n < 20) AGES[2] else if (n < 50) AGES[3] else AGES[4]
    }

    /** The listener's time zone, by its name; `minutes` from UTC when there is none, or none we know. */
    fun zoneOf(name: String, minutes: Int = 0): datetime.tzinfo {
        if (re.fullmatch("""[A-Za-z][\w+-]*(/[\w+-]+){0,2}""", name) != null) {
            try {
                return zoneinfo.ZoneInfo(name)
            } catch (e: Exception) { if (e !is KeyError && e !is ValueError && e !is OSError) throw e  // not found, not a zone, a folder of zones
                // nothing
            }
        }
        return datetime.timezone(datetime.timedelta(minutes = minutes))
    }

    fun _ranked(c: FloatCounter<String>, n: Int? = TOP): List<Dict> {
        return c.mostCommon(n).filter { (_, v) -> v > 0 }.map { (k, v) -> dictOf("label" to k, "seconds" to round(v)) }
    }

    // When the sound began. Not started_at, where the track's own beginning would have been: hours before, for a long one that goes on. `began` keeps the
    // order of the history: after a clock that was ahead it is later than the listen's own end, which then tells.
    val _HEARD = "CASE WHEN l.began <= l.ended_at THEN l.began ELSE MAX(l.started_at, l.ended_at - l.listened) END"

    fun _rows(since: Double): List<Dict> {
        // genre, year and format were not copied for the plays recorded before the history: taken from the library then;
        // without a genre tag, the first MusicBrainz genre of the album (album info)
        // the artist and album are the library's now (an album may have been corrected since), the genre and year a correction's first
        return database.query(
            "SELECT l.id, l.track_path, CASE WHEN d.merged THEN d.album_key ELSE l.album_key END AS album_key, COALESCE(${database.TITLE}, l.title) AS title," +
            " CASE WHEN t.id IS NULL THEN l.artist ELSE ${database.ARTIST} END AS artist," +
            " COALESCE(${database.ALBUM}, l.album) AS album, l.duration, $_HEARD AS started_at, l.ended_at, l.listened," +
            " l.outcome, l.counted, COALESCE(t.edit_genre, NULLIF(l.genre, ''), NULLIF(t.genre, ''), NULLIF(a.genre, '')," +
            " json_extract(i.data, '\$.genres[0]'), '') AS genre," +
            " COALESCE(t.edit_year, NULLIF(l.year, 0), NULLIF(t.year, 0), a.year, 0) AS year, COALESCE(NULLIF(l.codec, ''), t.codec, '') AS codec," +
            " COALESCE(NULLIF(l.sample_rate, 0), t.sample_rate, 0) AS sample_rate, COALESCE(NULLIF(l.bits, 0), t.bits, 0) AS bits," +
            " t.id AS track_id, a.id AS album_id, a.art_hash, a.artist AS album_artist" +
            " FROM u.listens l LEFT JOIN tracks t ON t.path = l.track_path LEFT JOIN set_discs d ON d.disc_key = l.album_key" +
            " LEFT JOIN albums a ON a.key = COALESCE(d.album_key, l.album_key)" +
            " LEFT JOIN u.album_info i ON i.album_key = l.album_key" +
            " WHERE l.profile = wax_profile() AND $_HEARD >= ? ORDER BY $_HEARD, l.id",
            since,
        )
    }

    /** The statistics of `rows` (listens, oldest first). `library`: {"albums": n, "tracks": n, "album_tracks": {key: n}}. */
    fun compute(rows: List<Dict>, library: Dict, now: Double, zone: datetime.tzinfo = datetime.UTC, days: Int? = null): Dict {
        fun local(ts: Double): datetime.datetime {
            return datetime.datetime.fromtimestamp(ts, zone)
        }

        data class Day(var seconds: Double, var listens: Int)
        val perDay: MutableMap<String, Day> = mutableMapOf()
        val heat = (0 until 7).map { _ -> MutableList(24) { 0.0 } }
        val genres = FloatCounter<String>(); val decades = FloatCounter<String>(); val formats = FloatCounter<String>(); val quality = FloatCounter<String>(); val ages = FloatCounter<String>()
        val tracksHeard = mutableSetOf<Long>(); val albumsHeard = mutableSetOf<Long>(); val artists = mutableSetOf<String>()
        var seconds = 0.0
        var plays = 0
        val sessions: MutableList<Dict> = mutableListOf()
        for (r in rows) {
            val heard = maxOf(0.0, r.numOrNull("listened") ?: 0.0)
            seconds += heard
            plays += r.int("counted")
            val when_ = local(r.num("started_at"))
            val d = perDay.getOrPut(when_.date().isoformat()) { Day(0.0, 0) }
            d.seconds += heard
            d.listens += 1
            heat[when_.weekday()][when_.hour] += heard
            val g = re.split("[,;/]", r.strOrNull("genre") ?: "")[0].strip()
            genres[if (g.isNotEmpty()) g.cut(0, 1).upper() + g.cut(1) else "Unknown"] += heard
            val year = r.intOrNull("year") ?: 0
            decades[if (year != 0) "${year.floorDiv(10) * 10}s" else "Unknown"] += heard
            val path = r.str("track_path")
            val fmt = if (truthy(r["codec"]) || "." in path) _formatOf(path, r.strOrNull("codec")) else "?"
            formats[fmt] += heard
            quality[qualityOf(fmt, r.intOrNull("sample_rate") ?: 0, r.intOrNull("bits") ?: 0)] += heard
            val age = _age(when_.year, year)
            if (!age.isNullOrEmpty()) {
                ages[age] += heard
            }
            if (truthy(r["track_id"])) {
                tracksHeard.add(r.long("track_id"))
            }
            if (truthy(r["album_id"])) {
                albumsHeard.add(r.long("album_id"))
            }
            artists.add(database.oneCase((r["album_artist"] or { r["artist"] }) as String?))
            val s = if (sessions.isNotEmpty()) sessions.last() else null
            if (s != null && r.num("started_at") - s.num("end") <= SESSION_GAP) {
                s["end"] = maxOf(s.num("end"), r.num("ended_at"))
                s["seconds"] = s.num("seconds") + heard
                s["listens"] = s.int("listens") + 1
            } else {
                sessions.add(dictOf("start" to r["started_at"], "end" to r["ended_at"], "seconds" to heard, "listens" to 1))
            }
        }

        // streaks: consecutive days with some listening
        val active = perDay.keys.sorted()
        var run = 0; var longest = run
        var longestEnd: String? = null
        var prev: datetime.date? = null
        for (day in active) {
            val dd = datetime.date.fromisoformat(day)
            run = if (prev != null && (dd - prev).days == 1) run + 1 else 1
            if (run > longest) {
                longest = run; longestEnd = day
            }
            prev = dd
        }
        val today = local(now).date()
        var current = 0
        if (prev != null && (today - prev).days <= 1) {
            current = run
        }
        val busiest = if (perDay.isNotEmpty()) perDay.entries.maxByOrNull { kv -> kv.value.seconds } else null
        val longestSession = if (sessions.isNotEmpty()) sessions.maxByOrNull { s -> s.num("end") - s.num("start") } else null

        // skips and completion
        val closed = rows.filter { r -> r["outcome"] in listOf<Any?>("finished", "skipped", "stopped") }
        val outcomes = Counter(closed.map { r -> r.str("outcome") })
        val withDur = closed.filter { r -> r.num("duration") > 0 }
        val completion = if (withDur.isNotEmpty()) truediv(withDur.sumOf { r -> minOf(1.0, truediv(r.numOrNull("listened") ?: 0.0, r.num("duration"))) }, len(withDur)) else null
        val skipped: MutableMap<String, Dict> = mutableMapOf()
        for (r in closed) {
            val e = skipped.getOrPut(r.str("track_path")) { dictOf("title" to r["title"], "artist" to r["artist"], "album" to r["album"], "skips" to 0, "listens" to 0,
                                                     "id" to r["track_id"], "album_id" to r["album_id"], "art_hash" to r["art_hash"]) }
            e["listens"] = e.int("listens") + 1
            e["skips"] = e.int("skips") + (if (r.str("outcome") == "skipped") 1 else 0)
        }
        val mostSkipped = skipped.values.filter { e -> e.int("skips") >= 2 }.sortedWith(compareBy<Dict>({ e -> -e.int("skips") }, { e -> truediv(-e.int("skips"), e.int("listens")) }, { e -> e.str("title") })).cut(0, 10)

        // albums played start to finish: every track of the album finished, one after the other
        val full: Counter<String> = Counter()
        val albumInfo: MutableMap<String, Dict> = mutableMapOf()
        var runKey: String? = null; var runTracks = mutableSetOf<String>(); var runOk = true

        fun closeRun() {
            val need = int((library["album_tracks"] as Map<*, *>)[runKey] ?: 0)
            val key = runKey
            if (!key.isNullOrEmpty() && runOk && need >= 3 && len(runTracks) >= need) {
                full[key] += 1
            }
        }

        for (r in closed) {
            if (!eq(r["album_key"], runKey) || r.str("track_path") in runTracks) {
                closeRun()
                runKey = r.str("album_key"); runTracks = mutableSetOf(); runOk = true
                albumInfo[r.str("album_key")] = dictOf("album" to r["album"], "artist" to (r["album_artist"] or { r["artist"] }), "id" to r["album_id"], "art_hash" to r["art_hash"])
            }
            runTracks.add(r.str("track_path"))
            runOk = runOk && r.str("outcome") == "finished"
        }
        closeRun()

        return dictOf(
            "days" to days,
            "tz" to round(truediv(local(now).utcoffset()!!.totalSeconds(), 60)),
            "totals" to dictOf(
                "seconds" to round(seconds),
                "listens" to len(rows),
                "plays" to plays,
                "tracks" to len(tracksHeard),
                "albums" to len(albumsHeard),
                "artists" to len(artists),
                "first" to (if (rows.isNotEmpty()) rows[0]["started_at"] else null),
                "days_active" to len(perDay),
            ),
            "per_day" to perDay.entries.sortedBy { it.key }.map { (k, v) -> dictOf("day" to k, "seconds" to round(v.seconds), "listens" to v.listens) },
            "busiest_day" to (if (busiest != null) dictOf("day" to busiest.key, "seconds" to round(busiest.value.seconds), "listens" to busiest.value.listens) else null),
            "streak" to dictOf("current" to current, "longest" to longest, "longest_end" to longestEnd),
            "longest_session" to (if (longestSession != null) longestSession.entries.associate { (k, v) -> k to long(kotlin.math.round(float(v))) }.toMutableMap() else null),
            "sessions" to len(sessions),
            "heatmap" to heat.map { row -> row.map { v -> round(v) } },   // [weekday, Monday first][hour]
            "genres" to _ranked(FloatCounter<String>().apply { putAll(database.oneSpelling(genres)) }),
            "decades" to _ranked(decades, null).sortedWith(compareBy<Dict>({ d -> d["label"] == "Unknown" }, { d -> d.str("label") })),
            "formats" to _ranked(formats, null),
            "quality" to _ranked(quality, null),
            "ages" to AGES.filter { a -> ages[a] != 0.0 }.map { a -> dictOf("label" to a, "seconds" to round(ages[a])) },
            "library" to dictOf("albums" to len(albumsHeard), "albums_total" to library["albums"], "tracks" to len(tracksHeard), "tracks_total" to library["tracks"]),
            "outcomes" to listOf("finished", "skipped", "stopped").associate { o -> o to outcomes[o] }.toMutableMap(),
            "skip_rate" to (if (closed.isNotEmpty()) truediv(outcomes["skipped"], len(closed)) else null),
            "completion" to completion,
            "most_skipped" to mostSkipped,
            "full_albums" to full.values.sum(),
            "top_full_albums" to full.mostCommon(10).map { (k, n) -> dictOf(*albumInfo[k]!!.pairs, "times" to n) },
        )
    }

    fun listeningStats(days: Int? = null, zone: datetime.tzinfo = datetime.UTC, now: Double? = null): Dict {
        val now = now ?: time.time()
        val since = if (days != null && days != 0) now - days * 86400.0 else 0.0
        // an album "start to finish": each disc of a set the owner made counts as the album it was, a set made one disc as one album
        val key = "CASE WHEN d.merged THEN d.album_key ELSE ${database.HOME_KEY} END AS key"
        val perAlbum = "SELECT $key, COUNT(*) AS n FROM tracks t JOIN albums a ON a.id = t.album_id LEFT JOIN set_discs d ON d.disc_key = t.home_key GROUP BY 1"
        val albumTracks = database.query(perAlbum).associate { r -> r["key"] to r["n"] }.toMutableMap()
        val nTracks = database.query("SELECT COUNT(*) AS n FROM tracks WHERE album_id IS NOT NULL")[0]["n"]
        val library = dictOf("albums" to database.counts()["albums"], "tracks" to nTracks, "album_tracks" to albumTracks)
        return compute(_rows(since), library, now, zone, days)
    }
}
