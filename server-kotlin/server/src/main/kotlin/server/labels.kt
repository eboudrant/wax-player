package server

import base.*

/**
 * wax-player: the record label an album came out on first ("the original label"), from MusicBrainz
 * MusicBrainz keeps the label with each release (an edition: a country, a year, a reissue), not with the album, so the
 * editions of an album that server/metadata.py has matched already are asked for, one or two requests for each album.
 * All that is sent is the album's number at MusicBrainz, never a title, a file's name or anything of the owner.
 * Stored in user.db (u.album_labels, by album key), so that a rescan keeps it. Read as a list of labels, each with its albums (`listing`), and
 * with an album (`named`); names that differ only in capitals, accents or "Records" are one label there. */
object labels {
    val RETRY_NONE_DAYS = 30  // an album without a label there is asked for again
    val PER_PAGE = 100  // the most that MusicBrainz gives at once
    val MAX_PAGES = 10
    var PAUSE = 2.0  // seconds between two albums: nobody waits for this, and others use MusicBrainz too
    val MAX_FAILURES = 5  // in a row: MusicBrainz is away, or too busy for us
    val GO_ON_AFTER = 3600.0  // seconds until those that failed are asked again
    val A_DAY = 86400.0  // ... when nothing was answered at all
    val MAX_LABELS = 5  // of one release: a small label and the large one behind it
    val LONGEST = 200  // characters of a name
    val NO_LABEL = "157afde4-4bf5-4039-8ad2-5a15acc85176"  // MusicBrainz's "[no label]": the artist published it alone

