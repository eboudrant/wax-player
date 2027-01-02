/** The grouping of the whole library, a part of its tracks at a time (scanner.rebuildAlbums), beside the way it was done before, with all of them at hand:
 * mixed libraries, changed again and again, give the same albums, numbers, keys and owner's data to the last column. */
package test_grouping

import base.*
import org.junit.Test
import server.*
import testing.*


/** As it was before, and as Python has it. Only to be compared with. */
object before {
    fun _around(c: sqlite3.Connection, only: Set<String>): List<Dict>? {
        if (scanner._groupingVersion() != scanner.GROUPING_VERSION || c.execute("SELECT 1 FROM tracks WHERE home_key = '' LIMIT 1").fetchone() != null) {
            return null  // an update or a backup brought back, and no scan since
        }
        c.execute("CREATE TEMP TABLE IF NOT EXISTS only_keys (key TEXT PRIMARY KEY)")
        c.execute("CREATE TEMP TABLE IF NOT EXISTS only_folders (folder TEXT PRIMARY KEY)")
        c.execute("DELETE FROM only_keys")
        c.execute("DELETE FROM only_folders")
        c.executemany("INSERT INTO only_keys VALUES (?)", only.map { k -> listOf(k) })
        val mine = c.execute("SELECT DISTINCT folder FROM tracks WHERE home_key IN (SELECT key FROM only_keys)").map { r -> r[0] as String }.toMutableSet()
        val units = mine.map { f -> scanner.albumFolder(f).first }.toMutableSet()
        val beside = units.map { u -> u.rpartition("/").first }.toMutableSet() - mutableSetOf("")
        val near = c.execute("SELECT DISTINCT folder FROM tracks").fetchall().mapNotNull { r ->
            val f = r[0] as String; val u = scanner.albumFolder(f).first; if ((u in units || u.rpartition("/").first in beside)) f else null }
        c.executemany("INSERT INTO only_folders VALUES (?)", (near + mine).toMutableSet().map { f -> listOf(f) })
        val order = "ORDER BY folder, disc_no, track_no, path"
        return c.execute("SELECT * FROM tracks WHERE folder IN (SELECT folder FROM only_folders) $order").map { r -> r.toDict() }
    }

    fun _laySets(c: sqlite3.Connection, groups: MutableMap<String, MutableList<Dict>>, others: Map<String, String>): Pair<Map<String, Dict>, List<Dict>> {
        val own: MutableMap<String, Dict> = mutableMapOf()
        val rows: MutableList<Dict> = mutableListOf()
        // the albums before the sets
        val home: Map<String, String> = (others + groups.entries.associate { (k, tracks) -> k to tracks[0].str("album_folder") }).toMutableMap()
        for (s in albumsets.load(c)) {
            val discs = s.list<Dict>("discs").filter { d -> d.str("disc_key") in groups }
            val order = s.dict("order")  // track path -> number
            if (discs.isEmpty()) {
                continue  // none of them in the library now: the set waits for them
            }
            val key = albumsets.setKey(s.str("id"))
            val tracks = mutableListOf<Dict>(); var number = 0
            for ((n_, d) in discs.withIndex()) {
                val n = n_ + 1
                val mine = groups.pop(d.str("disc_key"))
                val values = scanner._albumValues(mine)
                val ownDiscs = dictOf("merged" to int(truthy(s["order"])), "disc_count" to len(mine.map { t -> t["album_disc"] }.toMutableSet()))
                rows.add(dictOf("disc_key" to d["disc_key"], "album_key" to key,
                    "position" to (if (order.isNotEmpty()) n else number + 1), "name" to d["name"], *ownDiscs.pairs, *values.pairs))
                if (order.isNotEmpty()) {  // one disc: the numbers are the owner's
                    tracks += mine
                    continue
                }
                var last: Any? = null
                for (t in mine) {  // an album of several discs takes as many numbers
                    if (!eq(t["album_disc"], last)) {
                        val (last_, number_) = Pair(t["album_disc"], number + 1); last = last_; number = number_
                    }
                    t["album_disc"] = number; t["disc_name"] = d["name"] or { values["title"] }
                }
                tracks += mine
            }
            if (order.isNotEmpty()) {
                for (t in tracks) {
                    t["album_disc"] = 0; t["disc_name"] = ""; t["set_no"] = order[t.str("path")]
                }
                var new = order.values.maxOf { int(it) }
                for (t in tracks) {  // a file that came since: at the end
                    if (t["set_no"] == null) {
                        t["set_no"] = new + 1; new = t.int("set_no")
                    }
                }
                tracks.sortBy { t -> t.int("set_no") }
            }
            groups[key] = tracks
            own[key] = dictOf("title" to s["title"], "artist" to s["artist"], "folder" to scanner._setFolder(discs.map { d -> d.str("disc_key") }, home))
            if (truthy(s["year"])) {
                own[key]!!["year"] = s["year"]
            }
        }
        return Pair(own, rows)
    }

