/** What clients count on (shared/api.json), asked of the real server: tests/shared.test.js asks the same of the demo's fake API. */
package test_shared

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

val SHARED = Path(__test__).parent.parent / "shared"
val API = json.loads((SHARED / "api.json").readText(encoding = "utf-8"))
val KINDS: Map<String, (Any?) -> Boolean> = mapOf(
    "string" to { v -> v is String }, "number" to { v -> v is Int || v is Long || v is Double || v is Boolean }, "boolean" to { v -> v is Boolean },
)


/** What is wrong with a value, against a shape of api.json: [] when nothing is. */
fun wrong(value: Any?, shape: Any?, at: String): List<String> {
    if (shape is List<*>) {
        return if (value is List<*>) value.withIndex().flatMap { (i, v) -> wrong(v, shape[0], "$at[$i]") } else listOf("$at is not a list")
    }
    val named = shape as String
    if (named.endsWith("?")) {
        return if (value == null) listOf() else wrong(value, named.cut(0, -1), at)
    }
    if (named == "any") {
        return listOf()
    }
    if (named in KINDS) {
        val good = KINDS.getValue(named)(value) && (named == "boolean" || value !is Boolean)
        return if (good) listOf() else listOf("$at is ${repr(value)}, not a $named")
    }
    if (value !is Map<*, *>) {
        return listOf("$at is not a $named")
    }
    val sometimes = (API["sometimes"] as Dict).get(named, dictOf() as Any?) as Dict
    val fields = API["types"][named].entries + sometimes.entries.filter { (k, _) -> value.containsKey(k) }.map { (k, s) -> Pair<Any?, Any?>(k, s) }
    return fields.flatMap { (k, s) -> (if (value.containsKey(k)) wrong(value[k], s, "$at.${str(k)}") else listOf("$at.${str(k)} is missing")) }
}


class VersionsTest : TestCase() {
    @Test fun test_versions_are_said_as_the_apps_say_them() {
        for ((number, said) in json.loads((SHARED / "cases/versions.json").readText(encoding = "utf-8"))["names"].entries) {
            assertEqual(versions.name(number as String), said)
        }
    }
}


