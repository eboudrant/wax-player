/** Duplicate albums: an error for one folder, a warning across folders, the copy to keep, nothing touched on disk. */
package test_duplicates

import base.*
import org.junit.Test
import server.*
import testing.*

/** Why two albums of one folder share a title, on their tags alone. */
class WhyTwiceTest : TestCase() {
    /** Each track: (folder, album tag, disc number, title). */
    fun kind(a: List<List<Any?>>, b: List<List<Any?>>): Dict {
        val rows = listOf(
            Pair(1, a), Pair(2, b)).flatMap { (i, tracks) ->
            tracks.withIndex().map { (at, x_) -> val n = at + 1; val (folder, album, disc, title) = x_; dictOf("album_id" to i, "path" to "${s(folder)}/$n", "folder" to folder, "title" to title, "album" to album, "album_artist" to "A", "artist" to "A", "year" to 2000, "disc_no" to disc, "track_no" to n) } }
        patch(database, "query", returnValue = rows) {
            return duplicates.explain(listOf(dictOf("id" to 1, "folder" to "f"), dictOf("id" to 2, "folder" to "f")))
        }
    }

    @Test fun test_the_same_songs_are_copies_and_songs_without_a_title_are_not_compared() {
        assertEqual(kind(listOf(listOf("f", "T", 0, "One")), listOf(listOf("f", "T", 0, "one"), listOf("f", "T", 0, "two")))["kind"], "copies")
        assertEqual(kind(listOf(listOf("f", "T", 0, "")), listOf(listOf("f", "T", 0, "")))["kind"], "split")
        assertEqual(kind(listOf(), listOf(listOf("f", "T", 0, "One")))["kind"], "discs", "an album that has no track any more shares none")
    }

    @Test fun test_discs_are_told_by_folders_or_by_tags_that_every_track_has() {
        fun of(a: List<Triple<String, String, Int>>, b: List<Triple<String, String, Int>>): Any? {
            return kind(a.map { t -> t.toList() + "x" }, b.map { t -> t.toList() + "y" })["kind"]
        }

        assertEqual(of(listOf(Triple("f/1", "T", 0)), listOf(Triple("f/2", "T", 0))), "discs")
        assertEqual(of(listOf(Triple("f", "T (Disc 1)", 0)), listOf(Triple("f", "T (Disc 2)", 0))), "discs")
        assertEqual(of(listOf(Triple("f", "T (Disc 1)", 0)), listOf(Triple("f", "T (Disc 1)", 0))), "split")
        assertEqual(of(listOf(Triple("f", "T (Disc 1)", 0)), listOf(Triple("f", "T", 0))), "split", "one says no disc")
        assertEqual(of(listOf(Triple("f", "T", 1)), listOf(Triple("f", "T", 2))), "discs")
        assertEqual(of(listOf(Triple("f", "T", 1)), listOf(Triple("f", "T", 1))), "split")
        assertEqual(of(listOf(Triple("f", "T", 1)), listOf(Triple("f", "T", 0))), "split")
    }

    @Test fun test_only_a_tag_that_each_album_agrees_on_and_that_differs_is_named() {
        var got = kind(listOf(listOf("f", "T", 0, "x"), listOf("f", "U", 0, "y")), listOf(listOf("f", "V", 0, "z")))
        assertEqual(got["differences"], listOf<Any?>(), "one varies inside itself")
        got = kind(listOf(listOf("f", "T", 0, "x")), listOf(listOf("f", "V", 0, "z")))
        assertEqual(got["differences"].map { d -> d["field"] }, listOf("album"))
    }
}


class KeysTest : TestCase() {
    @Test fun test_title_key() {
        assertEqual(duplicates.titleKey("Viva Tu (2024)"), duplicates.titleKey("viva tu"))
        assertEqual(duplicates.titleKey("Compilation: Royalties"), duplicates.titleKey("Compilation- Royalties"))
        assertEqual(duplicates.titleKey("Rock & Roll"), duplicates.titleKey("Rock and Roll"))
        assertNotEqual(duplicates.titleKey("Homework (Live)"), duplicates.titleKey("Homework"))
    }

