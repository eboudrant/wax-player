/** The label an album came out on first: which release counts, what is asked of MusicBrainz (a pretend one), how it is kept.
 * Every name is invented, and nothing leaves this computer. */
package test_labels

import base.*
import org.junit.Test
import server.*
import testing.*

fun number(n: Int): String {
    return "${f(n, "08x")}-0000-4000-8000-000000000000"
}


val NAMES = mutableMapOf(1 to "Harbour Tapes", 2 to "Paper Moon Records", 3 to "Big Company", 4 to "Lantern Editions")


/** names: numbers of NAMES, or None for "no label"; none at all: MusicBrainz does not know. */
fun release(date: Any? = null, vararg names: Int?, status: String? = "Official"): Dict {
    val lines = names.map { n -> dictOf("catalog-number" to "X 1", "label" to dictOf("id" to (if (n != null && n != 0) number(n) else labels.NO_LABEL), "name" to (NAMES[n] ?: "[no label]"))) }
    val r = dictOf("id" to number(900), "status" to status, "label-info" to lines)
    return if (date == null) r else dictOf(*r.pairs, "date" to date)
}


/** What `io.BytesIO(body)` stands for in Python: here an answer has to be one. */
fun answered(body: ByteArray): http.client.HTTPResponse {
    val (here, there) = socket.socketpair()
    val sender = threading.Thread(target = { there.sendall("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".encode() + body); there.close() }, daemon = true)
    sender.start()
    val response = http.client.HTTPResponse(here)
    response.begin()
    here.close()
    return response
}


class WhichLabelTest : TestCase() {
    fun first(vararg releases: Any?): Any? {
        val (found, date) = labels.firstLabel(releases.toMutableList())
        return Pair(found.map { x -> x["name"] }, date)
    }

    @Test fun test_the_first_release_not_a_later_edition() {
        assertEqual(first(release("2011-02-01", 3), release("1994-06-06", 1), release("2002", 2)), Pair(listOf("Harbour Tapes"), "1994-06-06"))
    }

    @Test fun test_a_year_alone_comes_after_the_days_known_in_it() {
        assertEqual(first(release("1994", 3), release("1994-06", 2), release("1994-06-06", 1)), Pair(listOf("Harbour Tapes"), "1994-06-06"))
        assertEqual(first(release("1994", 3), release("1995-01-01", 1)), Pair(listOf("Big Company"), "1994"))
    }

    @Test fun test_a_date_in_other_digits_is_none() {
        assertEqual(first(release("１９９４", 3)), Pair(listOf("Big Company"), ""))
    }

    @Test fun test_a_date_known_in_part() {
        assertEqual(first(release("1994-??-06", 1), release("2011-01-01", 3)), Pair(listOf("Harbour Tapes"), "1994"))
    }

    @Test fun test_two_labels_together_in_their_order_and_each_once() {
        assertEqual(first(release("1994", 2, 3, 2)), Pair(listOf("Paper Moon Records", "Big Company"), "1994"))
    }

    @Test fun test_several_on_the_first_day() {
        val day = "1994-06-06"
        assertEqual(first(release(day, 3), release(day, 2, 1), release(day, 1, 2), release(day, 2, 1)), Pair(listOf("Paper Moon Records", "Harbour Tapes"), day),
        )
        assertEqual(first(release(day, 1), release(day, 3, 2), release(day, 3, 4))[0][0], "Big Company", "on two of three")
        assertEqual(first(release(day, null), release(day, 3)), Pair(listOf("Big Company"), day))
        assertEqual(first(release(day), release(day, 3)), Pair(listOf("Big Company"), day))
    }

    @Test fun test_not_known_for_the_first_one() {
        assertEqual(first(release("1994-01-01"), release("1994-09-01", 1)), Pair(listOf("Harbour Tapes"), "1994-09-01"))
        assertEqual(first(release("1994-01-01"), release("2009-09-01", 3)), Pair(listOf<Any?>(), ""), "a later year says nothing about the first")
    }

