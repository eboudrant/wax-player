/** Sets: albums the owner groups into one multi-disc album, taken apart without losing anything, across rescans. */
package test_albumsets

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

// folder, album title, artist, year, songs
val BOX = "Ada Reyes - Orbits (2020) [FLAC]"
val LIBRARY = mutableListOf(
    listOf("$BOX/CD1", "ORBITS: First Light", "Ada Reyes", 2020, listOf("Dawn", "Glass")),
    listOf("$BOX/CD2", "ORBITS: Low Tide", "Ada Reyes", 2020, listOf("Ebb", "Salt", "Moon")),
    listOf("$BOX/CD3", "ORBITS: Remixes", "Ada Reyes", 2020, listOf("Dawn (Night Mix)", "Ebb (Dub)")),
    listOf("Singles/Kite - Paper/Part 1", "Paper Part 1", "Kite", 1996, listOf("Fold", "Cut")),
    listOf("Singles/Kite - Paper/Part 2", "Paper Part 2", "Kite", 1996, listOf("Glue", "Tape")),
    listOf("Mira/Harbour, Volume 1", "Harbour, Volume 1", "Mira", 2001, listOf("Pier", "Rope")),
    listOf("Mira/Harbour, Volume 2", "Harbour, Volume 2", "Mira", 2003, listOf("Crane", "Gull")),
    listOf("Mira/Harbour, Volume 2 (copy)", "Harbour, Volume 2", "Mira", 2003, listOf("Crane", "Gull")),
    listOf("Copies/CD1", "One name", "Nobody", 2000, listOf("Same", "Song")),
    listOf("Copies/CD2", "Another name", "Nobody", 2000, listOf("Same", "Song")),
)


fun addAlbum(a: Any?) = addAlbum(a[0], a[1], a[2], a[3], a[4])

fun addAlbum(folder: Any?, title: Any?, artist: Any?, year: Any?, songs: Any?) {
    val c = database.conn()
    for ((i, song) in items(songs).withIndex()) {
        val n = i + 1
        c.execute(
            "INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_artist, track_no, year, duration, codec, sample_rate, bits)" +
            " VALUES (?, ?, 1, 1000, ?, ?, ?, ?, ?, ?, 200, 'flac', 44100, 16)",
            "${s(folder)}/${f(n, "02d")}.flac", folder, song, artist, title, artist, n, year,
        )
    }
    c.commit()
}


open class SetsCase : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var root: Path
    lateinit var saved: Pair<Path, Path>
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        root = Path(tmp.name)
        saved = Pair(renderers.SETTINGS_FILE, config.ART_DIR)
        renderers.SETTINGS_FILE = root / "settings.json"; config.ART_DIR = root / "art"
        config.ART_DIR.mkdir()
        database.connect(root / "library.db", root / "user.db")
        albumsets.forget()
        for (a in LIBRARY) {
            addAlbum(a)
        }
        scanner.rebuildAlbums()
    }

    override fun tearDown() {
        val (SETTINGS_FILE_, ART_DIR_) = saved; renderers.SETTINGS_FILE = SETTINGS_FILE_; config.ART_DIR = ART_DIR_
        tmp.cleanup()
    }

    open fun albums(): Any? {
        return database.listAlbums().associate { a -> a["title"] to a }.toMutableMap()
    }

    fun id(title: Any?): Long {
        return long(albums()[title]["id"])
    }

    fun track(song: Any?): Long {
        return long(database.query("SELECT id FROM tracks WHERE title = ?", song)[0]["id"])
    }

    open fun group(titles: Any? = Triple("ORBITS: First Light", "ORBITS: Low Tide", "ORBITS: Remixes"), vararg fields: Pair<String, Any?>): Long {
        val discs = titles.map { t -> dictOf("id" to id(t), "name" to (t as String).replace("ORBITS: ", "")) }
        return albumsets.save(dictOf("title" to "Orbits", "artist" to "Ada Reyes", "year" to 2020, "discs" to discs, *fields))!!
    }

    /** Everything the owner's data says about albums, whatever the order. */
    fun userRows(): MutableMap<String, Any?> {
        val tables = listOf("album_tags", "likes", "album_covers", "album_info", "album_discogs", "album_loudness", "plays", "listens")
        return tables.associate { t -> t to database.conn().execute("SELECT * FROM u.$t").map { r -> r.toList() }.map { repr(it) }.sorted() as Any? }.toMutableMap()
    }
}


class GroupingTest : SetsCase() {
    @Test fun test_one_album_with_discs() {
        val before = len(albums())
        val album = database.getAlbum(long(group()))
        assertEqual(len(albums()), before - 2)
        assertEqual(listOf(album["title"], album["artist"], album["year"], album["track_count"]), listOf("Orbits", "Ada Reyes", 2020, 7))
        assertEqual(album["tracks"].map { t -> Triple(t["disc_no"], t["disc_title"], t["title"]) }.cut(0, 3),
                         listOf(Triple(1, "First Light", "Dawn"), Triple(1, "First Light", "Glass"), Triple(2, "Low Tide", "Ebb")))
        assertTrue(album["set"])
        assertEqual(album["folder"], BOX, "the folder that holds the discs and nothing else")
        assertNotIn("paths", album)
        val listed = albums()["Orbits"]
        assertEqual(Pair(listed["discs"], listed["disc_names"]), Pair(3, listOf(listOf(1, "First Light"), listOf(2, "Low Tide"), listOf(3, "Remixes"))))
        assertNotIn("key", listed)
    }

    @Test fun test_the_order_is_the_owners() {
        val album = database.getAlbum(long(group(Pair("ORBITS: Remixes", "ORBITS: First Light"))))
        assertEqual(album["tracks"].map { t -> t["title"] }, listOf("Dawn (Night Mix)", "Ebb (Dub)", "Dawn", "Glass"))
        assertIn("ORBITS: Low Tide", albums())
    }

    @Test fun test_albums_of_several_folders() {
        val album = database.getAlbum(long(group(Pair("ORBITS: First Light", "Harbour, Volume 1"))))
        assertEqual(album["folder"], BOX)
        assertEqual(len(album["paths"]), 2, "the page shows both folders")
    }

    @Test fun test_an_album_of_two_discs_takes_two_numbers() {
        addAlbum("Long/CD1", "Long", "Ada Reyes", 2021, listOf("L1"))
        addAlbum("Long/CD2", "Long", "Ada Reyes", 2021, listOf("L2"))
        scanner.rebuildAlbums()
        val album = database.getAlbum(long(group(Triple("ORBITS: First Light", "Long", "ORBITS: Remixes"))))
        assertEqual(album["tracks"].map { t -> t["disc_no"] }, listOf(1, 1, 2, 3, 4, 4))
    }

    /** The queue holds track ids: what plays is not touched. */
    @Test fun test_track_ids_stay() {
        val ids = database.query("SELECT id, path FROM tracks").associate { r -> r["path"] to r["id"] }.toMutableMap()
        group()
        assertEqual(ids, database.query("SELECT id, path FROM tracks").associate { r -> r["path"] to r["id"] }.toMutableMap())
    }

    @Test fun test_refused() {
        val one = dictOf("id" to id("ORBITS: First Light"))
        val ok = dictOf("title" to "X", "artist" to "Y", "discs" to mutableListOf(one, dictOf("id" to id("Paper Part 1"))))
        for (body in listOf(dictOf(*ok.pairs, "title" to " "), dictOf(*ok.pairs, "discs" to mutableListOf(one)), dictOf(*ok.pairs, "discs" to mutableListOf(one, one)), dictOf(*ok.pairs, "discs" to mutableListOf(one, dictOf("id" to 9999))),
                     dictOf(*ok.pairs, "discs" to "no"), dictOf(*ok.pairs, "discs" to mutableListOf(one, 3)), dictOf(*ok.pairs, "year" to "soon"), dictOf(*ok.pairs, "year" to 20))) {
            assertRaises<albumsets.SetError> {
                albumsets.save(body)
            }
        }
        val made = albumsets.save(ok)!!
        assertRaises<albumsets.SetError> {
            albumsets.save(dictOf(*ok.pairs, "discs" to mutableListOf(dictOf("id" to made), dictOf("id" to id("Paper Part 2")))))  // a set in a set
        }
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.album_sets")[0]["n"], 1)
    }
}


/** Grouping, then ungrouping: the owner's data is what it was. */
class NothingLostTest : SetsCase() {
    var keys: Any? = null

    override fun setUp() {
        super.setUp()
        val light = id("ORBITS: First Light"); val tide = id("ORBITS: Low Tide")
        userdata.setAlbumTags(long(light), listOf("late night"))
        userdata.setAlbumTags(long(tide), listOf("sea", "late night"))
        userdata.setLike("track", long(track("Dawn")), true)
        userdata.recordPlay(long(track("Dawn")), "r")
        userdata.recordPlay(long(track("Ebb")), "r")
        val listen = history.openListen(long(track("Salt")), 0.0, "r")!!
        history.updateListen(listen, 60.0, 60.0, false, "stopped")
        keys = database.conn().execute("SELECT title, key FROM albums").associate { r -> r[0] to r[1] }.toMutableMap()
        val c = database.conn()
        for ((title, lufs) in listOf(Pair("ORBITS: First Light", -14.5), Pair("ORBITS: Low Tide", -7.5))) {
            val key = keys[title]
            c.execute("INSERT INTO u.album_loudness VALUES (?, ?, 'r128', ?, 0)", key, lufs, if ("First" in title) 2 else 3)
            c.execute("INSERT INTO u.album_info VALUES (?, 'found', ?, 1, '')", key, json.dumps(dictOf("mbid" to title)))
            c.execute("INSERT INTO u.album_discogs (album_key, kind, discogs_id, checked_at) VALUES (?, 'master', 7, 1)", key)
        }
        c.execute("INSERT INTO u.album_covers (album_key, digest, source, chosen_at) VALUES (?, 'aaa', 'apple', 1)", keys["ORBITS: Low Tide"])
        c.execute("UPDATE albums SET art_hash = 'aaa' WHERE title = 'ORBITS: Low Tide'")
        c.execute("UPDATE albums SET art_hash = 'bbb', art_src = 'x.jpg', art_src_mtime = 5 WHERE title = 'ORBITS: First Light'")
        c.commit()
    }

    fun sid(): String {
        return database.query("SELECT id FROM u.album_sets")[0]["id"] as String
    }

    @Test fun test_there_and_back() {
        val data = userRows(); val albums = this.albums()
        group()
        albumsets.ungroup(sid() as String)
        val after = userRows()
        val setKey = albumsets.setKey(sid() as String)
        for (t in listOf("album_tags", "likes")) {  // the set's own rows are kept for Undo
            after[t] = after[t].filter { r -> repr(setKey).cut(1, -1) !in r }
        }
        assertEqual(after, data)
        val back = this.albums()
        assertEqual(back, albums, "the same albums, with their ids and covers")
    }

