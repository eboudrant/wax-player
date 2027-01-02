package server

import base.*

/**
 * wax-player: choose an album cover, one album at a time, on demand
 * Candidates come from the album's own files (folder images, the embedded picture) and from open sources:
 *   - MusicBrainz / Cover Art Archive: the front of every release of the album's release group (CC0 data, free images);
 *   - Apple (iTunes Search API) and Deezer (public search API): no key needed;
 *   - Discogs (server/discogs.py), once the owner gave a token: only in the picker, never for an automatic pick.
 * The owner can also send a picture of their own (upload): only the thumbnails made from it are kept.
 * The browser never talks to those sites: thumbnails go through /api/covers/image, which only fetches from known image
 * hosts. A chosen cover is stored as thumbnails like any other art (data/art/<hash>-<size>.jpg) and remembered in user.db
 * (u.album_covers, keyed by album key), so it survives rescans and wins over the art found in the files. */
object covers {
    val COVERS_SCHEMA = """
CREATE TABLE IF NOT EXISTS u.album_covers (
    album_key TEXT PRIMARY KEY,
    digest    TEXT NOT NULL,              -- art hash of the chosen image; '' = keep the files' art (or none)
    source    TEXT NOT NULL,              -- files / musicbrainz / apple / deezer / discogs / upload
    url       TEXT NOT NULL DEFAULT '',   -- where it was downloaded from
    chosen_at REAL NOT NULL,
    auto      INTEGER NOT NULL DEFAULT 0  -- 1: picked by the automatic pass, not by the owner
);
"""

    val SOURCES = listOf("files", "musicbrainz", "apple", "deezer", "discogs")
    var MAX_IMAGE_BYTES = 15 * 1024 * 1024
    var MAX_PER_SOURCE = 24
    // image hosts the server may fetch from (https only): the sources above and their CDNs
    val IMAGE_HOSTS = listOf("coverartarchive.org", "archive.org", "mzstatic.com", "dzcdn.net", "i.discogs.com")

    // a picture of the owner's: its content type, how such a file starts, and the one ffmpeg format it may be read as
    val UPLOADS: Map<String, Pair<(ByteArray) -> Boolean, String>> = mapOf(
        "image/jpeg" to Pair({ d -> d.cut(0, 3).contentEquals(b("\u00ff\u00d8\u00ff")) }, "jpeg_pipe"),
        "image/png" to Pair({ d -> d.cut(0, 8).contentEquals(b("\u0089PNG\u000d\u000a\u001a\u000a")) }, "png_pipe"),
        "image/webp" to Pair({ d -> d.cut(0, 4).contentEquals(b("RIFF")) && d.cut(8, 12).contentEquals(b("WEBP")) }, "webp_pipe"),
    )
    var MAX_PIXELS = 60_000_000

    /** (content type, ffmpeg format) of a picture, by how it starts and not by what its sender says; ('', '') for anything else.
     * An SVG is a document that can hold scripts: not a picture here. */
    fun pictureType(data: ByteArray): Pair<String, String> {
        for ((ctype, x_) in UPLOADS) {
            val (starts, fmt) = x_
            if (starts(data)) {
                return Pair(ctype, fmt)
            }
        }
        return if (listOf(b("GIF87a"), b("GIF89a")).any { data.cut(0, it.size).contentEquals(it) }) Pair("image/gif", "gif") else Pair("", "")
    }

    class CoverError(words: String = "") : ValueError(words)

    fun allowedImageUrl(url: String): Boolean {
        return fetching.allowed(url, IMAGE_HOSTS)
    }

    /** Download an image from an allowed host: (content type, bytes). Raises CoverError. */
    fun fetchImage(url: String): Pair<String, ByteArray> {
        if (!allowedImageUrl(url)) {
            throw CoverError("not an image source Wax Player knows")
        }
        val req = urllib.request.Request(url, headers = dictOf("User-Agent" to metadata.USER_AGENT))
        val (_, headers, data) = try {
            fetching.ask(req, most = MAX_IMAGE_BYTES.toLong(), hosts = IMAGE_HOSTS)
        } catch (e: fetching.TooLong) {
            throw CoverError("not an image, or too big")
        } catch (e: OSError) {
            throw CoverError("download failed: ${s(e)}")
        }
        val kind = pictureType(data).first
        if (!headers.get("Content-Type", "").startsWith("image/") || kind.isEmpty()) {
            throw CoverError("not an image, or too big")
        }
        return Pair(kind, data)
    }

