package server

import base.*

/**
 * wax-player: music folders (several can be scanned)
 * Tracks are stored with a virtual path. The primary folder keeps plain relative paths ("Artist - Album/01.flac"), as
 * before there were several folders, so tags, likes, plays and album info keyed by path stay attached. Every other folder
 * gets a short name and its paths are prefixed with it ("@bandcamp/Artist - Album/01.flac"), so folders never collide.
 * A name of the primary folder that starts with "@" itself ("@home/01.flac") is written "@/@home/01.flac": no other folder has an empty name.
 * The list lives in data/settings.json; without it, MUSIC_DIR is the only (primary) folder. */
object libraries {
    data class Root(
        val name: String,  // "" for the primary folder
        val path: Path,
        val display: String,  // how the folder is shown (MUSIC_DIR_DISPLAY for the primary folder in Docker)
    ) {
        val prefix: String get() {
            return if (name.isNotEmpty()) "@$name/" else ""
        }

        /** The virtual path of a file or folder in this folder. */
        fun virtual(rel: String): String {
            return if (name.isEmpty() && rel.startsWith("@")) "@/$rel" else prefix + rel
        }

        fun toJson(): Dict {
            return dictOf("name" to name, "path" to str(path), "display" to display, "primary" to name.isEmpty(), "available" to path.isDir())
        }
    }

    fun _primaryDisplay(path: Path): String {
        return if (path == config.MUSIC_DIR) config.MUSIC_DIR_DISPLAY else str(path)
    }

    fun roots(): List<Root> {
        val saved = renderers.loadSettings()
        if (!truthy(saved["music_dirs"])) {
            return listOf(Root("", config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY))
        }
        val out: MutableList<Root> = mutableListOf()
        for (r in saved.list<Dict>("music_dirs")) {
            val path = Path(r.str("path"))
            out.add(Root(r.strOrNull("name") ?: "", path, if (!truthy(r["name"])) _primaryDisplay(path) else str(path)))
        }
        return out
    }

    /** A file or folder that a system or a program keeps out of sight (.DS_Store, ._track.flac, .wax-trash). A name is not
     * hidden for its first dot alone: "...And More", ".38 Something". */
    fun hidden(name: String): Boolean {
        return name.startsWith(".") && re.match("""\.[.\d]""", name) == null
    }

    /** A file name that is text. On Linux it can be any bytes (Latin-1, from an old system): Python gives those back as
     * halves of characters, which neither the database nor JSON takes. */
    fun readable(name: String): Boolean {
        try {
            name.encode()
        } catch (e: UnicodeError) {
            return false
        }
        return true
    }

    /** One primary folder (tests, explicit scans). */
    fun single(path: Path): List<Root> {
        return listOf(Root("", path, if (path != config.MUSIC_DIR) str(path) else config.MUSIC_DIR_DISPLAY))
    }

    val IN_PRIMARY = "(path NOT LIKE '@%' OR path LIKE '@/%')"  // SQL: tracks of the primary folder

    fun inPrimary(virtual: String): Boolean {
        return !virtual.startsWith("@") || virtual.startsWith("@/")
    }

    /** Virtual path -> (folder, path relative to it). */
    fun split(virtual: String, libs: List<Root>? = null): Pair<Root, String>? {
        var libs = libs
        libs = if (libs != null) libs else roots()
        if (virtual.startsWith("@")) {
            val (name, _, rel) = virtual.cut(1).partition("/")
            val root = libs.firstOrNull { r -> r.name == name }
            return if (root != null) Pair(root, rel) else null
        }
        val root = libs.firstOrNull { r -> r.name.isEmpty() }
        return if (root != null) Pair(root, virtual) else null
    }

    fun real(virtual: String, libs: List<Root>? = null): Path? {
        val parts = split(virtual, libs)
        if (parts == null) {
            return null
        }
        val (root, rel) = parts
        return if (rel.isNotEmpty() && rel != ".") root.path / rel else root.path
    }

    /** Real file for a virtual path, only if it exists inside its folder (safe for serving over HTTP). */
    fun resolve(virtual: String): Path? {
        val parts = split(virtual)
        if (parts == null) {
            return null
        }
        val (root, rel) = parts
        var base: Path
        var p: Path
        try {
            base = root.path.resolve()
            p = (base / rel).resolve()
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return null
        }
        return if (p.isFile() && p.isRelativeTo(base)) p else null
    }

    fun virtualOf(path: Path, libs: List<Root>): String? {
        for (r in libs) {
            var rel: String
            try {
                rel = path.relativeTo(r.path).asPosix()
            } catch (e: ValueError) {
                continue
            }
            return if (rel != ".") r.virtual(rel) else r.prefix.rstrip("/")
        }
        return null
    }

