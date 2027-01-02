/** Playlists (server/playlists.py): each profile's own, changed by what is done and not by how they look afterwards, and what is taken away can come back. */
package test_playlists

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

open class Base : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    lateinit var sam: String
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        for ((target, name, value) in listOf(Triple(config, "DATA_DIR", root), Triple(renderers, "SETTINGS_FILE", root / "settings.json"))) {
            val p = patcher(target, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        addCleanup { _close() }
        val c = database.conn()
        for (a in 1 until 7) {
            c.execute(
                "INSERT INTO albums (id, key, title, artist, folder, art_hash) VALUES (?, ?, ?, 'Artist', ?, ?)",
                a, "$a\u001fa", "Album $a", str(a), if (a != 2) "cover$a" else "",
            )
            for (n in 1 until 4) {
                val t = a * 10 + n
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                    " VALUES (?, ?, ?, 0, 0, ?, 'Artist', 'x', ?, 100, ?)",
                    t, "$a/0$n.flac", str(a), "Song $t", n, a,
                )
            }
        }
        c.commit()
        sam = profiles.add("Sam")
    }

    companion object {
        open fun _close() {
            database.conn().close()
            database._conn = null
            profiles._known = mutableSetOf(profiles.MAIN)
        }
    }

    fun make(vararg ids: Any?, name: String = "Sunday", id: String? = null): Dict {
        val body = dictOf("name" to name, "track_ids" to ids.toMutableList())
        if (id != null) body["id"] = id
        return playlists.create(body)
    }

    fun ids(playlist: Any?): List<Any?> {
        return items(playlists.get(playlist as String)["items"]).map { i -> i["id"] }
    }

    fun lines(playlist: Any?): List<Any?> {
        return items(playlists.get(playlist as String)["items"]).map { i -> i["item"] }
    }

    fun refused(status: Int, asked: () -> Any?) {
        val e = assertRaises<playlists.PlaylistError> {
            asked()
        }
        assertEqual(e.status, status)
    }

    fun sql(text: String, vararg args: Any?): Any? {
        var n: Any? = null
        database.lock().hold {
            n = database.conn().execute(text, *args).rowcount
            database.conn().commit()
        }
        return n
    }
}


class PlaylistTest : Base() {
    /** The number of tracks counts every line that is shown, with or without its file. And these words tell a client to take another id. */
    @Test fun test_what_clients_go_by() {
        val p = make(11, 12, 11)["id"]
        sql("DELETE FROM tracks WHERE id = 11")
        val done = playlists.change(p as String, "remove", dictOf("items" to mutableListOf(2)))
        assertEqual(Pair(done["tracks"], ids(p)), Pair(2, listOf(null, null)))
        val mark = "a".repeat(32)
        make(13, id = mark)
        playlists.change(mark as String, "delete", dictOf())
        assertRaisesRegex<playlists.PlaylistError>("^choose another id\$") {
            make(13, id = mark)
        }
    }

    @Test fun test_made_and_read() {
        val p = make(11, 32, 11)
        assertEqual(listOf(p["name"], p["tracks"], p["duration"], p["added"], p["missing"], p["rev"]), listOf("Sunday", 3, 300, listOf(1, 2, 3), 0, 1))
        assertEqual(p["covers"], listOf("cover1", "cover3"))
        val got = playlists.get(p["id"] as String)
        assertEqual(items(got["items"]).map { i -> i["id"] }, listOf(11, 32, 11), "the same track twice")
        assertEqual(
            got.list<Any?>("items")[1],
            dictOf(
                "item" to 2,
                "id" to 32,
                "title" to "Song 32",
                "artist" to "Artist",
                "album" to "Album 3",
                "album_id" to 3,
                "art_hash" to "cover3",
                "duration" to 100,
                "liked" to false,
            ),
        )
        assertEqual(p.filterKeys { k -> k !in listOf("added", "missing") }, playlists.listing().list<Any?>("playlists")[0])
    }

