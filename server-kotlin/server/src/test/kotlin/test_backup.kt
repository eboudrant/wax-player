/** Backups of the owner's data: what a zip holds, keeping the last ones, every day, restoring (safely), the API. */
package test_backup

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import server.handler.Handler
import testing.*

fun stampOf(at: Double): (Any?, Any?) -> Any? {
    val real = original(time, "strftime")
    return { how, t -> real(how, t ?: time.gmtime(at)) }
}


open class BackupTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var data: Path
    lateinit var saved: List<Path>
    lateinit var c: sqlite3.Connection
    override fun setUp() {
        backup.dataFrom = ""
        addCleanup { backup.dataFrom = "" }
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        data = root / "data"
        data.mkdir()
        saved = listOf(config.DATA_DIR, config.BACKUP_DIR, config.ART_DIR, renderers.SETTINGS_FILE)
        config.DATA_DIR = data; config.BACKUP_DIR = data / "backups"; config.ART_DIR = data / "art"
        renderers.SETTINGS_FILE = data / "settings.json"
        config.ART_DIR.mkdir()
        c = database.connect(data / "library.db", data / "user.db")

        c.executescript(covers.COVERS_SCHEMA)
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', 'A\u001fa', 1)")
        c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at) VALUES ('A\u001fa', 'abc123', 'musicbrainz', 'u', 1)")
        c.commit()
        (config.ART_DIR / "abc123-300.jpg").writeBytes(b("jpeg"))
        (config.ART_DIR / "fff000-300.jpg").writeBytes(b("files' own art: made again by a scan"))
        (data / "queues").mkdir()
        (data / "queues" / "evo.json").writeText("{\"index\": 3}")
        renderers.saveSettings("incognito" to false, "music_dirs" to listOf<Any?>())
    }

    override fun tearDown() {
        c.close()
        database._conn = null
        val (DATA_DIR_, BACKUP_DIR_, ART_DIR_, SETTINGS_FILE_) = saved; config.DATA_DIR = DATA_DIR_; config.BACKUP_DIR = BACKUP_DIR_; config.ART_DIR = ART_DIR_; renderers.SETTINGS_FILE = SETTINGS_FILE_
        tmp.cleanup()
    }

    fun likes(path: Path? = null): List<Any?> {
        val c = sqlite3.connect(str(path ?: (data / "user.db")))
        try {
            return c.execute("SELECT key FROM likes").fetchall()
        } finally {
            c.close()
        }
    }

    @Test fun test_a_backup_holds_the_owners_data() {
        val p = backup.makeZip(config.BACKUP_DIR)
        assertTrue(backup.NAME.match(p.name))
        var names: Any? = null
        var manifest: Any? = null
        with_(zipfile.ZipFile(p)) { z ->
            names = z.namelist().toMutableSet()
            z.extract("user.db", tmp.name)
            manifest = json.loads(z.read("manifest.json")) as Dict
        }
        assertEqual(names, mutableSetOf("user.db", "settings.json", "queues/evo.json", "covers/abc123-300.jpg", "manifest.json"))
        assertEqual(likes(Path(tmp.name) / "user.db"), listOf(listOf("A\u001fa")), "a consistent copy, written while open")
        assertEqual(manifest["app"], "wax-player")
        with_(zipfile.ZipFile(backup.makeZip(config.BACKUP_DIR as Path, includeLibrary = true))) { z ->
            assertIn("library.db", z.namelist(), "the library cache when asked")
        }
        assertEqual(config.BACKUP_DIR.glob(".*").map { p -> p.name }, listOf<Any?>(), "no half-written file left")
    }

    @Test fun test_a_backup_holds_a_picture_of_the_folder_that_was_chosen() {
        c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at) VALUES ('B\u001fb', 'bac000', 'files', '', 1)")
        c.commit()
        (config.ART_DIR / "bac000-300.jpg").writeBytes(b("the back: a scan makes the front only"))
        with_(zipfile.ZipFile(backup.makeZip(config.BACKUP_DIR))) { z ->
            assertEqual(z.namelist().filter { n -> n.startsWith("covers/") }, listOf("covers/abc123-300.jpg", "covers/bac000-300.jpg"))
        }
    }

    @Test fun test_the_last_ones_are_kept() {
        for (i in 0 until 4) {
            config.BACKUP_DIR.mkdir(existOk = true)
            (config.BACKUP_DIR / "wax-player-backup-2026010${i + 1}-030000.zip").writeBytes(b("x"))
        }
        (config.BACKUP_DIR / "my-notes.zip").writeBytes(b("not ours"))
        assertEqual(backup.prune(config.BACKUP_DIR, 2), 2)
        val left = config.BACKUP_DIR.iterdir().map { p -> p.name }.sorted()
        assertEqual(left, listOf("my-notes.zip", "wax-player-backup-20260103-030000.zip", "wax-player-backup-20260104-030000.zip"))
    }

    /** Its names are the newest for years: each true one went at the next run. */
    @Test fun test_a_clock_that_ran_ahead_costs_no_backup() {
        val day = 86400.0; val start = 1798900000.0  // January 2027

        fun name(at: Double) = time.strftime("${backup.PREFIX}%Y%m%d-%H%M%S.zip", time.localtime(at))

        val ahead = (0 until 30).map { n -> name(start + 1500 * day + n * day) }
        val true_ = (30 downTo 1).map { n -> name(start - n * day) }

        fun check(there: () -> List<String>, add: (String) -> Unit, run: (Int) -> Unit) {
            for (n in 1 until 4) {  // a new one each day
                patch(time, "time", returnValue = start + n * day) { _ ->
                    add(name(start + n * day))
                    run(30)
                    assertEqual(there().sorted(), (true_.drop(n) + (1..n).map { d -> name(start + d * day) } + ahead).sorted())
                }
            }
            patch(time, "time", returnValue = 5 * day) { _ ->  // never set: 1970
                val was = there()
                add(name(5 * day))
                run(30)
                run(5)
                assertEqual(there().sorted(), (was + name(5 * day)).sorted())
            }
            patch(time, "time", returnValue = start + 2000 * day) { _ ->  // their day has come
                run(30)
                assertEqual(there().sorted(), ahead)
            }
        }

        val drive = (true_ + ahead).toMutableList()
        patch(gdrive, "listBackups", { wait: Any? -> drive.map { n -> dictOf("id" to n, "name" to n) } }) { _ -> patch(gdrive, "delete", { n: Any? -> drive.remove(n) }) { _ ->
            check({ drive.toList() }, { n -> drive.add(n) }, { keep -> backup.pruneDrive(keep) })
        } }
        val folder = Path(tmp.name) / "many"
        folder.mkdir()
        for (n in true_ + ahead) {
            (folder / n).writeBytes(b("x"))
        }
        check({ folder.iterdir().map { p -> p.name } }, { n -> (folder / n).writeBytes(b("x")) }, { keep -> backup.prune(folder, keep) })
    }

    @Test fun test_of_those_ahead_as_many_stay() {
        val names = (0 until 5).map { n -> "${backup.PREFIX}209${n}0101-000000.zip" }
        assertEqual(backup._old(names, 2).map { i -> names[i] }, names.drop(2))
        assertEqual(backup._old(names, 0), listOf<Int>())
    }

    @Test fun test_one_that_cannot_be_kept_has_no_name_and_no_other_goes_for_it() {
        backup.run()
        backup.saveSettings("keep" to 5)
        val was = config.BACKUP_DIR.iterdir().map { p -> p.name }.sorted()
        patch(backup, "_onDisk", sideEffect = OSError("the disk is full")) { _ -> patch(backup, "prune") { prune ->
            assertRaises<backup.BackupError> { backup.run() }
            prune.assertNotCalled()
        } }
        assertEqual(config.BACKUP_DIR.iterdir().map { p -> p.name }.sorted(), was)
    }

    @Test fun test_run_and_settings() {
        backup.saveSettings("keep" to 5, "time" to "04:15")
        val r = backup.run()
        assertEqual(len(r["done"]), 1)
        assertEqual(Pair(backup.status()["last_name"], backup.settings()["time"]), Pair(r.list<Any?>("done")[0]["name"], "04:15"))
        assertEqual(len(backup.listLocal()), 1)
        for (bad in listOf(dictOf("keep" to 7), dictOf("time" to "25:00"), dictOf("dir" to "relative/path"))) {
            assertRaises<ValueError> {
                backup.saveSettings(*bad.pairs)
            }
        }
        val other = Path(tmp.name) / "nas-share" / "wax-player"
        backup.saveSettings("dir" to str(other))
        assertTrue(other.isDir(), "a folder chosen in Settings is made")
        backup.run()
        assertEqual(len(other.glob("wax-player-backup-*.zip").toMutableList()), 1)
        backup.saveSettings("local_on" to false)
        assertEqual(backup.run()["done"], listOf<Any?>(), "off: nothing written")
    }

    /** They were still there, and neither in the list nor to be restored. */
    @Test fun test_the_ones_from_before_another_folder_was_chosen() {
        val own = backup.makeZip(config.BACKUP_DIR)
        (config.BACKUP_DIR / "holiday.zip").writeBytes(b("not one of ours"))
        val chosen = Path(tmp.name) / "chosen"
        backup.saveSettings("dir" to str(chosen))
        lateinit var new: Path
        patch(time, "strftime", stampOf(time.time() + 60)) { _ ->
            new = backup.makeZip(chosen)
        }
        assertEqual(backup.listLocal().map { b -> b["name"] }, listOf(new.name, own.name))
        assertEqual(listOf(new.name, own.name).map { n -> backup.localFile(n) }, listOf(new, own))
        (chosen / own.name).writeBytes(own.readBytes())  // copied there by hand: once in the list
        assertEqual(backup.listLocal().map { b -> b["name"] }, listOf(new.name, own.name))
        assertEqual(backup.localFile(own.name), chosen / own.name)
        for (name in listOf("holiday.zip", "../backups/" + own.name, "", null)) {
            assertRaises<backup.BackupError> {
                backup.localFile(name)
            }
        }
        val real = original(Path::class, "isDir")
        patch(Path::class, "isDir", { p: Any? -> if (p == chosen) Mock(sideEffect = OSError("away"))() else real(p) }) { _ ->
            assertEqual(backup.listLocal().map { b -> b["name"] }, listOf(own.name), "the chosen folder cannot be asked")
        }
        backup.prune(chosen, 1)
        assertTrue(own.isFile(), "only those of the chosen folder are cleared away")
    }

    @Test fun test_every_day_once_at_its_time() {
        val t = time.mktime(listOf(2026, 12, 12, 10, 0, 0, 0, 0, -1))
        assertFalse(backup._due(float(t), "11:00", null), "not yet")
        assertTrue(backup._due(float(t), "03:30", null))
        assertFalse(backup._due(float(t), "03:30", t - 3600), "tried today after its time")
        assertTrue(backup._due(float(t), "03:30", t - 86400), "tried yesterday")
    }

    @Test fun test_restore_backs_up_first_and_applies_at_the_next_start() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        c.execute("DELETE FROM u.likes")
        c.commit()
        (data / "queues" / "evo.json").writeText("{\"index\": 9}")
        (config.ART_DIR / "abc123-300.jpg").unlink()
        val r = backup.restore(saved, exitAfter = null)
        assertTrue(r.str("safety").startsWith(backup.SAFETY_PREFIX), "the current data saved first")
        assertTrue((data / backup.PENDING / "user.db").isFile())
        c.close()
        database._conn = null
        assertTrue(backup.applyPending(), "the next start")
        assertEqual(likes(), listOf(listOf("A\u001fa")))
        assertEqual(json.loads((data / "queues" / "evo.json").readText()), dictOf("index" to 3))
        assertTrue((config.ART_DIR / "abc123-300.jpg").isFile(), "a chosen cover back")
        assertFalse((data / backup.PENDING).exists())
        assertFalse(backup.applyPending(), "once")
        c = database.connect(data / "library.db", data / "user.db")
        assertEqual(len(c.execute("SELECT * FROM u.likes").fetchall()), 1)
    }

    @Test fun test_a_backup_from_before_the_jam_leaves_its_switch_off() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        with_(zipfile.ZipFile(saved)) { z ->
            assertNotIn("jam", json.loads(z.read("settings.json")))
        }
        for (before in listOf(false, true)) {
            subTest("on_before_the_restore" to before) { patch(signin, "isOn", { true }) { _ ->
                renderers.saveSettings("jam" to before)
                assertEqual(jam.ready(), before)
                backup.restore(saved, exitAfter = null)
                c.close()
                database._conn = null
                assertTrue(backup.applyPending())
                assertFalse(jam.ready())
                assertEqual(jam.public()["on"], false)
                c = database.connect(data / "library.db", data / "user.db")
            } }
        }
    }

    /** The real server.py twice: with a restore that brings another data/.env, then without. */
    @Test fun test_the_restored_env_file_counts_at_once() {
        val root = Path(__test__).resolve().parents[1]
        val data = Path(tmp.name) / "whole"
        (data / backup.PENDING).mkdir(parents = true)
        (data / ".env").writeText("MUSIC_DIR_DISPLAY=/old/music\nOUTSIDE=1\n")
        (data / backup.PENDING / ".env").writeText("MUSIC_DIR_DISPLAY=/new/music\nHTTP_PORT=1\n")
        (data / backup.PENDING / "manifest.json").writeText("{}")
        val env = os.environ.filterKeys { k -> k !in listOf("MUSIC_DIR_DISPLAY", "OUTSIDE") } +
            mapOf("DATA_DIR" to str(data), "HTTP_PORT" to "8799", "FFMPEG" to sys.executable, "FFPROBE" to sys.executable)
        val out = subprocess.run(ports.program("test_backup.Test_backupKt"), cwd = root, env = env, captureOutput = true, text = true, timeout = 30)
        val said = out.stdout.splitlines().filter { line -> line.startsWith("SAID") }
        assertEqual(said, listOf("SAID /new/music None 8799"), out.stdout + out.stderr)  // the real environment still wins over the file
        assertEqual(out.stdout.count("Wax Player starts again"), 1, "once")
    }

    /** A backup with the queue at 3, then other data (the queue at 9, no like, no cover, another setting), and the restore asked for. */
    fun _askedForARestore() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        c.execute("DELETE FROM u.likes")
        c.commit()
        (data / "queues" / "evo.json").writeText("{\"index\": 9}")
        (config.ART_DIR / "abc123-300.jpg").unlink()
        renderers.saveSettings("incognito" to true)
        backup.restore(saved, exitAfter = null)
        c.close()
        database._conn = null
    }

    /** A backup has the server's name (then it is that server again), or is older than the name (then the present one stays). */
    @Test fun test_the_server_keeps_its_name() {
        for (older in listOf(false, true)) {
            val saved = backup.makeZip(config.BACKUP_DIR)
            val was = database.serverId()
            if (older) {
                lateinit var files: MutableMap<String, ByteArray>
                with_(zipfile.ZipFile(saved)) { z ->
                    files = z.namelist().associateWith { n -> z.read(n) }.toMutableMap()
                }
                val old = this.data / "old.db"
                old.writeBytes(files["user.db"]!!)
                val c = sqlite3.connect(str(old))
                c.execute("DROP TABLE this_server")
                c.commit()
                c.close()
                files["user.db"] = old.readBytes()
                with_(zipfile.ZipFile(saved, "w")) { z ->
                    for ((name, data) in files) {
                        z.writestr(name, data)
                    }
                }
            }
            this.c.execute("UPDATE u.this_server SET id = 'now'")
            this.c.commit()
            backup.restore(saved, exitAfter = null)
            this.c.close()
            database._conn = null
            assertTrue(backup.applyPending())
            this.c = database.connect(this.data / "library.db", this.data / "user.db")
            assertEqual(database.serverId(), if (older) "now" else was)
        }
    }

    @Test fun test_a_restore_cut_anywhere_is_finished_by_the_next_start() {
        class PowerCut(words: String = "") : BaseException(words)

        val moves = mutableListOf<Any?>(); val real = original(Path::class, "replace"); var cutAt = 0

        fun replace(path: Any?, target: Any?): Any? {
            path as Path
            if (backup.PENDING in path.parts) {
                moves.add(path.name)
                if (len(moves) == cutAt) {
                    throw PowerCut()
                }
            }
            return real(path, target)
        }

        var cut = false
        for (n in 1 until 10) {
            cutAt = n
            moves.clear()
            _askedForARestore()
            patch(Path::class, "replace", ::replace) { _ ->
                try {
                    backup.applyPending()
                    cut = false
                } catch (e: PowerCut) {
                    cut = true
                    assertTrue(backup.applyPending(), "the start after a cut at move $cutAt")
                }
            }
            subTest("cut_at" to cutAt, "cut" to cut) {
                assertEqual(likes(), listOf(listOf("A\u001fa")))
                assertEqual(json.loads((data / "queues" / "evo.json").readText()), dictOf("index" to 3))
                assertTrue((config.ART_DIR / "abc123-300.jpg").isFile())
                assertFalse(renderers.loadSettings()["incognito"])
                assertFalse((data / backup.PENDING).exists())
                assertFalse(backup.applyPending(), "once")
            }
            c = database.connect(data / "library.db", data / "user.db")
            if (!cut) {
                break
            }
        }
        assertFalse(cut, "every move was cut once")
        assertEqual(cutAt, 5, "user.db, settings.json, queues, one cover, then none left")
    }

    @Test fun test_a_restore_that_cannot_be_written() {
        for ((stuck, restored) in listOf(Pair("user.db", false), Pair("queues", true))) {
            val real = original(Path::class, "replace")

            fun replace(path: Any?, target: Any?): Any? {
                path as Path
                if (backup.PENDING in path.parts && eq(path.name, stuck)) {
                    throw PermissionError(errno.EACCES, "read only")
                }
                return real(path, target)
            }

            _askedForARestore()
            patch(Path::class, "replace", ::replace) { _ ->
                assertEqual(backup.applyPending(), restored, stuck)
            }
            assertIn("restore", backup.status()["error"], "Settings says so")
            assertEqual(truthy(likes()), restored)
            assertEqual(backup.applyPending(), restored, "given up as a whole, or finished at the next start: never half")
            assertEqual(json.loads((data / "queues" / "evo.json").readText()), dictOf("index" to (if (restored) 3 else 9)))
            c = database.connect(data / "library.db", data / "user.db")
            c.execute("INSERT OR IGNORE INTO u.likes (kind, key, created) VALUES ('album', 'A\u001fa', 1)")
            c.commit()
            (data / "queues" / "evo.json").writeText("{\"index\": 3}")
            (config.ART_DIR / "abc123-300.jpg").writeBytes(b("jpeg"))
        }
    }

    /** They are in the journal beside the database when the server starts again without closing it: they were gone. */
    @Test fun test_a_restore_that_fails_keeps_the_last_changes() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        c.execute("PRAGMA u.wal_checkpoint(TRUNCATE)")
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', 'late', 2)")
        c.commit()
        val user = data / "user.db"; val journal = data / "user.db-wal"
        val asLeft = listOf(user, journal).associate { p -> p to p.readBytes() }.toMutableMap()  // before the connection closes and folds the journal in
        backup.restore(saved, exitAfter = null)
        c.close()
        database._conn = null
        val real = original(Path::class, "replace")

        /** One start, where moving the restored database ends with `stop`. */
        fun start(stop: Throwable?): Any? {
            fun replace(path: Any?, target: Any?): Any? {
                path as Path
                if (stop != null && backup.PENDING in path.parts && path.name == "user.db") {
                    throw stop
                }
                return real(path, target)
            }

            patch(Path::class, "replace", ::replace) { _ ->
                return backup.applyPending()
            }
        }

        for ((p, was) in asLeft) {
            p.writeBytes(was)
        }
        assertRaises<KeyboardInterrupt> {  // the power goes
            start(KeyboardInterrupt())
        }
        assertFalse(start(PermissionError(errno.EACCES, "read only")), "and the next start cannot write")
        assertIn("your data is as it was", backup.status()["error"])
        assertEqual(likes().sorted(), listOf(listOf("A\u001fa"), listOf("late")))
        assertEqual(data.glob("*.old").toMutableList(), listOf<Any?>())

        for ((p, was) in asLeft) {
            p.writeBytes(was)
        }
        backup.restore(saved, exitAfter = null)
        for ((p, was) in asLeft) {
            p.writeBytes(was)
        }
        assertTrue(start(null))
        assertEqual(likes(), listOf(listOf("A\u001fa")), "restored: the old journal is not read into it")
        assertEqual(data.glob("*.old").toMutableList(), listOf<Any?>())
    }

    /** The power went between the restored database and the clearing away: a later restore that failed put it beside the new one. */
    @Test fun test_a_journal_set_aside_long_ago_never_comes_back() {
        val old = data / "user.db-wal.old"
        val saved = backup.makeZip(config.BACKUP_DIR)
        backup.restore(saved, exitAfter = null)
        c.close()
        database._conn = null
        (data / "user.db-wal").writeBytes(b("of the old one"))
        patch(backup, "_onDisk", sideEffect = KeyboardInterrupt()) { _ -> assertRaises<KeyboardInterrupt> {
            backup.applyPending()
        } }
        assertTrue(old.exists())
        assertTrue(backup.applyPending(), "the next start goes on")
        assertFalse(old.exists())
        old.writeBytes(b("left by whatever else"))
        c = database.connect(data / "library.db", data / "user.db")
        backup.restore(saved, exitAfter = null)
        assertFalse(old.exists(), "no restore waited: it is of an old one")
    }

    /** A power cut soon after could leave its files empty, and the next start put them in place. */
    @Test fun test_what_was_unpacked_is_on_the_disk_before_it_counts() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        val real = original(os, "fsync"); val seen = mutableSetOf<Any?>()

        fun fsync(fd: Any?) {
            seen.add(os.fstat(int(fd)).stIno)
            real(fd)
        }

        patch(os, "fsync", ::fsync) { _ ->
            backup.restore(saved, exitAfter = null)
        }
        val files = (data / backup.PENDING).rglob("*").filter { p -> p.isFile() }
        assertGreater(len(files), 3)
        assertEqual(files.filter { p -> p.stat().stIno !in seen }.map { p -> p.name }, listOf<Any?>())
    }

    @Test fun test_a_backup_half_unpacked_is_never_applied() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        lateinit var into: Path
        patch(backup, "_check", sideEffect = backup.BackupError("damaged")) { check -> assertRaises<backup.BackupError> {
            backup.restore(saved, exitAfter = null)
        }; into = check.callArgs.args[1] as Path }
        assertEqual(into, data / backup.UNPACKING)
        assertFalse(into.exists())
        into.mkdir()  // the power went while it was unpacked
        (into / "manifest.json").writeText("{\"app\": \"wax-player\"}")
        assertFalse(backup.applyPending())
        assertTrue(backup.restore(saved, exitAfter = null)["restored"], "what was left there is in nobody's way")
        assertFalse(into.exists())
    }

    @Test fun test_a_backup_of_a_newer_version_is_refused() {
        lateinit var saved: Path
        patch(config, "VERSION", "26.12.0") { _ -> patch(backup, "READS_FROM", "26.12.0") { _ ->
            saved = backup.makeZip(config.BACKUP_DIR)
        } }
        patch(config, "VERSION", "26.11.0") { _ -> assertRaisesRegex<backup.BackupError>("""app-2026\.12.*update first""") {
            backup.restore(saved, exitAfter = null)
        } }
        assertFalse((data / backup.PENDING).exists())
        for (version in listOf("26.12.0", "26.12.1", "dev")) {
            patch(config, "VERSION", version) { _ ->
                assertTrue(backup.restore(saved, exitAfter = null)["restored"], version)
            }
        }
    }

    /** A backup made by this version, which says that one. */
    fun madeBy(version: String, readsFrom: String, library: Boolean? = null): Path {
        lateinit var made: Path
        patch(config, "VERSION", version) { _ -> patch(backup, "READS_FROM", readsFrom) { _ ->
            made = backup.makeZip(config.BACKUP_DIR, includeLibrary = library)
        } }
        return made
    }

    /** The same backup, its manifest saying something else, or without one of its files. */
    fun other(saved: Path, vararg more: Pair<String, Any?>, without: String = "", with: Pair<String, String>? = null): Path {
        val other = saved.withName("wax-player-backup-20300101-030000.zip")
        with_(zipfile.ZipFile(saved)) { a -> with_(zipfile.ZipFile(other, "w")) { b ->
            for (n in a.namelist()) {
                var data = a.read(n)
                if (n == "manifest.json") {
                    data = json.dumps(dictOf(*(json.loads(data) as Map<String, Any?>).toList().toTypedArray(), *more).filterValues { it != null }).encode()
                }
                if (n != without) {
                    b.writestr(n, data)
                }
            }
            if (with != null) {
                b.writestr(with.first, with.second)
            }
        } }
        return other
    }

    fun says(zipPath: Path): Any? {
        var said: Any? = null
        with_(zipfile.ZipFile(zipPath)) { z -> said = (json.loads(z.read("manifest.json")) as Map<*, *>)["reads_from"] }
        return said
    }

    @Test fun test_a_backup_of_a_newer_version_that_says_it_can_be_read_here() {
        val saved = madeBy("26.12.0", "26.10.0")
        patch(config, "VERSION", "26.11.0") { _ -> assertTrue(backup.restore(saved, exitAfter = null)["restored"]) }
        for ((version, oldest) in listOf<Pair<String, Any?>>(
            Pair("26.9.0", "26.10.0"), Pair("26.11.0", "26.11.1"), Pair("26.11.0", "26.13.0"), Pair("26.11.0", null), Pair("26.11.0", ""), Pair("26.11.0", "26"),
            Pair("26.11.0", "v26.10.0"), Pair("26.11.0", "26.10.0 "), Pair("26.11.0", 26), Pair("26.11.0", listOf("26.10.0")), Pair("26.11.0", true),
        )) {
            val it = other(saved, "reads_from" to oldest)
            subTest("$version, $oldest") { patch(config, "VERSION", version) { _ -> assertRaisesRegex<backup.BackupError>("update first") {
                backup.restore(it, exitAfter = null)
            } } }
        }
    }

    @Test fun test_what_it_says_counts_also_when_its_own_version_is_no_number() {
        val saved = backup.makeZip(config.BACKUP_DIR)
        patch(config, "VERSION", "26.11.0") { _ ->
            for (version in listOf("dev", "", "28.0", "28.0.0-rc1", "28.0.0 ")) {
                subTest(version) {
                    assertRaisesRegex<backup.BackupError>("update first") {
                        backup.restore(other(saved, "version" to version, "reads_from" to "28.0.0"), exitAfter = null)
                    }
                    assertTrue(backup.restore(other(saved, "version" to version, "reads_from" to "26.10.0"), exitAfter = null)["restored"])
                }
            }
        }
    }

    @Test fun test_what_its_manifest_says_does_not_hide_data_of_another_kind() {
        c.execute("PRAGMA u.user_version = ${profiles.VERSION + 1}")
        c.commit()
        val saved = madeBy("26.12.0", "26.10.0")
        patch(config, "VERSION", "26.11.0") { _ -> assertRaisesRegex<backup.BackupError>("does not know") {
            backup.restore(saved, exitAfter = null)
        } }
    }

    /** 28 keeps its data in another way, and its owner goes back: who else understands it, the older one cannot say. */
    @Test fun test_data_that_a_newer_version_has_written_in() {
        fun start(version: String): Any? {
            var said: Any? = null
            patch(config, "VERSION", version) { _ ->
                backup.beforeNewVersion()
                said = says(backup.makeZip(config.BACKUP_DIR))
            }
            return said
        }

        assertEqual(listOf(start("27.8.0"), start("28.0.0")), listOf(backup.READS_FROM, backup.READS_FROM))
        assertEqual(listOf(start("27.8.0"), start("27.8.0"), start("27.9.0")), listOf<Any?>(null, null, null), "also at the starts after the first")
        assertIsNone(says(_zips().last()), "and the one made when it came back")
        assertEqual(start("28.0.1"), backup.READS_FROM)
        (data / backup.LAST_VERSION).writeText("27.5.0")  // one that knows nothing of this was in between
        assertEqual(listOf(start("27.8.0"), start("27.8.0")), listOf<Any?>(null, null))
    }

    @Test fun test_back_from_a_newer_version_with_settings_that_cannot_be_saved() {
        (data / backup.LAST_VERSION).writeText("28.0.0")
        patch(config, "VERSION", "27.8.0") { _ -> patch(renderers, "saveSettings", sideEffect = OSError("damaged")) {
            val made = backup.beforeNewVersion()
            assertIsNotNone(made, "the data is saved all the same")
            assertIsNone(says(made!!))
        } }
    }

    @Test fun test_data_that_came_with_a_newer_versions_backup() {
        val saved = madeBy("28.0.0", "27.8.0")
        patch(config, "VERSION", "27.9.0") { _ ->
            backup.restore(saved, exitAfter = null)
            assertEqual(says(backup.makeZip(config.BACKUP_DIR)), backup.READS_FROM, "not before it is in place")
            assertTrue(backup.applyPending())
            assertIsNone(says(backup.makeZip(config.BACKUP_DIR)))
        }
    }

    @Test fun test_a_newer_versions_backup_without_settings_leaves_those_that_are_here() {
        renderers.saveSettings("renderer_udn" to "uuid:mine")
        val saved = madeBy("28.0.0", "27.8.0"); val waits = data / backup.PENDING / "settings.json"
        patch(config, "VERSION", "27.9.0") { _ ->
            backup.restore(other(saved, without = "settings.json"), exitAfter = null)
            val s = json.loads(waits.readText()) as Map<*, *>
            assertEqual(Pair(s["renderer_udn"], s["data_newest"]), Pair("uuid:mine", "28.0.0"))
            backup.restore(other(saved, without = "settings.json", with = Pair("settings.json", "{damaged")), exitAfter = null)
            assertEqual(waits.readText(), "{damaged", "as it came")
        }
    }

    @Test fun test_the_library_of_a_newer_version_is_left_out() {
        val saved = madeBy("26.12.0", "26.10.0", library = true); val waits = data / backup.PENDING
        for ((version, comes) in listOf(Pair("26.11.0", false), Pair("26.12.0", true), Pair("26.13.0", true))) {
            subTest(version) { patch(config, "VERSION", version) { _ ->
                backup.restore(saved, exitAfter = null)
                assertEqual(Pair((waits / "user.db").isFile(), (waits / "library.db").isFile()), Pair(true, comes))
            } }
        }
    }

    fun _zips(): List<Path> {
        return config.BACKUP_DIR.glob("${backup.UPDATE_PREFIX}*.zip").sorted()
    }

    /** It is about to go, as the restore makes one more: not before it is read, and not then either. */
    @Test fun test_the_oldest_safety_copy_can_be_restored() {
        val made = backup.makeZip(config.BACKUP_DIR as Path, backup.SAFETY_PREFIX)
        val names = (1 until 6).map { i -> "${backup.SAFETY_PREFIX}2026010$i-030000.zip" }
        for (n in names) {
            (config.BACKUP_DIR / n).writeBytes(made.readBytes())
        }
        made.unlink()
        val r = backup.restore(backup.localFile(names[0]), exitAfter = null)
        assertEqual(r["restored"], names[0])
        assertTrue((data / backup.PENDING / "user.db").isFile())
        val there = config.BACKUP_DIR.glob("${backup.SAFETY_PREFIX}*.zip").map { p -> p.name }.toMutableSet()
        assertEqual(there, (names + listOf(r["safety"])).toMutableSet(), "one more for now")
        backup.restore(backup.localFile(names[4]), exitAfter = null)
        assertEqual(len(config.BACKUP_DIR.glob("${backup.SAFETY_PREFIX}*.zip").toMutableList()), 5)
    }

    @Test fun test_a_restore_that_fails_leaves_no_more_copies_than_others() {
        val bad: Path
        (config.BACKUP_DIR / "wax-player-20260101-030000.zip").also { bad = it }.parent.mkdir(existOk = true)
        bad.writeBytes(b("no zip"))
        val made = backup.makeZip(config.BACKUP_DIR as Path, backup.SAFETY_PREFIX)
        for (i in 1 until 7) {
            (config.BACKUP_DIR / "${backup.SAFETY_PREFIX}2026010$i-030000.zip").writeBytes(made.readBytes())
        }
        assertRaises<backup.BackupError> {
            backup.restore(bad as Path, exitAfter = null)
        }
        assertEqual(len(config.BACKUP_DIR.glob("${backup.SAFETY_PREFIX}*.zip").toMutableList()), 5)
    }

    /** A zip knows no earlier date. */
    @Test fun test_files_and_a_clock_from_before_1980() {
        for (p in listOf(renderers.SETTINGS_FILE, data / "queues" / "evo.json", config.ART_DIR / "abc123-300.jpg")) {
            os.utime(p, Pair(0, 0))
        }
        backup.run()
        assertEqual(backup.status()["error"], "")
        lateinit var p: Path
        patch(time, "time", returnValue = 86400.0) { _ ->  // zipfile's time is the same module
            p = backup.makeZip(config.BACKUP_DIR as Path, "wax-player-early-")
        }
        with_(zipfile.ZipFile(p)) { z ->
            assertEqual(json.loads(z.read("manifest.json"))["app"], "wax-player")
            assertIsNone(z.testzip())
        }
    }

    /** By its name the new one is the oldest then: it stays all the same. */
    @Test fun test_a_clock_that_is_behind_or_far_ahead() {
        backup.saveSettings("keep" to backup.KEEP_CHOICES[0])
        val made = backup.makeZip(config.BACKUP_DIR as Path, "wax-player-early-")
        for ((prefix, n) in listOf(Pair(backup.PREFIX, backup.KEEP_CHOICES[0]), Pair(backup.SAFETY_PREFIX, 5), Pair(backup.UPDATE_PREFIX, 5))) {
            for (i in 0 until n) {
                (config.BACKUP_DIR / "${s(prefix)}202912${f(i + 1, "02")}-030000.zip").writeBytes(made.readBytes())
            }
        }
        for ((n, at) in listOf(86400.0, time.time(), 5e9).withIndex()) {
            patch(time, "localtime", { s: Any? -> time.gmtime(s as Double?) }) { _ -> patch(time, "strftime", stampOf(at)) { _ ->
                val new = config.BACKUP_DIR / backup.run().list<Any?>("done")[0]["name"] as String
                assertTrue(new.isFile())
                val r = backup.restore(new, exitAfter = null)
                assertTrue((config.BACKUP_DIR / r.str("safety")).isFile())
                patch(config, "VERSION", "26.9.$n") { _ ->
                    assertTrue(backup.beforeNewVersion()!!.isFile())
                }
            } }
        }
    }

    @Test fun test_whatever_fails_is_said_and_does_not_stop_the_start() {
        patch(backup, "_writeZip", sideEffect = ValueError("odd")) { _ ->
            assertRaises<backup.BackupError> {
                backup.run()
            }
            assertIn("odd", backup.status()["error"])
            patch(config, "VERSION", "26.9.0") { _ ->
                assertIsNone(backup.beforeNewVersion())
            }
        }
    }

    /** The share it was on is not there: a backup beside it, on this disk, would only look like one. */
    @Test fun test_a_chosen_folder_that_went_is_not_made_again() {
        val share = Path(tmp.name) / "share" / "backups"
        backup.saveSettings("dir" to str(share))
        backup.run()
        assertEqual(len(share.glob("*.zip").toMutableList()), 1)
        share.parent.rename(Path(tmp.name) / "away")
        assertRaises<backup.BackupError> {
            backup.run()
        }
        assertIn("is not there", backup.status()["error"])
        val kept = Path(tmp.name) / "away" / "backups"
        assertRaisesRegex<backup.BackupError>("nothing was restored") {
            backup.restore(next(kept.glob("*.zip").iterator()), exitAfter = null)
        }
        assertFalse((data / backup.PENDING).exists())
        var made: Path? = null
        patch(config, "VERSION", "26.9.0") { _ ->  // it may change the data now: a copy where there is room for one, and where is said
            made = backup.beforeNewVersion()
        }
        assertEqual(made!!.parent, config.BACKUP_DIR)
        assertRegex(backup.status().str("error"), "is not there.* is in ${s(config.BACKUP_DIR)}")
        assertFalse(share.parent.exists())
        backup.saveSettings("dir" to str(share))  // chosen again: made
        backup.run()
        assertEqual(backup.status()["error"], "")
    }

    @Test fun test_a_new_version_backs_the_data_up_before_opening_it() {
        c.close()  // as at a start: nothing has opened the data yet
        database._conn = null
        lateinit var first: Path
        patch(database, "connect", sideEffect = AssertionError("the data was opened")) { _ ->
            patch(config, "VERSION", "dev") { _ ->
                assertIsNone(backup.beforeNewVersion(), "not from a checkout")
            }
            patch(config, "VERSION", "1.0.0") { _ ->
                first = backup.beforeNewVersion()!!
                assertIsNotNone(first, "which version it was is not known: backed up")
                assertIsNone(backup.beforeNewVersion(), "the same version again")
            }
            patch(config, "VERSION", "1.1.0") { _ ->
                assertIsNotNone(backup.beforeNewVersion(), "an update")
            }
            patch(config, "VERSION", "1.0.0") { _ ->
                assertIsNotNone(backup.beforeNewVersion(), "going back is another version too")
            }
        }
        assertEqual(len(_zips()), 3)
        with_(zipfile.ZipFile(first)) { z ->
            assertEqual(z.namelist().toMutableSet(), mutableSetOf("user.db", "settings.json", "queues/evo.json", "covers/abc123-300.jpg", "manifest.json"))
        }
        assertTrue(backup.listLocal().all { b -> truthy(b["safety"]) })
        val pending = data / "check"
        pending.mkdir()
        backup._check(first, pending)  // a backup like the others: it can be restored
        assertEqual(likes(pending / "user.db"), listOf(listOf("A\u001fa")))
    }

    @Test fun test_a_new_install_has_nothing_to_back_up() {
        c.close()
        database._conn = null
        (data / "user.db").unlink()
        patch(config, "VERSION", "1.0.0") { _ ->
            assertIsNone(backup.beforeNewVersion())
        }
        assertEqual((data / backup.LAST_VERSION).readText(), "1.0.0\n")
    }

    @Test fun test_a_full_disk_does_not_stop_the_server() {
        val full = OSError(28, "No space left on device")
        patch(config, "VERSION", "1.1.0") { _ -> patch(backup, "_writeZip", sideEffect = full) { _ ->
            patch(renderers, "saveSettings", sideEffect = full) { _ ->
                assertIsNone(backup.beforeNewVersion())  // no exception: the server goes on and starts
            }
        } }
    }

    @Test fun test_a_half_written_zip_is_not_left_there() {
        fun part(tmp: Any?, libraryDb: Any?, userDb: Any?) {
            (tmp as Path).writeBytes(b("half"))
            throw OSError(28, "No space left on device")
        }

        patch(backup, "_writeZip", ::part) { _ -> assertRaises<OSError> {
            backup.makeZip(config.BACKUP_DIR)
        } }
        assertEqual(config.BACKUP_DIR.iterdir().toMutableList(), listOf<Any?>())
    }

    @Test fun test_the_daily_backup_goes_on_after_any_error() {
        val tries = mutableListOf<Any?>()

        fun failingRun(reason: Any?) {
            tries.add(reason)
            throw listOf(OSError("disk"), KeyError("id"), backup.BackupError("no"))[len(tries).mod(3)]
        }

        class Stop(words: String = "") : BaseException(words)

        // Python puts a Mock in `_wake`'s place; the same of the one thing of it that is waited for
        patch(backup, "run", ::failingRun) { _ -> patch(backup, "_due", returnValue = true) { _ -> patch(backup._wake, "wait", sideEffect = listOf(null, null, null, null, Stop())) { _ ->
            lateinit var target: () -> Any?
            patch(threading, "Thread", returnValue = threading.Thread({})) { thread ->
                backup.startBackground()
                @Suppress("UNCHECKED_CAST")
                run { target = thread.callArgs.kwargs["target"] as () -> Any? }
            }
            assertRaises<Stop> {
                target()
            }
        } } }
        assertEqual(len(tries), 4)
    }

    @Test fun test_a_failed_backup_is_reported_and_tried_again() {
        patch(config, "VERSION", "1.1.0") { _ ->
            patch(backup, "makeZip", sideEffect = OSError("disk full")) { _ ->
                assertIsNone(backup.beforeNewVersion())
            }
            assertIn("disk full", backup.status()["error"])
            assertIsNotNone(backup.beforeNewVersion(), "tried again at the next start")
        }
    }

    @Test fun test_a_damaged_or_strange_backup_is_refused() {
        val bad = config.BACKUP_DIR / "wax-player-backup-20260101-030000.zip"
        config.BACKUP_DIR.mkdir(existOk = true)
        bad.writeBytes(b("not a zip"))
        assertRaises<backup.BackupError> {
            backup.restore(bad as Path, exitAfter = null)
        }
        with_(zipfile.ZipFile(bad, "w")) { z ->
            z.writestr("manifest.json", "{\"app\": \"wax-player\"}")
            z.writestr("user.db", "garbage")
        }
        assertRaises<backup.BackupError> {
            backup.restore(bad as Path, exitAfter = null)
        }
        with_(zipfile.ZipFile(bad, "w")) { z ->
            z.writestr("manifest.json", "{\"app\": \"wax-player\"}")
            z.writestr("../../escape.db", "x")
            z.writestr("user.db", "x")
        }
        assertRaises<backup.BackupError> {
            backup.restore(bad as Path, exitAfter = null)
        }
        val good = backup.makeZip(config.BACKUP_DIR)
        for (manifest in listOf("{not json", "[\"wax-player\"]")) {  // a good database, but a manifest that cannot be read
            with_(zipfile.ZipFile(bad, "w")) { z -> with_(zipfile.ZipFile(good)) { g ->
                z.writestr("user.db", g.read("user.db"))
                z.writestr("manifest.json", manifest)
            } }
            assertRaises<backup.BackupError> {
                backup.restore(bad as Path, exitAfter = null)
            }
        }
        assertFalse((data / backup.PENDING).exists(), "nothing pending: it would be applied at the next start")
        assertRaises<backup.BackupError> {
            backup.localFile("../settings.json")
        }
    }

    @Test fun test_the_api() {
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        addCleanup { httpd.shutdown() }
        val base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"

        fun call(path: String, body: Any? = null, headers: Map<String, String>? = null): Triple<Int, ByteArray, Any?> {
            val data = if (body != null) json.dumps(body).encode() else null
            val req = urllib.request.Request(base + path, data = data, headers = mapOf("Content-Type" to "application/json") + (headers ?: mapOf()))
            try {
                with_(urllib.request.urlopen(req)) { r ->
                    return Triple(r.status, r.read(), r.headers as Any?)
                }
            } catch (e: urllib.error.HTTPError) {
                return Triple(e.code, e.read(), e.headers as Any?)
            }
            throw AssertionError("not reached")
        }

        var (status, body, _) = call("/api/backup/now", dictOf())
        assertEqual(status, 200)
        val name = json.loads(body)["backups"][0]["name"]
        val downloaded = call("/api/backup/download/${s(name)}"); status = downloaded.first; body = downloaded.second
        val headers = downloaded.third as http.client.HTTPMessage
        assertEqual(Triple(status, headers["Content-Type"], body.cut(0, 2)), Triple(200, "application/zip", b("PK")))
        assertEqual(call("/api/backup/now", dictOf(), mapOf("Cf-Connecting-Ip" to "1.2.3.4")).first, 403, "never through the tunnel")
        assertEqual(call("/api/backup/download/${s(name)}", headers = mapOf("Cf-Ray" to "x")).first, 403)
        assertEqual(call("/api/backup/restore", dictOf("name" to name, "confirm" to "yes")).first, 400, "the word must be typed")
        assertEqual(call("/api/backup/settings", dictOf("keep" to 7)).first, 400)
        val last = call("/api/backup"); status = last.first; body = last.second
        assertEqual(Pair(status, json.loads(body)["settings"]["keep"]), Pair(200, 30))
    }

    @Test fun test_a_try_later_than_now_was_made_with_a_wrong_clock() {
        val now = time.time()
        assertTrue(backup._due(now, "00:00", now + 400 * 86400))
    }

    @Test fun test_one_try_a_day_also_when_the_settings_cannot_be_written() {
        val now = time.time()
        patch(renderers, "_write", sideEffect = OSError(28, "No space left on device")) { _ -> patch(backup, "_tried", 0.0) { _ ->
            backup.run("daily")
            assertFalse(backup._due(time.time(), "00:00", backup.status()["last_try"], backup._tried))
            assertGreaterEqual(backup._tried, now)
        } }
    }

    @Test fun test_a_wrong_value_does_not_end_the_daily_backup() {
        renderers.saveSettings("backup_status" to dictOf("last_try" to "yesterday"), "backup" to "often")
        assertEqual(backup.saveSettings("keep" to 5)["keep"], 5)
        val died = mutableListOf<Any?>(); val looked = threading.Event()
        val real = original(backup, "status"); val realDue = original(backup, "_due")
        val seen = { looked.set(); real() }
        lateinit var loop: () -> Any?
        patch(threading, "excepthook", { error: Any?, thread: Any? -> died.add(error) }) { _ -> patch(threading, "Thread", returnValue = threading.Thread({})) { made ->
            backup.startBackground()
            @Suppress("UNCHECKED_CAST")
            run { loop = made.callArgs.kwargs["target"] as () -> Any? }
        } }
        val waits = listOf<Any?>(null).iterator()
        patch(
            backup._wake, "wait", { timeout: Any? -> next(waits) }) { _ -> patch(
            backup, "run") { run -> patch(
            backup, "_due", { now: Any?, at: Any?, tries: Any? -> realDue(now, "00:00", tries) }) { _ -> patch(
            backup, "_tried", 0.0) { _ -> patch(
            backup, "status", seen) { _ ->
            assertRaises<StopIteration> {  // it would look again
                loop()
            }
            assertTrue(looked.isSet())
            run.assertCalledOnceWith("daily")
        } } } } }
    }

    @Test fun test_what_a_killed_backup_left_goes_after_a_day() {
        val d = backup.localDir()
        d.mkdir(existOk = true)
        val old = d / ".wax-player-backup-20260101-000000.zip.part"; val new = d / ".wax-player-backup-20260102-000000.zip.part"; val other = d / ".wax-player-mine.zip.part"
        for (f in listOf(old, new, other)) {
            f.writeBytes(b("x"))
        }
        for (f in listOf(old, other)) {
            os.utime(f, Pair(1, 1))
        }
        backup.makeZip(d)
        assertEqual(listOf(old, new, other).map { f -> f.exists() }, listOf(false, true, true))
    }

    @Test fun test_the_page_waits_for_the_drive_once_a_minute() {
        val asked = Mock(sideEffect = gdrive.DriveError("not reached"))
        addCleanup { backup._driveCache.clear() }
        val on = dictOf(*backup.settings().pairs, "drive_on" to true)
        patch(
            gdrive, "listBackups", asked) { _ -> patch(
            gdrive, "connected", { true }) { _ -> patch(
            backup, "settings", { on }) { _ ->
            assertEqual(listOf(backup.listDrive(), backup.listDrive()), List(2) { Pair(listOf<Any?>(), "not reached") })
        } } }
        asked.assertCalledOnceWith(10.0)  // Python: wait=10; a Kotlin call is seen by place
        val listed = mutableListOf(dictOf("id" to "x", "name" to "wax-player-backup-20260101-000000.zip"))
        patch(gdrive, "listBackups", { wait: Any? -> listed }) { _ -> patch(gdrive, "connected", { true }) { _ ->
            patch(backup, "settings", { on }) { _ ->
                assertEqual(backup.listDrive().second, "not reached")
                patch(gdrive, "changes", gdrive.changes + 1) { _ ->
                    assertEqual(Pair(len(backup.listDrive().first), backup.listDrive().second), Pair(1, ""), "connected anew")
                }
            }
        } }
    }
}


