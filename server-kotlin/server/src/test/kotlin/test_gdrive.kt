/** Google Drive backups against a pretend Google (OAuth device flow, Drive v3 files, resumable uploads), on localhost. */
package test_gdrive

import base.*
import fake_services.Services
import fake_services.leadsTo
import fake_services.reply
import org.junit.Test
import server.*
import testing.*

val CLIENT = "123-abc.apps.googleusercontent.com"


/** Just enough of oauth2.googleapis.com and the Drive API for wax-player's calls. */
class FakeGoogle : http.server.BaseHTTPRequestHandler() {
    companion object {
        var g: Dict? = null  // the state, set per test
    }

    val g: Dict get() = FakeGoogle.g!!

    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    fun _send(status: Int, body: Any? = null, headers: Map<String, String>? = null) {
        val data = if (body != null) json.dumps(body).encode() else b("")
        sendResponse(status)
        sendHeader("Content-Type", "application/json")
        for ((k, v) in headers ?: mapOf()) {
            sendHeader(k, v)
        }
        sendHeader("Content-Length", str(len(data)))
        endHeaders()
        wfile.write(data)
    }

    fun _body(): ByteArray {
        return rfile.read(int(headers.get("Content-Length") or { 0 }))
    }

    fun _authorized(): Boolean {
        if (headers.get("Authorization") != "Bearer ${s(g["access"])}") {
            _send(401, dictOf("error" to dictOf("message" to "Invalid Credentials")))
            return false
        }
        return true
    }

    override fun doPOST() {
        val g = this.g; val url = urllib.parse.urlparse(path)
        val raw = _body()
        val form: Map<String, String>
        if (url.path == "/oauth/device/code") {
            form = urllib.parse.parseQsl(raw.decode()).toMap()
            g["scope"] = form["scope"]
            return _send(
                200, dictOf("device_code" to "dev-1", "user_code" to "WXYZ-ABCD", "verification_url" to "https://www.google.com/device", "expires_in" to 1800, "interval" to 1),
            )
        }
        if (url.path == "/oauth/token") {
            form = urllib.parse.parseQsl(raw.decode()).toMap()
            (g["token_calls"] as MutableList<Any?>).add(form["grant_type"])
            if (form["grant_type"] == gdrive.DEVICE_GRANT) {
                if (int(g["pending"]) > 0) {
                    g["pending"] = int(g["pending"]) - 1
                    return _send(428, dictOf("error" to "authorization_pending"))
                }
                if (truthy(g["deny"])) {
                    return _send(403, dictOf("error" to "access_denied"))
                }
                val payload = base64.urlsafeB64encode(json.dumps(dictOf("email" to "owner@example.com")).encode()).decode().rstrip("=")
                return _send(200, dictOf("access_token" to g["access"], "refresh_token" to "refresh-1", "expires_in" to 3599, "id_token" to "h.$payload.s"))
            }
            if (form["grant_type"] == "refresh_token") {
                if (truthy(g["revoked"])) {
                    return _send(400, dictOf("error" to "invalid_grant"))
                }
                g["access"] = "access-${len(g["token_calls"])}"
                return _send(200, dictOf("access_token" to g["access"], "expires_in" to 3599))
            }
        }
        if (url.path == "/oauth/revoke") {
            g["revoked"] = true
            return _send(200, dictOf())
        }
        if (!truthy(_authorized())) {
            return
        }
        val meta: Any?
        if (url.path == "/drive/files") {
            meta = json.loads(raw)
            (g["folders"] as MutableList<Any?>).add(meta["name"])
            g["gone"] = ""
            return _send(200, dictOf("id" to "folder-${len(g["folders"])}"))
        }
        if (url.path == "/upload/files") {
            meta = json.loads(raw)
            g["session"] = meta
            val port = (server as http.server.ThreadingHTTPServer).serverAddress.second
            return _send(200, null, mapOf("Location" to "http://127.0.0.1:${s(port)}/upload/session/1"))
        }
        _send(404, dictOf("error" to dictOf("message" to "not found")))
    }

    override fun doPUT() {
        val g = this.g
        if (!truthy(_authorized())) {
            return
        }
        val data = _body()
        val fid = "file-${len(g["files"]) + 1}"
        g["files"][fid] = dictOf("id" to fid, "name" to g["session"]["name"], "parents" to g["session"]["parents"], "data" to data)
        _send(200, dictOf("id" to fid, "name" to g["session"]["name"]))
    }

