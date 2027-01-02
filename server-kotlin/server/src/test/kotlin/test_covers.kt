/** Cover picker: candidates from the files, choosing, rescans, the automatic pick, and the HTTP routes.
 * Online sources are never reached: downloads and searches are replaced by local images. */
package test_covers

import base.*
import fake_services.Services
import fake_services.leadsTo
import fake_services.reply
import org.junit.AfterClass
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun _image(path: Path, color: String): ByteArray {
    subprocess.run(listOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "color=c=$color:s=200x200", "-frames:v", "1", str(path)), check = true)
    return path.readBytes()
}


fun _tone(path: Path, tags: Dict) {
    val args = mutableListOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1")
    for ((k, v) in tags) {
        args += listOf("-metadata", "$k=${s(v)}")
    }
    subprocess.run((args + listOf(str(path))), check = true)
}



class UrlTest : TestCase() {
    @Test fun test_only_known_https_image_hosts() {
        assertTrue(covers.allowedImageUrl("https://coverartarchive.org/release/x/front-250"))
        assertTrue(covers.allowedImageUrl("https://ia800.us.archive.org/a.jpg"))
        assertTrue(covers.allowedImageUrl("https://is1-ssl.mzstatic.com/image/a/300x300bb.jpg"))
        assertTrue(covers.allowedImageUrl("https://cdn-images.dzcdn.net/images/cover/a/1000x1000.jpg"))
        assertFalse(covers.allowedImageUrl("http://coverartarchive.org/release/x/front"))  // not https
        assertFalse(covers.allowedImageUrl("https://evil.example/archive.org.jpg"))
        assertFalse(covers.allowedImageUrl("https://notarchive.org/a.jpg"))
        assertFalse(covers.allowedImageUrl("https://192.168.1.2/a.jpg"))
        assertRaises<covers.CoverError> {
            covers.fetchImage("https://example.com/a.jpg")
        }
    }

    @Test fun test_strict_match_for_the_automatic_pick() {
        val album = dictOf("title" to "Hi Scores (Remastered)", "artist" to "Boards of Canada")
        assertTrue(covers._matches(dictOf("label" to "Hi Scores", "artist" to "Boards of Canada"), album))
        assertFalse(covers._matches(dictOf("label" to "20 All-Time Greatest Hits!", "artist" to "James Brown"), album))
        assertFalse(covers._matches(dictOf("label" to "Hi Scores", "artist" to "Someone Else"), album))
        assertTrue(covers._matches(dictOf("label" to "Hi Scores", "artist" to "Anyone"), dictOf("title" to "Hi Scores", "artist" to "Various Artists")))
    }

    /** Nearly the same letters, and another album. */
    @Test fun test_of_a_series_only_the_very_one() {
        for ((a, b, same) in listOf(
            Triple("Desk Lamp Office 97", "Desk Lamp Office 97", true),
            Triple("Desk Lamp Office 97", "Desk Lamp Office 2007", false),
            Triple("Desk Lamp Office 97", "Desk Lamp Office 98", false),
            Triple("Desk Lamp Office 97", "Desk Lamp Office", false),
            Triple("Night Bus Vol. 2", "Night Bus Vol. 02", true),
            Triple("Night Bus Vol. 2", "Night Bus Volume II", true),
            Triple("Night Bus Vol.２", "Night Bus Vol.2", true),
            Triple("Orbit Rising II", "Orbit Rising III", false),
            Triple("Orbit Rising", "Orbit Rising II", false),
            Triple("10000 Nights", "10,000 Nights", true),
            Triple("Selected Lamp Works 85-92", "Selected Lamp Works 1985-1992", true),
            Triple("Live at the Old Mill '69", "Live at the Old Mill 1969", true),
            Triple("Songs for the Night Bus (Disc 1)", "Songs for the Night Bus", true),
            Triple("Songs for the Night Bus (1964)", "Songs for the Night Bus", true),
            Triple("Songs for the Night Bus", "Songs for the Night Bus (2009 Mix)", true),
            Triple("Live at the Mill (1999)", "Live at the Mill (2005)", false),
            Triple("Songs for the Night Bus (25th Anniversary Edition)", "Songs for the Night Bus", true),
            Triple("Songs for the Night Bus [2CD Deluxe]", "Songs for the Night Bus", true),
            Triple("Songs for the Night Bus Disc 1", "Songs for the Night Bus", true),
            Triple("Songs for the Night Bus - CD 1", "Songs for the Night Bus", true),
            Triple("Symphonies Nos. 40-41", "Symphonies Nos. 40 & 41", true),
            Triple("Live at the Mill 1999-07-12", "Live at the Mill 1999.07.12", true),
            Triple("Hits of the 80s", "Hits of the 1980s", true),
            Triple("Lamp Magazine Sampler CD 12", "Lamp Magazine Sampler CD 13", false),
            Triple("Orbit XIV", "Orbit XVI", false),
            Triple("Orbit XIV", "Orbit 14", true),
            Triple("Night Bus Vol. V", "Night Bus Vol. X", false),
            Triple("Night Bus Volume I", "Night Bus Volume 1", true),
        )) {
            for ((x, y) in listOf(Pair(a, b), Pair(b, a))) {
                assertEqual(metadata.sameNumbers(x, y), same, Pair(x, y))
            }
        }
        val began = time.monotonic()
        for (odd in listOf("(cd ".repeat(20_000), "(".repeat(50_000), " ".repeat(50_000), "1985 -".repeat(9_000))) {
            metadata.sameNumbers(odd as String, odd + "x" as String)
        }
        assertLess(time.monotonic() - began, 2, "a title made to be searched for long")
        val album = dictOf("title" to "Desk Lamp Office 97", "artist" to "Various Artists")
        assertFalse(covers._matches(dictOf("label" to "Desk Lamp Office 2007", "artist" to "Various Artists"), album))
        assertTrue(covers._matches(dictOf("label" to "Desk Lamp Office 97", "artist" to "Various Artists"), album))
    }
}


class CoversTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var saved: List<Any>
        lateinit var settings: Patcher<*>
        lateinit var online: ByteArray
        lateinit var music: Path
        lateinit var drukqs: Dict
        lateinit var jelly: Dict
        lateinit var httpd: http.server.ThreadingHTTPServer
        lateinit var base: String
        @BeforeClass @JvmStatic fun setUpClass() {
            Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val root = Path(tmp.name)
            val music = root / "music"
            saved = listOf(config.MUSIC_DIR, config.ART_DIR, config.MUSIC_DIR_DISPLAY, config.METADATA_ONLINE)
            config.MUSIC_DIR = music; config.ART_DIR = root / "art"; config.MUSIC_DIR_DISPLAY = str(music); config.METADATA_ONLINE = true
            config.ART_DIR.mkdir()
            settings = patcher(renderers, "loadSettings", returnValue = dictOf())
            settings.start()
            database.connect(root / "library.db")

            val a = music / "Aphex Twin - Drukqs"  // no art at all
            a.mkdir(parents = true)
            _tone(a / "01.flac", dictOf("title" to "Jynweythek", "artist" to "Aphex Twin", "album" to "Drukqs", "track" to 1))
            val b = music / "Ken Ishii - Jelly Tones"  // two images in the folder
            b.mkdir()
            _tone(b / "01.flac", dictOf("title" to "Extra", "artist" to "Ken Ishii", "album" to "Jelly Tones", "track" to 1))
            _image(b / "back.jpg", "blue")
            _image(b / "folder.jpg", "green")
            online = _image(root / "online.jpg", "red")
            this.music = music
            scanner.scan(music)
            drukqs = database.query("SELECT id, key FROM albums WHERE title = 'Drukqs'")[0]
            jelly = database.query("SELECT id, key, art_hash FROM albums WHERE title = 'Jelly Tones'")[0]
            httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
            base = "http://127.0.0.1:${s(httpd.serverAddress[1])}"
            threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            if (FFMPEG == null) return  // unittest does not run it for a class that is skipped
            httpd.shutdown()
            settings.stop()
            config.MUSIC_DIR = saved[0] as Path; config.ART_DIR = saved[1] as Path; config.MUSIC_DIR_DISPLAY = saved[2] as String; config.METADATA_ONLINE = saved[3] as Boolean
            tmp.cleanup()
        }
    }

    override fun setUp() {
        database.lock().hold {
            database.conn().execute("DELETE FROM u.album_covers")
            database.conn().commit()
        }
        scanner.refreshArt(libraries.roots(), progress = false)
    }

    fun _art(album: Dict): Any? {
        return database.getAlbum(long(album["id"]))["art_hash"]
    }

    fun _fakeDownload(): Patcher<Mock> {
        return patcher(covers, "fetchImage", returnValue = Pair("image/jpeg", online))
    }

    @Test fun test_1_files_offer_every_folder_image() {
        val found = covers.candidates(long(jelly["id"]), "files")
        assertEqual(found.map { c -> c["label"] }, listOf("back.jpg", "folder.jpg"))
        assertIn(jelly["art_hash"], found.map { c -> c["digest"] })  // folder.jpg is the automatic one
        assertEqual(covers.candidates(long(drukqs["id"]), "files"), listOf<Any?>())
    }

    /** To the open connections (server/news.py): once it is in the library, and only when it is another one. */
    @Test fun test_1b_whoever_changes_a_cover_it_is_told() {
        val back = covers.candidates(long(jelly["id"]), "files")[0]["digest"]

        fun told(what: () -> Any?): Boolean {
            val n = news.now()["library_turn"]
            what()
            return !eq(news.now()["library_turn"], n)
        }

        fun choose() {
            covers.choose(long(jelly["id"]), digest = back as String)
        }

        fun lost() {
            database.lock().hold {
                database.conn().execute("UPDATE albums SET art_hash = '' WHERE id = ?", jelly["id"])  // as in a folder with another name
                database.conn().commit()
            }
        }

        patchMultiple(news, "GAP" to 0.0, "COVERS_GAP" to 0.0) {
            assertTrue(told(::choose))
            assertFalse(told({ scanner.refreshArt(libraries.roots(), progress = false) }))
            lost()
            assertTrue(told({ scanner.refreshArt(libraries.roots(), progress = false) }), "the chosen one is laid again")
            assertTrue(told({ covers.reset(long(jelly["id"])) }))
            assertTrue(told({ covers.upload(long(jelly["id"]), "image/jpeg", online) }))
            patchDict(scanner._state, dictOf("running" to true)) {
                assertTrue(told(::choose), "it is not the scan's: not held back until that ends")
                assertTrue(told({ covers.reset(long(jelly["id"])) }))
            }
        }
    }

    @Test fun test_2_chosen_cover_wins_and_survives_a_rescan() {
        val back = covers.candidates(long(jelly["id"]), "files")[0]["digest"]
        covers.choose(long(jelly["id"]), digest = back as String)
        assertEqual(_art(jelly), back)
        assertEqual(database.getAlbum(long(jelly["id"]))["cover_source"], "files")
        scanner.refreshArt(libraries.roots(), progress = false)
        assertEqual(_art(jelly), back)
        var online = ""
        _fakeDownload().using {
            online = covers.choose(long(jelly["id"]), url = "https://coverartarchive.org/release/x/front-1200", source = "musicbrainz")
        }
        assertNotIn(online, listOf(back, jelly["art_hash"]))
        assertTrue((config.ART_DIR / "$online-300.jpg").isFile())
        assertEqual(database.getAlbum(long(jelly["id"]))["cover_source"], "musicbrainz")
        covers.reset(long(jelly["id"]))
        assertEqual(_art(jelly), jelly["art_hash"])  // back to folder.jpg
        assertEqual(database.getAlbum(long(jelly["id"]))["cover_source"], "")
    }

    @Test fun test_3_unknown_digest_refused() {
        assertRaises<covers.CoverError> {
            covers.choose(long(jelly["id"]), digest = "0123456789abcdef")
        }
    }

    @Test fun test_4_automatic_pick_only_for_albums_without_art() {
        val todo = covers.albumsWithoutCover()
        assertEqual(todo.map { a -> a["id"] }, listOf(drukqs["id"]))
        val cands = mutableListOf(Pair("apple", "https://is1-ssl.mzstatic.com/a/1200x1200bb.jpg"))
        val before = scanner.coversCount()
        _fakeDownload().using { patch(covers, "autoCandidates", returnValue = cands.asSequence()) { patch(time, "sleep") {
            assertEqual(covers.runAutoPass(), 1)
        } } }
        assertTrue(_art(drukqs))
        assertGreater(scanner.coversCount(), before, "found in the background: told to open pages (news.regrouped)")
        assertEqual(covers.autoState()["found"], 1)
        assertEqual(covers.albumsWithoutCover(), listOf<Any?>())
        // files gain art later: they win over the automatic pick
        val folder = music / "Aphex Twin - Drukqs" / "cover.jpg"
        _image(folder, "yellow")
        try {
            scanner.refreshArt(libraries.roots(), progress = false)
            assertEqual(_art(drukqs), covers.candidates(long(drukqs["id"]), "files")[0]["digest"])
            assertIsNone(covers.chosen(drukqs["key"] as String))
        } finally {
            folder.unlink()
            scanner.refreshArt(libraries.roots(), progress = false)
        }
    }

    /** A cover.jpg that is damaged: each scan dropped the found cover, and it was looked for online again. */
    @Test fun test_4a_a_picture_that_cannot_be_read_does_not_take_the_automatic_pick_away() {
        fun now(): Pair<Any?, Any?> {
            val row = database.query("SELECT digest, auto FROM u.album_covers WHERE album_key = ?", drukqs["key"])
            val shown = database.query("SELECT art_hash FROM albums WHERE id = ?", drukqs["id"])[0]["art_hash"]
            return Pair(if (row.isNotEmpty()) Pair(row[0]["digest"], row[0]["auto"]) else null, shown)
        }

        val image = music / "Aphex Twin - Drukqs" / "folder.jpg"
        _fakeDownload().using {
            covers.choose(long(drukqs["id"]), url = "https://coverartarchive.org/release/x/front-1200", source = "musicbrainz", auto = true)
        }
        val picked = now()[1]
        assertTrue(picked)
        try {
            image.writeBytes(ByteArray(2000))
            for (_ in 0 until 3) {
                assertEqual(scanner.refreshArt(libraries.roots(), progress = false), 0)
                assertEqual(now(), Pair(Pair(picked, 1), picked))
            }
            _image(image, "white")  // and one that can be read wins, as before
            scanner.refreshArt(libraries.roots(), progress = false)
            val (row, shown) = now()
            assertIsNone(row)
            assertNotIn(shown, listOf("", picked))
        } finally {
            image.unlink(missingOk = true)
            scanner.refreshArt(libraries.roots(), progress = false)
        }
    }

    /** The search found one after the scan had read the file; and a file that could not be read just once. */
    @Test fun test_4aa_a_picture_that_can_be_read_wins_whenever_the_pick_came() {
        val image = music / "Aphex Twin - Drukqs" / "folder.jpg"

        fun pick() {
            _fakeDownload().using {
                covers.choose(long(drukqs["id"]), url = "https://coverartarchive.org/release/x/front-1200", source = "musicbrainz", auto = true)
            }
        }

        try {
            _image(image, "white")
            scanner.refreshArt(libraries.roots(), progress = false)
            val own = _art(drukqs)
            pick()
            assertNotEqual(_art(drukqs), own)
            scanner.refreshArt(libraries.roots(), progress = false)
            assertEqual(Pair(_art(drukqs), covers.chosen(drukqs["key"] as String)), Pair(own, null))

            os.utime(image, Pair(1, 1))
            patch(art, "makeThumbnails", returnValue = "") {
                scanner.refreshArt(libraries.roots(), progress = false)
            }
            assertEqual(_art(drukqs), "")
            pick()
            scanner.refreshArt(libraries.roots(), progress = false)
            assertEqual(Pair(_art(drukqs), covers.chosen(drukqs["key"] as String)), Pair(own, null))
        } finally {
            image.unlink(missingOk = true)
            scanner.refreshArt(libraries.roots(), progress = false)
        }
    }

    @Test fun test_4b_a_cover_chosen_while_the_automatic_search_runs_stays() {
        val found = mutableListOf(Pair("apple", "https://is1-ssl.mzstatic.com/a/1200x1200bb.jpg"))
        val theirs = mapOf<String, () -> Any?>(
            "their own picture" to { covers.upload(long(drukqs["id"]), "image/jpeg", online) },
            "none at all" to { covers.reset(long(drukqs["id"])) },
        )
        for (when_ in listOf("before its turn", "while it is looked for")) {
            for ((name, choose) in theirs) {
                for (online in listOf(listOf<Any?>(), found)) {
                    subTest("when" to when_, "chosen" to name, "found" to truthy(online)) {
                        setUp()
                        val todo = covers.albumsWithoutCover()
                        assertEqual(todo.map { a -> a["id"] }, listOf(drukqs["id"]))

                        fun listMade(retry: Any?): Any? {
                            choose()
                            return todo
                        }

                        // as in Python: what is asked for gives the list of failures to `online`, and that is what comes back
                        fun looked(album: Any?, online: Any?): Any? {
                            choose()
                            return (online as List<*>).toList().asSequence()
                        }

                        val before = when_ == "before its turn"
                        mockPatcher(covers, "albumsWithoutCover", if (before) NOT_GIVEN else todo, if (before) ::listMade else null, null).using {
                            patch(covers, "autoCandidates", sideEffect = ::looked) { asked ->
                                patch(covers, "fetchImage", returnValue = Pair("image/jpeg", _image(music.parent / "other.jpg", "white"))) {
                                    patch(time, "sleep") {
                                        covers.runAutoPass()
                                    }
                                }
                                assertEqual(asked.called, when_ != "before its turn", "chosen by then: nothing to look for")
                            }
                        }
                        val row = database.query("SELECT digest, source, auto FROM u.album_covers WHERE album_key = ?", drukqs["key"])[0]
                        assertEqual(Pair(row["source"], row["auto"]), Pair(if (name == "their own picture") "upload" else "files", 0))
                        assertEqual(_art(drukqs), row["digest"])
                        assertEqual(covers.autoState()["found"], 0)
                    }
                }
            }
        }
    }

    @Test fun test_4c_a_cover_chosen_while_a_scan_makes_the_pictures_stays() {
        val make = original(art, "makeThumbnails"); val picture = music.parent / "theirs.jpg"
        val front = music / "Ken Ishii - Jelly Tones" / "folder.jpg"

        fun meanwhile(src: Any?, fmt: Any?, maxPixels: Any?): Any? {
            if (eq(src, front)) {
                covers.upload(long(jelly["id"]), "image/jpeg", _image(picture, "white"))
            }
            return make(src, fmt, maxPixels)
        }

        os.utime(front, Pair(1, 1))  // another date: its picture is made again
        patch(art, "makeThumbnails", ::meanwhile) {
            scanner.refreshArt(libraries.roots(), progress = false)
        }
        val chosen = covers.chosen(jelly["key"] as String)
        assertEqual(Pair(chosen!!["source"], _art(jelly)), Pair("upload", chosen["digest"]))
    }

    @Test fun test_5_nothing_found_or_reset_is_not_retried_at_once() {
        patch(covers, "autoCandidates", returnValue = sequenceOf<Any?>()) { patch(time, "sleep") {
            covers.runAutoPass()
        } }
        assertEqual(_art(drukqs), "")
        assertEqual(covers.albumsWithoutCover(), listOf<Any?>())  // tried again in 30 days
        assertEqual(covers.albumsWithoutCover(retry = true).map { a -> a["id"] }, listOf(drukqs["id"]))  // or at a re-sync
        database.lock().hold {
            database.conn().execute("DELETE FROM u.album_covers")
            database.conn().commit()
        }
        _fakeDownload().using {
            covers.choose(long(drukqs["id"]), url = "https://coverartarchive.org/x/front-1200", source = "musicbrainz", auto = true)
        }
        covers.reset(long(drukqs["id"]))  // the owner does not want it
        assertEqual(_art(drukqs), "")
        assertEqual(covers.albumsWithoutCover(), listOf<Any?>())
        assertEqual(covers.albumsWithoutCover(retry = true), listOf<Any?>())  // not even at a re-sync
    }

    @Test fun test_5b_a_title_of_signs_only_matches_no_other_one() {
        val album = dictOf("id" to 1, "key" to "x", "title" to "+", "artist" to "Some One")
        val found = listOf("=", "* * *", "+ (Deluxe Edition)").withIndex().map { (n, t) -> dictOf("label" to t, "artist" to "Some One", "url" to "https://is1-ssl.mzstatic.com/$n.jpg") }
        patch(
            metadata, "getInfo", returnValue = null) { patch(
            covers, "_apple", returnValue = found) { patch(
            covers, "_deezer", returnValue = found.cut(0, 2)) {
            assertEqual(covers.autoCandidates(album, mutableListOf()).toList(), listOf(Pair("apple", found[2]["url"])))
        } } }
        assertEqual(metadata._similar("Some One!", "some one"), 1, "with words, the signs do not count")
        assertEqual(metadata._similar("", "="), 0)
        for ((ours, theirs) in listOf(Pair("( )", "()"), Pair("…", "..."), Pair(". . .", "..."), Pair("+", "＋"))) {
            assertEqual(metadata._similar(ours, theirs), 1, "the same signs, written another way")
        }
    }

    @Test fun test_6_auto_candidates_apple_first() {
        val album = dictOf("id" to drukqs["id"], "key" to drukqs["key"], "title" to "Drukqs", "artist" to "Aphex Twin")
        val apple = mutableListOf(dictOf("label" to "Drukqs", "artist" to "Aphex Twin", "url" to "https://is1-ssl.mzstatic.com/d.jpg"))
        var got = listOf<Pair<String, String>>()
        patch(
            metadata, "getInfo", returnValue = dictOf("mbid" to "abc")) { patch(
            covers, "_apple", returnValue = apple) { patch(
            covers, "_deezer", returnValue = listOf<Any?>()) {
            got = covers.autoCandidates(album, mutableListOf()).toList()
        } } }
        assertEqual(got[0], Pair("apple", "https://is1-ssl.mzstatic.com/d.jpg"))  // the owner's order: Apple first
        assertEqual(got[1], Pair("musicbrainz", "https://coverartarchive.org/release-group/abc/front-1200"))
    }

    fun _post(path: String, body: Any?): Any? {
        val req = urllib.request.Request(base + path, data = json.dumps(body).encode(), headers = dictOf("Content-Type" to "application/json"), method = "POST")
        return with_(urllib.request.urlopen(req)) { r ->
            json.loads(r.read())
        }
    }

    @Test fun test_7_http_routes() {
        var found: Any? = null
        with_(urllib.request.urlopen("$base/api/albums/${s(jelly["id"])}/covers?source=files")) { r ->
            found = json.loads(r.read())["candidates"]
        }
        assertEqual(len(found), 2)
        var album = _post("/api/albums/${s(jelly["id"])}/cover", dictOf("digest" to found[0]["digest"]))
        assertEqual(album["art_hash"], found[0]["digest"])
        album = _post("/api/albums/${s(jelly["id"])}/cover/reset", dictOf())
        assertEqual(album["art_hash"], jelly["art_hash"])
        var e = assertRaises<urllib.error.HTTPError> {
            _post("/api/albums/${s(jelly["id"])}/cover", dictOf("url" to "https://example.com/a.jpg"))
        }
        assertEqual(e.code, 400)
        e = assertRaises<urllib.error.HTTPError> {
            urllib.request.urlopen("$base/api/albums/${s(jelly["id"])}/covers?source=nope")
        }
        assertEqual(e.code, 400)
        e = assertRaises<urllib.error.HTTPError> {
            urllib.request.urlopen("$base/api/covers/image?u=https%3A%2F%2Fexample.com%2Fa.jpg")
        }
        assertEqual(e.code, 404)
        e = assertRaises<urllib.error.HTTPError> {
            urllib.request.urlopen("$base/api/albums/99999/covers?source=files")
        }
        assertEqual(e.code, 404)
    }

    @Test fun test_a_place_that_does_not_answer_is_not_the_last_one_asked() {
        val album = dictOf("id" to 1, "key" to "k", "title" to "Orbits", "artist" to "Ada")
        val down = patcher(covers, "_apple", sideEffect = OSError("refused"))
        down.using { patch(covers, "_deezer", returnValue = listOf(dictOf("label" to "Orbits", "artist" to "Ada", "url" to "https://x/1.jpg"))) {
            patch(covers, "choose", returnValue = "d") {
                assertEqual(covers.autoPick(album), "deezer")
            }
        } }
        down.using { patch(covers, "_deezer", returnValue = listOf<Any?>()) { assertRaises<OSError> {
            covers.autoPick(album)  // tried again, not noted as an album without a cover
        } } }
    }
}


