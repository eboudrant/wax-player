/**
 * SQLite's own interface, call by call, over `org.sqlite` (xerial), for `sqlite3.kt`. Names, codes
 * and counting are as in C, so that the same signatures can call the C library itself. The Java
 * library's JDBC layer is not used: it begins and ends transactions of its own.
 */
package base

import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import org.sqlite.Function
import org.sqlite.ProgressHandler
import org.sqlite.SQLiteConnection
import org.sqlite.core.DB
import org.sqlite.core.SafeStmtPtr

object sqlitec {
    val SQLITE_OK = 0
    val SQLITE_ROW = 100
    val SQLITE_DONE = 101
    val SQLITE_INTEGER = 1
    val SQLITE_FLOAT = 2
    val SQLITE_TEXT = 3
    val SQLITE_BLOB = 4
    val SQLITE_NULL = 5

    class Db(val connection: SQLiteConnection) {
        val db: DB = connection.database

        /** Kept, as it is asked after each statement. */
        internal var rowid: Stmt? = null
    }

    class Stmt(val db: Db, val handle: SafeStmtPtr, val pointer: Long)

    // what the library keeps to itself: C's own calls are all open
    private fun method(name: String, vararg types: Class<*>) =
        DB::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }

    private val PREPARE by lazy { method("prepare", String::class.java) }
    private val ERRMSG by lazy { method("errmsg") }
    private val COUNT by lazy { method("bind_parameter_count", Long::class.java) }
    private val BIND_NULL by lazy { method("bind_null", Long::class.java, Int::class.java) }
    private val BIND_LONG by lazy {
        method("bind_long", Long::class.java, Int::class.java, Long::class.java)
    }
    private val BIND_DOUBLE by lazy {
        method("bind_double", Long::class.java, Int::class.java, Double::class.java)
    }
    private val BIND_TEXT by lazy {
        method("bind_text", Long::class.java, Int::class.java, String::class.java)
    }
    private val BIND_BLOB by lazy {
        method("bind_blob", Long::class.java, Int::class.java, ByteArray::class.java)
    }

    private fun call(method: java.lang.reflect.Method, on: DB, vararg args: Any?): Any? =
        try {
            method.invoke(on, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }

    private fun failure(db: Db, e: SQLException) =
        SqliteFailure(e.errorCode, runCatching { errmsg(db) }.getOrNull() ?: e.message ?: "")

    private inline fun <T> library(db: Db, block: () -> T): T =
        try {
            block()
        } catch (e: SQLException) {
            throw failure(db, e)
        }

    /** `sqlite3_open_v2`, to read and write, made when it is not there. */
    fun open(filename: String, uri: Boolean): Db {
        val set = Properties()
        set.setProperty("open_mode", (if (uri) 0x46 else 0x06).toString())
        // the library reads what follows a "?" as settings of its own: such a name goes as an
        // address
        val name =
            if (!uri && '?' in filename)
                "file:" + filename.replace("%", "%25").replace("?", "%3f").replace("#", "%23")
            else filename
        if (name != filename) set.setProperty("open_mode", 0x46.toString())
        try {
            return Db(DriverManager.getConnection("jdbc:sqlite:$name", set) as SQLiteConnection)
        } catch (e: SQLException) {
            throw SqliteFailure(
                if (e.errorCode == 0) 14 else e.errorCode,
                "unable to open database file",
            )
        }
    }

    fun close(db: Db) {
        synchronized(db) {
            db.rowid?.let { finalize(it) }
            db.rowid = null
        }
        library(db) { db.connection.close() }
    }

    fun busyTimeout(db: Db, milliseconds: Int) = library(db) { db.db.busy_timeout(milliseconds) }

    fun errmsg(db: Db): String = call(ERRMSG, db.db) as String

    /** `sqlite3_prepare_v2` of the first statement in `sql`. */
    fun prepare(db: Db, sql: String): Stmt =
        library(db) {
            val handle = call(PREPARE, db.db, sql) as SafeStmtPtr
            Stmt(db, handle, handle.safeRunLong<SQLException> { _, pointer -> pointer })
        }

    fun bindParameterCount(stmt: Stmt): Int = call(COUNT, stmt.db.db, stmt.pointer) as Int

    fun bindNull(stmt: Stmt, index: Int): Int =
        call(BIND_NULL, stmt.db.db, stmt.pointer, index) as Int

    fun bindInt64(stmt: Stmt, index: Int, value: Long): Int =
        call(BIND_LONG, stmt.db.db, stmt.pointer, index, value) as Int

    fun bindDouble(stmt: Stmt, index: Int, value: Double): Int =
        call(BIND_DOUBLE, stmt.db.db, stmt.pointer, index, value) as Int

    fun bindText(stmt: Stmt, index: Int, value: String): Int =
        call(BIND_TEXT, stmt.db.db, stmt.pointer, index, value) as Int

    fun bindBlob(stmt: Stmt, index: Int, value: ByteArray): Int =
        call(BIND_BLOB, stmt.db.db, stmt.pointer, index, value) as Int

    fun step(stmt: Stmt): Int = library(stmt.db) { stmt.db.db.step(stmt.pointer) }

    fun reset(stmt: Stmt): Int = library(stmt.db) { stmt.db.db.reset(stmt.pointer) }

    private val CLEAR by lazy { method("clear_bindings", Long::class.java) }

    fun clearBindings(stmt: Stmt) {
        library(stmt.db) { call(CLEAR, stmt.db.db, stmt.pointer) }
    }

    fun finalize(stmt: Stmt) {
        // its answer repeats the error of the last step, which has been told
        runCatching { stmt.handle.close() }
    }

    fun columnCount(stmt: Stmt): Int = library(stmt.db) { stmt.db.db.column_count(stmt.pointer) }

    fun columnName(stmt: Stmt, column: Int): String =
        library(stmt.db) { stmt.db.db.column_name(stmt.pointer, column) }

    /** What its columns are called; `known` again, when that has not changed. */
    internal fun columns(stmt: Stmt, known: Shape?): Shape {
        val names = Array(columnCount(stmt)) { columnName(stmt, it) }
        return if (known != null && known.all.contentEquals(names)) known else Shape(names)
    }

    /** The bytes of a text, before the library makes a `String` of them. */
    private val TEXT_BYTES by lazy {
        org.sqlite.core.NativeDB::class
            .java
            .getDeclaredMethod("column_text_utf8", Long::class.java, Int::class.java)
            .apply { isAccessible = true }
    }

    private fun textBytes(stmt: Stmt, column: Int): ByteArray {
        val b =
            library(stmt.db) {
                call(TEXT_BYTES, stmt.db.db, stmt.pointer, column) as java.nio.ByteBuffer?
            } ?: return ByteArray(0)
        return ByteArray(b.remaining()).also { b.get(it) }
    }

    /**
     * The rows from the one on that is there, in blocks. By what SQLite says a value is, not by what
     * the column was declared to be.
     */
    internal fun rows(stmt: Stmt, width: Int, each: (Block) -> Unit): Int {
        while (true) {
            val kinds = ByteArray(Block.MOST_ROWS * width)
            val cells = LongArray(Block.MOST_ROWS * width)
            val bytes = ByteSink(1024)
            var at = 0
            var code = SQLITE_ROW
            while (code == SQLITE_ROW && at < kinds.size) {
                for (column in 0 until width) {
                    when (columnType(stmt, column)) {
                        SQLITE_INTEGER -> {
                            kinds[at] = Block.WHOLE
                            cells[at] = columnInt64(stmt, column)
                        }
                        SQLITE_FLOAT -> {
                            kinds[at] = Block.POINT
                            cells[at] = columnDouble(stmt, column).toRawBits()
                        }
                        SQLITE_TEXT,
                        SQLITE_BLOB -> {
                            val text = columnType(stmt, column) == SQLITE_TEXT
                            val x = if (text) textBytes(stmt, column) else columnBlob(stmt, column)
                            kinds[at] =
                                if (!text) Block.BYTES
                                else if (x.all { it >= 0x20 && it != 0x22.toByte() && it != 0x5c.toByte() })
                                    Block.TEXT
                                else asText(stmt, column, x)
                            cells[at] = (bytes.size.toLong() shl 32) or x.size.toLong()
                            bytes.write(x)
                        }
                    }
                    at++
                }
                code = step(stmt)
            }
            each(Block(kinds.copyOf(at), cells.copyOf(at), bytes.bytes(), width))
            if (code != SQLITE_ROW) return code
        }
    }

    /** A text with more in it than plain letters. Bytes that are none are an error, as in Python. */
    private fun asText(stmt: Stmt, column: Int, x: ByteArray): Byte {
        try {
            val t = x.decodeToString(throwOnInvalidSequence = true)
            return if (t.any { it < ' ' || it == '"' || it == '\\' }) Block.ODD else Block.TEXT
        } catch (e: CharacterCodingException) {
            throw SqliteFailure(
                1,
                "Could not decode to UTF-8 column '${columnName(stmt, column)}' with text '${x.decodeToString()}'",
            )
        }
    }

    fun columnType(stmt: Stmt, column: Int): Int =
        library(stmt.db) { stmt.db.db.column_type(stmt.pointer, column) }

    fun columnInt64(stmt: Stmt, column: Int): Long =
        library(stmt.db) { stmt.db.db.column_long(stmt.pointer, column) }

    fun columnDouble(stmt: Stmt, column: Int): Double =
        library(stmt.db) { stmt.db.db.column_double(stmt.pointer, column) }

    fun columnText(stmt: Stmt, column: Int): String =
        library(stmt.db) { stmt.db.db.column_text(stmt.pointer, column) ?: "" }

    fun columnBlob(stmt: Stmt, column: Int): ByteArray =
        library(stmt.db) { stmt.db.db.column_blob(stmt.pointer, column) ?: ByteArray(0) }

    fun changes(db: Db): Long = library(db) { db.db.changes() }

    /** The library has no way to it. All that was written by this connection: another number too, and more often. */
    fun dataVersion(db: Db, name: String): Int = totalChanges(db).toInt()

    fun totalChanges(db: Db): Long = library(db) { db.db.total_changes() }

    fun lastInsertRowid(db: Db): Long {
        synchronized(db) {
            val stmt = db.rowid ?: prepare(db, "SELECT last_insert_rowid()").also { db.rowid = it }
            step(stmt)
            return columnInt64(stmt, 0).also { reset(stmt) }
        }
    }

    /** `sqlite3_exec`: every statement in `sql`. */
    fun exec(db: Db, sql: String) {
        val code = library(db) { db.db._exec(sql) }
        if (code != SQLITE_OK) throw SqliteFailure(code, errmsg(db))
    }

    /**
     * The library does not ask SQLite this: a `BEGIN` that is refused tells that a transaction is
     * open.
     */
    fun getAutocommit(db: Db): Boolean {
        try {
            db.db._exec("BEGIN")
        } catch (e: SQLException) {
            return false
        }
        library(db) { db.db._exec("ROLLBACK") }
        return true
    }

    /**
     * `sqlite3_create_function`. Values come and go as `null`, `Int`, `Long`, `Double`, `String`,
     * `ByteArray`; a result of another kind, or a throw, is an error.
     */
    fun createFunction(
        db: Db,
        name: String,
        narg: Int,
        deterministic: Boolean,
        func: (List<Any?>) -> Any?,
    ) {
        val wrapped =
            object : Function() {
                override fun xFunc() {
                    try {
                        val given =
                            List(args()) { i ->
                                when (value_type(i)) {
                                    SQLITE_INTEGER ->
                                        value_long(i).let {
                                            if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt()
                                            else it
                                        }
                                    SQLITE_FLOAT -> value_double(i)
                                    SQLITE_TEXT -> value_text(i)
                                    SQLITE_BLOB -> value_blob(i)
                                    else -> null
                                }
                            }
                        when (val out = func(given)) {
                            null -> result()
                            is Boolean -> result(if (out) 1 else 0)
                            is Int -> result(out)
                            is Long -> result(out)
                            is Double -> result(out)
                            is String -> result(out)
                            is ByteArray -> result(out)
                            else -> error("user-defined function raised exception")
                        }
                    } catch (e: Throwable) {
                        error("user-defined function raised exception")
                    }
                }
            }
        library(db) {
            Function.create(
                db.connection,
                name,
                wrapped,
                narg,
                if (deterministic) Function.FLAG_DETERMINISTIC else 0,
            )
        }
    }

    /**
     * `sqlite3_progress_handler`: `handler` every `n` steps of SQLite's machine; not 0 from it
     * interrupts. Null takes it away.
     */
    fun progressHandler(db: Db, n: Int, handler: (() -> Int)?) =
        library(db) {
            if (handler == null) ProgressHandler.clearHandler(db.connection)
            else
                ProgressHandler.setHandler(
                    db.connection,
                    n,
                    object : ProgressHandler() {
                        override fun progress(): Int = handler()
                    },
                )
        }

    fun interrupt(db: Db) = library(db) { db.db.interrupt() }

    /**
     * `sqlite3_backup_init`, `step` to the end and `finish`: `sourceName` of one into the main
     * database of the other, which is a file.
     */
    fun backup(source: Db, sourceName: String, target: Db) {
        var file = ""
        val stmt = prepare(target, "PRAGMA database_list")
        try {
            while (step(stmt) == SQLITE_ROW) if (columnText(stmt, 1) == "main")
                file = columnText(stmt, 2)
        } finally {
            finalize(stmt)
        }
        if (file.isEmpty()) throw SqliteFailure(1, "a backup goes into a file only")
        val code = library(source) { source.db.backup(sourceName, file, null) }
        if (code != SQLITE_OK) throw SqliteFailure(code, errmsg(source))
    }
}