/** What is refused, and what is kept when something fails. */
@RunWith(OwnTests::class)
class BackupEdgesTest : BackupTest() {
    fun zipped(manifest: String, name: String = "x.zip", more: String? = null): Path {
        val p = Path(tmp.name) / name
        with_(zipfile.ZipFile(p, "w")) { z ->
            z.writestr("manifest.json", manifest)
            z.writestr("user.db", b(""))
            if (more != null) {
                z.writestr(zipfile.ZipInfo(more), b(""))
            }
        }
        return p
    }

    @Test fun test_what_the_settings_file_says_wrong_is_not_believed() {
        renderers.saveSettings("backup" to dictOf("time" to "24:00"), "backup_status" to listOf(1))
        assertEqual(backup.settings()["time"], backup.DEFAULTS["time"])
        assertEqual(backup.status(), dictOf("running" to false))
        backup._setStatus("error" to "x")
        assertEqual(backup.status(), dictOf("running" to false, "error" to "x"))
        backup.saveSettings("dir" to "  ")
        assertEqual(Pair(backup.settings()["dir"], backup.localDir()), Pair("", config.BACKUP_DIR))
    }

    @Test fun test_keeping_all_removes_none_and_the_newest_by_name_stay() {
        config.BACKUP_DIR.mkdir()
        val names = listOf(1, 2, 3).map { n -> "${backup.PREFIX}2020010$n-000000.zip" }
        for (name in (names + listOf("${backup.PREFIX}notes.zip"))) {
            (config.BACKUP_DIR / name).writeBytes(b("x"))
        }
        assertEqual(backup.prune(config.BACKUP_DIR, 0), 0)
        assertEqual(backup.prune(config.BACKUP_DIR, 2), 1)
        assertEqual(config.BACKUP_DIR.iterdir().map { p -> p.name }.sorted(), (names.cut(1) + listOf("${backup.PREFIX}notes.zip")).sorted())
        (config.BACKUP_DIR / "${backup.PREFIX}20200104-000000.zip").mkdir()
        assertEqual(backup._localFiles().sorted(), names.cut(1), "no folder and no other file")
        patch(backup, "localDir", returnValue = config.BACKUP_DIR / "nothing") {
            assertEqual(backup._localFiles().sorted(), names.cut(1))
        }
    }

