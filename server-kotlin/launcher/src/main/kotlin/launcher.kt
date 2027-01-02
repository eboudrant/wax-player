package launcher

import base.*

/** Wax Player's launcher: the container's first process (docs/self-update.md).
 *
 * It starts the server as the NAS's user, passes Docker's stop on to it, and, when the server's page asks, brings a newer release:
 * fetch from the project's GitHub releases, check its signature, rehearse it, switch, and go back if it does not start.
 *
 * It asks no other program for anything. It stays root, so that the app cannot write the code it runs:
 *   /app      the code the image was built with (root's)
 *   /code     downloaded versions and state.json (root's; the app reads them)
 *   /data     the app's. Never read here: the server asks through a pipe this process opened, and this process answers in state.json.
 * The only network access is fetch(), in a process of its own without rights, and only once an update was asked for.
 *
 *   launcher.py <uid> <gid> [server options]      run by docker-entrypoint.sh
 *   launcher.py --fetch <url> <limit>             the helper: that address on stdout, at most <limit> bytes
 *
 * This is the one part that does not copy Python everywhere. What differs is marked "Not as Python": four faults of the old one (a stop that was
 * missed, a good version taken back, last lines that were lost, the old name), and what follows from a server that is a program file:
 *   wax-launcher --healthy                        the image's health check: 0 when the server answers */
