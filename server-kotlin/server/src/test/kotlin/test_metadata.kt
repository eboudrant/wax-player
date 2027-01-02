/** Album editorial: MusicBrainz matching, Wikipedia sections, storage. Offline: HTTP answers are canned fake data. */
package test_metadata

import base.*
import fake_services.Services
import fake_services.leadsTo
import fake_services.reply
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")

val ARTICLE = """The Fake Album is the second studio album by the fictional duo Test Artist.

It was well received.

== Background ==
The duo wrote it in a lighthouse.

=== Recording ===
Recorded on a single night.

== Track listing ==
1. Song one

== Critical reception ==
Critics liked the fake songs.

== References ==
"""


/** http_json replacement: the first key contained in the URL wins. */
fun fakeHttp(answers: Dict): Any? {
    fun get(url: Any?, tries: Any?, most: Any?): Any? {
        for ((key, value) in answers) {
            if (key in url) {
                if (value is Exception) {
                    throw value
                }
                return value
            }
        }
        return dictOf()
    }

    return ::get
}


fun mbSearch(title: String = "The Fake Album", artist: String = "Test Artist", score: Int = 100): Any? {
    return dictOf("release-groups" to mutableListOf(dictOf("id" to "rg-1", "score" to score, "title" to title, "primary-type" to "Album",
                                "first-release-date" to "1999-05-01", "artist-credit" to mutableListOf(dictOf("name" to artist)))))
}


val MB_DETAIL = dictOf(
    "first-release-date" to "1999-05-01",
    "primary-type" to "Album",
    "genres" to mutableListOf(dictOf("name" to "ambient", "count" to 3), dictOf("name" to "downtempo", "count" to 5)),
    "relations" to mutableListOf(
        dictOf("type" to "wikidata", "url" to dictOf("resource" to "https://www.wikidata.org/wiki/Q42")),
        dictOf("type" to "discogs", "url" to dictOf("resource" to "https://www.discogs.com/master/1")),
        dictOf("type" to "discogs", "url" to dictOf("resource" to "https://www.discogs.com/release/2")),
        dictOf("type" to "allmusic", "url" to dictOf("resource" to "https://www.allmusic.com/album/mw1")),
        dictOf("type" to "review", "url" to dictOf("resource" to "https://example.org/review-a")),
        dictOf("type" to "review", "url" to dictOf("resource" to "https://example.org/review-b")),
        dictOf("type" to "lyrics", "url" to dictOf("resource" to "https://example.org/lyrics")),
    ),
)


fun wikidata(vararg langs: Any?): Any? {
    return dictOf("entities" to dictOf("Q42" to dictOf("sitelinks" to langs.associate { lang -> "${s(lang)}wiki" to dictOf("title" to "The Fake Album") }.toMutableMap())))
}


fun wikiPage(text: Any? = ARTICLE): Any? {
    return dictOf("query" to dictOf("pages" to mutableListOf(dictOf("title" to "The Fake Album", "extract" to text))))
}


class ParsingTest : TestCase() {
    @Test fun test_clean_title() {
        assertEqual(metadata.cleanTitle("Colours (Japan)"), "Colours")
        assertEqual(metadata.cleanTitle("Moon Safari [Deluxe Edition]"), "Moon Safari")
        assertEqual(metadata.cleanTitle("Album (2011 Remaster) [FLAC]"), "Album")
        assertEqual(metadata.cleanTitle("Pacific State - Hidden Place EP"), "Pacific State - Hidden Place EP")
        assertEqual(metadata.cleanTitle("Sea - EP"), "Sea")
    }

    @Test fun test_sections() {
        val (lead, sections) = metadata.splitSections(ARTICLE)
        assertTrue(lead.startsWith("The Fake Album is"))
        assertEqual(sections.map { s -> s["title"] }, listOf("Background", "Critical reception"))  // no track listing, no references
        assertIn("Recorded on a single night.", sections[0]["text"])  // sub-section merged into its section
    }
}