    @Test fun test_on_the_drive_only_our_own_backups_are_removed_and_listed() {
        val files = listOf(3, 1, 2).map { n -> dictOf("name" to "${backup.PREFIX}2020010$n-000000.zip", "id" to str(n)) }.toMutableList()
        files += listOf(dictOf("name" to "holiday.zip", "id" to "h"), dictOf("name" to "${backup.PREFIX}old.zip", "id" to "o"))
        files += listOf(dictOf("name" to "${backup.SAFETY_PREFIX}20190101-000000.zip", "id" to "s"))
        patch(gdrive, "listBackups", returnValue = files) { patch(gdrive, "delete") { delete ->
            assertEqual(backup.pruneDrive(0), 0)
            delete.assertNotCalled()
            assertEqual(backup.pruneDrive(1), 2)
            assertEqual(delete.callArgsList.map { c -> c.args[0] }, listOf("1", "2"))
        } }
        backup.saveSettings("drive_on" to true)
        backup._driveCache.clear()
        addCleanup { backup._driveCache.clear() }
        patch(gdrive, "connected", returnValue = false) { patch(gdrive, "listBackups") { listed ->
            assertEqual(backup.listDrive(), Pair(listOf<Any?>(), ""))
            listed.assertNotCalled()
        } }
        patch(gdrive, "connected", returnValue = true) { patch(gdrive, "listBackups", returnValue = files) {
            assertNotIn("h", backup.listDrive().first.map { f -> f["id"] })
        } }
        assertEqual(backup._created("none"), 0.0)
    }