    fun rebuildAlbums(announce: Boolean = true, only: Set<String>? = null): Int {
        var only: Set<String>? = only

        val written = (listOf("album_id", "album_disc", "home_key", "home_disc", "disc_name", "set_no") + albumedits.TRACK_COLUMNS + listOf("edit_title"))
        val count: Int
        database.lock().hold {
            val c = database.conn()
            only = only?.let { albumsets.wholeSets(c, it) }
            var respelled: Map<String, String> = mapOf()
            var rows_: List<Dict>? = only?.let { _around(c, it) }
            if (rows_ == null) {
                if (scanner._groupingVersion() != scanner.GROUPING_VERSION) {
                    respelled = scanner._oneSpelling(c)
                }
                only = null; rows_ = c.execute("SELECT * FROM tracks ORDER BY folder, disc_no, track_no, path").map { r -> r.toDict() }
            }
            val rows: List<Dict> = rows_!!
            val stored = rows.associate { t -> t["id"] to written.map { f -> t.getValue(f) } }  // only what changes is written: every request waits meanwhile
            val albums = c.execute("SELECT * FROM albums").associate { r -> r.str("key") to r.toDict() }
            // the album each track had before, sets aside: a set is not a move
            val oldKeys = 
                c.execute("SELECT t.id, COALESCE(NULLIF(t.home_key, ''), a.key) FROM tracks t LEFT JOIN albums a ON a.id = t.album_id").
                    filter { r -> truthy(r[1]) }.associate { r -> r[0] to r[1] as String }
            val boxes = boxsets.mapping(c)
            val sideBySide = scanner._sameTitleDiscs(rows)
            val discSets = scanner._discFolderTitles(rows, scanner._untitledDiscsInSets(c))
            var groups: MutableMap<String, MutableList<Dict>> = mutableMapOf()
            for (t in rows) {
                val g = scanner.albumGroup(t.str("folder"), t.str("album")); var group = g[0] as String; var title = g[1] as String; var byParent = g[3] as Boolean
                val (unit, disc) = scanner.trackDisc(t)
                t["album_folder"] = unit
                t["album_artist"] = scanner.stripDisc(t.str("album_artist")).first
                t["disc_name"] = ""; t["set_no"] = null
                val box = boxes.get("${s(unit)}\u001f${s(disc)}")
                if (box != null) {  // one disc of a box set: the box is the album
                    t["disc_name"] = t["album"]
                    t["album"] = box["title"]; t["album_artist"] = box["artist"]; t["album_disc"] = box["position"]
                    groups.getOrPut("${s(box["parent"])}\u001f${box.str("title").casefold()}\u001fbox") { mutableListOf() }.add(t)
                    continue
                }
                t["album_disc"] = disc
                if (unit in discSets && scanner.albumFolder(t.str("folder")).second != 0) {
                    title = discSets.getValue(unit)  // a disc of a set in disc subfolders: the set's one title
                }
                t["album"] = title
                if (unit in sideBySide) {
                    group = unit.rpartition("/").first.split("/").map { p -> scanner.stripDisc(p).first }.joinToString("/"); byParent = true
                }
                var key = "$group\u001f${title.casefold()}"
                if (byParent) {  // discs of one album sit side by side: another artist's album of the same title stays apart
                    key += "\u001f${scanner._artistKey(t.str("album_artist"))}"
                }
                groups.getOrPut(key) { mutableListOf() }.add(t)
            }
            if (only != null) {
                groups = groups.filter { (k, _) -> k in only!! }.toMutableMap()
                val now = groups.entries.flatMap { (k, tracks) -> tracks.map { t -> t["id"] to k } }.toMap()
                if (!eq(now, c.execute("SELECT id, home_key FROM tracks WHERE home_key IN (SELECT key FROM only_keys)").associate { r -> r[0] to r[1] })) {
                    return rebuildAlbums(announce)
                }
            }
            // album key of an earlier scan -> the keys its tracks have now (merged or split)
            val moves: MutableMap<String, MutableSet<String>> = mutableMapOf()
            val trackKeys: MutableMap<String, String> = mutableMapOf()  // track path -> its new album key, for tracks that changed album
            for ((key, tracks) in groups) {
                if (tracks.any { t -> truthy(t["album_disc"]) }) {
                    for (t in tracks) {
                        t["album_disc"] = t["album_disc"] or { 1 }  // "Xen Cuts" next to "Xen Cuts - CD2": the first disc
                    }
                }
                tracks.sortWith(compareBy<Dict>({ t -> int(t["album_disc"]) }, { t -> t.int("track_no") }, { t -> t.str("path") }))
                for (t in tracks) {
                    t["home_key"] = key; t["home_disc"] = t["album_disc"]
                    val old = oldKeys[t["id"]]
                    if (old != null && old.isNotEmpty() && old != key) {
                        moves.getOrPut(old) { mutableSetOf() }.add(key)
                        trackKeys[t.str("path")] = key
                    }
                }
            }
            for ((old, key) in respelled) {
                moves.getOrPut(old) { mutableSetOf(key) }  // of an album that is gone, and may be found in another folder after this
            }
            val alive = groups.keys.toMutableSet()
            if (only == null) {
                albumedits.follow(c, moves, alive)
            }
            val edits = albumedits.load(c); val files: MutableMap<String, String> = mutableMapOf(); val titles = tracktitles.load(c)
            for ((key, tracks) in groups) {
                for (t in tracks) {
                    t.putAll(albumedits.TRACK_COLUMNS.associateWith { null })
                    val title = titles[t.str("path")]
                    t["edit_title"] = if (!eq(title, t["title"])) title else null
                }
                if (key in edits) {
                    val fromTags = scanner._albumValues(tracks)
                    files[key] = albumedits.fileValues(fromTags)
                    albumedits.lay(tracks, fromTags, edits.getValue(key))
                }
            }
            if (only == null) {
                albumsets.follow(c, moves, alive)
            }
            var others: MutableMap<String, String> = mutableMapOf()
            if (only != null) {
                others = albums.entries.filter { (k, _) -> albumsets.setIdOf(k).isEmpty() }.associate { (k, a) -> k to a.str("folder") }.toMutableMap()
                others.putAll(c.execute("SELECT disc_key, folder FROM set_discs").fetchall().associate { r -> r.str("disc_key") to r.str("folder") })
            }
            val (own, setRows) = _laySets(c, groups, others)
            val existing = c.execute("SELECT id, key FROM albums").associate { r -> r.str("key") to r.long("id") }
            val wasDisc = c.execute("SELECT disc_key, album_id AS id, ${scanner._KEPT} FROM set_discs").associate { r -> r.str("disc_key") to r.toDict() }
            scanner._storeSetDiscs(c, setRows, only)
            for ((key, tracks) in groups) {
                val values = dictOf(*scanner._albumValues(tracks).pairs, *(own[key] ?: dictOf()).pairs, "file_values" to (files[key] ?: ""))
                if (key in own && edits[key]?.containsKey("genre") == true) {  // a set: its genres are the only correction kept for it
                    values["file_values"] = albumedits.fileValues(values)
                    values["genre"] = edits.getValue(key)["genre"]
                }
                val albumId: Any?
                if (key in existing) {
                    if (values.any { (k, v) -> !eq(albums.getValue(key).getValue(k), v) }) {
                        // SQL is safe here: column names are the fixed keys of `values` built above, values are bound parameters
                        c.execute("UPDATE albums SET ${values.keys.map { k -> "$k=?" }.joinToString(", ")} WHERE id=?",
                            *values.values.toTypedArray(), existing[key])
                    }
                    albumId = existing[key]
                } else {
                    if (key in wasDisc) {  // out of a set: the cover it had, and its id if it is free
                        values.putAll(wasDisc.getValue(key).filter { (k, _) -> k != "disc_key" })
                        if (!truthy(values["id"]) || existing.values.any { eq(it, values["id"]) }) {
                            values.pop("id")
                        }
                    }
                    val sql = "INSERT INTO albums (key, ${", ".join(values.keys)}) VALUES (?, ${", ".join(List(len(values)) { "?" })})"
                    val cur = c.execute(sql, key, *values.values.toTypedArray())
                    albumId = cur.lastrowid
                }
                c.executemany(
                    // SQL is safe here: the column names are constants
                    "UPDATE tracks SET ${written.map { f -> "${s(f)}=?" }.joinToString(", ")} WHERE id=?",
                    tracks.mapNotNull { t -> val now = (listOf<Any?>(albumId) + written.cut(1).map { f -> t.getValue(f) });
                        if (!eq(now, stored[t["id"]])) (now + listOf(t["id"])) else null },
                )
            }
            if (only == null) {
                c.executemany("DELETE FROM albums WHERE key=?", existing.keys.filter { k -> k !in groups }.map { k -> listOf(k) })
                val same = moves.filter { (old, news) -> len(news) == 1 && scanner._sameAlbum(old, news.first()) }.map { (old, _) -> old }.toMutableSet()
                for (old in same - alive) {
                    val new: String
                    if (tags.nfc(old) == tags.nfc(
                        moves.getValue(old).first().also { new = it })) {  // the same tracks, or measured again as their number is another
                        c.execute("UPDATE OR IGNORE u.album_loudness SET album_key = ? WHERE album_key = ?", new, old)
                    }
                }
                userdata.moveAlbumKeys(c, moves.filter { (old, _) -> old in same }, trackKeys, alive = alive, sameAlbum = true)
                userdata.moveAlbumKeys(c, moves.filter { (old, _) -> old !in same }, trackKeys, alive = alive)
                c.execute("PRAGMA main.user_version = ${scanner.GROUPING_VERSION}")  // a constant, not input
            } else {  // the albums that these tracks were in, and are no more
                val had = groups.values.flatMap { tracks -> tracks.map { t -> stored.getValue(t["id"])[0] } }.toMutableSet()
                c.executemany("DELETE FROM albums WHERE id=?", existing.filter { (k, i) -> had.any { eq(it, i) } && k !in groups }.map { (_, i) -> listOf(i) })
            }
            count = int(c.execute("SELECT COUNT(*) FROM albums").fetchone()!![0])
            c.commit()
            scanner._regrouped += 1
        }
        if (announce) {
            scanner.albumsChanged()
        }
        return count
    }
}