    @Test fun test_artist_key() {
        assertEqual(duplicates.artistKey("Anouar Brahem;Dave Holland;Jack DeJohnette"), duplicates.artistKey("Anouar Brahem"))
        assertEqual(duplicates.artistKey("The Prodigy"), duplicates.artistKey("Prodigy"))
        assertEqual(duplicates.artistKey("Daft Punk feat. Pharrell"), duplicates.artistKey("daft punk"))
        assertNotEqual(duplicates.artistKey("Massive Attack"), duplicates.artistKey("Portishead"))
    }

    /** The way Python goes, each pattern asked for each name, beside ours: the same keys for thousands of odd names. */
    @Test fun test_the_keys_are_those_of_the_plain_way() {
        fun plainTitle(title: String) = duplicates._NOT_WORD.sub("", duplicates._YEAR_SUFFIX.sub("", title.casefold().replace("&", " and ")))
        fun plainArtist(artist: String): String {
            val first = re.sub("""^the\s+""", "", duplicates._ARTIST_SPLIT.split(artist.casefold().strip())[0].strip())
            return duplicates._NOT_WORD.sub("", first.replace("&", " and "))
        }
        val parts = listOf(
            "", " ", "  ", "\t", "\u00a0", "\n", "The ", "the", "Kite", "KITES", "Zo\u00eb", "Zoe\u0308", "Stra\u00dfe", "\u017ft.", "f\u017ft.", "\u0130", "\u5c71", "\ud83c\udfb5", "&", " & ", "-", "_", ".", "'",
            "feat", "feat.", " feat. ", " Feat ", "FEAT.", "featuring", " Featuring ", "ft", " ft ", "ft.", " FT. ", "feature", "defeat", "left.", "\ufb05.", "\ufb00t", "fea", "t.",
            ";", " ; ", "/", " / ", "\uff1b", "\uff0f", "(", ")", "[", "]", "(2024)", " [1999]", "( 2001 )", "(1899)", "(2024", "2024]", "[2024)", "\uff08 2024)", "(\u0662\u0660\u0662\u0664)", "(20\u0662\u0664) ", "x".repeat(400),
        )
        val pick = kotlin.random.Random(20270101)
        var split = 0; var years = 0
        repeat(20_000) {
            val name = List(pick.nextInt(0, 7)) { parts[pick.nextInt(parts.size)] }.joinToString("")
            assertEqual(duplicates.titleKey(name), plainTitle(name), name)
            assertEqual(duplicates.artistKey(name), plainArtist(name), name)
            if (duplicates._ARTIST_SPLIT.split(name.casefold().strip()).size > 1) split += 1
            if (duplicates._YEAR_SUFFIX.search(name.casefold()) != null) years += 1
        }
        assertTrue(split > 1000 && years > 1000, "there were enough of each kind: $split, $years")
    }

    /** Not as Python: the two long patterns are asked only where they can find something. The answers are Python's. */
    @Test fun test_the_keys_of_names_with_and_without_a_second_part() {
        for ((name, key) in listOf(
            "Kite feat. Ann" to "kite", "Kite feat Ann" to "kite", "Kite FEAT.Ann" to "kite", "Kite featuring Ann" to "kite", "Kite ft. Ann" to "kite",
            "Kite ft Ann" to "kiteftann", "Kite;Ann" to "kite", "Kite / Ann" to "kite", "The Kites/Ann" to "kites", ";Ann" to "", "Defeat" to "defeat",
            "Kite featherweight" to "kitefeatherweight", "Left. Right" to "leftright",
        )) {
            assertEqual(duplicates.artistKey(name), key, name)
        }
        for ((title, key) in listOf(
            "Far (2024)" to "far", "Far [1999]" to "far", "Far ( 2001 ) " to "far", "(2001)" to "", "Far [Deluxe] (2024)" to "fardeluxe", "Far (1899)" to "far1899",
            "Far (2024) live" to "far2024live", "Far 2024" to "far2024",
        )) {
            assertEqual(duplicates.titleKey(title), key, title)
        }
    }
}


open class FindTest : TestCase() {
    lateinit var tmp: tempfile.TemporaryDirectory
    lateinit var c: sqlite3.Connection
    var nextId: Int = 0
    override fun setUp() {
        tmp = tempfile.TemporaryDirectory()
        val d = Path(tmp.name)
        c = database.connect(d / "library.db", d / "user.db")
        nextId = 0
    }