    @Test fun test_the_set_shows_what_its_discs_have() {
        userdata.setLike("album", long(id("ORBITS: Low Tide")), true)
        val album = database.getAlbum(long(group()))
        assertEqual(listOf(album["tags"], album["liked"], album["plays"], album["listened"]), listOf(listOf("late night", "sea"), true, 2, 60))
        assertTrue(items(album["tracks"]).first { t -> t["title"] == "Dawn" }["liked"])
        assertEqual(history.resumePoint(long(track("Salt"))), 60)
        assertEqual(dictOf(*(userdata.stats().list<Any?>("top_albums")[0] as Dict).pairs, "art_hash" to ""),
                         dictOf("album" to "Orbits", "plays" to 2, "id" to album["id"], "artist" to "Ada Reyes", "art_hash" to ""))
        assertEqual(userdata.stats().dict("totals")["albums"], 1)
    }

    @Test fun test_what_is_added_to_the_set_goes_to_its_discs() {
        val albumId = group()
        userdata.setAlbumTags(long(albumId), listOf("late night", "sea", "box"))
        userdata.setLike("album", long(albumId), true)
        userdata.recordPlay(long(track("Dawn (Night Mix)")), "r")  // played as a part of the set
        albumsets.ungroup(sid() as String)
        val back = albums()
        assertEqual(back["ORBITS: First Light"]["tags"], listOf("box", "late night"), "not the tag of another disc")
        assertEqual(back["ORBITS: Remixes"]["tags"], listOf("box"))
        assertTrue(back["ORBITS: Remixes"]["liked"])
        assertEqual(back["ORBITS: Remixes"]["plays"], 1, "the play went to the disc it was on")
    }

    @Test fun test_undo() {
        val albumId = group(fields = arrayOf("cover" to albumsets._ref(keys["ORBITS: Low Tide"] as String)))
        userdata.setAlbumTags(long(albumId), listOf("box"))
        val shown = database.getAlbum(long(albumId))
        albumsets.ungroup(sid() as String)
        val again = database.getAlbum(albumsets.restore(sid() as String)!!)
        for (k in listOf("title", "artist", "year", "tags", "art_hash", "track_count", "plays")) {
            assertEqual(again[k], shown[k], k)
        }
        assertEqual(again["art_hash"], "aaa")
        assertRaises<albumsets.SetError> {
            albumsets.restore(sid() as String)  // it is in use
        }
    }

    @Test fun test_undo_refused_when_a_disc_is_in_another_set() {
        group()
        val sid = this.sid()
        albumsets.ungroup(sid as String)
        group(Pair("ORBITS: First Light", "Paper Part 1"))
        assertRaises<albumsets.SetError> {
            albumsets.restore(sid as String)
        }
    }

    @Test fun test_covers() {
        val n = scanner.coversCount()
        val album = database.getAlbum(long(group()))
        assertGreater(scanner.coversCount(), n, "told once the set has its cover")
        assertEqual(album["art_hash"], "bbb", "the first disc that has one")
        assertEqual(album["disc_art"], mutableMapOf(1 to "bbb", 3 - 1 to "aaa", 3 to ""))
        for (size in config.ART_SIZES) {
            (config.ART_DIR / "ccc-${s(size)}.jpg").writeBytes(b("x"))
        }
        covers._store(albumsets.setKey(sid() as String), "ccc", "files")  // the owner picks another one on the set's page
        scanner.setCovers()
        assertEqual(albums()["Orbits"]["art_hash"], "ccc")
        covers.reset(long(album["id"]))
        assertEqual(albums()["Orbits"]["art_hash"], "bbb")
        assertEqual(covers._fromFiles(covers._album(long(album["id"]))).map { c -> c["digest"] }, listOf("bbb", "aaa"))
    }

    @Test fun test_loudness_stays_per_disc() {
        val dawn = track("Dawn"); val ebb = track("Ebb")
        val before = Pair(database.levelKey(long(dawn)), database.levelKey(long(ebb)))
        group()
        assertEqual(Pair(database.levelKey(long(dawn)), database.levelKey(long(ebb))), before, "what plays is the same to the levelling: no volume change")
        assertEqual(loudness.albumGain(before.first), Pair(0.5, "ready"))
        assertEqual(loudness.albumGain(before.second), Pair(-6.5, "ready"))
        assertNotIn(albumsets.setKey(sid() as String), loudness._todo())
        assertIn(keys["ORBITS: Remixes"], loudness._todo())
    }

    @Test fun test_statistics() {
        group()
        for (song in listOf("Dawn", "Glass")) {
            history.updateListen(history.openListen(long(track(song)), 0.0, "r")!!, 200.0, 200.0, true, "finished")
        }
        addAlbum("Third", "Third", "Z", 2000, listOf("a", "b", "c"))
        scanner.rebuildAlbums()
        for (song in listOf("Ebb", "Salt", "Moon")) {
            history.updateListen(history.openListen(long(track(song)), 0.0, "r")!!, 200.0, 200.0, true, "finished")
        }
        val s = listenstats.listeningStats()
        assertEqual(s["full_albums"], 1, "a whole disc is an album played start to finish")
        assertEqual(s.dict("library")["albums"], 1)
        assertEqual(s.dict("library")["albums_total"], len(database.listAlbums()))
        assertEqual(libstats.libraryStats().dict("yours")["never_played"], len(database.listAlbums()) - 1)
        assertEqual(history.page().list<Any?>("items")[0]["album"], "ORBITS: Low Tide", "the history keeps the disc's own title")
    }
}


/** Every disc folder has an image of its own: the album's cover is the first disc's, at every start. */
class DiscImageTest : SetsCase() {
    @Test fun test_the_first_disc_wins() {
        val music = root / "music"
        val names = mutableListOf("Zinc", "Amber", "Coal", "Opal", "Jade", "Quartz")  // in disc order, not in the alphabet's
        val c = database.conn()
        for ((i, name) in names.withIndex()) {
            val n = i + 1
            addAlbum("Stones/$name", "Stones", "Ada Reyes", 2021, listOf("$name song"))
            c.execute("UPDATE tracks SET disc_no = ? WHERE folder = ?", n, "Stones/$name")
            (music / "Stones" / name).mkdir(parents = true)
            (music / "Stones" / name / "cover.jpg").writeBytes(b("x"))
        }
        c.commit()
        scanner.rebuildAlbums()
        val album = database.query("SELECT id, folder FROM albums WHERE title = 'Stones'")[0]
        assertEqual(len(database.getAlbum(long(album["id"]))["tracks"]), 6)
        val libs = libraries.single(music)
        assertEqual(scanner._artSource(libs, album), music / "Stones" / "Zinc" / "cover.jpg")
        (music / "Stones" / "Zinc" / "cover.jpg").unlink()
        assertEqual(scanner._artSource(libs, album), music / "Stones" / "Amber" / "cover.jpg", "the next disc with one")
    }
}


class EditTest : SetsCase() {
    @Test fun test_rename_reorder_take_out_add() {
        val albumId = group()
        userdata.setAlbumTags(long(albumId), listOf("box"))
        val d = albumsets.draft(longs(listOf(albumId)))
        assertEqual(d["discs"].map { x -> x["name"] }, listOf("First Light", "Low Tide", "Remixes"))
        assertTrue(d["discs"].all { x -> x["id"] == null })
        val (one, two, three) = d["discs"]
        val changed = albumsets.save(dictOf("title" to "Orbits II", "artist" to "Ada Reyes", "year" to 0, "discs" to mutableListOf(dictOf("ref" to three["ref"], "name" to "Mixes"), one,
                                  dictOf("id" to id("Paper Part 1"), "name" to "Paper"))), d["set"] as String)
        assertEqual(changed, albumId, "the same album: its page and links stay")
        val album = database.getAlbum(changed!!)
        assertEqual(albums()["Orbits II"]["disc_names"].map { (_, n) -> n }, listOf("Mixes", "First Light", "Paper"))
        assertEqual(album["tags"], listOf("box"))
        assertEqual(albums()["ORBITS: Low Tide"]["tags"], listOf("box"), "out of the set with the tag given to it")
        assertEqual(two["title"], "ORBITS: Low Tide")
    }

    @Test fun test_a_set_that_is_gone() {
        for (call in listOf<() -> Any?>({ albumsets.ungroup("0".repeat(32) as String) }, { albumsets.restore("0".repeat(32) as String) }, { if (truthy(group())) albumsets.save(dictOf("title" to "X", "discs" to mutableListOf(dictOf("id" to id("Paper Part 1")), dictOf("id" to id("Paper Part 2")))), "0".repeat(32) as String) else group() })) {
            val e = assertRaises<albumsets.SetError> {
                call()
            }
            assertEqual(e.status, 404)
        }
    }
}


/** A set made one disc: its tracks in an order of the owner's, over everything the albums inside keep. */
class OneDiscTest : SetsCase() {
    val PAPER = arrayOf<Any?>("Paper Part 1", "Paper Part 2")

    fun ids(vararg titles: Any?): List<Long> {
        return titles.flatMap { t -> database.query("SELECT id FROM albums WHERE title = ? ORDER BY id LIMIT 1", t).map { r -> long(r["id"]) } }
    }

    fun body(d: Any?, vararg more: Pair<String, Any?>): Dict {
        return dictOf(*listOf("title", "artist", "year", "discs", "cover").map { k -> k to d[k] }.toTypedArray(), *more)
    }

    /** These albums as one disc, the tracks in the order of their names in `order`. (the album's id, the set's) */
    fun make(vararg titles: Any?, order: Any? = null): Pair<Long, String> {
        val d = albumsets.draft(ids(*titles))
        val tracks = if (order == null) d["tracks"] else order.map { name -> items(d["tracks"]).first { t -> t["title"] == name } }
        val album = albumsets.save(body(d, "title" to "Paper", "merged" to true, "tracks" to tracks.map { t -> dictOf("id" to t["id"]) }))!!
        return Pair(album, database.getAlbum(album)["set_id"] as String)
    }

    fun shown(album: Any?): List<Triple<Any?, Any?, Any?>> {
        return database.getAlbum(long(album))["tracks"].map { t -> Triple(t["disc_no"], t["track_no"], t["title"]) }
    }

    fun userRows(sid: Any?): List<List<Any?>> {
        return database.query("SELECT track_path, position FROM u.album_set_tracks WHERE set_id = ? ORDER BY position", sid).map { r -> r.values.toList() }
    }

    @Test fun test_the_order_it_begins_with() {
        var d = albumsets.draft(longs(ids(*PAPER)))
        assertEqual(Pair(d["merged"], d["order_from"]), Pair(false, "albums"))  // 01 and 02 are there twice, in the names and the tags
        assertEqual(d["tracks"].map { t -> listOf(t["number"], t["title"], t["file"], t["file_number"], t["tag_number"]) },
                         listOf(listOf(1, "Fold", "01.flac", 1, 1), listOf(2, "Cut", "02.flac", 2, 2), listOf(3, "Glue", "01.flac", 1, 1), listOf(4, "Tape", "02.flac", 2, 2)))
        assertEqual(d["tracks"].map { t -> t["disc"] }.toMutableSet(), d["discs"].map { x -> x["ref"] }.toMutableSet())
        val c = database.conn()
        c.execute("UPDATE tracks SET home_disc = 3 - substr(folder, -1) WHERE folder LIKE 'Singles/%'")
        d = albumsets.draft(longs(ids(*PAPER)))
        assertEqual(Pair(d["order_from"], d["tracks"].map { t -> t["title"] }), Pair("tags", listOf("Glue", "Tape", "Fold", "Cut")))
        for ((i, title) in listOf("Tape", "Fold", "Glue", "Cut").withIndex()) {
            val n = i + 1
            c.execute("UPDATE tracks SET path = folder || ? WHERE title = ?", "/${f(n, "02d")} $title.flac", title)
        }
        d = albumsets.draft(longs(ids(*PAPER)))
        assertEqual(Pair(d["order_from"], d["tracks"].map { t -> t["title"] }), Pair("files", listOf("Tape", "Fold", "Glue", "Cut")))
        c.execute("UPDATE tracks SET path = folder || '/1999 Cut.flac' WHERE title = 'Cut'")  // a year is no number
        assertEqual(albumsets.draft(longs(ids(*PAPER)))["order_from"], "tags")
    }

