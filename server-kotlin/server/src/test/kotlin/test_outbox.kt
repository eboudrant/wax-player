/** POST /api/outbox: likes, tags and listens told late count once, whatever is sent twice, lost, moved or restored meanwhile. */
package test_outbox

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import test_late_data.Home
import test_late_data.key
import testing.*

open class Outbox : Home() {
    var n: Int = 0
    override fun setUp() {
        super.setUp()
        now = 1_800_000_000.0
        n = 0
    }

    fun lineId(): String {
        n += 1
        return "line-${f(n, "020d")}"
    }

    fun like(k: Any? = null, on: Any? = true, at: Any? = null, who: String = "main", kind: String = "album"): Dict {
        return dictOf("id" to lineId(), "what" to "like", "at" to (at ?: now), "profile" to who, "kind" to kind, "key" to (k ?: key(1)), "on" to on)
    }

    fun tag(tag: Any?, on: Any? = true, at: Any? = null, who: String = "main", album: Any? = null): Dict {
        return dictOf("id" to lineId(), "what" to "tag", "at" to (at ?: now), "profile" to who, "album" to (album ?: key(1)), "tag" to tag, "on" to on)
    }

    fun heard(path: String = "F1/01.flac", ago: Number = 3600.0, heard: Number = 200.0, who: String = "main", more: Dict = dictOf()): Dict {
        val at = now - ago.toDouble()
        val line = dictOf("id" to lineId(), "what" to "listen", "at" to at, "profile" to who, "track" to path, "album" to key(path[1]), "from" to 0, "ended" to at + heard.toDouble())
        return dictOf(*line.pairs, "position" to heard.toDouble(), "heard" to heard.toDouble(), "outcome" to "finished", "device" to "A client", *more.pairs)
    }

    fun send(vararg lines: Any?, before: Any? = null, now: Any? = null): Dict {
        return outbox.take(dictOf("server" to database.serverId(), "now" to (now ?: this.now), "before" to before, "lines" to lines.toMutableList()))
    }

    fun said(vararg lines: Any?): List<String> {
        return items(send(*lines)["lines"]).map { a -> a as Map<*, *>; (a["is"] as String) + (if ("why" in a) ":" + a["why"] else "") }
    }

    fun rows(sql: String): List<List<Any?>> {
        return database.query(sql).map { r -> r.values.toList() }
    }

    fun likes(): Set<List<Any?>> {
        return rows("SELECT profile, kind, key FROM u.likes /* every profile */").toSet()
    }

    fun tags(k: Any? = null): Set<Any?> {
        return rows("SELECT tag, album_key FROM u.album_tags").filter { r -> r[1] == (k ?: key(1)) }.map { r -> r[0] }.toSet()
    }

    fun everything(): Map<String, List<String>> {
        return listOf("likes", "album_tags", "plays", "listens", "last_changes").associate { t -> t to rows("SELECT * FROM u.$t /* every profile */").map { repr(it) }.sorted() }
    }

    fun idsKept(): Any? {
        return rows("SELECT COUNT(*) FROM u.outbox_seen")[0][0]
    }
}


class OnceTest : Outbox() {
    @Test fun test_the_same_request_twice_counts_once() {
        val lines = mutableListOf(heard(), like(), tag("Evening"), like("F1/02.flac", kind = "track"))
        assertEqual(said(*lines.toTypedArray()), listOf("taken") * 4)
        val once = everything()
        assertEqual(said(*lines.toTypedArray()), listOf("known") * 4)  // the answer was lost
        assertEqual(everything(), once)
        assertEqual(Pair(len(once["listens"]), len(once["plays"])), Pair(1, 1))
    }

    @Test fun test_a_line_twice_in_one_request_counts_once() {
        val line = heard()
        assertEqual(said(line, line), listOf("taken", "known"))
        assertEqual(len(everything()["plays"]), 1)
    }

    @Test fun test_a_failure_in_the_middle_leaves_nothing_and_all_can_be_sent_again() {
        val lines = mutableListOf(heard(), like(), tag("Evening"))
        patch(userdata, "tagAt", sideEffect = sqlite3.OperationalError("disk full")) { assertRaises<sqlite3.OperationalError> {
            send(*lines.toTypedArray())
        } }
        assertFalse(database.conn().inTransaction)
        assertEqual(Triple(likes(), everything()["listens"], idsKept()), Triple(mutableSetOf<Any?>(), listOf<Any?>(), 0))
        assertEqual(said(*lines.toTypedArray()), listOf("taken") * 3)
    }

    @Test fun test_two_requests_at_once_count_once() {
        val lines: Array<Any?> = (0 until 40).map { n -> heard(ago = 10_000 + 300 * n) as Any? }.toTypedArray()
        val answers: MutableList<List<String>> = sharedList()
        val threads = (0 until 4).map { _ -> threading.Thread(target = { answers.add(said(*lines)) }) }
        for (t in threads) {
            t.start()
        }
        for (t in threads) {
            t.join()
        }
        assertEqual(answers.sortedBy { it.toString() }, listOf(listOf("known") * 40) * 3 + listOf(listOf("taken") * 40))
        assertEqual(len(everything()["listens"]), 40)
    }