    override fun doGET() {
        val g = this.g; val url = urllib.parse.urlparse(path)
        if (!truthy(_authorized())) {
            return
        }
        val q = urllib.parse.parseQsl(url.query).toMap()
        if (url.path == "/drive/files") {
            if ("mimeType" in (q["q"] ?: "")) {
                return _send(200, dictOf("files" to (if (truthy(g["folders"]) && !truthy(g["gone"])) listOf(dictOf("id" to "folder-${len(g["folders"])}")) else listOf<Any?>())))
            }
            val files = g["files"].values.map { f -> dictOf("id" to f["id"], "name" to f["name"], "size" to str(len(f["data"]))) }
            return _send(200, dictOf("files" to files.sortedByDescending { f -> f["name"] as String }))
        }
        val fid = url.path.rsplit("/", 1).last()
        if (fid == "folder-${len(g["folders"])}" && g["gone"] != "deleted") {
            return _send(200, dictOf("id" to fid, "trashed" to (g["gone"] == "trashed")))
        }
        if (fid in g["files"] && q["alt"] == "media") {
            val data = g["files"][fid]["data"]
            sendResponse(200)
            sendHeader("Content-Length", str(len(data)))
            endHeaders()
            wfile.write(data as ByteArray)
            return
        }
        _send(404, dictOf("error" to dictOf("message" to "File not found")))
    }

    override fun doDELETE() {
        if (!truthy(_authorized())) {
            return
        }
        (g["files"] as MutableMap<*, *>).remove(urllib.parse.urlparse(path).path.rsplit("/", 1).last())
        sendResponse(204)
        endHeaders()
    }
}


class DriveTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var data: Path
    lateinit var saved: List<Any>
    lateinit var c: sqlite3.Connection
    lateinit var g: Dict
    lateinit var httpd: http.server.ThreadingHTTPServer
    val apart = true  // each test stands alone: tools/run_tests.py deals them out

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        data = Path(tmp.name) / "data"
        data.mkdir()
        saved = listOf(config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR, renderers.SETTINGS_FILE, gdrive.OAUTH, gdrive.DRIVE, gdrive.UPLOAD)
        config.DATA_DIR = data; config.BACKUP_DIR = data / "backups"; config.ART_DIR = data / "art"
        renderers.SETTINGS_FILE = data / "settings.json"
        config.ART_DIR.mkdir()
        c = database.connect(data / "library.db", data / "user.db")
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', 'saved-on-drive', 1)")
        c.commit()
        g = dictOf("access" to "access-0", "pending" to 1, "token_calls" to mutableListOf<Any?>(), "folders" to mutableListOf<Any?>(), "gone" to "", "files" to dictOf()); FakeGoogle.g = g
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::FakeGoogle)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        val base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
        gdrive.OAUTH = "$base/oauth"; gdrive.DRIVE = "$base/drive"; gdrive.UPLOAD = "$base/upload"
        gdrive._pending.clear()
        backup._driveCache.clear()
    }

    override fun tearDown() {
        httpd.shutdown()
        httpd.serverClose()
        c.close()
        database._conn = null
        gdrive._pending.clear()
        backup._driveCache.clear()
        val (DATA_DIR_, BACKUP_DIR_, ART_DIR_, SETTINGS_FILE_, OAUTH_, DRIVE_, UPLOAD_) = saved; config.DATA_DIR = DATA_DIR_ as Path; config.BACKUP_DIR = BACKUP_DIR_ as Path; config.ART_DIR = ART_DIR_ as Path; renderers.SETTINGS_FILE = SETTINGS_FILE_ as Path; gdrive.OAUTH = OAUTH_ as String; gdrive.DRIVE = DRIVE_ as String; gdrive.UPLOAD = UPLOAD_ as String
        tmp.cleanup()
    }

    fun connect() {
        gdrive.setClient(CLIENT, "secret")
        gdrive.startConnect()
        untilConnected()
    }

    /** The sign-in is saved, then the code is forgotten: done when both are. */
    fun untilConnected() {
        for (_ in 0 until 50) {
            if (gdrive.connected() && !truthy(gdrive.state()["pending"])) {
                return
            }
            time.sleep(0.1)
        }
        fail("not connected: ${s(gdrive.state())}")
    }

    @Test fun test_the_device_flow_connects_and_keeps_secrets_out_of_the_page() {
        assertRaises<ValueError> {
            gdrive.setClient("not-a-client-id", "secret")
        }
        gdrive.setClient(CLIENT, "secret")
        var s = gdrive.state()
        assertEqual(Pair(s["configured"], s["connected"]), Pair(true, false))
        gdrive.startConnect()
        assertEqual(gdrive.state().dict("pending")["user_code"], "WXYZ-ABCD")
        assertIn("drive.file", g["scope"])
        assertNotIn("auth/drive ", g["scope"] + " ", "never the whole Drive")
        untilConnected()
        s = gdrive.state()
        assertEqual(Triple(s["connected"], s["account"], s["pending"]), Triple(true, "owner@example.com", null))
        assertNotIn("secret", json.dumps(s))
        assertNotIn("refresh-1", json.dumps(s))
        assertEqual("0o" + ((data / "google-drive.json").stat().stMode and "777".toInt(8)).toString(8), "0o600")
    }

    /** `meanwhile`, once, after Google has answered there. */
    fun whileGoogleAnswers(to: String, meanwhile: () -> Unit, block: () -> Unit) {
        val real = original(gdrive, "_form"); var done = false

        fun form(url: String, fields: Any?, wait: Any?): Any? {
            val answer = real(url, fields, wait)
            if (url.endsWith(to) && !done) {
                done = true
                meanwhile()
            }
            return answer
        }

        patch(gdrive, "_form", ::form) { block() }
    }

    @Test fun test_an_answer_that_is_not_wanted_any_more_is_dropped() {
        for ((name, meanwhile, pending) in listOf<Triple<String, () -> Unit, String?>>(
            Triple("disconnected", { gdrive.disconnect() }, null),
            Triple("another client", { gdrive.setClient("other-$CLIENT", "secret") }, null),
            Triple("a newer code", { gdrive._pending.putAll(dictOf("device_code" to "dev-2", "user_code" to "NEW-CODE")) }, "NEW-CODE"),
        )) {
            for (deny in listOf(false, true)) {
                subTest("$name, $deny") {
                    g.putAll(dictOf("pending" to 0, "deny" to deny, "revoked" to false))
                    gdrive.setClient(CLIENT, "secret")
                    patch(gdrive, "_poll", { _: Any? -> }) {
                        gdrive.startConnect()
                    }
                    whileGoogleAnswers("/token", meanwhile) {
                        assertTrue(gdrive.pollOnce())
                    }
                    val s = gdrive.state(); val waits = s["pending"] as? Map<*, *> ?: mapOf<Any?, Any?>()
                    assertEqual(Triple(s["connected"], waits["user_code"], waits["error"]), Triple(false, pending, null), "nothing of the old code is said at the new one")
                    assertEqual(g["revoked"], !deny, "Google is told that it is not wanted")
                }
            }
        }
    }

    @Test fun test_a_code_for_a_client_that_was_changed_meanwhile() {
        gdrive.setClient(CLIENT, "secret")
        whileGoogleAnswers("/device/code", { gdrive.setClient("other-$CLIENT", "secret") }) {
            assertRaises<gdrive.DriveError> {
                gdrive.startConnect()
            }
        }
        assertEqual(gdrive.state()["pending"], null)
    }

    @Test fun test_access_refused_on_the_google_page() {
        g["deny"] = true
        g["pending"] = 0
        gdrive.setClient(CLIENT, "secret")
        gdrive.startConnect()
        assertTrue(gdrive.pollOnce())
        assertIn("refused", gdrive.state().dict("pending")["error"])
        assertFalse(gdrive.connected())
    }

    @Test fun test_backups_go_to_a_folder_of_their_own_and_the_last_ones_are_kept() {
        connect()
        backup.saveSettings("local_on" to false, "drive_on" to true, "drive_keep" to 5)
        for (_ in 0 until 7) {
            backup.run()
            time.sleep(1.05)  // one name per second
        }
        assertEqual(g["folders"], listOf(gdrive.FOLDER_NAME), "one folder, made once")
        assertEqual(len(g["files"]), 5)
        assertTrue(g["files"].values.all { f -> eq(f["parents"], listOf("folder-1")) })
        assertFalse(config.BACKUP_DIR.exists() && config.BACKUP_DIR.iterdir().any { truthy(it) }, "local off: nothing kept here")
        val (listed, error) = backup.listDrive()
        assertEqual(Pair(len(listed), error), Pair(5, ""))
        assertTrue(backup.status()["drive_last_ok"])
    }

    /** Kotlin only: a list with a file that has no id makes no sense, and then nothing is removed, also not what comes before it. */
    @Test fun test_a_file_without_an_id_and_none_is_removed() {
        val listed = (1 until 10).map { n -> dictOf("id" to "i$n", "name" to "wax-player-backup-2020010$n-030000.zip") }
        listed[2].remove("id")
        patch(gdrive, "listBackups", { wait: Any? -> listed }) { _ -> patch(gdrive, "delete") { gone ->
            assertRaises<KeyError> { backup.pruneDrive(5) }
            gone.assertNotCalled()
        } }
    }

    @Test fun test_the_one_just_sent_stays_when_the_clock_is_behind() {
        val listed = (1 until 7).map { n -> dictOf("id" to "i$n", "name" to "wax-player-backup-203001${f(n, "02")}-030000.zip") }.toMutableList()
        listed.add(dictOf("id" to "new", "name" to "wax-player-backup-20200101-030000.zip"))
        patch(gdrive, "listBackups", { wait: Any? -> listed }) { _ -> patch(gdrive, "delete") { gone ->
            assertEqual(backup.pruneDrive(5, spare = listOf("new")), 1)
            gone.assertCalledOnceWith("i6")
        } }
        connect()
        patch(gdrive, "upload", returnValue = dictOf("id" to "new")) { _ -> patch(gdrive, "delete") { gone ->
            patch(gdrive, "listBackups", { wait: Any? -> listed }) { _ ->
                backup.saveSettings("drive_on" to true, "local_on" to false, "drive_keep" to 5)
                backup.run()
            }
            gone.assertCalledOnceWith("i6")
        } }
    }

    @Test fun test_a_folder_trashed_or_deleted_on_the_drive_is_made_again() {
        connect()
        backup.saveSettings("local_on" to false, "drive_on" to true)
        for ((i, gone) in listOf("", "trashed", "deleted").withIndex()) {
            val n = i + 1
            g["gone"] = gone
            backup.run()
            assertEqual(g["files"].values.toMutableList().last()["parents"], listOf("folder-$n"), gone)
            time.sleep(1.05)  // one name per second
        }
        assertEqual(len(g["folders"]), 3)
    }

    @Test fun test_an_answer_that_makes_no_sense_is_reported() {
        connect()
        backup.saveSettings("local_on" to true, "drive_on" to true)
        patch(gdrive, "upload", sideEffect = KeyError("id")) { _ -> assertRaises<backup.BackupError> {
            backup.run()
        } }
        assertTrue(backup.status()["last_ok"], "the local one was made")
        assertTrue(backup.status()["drive_error"])
    }

    @Test fun test_both_destinations_and_one_failing() {
        connect()
        backup.saveSettings("local_on" to true, "drive_on" to true)
        val r = backup.run()
        assertEqual(r["done"].map { d -> d["where"] }.sorted(), listOf("drive", "local"))
        g["revoked"] = true
        gdrive._save(dictOf(*gdrive._load().pairs, "expires" to 0))  // the access token has expired: a refresh is refused
        val e = assertRaises<backup.BackupError> {
            backup.run()
        }
        assertIn("connect again", str(e))
        assertEqual(len(backup.listLocal()), 2, "the local backup was still made")
        assertIn("connect again", backup.status()["drive_error"])
    }

    @Test fun test_an_expired_access_token_is_refreshed() {
        connect()
        gdrive._save(dictOf(*gdrive._load().pairs, "expires" to 0))
        backup.saveSettings("local_on" to false, "drive_on" to true)
        backup.run()
        assertIn("refresh_token", g["token_calls"])
        assertEqual(len(g["files"]), 1)
    }

    @Test fun test_restore_from_drive() {
        connect()
        backup.saveSettings("local_on" to false, "drive_on" to true)
        backup.run()
        c.execute("DELETE FROM u.likes")
        c.commit()
        val fid = backup.listDrive().first[0]["id"]
        val r = backup.restoreDrive(fid as String, exitAfter = null)
        assertTrue(r.str("safety").startsWith(backup.SAFETY_PREFIX))
        c.close()
        database._conn = null
        assertTrue(backup.applyPending())
        c = database.connect(data / "library.db", data / "user.db")
        assertEqual(c.execute("SELECT key FROM u.likes").map { r -> r[0] }, listOf("saved-on-drive"))
        assertRaises<backup.BackupError> {
            backup.restoreDrive("no-such-file", exitAfter = null)
        }
    }

    @Test fun test_a_large_backup_comes_back_whole() {
        connect()
        val data = b("0123456789".repeat(900_000))
        assertGreater(len(data), fetching.MOST)
        g["files"]["big"] = dictOf("id" to "big", "name" to "wax-player-backup-20300101-030000.zip", "parents" to mutableListOf<Any?>(), "data" to data)
        val there = this.data / "big.zip"
        assertEqual(gdrive.download("big", there, len(data).toLong()).readBytes(), data)
        assertRaisesRegex<gdrive.DriveError>("more than it should") {
            gdrive.download("big", there, len(data) - 1L)
        }
        assertRaisesRegex<gdrive.DriveError>("File not found") {
            gdrive.download("gone", there)
        }
    }

    @Test fun test_a_backup_from_the_drive_needs_room_and_may_be_as_large_as_google_says() {
        val listed = listOf(dictOf("id" to "big", "name" to "wax-player-backup-20260101-030000.zip", "size" to 6_000_000_000L))
        val there = shutil.diskUsage(data).free
        patch(backup, "listDrive", returnValue = Pair(listed, "")) { _ -> patch(gdrive, "download") { download ->
            if (there < 12_000_000_000L) {  // the disk of this machine decides which of the two is seen
                assertRaisesRegex<backup.BackupError>("not enough free space .* 12.0 GB") { backup.restoreDrive("big") }
                download.assertNotCalled()
            }
            patch(backup, "listDrive", returnValue = Pair(listOf(dictOf(*listed[0].pairs, "size" to there)), "")) { _ ->
                assertRaisesRegex<backup.BackupError>("not enough free space") { backup.restoreDrive("big") }
                download.assertNotCalled()
            }
        } }
    }

    @Test fun test_tokens_are_never_in_a_backup_and_disconnect_forgets_them() {
        connect()

        with_(zipfile.ZipFile(backup.makeZip(config.BACKUP_DIR as Path))) { z ->
            assertNotIn("google-drive.json", z.namelist())
            assertFalse(z.namelist().any { n -> b("refresh-1") in z.read(n) })
        }
        gdrive.disconnect()
        assertTrue(g["revoked"], "revoked at Google")
        assertFalse(gdrive.connected())
        assertTrue(gdrive.state()["configured"], "the client stays, to connect again")
    }

    @Test fun test_a_hiccup_of_the_network_does_not_end_the_sign_in() {
        gdrive.setClient(CLIENT, "secret")
        val real = original(gdrive, "_request"); val missed = mutableListOf<Any?>()

        fun once(method: Any?, url: Any?, data: Any?, headers: Any?, timeout: Any?): Any? {
            url as String
            if (url.endsWith("/token") && !truthy(missed)) {
                missed.add(url)
                throw gdrive.DriveError("not reached")
            }
            return real(method, url, data, headers, timeout)
        }

        patch(gdrive, "_request", ::once) { _ -> patch(time, "sleep") { _ ->
            gdrive.startConnect()
            val until = time.monotonic() + 10
            while (!gdrive.connected() && time.monotonic() < until) {
                threading.Event().wait(0.02)
            }
        } }
        assertTrue(if (truthy(missed)) gdrive.connected() else missed)
    }
}


