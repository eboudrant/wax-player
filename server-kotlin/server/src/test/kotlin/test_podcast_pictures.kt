/** The pictures of podcasts (server/podcastpictures.py): a pretend internet, invented podcasts. */
package test_podcast_pictures

import base.*
import org.junit.Test
import server.*
import server.media as media_
import test_outward.Pretend
import test_podcastfeed.answered
import test_podcastfeed.feed
import test_podcastfeed.item
import testing.*

val PICTURE = "https://files.example/cover.jpg?key=secret"


fun picture(color: String = "red", codec: String = "mjpeg", form: String = "mjpeg", size: String = "64x64"): ByteArray {
    val made = mutableListOf("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=$color:s=$size", "-frames:v", "1", "-c:v", codec, "-f", form, "pipe:1")
    return subprocess.run(made, check = true, captureOutput = true).stdout
}


class Pictures : test_podcastrelay.Publisher() {
    override fun setUp() {
        skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
        super.setUp()
        podcastpictures._unwritten.clear()
        (root / "art").mkdir(existOk = true)
        val p = patcher(config, "ART_DIR", root / "art")
        p.start()
        addCleanup { p.stop() }
        sends(picture())
        database.conn().execute("UPDATE u.podcasts SET picture = ?", PICTURE)
        database.conn().commit()
    }

    fun sends(body: ByteArray, status: Int = 200, vararg headers: Pair<String, Any?>) {
        server.answers["/cover.jpg"] = { h: Pretend -> h.say(status, body, *headers) }
    }

    fun shown(): String {
        return podcasts.listing().list<Dict>("podcasts")[0].str("art_hash")
    }

    fun age(seconds: Double) {
        database.conn().execute("UPDATE podcast_pictures SET due = due - ?", seconds)
        database.conn().commit()
    }

    @Test fun test_it_is_fetched_once_and_served_like_a_cover() {
        assertEqual(shown(), "")
        assertTrue(podcasts.pictureStep())
        assertFalse(podcasts.pictureStep())
        val digest = shown()
        val (status, headers, body) = ask(home, "GET", "/art/$digest-300.jpg")
        assertEqual(Triple(status, headers["Content-Type"], body.cut(0, 2)), Triple(200, "image/jpeg", b("\u00ff\u00d8")))
        assertEqual(podcasts.get(1)["art_hash"], digest)
        val kept = json.dumps(database.query("SELECT * FROM podcast_pictures"))
        assertNotIn("files.example", kept)
        assertNotIn("secret", kept)
    }

    @Test fun test_looking_at_a_page_fetches_nothing() {
        for (path in listOf("/api/podcasts", "/api/podcasts/1")) {
            assertEqual(ask(home, "GET", path)[0], 200)
        }
        assertEqual(server.asked_, listOf<Any?>())
    }

    @Test fun test_what_is_no_picture() {
        val gif = b("GIF89a") + ByteArray(200)
        for (body in listOf(b("<svg xmlns='http://www.w3.org/2000/svg'/>"), b("<!doctype html>"), b("\u00ff\u00d8\u00ff") + ByteArray(50), gif, b(""))) {
            sends(body, 200, "Content_Type" to "image/jpeg")
            assertEqual(podcastpictures.fetch(PICTURE), "", body.cut(0, 10))
        }
        sends(picture(size = "9000x9000", codec = "png", form = "image2pipe"))
        assertEqual(podcastpictures.fetch(PICTURE), "", "too many pixels")
        assertEqual((root / "art").iterdir().toMutableList(), listOf<Any?>())
    }

    @Test fun test_one_that_cannot_be_had_is_asked_for_again_a_day_later() {
        sends(b(""), 404)
        assertTrue(podcasts.pictureStep())
        assertFalse(podcasts.pictureStep())
        age(podcastpictures.AGAIN + 1)
        sends(picture())
        assertTrue(podcasts.pictureStep())
        assertTrue(shown())
    }

