package base

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected lines are what Python's `sqlite3` answers to the same steps. */
class Sqlite3Test {
    private val folder: File = Files.createTempDirectory("sqlite").toFile().apply { deleteOnExit() }
    private val user = File(folder, "user.db").path

    private fun open(name: String = "library.db"): sqlite3.Connection {
        val c = sqlite3.connect(File(folder, name).path)
        c.createFunction("name_order", 1, ::nameOrder, deterministic = true)
        c.createFunction("fails", 1, { _: Int -> 1 / 0 })
        c.createFunction("two", 2, { a: String, b: Int -> a + b })
        c.createFunction("none", 0, { null })
        return c
    }

    private fun nameOrder(name: String?): String? =
        if (name.isNullOrEmpty()) null else java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase()

    private fun say(c: sqlite3.Connection, step: () -> String): String {
        val out =
            try {
                step()
            } catch (e: sqlite3.Error) {
                "${e::class.simpleName}: ${e.message}"
            }
        return "$out | " + if (c.inTransaction) "True" else "False"
    }

    private fun seen(cursor: sqlite3.Cursor): String {
        val rows = cursor.fetchall().map { it.toList() }
        return "${repr(rows)} ${cursor.rowcount} ${repr(cursor.lastrowid)} ${repr(cursor.description?.map { it[0] })}"
    }

    private fun one(c: sqlite3.Connection, sql: String, vararg args: Any?) = say(c) { seen(c.execute(sql, *args)) }

    private fun many(c: sqlite3.Connection, sql: String, sets: List<List<Any?>>) = say(c) { seen(c.executemany(sql, sets)) }

    private fun script(c: sqlite3.Connection, sql: String) = say(c) { c.executescript(sql); "" }

    private fun commit(c: sqlite3.Connection) = say(c) { c.commit(); "" }

    private fun rollback(c: sqlite3.Connection) = say(c) { c.rollback(); "" }