    @Test fun test_an_album_in_its_order_and_an_empty_one() {
        assertEqual(ids(playlists.create(dictOf("name" to "One", "album_id" to 3))["id"]), listOf(31, 32, 33))
        val empty = playlists.create(dictOf("name" to "Two"))
        assertEqual(listOf(empty["tracks"], empty["duration"], empty["covers"], ids(empty["id"])), listOf(0, 0, listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_four_covers_at_most_each_album_once() {
        assertEqual(make(21, 11, 12, 31, 41, 51, 61)["covers"], listOf("cover1", "cover3", "cover4", "cover5"))
    }

    @Test fun test_names() {
        assertEqual(playlists.create(dictOf("name" to "  Late \n night\ud83d "))["name"], "Late night")
        for (bad in listOf("", "  ", "\u200b‮\u0000", null, 7, listOf("x"), "x".repeat(201))) {
            refused(400) { playlists.create(dictOf("name" to bad)) }
        }
        make(name = "Same")
        make(name = "Same")
    }

    @Test fun test_what_is_no_request() {
        val p = make(11)["id"]
        for (body in listOf(dictOf(), dictOf("track_ids" to mutableListOf<Any?>()), dictOf("track_ids" to "11"), dictOf("track_ids" to mutableListOf(true)), dictOf("track_ids" to mutableListOf(1.0)), dictOf("track_ids" to mutableListOf(-1)), dictOf("track_ids" to mutableListOf(pow(2, 63))),
                     dictOf("track_ids" to mutableListOf(11), "after" to "1"), dictOf("track_ids" to mutableListOf(11), "once" to "short"), dictOf("track_ids" to mutableListOf(11), "once" to 5), dictOf("album_id" to "1"))) {
            refused(400) { playlists.change(p as String, "add", body) }
        }
        refused(404) { playlists.change(p as String, "add", dictOf("album_id" to 99)) }
        refused(404) { playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(99))) }
        refused(400) { playlists.change(p as String, "move", dictOf("items" to mutableListOf(1))) }
        refused(400) { playlists.change(p as String, "remove", dictOf("items" to null)) }
        assertRaises<KeyError> { playlists.change(p as String, "burn", dictOf()) }
        assertEqual(Pair(ids(p), playlists.get(p as String)["rev"]), Pair(listOf(11), 1), "nothing changed")
    }

    @Test fun test_added_at_the_end_after_a_line_and_at_the_start() {
        val p = make(11, 12)["id"]
        assertEqual(playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(31, 32)))["added"], listOf(3, 4))
        playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(41, 42), "after" to 1))
        playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(51), "after" to 0))
        val done = playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(61, 99), "after" to 77))
        assertEqual(ids(p), listOf(51, 11, 41, 42, 12, 31, 32, 61))
        assertEqual(Triple(done["missing"], done["tracks"], done["rev"]), Triple(1, 8, 5))
    }

    @Test fun test_moved() {
        val p = make(11, 12, 13, 21, 22)["id"]
        for ((items, after, then) in listOf(
            Triple(listOf(3), 0, listOf(3, 1, 2, 4, 5)), Triple(listOf(1, 5), 4, listOf(3, 2, 4, 1, 5)), Triple(listOf(5, 3), 2, listOf(2, 5, 3, 4, 1)), Triple(listOf(2), 99, listOf(5, 3, 4, 1, 2)),
            Triple(listOf(4, 1), 4, listOf(5, 3, 4, 1, 2)), Triple(listOf(5), 5, listOf(5, 3, 4, 1, 2)), Triple(listOf(1, 3), 1, listOf(5, 4, 1, 3, 2)), Triple(listOf(4, 4, 88), 0, listOf(4, 5, 1, 3, 2)),
        )) {
            playlists.change(p as String, "move", dictOf("items" to items, "after" to after))
            assertEqual(lines(p), then, Pair(items, after))
        }
        val rev = playlists.get(p as String)["rev"]
        assertEqual(playlists.change(p as String, "move", dictOf("items" to mutableListOf(4), "after" to 0))["rev"], rev, "nothing changed")
        assertEqual(playlists.change(p as String, "move", dictOf("items" to mutableListOf(88), "after" to 0))["rev"], rev)
    }

    @Test fun test_taken_out_and_put_back_where_it_was() {
        val p = make(11, 12, 13, 21)["id"]
        playlists.change(p as String, "remove", dictOf("items" to mutableListOf(2, 3, 99)))
        assertEqual(Triple(ids(p), playlists.get(p as String)["tracks"], playlists.get(p as String)["duration"]), Triple(listOf(11, 21), 2, 200))
        val rev = playlists.get(p as String)["rev"]
        assertEqual(playlists.change(p as String, "remove", dictOf("items" to mutableListOf(2)))["rev"], rev, "twice is once")
        playlists.change(p as String, "move", dictOf("items" to mutableListOf(4), "after" to 0))
        playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(31)))
        playlists.change(p as String, "put_back", dictOf("items" to mutableListOf(2, 3)))
        assertEqual(ids(p), listOf(21, 11, 12, 13, 31))
    }

    @Test fun test_what_was_taken_out_goes_for_good_after_an_hour_and_its_number_with_it() {
        val p = make(11, 12, 13)["id"]
        playlists.change(p as String, "remove", dictOf("items" to mutableListOf(2, 3)))
        sql("UPDATE u.playlist_tracks SET removed_at = removed_at - 3601 WHERE item = 2")
        assertEqual(ids(playlists.change(p as String, "put_back", dictOf("items" to mutableListOf(2, 3)))["id"]), listOf(11, 13))
        playlists.change(p as String, "remove", dictOf("items" to mutableListOf(3)))
        sql("UPDATE u.playlist_tracks SET removed_at = 1 WHERE item = 3")
        assertEqual(playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(21)))["added"], listOf(4), "never the number of another")
        playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(22), "after" to 1))
        assertEqual(ids(p), listOf(11, 22, 21), "though the places have a gap")
    }

    @Test fun test_two_that_change_it_at_the_same_time_keep_each_others_work() {
        val p = make(11, 12, 13)["id"]
        val ways = mutableListOf(Pair("add", dictOf("track_ids" to mutableListOf(31), "after" to 1)), Pair("remove", dictOf("items" to mutableListOf(2))), Pair("move", dictOf("items" to mutableListOf(3), "after" to 0)), Pair("rename", dictOf("name" to "Both")))
        random.shuffle(ways)
        val threads = ways.map { w -> threading.Thread(target = { playlists.change(p as String, w.first, w.second) }) }
        for (t in threads) {
            t.start()
        }
        for (t in threads) {
            t.join(10)
        }
        val got = playlists.get(p as String)
        assertEqual(Triple(items(got["items"]).map { i -> i["id"] }, got["name"], got["rev"]), Triple(listOf(13, 11, 31), "Both", 5))
    }

    @Test fun test_sent_twice_it_counts_once() {
        val mark = "x".repeat(16)
        val p = make(11, id = mark)
        val again = make(12, id = mark, name = "Other")
        assertEqual(Triple(again["id"], again["name"], ids(mark)), Triple(p["id"], "Sunday", listOf(11)))
        val first = playlists.change(mark as String, "add", dictOf("track_ids" to mutableListOf(21, 22), "once" to "y".repeat(16)))
        val second = playlists.change(mark as String, "add", dictOf("track_ids" to mutableListOf(21, 22), "once" to "y".repeat(16)))
        assertEqual(listOf(first["added"], second["added"], first["rev"], second["rev"]), listOf(listOf(2, 3), listOf(2, 3), 2, 2))
        assertEqual(ids(mark), listOf(11, 21, 22))
        for (bad in listOf("x".repeat(15), "x".repeat(65), "../../etc/passwd!", 5, "")) {
            refused(400) { playlists.create(dictOf("name" to "n", "id" to bad)) }
        }
    }

    @Test fun test_deleted_and_back() {
        val p = make(11)["id"]; val other = make(12, name = "Other")["id"]
        assertIsNotNone(playlists.change(p as String, "delete", dictOf())["deleted_at"])
        assertEqual(items(playlists.listing()["playlists"]).map { x -> x["id"] }, listOf(other))
        assertEqual(items(playlists.listing(deleted = true)["playlists"]).map { x -> x["id"] }, listOf(p))
        assertRaises<KeyError> { playlists.get(p as String) }
        for (what in listOf("add", "remove", "put_back", "move", "rename")) {
            assertRaises<KeyError> { playlists.change(p as String, what, dictOf("track_ids" to mutableListOf(11), "items" to mutableListOf(1), "after" to 0, "name" to "x")) }
        }
        playlists.change(p as String, "delete", dictOf())
        playlists.change(p as String, "restore", dictOf())
        playlists.change(p as String, "restore", dictOf())
        assertEqual(Pair(ids(p), playlists.listing(deleted = true)), Pair(listOf(11), dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0)))
        playlists.change(p as String, "delete", dictOf())
        sql("UPDATE u.playlists SET deleted_at = ? WHERE id = ?", time.time() - 31 * 86400, p)
        assertEqual(playlists.listing(deleted = true), dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0))
        assertRaises<KeyError> { playlists.change(p as String, "restore", dictOf()) }
        make(11)
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.playlist_tracks WHERE playlist = ?", p)[0]["n"], 0, "gone with its lines")
    }

    @Test fun test_deleted_for_good_makes_room() {
        val p = make(11, 12)["id"]
        assertRaises<KeyError> { playlists.change(p as String, "purge", dictOf()) }  // it has to be deleted first
        playlists.change(p as String, "delete", dictOf())
        val kept = playlists.listing()
        assertEqual(Triple(kept["playlists"], kept["deleted"], playlists.listing(deleted = true).list<Any?>("playlists")[0]["days_left"]), Triple(listOf<Any?>(), 1, 30))
        sql("UPDATE u.playlists SET deleted_at = ?", time.time() - 29.5 * 86400)
        assertEqual(playlists.listing(deleted = true).list<Any?>("playlists")[0]["days_left"], 1)
        profiles.use(sam) {
            assertRaises<KeyError> { playlists.change(p as String, "purge", dictOf()) }
        }
        patch(playlists, "MOST_LINES", 2) { patch(playlists, "MOST_LISTS", 1) {
            refused(409) { make(13) }
            playlists.change(p as String, "purge", dictOf())
            make(13)
        } }
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.playlist_tracks").map { r -> r["n"] }, listOf(1))
        for (what in listOf("restore", "purge", "delete")) {
            assertRaises<KeyError> { playlists.change(p as String, what, dictOf()) }
        }
    }

    @Test fun test_two_that_fill_it_at_the_same_time() {
        val a = make(11)["id"]; val b = make(12)["id"]
        val done = mutableListOf<Any?>()

        fun add(p: Any?) {
            try {
                playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(21, 22, 23)))
                done.add(true)
            } catch (e: playlists.PlaylistError) {
                done.add(false)
            }
        }

        patch(playlists, "MOST_LINES", 6) {
            val threads = listOf(a, b).map { p -> threading.Thread(target = { add(p) }) }
            for (t in threads) {
                t.start()
            }
            for (t in threads) {
                t.join(10)
            }
        }
        assertEqual(done.sorted(), listOf(false, true))
    }

    @Test fun test_which_ones_a_track_is_in() {
        val a = make(11, 12)["id"]; val b = make(12, name = "B")["id"]
        assertEqual(items(playlists.listing(trackId = 11)["playlists"]).associate { p -> p["id"] to p["has"] }, mapOf(a to true, b to false))
        playlists.change(a as String, "remove", dictOf("items" to mutableListOf(1)))
        assertFalse(items(playlists.listing(trackId = 11)["playlists"]).any { p -> truthy(p["has"]) })
        assertNotIn("has", playlists.listing().list<Any?>("playlists")[0])
    }

    @Test fun test_only_its_own_profile_has_it() {
        val p = make(11, id = "m".repeat(32))["id"]
        profiles.use(sam) {
            assertEqual(playlists.listing(), dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0))
            assertRaises<KeyError> { playlists.get(p as String) }
            for (what in playlists.CHANGES) {
                assertRaises<KeyError> { playlists.change(p as String, what, dictOf("track_ids" to mutableListOf(12), "items" to mutableListOf(1), "after" to 0, "name" to "Mine now")) }
            }
            refused(409) { playlists.create(dictOf("name" to "x", "id" to p)) }
            userdata.setLike("track", 11, true)
        }
        assertEqual(Triple(ids(p), playlists.get(p as String)["name"], playlists.get(p as String).list<Any?>("items")[0]["liked"]), Triple(listOf(11), "Sunday", false))
        userdata.setLike("track", 11, true)
        assertTrue(playlists.get(p as String).list<Any?>("items")[0]["liked"])
    }

    @Test fun test_nothing_is_written_for_a_profile_that_was_removed_meanwhile() {
        profiles.use(sam) {
            profiles.remove(sam)
            refused(409) { playlists.create(dictOf("name" to "x")) }
        }
    }

    @Test fun test_as_much_as_a_profile_may_have() {
        patch(playlists, "MOST_LINES", 5) { patch(playlists, "MOST_LISTS", 3) {
            val a = make(11, 12, 13)["id"]
            playlists.change(make(21)["id"] as String, "delete", dictOf())
            refused(409) { playlists.change(a as String, "add", dictOf("track_ids" to mutableListOf(31, 32))) }
            refused(409) { playlists.create(dictOf("name" to "x", "track_ids" to mutableListOf(31, 32))) }
            refused(409) { playlists.change(a as String, "add", dictOf("track_ids" to listOf(31) * 6)) }
            assertEqual(Pair(ids(a), len(playlists.listing()["playlists"])), Pair(listOf(11, 12, 13), 1), "nothing of it is kept")
            playlists.change(a as String, "add", dictOf("track_ids" to mutableListOf(31)))
            make()
            refused(409) { playlists.create(dictOf("name" to "x")) }
            profiles.use(sam) {
                make(11, 12, 13, 21, 22)
            }
        } }
    }

    @Test fun test_a_track_that_is_gone_stays_with_its_name_and_comes_back() {
        val p = make(11, 12)["id"]
        val row = database.query("SELECT * FROM tracks WHERE id = 11")[0]
        sql("DELETE FROM tracks WHERE id = 11")
        var first = playlists.get(p as String).list<Any?>("items")[0]
        assertEqual(
            listOf(first["id"], first["title"], first["artist"], first["album"], first["album_id"], first["liked"]),
            listOf(null, "Song 11", "Artist", "Album 1", null, false),
        )
        assertEqual(playlists.get(p as String)["tracks"], 2)
        sql(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, duration, album_id) VALUES (900, ?, '1', 0, 0, 'New title', 'A', 9, 1)",
            row["path"],
        )
        first = playlists.get(p as String).list<Any?>("items")[0]
        assertEqual(Triple(first["id"], first["title"], first["duration"]), Triple(900, "New title", 9))
    }

    @Test fun test_it_follows_a_copy_that_is_kept() {
        val p = make(11, 12)["id"]
        database.lock().hold {
            userdata.moveTracks(database.conn(), mapOf("1/01.flac" to "3/01.flac"))
            database.conn().commit()
        }
        assertEqual(ids(p), listOf(31, 12))
    }

    @Test fun test_what_moved_while_an_older_version_ran_is_found_by_the_names_given_up() {
        val p = make(11, 12, 13)["id"]
        for ((old, new) in listOf(Pair("1/01.flac", "9/01.flac"), Pair("1/02.flac", "9/02.flac"))) {
            sql("UPDATE tracks SET path = ? WHERE path = ?", new, old)
            sql("INSERT INTO u.old_names VALUES ('track', ?, ?, ?)", old, new, time.time() + 1)
        }
        assertEqual(ids(p), listOf(null, null, 13))
        sql("INSERT INTO u.old_names VALUES ('track', '1/02.flac', '2/02.flac', ?)", time.time() + 1)
        sql("INSERT INTO u.old_names VALUES ('track', '1/03.flac', '2/03.flac', ?)", time.time() + 1)
        playlists.follow()
        assertEqual(ids(p), listOf(11, null, 13), "not when two fit, nor when it is still there")
        sql("UPDATE u.old_names SET at = 1")
        val q = make(21)["id"]
        sql("INSERT INTO u.old_names VALUES ('track', '2/01.flac', '3/01.flac', 1)")
        sql("DELETE FROM tracks WHERE id = 21")
        playlists.follow()
        assertEqual(ids(q), listOf(null), "that name meant another track, before this line was made")
    }

    @Test fun test_a_line_says_what_the_library_shows() {
        val p = make(11)["id"]
        sql("UPDATE tracks SET title = 'Better', duration = 250, edit_artist = 'Ada' WHERE id = 11")
        playlists.follow()
        assertEqual(playlists.listing().list<Any?>("playlists")[0]["duration"], 250)
        sql("DELETE FROM tracks WHERE id = 11")
        playlists.follow()
        val gone = playlists.get(p as String).list<Any?>("items")[0]
        assertEqual(listOf(gone["id"], gone["title"], gone["artist"], gone["duration"]), listOf(null, "Better", "Ada", 250))
    }

    @Test fun test_an_error_half_way_leaves_all_as_it_was() {
        val p = make(11, 12)["id"]
        patch(playlists, "_order", sideEffect = OSError("disk")) { assertRaises<OSError> {
            playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(21), "after" to 1))
        } }
        val got = playlists.get(p as String)
        assertEqual(Pair(items(got["items"]).map { i -> i["id"] }, got["rev"]), Pair(listOf(11, 12), 1))
        assertEqual(playlists.change(p as String, "add", dictOf("track_ids" to mutableListOf(21)))["added"], listOf(3))
    }

    @Test fun test_a_backup_has_them() {
        val p = make(11, 12)["id"]
        val made = backup.makeZip(root / "backups", includeLibrary = false, dbs = Pair(root / "library.db", root / "user.db"))

        with_(zipfile.ZipFile(made)) { z ->
            z.extract("user.db", root / "out")
        }
        val c = sqlite3.connect(str(root / "out/user.db"))
        assertEqual(c.execute("SELECT playlist, track_path FROM playlist_tracks ORDER BY place").fetchall(), listOf(Pair(p, "1/01.flac"), Pair(p, "1/02.flac")))
        c.close()
    }

    @Test fun test_any_order_of_changes_is_that_of_a_plain_list() {
        val rnd = random.Random(5)
        val p = make(11, 12, 13)["id"] as String; var model = mutableListOf(1, 2, 3); val out = mutableSetOf<Int>()
        var nxt = 4
        for (n in 0 until 300) {
            val what = rnd.choice(listOf("add", "move", "remove", "put_back"))
            val after = rnd.choice((listOf(0, 999) + model))
            var at: Int
            if (what == "add" && len(model) < 25) {
                val new = mutableListOf(nxt, nxt + 1)
                nxt += 2
                at = if (after == 0) 0 else if (after in model) model.indexOf(after) + 1 else model.size
                model.addAll(at, new)
                playlists.change(p, "add", dictOf("track_ids" to mutableListOf(21, 22), "after" to after))
            } else if (what == "move") {
                val live = model.filter { i -> i !in out }
                val items = rnd.sample(live, minOf(live.size, 3))
                if (items.isEmpty()) {
                    continue
                }
                val rest = model.filter { i -> i !in items }
                if (after in items) {
                    val before = model.subList(0, model.indexOf(after)).filter { i -> i !in items }
                    at = before.size
                } else {
                    at = if (after == 0) 0 else if (after in rest) rest.indexOf(after) + 1 else rest.size
                }
                model = (rest.subList(0, at) + items + rest.subList(at, rest.size)).toMutableList()
                playlists.change(p, "move", dictOf("items" to items, "after" to after))
            } else if (what in listOf("remove", "put_back") && model.isNotEmpty()) {
                val i = rnd.choice(model)
                if (what == "remove") out.add(i) else out.remove(i)
                playlists.change(p, what, dictOf("items" to mutableListOf(i)))
            }
            assertEqual(lines(p), model.filter { i -> i !in out })
        }
    }
}