val JPEG = b("\u00ff\u00d8\u00ff\u00e0 picture"); val PNG = b("\u0089PNG\u000d\u000a\u001a\u000a picture")


class DownloadTest : TestCase() {
    lateinit var shop: Services
    val URL = "https://i.discogs.com/a.jpg"

    fun fetch(vararg answers: Any): Pair<String, ByteArray> {
        shop = Services(*answers)
        return with_(shop) { _ ->
            covers.fetchImage(URL)
        }!!
    }

    @Test fun test_a_picture_is_what_its_bytes_say() {
        assertEqual(fetch(reply(200, PNG, "Content-Type" to "image/jpeg")), Pair("image/png", PNG))
        assertEqual(shop.asked, listOf(URL))
        assertEqual(covers.pictureType(b("GIF89a...")), Pair("image/gif", "gif"))
        assertEqual(covers.pictureType(b("GIF87a...")), Pair("image/gif", "gif"))
        assertEqual(covers.pictureType(b("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ")), Pair("image/webp", "webp_pipe"))
        assertEqual(covers.pictureType(b("<svg/>")), Pair("", ""))
        assertFalse(covers.allowedImageUrl("https://[archive.org/a"))
        assertFalse(covers.allowedImageUrl("https:///a.jpg"))
    }

    @Test fun test_what_is_refused() {
        for (said in listOf(reply(200, JPEG, "Content-Type" to "text/html"), reply(200, JPEG), reply(200, b("<svg/>"), "Content-Type" to "image/svg+xml"))) {
            subTest("said" to said) { assertRaisesRegex<covers.CoverError>("not an image") {
                fetch(said)
            } }
        }
        val picture = reply(200, JPEG, "Content-Type" to "image/jpeg")
        patch(covers, "MAX_IMAGE_BYTES", len(JPEG)) {
            assertEqual(fetch(picture), Pair("image/jpeg", JPEG))
        }
        patch(covers, "MAX_IMAGE_BYTES", len(JPEG) - 1) { assertRaisesRegex<covers.CoverError>("too big") {
            fetch(picture)
        } }
        assertRaisesRegex<covers.CoverError>("download failed: timed out") {
            fetch(TimeoutError("timed out"))
        }
    }

