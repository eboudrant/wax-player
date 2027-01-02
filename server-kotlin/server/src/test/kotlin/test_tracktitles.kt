/** An album's track titles from MusicBrainz, by hand: which track is which, shown everywhere, undone at will, and never lost or written into a file. */
package test_tracktitles

import base.*

import org.junit.Test
import server.*
import test_moved.MovedCase
import test_albumedits.EditsCase
import test_albumedits.TIDE
import testing.*

val SERVER = Path(__test__).resolve().parent.parent / "server"
val GROUP = "11111111-0000-0000-0000-000000000000"; val OTHER = "22222222-0000-0000-0000-000000000000"


/** "e1" as a number of MusicBrainz, and back. */
fun mbid(name: String): String {
    val h = name.encode().hex().zfill(32)
    return "${s(h.cut(0, 8))}-${s(h.cut(8, 12))}-${s(h.cut(12, 16))}-${s(h.cut(16, 20))}-${s(h.cut(20))}"
}


fun named(number: Any?): Any? {
    return bytes.fromhex((number as String).replace("-", "")).lstrip(b("\u0000")).decode()
}


/** `tracks`: for each disc its [(title, seconds)], or one such list. */
fun edition(i: String, tracks: Any?, date: String = "2001-02-03", country: String = "Japan", kind: String = "CD", group: Any? = GROUP): Dict {
    val discs = if (tracks[0] is List<*>) tracks else listOf(tracks)
    return dictOf(
        "id" to mbid(i), "date" to date, "release-events" to mutableListOf(dictOf("area" to dictOf("name" to country))), "release-group" to dictOf("id" to group), "track-count" to items(discs).sumOf { len(it) },
        "media" to
            items(discs).mapIndexed { n, d -> dictOf("position" to n + 1, "format" to kind, "tracks" to items(d).mapIndexed { p, x_ -> val (t, s) = x_; dictOf("position" to p + 1, "title" to t, "length" to (if (truthy(s)) int(s * 1000) else s)) }) },
    )
}


fun track(title: Any?, seconds: Any?, no: Int = 1, disc: Int = 0, i: Int = 0): Dict {
    return dictOf("id" to (if (i != 0) i else no), "title" to title, "duration" to seconds, "track_no" to no, "disc_no" to disc)
}


/** Which of their tracks is which of ours. */
class PairTest : TestCase() {
    fun titles(ours: List<Dict>, tracks: Any?): List<Any?> {
        @Suppress("UNCHECKED_CAST")
        return tracktitles.pair(ours, tracktitles._edition(edition("e", tracks))!!["tracks"] as List<Dict>).map { t -> if (!t.isNullOrEmpty()) t["title"] else t }
    }

    @Test fun test_by_disc_and_number() {
        val ours = mutableListOf(track("x", 100, 1, 1), track("x", 200, 2, 1), track("x", 300, 1, 2))
        assertEqual(titles(ours, listOf(listOf(Pair("A", 100), Pair("B", 200)), listOf(Pair("C", 301)))), listOf("A", "B", "C"))
    }

    /** Two discs that are numbered through, or no numbers at all. */
    @Test fun test_in_their_order_when_the_numbers_say_nothing() {
        var ours = mutableListOf(track("x", 100, 1), track("x", 200, 2), track("x", 300, 3))
        assertEqual(titles(ours, listOf(listOf(Pair("A", 100), Pair("B", 200)), listOf(Pair("C", 300)))), listOf("A", "B", "C"))
        ours = listOf(100, 200, 300).mapIndexed { n, s -> track("x", s, i = n + 1) }.toMutableList()
        assertEqual(titles(ours, listOf(Pair("A", 100), Pair("B", 200), Pair("C", 300))), listOf("A", "B", "C"))
    }

    @Test fun test_by_length_when_others_stand_in_between() {
        val ours = listOf(100, 200, 300, 400).mapIndexed { n, s -> track("x", s, n + 1) }
        assertEqual(titles(ours, listOf(Pair("A", 100), Pair("New", 55), Pair("B", 200), Pair("C", 300), Pair("D", 402))), listOf("A", "B", "C", "D"))
        assertEqual(titles(ours, listOf(Pair("A", 100), Pair("New", 55), Pair("Other", 250), Pair("C", 300), Pair("D", 400))), listOf("A", null, "C", "D"))
    }