object launcher {
    /** Where the keys and runtime.json are. Not as Python: beside the program itself, where it is one, and then nowhere else. */
    val HERE = Path(sys.executable).resolve().let { if (it.name == "java") Path(__file__).resolve().parent else it.parent }
    val RELEASES = "https://github.com/eboudrant/wax-player/releases/download"
    val VERSION_RE = re.compile("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
    val REQUEST_RE = re.compile(b("""(update|back) (\d{1,3}\.\d{1,3}\.\d{1,3})|(ready) (\d{1,5})"""))
    val NAME_RE = re.compile("""server\.py|program/(?:amd64|arm64)|(?:server|static)(?:/[A-Za-z0-9_@+-][A-Za-z0-9_.@+-]*)+""")  // Not as Python: program/
    val SHA_RE = re.compile("[0-9a-f]{64}")
    val MAX_LIST = 256 * 1024  // release.json
    val MAX_SIGNATURE = 4096
    val MAX_ZIP = 64 * 1024 * 1024  // Not as Python (20 and 80): a server for each of two kinds of machines is in it
    val MAX_UNPACKED = 200 * 1024 * 1024
    val MAX_FILES = 3000
    val MAX_LINE = 64  // a request
    val NOBODY = 65534

    /** Told to the owner as it is. `outcome` is what the page goes by. */
    class UpdateError(message: String, outcome: String = "failed", cause: Throwable? = null) : Exception(message, cause) {
        var outcome = outcome
    }

    data class Settings(
        var uid: Int,
        var gid: Int,
        var args: List<String> = listOf(),
        var image: String = "dev",  // the version of the code in the image
        var app: Path = Path("/app"),
        var code: Path = Path("/code"),
        var keys: Path = HERE,
        var releases: String = RELEASES,
        var runtime: Int = 1,
        var program: String = "server.py",  // Not as Python: what of a version is started, by runtime.json: "program/amd64" is a program file
        var answerSeconds: Double = 600.0,  // for a new version to answer: it backs the data up first
        var settleSeconds: Double = 120.0,  // on trial for that long after its first answer
        var stopSeconds: Double = 7.5,  // Docker waits 10. Not as Python (8): what is left is swept up after it, and the last lines are waited for
        var fetchSeconds: Double = 900.0,
    )

    fun parse(version: Any?): List<Int>? {
        val m = if (version is String) VERSION_RE.fullmatch(version) else null
        return if (m != null) m.groups().map { x -> int(x) } else null
    }

    fun newer(a: Any?, b: Any?): Boolean {
        val pa = parse(a); val pb = parse(b)
        return pa != null && pb != null && (pa.zip(pb).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false)
    }

    fun sha256(data: ByteArray): String {
        return hashlib.sha256(data).hexdigest()
    }

    fun say(text: String) {
        print("Wax Player launcher: $text", flush = true)  // Not as Python: the name as people know it, here and in all that is said to them
    }

    /** Not as Python: how a version is started. */
    fun command(program: String, folder: Path): List<String> {
        return if (program.endsWith(".py")) listOf(sys.executable, str(folder / program)) else listOf(str(folder / program))
    }

    // ── the helper: the network, without rights ───────────────

    /** https stays https, also where GitHub sends the download. */
    class _SameScheme : urllib.request.HTTPRedirectHandler() {
        override fun redirectRequest(
            req: urllib.request.Request, fp: http.client.HTTPResponse, code: Int, msg: String, headers: http.client.HTTPMessage, newurl: String,
        ): urllib.request.Request? {
            if (urllib.parse.urlsplit(newurl).scheme != urllib.parse.urlsplit(req.fullUrl).scheme) {
                throw urllib.error.URLError("redirected to another kind of address")
            }
            return super.redirectRequest(req, fp, code, msg, headers, newurl)
        }
    }

    /** Exit codes: 0 done, 3 cut short, 4 too big, 5 not there (404), 6 no answer. */
    fun fetchMain(url: String, limit: Int): Int {
        if (urllib.parse.urlsplit(url).scheme !in listOf("https", "http")) {
            return 6
        }
        val opener = urllib.request.buildOpener(_SameScheme())
        val req = urllib.request.Request(url, headers = mapOf("User-Agent" to "wax-player"))
        try {
            with_(opener.open(req, timeout = 30)) { r ->
                val expected = r.headers["Content-Length"]
                var size = 0L
                while (true) {
                    val chunk = r.read(64 * 1024)
                    if (chunk.isEmpty()) break
                    size += len(chunk)
                    if (size > limit) {
                        return 4
                    }
                    sys.stdout.buffer.write(chunk)
                }
                sys.stdout.buffer.flush()
                return if (expected != null && expected.isdigit() && nearLong(expected) != size) 3 else 0
            }
        } catch (e: urllib.error.HTTPError) {
            return if (e.code == 404) 5 else 6
        } catch (e: OSError) {
            print(e, file = sys.stderr)
            return 6
        } catch (e: Exception) {  // http.client's own errors: an answer that is not one
            print(e, file = sys.stderr)
            return 3
        }
        return 0  // not reached: every way through the `with` above returns
    }

    // ── the signed list ───────────────────────────────────────

    /** folder/release.json is signed by one of the image's keys (one, or two while a key is being replaced). */
    fun signed(keys: Path, folder: Path): Boolean {
        val (signature, list) = listOf("release.json.sig", "release.json").map { n -> (folder / n).readBytes() }
        for (key in keys.glob("release-key*.pub").sorted()) {
            if (verifySignature(key.readBytes(), signature, list)) {  // Not as Python: no `openssl` is started for it
                return true
            }
        }
        return false
    }

    /** Python's `type(x) is int`: a number of JSON that is whole. */
    fun _isInt(x: Any?): Boolean = x is Number && x !is Double

    /** release.json, once its signature is good: every field that is used, of the right kind. */
    fun readList(raw: ByteArray, program: String = "server.py"): Dict {
        var d: Any? = null
        var good = false
        try {
            d = json.loads(raw)
            val top = d as Dict
            val files = top.getValue("files"); val archive = top.getValue("zip")
            good = (
                top.getValue("app") == "wax-player"
                    && parse(top.getValue("version")) != null
                    && _isInt(top.getValue("runtime"))
                    && (top.getValue("runtime") as Number).toDouble() >= 1
                    && _isInt((archive as Dict).getValue("size"))
                    && (archive.getValue("size") as Number).toDouble().let { 0 < it && it <= MAX_ZIP }
                    && SHA_RE.fullmatch(archive.getValue("sha256") as String) != null
                    && program in (files as Dict)
                    && len(files) <= MAX_FILES
                    && files.entries.all { (n, h) -> NAME_RE.fullmatch(n) != null && ".." !in n && SHA_RE.fullmatch(h as String) != null }
                )
        } catch (e: Exception) { if (e !is ValueError && e !is KeyError && e !is TypeError && e !is AttributeError) throw e
            good = false
        }
        if (!good) {
            throw UpdateError("The release's list of files is not one this version understands. Nothing was changed.")
        }
        return d as Dict
    }

    /** A version's folder is what was signed: this version, these files, each as it was, and no other. */
    fun whole(keys: Path, folder: Path, version: String, runtime: Int, program: String = "server.py"): Boolean {
        try {
            if (folder.isSymlink() || !signed(keys, folder)) {
                return false
            }
            val d = readList((folder / "release.json").readBytes(), program)
            if (d["version"] != version || (d["runtime"] as Number).toDouble() > runtime) {
                return false
            }
            val there = folder.rglob("*").filter { p -> p.isSymlink() || !p.isDir() }.map { p -> p.relativeTo(folder).asPosix() }.toSet()
            val files = d["files"] as Dict
            if (there != files.keys + listOf("release.json", "release.json.sig")) {
                return false
            }
            return files.entries.all { (n, h) -> !(folder / n).isSymlink() && sha256((folder / n).readBytes()) == h }
        } catch (e: Exception) { if (e !is OSError && e !is UpdateError && e !is subprocess.SubprocessError) throw e
            return false
        }
    }

    fun _sync(path: Path) {
        val fd = os.open(path, os.O_RDONLY)
        try {
            os.fsync(fd)
        } finally {
            os.close(fd)
        }
    }

    /** The zip's files, which must be exactly the list's, each with its SHA-256. */
    fun unpack(archive: Path, files: Dict, into: Path) {
        val bad = UpdateError("The download is not what the release lists. Nothing was changed.")
        try {
            with_(zipfile.ZipFile(archive)) { z ->
                val infos = z.infolist()
                if (infos.map { i -> i.filename }.sorted() != files.keys.sorted() || infos.sumOf { i -> i.fileSize } > MAX_UNPACKED) {
                    throw bad
                }
                for (i in infos) {
                    val data = z.read(i)
                    if (sha256(data) != files[i.filename]) {
                        throw bad
                    }
                    val f = into / i.filename
                    f.parent.mkdir(parents = true, existOk = true)
                    with_(open(f, "xb")) { out ->
                        out.write(data)
                        out.flush()
                        if (i.filename.startsWith("program/")) {
                            f.chmod("755".toInt(8))  // Not as Python: it is run, and not read by another program
                        }
                        os.fsync(out.fileno())
                    }
                }
            }
        } catch (e: Throwable) {
            // RuntimeError is also the parent of what stands for Python's other errors, which are not caught here
            val runtime = e is RuntimeError && e !is TypeError && e !is KeyError && e !is AttributeError && e !is IndexError
            if (e is zipfile.BadZipFile || e is EOFError || e is ValueError || runtime || e is NotImplementedError) {
                throw UpdateError(bad.message!!, cause = e)
            }
            throw e
        }
    }

    // ── the server ────────────────────────────────────────────

    /** One running version: its process, its pipe to us, its last lines. */
    open class Server(s: Settings, version: String, folder: Path, env: Map<String, String>, events: queue.SimpleQueue<Triple<String, Server?, Any?>>) {
        var version = version
        var tail: deque<String> = deque(maxlen = 12)
        var _events = events
        var _stopSeconds = s.stopSeconds
        val process: subprocess.Popen
        var _log: threading.Thread

        init {
            val (r, w) = os.pipe()
            try {
                val who = asUser(s.uid, s.gid)
                process = subprocess.Popen(
                    command(s.program, folder) + s.args, cwd = folder, env = env + ("WAX_LAUNCHER_FD" to str(w)), passFds = listOf(w),
                    stdin = subprocess.DEVNULL, stdout = subprocess.PIPE, stderr = subprocess.STDOUT, startNewSession = true,
                    user = who["user"] as Int?, group = who["group"] as Int?, extraGroups = who["extra_groups"]?.let { (it as List<*>).map { g -> g as Int } },
                )
            } catch (e: Throwable) {
                os.close(r)
                throw e
            } finally {
                os.close(w)
            }
            _log = threading.Thread(target = { _copyLog() }, daemon = true)
            _log.start()
            threading.Thread(target = { _requests(r) }, daemon = true).start()
            threading.Thread(target = { _wait() }, daemon = true).start()
        }

        open fun _copyLog() {
            for (line in process.stdout) {
                sys.stdout.buffer.write(line)
                sys.stdout.buffer.flush()
                val text = line.decode("utf-8", "replace").strip()
                if (text.isNotEmpty()) {
                    tail.add(text.cut(0, 200))
                }
            }
        }

        /** Lines of at most MAX_LINE bytes; what is longer is skipped to its end. */
        open fun _requests(fd: Int) {
            var line = b(""); var skipping = false
            with_(os.fdopen(fd, "rb", buffering = 0)) { pipe ->
                while (true) {
                    val chunk = pipe.read1(4096)  // one call of the system, as Python's read of a file without buffer
                    if (chunk.isEmpty()) break
                    for (part in chunk.splitlines(keepends = true)) {
                        line = if (skipping) b("") else line + part
                        if (len(line) > MAX_LINE) {
                            line = b(""); skipping = true
                            _events.put(Triple("request", this, b("")))
                        }
                        if (part.endsWith(b("\n"))) {
                            if (!skipping) {
                                _events.put(Triple("request", this, line.strip()))
                            }
                            line = b(""); skipping = false
                        }
                    }
                }
            }
        }

        open fun _wait() {
            process.wait()
            _log.join(timeout = 2)  // its last words
            _events.put(Triple("ended", this, null))
        }

        open fun stop() {
            if (process.poll() == null) {
                process.terminate()
                try {
                    process.wait(_stopSeconds)
                } catch (e: subprocess.TimeoutExpired) {
                    // nothing
                }
            }
            sweep()
            _log.join(timeout = 0.5)  // Not as Python: its last lines are in the log, and in `tail`, before we go on or end
        }

        /** What is left of it: the ffmpegs it had started, whose parent we become (we are the container's first process). */
        open fun sweep() {
            val pid = process.pid
            try {
                os.killpg(pid, signal.SIGKILL)
            } catch (e: Exception) { if (e !is ProcessLookupError && e !is PermissionError) throw e
                // nothing
            }
            // Not as Python: nothing is waited for without an end. What the system itself holds (a share that went away) is left to it
            val end = time.monotonic() + 1
            try {
                process.wait(timeout = 1)
            } catch (e: subprocess.TimeoutExpired) {
                // nothing
            }
            try {
                while (time.monotonic() < end) {
                    if (os.waitpid(-pid, WNOHANG).first == 0) {
                        time.sleep(0.02)
                    }
                }
            } catch (e: ChildProcessError) {
                // nothing
            }
        }
    }

    val WNOHANG = 1  // waitpid looks, and does not wait

    /** subprocess options to run as that user, when we may. */
    fun asUser(uid: Int, gid: Int): Dict {
        return if (os.getuid() == 0) dictOf("user" to uid, "group" to gid, "extra_groups" to listOf<Int>()) else dictOf()
    }

    /** Whether a start failed for what the program is (not there, may not be run, no program here, a library of it), and not for what the machine
     * lacks at this moment: ENOENT, ENOEXEC, EACCES, ENOTDIR, ELIBBAD. */
    fun cannotRun(e: OSError): Boolean = e.errno in listOf(errno.ENOENT, 8, errno.EACCES, errno.ENOTDIR, 80)

    // ── the launcher ──────────────────────────────────────────

    class Launcher(s: Settings) {
        var s = s
        var events = queue.SimpleQueue<Triple<String, Server?, Any?>>()
        @Volatile var server: Server? = null
        @Volatile var state: Dict = sharedMap<String, Any?>()
        var _lock = threading.Lock()  // the state: the preparing thread writes its steps
        @Volatile var _preparing = false
        var _deadline = 0.0
        @Volatile var _answered = false
        @Volatile var _stopping = false
        var off = _whyOff()

        // the folders

        /** '' when updates are possible, else why the image's own code runs, and only that. */
        fun _whyOff(): String {
            if (parse(s.image) == null) {
                return "not_release"
            }
            if (s.uid == 0) {
                return "root"  // nothing would separate the app from the code
            }
            if (s.keys.glob("release-key*.pub").toList().isEmpty()) {  // Not as Python: no `openssl` is needed
                return "no_key"
            }
            val me = os.getuid()
            try {
                s.code.mkdir(existOk = true)
                os.chown(s.code, me, -1)
                s.code.chmod("755".toInt(8))
                val st = s.code.stat()
                if (st.stUid != me || st.stMode and "022".toInt(8) != 0) {
                    return "code_folder"
                }
                _versions.mkdir(existOk = true)
                _emptyIncoming()
            } catch (e: OSError) {
                return "code_folder"
            }
            return ""
        }

        val _versions: Path get() {
            return s.code / "versions"
        }

        val _incoming: Path get() {
            return s.code / "incoming"
        }

        fun _emptyIncoming() {
            shutil.rmtree(_incoming, ignoreErrors = true)
            _incoming.mkdir()
        }

        fun folder(version: String): Path {
            return if (version == s.image) s.app else _versions / version
        }

        fun available(version: Any?): Boolean {
            if (version == s.image) {
                return true
            }
            if (parse(version) == null || !whole(s.keys, folder(version as String), version, s.runtime, s.program)) {
                return false
            }
            return s.program.endsWith(".py") || (folder(version) / s.program).stat().stMode and "101".toInt(8) == "101".toInt(8)  // root and others
        }

        /** The current version and the one before stay. */
        fun _prune() {
            for (p in _versions.iterdir()) {
                if (p.name !in listOf(state["current"], state["previous"])) {
                    shutil.rmtree(p, ignoreErrors = true)
                }
            }
        }

        // the state: written by us alone, read by the app

        fun _load(): Dict {
            val d: Any?
            try {
                d = json.loads((s.code / "state.json").readText())
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
                return dictOf()
            }
            @Suppress("UNCHECKED_CAST")
            return if (d is Map<*, *>) d as Dict else dictOf()
        }

        /** False when it could not be written (a full disk): what runs goes on running, and is what the next start finds. */
        fun save(vararg changes: Pair<String, Any?>): Boolean {
            return _lock.hold {
                state.putAll(changes)
                val tmp = s.code / "state.tmp"
                try {
                    with_(open(tmp, "w")) { f ->
                        json.dump(state, f, indent = 2)
                        f.flush()
                        os.fsync(f.fileno())
                    }
                    tmp.chmod("644".toInt(8))
                    tmp.replace(s.code / "state.json")
                    _sync(s.code)
                    true
                } catch (e: OSError) {
                    say("state.json could not be written: ${str(e)}")
                    false
                }
            }
        }

        fun _result(outcome: Any?, old: Any?, new: Any?, message: String, log: Iterable<Any?> = listOf()): Dict {
            say(message)
            return dictOf("outcome" to outcome, "from" to old, "to" to new, "message" to message, "at" to time.time(), "log" to log.toMutableList())
        }

        // what runs

        /** The version to start, at the container's start. */
        fun choose(): String {
            val image = s.image
            if (off.isNotEmpty()) {
                return image
            }
            state = sharedMap(*_load().pairs)
            val current = state["current"].let { if (truthy(it)) it else "" }; val previous = state["previous"].let { if (truthy(it)) it else "" }
            if (state["image"] != image || !truthy(current)) {
                // the first start, or the owner changed the image's number: what they asked for last
                val keep = if (current != image && available(current)) current else ""
                save("image" to image, "current" to image, "previous" to keep, "trial" to null, "step" to null)
                return image
            }
            val trial = state["trial"]
            save("step" to null)
            if (truthy(trial)) {
                @Suppress("UNCHECKED_CAST")
                val t = trial as Dict
                if ((t.getValue("tries") as Number).toDouble() >= 2) {
                    return _giveUp(t, "it did not start twice")
                }
                save("trial" to dictOf(*t.pairs, "tries" to int(t.getValue("tries")) + 1))
            }
            if (available(current)) {
                return current as String
            }
            val back = if (truthy(previous) && previous != current && available(previous)) previous as String else image
            save(
                "current" to back, "previous" to "", "trial" to null,
                "result" to _result("repaired", current, back, "The files of ${s(current)} were damaged, so $back runs. Your data was not touched."),
            )
            return back
        }

        fun _env(version: String): Map<String, String> {
            val ours = mapOf("STATE" to str(s.code / "state.json"), "OFF" to off, "RUNTIME" to str(s.runtime))
            return os.environ.toMap() + ("WAX_VERSION" to version) + ours.map { (k, v) -> "WAX_LAUNCHER_$k" to v }
        }

        fun start(version: String) {
            _answered = false
            _deadline = if (truthy(state["trial"])) time.monotonic() + s.answerSeconds else 0.0
            server = Server(s, version, folder(version), _env(version), events)
        }

        // an update

        fun _fetch(version: String, name: String, limit: Int): ByteArray {
            val url = "${s.releases}/v$version/$name"
            val keep = os.environ.toMap().filterKeys { k -> k.lower() in listOf("path", "https_proxy", "http_proxy", "no_proxy", "ssl_cert_file", "ssl_cert_dir") }
            val r: subprocess.CompletedProcess
            try {
                val who = asUser(NOBODY, NOBODY)
                val ours = if (s.program.endsWith(".py")) listOf(sys.executable, "-I", str(Path(__file__).resolve())) else listOf(sys.executable)
                r = subprocess.run(
                    ours + listOf("--fetch", url, str(limit)), stdin = subprocess.DEVNULL, captureOutput = true,
                    timeout = s.fetchSeconds, cwd = "/", env = keep, check = false,
                    user = who["user"] as Int?, group = who["group"] as Int?, extraGroups = who["extra_groups"]?.let { (it as List<*>).map { g -> g as Int } },
                )
            } catch (e: subprocess.TimeoutExpired) {
                throw UpdateError("$version took too long to download. Nothing was changed.", cause = e)
            }
            if (r.returncode == 0) {
                return r.stdout
            }
            val why = mapOf(
                3 to "The download of $version was cut short.",
                4 to "The download of $version is bigger than it should be.",
                5 to "$version has no download for Wax Player to update itself.",
            )[r.returncode] ?: "$version could not be downloaded: GitHub did not answer."
            throw UpdateError("$why Nothing was changed.")
        }

        fun _step(state: String, version: String) {
            save("step" to dictOf("state" to state, "to" to version, "at" to time.time()))
        }

        /** Bring a version into versions/, whole and checked, while the server goes on. Nothing there is started before this ends. */
        @Suppress("UNCHECKED_CAST")
        fun prepare(version: String) {
            if (available(version)) {  // still there: an update after going back
                return
            }
            _step("downloading", version)
            _emptyIncoming()
            val new = _incoming / "new"
            new.mkdir()
            (new / "release.json").writeBytes(_fetch(version, "release.json", MAX_LIST))
            (new / "release.json.sig").writeBytes(_fetch(version, "release.json.sig", MAX_SIGNATURE))
            if (!signed(s.keys, new)) {
                throw UpdateError("$version could not be checked: the signature is not Wax Player's. Nothing was changed.")
            }
            val d = readList((new / "release.json").readBytes(), s.program)
            if (d["version"] != version) {
                throw UpdateError("The release $version holds another version. Nothing was changed.")
            }
            if ((d["runtime"] as Number).toDouble() > s.runtime) {
                throw UpdateError("$version needs a new image. Nothing was changed.", "needs_image")
            }
            val archive = _incoming / "download.zip"
            val zip = d["zip"] as Dict
            val data = _fetch(version, "wax-player-$version.zip", int(zip["size"]))
            if (len(data) != int(zip["size"]) || sha256(data) != zip["sha256"]) {
                throw UpdateError("The download is not what the release lists. Nothing was changed.")
            }
            archive.writeBytes(data)
            _step("checking", version)
            unpack(archive, d["files"] as Dict, new)
            rehearse(version, new)
            if (!whole(s.keys, new, version, s.runtime, s.program)) {
                throw UpdateError("$version could not be written. Nothing was changed.")
            }
            for (p in listOf(new / "release.json", new / "release.json.sig") + new.rglob("*").filter { p -> p.isDir() }.toList() + listOf(new)) {
                _sync(p)
            }
            val target = _versions / version
            shutil.rmtree(target, ignoreErrors = true)
            new.rename(target)
            _sync(_versions)
            _emptyIncoming()
        }

        /** `server.py --version` with an empty data folder, as the app's user: it loads every module. */
        fun rehearse(version: String, folder: Path) {
            var out = ""
            with_(tempfile.TemporaryDirectory(prefix = "wax-rehearsal-")) { data ->
                if (os.getuid() == 0) {
                    os.chown(data, s.uid, s.gid)
                }
                val env = (_env(version) + mapOf("DATA_DIR" to data, "PYTHONDONTWRITEBYTECODE" to "1")).toMutableMap()
                env.remove("BACKUP_DIR")
                try {
                    val who = asUser(s.uid, s.gid)
                    val r = subprocess.run(
                        command(s.program, folder) + "--version", cwd = folder, env = env, stdin = subprocess.DEVNULL,
                        stdout = subprocess.PIPE, stderr = subprocess.STDOUT, timeout = 60, check = false,
                        user = who["user"] as Int?, group = who["group"] as Int?, extraGroups = who["extra_groups"]?.let { (it as List<*>).map { g -> g as Int } },
                    )
                    out = r.stdout.decode("utf-8", "replace").strip()
                    if (r.returncode == 0 && "wax-player $version" in out) {
                        return
                    }
                } catch (e: subprocess.TimeoutExpired) {
                    out = "no answer"
                }
            }
            say("the rehearsal of $version said: ${out.cut(-600)}")
            throw UpdateError("$version does not work on this NAS: it did not pass its rehearsal. Nothing was changed.")
        }

        fun _prepare(version: String) {
            try {
                prepare(version)
                events.put(Triple("prepared", server, version))
            } catch (e: Throwable) {
                if (e is UpdateError) {
                    events.put(Triple("not_prepared", server, Triple(version, str(e), e.outcome)))
                } else if (e !is BaseException) {  // whatever it was, the server goes on
                    val full = e is OSError && e.errno in listOf(errno.ENOSPC, errno.EDQUOT)
                    say("${traceback.typeName(e)}: ${str(e)}")
                    events.put(
                        Triple(
                            "not_prepared",
                            server,
                            Triple(version, "${if (full) "No space is left" else "An error"}: $version was not installed. Nothing was changed.", "failed"),
                        ),
                    )
                } else {
                    throw e
                }
            }
        }

        /** Stop this version, start that one on trial. */
        fun switch(version: String, kind: String) {
            val old = state.getValue("current"); val before = state.toMutableMap()
            say("${s(old)} -> $version")
            val written = save(
                "current" to version, "previous" to old,
                "skipped" to (state["skipped"].let { if (truthy(it)) it as Map<*, *> else dictOf() }).filter { (k, _) -> k != version },
                "trial" to dictOf("version" to version, "from" to old, "before" to state["previous"].let { if (truthy(it)) it else "" }, "tries" to 1, "kind" to kind),
                "step" to dictOf("state" to "starting", "to" to version, "at" to time.time()),
            )
            if (!written) {  // the next start would not know of it: not now
                state = sharedMap(*before.pairs)
                save("step" to null, "result" to _result("failed", old, version, "No space is left to note the change: ${s(old)} stays."))
                return
            }
            server!!.stop()
            if (_stopping) {  // Not as Python: a stop came meanwhile. This one was not started, so that does not count as a try
                save("trial" to dictOf(*_map(state["trial"]).pairs, "tries" to 0))
                return
            }
            start(version)
        }

        /** The version on trial failed: the one before is the current one again. Returns it. */
        fun _giveUp(trial: Dict, why: String, log: Iterable<Any?> = listOf()): String {
            val new = trial.getValue("version") as String; val old = trial.getValue("from")
            val back = if (available(old)) old as String else s.image
            val message = "$new did not start: $why. Back on $back, nothing was lost."
            val before = trial["before"].let { if (truthy(it)) it else "" }
            save(
                "current" to back, "previous" to (if (before !in listOf(back, new) && available(before)) before else ""), "trial" to null, "step" to null,
                "skipped" to dictOf(*_map(state["skipped"]).pairs, new to "failed"), "result" to _result("rolled_back", old, new, message, log),
            )
            return back
        }

        /** Python's `x or {}` of a dict. */
        @Suppress("UNCHECKED_CAST")
        fun _map(x: Any?): Dict = if (truthy(x)) x as Dict else dictOf()

        /** The version on trial said it listens: does it answer, with its own number? */
        fun _probe(server: Server, port: Int) {
            val opener = urllib.request.buildOpener(urllib.request.ProxyHandler(mapOf()))
            while (this.server === server && server.process.poll() == null) {
                try {
                    with_(opener.open("http://127.0.0.1:$port/api/status", timeout = 10)) { r ->
                        val answer = json.loads(r.read(1024 * 1024)) as? Map<*, *> ?: throw AttributeError("no attribute 'get'")
                        if (answer["version"] == server.version) {
                            events.put(Triple("answered", server, null))
                            return
                        }
                    }
                } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is AttributeError) throw e
                    // nothing
                }
                time.sleep(1.0)
            }
        }

