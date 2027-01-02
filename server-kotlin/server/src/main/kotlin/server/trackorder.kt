package server

import base.*

/** Not as Python, which sorts the whole library for every page of the list of all tracks.
 *
 * The first page is sorted as there, for who looks at no more than that. Who goes on gets more: each time four times as far as was asked, until it is all of them.
 * The tracks' numbers are kept, and the next pages are a part of them. What a page says of its tracks is read every time.
 *
 * For a few of them by a date or a number, the last one's is looked for first: only tracks that come before it or are like it are then sorted by their names too.
 *
 * They are kept until something is committed to library.db, for which SQLite has a number: what is played or liked goes to user.db and changes nothing here. So a
 * track that was added, deleted or tagged anew is where Python has it, also in the middle of a scan, when the albums are not grouped yet and `catalog.of` is still
 * the same. What is not committed yet has no number: then it is sorted anew. Key, order and page are read under one lock. */
object trackorder {
    /** `ids`: in their order from the first one on; `whole`: all there are. `total`: as Python counts, also a track that is in no album yet and on no page. */
    class Order(val of: Any, val by: String, val total: Int, val ids: LongArray, val whole: Boolean)

    val KEPT = 2  // orders: 1.2 MB each with 156,000 tracks

    var _kept: List<Order> = listOf()  // the one used last comes first; under the database's lock

    /** Inside the database's lock. `by`: what is sorted by, none last; `then`: what else is behind ORDER BY. */
    fun page(by: String, desc: Boolean, then: String, limit: Int, offset: Int): Pair<Int, List<Long>> {
        val c = database.conn(); val key = "$by $desc"
        val of = Pair(c, c.dataVersion()); val changing = database._changing()
        var order = if (changing) null else _kept.firstOrNull { o -> o.of == of && o.by == key }
        if (order == null || !order.whole && offset.toLong() + limit > order.ids.size) {
            val (total, ids, whole) = _sorted(c, by, desc, then, if (offset == 0) limit.toLong() else (offset.toLong() + limit) * 4)
            order = Order(of, key, total, ids, whole)
        }
        if (!changing) {
            _kept = (listOf(order) + _kept.filter { o -> o.of == of && o.by != key }).cut(0, KEPT)
        }
        return Pair(order.total, (minOf(offset, order.ids.size) until minOf(offset.toLong() + limit, order.ids.size.toLong()).toInt()).map { i -> order.ids[i] })
    }

    fun _sorted(c: sqlite3.Connection, by: String, desc: Boolean, then: String, many: Long): Triple<Int, LongArray, Boolean> {
        val total = int(c.execute("SELECT COUNT(*) AS n FROM tracks t").fetchone()!![0])
        val tracks = "FROM tracks t JOIN albums a ON a.id = t.album_id"; val first = "$by ${if (desc) "DESC" else "ASC"} NULLS LAST"
        // without a LIMIT SQLite sorts in another way, which is the quicker one for most or all of them
        val whole = many > total / 2
        val rows = if (whole) {
            c.execute("SELECT t.id $tracks ORDER BY $first, $then").fetchall()
        } else if ("name_order" in by) {
            c.execute("SELECT t.id $tracks ORDER BY $first, $then LIMIT ?", many).fetchall()
        } else {
            // IFNULL: true when there are not so many with a value, and for those without one, which come last anyway
            val last = "(SELECT $by $tracks ORDER BY $first LIMIT 1 OFFSET ?)"
            c.execute("SELECT t.id $tracks WHERE IFNULL($by ${if (desc) ">=" else "<="} $last, 1) ORDER BY $first, $then LIMIT ?", many - 1, many).fetchall()
        }
        val ids = LongArray(len(rows)) { i -> long(rows[i][0]) }
        return Triple(total, ids, whole || ids.size < many)
    }
}
