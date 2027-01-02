package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The dict of a row beside Kotlin's own map: the same steps on both, the same answers. */
class RowsTest {
    private fun rows(sql: String) = sqlite3.connect(":memory:").execute(sql).fetchall()

    private fun same(a: MutableMap<String, Any?>, b: MutableMap<String, Any?>) {
        assertEquals(b.size, a.size)
        assertEquals(b.toList(), a.toList())
        assertEquals(b.keys.toList(), a.keys.toList())
        assertEquals(b.values.toList(), a.values.toList())
        assertEquals(a, b)
        assertEquals(b, a)
        assertEquals(b.hashCode(), a.hashCode())
        assertEquals(b.toString(), a.toString())
        assertEquals(b.entries, a.entries)
        assertEquals(b.pairs.toList(), a.pairs.toList())
        assertEquals(json.dumps(b), json.dumps(a))
        assertEquals(json.dumps(b, ensureAscii = false), json.dumpb(a, ensureAscii = false).bytes().decode())
        assertEquals(b.filter { (k, v) -> truthy(v) || k == "x1" }, a.filter { (k, v) -> truthy(v) || k == "x1" })
        assertEquals(b.associate { (k, v) -> k to if (k == "x2") 0 else v }.toList(), a.associate { (k, v) -> k to if (k == "x2") 0 else v }.toList())
        assertEquals(b.associate { (k, v) -> k + "!" to v }.toList(), a.associate { (k, v) -> k + "!" to v }.toList())
        assertEquals(b.associate { (k, v) -> (if (k == "x3") "title" else k) to v }.toList(), a.associate { (k, v) -> (if (k == "x3") "title" else k) to v }.toList())
        assertEquals(b.toMutableMap(), a.toMutableMap())
        assertEquals(json.dumps(b, ensureAscii = false, indent = 1, sortKeys = true), json.dumps(a, ensureAscii = false, indent = 1, sortKeys = true))
    }

    @Test
    fun steps_by_chance() {
        val row = rows("SELECT 1 AS id, 'a' AS title, 2.5 AS duration, NULL AS nought, 'é\"\n' AS \"é\"")[0]
        val chance = random.Random(7)
        repeat(800) { round ->
            val a = if (round < 400) row.toDict() else dictOf("id" to 1, "title" to "é\"\n", "id" to round, "duration" to 2.5)
            val b = LinkedHashMap(a)
            val names = listOf("id", "title", "duration", "nought", "é") + List(if (round % 9 == 0) 90 else 6) { "x$it" }
            repeat(if (round % 9 == 0) 300 else 25) {
                val k = names[chance.randrange(names.size)]
                when (chance.randrange(9)) {
                    0, 1, 2, 3 -> assertEquals(b.put(k, it), a.put(k, it))
                    4, 5 -> assertEquals(b.remove(k), a.remove(k))
                    6 -> assertEquals(b[k] to b.containsKey(k), a[k] to a.containsKey(k))
                    7 -> same(a.with(k to it), b.with(k to it))
                    else -> {
                        a.entries.firstOrNull()?.setValue(it)
                        b.entries.firstOrNull()?.setValue(it)
                        assertEquals(b.values.removeAll { v -> v == it - 1 }, a.values.removeAll { v -> v == it - 1 })
                    }
                }
            }
            same(a, b)
        }
        assertEquals(listOf(1, "a", 2.5, null, "é\"\n"), row.toList())
    }

    @Test
    fun a_row_and_its_dicts_go_their_own_way() {
        val row = rows("SELECT 1 AS a, 2 AS b")[0]
        val x = row.toDict()
        val y = row.toDict()
        x["a"] = 5
        y.remove("a")
        assertEquals("{'a': 5, 'b': 2} {'b': 2} [1, 2]", "${repr(x)} ${repr(y)} ${repr(row.toList())}")
        val z = x.with("c" to 1)
        x["b"] = 9
        z["a"] = 0
        assertEquals("{'a': 5, 'b': 9} {'a': 0, 'b': 2, 'c': 1}", "${repr(x)} ${repr(z)}")
        x.clear()
        x["b"] = 1
        assertEquals("{'b': 1}", repr(x))
    }

