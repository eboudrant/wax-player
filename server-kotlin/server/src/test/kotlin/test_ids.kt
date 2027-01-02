/** Ids of tracks and albums: never given to other music, also in a library made by an earlier version. */
package test_ids

import base.*
import org.junit.Test
import server.*
import test_albumsets.SetsCase
import test_albumsets.addAlbum
import testing.*

fun removeAlbum(folder: Any?) {
    database.conn().execute("DELETE FROM tracks WHERE folder = ?", folder)
    database.conn().commit()
    scanner.rebuildAlbums()
}


/** The library as an earlier version made it: the same rows, ids that are used again. */
fun asBefore(path: Any?) {
    val c = sqlite3.connect(str(path))
    c.execute("DROP VIEW tracks_shown")
    for (t in listOf("tracks", "albums")) {
        val sql = c.execute("SELECT sql FROM sqlite_master WHERE name = ?", t).fetchone()[0]
        val indexes = c.execute("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL", t).map { r -> r[0] }
        c.execute((sql as String).replace(" AUTOINCREMENT", "").replaceFirst(t, "${t}_old"))
        c.execute("INSERT INTO ${t}_old SELECT * FROM $t")
        c.execute("DROP TABLE $t")
        c.execute("ALTER TABLE ${t}_old RENAME TO $t")
        for (i in indexes) {
            c.execute(i as String)
        }
    }
    c.executescript(database.SEARCH_SCHEMA)
    c.commit()
    c.close()
}


class IdsTest : SetsCase() {
    override fun setUp() {
        super.setUp()
        addCleanup { { database.conn().close() }() }
    }

    fun rows(): Any? {
        val c = database.conn()
        return listOf("tracks", "albums", "set_discs").associate { t -> t to c.execute("SELECT * FROM $t ORDER BY 1").map { r -> r.toList() } }.toMutableMap()
    }

    fun indexes(): Any? {
        return database.conn().execute("SELECT name FROM main.sqlite_master WHERE type = 'index' AND sql IS NOT NULL").map { r -> r[0] }.toMutableSet()
    }

    fun reopen() {
        database.connect(root / "library.db", root / "user.db")
    }

    fun makeOld() {
        database.conn().commit()
        database.conn().execute("PRAGMA wal_checkpoint(TRUNCATE)")
        asBefore(root / "library.db")
        assertNotIn("AUTOINCREMENT", sql("tracks") + sql("albums"))
    }

    fun sql(table: Any?): Any? {
        val c = sqlite3.connect(str(root / "library.db"))
        try {
            return c.execute("SELECT sql FROM sqlite_master WHERE name = ?", table).fetchone()[0]
        } finally {
            c.close()
        }
    }

    /** The newest album removed, another added: other ids, and a queue that does not turn into it. */
    fun checkNewIds() {
        addAlbum("Last/One", "Last one", "Zed", 2022, listOf("Gone"))
        scanner.rebuildAlbums()
        val album = id("Last one"); val track = this.track("Gone")
        val p = player.Player(queueFile = root / "queue.json", poll = false)
        p.queue = player._entries(longs(listOf(track))).toMutableList()
        assertEqual(p.queueView()["items"].map { i -> i["title"] }, listOf("Gone"))
        removeAlbum("Last/One")
        addAlbum("Next/One", "Next one", "Zed", 2023, listOf("Other"))
        scanner.rebuildAlbums()
        assertGreater(id("Next one"), album)
        assertGreater(this.track("Other"), track)
        assertIsNone(database.getAlbum(long(album)))
        assertEqual(p.queueView()["items"], listOf<Any?>())
    }

    @Test fun test_a_removed_id_is_not_given_again() {
        checkNewIds()
    }

    @Test fun test_an_older_library_keeps_every_row_and_id() {
        group()
        val before = rows(); val indexes = this.indexes()
        database.rebuildSearchIndex()
        val found = database.searchTracks("Dawn")
        makeOld()
        reopen()
        assertEqual(rows(), before)
        assertEqual(this.indexes(), indexes)
        assertEqual(database.searchTracks("Dawn"), found)
        assertIn("AUTOINCREMENT", sql("tracks"))
        assertIn("AUTOINCREMENT", sql("albums"))
        checkNewIds()
    }

    @Test fun test_only_once() {
        makeOld()
        reopen()
        val changes = mutableListOf<Any?>()
        database.conn().setTraceCallback { s -> changes.add(s) }
        database._neverReuseIds(database.conn())
        database.conn().setTraceCallback(null)
        assertEqual(changes.filter { s -> !(s as String).startsWith("SELECT") }, listOf<Any?>())
    }

    @Test fun test_stopped_halfway_nothing_changed() {
        makeOld()
        val c = sqlite3.connect(str(root / "library.db"))
        addCleanup { c.close() }
        val before = Pair(c.execute("SELECT type, name, sql FROM sqlite_master ORDER BY name").fetchall(), c.execute("SELECT * FROM tracks").fetchall())
        // stopped as the second table is made: the first one is already changed
        c.setAuthorizer({ what, name, _, _, _ -> if (what == sqlite3.SQLITE_CREATE_TABLE && name == "albums_new") sqlite3.SQLITE_DENY else sqlite3.SQLITE_OK })
        assertRaises<sqlite3.DatabaseError> {
            database._neverReuseIds(c)
        }
        c.setAuthorizer(null)
        assertEqual(
            Pair(c.execute("SELECT type, name, sql FROM sqlite_master ORDER BY name").fetchall(), c.execute("SELECT * FROM tracks").fetchall()), before,
        )
        c.close()
        reopen()
        assertIn("AUTOINCREMENT", sql("albums"))
    }

    /** The newest album goes into a set, then the library is converted: a new album does not take its id, and it has it again after. */
    @Test fun test_an_album_in_a_set_keeps_its_id() {
        addAlbum("Last/One", "Last one", "Zed", 2022, listOf("Gone"))
        scanner.rebuildAlbums()
        val inside = id("Last one")
        group(Pair("ORBITS: First Light", "Last one"))
        database.conn().execute("DELETE FROM albums WHERE id > ?", inside)  // the set's own row, made again by the next grouping
        makeOld()
        reopen()
        scanner.rebuildAlbums()
        addAlbum("Next/One", "Next one", "Zed", 2023, listOf("Other"))
        scanner.rebuildAlbums()
        assertNotEqual(id("Next one"), inside)
        val sid = database.query("SELECT id FROM u.album_sets")[0]["id"]
        albumsets.ungroup(sid as String)
        assertEqual(id("Last one"), inside)
    }
}
