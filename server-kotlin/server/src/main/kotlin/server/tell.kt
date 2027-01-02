package server

import base.*
import kotlin.math.abs

/**
 * Not in Python. That there is a new episode, told to a client that is not open (shared/episode_news.md).
 *
 * A client says where it can be told (`to`, an address that means nothing to this server) and for which podcasts. When a round of feeds is over and something new
 * came, this server seals one message for each such address (server/seal.kt) and gives it to a relay, which passes it on and cannot read it.
 *
 * It sleeps: RELAY is empty, so nothing of this is there. No answer names it, /api/hello does not say `episode_news`, no thread runs and nothing is sent.
 *
 * An entry stands in data/episode-news.json (0600), in no backup, log, event or answer: {"to", "way", "profile", "device" or "key", "podcasts": {its number:
 * {"after": the newest episode that the client knows, "on": since when}}, "seen" and "home": when the client last said so, there at home, "told": the newest episode
 * that it was told of, "owes": since when something is to be told, "late": since when it is over by the clock}. The key of a device that came in with an invitation is worked out each time and not kept.
 */
object tell {
    val log = logging.getLogger("wax-player")

    var RELAY = ""  // its name on the internet, written here and never taken from a client. "": there is none
    val SETTING = "episode_news"  // in settings.json: the admin's switch, on from the start, as podcasts themselves are off until an admin turns them on
    val FILE = "episode-news.json"
    val TO = re.compile("[A-Za-z0-9:_-]{1,400}"); val WAY = re.compile("[a-z0-9-]{1,20}")
    var OF_ONE = 20; var MOST = 100  // entries of a profile, of the server
    val PODCASTS = 50  // of an entry
    val DAY = 86400.0
    val SILENT = 180 * DAY  // without a word of the client, and the entry ends
    val AT_HOME = 45 * DAY  // one with a key of its own, without a word at home: whoever was here once is not told for ever
    val LATE = 7 * DAY  // one that is over by the clock is not told any more, and goes so much later, if the clock still says so: a NAS may begin in 1970
    var EVERY = 1.0  // seconds between two messages: a relay takes about one a second of a server
    val PAUSES = listOf(60.0, 300.0, 900.0, 3600.0, 7200.0); val PAUSE = 14400.0  // seconds, after an answer that did not come, for all entries together; then always the last
    val TRIES = DAY  // for so long

    val _lock = threading.RLock()  // one change at a time. Never held while something is sent
    var _wake = threading.Event()
    @Volatile var _came = false  // a feed brought an episode in this round
    @Volatile var _look = true  // a round is over, or the server began: who is to be told?
    @Volatile var _until = 0.0  // time.monotonic: the relay rests until then
    @Volatile var _failed = 0  // tries in a row
    val _told: MutableMap<String, Long> = sharedMap()  // the newest episode an address was told of, also when that could not be written down
    @Volatile var _thread: threading.Thread? = null

    /** Whether this server could do it at all. Not: it is as if nothing of this was written. */
    fun there(): Boolean {
        return RELAY.isNotEmpty() && config.METADATA_ONLINE
    }

    fun isOn(): Boolean {
        return renderers.loadSettings()[SETTING] != false
    }

    fun ready(): Boolean {
        return there() && isOn() && podcasts.ready()
    }

    /** The admin's switch. Off: every entry ends. */
    fun turnOn(on: Boolean) {
        renderers.saveSettings(SETTING to on)
        if (!on) {
            forgetAll()
        }
    }

    // ── what is kept ──────────────────────────────────────────

    /** OSError: it cannot be read. That is not the same as nobody. What makes no sense is left out: a client says it anew. */
    fun _entries(): List<Dict> {
        val found = try {
            signin._load(FILE, true)["entries"]
        } catch (e: signin.Unreadable) {
            (config.DATA_DIR / FILE).readText(encoding = "utf-8")  // an error again when it is the disk; else it is there, and no list
            null
        }
        return ((found as? List<*>) ?: listOf<Any?>()).filter { e -> _isEntry(e) }.map { e -> e as Dict }
    }

