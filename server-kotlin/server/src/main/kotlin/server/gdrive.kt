package server

import base.*

/**
 * wax-player: Google Drive as a backup destination (server/backup.py makes the zip, this module sends it).
 *
 * Connecting: the owner creates a Google API client of type "TVs and Limited Input devices" (a public project cannot
 * ship one) and pastes its id and secret in Settings > Backup; then the OAuth device flow: wax-player shows a code, the
 * owner enters it at google.com/device on any phone or computer, wax-player polls for the tokens. The NAS needs no browser.
 *
 * Scope: drive.file only (and openid email, to show the account): wax-player sees the files it created, nothing else of
 * the Drive. Backups go to a "wax-player backups" folder it creates.
 *
 * The client secret and tokens are kept in data/google-drive.json (mode 0600), never sent to the page, and never in a
 * backup (a restored backup must not bring back another account's tokens). Standard library only (urllib). */
object gdrive {
    // the Google endpoints, moved to a fake server in tests
    var OAUTH = "https://oauth2.googleapis.com"
    var DRIVE = "https://www.googleapis.com/drive/v3"
    var UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    val SCOPE = "https://www.googleapis.com/auth/drive.file openid email"
    val FOLDER_NAME = "wax-player backups"
    val FOLDER_MIME = "application/vnd.google-apps.folder"
    val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"

    val UNREADABLE = "the connection to Google Drive cannot be read (google-drive.json in the data folder), and nothing was changed: try again. " +
        "If it stays so, remove that file and connect again"

    val _lock = threading.Lock()
    var _pending: Dict = sharedMap<String, Any?>()  // the device flow in progress: user_code, verification_url, expires, error
    @Volatile var _pollThread: threading.Thread? = null

    class DriveError(message: String, status: Int = 502) : Exception(
            message) {
        var status = status
    }

    // ── stored credentials ───────────────────────────────────

    fun _file(): Path {
        return config.DATA_DIR / "google-drive.json"
    }

    /** {} when there is none, or to show something, when it cannot be read. `toChange`: what cannot be read is not taken for empty, or it would
     * be written over, and the connection with it. */
    fun _load(toChange: Boolean = false): Dict {
        try {
            return json.loads(_file().readText()) as? Dict ?: throw ValueError("no object")
        } catch (e: FileNotFoundError) {
            return dictOf()
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            if (toChange) {
                throw DriveError(UNREADABLE, 503)
            }
            return dictOf()
        }
    }

    fun _save(d: Dict) {
        val f = _file()
        val tmp = f.withSuffix(".tmp")
        val fd = os.open(tmp, os.O_WRONLY or os.O_CREAT or os.O_TRUNC, "600".toInt(8))
        with_(os.fdopen(fd, "w")) { out ->
            json.dump(d, out, indent = 2)
            out.flush()
            os.fsync(out.fileno())
        }
        os.replace(tmp, f)
    }

    fun setClient(clientId: String, clientSecret: String) {
        var clientId = clientId
        var clientSecret = clientSecret
        val (clientId_, clientSecret_) = Pair(clientId.strip(), clientSecret.strip()); clientId = clientId_; clientSecret = clientSecret_
        if (!clientId.endsWith(".apps.googleusercontent.com") || clientSecret.isEmpty()) {
            throw ValueError("paste the client ID (it ends with .apps.googleusercontent.com) and its secret")
        }
        _lock.hold {
            var d = _load(toChange = true)
            if (d["client_id"] != clientId) {  // another client: its tokens are not ours
                d = dictOf()
                _pending.clear()  // nor is the code that Google gave it
            }
            d.putAll(dictOf("client_id" to clientId, "client_secret" to clientSecret))
            _save(d)
        }
    }

    /** What the page may see: never a secret or a token. The account and the code to type only at home. */
    fun state(atHome: Boolean = true): Dict {
        val d = _load()
        if (!atHome) {
            return dictOf("configured" to (truthy(d["client_id"]) && truthy(d["client_secret"])), "client_id" to "", "connected" to connected(), "account" to "", "pending" to null)
        }
        var p = _pending.toMutableMap()
        if (truthy(p) && p.num("expires", 0.0) < time.time() && !truthy(p["error"])) {
            p = dictOf("error" to "the code expired: connect again")
        }
        return dictOf(
            "configured" to (truthy(d["client_id"]) && truthy(d["client_secret"])),
            "client_id" to d.get("client_id", ""),
            "connected" to truthy(d["refresh_token"]),
            "account" to d.get("email", ""),
            "pending" to (if (truthy(p)) listOf("user_code", "verification_url", "expires", "error").filter { k -> k in p }.associate { k -> k to p[k] } else null),
        )
    }

