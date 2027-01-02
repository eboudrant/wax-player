/** Liking an episode: at home, told later through the outbox, for two people, and when the episode or its podcast goes. */
package test_episode_likes

import base.*
import org.junit.Test
import server.*
import test_podcastfeed.answered
import test_podcastfeed.feed
import test_podcastfeed.item
import testing.*

val TITLE = "Harbour lights"; val WHEN = 1_795_000_000


open class LikesBase : test_podcastrelay.Publisher() {
    var n = 0
    var other = 0L
    override fun setUp() {
        super.setUp()
        n = 0
        other = number + 1
        publishes(item(2), item(1))
        change("UPDATE u.podcast_episodes SET title = ?, published = ? WHERE id = 1", TITLE, WHEN)
        userdata._said.clear()
    }

    open fun publishes(vararg items: String) {
        database.lock().hold {
            podcasts._store(
                database.conn(),
                1,
                podcastfeed.read(feed("".join(items.toList()))),
                answered(""),
                time.time(),
            )
            database.conn().commit()
        }
    }

    open fun change(sql: String, vararg values: Any?) {
        database.lock().hold {
            database.conn().execute(sql, *values)
            database.conn().commit()
        }
    }

    open fun tidy() {
        database.lock().hold {
            podcasts.tidy(database.conn())
            database.conn().commit()
        }
    }

    open fun somebodyElse(name: String = "Kim"): String {
        val who = profiles.add(name)
        change("INSERT INTO u.podcast_follows (profile, podcast, since) VALUES (?, 1, ?)", who, time.time())
        return who
    }

    open fun like(on: Boolean = true, number: Any? = null, who: String = "main"): Triple<Int, http.client.HTTPMessage, ByteArray> {
        val told = json.dumps(dictOf("kind" to "episode", "id" to (if (number == null) this.number else number), "liked" to on))
        return ask(home, "POST", "/api/like", told, "Content_Type" to "application/json", "X_Wax_Profile" to who)
    }

    open fun liked(who: String = "main"): List<Any?> {
        profiles.use(who) {
            return podcasts.liked().list<Dict>("items").map { e -> e["id"] }
        }
    }

    open fun rows(): List<Any?> {
        return database.query("SELECT profile, episode, liked FROM u.podcast_likes /* every profile */ ORDER BY profile, episode")
    }

    open fun line(on: Boolean = true, ago: Number = 60.0, vararg more: Pair<String, Any?>): Dict {
        n += 1
        val line = dictOf("id" to "line-${f(n, "020d")}", "what" to "like", "kind" to "episode", "at" to time.time() - ago.toDouble(), "profile" to "main", "podcast" to 1)
        return dictOf(*line.pairs, "episode" to number, "title" to TITLE, "published" to WHEN, "on" to on, *more)
    }

    /** Behind `on` and `ago` a first word of `more` would be taken for one of them. */
    fun line(vararg more: Pair<String, Any?>) = line(true, 60.0, *more)

    open fun said(vararg lines: Dict, only: String = ""): List<String> {
        val got = outbox.take(dictOf("server" to database.serverId(), "now" to time.time(), "before" to null, "lines" to lines.toMutableList()), only)
        return got.list<Dict>("lines").map { a -> a.str("is") + (if ("why" in a) ":" + a.str("why") else "") }
    }
}


class EpisodeLikesTest : LikesBase() {
    // ── by hand ──

    @Test fun test_everywhere_it_is_shown() {
        assertEqual(like()[0], 200)
        assertEqual(podcasts.get(1)["items"].map { e -> Pair(e["id"], e["liked"]) }, listOf(Pair(other, false), Pair(number, true)))
        assertIs(podcasts.episode(number)["liked"], true)
        assertTrue(podcasts.likes(number))
        podcasts.keepPlace(number, "main", 600.0, 3600.0, 0.0)
        assertIs(podcasts.listing().dict("go_on")["liked"], true)
        val got = podcasts.liked()
        assertEqual(Triple(got["total"], got["more"], got.list<Any?>("items")[0]["id"]), Triple(1, false, number))
        assertEqual(Pair(got.list<Any?>("items")[0]["podcast_title"], "art_hash" in got.list<Any?>("items")[0]), Pair(podcasts.get(1)["title"], true))
        assertEqual(like(false)[0], 200)
        assertEqual(podcasts.liked(), dictOf("total" to 0, "items" to mutableListOf<Any?>(), "more" to false))
    }