    @Test fun test_a_backup_put_back_asks_for_everything_again() {
        val first = mutableListOf(heard(ago = 9000), like()); val second = mutableListOf(heard("F2/01.flac"), like(on = false))
        now += 10.0
        second[1]["at"] = now
        send(*first.toTypedArray())
        database.conn().execute("PRAGMA wal_checkpoint(TRUNCATE)")
        shutil.copy(root / "user.db", root / "backup.db")
        send(*second.toTypedArray(), before = first.last()["id"])
        val whole = everything()
        assertFalse(send(before = second.last()["id"])["again"])
        database.conn().close()
        database._conn = null
        for (end in listOf("-wal", "-shm")) {
            (root / "user.db$end").unlink(missingOk = true)
        }
        shutil.copy(root / "backup.db", root / "user.db")
        open()
        assertTrue(send(before = second.last()["id"])["again"])
        assertEqual(said(*first.toTypedArray(), *second.toTypedArray()), listOf("known", "known", "taken", "taken"))
        assertEqual(everything(), whole)
    }

    @Test fun test_the_first_request_has_no_line_before_it() {
        assertFalse(send()["again"])
    }

    @Test fun test_an_older_line_is_remembered_and_a_refused_one_is_not() {
        send(like(on = false))
        val older = like(at = now - 50); val refused = like(who = "gone")
        assertEqual(said(older, refused), listOf("older", "refused:profile"))
        assertEqual(said(older, refused), listOf("known", "refused:profile"))
        assertFalse(send(before = older["id"])["again"])
    }
}


class LikesAndTagsTest : Outbox() {
    @Test fun test_the_last_word_wins_in_whatever_order_it_comes() {
        for (order in listOf(1, -1)) {
            for (last in listOf(true, false)) {
                val k = key(1 + (if (last) 1 else 0) + (if (order == 1) 1 else 0))
                val c = database.conn()
                c.execute("DELETE FROM u.likes")
                c.execute("DELETE FROM u.last_changes")
                c.commit()
                val said = listOf(like(k, on = !last, at = now - 100), like(k, on = last, at = now - 50))
                val lines = if (order == 1) said else said.reversed()
                for (line in lines) {
                    send(line)
                }
                assertEqual(likes(), if (last) mutableSetOf(listOf("main", "album", k)) else mutableSetOf<Any?>(), Pair(order, last))
            }
        }
    }

    @Test fun test_what_was_done_at_home_since_stays() {
        val early = now - 100
        userdata.setLike("album", 1, true)
        userdata.setLike("album", 1, false)
        userdata.setAlbumTags(1, listOf("Evening", "Rain"))
        now += 10.0
        userdata.setAlbumTags(1, listOf("Rain"))
        val lines = mutableListOf(like(at = early), tag("evening", at = early), tag("RAIN", on = false, at = early))
        assertEqual(said(*lines.toTypedArray()), listOf("older") * 3)
        assertEqual(Pair(likes(), tags()), Pair(mutableSetOf<Any?>(), mutableSetOf("Rain")))
    }

    @Test fun test_a_like_from_before_the_dates_were_kept_is_dated_by_itself() {
        val c = database.conn()
        c.execute("INSERT INTO u.likes (profile, kind, key, created) VALUES ('main', 'album', ?, ?)", key(1), now)
        c.execute("INSERT INTO u.album_tags (album_key, tag, created) VALUES (?, 'Rain', ?)", key(1), now)
        c.commit()
        val early = now - 10
        assertEqual(said(like(on = false, at = early), tag("rain", on = false, at = early)), listOf("older", "older"))
        now += 10.0
        assertEqual(said(like(on = false), tag("rain", on = false)), listOf("taken", "taken"))
        assertEqual(Pair(likes(), tags()), Pair(mutableSetOf<Any?>(), mutableSetOf<Any?>()))
    }

    @Test fun test_a_tag_is_one_whatever_its_capitals_and_says_who_added_it() {
        val sam = profiles.add("Sam")
        assertEqual(said(tag(" Late   night ", who = sam)), listOf("taken"))
        now += 1.0
        assertEqual(said(tag("LATE NIGHT")), listOf("taken"))
        assertEqual(rows("SELECT tag, added_by FROM u.album_tags"), listOf(listOf("Late night", sam)))
    }

    @Test fun test_a_tag_taken_away_late_is_not_put_back_by_an_older_line() {
        userdata.setAlbumTags(1, listOf("Rain"))
        val early = now + 10; val late = now + 20
        now += 30.0
        assertEqual(said(tag("rain", on = false, at = late), tag("Rain", at = early)), listOf("taken", "older"))
        assertEqual(tags(), mutableSetOf<Any?>())
    }