    @Test fun test_published_without_a_label() {
        assertEqual(first(release("1994-01-01", null), release("1994-09-01", 3)), Pair(listOf<Any?>(), "1994-01-01"))
    }

    @Test fun test_only_official_releases() {
        assertEqual(first(release("1990", 4, status = "Bootleg"), release("1994", 1), release("1993", 3, status = "Promotion")), Pair(listOf("Harbour Tapes"), "1994"),
        )
        assertEqual(first(release("1994", 1, status = null)), Pair(listOf("Harbour Tapes"), "1994"))
    }

    @Test fun test_without_any_date_only_when_all_agree() {
        assertEqual(first(release(null, 1), release("", 1)), Pair(listOf("Harbour Tapes"), ""))
        assertEqual(first(release(null, 1), release(null, 2)), Pair(listOf<Any?>(), ""))
        assertEqual(first(), Pair(listOf<Any?>(), ""))
    }

    @Test fun test_names_from_outside_are_only_short_words() {
        val r = release("1994", 1)
        r["label-info"] = mutableListOf(
            dictOf("label" to dictOf("id" to number(1), "name" to " Harbour\n\u0000 Tapes " + "x".repeat(500))),
            dictOf("label" to dictOf("id" to "../../else", "name" to "Else")),
            dictOf("label" to dictOf("id" to number(2), "name" to "")),
            dictOf("label" to dictOf("id" to number(3))),
            dictOf("label" to null),
            "no line",
        )
        val (found, _) = labels.firstLabel(listOf(r, "no release", dictOf("date" to 7, "status" to null)))
        assertEqual(len(found), 1)
        assertEqual(found[0]["name"], ("Harbour Tapes " + "x".repeat(500)).cut(0, labels.LONGEST))
    }
}


class LabelsTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var c: sqlite3.Connection
    var asked = mutableListOf<urllib.request.Request>()
    var releases: Dict = dictOf()
    var trouble: (Int) -> Throwable? = { null }
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        asked = mutableListOf(); releases = dictOf(); trouble = { null }
        for ((target, name, value) in listOf(
            Triple(config, "DATA_DIR", Path(tmp.name)),
            Triple(config, "METADATA_ONLINE", true),
            Triple(labels, "PAUSE", 0.0),
            Triple(labels, "_failed", dictOf()),
            Triple(fetching, "_open", { request: Any?, timeout: Any?, hosts: Any?, follow: Any? -> musicbrainz(request as urllib.request.Request) }),
            Triple(time, "sleep", { s: Any? -> null }),
        )) {
            val p = patcher(target, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        c = database.connect(Path(tmp.name) / "library.db")
    }

    fun musicbrainz(request: urllib.request.Request): Any? {
        asked.add(request)
        val error = trouble(len(asked))
        if (error != null) {
            throw error
        }
        val q = urllib.parse.parseQsl(urllib.parse.urlsplit(request.fullUrl).query).toMap()
        val there = (releases[q["release-group"]!!] ?: listOf<Any?>()) as List<Any?>
        val page = there.cut(int(q["offset"]!!).toInt(), int(q["offset"]!!).toInt() + int(q["limit"]!!).toInt())
        return answered(json.dumps(dictOf("release-count" to len(there), "releases" to page)).encode())
    }

    fun album(title: Any?, n: Int = 0, added: Int = 1, status: String = "found"): Any? {
        val key = "Folder\u001f${s(title)}"
        c.execute("INSERT INTO albums (key, title, artist, folder, added_at) VALUES (?, ?, 'Ada Reyes', 'Folder', ?)", key, title, added)
        c.commit()
        if (status.isNotEmpty()) {
            metadata.store(key, dictOf("status" to status, *(if (n != 0) dictOf("mbid" to number(n)) else dictOf()).pairs))
        }
        return key
    }

    fun names(key: Any?): List<Any?> {
        return labels.ofAlbum(key as String).map { x -> x["name"] }
    }

    fun titles(): List<String> {
        return labels.albumsToAsk().map { a -> (a["key"] as String).partition("\u001f").third }
    }

    @Test fun test_only_the_albums_number_is_sent() {
        releases[number(7)] = mutableListOf(release("1994", 1))
        val key = album("Low Tide", 7)
        assertEqual(labels.runPass(), Triple(1, 1, true))
        assertEqual(names(key), listOf("Harbour Tapes"))
        val (request) = asked
        val url = urllib.parse.urlsplit(request.fullUrl)
        assertEqual(Triple(url.scheme, url.netloc, url.path), Triple("https", "musicbrainz.org", "/ws/2/release"))
        assertEqual(urllib.parse.parseQsl(url.query).toMap(), dictOf("release-group" to number(7), "inc" to "labels", "fmt" to "json", "limit" to "100", "offset" to "0"))
        assertEqual(Pair(request.getMethod(), request.data), Pair("GET", null))
        assertEqual(request.headerItems().toMap(), dictOf("User-agent" to metadata.USER_AGENT, "Accept" to "application/json"))
    }

    @Test fun test_all_the_releases_of_an_album_with_many() {
        releases[number(7)] = listOf(release("2005", 3)) * 130 + listOf(release("1994", 1))
        assertEqual(len(labels.releases(number(7))), 131)
        assertEqual(len(asked), 2)
        releases[number(8)] = listOf(release("2005", 3)) * 5000
        asked.clear()
        labels.releases(number(8))
        assertEqual(len(asked), labels.MAX_PAGES)
    }

    @Test fun test_half_an_answer_is_none() {
        val key = album("Low Tide", 7)
        val first = dictOf("release-count" to 101, "releases" to listOf(release("2005", 3)) * 100)
        for (second in listOf(dictOf("error" to "x"), dictOf(), dictOf("release-count" to 101, "releases" to mutableListOf<Any?>()), dictOf("releases" to mutableListOf(release("1994", 1))))) {
            patch(metadata, "httpJson", sideEffect = listOf(first) + listOf(second) * 20) {
                assertEqual(labels.runPass(), Triple(0, 0, false), second)
            }
            assertEqual(Pair(names(key), titles()), Pair(listOf<Any?>(), listOf("Low Tide")))
        }
    }

    @Test fun test_two_copies_are_asked_for_once() {
        releases[number(7)] = mutableListOf(release("1994", 1))
        val keys = mutableListOf(album("Low Tide", 7), album("Low Tide (copy)", 7))
        assertEqual(labels.runPass(), Triple(2, 2, true))
        assertEqual(Pair(keys.map { k -> names(k) }, len(asked)), Pair(listOf(listOf("Harbour Tapes")) * 2, 1))
    }

    @Test fun test_how_far_the_asking_is() {
        releases[number(7)] = mutableListOf(release("1994", 1))
        val seen = mutableListOf<Any?>()
        trouble = { seen.add(labels.state()); null }  // a look at each request
        album("Not found", 0, status = "not_found")
        for (n in listOf(7, 8)) {
            album("Album $n", n)
        }
        val was = labels.progress().first
        labels.runPass()
        assertEqual(labels.progress(), Pair(was + 4, false), "its beginning, two albums, its end")
        labels.runPass()
        assertEqual(labels.progress().first, was + 4, "nothing was asked")
        assertEqual(seen, listOf(dictOf("running" to true, "done" to 1, "total" to 3), dictOf("running" to true, "done" to 2, "total" to 3)))
        assertEqual(labels.state(), dictOf("running" to false, "done" to 3, "total" to 3))
        patch(labels, "_store", sideEffect = OSError("disk full")) {
            album("Album 9", 9)
            assertRaises<OSError> { labels.runPass() }
        }
        assertFalse(labels.state()["running"], "nothing is looked for any more")
    }

    @Test fun test_who_is_asked_for() {
        releases[number(7)] = mutableListOf(release("1994", 1))
        album("Known", 7, added = 1)
        album("None there", 8, added = 2)
        album("Newest", 7, added = 3)
        album("Not found", 0, status = "not_found")
        album("Not looked up yet", status = "")
        assertEqual(titles(), listOf("Newest", "None there", "Known"))
        assertEqual(labels.runPass(), Triple(3, 2, true))
        assertEqual(titles(), listOf<Any?>())
        c.execute("UPDATE u.album_labels SET checked_at = ?", time.time() - 31 * 86400)
        assertEqual(titles(), listOf("None there"), "found once is enough")
    }

    @Test fun test_another_match_is_asked_for_anew() {
        releases = dictOf(number(7) to mutableListOf(release("1994", 1)), number(8) to mutableListOf(release("1999", 2)))
        val key = album("Low Tide", 7)
        labels.runPass()
        metadata.store(key as String, dictOf("status" to "found", "mbid" to number(8)))
        assertEqual(titles(), listOf("Low Tide"))
        assertEqual(names(key), listOf<Any?>(), "the other album's label is not shown meanwhile")
        labels.runPass()
        assertEqual(names(key), listOf("Paper Moon Records"))
        metadata.store(key as String, dictOf("status" to "not_found"))
        assertEqual(Pair(names(key), titles()), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_who_asks_for_a_pass() {
        this.album("Low Tide", 7)
        val album = database.query("SELECT id FROM albums")[0]["id"]
        lateinit var wanted: Mock
        patch(labels, "requestPass") { asker -> patch(metadata, "fetchAlbumInfo") { answer ->
            wanted = asker
            for ((info, times) in listOf(Pair(dictOf("status" to "found", "mbid" to number(7)), 0), Pair(dictOf("status" to "not_found"), 0), Pair(dictOf("status" to "found", "mbid" to number(8)), 1))) {
                answer.returnValue = info
                metadata.enrich(long(album))
                assertEqual(asker.callCount, times, info)
            }
        } }
        patch(labels, "requestPass") { asker -> patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread -> patch(metadata._trigger, "wait", sideEffect = listOf(null, SystemExit())) { patch(discogs, "requestPass") { patch(covers, "runAutoPass", returnValue = 0) { patch(boxsets, "runPass", returnValue = false) { patch(metadata, "runPass", returnValue = 0) {
            wanted = asker
            metadata.startBackground()
            assertRaises<SystemExit> {
                (thread.callArgs.kwargs["target"] as () -> Any?)()
            }
        } } } } } } }
        wanted.assertCalledOnce()
    }

    @Test fun test_a_number_that_is_none_goes_nowhere() {
        val key = album("Odd")
        metadata.store(key as String, dictOf("status" to "found", "mbid" to "x&inc=else"))
        assertEqual(labels.runPass(), Triple(0, 0, true))
        assertRaises<ValueError> {
            labels.releases("x&inc=else")
        }
        assertEqual(asked, listOf<Any?>())
    }

    @Test fun test_offline_asks_nothing() {
        album("Low Tide", 7)
        patch(config, "METADATA_ONLINE", false) {
            assertEqual(labels.runPass(), Triple(0, 0, true))
        }
        assertEqual(asked, listOf<Any?>())
    }

    @Test fun test_too_busy_is_tried_again_and_then_given_up() {
        val busy = urllib.error.HTTPError("https://musicbrainz.org/", 503, "busy", dictOf(), null)
        addCleanup { busy.close() }
        for (n in 0 until 8) {
            releases[number(10 + n)] = mutableListOf(release("1994", 1))
            album("Album $n", 10 + n)
        }
        trouble = { n -> if (n <= 2) busy else null }
        assertEqual(labels.runPass(), Triple(8, 8, true), "busy twice, then an answer")
        c.execute("DELETE FROM u.album_labels")
        asked.clear()
        trouble = { busy }
        patch(builtins, "print") {
            assertEqual(labels.runPass(), Triple(0, 0, false))
        }
        assertEqual(len(asked), 3 * labels.MAX_FAILURES)
        assertEqual(len(titles()), 8, "nothing is written down about an album that was not answered")
    }

    @Test fun test_those_that_always_fail_do_not_keep_the_others_waiting() {
        for (n in 0 until 5) {
            album("Bad $n", 20 + n, added = 9)
        }
        for (n in 0 until 3) {
            album("Good $n", 30 + n, added = 1)
        }
        trouble = { if ("=0000001" in asked.last().fullUrl && asked.last().fullUrl.partition("=0000001").third[0] in "45678") OSError("") else null }
        patch(builtins, "print") {
            assertEqual(labels.runPass(), Triple(0, 0, false))
            assertEqual(labels.runPass(), Triple(3, 0, false))
        }
        assertEqual(titles().map { t -> t.cut(0, 3) }, listOf("Bad") * 5)
    }

    @Test fun test_when_it_goes_on() {
        patch(builtins, "print") {
            for ((answer, wait) in listOf(Pair(Triple(3, 1, true), null), Pair(Triple(0, 0, true), null), Pair(Triple(3, 1, false), labels.GO_ON_AFTER), Pair(Triple(0, 0, false), labels.A_DAY))) {
                patch(labels, "runPass", returnValue = answer) {
                    assertEqual(labels._turn(), wait, answer)
                }
            }
            patch(labels, "runPass", sideEffect = sqlite3.OperationalError("full")) {
                assertEqual(labels._turn(), labels.A_DAY)
            }
        }
        patch(labels, "runPass") { run -> patch(config, "METADATA_ONLINE", false) {
            assertIsNone(labels._turn())
            run.assertNotCalled()
        } }
        patch(threading, "Thread", sideEffect = { threading.Timer(0, {}) }) { thread -> patch(labels._trigger, "wait", sideEffect = listOf(null, SystemExit())) { wait ->
            patch(labels, "_turn", returnValue = labels.GO_ON_AFTER) { assertRaises<SystemExit> {
                labels.startBackground()
                (thread.callArgs.kwargs["target"] as () -> Any?)()
            } }
            assertEqual(wait.callArgsList.map { c -> c.args }, listOf(listOf(null), listOf(labels.GO_ON_AFTER)))
        } }
    }

    @Test fun test_an_answer_of_another_shape_ends_nothing() {
        releases = dictOf(number(7) to mutableListOf(release("1994", 1)), number(8) to mutableListOf(release("1994", 2)))
        album("First", 7, added = 2)
        val second = album("Second", 8, added = 1)
        val real = ::musicbrainz
        lateinit var said: Mock
        patch(fetching, "_open", { r: Any?, timeout: Any?, hosts: Any?, follow: Any? -> r as urllib.request.Request; if (number(7) in r.fullUrl) answered(b("[1]")) else real(r) }) {
            patch(builtins, "print") { printed ->
                said = printed
                assertEqual(labels.runPass(), Triple(1, 1, false))
            }
        }
        assertRegex(said.callArgs.args[0] as String, """^  labels: no answer for album \d+ \(\w+\), asked again later$""")  // its number, not its name
        assertEqual(Pair(names(second), titles()), Pair(listOf("Paper Moon Records"), listOf("First")))
    }

    @Test fun test_an_answer_that_breaks_off_is_that_albums_alone() {
        releases[number(8)] = mutableListOf(release("1994", 2))
        album("First", 7, added = 2)
        album("Second", 8, added = 1)
        for (odd in listOf(http.client.IncompleteRead(b("{")), http.client.BadStatusLine("?"), RuntimeError("maximum recursion depth exceeded"))) {
            c.execute("DELETE FROM u.album_labels")
            asked.clear()
            trouble = { if (number(7) in asked.last().fullUrl) odd else null }
            patch(builtins, "print") {
                assertEqual(labels.runPass(), Triple(1, 1, false), repr(odd))
            }
            assertEqual(titles(), listOf("First"))
        }
    }

    @Test fun test_a_full_disk_ends_the_pass() {
        album("First", 7, added = 2)
        album("Second", 8, added = 1)
        patch(labels, "_store", sideEffect = sqlite3.OperationalError("database or disk is full")) { assertRaises<sqlite3.Error> {
            labels.runPass()
        } }
        assertEqual(len(asked), 1, "no request after request whose answer cannot be kept")
    }

    @Test fun test_new_music_goes_first() {
        album("Low Tide", 7)
        val states = mutableListOf(true, true, false)
        patch(metadata, "state", { assertEqual(asked, listOf<Any?>()); dictOf("running" to states.removeAt(0)) }) {
            labels.runPass()
        }
        assertEqual(states, listOf<Any?>())
        assertEqual(len(asked), 1)
    }

    @Test fun test_it_follows_a_renamed_album() {
        labels._store("old", number(7), listOf(dictOf("id" to number(1), "name" to NAMES[1])), "1994")
        labels._store("empty", number(9), listOf(), "")
        userdata.moveAlbumKeys(c, mapOf("old" to mutableSetOf("new"), "empty" to mutableSetOf("other")))
        assertEqual(c.execute("SELECT album_key FROM u.album_labels").map { r -> r[0] }, listOf("new"))
    }

    fun withLabels(title: Any?, n: Int, vararg names: Any?): Any? {
        val key = album(title, n)
        labels._store(key as String, number(n), names.withIndex().map { (i, name) -> dictOf("id" to number(100 + i), "name" to name) }, "1994")
        return c.execute("SELECT id FROM albums WHERE key = ?", key).fetchone()["id"]
    }

    @Test fun test_the_list_with_its_albums() {
        val low = withLabels("Low Tide", 1, "Harbour Tapes")
        val high = withLabels("High Tide", 2, "Paper Moon Records", "Harbour Tapes")
        withLabels("Without", 3)
        album("Not asked yet", 4)
        assertEqual(
            labels.listing(),
            listOf(
                dictOf("id" to "harbour tapes", "name" to "Harbour Tapes", "count" to 2, "albums" to mutableListOf(low, high)),
                dictOf("id" to "paper moon", "name" to "Paper Moon Records", "count" to 1, "albums" to mutableListOf(high)),
            ),
        )
        assertEqual(labels.named(long(high)), listOf(dictOf("id" to "paper moon", "name" to "Paper Moon Records"), dictOf("id" to "harbour tapes", "name" to "Harbour Tapes")))
        patch(scanner, "arrivingAlbumIds", { mutableSetOf<Long>() }) {
            assertEqual(database.getAlbum(long(low))["labels"], listOf(dictOf("id" to "harbour tapes", "name" to "Harbour Tapes")))
        }
    }

    @Test fun test_a_hidden_label_leaves_the_list_and_nothing_else() {
        val low = withLabels("Low Tide", 1, "Harbour Tapes")
        val high = withLabels("High Tide", 2, "Paper Moon Records", "Harbour Tapes")
        fun listed() = labels.listing().map { x -> x["id"] }
        assertEqual(Pair(listed(), labels.hidden()), Pair(listOf("harbour tapes", "paper moon"), listOf<Any?>()))
        assertEqual(Pair(labels.hide("nobody", true), labels.hide("harbour tapes", false)), Pair(false, false), "there is none to hide, and none to show again")
        val before = labels.progress().first
        assertTrue(labels.hide("harbour tapes", true))
        assertTrue(labels.hide("harbour tapes", true), "twice is no fault")
        assertEqual(labels.progress().first, before + 1, "told once")
        assertEqual(listed(), listOf("paper moon"))
        assertEqual(labels.hidden(), listOf(dictOf("id" to "harbour tapes", "name" to "Harbour Tapes", "count" to 2, "albums" to listOf(low, high).map { n -> long(n) }.sorted())))
        assertEqual(labels.named(long(low)), listOf(dictOf("id" to "harbour tapes", "name" to "Harbour Tapes")), "an album still says it")
        withLabels("New Tide", 3, "HARBOUR TAPES")
        assertEqual(Pair(listed(), labels.hidden()[0]["count"]), Pair(listOf("paper moon"), 3), "a new album does not bring it back")
        c.execute("DELETE FROM u.album_labels")
        c.commit()
        assertEqual(labels.hidden().map { x -> Triple(x["name"], x["count"], x["albums"]) }, listOf(Triple("Harbour Tapes", 0, listOf<Any?>())), "without an album it can still be shown again")
        assertTrue(labels.hide("harbour tapes", false))
        assertEqual(labels.hidden(), listOf<Any?>())
    }

    @Test fun test_the_same_name_written_in_other_ways_is_one() {
        for ((n, name) in listOf("Fjäril", "FJARIL", "Fjäril", "Fjäril Records", "fjäril  recordings", "Fjäril France", "Fjäril Music").mapIndexed { i, v -> i + 1 to v }) {
            withLabels("Album $n", n, name)
        }
        assertEqual(labels.listing().map { x -> Pair(x["name"], x["count"]) }, listOf(Pair("Fjäril", 5), Pair("Fjäril France", 1), Pair("Fjäril Music", 1)))
        withLabels("Both", 9, "Fjäril", "Fjäril Records")
        assertEqual(labels.listing()[0]["count"], 6, "an album counts once")
        assertEqual(listOf("Records", "[Records]", "***", "Ada.records", "Ada-Recordings", "Lost Records Club").map { n -> labels.one(n) },
                         listOf("records", "[records]", "***", "ada", "ada", "lost records club"))
    }

    @Test fun test_an_album_matched_with_another_one_has_no_label_until_that_is_asked() {
        val low = withLabels("Low Tide", 1, "Harbour Tapes")
        metadata.store("Folder\u001fLow Tide", dictOf("status" to "found", "mbid" to number(2)))
        assertEqual(Pair(labels.listing(), labels.named(long(low))), Pair(listOf<Any?>(), listOf<Any?>()))
    }

    @Test fun test_only_what_is_the_same_name_is_one() {
        for ((a, b) in listOf(Pair("Édition Été", "edition ete"), Pair("Polydor Records", "POLYDOR"), Pair("Bjørk  Tapes", "bjørk tapes"))) {
            assertEqual(labels.one(a), labels.one(b))
        }
        for ((a, b) in listOf(Pair("ばら", "はら"), Pair("ガ", "カ"), Pair("Мой", "Мои"), Pair("क्ल", "कल"), Pair("Virgin France", "Virgin"))) {
            assertNotEqual(labels.one(a), labels.one(b))
        }
        assertEqual(labels.one("ビクター"), "ビクター")
    }

    @Test fun test_a_set_has_the_labels_of_its_discs_or_its_own() {
        val box = withLabels("Box", 1)
        for ((n, name) in listOf(Pair(3, "Paper Moon"), Pair(2, "Harbour Tapes"))) {  // the second disc was matched first
            val disc = withLabels("Disc $n", n, name)
            c.execute(
                "INSERT INTO set_discs" +
                " (disc_key, album_key, album_id, position, name, title, artist, year, genre, folder, track_count, duration, format, added_at)" +
                " SELECT key, 'Folder\u001fBox', id, ?, '', title, artist, 0, '', folder, 1, 1, '', 1 FROM albums WHERE id = ?",
                n, disc,
            )
            c.execute("DELETE FROM albums WHERE id = ?", disc)
        }
        c.commit()
        assertEqual(labels.listing().map { x -> Pair(x["name"], x["albums"]) }, listOf(Pair("Harbour Tapes", listOf(box)), Pair("Paper Moon", listOf(box))))
        assertEqual(labels.named(long(box)).map { x -> x["name"] }, listOf("Harbour Tapes", "Paper Moon"))
        c.execute("DELETE FROM u.album_labels WHERE album_key = 'Folder\u001fDisc 3'")
        assertIn("Disc 3", titles(), "a disc is asked for as an album is")
        labels._store("Folder\u001fBox", number(1), listOf(dictOf("id" to number(9), "name" to "Lantern Editions")), "2001")
        assertEqual(labels.listing().map { x -> Pair(x["name"], x["albums"]) }, listOf(Pair("Lantern Editions", listOf(box))))
    }
}