    @Test fun test_it_may_lead_to_another_shop_only() {
        val picture = reply(200, JPEG, "Content-Type" to "image/jpeg")
        assertEqual(fetch(leadsTo("https://ia1.us.archive.org/b.jpg"), picture), Pair("image/jpeg", JPEG))
        assertEqual(shop.asked, listOf(URL, "https://ia1.us.archive.org/b.jpg"))
        for (where in listOf("https://example.invalid/a.jpg", "http://i.discogs.com/a.jpg")) {
            subTest("where" to where) {
                assertRaisesRegex<covers.CoverError>("download failed: the answer leads to another place") {
                    fetch(leadsTo(where), picture)
                }
                assertEqual(shop.asked, listOf(URL), "nobody is asked there")
            }
        }
    }
}


class SearchTest : TestCase() {
    val ALBUM = dictOf("id" to 1, "key" to "k", "title" to "Orbits (Remastered)", "artist" to "Ada", "folder" to "Ada - Orbits")

    fun ask(
        fn: (Dict, String) -> List<Dict>, answers: List<Dict>, query: String = "", info: Dict? = null, group: Dict? = null,
    ): Triple<List<Dict>, List<Map<String, List<String>>>, List<Any?>> {
        val answers = answers.toMutableList(); val asked = mutableListOf<Map<String, List<String>>>(); val groups = mutableListOf<Any?>()

        fun httpJson(url: String): Any? {
            asked.add(urllib.parse.parseQs(urllib.parse.urlparse(url).query))
            return answers.removeAt(0)
        }

        patch(metadata, "httpJson", ::httpJson) { _ -> patch(metadata, "getInfo", returnValue = info) { _ ->
            patch(metadata, "findReleaseGroup", sideEffect = every { a -> groups.add(a); group }) { _ ->
                return Triple(fn(ALBUM, query), asked, groups)
            }
        } }
    }

