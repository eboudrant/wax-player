package server

import base.*
import kotlin.math.abs

/**
 * wax-player: podcasts
 * A podcast is one row for the house and is fetched once, however many follow it. Who follows it, where somebody stopped in an episode and what
 * was played are each profile's own. For a profile that does not follow it, a podcast and its episodes are not there (NotHere), the same as for
 * a number that does not exist: at home that is order, not a lock.
 *
 * A podcast is added in two steps: `look` fetches what is at an address and says what it is, with a word (`found`) for `add`. So what is added
 * is what was looked at, and only one request in the whole server takes an address. The feed's address may hold somebody's own key: it is in no
 * log and no error, and only a follower is told it.
 *
 * An episode's number (from NUMBERS up, `number`) is never used again, as a place must not land on another episode. One that left its feed stays
 * as long as somebody has a place in it. A feed that fails, or that is suddenly empty, takes nothing away.
 * A podcast no longer followed can come back with its places for 30 days.
 *
 * What the publisher sends: server/outward.py fetches it, server/podcastfeed.py makes plain words of it. */
object podcasts {
    val log = logging.getLogger("wax-player")

    val PODCASTS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.podcasts (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    feed      TEXT NOT NULL UNIQUE,           -- may hold somebody's key
    title     TEXT NOT NULL,
    author    TEXT NOT NULL DEFAULT '',
    about     TEXT NOT NULL DEFAULT '',
    picture   TEXT NOT NULL DEFAULT '',       -- its address
    etag      TEXT NOT NULL DEFAULT '',       -- of the feed, as the publisher said it
    modified  TEXT NOT NULL DEFAULT '',
    looked    REAL NOT NULL DEFAULT 0,        -- when it was last read
    due       REAL NOT NULL DEFAULT 0,        -- when to look again
    failures  INTEGER NOT NULL DEFAULT 0      -- in a row
);
CREATE TABLE IF NOT EXISTS u.podcast_episodes (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    podcast   INTEGER NOT NULL,
    key       TEXT NOT NULL,                  -- podcastfeed.Episode.key
    url       TEXT NOT NULL,
    title     TEXT NOT NULL,
    notes     TEXT NOT NULL,
    links     TEXT NOT NULL,                  -- one a line
    published INTEGER NOT NULL,
    duration  INTEGER NOT NULL,
    seen      REAL NOT NULL,                  -- first
    place     INTEGER NOT NULL,               -- in the feed, 0 the newest
    gone      REAL,                           -- since when it is no longer in the feed
    size      INTEGER NOT NULL DEFAULT 0,     -- of its file, in bytes, once it was seen; what follows is of the file of that size (episodeformat.py)
    codec     TEXT NOT NULL DEFAULT '',
    sample_rate INTEGER NOT NULL DEFAULT 0,
    bits      INTEGER NOT NULL DEFAULT 0,
    lead      INTEGER NOT NULL DEFAULT 0,     -- bytes in front of its sound
    length    REAL NOT NULL DEFAULT 0,        -- seconds, once they were measured
    UNIQUE (podcast, key)
);
CREATE TABLE IF NOT EXISTS u.podcast_follows (
    profile   TEXT NOT NULL,
    podcast   INTEGER NOT NULL,
    since     REAL NOT NULL,                  -- what came later is new
    first     INTEGER NOT NULL DEFAULT 0,     -- and the one that was the newest then
    ended     REAL,                           -- no longer followed
    PRIMARY KEY (profile, podcast)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_follows_podcast ON podcast_follows(podcast);
CREATE TABLE IF NOT EXISTS u.podcast_places (
    profile   TEXT NOT NULL,
    episode   INTEGER NOT NULL,
    position  REAL NOT NULL DEFAULT 0,
    played    INTEGER NOT NULL DEFAULT 0,
    changed   REAL NOT NULL,
    PRIMARY KEY (profile, episode)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_places_episode ON podcast_places(episode);
CREATE TABLE IF NOT EXISTS u.podcast_likes (  -- goes with the following, as the places do: its number stays the episode's as long as the like is here
    profile   TEXT NOT NULL,
    episode   INTEGER NOT NULL,
    liked     INTEGER NOT NULL,               -- 0: taken back, which is a word too, for what is told later
    since     REAL NOT NULL,                  -- when it was liked: the order of the list
    changed   REAL NOT NULL,                  -- the last word about it
    PRIMARY KEY (profile, episode)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS u.podcast_likes_episode ON podcast_likes(episode);
"""
    val FILE_COLUMNS = listOf(  // not in the first version
        listOf("size", "INTEGER NOT NULL DEFAULT 0"),
        listOf("codec", "TEXT NOT NULL DEFAULT ''"),
        listOf("sample_rate", "INTEGER NOT NULL DEFAULT 0"),
        listOf("bits", "INTEGER NOT NULL DEFAULT 0"),
        listOf("lead", "INTEGER NOT NULL DEFAULT 0"),
        listOf("length", "REAL NOT NULL DEFAULT 0"),
    )
    val HEARD_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.podcast_heard (  -- the last day somebody listened to it, and nothing more: for server/episodeahead.py only, in no answer
    profile   TEXT NOT NULL,
    podcast   INTEGER NOT NULL,
    day       INTEGER NOT NULL,               -- since 1970
    PRIMARY KEY (profile, podcast)
) WITHOUT ROWID;
"""

    fun setup(c: sqlite3.Connection) {
        c.executescript(PODCASTS_SCHEMA + podcastmarks.MARKS_SCHEMA)
        c.createFunction("wax_episode_name", 2, ::episodeName, deterministic = true)
        c.execute("CREATE TEMP TABLE IF NOT EXISTS episode_names (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)")  // made anew at each start: name_them
        val has = c.execute("PRAGMA u.table_info(podcast_episodes)").map { r -> r.str("name") }.toMutableSet()
        for ((column, what) in FILE_COLUMNS) {
            if (column !in has) {
                c.execute("ALTER TABLE u.podcast_episodes ADD COLUMN $column $what")
            }
        }
        if (c.execute("SELECT 1 FROM u.sqlite_master WHERE name = 'podcast_heard'").fetchone() != null) {
            return
        }
        c.commit()
        c.execute("BEGIN")  // both or nothing: a table that is there is never filled again
        c.execute(HEARD_SCHEMA)  // its days so far: from the places, once
        c.execute(
            "INSERT OR IGNORE INTO u.podcast_heard (profile, podcast, day) SELECT s.profile, e.podcast, CAST(MAX(s.changed) / 86400 AS INTEGER)" +
            " FROM u.podcast_places s JOIN u.podcast_episodes e ON e.id = s.episode" +
            " WHERE (s.played OR s.position >= ?) AND s.changed <= ? GROUP BY s.profile, e.podcast",
            HEARD, time.time(),
        )
        c.commit()
    }

    val NUMBERS = 100_000_000_000L  // an episode's number for the player: above every track, below those of another server (otherserver.FOREIGN)
    var MOST_OF_ONE = 50; var MOST = 200  // podcasts of a profile, podcasts of the server
    val HEARD = 30.0  // seconds of an episode: that is listening
    val LISTENED = 40  // days: a podcast that was not listened to for longer gets nothing ahead of time (server/episodeahead.py). The owner's number
    val KEEP_DAYS = 30  // one that is no longer followed
    val WORD_SECONDS = 600; val WORDS = 5  // how long what was found can be added, and how many of a profile wait
    var PAGE = 50  // episodes in one answer
    val HOUR = 3600.0
    val TIDY_SECONDS = 6 * HOUR
    val CHECK_SECONDS = 60.0  // one podcast is looked at by hand no more often than this

    open class PodcastError(message: String, var status: Int = 400) : ValueError(message)

    val SETTING = "podcasts"  // in settings.json: an experiment, off until an admin turns it on in Settings > Experimental

    fun isOn(): Boolean {
        return renderers.loadSettings()[SETTING] == true
    }

    /** Whether there are podcasts here. Not: nothing of them is answered, fetched or played, and what is kept stays for when they are on again. */
    fun ready(): Boolean {
        return config.METADATA_ONLINE && isOn()
    }

    /** For Settings. `off`: why it cannot be turned on, "" when it can. */
    fun public(): Dict {
        return dictOf("on" to isOn(), "off" to (if (config.METADATA_ONLINE) "" else config.staysOffline("To use podcasts")),
            *(if (tell.there()) arrayOf("news" to tell.isOn()) else arrayOf()))  // not in Python
    }

    /** For player.switch_podcasts only, which ends what plays. */
    fun turnOn(on: Boolean) {
        renderers.saveSettings(SETTING to on)
        if (on) {
            _wake.set()
        } else if (tell.there()) {  // not in Python
            tell.forgetAll()
        }
    }

    /** Podcasts are switched off. */
    class Off(words: String = "") : Exception(words)

    /** There is no such podcast or episode, or this profile does not follow it: the answer never says which. */
    class NotHere(words: String = "") : KeyError(words)

    fun number(episode: Long): Long {
        return NUMBERS + episode
    }

    /** Whether a number is an episode's, there or not: never a track's. */
    fun isOne(asked: Long): Boolean {
        return NUMBERS < asked && asked < 2 * NUMBERS
    }

    /** The row of an episode's number. */
    fun _row(asked: Any?): Long {
        if (asked !is Int && asked !is Long || !isOne(long(asked))) {
            throw NotHere()
        }
        return long(asked) - NUMBERS
    }

    // ── what the publisher has ────────────────────────────────

    val NO_FEED = "No podcast was found at this address"
    var AGAIN = "Look at the link again first"
    val NAMED = 3  // feeds of one page that are tried
    val _FOLLOWED = "EXISTS (SELECT 1 FROM u.podcast_follows f /* every profile */ WHERE f.podcast = p.id AND f.ended IS NULL)"

    fun _read(address: String, known: Map<String, String?>? = null): Pair<outward.Answer, ByteArray> {
        return with_(outward.open(address, outward.FEED, known)) { answer ->
            Pair(answer, b("").join(iter(answer::read, b(""))))
        }!!
    }

    /** One address, one podcast: also when it is written for an app, or with http. */
    fun _address(link: String): String {
        var link = link
        link = re.sub("""^(?:feed|itpc|pcast):(?://(?!/))?(?=\S)""", "", link.strip(), flags = re.I)
        return re.sub("^http://", "https://", if ("://" in link) link else "https://$link", flags = re.I)
    }

    /** (the feed's address, the feed): at this address, or named by the page there. */
    fun _find(link: String): Triple<String, podcastfeed.Feed, outward.Answer> {
        var link = link
        link = _address(link)
        var (answer, data) = _read(link)
        if (podcastfeed.looksLikeFeed(data)) {
            suppress<podcastfeed.NoFeed> {
                return Triple(link, podcastfeed.read(data), answer)
            }
            throw PodcastError(NO_FEED, 404)
        }
        var empty: Triple<String, podcastfeed.Feed, outward.Answer>? = null
        for (named in podcastfeed.namedIn(data.cut(0, outward.PAGE.most.toInt()), answer.at).cut(0, NAMED)) {  // the first with something to listen to
            link = _address(named)
            try {
                val (answer_, data_) = _read(link); answer = answer_; data = data_
                val feed = podcastfeed.read(data)
                if (feed.episodes.isNotEmpty()) {
                    return Triple(link, feed, answer)
                }
                empty = empty ?: Triple(link, feed, answer)
            } catch (e: Exception) { if (e !is podcastfeed.NoFeed && e !is outward.Refused) throw e
            }
        }
        if (empty == null) {
            throw PodcastError(NO_FEED, 404)
        }
        return empty
    }

    var _found: MutableMap<String, Triple<String, String, Double>> = mutableMapOf()  // word -> (profile, the feed's address, until)
    val _foundLock = threading.Lock()

    fun _online() {
        if (!config.METADATA_ONLINE) {
            throw PodcastError("offline mode: Wax Player does not go online", 409)
        }
    }

    /** What is at an address. Nothing of it is stored but its picture (server/podcastpictures.py), and nothing is said of others who have it. */
    fun look(link: Any?): Dict {
        if (link !is String || link.strip().isEmpty()) {
            throw PodcastError("a link is needed")
        }
        _online()
        val address: String
        val feed: podcastfeed.Feed
        try {
            val (address_, feed_, _) = _find(link); address = address_; feed = feed_
        } catch (e: outward.Refused) {
            throw PodcastError(str(e), if (e.why == "busy") 503 else 502)
        }
        if (feed.episodes.isEmpty()) {
            throw PodcastError("There is nothing to listen to in this podcast", 404)
        }
        val me = profiles.current(); val now = time.time(); val word = secrets.tokenUrlsafe(24)
        _foundLock.hold {
            for (w in _found.filter { (_, f) -> f.third < now }.map { (w, _) -> w }) {
                _found.pop(w)
            }
            for (w in _found.filter { (_, f) -> f.first == me }.map { (w, _) -> w }.cut(0, -(WORDS - 1))) {  // the oldest go
                _found.pop(w)
            }
            _found[word] = Triple(me, address, now + WORD_SECONDS)
        }
        return dictOf(
            "found" to word,
            "title" to feed.title,
            "author" to feed.author,
            "about" to feed.about,
            "episodes" to len(feed.episodes),
            "art_hash" to podcastpictures.soon(feed.picture),
        )
    }

    /** This profile follows what `look` found. */
    fun add(found: Any?): Dict {
        _online()
        val waits: Triple<String, String, Double>?
        _foundLock.hold {
            waits = if (found is String) _found[found] else null
            if (waits == null || waits.first != profiles.current() || waits.third < time.time()) {
                throw PodcastError(AGAIN, 410)
            }
            _found.pop(found as String)
        }
        val address = waits!!.second
        _room(address)  // before it is asked for
        var feed: podcastfeed.Feed? = null; var answer: outward.Answer? = null
        if (database.query("SELECT 1 FROM u.podcasts p WHERE feed = ? AND $_FOLLOWED", address).isEmpty()) {  // else it is looked at each hour
            try {
                val (answer_, data_) = _read(address); answer = answer_; val data = data_
                feed = podcastfeed.read(data)
            } catch (e: outward.Refused) {
                _foundLock.hold {
                    _found[found as String] = waits  // the word was not to blame
                }
                throw PodcastError(str(e), if (e.why == "busy") 503 else 502)
            } catch (e: podcastfeed.NoFeed) {
                throw PodcastError(NO_FEED, 404)
            }
        }
        database.lock().hold {
            _room(address)
            val c = database.conn()
            val now = time.time()
            val row = c.execute("SELECT id FROM u.podcasts WHERE feed = ?", address).fetchone()
            if (row == null && feed == null) {
                throw PodcastError(AGAIN, 410)  // it went away this very moment
            }
            val podcast = if (row != null) row.long("id") else long(c.execute("INSERT INTO u.podcasts (feed, title) VALUES (?, ?)", address, feed!!.title).lastrowid)
            if (feed != null) {
                _store(c, podcast, feed!!, answer!!, now)
            }
            c.execute(
                "INSERT INTO u.podcast_follows (profile, podcast, since, first) VALUES (wax_profile(), ?, ?, ?)" +
                " ON CONFLICT(profile, podcast) DO UPDATE SET ended = NULL",   // once more: with its places, and what was new stays so
                podcast, now, _newest(c, podcast),
            )
            c.commit()
            _wake.set()  // its picture
            return _brief(c, _mine(c, podcast))
        }
    }

    /** For the podcast at this address, or for one that is here already. */
    fun _room(address: String = "") {
        database.lock().hold {
            val c = database.conn()
            val others = 
                "SELECT COUNT(*) FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL" +
                " AND podcast NOT IN (SELECT id FROM u.podcasts WHERE feed = ?)"
            if (int(c.execute(others, address).fetchone()!![0]) >= MOST_OF_ONE) {
                throw PodcastError("There can be $MOST_OF_ONE podcasts at most: take one away first", 409)
            }
            if (address.isNotEmpty() && int(c.execute("SELECT COUNT(*) FROM u.podcasts WHERE feed != ?", address).fetchone()!![0]) >= MOST) {
                throw PodcastError("There is no room for another podcast", 409)
            }
        }
    }

    fun _newest(c: sqlite3.Connection, podcast: Long): Long {
        val rows = c.execute("SELECT id, duration FROM u.podcast_episodes WHERE podcast = ? AND gone IS NULL ORDER BY place", podcast).fetchall()
        val found = podcastfeed.newest(rows.map { r -> podcastfeed.Episode(str(r["id"]), "", "", duration = r.int("duration")) })
        return if (found != null) long(found.key) else 0
    }

    val _PLAIN = re.compile("""[\x20-\x7e]{1,300}""")

    /** A header that goes back to the publisher as it came, when it is one that can. */
    fun _said(answer: outward.Answer, name: String): String {
        val text = answer.headers[name] or { "" }
        return if (_PLAIN.fullmatch(text) != null) text else ""
    }

    fun _store(c: sqlite3.Connection, podcast: Long, feed: podcastfeed.Feed, answer: outward.Answer, now: Double) {
        podcastpictures.moved(c, c.execute("SELECT picture FROM u.podcasts WHERE id = ?", podcast).fetchone()!!.str("picture"), feed.picture)
        c.execute(
            "UPDATE u.podcasts SET title = ?, author = ?, about = ?, picture = ?, etag = ?, modified = ? WHERE id = ?",
            feed.title, feed.author, feed.about, feed.picture, _said(answer, "ETag"), _said(answer, "Last-Modified"), podcast,
        )
        _begins.pop(podcast, null)
        _working.pop(podcast, null)
        if (feed.episodes.isNotEmpty()) {  // an empty one takes nothing away
            c.execute("UPDATE u.podcast_episodes SET gone = COALESCE(gone, ?) WHERE podcast = ?", now, podcast)
            c.executemany(
                "INSERT INTO u.podcast_episodes (podcast, key, url, title, notes, links, published, duration, seen, place) VALUES (?,?,?,?,?,?,?,?,?,?)" +
                " ON CONFLICT(podcast, key) DO UPDATE SET url = excluded.url, title = excluded.title, notes = excluded.notes, links = excluded.links," +
                " published = excluded.published, duration = CASE excluded.duration WHEN 0 THEN duration ELSE excluded.duration END," +
                " place = excluded.place, gone = NULL",
                feed.episodes.withIndex().map { (i, e) -> listOf(podcast, e.key, e.url, e.title, e.notes, "\n".join(e.links), e.published, e.duration, now, i) },
            )
            _tellLines(c, podcast)
            // Those that left stay for a while, without their notes: a feed that is short for a day brings them back as they were. Not without end:
            // some publishers give every episode another name each time
            val left = 
                "podcast = ? AND gone IS NOT NULL AND NOT EXISTS (SELECT 1 FROM u.podcast_places p /* every profile */ WHERE p.episode = podcast_episodes.id)" +
                " AND NOT EXISTS (SELECT 1 FROM u.podcast_likes l /* every profile */ WHERE l.episode = podcast_episodes.id AND l.liked)" +
                " AND NOT EXISTS (SELECT 1 FROM u.podcast_marks m /* every profile */ WHERE m.episode = podcast_episodes.id)" +
                " AND NOT EXISTS (SELECT 1 FROM episode_names n JOIN u.playlist_tracks t ON t.track_path = n.name WHERE n.id = podcast_episodes.id)"
            c.execute("UPDATE u.podcast_episodes SET notes = '', links = '' WHERE $left AND notes || links != ''", podcast)
            c.execute(
                "DELETE FROM u.podcast_episodes WHERE $left AND (gone < ? OR id NOT IN" +
                " (SELECT id FROM u.podcast_episodes WHERE podcast = ? AND gone IS NOT NULL ORDER BY gone DESC, place LIMIT ?))",
                podcast, now - KEEP_DAYS * 86400, podcast, podcastfeed.MOST,
            )
        }
        c.execute("UPDATE u.podcasts SET looked = ?, due = ?, failures = 0 WHERE id = ?", now, now + _soon(1.0, 1.5), podcast)
    }

    /** An hour or so, by chance: not all of them at once. */
    fun _soon(least: Double, most: Double): Double {
        return HOUR * random.uniform(least, most)
    }

    // ── looking for new episodes ──────────────────────────────

    var _unwritten = sharedMap<Long, Double>()  // when one is due whose answer could not be written down: a full disk must not ask the publisher all the time

    /** Reads its feed again. A feed that fails is asked less and less often, a day apart at most. */
    fun refresh(podcast: Long) {
        val rows = database.query("SELECT * FROM u.podcasts WHERE id = ?", podcast)
        if (rows.isEmpty()) {
            return
        }
        val p = rows[0]
        var feed: podcastfeed.Feed? = null; var answer: outward.Answer? = null
        var why = ""
        _unwritten[podcast] = time.time() + _soon(1.0, 1.5)
        try {
            val (answer_, data_) = _read(p.str("feed"), mapOf("If-None-Match" to p.str("etag").ifEmpty { null }, "If-Modified-Since" to p.str("modified").ifEmpty { null })); answer = answer_; val data = data_
            if (answer.status == 200) {
                feed = podcastfeed.read(data)
            } else if (answer.status != 304) {
                why = "answer"
            }
        } catch (e: outward.Refused) {
            why = e.why
        } catch (e: podcastfeed.NoFeed) {
            why = "no feed"
        } catch (e: Throwable) { if (e is BaseException) throw e
            why = traceback.kindName(e)  // not its words, which may hold an address
        }
        val now = time.time()
        if (why.isEmpty()) {
            try {
                database.lock().hold {
                    val c = database.conn()
                    if (feed != null) {
                        _store(c, podcast, feed!!, answer!!, now)
                    } else {  // nothing new
                        c.execute("UPDATE u.podcasts SET looked = ?, due = ?, failures = 0 WHERE id = ?", now, now + _soon(1.0, 1.5), podcast)
                    }
                    c.commit()
                    if (tell.there() && c.execute("SELECT 1 FROM u.podcast_episodes WHERE podcast = ? AND seen = ?", podcast, now).fetchone() != null) {  // not in Python
                        tell.somethingCame()
                    }
                }
                _unwritten.remove(podcast)
            } catch (e: Throwable) { if (e is BaseException) throw e
                why = traceback.kindName(e)
            }
        }
        if (why.isNotEmpty()) {
            database.lock().hold {
                val c = database.conn()
                val later = now + _soon(1.0, 1.1) * minOf(24, 1 shl minOf(p.int("failures") + 1, 5))
                c.execute("UPDATE u.podcasts SET failures = failures + 1, due = ? WHERE id = ?", later, podcast)
                c.commit()
            }
            _unwritten.remove(podcast)
            log.info("podcast %d could not be read: %s", podcast, why)  // never its address
        }
    }

    /** The feed that waits longest is read, if one is due. Only of podcasts that somebody follows. None is ever due more than about a day ahead:
     * one that is was put there while the clock was wrong. */
    fun dueStep(): Boolean {
        val now = time.time()
        val rows = database.query("SELECT id FROM u.podcasts p WHERE (due <= ? OR due > ?) AND $_FOLLOWED ORDER BY due", now, now + 48 * HOUR)
        val podcast = rows.firstOrNull { r -> (_unwritten[r.long("id")] ?: 0.0) <= now }?.long("id")
        if (podcast != null) {
            refresh(podcast)
        }
        return podcast != null
    }

    /** One picture is fetched, if one is due. Of podcasts that somebody follows. */
    fun pictureStep(): Boolean {
        val rows = database.query("SELECT picture FROM u.podcasts p WHERE picture != '' AND $_FOLLOWED")
        val address = rows.firstOrNull { r -> podcastpictures.due(r.str("picture")) }?.str("picture") ?: ""
        if (address.isNotEmpty()) {
            podcastpictures.fetch(address)
        }
        return address.isNotEmpty()
    }

    var _wake = threading.Event()

    fun startBackground() {
        fun loop() {
            var tidied = time.monotonic()
            while (true) {
                _wake.wait(20)
                _wake.clear()
                try {
                    if (config.METADATA_ONLINE && ready() && (dueStep() or (ready() && pictureStep()))) {
                        _wake.set()  // perhaps there is another one
                    } else {
                        tell.roundOver()  // not in Python
                    }
                } catch (e: Throwable) { if (e is BaseException) throw e
                    log.warning("podcasts: %s", traceback.kindName(e))  // not its words, which may hold an address
                }
                if (time.monotonic() - tidied > TIDY_SECONDS) {
                    tidied = time.monotonic()
                    _tidyNow()
                }
            }
        }

        threading.Thread(target = { loop() }, daemon = true, name = "podcasts").start()
    }

    /** Also while podcasts are off, or nothing is asked outside: what somebody left goes after KEEP_DAYS all the same. */
    fun _tidyNow() {
        try {
            database.lock().hold {
                val c = database.conn()
                try {
                    tidy(c)
                    c.commit()
                } catch (e: Throwable) {
                    c.rollback()
                    throw e
                }
            }
        } catch (e: Throwable) { if (e is BaseException) throw e
            log.warning("podcasts: %s", traceback.kindName(e))
        }
    }

    /** Mine are looked at soon, not only when they are due. */
    fun check(): Dict {
        database.lock().hold {
            val c = database.conn()
            val now = time.time()
            c.execute(
                "UPDATE u.podcasts SET due = ? WHERE due > ? AND (looked < ? OR looked > ?) AND failures = 0" +
                " AND id IN (SELECT podcast FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL)",
                now, now, now - CHECK_SECONDS, now,
            )
            c.commit()
        }
        _wake.set()
        return dictOf("ok" to true)
    }

    /** At the start and now and then: what nobody has followed for KEEP_DAYS goes, with the places, the likes and the marks in it.
     * By the profile: whoever else follows it. */
    fun tidy(c: sqlite3.Connection) {
        playlists.tidy(c)  // a line that went for good spares no episode
        _tellLines(c)
        c.execute("DELETE FROM u.podcast_follows /* every profile */ WHERE ended < ?", time.time() - KEEP_DAYS * 86400)
        for (table in listOf("podcast_places", "podcast_likes")) {
            c.execute(
                "DELETE FROM u.$table /* every profile */ WHERE NOT EXISTS (SELECT 1 FROM u.podcast_episodes e" +
                " JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = $table.episode AND f.profile = $table.profile)",
            )
        }
        podcastmarks.tidy(c)
        c.execute(
            "DELETE FROM u.podcast_heard /* every profile */ WHERE NOT EXISTS (SELECT 1 FROM u.podcast_follows f" +
            " WHERE f.podcast = podcast_heard.podcast AND f.profile = podcast_heard.profile)",
        )
        c.execute("DELETE FROM u.podcasts WHERE id NOT IN (SELECT podcast FROM u.podcast_follows /* every profile */)")
        c.execute("DELETE FROM u.podcast_episodes WHERE podcast NOT IN (SELECT id FROM u.podcasts)")
        podcastpictures.tidy(c)
        val named = c.execute("SELECT p.feed, e.key FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast").map { r -> outlineKey(r.str("feed"), r.str("key")) }.toMutableSet()
        val gone = c.execute("SELECT key FROM podcast_outlines").fetchall().filter { r -> r.str("key") !in named }.map { r -> listOf(r["key"]) }
        c.executemany("DELETE FROM podcast_outlines WHERE key = ?", gone)
        episodelevels.tidy(named)
    }

    /** Under which an episode's outline is kept (server/episodewave.py): what it is in its feed, not its number, which can be given anew. */
    fun outlineKey(feed: String, key: String): String {
        return hashlib.sha256("$feed\n$key".encode()).hexdigest()
    }

    // ── in playlists (server/playlists.py) ────────────────────

    val LINE = "episode:"  // what a line names instead of a file: this, and what the episode is in its feed. An older server takes it for a file that is gone

    /** Asks in SQL whether this column names an episode: the exact shape, as a folder of music can begin with the same word. */
    fun isLine(path: String): String {
        return "($path >= '$LINE' AND $path < 'episode;' AND length($path) = ${len(LINE) + 64} AND instr($path, '/') = 0)"
    }

    fun episodeName(feed: String, key: String): String {
        return LINE + outlineKey(feed, key)
    }

    /** The names of the episodes that came since. Neither the feed nor the key of one ever changes, and no number is given twice. */
    fun nameThem(c: sqlite3.Connection) {
        if (c.execute("SELECT 1 FROM u.podcast_episodes WHERE id > (SELECT COALESCE(MAX(id), 0) FROM episode_names) LIMIT 1").fetchone() == null) {
            return
        }
        val alone = !c.inTransaction
        c.execute(
            "INSERT OR REPLACE INTO episode_names (id, name) SELECT e.id, wax_episode_name(p.feed, e.key) FROM u.podcast_episodes e" +
            " JOIN u.podcasts p ON p.id = e.podcast WHERE e.id > (SELECT COALESCE(MAX(id), 0) FROM episode_names)",
        )
        if (alone) {
            c.commit()
        }
    }

    /** The copies in the lines of playlists are as the feed says it: in those of whoever follows the podcast, and not of one that left its feed. */
    fun _tellLines(c: sqlite3.Connection, podcast: Long? = null) {
        if (c.execute("SELECT 1 FROM u.playlist_tracks WHERE ${isLine("track_path")} LIMIT 1").fetchone() == null) {
            return
        }
        nameThem(c)
        c.execute(
            "UPDATE u.playlist_tracks AS t SET title = s.title, artist = s.name, album = s.name, duration = s.duration FROM (" +
            "SELECT n.name AS path, f.profile, e.title, p.title AS name, e.duration FROM u.podcast_episodes e JOIN episode_names n ON n.id = e.id" +
            " JOIN u.podcasts p ON p.id = e.podcast JOIN u.podcast_follows f /* every profile */ ON f.podcast = p.id AND f.ended IS NULL" +
            " WHERE e.gone IS NULL AND (? IS NULL OR e.podcast = ?)) s, u.playlists l /* every profile */" +
            " WHERE t.track_path = s.path AND l.id = t.playlist AND l.profile = s.profile" +
            " AND (t.title, t.artist, t.album, t.duration) IS NOT (s.title, s.name, s.name, s.duration)",
            podcast, podcast,
        )
    }

    // The lines of playlists that are episodes, and what the request's profile has of them: as long as it can still follow the podcast again
    val _LINES = 
        " FROM u.playlist_tracks t LEFT JOIN episode_names n ON n.name = t.track_path LEFT JOIN u.podcast_episodes e ON e.id = n.id" +
        " LEFT JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = wax_profile() AND (f.ended IS NULL OR f.ended > ?)" +
        " LEFT JOIN u.podcasts p ON p.id = f.podcast" +
        " LEFT JOIN u.podcast_places s ON s.episode = e.id AND s.profile = wax_profile()" +
        " LEFT JOIN u.podcast_likes l ON l.episode = e.id AND l.profile = wax_profile() AND l.liked" +
        " WHERE ${isLine("t.track_path")} AND t.removed_at IS NULL"

    /** The lines of a playlist that are episodes, in their order. `why`: "" when it can be played, else "left" or "gone". The lock is held. */
    fun lines(c: sqlite3.Connection, playlist: String): List<Dict> {
        nameThem(c)
        val rows = c.execute(
            "SELECT t.item, t.title AS kept_title, t.artist AS kept_name, t.duration AS kept_duration, e.*, p.title AS name, p.picture, f.podcast AS known," +
            " f.ended, l.episode IS NOT NULL AS liked, COALESCE(s.position, 0) AS position, COALESCE(s.played, 0) AS played, $_MARKS AS marks" +
            "$_LINES AND t.playlist = ? ORDER BY t.place",
            time.time() - KEEP_DAYS * 86400, playlist,
        ).fetchall()
        val on = ready()
        val out: MutableList<Dict> = mutableListOf()
        for (r in rows.map { it.toDict() }) {
            val why = if (!on || r["known"] == null || r["ended"] != null) "left" else if (truthy(r["gone"])) "gone" else ""  // none here is cleaned away before its podcast
            out.add(dictOf(*r.pairs, "why" to why, "art_hash" to (if (why.isNotEmpty()) "" else podcastpictures.known(r.str("picture")))))
        }
        return out
    }

    /** One of `lines` as it is told. Not to be called with the database's lock held (_short). */
    fun asLine(r: Dict): Dict {
        val here = !truthy(r["why"])
        val name = if (here) r["name"] else r["kept_name"]
        val told = dictOf(
            "item" to r["item"],
            "id" to (if (r["known"] == null) null else number(r.long("id"))),
            "title" to (if (here) r["title"] else r["kept_title"]),
            "artist" to name,
            "album" to name,
            "album_id" to null,
            "art_hash" to r["art_hash"],
            "duration" to (if (here) r["duration"] else r["kept_duration"]),
            "liked" to (here && truthy(r["liked"])),
            "kind" to "episode",
            "podcast" to r["known"],
            "short_title" to (if (here) _short(r.long("known"), r.str("title")) else r["kept_title"]),
            "published" to (if (here) r["published"] else 0),
            "position" to (if (here) r["position"] else 0),
            "played" to (here && truthy(r["played"])),
            "bookmarks" to (if (here) r["marks"] else 0),
            "can_play" to here,
            "why" to r["why"],
        )
        return dictOf(*told.pairs, *(if (here) _quality(r) else dictOf("codec" to "", "bitrate" to 0, "sample_rate" to 0, "bits" to 0)).pairs)
    }

    /** The playlists that have this episode: "" of what this profile does not follow, as its lines show no number either. */
    fun listsWith(c: sqlite3.Connection, asked: Long): Set<String> {
        nameThem(c)
        val since = time.time() - KEEP_DAYS * 86400
        return c.execute("SELECT t.playlist$_LINES AND f.podcast IS NOT NULL AND e.id = ?", since, asked - NUMBERS).map { r -> r.str("playlist") }.toMutableSet()
    }

    /** Those of these episodes that this profile can put into a playlist, as a new line says them. The lock is held. */
    fun forLines(c: sqlite3.Connection, asked: List<Long>): Map<Long, Dict> {
        val found: MutableMap<Long, Dict> = mutableMapOf()
        for (some in if (ready()) _parts(asked) else listOf()) {
            nameThem(c)
            for (r in c.execute(
                "SELECT e.id, n.name AS path, e.title, p.title AS name, e.duration$_FROM JOIN episode_names n ON n.id = e.id" +
                " JOIN u.podcasts p ON p.id = e.podcast WHERE e.gone IS NULL AND e.id IN (${",".join(some.map { "?" })})",
                *some.toTypedArray(),
            )) {
                found[number(r.long("id"))] = dictOf("path" to r["path"], "title" to r["title"], "artist" to r["name"], "album" to r["name"], "duration" to r["duration"])
            }
        }
        return found
    }

    // ── reading ───────────────────────────────────────────────

    // No place yet, and it came after one began to follow: here, and by its own date, as an old one can come back into a feed
    val _NEW = "(e.gone IS NULL AND s.episode IS NULL AND (e.id = f.first OR (e.seen > f.since AND (e.published = 0 OR e.published > f.since - 86400))))"
    val _FROM = 
        " FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = wax_profile() AND f.ended IS NULL" +
        " LEFT JOIN u.podcast_places s ON s.episode = e.id AND s.profile = wax_profile()" +
        " LEFT JOIN u.podcast_likes l ON l.episode = e.id AND l.profile = wax_profile() AND l.liked"
    val _MARKS = "(SELECT COUNT(*) FROM u.podcast_marks m WHERE m.profile = wax_profile() AND m.episode = e.id)"
    val _SHOWN = " AND (e.gone IS NULL OR s.episode IS NOT NULL OR l.episode IS NOT NULL OR $_MARKS)"  // one that left: for who has something in it
    val _WORDS = "SELECT e.*, $_MARKS AS marks, COALESCE(s.position, 0) AS position, COALESCE(s.played, 0) AS played, l.episode IS NOT NULL AS liked, $_NEW AS new"
    val _EPISODE = _WORDS + _FROM

    fun _mine(c: sqlite3.Connection, podcast: Any?): Dict {
        val row = if (
            (podcast is Int || podcast is Long) && 0 < long(podcast) && long(podcast) < (1L shl 62)) c.execute("SELECT p.* FROM u.podcasts p JOIN u.podcast_follows f ON f.podcast = p.id WHERE p.id = ? AND f.profile = wax_profile() AND f.ended IS NULL", podcast).fetchone() else
            null
        if (row == null) {
            throw NotHere()
        }
        return row.toDict()
    }

    fun _brief(c: sqlite3.Connection, p: Dict): Dict {
        val n = c.execute(
            "SELECT COUNT(*) AS episodes, COALESCE(SUM($_NEW), 0) AS new, COALESCE(MAX(e.published), 0) AS latest$_FROM WHERE e.podcast = ?$_SHOWN", p["id"],
        ).fetchone()!!
        return dictOf(
            "id" to p["id"],
            "title" to p["title"],
            "author" to p["author"],
            "art_hash" to podcastpictures.known(p.str("picture")),
            "episodes" to n["episodes"],
            "new" to n["new"],
            "latest" to n["latest"],
            "trouble" to (p.int("failures") >= 3),
        )
    }

    val _begins: MutableMap<Long, Pair<String, String>> = mutableMapOf()  // a podcast -> its name, and what nearly all of its titles begin with; until its feed is written anew
    val _working: MutableMap<Long, Any> = mutableMapOf()  // a podcast -> whoever read its titles last: taken away when they are written anew meanwhile

    /** The title as it is shown: without what the others say too (server/podcasttitles.py). Not to be called with the database's lock held:
     * a long feed takes a moment, and everybody else would wait. */
    fun _short(podcast: Long, title: String): String {
        var known: Pair<String, String>?
        var row: sqlite3.Row? = null
        var titles: List<sqlite3.Row> = listOf()
        var mine: Any? = null
        database.lock().hold {
            known = _begins[podcast]
            if (known == null) {
                val c = database.conn()
                row = c.execute("SELECT title FROM u.podcasts WHERE id = ?", podcast).fetchone()
                if (row == null) {
                    return title  // gone since its episode was read
                }
                titles = c.execute("SELECT title FROM u.podcast_episodes WHERE podcast = ? AND gone IS NULL", podcast).fetchall()
                mine = Any(); _working[podcast] = mine!!
            }
        }
        if (known == null) {
            known = Pair(row!!.str("title"), podcasttitles.beginning(titles.map { t -> t.str("title") }, row!!.str("title")))
            database.lock().hold {
                if (_working[podcast] === mine) {
                    _begins[podcast] = known!!
                    _working.pop(podcast)
                }
            }
        }
        val (name, begins) = known!!
        return podcasttitles.short(title, begins, name)
    }

    fun _episode(row: Map<String, Any?>): Dict {
        return dictOf(
            "id" to number(row.long("id")),
            "podcast" to row["podcast"],
            "title" to row["title"],
            "short_title" to _short(row.long("podcast"), row.str("title")),
            "published" to row["published"],
            "duration" to row["duration"],
            "position" to row["position"],
            "played" to truthy(row["played"]),
            "new" to truthy(row["new"]),
            "gone" to (row["gone"] != null),
            "liked" to truthy(row["liked"]),
            "bookmarks" to row["marks"],
            *_quality(row).pairs,
        )
    }

    fun _quality(row: Map<String, Any?>): Dict {
        return quality(row.long("size"), episodeformat.Sound(row.str("codec"), row.int("sample_rate"), row.int("bits"), row.long("lead")), row.num("length") or { row.num("duration") })
    }

    /** What is told of a file. */
    fun quality(size: Long, sound: episodeformat.Sound, seconds: Double): Dict {
        val kbps = episodeformat.bitrate(sound.codec, size - sound.lead, seconds)
        return dictOf("codec" to sound.codec, "bitrate" to kbps, "sample_rate" to sound.sampleRate, "bits" to sound.bits)
    }

    /** The file of an episode was looked at: remembered, until one of another size comes. For all who follow its podcast, so never for a play in
     * private. `length`: seconds, when they were measured. `whole`: all of the file was here, else only its first bytes, which may know less. */
    fun sawFile(asked: Long, size: Long, sound: episodeformat.Sound, length: Double = 0.0, whole: Boolean = false) {
        database.lock().hold {
            val c = database.conn()
            try {
                val row = c.execute("SELECT size, codec, sample_rate, bits, lead, length FROM u.podcast_episodes WHERE id = ?", asked - NUMBERS).fetchone()
                if (row != null) {
                    val before = row.toList()
                    var now: List<Any?> = listOf(size, sound.codec, sound.sampleRate, sound.bits, sound.lead, length)
                    if (eq(before[0], size)) {
                        now = (if (whole || !truthy(before[1])) now else before).cut(0, -1) + listOf(if (length != 0.0) length else before.last())
                    }
                    if (!eq(now, before)) {
                        c.execute(
                            "UPDATE u.podcast_episodes SET size = ?, codec = ?, sample_rate = ?, bits = ?, lead = ?, length = ? WHERE id = ?",
                            *now.toTypedArray(), asked - NUMBERS,
                        )
                    }
                }
                c.commit()
            } catch (e: Throwable) { if (e is BaseException) throw e
                c.rollback()
                throw e
            }
        }
    }

    /** Mine by name, and the episode to go on with: the last one that was begun and is not over. */
    fun listing(): Dict {
        val on: sqlite3.Row?
        val mine: List<Dict>
        database.lock().hold {
            val c = database.conn()
            val rows = c.execute(
                "SELECT p.* FROM u.podcasts p JOIN u.podcast_follows f ON f.podcast = p.id WHERE f.profile = wax_profile() AND f.ended IS NULL" +
                " ORDER BY name_order(p.title), p.id",
            ).fetchall()
            on = c.execute(_EPISODE + " WHERE s.position > 0 AND NOT s.played ORDER BY s.changed DESC LIMIT 1").fetchone()
            mine = rows.map { r -> _brief(c, r.toDict()) }
        }
        return dictOf("podcasts" to mine, "go_on" to (if (on != null) _episode(on) else null))
    }

    /** One with PAGE of its episodes, the newest first. Its whole address is told at home only: outside, the name of its server. */
    fun get(podcast: Any?, start: Int = 0, onlyNew: Boolean = false, outside: Boolean = false): Dict {
        val p: Dict
        val rows: List<sqlite3.Row>
        val brief: Dict
        database.lock().hold {
            val c = database.conn()
            p = _mine(c, podcast)
            rows = c.execute(
                _EPISODE +
                " WHERE e.podcast = ?$_SHOWN" +
                (if (onlyNew) " AND $_NEW" else "") +
                " ORDER BY e.gone IS NOT NULL, e.place, e.id DESC LIMIT ? OFFSET ?",
                podcast, PAGE + 1, maxOf(0, minOf(start, 1_000_000)),
            ).fetchall()
            brief = _brief(c, p)
        }
        val where = dictOf("host" to podcastfeed.host(p.str("feed"))) or (if (outside) dictOf() else dictOf("feed" to p["feed"]))
        return dictOf(*brief.pairs, "about" to p["about"], *where.pairs, "items" to rows.cut(0, PAGE).map { r -> _episode(r) }, "more" to (len(rows) > PAGE))
    }

    /** The episodes this profile likes, from all its podcasts, the last liked first. */
    fun liked(start: Int = 0): Dict {
        val total: Any?
        val rows: List<sqlite3.Row>
        val pictures: List<String>
        database.lock().hold {
            val c = database.conn()
            total = c.execute("SELECT COUNT(*)$_FROM WHERE l.liked").fetchone()!![0]
            rows = c.execute(
                "$_WORDS, p.title AS podcast_title, p.picture$_FROM JOIN u.podcasts p ON p.id = e.podcast WHERE l.liked" +
                " ORDER BY l.since DESC, e.id DESC LIMIT ? OFFSET ?",
                PAGE + 1, maxOf(0, minOf(start, 1_000_000)),
            ).fetchall()
            pictures = rows.map { r -> podcastpictures.known(r.str("picture")) }
        }
        val items = rows.zip(pictures).map { (r, a) -> dictOf(*_episode(r).pairs, "podcast_title" to r["podcast_title"], "art_hash" to a) }
        return dictOf("total" to total, "items" to items.cut(0, PAGE), "more" to (len(rows) > PAGE))
    }

    /** Whether the request's profile likes it, and follows its podcast. */
    fun likes(asked: Long): Boolean {
        return database.query("SELECT 1$_FROM WHERE e.id = ? AND l.liked", asked - NUMBERS).isNotEmpty()
    }

    /** The row of an episode this profile may see. */
    fun ofMine(asked: Any?): sqlite3.Row {
        val row: sqlite3.Row?
        database.lock().hold {
            row = database.conn().execute(_EPISODE + " WHERE e.id = ?$_SHOWN", _row(asked)).fetchone()
        }
        if (row == null) {
            throw NotHere()
        }
        return row
    }

    /** One with its notes, and where its links really lead. */
    fun episode(asked: Any?): Dict {
        val row = ofMine(asked)
        val links = row.str("links").split("\n").filter { u -> u.isNotEmpty() }.map { u -> dictOf("url" to u, "host" to podcastfeed.host(u)) }
        return dictOf(*_episode(row).pairs, "notes" to row["notes"], "links" to links, "marks" to podcastmarks.of(row.long("id")))
    }

    // ── playing (server/player.py) ────────────────────────────

    val LONG = 300.0  // seconds: an episode of that length or more is over a while before its end
    val CLOSING = 60.0  // which is that long: thanks, music, advertising
    val END_MARGIN = 5.0  // a short one: only its end
    var LONGEST = 360_000.0  // seconds, whatever a device says
    val EARLIER = 5.0  // Play goes on a little before the place

    /** Whether an episode that got this far is played. A rule of every client, as `goes_on_at`: shared/cases/podcasts.json. */
    fun over(position: Double, duration: Double): Boolean {
        return duration > 0.0 && duration - position <= (if (duration >= LONG) CLOSING else END_MARGIN)
    }

    fun goesOnAt(position: Double, played: Boolean): Double {
        return if (played) 0.0 else maxOf(0.0, position - EARLIER)
    }

    /** An episode in the shape of a track, for the player only: for whoever is in the room, as with music. Nothing that reads a file by a
     * track's number asks here (database.get_track knows no episode), so no program ever gets one. `plays`: the file
     * that this player was sent, for who hears it: it may be another one than what is remembered, or none is. */
    fun asTrack(asked: Long, plays: podcastrelay.File? = null): Dict? {
        return asTracks(mapOf(asked to plays))[asked]
    }

    /** Many of them at once, for a queue: a number -> the episode, without those that are not there. */
    fun asTracks(asked: Map<Long, podcastrelay.File?>): Map<Long, Dict> {
        val rows = mutableListOf<Dict>()
        for (some in _parts(asked.keys.toList())) {
            rows += database.query(
                "SELECT e.id, e.title, e.published, e.duration, e.podcast, e.codec, e.sample_rate, e.bits, e.size, e.lead, e.length, p.title AS name, p.picture" +
                " FROM u.podcast_episodes e JOIN u.podcasts p ON p.id = e.podcast WHERE e.id IN (${",".join(some.map { "?" })})",
                *some.toTypedArray(),
            )
        }
        val pictures = rows.map { r -> r.str("picture") }.toMutableSet().associate { p -> p to podcastpictures.known(p) }
        return rows.associate { e -> number(e.long("id")) to _asTrack(e, pictures.getValue(e.str("picture")), asked[number(e.long("id"))]) }
    }

    fun _parts(asked: List<Long>): List<List<Long>> {
        return (0 until len(asked) step 500).map { i -> asked.cut(i, i + 500).map { n -> n - NUMBERS } }
    }

    /** Those of these episodes that are still known here. */
    fun there(asked: List<Long>): Set<Long> {
        val found: MutableSet<Long> = mutableSetOf()
        for (some in _parts(asked)) {
            found += database.query("SELECT id FROM u.podcast_episodes WHERE id IN (${",".join(some.map { "?" })})", *some.toTypedArray()).map { r -> number(r.long("id")) }
        }
        return found
    }

    /** Those whose podcast this profile follows. */
    fun followed(asked: List<Long>, who: String): Set<Long> {
        val found: MutableSet<Long> = mutableSetOf()
        for (some in _parts(asked)) {
            val rows = database.query(
                "SELECT e.id FROM u.podcast_follows f JOIN u.podcast_episodes e ON e.podcast = f.podcast WHERE f.profile = ? AND f.ended IS NULL" +
                " AND e.id IN (${",".join(some.map { "?" })})",
                who, *some.toTypedArray(),
            )
            found += rows.map { r -> number(r.long("id")) }
        }
        return found
    }

    /** Those that the request's profile may put into a queue or a playlist: of a podcast it follows that still has them. */
    fun shown(asked: List<Long>): Set<Long> {
        val found: MutableSet<Long> = mutableSetOf()
        for (some in if (ready()) _parts(asked) else listOf()) {
            val rows = database.query("SELECT e.id$_FROM WHERE e.id IN (${",".join(some.map { "?" })}) AND e.gone IS NULL", *some.toTypedArray())
            found += rows.map { r -> number(r.long("id")) }
        }
        return found
    }

    /** The numbers of tracks and episodes of a request: those to queue, where the one at `index` stands among them (or the next that is there), and
     * how many episodes were left out; None: no episode was among them, all is as it was asked. */
    fun toQueue(asked: List<Any?>, index: Int = 0): Triple<List<Long>, Int, Int?> {
        // -1 for one that is too long for a Long: Python's have no end, and it is refused below
        fun whole(n: Any?): Long = if (n is Double && n.isInfinite()) throw OverflowError("track_ids") else if (n is Double && n >= 9.223372036854775807E18 || n is Number && n !is Int && n !is Long && n !is Double) -1 else long(n)
        val numbers: List<Long>
        try {
            numbers = asked.map { n -> whole(n) }
        } catch (e: OverflowError) {
            throw ValueError("track_ids")
        }
        if (numbers.any { n -> n < 0 }) {
            throw ValueError("track_ids")
        }
        val episodes = numbers.filter { n -> isOne(n) }
        if (episodes.isEmpty()) {
            return Triple(numbers, index, null)
        }
        if (asked.any { n -> n !is Int && n !is Long }) {  // True, 1.5 or "5"
            throw ValueError("track_ids")
        }
        val there = shown(episodes.distinct())
        val kept = numbers.withIndex().filter { (_, n) -> !isOne(n) || n in there }.map { (i, _) -> i }
        if (kept.isEmpty()) {
            throw NotHere()
        }
        return Triple(kept.map { i -> numbers[i] }, kept.indexOfFirst { i -> i >= index }.let { if (it < 0) len(kept) - 1 else it }, len(numbers) - len(kept))
    }

    /** How far the request's profile is in these. */
    fun places(asked: List<Long>): Map<Long, Dict> {
        val found: MutableMap<Long, Dict> = mutableMapOf()
        for (some in _parts(asked)) {
            val rows = database.query(
                "SELECT episode, position, played FROM u.podcast_places WHERE profile = wax_profile() AND episode IN (${",".join(some.map { "?" })})",
                *some.toTypedArray(),
            )
            found.putAll(rows.associate { r -> number(r.long("episode")) to dictOf("position" to r["position"], "played" to truthy(r["played"])) })
        }
        return found
    }

    fun _asTrack(e: Dict, picture: String, plays: podcastrelay.File?): Dict {
        return dictOf(
            "id" to number(e.long("id")),
            "kind" to "episode",
            "podcast" to e["podcast"],
            "title" to e["title"],
            "short_title" to _short(e.long("podcast"), e.str("title")),
            "published" to e["published"],
            "artist" to e["name"],
            "album" to e["name"],
            "album_id" to 0,
            "disc_no" to null,
            "disc_name" to "",
            "art_hash" to picture,
            "duration" to e["duration"],
            *(if (plays != null && plays.size != e.long("size")) quality(plays.size, plays.sound, e.num("duration")) else _quality(e)).pairs,
        )
    }

    /** Where Play begins an episode for this profile. */
    fun beginsAt(asked: Long, who: String): Double {
        val rows = database.query("SELECT position, played FROM u.podcast_places WHERE profile = ? AND episode = ?", who, asked - NUMBERS)
        return if (rows.isNotEmpty()) goesOnAt(rows[0].num("position"), truthy(rows[0]["played"])) else 0.0
    }

    /** When this profile's place in it was last kept: while it plays, half a minute ago at most. */
    fun heardAt(asked: Long, who: String): Double {
        val rows = database.query("SELECT changed FROM u.podcast_places WHERE profile = ? AND episode = ?", who, asked - NUMBERS)
        return if (rows.isNotEmpty()) rows[0].num("changed") else 0.0
    }

    fun follows(asked: Long, who: String): Boolean {
        return database.query(
                "SELECT 1 FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast WHERE e.id = ? AND f.profile = ? AND f.ended IS NULL",
                asked - NUMBERS, who,
            ).isNotEmpty()
    }

    /** This profile has another place in it than `position`, said or reached somewhere else after `since`. Not when it is played: Play on one
     * that is paused then goes on where it is. */
    fun gotElsewhere(asked: Long, who: String, since: Double, position: Double): Boolean {
        val rows = database.query("SELECT position, played, changed FROM u.podcast_places WHERE profile = ? AND episode = ?", who, asked - NUMBERS)
        return rows.isNotEmpty() && !truthy(rows[0]["played"]) && rows[0].num("changed") > since && abs(rows[0].num("position") - position) > 2 * EARLIER
    }

    /** How far this profile got while it played. Only in what it follows, and not over what it said by hand after `since`, or got to
     * elsewhere: that it is played. The last word wins otherwise: `seen`, when the device said so (None: now), which can be a while ago for one
     * that has gone silent. True when it was kept. */
    fun keepPlace(asked: Long, who: String, position: Double, duration: Double, since: Double, seen: Double? = null): Boolean {
        var position = position
        if (!(math.isfinite(position) && math.isfinite(duration))) {
            return false
        }
        val ended = over(position, duration); position = maxOf(0.0, minOf(position, LONGEST)); val now = time.time()
        val kept: Int
        database.lock().hold {
            val c = database.conn()
            try {
                kept = c.execute(
                    "INSERT INTO u.podcast_places (profile, episode, position, played, changed)" +
                    " SELECT f.profile, e.id, ?, ?, ? FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast" +
                    " WHERE e.id = ? AND f.profile = ? AND f.ended IS NULL" +
                    " ON CONFLICT(profile, episode) DO UPDATE SET position = excluded.position, played = excluded.played, changed = excluded.changed" +
                    " WHERE NOT (played AND changed > ?) AND (excluded.changed >= changed OR changed > ?)",  // later than now: the clock was set back
                    if (ended) 0.0 else round(position, 1), ended, minOf(now, seen or { now }), asked - NUMBERS, who, since, now,
                ).rowcount
                if (1.0 <= duration && duration < LONGEST) {  // the feed did not say it
                    c.execute("UPDATE u.podcast_episodes SET duration = ? WHERE id = ? AND duration = 0", int(duration), asked - NUMBERS)
                }
                c.commit()
            } catch (e: Throwable) { if (e is BaseException) throw e
                c.rollback()
                throw e
            }
        }
        return kept > 0
    }

    // ── told later (server/outbox.py, inside its lock and its commit) ──

    fun day(at: Double): Int {
        return int(at.floorDiv(86_400))
    }

    /** This profile listened to it then. Not in private listening. */
    fun heard(c: sqlite3.Connection, who: String, podcast: Long, at: Double) {
        c.execute(
            "INSERT INTO u.podcast_heard (profile, podcast, day) SELECT profile, podcast, ? FROM u.podcast_follows" +
            " WHERE podcast = ? AND profile = ? AND ended IS NULL" +
            " ON CONFLICT(profile, podcast) DO UPDATE SET day = excluded.day WHERE excluded.day > day OR day > ?",
            day(minOf(at, time.time())), podcast, who, day(time.time()),  // one in the future: a clock was wrong
        )
    }

    fun heardNow(asked: Long, who: String) {
        database.lock().hold {
            val c = database.conn()
            try {
                val row = c.execute("SELECT podcast FROM u.podcast_episodes WHERE id = ?", asked - NUMBERS).fetchone()
                if (row != null) {
                    heard(c, who, row.long("podcast"), time.time())
                }
                c.commit()
            } catch (e: Throwable) { if (e is BaseException) throw e
                c.rollback()
                throw e
            }
        }
    }

    fun anybodyFollows(asked: Long): Boolean {
        return database.query(
                "SELECT 1 FROM u.podcast_episodes e JOIN u.podcast_follows f /* every profile */ ON f.podcast = e.podcast WHERE e.id = ? AND f.ended IS NULL",
                asked - NUMBERS,
            ).isNotEmpty()
    }

    /** The row of the episode that a client means, when it is the one it was: `title` or `published` still as said, as a publisher may
     * correct one of them. None: not there, or this profile does not follow it; never which. `ended`: also one it stopped following. */
    fun saidLater(c: sqlite3.Connection, who: String, podcast: Any?, asked: Any?, title: Any?, published: Any?, ended: Boolean = false): Long? {
        if (asked !is Int && asked !is Long || !isOne(long(asked)) || podcast !is Int && podcast !is Long || !(0 < long(podcast) && long(podcast) < (1L shl 62))) {
            return null
        }
        val row = c.execute(
            "SELECT e.id, e.title, e.published FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast" +
            " WHERE e.id = ? AND e.podcast = ? AND f.profile = ? AND (? OR f.ended IS NULL)",
            long(asked) - NUMBERS, podcast, who, ended,
        ).fetchone()
        val same = row != null && (row["title"] == title && title != podcastfeed.UNTITLED || published is Number && eq(row["published"], published) && !eq(published, 0))
        return if (same) row!!.long("id") else null
    }

    /** How far this profile was at that time. The last word wins, by time: True when this was it. */
    fun placeAt(c: sqlite3.Connection, who: String, row: Long, position: Double, played: Boolean, at: Double): Boolean {
        val length = c.execute("SELECT duration FROM u.podcast_episodes WHERE id = ?", row).fetchone()!!.num("duration")
        val ended = played || over(position, length)
        return c.execute(
                "INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (?, ?, ?, ?, ?)" +
                " ON CONFLICT(profile, episode) DO UPDATE SET position = excluded.position, played = excluded.played, changed = excluded.changed" +
                " WHERE excluded.changed > changed",
                who, row, if (ended) 0.0 else round(position, 1), ended, at,
            ).rowcount >
            0
    }

    // ── changes ───────────────────────────────────────────────

    /** Where an episode's file is. `mine`: only for who follows it; a player at home says nothing of who listens. It may hold somebody's key. */
    fun address(asked: Any?, mine: Boolean): String {
        val row = _row(asked)
        if (!ready()) {
            throw NotHere()
        }
        val found: sqlite3.Row?
        database.lock().hold {
            if (mine) {
                ofMine(asked)
            }
            found = database.conn().execute("SELECT url FROM u.podcast_episodes WHERE id = ?", row).fetchone()
        }
        if (found == null) {
            throw NotHere()
        }
        return found.str("url")
    }

    /** Played or not, by hand. Not played: from its start, and not new again. */
    fun mark(asked: Any?, played: Any?): Dict {
        if (played !is Boolean) {
            throw PodcastError("played is true or false")
        }
        database.lock().hold {
            ofMine(asked)
            val c = database.conn()
            c.execute(
                "INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES (wax_profile(), ?, 0, ?, ?)" +
                " ON CONFLICT(profile, episode) DO UPDATE SET position = 0, played = excluded.played, changed = excluded.changed",
                _row(asked), played, time.time(),
            )
            c.commit()
        }
        return episode(asked)
    }

    /** By hand: the last word, whatever the clock says. Taking a like back always works for who has it, also twice, and when the podcast is
     * no longer followed; and one that was taken back can be given again to an episode that left its feed. */
    fun like(asked: Any?, on: Boolean) {
        val row = _row(asked); val who = profiles.chosen(profiles.current())
        database.lock().hold {
            val c = database.conn()
            val had = c.execute("SELECT 1 FROM u.podcast_likes WHERE profile = ? AND episode = ?", who, row).fetchone()
            if (had == null) {
                ofMine(asked)
            } else if (on && !follows(long(asked), who)) {
                throw NotHere()
            }
            c.execute("UPDATE u.podcast_likes SET changed = 0 WHERE profile = ? AND episode = ?", who, row)
            likeAt(c, who, row, on, time.time())
            c.commit()
        }
    }

    /** Liked, or no longer, at that time. The last word wins, by time: True when this was it. Who follows it was looked at by the caller. */
    fun likeAt(c: sqlite3.Connection, who: String, row: Long, on: Boolean, at: Double): Boolean {
        return c.execute(
                "INSERT INTO u.podcast_likes (profile, episode, liked, since, changed) VALUES (?, ?, ?, ?, ?)" +
                " ON CONFLICT(profile, episode) DO UPDATE SET since = CASE WHEN liked AND excluded.liked THEN since ELSE excluded.since END," +
                " liked = excluded.liked, changed = excluded.changed WHERE excluded.changed > changed",
                who, row, on, at, at,
            ).rowcount >
            0
    }

    /** No longer followed. With its places it can come back for KEEP_DAYS (`restore`, or when it is added again). */
    fun remove(podcast: Any?): Dict {
        database.lock().hold {
            val c = database.conn()
            _mine(c, podcast)
            c.execute("UPDATE u.podcast_follows SET ended = ? WHERE profile = wax_profile() AND podcast = ?", time.time(), podcast)
            c.commit()
        }
        return dictOf("ok" to true)
    }

    fun restore(podcast: Any?): Dict {
        database.lock().hold {
            _room()
            val c = database.conn()
            if ((podcast is Int || podcast is Long) && 0 < long(podcast) && long(podcast) < (1L shl 62)) {
                c.execute(
                    "UPDATE u.podcast_follows SET ended = NULL WHERE profile = wax_profile() AND podcast = ? AND ended > ?",
                    podcast, time.time() - KEEP_DAYS * 86400,
                )
                c.commit()
            }
            return _brief(c, _mine(c, podcast))
        }
    }
}
