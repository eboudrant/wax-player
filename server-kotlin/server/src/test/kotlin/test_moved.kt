/** An album whose folder is renamed or moved keeps what the owner gave it: found by its files, with one match only. */
package test_moved

import base.*
import base.email.message.Message
import org.junit.Test
import server.*
import testing.*

val NOW = time.time()


/** The tags of a pretend file, written in it: title, album, artist, track number; its length follows its size. */
fun _probed(libs: List<libraries.Root>, vpath: String, cueCache: Any?, cueLock: Any?): Dict {
    val path = libraries.real(vpath, libs)!!
    val (title, album, artist, number) = path.readText().split("|").cut(0, 4)
    return dictOf(
        "title" to title, "artist" to artist, "album" to album, "album_artist" to artist, "track_no" to int(number), "disc_no" to 0, "year" to 2001,
        "genre" to "", "duration" to truediv(path.stat().stSize, 7), "codec" to "flac", "sample_rate" to 44100, "bits" to 16, "channels" to 2, "has_art" to 0,
    )
}


/** One rule at a time, on what the library knows. */
class DecisionsTest : TestCase() {
    lateinit var c: sqlite3.Connection

    override fun setUp() {
        c = sqlite3.connect(":memory:")
        addCleanup { c.close() }
        c.rowFactory = sqlite3.Row
        c.execute("CREATE TABLE tracks (id INTEGER PRIMARY KEY, path TEXT)")
        for (patch in listOf(patcher(moved, "_ids", mutableMapOf<String, Long>()), patcher(moved, "_newest", 10L), patcher(moved, "_queued", setOf(13L)))) {
            patch.start()
            addCleanup { patch.stop() }
        }
    }

    fun ids(): Map<Any?, Any?> {
        return c.execute("SELECT * FROM tracks").associate { r -> r["path"] to r["id"] }.toMutableMap()
    }

    @Test fun test_a_track_gets_its_id_back_only_when_it_is_new_and_nobody_holds_one_of_the_two() {
        c.executemany(
            "INSERT INTO tracks VALUES (?, ?)",
            listOf(Pair(11, "new"), Pair(12, "same"), Pair(9, "older"), Pair(13, "queued"), Pair(14, "taken"), Pair(2, "other"), Pair(15, "stays"), Pair(16, "kept")),
        )
        moved._ids.putAll(mapOf("a" to 1L, "b" to 12L, "c" to 3L, "d" to 4L, "e" to 2L, "stays" to 5L, "f" to 6L))
        val pairs = mapOf("a" to "new", "b" to "same", "c" to "older", "d" to "queued", "e" to "taken", "stays" to "kept", "f" to "nowhere", "g" to "kept")
        patch(moved, "renumbered", false) {
            moved._keepIds(c, pairs)
            assertTrue(moved.renumbered)
        }
        assertEqual(ids(), dictOf("new" to 1, "same" to 12, "older" to 9, "queued" to 13, "taken" to 14, "other" to 2, "stays" to 15, "kept" to 16))
    }

    @Test fun test_only_a_track_of_the_library_is_remembered_by_its_id() {
        c.execute("CREATE TABLE gone_tracks (${moved._FIELDS}, gone_at)")
        c.execute("ALTER TABLE tracks ADD COLUMN home_key TEXT DEFAULT ''")
        for (column in listOf("size", "duration", "title", "disc_no", "track_no")) {
            c.execute("ALTER TABLE tracks ADD COLUMN $column DEFAULT 0")
        }
        c.execute("INSERT INTO tracks (id, path) VALUES (3, 'here')")
        patch(moved, "going", sharedMap<Long, String>()) {
            moved.remember(c, listOf("here", "never"))
            assertEqual(Pair(moved._ids, moved.going), Pair(dictOf("here" to 3), mutableMapOf(3 to "here")))
        }
    }

    @Test fun test_what_the_owner_gave_a_single_song_is_the_albums_own() {
        for ((table, col, _) in moved._OWN) {
            c.execute(if (col !in listOf("kind", "key", "auto")) "CREATE TABLE IF NOT EXISTS ${s(table)} (${s(col)}, kind, key, auto)" else 
                           "CREATE TABLE IF NOT EXISTS ${s(table)} (kind, key, auto)")
        }
        c.execute("ATTACH ':memory:' AS u")
        for ((table, col, _) in moved._OWN) {
            val columns = ", ".join(listOf(col, "kind", "key", "auto").distinct())
            c.execute("CREATE TABLE u.${s(table)} ($columns)")
        }
        c.execute("CREATE TABLE u.playlist_tracks (track_path)")
        c.execute("CREATE TABLE u.track_edits (track_path)")
        assertFalse(moved._hasOwn(c, "k", listOf("p")))
        for (sql in listOf("INSERT INTO u.likes (kind, key) VALUES ('track', 'p')", "INSERT INTO u.playlist_tracks VALUES ('p')",
                    "INSERT INTO u.track_edits VALUES ('p')")) {
            c.execute(sql)
            assertTrue(moved._hasOwn(c, "k", listOf("q", "p")), sql)
            c.execute("DELETE FROM ${sql.split()[2]}")
        }
    }

    /** A row, as the server asks for one. */
    fun track(path: String, key: String = "k", title: String = "T", size: Int = 1): sqlite3.Row {
        return c.execute("SELECT ? AS path, ? AS home_key, ? AS size, ? AS duration, ? AS title, 0 AS disc_no, 0 AS track_no", path, key, size, 1.0, title).fetchone()!!
    }

    @Test fun test_a_name_that_is_gone_goes_to_the_one_track_of_the_same_sound() {
        val was = listOf(Pair("one", 1), Pair("two-a", 2), Pair("two-b", 2), Pair("three", 3), Pair("stays", 4)).associate { (p, n) -> p to track(p, size = n) }.toMutableMap()
        val now = listOf(Pair("ONE", 1), Pair("TWO", 2), Pair("THREE-a", 3), Pair("THREE-b", 3), Pair("stays", 4)).associate { (p, n) -> p to track(p, size = n) }.toMutableMap()
        now["elsewhere"] = track("elsewhere", key = "other")
        assertEqual(moved._onlyGone(was, now, mutableSetOf("k")), dictOf("one" to "ONE"))
    }
}