    @Test fun test_the_releases_of_a_matched_album() {
        val front = dictOf("front" to true)
        val releases = mutableListOf(
            dictOf("id" to "r0"),
            dictOf("id" to "r1", "title" to "Orbits", "date" to "1999-02-01", "country" to "DE", "media" to mutableListOf(dictOf("format" to "CD"), dictOf("format" to null)), "cover-art-archive" to front),
            dictOf("id" to "r2", "cover-art-archive" to dictOf("front" to false)),
            dictOf("id" to "r3", "cover-art-archive" to front),
        )
        var (out, asked, groups) = ask(covers::_musicbrainz, listOf(dictOf("releases" to releases)), info = dictOf("mbid" to "g1"))
        assertEqual(out.map { c -> c["label"] }, listOf("Orbits", ""))
        assertEqual(Pair(out[0]["detail"], out[1]["detail"]), Pair("1999 · DE · CD", ""))
        assertEqual(out[0]["url"], "https://coverartarchive.org/release/r1/front-1200")
        assertEqual(out[0]["thumb"], "https://coverartarchive.org/release/r1/front-250")
        assertEqual(Pair(asked[0]["release-group"], groups), Pair(listOf("g1"), listOf<Any?>()))
        patch(covers, "MAX_PER_SOURCE", 1) {
            out = ask(covers::_musicbrainz, listOf(dictOf("releases" to releases)), info = dictOf("mbid" to "g1")).first
        }
        assertEqual(len(out), 1)
    }

