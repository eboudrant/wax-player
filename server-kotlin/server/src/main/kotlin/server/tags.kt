package server

import base.*

/**
 * wax-player: tag reading
 * ffprobe for tags and stream info, then fallbacks for untagged rips: .cue sheet, "NN - Artist - Title" file names,
 * folder name. Findings behind each fallback are in docs/PLAN.md (Phase 0). */
object tags {
    var LONGEST = 10_000  // characters: no name. Python takes minutes for a long run of accents, and nothing else runs meanwhile
    val LARGEST_CUE = 1_000_000  // bytes; a real one has a few thousand

    /** SMB/APFS can return NFD names while cue sheets and tags are NFC: compare in NFC. Never more than LONGEST of it. */
    fun nfc(s: String): String {
        return unicodedata.normalize("NFC", (s or { "" }).cut(0, LONGEST)).cut(0, LONGEST)
    }

    fun _firstInt(value: Any?): Int {
        val m = re.match("""\s*(\d+)""", str(value or { "" }))
        val n = if (m != null) m.group(1)!!.fold(0L) { a, c -> minOf(a * 10 + c.digitToInt(), 1L shl 31) } else 0L  // any length, any script's digits
        return if (n < (1L shl 31)) n.toInt() else 0  // no track number or sample rate: more than the database takes, and one such file stopped the scan
    }

    fun _year(value: Any?): Int {
        val m = re.search("""(1[89]\d\d|20\d\d)""", str(value or { "" }))
        return if (m != null) m.group(1)!!.fold(0) { a, c -> a * 10 + c.digitToInt() } else 0
    }

    /** Normalize ffprobe JSON into track fields (keys are case-insensitive across formats). */
    fun parseProbe(data: Dict): Dict {
        val fmt = data.dictOrNull("format") ?: dictOf()
        val tags = fmt.dictOrNull("tags").orEmpty().entries.associate { (k, v) -> k.lower() to nfc(str(v)).strip() }
        val audio = data.listOrNull<Dict>("streams").orEmpty().firstOrNull { s -> s["codec_type"] == "audio" } ?: dictOf()
        val hasArt = data.listOrNull<Dict>("streams").orEmpty().any { s -> s["codec_type"] == "video" && truthy(s.dictOrNull("disposition")?.get("attached_pic")) }
        val bits = _firstInt(audio["bits_per_raw_sample"]) or { _firstInt(audio["bits_per_sample"]) }
        var duration: Double
        try {
            duration = float(fmt["duration"] or { 0 })
        } catch (e: ValueError) {
            duration = 0.0
        }
        return dictOf(
            "title" to tags.get("title", ""),
            "artist" to tags.get("artist", ""),
            "album" to tags.get("album", ""),
            "album_artist" to (tags["album_artist"] or { tags["albumartist"] or { tags.get("album artist", "") } }),
            "track_no" to _firstInt(tags["track"] or { tags["tracknumber"] }),
            "disc_no" to _firstInt(tags["disc"] or { tags["discnumber"] or { tags["tpa"] } }),   // TPA: of ID3v2.2, which ffprobe leaves as it is
            "year" to _year(tags["date"] or { tags["year"] or { tags["originaldate"] } }),
            "genre" to tags.get("genre", ""),
            "duration" to duration,
            "codec" to audio.get("codec_name", ""),
            "sample_rate" to _firstInt(audio["sample_rate"]),
            "bits" to bits,
            "channels" to _firstInt(audio["channels"]),
            "has_art" to hasArt,
        )
    }

    fun isCue(name: String): Boolean {
        return name.endsWith(".cue") && !name.startsWith("._")  // what macOS writes beside a file on a share is no cue sheet
    }

