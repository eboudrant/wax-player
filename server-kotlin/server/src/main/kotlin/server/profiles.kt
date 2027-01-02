package server

import base.*

/**
 * wax-player: profiles, the people who listen (one library, each with their own likes, history and plays)
 * The first profile is "main": everything recorded before profiles is its own. Other ids are random and never reused,
 * since browsers remember them. Tags stay shared, each remembers who added it (u.album_tags.added_by).
 *
 * A request is about the profile its page sends (header X-Wax-Profile, or ?profile=); without one, or with one that does
 * not exist, it is main. The handler sets it for the request (`use`), and SQL reads it with wax_profile(), a function of the
 * connection: every query on u.likes, u.plays or u.listens names the profile (tests/test_profiles.py checks it); one meant
 * for every profile says so in an SQL comment, / * every profile * /. Code running outside a request (the player recording
 * what plays) passes the profile itself: a queue entry knows who put it there (player.Entry.by).
 *
 * A profile has a name and a colour (COLORS, drawn as a round letter: static/wax-design/tokens.css --wx-person-*); anyone can make one, up
 * to MOST, and change its name. Only one that has nothing yet, no like, no listen and no playlist, can be removed, so nothing recorded is ever lost here.
 * Incognito, the theme, the meters' look and the cover's colours are each profile's too, in settings.json: main's stay where versions before profiles read them,
 * the others' are in a dict by profile (`setting`, `keep`).
 *
 * Not a lock: anyone who can open wax-player can choose any profile. What only an admin may change, once there is a PIN, is in server/admins.py. */
object profiles {
    val MAIN = "main"
    var VERSION = 2  // u.user_version once this migration ran (1: the history's copy of old plays, server/history.py)

