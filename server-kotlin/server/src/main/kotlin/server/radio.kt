package server

import base.*

/** Not in Python. Radio stations that somebody of the house added by the address of their stream (shared/radio.md). Played live and passed on (server/radiorelay.kt): nothing of
 * them is kept, recorded or sent anywhere, and the server knows no station by itself.
 *
 * An experiment, off until an admin turns it on. Off: nothing of it is answered, fetched or played, and /api/hello does not say `radio`. What was added stays.
 *
 * The stations are the house's, as the music is; whoever may change its settings adds and changes them. An address can hold somebody's key. So only they are told it, at home; it
 * is in no list, no state of the player, no error and no log. */
object radio {
    val RADIO_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.radio_stations (
    id      INTEGER PRIMARY KEY AUTOINCREMENT,  -- never used again
    address TEXT NOT NULL UNIQUE,               -- of the stream, always https
    name    TEXT NOT NULL,
    kind    TEXT NOT NULL,                      -- audio/mpeg or audio/aac, as it was when it was added
    kbps    INTEGER NOT NULL,
    added   REAL NOT NULL,
    art_hash TEXT NOT NULL DEFAULT ''           -- an image that somebody of the house chose, as an album's own cover
);
"""
    val SETTING = "radio"  // in settings.json
    val NUMBERS = 50_000_000_000L  // a station's number for a player, its id behind it: above every track, below every episode (podcasts.NUMBERS)
    val MOST = 200
    val LONGEST = 100  // letters of a name
    val TRIES = 10  // stations looked at in a minute, by all together
    val WORDS = 5  // stations that were found and not added yet
    val WORD_SECONDS = 900.0
    val AGAIN = "That was a while ago: check the address again"

    class RadioError(message: String, var status: Int = 400) : ValueError(message)

    /** There is no such station, or radio is off. */
    class NotHere(words: String = "") : KeyError(words)

    fun isOn(): Boolean = renderers.loadSettings()[SETTING] == true

    fun ready(): Boolean = config.METADATA_ONLINE && isOn()

    /** For Settings. `off`: why it cannot be turned on, "" when it can. */
    fun public(): Dict = dictOf("on" to isOn(), "off" to (if (config.METADATA_ONLINE) "" else config.staysOffline("To listen to radio")))

    /** For player.switchRadio only, which ends what plays. */
    fun turnOn(on: Boolean) {
        renderers.saveSettings(SETTING to on)
        if (!on) {
            _lock.hold { _found.clear() }
            radiorelay.end()
        }
    }

    fun isOne(number: Long): Boolean = number in NUMBERS until podcasts.NUMBERS

    // ── reading ───────────────────────────────────────────────

    val _COLUMNS = "SELECT id, address, name, kind, kbps, art_hash FROM u.radio_stations"

    /** Away from home whoever listens asks the station itself. Not one with "?" in its address: what follows is often a key. */
    fun _away(address: String): Boolean = "?" !in address

    /** `all`: its address too, for whoever may change it. */
    fun _json(r: Map<String, Any?>, all: Boolean): Dict {
        return dictOf(
            "id" to r["id"], "name" to r["name"], "codec" to radiosound.codecOf(r.str("kind")), "kbps" to r["kbps"], "art_hash" to r["art_hash"], "away" to _away(r.str("address")),
            *(if (all) arrayOf("address" to r["address"]) else arrayOf()),
        )
    }

    /** GET /api/radio: by name. */
    fun listing(all: Boolean = false): Dict {
        return dictOf("stations" to database.query("$_COLUMNS ORDER BY name_order(name), id").map { r -> _json(r, all) })
    }

    /** What is needed to play one: {"id", "address", "name", "kind", "kbps", "art_hash"}. */
    fun station(id: Long): Dict {
        if (!ready()) {
            throw NotHere()
        }
        return database.query("$_COLUMNS WHERE id = ?", id).firstOrNull() ?: throw NotHere()
    }

    // ── adding, changing ──────────────────────────────────────

    class Waits(val found: radiorelay.Found, val until: Double)

    var _ask: (String) -> radiorelay.Found = { address -> radiorelay.look(address) }  // another one in the tests
    val _lock = threading.Lock()
    var _found: MutableMap<String, Waits> = mutableMapOf()  // a word -> what was found, until it is added
    var _tried: MutableList<Double> = mutableListOf()  // when stations were looked at, the last minute

    fun _name(asked: Any?): String {
        val name = if (asked is String) radiosound.clean(asked) else ""
        if (name.isEmpty()) {
            throw RadioError("A station needs a name")
        }
        if (len(name) > LONGEST) {
            throw RadioError("A name has $LONGEST letters at most")
        }
        return name
    }

    /** Asks the station at this address what it sends. The answer has a word, `found`, to add it with: what is added is what was found, never an address that a page sends. */
    fun look(link: Any?): Dict {
        if (link !is String || link.strip().isEmpty() || len(link) > 2000) {
            throw RadioError("The address of a stream is needed")
        }
        if (!ready()) {
            throw NotHere()
        }
        val now = time.monotonic()
        _lock.hold {
            _tried = _tried.filter { t -> now - t < 60 }.toMutableList()
            if (_tried.size >= TRIES) {
                throw RadioError("Too many tries: wait a minute", 429)
            }
            _tried.add(now)
        }
        val found = try {
            _ask(link.strip())
        } catch (e: radiorelay.Failed) {
            throw RadioError(radiorelay.WHY.getValue(e.why), if (e.why == "address") 400 else if (e.why == "busy") 503 else 502)
        }
        val word = secrets.tokenUrlsafe(24)
        _lock.hold {
            _found = _found.filter { (_, w) -> w.until > now }.entries.toList().takeLast(WORDS - 1).associate { (k, w) -> k to w }.toMutableMap()
            _found[word] = Waits(found, now + WORD_SECONDS)
        }
        return dictOf(
            "found" to word, "name" to found.name.take(LONGEST), "codec" to found.sound.codec, "kbps" to found.sound.kbps, "away" to _away(found.address),
            "known" to database.query("SELECT 1 FROM u.radio_stations WHERE address = ?", found.address).isNotEmpty(),
        )
    }

    /** What `look` found under this word. */
    fun _waits(word: Any?): radiorelay.Found {
        val waits = _lock.hold { if (word is String) _found[word] else null }
        if (waits == null || waits.until < time.monotonic()) {
            throw RadioError(AGAIN, 410)
        }
        return waits.found
    }

    /** (database.lock held) */
    fun _free(c: sqlite3.Connection, address: String, id: Long = 0) {
        if (c.execute("SELECT 1 FROM u.radio_stations WHERE address = ? AND id != ?", address, id).fetchone() != null) {
            throw RadioError("You have this station already", 409)
        }
    }

    /** POST /api/radio/add {"found", "name"}: the list, and the `id` of the new one. */
    fun add(word: Any?, asked: Any?): Dict {
        val name = _name(asked)
        if (!ready()) {
            throw NotHere()
        }
        val f = _waits(word)
        val id: Any?
        database.lock().hold {
            val c = database.conn()
            _free(c, f.address)
            if (int(c.execute("SELECT COUNT(*) FROM u.radio_stations").fetchone()!![0]) >= MOST) {
                throw RadioError("You can have $MOST stations: remove one to make room", 409)
            }
            id = c.execute("INSERT INTO u.radio_stations (address, name, kind, kbps, added) VALUES (?, ?, ?, ?, ?)", f.address, name, f.sound.kind, f.sound.kbps, time.time()).lastrowid
            c.commit()
        }
        _lock.hold { _found.remove(word as String) }
        return dictOf(*listing(all = true).pairs, "id" to id)
    }

    /** POST /api/radio/<id>/edit {"name", "found"?, "image"?: false}: another name; another address, which was looked at; without its image. */
    fun edit(id: Long, asked: Any?, word: Any? = null, image: Any? = null): Dict {
        val name = _name(asked)
        val was = station(id)
        val f = if (word == null) null else _waits(word)
        database.lock().hold {
            val c = database.conn()
            if (f != null) {
                _free(c, f.address, id)
                c.execute("UPDATE u.radio_stations SET address = ?, kind = ?, kbps = ? WHERE id = ?", f.address, f.sound.kind, f.sound.kbps, id)
            }
            c.execute("UPDATE u.radio_stations SET name = ?, art_hash = ? WHERE id = ?", name, if (image == false) "" else was["art_hash"], id)
            c.commit()
        }
        if (f != null) {
            _lock.hold { _found.remove(word as String) }
            radiorelay.end(id)  // whoever listens begins again with the new one
        }
        return listing(all = true)
    }

    /** POST /api/radio/<id>/image: a picture of theirs, kept as an album's own cover is: thumbnails only, without what a camera writes in a file. */
    fun image(id: Long, ctype: String, data: ByteArray): Dict {
        station(id)
        val digest = covers.kept(ctype, data)
        database.lock().hold {
            database.conn().execute("UPDATE u.radio_stations SET art_hash = ? WHERE id = ?", digest, id)
            database.conn().commit()
        }
        return listing(all = true)
    }

    /** POST /api/radio/<id>/remove. One that is gone already is no error. */
    fun remove(id: Long): Dict {
        if (ready() && database.query("SELECT 1 FROM u.radio_stations WHERE id = ?", id).isEmpty()) {
            return listing(all = true)
        }
        station(id)  // or radio is off
        database.lock().hold {
            database.conn().execute("DELETE FROM u.radio_stations WHERE id = ?", id)
            database.conn().commit()
        }
        radiorelay.end(id)
        return listing(all = true)
    }
}