    // ── candidates ────────────────────────────────────────────

    fun _album(albumId: Long): Dict {
        val rows = database.query("SELECT id, key, title, artist, folder, art_hash FROM albums WHERE id = ?", albumId)
        if (rows.isEmpty()) {
            throw KeyError("album not found")
        }
        return rows[0]
    }

    /** Every image in the album folder, then the first track's embedded picture, as thumbnails we already serve. */
    fun _fromFiles(album: Dict): List<Dict> {
        val libs = libraries.roots()
        val sources = mutableListOf<Pair<Path, String>>()
        val folder = libraries.real(album.str("folder"), libs)
        if (folder != null) {
            var images: List<Path>
            try {
                images = 
                    folder.iterdir().filter { p -> p.suffix.lower() in config.IMAGE_EXTENSIONS && !libraries.hidden(p.name) && libraries.readable(p.name) }.sorted()
            } catch (e: OSError) {
                images = listOf()
            }
            sources += images.cut(0, MAX_PER_SOURCE).map { p -> Pair(p, p.name) }
        }
        val rows = database.query("SELECT path FROM tracks WHERE album_id=? AND has_art=1 ORDER BY album_disc, COALESCE(set_no, track_no) LIMIT 1", album["id"])
        var track: Path? = null
        if (rows.isNotEmpty() && libraries.real(rows[0].str("path"), libs).also { track = it } != null) {
            sources.add(Pair(track!!, "Embedded in the tracks"))
        }
        val out = mutableListOf<Dict>(); val seen = mutableSetOf<Any?>()
        for (r in database.query("SELECT name, title, art_hash FROM set_discs WHERE album_key = ? ORDER BY position", album["key"])) {
            if (truthy(r["art_hash"]) && r["art_hash"] !in seen) {  // a set the owner made: its discs' covers first
                seen.add(r["art_hash"])
                out.add(dictOf("source" to "files", "label" to (r["name"] or { r["title"] }), "detail" to "", "digest" to r["art_hash"], "thumb" to "/art/${s(r["art_hash"])}-300.jpg"))
            }
        }
        for ((path, label) in sources) {
            val digest = art.makeThumbnails(path)
            if (digest.isNotEmpty() && digest !in seen) {
                seen.add(digest)
                out.add(dictOf("source" to "files", "label" to label, "detail" to "", "digest" to digest, "thumb" to "/art/$digest-300.jpg"))
            }
        }
        return out
    }

    fun _musicbrainz(album: Dict, query: String): List<Dict> {
        var mbid = ""
        if (query.isEmpty()) {
            val info = metadata.getInfo(album.str("key")) ?: dictOf()
            mbid = info.strOrNull("mbid") ?: ""
        }
        if (mbid.isEmpty()) {
            val (artist, _, title) = if (" - " in query) query.partition(" - ") else Triple(album.str("artist"), "", query.ifEmpty { album.str("title") })
            val rg = metadata.findReleaseGroup(title, artist, if (query.isEmpty()) album.strOrNull("folder") ?: "" else "")
            mbid = if (!rg.isNullOrEmpty()) rg.str("id") else ""
        }
        if (mbid.isEmpty()) {
            return listOf()
        }
        val params = urllib.parse.urlencode(dictOf("release-group" to mbid, "inc" to "media", "fmt" to "json", "limit" to 100))
        val data = metadata.httpJson("${metadata.MB}/release?$params") as Dict
        val out: MutableList<Dict> = mutableListOf()
        for (rel in if (data.containsKey("releases")) data.list<Dict>("releases") else listOf()) {
            if (!truthy(rel.dict("cover-art-archive", dictOf())["front"])) {
                continue
            }
            val formats = ((if (rel.containsKey("media")) rel.list<Dict>("media") else listOf()).map { m -> m.strOrNull("format") ?: "" }.toMutableSet() - mutableSetOf("")).sorted()
            val detail = listOf(rel.str("date", "").cut(0, 4), rel.strOrNull("country") ?: "", ", ".join(formats)).filter { x -> x.isNotEmpty() }.joinToString(" · ")
            val base = "https://coverartarchive.org/release/${rel.str("id")}"
            out.add(dictOf("source" to "musicbrainz", "label" to rel.get("title", ""), "detail" to detail, "thumb" to "$base/front-250", "url" to "$base/front-1200"))
            if (out.size >= MAX_PER_SOURCE) {
                break
            }
        }
        return out
    }