    @Test fun test_another_picture_at_the_same_address() {
        podcasts.pictureStep()
        val first = shown()
        age(podcastpictures.AGAIN + 1)
        assertFalse(podcasts.pictureStep())
        age(podcastpictures.RENEW)
        sends(b(""), 500)
        assertTrue(podcasts.pictureStep())
        assertEqual(shown(), first, "the one that is here stays")
        age(podcastpictures.RENEW + 1)
        sends(picture("blue"))
        assertTrue(podcasts.pictureStep())
        assertNotIn(shown(), Pair(first, ""))
    }

    @Test fun test_the_feed_names_another_address() {
        podcasts.pictureStep()
        val first = shown()
        val now = listOf("new", "newer").map { n -> feed(item(1)).replace(b("<item>"), "<itunes:image href=\"https://files.example/$n.jpg\"/><item>".encode(), 1) }
        server.answers["/newer.jpg"] = { h: Pretend -> h.say(500) }; server.answers["/new.jpg"] = server.answers["/newer.jpg"]
        for (data in now) {
            patch(podcasts, "_read", { address: String, _: Map<String, String?>? -> Pair(answered(address), data) }) {
                podcasts.refresh(1)
            }
            assertEqual(shown(), first, "the one that is here, until the other has come")
            assertFalse(podcasts.pictureStep(), "not asked for at each feed")
        }
        age(podcastpictures.AGAIN + 1)
        assertTrue(podcasts.pictureStep())
        assertEqual(shown(), first)
        age(podcastpictures.AGAIN + 1)
        server.answers["/newer.jpg"] = { h: Pretend -> h.say(200, picture("blue")) }
        assertTrue(podcasts.pictureStep())
        assertNotIn(shown(), Pair(first, ""))
        database.lock().hold {
            podcasts.tidy(database.conn())
        }
        assertEqual(len(database.query("SELECT 1 FROM podcast_pictures")), 1)
        assertTrue(shown())
    }

    /** Some versions of ffmpeg make no small one of it. */
    @Test fun test_a_very_thin_picture_is_none_and_not_asked_for_again_and_again() {
        sends(picture())
        val real = original(media_, "jpeg")
        patch(media_, "jpeg", { src: Path, size: Int, fmt: String, maxPixels: Int -> if (size == 300) null else real(src, size, fmt, maxPixels) }) {
            assertTrue(podcasts.pictureStep())
        }
        assertEqual(shown(), "")
        assertFalse(podcasts.pictureStep())
        assertEqual(len(server.asked_), 1)
    }

    /** One that could not be had is not kept back, and the picture that is here stays though the new address failed for somebody before. */
    @Test fun test_what_is_known_of_the_other_address() {
        val new = "https://files.example/new.jpg"
        for ((here, there, want) in listOf(Triple("", null, Pair("", true)), Triple("a".repeat(16), "", Pair("a".repeat(16), false)), Triple("a".repeat(16), "b".repeat(16), Pair("b".repeat(16), false)))) {
            database.lock().hold { patch(podcastpictures, "_whole", { digest: Any? -> true }) {
                val c = database.conn()
                c.execute("DELETE FROM podcast_pictures")
                for ((address, digest) in listOf(Pair(PICTURE, here), Pair(new, there))) {
                    if (digest != null) {
                        c.execute("INSERT INTO podcast_pictures VALUES (?, ?, ?)", podcastpictures._key(address as String), digest, time.time() + 1000)
                    }
                }
                podcastpictures.moved(c, PICTURE, new)
                assertEqual(Pair(podcastpictures.known(new), podcastpictures.due(new)), want)
            } }
        }
    }

