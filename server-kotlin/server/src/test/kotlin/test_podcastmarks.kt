/** Bookmarks in episodes: made, changed and taken away, told later in any order, for two people, and when the episode or its podcast goes. */
package test_podcastmarks

import base.*
import org.junit.Test
import server.*
import test_podcastfeed.item
import testing.*

val TITLE = test_episode_likes.TITLE; val WHEN = test_episode_likes.WHEN
val A = "a".repeat(32); val B = "B0".repeat(16)


class MarksTest : test_episode_likes.LikesBase() {
    fun post(body: Any?, who: String = "main"): Pair<Int, Dict> {
        val got = ask(home, "POST", "/api/podcasts/bookmark", json.dumps(body), "Content_Type" to "application/json", "X_Wax_Profile" to who)
        return Pair(got.first, json.loads(got.third) as Dict)
    }

    /** `mark` and `who` stand among the others, by their names: a word by place would be taken for one of them. */
    fun make(vararg more: Pair<String, Any?>): Pair<Int, Dict> {
        val said = dictOf(*more); val mark = said.pop("mark", A); val who = said.pop("who", "main") as String
        return post(dictOf("id" to mark, "episode" to number, "position" to 61.26, *said.pairs), who)
    }

    fun make(mark: String, vararg more: Pair<String, Any?>) = make("mark" to mark, *more)

    fun marks(who: String = "main", number: Long? = null): List<List<Any?>> {
        profiles.use(who) {
            return podcasts.episode(number ?: this.number).list<Dict>("marks").map { m -> listOf(m["id"], m["position"], m["color"], m["comment"]) }
        }
    }

    fun markLine(vararg more: Pair<String, Any?>): Dict {
        val said = dictOf(*more); val mark = said.pop("mark", A); val ago = said.pop("ago", 60.0) as Number
        val line = this.line(true, ago, "what" to "bookmark", "mark" to mark, *((if ("gone" in said) dictOf() else dictOf("position" to 61.26)) or said).pairs)
        return line.filter { (k, _) -> k !in listOf("kind", "on") }.toMutableMap()
    }

    fun markLine(mark: String, vararg more: Pair<String, Any?>) = markLine("mark" to mark, *more)

    override fun rows(): List<List<Any?>> {
        return database.query("SELECT profile, id, episode, comment FROM u.podcast_marks /* every profile */ ORDER BY profile, id").map { r -> r.values.toList() }
    }

    val huge = json.loads("1" + "0".repeat(400))

    // ── by hand ──

    @Test fun test_made_changed_and_taken_away() {
        assertEqual(make(), Pair(200, dictOf("id" to A, "episode" to number, "position" to 61.3, "color" to "", "comment" to "")))
        assertEqual(make(B, "position" to 5)[0], 200)
        assertEqual(marks().map { m -> m[0] }, listOf(B, A))
        assertEqual(podcasts.get(1).list<Dict>("items").associate { e -> e["id"] to e["bookmarks"] }, mapOf(number to 2, other to 0))
        assertEqual(post(dictOf("id" to A, "color" to "blue"))[1]["color"], "blue")
        assertEqual(post(dictOf("id" to A, "comment" to " one\r\ntwo\u0000\u001b "))[1],
            dictOf("id" to A, "episode" to number, "position" to 61.3, "color" to "blue", "comment" to "one\ntwo"),
        )
        assertEqual(post(dictOf("id" to A, "comment" to "", "color" to ""))[1]["comment"], "")
        assertEqual(post(dictOf("id" to A, "gone" to true)), Pair(200, dictOf("id" to A, "gone" to true)))
        assertEqual(marks().map { m -> m[0] }, listOf(B))
        assertEqual(make(), Pair(200, dictOf("id" to A, "gone" to true)), "for good")
        assertEqual(post(dictOf("id" to A, "color" to "pink"))[1], dictOf("id" to A, "gone" to true))
    }