    @Test fun test_a_zip_with_a_file_out_of_place_is_not_unpacked() {
        var p: Path
        val into = Path(tmp.name) / "into"
        for (name in listOf("/etc/x", "../x", "a/../x", "a/b/c", "a b")) {
            p = zipped("{\"app\": \"wax-player\"}", more = name)  // Python adds it after (mode "a"), which `base` has not
            assertRaisesRegex<backup.BackupError>("unexpected files", msg = name) {
                backup._check(p, into)
            }
            assertFalse(into.exists(), name)
        }
        p = zipped("{\"app\": \"wax-player\"}")
        with_(zipfile.ZipFile(p, "w")) { z ->
            z.writestr("user.db", b(""))
        }
        assertRaisesRegex<backup.BackupError>("not a Wax Player backup") {
            backup._check(p, into)
        }
    }

    @Test fun test_the_daily_backup_runs_only_when_something_is_on_and_it_is_due() {
        class Stop : BaseException()

        class Case(val local: Boolean, val drive: Boolean, val due: Boolean, val runs: Int)

        val loop = patch(threading, "Thread", returnValue = threading.Thread({})) { thread ->
            backup.startBackground()
            @Suppress("UNCHECKED_CAST")
            thread.callArgs.kwargs["target"] as () -> Any?
        }
        for (case in listOf(Case(false, false, true, 0), Case(false, true, true, 1), Case(true, false, false, 0), Case(true, false, true, 1))) {
            patch(
                backup._wake, "wait", sideEffect = listOf(null, Stop())) { patch(
                backup, "settings", returnValue = dictOf("local_on" to case.local, "drive_on" to case.drive, "time" to "03:00")) { patch(
                backup, "_due", returnValue = case.due) { patch(
                backup, "run") { run ->
                assertRaises<Stop> {
                    loop()
                }
                assertEqual(run.callCount, case.runs, Triple(case.local, case.drive, case.due))
            } } } }
        }
    }

