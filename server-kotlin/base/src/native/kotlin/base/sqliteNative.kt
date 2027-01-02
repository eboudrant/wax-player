/** SQLite's own interface, call by call, for `sqlite3.kt`. Names, codes and counting are as in C. */
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package base

import cnames.structs.sqlite3 as CDb
import cnames.structs.sqlite3_context as CContext
import cnames.structs.sqlite3_stmt as CStmt
import cnames.structs.sqlite3_value as CValue
import kotlin.concurrent.atomics.AtomicReference
import kotlinx.cinterop.*
import sqlitelib.*

object sqlitec {
    val SQLITE_OK = 0
    val SQLITE_ROW = 100
    val SQLITE_DONE = 101
    val SQLITE_INTEGER = 1
    val SQLITE_FLOAT = 2
    val SQLITE_TEXT = 3
    val SQLITE_BLOB = 4
    val SQLITE_NULL = 5

    class Db internal constructor(internal val db: CPointer<CDb>) {
        internal var progress: StableRef<() -> Int>? = null

        /** Null while somebody reads with it. */
        internal val room = AtomicReference<Room?>(null)
    }

    /** @property prepared how often SQLite prepared it anew by itself, when the names of its columns were read: after a change of its tables */
    class Stmt internal constructor(internal val db: Db, internal val stmt: CPointer<CStmt>) {
        internal var prepared = 0
    }

    /** Where C writes rows, held still for as long as it lives (see `q_rows`). */
    internal class Room(val values: Int, val size: Int) {
        val kinds = ByteArray(values)
        val cells = LongArray(values)
        val bytes = ByteArray(size)
        val told = IntArray(5)
        private val kindsHeld = kinds.pin()
        private val cellsHeld = cells.pin()
        private val bytesHeld = bytes.pin()
        private val toldHeld = told.pin()

        fun read(stmt: CPointer<CStmt>, width: Int): Int =
            q_rows(
                stmt, width, minOf(Block.MOST_ROWS, values / width), kindsHeld.addressOf(0), cellsHeld.addressOf(0), bytesHeld.addressOf(0), size,
                toldHeld.addressOf(0),
            )

        fun free() {
            kindsHeld.unpin()
            cellsHeld.unpin()
            bytesHeld.unpin()
            toldHeld.unpin()
        }
    }

    private fun good(db: Db, code: Int): Int = if (code == SQLITE_OK) code else throw SqliteFailure(code, errmsg(db))

    /** `sqlite3_open_v2`, to read and write, made when it is not there. One thread at a time is in it, whatever the library was built for. */
    fun open(filename: String, uri: Boolean): Db =
        memScoped {
            if ('\u0000' in filename) throw ValueError("embedded null byte")
            val at = alloc<CPointerVar<CDb>>()
            val how = SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_FULLMUTEX or (if (uri) SQLITE_OPEN_URI else 0)
            val code = sqlite3_open_v2(filename, at.ptr, how, null)
            if (code != SQLITE_OK) {
                val words = at.value?.let { sqlite3_errmsg(it)?.toKString() } ?: "unable to open database file"
                sqlite3_close_v2(at.value)
                throw SqliteFailure(code, words)
            }
            Db(at.value!!)
        }

    fun close(db: Db) {
        good(db, sqlite3_close_v2(db.db))
        db.progress?.dispose()
        db.progress = null
        db.room.exchange(null)?.free()
    }

    fun busyTimeout(db: Db, milliseconds: Int) {
        good(db, sqlite3_busy_timeout(db.db, milliseconds))
    }

    fun errmsg(db: Db): String = sqlite3_errmsg(db.db)?.toKString() ?: ""

    /** `sqlite3_prepare_v2` of the first statement in `sql`. */
    fun prepare(db: Db, sql: String): Stmt =
        memScoped {
            if ('\u0000' in sql) throw sqlite3.ProgrammingError("the query contains a null character")
            val at = alloc<CPointerVar<CStmt>>()
            good(db, sqlite3_prepare_v2(db.db, sql, -1, at.ptr, null))
            Stmt(db, at.value ?: throw SqliteFailure(21, "not an error"))
        }

    fun bindParameterCount(stmt: Stmt): Int = sqlite3_bind_parameter_count(stmt.stmt)

    fun bindNull(stmt: Stmt, index: Int): Int = sqlite3_bind_null(stmt.stmt, index)

    fun bindInt64(stmt: Stmt, index: Int, value: Long): Int = sqlite3_bind_int64(stmt.stmt, index, value)

    fun bindDouble(stmt: Stmt, index: Int, value: Double): Int = sqlite3_bind_double(stmt.stmt, index, value)

    fun bindText(stmt: Stmt, index: Int, value: String): Int = value.encode().let { b -> b.seen { q_text(stmt.stmt, index, it, b.size.toLong()) } }