    fun display(virtualFolder: String): String {
        val parts = split(virtualFolder)
        if (parts == null) {
            return virtualFolder
        }
        val (root, rel) = parts
        val base = root.display.rstrip("/")
        return if (rel.isNotEmpty() && rel != ".") "$base/$rel" else base
    }

    /** Folders with their track counts, for the settings page. */
    fun status(): List<Dict> {
        val out: MutableList<Dict> = mutableListOf()
        for (r in roots()) {
            var n: Any? = null
            if (r.name.isNotEmpty()) {
                n = database.query("""SELECT COUNT(*) AS n FROM tracks WHERE path LIKE ? ESCAPE '\'""", r.prefix.replace("_", """\_""").replace("%", """\%""") + "%")[0][
                    "n"]
            } else {
                n = database.query("SELECT COUNT(*) AS n FROM tracks WHERE $IN_PRIMARY")[0]["n"]
            }
            out.add(dictOf(*r.toJson().pairs, "tracks" to n))
        }
        return out
    }

    // ── editing (settings page) ───────────────────────────────

    class FolderError(words: String = "") : ValueError(words)

    fun _save(libs: List<Root>) {
        renderers.saveSettings("music_dirs" to libs.map { r -> dictOf("name" to r.name, "path" to str(r.path)) })
    }

    fun _nameFor(path: Path, taken: Set<String>): String {
        val base = re.sub("[^a-z0-9]+", "-", path.name.lower()).strip("-") or { "music" }
        var name = base; var n = 2
        while (name in taken) {
            val (name_, n_) = Pair("$base-$n", n + 1); name = name_; n = n_
        }
        return name
    }

    /** No folder chosen yet, MUSIC_DIR does not exist, and the library has none of its tracks (a NAS share that is
     * only unmounted keeps its tracks: then it stays the primary folder). */
    fun _onlyMissingDefault(libs: List<Root>): Boolean {
        if (truthy(renderers.loadSettings()["music_dirs"]) || libs.size != 1 || libs[0].path.isDir()) {
            return false
        }
        return eq(database.query("SELECT COUNT(*) AS n FROM tracks WHERE $IN_PRIMARY")[0]["n"], 0)
    }

    fun add(pathText: String): Root {
        val path = Path(os.path.expanduser(pathText.strip())).resolve()
        if (pathText.strip().isEmpty() || !path.isDir()) {
            throw FolderError("not a folder: $pathText")
        }
        var libs = roots()
        if (_onlyMissingDefault(libs)) {
            libs = listOf()  // first folder of a new install: it becomes the primary folder in place of a MUSIC_DIR that is not there
        }
        for (r in libs) {
            val existing = r.path.resolve()
            if (path == existing) {
                throw FolderError("this folder is already in the library")
            }
            if (path.isRelativeTo(existing) || existing.isRelativeTo(path)) {
                throw FolderError("overlaps with ${r.path}: choose folders that are not inside each other")
            }
        }
        val hasPrimary = libs.any { r -> r.name.isEmpty() }
        val root = Root(if (!hasPrimary) "" else _nameFor(path, libs.map { r -> r.name }.toMutableSet()), path, str(path))
        _save((libs + listOf(root)))
        return root
    }

    /** Stop scanning a folder. Its tracks leave the library at the next scan; tags, likes and plays are kept. */
    fun remove(name: String) {
        val libs = roots()
        if (!libs.any { r -> r.name == name }) {
            throw FolderError("unknown folder")
        }
        if (libs.size == 1) {
            throw FolderError("the library needs at least one folder")
        }
        _save(libs.filter { r -> r.name != name })
    }

    /** Sub-folders of a folder, for the folder picker (folders only, hidden and system folders left out). */
    fun browse(pathText: String): Dict {
        val path = Path(os.path.expanduser(pathText or { "/" })).resolve()
        if (!path.isDir()) {
            throw FolderError("not a folder: $pathText")
        }
        var subs: List<String>
        try {
            subs = 
                path.iterdir().filter { p -> p.isDir() && !hidden(p.name) && listOf("@", "#").none { p.name.startsWith(it) } && readable(p.name) }.map { p -> p.name }.sortedBy { it.casefold() }
        } catch (e: OSError) {
            throw FolderError(str(e))
        }
        return dictOf("path" to str(path), "parent" to (if (path.parent != path) str(path.parent) else null), "folders" to subs.cut(0, 500))
    }
}
