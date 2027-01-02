package server

import base.*

/**
 * wax-player: backups of the owner's own data.
 *
 * What a backup holds (one zip, a few MB): user.db (likes, tags, plays, the listening history, album loudness, chosen
 * covers), the covers chosen (their images: only data/art has them), settings.json, the queue of each device and
 * data/.env; library.db only when asked (a scan rebuilds it). Taken consistently while wax-player runs (SQLite's backup).
 *
 * Where: a local folder (BACKUP_DIR, data/backups unless Settings says otherwise; on a NAS another share mounted in
 * Docker), every day at a set time and on demand, the last `keep` kept. Google Drive is another destination
 * (server/gdrive.py), with its own count: the same zip is made once and sent to each destination that is on, and one
 * failing does not stop the other.
 *
 * Before a new version: the first start of another released version than the last one copies the data as that one left it,
 * before anything opens it (before_new_version), so an update can be undone with its data.
 *
 * Restore: from the LAN only, the word RESTORE typed. The current data is backed up first ("before restore"), the backup
 * is unpacked aside and checked, becomes data/restore-pending in one step, and the server starts itself again (the same
 * command, in the same process: Docker, launchd or a terminal alike); at start it moves the pending files into place before
 * it opens anything (apply_pending). A start cut in the middle of that is no harm: the next one moves the rest. A backup of
 * a newer version than this one is refused. */
object backup {
    val PREFIX = "wax-player-backup-"
    val SAFETY_PREFIX = "wax-player-before-restore-"
    val UPDATE_PREFIX = "wax-player-before-update-"
    val NAME = re.compile("""^wax-player-(?:backup|before-restore|before-update)-\d{8}-\d{6}\.zip$""")
    val KEEP_CHOICES = listOf(5, 10, 30, 90)
    /** The oldest version that understands the data as this one keeps it: an older one refuses the backup, a later one takes it, also when this version is
     * newer than it is, for who goes back. Raise it to the version that is being made when data is kept in another way, or means something else
     * (test_backup has the shape of user.db, and asks; settings.json and queues/ are data too, and no test holds their shape). */
    var READS_FROM = "27.4.0"
    val RESTORE_WORD = "RESTORE"
    val DEFAULTS = dictOf("local_on" to true, "dir" to "", "keep" to 30, "time" to "03:30", "include_library" to false, "drive_on" to false, "drive_keep" to 30)
    val DRIVE_CACHE_S = 60  // the Drive's list, read again after a minute or a change
    val PENDING = "restore-pending"
    val UNPACKING = "restore-unpacking"  // a backup being unpacked and checked, not to be applied
    val LAST_VERSION = "last-version"  // in the data folder: the released version that opened it last

    val _lock = threading.Lock()  // one backup or restore at a time
    var _wake = threading.Event()
    @Volatile var _running = false

    class BackupError(message: String, status: Int = 400) : Exception(
            message) {
        var status = status
    }

    // ── settings ──────────────────────────────────────────────

    fun settings(): Dict {
        var saved = renderers.loadSettings()["backup"]
        saved = if (saved is Map<*, *>) saved else dictOf()
        val out = DEFAULTS.toMutableMap()
        if (saved["local_on"] is Boolean) {
            out["local_on"] = saved["local_on"]
        }
        if (saved["dir"] is String) {
            out["dir"] = saved["dir"]
        }
        if (KEEP_CHOICES.any { eq(it, saved["keep"]) }) {
            out["keep"] = saved["keep"]
        }
        if ((saved["time"] is String) && truthy(re.fullmatch("""([01]\d|2[0-3]):[0-5]\d""", saved["time"] as String))) {
            out["time"] = saved["time"]
        }
        if (saved["include_library"] is Boolean) {
            out["include_library"] = saved["include_library"]
        }
        if (saved["drive_on"] is Boolean) {
            out["drive_on"] = saved["drive_on"]
        }
        if (KEEP_CHOICES.any { eq(it, saved["drive_keep"]) }) {
            out["drive_keep"] = saved["drive_keep"]
        }
        return out
    }

