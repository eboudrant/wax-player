/** The owner's corrections of an album: shown everywhere, undone at will, and nothing about the album is lost. */
package test_albumedits

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import test_albumsets.SetsCase
import test_albumsets.addAlbum
import testing.*

var FFMPEG = shutil.which("ffmpeg")
val TIDE = "ORBITS: Low Tide"


open class EditsCase : SetsCase() {
    var wasOnline: Any? = null
    override fun setUp() {
        super.setUp()
        wasOnline = config.METADATA_ONLINE; config.METADATA_ONLINE = false
        addCleanup { { setattr(config, "METADATA_ONLINE", wasOnline) }() }
    }

    open fun rows(): Any? {
        return userRows()
    }

    open fun key(albumId: Any?): Any? {
        return database.query("SELECT key FROM albums WHERE id = ?", albumId)[0]["key"]
    }

    open fun shown(albumId: Any?): Any? {
        val a = database.getAlbum(long(albumId))
        return listOf(a["title"], a["artist"], a["year"], a["genre"])
    }

    /** The files were tagged again: the scan reads the new tags into the same rows. */
    open fun retag(folder: Any?, vararg tags: Pair<String, Any?>) {
        val c = database.conn()
        c.execute("UPDATE tracks SET ${tags.map { k -> "${k.first} = ?" }.joinToString(", ")} WHERE folder = ?", *tags.map { it.second }.toTypedArray(), folder)
        c.commit()
        scanner.rebuildAlbums()
    }

    open fun listen(song: Any?) {
        val i = history.openListen(long(track(song)), 0.0, "r")!!
        history.updateListen(i, 200.0, 200.0, true, "finished")
    }
}


class NothingLostTest : EditsCase() {
    var album: Any? = null
    override fun setUp() {
        super.setUp()
        album = id(TIDE)
        userdata.setAlbumTags(long(album), listOf("sea", "late night"))
        userdata.setLike("album", long(album), true)
        userdata.setLike("track", long(track("Ebb")), true)
        userdata.recordPlay(long(track("Ebb")), "r")
        listen("Salt")
        val key = this.key(album)
        metadata.store(key as String, dictOf("status" to "found", "mbid" to "m1"))
        covers._store(key as String, "a".repeat(16) as String, "upload")
        val c = database.conn()
        c.execute("INSERT INTO u.album_discogs VALUES (?, 'release', 7, 1)", key)
        c.execute("INSERT INTO u.album_loudness VALUES (?, -14, 'tags', 3, 1)", key)
        c.commit()
    }

    @Test fun test_correct_scan_correct_again_undo() {
        val data = rows(); val key = this.key(album)
        val tracks = database.query("SELECT id, path, album_id, home_key FROM tracks ORDER BY id")

        fun same(step: Any?) {
            assertEqual(rows(), data, step)
            assertEqual(this.key(album), key, step)
            assertEqual(database.query("SELECT id, path, album_id, home_key FROM tracks ORDER BY id"), tracks, step)
            val a = database.getAlbum(long(album))
            assertEqual(listOf(a["tags"], a["liked"], a["plays"], a["listened"]), listOf(listOf("late night", "sea"), true, 1, 200), step)
        }

        albumedits.save(long(album), dictOf("title" to "Low Tide", "artist" to "A. Reyes", "year" to "2019", "genre" to "Ambient, drone"))
        same("corrected")
        assertEqual(shown(album), listOf("Low Tide", "A. Reyes", 2019, "Ambient, drone"))
        scanner.rebuildAlbums()
        same("scanned")
        assertEqual(shown(album), listOf("Low Tide", "A. Reyes", 2019, "Ambient, drone"))
        albumedits.save(long(album), dictOf("artist" to "Ada R."))
        same("corrected again")
        assertEqual(shown(album), listOf("Low Tide", "Ada R.", 2019, "Ambient, drone"))
        albumedits.save(long(album), dictOf("title" to null, "artist" to null, "year" to null, "genre" to null))
        same("undone")
        assertEqual(shown(album), listOf(TIDE, "Ada Reyes", 2020, ""))
        assertEqual(database.query("SELECT * FROM u.album_edits"), listOf<Any?>())
    }