    @Test fun test_one_list_and_back() {
        val singles = (1 until 12).map { n -> "Song $n" }
        for ((n, title) in singles.withIndex()) {
            addAlbum("One folder", title, "Artist $n", 2000 + n, listOf(title))
            database.conn().execute("UPDATE tracks SET path = ? WHERE title = ?", "One folder/${f(11 - n, "02d")} $title.flac", title)
        }
        scanner.rebuildAlbums()
        val before = database.query("SELECT id, key, title FROM albums").associate { r -> r["title"] to Pair(r["id"], r["key"]) }.toMutableMap()
        val (album, sid) = make(*singles.toTypedArray())
        val a = database.getAlbum(long(album))
        assertEqual(listOf(a["merged"], a["discs"], a["track_count"], a["disc_art"], a["missing_discs"]), listOf(true, 1, 11, dictOf(), listOf<Any?>()))
        assertEqual(shown(album), (1 until 12).map { n -> Triple(0, n, "Song ${12 - n}") })
        assertEqual(a["tracks"].map { t -> t["disc_title"] }.toMutableSet(), mutableSetOf("Paper"))
        assertNotIn("disc_names", database.listAlbums().first { x -> eq(x["id"], album) })
        database.rebuildSearchIndex()
        assertEqual(database.searchTracks("Song 11").map { t -> t["track_no"] }, listOf(1))
        assertEqual(database.query("SELECT track_no FROM tracks WHERE folder = 'One folder'").map { r -> r["track_no"] }.toMutableSet(), mutableSetOf(1))  // the tags' own
        albumsets.ungroup(sid as String)
        assertEqual(database.query("SELECT id, key, title FROM albums").associate { r -> r["title"] to Pair(r["id"], r["key"]) }.toMutableMap(), before)
        assertEqual(database.query("SELECT 1 FROM tracks WHERE set_no IS NOT NULL"), listOf<Any?>())
        val back = albumsets.restore(sid as String)!!
        assertEqual(shown(back), (1 until 12).map { n -> Triple(0, n, "Song ${12 - n}") })
    }

    @Test fun test_by_hand_and_as_discs_again() {
        val (album, sid) = make(*PAPER, order = listOf("Tape", "Fold", "Glue", "Cut"))
        assertEqual(shown(album), listOf(Triple(0, 1, "Tape"), Triple(0, 2, "Fold"), Triple(0, 3, "Glue"), Triple(0, 4, "Cut")))
        var d = albumsets.draft(longs(listOf(album)))
        assertEqual(listOf(d["set"], d["merged"], d["order_from"], d["tracks"].map { t -> t["title"] }), listOf(sid, true, "hand", listOf("Tape", "Fold", "Glue", "Cut")))
        val names = d["discs"].map { x -> x["name"] }
        albumsets.save(body(d, "merged" to false) as Dict, sid as String)
        assertEqual(shown(album), listOf(Triple(1, 1, "Fold"), Triple(1, 2, "Cut"), Triple(2, 1, "Glue"), Triple(2, 2, "Tape")))
        assertEqual(userRows(sid), listOf<Any?>())
        d = albumsets.draft(longs(listOf(album)))
        assertEqual(Triple(d["discs"].map { x -> x["name"] }, d["merged"], database.getAlbum(long(album))["merged"]), Triple(names, false, false))
    }

    @Test fun test_a_client_that_does_not_know_it() {
        val (album, sid) = make(*PAPER, order = listOf("Tape", "Fold", "Glue", "Cut"))
        val d = albumsets.draft(longs(listOf(album)))
        albumsets.save(body(d, "title" to "Papers") as Dict, sid as String)
        assertEqual(shown(album).map { (_, _, t) -> t }, listOf("Tape", "Fold", "Glue", "Cut"))
        val more = albumsets.draft(longs((listOf(album) + ids("Harbour, Volume 1"))))
        assertEqual(more["tracks"].map { t -> t["title"] }, listOf("Tape", "Fold", "Glue", "Cut", "Pier", "Rope"))
        albumsets.save(body(more) as Dict, sid as String)
        assertEqual(shown(album).cut(3), listOf(Triple(0, 4, "Cut"), Triple(0, 5, "Pier"), Triple(0, 6, "Rope")))
        albumsets.save(body(d, "discs" to more["discs"].filter { x -> x["title"] != "Paper Part 1" }) as Dict, sid as String)
        assertEqual(shown(album), listOf(Triple(0, 1, "Tape"), Triple(0, 2, "Glue"), Triple(0, 3, "Pier"), Triple(0, 4, "Rope")))  // no gaps
    }

    @Test fun test_one_album_of_several_discs() {
        for (n in listOf(1, 2)) {
            addAlbum("Long/CD$n", "Long", "Kite", 2001, listOf("A$n", "B$n"))
        }
        database.conn().execute("UPDATE tracks SET disc_no = substr(folder, -1) WHERE folder LIKE 'Long/%'")
        scanner.rebuildAlbums()
        val long = ids("Long")
        assertEqual(database.getAlbum(long(long[0]))["discs"], 2)
        var d = albumsets.draft(longs(long), alone = true)
        assertEqual(listOf(len(d["discs"]), d["more"], d["order_from"], d["tracks"].map { t -> t["tag_disc"] }), listOf(1, listOf<Any?>(), "tags", listOf(1, 1, 2, 2)))
        assertRaises<albumsets.SetError> {
            albumsets.save(body(d) as Dict)
        }
        val album = albumsets.save(body(d, "merged" to true) as Dict)!!
        assertEqual(shown(album), listOf(Triple(0, 1, "A1"), Triple(0, 2, "B1"), Triple(0, 3, "A2"), Triple(0, 4, "B2")))
        d = albumsets.draft(listOf(album))
        assertEqual(d["discs"][0]["disc_count"], 2)  // "Back to 2 discs"
        assertRaises<albumsets.SetError> {
            albumsets.save(body(d, "merged" to false) as Dict, d["set"] as String)
        }
        assertEqual(albumsets.ungroup(d["set"] as String), long)
        assertEqual(database.getAlbum(long(long[0]))["discs"], 2)
    }

    @Test fun test_the_orders_every_client_makes() {
        val cases = json.loads((Path(__test__).parent.parent / "shared/cases/one-disc.json").readText(encoding = "utf-8"))["orders"]
        for (case in cases) {
            if (truthy((case as Map<*, *>)["client"])) {
                continue  // what is away is no track for the server here
            }
            val tracks = 
                case["tracks"].map { (name, album, file, _, disc, number) -> dictOf("title" to name, "key" to album, "path" to "${s(album)}/${s(file)}", "file_number" to albumsets.fileNumber(file as String), "disc_no" to disc, "track_no" to number) }
            assertEqual(tracks.map { t -> t["file_number"] }, case["tracks"].map { t -> t[3] }, case["name"])
            val orders = albumsets.orders(albumsets.asChosen(tracks, case["albums"] as List<String>))
            assertEqual(orders.map { (k, o) -> Pair(k, o.map { t -> t["title"] }) }, case["out"].entries.toMutableList(), case["name"])
        }
    }

    /** Discs ripped one at a time: the tag has no disc, or always 1. */
    @Test fun test_the_disc_a_folder_says_is_the_disc() {
        for (n in listOf(1, 2)) {
            addAlbum("Long/CD$n", "Long", "Kite", 2001, listOf("A$n", "B$n"))
        }
        var d: Any? = null
        for (tag in listOf(0, 1)) {
            database.conn().execute("UPDATE tracks SET disc_no = ? WHERE folder LIKE 'Long/%'", tag)
            scanner.rebuildAlbums()
            d = albumsets.draft(longs(ids("Long")), alone = true)
            assertEqual(Pair(d["order_from"], d["tracks"].map { t -> Pair(t["tag_disc"], t["title"]) }), Pair("tags", listOf(Pair(1, "A1"), Pair(1, "B1"), Pair(2, "A2"), Pair(2, "B2"))))
        }
        val album = albumsets.save(body(d, "merged" to true) as Dict)!!
        val again = albumsets.draft(listOf(album))
        assertEqual(Pair(again["order_from"], again["tracks"].map { t -> t["title"] }), Pair("tags", listOf("A1", "B1", "A2", "B2")))
    }

    @Test fun test_the_names_of_the_discs_are_gone() {
        val (album, sid) = make(*PAPER)
        val kept = items(database.catalog()["albums"]).first { a -> a["id"] == album }
        assertEqual(kept["tracks"].filter { t -> "disc_title" in t || "disc_no" in t }, listOf<Any?>())
        // a box set found online names its discs too
        val c = database.conn()
        c.execute("UPDATE tracks SET disc_name = 'First' WHERE title = 'Fold'")
        albumsets.save(body(albumsets.draft(longs(listOf(album)))) as Dict, sid as String)
        assertEqual(database.getTracks(longs(kept["tracks"].map { t -> t["id"] })).values.map { t -> t["disc_name"] }.toMutableSet(), mutableSetOf(""))
    }

    @Test fun test_a_cover_that_changes_inside_is_looked_at() {
        make(*PAPER)
        val looked = mutableListOf<Any?>()
        patch(scanner, "_artSource", sideEffect = { libs: Any?, a: Any? -> looked.add(a["key"]); null }) {
            scanner.refreshArt(listOf<libraries.Root>(), folders = mutableSetOf(database.query("SELECT folder FROM tracks WHERE title = 'Fold'")[0]["folder"] as String))
        }
        assertIn(database.query("SELECT home_key FROM tracks WHERE title = 'Fold'")[0]["home_key"], looked)
    }

    @Test fun test_an_album_away_that_is_taken_out_takes_its_tracks_along() {
        val c = database.conn()
        addAlbum("Pier", "Pier", "Kite", 2001, listOf("Rope", "Mast"))
        scanner.rebuildAlbums()
        val (album, sid) = make("Pier", *PAPER)
        c.execute("DELETE FROM tracks WHERE folder = 'Pier'")
        scanner.rebuildAlbums()
        val d = albumsets.draft(longs(listOf(album)))
        assertEqual(d["tracks"].map { t -> t["missing"] }, listOf(true, true, false, false, false, false))
        val kept = body(d)
        kept.pop("cover")
        albumsets.save(kept as Dict, sid as String)  // a client that says nothing of the tracks: they wait
        assertEqual(len(userRows(sid)), 6)
        albumsets.save(dictOf(*kept.pairs, "discs" to d["discs"].filter { x -> !truthy(x["missing"]) }), sid as String)
        assertEqual(userRows(sid).map { (_, p) -> p }, listOf(1, 2, 3, 4))
        assertFalse(albumsets.draft(longs(listOf(album)))["tracks"].any { t -> truthy(t["missing"]) })
    }