    fun connected(): Boolean {
        return truthy(_load()["refresh_token"])
    }

    // ── HTTP ─────────────────────────────────────────────────

    /** `into`: most and to, as in fetching.ask. */
    fun _request(
        method: String, url: String, data: Any? = null, headers: Dict? = null, timeout: Double = 60.0, most: Long = fetching.MOST, to: IO? = null,
    ): Triple<Int, ByteArray, Map<String, Any?>> {
        val req = urllib.request.Request(url, data = data, method = method, headers = dictOf("User-Agent" to "wax-player/${s(config.VERSION)}", *(headers or { dictOf() }).pairs))
        try {
            val (status, h, body) = fetching.ask(req, timeout = timeout, follow = false, most = most, to = to)  // what opens the Drive goes to Google only
            return Triple(status, body, h.keys().associateWith { h[it] })
        } catch (e: urllib.error.HTTPError) {
            return Triple(e.code, e.body, e.headers.keys().associateWith { e.headers[it] })
        } catch (e: fetching.TooLong) {
            throw DriveError("Google Drive sent more than it should")
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e  // not reached, or cut part way
            throw DriveError("Google Drive could not be reached: ${s(if (e is urllib.error.URLError) e.reason else e)}")
        }
    }

    fun _form(url: String, fields: Dict, wait: Double = 60.0): Pair<Int, Dict> {
        val (status, body, _) = _request("POST", url, urllib.parse.urlencode(fields).encode(), dictOf("Content-Type" to "application/x-www-form-urlencoded"), wait)
        try {
            return Pair(status, json.loads(body or { b("{}") }) as Dict)
        } catch (e: ValueError) {
            return Pair(status, dictOf())
        }
    }

    /** The account's address from the id_token's payload (received straight from Google over TLS: shown, not trusted). */
    fun _email(idToken: String): String {
        try {
            val part = idToken.split(".")[1]
            return str((json.loads(base64.urlsafeB64decode(part + "=".repeat((-len(part)).mod(4)))) as Dict).get("email", ""))
        } catch (e: Exception) { if (e !is IndexError && e !is ValueError) throw e
            return ""
        }
    }

    // ── the device flow ──────────────────────────────────────

    /** Ask Google for a code to show; a thread polls for the tokens until it is entered, refused or expired. */
    fun startConnect(): Dict {
        val d = _load(toChange = true)
        if (!truthy(d["client_id"])) {
            throw DriveError("add the Google API client first", 409)
        }
        val (status, r) = _form("$OAUTH/device/code", dictOf("client_id" to d["client_id"], "scope" to SCOPE))
        if (status != 200 || "device_code" !in r) {
            throw DriveError("Google refused: ${s(r["error_description"] or { r["error"] or { status } })}", 502)
        }
        _lock.hold {
            if (_load(toChange = true)["client_id"] != d["client_id"]) {
                throw DriveError("the Google API client was changed meanwhile: connect again", 409)
            }
            _pending.clear()
            _pending.putAll(dictOf("user_code" to 
                r["user_code"], "verification_url" to (r["verification_url"] or { r["verification_uri"] or {
                "https://www.google.com/device" } }), "expires" to
                time.time() + nearLong(r.get("expires_in", 1800)), "device_code" to
                r["device_code"], "interval" to maxOf(
                1, nearInt(r.get("interval", 5)))))
        }
        _pollThread = threading.Thread(target = { _poll(r.str("device_code")) }, name = "gdrive-connect", daemon = true)  // one for each code: it ends with it
        _pollThread!!.start()
        return state()
    }

    fun _poll(code: String) {
        while (true) {
            lateinit var p: Dict
            _lock.hold {
                p = _pending.toMutableMap()
                if (p["device_code"] != code || truthy(p["error"])) {
                    return  // a new code was asked for meanwhile, or none is wanted any more
                }
                if (time.time() > p.num("expires")) {
                    _pending.putAll(dictOf("error" to "the code expired: connect again"))
                    return
                }
            }
            time.sleep(p.num("interval"))
            _lock.hold {
                if (_pending["device_code"] != code) {
                    return
                }
            }
            val done: Boolean
            try {
                done = pollOnce()
            } catch (e: DriveError) {
                continue  // not reached this time: the code is good until it expires
            } catch (e: OSError) {
                _lock.hold {
                    if (_pending["device_code"] == code) {
                        _pending.putAll(dictOf("error" to "the sign-in could not be saved: ${s(e)}"))
                    }
                }
                return
            }
            if (done) {
                return
            }
        }
    }

