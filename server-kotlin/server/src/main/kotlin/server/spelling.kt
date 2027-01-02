package server

import base.*

/**
 * wax-player: accented names, spelled two ways
 * Unicode can spell "é" as one character (NFC) or as "e" and an accent (NFD). macOS gives file names in the second form,
 * a NAS usually stores the first: the same music folder has other paths when wax-player moves from one to the other, and
 * the owner's data (likes, tags, plays, covers, sets: keyed by path and album key) would not be found again.
 * A name with a character that Windows does not allow (a "?", a space at the end) differs too: macOS stores it on a share as a
 * private character, U+F020 to U+F029, and shows it as it was; the NAS itself sees the private one.
 * After a scan, a key that is not in the library while the same name spelled the other way is, takes the library's
 * spelling. Files are never touched, a key that is in the library is never changed, and it works in both directions. */
object spelling {
    // (table, column, extra condition): constants, never input
    val TRACK_COLUMNS = listOf(
        Triple("plays", "track_path", ""),
        Triple("listens", "track_path", ""),
        Triple("likes", "key", " AND kind = 'track'"),
        Triple("playlist_tracks", "track_path", ""),
        Triple("album_set_tracks", "track_path", ""),
        Triple("track_edits", "track_path", ""),
        Triple("last_changes", "key", " AND what = 'track'"),
    )
    val ALBUM_COLUMNS = listOf(
        Triple("plays", "album_key", ""),
        Triple("listens", "album_key", ""),
        Triple("likes", "key", " AND kind = 'album'"),
        Triple("album_tags", "album_key", ""),
        Triple("album_covers", "album_key", ""),
        Triple("album_info", "album_key", ""),
        Triple("album_loudness", "album_key", ""),
        Triple("album_discogs", "album_key", ""),
        Triple("album_labels", "album_key", ""),
        Triple("album_edits", "album_key", ""),
        Triple("last_changes", "key", " AND what != 'track'"),
    )
    val SET_COLUMNS = listOf(Triple("album_set_discs", "disc_key", ""), Triple("album_sets", "cover", ""))

    // what macOS writes on an SMB share for the characters Windows does not allow (the "Services for Macintosh" mapping)
    val _PRIVATE = """"*:<>?\| .""".withIndex().associate { (i, c) -> 0xF020 + i to c }

    /** One form for both spellings, to compare names. */
    fun same(name: String): String {
        var name = name
        name = name.map { _PRIVATE[it.code] ?: it }.joinToString("")  // str.translate
        return if (len(name) <= tags.LONGEST) unicodedata.normalize("NFC", name) else name
    }

    /** Names not in `have` -> the same name as `have` spells it. Two files that differ only by their spelling (Linux
     * allows it) are ambiguous: left alone. */
    fun respelled(wanted: Set<String>, have: Set<String>): Map<String, String> {
        val lost = wanted.filter { n -> n !in have }.toMutableSet()
        if (lost.isEmpty()) {
            return mapOf()
        }
        val byForm: MutableMap<String, MutableList<String>> = mutableMapOf()
        for (n in have) {
            byForm.getOrPut(same(n)) { mutableListOf() }.add(n)
        }
        return lost.mapNotNull { n -> val found = byForm.get(same(n), mutableListOf()); if (len(found) == 1) n to found[0] else null }.associate { it }
    }

    fun _follow(c: sqlite3.Connection, columns: List<Triple<String, String, String>>, have: Set<String>): Int {
        var n = 0
        for ((table, column, also) in columns) {
            // SQL is safe here: the names come from the constants above, values are bound parameters
            val wanted = c.execute("SELECT DISTINCT ${s(column)} FROM u.${s(table)} WHERE 1${s(also)}").map { r -> r[0] as String }.toMutableSet()
            for ((old, new) in respelled(wanted, have)) {
                if (table == "last_changes") {  // the later of the two stays
                    userdata.moveChanges(c, if (columns === TRACK_COLUMNS) "track" else "album", old, listOf(new))
                    n += 1
                    continue
                }
                // OR IGNORE: what the library's spelling already has wins; the other row stays, nothing is deleted
                n += c.execute("UPDATE OR IGNORE u.${s(table)} SET ${s(column)} = ? WHERE ${s(column)} = ?${s(also)}", new, old).rowcount
            }
        }
        return n
    }

