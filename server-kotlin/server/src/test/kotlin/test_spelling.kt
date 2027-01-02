/** Accented names spelled two ways (macOS and a NAS): the owner's data follows the library's spelling after a scan. */
package test_spelling

import base.*
import org.junit.Test
import server.*
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun nfc(s: String): String {
    return unicodedata.normalize("NFC", s)
}


fun nfd(s: String): String {
    return unicodedata.normalize("NFD", s)
}


class RespelledTest : TestCase() {
    @Test fun test_only_a_lost_name_with_one_match_is_respelled() {
        val a = nfd("Café"); val b = nfc("Café")
        assertNotEqual(a, b)
        assertEqual(spelling.respelled(mutableSetOf(a), mutableSetOf(b, "Plain")), dictOf(a to b))
        assertEqual(spelling.respelled(mutableSetOf(b), mutableSetOf(a)), dictOf(b to a))  // the other way too
        assertEqual(spelling.respelled(mutableSetOf(a), mutableSetOf(a, b)), dictOf())  // it is in the library: nothing to do
        assertEqual(spelling.respelled(mutableSetOf("Gone", nfd("Parti é")), mutableSetOf(b)), dictOf())  // not in the library at all
        val both = mutableSetOf(nfc("é") + nfd("é"), nfd("é") + nfc("é"))  // two files that differ only by their spelling
        assertEqual(spelling.respelled(mutableSetOf(nfd("éé")), both), dictOf())
    }

    @Test fun test_characters_windows_does_not_allow() {
        val mac = nfd("Beyoncé - CARTER /01 What?.flac"); val nas = nfc("Beyoncé - CARTER/01 What.flac")
        assertEqual(spelling.respelled(mutableSetOf(mac), mutableSetOf(nas, "Plain")), dictOf(mac to nas))
        assertEqual(spelling.respelled(mutableSetOf(nas), mutableSetOf(mac, "Plain")), dictOf(nas to mac))
        assertEqual(spelling.respelled(mutableSetOf("Who?/1.flac"), mutableSetOf("Who/1.flac")), dictOf("Who?/1.flac" to "Who/1.flac"))  // all ASCII on the Mac
        val shown = """"*:<>?\| ."""
        assertEqual(spelling.same((0 until 10).map { i -> (0xF020 + i).toChar().toString() }.joinToString("")), shown)
    }
}