    @Test fun test_without_lengths_by_number() {
        val ours = mutableListOf(track("x", 100, 1), track("x", 200, 2), track("x", 300, 4))
        assertEqual(titles(ours, listOf(Pair("A", null), Pair("B", null), Pair("C", null), Pair("D", null))), listOf("A", "B", "D"))
    }
}


class ChoicesTest : TestCase() {
    val ours = listOf(track("Track 1", 100, 1), track("Track 2", 200, 2), track("Three", 300, 3))

    fun choices(vararg releases: Any?): List<Dict> {
        return tracktitles._choices(ours.toMutableList(), releases.map { it as Dict }.toMutableList())
    }

    @Test fun test_the_same_titles_are_one_line() {
        val a = mutableListOf(Pair("One", 100), Pair("Two", 200), Pair("Three", 300))
        val silent = a.map { (t, _) -> Pair(t, null) }
        val (first, other) = choices(edition("e0", silent, "1998"), edition("e1", a, "2021"), edition("e2", listOf(Pair("いち", 100), Pair("に", 200), Pair("さん", 340)), ""))
        assertEqual(listOf(named(first["id"]), first["editions"], first["from"], first["to"], first["country"]), listOf("e1", 2, 1998, 2021, ""))
        assertEqual(listOf(first["fits"], first["changes"], first["track_count"], first["first"]), listOf(3, 2, 3, listOf("One", "Two", "Three")))
        assertEqual(first["titles"].map { t -> t["same"] }, listOf(false, false, true))
        assertEqual(listOf(other["editions"], other["from"], other["country"], other["format"], other["fits"]), listOf(1, 0, "Japan", "CD", 2))
        assertEqual(other["titles"].map { t -> t["fits"] }, listOf(true, true, false))
    }

    @Test fun test_signs_written_in_two_ways_are_no_other_title() {
        val ways = mutableListOf(listOf(Pair("Don’t", 100), Pair("B", 200), Pair("C", 300)), listOf(Pair("Don't", 100), Pair("B", 200), Pair("C", 300)), listOf(Pair("Don't", 100), Pair("B", 200), Pair("C", 300)))
        val found = choices(*ways.withIndex().map { (i, w) -> edition("e$i", w, country = "[Worldwide]") }.toTypedArray())
        assertEqual(found.map { c -> Pair(c["editions"], c["first"][0]) }, listOf(Pair(3, "Don't")), "as most of them write it")
        assertEqual(choices(edition("e", ways[0], country = "[Worldwide]"))[0]["country"], "Worldwide")
    }

    @Test fun test_the_best_first_and_those_without_lengths_last() {
        val silent = edition("silent", listOf(Pair("A", null), Pair("B", null), Pair("C", null)))
        val poor = edition("poor", listOf(Pair("A", 10), Pair("Bb", 200), Pair("C", 30)))
        val good = edition("good", listOf(Pair("A", 100), Pair("B", 200), Pair("C2", 300)))
        val found = choices(silent, poor, good)
        assertEqual(found.map { c -> Pair(named(c["id"]), c["fits"]) }, listOf(Pair("good", 3), Pair("poor", 1), Pair("silent", null)))
        assertEqual(found[2]["titles"].map { t -> t["fits"] }.toMutableSet(), mutableSetOf(null))
    }

    @Test fun test_many_editions_are_not_all_compared_by_length() {
        val shifted = (0 until 5).map { i -> edition("e$i", listOf(Pair("Before $i", 50), Pair("A", 100), Pair("B", 200), Pair("C", 300))) }
        patch(tracktitles, "MAX_COMPARED_ALL", 24) {
            assertEqual(choices(*shifted.toTypedArray()).map { c -> c["fits"] }, listOf(3, 3, 0, 0, 0))
        }
    }

