/**
 * Python's `sqlite3` over [sqlitec]: when a transaction begins by itself, what a row is, which
 * error is raised, the kinds of the values. All rows of a statement are read when it is executed,
 * so that no statement stays open behind a cursor that is let go.
 */
package base

/** What SQLite says is wrong: its result code and its words. */
class SqliteFailure(val code: Int, words: String) : Exception(words)

object sqlite3 {
    open class Error(message: String = "") : Exception(message)

    open class InterfaceError(message: String = "") : Error(message)

    open class DatabaseError(message: String = "") : Error(message)

    open class OperationalError(message: String = "") : DatabaseError(message)

    open class ProgrammingError(message: String = "") : DatabaseError(message)

    open class IntegrityError(message: String = "") : DatabaseError(message)

    open class InternalError(message: String = "") : DatabaseError(message)

    open class DataError(message: String = "") : DatabaseError(message)

    open class NotSupportedError(message: String = "") : DatabaseError(message)

    val SQLITE_OK = 0
    val SQLITE_DENY = 1
    val SQLITE_IGNORE = 2
    val SQLITE_CREATE_TABLE = 2

    fun connect(
        database: String,
        timeout: Double = 5.0,
        checkSameThread: Boolean = true,
        isolationLevel: String? = "",
        uri: Boolean = false,
        only: threading.Locked? = null,
    ): Connection {
        val db = asPython { sqlitec.open(database, uri) }
        asPython { sqlitec.busyTimeout(db, (timeout * 1000).toInt()) }
        return Connection(db, isolationLevel, only)
    }

    /**
     * Whether a connection that several threads share looks who uses it. Python's makes each call
     * whole by itself, ours does not, so its lock has to be held, and one that was forgotten would
     * show seldom and without a word. True in the tests, and with `WAX_CHECK_LOCK=1` (both.py); in
     * the program nobody looks.
     */
    var checksLock = os.environ["WAX_CHECK_LOCK"] == "1"

    /** The places that used a shared connection without its lock. */
    val withoutLock = sharedList<String>()

    /** Of the calls that led to such a use, as a stack is written: whether it is a test's own, which is let through. */
    var isTests: (String) -> Boolean = { false }

    private val PLACE = Regex("""(?:at |kfun:)(?:[\w.]+/)?((?:server|launcher)\..*)""")

    /** An error that nobody takes for one of the database's. */
    private fun notHeld() {
        val trace = Throwable().stackTraceToString()
        if (isTests(trace)) return
        val place = trace.lineSequence().firstNotNullOfOrNull { PLACE.find(it)?.groupValues?.get(1) }
        val words = "the shared connection is used without its lock: ${place ?: trace}"
        withoutLock.add(words)
        print("  $words", file = sys.stderr)
        throw AssertionError(words)
    }

    private fun error(e: SqliteFailure): Error {
        val words = e.message ?: ""
        return when (e.code and 0xff) {
            2,
            12 -> InternalError(words)
            1,
            3,
            4,
            5,
            6,
            8,
            9,
            10,
            13,
            14,
            15,
            16,
            17 -> OperationalError(words)
            18 -> DataError(words)
            19,
            20 -> IntegrityError(words)
            21,
            25 -> InterfaceError(words)
            else -> DatabaseError(words)
        }
    }

    private inline fun <T> asPython(block: () -> T): T =
        try {
            block()
        } catch (e: SqliteFailure) {
            throw error(e)
        }