    @Test fun test_which_album_musicbrainz_is_asked_for() {
        for ((query, title, artist, folder) in listOf(
            listOf("", "Orbits (Remastered)", "Ada", "Ada - Orbits"),
            listOf("Bo - Moons", "Moons", "Bo", ""),
            listOf("Moons", "Moons", "Ada", ""),
        )) {
            subTest("query" to query) {
                val (out, asked, groups) = ask(covers::_musicbrainz, listOf(dictOf()), query, info = dictOf(), group = dictOf("id" to "g2"))
                assertEqual(Triple(groups, out, asked[0]["release-group"]), Triple(listOf(Triple(title, artist, folder)), listOf<Any?>(), listOf("g2")))
            }
        }
        val (out, asked, _) = ask(covers::_musicbrainz, listOf(), info = null, group = null)
        assertEqual(Pair(out, asked), Pair(listOf<Any?>(), listOf<Any?>()), "nothing found, nothing asked")
    }

    @Test fun test_apple() {
        val results = mutableListOf(
            dictOf("artworkUrl100" to "https://is1.mzstatic.com/a/100x100bb.jpg", "collectionName" to "Orbits", "artistName" to "Ada", "releaseDate" to "1999-01-01"),
            dictOf("artworkUrl100" to "https://is1.mzstatic.com/b.jpg"),
            dictOf(),
            dictOf("artworkUrl100" to "https://is1.mzstatic.com/c/100x100bb.jpg", "releaseDate" to null),
        )
        val (out, asked, _) = ask(covers::_apple, listOf(dictOf("results" to results)))
        assertEqual(Pair(asked[0]["term"], out.map { c -> c["label"] }), Pair(listOf("Ada Orbits (Remastered)"), listOf("Orbits", "")))
        assertEqual(Pair(out[0]["thumb"], out[0]["url"]), Pair("https://is1.mzstatic.com/a/300x300bb.jpg", "https://is1.mzstatic.com/a/1200x1200bb.jpg"))
        assertEqual(Triple(out[0]["detail"], out[0]["artist"], out[1]["detail"]), Triple("Ada · 1999", "Ada", ""))
        assertEqual(ask(covers::_apple, listOf(dictOf()), "moons").second[0]["term"], listOf("moons"))
    }

    @Test fun test_deezer_asks_again_in_plain_words() {
        val found = dictOf(
            "data" to mutableListOf(
                dictOf("title" to "Orbits", "artist" to dictOf("name" to "Ada"), "cover_xl" to "xl", "cover_medium" to "m"),
                dictOf("title" to "no picture"),
                dictOf("cover_xl" to "xl2", "artist" to null),
            ),
        )
        val (out, asked, _) = ask(covers::_deezer, listOf(dictOf(), found))
        assertEqual(asked.map { a -> a["q"]!![0] }, listOf("artist:\"Ada\" album:\"Orbits\"", "Ada Orbits"))
        assertEqual(out.map { c -> Triple(c["thumb"], c["url"], c["artist"]) }, listOf(Triple("m", "xl", "Ada"), Triple("xl2", "xl2", "")))
        for ((query, answer) in listOf(Pair("moons", dictOf()), Pair("", dictOf("data" to mutableListOf(dictOf("cover_xl" to "x")))))) {
            assertEqual(len(ask(covers::_deezer, listOf(answer), query).second), 1, "asked once")
        }
    }

