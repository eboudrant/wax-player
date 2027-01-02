/** The owner's data: tags, likes, play counting rule, statistics, and survival across a rebuilt library. */
package test_userdata

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


class PlayRuleTest : TestCase() {
    @Test fun test_lastfm_rule() {
        assertFalse(userdata.countsAsPlay(10.0, 20.0))  // under 30 s: never
        assertFalse(userdata.countsAsPlay(59.0, 120.0))
        assertTrue(userdata.countsAsPlay(60.0, 120.0))  // half of a 2 min track
        assertFalse(userdata.countsAsPlay(239.0, 1200.0))
        assertTrue(userdata.countsAsPlay(240.0, 1200.0))  // 4 min of a 20 min track
        assertTrue(userdata.countsAsPlay(240.0, 0.0))  // unknown length: 4 min
    }
}


@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)  // as unittest runs them: each goes on from the one before
class UserDataTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var root: Path
        var saved: List<Any?> = listOf()
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            root = Path(tmp.name)
            val music = root / "music"
            saved = listOf(config.MUSIC_DIR, config.ART_DIR)
            config.MUSIC_DIR = music; config.ART_DIR = root / "art"
            config.ART_DIR.mkdir()
            for ((album, artist) in listOf(Pair("First Album", "Alpha"), Pair("Second Album", "Beta"))) {
                val d = music / "$artist - $album"
                d.mkdir(parents = true)
                for (n in listOf(1, 2)) {
                    subprocess.run(
                        listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=40", "-metadata", "title=$album song $n",
                         "-metadata", "artist=$artist", "-metadata", "album=$album", "-metadata", "track=$n", str(d / "0$n.flac")), check =
                        true,
                    )
                }
            }
            database.connect(root / "library.db", root / "user.db")
            scanner.scan(music)
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            config.MUSIC_DIR = saved[0] as Path; config.ART_DIR = saved[1] as Path
            tmp.cleanup()
        }
    }

    fun api(path: Any?, body: Any? = null): Any? {
        val data = if (body != null) json.dumps(body).encode() else null
        val req = urllib.request.Request(base + path, data = data, headers = if (truthy(data)) dictOf("Content-Type" to "application/json") else dictOf())
        return with_(urllib.request.urlopen(req)) { r ->
            json.loads(r.read())
        }
    }

    fun album(title: Any?): Any? {
        return items(api("/api/albums")).first { a -> eq(a["title"], title) }
    }

    @Test fun test_1_tags() {
        val first = album("First Album")
        val res = api("/api/albums/${s(first["id"])}/tags", dictOf("tags" to mutableListOf("late night", "  Late   Night ", "own on vinyl", "")))
        assertEqual(res["tags"], listOf("late night", "own on vinyl"))  // trimmed, duplicates (any case) and blanks dropped
        api("/api/albums/${s(album("Second Album")["id"])}/tags", dictOf("tags" to mutableListOf("late night")))
        assertEqual(api("/api/tags"), listOf(dictOf("tag" to "late night", "count" to 2), dictOf("tag" to "own on vinyl", "count" to 1)))
        assertEqual(album("First Album")["tags"], listOf("late night", "own on vinyl"))
        val ctx = assertRaises<urllib.error.HTTPError> {
            api("/api/albums/999999/tags", dictOf("tags" to mutableListOf("x")))
        }
        assertEqual(ctx.code, 404)
    }

    @Test fun test_2_likes() {
        val first = album("First Album")
        val track = api("/api/albums/${s(first["id"])}")["tracks"][1]
        api("/api/like", dictOf("kind" to "album", "id" to first["id"], "liked" to true))
        api("/api/like", dictOf("kind" to "track", "id" to track["id"], "liked" to true))
        assertTrue(album("First Album")["liked"])
        assertTrue(api("/api/albums/${s(first["id"])}")["tracks"][1]["liked"])
        assertEqual(api("/api/liked/tracks").map { t -> t["title"] }, listOf("First Album song 2"))
        api("/api/like", dictOf("kind" to "track", "id" to track["id"], "liked" to false))
        assertEqual(api("/api/liked/tracks"), listOf<Any?>())
        api("/api/like", dictOf("kind" to "track", "id" to track["id"], "liked" to true))  // liked again for the survival test
        val said = api("/api/player")["likes"]  // for the other screens: the last word on each, in order
        assertEqual(said.map { s -> Triple(s["kind"], s["id"], s["liked"]) }, listOf(Triple("album", first["id"], true), Triple("track", track["id"], true)))
        assertLess(said[0]["n"], said[1]["n"])
        val found = items(api("/api/search?q=first%20song")["tracks"]).associate { t -> t["title"] to t["liked"] }
        assertEqual(found, dictOf("First Album song 1" to 0, "First Album song 2" to 1))  // search shows the heart too
    }

    @Test fun test_3_plays_and_stats() {
        val first = api("/api/albums/${s(album("First Album")["id"])}")
        val second = api("/api/albums/${s(album("Second Album")["id"])}")
        for (t in listOf(first["tracks"][0], first["tracks"][0], first["tracks"][1], second["tracks"][0])) {
            userdata.recordPlay(long(t["id"]), "Evo")
        }
        val s = api("/api/stats")
        assertEqual(listOf(s["totals"]["plays"], s["totals"]["tracks"], s["totals"]["albums"], s["totals"]["artists"]), listOf(4, 3, 2, 2))
        assertAlmostEqual(s["totals"]["seconds"] as Number, 160, delta = 1)
        assertEqual(s["top_albums"].map { a -> Pair(a["album"], a["plays"]) }, listOf(Pair("First Album", 3), Pair("Second Album", 1)))
        assertEqual(Pair(s["top_tracks"][0]["title"], s["top_tracks"][0]["plays"]), Pair("First Album song 1", 2))
        assertEqual(s["top_artists"][0], dictOf("artist" to "Alpha", "plays" to 3, "tracks" to 2))
        assertEqual(len(s["recent"]), 4)
        assertEqual(album("First Album")["plays"], 3)
        assertEqual(api("/api/albums/${s(first["id"])}")["tracks"].map { t -> t["plays"] }, listOf(2, 1))
        assertEqual(api("/api/stats?days=7")["totals"]["plays"], 4)
    }

    @Test fun test_5_library_stats() {
        val s = api("/api/stats/library")
        assertEqual(listOf("albums", "tracks", "artists", "folders").associate { k -> k to s["totals"][k] }, dictOf("albums" to 2, "tracks" to 4, "artists" to 2, "folders" to 1))
        assertAlmostEqual(s["totals"]["duration"] as Number, 160, delta = 2)
        assertGreater(s["totals"]["size"], 0)
        assertEqual(s["formats"].map { f -> Pair(f["label"], f["tracks"]) }, listOf(Pair("FLAC", 4)))
        assertEqual(s["quality"], listOf(dictOf("label" to "CD quality", "count" to 4)))
        assertEqual(s["resolutions"], listOf(dictOf("label" to "16 bit / 44.1 kHz", "count" to 4)))
        assertEqual(s["decades"], listOf(dictOf("label" to "Unknown", "count" to 2)))  // no date tags
        assertEqual(s["artists"].map { a -> a["label"] }.sorted(), listOf("Alpha", "Beta"))
        assertEqual(s["yours"]["liked_albums"], 1)
        assertEqual(s["yours"]["liked_tracks"], 1)
        assertEqual(s["yours"]["tagged_albums"], 2)
        assertEqual(s["yours"]["never_played"], 0)
        assertEqual(s["folders"][0]["tracks"], 4)
        assertIn(s["longest_album"]["title"], Pair("First Album", "Second Album"))
    }

    @Test fun test_6_quality_and_genres() {
        assertEqual(libstats.qualityOf("MP3", 44100, 0), "Lossy")
        assertEqual(libstats.qualityOf("FLAC", 44100, 16), "CD quality")
        assertEqual(libstats.qualityOf("FLAC", 48000, 24), "Hi-res")
        assertEqual(libstats.qualityOf("WAV", 96000, 16), "Hi-res")
        assertEqual(libstats.qualityOf("FLAC", 0, 0), "Unknown")
        database.conn().execute("UPDATE albums SET genre = 'electronic, Ambient' WHERE title = 'First Album'")
        database.conn().execute("UPDATE albums SET genre = 'Electronic' WHERE title = 'Second Album'")
        val genres = items(libstats.libraryStats()["genres"]).associate { g -> g["label"] to g["count"] }
        assertEqual(genres, dictOf("Electronic" to 2, "Ambient" to 1))  // split on commas, one genre whatever the case
    }

    @Test fun test_7_track_list() {
        val r = api("/api/tracks?sort=title")
        assertEqual(r["total"], 4)
        assertEqual(r["tracks"].map { t -> t["title"] }, listOf("First Album song 1", "First Album song 2", "Second Album song 1", "Second Album song 2"))
        assertEqual(api("/api/tracks?sort=title&desc=1&limit=2")["tracks"].map { t -> t["title"] }, listOf("Second Album song 2", "Second Album song 1"))
        val page = api("/api/tracks?sort=title&offset=3&limit=2")
        assertEqual(Pair(page["total"], page["tracks"].map { t -> t["title"] }), Pair(4, listOf("Second Album song 2")))
        val plays = api("/api/tracks?sort=plays&desc=1")["tracks"]
        assertEqual(plays.cut(0, 2).map { t -> Pair(t["title"], t["plays"]) }, listOf(Pair("First Album song 1", 2), Pair("First Album song 2", 1)))  // ties: album order
        assertIsNone(items(plays).last()["last_played"])
        assertEqual(items(plays).last()["title"], "Second Album song 2")
        val found = api("/api/tracks?q=second%20song%202")
        assertEqual(Pair(found["total"], found["tracks"][0]["album"]), Pair(1, "Second Album"))
        assertEqual(api("/api/tracks?sort=nonsense")["total"], 4)  // unknown sort: artist order
        database.conn().execute("UPDATE tracks SET mtime = 1000 + id")  // added in the order of their ids
        val newest = api("/api/tracks")["tracks"].map { t -> t["id"] }
        assertEqual(newest, newest.sorted().reversed())  // no sort asked for: the newest first
        assertEqual(api("/api/tracks?sort=added")["tracks"].map { t -> t["id"] }, newest.sorted())  // a sort is ascending unless desc=1
    }

    /** library.db is a cache: deleting it and rescanning must keep tags, likes and plays. */
    @Test fun test_4_survives_a_rebuilt_library() {
        for (f in root.glob("library.db*")) {
            f.unlink()
        }
        database.connect(root / "library.db", root / "user.db")
        scanner.scan(config.MUSIC_DIR)
        val first = album("First Album")
        assertEqual(Triple(first["tags"], first["liked"], first["plays"]), Triple(listOf("late night", "own on vinyl"), true, 3))
        assertEqual(api("/api/liked/tracks").map { t -> t["title"] }, listOf("First Album song 2"))
        assertEqual(api("/api/stats")["totals"]["plays"], 4)
    }
}