    /** Box sets found online, keyed by folder, with the folders of their discs inside. `now_called`: of these folders, those with another name now. */
    fun followBoxes(c: sqlite3.Connection, nowCalled: (Set<String>) -> Map<String, String>): Int {
        var n = 0
        for ((parent, signature, discs) in c.execute("SELECT parent, signature, discs FROM u.box_sets").fetchall()) {
            var sig = json.loads(signature as String) as List<List<Any?>>; var positions = json.loads(discs as String) as Dict
            var names = nowCalled(mutableSetOf(parent as String) or sig.map { s -> s[0] as String }.toMutableSet() or positions.keys.map { k -> k.rpartition("\u001f").first }.toMutableSet())
            val box = names.get(parent, parent)
            names = names.filter { (old, new) -> old == parent || new.startsWith("${s(box)}/") }  // a disc elsewhere: a copy, or taken out
            if (names.isEmpty()) {
                continue
            }
            sig = sig.map { s -> (listOf(names.get(s[0] as String, s[0] as String)) + s.cut(1)) }
                .sortedWith(compareBy<List<Any?>> { it[0] as String }.thenBy { long(it[1]) })  // in the order of boxsets.candidates
            positions = positions.entries.associate { (k, p) -> "\u001f".join(listOf(names.get(k.rpartition("\u001f").first, k.rpartition("\u001f").first), k.rpartition("\u001f").third)) to p }.toMutableMap()
            n += c.execute(
                "UPDATE OR IGNORE u.box_sets SET parent = ?, signature = ?, discs = ? WHERE parent = ?",
                names.get(parent, parent), json.dumps(sig), json.dumps(positions, ensureAscii = false), parent,
            ).rowcount
        }
        return n
    }

    /** Data keyed by a track or a folder. Before the albums are grouped; True when they must be grouped again. */
    fun followFiles(): Boolean {
        val tracks: Int
        val regroup: Int
        database.lock().hold {
            val c = database.conn()
            val rows = c.execute("SELECT path, folder FROM tracks").fetchall()
            val folders = rows.map { r -> r[1] as String }.toMutableSet()
            for (each in folders.toMutableList()) {
                var f = each
                while ("/" in f) {
                    f = f.rpartition("/").first
                    folders.add(f)
                }
            }
            tracks = _follow(c, TRACK_COLUMNS, rows.map { r -> r[0] as String }.toMutableSet())
            regroup = followBoxes(c, { names -> respelled(names, folders) }) + _follow(c, listOf(Triple("set_refusals", "place", "")), folders)
            c.commit()
        }
        if (tracks != 0 || regroup != 0) {
            print("  accented names: ${tracks + regroup} entries follow the files' spelling")
        }
        return regroup != 0 || tracktitles.behind().isNotEmpty()
    }

    /** Data keyed by an album. Once the albums are grouped; True when a set the owner made has its discs again, and the
     * albums must be grouped again. */
    fun followAlbums(): Boolean {
        val n: Int
        val sets: Int
        database.lock().hold {
            val c = database.conn()
            val have = c.execute("SELECT key FROM albums UNION SELECT home_key FROM tracks").map { r -> r[0] as String }.toMutableSet()
            n = _follow(c, ALBUM_COLUMNS, have); sets = _follow(c, SET_COLUMNS, have)
            c.commit()
        }
        if (n != 0 || sets != 0) {
            print("  accented names: ${n + sets} album entries follow the files' spelling")
        }
        return sets != 0
    }
}
