/** POST /api/outbox, the line "episode": how far somebody got in an episode without the server. The last word by time, for who follows it only. */
package test_episode_lines

import base.*
import org.junit.Test
import server.*
import testing.*

val TITLE = "Harbour lights"; val WHEN = 1_795_000_000; val LENGTH = 3600


class EpisodeLineTest : test_podcastrelay.Publisher() {
    var n: Int = 0
    override fun setUp() {
        super.setUp()
        n = 0
        for ((what, value) in listOf(Pair(episodeahead, "_clientAt"), Pair(outbox, "_plays"))) {
            val p = patcher(what, value, if (what === episodeahead) -1e9 else mutableMapOf<Any?, Any?>())
            p.start()
            addCleanup { p.stop() }
        }
        change("UPDATE u.podcast_episodes SET title = ?, published = ?, duration = ? WHERE id = 1", TITLE, WHEN, LENGTH)
    }

    fun change(sql: String, vararg values: Any?) {
        database.lock().hold {
            database.conn().execute(sql, *values)
            database.conn().commit()
        }
    }

    fun line(position: Number, ago: Number = 60.0, vararg more: Pair<String, Any?>): Dict {
        n += 1
        val line = dictOf("id" to "line-${f(n, "020d")}", "what" to "episode", "at" to time.time() - ago.toDouble(), "profile" to "main", "podcast" to 1, "episode" to number)
        return dictOf(*line.pairs, "title" to TITLE, "published" to WHEN, "position" to position, "played" to false, *more)
    }

    fun line(vararg more: Pair<String, Any?>) = line(600.0, 60.0, *more)

    fun said(vararg lines: Dict, only: String = ""): List<String> {
        val got = outbox.take(dictOf("server" to database.serverId(), "now" to time.time(), "before" to null, "lines" to lines.toMutableList()), only)
        return got.list<Dict>("lines").map { a -> a.str("is") + (if ("why" in a) ":" + a.str("why") else "") }
    }

    fun place(who: String = "main"): Any? {
        val rows = database.query("SELECT position, played FROM u.podcast_places WHERE profile = ? AND episode = 1", who)
        return if (rows.isNotEmpty()) Pair(rows[0]["position"], rows[0]["played"]) else null
    }

    @Test fun test_a_place_is_taken_once() {
        val line = this.line(600.04)
        assertEqual(said(line), listOf("taken"))
        assertEqual(place(), Pair(600.0, 0))
        assertEqual(said(line), listOf("known"))
        assertEqual(podcasts.beginsAt(number, "main"), 595)
        assertFalse(podcasts.episode(number)["new"])
    }

    @Test fun test_the_last_word_wins_in_whatever_order_it_comes() {
        assertEqual(said(line(900, ago = 100)), listOf("taken"))
        assertEqual(said(line(600, ago = 200)), listOf("older"))
        assertEqual(place(), Pair(900, 0))
        assertEqual(said(line(300, ago = 50)), listOf("taken"), "going back is a word too")
        assertEqual(place(), Pair(300, 0))
    }

    @Test fun test_what_was_done_at_home_since_stays() {
        podcasts.keepPlace(number, "main", 1200.0, float(LENGTH), 0.0)
        assertEqual(said(line(600)), listOf("older"))
        podcasts.mark(number, true)
        assertEqual(said(line(700, ago = 30)), listOf("older"))
        assertEqual(place(), Pair(0, 1))
    }

    @Test fun test_played() {
        assertEqual(said(line(LENGTH - 60, ago = 90)), listOf("taken"))
        assertEqual(place(), Pair(0, 1), "the last minute is the end, as at home")
        assertEqual(said(line(0, ago = 80)), listOf("taken"))
        assertEqual(place(), Pair(0, 0), "said by hand: not played")
        assertEqual(said(line(100, ago = 70, "played" to true)), listOf("taken"))
        assertEqual(place(), Pair(0, 1))
    }