    @Test fun test_at_the_very_same_time_what_is_there_stays() {
        userdata.setLike("album", 1, true)
        userdata.setAlbumTags(1, listOf("Rain"))
        assertEqual(said(like(on = false), tag("Rain", on = false)), listOf("older", "older"))
    }

    @Test fun test_an_older_line_for_a_full_album_is_not_asked_for_again() {
        userdata.setAlbumTags(1, listOf("Rain"))
        now += 1.0
        userdata.setAlbumTags(1, (0 until userdata.MAX_TAGS_PER_ALBUM).map { n -> "Tag $n" })
        assertEqual(said(tag("Rain", at = now - 0.5)), listOf("older"))
    }

    @Test fun test_an_album_full_of_tags_takes_no_more() {
        userdata.setAlbumTags(1, (0 until userdata.MAX_TAGS_PER_ALBUM).map { n -> "Tag $n" })
        now += 1.0
        val oneMore = tag("One more")
        assertEqual(said(oneMore, tag("tag 3")), listOf("refused:full", "taken"))
        now += 1.0
        assertEqual(said(tag("Tag 3", on = false), oneMore), listOf("taken", "taken"))  // room now
        assertEqual(len(tags()), userdata.MAX_TAGS_PER_ALBUM)
    }

    @Test fun test_open_pages_hear_of_a_like_once_it_is_written() {
        lateinit var say: Mock
        patch(userdata, "_say") { mocked ->
            say = mocked
            send(like(), like("F1/02.flac", kind = "track"), like("gone.flac", kind = "track"), like(at = now - 9))
        }
        assertEqual(say.callArgsList.map { c -> c.args }, listOf(listOf("main", "album", 1, true), listOf("main", "track", 12, true)))
    }

    @Test fun test_each_person_has_their_own() {
        val sam = profiles.add("Sam")
        send(like(who = sam), heard(who = sam))
        assertEqual(likes(), mutableSetOf(listOf(sam, "album", key(1))))
        assertEqual(rows("SELECT profile FROM u.plays /* every profile */ UNION ALL SELECT profile FROM u.listens"), listOf(listOf(sam), listOf(sam)))
    }
}


class ListensTest : Outbox() {
    @Test fun test_a_listen_is_as_the_server_would_have_written_it() {
        send(heard(ago = 3600, more = dictOf("title" to "Not this", "device" to "  A   client ")))
        val (r) = database.query("SELECT * FROM u.listens /* every profile */")
        assertEqual(listOf(r["title"], r["album"], r["album_key"], r["duration"], r["renderer"]), listOf("Song 11", "Album 1", key(1), 200, "A client"))
        assertEqual(listOf(r["began"], r["started_at"], r["ended_at"], r["counted"]), listOf(now - 3600, now - 3600, now - 3400, 1))
        val (p) = database.query("SELECT * FROM u.plays /* every profile */")
        assertEqual(Pair(p["listen_id"], p["played_at"]), Pair(r["id"], now - 3500))  // at half of it, as at home
    }

    @Test fun test_a_resumed_listen_keeps_its_place() {
        send(heard(ago = 3600, heard = 50.0, more = dictOf("from" to 100, "position" to 150, "outcome" to "stopped")))
        val (r) = database.query("SELECT * FROM u.listens /* every profile */")
        assertEqual(listOf(float(r["began"]) - float(r["started_at"]), r["position"], r["listened"], r["counted"]), listOf(100, 150, 50, 0))
    }

    @Test fun test_the_server_says_what_a_play_is() {
        send(heard(heard = 20.0, more = dictOf("outcome" to "stopped")), heard(heard = 3.0, more = dictOf("outcome" to "skipped")), heard(heard = 4.0, more = dictOf("outcome" to "stopped")))
        assertEqual(len(everything()["plays"]), 0)
        assertEqual(rows("SELECT outcome FROM u.listens /* every profile */").map { r -> r[0] }, listOf("stopped", "stopped"))
        assertEqual(idsKept(), 3)  // the one passed through is known too
    }

    @Test fun test_one_that_stops_at_the_end_is_finished() {
        send(heard(heard = 198.0, more = dictOf("outcome" to "stopped")))
        assertEqual(rows("SELECT outcome FROM u.listens /* every profile */"), listOf(listOf("finished")))
    }

    @Test fun test_numbers_that_make_no_sense() {
        send(this.heard("F9/01.flac", heard = 1e9, more = dictOf("duration" to -5000, "from" to 1e11)))
        val (heard, duration, started) = rows("SELECT listened, duration, started_at FROM u.listens /* every profile */").single()
        assertEqual(Pair(heard, duration), Pair(outbox.LONGEST, 0))
        assertGreater(started, now - 3 * outbox.LONGEST)
    }

    @Test fun test_a_late_listen_takes_its_place_in_the_history() {
        now += 1000.0
        val a = listen(21)
        now += 5000.0
        val b = listen(22)
        send(heard(ago = 2000))
        val ids = this.ids()
        assertEqual(Triple(ids[0], ids[2], len(ids)), Triple(b, a, 3))
    }