    @Test fun test_alone_leaves_the_likely_set_out() {
        assertEqual(len(albumsets.draft(longs(ids(PAPER[0])))["discs"]), 2)
        assertEqual(len(albumsets.draft(longs(ids(PAPER[0])), alone = true)["discs"]), 1)
    }

    @Test fun test_refused() {
        val d = albumsets.draft(longs(ids(*PAPER)))
        val first = dictOf("id" to d.list<Any?>("tracks")[0]["id"])
        for ((tracks, status) in listOf(Pair(listOf(first, first), 400), Pair(listOf(dictOf("id" to 99999)), 409), Pair(listOf("x"), 409), Pair(listOf(dictOf("ref" to "0".repeat(16))), 409))) {
            val e = assertRaises<albumsets.SetError> {
                albumsets.save(body(d, "merged" to true, "tracks" to tracks) as Dict)
            }
            assertEqual(e.status, status)
        }
        assertEqual(database.query("SELECT 1 FROM u.album_sets UNION ALL SELECT 1 FROM u.album_set_tracks"), listOf<Any?>())
        val album = albumsets.save(body(d, "merged" to true, "tracks" to listOf(dictOf("id" to d.list<Any?>("tracks")[3]["id"]))) as Dict)!!
        assertEqual(shown(album).map { (_, _, t) -> t }, listOf("Tape", "Fold", "Cut", "Glue"))  // those not named come after
    }

    /** A backup that someone changed: neither the start nor a scan stops, and only this set looks odd. */
    @Test fun test_a_table_with_nonsense_in_it() {
        val (album, sid) = make(*PAPER)
        val c = database.conn()
        c.execute("UPDATE u.album_set_tracks SET position = 2 WHERE set_id = ?", sid)
        c.execute(
            "INSERT INTO u.album_set_tracks VALUES (?, 'nowhere.flac', 'many'), (?, 'far.flac', -9), ('gone', 'x.flac', 1)," +
            " (?, 'last.flac', 9223372036854775807)",
            sid, sid, sid,
        )
        c.commit()
        scanner.rebuildAlbums()
        moved.follow()
        assertEqual(len(shown(album)), 4)
        assertEqual(albumsets.draft(longs(listOf(album)))["tracks"].map { t -> t["number"] }, listOf(1, 2, 3, 4))
        c.execute("UPDATE u.album_set_tracks SET position = 'x'")
        scanner.rebuildAlbums()
        assertEqual(len(shown(album).map { (d, n, _) -> Pair(d, n) }.toMutableSet()), 4)  // discs again
        albumsets.ungroup(sid as String)
        assertEqual(database.query("SELECT set_id FROM u.album_set_tracks WHERE set_id = 'gone'"), listOf(dictOf("set_id" to "gone")))
    }

    @Test fun test_names_of_files_with_anything_in_them() {
        val name = "07 <b onclick=\"x\">\n‮" + "long ".repeat(40) + ".flac"
        val c = database.conn()
        c.execute("UPDATE tracks SET path = folder || '/' || ? WHERE title = 'Cut'", name)
        val t = items(albumsets.draft(longs(ids(*PAPER)))["tracks"]).first { t -> t["title"] == "Cut" }
        assertEqual(Pair(t["file"], t["file_number"]), Pair(name, 7))  // as it is, without its folder; the page writes it as text
        assertNotIn("Singles", json.dumps(t))
    }

    @Test fun test_a_file_gone_a_new_one_and_a_renamed_one() {
        val (album, sid) = make(*PAPER, order = listOf("Tape", "Fold", "Glue", "Cut"))
        val c = database.conn()
        val fold = c.execute("SELECT * FROM tracks WHERE title = 'Fold'").fetchone().toMutableMap()
        c.execute("DELETE FROM tracks WHERE title = 'Fold'")
        c.execute(
            "INSERT INTO tracks (path, folder, mtime, size, title, album, album_artist, track_no, duration) VALUES (?, ?, 1, 1, 'Ink', ?, 'Kite', 1, 9)",
            "${s(fold["folder"])}/00.flac", fold["folder"], fold["album"],
        )
        scanner.rebuildAlbums()
        assertEqual(shown(album), listOf(Triple(0, 1, "Tape"), Triple(0, 3, "Glue"), Triple(0, 4, "Cut"), Triple(0, 5, "Ink")))
        var d = albumsets.draft(longs(listOf(album)))
        assertEqual(d["tracks"].map { t -> listOf(t["number"], t["title"], t["missing"], t["id"] == null) }.cut(0, 3),
                         listOf(listOf(1, "Tape", false, false), listOf(2, "01.flac", true, true), listOf(3, "Glue", false, false)))
        albumsets.save(body(d, "merged" to true, "tracks" to d["tracks"].map { t -> dictOf("id" to t["id"], "ref" to t["ref"]) }) as Dict, sid as String)
        assertEqual(shown(album), listOf(Triple(0, 1, "Tape"), Triple(0, 3, "Glue"), Triple(0, 4, "Cut"), Triple(0, 5, "Ink")))  // its place is kept
        userdata._moveTracks(c, mapOf(fold["path"] as String to "Elsewhere/fold.flac"))
        assertEqual(userRows(sid)[1], Pair("Elsewhere/fold.flac", 2))
        d = albumsets.draft(longs(listOf(album)))
        albumsets.save(body(d, "merged" to true, "tracks" to d["tracks"].filter { t -> !truthy(t["missing"]) }.map { t -> dictOf("id" to t["id"]) }) as Dict, sid as String)
        assertEqual(shown(album).map { (_, n, _) -> n }, listOf(1, 2, 3, 4))
    }

    @Test fun test_one_level() {
        val keys = database.query("SELECT key FROM albums WHERE title LIKE 'Paper Part%' ORDER BY title").map { r -> r["key"] }
        loudness._store(keys[0] as String, -8.0 as Double?, "r128", 2)
        val (album, _) = make(*PAPER)
        val tracks = database.getAlbum(long(album))["tracks"]
        val key = database.levelKey(long(tracks[0]["id"]))
        assertEqual(tracks.map { t -> database.levelKey(long(t["id"])) }.toMutableSet(), mutableSetOf(database.query("SELECT key FROM albums WHERE id = ?", album)[0]["key"]))
        assertEqual(loudness.albumGain(key), Pair(null, "measuring"))
        patch(loudness, "measureAlbum", wraps = original(loudness, "measureAlbum")) { measure -> patch(libraries, "resolve", returnValue = Path("x")) { patch(
             loudness, "tagAlbumGain", returnValue = null) { patch(loudness, "measureTrack", returnValue = -14.0) {
            measure(key)
        } } } }
        val whole = loudness.albumLufs(listOf(Pair(-8.0, 400.0), Pair(-14.0, 400.0)))
        assertEqual(loudness.albumGain(key), Pair(loudness.gainFor(whole), "ready"))
        val row = database.listAlbums().first { a -> eq(a["id"], album) }
        assertEqual(Pair(row["loudness"], "disc_loudness" in row), Pair(whole, false))
        assertEqual(database.query("SELECT 1 FROM u.album_loudness WHERE album_key = ?", key), listOf<Any?>())  // worked out, not kept
    }

    @Test fun test_history_and_statistics_say_the_new_album() {
        val first = database.query("SELECT id, title FROM tracks WHERE title IN ('Fold', 'Cut', 'Glue', 'Tape') ORDER BY path")
        for (t in first) {
            history.updateListen(history.openListen(long(t["id"]), 0.0, "x")!!, 200.0, 200.0, true, "finished")
            userdata.recordPlay(long(t["id"]))
        }
        assertEqual(history.page()["items"].map { r -> r["album"] }.toMutableSet(), PAPER.toMutableSet())
        assertEqual(listenstats.listeningStats()["full_albums"], 0)
        val (album, sid) = make(*PAPER)
        assertEqual(history.page()["items"].map { r -> r["album"] }.toMutableSet(), mutableSetOf("Paper"))
        val s = listenstats.listeningStats(); val plays = userdata.stats()
        assertEqual(Pair(s["full_albums"], s.list<Any?>("top_full_albums")[0]["album"]), Pair(1, "Paper"))
        assertEqual((plays["recent"] + plays["top_tracks"] + plays["top_albums"]).map { r -> r["album"] }.toMutableSet(), mutableSetOf("Paper"))
        assertEqual(database.getAlbum(long(album))["plays"], 4)
        albumsets.ungroup(sid as String)
        assertEqual(history.page()["items"].map { r -> r["album"] }.toMutableSet(), PAPER.toMutableSet())
    }

    @Test fun test_a_scan_of_everything_says_the_same() {
        val (album, _) = make(*PAPER, order = listOf("Tape", "Fold", "Glue", "Cut"))
        val what = "SELECT id, album_id, album_disc, home_key, disc_name, set_no FROM tracks ORDER BY id"
        val one = database.query(what); val discs = database.query("SELECT * FROM set_discs ORDER BY disc_key")
        scanner.rebuildAlbums()
        assertEqual(Pair(database.query(what), database.query("SELECT * FROM set_discs ORDER BY disc_key")), Pair(one, discs))
        assertEqual(shown(album)[0], Triple(0, 1, "Tape"))
    }
}


class RescanTest : SetsCase() {
    @Test fun test_rescans_and_a_rebuilt_library() {
        val albumId = group()
        scanner.rebuildAlbums()
        assertEqual(id("Orbits"), albumId, "the same album id")
        (root / "library.db").rename(root / "old.db")
        database.connect(root / "library.db", root / "user.db")
        for (a in LIBRARY) {
            addAlbum(a)
        }
        scanner.rebuildAlbums()
        assertEqual(albums()["Orbits"]["track_count"], 7)
    }

    @Test fun test_a_disc_gone_keeps_its_place() {
        group()
        val c = database.conn()
        c.execute("DELETE FROM tracks WHERE folder = ?", "$BOX/CD2")
        c.commit()
        scanner.rebuildAlbums()
        val album = database.getAlbum(long(id("Orbits")))
        assertEqual(Pair(album["track_count"], album["missing_discs"]), Pair(4, listOf("Low Tide")))
        val d = albumsets.draft(longs(listOf(album["id"])))
        assertEqual(d["discs"].map { x -> x["missing"] }, listOf(false, true, false))
        albumsets.save(dictOf(*d.pairs, "title" to "Still Orbits"), d["set"] as String)  // changed meanwhile: the missing disc stays in
        addAlbum(LIBRARY[1])
        scanner.rebuildAlbums()
        assertEqual(albums()["Still Orbits"]["disc_names"].map { (_, n) -> n }, listOf("First Light", "Low Tide", "Remixes"))
    }

    @Test fun test_all_discs_gone_and_back() {
        group()
        val c = database.conn()
        c.execute("DELETE FROM tracks WHERE folder LIKE ?", "$BOX%")
        c.commit()
        scanner.rebuildAlbums()
        assertNotIn("Orbits", albums())
        for (a in LIBRARY.cut(0, 3)) {
            addAlbum(a)
        }
        scanner.rebuildAlbums()
        assertEqual(albums()["Orbits"]["discs"], 3)
    }