    fun saveSettings(vararg changes: Pair<String, Any?>): Dict {
        val changes = dictOf(*changes)
        val clean = dictOf()
        if ("local_on" in changes) {
            clean["local_on"] = truthy(changes["local_on"])
        }
        if ("keep" in changes) {
            if (nearInt(changes["keep"]) !in KEEP_CHOICES) {
                throw ValueError("keep must be one of ${", ".join(KEEP_CHOICES.map { str(it) })}")
            }
            clean["keep"] = nearInt(changes["keep"])
        }
        if ("time" in changes) {
            if (!truthy(re.fullmatch("""([01]\d|2[0-3]):[0-5]\d""", str(changes["time"])))) {
                throw ValueError("time must be HH:MM")
            }
            clean["time"] = str(changes["time"])
        }
        if ("include_library" in changes) {
            clean["include_library"] = truthy(changes["include_library"])
        }
        if ("drive_on" in changes) {
            clean["drive_on"] = truthy(changes["drive_on"])
        }
        if ("drive_keep" in changes) {
            if (nearInt(changes["drive_keep"]) !in KEEP_CHOICES) {
                throw ValueError("keep must be one of ${", ".join(KEEP_CHOICES.map { str(it) })}")
            }
            clean["drive_keep"] = nearInt(changes["drive_keep"])
        }
        if ("dir" in changes) {
            val d = str(changes["dir"]).strip()
            if (d.isNotEmpty()) {
                val p = Path(d).expanduser()
                if (!truthy(p.isAbsolute())) {
                    throw ValueError("the backup folder must be a full path (/volume1/backup/wax-player, /backups)")
                }
                try {
                    p.mkdir(parents = true, existOk = true)
                } catch (e: OSError) {
                    throw ValueError("cannot use ${s(p)}: ${s(e)}")
                }
                if (!truthy(os.access(p, os.W_OK))) {
                    throw ValueError("${s(p)} is not writable by Wax Player")
                }
            }
            clean["dir"] = d
        }
        renderers._lock.hold {
            val allSettings = renderers.loadSettings()
            val before = allSettings["backup"]
            renderers.saveSettings("backup" to dictOf(*(before as? Dict ?: dictOf()).pairs, *clean.pairs))
        }
        _wake.set()  // another time: the scheduler looks again
        return settings()
    }

    fun localDir(): Path {
        val d = settings().str("dir")
        return if (d.isNotEmpty()) Path(d).expanduser() else config.BACKUP_DIR
    }

    fun status(): Dict {
        val s = renderers.loadSettings().get("backup_status", dictOf())
        return dictOf("running" to _running, *(s as? Dict ?: dictOf()).pairs)
    }

    /** What Settings shows. Best effort: on a full disk neither a backup nor the server's start may fail over this. */
    fun _setStatus(vararg kw: Pair<String, Any?>) {
        try {
            renderers._lock.hold {
                val s = renderers.loadSettings().get("backup_status", dictOf())
                renderers.saveSettings("backup_status" to dictOf(*(s as? Dict ?: dictOf()).pairs, *kw))
            }
        } catch (e: OSError) {
            print("  the backup's status could not be saved: ${s(e)}", flush = true)
        }
    }

    /** A restore is applied at the next start. */
    fun restoreWaits(): Boolean {
        return (config.DATA_DIR / PENDING / "manifest.json").isFile()
    }

    // ── making a backup ───────────────────────────────────────

    /** The library and the user database files the server has open (tests use their own). */
    fun _dbPaths(): Pair<Path, Path> {
        val rows = database.query("PRAGMA database_list")
        val files = rows.filter { r -> truthy(r["file"]) }.associate { r -> r.str("name") to Path(r.str("file")) }.toMutableMap()
        return Pair(files.get("main", config.DB_FILE), files.get("u", config.USER_DB_FILE))
    }

    /** A consistent copy of a SQLite file while the server writes to it. */
    fun _snapshot(src: Path, dst: Path) {
        val s = sqlite3.connect(str(src))
        val d = sqlite3.connect(str(dst))
        try {
            s.backup(d)
        } finally {
            d.close()
            s.close()
        }
    }

    /** The images of covers that were chosen: their only copy is data/art. Also of a picture in the album's folder that is not the one a scan
     * takes: it makes that one only. */
    fun _chosenCoverFiles(userDb: Path): List<Path> {
        val c = sqlite3.connect(str(userDb))
        val rows: MutableList<sqlite3.Row> = mutableListOf()
        try {
            // the second one is not in Python: the images of radio stations
            for (sql in listOf("SELECT DISTINCT digest FROM album_covers WHERE digest != ''", "SELECT DISTINCT art_hash FROM radio_stations WHERE art_hash != ''")) {
                suppress<sqlite3.Error> {  // a user.db from before there were any
                    rows += c.execute(sql).fetchall()
                }
            }
        } finally {
            c.close()
        }
        val out: MutableList<Path> = mutableListOf()
        for ((digest) in rows) {
            out += config.ART_DIR.glob("${s(digest)}-*.jpg").sorted()
        }
        return out
    }