    @Test fun test_a_track_that_is_gone_keeps_the_words_of_the_line() {
        send(heard("F9/01.flac", more = dictOf("title" to "Gone", "artist" to "Somebody", "album_title" to "Away", "duration" to 180)))
        assertEqual(rows("SELECT track_path, title, artist, album, duration, album_key, counted FROM u.listens /* every profile */"),
                         listOf(listOf("F9/01.flac", "Gone", "Somebody", "Away", 180, key(9), 1)))
    }

    @Test fun test_the_size_limit_holds() {
        patch(history, "prune") { prune ->
            send(like())
            prune.assertNotCalled()
            send(heard())
            prune.assertCalledOnce()
        }
    }
}


class PeopleTest : Outbox() {
    @Test fun test_what_a_person_who_is_gone_did_is_nobody_elses() {
        val sam = profiles.add("Sam")
        profiles.remove(sam)
        assertEqual(said(heard(who = sam), like(who = sam), tag("Rain", who = sam), like()), listOf("refused:profile") * 3 + listOf("taken"))
        assertEqual(Triple(likes(), tags(), everything()["listens"]), Triple(mutableSetOf(listOf("main", "album", key(1))), mutableSetOf<Any?>(), listOf<Any?>()))
    }
}


class ClockTest : Outbox() {
    fun began(): List<Any?> {
        return rows("SELECT began FROM u.listens /* every profile */").map { r -> r[0] }
    }

    @Test fun test_a_clock_ahead_or_behind_is_corrected() {
        for (off in listOf(7200.0, -7200.0)) {
            val line = heard(ago = 600)
            val real = line["at"]
            line["at"] = float(line["at"]) + off
            line["ended"] = float(line["ended"]) + off
            send(line, now = now + off)
            assertAlmostEqual(float(began().last()), float(real))
        }
    }

    @Test fun test_a_small_difference_is_the_time_the_request_took() {
        val line = heard(ago = 600)
        send(line, now = now - 3)
        assertEqual(began(), listOf(line["at"]))
    }

    @Test fun test_nothing_is_later_than_now() {
        val ahead = like(at = now + 9000)
        val listen = heard(ago = -9000)
        assertEqual(said(ahead, listen), listOf("taken", "taken"))
        assertAlmostEqual(float(changes()[listOf("album", "main", key(1), "")]), now, 2)
        val (ended, began) = rows("SELECT ended_at, began FROM u.listens /* every profile */").single().map { float(it) }
        assertLessEqual(ended, now)
        assertAlmostEqual(ended, now, 2)
        assertAlmostEqual(ended - began, 200)
        now += 1.0
        assertEqual(said(like(on = false)), listOf("taken"))  // and does not win for ever
    }

    @Test fun test_a_clock_never_set_gives_the_time_it_arrives() {
        send(heard(ago = now - 50), like(at = 60))
        assertAlmostEqual(float(began()[0]), now - 200, 2)
        assertAlmostEqual(float(changes()[listOf("album", "main", key(1), "")]), now, 2)
    }

    @Test fun test_lines_whose_times_cannot_be_right_keep_their_order() {
        for ((one, two) in listOf<Pair<Any, Any>>(Pair(60, 90), Pair(90, 60), Pair("+", 100), Pair(100, "+"), Pair(60, "-"))) {
            now += 1000.0
            val (first, second) = listOf(one, two).map { t -> mapOf<Any, Any>("+" to now + 50, "-" to now - 500, 100 to now + 100)[t] ?: t }
            val lines = mutableListOf(like(at = first), tag("Rain", at = first), like(on = false, at = second), tag("Rain", on = false, at = second))
            assertEqual(said(*lines.toTypedArray()), listOf("taken") * 4, Pair(first, second))
            assertEqual(Pair(likes(), tags()), Pair(mutableSetOf<Any?>(), mutableSetOf<Any?>()))
        }
    }

    @Test fun test_two_words_in_the_same_second() {
        assertEqual(said(like(), like(on = false)), listOf("taken", "taken"))
        assertEqual(likes(), mutableSetOf<Any?>())
    }

    @Test fun test_a_clock_set_right_during_a_track() {
        for (at in listOf(50, now - 40 * 86400, now - 100)) {  // never set; far behind; and ahead, set back
            send(heard(heard = 200.0, more = dictOf("at" to at, "ended" to now - 100)))
            assertEqual(began().last(), now - 300, at)
        }
    }

    @Test fun test_a_pause_makes_a_listen_longer_than_what_was_heard() {
        send(heard(ago = 2000, more = dictOf("ended" to now - 800)))
        assertEqual(began(), listOf(now - 2000))
    }
}