class FetchTest : TestCase() {
    @Test fun test_found_with_links_and_wikipedia() {
        val answers = dictOf("release-group/?" to mbSearch(), "release-group/rg-1" to MB_DETAIL, "wikidata.org" to wikidata("en", "fr"), "en.wikipedia.org" to wikiPage())
        var info: Any? = null
        patch(metadata, "httpJson", fakeHttp(answers)) {
            info = metadata.fetchAlbumInfo("The Fake Album (Remastered)", "Test Artist")
        }
        assertEqual(Triple(info["status"], info["first_release_date"], info["primary_type"]), Triple("found", "1999-05-01", "Album"))
        assertEqual(info["genres"], listOf("downtempo", "ambient"))  // most voted first
        assertEqual(info["links"].map { link -> link["type"] }, listOf("MusicBrainz", "Wikidata", "Discogs", "AllMusic", "Review", "Review"))
        assertEqual(Pair(info["wikipedia_lang"], info["wikipedia_url"]), Pair("en", "https://en.wikipedia.org/wiki/The_Fake_Album"))
        assertEqual(info["sections"].map { s -> s["title"] }, listOf("Background", "Critical reception"))
    }

    @Test fun test_other_language_when_no_english_article() {
        val answers = dictOf("release-group/?" to mbSearch(), "release-group/rg-1" to MB_DETAIL, "wikidata.org" to wikidata("fr"), "fr.wikipedia.org" to wikiPage())
        var info: Any? = null
        patch(metadata, "httpJson", fakeHttp(answers)) { patch(config, "METADATA_LANG", "en") {
            info = metadata.fetchAlbumInfo("The Fake Album", "Test Artist")
        } }
        assertEqual(info["wikipedia_lang"], "fr")
    }

    @Test fun test_no_match() {
        for (search in listOf(mbSearch(score = 60), mbSearch(title = "Something Else"), mbSearch(artist = "Another Band"), dictOf())) {
            patch(metadata, "httpJson", fakeHttp(dictOf("release-group/?" to search))) {
                assertEqual(metadata.fetchAlbumInfo("The Fake Album", "Test Artist")["status"], "not_found")
            }
        }
    }

    @Test fun test_compilation_ignores_artist() {
        patch(metadata, "httpJson", fakeHttp(dictOf("release-group/?" to mbSearch(artist = "Various Artists"), "release-group/rg-1" to dictOf()))) {
            assertEqual(metadata.fetchAlbumInfo("The Fake Album", "Various Artists")["status"], "found")
        }
    }

    /** A compilation called like many other albums: a same-titled album of some band is not it. */
    @Test fun test_compilation_needs_various_artists_or_the_folder_artist() {
        val other = mbSearch(title = "On the Way Home", artist = "Some Old Band")
        patch(metadata, "httpJson", fakeHttp(dictOf("release-group/?" to other))) {
            assertEqual(metadata.fetchAlbumInfo("On The Way Home", "Various Artists")["status"], "not_found")
            assertEqual(metadata.fetchAlbumInfo("On The Way Home", "")["status"], "not_found")
        }
        // the folder names the DJ: a second search with the folder's other words finds the mix credited to them
        val mix = mbSearch(title = "Fabric Presents Fake DJ: On the Way Home", artist = "Fake DJ")
        val answers = dictOf("artist%3A%28fabric+presents+fake+dj%29" to mix, "release-group/?" to other, "release-group/rg-1" to dictOf())
        assertNotIn("on+the+way+home", "artist%3A%28fabric+presents+fake+dj%29")
        var info: Any? = null
        patch(metadata, "httpJson", fakeHttp(answers)) {
            info = metadata.fetchAlbumInfo("On The Way Home", "Various Artists", "Bandcamp/fabric presents Fake DJ - On The Way Home")
        }
        assertEqual(info["status"], "found")
    }