    /** Write one backup zip into dest_dir (atomically: a hidden file renamed at the end). Returns its path.
     * dbs: the library and user databases, when the server has not opened them yet. */
    fun makeZip(destDir: Path, prefix: String = PREFIX, includeLibrary: Boolean? = null, dbs: Pair<Path, Path>? = null): Path {
        var includeLibrary = includeLibrary
        includeLibrary = if (includeLibrary == null) settings().flag("include_library") else includeLibrary
        if (destDir != config.BACKUP_DIR && destDir == localDir() && !destDir.isDir()) {
            // made when it was chosen, so its disk or share is away: a folder made in its place would hold backups that nobody finds later
            throw FileNotFoundError(null, "the backup folder ${s(destDir)} is not there: connect its disk or share, or choose the folder again")
        }
        destDir.mkdir(parents = true, existOk = true)
        suppress<OSError> {
            for (left in destDir.glob(".wax-player-*.zip.part")) {  // the server was killed while it wrote
                if (truthy(NAME.match(left.name.cut(1, -5))) && left.stat().stMtime < time.time() - 86400) {
                    left.unlink()
                }
            }
        }
        val stamp = time.strftime("%Y%m%d-%H%M%S")
        val final = destDir / "$prefix$stamp.zip"
        if (final.exists()) {  // two in the same second
            time.sleep(1.1)
            return makeZip(destDir, prefix, includeLibrary, dbs)
        }
        val (libraryDb, userDb) = dbs or { _dbPaths() }
        val tmp = destDir / ".${final.name}.part"
        try {
            _writeZip(tmp, if (includeLibrary!!) libraryDb else null, userDb)
            _onDisk(tmp)
            tmp.replace(final)
            _onDisk(destDir)
        } catch (e: Throwable) {
            tmp.unlink(missingOk = true)  // half written (a full disk): not left there
            throw e
        }
        return final
    }

    fun _writeZip(tmp: Path, libraryDb: Path?, userDb: Path) {
        val files = mutableListOf<String>()
        with_(tempfile.TemporaryDirectory()) { work ->
            val w = Path(work)
            _snapshot(userDb, w / "user.db")
            if (libraryDb != null) {
                _snapshot(libraryDb, w / "library.db")
                val c = sqlite3.connect(str(w / "library.db"))
                try {
                    c.execute("DROP TABLE IF EXISTS this_library")  // once restored it is another library: database.library_id
                    c.commit()
                } finally {
                    c.close()
                }
            }
            // a zip knows the years from 1980 to 2107 only: other files get the first or the last day it knows
            with_(zipfile.ZipFile(tmp, "w", compression = zipfile.ZIP_DEFLATED, strictTimestamps = false)) { z ->
                for (name in listOf("user.db", "library.db")) {
                    if ((w / name).exists()) {
                        z.write(w / name, name)
                        files.add(name)
                    }
                }
                for (p in listOf(renderers.SETTINGS_FILE, config.DATA_DIR / ".env")) {
                    if (p.isFile()) {
                        z.write(p, p.name)
                        files.add(p.name)
                    }
                }
                for (p in (config.DATA_DIR / "queues").glob("*.json").sorted()) {
                    z.write(p, "queues/${p.name}")
                    files.add("queues/${p.name}")
                }
                for (p in _chosenCoverFiles(w / "user.db")) {
                    z.write(p, "covers/${p.name}")
                    files.add("covers/${p.name}")
                }
                val manifest = dictOf("app" to "wax-player", "version" to config.VERSION, "reads_from" to READS_FROM, "created" to time.time(), "files" to files)
                if (dataFrom.isNotEmpty() || _newer(_newest(), config.VERSION)) {  // data that a newer one has written in: who else understands it, this one cannot know
                    manifest.remove("reads_from")
                }
                val now = time.localtime()
                val about = zipfile.ZipInfo("manifest.json", if (now.tmYear in 1980..2107) now.cut(0, 6) else listOf(1980, 1, 1, 0, 0, 0))
                about.externalAttr = "600".toInt(8) shl 16
                z.writestr(about, json.dumps(manifest, indent = 2), compressType = zipfile.ZIP_DEFLATED)
            }
        }
    }

    val CLOCK_SET = 1767225600.0  // 1 January 2026: a clock that says an earlier day was never set

    /** Which of these backups are more than the newest `keep`, by their place in the list. A name from more than a day ahead was given while the clock ran
     * ahead: it pushes no other one out, and until its day has come `keep` of such names stay beside the others, the nearest. With a clock that was
     * never set nearly every name is ahead: then none of them is removed. */
    fun _old(names: List<String>, keep: Int): List<Int> {
        if (keep <= 0) {
            return listOf()
        }
        val tomorrow = time.strftime("%Y%m%d-%H%M%S", time.localtime(time.time() + 86400))
        val (ahead, others) = names.indices.sortedBy { i -> names[i] }.partition { i -> names[i].cut(-19, -4) > tomorrow }
        return others.cut(0, -keep) + (if (time.time() > CLOCK_SET) ahead.cut(keep) else listOf())
    }