    @Test fun test_a_retagged_disc_stays() {
        group()
        val c = database.conn()
        c.execute("UPDATE tracks SET album = 'ORBITS: Lowest Tide' WHERE folder = ?", "$BOX/CD2")
        c.commit()
        scanner.rebuildAlbums()
        assertEqual(albums()["Orbits"]["track_count"], 7)
    }

    @Test fun test_a_new_disc_is_suggested_not_added() {
        val albumId = group()
        addAlbum("$BOX/CD4", "ORBITS: Demos", "Ada Reyes", 2020, listOf("Demo"))
        scanner.rebuildAlbums()
        assertEqual(albums()["Orbits"]["discs"], 3)
        val s = albumsets.suggestions().first { s -> s.str("place") == BOX }
        assertEqual(Triple(s["album"], s["title"], s["discs"].map { d -> d["title"] }), Triple(albumId, "Orbits", listOf("ORBITS: Demos")))
        assertEqual(albumsets.draft(longs(listOf(albumId)))["more"].map { m -> m["name"] }, listOf("Demos"))
        assertEqual(albumsets.suggestionFor(long(id("ORBITS: Demos")))["album"], albumId)
    }

    @Test fun test_box_sets_and_duplicates_leave_it_alone() {
        group(Pair("Harbour, Volume 2", "Paper Part 1"), "title" to "Harbour, Volume 2", "artist" to "Mira")
        assertFalse(duplicates.find()["groups"].filter { g -> g["title"] == "Harbour, Volume 2" })
        group()
        val cands = boxsets.candidates()
        assertTrue(cands["Singles/Kite - Paper"]["grouped"])
        assertNotIn("Singles/Kite - Paper", boxsets.toLookUp(cands))
    }
}


class SuggestionTest : SetsCase() {
    @Test fun test_folders_not_titles() {
        val found = albumsets.suggestions().associate { s -> s["place"] to s }.toMutableMap()
        assertEqual(found.toMutableSet(), mutableSetOf(BOX, "Singles/Kite - Paper"), "not the volumes, not the copies")
        val box = found[BOX]!!
        assertEqual(listOf(box["title"], box["artist"], box["year"], box["discs"].map { d -> d["name"] }),
                         listOf("ORBITS", "Ada Reyes", 2020, listOf("First Light", "Low Tide", "Remixes")))
        val paper = found["Singles/Kite - Paper"]!!
        assertEqual(Pair(paper["title"], paper["discs"].map { d -> d["name"] }), Pair("Paper", listOf("Part 1", "Part 2")))
    }

    @Test fun test_on_the_page_until_grouped_or_refused() {
        val hint = albumsets.suggestionFor(long(id("ORBITS: Low Tide")))
        assertEqual(Triple(hint["disc"], hint["count"], hint["album"]), Triple(2, 3, null))
        assertIsNone(albumsets.suggestionFor(long(id("Harbour, Volume 1"))))
        albumsets.refuse(hint["place"] as String)
        assertIsNone(albumsets.suggestionFor(long(id("ORBITS: Low Tide"))))
        albumsets.refuse(hint["place"] as String, undo = true)
        group()
        assertEqual(albumsets.suggestions().map { s -> s["place"] }, listOf("Singles/Kite - Paper"))
    }

    @Test fun test_the_grouping_step_starts_filled_in() {
        var d = albumsets.draft(longs(listOf(id("ORBITS: Low Tide"))))
        assertEqual(Triple(d["title"], len(d["discs"]), d["more"]), Triple("ORBITS", 3, listOf<Any?>()))
        d = albumsets.draft(longs(listOf(id("Harbour, Volume 1"))))  // a series: only offered, the copy once
        assertEqual(Triple(d["title"], d["discs"].map { x -> x["name"] }, d["more"].map { x -> x["name"] }), Triple("Harbour", listOf("Volume 1"), listOf("Volume 2")))
    }

    @Test fun test_albums_selected_on_the_wall() {
        val a = id("Harbour, Volume 2"); val b = id("Paper Part 1")
        var d = albumsets.draft(longs(listOf(b, a, b)))
        assertEqual(d["discs"].map { x -> x["title"] }, listOf("Paper Part 1", "Harbour, Volume 2"), "in the order they were tapped")
        val allThree = listOf("Remixes", "First Light", "Low Tide").map { t -> id("ORBITS: $t") }
        assertEqual(albumsets.draft(longs(allThree))["discs"].map { x -> x["name"] }, listOf("First Light", "Low Tide", "Remixes"), "a likely set: in disc order")
        val made = group()
        d = albumsets.draft(longs(listOf(b, made)))
        assertEqual(Triple(d["title"], d["discs"].map { x -> x["title"] }.last(), len(d["discs"])), Triple("Orbits", "Paper Part 1", 4), "added to the set")
        val other = group(Pair("Paper Part 1", "Paper Part 2"), "title" to "Paper")
        assertRaises<albumsets.SetError> {
            albumsets.draft(longs(listOf(made, other)))
        }
    }

    @Test fun test_titles_and_names() {
        assertEqual(albumsets.proposeTitle(listOf("CD 1 - Parallel", "CD 2 - Crossed"), "Kite – Parallel", "Kite"), "Parallel")
        assertEqual(albumsets.proposeTitle(listOf("Sundown", "Sundown - Bonus Disc"), "x", "y"), "Sundown")
        assertEqual(albumsets.proposeTitle(listOf("Mix", "Interview"), "C/1997.00 - Night Mix (Label, X97)", "y"), "Night Mix")
        assertEqual(albumsets.proposeName("CD 1 - Parallel", "Parallel"), "Parallel")
        assertEqual(albumsets.proposeName("Sundown - Bonus Disc", "Sundown"), "Bonus Disc")
        assertEqual(albumsets.proposeName("Sundowners", "Sundown"), "Sundowners")
    }
}


/** What the other tests leave to one side. */
class DecisionsTest : SetsCase() {
    fun unit(key: String, songs: List<String> = listOf(), vararg more: Pair<String, Any?>): Dict {
        val u = dictOf("key" to key, "id" to 1, "title" to key, "artist" to "A", "year" to 0, "genre" to "", "folder" to key, "track_count" to 1, "duration" to 0, "art_hash" to "")
        return dictOf(*u.pairs, "set_key" to "", "songs" to songs.toMutableSet(), "disc_dirs" to mutableMapOf<Int, String>(), "discs" to mutableSetOf<Int>(), *more)
    }

    fun sid(): String {
        return database.query("SELECT id FROM u.album_sets")[0].str("id")
    }

    @Test fun test_numbers_that_are_no_disc_numbers() {
        assertEqual(albumsets._mark("Paper part ii"), Pair(2, "paper"))
        assertIsNone(albumsets._mark("Paper part iiii"))
        assertIsNone(albumsets._mark("Paper part 0"))
    }

    /** Between two requests only the likely sets are kept, and no titles of their tracks. What the step shows is the same, asked first or later. */
    @Test fun test_what_is_kept_of_the_albums() {
        val clusters = albumsets._found()
        val held = clusters.getValue(BOX).map { (_, u) -> u }
        assertTrue(clusters.values.flatten().map { (_, u) -> u }.none { u -> "songs" in u || "disc_dirs" in u })
        assertTrue(albumsets._found() === clusters, "kept until the albums are grouped anew")
        val id = long(database.query("SELECT id FROM albums WHERE key = ?", held[0]["key"])[0]["id"])
        val step = albumsets.draft(listOf(id))
        albumsets.forget()
        assertEqual(albumsets.draft(listOf(id)), step)
        assertEqual(len(step.list<Any?>("discs")), len(held))
        // two of them are a set: with the third one selected as well, it is not offered once more
        val made = group(Pair("ORBITS: First Light", "ORBITS: Low Tide"))
        val third = id("ORBITS: Remixes")
        val set = long(database.query("SELECT id FROM albums WHERE key LIKE 'set%'")[0]["id"])
        assertEqual(len(albumsets.draft(listOf(set)).list<Any?>("more")), 1, made)
        val both = albumsets.draft(listOf(set, third))
        assertEqual(Pair(len(both.list<Any?>("discs")), len(both.list<Any?>("more"))), Pair(3, 0))
    }

    @Test fun test_only_songs_with_a_name_say_that_two_albums_are_copies() {
        assertFalse(albumsets._copies(listOf(unit("a"), unit("b", listOf("x")))))
        addAlbum("Plain", "Plain", "P", 2000, listOf("Track 01", "Dawn"))
        database.conn().execute("UPDATE tracks SET home_key = 'no such album' WHERE title = 'Dawn' AND folder = 'Plain'")
        val scannerKey = database.query("SELECT key FROM albums LIMIT 1")[0]["key"]
        database.conn().execute("INSERT INTO albums (key, title, artist, folder) VALUES ('Plain', 'Plain', 'P', 'Plain')")
        database.conn().execute("UPDATE tracks SET album_id = (SELECT id FROM albums WHERE key = 'Plain') WHERE folder = 'Plain'")
        database.conn().commit()
        val units = albumsets._units()
        assertEqual(units["Plain"]["songs"], setOf<Any?>())
        assertIn(scannerKey, units)
    }

    @Test fun test_more_discs_than_a_set_can_have_are_no_suggestion() {
        fun places(n: Int): List<String> {
            val units = (1 until n + 1).associate { i -> str(i) to unit(str(i), more = arrayOf("folder" to "Big/Part $i")) }
            return albumsets._clusters(units).keys.toList()
        }

        patch(albumsets, "MAX_DISCS", 3) {
            assertEqual(Pair(places(3), places(4)), Pair(listOf("Big"), listOf<Any?>()))
        }
    }

    @Test fun test_the_names_that_are_made_up() {
        assertEqual(albumsets._folderName("x/[Live]", ""), "[Live]")
        assertEqual(albumsets._folderName("x/Kite - Paper [FLAC]", ""), "Kite - Paper")
        assertEqual(albumsets.proposeName("ORBITSX", "ORBITS"), "ORBITSX")
        assertEqual(albumsets.proposeName("ORBITS", "ORBITS"), "ORBITS")
        assertEqual(albumsets.proposeName("CD 1 - ", ""), "CD 1 - ")
    }

    @Test fun test_the_artist_and_year_of_a_proposal() {
        fun proposal(place: String, vararg pairs: Pair<String, Int>): Pair<Any?, Any?> {
            val units = pairs.withIndex().map { (i, x_) -> val (a, y) = x_; unit("k$i", more = arrayOf("artist" to a, "year" to y, "title" to "T$i")) }
            val got = albumsets._proposal(place, units)
            return Pair(got["artist"], got["year"])
        }

        assertEqual(proposal("x/Bo and friends", Pair("Al", 0), Pair("Bo", 0)), Pair("Bo", 0))
        assertEqual(proposal("x/Mixed", Pair("Al", 0), Pair("Bo", 1999)), Pair("Al", 1999))
        assertEqual(proposal("x/Mixed", Pair("", 0), Pair("Bo", 0)), Pair("", 0))
    }

    @Test fun test_nothing_is_suggested_for_a_folder_still_arriving_or_split_over_two_sets() {
        fun places(): Set<Any?> {
            return albumsets.suggestions().map { s -> s["place"] }.toSet()
        }

        assertIn(BOX, places())
        patch(scanner, "arrivingAlbumIds", returnValue = mutableSetOf(id("ORBITS: Low Tide"))) {
            assertNotIn(BOX, places())
        }
        for ((a, b) in listOf(Pair("ORBITS: First Light", "Harbour, Volume 1"), Pair("ORBITS: Low Tide", "Paper Part 1"))) {
            group(Pair(a, b))
        }
        assertNotIn(BOX, places())
    }

