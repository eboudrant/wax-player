package server

import base.*

/**
 * wax-player: removing a duplicate album copy from the UI, through a trash folder.
 *
 * The only place where wax-player changes the music folders: a duplicate copy the owner fixes from the Review list, one
 * by one or several selected at once. Every other part of wax-player only reads the music files. There is no switch to
 * allow it (the owner did not want one): the safeguards are the ones below, and a music folder mounted read-only.
 *
 * - Only a copy listed by the duplicate check (server/duplicates.py), never the copy kept, never the last copy: the
 *   request names the copy kept, and both must be in the same duplicate group.
 * - The owner confirms twice in the page: the files first, then a typed word the server checks again (the album title for
 *   one copy, "REMOVE <count>" for several). Several copies are all checked before anything moves.
 * - Refused through a tunnel or a proxy from outside (server/access.py): only the LAN removes files.
 * - Files are moved, not deleted: into `.wax-trash/<time>/` at the top of their music folder (the same share: a rename,
 *   instant on the NAS; the scan skips dot folders). The album's folder goes as a whole when nothing else is in it but
 *   cover images and rip files (cue, log, m3u, nfo...); a folder that holds anything else keeps it, only the album's
 *   tracks move. Emptying the trash (deleting for good) is a separate action, confirmed twice too.
 * - The owner's data of the removed copy (likes, tags, plays, history, corrections) goes to the copy kept; then the library rescans. */
object trash {
    val TRASH_DIR = ".wax-trash"
    // one removal or emptying at a time: two pages fixing one group both ways must not each see the other copy still there,
    // and emptying the trash must not delete what is being moved into it
    val _lock = threading.Lock()
    val SIDECARS = mutableSetOf(
        ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".tif", ".tiff",
        ".cue", ".log", ".m3u", ".m3u8", ".nfo", ".txt", ".sfv", ".md5", ".ffp", ".accurip", ".pdf", ".url",
    )

    class RemoveError(message: String, status: Int = 400) : Exception(
            message) {
        var status = status
    }

    /** A request from outside the home (server/access.py): never allowed to remove files. */
    fun throughTunnel(headers: email.message.Message): Boolean {
        return access.fromOutside(headers)
    }

    fun _writable(path: Path): Boolean {
        return path.isDir() && os.access(path, os.W_OK)
    }

    fun _trashFiles(root: Path): Pair<Int, Long> {
        val trash = root / TRASH_DIR
        var size = 0L; var files = 0
        if (trash.isDir()) {
            for ((dirpath, _, names) in os.walk(trash)) {
                for (n in names) {
                    try {
                        size += (Path(dirpath) / n).stat().stSize
                        files += 1
                    } catch (e: OSError) {
                        // nothing
                    }
                }
            }
        }
        return Pair(files, size)
    }

    /** For Settings and the Review list: whether the music folders can be written to, what is in the trash. */
    fun status(): Dict {
        val folders = mutableListOf<Dict>()
        for (r in libraries.roots()) {
            val (files, size) = _trashFiles(r.path)
            folders.add(dictOf("display" to r.display, "writable" to _writable(r.path), "trash_files" to files, "trash_size" to size))
        }
        return dictOf(
            "writable" to (folders.isNotEmpty() && folders.all { f -> truthy(f["writable"]) }),
            "folders" to folders,
            "trash_files" to folders.sumOf { f -> f.int("trash_files") },
            "trash_size" to folders.sumOf { f -> f.long("trash_size") },
        )
    }

    val _QUOTES: Map<Char, Char> = "‘’ʼ“”".zip("'''" + "\"\"").toMap()  // a phone types curly ones where a title has straight ones, or the other way round

    /** A title as it is compared with what somebody typed. The page does the same: `_plainTitle` in settings.js. */
    fun _plain(title: String): String {
        return title.strip().map { c -> _QUOTES[c] ?: c }.joinToString("").casefold()
    }