    @Test
    fun one_name_twice_and_large_letters() {
        val row = rows("SELECT 1 AS a, 2 AS a, 3 AS B, 4 AS b")[0]
        assertEquals(listOf(1, 2, 3, 4), row.toList())
        assertEquals("{'a': 1, 'B': 3, 'b': 4}", repr(row.toDict()))
        assertEquals(listOf(1, 3, 3), listOf(row["A"], row["b"], row["B"]))
        assertThrows(IndexError::class.java) { row["c"] }
        row.toDict().let { d ->
            d.remove("a")
            assertEquals("{'B': 3, 'b': 4}", repr(d))
        }
    }

    @Test
    fun a_change_while_one_looks_through_it() {
        val d = rows("SELECT 1 AS a, 2 AS b")[0].toDict()
        assertThrows(RuntimeError::class.java) { for (k in d.keys) d["x$k"] = 1 }
        for (k in d.keys) d[k] = 0 // another value is no other size
        assertEquals("{'a': 0, 'b': 0, 'xa': 0}", repr(d))
        d.keys.retainAll(setOf("b"))
        assertEquals("{'b': 0}", repr(d))
    }

    /** As Python: `{k: v for k, v in d.items() if v or k in ("title", "size")}`. */
    @Test
    fun only_what_is_true() {
        fun both(row: Dict) {
            val long = row.filter { (k, v) -> truthy(v) || k in listOf("title", "size") }.associate { (k, v) -> k to v }.toMutableMap()
            val now = row.trueOnes("title", "size")
            assertEquals(repr(long), repr(now))
            assertEquals(repr(row.toList().filter { truthy(it.second) || it.first in listOf("title", "size") }.toMap(LinkedHashMap<String, Any?>())), repr(now))
            val was = repr(row)
            now["size"] = "another"
            assertEquals(was, repr(row))
        }
        val falses = "NULL AS a, 0 AS b, 0.0 AS c, '' AS d, x'' AS e, -0.0 AS f"
        val trues = "1 AS g, -1 AS h, 0.1 AS i, ' ' AS j, x'00' AS k, '0' AS l, 9223372036854775807 AS m"
        for (x in listOf("NULL", "0", "0.0", "''", "x''", "1", "'x'")) {
            val row = rows("SELECT $falses, $x AS title, $trues, $x AS size, NULL AS z")[0]
            assertEquals(listOf("title", "g", "h", "i", "j", "k", "l", "m", "size"), row.toDict().trueOnes("title", "size").keys.toList())
            both(row.toDict())
            both(LinkedHashMap(row.toDict()))
            val d = row.toDict() // also with what was put in since
            for ((n, v) in listOf(null, false, 0, 0L, 0.0, "", listOf<Int>(), dictOf(), true, 5, "x", listOf(1)).withIndex()) d["p$n"] = v
            d.remove("g")
            d["b"] = 3
            d["h"] = null
            both(d)
        }
        assertEquals("{'title': None}", repr(dictOf("title" to null, "x" to null).trueOnes("title", "size")))
        assertEquals("{}", repr(dictOf().trueOnes("title")))
        assertEquals("{'a': 1}", repr(dictOf("a" to 1, "b" to 0).trueOnes()))
    }