    @Test fun answersAsPython() {
        val c = open()
        val expected = listOf(
            "[['wal']] -1 0 ['journal_mode'] | False",
            " | False",
            "[] -1 10 None | False",
            "[['wal']] -1 10 ['journal_mode'] | False",
            " | False",
            "[] -1 10 None | False",
            "[[1]] -1 10 ['1'] | False",
            "[] 1 1 None | True",
            "[] 1 2 None | True",
            "[[1, 'k1', '\u00c9mile Road', 'The Lanterns', 2001, 2400.5, b'\\x00\\x01\\xff'], [2, 'k2', 'Volume 2', 'Ada \ud83d\ude00', 0, 10.0, None]] -1 2 ['id', 'key', 'title', 'artist', 'year', 'duration', 'cover'] | True",
            " | False",
            "[] 3 None None | True",
            " | False",
            "[[0]] -1 3 ['count(*)'] | False",
            "[] 2 None None | True",
            "[] 1 0 None | True",
            " | False",
            "[[1, 'Digital Rain']] -1 0 ['rowid', 'title'] | False",
            "[[2]] -1 0 ['rowid'] | False",
            "OperationalError: unterminated string | False",
            "[['b/1.flac'], ['a/1.flac']] -1 0 ['path'] | False",
            "[['Volume 2'], ['\u00c9mile Road']] -1 0 ['title'] | False",
            "[['emile road', None, 3], ['volume 2', None, None]] -1 0 ['n', 'e', 'length(cover)'] | False",
            "[] 1 1 None | True",
            "[] 1 1 None | True",
            "IntegrityError: CHECK constraint failed: n > 0 | True",
            "IntegrityError: UNIQUE constraint failed: albums.key | True",
            "IntegrityError: NOT NULL constraint failed: albums.artist | True",
            "[['a/1.flac', 2]] -1 1 ['path', 'n'] | True",
            "[] 1 1 None | True",
            "[] -1 1 ['id', 'path', 'n'] | True",
            " | False",
            "[] 2 1 None | True",
            " | False",
            "[[1]] -1 1 ['1'] | False",
            "[] -1 1 None | True",
            "[] 0 1 None | True",
            "[] -1 1 None | False",
            " | False",
            " | False",
            "[] -1 1 None | False",
            "[[9223372036854775807, -2147483649, 2147483647, 1.5, 'aA', b'', '', None, inf]] -1 1 ['9223372036854775807', '-2147483649', '2147483647', '1.5', \"'a' || x'41'\", \"x''\", \"''\", 'NULL', '1e400'] | False",
            "[[1, 1099511627776, 'real']] -1 1 ['?', '?', 'typeof(?)'] | False",
            "ProgrammingError: Incorrect number of bindings supplied. The current statement uses 1, and there are 0 supplied. | False",
            "ProgrammingError: Incorrect number of bindings supplied. The current statement uses 1, and there are 2 supplied. | False",
            "ProgrammingError: You can only execute one statement at a time. | False",
            "[[';']] -1 1 [\"';'\"] | False",
            "[] -1 None None | False",
            "OperationalError: near \"SELEC\": syntax error | False",
            "OperationalError: near \"nothing\": syntax error | False",
            "OperationalError: no such column: nope | False",
            "ProgrammingError: executemany() can only execute DML statements. | False",
            "OperationalError: malformed JSON | False",
            "OperationalError: user-defined function raised exception | False",
            "[['a2', None]] -1 1 [\"two('a', 2)\", 'none()'] | False",
            "[] -1 1 None | True",
            "[] -1 1 None | False",
            "[] 1 7 None | True",
            " | False",
            "[] 0 7 None | True",
            " | True",
            " | False",
            "[['albums', 7]] -1 7 ['name', 'seq'] | False",
            "[['table', 'albums'], ['index', 'sqlite_autoindex_albums_1'], ['index', 'sqlite_autoindex_tracks_1'], ['table', 'sqlite_sequence'], ['table', 'tracks'], ['index', 'tracks_album'], ['table', 'tracks_fts'], ['table', 'tracks_fts_config'], ['table', 'tracks_fts_data'], ['table', 'tracks_fts_docsize'], ['table', 'tracks_fts_idx'], ['view', 'tracks_shown']] -1 7 ['type', 'name'] | False",
        )
        val said = listOf<() -> String>(
            { one(c, "PRAGMA journal_mode=WAL") },
            { script(c, "\nCREATE TABLE IF NOT EXISTS albums (id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT NOT NULL UNIQUE, title TEXT NOT NULL, artist TEXT NOT NULL,\n    year INTEGER NOT NULL DEFAULT 0, duration REAL NOT NULL DEFAULT 0, cover BLOB);\nCREATE TABLE IF NOT EXISTS tracks (id INTEGER PRIMARY KEY, album_id INTEGER NOT NULL, path TEXT NOT NULL UNIQUE, title TEXT NOT NULL,\n    artist TEXT NOT NULL, album TEXT NOT NULL, album_artist TEXT NOT NULL, edit_title TEXT);\nCREATE INDEX IF NOT EXISTS tracks_album ON tracks(album_id);\nCREATE VIEW IF NOT EXISTS tracks_shown AS SELECT id, COALESCE(edit_title, title) AS title, artist, album, album_artist FROM tracks;\nCREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(title, artist, album, album_artist, content='tracks_shown', content_rowid='id',\n    tokenize='unicode61 remove_diacritics 2');\n") },
            { one(c, "ATTACH DATABASE ? AS u", user) },
            { one(c, "PRAGMA u.journal_mode=WAL") },
            { script(c, "CREATE TABLE IF NOT EXISTS u.likes (path TEXT PRIMARY KEY, at REAL NOT NULL); CREATE TABLE IF NOT EXISTS u.plays (id INTEGER PRIMARY KEY, path TEXT, n INTEGER CHECK (n > 0));") },
            { one(c, "CREATE TRIGGER IF NOT EXISTS u.gone AFTER DELETE ON likes BEGIN DELETE FROM plays WHERE path = old.path; END") },
            { one(c, "SELECT 1") },
            { one(c, "INSERT INTO albums (key, title, artist, year, duration, cover) VALUES (?, ?, ?, ?, ?, ?)", "k1", "\u00c9mile Road", "The Lanterns", 2001, 2400.5, byteArrayOf((0).toByte(), (1).toByte(), (255).toByte())) },
            { one(c, "INSERT INTO albums (key, title, artist, year, duration, cover) VALUES (?, ?, ?, ?, ?, ?)", "k2", "Volume 2", "Ada \ud83d\ude00", 0, 10, null) },
            { one(c, "SELECT * FROM albums ORDER BY id") },
            { commit(c) },
            { many(c, "INSERT INTO tracks (album_id, path, title, artist, album, album_artist) VALUES (?, ?, ?, ?, ?, ?)", listOf(listOf(1, "a/1.flac", "Digital Rain", "The Lanterns", "\u00c9mile Road", "The Lanterns"), listOf(1, "a/2.flac", "Slow Tide", "The Lanterns", "\u00c9mile Road", "The Lanterns"), listOf(2, "b/1.flac", "\u00c9t\u00e9", "Ada", "Volume 2", "Ada"))) },
            { rollback(c) },
            { one(c, "SELECT count(*) FROM tracks") },
            { many(c, "INSERT INTO tracks (album_id, path, title, artist, album, album_artist) VALUES (?, ?, ?, ?, ?, ?)", listOf(listOf(1, "a/1.flac", "Digital Rain", "The Lanterns", "\u00c9mile Road", "The Lanterns"), listOf(2, "b/1.flac", "\u00c9t\u00e9", "Ada", "Volume 2", "Ada"))) },
            { one(c, "INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')") },
            { commit(c) },
            { one(c, "SELECT rowid, title FROM tracks_fts WHERE tracks_fts MATCH ? ORDER BY rank", "\"digi\"* \"lant\"*") },
            { one(c, "SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?", "ete") },
            { one(c, "SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH ?", "\"") },
            { one(c, "SELECT t.path FROM json_each(?) j CROSS JOIN tracks t ON t.id = j.value", "[2, 1]") },
            { one(c, "SELECT title FROM albums ORDER BY title IN (SELECT value FROM json_each(?)) DESC, name_order(title)", "[\"Volume 2\"]") },
            { one(c, "SELECT name_order(title) AS n, name_order('') AS e, length(cover) FROM albums") },
            { one(c, "INSERT OR REPLACE INTO u.likes VALUES (?, ?)", "a/1.flac", 5.0) },
            { one(c, "INSERT INTO u.plays (path, n) VALUES (?, ?)", "a/1.flac", 2) },
            { one(c, "INSERT INTO u.plays (path, n) VALUES (?, ?)", "a/1.flac", 0) },
            { one(c, "INSERT INTO albums (key, title, artist) VALUES ('k1', 'x', 'y')") },
            { one(c, "INSERT INTO albums (key, title) VALUES ('k9', 'x')") },
            { one(c, "SELECT l.path, p.n FROM u.likes l JOIN u.plays p USING (path)") },
            { one(c, "DELETE FROM u.likes WHERE path = ?", "a/1.flac") },
            { one(c, "SELECT * FROM plays") },
            { commit(c) },
            { one(c, "  -- a note\n  update albums SET year = year + 1") },
            { rollback(c) },
            { one(c, "WITH x AS (SELECT 1) SELECT * FROM x") },
            { one(c, "BEGIN IMMEDIATE") },
            { one(c, "UPDATE albums SET year = ? WHERE id = ?", 1999, 99) },
            { one(c, "ROLLBACK") },
            { commit(c) },
            { rollback(c) },
            { one(c, "ALTER TABLE albums ADD COLUMN extra TEXT NOT NULL DEFAULT ''") },
            { one(c, "SELECT 9223372036854775807, -2147483649, 2147483647, 1.5, 'a' || x'41', x'', '', NULL, 1e400") },
            { one(c, "SELECT ?, ?, typeof(?)", true, 1099511627776L, 2.0) },
            { one(c, "SELECT ?") },
            { one(c, "SELECT ?", 1, 2) },
            { one(c, "SELECT 1; SELECT 2") },
            { one(c, "SELECT ';' ;  -- done") },
            { one(c, "") },
            { one(c, "SELEC 1") },
            { one(c, "SELECT * FROM nothing") },
            { one(c, "SELECT nope FROM albums") },
            { many(c, "SELECT ?", listOf(listOf(1))) },
            { one(c, "SELECT json_extract('{', '\$')") },
            { one(c, "SELECT fails(1)") },
            { one(c, "SELECT two('a', 2), none()") },
            { one(c, "SAVEPOINT s") },
            { one(c, "RELEASE s") },
            { one(c, "REPLACE INTO albums (id, key, title, artist) VALUES (7, 'k7', 't', 'a')") },
            { commit(c) },
            { one(c, "DELETE FROM albums WHERE id > ?", 100) },
            { script(c, "SELECT 1; BEGIN") },
            { commit(c) },
            { one(c, "SELECT name, seq FROM sqlite_sequence") },
            { one(c, "SELECT type, name FROM sqlite_master ORDER BY name") },
        )
        for ((n, step) in said.withIndex()) assertEquals("step $n", expected[n], step())
        c.close()
    }

