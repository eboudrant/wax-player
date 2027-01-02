package server

import base.*

/** Not in Python. A playlist for each decade, that follows the library by itself (server-kotlin/shared/decades.md, cases/decades.json).
 *
 * Its mark is its id, "decade-1990-" and the profile's: so there is one at most, also after two clicks at the same moment, and nothing else is kept of it. In user.db it
 * is a playlist like the others, without lines; what is in it is read from the library each time it is asked for, by the year that its albums show.
 * It is made by playing it (`made`), and comes among the playlists then. Before that its page can be looked at all the same. */
object decades {
    val log = logging.getLogger("wax-player")

    val EARLY = 1950  // all before it stand in one, whose number is 0
    val LEAST = 10  // tracks, before a decade is offered; one that was made stays
    val _ID = re.compile("decade-([0-9]{4})-(.+)")
    val FOLLOWS = "this playlist follows your library by itself, so its tracks cannot be changed"
    val MOST_LINES = 5000  // on its page: `tracks` says how many there are, and playing it takes all

    // its albums in their order first, then their tracks: names are compared once for each album, not for each track
    val _ALBUMS = "WITH al AS MATERIALIZED (SELECT id, title, art_hash, year, ROW_NUMBER() OVER (ORDER BY year, name_order(artist), name_order(title), id) AS n" +
        " FROM albums WHERE year BETWEEN ? AND ?)"
    val _TRACKS = " FROM al a JOIN tracks t ON t.album_id = a.id ORDER BY a.n, t.album_disc, ${database.TRACK_NO}, t.path"

    fun idOf(of: Int): String = "decade-${of.toString().padStart(4, '0')}-${profiles.current()}"

    /** The decade of a playlist's id; null: it is an ordinary one, or another profile's. */
    fun ofId(playlist: String): Int? {
        val m = _ID.fullmatch(playlist) ?: return null
        val of = int(m.group(1)!!)
        return if (m.group(2) == profiles.current() && (of == 0 || of >= EARLY && of % 10 == 0)) of else null
    }

    fun nameOf(of: Int): String = if (of == 0) "Before $EARLY" else "${of}s"

    /** Its first and its last year. An album without a year (0) is in none. */
    fun _years(of: Int): Pair<Int, Int> = if (of == 0) Pair(1, EARLY - 1) else Pair(of, of + 9)

    /** GET /api/decades: each that has music enough or was made, the oldest first. */
    fun listing(): Dict {
        database.lock().hold {
            val c = database.conn()
            val made = c.execute("SELECT id FROM u.playlists WHERE profile = wax_profile() AND deleted_at IS NULL AND id LIKE 'decade-%'").mapNotNull { r -> ofId(r[0] as String) }
            val there = c.execute(
                "SELECT CASE WHEN year < $EARLY THEN 0 ELSE year / 10 * 10 END AS decade, SUM(track_count) AS tracks, SUM(duration) AS duration" +
                " FROM albums WHERE year > 0 GROUP BY 1",
            ).associate { r -> r.int("decade") to r }
            val all = (there.filter { (_, r) -> r.long("tracks") >= LEAST }.keys + made).sorted()
            return dictOf("decades" to all.map { of ->
                dictOf(
                    "decade" to of, "name" to nameOf(of), "playlist" to idOf(of), "made" to (of in made),
                    "tracks" to (there[of]?.long("tracks") ?: 0L), "duration" to (there[of]?.num("duration") ?: 0.0),
                )
            })
        }
    }