    fun _isEntry(e: Any?): Boolean {
        return e is Map<*, *> && listOf("to", "way", "profile").all { k -> e[k] is String } && listOf("seen", "home", "told").all { k -> e[k] is Number } &&
            (e["device"] is String || invitation.isSecret(e["key"])) &&
            (e["podcasts"] as? Map<*, *>)?.all { (p, x) -> p is String && re.fullmatch("[0-9]{1,18}", p) != null && x is Map<*, *> && x["after"] is Number && x["on"] is Number } == true
    }

    fun _save(entries: List<Dict>) {
        signin._save(FILE, dictOf("entries" to entries))
    }

    fun _same(one: Dict, other: Dict): Boolean {
        return one["to"] == other["to"] && one["device"] == other["device"] && one["key"] == other["key"]
    }

    /** One entry anew, if it is still there; null: it ends. */
    fun _note(entry: Dict, anew: ((Dict) -> Dict)?) {
        _lock.hold {
            val all = _entries()
            if (all.any { e -> _same(e, entry) }) {
                _save(all.mapNotNull { e -> if (_same(e, entry)) anew?.invoke(e) else e })
            }
        }
    }

    /** What this server and the device both know since it came in, or null: there is no such device (any more). OSError: it cannot be told now. Not whether its key is
     * too old for the port outside: a device may be used at home only, and an entry has an end of its own. */
    fun _shared(device: String): String? {
        val d = (invitation._devices().entries + invitation._signed().entries).firstOrNull { (k, d) -> d["id"] == device && k !in invitation._ended }?.value ?: return null
        if ("mark" in d && !signin.isOnList(d.str("address"), d.str("mark"))) {  // the person who let it in is off the list
            return null
        }
        val shared = d["shared"]
        return if (shared is String && re.fullmatch("[0-9a-f]{64}", shared) != null) shared else null
    }

    // ── what a client says ────────────────────────────────────

    /** All of it each time, for the request's profile: a second time changes nothing, and no podcast ends it. `asks`: the device that shows its key at the port
     * for outside, which speaks for itself alone; null: at home. The answer never says whether an address was known. */
    fun say(body: Dict, asks: String? = null): Dict {
        val to = body["to"]; val was = body["was"] ?: ""; val way = body["way"]; val device = body["device"]; val key = body["key"]
        if (to !is String || TO.fullmatch(to) == null || was !is String || was.isNotEmpty() && TO.fullmatch(was) == null || way !is String || WAY.fullmatch(way) == null) {
            throw podcasts.PodcastError("to, was and way are short names")
        }
        if ((device == null) == (key == null)) {
            throw podcasts.PodcastError("either device or key")
        }
        if (asks != null && (key != null || device != asks)) {
            throw podcasts.PodcastError("this is only possible at home", 403)
        }
        if (key != null && !invitation.isSecret(key) || device != null && (device !is String || _shared(device) == null)) {
            throw podcasts.PodcastError("this device cannot be told")
        }
        val wanted = _wanted(body["podcasts"])
        val who = profiles.current()
        val followed = database.query("SELECT podcast FROM u.podcast_follows WHERE profile = wax_profile() AND ended IS NULL").map { r -> r.long("podcast") }.toSet()
        val mine = wanted.filterKeys { p -> p in followed }
        _lock.hold {
            val now = time.time()
            val all = _entries()
            val its = { e: Dict -> (e["to"] == to || was.isNotEmpty() && e["to"] == was) && (asks == null || e["device"] == asks) }
            val before = all.firstOrNull { e -> its(e) && e["to"] == to } ?: all.firstOrNull(its)
            var others = all.filter { e -> !its(e) }
            if (mine.isEmpty()) {
                if (others.size != all.size) {
                    _save(others)
                }
                return dictOf("ok" to true, "podcasts" to mutableListOf<Any?>())
            }
            val full = { others.count { e -> e["profile"] == who } >= OF_ONE || others.size >= MOST }
            if (full()) {
                others = _tidy(others, now)  // those that are over take nobody's place
            }
            if (full()) {
                throw podcasts.PodcastError("too many devices are told already: end one first", 409)
            }
            val bells = if (before != null && before["profile"] == who) before.dict("podcasts") else dictOf()
            val made = dictOf(
                "to" to to, "way" to way, "profile" to who, *(if (device != null) arrayOf("device" to device) else arrayOf("key" to key)),
                "podcasts" to dictOf(*mine.map { (p, after) -> s(p) to dictOf("after" to after, "on" to ((bells[s(p)] as? Map<*, *>)?.get("on") ?: now)) }.toTypedArray()),
                "told" to ((before?.get("told") as? Number)?.toLong() ?: 0L), "owes" to before?.get("owes"), "seen" to now,
                "home" to (if (asks == null) now else before?.get("home") ?: 0.0),
            )
            // that it was here is written once a day: a NAS lets its disks sleep
            val times = setOf("seen", "home", "late")
            if (before == null || json.dumps(made.filterKeys { k -> k !in times }) != json.dumps(before.filterKeys { k -> k !in times }) ||
                abs(now - before.num("seen")) >= DAY || asks == null && abs(now - before.num("home")) >= DAY || before["late"] != null || all.size != others.size + 1
            ) {
                _save(others + made)
            }
        }
        return dictOf("ok" to true, "podcasts" to mine.keys.toMutableList())
    }