    @Test fun test_of_a_series_not_another_one() {
        fun rg(title: Any?, artist: Any?): Any? {
            return dictOf("id" to title, "score" to 100, "title" to title, "first-release-date" to "1997", "artist-credit" to mutableListOf(dictOf("name" to artist)))
        }

        for (artist in listOf("Various Artists", "Mara")) {
            val found = mutableListOf(rg("Desk Lamp Office 2007", artist), rg("Desk Lamp Office 98", artist))
            patch(metadata, "httpJson", fakeHttp(dictOf("release-group/?" to dictOf("release-groups" to found)))) {
                assertIsNone(metadata.findReleaseGroup("Desk Lamp Office 97", artist), artist)
                assertEqual(metadata.findReleaseGroup("Desk Lamp Office 98", artist)["id"], "Desk Lamp Office 98")
            }
        }
        assertFalse(metadata.otherNumber("Night Bus 2 2011", "Night Bus 2"), "a year that somebody added")
        val results = mutableListOf(dictOf("id" to 7, "title" to "Various - Desk Lamp Office 2007", "year" to "2007"), dictOf("id" to 8, "title" to "Various - Desk Lamp Office 97", "year" to "1997"))
        assertEqual(discogs._best(results, "Desk Lamp Office 97", "Various Artists", "", 0), 8)
        assertEqual(discogs._best(results.cut(0, 1), "Desk Lamp Office 97", "Various Artists", "", 0), 0)
    }

    @Test fun test_compilation_year_picks_between_same_titles() {
        fun rg(id_: Any?, date: Any?): Any? {
            return dictOf("id" to id_, "score" to 100, "title" to "Fake Intelligence", "first-release-date" to date, "artist-credit" to mutableListOf(dictOf("name" to "Various Artists")))
        }

        patch(metadata, "httpJson", fakeHttp(dictOf("release-group/?" to dictOf("release-groups" to mutableListOf(rg("new", "2018"), rg("old", "1992-07-06")))))) {
            assertEqual(metadata.findReleaseGroup("Fake Intelligence", "Various Artists", "Warp/Fake Intelligence (1992)")["id"], "old")
            assertEqual(metadata.findReleaseGroup("Fake Intelligence", "Various Artists", "x", 2018)["id"], "new")
        }
    }

    @Test fun test_https_only() {
        assertRaises<ValueError> {
            metadata.httpJson("http://musicbrainz.org/ws/2/")
        }
    }
}