    @Test fun test_the_last_liked_first() {
        like()
        like(number = other)
        assertEqual(liked(), listOf(other, number))
        like()
        assertEqual(liked(), listOf(other, number), "it was liked already")
        like(false)
        like()
        assertEqual(liked(), listOf(number, other))
    }

    @Test fun test_not_among_the_music() {
        like()
        assertEqual(userdata.likedTracks(), listOf<Any?>())
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.likes /* every profile */")[0]["n"], 0)
        assertEqual(ask(home, "POST", "/api/like", json.dumps(dictOf("kind" to "track", "id" to number, "liked" to true)), "Content_Type" to "application/json")[0], 404,
        )
    }

    @Test fun test_the_other_pages_of_the_same_person_are_told() {
        val kim = somebodyElse()
        like()
        assertEqual(userdata.likesSaid("main").map { s -> Triple(s["kind"], s["id"], s["liked"]) }, listOf(Triple("episode", number, true)))
        assertEqual(said(line(false, ago = -1)), listOf("taken"))
        assertEqual(userdata.likesSaid("main").map { s -> Triple(s["kind"], s["id"], s["liked"]) }, listOf(Triple("episode", number, false)))
        assertEqual(userdata.likesSaid(kim), listOf<Any?>())
    }

    @Test fun test_what_cannot_be_liked() {
        val kim = profiles.add("Kim")
        for ((number, who) in listOf(Pair(other + 1, "main"), Pair(1, "main"), Pair(0, "main"), Pair(this.number, kim))) {
            assertEqual(like(number = number, who = who)[0], 404, Pair(number, who))
        }
        assertEqual(like(number = "x")[0], 400)
        renderers.saveSettings("podcasts" to false)
        assertEqual(Pair(like()[0], ask(home, "GET", "/api/podcasts/liked")[0]), Pair(404, 404))
        assertEqual(rows(), listOf<Any?>())
    }

    @Test fun test_a_long_list_in_parts() {
        var first: Any? = null
        var second: Any? = null
        patch(podcasts, "PAGE", 1) {
            like()
            like(number = other)
            val (first_, second_) = listOf(0, 1).map { n -> ask(home, "GET", "/api/podcasts/liked?start=$n")[2] }; first = first_; second = second_
        }
        for ((got, number, more) in listOf(Triple(first, other, b("true")), Triple(second, this.number, b("false")))) {
            assertIn(str(number).encode(), got)
            assertIn(b("\u0022more\u0022: ") + more, got)
            assertIn(b("\u0022total\u0022: 2"), got)
        }
    }

    // ── who sees it ──

    @Test fun test_each_their_own() {
        val kim = somebodyElse()
        like(who = kim)
        assertEqual(Pair(liked(), liked(kim)), Pair(listOf<Any?>(), listOf(number)))
        assertFalse(podcasts.likes(number))
        assertIs(podcasts.episode(number)["liked"], false)
    }

    @Test fun test_one_that_left_the_feed_is_there_for_who_likes_it() {
        val kim = somebodyElse()
        like()
        publishes(item(2))
        change("UPDATE u.podcast_episodes SET gone = 1 WHERE id = 1")
        publishes(item(2))
        assertEqual(liked(), listOf(number), "not cleaned away after the 30 days")
        assertIs(podcasts.episode(number)["gone"], true)
        profiles.use(kim) { assertRaises<podcasts.NotHere> {
            podcasts.episode(number)
        } }
        like(false)
        publishes(item(2))
        assertEqual(database.query("SELECT 1 FROM u.podcast_episodes WHERE id = 1"), listOf<Any?>(), "nobody likes it any more")
    }

    // ── no longer followed ──

    @Test fun test_one_of_two_stops() {
        val kim = somebodyElse()
        like()
        like(who = kim)
        podcasts.remove(1)
        tidy()
        assertEqual(Pair(liked(), podcasts.likes(number)), Pair(listOf<Any?>(), false))
        podcasts.restore(1)
        assertEqual(liked(), listOf(number), "within 30 days it is there again")
        podcasts.remove(1)
        change("UPDATE u.podcast_follows SET ended = 1 WHERE profile = 'main'")
        tidy()
        assertEqual(rows(), listOf(dictOf("profile" to kim, "episode" to 1, "liked" to 1)), "the podcast stays, for who follows it")
    }