class NamesTest : Outbox() {
    /** The album's folder has another name, as a scan that finds it does it. */
    fun move(a: Int, folder: String): String {
        val c = database.conn(); val old = rows("SELECT path FROM tracks WHERE album_id = $a ORDER BY path").map { r -> r[0] }
        val new = old.map { p -> "$folder/${(p as String).rpartition("/").third}" }
        val was = rows("SELECT key FROM albums WHERE id = $a")[0][0]
        val now = "$folder\u001f${(was as String).partition("\u001f").third}"
        database.lock().hold {
            for ((o, n) in old.zip(new)) {
                c.execute("UPDATE tracks SET path = ?, folder = ?, home_key = ? WHERE path = ?", n, folder, now, o)
            }
            c.execute("UPDATE albums SET key = ?, folder = ? WHERE id = ?", now, folder, a)
            userdata.moveTracks(c, old.map { it as String }.zip(new).toMap())
            userdata.moveAlbumKeys(c, mapOf(was as String to setOf(now)), new.associateWith { now })
            c.commit()
        }
        return now
    }

    @Test fun test_lines_from_before_a_move_find_the_new_name() {
        val lines = mutableListOf(heard(), like(), like("F1/02.flac", kind = "track"), tag("Rain"))
        this.now += 10.0
        val now = move(1, "G")
        val got = send(*lines.toTypedArray())["lines"]
        assertEqual(items(got).map { a -> a["is"] }, listOf("taken") * 4)
        assertEqual(items(got).map { a -> a["now_at"] }, listOf("G/01.flac", now, "G/02.flac", now))
        assertEqual(likes(), mutableSetOf(listOf("main", "album", now), listOf("main", "track", "G/02.flac")))
        assertEqual(tags(now), mutableSetOf("Rain"))
        assertEqual(rows("SELECT track_path, album_key, title FROM u.listens /* every profile */"), listOf(listOf("G/01.flac", now, "Song 11")))
    }

    @Test fun test_a_line_written_after_the_move_with_the_old_name_finds_it_too() {
        val now = move(1, "G")
        this.now += 10.0
        assertEqual(send(like())["lines"][0]["now_at"], now)
    }

    @Test fun test_an_order_from_before_the_move_still_counts() {
        val early = now - 100
        userdata.setLike("album", 1, true)
        userdata.setLike("album", 1, false)
        now += 10.0
        move(1, "G")
        assertEqual(said(like(at = early)), listOf("older"))
    }

    @Test fun test_there_and_back() {
        move(1, "G")
        now += 10.0
        val atG = like("G\u001falbum 1")
        now += 10.0
        move(1, "F1")
        assertEqual(send(atG)["lines"][0]["now_at"], key(1))
        now += 1.0
        assertNotIn("now_at", send(like(on = false))["lines"][0])
    }

    @Test fun test_another_album_took_the_old_name() {
        val line = like(key(1))
        now += 10.0
        val moved = move(1, "G")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (9, ?, 'Album 1', 'Another', 'F1')", key(1))
        c.commit()
        now += 10.0
        send(line)
        assertEqual(likes(), mutableSetOf(listOf("main", "album", moved)))
        assertNotIn("now_at", send(like(key(1)))["lines"][0])  // made since: of the one that has the name now
    }

    @Test fun test_back_where_it_was_after_another_had_the_name() {
        val line = like("F1/01.flac", kind = "track")
        for ((a, folder) in listOf(Pair(1, "G"), Pair(2, "F1"), Pair(2, "H"), Pair(1, "F1"))) {
            now += 10.0
            move(a, folder)
        }
        assertNotIn("now_at", send(line)["lines"][0])
        assertEqual(likes(), mutableSetOf(listOf("main", "track", "F1/01.flac")))
    }

    /** Found by a review: the like of a track went to the one that has its old path now. */
    @Test fun test_another_tracks_folder_took_the_old_name() {
        val line = like("F1/01.flac", kind = "track"); val listen = heard()
        now += 10.0
        move(1, "G")
        now += 10.0
        move(2, "F1")
        now += 10.0
        val since = like("F1/01.flac", kind = "track")
        assertEqual(items(send(line, listen, since)["lines"]).map { a -> (a as Map<*, *>)["now_at"] }, listOf("G/01.flac", "G/01.flac", null))
        assertEqual(likes(), mutableSetOf(listOf("main", "track", "G/01.flac"), listOf("main", "track", "F1/01.flac")))
        now += 10.0
        move(2, "H")
        val late = like("F1/02.flac", kind = "track", at = line["at"]); val later = like("F1/02.flac", kind = "track", at = since["at"])
        assertEqual(items(send(late, later)["lines"]).map { a -> a["now_at"] }, listOf("G/02.flac", "H/02.flac"))
    }

    fun box(): Pair<Long, String> {
        now += 10.0
        val setId = albumsets.save(dictOf("title" to "The box", "artist" to "Artist", "discs" to mutableListOf(dictOf("id" to 1), dictOf("id" to 2))))
        now += 10.0
        return Pair(long(setId), userdata.albumKey(long(setId)))
    }