    @Test fun test_the_library_and_the_drive_are_switched_in_the_settings() {
        val s = backup.saveSettings("include_library" to true, "drive_on" to true)
        assertEqual(Pair(s["include_library"], s["drive_on"]), Pair(true, true))
        assertRaisesRegex<ValueError>("keep must be") {
            backup.saveSettings("drive_keep" to 7)
        }
        assertEqual(backup.settings()["drive_keep"], backup.DEFAULTS["drive_keep"])
    }

    @Test fun test_a_folder_that_cannot_be_used_is_not_chosen() {
        val taken = Path(tmp.name) / "a-file"
        taken.writeText("x")
        assertRaisesRegex<ValueError>("cannot use") {
            backup.saveSettings("dir" to str(taken / "sub"))
        }
        patch(os, "access", returnValue = false) { assertRaisesRegex<ValueError>("not writable") {
            backup.saveSettings("dir" to str(Path(tmp.name) / "ok"))
        } }
        assertEqual(backup.settings()["dir"], "")
    }

    @Test fun test_a_restore_waits_only_with_its_manifest() {
        val pending = data / backup.PENDING
        pending.mkdir()
        assertFalse(backup.restoreWaits())
        (pending / "manifest.json").writeText("{}")
        assertTrue(backup.restoreWaits())
    }