    @Test fun test_the_tags_of_the_tracks_are_kept() {
        val tags = "SELECT path, title, artist, album, album_artist, year, genre FROM tracks ORDER BY id"
        val before = database.query(tags)
        albumedits.save(long(album), dictOf("title" to "Low Tide", "artist" to "A. Reyes", "year" to 1999, "genre" to "Dub"))
        assertEqual(database.query(tags), before)
    }

    /** Another title in the files is another key: the correction goes along, as the likes and the tags do. */
    @Test fun test_files_tagged_again() {
        val folder = "Ada Reyes - Orbits (2020) [FLAC]/CD2"
        albumedits.save(long(album), dictOf("title" to "Low Tide", "year" to 2019))
        retag(folder, "album" to "ORBITS II: Low Tide", "year" to 2021)
        val a = albums()["Low Tide"]
        assertEqual(listOf(a["year"], a["liked"], a["tags"], a["plays"]), listOf(2019, true, listOf("late night", "sea"), 1))
        val d = albumedits.details(long(a["id"])).dict("fields")
        assertEqual(Pair(d.dict("title")["files"], d.dict("year")["files"]), Pair("ORBITS II: Low Tide", 2021), "the files' new values, beside the corrections")
        albumedits.save(long(a["id"]), dictOf("title" to null, "year" to null))
        assertEqual(shown(a["id"]), listOf("ORBITS II: Low Tide", "Ada Reyes", 2021, ""))
    }

    @Test fun test_the_files_say_the_same_later() {
        albumedits.save(long(album), dictOf("year" to 2019))
        assertTrue(albumedits.details(long(album)).dict("fields")["year"]["edited"])
        retag("Ada Reyes - Orbits (2020) [FLAC]/CD2", "year" to 2019)
        assertFalse(albumedits.details(long(album)).dict("fields")["year"]["edited"], "nothing to undo")
    }

    /** user.db is what a backup holds; library.db is made again from the files. */
    @Test fun test_backup_and_restore() {
        albumedits.save(long(album), dictOf("title" to "Low Tide", "artist" to "A. Reyes"))
        for (n in config.ART_SIZES) {
            (config.ART_DIR / "${s("a".repeat(16))}-${s(n)}.jpg").writeBytes(b("x"))
        }
        val copy = root / "restored.db"
        val to = sqlite3.connect(str(copy))
        database.conn().backup(to, name = "u")
        assertEqual(len(backup._chosenCoverFiles(copy)), len(config.ART_SIZES), "with the owner's own picture")
        to.close()
        val tracks = database.query("SELECT * FROM tracks ORDER BY id")
        database.connect(root / "library2.db", copy)
        val c = database.conn()
        val names = tracks[0].keys.filter { k -> k !in listOf("id", "album_id", "album_disc", "home_key", "disc_name") && !k.startsWith("edit_") }
        c.executemany("INSERT INTO tracks (${", ".join(names)}) VALUES (${List(len(names)) { "?" }.joinToString(", ")})", tracks.reversed().map { t -> names.map { n -> t[n] } })
        c.commit()
        scanner.rebuildAlbums()
        val a = albums()["Low Tide"]
        assertEqual(listOf(a["artist"], a["liked"], a["tags"], a["plays"]), listOf("A. Reyes", true, listOf("late night", "sea"), 1))
        albumedits.save(long(a["id"]), dictOf("title" to null, "artist" to null))
        assertEqual(albums()[TIDE]["artist"], "Ada Reyes")
    }