    @Test fun test_an_answer_that_is_something_else() {
        val strange = mutableListOf(
            dictOf(), dictOf("id" to 5), dictOf("id" to mbid("a"), "media" to "x"), dictOf(*edition("x", listOf(Pair("A", 100))).pairs, "id" to "x".repeat(900)),
            dictOf(*edition("x", listOf(Pair("A", 100))).pairs, "id" to "\ud800".repeat(36)),
            dictOf("id" to mbid("b"), "media" to mutableListOf(null, dictOf("tracks" to mutableListOf(null, dictOf("title" to 7))))),
            dictOf(*edition("c", listOf(Pair("A\u2028\u0000\ud800b" + "c".repeat(900), 100), Pair("B", 200), Pair("C", 300))).pairs, "date" to null, "release-events" to mutableListOf(dictOf("area" to "x"))),
            dictOf(*edition("d", listOf(Pair("A", 100))).pairs, "date" to "٢٠٠١", "release-events" to null),
            edition("many", List(tracktitles.MAX_TRACKS + 1) { Pair("x", 1) }),
        )
        val found = choices(*strange.toTypedArray())
        assertEqual(found.map { c -> named(c["id"]) }, listOf("c", "d"))
        assertEqual(len(found[0]["titles"][0]["new"]), tracktitles.MAX_TEXT)
        assertTrue((found[0]["titles"][0]["new"] as String).startsWith("A bc"))
        assertEqual(found[1]["from"], 0)
        json.dumps(found, ensureAscii = false).encode()  // as it is sent: half a sign would end it
    }
}


open class TitlesCase : EditsCase() {
    var album: Long = 0
    lateinit var ours: List<Dict>
    lateinit var news: List<String>
    lateinit var edition: Dict
    lateinit var asked: MutableList<Any?>
    override fun setUp() {
        super.setUp()
        tracktitles._found.clear()
        tracktitles._before.clear()
        addCleanup { tracktitles._found.clear() }
        addCleanup { tracktitles._before.clear() }
        config.METADATA_ONLINE = true
        album = id(TIDE)
        ours = database.query("SELECT id, title, duration FROM tracks WHERE album_id = ? ORDER BY track_no", album)
        news = (1 until len(ours) + 1).map { n -> "New $n" }
        edition = edition("e1", news.zip(ours).map { (n, t) -> Pair(n, t["duration"]) })
        asked = mutableListOf()
    }

    /** `answers`: what MusicBrainz says, one after the other; an error is raised. */
    open fun find(vararg answers: Any?, title: Any? = "", artist: Any? = ""): Any? {
        val left = (if (answers.isNotEmpty()) answers.toList() else List(2) { dictOf("releases" to mutableListOf(edition)) }).toMutableList()

        fun httpJson(url: Any?, tries: Any?, most: Any?): Any? {
            asked.add(url)
            val a = left.removeAt(0)
            if (a is Exception) {
                throw a
            }
            return a
        }

        patch(metadata, "httpJson", ::httpJson) {
            return tracktitles.find(album, title = title, artist = artist)["editions"]
        }
    }

    open fun keep(which: Int? = null) {
        find()
        tracktitles.save(long(album), dictOf("edition" to mbid("e1"), "tracks" to ours.map { t -> t["id"] }.cut(0, which)))
    }

    open fun titles(): List<Any?> {
        return database.getAlbum(long(album))["tracks"].map { t -> t["title"] }
    }
}


open class FindTest : TitlesCase() {
    @Test fun test_a_matched_album_is_one_request() {
        metadata.store(key(album) as String, dictOf("status" to "found", "mbid" to GROUP))
        assertEqual(len(find()), 1)
        assertEqual(len(asked), 1)
        assertIn("release-group=${s(GROUP)}", asked[0])
    }

    @Test fun test_an_album_with_many_editions_comes_in_parts() {
        metadata.store(key(album) as String, dictOf("status" to "found", "mbid" to GROUP))
        val parts = (0 until 4).map { i -> dictOf("releases" to mutableListOf(dictOf(*edition.pairs, "id" to mbid("p$i"), "date" to str(1990 + i))), "release-count" to 5) }
        assertEqual(find(*parts.toTypedArray())[0]["editions"], 3, "no more than three")
        assertEqual(asked.map { u -> re.search("""offset=(\d+)""", u as String)!![1] }, listOf("0", "1", "2"))
    }

