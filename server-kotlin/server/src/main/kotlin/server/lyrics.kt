package server

import base.*

/**
 * Not in Python. Lyrics that lie beside the music: `Song.lrc` (a time for each line) or `Song.txt` (plain), with the very name of a track (shared/lyrics.md).
 * They are only read. Nothing looks for them anywhere else, writes them or changes them.
 *
 * An experiment, off until an admin turns it on. Off: no scan looks for such files, no answer names them, and /api/hello does not say `lyrics`.
 *
 * A scan goes by the names of the files that it lists anyway: it opens none, and asks the disk nothing more. library.db keeps the name of the file, never what it says.
 * The words are read from the file when somebody asks, and are in no log, no backup, no search and no answer but that one. They are a stranger's text: text only,
 * with limits. */
object lyrics {
    val SETTING = "lyrics"  // in settings.json

    val LYRICS_SCHEMA = """
CREATE TABLE IF NOT EXISTS lyrics (
    path  TEXT PRIMARY KEY,   -- the track's
    file  TEXT NOT NULL,      -- the file with its words, a virtual path as well
    kind  TEXT NOT NULL       -- by the file's name: synced or plain
) WITHOUT ROWID;
"""
    val KINDS = mapOf(".lrc" to "synced", ".txt" to "plain")  // the first one wins where a track has both
    var MOST_BYTES = 512 * 1024  // a longer file is none of lyrics
    var MOST_LINES = 5000
    val LONGEST = 500  // letters of a line
    var MOST_LETTERS = 256 * 1024  // of all lines together: one line can have many times
    val TOGETHER = 8  // lines with the same time
    val LATEST = 100 * 3600.0  // seconds

    fun isOn(): Boolean {
        return renderers.loadSettings()[SETTING] == true
    }

    fun ready(): Boolean {
        return isOn()
    }

    /** For Settings: how many tracks have some, once it is on. */
    fun public(): Dict {
        if (!isOn()) {
            return dictOf("on" to false)
        }
        val many = database.query("SELECT l.kind, COUNT(*) AS n FROM lyrics l JOIN tracks t ON t.path = l.path GROUP BY l.kind").associate { r -> r.str("kind") to r["n"] }
        return dictOf("on" to true, "synced" to (many["synced"] ?: 0), "plain" to (many["plain"] ?: 0), "tracks" to database.query("SELECT COUNT(*) AS n FROM tracks")[0]["n"])
    }

    /** On: the next scan, which begins now, finds them. Off: it is as if there had never been any. */
    fun turnOn(on: Boolean): Dict {
        renderers.saveSettings(SETTING to on)
        if (on) {
            scanner.requestScan()
        } else {
            database.lock().hold {
                database.conn().execute("DELETE FROM lyrics")
                database.conn().commit()
            }
            scanner.albumsChanged()
        }
        return public()
    }

    // ── what a scan finds ─────────────────────────────────────

    /** The names that a scan came by, until it is over. */
    class Found {
        val files: MutableMap<String, String> = mutableMapOf()  // a path without its ending -> the file
        val unsure: MutableSet<String> = mutableSetOf()  // folders where one could not be looked at

        /** `file`: a virtual path that ends as one of KINDS. */
        fun see(file: String) {
            val of = _bare(file); val before = files[of]
            if (before == null || _kind(before) == "plain") {
                files[of] = file
            }
        }
    }

    fun _kind(file: String): String {
        return KINDS.getValue(file.takeLast(4).lower())
    }

    /** Accents are spelled in one way: two programs may have written the two names. */
    fun _bare(path: String): String {
        return unicodedata.normalize("NFC", path.substringBeforeLast("."))
    }