    /** {its number: the newest episode that the client knows}. */
    fun _wanted(said: Any?): Map<Long, Long> {
        if (said !is List<*>) {
            throw podcasts.PodcastError("podcasts is a list")
        }
        if (said.size > PODCASTS) {
            throw podcasts.PodcastError("too many podcasts for one device", 409)
        }
        val whole = { x: Any? -> if ((x is Int || x is Long) && long(x) in 0 until (1L shl 62)) long(x) else throw podcasts.PodcastError("id and after are numbers") }
        return said.associate { p -> if (p is Map<*, *>) Pair(whole(p["id"]), whole(p["after"])) else throw podcasts.PodcastError("id and after are numbers") }
    }

    /** For the settings of the request's profile: how many devices are told, and nothing about them. */
    fun public(): Dict {
        return dictOf("devices" to _entries().count { e -> e["profile"] == profiles.current() })
    }

    /** Every entry of the request's profile. */
    fun end(): Dict {
        val who = profiles.current()
        _lock.hold {
            val all = _entries(); val others = all.filter { e -> e["profile"] != who }
            if (others.size != all.size) {
                _save(others)
            }
        }
        return public()
    }

    /** Podcasts are turned off, or this. An error is told in the log: with the switch off nothing is sent all the same. */
    fun forgetAll() {
        try {
            _lock.hold {
                if (_entries().isNotEmpty()) {
                    _save(listOf())
                }
            }
        } catch (e: OSError) {
            log.warning("news of episodes: who is told could not be forgotten (%s)", traceback.kindName(e))
        }
    }

    /** Without those that are over: their profile, their device or all their podcasts are gone, or the client was silent for too long, and still is LATE later. */
    fun _tidy(entries: List<Dict>, now: Double): List<Dict> {
        val follows = database.query("SELECT profile, podcast FROM u.podcast_follows /* every profile */ WHERE ended IS NULL").map { r -> Pair(r.str("profile"), s(r["podcast"])) }.toSet()
        return entries.mapNotNull { e ->
            val device = e["device"] as? String
            val left = e.dict("podcasts").filterKeys { p -> Pair(e.str("profile"), p) in follows }.toMutableMap()
            val silent = abs(now - e.num("seen")) >= SILENT || device == null && abs(now - e.num("home")) >= AT_HOME
            val late = e["late"] as? Number
            when {
                left.isEmpty() || !profiles.exists(e.str("profile")) || device != null && _shared(device) == null -> null
                silent && late == null -> e.with("podcasts" to left, "late" to now)
                silent -> if (abs(now - late!!.toDouble()) >= LATE) null else e.with("podcasts" to left)
                late != null -> e.with("podcasts" to left, "late" to null)
                else -> if (left.size == e.dict("podcasts").size) e else e.with("podcasts" to left)
            }
        }
    }