    @Test fun test_a_full_disk_does_not_ask_again_and_again() {
        patch(podcastpictures, "known", sideEffect = sqlite3.OperationalError("database or disk is full")) {
            sends(b(""), 404)
            assertRaises<sqlite3.OperationalError> {
                podcasts.pictureStep()
            }
        }
        assertFalse(podcasts.pictureStep())
        assertEqual(len(server.asked_), 1)
        podcastpictures._unwritten[podcastpictures._key(PICTURE)] = 0.0  // a day later
        assertTrue(podcasts.pictureStep())
        assertEqual(podcastpictures._unwritten, dictOf())
    }

    @Test fun test_when_we_are_busy_it_is_asked_for_soon() {
        patch(outward, "fetch", sideEffect = outward.Refused("busy")) {
            assertTrue(podcasts.pictureStep())
        }
        assertFalse(podcasts.pictureStep())
        age(podcastpictures.BUSY + 1)
        assertTrue(podcasts.pictureStep())
        assertTrue(shown())
    }

    @Test fun test_it_is_fetched_once_at_a_time() {
        val go = threading.Event()
        server.answers["/cover.jpg"] = { h: Pretend -> Pair(go.wait(5), h.say(200, picture())) }
        val got = sharedList<Any?>()
        val both = (0 until 2).map { _ -> threading.Thread(target = { got.add(podcastpictures.fetch(PICTURE)) }) }
        for (t in both) {
            t.start()
        }
        time.sleep(0.1)
        go.set()
        for (t in both) {
            t.join(5)
        }
        assertEqual(Pair(len(server.asked_), got), Pair(1, listOf(shown()) * 2))
    }

    @Test fun test_its_files_are_gone() {
        podcasts.pictureStep()
        for (again in listOf(404, 200)) {
            for (f in (root / "art").iterdir()) {
                f.unlink()
            }
            assertEqual(shown(), "", "no address that leads nowhere")
            sends(if (again == 200) picture() else b(""), again)
            assertTrue(podcasts.pictureStep())
            assertFalse(podcasts.pictureStep())
            age(podcastpictures.AGAIN + 1)
        }
        assertTrue(art.artPath("${shown()}-300.jpg"))
    }

    @Test fun test_one_that_is_added_has_it_soon() {
        podcasts._wake.clear()
        assertTrue(podcasts.remove(1))
        patch(podcasts, "_read", { address: String, _: Map<String, String?>? -> Pair(answered(address), feed(item(1))) }) {
            podcasts.add(podcasts.look("https://files.example/feed")["found"])
        }
        assertTrue(podcasts._wake.isSet())
    }

    @Test fun test_a_link_that_is_looked_at_shows_it_when_it_comes_quickly() {
        lateinit var withPicture: ByteArray
        val read = patcher(podcasts, "_read", { address: String, _: Map<String, String?>? -> Pair(answered(address), withPicture) })
        withPicture = feed(item(1)).replace(b("<item>"), "<itunes:image href=\"$PICTURE\"/><item>".encode(), 1)
        read.start()
        try { patch(podcastpictures, "WAITS", 0.05) {
            server.answers["/cover.jpg"] = { h: Pretend -> Pair(time.sleep(0.3), h.say(200, picture())) }
            assertEqual(podcasts.look("https://files.example/feed")["art_hash"], "")
        } } finally { read.stop() }
        podcastpictures.fetch(PICTURE)  // once that one is over
        read.start()
        try {
            age(podcastpictures.RENEW)
            assertTrue(podcasts.look("https://files.example/feed")["art_hash"])
        } finally { read.stop() }
    }

    @Test fun test_the_player_has_it() {
        podcasts.pictureStep()
        val digest = shown()
        val pl = player.Player(poll = false)
        pl.queue = player._entries(listOf(number)).toMutableList(); pl.index = 0
        val soon = patch(covercolors, "soon") { soon ->
            assertEqual(pl.state()["track"]["art_hash"], digest)
            soon
        }
        soon.assertCalledOnceWith(digest)
        patch(pl, "_baseUrl", { "http://home:8780" }) {
            assertIn("http://home:8780/art/$digest-800.jpg", pl._item(0)[1])
        }
    }
}