    /** A backup from a Mac opened on a NAS: the correction follows the files' spelling, like the likes. */
    @Test fun test_accents_spelled_the_other_way() {
        addAlbum(unicodedata.normalize("NFC", "Zoé/Été"), "Ete", "Zoe", 2001, listOf("Un"))
        scanner.rebuildAlbums()
        val c = database.conn()
        c.execute("INSERT INTO u.album_edits VALUES (?, 'title', 'Summer', 1)", unicodedata.normalize("NFD", "Zoé/Été") + "\u001fete")
        c.commit()
        spelling.followAlbums()
        scanner.rebuildAlbums()
        assertIn("Summer", albums())
    }
}


class ShownEverywhereTest : EditsCase() {
    override fun setUp() {
        super.setUp()
        addAlbum("Mix", "The Mix", "Various Artists", 2010, listOf("One", "Two"))
        addAlbum("Guests", "With Guests", "Kite", 2011, listOf("Solo", "Duo"))
        val c = database.conn()
        c.execute("UPDATE tracks SET artist = 'Mira' WHERE title = 'One'")
        c.execute("UPDATE tracks SET artist = 'Kite feat. Mira' WHERE title = 'Duo'")
        c.commit()
        scanner.rebuildAlbums()
    }

    fun artists(albumId: Any?): Any? {
        return database.getAlbum(long(albumId))["tracks"].map { t -> t["artist"] }
    }

    @Test fun test_the_tracks_by_the_album_artist_follow() {
        val album = id("With Guests")
        albumedits.save(long(album), dictOf("artist" to "The Kites"))
        assertEqual(artists(album), listOf("The Kites", "Kite feat. Mira"), "a guest keeps the name in the files")
        val t = database.getTrack(long(track("Solo")))
        assertEqual(Pair(t["artist"], t["album"]), Pair("The Kites", "With Guests"), "what the player shows and sends")
        assertEqual(database.getTracks(longs(listOf(t["id"])))[long(t["id"])]["artist"], "The Kites")
    }

    @Test fun test_a_compilation_keeps_its_artists() {
        val mix = id("The Mix")
        albumedits.save(long(mix), dictOf("artist" to "DJ Pier"))
        assertEqual(artists(mix)[0], "Mira")
        val guests = id("With Guests")
        albumedits.save(long(guests), dictOf("artist" to "Various Artists"))
        assertEqual(artists(guests), listOf("Kite", "Kite feat. Mira"), "no track is by Various Artists")
    }

    @Test fun test_one_spelling_of_an_artist() {
        addAlbum("Other", "Third", "The Kite", 2012, listOf("Alone"))
        scanner.rebuildAlbums()
        albumedits.save(long(id("Third")), dictOf("artist" to "Kite"))
        assertEqual(database.listAlbums().filter { a -> "kite" in a.str("artist").lower() }.map { a -> a["artist"] }.toMutableSet(), mutableSetOf("Kite"))
    }

    @Test fun test_search_and_track_list() {
        val album = id("With Guests")
        albumedits.save(long(album), dictOf("title" to "Seaside", "artist" to "The Kites", "year" to 1970, "genre" to "Surf"))
        assertEqual(database.searchTracks("seaside").map { t -> t["title"] }, listOf("Solo", "Duo"))
        assertEqual(database.searchTracks("kites solo").map { t -> t["title"] }, listOf("Solo"))
        assertEqual(database.searchTracks("guests"), listOf<Any?>(), "the old title is gone")
        val first = database.listTracks("year").list<Any?>("tracks")[0]
        assertEqual(Triple(first["year"], first["genre"], first["album"]), Triple(1970, "Surf", "Seaside"))
        albumedits.save(long(album), dictOf("title" to null))
        assertEqual(len(database.searchTracks("guests")), 2)
    }

    /** Their own tracks first, as for a name in the files, before a guest's track with that name for a title. */
    @Test fun test_search_for_the_new_name_of_an_artist() {
        val album = id("With Guests")
        val c = database.conn()
        c.execute("UPDATE tracks SET title = 'Lune' WHERE title = 'Duo'")
        c.commit()
        albumedits.save(long(album), dictOf("artist" to "Lune"))
        assertEqual(database.searchTracks("lune").map { t -> t["title"] }, listOf("Solo", "Lune"))
    }

