/** Episodes of podcasts in playlists: what a line says, for whom, and what plays (server/playlists.py, server/podcasts.py). */
package test_playlist_episodes

import base.*
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import test_podcastfeed.answered
import test_podcastfeed.feed
import test_podcastfeed.item
import testing.*

val DAY = 86400


@RunWith(OwnTests::class)
class PlaylistEpisodes : test_podcast_play.EpisodeTest() {
    lateinit var kim: String

    override fun setUp() {
        super.setUp()
        kim = profiles.add("Kim")
        sql("INSERT INTO u.podcast_follows (profile, podcast, since) VALUES (?, 1, ?)", kim, time.time())
    }

    fun sql(text: String, vararg args: Any?) {
        database.lock().hold {
            database.conn().execute(text, *args)
            database.conn().commit()
        }
    }

    fun publishes(vararg items: String) {
        database.lock().hold {
            podcasts._store(database.conn(), 1, podcastfeed.read(feed("".join(items.toList()))), answered(""), time.time())
            database.conn().commit()
        }
    }

    fun tidy() {
        database.lock().hold {
            podcasts.tidy(database.conn())
            database.conn().commit()
        }
    }

    fun make(vararg tracks: Any?): Dict {
        return playlists.create(dictOf("name" to "Sunday", "track_ids" to tracks.map { t -> if (t == "E") number else t }))
    }

    fun line(playlist: String, n: Int = 1): Dict {
        return playlists.get(playlist).list<Dict>("items")[n]
    }

    fun leaves(days: Int = 0) {
        sql("UPDATE u.podcast_follows SET ended = ? WHERE profile = 'main'", time.time() - days * DAY)
    }

    @Test fun test_a_line() {
        put(1800)
        podcasts.like(number, true)
        val made = make(1, "E", 2)
        assertEqual(listOf(made["added"], made["missing"], made["tracks"], made["episodes"]), listOf(listOf(1, 2, 3), 0, 3, 1))
        val page = playlists.get(made.str("id"))
        val music = page.list<Dict>("items")[0]; val one = page.list<Dict>("items")[1]
        assertEqual(music.keys, mutableSetOf("item", "id", "title", "artist", "album", "album_id", "art_hash", "duration", "liked"), "music as before")
        val name = podcasts.get(1)["title"]
        assertEqual(listOf(one["id"], one["artist"], one["album"], one["album_id"], one["kind"]), listOf(number, name, name, null, "episode"))
        assertEqual(listOf(one["liked"], one["position"], one["played"], one["can_play"], one["why"]), listOf(true, 1800, false, true, ""))
        assertEqual(page["duration"], 400 + one["duration"])
        val episode = podcasts.get(1).list<Dict>("items")[0]
        for (word in listOf("title", "short_title", "published", "bookmarks", "codec", "bitrate", "sample_rate", "bits", "podcast", "duration")) {
            assertEqual(one[word], episode[word], word)
        }
        assertNotIn("files.example", json.dumps(page))
    }

    @Test fun test_music_alone() {
        lateinit var page: Dict
        patch(podcasts, "asLine", sideEffect = AssertionError()) {
            page = playlists.get(make(1, 2).str("id"))
        }
        assertEqual(Triple(page["episodes"], page["duration"], page["items"].map { i -> i["id"] }), Triple(0, 400, listOf(1, 2)))
    }

    @Test fun test_a_folder_of_music_with_that_name() {
        for (path in listOf("episode: one/01.flac", "episode:${"a".repeat(58)}/1.mp3")) {
            sql("UPDATE tracks SET path = ? WHERE id = 2", path)
            val p = make(1, 2)
            val page = playlists.get(p.str("id"))
            assertEqual(listOf(page["episodes"], page["duration"], page.list<Any?>("items")[1]["id"], "kind" in page.list<Any?>("items")[1]), listOf(0, 400, 2, false))
        }
    }