/** What is said of likes, tags, plays and old names, without music. */
class KeptTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        database.connect(Path(tmp.name) / "library.db", Path(tmp.name) / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'k', 'Album', 'Artist', 'A')")
        c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, album_id, duration) VALUES (1, 'A/1.flac', 'A', 0, 0, 'One', 1, 200)")
        c.commit()
    }

    fun count(table: Any?): Any? {
        return database.query("SELECT COUNT(*) AS n FROM u.${s(table)} /* every profile */")[0]["n"]
    }

    @Test fun test_a_like_of_what_is_not_there_or_of_no_such_kind_is_refused() {
        assertRaises<KeyError> {
            userdata.setLike("track", 9, true)
        }
        assertRaisesRegex<ValueError>("album, track or episode") {
            userdata.setLike("artist", 1, true)
        }
        assertEqual(count("likes"), 0)
    }

    @Test fun test_a_play_of_a_track_that_left_is_not_counted() {
        userdata.recordPlay(9)
        assertEqual(count("plays"), 0)
        userdata.recordPlay(1, "den")
        assertEqual(count("plays"), 1)
    }

    @Test fun test_a_tag_said_late_does_not_undo_what_was_said_after_it() {
        database.lock().hold {
            val c = database.conn()
            assertTrue(userdata.tagAt(c, "main", "k", "Jazz", true, 100.0))
            assertTrue(userdata.tagAt(c, "main", "k", "Jazz", false, 200.0))
            assertFalse(userdata.tagAt(c, "main", "k", "Jazz", true, 150.0))
            c.commit()
        }
        assertEqual(database.query("SELECT tag FROM u.album_tags"), listOf<Any?>())
    }

    @Test fun test_a_name_moved_to_itself_is_not_an_old_one() {
        database.lock().hold {
            val c = database.conn()
            userdata._newNames(c, "track", listOf(Pair("a", "a"), Pair("b", "c")))
            c.commit()
        }
        assertEqual(database.query("SELECT old, new FROM u.old_names").map { r -> Pair(r["old"], r["new"]) }, listOf(Pair("b", "c")))
    }
}