    @Test fun test_the_day_it_was_listened_to() {
        fun day(): Any? {
            val rows = database.query("SELECT day FROM u.podcast_heard /* every profile */")
            return if (rows.isNotEmpty()) rows[0]["day"] else null
        }

        said(line(20, ago = 90))
        assertIsNone(day(), "not half a minute")
        said(line(400, ago = 3 * 86400))
        assertEqual(day(), podcasts.day(time.time() - 3 * 86400), "when it was, not when it is told")
        said(line(0, ago = 10, "played" to true))
        assertEqual(day(), podcasts.day(time.time() - 10))
    }

    /** What is asked for when these places are told one after the other: (seconds ago, position). */
    fun wanted(vararg steps: Pair<Number, Number>, only: String = "", who: String = "main"): List<Any?> {
        outbox._plays.clear()
        change("DELETE FROM u.podcast_places /* every profile */")  // the last word by time is of this time
        val want = patch(episodewave, "want") { want ->
            for ((ago, position) in steps) {
                said(line(position, ago, "profile" to who), only = only)
            }
            want
        }
        return want.callArgsList.map { c -> c.args }
    }

    /** The server plays nothing then, and would never make one. */
    @Test fun test_one_that_a_client_plays_by_itself_gets_its_waveform() {
        assertEqual(wanted(Pair(62, 1000), Pair(31, 1031)), listOf(Pair(number, "main")))
    }

    @Test fun test_a_place_alone_gets_none() {
        assertEqual(wanted(Pair(1, 1000)), listOf<Any?>())
        assertEqual(wanted(Pair(20, 1000), Pair(1, 1018)), listOf<Any?>(), "not half a minute yet")
        assertEqual(wanted(Pair(20, 1000), Pair(10, 2400), Pair(1, 2410)), listOf<Any?>(), "moved by hand")
        assertEqual(wanted(Pair(20, 1000), Pair(11, 1032)), listOf<Any?>(), "faster than anybody listens")
        assertEqual(wanted(Pair(15, 1000), Pair(10, 1011), Pair(5, 1022), Pair(1, 1033)), listOf<Any?>(), "with two jumps in it")
        assertEqual(wanted(Pair(62, 1000), Pair(31, 1000), Pair(1, 1000)), listOf<Any?>(), "paused")
        assertEqual(wanted(Pair(900, 1000), Pair(1, 1031)), listOf<Any?>(), "paused for long between them")
        assertEqual(wanted(Pair(9031, 1000), Pair(9000, 1031)), listOf<Any?>(), "told later")
    }

    /** Else its next place would end each one that was begun, and they count. */
    @Test fun test_what_is_made_ahead_of_time_waits_while_a_client_plays() {
        patch(episodeahead, "_clientAt", -1e9) { patch(player, "inUse", returnValue = false) {
            assertEqual(wanted(Pair(60, 1000)), listOf<Any?>())
            assertFalse(episodeahead._inUse())
            assertEqual(wanted(Pair(20, 1000), Pair(1, 1018)), listOf<Any?>())
            assertTrue(episodeahead._inUse())
        } }
    }

    @Test fun test_nor_from_outside_nor_in_private() {
        assertEqual(wanted(Pair(62, 1000), Pair(31, 1031), only = "main"), listOf<Any?>())
        patch(profiles, "setting", returnValue = true) {
            assertEqual(wanted(Pair(62, 1100), Pair(31, 1131)), listOf<Any?>())
        }
    }

    @Test fun test_a_clock_ahead_is_never_the_last_word_for_good() {
        assertEqual(said(line(600, ago = -9e6)), listOf("taken"))
        podcasts.keepPlace(number, "main", 1200.0, float(LENGTH), time.time())
        assertEqual(place(), Pair(1200, 0))
        assertLessEqual(database.query("SELECT changed FROM u.podcast_places /* every profile */")[0]["changed"], time.time())
    }