    @Test fun test_the_last_one_stops() {
        like()
        podcasts.remove(1)
        change("UPDATE u.podcast_follows SET ended = 1")
        tidy()
        assertEqual(rows(), listOf<Any?>())
    }

    @Test fun test_a_profile_with_a_like_is_not_empty() {
        val kim = somebodyElse()
        like(who = kim)
        change("DELETE FROM u.podcast_follows WHERE profile = ?", kim)
        assertRaises<profiles.ProfileError> {
            profiles.remove(kim)
        }
    }

    // ── told later ──

    @Test fun test_the_last_word_wins_in_whatever_order_it_comes() {
        val line = this.line(ago = 100)
        assertEqual(said(line, line), listOf("taken", "known"))
        assertEqual(said(this.line(false, ago = 200)), listOf("older"))
        assertEqual(liked(), listOf(number))
        assertEqual(said(this.line(false, ago = 50), this.line(true, ago = 70)), listOf("taken", "older"), "taken back is a word too")
        assertEqual(liked(), listOf<Any?>())
        like()
        assertEqual(said(this.line(false, ago = 20)), listOf("older"), "what was done here since stays")
        assertEqual(liked(), listOf(number))
    }

    @Test fun test_for_who_follows_it() {
        val kim = profiles.add("Kim")
        assertEqual(said(line("profile" to kim)), listOf("refused:episode"))
        assertEqual(said(line(), only = kim), listOf("refused:profile"))
        assertEqual(said(line("episode" to number + 5), line("podcast" to 2), line("title" to "Another", "published" to 5)), listOf("refused:episode") * 3)
        assertEqual(said(line("on" to "yes"), line("at" to null)), listOf("refused:line") * 2)
        podcasts.remove(1)
        assertEqual(said(line()), listOf("refused:episode"))
        assertEqual(rows(), listOf<Any?>())
    }

    @Test fun test_while_podcasts_are_off_the_client_keeps_it() {
        assertIn("episode_likes", hello.answer()["can"])
        renderers.saveSettings("podcasts" to false)
        assertNotIn("episode_likes", hello.answer()["can"])
        val line = this.line()
        assertEqual(said(line), listOf("refused:off"))
        renderers.saveSettings("podcasts" to true)
        assertEqual(said(line), listOf("taken"))
    }

    // ── while it plays ──

    @Test fun test_taken_back_always_works() {
        like()
        publishes(item(2))
        assertEqual(listOf(false, false, true, false).map { on -> like(on)[0] }, listOf(200) * 4, "it left its feed: twice, and given again")
        publishes(item(2), item(1))
        like()
        change("UPDATE u.podcast_episodes SET title = ?, published = ? WHERE id = 1", TITLE, WHEN)
        podcasts.remove(1)
        assertEqual(said(line(true, ago = -1)), listOf("refused:episode"))
        assertEqual(listOf(false, true).map { on -> like(on)[0] }, listOf(200, 404))
        podcasts.restore(1)
        assertEqual(liked(), listOf<Any?>())
        like()
        podcasts.remove(1)
        assertEqual(said(line(false, ago = 0)), listOf("taken"))
        podcasts.restore(1)
        assertEqual(liked(), listOf<Any?>())
    }

    @Test fun test_by_hand_after_the_clock_was_set_back() {
        like()
        change("UPDATE u.podcast_likes SET changed = ? WHERE profile = 'main'", time.time() + 3600)
        like(false)
        assertEqual(liked(), listOf<Any?>())
    }

    @Test fun test_the_player_says_it_for_who_asks() {
        val kim = somebodyElse()
        like(who = kim)
        val pl = player.Player(poll = false)
        pl.queue = mutableListOf(player.Entry(1, number))
        pl.index = 0
        assertIs(pl.state()["track"]["liked"], false)
        profiles.use(kim) {
            assertIs(pl.state()["track"]["liked"], true)
        }
    }
}