    /** One token request of the device flow; True once connected (or given up: see state()['pending']['error']). */
    fun pollOnce(): Boolean {
        var d = _load(toChange = true)  // before Google is asked: its one answer must find its place
        lateinit var p: Dict
        _lock.hold {
            p = _pending.toMutableMap()
        }
        if (!truthy(p["device_code"])) {
            return true
        }
        val (status, r) = _form(
            "$OAUTH/token",
            dictOf("client_id" to d.get("client_id", ""), "client_secret" to d.get("client_secret", ""), "device_code" to p["device_code"], "grant_type" to DEVICE_GRANT),
        )
        _lock.hold {
            val wanted = eq(_pending["device_code"], p["device_code"])  // not disconnected, no other client and no newer code while Google answered
            if (wanted && status == 200 && truthy(r["refresh_token"])) {
                try {
                    d = _load(toChange = true)  // the same client may have been given a new secret meanwhile
                } catch (e: DriveError) {
                    // as it was read above: Google gives this answer once
                }
                d.putAll(dictOf("refresh_token" to r["refresh_token"], "access_token" to r.get("access_token", ""),
                    "expires" to time.time() + nearLong(r.get("expires_in", 3600)) - 60, "email" to _email(r.str("id_token", "")), "folder_id" to ""))
                _save(d)
                _pending.clear()
                changes += 1
                return true
            }
            val err = r.get("error", "")
            if (wanted && err == "authorization_pending") {
                return false
            }
            if (wanted && err == "slow_down") {
                _pending["interval"] = p.long("interval") + 5
                return false
            }
            if (wanted) {
                _pending.putAll(dictOf("error" to
                    mapOf<Any?, String>("access_denied" to "access was refused on the Google page", "expired_token" to "the code expired: connect again").get(
                        err, "Google: ${s(err or { status })}",
                    )))
                return true
            }
        }
        _revoke(r["refresh_token"])
        return true
    }

    @Volatile var changes = 0  // how often it was connected or disconnected: what was asked before is of another connection

    /** Forget the tokens (and tell Google to revoke them; the backups stay on the Drive). */
    fun disconnect() {
        var token: Any? = null
        _lock.hold {
            val d = _load(toChange = true)
            token = d["refresh_token"]
            for (k in listOf("refresh_token", "access_token", "expires", "email", "folder_id")) {
                d.remove(k)
            }
            _save(d)
            _pending.clear()
            changes += 1
        }
        _revoke(token)
    }

    /** (no lock held) Google is told that it is not wanted any more. */
    fun _revoke(token: Any?) {
        if (truthy(token)) {
            try {
                _form("$OAUTH/revoke", dictOf("token" to token))
            } catch (e: DriveError) {
                // forgotten here anyway
            }
        }
    }

    // ── the Drive API ────────────────────────────────────────

    fun _token(wait: Double = 60.0): String {
        _lock.hold {
            val d = _load(toChange = true)
            if (!truthy(d["refresh_token"])) {
                throw DriveError("Google Drive is not connected", 409)
            }
            if (truthy(d["access_token"]) && d.num("expires", 0.0) > time.time()) {
                return d.str("access_token")
            }
            val (status, r) = _form(
                "$OAUTH/token",
                dictOf("client_id" to d["client_id"], "client_secret" to d["client_secret"], "refresh_token" to d["refresh_token"], "grant_type" to "refresh_token"),
                wait,
            )
            if (status != 200 || !truthy(r["access_token"])) {
                if (r["error"] == "invalid_grant") {  // revoked on the account's side, or a test app's token past 7 days
                    throw DriveError("Google Drive access was revoked or has expired: connect again", 401)
                }
                throw DriveError("Google Drive: ${s(r["error_description"] or { r["error"] or { status } })}")
            }
            d.putAll(dictOf("access_token" to r["access_token"], "expires" to time.time() + nearLong(r.get("expires_in", 3600)) - 60))
            _save(d)
            return d.str("access_token")
        }
    }