    /** The group with an edition of as many tracks is looked at first, and no more than two. */
    @Test fun test_else_it_is_searched_and_only_names_are_sent() {
        val n = len(ours)
        val hits = listOf(Pair(OTHER, 99), Pair(GROUP, n), Pair("33333333-0000-0000-0000-000000000000", 99)).map { (g, c) -> dictOf("release-group" to dictOf("id" to g), "track-count" to c) }
        find(dictOf("releases" to (hits + listOf(dictOf("release-group" to null))).toMutableList()), dictOf("releases" to mutableListOf(edition)), dictOf("releases" to mutableListOf<Any?>()))
        assertEqual(len(asked), 3)
        assertIn(GROUP, asked[1])
        assertIn(OTHER, asked[2])
        val path = database.query("SELECT path FROM tracks WHERE id = ?", ours[0]["id"])[0].str("path")
        for (private in listOf(path.split("/")[0].split(" - ")[0] + "/", ".flac", str(ours[0]["duration"]))) {
            assertNotIn(private, asked.joinToString(" "))
        }
    }

    @Test fun test_other_words() {
        metadata.store(key(album) as String, dictOf("status" to "found", "mbid" to GROUP))
        find(dictOf("releases" to mutableListOf<Any?>()), title = "Blue \"Night\"", artist = "Ada")
        assertEqual(len(asked), 1)
        assertIn("Blue+%5C%22Night%5C%22", asked[0])
    }

    @Test fun test_when_it_cannot_be_asked() {
        val busy = urllib.error.HTTPError("u", 503, "busy", dictOf(), null)
        for ((answer, why) in listOf(Pair(busy, "busy"), Pair(urllib.error.URLError("no route"), "offline"), Pair(TimeoutError(), "offline"), Pair(metadata.TooLong("x"), "busy"),
                            Pair(http.client.IncompleteRead(b("{")), "busy"), Pair(RuntimeError("deep"), "busy"))) {
            val e = assertRaises<tracktitles.TitlesError> {
                find(answer)
            }
            assertEqual(e.why, why)
        }
        config.METADATA_ONLINE = false
        val e = assertRaises<tracktitles.TitlesError> {
            find()
        }
        assertEqual(Pair(e.why, len(asked)), Pair("off", 6))
        assertRaises<KeyError> {
            tracktitles.find(999999)
        }
    }

    @Test fun test_one_search_at_a_time() {
        lateinit var e: tracktitles.TitlesError
        patch(tracktitles, "WAIT_SECONDS", 0.01) { tracktitles._finding.hold { e = assertRaises<tracktitles.TitlesError> {
            find()
        } } }
        assertEqual(Pair(e.why, asked), Pair("busy", listOf<Any?>()))
    }
}


/** What an answer, a request or a file may be short of. */
class DecisionsTest : TitlesCase() {
    @Test fun test_words_from_outside_of_another_shape_are_left_out() {
        assertEqual(tracktitles._list(null, "x"), listOf<Any?>())
        assertEqual(tracktitles._list(dictOf("x" to "no"), "x"), listOf<Any?>())
        assertEqual(listOf(5, 0, true, "5", -1, 100_000_000).map { v -> tracktitles._number(v) }, listOf(5, 0, 0, 0, 0, 0))
        patch(metadata, "httpJson", returnValue = listOf("a list")) {
            assertEqual(tracktitles._ask("release"), dictOf())
        }
        assertEqual(tracktitles._edition(edition("e", listOf(Pair("A", 1)), date = "98"))!!["year"], 0)
    }