    /** exact: the word typed as shown (DELETE, to delete for good); else the album title, in any case and with quotes of either kind. */
    fun _check(headers: email.message.Message, typed: String?, expected: String, exact: Boolean = false) {
        if (throughTunnel(headers)) {
            throw RemoveError("files can only be removed from the local network", 403)
        }
        val same = if (exact) (typed ?: "").strip() == expected else _plain(typed ?: "") == _plain(expected)
        if (!same || (typed ?: "").strip().isEmpty()) {  // an album without a title is no reason to go on with nothing typed
            throw RemoveError("the confirmation does not match", 400)
        }
    }

    fun _groupOf(albumId: Long, keepId: Long, groups: List<Dict>? = null): Dict {
        for (g in if (groups == null) duplicates.find().list<Dict>("groups") else groups) {
            val ids = g.list<Dict>("albums").map { a -> a.long("id") }.toMutableSet()
            if (albumId in ids && keepId in ids) {
                if (g["level"] == "error" && g["kind"] != "copies") {
                    throw RemoveError("these are not two copies but one album whose tags disagree: fix the tags, nothing is moved", 409)
                }
                return g
            }
        }
        throw RemoveError("these two albums are not duplicates of each other", 409)
    }

    /** Track path of the copy removed -> the same track's in the copy kept: the same title, at the same place when the title
     * is there more than once. A track the kept copy does not have is left out. */
    fun _sameTracks(albumId: Long, keepId: Long): Map<String, String> {
        val rows = database.query("SELECT album_id, path, title, album_disc, track_no FROM tracks WHERE album_id IN (?, ?) ORDER BY path", albumId, keepId)
        val kept: MutableMap<String, MutableList<Dict>> = mutableMapOf()
        for (t in rows) {
            if (t.long("album_id") == keepId) {
                kept.getOrPut(duplicates.titleKey(t.str("title"))) { mutableListOf() }.add(t)
            }
        }
        val out: MutableMap<String, String> = mutableMapOf()
        for (t in rows) {
            val same: List<Dict> = if (t.long("album_id") == albumId) kept[duplicates.titleKey(t.str("title"))] ?: listOf() else listOf()
            val there = same.filter { k -> eq(k["album_disc"], t["album_disc"]) && eq(k["track_no"], t["track_no"]) }
            if (there.isNotEmpty() || len(same) == 1) {
                out[t.str("path")] = (if (there.isNotEmpty()) there else same)[0].str("path")
            }
        }
        return out
    }

