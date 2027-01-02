package server

import base.*

/**
 * wax-player: duplicate albums, for the owner to clean up by hand.
 *
 * Two levels:
 * - error: two albums in the same folder with the same title (whatever the artist): the folder's tags disagree, or it holds
 *   two copies of the album;
 * - warning: the same album (title and main artist) in different folders: a second copy, another edition, MP3 next to FLAC.
 *
 * Each group suggests the copy to keep (lossless, then bit depth, then sample rate, then the most tracks, then cover art,
 * then the shortest folder path). Nothing here touches a file: the owner cleans up on disk, or asks server/trash.py to move a
 * copy to the trash. The next scan clears the warning. Albums only, not single tracks. */
object duplicates {
    val _YEAR_SUFFIX = re.compile("""\s*[(\[]\s*(?:19|20)\d\d\s*[)\]]\s*$""")
    val _NOT_WORD = re.compile("""[\W_]+""")
    val _ARTIST_SPLIT = re.compile("""\s*(?:;|/|\bfeat\b\.?|\bft\.|\bfeaturing\b)\s*""")
    val _PLACEHOLDER_TITLES = mutableSetOf("", "unknowntitle", "unknownalbum", "untitled")

    /** 'Viva Tu (2024)' and 'viva tu', 'Compilation: Royalties' and 'Compilation- Royalties': the same title. */
    fun titleKey(title: String): String {
        var s = title.casefold().replace("&", " and ")
        if ('(' in s || '[' in s) { // Not as Python: asked only where there can be one, as it is tried at each letter
            s = _YEAR_SUFFIX.sub("", s)
        }
        return _NOT_WORD.sub("", s)
    }

    /** The main artist: the first name of a multi-value tag, without 'The' ('Anouar Brahem;Dave Holland' -> 'anouarbrahem'). */
    fun artistKey(artist: String): String {
        var first = artist.casefold().strip()
        if (';' in first || '/' in first || "feat" in first || "ft." in first) { // Not as Python: the same
            first = _ARTIST_SPLIT.split(first)[0].strip()
        }
        first = re.sub("""^the\s+""", "", first)
        return _NOT_WORD.sub("", first.replace("&", " and "))
    }

    fun _albums(): List<Dict> {
        return database.query(
            "SELECT a.id, a.title, a.artist, a.year, a.folder, a.format, a.track_count, a.duration, a.art_hash," +
            " (SELECT group_concat(size) FROM (SELECT size FROM tracks t WHERE t.album_id = a.id ORDER BY size)) AS sizes," +
            " (SELECT MAX(codec IN ('mp3', 'aac')) FROM tracks t WHERE t.album_id = a.id) AS lossy," +
            " (SELECT MIN(bits) FROM tracks t WHERE t.album_id = a.id) AS bits," +
            " (SELECT MIN(sample_rate) FROM tracks t WHERE t.album_id = a.id) AS sample_rate" +
            " FROM albums a WHERE a.track_count > 0 AND substr(a.key, 1, 4) != 'set' || char(31)",  // a set the owner made is not a copy
        )
    }

    /** Smaller is better: the copy to keep comes first. */
    data class Rank(val lossy: Int, val bits: Int, val sampleRate: Int, val tracks: Int, val noArt: Int, val length: Int, val folder: String) : Comparable<Rank> {
        override fun compareTo(other: Rank): Int = compareValuesBy(this, other, { it.lossy }, { it.bits }, { it.sampleRate }, { it.tracks }, { it.noArt }, { it.length }, { it.folder })
    }

    fun _rank(a: Dict): Rank {
        return Rank(
            if (truthy(a["lossy"])) 1 else 0,
            -(a.intOrNull("bits") ?: 0),
            -(a.intOrNull("sample_rate") ?: 0),
            -a.int("track_count"),
            if (truthy(a["art_hash"])) 0 else 1,
            len(a.str("folder")),
            a.str("folder"),
        )
    }

    fun _group(level: String, albums: List<Dict>): Dict {
        var albums = albums
        albums = albums.sortedBy { _rank(it) }
        val sameFiles = len(albums.map { a -> a["sizes"] }.toMutableSet()) == 1
        val keep = albums[0]
        return dictOf(
            "level" to level,
            "title" to keep["title"],
            "artist" to keep["artist"],
            "same_files" to sameFiles,
            "albums" to
                albums.map { a -> dictOf("id" to a["id"], "title" to a["title"], "artist" to a["artist"], "year" to a["year"], "format" to a["format"], "track_count" to a["track_count"], "duration" to a["duration"], "art_hash" to a["art_hash"], "folder" to database.displayPath(a.str("folder")), "keep" to (a === keep)) },
        )
    }