    fun apart(setKey: String): Map<String, Any?> {
        now += 10.0
        albumsets.ungroup(albumsets.setIdOf(setKey)!!)
        return listOf(key(1), key(2)).associate { k -> k to Pair(listOf("main", "album", k) in likes(), tags(k)) }
    }

    /** As if it had been known then: on the set, and only on that disc once the set is taken apart. */
    @Test fun test_said_before_the_set_was_made() {
        val lines = mutableListOf(like(), tag("Rain"))
        val (setId, setKey) = box()
        assertEqual(items(send(*lines.toTypedArray())["lines"]).map { a -> Pair(a["is"], a["now_at"]) }, listOf(Pair("taken", setKey)) * 2)
        val shown = database.getAlbum(setId)
        assertEqual(Pair(shown["liked"], shown["tags"]), Pair(true, listOf("Rain")))
        assertEqual(apart(setKey), dictOf(key(1) to Pair(true, mutableSetOf("Rain")), key(2) to Pair(false, mutableSetOf<Any?>())))
    }

    @Test fun test_taken_away_before_the_set_was_made() {
        for (other in listOf(false, true)) {  // the other disc has them too: then the set keeps them
            setUp()
            userdata.setLike("album", 1, true)
            userdata.setAlbumTags(1, listOf("Rain"))
            if (other) {
                userdata.setLike("album", 2, true)
                userdata.setAlbumTags(2, listOf("rain"))
                database.lock().hold {  // as an older version wrote it, which did not look at the other albums
                    database.conn().execute("UPDATE u.album_tags SET tag = 'rain' WHERE album_key = ?", key(2))
                    database.conn().commit()
                }
            }
            now += 5.0
            val lines = mutableListOf(like(on = false), tag("RAIN", on = false))
            val (setId, setKey) = box()
            assertEqual(said(*lines.toTypedArray()), listOf("taken") * 2)
            val shown = database.getAlbum(setId)
            assertEqual(Pair(shown["liked"], len(shown["tags"])), Pair(other, if (other) 1 else 0))
            assertEqual(apart(setKey), dictOf(key(1) to Pair(false, mutableSetOf<Any?>()), key(2) to Pair(other, if (other) mutableSetOf("rain") else mutableSetOf<Any?>())))
        }
    }

    @Test fun test_what_was_done_to_the_set_since_stays() {
        val lines = mutableListOf(like(), tag("Rain"))
        val (setId, _) = box()
        userdata.setLike("album", setId, true)
        userdata.setLike("album", setId, false)
        userdata.setAlbumTags(setId, listOf("Rain"))
        userdata.setAlbumTags(setId, listOf<Any?>())
        assertEqual(said(*lines.toTypedArray()), listOf("taken") * 2)
        val shown = database.getAlbum(setId)
        assertEqual(Pair(shown["liked"], shown["tags"]), Pair(false, listOf<Any?>()))
    }

    @Test fun test_said_of_a_set_that_was_taken_apart_since() {
        val (_, setKey) = box()
        val lines = mutableListOf(like(setKey), tag("Rain", album = setKey))
        apart(setKey)
        assertEqual(said(*lines.toTypedArray()), listOf("taken") * 2)
        assertEqual(likes() - mutableSetOf(listOf("main", "album", setKey)), mutableSetOf(listOf("main", "album", key(1)), listOf("main", "album", key(2))))
        assertEqual(Pair(tags(key(1)), tags(key(2))), Pair(mutableSetOf("Rain"), mutableSetOf("Rain")))
    }

    /** Taken off the set, told after the set was taken apart; and liked again on the set, when it was a disc's like. */
    @Test fun test_what_was_a_discs_own_stays_with_it() {
        userdata.setLike("album", 2, true)
        userdata.setAlbumTags(2, listOf("Rain"))
        now += 5.0
        val (_, setKey) = box()
        val lines = mutableListOf(tag("rain", on = false, album = setKey), like(setKey, on = false))
        assertEqual(apart(setKey), dictOf(key(1) to Pair(false, mutableSetOf<Any?>()), key(2) to Pair(true, mutableSetOf("Rain"))))
        assertEqual(said(*lines.toTypedArray()), listOf("taken") * 2)
        now += 5.0
        assertEqual(
            listOf(key(1), key(2)).associate { k -> k to Pair(listOf("main", "album", k) in likes(), tags(k)) }, dictOf(key(1) to Pair(false, mutableSetOf<Any?>()), key(2) to Pair(true, mutableSetOf("Rain"))),
        )
    }

    @Test fun test_a_set_that_was_no_longer_liked_when_it_was_taken_apart() {
        val (setId, setKey) = box()
        userdata.setLike("album", setId, true)
        userdata.setAlbumTags(setId, listOf("Rain"))
        now += 5.0
        val lines = mutableListOf(like(setKey, on = false), tag("Rain", on = false, album = setKey))
        assertEqual(apart(setKey), dictOf(key(1) to Pair(true, mutableSetOf("Rain")), key(2) to Pair(true, mutableSetOf("Rain"))))
        now += 5.0
        userdata.setLike("album", 2, true)
        userdata.setLike("album", 2, false)
        userdata.setLike("album", 2, true)  // and since then for itself
        assertEqual(said(*lines.toTypedArray()), listOf("taken") * 2)
        assertEqual(likes() - mutableSetOf(listOf("main", "album", setKey)), mutableSetOf(listOf("main", "album", key(2))))
        assertEqual(Pair(tags(key(1)), tags(key(2))), Pair(mutableSetOf<Any?>(), mutableSetOf<Any?>()))
    }