    override fun tearDown() {
        c.close()
        database._conn = null
        tmp.cleanup()
    }

    open fun album(title: Any?, artist: Any?, folder: Any?, codec: String = "flac", bits: Int = 16, rate: Int = 44100, tracks: Int = 10, art: String = "h", sizes: Any? = null): Any? {
        nextId += 1
        val aid = nextId
        c.execute(
            "INSERT INTO albums (id, key, title, artist, folder, track_count, duration, format, art_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            aid, "${s(folder)}\u001f${s(title)}", title, artist, folder, tracks, tracks * 200.0, codec.upper(), art,
        )
        for (n in 0 until tracks) {
            val size = if (truthy(sizes)) sizes[n] else 1000 * aid + n
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, codec, bits, sample_rate, album_id)" +
                " VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?)",
                "${s(folder)}/$aid-${f(n, "02")}.$codec", folder, size, "T$n", title, artist, codec, bits, rate, aid,
            )
        }
        return aid
    }

    @Test fun test_the_same_name_but_for_the_year_with_other_songs_is_no_copy() {
        val first = album("Ada (1994)", "Ada", "A/1994")
        val second = album("Ada (2001)", "Ada", "A/2001")
        c.execute("UPDATE tracks SET title = 'Other ' || title WHERE album_id = ?", second)
        assertEqual(duplicates.find()["groups"], listOf<Any?>())
        val copy = album("Ada", "Ada", "Old/2001", codec = "mp3", tracks = 8)
        c.execute("UPDATE tracks SET title = 'Other ' || title WHERE album_id = ?", copy)
        val groups = duplicates.find()["groups"]
        assertEqual(groups.map { g -> g["albums"].map { a -> a["id"] } }, listOf(listOf(second, copy)))
        assertNotIn(first, groups[0]["albums"].map { a -> a["id"] })
    }

    @Test fun test_copies_stay_copies_when_their_songs_are_named_in_another_way() {
        val ids = mutableListOf(album("Orbits (2011)", "Ada", "A/1"), album("Orbits", "Ada", "A/2"), album("Orbits", "Ada", "A/3", codec = "mp3"))
        c.execute("UPDATE tracks SET title = '01-' || title WHERE album_id = ?", ids[1])
        c.execute("UPDATE tracks SET title = title || ' - 2011 Remaster' WHERE album_id = ?", ids[2])
        assertEqual(duplicates.find()["groups"].map { g -> len(g["albums"]) }, listOf(3))
    }

    /** The text of a resolution is made once for all its tracks: two that read the same are one line, and of two equal ones the first stays first. */
    @Test fun test_the_resolutions_of_the_statistics() {
        album("One", "Ada", "A/1", bits = 24, rate = 96000, tracks = 3)
        album("Two", "Ada", "A/2", tracks = 3)
        album("Three", "Ada", "A/3", bits = 24, rate = 1234567, tracks = 2)
        album("Four", "Ada", "A/4", bits = 24, rate = 1234568, tracks = 2)
        album("Five", "Ada", "A/5", bits = 0, rate = 48000, tracks = 1)
        album("Six", "Ada", "A/6", codec = "mp3", tracks = 5)
        assertEqual(
            libstats.libraryStats()["resolutions"].map { r -> Pair(r["label"], r["count"]) },
            listOf(Pair("24 bit / 1234.57 kHz", 4), Pair("24 bit / 96 kHz", 3), Pair("16 bit / 44.1 kHz", 3), Pair("48 kHz", 1)),
        )
    }

    /** Libraries of many kinds: the resolutions are counted as if each track's text was made anew. */
    @Test fun test_the_resolutions_are_those_of_the_plain_way() {
        val pick = kotlin.random.Random(20270102)
        repeat(25) { round ->
            c.execute("DELETE FROM tracks"); c.execute("DELETE FROM albums")
            repeat(pick.nextInt(1, 25)) { n ->
                album(
                    "Album $n", "Ada", "R$round/$n", codec = listOf("flac", "wav", "aiff", "mp3", "aac")[pick.nextInt(5)], bits = listOf(0, 16, 20, 24, 32)[pick.nextInt(5)],
                    rate = listOf(0, 8000, 11025, 22050, 44100, 48000, 88200, 96000, 176400, 192000, 352800, 1234567, 1234568)[pick.nextInt(13)], tracks = pick.nextInt(1, 4),
                )
            }
            val plain: Counter<String> = Counter()
            for (t in database.query("SELECT t.path, t.codec, t.sample_rate, t.bits FROM tracks t WHERE t.album_id IS NOT NULL")) {
                if (libstats._formatOf(t.str("path"), t.strOrNull("codec")) !in libstats.LOSSY && truthy(t["sample_rate"])) {
                    plain[libstats._resolution(t.int("sample_rate"), t.int("bits"))] += 1
                }
            }
            assertEqual(libstats.libraryStats()["resolutions"], libstats._pairs(plain, 8))
        }
    }

    @Test fun test_nothing_to_report() {
        album("Blue Maqams", "Anouar Brahem", "A/Blue Maqams")
        album("Other", "Anouar Brahem", "A/Other")
        assertEqual(duplicates.find(), dictOf("errors" to 0, "warnings" to 0, "groups" to mutableListOf<Any?>()))
    }

    @Test fun test_same_folder_is_an_error_whatever_the_artist() {
        album("Viva Tu (2024)", "Various Artists", "M/Viva Tu", tracks = 11)
        album("Viva Tu", "Manu Chao", "M/Viva Tu", tracks = 2)
        val r = duplicates.find()
        assertEqual(Pair(r["errors"], r["warnings"]), Pair(1, 0))
        assertEqual(r.list<Any?>("groups")[0]["level"], "error")
        assertEqual(r.list<Any?>("groups")[0]["albums"].map { a -> a["track_count"] }, listOf(11, 2), "the complete one first")
    }

    @Test fun test_different_folders_is_a_warning_keep_the_best() {
        val mp3 = album("Blue Maqams", "Anouar Brahem", "Old/Blue Maqams", codec = "mp3", bits = 0)
        val cd = album("Blue Maqams", "Anouar Brahem", "CD/Blue Maqams")
        val hires = album("Blue Maqams", "Anouar Brahem;Dave Holland;Jack DeJohnette", "Hi/Blue Maqams", bits = 24, rate = 96000)
        val r = duplicates.find()
        assertEqual(Pair(r["errors"], r["warnings"]), Pair(0, 1))
        val g = r.list<Any?>("groups")[0]
        assertEqual(g["level"], "warning")
        assertFalse(g["same_files"])
        assertEqual(g["albums"].map { a -> a["id"] }, listOf(hires, cd, mp3))
        assertEqual(g["albums"].map { a -> a["keep"] }, listOf(true, false, false))
    }

    @Test fun test_same_files_and_tie_breaks() {
        val sizes = mutableListOf(10, 20, 30)
        val noArt = album("Source Lab 2", "Various Artists", "share/Source Lab 2", tracks = 3, art = "", sizes = sizes)
        val deep = album("Source Lab 2", "Various Artists", "nico/more/Source Lab 2 (1996)", tracks = 3, sizes = sizes)
        val short = album("Source Lab 2", "Various Artists", "x/Source Lab 2", tracks = 3, sizes = sizes)
        val g = duplicates.find().list<Any?>("groups")[0]
        assertTrue(g["same_files"])
        assertEqual(g["albums"].map { a -> a["id"] }, listOf(short, deep, noArt), "cover art first, then the shorter path")
    }

    @Test fun test_placeholder_titles_are_not_duplicates() {
        album("Unknown Title", "Unknown Artist", "a")
        album("Unknown Title", "Unknown Artist", "b")
        assertEqual(duplicates.find()["groups"], listOf<Any?>())
    }

    @Test fun test_errors_come_first() {
        album("Aaa", "X", "one")
        album("Aaa", "X", "two")
        album("Zzz", "Y", "same")
        album("Zzz (1999)", "Y", "same")
        assertEqual(duplicates.find()["groups"].map { g -> g["level"] }, listOf("error", "warning"))
    }
}