    @Test fun test_only_who_follows_it() {
        val robin = profiles.add("Robin")
        assertEqual(said(line("profile" to robin)), listOf("refused:episode"))
        assertIsNone(place(robin))
        assertEqual(said(line("profile" to "gone")), listOf("refused:profile"))
        assertEqual(said(line(), only = robin), listOf("refused:profile"), "from outside: one's own only")
        podcasts.remove(1)
        assertEqual(said(line()), listOf("refused:episode"))
        assertIsNone(place())
    }

    /** After a backup was put back, numbers can be given anew. */
    @Test fun test_a_number_given_to_another_episode_since() {
        assertEqual(said(line("title" to "Another", "published" to WHEN + 1)), listOf("refused:episode"))
        assertEqual(said(line("podcast" to 2)), listOf("refused:episode"))
        assertIsNone(place())
        assertEqual(said(line("title" to "Harbour light")), listOf("taken"), "the publisher corrected its title")
        assertEqual(said(line(600.0, 10, "published" to 0)), listOf("taken"), "or its date")
    }

    @Test fun test_no_date_is_no_proof() {
        change("UPDATE u.podcast_episodes SET published = 0 WHERE id = 1")
        assertEqual(said(line("title" to "Another", "published" to 0)), listOf("refused:episode"))
    }

    @Test fun test_no_title_is_no_proof() {
        change("UPDATE u.podcast_episodes SET title = 'Untitled' WHERE id = 1")
        assertEqual(said(line("title" to "Untitled", "published" to 1)), listOf("refused:episode"))
        assertEqual(said(line("title" to "Untitled")), listOf("taken"), "its date is")
    }

    @Test fun test_one_that_left_the_feed_keeps_its_place() {
        change("UPDATE u.podcast_episodes SET gone = ? WHERE id = 1", time.time())
        assertEqual(said(line()), listOf("taken"))
        assertEqual(podcasts.episode(number)["position"], 600)
    }

    @Test fun test_what_makes_no_sense_leaves_no_trace() {
        val huge = json.loads("1180591620717411303424")  // 2 ** 70
        var odd: List<Dict> = listOf(-1, "600", null, true, float("nan"), float("inf"), listOf<Any?>()).map { p -> dictOf("position" to p) } + listOf(1, null, "yes").map { p -> dictOf("played" to p) } + listOf(dictOf("at" to null))
        assertEqual(said(*odd.map { o -> line(*o.pairs) }.toTypedArray()), listOf("refused:line") * len(odd))
        odd = listOf(1, 0, -1, "1", null, true, huge, number + 1, float(number)).map { e -> dictOf("episode" to e) }
        odd += listOf("1", null, true, 0, huge, 1.0).map { p -> dictOf("podcast" to p) } + listOf(null, listOf<Any?>(), dictOf(), "\ud800").map { t -> dictOf("title" to t, "published" to t) }
        assertEqual(said(*odd.map { o -> line(*o.pairs) }.toTypedArray()), listOf("refused:episode") * len(odd))
        assertIsNone(place())
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.outbox_seen")[0]["n"], 0)
    }

    @Test fun test_a_place_beyond_any_length() {
        change("UPDATE u.podcast_episodes SET duration = 0 WHERE id = 1")
        assertEqual(said(line(1e11)), listOf("taken"))
        assertEqual(place(), Pair(podcasts.LONGEST, 0))
    }

    @Test fun test_while_podcasts_are_off_the_client_keeps_it() {
        assertIn("episode_lines", hello.answer()["can"])
        renderers.saveSettings("podcasts" to false)
        assertNotIn("episode_lines", hello.answer()["can"])
        val line = this.line()
        assertEqual(said(line), listOf("refused:off"))
        assertIsNone(place())
        renderers.saveSettings("podcasts" to true)
        assertEqual(said(line), listOf("taken"), "the same line, sent again")
    }

    @Test fun test_nothing_of_it_is_in_the_history() {
        said(line())
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.listens /* every profile */")[0]["n"], 0)
    }
}