    @Test fun test_a_mind_changed_twice_about_a_set_taken_apart_since() {
        for ((first, then, left) in listOf(Triple(true, false, Pair(false, mutableSetOf<Any?>())), Triple(false, true, Pair(true, mutableSetOf<Any?>("Rain"))))) {
            subTest("then" to then) {
                val (setId, setKey) = box()
                userdata.setLike("album", setId, first == false)
                userdata.setAlbumTags(setId, if (first) listOf<Any?>() else listOf("Rain"))
                val lines = mutableListOf<Any?>()
                for (on in listOf(first, then)) {
                    now += 5.0
                    lines.addAll(listOf(like(setKey, on = on), tag("Rain", on = on, album = setKey)))
                }
                now += 5.0
                apart(setKey)
                assertEqual(said(*lines.toTypedArray()), listOf("taken") * 4)
                for (k in listOf(key(1), key(2))) {
                    assertEqual(Pair(listOf("main", "album", k) in likes(), tags(k)), left)
                    userdata.setLike("album", long(if (k == key(1)) 1 else 2), false)
                    userdata.setAlbumTags(long(if (k == key(1)) 1 else 2), listOf<Any?>())
                }
                now += 5.0
            }
        }
    }

    @Test fun test_a_disc_of_a_set_is_shown_as_the_set() {
        val before = now - 50
        val (setId, setKey) = box()
        val answers = items(send(like(), tag("Rain", at = now), heard(ago = now - before))["lines"])
        assertEqual(answers.map { a -> Pair(a["is"], (a as Map<*, *>)["now_at"]) }, listOf(Pair("taken", setKey), Pair("taken", setKey), Pair("taken", null)))
        val shown = database.getAlbum(setId)
        assertEqual(Pair(shown["liked"], shown["tags"]), Pair(true, listOf("Rain")))
        assertEqual(rows("SELECT album_key FROM u.listens /* every profile */"), listOf(listOf(key(1))), "a listen stays the disc's")
    }

    @Test fun test_the_librarys_names_are_read_once_for_a_request() {
        lateinit var same: Mock
        patch(spelling, "same", wraps = original(spelling, "same")) { mocked ->
            same = mocked
            send(*(0 until 100).map { n -> like("Away/$n.flac", kind = "track") }.toTypedArray())
        }
        assertLess(same.callCount, 250)
    }

    @Test fun test_a_split_album_gives_its_like_to_each_part() {
        val line = like()
        now += 10.0
        val c = database.conn(); val parts = mutableSetOf("F1\u001fa", "F1\u001fb")
        c.execute("DELETE FROM albums WHERE id = 1")
        for ((n, k) in parts.sorted().withIndex()) {
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, 'Part', 'Artist', 'F1')", 50 + n, k)
        }
        userdata.moveAlbumKeys(c, mapOf(key(1) to parts))
        c.commit()
        val answer = send(line, tag("Rain", at = line["at"]))["lines"][0]
        assertEqual(Pair(answer["is"], "now_at" in answer), Pair("taken", false))
        assertEqual(likes().map { it[2] }.toSet(), parts)
        assertEqual(parts.map { k -> tags(k) }, listOf(mutableSetOf("Rain"), mutableSetOf("Rain")))
    }

    @Test fun test_accents_written_another_way_are_the_same_name() {
        val c = database.conn()
        c.execute("UPDATE tracks SET path = 'E\u0301te\u0301/01.flac' WHERE id = 11")
        c.commit()
        assertEqual(send(like("Été/01.flac", kind = "track"))["lines"][0]["now_at"], "E\u0301te\u0301/01.flac")
    }

    @Test fun test_an_album_that_is_away_keeps_what_was_said_of_it() {
        assertEqual(said(like("Away\u001faway")), listOf("taken"))
        assertEqual(likes(), mutableSetOf(listOf("main", "album", "Away\u001faway")))
    }
}