class GroupingTest : TestCase() {
    lateinit var root: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        val p = patcher(time, "time", { -> 1_800_000_000.0 })  // the same in both
        p.start()
        addCleanup { p.stop() }
    }

    fun open(name: String): sqlite3.Connection {
        (root / name).mkdir(existOk = true)
        val c = database.connect(root / name / "library.db", root / name / "user.db")
        c.executescript(covers.COVERS_SCHEMA)
        return c
    }

    /** Every table of both databases, to the last column. */
    fun everything(c: sqlite3.Connection): Map<String, List<List<Any?>>> {
        val out = mutableMapOf<String, List<List<Any?>>>()
        for (db in listOf("main", "u")) {
            for (t in c.execute("SELECT name FROM $db.sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '%fts%' ORDER BY name").fetchall().map { it[0] as String }) {
                if (t !in listOf("this_library", "this_server")) {
                    out["$db.$t"] = c.execute("SELECT * FROM $db.$t").fetchall().map { r -> r.toList() }.sortedBy { repr(it) }
                }
            }
        }
        return out
    }

    val ARTISTS = listOf("Mira", "The Gulls", "Various", "")
    val ALBUMS = listOf("Pier", "Pier (Disc 1)", "Pier (Disc 2)", "Mole", "Mole CD2", "Été", "Disc 1", "")

    fun track(rnd: random.Random): Map<String, Any?> {
        val album = rnd.choice(ALBUMS); val artist = rnd.choice(ARTISTS)
        return mapOf("title" to rnd.choice(listOf("Low Tide", "Track 1", "Foghorn", "")), "artist" to artist, "album" to album, "album_artist" to rnd.choice(listOf(artist, "", "Mira")),
            "track_no" to rnd.randint(0, 4), "disc_no" to rnd.choice(listOf(0, 0, 1, 2, 3)), "year" to rnd.choice(listOf(0, 1999, 2004)), "genre" to rnd.choice(listOf("", "Dub", "Jazz")),
            "duration" to rnd.choice(listOf(60.5, 181.25)), "codec" to rnd.choice(listOf("flac", "mp3")), "sample_rate" to 44100, "bits" to rnd.choice(listOf(0, 16, 24)), "mtime" to rnd.randint(1, 9).toDouble(), "size" to rnd.randint(1, 9))
    }

    /** The same change in each library: new files, files gone, tagged anew, moved, sets, corrections, box sets. */
    fun change(c: sqlite3.Connection, rnd: random.Random, round: Int) {
        val folders = listOf("A/Pier", "A/Pier/CD1", "A/Pier/CD2", "A/Mole", "A/Mole 2", "B/Box/One", "B/Box/Two", "B/Box/Three", "C", "@two/Été", "D/Pier (Disc 1)", "D/Pier (Disc 2)")
        for (n in 0 until (if (round == 0) 40 else 6)) {
            val t = track(rnd); val folder = rnd.choice(folders); val path = "$folder/$round-$n.flac"
            c.execute("INSERT OR IGNORE INTO tracks (path, folder, ${t.keys.joinToString(", ")}) VALUES (?, ?, ${t.keys.joinToString(", ") { "?" }})", path, folder, *t.values.toTypedArray())
        }
        val paths = c.execute("SELECT path FROM tracks ORDER BY id").fetchall().map { it[0] as String }
        for (n in 0 until 4) {
            val t = track(rnd)
            c.execute("UPDATE tracks SET ${t.keys.joinToString(", ") { "$it = ?" }} WHERE path = ?", *t.values.toTypedArray(), rnd.choice(paths))
        }
        for (n in 0 until 3) {
            c.execute("DELETE FROM tracks WHERE path = ?", rnd.choice(paths))
        }
        val keys = c.execute("SELECT DISTINCT home_key FROM tracks WHERE home_key != '' ORDER BY 1").fetchall().map { it[0] as String }
        if (keys.isNotEmpty()) {
            val key = rnd.choice(keys)
            c.execute("INSERT OR REPLACE INTO u.album_edits VALUES (?, ?, ?, ?)", key, rnd.choice(listOf("title", "artist", "genre")), rnd.choice(listOf("Corrected", "Mira")), round.toDouble())
            c.execute("INSERT OR IGNORE INTO u.likes (kind, key, created) VALUES ('album', ?, ?)", rnd.choice(keys), round.toDouble())
            c.execute("INSERT OR IGNORE INTO u.album_covers (album_key, digest, source, url, chosen_at) VALUES (?, 'abc', 'files', '', 1)", rnd.choice(keys))
            c.execute("INSERT OR REPLACE INTO u.track_edits VALUES (?, 'Another title', 'x', 1)", rnd.choice(paths))
            if (rnd.random() < 0.6) {  // a set; two of them may name the same album
                val id = "s$round"
                c.execute("INSERT OR IGNORE INTO u.album_sets (id, title, artist, created) VALUES (?, ?, 'Mira', ?)", id, "Set $round", round.toDouble())
                for ((i, k) in rnd.sample(keys, minOf(len(keys), 3)).withIndex()) {
                    c.execute("INSERT OR IGNORE INTO u.album_set_discs VALUES (?, ?, ?, ?, 'T')", id, k, i + 1, rnd.choice(listOf("", "Side $i")))
                }
                if (rnd.random() < 0.4) {  // made one disc
                    for ((i, p) in rnd.sample(paths, 5).withIndex()) {
                        c.execute("INSERT OR IGNORE INTO u.album_set_tracks VALUES (?, ?, ?)", id, p, i + 1)
                    }
                }
            }
        }
        if (rnd.random() < 0.3) {
            val discs = json.dumps(dictOf("B/Box/One\u001f0" to 1, "B/Box/Two\u001f0" to 2, "B/Box/Three\u001f1" to 3))
            c.execute("INSERT OR REPLACE INTO u.box_sets (parent, signature, status, title, artist, discs, fetched_at) VALUES ('B/Box', '[]', 'found', 'The Box', 'Mira', ?, 1)", discs)
        }
        c.commit()
    }

    fun compare(seeds: IntRange, atOnce: Int) {
        for (seed in seeds) {
            patch(scanner, "TRACKS_AT_ONCE", atOnce) {
                for (round in 0 until 5) {
                    val said = listOf("old", "new").map { way ->
                        val c = open("$way-$seed")
                        change(c, random.Random(seed * 100L + round), round)
                        val only = if (round % 2 == 1) setOf(c.execute("SELECT home_key FROM tracks WHERE home_key != '' ORDER BY home_key LIMIT 1").fetchone()?.get(0) as? String ?: "x") else null
                        val count = if (way == "old") before.rebuildAlbums(only = only) else scanner.rebuildAlbums(only = only)
                        Pair(count, everything(c))
                    }
                    assertEqual(said[1].first, said[0].first, Pair(seed, round))
                    for ((table, rows) in said[0].second) {
                        assertEqual(said[1].second[table], rows, Triple(seed, round, table))
                    }
                }
            }
        }
    }

    /** It fails at each album in turn, most of them when others are written already: nothing of it stays, and the next time all are grouped. */
    @Test fun test_one_that_fails_half_way_changes_nothing() {
        var afterWrites = 0
        patch(scanner, "TRACKS_AT_ONCE", 3) {
            for (seed in 60 until 64) {
                val c = open("old-$seed")
                for (round in 0 until 3) {  // sets and corrections are there from the second time on
                    change(c, random.Random(seed * 100L + round), round)
                    before.rebuildAlbums()
                }
                change(c, random.Random(seed * 100L + 3), 3)
                val asItWas = everything(c)
                assertTrue(asItWas.getValue("u.album_edits").isNotEmpty() && asItWas.getValue("u.album_sets").isNotEmpty(), seed)
                val real = original(scanner, "_albumValues")
                var at = 1
                while (true) {
                    var calls = 0; var written = 0; var failed = false

                    fun fails(tracks: Any?): Any? {
                        calls += 1
                        if (calls == at) {
                            throw OSError("no room")
                        }
                        return real(tracks)
                    }

                    c.setTraceCallback { sql -> if (sql.startsWith("UPDATE tracks SET") || sql.startsWith("INSERT INTO albums")) written += 1 }
                    try {
                        patch(scanner, "_albumValues", ::fails) { scanner.rebuildAlbums() }
                    } catch (e: OSError) {
                        failed = true
                    } finally {
                        c.setTraceCallback(null)
                    }
                    if (!failed) {
                        break  // one more than there are: it went through
                    }
                    afterWrites += if (written > 0) 1 else 0
                    assertEqual(everything(c), asItWas, Pair(seed, at))
                    at += 1
                }
                assertTrue(at > 5, at)
                val now = everything(c)
                val other = open("other-$seed")
                for (round in 0 until 4) {
                    change(other, random.Random(seed * 100L + round), round)
                    before.rebuildAlbums()
                }
                assertEqual(everything(other), now, seed)
            }
        }
        assertTrue(afterWrites > 20, afterWrites)
    }

    @Test fun test_the_same_albums_a_few_tracks_at_a_time() = compare(0 until 25, 3)

    @Test fun test_the_same_albums_one_at_a_time() = compare(25 until 35, 1)

    @Test fun test_the_same_albums_all_at_once() = compare(35 until 50, 2000)
}