    /** Keep the newest `keep` backups of that kind in dest_dir (only wax-player's own zips are ever removed), and those to `spare`: the one
     * just made, as with a clock that is behind its name is not the newest. */
    fun prune(destDir: Path, keep: Int, prefix: String = PREFIX, spare: List<Path> = listOf()): Int {
        val found = destDir.glob("$prefix*.zip").filter { p -> truthy(NAME.match(p.name)) }.toList()
        val old = _old(found.map { p -> p.name }, keep).map { i -> found[i] }.filter { p -> p !in spare }
        for (p in old) {
            p.unlink(missingOk = true)
        }
        return len(old)
    }

    /** The backups by name: of the chosen folder, and of wax-player's own, where those are from before another one was chosen. */
    fun _localFiles(): Map<String, Path> {
        val out: MutableMap<String, Path> = mutableMapOf()
        for (d in listOf(config.BACKUP_DIR, localDir())) {
            suppress<OSError> {  // a share that is away: the others are wanted all the more
                out.putAll(if (d.isDir()) d.iterdir().sorted().filter { p -> truthy(NAME.match(p.name)) && p.isFile() }.associate { p -> p.name to p } else mapOf())
            }
        }
        return out
    }

    fun listLocal(): List<Dict> {
        val out: MutableList<Dict> = mutableListOf()
        for ((name, p) in _localFiles().entries.sortedByDescending { it.key }) {
            val st = p.stat()
            out.add(dictOf("name" to name, "size" to st.stSize, "created" to st.stMtime, "where" to "local", "safety" to !name.startsWith(PREFIX)))
        }
        return out
    }