    // ── what an error is: two copies, the discs of one set, or one album whose tags disagree ──

    val _FIELDS = listOf(listOf("album", "Album"), listOf("album_artist", "Album artist"), listOf("artist", "Artist"), listOf("year", "Year"))

    /** [1, 2, 3, 5, 7, 8] -> '1-3, 5, 7-8'. */
    fun _ranges(numbers: List<Int>): String {
        val out: MutableList<String> = mutableListOf()
        for (n in numbers.toMutableSet().sorted()) {
            if (out.isNotEmpty() && "-" !in out.last().split(", ").last() && int(out.last()) == n - 1) {
                out[out.lastIndex] = "${out.last()}-$n"
            } else if (out.isNotEmpty() && "-" in out.last() && int(out.last().rsplit("-", 1)[1]) == n - 1) {
                out[out.lastIndex] = "${out.last().rsplit("-", 1)[0]}-$n"
            } else {
                out.add(str(n))
            }
        }
        return out.joinToString(", ")
    }

    /** The value every track has ("" for a missing tag), or None when they differ. */
    fun _summary(values: List<Any?>): String? {
        val distinct = values.map { v -> if (v == null) "" else str(v) }.toMutableSet()
        return if (len(distinct) == 1) distinct.first() else null
    }

    /** Why albums of one folder share a title: kind (copies, discs, split) and the tags that differ between them.
     * "discs" (the discs of one set in their own subfolders or with their own disc tags, other tracks) is not a duplicate:
     * find() leaves it out. */
    fun explain(albums: List<Dict>): Dict {
        val ids = albums.map { a -> a.long("id") }
        val rows = database.query(
            "SELECT album_id, path, folder, title, album, album_artist, artist, year, disc_no, track_no FROM tracks" +
            " WHERE album_id IN (${List(len(ids)) { "?" }.joinToString(",")}) ORDER BY disc_no, track_no, path",
            *ids.toTypedArray(),
        )
        val per = ids.associateWith { i -> rows.filter { r -> r.long("album_id") == i } }
        val titles = ids.associateWith { i -> per.getValue(i).filter { r -> titleKey(r.str("title")).isNotEmpty() }.map { r -> titleKey(r.str("title")) }.toMutableSet() }
        val smaller = ids.minBy { i -> len(per.getValue(i)) }
        val others = ids.filter { i -> i != smaller }
        val shared = titles.getValue(smaller).count { t -> others.any { o -> t in titles.getValue(o) } }  // the same songs (file sizes can match by chance)
        val kind: String
        if (per.getValue(smaller).isNotEmpty() && shared * 2 >= len(per.getValue(smaller))) {
            kind = "copies"
        } else {
            val subfolders = ids.associateWith { i -> per.getValue(i).map { r -> r["folder"] }.toMutableSet() }
            val tagDiscs = ids.associateWith { i -> per.getValue(i).map { r -> scanner.stripDisc(r.str("album")).second }.toMutableSet() }
            val discNos = ids.associateWith { i -> per.getValue(i).map { r -> r.intOrNull("disc_no") }.toMutableSet() }
            val apart = { d: Map<Long, Set<Any?>> -> ids.all { a -> ids.filter { b -> a < b }.all { b -> (d.getValue(a) intersect d.getValue(b)).isEmpty() } } }
            if (apart(subfolders) || ids.all { i -> 0 !in tagDiscs.getValue(i) } && apart(tagDiscs) || ids.all { i -> 0 !in discNos.getValue(i) } && apart(discNos)) {
                kind = "discs"
            } else {
                kind = "split"
            }
        }
        val differences = mutableListOf<Dict>()
        for ((field, label) in _FIELDS) {
            val values = ids.associateWith { i -> _summary(per.getValue(i).map { r -> r[field] }) }
            if (null in values.values || len(values.values.toMutableSet()) < 2) {
                continue  // the same everywhere, or varying inside an album (a compilation's artists): not the discrepancy
            }
            differences.add(dictOf("field" to field, "label" to label, "values" to ids.map { i -> dictOf("album_id" to i, "value" to values.getValue(i)) }))
        }
        return dictOf(
            "kind" to kind,
            "differences" to differences,
            "tracks" to
                ids.associate { i ->
                    str(i) to dictOf(
                        "count" to len(per.getValue(i)),
                        "numbers" to _ranges(per.getValue(i).filter { r -> truthy(r["track_no"]) }.map { r -> r.int("track_no") }),
                        "files" to per.getValue(i).map { r -> r.str("path").substringAfterLast("/") }.cut(0, 6),
                        "subfolders" to (per.getValue(i).map { r -> r.str("folder").substringAfterLast("/") }.toMutableSet() - albums.map { a -> a.str("folder").substringAfterLast("/") }.toMutableSet()).sorted(),
                    )
                }.toMutableMap(),
        )
    }