@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)  // as unittest runs them: each goes on from the one before
class StorageTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        var saved: List<Path> = listOf()
        var albumId: Any? = null
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            saved = listOf(config.MUSIC_DIR, config.ART_DIR)
            config.MUSIC_DIR = root / "music"; config.ART_DIR = root / "art"
            config.ART_DIR.mkdir()
            val d = config.MUSIC_DIR / "Test Artist - The Fake Album"
            d.mkdir(parents = true)
            subprocess.run(listOf(FFMPEG, "-v", "error", "-f", "lavfi", "-i", "sine=duration=2", "-metadata", "title=Song one", "-metadata", "artist=Test Artist",
                            "-metadata", "album=The Fake Album", str(d / "01.flac")), check = true)
            database.connect(root / "library.db", root / "user.db")
            patch(metadata, "requestPass") {
                scanner.scan(config.MUSIC_DIR)
            }
            albumId = database.listAlbums()[0]["id"]
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            httpd.shutdown()
            config.MUSIC_DIR = saved[0]; config.ART_DIR = saved[1]
            tmp.cleanup()
        }
    }

    @Test fun test_1_error_then_retry_then_found() {
        assertEqual(metadata.albumsToFetch(), listOf(albumId))  // never looked up
        patch(metadata, "httpJson", fakeHttp(dictOf("musicbrainz.org" to OSError("network down")))) {
            assertEqual(metadata.enrich(long(albumId))["status"], "error")
        }
        assertEqual(metadata.albumsToFetch(), listOf<Any?>())  // errors wait a day
        patch(time, "time", returnValue = time.time() + 2 * 86400) {
            assertEqual(metadata.albumsToFetch(), listOf(albumId))
        }

        val answers = dictOf("release-group/?" to mbSearch(), "release-group/rg-1" to MB_DETAIL, "wikidata.org" to wikidata("en"), "en.wikipedia.org" to wikiPage())
        var album: Any? = null
        patch(metadata, "httpJson", fakeHttp(answers)) {
            val req = urllib.request.Request(
                "$base/api/albums/${s(albumId)}/info/refresh", data = b("{}"), method = "POST", headers = dictOf("Content-Type" to "application/json"),
            )
            with_(urllib.request.urlopen(req)) { r ->
                album = json.loads(r.read()) as Dict
            }
        }
        assertEqual(album["info"]["status"], "found")
        assertTrue((album["info"]["lead"] as String).startsWith("The Fake Album is"))
        assertNotIn("key", album)
        assertEqual(metadata.albumsToFetch(), listOf<Any?>())  // found: not looked up again
    }

    @Test fun test_2_failed_refresh_keeps_what_was_found() {
        var info: Any? = null
        patch(metadata, "httpJson", fakeHttp(dictOf("musicbrainz.org" to OSError("network down")))) {
            info = metadata.enrich(long(albumId))
        }
        assertEqual(info["status"], "found")
        assertTrue((info["lead"] as String).startsWith("The Fake Album is"))
    }

    @Test fun test_4_compilations_matched_by_an_older_version_are_looked_up_again() {
        database.conn().execute("UPDATE albums SET artist = 'Various Artists' WHERE id = ?", albumId)
        try {
            val key = userdata.albumKey(long(albumId))
            metadata.store(key, dictOf("status" to "found", "mbid" to "old"))  // no match version: matched on the title alone
            assertEqual(metadata.albumsToFetch(), listOf(albumId))
            metadata.store(key, dictOf("status" to "found", "mbid" to "new", "match" to metadata.MATCH_VERSION))
            assertEqual(metadata.albumsToFetch(), listOf<Any?>())
        } finally {
            database.conn().execute("UPDATE albums SET artist = 'Test Artist' WHERE id = ?", albumId)
        }
    }

    @Test fun test_5_new_match_drops_the_automatic_cover_of_the_old_one() {
        val key = userdata.albumKey(long(albumId))
        val answers = dictOf("release-group/?" to mbSearch(), "release-group/rg-1" to MB_DETAIL)
        for ((auto, kept) in listOf(Pair(true, false), Pair(false, true))) {  // a cover the owner chose stays
            metadata.store(key, dictOf("status" to "found", "mbid" to "some-other-album", "match" to metadata.MATCH_VERSION))
            covers._store(key, "fake0123456789ab", "musicbrainz", "https://example.org/front", auto = auto)
            patch(metadata, "httpJson", fakeHttp(answers)) {
                assertEqual(metadata.enrich(long(albumId))["mbid"], "rg-1")
            }
            assertEqual(covers.chosen(key) != null, kept)
        }
        covers._store(key, "fake0123456789ab", "musicbrainz", "https://example.org/front", auto = true)
        patch(metadata, "httpJson", fakeHttp(answers)) {
            metadata.enrich(long(albumId))  // same match: the cover stays
        }
        assertIsNotNone(covers.chosen(key))
    }

    @Test fun test_3_status_reports_progress() {
        with_(urllib.request.urlopen("$base/api/status")) { r ->
            assertIn("album_info", json.loads(r.read()))
        }
    }
}


/** How often MusicBrainz and Wikipedia are asked again, and when never. No request leaves this machine and nothing sleeps. */
class AskingTest : TestCase() {
    lateinit var slept: MutableList<Any?>
    lateinit var asked: List<String>

