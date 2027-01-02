package server

import base.*

/**
 * wax-player: bookmarks in the episodes of podcasts
 * A place in an episode that somebody wants to find again, with a color and a few words if they like. Each profile's own, like all it does with
 * podcasts (server/podcasts.py), and in no answer about anybody else, no log and no search. The client makes a mark's id at the tap, so one that
 * is told twice, now and later (server/outbox.py), is one mark. An id stays with its episode and its place, whatever is said later: only the color and the words
 * change, each by the later time.
 *
 * A mark that is taken away stays away, whatever is told of it later: nothing of it is kept but its id, for a year. */
object podcastmarks {
    val MARKS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.podcast_marks (  -- goes with the following, as the likes and the places do
    profile    TEXT NOT NULL,
    id         TEXT NOT NULL,                 -- made by the client
    episode    INTEGER NOT NULL,              -- 0: taken away
    position   REAL NOT NULL,
    color      TEXT NOT NULL DEFAULT '',
    color_at   REAL NOT NULL DEFAULT 0,       -- the last word about it
    comment    TEXT NOT NULL DEFAULT '',
    comment_at REAL NOT NULL DEFAULT 0,
    changed    REAL NOT NULL,                 -- when it was made, or taken away
    PRIMARY KEY (profile, id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_marks_episode ON podcast_marks(episode, profile);
"""

    val ID_RE = re.compile("[A-Za-z0-9]{32}")
    val COLORS = listOf("", "yellow", "green", "blue", "pink")
    val LETTERS = 200  // of the words
    val IN_ONE = 200  // marks in an episode
    var MOST = 5000  // of a profile; and as many that were taken away are remembered
    val GONE_DAYS = 365

    val FULL = "This episode has 200 bookmarks already"
    val FULL_ALL = "There are 5,000 bookmarks already"

    class Full(words: String = "") : podcasts.PodcastError(words)

    /** The words as they are kept: line breaks stay, no other control character does. ValueError for what is no text. */
    fun clean(text: Any?): String {
        var text = text
        if (text !is String) {
            throw ValueError("comment is text")
        }
        text = text.encode("utf-8", "ignore").decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")  // no half of a character
        return text.replace("\t", " ").chars_.filter { ch -> ch == "\n" || unicodedata.category(ch) != "Cc" }.joinToString("").strip()
    }

    fun isPlace(position: Any?): Boolean {
        return position is Number && position.toDouble() in 0.0..podcasts.LONGEST  // none for what is no number, too
    }

    fun _json(row: Map<String, Any?>): Dict {
        return dictOf("id" to row["id"], "episode" to podcasts.number(row.long("episode")), "position" to row["position"], "color" to row["color"], "comment" to row["comment"])
    }

    /** The marks of the request's profile in an episode it may see, by their place. */
    fun of(row: Long): List<Dict> {
        return database.query("SELECT * FROM u.podcast_marks WHERE profile = wax_profile() AND episode = ? ORDER BY position, id", row).map { r -> _json(r) }
    }

    /** Not in Python. All marks of the request's profile, the last made first, podcasts.PAGE at a time: each with its time (`added`) and its episode, as in the
     * list of the liked ones (`item`). Those of a podcast that is no longer followed are not among them; an episode that left its feed is, and says so (`gone`).
     * The marks first and then their episodes: an episode's row is long, and a profile can have MOST of them. */
    fun all(start: Int = 0): Dict {
        val total: Any?
        val marks: List<sqlite3.Row>
        val episodes: List<sqlite3.Row>
        val pictures: Map<String, String>
        val from = " FROM u.podcast_marks b JOIN u.podcast_episodes e ON e.id = b.episode JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = b.profile" +
            " AND f.ended IS NULL WHERE b.profile = wax_profile()"
        database.lock().hold {
            val c = database.conn()
            total = c.execute("SELECT COUNT(*)$from").fetchone()!![0]
            marks = c.execute("SELECT b.*$from ORDER BY b.changed DESC, b.id LIMIT ? OFFSET ?", podcasts.PAGE + 1, maxOf(0, minOf(start, 1_000_000))).fetchall()
            val ids = marks.cut(0, podcasts.PAGE).map { m -> m.long("episode") }.distinct()
            episodes = c.execute(
                "${podcasts._WORDS}, p.title AS podcast_title, p.picture${podcasts._FROM} JOIN u.podcasts p ON p.id = e.podcast" +
                " WHERE e.id IN (${ids.joinToString(",") { "?" }})",
                *ids.toTypedArray(),
            ).fetchall()
            pictures = episodes.map { r -> r.str("picture") }.distinct().associateWith { p -> podcastpictures.known(p) }
        }
        val items = episodes.associate { r ->
            r.long("id") to dictOf(*podcasts._episode(r).pairs, "podcast_title" to r["podcast_title"], "art_hash" to pictures.getValue(r.str("picture")))
        }
        return dictOf(
            "total" to total,
            "items" to marks.cut(0, podcasts.PAGE).map { m -> dictOf(*_json(m).pairs, "added" to m["changed"], "item" to items.getValue(m.long("episode"))) },
            "more" to (len(marks) > podcasts.PAGE),
        )
    }

    /** A number that is another one after each change to the marks of the request's profile in this episode, 0 for none: with the state of what
     * plays (player.state), so that a client reads them again when somebody marked a place on another device. It says nothing of the marks. */
    fun turn(row: Long): Long {
        val said = database.query(
            "SELECT COUNT(*) AS n, TOTAL(changed) AS made, TOTAL(color_at) AS color, TOTAL(comment_at) AS comment FROM u.podcast_marks" +
            " WHERE +profile = wax_profile() AND episode = ?",   // +: by the index of the episode, not through all marks of the profile
            row,
        )[0]
        return if (truthy(said["n"])) zlib.crc32(repr(listOf("n", "made", "color", "comment").map { k -> said[k] }).encode()) or { 1L } else 0L
    }

    fun _here(c: sqlite3.Connection, who: String, mark: String): sqlite3.Row? {
        return c.execute("SELECT * FROM u.podcast_marks WHERE profile = ? AND id = ?", who, mark).fetchone()
    }

    // ── by hand ──

    /** The row of an episode this profile may see; or that it names, as in the outbox: an "Undo" in one that left its feed, where the mark was
     * all this profile had. */
    fun _episode(c: sqlite3.Connection, who: String, asked: Any?, names: Dict): Long {
        try {
            return podcasts.ofMine(asked).long("id")
        } catch (e: podcasts.NotHere) {
            val row = podcasts.saidLater(c, who, names["podcast"], asked, names["title"], names["published"])
            if (row == null) {
                throw e
            }
            return row
        }
    }

    /** Makes a mark, or changes the color or the words of one that is here. */
    fun change(body: Dict): Dict {
        val mark = body["id"]; val color = body["color"]; var comment = body["comment"]
        if (mark !is String || ID_RE.fullmatch(mark) == null) {
            throw podcasts.PodcastError("id has 32 letters and digits")
        }
        if (color != null && (color !is String || color !in COLORS)) {
            throw podcasts.PodcastError("There is no such color")
        }
        if (comment != null) {
            try {
                comment = clean(comment)
            } catch (e: ValueError) {
                throw podcasts.PodcastError(str(e))
            }
            if (len(comment as String) > LETTERS) {
                throw podcasts.PodcastError("The text is too long: $LETTERS characters at most")
            }
        }
        val who = profiles.chosen(profiles.current()); val now = time.time()
        database.lock().hold {
            val c = database.conn()
            val old = _here(c, who, mark)
            if (old != null && old.long("episode") == 0L) {
                return dictOf("id" to mark, "gone" to true)
            }
            if (old == null && "position" !in body) {
                throw podcasts.NotHere()
            }
            val row = _episode(c, who, if (old != null) podcasts.number(old.long("episode")) else body["episode"], body)
            if (old == null && !isPlace(body["position"])) {
                throw podcasts.PodcastError("position is a number of seconds")
            }
            try {
                c.execute(  // by hand: the last word, whatever the clock says
                    "UPDATE u.podcast_marks SET color_at = CASE WHEN ? THEN 0 ELSE color_at END, comment_at = CASE WHEN ? THEN 0 ELSE comment_at END" +
                    " WHERE profile = ? AND id = ?",
                    color != null, comment != null, who, mark,
                )
                write(c, who, mark, row, if (old != null) old.num("position") else body.num("position"), color as String?, comment as String?, now)
                c.commit()
            } catch (e: Throwable) { if (e is BaseException) throw e
                c.rollback()
                throw e
            }
            return _json(_here(c, who, mark)!!)
        }
    }

    /** Always works: also when podcasts are switched off, or this one is no longer followed. One that is not known is written down too: the line
     * that makes it may still be on its way (server/outbox.py). */
    fun takeAway(mark: Any?): Dict {
        if (mark !is String || ID_RE.fullmatch(mark) == null) {
            throw podcasts.PodcastError("id has 32 letters and digits")
        }
        val who = profiles.chosen(profiles.current())
        database.lock().hold {
            val c = database.conn()
            gone(c, who, mark, time.time())
            c.commit()
        }
        return dictOf("id" to mark, "gone" to true)
    }

    // ── inside the database's lock, for both ways; the caller commits ──

    /** A mark as it was at that time; None: nothing was said of it. True when that changed something. Who follows the podcast was looked at. */
    fun write(c: sqlite3.Connection, who: String, mark: String, row: Long, position: Double, color: String?, comment: String?, at: Double): Boolean {
        data class Limit(val sql: String, val values: List<Any?>, val most: Int, val why: String)
        val new = _here(c, who, mark) == null
        if (new) {
            for ((sql, values, most, why) in listOf(
                Limit("SELECT COUNT(*) FROM u.podcast_marks WHERE profile = ? AND episode = ?", listOf(who, row), IN_ONE, FULL),
                Limit("SELECT COUNT(*) FROM u.podcast_marks WHERE profile = ? AND episode > 0", listOf(who), MOST, FULL_ALL),
            )) {
                if (int(c.execute(sql, *values.toTypedArray()).fetchone()!![0]) >= most) {
                    throw Full(why)
                }
            }
            c.execute("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, ?, ?, ?)", who, mark, row, round(position, 1), at)
        }
        var said = 0
        if (color != null) {
            said += c.execute(
                "UPDATE u.podcast_marks SET color = ?, color_at = ? WHERE profile = ? AND id = ? AND episode > 0 AND color_at < ?", color, at, who, mark, at,
            ).rowcount
        }
        if (comment != null) {
            said += c.execute(
                "UPDATE u.podcast_marks SET comment = ?, comment_at = ? WHERE profile = ? AND id = ? AND episode > 0 AND comment_at < ?",
                comment, at, who, mark, at,
            ).rowcount
        }
        return new || said > 0
    }

    /** Taken away, for good. One that is not here yet too: the line that makes it may come later. */
    fun gone(c: sqlite3.Connection, who: String, mark: String, at: Double): Boolean {
        val taken = c.execute(
                "INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, 0, 0, ?)" +
                " ON CONFLICT(profile, id) DO UPDATE SET episode = 0, position = 0, color = '', color_at = 0," +
                " comment = '', comment_at = 0, changed = excluded.changed" +
                " WHERE episode > 0",
                who, mark, at,
            ).rowcount >
            0
        if (taken) {  // at once: `tidy` comes only now and then, and anybody may send ids that nobody knows
            c.execute(
                "DELETE FROM u.podcast_marks WHERE profile = ? AND id IN" +
                " (SELECT id FROM u.podcast_marks WHERE profile = ? AND episode = 0 ORDER BY changed DESC, id LIMIT -1 OFFSET ?)",
                who, who, MOST,
            )
        }
        return taken
    }

    /** A line of the outbox. ValueError: it makes no sense; podcasts.NotHere: no such episode, or not this profile's; Full. */
    fun saidLater(c: sqlite3.Connection, who: String, line: Dict, at: Double): Boolean {
        val mark = line["mark"]
        if (mark !is String || ID_RE.fullmatch(mark) == null) {
            throw ValueError("mark")
        }
        if (line["gone"] == true) {
            return gone(c, who, mark, at)
        }
        if (!podcasts.ready()) {
            throw podcasts.Off()
        }
        val color = line["color"]; var comment = line["comment"]
        if ("gone" in line || !isPlace(line["position"]) || !(color == null || (color is String))) {
            throw ValueError("line")
        }
        comment = if (comment == null) null else clean(comment).cut(0, LETTERS).strip()  // nobody can be asked for a shorter one
        val row = podcasts.saidLater(c, who, line["podcast"], line["episode"], line["title"], line["published"])
        if (row == null) {
            throw podcasts.NotHere()
        }
        val old = _here(c, who, mark)
        if (old != null && old.long("episode") == 0L) {
            return false
        }
        return write(c, who, mark, row, line.num("position"), if (color == null) null else if (color in COLORS) color else "", comment, at)
    }

    /** With podcasts.tidy: those of who no longer follows, and what was taken away long ago. */
    fun tidy(c: sqlite3.Connection) {
        c.execute(
            "DELETE FROM u.podcast_marks /* every profile */ WHERE episode > 0 AND NOT EXISTS (SELECT 1 FROM u.podcast_episodes e" +
            " JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = podcast_marks.episode AND f.profile = podcast_marks.profile)",
        )
        c.execute("DELETE FROM u.podcast_marks /* every profile */ WHERE episode = 0 AND changed < ?", time.time() - GONE_DAYS * 86400)
    }
}