    @Test fun test_what_a_search_asks_for_by_the_artist() {
        fun asked(artist: String, vararg releases: Dict): Pair<Any?, List<String>> {
            return patch(tracktitles, "_ask", returnValue = dictOf("releases" to releases.toMutableList())) { ask ->
                val groups = tracktitles._search("Blue", artist, 2)
                Pair(ask.callArgs.args.drop(1).first { (it as Pair<*, *>).first == "query" }[1], groups)
            }
        }

        assertEqual(asked("").first, "release:\"Blue\"")
        assertIn("artist:\"Ada\"", asked("Ada").first)
        assertIn("arid:${metadata.VARIOUS_MBID}", asked("Various Artists").first)
        assertEqual(asked("", dictOf("release-group" to dictOf("id" to "x")), dictOf("release-group" to dictOf("id" to GROUP))).second, listOf(GROUP))
        val hits = listOf(Pair(OTHER, 9), Pair(GROUP, 2), Pair(GROUP, 9)).map { (g, c) -> dictOf("release-group" to dictOf("id" to g), "track-count" to c) }
        assertEqual(asked("", *hits.toTypedArray()).second, listOf(GROUP, OTHER), "one edition of as many tracks is enough")
    }

    @Test fun test_tracks_are_not_called_as_long_or_compared_when_a_length_is_missing() {
        assertIsNone(tracktitles._fits(track("x", 0), dictOf("length" to 100)))
        val ours = listOf(100, 200).mapIndexed { n, s -> track("x", s, n + 1) }
        val longer = tracktitles._edition(edition("e", listOf(Pair("New", 55), Pair("A", 100), Pair("B", 200))))!!.list<Dict>("tracks")
        assertEqual(tracktitles.pair(ours, longer).map { t -> t!!["title"] }, listOf("A", "B"))
        assertEqual(tracktitles.pair(ours, longer, false).map { t -> t!!["title"] }, listOf("New", "A"))
        patch(tracktitles, "MAX_COMPARED", 5) {
            assertEqual(tracktitles.pair(ours, longer).map { t -> t!!["title"] }, listOf("New", "A"))
        }
    }

    @Test fun test_a_line_for_a_track_with_nothing_of_its_own() {
        val bare = dictOf("id" to 1, "title" to null, "duration" to null, "track_no" to 1, "disc_no" to 0)
        val line = tracktitles._shown(listOf(bare), listOf(tracktitles._edition(edition("e", listOf(Pair("", 1), Pair("B", 1))))!!))
        assertEqual(listOf("old", "duration", "same", "disc").associate { k -> k to line.list<Dict>("titles")[0].getValue(k) }, dictOf("old" to "", "duration" to 0, "same" to true, "disc" to 1))
        assertEqual(Pair(line["first"], line["changes"]), Pair(listOf("B"), 0))
    }

    @Test fun test_no_more_lines_than_are_shown_and_none_that_would_change_nothing() {
        val ours = mutableListOf(track("x", 100))
        val many = (0 until 5).map { i -> edition("e$i", listOf(Pair("T$i", 100))) }
        patch(tracktitles, "MAX_SHOWN", 3) {
            assertEqual(len(tracktitles._choices(ours, many)), 3)
        }
        assertEqual(tracktitles._choices(ours, listOf(edition("e", listOf(Pair("", 100), Pair("B", 2))))), listOf<Any?>())
    }

    @Test fun test_when_the_album_is_not_searched_for() {
        assertEqual(find(dictOf("releases" to mutableListOf<Any?>()), artist = "Ada"), listOf<Any?>())
        assertEqual(asked, listOf<Any?>(), "an artist typed and no title")
        patch(tracktitles, "MAX_TRACKS", 1) { assertRaisesRegex<tracktitles.TitlesError>("too many") {
            find()
        } }
    }

    @Test fun test_a_match_that_was_not_found_or_has_no_number_is_not_asked_for() {
        for (info in listOf(dictOf("status" to "unsure", "mbid" to GROUP), dictOf("status" to "found", "mbid" to "not one"), dictOf("status" to "found"))) {
            metadata.store(key(album) as String, info)
            asked.clear()
            find(dictOf("releases" to mutableListOf<Any?>()))
            assertEqual(len(asked), 1, info)
            assertIn("query=", asked[0])
        }
    }

    @Test fun test_an_album_that_has_no_tracks_any_more() {
        assertRaises<KeyError> {
            tracktitles.save(999999, dictOf("files" to true))
        }
    }