    @Test fun test_a_database_without_covers_has_none_to_keep() {
        val old = Path(tmp.name) / "old.db"
        sqlite3.connect(str(old)).close()
        assertEqual(backup._chosenCoverFiles(old), listOf<Any?>())
    }

    @Test fun test_a_zip_of_another_program_is_not_restored() {
        for (manifest in listOf("{\"app\": \"other\"}", "[1]")) {
            shutil.rmtree(config.BACKUP_DIR, ignoreErrors = true)  // else the second copy before waits for a new second
            val e = assertRaisesRegex<backup.BackupError>("not a Wax Player backup") {
                backup.restore(zipped(manifest), exitAfter = null)
            }
            assertEqual(e.status, 409)
        }
        assertFalse((data / backup.PENDING).exists())
        assertFalse((data / backup.UNPACKING).exists())
    }

    @Test fun test_a_zip_without_its_database_is_not_restored() {
        val p = Path(tmp.name) / "half.zip"
        with_(zipfile.ZipFile(p, "w")) { z ->
            z.writestr("manifest.json", "{\"app\": \"wax-player\"}")
        }
        assertRaisesRegex<backup.BackupError>("not a Wax Player backup") {
            backup.restore(p, exitAfter = null)
        }
    }

    @Test fun test_nothing_is_restored_inside_another_program() {
        patch(backup, "mayRestart", false) { assertRaisesRegex<backup.BackupError>("another program") {
            backup.restore(zipped("{}"), exitAfter = null)
        } }
        assertFalse(config.BACKUP_DIR.exists(), "not even the copy before")
    }