    /** What removing `album_id` (keeping `keep_id`) would move: the first confirmation shows it. Raises RemoveError.
     * `groups`: the duplicate check already made (a batch makes it once). */
    fun plan(albumId: Long, keepId: Long, groups: List<Dict>? = null): Dict {
        if (albumId == keepId) {
            throw RemoveError("the copy kept cannot be removed", 400)
        }
        if ((mutableSetOf(albumId, keepId) intersect scanner.arrivingAlbumIds()).isNotEmpty()) {
            throw RemoveError("this album is still being copied: wait until it is complete", 409)
        }
        _groupOf(albumId, keepId, groups)
        val albums = database.query("SELECT id, key, title, artist, folder FROM albums WHERE id = ?", albumId)
        val keeps = database.query("SELECT id, key, title, artist, folder FROM albums WHERE id = ?", keepId)
        if (albums.isEmpty() || keeps.isEmpty()) {
            throw RemoveError("album not found", 404)
        }
        val (album, keep) = Pair(albums[0], keeps[0])
        val keepFiles = database.query("SELECT path FROM tracks WHERE album_id = ?", keepId).associate { t -> t.str("path") to libraries.resolve(t.str("path")) }.toMutableMap()
        if (keepFiles.isEmpty() || !keepFiles.values.all { it != null }) {
            throw RemoveError("the copy kept is not available right now: its files must be there first", 409)
        }
        val tracks = database.query("SELECT path, size FROM tracks WHERE album_id = ? ORDER BY album_disc, track_no, path", albumId)
        val files: MutableList<Path> = mutableListOf()
        for (t in tracks) {
            val f = libraries.resolve(t.str("path"))
            if (f == null) {
                throw RemoveError("a file of this copy is missing: ${s(t["path"])}", 409)
            }
            if (_isLink(t.str("path"), f)) {  // what it leads to is another one's, and that is what would be moved
                throw RemoveError("a file of this copy is a link to another file: ${s(t["path"])}", 409)
            }
            files.add(f)
        }
        if (_leadsTo(keepFiles.mapValues { it.value!! }, files)) {
            throw RemoveError("the copy kept is made of links to these files: they are the only ones", 409)
        }
        if (files.isEmpty()) {
            throw RemoveError("this copy has no files", 409)
        }
        val parts = libraries.split(album.str("folder"))
        if (parts == null) {
            throw RemoveError("its music folder is not configured", 409)
        }
        val (root, rel) = parts
        val base = root.path.resolve()
        val folder = if (rel.isNotEmpty() && rel != ".") (base / rel).resolve() else base
        if (!folder.isRelativeTo(base) || !_writable(folder)) {
            throw RemoveError("the music folder is read-only: mount it writable to remove files (see the install guide)", 409)
        }
        // its folder is its first disc's: the others may be beside it
        val whole = folder != base && files.all { f -> f.isRelativeTo(folder) } && _onlyAlbumFiles(folder, files.toMutableSet())
        var extra: List<Path> = listOf()
        if (whole) {
            extra = folder.rglob("*").filter { p -> p.isFile() && p !in files.toMutableSet() }.sorted()
        }
        return dictOf(
            "album" to dictOf("id" to album["id"], "title" to album["title"], "artist" to album["artist"], "folder" to libraries.display(album.str("folder"))),
            "keep" to dictOf("id" to keep["id"], "title" to keep["title"], "artist" to keep["artist"], "folder" to libraries.display(keep.str("folder"))),
            "whole_folder" to whole,
            "files" to files.map { p -> p.relativeTo(base).asPosix() },
            "extra_files" to extra.map { p -> p.relativeTo(base).asPosix().encode(errors = "replace").decode() },   // shown only: libraries.readable
            "size" to tracks.sumOf { t -> t.long("size") } + extra.sumOf { p -> _size(p) },
            "_root" to base,
            "_folder" to folder,
            "_paths" to files,
            "_tracks" to tracks.map { t -> t.str("path") },   // as _paths
            "_same" to _sameTracks(albumId, keepId),
            "_album_key" to album["key"],
            "_keep_key" to keep["key"],
        )
    }

    /** `file`, where the track at `path` really is, is somewhere else than its path says. */
    fun _isLink(path: String, file: Path): Boolean {
        val (root, rel) = libraries.split(path) ?: throw TypeError("cannot unpack non-iterable NoneType object")
        return file != root.path.resolve() / rel
    }

    /** A file of the copy kept is one of `files`, through a link or as its folder is there twice. Told by the file, as one place may be spelled in
     * several ways. Hard links are files of their own: the other one stays when one goes, unless it has the same name in the same folder. */
    fun _leadsTo(keep: Map<String, Path>, files: List<Path>): Boolean {
        try {
            val going = files.map { f -> _number(f) }.toMutableSet()
            val places = files.map { f -> Pair(_number(f.parent), f.name) }.toMutableSet()
            for ((path, f) in keep) {
                if (f in files || _number(f) in going && (f.stat().stNlink == 1 || _isLink(path, f) || Pair(_number(f.parent), f.name) in places)) {
                    return true
                }
            }
        } catch (e: OSError) {
            throw RemoveError("the files cannot be looked at right now: ${s(e)}", 409)
        }
        return false
    }

    fun _number(p: Path): Pair<Long, Long> {
        val s = p.stat()
        return Pair(s.stDev, s.stIno)
    }

    fun _size(p: Path): Long {
        try {
            return p.stat().stSize
        } catch (e: OSError) {
            return 0L
        }
    }