    /**
     * A row: by number as a tuple, which it is as a list, and by name as `sqlite3.Row`, which it is
     * as a map. [toDict] is `dict(row)`. Every row is one of these, whatever `rowFactory` says.
     *
     * @param at where its values begin in `block`
     */
    class Row
    internal constructor(private val shape: Shape, private val block: Block, private val at: Int) :
        AbstractList<Any?>(), Map<String, Any?> {
        override val size: Int
            get() = shape.size

        override fun isEmpty() = size == 0

        override fun get(index: Int): Any? {
            val i = if (index < 0) index + size else index
            if (i < 0 || i >= size) throw IndexError("Index out of range")
            return block.value(at + i)
        }

        override fun get(key: String): Any? {
            val i = shape.findAlike(key)
            if (i < 0) throw IndexError("No item with that key")
            return block.value(at + i)
        }

        override fun containsKey(key: String) = shape.findAlike(key) >= 0

        override fun containsValue(value: Any?) = value in toList()

        override val entries: Set<Map.Entry<String, Any?>>
            get() = toDict().entries

        override val keys: Set<String>
            get() = toDict().keys

        override val values: Collection<Any?>
            get() = toDict().values

        fun toDict(): Dict = Fields(shape.once(), block, at, Fields.NOTHING)

        /** `tuple(row)`. */
        fun toList(): List<Any?> = List(size) { block.value(at + it) }

        override fun equals(other: Any?) = other === this || other is List<*> && other == toList()

        override fun hashCode() = toList().hashCode()

        companion object
    }

    class Cursor(private val connection: Connection) : Iterable<Row> {
        var rowcount = -1
        private var last: Long? = null

        /** A number beyond an Int is no fault until somebody asks for it. */
        val lastrowid: Int?
            get() = last?.let { int(it) }

        private var columns: Shape? = null
        val description: List<List<Any?>>?
            get() =
                columns
                    ?.takeIf { it.size > 0 }
                    ?.all
                    ?.map { listOf(it, null, null, null, null, null, null) }

        private var rows: MutableList<Row> = NO_ROWS
        private var at = 0

        fun execute(sql: String, vararg args: Any?): Cursor {
            connection.run(this, sql, listOf(args.asList()), many = false)
            return this
        }

        /** @param seqOfParameters each a list, a pair, a triple or a row. */
        fun executemany(sql: String, seqOfParameters: Iterable<Any?>): Cursor {
            connection.run(this, sql, seqOfParameters, many = true)
            return this
        }

        fun executemany(sql: String, seqOfParameters: Sequence<Any?>): Cursor =
            executemany(sql, seqOfParameters.asIterable())

        fun executescript(sqlScript: String): Cursor {
            connection.script(sqlScript)
            return this
        }

        fun fetchone(): Row? = if (at < rows.size) rows[at++] else null

        fun fetchmany(size: Int = 1): MutableList<Row> {
            val end = minOf(rows.size, at + maxOf(0, size))
            return rows.subList(at, end).toMutableList().also { at = end }
        }

        /** The list itself, when nothing was read of it yet: nobody else has it. */
        fun fetchall(): MutableList<Row> =
            (if (at == 0 && rows.isNotEmpty()) rows else rows.subList(at, rows.size).toMutableList())
                .also { close() }

        override fun iterator(): Iterator<Row> =
            object : Iterator<Row> {
                override fun hasNext() = at < rows.size

                override fun next() = fetchone() ?: throw NoSuchElementException()
            }

        fun close() {
            rows = NO_ROWS
            at = 0
        }

        internal fun holds(rows: MutableList<Row>, columns: Shape?) {
            this.rows = rows
            at = 0
            this.columns = columns
        }

        internal fun ended(last: Long) {
            this.last = last
        }

        internal companion object {
            /** Never written to. */
            val NO_ROWS: MutableList<Row> = ArrayList(0)
        }
    }

