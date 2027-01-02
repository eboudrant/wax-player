/** A music file with its version, for a client that plays or keeps it (GET /api/files/<id>), and the network players' own route,
 * /media/, which stays as it was to the letter. */
package test_files

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.upnp.didl
import testing.*

val SOUND = ByteArray(1024) { it.toByte() }  // 1024 bytes


class Quiet : Handler() {
    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }
}


class VersionTest : TestCase() {
    @Test fun test_of_the_size_and_the_date() {
        assertEqual(files.version(1024, 5.0), "400-1388")
        assertNotEqual(files.version(1024, 5.0), files.version(1024, 5.001))
        assertNotEqual(files.version(1024, 5.0), files.version(1025, 5.0))
    }

    @Test fun test_part() {
        for ((header, part) in listOf(
            Pair("", null),
            Pair("bytes=0-", Pair(0, 99)),
            Pair("bytes=10-19", Pair(10, 19)),
            Pair("bytes=10-500", Pair(10, 99)),
            Pair("bytes=-10", Pair(90, 99)),
            Pair("bytes=-500", Pair(0, 99)),
            Pair("bytes=20-10", null),
            Pair("bytes=0-1,5-6", null),
            Pair("lines=1-2", null),
        )) {
            assertEqual(files.part(header as String, 100), part, header)
        }
        for (header in listOf("bytes=100-", "bytes=-0")) {
            assertRaises<ValueError> {
                files.part(header, 100)
            }
        }
    }
}


/** One track, and a server that has it. */
open class Served : TestCase() {
    lateinit var file: Path
    lateinit var outline: Mock
    lateinit var address: Pair<String, Int>

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        file = root / "1.flac"
        write(SOUND, 1_700_000_000.25)
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A', 1)")
        val st = file.stat()
        c.execute(
            "INSERT INTO tracks (id, path, folder, mtime, size, title, album_id, duration) VALUES (1, 'A/1.flac', 'A', ?, ?, 'Song', 1, 60.5)",
            st.stMtime, st.stSize,
        )
        c.commit()
        val there = patcher(libraries, "resolve", { path: Any? -> if (file.exists()) file else null })
        there.start()
        addCleanup { there.stop() }
        val outline = patcher(waveform, "soon")  // it would work on after the test, in data/
        this.outline = outline.start()
        addCleanup { outline.stop() }
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Quiet)
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        address = httpd.serverAddress
    }

    open fun write(sound: ByteArray, date: Double) {
        file.writeBytes(sound)
        os.utime(file, Pair(date, date))
    }

    open fun ask(vararg headers: Pair<String, Any?>) = ask("/api/files/1.flac", "GET", *headers)

    open fun ask(path: String = "/api/files/1.flac", method: String = "GET", vararg headers: Pair<String, Any?>): Pair<http.client.HTTPResponse, ByteArray> {
        val c = http.client.HTTPConnection(address.first, address.second, timeout = 10)
        addCleanup { c.close() }
        c.request(method, path, headers = headers.associate { (k, v) -> k.replace("_", "-") to v })
        val r = c.getresponse()
        return Pair(r, r.read())
    }
}


class FilesTest : Served() {
    @Test fun test_the_version_is_the_one_of_the_list() {
        val (r, body) = ask()
        assertEqual(Pair(r.status, body), Pair(200, SOUND))
        val track = json.loads(ask("/api/catalog").second)["albums"][0]["tracks"][0]
        assertEqual(r.headers["ETag"], "\"${s(track["version"])}\"")
        assertEqual(Pair(track["size"], track["path"]), Pair(1024, "A/1.flac"))
    }

    @Test fun test_the_rest_of_the_same_file() {
        val tag = ask().first.headers["ETag"]
        for (more in listOf(dictOf(), dictOf("If_Match" to tag), dictOf("If_Range" to tag), dictOf("If_Match" to tag, "If_Range" to tag), dictOf("If_Match" to "*"))) {
            val (r, body) = ask("Range" to "bytes=1000-", *more.pairs)
            assertEqual(Triple(r.status, body, r.headers["Content-Range"]), Triple(206, SOUND.cut(1000), "bytes 1000-1023/1024"), more)
            assertEqual(r.headers["ETag"], tag)
        }
        assertEqual(ask("Range" to "bytes=5000-").first.status, 416)
    }