    @Test fun rowsByNameAndNumber() {
        val c = sqlite3.connect(":memory:")
        c.rowFactory = sqlite3.Row
        val row = c.execute("SELECT 1 AS id, 'x' AS Name, 2.5 AS id").fetchone()!!
        assertEquals(1, row["ID"])
        assertEquals("x", row["name"])
        assertEquals(2.5, row[2])
        assertEquals(2.5, row[-1])
        assertEquals(listOf("id", "Name"), row.keys.toList())
        assertEquals(mapOf("id" to 1, "Name" to "x"), row.toDict())
        assertEquals(listOf(1, "x", 2.5), row.toList())
        val (id, name) = row
        assertEquals(1 to "x", id to name)
        assertEquals("No item with that key", runCatching { row["no"] }.exceptionOrNull()?.message)
        assertEquals(listOf(1, 2), c.execute("SELECT 1 UNION SELECT 2").map { it[0] })
        val cursor = c.execute("SELECT 1 UNION SELECT 2 UNION SELECT 3")
        assertEquals(listOf(1, 2), cursor.fetchmany(2).map { it[0] })
        assertEquals(3, cursor.fetchone()!![0])
        assertEquals(null, cursor.fetchone())
        c.close()
        c.close()
        assertEquals("Cannot operate on a closed database.", runCatching { c.execute("SELECT 1") }.exceptionOrNull()?.message)
        assertTrue(runCatching { c.commit() }.exceptionOrNull() is sqlite3.ProgrammingError)
    }