    /** @param only the lock that has to be held by who uses it, see [checksLock] */
    class Connection(
        private val db: sqlitec.Db,
        var isolationLevel: String?,
        private val only: threading.Locked? = null,
    ) : AutoCloseable {
        var rowFactory: Any? = null
        private var closed = false
        private var inside = 0 // so many are in a call with it
        private var authorizer: ((Int, String?, String?, String?, String?) -> Int)? = null
        private var trace: ((String) -> Unit)? = null

        private fun open() {
            if (checksLock && only != null && !only.isOwned()) notHeld()
            there()
        }

        private fun there() {
            if (closed) throw ProgrammingError("Cannot operate on a closed database.")
        }

        /** With the database, which is there until `work` is done, also when another thread closes it meanwhile: the last one who leaves does that then. */
        private inline fun <T> within(looks: Boolean = true, work: (sqlitec.Db) -> T): T {
            guard.hold {
                if (looks) open() else there()
                inside++
            }
            try {
                return work(db)
            } finally {
                if (guard.hold { --inside == 0 && closed }) gone()
            }
        }

        val inTransaction: Boolean
            get() = within { !sqlitec.getAutocommit(it) }

        val totalChanges: Int
            get() = within { int(sqlitec.totalChanges(it)) }

        /**
         * Another number after each commit that changed this one file ("main", or as it was attached),
         * by whichever connection; what another one did shows once this one has read again. What is not
         * committed yet does not count. Python has no name for it: `SQLITE_FCNTL_DATA_VERSION`.
         */
        fun dataVersion(name: String = "main"): Int = within { asPython { sqlitec.dataVersion(it, name) } }

        fun cursor(): Cursor {
            open()
            return Cursor(this)
        }

        fun execute(sql: String, vararg args: Any?): Cursor = cursor().execute(sql, *args)

        fun executemany(sql: String, seqOfParameters: Iterable<Any?>): Cursor =
            cursor().executemany(sql, seqOfParameters)

        fun executemany(sql: String, seqOfParameters: Sequence<Any?>): Cursor =
            cursor().executemany(sql, seqOfParameters)

        fun executescript(sqlScript: String): Cursor = cursor().executescript(sqlScript)

        private fun say(sql: String) {
            trace?.invoke(sql)
            asPython { sqlitec.exec(db, sql) }
        }

        fun commit() = within { if (!sqlitec.getAutocommit(it)) say("COMMIT") }

        fun rollback() = within { if (!sqlitec.getAutocommit(it)) say("ROLLBACK") }

        override fun close() {
            if (checksLock && only != null && !closed && !only.isOwned()) notHeld()
            val last = guard.hold { (!closed && inside == 0).also { closed = true } }
            if (last) gone()
        }

        private fun gone() {
            val all = guard.hold { idle.values.toList().also { idle.clear() } }
            for (s in all) sqlitec.finalize(s.stmt)
            asPython { sqlitec.close(db) }
        }

        /**
         * A statement that was prepared, with what is known of it. Who has it is the only one, until
         * it is back among those that are [idle].
         */
        private class Statement(val sql: String, val stmt: sqlitec.Stmt, val changes: Boolean) {
            val wanted = sqlitec.bindParameterCount(stmt)
            var columns: Shape? = null
        }

        private val guard = Guard()

        /**
         * The last [KEPT], as Python's sqlite3 keeps them: the one that was used last is at the end, and
         * the first goes when there are more.
         */
        private val idle = LinkedHashMap<String, Statement>()

        /** Null when there is nothing in the text but blanks and comments. */
        private fun taken(sql: String): Statement? {
            guard.hold { idle.remove(sql) }?.let {
                return it
            }
            val start = skip(sql, 0)
            if (start == sql.length) return null
            if (more(sql, start))
                throw ProgrammingError("You can only execute one statement at a time.")
            val word = sql.substring(start, minOf(sql.length, start + 7)).lowercase()
            val changes =
                word.startsWith("insert") ||
                    word.startsWith("replace") ||
                    word.startsWith("update") ||
                    word.startsWith("delete")
            authorize(sql, start)
            return Statement(sql, asPython { sqlitec.prepare(db, sql) }, changes)
        }

        /**
         * Reset, it holds no lock on the file, and SQLite lets go of what was given to it. Two of one
         * text, as one was asked for while the other was read: the later one stays.
         */
        private fun back(s: Statement) {
            sqlitec.reset(s.stmt)
            if (s.wanted > 0) sqlitec.clearBindings(s.stmt)
            val goes =
                guard.hold {
                    if (closed) s
                    else idle.put(s.sql, s) ?: if (idle.size > KEPT) idle.remove(idle.keys.first()) else null
                }
            if (goes != null) sqlitec.finalize(goes.stmt)
        }

        internal fun script(sql: String) = within {
            commit()
            trace?.invoke(sql)
            asPython { sqlitec.exec(it, sql) }
        }

        internal fun run(cursor: Cursor, sql: String, sets: Iterable<Any?>, many: Boolean) = within { run(it, cursor, sql, sets, many) }

        private fun run(db: sqlitec.Db, cursor: Cursor, sql: String, sets: Iterable<Any?>, many: Boolean) {
            cursor.holds(Cursor.NO_ROWS, null)
            cursor.rowcount = -1
            val s = taken(sql) ?: return
            val stmt = s.stmt
            val changes = s.changes
            try {
                if (many && !changes)
                    throw ProgrammingError("executemany() can only execute DML statements.")
                val level = isolationLevel
                if (level != null && changes && sqlitec.getAutocommit(db)) say("BEGIN $level")
                var count = 0L
                var first = true
                for (given in sets) {
                    if (!first) asPython { sqlitec.reset(stmt) }
                    first = false
                    bind(stmt, s.wanted, given)
                    trace?.invoke(sql)
                    var code = asPython { sqlitec.step(stmt) }
                    // after the first step: a table that was changed meanwhile may have other columns
                    val columns = asPython { sqlitec.columns(stmt, s.columns) }
                    s.columns = columns
                    val rows = if (code == sqlitec.SQLITE_ROW) ArrayList<Row>() else Cursor.NO_ROWS
                    if (many) while (code == sqlitec.SQLITE_ROW) code = asPython { sqlitec.step(stmt) }
                    else if (code == sqlitec.SQLITE_ROW)
                        code =
                            asPython {
                                sqlitec.rows(stmt, columns.size) { block ->
                                    for (at in block.kinds.indices step columns.size) rows.add(Row(columns, block, at))
                                }
                            }
                    if (code != sqlitec.SQLITE_DONE)
                        throw error(SqliteFailure(code, sqlitec.errmsg(db)))
                    cursor.holds(rows, if (many) null else columns)
                    if (changes) count += sqlitec.changes(db)
                }
                if (changes) cursor.rowcount = int(count)
                // Python sets it after whatever one statement was run, not only after an INSERT
                if (!many) cursor.ended(sqlitec.lastInsertRowid(db))
            } finally {
                back(s)
            }
        }

        private fun bind(stmt: sqlitec.Stmt, wanted: Int, given: Any?) {
            val values: List<Any?> =
                when (given) {
                    is List<*> -> given
                    is Pair<*, *> -> listOf(given.first, given.second)
                    is Triple<*, *, *> -> listOf(given.first, given.second, given.third)
                    is Array<*> -> given.asList()
                    else -> throw ProgrammingError("parameters are of unsupported type")
                }
            if (wanted != values.size)
                throw ProgrammingError(
                    "Incorrect number of bindings supplied. The current statement uses $wanted, and there are ${values.size} supplied."
                )
            for (i in values.indices) {
                val value = values[i]
                val n = i + 1
                val code =
                    when (value) {
                        null -> sqlitec.bindNull(stmt, n)
                        is Int -> sqlitec.bindInt64(stmt, n, value.toLong())
                        is Long -> sqlitec.bindInt64(stmt, n, value)
                        is Boolean -> sqlitec.bindInt64(stmt, n, if (value) 1L else 0L)
                        is Double -> sqlitec.bindDouble(stmt, n, value)
                        is String -> sqlitec.bindText(stmt, n, value)
                        is ByteArray -> sqlitec.bindBlob(stmt, n, value)
                        else ->
                            throw ProgrammingError(
                                "Error binding parameter $n: type '${traceback.kindName(value)}' is not supported"
                            )
                    }
                if (code != sqlitec.SQLITE_OK) throw error(SqliteFailure(code, sqlitec.errmsg(db)))
            }
        }

        private fun create(
            name: String,
            narg: Int,
            deterministic: Boolean,
            func: (List<Any?>) -> Any?,
        ) = within { asPython { sqlitec.createFunction(it, name, narg, deterministic, func) } }

        fun createFunction(
            name: String,
            narg: Int,
            func: () -> Any?,
            deterministic: Boolean = false,
        ) = create(name, narg, deterministic) { func() }

        @Suppress("UNCHECKED_CAST")
        fun <A> createFunction(
            name: String,
            narg: Int,
            func: (A) -> Any?,
            deterministic: Boolean = false,
        ) = create(name, narg, deterministic) { func(it[0] as A) }

        @Suppress("UNCHECKED_CAST")
        fun <A, B> createFunction(
            name: String,
            narg: Int,
            func: (A, B) -> Any?,
            deterministic: Boolean = false,
        ) = create(name, narg, deterministic) { func(it[0] as A, it[1] as B) }

        fun backup(target: Connection, name: String = "main") = within { from -> target.within { to -> asPython { sqlitec.backup(from, name, to) } } }

        /** The one thing that is meant for another thread, which has not the lock. */
        fun interrupt() = within(looks = false) { asPython { sqlitec.interrupt(it) } }

        fun setProgressHandler(progressHandler: (() -> Any?)?, n: Int) = within {
            asPython { sqlitec.progressHandler(it, n, progressHandler?.let { h -> { if (truthy(h())) 1 else 0 } }) }
        }

        fun setTraceCallback(traceCallback: ((String) -> Unit)?) {
            open()
            trace = traceCallback
        }

        /**
         * Asked about the making of a table only: the Java library has no authorizer of SQLite's.
         */
        fun setAuthorizer(authorizerCallback: ((Int, String?, String?, String?, String?) -> Int)?) {
            open()
            authorizer = authorizerCallback
            // asked when a statement is prepared: those that are, are prepared anew
            val all = guard.hold { idle.values.toList().also { idle.clear() } }
            for (s in all) sqlitec.finalize(s.stmt)
        }

        private fun authorize(sql: String, start: Int) {
            val ask = authorizer ?: return
            val table = CREATE_TABLE.matchAt(sql, start) ?: return
            if (ask(SQLITE_CREATE_TABLE, table.groupValues[1], null, "main", null) != SQLITE_OK)
                throw DatabaseError("not authorized")
        }
    }