    fun bindBlob(stmt: Stmt, index: Int, value: ByteArray): Int = value.seen { q_blob(stmt.stmt, index, it, value.size.toLong()) }

    fun step(stmt: Stmt): Int = sqlite3_step(stmt.stmt).also { if (it != SQLITE_ROW && it != SQLITE_DONE) good(stmt.db, it) }

    /** Its answer repeats the error of the last step, which has been told. */
    fun reset(stmt: Stmt): Int = sqlite3_reset(stmt.stmt)

    fun clearBindings(stmt: Stmt) {
        sqlite3_clear_bindings(stmt.stmt)
    }

    fun finalize(stmt: Stmt) {
        sqlite3_finalize(stmt.stmt)
    }

    fun columnCount(stmt: Stmt): Int = sqlite3_column_count(stmt.stmt)

    fun columnName(stmt: Stmt, column: Int): String = sqlite3_column_name(stmt.stmt, column)?.toKString() ?: ""

    /** What its columns are called; `known` again, when that has not changed. */
    internal fun columns(stmt: Stmt, known: Shape?): Shape {
        val prepared = sqlite3_stmt_status(stmt.stmt, SQLITE_STMTSTATUS_REPREPARE, 0)
        if (known != null && prepared == stmt.prepared) return known
        stmt.prepared = prepared
        return Shape(Array(columnCount(stmt)) { columnName(stmt, it) })
    }

    /** A larger one, made for a long text, is not kept. */
    private const val ROOM = 65536

    /** The rows from the one on that is there, in blocks. By what SQLite says a value is, not by what the column was declared to be. */
    internal fun rows(stmt: Stmt, width: Int, each: (Block) -> Unit): Int {
        var room = stmt.db.room.exchange(null) ?: Room(4096, ROOM)
        if (room.values < width) {
            room.free()
            room = Room(width, room.size)
        }
        try {
            room.told[2] = 0
            while (true) {
                val code = room.read(stmt.stmt, width)
                val wrong = room.told[3]
                if (wrong != 0) {
                    columnText(stmt, wrong - 1) // says what is wrong with it
                    throw SqliteFailure(1, "Could not decode to UTF-8 column '${columnName(stmt, wrong - 1)}'")
                }
                if (code != SQLITE_ROW && code != SQLITE_DONE) good(stmt.db, code)
                val many = room.told[0] * width
                if (many > 0) each(Block(room.kinds.copyOf(many), room.cells.copyOf(many), room.bytes.copyOf(room.told[4]), width))
                if (code != SQLITE_ROW) return code
                if (many == 0) {
                    val size = maxOf(room.told[1], room.size * 2)
                    room.free()
                    room = Room(room.values, size)
                }
            }
        } finally {
            if (room.size > ROOM || room.values > 4096 || !stmt.db.room.compareAndSet(null, room)) room.free()
        }
    }

    fun columnType(stmt: Stmt, column: Int): Int = sqlite3_column_type(stmt.stmt, column)

    fun columnInt64(stmt: Stmt, column: Int): Long = sqlite3_column_int64(stmt.stmt, column)

    fun columnDouble(stmt: Stmt, column: Int): Double = sqlite3_column_double(stmt.stmt, column)

    fun columnText(stmt: Stmt, column: Int): String {
        val at = sqlite3_column_text(stmt.stmt, column) ?: return if (columnType(stmt, column) == SQLITE_NULL) "" else throw SqliteFailure(7, "out of memory")
        val b = at.readBytes(sqlite3_column_bytes(stmt.stmt, column))
        try {
            return b.decode()
        } catch (e: UnicodeError) {
            throw SqliteFailure(1, "Could not decode to UTF-8 column '${columnName(stmt, column)}' with text '${b.decodeToString()}'")
        }
    }

    fun columnBlob(stmt: Stmt, column: Int): ByteArray {
        val at = sqlite3_column_blob(stmt.stmt, column)
        val n = sqlite3_column_bytes(stmt.stmt, column)
        if (at == null && (n > 0 || sqlite3_errcode(stmt.db.db) == 7)) throw SqliteFailure(7, "out of memory")
        return at?.readBytes(n) ?: ByteArray(0)
    }

    fun changes(db: Db): Long = sqlite3_changes(db.db).toLong()

    /** Of one file of this connection: see `Connection.dataVersion`. */
    fun dataVersion(db: Db, name: String): Int =
        memScoped {
            val version = alloc<UIntVar>()
            good(db, sqlite3_file_control(db.db, name, SQLITE_FCNTL_DATA_VERSION, version.ptr))
            version.value.toInt()
        }

    fun totalChanges(db: Db): Long = sqlite3_total_changes(db.db).toLong()

    fun lastInsertRowid(db: Db): Long = sqlite3_last_insert_rowid(db.db)