    @Test fun backsUpBothDatabases() {
        val c = open()
        c.execute("ATTACH DATABASE ? AS u", user)
        c.executescript("CREATE TABLE a (x); CREATE TABLE u.b (y); INSERT INTO a VALUES (1); INSERT INTO u.b VALUES (2)")
        for ((name, source) in listOf("copy.db" to "main", "usercopy.db" to "u")) {
            val to = sqlite3.connect(File(folder, name).path)
            c.backup(to, name = source)
            to.close()
        }
        assertEquals(1, sqlite3.connect(File(folder, "copy.db").path).execute("SELECT x FROM a").fetchone()!![0])
        assertEquals(2, sqlite3.connect(File(folder, "usercopy.db").path).execute("SELECT y FROM b").fetchone()!![0])
        assertEquals(2, c.totalChanges)
    }

    @Test fun readsWhileAnotherWritesAndWaits() {
        val a = open("two.db")
        a.execute("PRAGMA journal_mode=WAL")
        a.execute("CREATE TABLE t (x)")
        a.execute("INSERT INTO t VALUES (1)")
        val b = sqlite3.connect(File(folder, "two.db").path, timeout = 0.05)
        assertEquals(0, b.execute("SELECT count(*) FROM t").fetchone()!![0])
        val busy = runCatching { b.execute("INSERT INTO t VALUES (2)") }.exceptionOrNull()
        assertTrue(busy is sqlite3.OperationalError)
        assertEquals("database is locked", busy!!.message)
        a.commit()
        assertEquals(1, b.execute("SELECT count(*) FROM t").fetchone()!![0])
        b.rollback()
        a.close()
        b.close()
    }