    /** Nothing in the folder (and below) but this album's tracks and its cover images and rip files. */
    fun _onlyAlbumFiles(folder: Path, albumFiles: Set<Path>): Boolean {
        for ((dirpath, dirnames, names) in os.walk(folder)) {
            if (dirnames.any { d -> d == TRASH_DIR }) {
                return false
            }
            for (n in names) {
                val p = Path(dirpath) / n
                if (p in albumFiles) {
                    continue
                }
                val inSystemDir = p.relativeTo(folder).parts.cut(0, -1).any { part -> part in config.SKIP_DIRS }  // @eaDir/01.flac/SYNOPHOTO_...
                if (libraries.hidden(n) || inSystemDir || p.suffix.lower() in SIDECARS) {
                    continue
                }
                return false
            }
        }
        return true
    }

    fun public(p: Dict): Dict {
        return p.filter { (k, v) -> !k.startsWith("_") }.toMutableMap()
    }

    // how many files were moved when a move failed: what Python keeps on the error (e.moved)
    val _moved = weakref.WeakKeyDictionary<Throwable, Int>()

    /** Move one copy's files into the trash; (files moved, the trash folder as shown). Raises OSError part way. */
    fun _move(p: Dict, stamp: String): Pair<Int, String> {
        val base = p["_root"] as Path
        val destRoot = base / TRASH_DIR / stamp
        var moved = 0
        try {
            if (truthy(p["whole_folder"])) {
                val dest = destRoot / (p["_folder"] as Path).relativeTo(base)
                dest.parent.mkdir(parents = true, existOk = true)
                shutil.move(str(p["_folder"]), str(dest))
                moved = len(p.list<String>("files")) + len(p.list<String>("extra_files"))
            } else {
                for (f in p["_paths"] as List<Path>) {
                    val dest = destRoot / f.relativeTo(base)
                    dest.parent.mkdir(parents = true, existOk = true)
                    shutil.move(str(f), str(dest))
                    moved += 1
                }
            }
        } catch (e: OSError) {
            _moved[e] = moved
            throw e
        } finally {
            // what the owner added to a track that is in the trash now goes to the copy kept. What the album has goes once none of it is left here
            val tracks = p["_tracks"] as List<String>; val same = p["_same"] as Map<String, String>
            val gone = tracks.zip(p["_paths"] as List<Path>).filter { (t, f) -> !truthy(os.path.lexists(f)) && truthy(os.path.lexists(destRoot / f.relativeTo(base))) }.map { (t, f) -> t }
            if (gone.isNotEmpty()) {
                val old = p.str("_album_key"); val new = p.str("_keep_key")
                val stays = if (len(gone) < len(tracks)) mutableSetOf(old) else mutableSetOf<String>()
                database.lock().hold {
                    val c = database.conn()
                    userdata.moveTracks(c, gone.filter { t -> t in same }.associate { t -> t to same.getValue(t) }.toMutableMap())
                    albumedits.follow(c, mapOf(old to mutableSetOf(new)), stays)  // the corrections made by hand; the kept copy's own come first
                    userdata.moveAlbumKeys(c, mapOf(old to mutableSetOf(new)), gone.associate { t -> same.get(t, t) to new }.toMutableMap(), alive = stays, sameAlbum = true)
                    c.commit()
                }
            }
        }
        val root = libraries.roots().firstOrNull { r -> r.path.resolve() == base }
        return Pair(moved, if (root != null) "${root.display.trimEnd('/')}/$TRASH_DIR/$stamp" else str(destRoot))
    }

    /** Move a duplicate copy to the trash (checks again everything the page checked). */
    fun remove(albumId: Long, keepId: Long, typed: String, headers: email.message.Message): Dict {
        var p: Dict = dictOf()
        var moved = 0
        var shown = ""
        _lock.hold {
            p = plan(albumId, keepId)
            _check(headers, typed, p.dict("album").str("title"))
            try {
                val (moved_, shown_) = _move(p, time.strftime("%Y-%m-%d %H%M%S")); moved = moved_; shown = shown_
            } catch (e: OSError) {
                throw RemoveError("moving to the trash stopped after ${_moved[e] ?: 0} file(s): ${s(e)}", 500)
            } finally {
                scanner.requestScan()
            }
        }
        return dictOf(*public(p).pairs, "moved" to moved, "trash" to shown)
    }