    @Test fun test_tracks_are_named_by_numbers_and_not_too_many() {
        patch(tracktitles, "MAX_TRACKS", 2) {
            for (bad in listOf(null, "1", listOf(1, 2, 3), listOf(true), listOf("1"))) {
                assertRaises<tracktitles.TitlesError>(bad) {
                    tracktitles._ids(bad)
                }
            }
            assertEqual(tracktitles._ids(listOf(1, 2)), mutableSetOf(1, 2))
        }
    }

    @Test fun test_a_title_that_is_the_files_own_is_not_kept_and_others_edits_are_left() {
        val other = database.query("SELECT path FROM tracks WHERE album_id != ? LIMIT 1", album)[0]["path"]
        database.conn().execute("INSERT INTO u.track_edits VALUES (?, 'Mine', 'e', 1)", other)
        database.conn().commit()
        val own = ours.map { t -> t["title"] }
        edition = edition("e1", (listOf(own[0]) + news.cut(1)).zip(ours).map { (n, t) -> Pair(n, t["duration"]) })
        keep()
        assertEqual(database.query("SELECT COUNT(*) AS n FROM u.track_edits")[0]["n"], len(own))
        tracktitles.save(long(album), dictOf("files" to mutableListOf(999999)))
        assertEqual(titles(), (listOf(own[0]) + news.cut(1)), "none of this album's")
        tracktitles.save(long(album), dictOf("files" to true))
        assertEqual(database.query("SELECT track_path FROM u.track_edits"), listOf(dictOf("track_path" to other)))
    }

    @Test fun test_a_track_the_edition_does_not_name_keeps_its_own() {
        val own = ours.map { t -> t["title"] }
        edition = edition("e1", (listOf("") + news.cut(1)).zip(ours).map { (n, t) -> Pair(n, t["duration"]) })
        find()
        assertRaisesRegex<tracktitles.TitlesError>("nothing to change") {
            tracktitles.save(long(album), dictOf("edition" to mbid("e1"), "tracks" to mutableListOf(ours[0]["id"])))
        }
        database.conn().execute("UPDATE tracks SET title = '' WHERE id = ?", ours[0]["id"])
        database.conn().commit()
        tracktitles.save(long(album), dictOf("files" to true))
        assertEqual(titles().cut(1), own.cut(1))
    }

    @Test fun test_the_titles_of_a_set_are_regrouped_with_its_discs() {
        val discs = mutableListOf(dictOf("id" to id("ORBITS: First Light")), dictOf("id" to album))
        album = albumsets.save(dictOf("title" to "Orbits", "discs" to discs))!!
        ours = database.query("SELECT id, title, duration FROM tracks WHERE album_id = ? ORDER BY album_disc, track_no", album)
        news = (1 until len(ours) + 1).map { n -> "New $n" }
        edition = edition("e1", news.zip(ours).map { (n, t) -> Pair(n, t["duration"]) })
        keep()
        assertEqual(titles(), news)
    }
}


class KeepTest : TitlesCase() {
    @Test fun test_kept_over_a_scan_and_back() {
        val old = titles(); val tags = database.query("SELECT path, title FROM tracks ORDER BY id")
        val data = rows(); val key = this.key(album)
        val version = player.player?.version
        val turn = scanner.groupingCount()
        keep()
        assertGreater(scanner.groupingCount(), turn, "open pages and other clients are told (server/news.py)")
        assertEqual(titles(), news)
        assertEqual(database.getAlbum(long(album))["titles_edited"], len(old))
        scanner.rebuildAlbums()
        assertEqual(titles(), news)
        assertEqual(database.query("SELECT path, title FROM tracks ORDER BY id"), tags, "the tags stay as read")
        assertEqual(Pair(rows(), this.key(album)), Pair(data, key), "nothing else the owner has is touched")
        tracktitles.save(long(album), dictOf("files" to mutableListOf(ours[0]["id"])))
        assertEqual(titles(), (listOf(old[0]) + news.cut(1)))
        tracktitles.save(long(album), dictOf("files" to true))
        assertEqual(titles(), old)
        assertEqual(database.query("SELECT * FROM u.track_edits"), listOf<Any?>())
        assertEqual(version, player.player?.version)
    }

