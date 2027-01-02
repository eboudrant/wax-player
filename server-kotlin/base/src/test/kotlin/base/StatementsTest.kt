package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A connection keeps the statements it prepared, as Python's does: nobody may notice, but by the time it takes. */
class StatementsTest {
    private val all = mutableListOf<sqlite3.Connection>()
    private val folder by lazy { Path(tempfile.mkdtemp()) }

    private fun open(name: String): sqlite3.Connection =
        sqlite3.connect(str(folder / name), timeout = 0.05, checkSameThread = false, isolationLevel = null).also { all.add(it) }

    private fun some(name: String, rows: Int = 300): sqlite3.Connection {
        val db = open(name)
        db.execute("CREATE TABLE t (n INTEGER PRIMARY KEY, x)")
        db.execute("BEGIN")
        db.executemany("INSERT INTO t VALUES (?, ?)", (0 until rows).map { listOf(it, "x$it é") })
        db.execute("COMMIT")
        return db
    }

    private fun end(block: () -> Unit) =
        try {
            block()
        } finally {
            all.forEach { it.close() }
            shutil.rmtree(folder)
        }

    private val ASKED = "SELECT n, x FROM t WHERE n >= ? ORDER BY n"

    private fun told(c: sqlite3.Cursor) = repr(c.fetchall().map { it.toDict() })

    @Test
    fun asked_again_while_it_is_read() = end {
        val db = some("a.db")
        var seen = 0
        for (r in db.execute(ASKED, 290)) {
            val n = r.int("n")
            assertEquals((n until 300).toList(), db.execute(ASKED, n).map { it["n"] })
            seen++
        }
        assertEquals(10, seen)
        // also by who gives the values for many
        db.execute("CREATE TABLE u (n, x)")
        db.executemany("INSERT INTO u VALUES (?, ?)", db.execute(ASKED, 295).asSequence().map { r -> listOf(r[0], db.execute(ASKED, r[0]).fetchall().size) })
        assertEquals("[[295, 5], [296, 4], [297, 3], [298, 2], [299, 1]]", repr(db.execute("SELECT * FROM u").fetchall().map { it.toList() }))
        // and by a function that SQLite calls while it steps
        db.createFunction("rest", 1, { n: Int -> db.execute(ASKED, n).fetchall().size })
        assertEquals("[[298, 2], [299, 1]]", repr(db.execute("SELECT n, rest(n) FROM t WHERE n > 297").fetchall().map { it.toList() }))
    }