    /** One backup to every destination that is on; a failure is reported, the others go on. */
    fun run(reason: String = "now"): Dict {
        _lock.hold {
            _running = true
            try {
                val s = settings()
                _tried = time.time()
                _setStatus("last_try" to _tried)  // the day's attempt, made or failed: the next one is tomorrow
                val done = mutableListOf<Any?>(); val errors = mutableListOf<String>()
                with_(tempfile.TemporaryDirectory()) { work ->
                    var p: Path? = null
                    if (s.flag("local_on")) {
                        try {
                            p = makeZip(localDir())
                            prune(localDir(), s.int("keep"), spare = listOf(p))
                            done.add(dictOf("where" to "local", "name" to p.name, "size" to p.stat().stSize))
                            _setStatus("last_ok" to time.time(), "last_size" to p.stat().stSize, "last_name" to p.name, "last_reason" to reason, "error" to "")
                        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is sqlite3.Error && e !is zipfile.BadZipFile && e !is zipfile.LargeZipFile) throw e
                            p = null
                            errors.add("local folder: ${s(e)}")
                            _setStatus("error" to "local backup failed: ${s(e)}", "error_at" to time.time())
                        }
                    }
                    if (s.flag("drive_on")) {
                        try {
                            p = p ?: makeZip(Path(work))
                            val sent = gdrive.upload(p)
                            pruneDrive(s.int("drive_keep"), spare = listOf(sent["id"]))
                            done.add(dictOf("where" to "drive", "name" to p.name, "size" to p.stat().stSize))
                            _setStatus("drive_last_ok" to time.time(), "drive_last_size" to p.stat().stSize, "drive_error" to "")
                        } catch (e: Throwable) { if (e is BaseException) throw e
                            errors.add("Google Drive: ${s(e)}")
                            _setStatus("drive_error" to str(e), "drive_error_at" to time.time())
                        }
                        _driveCache.clear()
                    }
                }
                if (truthy(errors)) {
                    throw BackupError("the backup failed: " + "; ".join(errors), 500)
                }
                return dictOf("done" to done, *status().pairs)
            } finally {
                _running = false
            }
        }
    }

    // ── Google Drive ─────────────────────────────────────────

    val _driveCache: Dict = sharedMap<String, Any?>()

    /** Keep the newest `keep` backups on the Drive (only wax-player's own backup names; safety copies stay local), and the ids to `spare`, as in `prune`. */
    fun pruneDrive(keep: Int, spare: List<Any?> = listOf()): Int {
        val found = gdrive.listBackups().filter { f -> truthy(NAME.match(f.str("name"))) && f.str("name").startsWith(PREFIX) }
        val old = _old(found.map { f -> f.str("name") }, keep).map { i -> found[i] }.filter { f -> f.getValue("id") !in spare }
        for (f in old) {
            gdrive.delete(f.str("id"))
        }
        return len(old)
    }

    fun _created(name: String): Double {
        val m = re.search("""(\d{8})-(\d{6})""", name)
        return if (m != null) time.mktime(time.strptime(m.group(1)!! + m.group(2)!!, "%Y%m%d%H%M%S")) else 0.0
    }

    /** The backups on the Drive (cached a minute) and an error to show, if it could not be read. */
    fun listDrive(): Pair<List<Dict>, String> {
        if (!truthy(settings()["drive_on"]) || !gdrive.connected()) {
            return Pair(listOf(), "")
        }
        if (_driveCache.num("at", 0.0) > time.time() - DRIVE_CACHE_S && eq(_driveCache["of"], gdrive.changes)) {
            return Pair(_driveCache.list("list"), _driveCache.str("error"))
        }
        val of = gdrive.changes
        val files: List<Dict>
        try {
            files = gdrive.listBackups(wait = 10.0)  // a page waits for it
        } catch (e: gdrive.DriveError) {
            _driveCache.putAll(dictOf("at" to time.time(), "list" to listOf<Dict>(), "error" to str(e), "of" to of))
            return Pair(listOf(), str(e))
        }
        val out =
            files.filter { f -> truthy(
            NAME.match(f.str("name"))) }.map { f -> dictOf("name" to f["name"], "id" to f["id"], "size" to nearLong(f["size"] or { 0 }), "created" to _created(f.str("name")), "where" to "drive", "safety" to false) }
        _driveCache.putAll(dictOf("at" to time.time(), "list" to out, "error" to "", "of" to of))
        return Pair(out, "")
    }

    /** Download a backup from the Drive and restore it like a local one. */
    fun restoreDrive(fileId: String, exitAfter: Double? = 1.5): Dict {
        if (truthy(_driveCache["error"])) {
            _driveCache.clear()
        }
        val (found, error) = listDrive()
        val match = found.firstOrNull { f -> f["id"] == fileId }
        if (truthy(error)) {
            throw BackupError(error, 502)
        }
        if (match == null) {
            throw BackupError("no such backup on Google Drive", 404)
        }
        val size = nearLong(match["size"] or { 0 })
        return with_(tempfile.TemporaryDirectory()) { work ->
            for (place in listOf(Path(work), config.DATA_DIR)) {  // here it arrives, and there it is unpacked, beside a backup of what is there now
                if (shutil.diskUsage(place).free < 2 * size) {
                    throw BackupError("not enough free space for this backup: it needs ${f(2 * size / 1e9, ".1f")} GB, and nothing was changed", 507)
                }
            }
            val p: Path
            try {
                p = gdrive.download(fileId, Path(work) / match.str("name"), if (size > 0) size else gdrive.LARGEST)
            } catch (e: gdrive.DriveError) {
                throw BackupError(str(e), e.status)
            }
            restore(p, exitAfter)
        }!!
    }

    fun localFile(name: String?): Path {
        val p = _localFiles()[name or { "" }]
        if (p == null) {
            throw BackupError("no such backup", 404)
        }
        return p
    }

    // ── restoring ─────────────────────────────────────────────

    /** The newest version that has written in this data, as far as it is known and newer than the one before this. */
    fun _newest(): String {
        return str(renderers.loadSettings()["data_newest"] or { "" })
    }

    /** Each released version says at its first start that it writes here now. Best effort: no backup and no start may fail over this. */
    fun _noteNewest(version: String) {
        try {
            if (config.VERSION != "dev" && (_newest().isEmpty() || _newer(version, _newest()))) {
                renderers.saveSettings("data_newest" to version)
            }
        } catch (e: OSError) {
            print("  which version wrote this data could not be saved: ${s(e)}", flush = true)
        }
    }

    /** The same, in the settings of a backup that is being restored. One that brings none leaves those that are here: then it is said in a copy of them. */
    fun _keepNewest(file: Path, version: String) {
        val s: Any?
        try {
            s = json.loads((if (file.isFile()) file else renderers.SETTINGS_FILE).readText())
        } catch (e: FileNotFoundError) {  // none here either
            file.writeText(json.dumps(dictOf("data_newest" to version), indent = 2))
            return
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return  // not to be read: it stays what it is
        }
        if (s is Map<*, *> && !_newer(str(s["data_newest"] or { "" }), version)) {
            file.writeText(json.dumps(dictOf(*(s as Dict).pairs, "data_newest" to version), indent = 2))
        }
    }

    /** A backup of a newer `version`: does this one understand its data? Only the one that made it can know that, and says it ("reads_from").
     * Anything but a version that is not later than either of the two: no. */
    fun _understood(oldest: Any?, version: String): Boolean {
        return oldest is String && truthy(re.fullmatch("""\d{1,3}(\.\d{1,3}){2}""", oldest)) && !_newer(oldest, config.VERSION) && !_newer(oldest, version)
    }

    /** Unpack a backup into `into` and check it: a wax-player manifest, a user.db that SQLite finds intact. */
    fun _check(zipPath: Path, into: Path): Dict {
        var manifest: Any? = null
        try {
            with_(zipfile.ZipFile(zipPath)) { z ->
                val names = z.namelist()
                if ("manifest.json" !in names || "user.db" !in names) {
                    throw BackupError("not a Wax Player backup", 409)
                }
                for (n in names) {  // only the files a backup holds, nowhere else
                    if (n.startsWith("/") || ".." in Path(n).parts || !truthy(re.fullmatch("""[\w.\-]+(/[\w.\-]+)?""", n))) {
                        throw BackupError("this backup has unexpected files", 409)
                    }
                }
                z.extractall(into)
            }
            manifest = json.loads((into / "manifest.json").readText())
        } catch (e: Exception) { if (e !is zipfile.BadZipFile && e !is zlib.error && e !is EOFError && e !is ValueError) throw e
            throw BackupError("the backup file is damaged", 409)
        }
        if (manifest !is Map<*, *> || manifest["app"] != "wax-player") {
            throw BackupError("not a Wax Player backup", 409)
        }
        val version = str(manifest["version"] or { "" })
        val newer = _newer(version, config.VERSION); val oldest = manifest["reads_from"]
        val later = oldest is String && _newer(oldest, config.VERSION)  // also of one whose own version is no number: a checkout
        if (later || (newer && !_understood(oldest, version))) {
            throw BackupError("this backup was made by ${versions.name(version)}, newer than this Wax Player: update first", 409)
        }
        val c = sqlite3.connect(str(into / "user.db"))
        var ok: Boolean
        try {
            ok = c.execute("PRAGMA integrity_check").fetchone()!![0] == "ok"
            if (ok && long(c.execute("PRAGMA user_version").fetchone()!![0]) > profiles.VERSION) {  // whatever its manifest says
                throw BackupError("this backup keeps its data in a way that this Wax Player does not know: update first", 409)
            }
        } catch (e: sqlite3.DatabaseError) {
            ok = false
        } finally {
            c.close()
        }
        if (!ok) {
            throw BackupError("the backup's database is damaged", 409)
        }
        if (newer && (into / "library.db").exists()) {  // READS_FROM speaks of user.db only
            (into / "library.db").unlink()
            print("  the library in this backup is ${versions.name(version)}'s: the one that is here stays", flush = true)
        }
        if (newer) {
            _keepNewest(into / renderers.SETTINGS_FILE.name, version)
        }
        return manifest as Dict
    }

    /** A backup from before the server had a name of its own gets the present one: clients know it by that. */
    fun _sameServer(userDb: Path) {
        val c = sqlite3.connect(str(userDb))
        try {
            c.execute("CREATE TABLE IF NOT EXISTS this_server (id TEXT NOT NULL)")
            if (!truthy(c.execute("SELECT 1 FROM this_server").fetchone())) {
                c.execute("INSERT INTO this_server VALUES (?)", database.serverId())
            }
            c.commit()
        } finally {
            c.close()
        }
    }

    @Volatile var mayRestart = true  // not inside another program (start.data): it would be that one that is started again

    /** Start again with the same command, in this process (its sockets close: Python's are not inherited). */
    fun _restart() {
        print("  Wax Player starts again", flush = true)
        config.forgetEnvFile()
        streamed.stop()  // this process stays, and would have its ffmpeg as a child for good
        episodewave.stop()
        memory.end()
        os.execv(sys.executable, sys.origArgv)
    }

    /** Back the current data up, unpack and check the backup into data/restore-pending, and start again, which applies
     * it (exit_after None: no restart, for tests). */
    fun restore(zipPath: Path, exitAfter: Double? = 1.5): Dict {
        if (!mayRestart) {  // applied days later, it would take what was liked and played until then
            throw BackupError("a backup cannot be restored here: Wax Player runs inside another program", 409)
        }
        lateinit var safety: Path
        lateinit var manifest: Dict
        _lock.hold {
            try {
                safety = makeZip(localDir(), SAFETY_PREFIX, includeLibrary = false)
            } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is sqlite3.Error && e !is zipfile.BadZipFile && e !is zipfile.LargeZipFile) throw e
                throw BackupError("your data as it is now could not be backed up first, so nothing was restored: ${s(e)}", 500)
            }
            prune(localDir(), 5, SAFETY_PREFIX, spare = listOf(safety, zipPath))  // the one to restore may be the oldest
            val pending = config.DATA_DIR / PENDING; val unpacked = config.DATA_DIR / UNPACKING
            for (d in listOf(pending, unpacked)) {
                shutil.rmtree(d, ignoreErrors = true)
            }
            unpacked.mkdir()
            try {
                manifest = _check(zipPath, unpacked)
                _sameServer(unpacked / "user.db")
                _onDisk(unpacked, files = true)
                for (name in listOf("user.db", "library.db")) {
                    _forgetJournal(name)
                }
                unpacked.replace(pending)  // whole and checked, or not there at all: what is in it is applied at the next start
            } catch (e: Throwable) {
                shutil.rmtree(unpacked, ignoreErrors = true)
                throw e
            }
        }
        if (exitAfter != null) {
            print("  restore of ${zipPath.name}: Wax Player starts again with it", flush = true)
            threading.Timer(exitAfter, { _restart() }).start()  // the answer goes out first
        }
        return dictOf("restored" to zipPath.name, "created" to manifest["created"], "safety" to safety.name, "restarting" to (exitAfter != null))
    }

    /** At start, before anything is opened: move a restore's files into place. Returns whether one was applied.
     *
     * The manifest says that a restore is waiting and goes last: a start that is cut (the power, a full disk) leaves it, and
     * the next start moves what is left. A file already moved is no longer there, so nothing is done twice. */
    fun applyPending(): Boolean {
        val pending = config.DATA_DIR / PENDING
        if (!(pending / "manifest.json").isFile()) {
            return false
        }
        try {
            _putInPlace(pending)
            (pending / "manifest.json").unlink()
        } catch (e: OSError) {
            if ((pending / "user.db").isFile()) {  // nothing of it is in place: not weeks later either, over what was liked and played since
                shutil.rmtree(pending, ignoreErrors = true)
                print("  the backup was not restored, your data is as it was: ${s(e)}", flush = true)
                _setStatus("error" to "the backup was not restored, your data is as it was: ${s(e)}", "error_at" to time.time())
                return false
            }
            print("  the restore is not finished, the next start goes on with it: ${s(e)}", flush = true)
            _setStatus("error" to "the restore is not finished, the next start goes on with it: ${s(e)}", "error_at" to time.time())
            _regroupNextScan()
            return true
        }
        shutil.rmtree(pending, ignoreErrors = true)
        _regroupNextScan()
        print("  a backup was restored", flush = true)
        return true
    }

    fun _envFile(): ByteArray {
        try {
            return (config.DATA_DIR / ".env").readBytes()
        } catch (e: OSError) {
            return b("")
        }
    }

    /** A restore that waits is put in place. It can bring another data/.env, and this one was read already: once more from the start. */
    fun atStart() {
        val before = _envFile()
        if (applyPending() && !_envFile().contentEquals(before) && mayRestart) {
            _restart()
        }
    }

    /** The old journal must not be read into the restored file. It holds the last changes of the old one: it goes when that is
     * replaced, and comes back when it cannot be. */
    fun _replaceDatabase(new: Path, db: Path) {
        val journal = Path("${s(db)}-wal"); val aside = Path("${s(db)}-wal.old")
        if (journal.exists()) {
            journal.replace(aside)
        }
        try {
            Path("${s(db)}-shm").unlink(missingOk = true)
            new.replace(db)
        } catch (e: OSError) {
            if (aside.exists()) {
                aside.replace(journal)
            }
            throw e
        }
        _onDisk(db.parent)
        aside.unlink(missingOk = true)
    }

    /** The one that was set aside is of a database replaced since: beside another one it would bring old data back. */
    fun _forgetJournal(name: String) {
        (config.DATA_DIR / "$name-wal.old").unlink(missingOk = true)
    }

    /** The names in a folder are written to the disk, with what is in its files: a power cut can leave a new file empty until then. */
    fun _onDisk(folder: Path, files: Boolean = false) {
        for (p in (folder.rglob("*").filter { p -> files } + listOf(folder))) {
            val fd: Int
            try {
                fd = os.open(p, os.O_RDONLY)
            } catch (e: OSError) {  // some systems open no folder
                continue
            }
            try {
                os.fsync(fd)
            } catch (e: OSError) {
                if (p.isFile() && e.errno !in listOf(errno.EINVAL, errno.ENOTSUP)) {  // a disk that cannot keep it; a share may only not know how
                    throw e
                }
            } finally {
                os.close(fd)
            }
        }
    }

    fun _putInPlace(pending: Path) {
        for (name in listOf("user.db", "library.db")) {
            if ((pending / name).isFile()) {
                _replaceDatabase(pending / name, config.DATA_DIR / name)
            } else {  // not part of it, or in place since a start that was cut
                _forgetJournal(name)
            }
        }
        for (name in listOf("settings.json", ".env")) {
            if ((pending / name).isFile()) {
                (pending / name).replace(config.DATA_DIR / name)
            }
        }
        if ((pending / "queues").isDir()) {
            shutil.rmtree(config.DATA_DIR / "queues", ignoreErrors = true)
            (pending / "queues").replace(config.DATA_DIR / "queues")
        }
        if ((pending / "covers").isDir()) {
            config.ART_DIR.mkdir(parents = true, existOk = true)
            for (p in (pending / "covers").iterdir()) {
                p.replace(config.ART_DIR / p.name)
            }
        }
    }

    /** The restored user.db has sets and box sets of its own: the first scan lays them over the library kept here,
     * also when no music file changed (scanner.GROUPING_VERSION, 0: not grouped yet). */
    fun _regroupNextScan() {
        val library = config.DATA_DIR / "library.db"
        if (!library.isFile()) {
            return
        }
        try {
            val c = sqlite3.connect(str(library))
            try {
                c.execute("PRAGMA user_version = 0")
                c.commit()
            } finally {
                c.close()
            }
        } catch (e: sqlite3.Error) {
            print("  the albums are grouped again at the next change only: ${s(e)}", flush = true)
        }
    }

    // ── before a new version ──────────────────────────────────

    @Volatile var dataFrom = ""  // a newer version than this one that opened the data last (before this start), for Settings > Updates

    fun _newer(a: String, b: String): Boolean {
        val (va, vb) = listOf(a, b).map { v -> if (truthy(re.fullmatch("""\d{1,3}(\.\d{1,3}){2}""", v))) v.split(".").map { x -> int(x) }.toList() else null }
        return va != null && vb != null && (va.zip(vb).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: (va.size > vb.size))
    }

    /** At start, before anything is opened: when another released version opened this data last (or it is not known which),
     * a backup of the data as it is. Not from a checkout ("dev"). A failure is reported and does not stop the server; it is
     * tried again at the next start. */
    fun beforeNewVersion(): Path? {
        if (config.VERSION == "dev") {
            return null
        }
        val mark = config.DATA_DIR / LAST_VERSION
        var made: Path? = null
        try {
            val last = if (mark.isFile()) mark.readText().strip() else ""
            if (last == config.VERSION) {
                return null
            }
            dataFrom = if (_newer(last, config.VERSION)) last else ""
            _noteNewest(dataFrom.ifEmpty { config.VERSION })
            val userDb = config.DATA_DIR / "user.db"
            if (userDb.isFile()) {
                val dbs = Pair(config.DATA_DIR / "library.db", userDb)
                try {
                    made = makeZip(localDir(), UPDATE_PREFIX, includeLibrary = false, dbs = dbs)
                } catch (e: OSError) {
                    if (localDir() == config.BACKUP_DIR) {
                        throw e
                    }
                    // the chosen folder is away or full, and this version may change the data now: rather a copy beside it than none
                    made = makeZip(config.BACKUP_DIR, UPDATE_PREFIX, includeLibrary = false, dbs = dbs)
                    val said = "${s(e)}. The backup before ${versions.name(config.VERSION)} is in ${s(config.BACKUP_DIR)}"
                    print("  $said", flush = true)
                    _setStatus("error" to said, "error_at" to time.time())
                }
                prune(made.parent, 5, UPDATE_PREFIX, spare = listOf(made))
                print("  new version (${last or { "unknown" }} -> ${s(config.VERSION)}): your data backed up first, ${s(made.name)}", flush = true)
            }
            mark.writeText(config.VERSION + "\n")
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is sqlite3.Error && e !is zipfile.BadZipFile && e !is zipfile.LargeZipFile) throw e
            print("  the backup before version ${s(config.VERSION)} failed: ${s(e)}", flush = true)
            _setStatus("error" to "the backup before ${versions.name(config.VERSION)} failed: ${s(e)}", "error_at" to time.time())
        }
        return made
    }

    // ── every day ─────────────────────────────────────────────

    @Volatile var _tried = 0.0  // the last try, as in the status, which a full disk does not keep

    /** Is today's backup due: past its time and not tried since then. A try later than now was made while the clock was wrong; one that is
     * no time says nothing. */
    fun _due(now: Double, at: String, vararg tries: Any?): Boolean {
        val (hh, mm) = at.split(":").map { x -> int(x) }
        val t = time.localtime(now)
        val todayAt = time.mktime(listOf(t.tmYear, t.tmMon, t.tmMday, hh, mm, 0, 0, 0, -1))
        return now >= todayAt && tries.filter { t -> t is Number || t is Boolean }.map { t -> float(t) }.all { t -> t < todayAt || t > now }
    }

    fun startBackground() {
        fun loop() {
            while (true) {
                _wake.wait(timeout = 60)
                _wake.clear()
                try {
                    val s = settings()
                    if ((s.flag("local_on") || s.flag("drive_on")) && _due(time.time(), s.str("time"), status()["last_try"], _tried)) {
                        run("daily")
                    }
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  daily backup: ${s(e)}", flush = true)
                }
            }
        }

        threading.Thread(target = { loop() }, name = "backup", daemon = true).start()
    }
}