    @Test fun test_undo_is_what_was_before() {
        val old = titles()
        keep(1)
        keep()
        tracktitles.save(long(album), dictOf("undo" to true))
        assertEqual(titles(), (listOf(news[0]) + old.cut(1)))
        assertRaises<tracktitles.TitlesError> {
            tracktitles.save(long(album), dictOf("undo" to true))
        }
    }

    /** The titles are the server's own answer: a client names tracks, never a title. */
    @Test fun test_only_what_was_shown_can_be_kept() {
        val ids = ours.map { t -> t["id"] }
        val other = database.query("SELECT id FROM tracks WHERE album_id != ?", album)[0]["id"]
        val e = assertRaises<tracktitles.TitlesError> {
            tracktitles.save(long(album), dictOf("edition" to mbid("e1"), "tracks" to ids))
        }
        assertEqual(e.why, "old")
        find()
        for (body in listOf(dictOf("edition" to mbid("e1")), dictOf("edition" to mbid("e1"), "tracks" to mutableListOf<Any?>()), dictOf("edition" to mbid("e1"), "tracks" to mutableListOf(other)),
                     dictOf("edition" to mbid("e1"), "tracks" to mutableListOf(true)),
                     dictOf("edition" to mutableListOf(mbid("e1")), "tracks" to ids), dictOf("edition" to mbid("e2"), "tracks" to ids), dictOf("files" to "x"))) {
            assertRaises<tracktitles.TitlesError> {
                tracktitles.save(long(album), body)
            }
        }
        tracktitles._found[album]!!["at"] = float(tracktitles._found[album]!!["at"]) - tracktitles.KEEP_SECONDS
        assertRaises<tracktitles.TitlesError> {
            tracktitles.save(long(album), dictOf("edition" to mbid("e1"), "tracks" to ids))
        }
        assertEqual(database.query("SELECT * FROM u.track_edits"), listOf<Any?>())
    }

    /** A track's id stays with the name, so the titles that were looked at are another song's. */
    @Test fun test_files_that_took_each_others_names_meanwhile() {
        val (a, b) = ours.cut(0, 2).map { t -> t["id"] }
        val old = titles()

        fun swap() {
            val c = database.conn()
            val (one, two) = listOf(a, b).map { i -> c.execute("SELECT title, duration FROM tracks WHERE id = ?", i).fetchone()!!.toList() }
            val (ta, da) = one; val (tb, db) = two
            c.execute("UPDATE tracks SET title = ?, duration = ? WHERE id = ?", tb, db + 1, a)
            c.execute("UPDATE tracks SET title = ?, duration = ? WHERE id = ?", ta, da + 2, b)
            c.commit()
        }

        find()
        swap()
        val e = assertRaises<tracktitles.TitlesError> {
            tracktitles.save(long(album), dictOf("edition" to mbid("e1"), "tracks" to mutableListOf(a)))
        }
        assertEqual(e.why, "old")
        keep()
        tracktitles.save(long(album), dictOf("files" to true))
        swap()
        scanner.rebuildAlbums()
        tracktitles.save(long(album), dictOf("undo" to true))
        assertEqual(titles().cut(0, 2), old.cut(0, 2))
        assertEqual(titles().cut(2), news.cut(2))
    }

    @Test fun test_the_files_say_the_same_later() {
        keep()
        val c = database.conn()
        c.execute("UPDATE tracks SET title = ? WHERE id = ?", news[0], ours[0]["id"])
        c.commit()
        scanner.rebuildAlbums()
        assertEqual(database.getAlbum(long(album))["titles_edited"], len(ours) - 1)
    }

