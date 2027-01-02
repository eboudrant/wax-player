/** Fixing duplicate copies: from the LAN, confirmed, never the copy kept, one or several at once; into a trash folder. */
package test_trash

import base.*
import base.email.message.Message
import base.email.messageFromString
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import testing.*

data class Both(val keep: Long, val keepKey: String, val dup: Long, val dupKey: String)

open class TrashTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var saved: Triple<Path, String, Path>
    lateinit var music: Path
    lateinit var c: sqlite3.Connection
    var nextId: Long = 0
    lateinit var lan: Message
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val root = Path(tmp.name)
        saved = Triple(config.MUSIC_DIR, config.MUSIC_DIR_DISPLAY, renderers.SETTINGS_FILE)
        music = (root / "music").resolve()
        music.mkdir()
        config.MUSIC_DIR = music; config.MUSIC_DIR_DISPLAY = "/volume1/music"
        renderers.SETTINGS_FILE = root / "settings.json"
        c = database.connect(root / "library.db", root / "user.db")
        nextId = 0
        lan = Message()
    }

    override fun tearDown() {
        for ((dirpath, _dirs, _) in os.walk(music)) {
            os.chmod(dirpath, "755".toInt(8))
        }
        c.close()
        database._conn = null
        config.MUSIC_DIR = saved.first; config.MUSIC_DIR_DISPLAY = saved.second; renderers.SETTINGS_FILE = saved.third
        tmp.cleanup()
    }

    fun album(title: String, folder: String, tracks: Int = 2, codec: String = "flac", bits: Int = 16, sub: String = ""): Pair<Long, String> {
        nextId += 1
        val aid = nextId
        val key = "${s(folder)}\u001f${title.casefold()}"
        c.execute(
            "INSERT INTO albums (id, key, title, artist, folder, track_count, duration, format, art_hash) VALUES (?, ?, ?, 'Artist', ?, ?, 600, 'FLAC', 'h')",
            aid, key, title, folder, tracks,
        )
        for (n in 0 until tracks) {
            val path = "${s(folder)}/$sub$aid-${f(n, "02")}.$codec"
            (music / path).parent.mkdir(parents = true, existOk = true)
            (music / path).writeBytes(ByteArray((100 + aid * 10 + n).toInt()) { 'x'.code.toByte() })
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, codec, bits, sample_rate, album_id, track_no)" +
                " VALUES (?, ?, 0, ?, ?, ?, 'Artist', ?, ?, 44100, ?, ?)",
                path, folder, 100 + aid * 10 + n, "T$n", title, codec, bits, aid, n + 1,
            )
        }
        c.commit()
        return Pair(aid, key)
    }

    fun pair(): Both {
        val (keep, keepKey) = album("Blue", "Hi/Blue", bits = 24)
        val (dup, dupKey) = album("Blue", "Old/Blue", codec = "mp3", bits = 0)
        return Both(keep, keepKey, dup, dupKey)
    }

    /** Two pages fix one group both ways at the same moment: one wins, the other finds the copy it keeps gone. */
    @Test fun test_two_fixes_at_once_never_remove_both_copies() {
        var (keep, _, dup, _) = pair()
        val realMove = original(trash, "_move")

        fun slowMove(p: Dict, stamp: String): Any? {
            time.sleep(0.3)  // both requests have planned before any file moves, unless they take turns
            return realMove(p, stamp)
        }

        val results = mutableListOf<Any?>()

        fun fix(albumId: Long, keepId: Long) {
            try {
                trash.remove(long(albumId), long(keepId), "Blue", lan)
                results.add("moved")
            } catch (e: trash.RemoveError) {
                results.add(e.status)
            }
        }

        patch(trash, "_move", ::slowMove) {
            val threads = mutableListOf(threading.Thread(target = { fix(dup, keep) }), threading.Thread(target = { fix(keep, dup) }))
            for (t in threads) {
                t.start()
            }
            for (t in threads) {
                t.join()
            }
        }
        assertEqual(results.sortedBy { str(it) }, listOf(409, "moved"))
        assertEqual(listOf("Hi/Blue", "Old/Blue").map { f -> (music / f).isDir() }.count { it }, 1, "one copy is left")
    }

    /** What the links lead to are the files of the other one: whichever is removed, both would be gone. */
    @Test fun test_a_copy_made_of_links_is_none() {
        var (keep, _, dup, _) = pair()
        val (third, _) = album("Else", "Else")
        val real = (music / "Hi/Blue").iterdir().sorted()
        val links = (music / "Old/Blue").iterdir().sorted()
        for ((to, link) in real.zip(links)) {
            link.unlink()
            link.symlinkTo(to)
        }
        for ((one, other) in listOf(Pair(dup, keep), Pair(keep, dup))) {
            val e = assertRaisesRegex<trash.RemoveError>("link") {
                trash.remove(long(one), long(other), "Blue", lan)
            }
            assertEqual(e.status, 409)
        }
        for ((to, link) in (music / "Else").iterdir().sorted().zip(links)) {  // to files of an album that is neither
            link.unlink()
            link.symlinkTo(to)
        }
        assertRaisesRegex<trash.RemoveError>("link") {
            trash.plan(long(dup), long(keep))
        }
        for (link in links) {
            link.unlink()
        }
        (music / "Old/Blue").rmdir()
        for ((to, link) in real.zip(links)) {  // the folder itself is the link
            to.rename(to.withName(link.name))
        }
        (music / "Old/Blue").symlinkTo(music / "Hi/Blue")
        assertRaisesRegex<trash.RemoveError>("link|not available") {
            trash.plan(long(dup), long(keep))
        }
        assertEqual(len((music / "Hi/Blue").iterdir().toMutableList()), 2)
        assertFalse((music / trash.TRASH_DIR).exists())
        assertTrue(third)
    }

    /** Another spelling of one place (upper and lower case, accents on a Mac), or one folder mounted twice: the file says that it is the same. */
    @Test fun test_links_that_spell_the_place_otherwise() {
        var (keep, _, dup, _) = pair()
        val way = Path(tmp.name) / "way"
        way.symlinkTo(music / "Old")
        val realResolve = original(Path::class, "resolve")

        fun resolve(p: Path, strict: Boolean): Path {  // as on a disk where both spellings are one place, which a test cannot count on
            val done = realResolve(p, strict) as Path
            return if ("Hi" in p.parts && done.isRelativeTo(music / "Old")) way / done.relativeTo(music / "Old") else done
        }

        for ((link, to) in (music / "Hi/Blue").iterdir().sorted().zip((music / "Old/Blue").iterdir().sorted())) {
            link.unlink()
            link.symlinkTo(to)
        }
        patch(Path::class, "resolve", ::resolve) { patch(Path::class, "isRelativeTo", { p: Any?, base: Any? -> true }) { assertRaisesRegex<trash.RemoveError>("only ones") {
            trash.plan(long(dup), long(keep))
        } } }
    }

    /** Mounted twice, and its files have hard links somewhere else: still one file under one name. */
    @Test fun test_one_folder_that_is_in_the_library_twice() {
        var (keep, _, dup, _) = pair()
        val real = music / "Old/Blue"; val twice = music / "Hi/Blue"
        for (f in real.iterdir().sorted()) {
            os.link(f, music / "elsewhere-${f.name}")
        }
        for ((one, other) in twice.iterdir().sorted().zip(real.iterdir().sorted())) {
            one.unlink()
            c.execute("UPDATE tracks SET path = ? WHERE path = ?", "Hi/Blue/${other.name}", "Hi/Blue/${one.name}")
            os.link(other, twice / other.name)
        }
        c.commit()
        assertTrue(trash.plan(long(dup), long(keep)), "hard links in two folders")
        val number = original(trash, "_number")
        patch(trash, "_number", { p: Path -> if (p == twice) number(real) else number(p) }) {
            assertRaisesRegex<trash.RemoveError>("only ones") {
                trash.plan(long(dup), long(keep))
            }
        }
    }

    @Test fun test_hard_links_are_files_of_their_own() {
        var (keep, _, dup, _) = pair()
        for ((one, other) in (music / "Hi/Blue").iterdir().sorted().zip((music / "Old/Blue").iterdir().sorted())) {
            one.unlink()
            os.link(other, one)
        }
        assertEqual(trash.remove(long(dup), long(keep), "Blue", lan)["moved"], 2)
        assertEqual(len((music / "Hi/Blue").iterdir().map { p -> p.readBytes() }), 2)
    }

    @Test fun test_the_music_folder_itself_may_be_a_link() {
        var (keep, _, dup, _) = pair()
        var link: Path? = null
        (Path(tmp.name) / "link").also { link = it }.symlinkTo(music)
        patch(config, "MUSIC_DIR", link) {
            assertEqual(trash.remove(long(dup), long(keep), "Blue", lan)["moved"], 2)
        }
    }

    @Test fun test_a_cover_the_owner_chose_wins_over_one_found_by_itself() {
        val (keep, keepKey, dup, dupKey) = pair()
        c.executescript(covers.COVERS_SCHEMA)
        val add = "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, 'x', '', 1, ?)"
        c.executemany(add, listOf(Triple(keepKey, "found", 1), Triple(dupKey, "mine", 0)))
        c.commit()
        trash.remove(long(dup), long(keep), "Blue", lan)
        assertEqual(database.query("SELECT album_key, digest, auto FROM u.album_covers").map { r -> r.values.toList() }, listOf(Triple(keepKey, "mine", 0)))
    }

    /** Another album, not the same one: a cover chosen for the single is not the album's. */
    @Test fun test_a_single_that_joins_an_album_leaves_its_cover() {
        c.executescript(covers.COVERS_SCHEMA)
        val add = "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, 'x', '', 1, ?)"
        c.executemany(add, listOf(Triple("album", "found", 1), Triple("single", "mine", 0)))
        userdata.moveAlbumKeys(c, mapOf("single" to mutableSetOf("album")))
        assertEqual(database.query("SELECT digest FROM u.album_covers").map { r -> r["digest"] }, listOf("found"))
    }

    @Test fun test_two_covers_the_owner_chose() {
        val (keep, keepKey, dup, dupKey) = pair()
        c.executescript(covers.COVERS_SCHEMA)
        val add = "INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, ?, 'x', '', 1, ?)"
        c.executemany(add, listOf(Triple(keepKey, "kept", 0), Triple(dupKey, "other", 0)))
        c.commit()
        trash.remove(long(dup), long(keep), "Blue", lan)
        assertEqual(database.query("SELECT digest FROM u.album_covers").map { r -> r["digest"] }, listOf("kept"))
    }

    /** The page says that likes and plays go to the copy kept: the album's did, its tracks' were left on files that are gone. */
    @Test fun test_what_its_tracks_have_goes_to_the_copy_kept() {
        val (keep, keepKey, dup, dupKey) = pair()
        val paths = listOf(keep, dup).associate { a -> a to database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", a).map { r -> r["path"] } }.toMutableMap()
        for (path in listOf(paths[dup][0], paths[dup][1], paths[keep][1])) {  // the second one is liked in both
            c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('track', ?, 0)", path)
        }
        val row = Pair(dupKey, paths[dup][0])
        c.execute("INSERT INTO u.plays (album_key, track_path, title, artist, album, duration, played_at) VALUES (?, ?, 'T0', 'A', 'Blue', 200, 1)", row.first, row.second)
        c.execute("INSERT INTO u.listens (album_key, track_path, title, artist, album, started_at, ended_at) VALUES (?, ?, 'T0', 'A', 'Blue', 1, 2)", row.first, row.second)
        c.commit()
        trash.remove(long(dup), long(keep), "Blue", lan)
        assertEqual(database.query("SELECT key FROM u.likes WHERE kind = 'track'").map { r -> r["key"] }.sorted(), paths[keep])
        for (table in listOf("plays", "listens")) {
            assertEqual(database.query("SELECT track_path, album_key FROM u.$table"), listOf(dictOf("track_path" to paths[keep][0], "album_key" to keepKey)))
        }
    }

    /** An album with a tag, a like, a correction and a chosen cover, and a like and a play for each track. */
    fun _given(key: Any?, paths: List<Any?>) {
        c.executescript(covers.COVERS_SCHEMA)
        c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'night', 0)", key)
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", key)
        c.execute("INSERT INTO u.album_edits (album_key, field, value, edited_at) VALUES (?, 'year', '1971', 0)", key)
        c.execute("INSERT INTO u.album_covers (album_key, digest, source, url, chosen_at, auto) VALUES (?, 'mine', 'x', '', 1, 0)", key)
        for (path in paths) {
            c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('track', ?, 0)", path)
            val row = Pair(key, path)
            c.execute("INSERT INTO u.plays (album_key, track_path, title, artist, album, duration, played_at) VALUES (?, ?, 'T', 'A', 'B', 9, 1)", row.first, row.second)
            c.execute("INSERT INTO u.listens (album_key, track_path, title, artist, album, started_at, ended_at) VALUES (?, ?, 'T', 'A', 'B', 1, 2)", row.first, row.second)
        }
        c.commit()
    }

    fun _ofAlbum(): Set<Pair<String, Any?>> {
        var found = database.query("SELECT key FROM u.likes WHERE kind = 'album'").map { r -> Pair("like", r["key"]) }.toMutableSet()
        for (table in listOf("album_tags", "album_edits", "album_covers")) {
            found.addAll(database.query("SELECT album_key FROM u.$table").map { r -> Pair(table, r["album_key"]) })
        }
        return found
    }

    fun _ofTracks(): Map<Any?, Any?> {
        assertEqual(database.query("SELECT key FROM u.likes WHERE kind = 'track'").map { r -> r["key"] }.sortedBy { it as String }, _plays("plays").first)
        assertEqual(_plays("plays"), _plays("listens"))
        return _plays("plays").second
    }

    fun _plays(table: Any?): Pair<List<Any?>, Map<Any?, Any?>> {
        val rows = database.query("SELECT track_path, album_key FROM u.${s(table)}")
        return Pair(rows.map { r -> r["track_path"] }.sortedBy { it as String }, rows.associate { r -> r["track_path"] to r["album_key"] }.toMutableMap())
    }

    /** Its tags, like, corrections and cover went to the other copy with the first file, while the album was still there. */
    @Test fun test_a_move_that_stops_leaves_the_album_what_is_its_own() {
        val (keep, keepKey) = album("Blue", "Hi/Blue", tracks = 3, bits = 24)
        val (dup, dupKey) = album("Blue", "Old/Blue", tracks = 3)
        (music / "Old/Blue/notes.pages").writeText("the owner's own")  // so the files go one by one
        val (kept, mine) = listOf(keep, dup).map { a -> database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", a).map { r -> r["path"] } }
        _given(dupKey, mine)
        val before = _ofAlbum(); val real = original(shutil, "move"); val left = mutableListOf(1)

        fun failing(src: Any, dst: Any): Any? {
            if (left.isEmpty()) {
                throw OSError("disk full")
            }
            left.removeAt(left.lastIndex)
            return real(src, dst)
        }

        lateinit var e: trash.RemoveError
        patch(shutil, "move", ::failing) { e = assertRaises<trash.RemoveError> {
            trash.remove(long(dup), long(keep), "Blue", lan)
        } }
        assertIn("stopped after 1 file", str(e))
        assertEqual(_ofAlbum(), before, "the album is still there, with all that is its own")
        assertEqual(_ofTracks(), mapOf(kept[0] to keepKey, mine[1] to dupKey, mine[2] to dupKey))
        c.execute("DELETE FROM tracks WHERE path = ?", mine[0])  // the scan that follows
        c.commit()
        patch(trash, "_groupOf") {  // the rest by hand, or once it is found again
            trash.remove(long(dup), long(keep), "Blue", lan)
        }
        assertEqual(_ofAlbum(), before.map { (what, _) -> Pair(what, keepKey) }.toMutableSet())
        assertEqual(_ofTracks(), kept.associateWith { keepKey })
    }

    /** Another disk is mounted inside the music folder: its files are copied, then deleted one by one. */
    @Test fun test_a_folder_that_was_moved_in_part() {
        val (keep, keepKey) = album("Blue", "Hi/Blue", tracks = 3, bits = 24)
        val (dup, dupKey) = album("Blue", "Old/Blue", tracks = 3)
        val (kept, mine) = listOf(keep, dup).map { a -> database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", a).map { r -> r["path"] } }
        _given(dupKey, mine)
        val before = _ofAlbum()

        fun copied(src: Any, dst: Any): String {
            shutil.copytree(src, dst)
            (music / (mine[0] as String)).unlink()
            throw OSError("not permitted")
        }

        patch(shutil, "move", ::copied) { assertRaises<trash.RemoveError> {
            trash.remove(long(dup), long(keep), "Blue", lan)
        } }
        assertEqual(_ofAlbum(), before)
        assertEqual(_ofTracks(), mapOf(kept[0] to keepKey, mine[1] to dupKey, mine[2] to dupKey))
    }

    @Test fun test_corrections_go_to_the_copy_kept_whose_own_come_first() {
        val (keep, keepKey, dup, dupKey) = pair()
        val rows = mutableListOf(Triple(dupKey, "year", "1971"), Triple(dupKey, "genre", "Folk"), Triple(keepKey, "genre", "Rock"))
        c.executemany("INSERT INTO u.album_edits (album_key, field, value, edited_at) VALUES (?, ?, ?, 0)", rows)
        c.commit()
        trash.remove(long(dup), long(keep), "Blue", lan)
        val left = database.query("SELECT * FROM u.album_edits").map { r -> Triple(r["album_key"], r["field"], r["value"]) }.toMutableSet()
        assertEqual(left, mutableSetOf(Triple(keepKey, "year", "1971"), Triple(keepKey, "genre", "Rock")))
    }

    @Test fun test_only_the_same_track_gets_them() {
        var (keep, _) = album("Blue", "Hi/Blue", tracks = 3, bits = 24)
        val (dup, _) = album("Blue", "Old/Blue", tracks = 3)
        val kept = database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", keep).map { r -> r["path"] }
        val gone = database.query("SELECT path FROM tracks WHERE album_id = ? ORDER BY track_no", dup).map { r -> r["path"] }
        val titles = mutableMapOf(kept[0] to "Intro", kept[1] to "Intro", kept[2] to "Song", gone[0] to "Intro", gone[1] to "Intro", gone[2] to "Bonus")
        c.executemany("UPDATE tracks SET title = ? WHERE path = ?", titles.map { (p, t) -> Pair(t, p) })
        c.execute("UPDATE tracks SET track_no = 9 WHERE path = ?", gone[1])
        c.commit()
        assertEqual(trash._sameTracks(long(dup), long(keep)), mutableMapOf(gone[0] to kept[0]), "a title there twice: at the same place only")
    }

    @Test fun test_a_batch_reads_the_duplicates_once() {
        var (keep, _, dup, _) = pair()
        val (keep2, _) = album("Red", "Hi/Red", bits = 24)
        val (dup2, _) = album("Red", "Old/Red", codec = "mp3", bits = 0)
        val realFind = original(duplicates, "find")
        val calls = mutableListOf<Any?>()
        var plans: Any? = null
        patch(duplicates, "find", sideEffect = { calls.add(1); realFind() }) {
            plans = trash.planMany(listOf(dictOf("album_id" to dup, "keep_id" to keep), dictOf("album_id" to dup2, "keep_id" to keep2)))
        }
        assertEqual(Pair(len(plans), len(calls)), Pair(2, 1), "the whole library is read once, not once per copy")
    }

    @Test fun test_no_switch_the_typed_title_is_the_gate() {
        var (keep, _, dup, _) = pair()
        assertRaises<trash.RemoveError> {
            trash.remove(long(dup), long(keep), "", lan)
        }
        assertTrue((music / "Old/Blue").isDir(), "nothing moved")
        assertNotIn("allowed", trash.status())
    }

    @Test fun test_moves_the_whole_folder_to_the_trash_and_keeps_the_owner_data() {
        val (keep, keepKey, dup, dupKey) = pair()
        (music / "Old/Blue/cover.jpg").writeBytes(b("img"))
        (music / "Old/Blue/rip.log").writeText("eac")
        val thumbs = music / "Old/Blue/@eaDir/01.mp3"  // Synology's thumbnails, one folder per file
        thumbs.mkdir(parents = true)
        (thumbs / "SYNOPHOTO_THUMB_M.jpg.dat").writeBytes(b("t"))
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", dupKey)
        c.execute(
            "INSERT INTO u.plays (album_key, track_path, title, artist, album, duration, played_at) VALUES (?, 'Old/Blue/x.mp3', 'T', 'A', 'Blue', 200, 1)",
            dupKey,
        )
        c.commit()
        val p = trash.public(trash.plan(long(dup), long(keep)))
        assertTrue(p["whole_folder"])
        assertEqual(p["extra_files"], listOf("Old/Blue/@eaDir/01.mp3/SYNOPHOTO_THUMB_M.jpg.dat", "Old/Blue/cover.jpg", "Old/Blue/rip.log"))
        val r = trash.remove(long(dup), long(keep), "  blue ", lan)
        assertEqual(r["moved"], 5)
        assertFalse((music / "Old/Blue").exists())
        assertTrue((music / "Hi/Blue").isDir(), "the copy kept is untouched")
        val moved = (music / trash.TRASH_DIR).rglob("*.mp3").filter { f -> f.isFile() }
        assertEqual(len(moved), 2)
        assertTrue((r["trash"] as String).startsWith("/volume1/music/.wax-trash/"))
        assertEqual(database.query("SELECT key FROM u.likes WHERE kind = 'album'"), listOf(dictOf("key" to keepKey)))
        assertEqual(database.query("SELECT album_key FROM u.plays"), listOf(dictOf("album_key" to keepKey)))
        assertEqual(trash.status()["trash_files"], 5)
    }

    @Test fun test_a_folder_with_other_music_keeps_it() {
        var (keep, _, dup, _) = pair()
        (music / "Old/Blue/bonus.ogg").writeBytes(b("other music"))
        val p = trash.plan(long(dup), long(keep))
        assertFalse(p["whole_folder"])
        trash.remove(long(dup), long(keep), "Blue", lan)
        assertEqual((music / "Old/Blue").iterdir().map { f -> f.name }.sorted(), listOf("bonus.ogg"))
    }

    @Test fun test_a_track_whose_name_begins_with_a_dot_is_music() {
        var (keep, _, dup, _) = pair()
        (music / "Old/Blue/._x.mp3").writeBytes(b("the system's own"))
        assertTrue(trash.plan(long(dup), long(keep))["whole_folder"])
        (music / "Old/Blue/...Bonus.mp3").writeBytes(b("other music"))
        assertFalse(trash.plan(long(dup), long(keep))["whole_folder"])
    }

    @Test fun test_never_the_copy_kept_never_an_album_that_is_not_a_duplicate() {
        var (keep, _, dup, _) = pair()
        val (other, _) = album("Other", "Other")
        for ((albumId, keepId) in listOf(Pair(keep, keep), Pair(other, keep), Pair(dup, other))) {
            assertRaises<trash.RemoveError> {
                trash.remove(long(albumId), long(keepId), "Blue", lan)
            }
        }
        assertTrue((music / "Old/Blue").isDir() && (music / "Other").isDir())
    }

    @Test fun test_the_copy_kept_must_be_there() {
        var (keep, _, dup, _) = pair()
        (music / "Hi/Blue/${s(keep)}-00.flac").unlink()
        val e = assertRaises<trash.RemoveError> {
            trash.plan(long(dup), long(keep))
        }
        assertEqual(e.status, 409)
    }

    @Test fun test_an_album_without_a_title_is_not_removed_with_nothing_typed() {
        for (title in listOf("", "  ")) {
            for (typed in listOf("", " ", null)) {
                subTest("$title|$typed") {
                    assertRaisesRegex<trash.RemoveError>("does not match") {
                        trash._check(lan, typed, title)
                    }
                }
            }
        }
        trash._check(lan, "blue", "Blue")
    }

    @Test fun test_the_typed_title_must_match() {
        var (keep, _, dup, _) = pair()
        assertRaises<trash.RemoveError> {
            trash.remove(long(dup), long(keep), "Blu", lan)
        }
        assertTrue((music / "Old/Blue").isDir())
    }

    @Test fun test_quotes_of_either_kind_are_the_same_title() {
        for ((title, typed) in listOf(Pair("Don't Look", "don’t look"), Pair("Don’t Look", " Don't Look"), Pair("The \"Blue\" One", "the “blue” one"))) {
            subTest(typed) {
                trash._check(lan, typed, title)
            }
        }
        for (typed in listOf("Dont Look", "")) {
            assertRaises<trash.RemoveError> {
                trash._check(lan, typed, "Don't Look")
            }
        }
    }

    @Test fun test_never_through_the_tunnel() {
        var (keep, _, dup, _) = pair()
        val e = assertRaises<trash.RemoveError> {
            trash.remove(long(dup), long(keep), "Blue", messageFromString("Cf-Connecting-Ip: 203.0.113.9\n\n"))
        }
        assertEqual(e.status, 403)
        assertRaises<trash.RemoveError> {
            trash.empty("DELETE", messageFromString("Cf-Ray: abc\n\n"))
        }
    }

    @Test fun test_a_read_only_folder_is_explained() {
        var (keep, _, dup, _) = pair()
        os.chmod(music / "Old/Blue", "555".toInt(8))
        if (truthy(os.access(music / "Old/Blue", os.W_OK))) {
            skipTest("running as root: permissions are not enforced")
        }
        val e = assertRaises<trash.RemoveError> {
            trash.plan(long(dup), long(keep))
        }
        assertIn("read-only", str(e))
    }

    @Test fun test_same_folder_error_moves_only_that_album_tracks() {
        var (full, _) = album("Viva Tu (2024)", "M/Viva Tu", tracks = 3)
        val (part, _) = album("Viva Tu", "M/Viva Tu", tracks = 1)
        val p = trash.plan(long(part), long(full))
        assertFalse(p["whole_folder"])
        trash.remove(long(part), long(full), "Viva Tu", lan)
        assertEqual(len((music / "M/Viva Tu").glob("*.flac").toMutableList()), 3)
    }

    @Test fun test_empty_the_trash() {
        var (keep, _, dup, _) = pair()
        trash.remove(long(dup), long(keep), "Blue", lan)
        for (typed in listOf("delete it", "delete")) {
            assertRaises<trash.RemoveError> {
                trash.empty(typed, lan)
            }
        }
        val r = trash.empty("DELETE", lan)
        assertEqual(r["deleted_files"], 2)
        assertFalse((music / trash.TRASH_DIR).exists())
        assertTrue((music / "Hi/Blue").isDir())
    }

    fun many(): List<Dict> {
        var (aKeep, _, aDup, _) = pair()
        val (bKeep, _) = album("Red", "Hi/Red", bits = 24)
        val (bDup, _) = album("Red", "Old/Red", codec = "mp3", bits = 0)
        return listOf(dictOf("album_id" to aDup, "keep_id" to aKeep), dictOf("album_id" to bDup, "keep_id" to bKeep))
    }

    @Test fun test_several_at_once() {
        val items = many()
        val s = trash.summary(trash.planMany(items))
        assertEqual(Triple(s["count"], s["files"], s["confirm"]), Triple(2, 4, "REMOVE 2"))
        assertRaises<trash.RemoveError> {
            trash.removeMany(items, "remove 2", lan)  // exactly REMOVE 2
        }
        assertRaises<trash.RemoveError> {
            trash.removeMany(items, "REMOVE 3", lan)
        }
        val r = trash.removeMany(items, "REMOVE 2", lan)
        assertEqual(r["done"].map { d -> d["moved"] }, listOf(2, 2))
        assertFalse((music / "Old/Blue").exists() || (music / "Old/Red").exists())
        assertTrue((music / "Hi/Blue").isDir() && (music / "Hi/Red").isDir())
    }

    @Test fun test_one_bad_item_and_nothing_moves() {
        val items = many()
        val (other, _) = album("Other", "Other")
        for (bad in listOf(
            (items + listOf(dictOf("album_id" to other, "keep_id" to items[0]["keep_id"]))),   // not a duplicate
            (items + listOf(dictOf(*items[0].pairs))),   // twice
            listOf(items[0], dictOf("album_id" to items[0]["keep_id"], "keep_id" to items[0]["album_id"])),  // removes the copy kept
        )) {
            assertRaises<trash.RemoveError> {
                trash.removeMany(bad, "REMOVE ${len(bad)}", lan)
            }
        }
        assertTrue((music / "Old/Blue").isDir() && (music / "Old/Red").isDir())
        assertRaises<trash.RemoveError> {
            trash.removeMany(items, "REMOVE 2", messageFromString("Cf-Ray: x\n\n"))
        }
        assertTrue((music / "Old/Red").isDir())
    }

    @Test fun test_a_move_failing_part_way_says_what_moved() {
        val items = many()
        val realMove = original(shutil, "move")
        val calls = mutableListOf<Any?>()

        fun failing(src: Any, dst: Any): Any? {
            calls.add(src)
            if (len(calls) > 1) {
                throw OSError("disk full")
            }
            return realMove(src, dst)
        }

        val failed = patcher(shutil, "move", ::failing)
        failed.start()
        lateinit var e: trash.RemoveError
        try {
            e = assertRaises<trash.RemoveError> {
                trash.removeMany(items, "REMOVE 2", lan)
            }
        } finally {
            failed.stop()
        }
        assertIn("Moved: 1 copy; not moved: 1", str(e))
        assertFalse((music / "Old/Blue").exists())
        assertTrue((music / "Old/Red").isDir())
    }

    @Test fun test_an_album_whose_tags_disagree_is_never_moved() {
        var (full, _) = album("Viva Tu (2024)", "M/Viva Tu", tracks = 3)
        c.execute("UPDATE tracks SET title = 'Other ' || title WHERE album_id = ?", full)
        val (part, _) = album("Viva Tu", "M/Viva Tu", tracks = 1)
        c.commit()
        val e = assertRaises<trash.RemoveError> {
            trash.remove(long(part), long(full), "Viva Tu", lan)
        }
        assertIn("tags disagree", str(e))
        assertEqual(len((music / "M/Viva Tu").glob("*.flac").toMutableList()), 4)
    }
}


/** Each reason to move nothing: after each, every file is where it was. */
@RunWith(OwnTests::class)
class RefusalsTest : TrashTest() {
    fun nothingMoved() {
        assertFalse((music / trash.TRASH_DIR).exists())
        assertEqual(len(music.rglob("*.mp3").toList()), 2)
    }

    fun refused(status: Int, words: String, call: () -> Any?) {
        val e = assertRaisesRegex<trash.RemoveError>(words) {
            call()
        }
        assertEqual(e.status, status)
        nothingMoved()
    }

    @Test fun test_a_copy_that_is_still_arriving() {
        val (keep, _, dup, _) = pair()
        for (busy in listOf(keep, dup)) {
            patch(scanner, "arrivingAlbumIds", returnValue = mutableSetOf(busy)) {
                refused(409, "still being copied") { trash.plan(dup, keep) }
            }
        }
    }

    @Test fun test_an_album_that_left_the_library_meanwhile() {
        val (keep, _, dup, _) = pair()
        val groups = duplicates.find().list<Dict>("groups")
        c.execute("DELETE FROM albums WHERE id = ?", dup)
        c.commit()
        refused(404, "album not found") { trash.plan(dup, keep, groups) }
    }

    @Test fun test_a_file_that_is_missing_or_a_copy_without_any() {
        val (keep, _, dup, _) = pair()
        val groups = duplicates.find().list<Dict>("groups")
        val gone = (music / "Old/Blue").iterdir().sorted()[0]
        val kept = gone.readBytes()
        gone.unlink()
        assertRaisesRegex<trash.RemoveError>("a file of this copy is missing") {
            trash.plan(dup, keep, groups)
        }
        gone.writeBytes(kept)
        c.execute("DELETE FROM tracks WHERE album_id = ?", dup)
        c.commit()
        refused(409, "has no files") { trash.plan(dup, keep, groups) }
    }

    @Test fun test_a_folder_of_a_music_folder_that_is_not_there() {
        val (keep, _, dup, _) = pair()
        c.execute("UPDATE albums SET folder = '@gone/Blue' WHERE id = ?", dup)
        c.commit()
        refused(409, "not configured") { trash.plan(dup, keep) }
    }

    @Test fun test_files_that_cannot_be_looked_at() {
        val (keep, _, dup, _) = pair()
        patch(trash, "_number", sideEffect = PermissionError(null, "denied")) {
            refused(409, "cannot be looked at right now: denied") { trash.plan(dup, keep) }
        }
    }

    @Test fun test_a_batch_of_nothing_or_of_too_much() {
        pair()
        refused(400, "nothing selected") { trash.planMany(listOf()) }
        refused(400, "too many") { trash.planMany(List(1001) { dictOf("album_id" to 1, "keep_id" to 2) }) }
    }

    @Test fun test_a_folder_that_holds_a_trash_is_not_moved_whole() {
        val (keep, _, dup, _) = pair()
        (music / "Old/Blue" / trash.TRASH_DIR).mkdir()
        val p = trash.plan(dup, keep)
        assertFalse(p["whole_folder"])
        assertEqual(p["extra_files"], listOf<Any?>())
    }

    @Test fun test_the_trash_is_counted_and_a_link_to_elsewhere_is_not_emptied() {
        val elsewhere = Path(tmp.name) / "elsewhere"
        elsewhere.mkdir()
        (elsewhere / "precious").writeBytes(b("12345"))
        (music / trash.TRASH_DIR).symlinkTo(elsewhere)
        assertEqual(trash.empty("DELETE", lan), dictOf("deleted_files" to 0, "deleted_size" to 0))
        assertTrue((elsewhere / "precious").exists())
        (music / trash.TRASH_DIR).unlink()
        (music / trash.TRASH_DIR / "a").mkdir(parents = true)
        (music / trash.TRASH_DIR / "a" / "f").writeBytes(b("123"))
        (music / trash.TRASH_DIR / "a" / "broken").symlinkTo(music / "nothing")
        assertEqual(Pair(trash.status()["trash_files"], trash.status()["trash_size"]), Pair(1, 3))
        assertEqual(trash._size(music / "nothing"), 0)
    }

    @Test fun test_a_music_folder_that_cannot_be_written_to_is_said() {
        assertFalse(trash._writable(music / "nothing"))
        patch(libraries, "roots", returnValue = listOf<Any?>()) {
            assertFalse(trash.status()["writable"], "no music folder at all")
        }
        val away = libraries.Root("x", music / "nothing", "x")
        val status = patch(libraries, "roots", returnValue = (libraries.roots() + listOf(away))) {
            trash.status()
        }
        assertEqual(Pair(status["writable"], status["folders"].map { f -> f["writable"] }), Pair(false, listOf(true, false)))
    }

    @Test fun test_nothing_typed_is_no_confirmation() {
        for (exact in listOf(false, true)) {
            assertRaisesRegex<trash.RemoveError>("does not match") {
                trash._check(lan, null, "DELETE", exact)
            }
        }
    }

    @Test fun test_a_title_that_is_there_twice_is_matched_by_its_place_only() {
        val (keep, _, dup, _) = pair()
        c.execute("UPDATE tracks SET title = 'Same'")
        c.execute("UPDATE tracks SET track_no = 9 WHERE album_id = ? AND track_no = 2", dup)
        c.commit()
        assertEqual(trash._sameTracks(dup, keep), dictOf("Old/Blue/${s(dup)}-00.mp3" to "Hi/Blue/${s(keep)}-00.flac"))
        c.execute("DELETE FROM tracks WHERE album_id = ? AND track_no = 1", keep)
        c.commit()
        assertEqual(trash._sameTracks(dup, keep).values.toMutableSet(), mutableSetOf("Hi/Blue/${s(keep)}-01.flac"), "the only one of its title")
    }

    @Test fun test_a_copy_kept_that_left_the_library_or_has_no_track() {
        val (keep, _, dup, _) = pair()
        val groups = duplicates.find().list<Dict>("groups")
        c.execute("DELETE FROM tracks WHERE album_id = ?", keep)
        c.commit()
        refused(409, "copy kept is not available") { trash.plan(dup, keep, groups) }
        c.execute("DELETE FROM albums WHERE id = ?", keep)
        c.commit()
        refused(404, "album not found") { trash.plan(dup, keep, groups) }
    }

    @Test fun test_a_folder_that_leads_out_of_the_music_folder_is_not_touched() {
        val (keep, _, dup, _) = pair()
        val out = Path(tmp.name) / "out"
        out.mkdir()
        (music / "Out").symlinkTo(out)
        c.execute("UPDATE albums SET folder = 'Out' WHERE id = ?", dup)
        c.commit()
        refused(409, "read-only") { trash.plan(dup, keep) }
    }

    @Test fun test_the_music_folder_itself_and_a_folder_without_all_the_files_are_not_moved_whole() {
        val (keep, _, dup, _) = pair()
        for (folder in listOf(".", "", "Hi/Blue")) {
            c.execute("UPDATE albums SET folder = ? WHERE id = ?", folder, dup)
            c.commit()
            assertFalse(trash.plan(dup, keep)["whole_folder"], folder)
        }
    }

    @Test fun test_a_batch_that_stops_counts_the_copies_that_went() {
        val items = many().toMutableList()
        val (cKeep, _) = album("Sun", "Hi/Sun", bits = 24)
        val (cDup, _) = album("Sun", "Old/Sun", codec = "mp3", bits = 0)
        items.add(dictOf("album_id" to cDup, "keep_id" to cKeep))
        val move = original(trash, "_move")

        fun thirdFails(p: Dict, stamp: String): Any? {
            if (p.dict("album").long("id") == cDup) {
                throw OSError("disk full")
            }
            return move(p, stamp)
        }

        patch(trash, "_move", ::thirdFails) { assertRaisesRegex<trash.RemoveError>("Moved: 2 copies; not moved: 1") {
            trash.removeMany(items, "REMOVE 3", lan)
        } }
    }

    @Test fun test_a_file_that_something_else_took_away_is_not_counted_as_moved() {
        val (keep, keepKey, dup, dupKey) = pair()
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", dupKey)
        c.commit()
        val p = trash.plan(dup, keep)
        shutil.rmtree(p["_folder"] as Path)
        assertRaises<OSError> {
            trash._move(p, "now")
        }
        assertEqual(database.query("SELECT key FROM u.likes"), listOf(dictOf("key" to dupKey)), "its owner's data stays with it")
    }

    @Test fun test_a_track_the_copy_kept_lacks_takes_nothing_over_and_an_unknown_root_is_said_as_it_is() {
        val (keep, _, dup, dupKey) = pair()
        val p = trash.plan(dup, keep)
        p["_same"] = mapOf<String, String>()
        val (moved, shown) = patch(libraries, "roots", returnValue = listOf<Any?>()) {
            trash._move(p, "now")
        }
        assertEqual(Pair(moved, shown), Pair(2, str(p["_root"] as Path / trash.TRASH_DIR / "now")))
    }

    @Test fun test_when_the_move_says_it_failed_the_data_goes_by_what_is_in_the_trash() {
        val (keep, keepKey, dup, dupKey) = pair()
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", dupKey)
        c.commit()
        val move = original(shutil, "move")

        fun after(src: Any?, dst: Any?): Any? {
            move(src, dst)
            throw OSError("the share answered too late")
        }

        patch(shutil, "move", ::after) { assertRaisesRegex<trash.RemoveError>("stopped after 0") {
            trash.remove(dup, keep, "Blue", lan)
        } }
        assertEqual(database.query("SELECT key FROM u.likes"), listOf(dictOf("key" to keepKey)), "all of it is in the trash")
    }

    @Test fun test_a_copy_moved_in_part_keeps_what_the_album_has() {
        val (keep, _, dup, dupKey) = pair()
        c.execute("INSERT INTO u.likes (kind, key, created) VALUES ('album', ?, 0)", dupKey)
        c.commit()
        (music / "Old/Blue/bonus.ogg").writeBytes(b("other music"))
        val p = trash.plan(dup, keep)
        p["_same"] = mapOf<String, String>()
        val move = original(shutil, "move"); val calls = mutableListOf<Any?>()

        fun secondFails(src: Any?, dst: Any?): Any? {
            calls.add(src)
            if (len(calls) > 1) {
                throw OSError("disk full")
            }
            return move(src, dst)
        }

        val e = patch(shutil, "move", ::secondFails) { assertRaises<OSError> {
            trash._move(p, "now")
        } }
        assertEqual(trash._moved[e], 1)
        assertEqual(database.query("SELECT key FROM u.likes"), listOf(dictOf("key" to dupKey)))
    }

    @Test fun test_a_kept_file_that_is_one_of_those_going_is_seen() {
        val f = music / "a.flac"
        f.writeBytes(b("x"))
        assertTrue(trash._leadsTo(mapOf("a.flac" to f), listOf(f)))
        assertFalse(trash._leadsTo(mapOf("b.flac" to f), listOf()))
    }

    @Test fun test_a_music_folder_without_a_trash_has_nothing_to_empty() {
        (music / trash.TRASH_DIR).writeBytes(b("a file of that name"))
        assertEqual(trash.empty("DELETE", lan), dictOf("deleted_files" to 0, "deleted_size" to 0))
        assertTrue((music / trash.TRASH_DIR).isFile())
    }
}