    override fun setUp() {
        slept = mutableListOf()
        for (p in listOf(patcher(time, "sleep", { seconds: Any? -> slept.add(seconds) }), patcher(metadata, "_mbLast", 0.0))) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun get(vararg answers: Any, url: String = "https://www.wikidata.org/x", tries: Int = 3, most: Long = fetching.MOST): Any? {
        return with_(Services(*answers)) { s ->
            asked = s.asked
            metadata.httpJson(url, tries = tries, most = most)
        }
    }

    @Test fun test_only_https_and_only_the_services_it_knows() {
        assertRaisesRegex<ValueError>("non-HTTPS") {
            get(url = "http://www.wikidata.org/x")
        }
        assertEqual(asked, listOf<Any?>())
        for ((url, said) in listOf(Pair("https://example.invalid/", "not an address that is asked"), Pair("https://www.wikidata.org/x", "leads to another place"))) {
            subTest("url" to url) { assertRaisesRegex<OSError>(said) {
                get(leadsTo("https://example.invalid/"), reply(200, b("{}")), url = url, tries = 1)
            } }
            assertNotIn("https://example.invalid/", asked)
        }
    }

    @Test fun test_a_busy_server_is_asked_again_a_little_later() {
        assertEqual(get(reply(503), reply(429), reply(200, b("{\"a\": 1}"))), dictOf("a" to 1))
        assertEqual(slept, listOf(2, 4))
    }

    @Test fun test_after_the_last_try_the_failure_is_told() {
        for ((told, fault, isIt) in listOf<Triple<String, Any, (Throwable) -> Boolean>>(
            Triple("HTTPError", reply(500)) { e -> e is urllib.error.HTTPError },
            Triple("URLError", urllib.error.URLError("down")) { e -> e is urllib.error.URLError },
            Triple("TimeoutError", TimeoutError()) { e -> e is TimeoutError },
        )) {
            subTest(told) {
                val e = assertRaises<Throwable> {
                    get(*Array(4) { fault })
                }
                assertTrue(isIt(e), e)
            }
            assertEqual(len(asked), 3, told)
        }
    }

    @Test fun test_what_is_not_there_is_nothing_and_what_is_refused_is_not_asked_again() {
        assertEqual(get(reply(404)), dictOf())
        val e = assertRaises<urllib.error.HTTPError> {
            get(reply(403), reply(200, b("{}")))
        }
        assertEqual(Triple(e.code, len(asked), slept), Triple(403, 1, listOf<Any?>()))
    }

    @Test fun test_too_long_an_answer_is_not_asked_for_again() {
        assertRaises<metadata.TooLong> {
            get(reply(200, b("{\"a\": 12345}")), reply(200, b("{}")), most = 4)
        }
        assertEqual(len(asked), 1)
        assertEqual(get(reply(200, b("{}")), most = 4), dictOf())
    }

    @Test fun test_no_tries_is_no_answer() {
        assertEqual(get(tries = 0), dictOf())
    }
}


/** The pass over the albums and the thread that runs it. */
class PassTest : TestCase() {
    override fun setUp() {
        for (p in listOf(patcher(metadata, "_again", mutableSetOf<Long>()), patcher(metadata, "_trigger", threading.Event()))) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    @Test fun test_the_found_ones_are_counted_and_a_corrected_album_comes_first() {
        val done = mutableListOf<Any?>()

        fun enrich(i: Long): Any? {
            done.add(i)
            if (i == 1L) {
                metadata.lookAgain(9)
            }
            return if (i != 3L) dictOf("status" to (if (i == 1L) "found" else "not_found")) else null
        }

        patch(metadata, "enrich", ::enrich) { _ -> patch(metadata, "albumsToFetch", returnValue = listOf(1L, 2L, 3L)) { _ -> patch(discogs, "refresh") { refresh ->
            assertEqual(metadata.runPass(), 3)
            refresh.assertCalledOnceWith(9)
        } } }
        assertEqual(done, listOf(1, 9, 2, 3))
        assertEqual(listOf("running", "done", "total", "found").associate { k -> k to metadata._state[k] }.toMutableMap(), dictOf("running" to false, "done" to 3, "total" to 3, "found" to 1))
    }

    fun thread(rounds: Int, online: Boolean = true, boxes: Any = true, albums: Int = 2): Pair<List<String>, String> {
        class Stop(words: String = "") : BaseException(words)

        val loop = patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread ->
            metadata.startBackground()
            thread.callArgs.kwargs["target"] as () -> Any?
        }
        val left = (0 until rounds).toMutableList(); val out = io.StringIO()
        val did = mutableListOf<String>()

        fun wait(): Boolean {
            if (left.isEmpty()) {
                throw Stop()
            }
            left.removeLast()
            return true
        }

        fun note(name: String, result: Any? = null): Mock {
            fun call(): Any? {
                did.add(name)
                if (result is Exception) {
                    throw result
                }
                return result
            }

            return Mock(sideEffect = every { _ -> call() })
        }

        patch(metadata._trigger, "wait", ::wait) { _ -> patch(config, "METADATA_ONLINE", online) { _ ->
            patch(boxsets, "runPass", note("boxes", boxes)) { _ -> patch(scanner, "rebuildAlbums", note("regroup")) { _ ->
                patch(database, "rebuildSearchIndex", note("index")) { _ -> patch(scanner, "refreshArt", note("art")) { _ ->
                    patch(metadata, "runPass", note("info", albums)) { _ -> patch(labels, "requestPass", note("labels")) { _ ->
                        patch(discogs, "requestPass", note("discogs")) { _ -> patch(covers, "runAutoPass", note("covers", albums)) { _ ->
                            redirectStdout(out) { assertRaises<Stop> {
                                loop()
                            } }
                        } }
                    } }
                } }
            } }
        } }
        return Pair(did, out.getvalue())
    }