/** The tags of one album spell its accents in two ways (files from a Mac and from elsewhere): it is one album. */
class TagsTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Triple<Path, Path, Boolean>
    var names = mutableMapOf<String, String>()

    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = Triple(config.MUSIC_DIR, config.ART_DIR, config.METADATA_ONLINE)
        config.MUSIC_DIR = root / "music"; config.ART_DIR = root / "art"; config.METADATA_ONLINE = false
        database.connect(root / "library.db")
        names = mutableMapOf()
        for (n in 1 until 5) {
            val path = config.MUSIC_DIR / "Ada/Ete" / "${f(n, "02d")}.flac"
            path.parent.mkdir(parents = true, existOk = true)
            path.writeBytes(b("x"))
            names[path.name] = (if (n < 3) ::nfc else ::nfd)("Été")
        }
    }

    override fun tearDown() {
        val (MUSIC_DIR_, ART_DIR_, METADATA_ONLINE_) = saved; config.MUSIC_DIR = MUSIC_DIR_; config.ART_DIR = ART_DIR_; config.METADATA_ONLINE = METADATA_ONLINE_
        tmp.cleanup()
    }

    fun probe(path: Path): Dict {
        val name = names.getValue(path.name)
        val spoken = dictOf("title" to "${s(name)} ${s(path.stem)}", "artist" to "${s(name)} Trio", "album" to name, "track" to path.stem)
        return dictOf("format" to dictOf("duration" to "60", "tags" to spoken), "streams" to mutableListOf(dictOf("codec_type" to "audio", "codec_name" to "flac")))
    }

    fun scan(): Dict {
        patch(media, "about", ::probe) {
            return scanner.scan()
        }
    }

    @Test fun test_one_album_and_one_artist() {
        scan()
        assertEqual(database.query("SELECT * FROM albums").map { a -> Pair(a["title"], a["track_count"]) }, listOf(Pair(nfc("Été"), 4)))
        assertEqual(len(database.query("SELECT DISTINCT artist FROM tracks")), 1)
    }

    /** A library read by an earlier version. */
    fun before(names: Map<String, String>? = null) {
        this.names.putAll(names ?: mapOf())
        patch(tags, "nfc", { s: String? -> s ?: "" }) {
            scan()
        }
    }

    fun updated(): Dict {
        database.lock().hold {
            database.conn().execute("PRAGMA main.user_version = 6")
        }
        return scan()
    }

    @Test fun test_a_cover_that_somebody_chose_is_kept() {
        before()
        for (a in database.query("SELECT key, title FROM albums")) {
            val mine = !eq(a["title"], nfc(a.str("title")))
            covers._store(a["key"] as String, if (mine) "mine" else "found", if (mine) "upload" else "deezer", "", !mine)
        }
        updated()
        assertEqual(database.query("SELECT digest, auto FROM u.album_covers").map { r -> Pair(r["digest"], r["auto"]) }, listOf(Pair("mine", 0)))
    }

    /** What is remembered of the files that went is spelled as they were read. Two tracks: their titles must agree too. */
    @Test fun test_a_folder_renamed_just_before_the_update() {
        (config.MUSIC_DIR / "Ada/Ete/03.flac").unlink()
        (config.MUSIC_DIR / "Ada/Ete/04.flac").unlink()
        before(names.keys.toList().associateWith { nfd("Été") })
        val old = database.query("SELECT id, key FROM albums")[0]
        userdata.setLike("album", long(old["id"]), true)
        database.lock().hold {
            database.conn().execute("INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, -14, 'r128', 2, 1)", old["key"])
            database.conn().commit()
        }
        (config.MUSIC_DIR / "Ada/Ete").rename(config.MUSIC_DIR / "Ada/Summer")
        updated()
        val key = database.query("SELECT key FROM albums")[0].str("key")
        assertTrue(key.startsWith("Ada/Summer"))
        assertEqual(database.query("SELECT key FROM u.likes WHERE kind = 'album'").map { r -> r["key"] }, listOf(key))
        assertEqual(database.query("SELECT album_key FROM u.album_loudness").map { r -> r["album_key"] }, listOf(key))
    }

    /** A library read before the tags were spelled one way. No file is read again. */
    @Test fun test_an_album_that_was_two_comes_together_with_all_that_is_about_it() {
        before()
        val two = database.query("SELECT id, key, title FROM albums")
        assertEqual(len(two), 2)
        val other = two.first { a -> !eq(a["title"], nfc(a.str("title"))) }
        userdata.setLike("album", long(other["id"]), true)
        assertEqual(updated()["probed"], 0)
        val albums = database.query("SELECT title, track_count, key IN (SELECT key FROM u.likes WHERE kind = 'album') AS liked FROM albums")
        assertEqual(albums.map { a -> a.values.toList() }, listOf(Triple(nfc("Été"), 4, 1)))
    }
}


/** A library scanned with the names as a NAS has them (NFC), and the owner's data as macOS wrote it (NFD). */
class FollowTest : TestCase() {
    lateinit var root: Path
    lateinit var path: String
    lateinit var key: String

    val FOLDER = "Zoë/Déjà vu"

    override fun setUp() {
        skipUnless(FFMPEG, "ffmpeg needed to make test files")
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        val music = config.MUSIC_DIR; val art = config.ART_DIR; val online = config.METADATA_ONLINE; val settings = renderers.SETTINGS_FILE

        fun restore() {
            config.MUSIC_DIR = music; config.ART_DIR = art; config.METADATA_ONLINE = online; renderers.SETTINGS_FILE = settings
        }

        addCleanup { restore() }
        config.MUSIC_DIR = root / "music"; config.ART_DIR = root / "art"; config.METADATA_ONLINE = false
        renderers.SETTINGS_FILE = root / "settings.json"
        config.ART_DIR.mkdir()
        track(nfc("${s(FOLDER)}/01 Été.flac"), "Été", "Déjà vu")
        track("Plain/01 One.flac", "One", "Plain")
        database.connect(root / "library.db", root / "user.db")
        scanner.scan()
        path = nfc("${s(FOLDER)}/01 Été.flac")
        key = database.query("SELECT key FROM albums").filter { r -> !r.str("key").isascii() }.map { r -> r.str("key") }.first()
        assertIn(path, database.query("SELECT path FROM tracks").map { r -> r["path"] }.toMutableSet())
    }