    @Test fun test_a_number_tells_that_they_changed() {
        val kim = somebodyElse()

        fun turn(who: String = "main"): Long {
            profiles.use(who) {
                return podcastmarks.turn(number - podcasts.NUMBERS)
            }
        }

        assertEqual(Pair(turn(), turn(kim)), Pair(0, 0))
        val seen = mutableListOf(0L)
        for (change in listOf(
            { make() },
            { post(dictOf("id" to A, "color" to "blue")) },
            { post(dictOf("id" to A, "color" to "")) },
            { post(dictOf("id" to A, "comment" to "x")) },
            { said(markLine(B, "position" to 5)) },
            { said(markLine(B, "ago" to 30, "position" to 5, "comment" to "later")) },
            { post(dictOf("id" to A, "gone" to true)) },
        )) {
            time.sleep(0.002)
            change()
            assertNotIn(turn(), seen)
            seen.add(turn())
            assertEqual(turn(), seen.last(), "and stays until the next")
        }
        assertEqual(turn(kim), 0, "nobody else learns of it")
        make("c".repeat(32), "who" to kim)
        assertEqual(turn(), seen.last())
        post(dictOf("id" to B, "gone" to true))
        assertEqual(turn(), 0)
    }

    @Test fun test_taken_away_before_it_is_known() {
        assertEqual(post(dictOf("id" to B, "gone" to true)), Pair(200, dictOf("id" to B, "gone" to true)))
        said(markLine(B))
        assertEqual(marks(), listOf<Any?>(), "told later: it stays away")
    }

    @Test fun test_ids_that_nobody_knows_do_not_fill_the_data() {
        val kim = somebodyElse()
        post(dictOf("id" to A, "gone" to true), kim)
        make()
        patch(podcastmarks, "MOST", 3) {
            for (n in 0 until 6) {
                post(dictOf("id" to "${f(n, "032d")}", "gone" to true))
            }
            said(markLine("9".repeat(32), "gone" to true, "ago" to 0))
        }
        assertEqual(rows().filter { r -> r[0] == "main" && !truthy(r[2]) }.map { r -> (r[1] as String).cut(-1) }.sorted(), listOf("4", "5", "9"))
        assertEqual(Pair(len(marks()), len(rows().filter { r -> r[0] == kim })), Pair(1, 1))
    }

    @Test fun test_a_tab_keeps_two_words_apart() {
        assertEqual(make("comment" to "one\ttwo\nthree")[1]["comment"], "one two\nthree")
    }

    @Test fun test_an_absurd_place_stops_no_batch() {
        assertEqual(said(markLine(B, "position" to huge), markLine()), listOf("refused:line", "taken"))
    }

    @Test fun test_undo_in_an_episode_that_left_its_feed() {
        val kim = somebodyElse()
        make()
        change("UPDATE u.podcast_episodes SET gone = 5 WHERE id = ?", number - podcasts.NUMBERS)
        post(dictOf("id" to A, "gone" to true))
        assertEqual(make(B)[0], 404, "by its number alone: none")
        assertEqual(make(B, "podcast" to 1, "title" to "Another")[0], 404)
        assertEqual(make(B, "podcast" to 1, "title" to TITLE)[0], 200)
        assertEqual(marks().map { m -> m[0] }, listOf(B))
        assertEqual(make(B, "who" to profiles.add("Lee"), "podcast" to 1, "title" to TITLE)[0], 404, "does not follow it")
        assertEqual(make(B, "who" to kim)[0], 404)
    }

    @Test fun test_an_id_stays_where_it_is() {
        make()
        val got = post(dictOf("id" to A, "episode" to other, "position" to 900, "comment" to "here"))[1]
        assertEqual(Triple(got["episode"], got["position"], got["comment"]), Triple(number, 61.3, "here"))
        assertEqual(said(markLine("position" to 900, "ago" to 0, "color" to "green")), listOf("taken"))
        assertEqual(marks().map { m -> m.cut(0, 2) }, listOf(listOf(A, 61.3)))
    }