        // what happens

        fun request(server: Server, line: ByteArray) {
            val m = REQUEST_RE.fullmatch(line)
            if (m == null) {
                say("a request was not understood, and refused")
                return
            }
            if (m[3] != null) {
                val port = int(m[4]!!.decode())
                if (truthy(state["trial"]) && !_answered && 0 < port && port < 65536) {
                    threading.Thread(target = { _probe(server, port) }, daemon = true).start()
                }
                return
            }
            val kind = m[1]!!.decode(); val version = m[2]!!.decode()
            val current = if ("current" in state) state["current"] else ""
            if (off.isNotEmpty() || _preparing || truthy(state["trial"])) {
                say("$kind refused: ${if (off.isNotEmpty()) "updates are off" else "another one is under way"}")
            } else if (kind == "back" && version == state["previous"] && version != current) {
                if (available(version)) {
                    switch(version, "back")
                } else {
                    save("previous" to "", "result" to _result("failed", current, version, "The files of $version are damaged: ${s(current)} stays."))
                }
            } else if (kind == "update" && newer(version, current)) {
                _preparing = true
                save("result" to null)  // the last update's: this one gets its own
                _step("downloading", version)
                threading.Thread(target = { _prepare(version) }, daemon = true).start()
            } else {
                say("$kind refused: not a newer version, nor the one before")
            }
        }

