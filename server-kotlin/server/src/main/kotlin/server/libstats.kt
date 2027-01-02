package server

import base.*

/**
 * wax-player: library statistics for the Stats page (what the collection holds, as listening stats say what is played)
 * Everything comes from library.db and user.db; nothing touches the music files. */
object libstats {
    val TOP = 12
    val LOSSY = listOf("MP3", "AAC")

    private val FORMATS = mapOf<String?, String>("flac" to "FLAC", "mp3" to "MP3", "wav" to "WAV", "aif" to "AIFF", "aiff" to "AIFF", "aac" to "AAC")

    fun _formatOf(path: String, codec: String?): String {
        val ext = if ("." in path) path.rsplit(".", 1).last().lower() else ""
        return FORMATS[if (ext == "m4a") codec else ext] ?: (
            codec or { "?" }).upper()
    }

    /** Lossy, CD quality (16 bit, 44.1/48 kHz) or hi-res (more bits or a higher rate). */
    fun qualityOf(fmt: String, sampleRate: Int, bits: Int): String {
        if (fmt in LOSSY) {
            return "Lossy"
        }
        if (sampleRate == 0) {
            return "Unknown"
        }
        if (bits != 0 && bits > 16 || sampleRate > 48000) {
            return "Hi-res"
        }
        return "CD quality"
    }

    fun _resolution(sampleRate: Int, bits: Int): String {
        val khz = if (sampleRate != 0) "${f(truediv(sampleRate, 1000), "g")} kHz" else "? kHz"
        return if (bits != 0) "$bits bit / $khz" else khz
    }

    fun <K> _pairs(counter: Counter<K>, n: Int? = null): List<Dict> {
        return counter.mostCommon(n).map { (k, v) -> dictOf("label" to k, "count" to v) }
    }