    @Test fun test_what_is_refused() {
        for (more in listOf(
            dictOf("id" to "short"),
            dictOf("id" to 5),
            dictOf("position" to -1),
            dictOf("position" to "5"),
            dictOf("position" to true),
            dictOf("position" to 1e9),
            dictOf("position" to huge),
            dictOf("color" to "red"),
            dictOf("color" to 5),
        )) {
            assertEqual(make("mark" to more.pop("id", A), *more.pairs)[0], 400, more)
        }
        assertEqual(make("comment" to "x".repeat(201))[0], 400)
        assertEqual(make("comment" to listOf("x"))[0], 400)
        assertEqual(make("comment" to "\ud800x")[0], 200, "half of a character goes")
        assertEqual(post(dictOf("id" to B, "color" to "blue"))[0], 404)
        assertEqual(make(B, "episode" to number + 9)[0], 404)
        assertEqual(make(B, "who" to profiles.add("Kim"))[0], 404, "does not follow it")
    }

    @Test fun test_not_without_end() {
        val now = time.time()
        val rows = (0 until podcastmarks.IN_ONE - 1).map { i -> listOf("main", "${f(i, "032d")}", 1, i, now) }
        database.lock().hold {
            database.conn().executemany("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, ?, ?, ?)", rows)
            database.conn().commit()
        }
        assertEqual(make()[0], 200)
        assertEqual(make(B), Pair(400, dictOf("error" to podcastmarks.FULL)))
        assertEqual(said(markLine(B)), listOf("refused:full"))
        assertEqual(said(markLine(A, "color" to "pink", "ago" to 0)), listOf("taken"), "a change is never too much")
        assertEqual(said(markLine(A, "gone" to true)), listOf("taken"))
        assertEqual(make(B)[0], 200)
    }

    // ── two people ──

    @Test fun test_each_has_their_own() {
        val kim = somebodyElse()
        make("comment" to "mine")
        assertEqual(make("who" to kim, "comment" to "Kim's")[0], 200, "the same id, another person's")
        assertEqual(marks(kim).map { m -> m[3] }, listOf("Kim's"))
        post(dictOf("id" to A, "gone" to true), kim)
        assertEqual(marks().map { m -> m[3] }, listOf("mine"))
        assertNotIn("mine", json.dumps(ask(home, "GET", "/api/podcasts/1", "X_Wax_Profile" to kim).third.decode()))
        assertEqual(post(dictOf("id" to A, "color" to "blue"), kim)[1], dictOf("id" to A, "gone" to true))
    }

    // ── all of them ──

    fun all(start: Any = 0, who: String = "main"): Dict {
        val got = ask(home, "GET", "/api/podcasts/bookmarks?start=$start", "X_Wax_Profile" to who)
        assertEqual(got.first, 200)
        return json.loads(got.third) as Dict
    }

    fun ids(d: Dict): List<Any?> = d.list<Dict>("items").map { m -> m["id"] }

    /** Made at these seconds, the first id first. */
    fun madeAt(vararg times: Pair<String, Any?>, who: String = "main") {
        for ((mark, at) in times) change("UPDATE u.podcast_marks SET changed = ? WHERE profile = ? AND id = ?", at, who, mark)
    }

    @Test fun test_all_of_them_the_last_made_first() {
        assertEqual(all(), dictOf("total" to 0, "items" to listOf<Any?>(), "more" to false))
        make("color" to "blue", "comment" to "one")
        make(B, "episode" to other, "position" to 5)
        madeAt(A to 2000.5, B to 1000)
        val d = all()
        assertEqual(Triple(d["total"], ids(d), d["more"]), Triple(2, listOf<Any?>(A, B), false))
        val first = d.list<Dict>("items")[0]
        assertEqual(first.filterKeys { k -> k != "item" }, dictOf("id" to A, "episode" to number, "position" to 61.3, "color" to "blue", "comment" to "one", "added" to 2000.5))
        like()
        val liked = podcasts.liked().list<Dict>("items")[0]
        assertEqual(all().list<Dict>("items")[0]["item"], liked, "the episode as in the list of the liked ones")
        post(dictOf("id" to B, "comment" to "changed later"))
        assertEqual(ids(all()), listOf<Any?>(A, B), "a later word does not make it new")
        post(dictOf("id" to A, "gone" to true))
        assertEqual(Pair(ids(all()), all()["total"]), Pair(listOf<Any?>(B), 1))
    }