    fun _apple(album: Dict, query: String): List<Dict> {
        val term = query.ifEmpty { "${s(album["artist"])} ${s(album["title"])}" }
        val params = urllib.parse.urlencode(dictOf("term" to term, "entity" to "album", "limit" to MAX_PER_SOURCE, "media" to "music"))
        val data = metadata.httpJson("https://itunes.apple.com/search?$params") as Dict
        val out: MutableList<Dict> = mutableListOf()
        for (r in if (data.containsKey("results")) data.list<Dict>("results") else listOf()) {
            val art100 = r.str("artworkUrl100", "")
            if ("100x100" !in art100) {
                continue
            }
            val detail = listOf(r.strOrNull("artistName") ?: "", (r.strOrNull("releaseDate") ?: "").cut(0, 4)).filter { x -> x.isNotEmpty() }.joinToString(" · ")
            out.add(
                dictOf(
                    "source" to "apple",
                    "label" to r.get("collectionName", ""),
                    "artist" to r.get("artistName", ""),
                    "detail" to detail,
                    "thumb" to art100.replace("100x100", "300x300"),
                    "url" to art100.replace("100x100", "1200x1200"),
                ),
            )
        }
        return out
    }

    fun _deezer(album: Dict, query: String): List<Dict> {
        var q = query.ifEmpty { "artist:\"${s(album["artist"])}\" album:\"${metadata.cleanTitle(album.str("title"))}\"" }
        var data = metadata.httpJson("https://api.deezer.com/search/album?${urllib.parse.urlencode(dictOf("q" to q, "limit" to MAX_PER_SOURCE))}") as Dict
        if (!truthy(data["data"]) && query.isEmpty()) {  // the strict search finds nothing: try plain words
            q = "${s(album["artist"])} ${metadata.cleanTitle(album.str("title"))}"
            data = metadata.httpJson("https://api.deezer.com/search/album?${urllib.parse.urlencode(dictOf("q" to q, "limit" to MAX_PER_SOURCE))}") as Dict
        }
        val out: MutableList<Dict> = mutableListOf()
        for (r in if (data.containsKey("data")) data.list<Dict>("data") else listOf()) {
            if (!truthy(r["cover_xl"])) {
                continue
            }
            out.add(
                dictOf(
                    "source" to "deezer",
                    "label" to r.get("title", ""),
                    "artist" to (r.dictOrNull("artist") ?: dictOf()).get("name", ""),
                    "detail" to (r.dictOrNull("artist") ?: dictOf()).get("name", ""),
                    "thumb" to (r["cover_medium"] or { r["cover_xl"] }),
                    "url" to r["cover_xl"],
                ),
            )
        }
        return out
    }

    fun _discogs(album: Dict, query: String): List<Dict> {
        return if (discogs.enabled()) discogs.covers(album, query, MAX_PER_SOURCE) else listOf()
    }

    /** Covers one source offers for an album. query replaces the album's artist and title in online searches. */
    fun candidates(albumId: Long, source: String, query: String = ""): List<Dict> {
        var query = query
        val album = _album(albumId)
        query = " ".join(query.split()).cut(0, 200)
        if (source == "files") {
            return _fromFiles(album)
        }
        if (!config.METADATA_ONLINE) {
            return listOf()
        }
        val fn = mapOf<String, (Dict, String) -> List<Dict>>("musicbrainz" to ::_musicbrainz, "apple" to ::_apple, "deezer" to ::_deezer, "discogs" to ::_discogs)[source]
        if (fn == null) {
            throw CoverError("unknown source: $source")
        }
        return fn(album, query)
    }