    fun libraryStats(): Dict {
        val tracks = database.query(
            "SELECT t.path, ${database.TITLE} AS title, t.codec, t.sample_rate, t.bits, t.duration, t.size, ${database.ARTIST} AS artist, t.album_id" +
            " FROM tracks t WHERE t.album_id IS NOT NULL",
        )
        val albums = database.query(
            "SELECT a.id, a.title, a.artist, a.year, a.genre, a.added_at, a.art_hash, a.track_count, a.duration," +
            " EXISTS(SELECT 1 FROM u.likes l WHERE l.profile = wax_profile() AND l.kind = 'album' AND l.key = a.key) AS liked," +
            " EXISTS(SELECT 1 FROM u.album_tags g WHERE g.album_key = a.key) AS tagged," +
            " EXISTS(SELECT 1 FROM u.plays p WHERE p.profile = wax_profile() AND p.album_key = a.key)" +
            " OR EXISTS(SELECT 1 FROM set_discs d CROSS JOIN u.plays p ON p.album_key = d.disc_key" +
            " WHERE p.profile = wax_profile() AND d.album_key = a.key) AS played," +
            " (SELECT status FROM u.album_info i WHERE i.album_key = a.key) AS info" +
            " FROM albums a",
        )

        val formats: MutableMap<String, Dict> = mutableMapOf()
        val quality: Counter<String> = Counter()
        val resolutions: Counter<String> = Counter()
        val albumSize: MutableMap<Long, Long> = mutableMapOf()  // bytes: a Counter holds an Int
        val artists: MutableSet<String> = mutableSetOf()
        var longest: Dict? = null
        val texts: MutableMap<Pair<Int, Int>, String> = mutableMapOf() // Not as Python: the text of each resolution is made once, not for each track
        for (t in tracks) {
            val fmt = _formatOf(t.str("path"), t.strOrNull("codec"))
            val f = formats.getOrPut(fmt) { dictOf("tracks" to 0, "size" to 0, "duration" to 0.0) }
            f["tracks"] = f.int("tracks") + 1
            f["size"] = f.long("size") + t.long("size")
            f["duration"] = f.num("duration") + t.num("duration")
            quality[qualityOf(fmt, t.int("sample_rate"), t.int("bits"))] += 1
            if (fmt !in LOSSY && truthy(t["sample_rate"])) {
                val (rate, bits) = t.int("sample_rate") to t.int("bits")
                resolutions[texts.getOrPut(rate to bits) { _resolution(rate, bits) }] += 1
            }
            albumSize[t.long("album_id")] = (albumSize[t.long("album_id")] ?: 0L) + t.long("size")
            if (truthy(t["artist"])) {
                artists.add(t.str("artist").casefold())
            }
            if (longest == null || t.num("duration") > longest.num("duration")) {
                longest = t
            }
        }

        val decades: Counter<String> = Counter()
        val added: Counter<String> = Counter()
        val genres: Counter<String> = Counter()
        val genreNames: MutableMap<String, String> = mutableMapOf()
        val albumArtists: Counter<String> = Counter()
        for (a in albums) {
            decades[if (truthy(a["year"])) "${a.int("year").floorDiv(10) * 10}s" else "Unknown"] += 1
            if (truthy(a["added_at"])) {
                added[str(_yearOf(a.num("added_at")))] += 1
            }
            for ((low, name) in re.split("[,;/]", a.strOrNull("genre") ?: "").filter { x -> x.strip().isNotEmpty() }.associate { x -> x.strip().casefold() to x.strip() }.toMutableMap()) {
                genres[low] += 1  // "Pop, Rock" counts for both; "electronic" and "Electronic" are one genre
                genreNames.getOrPut(low) { name.cut(0, 1).upper() + name.cut(1) }
            }
            if (truthy(a["artist"]) && database.oneCase(a.strOrNull("artist")) != "various artists") {
                albumArtists[a.str("artist")] += 1
            }
        }

        val byId = albums.associate { a -> a.long("id") to a }.toMutableMap()
        val biggest = albumSize.entries.sortedByDescending { it.value }.take(5)
            .filter { (aid, _) -> aid in byId }
            .map { (aid, size) -> dictOf("id" to aid, "title" to byId[aid]!!["title"], "artist" to byId[aid]!!["artist"], "art_hash" to byId[aid]!!["art_hash"], "size" to size) }
        val longestAlbum = albums.maxByOrNull { a -> a.num("duration") }
        val folders = libraries.status()
        val sizes = _folderSizes(folders)

        return dictOf(
            "totals" to dictOf(
                "albums" to len(albums),
                "tracks" to len(tracks),
                "artists" to len(artists),
                "size" to formats.values.sumOf { f -> f.long("size") },
                "duration" to if (formats.isEmpty()) 0 else formats.values.sumOf { f -> f.num("duration") },
                "folders" to len(folders),
            ),
            "formats" to formats.map { (k, v) -> dictOf("label" to k, *v.pairs) }.sortedBy { f -> -f.int("tracks") },
            "quality" to listOf("Hi-res", "CD quality", "Lossy", "Unknown").filter { k -> quality[k] != 0 }.map { k -> dictOf("label" to k, "count" to quality[k]) },
            "resolutions" to _pairs(resolutions, 8),
            "decades" to _pairs(decades).sortedWith(compareBy<Dict>({ d -> d["label"] == "Unknown" }, { d -> d.str("label") })),
            "added" to _pairs(added).sortedBy { d -> d.str("label") },
            "genres" to genres.mostCommon(TOP).map { (k, v) -> dictOf("label" to genreNames[k]!!, "count" to v) },
            "artists" to _pairs(Counter(database.oneSpelling(albumArtists)), TOP),
            "folders" to folders.map { f -> dictOf("display" to f["display"], "tracks" to f["tracks"], "size" to (sizes[f.str("name")] ?: 0), "available" to f["available"]) },
            "yours" to dictOf(
                "liked_albums" to albums.sumOf { a -> a.int("liked") },
                "liked_tracks" to database.query(
                    "SELECT COUNT(*) AS n FROM u.likes l JOIN tracks t ON t.path = l.key WHERE l.profile = wax_profile() AND l.kind = 'track'",
                )[0]["n"],
                "tagged_albums" to albums.sumOf { a -> a.int("tagged") },
                "never_played" to albums.count { a -> !truthy(a["played"]) },
                "no_cover" to albums.count { a -> !truthy(a["art_hash"]) },
                "info_found" to albums.count { a -> a["info"] == "found" },
                "info_pending" to albums.count { a -> a["info"] == null },
            ),
            "biggest_albums" to biggest,
            "longest_album" to _albumRef(longestAlbum),
            "longest_track" to (if (longest != null) dictOf("title" to longest["title"], "duration" to longest["duration"], "album" to _albumRef(byId[longest.long("album_id")])) else null),
        )
    }

    fun _yearOf(ts: Double): Int {
        return time.localtime(ts).tmYear
    }

    fun _albumRef(a: Dict?): Dict? {
        if (a.isNullOrEmpty()) {
            return null
        }
        return dictOf("id" to a["id"], "title" to a["title"], "artist" to a["artist"], "art_hash" to a["art_hash"], "duration" to a["duration"])
    }

    fun _folderSizes(folders: List<Dict>): Map<String, Long> {
        val out: MutableMap<String, Long> = mutableMapOf()
        for (f in folders) {
            val row: List<Dict>
            if (truthy(f["name"])) {
                val prefix = "@" + f.str("name").replace("_", """\_""").replace("%", """\%""") + "/%"
                row = database.query("""SELECT COALESCE(SUM(size), 0) AS s FROM tracks WHERE path LIKE ? ESCAPE '\'""", prefix)
            } else {
                row = database.query("SELECT COALESCE(SUM(size), 0) AS s FROM tracks WHERE ${libraries.IN_PRIMARY}")
            }
            out[f.str("name")] = row[0].long("s")
        }
        return out
    }
}