    @Test
    fun by_many_threads_at_once() = end {
        val db = some("a.db")
        val wrong = sharedList<Any?>()
        val threads =
            List(6) { t ->
                threading.Thread(target = {
                    try {
                        repeat(300) { i ->
                            val from = (i * 7 + t * 31) % 300
                            val got = db.execute(ASKED, from).fetchall()
                            if (got.size != 300 - from || got[0]["x"] != "x$from é" || got.last()["n"] != 299) wrong.add(listOf(from, got.size))
                        }
                    } catch (e: Throwable) {
                        wrong.add(e)
                    }
                })
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals("[]", repr(wrong.toList()))
    }

    /** A statement that was left in the middle would keep the file for itself. */
    @Test
    fun it_holds_nothing_afterwards() = end {
        val db = some("a.db")
        val other = open("a.db")
        fun free(why: String) {
            other.execute("BEGIN EXCLUSIVE") // fails when anybody still reads
            other.execute("UPDATE t SET x = ? WHERE n = 0", why)
            other.execute("COMMIT")
        }
        db.execute(ASKED, 0).fetchone()
        free("stopped early")
        db.createFunction("bad", 1, { n: Int -> if (n == 150) throw ValueError("no") else n })
        assertThrows(sqlite3.OperationalError::class.java) { db.execute("SELECT bad(n) FROM t") }
        free("thrown in the middle")
        assertThrows(sqlite3.ProgrammingError::class.java) { db.execute(ASKED, 1, 2) }
        assertThrows(sqlite3.ProgrammingError::class.java) { db.execute(ASKED, listOf(1)) }
        free("never begun")
        assertThrows(ValueError::class.java) {
            db.executemany("INSERT INTO t VALUES (?, ?)", sequence { yield(listOf(1000, "a")); throw ValueError("no more") })
        }
        free("the giver stopped")
        db.execute("PRAGMA journal_mode=WAL")
        db.execute(ASKED, 0).fetchone()
        other.execute("UPDATE t SET x = 'later' WHERE n = 1")
        db.execute(ASKED, 0).fetchone()
        assertEquals("[0, 0, 0]", repr(other.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()!!.toList()))
    }

    @Test
    fun the_tables_change() = end {
        val db = some("a.db", 2)
        val asked = "SELECT * FROM t ORDER BY 1"
        assertEquals("[{'n': 0, 'x': 'x0 é'}, {'n': 1, 'x': 'x1 é'}]", told(db.execute(asked)))
        db.execute("ALTER TABLE t ADD COLUMN y DEFAULT 5")
        db.execute("ALTER TABLE t RENAME COLUMN x TO z")
        assertEquals("[{'n': 0, 'z': 'x0 é', 'y': 5}, {'n': 1, 'z': 'x1 é', 'y': 5}]", told(db.execute(asked)))
        db.execute("DROP TABLE t")
        assertThrows(sqlite3.OperationalError::class.java) { db.execute(asked) }
        db.execute("CREATE TABLE t (b, a)") // as many columns as at first, and others
        db.execute("INSERT INTO t VALUES (1, 2)")
        assertEquals("[{'b': 1, 'a': 2}]", told(db.execute(asked)))
        // another connection changes it
        open("a.db").execute("ALTER TABLE t RENAME COLUMN a TO c")
        assertEquals("[{'b': 1, 'c': 2}]", told(db.execute(asked)))
        // a file under a name, and another one under the same name
        open("one.db").let { it.execute("CREATE TABLE k (p)"); it.execute("INSERT INTO k VALUES (1)") }
        open("two.db").let { it.execute("CREATE TABLE k (q, r)"); it.execute("INSERT INTO k VALUES (2, 3)") }
        val kept = "SELECT * FROM u.k"
        db.execute("ATTACH DATABASE ? AS u", str(folder / "one.db"))
        assertEquals("[{'p': 1}]", told(db.execute(kept)))
        db.execute("DETACH DATABASE u") // "database u is locked", if a statement still read it
        assertThrows(sqlite3.OperationalError::class.java) { db.execute(kept) }
        db.execute("ATTACH DATABASE ? AS u", str(folder / "two.db"))
        assertEquals("[{'q': 2, 'r': 3}]", told(db.execute(kept)))
    }

    /** As the server does it: a copy by SQLite, then another file in the place of the one that was open. */
    @Test
    fun a_backup_and_its_way_back() = end {
        var db = some("a.db", 3)
        val asked = "SELECT * FROM t"
        assertEquals(3, db.execute(asked).fetchall().size)
        val copy = open("copy.db")
        copy.execute("CREATE TABLE t (other)")
        assertEquals("[]", told(copy.execute(asked)))
        copy.close() // Java copies into the file
        db.backup(open("copy.db"))
        val again = open("copy.db")
        assertEquals("[{'n': 0, 'x': 'x0 é'}, {'n': 1, 'x': 'x1 é'}, {'n': 2, 'x': 'x2 é'}]", told(again.execute(asked)))
        again.execute("ALTER TABLE t ADD COLUMN late DEFAULT 1")
        val rows = db.execute(asked).fetchall()
        all.forEach { it.close() }
        assertThrows(sqlite3.ProgrammingError::class.java) { db.execute(asked) }
        os.replace(folder / "copy.db", folder / "a.db")
        db = open("a.db")
        assertEquals("{'n': 2, 'x': 'x2 é', 'late': 1}", repr(db.execute(asked).fetchall()[2].toDict()))
        assertEquals("{'n': 2, 'x': 'x2 é'}", repr(rows[2].toDict())) // read before, and looked at only now
    }

    /** What was read belongs to the row: the next step, the end of the connection and another reader change nothing. */
    @Test
    fun rows_outlive_all_of_it() = end {
        val db = some("a.db", 3000)
        val rows = db.execute("SELECT n, x, x || n AS long FROM t ORDER BY n").fetchall()
        val dicts = rows.map { it.toDict() }
        db.execute("UPDATE t SET x = 'gone'")
        db.execute(ASKED, 0).fetchall()
        db.close()
        val wrong = sharedList<Any?>()
        val begin = threading.Barrier(4)
        val threads =
            List(4) { t ->
                threading.Thread(target = {
                    try {
                        begin.wait() // all read each row for the first time at once
                        for (i in rows.indices) {
                            val (r, d) = rows[i] to dicts[i]
                            if (r["x"] != "x$i é" || d["long"] != "x$i é$i" || d.int("n") != i || r[0] != i) wrong.add(i)
                            if (json.dumpb(d, ensureAscii = false).bytes().decode() != """{"n": $i, "x": "x$i é", "long": "x$i é$i"}""") wrong.add("json $i")
                            if (d.with("t" to t)["t"] != t) wrong.add("with $i")
                        }
                    } catch (e: Throwable) {
                        wrong.add(e)
                    }
                })
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals("[]", repr(wrong.toList().take(5)))
    }

    /** Of one that several threads share. */
    @Test
    fun a_shared_one_wants_its_lock() {
        val was = sqlite3.checksLock
        val lock = threading.RLock()
        try {
            val db = sqlite3.connect(":memory:", only = lock)
            sqlite3.checksLock = true
            val here = assertThrows(AssertionError::class.java) { db.execute("SELECT 1") }
            assertEquals(true, here.message!!.startsWith("the shared connection is used without its lock: "))
            for (use in listOf<() -> Any?>({ db.commit() }, { db.rollback() }, { db.inTransaction }, { db.cursor() }, { db.executescript("") }, { db.close() }))
                assertThrows(AssertionError::class.java) { use() }
            lock.hold {
                assertEquals(1, db.execute("SELECT 1").fetchone()!![0])
                threading.Thread(target = { runCatching { db.execute("SELECT 1") } }).let { it.start(); it.join() } // somebody else has it
            }
            assertEquals(8, sqlite3.withoutLock.size)
            db.interrupt() // is for another thread
            sqlite3.checksLock = false
            assertEquals(2, db.execute("SELECT 2").fetchone()!![0])
            db.close()
            sqlite3.connect(":memory:").let { it.execute("SELECT 1"); it.close() }
        } finally {
            sqlite3.checksLock = was
            sqlite3.withoutLock.clear()
        }
    }

    /** A function may be spared a question that it answered just before: nobody may see that by the answer. */
    @Test
    fun a_function_of_one_text() = end {
        fun plain(x: String?): String? = if (x.isNullOrEmpty()) null else if (x == "no") throw ValueError("no") else "<${x.lower()}>"
        val db = some("a.db", 0)
        db.createFunction("f", 1, { x: String? -> plain(x) }, deterministic = true)
        db.createFunction("size", 1, { x: Any? -> if (x is String) len(x) else repr(x) }, deterministic = true)
        val chance = random.Random(5)
        val texts = listOf<String?>(null, "", "a", "A", "é", "a\u0000b", "a\u0000", "🎵", "x".repeat(1023), "X".repeat(1024), "y".repeat(1025)) + List(20) { "Name $it" }
        val all = List(3000) { n -> listOf(n, texts[chance.randrange(if (n % 50 < 25) 5 else texts.size)]) } // some come again and again, some now and then
        db.executemany("INSERT INTO t VALUES (?, ?)", all)
        fun ask(c: sqlite3.Connection) = c.execute("SELECT f(x), size(x), f(x) FROM t ORDER BY n").fetchall().map { it.toList() }
        val expected = all.map { (_, x) -> plain(x as String?).let { listOf(it, if (x is String) len(x) else "None", it) } }
        assertEquals(repr(expected), repr(ask(db)))
        val wrong = sharedList<Any?>()
        val threads = List(3) { threading.Thread(target = { repeat(5) { runCatching { if (repr(ask(db)) != repr(expected)) wrong.add("another answer") }.onFailure { e -> wrong.add(e) } } }) }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals("[]", repr(wrong.toList()))
        db.execute("INSERT INTO t VALUES (9999, 'no')")
        repeat(2) { assertThrows(sqlite3.OperationalError::class.java) { db.execute("SELECT f(x) FROM t WHERE n = 9999") } } // an error is no answer that is kept
        assertEquals(listOf<Any?>("5", "2.5", "b'a'", 1), db.execute("SELECT size(5), size(2.5), size(x'61'), size('5')").fetchone()!!.toList())
        // another function in its place, which knows nothing of what the first one said
        db.createFunction("f", 1, { x: String? -> "new $x" }, deterministic = true)
        assertEquals("new a", db.execute("SELECT f('a')").fetchone()!![0])
    }
}