    /** `sqlite3_exec`: every statement in `sql`. */
    fun exec(db: Db, sql: String) {
        if ('\u0000' in sql) throw ValueError("embedded null character")
        good(db, sqlite3_exec(db.db, sql, null, null, null))
    }

    fun getAutocommit(db: Db): Boolean = sqlite3_get_autocommit(db.db) != 0

    private fun given(x: CPointer<CValue>?): Any? =
        when (sqlite3_value_type(x)) {
            SQLITE_INTEGER -> sqlite3_value_int64(x).let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
            SQLITE_FLOAT -> sqlite3_value_double(x)
            SQLITE_TEXT -> (sqlite3_value_text(x) ?: throw SqliteFailure(7, "out of memory")).readBytes(sqlite3_value_bytes(x)).decode()
            SQLITE_BLOB -> sqlite3_value_blob(x)?.readBytes(sqlite3_value_bytes(x)) ?: ByteArray(0)
            else -> null
        }

    /**
     * A function of ours, and with `keeps` what it said before. SQLite asks for every row, and the same names come again: an artist's, an album's, and a track's title
     * when the list is asked for again. For these no text is decoded, asked and encoded anew. One thread at a time is in it: SQLite holds the connection's mutex.
     */
    private class Ours(val ask: (List<Any?>) -> Any?, keeps: Boolean) {
        val said = if (keeps) Said() else null
    }

    /**
     * Texts and what was answered for them, all in one array: for the collector that is one thing to look at, and not one for each text. It begins small and doubles;
     * when it has its full size and no room is left, it begins anew, empty. What is found here is always right, as the whole text is compared; what is not found is asked.
     */
    private class Said {
        private var held = ByteArray(FEWEST).pin()
        private var room = held.addressOf(0)
        private var used = 0
        private var slots = IntArray(SLOT * 512) // four for each: the text's hash, where it begins in the room, its size and its answer's. No text is empty: size 0 is a free slot
        private var many = 0

        /** Gives SQLite the answer for this text, which it copies at once, if it is known. */
        fun say(context: CPointer<CContext>?, text: CPointer<ByteVar>, size: Int): Boolean {
            if (size == 0) return false
            val hash = hash(text, size)
            var at = first(hash)
            repeat(TRIES) {
                val its = slots[at + 2]
                if (its == 0) return false
                if (slots[at] == hash && its == size && same((room + slots[at + 1])!!, text, size)) {
                    q_say_text(context, room + slots[at + 1] + size, slots[at + 3].toLong())
                    return true
                }
                at = next(at)
            }
            return false
        }

        fun keep(text: ByteArray, answer: ByteArray) {
            val all = text.size + answer.size
            if (text.isEmpty() || text.size > LONGEST || answer.size > LONGEST) return
            if (used + all > held.get().size || many * SLOT >= slots.size / 4 * 3) {
                if (held.get().size < MOST) grow() else empty()
            }
            text.copyInto(held.get(), used)
            answer.copyInto(held.get(), used + text.size)
            put(text.usePinned { hash(it.addressOf(0), text.size) }, used, text.size, answer.size)
            used += all
        }

        /** In the first free one of a few slots, or else in the place of the first: so no texts, however chosen, make it slow. */
        private fun put(hash: Int, place: Int, size: Int, answer: Int) {
            var at = first(hash)
            for (i in 0 until TRIES) {
                if (slots[at + 2] == 0) {
                    many++
                    break
                }
                at = if (i == TRIES - 1) first(hash) else next(at)
            }
            slots[at] = hash
            slots[at + 1] = place
            slots[at + 2] = size
            slots[at + 3] = answer
        }

        private fun first(hash: Int) = (hash and (slots.size / SLOT - 1)) * SLOT

        private fun next(at: Int) = (at + SLOT) and (slots.size - 1)

        private fun grow() {
            val before = held
            held = before.get().copyOf(before.get().size * 2).pin()
            room = held.addressOf(0)
            before.unpin()
            val old = slots
            slots = IntArray(old.size * 2)
            many = 0
            for (at in old.indices step SLOT) if (old[at + 2] != 0) put(old[at], old[at + 1], old[at + 2], old[at + 3])
        }

        private fun empty() {
            used = 0
            many = 0
            slots.fill(0)
        }

        fun free() = held.unpin()

        /** Eight bytes at a time; SQLite's texts may begin anywhere, which both processors allow. */
        private fun hash(text: CPointer<ByteVar>, size: Int): Int {
            var h = size * -0x61c8864680b583ebL
            val words = text.reinterpret<LongVar>()
            for (i in 0 until size / 8) h = (h xor words[i]).rotateLeft(29) * -0x61c8864680b583ebL
            for (i in size / 8 * 8 until size) h = (h xor text[i].toLong()).rotateLeft(29) * -0x61c8864680b583ebL
            return (h xor (h ushr 32)).toInt()
        }