    /** Its search table read the tags: made again, with the same answers. */
    @Test fun test_a_library_from_an_earlier_version() {
        val tracks = database.query("SELECT * FROM tracks ORDER BY id")
        val albums = database.query("SELECT * FROM albums")
        var before = re.sub(""",[^\n]*\n\s*-- what the track shows instead.*?edit_genre\s+TEXT""", "", database.SCHEMA, flags = re.DOTALL)
        before = re.sub(""",\n\s*file_values[^\n]*""", "", before)
        assertNotRegex(before, "edit_|file_values")
        val old = sqlite3.connect(str(root / "old.db"))
        old.executescript(before)
        old.execute("CREATE VIRTUAL TABLE tracks_fts USING fts5(title, artist, album, album_artist, content='tracks', content_rowid='id')")
        for ((table, rows) in listOf(Pair("tracks", tracks), Pair("albums", albums))) {
            val names = rows[0].keys.filter { k -> !k.startsWith("edit_") && k != "file_values" }
            old.executemany("INSERT INTO $table (${", ".join(names)}) VALUES (${List(len(names)) { "?" }.joinToString(", ")})", rows.map { r -> names.map { n -> r[n] } })
        }
        old.commit()
        old.close()
        database.connect(root / "old.db", root / "user.db")
        assertEqual(len(database.searchTracks("guests")), 2)
        assertEqual(artists(id("With Guests")), listOf("Kite", "Kite feat. Mira"), "before the first scan too")
        albumedits.save(long(id("With Guests")), dictOf("artist" to "The Kites"))
        assertEqual(len(database.searchTracks("kites")), 2)
    }

    @Test fun test_stats_and_history() {
        val album = id("With Guests")
        listen("Solo")
        userdata.recordPlay(long(track("Solo")), "r")
        val stored = rows()
        albumedits.save(long(album), dictOf("title" to "Seaside", "artist" to "The Kites", "year" to 1970, "genre" to "Surf"))
        val h = history.page().list<Any?>("items")[0]
        assertEqual(Triple(h["artist"], h["album"], h["title"]), Triple("The Kites", "Seaside", "Solo"))
        val s = userdata.stats()
        assertEqual(listOf(s.list<Any?>("top_artists")[0]["artist"], s.list<Any?>("top_albums")[0]["album"], s.list<Any?>("top_tracks")[0]["album"], s.list<Any?>("recent")[0]["artist"]),
                         listOf("The Kites", "Seaside", "Seaside", "The Kites"))
        val detail = listenstats.listeningStats()
        assertEqual(Pair(detail.list<Any?>("genres")[0]["label"], detail.list<Any?>("decades")[0]["label"]), Pair("Surf", "1970s"))
        assertIn("The Kites", libstats.libraryStats()["artists"].map { a -> a["label"] })
        assertEqual(rows(), stored, "the listens are not written again")
        listen("Solo")
        albumedits.save(long(album), dictOf("title" to null, "artist" to null, "year" to null, "genre" to null))
        assertEqual(history.page()["items"].map { h -> Pair(h["artist"], h["album"]) }.toMutableSet(), mutableSetOf(Pair("Kite", "With Guests")), "undone in the history too")
        assertEqual(userdata.stats().list<Any?>("top_artists")[0]["artist"], "Kite")
    }

    @Test fun test_history_of_a_track_gone() {
        listen("Solo")
        database.conn().execute("DELETE FROM tracks WHERE title = 'Solo'")
        scanner.rebuildAlbums()
        assertEqual(history.page().list<Any?>("items")[0]["artist"], "Kite")
    }