    // ── what is told ──────────────────────────────────────────

    /** All that is new for this entry since its client was last open, the newest first: not played or begun by its profile, still in its feed, and not from long before
     * the client asked for it. One that only came back under another number is not new. */
    fun _newFor(entry: Dict): List<Dict> {
        profiles.use(entry.str("profile")) {
            return entry.dict("podcasts").flatMap { (podcast, said) ->
                val bell = said as Dict
                database.query(
                    "SELECT e.id, e.podcast, e.title FROM u.podcast_episodes e JOIN u.podcast_follows f ON f.podcast = e.podcast AND f.profile = wax_profile() AND f.ended IS NULL" +
                    " LEFT JOIN u.podcast_places s ON s.episode = e.id AND s.profile = wax_profile()" +
                    " WHERE e.podcast = ? AND e.id > ? AND e.gone IS NULL AND s.episode IS NULL AND (e.published = 0 OR e.published > ?)" +
                    " AND NOT EXISTS (SELECT 1 FROM u.podcast_episodes b WHERE b.podcast = e.podcast AND b.id < e.id AND b.title = e.title AND b.published = e.published)",
                    long(podcast), maxOf(0L, bell.long("after") - podcasts.NUMBERS), bell.num("on") - DAY,
                )
            }.sortedByDescending { r -> r.long("id") }.map { r -> dictOf("podcast" to r["podcast"], "episode" to podcasts.number(r.long("id")), "title" to r["title"]) }
        }
    }

    /** A feed brought an episode: when the round is over, somebody may be told. */
    fun somethingCame() {
        _came = true
    }

    /** No feed is due just now: one message for all that came, and not one for each feed. */
    fun roundOver() {
        if (_came) {
            _came = false; _look = true
            _wake.set()
        }
    }

    /** The newest episode that an entry was told of. */
    fun _knows(entry: Dict): Long {
        return maxOf(entry.long("told"), _told[entry.str("to")] ?: 0L)
    }

    /** Who is to be told of something they were not told of yet. */
    fun _lookAround() {
        val newest = podcasts.number((database.query("SELECT MAX(id) AS n FROM u.podcast_episodes")[0]["n"] as? Number)?.toLong() ?: 0L)
        _lock.hold {
            val all = _entries(); val now = time.time()
            for ((to, n) in _told.toMap()) {  // after a backup was restored the numbers go on from an earlier one
                if (all.any { e -> e["to"] == to }) _told[to] = minOf(n, newest) else _told.remove(to)
            }
            val anew = _tidy(all, now).map { e ->
                val known = if (e.long("told") > newest) e.with("told" to newest) else e
                if (known["owes"] == null && known["late"] == null && (_newFor(known).firstOrNull()?.long("episode") ?: 0L) > _knows(known)) known.with("owes" to now) else known
            }
            if (json.dumps(anew) != json.dumps(all)) {
                _save(anew)
            }
        }
    }

    /** Sealed for it, or null: its device is gone. */
    fun _sealed(entry: Dict, news: List<Dict>): String? {
        val server = database.serverId(); val device = entry["device"] as? String
        val key = if (device == null) base64.urlsafeB64decode(entry.str("key") + "=") else seal.keyOf(_shared(device) ?: return null, server, entry.str("to"))
        val lines = news.take(seal.LINES).map { n -> n.with("title" to podcasts._short(n.long("podcast"), n.str("title"))) }
        return seal.seal(key, seal.message(server, long(time.time()), news.size, lines))
    }