class WrongLinesTest : Outbox() {
    @Test fun test_one_bad_line_does_not_hold_up_the_others() {
        val bad = mutableListOf(
            null, 7, dictOf(), dictOf("id" to "short", "what" to "like"), dictOf(*like().pairs, "id" to "a".repeat(65)), dictOf(*like().pairs, "on" to 1), dictOf(*like().pairs, "kind" to "artist"),
            dictOf(*like().pairs, "at" to "now"), dictOf(*like().pairs, "at" to float("nan")), dictOf(*like().pairs, "at" to true), dictOf(*like().pairs, "key" to ""),
            dictOf(*like().pairs, "key" to "a\u0000b"), dictOf(*like().pairs, "key" to "\ud800"), dictOf(*like().pairs, "key" to "x".repeat(5000)), dictOf(*like().pairs, "key" to mutableListOf("x")),
            dictOf(*like().pairs, "profile" to null), tag("  "), tag("\ud800"), dictOf(*tag("x").pairs, "tag" to 7), heard(more = dictOf("outcome" to "lost")), heard(heard = -1.0), dictOf(*heard().pairs, "position" to float("inf")), dictOf(*heard().pairs, "what" to null), dictOf(*heard().pairs, "at" to pow(10, 400)),
        )
        assertEqual(said(*bad.toTypedArray(), like()), listOf("refused:line") * len(bad) + listOf("taken"))
        assertEqual(Triple(idsKept(), likes(), everything()["listens"]), Triple(1, mutableSetOf(listOf("main", "album", key(1))), listOf<Any?>()))
    }

    @Test fun test_a_kind_of_line_from_a_newer_client_is_told_so() {
        assertEqual(said(dictOf(*like().pairs, "what" to "star")), listOf("refused:unknown"))
    }

    @Test fun test_odd_texts_do_no_harm() {
        val line = heard("F9/01.flac", more = dictOf("title" to "\ud800", "artist" to 7, "album_title" to "x".repeat(9000), "duration" to "long", "device" to null))
        assertEqual(said(line), listOf("taken"))
        assertEqual(rows("SELECT title, artist, length(album), duration FROM u.listens /* every profile */"), listOf(listOf("01.flac", "", 500, 0)))
    }
}


open class RouteTest : Outbox() {
    lateinit var address: Pair<String, Int>
    override fun setUp() {
        super.setUp()
        val httpd = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::Handler)
        threading.Thread(target = { httpd.serveForever() }, daemon = true).start()
        addCleanup { httpd.serverClose() }
        addCleanup { httpd.shutdown() }
        address = httpd.serverAddress
    }

    fun post(body: Any?): List<Any?> {
        val c = http.client.HTTPConnection(address.first, address.second, timeout = 10)
        c.request("POST", "/api/outbox", if (body is String) body else json.dumps(body), dictOf("Content-Type" to "application/json"))
        val r = c.getresponse()
        val out = listOf(r.status, json.loads(r.read()))
        c.close()
        return out
    }

    /** The request of these lines; a pair among them replaces a word of it. */
    fun body(vararg args: Any?): Dict {
        val lines = args.filter { it !is Pair<*, *> }
        val more = args.filterIsInstance<Pair<*, *>>().map { (k, v) -> k as String to v }.toTypedArray()
        return dictOf("server" to database.serverId(), "now" to now, "before" to null, "lines" to lines.toMutableList(), *more)
    }

    @Test fun test_it_answers_each_line() {
        val line = like()
        assertEqual(post(body(line)), listOf(200, dictOf("now" to now, "again" to false, "lines" to mutableListOf(dictOf("id" to line["id"], "is" to "taken")))))
    }

    @Test fun test_a_line_whose_id_cannot_be_written_does_not_hold_up_the_others() {
        val (status, answer) = post(body(dictOf(*like().pairs, "id" to "\ud800"), like()))
        assertEqual(Pair(status, items(answer["lines"]).map { a -> a["is"] }), Pair(200, listOf("refused", "taken")))
    }

    @Test fun test_what_is_refused_whole_writes_nothing() {
        for ((status, body) in listOf(
            Pair(400, "no"), Pair(400, dictOf()), Pair(400, this.body("now" to null)), Pair(400, this.body("lines" to dictOf())), Pair(400, this.body("before" to 3)), Pair(400, this.body("server" to null)),
            Pair(409, this.body(like(), "server" to "another")), Pair(413, this.body(*(0 until 101).map { _ -> like() }.toTypedArray())), Pair(413, "x".repeat(70_000)),
        )) {
            assertEqual(post(body)[0], status, body)
        }
        assertEqual(Pair(idsKept(), likes()), Pair(0, mutableSetOf<Any?>()))
    }

    @Test fun test_a_hundred_real_lines_fit() {
        val line = heard("Music/Somebody With a Name/A rather long album title (Deluxe)/01 - A rather long song title.flac", more = dictOf("title" to "A rather long song title", "artist" to 
                          "Somebody With a Name", "album_title" to "A rather long album title (Deluxe)", "duration" to 200.0))
        assertEqual(post(body(*(0 until 100).map { _ -> dictOf(*line.pairs, "id" to lineId()) }.toTypedArray()))[0], 200)
    }
}


class FoundLaterTest : Outbox() {
    @Test fun test_what_was_said_of_an_album_not_yet_scanned_waits_for_it() {
        send(like("New\u001fnew"))
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (60, 'New\u001fnew', 'New', 'Artist', 'New')")
        c.commit()
        assertTrue(database.getAlbum(60)["liked"])
    }
}