    /** Two albums with one name stay two; in two folders they are listed as possible copies. */
    @Test fun test_the_same_name_twice() {
        val a = id("With Guests"); val b = id("Harbour, Volume 1")
        val n = len(database.listAlbums())
        albumedits.save(long(b), dictOf("title" to "With Guests", "artist" to "Kite"))
        assertEqual(len(database.listAlbums()), n)
        assertNotEqual(a, b)
        scanner.rebuildAlbums()
        assertEqual(database.listAlbums().filter { x -> x.str("title") == "With Guests" }.map { x -> x["id"] }.sorted(), listOf(a, b).sorted())
        assertIn("With Guests", duplicates.find()["groups"].filter { g -> g["level"] == "warning" }.map { g -> g["title"] })
    }
}


class SetTest : EditsCase() {
    /** Its correction waits under its own key, and names its disc. */
    @Test fun test_an_album_in_a_set() {
        val tide = id(TIDE)
        albumedits.save(long(tide), dictOf("title" to "Ebb and Flow", "artist" to "A. Reyes", "genre" to "Ambient"))
        group(Triple("ORBITS: First Light", "Ebb and Flow", "ORBITS: Remixes"))
        val album = albums()["Orbits"]
        assertIn(listOf(2, "Ebb and Flow"), album["disc_names"])
        assertEqual(album["artist"], "Ada Reyes")
        assertIn("A. Reyes", database.getAlbum(long(album["id"]))["tracks"].map { t -> t["artist"] })
        val sid = database.getAlbum(long(album["id"]))["set_id"]
        albumsets.ungroup(sid as String)
        assertEqual(shown(id("Ebb and Flow")), listOf("Ebb and Flow", "A. Reyes", 2020, "Ambient"))
    }

    @Test fun test_the_genres_of_a_set() {
        retag("Ada Reyes - Orbits (2020) [FLAC]/CD1", "genre" to "Ambient")
        val album = group()
        assertEqual(database.getAlbum(long(album))["genre"], "Ambient")
        val sid = database.getAlbum(long(album))["set_id"]
        val draft = albumsets.draft(longs(listOf(album)))
        assertEqual(draft["genre"], "Ambient")
        val discs = draft["discs"].map { d -> dictOf("ref" to d["ref"], "name" to d["name"]) }
        val body = dictOf("title" to "Orbits", "artist" to "Ada Reyes", "year" to 2020, "discs" to discs)
        albumsets.save(dictOf(*body.pairs, "genre" to "Ambient"), sid as String)
        assertEqual(database.query("SELECT * FROM u.album_edits"), listOf<Any?>(), "nothing changed")
        albumsets.save(dictOf(*body.pairs, "genre" to "Space, Ambient"), sid as String)
        scanner.rebuildAlbums()
        assertEqual(database.getAlbum(long(album))["genre"], "Space, Ambient")
        assertEqual(albumedits.details(long(album)).dict("fields")["genre"]["files"], "Ambient")
        assertRaises<albumedits.EditError> {
            albumedits.save(long(album), dictOf("title" to "No"))
        }
        assertRaises<albumsets.SetError> {
            albumsets.save(dictOf(*body.pairs, "genre" to "x".repeat(400)), sid as String)
        }
        albumsets.ungroup(sid as String)
        assertEqual(database.getAlbum(long(id("ORBITS: First Light")))["genre"], "Ambient")
        assertEqual(database.getAlbum(albumsets.restore(sid as String)!!)["genre"], "Space, Ambient")
    }
}


class MovesTest : EditsCase() {
    /** The parts have titles of their own; the artist, the year and the genres go to each. */
    @Test fun test_a_split_album() {
        val c = database.conn()
        val key = this.key(id(TIDE))
        albumedits.save(long(id(TIDE)), dictOf("title" to "Low Tide", "artist" to "A. Reyes"))
        albumedits.follow(c, mapOf(key as String to mutableSetOf("one", "two")), mutableSetOf("one", "two"))
        val rows = database.query("SELECT album_key, field FROM u.album_edits").map { r -> Pair(r["album_key"], r["field"]) }.toMutableSet()
        assertEqual(rows, mutableSetOf(Pair("one", "artist"), Pair("two", "artist")))
    }

