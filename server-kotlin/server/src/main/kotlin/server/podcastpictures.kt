package server

import base.*

/**
 * wax-player: the pictures of podcasts
 * A page or a device never asks the publisher: the server fetches a podcast's picture once (server/outward.py), makes the sizes of it that a cover
 * has (server/art.py), and serves them as covers are, under what is in them. The picture itself is not kept. Which one belongs to an address is in
 * library.db, under a hash of the address, as that may hold somebody's key. All of it can be fetched again.
 *
 * It is a picture by its first bytes, never by what the publisher calls it, and it is read as an uploaded cover is (server/covers.py): told what it
 * is, with a limit of pixels.
 * Nothing is fetched because somebody looks at a page: only when a link is looked at, and by the thread that looks for new episodes. */
object podcastpictures {
    val log = logging.getLogger("wax-player")

    var AGAIN = 86_400.0  // seconds before one that could not be had is asked for again
    val RENEW = 30 * 86_400.0  // and before one that is here is looked at again: another picture can come to the same address
    val PIXELS = 25_000_000  // publishers send 3000 by 3000 at most
    val BUSY = 300.0  // and when it was us who had no time
    var WAITS = 3.0  // seconds a link that is looked at waits for its picture

    val _asked: MutableMap<String, threading.Event> = mutableMapOf()  // what is being fetched: set once it is over
    val _unwritten = sharedMap<String, Double>()  // when one is due whose answer could not be written down: a full disk must not ask the publisher all the time
    val _lock = threading.Lock()

    fun _key(address: String): String {
        return hashlib.sha256(address.encode()).hexdigest()
    }

    /** Every size is here. A very thin picture has no small one: it is none. */
    fun _whole(digest: String): Boolean {
        return config.ART_SIZES.all { size -> art.artPath("$digest-$size.jpg") != null }
    }

    /** (its hash, when it is due). "" too when its files are gone: nothing would answer under it. */
    fun _row(address: String): Pair<String, Double> {
        val rows = if (address.isNotEmpty()) database.query("SELECT art_hash, due FROM podcast_pictures WHERE address = ?", _key(address)) else listOf()
        if (rows.isEmpty()) {
            return Pair("", 0.0)
        }
        val digest = rows[0].str("art_hash"); val dueAt = rows[0].num("due")
        if (digest.isNotEmpty() && !_whole(digest)) {
            return Pair("", 0.0)  // and it is asked for now: that writes down what became of it, and never one that is not whole (_ask)
        }
        return Pair(digest, dueAt)
    }

    /** The picture's hash, as in /art/<hash>-<size>.jpg; "" when there is none here. */
    fun known(address: String): String {
        return _row(address).first
    }

    fun due(address: String): Boolean {
        return address.isNotEmpty() && maxOf(_row(address).second, _unwritten[_key(address)] ?: 0.0) <= time.time()
    }

    /** Asks for it now, unless somebody else does already. One that cannot be had leaves the one that is here. */
    fun fetch(address: String): String {
        val key = _key(address)
        val asked: threading.Event?
        val mine: threading.Event
        _lock.hold {
            asked = _asked[key]; mine = threading.Event()
            if (asked == null) {
                _asked[key] = mine
            }
        }
        if (asked != null) {
            asked.wait(outward.PICTURE.seconds)
            return known(address)
        }
        var digest: String
        try {
            _unwritten[key] = time.time() + AGAIN
            val (digest_, again_) = _ask(address); digest = digest_; val again = again_
            database.lock().hold {
                val c = database.conn()
                digest = digest or { known(address) }
                c.execute("INSERT OR REPLACE INTO podcast_pictures (address, art_hash, due) VALUES (?, ?, ?)", key, digest, time.time() + again)
                c.commit()
            }
            _unwritten.pop(key)
        } finally {
            _lock.hold {
                _asked.pop(key)
            }
            mine.set()
        }
        return digest
    }

    fun _ask(address: String): Pair<String, Double> {
        var digest = ""
        try {
            val (status, _, data) = outward.fetch(address, outward.PICTURE)
            val (kind, fmt) = covers.pictureType(data)
            if (status == 200 && kind in covers.UPLOADS && covers.thumbnailsOf(data, fmt, PIXELS).also { digest = it }.isNotEmpty() && _whole(digest)) {
                return Pair(digest, RENEW)
            }
        } catch (e: outward.Refused) {
            log.info("the picture of a podcast could not be had: %s", e.why)  // never its address
            return Pair("", if (e.why == "busy") BUSY else AGAIN)
        } catch (e: OSError) {
            log.warning("the picture of a podcast could not be kept: %s", traceback.kindName(e))
        }
        return Pair("", AGAIN)
    }

    /** (database.lock held) The feed names another address: the picture that is here stays until that one has come. It is asked for within a day,
     * not at once: some publishers write another address each time, for the same picture. */
    fun moved(c: sqlite3.Connection, was: String, now: String) {
        if (was.isNotEmpty() && now.isNotEmpty() && was != now) {
            c.execute(
                "INSERT INTO podcast_pictures (address, art_hash, due) SELECT ?, art_hash, MIN(due, ?) FROM podcast_pictures WHERE address = ? AND art_hash != ''" +
                " ON CONFLICT(address) DO UPDATE SET art_hash = excluded.art_hash WHERE art_hash = ''",
                _key(now), time.time() + AGAIN, _key(was),
            )
        }
    }

    /** (database.lock held) Addresses that no podcast names any more, and links that were only looked at. */
    fun tidy(c: sqlite3.Connection) {
        val named = c.execute("SELECT picture FROM u.podcasts WHERE picture != ''").map { r -> _key(r.str("picture")) }.toMutableSet()
        val gone = c.execute("SELECT address FROM podcast_pictures").fetchall().filter { r -> r.str("address") !in named }.map { r -> listOf(r["address"]) }
        c.executemany("DELETE FROM podcast_pictures WHERE address = ?", gone)
    }

    /** For a link that is looked at: its picture when it comes quickly. "": not yet, or there is none. */
    fun soon(address: String): String {
        if (due(address)) {
            val asks = threading.Thread(target = { fetch(address) }, name = "podcast-picture", daemon = true)
            asks.start()
            asks.join(WAITS)
        }
        return known(address)
    }
}