/** An error says what it is: two copies, the discs of one set, or one album whose tags disagree. */
class ExplainTest : FindTest() {
    /** An album row and its tracks: tracks = [(track_no, title)]. */
    fun tagged(folder: Any?, albumTag: Any?, artist: Any?, tracks: Any?, sub: String = "", disc: Int = 0, sizeBase: Any? = null): Any? {
        nextId += 1
        val aid = nextId
        val title = scanner.stripDisc(albumTag as String).first  // the album row has no disc marker, its tracks' tags keep it
        c.execute(
            "INSERT INTO albums (id, key, title, artist, folder, track_count, duration, format, art_hash) VALUES (?, ?, ?, ?, ?, ?, ?, 'FLAC', 'h')",
            aid, "${s(folder)}\u001f$title", title, artist or { "Various Artists" }, folder, len(tracks), len(tracks) * 200.0,
        )
        for ((n, name) in tracks) {
            val path = "${s(folder)}/${if (sub.isNotEmpty()) sub + "/" else ""}$aid-${f(n, "02")} - ${s(name)}.flac"
            c.execute(
                "INSERT INTO tracks (path, folder, mtime, size, title, album, artist, track_no, disc_no, codec, album_id)" +
                " VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, 'flac', ?)",
                path, if (sub.isNotEmpty()) "${s(folder)}/$sub" else folder, (sizeBase or { aid * 1000 }) + n, name, albumTag, artist, n, disc, aid,
            )
        }
        return aid
    }