class PlayTest : Base() {
    @Test fun test_what_goes_in_the_queue() {
        val p = make(11, 12, 11, 13)["id"]
        assertEqual(playlists.toPlay(p as String), Pair(listOf(11, 12, 11, 13), 0))
        assertEqual(playlists.toPlay(p as String, 3), Pair(listOf(11, 12, 11, 13), 2), "that line, not the first of the same track")
        sql("DELETE FROM tracks WHERE id = 12")
        assertEqual(Pair(playlists.toPlay(p as String), playlists.toPlay(p as String, 2)), Pair(Pair(listOf(11, 11, 13), 0), Pair(listOf(11, 11, 13), 1)), "a file that is gone is left out")
        playlists.change(p as String, "remove", dictOf("items" to mutableListOf(1)))
        refused(409) { playlists.toPlay(p as String, 1) }
        sql("DELETE FROM tracks WHERE id = 13")
        refused(409) { playlists.toPlay(p as String, 4) }
        sql("DELETE FROM tracks")
        refused(409) { playlists.toPlay(p as String) }
        refused(409) { playlists.toPlay(make()["id"] as String) }
    }
}


class RequestTest : Base() {
    lateinit var httpd: http.server.ThreadingHTTPServer
    override fun setUp() {
        super.setUp()
        val p = patcher(Handler::class, "logRequest", { })
        p.start()
        addCleanup { p.stop() }
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
    }