    fun _yearSaid(title: String): String {
        val m = _YEAR_SUFFIX.search(title)
        return if (m != null) m.group()!!.strip(" ()[]") else ""
    }

    /** Each group, parted where the titles say different years, "Name (1994)" and "Name (2001)", and less than half of the smaller album's songs are
     * the same: two albums, not two copies. Without two years nothing is told by the songs, whose titles differ between copies too (no tags, a remaster). */
    fun _sameSongs(groups: List<List<Dict>>): List<List<Dict>> {
        val ids = groups.filter { g -> len(g.map { a -> _yearSaid(a.str("title")) }.toMutableSet() - mutableSetOf("")) > 1 }.flatMap { g -> g.map { a -> a.long("id") } }
        val songs: MutableMap<Long, MutableSet<String>> = mutableMapOf()
        for (n in 0 until len(ids) step 500) {
            val some = ids.cut(n, n + 500)
            for (r in database.query("SELECT album_id, title FROM tracks WHERE album_id IN (${List(len(some)) { "?" }.joinToString(",")})", *some.toTypedArray())) {
                songs.getOrPut(r.long("album_id")) { mutableSetOf() }.add(titleKey(r.str("title")))
            }
        }

        fun shared(a: Dict, b: Dict): Double {
            val x = songs[a.long("id")] ?: setOf<String>(); val y = songs[b.long("id")] ?: setOf<String>()
            return truediv(len(x intersect y), maxOf(1, minOf(len(x), len(y))))
        }

        fun apart(a: Dict, b: Dict): Boolean {
            val x = _yearSaid(a.str("title")); val y = _yearSaid(b.str("title"))
            return x.isNotEmpty() && y.isNotEmpty() && x != y && shared(a, b) < 0.5
        }

        val out: MutableList<MutableList<Dict>> = mutableListOf()
        for (g in groups) {
            val parts: MutableList<MutableList<Dict>> = mutableListOf()
            // those that say a year first: one without goes to the one it has the most songs in common with
            for (a in g.sortedWith(compareBy<Dict>({ a -> _yearSaid(a.str("title")).isEmpty() }, { a -> _rank(a) }))) {
                val fits = parts.filter { p -> !apart(p[0], a) }
                if (fits.isNotEmpty()) {
                    fits.maxBy { p -> shared(p[0], a) }.add(a)
                } else {
                    parts.add(mutableListOf(a))
                }
            }
            out += parts
        }
        return out
    }

    /** Errors first, then warnings, each sorted by artist and title. An album still being copied is not looked at yet. */
    fun find(): Dict {
        val arriving = scanner.arrivingAlbumIds()
        val albums = _albums().filter { a -> titleKey(a.str("title")) !in _PLACEHOLDER_TITLES && a.long("id") !in arriving }
        val byFolder: MutableMap<Pair<String, String>, MutableList<Dict>> = mutableMapOf()
        val byAlbum: MutableMap<Pair<String, String>, MutableList<Dict>> = mutableMapOf()
        for (a in albums) {
            byFolder.getOrPut(Pair(a.str("folder"), titleKey(a.str("title")))) { mutableListOf() }.add(a)
            byAlbum.getOrPut(Pair(artistKey(a.str("artist")), titleKey(a.str("title")))) { mutableListOf() }.add(a)
        }
        val explained = byFolder.values.filter { g -> len(g) > 1 }.map { g -> dictOf(*_group("error", g).pairs, *explain(g).pairs) }
        val found = explained.filter { g -> g["kind"] != "discs" }  // CD1/ and CD2/ with other tracks: one set, not a duplicate
        val apart = { g: List<Dict> -> len(g.map { a -> a["folder"] }.toMutableSet()) > 1 }
        val second = _sameSongs(byAlbum.values.filter { g -> apart(g) }).filter { g -> apart(g) }.map { g -> _group("warning", g) }
        val order = compareBy<Dict>({ g -> g.str("artist").casefold() }, { g -> g.str("title").casefold() })
        val errors = found.sortedWith(order)
        val warnings = second.sortedWith(order)
        return dictOf("errors" to len(errors), "warnings" to len(warnings), "groups" to errors + warnings)
    }
}