    fun _api(
        method: String, url: String, data: Any? = null, headers: Dict? = null, ok: List<Int> = listOf(200), wait: Double = 300.0,
        most: Long = fetching.MOST, to: IO? = null,
    ): Pair<ByteArray, Map<String, Any?>> {
        val (status, body, h) = _request(method, url, data, dictOf("Authorization" to "Bearer ${_token(minOf(wait, 60.0))}", *(headers or { dictOf() }).pairs), timeout = wait, most = most, to = to)
        if (status !in ok) {
            var msg: Any?
            try {
                val said = json.loads(body) as? Dict ?: throw AttributeError("no attribute 'get'")
                val wrong = said.get("error", dictOf()) as? Map<*, *> ?: throw AttributeError("no attribute 'get'")
                msg = if (wrong.containsKey("message")) wrong["message"] else ""
            } catch (e: Exception) { if (e !is ValueError && e !is AttributeError) throw e
                msg = ""
            }
            throw DriveError("Google Drive: ${msg or { "error ${s(status)}" }}")
        }
        return Pair(body, h)
    }

    /** The id of the "wax-player backups" folder, made the first time (drive.file: only a folder wax-player made is found).
     * check: the one known is still there and not in the Drive's trash, where what goes in is deleted with it. */
    fun _folder(check: Boolean = false, wait: Double = 300.0): String {
        var fid: Any? = _load()["folder_id"]
        if (truthy(fid) && check) {
            val seen = json.loads(_api("GET", "$DRIVE/files/${urllib.parse.quote(fid as String)}?fields=id,trashed", ok = listOf(200, 404)).first or { b("{}") }) as Dict
            if (!truthy(seen["id"]) || truthy(seen["trashed"])) {
                fid = ""
            }
        }
        if (truthy(fid)) {
            return fid as String
        }
        val q = urllib.parse.urlencode(dictOf("q" to "name = '$FOLDER_NAME' and mimeType = '$FOLDER_MIME' and trashed = false", "fields" to "files(id)"))
        val found = (json.loads(_api("GET", "$DRIVE/files?$q", wait = wait).first) as Dict).get("files", mutableListOf<Any?>())
        if (truthy(found)) {
            fid = ((found as List<*>)[0] as Map<*, *>)["id"]
        } else {
            val body = json.dumps(dictOf("name" to FOLDER_NAME, "mimeType" to FOLDER_MIME)).encode()
            fid = json.loads(_api("POST", "$DRIVE/files?fields=id", body, dictOf("Content-Type" to "application/json"), wait = wait).first).let { (it as Dict).getValue("id") }
        }
        _lock.hold {
            val d = _load(toChange = true)
            d["folder_id"] = fid
            _save(d)
        }
        return fid as String
    }

    /** A resumable upload in one PUT (no size limit like a multipart one's 5 MB). Not as Python, which reads the whole file first: it is read as it goes out, so that
     * a backup of any size takes the same memory. */
    fun upload(path: Path): Dict {
        val meta = json.dumps(dictOf("name" to path.name, "parents" to mutableListOf(_folder(check = true)))).encode()
        var (_, h) = _api(
            "POST",
            "$UPLOAD/files?uploadType=resumable",
            meta,
            dictOf("Content-Type" to "application/json; charset=UTF-8", "X-Upload-Content-Type" to "application/zip"),
        )
        val location = h["Location"] or { h["location"] }
        if (!truthy(location)) {
            throw DriveError("Google Drive did not start the upload")
        }
        val (body, _) = with_(path.open("rb")) { file ->
            _api("PUT", location as String, file, dictOf("Content-Type" to "application/zip", "Content-Length" to s(path.stat().stSize)), ok = listOf(200, 201))
        }!!
        return json.loads(body) as Dict
    }

    fun listBackups(wait: Double = 300.0): List<Dict> {
        val q = urllib.parse.urlencode(
            dictOf(
                "q" to "'${_folder(wait = wait)}' in parents and trashed = false and name contains 'wax-player-'",
                "fields" to "files(id,name,size,createdTime)",
                "orderBy" to "name desc",
                "pageSize" to 1000,
            ),
        )
        val files = (json.loads(_api("GET", "$DRIVE/files?$q", wait = wait).first) as Dict).get("files", mutableListOf<Any?>()) as List<Any?>
        return files.map { it as Dict }.filter { f -> f.str("name", "").endsWith(".zip") }
    }

    fun delete(fileId: String) {
        _api("DELETE", "$DRIVE/files/${urllib.parse.quote(fileId)}", ok = listOf(200, 204, 404))
    }

    val LARGEST = 4_000_000_000L  // bytes of a backup whose size Google does not say

    /** `size`: as the list says it. */
    fun download(fileId: String, dest: Path, size: Long = LARGEST): Path {
        with_(dest.open("wb")) { out ->
            _api("GET", "$DRIVE/files/${urllib.parse.quote(fileId)}?alt=media", most = size, to = out)
        }
        return dest
    }
}