    /** The status, what was said, the tag. */
    fun ask(method: String, path: String, body: Any? = null, vararg headers: Pair<String, Any?>): List<Any?> {
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        c.request(
            method,
            path, if (body == null) null else json.dumps(body),
            dictOf("Content-Type" to "application/json", *headers.map { it.first.replace("_", "-") to it.second }.toTypedArray()),
        )
        val r = c.getresponse()
        val said = r.read(); val tag = r.headers["ETag"]
        c.close()
        return listOf(r.status, if (truthy(said)) json.loads(said) else null, tag)
    }

    @Test fun test_the_way_of_a_playlist() {
        var (status, p, _) = ask("POST", "/api/playlists", dictOf("name" to "Sunday", "track_ids" to mutableListOf(11, 12)))
        assertEqual(Pair(status, p["tracks"]), Pair(200, 2))
        val at = "/api/playlists/${s(p["id"])}"
        assertEqual(ask("POST", "$at/add", dictOf("album_id" to 3))[1]["added"], listOf(3, 4, 5))
        val (status2, got, tag) = ask("GET", at); status = status2
        assertEqual(Pair(status, len(got["items"])), Pair(200, 5))
        assertEqual(ask("GET", at, null, "If_None_Match" to tag)[0], 304, "not sent again")
        ask("POST", "$at/remove", dictOf("items" to mutableListOf(1)))
        assertEqual(ask("GET", at, null, "If_None_Match" to tag)[0], 200)
        assertEqual(items(ask("GET", "/api/playlists?track=12")[1]["playlists"]).map { x -> x["has"] }, listOf(true))
        assertEqual(ask("GET", at, null, "X_Wax_Profile" to sam)[0], 404)
        assertEqual(ask("GET", "/api/playlists", null, "X_Wax_Profile" to sam)[1], dictOf("playlists" to mutableListOf<Any?>(), "deleted" to 0))
        assertEqual(ask("POST", "$at/delete", dictOf(), "X_Wax_Profile" to sam)[0], 404)
        assertEqual(ask("POST", "$at/delete", dictOf())[0], 200)
        assertEqual(ask("GET", at)[0], 404)
        assertEqual(ask("GET", "/api/playlists?deleted=1")[1]["deleted"], 1)
    }

