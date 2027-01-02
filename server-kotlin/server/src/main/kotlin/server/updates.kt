package server

import base.*
import base.datetime.datetime

/** New versions (Settings > Updates, docs/history/app-update.md and docs/self-update.md).
 *
 * The check: once a day, and when Settings is opened (at most every 10 minutes, for all pages together), GitHub's latest release of
 * wax-player (one request, `User-Agent: wax-player`, the last ETag; nothing about the owner or the library). Its tag is used, only as
 * vX.Y.Z, and its text, only as plain text (server/releasenotes.py); the release page's address is made here. Then, for a newer one, its
 * signed release.json: what image it needs (Base), and what kind of release it is (docs/auto-update.md). Never in offline mode
 * (METADATA_ONLINE), never with the switch off (settings.json "update_check"; UPDATE_CHECK=0 in the environment locks it off).
 *
 * The update, in the Docker image: the page (LAN only, confirmed) asks for the latest release, or for the version before. This tells the
 * launcher (server/launch.py), which downloads it, checks its signature, restarts into it, and goes back when it does not start. What it
 * is doing and how it went come from its state file.
 *
 * Not as Python: a server whose container has WAX_RELEASES_URL takes its versions from there, and never asks GitHub (`OWN`). */
object updates {
    val REPO = "eboudrant/wax-player"
    var API = "https://api.github.com"
    val RELEASES = "https://github.com/$REPO/releases"
    /** Where the launcher of this container takes its versions from, when its project file says another place than GitHub; "" else. The check then asks for
     * latest.json there (the words of GitHub's answer: tag_name, published_at, body), each hour, offline too and whatever UPDATE_CHECK says: that is about
     * the releases for everybody. Never from data/.env: the launcher does not know that file either. */
    var OWN = _own()
    var DOWNLOADS = OWN or { "$RELEASES/download" }  // as the launcher's (another one for the tests)
    val USER_AGENT = "wax-player"  // nothing else: no version, no address
    val TIMEOUT = 10.0
    val CHECK_EVERY = 24 * 3600
    val RETRY_ERROR = 6 * 3600  // after a failed check
    val OWN_EVERY = 3600 - 60  // the check's thread looks each hour
    val MAX_NOTES = 64 * 1024  // of a release's text
    val FIRST_DELAY = 60  // after the start, before the first check
    val CHECK_NOW_GAP = 20  // "Check now" at most this often
    val OPENED_GAP = 10 * 60  // and when Settings is opened: whoever opens it, one check in this time, a failed one too
    val ASKED_SECONDS = 30  // between a request and the launcher's first answer
    val OLD_TASK_HOURS = 36  // 0.9.4 and 0.9.5 were updated by a task on the NAS, which says once a day that it runs
    val IMAGE_BUILT = Path("/etc/wax-image-built")  // when the image's packages were installed (Dockerfile)
    val VERSION_RE = re.compile("""v?(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
    val BASE_RE = re.compile("""20\d\d\.\d{1,2}""")
    var STARTED = time.time()

    val _lock = threading.Lock()
    @Volatile var _lastForce = 0.0
    @Volatile var _asked: Dict? = null  // {"to", "at"}: what the launcher was just asked for

    class UpdateError(message: String, status: Int = 400) : Exception(
            message) {
        var status = status
    }

    fun _own(): String {
        return if ("WAX_RELEASES_URL" in config._fromEnvFile) "" else os.environ.get("WAX_RELEASES_URL", "").strip().rstrip("/")
    }

    /** (0, 9, 4) for "0.9.4" or "v0.9.4"; None for anything else ("dev", "main-<sha>", "latest", "0.9.4; rm"). */
    fun parse(version: Any?): Triple<Int, Int, Int>? {
        val m = if (version is String) VERSION_RE.fullmatch(version) else null
        return if (m != null) m.groups().map { x -> int(x) }.let { (a, b, c) -> Triple(a, b, c) } else null
    }

    fun plain(version: String): String {
        val v = parse(version)
        return if (v != null) ".".join(v.toList().map { str(it) }) else ""
    }

    /** a is a later release than b (both X.Y.Z). */
    fun newer(a: String, b: String): Boolean {
        val pa = parse(a); val pb = parse(b)
        return pa != null && pb != null && compareValuesBy(pa, pb, { it.first }, { it.second }, { it.third }) > 0
    }

    fun releaseUrl(version: String): String {
        return if (truthy(parse(version))) "${s(RELEASES)}/tag/v${plain(version)}" else RELEASES
    }

    fun inDocker(): Boolean {
        return Path("/.dockerenv").exists()
    }

    // ── the check ─────────────────────────────────────────────

    fun _cacheFile(): Path {
        return config.DATA_DIR / "update-check.json"
    }

    fun _cache(): Dict {
        var d: Any? = null
        try {
            d = json.loads(_cacheFile().readText())
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return dictOf()
        }
        return d as? Dict ?: dictOf()
    }

    fun _saveCache(d: Dict) {
        val f = _cacheFile()
        val tmp = f.withSuffix(".tmp")
        tmp.writeText(json.dumps(d, indent = 2))
        tmp.replace(f)
    }

    /** UPDATE_CHECK=0 in the environment (or data/.env): off, and the switch cannot turn it on. */
    fun locked(): Boolean {
        return OWN.isEmpty() && os.environ.get("UPDATE_CHECK", "").strip().lower() in listOf("0", "false", "no", "off")
    }

    fun switchOn(): Boolean {
        return !locked() && renderers.loadSettings().get("update_check", true) != false
    }

    /** New versions may be asked for: online, and the switch on. */
    fun enabled(): Boolean {
        return !_offline() && switchOn()
    }

    /** Nobody may be asked for new versions. */
    fun _offline(): Boolean {
        return !config.METADATA_ONLINE && OWN.isEmpty()
    }

    fun setSwitch(on: Boolean) {
        if (locked()) {
            throw UpdateError("UPDATE_CHECK=0 is set for this server: the check stays off")
        }
        renderers.saveSettings("update_check" to on)
        if (on) {
            threading.Thread(target = { check() }, daemon = true).start()
        }
    }

    /** GitHub's latest release: (status, the answer, its ETag). 304 when it did not change. */
    fun _ask(etag: String): Triple<Int, Dict, String> {
        val req = urllib.request.Request(
            if (OWN.isNotEmpty()) "$OWN/latest.json" else "$API/repos/$REPO/releases/latest", headers =
            dictOf("User-Agent" to USER_AGENT, "Accept" to "application/vnd.github+json", *(if (etag.isNotEmpty()) dictOf("If-None-Match" to etag) else dictOf()).pairs),
        )
        try {
            val (status, headers, got) = fetching.ask(req, timeout = TIMEOUT, most = 256 * 1024L, own = OWN)
            val body = fetching.parsed(got or { b("{}") })
            return Triple(status, body as? Dict ?: dictOf(), headers.get("ETag", ""))
        } catch (e: urllib.error.HTTPError) {
            if (e.code == 304) {
                return Triple(304, dictOf(), etag)
            }
            throw e
        }
    }

    fun _download(version: String, name: String, limit: Int): ByteArray {
        val req = urllib.request.Request("${s(DOWNLOADS)}/v$version/$name", headers = dictOf("User-Agent" to USER_AGENT))
        return fetching.ask(req, timeout = TIMEOUT, most = limit.toLong(), own = OWN).third
    }

    /** What a release says of itself (release.json), None when not known. "runtime": the image it needs (Base), 0 when it cannot be taken
     * from the page at all. "base": that image's name. "signed": the rest can be relied on. "urgent". "manual_since": its last large change,
     * '' when it does not say. The launcher reads it all again before it installs anything. */
    fun about(version: String): Dict? {
        val d: Dict
        val n: Any?
        val signed: Boolean
        try {
            val raw = _download(version, "release.json", 256 * 1024)
            d = json.loads(raw) as Dict
            n = d["runtime"]
            if (n !is Int || n < 1) {
                return null
            }
            signed = d["version"] == version && launch.signed(raw, _download(version, "release.json.sig", 4096))
        } catch (e: urllib.error.HTTPError) {
            return if (e.code == 404) dictOf("runtime" to 0, "base" to "", "signed" to false, "urgent" to false, "manual_since" to "") else null
        } catch (e: Exception) { if (e !is OSError && e !is http.client.HTTPException && e !is ValueError && e !is KeyError && e !is TypeError && e !is AttributeError) throw e
            return null
        }
        val since = if (signed) plain(d["manual_since"] as? String ?: "") else ""
        val base = if (signed && (d["base"] is String) && truthy(BASE_RE.fullmatch(d["base"] as String))) d["base"] else ""
        return dictOf("runtime" to n, "base" to base, "signed" to signed, "urgent" to (signed && d["urgent"] == true), "manual_since" to since)
    }

    fun _published(value: Any?): Double {
        if (value !is String) {
            return 0.0
        }
        try {
            return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
        } catch (e: ValueError) {
            return 0.0
        }
    }

    /** Ask GitHub when the last check is a day old (6 hours after a failure) or `older_than` seconds, now when forced, or once after a start on a version
     * later than the latest one known (a new image): that check is out of date. Returns the cache. */
    fun check(force: Boolean = false, olderThan: Double? = null): Dict {
        _lock.hold {
            val d = _cache()
            if (!enabled()) {
                return d
            }
            val now = time.time()
            val every = if (olderThan != null) olderThan else if (OWN.isNotEmpty()) OWN_EVERY else if (truthy(d["error"])) RETRY_ERROR else CHECK_EVERY
            val due = d.num("checked", 0.0) + every.toDouble()
            val outdated = newer(config.VERSION, d["latest"] as? String ?: "") && d.num("checked", 0.0) < STARTED
            if (!force && !outdated && d.num("checked", 0.0) <= now && now < due) {  // a check later than now: the clock was wrong
                return d
            }
            try {
                val (status, body, etag) = _ask(if (truthy(d["latest"]) && "notes" in d) d["etag"] as? String ?: "" else "")
                if (status != 304) {
                    val latest = plain(str(body.get("tag_name", "")))
                    if (latest.isEmpty()) {
                        throw ValueError("the latest release has no version number")
                    }
                    if (latest != d["latest"]) {
                        d["about"] = null
                    }
                    d.putAll(dictOf("latest" to latest, "published" to _published(body["published_at"]), "etag" to etag, "notes" to str(body["body"] or { "" }).cut(0, MAX_NOTES)))
                }
                if (!truthy(d["about"]) && launch.present() && newer(d.str("latest"), config.VERSION)) {
                    d["about"] = about(d.str("latest"))
                }
                d.putAll(dictOf("checked" to now, "error" to ""))
            } catch (e: Exception) { if (e !is OSError && e !is http.client.HTTPException && e !is ValueError) throw e  // an answer cut short is not an OSError
                val reason = if (e is urllib.error.URLError) e.reason else ""
                d.putAll(dictOf("checked" to now, "error" to str(if (truthy(reason)) reason else e).cut(0, 200)))
                print("  new versions: ${if (OWN.isEmpty()) "GitHub" else "the place of this server's own versions"} did not answer (${s(d["error"])}), again later", flush = true)
            }
            _saveCache(d)
            return d
        }
    }

    fun checkNow(): Dict {
        if (!enabled()) {
            throw UpdateError(if (!_offline()) "the check is off" else "offline mode: Wax Player does not go online")
        }
        if (0.0 <= time.time() - _lastForce && time.time() - _lastForce < CHECK_NOW_GAP) {
            return _cache()
        }
        _lastForce = time.time()
        return check(force = true)
    }

    /** Somebody looks at the settings: what they say about new versions is fresh. Quiet: with the check off nothing is asked. */
    fun settingsOpened(): Dict {
        return check(olderThan = OPENED_GAP.toDouble())
    }

    fun startBackground() {
        fun loop() {
            time.sleep(FIRST_DELAY)
            while (true) {
                try {
                    check()
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  new versions: ${s(e)}", flush = true)
                }
                time.sleep(3600.0)  // check() itself waits for the day to pass
            }
        }

        threading.Thread(target = { loop() }, daemon = true, name = "update-check").start()
    }

    // ── the launcher ──────────────────────────────────────────

    fun _text(value: Any?, limit: Int = 300): String {
        return if (value is String || value is Number || value is Boolean) str(value).cut(0, limit) else ""
    }

    fun _num(value: Any?): Double {
        return if ((value is Number) && value !is Boolean) float(value) else 0.0
    }

    /** What the launcher is doing: asked, downloading, checking, starting. */
    fun _step(state: Dict): Dict? {
        val s = state["step"]
        if (s is Map<*, *>) {
            _asked = null
            return dictOf("state" to _text(s["state"], 20), "to" to plain(_text(s["to"], 20)), "at" to _num(s["at"]))
        }
        if (!_asked.isNullOrEmpty()) {
            val r = state["result"] or { dictOf() }
            if (time.time() - _asked!!.num("at") > ASKED_SECONDS || _num((r as? Map<*, *> ?: throw AttributeError("no attribute 'get'"))["at"]) >= _asked!!.num("at")) {
                _asked = null
            }
        }
        return if (!_asked.isNullOrEmpty()) dictOf("state" to "asked", *_asked!!.pairs) else null
    }

    /** How the last update went. */
    fun _result(state: Dict): Dict? {
        val r = state["result"]
        if (r !is Map<*, *>) {
            return null
        }
        val log = r["log"] as? List<Any?> ?: listOf()
        return dictOf(
            "from" to plain(_text(r["from"], 20)),
            "to" to plain(_text(r["to"], 20)),
            "outcome" to _text(r["outcome"], 20),
            "message" to versions.namesIn(_text(r["message"], 400)),
            "at" to _num(r["at"]),
            "log" to log.cut(-12).map { line -> _text(line, 200) },
        )
    }

    /** The update task of 0.9.4 still runs on the NAS: it can be deleted. */
    fun _oldTask(): Boolean {
        val f = config.DATA_DIR / "update-nas" / "agent.json"
        try {
            if (f.isSymlink() || !f.isFile() || f.stat().stSize > 4096) {
                return false
            }
            return time.time() - _num((json.loads(f.readText()) as? Map<*, *> ?: throw AttributeError("no attribute 'get'"))["seen"]) < OLD_TASK_HOURS * 3600
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is AttributeError) throw e
            return false
        }
    }

    fun _imageBuilt(): Double {
        try {
            return float(long(IMAGE_BUILT.readText().cut(0, 20)))
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return 0.0
        }
    }

    fun _askLauncher(kind: String, version: String): Dict {
        _asked = dictOf("to" to version, "at" to time.time())
        if (!launch.tell("$kind $version")) {
            _asked = null
            throw UpdateError("the launcher does not answer: restart the container", 409)
        }
        return public()
    }

    fun _checkRequest(version: String, confirm: String): String {
        var version = version
        version = str(version).strip()
        if (!truthy(parse(version)) || version != plain(version)) {
            throw UpdateError("not a version number")
        }
        if (str(confirm).strip() != version) {
            throw UpdateError("confirm with the version, $version")
        }
        if (!launch.present() || launch.off().isNotEmpty()) {
            throw UpdateError("this server cannot update itself: update it the way it was installed", 409)
        }
        return version
    }

    /** The page's Update button: only the latest release found, newer than this one, and one this image can run. */
    fun requestUpdate(version: String, confirm: String): Dict {
        var version = version
        version = _checkRequest(version, confirm)
        if (_offline()) {
            throw UpdateError("offline mode: Wax Player does not go online", 409)
        }
        val s = public()
        if (version != s.str("latest") || !truthy(s["newer"])) {
            throw UpdateError("only the latest release, when it is newer than this one, can be asked for", 409)
        }
        if (truthy(s["needs_image"])) {
            throw UpdateError("${versions.name(version)} needs ${s(s["needs_base_name"] or { "a new image" })}", 409)
        }
        if (!truthy(s["can_update"])) {
            throw UpdateError("an update is already on its way", 409)
        }
        return _askLauncher("update", version)
    }

    /** The page's Go back button: only the version just before this one. */
    fun requestBack(version: String, confirm: String): Dict {
        var version = version
        version = _checkRequest(version, confirm)
        val s = public()
        if (version != s.str("previous")) {
            throw UpdateError("only the version just before this one is kept", 409)
        }
        if (!truthy(s["can_go_back"])) {
            throw UpdateError("an update is already on its way", 409)
        }
        return _askLauncher("back", version)
    }

    /** What was last read of the latest release (about()), for the page. */
    fun latestAbout(): Dict? {
        val d = _cache().get("about")
        return d as? Dict
    }

    /** The release notes people read, of this version, those before it and a newer one (server/releasenotes.py). */
    fun notes(): Dict {
        val text = _cache().get("notes")
        return releasenotes.public(if (text is String) text else "")
    }

    /** What the page shows (Settings > Updates, the card). */
    fun public(): Dict {
        val d = _cache()
        val current = config.VERSION
        val latest = if (truthy(parse(d["latest"] as? String ?: ""))) d.str("latest", "") else ""
        val state = launch.state()
        val able = launch.present() && launch.off().isEmpty()
        val step = _step(state); val trial = truthy(state["trial"])
        val isNewer = truthy(parse(current)) && newer(latest, current)
        val info: Map<*, *> = (if (isNewer) d["about"] as? Dict else null) ?: dictOf()
        val needs = info["runtime"]
        val needsImage = launch.present() && needs is Int && (needs == 0 || needs > launch.runtime())
        val known = able && enabled() && truthy(parse(current)) && latest.isNotEmpty()
        val runsIt = !isNewer || needs is Int && 0 < needs && needs <= launch.runtime()  // the version that runs is proof enough
        val lastFix = if (able && !needsImage) versions.baseFix(launch.runtime()) else 0  // a new Base has it too
        val baseFix = if (lastFix > launch.fix()) versions.base(launch.runtime(), fix = lastFix) else ""
        val since = plain(info["manual_since"] as? String ?: "")
        val skipped: Map<*, *> = state["skipped"] as? Dict ?: dictOf()
        val previous = if (able) plain(_text(state["previous"], 20)) else ""
        val idle = able && step.isNullOrEmpty() && !trial
        val result = _result(state)
        val large = if (newer(since, current)) since else ""
        val shown = (listOf(current, latest, previous, large, backup.dataFrom, (step ?: dictOf()).get("to", "")) + (if (!result.isNullOrEmpty()) listOf(result["from"], result["to"]) else listOf())).toMutableSet()
        return dictOf(
            "current" to current,
            "names" to shown.map { it as String }.sorted().filter { v -> versions.name(v) != v }.associateWith { v -> versions.name(v) },   // how the page says them: 26.1.0 is app-2026.1
            "release" to truthy(parse(current)),   // a released version: the card is for these only
            "docker" to inDocker(),
            "started" to STARTED,
            "check" to dictOf(
                "on" to switchOn(),
                "locked" to locked(),
                "offline" to _offline(),
                "checked" to _num(d["checked"]),
                "error" to _text(d["error"], 200),
            ),
            "latest" to latest,
            "published" to _num(d["published"]),
            "url" to releaseUrl(latest),
            "releases" to RELEASES,
            "newer" to isNewer,
            "self_update" to able,
            "image" to (if (able) _text(state["image"], 60) else ""),   // the number in the project's file
            "image_built" to _imageBuilt(),
            "base" to (if (able) launch.runtime() else 0),   // the image as a plain count: what it offers the app's code
            "base_name" to (if (able) versions.base(launch.runtime(), fix = launch.fix()) else ""),   // base-2026.1
            "base_fix" to baseFix,   // base-2026.1.1 when this image lacks that fix: to bring by hand, and no update waits for it
            "base_latest" to (known && runsIt && baseFix.isEmpty()),   // the Base the latest release asks for; False also when that is not known
            "needs_base" to (if (needsImage) needs else 0),   // the Base the latest release needs, 0 when it does not say
            "needs_base_name" to (if (needsImage && truthy(needs)) versions.base(needs as Int, _text(info["base"], 10)) else ""),
            "needs_image" to needsImage,   // the latest release
            "large_change" to large,   // the last large change between this version and the latest one
            "skipped" to (if (isNewer) _text(skipped[latest], 20) else ""),   // the latest release: "failed" here, or "left" (went back from it)
            "previous" to previous,
            "data_from" to backup.dataFrom,   // a newer version that used this data before this one
            "trial" to trial,
            "step" to step,
            "result" to result,
            "old_task" to _oldTask(),
            "can_update" to (idle && isNewer && !needsImage && !_offline()),
            "can_go_back" to (idle && previous.isNotEmpty()),
        )
    }
}