    @Test fun test_a_suggestion_for_a_set_that_is_not_shown_is_left_out() {
        patch(albumsets, "_openClusters", returnValue = listOf(Triple(BOX, listOf(Pair(1, albumsets._units()[key("ORBITS: Remixes")])), "set:gone"))) {
            assertEqual(albumsets.suggestions(), listOf<Any?>())
        }
    }

    fun key(title: String): String {
        return database.query("SELECT key FROM albums WHERE title = ?", title)[0].str("key")
    }

    @Test fun test_which_albums_go_with_one_of_a_series() {
        fun vol(key: String, n: Int, songs: List<String> = listOf(), vararg more: Pair<String, Any?>): Dict {
            return unit(key, songs, "title" to "Harbour Vol $n", "folder" to "f/$key", *more)
        }

        val one = vol("one", 1, songs = listOf("a"))
        val others = listOf(
            one,
            vol("same number", 1),
            vol("in a set", 2, more = arrayOf("set_key" to "set:x")),
            vol("a copy of it", 2, songs = listOf("a")),
            vol("two", 2, songs = listOf("b")),
            vol("two again", 2, songs = listOf("b")),
            vol("three", 3, songs = listOf("c")),
        )
        val got = albumsets._series(others.associate { u -> u.str("key") to u }, one)
        assertEqual(got.map { u -> u["key"] }, listOf("two", "three"))
    }

    @Test fun test_a_set_with_no_album_has_no_genre_to_show() {
        assertEqual(albumsets._shownGenre("set:none"), "")
        assertIsNone(albumsets._albumId("none"))
    }

    @Test fun test_what_the_step_starts_from_with_a_set() {
        val made = group(Pair("ORBITS: First Light", "ORBITS: Low Tide"), "cover" to str(id("ORBITS: Low Tide")))
        val third = id("ORBITS: Remixes")
        var step = albumsets.draft(listOf(made))
        assertEqual(Pair(step["more"].map { d -> d["title"] }, step["cover"]), Pair(listOf("ORBITS: Remixes"), albumsets._ref(sidCover())))
        step = albumsets.draft(listOf(made, third))
        assertEqual(Pair(len(step["discs"]), step["more"]), Pair(3, listOf<Any?>()), "added, so not offered once more")
        val alone = albumsets.draft(listOf(third))
        assertEqual(alone["discs"].map { d -> d["title"] }, listOf("ORBITS: Remixes"), "its likely set is taken: not filled in")
        val other = group(Pair("Harbour, Volume 1", "Paper Part 1"))
        assertEqual(albumsets.draft(listOf(other))["discs"].map { d -> d["title"] }, listOf("Harbour, Volume 1", "Paper Part 1"))
        assertEqual(albumsets.draft(listOf(made))["title"], "Orbits")
        database.conn().execute("DELETE FROM u.album_sets")
        database.conn().commit()
        assertRaisesRegex<KeyError>("set not found") {
            albumsets.draft(listOf(made))
        }
    }

    fun sidCover(): String {
        return database.query("SELECT cover FROM u.album_sets")[0].str("cover")
    }

    @Test fun test_the_step_of_an_album_that_was_regrouped_meanwhile() {
        patch(albumsets, "_units", returnValue = dictOf()) { assertRaisesRegex<KeyError>("album not found") {
            albumsets.draft(listOf(id("Paper Part 1")), alone = true)
        } }
    }

    @Test fun test_an_album_taken_out_takes_its_tracks_only_if_all_that_stay_are_there() {
        val here = key("Paper Part 1")

        fun order(before: List<String>, keys: List<String>): List<String> {
            return albumsets._newOrder(database.conn(), dictOf(), before, keys, mapOf("gone/1.flac" to 1))
        }

        val paper = listOf(1, 2).map { n -> "Singles/Kite - Paper/Part 1/0$n.flac" }
        assertEqual(order(listOf(here, "taken out"), listOf(here)), paper)
        assertEqual(order(listOf(here, "away"), listOf(here, "away")), (listOf("gone/1.flac") + paper))
        val other = key("Harbour, Volume 1")
        assertEqual(order(listOf(other, here, "taken out"), listOf(here)), paper, "one that is taken out but still there says nothing")
    }

    @Test fun test_what_a_save_refuses() {
        val one = id("ORBITS: First Light"); val two = id("ORBITS: Low Tide")

        fun refused(discs: List<Dict>, status: Int? = null, vararg fields: Pair<String, Any?>): String {
            val e = assertRaises<albumsets.SetError> {
                albumsets.save(dictOf("title" to "X", "discs" to discs, *fields))
            }
            if (status != null) {
                assertEqual(e.status, status)
            }
            return str(e)
        }

        assertIn("no longer", refused(listOf(dictOf("id" to str(one)), dictOf("id" to two)), 409))
        patch(scanner, "arrivingAlbumIds", returnValue = mutableSetOf(two)) {
            assertIn("still being copied", refused(listOf(dictOf("id" to one), dictOf("id" to two)), 409))
        }
        patch(albumsets, "MAX_DISCS", 2) {
            assertIn("2 to 2 discs", refused(listOf(dictOf("id" to one), dictOf("id" to two), dictOf("id" to id("Paper Part 1")))))
        }
        assertIn("four digits", refused(listOf(dictOf("id" to one), dictOf("id" to two)), fields = arrayOf("year" to 10000)))
    }

    @Test fun test_genres_for_a_set_whose_albums_are_all_away() {
        group(Pair("ORBITS: First Light", "ORBITS: Low Tide"))
        val refs = albumsets.draft(listOf(database.query("SELECT id FROM albums WHERE title = 'Orbits'")[0].long("id")))["discs"].map { d -> d["ref"] }
        database.conn().execute("DELETE FROM tracks WHERE folder LIKE ?", "$BOX/%")
        database.conn().commit()
        scanner.rebuildAlbums()
        assertIsNone(albumsets.save(dictOf("title" to "Orbits", "discs" to refs.map { r -> dictOf("ref" to r) }, "genre" to "Drone"), sid()))
    }

    @Test fun test_the_genres_of_a_new_set_are_kept_only_when_they_are_not_those_of_its_albums() {
        val keys = listOf(key("Paper Part 1"), "regrouped meanwhile")
        val units = mapOf(keys[0] to unit(keys[0], more = arrayOf("genre" to "Dub")))
        patch(albumsets, "_units", returnValue = units) {
            assertIsNone(albumsets._newGenre(dictOf("genre" to "Dub"), "", keys))
            assertEqual(albumsets._newGenre(dictOf("genre" to "Ska"), "", keys), "Ska")
        }
    }

    @Test fun test_who_a_set_was_liked_by() {
        assertEqual(albumsets._likedBy(dictOf("liked" to true)), mutableSetOf(profiles.MAIN))
        assertEqual(albumsets._likedBy(dictOf("liked" to false)), setOf<Any?>())
        assertEqual(albumsets._likedBy(dictOf("liked" to mutableListOf("a", 3))), mutableSetOf("a"))
    }

    @Test fun test_a_tag_that_a_disc_has_already_is_not_given_to_it_again() {
        val made = group(Pair("ORBITS: First Light", "ORBITS: Low Tide"))
        userdata.setAlbumTags(made, listOf("Calm"))
        database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created) SELECT disc_key, 'calm', 1 FROM u.album_set_discs WHERE position = 1")
        database.conn().commit()
        albumsets.ungroup(sid())
        assertEqual(albums()["ORBITS: First Light"]["tags"], listOf("calm"))
        assertEqual(albums()["ORBITS: Low Tide"]["tags"], listOf("Calm"))
    }
}


val SET = albumsets.setKey("s")


/** A like or a tag made on a device that was away, and told after a set was made or taken apart. */
class ToldLateTest : SetsCase() {
    fun make(inherited: Dict? = null, ungrouped: Int = 0): Map<String, Any?> {
        val c = database.conn()
        c.execute(
            "INSERT INTO u.album_sets (id, title, artist, year, cover, inherited, created, ungrouped) VALUES ('s', 'S', 'A', 0, '', ?, 500, ?)",
            json.dumps(inherited ?: dictOf()), ungrouped,
        )
        for ((n, d) in listOf(Pair(1, "d1"), Pair(2, "d2"))) {
            c.execute("INSERT INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES ('s', ?, ?, '', '')", d, n)
        }
        return c.execute("SELECT * FROM u.album_sets WHERE id = 's'").fetchone()!!
    }

    fun like(key: String, who: String = "p", at: Double = 10.0) {
        database.conn().execute("INSERT INTO u.likes (profile, kind, key, created) VALUES (?, 'album', ?, ?)", who, key, at)
    }

    fun tag(key: String, tag: String = "Calm", at: Double = 10.0) {
        database.conn().execute("INSERT INTO u.album_tags (album_key, tag, created, added_by) VALUES (?, ?, ?, '')", key, tag, at)
    }

    fun changed(what: String, key: String, at: Double, who: String = "p", tag: String = "") {
        database.conn().execute("INSERT INTO u.last_changes (what, profile, key, tag, at) VALUES (?, ?, ?, ?, ?)", what, who, key, tag, at)
    }

    fun keys(table: String = "likes", column: String = "key"): List<Any?> {
        return database.conn().execute("SELECT $column FROM u.$table").map { r -> r[0] }.sorted()
    }

    // the set is still one

    fun disc(s: Map<String, Any?>, on: Boolean, tag: String = ""): Boolean {
        return albumsets.discChanged(database.conn(), s, "p", on, tag)
    }

    fun inherited(): Any? {
        return json.loads(database.conn().execute("SELECT inherited FROM u.album_sets").fetchone()!!.str("inherited"))
    }

    @Test fun test_a_like_of_a_disc_shows_on_the_set() {
        assertTrue(disc(make(), true))
        assertEqual(Pair(keys(), inherited()["liked"]), Pair(listOf(SET), listOf("p")))
    }

    @Test fun test_a_tag_of_a_disc_shows_on_the_set() {
        assertTrue(disc(make(), true, "Calm"))
        assertEqual(Pair(keys("album_tags", "album_key"), inherited()["tags"]), Pair(listOf(SET), listOf("Calm")))
    }