    @Test fun test_what_is_refused() {
        for (path in listOf(
            "/api/playlists/short/add",
            "/api/playlists/${s("x".repeat(16))}/burn",
            "/api/playlists/${s("x".repeat(16))}/add",
            "/api/playlists/${s("x".repeat(16))}",
            "/api/playlists/a/b/c",
        )) {
            assertEqual(ask("POST", path, dictOf("track_ids" to mutableListOf(11)))[0], 404, path)
        }
        assertEqual(ask("POST", "/api/playlists", dictOf("name" to ""))[0], 400)
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        c.request("POST", "/api/playlists", "[".repeat(400_000), dictOf("Content-Type" to "application/json"))
        assertEqual(c.getresponse().status, 400)
        c.close()
        assertEqual(ask("GET", "/api/playlists/${s("x".repeat(16))}")[0], 404)
        assertEqual(ask("GET", "/api/playlists?track=abc")[1]["playlists"], listOf<Any?>())
    }

    @Test fun test_anothers_a_deleted_and_an_invented_one_are_answered_the_same() {
        var theirs: Any? = null
        var gone: Any? = null
        profiles.use(sam) {
            theirs = make(11)["id"]
            gone = make(11)["id"]
            playlists.change(gone as String, "delete", dictOf())
        }
        val mine = make(12)["id"]; val old = make(12)["id"]
        playlists.change(old as String, "delete", dictOf())
        val body = dictOf("track_ids" to mutableListOf(11), "items" to mutableListOf(1), "after" to 0, "name" to "x")
        val none = listOf<String>()
        for ((p, but) in listOf(Pair(theirs, none), Pair(gone, none), Pair("z".repeat(32), none), Pair(old, listOf("delete", "restore", "purge")), Pair(mine, null))) {
            for (tag in listOf(arrayOf<Pair<String, Any?>>(), arrayOf<Pair<String, Any?>>("If_None_Match" to "*"))) {
                assertEqual(eq(ask("GET", "/api/playlists/${s(p)}", headers = tag).subList(0, 2), listOf(404, dictOf("error" to "not found"))), but != null, p)
            }
            for (what in if (but != null) playlists.CHANGES else listOf()) {
                if (what !in but) {
                    assertEqual(ask("POST", "/api/playlists/${s(p)}/${s(what)}", body).subList(0, 2), listOf(404, dictOf("error" to "not found")), Pair(p, what))
                    assertEqual(ask("POST", "/api/playlists/${s(p)}/${s(what)}", dictOf()).subList(0, 2), listOf(404, dictOf("error" to "not found")), "also when it asks nothing right")
                }
            }
        }
        profiles.use(sam) {
            assertEqual(Pair(ids(theirs), playlists.listing()["deleted"]), Pair(listOf(11), 1))
        }
    }