    @Test fun test_one_told_later_stands_where_it_was_made() {
        make()
        assertEqual(said(markLine(B, "ago" to 3600)), listOf("taken"))
        assertEqual(ids(all()), listOf<Any?>(A, B))
    }

    @Test fun test_all_of_them_in_pages() {
        val names = (0 until 7).map { n -> "$n".repeat(32) }
        for (n in names) make(n)
        madeAt(*names.mapIndexed { i, n -> n to (if (i < 5) 1000 else 2000) }.toTypedArray())
        val order = names.cut(5) + names.cut(0, 5)
        patch(podcasts, "PAGE", 3) {
            val pages = listOf(0, 3, 6, 9).map { n -> all(n) }
            assertEqual(pages.flatMap { d -> ids(d) }, order, "the same second: by their ids, so no page has one twice")
            assertEqual(pages.map { d -> Pair(d["total"], d["more"]) }, listOf(Pair(7, true), Pair(7, true), Pair(7, false), Pair(7, false)))
            assertEqual(ids(all("x")), order.cut(0, 3))
        }
    }

    @Test fun test_all_of_them_are_only_ones_own() {
        val kim = somebodyElse()
        make("comment" to "mine")
        make(B, "who" to kim, "comment" to "Kim's")
        assertEqual(Pair(ids(all()), ids(all(who = kim))), Pair(listOf<Any?>(A), listOf<Any?>(B)))
        assertNotIn("Kim", json.dumps(all()))
    }

    @Test fun test_all_of_them_when_an_episode_or_its_podcast_goes() {
        make()
        publishes(item(2))
        assertEqual(all().list<Dict>("items").map { m -> m["item"]["gone"] }, listOf<Any?>(true))
        podcasts.remove(1)
        assertEqual(all()["total"], 0)
        podcasts.restore(1)
        assertEqual(ids(all()), listOf<Any?>(A))
        assertIn("bookmarks_all", hello.answer()["can"])
        podcasts.turnOn(false)
        assertNotIn("bookmarks_all", hello.answer()["can"])
        assertEqual(ask(home, "GET", "/api/podcasts/bookmarks").first, 404)
    }

    /** As many as there can be, in episodes with long notes: a page reads only its own. */
    @Test fun test_all_of_them_with_as_many_as_there_can_be() {
        database.lock().hold {
            val c = database.conn()
            for (e in 1000 until 1100) {
                c.execute("INSERT INTO u.podcast_episodes (id, podcast, key, url, title, notes, links, published, duration, seen, place) VALUES (?, 1, ?, 'u', ?, ?, '', 0, 0, 1, ?)",
                    e, "k$e", "Episode $e", "n".repeat(20_000), e)
            }
            for (n in 0 until podcastmarks.MOST) {
                c.execute("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES ('main', ?, ?, 5, ?)", f(n, "032d"), 1000 + n % 100, n)
            }
            c.commit()
        }
        all()
        val began = time.monotonic()
        val d = all(4000)
        val took = time.monotonic() - began
        assertEqual(Triple(d["total"], len(d.list<Any?>("items")), ids(d)[0]), Triple(podcastmarks.MOST, 50, f(999, "032d")))
        assertLess(took, 1.0)
    }

    @Test fun test_a_profile_with_a_mark_stays() {
        val kim = profiles.add("Kim")
        change("INSERT INTO u.podcast_marks (profile, id, episode, position, changed) VALUES (?, ?, 1, 5, 1)", kim, A)
        assertRaises<profiles.ProfileError> {
            profiles.remove(kim)
        }
        change("UPDATE u.podcast_marks SET episode = 0 WHERE profile = ?", kim)
        profiles.remove(kim)
        assertEqual(rows(), listOf<Any?>())
    }

    // ── it goes and comes back ──