    @Test fun test_which_sources_are_asked() {
        patch(covers, "_album", returnValue = ALBUM) { patch(covers, "_apple", returnValue = listOf("a")) { apple ->
            patch(config, "METADATA_ONLINE", false) {
                assertEqual(covers.candidates(1, "apple"), listOf<Any?>())
            }
            apple.assertNotCalled()
            patch(config, "METADATA_ONLINE", true) {
                assertEqual(covers.candidates(1, "apple", "  two   words " + "x".repeat(300)), listOf("a"))
                assertEqual(apple.callArgs.args[1], ("two words " + "x".repeat(300)).cut(0, 200))
                assertRaisesRegex<covers.CoverError>("unknown source: nope") {
                    covers.candidates(1, "nope")
                }
                patch(discogs, "enabled", returnValue = false) { _ -> patch(discogs, "covers") { asked ->
                    assertEqual(covers.candidates(1, "discogs"), listOf<Any?>())
                    asked.assertNotCalled()
                } }
                patch(discogs, "enabled", returnValue = true) { patch(discogs, "covers", returnValue = listOf("d")) {
                    assertEqual(covers.candidates(1, "discogs"), listOf("d"))
                } }
            }
        } }
    }
}


class ChooseTest : TestCase() {
    lateinit var applied: MutableList<List<Any?>>