    @Test fun test_a_file_that_is_another_one_by_now() {
        val tag = ask().first.headers["ETag"]
        write(SOUND.reversedArray(), 1_700_000_001.0)  // as long as the one before
        var (r, body) = ask("Range" to "bytes=1000-", "If_Match" to tag)
        assertEqual(Pair(r.status, body), Pair(412, b("")))
        assertNotEqual(r.headers["ETag"], tag)
        val (r_, body_) = ask("Range" to "bytes=1000-", "If_Range" to tag); r = r_; body = body_
        assertEqual(Pair(r.status, body), Pair(200, SOUND.reversedArray()), "the whole new file")
        assertEqual(ask("If_Match" to "W/${s(tag)}").first.status, 412)
    }

    @Test fun test_who_has_it_is_not_sent_it_again() {
        var (r, _) = ask()
        val tag = r.headers["ETag"]
        assertEqual(r.headers["Cache-Control"], "private, no-cache")
        for (has in listOf(tag, "W/${s(tag)}", "\"other\", ${s(tag)}", "*")) {
            for (more in listOf(dictOf(), dictOf("Range" to "bytes=10-"))) {
                val (r_, body_) = ask("If_None_Match" to has, *more.pairs); r = r_; val body = body_
                assertEqual(Triple(r.status, body, r.headers["ETag"]), Triple(304, b(""), tag), has)
            }
        }
        assertEqual(ask("If_None_Match" to "\"other\"").first.status, 200)
        assertEqual(ask("If_None_Match" to tag, "If_Match" to "\"other\"").first.status, 412)
    }

    @Test fun test_the_outline_is_made_for_whoever_fetches_it() {
        ask(method = "HEAD")
        ask("If_Match" to "\"old\"")
        ask("If_None_Match" to ask(method = "HEAD").first.headers["ETag"])
        ask("/media/1.flac", "GET")
        outline.assertNotCalled()
        ask()
        outline.assertCalledOnceWith(file, 60.5, false)
        ask("X_Forwarded_For" to "8.8.8.8")
        outline.assertCalledWith(file, 60.5, true)
    }

    @Test fun test_a_number_that_no_track_has() {
        for (way in listOf("/api/files/", "/media/")) {
            for (number in listOf("9".repeat(18), "9".repeat(19), "9".repeat(5000), "١")) {
                val path = way + urllib.parse.quote(number)
                assertEqual(ask(path + ".flac").first.status, 404, path.cut(0, 40))
            }
        }
    }

    @Test fun test_a_file_that_goes_just_then() {
        patch(libraries, "resolve", { path: Any? -> file.withName("gone.flac") }) {
            assertEqual(ask().first.status, 404)
        }
    }

    @Test fun test_head_and_nothing_there() {
        val (r, body) = ask(method = "HEAD")
        assertEqual(Triple(r.status, body, r.headers["Content-Length"]), Triple(200, b(""), "1024"))
        assertEqual(ask("/api/files/99.flac").first.status, 404)
        assertEqual(ask("/api/files/x").first.status, 404)
        file.unlink()
        assertEqual(ask().first.status, 404)
    }

    @Test fun test_written_over_while_it_is_sent() {
        write(ByteArray(64 * 1024) { it.toByte() }, 1_700_000_000.0)
        val real = original(files, "version"); val seen = mutableListOf<Any?>()

        fun version(size: Long, mtime: Double): Any? {
            seen.add(1)
            return real(size, mtime + (if (len(seen) > 3) 1 else 0))  // another date after two pieces
        }

        val cut = patch(handler, "CHUNK", 8192) { patch(files, "version", ::version) {
            val c = http.client.HTTPConnection(address.first, address.second, timeout = 10)
            addCleanup { c.close() }
            c.request("GET", "/api/files/1.flac")
            assertRaises<http.client.IncompleteRead> {
                c.getresponse().read()
            }
        } }
        assertEqual(len(cut.partial), 16384)
    }