    @Test fun test_the_rules_that_every_client_follows() {
        val cases = json.loads((Path(__test__).parent.parent / "shared/cases/playlists.json").readText(encoding = "utf-8")) as Dict
        val number = dictOf("a" to 11, "b" to 12, "c" to 13, "d" to 21)
        val p = ask("POST", "/api/playlists", dictOf("name" to "One", "track_ids" to items(cases["tracks"]).map { t -> number[t] }))[1]
        val at = "/api/playlists/${s(p["id"])}"; var rev = p["rev"]
        for (step in items(cases["steps"])) {
            val one = step as Map<String, Any?>
            val body = LinkedHashMap(step["with"] as Map<String, Any?>)
            if ("tracks" in body) {
                body["track_ids"] = items(body.remove("tracks")).map { t -> number[t] }
            }
            subTest("step" to step) {
                val (status, said, _) = ask("POST", "$at/${s(step["do"])}", body)
                assertEqual(status, one["status"] ?: 200)
                if (!eq(status, 200)) {
                    return@subTest
                }
                if (step["do"] != "purge") {
                    assertEqual(said["rev"], long(rev) + if (truthy(step["same"])) 0 else 1)
                    rev = said["rev"]
                    assertEqual(Pair((said as Map<*, *>)["added"], said["name"]), Pair(step["added"], if ("name" in one) one["name"] else said["name"]))
                }
                val page = ask("GET", at)
                assertEqual(if (eq(page[0], 200)) items(page[1]["items"]).map { i -> i["item"] } else null, step["then"])
            }
        }
    }