    // ── choose / reset ────────────────────────────────────────

    fun chosen(albumKey: String): Dict? {
        val rows = database.query("SELECT digest, source, url, chosen_at, auto FROM u.album_covers WHERE album_key = ? AND digest != ''", albumKey)
        return if (rows.isNotEmpty()) rows[0] else null
    }

    /** album key -> (digest, picked automatically) */
    fun chosenDigests(): Map<String, Pair<String, Boolean>> {
        val rows = database.query("SELECT album_key, digest, auto FROM u.album_covers WHERE digest != ''")
        return rows.associate { r -> r.str("album_key") to Pair(r.str("digest"), truthy(r["auto"])) }
    }

    /** The files have art now: an automatic pick gives way to it. */
    fun forgetAuto(albumKey: String) {
        with_(database.lock()) {
            val c = database.conn()
            c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND auto = 1", albumKey)
            c.commit()
        }
    }

    /** Make the thumbnails of an image held in memory; returns its hash, '' when it cannot be read. */
    fun thumbnailsOf(data: ByteArray, fmt: String, most: Int = 0): String {
        val (fd, tmp) = tempfile.mkstemp(suffix = ".img", dir = config.ART_DIR)
        try {
            with_(os.fdopen(fd, "wb")) { f ->
                f.write(data)
            }
            return if (fmt.isNotEmpty()) art.makeThumbnails(Path(tmp), fmt, if (most != 0) most else MAX_PIXELS) else ""
        } finally {
            os.unlink(tmp)
        }
    }

    fun _apply(album: Dict, digest: String, source: String, url: String = "", auto: Boolean = false): String {
        with_(database.lock()) {
            if (!_store(album.str("key"), digest, source, url, auto)) {
                return ""
            }
            val c = database.conn()
            c.execute("UPDATE albums SET art_hash = ? WHERE id = ?", digest, album["id"])
            c.commit()
        }

        (if (auto) scanner::coverChanged else scanner::albumsChanged)()  // what a person chose is told at once, also while a scan goes on
        return digest
    }

    /** Make a picture of the owner's the album's cover. The picture itself is not kept, only JPEG thumbnails made from
     * it, without what a camera writes in a file (the place, the time). */
    fun upload(albumId: Long, ctype: String, data: ByteArray): String {
        val album = _album(albumId)
        return _apply(album, kept(ctype, data), "upload")
    }

    /** A picture that somebody of the house sends, as thumbnails: their hash. */
    fun kept(ctype: String, data: ByteArray): String {
        val (starts, fmt) = UPLOADS[ctype.partition(";").first.strip().lower()] ?: Pair(null, "")
        if (data.size > MAX_IMAGE_BYTES) {
            throw CoverError("the picture is too big: 15 MB at most")
        }
        if (starts == null || !starts(data)) {
            throw CoverError("use a JPEG, PNG or WebP picture")
        }
        val digest = thumbnailsOf(data, fmt)
        if (digest.isEmpty()) {
            throw CoverError("this picture could not be read")
        }
        return digest
    }

    /** The album has another name: the automatic pass looks for a cover again if it had found none. */
    fun forgetNotFound(albumKey: String) {
        with_(database.lock()) {
            val c = database.conn()
            c.execute("DELETE FROM u.album_covers WHERE album_key = ? AND source = 'none'", albumKey)
            c.commit()
        }
    }