    val PROFILES_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.profiles (
    id       TEXT PRIMARY KEY,
    name     TEXT NOT NULL,
    color    TEXT NOT NULL DEFAULT '',
    can_edit INTEGER NOT NULL DEFAULT 0,  -- an admin (server/admins.py); the first profile is one at first, and there always is one
    created  REAL NOT NULL,
    place    INTEGER NOT NULL DEFAULT 0  -- in the order that an admin gave them, from 1; 0: none yet, behind those that have one
);
"""

    val _current: contextvars.ContextVar<String> = contextvars.ContextVar("wax_profile", default = MAIN)
    @Volatile
    var _known: MutableSet<String> = mutableSetOf(MAIN)
    @Volatile
    var _admins: MutableSet<String> = mutableSetOf(MAIN)
    val _writing = threading.Lock()  // one change of the profiles at a time
    @Volatile
    var changes = 0  // of who there is, their names, colours and who is an admin, since the start (server/news.py)

    val COLORS = listOf("sand", "sky", "leaf", "rose", "lilac", "coral", "mint", "straw")  // the names of tokens; the first free one is offered
    var MOST = 12
    val NAME_LENGTH = 30

    class ProfileError(message: String, status: Int = 400) : ValueError(message) {
        var status = status
    }

    /** The profile of the request being answered (main outside a request). */
    fun current(): String {
        return _current.get()
    }

    /** Answer as `profile`: what is read and written in this block is theirs. */
    inline fun <T> use(profile: String, block: () -> T): T {
        val token = _current.set(profile)
        try {
            return block()
        } finally {
            _current.reset(token)
        }
    }

    fun exists(profile: String): Boolean {
        return profile in _known
    }

    fun isAdmin(profile: String): Boolean {
        return profile in _admins
    }

    /** The profile a page asked for, if there is one by that id; main otherwise. */
    fun chosen(asked: String): String {
        return if (asked.isNotEmpty() && exists(asked)) asked else MAIN
    }

    /** The first one first, then by the day they were made, whatever order an admin gave them: clients in use take the first of the list for `MAIN`. */
    fun allProfiles(): MutableList<Dict> {
        val rows = database.query("SELECT id, name, color, can_edit, place FROM u.profiles ORDER BY id != ?, created, id", MAIN)
        return rows.withIndex().map { (i, r) ->
            dictOf(*r.pairs, "can_edit" to truthy(r["can_edit"]), "color" to (if (r["color"] in COLORS) r["color"] else COLORS[i.mod(len(COLORS))])) }.toMutableList()
    }

    /** The profiles as the pages and clients see them, the first one first: id, name, colour, whether an admin (of use once there is a PIN), and
     * the place on the screen (from 1; 0: none, behind those that have one). */
    fun public(): MutableList<Dict> {
        return allProfiles().map { p ->
            dictOf("id" to p["id"], "name" to p["name"], "color" to p["color"], "admin" to p["can_edit"], "place" to p["place"]) }.toMutableList()
    }

    /** GET /api/profiles: who there is, who this request is about, the colours, and those that can be removed. */
    fun answer(): Dict {
        val listed = public()
        return dictOf(
            "profiles" to listed.map { p -> dictOf(*p.pairs, "empty" to (p.str("id") != MAIN && !_hasData(p.str("id")))) },
            "profile" to chosen(current()),
            "colors" to COLORS.toMutableList(),
            "most" to MOST,
        )
    }

    /** A name as it is kept: one line, not too long, nobody else's. */
    fun _name(asked: Any?, but: String = ""): String {
        if (asked !is String) {
            throw ProfileError("a profile needs a name")
        }
        val name = " ".join(asked.chars_.map { ch -> if (ch.isprintable()) ch else " " }.joinToString("").split())
        if (name.isEmpty()) {
            throw ProfileError("a profile needs a name")
        }
        if (len(name) > NAME_LENGTH) {
            throw ProfileError("a name has $NAME_LENGTH characters at most")
        }
        if (allProfiles().filter { p -> p.str("id") != but }.any { p -> p.str("name").casefold() == name.casefold() }) {
            throw ProfileError("there is already a profile named $name", 409)
        }
        return name
    }

    fun _color(asked: Any?): String {
        if (asked !in COLORS) {
            throw ProfileError("color must be one of ${", ".join(COLORS)}")
        }
        return asked as String
    }

    fun _admin(asked: Any?): Boolean {
        if (asked !is Boolean) {
            throw ProfileError("admin is true or false")
        }
        return asked
    }

    /** A new profile, with nothing in it yet; its id. */
    fun add(name: Any?, color: Any? = null, admin: Any? = false): String {
        var admin = admin
        var color = color
        var name = name

        _writing.hold {
            val listed = public()
            if (len(listed) >= MOST) {
                throw ProfileError("there can be $MOST profiles at most", 409)
            }
            name = _name(name)
            val taken = listed.map { p -> p["color"] }.toMutableSet()
            admin = _admin(admin)
            color = if (truthy(color)) _color(color) else COLORS.firstOrNull { c -> c !in taken } ?: COLORS[len(listed).mod(len(COLORS))]
            val new = secrets.tokenHex(8)
            database.lock().hold {
                val c = database.conn()
                c.execute("INSERT INTO u.profiles (id, name, color, can_edit, created) VALUES (?, ?, ?, ?, ?)", new, name, color, admin, time.time())
                c.commit()
                _known = (_known + new).toMutableSet()  // a new set: read without the lock
                if (admin) {
                    _admins = (_admins + new).toMutableSet()
                }
            }
            _changed()
            return new
        }
    }

    fun _changed() {
        changes += 1
    }

    /** Another name, another colour, an admin or not. Its likes and listens do not know the name: nothing moves. */
    fun change(profile: String, body: Dict) {
        _writing.hold {
            if (!exists(profile)) {
                throw ProfileError("no such profile", 404)
            }
            val new = dictOf()
            if ("name" in body) {
                new["name"] = _name(body["name"], but = profile)
            }
            if ("color" in body) {
                new["color"] = _color(body["color"])
            }
            if ("admin" in body) {
                new["can_edit"] = _admin(body["admin"])
                if (!truthy(body["admin"])) {
                    _anotherAdmin(profile)
                }
            }
            database.lock().hold {
                val c = database.conn()
                for ((column, value) in new) {
                    c.execute("UPDATE u.profiles SET ${s(column)} = ? WHERE id = ?", value, profile)
                }
                c.commit()
                if ("can_edit" in new) {
                    _admins = (if (truthy(new["can_edit"])) _admins + profile else _admins - profile).toMutableSet()
                }
            }
            _changed()
        }
    }

    /** All of them in another order: on the screen only (`place`). The list stays as it is, and who `MAIN` is too. */
    fun order(ids: Any?) {
        if (ids !is List<*> || !ids.all { i -> i is String }) {
            throw ProfileError("ids is the list of all the profiles")
        }
        _writing.hold {
            val places = allProfiles().associate { p -> p.str("id") to p.int("place") }
            if ((ids as List<String>).sorted() != places.keys.sorted()) {
                throw ProfileError("the profiles are others by now: look again", 409)
            }
            if (places.values.toList() == places.keys.map { i -> ids.indexOf(i) + 1 }) {
                return
            }
            database.lock().hold {
                val c = database.conn()
                c.executemany("UPDATE u.profiles SET place = ? WHERE id = ?", ids.withIndex().map { (n, i) -> listOf(n + 1, i) })
                c.commit()
            }
            _changed()
        }
    }

    /** Without an admin nobody could change the settings, once there is a PIN. */
    fun _anotherAdmin(profile: String) {
        if (_admins == mutableSetOf(profile)) {
            throw ProfileError("one admin has to stay: make somebody else one first", 409)
        }
    }

    fun _hasData(profile: String): Boolean {
        return listOf("likes", "plays", "listens", "playlists", "podcast_follows", "podcast_places", "podcast_likes")
            .any { table -> database.query("SELECT 1 FROM u.$table WHERE profile = ? LIMIT 1", profile).isNotEmpty() } ||
            database.query("SELECT 1 FROM u.podcast_marks WHERE profile = ? AND episode > 0 LIMIT 1", profile).isNotEmpty()
    }

    /** A profile made by mistake: only while it has no like, no listen, no podcast and no playlist, not even a deleted one. Its id is never used again. */
    fun remove(profile: String) {
        _writing.hold {
            if (!exists(profile)) {
                throw ProfileError("no such profile", 404)
            }
            if (profile == MAIN) {
                throw ProfileError("the first profile stays: it can have another name", 409)
            }
            _anotherAdmin(profile)
            database.lock().hold {
                if (_hasData(profile)) {
                    throw ProfileError("this profile has likes, listens, playlists or podcasts: it stays", 409)
                }
                val c = database.conn()
                c.execute("DELETE FROM u.profiles WHERE id = ?", profile)
                c.execute("DELETE FROM u.last_changes WHERE profile = ?", profile)  // of likes it took back
                c.execute("DELETE FROM u.podcast_marks WHERE profile = ?", profile)  // what it took away
                c.commit()
                _admins = (_admins - profile).toMutableSet()
                _known = (_known - profile).toMutableSet()  // from here what its pages and its queue play is the first profile's (`chosen`)
            }
            _changed()
            _settings.hold {  // as in `keep`: what somebody else chooses at this moment must not be lost
                val saved = renderers.loadSettings()
                renderers.saveSettings(*PERSONAL.values.filter { k -> saved[k] is Map<*, *> }.map { k -> k to saved.dict(k).filter { (p, _) -> p != profile }.toMutableMap() }.toTypedArray())
            }
        }
    }

    // ── the settings of each profile (data/settings.json) ──

    val PERSONAL = linkedMapOf(  // main's key, the others'
        "incognito" to "incognito_profiles",
        "theme" to "theme_profiles",
        "meter_look" to "meter_look_profiles",
        "cover_colors" to "cover_colors_profiles",
        "tab_order" to "tab_order_profiles",  // not in Python (server/orders.kt)
        "tag_order" to "tag_order_profiles",
    )

    /** What this profile chose, None when nothing. */
    fun setting(key: String, profile: String): Any? {
        val saved = renderers.loadSettings()
        if (profile == MAIN) {
            return saved[key]
        }
        val others = saved[PERSONAL.getValue(key)]
        return if (others is Map<*, *>) others[profile] else null
    }

    fun keep(key: String, value: Any?, profile: String) {
        if (profile == MAIN) {
            renderers.saveSettings(key to value)
            return
        }
        _settings.hold {  // read, then written: two people choosing at once must not lose one
            val others = renderers.loadSettings()[PERSONAL.getValue(key)]
            @Suppress("UNCHECKED_CAST")
            renderers.saveSettings(PERSONAL.getValue(key) to dictOf(*(if (others is Map<*, *>) others as Dict else dictOf()).pairs, profile to value))
        }
    }

    val _settings = threading.Lock()

    fun _reload(c: sqlite3.Connection) {
        _known = c.execute("SELECT id FROM u.profiles").map { r -> r[0] as String }.toMutableSet() or mutableSetOf(MAIN)
        _admins = c.execute("SELECT id FROM u.profiles WHERE can_edit").map { r -> r[0] as String }.toMutableSet()
    }

    /** At every start: the profiles table, and once (u.user_version < 2) the data of before profiles made main's.
     * In one transaction: stopped half way, the file is left as it was. Plays and listens get a profile column, likes
     * are rebuilt with the profile in their key, tags remember who added them, plays point to their listen. */
    fun setup(c: sqlite3.Connection) {
        c.executescript(PROFILES_SCHEMA)
        if ("place" !in _columns(c, "profiles")) {
            c.execute("ALTER TABLE u.profiles ADD COLUMN place INTEGER NOT NULL DEFAULT 0")  // versions before it read and write the others as ever
        }
        c.createFunction("wax_profile", 0, ::current)
        if (int(c.execute("PRAGMA u.user_version").fetchone()!![0]) < VERSION) {
            try {
                c.execute("BEGIN")
                _migrate(c)
                c.execute("PRAGMA u.user_version = $VERSION")  // a constant, not input
                c.execute("COMMIT")
            } catch (e: Throwable) {
                c.execute("ROLLBACK")
                throw e
            }
        }
        c.execute("INSERT OR IGNORE INTO u.profiles (id, name, can_edit, created) VALUES (?, 'Me', 1, ?)", MAIN, time.time())
        c.execute("UPDATE u.profiles SET can_edit = 1 WHERE id = ? AND NOT EXISTS (SELECT 1 FROM u.profiles WHERE can_edit)", MAIN)
        c.commit()
        _reload(c)
    }

    fun _columns(c: sqlite3.Connection, table: String): Set<String> {
        return c.execute("PRAGMA u.table_info($table)").map { r -> r[1] as String }.toMutableSet()  // a constant table name
    }

    fun _migrate(c: sqlite3.Connection) {
        // The defaults are for versions before profiles, which write rows without naming anyone: they go to main
        if ("profile" !in _columns(c, "plays")) {
            c.execute("ALTER TABLE u.plays ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
        }
        if ("listen_id" !in _columns(c, "plays")) {
            c.execute("ALTER TABLE u.plays ADD COLUMN listen_id INTEGER")  // the listen it counted (none before profiles)
        }
        if ("profile" !in _columns(c, "listens")) {
            c.execute("ALTER TABLE u.listens ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
        }
        if ("added_by" !in _columns(c, "album_tags")) {
            c.execute("ALTER TABLE u.album_tags ADD COLUMN added_by TEXT NOT NULL DEFAULT 'main'")
        }
        if ("profile" !in _columns(c, "likes")) {
            c.execute(
                "CREATE TABLE u.likes_new (" +
                " profile TEXT NOT NULL DEFAULT 'main'," +
                " kind    TEXT NOT NULL CHECK (kind IN ('album', 'track'))," +
                " key     TEXT NOT NULL," +
                " created REAL NOT NULL," +
                " PRIMARY KEY (profile, kind, key))",
            )
            c.execute("INSERT INTO u.likes_new (profile, kind, key, created) SELECT 'main', kind, key, created FROM u.likes")
            c.execute("DROP TABLE u.likes")
            c.execute("ALTER TABLE u.likes_new RENAME TO likes")
        }
        c.execute("CREATE INDEX IF NOT EXISTS u.listens_profile ON listens(profile, id)")
        c.execute("CREATE INDEX IF NOT EXISTS u.plays_profile ON plays(profile, played_at)")
    }
}