    @Test fun test_a_seek_of_a_network_player_does_not_move_it() {
        patch(seektime, "timeOfByte", returnValue = 1.0) { patch(seektime, "byteAt", returnValue = Pair(200L, 30.0)) {
            seektime.hint(1, 30.0)
            addCleanup { seektime.dropHint(1) }
            var (r, body) = ask("Range" to "bytes=100-")
            assertEqual(r.headers["Content-Range"], "bytes 100-1023/1024")
            val (r_, body_) = ask("/media/1.flac", "GET", "Range" to "bytes=100-"); r = r_; body = body_
            assertEqual(Pair(r.headers["Content-Range"], body), Pair("bytes 200-1023/1024", SOUND.cut(200)), "a player still gets its place")
        } }
    }

    @Test fun test_the_network_players_get_what_they_always_did() {
        val dlna = mutableListOf(Pair("contentFeatures.dlna.org", didl.dlnaFeatures()), Pair("transferMode.dlna.org", "Streaming"))

        fun expected(length: Any?, part: Any? = null): List<Any?> {
            val head = mutableListOf(Pair("X-Content-Type-Options", "nosniff"), Pair("Content-Type", "audio/flac"), Pair("Content-Length", str(length)), Pair("Accept-Ranges", "bytes"))
            return head + (if (truthy(part)) listOf(Pair("Content-Range", part)) else listOf<Any?>()) + dlna
        }

        for ((headers, status, length, part) in listOf(
            listOf(dictOf(), 200, 1024, null),
            listOf(dictOf("Range" to "bytes=0-"), 206, 1024, "bytes 0-1023/1024"),
            listOf(dictOf("Range" to "bytes=1000-"), 206, 24, "bytes 1000-1023/1024"),
            listOf(dictOf("Range" to "bytes=0-99"), 206, 100, "bytes 0-99/1024"),
            listOf(dictOf("Range" to "bytes=-4"), 206, 4, "bytes 1020-1023/1024"),
            listOf(dictOf("Range" to "bytes=0-99", "If_Match" to "\"another\"", "If_Range" to "\"another\""), 206, 100, "bytes 0-99/1024"),
        )) {
            for (method in listOf("GET", "HEAD")) {
                val (r, body) = ask("/media/1.flac?e=7", method, *headers.pairs)
                val got = r.getheaders().filter { (k, _) -> k !in listOf("Server", "Date", "Connection") }
                assertEqual(Pair(r.status, got), Pair(status, expected(length, part)), Pair(method, headers))
                assertEqual(len(body), if (method == "GET") length else 0)
            }
        }
        assertEqual(ask("/media/1.flac", "GET", "Range" to "bytes=5000-").first.status, 416)
    }
}


class LoudnessTest : TestCase() {
    @Test fun test_the_list_says_how_loud_an_album_is() {
        val albums = with_(tempfile.TemporaryDirectory()) { d ->
            database.connect(Path(d) / "library.db", Path(d) / "user.db")
            val c = database.conn()
            for ((i, key) in listOf(Pair(1, "a"), Pair(2, "b"), Pair(3, "set\u001f1"))) {
                c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'X', ?)", i, key, key, key)
            }
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, album_id, album_disc, home_key) VALUES (1, 'd/1', 'd', 1, 1, 3, 2, 'd')")
            c.execute(
                "INSERT INTO set_discs (disc_key, album_key, album_id, position, name, title, artist, year, genre, folder, track_count, duration," +
                " format, added_at) VALUES ('d', 'set\u001f1', 9, 2, '', '', '', 0, '', 'd', 1, 1, '', 1)",
            )
            for ((key, lufs) in listOf(Pair("a", -9.876), Pair("b", null), Pair("d", -20.0))) {
                c.execute("INSERT INTO u.album_loudness (album_key, lufs, source, tracks, measured_at) VALUES (?, ?, 'r128', 1, 1)", key, lufs)
            }
            c.commit()
            database.listAlbums().associate { a -> a.int("id") to a }
        }!!
        assertEqual(albums[1]!!["loudness"], -9.88)
        assertNotIn("loudness", albums[2]!!)
        assertEqual(albums[3]!!["disc_loudness"], listOf(listOf(2, -20.0)))
    }
}