    /** What the list and the page of playlists say of it, in place of what its own lines would say. `row`: of u.playlists. */
    fun brief(c: sqlite3.Connection, row: Map<String, Any?>, of: Int): Dict {
        val (from, to) = _years(of)
        val n = c.execute(
            "SELECT COALESCE(SUM(track_count), 0) AS tracks, COALESCE(SUM(duration), 0.0) AS duration," +
            " COUNT(*) || ' ' || COALESCE(SUM(id), 0) || ' ' || COALESCE(SUM(id % 9973 * (id % 9967)), 0) || ' ' || COALESCE(MAX(added_at), 0) AS has" +
            " FROM albums WHERE year BETWEEN ? AND ?",
            from, to,
        ).fetchone()!!
        val covers = c.execute(
            "SELECT a.art_hash FROM albums a WHERE a.year BETWEEN ? AND ? AND a.art_hash != '' ORDER BY a.year, a.id LIMIT ?",
            from, to, playlists.COVERS,
        ).map { r -> r[0] }
        // another number once the library has other music of it, the same one after a restart; one more with each change of its name
        val rev = zlib.crc32("${s(n["has"])} ${s(n["tracks"])}".encode()) % 2_000_000 * 1000 + row.long("rev") % 1000
        return dictOf("decade" to of, "tracks" to n["tracks"], "duration" to n["duration"], "covers" to covers, "rev" to rev)
    }

    /** As a row of u.playlists, for one that was not made, or was deleted. */
    fun unmade(of: Int): Map<String, Any?> {
        return mapOf("id" to idOf(of), "name" to nameOf(of), "created" to 0.0, "changed" to 0.0, "rev" to 0L, "deleted_at" to null)
    }

    /** Its tracks as the lines of a playlist. The number of a line is its track's: each is in it once. */
    fun lines(c: sqlite3.Connection, of: Int): List<Dict> {
        val (from, to) = _years(of)
        return c.execute(
            _ALBUMS + " SELECT t.id AS item, t.id, ${database.TITLE} AS title, ${database.ARTIST} AS artist, a.title AS album, t.album_id, a.art_hash, t.duration, a.year," +
            " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'track' AND l.key = t.path) AS liked$_TRACKS LIMIT ?",
            from, to, MOST_LINES,
        ).fetchall().map { r -> dictOf(*r.toDict().pairs, "liked" to truthy(r["liked"])) }
    }

    /** The numbers of its tracks, for the queue. */
    fun tracks(of: Int): List<Long> {
        val (from, to) = _years(of)
        return database.query("$_ALBUMS SELECT t.id$_TRACKS", from, to).map { r -> r.long("id") }
    }

    /** How many there are, without reading them. */
    fun count(of: Int): Long {
        val (from, to) = _years(of)
        return database.query("SELECT COALESCE(SUM(track_count), 0) AS n FROM albums WHERE year BETWEEN ? AND ?", from, to)[0].long("n")
    }

    /** One that may be a decade's began to play. Nobody hears of a fault in this: the music plays. `quiet`: this person is incognito, so nothing is kept. */
    fun played(playlist: String, quiet: Boolean) {
        if (!quiet) {
            try {
                made(playlist)
            } catch (e: Exception) {
                log.warning("playlists: one of a decade was not made: %s", traceback.kindName(e))
            }
        }
    }

    /** It was played: it stands among the playlists from now on. One that was deleted is a new one. Not when the profile has all the playlists it may have. */
    fun made(playlist: String) {
        val of = ofId(playlist) ?: return
        database.lock().hold {
            val c = database.conn()
            val there = c.execute("SELECT deleted_at FROM u.playlists WHERE id = ? AND profile = wax_profile()", playlist).fetchone()
            if (there != null && there["deleted_at"] == null || !profiles.exists(profiles.current())) {
                return
            }
            val now = time.time()
            if (there != null) {
                c.execute("UPDATE u.playlists SET deleted_at = NULL, name = ?, created = ?, changed = ?, rev = rev + 1 WHERE id = ? AND profile = wax_profile()", nameOf(of), now, now, playlist)
            } else if (int(c.execute("SELECT COUNT(*) FROM u.playlists WHERE profile = wax_profile()").fetchone()!![0]) < playlists.MOST_LISTS) {
                c.execute("INSERT INTO u.playlists (id, profile, name, created, changed) VALUES (?, ?, ?, ?, ?)", playlist, profiles.current(), nameOf(of), now, now)
            }
            c.commit()
        }
    }
}