        private fun same(a: CPointer<ByteVar>, b: CPointer<ByteVar>, size: Int): Boolean {
            val x = a.reinterpret<LongVar>()
            val y = b.reinterpret<LongVar>()
            for (i in 0 until size / 8) if (x[i] != y[i]) return false
            for (i in size / 8 * 8 until size) if (a[i] != b[i]) return false
            return true
        }

        private companion object {
            const val FEWEST = 24 * 1024 // bytes of texts, and a third more for the slots
            const val MOST = FEWEST * 128 // with the slots 4 MB: some 49,000 names
            const val LONGEST = 1024 // bytes: a longer one is not kept
            const val SLOT = 4
            const val TRIES = 8
        }
    }

    /** Nothing that Kotlin throws may go through C. */
    private fun called(context: CPointer<CContext>?, many: Int, values: CPointer<CPointerVar<CValue>>?) {
        try {
            val ours = sqlite3_user_data(context)!!.asStableRef<Ours>().get()
            var text: ByteArray? = null
            if (ours.said != null && sqlite3_value_type(values!![0]) == SQLITE_TEXT) {
                val at = sqlite3_value_text(values[0]) ?: throw SqliteFailure(7, "out of memory")
                val size = sqlite3_value_bytes(values[0])
                if (ours.said.say(context, at.reinterpret(), size)) return
                text = at.readBytes(size)
            }
            when (val out = ours.ask(if (text != null) listOf(text.decode()) else List(many) { given(values!![it]) })) {
                null -> sqlite3_result_null(context)
                is Boolean -> sqlite3_result_int(context, if (out) 1 else 0)
                is Int -> sqlite3_result_int(context, out)
                is Long -> sqlite3_result_int64(context, out)
                is Double -> sqlite3_result_double(context, out)
                is String -> {
                    val b = out.encode()
                    b.seen { q_say_text(context, it, b.size.toLong()) }
                    if (text != null) ours.said!!.keep(text, b)
                }
                is ByteArray -> out.seen { q_say_blob(context, it, out.size.toLong()) }
                else -> sqlite3_result_error(context, "user-defined function raised exception", -1)
            }
        } catch (e: Throwable) {
            sqlite3_result_error(context, "user-defined function raised exception", -1)
        }
    }

    /** SQLite calls it once: when another function takes its place, or the connection is closed. */
    private fun gone(given: COpaquePointer?) {
        val ref = given!!.asStableRef<Ours>()
        ref.get().said?.free()
        ref.dispose()
    }

    /**
     * `sqlite3_create_function`. Values come and go as `null`, `Int`, `Long`, `Double`, `String`, `ByteArray`; a result of another kind, or a throw, is an
     * error. A `deterministic` one of one argument may be asked only once for the same text, so it must go by nothing but that.
     */
    fun createFunction(db: Db, name: String, narg: Int, deterministic: Boolean, func: (List<Any?>) -> Any?) {
        val how = SQLITE_UTF8 or (if (deterministic) SQLITE_DETERMINISTIC else 0)
        val code =
            sqlite3_create_function_v2(
                db.db, name, narg, how, StableRef.create(Ours(func, deterministic && narg == 1)).asCPointer(), staticCFunction { c, n, v -> called(c, n, v) }, null,
                null, staticCFunction { it -> gone(it) },
            )
        good(db, code)
    }

    /** `sqlite3_progress_handler`: `handler` every `n` steps of SQLite's machine; not 0 from it interrupts. Null takes it away. */
    fun progressHandler(db: Db, n: Int, handler: (() -> Int)?) {
        val before = db.progress
        db.progress = handler?.let { StableRef.create(it) }
        if (handler == null) sqlite3_progress_handler(db.db, 0, null, null)
        else sqlite3_progress_handler(db.db, n, staticCFunction { it -> asked(it) }, db.progress!!.asCPointer())
        before?.dispose()
    }

    private fun asked(ref: COpaquePointer?): Int =
        try {
            ref!!.asStableRef<() -> Int>().get()()
        } catch (e: Throwable) {
            1
        }

    fun interrupt(db: Db) = sqlite3_interrupt(db.db)

    /** `sqlite3_backup_init`, `step` to the end and `finish`: `sourceName` of one into the main database of the other. */
    fun backup(source: Db, sourceName: String, target: Db) {
        val it = sqlite3_backup_init(target.db, "main", source.db, sourceName) ?: throw SqliteFailure(sqlite3_errcode(target.db), errmsg(target))
        while (true) {
            val code = sqlite3_backup_step(it, -1)
            if (code != 5 && code != 6) break
            sqlite3_sleep(250) // somebody writes at this moment
        }
        good(target, sqlite3_backup_finish(it))
    }
}