    /** One after another, to all that are to be told; not more than one every EVERY seconds. */
    fun step() {
        if (!ready()) {
            return
        }
        if (_look) {
            _look = false
            try {
                _lookAround()
            } catch (e: Throwable) {
                _look = true  // it is looked at again
                throw e
            }
        }
        var first = true
        for (entry in _entries().filter { e -> e["owes"] is Number }) {
            if (time.monotonic() < _until) {
                return
            }
            if (!first) {
                time.sleep(EVERY)
            }
            try {
                val goesOn = _tellOne(entry) ?: continue  // null: nothing was sent
                first = false
                if (!goesOn) {
                    return
                }
            } catch (e: Exception) {  // this one alone: a full disk, say. The others are told all the same
                first = false
                log.warning("news of episodes: %s", traceback.kindName(e))  // not its words, which may hold an address
            }
        }
        if (_entries().none { e -> e["owes"] is Number }) {  // the next one begins with short pauses again
            _failed = 0; _until = 0.0
        }
    }

    /** As it stands now: much may have been said since the round began. True: the relay took it or refused this one alone; false: all rest; null: nothing was sent. */
    fun _tellOne(was: Dict): Boolean? {
        val entry = _entries().firstOrNull { e -> _same(e, was) && e["owes"] is Number }
        if (entry == null || !ready()) {
            return null
        }
        val news = _newFor(entry)
        if (news.isEmpty() || entry["late"] != null || news[0].long("episode") <= _knows(entry) || abs(time.time() - entry.num("owes")) >= TRIES) {
            _note(entry) { e -> e.with("owes" to null, "told" to _knows(e)) }  // played meanwhile, or nobody took it for so long: the next new one tells of it too
            return null
        }
        val sealed = _sealed(entry, news)
        if (sealed == null) {
            _note(entry, null)
            return null
        }
        val status = _give(entry, sealed)
        if (status !in listOf(200, 400, 410)) {
            val pause = PAUSES.getOrElse(_failed) { PAUSE } * random.uniform(1.0, 1.3)  // by chance: not all servers come back in the same minute
            _failed += 1
            _until = time.monotonic() + pause
            log.info("news of episodes: not taken (%s), again in %d minutes", if (status == 0) "no answer" else s(status), long(pause / 60))
            return false
        }
        _failed = 0
        if (status == 410) {
            _note(entry, null)
        } else {  // 400: it was not understood, and would not be the next time
            val told = news[0].long("episode")
            _told[entry.str("to")] = told
            _note(entry) { e -> e.with("owes" to null, "told" to told) }
        }
        return true
    }

    /** What the relay says to it, 0: nothing. */
    fun _give(entry: Dict, sealed: String): Int {
        try {
            return outward.post("https://$RELAY/1/tell", json.dumps(dictOf("way" to entry["way"], "to" to entry["to"], "sealed" to sealed)).encode())
        } catch (e: outward.Refused) {
            return 0
        }
    }

    /** Seconds until the relay is asked again; null: nobody waits to be told, and no clock runs. */
    fun _rests(): Double? {
        return if (_entries().any { e -> e["owes"] is Number }) maxOf(60.0, _until - time.monotonic()) else null  // 60: one that failed by itself
    }

    fun startBackground() {
        if (!there() || _thread != null) {
            return
        }

        fun loop() {
            _wake.set()
            var rests: Double? = null
            while (true) {
                _wake.wait(rests)
                _wake.clear()
                try {
                    step()
                    rests = if (ready()) _rests() else null
                } catch (e: Throwable) { if (e is BaseException) throw e
                    rests = PAUSES[2]
                    log.warning("news of episodes: %s", traceback.kindName(e))  // not its words, which may hold an address
                }
            }
        }

        _thread = threading.Thread(target = { loop() }, daemon = true, name = "episode news")
        _thread!!.start()
    }
}