    @Test fun test_a_restore_starts_again_after_the_answer() {
        class HeldTimer(interval: Number, function: () -> Any?) : threading.Timer(interval, function) {
            var starts = 0

            override fun start() {
                starts += 1
            }
        }

        val p = backup.makeZip(config.BACKUP_DIR)
        val timers = mutableListOf<HeldTimer>()
        val answer = patch(threading, "Timer", { interval: Number, function: () -> Any? -> HeldTimer(interval, function).also { timers.add(it) } }) {
            backup.restore(p, exitAfter = 2.0)
        }
        assertTrue(answer["restarting"])
        assertEqual(timers.map { t -> t.interval }, listOf(2.0))
        patch(backup, "_restart") { restart ->
            timers[0].function()
            restart.assertCalledOnceWith()
        }
        assertEqual(timers[0].starts, 1)
    }

    @Test fun test_the_drive_that_cannot_be_read_restores_nothing() {
        backup.saveSettings("drive_on" to true)
        val listed = dictOf("name" to "wax-player-backup-20260101-030000.zip", "id" to "1", "size" to "3")
        patch(gdrive, "connected", returnValue = true) { patchDict(backup._driveCache, dictOf("at" to time.time(), "error" to "old")) {
            var e = patch(gdrive, "listBackups", sideEffect = gdrive.DriveError("not reached")) { assertRaises<backup.BackupError> {
                backup.restoreDrive("1", exitAfter = null)
            } }
            assertEqual(Pair(e.status, str(e)), Pair(502, "not reached"), "an old failure is asked about again")
            backup._driveCache.clear()
            patch(
                gdrive, "listBackups", returnValue = listOf(listed)) { patch(
                gdrive, "download", sideEffect = gdrive.DriveError("revoked", 401)) { patch(
                backup, "restore") { restore ->
                e = assertRaises<backup.BackupError> {
                    backup.restoreDrive("1", exitAfter = null)
                }
                assertEqual(e.status, 401)
                restore.assertNotCalled()
            } } }
        } }
    }