    @Test fun stopsLongWorkAndRefusesATable() {
        val c = open()
        var asked = 0
        c.setProgressHandler({ asked++ }, 1000)
        val forever = "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n) SELECT count(*) FROM n"
        assertEquals("interrupted", (runCatching { c.execute(forever) }.exceptionOrNull() as sqlite3.OperationalError).message)
        c.setProgressHandler(null, 0)
        c.setAuthorizer { what, name, _, _, _ -> if (what == sqlite3.SQLITE_CREATE_TABLE && name == "albums_new") sqlite3.SQLITE_DENY else sqlite3.SQLITE_OK }
        c.execute("CREATE TABLE albums (x)")
        assertEquals("not authorized", (runCatching { c.execute("CREATE TABLE albums_new (x)") }.exceptionOrNull() as sqlite3.DatabaseError).message)
        c.setAuthorizer(null)
        val said = mutableListOf<String>()
        c.setTraceCallback { said.add(it) }
        c.execute("INSERT INTO albums VALUES (?)", 1)
        c.commit()
        c.setTraceCallback(null)
        assertEquals(listOf("BEGIN ", "INSERT INTO albums VALUES (?)", "COMMIT"), said)
    }

    @Test fun failsToOpen() {
        val e = runCatching { sqlite3.connect(File(folder, "no/such/folder.db").path) }.exceptionOrNull()
        assertTrue(e is sqlite3.OperationalError)
        assertEquals("unable to open database file", e!!.message)
        File(folder, "junk.db").writeText("this is no database at all, only words ".repeat(20))
        val bad = runCatching { sqlite3.connect(File(folder, "junk.db").path).execute("SELECT * FROM sqlite_master") }.exceptionOrNull()
        assertEquals("DatabaseError: file is not a database", "${bad!!::class.simpleName}: ${bad.message}")
        val odd = sqlite3.connect(File(folder, "a?b.db").path)
        odd.execute("CREATE TABLE t (x)")
        assertTrue(File(folder, "a?b.db").exists())
        sqlite3.connect(File(folder, "kept.db").path).executescript("CREATE TABLE t (x)")
        val address = sqlite3.connect("file:" + File(folder, "kept.db").path + "?mode=ro", uri = true)
        val refused = runCatching { address.execute("INSERT INTO t VALUES (1)") }.exceptionOrNull()
        assertEquals("attempt to write a readonly database", (refused as sqlite3.OperationalError).message)
        assertTrue(runCatching { sqlite3.connect("file:" + File(folder, "none.db").path + "?mode=ro", uri = true) }.exceptionOrNull() is sqlite3.OperationalError)
    }

    /** Another thread closes it while a question is answered: that one is answered to its end, and no other is. */
    @Test fun closedWhileItAnswers() {
        val c = sqlite3.connect(":memory:", checkSameThread = false)
        val (asked, goOn) = threading.Event() to threading.Event()
        c.createFunction("waits", 1, { x: Any? -> asked.set(); goOn.wait(5); x })
        var said: Any? = null
        val t = threading.Thread(target = { said = c.execute("SELECT waits(7)").fetchone()!![0] })
        t.start()
        assertTrue(asked.wait(5))
        c.close()
        for (run in listOf<() -> Any?>({ c.execute("SELECT 1") }, { c.commit() }, { c.inTransaction }, { c.interrupt() }, { c.totalChanges }))
            assertTrue(runCatching { run() }.exceptionOrNull() is sqlite3.ProgrammingError)
        goOn.set()
        t.join(5)
        assertEquals(7, said)
        c.close()
    }
}