open class MovedCase : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var music: Path
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        music = root / "music"
        music.mkdir()
        addCleanup { clear() }
        for ((target, name, value) in listOf(
            Triple(config, "MUSIC_DIR", music),
            Triple(config, "MUSIC_DIR_DISPLAY", str(music)),
            Triple(config, "ART_DIR", root / "art"),
            Triple(config, "METADATA_ONLINE", false),
            Triple(renderers, "SETTINGS_FILE", root / "settings.json"),
            Triple(scanner, "_probeOne", { libs: List<libraries.Root>, vpath: String, cache: Any?, lock: Any? -> _probed(libs, vpath, cache, lock) }),
            Triple(scanner, "_albumsComplete", Mock()),
        )) {
            val p = patcher(target, name, value)
            p.start()
            addCleanup { p.stop() }
        }
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        clear()
    }

    companion object {
        fun clear() {
            for (kept in listOf(scanner._seen, scanner._arriving, scanner._dirs, scanner._damaged, scanner._tries, scanner._lost, moved._ids)) {
                kept.clear()
            }
        }
    }

    open fun album(folder: String, title: String = "Orbits", artist: String = "Ada", songs: List<String> = listOf("Dawn", "Glass", "Moon"), pad: Int = 0) {
        (music / folder).mkdir(parents = true, existOk = true)
        for ((i, song) in songs.withIndex()) {
            val n = i + 1
            val f = (music / folder) / "${f(n, "02d")}.flac"
            f.writeText("$song|$title|$artist|$n|${"x".repeat(n * 10 + pad)}")
            os.utime(f, Pair(NOW - 9999, NOW - 9999))
        }
    }

    open fun scan(): Dict {
        return scanner.scan()
    }

    open fun key(folder: String): String {
        val rows = database.query("SELECT DISTINCT home_key FROM tracks WHERE folder = ?", folder)
        assertEqual(len(rows), 1, folder)
        return rows[0].str("home_key")
    }

    /** What an owner adds to an album, a bit of everything. */
    open fun give(folder: String) {
        val key = this.key(folder); val path = "$folder/02.flac"
        database.lock().hold {
            val c = database.conn()
            c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'album', ?, 1)", key)
            c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", path)
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 1)", key)
            c.execute("INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, ?, '', '', '', 9, 1)", path, key)
            c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'mine', 'upload', '', 1, 0)", key)
            val track = c.execute("SELECT id FROM tracks WHERE path = ?", path).fetchone()[0]
            playlists.create(dictOf("name" to folder, "track_ids" to mutableListOf(track)))
            albumedits.put(c, key, "year", 1999, 2001)
            c.commit()
        }
    }

    open fun assertHas(folder: String, track: String = "02.flac") {
        val key = this.key(folder); val path = "$folder/$track"
        for ((table, col, value) in listOf(
            Triple("likes", "key", key), Triple("likes", "key", path), Triple("album_tags", "album_key", key), Triple("plays", "album_key", key),
            Triple("plays", "track_path", path), Triple("album_covers", "album_key", key), Triple("album_edits", "album_key", key),
            Triple("playlist_tracks", "track_path", path),
        )) {
            val rows = database.query("SELECT ${s(col)} FROM u.${s(table)} /* every profile */ WHERE ${s(col)} = ?", value)
            assertEqual(len(rows), 1, "${s(table)} ${repr(value)}")
        }
        val album = database.query("SELECT year, art_hash FROM albums WHERE key = ?", key).single()
        assertEqual(album, dictOf("year" to 1999, "art_hash" to "mine"), "shown at once, not at the next scan")
    }

    open fun assertLeft(key: Any?) {
        assertEqual(len(database.query("SELECT 1 FROM u.album_tags WHERE album_key = ?", key)), 1, "kept under the old key")
    }

    open fun gone(): Int {
        return len(database.query("SELECT 1 FROM gone_tracks"))
    }

    /** Two singles in a folder that are one box set, as the lookup online found. */
    open fun _box(top: String = "Ada") {
        album("$top/Singles/Dawn", "Dawn", songs = listOf("Dawn", "Dawn (long)"))
        album("$top/Singles/Glass", "Glass", songs = listOf("Glass", "Glass (long)", "Kite"), pad = 50)
        scan()
        val cand = boxsets.candidates()["$top/Singles"]!!
        val discs = items(cand["discs"]).withIndex().associate { (n, x_) -> val (folder, disc, _) = x_; "${s(folder)}\u001f${s(disc)}" to 2 - n }.toMutableMap()
        boxsets._store("$top/Singles", cand["signature"] as String, "found", dictOf("mbid" to "m", "title" to "The Singles", "artist" to "Ada", "discs" to discs))
        scanner.rebuildAlbums()
    }

    open fun _shown(): List<Dict> {
        return database.query("SELECT title, folder FROM albums ORDER BY title")
    }

    open fun ids(folder: String): Map<String, Long> {
        return database.query("SELECT id, title FROM tracks WHERE folder = ? ORDER BY path", folder).associate { r -> r.str("title") to r.long("id") }
    }

    open fun queue(folder: String): Pair<player.Player, Path> {
        val file = music.parent / "queue.json"
        val p = player.Player(file, poll = false)
        p.queue = player._entries(ids(folder).values.toList()).toMutableList(); p.index = 1
        p.version += 1
        p._saveQueue()
        return Pair(p, file)
    }

    open fun giveTag(folder: String) {
        database.lock().hold {
            val c = database.conn()
            c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 1)", key(folder))
            c.commit()
        }
    }

    open fun lines(playlist: Any?): List<Any?> {
        return items(playlists.get(playlist as String)["items"]).map { i -> if (i["id"] != null) i["title"] else null }
    }

    /** The files of Ada's album in this order from now on: 01, 02... A name with a "+" is a new song. */
    open fun numbered(vararg names: String) {
        val folder = music / "Ada - Orbits"
        val songs = folder.glob("*.flac").associate { f -> f.readText().split("|")[0] to f.readText() }
        val times = folder.glob("*.flac").associate { f -> f.readText().split("|")[0] to f.stat().stMtime }
        for (f in folder.glob("*.flac")) {
            f.unlink()
        }
        for ((i, name) in names.withIndex()) {
            val n = i + 1
            val text = songs[name] or { "$name|Orbits|Ada|$n|${"y".repeat(200 + n)}" }
            val f = folder / "${f(n, "02d")}.flac"
            f.writeText(text!!)
            val at = times[name] ?: (NOW - 500)
            os.utime(f, Pair(at, at))
        }
    }

    /** A like and a playlist of all four, and the plays of each. */
    open fun everything(): Any? {
        album("Ada - Orbits", songs = listOf("Dawn", "Glass", "Moon", "Rust"))
        scan()
        val rows = database.query("SELECT id, path, title, home_key FROM tracks ORDER BY path")
        database.lock().hold {
            val c = database.conn()
            for (r in rows.cut(1, 3)) {  // Glass and Moon
                c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", r["path"])
            }
            for (r in rows) {
                c.execute(
                    "INSERT INTO u.plays (track_path, album_key, title, artist, album, duration, played_at) VALUES (?, ?, ?, '', '', 9, 1)",
                    r["path"], r["home_key"], r["title"],
                )
            }
            c.commit()
        }
        return playlists.create(dictOf("name" to "All", "track_ids" to rows.map { r -> r["id"] }))["id"]
    }

    open fun assertWithTheMusic(liked: List<String> = listOf("Glass", "Moon")) {
        val got = database.query("SELECT t.title FROM u.likes l /* every profile */ JOIN tracks t ON t.path = l.key ORDER BY t.title")
        assertEqual(got.map { r -> r["title"] }.toList(), liked)
        for (r in database.query("SELECT t.title, p.title AS was FROM u.plays p /* every profile */ JOIN tracks t ON t.path = p.track_path")) {
            assertEqual(r["title"], r["was"])
        }
    }

    /** A like for each file: afterwards none may have joined another. */
    open fun likedByName(): List<String> {
        database.lock().hold {
            for (r in database.query("SELECT path FROM tracks")) {
                database.conn().execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", r["path"])
            }
            database.conn().commit()
        }
        return likes()
    }

    open fun likes(): List<String> {
        return database.query("SELECT key FROM u.likes /* every profile */").map { r -> r.str("key") }.sorted()
    }

    /** The album's files written anew: (title, sound, album) each. */
    open fun put(vararg files: Triple<String, String, String>) {
        val folder = music / "Ada - Orbits"
        folder.mkdir(existOk = true)
        for (f in folder.glob("*.flac")) {
            f.unlink()
        }
        for ((i, x_) in files.withIndex()) {
            val n = i + 1
            val (title, sound, album) = x_
            val f = folder / "${f(n, "02d")}.flac"
            f.writeText("$title|$album|Ada|$n|$sound")
            val at = NOW - 500 - n * len(title + album + sound)
            os.utime(f, Pair(at, at))
        }
    }

    /** The songs have new numbers, and Moon cannot be read in its new place while this goes on. */
    open fun oneCannotBeRead(opens: Boolean = false): Pair<Any?, () -> Unit> {
        val p = everything()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")

        val probe = { libs: List<libraries.Root>, vpath: String, cache: Any?, lock: Any? ->
            if (vpath == "Ada - Orbits/04.flac") null else _probed(libs, vpath, cache, lock)
        }

        val probes = patcher(scanner, "_probeOne", probe)
        val opening = patcher(scanner, "_opens", { rel: Any?, libs: Any? -> opens })
        probes.start()
        opening.start()
        val lost = { opening.stop(); probes.stop() }
        addCleanup { patchStopall() }
        scan()
        scan()  // a second look before it can be read settles nothing
        return Pair(p, lost)
    }

    open fun look(vararg folders: String): Dict {
        return scanner.scan(settle = true, folders = folders.toMutableSet())
    }
}