    @Test fun test_by_hand_after_the_clock_was_set_back() {
        post(dictOf("id" to A, "episode" to number, "position" to 5, "color" to "blue", "comment" to "old"))
        val c = database.conn()
        c.execute("UPDATE u.podcast_marks /* every profile */ SET color_at = color_at + 3600, comment_at = comment_at + 3600")
        c.commit()
        assertEqual(post(dictOf("id" to A, "comment" to "new"))[1]["comment"], "new")
        assertEqual(post(dictOf("id" to A, "color" to "pink"))[1], dictOf("id" to A, "episode" to number, "position" to 5.0, "color" to "pink", "comment" to "new"))
    }

    @Test fun test_thirty_days_for_each() {
        val kim = somebodyElse()
        make()
        make("who" to kim)
        make(B, "who" to kim)
        post(dictOf("id" to B, "gone" to true), kim)
        podcasts.remove(1)
        tidy()
        assertEqual(len(rows()), 3)
        assertEqual(said(markLine("color" to "blue")), listOf("refused:episode"))
        change("UPDATE u.podcast_follows SET ended = ended - 31 * 86400 WHERE profile = 'main'")
        tidy()
        assertEqual(rows().map { r -> r.cut(0, 2) }, listOf(listOf(kim, B), listOf(kim, A)))
        change("UPDATE u.podcast_marks SET changed = changed - 366 * 86400 WHERE id = ?", B)
        tidy()
        assertEqual(rows().map { r -> r.cut(0, 2) }, listOf(listOf(kim, A)))
    }

    @Test fun test_taken_away_when_it_is_off_or_not_followed() {
        make()
        make(B)
        podcasts.remove(1)
        assertEqual(post(dictOf("id" to A, "gone" to true))[0], 200)
        podcasts.turnOn(false)
        assertNotIn("bookmarks", hello.answer()["can"])
        assertEqual(make("c".repeat(32))[0], 404)
        assertEqual(said(markLine("c".repeat(32)), markLine(B, "gone" to true)), listOf("refused:off", "taken"))
        assertEqual(rows().map { r -> r.cut(2) }, listOf(Pair(0, ""), Pair(0, "")))
    }

    @Test fun test_an_episode_that_left_its_feed() {
        val kim = somebodyElse()
        make()
        publishes(item(2))
        assertEqual(marks().map { m -> m[0] }, listOf(A))
        profiles.use(kim) { assertRaises<podcasts.NotHere> {
            podcasts.episode(number)
        } }
    }

    // ── told later ──

    @Test fun test_in_any_order_the_later_word_wins() {
        assertEqual(said(markLine("ago" to 20, "color" to "blue"), markLine("ago" to 30, "color" to "green", "comment" to "first"), markLine("ago" to 40)),
            listOf("taken", "taken", "older"),
        )
        assertEqual(marks(), listOf(listOf(A, 61.3, "blue", "first")))
        assertEqual(said(markLine("ago" to 10, "comment" to "x".repeat(300), "color" to "violet")), listOf("taken"))
        assertEqual(marks(), listOf(listOf(A, 61.3, "", "x".repeat(200))))
        val again = markLine("ago" to 5, "comment" to "new")
        assertEqual(said(again, again), listOf("taken", "known"))
    }

    @Test fun test_gone_before_it_came() {
        assertEqual(said(markLine("ago" to 10, "gone" to true), markLine("ago" to 20, "comment" to "late")), listOf("taken", "older"))
        assertEqual(rows(), listOf(listOf("main", A, 0, "")))
        assertEqual(said(markLine("ago" to 1, "gone" to true)), listOf("older"))
    }

    @Test fun test_lines_that_make_no_sense() {
        for (more in listOf(dictOf("mark" to "x"), dictOf("position" to null), dictOf("position" to -1), dictOf("color" to 5), dictOf("comment" to 5), dictOf("gone" to false))) {
            assertEqual(said(dictOf(*markLine().pairs, *more.pairs)), listOf("refused:line"), more)
        }
        assertEqual(said(markLine("title" to "Another", "published" to 5)), listOf("refused:episode"))
        assertEqual(said(markLine(), only = "kim"), listOf("refused:profile"))
        assertEqual(rows(), listOf<Any?>())
    }
}
