package server

import base.*
import server.scanner._artistKey

/**
 * wax-player: the owner's corrections of an album (title, artist, year, genres)
 *
 * Three layers: what the owner wrote, the files' tags, and what MusicBrainz says, which is only offered. Music files are never
 * written. A correction is a row in user.db (u.album_edits), keyed by album key, so it survives scans and goes with a backup.
 *
 * The album key is the folder and the title in the files' tags. It never comes from a correction, so nothing moves when an
 * album is corrected or the correction is undone: likes, tags, plays, listens, loudness and sets stay where they are.
 * rebuild_albums groups the tracks by their tags as before, then lays the corrections over the result:
 * - `albums` (and `set_discs`, for an album inside a set) say the corrected values; albums.file_values keeps the files' own;
 * - tracks.edit_* hold what a track shows instead of its tags (NULL: its tags). The tag columns are never changed: the code
 *   that groups albums reads those. What is shown is read through database.ARTIST, YEAR and GENRE.
 * - a track whose artist is the album's follows the album's new artist; guests and the artists of a compilation do not.
 * A set the owner made has its title, artist and year in u.album_sets: only its genres are kept here. */
object albumedits {
    val EDITS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_edits (
    album_key TEXT NOT NULL,
    field     TEXT NOT NULL,               -- title, artist, year, genre
    value     TEXT NOT NULL,               -- '' for no genre, '0' for no year
    edited_at REAL NOT NULL,
    PRIMARY KEY (album_key, field)
);
"""

    val FIELDS = listOf("title", "artist", "year", "genre")
    val TRACK_COLUMNS = listOf("edit_album", "edit_album_artist", "edit_artist", "edit_year", "edit_genre")
    val MAX_TEXT = 300
    val ONLINE_GENRES = 3  // MusicBrainz lists many, the most used first
    val _VARIOUS = listOf("various artists", "various", "va")

    val _editLock = threading.Lock()  // one change at a time

    /** Shown to the owner as is. */
    class EditError(words: String = "") : ValueError(words)

    // ── used by the scanner, on its connection and inside its lock ──

    /** album key -> {field: value} */
    fun load(c: sqlite3.Connection): Map<String, Dict> {
        val out: MutableMap<String, Dict> = mutableMapOf()
        for (r in c.execute("SELECT album_key, field, value FROM u.album_edits")) {
            val key = r.str("album_key"); val field = r.str("field"); val value = r.str("value")
            if (field in FIELDS) {
                out.getOrPut(key) { dictOf() }[field] = if (field == "year") (if (value.isdigit()) nearInt(value) else 0) else value
            }
        }
        return out
    }

    /** Albums whose key changed (retagged, joined or split by a rule of the scanner): their corrections follow, before the
     * albums are written. `moves` and `alive` as in userdata.move_album_keys. The parts of a split album have titles of
     * their own: the title stays behind. */
    fun follow(c: sqlite3.Connection, moves: Map<String, Set<String>>, alive: Set<String>) {
        for ((old, news) in moves) {
            if (old in alive) {
                continue
            }
            for (new in news) {
                c.execute(
                    "INSERT OR IGNORE INTO u.album_edits (album_key, field, value, edited_at)" +
                    " SELECT ?, field, value, edited_at FROM u.album_edits WHERE album_key = ? AND (field != 'title' OR ?)",
                    new, old, len(news) == 1,
                )
            }
            c.execute("DELETE FROM u.album_edits WHERE album_key = ?", old)
        }
    }

    fun _sameArtist(name: String): String {
        return scanner._artistKey(spelling.same(name))
    }

    /** Write an album's corrections on its tracks (edit_*). `files`: the album's values from the tags. */
    fun lay(tracks: List<Dict>, files: Dict, mine: Dict) {
        val artist = mine.strOrNull("artist"); val old = _sameArtist(files.str("artist"))
        val toTracks = artist != null && artist.casefold() !in _VARIOUS  // "Various Artists" is no track's artist
        for (t in tracks) {
            t["edit_album"] = mine["title"]; t["edit_album_artist"] = artist
            t["edit_year"] = mine["year"]; t["edit_genre"] = mine["genre"]
            t["edit_artist"] = if (toTracks && truthy(t["artist"]) && _sameArtist(t.str("artist")) == old) artist else null
        }
    }

    fun fileValues(values: Dict): String {
        return json.dumps(FIELDS.associateWith { f -> values.getValue(f) }.toMutableMap(), ensureAscii = false)
    }

    // ── reading ───────────────────────────────────────────────

    fun _row(albumId: Long): Dict {
        val rows = database.query("SELECT id, key, title, artist, year, genre, file_values FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty()) {
            throw KeyError("album not found")
        }
        return rows[0]
    }

    /** The album's values from the tags: the row's own when nothing is corrected. */
    fun _files(album: Dict): Dict {
        return dictOf(*FIELDS.associateWith { f -> album.getValue(f) }.toMutableMap().pairs, *(json.loads((album["file_values"] or { "{}" }) as String) as Dict).pairs)
    }

    /** What MusicBrainz says of the album, for the fields it knows. */
    fun _online(info: Dict?): Dict {
        if (info.isNullOrEmpty() || info["status"] != "found") {
            return dictOf()
        }
        val genres = (info.listOrNull<String>("genres") ?: listOf()).cut(0, ONLINE_GENRES).map { g -> g.cut(0, 1).uppercase() + g.cut(1) }
        val year = info.str("first_release_date", "").cut(0, 4)
        val found = dictOf("title" to info.get("title", ""), "artist" to info.get("artist", ""), "year" to (if (year.isdigit()) int(year) else 0), "genre" to ", ".join(genres))
        return found.filter { (f, v) -> truthy(v) }.toMutableMap()
    }

    /** What the edit form shows: for each field its value, the files' and MusicBrainz's. `names`: ask MusicBrainz for the
     * title and artist of an album looked up before they were kept (one request). */
    fun details(albumId: Long, names: Boolean = false): Dict {
        val album = _row(albumId)
        var info = metadata.getInfo(album.str("key"))
        var missing = truthy(config.METADATA_ONLINE) && !info.isNullOrEmpty() && truthy(info!!["mbid"]) && "title" !in info!!
        if (missing && names) {
            info = metadata.addNames(album.str("key"), info!!); missing = false
        }
        val files = _files(album); val online = _online(info)
        val edited = loadOne(album.str("key"))
        return dictOf(
            "id" to albumId,
            "set" to albumsets.setIdOf(album.str("key")).isNotEmpty(),
            "fields" to FIELDS.associateWith { f -> dictOf("value" to album[f], "files" to files[f], "online" to online[f], "edited" to (f in edited && !eq(album[f], files[f]))) }.toMutableMap(),
            "names_missing" to missing,
        )
    }

    fun loadOne(key: String): Set<String> {
        return database.query("SELECT field FROM u.album_edits WHERE album_key = ?", key).map { r -> r.str("field") }.toMutableSet()
    }

    // ── correcting ────────────────────────────────────────────

    fun cleanText(value: Any?): String {
        var value = value
        if (value !is String) {
            throw EditError("the title, the artist and the genres are text")
        }
        value = " ".join(re.sub("""[\x00-\x1f\x7f]""", " ", value as String).split())
        if (len(value) > MAX_TEXT) {
            throw EditError("at most $MAX_TEXT characters")
        }
        return value
    }

    /** "Folk,, chamber pop , folk" -> "Folk, chamber pop". */
    fun cleanGenres(value: Any?): String {
        val seen: MutableMap<String, String> = mutableMapOf()
        for (g in re.split("[,;]", cleanText(value))) {
            if (g.strip().isNotEmpty()) {
                seen.getOrPut(g.strip().casefold()) { g.strip() }
            }
        }
        return ", ".join(seen.values)
    }

    fun cleanYear(value: Any?): Int {
        val text = str(value).strip()
        if (text in listOf("", "0")) {
            return 0
        }
        if (!truthy(re.fullmatch("[0-9]{4}", text)) || int(text) < 1000) {
            throw EditError("the year must have four digits")
        }
        return int(text)
    }

    /** Keep one correction, or forget it when it says what the files say. On the caller's connection, not committed. */
    fun put(c: sqlite3.Connection, key: String, field: String, value: Any?, filesValue: Any?) {
        if (eq(value, filesValue)) {
            c.execute("DELETE FROM u.album_edits WHERE album_key = ? AND field = ?", key, field)
        } else {
            c.execute(
                "INSERT INTO u.album_edits (album_key, field, value, edited_at) VALUES (?, ?, ?, ?)" +
                " ON CONFLICT(album_key, field) DO UPDATE SET value = excluded.value, edited_at = excluded.edited_at",
                key, field, str(value), time.time(),
            )
        }
    }

    /** Correct an album. `changes`: field -> its new value, None for the files' own. Returns whether the album is looked
     * up online again (its title or artist is another one). */
    fun save(albumId: Long, changes: Dict): Boolean {
        _editLock.hold {
            val album = _row(albumId)
            val files = _files(album)
            val isSet = albumsets.setIdOf(album.str("key")).isNotEmpty()
            val new: Dict = dictOf()
            var value: Any? = null
            for (field in FIELDS) {
                if (field !in changes) {
                    continue
                }
                if (isSet && field != "genre") {
                    throw EditError("the title, the artist and the year of a set are changed with Edit set")
                }
                value = changes[field]
                if (value == null) {
                    new[field] = files[field]
                    continue
                }
                new[field] = if (field == "year") cleanYear(value) else if (field == "genre") cleanGenres(value) else cleanText(value)
                if (field in listOf("title", "artist") && !truthy(new[field]) && truthy(files[field])) {
                    throw EditError("give the album ${if (field == "title") "a title" else "an artist"}")
                }
            }
            if (new.isEmpty()) {
                throw EditError("nothing to change")
            }
            database.lock().hold {
                val c = database.conn()
                try {
                    for ((field, value) in new) {
                        put(c, album.str("key"), field, value, files[field])
                    }
                    c.commit()
                } catch (e: Throwable) { if (e is BaseException) throw e
                    c.rollback()
                    throw e
                }
            }
            albumsets.forget()  // likely sets show the albums' names
            scanner.rebuildAlbums(only = if (isSet) albumsets.discsIn(album.str("key")) else mutableSetOf(album.str("key")))
            albumsets.forget()
            database.rebuildSearchIndex()
            player.namesChanged()
            val renamed = listOf("title", "artist").filter { f -> f in new }.any { f -> metadata._norm(str(new[f])) != metadata._norm(str(album[f])) }
            if (!renamed || !truthy(config.METADATA_ONLINE)) {
                return false
            }
            covers.forgetNotFound(album.str("key"))  // no cover was found under the old name: worth another look
            metadata.lookAgain(albumId)
            return true
        }
    }
}