    @Test fun test_a_stray_track_takes_nothing() {
        val key = this.key(id(TIDE))
        albumedits.save(long(id(TIDE)), dictOf("title" to "Low Tide"))
        albumedits.follow(database.conn(), mapOf(key as String to mutableSetOf("one")), mutableSetOf(key, "one"))
        assertEqual(database.query("SELECT album_key FROM u.album_edits").map { r -> r["album_key"] }, listOf(key))
    }
}


class InputTest : EditsCase() {
    @Test fun test_cleaned() {
        val album = id(TIDE)
        albumedits.save(long(album), dictOf("title" to "  Low \n\t Tide\u0000 ", "genre" to "folk,, Dub ;Folk ,", "year" to " 1999 "))
        assertEqual(shown(album), listOf("Low Tide", "Ada Reyes", 1999, "folk, Dub"))
        albumedits.save(long(album), dictOf("genre" to "", "year" to ""))
        assertEqual(shown(album).cut(2), Pair(0, ""))
    }

    @Test fun test_refused() {
        val album = id(TIDE)
        for (bad in listOf(dictOf(), dictOf("title" to " "), dictOf("artist" to ""), dictOf("title" to "x".repeat(301)), dictOf("title" to 3), dictOf("title" to mutableListOf("a")), dictOf("year" to "99"), dictOf("year" to "20x0"),
                    dictOf("year" to "0999"), dictOf("year" to "٢٠٢٠"), dictOf("genre" to 4), dictOf("title" to "Good", "year" to "no"))) {
            assertRaises<albumedits.EditError> {
                albumedits.save(long(album), bad as Dict)
            }
        }
        assertRaises<KeyError> {
            albumedits.save(99999, dictOf("title" to "x"))
        }
        assertEqual(shown(album), listOf(TIDE, "Ada Reyes", 2020, ""))
    }

    @Test fun test_what_the_files_say_is_no_correction() {
        albumedits.save(long(id(TIDE)), dictOf("title" to TIDE, "year" to 2020))
        assertEqual(database.query("SELECT * FROM u.album_edits"), listOf<Any?>())
    }
}


class OnlineTest : EditsCase() {
    var album: Any? = null
    override fun setUp() {
        super.setUp()
        config.METADATA_ONLINE = true
        album = id(TIDE)
        metadata._again.clear()
        addCleanup { metadata._again.clear() }
    }

    @Test fun test_offered() {
        val info = dictOf(
            "status" to "found",
            "mbid" to "m1",
            "title" to "Low Tide",
            "artist" to "Ada Reyes & Co",
            "first_release_date" to "2018-04",
            "genres" to mutableListOf("ambient", "drone", "dub", "x"),
        )
        metadata.store(key(album) as String, info)
        val d = albumedits.details(long(album))
        assertFalse(d["names_missing"])
        assertEqual(
            d["fields"].entries.associate { (f, v) -> f to v["online"] }.toMutableMap(), dictOf("title" to "Low Tide", "artist" to "Ada Reyes & Co", "year" to 2018, "genre" to "Ambient, Drone, Dub"),
        )
        metadata.store(key(album) as String, dictOf("status" to "not_found"))
        assertIsNone(albumedits.details(long(album)).dict("fields")["title"]["online"])
    }

    @Test fun test_names_of_an_album_found_before() {
        metadata.store(key(album) as String, dictOf("status" to "found", "mbid" to "m1", "lead" to "kept"))
        assertTrue(albumedits.details(long(album))["names_missing"])
        val rg = dictOf("title" to "Low Tide", "artist-credit" to mutableListOf(dictOf("name" to "Ada", "joinphrase" to " & "), dictOf("name" to "Kite")))
        var d: Dict? = null
        patch(metadata, "httpJson", returnValue = rg) {
            d = albumedits.details(long(album), names = true)
        }
        assertEqual(Pair(d!!.dict("fields")["artist"]["online"], d!!["names_missing"]), Pair("Ada & Kite", false))
        assertEqual(metadata.getInfo(key(album) as String)["lead"], "kept")
        patch(metadata, "httpJson", sideEffect = AssertionError()) {
            albumedits.details(long(album), names = true)  // remembered
        }
    }