open class MovedTest : MovedCase() {

    @Test fun test_a_renamed_folder() {
        album("Ada - Orbits")
        album("Other", "Other", "Kite", pad = 100)
        scan()
        give("Ada - Orbits")
        (music / "Ada - Orbits").rename(music / "2001 Orbits")
        scan()
        assertHas("2001 Orbits")
        assertEqual(gone(), 0)
        val told = items(moved.listing()["albums"]).single()
        assertEqual(Triple(told["title"], told["from_folder"], told["to_folder"]), Triple("Orbits", "Ada - Orbits", "2001 Orbits"))
        assertEqual(told["album_id"], database.query("SELECT id FROM albums WHERE key = ?", key("2001 Orbits"))[0]["id"])
    }

    /** It fell apart into its discs until it was looked up again, and what it had stayed behind. */
    @Test fun test_a_box_set_found_online_goes_with_its_folder() {
        _box()
        assertEqual(_shown(), listOf(dictOf("title" to "The Singles", "folder" to "Ada/Singles/Glass")), "where its first disc is")
        database.lock().hold {
            database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) SELECT key, 'night', 1 FROM albums")
            database.conn().commit()
        }
        for ((old, new, quiet) in listOf(Triple("Ada/Singles", "Ada/All singles", false), Triple("Ada", "A/Ada", true))) {
            (music / "A").mkdir(existOk = true)
            (music / old).rename(music / new)
            if (quiet) {
                scanner.scan(folders = listOf("Ada", "A/Ada").flatMap { top -> listOf("", "/Dawn", "/Glass").map { sub -> "$top/All singles$sub" } }.toMutableSet() + mutableSetOf("Ada", "A", "A/Ada"))
            } else {
                scan()
            }
            val place = mapOf(false to "Ada/All singles", true to "A/Ada/All singles")[quiet]
            assertEqual(_shown(), listOf(dictOf("title" to "The Singles", "folder" to "${s(place)}/Glass")))
            assertEqual(len(database.query("SELECT 1 FROM albums JOIN u.album_tags ON album_key = key")), 1, "with what it had")
            val lookup: Mock
            patch(config, "METADATA_ONLINE", true) { patch(boxsets, "lookup") { m ->
                lookup = m
                assertFalse(boxsets.runPass())
            } }
            lookup.assertNotCalled()
        }
    }

    @Test fun test_one_disc_of_a_box_set_renamed() {
        _box()
        (music / "Ada/Singles/Dawn").rename(music / "Ada/Singles/2 Dawn")
        scan()
        assertEqual(_shown().map { a -> a["title"] }, listOf("The Singles"))
        assertEqual(boxsets.toLookUp(boxsets.candidates()), listOf<Any?>())
    }

    /** A copy of it that is an album of its own, or one that the owner took out. */
    @Test fun test_a_disc_outside_the_box_is_none_of_it() {
        for (takeOut in listOf(false, true)) {
            subTest("take_out" to takeOut) {
                doCleanups()
                setUp()
                _box()
                val disc = music / "Ada/Singles/Dawn"; val there = music / "Mix/Dawn"
                there.parent.mkdir()
                if (takeOut) {
                    disc.rename(there)
                } else {
                    shutil.copytree(disc, there)
                    scan()
                    database.lock().hold {
                        database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 1)", key("Mix/Dawn"))
                        database.conn().commit()
                    }
                    shutil.rmtree(disc)
                }
                scan()
                assertIn(dictOf("title" to "Dawn", "folder" to "Mix/Dawn"), _shown())
                assertNotIn("Mix", str(database.query("SELECT * FROM u.box_sets")))
                if (!takeOut) {
                    assertEqual(database.query("SELECT album_key FROM u.album_tags").map { r -> r["album_key"] }, listOf(key("Mix/Dawn")))
                }
            }
        }
    }

    @Test fun test_a_box_set_whose_files_were_all_replaced_some_time_before() {
        _box()
        for ((n, f) in (music / "Ada/Singles").glob("*/*.flac").sorted().withIndex()) {
            val (title, rest) = f.readText().split("|", limit = 2)
            f.unlink()
            (f.parent / "${f.stem} $title.flac").writeText("$title|$rest${"y".repeat(n + 200)}")  // better copies, other names
        }
        scan()
        database.lock().hold {
            database.conn().execute("UPDATE gone_tracks SET gone_at = gone_at - ?", 30 * 86400)
            database.conn().commit()
        }
        (music / "Ada/Singles").rename(music / "Ada/All singles")
        scan()
        assertEqual(_shown().map { a -> a["title"] }, listOf("The Singles"))
    }

    @Test fun test_a_folder_that_is_no_set_stays_none() {
        album("Other", "Other", "Kite", pad = 100)
        album("Ada/Orbits 1", "Orbits 1")
        album("Ada/Orbits 2", "Orbits 2", pad = 50)
        scan()
        albumsets.refuse("Ada")
        (music / "Ada/Orbits 2/03.flac").unlink()  // some time before
        scan()
        (music / "Ada").rename(music / "Ada Reyes")
        scan()
        assertEqual(albumsets._refused(), mutableSetOf("Ada Reyes"))
        shutil.rmtree(music / "Ada Reyes")
        scan()
        assertEqual(albumsets._refused(), mutableSetOf("Ada Reyes"), "nowhere to go")
    }

    /** Its tracks came back as others: the queue was empty, and the song that played stopped at the next request of the device. */
    @Test fun test_the_queue_and_open_pages_know_the_tracks_of_a_renamed_folder() {
        album("Ada - Orbits")
        scan()
        val before = ids("Ada - Orbits")
        val (p, file) = queue("Ada - Orbits")
        (music / "Ada - Orbits").rename(music / "2001 Orbits")
        scanner.scan(folders = mutableSetOf("Ada - Orbits", "2001 Orbits"))  // the folder check
        assertEqual(ids("2001 Orbits"), before)
        assertTrue(p.queue.all { e -> !database.getTrack(e.track).isNullOrEmpty() })
        assertEqual(database.searchTracks("glass").map { t -> t["id"] }, listOf(before["Glass"]), "the search knows them too")
        val again = player.Player(file, poll = false)  // saved before the folder was renamed
        assertEqual(Pair(len(again.queue), again.index), Pair(3, 1))
        (music / "2001 Orbits/02.flac").rename(music / "2001 Orbits/02 Glass.flac")
        scan()
        assertEqual(ids("2001 Orbits"), before, "a file renamed inside its album")
        assertEqual(database.searchTracks("glass").map { t -> t["id"] }, listOf(before["Glass"]))
        assertEqual(len(player.Player(file, poll = false).queue), 3)
    }

    /** A name was used again since: the id of the song that had it first is nobody's. */
    @Test fun test_an_id_never_goes_to_another_song() {
        album("Ada - Orbits")
        scan()
        val folder = music / "Ada - Orbits"; val was = ids("Ada - Orbits")["Glass"]
        (folder / "02.flac").unlink()
        scan()
        (folder / "02.flac").writeText("Kite|Orbits|Ada|2|${s("k".repeat(70))}")
        scan()
        val kite = ids("Ada - Orbits")["Kite"]
        (folder / "02.flac").rename(folder / "04.flac")
        (folder / "02.flac").writeText("Lamp|Orbits|Ada|2|${s("l".repeat(90))}")
        scan()
        assertNotIn(was, ids("Ada - Orbits").values)
        assertIn(kite, ids("Ada - Orbits").values)
    }

    /** After a restart each name leads to the song that had it when the queue was saved. */
    @Test fun test_a_saved_queue_whose_names_were_used_again() {
        album("Ada - Orbits")
        scan()
        val folder = music / "Ada - Orbits"
        val (_, file) = queue("Ada - Orbits")
        os.utime(file, Pair(time.time() - 60, time.time() - 60))
        (folder / "02.flac").rename(folder / "05.flac")
        scan()

        fun songs(): List<Any?> {
            return player.Player(file, poll = false).queue.map { e -> database.getTrack(e.track)!!["title"] }
        }

        (folder / "02.flac").writeText("Kite|Orbits|Ada|2|${s("k".repeat(70))}")
        scan()
        assertEqual(songs(), listOf("Dawn", "Glass", "Moon"), "another song has its name")
        (folder / "02.flac").rename(folder / "06.flac")
        scan()
        assertEqual(songs(), listOf("Dawn", "Glass", "Moon"), "and is renamed too")
        (folder / "05.flac").unlink()
        scan()
        assertEqual(songs(), listOf("Dawn", "Moon"), "gone: nothing takes its place")
    }

    /** The old names have left, the new ones are not known as the same yet. */
    @Test fun test_a_queue_and_a_page_in_the_middle_of_a_scan() {
        album("Ada - Orbits")
        scan()
        val before = ids("Ada - Orbits")
        val (p, file) = queue("Ada - Orbits")
        (music / "Ada - Orbits").rename(music / "2001 Orbits")
        val real = original(moved, "follow"); val told = scanner.groupingCount()

        fun follow(waiting: Any?, queued: Any?): Any? {
            p.version += 1  // the next song began
            p._saveQueue()
            assertEqual(scanner.groupingCount(), told, "no page reads the list yet: the tracks have other ids for a moment")
            return real(waiting, queued)
        }

        patch(moved, "follow", { w: Any?, q: Any? -> follow(w, q) }) {
            scan()
        }
        assertEqual(ids("2001 Orbits"), before)
        assertGreater(scanner.groupingCount(), told)
        assertEqual(player.Player(file, poll = false).queue.map { e -> e.track }, before.values.toList())
    }

    /** Somebody may have it in a queue. */
    @Test fun test_a_copy_that_was_there_already_keeps_its_ids() {
        album("Ada - Orbits")
        scan()
        shutil.copytree(music / "Ada - Orbits", music / "Copy")
        scan()
        val copy = ids("Copy")
        shutil.rmtree(music / "Ada - Orbits")
        scan()
        assertEqual(ids("Copy"), copy)
    }

    @Test fun test_an_album_that_uses_its_own_files_for_the_cover_goes_on_doing_so() {
        album("Ada - Orbits")
        scan()
        covers.reset(long(database.query("SELECT id FROM albums")[0]["id"]))
        assertEqual(covers.albumsWithoutCover(retry = true), listOf<Any?>())
        (music / "Ada - Orbits").rename(music / "2001 Orbits")
        scan()
        assertEqual(covers.albumsWithoutCover(retry = true), listOf<Any?>(), "no other cover is looked for")
    }

    @Test fun test_a_track_in_a_playlist_is_the_owners_too() {
        album("Ada - Orbits")
        scan()
        val track = database.query("SELECT id FROM tracks WHERE path = 'Ada - Orbits/02.flac'").single()
        val kept = playlists.create(dictOf("name" to "Night", "track_ids" to mutableListOf(track["id"])))["id"]
        (music / "Ada - Orbits").rename(music / "2001 Orbits")
        scan()
        assertEqual(playlists.get(kept as String)["items"][0]["title"], "Glass")
        assertIsNotNone(playlists.get(kept as String)["items"][0]["id"])
        assertEqual(len(moved.listing()["albums"]), 1, "told in Settings")
        database.conn().execute("UPDATE u.playlist_tracks SET track_path = 'Ada - Orbits/02.flac'")  // as an older version would have left it
        scan()
        assertIsNotNone(playlists.get(kept as String)["items"][0]["id"])
    }

    @Test fun test_the_folder_above_is_renamed() {
        album("Ada/Orbits")
        album("Ada/Tides", "Tides", pad = 50)
        scan()
        give("Ada/Orbits")
        give("Ada/Tides")
        (music / "Ada").rename(music / "Reyes")
        scan()
        assertHas("Reyes/Orbits")
        assertHas("Reyes/Tides")
    }

    @Test fun test_the_folder_check_between_scans_follows_too() {
        album("Orbits")
        scan()
        give("Orbits")
        (music / "Orbits").rename(music / "Moved")
        scanner.scan(folders = mutableSetOf("Orbits", "Moved"))
        assertHas("Moved")
    }

    @Test fun test_copied_first_and_deleted_later() {
        album("Orbits")
        scan()
        give("Orbits")
        shutil.copytree(music / "Orbits", music / "Copy")
        scan()
        database.lock().hold {  // what wax-player found by itself for the copy meanwhile gives way
            val c = database.conn()
            c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'found', 'x', '', 1, 1)", key("Copy"))
            c.commit()
        }
        assertEqual(moved.listing()["albums"], listOf<Any?>(), "a copy is not a move")
        shutil.rmtree(music / "Orbits")
        scanner.scan(folders = mutableSetOf("Orbits"))  // only the old folder is looked at
        assertHas("Copy")
    }

    @Test fun test_gone_first_and_back_days_later_elsewhere_file_by_file() {
        album("Orbits")
        album("Other", "Other", "Kite", pad = 100)
        scan()
        give("Orbits")
        shutil.move(music / "Orbits", tmp.name)
        scan()
        assertEqual(gone(), 3)
        val away = Path(tmp.name) / "Orbits"
        (music / "Back").mkdir()
        val old = database.query("SELECT DISTINCT home_key FROM gone_tracks")[0]["home_key"]
        for (n in listOf(1, 2)) {
            shutil.move(away / "${f(n, "02d")}.flac", music / "Back")
        }
        scan()
        assertLeft(old)  // two tracks of three: not yet
        shutil.move(away / "03.flac", music / "Back")
        scan()
        assertHas("Back")
    }

    @Test fun test_what_was_measured_and_found_goes_too_and_nothing_is_told() {
        album("Orbits")
        scan()
        database.lock().hold {
            val c = database.conn()
            c.execute("INSERT INTO u.album_info (album_key, status, data, fetched_at) VALUES (?, 'found', '{}', 1)", key("Orbits"))
            c.execute("INSERT INTO u.album_labels VALUES (?, 'm', '[{}]', '', 1)", key("Orbits"))
            c.execute("INSERT INTO u.album_labels VALUES (?, 'm', '[]', '', 1)", key("Orbits").replaceFirst("Orbits", "Moved"))
            c.commit()
        }
        (music / "Orbits").rename(music / "Moved")
        scan()
        for (table in listOf("album_info", "album_labels")) {
            assertEqual(database.query("SELECT album_key FROM u.$table").map { r -> r["album_key"] }, listOf(key("Moved")))
        }
        assertEqual(database.query("SELECT labels FROM u.album_labels")[0]["labels"], "[{}]", "what was found, not that nothing was")
        assertEqual(moved.listing()["albums"], listOf<Any?>(), "nothing of the owner's to tell about")
    }

    @Test fun test_forgotten_after_a_while() {
        album("Orbits")
        album("Other", "Other", "Kite", pad = 100)
        scan()
        give("Orbits")
        val old = key("Orbits")
        shutil.move(music / "Orbits", tmp.name)
        scan()
        database.lock().hold {
            database.conn().execute("UPDATE gone_tracks SET gone_at = gone_at - ?", (moved.KEEP_DAYS + 1) * 86400)
        }
        shutil.move(Path(tmp.name) / "Orbits", music / "Late")
        scan()
        assertLeft(old)
        assertEqual(gone(), 0)
    }

    @Test fun test_two_that_fit_nothing_moves() {
        album("Orbits")
        album("Copy")
        scan()
        give("Orbits")
        val old = key("Orbits")
        shutil.copytree(music / "Copy", music / "Copy 2")
        shutil.rmtree(music / "Orbits")
        scan()
        assertLeft(old)
        shutil.rmtree(music / "Copy 2")  // one is left: no doubt any more. It went too, and is as good a match as the first
        scan()
        assertLeft(old)
    }

    @Test fun test_other_files_are_another_album() {
        album("Orbits")
        album("Other", "Other", "Kite", pad = 100)
        scan()
        give("Orbits")
        val old = key("Orbits")
        shutil.rmtree(music / "Orbits")
        album("Orbits (remaster)", pad = 3)  // the same names, other sizes
        scan()
        assertLeft(old)
    }

    @Test fun test_a_single_needs_the_same_title() {
        album("One", "One", songs = listOf("Dawn"))
        album("Other", "Other", "Kite", pad = 100)
        scan()
        giveTag("One")
        val old = key("One")
        shutil.rmtree(music / "One")
        album("Two", "One", songs = listOf("Dusk"))  // as long, to the byte
        scan()
        assertLeft(old)
        shutil.rmtree(music / "Two")
        scan()
    }

    @Test fun test_files_renamed_inside_their_album() {
        album("Orbits")
        scan()
        give("Orbits")
        for (f in (music / "Orbits").iterdir().sorted()) {
            f.rename(f.withName("Track ${f.name}"))
        }
        scan()
        assertHas("Orbits", "Track 02.flac")
        assertEqual(moved.listing()["albums"], listOf<Any?>(), "the folder is where it was")
        assertEqual(gone(), 0)
    }

    @Test fun test_files_numbered_anew() {
        for ((names, lines, liked) in listOf(
            Triple(listOf("+New", "Dawn", "Glass", "Moon", "Rust"), listOf("Dawn", "Glass", "Moon", "Rust"), listOf("Glass", "Moon")),
            Triple(listOf("Dawn", "Moon", "Glass", "Rust"), listOf("Dawn", "Glass", "Moon", "Rust"), listOf("Glass", "Moon")),
            Triple(listOf("Rust", "Dawn", "Glass", "Moon"), listOf("Dawn", "Glass", "Moon", "Rust"), listOf("Glass", "Moon")),
            Triple(listOf("Glass", "Moon", "Rust"), listOf(null, "Glass", "Moon", "Rust"), listOf("Glass", "Moon")),
            Triple(listOf("Dawn", "Moon", "Rust"), listOf("Dawn", null, "Moon", "Rust"), listOf("Moon")),
        )) {
            subTest(names.toString()) {
                shutil.rmtree(music / "Ada - Orbits", ignoreErrors = true)
                for (table in listOf("likes", "plays", "playlists", "playlist_tracks", "old_names", "last_changes")) {
                    database.conn().execute("DELETE FROM u.$table /* every profile */")
                }
                database.conn().execute("DELETE FROM tracks")
                database.conn().execute("DELETE FROM gone_tracks")
                val p = everything()
                numbered(*names.toTypedArray())
                scan()
                assertEqual(this.lines(p), lines)
                assertWithTheMusic(liked)
                scan()
                assertEqual(this.lines(p), lines, "and it stays so")
            }
        }
    }

    @Test fun test_the_numbers_of_a_set_made_one_disc_follow() {
        this.album("Ada - Orbits", songs = listOf("Dawn", "Glass", "Moon", "Rust"))
        this.album("Kite - Tide", "Tide", "Kite", songs = listOf("Ebb", "Salt"), pad = 300)
        scan()
        val d = albumsets.draft(database.query("SELECT id FROM albums ORDER BY title").map { r -> r.long("id") })
        val order = mutableListOf("Salt", "Rust", "Dawn", "Ebb", "Moon", "Glass")
        val ids = items(d["tracks"]).associate { t -> t["title"] to t["id"] }
        val album = albumsets.save(dictOf("title" to "Both", "discs" to d["discs"], "merged" to true, "tracks" to order.map { name -> dictOf("id" to ids[name]) }))

        fun shown(): List<Any?> {
            return database.getAlbum(album!!)!!["tracks"].map { t -> t["title"] }
        }

        assertEqual(shown(), order)
        numbered("Moon", "Rust", "Dawn", "Glass")
        scan()
        assertEqual(shown(), order, "files numbered anew")
        (music / "Ada - Orbits").rename(music / "2001 Orbits")
        scan()
        assertEqual(shown(), order, "the folder renamed")
        assertEqual(database.getAlbum(album!!)!!["tracks"].map { t -> t["track_no"] }, listOf(1, 2, 3, 4, 5, 6))
    }

    @Test fun test_a_song_whose_name_another_took_is_known_again_when_it_is_back() {
        val p = everything()
        val dawn = (music / "Ada - Orbits/01.flac").readText()
        numbered("Glass", "Moon", "Rust")
        scan()
        assertEqual(lines(p), listOf(null, "Glass", "Moon", "Rust"))
        val back = music / "Ada - Orbits/09.flac"
        back.writeText(dawn)
        os.utime(back, Pair(NOW - 9999, NOW - 9999))
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_another_copy_of_a_song_or_new_tags_in_its_place_move_nothing() {
        val p = everything()
        val f = music / "Ada - Orbits/02.flac"
        f.writeText(f.readText() + "x".repeat(70))  // a better copy: another size, another length
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
        f.writeText(f.readText().replace("Glass|", "Glazz|"))  // the same size: only the title
        os.utime(f, Pair(NOW, NOW))
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glazz", "Moon", "Rust"))
        assertEqual(database.query("SELECT 1 FROM u.old_names"), listOf<Any?>())
    }

    @Test fun test_numbered_anew_and_the_tags_written_too() {
        val p = everything()

        fun longer(libs: List<libraries.Root>, vpath: String, cache: Any?, lock: Any?): Dict {  // the size changes with the tags, the length does not
            val t = _probed(libs, vpath, cache, lock)
            return dictOf(*t.pairs, "duration" to (dictOf("Dawn" to 100.5, "Glass" to 200.25, "Moon" to 300.0, "Rust" to 90.0)[t["title"] as String] ?: 50))
        }

        patch(scanner, "_probeOne", { a: List<libraries.Root>, b: String, c: Any?, d: Any? -> longer(a, b, c, d) }) {
            for (f in (music / "Ada - Orbits").glob("*.flac")) {
                os.utime(f, Pair(NOW - 5000, NOW - 5000))
            }
            scan()
            numbered("+New", "Dawn", "Glass", "Moon", "Rust")
            for ((n, f) in (music / "Ada - Orbits").glob("*.flac").sorted().withIndex()) {
                f.writeText(f.readText() + "tag".repeat(n + 1))
            }
            scan()
        }
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_a_song_deleted_after_the_others_were_numbered_anew() {
        val p = everything()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        scan()
        val moon = music / "Ada - Orbits/04.flac"
        val text = moon.readText(); val when_ = moon.stat().stMtime
        moon.unlink()
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", null, "Rust"), "never the song that had its name before")
        moon.writeText(text)
        os.utime(moon, Pair(when_, when_))
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_deleted_first_and_moved_up_by_a_later_scan() {
        val p = everything()
        (music / "Ada - Orbits/02.flac").unlink()
        scan()
        numbered("Dawn", "Moon", "Rust")
        scan()
        assertEqual(lines(p), listOf("Dawn", null, "Moon", "Rust"))
        assertWithTheMusic(listOf("Moon"))
    }

    @Test fun test_the_folder_renamed_after_a_song_went() {
        val p = everything()
        val dawn = (music / "Ada - Orbits/01.flac").readText()
        numbered("Glass", "Moon", "Rust")
        scan()
        (music / "Ada - Orbits").rename(music / "Orbits (2)")
        scan()
        assertEqual(lines(p), listOf(null, "Glass", "Moon", "Rust"))
        assertWithTheMusic()
        (music / "Orbits (2)/09.flac").writeText(dawn)
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"), "back, in the album under its new name")
    }

    @Test fun test_two_albums_in_one_folder() {
        val folder = music / "Both"
        folder.mkdir()

        fun put(vararg songs: Pair<String, String>) {
            for (f in folder.glob("*")) {
                f.unlink()
            }
            for ((i, x_) in songs.withIndex()) {
                val n = i + 1
                val (song, album) = x_
                val f = folder / "${f(n, "02d")}.flac"
                f.writeText("$song|$album|Ada|$n|${"x".repeat(20 * len(song))}$song")
                os.utime(f, Pair(NOW - 900 * n, NOW - 900 * n))
            }
        }

        val songs = listOf(Pair("Dawn", "Orbits"), Pair("Glasses", "Orbits"), Pair("Kitesong", "Tides"), Pair("Loom", "Tides"))
        put(*songs.toTypedArray())
        scan()
        val p = playlists.create(dictOf("name" to "All", "track_ids" to database.query("SELECT id FROM tracks ORDER BY path").map { r -> r["id"] }))["id"]
        put(Pair("Overture", "Orbits"), *songs.toTypedArray())
        scan()
        assertEqual(lines(p), songs.map { (s, _) -> s })
    }

    @Test fun test_the_same_song_twice_in_an_album_stays_with_the_names() {
        album("Ada - Orbits", songs = listOf("Dawn", "Glass", "Moon"))
        val folder = music / "Ada - Orbits"
        (folder / "04.flac").writeText((folder / "02.flac").readText())
        scan()
        val before = likedByName()
        val files = folder.glob("*.flac").sorted().map { f -> f.readText() }
        for ((i, text) in listOf(files[1], files[0], files[1], files[2]).withIndex()) {
            val n = i + 1
            (folder / "${f(n, "02d")}.flac").writeText(text)
            os.utime(folder / "${f(n, "02d")}.flac", Pair(NOW - 700 - n, NOW - 700 - n))
        }
        scan()
        assertEqual(likes(), before, "which of the two is which nobody can say")
    }

    @Test fun test_a_better_copy_numbered_anew_stays_with_the_names() {
        val p = everything()
        val folder = music / "Ada - Orbits"
        val (dawn, glass, moon, rust) = folder.glob("*.flac").sorted().map { f -> f.readText() }
        for ((i, text) in listOf(glass + "x".repeat(90), dawn + "x".repeat(90), moon, rust).withIndex()) {  // another size, another length, only the title is the same
            val n = i + 1
            (folder / "${f(n, "02d")}.flac").writeText(text)
            os.utime(folder / "${f(n, "02d")}.flac", Pair(NOW - 700 - n, NOW - 700 - n))
        }
        scan()
        assertEqual(lines(p), listOf("Glass", "Dawn", "Moon", "Rust"), "as before this: a title alone does not say enough")
    }

    @Test fun test_titles_put_right_where_they_are() {
        put(Triple("Dawn", "a".repeat(100), "Orbits"), Triple("Glasses", "b".repeat(200), "Orbits"), Triple("Moon", "c".repeat(300), "Orbits"))
        scan()
        val before = likedByName()
        put(Triple("Dawn", "a".repeat(100), "Orbits"), Triple("Moon", "b".repeat(200), "Orbits"), Triple("Glasses", "c".repeat(300), "Orbits"))
        scan()
        assertEqual(likes(), before)
        assertEqual(database.query("SELECT * FROM u.old_names"), listOf<Any?>(), "no file has another name")
    }

    @Test fun test_one_track_of_the_album_gets_another_album_too() {
        val songs = mutableListOf(Triple("Dawn", "a".repeat(100), "Orbits"), Triple("Glass", "b".repeat(200), "Orbits"), Triple("Moon", "c".repeat(300), "Orbitz"))
        put(*songs.toTypedArray())
        scan()
        val before = likedByName()
        put(Triple("New", "d".repeat(50), "Orbits"), *songs.map { (t, s, _) -> Triple(t, s, "Orbits") }.toTypedArray())
        scan()
        assertEqual(likes(), before, "Moon is still there: nothing is set aside, nothing joins another")
    }

    @Test fun test_one_of_two_copies_deleted_and_the_rest_moved_up() {
        val songs = listOf(Pair("Dawn", "a"), Pair("Glass", "b"), Pair("Moon", "c"), Pair("Rust", "d")).withIndex().associate { (k, x_) -> val (n, x) = x_; n to Triple(n, x.repeat(100 * (k + 1)), "Orbits") }
        put(songs["Dawn"]!!, songs["Glass"]!!, songs["Glass"]!!, songs["Moon"]!!, songs["Rust"]!!)
        scan()
        val p = playlists.create(dictOf("name" to "All", "track_ids" to database.query("SELECT id FROM tracks ORDER BY path").map { r -> r["id"] }))["id"]
        put(*songs.values.toTypedArray())
        scan()
        val lines = this.lines(p)
        assertEqual(listOf(0, 1, 3, 4).map { i -> lines[i] }, listOf("Dawn", "Glass", "Moon", "Rust"))
        album("Bo - Tides")
        scan()
        assertEqual(this.lines(p), listOf("Dawn", "Glass", "Glass", "Moon", "Rust"), "the deleted copy's is with the other one")
    }

    @Test fun test_a_scan_stopped_before_the_albums_were_grouped() {
        val p = everything()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        patch(scanner, "rebuildAlbums", sideEffect = RuntimeError("stopped")) { assertRaises<RuntimeError> {
            scan()
        } }
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_what_was_noted_long_ago_moves_nothing() {
        everything()
        val before = likes()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        patch(moved, "follow", sideEffect = RuntimeError("stopped")) { assertRaises<RuntimeError> {
            scan()
        } }
        database.lock().hold {
            database.conn().execute("UPDATE read_tracks SET noted_at = noted_at - ?", moved.NOTE_DAYS * 86400 + 60)
            database.conn().commit()
        }
        scan()
        assertEqual(likes(), before)
    }

    @Test fun test_an_error_in_the_middle_changes_nothing() {
        for (new in listOf(listOf("+New", "Dawn", "Glass", "Moon", "Rust"), listOf("Glass", "Moon", "Rust"), listOf("Glass", "Dawn", "Rust", "Moon"))) {
            subTest("new" to new) {
                doCleanups()
                setUp()
                val p = everything()
                val before = likes()
                numbered(*new.toTypedArray())
                val real = original(userdata, "moveTracks")
                val called = mutableListOf<Any?>()

                val move = { c: sqlite3.Connection, pairs: Map<String, String> ->
                    real(c, pairs)
                    called.add(pairs.toMutableMap())
                    if (pairs.any { (old, to) -> old != to }) {
                        throw RuntimeError("in the middle")
                    }
                    Unit
                }

                patch(userdata, "moveTracks", move) { assertRaises<RuntimeError> {
                    scan()
                } }
                assertTrue(called)
                assertFalse(database.conn().inTransaction)
                assertEqual(likes(), before, "nothing half done")
                assertTrue(moved.noted())
                scan()
                assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust").map { s -> if (s in new) s else null })
                assertWithTheMusic()
            }
        }
    }

    /** Two copies became one: which of the two it is nobody can say. So that name keeps what it has, and no other song's is added to it. */
    @Test fun test_nothing_goes_where_it_is_not_known_who_was_there() {
        album("Ada - Orbits", songs = listOf("Dawn", "Glass", "Moon"))
        val folder = music / "Ada - Orbits"
        val (dawn, glass, moon) = folder.glob("*.flac").sorted().map { f -> f.readText() }
        (folder / "04.flac").writeText(glass)
        scan()
        database.lock().hold {
            for (r in database.query("SELECT path FROM tracks ORDER BY path")) {
                database.conn().execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('', 'track', ?, 1)", r["path"])
            }
            database.conn().commit()
        }
        for ((i, text) in listOf(glass, dawn, "New|Orbits|Ada|1|yyy", moon).withIndex()) {
            val n = i + 1
            (folder / "${f(n, "02d")}.flac").writeText(text)
            os.utime(folder / "${f(n, "02d")}.flac", Pair(NOW - 700 - n, NOW - 700 - n))
        }
        scan()
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.likes /* every profile */")[0]["n"], 4, "no two of them became one")
        assertEqual(database.query("SELECT key FROM u.likes /* every profile */ WHERE key NOT IN (SELECT path FROM tracks)").map { r -> r["key"] }, listOf<Any?>())
    }

    @Test fun test_a_file_still_being_written_holds_the_folder_back() {
        val p = everything()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        val late = music / "Ada - Orbits/03.flac"
        val when_ = late.stat().stMtime
        os.utime(late)
        scanner.scan(settle = true)
        assertTrue(moved.noted(), "looked at when all of it is read")
        assertEqual(database.query("SELECT title FROM tracks ORDER BY path").map { r -> r["title"] }, listOf("Dawn", "Glass", "Moon", "Rust", "Rust"))
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"), "until then the names show what they were")
        os.utime(late, Pair(when_ - 60, when_ - 60))
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
        assertFalse(moved.noted())
    }

    @Test fun test_a_song_deleted_beside_a_better_copy_or_an_equal_song() {
        val songs = listOf(Pair("Dawn", "a"), Pair("Glass", "b"), Pair("Moon", "c"), Pair("Rust", "d")).withIndex().associate { (k, x_) -> val (n, x) = x_; n to Triple(n, x.repeat(100 * (k + 1)), "Orbits") }
        put(*songs.values.toTypedArray())
        scan()
        val p = playlists.create(dictOf("name" to "All", "track_ids" to database.query("SELECT id FROM tracks ORDER BY path").map { r -> r["id"] }))["id"]
        put(Triple("Glass", "b".repeat(777), "Orbits"), songs["Moon"]!!, songs["Rust"]!!)  // nobody can say what 01 is now
        scan()
        assertEqual(lines(p), listOf("Glass", "Moon", "Rust", "Rust"), "the names stay, and the song whose name is gone is found")
        assertEqual(database.query("SELECT path FROM gone_tracks"), listOf<Any?>(), "nothing is set aside")
    }

    @Test fun test_a_move_is_not_made_twice() {
        val p = everything()
        val glass = (music / "Ada - Orbits/02.flac").readText()
        val real = original(moved, "_follow"); val was = linkedMapOf<String, List<List<Any?>>>()
        for ((names, there) in listOf(
            Pair(listOf("Glass", "Dawn", "Moon", "Rust"), listOf("Dawn", "Glass", "Moon", "Rust")),
            Pair(listOf("+New", "Glass", "Dawn", "Moon", "Rust"), listOf("Dawn", "Glass", "Moon", "Rust")),
            Pair(listOf("+New", "Dawn", "Moon", "Rust"), listOf("Dawn", null, "Moon", "Rust")),  // Glass is deleted: set aside
        )) {
            val follow = { c: sqlite3.Connection, waiting: Any? ->
                for (t in listOf("read_tracks", "gone_tracks")) {
                    was[t] = c.execute("SELECT * FROM $t").map { r -> r.toList() }
                }
                real(c, waiting)
            }

            numbered(*names.toTypedArray())
            patch(moved, "_follow", follow) {
                scan()
            }
            assertEqual(lines(p), there)
            database.lock().hold {  // the library as it was the moment before, the owner's data as it is
                val c = database.conn()
                for ((t, rows) in was) {
                    c.execute("DELETE FROM $t")
                    for (r in rows) {
                        c.execute("INSERT INTO $t VALUES (${", ".join(List(len(r)) { "?" })})", *r.toTypedArray())
                    }
                }
                c.commit()
            }
            scan()
            assertEqual(lines(p), there, names)
        }
        (music / "Ada - Orbits/05.flac").writeText(glass)
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"), "set aside once, and back")
        assertWithTheMusic()
    }

    @Test fun test_a_move_made_while_the_clock_was_ahead_holds_nothing_back() {
        val p = everything()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        scan()
        database.lock().hold {
            database.conn().execute("UPDATE u.old_names SET at = at + 7200")
            database.conn().commit()
        }
        numbered("Dawn", "Glass", "Moon", "Rust")
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_a_folder_does_not_wait_for_ever() {
        val p = everything()
        val file = music / "Ada - Orbits/02.flac"
        val text = file.readText(); val when_ = file.stat().stMtime
        file.writeText(text.cut(0, 40))  // written over with itself, looked at in the middle
        scanner.scan(settle = true)
        file.writeText(text)
        os.utime(file, Pair(when_, when_))
        scanner.scan(settle = true)
        assertNotIn("Ada - Orbits", scanner._unreadFolders())
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        scanner.scan(settle = true)
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()

        val grows = music / "Ada - Orbits/99.flac"  // a recording that never ends
        numbered("Dawn", "Glass", "Moon", "Rust")
        for (n in 0 until 3) {
            grows.writeText("Tape|Orbits|Ada|99|" + "z".repeat(n))
            scanner.scan(settle = true)
        }
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", null), "Rust's old name is gone, its new one waits")
        assertEqual(database.query("SELECT title FROM tracks ORDER BY path")[0]["title"], "+New", "it waits")
        scanner._watchLock.hold {
            scanner._held["Ada - Orbits"] = scanner._held["Ada - Orbits"]!! - scanner.HOLD_MOST
        }
        grows.writeText("Tape|Orbits|Ada|99|" + "z".repeat(9))
        scanner.scan(settle = true)
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertEqual(database.query("SELECT title FROM tracks ORDER BY path")[0]["title"], "Dawn", "but not for ever")
        assertWithTheMusic()
    }

    @Test fun test_a_folder_waits_for_a_file_that_cannot_be_read() {
        val (p, lost) = oneCannotBeRead()
        lost()
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_a_folder_waits_for_the_second_try_of_a_file_that_seems_damaged() {
        val (p, lost) = oneCannotBeRead(opens = true)
        assertEqual(scanner._tries.keys.toList(), listOf("Ada - Orbits/04.flac"))
        lost()
        scanner._tries["Ada - Orbits/04.flac"] = Pair(0, 0.0)  // ten minutes later
        scan()
        assertEqual(Pair(lines(p), scanner._tries), Pair(listOf("Dawn", "Glass", "Moon", "Rust"), dictOf()))
        assertWithTheMusic()
    }

    @Test fun test_it_waits_too_while_its_folder_cannot_be_looked_at_and_for_a_second_try() {
        val (p, lost) = oneCannotBeRead(opens = true)
        val scandir = original(os, "scandir"); val stops = "Ada - Orbits"

        fun breaks(path: Any): Any? {
            if (str(path).endsWith(stops)) {
                throw OSError(5, "Input/output error", str(path))
            }
            return scandir(path)
        }

        patch(os, "scandir", { path: Any -> breaks(path) }) {
            look("Ada - Orbits")
            scan()
        }
        assertEqual(scanner._tries.keys.toList(), listOf("Ada - Orbits/04.flac"), "out of reach is not gone")
        scanner._tries["Ada - Orbits/04.flac"] = Pair(0, 0.0)
        scan()
        assertEqual(scanner._tries["Ada - Orbits/04.flac"]!!.first, 1, "the first try did not help")
        lost()
        scanner._tries["Ada - Orbits/04.flac"] = Pair(1, 0.0)
        scan()
        assertEqual(Pair(lines(p), scanner._tries), Pair(listOf("Dawn", "Glass", "Moon", "Rust"), dictOf()))
        assertWithTheMusic()
    }

    @Test fun test_looks_at_other_folders_or_at_none_do_not_settle_it() {
        val (p, lost) = oneCannotBeRead()
        album("Kim - Else", title = "Else", artist = "Kim")
        look("Kim - Else")
        val scandir = original(os, "scandir"); val stops = "Ada - Orbits"

        fun breaks(path: Any): Any? {
            if (str(path).endsWith(stops)) {
                throw OSError(5, "Input/output error", str(path))
            }
            return scandir(path)
        }

        patch(os, "scandir", { path: Any -> breaks(path) }) {
            look("Ada - Orbits")
            scan()
        }
        assertEqual(scanner._lost.keys.toList(), listOf("Ada - Orbits/04.flac"))
        lost()
        scan()
        assertEqual(Pair(lines(p), scanner._lost), Pair(listOf("Dawn", "Glass", "Moon", "Rust"), dictOf()))
        assertWithTheMusic()
    }

    @Test fun test_nothing_waits_for_a_file_that_is_gone_or_as_it_was() {
        for (back in listOf(true, false)) {
            subTest("back" to back) {
                val folder = "Ada - ${s(back)}"
                album(folder, title = folder)
                scan()
                val file = music / folder / "02.flac"
                val text = file.readText(); val when_ = file.stat().stMtime
                file.writeText(text + "more")
                patchMultiple(scanner, "_probeOne" to { null }, "_opens" to { rel: Any?, libs: Any? -> false }) {
                    scan()
                }
                assertEqual(scanner._lost.keys.toList(), listOf("$folder/02.flac"))
                if (back) {
                    file.writeText(text)
                    os.utime(file, Pair(when_, when_))
                } else {
                    file.unlink()
                }
                look(folder)
                assertEqual(scanner._lost, dictOf())
            }
        }
    }

    @Test fun test_but_not_for_ever() {
        val (p, _) = oneCannotBeRead()
        assertEqual(this.lines(p).cut(0, 3), listOf("+New", "Dawn", "Glass"), "it waits")
        scanner._lost["Ada - Orbits/04.flac"] = scanner._lost["Ada - Orbits/04.flac"]!! - scanner.HOLD_MOST
        scan()
        val lines = this.lines(p)
        assertEqual(Triple(lines[0], lines[1], lines[3]), Triple("Dawn", "Glass", "Rust"))
    }

    @Test fun test_a_scan_that_was_stopped_is_made_good_by_the_next() {
        val p = everything()
        numbered("+New", "Dawn", "Glass", "Moon", "Rust")
        patch(moved, "follow", sideEffect = RuntimeError("stopped")) {
            try {
                scan()
            } catch (e: RuntimeError) {
                // nothing
            }
        }
        scan()
        assertEqual(lines(p), listOf("Dawn", "Glass", "Moon", "Rust"))
        assertWithTheMusic()
    }

    @Test fun test_a_track_taken_out_long_before_the_move() {
        album("Orbits", songs = listOf("Dawn", "Glass", "Moon", "Extra"))
        scan()
        give("Orbits")
        (music / "Orbits" / "04.flac").unlink()
        scan()
        database.lock().hold {
            database.conn().execute("UPDATE gone_tracks SET gone_at = gone_at - 200000")
        }
        (music / "Orbits").rename(music / "Moved")
        scan()
        assertHas("Moved")
    }

    @Test fun test_the_folder_comes_back_where_it_was() {
        album("Orbits")
        album("Other", "Other", "Kite", pad = 100)
        scan()
        give("Orbits")
        shutil.move(music / "Orbits", tmp.name)
        scan()
        shutil.move(Path(tmp.name) / "Orbits", music)
        scan()
        assertHas("Orbits")
        assertEqual(Pair(gone(), moved.listing()["albums"]), Pair(0, listOf<Any?>()))
    }

    @Test fun test_an_album_in_a_set_keeps_its_place() {
        album("Vol 1", "Tides One")
        album("Vol 2", "Tides Two", pad = 50)
        scan()

        val ids = database.query("SELECT id, folder FROM albums").associate { r -> r["folder"] to r["id"] }.toMutableMap()
        val made = albumsets.save(dictOf("title" to "Tides", "artist" to "Ada", "year" to 2001, "discs" to mutableListOf(dictOf("id" to ids["Vol 1"]!!), dictOf("id" to ids["Vol 2"]!!))))
        assertIsNotNone(made)
        (music / "Vol 2").rename(music / "Volume 2")
        scan()
        assertEqual(database.query("SELECT title FROM albums").map { r -> r["title"] }, listOf("Tides"))
        assertEqual(database.query("SELECT folder FROM set_discs").map { r -> r["folder"] }.toMutableSet(), mutableSetOf("Vol 1", "Volume 2"))
    }

    @Test fun test_a_copy_whose_discs_are_folders_side_by_side_goes_whole() {
        for ((top, pad) in listOf(Pair("Good", 7), Pair("Old", 0))) {
            for (d in listOf(1, 2)) {
                album("$top/Blue CD$d", "Blue CD$d", songs = (0 until 3).map { i -> "S$d$i" }, pad = d * 100 + pad)
            }
        }
        scan()
        val ids = database.query("SELECT id, folder FROM albums").associate { r -> r.str("folder").split("/")[0] to r["id"] }.toMutableMap()
        assertEqual(len(ids), 2)
        assertEqual(trash.remove(long(ids["Old"]!!), long(ids["Good"]!!), "Blue", Message())["moved"], 6)
        assertEqual((music / "Old").rglob("*.flac"), listOf<Any?>())
    }

    @Test fun test_a_music_folder_that_is_away_takes_no_cover_along() {
        val second = music.parent / "second"
        second.mkdir()
        album("A", "A")
        patch(this, "music", second) {
            album("B", "B", pad = 50)
        }
        for (folder in listOf(music / "A", second / "B")) {
            (folder / "cover.jpg").writeBytes(b("x"))
        }
        libraries.add(str(second))
        val covers = { database.query("SELECT title, art_hash FROM albums").associate { r -> r["title"] to r["art_hash"] }.toMutableMap() }
        patch(art, "makeThumbnails", { src: Any?, fmt: Any?, pixels: Any? -> "d".repeat(16) }) {
            scan()
            assertEqual(covers(), dictOf("A" to "d".repeat(16), "B" to "d".repeat(16)))
            second.rename(second.parent / "off")
            scan()
            assertEqual(covers(), dictOf("A" to "d".repeat(16), "B" to "d".repeat(16)))
            (music / "A" / "cover.jpg").unlink()
            scan()
            assertEqual(covers()["A"], "", "a picture that was taken away is gone")
        }
    }

    @Test fun test_a_large_folder_renamed_keeps_the_ids() {
        for (a in 0 until 30) {
            album("Top/A$a", "A$a", pad = a * 40)
        }
        scan()
        val ids = { database.query("SELECT id FROM tracks").map { r -> r["id"] }.toMutableSet() }
        val before = ids()
        (music / "Top").rename(music / "New")
        addCleanup { setattr(scanner, "_doubt", mutableMapOf<String, Any?>()) }
        scan()  // not believed yet
        assertEqual(len(ids()), 180)
        val now = time.time()
        patch(time, "time", { now + 61 }) {
            scan()
        }
        assertEqual(ids(), before)
    }

    @Test fun test_what_was_queued_from_the_new_folder_meanwhile_stays_too() {
        for (a in 0 until 30) {
            album("Top/A$a", "A$a", pad = a * 40)
        }
        scan()
        (music / "Top").rename(music / "New")
        addCleanup { setattr(scanner, "_doubt", mutableMapOf<String, Any?>()) }
        scan()
        val queued = database.query("SELECT id FROM tracks WHERE folder = 'New/A3'").map { r -> r.long("id") }.toMutableSet()
        val now = time.time()
        patch(time, "time", { now + 61 }) { patch(player, "queuedIds", { queued }) {
            scan()
        } }
        assertEqual(database.query("SELECT id FROM tracks WHERE folder = 'New/A3'").map { r -> r["id"] }.toMutableSet(), queued)
    }

    @Test fun test_an_album_left_without_tracks_goes_with_the_next_scan() {
        album("A", "A")
        album("B", "B", pad = 50)
        scan()
        shutil.rmtree(music / "B")
        patch(scanner, "rebuildAlbums", sideEffect = KeyboardInterrupt()) { assertRaises<KeyboardInterrupt> {
            scan()
        } }
        scan()
        assertEqual(database.query("SELECT title FROM albums").map { r -> r["title"] }, listOf("A"))
    }

    @Test fun test_what_the_owner_added_follows_also_after_a_scan_that_was_cut_off() {
        album("A", "A")
        scan()
        val old = key("A")
        give("A")
        shutil.copytree(music / "A", music / "B")
        scan()
        shutil.rmtree(music / "A")
        patch(scanner, "rebuildAlbums", sideEffect = KeyboardInterrupt()) { assertRaises<KeyboardInterrupt> {
            scan()
        } }
        scan()
        val likes = database.query("SELECT key FROM u.likes /* every profile */ WHERE kind = 'album'").map { r -> r["key"] }
        assertEqual(Pair(likes, old == key("B")), Pair(listOf(key("B")), false))
    }
}