    @Test fun test_after_a_scan_boxes_come_first_then_info_then_covers() {
        val (did, said) = thread(1)
        assertEqual(did, listOf("boxes", "regroup", "index", "art", "info", "labels", "discogs", "covers"))
        for (line in listOf("box sets:", "looked up 2 albums", "looked for 2 albums")) {
            assertIn(line, said)
        }
    }

    @Test fun test_nothing_new_is_not_regrouped_and_says_nothing() {
        val (did, said) = thread(1, boxes = false, albums = 0)
        assertEqual(Pair(did, said), Pair(listOf("boxes", "info", "labels", "discogs", "covers"), ""))
    }

    @Test fun test_offline_the_thread_asks_nothing() {
        assertEqual(thread(2, online = false), Pair(listOf<Any?>(), ""))
    }

    @Test fun test_a_failed_pass_does_not_end_the_thread() {
        val (did, said) = thread(2, boxes = OSError("disk"))
        assertEqual(did, listOf("boxes", "boxes"))
        assertIn("album info pass failed: disk", said)
    }
}


class MatchDecisionsTest : TestCase() {
    @Test fun test_a_title_of_signs_is_itself_when_the_other_is_words() {
        assertEqual(Triple(metadata._similar("+", "Plus"), metadata._similar("Plus", "+"), metadata._similar("+", "+")), Triple(0.0, 0.0, 1.0))
    }

    @Test fun test_a_year_written_short_is_that_year_and_no_other_number() {
        for ((a, b, same) in listOf(
            Triple("Nights 85-92", "Nights 1985-1992", true),
            Triple("Summer of '69", "Summer of 1969", true),
            Triple("Hits of the 80s", "Hits of the 1980", true),
            Triple("Summer of '69", "Summer of 2069", false),
            Triple("Summer of '69", "Summer of 1929", false),
            Triple("Summer of '69", "Summer of 1968", false),
            Triple("Summer 69", "Summer 1969", false),
        )) {
            subTest("a" to a, "b" to b) {
                assertEqual(metadata.sameNumbers(a, b), same)
                assertEqual(metadata.sameNumbers(b, a), same)
            }
        }
    }

    fun found(artist: String, vararg groups: Dict, folder: String = "", year: Int = 0): Any? {
        val rgs = groups.withIndex().map { (i, g) -> dictOf("id" to i, "score" to g.get("score", 100), *g.pairs) }
        val best = patch(metadata, "_searchReleaseGroups", returnValue = rgs) {
            metadata.findReleaseGroup("Fields", artist, folder, year)
        }
        return if (best != null) best.getValue("id") else null
    }

    fun credit(vararg names: String, ids: List<String> = listOf()): List<Dict> {
        return names.zip(ids + List(names.size) { "" }).map { (n, i) -> dictOf("name" to n, "artist" to dictOf("id" to i)) }
    }

    @Test fun test_an_artists_album_needs_score_title_and_artist_and_the_best_wins() {
        val good = dictOf("title" to "Fields", "artist-credit" to credit("Pat"))
        for (bad in listOf(dictOf(*good.pairs, "score" to (metadata.MIN_SCORE - 1)), dictOf(*good.pairs, "title" to "Meadow"), dictOf(*good.pairs, "artist-credit" to credit("Somebody Else")))) {
            assertIsNone(found("Pat", bad), bad)
        }
        assertEqual(found("Pat", good, dictOf(*good.pairs)), 0, "the first of two alike")
        assertEqual(found("Pat", dictOf(*good.pairs, "title" to "Fieldz"), good), 1)
    }