    @Test fun test_a_line_that_went_for_good_spares_nothing() {
        publishes(item(2), item(1))
        val p = make(1, "E").str("id")
        sql("UPDATE u.podcast_episodes SET gone = 5 WHERE id = 1")
        sql("UPDATE u.playlist_tracks SET removed_at = 5 WHERE playlist = ? AND item = 2", p)
        tidy()
        publishes(item(2))
        assertEqual(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1"), listOf<Any?>())
    }

    @Test fun test_only_who_follows_it_can_add_it() {
        val bo = profiles.add("Bo")
        profiles.use(bo) {
            val made = make(1, "E")
            assertEqual(Pair(made["tracks"], made["missing"]), Pair(1, 1))
            val e = assertRaises<playlists.PlaylistError> {
                playlists.change(made.str("id"), "add", dictOf("track_ids" to mutableListOf(number)))
            }
            assertEqual(e.status, 404)
        }
        renderers.saveSettings("podcasts" to false)
        assertEqual(make(1, "E")["missing"], 1)
        renderers.saveSettings("podcasts" to true)
        for (wrong in listOf(str(number), float(number), true)) {
            assertRaises<playlists.PlaylistError> {
                playlists.create(dictOf("name" to "x", "track_ids" to mutableListOf(1, wrong)))
            }
        }
    }

    @Test fun test_no_publisher_is_asked() {
        patch(podcastrelay, "file", sideEffect = AssertionError("asked")) {
            val made = make("E", 1)
            playlists.change(made.str("id"), "add", dictOf("track_ids" to mutableListOf(number)))
            playlists.get(made.str("id"))
            assertEqual(playlists.toPlay(made.str("id")).first, listOf(number, 1, number))
        }
    }

    @Test fun test_the_podcast_is_left_and_followed_again() {
        put(1800)
        val p = make(1, "E").str("id")
        podcasts.remove(1)
        val one = line(p)
        assertEqual(listOf(one["id"], one["can_play"], one["why"], one["position"], one["liked"]), listOf(number, false, "left", 0, false))
        assertTrue(one["title"])
        assertEqual(Pair(playlists.get(p)["duration"], playlists.get(p)["episodes"]), Pair(200, 1))
        assertEqual(playlists.toPlay(p), Pair(listOf(1), 0))
        podcasts.restore(1)
        assertEqual(Pair(line(p)["can_play"], line(p)["position"]), Pair(true, 1800))
    }

    @Test fun test_thirty_days_later_whoever_else_follows_it() {
        val p = make(1, "E").str("id")
        leaves(31)
        for (_ in 0 until 2) {
            val one = line(p)
            assertEqual(Triple(one["id"], one["why"], one["podcast"]), Triple(null, "left", null))
            assertFalse(playlists.listing(trackId = number)["playlists"].any { x -> truthy(x["has"]) })
            tidy()
        }
        profiles.use(kim) {
            assertEqual(podcasts.get(1)["episodes"], 1, "it is still Kim's")
        }
        sql("INSERT OR REPLACE INTO u.podcast_follows (profile, podcast, since) VALUES ('main', 1, ?)", time.time())
        assertTrue(line(p)["can_play"])
    }

    /** A playlist keeps neither the podcast nor its address. */
    @Test fun test_nobody_follows_it_for_thirty_days() {
        val p = make(1, "E").str("id")
        val title = line(p)["title"]
        sql("UPDATE u.podcast_follows /* every profile */ SET ended = ?", time.time() - 31 * DAY)
        tidy()
        assertEqual(database.query("SELECT * FROM u.podcasts") + database.query("SELECT * FROM u.podcast_episodes"), listOf<Any?>())
        val one = line(p)
        assertEqual(listOf(one["id"], one["why"], one["title"], one["can_play"]), listOf(null, "left", title, false))
        patch(podcasts, "_read", { a: String, _: Map<String, String?>? -> Pair(answered(a), feed(item(1))) }) {
            podcasts.add(podcasts.look("https://files.example/feed")["found"])
        }
        val again = podcasts.get(2).list<Dict>("items")[0]["id"]
        assertNotEqual(again, number)
        assertEqual(Pair(line(p)["id"], line(p)["can_play"]), Pair(again, true), "the same episode under its new number")
    }

    @Test fun test_one_that_left_its_feed() {
        publishes(item(2), item(1))
        val p = make(1, "E").str("id"); val q = make(2, "E").str("id")
        playlists.change(p, "remove", dictOf("items" to mutableListOf(2)))
        playlists.change(q, "delete", dictOf())
        publishes(item(2))
        sql("UPDATE u.podcast_episodes SET gone = 5 WHERE id = 1")
        publishes(item(2))
        playlists.change(q, "restore", dictOf())
        val one = line(q)
        assertEqual(Triple(one["id"], one["why"], one["can_play"]), Triple(number, "gone", false), "a deleted playlist spares it too")
        playlists.change(q, "remove", dictOf("items" to mutableListOf(2)))
        publishes(item(2))
        assertEqual(len(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1")), 1, "taken out within the hour")
        sql("DELETE FROM u.playlist_tracks WHERE item = 2")
        publishes(item(2))
        assertEqual(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1"), listOf<Any?>())
    }

    @Test fun test_the_copies_follow_the_feed_only_while_it_is_followed() {
        val mine = make(1, "E").str("id")
        val theirs = profiles.use(kim) { make("E").str("id") }
        podcasts.remove(1)
        publishes(item(1).replace("<title>", "<title>New: "))

        fun kept(playlist: String): String {
            return database.query("SELECT title FROM u.playlist_tracks WHERE playlist = ? AND item = ?", playlist, if (playlist == mine) 2 else 1)[0].str("title")
        }

        assertTrue(kept(theirs).startsWith("New: "))
        assertFalse(kept(mine).startsWith("New: "))
        assertFalse(line(mine).str("title").startsWith("New: "))
    }

    @Test fun test_podcasts_are_off() {
        val p = make(1, "E").str("id")
        assertIn("episodes_in_lists", hello.answer()["can"])
        renderers.saveSettings("podcasts" to false)
        assertNotIn("episodes_in_lists", hello.answer()["can"])
        assertEqual(Pair(line(p)["id"], line(p)["why"]), Pair(number, "left"))
        assertEqual(playlists.toPlay(p), Pair(listOf(1), 0))
    }

    @Test fun test_which_ones_it_is_in() {
        val p = make(1, "E").str("id")
        make(1)
        assertEqual(playlists.listing(trackId = number)["playlists"].filter { x -> truthy(x["has"]) }.map { x -> x["id"] }, listOf(p))
        profiles.use(kim) {
            assertEqual(playlists.listing(trackId = number)["playlists"], listOf<Any?>())
        }
    }

    @Test fun test_covers_by_the_order_of_the_lines() {
        sql("UPDATE albums SET art_hash = 'album'")
        patch(podcastpictures, "known", { _: String -> "podcast" }) {
            assertEqual(make("E", 1)["covers"], listOf("podcast", "album"))
            val p = make(1, "E", 2)
            assertEqual(p["covers"], listOf("album", "podcast"))
            podcasts.remove(1)
            assertEqual(playlists.get(p.str("id"))["covers"], listOf("album"))
        }
    }

    @Test fun test_what_plays() {
        val p = make("E", 1, "E").str("id")
        assertEqual(playlists.toPlay(p, 3), Pair(listOf(number, 1, number), 2))
        assertRaises<playlists.PlaylistError> {
            playlists.toPlay(p, most = 2)
        }
        assertEqual(playlists.toPlay(p, most = 3).second, 0)
        patch(player, "zoneFor", { pl }) {
            for (body in listOf(dictOf("playlist" to p, "item" to 2), dictOf("playlist" to p, "shuffle" to true))) {
                val (status, _, said) = ask(home, "POST", "/api/player/play", json.dumps(body), "X_Wax_Client" to "c1", "Content_Type" to "application/json")
                assertEqual(Pair(status, json.loads(said)["queue_length"]), Pair(200, 3))
            }
        }
        until({ answered() })
        podcasts.remove(1)
        assertEqual(playlists.toPlay(p, 1), Pair(listOf(1), 0), "its next one")
        assertEqual(playlists.toPlay(p, most = 1), Pair(listOf(1), 0))
        val e = assertRaises<playlists.PlaylistError> {
            playlists.toPlay(p, 3)
        }
        assertIn("this episode cannot be played", str(e))
        val f = assertRaises<playlists.PlaylistError> {
            playlists.toPlay(onlyLeft())
        }
        assertIn("nothing in this playlist can be played", str(f))
    }

    fun onlyLeft(): String {
        podcasts.restore(1)
        val p = make("E").str("id")
        podcasts.remove(1)
        return p
    }

    @Test fun test_an_older_server_keeps_the_line() {
        val p = make("E", 1).str("id")
        patch(podcasts, "lines", { _: sqlite3.Connection, _: String -> listOf<Dict>() }) {  // as it reads it
            assertEqual(playlists.get(p)["items"].map { i -> i["id"] }, listOf(null, 1))
        }
        playlists.follow()
        assertEqual(line(p, 0)["id"], number)
    }

    @Test fun test_a_long_one() {
        publishes(*(1 until 400).map { n -> item(n) }.toTypedArray())
        val ids = database.query("SELECT id + ? AS id FROM u.podcast_episodes", podcasts.NUMBERS).map { e -> e["id"] }
        val p = playlists.create(dictOf("name" to "Long", "track_ids" to (0 until 10_000).flatMap { i -> listOf(1 + i.mod(2), ids[i.mod(len(ids))]) }))
        assertEqual(Triple(p["tracks"], p["episodes"], p["missing"]), Triple(20_000, 10_000, 0))
        val began = time.monotonic()
        val page = playlists.get(p.str("id"))
        sql("UPDATE u.podcast_episodes SET title = title || '!'")
        tidy()
        assertLess(time.monotonic() - began, 5)
        assertEqual(len(page.list<Dict>("items").filter { i -> truthy(i["can_play"]) }), 10_000)
    }
}