    private val CREATE_TABLE =
        Regex(
            """(?i)CREATE\s+(?:TEMP\s+|TEMPORARY\s+)?TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?["`\[]?(?:\w+\.)?(\w+)"""
        )

    private const val KEPT = 128

    /** Past blanks and comments. */
    private fun skip(sql: String, from: Int): Int {
        var i = from
        while (i < sql.length) {
            if (sql[i].isWhitespace()) i++
            else if (sql.startsWith("--", i))
                i = sql.indexOf('\n', i).let { if (it < 0) sql.length else it + 1 }
            else if (sql.startsWith("/*", i))
                i = sql.indexOf("*/", i + 2).let { if (it < 0) sql.length else it + 2 }
            else break
        }
        return i
    }

    /**
     * Whether something stands behind the first statement. A trigger holds statements of its own.
     */
    private fun more(sql: String, from: Int): Boolean {
        if (';' !in sql || TRIGGER.matchAt(sql, from) != null) return false
        var i = from
        while (i < sql.length) {
            val c = sql[i]
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                i =
                    sql.indexOf(if (c == '[') ']' else c, i + 1).let {
                        if (it < 0) sql.length else it + 1
                    }
            } else if (c == '-' || c == '/') i = maxOf(i + 1, skip(sql, i))
            else if (c == ';') return skip(sql, i + 1) < sql.length else i++
        }
        return false
    }

    private val TRIGGER = Regex("""(?i)CREATE\s+(?:TEMP\s+|TEMPORARY\s+)?TRIGGER\b""")
}

/** `len(row)`, which would else be both a list's and a map's. */
fun len(x: sqlite3.Row): Int = x.size