    @Test fun test_a_compilation_matches_various_artists_or_all_the_artists_its_folder_names() {
        fun rg(vararg names: String, ids: List<String> = listOf()): Dict {
            return dictOf("title" to "Fields", "artist-credit" to credit(*names, ids = ids))
        }

        assertEqual(found("", rg("Anybody", ids = listOf(metadata.VARIOUS_MBID))), 0)
        assertEqual(found("", rg("VA")), 0)
        assertEqual(found("", rg("Kim", "?", "Pat"), folder = "x/Kim & Pat - Fields"), 0)
        assertIsNone(found("", rg("Kim", "Lee"), folder = "x/Kim - Fields"), "not only one of them")
        assertIsNone(found("", dictOf("title" to "Fields"), folder = "x/Kim - Fields"), "nobody credited")
    }

    @Test fun test_a_compilation_that_does_not_fit_or_is_no_better_is_passed_over() {
        val various = dictOf("title" to "Fields", "artist-credit" to credit("Various Artists"))
        assertIsNone(found("", dictOf(*various.pairs, "score" to (metadata.MIN_SCORE - 1))))
        assertIsNone(found("", dictOf(*various.pairs, "title" to "Meadow")))
        assertEqual(found("", various, dictOf(*various.pairs)), 0)
    }
}


class AlbumDecisionsTest : TestCase() {
    @Test fun test_only_what_is_under_a_kept_section_and_says_something_is_kept() {
        val kept = metadata.KEEP_SECTIONS[0]
        val text = "=== Before ===\nnot of any\n== Charts ==\n=== Weekly ===\nnumbers\n== ${s(kept)} ==\n=== Empty ===\n== ${s(kept)} too ==\nwords"
        assertEqual(metadata.splitSections(text).second.map { s -> s["text"] }, listOf("words"))
    }

    @Test fun test_a_link_is_kept_once_and_only_over_https() {
        val relations = mutableListOf(
            dictOf("type" to "review", "url" to dictOf("resource" to "http://example.org/plain")),
            dictOf("type" to "review", "url" to dictOf("resource" to "https://example.org/a")),
            dictOf("type" to "review", "url" to dictOf("resource" to "https://example.org/a")),
            dictOf("type" to "lyrics", "url" to dictOf("resource" to "https://example.org/b")),
            dictOf("type" to "review"),
        )
        val rg = dictOf("id" to "rg-1", "title" to "T")
        val info = patch(metadata, "findReleaseGroup", returnValue = rg) { _ -> patch(metadata, "httpJson", returnValue = dictOf("relations" to relations)) { _ ->
            metadata.fetchAlbumInfo("T", "A")
        } }
        assertEqual(info["links"].cut(1).map { link -> link["url"] }, listOf("https://example.org/a"))
    }

    @Test fun test_names_that_are_gone_meanwhile_leave_what_was_there() {
        val info = dictOf("mbid" to "m")
        val c = sqlite3.connect(":memory:")
        addCleanup { c.close() }
        patch(metadata, "httpJson", returnValue = dictOf()) { _ -> patch(database, "conn", returnValue = c) { _ -> patch(c, "execute") { _ ->
            patch(metadata, "getInfo", returnValue = null) { _ ->
                assertEqual(metadata.addNames("k", info), info)
            }
        } } }
        patch(metadata, "httpJson", returnValue = dictOf()) { _ -> patch(database, "conn", returnValue = c) { _ -> patch(c, "execute") { _ ->
            patch(metadata, "getInfo", returnValue = dictOf("mbid" to "m", "title" to "T")) { _ ->
                assertEqual(metadata.addNames("k", info)["title"], "T")
            }
        } } }
    }