    fun track(rel: String, title: String, album: String) {
        val p = config.MUSIC_DIR / rel
        p.parent.mkdir(parents = true, existOk = true)
        subprocess.run(
            listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono", "-t", "0.2", "-metadata", "title=${s(title)}",
             "-metadata", "artist=Artist", "-metadata", "album=${s(album)}", str(p)), check =
            true,
        )
    }

    fun runSql(sql: String, vararg args: Any?) {
        database.lock().hold {
            database.conn().execute(sql, *args)
            database.conn().commit()
        }
    }

    fun column(table: String, column: String): List<Any?> {
        return database.query("SELECT ${s(column)} FROM u.${s(table)} ORDER BY rowid").map { r -> r[column] }
    }

    fun macData(path: String, key: String) {
        runSql("INSERT INTO u.likes (kind, key, created) VALUES ('track', ?, 1)", path)
        runSql("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 1)", key)
        runSql("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'calm', 1)", key)
        runSql("INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, ?, 't', 'a', 'b', 9, 1)", path, key)
        runSql("INSERT INTO u.listens (track_path, album_key, title, artist, album, started_at, ended_at) VALUES (?, ?, 't', 'a', 'b', 1, 2)", path, key)
        runSql("INSERT INTO u.album_covers VALUES (?, 'abc', 'apple', '', 1, 0)", key)
        runSql("INSERT INTO u.album_info VALUES (?, 'found', '{}', 1, '')", key)
        runSql("INSERT INTO u.album_loudness VALUES (?, -12, 'r128', 1, 1)", key)
        runSql("INSERT INTO u.album_discogs VALUES (?, 'master', 5, 1)", key)
        runSql("INSERT INTO u.album_labels VALUES (?, 'm', '[]', '', 1)", key)
        runSql("INSERT INTO u.playlist_tracks VALUES (?, 1, 0, ?, 't', 'a', 'b', 9, 1, '', NULL)", key, path)
        runSql("INSERT INTO u.album_set_tracks VALUES (?, ?, 1)", key, path)
    }

    @Test fun test_everything_follows_on_a_scan_that_found_nothing_new() {
        macData(nfd(path), nfd(key))
        scanner.scan()  // no file changed: a backup restored on a library that was already scanned
        assertEqual(column("likes", "key"), listOf(path, key))
        for (table in listOf("plays", "listens")) {
            assertEqual(Pair(column(table, "track_path"), column(table, "album_key")), Pair(listOf(path), listOf(key)), table)
        }
        assertEqual(database.query("SELECT track_path FROM u.playlist_tracks").map { r -> r["track_path"] }, listOf(path))
        assertEqual(database.query("SELECT track_path FROM u.album_set_tracks").map { r -> r["track_path"] }, listOf(path))
        for (table in listOf("album_tags", "album_covers", "album_info", "album_loudness", "album_discogs", "album_labels")) {
            assertEqual(column(table, "album_key"), listOf(key), table)
        }
    }

    @Test fun test_no_other_data_is_touched() {
        val plain = database.query("SELECT key FROM albums").filter { r -> r.str("key").isascii() }.map { r -> r.str("key") }.first()
        macData("Plain/01 One.flac", plain)
        macData(nfd("Gone/Été.flac"), nfd("Gone\u001fété"))  // an album that is no longer there keeps its data
        val before = listOf("likes", "plays", "listens", "album_tags", "album_covers").associate { t -> t to database.query("SELECT * FROM u.$t") }.toMutableMap()
        val lines = database.query("SELECT playlist, track_path FROM u.playlist_tracks ORDER BY 1")
        scanner.scan()
        assertEqual(database.query("SELECT playlist, track_path FROM u.playlist_tracks ORDER BY 1"), lines)
        assertEqual(before, before.keys.associateWith { t -> database.query("SELECT * FROM u.$t") })
    }

    @Test fun test_what_the_library_spelling_has_already_wins() {
        runSql("INSERT INTO u.album_covers VALUES (?, 'old', 'apple', '', 1, 0)", nfd(key))
        runSql("INSERT INTO u.album_covers VALUES (?, 'new', 'apple', '', 2, 0)", key)
        scanner.scan()
        val rows = database.query("SELECT * FROM u.album_covers").associate { r -> r["album_key"] to r["digest"] }.toMutableMap()
        assertEqual(rows, mutableMapOf(key to "new", nfd(key) to "old"))
    }

    @Test fun test_a_set_made_by_the_owner_gets_its_discs_again() {
        val plain = database.query("SELECT key FROM albums").filter { r -> r.str("key").isascii() }.map { r -> r.str("key") }.first()
        runSql("INSERT INTO u.album_sets (id, title, artist, cover, created) VALUES ('s1', 'Both', 'Artist', ?, 1)", nfd(key))
        for ((at, k) in listOf(plain, nfd(key)).withIndex()) {
            val i = at + 1
            runSql("INSERT INTO u.album_set_discs (set_id, disc_key, position) VALUES ('s1', ?, ?)", k, i)
        }
        scanner.scan()
        assertEqual(database.query("SELECT key FROM albums").map { r -> r["key"] }, listOf(albumsets.setKey("s1")))
        assertEqual(database.query("SELECT disc_key FROM set_discs").map { r -> r["disc_key"] }.toMutableSet(), mutableSetOf(plain, key))
        assertEqual(column("album_sets", "cover"), listOf(key))
    }

    @Test fun test_sets_of_a_restored_backup_are_laid_though_no_file_changed() {
        val saved = Pair(config.DATA_DIR, config.BACKUP_DIR)
        addCleanup { config.DATA_DIR = saved.first; config.BACKUP_DIR = saved.second }
        config.DATA_DIR = root; config.BACKUP_DIR = root / "backups"
        runSql("INSERT INTO u.album_sets (id, title, artist, created) VALUES ('s1', 'Both', 'Artist', 1)")
        for ((at, r) in database.query("SELECT key FROM albums").withIndex()) {
            val i = at + 1
            runSql("INSERT INTO u.album_set_discs (set_id, disc_key, position) VALUES ('s1', ?, ?)", r["key"], i)
        }
        val zipped = backup.makeZip(config.BACKUP_DIR as Path)
        runSql("DELETE FROM u.album_sets")
        runSql("DELETE FROM u.album_set_discs")
        scanner.scan()
        assertEqual(database.counts()["albums"], 2)
        backup.restore(zipped, exitAfter = null)
        database.conn().close()
        database._conn = null
        assertTrue(backup.applyPending())
        database.connect(root / "library.db", root / "user.db")
        scanner.scan()
        assertEqual(database.query("SELECT title FROM albums").map { r -> r["title"] }, listOf("Both"))
    }

    @Test fun test_a_box_found_online_keeps_its_discs() {
        val folder = nfd(FOLDER); val parent = nfd("Zoë")
        runSql(
            "INSERT INTO u.box_sets (parent, signature, status, title, artist, discs, fetched_at) VALUES (?, ?, 'found', 'The Box', 'Artist', ?, 1)",
            parent, json.dumps(listOf(listOf(folder, 0, 1))), json.dumps(dictOf("${s(folder)}\u001f0" to 1, "${s(folder)}\u001f1" to 1)),
        )
        scanner.scan()
        val row = database.query("SELECT * FROM u.box_sets")[0]
        assertEqual(row["parent"], nfc("Zoë"))
        assertEqual(json.loads(row.str("signature")), listOf(listOf(nfc(FOLDER), 0, 1)))
        assertEqual(json.loads(row.str("discs")).toMutableSet(), mutableSetOf(nfc("${s(FOLDER)}\u001f0"), nfc("${s(FOLDER)}\u001f1")))
        assertIn("The Box", database.query("SELECT title FROM albums").map { r -> r["title"] }.toMutableSet())  // grouped again in the same scan
    }

    @Test fun test_a_saved_queue_finds_its_tracks() {
        val ids = database.trackIdsByPath(listOf(nfd(path), "Plain/01 One.flac", nfd("Gone/é.flac")))
        assertEqual(ids.toMutableSet(), mutableSetOf(nfd(path), "Plain/01 One.flac"))
        assertEqual(database.getTrack(long(ids[nfd(path)]))["path"], path)
    }
}


/** When a like was said follows the name it was said of, and the later time stays. */
class ChangesFollowTest : TestCase() {
    @Test fun test_the_later_of_the_two_stays() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        val old = nfd("Café/1.flac"); val new = nfc("Café/1.flac")
        val c = database.conn()
        userdata.changed(c, "track", "main", old as String, 200.0)
        userdata.changed(c, "track", "main", new as String, 100.0)
        userdata.changed(c, "album", "main", old as String, 50.0)
        assertEqual(spelling._follow(c, spelling.TRACK_COLUMNS, mutableSetOf(new)), 1)
        val rows = c.execute("SELECT what, key, at FROM u.last_changes").map { r -> r.toList() }.toMutableSet()
        assertEqual(rows, mutableSetOf(Triple("track", new, 200.0), Triple("album", old, 50.0)))
    }
}