    /** Of every kind and size, more rows than one block, and texts larger than the room they are read into. */
    @Test
    fun what_is_read_is_what_was_written() {
        val db = sqlite3.connect(":memory:")
        db.execute("CREATE TABLE t (n INTEGER PRIMARY KEY, x)")
        val long = "é".repeat(70_000) + "\"end"
        val all =
            listOf<Any?>(null, 0, -1, 2147483647, -2147483648, 2147483648L, Long.MIN_VALUE, Long.MAX_VALUE, 0.0, -0.5, 245.533, 1e300, "", "a", "a\u0000b", "\"", "\\", "\n", "é", "漢字", "🎵 x", long, b("\u0000\u00ff"), b(""))
        for (x in all + List(900) { if (it % 3 == 0) "same" else "t$it \u007f ${"ü".repeat(it % 40)}" }) db.execute("INSERT INTO t (x) VALUES (?)", x)
        val rows = db.execute("SELECT x, n, 'same' FROM t ORDER BY n").fetchall()
        assertEquals(924, rows.size)
        for ((i, x) in all.withIndex()) assertEquals(repr(x), repr(rows[i][0]))
        rows.drop(24).forEachIndexed { i, r ->
            assertEquals(if (i % 3 == 0) "same" else "t$i \u007f ${"ü".repeat(i % 40)}", r["x"])
            assertEquals(listOf(25 + i, "same"), listOf(r[1], r[2]))
        }
        val told = rows.filter { it[0] !is ByteArray }.map { it.toDict() }.toMutableList()
        assertEquals(json.dumps(told.map { LinkedHashMap(it) }, ensureAscii = false), json.dumpb(told, ensureAscii = false).bytes().decode())
        assertThrows(TypeError::class.java) { json.dumpb(rows[22].toDict(), ensureAscii = false) }
    }

    @Test
    fun a_statement_is_used_again() {
        val db = sqlite3.connect(":memory:", isolationLevel = null)
        db.execute("CREATE TABLE t (a)")
        for (i in 0 until 5) db.execute("INSERT INTO t VALUES (?)", i)
        val all = "SELECT * FROM t WHERE a < ? ORDER BY a"
        assertEquals(listOf(0, 1), db.execute(all, 2).map { it["a"] })
        db.execute("ALTER TABLE t ADD COLUMN b DEFAULT 7") // the same text, and more columns
        assertEquals("[{'a': 0, 'b': 7}]", repr(db.execute(all, 1).fetchall().map { it.toDict() }))
        db.execute("ALTER TABLE t RENAME COLUMN a TO c")
        assertThrows(sqlite3.OperationalError::class.java) { db.execute(all, 1) }
        val inside = "SELECT COUNT(*) FROM t"
        db.createFunction("again", 0, { db.execute(inside).fetchone()!![0] })
        assertEquals(listOf<Any?>(5, 5), db.execute("SELECT again(), ($inside)").fetchone()!!.toList())
        val now = all.replace("WHERE a", "WHERE c").replace("BY a", "BY c")
        var deep = 0
        db.setTraceCallback { said -> if (said == now && deep < 3) assertEquals(++deep, db.execute(now, deep).fetchall().size) } // the same one while it is used
        assertEquals(5, db.execute(now, 9).fetchall().size)
        db.setTraceCallback(null)
        assertEquals(3, deep)
        for (i in 0 until 300) assertEquals(i, db.execute("SELECT $i").fetchone()!![0])
        assertThrows(sqlite3.ProgrammingError::class.java) { db.execute(now, 1, 2) }
        assertEquals(5, db.execute(inside).fetchone()!![0])
        db.execute("DROP TABLE t") // nothing holds it
        db.close()
        assertThrows(sqlite3.ProgrammingError::class.java) { db.execute(inside) }
    }

    @Volatile private var now: Dict = dictOf("x0" to 0)

    /** Another thread reads while names come and go: what it finds under a name is what was put there, or nothing. */
    @Test
    fun read_while_it_changes() {
        val wrong = sharedList<Any?>()
        val over = threading.Event()
        val t = threading.Thread(target = {
            try {
                while (!over.isSet()) {
                    val d = now
                    for (n in 0 until 30) d["x$n"].let { if (it != null && it != n) wrong.add(it) }
                }
            } catch (e: Throwable) {
                wrong.add(e)
            }
        })
        t.start()
        repeat(3000) { round ->
            val d = dictOf("x0" to 0)
            now = d
            for (n in 1 until 30) d["x$n"] = n
            for (n in 0 until 30) if ((n + round) % 3 == 0) d.remove("x$n")
            for (n in 0 until 30) d["x$n"] = n
        }
        over.set()
        t.join()
        assertEquals("[]", repr(wrong.toList()))
    }
}