    /** Make an image the album's cover: an online one (url) or one of its files (digest of a thumbnail made earlier). */
    fun choose(albumId: Long, url: String = "", digest: String = "", source: String = "", auto: Boolean = false): String {
        var digest = digest
        var source = source
        var url = url
        val album = _album(albumId)
        if (digest.isNotEmpty()) {
            if (art.artPath("$digest-${config.ART_SIZES.max()}.jpg") == null) {
                throw CoverError("unknown image")
            }
            source = "files"
        } else if (url.isNotEmpty()) {
            val where = if (source == "discogs") discogs.coverPage(url) else ""
            if (url.startsWith("discogs:")) {  // a pressing: Discogs gives its full image one at a time
                try {
                    url = discogs.imageOf(url)
                } catch (e: discogs.DiscogsError) {
                    throw CoverError(str(e))
                }
            }
            val (_, data) = fetchImage(url)
            digest = thumbnailsOf(data, pictureType(data).second)
            if (digest.isEmpty()) {
                throw CoverError("could not read the image")
            }
            source = if (source in SOURCES) source else "online"
            url = if (where.isNotEmpty()) "discogs:$where" else url  // kept with the cover: its page is named beside it
        } else {
            throw CoverError("nothing to choose")
        }
        return _apply(album, digest, source, url, auto)
    }

    /** False: the automatic pass (`auto`), and the owner has chosen meanwhile. Theirs stays. */
    fun _store(albumKey: String, digest: String, source: String, url: String = "", auto: Boolean = false): Boolean {
        with_(database.lock()) {
            val c = database.conn()
            if (auto && _ownerChose(albumKey)) {
                return false
            }
            c.execute(
                "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, ?, ?, ?, ?)" +
                " ON CONFLICT(album_key) DO UPDATE SET digest = excluded.digest, source = excluded.source, url = excluded.url," +
                " chosen_at = excluded.chosen_at, auto = excluded.auto",
                albumKey, digest, source, url, time.time(), int(auto),
            )
            c.commit()
        }
        return true
    }

    /** A cover, or the files' own (reset). */
    fun _ownerChose(albumKey: String): Boolean {
        return database.query("SELECT 1 FROM u.album_covers WHERE album_key = ? AND auto = 0", albumKey).isNotEmpty()
    }

    /** The album was matched to another MusicBrainz release: a cover picked automatically from the old one goes, and
     * the automatic pass looks again. A cover the owner chose stays. */
    fun forgetAutoMusicbrainz(albumId: Long) {
        val album = _album(albumId)
        val c = chosen(album.str("key"))
        if (c.isNullOrEmpty() || !truthy(c["auto"]) || c["source"] != "musicbrainz") {
            return
        }

        forgetAuto(album.str("key"))
        with_(database.lock()) {
            database.conn().execute("UPDATE albums SET art_src = '', art_src_mtime = 0 WHERE id = ?", albumId)
            database.conn().commit()
        }
        scanner.refreshAlbumArt(albumId)
        scanner.albumsChanged()
    }

    /** Forget the chosen cover: back to the art found in the files (or none), and no automatic pick later. */
    fun reset(albumId: Long): String {
        val album = _album(albumId)

        _store(album.str("key"), "", "files")  // remembered, so the automatic pass does not pick one again
        with_(database.lock()) {
            val c = database.conn()
            c.execute("UPDATE albums SET art_src = '', art_src_mtime = 0 WHERE id = ?", albumId)
            c.commit()
        }
        val digest = scanner.refreshAlbumArt(albumId)
        scanner.albumsChanged()
        return digest
    }

    // ── automatic pick for albums without a cover ─────────────

    val RETRY_NOT_FOUND_DAYS = 30
    var _autoState: Dict = sharedMap("running" to false, "done" to 0, "total" to 0, "found" to 0)

    fun autoState(): Dict {
        return _autoState.toMutableMap()
    }

    fun _matches(c: Dict, album: Dict): Boolean {
        val title = metadata.cleanTitle(album.str("title"))
        if (metadata._similar(metadata.cleanTitle(c.str("label", "")), title) < 0.8 || !metadata.sameNumbers(c.str("label", ""), album.str("title"))) {
            return false
        }
        val various = album.str("artist").casefold() in listOf("", "various artists", "various", "va")
        return various || metadata._similar(c.str("artist", ""), album.str("artist")) >= 0.6
    }