    /** After a scan: of these files, which it found, who has lyrics now? Only tracks of the library count: there are files that are not played, or not read yet.
     * `changed` is called as soon as something is written down, as the next piece may fail. A track that was not looked at keeps what it had. */
    fun scanned(tracks: Collection<String>, found: Found, changed: () -> Unit) {
        var any = false
        for (some in tracks.chunked(500)) {  // written down as they come: with a large library all of them would take a lot of memory
            val new = mutableListOf<List<Any?>>(); val gone = mutableListOf<List<Any?>>()
            val marks = ",".join(List(some.size) { "?" })
            for (r in database.query("SELECT t.path, l.file FROM tracks t LEFT JOIN lyrics l ON l.path = t.path WHERE t.path IN ($marks)", *some.toTypedArray())) {
                val path = r.str("path"); val had = r["file"]; val file = found.files[_bare(path)]
                if (Path(path).parent.asPosix() in found.unsure) {
                    continue
                }
                if (file != null && had != file) {
                    new.add(listOf(path, file, _kind(file)))
                } else if (file == null && had != null) {
                    gone.add(listOf(path))
                }
            }
            if (new.isEmpty() && gone.isEmpty()) {
                continue
            }
            database.lock().hold {
                if (!ready()) {  // turned off while it scanned
                    return
                }
                val c = database.conn()
                c.executemany("INSERT INTO lyrics (path, file, kind) VALUES (?,?,?) ON CONFLICT(path) DO UPDATE SET file = excluded.file, kind = excluded.kind", new)
                c.executemany("DELETE FROM lyrics WHERE path = ?", gone)
                c.commit()
            }
            any = true
            changed()
        }
        found.files.clear()  // nobody looks at them any more, and the scan goes on
        if (any) {
            database.lock().hold {
                database.conn().execute("DELETE FROM lyrics WHERE path NOT IN (SELECT path FROM tracks)")
                database.conn().commit()
            }
        }
    }

    // ── what an answer says of a track ────────────────────────

    /** "synced", "plain" or "", by the path of a track. */
    fun kind(path: String): String {
        return if (ready()) database.query("SELECT kind FROM lyrics WHERE path = ?", path).firstOrNull()?.str("kind") ?: "" else ""
    }

    /** Each of these tracks of an album that has some says so; the others say nothing. */
    fun mark(albumId: Long, tracks: List<Dict>) {
        if (!ready()) {
            return
        }
        val kinds = ofAlbums(albumId, albumId)
        for (t in tracks) {
            kinds[t.long("id")]?.let { k -> t["lyrics"] = k }
        }
    }

    /** A track's number -> its kind, for the albums with these numbers. */
    fun ofAlbums(first: Long, last: Long): Map<Long, String> {
        return database.query("SELECT t.id, l.kind FROM tracks t JOIN lyrics l ON l.path = t.path WHERE t.album_id BETWEEN ? AND ?", first, last).associate { r -> r.long("id") to r.str("kind") }
    }

    // ── the words ─────────────────────────────────────────────

    /** What the file says now, or null: there is none, or it is no text. */
    fun get(trackId: Long): Dict? {
        if (!ready()) {
            return null
        }
        val row = database.query("SELECT l.file FROM lyrics l JOIN tracks t ON t.path = l.path WHERE t.id = ?", trackId).firstOrNull() ?: return null
        val file = libraries.resolve(row.str("file")) ?: return null  // never out of the music folders, by a link neither
        val data = try {
            // opened first, and then looked at: another program writes into these folders, and may put a link in the file's place meanwhile
            val fd = os.open(file, os.O_RDONLY or os.O_NOFOLLOW or os.O_NONBLOCK)
            with_(os.fdopen(fd, "rb")) { f ->
                val st = os.fstat(fd)
                if (stat.S_ISREG(st.stMode) && st.stSize <= MOST_BYTES) f.read(MOST_BYTES + 1) else null
            } ?: return null
        } catch (e: OSError) {
            return null
        }
        val text = if (data.size > MOST_BYTES) null else decoded(data)
        return if (text == null) null else parsed(text, _kind(row.str("file")))
    }

    val WINDOWS = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ"  // what Windows has where Latin-1 has signs that nobody sees

    /** UTF-8, UTF-16 with its mark, else as Windows writes Latin-1, which every byte is. Null: it is no text. */
    fun decoded(data: ByteArray): String? {
        val marked = data.size >= 2 && (data[0] == (-1).toByte() && data[1] == (-2).toByte() || data[0] == (-2).toByte() && data[1] == (-1).toByte())
        val text = try {
            data.decode(if (marked) "utf-16" else "utf-8")
        } catch (e: UnicodeError) {
            if (marked) return null else data.decode("latin-1").map { ch -> if (ch in '\u0080'..'\u009F') WINDOWS[ch - '\u0080'] else ch }.joinToString("")
        }
        return if ("\u0000" in text) null else text.encode("utf-8", "ignore").decode().removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n")
    }