    @Test fun test_what_was_done_to_the_set_itself_since_stays() {
        val s = make()
        changed("album", SET, 900.0)
        changed("tag", SET, 900.0, who = "", tag = "calm")
        assertFalse(disc(s, true))
        assertFalse(disc(s, true, "Calm"))
        assertEqual(Pair(keys(), keys("album_tags", "album_key")), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_what_the_set_shows_already_is_not_added_again() {
        val s = make()
        like(SET)
        tag(SET, "calm")
        assertFalse(disc(s, true))
        assertFalse(disc(s, true, "Calm"))
    }

    @Test fun test_taken_away_from_the_last_disc_that_had_it_it_leaves_the_set() {
        var s = make(dictOf("liked" to mutableListOf("p"), "tags" to mutableListOf("Calm")))
        like(SET)
        tag(SET)
        tag(SET, "Other")
        tag("d2", "Other")
        assertTrue(disc(s, false))
        s = database.conn().execute("SELECT * FROM u.album_sets").fetchone()!!  // as it is now
        assertTrue(disc(s, false, "calm"))
        assertEqual(Pair(keys(), keys("album_tags", "tag")), Pair(listOf<Any?>(), listOf("Other", "Other")))
        assertEqual(inherited(), dictOf("tags" to mutableListOf<Any?>(), "liked" to mutableListOf<Any?>()))
    }

    @Test fun test_it_stays_while_another_disc_has_it() {
        val s = make(dictOf("liked" to mutableListOf("p"), "tags" to mutableListOf("Calm")))
        for (key in listOf(SET, "d2")) {
            like(key)
            tag(key, "Other")
            tag(key)
        }
        assertFalse(disc(s, false))
        assertFalse(disc(s, false, "Calm"))
        assertEqual(inherited(), dictOf("tags" to mutableListOf("Calm"), "liked" to mutableListOf("p")))
    }

    @Test fun test_what_the_owner_gave_the_set_is_not_taken_by_a_disc() {
        val s = make()
        like(SET)
        tag(SET)
        assertFalse(disc(s, false))
        assertFalse(disc(s, false, "Calm"))
        assertEqual(Pair(keys(), keys("album_tags", "album_key")), Pair(listOf(SET), listOf(SET)))
    }

    @Test fun test_other_tags_are_none_of_its_business() {
        val s = make(dictOf("tags" to mutableListOf("Calm")))
        for (key in listOf(SET, "d1")) {
            tag(key, "Aaa")
        }
        tag(SET)
        assertTrue(disc(s, false, "Calm"))
        assertEqual(keys("album_tags", "tag"), listOf("Aaa", "Aaa"))
    }

    // the set was taken apart since

    fun apart(s: Map<String, Any?>, on: Boolean, tag: String = ""): List<String> {
        return albumsets.apartChanged(database.conn(), s, "p", on, tag)
    }

    @Test fun test_what_the_set_had_from_a_disc_stayed_there() {
        val s = make(dictOf("liked" to mutableListOf("p"), "tags" to mutableListOf("Calm")), ungrouped = 1000)
        assertEqual(Pair(apart(s, true), apart(s, true, "calm")), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_a_like_or_a_tag_told_late_goes_to_every_disc() {
        val s = make(ungrouped = 1000)
        assertEqual(Pair(apart(s, true), apart(s, true, "Calm")), Pair(listOf("d1", "d2"), listOf("d1", "d2")))
    }

    @Test fun test_taken_away_only_what_the_discs_were_given_then() {
        val s = make(ungrouped = 1000)
        like("d1", at = 1000.0)
        like("d2", at = 10.0)
        like("d2", who = "q", at = 1000.0)
        tag("d1", at = 1000.0)
        tag("d2", at = 10.0)
        tag("d2", "Other", at = 1000.0)
        assertEqual(Pair(apart(s, false), apart(s, false, "Calm")), Pair(listOf("d1"), listOf("d1")))
        assertEqual(Pair(keys(), keys("album_tags", "tag").sorted()), Pair(listOf("d2", "d2"), listOf("Calm", "Other")))
    }

    @Test fun test_what_was_done_to_a_disc_since_stays_but_not_what_was_written_here_just_before() {
        val s = make(ungrouped = 1000)
        changed("album", "d1", 1000.0005 + 50)
        changed("album", "d2", 1000.5)
        assertEqual(apart(s, true), listOf("d2"))
        changed("tag", "d1", 1050.0, who = "", tag = "calm")
        assertEqual(apart(s, true, "Calm"), listOf("d2"))
    }
}


class ApiTest : SetsCase() {
    lateinit var httpd: http.server.ThreadingHTTPServer
    lateinit var base: String
    lateinit var patch: Patcher<Mock>
    override fun setUp() {
        super.setUp()
        httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        base = "http://127.0.0.1:${s(httpd.serverAddress.second)}"
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        patch = patcher(metadata, "requestPass")
        patch.start()
    }

    override fun tearDown() {
        patch.stop()
        httpd.shutdown()
        httpd.serverClose()
        super.tearDown()
    }

    fun call(path: Any?, body: Any? = null): Pair<Int, Any?> {
        val data = if (body == null) null else json.dumps(body).encode()
        val req = urllib.request.Request(base + path, data = data, headers = dictOf("Content-Type" to "application/json"))
        try {
            var out: Pair<Int, Any?>? = null
            with_(urllib.request.urlopen(req)) { r ->
                out = Pair(r.status, json.loads(r.read()))
            }
            return out!!
        } catch (e: urllib.error.HTTPError) {
            var out: Pair<Int, Any?>? = null
            with_(e) {
                out = Pair(e.code, json.loads(e.read() or { b("{}") }))
            }
            return out!!
        }
    }

    @Test fun test_round_trip() {
        var (_, found) = call("/api/sets/suggestions")
        assertEqual(len(found), 2)
        val first = id("ORBITS: First Light")
        assertEqual(call("/api/albums/${s(first)}")[1]["set_hint"]["count"], 3)
        var (_, d) = call("/api/sets/draft?albums=${s(first)}")
        val (status, made) = call("/api/sets", d)
        assertEqual(status, 200)
        var album = call("/api/albums/${s(made["album"])}")[1]
        assertEqual(Pair(album["title"], album["set_hint"]), Pair("ORBITS", null))
        val sid = album["set_id"]
        assertEqual(call("/api/albums/${s(first)}")[1]["id"], made["album"], "a link to a disc opens its set")
        assertEqual(call("/api/sets/${s(sid)}", dictOf(*call("/api/sets/draft?albums=${s(made["album"])}")[1].pairs, "title" to "Orbits"))[0], 200)
        val (_, apart) = call("/api/sets/${s(sid)}/ungroup", dictOf())
        assertEqual(len(apart["albums"]), 3)
        assertEqual(call("/api/sets/${s(sid)}/restore", dictOf())[0], 200)
        assertEqual(albums()["Orbits"]["discs"], 3)
        d = call("/api/sets/draft?albums=${s(albums()["Orbits"]["id"])}")[1]
        assertEqual(call("/api/sets/${s(sid)}", dictOf(*d.pairs, "merged" to true, "tracks" to items(d["tracks"]).reversed()))[0], 200)
        album = call("/api/albums/${s(albums()["Orbits"]["id"])}")[1]
        assertEqual(Pair(album["merged"], album["tracks"].map { t -> t["track_no"] }), Pair(true, listOf(1, 2, 3, 4, 5, 6, 7)))
        assertEqual(album["tracks"].map { t -> t["id"] }, items(d["tracks"]).reversed().map { t -> t["id"] })
        assertEqual(len(call("/api/sets/draft?albums=${s(id("Paper Part 1"))}&alone=1")[1]["discs"]), 1)
    }

    @Test fun test_errors() {
        assertEqual(call("/api/sets", dictOf("title" to "X", "discs" to mutableListOf<Any?>()))[0], 400)
        for (odd in listOf("", "%C2%B2", pow(10, 23), "9999")) {
            assertEqual(call("/api/sets/draft?albums=${s(odd)}")[0], 404, odd)
        }
        assertEqual(call("/api/sets/nothex/ungroup", dictOf())[0], 404)
        assertEqual(call("/api/sets/refuse", dictOf("place" to BOX))[0], 200)
        assertEqual(len(call("/api/sets/suggestions")[1]), 1)
    }
}


/** A set or a correction works out its own albums again, not the library. It has to say the same. */
class OnlyItsAlbumsTest : TestCase() {
    lateinit var fullRebuild: Original
    var whole: Int = 0
    lateinit var realAround: Original
    lateinit var dir: Path
    var n: Int = 0

    val TABLES = listOf("tracks", "albums", "set_discs")

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        for ((where, what) in listOf(Pair(renderers, "SETTINGS_FILE"), Pair(config, "ART_DIR"))) {
            val p = patcher(where, camel(what), Path(tmp.name) / what)
            p.start()
            addCleanup { p.stop() }
        }
        config.ART_DIR.mkdir()
        addCleanup { database.connect(Path(":memory:"), Path(":memory:")) }
        addCleanup { albumsets.forget() }
        dir = Path(tmp.name); n = 0
        fullRebuild = original(scanner, "rebuildAlbums")
        whole = 0
        realAround = original(scanner, "_around")
        for ((name, own) in listOf(Pair("rebuild_albums", ::rebuild), Pair("_around", ::some))) {
            val p = patcher(scanner, camel(name), own)
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun new() {
        n += 1
        database.connect(dir / "library$n.db", dir / "user$n.db")
        albumsets.forget()
    }

    fun rebuild(announce: Boolean, only: Any?): Any? {
        if (only == null) {
            whole += 1
        }
        return fullRebuild(announce, only)
    }

    fun some(c: Any?, only: Any?): Any? {
        val rows = realAround(c, only)
        if (rows == null) {  // not sure: the whole library after all
            whole += 1
        }
        return rows
    }

    fun dump(): Dict {
        database.lock().hold {
            val c = database.conn()
            return TABLES.associate { t -> t to c.execute("SELECT * FROM ${s(t)} ORDER BY ${if (t == "set_discs") "disc_key" else "id"}").map { r -> r.toMutableMap() } }.toMutableMap()
        }
    }

    /** The whole library, worked out anew, says what is there already. */
    fun same(what: Any?) {
        assertEqual(whole, 0, "${s(what)}: the whole library was worked out")
        val there = dump()
        fullRebuild()
        for ((table, rows) in dump()) {
            assertEqual(there[table].filter { a -> a !in rows }, rows.filter { b -> b !in there[table] }, "${s(what)}: $table")
            assertEqual(len(rows), len(there[table]), what)
        }
    }

    fun library(r: random.Random) {
        val words = mutableListOf("Amber", "Night", "Paper", "Glass", "Low Tide", "CD1", "Orbit (CD2)", "Volume 3", "Alive - CD2", "Alive - CD1", "Alive")
        for (i in 0 until r.randint(6, 16)) {
            val place = r.choice(listOf("", "", "Kite/", "Box/", "Box (CD1)/", "Kite/Orbit/", "@more/Kite/"))
            val title = r.choice(words); val artist = r.choice(listOf("Kite", "The Kite", "Mira")); val year = r.choice(listOf(0, 1999, 2004))
            val folder = place + r.choice(listOf("CD${s(r.randint(1, 4))}", "${s(title)}", "${s(title)} $i", "${s(title)} $i/CD1", "${s(title)} - CD${s(r.randint(1, 3))}"))
            for (n in 0 until r.randint(1, 3)) {
                database.conn().execute(
                    "INSERT OR IGNORE INTO tracks (path, folder, mtime, size, title, artist, album, album_artist, track_no, disc_no, year, genre, duration," +
                    " codec, sample_rate, bits) VALUES (?, ?, ?, 1000, ?, ?, ?, ?, ?, ?, ?, ?, 200, 'flac', 44100, 16)",
                    "${s(folder)}/$i-$n.flac", folder, i, "Song $i $n", artist, r.choice(listOf(title, title, "Other")), artist, n, r.choice(listOf(0, 0, 1, 2)), year,
                     r.choice(listOf("", "Folk", "Jazz; Pop")),
                )
            }
        }
        if (r.random() < 0.4) {  // a box found online: some folders are its discs
            val units = database.query("SELECT * FROM tracks").map { t -> scanner.trackDisc(t.toMutableMap() as Dict) }.toMutableSet().sorted()
            val discs = r.sample(units, minOf(len(units), 3)).withIndex().associate { (i, x_) -> val (unit, disc) = x_; "${s(unit)}\u001f${s(disc)}" to i + 1 }.toMutableMap()
            database.conn().execute(
                "INSERT INTO u.box_sets (parent, signature, status, title, artist, discs, fetched_at) VALUES ('Box', 's', 'found', 'The Box', 'Kite', ?, 1)",
                json.dumps(discs),
            )
        }
        database.conn().commit()
    }

    /** A scan between two steps: an album went, others got their covers. */
    fun scanned(r: random.Random) {
        database.lock().hold {
            val c = database.conn()
            if (r.random() < 0.5) {
                val gone = r.choice(c.execute("SELECT DISTINCT home_key FROM tracks ORDER BY home_key").map { (k) -> k })
                c.execute("DELETE FROM tracks WHERE home_key = ?", gone)
            }
            for (table in listOf("albums", "set_discs")) {
                c.execute("UPDATE $table SET art_hash = 'h' || rowid, art_src = folder, art_src_mtime = 5 WHERE art_hash = '' AND rowid % 2")
            }
            c.commit()
        }
        fullRebuild()
        scanner.setCovers()
        albumsets.forget()
    }

    @Test fun test_it_says_the_same_as_the_whole_library() {
        val r = random.Random(7)
        val done = Counter<String>()
        for (round_ in 0 until 60) {
            new()
            library(r)
            fullRebuild()
            for (step in 0 until 6) {
                if (step == 3) {
                    scanned(r)
                }
                val albums = database.query("SELECT id, key FROM albums ORDER BY id")
                var a: Any? = null
                val alone = albums.filter { a -> albumsets.setIdOf(a["key"] as String).isEmpty() }.map { a -> a["id"] }
                val sets = albums.filter { a -> albumsets.setIdOf(a["key"] as String).isNotEmpty() }.map { a -> albumsets.setIdOf(a["key"] as String) }
                val apart = database.query("SELECT id FROM u.album_sets WHERE ungrouped > 0").map { s -> s["id"] }
                val what = r.choice(listOf("group", "group", "change", "ungroup", "restore", "correct"))
                whole = 0
                val fields = dictOf("title" to r.choice(listOf("Set", "Amber")), "artist" to "Kite", "year" to r.choice(listOf("", "2001")), "genre" to r.choice(listOf("", "Pop", "Folk")))
                try {
                    if (what == "group" && len(alone) > 1) {
                        albumsets.save(
                            dictOf(*
                                fields.pairs,
                                "discs" to r.sample(alone, r.randint(2, minOf(5, len(alone)))).map { i -> dictOf("id" to i, "name" to r.choice(listOf("", "One"))) },
                                "merged" to (r.random() < 0.4),
                            ),
                        )
                    } else if (what == "change" && sets.isNotEmpty()) {
                        val sid = r.choice(sets)
                        val rows = database.query("SELECT disc_key FROM u.album_set_discs WHERE set_id = ? ORDER BY position", sid)
                        val discs = rows.map { d -> dictOf("ref" to albumsets._ref(d["disc_key"] as String), "name" to "") } + alone.cut(0, 2).map { i -> dictOf("id" to i) }
                        val mixed = discs.toMutableList(); r.shuffle(mixed)
                        albumsets.save(dictOf(*fields.pairs, "discs" to mixed.cut(0, maxOf(2, len(mixed) - 1)), "merged" to r.choice(listOf(true, false, null))), sid as String)
                    } else if (what == "ungroup" && sets.isNotEmpty()) {
                        albumsets.ungroup(r.choice(sets) as String)
                    } else if (what == "restore" && apart.isNotEmpty()) {
                        albumsets.restore(r.choice(apart) as String)
                    } else if (what == "correct") {
                        a = r.choice(albums)
                        val one = if (albumsets.setIdOf(a["key"] as String).isNotEmpty()) dictOf("genre" to r.choice(listOf("Dub", null))) else dictOf("title" to r.choice(listOf("New", null)), "year" to "1977")
                        albumedits.save(long(a["id"]), one)
                    } else {
                        continue
                    }
                } catch (e: albumsets.SetError) {
                    assertRegex(str(e), "in another set|in the library")
                    continue
                }
                done[what] = (done[what] ?: 0) + 1
                if (round_.mod(2) != 0) {
                    same("$round_.$step ${s(what)}")
                }
            }
            same("$round_ after all")  // and what several steps add up to
        }
        assertGreater(listOf("group", "change", "ungroup", "restore", "correct").map { w -> done[w] }.min(), 3, done)
    }

    fun three(): Dict {
        new()
        for (title in listOf("Pier", "Gull", "Mole", "Fold")) {
            addAlbum("Mira/$title", title, "Mira", 2001, listOf("Rope", "Crane"))
        }
        fullRebuild()
        whole = 0
        return database.query("SELECT id, title FROM albums").associate { a -> a["title"] as String to a["id"] }.toMutableMap()
    }

    /** Their discs became one album when they were tagged anew: the older set has it. */
    @Test fun test_two_sets_that_name_the_same_album() {
        for (change in listOf("genre", "ungroup")) {
            val ids = three()
            val first = albumsets.save(dictOf("title" to "One", "artist" to "Mira", "discs" to mutableListOf(dictOf("id" to ids["Pier"]), dictOf("id" to ids["Gull"]))))!!
            val second = albumsets.save(dictOf("title" to "Two", "artist" to "Mira", "discs" to mutableListOf(dictOf("id" to ids["Mole"]), dictOf("id" to ids["Fold"]))))!!
            val sids = listOf(first, second).associate { i -> i to albumsets.setIdOf(database.query("SELECT key FROM albums WHERE id = ?", i)[0]["key"] as String) }.toMutableMap()
            database.lock().hold {
                val c = database.conn()
                val gull = c.execute("SELECT disc_key FROM u.album_set_discs WHERE set_id = ? ORDER BY position DESC", sids[first]!!).fetchone()!![0]
                c.execute("INSERT INTO u.album_set_discs (set_id, disc_key, position, name, title) VALUES (?, ?, 3, '', 'Gull')", sids[second]!!, gull)
                c.commit()
            }
            fullRebuild()
            whole = 0
            if (change == "genre") {
                albumedits.save(second, dictOf("genre" to "Dub"))
                assertEqual(database.query("SELECT * FROM albums").associate { a -> a["title"] to a["track_count"] }.toMutableMap(), dictOf("One" to 4, "Two" to 4))
            } else {
                albumsets.ungroup(sids[first]!! as String)
                assertEqual(database.query("SELECT * FROM albums").associate { a -> a["title"] to a["track_count"] }.toMutableMap(), dictOf("Pier" to 2, "Two" to 6))
            }
            same(change)
        }
    }

    @Test fun test_a_correction_that_a_new_set_overtook() {
        val ids = three()
        val real = original(scanner, "rebuildAlbums")

        fun late(announce: Boolean, only: Any?): Any? {  // another page groups it right before the correction works it out
            patch(scanner, "rebuildAlbums", { a: Any?, o: Any? -> real(a, o) }) {
                albumsets.save(dictOf("title" to "Both", "artist" to "Mira", "discs" to mutableListOf(dictOf("id" to ids["Pier"]), dictOf("id" to ids["Gull"]))))
                return real(announce, only)
            }
        }

        patch(scanner, "rebuildAlbums", ::late) {
            albumedits.save(long(ids["Pier"]), dictOf("title" to "Jetty"))
        }
        assertEqual(database.query("SELECT * FROM albums").associate { a -> a["title"] to a["track_count"] }.toMutableMap(), dictOf("Both" to 4, "Mole" to 2, "Fold" to 2))
        same("overtaken")
    }

    @Test fun test_a_backup_brought_back_and_not_scanned_yet() {
        val ids = three()
        albumsets.save(dictOf("title" to "All", "artist" to "Mira", "discs" to listOf("Pier", "Gull", "Mole").map { t -> dictOf("id" to ids[t]) }))
        database.lock().hold {  // the library as it was before the set
            database.conn().execute("UPDATE u.album_sets SET ungrouped = 1")
            database.conn().commit()
        }
        fullRebuild()
        database.lock().hold {
            database.conn().execute("UPDATE u.album_sets SET ungrouped = 0")
            database.conn().commit()
            database.conn().execute("PRAGMA main.user_version = 0")
        }
        val fold = database.query("SELECT id FROM albums WHERE title = 'Fold'")[0]["id"]
        albumedits.save(long(fold), dictOf("year" to "1980"))
        assertEqual(whole, 1)
        assertEqual(database.query("SELECT * FROM albums").associate { a -> a["title"] to a["track_count"] }.toMutableMap(), dictOf("All" to 6, "Fold" to 2))
    }

    @Test fun test_genres_too_long_to_keep_can_be_shortened() {
        val ids = three()
        database.lock().hold {
            database.conn().execute("UPDATE tracks SET genre = ?", "Slow; ".repeat(80))
            database.conn().commit()
        }
        fullRebuild()
        albumsets.forget()
        val album = albumsets.save(dictOf("title" to "Both", "artist" to "Mira", "genre" to "Slow", "discs" to mutableListOf(dictOf("id" to ids["Pier"]), dictOf("id" to ids["Gull"]))))!!
        assertEqual(database.query("SELECT genre FROM albums WHERE id = ?", album)[0]["genre"], "Slow")
    }

    @Test fun test_the_whole_library_when_it_is_not_sure() {
        new()
        addAlbum("Mira/Pier", "Pier", "Mira", 2001, listOf("Rope"))
        addAlbum("Mira/Gull", "Gull", "Mira", 2002, listOf("Crane"))
        addAlbum("Kite/Fold", "Fold", "Kite", 2003, listOf("Cut"))
        fullRebuild()
        val ids = database.query("SELECT id, title FROM albums").associate { a -> a["title"] to a["id"] }.toMutableMap()
        val body = dictOf("title" to "Both", "artist" to "Mira", "discs" to mutableListOf(dictOf("id" to ids["Pier"]!!), dictOf("id" to ids["Gull"]!!)))
        addAlbum("Kite/New", "New", "Kite", 2004, listOf("Glue"))  // a scan found it and did not group it yet
        val album = albumsets.save(body)!!
        assertEqual(database.query("SELECT title FROM albums").map { a -> a["title"] }.toMutableSet(), mutableSetOf("Both", "Fold", "New"))
        database.lock().hold {  // read again with another title, and not grouped yet
            database.conn().execute("UPDATE tracks SET album = 'Ebb' WHERE folder = 'Mira/Gull'")
            database.conn().commit()
        }
        albumsets.ungroup(albumsets.setIdOf(database.query("SELECT key FROM albums WHERE id = ?", album)[0]["key"] as String))
        assertEqual(database.query("SELECT title FROM albums").map { a -> a["title"] }.toMutableSet(), mutableSetOf("Pier", "Ebb", "Fold", "New"))
        whole = 0
        same("after that")
    }
}