    @Test fun test_a_restart_follows_a_restore_that_brought_other_settings_of_the_start() {
        patch(backup, "applyPending", returnValue = true) { patch(backup, "_restart") { restart ->
            patch(backup, "_envFile", sideEffect = listOf(b("a"), b("b"))) {
                backup.atStart()
            }
            restart.assertCalledOnceWith()
            patch(backup, "_envFile", sideEffect = listOf(b("a"), b("a"))) {
                backup.atStart()
            }
            restart.assertCalledOnceWith()
        } }
        assertEqual(backup._envFile(), b(""))
    }

    @Test fun test_a_disk_that_cannot_keep_a_file_stops_the_restore_and_a_share_does_not() {
        val folder = Path(tmp.name) / "unpacked"
        folder.mkdir()
        (folder / "user.db").writeBytes(b("x"))
        patch(os, "fsync", sideEffect = OSError(errno.EIO, "broken")) { assertRaises<OSError> {
            backup._onDisk(folder, files = true)
        } }
        patch(os, "fsync", sideEffect = OSError(errno.EINVAL, "no")) {
            backup._onDisk(folder, files = true)
        }
        patch(os, "open", sideEffect = OSError("")) { patch(os, "fsync") { fsync ->
            backup._onDisk(folder)
            fsync.assertNotCalled()
        } }
    }

    @Test fun test_a_library_that_cannot_be_marked_is_said() {
        val library = data / "library.db"
        val out = io.StringIO()
        patch(sqlite3, "connect", sideEffect = sqlite3.OperationalError("locked")) { redirectStdout(out) {
            assertTrue(library.isFile())
            backup._regroupNextScan()
        } }
        assertIn("grouped again at the next change only: locked", out.getvalue())
    }
}

/** The server of `test_the_restored_env_file_counts_at_once`: Python's `-c`. It ends where the data would be opened. */
fun main(args: Array<String>) = sys.main(args) {
    patch(database, "connect", { print("SAID", config.MUSIC_DIR_DISPLAY, os.environ.get("OUTSIDE"), config.HTTP_PORT); sys.exit(0) }) { _ ->
        server.main()
    }
}
