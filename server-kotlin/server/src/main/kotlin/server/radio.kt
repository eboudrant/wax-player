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
    added   REAL NOT NULL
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

    val _COLUMNS = "SELECT id, address, name, kind, kbps FROM u.radio_stations"

    /** Away from home whoever listens asks the station itself. Not one with "?" in its address: what follows is often a key. */
    fun _away(address: String): Boolean = "?" !in address

    /** `all`: its address too, for whoever may change it. */
    fun _json(r: Map<String, Any?>, all: Boolean): Dict {
        return dictOf(
            "id" to r["id"], "name" to r["name"], "codec" to radiosound.codecOf(r.str("kind")), "kbps" to r["kbps"], "away" to _away(r.str("address")),
            *(if (all) arrayOf("address" to r["address"]) else arrayOf()),
        )
    }

    /** GET /api/radio: by name. */
    fun listing(all: Boolean = false): Dict {
        return dictOf("stations" to database.query("$_COLUMNS ORDER BY name_order(name), id").map { r -> _json(r, all) })
    }

    /** What is needed to play one: {"id", "address", "name", "kind", "kbps"}. */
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

    /** POST /api/radio/add {"found", "name"}. */
    fun add(word: Any?, asked: Any?): Dict {
        val name = _name(asked)
        val waits = _lock.hold { if (word is String) _found[word] else null }
        if (!ready()) {
            throw NotHere()
        }
        if (waits == null || waits.until < time.monotonic()) {
            throw RadioError(AGAIN, 410)
        }
        val f = waits.found
        database.lock().hold {
            val c = database.conn()
            if (c.execute("SELECT 1 FROM u.radio_stations WHERE address = ?", f.address).fetchone() != null) {
                throw RadioError("You have this station already", 409)
            }
            if (int(c.execute("SELECT COUNT(*) FROM u.radio_stations").fetchone()!![0]) >= MOST) {
                throw RadioError("You can have $MOST stations: remove one to make room", 409)
            }
            c.execute("INSERT INTO u.radio_stations (address, name, kind, kbps, added) VALUES (?, ?, ?, ?, ?)", f.address, name, f.sound.kind, f.sound.kbps, time.time())
            c.commit()
        }
        _lock.hold { _found.remove(word as String) }
        return listing(all = true)
    }

    /** POST /api/radio/<id>/rename {"name"}. */
    fun rename(id: Long, asked: Any?): Dict {
        val name = _name(asked)
        _change("UPDATE u.radio_stations SET name = ? WHERE id = ?", name, id)
        return listing(all = true)
    }

    /** POST /api/radio/<id>/remove. One that is gone already is no error. */
    fun remove(id: Long): Dict {
        if (ready() && database.query("SELECT 1 FROM u.radio_stations WHERE id = ?", id).isEmpty()) {
            return listing(all = true)
        }
        _change("DELETE FROM u.radio_stations WHERE id = ?", id)
        radiorelay.end(id)
        return listing(all = true)
    }

    fun _change(sql: String, vararg args: Any?) {
        if (!ready()) {
            throw NotHere()
        }
        database.lock().hold {
            val n = database.conn().execute(sql, *args).rowcount
            database.conn().commit()
            if (n == 0) {
                throw NotHere()
            }
        }
    }
}