    @Test fun test_offline() {
        metadata.store(key(album) as String, dictOf("status" to "found", "mbid" to "m1"))
        patch(metadata, "httpJson", sideEffect = OSError("down")) {
            assertIsNone(albumedits.details(long(album), names = true).dict("fields")["title"]["online"])
        }
    }

    @Test fun test_looked_up_again() {
        covers._store(key(album) as String, "", "none", auto = true)
        assertFalse(albumedits.save(long(album), dictOf("year" to 1999, "title" to "orbits low tide")), "the same words: the same search")
        assertTrue(albumedits.save(long(album), dictOf("title" to "Low Tide")))
        assertIn(album, covers.albumsWithoutCover().map { a -> a["id"] })
        var asked = listOf<Call>()
        patch(metadata, "fetchAlbumInfo", returnValue = dictOf("status" to "not_found")) { m ->
            metadata._lookAgainNow()
            metadata._lookAgainNow()
            asked = m.calls.toList()
        }
        assertEqual(asked.map { a -> a.args.cut(0, 2) }, listOf(Pair("Low Tide", "Ada Reyes")))
    }

    @Test fun test_a_chosen_cover_stays() {
        covers._store(key(album) as String, "b".repeat(16) as String, "apple")
        albumedits.save(long(album), dictOf("title" to "Something Else"))
        assertEqual(covers.chosen(key(album) as String)["digest"], "b".repeat(16))
    }
}


class ApiTest : EditsCase() {
    lateinit var httpd: http.server.ThreadingHTTPServer
    var port: Int = 0
    var album: Any? = null
    override fun setUp() {
        super.setUp()
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        port = httpd.serverAddress.second
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        album = id(TIDE)
    }

    fun call(path: Any?, body: Any? = null, ctype: Any? = "application/json"): Pair<Int, Any?> {
        val data = if ((body is ByteArray) || body == null) body else json.dumps(body).encode()
        val req = urllib.request.Request("http://127.0.0.1:${s(port)}${s(path)}", data = data, headers = dictOf("Content-Type" to ctype))
        try {
            var out: Pair<Int, Any?>? = null
            with_(urllib.request.urlopen(req)) { r ->
                out = Pair(r.status, json.loads(r.read()))
            }
            return out!!
        } catch (e: urllib.error.HTTPError) {
            var out: Pair<Int, Any?>? = null
            with_(e) {
                out = Pair(e.code, json.loads(e.read()))
            }
            return out!!
        }
    }

    @Test fun test_details() {
        var (status, d) = call("/api/albums/${s(album)}/details")
        assertEqual(Pair(status, d["fields"]["title"]), Pair(200, dictOf("value" to TIDE, "files" to TIDE, "online" to null, "edited" to false)))
        val (status_, a_) = call("/api/albums/${s(album)}/details", dictOf("title" to "<b>Low</b>", "year" to "2019")); status = status_; val a = a_
        assertEqual(listOf(status, a["title"], a["year"], a["looking_up"]), listOf(200, "<b>Low</b>", 2019, false))
        assertTrue(call("/api/albums/${s(album)}/details")[1]["fields"]["title"]["edited"])
        assertEqual(call("/api/albums/${s(album)}/details", dictOf("title" to null))[1]["title"], TIDE)
        assertEqual(call("/api/albums/${s(album)}/details", dictOf("title" to "")), Pair(400, dictOf("error" to "give the album a title")))
        assertEqual(call("/api/albums/99999/details")[0], 404)
        assertEqual(call("/api/albums/99999/details", dictOf("title" to "x"))[0], 404)
        assertEqual(call("/api/albums/${s(album)}/details", dictOf("title" to "x"), "text/plain")[0], 415)
    }