    override fun setUp() {
        applied = mutableListOf()
        for ((target, name, value) in listOf(
            Triple(covers, "_album", { _: Any? -> dictOf("id" to 1, "key" to "k") }),
            Triple(covers, "_apply", Mock(sideEffect = every { a -> applied.add(a); "d1" })),
            Triple(covers, "thumbnailsOf", { _: Any?, fmt: Any? -> if (truthy(fmt)) "d1" else "" }),
        )) {
            val p = patcher(target, name, value)
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun refused(words: String, call: () -> Any?) {
        assertRaisesRegex<covers.CoverError>(words) {
            call()
        }
        assertEqual(applied, listOf<Any?>())
    }

    @Test fun test_a_picture_of_ones_own() {
        refused("JPEG, PNG or WebP") { covers.upload(1, "image/gif", b("GIF89a")) }
        refused("JPEG, PNG or WebP") { covers.upload(1, "image/png", JPEG) }
        patch(covers, "MAX_IMAGE_BYTES", 3) {
            refused("too big") { covers.upload(1, "image/jpeg", JPEG) }
        }
        patch(covers, "thumbnailsOf", returnValue = "") {
            refused("could not be read") { covers.upload(1, "image/jpeg", JPEG) }
        }
        assertEqual(covers.upload(1, " IMAGE/JPEG; q=1", JPEG), "d1")
        assertEqual(applied[0][2], "upload")
    }

    @Test fun test_nothing_or_what_cannot_be_read() {
        refused("nothing to choose") { covers.choose(1) }
        patch(covers, "fetchImage", returnValue = Pair("image/jpeg", b("no picture"))) {
            refused("could not read") { covers.choose(1, url = "https://i.discogs.com/a.jpg") }
        }
    }

    @Test fun test_where_a_cover_came_from_is_kept() {
        patch(covers, "fetchImage", returnValue = Pair("image/jpeg", JPEG)) { fetched ->
            covers.choose(1, url = "https://i.discogs.com/a.jpg", source = "elsewhere")
            assertEqual(applied.last().cut(2, 4), Pair("online", "https://i.discogs.com/a.jpg"))
            patch(
                discogs, "coverPage", returnValue = "release/5") { patch(
                discogs, "imageOf", returnValue = "https://i.discogs.com/full.jpg") {
                covers.choose(1, url = "discogs:release/5", source = "discogs", auto = true)
            } }
            assertEqual(fetched.callArgs.args, listOf("https://i.discogs.com/full.jpg"))
            assertEqual(applied.last().cut(2), Triple("discogs", "discogs:release/5", true))
        }
    }

    @Test fun test_discogs_that_does_not_answer() {
        patch(
            discogs, "coverPage", returnValue = "") { patch(
            discogs, "imageOf", sideEffect = discogs.DiscogsError("Discogs is busy")) {
            refused("Discogs is busy") { covers.choose(1, url = "discogs:release/5", source = "discogs") }
        } }
    }
}


/** What an album's own files offer, without a library or ffmpeg. */
class FilesTest : TestCase() {
    fun offer(folder: Path?, discs: List<Dict> = listOf(), tracks: List<Dict> = listOf(), digests: Map<String, Any?>? = null, realTrack: Boolean = true): List<Dict> {
        fun query(sql: String, _a: Any?): Any? {
            return if ("FROM tracks" in sql) tracks.toMutableList() else discs.toMutableList()
        }

        fun real(path: String, _libs: Any?): Any? {
            return if (path == "Album") folder else if (realTrack) Path(path) else null
        }

        patch(libraries, "roots", returnValue = listOf<Any?>()) { _ -> patch(libraries, "real", ::real) { _ -> patch(database, "query", ::query) { _ ->
            patch(art, "makeThumbnails", { p: Path -> (digests ?: mapOf())[p.name] ?: "" }) { _ ->
                return covers._fromFiles(dictOf("id" to 1, "key" to "k", "folder" to "Album"))
            }
        } } }
    }

    @Test fun test_a_folder_that_cannot_be_listed_still_offers_the_embedded_picture() {
        val folder = Path("Album")
        val got = patch(folder, "iterdir", sideEffect = PermissionError(13, "denied")) { listing ->
            offer(folder, tracks = listOf(dictOf("path" to "Album/01.flac")), digests = dictOf("01.flac" to "e1")).also { listing.assertCalledOnce() }
        }
        assertEqual(got.map { c -> Pair(c["label"], c["digest"]) }, listOf(Pair("Embedded in the tracks", "e1")))
    }

    @Test fun test_the_discs_of_a_set_come_first_and_nothing_twice() {
        val discs = mutableListOf(dictOf("name" to "Disc one", "title" to "T1", "art_hash" to "d1"), dictOf("name" to "", "title" to "T2", "art_hash" to "d1"))
        discs += listOf(dictOf("name" to "", "title" to "T3", "art_hash" to ""), dictOf("name" to "", "title" to "T4", "art_hash" to "d4"))
        lateinit var got: List<Dict>
        with_(tempfile.TemporaryDirectory()) { tmp ->
            for (name in listOf("a.jpg", "b.png", "broken.jpg", ".hidden.jpg", "notes.txt")) {
                (Path(tmp) / name).writeBytes(b("x"))
            }
            val digests = dictOf("a.jpg" to "d1", "b.png" to "f1", ".hidden.jpg" to "h", "notes.txt" to "n", "01.flac" to "f1")
            got = offer(Path(tmp), discs, listOf(dictOf("path" to "Album/01.flac")), digests)
        }
        assertEqual(got.map { c -> Pair(c["label"], c["digest"]) }, listOf(Pair("Disc one", "d1"), Pair("T4", "d4"), Pair("b.png", "f1")))
    }

    @Test fun test_an_album_whose_places_are_not_there() {
        assertEqual(offer(null, tracks = listOf(dictOf("path" to "Album/01.flac")), digests = dictOf("01.flac" to "e"), realTrack = false), listOf<Any?>())
    }
}


class AutomaticTest : TestCase() {
    val ALBUM = dictOf("id" to 1, "key" to "k", "title" to "Orbits", "artist" to "Ada")

    fun pick(candidates: List<Pair<String, String>>, choose: List<Any>): String {
        patch(covers, "autoCandidates", returnValue = candidates.asSequence()) { _ -> patch(covers, "choose", sideEffect = choose) { _ ->
            return covers.autoPick(ALBUM)
        } }
    }

    @Test fun test_the_next_place_after_one_whose_picture_is_broken() {
        assertEqual(pick(listOf(Pair("apple", "a"), Pair("deezer", "b")), listOf(covers.CoverError("404"), "d1")), "deezer")
        assertEqual(pick(listOf(Pair("apple", "a")), listOf(covers.CoverError("404"))), "")
        assertEqual(pick(listOf(Pair("apple", "a"), Pair("deezer", "b")), listOf("")), "", "the owner chose meanwhile")
    }

    @Test fun test_the_automatic_pick_does_not_replace_what_the_owner_chose_meanwhile() {
        patch(covers, "_store", returnValue = false) { kept -> patch(database, "conn") { conn ->
            assertEqual(covers._apply(ALBUM, "d1", "apple", "u", true), "")
            kept.assertCalledOnceWith("k", "d1", "apple", "u", true)
            conn.assertNotCalled()
        } }
    }

    @Test fun test_only_a_cover_picked_from_the_old_release_goes() {
        for (chosen in listOf(null, dictOf("auto" to 0, "source" to "musicbrainz"), dictOf("auto" to 1, "source" to "apple"))) {
            subTest("chosen" to chosen) {
                patch(covers, "_album", returnValue = ALBUM) { _ -> patch(covers, "chosen", returnValue = chosen) { _ -> patch(covers, "forgetAuto") { forgotten ->
                    covers.forgetAutoMusicbrainz(1)
                    forgotten.assertNotCalled()
                } } }
            }
        }
        val c = sqlite3.connect(":memory:")
        addCleanup { c.close() }
        patch(covers, "_album", returnValue = ALBUM) { _ -> patch(covers, "chosen", returnValue = dictOf("auto" to 1, "source" to "musicbrainz")) { _ ->
            patch(covers, "forgetAuto") { forgotten -> patch(database, "conn", returnValue = c) { _ -> patch(c, "execute") { execute ->
                patch(scanner, "refreshAlbumArt") { looked -> patch(scanner, "albumsChanged") { told ->
                    covers.forgetAutoMusicbrainz(1)
                    forgotten.assertCalledOnceWith("k")
                    assertIn("art_src = ''", execute.callArgs.args[0])
                    looked.assertCalledOnceWith(1)
                    told.assertCalledOnce()
                } }
            } } }
        } }
    }

    @Test fun test_no_pass_while_offline() {
        patch(config, "METADATA_ONLINE", false) { _ -> patch(covers, "albumsWithoutCover") { todo ->
            assertEqual(covers.runAutoPass(), 0)
            todo.assertNotCalled()
        } }
    }

    @Test fun test_an_album_whose_search_failed_is_not_noted_as_without_cover() {
        patch(config, "METADATA_ONLINE", true) { _ -> patch(covers, "albumsWithoutCover", returnValue = listOf(ALBUM)) { _ ->
            patch(covers, "_ownerChose", returnValue = false) { _ -> patch(covers, "autoPick", sideEffect = OSError("down")) { _ ->
                patch(covers, "_store") { kept -> patch(time, "sleep") { _ ->
                    patch(covers, "_autoState", dictOf("running" to false, "done" to 0, "total" to 0, "found" to 0)) { _ -> patch(builtins, "print") { said ->
                        assertEqual(covers.runAutoPass(), 1)
                        assertEqual(covers.autoState(), dictOf("running" to false, "done" to 1, "total" to 1, "found" to 0))
                        kept.assertNotCalled()
                        said.assertCalledOnceWith("  cover for 'Orbits': down")
                    } }
                } }
            } }
        } }
    }

    @Test fun test_asking_to_look_again_counts_once() {
        patch(config, "METADATA_ONLINE", true) { _ -> patch(covers, "albumsWithoutCover", returnValue = listOf<Any?>()) { todo ->
            patch(covers, "_autoState", dictOf("running" to false, "done" to 0, "total" to 0, "found" to 0)) { _ ->
                covers.requestRetry()
                covers.runAutoPass()
                covers.runAutoPass()
            }
            assertEqual(todo.callArgsList.map { c -> c.args }, listOf(listOf(true), listOf(false)))
        } }
    }
}


/** `with patcher:` for one that was made before. */
fun <T> Patcher<T>.using(block: () -> Unit) {
    start()
    try {
        block()
    } finally {
        stop()
    }
}