/** What Google may answer besides yes: each is said, and nothing that was kept is lost. The requests are pretended. */
class AnswersTest : TestCase() {
    lateinit var data: Path
    var answers = mutableListOf<Any>()
    val asked = mutableListOf<Triple<String, String, Any?>>()

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        data = Path(tmp.name)
        for (p in listOf(
            patcher(config, "DATA_DIR", data),
            patcher(gdrive, "_request", ::request),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        val was = gdrive._pending.toMutableMap(); gdrive._pending.clear()
        addCleanup {
            gdrive._pending.clear()
            gdrive._pending.putAll(was)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun request(method: String, url: String, data: Any?, headers: Any?, timeout: Any?, most: Any?, to: Any?): Any? {
        asked.add(Triple(method, url, data))
        val answer = answers.removeAt(0)
        if (answer is Exception) {
            throw answer
        }
        val (status, body, h) = answer as? Triple<*, *, *> ?: (answer as Pair<*, *>).let { Triple(it.first, it.second, dictOf()) }
        return Triple(status, body as? ByteArray ?: json.dumps(body).encode(), h)
    }

    fun connectedAs(vararg more: Pair<String, Any?>) {
        gdrive._save(dictOf("client_id" to CLIENT, "client_secret" to "s", "refresh_token" to "r", "access_token" to "a", "expires" to time.time() + 900, *more))
    }

    fun refused(call: () -> Any?): Pair<Int, String> {
        val e = assertRaises<gdrive.DriveError> {
            call()
        }
        return Pair(e.status, str(e))
    }

    fun code(vararg more: Pair<String, Any?>) {
        gdrive._pending.putAll(dictOf("user_code" to "U", "verification_url" to "v", "device_code" to "d", "interval" to 0, "expires" to time.time() + 60, *more))
    }

    @Test fun test_a_file_that_cannot_be_read_is_never_written_over() {
        val f = data / "google-drive.json"
        val kept = json.dumps(dictOf("client_id" to CLIENT, "client_secret" to "s", "refresh_token" to "r", "access_token" to "a", "expires" to 1)).encode()
        val other = "9-other.apps.googleusercontent.com"
        val ways = listOf<() -> Any?>(
            { gdrive.setClient(other, "x") }, { gdrive.startConnect() }, { gdrive.pollOnce() }, { gdrive.disconnect() }, { gdrive._token() }, { gdrive._folder() },
        )
        code()
        for (content in listOf(kept.cut(0, 40), b("[1]"))) {
            f.writeBytes(content)
            for (way in ways) {
                val e = assertRaises<gdrive.DriveError> { way() }
                assertEqual(Pair(e.status, f.readBytes().decode()), Pair(503, content.decode()))
                assertIn("try again", str(e))
            }
            assertFalse(gdrive.state()["connected"], "to show something it is as if there were none")
        }
        f.unlink()
        f.mkdir()
        for (way in ways) {
            assertRaises<gdrive.DriveError> { way() }
        }
        assertTrue(f.isDir())
        f.rmdir()
        gdrive.setClient(other, "x")  // no file at all is a beginning
        assertEqual(gdrive._load()["client_id"], other)
    }

    @Test fun test_what_changed_while_google_answered_counts() {
        for (broken in listOf(false, true)) {
            (data / "google-drive.json").unlink(missingOk = true)
            gdrive.setClient(CLIENT, "old")
            code()
            patch(gdrive, "_form", { url: Any?, fields: Any?, wait: Any? ->
                gdrive.setClient(CLIENT, "new")
                if (broken) {
                    (data / "google-drive.json").writeText("{")
                }
                Pair(200, dictOf("refresh_token" to "r", "access_token" to "a"))
            }) { _ -> assertTrue(gdrive.pollOnce()) }
            val d = gdrive._load()
            assertEqual(Pair(d["client_secret"], d["refresh_token"]), Pair(if (broken) "old" else "new", "r"), "its one answer is kept either way")
        }
    }

    @Test fun test_a_credentials_file_that_says_nothing_is_none() {
        for (text in listOf("[1]", "{")) {
            (data / "google-drive.json").writeText(text)
            assertEqual(gdrive._load(), dictOf())
        }
    }

    @Test fun test_away_from_home_a_client_that_is_half_set_is_not_configured() {
        for ((kept, configured) in listOf(Pair(dictOf(), false), Pair(dictOf("client_id" to CLIENT), false), Pair(dictOf("client_secret" to "s"), false))) {
            gdrive._save(kept)
            assertEqual(Pair(gdrive.state(atHome = false)["configured"], gdrive.state()["configured"]), Pair(configured, configured), kept)
        }
    }

    @Test fun test_an_error_that_the_code_already_has_is_not_replaced_when_it_runs_out() {
        code("error" to "access was refused")
        gdrive._pending["expires"] = time.time() - 1
        assertEqual(gdrive.state().dict("pending")["error"], "access was refused")
        patch(gdrive, "pollOnce") { ask ->
            gdrive._poll("d")
            ask.assertNotCalled()
        }
    }

    @Test fun test_without_a_code_nothing_is_polled_and_drives_own_words_are_passed_on() {
        patch(gdrive, "pollOnce") { ask ->
            gdrive._poll("d")
            ask.assertNotCalled()
        }
        connectedAs()
        answers = mutableListOf<Any>(Pair(403, dictOf("error" to dictOf("message" to "The quota is used up"))))
        assertEqual(refused { gdrive.delete("f") }, Pair(502, "Google Drive: The quota is used up"))
    }

    @Test fun test_a_code_needs_googles_own_word_for_the_device_and_takes_its_address() {
        gdrive.setClient(CLIENT, "s")
        answers = mutableListOf<Any>(Pair(200, dictOf("error" to "no code")))
        assertEqual(refused { gdrive.startConnect() }.first, 502)
        for ((said, shown) in listOf(Pair(dictOf("verification_uri" to "u"), "u"), Pair(dictOf(), "https://www.google.com/device"), Pair(dictOf("verification_url" to "l"), "l"))) {
            answers = mutableListOf<Any>(Pair(200, dictOf("device_code" to "d", "user_code" to "U", *said.pairs)))
            patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { patch(gdrive, "_pollThread", null) {
                assertEqual(gdrive.startConnect().dict("pending")["verification_url"], shown)
            } }
        }
    }

    @Test fun test_one_thread_for_each_code() {
        gdrive.setClient(CLIENT, "s")
        answers = mutableListOf<Any>(Pair(200, dictOf("device_code" to "one", "user_code" to "U")), Pair(200, dictOf("device_code" to "two", "user_code" to "V")))
        patch(gdrive, "_poll") { poll ->
            for (code in listOf("one", "two")) {
                gdrive.startConnect()
                gdrive._pollThread!!.join()
                poll.assertCalledWith(code)
            }
            assertEqual(poll.callCount, 2)
        }
    }

    @Test fun test_a_yes_without_a_lasting_token_is_no_connection() {
        gdrive.setClient(CLIENT, "s")
        code()
        answers = mutableListOf<Any>(Pair(200, dictOf("access_token" to "a")))
        assertTrue(gdrive.pollOnce())
        assertEqual(Pair(gdrive.connected(), gdrive._pending["error"]), Pair(false, "Google: 200"))
    }

    @Test fun test_a_token_that_still_holds_is_not_asked_for_again() {
        connectedAs()
        assertEqual(gdrive._token(), "a")
        assertEqual(asked, listOf<Any?>())
        for (more in listOf(dictOf("access_token" to ""), dictOf("expires" to time.time() - 1))) {
            connectedAs(*more.pairs)
            answers = mutableListOf<Any>(Pair(200, dictOf("access_token" to "new")))
            assertEqual(gdrive._token(), "new", more)
        }
    }

    @Test fun test_an_answer_without_a_token_is_no_token() {
        connectedAs("expires" to 0)
        answers = mutableListOf<Any>(Pair(200, dictOf()))
        assertEqual(refused { gdrive._token() }, Pair(502, "Google Drive: 200"))
    }

    @Test fun test_a_folder_that_is_gone_without_a_body_is_looked_for_again() {
        connectedAs("folder_id" to "old")
        answers = mutableListOf<Any>(Pair(404, b("")), Pair(200, dictOf("files" to mutableListOf(dictOf("id" to "new")))))
        assertEqual(gdrive._folder(check = true), "new")
    }

    @Test fun test_the_same_client_keeps_its_tokens_and_another_one_does_not() {
        connectedAs()
        gdrive.setClient(CLIENT, "new secret")
        assertEqual(Pair(gdrive._load()["refresh_token"], gdrive._load()["client_secret"]), Pair("r", "new secret"))
        gdrive.setClient("other.apps.googleusercontent.com", "s")
        assertFalse(gdrive.connected())
        assertRaises<ValueError> {
            gdrive.setClient(CLIENT, "  ")
        }
    }

    @Test fun test_away_from_home_the_account_and_the_code_are_not_told() {
        connectedAs("email" to "owner@example.com")
        code()
        val got = gdrive.state(atHome = false)
        assertEqual(got, dictOf("configured" to true, "client_id" to "", "connected" to true, "account" to "", "pending" to null))
    }

    @Test fun test_a_code_that_ran_out_says_so() {
        gdrive._pending.putAll(dictOf("user_code" to "U", "expires" to time.time() - 1))
        assertEqual(gdrive.state()["pending"], dictOf("error" to "the code expired: connect again"))
    }

    @Test fun test_no_code_without_a_client_or_when_google_says_no() {
        assertEqual(refused { gdrive.startConnect() }.first, 409)
        gdrive.setClient(CLIENT, "s")
        for ((body, said) in listOf(Pair(dictOf("error_description" to "bad client"), "bad client"), Pair(dictOf("error" to "invalid"), "invalid"), Pair(b("<html>"), "400"))) {
            answers = mutableListOf<Any>(Pair(400, body))
            assertEqual(refused { gdrive.startConnect() }, Pair(502, "Google refused: ${s(said)}"))
        }
        assertEqual(gdrive._pending.toMutableMap(), dictOf())
    }

    @Test fun test_asking_for_the_token_waits_slows_down_and_gives_up() {
        gdrive.setClient(CLIENT, "s")
        assertTrue(gdrive.pollOnce(), "no code to ask about")
        assertEqual(asked, listOf<Any?>())
        code()
        answers = mutableListOf<Any>(Pair(428, dictOf("error" to "slow_down")))
        assertFalse(gdrive.pollOnce())
        assertEqual(gdrive._pending["interval"], 5)
        for ((error, said) in listOf(Pair("expired_token", "the code expired: connect again"), Pair("odd", "Google: odd"), Pair("", "Google: 500"))) {
            answers = mutableListOf<Any>(Pair(500, dictOf("error" to error)))
            assertTrue(gdrive.pollOnce())
            assertEqual(gdrive._pending["error"], said)
        }
        assertFalse(gdrive.connected())
    }

    @Test fun test_a_sign_in_that_cannot_be_saved_or_ran_out_is_said() {
        code()
        patch(gdrive, "pollOnce", sideEffect = OSError("disk full")) {
            gdrive._poll("d")
        }
        assertEqual(gdrive._pending["error"], "the sign-in could not be saved: disk full")
        gdrive._pending.clear()
        code()
        gdrive._pending["expires"] = time.time() - 1
        patch(gdrive, "pollOnce") { ask ->
            gdrive._poll("d")
            ask.assertNotCalled()
        }
        assertIn("expired", gdrive._pending["error"])
    }

    @Test fun test_a_new_code_asked_for_while_waiting_ends_the_thread_of_the_one_before() {
        code()
        patch(time, "sleep", { _: Any? -> gdrive._pending["device_code"] = "second" }) { patch(gdrive, "pollOnce", returnValue = true) { ask ->
            gdrive._poll("d")
            ask.assertNotCalled()
        } }
    }

    @Test fun test_disconnect_forgets_also_when_google_cannot_be_told() {
        connectedAs()
        answers = mutableListOf<Any>(gdrive.DriveError("no network"))
        val before = gdrive.changes
        gdrive.disconnect()
        assertEqual(Pair(gdrive.connected(), gdrive.changes), Pair(false, before + 1))
        gdrive.disconnect()
        assertEqual(len(asked), 1, "nothing to revoke the second time")
    }

    @Test fun test_a_token_that_cannot_be_had_is_said() {
        assertEqual(refused { gdrive._token() }, Pair(409, "Google Drive is not connected"))
        connectedAs("expires" to 0)
        for ((body, said) in listOf(Pair(dictOf("error_description" to "slow"), "slow"), Pair(dictOf("error" to "x"), "x"), Pair(dictOf(), "503"))) {
            answers = mutableListOf<Any>(Pair(503, body))
            assertEqual(refused { gdrive._token() }, Pair(502, "Google Drive: ${s(said)}"))
        }
        assertEqual(gdrive._load()["refresh_token"], "r")
    }

    @Test fun test_what_drive_refuses_is_told_in_its_words_or_by_its_number() {
        connectedAs()
        answers = mutableListOf<Any>(Pair(500, b("<html>")))
        assertEqual(refused { gdrive.delete("f") }, Pair(502, "Google Drive: error 500"))
        answers = mutableListOf<Any>(Pair(403, dictOf("error" to "quota")))
        assertEqual(refused { gdrive.delete("f") }, Pair(502, "Google Drive: error 403"))
        answers = mutableListOf<Any>(Pair(404, dictOf()))
        gdrive.delete("f")
    }

    /** Kotlin only: a backup is read from its file while it goes out, and is never in memory as a whole. Its length is said before. */
    @Test fun test_a_backup_is_read_as_it_goes_out() {
        connectedAs("folder_id" to "f")
        val file = data / "a.zip"; file.writeBytes(ByteArray(300_000) { (it % 251).toByte() })
        var sent: Any? = null
        fun takes(method: String, url: String, body: Any?, headers: Any?, timeout: Any?, most: Any?, to: Any?): Any? {
            if (method == "PUT") {
                sent = Triple(body is IO, (headers as Map<*, *>)["Content-Length"], (body as? IO)?.read())
            }
            return Triple(200, b("""{"id": "f"}"""), dictOf("Location" to "https://example.invalid/session"))
        }
        patch(gdrive, "_request", ::takes) { _ -> assertEqual(gdrive.upload(file), dictOf("id" to "f")) }
        assertEqual(sent, Triple(true, "300000", file.readBytes()))
    }

    @Test fun test_an_upload_that_does_not_start_is_said_and_nothing_is_sent() {
        connectedAs("folder_id" to "F")
        answers = mutableListOf<Any>(Pair(200, dictOf("id" to "F")), Pair(200, dictOf()))
        assertEqual(refused { gdrive.upload(data / "a.zip") }, Pair(502, "Google Drive did not start the upload"))
        assertEqual(asked.map { (m, _, _) -> m }, listOf("GET", "POST"))
    }

    @Test fun test_the_folder_that_is_there_is_used_and_only_zips_are_listed() {
        connectedAs()
        answers = mutableListOf<Any>(Pair(200, dictOf("files" to mutableListOf(dictOf("id" to "F9")))), Pair(200, dictOf("files" to mutableListOf(dictOf("name" to "wax-player-1.zip"), dictOf("name" to "wax-player-notes.txt")))))
        assertEqual(gdrive.listBackups(), listOf(dictOf("name" to "wax-player-1.zip")))
        assertEqual(gdrive._load()["folder_id"], "F9")
    }
}


class RequestTest : TestCase() {
    @Test fun test_a_refusal_without_headers_and_an_empty_answer_are_read() {
        val error = urllib.error.HTTPError("https://example.invalid/", 403, "no", null, io.BytesIO(b("why")))
        with_(Services(error)) { _ ->
            assertEqual(gdrive._request("GET", "https://example.invalid/"), Triple(403, b("why"), dictOf()))
        }
        patch(gdrive, "_request", returnValue = Triple(200, b(""), dictOf())) {
            assertEqual(gdrive._form("https://example.invalid/", dictOf()), Pair(200, dictOf()))
        }
    }

    @Test fun test_only_https_or_the_test_machine_is_asked() {
        with_(Services()) { s ->
            assertRaisesRegex<gdrive.DriveError>("not an address that is asked") {
                gdrive._request("GET", "http://example.invalid/")
            }
            assertEqual(s.asked, listOf<Any?>())
        }
        with_(Services(reply(200, b("x")))) { s ->
            assertEqual(gdrive._request("GET", "http://127.0.0.1:9/").toList().cut(0, 2), Pair(200, b("x")))
        }
    }

    @Test fun test_the_token_goes_to_no_other_address() {
        for (where in listOf("https://example.invalid/other", "https://elsewhere.invalid/")) {
            subTest("where" to where) { with_(Services(leadsTo(where), reply(200, b("{}")))) { s ->
                assertEqual(gdrive._request("GET", "https://example.invalid/", headers = dictOf("Authorization" to "Bearer x")).first, 302)
                assertEqual(Pair(s.asked, s.tokens), Pair(listOf("https://example.invalid/"), listOf("Bearer x")))
            } }
        }
    }

    @Test fun test_a_line_that_breaks_is_said() {
        with_(Services(OSError("cut"))) { _ -> assertRaisesRegex<gdrive.DriveError>("reached: cut") {
            gdrive._request("GET", "https://example.invalid/")
        } }
    }

    @Test fun test_an_address_in_the_sign_in_that_cannot_be_read_is_empty() {
        for (token in listOf("", "a.!!!.c")) {
            assertEqual(gdrive._email(token), "")
        }
    }
}