open class SharedTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: List<Any?> = listOf()
        lateinit var httpd: http.server.ThreadingHTTPServer
        @BeforeClass @JvmStatic fun setUpClass() {
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            (root / "music").mkdir()
            saved = listOf(config.DATA_DIR, config.MUSIC_DIR, config.METADATA_ONLINE, renderers.SETTINGS_FILE)
            config.DATA_DIR = root; config.MUSIC_DIR = root / "music"; config.METADATA_ONLINE = false; renderers.SETTINGS_FILE = root / "settings.json"
            val shows = patcher(podcasts, "ready", { true })  // an experiment, off at first
            shows.start()
            addClassCleanup { shows.stop() }
            database.connect(root / "library.db", root / "user.db")
            val c = database.conn()
            // an album with all its tags, and one with as few as the scanner leaves
            c.execute(
                "INSERT INTO albums (id, key, title, artist, year, genre, format, folder, track_count)" +
                " VALUES (1, 'A\u001fa', 'Album', 'Artist', 1999, 'Jazz', 'FLAC', 'A', 1)",
            )
            c.execute("INSERT INTO albums (id, key, title, artist, folder, track_count) VALUES (10, 'B\u001fb', 'Bare', 'Artist', 'B', 1)")
            for ((n, folder) in listOf(Pair(1, "A"), Pair(10, "B"), Pair(102, "A"))) {
                c.execute(
                    "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_id) VALUES (?, ?, ?, 0, 0, 'The Song', 'Artist', 'Album', ?)",
                    n, "$folder/$n.flac", folder, if (folder == "A") 1 else n,
                )
            }
            c.execute(  // a second copy of the first
                "INSERT INTO albums (id, key, title, artist, year, genre, format, folder, track_count)" +
                " VALUES (11, 'C\u001fa', 'Album', 'Artist', 1999, 'Jazz', 'FLAC', 'C', 1)",
            )
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, album_id)" +
                " VALUES (11, 'C/1.flac', 'C', 0, 0, 'The Song', 'Artist', 'Album', 11)",
            )
            c.execute("UPDATE tracks SET home_key = (SELECT key FROM albums a WHERE a.id = album_id)")
            c.execute("INSERT INTO tracks_fts(tracks_fts) VALUES ('rebuild')")
            c.commit()
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            httpd.serverClose()
            config.DATA_DIR = saved[0] as Path; config.MUSIC_DIR = saved[1] as Path; config.METADATA_ONLINE = saved[2] as Boolean; renderers.SETTINGS_FILE = saved[3] as Path
            tmp.cleanup()
        }
    }

    open fun ask(method: Any?, path: Any?, body: Any? = null): Any? {
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        c.request(method as String, path as String, if (truthy(body)) json.dumps(body) else null, if (truthy(body)) dictOf("Content-Type" to "application/json") else dictOf())
        val r = c.getresponse()
        assertEqual(r.status, 200, path)
        val out = json.loads(r.read())
        c.close()
        return out
    }

    @Test open fun test_the_server_answers_in_the_shapes_of_api_json() {
        ask("POST", "/api/albums/1/tags", dictOf("tags" to mutableListOf("car")))
        ask("POST", "/api/like", dictOf("kind" to "track", "id" to 1, "liked" to true))
        metadata.store("C\u001fa", dictOf("status" to "found", "mbid" to "00000001-0000-4000-8000-000000000000"))
        labels._store("C\u001fa", "00000001-0000-4000-8000-000000000000", listOf(dictOf("id" to "", "name" to "Lopsided Lantern")), "1999")
        history.openListen(1, 0.0, "Living Room")
        val ours = dictOf("name" to "Sunday", "track_ids" to mutableListOf(1, 1, 10), "id" to "fake-playlist-0001")
        assertEqual(wrong(ask("POST", "/api/playlists", ours), "PlaylistAdded", "a new playlist"), listOf<Any?>())
        ask("POST", "/api/playlists", dictOf(*ours.pairs, "id" to "fake-playlist-0002"))
        ask("POST", "/api/playlists/fake-playlist-0002/delete", dictOf("sure" to true))
        val c = database.conn()
        c.execute("UPDATE u.playlist_tracks SET track_path = 'gone.flac' WHERE item = 2")
        c.execute("INSERT INTO u.podcasts (id, feed, title) VALUES (1, 'https://radio.example/feed', 'Night Drive')")
        c.execute("INSERT INTO u.podcast_follows (profile, podcast, since) VALUES ('main', 1, 0)")
        c.execute(
            "INSERT INTO u.podcast_episodes (id, podcast, key, url, title, notes, links, published, duration, seen, place)" +
            " VALUES (1065, 1, 'a', 'https://radio.example/a.mp3', 'Rain', '', 'https://radio.example/', 1, 1800, 1, 0)",
        )
        c.execute("INSERT INTO u.podcast_places (profile, episode, position, played, changed) VALUES ('main', 1065, 60, 0, 1)")
        c.execute("INSERT INTO u.podcast_likes (profile, episode, liked, since, changed) VALUES ('main', 1065, 1, 1, 1)")
        c.execute("INSERT INTO u.podcast_marks (profile, id, episode, position, color, changed) VALUES ('main', ?, 1065, 60, 'blue', 1)", "a".repeat(32))
        c.commit()
        val outline = dictOf("duration" to 3.0, "points" to mutableListOf(0, 180, 255))
        val levels = dictOf("rate" to 20, "duration" to 3.0, "frames" to 1, "levels" to "yMjc3A==")
        patch(  // no music here
            libraries, "resolve", returnValue = Path("song.flac")) { patch(
            waveform, "get", returnValue = outline) { patch(
            meters, "get", returnValue = levels) {
            for ((route, about) in API["routes"].entries) {
                val answer = ask("GET", route)
                assertTrue(answer or { (route == "/api/sets/suggestions") }, route)  // nothing to group here
                for (key in listOf("tracks", "items")) {
                    if ((answer is Map<*, *>) && key in answer && "queue" !in route) {
                        assertTrue(answer[key], route)  // an empty list has every shape
                    }
                }
                assertEqual(wrong(answer, about["answer"], route as String), listOf<Any?>())
            }
        } } }
    }

    @Test fun test_what_a_client_tells_later_is_answered_in_its_shape() {
        val line = dictOf("id" to "a-line-of-a-client-1", "what" to "like", "at" to time.time(), "profile" to "main", "kind" to "album", "key" to "A\u001fa", "on" to true)
        val answer = ask("POST", "/api/outbox", dictOf("server" to database.serverId(), "now" to time.time(), "before" to null, "lines" to mutableListOf(line, dictOf(*line.pairs, "id" to "?"))))
        assertEqual(wrong(answer, "OutboxAnswer", "outbox"), listOf<Any?>())
        assertEqual(answer["lines"].map { a -> a["is"] }, listOf("taken", "refused"))
    }

    @Test fun test_a_device_test_and_a_calibration_answer_in_their_shapes() {
        val run = devicetest.Run(null, null, dictOf())
        assertEqual(wrong(run.json(), "TestRun", "test"), listOf<Any?>())
        run.ask = dictOf("id" to "q", "kind" to "beeps")
        run.tone = dictOf("kind" to "beeps", "uri" to "", "length" to 1.0, "cut" to null)
        run.held = 0.5
        assertEqual(wrong(run.json(), "TestRun", "test"), listOf<Any?>())
        assertEqual(wrong(calibrate.Run(null, dictOf()).result(), "ClickRun", "clicks"), listOf<Any?>())
    }

    @Test open fun test_hello_says_who_answers() {
        assertEqual(ask("GET", "/api/hello"),
            dictOf(
                "app" to "wax-player",
                "api" to hello.API,
                "version" to config.VERSION,
                "can" to (hello.CAN + listOf("podcasts", "episode_lines", "episode_likes", "bookmarks", "episodes_in_lists", "bookmarks_all")).toMutableList(),
                "library" to database.libraryId(),
                "server" to database.serverId(),
            ),
        )
    }
}