    @Test fun test_play_shuffle_and_add() {
        // a player of its own, with what Python's mock stands for replaced
        val pl = player.Player(root / "queue.json", poll = false)
        val said = dictOf("queue_length" to 3)
        val p = make(11, 12, 13)["id"]; val empty = make()["id"]
        val gone = make(11)["id"]
        playlists.change(gone as String, "delete", dictOf())
        val play = "/api/player/play"; val add = "/api/player/queue/add"
        patch(pl, "tellOther", returnValue = null) { patch(pl, "playTracks", returnValue = said) { playTracks -> patch(pl, "add", returnValue = said) { add_ -> patch(Handler::class, "_zone", { self: Handler -> pl }) {
            for ((body, asked) in listOf(
                Pair(dictOf(), Triple(listOf(11, 12, 13), null, false)),
                Pair(dictOf("item" to 2), Triple(listOf(11, 12, 13), 1, false)),
                Pair(dictOf("shuffle" to true), Triple(listOf(11, 12, 13), null, true)),
                Pair(dictOf("shuffle" to true, "item" to 3), Triple(listOf(11, 12, 13), 2, true)),
            )) {
                assertEqual(ask("POST", play, dictOf("playlist" to p, *body.pairs))[0], 200)
                playTracks.assertCalledWith(asked.first, asked.second, asked.third)
            }
            assertEqual(ask("POST", add, dictOf("playlist" to p, "where" to "next"))[0], 200)
            add_.assertCalledWith(listOf(11, 12, 13), "next")
            playTracks.resetMock(); add_.resetMock()
            for (path in listOf(play, add)) {
                for (bad in listOf(gone, "z".repeat(32), "", null, 7, listOf("x"), dictOf("id" to p))) {
                    assertEqual(ask("POST", path, dictOf("playlist" to bad)).subList(0, 2), listOf(404, dictOf("error" to "not found")), Pair(path, bad))
                }
                assertEqual(ask("POST", path, dictOf("playlist" to p), "X_Wax_Profile" to sam).subList(0, 2), listOf(404, dictOf("error" to "not found")), "somebody else's")
                assertEqual(ask("POST", path, dictOf("playlist" to empty))[0], 409)
            }
            assertEqual(ask("POST", play, dictOf("playlist" to p, "item" to 9))[0], 409)
            for (bad in listOf("x", "2", true, 2.5, float("inf"), -1, listOf(1))) {
                assertEqual(ask("POST", play, dictOf("playlist" to p, "item" to bad))[0], 409, bad)
            }
            playTracks.assertNotCalled()
            add_.assertNotCalled()
        } } } }
    }