    fun batchWord(count: Int): String {
        return "REMOVE $count"
    }

    /** Plans of several copies: every one must pass, a copy appears once, and no copy removed is one kept. */
    fun planMany(items: List<Dict>): List<Dict> {
        if (items.isEmpty()) {
            throw RemoveError("nothing selected", 400)
        }
        if (len(items) > 1000) {
            throw RemoveError("too many at once", 400)
        }
        val pairs = items.map { i -> Pair(nearLong(i.get("album_id", 0)), nearLong(i.get("keep_id", 0))) }
        val removed = pairs.map { (a, _) -> a }
        if (len(removed.toMutableSet()) != len(removed)) {
            throw RemoveError("a copy is selected twice", 400)
        }
        if ((removed.toMutableSet() intersect pairs.map { (_, k) -> k }.toMutableSet()).isNotEmpty()) {
            throw RemoveError("a copy to keep is also selected for removal", 409)
        }
        val groups = duplicates.find().list<Dict>("groups")  // once for the batch (it reads the whole library)
        val plans: MutableList<Dict> = mutableListOf()
        for ((albumId, keepId) in pairs) {
            try {
                plans.add(plan(albumId, keepId, groups))
            } catch (e: RemoveError) {
                throw RemoveError("album $albumId: ${s(e)}", e.status)
            }
        }
        return plans
    }

    fun summary(plans: List<Dict>): Dict {
        return dictOf(
            "items" to plans.map { p -> public(p) },
            "count" to len(plans),
            "files" to plans.sumOf { p -> len(p.list<String>("files")) + len(p.list<String>("extra_files")) },
            "size" to plans.sumOf { p -> p.long("size") },
            "confirm" to batchWord(len(plans)),
        )
    }

    /** Move several duplicate copies to the trash, after checking all of them: one bad item and nothing moves. */
    fun removeMany(items: List<Dict>, typed: String, headers: email.message.Message): Dict {
        val done = mutableListOf<Dict>()
        var shown = ""
        _lock.hold {
            val plans = planMany(items)
            _check(headers, typed, batchWord(len(plans)), exact = true)
            val stamp = time.strftime("%Y-%m-%d %H%M%S")
            
            try {
                for (p in plans) {
                    val (moved_, shown_) = _move(p, stamp); val moved = moved_; shown = shown_
                    done.add(dictOf("id" to p.dict("album")["id"], "title" to p.dict("album")["title"], "moved" to moved))
                }
            } catch (e: OSError) {
                val left = plans.cut(len(done)).map { p -> dictOf("id" to p.dict("album")["id"], "title" to p.dict("album")["title"]) }
                throw RemoveError(
                    "moving to the trash stopped at ${s(left[0]["title"])} (${_moved[e] ?: 0} of its files moved): ${s(e)}." +
                    " Moved: ${len(done)} cop${if (len(done) == 1) "y" else "ies"}; not moved: ${len(left)}.",
                    500,
                )
            } finally {
                scanner.requestScan()
            }
        }
        return dictOf("done" to done, "moved" to done.sumOf { d -> d.int("moved") }, "trash" to shown)
    }

    /** Delete the trash of every music folder for good. */
    fun empty(typed: String, headers: email.message.Message): Dict {
        _check(headers, typed, "DELETE", exact = true)
        var size = 0L; var files = 0
        _lock.hold {  // not while a copy is being moved in
            for (r in libraries.roots()) {
                val trash = r.path / TRASH_DIR
                if (!trash.isDir() || trash.isSymlink()) {
                    continue
                }
                val (n, s) = _trashFiles(r.path)
                shutil.rmtree(trash)
                val (files_, size_) = Pair(files + n, size + s); files = files_; size = size_
            }
        }
        return dictOf("deleted_files" to files, "deleted_size" to size)
    }
}