        /** One event. Returns the exit code when the container is to end. */
        @Suppress("UNCHECKED_CAST")
        fun handle(what: String, server: Server?, value: Any?): Int? {
            if (what == "stop") {
                _stopping = true
                val t = state["trial"]
                if (truthy(t) && _answered) {
                    // Not as Python: it ran, and was stopped from outside. Two restarts within two minutes each are no reason to take it back
                    save("trial" to dictOf(*_map(t).pairs, "tries" to 0))
                }
                this.server!!.stop()
                return 0
            }
            if (what in listOf("prepared", "not_prepared")) {
                _preparing = false
                if (what == "prepared") {
                    switch(value as String, "update")
                } else {
                    val (version, message, outcome) = value as Triple<String, String, String>
                    save("step" to null, "result" to _result(outcome, state.getValue("current"), version, message))
                }
                return null
            }
            if (server !== this.server) {
                return null  // the last words of a version that was stopped
            }
            val trial = state["trial"]
            if (what == "request") {
                request(server!!, value as ByteArray)
            } else if (what == "answered" && truthy(trial)) {
                val t = trial as Dict
                _answered = true
                _deadline = time.monotonic() + s.settleSeconds
                val old = t.getValue("from"); val new = t.getValue("version"); val back = t.getValue("kind") == "back"
                val message = if (back) "Went back from ${s(old)} to ${s(new)}." else "Updated from ${s(old)} to ${s(new)}."
                val skipped = dictOf(*_map(state["skipped"]).pairs, *(if (back) dictOf(old as String to "left") else dictOf()).pairs)
                save("step" to null, "skipped" to skipped, "result" to _result(if (back) "went_back" else "updated", old, new, message))
            } else if (what == "ended") {
                server!!.sweep()
                if (truthy(trial)) {
                    _back(trial as Dict, "it ended by itself")
                } else {
                    val code = server.process.returncode!!
                    return if (code >= 0) code else 128 - code
                }
            } else if (what == "late") {
                if (truthy(trial) && _answered) {
                    save("trial" to null)
                    _prune()
                    _deadline = 0.0
                } else if (truthy(trial)) {
                    _back(trial as Dict, "it did not answer within ${round(s.answerSeconds / 60)} minutes")
                }
            }
            return null
        }

