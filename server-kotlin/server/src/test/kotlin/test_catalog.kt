/** Every track at once, for a client to keep (GET /api/catalog): what it says, and that it is not sent twice. */
package test_catalog

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

class CatalogTest : TestCase() {
    lateinit var address: Pair<String, Int>
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        val saved = config.DATA_DIR
        addCleanup { setattr(config, "DATA_DIR", saved) }
        config.DATA_DIR = root
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 2)")
        for ((n, disc, name) in listOf(Triple(1, 2, "Low Tide"), Triple(2, 1, ""))) {
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_id, track_no, album_disc, disc_name, duration, codec)" +
                " VALUES (?, ?, 'A', 5, 0, ?, 'Artist', 'Album', 1, 1, ?, ?, 60.5, 'flac')",
                n, "A/$n.flac", "Song $n", disc, name,
            )
        }
        c.commit()
        val httpd = handler.Server(Pair("127.0.0.1", 0), ::Handler)  // as it runs: twenty may come at once
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        address = httpd.serverAddress
    }

    fun ask(method: String = "GET", path: String = "/api/catalog", body: Any? = null, vararg headers: Pair<String, Any?>): Pair<http.client.HTTPResponse, ByteArray> {
        val c = http.client.HTTPConnection(address.first, address.second, timeout = 10)
        addCleanup { c.close() }
        c.request(method, path, if (truthy(body)) json.dumps(body) else null, dictOf("Content-Type" to "application/json", *headers))
        val r = c.getresponse()
        return Pair(r, r.read())
    }

    @Test fun test_the_tracks_in_the_order_of_the_album() {
        val (_, body) = ask()
        val tracks = json.loads(body)["albums"][0]["tracks"]
        assertEqual(tracks.map { t -> t["title"] }, listOf("Song 2", "Song 1"))
        assertEqual(
            tracks[0],
            dictOf("id" to 2, "title" to "Song 2", "artist" to "Artist", "track_no" to 1, "disc_no" to 1, "duration" to 60.5, "codec" to "flac", "added" to 5) or
            dictOf("path" to "A/2.flac", "size" to 0, "version" to "0-1388"),
        )
        assertEqual(json.loads(body)["albums"][0]["key"], "A\u001fa")
        assertEqual(tracks[1]["disc_title"], "Low Tide")
    }

    @Test fun test_it_is_not_sent_to_who_has_it() {
        val tag = ask().first.headers["ETag"]
        var (r, body) = ask(headers = arrayOf("If-None-Match" to tag))
        assertEqual(Triple(r.status, body, r.headers["ETag"]), Triple(304, b(""), tag))
        assertEqual(ask("POST", "/api/like", dictOf("kind" to "track", "id" to 1, "liked" to true)).first.status, 200)
        assertEqual(ask(headers = arrayOf("If-None-Match" to tag)).first.status, 304, "a like changes nothing in it")
        database.conn().execute("UPDATE tracks SET edit_artist = 'Another' WHERE id = 1")
        scanner.albumsChanged()  // as each change of the library says
        val (r_, body_) = ask(headers = arrayOf("If-None-Match" to tag, "Accept-Encoding" to "gzip")); r = r_; body = body_
        assertEqual(r.status, 200)
        if (r.headers["Content-Encoding"] == "gzip") {
            body = gzip.decompress(body)
        }
        assertIn(b("Another"), body)
    }

    /** (the status, how many times the tracks were read for it) */
    fun askedOfTheTracks(tag: Any?): Pair<Int, Int> {
        val said = mutableListOf<String>()
        database.conn().setTraceCallback { said.add(it) }
        var r: http.client.HTTPResponse? = null
        try {
            val (r_, _) = ask(headers = arrayOf("If-None-Match" to tag)); r = r_
        } finally {
            database.conn().setTraceCallback(null)
        }
        return Pair(r!!.status, said.count { s -> "FROM tracks" in s })
    }

    @Test fun test_nothing_is_read_for_who_has_it() {
        val tag = ask().first.headers["ETag"]
        assertEqual(askedOfTheTracks(tag), Pair(304, 0))
        assertEqual(askedOfTheTracks("W/\"of-before\""), Pair(200, 0), "the one that is kept (not as Python)")
        scanner.albumsChanged()
        assertEqual(askedOfTheTracks(tag), Pair(304, 1), "looked at anew, and nothing in it has changed")
        assertEqual(askedOfTheTracks(tag), Pair(304, 0))
        patch(config, "FFMPEG", "no-such-program") {  // no smaller copies then
            assertEqual(askedOfTheTracks(tag).second, 1)
        }
    }

    @Test fun test_its_name_is_known_before_it_is_out() {
        val known = mutableListOf<Any?>()
        val real = original(Handler::class, "sendResponse")
        val tag = patch(Handler::class, "sendResponse", { h: Handler, code: Int, message: String? -> known.add(catalog._made!!.etag); real(h, code, message) }) {
            ask().first.headers["ETag"]
        }
        assertEqual(known, listOf(tag))
    }

    @Test fun test_a_change_while_it_is_made_counts() {
        val real = original(database, "catalogAlbums")

        fun meanwhile(take: Any?): Any? {
            val said = real(take)
            database.conn().execute("UPDATE tracks SET title = 'Changed' WHERE id = 1")
            scanner.albumsChanged()
            return said
        }

        var tag: Any? = null
        patch(database, "catalogAlbums", ::meanwhile) {
            tag = ask().first.headers["ETag"]
        }
        val (r, body) = ask(headers = arrayOf("If-None-Match" to tag))
        assertEqual(r.status, 200)
        assertIn(b("Changed"), body)
    }

    /** More albums than are read at once, names that JSON writes in its own way. */
    fun many(n: Int = 250) {
        val c = database.conn()
        for (i in 2..n) {
            c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (?, ?, ?, 'Artist', ?, 2)", i * 3, "B$i", "Été \"$i\" \u2028 \ud83c\udfb5", "B$i")
            for (t in 1..2) {
                c.execute("INSERT INTO tracks (path, folder, mtime, size, title, artist, album, album_id, track_no, album_disc, duration, codec) VALUES (?, ?, 5.5, 9, ?, 'A', ?, ?, ?, 1, 60, 'flac')",
                    "B$i/$t.flac", "B$i", "Söng $t", "Été \"$i\" \u2028 \ud83c\udfb5", i * 3, 3 - t)
            }
        }
        c.commit()
        scanner.albumsChanged()
    }

    /** What `sendJson` would have sent of it, as Python does. */
    fun whole(): Pair<String, ByteArray> {
        val body = json.dumps(database.catalog(), ensureAscii = false).encode()
        return Pair("W/\"${hashlib.sha256(body).hexdigest().cut(0, 32)}\"", body)
    }

    @Test fun test_it_is_the_same_as_made_whole() {
        for (n in listOf(0, 1, 250)) {
            if (n == 0) {
                database.conn().execute("UPDATE tracks SET album_id = 99")  // none has an album
            } else {
                database.conn().execute("UPDATE tracks SET album_id = 1")
            }
            scanner.albumsChanged()
            if (n > 1) {
                many(n)
            }
            val (name, body) = whole()
            val (plain, said) = ask(); val (packed, zipped) = ask(headers = arrayOf("Accept-Encoding" to "gzip"))
            assertEqual(Pair(said, plain.headers["ETag"]), Pair(body, name), n)
            assertEqual(packed.headers["ETag"], name)
            assertEqual(if (packed.headers["Content-Encoding"] == "gzip") gzip.decompress(zipped) else zipped, body)
            assertEqual(packed.headers["Content-Encoding"] == "gzip", len(body) >= handler.GZIP_FROM)
            val (head, nothing) = ask("HEAD")
            assertEqual(Triple(head.status, head.headers["Content-Length"], nothing), Triple(200, str(len(body)), b("")))
        }
    }

    @Test fun test_twenty_ask_at_once_and_it_is_made_once() {
        many()
        val real = original(database, "catalogAlbums"); var made = 0

        fun slow(take: Any?): Any? {
            made += 1
            time.sleep(0.3)
            return real(take)
        }

        val said = sharedList<Pair<String?, ByteArray>>()
        patch(database, "catalogAlbums", ::slow) {
            val all = (0 until 20).map { i -> threading.Thread(target = {
                val (r, body) = ask(headers = if (i % 2 == 0) arrayOf("Accept-Encoding" to "gzip") else arrayOf())
                said.add(Pair(r.headers["ETag"], if (r.headers["Content-Encoding"] == "gzip") gzip.decompress(body) else body))
            }) }
            all.forEach { it.start() }
            all.forEach { it.join(20) }
        }
        val (name, body) = whole()
        assertEqual(Pair(made, len(said)), Pair(1, 20))
        for ((n, b) in said) {
            assertEqual(Pair(n, b), Pair(name, body))
        }
    }

    @Test fun test_albums_grouped_anew_while_it_is_made() {
        many()
        val real = original(database, "query")
        for (times in 1..catalog.TRIES) {
            var left = times; val free = mutableListOf<Boolean>()

            fun regrouped(sql: String, args: Any?): Any? {
                val rows = real(sql, args)
                if ("BETWEEN" in sql && left > 0) {
                    left -= 1
                    scanner._regrouped += 1
                } else if ("BETWEEN" in sql) {
                    val other = threading.Thread(target = { free.add(database._lock.acquire(blocking = false).also { if (it) database._lock.release() }) })
                    other.start()
                    other.join()
                }
                return rows
            }

            catalog._made = null
            patch(database, "query", ::regrouped) {
                val (r, body) = ask()
                assertEqual(r.status, 200)
                assertEqual(body, whole().second, times)
            }
            assertEqual(free, MutableList(len(free)) { times < catalog.TRIES }, "the last time nobody can group them")
        }
    }

    @Test fun test_while_they_are_grouped_again_and_again_the_one_before_has_to_do() {
        many()
        val (first, before) = ask()
        database.conn().execute("UPDATE tracks SET title = 'Changed' WHERE id = 1")
        scanner.albumsChanged()
        val real = original(database, "query")

        fun regrouped(sql: String, args: Any?): Any? {
            val rows = real(sql, args)
            if ("BETWEEN" in sql) {
                scanner._regrouped += 1
            }
            return rows
        }

        patch(database, "query", ::regrouped) {
            val (r, body) = ask()
            assertEqual(Triple(r.status, r.headers["ETag"], body), Triple(200, first.headers["ETag"], before))
        }
        assertIn(b("Changed"), ask().second, "and the next time it is a new one")
    }

    /** Grouped, and told only once the covers are made: who has none yet gets what is there. */
    @Test fun test_a_grouping_that_is_not_told_yet() {
        ask()
        database.conn().execute("UPDATE tracks SET title = 'Changed' WHERE id = 1")
        scanner.rebuildAlbums(announce = false)
        assertIn(b("Changed"), ask().second)
    }

    @Test fun test_one_that_fails_leaves_none_and_the_next_is_made() {
        val tag = ask().first.headers["ETag"]
        scanner.albumsChanged()
        patch(database, "catalogAlbums", sideEffect = OSError("disk")) {
            assertRaises<OSError> { catalog.get() }
        }
        assertEqual(ask(headers = arrayOf("If-None-Match" to tag)).first.status, 304)
    }
}


/** The name of library.db, by which a client knows whether the numbers it keeps are still good. */
class LibraryNameTest : TestCase() {
    lateinit var root: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
    }

    fun open(): String {
        database.connect(root / "library.db", root / "user.db")
        return database.libraryId()
    }

    @Test fun test_the_servers_own_name_lasts_longer() {
        open()
        val first = database.serverId()
        assertRegex(first, "^[0-9a-f]{32}\$")
        database.conn().close()
        for (f in root.glob("library.db*")) {
            f.unlink()
        }
        open()
        assertEqual(database.serverId(), first)
    }

    @Test fun test_it_lasts_as_long_as_the_library() {
        val first = open()
        assertEqual(open(), first)
        database.conn().close()
        for (f in root.glob("library.db*")) {
            f.unlink()
        }
        assertNotEqual(open(), first)
    }

    @Test fun test_one_from_a_backup_is_another() {
        val first = open()
        val z = root / "b.zip"
        backup._writeZip(z, root / "library.db", root / "user.db")
        database.conn().close()
        for (f in root.glob("library.db*")) {
            f.unlink()
        }
        with_(zipfile.ZipFile(z)) { made ->
            made.extract("library.db", root)
        }
        assertNotIn(open(), Pair("", first))
    }
}