    fun error(): Any? {
        val groups = duplicates.find()["groups"].filter { g -> g["level"] == "error" }
        assertEqual(len(groups), 1)
        return groups[0]
    }

    @Test fun test_split_album() {
        val most = tagged("Viva", "Viva Tu (2024)", "", listOf(1, 2, 3, 5).map { n -> Pair(n, "Song $n") })
        val few = tagged("Viva", "Viva Tu", "Manu Chao", listOf(Pair(4, "Song 4"), Pair(6, "Song 6")))
        val g = error()
        assertEqual(g["kind"], "split")
        assertEqual(g["differences"].map { d -> d["field"] }.toMutableSet(), mutableSetOf("album", "artist"))
        assertEqual(g["tracks"][str(most)]["numbers"], "1-3, 5")
        assertEqual(g["tracks"][str(few)]["files"], listOf("${s(few)}-04 - Song 4.flac", "${s(few)}-06 - Song 6.flac"))
    }

    @Test fun test_discs_of_one_set() {
        tagged("Mo Wax", "Mo' Wax: Royalties - CD1", "", listOf(1, 2, 3).map { n -> Pair(n, "A$n") }, sub = "CD1", disc = 1, sizeBase = 500)
        tagged("Mo Wax", "Mo' Wax- Royalties - CD2", "", listOf(1, 2, 3).map { n -> Pair(n, "B$n") }, sub = "CD2", disc = 2, sizeBase = 500)  // same sizes by chance
        assertEqual(duplicates.find()["groups"], listOf<Any?>(), "CD1/ and CD2/ with other tracks: one set, not a duplicate")
        val albums = database.query("SELECT * FROM albums")
        for (a in albums) {
            a["sizes"] = ""
        }
        assertEqual(duplicates.explain(albums)["kind"], "discs")
    }

    @Test fun test_two_copies() {
        tagged("Dup", "Dup", "X", listOf(1, 2, 3).map { n -> Pair(n, "Song $n") })
        tagged("Dup", "Dup (2001)", "X", listOf(1, 2, 3).map { n -> Pair(n, "Song $n") })
        assertEqual(error()["kind"], "copies")
    }

    @Test fun test_ranges() {
        assertEqual(duplicates._ranges(listOf(1, 2, 3, 5, 7, 8, 10)), "1-3, 5, 7-8, 10")
        assertEqual(duplicates._ranges(listOf<Int>()), "")
    }

    @Test fun test_a_missing_tag_reads_empty() {
        assertEqual(duplicates._summary(listOf(null, null)), "", "no year tag: empty, not 'None'")
        assertEqual(duplicates._summary(listOf(null, "")), "")
        assertEqual(duplicates._summary(listOf(2019, "2019")), "2019")
        assertIsNone(duplicates._summary(listOf(2019, null)), "they differ inside the album")
    }
}