    /** The first cover of that place that surely belongs to the album; '' also when it does not answer, noted in `failed`. */
    fun _sure(search: (Dict, String) -> List<Dict>, album: Dict, failed: MutableList<Throwable>): String {
        try {
            return search(album, "").firstOrNull { c -> _matches(c, album) }?.str("url") ?: ""
        } catch (e: Throwable) { if (e is BaseException) throw e
            failed.add(e)
            return ""
        }
    }

    /** Covers that surely belong to the album, in the owner's order: Apple, then MusicBrainz, then Deezer. (source, url) */
    fun autoCandidates(album: Dict, failed: MutableList<Throwable>) = sequence {
        var url = _sure(::_apple, album, failed)
        if (url.isNotEmpty()) {
            yield(Pair("apple", url))
        }
        val info = metadata.getInfo(album.str("key")) ?: dictOf()
        if (truthy(info["mbid"])) {  // matched on MusicBrainz by the album info pass: its release group's front cover
            yield(Pair("musicbrainz", "https://coverartarchive.org/release-group/${s(info["mbid"])}/front-1200"))
        }
        url = _sure(::_deezer, album, failed)
        if (url.isNotEmpty()) {
            yield(Pair("deezer", url))
        }
    }

    /** Give the album the first sure cover; returns its source, or '' when none was found. When a place did not answer and no other had one,
     * its error: the album is tried again. */
    fun autoPick(album: Dict): String {
        val failed: MutableList<Throwable> = mutableListOf()
        for ((source, url) in autoCandidates(album, failed)) {
            try {
                return if (choose(album.long("id"), url = url, source = source, auto = true).isNotEmpty()) source else ""
            } catch (e: CoverError) {
                continue  // no front image for that release group, or a broken link: next source
            }
        }
        if (failed.isNotEmpty()) {
            throw failed[0]
        }
        return ""
    }

    val _retry = threading.Event()  // set by a manual re-sync: look again for albums where nothing was found

    /** The next automatic pass also tries albums where nothing was found before (a re-sync asked by the owner). */
    fun requestRetry() {
        _retry.set()
    }

    /** No art in the files, never picked (or nothing found a while ago, or at all with `retry`); newest first.
     * A cover the owner removed ("Use my files" with none there) is never looked for again. An album still being copied
     * waits: its folder image may come after its tracks (the scanner asks for a pass once it is complete). */
    fun albumsWithoutCover(retry: Boolean = false): List<Dict> {
        val since = if (retry) time.time() else time.time() - RETRY_NOT_FOUND_DAYS * 86400
        val arriving = scanner.arrivingAlbumIds()
        val rows = database.query(
            "SELECT a.id, a.key, a.title, a.artist, a.folder, a.art_hash FROM albums a LEFT JOIN u.album_covers c ON c.album_key = a.key" +
            " WHERE a.art_hash = '' AND (c.album_key IS NULL OR (c.source = 'none' AND c.chosen_at <= ?)) ORDER BY a.added_at DESC",
            since,
        )
        return rows.filter { r -> r.long("id") !in arriving }
    }

    /** Give a cover to every album that has none, when one surely matches. Runs after the album info pass. */
    fun runAutoPass(): Int {
        if (!config.METADATA_ONLINE) {
            return 0
        }

        val retry = _retry.isSet()
        _retry.clear()
        val todo = albumsWithoutCover(retry)
        _autoState.putAll(dictOf("running" to true, "done" to 0, "total" to todo.size, "found" to 0))
        try {
            for ((i, album) in todo.withIndex().map { (n, x) -> Pair(n + 1, x) }) {
                if (_ownerChose(album.str("key"))) {  // since the list was made: the pass can take an hour
                    _autoState["done"] = i
                    continue
                }
                try {
                    if (autoPick(album).isNotEmpty()) {
                        _autoState["found"] = _autoState.int("found") + 1
                    } else {
                        _store(album.str("key"), "", "none", auto = true)
                    }
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  cover for ${repr(album["title"])}: ${s(e)}")
                }
                _autoState["done"] = i
                time.sleep(1.0)  // be gentle with Apple and Deezer
            }
        } finally {
            _autoState["running"] = false
        }
        return todo.size
    }
}