    val TIME = re.compile("""\[(\d{1,4}):([0-5]?\d)(?:[.:](\d{1,3}))?\]\s*""")
    val INSIDE = re.compile("""<\d{1,4}:[0-5]?\d(?:[.:]\d{1,3})?>\s?""")  // a time for a word: the line's own is enough
    val OFFSET = re.compile("""\[offset:\s*([+-]?\d{1,7})\s*\]""", re.IGNORECASE)  // ms: how much sooner they come
    val TAG = re.compile("""\[[A-Za-z#][\w #-]{0,30}:.*\]""")  // [ar:...], [length:...]
    val BROKEN = re.compile("""^(?:\[[\d.:\s-]*\]\s*)+""")  // a time that is none, such as [01:75.00]

    /** Text only: no control character, and none that turns the writing direction. */
    fun _clean(text: String): String {
        return text.replace("\t", " ").chars_.filter { ch -> unicodedata.category(ch) !in listOf("Cc", "Cs") && ch[0] !in '\u202A'..'\u202E' && ch[0] !in '\u2066'..'\u2069' && ch != "\uFEFF" }
            .take(LONGEST).joinToString("").strip()
    }

    /** {"kind", "lines"}: with "at", in seconds and in their order, when it is synced. A file that calls itself synced and has no time is plain. Null: it says nothing. */
    fun parsed(text: String, kind: String): Dict? {
        val lines = text.split("\n").take(MOST_LINES)
        if (kind == "synced") {
            val timed = mutableListOf<Pair<Double, String>>(); var sooner = 0.0
            for (line in lines) {
                var rest = line.take(4 * LONGEST).strip()
                OFFSET.fullmatch(rest)?.let { m -> sooner = int(m[1]!!) / 1000.0 }
                val times = mutableListOf<Double>()
                while (true) {
                    val m = TIME.match(rest) ?: break
                    times.add(int(m[1]!!) * 60.0 + int(m[2]!!) + (if (m[3] != null) float("0." + m[3]) else 0.0))
                    rest = rest.substring(m.end())
                }
                if (times.isNotEmpty()) {
                    val said = _clean(INSIDE.sub("", BROKEN.sub("", rest)))
                    timed.addAll(times.take(MOST_LINES - timed.size).map { at -> Pair(at, said) })
                }
            }
            if (timed.isNotEmpty()) {
                // what has the same time is one line, such as a line and its translation
                val at = linkedMapOf<Double, MutableList<String>>()
                for ((time_, said) in timed.map { (t, said) -> Pair(round(minOf(LATEST, maxOf(0.0, t - sooner)), 3), said) }.sortedBy { (t, _) -> t }) {
                    val there = at.getOrPut(time_) { mutableListOf() }
                    if (said.isNotEmpty() && there.size < TOGETHER && said !in there) {
                        there.add(said)
                    }
                }
                return dictOf("kind" to "synced", "lines" to _upTo(at.map { (t, said) -> dictOf("at" to t, "text" to said.joinToString("\n").chars_.take(LONGEST).joinToString("")) }))
            }
        }
        val plain = lines.map { l -> l.take(4 * LONGEST) }.filter { l -> kind == "plain" || TAG.fullmatch(l.strip()) == null }.map { l -> _clean(if (kind == "plain") l else BROKEN.sub("", l.strip())) }
            .dropWhile { l -> l.isEmpty() }.dropLastWhile { l -> l.isEmpty() }
        return if (plain.isEmpty()) null else dictOf("kind" to "plain", "lines" to _upTo(plain.map { l -> dictOf("text" to l) }))
    }

    /** The first ones, until there are MOST_LETTERS. */
    fun _upTo(lines: List<Dict>): List<Dict> {
        var letters = 0
        return lines.takeWhile { l ->
            letters += l.str("text").length
            letters <= MOST_LETTERS
        }
    }
}