    /** Album-level and per-file tags from the .cue sheets (EAC style, one FILE per track): each name from the
     * first one that has it (there can be a sheet for each disc). A name left empty is none. `unread` gets the sheets that could not be read. */
    fun readCue(folder: Path, unread: MutableList<String>? = null): Pair<Map<String, String>, Map<String, Map<String, String>>> {
        var album: MutableMap<String, String> = mutableMapOf()
        val perFile: MutableMap<String, MutableMap<String, String>> = mutableMapOf()
        for (cue in folder.glob("*.cue").filter { p -> isCue(p.name) && p.isFile() }.sorted()) {
            val raw: ByteArray
            try {
                if (cue.stat().stSize > LARGEST_CUE) {
                    print("  ${s(cue)} is too large for a cue sheet: left out")
                    continue
                }
                raw = cue.readBytes()
            } catch (e: OSError) {
                if (unread != null) {
                    unread.add(cue.name)
                }
                continue
            }
            var text: String
            try {
                text = raw.decode("utf-8").removePrefix("\ufeff")  // utf-8-sig
            } catch (e: UnicodeError) {
                text = raw.decode("latin-1")
            }
            val about: MutableMap<String, String> = mutableMapOf()  // the album
            val songs: MutableList<Pair<String, MutableMap<String, String>>> = mutableListOf()  // the file each one begins in, its names
            var file = ""; var names = mutableMapOf<String, String>(); var gap = false  // gap: only the pause before this song was there so far
            for (line in text.splitlines().map { nfc(it) }) {
                var m = re.match("""\s*FILE\s+"(.*)"""", line)
                if (m != null) {
                    file = m.group(1)!!
                    if (gap) {  // the pause stands at the end of the file before, and the names of the song with it: it begins here
                        songs[songs.size - 1] = Pair(file, names); gap = false
                    } else {
                        names = mutableMapOf()
                        songs.add(Pair(file, names))
                    }
                } else if (truthy(re.match("""\s*TRACK\s""", line)) && file.isNotEmpty()) {
                    names = mutableMapOf(); gap = false
                    songs.add(Pair(file, names))
                } else if (file.isNotEmpty() && truthy(re.match("""\s*INDEX\s+(\d{1,2})\s""", line).also { m = it })) {
                    gap = m!!.group(1)!!.all { it.digitToInt() == 0 }
                } else if (truthy(re.match("""\s*(TITLE|PERFORMER)\s+"(.*)"""", line).also { m = it })) {
                    val (key, val_) = m!!.groups().map { it!! }
                    if (_placeholder(val_)) {
                        continue
                    }
                    if (file.isEmpty()) {
                        about[if (key == "TITLE") "album" else "album_artist"] = val_
                    } else {
                        names[if (key == "TITLE") "title" else "artist"] = val_
                    }
                } else if (file.isEmpty() && truthy(re.match("""\s*REM DATE\s+(\d{4})""", line).also { m = it })) {
                    about["year"] = m!!.group(1)!!
                }
            }
            val named: MutableMap<String, MutableMap<String, String>> = mutableMapOf()
            val whole: MutableSet<String> = mutableSetOf()  // one file for many songs: it is not called as the last of them
            for ((file, names) in songs) {
                if ("title" in names && "title" in named.get(file, mutableMapOf())) {
                    whole.add(file)
                }
                named.getOrPut(file) { mutableMapOf() }.putAll(names)
            }
            album = LinkedHashMap(about).apply { putAll(album) }
            perFile.putAll(named.filter { (f, t) -> t.isNotEmpty() && f !in whole }.entries.associate { (f, t) -> f to LinkedHashMap(t).apply { putAll(perFile.get(f, mutableMapOf())) } })
        }
        return Pair(album, perFile)
    }

    /** A track read without this cue sheet: one of its names is only what its file and folder are called, and the sheet has another. */
    fun cueKnowsMore(path: Path, t: Dict, cue: Pair<Map<String, String>, Map<String, Map<String, String>>>): Boolean {
        val nothing = dictOf("title" to "", "artist" to "", "album" to "", "album_artist" to "", "track_no" to 0, "year" to 0)
        val without = fillFallbacks(path, nothing, Pair(mapOf(), mapOf())); val having = fillFallbacks(path, nothing, cue)
        return listOf("title", "artist", "album", "album_artist", "year").any { f -> eq(t.getValue(f).let { if (it is String) nfc(it) else it }, without[f]) && !eq(without[f], having[f]) }
    }

    /** EAC writes '....' for names it could not encode. */
    fun _placeholder(s: String): Boolean {
        return s.strip(". ?").isEmpty()
    }

    /** The album's title in the name of its folder: "Bo - Tides" -> "Tides". */
    fun ofFolder(name: String): String {
        return name.split(" - ", 1).last().strip() or { name.strip() }
    }

    /** Fill missing title/artist/album/track from the cue sheet, then the file name, then the folder name. */
    fun fillFallbacks(path: Path, t: Dict, cue: Pair<Map<String, String>, Map<String, Map<String, String>>>): Dict {
        var t = t
        val (albumTags, perFile) = cue
        t = t.toMutableMap()
        val c = perFile.get(nfc(path.name), mapOf())
        val stem = nfc(path.stem)
        if (!truthy(t["title"]) && !c["title"].isNullOrEmpty() && !_placeholder(c.getValue("title"))) {
            t["title"] = c["title"]
        }
        if (!truthy(t["artist"]) && !c["artist"].isNullOrEmpty() && !_placeholder(c.getValue("artist"))) {
            t["artist"] = c["artist"]
        }
        if (!truthy(t["album"])) {
            t["album"] = albumTags.get("album", "")
        }
        if (!truthy(t["album_artist"]) && !albumTags["album_artist"].isNullOrEmpty() && !_placeholder(albumTags.getValue("album_artist"))) {
            t["album_artist"] = albumTags["album_artist"]
        }
        if (!truthy(t["year"])) {
            t["year"] = _year(albumTags["year"])
        }
        // "01 - Artist - Title"
        var m = re.match("""(\d+)\s*[-.]\s*(.+?)\s+-\s+(.+)$""", stem)
        if (m != null) {
            t["track_no"] = t["track_no"] or { _firstInt(m.group(1)) }
            t["artist"] = t["artist"] or { m.group(2)!! }
            t["title"] = t["title"] or { m.group(3)!! }
        } else {
            m = re.match("""(\d+)\s*[-.]?\s+(.+)$""", stem)  // "01 Title" / "01. Title"
            if (m != null) {
                t["track_no"] = t["track_no"] or { _firstInt(m.group(1)) }
                t["title"] = t["title"] or { m.group(2)!! }
            }
        }
        t["title"] = t["title"] or { stem }
        if (!truthy(t["album"])) {
            t["album"] = ofFolder(nfc(path.parent.name))
        }
        if (!truthy(t["artist"])) {
            t["artist"] = t["album_artist"]
        }
        return t
    }
}