    @Test fun test_upload_refused() {
        val path = "/api/albums/${s(album)}/cover/upload"
        val playlist = b("#EXTM3U\u000a#EXTINF:1,\u000afile:///etc/hosts\u000a")
        for ((body, ctype) in listOf(Pair(b(""), "image/jpeg"), Pair(b("hello"), "image/png"), Pair(b("<svg/>"), "image/svg+xml"), Pair(playlist, "image/jpeg"), Pair(b("GIF89a"), "image/gif"))) {
            assertEqual(call(path, body, ctype)[0], 400, ctype)
        }
        assertEqual(call(path, b("\u00ff\u00d8\u00ff"), "text/plain")[0], 415, "a form of another site cannot send it")
        assertEqual(call("/api/albums/99999/cover/upload", b("\u00ff\u00d8\u00ff"), "image/jpeg")[0], 404)
        val conn = http.client.HTTPConnection("127.0.0.1", port)
        conn.putrequest("POST", path)
        conn.putheader("Content-Type", "image/jpeg")
        conn.putheader("Content-Length", str(covers.MAX_IMAGE_BYTES + 1))
        conn.endheaders()
        assertEqual(conn.getresponse().status, 413, "answered before it is read")
        conn.close()
        assertEqual(database.query("SELECT * FROM u.album_covers"), listOf<Any?>())
    }

    @Test fun test_upload() {
        skipIf(FFMPEG == null, "ffmpeg needed")
        var src: Path
        var a: Any? = null
        for ((ext, ctype) in listOf(Pair("jpg", "image/jpeg"), Pair("png", "image/png"))) {
            src = root / "photo.$ext"
            subprocess.run(
                listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=${if (ext == "jpg") "red" else "blue"}:s=64x48", "-frames:v", "1", str(src)), check = true,
            )
            val (status_, a_) = call("/api/albums/${s(album)}/cover/upload", src.readBytes(), ctype); val status = status_; a = a_
            assertEqual(Pair(status, a["cover_source"]), Pair(200, "upload"), ext)
            assertTrue(art.artPath("${s(a["art_hash"])}-300.jpg"))
        }
        assertEqual(config.ART_DIR.iterdir().filter { p -> !p.name.endsWith(".jpg") }.map { p -> p.name }, listOf<Any?>(), "the picture itself is not kept")
        scanner.refreshArt(listOf<libraries.Root>(), progress = false)
        assertEqual(database.getAlbum(long(album))["art_hash"], a["art_hash"], "a scan keeps it")
        patch(covers, "MAX_PIXELS", 1000) {
            src = root / "big.png"
            subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "color=green:s=64x48", "-frames:v", "1", str(src)), check = true)
            assertEqual(call("/api/albums/${s(album)}/cover/upload", src.readBytes(), "image/png")[0], 400)
        }
    }
}


class WriteFailsTest : EditsCase() {
    @Test fun test_a_change_that_cannot_be_written_in_full_leaves_the_album_as_it_was() {
        val album = id(TIDE); val real = original(albumedits, "put"); val written = mutableListOf<Any?>()

        fun put(c: sqlite3.Connection, key: String, field: String, value: Any?, filesValue: Any?) {
            if (written.isNotEmpty()) {
                throw sqlite3.OperationalError("disk is full")
            }
            written.add(real(c, key, field, value, filesValue))
        }

        val before = database.getAlbum(long(album))
        patch(albumedits, "put", ::put) { assertRaises<sqlite3.OperationalError> {
            albumedits.save(long(album), dictOf("title" to "Other", "genre" to "Polka"))
        } }
        assertEqual(database.query("SELECT * FROM u.album_edits"), listOf<Any?>())
        assertEqual(database.getAlbum(long(album))["title"], before["title"])
    }
}