    @Test fun test_shown_everywhere() {
        val i = ours[0]["id"]; val old = ours[0]["title"]
        userdata.setLike("track", long(i), true)
        val before = history.openListen(long(i), 0.0, "r")!!
        history.updateListen(before, 300.0, 300.0, true, "finished")
        userdata.recordPlay(long(i), "r")
        keep()
        val new = news[0]
        assertEqual(database.searchTracks(new as String).map { t -> t["id"] }, listOf(i))
        assertNotIn(i, database.searchTracks(old as String).map { t -> t["id"] })
        assertEqual(database.getTrack(long(i))["title"], new)
        assertEqual(database.getTracks(longs(listOf(i)))[long(i)]!!["title"], new)
        assertEqual(userdata.likedTracks()[0]["title"], new)
        assertEqual(history.get(before)["title"], new, "an earlier listen too")
        assertEqual(userdata.stats().list<Any?>("top_tracks")[0]["title"], new)
        assertEqual(userdata.stats().list<Any?>("recent")[0]["title"], new)
        assertIn(new, json.dumps(database.catalog()))
        assertEqual(listenstats._rows(0.0)[0]["title"], new)
        assertEqual(items(database.listTracks("title")["tracks"]).first { t -> t["id"] == i }["title"], new)
        val made = playlists.create(dictOf("name" to "Some", "track_ids" to mutableListOf(i)))
        assertEqual(playlists.get(made["id"] as String).list<Any?>("items")[0]["title"], new)
        val c = database.conn()
        c.execute("UPDATE tracks SET duration = 99999 WHERE id = ?", i)
        assertEqual(libstats.libraryStats().dict("longest_track")["title"], new)
    }

    /** `t.title` is the file's tag. Who compares files reads it; who shows a track reads database.TITLE. (In podcasts.py it is a line of
     * a playlist.) */
    @Test fun test_every_query_reads_the_title_that_is_shown() {
        val compares = dictOf("albumsets.py" to 1, "database.py" to 1, "otherserver.py" to 2, "podcasts.py" to 2, "tracktitles.py" to 2)
        var n: Any? = null
        val found = SERVER.glob("*.py").sortedBy { it.name }.mapNotNull { f -> val n = len(re.findall("""\bt\.title\b""", f.readText(encoding = "utf-8"))); if (n != 0) f.name to n else null }.toMap()
        assertEqual(found, compares)
    }
}


/** What was kept goes along with files that have another name. */
// MovedCase has no tests of its own: those of test_moved run there
class FilesMoveTest : test_moved.MovedCase() {
    fun keep(path: Any?, title: Any?) {
        database.lock().hold {
            database.conn().execute("INSERT INTO u.track_edits VALUES (?, ?, 'e', 1)", path, title)
            database.conn().commit()
        }
        scanner.rebuildAlbums()
    }

    fun shown(): Map<String, Any?> {
        return database.conn().execute("SELECT path, ${database.TITLE} FROM tracks t").fetchall().associate { r -> r[0] as String to r[1] }
    }

    @Test fun test_a_renamed_folder_and_a_renamed_file() {
        album("Ada - Orbits")
        scan()
        keep("Ada - Orbits/02.flac", "Glass Houses")
        (music / "Ada - Orbits").rename(music / "Orbits by Ada")
        scan()
        assertEqual(shown()["Orbits by Ada/02.flac"], "Glass Houses")
        (music / "Orbits by Ada/02.flac").rename(music / "Orbits by Ada/2.flac")
        scan()
        assertEqual(shown()["Orbits by Ada/2.flac"], "Glass Houses")
        assertEqual(database.searchTracks("houses")[0]["title"], "Glass Houses")
    }

    /** The title was of the song that is gone, not of the name. */
    @Test fun test_a_file_deleted_and_the_next_one_called_as_it_was() {
        album("Ada - Orbits")
        scan()
        keep("Ada - Orbits/02.flac", "Glass Houses")
        (music / "Ada - Orbits/02.flac").unlink()
        (music / "Ada - Orbits/03.flac").rename(music / "Ada - Orbits/02.flac")
        scan()
        assertEqual(shown()["Ada - Orbits/02.flac"], "Moon")
        assertEqual(database.searchTracks("houses"), listOf<Any?>())
    }

    /** A backup from another system. */
    @Test fun test_accents_spelled_another_way() {
        album("Ada - Été")
        scan()
        val path = shown().keys.first { p -> p.endsWith("02.flac") }
        val other = unicodedata.normalize(if (path == unicodedata.normalize("NFC", path)) "NFD" else "NFC", path)
        keep(other, "Glass Houses")
        assertEqual(shown()[path], "Glass")
        assertTrue(spelling.followFiles(), "the albums are grouped again")
        scanner.rebuildAlbums()
        assertEqual(shown()[path], "Glass Houses")
    }
}