    val LABELS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_labels (
    album_key  TEXT PRIMARY KEY,
    mbid       TEXT NOT NULL,               -- the release group asked for: another one is asked for anew
    labels     TEXT NOT NULL DEFAULT '[]',  -- JSON: [{"id", "name"}], the first one first; [] = asked, none there
    released   TEXT NOT NULL DEFAULT '',    -- the date of the release they are from, as MusicBrainz gives it
    checked_at REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS u.hidden_labels (  -- not in Python: left out of the list, for everybody
    label      TEXT PRIMARY KEY,            -- what it is known by (`one`)
    name       TEXT NOT NULL,
    hidden_at  REAL NOT NULL
);
"""

    val _ID = re.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    val _DATE = re.compile("[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?")
    var _trigger = threading.Event()
    var _failed: MutableMap<String, Double> = sharedMap()  // release groups that were not answered, and when

    // ── which label ───────────────────────────────────────────

    /** The date as far as it is known: "1994-??-06" is 1994. "" without a year. */
    fun _date(release: Dict): String {
        val date = release["date"]
        if (date !is String || _DATE.match(date) == null) {
            return ""
        }
        return if (_DATE.fullmatch(date) != null) date else date.cut(0, 4)
    }

    /** To sort by: "1999" alone comes after the days known in 1999, "1999-05" after those known in May. */
    fun _order(date: String): String {
        return (date + "-99-99").cut(0, 10)
    }

    /** (id, name) of a release's labels; () when it came out without one; None when MusicBrainz does not know. */
    fun _named(release: Dict): List<Pair<String, String>>? {
        var known = false; val out: MutableMap<String, String> = linkedMapOf()
        for (line in (release["label-info"] or { listOf<Any?>() }) as Iterable<Any?>) {
            val label = if (line is Map<*, *>) line["label"] else null
            if (label !is Map<*, *> || label["id"] !is String || label["name"] !is String) {
                continue
            }
            val name = " ".join((label["name"] as String).chars_.map { c -> if (c.isprintable()) c else " " }.joinToString("").split()).cut(0, LONGEST)
            if (_ID.fullmatch(label["id"] as String) == null || name.isEmpty()) {
                continue
            }
            known = true
            if (label["id"] != NO_LABEL) {
                out.getOrPut(label["id"] as String) { name }  // twice when it has two catalogue numbers
            }
        }
        return if (known) out.entries.map { it.key to it.value }.cut(0, MAX_LABELS) else null
    }

    /** The labels of the first release, and its date. When its label is not known, the next one of the same year is asked;
     * a later year is another edition, whose label says nothing about the first. Of several on one day (one for each
     * country) the labels that most of them name. */
    fun firstLabel(releases: List<Any?>): Pair<List<Dict>, String> {
        val official = releases.filter { r -> (r is Map<*, *>) && r["status"] in listOf(null, "", "Official") }.map { r -> r as Dict }
        val dated = official.filter { r -> _date(r).isNotEmpty() }.sortedBy { r -> _order(_date(r)) }
                if (dated.isNotEmpty()) {
            val year = _date(dated[0]).cut(0, 4)
            for (day in dated.filter { r -> _date(r).cut(0, 4) == year }.map { r -> _date(r) }.distinct()) {
                val named = dated.mapNotNull { r -> if (_date(r) == day) _named(r) else null }
                if (named.isNotEmpty()) {
                    return Pair(_said(_most(named)), day)
                }
            }
            return Pair(listOf(), "")
        }
        val named = official.mapNotNull { r -> _named(r) }.toMutableSet()
        return if (len(named) == 1) Pair(_said(named.first()), "") else Pair(listOf(), "")  // no date anywhere: only when they all agree
    }

    /** The label that most of these releases have, with the others of the release it is on most often. "No label" only when
     * no release names one. */
    fun _most(named: List<List<Pair<String, String>>>): List<Pair<String, String>> {
        var named = named
        named = named.filter { n -> n.isNotEmpty() }
        if (named.isEmpty()) {
            return listOf()
        }
        val first = Counter(named.flatMap { n -> n.map { (i, _) -> i } }).mostCommon(1)[0].first  // the first one met when several are named as often
        return Counter(named.filter { n -> n.any { (i, _) -> i == first } }).mostCommon(1)[0].first
    }

    fun _said(labels: List<Pair<String, String>>): List<Dict> {
        return labels.map { (i, name) -> dictOf("id" to i, "name" to name) }
    }

    // ── asking ────────────────────────────────────────────────

    /** Every release of a release group, with its labels. An answer that is not whole raises: half of the releases would
     * give a later edition's label, and one that is found is not asked for again. */
    fun releases(mbid: String): List<Any?> {
        if (_ID.fullmatch(mbid) == null) {
            throw ValueError("not a MusicBrainz number")
        }
        val out: MutableList<Any?> = mutableListOf()
        for (_i in 0 until MAX_PAGES) {
            val params = dictOf("release-group" to mbid, "inc" to "labels", "fmt" to "json", "limit" to PER_PAGE, "offset" to len(out))
            val answer = metadata.httpJson("${metadata.MB}/release?${urllib.parse.urlencode(params)}") as Dict
            val page = answer["releases"]; val count = answer["release-count"]
            if (page !is List<*> || !(count is Int || count is Long) || page.isEmpty() && len(out) < nearLong(count)) {
                throw ValueError("not a list of releases")
            }
            out.addAll(page)
            if (len(out) >= nearLong(count)) {
                break
            }
        }
        return out
    }

    fun _store(albumKey: String, mbid: String, found: List<Dict>, released: String) {
        database.lock().hold {
            val c = database.conn()
            c.execute(
                "INSERT INTO u.album_labels (album_key, mbid, labels, released, checked_at) VALUES (?, ?, ?, ?, ?)" +
                " ON CONFLICT(album_key) DO UPDATE SET mbid = excluded.mbid, labels = excluded.labels, released = excluded.released," +
                " checked_at = excluded.checked_at",
                albumKey, mbid, json.dumps(found, ensureAscii = false), released, time.time(),
            )
            c.commit()
        }
    }

    /** [{"id", "name"}] of an album, the first one first. None once it is matched with another album, or with none, until
     * that one was asked for. */
    fun ofAlbum(albumKey: String): List<Dict> {
        val rows = database.query(
            "SELECT l.labels FROM u.album_labels l JOIN u.album_info i ON i.album_key = l.album_key" +
            " WHERE l.album_key = ? AND i.status = 'found' AND json_extract(i.data, '\$.mbid') = l.mbid",
            albumKey,
        )
        return if (rows.isNotEmpty()) json.loads(rows[0].str("labels")) as List<Dict> else listOf()
    }

    // ── which albums a label has ──────────────────────────────

    val _RECORDS = re.compile("""(?<=[^\W_])\W+(?:records|recordings)$""")

    /** What a label is known by here: "Polydor", "polydor" and "Polydor Records" are one. MusicBrainz keeps some twice, one for each
     * company that had the name. "Virgin France" is another one than "Virgin". */
    fun one(name: String): String {
        val kept: MutableList<String> = mutableListOf()
        var latin = false
        for (c in unicodedata.normalize("NFKD", name).chars_) {
            if (unicodedata.combining(c) == 0) {
                latin = c < "ɐ"
            } else if (latin) {
                continue  // an accent; in other scripts such a mark makes another letter
            }
            kept.add(c)
        }
        val plain = " ".join(unicodedata.normalize("NFC", "".join(kept)).casefold().split())
        return _RECORDS.sub("", plain) or { plain }
    }

    val _OF =   // the albums (a) with the labels under their own key, and a set's with those of its discs
        "SELECT a.id, l.labels, {own} AS own, {place} AS place FROM albums a {discs} JOIN u.album_labels l ON l.album_key = {key}" +
        " JOIN u.album_info i ON i.album_key = l.album_key" +
        " WHERE i.status = 'found' AND json_extract(i.data, '\$.mbid') = l.mbid AND l.labels != '[]' AND {which}"
    val _DISCS = "JOIN set_discs d ON d.album_key = a.key"

    fun _asked(which: String): String {
        fun of(own: Int, place: Any, discs: String, key: String) = _OF.replace("{own}", "$own").replace("{place}", "$place").replace("{discs}", discs).replace("{key}", key).replace("{which}", which)
        val alone = of(own = 1, place = 0, discs = "", key = "a.key")
        return "$alone UNION ALL ${of(own = 0, place = "d.position", discs = _DISCS, key = "d.disc_key")} ORDER BY 1, 4"
    }

    /** An album -> its labels as {what it is known by: its name there}, the first one first. A set that has labels of its own says those. */
    fun _byAlbum(album: Long? = null): Map<Long, Map<String, String>> {
        val found: MutableMap<Long, MutableMap<String, String>> = linkedMapOf()
        val theirs: MutableMap<Long, MutableMap<String, String>> = linkedMapOf()
        val rows = if (album == null) database.query(_asked("1")) else database.query(_asked("a.id = ?"), album, album)
        for (r in rows) {
            val mine = (if (truthy(r["own"])) found else theirs).getOrPut(r.long("id")) { linkedMapOf() }
            for (label in json.loads(r.str("labels")) as List<Dict>) {
                mine.getOrPut(one(label.str("name"))) { label.str("name") }
            }
        }
        return LinkedHashMap<Long, Map<String, String>>(theirs).apply { putAll(found) }
    }

    /** [{"id", "name"}] of one album, for its page. The id is the one it has in `listing`. */
    fun named(album: Long): List<Dict> {
        return (_byAlbum(album)[album] ?: mapOf()).map { (i, name) -> dictOf("id" to i, "name" to name) }
    }

    /** Every label with the numbers of its albums, those with the most first, without those that are hidden. Its name is the one that most of them have. */
    fun listing(): List<Dict> {
        val away = database.query("SELECT label FROM u.hidden_labels").map { r -> r.str("label") }.toSet()
        return if (away.isEmpty()) _all() else _all().filter { l -> l.str("id") !in away }
    }

    /** Not in Python. Those that are left out of `listing`, by name, each with the albums it has now: they are not "without a label" for a client. */
    fun hidden(): List<Dict> {
        val rows = database.query("SELECT label, name FROM u.hidden_labels ORDER BY name COLLATE NOCASE, label")
        if (rows.isEmpty()) {
            return listOf()
        }
        val there = _all().associateBy { l -> l.str("id") }
        return rows.map { r ->
            val l = there[r.str("label")]
            dictOf("id" to r["label"], "name" to r["name"], "count" to (l?.get("count") ?: 0), "albums" to (l?.get("albums") ?: listOf<Any?>()))
        }
    }

    /** Hides a label of the list, or shows it again. False: there is none of this id. */
    fun hide(label: String, away: Boolean): Boolean {
        val name = if (away) (_all().firstOrNull { l -> l["id"] == label } ?: return false).str("name") else ""
        val changed = database.lock().hold {
            val c = database.conn()
            val n = if (away) c.execute("INSERT OR IGNORE INTO u.hidden_labels (label, name, hidden_at) VALUES (?, ?, ?)", label, name, time.time()).rowcount
                else c.execute("DELETE FROM u.hidden_labels WHERE label = ?", label).rowcount
            c.commit()
            n.toLong() > 0
        }
        if (changed) {
            _changed()  // `labels_turn`: the others read the list again
        }
        return changed || away  // hidden already is no fault; shown again, it has to have been hidden
    }

    fun _all(): List<Dict> {
        val albums: MutableMap<String, MutableList<Long>> = linkedMapOf()
        val names: MutableMap<String, Counter<String>> = linkedMapOf()
        for ((album, mine) in _byAlbum().entries.sortedBy { it.key }) {
            for ((i, name) in mine) {
                albums.getOrPut(i) { mutableListOf() }.add(album)
                names.getOrPut(i) { Counter<String>() }[name] += 1
            }
        }
        val out = albums.map { (i, a) -> dictOf("id" to i, "name" to names[i]!!.keys.minWith(compareBy<String>({ n -> -names[i]!![n] }, { n -> len(n) }, { n -> n })), "count" to len(a), "albums" to a) }
        return out.sortedWith(compareBy<Dict>({ x -> -x.int("count") }, { x -> x.str("id") }))
    }

    // ── in the background ─────────────────────────────────────

    /** Matched at MusicBrainz, and never asked for its label, asked under another match, or long ago without an answer;
     * the discs of a set too; the newest first, and those that failed last after all others: they must not keep them from their turn. */
    fun albumsToAsk(): List<Dict> {
        val rows = database.query(
            "SELECT a.id, a.key, json_extract(i.data, '\$.mbid') AS mbid FROM" +
            " (SELECT id, key, added_at FROM albums UNION ALL SELECT album_id, disc_key, added_at FROM set_discs) a JOIN u.album_info i ON i.album_key = a.key" +
            " LEFT JOIN u.album_labels l ON l.album_key = a.key" +
            " WHERE i.status = 'found' AND json_extract(i.data, '\$.mbid') IS NOT NULL" +
            " AND (l.album_key IS NULL OR l.mbid != json_extract(i.data, '\$.mbid') OR (l.labels = '[]' AND l.checked_at < ?))" +
            " ORDER BY a.added_at DESC, a.id",
            time.time() - RETRY_NONE_DAYS * A_DAY,
        )
        return rows.filter { r -> r["mbid"].let { it is String && _ID.fullmatch(it) != null } }.sortedBy { r -> _failed.get(r.str("mbid"), 0.0) }
    }

    var _state: MutableMap<String, Any?> = sharedMap("running" to false, "done" to 0, "total" to 0)
    @Volatile
    var _changes = 0  // of this start: each album that got its answer, and each beginning and end of a pass

    /** How far the asking is: of all the albums, those there is nothing more to ask about. Two numbers, no album's name. */
    fun state(): Dict {
        return _state.toMutableMap()
    }

    /** (how often the answers here or `state` changed, whether a pass goes on), from memory, for `news`. */
    fun progress(): Pair<Int, Boolean> {
        return Pair(_changes, _state["running"] as Boolean)
    }

    fun _changed(vararg now: Pair<String, Any?>) {
        _state.putAll(now)
        _changes += 1  // after it: who looks in between learns it at the next look
    }

    /** Ask for every album that needs it: (how many got an answer, how many have a label, whether all of them were
     * answered). Two copies of an album are asked for once. One that fails is left for the next pass. */
    fun runPass(): Triple<Int, Int, Boolean> {
        val answers: MutableMap<String, Pair<List<Dict>, String>?> = mutableMapOf()  // None: failed
        val todo = albumsToAsk()
        if (todo.isEmpty()) {
            return Triple(0, 0, true)
        }
        val total = database.query("SELECT (SELECT COUNT(*) FROM albums) + (SELECT COUNT(*) FROM set_discs) AS n")[0].int("n")
        _changed("running" to true, "done" to total - len(todo), "total" to total)
        try {
            return _askFor(todo, answers)
        } finally {
            _changed("running" to false)
        }
    }

    fun _askFor(todo: List<Dict>, answers: MutableMap<String, Pair<List<Dict>, String>?>): Triple<Int, Int, Boolean> {
        var failures = 0; var done = failures; var found = failures
        for (album in todo) {
            val mbid = album.str("mbid")
            if (mbid !in answers) {
                while (truthy(metadata.state()["running"]) && config.METADATA_ONLINE) {
                    time.sleep(PAUSE)  // new music first: both share the one request a second
                }
                if (!config.METADATA_ONLINE) {
                    return Triple(done, found, true)
                }
                try {
                    answers[mbid] = firstLabel(releases(mbid))
                    _failed.pop(mbid, null)
                    failures = 0
                } catch (e: Throwable) { if (e is BaseException) throw e
                    answers[mbid] = null; _failed[mbid] = time.time()
                    failures += 1
                    print("  labels: no answer for album ${s(album["id"])} (${s(traceback.typeName(e))}), asked again later")
                    if (failures >= MAX_FAILURES) {
                        print("  labels: MusicBrainz does not answer (${s(traceback.typeName(e))}), going on later")
                        return Triple(done, found, false)
                    }
                }
                time.sleep(PAUSE)
            }
            val answer = answers[mbid]
            if (answer != null) {
                _store(album.str("key"), mbid, answer.first, answer.second)  // a full disk ends the pass: no request after request that cannot be kept
                val (done_, found_) = Pair(done + 1, found + (if (answer.first.isNotEmpty()) 1 else 0)); done = done_; found = found_
                _changed("done" to _state.int("done") + 1)
            }
        }
        return Triple(done, found, null !in answers.values)
    }

    fun requestPass() {
        _trigger.set()
    }

    /** One pass; the seconds until the next one, None when nothing is left to ask. */
    fun _turn(): Double? {
        if (!config.METADATA_ONLINE) {
            return null
        }
        val done: Int
        val found: Int
        val whole: Boolean
        try {
            val (done_, found_, whole_) = runPass(); done = done_; found = found_; whole = whole_
        } catch (e: Throwable) { if (e is BaseException) throw e
            print("  labels pass failed: ${s(e)}")
            return A_DAY
        }
        if (done != 0) {
            print("  labels: asked for ${s(done)} albums, ${s(found)} found")
        }
        return if (whole) null else if (done != 0) GO_ON_AFTER else A_DAY
    }

    /** Its own thread: the first pass takes an hour or more, and must not hold up the album info of new music. */
    fun startBackground() {
        fun loop() {
            var wait: Double? = null
            while (true) {
                _trigger.wait(wait)
                _trigger.clear()
                wait = _turn()
            }
        }

        threading.Thread(target = { loop() }, name = "labels", daemon = true).start()
    }
}