        fun _back(trial: Dict, why: String) {
            server!!.stop()
            val back = _giveUp(trial, why, server!!.tail)
            if (!_stopping) {  // Not as Python: a stop that came meanwhile is not answered with another start
                start(back)
            }
        }

        fun run(): Int {
            for (sig in listOf(signal.SIGTERM, signal.SIGINT)) {
                signal.signal(sig, { _, _ -> _stopping = true; events.put(Triple("stop", null, null)) })
            }
            val version = choose()
            if (off.isNotEmpty()) {
                say("the image's code runs, $version; updates from the page are off ($off)")
            } else {
                say("starting $version" + (if (version == s.image) "" else " (image ${s.image})"))
            }
            // Not as Python: what is started is the version's own file, so one that cannot be started gives way to the image's
            try {
                start(version)
            } catch (e: OSError) {
                if (version == s.image || !cannotRun(e)) throw e  // else Docker starts us again, and the same version
                save(
                    "current" to s.image, "previous" to "", "trial" to null, "step" to null,
                    "result" to _result("repaired", version, s.image, "$version could not be started, so ${s.image} runs. Your data was not touched."),
                )
                start(s.image)
            }
            while (true) {
                var event: Triple<String, Server?, Any?>
                // Not as Python: never more than a second at once, so that a stop is not missed in the moment before the waiting begins
                try {
                    event = events.get(timeout = if (_deadline != 0.0) minOf(1.0, maxOf(0.0, _deadline - time.monotonic())) else 1.0)
                } catch (e: queue.Empty) {
                    if (_stopping) {
                        event = Triple("stop", null, null)
                    } else if (_deadline != 0.0 && time.monotonic() >= _deadline) {
                        event = Triple("late", server, null)
                    } else {
                        continue
                    }
                }
                val code = handle(event.first, event.second, event.third)
                if (code != null) {
                    return code
                }
            }
        }
    }

    /** Not as Python, where the image has a line of it: whether the server answers, for Docker. 0: it does. */
    fun healthy(port: String): Int {
        try {
            with_(urllib.request.buildOpener(urllib.request.ProxyHandler(mapOf())).open("http://127.0.0.1:$port/api/status", timeout = 4)) { r ->
                return if (r.status == 200) 0 else 1
            }
        } catch (e: Exception) {
            return 1
        }
        return 1
    }

    fun main(argv: List<String>): Int {
        if (argv.cut(0, 1) == listOf("--fetch")) {
            return fetchMain(argv[1], int(argv[2]))
        }
        if (argv == listOf("--healthy")) {
            return healthy(os.environ.get("HTTP_PORT").let { if (it.isNullOrEmpty()) "8780" else it })
        }
        os.umask("022".toInt(8))  // the app reads what is written here
        if (!(HERE / "runtime.json").exists()) {
            say("runtime.json is not beside the program, in $HERE: nothing is started")
            return 1
        }
        @Suppress("UNCHECKED_CAST")
        val offers = json.loads((HERE / "runtime.json").readText()) as Dict
        return Launcher(Settings(
            uid = int(argv[0]), gid = int(argv[1]), args = argv.cut(2),
            image = os.environ.get("WAX_VERSION").let { if (it.isNullOrEmpty()) "dev" else it }, runtime = int(offers.getValue("runtime")),
            program = str(offers["program"] ?: "server.py"),
            releases = (os.environ.get("WAX_RELEASES_URL") ?: RELEASES).rstrip("/"),  // for the tests: what comes from there must be signed all the same
            settleSeconds = os.environ.get("WAX_TRIAL_SECONDS").let { if (it.isNullOrEmpty()) 120.0 else float(it) },
        )).run()
    }
}

fun main(args: Array<String>) = sys.main(args) { sys.exit(launcher.main(sys.argv.cut(1))) }