    @Test fun test_no_place_on_the_disk_in_any_answer() {
        val p = make(11, 12)["id"]
        sql("DELETE FROM tracks WHERE id = 11")
        for (path in listOf("/api/playlists/${s(p)}", "/api/playlists", "/api/playlists?track=12")) {
            assertNotIn(".flac", json.dumps(ask("GET", path)[1]))
        }
    }

    @Test fun test_a_long_one_goes_in_one_request() {
        var (status, p, _) = ask("POST", "/api/playlists", dictOf("name" to "Long", "track_ids" to listOf(10_000_000_001L) * 40_000 + listOf(11) * 20_000))
        assertEqual(Pair(status, p), Pair(409, dictOf("error" to playlists._full().message)))
        val (status2, p2, _) = ask("POST", "/api/playlists", dictOf("name" to "Long", "track_ids" to listOf(10_000_000_001L) * 20_000 + listOf(11) * 20_000)); status = status2; p = p2
        assertEqual(Triple(status, p["tracks"], p["missing"]), Triple(200, 20_000, 20_000))
    }
}


/** A playlist that is gone for good, and one with nothing to play. */
class RefusalTest : Base() {
    @Test fun test_one_deleted_too_long_ago_is_not_there_any_more() {
        val p = make(11)["id"]
        playlists.change(p as String, "delete", dictOf())
        sql("UPDATE u.playlists SET deleted_at = ? WHERE id = ?", time.time() - playlists.KEEP_DAYS * 86400 - 1, p)
        database.lock().hold { assertRaises<playlists.NotHere> {
            playlists._mine(database.conn(), p as String, deleted = true)
        } }
        database.lock().hold { assertRaises<playlists.NotHere> {
            playlists._mine(database.conn(), p as String, deleted = null)
        } }
    }

    @Test fun test_a_deleted_one_is_only_there_to_be_taken_back() {
        val p = make(11)["id"]
        database.lock().hold { assertRaises<playlists.NotHere> {
            playlists._mine(database.conn(), p as String, deleted = true)
        } }
        playlists.change(p as String, "delete", dictOf())
        assertRaises<playlists.NotHere> {
            playlists.get(p as String)
        }
    }

    @Test fun test_why_nothing_plays() {
        val empty = make()["id"]
        refused(409) { playlists.toPlay(empty as String) }
        val p = make(11, 12)["id"]
        sql("DELETE FROM tracks WHERE id = 12")
        assertEqual(playlists.toPlay(p as String, most = 1), Pair(listOf(11), 0))
        assertRaisesRegex<playlists.PlaylistError>("nothing comes after it") {
            playlists.toPlay(p as String, lines(p)[1])
        }
        assertRaisesRegex<playlists.PlaylistError>("not in the playlist") {
            playlists.toPlay(p as String, 999999)
        }
        assertRaisesRegex<playlists.PlaylistError>("at most") {
            playlists.toPlay(p as String, most = 0)
        }
        sql("DELETE FROM tracks WHERE id = 11")
        assertRaisesRegex<playlists.PlaylistError>("files of this playlist are gone") {
            playlists.toPlay(p as String)
        }
    }
}