    fun enriched(old: Dict?, fetched: Any): Triple<Call?, Boolean, Boolean> {
        val row = mutableListOf(dictOf("id" to 1, "key" to "k", "title" to "T", "artist" to "A", "folder" to "", "year" to 0))
        patch(database, "query", returnValue = row) { _ -> patch(metadata, "getInfo", returnValue = old) { _ -> patch(metadata, "fetchAlbumInfo", sideEffect = fetched) { _ ->
            patch(metadata, "store") { store -> patch(labels, "requestPass") { asked -> patch(covers, "forgetAutoMusicbrainz") { forget ->
                metadata.enrich(1)
                return Triple(store.callArgsList.lastOrNull(), asked.called, forget.called)
            } } }
        } } }
    }

    @Test fun test_another_match_asks_for_its_label_and_drops_the_old_cover() {
        val old = dictOf("status" to "found", "mbid" to "a")
        assertEqual(enriched(null, listOf(dictOf("status" to "not_found"))).toList().cut(1), Pair(false, false))
        assertEqual(enriched(null, listOf(dictOf("status" to "found", "mbid" to "a"))).toList().cut(1), Pair(true, false))
        assertEqual(enriched(old, listOf(dictOf("status" to "found", "mbid" to "a"))).toList().cut(1), Pair(false, false))
        assertEqual(enriched(old, listOf(dictOf("status" to "found", "mbid" to "b"))).toList().cut(1), Pair(true, true))
        assertEqual(enriched(old, listOf(dictOf("status" to "not_found"))).toList().cut(1), Pair(false, true))
    }

    @Test fun test_a_failure_is_written_down_unless_something_was_found_before() {
        assertIsNone(enriched(dictOf("status" to "found"), OSError("cut")).first)
        for (old in listOf(null, dictOf("status" to "not_found"))) {
            assertEqual(enriched(old, OSError("cut")).first!!.args, listOf("k", dictOf(), "cut"))
        }
        assertEqual(enriched(null, ValueError()).first!!.args, listOf("k", dictOf(), "ValueError"))
    }
}


class WikipediaEdgesTest : TestCase() {
    @Test fun test_numbers_in_words_that_are_none_stay() {
        assertEqual(metadata._roman(""), "")
        assertEqual(metadata._roman("mix"), "mix")
        assertEqual(Pair(metadata._roman("xiv"), metadata._roman("xxxix")), Pair("14", "39"))
    }

    @Test fun test_a_page_without_the_language_is_none() {
        val data = dictOf("entities" to dictOf("Q1" to dictOf("sitelinks" to dictOf("dewiki" to dictOf("title" to "X")))))
        patch(metadata, "httpJson", returnValue = data) { _ ->
            assertIsNone(metadata._wikipediaTitle("https://www.wikidata.org/wiki/Q1", listOf("en", "fr")))
            assertEqual(metadata._wikipediaTitle("https://www.wikidata.org/wiki/Q1", listOf("en", "de")), Pair("de", "X"))
        }
        patch(metadata, "httpJson") { http ->
            assertIsNone(metadata._wikipediaTitle("https://www.wikidata.org/wiki/Property:P1", listOf("en")))
            http.assertNotCalled()
        }
    }

    @Test fun test_sections_stop_where_they_would_be_too_long() {
        val text = "Lead\n== ${s(metadata.KEEP_SECTIONS[0])} ==\nshort\n== ${s(metadata.KEEP_SECTIONS[0])} two ==\n" + "x".repeat(50)
        val (lead, kept) = patch(metadata, "MAX_EDITORIAL_CHARS", 20) {
            metadata.splitSections(text)
        }
        assertEqual(Pair(lead, kept.map { s -> s["text"] }), Pair("Lead", listOf("short")))
    }

    @Test fun test_a_missing_article_is_nothing() {
        for (answer in listOf(dictOf(), dictOf("query" to dictOf("pages" to mutableListOf(dictOf("missing" to true, "extract" to "x")))), dictOf("query" to dictOf("pages" to mutableListOf(dictOf("extract" to "")))))) {
            patch(metadata, "httpJson", returnValue = answer) {
                assertEqual(metadata.wikipediaArticle("en", "Nothing"), dictOf(), answer)
            }
        }
    }
}
